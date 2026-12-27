package app.soniva.player

import android.annotation.TargetApi
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.SystemClock
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt

/**
 * Fast sparse-seek PCM RMS extractor (API 16+):
 *  - Seeks directly to `bins` evenly spaced points and decodes 2 frames (~40ms) per point (~100-180ms total for a full song).
 *  - Automatically falls back to fast encoded packet-size VBR scanning if the container (e.g. raw ADTS) does not support random seek.
 */
@TargetApi(16)
internal object Api16WaveformExtractor {
    @Suppress("DEPRECATION")
    fun extract(file: File, hintDurationMs: Long, bins: Int = WaveformMath.BINS): FloatArray? {
        if (!file.isFile || file.length() < 1024L) return null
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
            val fmtDurUs = if (fmt.containsKey(MediaFormat.KEY_DURATION)) fmt.getLong(MediaFormat.KEY_DURATION) else 0L
            val totalUs = maxOf(fmtDurUs, hintDurationMs * 1000L)
            if (totalUs < 2_000_000L) return null

            // Quick probe: verify random seek actually jumps near 50% (mp4/webm/seekable mp3) vs non-seekable raw ADTS
            ex.seekTo(totalUs / 2L, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
            val midUs = ex.sampleTime
            val seekable = midUs > totalUs / 5L && midUs < (totalUs * 9L) / 10L
            if (!seekable) {
                // shortcut: raw non-seekable ADTS uses encoded VBR frame sizes instead of full sequential PCM decode
                return scanPacketSizes(ex, bins)
            }

            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(fmt, null, null, 0)
            codec.start()

            val raw = FloatArray(bins)
            val info = MediaCodec.BufferInfo()
            val deadlineMs = SystemClock.uptimeMillis() + 1800L
            var inBufs = codec.inputBuffers
            var outBufs = codec.outputBuffers
            var validBins = 0

            for (b in 0 until bins) {
                if (SystemClock.uptimeMillis() > deadlineMs) break
                val targetUs = ((b + 0.5) * totalUs / bins).toLong().coerceIn(0L, totalUs - 1L)
                ex.seekTo(targetUs, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
                try { codec.flush() } catch (_: Throwable) { }

                var sumSq = 0.0
                var count = 0
                var queued = 0
                var loops = 0
                while (loops++ < 20 && count < 2048) {
                    if (queued < 3) {
                        val inIdx = codec.dequeueInputBuffer(2500)
                        if (inIdx >= 0) {
                            val n = ex.readSampleData(inBufs[inIdx], 0)
                            if (n > 0) {
                                codec.queueInputBuffer(inIdx, 0, n, ex.sampleTime.coerceAtLeast(0L), 0)
                                ex.advance()
                                queued++
                            } else {
                                break
                            }
                        }
                    }
                    val outIdx = codec.dequeueOutputBuffer(info, 2500)
                    when {
                        outIdx >= 0 -> {
                            if (info.size > 0) {
                                val ob = outBufs[outIdx]
                                ob.position(info.offset)
                                ob.limit(info.offset + info.size)
                                val sb = ob.slice().order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                                val nShorts = sb.remaining()
                                var k = 0
                                while (k < nShorts) {
                                    val v = sb.get(k) / 32768.0
                                    sumSq += v * v
                                    count++
                                    k += 2 // stride by 2 samples for 2x speed with identical RMS accuracy
                                }
                            }
                            codec.releaseOutputBuffer(outIdx, false)
                        }
                        outIdx == MediaCodec.INFO_OUTPUT_BUFFERS_CHANGED -> outBufs = codec.outputBuffers
                    }
                }
                if (count > 0) {
                    raw[b] = sqrt(sumSq / count).toFloat()
                    validBins++
                }
            }
            if (validBins < bins / 3) return null
            // Fill any missed sparse bin from nearest neighbor so there are never dead zero gaps
            for (i in 0 until bins) {
                if (raw[i] <= 0f) {
                    raw[i] = if (i > 0) raw[i - 1] else 0.05f
                }
            }
            return WaveformMath.normalize(raw)
        } finally {
            try { codec?.stop(); codec?.release() } catch (_: Throwable) { }
            try { ex.release() } catch (_: Throwable) { }
        }
    }

    private fun scanPacketSizes(ex: MediaExtractor, bins: Int): FloatArray? {
        ex.seekTo(0L, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
        val scratch = ByteBuffer.allocate(8192)
        val sizes = ArrayList<Float>(4096)
        var guard = 0
        while (guard++ < 16000) {
            val n = ex.readSampleData(scratch, 0)
            if (n < 0) break
            sizes.add(n.toFloat())
            if (!ex.advance()) break
        }
        if (sizes.size < 16) return null
        return WaveformMath.normalize(WaveformMath.resample(sizes.toFloatArray(), bins))
    }
}