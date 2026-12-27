package app.soniva.desktop

import app.soniva.SonivaRuntime
import app.soniva.model.CamelotKey
import app.soniva.model.MixEq
import app.soniva.model.MixFx
import app.soniva.model.MixPreset
import app.soniva.model.MixStyle
import app.soniva.model.MixTempo
import app.soniva.model.MixTransition
import app.soniva.model.PinnedItem
import app.soniva.model.PinnedStore
import app.soniva.model.Setlist
import app.soniva.model.SetlistStore
import app.soniva.model.Song
import app.soniva.net.BpmProvider
import app.soniva.net.BpmResult
import app.soniva.net.SoundCloud
import app.soniva.net.YTM
import app.soniva.player.Player
import app.soniva.player.WaveformMath
import app.soniva.ui.ColorMath
import app.soniva.ui.Ic
import java.awt.BasicStroke
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Component
import java.awt.Cursor
import java.awt.Dialog
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.awt.event.MouseMotionAdapter
import java.awt.geom.Path2D
import java.awt.geom.RoundRectangle2D
import javax.swing.BorderFactory
import javax.swing.Box
import javax.swing.BoxLayout
import javax.swing.JComponent
import javax.swing.JDialog
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.JTextField
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/** Setlist Detail screen with BPM/Camelot badges, Auto Mix All, BPM+Key smart sort & per-transition Mix links. */
class DesktopSetlistPanel(
    private val nav: DesktopNavigator,
    private val setlistId: String,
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
                add(JLabel("セットリスト").apply {
                    font = DesktopFonts.themed(17f, bold = true, textSample = "セットリスト")
                    foreground = DesktopTheme.scheme.onSurface.toAwtColor()
                })
            }
            add(left, BorderLayout.WEST)
        }
        add(topBar, BorderLayout.NORTH)
        add(SonivaScrollPane(body), BorderLayout.CENTER)
        render()
    }

    fun render() {
        body.removeAll()
        val sl = SetlistStore.get(setlistId) ?: run { nav.goBack(); return }
        PinnedStore.syncSetlistMeta(sl)
        val s = DesktopTheme.scheme

        // Trigger async BPM resolution for all tracks in setlist
        sl.songs.forEach { sg ->
            if (BpmProvider.getCached(sg.videoId) == null) {
                BpmProvider.resolveAsync(sg) { res -> if (res != null) SonivaRuntime.ui { render() } }
            }
        }

        val activeMix = sl.transitions.values.count { it.enabled }
        val hero = SonivaCardPanel(largeRadius = true, elevated = true).apply {
            layout = BorderLayout(18, 0)
            border = BorderFactory.createEmptyBorder(16, 18, 16, 18)
            alignmentX = Component.LEFT_ALIGNMENT
            maximumSize = Dimension(Int.MAX_VALUE, 176)
            add(SonivaArtBox(140, radiusPx = 14f, placeholderIcon = Ic.EQUALIZER).apply { load(sl.thumb, 280) }, BorderLayout.WEST)
            val meta = JPanel().apply {
                layout = BoxLayout(this, BoxLayout.Y_AXIS)
                isOpaque = false
                add(JLabel(sl.title).apply {
                    font = DesktopFonts.themed(24f, bold = true, textSample = sl.title)
                    foreground = s.onSurface.toAwtColor()
                })
                add(JLabel("セットリスト • ${sl.songs.size} 曲 • Mix $activeMix 箇所").apply {
                    font = DesktopFonts.themed(13f, textSample = "曲")
                    foreground = s.onSurfaceVariant.toAwtColor()
                })
                add(Box.createVerticalStrut(12))
                val acts = JPanel(FlowLayout(FlowLayout.LEFT, 8, 4)).apply {
                    isOpaque = false; alignmentX = Component.LEFT_ALIGNMENT
                    add(SonivaButton("Mix 再生", SonivaBtnStyle.FILLED, Ic.PLAY) {
                        if (sl.songs.isEmpty()) nav.showToast("先に曲を追加してください")
                        else Player.playSetlist(sl, 0)
                    })
                    add(SonivaButton("曲を追加", SonivaBtnStyle.TONAL, Ic.ADD) { showAddSongDialog(sl) })
                    if (sl.songs.size >= 2) {
                        add(SonivaButton("Auto Mix 全曲", SonivaBtnStyle.OUTLINED, Ic.SPARKLE) {
                            val bpms = sl.songs.mapNotNull { sg -> BpmProvider.getCached(sg.videoId)?.bpm?.let { sg.videoId to it } }.toMap()
                            val upd = SetlistStore.save(sl.withAutoMixAll(bpms))
                            Player.updateActiveSetlist(upd)
                            render()
                            nav.showToast("全曲に Auto Mix を適用しました")
                        })
                        add(SonivaButton("BPM・キー順", SonivaBtnStyle.OUTLINED, Ic.SWAP) {
                            val bpms = sl.songs.mapNotNull { sg -> BpmProvider.getCached(sg.videoId)?.bpm?.let { sg.videoId to it } }.toMap()
                            val keys = sl.songs.mapNotNull { sg -> BpmProvider.getCached(sg.videoId)?.key?.takeIf { it.isNotEmpty() }?.let { sg.videoId to it } }.toMap()
                            if (bpms.size < 2) { nav.showToast("BPM を解析中です"); return@SonivaButton }
                            val upd = SetlistStore.save(sl.sortedForMix(bpms, keys))
                            Player.updateActiveSetlist(upd)
                            render()
                            nav.showToast("BPM とキー相性順に並び替えました")
                        })
                    }
                    val pinned = PinnedStore.isPinned("sl:${sl.id}")
                    add(SonivaButton(if (pinned) "ピン留め済み" else "ピン留め", SonivaBtnStyle.OUTLINED, Ic.PIN) {
                        PinnedStore.toggle(PinnedItem.fromSetlist(sl))
                        render(); nav.refreshAllTabs()
                    })
                }
                add(acts)
            }
            add(meta, BorderLayout.CENTER)
        }
        body.add(hero)
        body.add(Box.createVerticalStrut(14))

        sl.songs.forEachIndexed { idx, song ->
            val bpm = BpmProvider.getCached(song.videoId)
            val cam = CamelotKey.toCamelot(bpm?.key)
            val rightMeta = JPanel(FlowLayout(FlowLayout.RIGHT, 6, 4)).apply {
                isOpaque = false
                if (bpm != null) {
                    add(JLabel("${bpm.bpm.roundToInt()} BPM").apply {
                        font = DesktopFonts.mono(11.5f); foreground = s.onSurface.toAwtColor()
                    })
                }
                if (cam.isNotEmpty()) {
                    add(JLabel(" $cam ").apply {
                        isOpaque = true
                        background = CamelotKey.badgeColor(cam).toAwtColor()
                        foreground = Color(18, 18, 18)
                        font = DesktopFonts.mono(11f)
                    })
                }
                if (idx > 0) add(SonivaIconButton(Ic.UP, 26, 14) {
                    val u = SetlistStore.save(sl.withSongMoved(idx, idx - 1)); Player.updateActiveSetlist(u); render()
                })
                if (idx < sl.songs.lastIndex) add(SonivaIconButton(Ic.DOWN, 26, 14) {
                    val u = SetlistStore.save(sl.withSongMoved(idx, idx + 1)); Player.updateActiveSetlist(u); render()
                })
                add(SonivaIconButton(Ic.CLOSE, 26, 14) {
                    val u = SetlistStore.save(sl.withSongRemoved(idx)); Player.updateActiveSetlist(u); render()
                })
            }
            body.add(DesktopItems.buildSongRow(nav, song, idx, sl.songs, sl.title, extraRight = rightMeta).apply {
                alignmentX = Component.LEFT_ALIGNMENT
            })

            // Interactive Mix transition connector bar between track idx and idx+1
            if (idx < sl.songs.lastIndex) {
                val nextSong = sl.songs[idx + 1]
                val tr = sl.transitions[idx]
                val bpmB = BpmProvider.getCached(nextSong.videoId)
                val compat = CamelotKey.compatibility(bpm?.key, bpmB?.key)
                val summary = if (tr != null && tr.enabled) {
                    "Mix ON • ${MixPreset.label(tr.preset)} • ${tr.bars} bars • ${MixStyle.volumeLabel(tr.curve)} / ${MixEq.label(tr.eqMode)} / ${MixFx.label(tr.fxMode)}"
                } else "Mix オフ — クリックしてトランジションを編集"
                val conn = SonivaCardPanel(elevated = tr?.enabled == true).apply {
                    layout = BorderLayout(10, 0)
                    border = BorderFactory.createEmptyBorder(6, 14, 6, 12)
                    alignmentX = Component.LEFT_ALIGNMENT
                    maximumSize = Dimension(Int.MAX_VALUE, 38)
                    cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
                    fillOverride = if (tr?.enabled == true) ColorMath.blend(s.surfaceContainerHigh, s.primaryContainer, 0.35f) else s.surfaceContainerLow
                    add(JLabel(summary).apply {
                        font = DesktopFonts.themed(12f, bold = tr?.enabled == true, textSample = summary)
                        foreground = (if (tr?.enabled == true) s.primary else s.onSurfaceVariant).toAwtColor()
                    }, BorderLayout.WEST)
                    if (compat != null) {
                        add(JLabel(compat.label).apply {
                            font = DesktopFonts.mono(11f)
                            foreground = Color(30, 215, 96)
                        }, BorderLayout.EAST)
                    }
                    addMouseListener(object : MouseAdapter() {
                        override fun mouseClicked(e: MouseEvent) { nav.showMixEditor(sl.id, idx, song, nextSong) }
                    })
                }
                body.add(Box.createVerticalStrut(3))
                body.add(conn)
                body.add(Box.createVerticalStrut(3))
            }
        }
        body.revalidate(); body.repaint()
    }

    private fun showAddSongDialog(sl: Setlist) {
        val dlg = JDialog(nav.ownerWindow(), "セットリストに曲を追加", Dialog.ModalityType.APPLICATION_MODAL)
        dlg.setSize(560, 520)
        dlg.setLocationRelativeTo(nav.ownerWindow())
        val root = JPanel(BorderLayout(0, 10)).apply {
            background = DesktopTheme.scheme.surface.toAwtColor()
            border = BorderFactory.createEmptyBorder(14, 16, 14, 16)
        }
        val qField = JTextField().apply {
            font = DesktopFonts.themed(14f, textSample = "検索")
            background = DesktopTheme.scheme.surfaceContainerHigh.toAwtColor()
            foreground = DesktopTheme.scheme.onSurface.toAwtColor()
            caretColor = DesktopTheme.scheme.primary.toAwtColor()
            border = BorderFactory.createEmptyBorder(8, 12, 8, 12)
        }
        val listBox = JPanel().apply { layout = BoxLayout(this, BoxLayout.Y_AXIS); isOpaque = false }
        fun doSearch() {
            val q = qField.text.trim()
            if (q.isEmpty()) return
            listBox.removeAll()
            listBox.add(JLabel("検索中…").apply { foreground = DesktopTheme.scheme.onSurfaceVariant.toAwtColor() })
            listBox.revalidate(); listBox.repaint()
            SonivaRuntime.bg({
                val out = ArrayList<Song>()
                try { out.addAll(YTM.search(q, null).items.filterIsInstance<Song>()) } catch (_: Throwable) { }
                try { out.addAll(SoundCloud.searchTracks(q, 10)) } catch (_: Throwable) { }
                out.distinctBy { it.videoId }.take(30)
            }) { r ->
                listBox.removeAll()
                r.getOrNull().orEmpty().forEach { sg ->
                    val addBtn = SonivaButton("追加", SonivaBtnStyle.TONAL, Ic.ADD, compact = true) {
                        val upd = SetlistStore.addSong(sl.id, sg)
                        if (upd != null) Player.updateActiveSetlist(upd)
                        render()
                        nav.showToast("「${sg.title}」を追加しました")
                    }
                    listBox.add(DesktopItems.buildSongRow(nav, sg, extraRight = addBtn).apply { alignmentX = Component.LEFT_ALIGNMENT })
                }
                listBox.revalidate(); listBox.repaint()
            }
        }
        qField.addActionListener { doSearch() }
        val top = JPanel(BorderLayout(8, 0)).apply {
            isOpaque = false
            add(qField, BorderLayout.CENTER)
            add(SonivaButton("検索", SonivaBtnStyle.FILLED, compact = true) { doSearch() }, BorderLayout.EAST)
        }
        root.add(top, BorderLayout.NORTH)
        root.add(SonivaScrollPane(listBox), BorderLayout.CENTER)
        root.add(SonivaButton("閉じる", SonivaBtnStyle.TEXT, compact = true) { dlg.dispose() }, BorderLayout.SOUTH)
        dlg.contentPane = root
        dlg.isVisible = true
    }
}

/**
 * Interactive Spotify-style Visual Mix Transition Editor (ported from Android MixEditorScreen.kt):
 *  - Interactive dual-waveform stage with draggable Out/In cue points, Volume (Blue) / EQ (Yellow) / FX (Purple) curves
 *  - 1/2/4/8/12 bars selector, 7 presets (Auto..Slam), Tempo / EQ / FX controls, Camelot Key & BPM readout
 *  - Live 3.5s audio preview through :core [Player.previewSetlistTransition] + [DesktopMasterMixer]!
 */
class DesktopMixEditorPanel(
    private val nav: DesktopNavigator,
    private val setlistId: String,
    private val pairIdx: Int,
    private val songA: Song,
    private val songB: Song,
) : JPanel(BorderLayout()) {
    private val durA = (songA.durationSec * 1000L).takeIf { it >= 10_000L } ?: 180_000L
    private val durB = (songB.durationSec * 1000L).takeIf { it >= 10_000L } ?: 180_000L
    private var bpmA: BpmResult? = BpmProvider.getCached(songA.videoId)
    private var bpmB: BpmResult? = BpmProvider.getCached(songB.videoId)
    private val waveA = WaveformMath.fallbackEnvelope(songA.videoId, 96)
    private val waveB = WaveformMath.fallbackEnvelope(songB.videoId, 96)

    private var draft: MixTransition = SetlistStore.get(setlistId)?.transitions?.get(pairIdx)
        ?: MixPreset.applyTo(MixPreset.RISE, MixTransition(), bpmB?.bpm ?: bpmA?.bpm)

    private val stage = DualWaveStage()
    private val infoLbl = JLabel("")
    private val controlsBox = JPanel().apply { layout = BoxLayout(this, BoxLayout.Y_AXIS); isOpaque = false }

    init {
        background = Color(18, 18, 18)
        border = BorderFactory.createEmptyBorder(12, 20, 18, 20)

        val topBar = JPanel(BorderLayout(10, 0)).apply {
            isOpaque = false
            val left = JPanel(FlowLayout(FlowLayout.LEFT, 8, 0)).apply {
                isOpaque = false
                add(SonivaIconButton(Ic.BACK, 36, 20) { nav.goBack() }.apply { customTint = 0xFFFFFFFF.toInt() })
                add(JLabel("Mix エディター: ${songA.title.take(22)} → ${songB.title.take(22)}").apply {
                    font = DesktopFonts.themed(16f, bold = true, textSample = songA.title)
                    foreground = Color.WHITE
                })
            }
            val right = JPanel(FlowLayout(FlowLayout.RIGHT, 8, 0)).apply {
                isOpaque = false
                add(SonivaButton("プレビュー再生", SonivaBtnStyle.TONAL, Ic.PLAY, compact = true) {
                    Player.previewSetlistTransition(songA, songB, draft)
                    nav.showToast("トランジションの 3.5 秒前からプレビュー再生します")
                })
                add(SonivaButton("保存", SonivaBtnStyle.FILLED, Ic.CHECK, compact = true) {
                    val sl = SetlistStore.get(setlistId) ?: return@SonivaButton
                    val upd = SetlistStore.save(sl.withTransition(pairIdx, draft))
                    Player.updateActiveSetlist(upd)
                    nav.showToast("Mix トランジションを保存しました")
                    nav.goBack()
                })
            }
            add(left, BorderLayout.WEST)
            add(right, BorderLayout.EAST)
        }

        val center = JPanel(BorderLayout(0, 12)).apply {
            isOpaque = false
            border = BorderFactory.createEmptyBorder(12, 0, 0, 0)
            infoLbl.font = DesktopFonts.mono(12f)
            infoLbl.foreground = Color(180, 180, 186)
            add(infoLbl, BorderLayout.NORTH)
            add(stage, BorderLayout.CENTER)
            add(controlsBox, BorderLayout.SOUTH)
        }

        add(topBar, BorderLayout.NORTH)
        add(center, BorderLayout.CENTER)
        rebuildControls()
    }

    private fun rebuildControls() {
        controlsBox.removeAll()
        val refBpm = bpmB?.bpm ?: bpmA?.bpm
        val trigMs = MixStyle.computeTriggerMs(draft, durA)
        val effDur = MixStyle.effectiveDurationMs(draft)
        val camA = CamelotKey.toCamelot(bpmA?.key)
        val camB = CamelotKey.toCamelot(bpmB?.key)
        val compat = CamelotKey.compatibility(bpmA?.key, bpmB?.key)
        infoLbl.text = "Out: ${fmtTimeMs(trigMs)}  |  In: ${fmtTimeMs(draft.inStartMs)}  |  長さ: ${draft.bars} bars (${String.format("%.1fs", effDur / 1000.0)})" +
            (if (bpmA != null || bpmB != null) "  |  BPM: ${bpmA?.bpm?.roundToInt() ?: "?"} → ${bpmB?.bpm?.roundToInt() ?: "?"}" else "") +
            (if (camA.isNotEmpty() || camB.isNotEmpty()) "  |  Key: $camA → $camB ${compat?.label ?: ""}" else "")

        fun chipRow(title: String, items: List<Pair<String, Boolean>>, onPick: (Int) -> Unit): JPanel =
            JPanel(FlowLayout(FlowLayout.LEFT, 6, 4)).apply {
                isOpaque = false; alignmentX = Component.LEFT_ALIGNMENT
                add(JLabel(title).apply {
                    font = DesktopFonts.themed(12.5f, bold = true, textSample = title)
                    foreground = Color(190, 190, 196)
                    preferredSize = Dimension(88, 28)
                })
                items.forEachIndexed { i, (lbl, sel) ->
                    add(SonivaChip(lbl, sel) { onPick(i) })
                }
            }

        // Enable + Bars row
        val bars = listOf(1, 2, 4, 8, 12)
        val rowTop = JPanel(FlowLayout(FlowLayout.LEFT, 8, 4)).apply {
            isOpaque = false; alignmentX = Component.LEFT_ALIGNMENT
            add(SonivaChip(if (draft.enabled) "Mix ON" else "Mix OFF", draft.enabled) {
                draft = draft.copy(enabled = !draft.enabled); rebuildControls()
            })
            bars.forEach { b ->
                add(SonivaChip("$b bars", draft.bars == b) {
                    draft = draft.copy(bars = b, durationMs = MixStyle.barsToMs(b, refBpm))
                    rebuildControls()
                })
            }
        }
        controlsBox.add(rowTop)

        // Presets row
        val presets = MixPreset.ORDERED
        controlsBox.add(chipRow("プリセット", presets.map { MixPreset.label(it) to (draft.preset == it) }) { idx ->
            draft = MixPreset.applyTo(presets[idx], draft, refBpm)
            rebuildControls()
        })

        // Volume curve
        val curves = listOf(MixStyle.FADE, MixStyle.RISE, MixStyle.BLEND, MixStyle.CUT)
        controlsBox.add(chipRow("音量カーブ", curves.map { MixStyle.volumeLabel(it) to (draft.curve == it) }) { idx ->
            draft = draft.copy(curve = curves[idx]); rebuildControls()
        })

        // Mix EQ & FX & Tempo
        val eqs = listOf(MixEq.OFF, MixEq.BASS_SWAP, MixEq.MID_SWAP, MixEq.START_SWAP, MixEq.SMOOTH)
        controlsBox.add(chipRow("EQ クロス", eqs.map { MixEq.label(it) to (draft.eqMode == it) }) { idx ->
            draft = draft.copy(eqMode = eqs[idx]); rebuildControls()
        })
        val fxs = listOf(MixFx.OFF, MixFx.LOW_PASS, MixFx.HIGH_PASS, MixFx.ECHO_FADE)
        controlsBox.add(chipRow("エフェクト", fxs.map { MixFx.label(it) to (draft.fxMode == it) }) { idx ->
            draft = draft.copy(fxMode = fxs[idx]); rebuildControls()
        })
        val tempos = listOf(MixTempo.AUTO_WIDE, MixTempo.AUTO_NEAR, MixTempo.DIRECT_BPM, MixTempo.OFF)
        controlsBox.add(chipRow("テンポ同期", tempos.map { MixTempo.shortLabel(it) to (draft.tempoMode == it) }) { idx ->
            val m = tempos[idx]
            draft = draft.copy(tempoMode = m, tempoMatch = m != MixTempo.OFF)
            rebuildControls()
        })

        controlsBox.revalidate(); controlsBox.repaint()
        stage.repaint()
    }

    private inner class DualWaveStage : JComponent() {
        private var dragMode = 0 // 1 = Track A out point, 2 = Track B in point
        private var dragStartX = 0
        private var dragOrigMs = 0L

        init {
            preferredSize = Dimension(600, 210)
            cursor = Cursor.getPredefinedCursor(Cursor.E_RESIZE_CURSOR)
            addMouseListener(object : MouseAdapter() {
                override fun mousePressed(e: MouseEvent) {
                    dragStartX = e.x
                    if (e.y < height / 2) {
                        dragMode = 1
                        dragOrigMs = MixStyle.computeTriggerMs(draft, durA)
                    } else {
                        dragMode = 2
                        dragOrigMs = draft.inStartMs
                    }
                }
                override fun mouseReleased(e: MouseEvent) { dragMode = 0 }
            })
            addMouseMotionListener(object : MouseMotionAdapter() {
                override fun mouseDragged(e: MouseEvent) {
                    val dx = e.x - dragStartX
                    val msPerPx = 60L
                    val refBpm = bpmB?.bpm ?: bpmA?.bpm
                    if (dragMode == 1) {
                        val raw = (dragOrigMs - dx * msPerPx).coerceIn(5_000L, (durA - 2_000L).coerceAtLeast(6_000L))
                        draft = draft.copy(outStartMs = MixStyle.snapToBeatMs(raw, refBpm))
                        rebuildControls()
                    } else if (dragMode == 2) {
                        val raw = (dragOrigMs - dx * msPerPx).coerceIn(0L, (durB - 5_000L).coerceAtLeast(0L))
                        draft = draft.copy(inStartMs = MixStyle.snapToBeatMs(raw, refBpm))
                        rebuildControls()
                    }
                }
            })
        }

        override fun paintComponent(g: Graphics) {
            val g2 = g.create() as Graphics2D
            try {
                g2.enableHq()
                val w = width.toFloat(); val h = height.toFloat()
                g2.color = Color(35, 35, 38)
                g2.fill(RoundRectangle2D.Float(0f, 0f, w, h, 24f, 24f))

                val midY = h * 0.5f
                val mixL = w * 0.25f
                val mixR = w * 0.75f
                val mixW = mixR - mixL

                // Active transition window highlight
                g2.color = Color(255, 255, 255, 16)
                g2.fillRect(mixL.roundToInt(), 8, mixW.roundToInt(), (h - 16).roundToInt())

                // Beat grid lines
                val beats = (draft.bars * 4).coerceIn(4, 32)
                g2.color = Color(255, 255, 255, 24)
                g2.stroke = BasicStroke(1f)
                for (b in 0..beats) {
                    val x = (mixL + mixW * (b.toFloat() / beats)).roundToInt()
                    g2.drawLine(x, 12, x, (h - 12).roundToInt())
                }

                // Draw Track A waveform (top half) & Track B waveform (bottom half)
                fun drawWave(peaks: FloatArray, yTop: Float, laneH: Float, isOut: Boolean) {
                    val bars = peaks.size
                    val step = w / bars
                    for (i in 0 until bars) {
                        val x = i * step
                        val inZone = if (isOut) x <= mixR else x >= mixL
                        g2.color = if (inZone) Color(207, 207, 207, if (draft.enabled) 210 else 100) else Color(64, 64, 68)
                        val bh = (peaks[i] * laneH * 0.76f).coerceAtLeast(3f)
                        val y = yTop + (laneH - bh) * 0.5f
                        g2.fill(RoundRectangle2D.Float(x + 1f, y, (step - 2f).coerceAtLeast(1.5f), bh, 3f, 3f))
                    }
                }
                drawWave(waveA, 14f, midY - 20f, isOut = true)
                drawWave(waveB, midY + 6f, midY - 20f, isOut = false)

                // Color-coded curves: Volume (Blue), EQ (Yellow), Effects (Purple)
                fun drawCurve(col: Color, sampleY: (Float) -> Pair<Float, Float>) {
                    val pOut = Path2D.Float(); val pIn = Path2D.Float()
                    val steps = 40
                    for (k in 0..steps) {
                        val t = k.toFloat() / steps
                        val x = mixL + mixW * t
                        val (oVal, iVal) = sampleY(t)
                        val yA = 14f + (midY - 24f) * (1f - oVal.coerceIn(0f, 1f))
                        val yB = midY + 10f + (midY - 24f) * (1f - iVal.coerceIn(0f, 1f))
                        if (k == 0) { pOut.moveTo(x, yA); pIn.moveTo(x, yB) }
                        else { pOut.lineTo(x, yA); pIn.lineTo(x, yB) }
                    }
                    g2.color = col
                    g2.stroke = BasicStroke(2.4f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
                    g2.draw(pOut); g2.draw(pIn)
                }

                if (draft.enabled) {
                    drawCurve(Color(92, 169, 248)) { t -> MixStyle.computeGains(t, draft.curve) }
                    if (draft.eqMode != MixEq.OFF) drawCurve(Color(240, 198, 73)) { t -> MixEq.levelsAt(t, draft.eqMode) }
                    if (draft.fxMode != MixFx.OFF) drawCurve(Color(206, 139, 230)) { t -> MixFx.levelsAt(t, draft.fxMode) }
                }

                // Labels
                g2.font = DesktopFonts.themed(11.5f, bold = true, textSample = songA.title)
                g2.color = Color.WHITE
                g2.drawString("A (Out): ${songA.title.take(28)}  [ドラッグで調整]", 12, 24)
                g2.drawString("B (In): ${songB.title.take(28)}  [ドラッグで調整]", 12, (midY + 20f).roundToInt())
            } finally { g2.dispose() }
        }
    }
}
