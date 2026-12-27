package app.soniva

/** Pure style specification for App-wide UI theme (chrome, tabs, mini player, fonts, and motion). */
object AppTheme {
    const val MATERIAL = 0
    const val SOLID = 1
    const val EVERYTHING = 2
    const val GRAPHITE = 3

    /** Visual picker order placing Graphite right between Solid and Everything while preserving saved preference IDs. */
    val PICKER_ORDER = intArrayOf(MATERIAL, SOLID, GRAPHITE, EVERYTHING)

    fun label(theme: Int): String = when (theme) {
        SOLID -> "Solid"
        GRAPHITE -> "Graphite"
        EVERYTHING -> "Everything"
        else -> "Material"
    }

    fun pickerIndex(theme: Int = Prefs.appTheme): Int {
        val idx = PICKER_ORDER.indexOf(theme)
        return if (idx >= 0) idx else 0
    }

    fun fromPickerIndex(index: Int): Int =
        PICKER_ORDER.getOrElse(index) { MATERIAL }

    fun isSolid(theme: Int = Prefs.appTheme): Boolean = theme == SOLID
    fun isGraphite(theme: Int = Prefs.appTheme): Boolean = theme == GRAPHITE
    fun isEverything(theme: Int = Prefs.appTheme): Boolean = theme == EVERYTHING
}

/** Pure style specification for bottom navigation Tab Design (0 = Default buttons over gradient, 1 = Floating dock). */
object TabBarStyle {
    const val DEFAULT = 0
    const val FLOATING = 1

    fun label(style: Int = Prefs.tabBarStyle): String = when (style) {
        FLOATING -> "フローティング"
        else -> "デフォルト"
    }
    fun isFloating(style: Int = Prefs.tabBarStyle): Boolean = style == FLOATING
}

/** Pure style specification for Now Playing modular themes (Artwork and Controls chosen independently). */
object PlayerTheme {
    const val MATERIAL = 0
    const val SOLID = 1
    const val LEAN = 2
    const val EVERYTHING = 3

    fun label(theme: Int): String = when (theme) {
        SOLID -> "Solid"
        LEAN -> "Lean"
        EVERYTHING -> "Everything"
        else -> "Material"
    }
    fun isSolidArt(theme: Int = Prefs.playerArtTheme): Boolean = theme == SOLID
    fun isLeanArt(theme: Int = Prefs.playerArtTheme): Boolean = theme == LEAN
    fun isEverythingArt(theme: Int = Prefs.playerArtTheme): Boolean = theme == EVERYTHING
    fun isSolidCtrl(theme: Int = Prefs.playerCtrlTheme): Boolean = theme == SOLID
    fun isLeanCtrl(theme: Int = Prefs.playerCtrlTheme): Boolean = theme == LEAN
    fun isEverythingCtrl(theme: Int = Prefs.playerCtrlTheme): Boolean = theme == EVERYTHING
    fun summary(art: Int = Prefs.playerArtTheme, ctrl: Int = Prefs.playerCtrlTheme): String =
        if (art == ctrl) label(art) else "ジャケット: ${label(art)} / コントロール: ${label(ctrl)}"
}

/** Seekbar loudness waveform placement options. */
object WaveformPos {
    const val UPPER = 0
    const val LOWER = 1
    const val BOTH = 2

    fun label(pos: Int): String = when (pos) {
        UPPER -> "上側のみ"
        LOWER -> "下側のみ"
        else -> "両方"
    }
}

/** Real-time Audio Spectrum frequency mapping modes. */
object SpectrumLayout {
    const val LINEAR = 0        // Left = Bass, Right = Treble
    const val CENTER_ENERGY = 1 // Center = Sound Pressure tapering outward
    const val MIRROR = 2        // Line-symmetric mirror of Left-Bass -> Right-Treble
}

/** Real-time Audio Spectrum slider ranges, button presets & pure visual mapping helpers (unit-tested on JVM). */
object SpectrumParams {
    const val MIN_BARS = 16
    const val MAX_BARS = 96
    /** Expanded render ceiling so landscape keeps the exact same physical bar pitch & thickness as portrait. */
    const val MAX_RENDER_BARS = 240
    const val DEFAULT_BARS = 48
    val DENSITY_PRESETS = intArrayOf(28, 48, 76)

    const val MIN_GAP = 10
    const val MAX_GAP = 85
    const val DEFAULT_GAP = 50
    val GAP_PRESETS = intArrayOf(25, 50, 75)

    const val MIN_HEIGHT = 25
    const val MAX_HEIGHT = 100
    const val DEFAULT_HEIGHT = 82
    val HEIGHT_PRESETS = intArrayOf(45, 75, 100)

    const val MIN_OPACITY = 15
    const val MAX_OPACITY = 100
    const val DEFAULT_OPACITY = 55
    val OPACITY_PRESETS = intArrayOf(30, 55, 85)

    const val MIN_SMOOTH = 0
    const val MAX_SMOOTH = 100
    const val DEFAULT_SMOOTH = 20
    val SMOOTH_PRESETS = intArrayOf(15, 45, 80)

    /** Maps legacy 0/1/2 density tiers (28/48/76) or direct slider counts cleanly into [MIN_BARS..MAX_BARS]. */
    fun resolveBarCount(raw: Int): Int = when (raw) {
        0 -> 28
        1 -> 48
        2 -> 76
        else -> raw.coerceIn(MIN_BARS, MAX_BARS)
    }

    /**
     * Scales rendered bar count proportionally when canvas width exceeds [refPortraitWidthPx] (e.g. Landscape),
     * keeping physical bar pitch (dp), gap (dp), and bar thickness (dp) identical between Portrait and Landscape.
     */
    fun effectiveBarCount(canvasWidthPx: Float, refPortraitWidthPx: Float, configuredBars: Int): Int {
        val base = configuredBars.coerceIn(MIN_BARS, MAX_BARS)
        if (canvasWidthPx <= 1f || refPortraitWidthPx <= 1f) return base
        val ratio = (canvasWidthPx / refPortraitWidthPx).coerceAtLeast(1f)
        return (base * ratio + 0.5f).toInt().coerceIn(MIN_BARS, MAX_RENDER_BARS)
    }

    /** Linearly resamples [oldCount] values from [src] into [newCount] slots in [dst] (safe when src === dst via [scratch]). */
    fun resampleBands(src: FloatArray, oldCount: Int, dst: FloatArray, newCount: Int, scratch: FloatArray? = null) {
        val oc = oldCount.coerceIn(1, src.size)
        val nc = newCount.coerceIn(1, dst.size)
        if (oc == nc && src === dst) return
        val buf = if (src === dst) {
            if (scratch != null && scratch.size >= nc) scratch else FloatArray(nc)
        } else dst
        val maxOld = (oc - 1).coerceAtLeast(1).toFloat()
        val maxNew = (nc - 1).coerceAtLeast(1).toFloat()
        for (i in 0 until nc) {
            val pos = (i / maxNew) * maxOld
            val lo = pos.toInt().coerceIn(0, oc - 1)
            val hi = (lo + 1).coerceAtMost(oc - 1)
            val f = pos - lo
            buf[i] = src[lo] + (src[hi] - src[lo]) * f
        }
        if (buf !== dst) {
            for (i in 0 until nc) dst[i] = buf[i]
        }
    }

    /** Converts gap percentage [MIN_GAP..MAX_GAP] into bar width fraction of cell pitch. */
    fun barWidthRatio(gapPct: Int): Float = (1f - gapPct.coerceIn(MIN_GAP, MAX_GAP) / 100f).coerceIn(0.15f, 0.90f)

    /** Converts height percentage [MIN_HEIGHT..MAX_HEIGHT] into height scale factor [0.25..1.0]. */
    fun heightScale(heightPct: Int): Float = heightPct.coerceIn(MIN_HEIGHT, MAX_HEIGHT) / 100f

    /** Converts opacity percentage [MIN_OPACITY..MAX_OPACITY] into rendered backdrop alpha multiplier (~50% max). */
    fun opacityScale(opacityPct: Int): Float = (opacityPct.coerceIn(MIN_OPACITY, MAX_OPACITY) / 100f) * 0.50f

    /** Resets all Audio Spectrum visual customization parameters back to clean defaults. */
    fun resetDefaults() {
        Prefs.spectrumLayout = SpectrumLayout.LINEAR
        Prefs.spectrumMotionBlur = false
        Prefs.spectrumDensity = DEFAULT_BARS
        Prefs.spectrumGap = DEFAULT_GAP
        Prefs.spectrumHeight = DEFAULT_HEIGHT
        Prefs.spectrumOpacity = DEFAULT_OPACITY
        Prefs.spectrumSmoothPct = DEFAULT_SMOOTH
    }

    /** Finds the closest button preset index for a continuous slider value when switching Advanced Custom OFF. */
    fun nearestPresetIndex(value: Int, presets: IntArray): Int {
        var bestIdx = 0
        var bestDist = Int.MAX_VALUE
        for (i in presets.indices) {
            val d = kotlin.math.abs(value - presets[i])
            if (d < bestDist) { bestDist = d; bestIdx = i }
        }
        return bestIdx
    }
}

/** Pure policy for FLAG_KEEP_SCREEN_ON (car / desk dock mode). */
object ScreenWakePolicy {
    const val OFF = 0
    const val CHARGING = 1
    const val ALWAYS = 2

    fun shouldKeepOn(mode: Int, onlyPlaying: Boolean, isCharging: Boolean, isPlaying: Boolean): Boolean {
        val modeOk = when (mode) {
            ALWAYS -> true
            CHARGING -> isCharging
            else -> false
        }
        if (!modeOk) return false
        return !onlyPlaying || isPlaying
    }
}

/** Pure policy governing YouTube Music + SoundCloud + Local mode visibility and source chip display. */
object ServicePolicy {
    const val MODE_SWITCH = 0
    const val MODE_MIX = 1
    const val MODE_SINGLE = 2
    const val SVC_YTM = 0
    const val SVC_SC = 1
    const val SVC_LOCAL = 2

    fun ytmEnabled(mode: Int = Prefs.serviceMode, single: Int = Prefs.singleService): Boolean =
        mode != MODE_SINGLE || single == SVC_YTM

    fun scEnabled(mode: Int = Prefs.serviceMode, single: Int = Prefs.singleService): Boolean =
        mode != MODE_SINGLE || single == SVC_SC

    fun localEnabled(localPref: Boolean = Prefs.localMediaEnabled): Boolean = localPref

    /** Automatically hides source chips when restricted to a single service. */
    fun shouldShowSourceChip(mode: Int = Prefs.serviceMode, prefEnabled: Boolean = Prefs.showSourceChip): Boolean =
        prefEnabled && mode != MODE_SINGLE

    /** Returns SVC_YTM, SVC_SC, SVC_LOCAL (only when [localPref] is true), or -1 (all mixed). */
    fun effectiveBrowseService(
        mode: Int = Prefs.serviceMode,
        single: Int = Prefs.singleService,
        active: Int = Prefs.activeService,
        localPref: Boolean = Prefs.localMediaEnabled,
    ): Int = when (mode) {
        MODE_SINGLE -> if (single == SVC_LOCAL && !localPref) SVC_YTM else single
        MODE_MIX -> -1
        else -> {
            val maxSvc = if (localPref) SVC_LOCAL else SVC_SC
            active.coerceIn(SVC_YTM, maxSvc)
        }
    }

    fun modeLabel(mode: Int = Prefs.serviceMode, single: Int = Prefs.singleService): String = when (mode) {
        MODE_MIX -> "すべて混ぜる"
        MODE_SINGLE -> when (single) {
            SVC_SC -> "SoundCloud のみ"
            SVC_LOCAL -> "ローカルのみ"
            else -> "YouTube Music のみ"
        }
        else -> "モード切替"
    }
}
