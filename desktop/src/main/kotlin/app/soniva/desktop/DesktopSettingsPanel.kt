package app.soniva.desktop

import app.soniva.AppTheme
import app.soniva.PlayerTheme
import app.soniva.Prefs
import app.soniva.ServicePolicy
import app.soniva.SonivaRuntime
import app.soniva.SpectrumLayout
import app.soniva.TabBarStyle
import app.soniva.WaveformPos
import app.soniva.auth.AccountService
import app.soniva.auth.Accounts
import app.soniva.discord.DiscordRpc
import app.soniva.net.GitHubUpdater
import app.soniva.player.Player
import app.soniva.ui.ColorMath
import app.soniva.ui.Ic
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Component
import java.awt.Cursor
import java.awt.Dialog
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.GridLayout
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.awt.geom.Ellipse2D
import java.io.File
import javax.swing.BorderFactory
import javax.swing.Box
import javax.swing.BoxLayout
import javax.swing.JComboBox
import javax.swing.JComponent
import javax.swing.JDialog
import javax.swing.JLabel
import javax.swing.JOptionPane
import javax.swing.JPanel
import javax.swing.Timer

/**
 * Full categorized Desktop Settings studio porting Android Soniva's SettingsScreen:
 *  0: アカウント連携 (Multi-account + YouTube Brand Channel switcher + TvAuth Browser/QR + Cookie/SC/Discord tokens)
 *  1: 外観・テーマ (4 App themes, Dark/Light/System, Seeds, Dynamic Seed, Blur, Floating Tab, 4x4 Player Themes)
 *  2: 音質・イコライザー (DSEE + 10-band EQ + Custom Presets + Audio Output + ReplayGain + Outro Skip + FFmpeg)
 *  3: 再生・スペクトラム (Spectrum params, Seek Waveform, Service Mode, Local Library, Home Layout Editor)
 *  4: Discord RPC (Local tokenless IPC + Gateway RPC status, live preview & display toggles)
 *  5: Soniva について & 更新 (Interactive Scallop Logo -> SUPERNOVA Easter Egg + FORM 1.0 GitHub Releases Updater)
 */
class DesktopSettingsPanel(
    private val nav: DesktopNavigator,
    initialCategory: Int = 0,
    private val onNavStyleChanged: () -> Unit,
) : JPanel(BorderLayout()) {
    companion object {
        const val APP_VERSION = "00.01.000-beta.1"
    }

    private var activeCat = initialCategory.coerceIn(0, 5)
    private val rail = JPanel().apply {
        layout = BoxLayout(this, BoxLayout.Y_AXIS)
        isOpaque = false
        border = BorderFactory.createEmptyBorder(14, 14, 14, 10)
        preferredSize = Dimension(214, 400)
    }
    private val detail = JPanel().apply {
        layout = BoxLayout(this, BoxLayout.Y_AXIS)
        isOpaque = false
        border = BorderFactory.createEmptyBorder(16, 18, 32, 24)
    }

    private val categories = listOf(
        Triple(0, "アカウント連携", Ic.ACCOUNT),
        Triple(1, "外観・テーマ", Ic.PALETTE),
        Triple(2, "音質・イコライザー", Ic.EQUALIZER),
        Triple(3, "再生・スペクトラム", Ic.WAVEFORM),
        Triple(4, "Discord RPC", Ic.DISCORD),
        Triple(5, "Soniva について", Ic.INFO),
    )

    init {
        isOpaque = false
        val topBar = JPanel(BorderLayout()).apply {
            isOpaque = false
            border = BorderFactory.createEmptyBorder(10, 14, 6, 16)
            val left = JPanel(FlowLayout(FlowLayout.LEFT, 8, 0)).apply {
                isOpaque = false
                add(SonivaIconButton(Ic.BACK, 38, 20) { nav.goBack() })
                add(JLabel("設定").apply {
                    font = DesktopFonts.themed(18f, bold = true, textSample = "設定")
                    foreground = DesktopTheme.scheme.onSurface.toAwtColor()
                })
            }
            add(left, BorderLayout.WEST)
        }
        add(topBar, BorderLayout.NORTH)
        add(rail, BorderLayout.WEST)
        add(SonivaScrollPane(detail), BorderLayout.CENTER)
        renderAll()
    }

    fun selectCategory(cat: Int) {
        activeCat = cat.coerceIn(0, 5)
        renderAll()
    }

    fun renderAll() {
        rebuildRail()
        rebuildDetail()
    }

    private fun rebuildRail() {
        rail.removeAll()
        categories.forEach { (id, label, icon) ->
            val sel = id == activeCat
            val btn = SonivaButton(label, if (sel) SonivaBtnStyle.TONAL else SonivaBtnStyle.TEXT, icon, compact = false) {
                activeCat = id
                renderAll()
            }.apply {
                alignmentX = Component.LEFT_ALIGNMENT
                maximumSize = Dimension(196, 42)
                preferredSize = Dimension(196, 42)
            }
            rail.add(btn)
            rail.add(Box.createVerticalStrut(4))
        }
        rail.revalidate(); rail.repaint()
    }

    private fun rebuildDetail() {
        detail.removeAll()
        when (activeCat) {
            0 -> buildAccountsSection()
            1 -> buildAppearanceSection()
            2 -> buildAudioSection()
            3 -> buildPlaybackSpectrumSection()
            4 -> buildDiscordSection()
            5 -> buildAboutUpdateSection()
        }
        detail.revalidate(); detail.repaint()
    }

    private fun sectionHeader(title: String) {
        detail.add(JLabel(title).apply {
            font = DesktopFonts.themed(20f, bold = true, textSample = title)
            foreground = DesktopTheme.scheme.onSurface.toAwtColor()
            alignmentX = Component.LEFT_ALIGNMENT
            border = BorderFactory.createEmptyBorder(0, 2, 12, 0)
        })
    }

    private fun toggleRow(title: String, sub: String, value: Boolean, onChange: (Boolean) -> Unit): JComponent {
        val s = DesktopTheme.scheme
        return SonivaCardPanel(elevated = false).apply {
            layout = BorderLayout(12, 0)
            border = BorderFactory.createEmptyBorder(11, 14, 11, 14)
            alignmentX = Component.LEFT_ALIGNMENT
            maximumSize = Dimension(Int.MAX_VALUE, 68)
            val txt = JPanel().apply {
                layout = BoxLayout(this, BoxLayout.Y_AXIS); isOpaque = false
                add(JLabel(title).apply {
                    font = DesktopFonts.themed(14f, bold = true, textSample = title)
                    foreground = s.onSurface.toAwtColor()
                })
                if (sub.isNotBlank()) {
                    add(JLabel(sub).apply {
                        font = DesktopFonts.themed(12f, textSample = sub)
                        foreground = s.onSurfaceVariant.toAwtColor()
                    })
                }
            }
            add(txt, BorderLayout.CENTER)
            add(SonivaSwitch(value, onChange), BorderLayout.EAST)
        }
    }

    private fun sliderRow(title: String, value: Int, minVal: Int, maxVal: Int, step: Int, suffix: String, onChange: (Int) -> Unit): JComponent {
        val s = DesktopTheme.scheme
        val valLbl = JLabel("$value$suffix").apply {
            font = DesktopFonts.mono(12f); foreground = s.primary.toAwtColor()
        }
        return SonivaCardPanel(elevated = false).apply {
            layout = BorderLayout(12, 0)
            border = BorderFactory.createEmptyBorder(10, 14, 10, 14)
            alignmentX = Component.LEFT_ALIGNMENT
            maximumSize = Dimension(Int.MAX_VALUE, 54)
            add(JLabel(title).apply {
                font = DesktopFonts.themed(13.5f, bold = true, textSample = title)
                foreground = s.onSurface.toAwtColor()
            }, BorderLayout.WEST)
            val right = JPanel(FlowLayout(FlowLayout.RIGHT, 10, 0)).apply {
                isOpaque = false
                add(valLbl)
                add(SonivaSlider(value, minVal, maxVal, step) { v ->
                    valLbl.text = "$v$suffix"
                    onChange(v)
                })
            }
            add(right, BorderLayout.EAST)
        }
    }

    // ------------------------------------------------------------------ 0: Accounts
    private fun buildAccountsSection() {
        sectionHeader("アカウント連携")
        val s = DesktopTheme.scheme

        // Action bar to add accounts
        val addCard = SonivaCardPanel(largeRadius = true, elevated = true).apply {
            layout = FlowLayout(FlowLayout.LEFT, 8, 8)
            border = BorderFactory.createEmptyBorder(8, 12, 8, 12)
            alignmentX = Component.LEFT_ALIGNMENT
            maximumSize = Dimension(Int.MAX_VALUE, 64)
            add(SonivaButton("Google / YouTube (ブラウザ & QR)", SonivaBtnStyle.FILLED, Ic.GOOGLE_G, compact = true) { showGoogleTvAuthDialog() })
            add(SonivaButton("YTM Cookie 貼付", SonivaBtnStyle.TONAL, Ic.PASTE, compact = true) { promptCookieLogin() })
            add(SonivaButton("SoundCloud 連携", SonivaBtnStyle.TONAL, Ic.CLOUD, compact = true) { promptSoundCloudToken() })
        }
        detail.add(addCard)
        detail.add(Box.createVerticalStrut(12))

        // Active YouTube Brand Channel switcher
        if (Prefs.loggedIn) {
            val chCard = SonivaCardPanel(elevated = true).apply {
                layout = BorderLayout(10, 0)
                border = BorderFactory.createEmptyBorder(10, 14, 10, 14)
                alignmentX = Component.LEFT_ALIGNMENT
                maximumSize = Dimension(Int.MAX_VALUE, 64)
                val info = JPanel().apply {
                    layout = BoxLayout(this, BoxLayout.Y_AXIS); isOpaque = false
                    add(JLabel("現在の YouTube Music: ${Prefs.ytName.ifBlank { "ログイン済み" }}").apply {
                        font = DesktopFonts.themed(14f, bold = true, textSample = Prefs.ytName)
                        foreground = s.onSurface.toAwtColor()
                    })
                    add(JLabel(listOf(Prefs.ytHandle, Prefs.ytEmail).filter { it.isNotBlank() }.joinToString(" • ")).apply {
                        font = DesktopFonts.themed(12f, textSample = Prefs.ytHandle)
                        foreground = s.onSurfaceVariant.toAwtColor()
                    })
                }
                val btns = JPanel(FlowLayout(FlowLayout.RIGHT, 6, 4)).apply {
                    isOpaque = false
                    add(SonivaButton("ブランドチャンネル切替", SonivaBtnStyle.TONAL, Ic.SWAP, compact = true) { switchBrandChannel() })
                    add(SonivaButton("ログアウト", SonivaBtnStyle.OUTLINED, Ic.LOGOUT, compact = true) {
                        Accounts.signOutGoogle()
                        DesktopBootstrap.flushPrefs()
                        nav.refreshAllTabs()
                        rebuildDetail()
                    })
                }
                add(info, BorderLayout.CENTER)
                add(btns, BorderLayout.EAST)
            }
            detail.add(chCard)
            detail.add(Box.createVerticalStrut(10))
        }

        // Unified saved accounts list (YTM + SoundCloud)
        val unified = Accounts.unifiedAccounts()
        if (unified.isNotEmpty()) {
            detail.add(JLabel("保存済みアカウント (${unified.size})").apply {
                font = DesktopFonts.themed(14.5f, bold = true, textSample = "保存済み")
                foreground = s.onSurface.toAwtColor()
                alignmentX = Component.LEFT_ALIGNMENT
                border = BorderFactory.createEmptyBorder(4, 2, 8, 0)
            })
            unified.forEach { acc ->
                val row = SonivaCardPanel(elevated = acc.active).apply {
                    layout = BorderLayout(12, 0)
                    border = BorderFactory.createEmptyBorder(8, 12, 8, 12)
                    alignmentX = Component.LEFT_ALIGNMENT
                    maximumSize = Dimension(Int.MAX_VALUE, 64)
                    add(SonivaArtBox(42, circle = true, placeholderIcon = Ic.ACCOUNT).apply { load(acc.photo, 96) }, BorderLayout.WEST)
                    val meta = JPanel().apply {
                        layout = BoxLayout(this, BoxLayout.Y_AXIS); isOpaque = false
                        add(JLabel("[${acc.service.chip}] ${acc.name}" + if (acc.active) " (使用中)" else "").apply {
                            font = DesktopFonts.themed(13.5f, bold = acc.active, textSample = acc.name)
                            foreground = (if (acc.active) s.primary else s.onSurface).toAwtColor()
                        })
                        if (acc.subtitle.isNotBlank()) {
                            add(JLabel(acc.subtitle).apply {
                                font = DesktopFonts.themed(11.5f, textSample = acc.subtitle)
                                foreground = s.onSurfaceVariant.toAwtColor()
                            })
                        }
                    }
                    val acts = JPanel(FlowLayout(FlowLayout.RIGHT, 6, 4)).apply {
                        isOpaque = false
                        if (!acc.active) {
                            add(SonivaButton("切替", SonivaBtnStyle.TONAL, compact = true) {
                                if (acc.service == AccountService.YT && acc.yt != null) Accounts.switchTo(acc.yt!!)
                                else if (acc.service == AccountService.SC && acc.sc != null) Accounts.switchToSc(acc.sc!!)
                                DesktopBootstrap.flushPrefs()
                                nav.refreshAllTabs()
                                rebuildDetail()
                            })
                        }
                        add(SonivaIconButton(Ic.DELETE, 30, 16) {
                            if (acc.service == AccountService.YT) Accounts.removeSaved(acc.id)
                            else Accounts.removeSavedSc(acc.id)
                            DesktopBootstrap.flushPrefs()
                            rebuildDetail()
                        })
                    }
                    add(meta, BorderLayout.CENTER)
                    add(acts, BorderLayout.EAST)
                }
                detail.add(row)
                detail.add(Box.createVerticalStrut(6))
            }
        }
    }

    private fun showGoogleTvAuthDialog() {
        val dlg = JDialog(nav.ownerWindow(), "Google / YouTube Music ログイン", Dialog.ModalityType.APPLICATION_MODAL)
        dlg.setSize(430, 420)
        dlg.setLocationRelativeTo(nav.ownerWindow())
        val s = DesktopTheme.scheme
        val root = JPanel().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            background = s.surface.toAwtColor()
            border = BorderFactory.createEmptyBorder(18, 20, 18, 20)
        }
        val statusLbl = JLabel("認証コードを取得中…", JLabel.CENTER).apply {
            alignmentX = Component.CENTER_ALIGNMENT
            font = DesktopFonts.themed(14f, bold = true, textSample = "認証")
            foreground = s.onSurface.toAwtColor()
        }
        val codeLbl = JLabel("", JLabel.CENTER).apply {
            alignmentX = Component.CENTER_ALIGNMENT
            font = DesktopFonts.mono(24f)
            foreground = s.primary.toAwtColor()
        }
        val qrPanel = SonivaQrPanel("", 188).apply { alignmentX = Component.CENTER_ALIGNMENT }
        root.add(statusLbl); root.add(Box.createVerticalStrut(8))
        root.add(codeLbl); root.add(Box.createVerticalStrut(10))
        root.add(qrPanel); root.add(Box.createVerticalStrut(12))

        val handle = DesktopLogin.startGoogleBrowserLogin(
            onCodeReady = { userCode, url ->
                codeLbl.text = userCode
                statusLbl.text = "コードをコピー済み — ブラウザまたは QR から承認してください"
                qrPanel.setPayload(url)
            },
            onComplete = { res ->
                res.onSuccess { name ->
                    DesktopBootstrap.flushPrefs()
                    nav.showToast("ログイン完了: $name")
                    nav.refreshAllTabs()
                    rebuildDetail()
                    dlg.dispose()
                }.onFailure { err ->
                    statusLbl.text = "エラー: ${err.message}"
                }
            },
        )
        root.add(SonivaButton("キャンセル", SonivaBtnStyle.OUTLINED, compact = true) { handle.cancel(); dlg.dispose() }.apply {
            alignmentX = Component.CENTER_ALIGNMENT
        })
        dlg.contentPane = root
        dlg.addWindowListener(object : java.awt.event.WindowAdapter() {
            override fun windowClosing(e: java.awt.event.WindowEvent?) { handle.cancel() }
        })
        dlg.isVisible = true
    }

    private fun switchBrandChannel() {
        nav.showToast("ブランドチャンネル一覧を取得中…")
        Accounts.probeActiveChannels { res ->
            res.onFailure { nav.showToast("取得失敗: ${it.message}") }
            res.onSuccess { channels ->
                if (channels.isEmpty()) { nav.showToast("切替可能なチャンネルが見つかりませんでした"); return@onSuccess }
                val labels = channels.map { ch ->
                    "${ch.name}" + if (ch.handle.isNotBlank()) " (${ch.handle})" else ""
                }.toTypedArray()
                val picked = JOptionPane.showInputDialog(
                    nav.ownerWindow(), "使用する YouTube チャンネルを選択:", "ブランドチャンネル切替",
                    JOptionPane.PLAIN_MESSAGE, null, labels, labels[0],
                ) as? String ?: return@onSuccess
                val idx = labels.indexOf(picked)
                if (idx in channels.indices) {
                    val name = Accounts.commitChannelsForActive(channels, channels[idx])
                    DesktopBootstrap.flushPrefs()
                    nav.showToast("チャンネル切替: $name")
                    nav.refreshAllTabs()
                    rebuildDetail()
                }
            }
        }
    }

    private fun promptCookieLogin() {
        val c = JOptionPane.showInputDialog(nav.ownerWindow(), "music.youtube.com の Cookie を貼り付け:")?.trim() ?: return
        Accounts.applyCookie(c) { r ->
            r.onSuccess { name -> DesktopBootstrap.flushPrefs(); nav.showToast("ログイン完了: $name"); nav.refreshAllTabs(); rebuildDetail() }
                .onFailure { nav.showToast("Cookie エラー: ${it.message}") }
        }
    }

    private fun promptSoundCloudToken() {
        val t = JOptionPane.showInputDialog(nav.ownerWindow(), "SoundCloud oauth_token を貼り付け:")?.trim() ?: return
        Accounts.applySoundCloudToken(t) { r ->
            r.onSuccess { name -> DesktopBootstrap.flushPrefs(); nav.showToast("SoundCloud 連携: $name"); nav.refreshAllTabs(); rebuildDetail() }
                .onFailure { nav.showToast("SoundCloud エラー: ${it.message}") }
        }
    }

    private fun promptDiscordAppId() {
        val cur = Prefs.discordAppId
        val input = JOptionPane.showInputDialog(
            nav.ownerWindow(),
            "カスタム Discord Application ID (空欄で Soniva 標準 ID を使用):",
            cur,
        ) ?: return
        Prefs.discordAppId = input.trim()
        DesktopBootstrap.flushPrefs()
        DesktopDiscordIpc.onPlayback(forceRefresh = true)
        nav.showToast(if (Prefs.discordAppId.isEmpty()) "標準 Application ID に戻しました" else "Application ID を更新しました")
        rebuildDetail()
    }

    // ------------------------------------------------------------------ 1: Appearance
    private fun buildAppearanceSection() {
        sectionHeader("外観・テーマ")
        val s = DesktopTheme.scheme

        fun cardRow(label: String, bodyBuilder: (JPanel) -> Unit) {
            val c = SonivaCardPanel(elevated = false).apply {
                layout = BorderLayout(12, 8)
                border = BorderFactory.createEmptyBorder(12, 14, 12, 14)
                alignmentX = Component.LEFT_ALIGNMENT
                maximumSize = Dimension(Int.MAX_VALUE, 90)
                add(JLabel(label).apply {
                    font = DesktopFonts.themed(14f, bold = true, textSample = label)
                    foreground = s.onSurface.toAwtColor()
                }, BorderLayout.NORTH)
                val row = JPanel(FlowLayout(FlowLayout.LEFT, 8, 2)).apply { isOpaque = false }
                bodyBuilder(row)
                add(row, BorderLayout.CENTER)
            }
            detail.add(c)
            detail.add(Box.createVerticalStrut(8))
        }

        cardRow("アプリ全体のテーマ") { row ->
            AppTheme.PICKER_ORDER.forEach { t ->
                row.add(SonivaChip(AppTheme.label(t), Prefs.appTheme == t) {
                    Prefs.appTheme = t
                    DesktopTheme.transitionTo(true)
                    rebuildDetail()
                })
            }
        }
        cardRow("ライト / ダークモード") { row ->
            listOf(0 to "システム連動", 1 to "ライト", 2 to "ダーク").forEach { (m, l) ->
                row.add(SonivaChip(l, Prefs.themeMode == m) {
                    Prefs.themeMode = m
                    DesktopTheme.transitionTo(true)
                    rebuildDetail()
                })
            }
        }
        cardRow("シードカラー (アクセント)") { row ->
            DesktopTheme.seeds.forEach { col ->
                val sw = object : JComponent() {
                    init {
                        preferredSize = Dimension(28, 28)
                        cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
                        addMouseListener(object : MouseAdapter() {
                            override fun mouseClicked(e: MouseEvent) {
                                Prefs.seedColor = col
                                DesktopTheme.transitionTo(true)
                                rebuildDetail()
                            }
                        })
                    }
                    override fun paintComponent(g: Graphics) {
                        val g2 = g.create() as Graphics2D
                        try {
                            g2.enableHq()
                            g2.color = col.toAwtColor()
                            g2.fill(Ellipse2D.Double(2.0, 2.0, 24.0, 24.0))
                            if (Prefs.seedColor == col) {
                                VectorIcon(Ic.CHECK, 16, Color.WHITE).paintIcon(this, g2, 6, 6)
                            }
                        } finally { g2.dispose() }
                    }
                }
                row.add(sw)
            }
        }
        cardRow("ナビゲーションバー形状") { row ->
            listOf(TabBarStyle.DEFAULT to "デフォルト", TabBarStyle.FLOATING to "フローティング (カプセル)").forEach { (st, l) ->
                row.add(SonivaChip(l, Prefs.tabBarStyle == st) {
                    Prefs.tabBarStyle = st
                    onNavStyleChanged()
                    rebuildDetail()
                })
            }
        }
        cardRow("再生画面: ジャケットデザイン") { row ->
            listOf(PlayerTheme.MATERIAL, PlayerTheme.SOLID, PlayerTheme.LEAN, PlayerTheme.EVERYTHING).forEach { pt ->
                row.add(SonivaChip(PlayerTheme.label(pt), Prefs.playerArtTheme == pt) {
                    Prefs.playerArtTheme = pt
                    rebuildDetail()
                })
            }
        }
        cardRow("再生画面: コントロールデザイン") { row ->
            listOf(PlayerTheme.MATERIAL, PlayerTheme.SOLID, PlayerTheme.LEAN, PlayerTheme.EVERYTHING).forEach { pt ->
                row.add(SonivaChip(PlayerTheme.label(pt), Prefs.playerCtrlTheme == pt) {
                    Prefs.playerCtrlTheme = pt
                    rebuildDetail()
                })
            }
        }
        detail.add(toggleRow("ダイナミックカラー (ジャケット連動)", "再生中の曲のアートワーク色に合わせてアクセントを自動調整", Prefs.dynamicPlayer) { on ->
            Prefs.dynamicPlayer = on
            DesktopTheme.transitionTo(true)
        })
        detail.add(Box.createVerticalStrut(8))
        detail.add(toggleRow("ぼかし・ブラー効果", "背景アートワークやフロスト面のぼかしを描画", Prefs.blur) { on -> Prefs.blur = on })
    }

    // ------------------------------------------------------------------ 2: Audio & EQ
    private fun buildAudioSection() {
        sectionHeader("音質・イコライザー")
        val s = DesktopTheme.scheme

        // Output device + FFmpeg status card
        val outCard = SonivaCardPanel(elevated = true).apply {
            layout = BorderLayout(12, 6)
            border = BorderFactory.createEmptyBorder(12, 14, 12, 14)
            alignmentX = Component.LEFT_ALIGNMENT
            maximumSize = Dimension(Int.MAX_VALUE, 90)
            val devices = listOf("システム既定") + DesktopAudioOutputs.listOutputNames()
            val combo = JComboBox(devices.toTypedArray()).apply {
                val cur = Player.preferredOutputName
                selectedIndex = if (cur == null) 0 else devices.indexOf(cur).coerceAtLeast(0)
                addActionListener {
                    val idx = selectedIndex
                    Player.setPreferredOutputName(if (idx <= 0) null else devices[idx])
                }
            }
            val top = JPanel(BorderLayout()).apply {
                isOpaque = false
                add(JLabel("オーディオ出力デバイス").apply {
                    font = DesktopFonts.themed(14f, bold = true, textSample = "オーディオ")
                    foreground = s.onSurface.toAwtColor()
                }, BorderLayout.WEST)
                add(combo, BorderLayout.EAST)
            }
            val ff = FfmpegLocator.find()
            val ffLbl = JLabel(if (ff != null) "FFmpeg: 検出済み ($ff)" else "FFmpeg: 未検出 (YouTube Music / SoundCloud / MP3 / FLAC 再生には FFmpeg を PATH または SONIVA_FFMPEG に配置してください)").apply {
                font = DesktopFonts.mono(11f)
                foreground = (if (ff != null) s.primary else s.error).toAwtColor()
            }
            add(top, BorderLayout.NORTH)
            add(ffLbl, BorderLayout.SOUTH)
        }
        detail.add(outCard)
        detail.add(Box.createVerticalStrut(10))

        detail.add(toggleRow("音量ノーマライズ (ReplayGain)", "曲ごとの音量差を自動で均一化", Prefs.normalizeAudio) { on ->
            Prefs.normalizeAudio = on; Player.refreshAudioEffects()
        })
        detail.add(Box.createVerticalStrut(8))
        detail.add(toggleRow("アウトロ無音スキップ", "曲末の長い無音を自動検出して次の曲へスムーズに移行", Prefs.skipOutroSilence) { on ->
            Prefs.skipOutroSilence = on
        })
        detail.add(Box.createVerticalStrut(8))
        detail.add(toggleRow("データ節約 (低ビットレート優先)", "低帯域環境向けに軽量ストリームを優先選択", Prefs.lowQuality) { on ->
            Prefs.lowQuality = on
        })
        detail.add(Box.createVerticalStrut(14))

        val eqPanel = DesktopEqualizerPanel(nav).apply { alignmentX = Component.LEFT_ALIGNMENT }
        detail.add(eqPanel)
    }

    // ------------------------------------------------------------------ 3: Playback, Spectrum & Home
    private fun buildPlaybackSpectrumSection() {
        sectionHeader("再生・スペクトラム・ホーム")
        val s = DesktopTheme.scheme

        detail.add(toggleRow("オーディオスペクトラム", "再生画面の背景に60fps リアルタイム FFT スペクトラムを表示", Prefs.spectrumEnabled) { on ->
            Prefs.spectrumEnabled = on
        })
        detail.add(Box.createVerticalStrut(8))

        val layoutCard = SonivaCardPanel(elevated = false).apply {
            layout = FlowLayout(FlowLayout.LEFT, 8, 8)
            border = BorderFactory.createEmptyBorder(6, 12, 6, 12)
            alignmentX = Component.LEFT_ALIGNMENT
            maximumSize = Dimension(Int.MAX_VALUE, 54)
            add(JLabel("スペクトラム配置:").apply { font = DesktopFonts.themed(13f, bold = true, textSample = "配置"); foreground = s.onSurface.toAwtColor() })
            listOf(SpectrumLayout.LINEAR to "リニア", SpectrumLayout.CENTER_ENERGY to "センター集中", SpectrumLayout.MIRROR to "ミラー").forEach { (id, l) ->
                add(SonivaChip(l, Prefs.spectrumLayout == id) { Prefs.spectrumLayout = id; rebuildDetail() })
            }
        }
        detail.add(layoutCard)
        detail.add(Box.createVerticalStrut(6))
        detail.add(sliderRow("バー本数", Prefs.spectrumDensity, 16, 96, 4, " 本") { Prefs.spectrumDensity = it })
        detail.add(Box.createVerticalStrut(6))
        detail.add(sliderRow("バー間隔", Prefs.spectrumGap, 0, 100, 5, "%") { Prefs.spectrumGap = it })
        detail.add(Box.createVerticalStrut(6))
        detail.add(sliderRow("バー高さ", Prefs.spectrumHeight, 30, 100, 5, "%") { Prefs.spectrumHeight = it })
        detail.add(Box.createVerticalStrut(6))
        detail.add(sliderRow("不透明度", Prefs.spectrumOpacity, 20, 100, 5, "%") { Prefs.spectrumOpacity = it })
        detail.add(Box.createVerticalStrut(6))
        detail.add(sliderRow("滑らかさ", Prefs.spectrumSmoothPct, 0, 100, 5, "%") { Prefs.spectrumSmoothPct = it })
        detail.add(Box.createVerticalStrut(6))
        detail.add(toggleRow("モーションブラー残像", "3タップシャッター残像で滑らかな動きを演出", Prefs.spectrumMotionBlur) { Prefs.spectrumMotionBlur = it })
        detail.add(Box.createVerticalStrut(12))

        detail.add(toggleRow("シークバー波形表示", "楽曲の音圧波形をシークバーに表示", Prefs.seekWaveform) { on ->
            Prefs.seekWaveform = on
            if (on) Player.ensureWaveform()
        })
        detail.add(Box.createVerticalStrut(6))
        val wfCard = SonivaCardPanel(elevated = false).apply {
            layout = FlowLayout(FlowLayout.LEFT, 8, 8)
            border = BorderFactory.createEmptyBorder(6, 12, 6, 12)
            alignmentX = Component.LEFT_ALIGNMENT
            maximumSize = Dimension(Int.MAX_VALUE, 54)
            add(JLabel("波形スタイル:").apply { font = DesktopFonts.themed(13f, bold = true, textSample = "波形"); foreground = s.onSurface.toAwtColor() })
            listOf(WaveformPos.UPPER to "上側", WaveformPos.LOWER to "下側", WaveformPos.BOTH to "上下対称").forEach { (id, l) ->
                add(SonivaChip(l, Prefs.seekWaveformPos == id) { Prefs.seekWaveformPos = id; rebuildDetail() })
            }
        }
        detail.add(wfCard)
        detail.add(Box.createVerticalStrut(12))

        val svcCard = SonivaCardPanel(elevated = false).apply {
            layout = FlowLayout(FlowLayout.LEFT, 8, 8)
            border = BorderFactory.createEmptyBorder(6, 12, 6, 12)
            alignmentX = Component.LEFT_ALIGNMENT
            maximumSize = Dimension(Int.MAX_VALUE, 54)
            add(JLabel("サービス統合:").apply { font = DesktopFonts.themed(13f, bold = true, textSample = "統合"); foreground = s.onSurface.toAwtColor() })
            listOf(ServicePolicy.MODE_MIX to "ミックス", ServicePolicy.MODE_SWITCH to "切替タブ", ServicePolicy.MODE_SINGLE to "単一").forEach { (id, l) ->
                add(SonivaChip(l, Prefs.serviceMode == id) {
                    Prefs.serviceMode = id; nav.refreshAllTabs(); rebuildDetail()
                })
            }
        }
        detail.add(svcCard)
        detail.add(Box.createVerticalStrut(8))
        detail.add(SonivaButton("ホームレイアウト編集を開く", SonivaBtnStyle.TONAL, Ic.GRID) { nav.showHomeLayoutEditor() }.apply {
            alignmentX = Component.LEFT_ALIGNMENT
        })
    }

    // ------------------------------------------------------------------ 4: Discord Rich Presence (Native PC Local IPC)
    private fun buildDiscordSection() {
        sectionHeader("Discord Rich Presence")
        val s = DesktopTheme.scheme
        val statusCard = SonivaCardPanel(largeRadius = true, elevated = true).apply {
            layout = BorderLayout(10, 6)
            border = BorderFactory.createEmptyBorder(14, 16, 14, 16)
            alignmentX = Component.LEFT_ALIGNMENT
            maximumSize = Dimension(Int.MAX_VALUE, 120)
            val cur = Player.current
            add(JLabel("Discord Rich Presence: ${DesktopDiscordIpc.status}  •  App ID: ${DiscordRpc.effectiveAppId()}").apply {
                font = DesktopFonts.mono(11.5f)
                foreground = s.primary.toAwtColor()
            }, BorderLayout.NORTH)
            val prev = if (cur != null) "Listening to ${cur.title} — ${cur.artistText}" else "PC版 Discord を起動していればログインやトークン不要で自動連携されます"
            add(JLabel(prev).apply {
                font = DesktopFonts.themed(13.5f, bold = true, textSample = prev)
                foreground = s.onSurface.toAwtColor()
            }, BorderLayout.CENTER)
            val btns = JPanel(FlowLayout(FlowLayout.RIGHT, 8, 0)).apply {
                isOpaque = false
                add(SonivaButton("再接続・同期", SonivaBtnStyle.TONAL, Ic.REFRESH, compact = true) {
                    DesktopDiscordIpc.onPlayback(forceRefresh = true)
                    rebuildDetail()
                })
                add(SonivaButton("Application ID 変更", SonivaBtnStyle.OUTLINED, compact = true) { promptDiscordAppId() })
            }
            add(btns, BorderLayout.SOUTH)
        }
        detail.add(statusCard)
        detail.add(Box.createVerticalStrut(10))

        detail.add(toggleRow("Discord Rich Presence を有効化", "起動中の PC 版 Discord へローカル IPC で再生中ステータスを自動送信", Prefs.discordRpc) { on ->
            Prefs.discordRpc = on
            if (on) DesktopDiscordIpc.onPlayback(true) else DesktopDiscordIpc.disconnect()
            rebuildDetail()
        })
        detail.add(Box.createVerticalStrut(6))
        detail.add(toggleRow("曲名を表示", "", Prefs.discordShowTitle) { Prefs.discordShowTitle = it; DesktopDiscordIpc.onPlayback(true) })
        detail.add(Box.createVerticalStrut(6))
        detail.add(toggleRow("アーティスト名を表示", "", Prefs.discordShowArtist) { Prefs.discordShowArtist = it; DesktopDiscordIpc.onPlayback(true) })
        detail.add(Box.createVerticalStrut(6))
        detail.add(toggleRow("アルバム名を表示", "", Prefs.discordShowAlbum) { Prefs.discordShowAlbum = it; DesktopDiscordIpc.onPlayback(true) })
        detail.add(Box.createVerticalStrut(6))
        detail.add(toggleRow("ジャケット画像を表示", "", Prefs.discordShowArt) { Prefs.discordShowArt = it; DesktopDiscordIpc.onPlayback(true) })
        detail.add(Box.createVerticalStrut(6))
        detail.add(toggleRow("経過時間・残り時間バーを表示", "", Prefs.discordShowTimestamps) { Prefs.discordShowTimestamps = it; DesktopDiscordIpc.onPlayback(true) })
        detail.add(Box.createVerticalStrut(6))
        detail.add(toggleRow("YouTube Music で開くボタン", "", Prefs.discordBtnYtm) { Prefs.discordBtnYtm = it; DesktopDiscordIpc.onPlayback(true) })
        detail.add(Box.createVerticalStrut(6))
        detail.add(toggleRow("SoundCloud で開くボタン", "", Prefs.discordBtnSc) { Prefs.discordBtnSc = it; DesktopDiscordIpc.onPlayback(true) })
        detail.add(Box.createVerticalStrut(6))
        detail.add(toggleRow("Soniva ボタンを表示", "", Prefs.discordBtnSoniva) { Prefs.discordBtnSoniva = it; DesktopDiscordIpc.onPlayback(true) })
    }

    // ------------------------------------------------------------------ 5: About & FORM 1.0 GitHub Updater + SUPERNOVA trigger
    private fun buildAboutUpdateSection() {
        sectionHeader("Soniva について")
        val s = DesktopTheme.scheme
        val updateStatusLbl = JLabel("FORM ${GitHubUpdater.formatDisplay(APP_VERSION)}  •  Pure JVM + Java2D Desktop Edition").apply {
            font = DesktopFonts.mono(12f)
            foreground = s.onSurfaceVariant.toAwtColor()
        }

        // Interactive Soniva Scallop Logo: press & hold 0.6s OR click 5 times -> SUPERNOVA Easter Egg!
        var tapCount = 0
        var lastTapMs = 0L
        var holdTimer: Timer? = null
        val logoWidget = object : JComponent() {
            init {
                preferredSize = Dimension(92, 92)
                cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
                toolTipText = "長押し または 5回連続クリックで…"
                addMouseListener(object : MouseAdapter() {
                    override fun mousePressed(e: MouseEvent) {
                        holdTimer?.stop()
                        holdTimer = Timer(550) { nav.triggerSupernova() }.apply { isRepeats = false; start() }
                    }
                    override fun mouseReleased(e: MouseEvent) {
                        holdTimer?.stop()
                        val now = System.currentTimeMillis()
                        tapCount = if (now - lastTapMs < 900L) tapCount + 1 else 1
                        lastTapMs = now
                        if (tapCount >= 5) { tapCount = 0; nav.triggerSupernova() }
                    }
                })
            }
            override fun paintComponent(g: Graphics) {
                val g2 = g.create() as Graphics2D
                try {
                    g2.enableHq()
                    val sch = DesktopTheme.scheme
                    DesktopSonivaLogo.drawBadge(g2, width * 0.5f, height * 0.5f, 84f, sch.primary, sch.onPrimary)
                } finally { g2.dispose() }
            }
        }

        val hero = SonivaCardPanel(largeRadius = true, elevated = true).apply {
            layout = BorderLayout(18, 0)
            border = BorderFactory.createEmptyBorder(18, 20, 18, 20)
            alignmentX = Component.LEFT_ALIGNMENT
            maximumSize = Dimension(Int.MAX_VALUE, 148)
            add(logoWidget, BorderLayout.WEST)
            val meta = JPanel().apply {
                layout = BoxLayout(this, BoxLayout.Y_AXIS); isOpaque = false
                add(JLabel("Soniva Desktop").apply {
                    font = DesktopFonts.themed(24f, bold = true, textSample = "Soniva")
                    foreground = s.onSurface.toAwtColor()
                })
                add(Box.createVerticalStrut(4))
                add(updateStatusLbl)
                add(Box.createVerticalStrut(12))
                val btns = JPanel(FlowLayout(FlowLayout.LEFT, 8, 0)).apply {
                    isOpaque = false; alignmentX = Component.LEFT_ALIGNMENT
                    add(SonivaButton("アップデートを確認", SonivaBtnStyle.FILLED, Ic.REFRESH, compact = true) {
                        checkGitHubUpdate(updateStatusLbl)
                    })
                    add(SonivaButton("GitHub Releases", SonivaBtnStyle.OUTLINED, Ic.OPEN_IN_NEW, compact = true) {
                        nav.openUrl("https://github.com/SuperZero1288/Soniva/releases")
                    })
                    add(SonivaButton("SUPERNOVA", SonivaBtnStyle.TONAL, Ic.SPARKLE, compact = true) {
                        nav.triggerSupernova()
                    })
                }
                add(btns)
            }
            add(meta, BorderLayout.CENTER)
        }
        detail.add(hero)
        detail.add(Box.createVerticalStrut(12))
        detail.add(JLabel("キーボードショートカット: Space (再生/一時停止) • ←/→ (±5秒) • Ctrl+←/→ (前/次の曲) • ↑/↓ (音量) • M (ミュート) • Ctrl+F (検索) • F (フルプレーヤー)").apply {
            font = DesktopFonts.themed(12f, textSample = "ショートカット")
            foreground = s.onSurfaceVariant.toAwtColor()
            alignmentX = Component.LEFT_ALIGNMENT
        })
    }

    private fun checkGitHubUpdate(statusLbl: JLabel) {
        statusLbl.text = "GitHub Releases を確認中…"
        SonivaRuntime.bg({
            GitHubUpdater.checkForUpdate(APP_VERSION, assetPicker = { GitHubUpdater.pickBestDesktopAsset(it) })
        }) { r ->
            when (val res = r.getOrNull()) {
                is GitHubUpdater.UpdateResult.UpToDate -> {
                    statusLbl.text = "最新バージョンです (FORM ${GitHubUpdater.formatDisplay(APP_VERSION)})"
                    nav.showToast("最新バージョンです")
                }
                is GitHubUpdater.UpdateResult.Available -> {
                    statusLbl.text = "新しいバージョン利用可能: ${res.tag}"
                    val dlUrl = res.apkUrl
                    val dlName = res.apkName
                    val msg = "新しいバージョン ${res.tag} が見つかりました。\n" +
                        if (dlUrl != null && dlName != null) "「$dlName」をダウンロードしてインストールしますか？"
                        else "リリースページを開きますか？"
                    val ans = JOptionPane.showConfirmDialog(nav.ownerWindow(), msg, "アップデート", JOptionPane.YES_NO_OPTION)
                    if (ans == JOptionPane.YES_OPTION) {
                        if (dlUrl != null && dlName != null && dlName.endsWith(".exe", ignoreCase = true)) {
                            downloadAndRunWinInstaller(dlUrl, dlName, statusLbl)
                        } else {
                            nav.openUrl(res.htmlUrl)
                        }
                    }
                }
                is GitHubUpdater.UpdateResult.NoReleases -> statusLbl.text = "リリース情報がありません"
                is GitHubUpdater.UpdateResult.RateLimited -> statusLbl.text = "GitHub API レート制限中。しばらく後にお試しください"
                is GitHubUpdater.UpdateResult.Failed -> statusLbl.text = "確認失敗: ${res.reason}"
                null -> statusLbl.text = "確認に失敗しました"
            }
        }
    }

    private fun downloadAndRunWinInstaller(assetUrl: String, fileName: String, statusLbl: JLabel) {
        val dir = File(SonivaRuntime.cacheDir, "updates")
        statusLbl.text = "ダウンロード中: $fileName…"
        SonivaRuntime.bg({
            GitHubUpdater.downloadAsset(
                destDir = dir,
                assetUrl = assetUrl,
                fileName = fileName,
                onProgress = { read, total ->
                    val pct = if (total > 0L) ((read * 100L) / total).toInt() else 0
                    SonivaRuntime.ui { statusLbl.text = "ダウンロード中: $fileName ($pct%)" }
                },
                isCancelled = { false },
            )
        }) { r ->
            r.onSuccess { exe ->
                statusLbl.text = "インストーラーを起動しています…"
                try {
                    ProcessBuilder(exe.absolutePath, "/silent", "/relaunch").start()
                    DesktopBootstrap.flushPrefs()
                    Player.stop()
                    System.exit(0)
                } catch (t: Throwable) {
                    statusLbl.text = "起動失敗: ${t.message}"
                }
            }.onFailure { err ->
                statusLbl.text = "ダウンロード失敗: ${err.message}"
            }
        }
    }
}
