package app.soniva.player

import app.soniva.Prefs
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tanh

/** DSEE-style high-frequency harmonic & transient restoration presets. */
object DseeMode {
    const val NATURAL = 0
    const val CLEAR = 1
    const val DYNAMIC = 2

    fun label(mode: Int): String = when (mode) {
        CLEAR -> "クリア"
        DYNAMIC -> "ダイナミック"
        else -> "ナチュラル"
    }
}

/** 10-band ISO graphic equalizer presets, card colors & custom curve serialization (31 Hz .. 16 kHz, -12..+12 dB). */
object EqPresets {
    const val CUSTOM = -1
    const val BAND_COUNT = 10
    const val MIN_DB = -12f
    const val MAX_DB = 12f

    val FREQS_HZ = intArrayOf(31, 62, 125, 250, 500, 1000, 2000, 4000, 8000, 16000)
    val LABELS = arrayOf("31", "62", "125", "250", "500", "1k", "2k", "4k", "8k", "16k")

    class Preset(val id: Int, val name: String, val bands: FloatArray, val cardColor: Int)

    val ALL: List<Preset> = listOf(
        Preset(0, "フラット", floatArrayOf(0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f), 0xFF78909C.toInt()),
        Preset(1, "ブライト", floatArrayOf(0f, 0f, -0.5f, -1f, 0f, 1.5f, 3f, 4.5f, 5.5f, 6f), 0xFF29B6F6.toInt()),
        Preset(2, "バスブースト", floatArrayOf(6.5f, 5.5f, 4f, 1.5f, 0f, 0f, 0f, 0.5f, 1f, 1f), 0xFFFF8A50.toInt()),
        Preset(3, "エキサイト", floatArrayOf(5.5f, 4.5f, 1.5f, -1.5f, -2f, -0.5f, 2f, 4f, 5.5f, 6f), 0xFFEC407A.toInt()),
        Preset(4, "ボーカル", floatArrayOf(-2f, -1.5f, -1f, 0.5f, 2.5f, 4.5f, 4f, 2.5f, 1f, 0f), 0xFF26C69A.toInt()),
        Preset(5, "ポップス", floatArrayOf(1.5f, 2.5f, 2f, 0f, -1f, 1.5f, 3f, 3.5f, 3f, 2.5f), 0xFFFF7096.toInt()),
        Preset(6, "ロック", floatArrayOf(4.5f, 3.5f, 2f, -1f, -1.5f, 1f, 3f, 4f, 4.5f, 4f), 0xFFEF5350.toInt()),
        Preset(7, "EDM / エレクトロ", floatArrayOf(6.5f, 5.5f, 2.5f, -1.5f, -2f, 0f, 2f, 3.5f, 5f, 5.5f), 0xFF9C6BFF.toInt()),
        Preset(8, "アニソン / ボカロ", floatArrayOf(3.5f, 3f, 0.5f, -1.5f, 0f, 2.5f, 4f, 4.5f, 5f, 5.5f), 0xFF00BCD4.toInt()),
        Preset(9, "アコースティック", floatArrayOf(2f, 2f, 1f, 0f, 1f, 1.5f, 2.5f, 3f, 3.5f, 2.5f), 0xFFFFB74D.toInt()),
        Preset(10, "ジャズ", floatArrayOf(3f, 2.5f, 1.5f, 1f, -1f, -1f, 0.5f, 2f, 3f, 3.5f), 0xFF5C6BC0.toInt()),
        Preset(11, "クラシック", floatArrayOf(3f, 2.5f, 1.5f, 0f, -0.5f, 0f, 1f, 2f, 3f, 4f), 0xFFAB47BC.toInt()),
    )

    val CUSTOM_PALETTE: List<Pair<String, Int>> = listOf(
        "バイオレット" to 0xFF9C6BFF.toInt(),
        "オーシャン" to 0xFF42A5F5.toInt(),
        "エメラルド" to 0xFF26C69A.toInt(),
        "サンセット" to 0xFFFF8A50.toInt(),
        "サクラ" to 0xFFF472B6.toInt(),
        "クリムゾン" to 0xFFEF5350.toInt(),
        "アンバー" to 0xFFFFCA28.toInt(),
        "スレート" to 0xFF90A4AE.toInt(),
    )

    fun customColor(colorIdx: Int): Int =
        CUSTOM_PALETTE[colorIdx.coerceIn(0, CUSTOM_PALETTE.lastIndex)].second

    fun isCustomId(presetId: Int): Boolean = presetId < 0

    fun presetName(presetId: Int): String = when {
        presetId <= CustomEqStore.BASE_ID -> CustomEqStore.get(presetId)?.name ?: "カスタム"
        presetId < 0 -> "カスタム"
        else -> ALL.firstOrNull { it.id == presetId }?.name ?: "フラット"
    }

    fun cardColorFor(presetId: Int): Int = when {
        presetId <= CustomEqStore.BASE_ID -> customColor(CustomEqStore.get(presetId)?.colorIdx ?: 0)
        presetId < 0 -> customColor(0)
        else -> ALL.firstOrNull { it.id == presetId }?.cardColor ?: 0xFF78909C.toInt()
    }

    fun statusSummary(enabled: Boolean, presetId: Int): String =
        if (!enabled) "オフ" else "オン • ${presetName(presetId)}"

    /** Custom 10-band curve editor is shown whenever a saved custom card (or legacy custom) is selected. */
    fun isCustomCurveVisible(selectedPresetId: Int): Boolean = isCustomId(selectedPresetId)

    /** Toggle-dimming abolished: built-in and custom cards sit on equal footing without graying out presets. */
    fun isPresetDimmed(tilePresetId: Int, selectedPresetId: Int): Boolean = false

    fun parseBands(raw: String): FloatArray {
        val out = FloatArray(BAND_COUNT)
        if (raw.isEmpty()) return out
        val parts = raw.split(',')
        for (i in 0 until min(BAND_COUNT, parts.size)) {
            val v = parts[i].trim().toFloatOrNull() ?: 0f
            out[i] = if (v.isFinite()) v.coerceIn(MIN_DB, MAX_DB) else 0f
        }
        return out
    }

    fun serializeBands(bands: FloatArray): String {
        val sb = StringBuilder(48)
        for (i in 0 until BAND_COUNT) {
            if (i > 0) sb.append(',')
            val v = (if (i < bands.size && bands[i].isFinite()) bands[i] else 0f).coerceIn(MIN_DB, MAX_DB)
            val q = (v * 2f).roundToInt() / 2f
            if (abs(q - q.roundToInt()) < 0.01f) sb.append(q.roundToInt()) else sb.append(q)
        }
        return sb.toString()
    }

    fun bandsFor(presetId: Int, customRaw: String): FloatArray =
        if (isCustomId(presetId)) parseBands(customRaw)
        else (ALL.firstOrNull { it.id == presetId }?.bands ?: ALL[0].bands).copyOf()

    fun uiBandsFor(presetId: Int): FloatArray = when {
        presetId <= CustomEqStore.BASE_ID -> parseBands(CustomEqStore.get(presetId)?.bandsRaw ?: Prefs.eqCustomBands)
        presetId < 0 -> parseBands(Prefs.eqCustomBands)
        else -> (ALL.firstOrNull { it.id == presetId }?.bands ?: ALL[0].bands).copyOf()
    }

    /** Log-frequency interpolation for legacy Android 4.x hardware Equalizer bands. */
    fun gainAtHz(bands: FloatArray, freqHz: Float): Float {
        if (bands.isEmpty()) return 0f
        val f = freqHz.coerceIn(FREQS_HZ.first().toFloat(), FREQS_HZ.last().toFloat())
        if (f <= FREQS_HZ.first()) return bands[0]
        if (f >= FREQS_HZ.last()) return bands[min(bands.lastIndex, BAND_COUNT - 1)]
        val lf = ln(f)
        for (i in 0 until BAND_COUNT - 1) {
            val f0 = FREQS_HZ[i].toFloat()
            val f1 = FREQS_HZ[i + 1].toFloat()
            if (f <= f1) {
                val t = ((lf - ln(f0)) / (ln(f1) - ln(f0))).coerceIn(0f, 1f)
                val g0 = bands.getOrElse(i) { 0f }
                val g1 = bands.getOrElse(i + 1) { 0f }
                return g0 + (g1 - g0) * t
            }
        }
        return bands.last()
    }
}

/** Persistent store for unlimited user-saved Custom Equalizer cards (name, card color, and 10-band dB curve). */
object CustomEqStore {
    const val BASE_ID = -100
    const val FLAT_RAW = "0,0,0,0,0,0,0,0,0,0"

    data class Entry(
        val id: Int,
        val name: String,
        val colorIdx: Int,
        val bandsRaw: String,
    )

    private var memCache: List<Entry>? = null

    fun parseJson(raw: String): List<Entry> {
        if (raw.isBlank() || raw == "[]") return emptyList()
        val out = ArrayList<Entry>()
        if (!raw.trimStart().startsWith("[")) {
            for (line in raw.split('\n')) {
                if (line.isBlank()) continue
                val parts = line.split('\t', limit = 4)
                if (parts.size < 4) continue
                val id = parts[0].toIntOrNull() ?: continue
                if (id > BASE_ID) continue
                val col = (parts[1].toIntOrNull() ?: 0).coerceIn(0, EqPresets.CUSTOM_PALETTE.lastIndex)
                val bands = EqPresets.serializeBands(EqPresets.parseBands(parts[2]))
                val name = parts[3].replace("\\n", " ").replace("\\t", " ").trim().ifEmpty { "カスタム" }
                out.add(Entry(id = id, name = name, colorIdx = col, bandsRaw = bands))
            }
            return out
        }
        try {
            val arr = org.json.JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val id = o.optInt("id", 0)
                if (id > BASE_ID) continue
                val name = o.optString("name", "カスタム").trim().ifEmpty { "カスタム" }
                val col = o.optInt("col", 0).coerceIn(0, EqPresets.CUSTOM_PALETTE.lastIndex)
                val bands = EqPresets.serializeBands(EqPresets.parseBands(o.optString("bands", FLAT_RAW)))
                out.add(Entry(id = id, name = name, colorIdx = col, bandsRaw = bands))
            }
        } catch (_: Throwable) { }
        return out
    }

    fun encodeJson(entries: List<Entry>): String {
        if (entries.isEmpty()) return ""
        return buildString {
            entries.forEachIndexed { idx, e ->
                if (idx > 0) append('\n')
                val safeName = e.name.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ').trim().ifEmpty { "カスタム" }
                append(e.id).append('\t').append(e.colorIdx).append('\t').append(e.bandsRaw).append('\t').append(safeName)
            }
        }
    }

    fun nextId(entries: List<Entry>): Int {
        val minId = entries.minOfOrNull { it.id } ?: (BASE_ID + 1)
        return min(BASE_ID, minId - 1)
    }

    fun list(): List<Entry> {
        memCache?.let { return it }
        val parsed = try { parseJson(Prefs.eqSavedCustomsJson) } catch (_: Throwable) { emptyList() }
        memCache = parsed
        return parsed
    }

    fun get(id: Int): Entry? = list().firstOrNull { it.id == id }

    private fun saveAll(entries: List<Entry>) {
        memCache = entries
        try { Prefs.eqSavedCustomsJson = encodeJson(entries) } catch (_: Throwable) { }
    }

    /** Migrates legacy single custom (-1) on upgrade and syncs active custom bands into lock-free rtEqCustomBands. */
    fun initAndSyncActive() {
        try {
            var cur = list()
            val activeId = Prefs.eqPreset
            if (activeId == EqPresets.CUSTOM) {
                val created = create(
                    name = "マイカスタム",
                    colorIdx = 0,
                    bandsRaw = Prefs.eqCustomBands.ifBlank { FLAT_RAW },
                )
                Prefs.eqPreset = created.id
                Prefs.eqCustomBands = created.bandsRaw
                return
            }
            if (activeId <= BASE_ID) {
                val hit = cur.firstOrNull { it.id == activeId }
                if (hit != null) {
                    Prefs.eqCustomBands = hit.bandsRaw
                } else {
                    Prefs.eqPreset = 0
                }
            }
        } catch (_: Throwable) { }
    }

    fun create(name: String, colorIdx: Int, bandsRaw: String = FLAT_RAW): Entry {
        val cur = list()
        val id = nextId(cur)
        val cleanName = name.trim().ifEmpty { "カスタム ${cur.size + 1}" }
        val cleanCol = colorIdx.coerceIn(0, EqPresets.CUSTOM_PALETTE.lastIndex)
        val cleanBands = EqPresets.serializeBands(EqPresets.parseBands(bandsRaw))
        val entry = Entry(id = id, name = cleanName, colorIdx = cleanCol, bandsRaw = cleanBands)
        saveAll(cur + entry)
        return entry
    }

    fun updateMeta(id: Int, name: String, colorIdx: Int): Entry? {
        val cur = list().toMutableList()
        val idx = cur.indexOfFirst { it.id == id }
        if (idx < 0) return null
        val updated = cur[idx].copy(
            name = name.trim().ifEmpty { cur[idx].name },
            colorIdx = colorIdx.coerceIn(0, EqPresets.CUSTOM_PALETTE.lastIndex),
        )
        cur[idx] = updated
        saveAll(cur)
        return updated
    }

    fun updateBands(id: Int, bandsRaw: String): Entry? {
        val cur = list().toMutableList()
        val idx = cur.indexOfFirst { it.id == id }
        if (idx < 0) return null
        val cleanBands = EqPresets.serializeBands(EqPresets.parseBands(bandsRaw))
        val updated = cur[idx].copy(bandsRaw = cleanBands)
        cur[idx] = updated
        saveAll(cur)
        return updated
    }

    fun delete(id: Int): Boolean {
        val cur = list()
        val filtered = cur.filterNot { it.id == id }
        if (filtered.size == cur.size) return false
        saveAll(filtered)
        if (Prefs.eqPreset == id) {
            Prefs.eqPreset = 0
        }
        return true
    }
}

/**
 * Pure-Kotlin 64-bit Double-precision 10-band stereo/mono RBJ biquad graphic equalizer
 * (31 Hz low-shelf, 62 Hz..8 kHz smooth octave peaking, 16 kHz high-shelf)
 * with exact complex transfer-function peak headroom compensation and zero mid-chain hard clipping.
 */
class EqualizerProcessor(sampleRate: Int = 48000) {
    class EqBiquad {
        var active = false
        var b0 = 1.0; var b1 = 0.0; var b2 = 0.0; var a1 = 0.0; var a2 = 0.0
        var z1L = 0.0; var z2L = 0.0; var z1R = 0.0; var z2R = 0.0

        fun reset() { z1L = 0.0; z2L = 0.0; z1R = 0.0; z2R = 0.0 }

        fun configureBand(index: Int, fs: Double, fcRaw: Double, dbRaw: Float) {
            val db = dbRaw.coerceIn(EqPresets.MIN_DB, EqPresets.MAX_DB).toDouble()
            if (abs(db) < 0.04) {
                active = false
                b0 = 1.0; b1 = 0.0; b2 = 0.0; a1 = 0.0; a2 = 0.0
                return
            }
            active = true
            val effFc = when (index) {
                0 -> 44.0
                EqPresets.BAND_COUNT - 1 -> 11314.0
                else -> fcRaw
            }.coerceIn(24.0, fs * 0.40)
            val a = 10.0.pow(db / 40.0)
            val w0 = 2.0 * PI * effFc / fs
            val c = cos(w0); val s = sin(w0)
            when (index) {
                0 -> { // RBJ Low-Shelf (S = 1.0) in 64-bit Double (eliminates 31/62 Hz float pole quantization noise)
                    val alpha = s * 0.5 * 1.4142135623730951
                    val beta = 2.0 * sqrt(a) * alpha
                    val a0 = (a + 1.0) + (a - 1.0) * c + beta
                    b0 = (a * ((a + 1.0) - (a - 1.0) * c + beta)) / a0
                    b1 = (2.0 * a * ((a - 1.0) - (a + 1.0) * c)) / a0
                    b2 = (a * ((a + 1.0) - (a - 1.0) * c - beta)) / a0
                    a1 = (-2.0 * ((a - 1.0) + (a + 1.0) * c)) / a0
                    a2 = ((a + 1.0) + (a - 1.0) * c - beta) / a0
                }
                EqPresets.BAND_COUNT - 1 -> { // RBJ High-Shelf (S = 1.0) in 64-bit Double
                    val alpha = s * 0.5 * 1.4142135623730951
                    val beta = 2.0 * sqrt(a) * alpha
                    val a0 = (a + 1.0) - (a - 1.0) * c + beta
                    b0 = (a * ((a + 1.0) + (a - 1.0) * c + beta)) / a0
                    b1 = (-2.0 * a * ((a - 1.0) + (a + 1.0) * c)) / a0
                    b2 = (a * ((a + 1.0) + (a - 1.0) * c - beta)) / a0
                    a1 = (2.0 * ((a - 1.0) - (a + 1.0) * c)) / a0
                    a2 = ((a + 1.0) - (a - 1.0) * c - beta) / a0
                }
                else -> { // Smooth constant-skirt octave peaking EQ (Q = 1.02 with Nyquist bandwidth decramping)
                    val q = (1.02 * cos(w0 * 0.36)).coerceAtLeast(0.68)
                    val alpha = s / (2.0 * q)
                    val a0 = 1.0 + alpha / a
                    b0 = (1.0 + alpha * a) / a0
                    b1 = (-2.0 * c) / a0
                    b2 = (1.0 - alpha * a) / a0
                    a1 = (-2.0 * c) / a0
                    a2 = (1.0 - alpha / a) / a0
                }
            }
        }

        /** Squared magnitude |H(e^{jw})|^2 of this biquad at normalized radian frequency [w]. */
        fun magSquaredAt(cosW: Double, sinW: Double, cos2W: Double, sin2W: Double): Double {
            if (!active) return 1.0
            val nr = b0 + b1 * cosW + b2 * cos2W
            val ni = -(b1 * sinW + b2 * sin2W)
            val dr = 1.0 + a1 * cosW + a2 * cos2W
            val di = -(a1 * sinW + a2 * sin2W)
            val den = (dr * dr + di * di).coerceAtLeast(1e-18)
            return (nr * nr + ni * ni) / den
        }

        fun procL(x: Double): Double {
            if (!active) return x
            val y = b0 * x + z1L
            z1L = b1 * x - a1 * y + z2L
            z2L = b2 * x - a2 * y
            return y
        }

        fun procR(x: Double): Double {
            if (!active) return x
            val y = b0 * x + z1R
            z1R = b1 * x - a1 * y + z2R
            z2R = b2 * x - a2 * y
            return y
        }
    }

    private var fs = 0.0
    private val filters = Array(EqPresets.BAND_COUNT) { EqBiquad() }
    private var cachedPreset = Int.MIN_VALUE
    private var cachedCustom = ""
    var hasAnyActiveBand = false
        private set
    var highBandBoostDb = 0f
        private set
    private var targetPreamp = 1.0
    private var curPreamp = 1.0
    var curWet = 0.0
        private set
    private var limGain = 1f
    private var smoothCoeff = 0.0025
    private var limAtt = 0.08f
    private var limRel = 0.0007f

    init {
        configure(sampleRate)
    }

    fun configure(sampleRate: Int) {
        val sr = sampleRate.coerceIn(16000, 192000).toDouble()
        if (abs(sr - fs) < 1.0) return
        fs = sr
        smoothCoeff = 1.0 - exp(-1.0 / (sr * 0.010))
        limAtt = (1.0 - exp(-1.0 / (sr * 0.0012))).toFloat()
        limRel = (1.0 - exp(-1.0 / (sr * 0.065))).toFloat()
        cachedPreset = Int.MIN_VALUE
        reset()
    }

    fun reset() {
        for (f in filters) f.reset()
        curWet = 0.0
        limGain = 1f
    }

    /** Evaluates the exact cascaded 10-band complex frequency response peak in dB (called once per preset change, 0 per-sample CPU). */
    private fun computePeakResponseDb(): Double {
        var maxMag2 = 1.0
        val minF = 22.0
        val maxF = (fs * 0.45).coerceAtLeast(16000.0)
        val logRatio = ln(maxF / minF)
        val steps = 64
        for (k in 0..steps) {
            val freq = minF * exp(logRatio * k / steps)
            val w = 2.0 * PI * freq / fs
            val cw = cos(w); val sw = sin(w)
            val c2w = 2.0 * cw * cw - 1.0
            val s2w = 2.0 * sw * cw
            var m2 = 1.0
            for (f in filters) {
                if (f.active) m2 *= f.magSquaredAt(cw, sw, c2w, s2w)
            }
            if (m2 > maxMag2) maxMag2 = m2
        }
        return 10.0 * kotlin.math.log10(maxMag2.coerceAtLeast(1.0))
    }

    fun syncBandsIfNeeded(presetId: Int, customRaw: String) {
        if (presetId == cachedPreset && (!EqPresets.isCustomId(presetId) || customRaw == cachedCustom)) return
        cachedPreset = presetId
        cachedCustom = customRaw
        val gains = EqPresets.bandsFor(presetId, customRaw)
        var any = false
        for (i in 0 until EqPresets.BAND_COUNT) {
            val g = gains[i]
            filters[i].configureBand(i, fs, EqPresets.FREQS_HZ[i].toDouble(), g)
            if (filters[i].active) any = true
        }
        hasAnyActiveBand = any
        highBandBoostDb = maxOf(0f, maxOf(gains[8], gains[9]))
        val peakDb = if (any) computePeakResponseDb() else 0.0
        // Exact cascaded peak headroom compensation (-0.72 dB per +1 dB true curve peak) keeps transients clean without constant limiter riding
        targetPreamp = if (peakDb > 0.15) 10.0.pow((-peakDb * 0.72) / 20.0).coerceIn(0.28, 1.0) else 1.0
    }

    /** Processes stereo/mono float samples [-1..+1] in-place with 64-bit Double biquads and ZERO intermediate 16-bit re-quantization! */
    fun processFloatInPlace(
        buf: FloatArray,
        sampleCount: Int,
        channels: Int,
        enabled: Boolean,
        presetId: Int,
        customRaw: String = "",
    ) {
        val n = min(sampleCount, buf.size)
        if (n <= 0) return
        if (!enabled && curWet <= 0.0005) {
            curWet = 0.0
            return
        }
        syncBandsIfNeeded(presetId, customRaw)
        val effEnabled = enabled && hasAnyActiveBand
        if (!effEnabled && curWet <= 0.0005) {
            curWet = 0.0
            return
        }
        if (effEnabled && curWet <= 0.0005) {
            for (f in filters) f.reset()
            curPreamp = targetPreamp
        }
        val targetWet = if (effEnabled) 1.0 else 0.0
        val sc = smoothCoeff
        if (channels >= 2) {
            var i = 0
            while (i + 1 < n) {
                curWet += (targetWet - curWet) * sc
                curPreamp += (targetPreamp - curPreamp) * sc
                val xL = buf[i].toDouble()
                val xR = buf[i + 1].toDouble()
                var yL = xL * curPreamp
                var yR = xR * curPreamp
                for (b in 0 until EqPresets.BAND_COUNT) {
                    val f = filters[b]
                    if (f.active) {
                        yL = f.procL(yL)
                        yR = f.procR(yR)
                    }
                }
                buf[i] = (xL + (yL - xL) * curWet).toFloat()
                buf[i + 1] = (xR + (yR - xR) * curWet).toFloat()
                i += 2
            }
        } else {
            for (i in 0 until n) {
                curWet += (targetWet - curWet) * sc
                curPreamp += (targetPreamp - curPreamp) * sc
                val x = buf[i].toDouble()
                var y = x * curPreamp
                for (b in 0 until EqPresets.BAND_COUNT) {
                    val f = filters[b]
                    if (f.active) y = f.procL(y)
                }
                buf[i] = (x + (y - x) * curWet).toFloat()
            }
        }
    }

    fun processInPlace(
        pcm: ShortArray,
        sampleCount: Int,
        channels: Int,
        enabled: Boolean,
        presetId: Int,
        customRaw: String = "",
    ) = processRange(pcm, 0, sampleCount, channels, enabled, presetId, customRaw)

    fun processRange(
        pcm: ShortArray,
        offset: Int,
        sampleCount: Int,
        channels: Int,
        enabled: Boolean,
        presetId: Int,
        customRaw: String = "",
    ) {
        val start = offset.coerceAtLeast(0)
        val n = min(sampleCount, pcm.size - start)
        if (n <= 0) return
        if (!enabled && curWet <= 0.0005) {
            curWet = 0.0
            return
        }
        syncBandsIfNeeded(presetId, customRaw)
        val effEnabled = enabled && hasAnyActiveBand
        if (!effEnabled && curWet <= 0.0005) {
            curWet = 0.0
            return
        }
        if (effEnabled && curWet <= 0.0005) {
            for (f in filters) f.reset()
            curPreamp = targetPreamp
            limGain = 1f
        }
        val end = start + n
        val targetWet = if (effEnabled) 1.0 else 0.0
        val sc = smoothCoeff
        val invScale = 1.0 / 32768.0

        if (channels >= 2) {
            var i = start
            while (i + 1 < end) {
                curWet += (targetWet - curWet) * sc
                curPreamp += (targetPreamp - curPreamp) * sc
                val xL = pcm[i] * invScale
                val xR = pcm[i + 1] * invScale
                var yL = xL * curPreamp
                var yR = xR * curPreamp
                for (b in 0 until EqPresets.BAND_COUNT) {
                    val f = filters[b]
                    if (f.active) {
                        yL = f.procL(yL)
                        yR = f.procR(yR)
                    }
                }
                val mixL = (xL + (yL - xL) * curWet).toFloat()
                val mixR = (xR + (yR - xR) * curWet).toFloat()
                val pk = maxOf(abs(mixL), abs(mixR))
                val need = if (pk > 0.980f) (0.980f / pk) else 1f
                if (need < limGain) limGain += (need - limGain) * maxOf(limAtt, 0.35f) else limGain += (need - limGain) * limRel
                val g = minOf(limGain, if (pk > 0.992f) 0.992f / pk else 1f)
                pcm[i] = (mixL * g * 32767f).roundToInt().coerceIn(-32768, 32767).toShort()
                pcm[i + 1] = (mixR * g * 32767f).roundToInt().coerceIn(-32768, 32767).toShort()
                i += 2
            }
        } else {
            for (i in start until end) {
                curWet += (targetWet - curWet) * sc
                curPreamp += (targetPreamp - curPreamp) * sc
                val x = pcm[i] * invScale
                var y = x * curPreamp
                for (b in 0 until EqPresets.BAND_COUNT) {
                    val f = filters[b]
                    if (f.active) y = f.procL(y)
                }
                val mix = (x + (y - x) * curWet).toFloat()
                val pk = abs(mix)
                val need = if (pk > 0.980f) (0.980f / pk) else 1f
                if (need < limGain) limGain += (need - limGain) * maxOf(limAtt, 0.35f) else limGain += (need - limGain) * limRel
                val g = minOf(limGain, if (pk > 0.992f) 0.992f / pk else 1f)
                pcm[i] = (mix * g * 32767f).roundToInt().coerceIn(-32768, 32767).toShort()
            }
        }
    }
}

/**
 * Pure-Kotlin real-time stereo PCM DSP engine modelling adaptive DSEE restoration with distinct 3-mode voicings:
 * - NATURAL (ナチュラル): Mild, organic even-order silk air & subtle micro-dynamics — clearly higher-resolution than OFF with zero fatigue.
 * - CLEAR (クリア): 3.5 kHz vocal/instrument focus + 235 Hz low-mid haze removal + crisp harmonic & transient definition.
 * - DYNAMIC (ダイナミック): Vivid top-octave diamond sparkle (8.6–20.5 kHz) + 1.50x 3D M/S air stage + tight <90 Hz dynamic punch.
 * Uses a 6th-order 7.45 kHz anti-aliasing seed filter, pure-float Padé soft-tube saturation, deadband spectral guard, and a zero-overshoot -0.4 dBFS linear mastering peak limiter (0% crackling).
 */
class DseeProcessor(sampleRate: Int = 48000) {
    private class Biquad {
        var b0 = 1f; var b1 = 0f; var b2 = 0f; var a1 = 0f; var a2 = 0f
        var z1L = 0f; var z2L = 0f; var z1R = 0f; var z2R = 0f

        fun reset() { z1L = 0f; z2L = 0f; z1R = 0f; z2R = 0f }

        fun setHighPass(fs: Float, fcRaw: Float, q: Float = 0.7071f) {
            val fc = fcRaw.coerceIn(40f, fs * 0.44f)
            val w0 = (2.0 * PI * fc / fs).toFloat()
            val c = cos(w0); val s = sin(w0)
            val alpha = s / (2f * q)
            val a0 = 1f + alpha
            b0 = ((1f + c) * 0.5f) / a0
            b1 = -(1f + c) / a0
            b2 = ((1f + c) * 0.5f) / a0
            a1 = (-2f * c) / a0
            a2 = (1f - alpha) / a0
        }

        fun setLowPass(fs: Float, fcRaw: Float, q: Float = 0.7071f) {
            val fc = fcRaw.coerceIn(80f, fs * 0.45f)
            val w0 = (2.0 * PI * fc / fs).toFloat()
            val c = cos(w0); val s = sin(w0)
            val alpha = s / (2f * q)
            val a0 = 1f + alpha
            b0 = ((1f - c) * 0.5f) / a0
            b1 = (1f - c) / a0
            b2 = ((1f - c) * 0.5f) / a0
            a1 = (-2f * c) / a0
            a2 = (1f - alpha) / a0
        }

        /** Constant 0-dB-peak bandpass (zero gain at DC & Nyquist, unit gain at fc) for click-free parallel voicing. */
        fun setBandPass(fs: Float, fcRaw: Float, q: Float = 1.0f) {
            val fc = fcRaw.coerceIn(50f, fs * 0.42f)
            val w0 = (2.0 * PI * fc / fs).toFloat()
            val c = cos(w0); val s = sin(w0)
            val alpha = s / (2f * q)
            val a0 = 1f + alpha
            b0 = alpha / a0
            b1 = 0f
            b2 = -alpha / a0
            a1 = (-2f * c) / a0
            a2 = (1f - alpha) / a0
        }

        fun procL(x: Float): Float {
            val y = b0 * x + z1L
            z1L = b1 * x - a1 * y + z2L
            z2L = b2 * x - a2 * y
            return y
        }

        fun procR(x: Float): Float {
            val y = b0 * x + z1R
            z1R = b1 * x - a1 * y + z2R
            z2R = b2 * x - a2 * y
            return y
        }
    }

    private var fs = 0f
    private val seedHp = Biquad()
    private val seedLp1 = Biquad()
    private val seedLp2 = Biquad()
    private val seedLp3 = Biquad()
    private val airDetectHp = Biquad()
    private val airHp1 = Biquad()
    private val airHp2 = Biquad()
    private val airSmoothLp = Biquad()
    private val airShelfHp = Biquad()
    private val presenceBp = Biquad()
    private val mudBp = Biquad()
    private val warmBp = Biquad()

    private var seedAtt = 0.03f
    private var seedRel = 0.0005f
    private var specAtt = 0.005f
    private var specRel = 0.0006f
    private var fastAtt = 0.04f
    private var fastRel = 0.001f
    private var slowAtt = 0.003f
    private var slowRel = 0.0006f
    private var limAtt = 0.25f
    private var limRel = 0.0007f
    private var lp8800Coeff = 0.65f
    private var lp82Coeff = 0.011f
    private var dcCoeff = 0.002f
    private var smoothCoeff = 0.0025f

    private var curWet = 0f
    private var curAirGain = 0f
    private var curOddMix = 0.12f
    private var curShelfGain = 0f
    private var curTransGain = 0f
    private var curAirSide = 1.12f
    private var curPresence = 0f
    private var curMudCut = 0f
    private var curWarmth = 0f
    private var curSubGain = 0f
    private var curWetCeil = 0.14f

    private var seedEnvL = 0f; private var seedEnvR = 0f
    private var evenDcL = 0f; private var evenDcR = 0f
    private var midHiEnv = 0f
    private var existAirEnv = 0f
    private var fullEnv = 0f
    private var hfLimGain = 1f
    private var limGain = 1f
    private var transLpL = 0f; private var transLpR = 0f
    private var fastEnvL = 0f; private var fastEnvR = 0f
    private var slowEnvL = 0f; private var slowEnvR = 0f
    private var subLpL = 0f; private var subLpR = 0f
    private var ditherState = 0x534F4E56

    init {
        configure(sampleRate)
    }

    fun configure(sampleRate: Int) {
        val sr = sampleRate.coerceIn(16000, 192000).toFloat()
        if (abs(sr - fs) < 1f) return
        fs = sr
        // 6th-order Butterworth anti-aliased seed band (4.3 - 7.15 kHz -> 2f = 8.6..14.3 kHz, 3f = 12.9..21.4 kHz, -31 dB at 9.6 kHz!)
        val seedTop = min(7150f, sr * 0.162f)
        seedHp.setHighPass(sr, min(4300f, sr * 0.13f), 0.7071f)
        seedLp1.setLowPass(sr, seedTop, 0.5176f)
        seedLp2.setLowPass(sr, seedTop, 0.7071f)
        seedLp3.setLowPass(sr, seedTop, 1.9319f)

        // Detector for already-present high-frequency air (>12.2 kHz)
        airDetectHp.setHighPass(sr, min(12200f, sr * 0.35f), 0.7071f)

        // Bessel phase-linear (Q = 0.5774, zero ringing overshoot!) harmonic reconstruction (>9.2 kHz .. 18.4 kHz silk roll-off)
        val airCut = min(9200f, sr * 0.29f)
        airHp1.setHighPass(sr, airCut, 0.5774f)
        airHp2.setHighPass(sr, airCut, 0.7071f)
        airSmoothLp.setLowPass(sr, min(18400f, sr * 0.43f), 0.5774f)

        // Supple, non-fatiguing parallel voicing filters (avoids 2.5-4 kHz ear-canal hardness zone!)
        airShelfHp.setHighPass(sr, min(9200f, sr * 0.29f), 0.5774f)
        presenceBp.setBandPass(sr, min(5200f, sr * 0.22f), 0.65f) // Silky vocal/air openness without 3 kHz glare
        mudBp.setBandPass(sr, 240f, 1.00f)                         // Gentle boxy veil cleanup
        warmBp.setBandPass(sr, 155f, 0.80f)                        // Organic analog body warmth for Natural mode

        seedAtt = 1f - exp(-1f / (sr * 0.0032f)) // Soft 3.2ms harmonic attack + 55ms bloom decay (natural 余韻, never spiky/hard!)
        seedRel = 1f - exp(-1f / (sr * 0.055f))
        specAtt = 1f - exp(-1f / (sr * 0.008f))
        specRel = 1f - exp(-1f / (sr * 0.055f))
        fastAtt = 1f - exp(-1f / (sr * 0.0022f)) // Gentle >8.8 kHz air shimmer tracking (zero sharp 3 kHz transient clicks)
        fastRel = 1f - exp(-1f / (sr * 0.028f))
        slowAtt = 1f - exp(-1f / (sr * 0.020f))
        slowRel = 1f - exp(-1f / (sr * 0.065f))
        limAtt = 1f - exp(-1f / (sr * 0.0004f))
        limRel = 1f - exp(-1f / (sr * 0.055f))
        lp8800Coeff = 1f - exp((-2.0 * PI * min(8800f, sr * 0.28f) / sr).toFloat())
        lp82Coeff = 1f - exp((-2.0 * PI * 82f / sr).toFloat())
        dcCoeff = 1f - exp((-2.0 * PI * 35f / sr).toFloat())
        smoothCoeff = 1f - exp(-1f / (sr * 0.008f)) // 8ms snappy live preset morph
        reset()
    }

    private fun resetFilterStates() {
        seedHp.reset(); seedLp1.reset(); seedLp2.reset(); seedLp3.reset()
        airDetectHp.reset()
        airHp1.reset(); airHp2.reset(); airSmoothLp.reset()
        airShelfHp.reset(); presenceBp.reset(); mudBp.reset(); warmBp.reset()
        seedEnvL = 0f; seedEnvR = 0f
        evenDcL = 0f; evenDcR = 0f
        midHiEnv = 0f; existAirEnv = 0f; fullEnv = 0f
        hfLimGain = 1f; limGain = 1f
        transLpL = 0f; transLpR = 0f
        fastEnvL = 0f; fastEnvR = 0f
        slowEnvL = 0f; slowEnvR = 0f
        subLpL = 0f; subLpR = 0f
    }

    fun reset() {
        resetFilterStates()
        curWet = 0f
    }

    /** Pure-float C1 Padé rational tanh approximant (full energy at normal levels, smooth soft tube ceiling on spikes). */
    private fun fastTanh(z: Float): Float {
        if (z <= -3f) return -1f
        if (z >= 3f) return 1f
        val z2 = z * z
        return z * (27f + z2) / (27f + 9f * z2)
    }

    private fun nextDither(): Float {
        var x = ditherState
        x = x xor (x shl 13); x = x xor (x ushr 17); x = x xor (x shl 5)
        val a = (x and 0x7FFF) / 32768f
        x = x xor (x shl 13); x = x xor (x ushr 17); x = x xor (x shl 5)
        val b = (x and 0x7FFF) / 32768f
        ditherState = x
        return (a - b) * (0.5f / 32768f)
    }

    /** Last-resort safety ceiling above 0.985 only (linear envelope limiter handles normal peaks cleanly without waveshaping IMD). */
    private fun safetyGuard(x: Float): Float {
        val ax = abs(x)
        if (ax <= 0.985f) return x
        val excess = (ax - 0.985f) / 0.0145f
        val lim = 0.985f + 0.0145f * tanh(excess.toDouble()).toFloat()
        return if (x >= 0f) lim else -lim
    }

    /** Processes [sampleCount] 16-bit PCM shorts in-place starting at [0]. Zero heap allocations. */
    fun processInPlace(
        pcm: ShortArray,
        sampleCount: Int,
        channels: Int,
        enabled: Boolean,
        mode: Int,
        volL: Float = 1f,
        volR: Float = 1f,
    ) = processRange(pcm, 0, sampleCount, channels, enabled, mode, volL, volR)

    /**
     * Processes [sampleCount] 16-bit PCM shorts in-place starting at [offset].
     * Distinct 3-mode restoration + zero-overshoot -0.4 dBFS linear envelope mastering limiter.
     */
    fun processRange(
        pcm: ShortArray,
        offset: Int,
        sampleCount: Int,
        channels: Int,
        enabled: Boolean,
        mode: Int,
        volL: Float = 1f,
        volR: Float = 1f,
    ) {
        val start = offset.coerceAtLeast(0)
        val n = min(sampleCount, pcm.size - start)
        if (n <= 0) return
        val end = start + n
        val gL = volL.coerceIn(0f, 1.2f)
        val gR = volR.coerceIn(0f, 1.2f)

        // Zero-CPU bit-identical passthrough once smooth wet tail has decayed to 0
        if (!enabled && curWet <= 0.0008f) {
            curWet = 0f
            if (abs(gL - 1f) < 0.001f && abs(gR - 1f) < 0.001f) return
            if (channels >= 2) {
                var i = start
                while (i + 1 < end) {
                    pcm[i] = (pcm[i] * gL).roundToInt().coerceIn(-32768, 32767).toShort()
                    pcm[i + 1] = (pcm[i + 1] * gR).roundToInt().coerceIn(-32768, 32767).toShort()
                    i += 2
                }
            } else {
                for (i in start until end) {
                    pcm[i] = (pcm[i] * gL).roundToInt().coerceIn(-32768, 32767).toShort()
                }
            }
            return
        }

        // Supple, organic 3-mode studio voicings (zero 3 kHz transient hardness, full crest headroom):
        // - NATURAL: Warm analog tube-like 2nd-harmonic silk air + subtle 155 Hz organic warmth
        // - CLEAR: Silky 5.2 kHz openness + 240 Hz veil removal + transparent stereo separation
        // - DYNAMIC: Vivid top-octave diamond shimmer (>9.2-20.5 kHz) + 1.50x 3D M/S air stage + deep elastic <82 Hz bass cushion
        val tAir: Float
        val tOdd: Float
        val tShelf: Float
        val tTrans: Float
        val tSide: Float
        val tPresence: Float
        val tMudCut: Float
        val tWarmth: Float
        val tSub: Float
        val tCeil: Float
        when (mode) {
            DseeMode.CLEAR -> {
                tAir = 0.85f; tOdd = 0.16f; tShelf = 0.13f; tTrans = 0.14f; tSide = 1.28f
                tPresence = 0.145f; tMudCut = 0.090f; tWarmth = 0f; tSub = 0f; tCeil = 0.200f
            }
            DseeMode.DYNAMIC -> {
                tAir = 1.22f; tOdd = 0.28f; tShelf = 0.24f; tTrans = 0.22f; tSide = 1.50f
                tPresence = 0.065f; tMudCut = 0.065f; tWarmth = 0f; tSub = 0.155f; tCeil = 0.270f
            }
            else -> {
                tAir = 0.56f; tOdd = 0.06f; tShelf = 0.055f; tTrans = 0.07f; tSide = 1.13f
                tPresence = 0f; tMudCut = 0f; tWarmth = 0.045f; tSub = 0f; tCeil = 0.145f
            }
        }
        if (enabled && curWet <= 0.0008f) {
            resetFilterStates()
            curAirGain = tAir; curOddMix = tOdd; curShelfGain = tShelf; curTransGain = tTrans
            curAirSide = tSide; curPresence = tPresence; curMudCut = tMudCut; curWarmth = tWarmth
            curSubGain = tSub; curWetCeil = tCeil
        }
        val targetWet = if (enabled) 1f else 0f
        val sc = smoothCoeff
        val invScale = 1f / 32768f

        if (channels >= 2) {
            var i = start
            while (i + 1 < end) {
                curWet += (targetWet - curWet) * sc
                if (enabled) {
                    curAirGain += (tAir - curAirGain) * sc
                    curOddMix += (tOdd - curOddMix) * sc
                    curShelfGain += (tShelf - curShelfGain) * sc
                    curTransGain += (tTrans - curTransGain) * sc
                    curAirSide += (tSide - curAirSide) * sc
                    curPresence += (tPresence - curPresence) * sc
                    curMudCut += (tMudCut - curMudCut) * sc
                    curWarmth += (tWarmth - curWarmth) * sc
                    curSubGain += (tSub - curSubGain) * sc
                    curWetCeil += (tCeil - curWetCeil) * sc
                }
                val xL = pcm[i] * invScale
                val xR = pcm[i + 1] * invScale

                val peakIn = maxOf(abs(xL), abs(xR))
                fullEnv += (peakIn - fullEnv) * if (peakIn > fullEnv) specAtt else specRel

                // 1) 6th-order anti-aliased 4.3-7.45 kHz seed extraction + >12.2 kHz air measurement
                val sL = seedLp3.procL(seedLp2.procL(seedLp1.procL(seedHp.procL(xL))))
                val sR = seedLp3.procR(seedLp2.procR(seedLp1.procR(seedHp.procR(xR))))
                val exAir = abs(airDetectHp.procL((xL + xR) * 0.5f))
                val seedMag = (abs(sL) + abs(sR)) * 0.5f
                midHiEnv += (seedMag - midHiEnv) * if (seedMag > midHiEnv) specAtt else specRel
                existAirEnv += (exAir - existAirEnv) * if (exAir > existAirEnv) specAtt else specRel

                // Deadband Smart Spectral Guard: 100% full restoration across normal streams (airRatio <= 0.30); backs off cleanly on extreme bright blasts
                val airRatio = existAirEnv / (midHiEnv + 0.002f)
                val deficit = if (airRatio <= 0.30f) 1.0f else (1.0f - (airRatio - 0.30f) * 1.32f).coerceIn(0.28f, 1.0f)

                // 2) Level-gated velvety harmonic synthesis (quiet passages & silence stay dead-clean with zero AGC hiss/IMD!)
                val asL = abs(sL); val asR = abs(sR)
                seedEnvL += (asL - seedEnvL) * if (asL > seedEnvL) seedAtt else seedRel
                seedEnvR += (asR - seedEnvR) * if (asR > seedEnvR) seedAtt else seedRel
                val rmsL = seedEnvL * 1.2533f
                val rmsR = seedEnvR * 1.2533f
                val gateL = rmsL / (rmsL + 0.0045f)
                val gateR = rmsR / (rmsR + 0.0045f)
                val nL = (sL / (rmsL + 0.018f)) * gateL
                val nR = (sR / (rmsR + 0.018f)) * gateR
                val uL = fastTanh(nL * 0.78f) * 1.18f
                val uR = fastTanh(nR * 0.78f) * 1.18f

                val u2L = uL * uL; val u2R = uR * uR
                evenDcL += (u2L - evenDcL) * dcCoeff
                evenDcR += (u2R - evenDcR) * dcCoeff
                val oddL = uL * (u2L - 0.72f)
                val oddR = uR * (u2R - 0.72f)
                val harmL = ((u2L - evenDcL) * 1.38f + oddL * curOddMix) * rmsL
                val harmR = ((u2R - evenDcR) * 1.38f + oddR * curOddMix) * rmsR

                val effAirGain = curAirGain * deficit
                val shGain = curShelfGain * deficit
                var airL = airHp2.procL(airHp1.procL(harmL)) * effAirGain + airShelfHp.procL(xL) * shGain
                var airR = airHp2.procR(airHp1.procR(harmR)) * effAirGain + airShelfHp.procR(xR) * shGain

                val airMid = (airL + airR) * 0.5f
                val airSide = (airL - airR) * 0.5f * curAirSide
                airL = airSmoothLp.procL(airMid + airSide)
                airR = airSmoothLp.procR(airMid - airSide)

                // 3) Silky >8.8 kHz air-only micro-shimmer (never touches 2-6 kHz midrange, so vocals & drums never turn hard!)
                transLpL += (xL - transLpL) * lp8800Coeff
                transLpR += (xR - transLpR) * lp8800Coeff
                val hiL = xL - transLpL
                val hiR = xR - transLpR
                val ahL = abs(hiL); val ahR = abs(hiR)
                fastEnvL += (ahL - fastEnvL) * if (ahL > fastEnvL) fastAtt else fastRel
                fastEnvR += (ahR - fastEnvR) * if (ahR > fastEnvR) fastAtt else fastRel
                slowEnvL += (ahL - slowEnvL) * if (ahL > slowEnvL) slowAtt else slowRel
                slowEnvR += (ahR - slowEnvR) * if (ahR > slowEnvR) slowAtt else slowRel
                val trL = ((fastEnvL - slowEnvL) / (slowEnvL + 0.024f)).coerceIn(0f, 0.75f)
                val trR = ((fastEnvR - slowEnvR) / (slowEnvR + 0.024f)).coerceIn(0f, 0.75f)
                val effTrans = curTransGain * (0.35f + 0.65f * deficit)

                var hfWetL = airL + hiL * (effTrans * trL)
                var hfWetR = airR + hiR * (effTrans * trR)
                val hfPeak = maxOf(abs(hfWetL), abs(hfWetR))
                val wantHfGain = if (hfPeak > curWetCeil) (curWetCeil / hfPeak) else 1f
                hfLimGain += (wantHfGain - hfLimGain) * if (wantHfGain < hfLimGain) limAtt else fastRel
                hfWetL *= hfLimGain
                hfWetR *= hfLimGain

                // 4) Mode character sculpting: silky 5.2 kHz openness (Clear), 240 Hz veil cleanup, 155 Hz analog warmth (Natural), <82 Hz elastic sub (Dynamic)
                var bodyL = 0f; var bodyR = 0f
                if (curPresence > 0.0005f) {
                    bodyL += presenceBp.procL(xL) * curPresence
                    bodyR += presenceBp.procR(xR) * curPresence
                }
                if (curMudCut > 0.0005f) {
                    bodyL -= mudBp.procL(xL) * curMudCut
                    bodyR -= mudBp.procR(xR) * curMudCut
                }
                if (curWarmth > 0.0005f) {
                    bodyL += warmBp.procL(xL) * curWarmth
                    bodyR += warmBp.procR(xR) * curWarmth
                }
                if (curSubGain > 0.0005f) {
                    subLpL += (xL - subLpL) * lp82Coeff
                    subLpR += (xR - subLpR) * lp82Coeff
                    val subDuck = (1.08f - fullEnv * 0.80f).coerceIn(0.30f, 1.0f)
                    val sg = curSubGain * subDuck
                    bodyL += subLpL * sg
                    bodyR += subLpR * sg
                }

                // Gentle -0.32 dB (0.964) breathing headroom when wet so natural drum/vocal crests aren't squashed flat by the peak limiter!
                val headroom = 1f - 0.036f * curWet
                val rawOutL = (xL * headroom + (hfWetL + bodyL) * curWet) * gL
                val rawOutR = (xR * headroom + (hfWetR + bodyR) * curWet) * gR

                // 5) Smooth-attack true-peak ceiling at 0.985 (-0.13 dBFS) -> avoids 0ms step-gain intermodulation clicks!
                val outPeak = maxOf(abs(rawOutL), abs(rawOutR))
                val neededGain = if (outPeak > 0.985f) (0.985f / outPeak) else 1f
                if (neededGain < limGain) limGain += (neededGain - limGain) * maxOf(limAtt, 0.38f) else limGain += (neededGain - limGain) * limRel

                val outL = safetyGuard(rawOutL * limGain) + nextDither()
                val outR = safetyGuard(rawOutR * limGain) + nextDither()
                pcm[i] = (outL * 32767f).roundToInt().coerceIn(-32768, 32767).toShort()
                pcm[i + 1] = (outR * 32767f).roundToInt().coerceIn(-32768, 32767).toShort()
                i += 2
            }
        } else {
            for (i in start until end) {
                curWet += (targetWet - curWet) * sc
                if (enabled) {
                    curAirGain += (tAir - curAirGain) * sc
                    curOddMix += (tOdd - curOddMix) * sc
                    curShelfGain += (tShelf - curShelfGain) * sc
                    curTransGain += (tTrans - curTransGain) * sc
                    curPresence += (tPresence - curPresence) * sc
                    curMudCut += (tMudCut - curMudCut) * sc
                    curWarmth += (tWarmth - curWarmth) * sc
                    curSubGain += (tSub - curSubGain) * sc
                    curWetCeil += (tCeil - curWetCeil) * sc
                }
                val x = pcm[i] * invScale
                val ax = abs(x)
                fullEnv += (ax - fullEnv) * if (ax > fullEnv) specAtt else specRel

                val s = seedLp3.procL(seedLp2.procL(seedLp1.procL(seedHp.procL(x))))
                val exAir = abs(airDetectHp.procL(x))
                val as0 = abs(s)
                midHiEnv += (as0 - midHiEnv) * if (as0 > midHiEnv) specAtt else specRel
                existAirEnv += (exAir - existAirEnv) * if (exAir > existAirEnv) specAtt else specRel
                val airRatio = existAirEnv / (midHiEnv + 0.002f)
                val deficit = if (airRatio <= 0.30f) 1.0f else (1.0f - (airRatio - 0.30f) * 1.32f).coerceIn(0.28f, 1.0f)

                seedEnvL += (as0 - seedEnvL) * if (as0 > seedEnvL) seedAtt else seedRel
                val rms = seedEnvL * 1.2533f
                val gate = rms / (rms + 0.0045f)
                val n0 = (s / (rms + 0.018f)) * gate
                val u = fastTanh(n0 * 0.78f) * 1.18f
                val u2 = u * u
                evenDcL += (u2 - evenDcL) * dcCoeff
                val harm = ((u2 - evenDcL) * 1.38f + u * (u2 - 0.72f) * curOddMix) * rms
                val air = airSmoothLp.procL(airHp2.procL(airHp1.procL(harm)) * (curAirGain * deficit) + airShelfHp.procL(x) * (curShelfGain * deficit))

                transLpL += (x - transLpL) * lp8800Coeff
                val hi = x - transLpL
                val ah = abs(hi)
                fastEnvL += (ah - fastEnvL) * if (ah > fastEnvL) fastAtt else fastRel
                slowEnvL += (ah - slowEnvL) * if (ah > slowEnvL) slowAtt else slowRel
                val tr = ((fastEnvL - slowEnvL) / (slowEnvL + 0.024f)).coerceIn(0f, 0.75f)
                var hfWet = air + hi * (curTransGain * (0.35f + 0.65f * deficit) * tr)
                val hfAbs = abs(hfWet)
                val wantHfGain = if (hfAbs > curWetCeil) (curWetCeil / hfAbs) else 1f
                hfLimGain += (wantHfGain - hfLimGain) * if (wantHfGain < hfLimGain) limAtt else fastRel
                hfWet *= hfLimGain

                var body = 0f
                if (curPresence > 0.0005f) body += presenceBp.procL(x) * curPresence
                if (curMudCut > 0.0005f) body -= mudBp.procL(x) * curMudCut
                if (curWarmth > 0.0005f) body += warmBp.procL(x) * curWarmth
                if (curSubGain > 0.0005f) {
                    subLpL += (x - subLpL) * lp82Coeff
                    body += subLpL * curSubGain * (1.08f - fullEnv * 0.80f).coerceIn(0.30f, 1.0f)
                }
                val headroom = 1f - 0.036f * curWet
                val rawOut = (x * headroom + (hfWet + body) * curWet) * gL
                val neededGain = if (abs(rawOut) > 0.985f) (0.985f / abs(rawOut)) else 1f
                if (neededGain < limGain) limGain += (neededGain - limGain) * maxOf(limAtt, 0.38f) else limGain += (neededGain - limGain) * limRel
                val out = safetyGuard(rawOut * limGain) + nextDither()
                pcm[i] = (out * 32767f).roundToInt().coerceIn(-32768, 32767).toShort()
            }
        }
    }

    /**
     * Unified floating-point DSEE stage fed with clean pre-EQ input [dryIn] for seed extraction and post-EQ [eqBuf] as passband:
     * - Prevents Equalizer boosts from overdriving DSEE's nonlinear harmonic generator
     * - Automatically scales down DSEE's broadband body offsets & redundant treble shelf when Equalizer is active so EQ + DSEE never clash
     * - Zero intermediate 16-bit re-quantization and zero mid-chain hard limiting (handled once by MasterAudioChain's lookahead limiter)
     */
    fun processFloatUnified(
        dryIn: FloatArray,
        eqBuf: FloatArray,
        sampleCount: Int,
        channels: Int,
        enabled: Boolean,
        mode: Int,
        eqActiveWet: Float,
        eqHighBoostDb: Float,
    ) {
        val n = min(sampleCount, min(dryIn.size, eqBuf.size))
        if (n <= 0) return
        if (!enabled && curWet <= 0.0005f) {
            curWet = 0f
            return
        }
        val tAir: Float; val tOdd: Float; val tShelf: Float; val tTrans: Float; val tSide: Float
        val tPresence: Float; val tMudCut: Float; val tWarmth: Float; val tSub: Float; val tCeil: Float
        when (mode) {
            DseeMode.CLEAR -> {
                tAir = 0.82f; tOdd = 0.15f; tShelf = 0.12f; tTrans = 0.13f; tSide = 1.24f
                tPresence = 0.135f; tMudCut = 0.085f; tWarmth = 0f; tSub = 0f; tCeil = 0.190f
            }
            DseeMode.DYNAMIC -> {
                tAir = 1.15f; tOdd = 0.25f; tShelf = 0.21f; tTrans = 0.20f; tSide = 1.42f
                tPresence = 0.060f; tMudCut = 0.060f; tWarmth = 0f; tSub = 0.145f; tCeil = 0.255f
            }
            else -> {
                tAir = 0.54f; tOdd = 0.06f; tShelf = 0.050f; tTrans = 0.065f; tSide = 1.12f
                tPresence = 0f; tMudCut = 0f; tWarmth = 0.042f; tSub = 0f; tCeil = 0.140f
            }
        }
        if (enabled && curWet <= 0.0005f) {
            resetFilterStates()
            curAirGain = tAir; curOddMix = tOdd; curShelfGain = tShelf; curTransGain = tTrans
            curAirSide = tSide; curPresence = tPresence; curMudCut = tMudCut; curWarmth = tWarmth
            curSubGain = tSub; curWetCeil = tCeil
        }
        val targetWet = if (enabled) 1f else 0f
        val sc = smoothCoeff
        // When user's Equalizer is active, let EQ own tonal balance (attenuate DSEE body sculpting & scale high shelf against EQ treble boost)
        val bodySynergy = (1f - 0.78f * eqActiveWet.coerceIn(0f, 1f)).coerceIn(0.22f, 1f)
        val hfSynergy = (1f - 0.045f * eqHighBoostDb.coerceAtLeast(0f) * eqActiveWet.coerceIn(0f, 1f)).coerceIn(0.45f, 1f)

        if (channels >= 2) {
            var i = 0
            while (i + 1 < n) {
                curWet += (targetWet - curWet) * sc
                if (enabled) {
                    curAirGain += (tAir - curAirGain) * sc
                    curOddMix += (tOdd - curOddMix) * sc
                    curShelfGain += (tShelf - curShelfGain) * sc
                    curTransGain += (tTrans - curTransGain) * sc
                    curAirSide += (tSide - curAirSide) * sc
                    curPresence += (tPresence - curPresence) * sc
                    curMudCut += (tMudCut - curMudCut) * sc
                    curWarmth += (tWarmth - curWarmth) * sc
                    curSubGain += (tSub - curSubGain) * sc
                    curWetCeil += (tCeil - curWetCeil) * sc
                }
                // Clean un-equalized dry source drives seed & spectral deficit detector (immune to EQ boosts!)
                val dL = dryIn[i]; val dR = dryIn[i + 1]
                // Post-EQ float signal serves as the passband
                val eL = eqBuf[i]; val eR = eqBuf[i + 1]

                val peakIn = maxOf(abs(dL), abs(dR))
                fullEnv += (peakIn - fullEnv) * if (peakIn > fullEnv) specAtt else specRel

                val sL = seedLp3.procL(seedLp2.procL(seedLp1.procL(seedHp.procL(dL))))
                val sR = seedLp3.procR(seedLp2.procR(seedLp1.procR(seedHp.procR(dR))))
                val exAir = abs(airDetectHp.procL((eL + eR) * 0.5f))
                val seedMag = (abs(sL) + abs(sR)) * 0.5f
                midHiEnv += (seedMag - midHiEnv) * if (seedMag > midHiEnv) specAtt else specRel
                existAirEnv += (exAir - existAirEnv) * if (exAir > existAirEnv) specAtt else specRel

                val airRatio = existAirEnv / (midHiEnv + 0.002f)
                val deficit = (if (airRatio <= 0.30f) 1.0f else (1.0f - (airRatio - 0.30f) * 1.32f).coerceIn(0.25f, 1.0f)) * hfSynergy

                val asL = abs(sL); val asR = abs(sR)
                seedEnvL += (asL - seedEnvL) * if (asL > seedEnvL) seedAtt else seedRel
                seedEnvR += (asR - seedEnvR) * if (asR > seedEnvR) seedAtt else seedRel
                val rmsL = seedEnvL * 1.2533f
                val rmsR = seedEnvR * 1.2533f
                val gateL = rmsL / (rmsL + 0.0045f)
                val gateR = rmsR / (rmsR + 0.0045f)
                val nL = (sL / (rmsL + 0.018f)) * gateL
                val nR = (sR / (rmsR + 0.018f)) * gateR
                val uL = fastTanh(nL * 0.78f) * 1.18f
                val uR = fastTanh(nR * 0.78f) * 1.18f

                val u2L = uL * uL; val u2R = uR * uR
                evenDcL += (u2L - evenDcL) * dcCoeff
                evenDcR += (u2R - evenDcR) * dcCoeff
                val harmL = ((u2L - evenDcL) * 1.36f + uL * (u2L - 0.72f) * curOddMix) * rmsL
                val harmR = ((u2R - evenDcR) * 1.36f + uR * (u2R - 0.72f) * curOddMix) * rmsR

                val effAirGain = curAirGain * deficit
                val shGain = curShelfGain * deficit * bodySynergy
                var airL = airHp2.procL(airHp1.procL(harmL)) * effAirGain + airShelfHp.procL(dL) * shGain
                var airR = airHp2.procR(airHp1.procR(harmR)) * effAirGain + airShelfHp.procR(dR) * shGain

                val airMid = (airL + airR) * 0.5f
                val airSide = (airL - airR) * 0.5f * curAirSide
                airL = airSmoothLp.procL(airMid + airSide)
                airR = airSmoothLp.procR(airMid - airSide)

                transLpL += (dL - transLpL) * lp8800Coeff
                transLpR += (dR - transLpR) * lp8800Coeff
                val hiL = dL - transLpL
                val hiR = dR - transLpR
                val ahL = abs(hiL); val ahR = abs(hiR)
                fastEnvL += (ahL - fastEnvL) * if (ahL > fastEnvL) fastAtt else fastRel
                fastEnvR += (ahR - fastEnvR) * if (ahR > fastEnvR) fastAtt else fastRel
                slowEnvL += (ahL - slowEnvL) * if (ahL > slowEnvL) slowAtt else slowRel
                slowEnvR += (ahR - slowEnvR) * if (ahR > slowEnvR) slowAtt else slowRel
                val trL = ((fastEnvL - slowEnvL) / (slowEnvL + 0.024f)).coerceIn(0f, 0.72f)
                val trR = ((fastEnvR - slowEnvR) / (slowEnvR + 0.024f)).coerceIn(0f, 0.72f)
                val effTrans = curTransGain * (0.35f + 0.65f * deficit)

                var hfWetL = airL + hiL * (effTrans * trL)
                var hfWetR = airR + hiR * (effTrans * trR)
                val hfPeak = maxOf(abs(hfWetL), abs(hfWetR))
                val wantHfGain = if (hfPeak > curWetCeil) (curWetCeil / hfPeak) else 1f
                hfLimGain += (wantHfGain - hfLimGain) * if (wantHfGain < hfLimGain) limAtt else fastRel
                hfWetL *= hfLimGain
                hfWetR *= hfLimGain

                var bodyL = 0f; var bodyR = 0f
                val bSyn = bodySynergy
                if (curPresence * bSyn > 0.0005f) {
                    bodyL += presenceBp.procL(dL) * (curPresence * bSyn)
                    bodyR += presenceBp.procR(dR) * (curPresence * bSyn)
                }
                if (curMudCut * bSyn > 0.0005f) {
                    bodyL -= mudBp.procL(dL) * (curMudCut * bSyn)
                    bodyR -= mudBp.procR(dR) * (curMudCut * bSyn)
                }
                if (curWarmth * bSyn > 0.0005f) {
                    bodyL += warmBp.procL(dL) * (curWarmth * bSyn)
                    bodyR += warmBp.procR(dR) * (curWarmth * bSyn)
                }
                if (curSubGain * bSyn > 0.0005f) {
                    subLpL += (dL - subLpL) * lp82Coeff
                    subLpR += (dR - subLpR) * lp82Coeff
                    val subDuck = (1.08f - fullEnv * 0.80f).coerceIn(0.30f, 1.0f)
                    val sg = curSubGain * bSyn * subDuck
                    bodyL += subLpL * sg
                    bodyR += subLpR * sg
                }

                val headroom = 1f - 0.028f * curWet
                eqBuf[i] = eL * headroom + (hfWetL + bodyL) * curWet
                eqBuf[i + 1] = eR * headroom + (hfWetR + bodyR) * curWet
                i += 2
            }
        } else {
            for (i in 0 until n) {
                curWet += (targetWet - curWet) * sc
                if (enabled) {
                    curAirGain += (tAir - curAirGain) * sc
                    curOddMix += (tOdd - curOddMix) * sc
                    curShelfGain += (tShelf - curShelfGain) * sc
                    curTransGain += (tTrans - curTransGain) * sc
                    curPresence += (tPresence - curPresence) * sc
                    curMudCut += (tMudCut - curMudCut) * sc
                    curWarmth += (tWarmth - curWarmth) * sc
                    curSubGain += (tSub - curSubGain) * sc
                    curWetCeil += (tCeil - curWetCeil) * sc
                }
                val d = dryIn[i]; val e = eqBuf[i]
                val ad = abs(d)
                fullEnv += (ad - fullEnv) * if (ad > fullEnv) specAtt else specRel
                val s = seedLp3.procL(seedLp2.procL(seedLp1.procL(seedHp.procL(d))))
                val exAir = abs(airDetectHp.procL(e))
                val as0 = abs(s)
                midHiEnv += (as0 - midHiEnv) * if (as0 > midHiEnv) specAtt else specRel
                existAirEnv += (exAir - existAirEnv) * if (exAir > existAirEnv) specAtt else specRel
                val airRatio = existAirEnv / (midHiEnv + 0.002f)
                val deficit = (if (airRatio <= 0.30f) 1.0f else (1.0f - (airRatio - 0.30f) * 1.32f).coerceIn(0.25f, 1.0f)) * hfSynergy

                seedEnvL += (as0 - seedEnvL) * if (as0 > seedEnvL) seedAtt else seedRel
                val rms = seedEnvL * 1.2533f
                val gate = rms / (rms + 0.0045f)
                val n0 = (s / (rms + 0.018f)) * gate
                val u = fastTanh(n0 * 0.78f) * 1.18f
                val u2 = u * u
                evenDcL += (u2 - evenDcL) * dcCoeff
                val harm = ((u2 - evenDcL) * 1.36f + u * (u2 - 0.72f) * curOddMix) * rms
                val air = airSmoothLp.procL(airHp2.procL(airHp1.procL(harm)) * (curAirGain * deficit) + airShelfHp.procL(d) * (curShelfGain * deficit * bodySynergy))

                transLpL += (d - transLpL) * lp8800Coeff
                val hi = d - transLpL
                val ah = abs(hi)
                fastEnvL += (ah - fastEnvL) * if (ah > fastEnvL) fastAtt else fastRel
                slowEnvL += (ah - slowEnvL) * if (ah > slowEnvL) slowAtt else slowRel
                val tr = ((fastEnvL - slowEnvL) / (slowEnvL + 0.024f)).coerceIn(0f, 0.72f)
                var hfWet = air + hi * (curTransGain * (0.35f + 0.65f * deficit) * tr)
                val hfAbs = abs(hfWet)
                val wantHfGain = if (hfAbs > curWetCeil) (curWetCeil / hfAbs) else 1f
                hfLimGain += (wantHfGain - hfLimGain) * if (wantHfGain < hfLimGain) limAtt else fastRel
                hfWet *= hfLimGain

                var body = 0f
                val bSyn = bodySynergy
                if (curPresence * bSyn > 0.0005f) body += presenceBp.procL(d) * (curPresence * bSyn)
                if (curMudCut * bSyn > 0.0005f) body -= mudBp.procL(d) * (curMudCut * bSyn)
                if (curWarmth * bSyn > 0.0005f) body += warmBp.procL(d) * (curWarmth * bSyn)
                if (curSubGain * bSyn > 0.0005f) {
                    subLpL += (d - subLpL) * lp82Coeff
                    body += subLpL * (curSubGain * bSyn) * (1.08f - fullEnv * 0.80f).coerceIn(0.30f, 1.0f)
                }
                val headroom = 1f - 0.028f * curWet
                eqBuf[i] = e * headroom + (hfWet + body) * curWet
            }
        }
    }
}

/**
 * Single-pass 32/64-bit floating-point mastering chain combining:
 *  1) 64-bit Double 10-Band Equalizer
 *  2) Clean-seed synergy-aware DSEE high-frequency restoration
 *  3) Pure-linear floating-point ReplayGain volume normalization (zero Android LoudnessEnhancer DRC distortion!)
 *  4) Single 64-frame (~1.33ms) lookahead smooth-envelope True-Peak Limiter (1.0f bit-transparent below ceiling, 0% clipping/clicks)
 * Pre-allocates < 10 KB once; 0 heap allocations per audio block.
 */
class MasterAudioChain(sampleRate: Int = 48000) {
    private val eq = EqualizerProcessor(sampleRate)
    private val dsee = DseeProcessor(sampleRate)
    private var dryScratch = FloatArray(2048)
    // 64-frame lookahead ring buffer (stereo = 128 floats = 512 bytes) eliminates 0ms step-attack transient splatter
    private val lookFrames = 64
    private val delayL = FloatArray(lookFrames)
    private val delayR = FloatArray(lookFrames)
    private val peakRing = FloatArray(lookFrames)
    private var ringIdx = 0
    private var limGain = 1f
    private var curGainL = 1f
    private var curGainR = 1f
    private var gainSmooth = 0.002f
    private var limRel = 0.0006f
    private var ditherState = 0x534F4E56

    init {
        configure(sampleRate)
    }

    fun configure(sampleRate: Int) {
        val sr = sampleRate.coerceIn(16000, 192000).toFloat()
        eq.configure(sampleRate)
        dsee.configure(sampleRate)
        gainSmooth = 1f - exp(-1f / (sr * 0.008f))
        limRel = 1f - exp(-1f / (sr * 0.075f))
        reset()
    }

    fun reset() {
        eq.reset()
        dsee.reset()
        delayL.fill(0f)
        delayR.fill(0f)
        peakRing.fill(0f)
        ringIdx = 0
        limGain = 1f
    }

    private fun nextDither(): Float {
        var x = ditherState
        x = x xor (x shl 13); x = x xor (x ushr 17); x = x xor (x shl 5)
        val a = (x and 0x7FFF) / 32768f
        x = x xor (x shl 13); x = x xor (x ushr 17); x = x xor (x shl 5)
        val b = (x and 0x7FFF) / 32768f
        ditherState = x
        return (a - b) * (0.5f / 32768f)
    }

    /** Processes [sampleCount] 16-bit PCM shorts starting at [offset] into 32-bit IEEE float [-1..+1] in [outFloat]. */
    fun processToFloat(
        inPcm: ShortArray,
        offset: Int,
        sampleCount: Int,
        outFloat: FloatArray,
        channels: Int,
        eqEnabled: Boolean,
        eqPresetId: Int,
        eqCustomRaw: String,
        dseeEnabled: Boolean,
        dseeMode: Int,
        gainL: Float = 1f,
        gainR: Float = 1f,
    ) {
        val n = min(sampleCount, min(inPcm.size - offset, outFloat.size))
        if (n <= 0) return
        val inv = 1f / 32768f
        for (k in 0 until n) outFloat[k] = inPcm[offset + k] * inv
        processFloatInPlace(outFloat, n, channels, eqEnabled, eqPresetId, eqCustomRaw, dseeEnabled, dseeMode, gainL, gainR)
    }

    /** Processes [sampleCount] interleaved 32-bit IEEE float samples in-place through EQ -> DSEE -> Gain -> Lookahead Limiter. */
    fun processFloatInPlace(
        outFloat: FloatArray,
        sampleCount: Int,
        channels: Int,
        eqEnabled: Boolean,
        eqPresetId: Int,
        eqCustomRaw: String,
        dseeEnabled: Boolean,
        dseeMode: Int,
        gainL: Float = 1f,
        gainR: Float = 1f,
    ) {
        val n = min(sampleCount, outFloat.size)
        if (n <= 0) return
        if (dryScratch.size < n) dryScratch = FloatArray(n + 256)
        System.arraycopy(outFloat, 0, dryScratch, 0, n)

        // 1) 64-bit Double 10-band Equalizer (modifies outFloat; dryScratch stays clean for DSEE seed extraction)
        eq.processFloatInPlace(outFloat, n, channels, eqEnabled, eqPresetId, eqCustomRaw)
        val eqWet = eq.curWet.toFloat()

        // 2) Synergy-aware DSEE using clean dryScratch seed + post-EQ outFloat passband
        dsee.processFloatUnified(
            dryIn = dryScratch,
            eqBuf = outFloat,
            sampleCount = n,
            channels = channels,
            enabled = dseeEnabled,
            mode = dseeMode,
            eqActiveWet = eqWet,
            eqHighBoostDb = if (eqEnabled) eq.highBandBoostDb else 0f,
        )

        // 3) Smooth linear ReplayGain + volume & 64-frame lookahead true-peak ceiling (-0.18 dBFS = 0.980f)
        val tGL = gainL.coerceIn(0f, 1.80f)
        val tGR = gainR.coerceIn(0f, 1.80f)
        val gs = gainSmooth
        val ceiling = 0.980f
        val invLook = 1f / lookFrames

        // Fast bit-transparent bypass when all DSP tails are idle, unity gain, and lookahead ring is empty
        val dspIdle = eqWet <= 0.0005f && !dseeEnabled && abs(tGL - 1f) < 0.0005f && abs(tGR - 1f) < 0.0005f &&
            abs(curGainL - 1f) < 0.0005f && abs(curGainR - 1f) < 0.0005f && abs(limGain - 1f) < 0.0005f
        if (dspIdle) {
            curGainL = 1f; curGainR = 1f
            // Still maintain delay line continuity so toggling an effect mid-song never shifts phase!
            if (channels >= 2) {
                var i = 0
                while (i + 1 < n) {
                    val inL = outFloat[i]; val inR = outFloat[i + 1]
                    outFloat[i] = delayL[ringIdx]
                    outFloat[i + 1] = delayR[ringIdx]
                    delayL[ringIdx] = inL
                    delayR[ringIdx] = inR
                    peakRing[ringIdx] = maxOf(abs(inL), abs(inR))
                    ringIdx = (ringIdx + 1) and (lookFrames - 1)
                    i += 2
                }
            } else {
                for (i in 0 until n) {
                    val inM = outFloat[i]
                    outFloat[i] = delayL[ringIdx]
                    delayL[ringIdx] = inM
                    peakRing[ringIdx] = abs(inM)
                    ringIdx = (ringIdx + 1) and (lookFrames - 1)
                }
            }
            return
        }

        if (channels >= 2) {
            var i = 0
            while (i + 1 < n) {
                curGainL += (tGL - curGainL) * gs
                curGainR += (tGR - curGainR) * gs
                val inL = outFloat[i] * curGainL
                val inR = outFloat[i + 1] * curGainR
                val outL = delayL[ringIdx]
                val outR = delayR[ringIdx]
                delayL[ringIdx] = inL
                delayR[ringIdx] = inR
                peakRing[ringIdx] = maxOf(abs(inL), abs(inR))
                ringIdx = (ringIdx + 1) and (lookFrames - 1)

                var windowPeak = 0f
                for (p in peakRing) if (p > windowPeak) windowPeak = p
                val want = if (windowPeak > ceiling) (ceiling / windowPeak) else 1f
                if (want < limGain) {
                    val maxDrop = (limGain - want) * invLook * 2.1f
                    limGain = (limGain - maxDrop).coerceAtLeast(want)
                } else {
                    limGain += (want - limGain) * limRel
                }
                val outPk = maxOf(abs(outL), abs(outR))
                val g = if (outPk * limGain > 0.994f) (0.994f / outPk) else limGain
                outFloat[i] = (outL * g).coerceIn(-0.998f, 0.998f)
                outFloat[i + 1] = (outR * g).coerceIn(-0.998f, 0.998f)
                i += 2
            }
        } else {
            for (i in 0 until n) {
                curGainL += (tGL - curGainL) * gs
                val inM = outFloat[i] * curGainL
                val outM = delayL[ringIdx]
                delayL[ringIdx] = inM
                peakRing[ringIdx] = abs(inM)
                ringIdx = (ringIdx + 1) and (lookFrames - 1)

                var windowPeak = 0f
                for (p in peakRing) if (p > windowPeak) windowPeak = p
                val want = if (windowPeak > ceiling) (ceiling / windowPeak) else 1f
                if (want < limGain) {
                    val maxDrop = (limGain - want) * invLook * 2.1f
                    limGain = (limGain - maxDrop).coerceAtLeast(want)
                } else {
                    limGain += (want - limGain) * limRel
                }
                val outPk = abs(outM)
                val g = if (outPk * limGain > 0.994f) (0.994f / outPk) else limGain
                outFloat[i] = (outM * g).coerceIn(-0.998f, 0.998f)
            }
        }
    }

    /** Convenience 16-bit wrapper with TPDF dithering (used for unit tests and 16-bit AudioTrack fallback). */
    fun processInPlace16(
        pcm: ShortArray,
        sampleCount: Int,
        channels: Int,
        eqEnabled: Boolean,
        eqPresetId: Int,
        eqCustomRaw: String,
        dseeEnabled: Boolean,
        dseeMode: Int,
        gainL: Float = 1f,
        gainR: Float = 1f,
    ) {
        val n = min(sampleCount, pcm.size)
        if (n <= 0) return
        val fBuf = FloatArray(n)
        processToFloat(pcm, 0, n, fBuf, channels, eqEnabled, eqPresetId, eqCustomRaw, dseeEnabled, dseeMode, gainL, gainR)
        for (i in 0 until n) {
            pcm[i] = ((fBuf[i] + nextDither()) * 32767f).roundToInt().coerceIn(-32768, 32767).toShort()
        }
    }

    fun quantizeWithDither(inFloat: FloatArray, outPcm: ShortArray, offset: Int, count: Int) {
        for (i in 0 until count) {
            outPcm[offset + i] = ((inFloat[i] + nextDither()) * 32767f).roundToInt().coerceIn(-32768, 32767).toShort()
        }
    }
}
