package app.soniva.desktop

import app.soniva.SonivaRuntime
import app.soniva.net.Http
import app.soniva.player.LocalTrackMeta
import app.soniva.ui.BlurMath
import app.soniva.ui.ColorMath
import app.soniva.ui.ImageUrls
import okhttp3.Request
import java.awt.AlphaComposite
import java.awt.Color
import java.awt.Graphics2D
import java.awt.LinearGradientPaint
import java.awt.RadialGradientPaint
import java.awt.Rectangle
import java.awt.RenderingHints
import java.awt.TexturePaint
import java.awt.geom.Point2D
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.File
import java.security.MessageDigest
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import javax.imageio.ImageIO
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Cross-platform Java2D image loader, disk/RAM cache, and optical backdrop composer:
 *  - Async RAM LRU + disk cache + `localart://` resolution via [DesktopLocalLibrary]
 *  - Artwork seed extraction via :core [ColorMath.seedFromPixels]
 *  - Blurred backdrops, Solid watercolor edge-stretched bleed, Nothing frosted glass + 1px grain & sparse dot-field
 */
object DesktopImageLoader {
    private val memCache: MutableMap<String, BufferedImage> = Collections.synchronizedMap(
        object : LinkedHashMap<String, BufferedImage>(96, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, BufferedImage>?): Boolean = size > 96
        },
    )
    private val inflight = ConcurrentHashMap<String, MutableList<(BufferedImage?) -> Unit>>()
    private val diskDir: File get() = File(SonivaRuntime.cacheDir, "img").apply { mkdirs() }

    private val dotTileDark: TexturePaint by lazy { buildDotTile(dark = true) }
    private val dotTileLight: TexturePaint by lazy { buildDotTile(dark = false) }
    val nothingGrainPaint: TexturePaint by lazy { buildNothingGrainTile() }

    fun getCached(url: String?, sizePx: Int = 256): BufferedImage? {
        if (url.isNullOrBlank()) return null
        val key = cacheKey(url, sizePx)
        return memCache[key]
    }

    fun load(url: String?, sizePx: Int = 256, onReady: (BufferedImage?) -> Unit) {
        if (url.isNullOrBlank()) {
            onReady(null)
            return
        }
        val key = cacheKey(url, sizePx)
        memCache[key]?.let { onReady(it); return }

        var shouldFetch = false
        synchronized(inflight) {
            val waiters = inflight[key]
            if (waiters != null) {
                waiters.add(onReady)
            } else {
                inflight[key] = ArrayList<(BufferedImage?) -> Unit>().apply { add(onReady) }
                shouldFetch = true
            }
        }
        if (!shouldFetch) return

        SonivaRuntime.io.execute {
            val img = try { fetchAndDecode(url, sizePx) } catch (_: Throwable) { null }
            if (img != null) memCache[key] = img
            val callbacks = synchronized(inflight) { inflight.remove(key) } ?: emptyList()
            SonivaRuntime.ui {
                for (cb in callbacks) {
                    try { cb(img) } catch (_: Throwable) { }
                }
            }
        }
    }

    fun loadBundledPng(resourceName: String): BufferedImage? = try {
        DesktopImageLoader::class.java.classLoader.getResourceAsStream(resourceName)?.use { ImageIO.read(it) }
    } catch (_: Throwable) { null }

    private fun fetchAndDecode(url: String, sizePx: Int): BufferedImage? {
        if (url.startsWith(LocalTrackMeta.ART_SCHEME)) {
            val bytes = DesktopLocalLibrary.loadArtworkBytes(url) ?: return null
            val raw = ImageIO.read(ByteArrayInputStream(bytes)) ?: return null
            return downscaleIfLarge(raw, sizePx)
        }
        val resolved = ImageUrls.sized(url, sizePx)
        val diskFile = File(diskDir, "${md5(resolved)}.img")
        val bytes = if (diskFile.isFile && diskFile.length() > 128L) {
            try { diskFile.readBytes() } catch (_: Throwable) { null }
        } else null
        val data = bytes ?: run {
            val req = Request.Builder().url(resolved).header("User-Agent", Http.desktopUA).build()
            val fetched = Http.client.newCall(req).execute().use { r ->
                if (!r.isSuccessful) null else r.body()?.bytes()?.takeIf { it.isNotEmpty() }
            } ?: return null
            try { diskFile.writeBytes(fetched) } catch (_: Throwable) { }
            fetched
        }
        val raw = ImageIO.read(ByteArrayInputStream(data)) ?: return null
        return downscaleIfLarge(raw, sizePx)
    }

    private fun downscaleIfLarge(src: BufferedImage, maxSide: Int): BufferedImage {
        val lim = maxSide.coerceIn(48, 1024)
        if (src.width <= lim && src.height <= lim) return ensureArgb(src)
        val sc = min(lim.toDouble() / src.width, lim.toDouble() / src.height)
        val nw = (src.width * sc).roundToInt().coerceAtLeast(1)
        val nh = (src.height * sc).roundToInt().coerceAtLeast(1)
        val out = BufferedImage(nw, nh, BufferedImage.TYPE_INT_ARGB)
        val g = out.createGraphics()
        try {
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
            g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY)
            g.drawImage(src, 0, 0, nw, nh, null)
        } finally { g.dispose() }
        return out
    }

    private fun ensureArgb(src: BufferedImage): BufferedImage {
        if (src.type == BufferedImage.TYPE_INT_ARGB) return src
        val out = BufferedImage(src.width, src.height, BufferedImage.TYPE_INT_ARGB)
        val g = out.createGraphics()
        try { g.drawImage(src, 0, 0, null) } finally { g.dispose() }
        return out
    }

    /** Extracts a vibrant Material seed color from artwork using :core [ColorMath.seedFromPixels]. */
    fun extractSeed(src: BufferedImage): Int? {
        val s = 24
        val small = BufferedImage(s, s, BufferedImage.TYPE_INT_ARGB)
        val g = small.createGraphics()
        try {
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
            g.drawImage(src, 0, 0, s, s, null)
        } finally { g.dispose() }
        val px = small.getRGB(0, 0, s, s, null, 0, s)
        return ColorMath.seedFromPixels(px)
    }

    /** Heavily blurred square backdrop using :core [BlurMath.blurPixels]. */
    fun makeBlurredBackdrop(src: BufferedImage, size: Int = 64, radius: Int = 6): BufferedImage {
        val out = BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB)
        val g = out.createGraphics()
        try {
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
            val sq = min(src.width, src.height)
            val sx = (src.width - sq) / 2
            val sy = (src.height - sq) / 2
            g.drawImage(src, 0, 0, size, size, sx, sy, sx + sq, sy + sq, null)
        } finally { g.dispose() }
        val px = out.getRGB(0, 0, size, size, null, 0, size)
        val tmp = IntArray(px.size)
        BlurMath.blurPixels(px, tmp, size, size, radius, passes = 3)
        out.setRGB(0, 0, size, size, px, 0, size)
        return out
    }

    /**
     * Composes Android Soniva's "Solid" full-bleed optical watercolor backdrop in Java2D:
     * deep blurred atmospheric bleed + feathered mid-bokeh + color-harmonized readability scrim.
     */
    fun composeSolidBleed(src: BufferedImage, w: Int, h: Int): BufferedImage {
        val cw = w.coerceIn(64, 480)
        val ch = h.coerceIn(64, 360)
        val deep = makeBlurredBackdrop(src, size = 48, radius = 8)
        val mid = makeBlurredBackdrop(src, size = 96, radius = 4)
        val out = BufferedImage(cw, ch, BufferedImage.TYPE_INT_ARGB)
        val g = out.createGraphics()
        try {
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
            g.drawImage(deep, 0, 0, cw, ch, null)
            g.composite = AlphaComposite.getInstance(AlphaComposite.SRC_OVER, 0.52f)
            val side = min(cw, ch)
            val lx = (cw * 0.28f - side * 0.5f).roundToInt()
            val ty = (ch - side) / 2
            g.drawImage(mid, lx, ty, side, side, null)
            g.composite = AlphaComposite.SrcOver
            // Gentle dark vignette so white Solid controls pop effortlessly
            g.paint = LinearGradientPaint(
                0f, 0f, 0f, ch.toFloat(),
                floatArrayOf(0f, 0.45f, 1f),
                arrayOf(Color(0, 0, 0, 72), Color(0, 0, 0, 48), Color(0, 0, 0, 145)),
            )
            g.fillRect(0, 0, cw, ch)
        } finally { g.dispose() }
        return out
    }

    /**
     * Port of Android's [NothingAtmosphere.frostedGlassPixels]:
     * smooth normal blur + dark/light tone grading for "Everything" Jacket theme.
     */
    fun makeNothingFrosted(src: BufferedImage, dark: Boolean, size: Int = 140): BufferedImage {
        val small = BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB)
        val g = small.createGraphics()
        try {
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
            g.drawImage(src, 0, 0, size, size, null)
        } finally { g.dispose() }
        val px = small.getRGB(0, 0, size, size, null, 0, size)
        val tmp = IntArray(px.size)
        val rad = (size * 0.088f).roundToInt().coerceAtLeast(4)
        BlurMath.blurPixels(px, tmp, size, size, rad, passes = 3)
        val n = px.size
        var minL = 255f; var maxL = 0f
        for (i in 0 until n) {
            val p = px[i]
            val lum = 0.299f * ((p ushr 16) and 0xFF) + 0.587f * ((p ushr 8) and 0xFF) + 0.114f * (p and 0xFF)
            if (lum < minL) minL = lum
            if (lum > maxL) maxL = lum
        }
        val spanL = (maxL - minL).coerceAtLeast(20f)
        for (i in 0 until n) {
            val p = px[i]
            var r = ((p ushr 16) and 0xFF).toFloat()
            var gr = ((p ushr 8) and 0xFF).toFloat()
            var b = (p and 0xFF).toFloat()
            val lum = 0.299f * r + 0.587f * gr + 0.114f * b
            val t = (((lum - minL) / spanL).coerceIn(0f, 1f) * 0.62f + (lum / 255f).coerceIn(0f, 1f) * 0.38f).coerceIn(0f, 1f)
            val smooth = t * t * (3f - 2f * t)
            if (dark) {
                r = lum + (r - lum) * 0.82f; gr = lum + (gr - lum) * 0.82f; b = lum + (b - lum) * 0.82f
                val curved = smooth * sqrt(smooth.toDouble()).toFloat()
                val gain = (2.5f + curved * 79.5f) / lum.coerceAtLeast(1.5f)
                val nr = (r * gain + 1.5f).roundToInt().coerceIn(0, 118)
                val ng = (gr * gain + 1.5f).roundToInt().coerceIn(0, 118)
                val nb = (b * gain + 2.0f).roundToInt().coerceIn(0, 122)
                px[i] = (0xFF shl 24) or (nr shl 16) or (ng shl 8) or nb
            } else {
                r = lum + (r - lum) * 0.72f; gr = lum + (gr - lum) * 0.72f; b = lum + (b - lum) * 0.72f
                val base = 186f + smooth * 56f
                val nr = (base * 0.72f + (175f + r * 0.30f) * 0.28f).roundToInt().coerceIn(168, 246)
                val ng = (base * 0.72f + (175f + gr * 0.30f) * 0.28f).roundToInt().coerceIn(168, 246)
                val nb = (base * 0.72f + (177f + b * 0.30f) * 0.28f).roundToInt().coerceIn(170, 248)
                px[i] = (0xFF shl 24) or (nr shl 16) or (ng shl 8) or nb
            }
        }
        small.setRGB(0, 0, size, size, px, 0, size)
        return small
    }

    /** Draws Android Soniva's sparse 60px architectural dot field behind Everything theme surfaces. */
    fun drawNothingDotField(g2: Graphics2D, w: Int, h: Int, dark: Boolean, strength: Float) {
        val a = strength.coerceIn(0f, 1f)
        if (a <= 0.01f || w <= 1 || h <= 1) return
        val oldComp = g2.composite
        val oldPaint = g2.paint
        g2.composite = AlphaComposite.getInstance(AlphaComposite.SRC_OVER, a)
        g2.paint = if (dark) dotTileDark else dotTileLight
        g2.fillRect(0, 0, w, h)
        g2.paint = oldPaint
        g2.composite = oldComp
    }

    /** Draws fallback atmospheric radial glow + micro-grain for Everything Now Playing. */
    fun drawNothingAtmosphereOverlay(g2: Graphics2D, w: Int, h: Int, dark: Boolean, hasFrosted: Boolean) {
        if (!hasFrosted) {
            g2.color = if (dark) Color(7, 8, 9) else Color(242, 242, 244)
            g2.fillRect(0, 0, w, h)
            val r1 = (min(w, h) * 0.78f).coerceAtLeast(10f)
            g2.paint = RadialGradientPaint(
                Point2D.Float(w * 0.58f, h * 0.34f), r1,
                floatArrayOf(0f, 1f),
                arrayOf(
                    if (dark) Color(62, 65, 72, 115) else Color(255, 255, 255, 200),
                    Color(0, 0, 0, 0),
                ),
            )
            g2.fillRect(0, 0, w, h)
        }
        val base = if (dark) Color.BLACK else Color(244, 244, 246)
        val a0 = if (hasFrosted) (if (dark) 86 else 60) else (if (dark) 168 else 188)
        val a1 = if (hasFrosted) (if (dark) 36 else 16) else (if (dark) 128 else 158)
        val a2 = if (hasFrosted) (if (dark) 112 else 82) else (if (dark) 184 else 204)
        g2.paint = LinearGradientPaint(
            0f, 0f, 0f, h.toFloat(),
            floatArrayOf(0f, 0.38f, 1f),
            arrayOf(
                Color(base.red, base.green, base.blue, a0),
                Color(base.red, base.green, base.blue, a1),
                Color(base.red, base.green, base.blue, a2),
            ),
        )
        g2.fillRect(0, 0, w, h)
        g2.paint = nothingGrainPaint
        g2.fillRect(0, 0, w, h)
    }

    private fun buildDotTile(dark: Boolean): TexturePaint {
        val step = 60
        val img = BufferedImage(step, step, BufferedImage.TYPE_INT_ARGB)
        val g = img.createGraphics()
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g.color = if (dark) Color(255, 255, 255, 58) else Color(0, 0, 0, 44)
            g.fillOval(step / 2 - 1, step / 2 - 1, 2, 2)
        } finally { g.dispose() }
        return TexturePaint(img, Rectangle(0, 0, step, step))
    }

    private fun buildNothingGrainTile(): TexturePaint {
        val sz = 256
        val img = BufferedImage(sz, sz, BufferedImage.TYPE_INT_ARGB)
        val px = IntArray(sz * sz)
        var state = 0x4E544847_31505847L
        fun nextUnit(): Float {
            state += -0x61c8864680b583ebL
            var z = state
            z = (z xor (z ushr 30)) * -0x40a7b892e31b1a47L
            z = (z xor (z ushr 27)) * -0x6b2fb644ecceee15L
            z = z xor (z ushr 31)
            return ((z ushr 40).toInt() / 8388607.5f) - 1f
        }
        for (i in px.indices) {
            val v = ((nextUnit() + nextUnit() + nextUnit()) * 0.57735f).coerceIn(-1.4f, 1.4f)
            px[i] = if (v >= 0f) (((v * 0.032f * 255f).toInt().coerceIn(0, 11)) shl 24) or 0x00FFFFFF
            else (((-v * 0.040f * 255f).toInt().coerceIn(0, 14)) shl 24)
        }
        img.setRGB(0, 0, sz, sz, px, 0, sz)
        return TexturePaint(img, Rectangle(0, 0, sz, sz))
    }

    private fun cacheKey(url: String, sizePx: Int): String = "$sizePx|$url"

    private fun md5(s: String): String =
        MessageDigest.getInstance("MD5").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }
}
