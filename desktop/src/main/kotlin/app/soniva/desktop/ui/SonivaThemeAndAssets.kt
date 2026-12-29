package app.soniva.desktop.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageShader
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.platform.Font
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.soniva.AppTheme
import app.soniva.PlayerTheme
import app.soniva.Prefs
import app.soniva.SonivaRuntime
import app.soniva.desktop.DesktopBootstrap
import app.soniva.desktop.DesktopLocalLibrary
import app.soniva.net.Http
import app.soniva.player.LocalTrackMeta
import app.soniva.ui.BlurMath
import app.soniva.ui.ColorMath
import app.soniva.ui.Ic
import app.soniva.ui.ImageUrls
import app.soniva.ui.Scheme
import okhttp3.Request
import org.jetbrains.skia.BlendMode as SkiaBlendMode
import org.jetbrains.skia.Canvas as SkiaCanvas
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.FilterTileMode as SkiaFilterTileMode
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.Matrix33
import org.jetbrains.skia.Paint
import org.jetbrains.skia.Rect as SkiaRect
import org.jetbrains.skia.SamplingMode
import org.jetbrains.skia.Shader as SkiaShader
import org.jetbrains.skia.Surface as SkiaSurface
import java.io.File
import java.security.MessageDigest
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import org.jetbrains.skia.Image as SkiaImage

/**
 * Simplex weights for the 4 App-wide design languages (`Theme.kt:52-64`):
 * `material + solid + graphite + everything == 1f`.
 */
@Immutable
data class AppThemeWeights(
    val material: Float = 0f,
    val solid: Float = 0f,
    val graphite: Float = 1f,
    val everything: Float = 0f,
) {
    val nonMaterial: Float get() = (solid + graphite + everything).coerceIn(0f, 1f)
    val cardRadiusDp: Float get() = 28f * material + 16f * solid + 14f * graphite + 12f * everything

    companion object {
        fun targetFor(themeId: Int): AppThemeWeights = when {
            AppTheme.isSolid(themeId) -> AppThemeWeights(0f, 1f, 0f, 0f)
            AppTheme.isGraphite(themeId) -> AppThemeWeights(0f, 0f, 1f, 0f)
            AppTheme.isEverything(themeId) -> AppThemeWeights(0f, 0f, 0f, 1f)
            else -> AppThemeWeights(1f, 0f, 0f, 0f)
        }

        fun lerp(a: AppThemeWeights, b: AppThemeWeights, t: Float): AppThemeWeights {
            val tc = t.coerceIn(0f, 1f)
            val s = a.solid + (b.solid - a.solid) * tc
            val g = a.graphite + (b.graphite - a.graphite) * tc
            val e = a.everything + (b.everything - a.everything) * tc
            val m = (1f - s - g - e).coerceIn(0f, 1f)
            return AppThemeWeights(m, s, g, e)
        }
    }
}

/** Simplex weights for the 4 Now Playing Jacket & Control themes (`PlayerTheme.kt`). */
@Immutable
data class PlayerThemeWeights(
    val materialArt: Float = 1f,
    val solidArt: Float = 0f,
    val leanArt: Float = 0f,
    val evArt: Float = 0f,
    val materialCtrl: Float = 1f,
    val solidCtrl: Float = 0f,
    val leanCtrl: Float = 0f,
    val evCtrl: Float = 0f,
) {
    companion object {
        fun targetFor(artId: Int, ctrlId: Int): PlayerThemeWeights = PlayerThemeWeights(
            materialArt = if (artId == PlayerTheme.MATERIAL) 1f else 0f,
            solidArt = if (PlayerTheme.isSolidArt(artId)) 1f else 0f,
            leanArt = if (PlayerTheme.isLeanArt(artId)) 1f else 0f,
            evArt = if (PlayerTheme.isEverythingArt(artId)) 1f else 0f,
            materialCtrl = if (ctrlId == PlayerTheme.MATERIAL) 1f else 0f,
            solidCtrl = if (PlayerTheme.isSolidCtrl(ctrlId)) 1f else 0f,
            leanCtrl = if (PlayerTheme.isLeanCtrl(ctrlId)) 1f else 0f,
            evCtrl = if (PlayerTheme.isEverythingCtrl(ctrlId)) 1f else 0f,
        )

        fun lerp(a: PlayerThemeWeights, b: PlayerThemeWeights, t: Float): PlayerThemeWeights {
            val tc = t.coerceIn(0f, 1f)
            fun l(x: Float, y: Float) = x + (y - x) * tc
            return PlayerThemeWeights(
                materialArt = l(a.materialArt, b.materialArt),
                solidArt = l(a.solidArt, b.solidArt),
                leanArt = l(a.leanArt, b.leanArt),
                evArt = l(a.evArt, b.evArt),
                materialCtrl = l(a.materialCtrl, b.materialCtrl),
                solidCtrl = l(a.solidCtrl, b.solidCtrl),
                leanCtrl = l(a.leanCtrl, b.leanCtrl),
                evCtrl = l(a.evCtrl, b.evCtrl),
            )
        }
    }
}

val LocalAppThemeWeights = compositionLocalOf { AppThemeWeights() }
val LocalPlayerThemeWeights = compositionLocalOf { PlayerThemeWeights() }

/**
 * Live reactive theme state driven directly by :core [Scheme] + dynamic artwork seed (`Theme.kt` parity).
 * PC Default: `AppTheme.GRAPHITE` (dark monochrome `#0A0A0A` / `#161616` surfaces) + Soniva purple accent (`#6750A4`),
 * plus FHD-optimized `1.16x` UI density scaling so 1920x1080 monitors never crush CJK typography or artwork!
 */
object DesktopMaterialThemeState {
    private const val KEY_TAB_LABELS = "desktop_show_tab_labels"
    private const val KEY_WM_MANAGED = "desktop_wm_managed"
    private const val KEY_UI_SCALE_IDX = "desktop_ui_scale_idx"

    const val DEFAULT_FHD_UI_SCALE = 1.16f
    private val UI_SCALE_LEVELS = floatArrayOf(1.00f, 1.16f, 1.28f)

    var appTheme by mutableStateOf(AppTheme.GRAPHITE)
    var playerArtTheme by mutableStateOf(Prefs.playerArtTheme)
    var playerCtrlTheme by mutableStateOf(Prefs.playerCtrlTheme)
    var tabBarStyle by mutableStateOf(Prefs.tabBarStyle)
    var showTabLabels by mutableStateOf(true)
    var wmManaged by mutableStateOf(false)
    /** 0 = コンパクト (100%), 1 = 標準 FHD最適化 (116%, default), 2 = 大きめ (128%). */
    var uiScaleIndex by mutableStateOf(1)
    var themeMode by mutableStateOf(2) // 0=System, 1=Light, 2=Dark
    var seedColor by mutableStateOf(0xFF6750A4.toInt())
    var dynamicPlayer by mutableStateOf(true)
    var blurEnabled by mutableStateOf(Prefs.blur)
    var seekWaveform by mutableStateOf(Prefs.seekWaveform)
    var seekWaveformPos by mutableStateOf(Prefs.seekWaveformPos)
    var spectrumEnabled by mutableStateOf(Prefs.spectrumEnabled)
    var spectrumLayout by mutableStateOf(Prefs.spectrumLayout)
    var spectrumMotionBlur by mutableStateOf(Prefs.spectrumMotionBlur)
    var spectrumDensity by mutableStateOf(Prefs.spectrumDensity)
    var spectrumGap by mutableStateOf(Prefs.spectrumGap)
    var spectrumHeight by mutableStateOf(Prefs.spectrumHeight)
    var spectrumOpacity by mutableStateOf(Prefs.spectrumOpacity)
    var spectrumSmoothPct by mutableStateOf(Prefs.spectrumSmoothPct)
    var homeCategoryBg by mutableStateOf(Prefs.homeCategoryBg)
    var speedDialRows by mutableStateOf(Prefs.speedDialRows)
    var adaptiveSeed by mutableStateOf<Int?>(null)
    var monochromeAdaptive by mutableStateOf(false)
    var prefsRev by mutableStateOf(0)
    /** Incremented ONLY when the user explicitly switches app theme/mode/seed to trigger Mobile's 0.986->1.0 pulse! */
    var themeTransitionToken by mutableStateOf(0)
        private set
    /** Incremented whenever playerArtTheme changes so Jacket stage & Preview trigger Mobile's artFx micro-animation! */
    var playerArtFxToken by mutableStateOf(0)
        private set
    /** Incremented whenever playerCtrlTheme changes so Controls & Preview trigger Mobile's ctrlFx micro-animation! */
    var playerCtrlFxToken by mutableStateOf(0)
        private set

    val uiScaleFactor: Float
        get() = UI_SCALE_LEVELS.getOrElse(uiScaleIndex.coerceIn(0, UI_SCALE_LEVELS.lastIndex)) { DEFAULT_FHD_UI_SCALE }

    /** Exact mobile Theme.seeds order from SettingsScreen.kt (0xFF6750A4 purple is index 2, default on PC). */
    val seedPalette = intArrayOf(
        0xFF6750A4.toInt(),
        0xFF007AFF.toInt(),
        0xFFFA2D48.toInt(),
        0xFF3F51B5.toInt(),
        0xFF00639B.toInt(),
        0xFF006A60.toInt(),
        0xFF386A20.toInt(),
        0xFF8C5000.toInt(),
        0xFFC2185B.toInt(),
        0xFF5F6368.toInt(),
    )

    @Volatile private var systemDarkCached: Boolean = true
    @Volatile private var systemDarkProbed: Boolean = false

    fun syncFromPrefs(triggerThemePulse: Boolean = false) {
        val prevTheme = appTheme
        val prevMode = themeMode
        val prevSeed = seedColor
        val prevArt = playerArtTheme
        val prevCtrl = playerCtrlTheme
        appTheme = if (Prefs.prefStore.contains("app_theme")) Prefs.appTheme else AppTheme.GRAPHITE
        playerArtTheme = Prefs.playerArtTheme
        playerCtrlTheme = Prefs.playerCtrlTheme
        tabBarStyle = Prefs.tabBarStyle
        showTabLabels = Prefs.prefStore.getBoolean(KEY_TAB_LABELS, true)
        wmManaged = Prefs.prefStore.getBoolean(KEY_WM_MANAGED, false)
        uiScaleIndex = Prefs.prefStore.getInt(KEY_UI_SCALE_IDX, 1).coerceIn(0, UI_SCALE_LEVELS.lastIndex)
        themeMode = Prefs.themeMode
        seedColor = Prefs.seedColor
        dynamicPlayer = if (Prefs.prefStore.contains("dyn_player")) Prefs.dynamicPlayer else true
        blurEnabled = Prefs.blur
        seekWaveform = Prefs.seekWaveform
        seekWaveformPos = Prefs.seekWaveformPos
        spectrumEnabled = Prefs.spectrumEnabled
        spectrumLayout = Prefs.spectrumLayout
        spectrumMotionBlur = Prefs.spectrumMotionBlur
        spectrumDensity = Prefs.spectrumDensity
        spectrumGap = Prefs.spectrumGap
        spectrumHeight = Prefs.spectrumHeight
        spectrumOpacity = Prefs.spectrumOpacity
        spectrumSmoothPct = Prefs.spectrumSmoothPct
        homeCategoryBg = Prefs.homeCategoryBg
        speedDialRows = Prefs.speedDialRows
        if (themeMode == 0 && !systemDarkProbed) probeOsDarkModeAsync()
        if (prefsRev > 0) {
            if (prevArt != playerArtTheme) playerArtFxToken++
            if (prevCtrl != playerCtrlTheme) playerCtrlFxToken++
        }
        if (triggerThemePulse || (prefsRev > 0 && (prevTheme != appTheme || prevMode != themeMode || prevSeed != seedColor))) {
            themeTransitionToken++
        }
        prefsRev++
    }

    fun setShowTabLabelsPref(show: Boolean) {
        Prefs.prefStore.putBoolean(KEY_TAB_LABELS, show)
        showTabLabels = show
        prefsRev++
    }

    fun setWmManagedPref(managed: Boolean) {
        Prefs.prefStore.putBoolean(KEY_WM_MANAGED, managed)
        wmManaged = managed
        prefsRev++
    }

    fun setUiScaleIndexPref(idx: Int) {
        val c = idx.coerceIn(0, UI_SCALE_LEVELS.lastIndex)
        Prefs.prefStore.putInt(KEY_UI_SCALE_IDX, c)
        uiScaleIndex = c
        prefsRev++
    }

    fun isDark(): Boolean {
        val _r = prefsRev
        return when (themeMode) {
            1 -> false
            2 -> true
            else -> {
                if (!systemDarkProbed) probeOsDarkModeAsync()
                systemDarkCached
            }
        }
    }

    private fun effectiveSeed(): Int = if (dynamicPlayer && adaptiveSeed != null) adaptiveSeed!! else seedColor
    private fun isMonochromeActive(): Boolean = dynamicPlayer && monochromeAdaptive

    /** Exact mobile `Theme.buildTargetScheme(dark)` (`Theme.kt:83-92`). */
    fun currentCoreScheme(): Scheme {
        val _r = prefsRev
        val dark = isDark()
        return when {
            AppTheme.isEverything(appTheme) -> Scheme.everything(dark)
            isMonochromeActive() && AppTheme.isGraphite(appTheme) -> {
                Scheme.lerp(Scheme.graphite(0xFF808080.toInt(), dark), Scheme.monochrome(dark), 0.45f)
            }
            isMonochromeActive() -> Scheme.monochrome(dark)
            AppTheme.isGraphite(appTheme) -> Scheme.graphite(effectiveSeed(), dark)
            AppTheme.isSolid(appTheme) -> Scheme.solid(effectiveSeed(), dark)
            else -> Scheme(effectiveSeed(), dark)
        }
    }

    /**
     * Exact mobile `Theme.buildActivePlayerScheme` (`Theme.kt:86-103`) + Light/Dark parity:
     *  - `playerArtTheme` owns the Now Playing backdrop & Light/Dark Everything atmosphere (`isEverythingPlayerLight`).
     *  - `playerCtrlTheme == EVERYTHING` styles ONLY controls/seekbar/chips/tabs/spectrum/mono-type without
     *    hijacking a Material/Solid/Lean jacket's colorful dynamic backdrop!
     */
    fun isPlayerLight(): Boolean = !isDark()
    fun isEverythingPlayerLight(): Boolean =
        PlayerTheme.isEverythingArt(playerArtTheme) && !isDark()

    fun currentPlayerScheme(): Scheme {
        val _r = prefsRev
        val dark = isDark()
        return when {
            PlayerTheme.isEverythingArt(playerArtTheme) -> Scheme.everything(dark)
            isMonochromeActive() -> Scheme.monochrome(dark)
            PlayerTheme.isSolidCtrl(playerCtrlTheme) -> Scheme.solid(effectiveSeed(), dark)
            AppTheme.isGraphite(appTheme) && !dynamicPlayer -> Scheme.graphite(effectiveSeed(), dark)
            else -> Scheme(effectiveSeed(), dark)
        }
    }

    private fun probeOsDarkModeAsync() {
        systemDarkProbed = true
        SonivaRuntime.io.execute {
            val detected = detectOsDarkModeBlocking()
            if (detected != systemDarkCached) {
                systemDarkCached = detected
                SonivaRuntime.ui { prefsRev++ }
            }
        }
    }

    private fun detectOsDarkModeBlocking(): Boolean {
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

/** Crisp modern font stacks reusing Android's bundled Geist & GenZenGothicKai + native OS CJK fallback. */
object SonivaFonts {
    val sans: FontFamily by lazy {
        try {
            FontFamily(
                Font("fonts/Geist-Regular.ttf", FontWeight.Normal),
                Font("fonts/Geist-SemiBold.ttf", FontWeight.Medium),
                Font("fonts/Geist-SemiBold.ttf", FontWeight.SemiBold),
                Font("fonts/Geist-SemiBold.ttf", FontWeight.Bold),
            )
        } catch (_: Throwable) {
            FontFamily.SansSerif
        }
    }

    val mono: FontFamily by lazy {
        try {
            FontFamily(Font("fonts/GeistMono-Regular.ttf", FontWeight.Normal))
        } catch (_: Throwable) {
            FontFamily.Monospace
        }
    }

    val genZen: FontFamily by lazy {
        try {
            FontFamily(Font("fonts/GenZenGothicKai.ttf", FontWeight.Bold))
        } catch (_: Throwable) {
            sans
        }
    }

    val typography: Typography by lazy { buildTypography(isEverything = false, isGraphite = false) }
    val graphiteTypography: Typography by lazy { buildTypography(isEverything = false, isGraphite = true) }
    val everythingTypography: Typography by lazy { buildTypography(isEverything = true, isGraphite = false) }

    private fun buildTypography(isEverything: Boolean, isGraphite: Boolean): Typography {
        val labelFam = if (isEverything) mono else sans
        val headTrack = when {
            isEverything -> 0.4.sp
            isGraphite -> (-0.5).sp
            else -> (-0.3).sp
        }
        val labelTrack = if (isEverything) 0.5.sp else 0.sp
        return Typography(
            displaySmall = TextStyle(fontFamily = sans, fontWeight = FontWeight.Bold, fontSize = 31.sp, lineHeight = 38.sp, letterSpacing = headTrack),
            headlineMedium = TextStyle(fontFamily = sans, fontWeight = FontWeight.Bold, fontSize = 25.sp, lineHeight = 32.sp, letterSpacing = headTrack),
            headlineSmall = TextStyle(fontFamily = sans, fontWeight = FontWeight.SemiBold, fontSize = 21.sp, lineHeight = 27.sp, letterSpacing = headTrack * 0.5f),
            titleLarge = TextStyle(fontFamily = sans, fontWeight = FontWeight.SemiBold, fontSize = 18.5.sp, lineHeight = 25.sp),
            titleMedium = TextStyle(fontFamily = sans, fontWeight = FontWeight.SemiBold, fontSize = 15.5.sp, lineHeight = 22.sp),
            titleSmall = TextStyle(fontFamily = sans, fontWeight = FontWeight.Medium, fontSize = 14.sp, lineHeight = 19.sp),
            bodyLarge = TextStyle(fontFamily = sans, fontWeight = FontWeight.Normal, fontSize = 15.sp, lineHeight = 22.sp),
            bodyMedium = TextStyle(fontFamily = sans, fontWeight = FontWeight.Normal, fontSize = 13.5.sp, lineHeight = 20.sp),
            bodySmall = TextStyle(fontFamily = sans, fontWeight = FontWeight.Normal, fontSize = 12.2.sp, lineHeight = 17.sp),
            labelLarge = TextStyle(fontFamily = labelFam, fontWeight = FontWeight.SemiBold, fontSize = 13.5.sp, lineHeight = 18.sp, letterSpacing = labelTrack),
            labelMedium = TextStyle(fontFamily = labelFam, fontWeight = FontWeight.Medium, fontSize = 12.sp, lineHeight = 16.sp, letterSpacing = labelTrack),
            labelSmall = TextStyle(fontFamily = mono, fontWeight = FontWeight.Normal, fontSize = 11.sp, lineHeight = 15.sp, letterSpacing = labelTrack),
        )
    }
}

fun Scheme.toComposeColorScheme(): ColorScheme {
    val base = if (dark) darkColorScheme() else lightColorScheme()
    return base.copy(
        primary = Color(primary),
        onPrimary = Color(onPrimary),
        primaryContainer = Color(primaryContainer),
        onPrimaryContainer = Color(onPrimaryContainer),
        secondary = Color(secondary),
        onSecondary = Color(onSecondary),
        secondaryContainer = Color(secondaryContainer),
        onSecondaryContainer = Color(onSecondaryContainer),
        tertiary = Color(tertiary),
        onTertiary = Color(onTertiary),
        tertiaryContainer = Color(tertiaryContainer),
        onTertiaryContainer = Color(onTertiaryContainer),
        background = Color(surface),
        onBackground = Color(onSurface),
        surface = Color(surface),
        onSurface = Color(onSurface),
        surfaceVariant = Color(surfaceContainerHigh),
        onSurfaceVariant = Color(onSurfaceVariant),
        surfaceContainerLowest = Color(surfaceContainerLowest),
        surfaceContainerLow = Color(surfaceContainerLow),
        surfaceContainer = Color(surfaceContainer),
        surfaceContainerHigh = Color(surfaceContainerHigh),
        surfaceContainerHighest = Color(surfaceContainerHighest),
        outline = Color(outline),
        outlineVariant = Color(outlineVariant),
        inverseSurface = Color(inverseSurface),
        inverseOnSurface = Color(inverseOnSurface),
        error = Color(error),
        onError = Color(onError),
        errorContainer = Color(errorContainer),
    )
}

/**
 * Mobile-Faithful Smooth App Theme Provider (`Theme.kt:51-67, 134-186` port):
 *  - Smoothly morphs ALL `Scheme` colors (`Scheme.lerp`) and 4-theme simplex weights (`AppThemeWeights.lerp`)
 *    along Mobile's critically-damped non-bouncy spring (`damping = 0.98f`, ZERO `"ぽよん"` scale bounce!)
 *  - Zero per-frame cost at rest (animates ONLY during the ~280ms transition window when theme/mode/seed changes!).
 */
@Composable
fun SonivaMaterialTheme(content: @Composable () -> Unit) {
    val baseDensity = LocalDensity.current
    val scale = DesktopMaterialThemeState.uiScaleFactor
    val scaledDensity = remember(baseDensity.density, baseDensity.fontScale, scale) {
        Density(density = baseDensity.density * scale, fontScale = baseDensity.fontScale)
    }

    val targetScheme = DesktopMaterialThemeState.currentCoreScheme()
    val targetWeights = remember(DesktopMaterialThemeState.appTheme) {
        AppThemeWeights.targetFor(DesktopMaterialThemeState.appTheme)
    }

    var fromScheme by remember { mutableStateOf(targetScheme) }
    var toScheme by remember { mutableStateOf(targetScheme) }
    var fromWeights by remember { mutableStateOf(targetWeights) }
    var toWeights by remember { mutableStateOf(targetWeights) }
    val morphAnim = remember { Animatable(1f) }

    val targetKey = remember(
        targetScheme.seed,
        targetScheme.dark,
        targetScheme.primary,
        targetScheme.surface,
        targetScheme.surfaceContainer,
        targetWeights,
    ) {
        arrayOf(
            targetScheme.seed,
            targetScheme.dark,
            targetScheme.primary,
            targetScheme.surface,
            targetScheme.surfaceContainer,
            targetWeights,
        ).contentHashCode()
    }

    LaunchedEffect(targetKey) {
        val curT = morphAnim.value.coerceIn(0f, 1f)
        val curSch = if (curT >= 0.996f) toScheme else Scheme.lerp(fromScheme, toScheme, curT)
        val curW = if (curT >= 0.996f) toWeights else AppThemeWeights.lerp(fromWeights, toWeights, curT)
        val changed = curSch.surface != targetScheme.surface ||
            curSch.primary != targetScheme.primary ||
            curSch.surfaceContainer != targetScheme.surfaceContainer ||
            curSch.dark != targetScheme.dark ||
            curW != targetWeights
        if (!changed) return@LaunchedEffect
        fromScheme = curSch
        toScheme = targetScheme
        fromWeights = curW
        toWeights = targetWeights
        morphAnim.snapTo(0f)
        val stiffness = when {
            targetWeights.everything > 0.5f -> 210f
            targetWeights.graphite > 0.5f -> 190f
            else -> 165f
        }
        morphAnim.animateTo(1f, spring(dampingRatio = 0.98f, stiffness = stiffness))
    }

    val t = morphAnim.value.coerceIn(0f, 1f)
    val activeScheme = if (t >= 0.996f) toScheme else Scheme.lerp(fromScheme, toScheme, t)
    val activeWeights = if (t >= 0.996f) toWeights else AppThemeWeights.lerp(fromWeights, toWeights, t)
    val composeScheme = remember(
        activeScheme.surface,
        activeScheme.primary,
        activeScheme.surfaceContainer,
        activeScheme.surfaceContainerHigh,
        activeScheme.dark,
    ) {
        activeScheme.toComposeColorScheme()
    }
    val typo = when {
        activeWeights.everything > 0.55f -> SonivaFonts.everythingTypography
        activeWeights.graphite > 0.55f -> SonivaFonts.graphiteTypography
        else -> SonivaFonts.typography
    }

    CompositionLocalProvider(
        LocalDensity provides scaledDensity,
        LocalAppThemeWeights provides activeWeights,
    ) {
        MaterialTheme(
            colorScheme = composeScheme,
            typography = typo,
            content = content,
        )
    }
}

/** Mobile-Faithful Smooth Player Theme Provider (`Theme.kt:94-103` + `PlayerThemePreviewView.kt` simplex morph). */
@Composable
fun SonivaPlayerTheme(content: @Composable () -> Unit) {
    val targetScheme = DesktopMaterialThemeState.currentPlayerScheme()
    val targetWeights = remember(DesktopMaterialThemeState.playerArtTheme, DesktopMaterialThemeState.playerCtrlTheme) {
        PlayerThemeWeights.targetFor(
            artId = DesktopMaterialThemeState.playerArtTheme,
            ctrlId = DesktopMaterialThemeState.playerCtrlTheme,
        )
    }

    var fromScheme by remember { mutableStateOf(targetScheme) }
    var toScheme by remember { mutableStateOf(targetScheme) }
    var fromWeights by remember { mutableStateOf(targetWeights) }
    var toWeights by remember { mutableStateOf(targetWeights) }
    val morphAnim = remember { Animatable(1f) }

    val targetKey = remember(
        targetScheme.seed,
        targetScheme.dark,
        targetScheme.primary,
        targetScheme.surface,
        targetWeights,
    ) {
        arrayOf(targetScheme.seed, targetScheme.dark, targetScheme.primary, targetScheme.surface, targetWeights).contentHashCode()
    }

    LaunchedEffect(targetKey) {
        val curT = morphAnim.value.coerceIn(0f, 1f)
        val curSch = if (curT >= 0.996f) toScheme else Scheme.lerp(fromScheme, toScheme, curT)
        val curW = if (curT >= 0.996f) toWeights else PlayerThemeWeights.lerp(fromWeights, toWeights, curT)
        if (curSch.surface == targetScheme.surface && curSch.primary == targetScheme.primary && curSch.dark == targetScheme.dark && curW == targetWeights) {
            return@LaunchedEffect
        }
        fromScheme = curSch
        toScheme = targetScheme
        fromWeights = curW
        toWeights = targetWeights
        morphAnim.snapTo(0f)
        morphAnim.animateTo(1f, spring(dampingRatio = 0.97f, stiffness = 195f))
    }

    val t = morphAnim.value.coerceIn(0f, 1f)
    val activeScheme = if (t >= 0.996f) toScheme else Scheme.lerp(fromScheme, toScheme, t)
    val activeWeights = if (t >= 0.996f) toWeights else PlayerThemeWeights.lerp(fromWeights, toWeights, t)
    val composeScheme = remember(activeScheme.surface, activeScheme.primary, activeScheme.surfaceContainer, activeScheme.dark) {
        activeScheme.toComposeColorScheme()
    }
    val typo = if (activeWeights.evArt > 0.5f || activeWeights.evCtrl > 0.5f) {
        SonivaFonts.everythingTypography
    } else {
        SonivaFonts.typography
    }

    CompositionLocalProvider(LocalPlayerThemeWeights provides activeWeights) {
        MaterialTheme(
            colorScheme = composeScheme,
            typography = typo,
            content = content,
        )
    }
}

/** GPU-tiled 1-draw-call `ShaderBrush` for Nothing OS / Everything dot-matrix canvas (replaces 6,000 CPU drawCircle calls!). */
@Composable
fun rememberEverythingDotBrush(dotColor: Color, stepDp: Dp = 20.dp, radiusDp: Dp = 0.85.dp): Brush {
    val density = LocalDensity.current
    val stepPx = with(density) { stepDp.roundToPx().coerceAtLeast(6) }
    val radPx = with(density) { radiusDp.toPx().coerceAtLeast(0.6f) }
    val argb = dotColor.toArgb()
    return remember(stepPx, radPx, argb) {
        val tileBmp = org.jetbrains.skia.Surface.makeRasterN32Premul(stepPx, stepPx).use { surf ->
            val p = Paint().apply {
                color = argb
                isAntiAlias = true
            }
            surf.canvas.drawCircle(stepPx * 0.5f, stepPx * 0.5f, radPx, p)
            surf.makeImageSnapshot().toComposeImageBitmap()
        }
        ShaderBrush(ImageShader(tileBmp, TileMode.Repeated, TileMode.Repeated))
    }
}

/**
 * Material 3 shape scale + macOS-inspired fluid critically-damped spring/easing tokens:
 *  - High initial responsiveness paired with silky critically-damped settle (`0.96..1.00`, zero rubbery bounce!),
 *    tuned for 100Hz-240Hz desktop displays.
 */
object M3 {
    val XS = 4.dp; val S = 8.dp; val M = 12.dp; val L = 16.dp; val LI = 20.dp; val XL = 28.dp; val XXL = 48.dp
    val SteepOutEasing = CubicBezierEasing(0.16f, 1.0f, 0.30f, 1.0f)
    fun <T> spatialFast() = spring<T>(dampingRatio = 0.98f, stiffness = 540f)
    fun <T> spatialDefault() = spring<T>(dampingRatio = 0.97f, stiffness = 340f)
    fun <T> spatialSlow() = spring<T>(dampingRatio = 0.98f, stiffness = 220f)
    fun <T> effectsFast() = spring<T>(dampingRatio = 1f, stiffness = 1150f)
    fun <T> effectsDefault() = spring<T>(dampingRatio = 1f, stiffness = 540f)
    fun <T> effectsSlow() = spring<T>(dampingRatio = 1f, stiffness = 280f)
    fun <T> liquid() = spring<T>(dampingRatio = 0.96f, stiffness = 290f)
    fun <T> liquidSoft() = spring<T>(dampingRatio = 0.98f, stiffness = 210f)
}

/** Zero-dependency SVG path bridge rendering :core [Ic] 24x24 icons crisply on GPU via Skia. */
object SonivaIconCache {
    private val cache = ConcurrentHashMap<String, ImageVector>()

    fun vectorFor(pathData: String): ImageVector = cache.computeIfAbsent(pathData) { d ->
        val nodes = PathParser().parsePathString(d).toNodes()
        ImageVector.Builder(
            name = "ic_${d.hashCode()}",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply {
            addPath(pathData = nodes, fill = SolidColor(Color.White))
        }.build()
    }
}

@Composable
fun SonivaIcon(
    pathData: String,
    contentDescription: String? = null,
    modifier: Modifier = Modifier.size(20.dp),
    tint: Color = MaterialTheme.colorScheme.onSurface,
) {
    Icon(
        imageVector = SonivaIconCache.vectorFor(pathData),
        contentDescription = contentDescription,
        modifier = modifier,
        tint = tint,
    )
}

/**
 * PC Special Monochrome Edition Soniva Brand Icon (`黒背景グレーアイコン`):
 *  - Obsidian black squircle (`#0F0F12`) + subtle `#2A2A32` rim + cool brushed silver-gray scallop (`#D0D0D8`)!
 *  - Mathematically centered on the scallop's true bounding-box center `(54.89, 53.72)` -> `(36.0, 36.0)`!
 */
object SonivaBrandIcon {
    const val COOKIE_PATH = "M54,30 C57.5,30 59,33.5 62,35 C65,36.5 69,35 71,38 C73,41 71,44.5 72,48 C73,51.5 77,53.5 77,57 C77,60.5 73,62 71.5,65 C70,68 71.5,72 68.5,74 C65.5,76 62,73.5 58.5,74 C55,74.5 53,78 49.5,77.5 C46,77 45,72.5 42,70.5 C39,68.5 35,69 33.5,65.5 C32,62 35.5,59.5 35.5,56 C35.5,52.5 31.5,49.5 33,46 C34.5,42.5 38.5,42.5 40.5,39.5 C42.5,36.5 42,32.5 45.5,31 C49,29.5 50.5,30 54,30 Z"
    const val PLAY_PATH = "M49,44 L49,66 C49,67.5 50.5,68.3 52,67.5 L66.5,56.6 C67.6,55.8 67.6,54.2 66.5,53.4 L52,42.5 C50.5,41.7 49,42.5 49,44 Z"
    private const val SQUIRCLE = "M34,18 L74,18 C82.8,18 90,25.2 90,34 L90,74 C90,82.8 82.8,90 74,90 L34,90 C25.2,90 18,82.8 18,74 L18,34 C18,25.2 25.2,18 34,18 Z"
    val BG = Color(0xFF0F0F12)
    val RIM = Color(0xFF2C2C34)
    val FG = Color(0xFFD0D0D8)

    val vector: ImageVector by lazy {
        ImageVector.Builder("soniva_mono_icon", 72.dp, 72.dp, 72f, 72f).apply {
            addGroup(translationX = -18f, translationY = -18f)
            addPath(
                pathData = PathParser().parsePathString(SQUIRCLE).toNodes(),
                fill = SolidColor(BG),
                stroke = SolidColor(RIM),
                strokeLineWidth = 1.6f,
            )
            clearGroup()
            // Exact optical center of COOKIE_PATH (54.89, 53.72) aligned to (36.0, 36.0)!
            addGroup(translationX = 36f - 54.89f, translationY = 36f - 53.72f)
            addPath(PathParser().parsePathString(COOKIE_PATH).toNodes(), fill = SolidColor(FG))
            addPath(PathParser().parsePathString(PLAY_PATH).toNodes(), fill = SolidColor(BG))
            clearGroup()
        }.build()
    }

    /** Logo-only mark (no outer squircle box) for rotating monochrome MorphBlob hero stages! */
    val logoOnlyVector: ImageVector by lazy {
        ImageVector.Builder("soniva_mono_mark", 56.dp, 56.dp, 56f, 56f).apply {
            addGroup(translationX = 28f - 54.89f, translationY = 28f - 53.72f)
            addPath(PathParser().parsePathString(COOKIE_PATH).toNodes(), fill = SolidColor(Color(0xFFDDDDE4)))
            addPath(PathParser().parsePathString(PLAY_PATH).toNodes(), fill = SolidColor(Color(0xFF141418)))
            clearGroup()
        }.build()
    }
}

@Composable
fun SonivaAppIcon(size: Dp = 24.dp, logoOnly: Boolean = false, modifier: Modifier = Modifier) {
    val vec = if (logoOnly) SonivaBrandIcon.logoOnlyVector else SonivaBrandIcon.vector
    Image(rememberVectorPainter(vec), contentDescription = "Soniva", modifier = modifier.size(size))
}

/**
 * 1:1 Skia Desktop port of Mobile `SolidBleed` (`app/src/main/java/app/soniva/ui/Blur.kt:453-755`):
 * Mirrors & stretches the jacket's actual outer edge strips outward across 3 progressive blur tiers
 * into pre-composited `(blurOut, sharpOut)` bitmaps so the Full Player draws Solid in 1 GPU drawImage
 * call with zero per-frame saveLayer instability and zero double-image ghosting.
 */
object DesktopSolidBleed {
    data class Tiers(val soft: SkiaImage?, val mid: SkiaImage?, val deep: SkiaImage?)
    data class AxisMap(val scale: Float, val translate: Float)
    data class PairBitmap(val blurOut: ImageBitmap, val sharpOut: ImageBitmap)
    data class ExpandMorph(
        val artEdgeFeatherPrimary: Float,
        val artEdgeFeatherSecondary: Float,
        val artSecondarySpan: Float,
        val bleedAlpha: Float,
        val bleedBlurMix: Float,
        val artHide: Float,
    )

    fun stripFrac(marginPx: Float, coverSide: Float, stretch: Float, minFrac: Float, maxFrac: Float): Float {
        if (marginPx <= 0.5f || coverSide <= 1f || stretch <= 0.1f) return minFrac
        return ((marginPx / coverSide) / stretch).coerceIn(minFrac, maxFrac)
    }

    fun axisMap(srcStart: Float, srcEnd: Float, dstStart: Float, dstEnd: Float, mirrored: Boolean): AxisMap {
        val sSpan = (srcEnd - srcStart).coerceAtLeast(1e-4f)
        val dSpan = dstEnd - dstStart
        return if (!mirrored) {
            val sc = dSpan / sSpan
            AxisMap(sc, dstStart - srcStart * sc)
        } else {
            val sc = -dSpan / sSpan
            AxisMap(sc, dstEnd - srcStart * sc)
        }
    }

    private fun smoothstep(edge0: Float, edge1: Float, x: Float): Float {
        val t = ((x - edge0) / (edge1 - edge0)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    fun expandMorph(expandP: Float): ExpandMorph {
        val p = expandP.coerceIn(0f, 1f)
        val f = smoothstep(0.14f, 0.68f, p)
        val settle = smoothstep(0.76f, 0.98f, p)
        return ExpandMorph(
            artEdgeFeatherPrimary = f,
            artEdgeFeatherSecondary = f,
            artSecondarySpan = 0.14f - 0.07f * settle,
            bleedAlpha = smoothstep(0.14f, 0.72f, p),
            bleedBlurMix = 1f - smoothstep(0.88f, 0.98f, p),
            artHide = smoothstep(0.90f, 0.99f, p),
        )
    }

    internal fun argbToSkiaImage(px: IntArray, w: Int, h: Int): SkiaImage {
        val bytes = ByteArray(px.size * 4)
        for (i in px.indices) {
            val p = px[i]
            val o = i * 4
            bytes[o] = (p and 0xFF).toByte()
            bytes[o + 1] = ((p ushr 8) and 0xFF).toByte()
            bytes[o + 2] = ((p ushr 16) and 0xFF).toByte()
            bytes[o + 3] = ((p ushr 24) and 0xFF).toByte()
        }
        return SkiaImage.makeRaster(ImageInfo(w, h, ColorType.BGRA_8888, ColorAlphaType.UNPREMUL), bytes, w * 4)
    }

    internal fun readSquareScaledArgb(img: SkiaImage, w: Int, h: Int): IntArray {
        val out = IntArray(w * h)
        SkiaSurface.makeRasterN32Premul(w, h).use { surf ->
            val sq = min(img.width, img.height).toFloat()
            val sx = (img.width - sq) * 0.5f
            val sy = (img.height - sq) * 0.5f
            surf.canvas.drawImageRect(
                img,
                SkiaRect.makeXYWH(sx, sy, sq, sq),
                SkiaRect.makeWH(w.toFloat(), h.toFloat()),
                SamplingMode.LINEAR,
                null,
                true,
            )
            surf.makeImageSnapshot().use { snap ->
                snap.toComposeImageBitmap().readPixels(out)
            }
        }
        return out
    }

    private fun makeSquareBlur(src: SkiaImage, size: Int, radius: Int): SkiaImage? = try {
        val px = readSquareScaledArgb(src, size, size)
        val tmp = IntArray(px.size)
        BlurMath.blurPixels(px, tmp, size, size, radius = radius, passes = 3)
        argbToSkiaImage(px, size, size)
    } catch (_: Throwable) { null }

    fun prepareTiers(src: SkiaImage): Tiers = Tiers(
        soft = makeSquareBlur(src, 120, 3),
        mid = makeSquareBlur(src, 64, 5),
        deep = makeSquareBlur(src, 24, 6),
    )

    private fun drawMappedStrip(
        c: SkiaCanvas,
        img: SkiaImage,
        p: Paint,
        sL: Float, sT: Float, sR: Float, sB: Float,
        dL: Float, dT: Float, dR: Float, dB: Float,
        flipX: Boolean,
        flipY: Boolean,
    ) {
        if (dR - dL <= 0.5f || dB - dT <= 0.5f) return
        val mx = axisMap(sL, sR, dL, dR, flipX)
        val my = axisMap(sT, sB, dT, dB, flipY)
        val mat = Matrix33.makeTranslate(mx.translate, my.translate)
            .makeConcat(Matrix33.makeScale(mx.scale, my.scale))
        val sh = img.makeShader(SkiaFilterTileMode.CLAMP, SkiaFilterTileMode.CLAMP, SamplingMode.LINEAR, mat)
        try {
            p.shader = sh
            c.drawRect(SkiaRect.makeLTRB(dL, dT, dR, dB), p)
            p.shader = null
        } finally {
            sh.close()
        }
    }

    private fun drawEdgeStretched(
        c: SkiaCanvas,
        img: SkiaImage,
        wf: Float, hf: Float,
        artL: Float, artT: Float, artR: Float, artB: Float,
    ) {
        if (img.width <= 0 || img.height <= 0) return
        val bw = img.width.toFloat(); val bh = img.height.toFloat()
        val sq = min(bw, bh)
        val srcL = (bw - sq) * 0.5f
        val srcT = (bh - sq) * 0.5f
        val srcR = srcL + sq
        val srcB = srcT + sq
        val side = (artR - artL).coerceAtLeast(1f)
        Paint().apply { isAntiAlias = true }.use { p ->
            if ((artL > 0.5f || artR < wf - 0.5f) && (artT > 0.5f || artB < hf - 0.5f)) {
                drawMappedStrip(c, img, p, srcL, srcT, srcR, srcB, 0f, 0f, wf, hf, flipX = false, flipY = false)
            }
            drawMappedStrip(c, img, p, srcL, srcT, srcR, srcB, artL, artT, artR, artB, flipX = false, flipY = false)
            if (artT > 0.5f) {
                val tf = stripFrac(artT, side, stretch = 2.3f, minFrac = 0.06f, maxFrac = 0.16f)
                drawMappedStrip(c, img, p, srcL, srcT, srcR, srcT + sq * tf, artL, 0f, artR, artT, flipX = false, flipY = true)
            }
            val botH = hf - artB
            if (botH > 0.5f) {
                val bf = stripFrac(botH, side, stretch = 3.2f, minFrac = 0.12f, maxFrac = 0.28f)
                drawMappedStrip(c, img, p, srcL, srcB - sq * bf, srcR, srcB, artL, artB, artR, hf, flipX = false, flipY = true)
            }
            if (artL > 0.5f) {
                val lf = stripFrac(artL, side, stretch = 2.3f, minFrac = 0.06f, maxFrac = 0.16f)
                drawMappedStrip(c, img, p, srcL, srcT, srcL + sq * lf, srcB, 0f, artT, artL, artB, flipX = true, flipY = false)
            }
            val rightW = wf - artR
            if (rightW > 0.5f) {
                val rf = stripFrac(rightW, side, stretch = 3.2f, minFrac = 0.12f, maxFrac = 0.28f)
                drawMappedStrip(c, img, p, srcR - sq * rf, srcT, srcR, srcB, artR, artT, wf, artB, flipX = true, flipY = false)
            }
        }
    }

    private fun drawMaskedLayer(
        c: SkiaCanvas,
        wf: Float, hf: Float,
        isL: Boolean,
        stops: IntArray,
        pos: FloatArray,
        drawContent: (SkiaCanvas) -> Unit,
    ) {
        Paint().apply { isAntiAlias = true }.use { lp ->
            Paint().apply {
                isAntiAlias = true
                blendMode = SkiaBlendMode.DST_IN
            }.use { mp ->
                val grad = if (isL) SkiaShader.makeLinearGradient(0f, 0f, wf, 0f, stops, pos)
                else SkiaShader.makeLinearGradient(0f, 0f, 0f, hf, stops, pos)
                try {
                    mp.shader = grad
                    val sc = c.saveLayer(0f, 0f, wf, hf, lp)
                    drawContent(c)
                    c.drawRect(SkiaRect.makeWH(wf, hf), mp)
                    c.restoreToCount(sc)
                } finally {
                    mp.shader = null
                    grad.close()
                }
            }
        }
    }

    fun compose(
        src: SkiaImage,
        tiers: Tiers?,
        cw: Int,
        ch: Int,
        cxFrac: Float,
        cyFrac: Float,
        landscape: Boolean,
    ): PairBitmap? {
        if (cw <= 0 || ch <= 0 || src.width <= 0 || src.height <= 0) return null
        val wf = cw.toFloat(); val hf = ch.toFloat()
        val cx = wf * cxFrac; val cy = hf * cyFrac
        val side = if (!landscape) wf else min(hf, wf * 0.50f)
        val artL = if (!landscape) 0f else (cx - side * 0.5f).coerceIn(0f, (wf - side).coerceAtLeast(0f))
        val artR = (artL + side).coerceAtMost(wf)
        val artT = (cy - side * 0.5f).coerceIn(0f, (hf - side).coerceAtLeast(0f))
        val artB = (artT + side).coerceAtMost(hf)

        val useTiers = tiers ?: prepareTiers(src)
        val deep = useTiers.deep ?: useTiers.mid ?: src
        val mid = useTiers.mid
        val soft = useTiers.soft

        val blurImg: SkiaImage = SkiaSurface.makeRasterN32Premul(cw, ch).use { surf ->
            drawEdgeStretched(surf.canvas, deep, wf, hf, artL, artT, artR, artB)
            surf.makeImageSnapshot()
        }

        val sharpImg: SkiaImage = SkiaSurface.makeRasterN32Premul(cw, ch).use { surf ->
            val scCanvas = surf.canvas
            scCanvas.drawImage(blurImg, 0f, 0f)

            val axisLen = if (!landscape) hf else wf
            val startPos = (if (!landscape) artT else artL) / axisLen
            val endPos = (if (!landscape) artB else artR) / axisLen
            val tailLen = (1f - endPos).coerceAtLeast(0.01f)

            if (mid != null) {
                val midTail1 = (endPos + tailLen * 0.36f).coerceAtMost(0.96f)
                val midTail2 = (endPos + tailLen * 0.72f).coerceAtMost(0.99f)
                val midEnd = (endPos + tailLen * 0.90f).coerceAtMost(1f)
                drawMaskedLayer(
                    scCanvas, wf, hf, landscape,
                    stops = intArrayOf(0xD8000000.toInt(), 0xFF000000.toInt(), 0xFF000000.toInt(), 0x9E000000.toInt(), 0x26000000, 0x00000000),
                    pos = floatArrayOf(0f, startPos.coerceIn(0f, 0.45f), endPos.coerceIn(0.20f, 0.94f), midTail1, midTail2, midEnd),
                ) { c -> drawEdgeStretched(c, mid, wf, hf, artL, artT, artR, artB) }
            }

            if (soft != null) {
                val softTail1 = (endPos + tailLen * 0.16f).coerceAtMost(0.96f)
                val softTail2 = (endPos + tailLen * 0.34f).coerceAtMost(0.98f)
                val softEnd = (endPos + tailLen * 0.48f).coerceAtMost(1f)
                drawMaskedLayer(
                    scCanvas, wf, hf, landscape,
                    stops = intArrayOf(0x38000000, 0xE6000000.toInt(), 0xFF000000.toInt(), 0x99000000.toInt(), 0x28000000, 0x00000000),
                    pos = floatArrayOf(0f, startPos.coerceIn(0f, 0.45f), endPos.coerceIn(0.20f, 0.94f), softTail1, softTail2, softEnd),
                ) { c -> drawEdgeStretched(c, soft, wf, hf, artL, artT, artR, artB) }
            }

            // Tier 3: razor-sharp 1:1 square jacket softly feathered on all 4 sides into stretched borders
            val bw = src.width.toFloat(); val bh = src.height.toFloat()
            val sq = min(bw, bh)
            val sL = (bw - sq) * 0.5f; val sT = (bh - sq) * 0.5f
            val sideFrac = (side / axisLen).coerceAtLeast(0.10f)
            val inStart = (startPos + sideFrac * 0.08f).coerceAtMost(endPos - sideFrac * 0.20f)
            val outStart = (endPos - sideFrac * 0.15f).coerceAtLeast(inStart + 0.05f)
            val outMid = (endPos - sideFrac * 0.05f).coerceAtLeast(outStart + 0.02f)
            val hasLeadMargin = startPos > 0.008f
            val perpStops = intArrayOf(0x00000000, 0xFF000000.toInt(), 0xFF000000.toInt(), 0x00000000)
            val perpPos = floatArrayOf(0f, 0.07f, 0.93f, 1f)

            drawMaskedLayer(
                scCanvas, wf, hf, landscape,
                stops = if (hasLeadMargin) {
                    intArrayOf(0x00000000, 0x00000000, 0xFF000000.toInt(), 0xFF000000.toInt(), 0x8C000000.toInt(), 0x00000000)
                } else {
                    intArrayOf(0xFF000000.toInt(), 0xFF000000.toInt(), 0xFF000000.toInt(), 0x8C000000.toInt(), 0x00000000)
                },
                pos = if (hasLeadMargin) {
                    floatArrayOf(0f, startPos, inStart, outStart, outMid, endPos)
                } else {
                    floatArrayOf(0f, inStart, outStart, outMid, endPos)
                },
            ) { c ->
                Paint().apply { isAntiAlias = true }.use { p ->
                    drawMappedStrip(c, src, p, sL, sT, sL + sq, sT + sq, artL, artT, artR, artB, flipX = false, flipY = false)
                }
                Paint().apply {
                    isAntiAlias = true
                    blendMode = SkiaBlendMode.DST_IN
                }.use { perpPaint ->
                    val perpGrad = if (!landscape) SkiaShader.makeLinearGradient(artL, 0f, artR, 0f, perpStops, perpPos)
                    else SkiaShader.makeLinearGradient(0f, artT, 0f, artB, perpStops, perpPos)
                    try {
                        perpPaint.shader = perpGrad
                        c.drawRect(SkiaRect.makeLTRB(artL, artT, artR, artB), perpPaint)
                    } finally {
                        perpPaint.shader = null
                        perpGrad.close()
                    }
                }
            }
            surf.makeImageSnapshot()
        }

        val pair = PairBitmap(
            blurOut = blurImg.toComposeImageBitmap(),
            sharpOut = sharpImg.toComposeImageBitmap(),
        )
        blurImg.close()
        sharpImg.close()
        if (tiers == null) {
            useTiers.soft?.close()
            useTiers.mid?.close()
            useTiers.deep?.close()
        }
        return pair
    }
}

/**
 * 1:1 Skia Desktop port of Mobile `NothingAtmosphere` (`app/src/main/java/app/soniva/ui/Blur.kt:1065-1295`):
 *  - Dark mode: smooth 3-pass blurred artwork graded deep moody (`lum ~ 3..82/255`, capped `118/255`).
 *  - Light mode: smooth 3-pass blurred artwork graded bright airy frosted paper (`lum ~ 186..244/255` + 28% jacket tint).
 *  - 1:1 physical-pixel subtle micro-grain (`ImageShader` cached once -> zero per-frame allocation).
 */
object DesktopNothingAtmosphere {
    const val TILE_SIZE = 256
    const val FROST_SIZE = 160
    data class FrostPair(val dark: ImageBitmap, val light: ImageBitmap)

    val grainBrush: ShaderBrush by lazy {
        val px = generateGrainPixels(TILE_SIZE)
        val bmp = DesktopSolidBleed.argbToSkiaImage(px, TILE_SIZE, TILE_SIZE).use { it.toComposeImageBitmap() }
        ShaderBrush(ImageShader(bmp, TileMode.Repeated, TileMode.Repeated))
    }

    fun frostedGlassPixels(srcPx: IntArray, w: Int, h: Int, dark: Boolean = true): IntArray {
        val n = w * h
        if (n <= 0 || srcPx.size < n) return IntArray(0)
        val blurred = srcPx.copyOf(n)
        val tmp = IntArray(n)
        val rad = (min(w, h) * 0.088f).roundToInt().coerceAtLeast(4)
        BlurMath.blurPixels(blurred, tmp, w, h, rad, passes = 3)
        return gradeBlurredPixels(blurred, n, dark)
    }

    fun gradeBlurredPixels(blurred: IntArray, n: Int, dark: Boolean): IntArray {
        var minL = 255f
        var maxL = 0f
        for (i in 0 until n) {
            val p = blurred[i]
            val r = (p ushr 16) and 0xFF; val g = (p ushr 8) and 0xFF; val b = p and 0xFF
            val lum = 0.299f * r + 0.587f * g + 0.114f * b
            if (lum < minL) minL = lum
            if (lum > maxL) maxL = lum
        }
        val spanL = (maxL - minL).coerceAtLeast(20f)
        val out = IntArray(n)
        for (i in 0 until n) {
            val p = blurred[i]
            var r = ((p ushr 16) and 0xFF).toFloat()
            var g = ((p ushr 8) and 0xFF).toFloat()
            var b = (p and 0xFF).toFloat()
            val lum = 0.299f * r + 0.587f * g + 0.114f * b
            val normT = ((lum - minL) / spanL).coerceIn(0f, 1f)
            val absT = (lum / 255f).coerceIn(0f, 1f)
            val t = (normT * 0.62f + absT * 0.38f).coerceIn(0f, 1f)
            val smooth = t * t * (3f - 2f * t)

            if (dark) {
                r = lum + (r - lum) * 0.82f
                g = lum + (g - lum) * 0.82f
                b = lum + (b - lum) * 0.82f
                val curved = smooth * kotlin.math.sqrt(smooth.toDouble()).toFloat()
                val targetLum = 2.5f + curved * 79.5f
                val gain = targetLum / lum.coerceAtLeast(1.5f)
                val nr = (r * gain + 1.5f).roundToInt().coerceIn(0, 118)
                val ng = (g * gain + 1.5f).roundToInt().coerceIn(0, 118)
                val nb = (b * gain + 2.0f).roundToInt().coerceIn(0, 122)
                out[i] = (0xFF shl 24) or (nr shl 16) or (ng shl 8) or nb
            } else {
                r = lum + (r - lum) * 0.72f
                g = lum + (g - lum) * 0.72f
                b = lum + (b - lum) * 0.72f
                val targetLum = 186.0f + smooth * 56.0f
                val tintMix = 0.28f
                val nr = (targetLum * (1f - tintMix) + (175f + r * 0.30f) * tintMix).roundToInt().coerceIn(168, 246)
                val ng = (targetLum * (1f - tintMix) + (175f + g * 0.30f) * tintMix).roundToInt().coerceIn(168, 246)
                val nb = (targetLum * (1f - tintMix) + (177f + b * 0.30f) * tintMix).roundToInt().coerceIn(170, 248)
                out[i] = (0xFF shl 24) or (nr shl 16) or (ng shl 8) or nb
            }
        }
        return out
    }

    fun frostedBackdropPair(src: SkiaImage, size: Int = FROST_SIZE): FrostPair? = try {
        val px = DesktopSolidBleed.readSquareScaledArgb(src, size, size)
        val n = size * size
        val tmp = IntArray(n)
        val rad = (size * 0.088f).roundToInt().coerceAtLeast(4)
        BlurMath.blurPixels(px, tmp, size, size, rad, passes = 3)
        val darkPx = gradeBlurredPixels(px, n, dark = true)
        val lightPx = gradeBlurredPixels(px, n, dark = false)
        val darkBmp = DesktopSolidBleed.argbToSkiaImage(darkPx, size, size).use { it.toComposeImageBitmap() }
        val lightBmp = DesktopSolidBleed.argbToSkiaImage(lightPx, size, size).use { it.toComposeImageBitmap() }
        FrostPair(dark = darkBmp, light = lightBmp)
    } catch (_: Throwable) { null }

    fun generateGrainPixels(size: Int = TILE_SIZE): IntArray {
        val n = size * size
        val out = IntArray(n)
        var state = 0x4E544847_31505847L // "NTHG1PXG"
        fun nextUnit(): Float {
            state += -0x61c8864680b583ebL
            var z = state
            z = (z xor (z ushr 30)) * -0x40a7b892e31b1a47L
            z = (z xor (z ushr 27)) * -0x6b2fb644ecceee15L
            z = z xor (z ushr 31)
            return ((z ushr 40).toInt() / 8388607.5f) - 1f
        }
        for (i in 0 until n) {
            val v = ((nextUnit() + nextUnit() + nextUnit()) * 0.57735f).coerceIn(-1.4f, 1.4f)
            if (v >= 0f) {
                val a = (v * 0.032f * 255f).toInt().coerceIn(0, 11)
                out[i] = (a shl 24) or 0x00FFFFFF
            } else {
                val a = (-v * 0.040f * 255f).toInt().coerceIn(0, 14)
                out[i] = (a shl 24)
            }
        }
        return out
    }

    /** 4-stop vertical atmospheric veil matching Mobile `NothingAtmosphere.draw` (`Blur.kt:1265-1278`). */
    fun veilBrush(hasFrostedBitmap: Boolean, dark: Boolean, strength: Float = 1f): Brush {
        val a = strength.coerceIn(0f, 1f)
        val base = if (dark) Color.Black else Color(0xFFF4F4F6)
        val c0 = base.copy(alpha = (if (hasFrostedBitmap) (if (dark) 0.34f else 0.24f) else (if (dark) 0.66f else 0.74f)) * a)
        val c1 = base.copy(alpha = (if (hasFrostedBitmap) (if (dark) 0.14f else 0.06f) else (if (dark) 0.50f else 0.62f)) * a)
        val c2 = base.copy(alpha = (if (hasFrostedBitmap) (if (dark) 0.18f else 0.10f) else (if (dark) 0.54f else 0.66f)) * a)
        val c3 = base.copy(alpha = (if (hasFrostedBitmap) (if (dark) 0.44f else 0.32f) else (if (dark) 0.72f else 0.80f)) * a)
        return Brush.verticalGradient(0f to c0, 0.34f to c1, 0.70f to c2, 1f to c3)
    }
}

/**
 * Async Skia GPU image cache + disk cache + artwork seed extractor + blurred / SolidBleed / NothingAtmosphere builders.
 * Downscales oversized decoded bitmaps to [sizePx] on the background IO thread so scrolling lists
 * never upload or sample 1200x1200+ textures on 48dp thumbnails!
 */
object DesktopArtCache {
    data class LoadedArt(val bitmap: ImageBitmap, val seed: Int?)

    private val mem: MutableMap<String, LoadedArt> = Collections.synchronizedMap(
        object : LinkedHashMap<String, LoadedArt>(160, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, LoadedArt>?): Boolean = size > 160
        },
    )
    private val blurMem: MutableMap<String, ImageBitmap> = Collections.synchronizedMap(
        object : LinkedHashMap<String, ImageBitmap>(16, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ImageBitmap>?): Boolean = size > 16
        },
    )
    private val frostMem: MutableMap<String, DesktopNothingAtmosphere.FrostPair> = Collections.synchronizedMap(
        object : LinkedHashMap<String, DesktopNothingAtmosphere.FrostPair>(12, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, DesktopNothingAtmosphere.FrostPair>?): Boolean = size > 12
        },
    )
    private val solidMem: MutableMap<String, DesktopSolidBleed.PairBitmap> = Collections.synchronizedMap(
        object : LinkedHashMap<String, DesktopSolidBleed.PairBitmap>(8, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, DesktopSolidBleed.PairBitmap>?): Boolean = size > 8
        },
    )
    private val diskDir: File get() = File(SonivaRuntime.cacheDir, "img").apply { mkdirs() }

    fun getCached(url: String?, sizePx: Int): LoadedArt? {
        if (url.isNullOrBlank()) return null
        return mem["$sizePx|$url"]
    }

    /**
     * Returns an exact-size cached [LoadedArt] if present, or the best already-decoded size for [url]
     * (e.g. `180px` thumbnail while `720px` full jacket decodes) so shared artwork parts NEVER blink blank!
     */
    fun getBestCached(url: String?, preferredSizePx: Int): Pair<LoadedArt, Int>? {
        if (url.isNullOrBlank()) return null
        mem["$preferredSizePx|$url"]?.let { return it to preferredSizePx }
        val suffix = "|$url"
        var bestArt: LoadedArt? = null
        var bestSz = -1
        synchronized(mem) {
            for ((k, v) in mem) {
                if (k.endsWith(suffix)) {
                    val bar = k.indexOf('|')
                    val sz = if (bar > 0) k.substring(0, bar).toIntOrNull() ?: 0 else 0
                    if (sz > bestSz) {
                        bestSz = sz
                        bestArt = v
                    }
                }
            }
        }
        return bestArt?.let { it to bestSz }
    }

    fun clearCache() {
        mem.clear()
        blurMem.clear()
        frostMem.clear()
        solidMem.clear()
        try { diskDir.listFiles()?.forEach { it.delete() } } catch (_: Throwable) { }
    }

    fun loadAsync(url: String?, sizePx: Int = 300, extractSeed: Boolean = false, onReady: (LoadedArt?) -> Unit) {
        if (url.isNullOrBlank()) { onReady(null); return }
        val key = "$sizePx|$url"
        mem[key]?.let { if (!extractSeed || it.seed != null) { onReady(it); return } }

        SonivaRuntime.io.execute {
            DesktopBootstrap.awaitServicesReady()
            val loaded = try {
                val bytes = fetchBytes(url, sizePx) ?: return@execute SonivaRuntime.ui { onReady(null) }
                val skImg = SkiaImage.makeFromEncoded(bytes)
                val seed = if (extractSeed) extractSeedFromSkia(skImg) else null
                val composeBmp = downscaleIfOversized(skImg, sizePx)
                val res = LoadedArt(composeBmp, seed)
                mem[key] = res
                res
            } catch (_: Throwable) { null }
            SonivaRuntime.ui { onReady(loaded) }
        }
    }

    private fun downscaleIfOversized(img: SkiaImage, targetPx: Int): ImageBitmap {
        val cap = (targetPx * 1.25f).roundToInt().coerceAtLeast(64)
        val maxDim = max(img.width, img.height)
        if (maxDim <= cap) return img.toComposeImageBitmap()
        val ratio = targetPx.toFloat() / maxDim.toFloat()
        val dstW = (img.width * ratio).roundToInt().coerceAtLeast(16)
        val dstH = (img.height * ratio).roundToInt().coerceAtLeast(16)
        return org.jetbrains.skia.Surface.makeRasterN32Premul(dstW, dstH).use { surf ->
            surf.canvas.drawImageRect(
                img,
                org.jetbrains.skia.Rect.makeWH(img.width.toFloat(), img.height.toFloat()),
                org.jetbrains.skia.Rect.makeWH(dstW.toFloat(), dstH.toFloat()),
                SamplingMode.LINEAR,
                null,
                true,
            )
            surf.makeImageSnapshot().toComposeImageBitmap()
        }
    }

    fun loadBlurredBackdropAsync(url: String?, onReady: (ImageBitmap?) -> Unit) {
        if (url.isNullOrBlank()) { onReady(null); return }
        blurMem[url]?.let { onReady(it); return }
        SonivaRuntime.io.execute {
            DesktopBootstrap.awaitServicesReady()
            val bmp = try {
                val bytes = fetchBytes(url, 160) ?: return@execute SonivaRuntime.ui { onReady(null) }
                val skImg = SkiaImage.makeFromEncoded(bytes)
                val sz = 56
                val px = readScaledArgb(skImg, sz, sz)
                val tmp = IntArray(px.size)
                BlurMath.blurPixels(px, tmp, sz, sz, radius = 6, passes = 3)
                val outBytes = ByteArray(px.size * 4)
                for (i in px.indices) {
                    val p = px[i]
                    val o = i * 4
                    outBytes[o] = (p and 0xFF).toByte()
                    outBytes[o + 1] = ((p ushr 8) and 0xFF).toByte()
                    outBytes[o + 2] = ((p ushr 16) and 0xFF).toByte()
                    outBytes[o + 3] = ((p ushr 24) and 0xFF).toByte()
                }
                val info = ImageInfo(sz, sz, ColorType.BGRA_8888, ColorAlphaType.UNPREMUL)
                val blurred = SkiaImage.makeRaster(info, outBytes, sz * 4).toComposeImageBitmap()
                blurMem[url] = blurred
                blurred
            } catch (_: Throwable) { null }
            SonivaRuntime.ui { onReady(bmp) }
        }
    }

    fun getCachedNothingFrost(url: String?): DesktopNothingAtmosphere.FrostPair? =
        if (url.isNullOrBlank()) null else frostMem[url]

    /** Computes Mobile's tone-graded (dark, light) blurred Everything backdrop pair off-thread (~2ms). */
    fun loadNothingFrostPairAsync(url: String?, onReady: (DesktopNothingAtmosphere.FrostPair?) -> Unit) {
        if (url.isNullOrBlank()) { onReady(null); return }
        frostMem[url]?.let { onReady(it); return }
        SonivaRuntime.io.execute {
            DesktopBootstrap.awaitServicesReady()
            val pair = try {
                val bytes = fetchBytes(url, 240) ?: return@execute SonivaRuntime.ui { onReady(null) }
                SkiaImage.makeFromEncoded(bytes).use { skImg ->
                    DesktopNothingAtmosphere.frostedBackdropPair(skImg)?.also { frostMem[url] = it }
                }
            } catch (_: Throwable) { null }
            SonivaRuntime.ui { onReady(pair) }
        }
    }

    fun getCachedSolidBleed(url: String?, cw: Int, ch: Int, landscape: Boolean): DesktopSolidBleed.PairBitmap? {
        if (url.isNullOrBlank()) return null
        val bucketW = (cw / 32).coerceAtLeast(2)
        val bucketH = (ch / 32).coerceAtLeast(2)
        return solidMem["$url|$bucketW|$bucketH|$landscape"]
    }

    /** Composes Mobile's 3-tier edge-stretched SolidBleed (blurOut, sharpOut) pair off-thread (~4ms). */
    fun loadSolidBleedAsync(
        url: String?,
        refW: Int,
        refH: Int,
        cxFrac: Float,
        cyFrac: Float,
        landscape: Boolean,
        onReady: (DesktopSolidBleed.PairBitmap?) -> Unit,
    ) {
        if (url.isNullOrBlank() || refW <= 0 || refH <= 0) { onReady(null); return }
        val maxShort = 540f
        val down = (maxShort / min(refW, refH).coerceAtLeast(1)).coerceAtMost(1f)
        val cw = (refW * down).roundToInt().coerceAtLeast(64)
        val ch = (refH * down).roundToInt().coerceAtLeast(64)
        val bucketW = (cw / 32).coerceAtLeast(2)
        val bucketH = (ch / 32).coerceAtLeast(2)
        val key = "$url|$bucketW|$bucketH|$landscape"
        solidMem[key]?.let { onReady(it); return }
        SonivaRuntime.io.execute {
            DesktopBootstrap.awaitServicesReady()
            val pair = try {
                val bytes = fetchBytes(url, 720) ?: return@execute SonivaRuntime.ui { onReady(null) }
                SkiaImage.makeFromEncoded(bytes).use { skImg ->
                    DesktopSolidBleed.compose(skImg, null, cw, ch, cxFrac, cyFrac, landscape)?.also {
                        solidMem[key] = it
                    }
                }
            } catch (_: Throwable) { null }
            SonivaRuntime.ui { onReady(pair) }
        }
    }

    private fun fetchBytes(url: String, sizePx: Int): ByteArray? {
        if (url.startsWith(LocalTrackMeta.ART_SCHEME)) {
            return DesktopLocalLibrary.loadArtworkBytes(url)
        }
        val resolved = ImageUrls.sized(url, sizePx)
        val f = File(diskDir, "${md5(resolved)}.img")
        if (f.isFile && f.length() > 128L) {
            try { return f.readBytes() } catch (_: Throwable) { }
        }
        val req = Request.Builder().url(resolved).header("User-Agent", Http.desktopUA).build()
        val fetched = Http.client.newCall(req).execute().use { r ->
            if (!r.isSuccessful) null else r.body()?.bytes()?.takeIf { it.isNotEmpty() }
        } ?: return null
        try { f.writeBytes(fetched) } catch (_: Throwable) { }
        return fetched
    }

    private fun extractSeedFromSkia(img: SkiaImage): Int? = try {
        ColorMath.seedFromPixels(readScaledArgb(img, 24, 24))
    } catch (_: Throwable) { null }

    private fun readScaledArgb(img: SkiaImage, w: Int, h: Int): IntArray {
        val out = IntArray(w * h)
        org.jetbrains.skia.Surface.makeRasterN32Premul(w, h).use { surf ->
            val sq = min(img.width, img.height).toFloat()
            val sx = (img.width - sq) * 0.5f
            val sy = (img.height - sq) * 0.5f
            surf.canvas.drawImageRect(
                img,
                org.jetbrains.skia.Rect.makeXYWH(sx, sy, sq, sq),
                org.jetbrains.skia.Rect.makeWH(w.toFloat(), h.toFloat()),
            )
            surf.makeImageSnapshot().use { snap ->
                snap.toComposeImageBitmap().readPixels(out)
            }
        }
        return out
    }

    private fun md5(s: String): String =
        MessageDigest.getInstance("MD5").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }
}

/**
 * Seamless In-Place Upgrading GPU Artwork Component:
 *  - Displays any already-cached thumbnail immediately (`alpha = 1f`) when [fetchSizePx] increases (e.g. `180 -> 720`
 *    during `再生バー ⇔ 再生画面` morph) and swaps only the internal [ImageBitmap] in-place once full-res decoding finishes!
 */
@Composable
fun SonivaArtwork(
    url: String?,
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 12.dp,
    circle: Boolean = false,
    fetchSizePx: Int = 300,
    placeholderIcon: String = Ic.NOTE,
    extractSeed: Boolean = false,
    onSeedExtracted: ((Int?) -> Unit)? = null,
) {
    val initial = remember(url) { DesktopArtCache.getBestCached(url, fetchSizePx) }
    var art by remember(url) { mutableStateOf(initial?.first) }
    var loadedSizePx by remember(url) { mutableStateOf(initial?.second ?: 0) }
    val hadImmediateHit = remember(url) { initial != null }

    LaunchedEffect(url, fetchSizePx, extractSeed) {
        if (url.isNullOrBlank()) {
            art = null
            loadedSizePx = 0
            return@LaunchedEffect
        }
        if (art != null && loadedSizePx >= fetchSizePx && (!extractSeed || art?.seed != null)) {
            if (extractSeed) onSeedExtracted?.invoke(art?.seed)
            return@LaunchedEffect
        }
        DesktopArtCache.loadAsync(url, fetchSizePx, extractSeed) { loaded ->
            if (loaded != null) {
                art = loaded
                loadedSizePx = fetchSizePx
                if (extractSeed) onSeedExtracted?.invoke(loaded.seed)
            }
        }
    }
    val alpha by animateFloatAsState(
        targetValue = if (art != null) 1f else 0f,
        animationSpec = if (hadImmediateHit) tween(0) else tween(170, easing = M3.SteepOutEasing),
        label = "artAlpha",
    )
    val shape = if (circle) CircleShape else RoundedCornerShape(cornerRadius)
    Box(
        modifier = modifier.clip(shape).background(MaterialTheme.colorScheme.surfaceContainerHighest),
        contentAlignment = Alignment.Center,
    ) {
        if (art == null) {
            SonivaIcon(
                pathData = placeholderIcon,
                modifier = Modifier.size(22.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
            )
        }
        art?.let { loaded ->
            Image(
                bitmap = loaded.bitmap,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize().graphicsLayer { this.alpha = if (hadImmediateHit) 1f else alpha },
            )
        }
    }
}

fun fmtTimeMs(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val h = totalSec / 3600L
    val m = (totalSec % 3600L) / 60L
    val s = totalSec % 60L
    return if (h > 0L) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}
