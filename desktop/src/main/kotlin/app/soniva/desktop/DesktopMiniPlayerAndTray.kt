package app.soniva.desktop

import app.soniva.player.Player
import app.soniva.ui.ColorMath
import app.soniva.ui.Ic
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Cursor
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.MenuItem
import java.awt.Point
import java.awt.PopupMenu
import java.awt.SystemTray
import java.awt.TrayIcon
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.awt.event.MouseMotionAdapter
import java.awt.geom.RoundRectangle2D
import java.awt.image.BufferedImage
import javax.swing.BorderFactory
import javax.swing.Box
import javax.swing.BoxLayout
import javax.swing.JFrame
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.SwingUtilities

/**
 * Always-on-Top frameless Mini Player window (Desktop equivalent of Android's JacketWidget):
 *  - Rounded translucent surface synced to [DesktopTheme] & live artwork
 *  - Drag anywhere to reposition, Prev / Play-Pause / Next, hairline progress bar, Pin-on-Top & Restore main window
 */
class DesktopMiniPlayerFrame(
    private val onRestoreMain: () -> Unit,
) : JFrame("Soniva Mini") {
    private val art = SonivaArtBox(56, radiusPx = 12f)
    private val titleLbl = JLabel("再生していません")
    private val artistLbl = JLabel("Soniva Desktop")
    private val prevBtn = SonivaIconButton(Ic.PREV, 30, 16) { Player.previous() }
    private val playBtn = SonivaIconButton(Ic.PLAY, 34, 18, SonivaIconStyle.FILLED) { Player.toggle() }
    private val nextBtn = SonivaIconButton(Ic.NEXT, 30, 16) { Player.next() }
    private val restoreBtn = SonivaIconButton(Ic.OPEN_IN_NEW, 26, 14) { onRestoreMain() }
    private val closeBtn = SonivaIconButton(Ic.CLOSE, 26, 14) { isVisible = false }

    private var dragOrigin: Point? = null
    private var lastArtUrl: String? = null
    private var progFrac = 0f

    private val surface = object : JPanel(BorderLayout(10, 0)) {
        init {
            isOpaque = false
            border = BorderFactory.createEmptyBorder(10, 12, 12, 10)
        }
        override fun paintComponent(g: Graphics) {
            val g2 = g.create() as Graphics2D
            try {
                g2.enableHq()
                val s = DesktopTheme.scheme
                val rr = RoundRectangle2D.Double(1.0, 1.0, width - 2.0, height - 2.0, 28.0, 28.0)
                g2.color = DesktopTheme.frostTint(s).toAwtColor()
                g2.fill(rr)
                g2.color = ColorMath.withAlpha(s.outlineVariant, 0.45f).toAwtColor()
                g2.draw(rr)
                // Bottom progress hairline
                val barL = 18.0; val barW = (width - 36.0).coerceAtLeast(10.0)
                g2.color = ColorMath.withAlpha(s.onSurface, 0.12f).toAwtColor()
                g2.fill(RoundRectangle2D.Double(barL, height - 6.0, barW, 2.5, 2.5, 2.5))
                if (progFrac > 0.002f) {
                    g2.color = s.primary.toAwtColor()
                    g2.fill(RoundRectangle2D.Double(barL, height - 6.0, barW * progFrac, 2.5, 2.5, 2.5))
                }
            } finally { g2.dispose() }
        }
    }

    init {
        isUndecorated = true
        isAlwaysOnTop = true
        defaultCloseOperation = HIDE_ON_CLOSE
        background = Color(0, 0, 0, 0)
        setSize(348, 86)
        setLocation(48, 48)

        val mid = JPanel().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS); isOpaque = false
            add(Box.createVerticalGlue())
            add(titleLbl); add(artistLbl)
            add(Box.createVerticalGlue())
        }
        val ctrls = JPanel(FlowLayout(FlowLayout.RIGHT, 2, 10)).apply {
            isOpaque = false
            restoreBtn.toolTipText = "メインウィンドウを表示"
            closeBtn.toolTipText = "ミニプレーヤーを閉じる"
            add(prevBtn); add(playBtn); add(nextBtn); add(restoreBtn); add(closeBtn)
        }
        surface.add(art, BorderLayout.WEST)
        surface.add(mid, BorderLayout.CENTER)
        surface.add(ctrls, BorderLayout.EAST)
        contentPane = surface

        surface.cursor = Cursor.getPredefinedCursor(Cursor.MOVE_CURSOR)
        surface.addMouseListener(object : MouseAdapter() {
            override fun mousePressed(e: MouseEvent) { dragOrigin = e.point }
            override fun mouseReleased(e: MouseEvent) { dragOrigin = null }
            override fun mouseClicked(e: MouseEvent) { if (e.clickCount == 2) onRestoreMain() }
        })
        surface.addMouseMotionListener(object : MouseMotionAdapter() {
            override fun mouseDragged(e: MouseEvent) {
                val o = dragOrigin ?: return
                val loc = location
                setLocation(loc.x + e.x - o.x, loc.y + e.y - o.y)
            }
        })
        syncState()
    }

    fun syncState() {
        val s = DesktopTheme.scheme
        val cur = Player.current
        titleLbl.text = cur?.title ?: "再生していません"
        titleLbl.font = DesktopFonts.themed(13f, bold = true, textSample = titleLbl.text)
        titleLbl.foreground = s.onSurface.toAwtColor()
        artistLbl.text = cur?.artistText ?: "Soniva Desktop"
        artistLbl.font = DesktopFonts.themed(11f, textSample = artistLbl.text)
        artistLbl.foreground = s.onSurfaceVariant.toAwtColor()
        playBtn.iconPath = if (Player.isPlaying) Ic.PAUSE else Ic.PLAY
        playBtn.customContainer = s.primary
        playBtn.customTint = s.onPrimary
        if (cur?.thumb != lastArtUrl) {
            lastArtUrl = cur?.thumb
            art.load(cur?.thumb, 128)
        }
        repaint()
    }

    fun tickTime() {
        if (!isVisible) return
        val dur = Player.duration
        val nf = if (dur > 0L) (Player.position.toFloat() / dur).coerceIn(0f, 1f) else 0f
        if (kotlin.math.abs(nf - progFrac) > 0.002f) {
            progFrac = nf
            surface.repaint()
        }
    }
}

/** Native OS System Tray integration (Windows / macOS / Linux where supported by JDK AWT). */
class DesktopTray(
    private val onShowMain: () -> Unit,
    private val onToggleMini: () -> Unit,
    private val onQuit: () -> Unit,
) {
    private var trayIcon: TrayIcon? = null

    fun install(): Boolean {
        if (!SystemTray.isSupported()) return false
        return try {
            val tray = SystemTray.getSystemTray()
            val popup = PopupMenu().apply {
                add(MenuItem("Soniva を表示").apply { addActionListener { SwingUtilities.invokeLater(onShowMain) } })
                add(MenuItem("ミニプレーヤー切替").apply { addActionListener { SwingUtilities.invokeLater(onToggleMini) } })
                addSeparator()
                add(MenuItem("再生 / 一時停止").apply { addActionListener { SwingUtilities.invokeLater { Player.toggle() } } })
                add(MenuItem("次の曲").apply { addActionListener { SwingUtilities.invokeLater { Player.next() } } })
                add(MenuItem("前の曲").apply { addActionListener { SwingUtilities.invokeLater { Player.previous() } } })
                addSeparator()
                add(MenuItem("終了").apply { addActionListener { SwingUtilities.invokeLater(onQuit) } })
            }
            val iconImg = renderTrayIcon(32)
            val ti = TrayIcon(iconImg, "Soniva Desktop", popup).apply {
                isImageAutoSize = true
                addActionListener { SwingUtilities.invokeLater(onShowMain) }
            }
            tray.add(ti)
            trayIcon = ti
            true
        } catch (_: Throwable) { false }
    }

    fun updateTooltip(text: String) {
        try { trayIcon?.toolTip = text.take(120) } catch (_: Throwable) { }
    }

    fun remove() {
        val ti = trayIcon ?: return
        trayIcon = null
        try { SystemTray.getSystemTray().remove(ti) } catch (_: Throwable) { }
    }

    companion object {
        fun renderTrayIcon(size: Int = 64): BufferedImage {
            val img = BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB)
            val g = img.createGraphics()
            try {
                g.enableHq()
                DesktopSonivaLogo.drawBadge(g, size * 0.5f, size * 0.5f, size * 0.92f, DesktopTheme.scheme.primary, DesktopTheme.scheme.onPrimary)
            } finally { g.dispose() }
            return img
        }
    }
}
