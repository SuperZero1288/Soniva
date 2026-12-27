package app.soniva.ui

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/** Tiny SVG path-data parser so Material Symbols can be drawn on every API level (no VectorDrawable before 21). */
object PathParser {
    private val cache = HashMap<String, Path>()

    fun parse(d: String): Path = cache.getOrPut(d) { doParse(d) }

    private fun doParse(d: String): Path {
        val p = Path()
        var i = 0
        val n = d.length
        var cmd = 'M'
        var cx = 0f; var cy = 0f; var sx = 0f; var sy = 0f
        var lcx = 0f; var lcy = 0f // last control point
        var lastCmd = ' '

        fun skip() { while (i < n && (d[i] == ' ' || d[i] == ',' || d[i] == '\n' || d[i] == '\t')) i++ }
        fun num(): Float {
            skip()
            val start = i
            if (i < n && (d[i] == '-' || d[i] == '+')) i++
            var dot = false
            while (i < n) {
                val c = d[i]
                if (c.isDigit()) i++
                else if (c == '.' && !dot) { dot = true; i++ }
                else if ((c == 'e' || c == 'E') && i + 1 < n) { i++; if (d[i] == '-' || d[i] == '+') i++ }
                else break
            }
            return d.substring(start, i).toFloat()
        }
        fun flag(): Boolean { skip(); val c = d[i]; i++; return c == '1' }
        fun hasNum(): Boolean { skip(); return i < n && (d[i].isDigit() || d[i] == '-' || d[i] == '.' || d[i] == '+') }

        while (true) {
            skip()
            if (i >= n) break
            val c = d[i]
            if (c.isLetter()) { cmd = c; i++ } else if (!hasNum()) { i++; continue }
            when (cmd) {
                'M', 'm' -> {
                    var first = true
                    do {
                        val x = num(); val y = num()
                        if (cmd == 'm') { cx += x; cy += y } else { cx = x; cy = y }
                        if (first) { p.moveTo(cx, cy); sx = cx; sy = cy; first = false } else p.lineTo(cx, cy)
                    } while (hasNum())
                    lcx = cx; lcy = cy
                }
                'L', 'l' -> do {
                    val x = num(); val y = num()
                    if (cmd == 'l') { cx += x; cy += y } else { cx = x; cy = y }
                    p.lineTo(cx, cy); lcx = cx; lcy = cy
                } while (hasNum())
                'H', 'h' -> do {
                    val x = num(); cx = if (cmd == 'h') cx + x else x; p.lineTo(cx, cy); lcx = cx; lcy = cy
                } while (hasNum())
                'V', 'v' -> do {
                    val y = num(); cy = if (cmd == 'v') cy + y else y; p.lineTo(cx, cy); lcx = cx; lcy = cy
                } while (hasNum())
                'C', 'c' -> do {
                    var x1 = num(); var y1 = num(); var x2 = num(); var y2 = num(); var x = num(); var y = num()
                    if (cmd == 'c') { x1 += cx; y1 += cy; x2 += cx; y2 += cy; x += cx; y += cy }
                    p.cubicTo(x1, y1, x2, y2, x, y); lcx = x2; lcy = y2; cx = x; cy = y
                } while (hasNum())
                'S', 's' -> do {
                    var x2 = num(); var y2 = num(); var x = num(); var y = num()
                    if (cmd == 's') { x2 += cx; y2 += cy; x += cx; y += cy }
                    val refl = lastCmd in "CcSs"
                    val x1 = if (refl) 2 * cx - lcx else cx
                    val y1 = if (refl) 2 * cy - lcy else cy
                    p.cubicTo(x1, y1, x2, y2, x, y); lcx = x2; lcy = y2; cx = x; cy = y
                    lastCmd = cmd
                } while (hasNum())
                'Q', 'q' -> do {
                    var x1 = num(); var y1 = num(); var x = num(); var y = num()
                    if (cmd == 'q') { x1 += cx; y1 += cy; x += cx; y += cy }
                    p.quadTo(x1, y1, x, y); lcx = x1; lcy = y1; cx = x; cy = y
                } while (hasNum())
                'T', 't' -> do {
                    var x = num(); var y = num()
                    if (cmd == 't') { x += cx; y += cy }
                    val refl = lastCmd in "QqTt"
                    val x1 = if (refl) 2 * cx - lcx else cx
                    val y1 = if (refl) 2 * cy - lcy else cy
                    p.quadTo(x1, y1, x, y); lcx = x1; lcy = y1; cx = x; cy = y
                    lastCmd = cmd
                } while (hasNum())
                'A', 'a' -> do {
                    val rx = num(); val ry = num(); val rot = num(); val large = flag(); val sweep = flag()
                    var x = num(); var y = num()
                    if (cmd == 'a') { x += cx; y += cy }
                    arc(p, cx, cy, x, y, rx, ry, rot, large, sweep)
                    cx = x; cy = y; lcx = cx; lcy = cy
                } while (hasNum())
                'Z', 'z' -> { p.close(); cx = sx; cy = sy; lcx = cx; lcy = cy }
                else -> i++
            }
            lastCmd = cmd
        }
        return p
    }

    private fun arc(p: Path, x0: Float, y0: Float, x: Float, y: Float, rxIn: Float, ryIn: Float, angle: Float, large: Boolean, sweep: Boolean) {
        if (rxIn == 0f || ryIn == 0f) { p.lineTo(x, y); return }
        var rx = abs(rxIn).toDouble(); var ry = abs(ryIn).toDouble()
        val phi = Math.toRadians(angle.toDouble())
        val cosP = cos(phi); val sinP = sin(phi)
        val dx2 = (x0 - x) / 2.0; val dy2 = (y0 - y) / 2.0
        val x1 = cosP * dx2 + sinP * dy2
        val y1 = -sinP * dx2 + cosP * dy2
        var lambda = (x1 * x1) / (rx * rx) + (y1 * y1) / (ry * ry)
        if (lambda > 1) { val s = sqrt(lambda); rx *= s; ry *= s }
        val sign = if (large == sweep) -1 else 1
        var sq = ((rx * rx * ry * ry) - (rx * rx * y1 * y1) - (ry * ry * x1 * x1)) / ((rx * rx * y1 * y1) + (ry * ry * x1 * x1))
        if (sq < 0) sq = 0.0
        val coef = sign * sqrt(sq)
        val cx1 = coef * ((rx * y1) / ry)
        val cy1 = coef * -((ry * x1) / rx)
        val cx = cosP * cx1 - sinP * cy1 + (x0 + x) / 2.0
        val cy = sinP * cx1 + cosP * cy1 + (y0 + y) / 2.0
        val ux = (x1 - cx1) / rx; val uy = (y1 - cy1) / ry
        val vx = (-x1 - cx1) / rx; val vy = (-y1 - cy1) / ry
        val start = atan2(uy, ux)
        var delta = atan2(vy, vx) - start
        if (!sweep && delta > 0) delta -= 2 * Math.PI else if (sweep && delta < 0) delta += 2 * Math.PI
        val segs = ceil(abs(delta) / (Math.PI / 2)).toInt().coerceAtLeast(1)
        val d = delta / segs
        var t = start
        val k = 4.0 / 3.0 * tan(d / 4)
        for (s in 0 until segs) {
            val c1 = cos(t); val s1 = sin(t); val c2 = cos(t + d); val s2 = sin(t + d)
            fun px(ex: Double, ey: Double) = (cosP * rx * ex - sinP * ry * ey + cx).toFloat()
            fun py(ex: Double, ey: Double) = (sinP * rx * ex + cosP * ry * ey + cy).toFloat()
            p.cubicTo(
                px(c1 - k * s1, s1 + k * c1), py(c1 - k * s1, s1 + k * c1),
                px(c2 + k * s2, s2 - k * c2), py(c2 + k * s2, s2 - k * c2),
                px(c2, s2), py(c2, s2)
            )
            t += d
        }
    }
}

/**
 * Drawable that renders a 24x24 Material Symbol path in any colour.
 * The path is rasterised in software once per size/colour and drawn as a bitmap: Android 4.x's
 * hardware renderer (and some emulators' GL stacks) fail to draw small paths reliably.
 */
class IconDrawable(private val pathData: String, color: Int, private val sizePx: Int = dp(24)) : Drawable() {
    private val src = PathParser.parse(pathData)
    private val drawPath = Path()
    private val m = Matrix()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color; style = Paint.Style.FILL }
    private val bmpPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    var color: Int
        get() = paint.color
        set(v) { paint.color = v; invalidateSelf() }

    override fun draw(canvas: Canvas) {
        val b = bounds
        val w = b.width(); val h = b.height()
        if (w <= 0 || h <= 0) return
        val key = "$pathData|${paint.color}|$w|$h"
        var bmp = cache.get(key)
        if (bmp == null) {
            bmp = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888)
            val c = Canvas(bmp)
            val s = minOf(w, h) / 24f
            m.reset()
            m.setScale(s, s)
            m.postTranslate((w - 24 * s) / 2f, (h - 24 * s) / 2f)
            src.transform(m, drawPath)
            c.drawPath(drawPath, paint)
            cache.put(key, bmp)
        }
        canvas.drawBitmap(bmp!!, b.left.toFloat(), b.top.toFloat(), bmpPaint)
    }

    override fun setAlpha(alpha: Int) { bmpPaint.alpha = alpha; invalidateSelf() }
    override fun setColorFilter(colorFilter: ColorFilter?) { bmpPaint.colorFilter = colorFilter; invalidateSelf() }
    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    override fun getIntrinsicWidth() = sizePx
    override fun getIntrinsicHeight() = sizePx

    companion object {
        private val cache = object : android.util.LruCache<String, android.graphics.Bitmap>(4 * 1024 * 1024) {
            override fun sizeOf(key: String, value: android.graphics.Bitmap) = value.rowBytes * value.height
        }
    }
}
