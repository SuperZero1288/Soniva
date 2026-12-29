package app.soniva.ui

import android.content.Context
import android.content.res.Configuration
import android.graphics.Typeface
import android.os.Build
import android.text.SpannableString
import android.text.Spanned
import android.text.style.RelativeSizeSpan
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import app.soniva.App
import app.soniva.AppTheme
import app.soniva.PlayerTheme
import app.soniva.Prefs
import app.soniva.R

/** Design tokens: Material 3 Expressive colour, type, shape and motion. */
object Theme {
    lateinit var scheme: Scheme
        private set
    var density = 1f
        private set
    var adaptiveSeed: Int? = null
        private set
    var monochromeAdaptive: Boolean = false
        private set
    var isTransitioning = false
        private set
    /** Smoothly animated app-wide theme simplex weights (Material + Solid + Graphite + Everything == 1f). */
    var appThemeP = 0f // Solid (Apple Human Interface Guidelines Layout) weight
        private set
    var graphiteAppP = 0f // Graphite (Modern neutral + Geist sans + selective accent) weight
        private set
    var everythingAppP = 0f // Everything (Nothing OS) weight
        private set
    val materialAppP: Float get() = (1f - appThemeP - graphiteAppP - everythingAppP).coerceIn(0f, 1f)
    val listeners = ArrayList<() -> Unit>()

    private var fromSch: Scheme? = null
    private var toSch: Scheme? = null
    private var fromAppP = 0f
    private var toAppP = 0f
    private var fromGrP = 0f
    private var toGrP = 0f
    private var fromEvP = 0f
    private var toEvP = 0f
    private var lastFrameMs = 0L
    private val themeSpring = Spring(1f, SpringSpec(145f, 0.96f)) { t ->
        val a = fromSch; val b = toSch
        if (a != null && b != null) {
            val now = android.os.SystemClock.uptimeMillis()
            val minStep = if (App.sdk < 21) 48L else 16L
            if (t < 0.995f && now - lastFrameMs < minStep) return@Spring
            lastFrameMs = now
            val tc = t.coerceIn(0f, 1f)
            scheme = Scheme.lerp(a, b, tc)
            appThemeP = lerp(fromAppP, toAppP, tc)
            graphiteAppP = lerp(fromGrP, toGrP, tc)
            everythingAppP = lerp(fromEvP, toEvP, tc)
            listeners.toList().forEach { it() }
        }
    }

    fun effectiveSeed(): Int = if (Prefs.dynamicPlayer && adaptiveSeed != null) adaptiveSeed!! else Prefs.seedColor

    fun isMonochromeActive(): Boolean = Prefs.dynamicPlayer && monochromeAdaptive

    /** Accent colour is strictly disabled whenever App-wide Everything theme is selected. */
    fun isAccentDisabled(): Boolean = AppTheme.isEverything()

    /** App-wide chrome scheme (Material M3E, Solid, Graphite, or Everything). */
    fun buildTargetScheme(dark: Boolean): Scheme = when {
        AppTheme.isEverything() -> Scheme.everything(dark)
        isMonochromeActive() && AppTheme.isGraphite() -> Scheme.graphite(0xFF808080.toInt(), dark).let {
            val mono = Scheme.monochrome(dark)
            Scheme.lerp(it, mono, 0.45f)
        }
        isMonochromeActive() -> Scheme.monochrome(dark)
        AppTheme.isGraphite() -> Scheme.graphite(effectiveSeed(), dark)
        AppTheme.isSolid() -> Scheme.solid(effectiveSeed(), dark)
        else -> Scheme(effectiveSeed(), dark)
    }

    /** Full Now Playing player scheme: Everything Jacket respects Light/Dark mode; Material/Solid/Lean remain dark-first and independent of AppTheme. */
    fun isEverythingPlayerLight(ctx: Context): Boolean = PlayerTheme.isEverythingArt() && !isDark(ctx)

    fun buildPlayerScheme(dark: Boolean = true): Scheme = when {
        PlayerTheme.isEverythingArt() || PlayerTheme.isEverythingCtrl() -> Scheme.everything(dark)
        isMonochromeActive() -> Scheme.monochrome(dark)
        else -> Scheme(effectiveSeed(), dark)
    }

    fun buildActivePlayerScheme(ctx: Context, forceDark: Boolean = false): Scheme =
        buildPlayerScheme(dark = forceDark || !isEverythingPlayerLight(ctx))

    fun init(ctx: Context) {
        density = ctx.resources.displayMetrics.density
        val s = buildTargetScheme(isDark(ctx))
        val ap = if (AppTheme.isSolid()) 1f else 0f
        val gp = if (AppTheme.isGraphite()) 1f else 0f
        val ep = if (AppTheme.isEverything()) 1f else 0f
        fromSch = s; toSch = s
        fromAppP = ap; toAppP = ap; appThemeP = ap
        fromGrP = gp; toGrP = gp; graphiteAppP = gp
        fromEvP = ep; toEvP = ep; everythingAppP = ep
        isTransitioning = false
        themeSpring.cancel()
        scheme = s
    }

    fun isDark(ctx: Context): Boolean = when (Prefs.themeMode) {
        1 -> false
        2 -> true
        else -> (ctx.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
    }

    fun setAdaptiveSeed(ctx: Context, seed: Int?) {
        if (adaptiveSeed == seed) return
        adaptiveSeed = seed
        if (Prefs.dynamicPlayer) transitionTo(ctx)
    }

    /** Activates/deactivates monochrome adaptive theme (effective ONLY when dynamic artwork accent is enabled). */
    fun setMonochromeAdaptive(ctx: Context, mono: Boolean) {
        if (monochromeAdaptive == mono) return
        monochromeAdaptive = mono
        if (Prefs.dynamicPlayer) transitionTo(ctx)
    }

    /** Smoothly animates the active scheme and appThemeP/graphiteAppP/everythingAppP morphs to the current theme and light/dark mode. */
    fun transitionTo(ctx: Context) {
        density = ctx.resources.displayMetrics.density
        val target = buildTargetScheme(isDark(ctx))
        val wantAppP = if (AppTheme.isSolid()) 1f else 0f
        val wantGrP = if (AppTheme.isGraphite()) 1f else 0f
        val wantEvP = if (AppTheme.isEverything()) 1f else 0f
        val appChanged = kotlin.math.abs(appThemeP - wantAppP) > 0.005f ||
            kotlin.math.abs(graphiteAppP - wantGrP) > 0.005f ||
            kotlin.math.abs(everythingAppP - wantEvP) > 0.005f
        if (!::scheme.isInitialized || (!appChanged && scheme.seed == target.seed && scheme.dark == target.dark && scheme.primary == target.primary && scheme.surface == target.surface)) {
            scheme = target; fromSch = target; toSch = target
            fromAppP = wantAppP; toAppP = wantAppP; appThemeP = wantAppP
            fromGrP = wantGrP; toGrP = wantGrP; graphiteAppP = wantGrP
            fromEvP = wantEvP; toEvP = wantEvP; everythingAppP = wantEvP
            isTransitioning = false
            listeners.toList().forEach { it() }
            return
        }
        fromSch = scheme
        toSch = target
        fromAppP = appThemeP
        toAppP = wantAppP
        fromGrP = graphiteAppP
        toGrP = wantGrP
        fromEvP = everythingAppP
        toEvP = wantEvP
        isTransitioning = true
        lastFrameMs = 0L
        themeSpring.snapTo(0f)
        val spec = when {
            appChanged && AppTheme.isEverything() -> SpringSpec(185f, 0.94f)
            appChanged && AppTheme.isGraphite() -> SpringSpec(165f, 0.96f)
            appChanged -> SpringSpec(145f, 0.96f)
            else -> Motion.effectsSlow
        }
        themeSpring.animateTo(1f, spec) {
            scheme = target
            fromSch = target
            appThemeP = wantAppP
            fromAppP = wantAppP
            graphiteAppP = wantGrP
            fromGrP = wantGrP
            everythingAppP = wantEvP
            fromEvP = wantEvP
            isTransitioning = false
            listeners.toList().forEach { it() }
        }
    }

    fun reload(ctx: Context) = transitionTo(ctx)

    fun frostTint(s: Scheme = scheme, ratio: Float = if (s.dark) 0.28f else 0.16f): Int {
        val matTint = ColorMath.blend(s.surfaceContainerHigh, s.primaryContainer, ratio)
        val solTint = s.surface
        val grTint = s.surface
        val evTint = s.surfaceContainerLow
        val c1 = ColorMath.blend(matTint, solTint, appThemeP.coerceIn(0f, 1f))
        val c2 = ColorMath.blend(c1, grTint, graphiteAppP.coerceIn(0f, 1f))
        return ColorMath.blend(c2, evTint, everythingAppP.coerceIn(0f, 1f))
    }

    fun refreshTree(v: View?) {
        if (v == null) return
        @Suppress("UNCHECKED_CAST")
        (v.getTag(R.id.tag_theme_bind) as? ((View, Scheme) -> Unit))?.invoke(v, scheme)
        when (v) {
            is M3Button -> v.applyColors(scheme)
            is Chip -> v.refresh()
            is IconBtn -> v.refresh()
            is ConnectedGroup -> v.refreshColors()
            is StepCounter -> v.refreshColors()
            is MorphBlob -> {
                if (!v.colorCycle) v.colors = intArrayOf(scheme.primaryContainer, scheme.tertiaryContainer)
                v.invalidate()
            }
            is ScallopedBadge -> {
                v.containerColor = scheme.primary
                v.iconColor = scheme.onPrimary
            }
            is M3Switch, is M3Slider, is EdgeFadeFrame, is LoadingIndicator, is StepIndicator, is ArtView, is Swatch -> v.invalidate()
            is TextView -> {
                val raw = v.getTag(R.id.tag_type)
                val tagged = (raw as? Pair<*, *>)?.first as? Type ?: raw as? Type
                if (tagged != null) v.applyTypeface(tagged, Prefs.appTheme)
            }
        }
        if (v is ViewGroup) {
            for (i in 0 until v.childCount) refreshTree(v.getChildAt(i))
        }
    }

    /** Locks a subtree's typography to standard Material/player font style (unaffected by AppTheme Solid/Everything). */
    fun freezeMaterialTypography(v: View?) {
        if (v == null) return
        if (v is TextView) {
            val raw = v.getTag(R.id.tag_type)
            val tagged = (raw as? Pair<*, *>)?.first as? Type ?: raw as? Type
            if (tagged != null) v.applyTypeface(tagged, AppTheme.MATERIAL)
        }
        if (v is ViewGroup) {
            for (i in 0 until v.childCount) freezeMaterialTypography(v.getChildAt(i))
        }
    }

    val seeds = intArrayOf(
        0xFF007AFF.toInt(), 0xFFFA2D48.toInt(), 0xFF6750A4.toInt(), 0xFF3F51B5.toInt(), 0xFF00639B.toInt(),
        0xFF006A60.toInt(), 0xFF386A20.toInt(), 0xFF8C5000.toInt(), 0xFFC2185B.toInt(), 0xFF5F6368.toInt()
    )
}

fun dp(v: Float): Int = (v * Theme.density + 0.5f).toInt()
fun dp(v: Int): Int = dp(v.toFloat())
fun dpf(v: Float): Float = v * Theme.density

/** Binds a view to live [Theme.scheme] changes so dynamic artwork accent & theme morphs recolor it automatically. */
fun <T : View> T.themeBind(block: T.(Scheme) -> Unit): T {
    val cb: (View, Scheme) -> Unit = { v, s ->
        @Suppress("UNCHECKED_CAST")
        (v as T).block(s)
    }
    setTag(R.id.tag_theme_bind, cb)
    block(Theme.scheme)
    return this
}

/** M3 Expressive shape scale (dp). */
object Shape {
    const val NONE = 0f
    const val XS = 4f
    const val S = 8f
    const val M = 12f
    const val L = 16f
    const val L_INC = 20f
    const val XL = 28f
    const val XL_INC = 32f
    const val XXL = 48f
    const val FULL = 999f
}

/** M3 (Expressive) type scale: size sp, line height sp, weight, tracking. */
enum class Type(val size: Float, val line: Float, val weight: Int, val tracking: Float) {
    DisplayLarge(57f, 64f, 400, -0.25f),
    DisplayMedium(45f, 52f, 400, 0f),
    DisplaySmall(36f, 44f, 400, 0f),
    HeadlineLarge(32f, 40f, 400, 0f),
    HeadlineMedium(28f, 36f, 400, 0f),
    HeadlineSmall(24f, 32f, 400, 0f),
    TitleLarge(22f, 28f, 400, 0f),
    TitleMedium(16f, 24f, 500, 0.15f),
    TitleSmall(14f, 20f, 500, 0.1f),
    BodyLarge(16f, 24f, 400, 0.5f),
    BodyMedium(14f, 20f, 400, 0.25f),
    BodySmall(12f, 16f, 400, 0.4f),
    LabelLarge(14f, 20f, 500, 0.1f),
    LabelMedium(12f, 16f, 500, 0.5f),
    LabelSmall(11f, 16f, 500, 0.5f),
    // Emphasized variants (M3 Expressive)
    DisplayLargeE(57f, 64f, 700, -0.25f),
    DisplaySmallE(36f, 44f, 700, 0f),
    HeadlineLargeE(32f, 40f, 700, 0f),
    HeadlineMediumE(28f, 36f, 700, 0f),
    HeadlineSmallE(24f, 32f, 700, 0f),
    TitleLargeE(22f, 28f, 700, 0f),
    TitleMediumE(16f, 24f, 700, 0.15f),
    LabelLargeE(14f, 20f, 700, 0.1f);
}

object Fonts {
    private val cache = HashMap<Int, Typeface>()
    @Volatile private var genZenLoaded = false
    @Volatile private var genZenCache: Typeface? = null
    @Volatile private var geistLoaded = false
    @Volatile private var geistRegCache: Typeface? = null
    @Volatile private var geistSemiCache: Typeface? = null
    @Volatile private var geistMonoCache: Typeface? = null

    fun weight(w: Int): Typeface = weight(w, AppTheme.isSolid())

    fun weight(w: Int, solid: Boolean): Typeface {
        val effW = if (solid) when {
            w >= 700 -> 800
            w >= 500 -> 600
            else -> 400
        } else w
        val key = effW + if (solid) 10000 else 0
        return cache.getOrPut(key) {
            if (Build.VERSION.SDK_INT >= 28) Typeface.create(Typeface.SANS_SERIF, effW, false)
            else if (Build.VERSION.SDK_INT >= 21) when {
                effW >= 700 -> Typeface.create("sans-serif", Typeface.BOLD)
                effW >= 500 -> Typeface.create("sans-serif-medium", Typeface.NORMAL)
                else -> Typeface.create("sans-serif", Typeface.NORMAL)
            } else when {
                effW >= 600 -> Typeface.DEFAULT_BOLD
                else -> Typeface.DEFAULT
            }
        }
    }

    private fun ensureGeist(ctx: Context) {
        if (geistLoaded) return
        synchronized(this) {
            if (geistLoaded) return
            val assets = try { ctx.applicationContext.assets } catch (_: Throwable) { null }
            if (assets != null) {
                geistRegCache = try { Typeface.createFromAsset(assets, "fonts/Geist-Regular.ttf") } catch (_: Throwable) { null }
                geistSemiCache = try { Typeface.createFromAsset(assets, "fonts/Geist-SemiBold.ttf") } catch (_: Throwable) { null }
                geistMonoCache = try { Typeface.createFromAsset(assets, "fonts/GeistMono-Regular.ttf") } catch (_: Throwable) { null }
            }
            geistLoaded = true
        }
    }

    /** Clean SIL OFL 1.1 Swiss grotesque / technical mono stack for Everything (Nothing OS 3.0+) theme. */
    fun geist(ctx: Context, semiBold: Boolean = false): Typeface {
        ensureGeist(ctx)
        return (if (semiBold) geistSemiCache else geistRegCache) ?: weight(if (semiBold) 600 else 400, solid = false)
    }

    fun geistMono(ctx: Context): Typeface {
        ensureGeist(ctx)
        return geistMonoCache ?: Typeface.MONOSPACE
    }

    /** Lazy-loaded 源全ゴシック改 (GenZenGothicKai, SIL OFL 1.1) for Subeana lyrics Easter egg. */
    fun genZen(ctx: Context): Typeface? {
        if (!genZenLoaded) {
            synchronized(this) {
                if (!genZenLoaded) {
                    genZenCache = try {
                        Typeface.createFromAsset(ctx.applicationContext.assets, "fonts/GenZenGothicKai.ttf")
                    } catch (_: Throwable) {
                        null
                    }
                    genZenLoaded = true
                }
            }
        }
        return genZenCache
    }
}

/**
 * Subeana ("全てあなたの所為です。") lyrics typography helper.
 * Bundled GenZenGothicKai.ttf already bakes ~70-75% Kana vs 100% Kanji proportions into its glyphs;
 * kanaRanges() provides a fallback RelativeSizeSpan scale if the TTF ever fails to load on a ROM.
 */
object SubeanaTypography {
    const val FALLBACK_KANA_SCALE = 0.75f

    fun isKana(ch: Char): Boolean {
        val c = ch.code
        return (c in 0x3041..0x3096) || // Hiragana
            (c in 0x309D..0x309E) ||    // Hiragana iteration marks
            (c in 0x30A1..0x30FA) ||    // Katakana
            (c in 0x30FC..0x30FE) ||    // Prolonged sound & Katakana iteration marks
            (c in 0x31F0..0x31FF) ||    // Katakana phonetic extensions
            (c in 0xFF66..0xFF9F)       // Halfwidth Katakana
    }

    fun kanaRanges(text: CharSequence): List<IntRange> {
        val out = ArrayList<IntRange>()
        var start = -1
        for (i in 0 until text.length) {
            if (isKana(text[i])) {
                if (start < 0) start = i
            } else if (start >= 0) {
                out.add(start until i)
                start = -1
            }
        }
        if (start >= 0) out.add(start until text.length)
        return out
    }

    fun applyTo(tv: TextView, text: CharSequence, dualLineNewlineIdx: Int = -1) {
        val gz = Fonts.genZen(tv.context)
        if (gz != null) {
            tv.typeface = gz
            tv.paint.isFakeBoldText = false
            if (Build.VERSION.SDK_INT >= 21) tv.letterSpacing = -0.01f
            tv.text = if (dualLineNewlineIdx > 0 && dualLineNewlineIdx + 1 < text.length) {
                SpannableString(text).apply {
                    setSpan(RelativeSizeSpan(0.68f), dualLineNewlineIdx + 1, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
            } else text
        } else {
            tv.typeface = Fonts.weight(800)
            if (Build.VERSION.SDK_INT < 21) tv.paint.isFakeBoldText = true
            val sp = SpannableString(text)
            for (r in kanaRanges(text)) {
                sp.setSpan(RelativeSizeSpan(FALLBACK_KANA_SCALE), r.first, r.last + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            if (dualLineNewlineIdx > 0 && dualLineNewlineIdx + 1 < text.length) {
                sp.setSpan(RelativeSizeSpan(0.68f), dualLineNewlineIdx + 1, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            tv.text = sp
        }
    }
}

fun TextView.applyTypefaceForAppTheme(t: Type) = applyTypeface(t, Prefs.appTheme)

fun TextView.applyTypeface(t: Type, appTheme: Int) {
    val prev = getTag(R.id.tag_type) as? Pair<*, *>
    if (prev != null && prev.first == t && prev.second == appTheme) return
    setTag(R.id.tag_type, t to appTheme)
    val solid = appTheme == AppTheme.SOLID
    val graphite = appTheme == AppTheme.GRAPHITE
    val everything = appTheme == AppTheme.EVERYTHING
    // Apple HIG Dynamic Type scale for Solid: Large Title 34pt, Title2 22pt, Headline/Body 17pt, Subheadline 15pt, Footnote 13pt, Caption 11-12pt
    val spSize = if (solid) when {
        t.size >= 34f -> 34f
        t.size >= 28f -> 28f
        t.size >= 22f -> 22f
        t == Type.BodyLarge || t == Type.TitleMedium || t == Type.TitleMediumE -> 17f
        t == Type.BodyMedium || t == Type.TitleSmall || t == Type.LabelLarge || t == Type.LabelLargeE -> 15f
        t == Type.BodySmall -> 13f
        else -> t.size
    } else t.size
    setTextSize(TypedValue.COMPLEX_UNIT_SP, spSize)
    val w = if (solid) when {
        t.weight >= 700 -> 700
        t.size >= 22f -> 700
        t.weight >= 500 -> 600
        else -> 400
    } else t.weight
    val isEvMono = everything && (t == Type.LabelSmall || t == Type.LabelMedium)
    typeface = when {
        isEvMono -> Fonts.geistMono(context)
        everything || graphite -> Fonts.geist(context, semiBold = t.weight >= 500 || t.size >= 20f)
        else -> Fonts.weight(w, solid)
    }
    if (Build.VERSION.SDK_INT < 21) paint.isFakeBoldText = !isEvMono && w >= 700
    val fm = paint.fontMetricsInt
    val natural = fm.descent - fm.ascent
    val lineScale = when {
        solid -> 1.0f // Full Dynamic Type breathing room so multi-line & CJK glyphs never crowd or clip
        (everything || graphite) && t.size >= 20f -> 0.96f
        else -> 1f
    }
    val target = (t.line * lineScale * resources.displayMetrics.scaledDensity)
    setLineSpacing((target - natural).coerceAtLeast(0f), 1f)
    if (Build.VERSION.SDK_INT >= 21) {
        letterSpacing = when {
            solid -> when {
                spSize >= 28f -> -0.022f
                spSize >= 20f -> -0.016f
                spSize >= 17f -> -0.010f
                else -> -0.004f
            }
            isEvMono -> 0.055f
            graphite -> when {
                t.size >= 28f -> -0.025f
                t.size >= 20f -> -0.016f
                t.size >= 15f -> -0.006f
                else -> 0.0f
            }
            everything -> when {
                t.size >= 28f -> -0.028f
                t.size >= 20f -> -0.018f
                t.size >= 15f -> -0.005f
                else -> 0.005f
            }
            else -> t.tracking / t.size
        }
        fontFeatureSettings = if (solid || graphite || everything) "tnum" else null
    }
}

fun TextView.type(t: Type, color: Int? = null): TextView {
    applyTypeface(t, Prefs.appTheme)
    includeFontPadding = false
    if (color != null) setTextColor(color)
    return this
}

/**
 * Apple Human Interface Guidelines (https://developer.apple.com/design/human-interface-guidelines/layout)
 * pure layout engine for the Solid theme (100% JVM unit-testable):
 *  - Size Classes (Compact vs Regular in BOTH horizontal and vertical dimensions, driven by available space — NEVER device idiom or orientation)
 *  - Standard Layout Guides & Safe-Area Margins (16pt Compact / 20pt Regular, horizontally centered Readable & Wide guides on large displays)
 *  - Dynamic Type text-scale awareness (multi-line expansion & non-clipping row growth when fontScale >= 1.15f)
 *  - Symmetrical Grid & Carousel spacing with deliberate partial-item peek and generous titled-section vertical rhythm
 *  - Minimum 44pt comfortable hit targets
 */
object HigLayout {
    enum class SizeClass { COMPACT, REGULAR }

    const val REGULAR_WIDTH_DP = 600
    const val REGULAR_HEIGHT_DP = 480
    /** Minimum width (dp) required for 2-column landscape layouts; keeps flip-phone cover displays (e.g. Z Flip5 374x360dp) single-column. */
    const val MIN_LANDSCAPE_WIDTH_DP = 500
    /** Maximum height (dp) for compact-square / flip cover display layouts when not in wide landscape. */
    const val COVER_MAX_HEIGHT_DP = 500
    const val COMPACT_MARGIN_DP = 16
    const val REGULAR_MARGIN_DP = 20
    const val READABLE_MAX_WIDTH_DP = 672
    const val WIDE_MAX_WIDTH_DP = 840
    const val MIN_HIT_TARGET_DP = 44

    data class Traits(
        val hClass: SizeClass,
        val vClass: SizeClass,
        val availWidthDp: Int,
        val availHeightDp: Int,
        val fontScale: Float = 1f,
    ) {
        val isRegularWidth: Boolean get() = hClass == SizeClass.REGULAR
        val isRegularHeight: Boolean get() = vClass == SizeClass.REGULAR
        val isLargeDynamicType: Boolean get() = fontScale >= 1.15f
        val marginDp: Int get() = if (isRegularWidth) REGULAR_MARGIN_DP else COMPACT_MARGIN_DP
        val gridGutterDp: Int get() = if (isRegularWidth) 16 else 12
        /** HIG Tab Bars: icons stack above labels in Compact horizontal views; icons & labels sit side-by-side in Regular horizontal views. */
        val tabBarSideBySide: Boolean get() = isRegularWidth
    }

    data class CarouselMetrics(
        val marginPx: Int,
        val gutterPx: Int,
        val cardWidthPx: Int,
        val cardHeightPx: Int,
    )

    fun resolveTraits(availWidthPx: Int, availHeightPx: Int, density: Float, fontScale: Float = 1f): Traits {
        val safeD = density.coerceAtLeast(0.5f)
        val wDp = (availWidthPx / safeD + 0.5f).toInt().coerceAtLeast(240)
        val hDp = (availHeightPx / safeD + 0.5f).toInt().coerceAtLeast(240)
        val hCls = if (wDp >= REGULAR_WIDTH_DP) SizeClass.REGULAR else SizeClass.COMPACT
        val vCls = if (hDp >= REGULAR_HEIGHT_DP) SizeClass.REGULAR else SizeClass.COMPACT
        return Traits(hCls, vCls, wDp, hDp, fontScale.coerceAtLeast(0.75f))
    }

    fun isWideLandscape(widthPx: Int, heightPx: Int, density: Float): Boolean {
        if (widthPx <= heightPx || widthPx <= 0 || heightPx <= 0) return false
        val safeD = density.coerceAtLeast(0.5f)
        return (widthPx / safeD) >= MIN_LANDSCAPE_WIDTH_DP
    }

    fun isWideLandscape(cfg: Configuration, dm: android.util.DisplayMetrics): Boolean {
        val safeD = dm.density.coerceAtLeast(0.5f)
        val wDp = if (cfg.screenWidthDp > 0) cfg.screenWidthDp.toFloat() else (dm.widthPixels / safeD)
        val hDp = if (cfg.screenHeightDp > 0) cfg.screenHeightDp.toFloat() else (dm.heightPixels / safeD)
        return (cfg.orientation == Configuration.ORIENTATION_LANDSCAPE || wDp > hDp) && wDp >= MIN_LANDSCAPE_WIDTH_DP
    }

    fun isCoverCompact(widthPx: Int, heightPx: Int, density: Float): Boolean {
        if (widthPx <= 0 || heightPx <= 0) return false
        if (isWideLandscape(widthPx, heightPx, density)) return false
        val safeD = density.coerceAtLeast(0.5f)
        return (heightPx / safeD) < COVER_MAX_HEIGHT_DP
    }

    fun isCoverCompact(cfg: Configuration, dm: android.util.DisplayMetrics): Boolean {
        if (isWideLandscape(cfg, dm)) return false
        val safeD = dm.density.coerceAtLeast(0.5f)
        val hDp = if (cfg.screenHeightDp > 0) cfg.screenHeightDp.toFloat() else (dm.heightPixels / safeD)
        return hDp > 0f && hDp < COVER_MAX_HEIGHT_DP
    }

    /**
     * Returns viewport (widthPx, heightPx) guaranteed to match [isLandscapeConfig].
     * During Activity.onConfigurationChanged, rootView still holds pre-rotation dimensions until the next layout pass;
     * rejecting stale opposite-axis view bounds prevents Landscape size-classes from corrupting Portrait rebuilds.
     * Near-square displays (e.g. Z Flip5 cover 748x720) are never axis-swapped.
     */
    fun coherentViewportPx(
        viewWidthPx: Int,
        viewHeightPx: Int,
        dmWidthPx: Int,
        dmHeightPx: Int,
        isLandscapeConfig: Boolean,
    ): Pair<Int, Int> {
        if (viewWidthPx > 0 && viewHeightPx > 0) {
            val vMax = maxOf(viewWidthPx, viewHeightPx)
            val vMin = minOf(viewWidthPx, viewHeightPx)
            val nearSquare = vMax < (vMin * 1.25f)
            if (nearSquare || (viewWidthPx != viewHeightPx && (viewWidthPx > viewHeightPx) == isLandscapeConfig)) {
                return viewWidthPx to viewHeightPx
            }
        }
        val dw = dmWidthPx.coerceAtLeast(1)
        val dh = dmHeightPx.coerceAtLeast(1)
        val dMax = maxOf(dw, dh)
        val dMin = minOf(dw, dh)
        val dmNearSquare = dMax < (dMin * 1.25f)
        return if (!dmNearSquare && dw != dh && (dw > dh) != isLandscapeConfig) (dh to dw) else (dw to dh)
    }

    fun traitsOf(ctx: Context, rootView: View? = null, landOverride: Boolean? = null): Traits {
        val dm = ctx.resources.displayMetrics
        val cfg = ctx.resources.configuration
        val isLandCfg = landOverride ?: isWideLandscape(cfg, dm)
        val (rawW, rawH) = coherentViewportPx(
            viewWidthPx = rootView?.width ?: 0,
            viewHeightPx = rootView?.height ?: 0,
            dmWidthPx = dm.widthPixels,
            dmHeightPx = dm.heightPixels,
            isLandscapeConfig = isLandCfg,
        )
        val availW = (rawW - Insets.left - Insets.right).coerceAtLeast(1)
        val availH = (rawH - Insets.top - Insets.bottom).coerceAtLeast(1)
        val fs = try { cfg.fontScale } catch (_: Throwable) { 1f }
        return resolveTraits(availW, availH, dm.density, fs)
    }

    /** Centers content horizontally on large Regular-width displays while returning 0 on Compact-width displays. */
    fun centeredGuideInsetPx(availWidthPx: Int, density: Float, maxGuideDp: Int = WIDE_MAX_WIDTH_DP): Int {
        val safeD = density.coerceAtLeast(0.5f)
        val traits = resolveTraits(availWidthPx, availWidthPx, safeD)
        if (!traits.isRegularWidth) return 0
        val maxPx = (maxGuideDp * safeD + 0.5f).toInt()
        return ((availWidthPx - maxPx) / 2).coerceAtLeast(0)
    }

    /**
     * Computes consistent grid card dimensions with symmetric leading/trailing margins and a deliberate partial card peek
     * ("Use consistent spacing", "Make it apparent when content is scrollable", "Make partially hidden content look symmetrical",
     *  "When necessary, scale artwork without changing its aspect ratio").
     */
    fun computeCarouselMetrics(availWidthPx: Int, density: Float, isVideoCard: Boolean = false): CarouselMetrics {
        val safeD = density.coerceAtLeast(0.5f)
        val traits = resolveTraits(availWidthPx, availWidthPx, safeD)
        val marginPx = (traits.marginDp * safeD + 0.5f).toInt()
        val gutterPx = (traits.gridGutterDp * safeD + 0.5f).toInt()
        val innerW = (availWidthPx - marginPx * 2).coerceAtLeast((180f * safeD).toInt())
        val visibleCols = if (isVideoCard) {
            if (traits.isRegularWidth) 2.34f else 1.26f
        } else {
            when {
                traits.availWidthDp >= 840 -> 4.34f
                traits.isRegularWidth -> 3.34f
                else -> 2.28f
            }
        }
        val fullGaps = visibleCols.toInt().coerceAtLeast(1)
        val rawCardW = ((innerW - gutterPx * fullGaps) / visibleCols).toInt()
        val minW = ((if (isVideoCard) 220 else 132) * safeD + 0.5f).toInt()
        val maxW = ((if (isVideoCard) 340 else 216) * safeD + 0.5f).toInt()
        val cardW = rawCardW.coerceIn(minW, maxW)
        val cardH = if (isVideoCard) ((cardW * 9f / 16f) + 0.5f).toInt() else cardW
        return CarouselMetrics(marginPx = marginPx, gutterPx = gutterPx, cardWidthPx = cardW, cardHeightPx = cardH)
    }
}

/** Spring specs: dynamically adapts between Material 3 Expressive liquid, Apple HIG Solid fluid critically-damped, and Nothing Everything hardware springs. */
class SpringSpec(val stiffness: Float, val damping: Float)

object Motion {
    private val matSpatialFast = SpringSpec(300f, 0.90f)
    private val matSpatialDefault = SpringSpec(170f, 0.92f)
    private val matSpatialSlow = SpringSpec(105f, 0.95f)
    private val matEffectsFast = SpringSpec(900f, 1f)
    private val matEffectsDefault = SpringSpec(380f, 1f)
    private val matEffectsSlow = SpringSpec(170f, 1f)
    private val matLiquid = SpringSpec(140f, 0.88f)
    private val matLiquidSoft = SpringSpec(100f, 0.92f)

    // Apple HIG SwiftUI/UIKit fluid critically-damped springs (spring(duration: 0.35, bounce: 0.0)) for Solid app theme
    private val solSpatialFast = SpringSpec(410f, 1.0f)
    private val solSpatialDefault = SpringSpec(275f, 1.0f)
    private val solSpatialSlow = SpringSpec(170f, 1.0f)
    private val solEffectsFast = SpringSpec(1050f, 1f)
    private val solEffectsDefault = SpringSpec(480f, 1f)
    private val solEffectsSlow = SpringSpec(230f, 1f)
    private val solLiquid = SpringSpec(265f, 0.99f)
    private val solLiquidSoft = SpringSpec(190f, 1.0f)

    // Snappy modern critically-damped precision springs for Graphite (bridging Solid fluidity and Everything crispness)
    private val grSpatialFast = SpringSpec(465f, 1.0f)
    private val grSpatialDefault = SpringSpec(320f, 1.0f)
    private val grSpatialSlow = SpringSpec(195f, 1.0f)
    private val grEffectsFast = SpringSpec(1150f, 1f)
    private val grEffectsDefault = SpringSpec(530f, 1f)
    private val grEffectsSlow = SpringSpec(255f, 1f)
    private val grLiquid = SpringSpec(295f, 0.99f)
    private val grLiquidSoft = SpringSpec(215f, 1.0f)

    // Mechanical critically-damped hardware springs for Everything (Nothing OS: crisp, zero rubbery rebound)
    private val evSpatialFast = SpringSpec(520f, 0.99f)
    private val evSpatialDefault = SpringSpec(360f, 1.0f)
    private val evSpatialSlow = SpringSpec(220f, 1.0f)
    private val evEffectsFast = SpringSpec(1250f, 1f)
    private val evEffectsDefault = SpringSpec(580f, 1f)
    private val evEffectsSlow = SpringSpec(280f, 1f)
    private val evLiquid = SpringSpec(320f, 0.99f)
    private val evLiquidSoft = SpringSpec(240f, 1.0f)

    val spatialFast: SpringSpec get() = when (Prefs.appTheme) { AppTheme.EVERYTHING -> evSpatialFast; AppTheme.GRAPHITE -> grSpatialFast; AppTheme.SOLID -> solSpatialFast; else -> matSpatialFast }
    val spatialDefault: SpringSpec get() = when (Prefs.appTheme) { AppTheme.EVERYTHING -> evSpatialDefault; AppTheme.GRAPHITE -> grSpatialDefault; AppTheme.SOLID -> solSpatialDefault; else -> matSpatialDefault }
    val spatialSlow: SpringSpec get() = when (Prefs.appTheme) { AppTheme.EVERYTHING -> evSpatialSlow; AppTheme.GRAPHITE -> grSpatialSlow; AppTheme.SOLID -> solSpatialSlow; else -> matSpatialSlow }
    val effectsFast: SpringSpec get() = when (Prefs.appTheme) { AppTheme.EVERYTHING -> evEffectsFast; AppTheme.GRAPHITE -> grEffectsFast; AppTheme.SOLID -> solEffectsFast; else -> matEffectsFast }
    val effectsDefault: SpringSpec get() = when (Prefs.appTheme) { AppTheme.EVERYTHING -> evEffectsDefault; AppTheme.GRAPHITE -> grEffectsDefault; AppTheme.SOLID -> solEffectsDefault; else -> matEffectsDefault }
    val effectsSlow: SpringSpec get() = when (Prefs.appTheme) { AppTheme.EVERYTHING -> evEffectsSlow; AppTheme.GRAPHITE -> grEffectsSlow; AppTheme.SOLID -> solEffectsSlow; else -> matEffectsSlow }
    val liquid: SpringSpec get() = when (Prefs.appTheme) { AppTheme.EVERYTHING -> evLiquid; AppTheme.GRAPHITE -> grLiquid; AppTheme.SOLID -> solLiquid; else -> matLiquid }
    val liquidSoft: SpringSpec get() = when (Prefs.appTheme) { AppTheme.EVERYTHING -> evLiquidSoft; AppTheme.GRAPHITE -> grLiquidSoft; AppTheme.SOLID -> solLiquidSoft; else -> matLiquidSoft }
}

val sdk get() = App.sdk
