package app.soniva.model

import android.content.Context
import app.soniva.Prefs
import app.soniva.net.BpmMath
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToLong
import kotlin.math.sin

/** Camelot Wheel harmonic mixing converter, badge palette, and key-pair compatibility (unit-tested on JVM). */
object CamelotKey {
    data class Compat(val level: Int, val label: String)

    private val CAMELOT_RE = Regex("^([1-9]|1[0-2])([AB])$", RegexOption.IGNORE_CASE)
    private val MINOR_MAP = mapOf(
        "ab" to "1A", "g#" to "1A",
        "eb" to "2A", "d#" to "2A",
        "bb" to "3A", "a#" to "3A",
        "f" to "4A",
        "c" to "5A",
        "g" to "6A",
        "d" to "7A",
        "a" to "8A",
        "e" to "9A",
        "b" to "10A",
        "f#" to "11A", "gb" to "11A",
        "c#" to "12A", "db" to "12A",
    )
    private val MAJOR_MAP = mapOf(
        "b" to "1B", "cb" to "1B",
        "f#" to "2B", "gb" to "2B",
        "db" to "3B", "c#" to "3B",
        "ab" to "4B", "g#" to "4B",
        "eb" to "5B", "d#" to "5B",
        "bb" to "6B", "a#" to "6B",
        "f" to "7B",
        "c" to "8B",
        "g" to "9B",
        "d" to "10B",
        "a" to "11B",
        "e" to "12B",
    )
    // 12 Camelot wheel badge tints (1..12) inspired by DJ/Spotify Mix key pills (3A green, 5A peach-coral, etc.)
    private val WHEEL_COLORS = intArrayOf(
        0xFF56D4C2.toInt(), // 1: Aqua mint
        0xFF5ED6A3.toInt(), // 2: Seafoam green
        0xFF82DB79.toInt(), // 3: Fresh green (3A in Spotify Mix)
        0xFFC8DB69.toInt(), // 4: Lime gold
        0xFFE4A36C.toInt(), // 5: Warm peach-coral (5A in Spotify Mix)
        0xFFEB826B.toInt(), // 6: Coral orange
        0xFFF07398.toInt(), // 7: Rose pink
        0xFFDF7BC8.toInt(), // 8: Orchid magenta
        0xFFB984F0.toInt(), // 9: Lavender violet
        0xFF8A99F5.toInt(), // 10: Periwinkle blue
        0xFF6BB5F5.toInt(), // 11: Sky blue
        0xFF5BC9E6.toInt(), // 12: Cyan
    )

    /** Converts standard musical keys ("C minor", "Am", "F# major", "5A") to Camelot notation ("5A", "8A", "2B"). */
    fun toCamelot(raw: String?): String {
        val s = raw?.trim().orEmpty()
        if (s.isEmpty()) return ""
        CAMELOT_RE.matchEntire(s)?.let { m -> return "${m.groupValues[1]}${m.groupValues[2].uppercase()}" }
        val lower = s.lowercase().replace('♯', '#').replace('♭', 'b').replace(Regex("\\s+"), " ")
        val isMin = lower.contains("minor") || lower.endsWith(" min") || (lower.endsWith("m") && !lower.endsWith("maj"))
        val root = lower
            .replace("major", "").replace("minor", "")
            .replace("maj", "").replace("min", "")
            .trim()
            .let { if (it.endsWith("m")) it.dropLast(1).trim() else it }
        return if (isMin) MINOR_MAP[root].orEmpty() else MAJOR_MAP[root].orEmpty()
    }

    fun parseNumber(code: String): Int = CAMELOT_RE.matchEntire(code.trim())?.groupValues?.get(1)?.toIntOrNull() ?: 0
    fun parseLetter(code: String): Char = CAMELOT_RE.matchEntire(code.trim())?.groupValues?.get(2)?.uppercase()?.firstOrNull() ?: ' '

    fun badgeColor(code: String): Int {
        val n = parseNumber(code)
        return if (n in 1..12) WHEEL_COLORS[n - 1] else 0xFFD99A6C.toInt()
    }

    /** Harmonic wheel distance & compatibility verdict between two Camelot (or musical) keys. */
    fun compatibility(rawA: String?, rawB: String?): Compat? {
        val a = toCamelot(rawA); val b = toCamelot(rawB)
        if (a.isEmpty() || b.isEmpty()) return null
        val na = parseNumber(a); val la = parseLetter(a)
        val nb = parseNumber(b); val lb = parseLetter(b)
        if (na !in 1..12 || nb !in 1..12) return null
        if (na == nb && la == lb) return Compat(3, "完全ハーモニック")
        if (na == nb && la != lb) return Compat(2, "ハーモニック相性◎")
        val cw = (nb - na + 12) % 12
        val ccw = (na - nb + 12) % 12
        val dist = minOf(cw, ccw)
        if (dist == 1 && la == lb) return Compat(2, "ハーモニック相性◎")
        if ((cw == 2 || cw == 7) && la == lb) return Compat(1, "エネルギーUP")
        return Compat(0, "キー差あり")
    }
}

/** Spotify-style transition presets, Volume / EQ / Effects modes, and curve math (unit-tested on JVM). */
object MixPreset {
    const val AUTO = 0
    const val FADE = 1
    const val RISE = 2
    const val BLEND = 3
    const val SLAM = 4
    const val CUT = SLAM // backwards-compatible alias for v1.3.1 saved transitions
    const val WAVE = 5
    const val MELT = 6

    /** Spotify Mix preset strip order. */
    val ORDERED = listOf(AUTO, FADE, RISE, BLEND, WAVE, MELT, SLAM)

    fun label(p: Int): String = when (p) {
        FADE -> "Fade"
        RISE -> "Rise"
        BLEND -> "Blend"
        WAVE -> "Wave"
        MELT -> "Melt"
        SLAM -> "Slam"
        else -> "Auto"
    }

    fun applyTo(preset: Int, base: MixTransition, bpm: Float?): MixTransition = when (preset) {
        FADE -> base.copy(
            preset = FADE,
            curve = MixStyle.FADE,
            eqMode = MixEq.SMOOTH,
            fxMode = MixFx.OFF,
            bars = 4,
            durationMs = MixStyle.barsToMs(4, bpm, fallbackMs = 6_000L),
            enabled = true,
        )
        RISE -> base.copy(
            preset = RISE,
            curve = MixStyle.RISE,
            eqMode = MixEq.BASS_SWAP,
            fxMode = MixFx.LOW_PASS,
            bars = 4,
            durationMs = MixStyle.barsToMs(4, bpm, fallbackMs = 7_000L),
            enabled = true,
        )
        BLEND -> base.copy(
            preset = BLEND,
            curve = MixStyle.BLEND,
            eqMode = MixEq.SMOOTH,
            fxMode = MixFx.OFF,
            bars = 8,
            durationMs = MixStyle.barsToMs(8, bpm, fallbackMs = 10_000L),
            enabled = true,
        )
        WAVE -> base.copy(
            preset = WAVE,
            curve = MixStyle.RISE,
            eqMode = MixEq.MID_SWAP,
            fxMode = MixFx.LOW_PASS,
            bars = 8,
            durationMs = MixStyle.barsToMs(8, bpm, fallbackMs = 11_000L),
            enabled = true,
        )
        MELT -> base.copy(
            preset = MELT,
            curve = MixStyle.BLEND,
            eqMode = MixEq.MID_SWAP,
            fxMode = MixFx.HIGH_PASS,
            bars = 8,
            durationMs = MixStyle.barsToMs(8, bpm, fallbackMs = 11_000L),
            enabled = true,
        )
        SLAM -> base.copy(
            preset = SLAM,
            curve = MixStyle.CUT,
            eqMode = MixEq.START_SWAP,
            fxMode = MixFx.OFF,
            bars = 1,
            durationMs = 300L,
            enabled = true,
        )
        else -> base.copy(
            preset = AUTO,
            curve = MixStyle.RISE,
            eqMode = MixEq.BASS_SWAP,
            fxMode = MixFx.OFF,
            bars = 4,
            durationMs = MixStyle.barsToMs(4, bpm, fallbackMs = 6_500L),
            tempoMatch = true,
            tempoMode = MixTempo.AUTO_WIDE,
            outSpeed = 1f,
            inSpeed = 1f,
            enabled = true,
        )
    }
}

/** Transition-only tempo / playback-speed modes (0.50x .. 2.00x, always landing Track B cleanly back at 1.0x). */
object MixTempo {
    const val OFF = 0
    const val AUTO_NEAR = 1
    const val AUTO_WIDE = 2
    const val DIRECT_BPM = 3
    const val CUSTOM_SPEED = 4

    fun fmtSpeed(s: Float): String {
        val q = ((s.coerceIn(0.50f, 2.00f) * 20f) + 0.5f).toInt() / 20f
        val tenths = q * 10f
        return if (abs(tenths - (tenths + 0.5f).toInt()) < 0.02f) String.format(java.util.Locale.US, "%.1fx", q)
        else String.format(java.util.Locale.US, "%.2fx", q)
    }

    fun shortLabel(mode: Int, outSpd: Float = 1f, inSpd: Float = 1f): String = when (mode) {
        OFF -> "Off"
        AUTO_NEAR -> "自然 ±12%"
        AUTO_WIDE -> "遠BPM自動"
        DIRECT_BPM -> "1:1 BPM"
        else -> if (abs(outSpd - inSpd) < 0.02f) fmtSpeed(outSpd) else "${fmtSpeed(outSpd)}→${fmtSpeed(inSpd)}"
    }
}

object MixEq {
    const val OFF = 0
    const val BASS_SWAP = 1
    const val MID_SWAP = 2
    const val SMOOTH = 3
    const val START_SWAP = 4

    fun label(m: Int): String = when (m) {
        BASS_SWAP -> "End bass swap"
        MID_SWAP -> "Center bass swap"
        START_SWAP -> "Start bass swap"
        SMOOTH -> "Smooth EQ"
        else -> "Off"
    }

    /** Normalized [0..1] visual & DSP outgoing/incoming low-end contour for progress t in [0..1]. */
    fun levelsAt(tRaw: Float, mode: Int): Pair<Float, Float> {
        val t = tRaw.coerceIn(0f, 1f)
        return when (mode) {
            BASS_SWAP -> {
                val outL = if (t < 0.80f) 1f else (1f - (t - 0.80f) / 0.12f).coerceIn(0.08f, 1f)
                val inL = if (t < 0.78f) 0.08f else ((t - 0.78f) / 0.12f).coerceIn(0.08f, 1f)
                outL to inL
            }
            MID_SWAP -> {
                val outL = if (t < 0.45f) 1f else (1f - (t - 0.45f) / 0.12f).coerceIn(0.08f, 1f)
                val inL = if (t < 0.45f) 0.08f else ((t - 0.45f) / 0.12f).coerceIn(0.08f, 1f)
                outL to inL
            }
            START_SWAP -> {
                val outL = if (t < 0.12f) 1f else (1f - (t - 0.12f) / 0.12f).coerceIn(0.08f, 1f)
                val inL = if (t < 0.10f) 0.08f else ((t - 0.10f) / 0.12f).coerceIn(0.08f, 1f)
                outL to inL
            }
            SMOOTH -> (1f - t * 0.86f).coerceIn(0.14f, 1f) to (0.14f + t * 0.86f).coerceIn(0.14f, 1f)
            else -> 1f to 1f
        }
    }
}

object MixFx {
    const val OFF = 0
    const val LOW_PASS = 1
    const val HIGH_PASS = 2
    const val ECHO_FADE = 3

    fun label(m: Int): String = when (m) {
        LOW_PASS -> "Low pass"
        HIGH_PASS -> "High pass"
        ECHO_FADE -> "Echo fade"
        else -> "Off"
    }

    /** Normalized [0..1] visual & DSP filter-openness contour for outgoing / incoming tracks. */
    fun levelsAt(tRaw: Float, mode: Int): Pair<Float, Float> {
        val t = tRaw.coerceIn(0f, 1f)
        return when (mode) {
            LOW_PASS -> {
                // Spotify Rise/Wave shape: incoming sweeps up smoothly to full open mid-phrase; outgoing stays open then dips
                val outF = (0.15f + 0.85f * (1f - (1f - t) * (1f - t))).let { 1f - t * t * 0.86f }.coerceIn(0.14f, 1f)
                val inF = if (t < 0.55f) (0.10f + 0.90f * (t / 0.55f) * (t / 0.55f)) else 1f
                outF to inF.coerceIn(0.10f, 1f)
            }
            HIGH_PASS -> {
                val outF = (1f - sin(t * PI * 0.5).toFloat() * 0.86f).coerceIn(0.14f, 1f)
                val inF = (0.12f + t * t * 0.88f).coerceIn(0.12f, 1f)
                outF to inF
            }
            ECHO_FADE -> {
                val outF = (1f - t * 0.65f).coerceIn(0.35f, 1f)
                val inF = (0.25f + t * 0.75f).coerceIn(0.25f, 1f)
                outF to inF
            }
            else -> 1f to 1f
        }
    }
}

/** Transition styles for user-crafted Setlist mixes (unit-tested on JVM). */
object MixStyle {
    const val FADE = 0
    const val RISE = 1
    const val BLEND = 2
    const val CUT = 3

    fun label(curve: Int): String = when (curve) {
        RISE -> "Rise"
        BLEND -> "Blend"
        CUT -> "Slam"
        else -> "Fade"
    }

    fun volumeLabel(curve: Int): String = when (curve) {
        RISE -> "Overlap"
        BLEND -> "Smooth"
        CUT -> "Slam"
        else -> "Crossfade"
    }

    /** Converts musical bars (4 beats/bar, Spotify 1/2/4/8/12 bars) to milliseconds using BPM when available. */
    fun barsToMs(bars: Int, bpm: Float?, fallbackMs: Long = 6_000L): Long {
        val b = bars.coerceIn(1, 12)
        if (bpm == null || !bpm.isFinite() || bpm !in 40f..320f) {
            return when {
                b <= 1 -> 2_000L
                b == 2 -> 4_000L
                b <= 4 -> fallbackMs
                b <= 8 -> 12_000L
                else -> 18_000L
            }
        }
        val ms = (b * 4.0 * 60_000.0 / bpm).roundToLong()
        return ms.coerceIn(1_000L, 24_000L)
    }

    /** Snaps a track position (ms) to the nearest musical beat grid boundary when BPM is known. */
    fun snapToBeatMs(ms: Long, bpm: Float?): Long {
        if (bpm == null || !bpm.isFinite() || bpm !in 40f..320f) return ms.coerceAtLeast(0L)
        val beatMs = 60_000.0 / bpm
        val beats = (ms.coerceAtLeast(0L) / beatMs).roundToLong()
        return (beats * beatMs).roundToLong().coerceAtLeast(0L)
    }

    fun effectiveDurationMs(tr: MixTransition): Long = when (tr.curve) {
        CUT -> 300L
        BLEND -> tr.durationMs.coerceIn(4_000L, 24_000L)
        else -> tr.durationMs.coerceIn(500L, 24_000L)
    }

    /** Computes exact trigger timestamp on Track A: uses custom outStartMs when set, else trackEndMs - fadeDur. */
    fun computeTriggerMs(tr: MixTransition, trackEndMs: Long): Long {
        val fadeMs = effectiveDurationMs(tr)
        if (trackEndMs <= 1_500L) return 0L
        return if (tr.outStartMs >= 0L) {
            tr.outStartMs.coerceIn(500L, (trackEndMs - 400L).coerceAtLeast(500L))
        } else {
            (trackEndMs - fadeMs).coerceAtLeast(500L)
        }
    }

    /** Returns (outgoingGain, incomingGain) in [0..1] for progress t in [0..1]. */
    fun computeGains(tRaw: Float, curve: Int): Pair<Float, Float> {
        val t = tRaw.coerceIn(0f, 1f)
        return when (curve) {
            // Spotify Overlap: brings Track B up swiftly early on, holds both tracks strong, then drops Track A cleanly at phrase end
            RISE -> {
                val outG = if (t < 0.84f) 1f else (1f - (t - 0.84f) / 0.16f).coerceIn(0f, 1f)
                val inG = if (t < 0.14f) (t / 0.14f).coerceIn(0f, 1f) else 1f
                outG to inG
            }
            BLEND -> {
                val u = t * t * (3f - 2f * t)
                cos(u * PI * 0.5).toFloat().coerceIn(0f, 1f) to sin(u * PI * 0.5).toFloat().coerceIn(0f, 1f)
            }
            CUT -> (1f - t) to t
            else -> BpmMath.computeCrossfadeGains(t, BpmMath.CURVE_SMOOTH)
        }
    }
}

data class MixTransition(
    /** Timestamp (ms) on Track A where crossfade starts. -1 = auto (durationMs before end of Track A). */
    val outStartMs: Long = -1L,
    /** Timestamp (ms) on Track B where playback enters (e.g. 23_000L = 0:23). */
    val inStartMs: Long = 0L,
    /** Overlap duration in ms (300..24_000). */
    val durationMs: Long = 6_000L,
    val curve: Int = MixStyle.RISE,
    val tempoMatch: Boolean = true,
    val enabled: Boolean = true,
    val preset: Int = MixPreset.AUTO,
    val eqMode: Int = MixEq.BASS_SWAP,
    val fxMode: Int = MixFx.OFF,
    val bars: Int = 4,
    val beatSnap: Boolean = true,
    val tempoMode: Int = MixTempo.AUTO_WIDE,
    val outSpeed: Float = 1.0f,
    val inSpeed: Float = 1.0f,
) {
    fun effectiveTempoMode(): Int = if (!tempoMatch && tempoMode != MixTempo.CUSTOM_SPEED) MixTempo.OFF else tempoMode

    fun toJson(): JSONObject = JSONObject()
        .put("out", outStartMs)
        .put("in", inStartMs)
        .put("dur", durationMs)
        .put("curve", curve)
        .put("bpm", effectiveTempoMode() != MixTempo.OFF)
        .put("on", enabled)
        .put("pre", preset)
        .put("eq", eqMode)
        .put("fx", fxMode)
        .put("bars", bars)
        .put("snap", beatSnap)
        .put("tmode", effectiveTempoMode())
        .put("ospd", outSpeed.toDouble())
        .put("ispd", inSpeed.toDouble())

    companion object {
        fun fromJson(o: JSONObject): MixTransition {
            val curve = o.optInt("curve", MixStyle.FADE).coerceIn(0, 3)
            val defPre = when (curve) { MixStyle.RISE -> MixPreset.RISE; MixStyle.BLEND -> MixPreset.BLEND; MixStyle.CUT -> MixPreset.SLAM; else -> MixPreset.FADE }
            val legacyBpm = o.optBoolean("bpm", true)
            val tmode = if (o.has("tmode")) o.optInt("tmode", MixTempo.AUTO_WIDE).coerceIn(0, 4)
            else if (legacyBpm) MixTempo.AUTO_WIDE else MixTempo.OFF
            val ospd = o.optDouble("ospd", 1.0).toFloat().coerceIn(0.50f, 2.00f)
            val ispd = o.optDouble("ispd", 1.0).toFloat().coerceIn(0.50f, 2.00f)
            return MixTransition(
                outStartMs = o.optLong("out", -1L),
                inStartMs = o.optLong("in", 0L).coerceAtLeast(0L),
                durationMs = o.optLong("dur", 6_000L).coerceIn(300L, 24_000L),
                curve = curve,
                tempoMatch = tmode != MixTempo.OFF,
                enabled = o.optBoolean("on", true),
                preset = o.optInt("pre", defPre).coerceIn(0, 6),
                eqMode = o.optInt("eq", MixEq.OFF).coerceIn(0, 4),
                fxMode = o.optInt("fx", MixFx.OFF).coerceIn(0, 3),
                bars = o.optInt("bars", 4).coerceIn(1, 12),
                beatSnap = o.optBoolean("snap", true),
                tempoMode = tmode,
                outSpeed = ospd,
                inSpeed = ispd,
            )
        }
    }
}

data class Setlist(
    val id: String,
    val title: String,
    val songs: List<Song> = emptyList(),
    /** Key = index of Track A (transitions songs[i] -> songs[i + 1]). */
    val transitions: Map<Int, MixTransition> = emptyMap(),
    val createdAt: Long = System.currentTimeMillis(),
) {
    val thumb: String? get() = songs.firstOrNull { !it.thumb.isNullOrEmpty() }?.thumb

    fun withSongAdded(song: Song): Setlist = copy(songs = songs + song)

    fun withSongRemoved(idx: Int): Setlist {
        if (idx !in songs.indices) return this
        val nextSongs = songs.toMutableList().apply { removeAt(idx) }
        val nextTr = LinkedHashMap<Int, MixTransition>()
        for ((k, v) in transitions) {
            when {
                k < idx - 1 -> nextTr[k] = v
                k > idx -> if (k - 1 < nextSongs.lastIndex) nextTr[k - 1] = v
                // Transitions directly adjacent to the removed track (idx - 1 and idx) are dropped cleanly
            }
        }
        return copy(songs = nextSongs, transitions = nextTr)
    }

    fun withSongMoved(from: Int, to: Int): Setlist {
        if (from !in songs.indices || to !in songs.indices || from == to) return this
        val nextSongs = songs.toMutableList()
        val moved = nextSongs.removeAt(from)
        nextSongs.add(to, moved)
        // Keep transitions only where the exact (fromId, toId) pair stayed consecutive
        val oldPairs = HashMap<Pair<String, String>, MixTransition>()
        for ((k, v) in transitions) {
            val a = songs.getOrNull(k)?.videoId
            val b = songs.getOrNull(k + 1)?.videoId
            if (a != null && b != null) oldPairs[a to b] = v
        }
        val nextTr = LinkedHashMap<Int, MixTransition>()
        for (i in 0 until nextSongs.lastIndex) {
            oldPairs[nextSongs[i].videoId to nextSongs[i + 1].videoId]?.let { nextTr[i] = it }
        }
        return copy(songs = nextSongs, transitions = nextTr)
    }

    fun withTransition(idx: Int, tr: MixTransition?): Setlist {
        val nextTr = LinkedHashMap(transitions)
        if (tr == null) nextTr.remove(idx) else nextTr[idx] = tr
        return copy(transitions = nextTr)
    }

    /** Spotify Mix Guide best practice: orders tracks by ascending BPM (and Camelot wheel proximity within ±4 BPM). */
    fun sortedForMix(bpmById: Map<String, Float>, keyById: Map<String, String> = emptyMap()): Setlist {
        if (songs.size < 2) return this
        val indexed = songs.mapIndexed { i, sg -> Triple(i, sg, bpmById[sg.videoId]) }
        val known = indexed.filter { it.third != null }.sortedWith(
            compareBy<Triple<Int, Song, Float?>> { (it.third!! / 4f).toInt() }
                .thenBy { CamelotKey.parseNumber(CamelotKey.toCamelot(keyById[it.second.videoId])).takeIf { n -> n > 0 } ?: 99 }
                .thenBy { it.third!! }
        )
        val unknown = indexed.filter { it.third == null }
        val nextSongs = (known + unknown).map { it.second }
        val oldPairs = HashMap<Pair<String, String>, MixTransition>()
        for ((k, v) in transitions) {
            val a = songs.getOrNull(k)?.videoId
            val b = songs.getOrNull(k + 1)?.videoId
            if (a != null && b != null) oldPairs[a to b] = v
        }
        val nextTr = LinkedHashMap<Int, MixTransition>()
        for (i in 0 until nextSongs.lastIndex) {
            oldPairs[nextSongs[i].videoId to nextSongs[i + 1].videoId]?.let { nextTr[i] = it }
        }
        return copy(songs = nextSongs, transitions = nextTr)
    }

    /** Applies Spotify-style Auto Mix across all consecutive pairs (choosing Blend / Rise / Fade based on BPM match). */
    fun withAutoMixAll(bpmById: Map<String, Float>): Setlist {
        if (songs.size < 2) return this
        val nextTr = LinkedHashMap<Int, MixTransition>()
        for (i in 0 until songs.lastIndex) {
            val a = bpmById[songs[i].videoId]
            val b = bpmById[songs[i + 1].videoId]
            val refBpm = b ?: a
            val existing = transitions[i]
            val preset = when {
                a != null && b != null && abs(a - b) <= 3f -> MixPreset.BLEND
                a != null && b != null && BpmMath.resolveMixTempoPlan(a, b, MixTempo.AUTO_WIDE) != null -> MixPreset.AUTO
                else -> MixPreset.FADE
            }
            val base = existing ?: MixTransition()
            nextTr[i] = MixPreset.applyTo(preset, base, refBpm).copy(preset = MixPreset.AUTO)
        }
        return copy(transitions = nextTr)
    }

    fun toJson(): JSONObject {
        val sArr = JSONArray().apply { songs.forEach { put(it.toJson()) } }
        val tObj = JSONObject().apply { transitions.forEach { (k, v) -> put(k.toString(), v.toJson()) } }
        return JSONObject()
            .put("id", id)
            .put("title", title)
            .put("songs", sArr)
            .put("tr", tObj)
            .put("at", createdAt)
    }

    companion object {
        fun fromJson(o: JSONObject): Setlist {
            val sArr = o.optJSONArray("songs")
            val songs = ArrayList<Song>()
            if (sArr != null) {
                for (i in 0 until sArr.length()) {
                    sArr.optJSONObject(i)?.let { songs.add(Song.fromJson(it)) }
                }
            }
            val tr = LinkedHashMap<Int, MixTransition>()
            val tObj = o.optJSONObject("tr")
            if (tObj != null) {
                val keys = tObj.keys()
                while (keys.hasNext()) {
                    val kStr = keys.next()
                    val idx = kStr.toIntOrNull() ?: continue
                    tObj.optJSONObject(kStr)?.let { tr[idx] = MixTransition.fromJson(it) }
                }
            }
            return Setlist(
                id = o.optString("id"),
                title = o.optString("title", "セットリスト"),
                songs = songs,
                transitions = tr,
                createdAt = o.optLong("at", 0L),
            )
        }
    }
}

/** Local persistent store for user-created Setlists (supports mixing YTM + SoundCloud tracks freely). */
object SetlistStore {
    @Volatile private var storeFile: File? = null
    private val lock = Any()
    private var cache: MutableList<Setlist>? = null

    fun init(ctx: Context) {
        initFile(File(ctx.filesDir, "setlists.json"))
    }

    internal fun initFile(file: File) {
        synchronized(lock) {
            storeFile = file
            cache = null
        }
    }

    private fun loadLocked(): MutableList<Setlist> {
        cache?.let { return it }
        val list = ArrayList<Setlist>()
        val f = storeFile
        if (f != null && f.isFile) {
            try {
                val arr = JSONArray(f.readText(Charsets.UTF_8))
                for (i in 0 until arr.length()) {
                    arr.optJSONObject(i)?.let { sl ->
                        if (sl.optString("id").isNotEmpty()) list.add(Setlist.fromJson(sl))
                    }
                }
            } catch (_: Throwable) { }
        }
        cache = list
        return list
    }

    private fun persistLocked(list: List<Setlist>) {
        val f = storeFile ?: return
        try {
            f.parentFile?.mkdirs()
            val arr = JSONArray().apply { list.forEach { put(it.toJson()) } }
            val tmp = File(f.parentFile, "${f.name}.tmp")
            tmp.writeText(arr.toString(), Charsets.UTF_8)
            if (!tmp.renameTo(f)) {
                f.writeText(arr.toString(), Charsets.UTF_8)
                tmp.delete()
            }
        } catch (_: Throwable) { }
    }

    fun list(): List<Setlist> = synchronized(lock) { loadLocked().toList() }

    fun get(id: String?): Setlist? = if (id.isNullOrEmpty()) null else synchronized(lock) { loadLocked().firstOrNull { it.id == id } }

    fun create(title: String, initialSongs: List<Song> = emptyList()): Setlist = synchronized(lock) {
        val list = loadLocked()
        val id = "sl_${System.currentTimeMillis()}_${(Math.random() * 10000).toInt()}"
        val sl = Setlist(id = id, title = title.trim().ifEmpty { "新しいセットリスト" }, songs = initialSongs)
        list.add(0, sl)
        persistLocked(list)
        sl
    }

    fun save(sl: Setlist): Setlist = synchronized(lock) {
        val list = loadLocked()
        val idx = list.indexOfFirst { it.id == sl.id }
        if (idx >= 0) list[idx] = sl else list.add(0, sl)
        persistLocked(list)
        sl
    }

    fun addSong(id: String, song: Song): Setlist? = synchronized(lock) {
        val list = loadLocked()
        val idx = list.indexOfFirst { it.id == id }
        if (idx < 0) return@synchronized null
        val updated = list[idx].withSongAdded(song)
        list[idx] = updated
        persistLocked(list)
        updated
    }

    fun delete(id: String): Boolean = synchronized(lock) {
        val list = loadLocked()
        val removed = list.removeAll { it.id == id }
        if (removed) persistLocked(list)
        removed
    }
}

/** Pinned Playlist or Setlist shown directly above Speed Dial on the Home tab. */
data class PinnedItem(
    val id: String,
    val title: String,
    val subtitle: String,
    val thumb: String?,
    val isSetlist: Boolean,
    val browseId: String = "",
    val playlistId: String? = null,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("title", title)
        .put("sub", subtitle)
        .put("thumb", thumb ?: "")
        .put("sl", isSetlist)
        .put("bid", browseId)
        .put("pid", playlistId ?: "")

    companion object {
        fun fromJson(o: JSONObject) = PinnedItem(
            id = o.optString("id"),
            title = o.optString("title"),
            subtitle = o.optString("sub"),
            thumb = o.optString("thumb").ifEmpty { null },
            isSetlist = o.optBoolean("sl", false),
            browseId = o.optString("bid"),
            playlistId = o.optString("pid").ifEmpty { null },
        )

        fun fromPlaylist(p: Playlist): PinnedItem {
            val norm = (p.watchPlaylistId ?: p.browseId).removePrefix("VL").ifEmpty { p.browseId }
            return PinnedItem(
                id = "pl:$norm",
                title = p.title,
                subtitle = p.subtitle.ifEmpty { "プレイリスト" },
                thumb = p.thumb,
                isSetlist = false,
                browseId = p.browseId,
                playlistId = p.watchPlaylistId,
            )
        }

        fun fromSetlist(sl: Setlist) = PinnedItem(
            id = "sl:${sl.id}",
            title = sl.title,
            subtitle = "セットリスト • ${sl.songs.size}曲",
            thumb = sl.thumb,
            isSetlist = true,
            browseId = sl.id,
            playlistId = null,
        )
    }
}

object PinnedStore {
    internal fun parseJson(raw: String): MutableList<PinnedItem> {
        val out = ArrayList<PinnedItem>()
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                arr.optJSONObject(i)?.let { o ->
                    val it = PinnedItem.fromJson(o)
                    if (it.id.isNotEmpty() && it.title.isNotEmpty()) out.add(it)
                }
            }
        } catch (_: Throwable) { }
        return out
    }

    internal fun toJson(items: List<PinnedItem>): String =
        JSONArray().apply { items.forEach { put(it.toJson()) } }.toString()

    fun list(): List<PinnedItem> = parseJson(Prefs.pinnedItemsJson)

    fun isPinned(id: String): Boolean = list().any { it.id == id }

    fun pin(item: PinnedItem) {
        val cur = parseJson(Prefs.pinnedItemsJson).filterNot { it.id == item.id }.toMutableList()
        cur.add(0, item)
        Prefs.pinnedItemsJson = toJson(cur.take(12))
    }

    fun unpin(id: String): Boolean {
        val cur = parseJson(Prefs.pinnedItemsJson)
        val removed = cur.removeAll { it.id == id }
        if (removed) Prefs.pinnedItemsJson = toJson(cur)
        return removed
    }

    fun toggle(item: PinnedItem): Boolean {
        return if (isPinned(item.id)) { unpin(item.id); false } else { pin(item); true }
    }

    fun syncSetlistMeta(sl: Setlist) {
        val cur = parseJson(Prefs.pinnedItemsJson)
        val id = "sl:${sl.id}"
        val idx = cur.indexOfFirst { it.id == id }
        if (idx >= 0) {
            cur[idx] = PinnedItem.fromSetlist(sl)
            Prefs.pinnedItemsJson = toJson(cur)
        }
    }
}
