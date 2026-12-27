package app.soniva.player

import android.annotation.TargetApi
import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.Build
import android.os.SystemClock
import android.util.Log
import app.soniva.Prefs
import app.soniva.net.Http
import app.soniva.net.SoundCloud
import okhttp3.Request
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/** Pure-Kotlin loudness waveform resampling, normalization, SoundCloud JSON parsing & deterministic fallback (JVM-tested). */
object WaveformMath {
    const val BINS = 96

    /** Resamples an arbitrary peak/RMS array into `bins` buckets preserving both average body and transient peaks. */
    fun resample(samples: FloatArray, bins: Int = BINS): FloatArray {
        val n = bins.coerceAtLeast(8)
        if (samples.isEmpty()) return FloatArray(n) { 0.12f }
        if (samples.size == n) return samples.copyOf()
        val out = FloatArray(n)
        val srcLen = samples.size
        if (srcLen > n) {
            for (i in 0 until n) {
                val start = (i * srcLen) / n
                val end = (((i + 1) * srcLen) / n).coerceAtLeast(start + 1).coerceAtMost(srcLen)
                var sum = 0f
                var mx = 0f
                for (j in start until end) {
                    val v = samples[j].let { if (it.isFinite() && it > 0f) it else 0f }
                    sum += v
                    if (v > mx) mx = v
                }
                val avg = sum / (end - start)
                out[i] = avg * 0.45f + mx * 0.55f
            }
        } else {
            val scale = (srcLen - 1).toFloat() / (n - 1).coerceAtLeast(1)
            for (i in 0 until n) {
                val pos = i * scale
                val lo = pos.toInt().coerceIn(0, srcLen - 1)
                val hi = (lo + 1).coerceAtMost(srcLen - 1)
                val f = pos - lo
                val a = samples[lo].let { if (it.isFinite() && it > 0f) it else 0f }
                val b = samples[hi].let { if (it.isFinite() && it > 0f) it else 0f }
                out[i] = a + (b - a) * f
            }
        }
        return out
    }

    /** Normalizes raw loudness values into [floor..1f] using 96th-percentile peak scaling so loud & quiet songs both read crisply. */
    fun normalize(raw: FloatArray, floor: Float = 0.08f): FloatArray {
        if (raw.isEmpty()) return FloatArray(BINS) { floor }
        val clean = FloatArray(raw.size) { i ->
            val v = raw[i]
            if (v.isFinite() && v > 0f) v else 0f
        }
        val sorted = clean.copyOf().apply { sort() }
        val p96 = sorted[((sorted.size - 1) * 0.96f).roundToInt().coerceIn(0, sorted.lastIndex)]
        val peak = maxOf(p96, sorted.last() * 0.85f)
        if (peak <= 1e-6f) return FloatArray(raw.size) { floor }
        val span = (1f - floor).coerceAtLeast(0.05f)
        return FloatArray(clean.size) { i ->
            val norm = (clean[i] / peak).coerceIn(0f, 1f)
            (floor + norm.pow(0.80f) * span).coerceIn(floor, 1f)
        }
    }

    /** Parses SoundCloud's native waveform JSON (`{"samples":[...]}`) without org.json dependency. */
    fun parseSoundCloudJson(json: String, bins: Int = BINS): FloatArray? {
        val keyIdx = json.indexOf("\"samples\"")
        if (keyIdx < 0) return null
        val arrStart = json.indexOf('[', keyIdx)
        val arrEnd = if (arrStart >= 0) json.indexOf(']', arrStart + 1) else -1
        if (arrStart < 0 || arrEnd <= arrStart + 1) return null
        val list = ArrayList<Float>(1800)
        var i = arrStart + 1
        while (i < arrEnd) {
            while (i < arrEnd && (json[i] < '0' || json[i] > '9') && json[i] != '.' && json[i] != '-') i++
            if (i >= arrEnd) break
            val start = i
            while (i < arrEnd && ((json[i] in '0'..'9') || json[i] == '.' || json[i] == '-')) i++
            val v = json.substring(start, i).toFloatOrNull()
            if (v != null && v.isFinite()) list.add(v.coerceAtLeast(0f))
        }
        if (list.size < 8) return null
        return normalize(resample(list.toFloatArray(), bins))
    }

    /** Deterministic organic music loudness preview curve used in Theme Preview, API 14-15, or while streaming downloads. */
    fun fallbackEnvelope(seedKey: String, bins: Int = BINS): FloatArray {
        val n = bins.coerceAtLeast(8)
        val seed = seedKey.hashCode()
        val raw = FloatArray(n)
        for (i in 0 until n) {
            val t = i.toFloat() / (n - 1).coerceAtLeast(1)
            val edgeFade = (minOf(t / 0.08f, (1f - t) / 0.09f)).coerceIn(0.22f, 1f)
            val phrase = 0.56f + 0.24f * sin(t * 9.5f + (seed and 7)).toFloat() + 0.18f * sin(t * 21.0f + ((seed ushr 3) and 15)).toFloat()
            var h = (i * 374761393) xor (seed * 668265263)
            h = (h xor (h ushr 13)) * 1274126177
            val transient = ((h ushr 16) and 0xFF) / 255f
            raw[i] = (edgeFade * (0.28f + 0.48f * abs(phrase) + 0.34f * transient)).coerceIn(0.08f, 1f)
        }
        return normalize(raw, floor = 0.10f)
    }

    /** Encodes [0..1] peaks compactly into a 2-hex-char-per-bin string for tiny disk caching. */
    fun encodeHex(peaks: FloatArray): String {
        val hex = "0123456789abcdef"
        val sb = StringBuilder(peaks.size * 2)
        for (v in peaks) {
            val b = (v.coerceIn(0f, 1f) * 255f).roundToInt().coerceIn(0, 255)
            sb.append(hex[(b ushr 4) and 0xF]).append(hex[b and 0xF])
        }
        return sb.toString()
    }

    /** Decodes compact hex string back into [0..1] peak array. */
    fun decodeHex(s: String): FloatArray? {
        if (s.length < 16 || s.length % 2 != 0) return null
        val n = s.length / 2
        val out = FloatArray(n)
        for (i in 0 until n) {
            val hi = Character.digit(s[i * 2], 16)
            val lo = Character.digit(s[i * 2 + 1], 16)
            if (hi < 0 || lo < 0) return null
            out[i] = ((hi shl 4) or lo) / 255f
        }
        return out
    }
}

/**
 * Lightweight on-demand loudness waveform provider (completely idle when Prefs.seekWaveform == false).
 * Resolution order:
 *  1) In-memory + compact disk cache (`waveform_cache.tsv`, max 128 tracks)
 *  2) SoundCloud native `waveform_url` JSON (for `sc:` tracks)
 *  3) On-device sparse PCM RMS sampling via MediaExtractor + MediaCodec (API 16+, ~100-180ms per track)
 */
object WaveformProvider {
    private const val TAG = "WaveformProvider"
    private const val MAX_CACHE = 128

    @Volatile private var cacheFile: File? = null
    private val memCache = object : LinkedHashMap<String, FloatArray>(MAX_CACHE, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, FloatArray>?): Boolean = size > MAX_CACHE
    }
    private val inFlight = HashSet<String>()
    private val pool = Executors.newSingleThreadExecutor { r ->
        Thread(r, "waveform").apply { isDaemon = true; priority = Thread.NORM_PRIORITY - 1 }
    }

    fun init(ctx: Context) {
        cacheFile = File(ctx.filesDir, "waveform_cache.tsv")
        pool.execute { loadDiskCache() }
    }

    fun getCached(videoId: String): FloatArray? = synchronized(memCache) { memCache[videoId] }

    /** Fetches SoundCloud's native loudness JSON when available. No-op if Prefs.seekWaveform is OFF. */
    fun resolveSoundCloudAsync(videoId: String, onDone: (FloatArray?) -> Unit) {
        if (!Prefs.seekWaveform || !SoundCloud.isTrack(videoId)) return
        getCached(videoId)?.let { onDone(it); return }
        if (!markInFlight("sc:$videoId")) return
        pool.execute {
            try {
                getCached(videoId)?.let { onDone(it); return@execute }
                val rawUrl = SoundCloud.trackWaveformUrl(SoundCloud.trackId(videoId)) ?: return@execute
                val jsonUrl = if (rawUrl.endsWith(".png", ignoreCase = true)) rawUrl.dropLast(4) + ".json" else rawUrl
                val req = Request.Builder().url(jsonUrl).header("User-Agent", Http.desktopUA).build()
                val body = Http.client.newCall(req).execute().use { r ->
                    if (!r.isSuccessful) null else r.body()?.string()
                } ?: return@execute
                val peaks = WaveformMath.parseSoundCloudJson(body, WaveformMath.BINS) ?: return@execute
                putCache(videoId, peaks)
                onDone(peaks)
            } catch (t: Throwable) {
                Log.d(TAG, "sc waveform: ${t.message}")
            } finally {
                clearInFlight("sc:$videoId")
            }
        }
    }

    /** Extracts real loudness peaks from a cached local audio file on API 16+. Strictly no-op when Prefs.seekWaveform is OFF. */
    fun analyzeLocalAsync(videoId: String, file: File, durationMs: Long, onDone: (FloatArray?) -> Unit) {
        if (!Prefs.seekWaveform || Build.VERSION.SDK_INT < 16 || !file.isFile) return
        getCached(videoId)?.let { onDone(it); return }
        if (!markInFlight("loc:$videoId")) return
        app.soniva.App.mediaScanIo.execute {
            try {
                getCached(videoId)?.let { onDone(it); return@execute }
                val peaks = Api16WaveformExtractor.extract(file, durationMs, WaveformMath.BINS)
                if (peaks != null) {
                    putCache(videoId, peaks)
                    onDone(peaks)
                }
            } catch (t: Throwable) {
                Log.d(TAG, "local waveform: ${t.message}")
            } finally {
                clearInFlight("loc:$videoId")
            }
        }
    }

    private fun markInFlight(key: String): Boolean = synchronized(inFlight) { inFlight.add(key) }
    private fun clearInFlight(key: String) = synchronized(inFlight) { inFlight.remove(key) }

    private fun putCache(videoId: String, peaks: FloatArray) {
        synchronized(memCache) { memCache[videoId] = peaks }
        saveDiskCache()
    }

    private fun loadDiskCache() {
        val f = cacheFile ?: return
        if (!f.isFile) return
        try {
            val loaded = ArrayList<Pair<String, FloatArray>>()
            f.forEachLine(Charsets.UTF_8) { line ->
                val tab = line.indexOf('\t')
                if (tab <= 0 || tab >= line.lastIndex) return@forEachLine
                val id = line.substring(0, tab)
                val peaks = WaveformMath.decodeHex(line.substring(tab + 1).trim()) ?: return@forEachLine
                loaded.add(id to peaks)
            }
            synchronized(memCache) {
                for ((k, v) in loaded.takeLast(MAX_CACHE)) memCache[k] = v
            }
        } catch (_: Throwable) { }
    }

    private fun saveDiskCache() {
        val f = cacheFile ?: return
        val snap = synchronized(memCache) { memCache.entries.map { it.key to it.value } }
        try {
            val sb = StringBuilder(snap.size * 210)
            for ((k, v) in snap) {
                sb.append(k).append('\t').append(WaveformMath.encodeHex(v)).append('\n')
            }
            f.writeText(sb.toString(), Charsets.UTF_8)
        } catch (_: Throwable) { }
    }
}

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
