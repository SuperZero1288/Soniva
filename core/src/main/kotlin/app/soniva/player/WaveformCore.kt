package app.soniva.player

import app.soniva.Prefs
import app.soniva.SonivaRuntime
import app.soniva.net.Http
import app.soniva.net.SoundCloud
import okhttp3.Request
import java.io.File
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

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

    fun init(filesDir: File) {
        cacheFile = File(filesDir, "waveform_cache.tsv")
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
                SonivaRuntime.logD(TAG, "sc waveform: ${t.message}")
            } finally {
                clearInFlight("sc:$videoId")
            }
        }
    }

    /** Extracts real loudness peaks from a cached local audio file on API 16+. Strictly no-op when Prefs.seekWaveform is OFF. */
    fun analyzeLocalAsync(videoId: String, file: File, durationMs: Long, onDone: (FloatArray?) -> Unit) {
        if (!Prefs.seekWaveform || !file.isFile) return
        getCached(videoId)?.let { onDone(it); return }
        if (!markInFlight("loc:$videoId")) return
        SonivaRuntime.mediaScanIo.execute {
            try {
                getCached(videoId)?.let { onDone(it); return@execute }
                val peaks = SonivaRuntime.platform.extractLocalWaveform(file, durationMs, WaveformMath.BINS)
                if (peaks != null) {
                    putCache(videoId, peaks)
                    onDone(peaks)
                }
            } catch (t: Throwable) {
                SonivaRuntime.logD(TAG, "local waveform: ${t.message}")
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