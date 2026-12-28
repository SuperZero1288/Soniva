package app.soniva.desktop.ui

import androidx.compose.animation.core.Animatable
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.platform.Font
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.soniva.AppTheme
import app.soniva.PlayerTheme
import app.soniva.Prefs
import app.soniva.SonivaRuntime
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
import java.io.File
import java.security.MessageDigest
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.min
import org.jetbrains.skia.Image as SkiaImage

/**
 * Simplex weights for the 4 App-wide design languages (`Theme.kt:52-64`):
 * `material + solid + graphite + everything == 1f`.
 */
@Immutable
data class AppThemeWeights(
    val material: Float = 1f,
    val solid: Float = 0f,
    val graphite: Float = 0f,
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

/** Live reactive theme state driven directly by :core [Scheme] + dynamic artwork seed (`Theme.kt` parity). */
object DesktopMaterialThemeState {
    private const val KEY_TAB_LABELS = "desktop_show_tab_labels"
    private const val KEY_WM_MANAGED = "desktop_wm_managed"

    var appTheme by mutableStateOf(Prefs.appTheme)
    var playerArtTheme by mutableStateOf(Prefs.playerArtTheme)
    var playerCtrlTheme by mutableStateOf(Prefs.playerCtrlTheme)
    var tabBarStyle by mutableStateOf(Prefs.tabBarStyle)
    var showTabLabels by mutableStateOf(true)
    var wmManaged by mutableStateOf(false)
    var themeMode by mutableStateOf(Prefs.themeMode) // 0=System, 1=Light, 2=Dark
    var seedColor by mutableStateOf(Prefs.seedColor)
    var dynamicPlayer by mutableStateOf(Prefs.dynamicPlayer)
    var blurEnabled by mutableStateOf(Prefs.blur)
    var adaptiveSeed by mutableStateOf<Int?>(null)
    var monochromeAdaptive by mutableStateOf(false)
    var prefsRev by mutableStateOf(0)

    /** Exact mobile Theme.seeds order from SettingsScreen.kt. */
    val seedPalette = intArrayOf(
        0xFF007AFF.toInt(),
        0xFFFA2D48.toInt(),
        0xFF6750A4.toInt(),
        0xFF3F51B5.toInt(),
        0xFF00639B.toInt(),
        0xFF006A60.toInt(),
        0xFF386A20.toInt(),
        0xFF8C5000.toInt(),
        0xFFC2185B.toInt(),
        0xFF5F6368.toInt(),
    )

    private val systemDark: Boolean by lazy { detectOsDarkMode() }

    fun syncFromPrefs() {
        appTheme = Prefs.appTheme
        playerArtTheme = Prefs.playerArtTheme
        playerCtrlTheme = Prefs.playerCtrlTheme
        tabBarStyle = Prefs.tabBarStyle
        showTabLabels = Prefs.prefStore.getBoolean(KEY_TAB_LABELS, true)
        wmManaged = Prefs.prefStore.getBoolean(KEY_WM_MANAGED, false)
        themeMode = Prefs.themeMode
        seedColor = Prefs.seedColor
        dynamicPlayer = Prefs.dynamicPlayer
        blurEnabled = Prefs.blur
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

    fun isDark(): Boolean {
        val _r = prefsRev
        return when (themeMode) {
            1 -> false
            2 -> true
            else -> systemDark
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
     * Exact mobile `Theme.buildActivePlayerScheme` (`Theme.kt:94-103`):
     *  - `Everything` Jacket respects Light/Dark mode (`!isDark()` -> crisp white `#FFFFFF` hardware plinth on `#F2F2F2`).
     *  - `Material` / `Solid` / `Lean` remain dark-first and isolated from `AppTheme`!
     */
    fun isEverythingPlayerLight(): Boolean = PlayerTheme.isEverythingArt(playerArtTheme) && !isDark()

    fun currentPlayerScheme(): Scheme {
        val _r = prefsRev
        val dark = !isEverythingPlayerLight()
        return when {
            PlayerTheme.isEverythingArt(playerArtTheme) || PlayerTheme.isEverythingCtrl(playerCtrlTheme) -> Scheme.everything(dark)
            isMonochromeActive() -> Scheme.monochrome(dark)
            PlayerTheme.isSolidCtrl(playerCtrlTheme) -> Scheme.solid(effectiveSeed(), dark)
            else -> Scheme(effectiveSeed(), dark)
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
            displaySmall = TextStyle(fontFamily = sans, fontWeight = FontWeight.Bold, fontSize = 30.sp, lineHeight = 36.sp, letterSpacing = headTrack),
            headlineMedium = TextStyle(fontFamily = sans, fontWeight = FontWeight.Bold, fontSize = 24.sp, lineHeight = 30.sp, letterSpacing = headTrack),
            headlineSmall = TextStyle(fontFamily = sans, fontWeight = FontWeight.SemiBold, fontSize = 20.sp, lineHeight = 26.sp, letterSpacing = headTrack * 0.5f),
            titleLarge = TextStyle(fontFamily = sans, fontWeight = FontWeight.SemiBold, fontSize = 18.sp, lineHeight = 24.sp),
            titleMedium = TextStyle(fontFamily = sans, fontWeight = FontWeight.SemiBold, fontSize = 15.sp, lineHeight = 21.sp),
            titleSmall = TextStyle(fontFamily = sans, fontWeight = FontWeight.Medium, fontSize = 13.5.sp, lineHeight = 18.sp),
            bodyLarge = TextStyle(fontFamily = sans, fontWeight = FontWeight.Normal, fontSize = 14.5.sp, lineHeight = 21.sp),
            bodyMedium = TextStyle(fontFamily = sans, fontWeight = FontWeight.Normal, fontSize = 13.sp, lineHeight = 19.sp),
            bodySmall = TextStyle(fontFamily = sans, fontWeight = FontWeight.Normal, fontSize = 12.sp, lineHeight = 16.sp),
            labelLarge = TextStyle(fontFamily = labelFam, fontWeight = FontWeight.SemiBold, fontSize = 13.sp, lineHeight = 18.sp, letterSpacing = labelTrack),
            labelMedium = TextStyle(fontFamily = labelFam, fontWeight = FontWeight.Medium, fontSize = 11.5.sp, lineHeight = 15.sp, letterSpacing = labelTrack),
            labelSmall = TextStyle(fontFamily = mono, fontWeight = FontWeight.Normal, fontSize = 10.5.sp, lineHeight = 14.sp, letterSpacing = labelTrack),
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
 * Single-spring App Theme Transition (`Theme.kt:52-64` port):
 * Replaces 27 separate `animateColorAsState` animations with ONE unified spring driving both
 * `Scheme.lerp(fromScheme, toScheme, t)` and [AppThemeWeights], eliminating root recomposition storms!
 */
@Composable
fun SonivaMaterialTheme(content: @Composable () -> Unit) {
    val targetScheme = DesktopMaterialThemeState.currentCoreScheme()
    val targetWeights = AppThemeWeights.targetFor(DesktopMaterialThemeState.appTheme)
    val targetKey = Triple(
        DesktopMaterialThemeState.appTheme,
        targetScheme.seed xor (if (targetScheme.dark) 0x55AA else 0),
        targetScheme.primary xor targetScheme.surface,
    )

    var fromScheme by remember { mutableStateOf(targetScheme) }
    var toScheme by remember { mutableStateOf(targetScheme) }
    var fromWeights by remember { mutableStateOf(targetWeights) }
    var toWeights by remember { mutableStateOf(targetWeights) }
    val progress = remember { Animatable(1f) }

    LaunchedEffect(targetKey) {
        val curT = progress.value.coerceIn(0f, 1f)
        fromScheme = Scheme.lerp(fromScheme, toScheme, curT)
        fromWeights = AppThemeWeights.lerp(fromWeights, toWeights, curT)
        toScheme = targetScheme
        toWeights = targetWeights
        if (fromScheme === toScheme && fromWeights == toWeights) return@LaunchedEffect
        progress.snapTo(0f)
        progress.animateTo(1f, spring(dampingRatio = 0.96f, stiffness = 155f))
    }

    val t = progress.value.coerceIn(0f, 1f)
    val liveScheme = remember(fromScheme, toScheme, t) { Scheme.lerp(fromScheme, toScheme, t).toComposeColorScheme() }
    val liveWeights = remember(fromWeights, toWeights, t) { AppThemeWeights.lerp(fromWeights, toWeights, t) }
    val typo = when {
        liveWeights.everything > 0.55f -> SonivaFonts.everythingTypography
        liveWeights.graphite > 0.55f -> SonivaFonts.graphiteTypography
        else -> SonivaFonts.typography
    }

    CompositionLocalProvider(LocalAppThemeWeights provides liveWeights) {
        MaterialTheme(
            colorScheme = liveScheme,
            typography = typo,
            content = content,
        )
    }
}

/**
 * Single-spring Player Theme Transition (`Theme.kt:94-103` port):
 * Animates both [Scheme.lerp] and [PlayerThemeWeights] across Material / Solid / Lean / Everything!
 */
@Composable
fun SonivaPlayerTheme(content: @Composable () -> Unit) {
    val targetScheme = DesktopMaterialThemeState.currentPlayerScheme()
    val targetWeights = PlayerThemeWeights.targetFor(
        artId = DesktopMaterialThemeState.playerArtTheme,
        ctrlId = DesktopMaterialThemeState.playerCtrlTheme,
    )
    val targetKey = Triple(
        (DesktopMaterialThemeState.playerArtTheme shl 8) or DesktopMaterialThemeState.playerCtrlTheme,
        targetScheme.seed xor (if (targetScheme.dark) 0x55AA else 0),
        targetScheme.primary xor targetScheme.surface,
    )

    var fromScheme by remember { mutableStateOf(targetScheme) }
    var toScheme by remember { mutableStateOf(targetScheme) }
    var fromWeights by remember { mutableStateOf(targetWeights) }
    var toWeights by remember { mutableStateOf(targetWeights) }
    val progress = remember { Animatable(1f) }

    LaunchedEffect(targetKey) {
        val curT = progress.value.coerceIn(0f, 1f)
        fromScheme = Scheme.lerp(fromScheme, toScheme, curT)
        fromWeights = PlayerThemeWeights.lerp(fromWeights, toWeights, curT)
        toScheme = targetScheme
        toWeights = targetWeights
        progress.snapTo(0f)
        progress.animateTo(1f, spring(dampingRatio = 0.96f, stiffness = 165f))
    }

    val t = progress.value.coerceIn(0f, 1f)
    val liveScheme = remember(fromScheme, toScheme, t) { Scheme.lerp(fromScheme, toScheme, t).toComposeColorScheme() }
    val liveWeights = remember(fromWeights, toWeights, t) { PlayerThemeWeights.lerp(fromWeights, toWeights, t) }
    val typo = if (liveWeights.evArt > 0.5f || liveWeights.evCtrl > 0.5f) {
        SonivaFonts.everythingTypography
    } else {
        SonivaFonts.typography
    }

    CompositionLocalProvider(LocalPlayerThemeWeights provides liveWeights) {
        MaterialTheme(
            colorScheme = liveScheme,
            typography = typo,
            content = content,
        )
    }
}

/** Material 3 shape scale + spring tokens mirrored from the mobile app (core SpringsCore / Theme.Shape). */
object M3 {
    val XS = 4.dp; val S = 8.dp; val M = 12.dp; val L = 16.dp; val LI = 20.dp; val XL = 28.dp; val XXL = 48.dp
    fun <T> spatialFast() = spring<T>(dampingRatio = 0.90f, stiffness = 300f)
    fun <T> spatialDefault() = spring<T>(dampingRatio = 0.92f, stiffness = 170f)
    fun <T> spatialSlow() = spring<T>(dampingRatio = 0.95f, stiffness = 105f)
    fun <T> effectsFast() = spring<T>(dampingRatio = 1f, stiffness = 900f)
    fun <T> effectsDefault() = spring<T>(dampingRatio = 1f, stiffness = 380f)
    fun <T> effectsSlow() = spring<T>(dampingRatio = 1f, stiffness = 170f)
    fun <T> liquid() = spring<T>(dampingRatio = 0.88f, stiffness = 140f)
    fun <T> liquidSoft() = spring<T>(dampingRatio = 0.92f, stiffness = 100f)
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

/** The mobile launcher icon (app/src/main/res/drawable/ic_launcher_bg + ic_launcher_fg), cropped to its 72dp safe zone. */
object SonivaBrandIcon {
    const val COOKIE_PATH = "M54,30 C57.5,30 59,33.5 62,35 C65,36.5 69,35 71,38 C73,41 71,44.5 72,48 C73,51.5 77,53.5 77,57 C77,60.5 73,62 71.5,65 C70,68 71.5,72 68.5,74 C65.5,76 62,73.5 58.5,74 C55,74.5 53,78 49.5,77.5 C46,77 45,72.5 42,70.5 C39,68.5 35,69 33.5,65.5 C32,62 35.5,59.5 35.5,56 C35.5,52.5 31.5,49.5 33,46 C34.5,42.5 38.5,42.5 40.5,39.5 C42.5,36.5 42,32.5 45.5,31 C49,29.5 50.5,30 54,30 Z"
    const val PLAY_PATH = "M49,44 L49,66 C49,67.5 50.5,68.3 52,67.5 L66.5,56.6 C67.6,55.8 67.6,54.2 66.5,53.4 L52,42.5 C50.5,41.7 49,42.5 49,44 Z"
    private const val SQUIRCLE = "M34,18 L74,18 C82.8,18 90,25.2 90,34 L90,74 C90,82.8 82.8,90 74,90 L34,90 C25.2,90 18,82.8 18,74 L18,34 C18,25.2 25.2,18 34,18 Z"
    val BG = Color(0xFF381E72)
    val FG = Color(0xFFD0BCFF)

    val vector: ImageVector by lazy {
        ImageVector.Builder("soniva_icon", 72.dp, 72.dp, 72f, 72f).apply {
            addGroup(translationX = -18f, translationY = -18f)
            addPath(PathParser().parsePathString(SQUIRCLE).toNodes(), fill = SolidColor(BG))
            addPath(PathParser().parsePathString(COOKIE_PATH).toNodes(), fill = SolidColor(FG))
            addPath(PathParser().parsePathString(PLAY_PATH).toNodes(), fill = SolidColor(BG))
            clearGroup()
        }.build()
    }
}

@Composable
fun SonivaAppIcon(size: Dp = 24.dp, modifier: Modifier = Modifier) {
    Image(rememberVectorPainter(SonivaBrandIcon.vector), contentDescription = "Soniva", modifier = modifier.size(size))
}

/** Async Skia GPU image cache + disk cache + artwork seed extractor + blurred backdrop builder. */
object DesktopArtCache {
    data class LoadedArt(val bitmap: ImageBitmap, val seed: Int?)

    private val mem: MutableMap<String, LoadedArt> = Collections.synchronizedMap(
        object : LinkedHashMap<String, LoadedArt>(120, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, LoadedArt>?): Boolean = size > 120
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
            val loaded = try {
                val bytes = fetchBytes(url, sizePx) ?: return@execute SonivaRuntime.ui { onReady(null) }
                val skImg = SkiaImage.makeFromEncoded(bytes)
                val seed = if (extractSeed) extractSeedFromSkia(skImg) else null
                val res = LoadedArt(skImg.toComposeImageBitmap(), seed)
                mem[key] = res
                res
            } catch (_: Throwable) { null }
            SonivaRuntime.ui { onReady(loaded) }
        }
    }

    fun loadBlurredBackdropAsync(url: String?, onReady: (ImageBitmap?) -> Unit) {
        if (url.isNullOrBlank()) { onReady(null); return }
        blurMem[url]?.let { onReady(it); return }
        SonivaRuntime.io.execute {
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

/** Smoothly cross-fading rounded/circular GPU artwork component. */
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
    var art by remember(url) { mutableStateOf(DesktopArtCache.getCached(url, fetchSizePx)) }
    LaunchedEffect(url, fetchSizePx, extractSeed) {
        if (art != null && (!extractSeed || art?.seed != null)) {
            if (extractSeed) onSeedExtracted?.invoke(art?.seed)
            return@LaunchedEffect
        }
        DesktopArtCache.loadAsync(url, fetchSizePx, extractSeed) { loaded ->
            art = loaded
            if (extractSeed) onSeedExtracted?.invoke(loaded?.seed)
        }
    }
    val alpha by animateFloatAsState(
        targetValue = if (art != null) 1f else 0f,
        animationSpec = tween(260, easing = FastOutSlowInEasing),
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
                modifier = Modifier.fillMaxSize().graphicsLayer { this.alpha = alpha },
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
