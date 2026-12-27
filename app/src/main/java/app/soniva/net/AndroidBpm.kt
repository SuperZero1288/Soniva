package app.soniva.net

import android.annotation.TargetApi
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.ConnectivityManager
import android.util.JsonReader
import android.util.JsonToken
import java.io.File
import java.io.InputStream
import java.io.InputStreamReader
import java.nio.ByteOrder
import kotlin.math.sqrt

/** Android streaming JSON parsers (zero-OOM on Android 4.x) and MediaCodec BPM analyzer. */
internal object AndroidBpmStreams {
    fun parseArcade(ins: InputStream, game: String, fresh: MutableMap<String, Pair<Float, String>>) {
        JsonReader(InputStreamReader(ins, Charsets.UTF_8)).use { jr ->
            jr.beginObject()
            while (jr.hasNext()) {
                if (jr.nextName() == "songs" && jr.peek() == JsonToken.BEGIN_ARRAY) {
                    jr.beginArray()
                    while (jr.hasNext()) {
                        var t = ""
                        var bpm = 0f
                        jr.beginObject()
                        while (jr.hasNext()) {
                            when (jr.nextName()) {
                                "title" -> t = if (jr.peek() == JsonToken.STRING) jr.nextString() else { jr.skipValue(); "" }
                                "bpm" -> bpm = if (jr.peek() == JsonToken.NUMBER) jr.nextDouble().toFloat() else { jr.skipValue(); 0f }
                                else -> jr.skipValue()
                            }
                        }
                        jr.endObject()
                        if (t.isNotEmpty() && bpm in 40f..320f) {
                            val k = BpmMath.normalizeKey(t)
                            if (k.length >= 2 && !fresh.containsKey(k)) fresh[k] = bpm to game
                        }
                    }
                    jr.endArray()
                } else {
                    jr.skipValue()
                }
            }
            jr.endObject()
        }
    }

    fun parseTaiko(ins: InputStream, fresh: MutableMap<String, Pair<Float, String>>) {
        JsonReader(InputStreamReader(ins, Charsets.UTF_8)).use { jr ->
            if (jr.peek() == JsonToken.BEGIN_ARRAY) {
                jr.beginArray()
                while (jr.hasNext()) {
                    var t = ""
                    var bpmMax = 0f
                    jr.beginObject()
                    while (jr.hasNext()) {
                        when (jr.nextName()) {
                            "title" -> t = if (jr.peek() == JsonToken.STRING) jr.nextString() else { jr.skipValue(); "" }
                            "bpm" -> if (jr.peek() == JsonToken.BEGIN_OBJECT) {
                                jr.beginObject()
                                while (jr.hasNext()) {
                                    when (jr.nextName()) {
                                        "max" -> bpmMax = if (jr.peek() == JsonToken.NUMBER) jr.nextDouble().toFloat() else { jr.skipValue(); 0f }
                                        else -> jr.skipValue()
                                    }
                                }
                                jr.endObject()
                            } else jr.skipValue()
                            else -> jr.skipValue()
                        }
                    }
                    jr.endObject()
                    if (t.isNotEmpty() && bpmMax in 40f..320f) {
                        val k = BpmMath.normalizeKey(t)
                        if (k.length >= 2 && !fresh.containsKey(k)) fresh[k] = bpmMax to "太鼓"
                    }
                }
                jr.endArray()
            }
        }
    }
}

@TargetApi(16)
internal object Api16Metered {
    fun isMetered(cm: ConnectivityManager): Boolean = cm.isActiveNetworkMetered
}

/** Lightweight on-device PCM onset-envelope BPM analyzer (API 16+ fallback, decodes ~18s from middle of track). */
@TargetApi(16)
internal object Api16LocalBpm {
    @Suppress("DEPRECATION")
    fun analyze(file: File, totalDurationMs: Long): Float? {
        if (!file.isFile || totalDurationMs < 20_000L) return null
        val ex = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            ex.setDataSource(file.absolutePath)
            var trackIdx = -1
            var fmt: MediaFormat? = null
            for (i in 0 until ex.trackCount) {
                val f = ex.getTrackFormat(i)
                if (f.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true) {
                    trackIdx = i; fmt = f; break
                }
            }
            if (trackIdx < 0 || fmt == null) return null
            ex.selectTrack(trackIdx)
            val mime = fmt.getString(MediaFormat.KEY_MIME) ?: return null
            val sr = if (fmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE) else 44100
            val ch = if (fmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT) else 2

            // Sample ~18s starting at 30% into the song (avoids quiet intros/outros)
            val startUs = ((totalDurationMs * 0.30).toLong().coerceAtLeast(5_000L)) * 1000L
            val endUs = startUs + 18_000_000L
            ex.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)

            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(fmt, null, null, 0)
            codec.start()

            val hopMs = 20L
            val samplesPerHop = ((sr * ch * hopMs) / 1000L).toInt().coerceAtLeast(1)
            val onset = ArrayList<Float>(1000)
            var sumSq = 0.0
            var count = 0
            var prevRms = 0.0

            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            val inBufs = codec.inputBuffers
            var outBufs = codec.outputBuffers
            var loops = 0
            while (!outputDone && loops++ < 4500 && onset.size < 950) {
                if (!inputDone) {
                    val inIdx = codec.dequeueInputBuffer(4000)
                    if (inIdx >= 0) {
                        val sampleUs = ex.sampleTime
                        val n = if (sampleUs >= 0L && sampleUs > endUs) -1 else ex.readSampleData(inBufs[inIdx], 0)
                        if (n < 0) {
                            codec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(inIdx, 0, n, sampleUs, 0)
                            ex.advance()
                        }
                    }
                }
                val outIdx = codec.dequeueOutputBuffer(info, 4000)
                when {
                    outIdx >= 0 -> {
                        if (info.size > 0) {
                            val ob = outBufs[outIdx]
                            ob.position(info.offset)
                            ob.limit(info.offset + info.size)
                            val sb = ob.slice().order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                            val nShorts = sb.remaining()
                            for (k in 0 until nShorts) {
                                val v = sb.get(k) / 32768.0
                                sumSq += v * v
                                count++
                                if (count >= samplesPerHop) {
                                    val rms = sqrt(sumSq / count)
                                    val flux = (rms - prevRms).coerceAtLeast(0.0).toFloat()
                                    onset.add(flux)
                                    prevRms = rms
                                    sumSq = 0.0; count = 0
                                }
                            }
                        }
                        codec.releaseOutputBuffer(outIdx, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                    }
                    outIdx == MediaCodec.INFO_OUTPUT_BUFFERS_CHANGED -> outBufs = codec.outputBuffers
                }
            }
            return BpmMath.estimateBpmFromEnvelope(onset.toFloatArray(), hopSec = hopMs / 1000f)
        } finally {
            try { codec?.stop(); codec?.release() } catch (_: Throwable) { }
            try { ex.release() } catch (_: Throwable) { }
        }
    }
}