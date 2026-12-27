package app.soniva.desktop

import app.soniva.AppTheme
import app.soniva.TabBarStyle
import app.soniva.ui.ColorMath
import app.soniva.ui.Motion
import app.soniva.ui.QrCode
import app.soniva.ui.Scheme
import app.soniva.ui.SeasonStyle
import app.soniva.ui.Spring
import app.soniva.ui.lerp
import java.awt.AlphaComposite
import java.awt.BasicStroke
import java.awt.Color
import java.awt.Cursor
import java.awt.Dimension
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.LinearGradientPaint
import java.awt.RadialGradientPaint
import java.awt.Rectangle
import java.awt.RenderingHints
import java.awt.Shape
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.awt.event.MouseMotionAdapter
import java.awt.geom.Ellipse2D
import java.awt.geom.Line2D
import java.awt.geom.Path2D
import java.awt.geom.Point2D
import java.awt.geom.RoundRectangle2D
import java.awt.image.BufferedImage
import javax.swing.BorderFactory
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.JScrollBar
import javax.swing.JScrollPane
import javax.swing.ScrollPaneConstants
import javax.swing.plaf.basic.BasicScrollBarUI
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

fun fmtTimeMs(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val h = totalSec / 3600L
    val m = (totalSec % 3600L) / 60L
    val s = totalSec % 60L
    return if (h > 0L) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}

fun Graphics2D.enableHq() {
    setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
    setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_LCD_HRGB)
    setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
    setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE)
}

enum class SonivaBtnStyle { FILLED, TONAL, OUTLINED, TEXT }

/** Theme-morphing custom Java2D button with spring press squish (Material / Solid / Graphite / Everything). */
class SonivaButton(
    text: String,
    var style: SonivaBtnStyle = SonivaBtnStyle.FILLED,
    var iconPath: String? = null,
    private val compact: Boolean = false,
    private val onClick: () -> Unit = {},
) : JComponent() {
    var label: String = text
        set(v) { field = v; revalidate(); repaint() }
    var customBg: Int? = null
    var customFg: Int? = null

    private var hovered = false
    private var pressScale = 1f
    private val scaleSpring = Spring(1f, Motion.spatialFast) { v -> pressScale = v; repaint() }

    init {
        isOpaque = false
        cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
        addMouseListener(object : MouseAdapter() {
            override fun mouseEntered(e: MouseEvent) { hovered = true; repaint() }
            override fun mouseExited(e: MouseEvent) { hovered = false; scaleSpring.animateTo(1f, Motion.liquid); repaint() }
            override fun mousePressed(e: MouseEvent) { if (isEnabled) scaleSpring.animateTo(0.94f, Motion.effectsFast) }
            override fun mouseReleased(e: MouseEvent) {
                scaleSpring.animateTo(1f, Motion.liquid)
                if (isEnabled && hovered) onClick()
            }
        })
    }

    override fun getPreferredSize(): Dimension {
        val h = if (compact) 32 else 40
        val fm = getFontMetrics(DesktopFonts.themed(if (compact) 12.5f else 13.5f, bold = true, textSample = label))
        val iconW = if (iconPath != null) (if (compact) 20 else 24) else 0
        val pad = if (compact) 22 else 30
        return Dimension(fm.stringWidth(label) + iconW + pad, h)
    }

    override fun paintComponent(g: Graphics) {
        val g2 = g.create() as Graphics2D
        try {
            g2.enableHq()
            if (!isEnabled) g2.composite = AlphaComposite.getInstance(AlphaComposite.SRC_OVER, 0.42f)
            val cx = width * 0.5; val cy = height * 0.5
            if (pressScale != 1f) {
                g2.translate(cx, cy); g2.scale(pressScale.toDouble(), pressScale.toDouble()); g2.translate(-cx, -cy)
            }
            val s = DesktopTheme.scheme
            val bgInt = customBg ?: when (style) {
                SonivaBtnStyle.FILLED -> s.primary
                SonivaBtnStyle.TONAL -> s.secondaryContainer
                SonivaBtnStyle.OUTLINED -> s.surfaceContainerHigh
                SonivaBtnStyle.TEXT -> 0
            }
            val fgInt = customFg ?: when (style) {
                SonivaBtnStyle.FILLED -> s.onPrimary
                SonivaBtnStyle.TONAL -> s.onSecondaryContainer
                SonivaBtnStyle.OUTLINED -> s.onSurface
                SonivaBtnStyle.TEXT -> s.primary
            }
            val r = DesktopTheme.buttonRadius(height.toFloat()).toDouble() * 2.0
            val rr = RoundRectangle2D.Double(0.5, 0.5, width - 1.0, height - 1.0, r, r)
            if (bgInt != 0) {
                val fill = if (hovered) ColorMath.blend(bgInt, fgInt, 0.08f) else bgInt
                g2.color = fill.toAwtColor()
                g2.fill(rr)
            } else if (hovered) {
                g2.color = ColorMath.withAlpha(fgInt, 0.10f).toAwtColor()
                g2.fill(rr)
            }
            if (style == SonivaBtnStyle.OUTLINED || AppTheme.isEverything()) {
                g2.color = ColorMath.withAlpha(s.outlineVariant, if (AppTheme.isEverything()) 0.65f else 0.45f).toAwtColor()
                g2.stroke = BasicStroke(1f)
                g2.draw(rr)
            }
            val f = DesktopFonts.themed(if (compact) 12.5f else 13.5f, bold = true, textSample = label)
            g2.font = f
            val fm = g2.fontMetrics
            val ip = iconPath
            val icSz = if (compact) 15 else 18
            val gap = if (ip != null && label.isNotEmpty()) 6 else 0
            val totalW = (if (ip != null) icSz else 0) + gap + fm.stringWidth(label)
            var x = (width - totalW) / 2
            val fgCol = fgInt.toAwtColor()
            if (ip != null) {
                VectorIcon(ip, icSz, fgCol).paintIcon(this, g2, x, (height - icSz) / 2)
                x += icSz + gap
            }
            if (label.isNotEmpty()) {
                g2.color = fgCol
                g2.drawString(label, x, (height + fm.ascent - fm.descent) / 2)
            }
        } finally { g2.dispose() }
    }
}

enum class SonivaIconStyle { STANDARD, FILLED, TONAL, OUTLINED, GLASS }

/** Theme-morphing custom Java2D icon button with spring press & optional Lean ring. */
class SonivaIconButton(
    var iconPath: String,
    private val btnSize: Int = 38,
    private val iconSize: Int = 20,
    var style: SonivaIconStyle = SonivaIconStyle.STANDARD,
    private val onClick: () -> Unit = {},
) : JComponent() {
    var toggled: Boolean = false
        set(v) { if (field != v) { field = v; repaint() } }
    var customTint: Int? = null
        set(v) { if (field != v) { field = v; repaint() } }
    var customContainer: Int? = null
        set(v) { if (field != v) { field = v; repaint() } }
    var ringColor: Int = 0
        set(v) { if (field != v) { field = v; repaint() } }
    var cornerOverride: Float? = null

    private var hovered = false
    private var pressScale = 1f
    private val scaleSpring = Spring(1f, Motion.spatialFast) { v -> pressScale = v; repaint() }

    init {
        isOpaque = false
        preferredSize = Dimension(btnSize, btnSize)
        minimumSize = Dimension(btnSize, btnSize)
        maximumSize = Dimension(btnSize, btnSize)
        cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
        addMouseListener(object : MouseAdapter() {
            override fun mouseEntered(e: MouseEvent) { hovered = true; repaint() }
            override fun mouseExited(e: MouseEvent) { hovered = false; scaleSpring.animateTo(1f, Motion.liquid); repaint() }
            override fun mousePressed(e: MouseEvent) { if (isEnabled) scaleSpring.animateTo(0.88f, Motion.effectsFast) }
            override fun mouseReleased(e: MouseEvent) {
                scaleSpring.animateTo(1f, Motion.liquid)
                if (isEnabled && hovered) onClick()
            }
        })
    }

    override fun paintComponent(g: Graphics) {
        val g2 = g.create() as Graphics2D
        try {
            g2.enableHq()
            val cx = width * 0.5; val cy = height * 0.5
            if (pressScale != 1f) {
                g2.translate(cx, cy); g2.scale(pressScale.toDouble(), pressScale.toDouble()); g2.translate(-cx, -cy)
            }
            val s = DesktopTheme.scheme
            val bgInt = customContainer ?: when (style) {
                SonivaIconStyle.STANDARD -> 0
                SonivaIconStyle.FILLED -> s.primary
                SonivaIconStyle.TONAL -> s.secondaryContainer
                SonivaIconStyle.OUTLINED -> if (toggled) s.inverseSurface else s.surfaceContainerHigh
                SonivaIconStyle.GLASS -> ColorMath.withAlpha(s.onSurface, 0.12f)
            }
            val fgInt = customTint ?: when (style) {
                SonivaIconStyle.STANDARD -> if (toggled) s.primary else s.onSurfaceVariant
                SonivaIconStyle.FILLED -> s.onPrimary
                SonivaIconStyle.TONAL -> s.onSecondaryContainer
                SonivaIconStyle.OUTLINED -> if (toggled) s.inverseOnSurface else s.onSurfaceVariant
                SonivaIconStyle.GLASS -> s.onSurface
            }
            val r = (cornerOverride ?: (min(width, height) * 0.5f)).toDouble() * 2.0
            val rr = RoundRectangle2D.Double(1.0, 1.0, width - 2.0, height - 2.0, r, r)
            if (bgInt != 0) {
                g2.color = (if (hovered) ColorMath.blend(bgInt, fgInt, 0.08f) else bgInt).toAwtColor()
                g2.fill(rr)
            } else if (hovered) {
                g2.color = ColorMath.withAlpha(s.onSurface, 0.10f).toAwtColor()
                g2.fill(rr)
            }
            if (ringColor != 0) {
                g2.color = ringColor.toAwtColor()
                g2.stroke = BasicStroke(1.5f)
                g2.draw(Ellipse2D.Double(2.0, 2.0, width - 4.0, height - 4.0))
            }
            VectorIcon(iconPath, iconSize, fgInt.toAwtColor()).paintIcon(
                this, g2, (width - iconSize) / 2, (height - iconSize) / 2,
            )
        } finally { g2.dispose() }
    }
}

/** Theme-aware selectable filter chip (M3E pill / Solid capsule / Nothing hardware tag). */
class SonivaChip(
    val label: String,
    checked: Boolean = false,
    private val onClick: () -> Unit = {},
) : JComponent() {
    var checked: Boolean = checked
        set(v) { if (field != v) { field = v; repaint() } }
    private var hovered = false

    init {
        isOpaque = false
        cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
        addMouseListener(object : MouseAdapter() {
            override fun mouseEntered(e: MouseEvent) { hovered = true; repaint() }
            override fun mouseExited(e: MouseEvent) { hovered = false; repaint() }
            override fun mouseClicked(e: MouseEvent) { onClick() }
        })
    }

    override fun getPreferredSize(): Dimension {
        val f = DesktopFonts.themed(12.5f, bold = checked, mono = AppTheme.isEverything(), textSample = label)
        val fm = getFontMetrics(f)
        return Dimension(fm.stringWidth(label) + 28, 32)
    }

    override fun paintComponent(g: Graphics) {
        val g2 = g.create() as Graphics2D
        try {
            g2.enableHq()
            val s = DesktopTheme.scheme
            val ev = AppTheme.isEverything()
            val bg = when {
                checked && ev -> s.inverseSurface
                checked -> s.secondaryContainer
                hovered -> s.surfaceContainerHighest
                else -> s.surfaceContainerHigh
            }
            val fg = when {
                checked && ev -> s.inverseOnSurface
                checked -> s.onSecondaryContainer
                else -> s.onSurfaceVariant
            }
            val rad = if (ev) 12.0 else height.toDouble()
            val rr = RoundRectangle2D.Double(0.5, 0.5, width - 1.0, height - 1.0, rad, rad)
            g2.color = bg.toAwtColor()
            g2.fill(rr)
            if (ev && !checked) {
                g2.color = ColorMath.withAlpha(s.outlineVariant, 0.7f).toAwtColor()
                g2.stroke = BasicStroke(1f)
                g2.draw(rr)
            }
            val f = DesktopFonts.themed(12.5f, bold = checked, mono = ev, textSample = label)
            g2.font = f
            val fm = g2.fontMetrics
            g2.color = fg.toAwtColor()
            g2.drawString(label, (width - fm.stringWidth(label)) / 2, (height + fm.ascent - fm.descent) / 2)
        } finally { g2.dispose() }
    }
}

/** Spring-animated toggle switch (Material 3 Expressive / Solid / Everything). */
class SonivaSwitch(
    initial: Boolean,
    private val onChange: (Boolean) -> Unit,
) : JComponent() {
    var checked: Boolean = initial
        set(v) {
            if (field != v) {
                field = v
                posSpring.animateTo(if (v) 1f else 0f, Motion.spatialFast)
            }
        }
    private var pos = if (initial) 1f else 0f
    private val posSpring = Spring(pos, Motion.spatialFast) { v -> pos = v.coerceIn(0f, 1f); repaint() }

    init {
        isOpaque = false
        preferredSize = Dimension(48, 28)
        minimumSize = Dimension(48, 28)
        maximumSize = Dimension(48, 28)
        cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
        addMouseListener(object : MouseAdapter() {
            override fun mouseClicked(e: MouseEvent) {
                checked = !checked
                onChange(checked)
            }
        })
    }

    override fun paintComponent(g: Graphics) {
        val g2 = g.create() as Graphics2D
        try {
            g2.enableHq()
            val s = DesktopTheme.scheme
            val ev = AppTheme.isEverything()
            val trackOff = s.surfaceContainerHighest
            val trackOn = if (ev) Scheme.NOTHING_RED else s.primary
            val trackCol = ColorMath.blend(trackOff, trackOn, pos)
            g2.color = trackCol.toAwtColor()
            val rr = RoundRectangle2D.Double(1.0, 1.0, width - 2.0, height - 2.0, height - 2.0, height - 2.0)
            g2.fill(rr)
            if (pos < 0.5f) {
                g2.color = s.outline.toAwtColor()
                g2.stroke = BasicStroke(1.5f)
                g2.draw(rr)
            }
            val thumbD = lerp(16f, 20f, pos).toDouble()
            val tx = lerp(5f, (width - 25).toFloat(), pos).toDouble()
            val ty = (height - thumbD) * 0.5
            val thumbCol = if (pos > 0.5f) (if (ev) 0xFFFFFFFF.toInt() else s.onPrimary) else s.outline
            g2.color = thumbCol.toAwtColor()
            g2.fill(Ellipse2D.Double(tx, ty, thumbD, thumbD))
        } finally { g2.dispose() }
    }
}

/** Custom-painted theme-aware slider (Material vertical pill / Solid white orb / Everything Nothing-Red pill). */
class SonivaSlider(
    initial: Int,
    private val minVal: Int,
    private val maxVal: Int,
    private val step: Int = 1,
    private val onChange: (Int) -> Unit,
) : JComponent() {
    var value: Int = snap(initial)
        set(v) {
            val n = snap(v)
            if (field != n) { field = n; repaint() }
        }
    private var dragging = false

    init {
        isOpaque = false
        preferredSize = Dimension(180, 28)
        cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
        addMouseListener(object : MouseAdapter() {
            override fun mousePressed(e: MouseEvent) { dragging = true; updateFromX(e.x) }
            override fun mouseReleased(e: MouseEvent) { dragging = false; repaint() }
        })
        addMouseMotionListener(object : MouseMotionAdapter() {
            override fun mouseDragged(e: MouseEvent) { if (dragging) updateFromX(e.x) }
        })
    }

    private fun snap(v: Int): Int {
        val c = v.coerceIn(minVal, maxVal)
        val s = step.coerceAtLeast(1)
        return (minVal + (((c - minVal) + s / 2) / s) * s).coerceIn(minVal, maxVal)
    }

    private fun updateFromX(x: Int) {
        val pad = 10f
        val span = (width - pad * 2f).coerceAtLeast(1f)
        val f = ((x - pad) / span).coerceIn(0f, 1f)
        val next = snap(minVal + ((maxVal - minVal) * f).roundToInt())
        if (next != value) {
            value = next
            onChange(next)
        }
    }

    override fun paintComponent(g: Graphics) {
        val g2 = g.create() as Graphics2D
        try {
            g2.enableHq()
            val s = DesktopTheme.scheme
            val pad = 10.0
            val cy = height * 0.5
            val left = pad
            val right = (width - pad).coerceAtLeast(left + 1.0)
            val frac = ((value - minVal).toDouble() / (maxVal - minVal).coerceAtLeast(1).toDouble()).coerceIn(0.0, 1.0)
            val tx = left + (right - left) * frac
            val trackH = if (AppTheme.isSolid() || AppTheme.isEverything()) 4.0 else 5.5
            g2.color = ColorMath.withAlpha(s.onSurface, if (s.dark) 0.16f else 0.12f).toAwtColor()
            g2.fill(RoundRectangle2D.Double(left, cy - trackH * 0.5, right - left, trackH, trackH, trackH))
            val activeCol = if (AppTheme.isEverything()) s.inverseSurface else s.primary
            g2.color = activeCol.toAwtColor()
            g2.fill(RoundRectangle2D.Double(left, cy - trackH * 0.5, (tx - left).coerceAtLeast(trackH), trackH, trackH, trackH))
            if (AppTheme.isSolid()) {
                val d = if (dragging) 18.0 else 16.0
                g2.color = Color(0, 0, 0, 56)
                g2.fill(Ellipse2D.Double(tx - d * 0.5, cy - d * 0.5 + 1.0, d, d))
                g2.color = Color.WHITE
                g2.fill(Ellipse2D.Double(tx - d * 0.5, cy - d * 0.5, d, d))
            } else {
                val tw = 5.0
                val th = if (dragging) 20.0 else 17.0
                g2.color = (if (AppTheme.isEverything()) Scheme.NOTHING_RED else activeCol).toAwtColor()
                g2.fill(RoundRectangle2D.Double(tx - tw * 0.5, cy - th * 0.5, tw, th, tw, tw))
            }
        } finally { g2.dispose() }
    }
}

/** Center-cropped rounded/circular artwork view with async [DesktopImageLoader] and smooth crossfade. */
class SonivaArtBox(
    private val boxSize: Int = 52,
    var radiusPx: Float = 12f,
    var circle: Boolean = false,
    var placeholderIcon: String = app.soniva.ui.Ic.NOTE,
) : JComponent() {
    var image: BufferedImage? = null
        private set
    private var currentUrl: String? = null
    var onImageLoaded: ((BufferedImage?) -> Unit)? = null

    init {
        isOpaque = false
        preferredSize = Dimension(boxSize, boxSize)
        minimumSize = Dimension(boxSize, boxSize)
    }

    fun load(url: String?, fetchSizePx: Int = (boxSize * 2).coerceIn(120, 640)) {
        if (url == currentUrl && image != null) return
        currentUrl = url
        if (url.isNullOrBlank()) {
            image = null
            repaint()
            onImageLoaded?.invoke(null)
            return
        }
        DesktopImageLoader.getCached(url, fetchSizePx)?.let { cached ->
            image = cached
            repaint()
            onImageLoaded?.invoke(cached)
            return
        }
        image = null
        repaint()
        DesktopImageLoader.load(url, fetchSizePx) { img ->
            if (currentUrl == url) {
                image = img
                repaint()
                onImageLoaded?.invoke(img)
            }
        }
    }

    fun setDirectImage(img: BufferedImage?) {
        currentUrl = null
        image = img
        repaint()
    }

    override fun paintComponent(g: Graphics) {
        val g2 = g.create() as Graphics2D
        try {
            g2.enableHq()
            val w = width.toDouble(); val h = height.toDouble()
            if (w <= 1.0 || h <= 1.0) return
            val clip: Shape = if (circle) Ellipse2D.Double(0.0, 0.0, w, h)
            else RoundRectangle2D.Double(0.0, 0.0, w, h, radiusPx * 2.0, radiusPx * 2.0)
            g2.clip(clip)
            val s = DesktopTheme.scheme
            val img = image
            if (img != null) {
                val sc = maxOf(w / img.width, h / img.height)
                val dw = (img.width * sc).roundToInt()
                val dh = (img.height * sc).roundToInt()
                val dx = ((w - dw) * 0.5).roundToInt()
                val dy = ((h - dh) * 0.5).roundToInt()
                g2.drawImage(img, dx, dy, dw, dh, null)
            } else {
                g2.color = s.surfaceContainerHighest.toAwtColor()
                g2.fill(clip)
                val icSz = (min(width, height) * 0.42f).roundToInt().coerceIn(14, 52)
                VectorIcon(placeholderIcon, icSz, ColorMath.withAlpha(s.onSurfaceVariant, 0.55f).toAwtColor())
                    .paintIcon(this, g2, (width - icSz) / 2, (height - icSz) / 2)
            }
        } finally { g2.dispose() }
    }
}

/** Theme-aware rounded container card (Material tonal / Solid clean / Graphite hairline / Everything crisp border). */
open class SonivaCardPanel(
    private val largeRadius: Boolean = false,
    private val elevated: Boolean = false,
) : JPanel() {
    var fillOverride: Int? = null
    init { isOpaque = false }

    override fun paintComponent(g: Graphics) {
        val g2 = g.create() as Graphics2D
        try {
            g2.enableHq()
            val s = DesktopTheme.scheme
            val rad = DesktopTheme.cardRadius(largeRadius).toDouble() * 2.0
            val rr = RoundRectangle2D.Double(0.5, 0.5, width - 1.0, height - 1.0, rad, rad)
            val fill = fillOverride ?: if (elevated) s.surfaceContainerHigh else s.surfaceContainer
            g2.color = fill.toAwtColor()
            g2.fill(rr)
            if (DesktopTheme.everythingAppP > 0.2f || DesktopTheme.graphiteAppP > 0.2f) {
                val borderA = 0.55f * DesktopTheme.everythingAppP + 0.30f * DesktopTheme.graphiteAppP
                g2.color = ColorMath.withAlpha(s.outlineVariant, borderA).toAwtColor()
                g2.stroke = BasicStroke(1f)
                g2.draw(rr)
            }
        } finally { g2.dispose() }
    }
}

/**
 * Port of Android Soniva's Navigation Bar supporting BOTH Default mode and Floating Stadium Capsule mode
 * with spring-gliding active pill synced to [TabBarStyle].
 */
class SonivaNavBar(
    private val items: List<Triple<String, String, String>>, // (label, filledIcon, outlineIcon)
    private val onSelect: (Int) -> Unit,
) : JComponent() {
    var selected: Int = 0
        private set
    private var hoverIdx: Int = -1
    private var pillCenter = 0f
    private var floatP = if (TabBarStyle.isFloating()) 1f else 0f
    private val pillSpring = Spring(0f, Motion.spatialFast) { v -> pillCenter = v; repaint() }
    private val floatSpring = Spring(floatP, Motion.spatialDefault) { v -> floatP = v.coerceIn(0f, 1f); repaint() }

    init {
        isOpaque = false
        preferredSize = Dimension(420, 58)
        cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
        addMouseMotionListener(object : MouseMotionAdapter() {
            override fun mouseMoved(e: MouseEvent) {
                val idx = indexAt(e.x)
                if (idx != hoverIdx) { hoverIdx = idx; repaint() }
            }
        })
        addMouseListener(object : MouseAdapter() {
            override fun mouseExited(e: MouseEvent) { hoverIdx = -1; repaint() }
            override fun mouseClicked(e: MouseEvent) {
                val idx = indexAt(e.x)
                if (idx in items.indices) select(idx, user = true)
            }
        })
    }

    fun syncStyle(animate: Boolean = true) {
        val tgt = if (TabBarStyle.isFloating()) 1f else 0f
        if (animate) floatSpring.animateTo(tgt, Motion.spatialDefault) else { floatSpring.snapTo(tgt); floatP = tgt; repaint() }
    }

    fun select(idx: Int, user: Boolean) {
        if (idx !in items.indices) return
        selected = idx
        pillSpring.animateTo(idx.toFloat(), Motion.spatialFast)
        repaint()
        if (user) onSelect(idx)
    }

    private fun dockBounds(): Rectangle {
        val maxDockW = lerp(width.toFloat(), min(width.toFloat() - 24f, items.size * 116f), floatP).roundToInt().coerceAtLeast(180)
        val x = (width - maxDockW) / 2
        val y = lerp(0f, 5f, floatP).roundToInt()
        val h = (height - y * 2).coerceAtLeast(36)
        return Rectangle(x, y, maxDockW, h)
    }

    private fun indexAt(x: Int): Int {
        val dock = dockBounds()
        if (x < dock.x || x > dock.x + dock.width) return -1
        val slotW = dock.width.toFloat() / items.size
        return ((x - dock.x) / slotW).toInt().coerceIn(0, items.lastIndex)
    }

    override fun paintComponent(g: Graphics) {
        val g2 = g.create() as Graphics2D
        try {
            g2.enableHq()
            val s = DesktopTheme.scheme
            val evP = DesktopTheme.everythingAppP
            val dock = dockBounds()
            val dockRad = lerp(0f, dock.height.toFloat(), floatP).toDouble()
            val dockBg = ColorMath.blend(s.surfaceContainer, s.surfaceContainerHigh, floatP)
            if (floatP > 0.05f) {
                g2.color = Color(0, 0, 0, ((if (s.dark) 72 else 28) * floatP).roundToInt())
                g2.fill(RoundRectangle2D.Double(dock.x.toDouble(), dock.y + 3.0, dock.width.toDouble(), dock.height.toDouble(), dockRad, dockRad))
            }
            g2.color = dockBg.toAwtColor()
            g2.fill(RoundRectangle2D.Double(dock.x.toDouble(), dock.y.toDouble(), dock.width.toDouble(), dock.height.toDouble(), dockRad, dockRad))
            if (floatP > 0.05f && (evP > 0.2f || DesktopTheme.graphiteAppP > 0.2f)) {
                g2.color = ColorMath.withAlpha(s.outlineVariant, 0.5f * floatP).toAwtColor()
                g2.stroke = BasicStroke(1f)
                g2.draw(RoundRectangle2D.Double(dock.x + 0.5, dock.y + 0.5, dock.width - 1.0, dock.height - 1.0, dockRad, dockRad))
            }

            val pad = 5.0
            val slotW = (dock.width - pad * 2.0) / items.size
            val pillX = dock.x + pad + pillCenter * slotW
            val pillH = dock.height - 10.0
            val pillY = dock.y + 5.0
            val pillFill = ColorMath.blend(s.secondaryContainer, s.inverseSurface, evP)
            g2.color = pillFill.toAwtColor()
            g2.fill(RoundRectangle2D.Double(pillX, pillY, slotW, pillH, pillH, pillH))

            val selFg = ColorMath.blend(s.onSecondaryContainer, s.inverseOnSurface, evP)
            items.forEachIndexed { idx, (label, filledIc, outlineIc) ->
                val isSel = idx == selected
                val sx = dock.x + pad + idx * slotW
                val cx = sx + slotW * 0.5
                val fg = if (isSel) selFg else if (idx == hoverIdx) s.onSurface else s.onSurfaceVariant
                val iconSz = 18
                val f = DesktopFonts.themed(12f, bold = isSel, mono = evP > 0.5f, textSample = label)
                g2.font = f
                val fm = g2.fontMetrics
                val showLabel = slotW >= 82.0
                val contentW = iconSz + if (showLabel) (6 + fm.stringWidth(label)) else 0
                val startX = (cx - contentW * 0.5).roundToInt()
                VectorIcon(if (isSel) filledIc else outlineIc, iconSz, fg.toAwtColor())
                    .paintIcon(this, g2, startX, dock.y + (dock.height - iconSz) / 2)
                if (showLabel) {
                    g2.color = fg.toAwtColor()
                    g2.drawString(label, startX + iconSz + 6, dock.y + (dock.height + fm.ascent - fm.descent) / 2)
                }
            }
        } finally { g2.dispose() }
    }
}

/** Faithful Java2D port of Android's [SeasonDecorDrawable] (Winter / Spring / Summer / Autumn). */
class SonivaSeasonBanner(
    val season: SeasonStyle.Season,
    private val cornerRadius: Float = 16f,
) : JPanel() {
    init { isOpaque = false }

    override fun paintComponent(g: Graphics) {
        val g2 = g.create() as Graphics2D
        try {
            g2.enableHq()
            val w = width.toFloat(); val h = height.toFloat()
            if (w <= 2f || h <= 2f) return
            val dark = DesktopTheme.scheme.dark
            val pal = SeasonStyle.palette(season, dark)
            val rr = RoundRectangle2D.Float(0f, 0f, w, h, cornerRadius * 2f, cornerRadius * 2f)
            g2.clip(rr)
            g2.paint = LinearGradientPaint(0f, 0f, w, h, floatArrayOf(0f, 1f), arrayOf(pal.bgStart.toAwtColor(), pal.bgEnd.toAwtColor()))
            g2.fill(rr)
            val gr = maxOf(w, h) * 0.56f
            g2.paint = RadialGradientPaint(
                Point2D.Float(w * 0.84f, h * 0.22f), gr.coerceAtLeast(16f),
                floatArrayOf(0f, 1f),
                arrayOf(ColorMath.withAlpha(pal.glowColor, if (dark) 0.24f else 0.20f).toAwtColor(), Color(0, 0, 0, 0)),
            )
            g2.fill(rr)

            val u = (min(w, h) / 180f).coerceIn(0.6f, 2.0f)
            when (season) {
                SeasonStyle.Season.WINTER -> {
                    g2.color = ColorMath.withAlpha(pal.accent, if (dark) 0.14f else 0.11f).toAwtColor()
                    g2.fill(Ellipse2D.Float(w * 0.92f - 28f * u, h * 0.18f - 28f * u, 56f * u, 56f * u))
                    g2.color = pal.motifColor.toAwtColor()
                    drawSnowflake(g2, w * 0.89f, h * 0.22f, 18f * u, 12f, 1.6f * u)
                    drawSnowflake(g2, w * 0.77f, h * 0.30f, 11f * u, 28f, 1.2f * u)
                }
                SeasonStyle.Season.SPRING -> {
                    g2.color = pal.motifColor.toAwtColor()
                    drawPetal(g2, w * 0.90f, h * 0.20f, 15f * u, -24.0)
                    drawPetal(g2, w * 0.79f, h * 0.14f, 10f * u, 32.0)
                    drawPetal(g2, w * 0.82f, h * 0.34f, 11f * u, -52.0)
                }
                SeasonStyle.Season.SUMMER -> {
                    g2.color = pal.motifColor.toAwtColor()
                    val cx = w * 0.88f; val cy = h * 0.20f
                    listOf(16f to 1.6f, 29f to 1.2f, 43f to 0.9f).forEach { (r, sw) ->
                        g2.stroke = BasicStroke(sw * u)
                        g2.draw(Ellipse2D.Float(cx - r * u, cy - r * u, r * 2f * u, r * 2f * u))
                    }
                }
                SeasonStyle.Season.AUTUMN -> {
                    g2.color = pal.motifColor.toAwtColor()
                    drawLeaf(g2, w * 0.89f, h * 0.20f, 16f * u, -28.0)
                    drawLeaf(g2, w * 0.77f, h * 0.15f, 11f * u, 26.0)
                    drawLeaf(g2, w * 0.82f, h * 0.34f, 9f * u, -55.0)
                }
            }
        } finally { g2.dispose() }
    }

    private fun drawSnowflake(g2: Graphics2D, cx: Float, cy: Float, r: Float, rotDeg: Float, sw: Float) {
        g2.stroke = BasicStroke(sw, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
        val base = rotDeg * PI / 180.0
        for (k in 0 until 6) {
            val a = base + k * PI / 3.0
            val dx = cos(a).toFloat(); val dy = sin(a).toFloat()
            g2.draw(Line2D.Float(cx, cy, cx + dx * r, cy + dy * r))
            val bx = cx + dx * r * 0.62f; val by = cy + dy * r * 0.62f
            val br = r * 0.28f
            g2.draw(Line2D.Float(bx, by, bx + cos(a + PI / 5.0).toFloat() * br, by + sin(a + PI / 5.0).toFloat() * br))
            g2.draw(Line2D.Float(bx, by, bx + cos(a - PI / 5.0).toFloat() * br, by + sin(a - PI / 5.0).toFloat() * br))
        }
    }

    private fun drawPetal(g2: Graphics2D, cx: Float, cy: Float, r: Float, rotDeg: Double) {
        val old = g2.transform
        g2.translate(cx.toDouble(), cy.toDouble()); g2.rotate(Math.toRadians(rotDeg))
        val p = Path2D.Float()
        p.moveTo(0f, -r)
        p.curveTo(r * 0.72f, -r * 0.45f, r * 0.55f, r * 0.58f, 0f, r)
        p.curveTo(-r * 0.55f, r * 0.58f, -r * 0.72f, -r * 0.45f, 0f, -r)
        p.closePath()
        g2.fill(p)
        g2.transform = old
    }

    private fun drawLeaf(g2: Graphics2D, cx: Float, cy: Float, r: Float, rotDeg: Double) {
        val old = g2.transform
        g2.translate(cx.toDouble(), cy.toDouble()); g2.rotate(Math.toRadians(rotDeg))
        val p = Path2D.Float()
        p.moveTo(0f, -r)
        p.quadTo(r * 0.78f, -r * 0.12f, 0f, r * 0.95f)
        p.quadTo(-r * 0.78f, -r * 0.12f, 0f, -r)
        p.closePath()
        g2.fill(p)
        g2.transform = old
    }
}

/** Crisp Java2D QR code renderer powered by :core [QrCode]. */
class SonivaQrPanel(
    payload: String,
    private val boxSize: Int = 188,
) : JComponent() {
    var grid: Array<BooleanArray>? = null
        private set

    init {
        isOpaque = false
        preferredSize = Dimension(boxSize, boxSize)
        minimumSize = Dimension(boxSize, boxSize)
        setPayload(payload)
    }

    fun setPayload(text: String) {
        grid = try { if (text.isNotBlank()) QrCode.encode(text) else null } catch (_: Throwable) { null }
        repaint()
    }

    override fun paintComponent(g: Graphics) {
        val m = grid ?: return
        val g2 = g.create() as Graphics2D
        try {
            g2.enableHq()
            val sz = min(width, height).toDouble()
            val ox = (width - sz) * 0.5; val oy = (height - sz) * 0.5
            g2.color = Color.WHITE
            g2.fill(RoundRectangle2D.Double(ox, oy, sz, sz, 20.0, 20.0))
            val n = m.size
            val pad = sz * 0.10
            val cell = (sz - pad * 2.0) / n
            g2.color = Color(18, 18, 22)
            for (y in 0 until n) {
                for (x in 0 until n) {
                    if (m[y][x]) {
                        g2.fill(RoundRectangle2D.Double(ox + pad + x * cell, oy + pad + y * cell, cell + 0.35, cell + 0.35, cell * 0.35, cell * 0.35))
                    }
                }
            }
        } finally { g2.dispose() }
    }
}

/** Borderless scroll pane with sleek theme-tinted pill scrollbars and smooth wheel scrolling. */
class SonivaScrollPane(view: java.awt.Component, horizontal: Boolean = false) : JScrollPane(view) {
    init {
        border = BorderFactory.createEmptyBorder()
        isOpaque = false
        viewport.isOpaque = false
        verticalScrollBarPolicy = if (horizontal) ScrollPaneConstants.VERTICAL_SCROLLBAR_NEVER else ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED
        horizontalScrollBarPolicy = if (horizontal) ScrollPaneConstants.HORIZONTAL_SCROLLBAR_AS_NEEDED else ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER
        verticalScrollBar.unitIncrement = 26
        horizontalScrollBar.unitIncrement = 36
        verticalScrollBar.preferredSize = Dimension(8, 8)
        horizontalScrollBar.preferredSize = Dimension(8, 8)
        verticalScrollBar.isOpaque = false
        horizontalScrollBar.isOpaque = false
        verticalScrollBar.setUI(ThinScrollBarUi())
        horizontalScrollBar.setUI(ThinScrollBarUi())
    }

    private class ThinScrollBarUi : BasicScrollBarUI() {
        override fun createDecreaseButton(orientation: Int): JButton = zeroBtn()
        override fun createIncreaseButton(orientation: Int): JButton = zeroBtn()
        private fun zeroBtn() = JButton().apply {
            preferredSize = Dimension(0, 0); minimumSize = Dimension(0, 0); maximumSize = Dimension(0, 0)
        }
        override fun paintTrack(g: Graphics, c: JComponent, trackBounds: Rectangle) {}
        override fun paintThumb(g: Graphics, c: JComponent, r: Rectangle) {
            if (r.isEmpty || !scrollbar.isEnabled) return
            val g2 = g.create() as Graphics2D
            try {
                g2.enableHq()
                val alpha = if (isDragging) 0.55f else if (isThumbRollover) 0.38f else 0.22f
                g2.color = ColorMath.withAlpha(DesktopTheme.scheme.onSurface, alpha).toAwtColor()
                val pad = 1
                g2.fillRoundRect(r.x + pad, r.y + pad, (r.width - pad * 2).coerceAtLeast(3), (r.height - pad * 2).coerceAtLeast(3), 6, 6)
            } finally { g2.dispose() }
        }
        override fun installDefaults() {
            super.installDefaults()
            scrollbar.setUnitIncrement(26)
        }
    }
}
