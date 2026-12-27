package app.soniva.desktop

import app.soniva.Prefs
import app.soniva.SonivaRuntime
import app.soniva.model.Song
import app.soniva.player.Player
import app.soniva.player.PlayerListener
import app.soniva.player.SpectrumTap
import app.soniva.ui.Ic
import java.awt.BorderLayout
import java.awt.CardLayout
import java.awt.Color
import java.awt.Desktop
import java.awt.Dimension
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.KeyEventDispatcher
import java.awt.KeyboardFocusManager
import java.awt.Window
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import java.awt.event.KeyEvent
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
import java.awt.geom.RoundRectangle2D
import java.net.URI
import javax.swing.BorderFactory
import javax.swing.JComponent
import javax.swing.JFrame
import javax.swing.JLabel
import javax.swing.JLayeredPane
import javax.swing.JPanel
import javax.swing.JTextField
import javax.swing.SwingUtilities
import javax.swing.Timer
import javax.swing.UIManager

/**
 * Full-featured Soniva Desktop Window (Pure JVM + Java2D):
 *  - Hosts Home, Search, Library tabs + pushable Browse / Setlist / MixEditor / Settings navigation stack
 *  - Persistent Mini Player Bar + Full-Screen Now Playing Overlay (4x4 themes, 60fps Spectrum, Waveform, Synced Lyrics)
 *  - SUPERNOVA Easter Egg overlay + Floating Toast notifications + Global Keyboard Shortcuts
 *  - Always-on-Top Mini Player window + Native OS System Tray integration
 */
class SonivaDesktopWindow : JFrame("Soniva"), PlayerListener, DesktopNavigator {
    private val layers = JLayeredPane()
    private val mainShell = object : JPanel(BorderLayout()) {
        override fun paintComponent(g: Graphics) {
            val g2 = g.create() as Graphics2D
            try {
                g2.color = DesktopTheme.scheme.surface.toAwtColor()
                g2.fillRect(0, 0, width, height)
                if (DesktopTheme.everythingAppP > 0.01f) {
                    DesktopImageLoader.drawNothingDotField(g2, width, height, DesktopTheme.scheme.dark, DesktopTheme.everythingAppP)
                }
            } finally { g2.dispose() }
        }
    }

    private val cardLayout = CardLayout()
    private val tabHost = JPanel(cardLayout).apply { isOpaque = false }
    private val stackHost = JPanel(BorderLayout()).apply { isOpaque = false; isVisible = false }
    private val screenStack = ArrayList<JComponent>()

    private lateinit var homePanel: DesktopHomePanel
    private lateinit var searchPanel: DesktopSearchPanel
    private lateinit var libraryPanel: DesktopLibraryPanel
    private lateinit var navBar: SonivaNavBar
    private lateinit var miniBar: DesktopMiniPlayerBar
    private lateinit var nowPlayingOverlay: DesktopNowPlayingOverlay
    private var supernovaOverlay: DesktopSupernovaOverlay? = null
    private lateinit var miniWindow: DesktopMiniPlayerFrame
    private lateinit var systemTray: DesktopTray

    private val toastLabel = object : JLabel("", CENTER) {
        override fun paintComponent(g: Graphics) {
            val g2 = g.create() as Graphics2D
            try {
                g2.enableHq()
                val s = DesktopTheme.scheme
                g2.color = s.inverseSurface.toAwtColor()
                g2.fill(RoundRectangle2D.Double(0.0, 0.0, width.toDouble(), height.toDouble(), height.toDouble(), height.toDouble()))
            } finally { g2.dispose() }
            super.paintComponent(g)
        }
    }.apply {
        isVisible = false
        border = BorderFactory.createEmptyBorder(8, 18, 8, 18)
    }
    private val toastTimer = Timer(2600) { toastLabel.isVisible = false }.apply { isRepeats = false }

    private var nowPlayingOpen = false
    private var muted = false
    private var savedVolume = 1f
    private var spectrumTapRegistered = false

    private val frameTimer = Timer(16) { tickUi() }
    private val themeListener: () -> Unit = { applyLiveTheme() }
    private val keyDispatcher = KeyEventDispatcher { e -> handleGlobalKey(e) }

    init {
        defaultCloseOperation = DO_NOTHING_ON_CLOSE
        minimumSize = Dimension(920, 600)
        setSize(1200, 760)
        setLocationRelativeTo(null)
        DesktopTheme.init()
        iconImage = DesktopTray.renderTrayIcon(64)

        buildWindow()
        installShortcutsAndLifecycle()
        DesktopTheme.listeners.add(themeListener)
        Player.addListener(this)
        Player.restore()
        if (Prefs.loggedIn) SonivaRuntime.bg({ Player.syncLikedIds() }) {}
        onPlayerState()
        frameTimer.start()
    }

    private fun buildWindow() {
        homePanel = DesktopHomePanel(this)
        searchPanel = DesktopSearchPanel(this)
        libraryPanel = DesktopLibraryPanel(this)

        tabHost.add(homePanel, "home")
        tabHost.add(searchPanel, "search")
        tabHost.add(libraryPanel, "library")

        val centerWrapper = JPanel(BorderLayout()).apply {
            isOpaque = false
            add(tabHost, BorderLayout.CENTER)
        }
        // Switchable overlay between root tabs and pushed sub-screens (Browse / Setlist / MixEditor / Settings)
        val bodyContainer = JPanel(CardLayout()).apply {
            isOpaque = false
            add(centerWrapper, "tabs")
            add(stackHost, "stack")
        }

        navBar = SonivaNavBar(
            listOf(
                Triple("ホーム", Ic.HOME, Ic.HOME_O),
                Triple("検索", Ic.SEARCH, Ic.SEARCH),
                Triple("ライブラリ", Ic.LIBRARY, Ic.LIBRARY_O),
            ),
        ) { idx ->
            clearStack()
            val key = when (idx) { 1 -> "search"; 2 -> "library"; else -> "home" }
            cardLayout.show(tabHost, key)
            if (idx == 1) searchPanel.focusInput()
            if (idx == 2) libraryPanel.reload()
        }

        miniWindow = DesktopMiniPlayerFrame {
            isVisible = true
            extendedState = NORMAL
            toFront()
        }
        miniBar = DesktopMiniPlayerBar(this) {
            miniWindow.isVisible = !miniWindow.isVisible
            if (miniWindow.isVisible) miniWindow.syncState()
        }

        val bottomChrome = JPanel(BorderLayout(0, 4)).apply {
            isOpaque = false
            border = BorderFactory.createEmptyBorder(2, 0, 6, 0)
            add(miniBar, BorderLayout.NORTH)
            add(navBar, BorderLayout.SOUTH)
        }

        mainShell.add(bodyContainer, BorderLayout.CENTER)
        mainShell.add(bottomChrome, BorderLayout.SOUTH)

        nowPlayingOverlay = DesktopNowPlayingOverlay(this) { closeNowPlaying() }.apply {
            isVisible = false
        }

        layers.add(mainShell, JLayeredPane.DEFAULT_LAYER)
        layers.add(nowPlayingOverlay, JLayeredPane.PALETTE_LAYER)
        layers.add(toastLabel, JLayeredPane.POPUP_LAYER)
        contentPane = layers

        layers.addComponentListener(object : ComponentAdapter() {
            override fun componentResized(e: ComponentEvent?) { layoutLayers() }
        })
        layoutLayers()

        systemTray = DesktopTray(
            onShowMain = { isVisible = true; extendedState = NORMAL; toFront() },
            onToggleMini = { miniWindow.isVisible = !miniWindow.isVisible; if (miniWindow.isVisible) miniWindow.syncState() },
            onQuit = { shutdownCleanly() },
        )
        systemTray.install()
    }

    private fun layoutLayers() {
        val w = layers.width.coerceAtLeast(1)
        val h = layers.height.coerceAtLeast(1)
        mainShell.setBounds(0, 0, w, h)
        nowPlayingOverlay.setBounds(0, 0, w, h)
        supernovaOverlay?.setBounds(0, 0, w, h)
        val tw = toastLabel.preferredSize.width.coerceIn(180, (w - 40).coerceAtLeast(180))
        val th = 36
        toastLabel.setBounds((w - tw) / 2, h - 156, tw, th)
        layers.revalidate()
    }

    private fun installShortcutsAndLifecycle() {
        KeyboardFocusManager.getCurrentKeyboardFocusManager().addKeyEventDispatcher(keyDispatcher)
        addWindowListener(object : WindowAdapter() {
            override fun windowClosing(e: WindowEvent?) {
                shutdownCleanly()
            }
        })
    }

    private fun handleGlobalKey(e: KeyEvent): Boolean {
        if (e.id != KeyEvent.KEY_PRESSED) return false
        val focusOwner = KeyboardFocusManager.getCurrentKeyboardFocusManager().focusOwner
        val typing = focusOwner is JTextField
        if (e.keyCode == KeyEvent.VK_ESCAPE) {
            if (supernovaOverlay != null) { closeSupernova(); return true }
            if (nowPlayingOpen) { closeNowPlaying(); return true }
            if (screenStack.isNotEmpty()) { goBack(); return true }
            return false
        }
        if (e.isControlDown && e.keyCode == KeyEvent.VK_F) {
            closeNowPlaying()
            navBar.select(1, user = true)
            return true
        }
        if (typing) return false
        return when (e.keyCode) {
            KeyEvent.VK_SPACE -> { Player.toggle(); true }
            KeyEvent.VK_RIGHT -> {
                if (e.isControlDown) Player.next() else Player.seekTo((Player.position + 5_000L).coerceAtMost(Player.duration))
                true
            }
            KeyEvent.VK_LEFT -> {
                if (e.isControlDown) Player.previous() else Player.seekTo((Player.position - 5_000L).coerceAtLeast(0L))
                true
            }
            KeyEvent.VK_UP -> {
                muted = false
                Player.setMasterVolume((Player.masterVolume + 0.05f).coerceIn(0f, 1f))
                showToast("音量 ${(Player.masterVolume * 100).toInt()}%")
                true
            }
            KeyEvent.VK_DOWN -> {
                muted = false
                Player.setMasterVolume((Player.masterVolume - 0.05f).coerceIn(0f, 1f))
                showToast("音量 ${(Player.masterVolume * 100).toInt()}%")
                true
            }
            KeyEvent.VK_M -> {
                if (!muted) { savedVolume = Player.masterVolume; muted = true; Player.setMasterVolume(0f); showToast("ミュート") }
                else { muted = false; Player.setMasterVolume(savedVolume); showToast("ミュート解除") }
                true
            }
            KeyEvent.VK_F -> {
                if (nowPlayingOpen) closeNowPlaying() else if (Player.current != null) openNowPlaying(-1)
                true
            }
            KeyEvent.VK_L -> {
                if (Player.current != null) openNowPlaying(1)
                true
            }
            else -> false
        }
    }

    private fun pushScreen(panel: JComponent) {
        screenStack.add(panel)
        showTopOfStack()
    }

    private fun clearStack() {
        if (screenStack.isEmpty()) return
        screenStack.clear()
        stackHost.removeAll()
        (mainShell.getComponent(0) as? JPanel)?.let { (it.layout as? CardLayout)?.show(it, "tabs") }
    }

    private fun showTopOfStack() {
        val body = mainShell.getComponent(0) as? JPanel ?: return
        val cl = body.layout as? CardLayout ?: return
        stackHost.removeAll()
        val top = screenStack.lastOrNull()
        if (top != null) {
            stackHost.add(top, BorderLayout.CENTER)
            stackHost.isVisible = true
            cl.show(body, "stack")
        } else {
            stackHost.isVisible = false
            cl.show(body, "tabs")
        }
        stackHost.revalidate(); stackHost.repaint()
    }

    private fun syncSpectrumTap() {
        val want = nowPlayingOpen && Prefs.spectrumEnabled
        if (want && !spectrumTapRegistered) {
            spectrumTapRegistered = true
            SpectrumTap.activeReaders++
        } else if (!want && spectrumTapRegistered) {
            spectrumTapRegistered = false
            SpectrumTap.activeReaders = (SpectrumTap.activeReaders - 1).coerceAtLeast(0)
        }
    }

    private fun closeNowPlaying() {
        nowPlayingOpen = false
        nowPlayingOverlay.isVisible = false
        syncSpectrumTap()
        repaint()
    }

    private fun closeSupernova() {
        val ov = supernovaOverlay ?: return
        supernovaOverlay = null
        ov.stopAndDispose()
        layers.remove(ov)
        layers.revalidate(); layers.repaint()
    }

    private fun applyLiveTheme() {
        mainShell.repaint()
        miniBar.applyTheme()
        miniWindow.syncState()
        searchPanel.applyThemeColors()
        if (nowPlayingOpen) nowPlayingOverlay.applyStyles()
        navBar.repaint()
        toastLabel.foreground = DesktopTheme.scheme.inverseOnSurface.toAwtColor()
        toastLabel.font = DesktopFonts.themed(12.5f, bold = true, textSample = toastLabel.text)
    }

    private fun tickUi() {
        miniBar.tickTime()
        miniWindow.tickTime()
        if (nowPlayingOpen) {
            syncSpectrumTap()
            nowPlayingOverlay.tickFrame()
        }
    }

    override fun onPlayerState() {
        val cur = Player.current
        title = if (cur != null && Player.isPlaying) "${cur.title} — ${cur.artistText} | Soniva" else "Soniva"
        systemTray.updateTooltip(if (cur != null) "Soniva — ${cur.title}" else "Soniva Desktop")
        miniBar.syncState()
        miniWindow.syncState()
        if (nowPlayingOpen) nowPlayingOverlay.syncPlayerState()
    }

    // ---- DesktopNavigator ----
    override fun showBrowse(browseId: String, params: String?, title: String, thumb: String?) {
        closeNowPlaying()
        pushScreen(DesktopBrowsePanel(this, browseId, params, title, thumb))
    }

    override fun showSetlist(setlistId: String) {
        closeNowPlaying()
        pushScreen(DesktopSetlistPanel(this, setlistId))
    }

    override fun showMixEditor(setlistId: String, pairIdx: Int, songA: Song, songB: Song) {
        closeNowPlaying()
        pushScreen(DesktopMixEditorPanel(this, setlistId, pairIdx, songA, songB))
    }

    override fun showSettings(category: Int) {
        closeNowPlaying()
        pushScreen(DesktopSettingsPanel(this, category) { navBar.syncStyle(true) })
    }

    override fun showHomeLayoutEditor() {
        DesktopHomeLayoutDialog.show(this)
    }

    override fun openNowPlaying(tab: Int) {
        nowPlayingOpen = true
        nowPlayingOverlay.syncPlayerState()
        if (tab in 0..2) nowPlayingOverlay.selectTab(tab)
        nowPlayingOverlay.isVisible = true
        layoutLayers()
        syncSpectrumTap()
    }

    override fun triggerSupernova() {
        if (supernovaOverlay != null) return
        closeNowPlaying()
        clearStack()
        navBar.select(0, user = false)
        cardLayout.show(tabHost, "home")
        val ov = DesktopSupernovaOverlay { closeSupernova() }
        supernovaOverlay = ov
        layers.add(ov, JLayeredPane.MODAL_LAYER)
        layoutLayers()
        ov.start(layers.width, layers.height)
    }

    override fun showToast(msg: String) {
        toastLabel.text = msg
        toastLabel.font = DesktopFonts.themed(12.5f, bold = true, textSample = msg)
        toastLabel.foreground = DesktopTheme.scheme.inverseOnSurface.toAwtColor()
        toastLabel.isVisible = true
        layoutLayers()
        toastTimer.restart()
    }

    override fun refreshAllTabs() {
        homePanel.reload()
        libraryPanel.reload()
    }

    override fun goBack() {
        if (screenStack.isNotEmpty()) {
            screenStack.removeAt(screenStack.lastIndex)
            showTopOfStack()
        }
    }

    override fun openUrl(url: String) {
        try {
            if (Desktop.isDesktopSupported()) Desktop.getDesktop().browse(URI(url))
        } catch (_: Throwable) { }
    }

    override fun ownerWindow(): Window = this

    private fun shutdownCleanly() {
        frameTimer.stop()
        toastTimer.stop()
        closeSupernova()
        if (spectrumTapRegistered) {
            spectrumTapRegistered = false
            SpectrumTap.activeReaders = (SpectrumTap.activeReaders - 1).coerceAtLeast(0)
        }
        KeyboardFocusManager.getCurrentKeyboardFocusManager().removeKeyEventDispatcher(keyDispatcher)
        DesktopTheme.listeners.remove(themeListener)
        Player.removeListener(this)
        Player.stop()
        DesktopDiscordIpc.disconnect()
        DesktopMasterMixer.shared.shutdown()
        DesktopBootstrap.flushPrefs()
        systemTray.remove()
        miniWindow.dispose()
        dispose()
        System.exit(0)
    }

    companion object {
        fun launch() {
            System.setProperty("awt.useSystemAAFontSettings", "on")
            System.setProperty("swing.aatext", "true")
            try { UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName()) } catch (_: Throwable) { }
            SwingUtilities.invokeLater {
                SonivaDesktopWindow().isVisible = true
            }
        }
    }
}
