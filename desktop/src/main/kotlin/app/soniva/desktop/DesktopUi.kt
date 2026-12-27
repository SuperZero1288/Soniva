package app.soniva.desktop

import app.soniva.AppTheme
import app.soniva.Prefs
import app.soniva.SonivaRuntime
import app.soniva.SpectrumLayout
import app.soniva.SpectrumParams
import app.soniva.auth.Accounts
import app.soniva.model.Song
import app.soniva.model.TrackSource
import app.soniva.net.SoundCloud
import app.soniva.net.YTM
import app.soniva.player.DseeMode
import app.soniva.player.EqPresets
import app.soniva.player.PState
import app.soniva.player.PlayerListener
import app.soniva.player.Repeat
import app.soniva.player.SpectrumMath
import app.soniva.player.SpectrumTap
import app.soniva.ui.ColorMath
import app.soniva.ui.Ic
import app.soniva.ui.Scheme
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Cursor
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.GradientPaint
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
import java.io.File
import javax.swing.BorderFactory
import javax.swing.DefaultListCellRenderer
import javax.swing.DefaultListModel
import javax.swing.JButton
import javax.swing.JCheckBox
import javax.swing.JComboBox
import javax.swing.JComponent
import javax.swing.JDialog
import javax.swing.JFileChooser
import javax.swing.JFrame
import javax.swing.JLabel
import javax.swing.JList
import javax.swing.JOptionPane
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.JSlider
import javax.swing.JSplitPane
import javax.swing.JTextArea
import javax.swing.JTextField
import javax.swing.ListSelectionModel
import javax.swing.SwingConstants
import javax.swing.Timer
import javax.swing.UIManager
import kotlin.math.roundToInt

/**
 * Lightweight Phase 2/3 Java2D Soniva Desktop window (zero external UI frameworks):
 *  - Supports all 4 :core themes (Material / Solid / Graphite / Everything) + Dark/Light mode
 *  - Multi-source search (YouTube Music + SoundCloud) + Local file/folder playback
 *  - Real-time DSEE + 10-band EQ + Audio Output device switching + 60fps Audio Spectrum backdrop
 *  - Synced lyrics & live BPM + OS-browser TvAuth OAuth / Cookie / Token sign-in
 */
class SonivaDesktopWindow : JFrame("Soniva Desktop"), PlayerListener {
    private var darkMode: Boolean = Prefs.themeMode != 1
    private var scheme: Scheme = buildScheme()

    private val searchField = JTextField(26)
    private val sourceCombo = JComboBox(arrayOf("ミックス", "YouTube Music", "SoundCloud"))
    private val themeBtn = pillButton(AppTheme.label(Prefs.appTheme))
    private val darkBtn = pillButton(if (darkMode) "Dark" else "Light")
    private val loginBtn = pillButton(loginLabel())
    private val localBtn = pillButton("ローカル")
    private val statusLabel = JLabel("準備完了")

    private val trackModel = DefaultListModel<Song>()
    private val trackList = JList(trackModel)
    private val lyricsArea = JTextArea()
    private val bpmLabel = JLabel("BPM: —")
    private val ffmpegLabel = JLabel()

    private val dseeCheck = JCheckBox("DSEE", Prefs.dseeEnabled)
    private val dseeModeCombo = JComboBox(arrayOf("ナチュラル", "クリア", "ダイナミック"))
    private val eqCheck = JCheckBox("EQ", Prefs.eqEnabled)
    private val eqPresetCombo = JComboBox(EqPresets.ALL.map { it.name }.toTypedArray())
    private val specCheck = JCheckBox("スペクトラム", Prefs.spectrumEnabled)
    private val outputCombo = JComboBox<String>()

    private val nowTitle = JLabel("再生していません")
    private val nowSub = JLabel("検索またはローカルファイルを開いて再生")
    private val timeLabel = JLabel("0:00 / 0:00")
    private val prevBtn = iconButton(Ic.PREV, 20)
    private val playBtn = iconButton(Ic.PLAY, 24)
    private val nextBtn = iconButton(Ic.NEXT, 20)
    private val shuffleBtn = iconButton(Ic.SHUFFLE, 18)
    private val repeatBtn = iconButton(Ic.REPEAT, 18)
    private val volumeSlider = JSlider(0, 100, 100)
    private val seekBar = SeekBarCanvas()
    private val spectrumBar = SpectrumPlayerPanel()

    private val topPanel = JPanel(BorderLayout(10, 6))
    private val rightPanel = JPanel(BorderLayout(0, 8))
    private val dspPanel = JPanel()
    private val splitPane = JSplitPane(JSplitPane.HORIZONTAL_SPLIT)

    private var syncingUi = false
    private val uiTimer = Timer(16) { tickUi() } // ~60fps for smooth spectrum & seekbar

    init {
        defaultCloseOperation = DISPOSE_ON_CLOSE
        minimumSize = Dimension(880, 560)
        setSize(1120, 700)
        setLocationRelativeTo(null)

        buildLayout()
        wireActions()
        applyTheme()
        refreshOutputList()
        updateFfmpegStatus()

        DesktopPlayer.addListener(this)
        if (Prefs.spectrumEnabled) SpectrumTap.activeReaders++
        addWindowListener(object : WindowAdapter() {
            override fun windowClosing(e: WindowEvent?) {
                uiTimer.stop()
                if (Prefs.spectrumEnabled) SpectrumTap.activeReaders = (SpectrumTap.activeReaders - 1).coerceAtLeast(0)
                DesktopPlayer.removeListener(this@SonivaDesktopWindow)
                DesktopPlayer.stop()
                DesktopBootstrap.flushPrefs()
            }
        })
        uiTimer.start()
        loadInitialHome()
    }

    private fun buildScheme(): Scheme = when (Prefs.appTheme) {
        AppTheme.SOLID -> Scheme.solid(Prefs.seedColor, darkMode)
        AppTheme.GRAPHITE -> Scheme.graphite(Prefs.seedColor, darkMode)
        AppTheme.EVERYTHING -> Scheme.everything(darkMode)
        else -> Scheme(Prefs.seedColor, darkMode)
    }

    private fun loginLabel(): String =
        if (Prefs.loggedIn) Prefs.ytName.ifBlank { "ログイン済み" } else "ログイン"

    private fun buildLayout() {
        val root = JPanel(BorderLayout())
        contentPane = root

        // Top toolbar
        topPanel.border = BorderFactory.createEmptyBorder(10, 14, 10, 14)
        val searchBox = JPanel(FlowLayout(FlowLayout.LEFT, 8, 0)).apply { isOpaque = false }
        val brand = JLabel("Soniva").apply { font = DesktopFonts.semiBold(18f) }
        searchField.font = DesktopFonts.regular(13f)
        searchField.toolTipText = "曲・アーティストを検索 (Enter)"
        val searchBtn = pillButton("検索").apply { addActionListener { runSearch() } }
        searchBox.add(brand)
        searchBox.add(sourceCombo)
        searchBox.add(searchField)
        searchBox.add(searchBtn)

        val rightBtns = JPanel(FlowLayout(FlowLayout.RIGHT, 6, 0)).apply { isOpaque = false }
        rightBtns.add(localBtn)
        rightBtns.add(themeBtn)
        rightBtns.add(darkBtn)
        rightBtns.add(loginBtn)

        topPanel.add(searchBox, BorderLayout.WEST)
        topPanel.add(rightBtns, BorderLayout.EAST)
        root.add(topPanel, BorderLayout.NORTH)

        // Track list (left/center)
        trackList.selectionMode = ListSelectionModel.SINGLE_SELECTION
        trackList.fixedCellHeight = 52
        trackList.cellRenderer = TrackCellRenderer()
        val listScroll = JScrollPane(trackList).apply { border = BorderFactory.createEmptyBorder() }

        // Right panel: DSP controls + Lyrics
        rightPanel.border = BorderFactory.createEmptyBorder(10, 12, 10, 12)
        dspPanel.layout = java.awt.GridLayout(0, 2, 8, 6)
        dspPanel.isOpaque = false
        dseeModeCombo.selectedIndex = Prefs.dseeMode.coerceIn(0, 2)
        eqPresetCombo.selectedIndex = Prefs.eqPreset.coerceIn(0, EqPresets.ALL.lastIndex)
        dspPanel.add(dseeCheck)
        dspPanel.add(dseeModeCombo)
        dspPanel.add(eqCheck)
        dspPanel.add(eqPresetCombo)
        dspPanel.add(specCheck)
        dspPanel.add(bpmLabel)
        dspPanel.add(JLabel("出力デバイス").apply { font = DesktopFonts.regular(12f) })
        dspPanel.add(outputCombo)

        val rightTop = JPanel(BorderLayout(0, 6)).apply {
            isOpaque = false
            add(dspPanel, BorderLayout.NORTH)
            add(ffmpegLabel, BorderLayout.SOUTH)
        }
        lyricsArea.isEditable = false
        lyricsArea.lineWrap = true
        lyricsArea.wrapStyleWord = true
        lyricsArea.font = DesktopFonts.regular(13f)
        lyricsArea.border = BorderFactory.createEmptyBorder(8, 8, 8, 8)
        lyricsArea.text = "歌詞は再生時に自動で表示されます。"
        val lyricsScroll = JScrollPane(lyricsArea).apply { border = BorderFactory.createEmptyBorder() }
        rightPanel.add(rightTop, BorderLayout.NORTH)
        rightPanel.add(lyricsScroll, BorderLayout.CENTER)
        rightPanel.add(statusLabel, BorderLayout.SOUTH)

        splitPane.leftComponent = listScroll
        splitPane.rightComponent = rightPanel
        splitPane.resizeWeight = 0.64
        splitPane.dividerSize = 4
        splitPane.border = BorderFactory.createEmptyBorder()
        root.add(splitPane, BorderLayout.CENTER)

        // Bottom Now Playing bar with 60fps real-time Audio Spectrum backdrop
        spectrumBar.layout = BorderLayout(12, 6)
        spectrumBar.border = BorderFactory.createEmptyBorder(10, 16, 12, 16)
        spectrumBar.preferredSize = Dimension(100, 108)

        val infoCol = JPanel(BorderLayout(0, 2)).apply {
            isOpaque = false
            preferredSize = Dimension(280, 48)
            nowTitle.font = DesktopFonts.semiBold(14f)
            nowSub.font = DesktopFonts.regular(12f)
            add(nowTitle, BorderLayout.NORTH)
            add(nowSub, BorderLayout.CENTER)
        }

        val ctrlRow = JPanel(FlowLayout(FlowLayout.CENTER, 10, 0)).apply {
            isOpaque = false
            add(shuffleBtn)
            add(prevBtn)
            add(playBtn)
            add(nextBtn)
            add(repeatBtn)
        }

        val volRow = JPanel(FlowLayout(FlowLayout.RIGHT, 8, 6)).apply {
            isOpaque = false
            preferredSize = Dimension(220, 48)
            timeLabel.font = DesktopFonts.mono(11.5f)
            volumeSlider.preferredSize = Dimension(96, 22)
            volumeSlider.isOpaque = false
            add(timeLabel)
            add(volumeSlider)
        }

        val midRow = JPanel(BorderLayout()).apply {
            isOpaque = false
            add(infoCol, BorderLayout.WEST)
            add(ctrlRow, BorderLayout.CENTER)
            add(volRow, BorderLayout.EAST)
        }

        spectrumBar.add(seekBar, BorderLayout.NORTH)
        spectrumBar.add(midRow, BorderLayout.CENTER)
        root.add(spectrumBar, BorderLayout.SOUTH)
    }

    private fun wireActions() {
        searchField.addActionListener { runSearch() }
        trackList.addMouseListener(object : MouseAdapter() {
            override fun mouseClicked(e: MouseEvent) {
                if (e.clickCount == 2) playSelectedTrack()
            }
        })
        prevBtn.addActionListener { DesktopPlayer.previous() }
        playBtn.addActionListener {
            if (DesktopPlayer.current == null && trackModel.size > 0) playSelectedTrack()
            else DesktopPlayer.toggle()
        }
        nextBtn.addActionListener { DesktopPlayer.next() }
        shuffleBtn.addActionListener { DesktopPlayer.toggleShuffle() }
        repeatBtn.addActionListener { DesktopPlayer.cycleRepeat() }
        volumeSlider.addChangeListener {
            DesktopPlayer.setVolume(volumeSlider.value / 100f)
        }

        dseeCheck.addActionListener {
            if (syncingUi) return@addActionListener
            Prefs.dseeEnabled = dseeCheck.isSelected
            DesktopPlayer.refreshAudioEffects()
        }
        dseeModeCombo.addActionListener {
            if (syncingUi) return@addActionListener
            Prefs.dseeMode = dseeModeCombo.selectedIndex
            DesktopPlayer.refreshAudioEffects()
        }
        eqCheck.addActionListener {
            if (syncingUi) return@addActionListener
            Prefs.eqEnabled = eqCheck.isSelected
            DesktopPlayer.refreshAudioEffects()
        }
        eqPresetCombo.addActionListener {
            if (syncingUi) return@addActionListener
            Prefs.eqPreset = eqPresetCombo.selectedIndex
            DesktopPlayer.refreshAudioEffects()
        }
        specCheck.addActionListener {
            if (syncingUi) return@addActionListener
            val on = specCheck.isSelected
            if (on && !Prefs.spectrumEnabled) SpectrumTap.activeReaders++
            else if (!on && Prefs.spectrumEnabled) SpectrumTap.activeReaders = (SpectrumTap.activeReaders - 1).coerceAtLeast(0)
            Prefs.spectrumEnabled = on
            spectrumBar.repaint()
        }
        outputCombo.addActionListener {
            if (syncingUi) return@addActionListener
            val idx = outputCombo.selectedIndex
            DesktopPlayer.setOutputDevice(if (idx <= 0) null else outputCombo.selectedItem as? String)
        }

        themeBtn.addActionListener {
            val nextIdx = (AppTheme.pickerIndex(Prefs.appTheme) + 1) % AppTheme.PICKER_ORDER.size
            Prefs.appTheme = AppTheme.fromPickerIndex(nextIdx)
            themeBtn.text = AppTheme.label(Prefs.appTheme)
            applyTheme()
        }
        darkBtn.addActionListener {
            darkMode = !darkMode
            Prefs.themeMode = if (darkMode) 2 else 1
            darkBtn.text = if (darkMode) "Dark" else "Light"
            applyTheme()
        }
        localBtn.addActionListener { openLocalPicker() }
        loginBtn.addActionListener { showLoginDialog() }
    }

    private fun refreshOutputList() {
        syncingUi = true
        outputCombo.removeAllItems()
        outputCombo.addItem("システム既定")
        DesktopAudioOutputs.listOutputNames().forEach { outputCombo.addItem(it) }
        syncingUi = false
    }

    private fun updateFfmpegStatus() {
        val ff = FfmpegLocator.find()
        ffmpegLabel.font = DesktopFonts.mono(11f)
        ffmpegLabel.text = if (ff != null) "FFmpeg: 検出済み" else "FFmpeg: 未検出 (WAV/AIFF のみ再生可)"
    }

    private fun loadInitialHome() {
        statusLabel.text = "ホームを取得中…"
        SonivaRuntime.bg({
            val songs = ArrayList<Song>()
            try {
                YTM.home().shelves.forEach { shelf -> shelf.items.filterIsInstance<Song>().forEach { songs.add(it) } }
            } catch (_: Throwable) { }
            songs.distinctBy { it.videoId }.take(60)
        }) { r ->
            val list = r.getOrNull().orEmpty()
            if (list.isNotEmpty()) {
                setTracks(list)
                statusLabel.text = "ホーム: ${list.size} 曲"
            } else {
                statusLabel.text = "検索するかローカル音源を開いて再生してください"
            }
        }
    }

    private fun runSearch() {
        val q = searchField.text.trim()
        if (q.isEmpty()) return
        val mode = sourceCombo.selectedIndex
        statusLabel.text = "「$q」を検索中…"
        SonivaRuntime.bg({
            val out = ArrayList<Song>()
            if (mode == 0 || mode == 1) {
                try { out.addAll(YTM.search(q, null).items.filterIsInstance<Song>()) } catch (_: Throwable) { }
            }
            if (mode == 0 || mode == 2) {
                try { out.addAll(SoundCloud.searchTracks(q)) } catch (_: Throwable) { }
            }
            out.distinctBy { it.videoId }
        }) { r ->
            val list = r.getOrNull().orEmpty()
            setTracks(list)
            statusLabel.text = if (list.isEmpty()) "見つかりませんでした" else "検索結果: ${list.size} 曲"
        }
    }

    private fun openLocalPicker() {
        val fc = JFileChooser().apply {
            fileSelectionMode = JFileChooser.FILES_AND_DIRECTORIES
            dialogTitle = "音声ファイルまたはフォルダを選択"
        }
        if (fc.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) return
        val target = fc.selectedFile ?: return
        val songs = if (target.isDirectory) DesktopPlayer.scanLocalDirectory(target) else listOf(DesktopPlayer.registerLocalFile(target))
        if (songs.isEmpty()) {
            statusLabel.text = "対応音声ファイルが見つかりませんでした"
            return
        }
        setTracks(songs)
        DesktopPlayer.playQueue(songs, 0, target.name)
        statusLabel.text = "ローカル: ${songs.size} 曲"
    }

    private fun setTracks(songs: List<Song>) {
        trackModel.clear()
        songs.forEach { trackModel.addElement(it) }
    }

    private fun playSelectedTrack() {
        val idx = trackList.selectedIndex.coerceAtLeast(0)
        if (idx !in 0 until trackModel.size) return
        val songs = (0 until trackModel.size).map { trackModel.getElementAt(it) }
        DesktopPlayer.playQueue(songs, idx, "デスクトップ")
    }

    private fun showLoginDialog() {
        val dlg = JDialog(this, "アカウント連携", true)
        dlg.layout = BorderLayout(10, 10)
        val panel = JPanel(java.awt.GridLayout(0, 1, 8, 8)).apply { border = BorderFactory.createEmptyBorder(14, 16, 14, 16) }
        val status = JLabel(if (Prefs.loggedIn) "YTM: ${Prefs.ytName} (${Prefs.ytHandle})" else "YouTube Music: 未ログイン")
        panel.add(status)

        var handle: DesktopLogin.CancelHandle? = null
        val browserBtn = JButton("標準ブラウザで Google ログイン (TvAuth)").apply {
            addActionListener {
                status.text = "認証コードを取得中…"
                isEnabled = false
                handle = DesktopLogin.startGoogleBrowserLogin(
                    onCodeReady = { code, _ ->
                        status.text = "コード $code をコピー済み — ブラウザで承認してください…"
                    },
                    onComplete = { res ->
                        isEnabled = true
                        res.onSuccess { name ->
                            status.text = "ログイン完了: $name"
                            loginBtn.text = loginLabel()
                            DesktopBootstrap.flushPrefs()
                            loadInitialHome()
                        }.onFailure { err ->
                            status.text = "失敗: ${err.message}"
                        }
                    },
                )
            }
        }
        val cookieBtn = JButton("YTM Cookie を貼り付け").apply {
            addActionListener {
                val c = JOptionPane.showInputDialog(dlg, "music.youtube.com の Cookie を貼り付け:") ?: return@addActionListener
                Accounts.applyCookie(c) { r ->
                    r.onSuccess { name ->
                        status.text = "Cookie ログイン完了: $name"
                        loginBtn.text = loginLabel()
                        DesktopBootstrap.flushPrefs()
                        loadInitialHome()
                    }.onFailure { status.text = "エラー: ${it.message}" }
                }
            }
        }
        val scBtn = JButton("SoundCloud OAuth トークンを貼り付け").apply {
            addActionListener {
                val t = JOptionPane.showInputDialog(dlg, "SoundCloud oauth_token:") ?: return@addActionListener
                Accounts.applySoundCloudToken(t) { r ->
                    r.onSuccess { name -> status.text = "SoundCloud 連携: $name"; DesktopBootstrap.flushPrefs() }
                        .onFailure { status.text = "エラー: ${it.message}" }
                }
            }
        }
        val dcBtn = JButton("Discord トークンを貼り付け (Gateway RPC)").apply {
            addActionListener {
                val t = JOptionPane.showInputDialog(dlg, "Discord トークン:") ?: return@addActionListener
                Accounts.applyDiscordToken(t) { r ->
                    r.onSuccess { name -> status.text = "Discord 連携: $name"; DesktopBootstrap.flushPrefs() }
                        .onFailure { status.text = "エラー: ${it.message}" }
                }
            }
        }
        panel.add(browserBtn); panel.add(cookieBtn); panel.add(scBtn); panel.add(dcBtn)
        dlg.add(panel, BorderLayout.CENTER)
        dlg.addWindowListener(object : WindowAdapter() {
            override fun windowClosing(e: WindowEvent?) { handle?.cancel() }
        })
        dlg.pack()
        dlg.setLocationRelativeTo(this)
        dlg.isVisible = true
    }

    override fun onPlayerState() {
        val song = DesktopPlayer.current
        nowTitle.text = song?.title ?: "再生していません"
        nowSub.text = when {
            DesktopPlayer.state == PState.ERROR -> "エラー: ${DesktopPlayer.error ?: "再生失敗"}"
            DesktopPlayer.state == PState.LOADING -> "読み込み中… (${(DesktopPlayer.bufferedFraction * 100).roundToInt()}%)"
            song != null -> song.artistText.ifBlank { TrackSource.playerChipLabel(song) }
            else -> "検索またはローカルファイルを開いて再生"
        }
        playBtn.icon = VectorIcon(if (DesktopPlayer.isPlaying) Ic.PAUSE else Ic.PLAY, 24, scheme.onPrimary.toAwtColor())
        val bpm = DesktopPlayer.currentBpm
        bpmLabel.text = if (bpm != null) "BPM: ${bpm.bpmAt(DesktopPlayer.position).roundToInt()} (${bpm.source.label})" else "BPM: —"
        updateLyricsView()
        repaint()
    }

    private var lastLyricsRef: Any? = null
    private fun updateLyricsView() {
        val lyr = DesktopPlayer.currentLyrics
        if (lyr === lastLyricsRef) return
        lastLyricsRef = lyr
        lyricsArea.text = when {
            lyr == null -> "歌詞なし"
            lyr.isSynced -> lyr.lines.joinToString("\n") { "[${fmtTime(it.startMs)}] ${it.text}" }
            lyr.plainText.isNotBlank() -> lyr.plainText
            else -> "歌詞なし"
        }
        lyricsArea.caretPosition = 0
    }

    private fun tickUi() {
        val pos = DesktopPlayer.position
        val dur = DesktopPlayer.duration
        timeLabel.text = "${fmtTime(pos)} / ${fmtTime(dur)}"
        seekBar.updateProgress(pos, dur, DesktopPlayer.bufferedFraction)
        if (Prefs.spectrumEnabled) {
            spectrumBar.stepSpectrum()
        }
    }

    private fun applyTheme() {
        scheme = buildScheme()
        val surf = scheme.surface.toAwtColor()
        val surfCont = scheme.surfaceContainer.toAwtColor()
        val surfHigh = scheme.surfaceContainerHigh.toAwtColor()
        val onSurf = scheme.onSurface.toAwtColor()
        val onVar = scheme.onSurfaceVariant.toAwtColor()
        val prim = scheme.primary.toAwtColor()
        val onPrim = scheme.onPrimary.toAwtColor()

        contentPane.background = surf
        topPanel.background = surfCont
        rightPanel.background = surfCont
        trackList.background = surf
        trackList.foreground = onSurf
        lyricsArea.background = surfHigh
        lyricsArea.foreground = onSurf
        searchField.background = surfHigh
        searchField.foreground = onSurf
        searchField.caretColor = onSurf
        nowTitle.foreground = onSurf
        nowSub.foreground = onVar
        timeLabel.foreground = onVar
        statusLabel.foreground = onVar
        bpmLabel.foreground = prim
        ffmpegLabel.foreground = onVar

        listOf(dseeCheck, eqCheck, specCheck).forEach {
            it.isOpaque = false
            it.foreground = onSurf
            it.font = DesktopFonts.regular(12.5f)
        }
        listOf(themeBtn, darkBtn, loginBtn, localBtn).forEach { b ->
            b.background = surfHigh
            b.foreground = onSurf
        }
        playBtn.background = prim
        playBtn.foreground = onPrim
        playBtn.icon = VectorIcon(if (DesktopPlayer.isPlaying) Ic.PAUSE else Ic.PLAY, 24, onPrim)
        listOf(prevBtn, nextBtn, shuffleBtn, repeatBtn).forEach { b ->
            b.background = surfCont
            (b.icon as? VectorIcon)?.setColor(onSurf)
        }
        spectrumBar.background = surfCont
        repaint()
    }

    private fun pillButton(label: String) = JButton(label).apply {
        font = DesktopFonts.semiBold(12f)
        isFocusPainted = false
        cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
    }

    private fun iconButton(path: String, size: Int) = JButton(VectorIcon(path, size, Color.WHITE)).apply {
        isFocusPainted = false
        isBorderPainted = false
        preferredSize = Dimension(size + 18, size + 14)
        cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
    }

    private inner class TrackCellRenderer : DefaultListCellRenderer() {
        override fun getListCellRendererComponent(
            list: JList<*>?, value: Any?, index: Int, isSelected: Boolean, cellHasFocus: Boolean,
        ): java.awt.Component {
            val s = value as? Song
            val chip = if (s != null) TrackSource.listChipLabel(s) else ""
            val dur = if (s != null && s.durationSec > 0) fmtTime(s.durationSec * 1000L) else ""
            val isCur = s != null && DesktopPlayer.current?.videoId == s.videoId
            val label = super.getListCellRendererComponent(list, "", index, isSelected, cellHasFocus) as JLabel
            label.border = BorderFactory.createEmptyBorder(6, 14, 6, 14)
            label.font = if (isCur) DesktopFonts.semiBold(13f) else DesktopFonts.regular(13f)
            label.text = if (s != null) "[$chip]  ${s.title}  —  ${s.artistText}   $dur" else ""
            label.background = when {
                isSelected -> scheme.primaryContainer.toAwtColor()
                isCur -> ColorMath.blend(scheme.surface, scheme.primaryContainer, 0.35f).toAwtColor()
                else -> scheme.surface.toAwtColor()
            }
            label.foreground = when {
                isSelected -> scheme.onPrimaryContainer.toAwtColor()
                isCur -> scheme.primary.toAwtColor()
                else -> scheme.onSurface.toAwtColor()
            }
            return label
        }
    }

    private inner class SeekBarCanvas : JComponent() {
        private var posMs = 0L
        private var durMs = 0L
        private var bufFrac = 0f

        init {
            preferredSize = Dimension(100, 14)
            cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
            addMouseListener(object : MouseAdapter() {
                override fun mousePressed(e: MouseEvent) {
                    if (durMs <= 0L || width <= 0) return
                    val f = (e.x.toFloat() / width).coerceIn(0f, 1f)
                    DesktopPlayer.seekTo((durMs * f).toLong())
                }
            })
        }

        fun updateProgress(pos: Long, dur: Long, buf: Float) {
            if (pos != posMs || dur != durMs || buf != bufFrac) {
                posMs = pos; durMs = dur; bufFrac = buf
                repaint()
            }
        }

        override fun paintComponent(g: Graphics) {
            val g2 = g.create() as Graphics2D
            try {
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
                val cy = height / 2
                val trackH = 4
                g2.color = scheme.surfaceContainerHighest.toAwtColor()
                g2.fillRoundRect(0, cy - trackH / 2, width, trackH, trackH, trackH)
                val bw = (width * bufFrac.coerceIn(0f, 1f)).roundToInt()
                if (bw > 0) {
                    g2.color = ColorMath.withAlpha(scheme.primary, 0.30f).toAwtColor()
                    g2.fillRoundRect(0, cy - trackH / 2, bw, trackH, trackH, trackH)
                }
                val frac = if (durMs > 0L) (posMs.toFloat() / durMs).coerceIn(0f, 1f) else 0f
                val pw = (width * frac).roundToInt()
                g2.color = scheme.primary.toAwtColor()
                g2.fillRoundRect(0, cy - trackH / 2, pw, trackH, trackH, trackH)
                g2.fillOval((pw - 5).coerceIn(0, (width - 10).coerceAtLeast(0)), cy - 5, 10, 10)
            } finally {
                g2.dispose()
            }
        }
    }

    private inner class SpectrumPlayerPanel : JPanel() {
        private val pcm = FloatArray(SpectrumMath.FFT_SIZE)
        private val re = FloatArray(SpectrumMath.FFT_SIZE)
        private val im = FloatArray(SpectrumMath.FFT_SIZE)
        private val logBands = FloatArray(SpectrumParams.DEFAULT_BARS)
        private val target = FloatArray(SpectrumParams.DEFAULT_BARS)
        private val smooth = FloatArray(SpectrumParams.DEFAULT_BARS)
        private var lastTickNs = System.nanoTime()

        fun stepSpectrum() {
            val now = System.nanoTime()
            val dt = ((now - lastTickNs) / 1e9f).coerceIn(0.004f, 0.08f)
            lastTickNs = now
            val sr = SpectrumTap.readSpeakerWindow(pcm, SpectrumMath.FFT_SIZE)
            if (sr > 0 && DesktopPlayer.isPlaying) {
                SpectrumMath.fftLogBands(pcm, sr, re, im, logBands, logBands.size)
                SpectrumMath.arrangeLayout(logBands, Prefs.spectrumLayout, target, target.size)
            } else {
                target.fill(0f)
            }
            SpectrumMath.smoothStep(smooth, target, dt, Prefs.spectrumSmoothPct, smooth.size)
            repaint()
        }

        override fun paintComponent(g: Graphics) {
            super.paintComponent(g)
            if (!Prefs.spectrumEnabled) return
            val g2 = g.create() as Graphics2D
            try {
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
                val n = smooth.size
                val pitch = width.toFloat() / n
                val barW = (pitch * SpectrumParams.barWidthRatio(Prefs.spectrumGap)).coerceAtLeast(2f)
                val maxH = height * SpectrumParams.heightScale(Prefs.spectrumHeight) * 0.85f
                val alpha = SpectrumParams.opacityScale(Prefs.spectrumOpacity)
                val topCol = ColorMath.withAlpha(scheme.primary, alpha).toAwtColor()
                val botCol = ColorMath.withAlpha(scheme.primary, alpha * 0.15f).toAwtColor()
                g2.paint = GradientPaint(0f, height - maxH, topCol, 0f, height.toFloat(), botCol)
                for (i in 0 until n) {
                    val h = (smooth[i] * maxH).coerceAtLeast(0f)
                    if (h < 1f) continue
                    val x = (i * pitch + (pitch - barW) * 0.5f).roundToInt()
                    val y = (height - h).roundToInt()
                    g2.fillRoundRect(x, y, barW.roundToInt().coerceAtLeast(2), h.roundToInt() + 2, 4, 4)
                }
            } finally {
                g2.dispose()
            }
        }
    }

    private fun fmtTime(ms: Long): String {
        val totalSec = (ms / 1000L).coerceAtLeast(0L)
        return "%d:%02d".format(totalSec / 60L, totalSec % 60L)
    }

    companion object {
        fun launch() {
            try { UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName()) } catch (_: Throwable) { }
            javax.swing.SwingUtilities.invokeLater {
                SonivaDesktopWindow().isVisible = true
            }
        }
    }
}
