package app.soniva.desktop

import app.soniva.AppTheme
import app.soniva.Prefs
import app.soniva.ServicePolicy
import app.soniva.SonivaRuntime
import app.soniva.model.Album
import app.soniva.model.Artist
import app.soniva.model.BrowsePage
import app.soniva.model.Category
import app.soniva.model.Chip
import app.soniva.model.HomePage
import app.soniva.model.Item
import app.soniva.model.PinnedItem
import app.soniva.model.PinnedStore
import app.soniva.model.Playlist
import app.soniva.model.SetlistStore
import app.soniva.model.Shelf
import app.soniva.model.Song
import app.soniva.model.TrackSource
import app.soniva.net.SoundCloud
import app.soniva.net.YTM
import app.soniva.player.History
import app.soniva.player.Player
import app.soniva.ui.ColorMath
import app.soniva.ui.HomeCategoryBg
import app.soniva.ui.HomeLayoutStore
import app.soniva.ui.Ic
import app.soniva.ui.SeasonStyle
import org.json.JSONArray
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Component
import java.awt.Cursor
import java.awt.Desktop
import java.awt.Dialog
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.GridLayout
import java.awt.Toolkit
import java.awt.datatransfer.StringSelection
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.awt.geom.RoundRectangle2D
import java.io.File
import java.net.URI
import java.util.Calendar
import javax.swing.BorderFactory
import javax.swing.Box
import javax.swing.BoxLayout
import javax.swing.JComponent
import javax.swing.JDialog
import javax.swing.JFileChooser
import javax.swing.JLabel
import javax.swing.JMenu
import javax.swing.JMenuItem
import javax.swing.JOptionPane
import javax.swing.JPanel
import javax.swing.JPopupMenu
import javax.swing.JTextField
import javax.swing.SwingUtilities

/** Thin screen navigation contract shared across Desktop tabs, Browse stack, Setlists, Settings & Player. */
interface DesktopNavigator {
    fun showBrowse(browseId: String, params: String?, title: String, thumb: String?)
    fun showSetlist(setlistId: String)
    fun showMixEditor(setlistId: String, pairIdx: Int, songA: Song, songB: Song)
    fun showSettings(category: Int = 0)
    fun showHomeLayoutEditor()
    fun openNowPlaying(tab: Int = -1)
    fun triggerSupernova()
    fun showToast(msg: String)
    fun refreshAllTabs()
    fun goBack()
    fun openUrl(url: String)
    fun ownerWindow(): java.awt.Window
}

/** Shared item cards, song rows, and right-click context menus used across Home / Search / Browse / Library. */
object DesktopItems {
    fun openItem(nav: DesktopNavigator, item: Item, contextSongs: List<Song> = emptyList(), title: String = "") {
        when (item) {
            is Song -> {
                val list = contextSongs.ifEmpty { listOf(item) }
                val idx = list.indexOfFirst { it.videoId == item.videoId }.coerceAtLeast(0)
                if (list.size <= 1 && !item.videoId.startsWith("local:")) Player.playRadio(item, title = title.ifEmpty { item.title })
                else Player.playQueue(list, idx, title.ifEmpty { item.title })
            }
            is Album -> nav.showBrowse(item.browseId, null, item.title, item.thumb)
            is Playlist -> nav.showBrowse(item.browseId, null, item.title, item.thumb)
            is Artist -> nav.showBrowse(item.browseId, null, item.title, item.thumb)
            is Category -> nav.showBrowse(item.browseId, item.params, item.title, null)
        }
    }

    fun showContextMenu(nav: DesktopNavigator, invoker: Component, x: Int, y: Int, item: Item) {
        val menu = JPopupMenu()
        when (item) {
            is Song -> {
                menu.add(JMenuItem("今すぐ再生").apply { addActionListener { Player.playQueue(listOf(item), 0, item.title) } })
                menu.add(JMenuItem("次に再生").apply { addActionListener { Player.playNext(item); nav.showToast("次に再生へ追加しました") } })
                menu.add(JMenuItem("キューの最後に追加").apply { addActionListener { Player.addToQueue(item); nav.showToast("キューに追加しました") } })
                if (!item.videoId.startsWith("local:")) {
                    menu.add(JMenuItem("ラジオを開始").apply { addActionListener { Player.playRadio(item); nav.showToast("ラジオを開始しました") } })
                }
                menu.addSeparator()
                val setlists = SetlistStore.list()
                val slMenu = JMenu("セットリストに追加")
                setlists.forEach { sl ->
                    slMenu.add(JMenuItem(sl.title).apply {
                        addActionListener {
                            SetlistStore.addSong(sl.id, item)
                            nav.showToast("「${sl.title}」に追加しました")
                        }
                    })
                }
                slMenu.add(JMenuItem("+ 新しいセットリスト…").apply {
                    addActionListener {
                        val name = JOptionPane.showInputDialog(nav.ownerWindow(), "セットリスト名:", "新規セットリスト", JOptionPane.PLAIN_MESSAGE)?.trim()
                        if (!name.isNullOrEmpty()) {
                            val sl = SetlistStore.create(name, listOf(item))
                            nav.showToast("「${sl.title}」を作成しました")
                        }
                    }
                })
                menu.add(slMenu)

                if (Prefs.loggedIn && !item.videoId.startsWith("local:") && !SoundCloud.isTrack(item.videoId)) {
                    val liked = item.videoId in Player.likedIds
                    menu.add(JMenuItem(if (liked) "高く評価から削除" else "高く評価する").apply {
                        addActionListener {
                            SonivaRuntime.bg({ YTM.like(item.videoId, !liked) }) {
                                if (it.isSuccess) {
                                    Player.syncLikedIds()
                                    nav.showToast(if (!liked) "高く評価しました" else "評価を解除しました")
                                }
                            }
                        }
                    })
                }
                item.artists.firstOrNull { !it.id.isNullOrEmpty() }?.let { ar ->
                    menu.add(JMenuItem("アーティストへ移動: ${ar.name}").apply {
                        addActionListener { nav.showBrowse(ar.id!!, null, ar.name, item.thumb) }
                    })
                }
                item.album?.takeIf { !it.id.isNullOrEmpty() }?.let { al ->
                    menu.add(JMenuItem("アルバムへ移動: ${al.name}").apply {
                        addActionListener { nav.showBrowse(al.id!!, null, al.name, item.thumb) }
                    })
                }
                val shareUrl = shareUrlFor(item)
                if (shareUrl != null) {
                    menu.addSeparator()
                    menu.add(JMenuItem("リンクをコピー").apply {
                        addActionListener {
                            Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(shareUrl), null)
                            nav.showToast("リンクをコピーしました")
                        }
                    })
                }
            }
            is Playlist -> {
                menu.add(JMenuItem("開く").apply { addActionListener { nav.showBrowse(item.browseId, null, item.title, item.thumb) } })
                val pinItem = PinnedItem.fromPlaylist(item)
                val pinned = PinnedStore.isPinned(pinItem.id)
                menu.add(JMenuItem(if (pinned) "ピン留めを解除" else "ホームにピン留め").apply {
                    addActionListener {
                        PinnedStore.toggle(pinItem)
                        nav.refreshAllTabs()
                        nav.showToast(if (!pinned) "ホームにピン留めしました" else "ピン留めを解除しました")
                    }
                })
            }
            is Album -> {
                menu.add(JMenuItem("アルバムを開く").apply { addActionListener { nav.showBrowse(item.browseId, null, item.title, item.thumb) } })
            }
            is Artist -> {
                menu.add(JMenuItem("アーティストを開く").apply { addActionListener { nav.showBrowse(item.browseId, null, item.title, item.thumb) } })
            }
            is Category -> {
                menu.add(JMenuItem("カテゴリを開く").apply { addActionListener { nav.showBrowse(item.browseId, item.params, item.title, null) } })
            }
        }
        menu.show(invoker, x, y)
    }

    fun shareUrlFor(song: Song): String? = when {
        song.videoId.startsWith("local:") -> null
        SoundCloud.isTrack(song.videoId) -> song.extra.takeIf { it.startsWith("http") } ?: "https://soundcloud.com"
        else -> "https://music.youtube.com/watch?v=${song.videoId}"
    }

    /** Square/circular carousel card (Song / Album / Playlist / Artist / Category). */
    fun buildCard(
        nav: DesktopNavigator,
        item: Item,
        contextSongs: List<Song> = emptyList(),
        cardSize: Int = 152,
    ): JComponent {
        val s = DesktopTheme.scheme
        if (item is Category) {
            return object : JPanel(BorderLayout()) {
                var hovered = false
                init {
                    isOpaque = false
                    preferredSize = Dimension(168, 56)
                    cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
                    border = BorderFactory.createEmptyBorder(10, 14, 10, 14)
                    add(JLabel(item.title).apply {
                        font = DesktopFonts.themed(13f, bold = true, textSample = item.title)
                        foreground = s.onSurface.toAwtColor()
                    }, BorderLayout.CENTER)
                    addMouseListener(object : MouseAdapter() {
                        override fun mouseEntered(e: MouseEvent) { hovered = true; repaint() }
                        override fun mouseExited(e: MouseEvent) { hovered = false; repaint() }
                        override fun mouseClicked(e: MouseEvent) { openItem(nav, item) }
                    })
                }
                override fun paintComponent(g: Graphics) {
                    val g2 = g.create() as Graphics2D
                    try {
                        g2.enableHq()
                        val sch = DesktopTheme.scheme
                        val base = if (item.color != 0) ColorMath.blend(sch.surfaceContainerHigh, item.color, 0.24f) else sch.surfaceContainerHigh
                        g2.color = (if (hovered) ColorMath.blend(base, sch.onSurface, 0.08f) else base).toAwtColor()
                        g2.fill(RoundRectangle2D.Double(0.0, 0.0, width.toDouble(), height.toDouble(), 24.0, 24.0))
                        if (item.color != 0) {
                            g2.color = item.color.toAwtColor()
                            g2.fill(RoundRectangle2D.Double(0.0, 10.0, 5.0, height - 20.0, 4.0, 4.0))
                        }
                    } finally { g2.dispose() }
                }
            }
        }
        val isArtist = item is Artist
        return object : JPanel() {
            var hovered = false
            init {
                layout = BoxLayout(this, BoxLayout.Y_AXIS)
                isOpaque = false
                border = BorderFactory.createEmptyBorder(8, 8, 8, 8)
                preferredSize = Dimension(cardSize + 16, cardSize + 64)
                maximumSize = Dimension(cardSize + 16, cardSize + 64)
                cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)

                val art = SonivaArtBox(
                    boxSize = cardSize,
                    radiusPx = if (AppTheme.isEverything()) 8f else if (AppTheme.isSolid()) 12f else 14f,
                    circle = isArtist,
                    placeholderIcon = when (item) {
                        is Artist -> Ic.ARTIST
                        is Album -> Ic.ALBUM
                        is Playlist -> Ic.QUEUE
                        else -> Ic.NOTE
                    },
                ).apply {
                    alignmentX = Component.LEFT_ALIGNMENT
                    maximumSize = Dimension(cardSize, cardSize)
                    load(item.thumb, cardSize * 2)
                }
                val titleLbl = JLabel(item.title).apply {
                    font = DesktopFonts.themed(13f, bold = true, textSample = item.title)
                    foreground = DesktopTheme.scheme.onSurface.toAwtColor()
                    alignmentX = Component.LEFT_ALIGNMENT
                    border = BorderFactory.createEmptyBorder(6, 2, 0, 2)
                    maximumSize = Dimension(cardSize, 20)
                }
                val subText = if (item is Song && TrackSource.shouldShowChip(item)) {
                    "[${TrackSource.listChipLabel(item)}] ${item.artistText}"
                } else item.subtitle
                val subLbl = JLabel(subText).apply {
                    font = DesktopFonts.themed(11.5f, textSample = subText)
                    foreground = DesktopTheme.scheme.onSurfaceVariant.toAwtColor()
                    alignmentX = Component.LEFT_ALIGNMENT
                    border = BorderFactory.createEmptyBorder(2, 2, 0, 2)
                    maximumSize = Dimension(cardSize, 18)
                }
                add(art)
                add(titleLbl)
                add(subLbl)

                val cardRef = this
                val ma = object : MouseAdapter() {
                    override fun mouseEntered(e: MouseEvent) { hovered = true; repaint() }
                    override fun mouseExited(e: MouseEvent) { hovered = false; repaint() }
                    override fun mouseClicked(e: MouseEvent) {
                        if (SwingUtilities.isRightMouseButton(e)) showContextMenu(nav, cardRef, e.x, e.y, item)
                        else openItem(nav, item, contextSongs)
                    }
                    override fun mousePressed(e: MouseEvent) {
                        if (e.isPopupTrigger) showContextMenu(nav, cardRef, e.x, e.y, item)
                    }
                    override fun mouseReleased(e: MouseEvent) {
                        if (e.isPopupTrigger) showContextMenu(nav, cardRef, e.x, e.y, item)
                    }
                }
                addMouseListener(ma)
                art.addMouseListener(ma)
            }

            override fun paintComponent(g: Graphics) {
                if (!hovered) return
                val g2 = g.create() as Graphics2D
                try {
                    g2.enableHq()
                    val r = DesktopTheme.cardRadius(false).toDouble() * 2.0
                    g2.color = ColorMath.withAlpha(DesktopTheme.scheme.onSurface, 0.08f).toAwtColor()
                    g2.fill(RoundRectangle2D.Double(0.0, 0.0, width.toDouble(), height.toDouble(), r, r))
                } finally { g2.dispose() }
            }
        }
    }

    /** Full-width song/item list row with artwork, active playing highlight, source badge, duration & more button. */
    fun buildSongRow(
        nav: DesktopNavigator,
        song: Song,
        indexInList: Int = -1,
        contextSongs: List<Song> = emptyList(),
        queueTitle: String = "",
        extraRight: JComponent? = null,
    ): JComponent {
        return object : JPanel(BorderLayout(12, 0)) {
            var hovered = false
            init {
                isOpaque = false
                border = BorderFactory.createEmptyBorder(7, 12, 7, 10)
                maximumSize = Dimension(Int.MAX_VALUE, 60)
                preferredSize = Dimension(320, 60)
                cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)

                val isCur = Player.current?.videoId == song.videoId
                val s = DesktopTheme.scheme

                val left = JPanel(FlowLayout(FlowLayout.LEFT, 10, 0)).apply { isOpaque = false }
                if (indexInList >= 0) {
                    left.add(JLabel("${indexInList + 1}").apply {
                        preferredSize = Dimension(24, 44)
                        horizontalAlignment = JLabel.CENTER
                        font = DesktopFonts.mono(12f)
                        foreground = (if (isCur) s.primary else s.onSurfaceVariant).toAwtColor()
                    })
                }
                val art = SonivaArtBox(44, radiusPx = 8f, placeholderIcon = Ic.NOTE).apply {
                    load(song.thumb, 96)
                }
                left.add(art)

                val mid = JPanel().apply {
                    layout = BoxLayout(this, BoxLayout.Y_AXIS)
                    isOpaque = false
                    add(Box.createVerticalGlue())
                    add(JLabel(song.title).apply {
                        font = DesktopFonts.themed(13.5f, bold = isCur || true, textSample = song.title)
                        foreground = (if (isCur) s.primary else s.onSurface).toAwtColor()
                    })
                    val chip = if (TrackSource.shouldShowChip(song)) "[${TrackSource.listChipLabel(song)}] " else ""
                    val sub = chip + song.subtitle.ifEmpty { TrackSource.playerChipLabel(song) }
                    add(JLabel(sub).apply {
                        font = DesktopFonts.themed(12f, textSample = sub)
                        foreground = s.onSurfaceVariant.toAwtColor()
                    })
                    add(Box.createVerticalGlue())
                }

                val right = JPanel(FlowLayout(FlowLayout.RIGHT, 6, 4)).apply { isOpaque = false }
                if (extraRight != null) right.add(extraRight)
                if (song.durationSec > 0) {
                    right.add(JLabel(fmtTimeMs(song.durationSec * 1000L)).apply {
                        font = DesktopFonts.mono(11.5f)
                        foreground = s.onSurfaceVariant.toAwtColor()
                        border = BorderFactory.createEmptyBorder(0, 4, 0, 4)
                    })
                }
                val rowRef = this
                val moreBtn = SonivaIconButton(Ic.MORE, 32, 18) {
                    showContextMenu(nav, rowRef, width - 160, height / 2, song)
                }
                right.add(moreBtn)

                add(left, BorderLayout.WEST)
                add(mid, BorderLayout.CENTER)
                add(right, BorderLayout.EAST)

                val ma = object : MouseAdapter() {
                    override fun mouseEntered(e: MouseEvent) { hovered = true; repaint() }
                    override fun mouseExited(e: MouseEvent) { hovered = false; repaint() }
                    override fun mouseClicked(e: MouseEvent) {
                        if (SwingUtilities.isRightMouseButton(e)) showContextMenu(nav, rowRef, e.x, e.y, song)
                        else openItem(nav, song, contextSongs, queueTitle)
                    }
                    override fun mousePressed(e: MouseEvent) { if (e.isPopupTrigger) showContextMenu(nav, rowRef, e.x, e.y, song) }
                    override fun mouseReleased(e: MouseEvent) { if (e.isPopupTrigger) showContextMenu(nav, rowRef, e.x, e.y, song) }
                }
                addMouseListener(ma)
                mid.addMouseListener(ma)
            }

            override fun paintComponent(g: Graphics) {
                val isCur = Player.current?.videoId == song.videoId
                if (!hovered && !isCur) return
                val g2 = g.create() as Graphics2D
                try {
                    g2.enableHq()
                    val s = DesktopTheme.scheme
                    val col = when {
                        isCur -> ColorMath.withAlpha(s.primary, if (hovered) 0.20f else 0.14f)
                        else -> ColorMath.withAlpha(s.onSurface, 0.07f)
                    }
                    g2.color = col.toAwtColor()
                    g2.fill(RoundRectangle2D.Double(2.0, 1.0, width - 4.0, height - 2.0, 20.0, 20.0))
                } finally { g2.dispose() }
            }
        }
    }
}

/**
 * Full Desktop Home screen:
 *  - Time-of-day greeting + Account avatar badge + Refresh + Home Layout Editor + Settings
 *  - Service Mode switcher (Switch / Mix / Single via [ServicePolicy])
 *  - Mood/Genre filter chips
 *  - Pinned section ([PinnedStore]), Speed Dial ([Prefs.speedDialRows] + dice shuffle), Seasonal banners ([SeasonStyle]),
 *    and custom-ordered Shelves ([HomeLayoutStore] + [HomeCategoryBg])
 */
class DesktopHomePanel(private val nav: DesktopNavigator) : JPanel(BorderLayout()) {
    private val column = JPanel().apply {
        layout = BoxLayout(this, BoxLayout.Y_AXIS)
        isOpaque = false
        border = BorderFactory.createEmptyBorder(14, 20, 28, 20)
    }
    private val scroll = SonivaScrollPane(column)
    private var activeChipParams: String? = null
    private var cachedHome: HomePage? = null
    private var cachedScShelves: List<Shelf> = emptyList()
    private var cachedLocalSongs: List<Song> = emptyList()
    private var speedDialOffset = 0
    private var loadGen = 0

    init {
        isOpaque = false
        add(scroll, BorderLayout.CENTER)
        loadHome()
    }

    fun reload() = loadHome()

    fun rerender() {
        renderCurrent()
    }

    private fun greeting(): String {
        val h = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        return when (h) {
            in 5..10 -> "おはようございます"
            in 11..17 -> "こんにちは"
            else -> "こんばんは"
        }
    }

    private fun loadHome(chipParams: String? = activeChipParams) {
        activeChipParams = chipParams
        val gen = ++loadGen
        showLoadingPlaceholder()
        SonivaRuntime.bg({
            val ytm = if (ServicePolicy.ytmEnabled()) {
                try { YTM.home(chipParams) } catch (_: Throwable) { null }
            } else null
            val sc = if (ServicePolicy.scEnabled() && chipParams == null) {
                try { SoundCloud.homeShelves(compact = Prefs.serviceMode == ServicePolicy.MODE_MIX) } catch (_: Throwable) { emptyList() }
            } else emptyList()
            val loc = if (ServicePolicy.localEnabled()) {
                try { DesktopLocalLibrary.scanAll() } catch (_: Throwable) { emptyList() }
            } else emptyList()
            Triple(ytm, sc, loc)
        }) { r ->
            if (gen != loadGen) return@bg
            val (ytm, sc, loc) = r.getOrNull() ?: Triple(null, emptyList(), emptyList())
            cachedHome = ytm
            cachedScShelves = sc
            cachedLocalSongs = loc
            renderCurrent()
        }
    }

    private fun showLoadingPlaceholder() {
        column.removeAll()
        column.add(buildHeader())
        column.add(Box.createVerticalStrut(28))
        column.add(JLabel("ホームを読み込み中…").apply {
            font = DesktopFonts.themed(14f, textSample = "ホーム")
            foreground = DesktopTheme.scheme.onSurfaceVariant.toAwtColor()
            alignmentX = Component.LEFT_ALIGNMENT
        })
        column.revalidate(); column.repaint()
    }

    private fun buildHeader(): JComponent {
        val s = DesktopTheme.scheme
        val displayName = when {
            ServicePolicy.ytmEnabled() && Prefs.loggedIn -> Prefs.ytName
            ServicePolicy.scEnabled() && Prefs.scLoggedIn -> Prefs.scName.ifEmpty { "SoundCloud" }
            Prefs.loggedIn -> Prefs.ytName
            Prefs.scLoggedIn -> Prefs.scName.ifEmpty { "SoundCloud" }
            else -> "Soniva"
        }
        return JPanel(BorderLayout(12, 0)).apply {
            isOpaque = false
            alignmentX = Component.LEFT_ALIGNMENT
            maximumSize = Dimension(Int.MAX_VALUE, 64)

            val left = JPanel().apply {
                layout = BoxLayout(this, BoxLayout.Y_AXIS)
                isOpaque = false
                add(JLabel(greeting()).apply {
                    font = DesktopFonts.themed(12.5f, textSample = greeting())
                    foreground = s.onSurfaceVariant.toAwtColor()
                })
                add(JLabel(displayName).apply {
                    font = DesktopFonts.themed(24f, bold = true, textSample = displayName)
                    foreground = s.onSurface.toAwtColor()
                })
            }
            val right = JPanel(FlowLayout(FlowLayout.RIGHT, 8, 8)).apply { isOpaque = false }
            right.add(SonivaIconButton(Ic.REFRESH, 38, 19) { loadHome() }.apply { toolTipText = "更新" })
            right.add(SonivaIconButton(Ic.GRID, 38, 19) { nav.showHomeLayoutEditor() }.apply { toolTipText = "ホームレイアウト編集" })
            val av = SonivaArtBox(36, circle = true, placeholderIcon = Ic.ACCOUNT).apply {
                cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
                toolTipText = "アカウント設定"
                load(Prefs.ytPhoto.ifEmpty { Prefs.scAvatar }, 80)
                addMouseListener(object : MouseAdapter() {
                    override fun mouseClicked(e: MouseEvent) { nav.showSettings(0) }
                })
            }
            right.add(av)
            right.add(SonivaIconButton(Ic.SETTINGS, 38, 20) { nav.showSettings(1) }.apply { toolTipText = "設定" })

            add(left, BorderLayout.WEST)
            add(right, BorderLayout.EAST)
        }
    }

    private fun renderCurrent() {
        column.removeAll()
        val s = DesktopTheme.scheme
        column.add(buildHeader())
        column.add(Box.createVerticalStrut(10))

        // Service mode quick switch (MODE_SWITCH)
        if (Prefs.serviceMode == ServicePolicy.MODE_SWITCH) {
            val swRow = JPanel(FlowLayout(FlowLayout.LEFT, 8, 2)).apply {
                isOpaque = false
                alignmentX = Component.LEFT_ALIGNMENT
                maximumSize = Dimension(Int.MAX_VALUE, 42)
                val tabs = buildList {
                    add(ServicePolicy.SVC_YTM to "YouTube Music")
                    add(ServicePolicy.SVC_SC to "SoundCloud")
                    if (Prefs.localMediaEnabled) add(ServicePolicy.SVC_LOCAL to "ローカル")
                }
                tabs.forEach { (svc, label) ->
                    add(SonivaChip(label, Prefs.activeService == svc) {
                        Prefs.activeService = svc
                        activeChipParams = null
                        loadHome(null)
                    })
                }
            }
            column.add(swRow)
            column.add(Box.createVerticalStrut(6))
        }

        // Mood/Genre chips from YTM
        val chips = cachedHome?.chips.orEmpty()
        if (chips.isNotEmpty()) {
            val chipRow = JPanel(FlowLayout(FlowLayout.LEFT, 8, 4)).apply { isOpaque = false }
            if (activeChipParams != null) {
                chipRow.add(SonivaChip("すべて", false) { loadHome(null) })
            }
            chips.forEach { ch ->
                chipRow.add(SonivaChip(ch.title, activeChipParams == ch.params && ch.params != null) {
                    loadHome(if (activeChipParams == ch.params) null else ch.params)
                })
            }
            val chipScroll = SonivaScrollPane(chipRow, horizontal = true).apply {
                alignmentX = Component.LEFT_ALIGNMENT
                preferredSize = Dimension(400, 46)
                maximumSize = Dimension(Int.MAX_VALUE, 46)
            }
            column.add(chipScroll)
            column.add(Box.createVerticalStrut(8))
        }

        // Discover sections & apply persisted HomeLayoutStore order + visibility
        val allShelves = ArrayList<Pair<String, Shelf>>()
        cachedHome?.shelves?.forEach { sh ->
            if (sh.items.isNotEmpty()) allShelves.add("YTM" to sh)
        }
        cachedScShelves.forEach { sh ->
            if (sh.items.isNotEmpty()) allShelves.add("SC" to sh)
        }
        if (cachedLocalSongs.isNotEmpty()) {
            allShelves.add("LOCAL" to Shelf("ローカル音楽", cachedLocalSongs.take(24)))
        }

        val discovered = ArrayList<HomeLayoutStore.Entry>()
        if (PinnedStore.list().isNotEmpty()) discovered.add(HomeLayoutStore.Entry(HomeLayoutStore.ID_PINNED, "ピン留め"))
        val speedDialPool = collectSpeedDialSongs(allShelves)
        if (speedDialPool.isNotEmpty()) discovered.add(HomeLayoutStore.Entry(HomeLayoutStore.ID_SPEED_DIAL, "スピードダイヤル"))
        allShelves.forEach { (src, sh) ->
            discovered.add(HomeLayoutStore.Entry(HomeLayoutStore.shelfId(sh.title), sh.title.ifBlank { "おすすめ" }, src))
        }
        val orderedEntries = HomeLayoutStore.syncDiscovered(discovered)

        val blocks = ArrayList<Pair<String, () -> JComponent>>()
        if (PinnedStore.list().isNotEmpty()) {
            blocks.add(HomeLayoutStore.ID_PINNED to { buildPinnedSection() })
        }
        if (speedDialPool.isNotEmpty()) {
            blocks.add(HomeLayoutStore.ID_SPEED_DIAL to { buildSpeedDialSection(speedDialPool) })
        }
        allShelves.forEach { (_, sh) ->
            val id = HomeLayoutStore.shelfId(sh.title)
            blocks.add(id to { buildShelfSection(id, sh) })
        }

        val visibleBlocks = HomeLayoutStore.applyOrder(blocks, orderedEntries)
        if (visibleBlocks.isEmpty()) {
            column.add(Box.createVerticalStrut(24))
            column.add(JLabel("曲が見つかりませんでした。検索タブまたはローカル音楽から再生してください。").apply {
                font = DesktopFonts.themed(14f, textSample = "検索")
                foreground = s.onSurfaceVariant.toAwtColor()
                alignmentX = Component.LEFT_ALIGNMENT
            })
        } else {
            visibleBlocks.forEach { (_, builder) ->
                val sec = builder()
                sec.alignmentX = Component.LEFT_ALIGNMENT
                column.add(sec)
                column.add(Box.createVerticalStrut(16))
            }
        }
        column.revalidate()
        column.repaint()
    }

    private fun collectSpeedDialSongs(shelves: List<Pair<String, Shelf>>): List<Song> {
        val out = ArrayList<Song>()
        val seen = HashSet<String>()
        History.list().forEach { if (seen.add(it.videoId)) out.add(it) }
        shelves.forEach { (_, sh) ->
            sh.items.filterIsInstance<Song>().forEach { if (seen.add(it.videoId)) out.add(it) }
        }
        return out
    }

    private fun buildPinnedSection(): JComponent {
        val items = PinnedStore.list()
        val s = DesktopTheme.scheme
        return JPanel().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            isOpaque = false
            val hdr = JPanel(FlowLayout(FlowLayout.LEFT, 6, 0)).apply {
                isOpaque = false
                alignmentX = Component.LEFT_ALIGNMENT
                add(JLabel(VectorIcon(Ic.PIN, 16, s.primary.toAwtColor())))
                add(JLabel("ピン留め").apply {
                    font = DesktopFonts.themed(16f, bold = true, textSample = "ピン留め")
                    foreground = s.primary.toAwtColor()
                })
            }
            add(hdr)
            add(Box.createVerticalStrut(8))
            val grid = JPanel(GridLayout(0, 3, 10, 10)).apply {
                isOpaque = false
                alignmentX = Component.LEFT_ALIGNMENT
                maximumSize = Dimension(Int.MAX_VALUE, ((items.size + 2) / 3) * 66)
                items.forEach { p ->
                    val sl = if (p.isSetlist) SetlistStore.get(p.browseId) else null
                    val card = SonivaCardPanel(elevated = true).apply {
                        layout = BorderLayout(10, 0)
                        border = BorderFactory.createEmptyBorder(6, 6, 6, 10)
                        preferredSize = Dimension(200, 56)
                        cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
                        val art = SonivaArtBox(44, radiusPx = 8f, placeholderIcon = if (p.isSetlist) Ic.EQUALIZER else Ic.QUEUE).apply {
                            load(sl?.thumb ?: p.thumb, 96)
                        }
                        val txt = JPanel().apply {
                            layout = BoxLayout(this, BoxLayout.Y_AXIS)
                            isOpaque = false
                            add(Box.createVerticalGlue())
                            add(JLabel(sl?.title ?: p.title).apply {
                                font = DesktopFonts.themed(13f, bold = true, textSample = p.title)
                                foreground = s.onSurface.toAwtColor()
                            })
                            val sub = if (sl != null) "セットリスト • ${sl.songs.size}曲" else p.subtitle
                            if (sub.isNotBlank()) {
                                add(JLabel(sub).apply {
                                    font = DesktopFonts.themed(11f, textSample = sub)
                                    foreground = s.onSurfaceVariant.toAwtColor()
                                })
                            }
                            add(Box.createVerticalGlue())
                        }
                        add(art, BorderLayout.WEST)
                        add(txt, BorderLayout.CENTER)
                        val pinCard = this
                        addMouseListener(object : MouseAdapter() {
                            override fun mouseClicked(e: MouseEvent) {
                                if (SwingUtilities.isRightMouseButton(e)) {
                                    val pm = JPopupMenu()
                                    pm.add(JMenuItem("ピン留めを解除").apply {
                                        addActionListener { PinnedStore.unpin(p.id); renderCurrent() }
                                    })
                                    pm.show(pinCard, e.x, e.y)
                                } else if (p.isSetlist) nav.showSetlist(p.browseId)
                                else nav.showBrowse(p.browseId, null, p.title, p.thumb)
                            }
                        })
                    }
                    add(card)
                }
            }
            add(grid)
        }
    }

    private fun buildSpeedDialSection(pool: List<Song>): JComponent {
        val s = DesktopTheme.scheme
        val rows = Prefs.speedDialRows.coerceIn(1, 4)
        val cols = 4
        val count = rows * cols
        val slice = (0 until minOf(count, pool.size)).map { pool[(speedDialOffset + it) % pool.size] }
        return JPanel().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            isOpaque = false
            val hdr = JPanel(BorderLayout()).apply {
                isOpaque = false
                alignmentX = Component.LEFT_ALIGNMENT
                maximumSize = Dimension(Int.MAX_VALUE, 36)
                add(JLabel("スピードダイヤル").apply {
                    font = DesktopFonts.themed(17f, bold = true, textSample = "スピードダイヤル")
                    foreground = s.onSurface.toAwtColor()
                }, BorderLayout.WEST)
                add(SonivaButton("シャッフル", SonivaBtnStyle.TONAL, Ic.SHUFFLE, compact = true) {
                    speedDialOffset = (speedDialOffset + count) % pool.size.coerceAtLeast(1)
                    renderCurrent()
                }, BorderLayout.EAST)
            }
            add(hdr)
            add(Box.createVerticalStrut(8))
            val grid = JPanel(GridLayout(rows, cols, 10, 10)).apply {
                isOpaque = false
                alignmentX = Component.LEFT_ALIGNMENT
                maximumSize = Dimension(Int.MAX_VALUE, rows * 68)
                slice.forEach { sg ->
                    val tile = SonivaCardPanel(elevated = true).apply {
                        layout = BorderLayout(8, 0)
                        border = BorderFactory.createEmptyBorder(6, 6, 6, 8)
                        preferredSize = Dimension(180, 58)
                        cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
                        add(SonivaArtBox(46, radiusPx = 8f).apply { load(sg.thumb, 100) }, BorderLayout.WEST)
                        val txt = JPanel().apply {
                            layout = BoxLayout(this, BoxLayout.Y_AXIS)
                            isOpaque = false
                            add(Box.createVerticalGlue())
                            add(JLabel(sg.title).apply {
                                font = DesktopFonts.themed(12.5f, bold = true, textSample = sg.title)
                                foreground = s.onSurface.toAwtColor()
                            })
                            add(JLabel(sg.artistText).apply {
                                font = DesktopFonts.themed(11f, textSample = sg.artistText)
                                foreground = s.onSurfaceVariant.toAwtColor()
                            })
                            add(Box.createVerticalGlue())
                        }
                        add(txt, BorderLayout.CENTER)
                        val tileRef = this
                        addMouseListener(object : MouseAdapter() {
                            override fun mouseClicked(e: MouseEvent) {
                                if (SwingUtilities.isRightMouseButton(e)) DesktopItems.showContextMenu(nav, tileRef, e.x, e.y, sg)
                                else Player.playQueue(pool, pool.indexOfFirst { it.videoId == sg.videoId }.coerceAtLeast(0), "スピードダイヤル")
                            }
                        })
                    }
                    add(tile)
                }
            }
            add(grid)
        }
    }

    private fun buildShelfSection(sectionId: String, shelf: Shelf): JComponent {
        val s = DesktopTheme.scheme
        val season = SeasonStyle.detectSeason(shelf.title)
        val effBg = HomeCategoryBg.resolveEffective(HomeLayoutStore.bgOverrideFor(sectionId))
        val fillCol = HomeCategoryBg.cardFillColor(effBg, s)

        val container: JPanel = when {
            season != null -> SonivaSeasonBanner(season, DesktopTheme.cardRadius(true)).apply {
                layout = BoxLayout(this, BoxLayout.Y_AXIS)
                border = BorderFactory.createEmptyBorder(14, 14, 12, 14)
            }
            fillCol != 0 -> SonivaCardPanel(largeRadius = true).apply {
                fillOverride = fillCol
                layout = BoxLayout(this, BoxLayout.Y_AXIS)
                border = BorderFactory.createEmptyBorder(14, 14, 12, 14)
            }
            else -> JPanel().apply {
                layout = BoxLayout(this, BoxLayout.Y_AXIS)
                isOpaque = false
            }
        }

        val pal = season?.let { SeasonStyle.palette(it, s.dark) }
        val titleCol = (pal?.titleColor ?: s.onSurface).toAwtColor()
        val subCol = (pal?.subColor ?: s.onSurfaceVariant).toAwtColor()

        val hdr = JPanel(BorderLayout()).apply {
            isOpaque = false
            alignmentX = Component.LEFT_ALIGNMENT
            maximumSize = Dimension(Int.MAX_VALUE, 36)
            val txt = JPanel().apply {
                layout = BoxLayout(this, BoxLayout.Y_AXIS)
                isOpaque = false
                val strap = shelf.strapline
                if (!strap.isNullOrBlank()) {
                    add(JLabel(strap).apply {
                        font = DesktopFonts.themed(11f, textSample = strap)
                        foreground = subCol
                    })
                }
                add(JLabel(shelf.title.ifBlank { "おすすめ" }).apply {
                    font = DesktopFonts.themed(17.5f, bold = true, textSample = shelf.title)
                    foreground = titleCol
                })
            }
            add(txt, BorderLayout.WEST)
            shelf.more?.let { ep ->
                add(SonivaButton("すべて表示", SonivaBtnStyle.TEXT, compact = true) {
                    nav.showBrowse(ep.browseId, ep.params, shelf.title, shelf.thumb)
                }, BorderLayout.EAST)
            }
        }
        container.add(hdr)
        container.add(Box.createVerticalStrut(8))

        val shelfSongs = shelf.items.filterIsInstance<Song>()
        if (shelf.listStyle && shelf.isSongList) {
            shelfSongs.take(8).forEachIndexed { idx, sg ->
                container.add(DesktopItems.buildSongRow(nav, sg, idx, shelfSongs, shelf.title))
            }
        } else {
            val row = JPanel(FlowLayout(FlowLayout.LEFT, 10, 2)).apply { isOpaque = false }
            shelf.items.take(24).forEach { it ->
                row.add(DesktopItems.buildCard(nav, it, shelfSongs))
            }
            val rowH = if (shelf.items.firstOrNull() is Category) 68 else 224
            val sc = SonivaScrollPane(row, horizontal = true).apply {
                alignmentX = Component.LEFT_ALIGNMENT
                preferredSize = Dimension(400, rowH)
                maximumSize = Dimension(Int.MAX_VALUE, rowH)
            }
            container.add(sc)
        }
        return container
    }
}

/** Multi-source Search screen (YouTube Music + SoundCloud + Local) with persistent history & YTM type filters. */
class DesktopSearchPanel(private val nav: DesktopNavigator) : JPanel(BorderLayout()) {
    private val field = JTextField()
    private val resultsBox = JPanel().apply {
        layout = BoxLayout(this, BoxLayout.Y_AXIS)
        isOpaque = false
        border = BorderFactory.createEmptyBorder(8, 20, 24, 20)
    }
    private val filterRow = JPanel(FlowLayout(FlowLayout.LEFT, 8, 4)).apply { isOpaque = false }
    private var sourceFilter = 0 // 0 All, 1 YTM Songs, 2 YTM Videos, 3 YTM Albums, 4 YTM Playlists, 5 YTM Artists, 6 SoundCloud, 7 Local
    private var lastQuery = ""
    private var searchGen = 0

    private val filterDefs = listOf(
        0 to "すべて",
        1 to "曲",
        2 to "動画",
        3 to "アルバム",
        4 to "プレイリスト",
        5 to "アーティスト",
        6 to "SoundCloud",
        7 to "ローカル",
    )

    init {
        isOpaque = false
        val top = JPanel().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            isOpaque = false
            border = BorderFactory.createEmptyBorder(14, 20, 6, 20)
        }
        val searchCard = SonivaCardPanel(largeRadius = true, elevated = true).apply {
            layout = BorderLayout(10, 0)
            border = BorderFactory.createEmptyBorder(6, 14, 6, 10)
            maximumSize = Dimension(Int.MAX_VALUE, 48)
            add(JLabel(VectorIcon(Ic.SEARCH, 20, DesktopTheme.scheme.onSurfaceVariant.toAwtColor())), BorderLayout.WEST)
            field.isOpaque = false
            field.border = BorderFactory.createEmptyBorder(4, 4, 4, 4)
            field.font = DesktopFonts.themed(15f, textSample = "検索")
            field.addActionListener { runSearch(field.text.trim()) }
            add(field, BorderLayout.CENTER)
            val rightBtns = JPanel(FlowLayout(FlowLayout.RIGHT, 4, 0)).apply {
                isOpaque = false
                add(SonivaIconButton(Ic.CLOSE, 32, 16) {
                    field.text = ""; lastQuery = ""; renderHistory()
                })
                add(SonivaButton("検索", SonivaBtnStyle.FILLED, compact = true) { runSearch(field.text.trim()) })
            }
            add(rightBtns, BorderLayout.EAST)
        }
        top.add(searchCard)
        top.add(Box.createVerticalStrut(8))
        rebuildFilterChips()
        top.add(SonivaScrollPane(filterRow, horizontal = true).apply {
            preferredSize = Dimension(400, 44)
            maximumSize = Dimension(Int.MAX_VALUE, 44)
        })
        add(top, BorderLayout.NORTH)
        add(SonivaScrollPane(resultsBox), BorderLayout.CENTER)
        applyThemeColors()
        renderHistory()
    }

    fun focusInput() {
        field.requestFocusInWindow()
        field.selectAll()
    }

    fun applyThemeColors() {
        val s = DesktopTheme.scheme
        field.foreground = s.onSurface.toAwtColor()
        field.caretColor = s.primary.toAwtColor()
        rebuildFilterChips()
        if (lastQuery.isEmpty()) renderHistory()
        repaint()
    }

    private fun rebuildFilterChips() {
        filterRow.removeAll()
        filterDefs.forEach { (id, label) ->
            filterRow.add(SonivaChip(label, sourceFilter == id) {
                sourceFilter = id
                rebuildFilterChips()
                if (lastQuery.isNotEmpty()) runSearch(lastQuery)
            })
        }
        filterRow.revalidate(); filterRow.repaint()
    }

    private fun ytmParamsFor(filterId: Int): String? = when (filterId) {
        1 -> "EgWKAQIIAWoKEAMQBBAJEAoQBQ%3D%3D" // Songs
        2 -> "EgWKAQIQAWoKEAMQBBAJEAoQBQ%3D%3D" // Videos
        3 -> "EgWKAQIYAWoKEAMQBBAJEAoQBQ%3D%3D" // Albums
        4 -> "EgeKAQQoAEABagoQAxAEEAkQChAF"     // Playlists
        5 -> "EgWKAQIgAWoKEAMQBBAJEAoQBQ%3D%3D" // Artists
        else -> null
    }

    fun runSearch(q: String) {
        if (q.isEmpty()) { renderHistory(); return }
        lastQuery = q
        saveSearchHistory(q)
        val gen = ++searchGen
        resultsBox.removeAll()
        resultsBox.add(JLabel("「$q」を検索中…").apply {
            font = DesktopFonts.themed(14f, textSample = q)
            foreground = DesktopTheme.scheme.onSurfaceVariant.toAwtColor()
        })
        resultsBox.revalidate(); resultsBox.repaint()

        SonivaRuntime.bg({
            val shelves = ArrayList<Shelf>()
            if (sourceFilter in 0..5) {
                try {
                    val res = YTM.search(q, ytmParamsFor(sourceFilter))
                    if (res.shelves.isNotEmpty()) shelves.addAll(res.shelves)
                    else if (res.items.isNotEmpty()) shelves.add(Shelf("YouTube Music", res.items))
                } catch (_: Throwable) { }
            }
            if (sourceFilter == 0 || sourceFilter == 6) {
                try {
                    val sc = SoundCloud.searchTracks(q, 24)
                    if (sc.isNotEmpty()) shelves.add(Shelf("SoundCloud", sc, listStyle = true))
                } catch (_: Throwable) { }
            }
            if (sourceFilter == 0 || sourceFilter == 7) {
                val ql = q.lowercase()
                val loc = DesktopLocalLibrary.scanAll().filter {
                    it.title.lowercase().contains(ql) || it.artistText.lowercase().contains(ql) || (it.album?.name?.lowercase()?.contains(ql) == true)
                }
                if (loc.isNotEmpty()) shelves.add(Shelf("ローカル音楽", loc, listStyle = true))
            }
            shelves
        }) { r ->
            if (gen != searchGen) return@bg
            val shelves = r.getOrNull().orEmpty()
            resultsBox.removeAll()
            val s = DesktopTheme.scheme
            if (shelves.isEmpty()) {
                resultsBox.add(JLabel("「$q」に一致する結果はありませんでした").apply {
                    font = DesktopFonts.themed(14f, textSample = q)
                    foreground = s.onSurfaceVariant.toAwtColor()
                })
            } else {
                shelves.forEach { sh ->
                    if (sh.items.isEmpty()) return@forEach
                    resultsBox.add(JLabel(sh.title.ifBlank { "検索結果" }).apply {
                        font = DesktopFonts.themed(16f, bold = true, textSample = sh.title)
                        foreground = s.onSurface.toAwtColor()
                        alignmentX = Component.LEFT_ALIGNMENT
                        border = BorderFactory.createEmptyBorder(10, 4, 6, 4)
                    })
                    val songs = sh.items.filterIsInstance<Song>()
                    if (sh.isSongList) {
                        songs.forEach { sg ->
                            val row = DesktopItems.buildSongRow(nav, sg, contextSongs = songs, queueTitle = "検索: $q")
                            row.alignmentX = Component.LEFT_ALIGNMENT
                            resultsBox.add(row)
                        }
                    } else {
                        val flow = JPanel(FlowLayout(FlowLayout.LEFT, 10, 4)).apply { isOpaque = false }
                        sh.items.forEach { item -> flow.add(DesktopItems.buildCard(nav, item, songs)) }
                        resultsBox.add(SonivaScrollPane(flow, horizontal = true).apply {
                            alignmentX = Component.LEFT_ALIGNMENT
                            preferredSize = Dimension(400, 224)
                            maximumSize = Dimension(Int.MAX_VALUE, 224)
                        })
                    }
                }
            }
            resultsBox.revalidate(); resultsBox.repaint()
        }
    }

    private fun renderHistory() {
        resultsBox.removeAll()
        val s = DesktopTheme.scheme
        val hist = loadSearchHistory()
        if (hist.isEmpty()) {
            resultsBox.add(JLabel("曲名・アーティスト・アルバムを入力して Enter で検索").apply {
                font = DesktopFonts.themed(14f, textSample = "曲名")
                foreground = s.onSurfaceVariant.toAwtColor()
            })
        } else {
            val hdr = JPanel(BorderLayout()).apply {
                isOpaque = false; alignmentX = Component.LEFT_ALIGNMENT; maximumSize = Dimension(Int.MAX_VALUE, 32)
                add(JLabel("最近の検索").apply {
                    font = DesktopFonts.themed(15f, bold = true, textSample = "最近の検索")
                    foreground = s.onSurface.toAwtColor()
                }, BorderLayout.WEST)
                add(SonivaButton("履歴を消去", SonivaBtnStyle.TEXT, compact = true) {
                    Prefs.searchHistory = "[]"
                    renderHistory()
                }, BorderLayout.EAST)
            }
            resultsBox.add(hdr)
            resultsBox.add(Box.createVerticalStrut(8))
            val chips = JPanel(FlowLayout(FlowLayout.LEFT, 8, 8)).apply {
                isOpaque = false; alignmentX = Component.LEFT_ALIGNMENT
                hist.forEach { q ->
                    add(SonivaChip(q, false) { field.text = q; runSearch(q) })
                }
            }
            resultsBox.add(chips)
        }
        resultsBox.revalidate(); resultsBox.repaint()
    }

    private fun loadSearchHistory(): List<String> = try {
        val arr = JSONArray(Prefs.searchHistory)
        (0 until arr.length()).mapNotNull { arr.optString(it).takeIf { s -> s.isNotBlank() } }
    } catch (_: Throwable) { emptyList() }

    private fun saveSearchHistory(q: String) {
        val cur = loadSearchHistory().filterNot { it.equals(q, ignoreCase = true) }.toMutableList()
        cur.add(0, q)
        val arr = JSONArray().apply { cur.take(16).forEach { put(it) } }
        Prefs.searchHistory = arr.toString()
    }
}

/** Pushable Artist / Album / Playlist / Mood Browse page with blurred hero artwork & track list. */
class DesktopBrowsePanel(
    private val nav: DesktopNavigator,
    private val browseId: String,
    private val params: String?,
    private val initialTitle: String,
    private val initialThumb: String?,
) : JPanel(BorderLayout()) {
    private val body = JPanel().apply {
        layout = BoxLayout(this, BoxLayout.Y_AXIS)
        isOpaque = false
        border = BorderFactory.createEmptyBorder(14, 24, 28, 24)
    }

    init {
        isOpaque = false
        val topBar = JPanel(BorderLayout()).apply {
            isOpaque = false
            border = BorderFactory.createEmptyBorder(10, 14, 6, 16)
            val left = JPanel(FlowLayout(FlowLayout.LEFT, 8, 0)).apply {
                isOpaque = false
                add(SonivaIconButton(Ic.BACK, 38, 20) { nav.goBack() })
                add(JLabel(initialTitle).apply {
                    font = DesktopFonts.themed(17f, bold = true, textSample = initialTitle)
                    foreground = DesktopTheme.scheme.onSurface.toAwtColor()
                })
            }
            add(left, BorderLayout.WEST)
        }
        add(topBar, BorderLayout.NORTH)
        add(SonivaScrollPane(body), BorderLayout.CENTER)
        load()
    }

    private fun load() {
        body.removeAll()
        body.add(JLabel("読み込み中…").apply {
            font = DesktopFonts.themed(14f, textSample = "読み込み中")
            foreground = DesktopTheme.scheme.onSurfaceVariant.toAwtColor()
        })
        body.revalidate(); body.repaint()

        SonivaRuntime.bg({
            if (SoundCloud.isPlaylist(browseId)) SoundCloud.playlist(SoundCloud.playlistId(browseId))
            else YTM.browse(browseId, params)
        }) { r ->
            body.removeAll()
            val page = r.getOrNull()
            if (page == null) {
                body.add(JLabel("ページの読み込みに失敗しました: ${r.exceptionOrNull()?.message ?: ""}").apply {
                    foreground = DesktopTheme.scheme.error.toAwtColor()
                })
                body.revalidate(); body.repaint()
                return@bg
            }
            renderPage(page)
            body.revalidate(); body.repaint()
        }
    }

    private fun renderPage(page: BrowsePage) {
        val s = DesktopTheme.scheme
        val hero = SonivaCardPanel(largeRadius = true, elevated = true).apply {
            layout = BorderLayout(20, 0)
            border = BorderFactory.createEmptyBorder(18, 18, 18, 18)
            alignmentX = Component.LEFT_ALIGNMENT
            maximumSize = Dimension(Int.MAX_VALUE, 196)
            val art = SonivaArtBox(156, radiusPx = 14f, circle = page.isArtist, placeholderIcon = if (page.isArtist) Ic.ARTIST else Ic.ALBUM).apply {
                load(page.thumb ?: initialThumb, 320)
            }
            val meta = JPanel().apply {
                layout = BoxLayout(this, BoxLayout.Y_AXIS)
                isOpaque = false
                add(JLabel(page.title.ifBlank { initialTitle }).apply {
                    font = DesktopFonts.themed(24f, bold = true, textSample = page.title)
                    foreground = s.onSurface.toAwtColor()
                })
                val sub = listOf(page.subtitle, page.secondSubtitle).filter { it.isNotBlank() }.joinToString(" • ")
                if (sub.isNotBlank()) {
                    add(Box.createVerticalStrut(4))
                    add(JLabel(sub).apply {
                        font = DesktopFonts.themed(13f, textSample = sub)
                        foreground = s.onSurfaceVariant.toAwtColor()
                    })
                }
                add(Box.createVerticalStrut(14))
                val actions = JPanel(FlowLayout(FlowLayout.LEFT, 8, 0)).apply {
                    isOpaque = false
                    alignmentX = Component.LEFT_ALIGNMENT
                    if (page.songs.isNotEmpty() || !page.playlistId.isNullOrEmpty()) {
                        add(SonivaButton("再生", SonivaBtnStyle.FILLED, Ic.PLAY) {
                            if (page.songs.isNotEmpty()) Player.playQueue(page.songs, 0, page.title)
                            else page.playlistId?.let { Player.playPlaylistId(it, title = page.title) }
                        })
                        add(SonivaButton("シャッフル", SonivaBtnStyle.TONAL, Ic.SHUFFLE) {
                            if (page.songs.isNotEmpty()) Player.playQueue(page.songs.shuffled(), 0, page.title)
                            else page.shufflePlaylistId?.let { Player.playPlaylistId(it, title = page.title) }
                        })
                    }
                    page.radioPlaylistId?.let { rid ->
                        add(SonivaButton("ラジオ", SonivaBtnStyle.OUTLINED, Ic.RADIO) {
                            Player.playPlaylistId(rid, title = "${page.title} ラジオ")
                        })
                    }
                    if (!page.isArtist) {
                        val pinObj = PinnedItem.fromPlaylist(Playlist(browseId, page.title.ifBlank { initialTitle }, page.subtitle, page.thumb ?: initialThumb, page.playlistId))
                        val pinBtn = SonivaButton(if (PinnedStore.isPinned(pinObj.id)) "ピン留め済み" else "ピン留め", SonivaBtnStyle.OUTLINED, Ic.PIN) {}
                        pinBtn.addMouseListener(object : MouseAdapter() {
                            override fun mouseReleased(e: MouseEvent) {
                                val on = PinnedStore.toggle(pinObj)
                                pinBtn.label = if (on) "ピン留め済み" else "ピン留め"
                                nav.refreshAllTabs()
                            }
                        })
                        add(pinBtn)
                    }
                }
                add(actions)
            }
            add(art, BorderLayout.WEST)
            add(meta, BorderLayout.CENTER)
        }
        body.add(hero)
        body.add(Box.createVerticalStrut(16))

        if (page.songs.isNotEmpty()) {
            page.songs.forEachIndexed { idx, sg ->
                val row = DesktopItems.buildSongRow(nav, sg, idx, page.songs, page.title)
                row.alignmentX = Component.LEFT_ALIGNMENT
                body.add(row)
            }
            body.add(Box.createVerticalStrut(16))
        }

        page.shelves.forEach { sh ->
            if (sh.items.isEmpty()) return@forEach
            body.add(JLabel(sh.title).apply {
                font = DesktopFonts.themed(17f, bold = true, textSample = sh.title)
                foreground = s.onSurface.toAwtColor()
                alignmentX = Component.LEFT_ALIGNMENT
                border = BorderFactory.createEmptyBorder(8, 0, 8, 0)
            })
            val songs = sh.items.filterIsInstance<Song>()
            if (sh.isSongList) {
                songs.forEachIndexed { idx, sg ->
                    val r = DesktopItems.buildSongRow(nav, sg, idx, songs, sh.title)
                    r.alignmentX = Component.LEFT_ALIGNMENT
                    body.add(r)
                }
            } else {
                val row = JPanel(FlowLayout(FlowLayout.LEFT, 10, 2)).apply { isOpaque = false }
                sh.items.forEach { row.add(DesktopItems.buildCard(nav, it, songs)) }
                body.add(SonivaScrollPane(row, horizontal = true).apply {
                    alignmentX = Component.LEFT_ALIGNMENT
                    preferredSize = Dimension(400, 224)
                    maximumSize = Dimension(Int.MAX_VALUE, 224)
                })
            }
        }
    }
}

/** Library screen: YouTube Music (Liked & Playlists), SoundCloud, Local Music (Watched Folders), Setlists & History. */
class DesktopLibraryPanel(private val nav: DesktopNavigator) : JPanel(BorderLayout()) {
    private val tabsRow = JPanel(FlowLayout(FlowLayout.LEFT, 8, 4)).apply {
        isOpaque = false
        border = BorderFactory.createEmptyBorder(12, 20, 6, 20)
    }
    private val content = JPanel().apply {
        layout = BoxLayout(this, BoxLayout.Y_AXIS)
        isOpaque = false
        border = BorderFactory.createEmptyBorder(8, 20, 28, 20)
    }
    private var activeTab = 0 // 0 YTM, 1 SoundCloud, 2 Local, 3 Setlists, 4 History

    init {
        isOpaque = false
        add(tabsRow, BorderLayout.NORTH)
        add(SonivaScrollPane(content), BorderLayout.CENTER)
        rebuildTabs()
        loadActiveTab()
    }

    fun reload() {
        rebuildTabs()
        loadActiveTab()
    }

    private fun rebuildTabs() {
        tabsRow.removeAll()
        val defs = listOf(0 to "YouTube Music", 1 to "SoundCloud", 2 to "ローカル音楽", 3 to "セットリスト", 4 to "再生履歴")
        defs.forEach { (id, label) ->
            tabsRow.add(SonivaChip(label, activeTab == id) {
                activeTab = id
                rebuildTabs()
                loadActiveTab()
            })
        }
        tabsRow.revalidate(); tabsRow.repaint()
    }

    private fun loadActiveTab() {
        content.removeAll()
        val s = DesktopTheme.scheme
        when (activeTab) {
            0 -> loadYtmLibrary()
            1 -> loadScLibrary()
            2 -> renderLocalLibrary()
            3 -> renderSetlists()
            4 -> renderHistory()
        }
        content.revalidate(); content.repaint()
    }

    private fun loadYtmLibrary() {
        val s = DesktopTheme.scheme
        if (!Prefs.loggedIn) {
            content.add(JLabel("YouTube Music にログインすると、高く評価した曲やプレイリストが表示されます。").apply {
                font = DesktopFonts.themed(14f, textSample = "ログイン")
                foreground = s.onSurfaceVariant.toAwtColor()
                alignmentX = Component.LEFT_ALIGNMENT
            })
            content.add(Box.createVerticalStrut(12))
            content.add(SonivaButton("アカウント連携を開く", SonivaBtnStyle.FILLED, Ic.ACCOUNT) { nav.showSettings(0) }.apply {
                alignmentX = Component.LEFT_ALIGNMENT
            })
            return
        }
        val hdr = JPanel(FlowLayout(FlowLayout.LEFT, 8, 0)).apply {
            isOpaque = false; alignmentX = Component.LEFT_ALIGNMENT; maximumSize = Dimension(Int.MAX_VALUE, 44)
            add(SonivaButton("高く評価した曲", SonivaBtnStyle.TONAL, Ic.FAV) { nav.showBrowse("FEmusic_liked_videos", null, "高く評価した曲", null) })
            add(SonivaButton("新規プレイリスト", SonivaBtnStyle.OUTLINED, Ic.ADD) {
                val name = JOptionPane.showInputDialog(nav.ownerWindow(), "新しい YouTube Music プレイリスト名:")?.trim()
                if (!name.isNullOrEmpty()) {
                    SonivaRuntime.bg({ YTM.createPlaylist(name) }) { r ->
                        if (r.isSuccess) { nav.showToast("「$name」を作成しました"); loadYtmLibrary() }
                        else nav.showToast("作成に失敗しました: ${r.exceptionOrNull()?.message ?: ""}")
                    }
                }
            })
        }
        content.add(hdr)
        content.add(Box.createVerticalStrut(10))
        content.add(JLabel("プレイリストを読み込み中…").apply { foreground = s.onSurfaceVariant.toAwtColor() })
        SonivaRuntime.bg({
            YTM.library("FEmusic_liked_playlists").first
        }) { r ->
            if (activeTab != 0) return@bg
            content.removeAll()
            content.add(hdr)
            content.add(Box.createVerticalStrut(12))
            val items = r.getOrNull().orEmpty()
            if (items.isEmpty()) {
                content.add(JLabel("プレイリストがありません").apply { foreground = DesktopTheme.scheme.onSurfaceVariant.toAwtColor() })
            } else {
                val grid = JPanel(GridLayout(0, 4, 10, 10)).apply {
                    isOpaque = false; alignmentX = Component.LEFT_ALIGNMENT
                    items.forEach { add(DesktopItems.buildCard(nav, it, cardSize = 148)) }
                }
                content.add(grid)
            }
            content.revalidate(); content.repaint()
        }
    }

    private fun loadScLibrary() {
        val s = DesktopTheme.scheme
        if (!Prefs.scLoggedIn) {
            content.add(JLabel("SoundCloud に連携すると、いいねしたトラックやプレイリストが表示されます。").apply {
                font = DesktopFonts.themed(14f, textSample = "SoundCloud")
                foreground = s.onSurfaceVariant.toAwtColor()
                alignmentX = Component.LEFT_ALIGNMENT
            })
            content.add(Box.createVerticalStrut(12))
            content.add(SonivaButton("SoundCloud 連携を開く", SonivaBtnStyle.FILLED, Ic.CLOUD) { nav.showSettings(0) }.apply {
                alignmentX = Component.LEFT_ALIGNMENT
            })
            return
        }
        content.add(JLabel("SoundCloud ライブラリを読み込み中…").apply { foreground = s.onSurfaceVariant.toAwtColor() })
        SonivaRuntime.bg({
            val likes = try { SoundCloud.likedTracks() } catch (_: Throwable) { emptyList() }
            val pls = try { SoundCloud.userPlaylists() } catch (_: Throwable) { emptyList() }
            likes to pls
        }) { r ->
            if (activeTab != 1) return@bg
            content.removeAll()
            val (likes, pls) = r.getOrNull() ?: (emptyList<Song>() to emptyList<Playlist>())
            if (pls.isNotEmpty()) {
                content.add(JLabel("プレイリスト").apply {
                    font = DesktopFonts.themed(16f, bold = true, textSample = "プレイリスト")
                    foreground = DesktopTheme.scheme.onSurface.toAwtColor()
                    alignmentX = Component.LEFT_ALIGNMENT
                })
                val row = JPanel(FlowLayout(FlowLayout.LEFT, 10, 6)).apply { isOpaque = false }
                pls.forEach { row.add(DesktopItems.buildCard(nav, it)) }
                content.add(SonivaScrollPane(row, horizontal = true).apply {
                    alignmentX = Component.LEFT_ALIGNMENT; preferredSize = Dimension(400, 224); maximumSize = Dimension(Int.MAX_VALUE, 224)
                })
            }
            content.add(JLabel("いいねしたトラック (${likes.size})").apply {
                font = DesktopFonts.themed(16f, bold = true, textSample = "いいね")
                foreground = DesktopTheme.scheme.onSurface.toAwtColor()
                alignmentX = Component.LEFT_ALIGNMENT
                border = BorderFactory.createEmptyBorder(10, 0, 6, 0)
            })
            likes.forEachIndexed { i, sg ->
                content.add(DesktopItems.buildSongRow(nav, sg, i, likes, "SoundCloud いいね").apply { alignmentX = Component.LEFT_ALIGNMENT })
            }
            content.revalidate(); content.repaint()
        }
    }

    private fun renderLocalLibrary() {
        val s = DesktopTheme.scheme
        val actions = JPanel(FlowLayout(FlowLayout.LEFT, 8, 0)).apply {
            isOpaque = false; alignmentX = Component.LEFT_ALIGNMENT; maximumSize = Dimension(Int.MAX_VALUE, 44)
            add(SonivaButton("フォルダを追加", SonivaBtnStyle.FILLED, Ic.FOLDER) {
                val fc = JFileChooser().apply { fileSelectionMode = JFileChooser.DIRECTORIES_ONLY; dialogTitle = "音楽フォルダを選択" }
                if (fc.showOpenDialog(nav.ownerWindow()) == JFileChooser.APPROVE_OPTION) {
                    fc.selectedFile?.let { DesktopLocalLibrary.addDirectory(it); loadActiveTab(); nav.refreshAllTabs() }
                }
            })
            add(SonivaButton("音声ファイルを開く", SonivaBtnStyle.TONAL, Ic.NOTE) {
                val fc = JFileChooser().apply { fileSelectionMode = JFileChooser.FILES_ONLY; isMultiSelectionEnabled = true }
                if (fc.showOpenDialog(nav.ownerWindow()) == JFileChooser.APPROVE_OPTION) {
                    val added = fc.selectedFiles.map { DesktopLocalLibrary.registerFile(it) }
                    if (added.isNotEmpty()) {
                        Player.playQueue(added, 0, "ローカル")
                        loadActiveTab()
                    }
                }
            })
            add(SonivaButton("再スキャン", SonivaBtnStyle.OUTLINED, Ic.REFRESH) { loadActiveTab() })
        }
        content.add(actions)
        content.add(Box.createVerticalStrut(10))

        val dirs = DesktopLocalLibrary.watchedDirectories()
        if (dirs.isNotEmpty()) {
            val dirRow = JPanel(FlowLayout(FlowLayout.LEFT, 8, 4)).apply {
                isOpaque = false; alignmentX = Component.LEFT_ALIGNMENT
                dirs.forEach { d ->
                    add(SonivaChip("${d.name}  ×", false) {
                        DesktopLocalLibrary.removeDirectory(d)
                        loadActiveTab()
                    })
                }
            }
            content.add(dirRow)
            content.add(Box.createVerticalStrut(8))
        }

        val songs = DesktopLocalLibrary.scanAll()
        if (songs.isEmpty()) {
            content.add(JLabel("「フォルダを追加」または「音声ファイルを開く」から FLAC / MP3 / WAV / M4A / OGG / OPUS を再生できます。").apply {
                font = DesktopFonts.themed(13.5f, textSample = "フォルダ")
                foreground = s.onSurfaceVariant.toAwtColor()
                alignmentX = Component.LEFT_ALIGNMENT
            })
        } else {
            songs.forEachIndexed { i, sg ->
                content.add(DesktopItems.buildSongRow(nav, sg, i, songs, "ローカル音楽").apply { alignmentX = Component.LEFT_ALIGNMENT })
            }
        }
    }

    private fun renderSetlists() {
        val s = DesktopTheme.scheme
        val actions = JPanel(FlowLayout(FlowLayout.LEFT, 8, 0)).apply {
            isOpaque = false; alignmentX = Component.LEFT_ALIGNMENT; maximumSize = Dimension(Int.MAX_VALUE, 44)
            add(SonivaButton("新しいセットリスト", SonivaBtnStyle.FILLED, Ic.ADD) {
                val name = JOptionPane.showInputDialog(nav.ownerWindow(), "セットリスト名:", "新規セットリスト", JOptionPane.PLAIN_MESSAGE)?.trim()
                if (!name.isNullOrEmpty()) {
                    val sl = SetlistStore.create(name)
                    nav.showSetlist(sl.id)
                }
            })
            if (Player.queue.isNotEmpty()) {
                add(SonivaButton("現在のキューから作成", SonivaBtnStyle.TONAL, Ic.QUEUE) {
                    val name = JOptionPane.showInputDialog(nav.ownerWindow(), "セットリスト名:", "マイセットリスト", JOptionPane.PLAIN_MESSAGE)?.trim()
                    if (!name.isNullOrEmpty()) {
                        val sl = SetlistStore.create(name, Player.queue.toList())
                        nav.showSetlist(sl.id)
                    }
                })
            }
        }
        content.add(actions)
        content.add(Box.createVerticalStrut(12))

        val list = SetlistStore.list()
        if (list.isEmpty()) {
            content.add(JLabel("セットリストを作成すると、BPM/キー相性ソートや Spotify 風の曲間 Mix（Bass Swap / テンポ同期 / 波形編集）を作り込めます。").apply {
                font = DesktopFonts.themed(13.5f, textSample = "セットリスト")
                foreground = s.onSurfaceVariant.toAwtColor()
                alignmentX = Component.LEFT_ALIGNMENT
            })
            return
        }
        list.forEach { sl ->
            val card = SonivaCardPanel(elevated = true).apply {
                layout = BorderLayout(12, 0)
                border = BorderFactory.createEmptyBorder(10, 12, 10, 12)
                alignmentX = Component.LEFT_ALIGNMENT
                maximumSize = Dimension(Int.MAX_VALUE, 76)
                cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
                add(SonivaArtBox(54, radiusPx = 10f, placeholderIcon = Ic.EQUALIZER).apply { load(sl.thumb, 120) }, BorderLayout.WEST)
                val info = JPanel().apply {
                    layout = BoxLayout(this, BoxLayout.Y_AXIS)
                    isOpaque = false
                    add(Box.createVerticalGlue())
                    add(JLabel(sl.title).apply {
                        font = DesktopFonts.themed(15f, bold = true, textSample = sl.title)
                        foreground = s.onSurface.toAwtColor()
                    })
                    val mixCnt = sl.transitions.values.count { it.enabled }
                    add(JLabel("${sl.songs.size} 曲 • Mix $mixCnt 箇所").apply {
                        font = DesktopFonts.themed(12f, textSample = "曲")
                        foreground = s.onSurfaceVariant.toAwtColor()
                    })
                    add(Box.createVerticalGlue())
                }
                val btns = JPanel(FlowLayout(FlowLayout.RIGHT, 6, 8)).apply {
                    isOpaque = false
                    add(SonivaButton("Mix 再生", SonivaBtnStyle.FILLED, Ic.PLAY, compact = true) {
                        if (sl.songs.isNotEmpty()) Player.playSetlist(sl, 0)
                    })
                    add(SonivaButton("編集", SonivaBtnStyle.TONAL, compact = true) { nav.showSetlist(sl.id) })
                    add(SonivaIconButton(Ic.DELETE, 32, 17) {
                        SetlistStore.delete(sl.id)
                        loadActiveTab()
                    })
                }
                add(info, BorderLayout.CENTER)
                add(btns, BorderLayout.EAST)
                addMouseListener(object : MouseAdapter() {
                    override fun mouseClicked(e: MouseEvent) { nav.showSetlist(sl.id) }
                })
            }
            content.add(card)
            content.add(Box.createVerticalStrut(8))
        }
    }

    private fun renderHistory() {
        val s = DesktopTheme.scheme
        val hist = History.list()
        val hdr = JPanel(BorderLayout()).apply {
            isOpaque = false; alignmentX = Component.LEFT_ALIGNMENT; maximumSize = Dimension(Int.MAX_VALUE, 38)
            add(JLabel("再生履歴 (${hist.size})").apply {
                font = DesktopFonts.themed(16f, bold = true, textSample = "再生履歴")
                foreground = s.onSurface.toAwtColor()
            }, BorderLayout.WEST)
            if (hist.isNotEmpty()) {
                add(SonivaButton("すべて再生", SonivaBtnStyle.TONAL, Ic.PLAY, compact = true) {
                    Player.playQueue(hist, 0, "再生履歴")
                }, BorderLayout.EAST)
            }
        }
        content.add(hdr)
        content.add(Box.createVerticalStrut(8))
        if (hist.isEmpty()) {
            content.add(JLabel("まだ再生履歴がありません").apply { foreground = s.onSurfaceVariant.toAwtColor() })
        } else {
            hist.forEachIndexed { i, sg ->
                content.add(DesktopItems.buildSongRow(nav, sg, i, hist, "再生履歴").apply { alignmentX = Component.LEFT_ALIGNMENT })
            }
        }
    }
}

/** Modal Home Layout Editor (reorder sections, toggle visibility, per-section background override & Speed Dial rows). */
object DesktopHomeLayoutDialog {
    fun show(nav: DesktopNavigator) {
        val dlg = JDialog(nav.ownerWindow(), "ホームレイアウト編集", Dialog.ModalityType.APPLICATION_MODAL)
        dlg.defaultCloseOperation = JDialog.DISPOSE_ON_CLOSE
        dlg.setSize(520, 560)
        dlg.setLocationRelativeTo(nav.ownerWindow())

        val root = JPanel(BorderLayout(0, 10)).apply {
            background = DesktopTheme.scheme.surface.toAwtColor()
            border = BorderFactory.createEmptyBorder(14, 16, 14, 16)
        }
        val listBox = JPanel().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            isOpaque = false
        }

        fun rebuild() {
            listBox.removeAll()
            val s = DesktopTheme.scheme
            val entries = HomeLayoutStore.list()

            // Global Home category background & Speed Dial rows
            val globCard = SonivaCardPanel(elevated = true).apply {
                layout = GridLayout(0, 1, 0, 8)
                border = BorderFactory.createEmptyBorder(12, 14, 12, 14)
                alignmentX = Component.LEFT_ALIGNMENT
                maximumSize = Dimension(Int.MAX_VALUE, 110)

                val bgRow = JPanel(BorderLayout()).apply {
                    isOpaque = false
                    add(JLabel("共通カテゴリ背景").apply {
                        font = DesktopFonts.themed(13f, bold = true, textSample = "共通")
                        foreground = s.onSurface.toAwtColor()
                    }, BorderLayout.WEST)
                    val chips = JPanel(FlowLayout(FlowLayout.RIGHT, 6, 0)).apply {
                        isOpaque = false
                        listOf(HomeCategoryBg.NONE to "なし", HomeCategoryBg.ACCENT to "アクセント", HomeCategoryBg.GRAY to "グレー").forEach { (m, l) ->
                            add(SonivaChip(l, Prefs.homeCategoryBg == m) {
                                Prefs.homeCategoryBg = m; rebuild(); nav.refreshAllTabs()
                            })
                        }
                    }
                    add(chips, BorderLayout.EAST)
                }
                val sdRow = JPanel(BorderLayout()).apply {
                    isOpaque = false
                    add(JLabel("スピードダイヤル行数 (${Prefs.speedDialRows}行)").apply {
                        font = DesktopFonts.themed(13f, bold = true, textSample = "行数")
                        foreground = s.onSurface.toAwtColor()
                    }, BorderLayout.WEST)
                    add(SonivaSlider(Prefs.speedDialRows, 1, 4, 1) { v ->
                        Prefs.speedDialRows = v; rebuild(); nav.refreshAllTabs()
                    }, BorderLayout.EAST)
                }
                add(bgRow); add(sdRow)
            }
            listBox.add(globCard)
            listBox.add(Box.createVerticalStrut(12))

            entries.forEachIndexed { idx, e ->
                val row = SonivaCardPanel(elevated = false).apply {
                    layout = BorderLayout(8, 0)
                    border = BorderFactory.createEmptyBorder(8, 12, 8, 8)
                    alignmentX = Component.LEFT_ALIGNMENT
                    maximumSize = Dimension(Int.MAX_VALUE, 54)
                    add(JLabel(e.title).apply {
                        font = DesktopFonts.themed(13.5f, bold = !e.hidden, textSample = e.title)
                        foreground = (if (e.hidden) s.onSurfaceVariant else s.onSurface).toAwtColor()
                    }, BorderLayout.CENTER)
                    val ctrls = JPanel(FlowLayout(FlowLayout.RIGHT, 4, 0)).apply {
                        isOpaque = false
                        if (e.id.startsWith("shelf:")) {
                            add(SonivaChip(HomeCategoryBg.label(e.bgOverride), e.bgOverride != HomeCategoryBg.INHERIT) {
                                HomeLayoutStore.cycleBgOverride(e.id); rebuild(); nav.refreshAllTabs()
                            })
                        }
                        add(SonivaIconButton(if (e.hidden) Ic.EYE_OFF else Ic.EYE, 30, 17) {
                            HomeLayoutStore.setHidden(e.id, !e.hidden); rebuild(); nav.refreshAllTabs()
                        })
                        add(SonivaIconButton(Ic.UP, 30, 17) {
                            if (idx > 0) { HomeLayoutStore.move(e.id, -1); rebuild(); nav.refreshAllTabs() }
                        })
                        add(SonivaIconButton(Ic.DOWN, 30, 17) {
                            if (idx < entries.lastIndex) { HomeLayoutStore.move(e.id, +1); rebuild(); nav.refreshAllTabs() }
                        })
                    }
                    add(ctrls, BorderLayout.EAST)
                }
                listBox.add(row)
                listBox.add(Box.createVerticalStrut(6))
            }
            listBox.revalidate(); listBox.repaint()
        }

        rebuild()
        val footer = JPanel(BorderLayout()).apply {
            isOpaque = false
            add(SonivaButton("デフォルトに戻す", SonivaBtnStyle.TEXT, compact = true) {
                HomeLayoutStore.reset(); rebuild(); nav.refreshAllTabs()
            }, BorderLayout.WEST)
            add(SonivaButton("閉じる", SonivaBtnStyle.FILLED, compact = true) { dlg.dispose() }, BorderLayout.EAST)
        }
        root.add(SonivaScrollPane(listBox), BorderLayout.CENTER)
        root.add(footer, BorderLayout.SOUTH)
        dlg.contentPane = root
        dlg.isVisible = true
    }
}
