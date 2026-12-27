package app.soniva.desktop

import app.soniva.AppTheme
import app.soniva.PlayerTheme
import app.soniva.Prefs
import app.soniva.SonivaRuntime
import app.soniva.ui.ColorMath
import app.soniva.ui.Motion
import app.soniva.ui.Scheme
import app.soniva.ui.Spring
import app.soniva.ui.SpringSpec
import app.soniva.ui.lerp
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.abs

/**
 * Faithful Desktop port of Android Soniva's Theme engine:
 *  - Animated Spring morph across Material / Solid / Graphite / Everything app themes
 *  - Dynamic artwork seed & Subeana monochrome adaptive mode
 *  - OS-native Dark/Light system detection (Windows Registry / macOS defaults / Linux GTK_THEME)
 *  - Independent Now Playing player scheme (Material / Solid / Lean / Everything)
 */
object DesktopTheme {
    @Volatile var scheme: Scheme = Scheme(0xFF007AFF.toInt(), dark = true)
        private set
    @Volatile var adaptiveSeed: Int? = null
        private set
    @Volatile var monochromeAdaptive: Boolean = false
        private set
    @Volatile var isTransitioning: Boolean = false
        private set

    @Volatile var appThemeP: Float = 0f
        private set
    @Volatile var graphiteAppP: Float = 0f
        private set
    @Volatile var everythingAppP: Float = 0f
        private set
    val materialAppP: Float get() = (1f - appThemeP - graphiteAppP - everythingAppP).coerceIn(0f, 1f)

    val listeners = CopyOnWriteArrayList<() -> Unit>()

    private var fromSch: Scheme? = null
    private var toSch: Scheme? = null
    private var fromAppP = 0f; private var toAppP = 0f
    private var fromGrP = 0f; private var toGrP = 0f
    private var fromEvP = 0f; private var toEvP = 0f
    private var lastFrameMs = 0L

    private val cachedSystemDark: Boolean by lazy { detectOsDarkMode() }

    private val themeSpring = Spring(1f, SpringSpec(145f, 0.96f)) { t ->
        val a = fromSch; val b = toSch
        if (a != null && b != null) {
            val now = SonivaRuntime.uptimeMs()
            if (t < 0.995f && now - lastFrameMs < 16L) return@Spring
            lastFrameMs = now
            val tc = t.coerceIn(0f, 1f)
            scheme = Scheme.lerp(a, b, tc)
            appThemeP = lerp(fromAppP, toAppP, tc)
            graphiteAppP = lerp(fromGrP, toGrP, tc)
            everythingAppP = lerp(fromEvP, toEvP, tc)
            notifyListeners()
        }
    }

    val seeds = intArrayOf(
        0xFF007AFF.toInt(), 0xFFFA2D48.toInt(), 0xFF6750A4.toInt(), 0xFF3F51B5.toInt(), 0xFF00639B.toInt(),
        0xFF006A60.toInt(), 0xFF386A20.toInt(), 0xFF8C5000.toInt(), 0xFFC2185B.toInt(), 0xFF5F6368.toInt(),
    )

    fun isDark(): Boolean = when (Prefs.themeMode) {
        1 -> false
        2 -> true
        else -> cachedSystemDark
    }

    fun effectiveSeed(): Int = if (Prefs.dynamicPlayer && adaptiveSeed != null) adaptiveSeed!! else Prefs.seedColor
    fun isMonochromeActive(): Boolean = Prefs.dynamicPlayer && monochromeAdaptive
    fun isAccentDisabled(): Boolean = AppTheme.isEverything()

    fun buildTargetScheme(dark: Boolean = isDark()): Scheme = when {
        AppTheme.isEverything() -> Scheme.everything(dark)
        isMonochromeActive() && AppTheme.isGraphite() -> Scheme.lerp(
            Scheme.graphite(0xFF808080.toInt(), dark),
            Scheme.monochrome(dark),
            0.45f,
        )
        isMonochromeActive() -> Scheme.monochrome(dark)
        AppTheme.isGraphite() -> Scheme.graphite(effectiveSeed(), dark)
        AppTheme.isSolid() -> Scheme.solid(effectiveSeed(), dark)
        else -> Scheme(effectiveSeed(), dark)
    }

    fun isEverythingPlayerLight(): Boolean = PlayerTheme.isEverythingArt() && !isDark()

    fun buildPlayerScheme(dark: Boolean = !isEverythingPlayerLight()): Scheme = when {
        PlayerTheme.isEverythingArt() || PlayerTheme.isEverythingCtrl() -> Scheme.everything(dark)
        isMonochromeActive() -> Scheme.monochrome(dark)
        else -> Scheme(effectiveSeed(), dark)
    }

    fun frostTint(s: Scheme = scheme, ratio: Float = if (s.dark) 0.28f else 0.16f): Int {
        val matTint = ColorMath.blend(s.surfaceContainerHigh, s.primaryContainer, ratio)
        val c1 = ColorMath.blend(matTint, s.surface, appThemeP.coerceIn(0f, 1f))
        val c2 = ColorMath.blend(c1, s.surface, graphiteAppP.coerceIn(0f, 1f))
        return ColorMath.blend(c2, s.surfaceContainerLow, everythingAppP.coerceIn(0f, 1f))
    }

    /** Theme-morphed card corner radius matching Android Soniva's Material / Solid / Graphite / Everything curves. */
    fun cardRadius(large: Boolean = false): Float {
        val matR = if (large) 22f else 16f
        val solR = if (large) 16f else 12f
        val grR = if (large) 14f else 10f
        val evR = if (large) 10f else 8f
        return matR * materialAppP + solR * appThemeP + grR * graphiteAppP + evR * everythingAppP
    }

    fun buttonRadius(heightPx: Float): Float {
        val half = heightPx * 0.5f
        val solR = minOf(if (heightPx >= 44f) 14f else 11f, half)
        val grR = minOf(if (heightPx >= 44f) 12f else 9f, half)
        val evR = minOf(7f, half)
        return (half * materialAppP + solR * appThemeP + grR * graphiteAppP + evR * everythingAppP).coerceAtMost(half)
    }

    fun init() {
        val s = buildTargetScheme(isDark())
        val ap = if (AppTheme.isSolid()) 1f else 0f
        val gp = if (AppTheme.isGraphite()) 1f else 0f
        val ep = if (AppTheme.isEverything()) 1f else 0f
        fromSch = s; toSch = s; scheme = s
        fromAppP = ap; toAppP = ap; appThemeP = ap
        fromGrP = gp; toGrP = gp; graphiteAppP = gp
        fromEvP = ep; toEvP = ep; everythingAppP = ep
        isTransitioning = false
        themeSpring.cancel()
        notifyListeners()
    }

    fun setAdaptiveSeed(seed: Int?) {
        if (adaptiveSeed == seed) return
        adaptiveSeed = seed
        if (Prefs.dynamicPlayer) transitionTo()
    }

    fun setMonochromeAdaptive(mono: Boolean) {
        if (monochromeAdaptive == mono) return
        monochromeAdaptive = mono
        if (Prefs.dynamicPlayer) transitionTo()
    }

    fun transitionTo(animate: Boolean = true) {
        val target = buildTargetScheme(isDark())
        val wantAppP = if (AppTheme.isSolid()) 1f else 0f
        val wantGrP = if (AppTheme.isGraphite()) 1f else 0f
        val wantEvP = if (AppTheme.isEverything()) 1f else 0f
        val appChanged = abs(appThemeP - wantAppP) > 0.005f ||
            abs(graphiteAppP - wantGrP) > 0.005f ||
            abs(everythingAppP - wantEvP) > 0.005f
        if (!animate || (!appChanged && scheme.seed == target.seed && scheme.dark == target.dark &&
                scheme.primary == target.primary && scheme.surface == target.surface)
        ) {
            scheme = target; fromSch = target; toSch = target
            fromAppP = wantAppP; toAppP = wantAppP; appThemeP = wantAppP
            fromGrP = wantGrP; toGrP = wantGrP; graphiteAppP = wantGrP
            fromEvP = wantEvP; toEvP = wantEvP; everythingAppP = wantEvP
            isTransitioning = false
            notifyListeners()
            return
        }
        fromSch = scheme; toSch = target
        fromAppP = appThemeP; toAppP = wantAppP
        fromGrP = graphiteAppP; toGrP = wantGrP
        fromEvP = everythingAppP; toEvP = wantEvP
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
            scheme = target; fromSch = target
            appThemeP = wantAppP; fromAppP = wantAppP
            graphiteAppP = wantGrP; fromGrP = wantGrP
            everythingAppP = wantEvP; fromEvP = wantEvP
            isTransitioning = false
            notifyListeners()
        }
    }

    private fun notifyListeners() {
        for (l in listeners) {
            try { l() } catch (_: Throwable) { }
        }
    }

    private fun detectOsDarkMode(): Boolean {
        val os = System.getProperty("os.name", "").lowercase()
        return try {
            when {
                "win" in os -> {
                    val p = ProcessBuilder(
                        "reg", "query",
                        "HKCU\\Software\\Microsoft\\Windows\\CurrentVersion\\Themes\\Personalize",
                        "/v", "AppsUseLightTheme",
                    ).start()
                    val out = p.inputStream.bufferedReader().readText()
                    p.waitFor(2, java.util.concurrent.TimeUnit.SECONDS)
                    !out.contains("0x1")
                }
                "mac" in os -> {
                    val p = ProcessBuilder("defaults", "read", "-g", "AppleInterfaceStyle").start()
                    val out = p.inputStream.bufferedReader().readText()
                    p.waitFor(2, java.util.concurrent.TimeUnit.SECONDS)
                    out.contains("Dark", ignoreCase = true)
                }
                else -> {
                    val gtk = System.getenv("GTK_THEME").orEmpty()
                    if (gtk.isNotEmpty()) gtk.contains("dark", ignoreCase = true) else true
                }
            }
        } catch (_: Throwable) { true }
    }
}
