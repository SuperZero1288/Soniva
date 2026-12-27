package app.soniva.ui

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** Decorative procedural seasonal background drawable (independent of app accent color). */
class SeasonDecorDrawable(
    val season: SeasonStyle.Season,
    private val dark: Boolean,
    private val cornerRadiusPx: Float,
) : Drawable() {
    private val pal = SeasonStyle.palette(season, dark)
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val motifPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val rect = RectF()
    private val clipPath = Path()
    private val petalPath = Path()
    private var lastW = -1
    private var lastH = -1

    override fun draw(canvas: Canvas) {
        val b = bounds
        val w = b.width().toFloat()
        val h = b.height().toFloat()
        if (w <= 1f || h <= 1f) return
        rect.set(b.left.toFloat(), b.top.toFloat(), b.right.toFloat(), b.bottom.toFloat())
        if (lastW != b.width() || lastH != b.height()) {
            lastW = b.width(); lastH = b.height()
            bgPaint.shader = LinearGradient(
                rect.left, rect.top, rect.right, rect.bottom,
                intArrayOf(pal.bgStart, pal.bgEnd),
                floatArrayOf(0f, 1f),
                Shader.TileMode.CLAMP,
            )
            val gx = rect.right - w * 0.16f
            val gy = rect.top + h * 0.20f
            val gr = (maxOf(w, h) * 0.56f).coerceAtLeast(16f)
            glowPaint.shader = RadialGradient(
                gx, gy, gr,
                intArrayOf(ColorMath.withAlpha(pal.glowColor, if (dark) 0.24f else 0.20f), Color.TRANSPARENT),
                floatArrayOf(0f, 1f),
                Shader.TileMode.CLAMP,
            )
        }
        val save = canvas.save()
        clipPath.reset()
        clipPath.addRoundRect(rect, cornerRadiusPx, cornerRadiusPx, Path.Direction.CW)
        canvas.clipPath(clipPath)
        canvas.drawRect(rect, bgPaint)
        canvas.drawRect(rect, glowPaint)

        val u = (minOf(w, h) / 180f).coerceIn(0.6f, 2.2f)
        when (season) {
            SeasonStyle.Season.WINTER -> drawWinterMotif(canvas, w, h, u)
            SeasonStyle.Season.SPRING -> drawSpringMotif(canvas, w, h, u)
            SeasonStyle.Season.SUMMER -> drawSummerMotif(canvas, w, h, u)
            SeasonStyle.Season.AUTUMN -> drawAutumnMotif(canvas, w, h, u)
        }
        canvas.restoreToCount(save)
    }

    private fun drawWinterMotif(c: Canvas, w: Float, h: Float, u: Float) {
        // Soft frost bokeh orbs + geometric 6-branch snowflakes in upper-right header band
        motifPaint.color = ColorMath.withAlpha(pal.accent, if (dark) 0.14f else 0.11f)
        c.drawCircle(rect.right - w * 0.08f, rect.top + h * 0.16f, 30f * u, motifPaint)
        c.drawCircle(rect.right - w * 0.26f, rect.top + h * 0.09f, 14f * u, motifPaint)
        c.drawCircle(rect.left + w * 0.14f, rect.bottom - h * 0.14f, 18f * u, motifPaint)
        c.drawCircle(rect.right - w * 0.17f, rect.top + h * 0.34f, 6f * u, motifPaint)

        strokePaint.color = pal.motifColor
        strokePaint.strokeWidth = 1.6f * u
        drawSnowflake(c, rect.right - w * 0.11f, rect.top + h * 0.19f, 19f * u, 12f)
        strokePaint.strokeWidth = 1.2f * u
        drawSnowflake(c, rect.right - w * 0.24f, rect.top + h * 0.26f, 11f * u, 28f)
        drawSnowflake(c, rect.right - w * 0.34f, rect.top + h * 0.13f, 8f * u, 0f)
    }

    private fun drawSnowflake(c: Canvas, cx: Float, cy: Float, r: Float, rotDeg: Float) {
        val base = rotDeg * PI / 180.0
        for (k in 0 until 6) {
            val a = base + k * PI / 3.0
            val dx = cos(a).toFloat(); val dy = sin(a).toFloat()
            c.drawLine(cx, cy, cx + dx * r, cy + dy * r, strokePaint)
            val bx = cx + dx * r * 0.62f; val by = cy + dy * r * 0.62f
            val br = r * 0.28f
            val a1 = a + PI / 5.0; val a2 = a - PI / 5.0
            c.drawLine(bx, by, bx + cos(a1).toFloat() * br, by + sin(a1).toFloat() * br, strokePaint)
            c.drawLine(bx, by, bx + cos(a2).toFloat() * br, by + sin(a2).toFloat() * br, strokePaint)
        }
    }

    private fun drawSpringMotif(c: Canvas, w: Float, h: Float, u: Float) {
        motifPaint.color = pal.motifColor
        drawPetal(c, rect.right - w * 0.10f, rect.top + h * 0.18f, 15f * u, -24f)
        drawPetal(c, rect.right - w * 0.22f, rect.top + h * 0.12f, 10f * u, 32f)
        drawPetal(c, rect.right - w * 0.18f, rect.top + h * 0.30f, 11f * u, -52f)
        drawPetal(c, rect.right - w * 0.33f, rect.top + h * 0.22f, 8f * u, 16f)
        drawPetal(c, rect.left + w * 0.10f, rect.bottom - h * 0.14f, 9f * u, 42f)
    }

    private fun drawPetal(c: Canvas, cx: Float, cy: Float, r: Float, rotDeg: Float) {
        c.save()
        c.translate(cx, cy)
        c.rotate(rotDeg)
        petalPath.reset()
        petalPath.moveTo(0f, -r)
        petalPath.cubicTo(r * 0.72f, -r * 0.45f, r * 0.55f, r * 0.58f, 0f, r)
        petalPath.cubicTo(-r * 0.55f, r * 0.58f, -r * 0.72f, -r * 0.45f, 0f, -r)
        petalPath.close()
        c.drawPath(petalPath, motifPaint)
        c.restore()
    }

    private fun drawSummerMotif(c: Canvas, w: Float, h: Float, u: Float) {
        // Sunlit aqua ripples & crisp horizon rings
        strokePaint.color = pal.motifColor
        strokePaint.strokeWidth = 1.6f * u
        val cx = rect.right - w * 0.12f
        val cy = rect.top + h * 0.18f
        c.drawCircle(cx, cy, 16f * u, strokePaint)
        strokePaint.strokeWidth = 1.2f * u
        c.drawCircle(cx, cy, 29f * u, strokePaint)
        strokePaint.strokeWidth = 0.9f * u
        c.drawCircle(cx, cy, 43f * u, strokePaint)
        motifPaint.color = ColorMath.withAlpha(pal.accent, if (dark) 0.16f else 0.12f)
        c.drawCircle(cx, cy, 8f * u, motifPaint)
        c.drawCircle(rect.right - w * 0.30f, rect.top + h * 0.12f, 5f * u, motifPaint)
    }

    private fun drawAutumnMotif(c: Canvas, w: Float, h: Float, u: Float) {
        motifPaint.color = pal.motifColor
        drawLeaf(c, rect.right - w * 0.11f, rect.top + h * 0.18f, 16f * u, -28f)
        drawLeaf(c, rect.right - w * 0.24f, rect.top + h * 0.13f, 11f * u, 26f)
        drawLeaf(c, rect.right - w * 0.19f, rect.top + h * 0.31f, 9f * u, -55f)
        drawLeaf(c, rect.right - w * 0.34f, rect.top + h * 0.21f, 8f * u, 12f)
    }

    private fun drawLeaf(c: Canvas, cx: Float, cy: Float, r: Float, rotDeg: Float) {
        c.save()
        c.translate(cx, cy)
        c.rotate(rotDeg)
        petalPath.reset()
        petalPath.moveTo(0f, -r)
        petalPath.quadTo(r * 0.78f, -r * 0.12f, 0f, r * 0.95f)
        petalPath.quadTo(-r * 0.78f, -r * 0.12f, 0f, -r)
        petalPath.close()
        c.drawPath(petalPath, motifPaint)
        c.restore()
    }

    override fun setAlpha(alpha: Int) { bgPaint.alpha = alpha; glowPaint.alpha = alpha; motifPaint.alpha = alpha; strokePaint.alpha = alpha }
    override fun setColorFilter(cf: ColorFilter?) { bgPaint.colorFilter = cf; motifPaint.colorFilter = cf }
    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
