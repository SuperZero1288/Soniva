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
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.Paint
import org.jetbrains.skia.SamplingMode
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
     *  - `Everything` (Jacket or Controls) respects Light/Dark mode (`!isDark()` -> crisp white `#FFFFFF` hardware plinth on `#F2F2F2`).
     *  - Material / Solid / Lean also honor Light/Dark mode on PC so switching `"テーマモード"` between Light & Dark
     *    visibly transforms Now Playing surfaces, frosted backdrops, lyrics, and controls cleanly!
     */
    fun isPlayerLight(): Boolean = !isDark()
    fun isEverythingPlayerLight(): Boolean =
        (PlayerTheme.isEverythingArt(playerArtTheme) || PlayerTheme.isEverythingCtrl(playerCtrlTheme)) && !isDark()

    fun currentPlayerScheme(): Scheme {
        val _r = prefsRev
        val dark = isDark()
        return when {
            PlayerTheme.isEverythingArt(playerArtTheme) || PlayerTheme.isEverythingCtrl(playerCtrlTheme) -> Scheme.everything(dark)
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
 * Async Skia GPU image cache + disk cache + artwork seed extractor + blurred backdrop builder.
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
