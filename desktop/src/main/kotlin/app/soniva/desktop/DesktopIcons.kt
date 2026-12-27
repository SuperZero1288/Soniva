package app.soniva.desktop

import java.awt.Color
import java.awt.Component
import java.awt.Font
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.geom.AffineTransform
import java.awt.geom.Arc2D
import java.awt.geom.Path2D
import java.util.concurrent.ConcurrentHashMap
import javax.swing.Icon
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** Pure Java2D SVG path parser rendering :core [app.soniva.ui.Ic] 24x24 paths crisply at any HiDPI scale. */
object SvgPath2D {
    private val cache = ConcurrentHashMap<String, Path2D.Float>()

    fun parse(d: String): Path2D.Float = cache.computeIfAbsent(d) { doParse(it) }

    private fun doParse(d: String): Path2D.Float {
        val p = Path2D.Float(Path2D.WIND_NON_ZERO)
        var i = 0
        val n = d.length
        var cmd = 'M'
        var cx = 0f; var cy = 0f; var sx = 0f; var sy = 0f
        var lcx = 0f; var lcy = 0f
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
                    p.curveTo(x1, y1, x2, y2, x, y); lcx = x2; lcy = y2; cx = x; cy = y
                } while (hasNum())
                'S', 's' -> do {
                    var x2 = num(); var y2 = num(); var x = num(); var y = num()
                    if (cmd == 's') { x2 += cx; y2 += cy; x += cx; y += cy }
                    val refl = lastCmd in "CcSs"
                    val x1 = if (refl) 2 * cx - lcx else cx
                    val y1 = if (refl) 2 * cy - lcy else cy
                    p.curveTo(x1, y1, x2, y2, x, y); lcx = x2; lcy = y2; cx = x; cy = y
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
                    appendArc(p, cx.toDouble(), cy.toDouble(), x.toDouble(), y.toDouble(), rx.toDouble(), ry.toDouble(), rot.toDouble(), large, sweep)
                    cx = x; cy = y; lcx = cx; lcy = cy
                } while (hasNum())
                'Z', 'z' -> { p.closePath(); cx = sx; cy = sy; lcx = cx; lcy = cy }
                else -> i++
            }
            lastCmd = cmd
        }
        return p
    }

    private fun appendArc(
        p: Path2D.Float, x0: Double, y0: Double, x: Double, y: Double,
        rxIn: Double, ryIn: Double, thetaDeg: Double, largeArc: Boolean, sweep: Boolean,
    ) {
        if (x0 == x && y0 == y) return
        var rx = abs(rxIn); var ry = abs(ryIn)
        if (rx < 1e-6 || ry < 1e-6) { p.lineTo(x, y); return }
        val theta = Math.toRadians(thetaDeg)
        val cosT = cos(theta); val sinT = sin(theta)
        val dx2 = (x0 - x) / 2.0; val dy2 = (y0 - y) / 2.0
        val x1p = cosT * dx2 + sinT * dy2
        val y1p = -sinT * dx2 + cosT * dy2
        val lambda = (x1p * x1p) / (rx * rx) + (y1p * y1p) / (ry * ry)
        if (lambda > 1.0) { val s = sqrt(lambda); rx *= s; ry *= s }
        val rx2 = rx * rx; val ry2 = ry * ry; val x1p2 = x1p * x1p; val y1p2 = y1p * y1p
        val num = (rx2 * ry2 - rx2 * y1p2 - ry2 * x1p2).coerceAtLeast(0.0)
        val den = rx2 * y1p2 + ry2 * x1p2
        val coef = (if (largeArc == sweep) -1.0 else 1.0) * if (den > 1e-12) sqrt(num / den) else 0.0
        val cxp = coef * (rx * y1p / ry)
        val cyp = coef * (-ry * x1p / rx)
        val cx = cosT * cxp - sinT * cyp + (x0 + x) / 2.0
        val cy = sinT * cxp + cosT * cyp + (y0 + y) / 2.0

        fun angle(ux: Double, uy: Double, vx: Double, vy: Double): Double {
            val dot = ux * vx + uy * vy
            val len = sqrt(ux * ux + uy * uy) * sqrt(vx * vx + vy * vy)
            val ang = acos((dot / len).coerceIn(-1.0, 1.0))
            return if (ux * vy - uy * vx < 0.0) -ang else ang
        }
        val vx = (x1p - cxp) / rx; val vy = (y1p - cyp) / ry
        val startRad = angle(1.0, 0.0, vx, vy)
        var deltaRad = angle(vx, vy, (-x1p - cxp) / rx, (-y1p - cyp) / ry)
        if (!sweep && deltaRad > 0) deltaRad -= 2.0 * Math.PI
        if (sweep && deltaRad < 0) deltaRad += 2.0 * Math.PI

        val arc = Arc2D.Double(-rx, -ry, rx * 2.0, ry * 2.0, -Math.toDegrees(startRad), -Math.toDegrees(deltaRad), Arc2D.OPEN)
        val tx = AffineTransform.getTranslateInstance(cx, cy)
        tx.rotate(theta)
        p.append(tx.createTransformedShape(arc), true)
    }
}

class VectorIcon(
    private val pathData: String,
    private val sizePx: Int,
    private var color: Color,
) : Icon {
    override fun getIconWidth(): Int = sizePx
    override fun getIconHeight(): Int = sizePx
    fun setColor(c: Color) { color = c }

    override fun paintIcon(c: Component?, g: Graphics, x: Int, y: Int) {
        val g2 = g.create() as Graphics2D
        try {
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g2.translate(x.toDouble(), y.toDouble())
            val s = sizePx / 24.0
            g2.scale(s, s)
            g2.color = color
            g2.fill(SvgPath2D.parse(pathData))
        } finally {
            g2.dispose()
        }
    }
}

/** Loads Soniva's bundled Geist / GenZenGothicKai fonts with crisp OS fallback. */
object DesktopFonts {
    private val uiFont: Font by lazy { loadFont("fonts/Geist-Regular.ttf") ?: Font(Font.SANS_SERIF, Font.PLAIN, 13) }
    private val boldFont: Font by lazy { loadFont("fonts/Geist-SemiBold.ttf") ?: uiFont.deriveFont(Font.BOLD) }
    private val monoFont: Font by lazy { loadFont("fonts/GeistMono-Regular.ttf") ?: Font(Font.MONOSPACED, Font.PLAIN, 12) }
    private val genZenBase: Font? by lazy { loadFont("fonts/GenZenGothicKai.ttf") }
    private val systemUiBase: Font by lazy { Font(Font.SANS_SERIF, Font.PLAIN, 13) }

    private fun loadFont(resourcePath: String): Font? = try {
        DesktopFonts::class.java.classLoader.getResourceAsStream(resourcePath)?.use {
            Font.createFont(Font.TRUETYPE_FONT, it)
        }
    } catch (_: Throwable) { null }

    fun regular(size: Float): Font = uiFont.deriveFont(size)
    fun semiBold(size: Float): Font = boldFont.deriveFont(size)
    fun mono(size: Float): Font = monoFont.deriveFont(size)
    fun genZen(size: Float): Font = (genZenBase ?: boldFont).deriveFont(size)

    /** Theme-appropriate font with Japanese/CJK fallback safety (uses system Sans for CJK if Geist lacks glyph). */
    fun themed(size: Float, bold: Boolean = false, mono: Boolean = false, textSample: String = ""): Font {
        val hasCjk = textSample.any { it.code >= 0x2E80 }
        if (hasCjk) {
            return systemUiBase.deriveFont(if (bold) Font.BOLD else Font.PLAIN, size)
        }
        return when {
            mono -> mono(size)
            bold -> semiBold(size)
            else -> regular(size)
        }
    }

    fun isKana(ch: Char): Boolean {
        val c = ch.code
        return (c in 0x3041..0x3096) || (c in 0x309D..0x309E) ||
            (c in 0x30A1..0x30FA) || (c in 0x30FC..0x30FE) ||
            (c in 0x31F0..0x31FF) || (c in 0xFF66..0xFF9F)
    }
}

fun Int.toAwtColor(): Color = Color(this, true)
