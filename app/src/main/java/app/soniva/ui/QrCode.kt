package app.soniva.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.View

/** High-contrast rounded QR code view (white quiet-zone card + crisp dark modules) for instant camera scanning. */
@SuppressLint("ViewConstructor")
class QrCodeView(ctx: Context, private val sizeDp: Int = 164) : View(ctx) {
    private var matrix: Array<BooleanArray>? = null
    private val cardPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt() }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF111116.toInt() }
    private val rect = RectF()

    fun setContent(text: String) {
        matrix = try { QrCode.encode(text) } catch (_: Throwable) { null }
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val px = dp(sizeDp)
        setMeasuredDimension(px, px)
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        rect.set(0f, 0f, w, h)
        val rad = dpf(18f)
        canvas.drawRoundRect(rect, rad, rad, cardPaint)
        val grid = matrix ?: return
        val n = grid.size
        val quiet = 3f
        val cell = minOf(w, h) / (n + quiet * 2f)
        val ox = (w - n * cell) * 0.5f
        val oy = (h - n * cell) * 0.5f
        val modR = (cell * 0.22f).coerceAtLeast(0.5f)
        for (y in 0 until n) {
            val row = grid[y]
            val top = oy + y * cell
            for (x in 0 until n) {
                if (row[x]) {
                    val left = ox + x * cell
                    rect.set(left, top, left + cell + 0.35f, top + cell + 0.35f)
                    canvas.drawRoundRect(rect, modR, modR, dotPaint)
                }
            }
        }
    }
}
