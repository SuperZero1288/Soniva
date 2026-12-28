package app.soniva.desktop.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.platform.Font
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
import kotlin.math.roundToInt
import org.jetbrains.skia.Image as SkiaImage

/** Live reactive Material 3 Expressive theme state driven directly by :core [Scheme] + dynamic artwork seed. */
object DesktopMaterialThemeState {
    var themeMode by mutableStateOf(Prefs.themeMode) // 0=System, 1=Light, 2=Dark
    var seedColor by mutableStateOf(Prefs.seedColor)
    var dynamicPlayer by mutableStateOf(Prefs.dynamicPlayer)
    var adaptiveSeed by mutableStateOf<Int?>(null)
    var monochromeAdaptive by mutableStateOf(false)

    val seedPalette = intArrayOf(
        0xFF6750A4.toInt(),
        0xFF007AFF.toInt(),
        0xFFFA2D48.toInt(),
        0xFF006A60.toInt(),
        0xFF3F51B5.toInt(),
        0xFF386A20.toInt(),
        0xFF8C5000.toInt(),
        0xFFC2185B.toInt(),
        0xFF00639B.toInt(),
        0xFF5F6368.toInt(),
    )

    private val systemDark: Boolean by lazy { detectOsDarkMode() }

    fun syncFromPrefs() {
        themeMode = Prefs.themeMode
        seedColor = Prefs.seedColor
        dynamicPlayer = Prefs.dynamicPlayer
    }

    fun isDark(): Boolean = when (themeMode) {
        1 -> false
        2 -> true
        else -> systemDark
    }

    fun currentCoreScheme(): Scheme {
        val dark = isDark()
        if (dynamicPlayer && monochromeAdaptive) return Scheme.monochrome(dark)
        val effSeed = if (dynamicPlayer && adaptiveSeed != null) adaptiveSeed!! else seedColor
        return Scheme(effSeed, dark)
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

    val typography: Typography by lazy {
        Typography(
            displaySmall = TextStyle(fontFamily = sans, fontWeight = FontWeight.Bold, fontSize = 30.sp, lineHeight = 36.sp, letterSpacing = (-0.6).sp),
            headlineMedium = TextStyle(fontFamily = sans, fontWeight = FontWeight.Bold, fontSize = 24.sp, lineHeight = 30.sp, letterSpacing = (-0.4).sp),
            headlineSmall = TextStyle(fontFamily = sans, fontWeight = FontWeight.SemiBold, fontSize = 20.sp, lineHeight = 26.sp, letterSpacing = (-0.2).sp),
            titleLarge = TextStyle(fontFamily = sans, fontWeight = FontWeight.SemiBold, fontSize = 18.sp, lineHeight = 24.sp),
            titleMedium = TextStyle(fontFamily = sans, fontWeight = FontWeight.SemiBold, fontSize = 15.sp, lineHeight = 21.sp),
            titleSmall = TextStyle(fontFamily = sans, fontWeight = FontWeight.Medium, fontSize = 13.5.sp, lineHeight = 18.sp),
            bodyLarge = TextStyle(fontFamily = sans, fontWeight = FontWeight.Normal, fontSize = 14.5.sp, lineHeight = 21.sp),
            bodyMedium = TextStyle(fontFamily = sans, fontWeight = FontWeight.Normal, fontSize = 13.sp, lineHeight = 19.sp),
            bodySmall = TextStyle(fontFamily = sans, fontWeight = FontWeight.Normal, fontSize = 12.sp, lineHeight = 16.sp),
            labelLarge = TextStyle(fontFamily = sans, fontWeight = FontWeight.SemiBold, fontSize = 13.sp, lineHeight = 18.sp),
            labelMedium = TextStyle(fontFamily = sans, fontWeight = FontWeight.Medium, fontSize = 11.5.sp, lineHeight = 15.sp),
            labelSmall = TextStyle(fontFamily = mono, fontWeight = FontWeight.Normal, fontSize = 10.5.sp, lineHeight = 14.sp),
        )
    }
}

@Composable
fun SonivaMaterialTheme(content: @Composable () -> Unit) {
    val core = DesktopMaterialThemeState.currentCoreScheme()
    val spec = tween<Color>(durationMillis = 420, easing = FastOutSlowInEasing)
    @Composable fun anim(argb: Int): Color = animateColorAsState(Color(argb), animationSpec = spec, label = "c").value

    val base = if (core.dark) darkColorScheme() else lightColorScheme()
    val cs: ColorScheme = base.copy(
        primary = anim(core.primary),
        onPrimary = anim(core.onPrimary),
        primaryContainer = anim(core.primaryContainer),
        onPrimaryContainer = anim(core.onPrimaryContainer),
        secondary = anim(core.secondary),
        onSecondary = anim(core.onSecondary),
        secondaryContainer = anim(core.secondaryContainer),
        onSecondaryContainer = anim(core.onSecondaryContainer),
        tertiary = anim(core.tertiary),
        onTertiary = anim(core.onTertiary),
        tertiaryContainer = anim(core.tertiaryContainer),
        onTertiaryContainer = anim(core.onTertiaryContainer),
        background = anim(core.surface),
        onBackground = anim(core.onSurface),
        surface = anim(core.surface),
        onSurface = anim(core.onSurface),
        surfaceVariant = anim(core.surfaceContainerHigh),
        onSurfaceVariant = anim(core.onSurfaceVariant),
        surfaceContainerLowest = anim(core.surfaceContainerLowest),
        surfaceContainerLow = anim(core.surfaceContainerLow),
        surfaceContainer = anim(core.surfaceContainer),
        surfaceContainerHigh = anim(core.surfaceContainerHigh),
        surfaceContainerHighest = anim(core.surfaceContainerHighest),
        outline = anim(core.outline),
        outlineVariant = anim(core.outlineVariant),
        inverseSurface = anim(core.inverseSurface),
        inverseOnSurface = anim(core.inverseOnSurface),
        error = anim(core.error),
    )

    MaterialTheme(
        colorScheme = cs,
        typography = SonivaFonts.typography,
        content = content,
    )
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

/** Exact Soniva scallop + play logo rendered crisply in Compose Canvas. */
@Composable
fun SonivaLogoMark(
    size: Dp = 24.dp,
    badgeColor: Color = MaterialTheme.colorScheme.primary,
    playColor: Color = MaterialTheme.colorScheme.onPrimary,
) {
    val scallop = remember {
        PathParser().parsePathString(
            "M54,30 C57.5,30 59,33.5 62,35 C65,36.5 69,35 71,38 C73,41 71,44.5 72,48 C73,51.5 77,53.5 77,57 C77,60.5 73,62 71.5,65 C70,68 71.5,72 68.5,74 C65.5,76 62,73.5 58.5,74 C55,74.5 53,78 49.5,77.5 C46,77 45,72.5 42,70.5 C39,68.5 35,69 33.5,65.5 C32,62 35.5,59.5 35.5,56 C35.5,52.5 31.5,49.5 33,46 C34.5,42.5 38.5,42.5 40.5,39.5 C42.5,36.5 42,32.5 45.5,31 C49,29.5 50.5,30 54,30 Z"
        ).toPath(Path())
    }
    val play = remember {
        PathParser().parsePathString(
            "M49,44 L49,66 C49,67.5 50.5,68.3 52,67.5 L66.5,56.6 C67.6,55.8 67.6,54.2 66.5,53.4 L52,42.5 C50.5,41.7 49,42.5 49,44 Z"
        ).toPath(Path())
    }
    Canvas(modifier = Modifier.size(size)) {
        val sc = min(this.size.width, this.size.height) / 52f
        withTransform({
            scale(sc, sc, pivot = androidx.compose.ui.geometry.Offset.Zero)
            translate(left = -28f, top = -28f)
        }) {
            drawPath(scallop, color = badgeColor)
            drawPath(play, color = playColor)
        }
    }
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
