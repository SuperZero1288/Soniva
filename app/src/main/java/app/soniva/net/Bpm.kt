package app.soniva.net

import android.annotation.TargetApi
import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.ConnectivityManager
import android.os.Build
import android.util.JsonReader
import android.util.JsonToken
import android.util.Log
import app.soniva.Prefs
import app.soniva.model.Song
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.URLEncoder
import java.nio.ByteOrder
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.math.sin
import kotlin.math.sqrt

enum class BpmSource(val label: String, val license: String = "") {
    SOUNDCLOUD("SoundCloud"),
    OSU("osu!"),
    ARCADE_INDEX("音ゲーDB", "MIT License (arcade-songs) / Taiko Wiki"),
    ACOUSTIC_BRAINZ("AcousticBrainz", "CC0 1.0 Public Domain"),
    LOCAL_ANALYSIS("端末内解析");

    val isLocal: Boolean get() = this == LOCAL_ANALYSIS

    companion object {
        const val LOCAL_CAUTION_NOTE = "端末内解析のため、実際の BPM と異なる場合があります。"
    }
}

data class BpmTimingPoint(
    val timeMs: Long,
    val bpm: Float,
)

data class BpmResult(
    val bpm: Float,
    val source: BpmSource,
    val key: String = "",
    val timeline: List<BpmTimingPoint> = emptyList(),
    val timelineChecked: Boolean = true,
) {
    val hasDynamicTimeline: Boolean get() = timeline.size >= 2
    fun bpmAt(posMs: Long): Float = BpmMath.bpmAtPosition(bpm, timeline, posMs)
    fun msUntilNextChange(posMs: Long): Long? = BpmMath.msUntilNextBpmChange(bpm, timeline, posMs)
    fun rangeSummary(): String? = BpmMath.formatTimelineRange(timeline)
}

/** Pure-Kotlin BPM matching, osu! [TimingPoints] timeline parser, onset autocorrelation, and crossfade gain/duration math (unit-tested on JVM). */
object BpmMath {
    const val CURVE_SMOOTH = 0
    const val CURVE_LINEAR = 1
    const val CURVE_DJ = 2

    data class OsuCandidate(
        val title: String,
        val titleUnicode: String,
        val artist: String,
        val artistUnicode: String,
        val bpm: Float,
        val isVetted: Boolean, // ranked / approved / loved
        val beatmapId: Long = 0L,
        val durationSec: Int = 0,
    )

    fun normalizeKey(raw: String): String = raw.trim().lowercase()
        .replace(Regex("[\\s\\p{Punct}　・。、？！「」『』【】（）()〜～~]"), "")

    /** Picks the best osu! beatmap candidate: strictly requires title match, prioritizing ranked/loved, artist match, and audio length match. */
    fun pickOsuCandidateResult(
        queryTitle: String,
        queryArtist: String,
        cands: List<OsuCandidate>,
        targetDurationSec: Int = 0,
    ): OsuCandidate? {
        var best: OsuCandidate? = null
        var bestScore = Int.MIN_VALUE
        for (c in cands) {
            if (!c.bpm.isFinite() || c.bpm !in 40f..320f) continue
            val tOk = LrcParser.fuzzyMatch(c.title, queryTitle) ||
                (c.titleUnicode.isNotEmpty() && LrcParser.fuzzyMatch(c.titleUnicode, queryTitle))
            if (!tOk) continue
            val aOk = queryArtist.isEmpty() ||
                LrcParser.fuzzyMatch(c.artist, queryArtist) ||
                (c.artistUnicode.isNotEmpty() && LrcParser.fuzzyMatch(c.artistUnicode, queryArtist))
            var score = if (c.isVetted) 100 else 0
            if (aOk) score += 60
            // Exact normalized title bonus
            val qn = normalizeKey(queryTitle)
            if (qn.isNotEmpty() && (normalizeKey(c.title) == qn || normalizeKey(c.titleUnicode) == qn)) score += 30
            if (targetDurationSec > 20 && c.durationSec > 20) {
                val diff = abs(c.durationSec - targetDurationSec)
                if (diff <= 12) score += 25 else if (diff > 45) score -= 20
            }
            if (!c.isVetted && !aOk && queryArtist.isNotEmpty()) continue
            if (score > bestScore) {
                bestScore = score
                best = c
            }
        }
        return best
    }

    fun pickOsuCandidate(queryTitle: String, queryArtist: String, cands: List<OsuCandidate>): Float? =
        pickOsuCandidateResult(queryTitle, queryArtist, cands)?.bpm

    /**
     * Parses uninherited (red-line) BPM changes from a raw `.osu` chart's `[TimingPoints]` section.
     * Filters non-musical SV-gimmick spikes, deduplicates consecutive identical BPMs, and returns emptyList() when BPM is constant.
     */
    fun parseOsuTimingPoints(osuText: String): List<BpmTimingPoint> {
        if (osuText.isBlank()) return emptyList()
        val raw = ArrayList<BpmTimingPoint>()
        var inTiming = false
        for (lineRaw in osuText.lineSequence()) {
            val line = lineRaw.trim()
            if (line.isEmpty() || line.startsWith("//")) continue
            if (line.startsWith("[") && line.endsWith("]")) {
                if (inTiming && line != "[TimingPoints]") break
                inTiming = (line == "[TimingPoints]")
                continue
            }
            if (!inTiming) continue
            val parts = line.split(',')
            if (parts.size < 2) continue
            val beatLen = parts[1].trim().toDoubleOrNull() ?: continue
            val uninherited = if (parts.size >= 7) (parts[6].trim().toIntOrNull() == 1) else (beatLen > 0.0)
            if (!uninherited || beatLen <= 0.0) continue
            val bpmRaw = (60000.0 / beatLen).toFloat()
            if (!bpmRaw.isFinite() || bpmRaw !in 30f..480f) continue
            val timeMs = parts[0].trim().toDoubleOrNull()?.roundToLong()?.coerceAtLeast(0L) ?: continue
            val bpm = (bpmRaw * 10f).roundToInt() / 10f
            if (raw.isNotEmpty() && raw.last().timeMs == timeMs) {
                raw[raw.lastIndex] = BpmTimingPoint(timeMs, bpm)
            } else {
                raw.add(BpmTimingPoint(timeMs, bpm))
            }
        }
        if (raw.size < 2) return emptyList()
        raw.sortBy { it.timeMs }

        // Coalesce same-timestamp entries after sorting & suppress <180ms transient SV-gimmick flashes that immediately revert
        val cleaned = ArrayList<BpmTimingPoint>(raw.size)
        var i = 0
        while (i < raw.size) {
            var cur = raw[i]
            while (i + 1 < raw.size && raw[i + 1].timeMs == cur.timeMs) {
                i++
                cur = raw[i]
            }
            if (cleaned.isNotEmpty() && i + 1 < raw.size) {
                val prev = cleaned.last()
                val next = raw[i + 1]
                val span = next.timeMs - cur.timeMs
                if (span < 180L && abs(cur.bpm - prev.bpm) > 40f && abs(next.bpm - prev.bpm) <= 4f) {
                    i++
                    continue
                }
            }
            if (cleaned.isEmpty() || abs(cleaned.last().bpm - cur.bpm) >= 0.05f) {
                cleaned.add(cur)
            }
            i++
        }
        return if (cleaned.size >= 2) cleaned else emptyList()
    }

    /** Resolves instantaneous BPM at playback timestamp [posMs] from osu! timing points (falls back to [baseBpm] when constant). */
    fun bpmAtPosition(baseBpm: Float, timeline: List<BpmTimingPoint>, posMs: Long): Float {
        if (timeline.isEmpty()) return baseBpm
        val t = posMs.coerceAtLeast(0L)
        if (t <= timeline[0].timeMs) return timeline[0].bpm
        var lo = 0
        var hi = timeline.lastIndex
        var ans = 0
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (timeline[mid].timeMs <= t) {
                ans = mid
                lo = mid + 1
            } else {
                hi = mid - 1
            }
        }
        return timeline[ans].bpm
    }

    /**
     * Returns milliseconds from [posMs] until the next timing point in [timeline] whose BPM differs by >= 0.05
     * from the active BPM at [posMs], or null if no further BPM change follows.
     */
    fun msUntilNextBpmChange(baseBpm: Float, timeline: List<BpmTimingPoint>, posMs: Long): Long? {
        if (timeline.size < 2) return null
        val t = posMs.coerceAtLeast(0L)
        val cur = bpmAtPosition(baseBpm, timeline, t)
        for (i in timeline.indices) {
            val pt = timeline[i]
            if (pt.timeMs > t && abs(pt.bpm - cur) >= 0.05f) {
                return (pt.timeMs - t).coerceAtLeast(1L)
            }
        }
        return null
    }

    fun formatTimelineRange(timeline: List<BpmTimingPoint>): String? {
        if (timeline.size < 2) return null
        var minB = Float.MAX_VALUE
        var maxB = Float.MIN_VALUE
        for (p in timeline) {
            if (p.bpm < minB) minB = p.bpm
            if (p.bpm > maxB) maxB = p.bpm
        }
        if (maxB - minB < 0.5f) return null
        fun fmt(v: Float): String = if (abs(v - v.roundToInt()) < 0.05f) "${v.roundToInt()}" else String.format(Locale.US, "%.1f", v)
        return "${fmt(minB)} – ${fmt(maxB)} BPM"
    }

    fun encodeTimeline(timeline: List<BpmTimingPoint>): String {
        if (timeline.size < 2) return ""
        val sb = StringBuilder(timeline.size * 12)
        timeline.forEachIndexed { idx, p ->
            if (idx > 0) sb.append(',')
            sb.append(p.timeMs).append(':').append(p.bpm)
        }
        return sb.toString()
    }

    fun decodeTimeline(raw: String): List<BpmTimingPoint> {
        if (raw.isBlank()) return emptyList()
        val out = ArrayList<BpmTimingPoint>()
        for (tok in raw.split(',')) {
            val colon = tok.indexOf(':')
            if (colon <= 0) continue
            val ms = tok.substring(0, colon).toLongOrNull() ?: continue
            val bpm = tok.substring(colon + 1).toFloatOrNull() ?: continue
            if (ms >= 0L && bpm in 30f..480f) out.add(BpmTimingPoint(ms, bpm))
        }
        return if (out.size >= 2) out else emptyList()
    }

    /**
     * Estimates BPM from a rectified onset-flux envelope via normalized autocorrelation across [minBpm..maxBpm].
     * Favors strong harmonic alignment (2x lag) to reduce half/double-tempo ambiguity.
     */
    fun estimateBpmFromEnvelope(
        envelope: FloatArray,
        hopSec: Float = 0.02f,
        minBpm: Float = 65f,
        maxBpm: Float = 205f,
    ): Float? {
        if (envelope.size < 120 || hopSec <= 0f) return null
        val n = envelope.size
        var mean = 0.0
        for (v in envelope) mean += v
        mean /= n
        var energy = 0.0
        val centered = DoubleArray(n) { i ->
            val d = envelope[i] - mean
            energy += d * d
            d
        }
        if (energy < 1e-6) return null

        val minLag = (60.0 / maxBpm / hopSec).roundToInt().coerceAtLeast(3)
        val maxLag = (60.0 / minBpm / hopSec).roundToInt().coerceAtMost(n / 2 - 1)
        if (minLag >= maxLag) return null

        val acf = DoubleArray(maxLag + 2)
        for (lag in minLag..maxLag) {
            var sum = 0.0
            val len = n - lag
            for (i in 0 until len) sum += centered[i] * centered[i + lag]
            acf[lag] = sum / len
        }

        var bestLag = -1
        var bestScore = Double.NEGATIVE_INFINITY
        for (lag in minLag..maxLag) {
            val base = acf[lag]
            if (base <= 0.0) continue
            val bpm = 60.0 / (lag * hopSec)
            // Mild perceptual tempo prior centered around 128 BPM + harmonic reinforcement at 2*lag
            val prior = 1.0 - 0.12 * abs(kotlin.math.ln(bpm / 128.0))
            val dbl = if (lag * 2 <= maxLag) maxOf(0.0, acf[lag * 2]) * 0.25 else 0.0
            val score = (base + dbl) * prior
            if (score > bestScore) {
                bestScore = score
                bestLag = lag
            }
        }
        if (bestLag <= 0) return null
        // Parabolic interpolation around bestLag for sub-frame BPM precision
        var refinedLag = bestLag.toDouble()
        if (bestLag > minLag && bestLag < maxLag) {
            val y0 = acf[bestLag - 1]
            val y1 = acf[bestLag]
            val y2 = acf[bestLag + 1]
            val denom = (y0 - 2.0 * y1 + y2)
            if (abs(denom) > 1e-9) {
                val delta = (0.5 * (y0 - y2) / denom).coerceIn(-0.5, 0.5)
                refinedLag += delta
            }
        }
        val bpm = (60.0 / (refinedLag * hopSec)).toFloat()
        return if (bpm in 40f..320f) (bpm * 10f).roundToInt() / 10f else null
    }

    /** Returns (outgoingGain, incomingGain) in [0..1] for crossfade progress t in [0..1]. */
    fun computeCrossfadeGains(tRaw: Float, curve: Int): Pair<Float, Float> {
        val t = tRaw.coerceIn(0f, 1f)
        return when (curve) {
            CURVE_LINEAR -> (1f - t) to t
            CURVE_DJ -> {
                // Incoming rises swiftly while outgoing holds energy slightly longer before sweeping down
                val inT = (t * 1.35f).coerceIn(0f, 1f)
                val outT = ((t - 0.15f) / 0.85f).coerceIn(0f, 1f)
                cos(outT * PI * 0.5).toFloat().coerceIn(0f, 1f) to sin(inT * PI * 0.5).toFloat().coerceIn(0f, 1f)
            }
            else -> {
                // Equal-power cosine/sine curve: constant perceived loudness with zero volume dip
                cos(t * PI * 0.5).toFloat().coerceIn(0f, 1f) to sin(t * PI * 0.5).toFloat().coerceIn(0f, 1f)
            }
        }
    }

    /**
     * Computes effective crossfade duration in ms, shortening smoothly when consecutive BPMs clash badly
     * while preserving full crossfade for matching or harmonic (2x / 0.5x) tempos.
     */
    fun computeSmartFadeMs(
        baseSec: Int,
        curBpm: Float?,
        nextBpm: Float?,
        smartEnabled: Boolean,
    ): Long {
        if (baseSec <= 0) return 0L
        val baseMs = baseSec.coerceIn(1, 12) * 1000L
        if (!smartEnabled || curBpm == null || nextBpm == null || curBpm <= 0f || nextBpm <= 0f) return baseMs
        // Compare direct, 2x, and 0.5x harmonic BPM ratios
        val r1 = abs(curBpm - nextBpm) / maxOf(curBpm, nextBpm)
        val r2 = abs(curBpm * 2f - nextBpm) / maxOf(curBpm * 2f, nextBpm)
        val r3 = abs(curBpm - nextBpm * 2f) / maxOf(curBpm, nextBpm * 2f)
        val relDiff = minOf(r1, r2, r3)
        val factor = when {
            relDiff <= 0.08f -> 1.0f
            relDiff <= 0.18f -> 0.75f
            else -> 0.50f
        }
        return (baseMs * factor).toLong().coerceIn(1500L, baseMs)
    }

    const val MIN_MIX_SPEED = 0.50f
    const val MAX_MIX_SPEED = 2.00f

    data class TempoMatchPlan(val outTargetSpeed: Float, val inStartSpeed: Float)

    /**
     * Computes pitch-preserved Automix tempo alignment between outgoing and incoming BPMs (including 2x / 0.5x harmonics).
     * Caps tempo shift strictly within +/-8% (0.92x..1.08x) to prevent audible vocal/timbre distortion; returns null outside range.
     */
    fun computeTempoMatch(outBpm: Float?, inBpm: Float?): TempoMatchPlan? =
        computeTempoMatchWithin(outBpm, inBpm, maxRatioDelta = 0.08f, outMaxDelta = 0.05f)

    fun computeTempoMatchWithin(
        outBpm: Float?,
        inBpm: Float?,
        maxRatioDelta: Float,
        outMaxDelta: Float = maxRatioDelta,
    ): TempoMatchPlan? {
        if (outBpm == null || inBpm == null || outBpm !in 40f..320f || inBpm !in 40f..320f) return null
        val o: Float = outBpm
        val i: Float = inBpm
        val candidates = floatArrayOf(i, i * 2f, i * 0.5f, i * 4f, i * 0.25f)
        var bestEff: Float = i
        var bestDiff = Float.MAX_VALUE
        for (c in candidates) {
            val d = abs(o - c) / maxOf(o, c)
            if (d < bestDiff) { bestDiff = d; bestEff = c }
        }
        val ratio = o / bestEff
        val lo = (1f - maxRatioDelta).coerceAtLeast(MIN_MIX_SPEED)
        val hi = (1f + maxRatioDelta).coerceAtMost(MAX_MIX_SPEED)
        if (ratio !in lo..hi || abs(ratio - 1f) < 0.005f) return null
        val outLo = (1f - outMaxDelta).coerceAtLeast(MIN_MIX_SPEED)
        val outHi = (1f + outMaxDelta).coerceAtMost(MAX_MIX_SPEED)
        val outTarget = (bestEff / o).coerceIn(outLo, outHi)
        val inStart = ratio.coerceIn(lo, hi)
        return TempoMatchPlan(outTargetSpeed = outTarget, inStartSpeed = inStart)
    }

    /**
     * Resolves transition-only playback speed curve for Setlist Mix (`0.50x .. 2.00x`):
     *  - mode 0 (OFF): null (1.0x constant)
     *  - mode 1 (AUTO_NEAR): subtle +/-12% harmonic match
     *  - mode 2 (AUTO_WIDE): wide-range harmonic match across any BPM distance (locks beats throughout overlap & lands Track B at 1.0x)
     *  - mode 3 (DIRECT_BPM): direct 1:1 BPM warp without 0.5x/2x folding (clamped to 0.50x..2.00x, e.g. 180 -> 90 BPM slows to 0.5x)
     *  - mode 4 (CUSTOM_SPEED): user-chosen transition-only speed (e.g. 0.5x half-time breakdown during transition, returning Track B to 1.0x)
     */
    fun resolveMixTempoPlan(
        outBpm: Float?,
        inBpm: Float?,
        tempoMode: Int,
        outCustomSpeed: Float = 1f,
        inCustomSpeed: Float = 1f,
    ): TempoMatchPlan? = when (tempoMode) {
        0 -> null
        1 -> computeTempoMatchWithin(outBpm, inBpm, maxRatioDelta = 0.12f, outMaxDelta = 0.10f)
        2 -> computeTempoMatchWithin(outBpm, inBpm, maxRatioDelta = 1.00f, outMaxDelta = 1.00f)
        3 -> {
            if (outBpm == null || inBpm == null || outBpm !in 40f..320f || inBpm !in 40f..320f) null
            else {
                val outT = (inBpm / outBpm).coerceIn(MIN_MIX_SPEED, MAX_MIX_SPEED)
                val inS = (outBpm / inBpm).coerceIn(MIN_MIX_SPEED, MAX_MIX_SPEED)
                if (abs(outT - 1f) < 0.005f && abs(inS - 1f) < 0.005f) null
                else TempoMatchPlan(outTargetSpeed = outT, inStartSpeed = inS)
            }
        }
        4 -> {
            val outT = outCustomSpeed.coerceIn(MIN_MIX_SPEED, MAX_MIX_SPEED)
            val inS = inCustomSpeed.coerceIn(MIN_MIX_SPEED, MAX_MIX_SPEED)
            if (abs(outT - 1f) < 0.005f && abs(inS - 1f) < 0.005f) null
            else TempoMatchPlan(outTargetSpeed = outT, inStartSpeed = inS)
        }
        else -> computeTempoMatchWithin(outBpm, inBpm, maxRatioDelta = 1.00f, outMaxDelta = 1.00f)
    }

    /** Returns smooth (outgoingSpeed, incomingSpeed) across crossfade progress t in [0..1], landing cleanly at 1.0x. */
    fun speedsAtProgress(plan: TempoMatchPlan, tRaw: Float): Pair<Float, Float> {
        val t = tRaw.coerceIn(0f, 1f)
        val u = t * t * (3f - 2f * t)
        val outSpd = 1f + (plan.outTargetSpeed - 1f) * u
        val inSpd = plan.inStartSpeed + (1f - plan.inStartSpeed) * u
        return outSpd to inSpd
    }
}

/**
 * Multi-tier BPM resolver (no paid API keys required, distribution-safe):
 *  0) Per-song memory + persistent local cache (0ms, zero network)
 *  1) SoundCloud native BPM + osu! mirrors (osu.direct -> catboy.best, ranked/loved prioritized)
 *  2) Streaming-compressed lightweight local rhythm-game index (arcade-songs + Taiko Wiki, Wi-Fi weekly refresh)
 *  3) AcousticBrainz (via MusicBrainz 1 req/s lookup, CC0 archive)
 *  4) On-device lightweight PCM onset-autocorrelation analysis (API 16+ fallback)
 */
object BpmProvider {
    private const val TAG = "BpmProvider"
    private const val UA = "Soniva/1.2.2 (Android Music Client)"
    private const val INDEX_TTL_MS = 7L * 24L * 3600L * 1000L

    private val ARCADE_SOURCES = listOf(
        "maimai" to "https://dp4p6x0xfi5o9.cloudfront.net/maimai/data.json",
        "CHUNITHM" to "https://dp4p6x0xfi5o9.cloudfront.net/chunithm/data.json",
        "SDVX" to "https://dp4p6x0xfi5o9.cloudfront.net/sdvx/data.json",
        "オンゲキ" to "https://dp4p6x0xfi5o9.cloudfront.net/ongeki/data.json",
    )
    private const val TAIKO_ALL_URL = "https://taiko.wiki/api/v1/song/all"

    @Volatile private var appCtx: Context? = null
    @Volatile private var cacheFile: File? = null
    @Volatile private var arcadeIndexFile: File? = null
    @Volatile private var arcadeLoaded = false
    @Volatile private var arcadeRefreshing = false

    private val memCache = object : LinkedHashMap<String, BpmResult?>(128, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, BpmResult?>?): Boolean = size > 128
    }
    private val remoteChecked = HashSet<String>()
    private val arcadeIndex = HashMap<String, Pair<Float, String>>() // normTitle -> (bpm, gameName)
    private val mbRateLock = Any()
    private var lastMbCallNs = 0L

    private val pool = Executors.newFixedThreadPool(2) { r ->
        Thread(r, "bpm-net").apply { isDaemon = true; priority = Thread.NORM_PRIORITY - 1 }
    }

    private val apiClient by lazy {
        Http.client.newBuilder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(6, TimeUnit.SECONDS)
            .build()
    }

    fun init(ctx: Context) {
        appCtx = ctx.applicationContext
        cacheFile = File(ctx.filesDir, "bpm_cache.tsv")
        arcadeIndexFile = File(ctx.filesDir, "bpm_arcade_idx.tsv")
        pool.execute {
            loadPersistedCache()
        }
    }

    fun trimMemory(level: Int) {
        if (level >= 10) {
            synchronized(arcadeIndex) {
                arcadeIndex.clear()
                arcadeLoaded = false
            }
        }
    }

    fun getCached(videoId: String): BpmResult? = synchronized(memCache) { memCache[videoId] }

    fun arcadeIndexCount(): Int = synchronized(arcadeIndex) { arcadeIndex.size }

    fun resolveAsync(song: Song, localFile: File? = null, onDone: ((BpmResult?) -> Unit)? = null) {
        pool.execute {
            val res = try { resolve(song, localFile) } catch (t: Throwable) { Log.d(TAG, "resolve: ${t.message}"); null }
            onDone?.invoke(res)
        }
    }

    /** Triggers lightweight local PCM fallback once a song's audio file finishes caching, strictly if no external BPM source exists. */
    fun analyzeLocalFallbackAsync(videoId: String, file: File, durationMs: Long, onDone: ((BpmResult?) -> Unit)? = null) {
        if (Build.VERSION.SDK_INT < 16) return
        val existing = getCached(videoId)
        if (existing != null && existing.source != BpmSource.LOCAL_ANALYSIS) return
        app.soniva.App.mediaScanIo.execute {
            val cur = getCached(videoId)
            if (cur != null) return@execute
            val bpm = try { Api16LocalBpm.analyze(file, durationMs) } catch (_: Throwable) { null }
            if (bpm != null) {
                val res = BpmResult(bpm, BpmSource.LOCAL_ANALYSIS)
                val stored = synchronized(memCache) {
                    val latest = memCache[videoId]
                    if (latest != null && latest.source != BpmSource.LOCAL_ANALYSIS) false
                    else { memCache[videoId] = res; true }
                }
                if (stored) {
                    savePersistedCacheAsync()
                    onDone?.invoke(res)
                }
            }
        }
    }

    fun resolve(song: Song, localFile: File? = null): BpmResult? {
        // 0) Memory + persistent cache: external sources return immediately (legacy pre-timeline OSU entries upgrade once)
        synchronized(memCache) {
            val cached = memCache[song.videoId]
            if (cached != null && cached.source != BpmSource.LOCAL_ANALYSIS && (cached.source != BpmSource.OSU || cached.timelineChecked)) return cached
            if (remoteChecked.contains(song.videoId) && cached != null) return cached
        }
        val isSc = SoundCloud.isTrack(song.videoId)

        // 1a) SoundCloud native BPM field (zero extra requests)
        if (isSc) {
            SoundCloud.trackBpm(SoundCloud.trackId(song.videoId))?.let { bpm ->
                synchronized(memCache) { remoteChecked.add(song.videoId) }
                return putCache(song.videoId, BpmResult(bpm, BpmSource.SOUNDCLOUD))
            }
        }

        val rawArtist = song.artists.firstOrNull()?.name?.trim().orEmpty().ifEmpty { song.artistText.substringBefore(",").trim() }
        val candidates = LrcParser.titleCandidates(song.title, rawArtist, isSoundCloud = isSc)
        val (title, artist) = candidates.firstOrNull() ?: ("" to "")

        // 1b) osu! mirrors (osu.direct -> catboy.best, ranked/loved prioritized + live [TimingPoints] BPM change timeline!)
        if (title.isNotEmpty()) {
            for ((candTitle, candArtist) in candidates.take(2)) {
                fetchOsuBpmResult(candTitle, candArtist, song.durationSec)?.let { res ->
                    synchronized(memCache) { remoteChecked.add(song.videoId) }
                    return putCache(song.videoId, res)
                }
            }
        }

        // 2) Streaming-compressed local arcade-songs + Taiko Wiki index (offline lookup, Wi-Fi weekly refresh)
        maybeScheduleArcadeRefresh()
        if (title.isNotEmpty()) {
            for ((candTitle, _) in candidates) {
                lookupArcadeIndex(candTitle)?.let { (bpm, _) ->
                    synchronized(memCache) { remoteChecked.add(song.videoId) }
                    return putCache(song.videoId, BpmResult(bpm, BpmSource.ARCADE_INDEX))
                }
            }
        }

        // 3) AcousticBrainz via MusicBrainz (CC0 archive, 1 req/s polite rate limit)
        if (title.isNotEmpty()) {
            fetchAcousticBrainz(title, artist)?.let { res ->
                synchronized(memCache) { remoteChecked.add(song.videoId) }
                return putCache(song.videoId, res)
            }
        }

        synchronized(memCache) {
            remoteChecked.add(song.videoId)
            memCache[song.videoId]?.let { return it }
        }

        // 4) Local PCM onset-autocorrelation fallback (API 16+, ONLY when all external sources missed)
        if (Build.VERSION.SDK_INT >= 16 && localFile != null && localFile.isFile) {
            val durMs = (song.durationSec * 1000L).coerceAtLeast(30_000L)
            val bpm = try { Api16LocalBpm.analyze(localFile, durMs) } catch (_: Throwable) { null }
            if (bpm != null) {
                return putCache(song.videoId, BpmResult(bpm, BpmSource.LOCAL_ANALYSIS))
            }
        }
        return null
    }

    // ---------------- Tier 1: osu! mirrors (osu.direct -> catboy.best) ----------------

    private fun fetchOsuBpmResult(title: String, artist: String, targetDurationSec: Int): BpmResult? {
        val q = if (artist.isNotEmpty()) "$artist $title" else title
        val urls = listOf(
            "https://osu.direct/api/v2/search?q=${enc(q)}&amount=8",
            "https://catboy.best/api/v2/search?query=${enc(q)}&limit=8",
        )
        for (url in urls) {
            try {
                val body = httpString(url) ?: continue
                val trimmed = body.trim()
                if (!trimmed.startsWith("[")) continue
                val arr = JSONArray(trimmed)
                val cands = ArrayList<BpmMath.OsuCandidate>(arr.length())
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val bpm = o.optDouble("bpm", 0.0).toFloat()
                    val statusVal = o.opt("status")
                    val vetted = when (statusVal) {
                        is Number -> statusVal.toInt() in setOf(1, 2, 4)
                        is String -> statusVal.lowercase() in setOf("ranked", "approved", "loved", "qualified")
                        else -> false
                    }
                    var bestBmId = 0L
                    var bestBmLen = 0
                    var bestBmRank = Int.MIN_VALUE
                    val bms = o.optJSONArray("beatmaps")
                    if (bms != null) {
                        for (j in 0 until bms.length()) {
                            val bm = bms.optJSONObject(j) ?: continue
                            val bmId = bm.optLong("id", 0L)
                            if (bmId <= 0L) continue
                            val modeInt = bm.optInt("mode_int", if (bm.optString("mode") == "osu") 0 else 1)
                            val len = bm.optInt("total_length", 0)
                            val plays = bm.optInt("playcount", 0).coerceAtMost(50_000) / 1_000
                            // Prefer osu!standard (mode 0) so red timing points reflect true musical BPM changes rather than mania SV gimmicks
                            var r = (if (modeInt == 0) 200 else 0) + plays
                            if (targetDurationSec > 20 && len > 20) {
                                r -= abs(len - targetDurationSec).coerceAtMost(120)
                            }
                            if (r > bestBmRank) {
                                bestBmRank = r
                                bestBmId = bmId
                                bestBmLen = len
                            }
                        }
                    }
                    cands.add(
                        BpmMath.OsuCandidate(
                            title = o.optString("title"),
                            titleUnicode = o.optString("title_unicode"),
                            artist = o.optString("artist"),
                            artistUnicode = o.optString("artist_unicode"),
                            bpm = bpm,
                            isVetted = vetted,
                            beatmapId = bestBmId,
                            durationSec = bestBmLen,
                        )
                    )
                }
                val picked = BpmMath.pickOsuCandidateResult(title, artist, cands, targetDurationSec) ?: continue
                val lengthAligned = targetDurationSec <= 20 || picked.durationSec <= 20 || abs(picked.durationSec - targetDurationSec) <= 25
                val timeline = if (picked.beatmapId > 0L && lengthAligned) {
                    fetchOsuTimingPoints(picked.beatmapId)
                } else emptyList()
                return BpmResult(picked.bpm, BpmSource.OSU, timeline = timeline, timelineChecked = true)
            } catch (t: Throwable) {
                Log.d(TAG, "osu mirror failed: ${t.message}")
            }
        }
        return null
    }

    /** Streams ONLY the header + `[TimingPoints]` section of `.osu` (~2-4 KB, aborts before `[HitObjects]`) across mirrors. */
    private fun fetchOsuTimingPoints(beatmapId: Long): List<BpmTimingPoint> {
        val urls = listOf(
            "https://osu.direct/api/osu/$beatmapId",
            "https://catboy.best/osu/$beatmapId",
            "https://osu.ppy.sh/osu/$beatmapId",
        )
        for (url in urls) {
            val req = Request.Builder().url(url).header("User-Agent", UA).build()
            val call = apiClient.newCall(req)
            try {
                call.execute().use { r ->
                    if (!r.isSuccessful) return@use
                    val ins = r.body()?.byteStream() ?: return@use
                    val sb = StringBuilder(2048)
                    var inTiming = false
                    var linesRead = 0
                    BufferedReader(InputStreamReader(ins, Charsets.UTF_8), 4096).use { br ->
                        while (linesRead++ < 4000) {
                            val line = br.readLine() ?: break
                            val t = line.trim()
                            if (t.startsWith("[") && t.endsWith("]")) {
                                if (inTiming && t != "[TimingPoints]") {
                                    // Abort stream early so we don't download 60+ KB of [HitObjects]
                                    try { call.cancel() } catch (_: Throwable) { }
                                    break
                                }
                                inTiming = (t == "[TimingPoints]")
                                if (inTiming) sb.append(t).append('\n')
                                continue
                            }
                            if (inTiming) {
                                sb.append(t).append('\n')
                            }
                        }
                    }
                    if (sb.isNotEmpty()) {
                        return BpmMath.parseOsuTimingPoints(sb.toString())
                    }
                }
            } catch (_: Throwable) { }
        }
        return emptyList()
    }

    // ---------------- Tier 2: Streaming-compressed arcade-songs + Taiko Wiki index ----------------

    private fun lookupArcadeIndex(title: String): Pair<Float, String>? {
        val k = BpmMath.normalizeKey(title)
        if (k.length < 2) return null
        if (!arcadeLoaded) loadArcadeIndexFromDisk()
        return synchronized(arcadeIndex) { arcadeIndex[k] }
    }

    private fun isUnmeteredWifi(): Boolean {
        val c = appCtx ?: return false
        return try {
            val cm = c.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
            if (Build.VERSION.SDK_INT >= 16) !Api16Metered.isMetered(cm)
            else @Suppress("DEPRECATION") (cm.activeNetworkInfo?.type == ConnectivityManager.TYPE_WIFI)
        } catch (_: Throwable) { false }
    }

    fun maybeScheduleArcadeRefresh(force: Boolean = false) {
        if (arcadeRefreshing) return
        val f = arcadeIndexFile ?: return
        val age = System.currentTimeMillis() - Prefs.bpmArcadeIndexUpdatedMs
        if (!force && f.isFile && f.length() > 1024L && age in 0L..INDEX_TTL_MS) return
        if (!force && !isUnmeteredWifi()) return
        arcadeRefreshing = true
        pool.execute {
            try {
                refreshArcadeIndexStreaming(f)
            } catch (t: Throwable) {
                Log.d(TAG, "arcade index refresh failed: ${t.message}")
            } finally {
                arcadeRefreshing = false
            }
        }
    }

    private fun refreshArcadeIndexStreaming(target: File) {
        val fresh = HashMap<String, Pair<Float, String>>(4096)
        val streamHttp = Http.client.newBuilder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .build()

        // 1) arcade-songs (maimai / CHUNITHM / SDVX / ONGEKI) via streaming JsonReader (zero OOM on Android 4.x)
        for ((game, url) in ARCADE_SOURCES) {
            try {
                val req = Request.Builder().url(url).header("User-Agent", UA).build()
                streamHttp.newCall(req).execute().use { r ->
                    if (!r.isSuccessful) return@use
                    val ins = r.body()?.byteStream() ?: return@use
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
            } catch (t: Throwable) {
                Log.d(TAG, "arcade-songs $game failed: ${t.message}")
            }
        }

        // 2) Taiko Wiki (/api/v1/song/all) via streaming JsonReader
        try {
            val req = Request.Builder().url(TAIKO_ALL_URL).header("User-Agent", UA).build()
            streamHttp.newCall(req).execute().use { r ->
                if (r.isSuccessful) {
                    val ins = r.body()?.byteStream()
                    if (ins != null) {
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
            }
        } catch (t: Throwable) {
            Log.d(TAG, "taiko.wiki stream failed: ${t.message}")
        }

        if (fresh.isNotEmpty()) {
            synchronized(arcadeIndex) {
                arcadeIndex.clear()
                arcadeIndex.putAll(fresh)
                arcadeLoaded = true
            }
            val tmp = File(target.parentFile, target.name + ".tmp")
            val sb = StringBuilder(fresh.size * 24)
            for ((k, v) in fresh) {
                sb.append(k).append('\t').append(v.first).append('\t').append(v.second).append('\n')
            }
            tmp.writeText(sb.toString(), Charsets.UTF_8)
            tmp.renameTo(target)
            Prefs.bpmArcadeIndexUpdatedMs = System.currentTimeMillis()
        }
    }

    private fun canonicalGameName(raw: String): String = when (raw) {
        "maimai" -> "maimai"
        "CHUNITHM" -> "CHUNITHM"
        "SDVX" -> "SDVX"
        "オンゲキ" -> "オンゲキ"
        "太鼓" -> "太鼓"
        else -> raw
    }

    private fun loadArcadeIndexFromDisk() {
        synchronized(arcadeIndex) {
            if (arcadeLoaded) return
        }
        val f = arcadeIndexFile ?: return
        if (!f.isFile) {
            arcadeLoaded = true
            return
        }
        try {
            val loaded = HashMap<String, Pair<Float, String>>(2048)
            f.forEachLine(Charsets.UTF_8) { line ->
                val t1 = line.indexOf('\t')
                if (t1 > 0) {
                    val t2 = line.indexOf('\t', t1 + 1)
                    if (t2 > t1 + 1) {
                        val bpm = line.substring(t1 + 1, t2).toFloatOrNull()
                        if (bpm != null && bpm in 40f..320f) {
                            loaded[line.substring(0, t1)] = bpm to canonicalGameName(line.substring(t2 + 1))
                        }
                    }
                }
            }
            synchronized(arcadeIndex) {
                arcadeIndex.clear()
                arcadeIndex.putAll(loaded)
                arcadeLoaded = true
            }
        } catch (_: Throwable) { }
    }

    // ---------------- Tier 3: AcousticBrainz (MusicBrainz MBID -> CC0 low-level) ----------------

    private fun fetchAcousticBrainz(title: String, artist: String): BpmResult? {
        // Respect MusicBrainz strict 1 req/sec rate limit
        synchronized(mbRateLock) {
            val waitMs = 1100L - (System.nanoTime() - lastMbCallNs) / 1_000_000L
            if (waitMs > 0L) try { Thread.sleep(waitMs) } catch (_: InterruptedException) { return null }
            lastMbCallNs = System.nanoTime()
        }
        val query = if (artist.isNotEmpty()) "recording:\"$title\" AND artist:\"$artist\"" else "recording:\"$title\""
        val mbRaw = httpString("https://musicbrainz.org/ws/2/recording?query=${enc(query)}&limit=3&fmt=json") ?: return null
        val recs = try { JSONObject(mbRaw).optJSONArray("recordings") } catch (_: Throwable) { null } ?: return null
        for (i in 0 until recs.length()) {
            val o = recs.optJSONObject(i) ?: continue
            val mbid = o.optString("id")
            val rTitle = o.optString("title")
            if (mbid.isEmpty() || !LrcParser.fuzzyMatch(rTitle, title)) continue
            val abRaw = httpString("https://acousticbrainz.org/api/v1/$mbid/low-level?n=0") ?: continue
            val j = try { JSONObject(abRaw) } catch (_: Throwable) { continue }
            val bpm = j.optJSONObject("rhythm")?.optDouble("bpm", 0.0)?.toFloat() ?: 0f
            if (bpm in 40f..320f) {
                val tonal = j.optJSONObject("tonal")
                val keyStr = listOfNotNull(
                    tonal?.optString("key_key")?.takeIf { it.isNotEmpty() },
                    tonal?.optString("key_scale")?.takeIf { it.isNotEmpty() }
                ).joinToString(" ")
                return BpmResult((bpm * 10f).roundToInt() / 10f, BpmSource.ACOUSTIC_BRAINZ, keyStr)
            }
        }
        return null
    }

    // ---------------- Persistence & HTTP helpers ----------------

    private fun putCache(videoId: String, res: BpmResult): BpmResult {
        synchronized(memCache) { memCache[videoId] = res }
        savePersistedCacheAsync()
        return res
    }

    private fun loadPersistedCache() {
        val f = cacheFile ?: return
        if (!f.isFile) return
        try {
            val entries = ArrayList<Pair<String, BpmResult>>()
            f.forEachLine(Charsets.UTF_8) { line ->
                val p = line.split('\t')
                if (p.size >= 3) {
                    val bpm = p[1].toFloatOrNull()
                    val src = try { BpmSource.valueOf(p[2]) } catch (_: Throwable) { null }
                    if (bpm != null && bpm in 40f..320f && src != null) {
                        val timeline = if (p.size >= 5) BpmMath.decodeTimeline(p[4]) else emptyList()
                        val checked = p.size >= 5 || src != BpmSource.OSU
                        entries.add(p[0] to BpmResult(bpm, src, p.getOrNull(3).orEmpty(), timeline = timeline, timelineChecked = checked))
                    }
                }
            }
            synchronized(memCache) {
                for ((k, v) in entries.takeLast(128)) memCache[k] = v
            }
        } catch (_: Throwable) { }
    }

    private fun savePersistedCacheAsync() {
        val f = cacheFile ?: return
        val snap = synchronized(memCache) { memCache.entries.mapNotNull { (k, v) -> if (v != null) k to v else null } }
        try {
            val sb = StringBuilder(snap.size * 48)
            for ((k, v) in snap) {
                sb.append(k).append('\t')
                    .append(v.bpm).append('\t')
                    .append(v.source.name).append('\t')
                    .append(v.key).append('\t')
                    .append(BpmMath.encodeTimeline(v.timeline)).append('\n')
            }
            f.writeText(sb.toString(), Charsets.UTF_8)
        } catch (_: Throwable) { }
    }

    private fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")

    private fun httpString(url: String): String? {
        val req = Request.Builder().url(url).header("User-Agent", UA).build()
        return try {
            apiClient.newCall(req).execute().use { r ->
                if (!r.isSuccessful) return null
                r.body()?.string()
            }
        } catch (_: Throwable) { null }
    }
}

@TargetApi(16)
private object Api16Metered {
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
