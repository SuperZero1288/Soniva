package app.soniva.desktop

import app.soniva.AppTheme
import app.soniva.Prefs
import app.soniva.player.CustomEqStore
import app.soniva.player.DseeMode
import app.soniva.player.EqPresets
import app.soniva.player.Player
import app.soniva.ui.ColorMath
import app.soniva.ui.Ic
import java.awt.BasicStroke
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Component
import java.awt.Cursor
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.GridLayout
import java.awt.LinearGradientPaint
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.awt.event.MouseMotionAdapter
import java.awt.geom.Ellipse2D
import java.awt.geom.Path2D
import java.awt.geom.RoundRectangle2D
import javax.swing.BorderFactory
import javax.swing.Box
import javax.swing.BoxLayout
import javax.swing.JComboBox
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JOptionPane
import javax.swing.JPanel
import javax.swing.JTextField
import kotlin.math.abs
import kotlin.math.round
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Full Desktop Equalizer & DSEE studio porting Android Soniva's SettingsScreen Equalizer:
 *  - DSEE toggle + 3 modes (Natural / Clear / Dynamic)
 *  - 12 built-in visual wave-artwork cards + unlimited saved CustomEqStore cards (create / rename / recolor / delete)
 *  - Interactive 10-band Graphic EQ (31 Hz .. 16 kHz, -12..+12 dB) with both per-band drag & horizontal Curve Draw mode
 */
class DesktopEqualizerPanel(private val nav: DesktopNavigator) : JPanel() {
    private val cardsGrid = JPanel(GridLayout(0, 4, 10, 10)).apply { isOpaque = false }
    private val eqCanvas = GraphicEqCanvas()
    private val curveModeChip = SonivaChip("カーブ描画モード", Prefs.eqCurveMode) { toggleCurveMode() }
    private val editorWrap = SonivaCardPanel(largeRadius = true, elevated = true).apply {
        layout = BorderLayout(0, 10)
        border = BorderFactory.createEmptyBorder(14, 16, 14, 16)
    }
    private val editorTitleLbl = JLabel("")
    private val dseeChipsRow = JPanel(FlowLayout(FlowLayout.LEFT, 8, 0)).apply { isOpaque = false }
    private val eqSwitch = SonivaSwitch(Prefs.eqEnabled) { on ->
        Prefs.eqEnabled = on
        Player.refreshAudioEffects()
        eqCanvas.repaint()
        nav.showToast(if (on) "イコライザーをオンにしました" else "イコライザーをオフにしました")
    }
    private val dseeSwitch = SonivaSwitch(Prefs.dseeEnabled) { on ->
        Prefs.dseeEnabled = on
        Player.refreshAudioEffects()
        rebuildDseeChips()
        nav.showToast(if (on) "DSEE 高域補完をオンにしました" else "DSEE をオフにしました")
    }

    init {
        layout = BoxLayout(this, BoxLayout.Y_AXIS)
        isOpaque = false
        buildUi()
        refreshAll()
    }

    private fun buildUi() {
        val s = DesktopTheme.scheme

        // 1) DSEE High-Frequency Restoration card
        val dseeCard = SonivaCardPanel(largeRadius = true, elevated = true).apply {
            layout = BorderLayout(12, 8)
            border = BorderFactory.createEmptyBorder(14, 16, 14, 16)
            alignmentX = Component.LEFT_ALIGNMENT
            maximumSize = Dimension(Int.MAX_VALUE, 114)
            val top = JPanel(BorderLayout()).apply {
                isOpaque = false
                val txt = JPanel().apply {
                    layout = BoxLayout(this, BoxLayout.Y_AXIS); isOpaque = false
                    add(JLabel("DSEE 高域補完").apply {
                        font = DesktopFonts.themed(15f, bold = true, textSample = "DSEE")
                        foreground = s.onSurface.toAwtColor()
                    })
                    add(JLabel("圧縮音源の失われた超高域ハーモニクスと空気感をリアルタイム復元").apply {
                        font = DesktopFonts.themed(12f, textSample = "圧縮")
                        foreground = s.onSurfaceVariant.toAwtColor()
                    })
                }
                add(txt, BorderLayout.CENTER)
                add(dseeSwitch, BorderLayout.EAST)
            }
            add(top, BorderLayout.NORTH)
            add(dseeChipsRow, BorderLayout.CENTER)
        }
        add(dseeCard)
        add(Box.createVerticalStrut(14))

        // 2) Master EQ card header
        val eqHdr = SonivaCardPanel(largeRadius = true, elevated = true).apply {
            layout = BorderLayout(12, 0)
            border = BorderFactory.createEmptyBorder(12, 16, 12, 16)
            alignmentX = Component.LEFT_ALIGNMENT
            maximumSize = Dimension(Int.MAX_VALUE, 68)
            val txt = JPanel().apply {
                layout = BoxLayout(this, BoxLayout.Y_AXIS); isOpaque = false
                add(JLabel("10バンド グラフィックイコライザー").apply {
                    font = DesktopFonts.themed(15f, bold = true, textSample = "イコライザー")
                    foreground = s.onSurface.toAwtColor()
                })
                add(JLabel("64-bit 演算・プリセットカード & 無制限カスタム保存対応").apply {
                    font = DesktopFonts.themed(12f, textSample = "プリセット")
                    foreground = s.onSurfaceVariant.toAwtColor()
                })
            }
            add(txt, BorderLayout.CENTER)
            add(eqSwitch, BorderLayout.EAST)
        }
        add(eqHdr)
        add(Box.createVerticalStrut(12))

        // 3) Interactive 10-band editor
        val edTop = JPanel(BorderLayout(8, 0)).apply {
            isOpaque = false
            editorTitleLbl.font = DesktopFonts.themed(14f, bold = true, textSample = "カスタム")
            editorTitleLbl.foreground = s.onSurface.toAwtColor()
            val edBtns = JPanel(FlowLayout(FlowLayout.RIGHT, 6, 0)).apply {
                isOpaque = false
                add(curveModeChip)
                add(SonivaButton("フラット", SonivaBtnStyle.OUTLINED, compact = true) { resetActiveBandsToFlat() })
            }
            add(editorTitleLbl, BorderLayout.WEST)
            add(edBtns, BorderLayout.EAST)
        }
        editorWrap.alignmentX = Component.LEFT_ALIGNMENT
        editorWrap.maximumSize = Dimension(Int.MAX_VALUE, 286)
        editorWrap.add(edTop, BorderLayout.NORTH)
        editorWrap.add(eqCanvas, BorderLayout.CENTER)
        add(editorWrap)
        add(Box.createVerticalStrut(14))

        // 4) Visual preset + saved custom cards grid
        cardsGrid.alignmentX = Component.LEFT_ALIGNMENT
        add(cardsGrid)
    }

    private fun toggleCurveMode() {
        Prefs.eqCurveMode = !Prefs.eqCurveMode
        curveModeChip.checked = Prefs.eqCurveMode
        eqCanvas.repaint()
    }

    private fun rebuildDseeChips() {
        dseeChipsRow.removeAll()
        listOf(DseeMode.NATURAL, DseeMode.CLEAR, DseeMode.DYNAMIC).forEach { m ->
            dseeChipsRow.add(SonivaChip(DseeMode.label(m), Prefs.dseeEnabled && Prefs.dseeMode == m) {
                Prefs.dseeMode = m
                if (!Prefs.dseeEnabled) { Prefs.dseeEnabled = true; dseeSwitch.checked = true }
                Player.refreshAudioEffects()
                rebuildDseeChips()
            })
        }
        dseeChipsRow.revalidate(); dseeChipsRow.repaint()
    }

    private fun resetActiveBandsToFlat() {
        val zeros = FloatArray(EqPresets.BAND_COUNT)
        val raw = EqPresets.serializeBands(zeros)
        val pid = Prefs.eqPreset
        if (pid <= CustomEqStore.BASE_ID) {
            CustomEqStore.updateBands(pid, raw)
            Prefs.eqCustomBands = raw
        } else {
            val created = CustomEqStore.create("カスタム ${CustomEqStore.list().size + 1}", 0, raw)
            Prefs.eqPreset = created.id
            Prefs.eqCustomBands = raw
        }
        Player.refreshAudioEffects()
        refreshAll()
    }

    fun refreshAll() {
        rebuildDseeChips()
        val pid = Prefs.eqPreset
        val bands = EqPresets.uiBandsFor(pid)
        eqCanvas.setBands(bands)
        editorTitleLbl.text = "現在のカーブ: ${EqPresets.presetName(pid)}" +
            if (EqPresets.isCustomId(pid)) " (ドラッグで編集)" else " (ドラッグで新規カスタム作成)"

        cardsGrid.removeAll()
        // Saved custom cards first, then "+ 新しいカスタム", then 12 built-in presets
        CustomEqStore.list().forEach { entry ->
            cardsGrid.add(buildPresetCard(
                id = entry.id,
                name = entry.name,
                bands = EqPresets.parseBands(entry.bandsRaw),
                accent = EqPresets.customColor(entry.colorIdx),
                isCustom = true,
                customEntry = entry,
            ))
        }
        cardsGrid.add(buildNewCustomCard())
        EqPresets.ALL.forEach { p ->
            cardsGrid.add(buildPresetCard(
                id = p.id,
                name = p.name,
                bands = p.bands,
                accent = p.cardColor,
                isCustom = false,
                customEntry = null,
            ))
        }
        cardsGrid.revalidate(); cardsGrid.repaint()
        revalidate(); repaint()
    }

    private fun buildNewCustomCard(): JComponent {
        val s = DesktopTheme.scheme
        return SonivaCardPanel(elevated = false).apply {
            layout = BorderLayout(0, 6)
            border = BorderFactory.createEmptyBorder(8, 8, 8, 8)
            preferredSize = Dimension(150, 108)
            cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
            add(WaveBanner(FloatArray(10), s.primary, isNew = true), BorderLayout.CENTER)
            add(JLabel("+ 新しいカスタム", JLabel.CENTER).apply {
                font = DesktopFonts.themed(12.5f, bold = true, textSample = "カスタム")
                foreground = s.primary.toAwtColor()
            }, BorderLayout.SOUTH)
            addMouseListener(object : MouseAdapter() {
                override fun mouseClicked(e: MouseEvent) { showCustomMetaDialog(null) }
            })
        }
    }

    private fun buildPresetCard(
        id: Int,
        name: String,
        bands: FloatArray,
        accent: Int,
        isCustom: Boolean,
        customEntry: CustomEqStore.Entry?,
    ): JComponent {
        val s = DesktopTheme.scheme
        val selected = Prefs.eqPreset == id
        return SonivaCardPanel(elevated = selected).apply {
            layout = BorderLayout(0, 6)
            border = BorderFactory.createEmptyBorder(8, 8, 8, 8)
            preferredSize = Dimension(150, 108)
            cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
            fillOverride = if (selected) ColorMath.blend(s.surfaceContainerHigh, accent, 0.24f) else s.surfaceContainer
            add(WaveBanner(bands, accent, isNew = false), BorderLayout.CENTER)
            val footer = JPanel(BorderLayout()).apply {
                isOpaque = false
                add(JLabel(name).apply {
                    font = DesktopFonts.themed(12f, bold = selected, textSample = name)
                    foreground = (if (selected) s.onSurface else s.onSurfaceVariant).toAwtColor()
                }, BorderLayout.CENTER)
                if (isCustom && customEntry != null) {
                    val acts = JPanel(FlowLayout(FlowLayout.RIGHT, 2, 0)).apply {
                        isOpaque = false
                        add(SonivaIconButton(Ic.PALETTE, 22, 13) { showCustomMetaDialog(customEntry) })
                        add(SonivaIconButton(Ic.DELETE, 22, 13) {
                            CustomEqStore.delete(customEntry.id)
                            Player.refreshAudioEffects()
                            refreshAll()
                        })
                    }
                    add(acts, BorderLayout.EAST)
                }
            }
            add(footer, BorderLayout.SOUTH)
            addMouseListener(object : MouseAdapter() {
                override fun mouseClicked(e: MouseEvent) {
                    Prefs.eqPreset = id
                    if (customEntry != null) Prefs.eqCustomBands = customEntry.bandsRaw
                    if (!Prefs.eqEnabled) { Prefs.eqEnabled = true; eqSwitch.checked = true }
                    Player.refreshAudioEffects()
                    refreshAll()
                }
            })
        }
    }

    private fun showCustomMetaDialog(existing: CustomEqStore.Entry?) {
        val nameField = JTextField(existing?.name ?: "マイカスタム ${CustomEqStore.list().size + 1}")
        val colCombo = JComboBox(EqPresets.CUSTOM_PALETTE.map { it.first }.toTypedArray()).apply {
            selectedIndex = existing?.colorIdx ?: 0
        }
        val panel = JPanel(GridLayout(0, 1, 6, 6)).apply {
            add(JLabel("プリセット名:")); add(nameField)
            add(JLabel("カードカラー:")); add(colCombo)
        }
        val res = JOptionPane.showConfirmDialog(
            nav.ownerWindow(), panel,
            if (existing == null) "新しいカスタム EQ" else "カスタム EQ を編集",
            JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE,
        )
        if (res != JOptionPane.OK_OPTION) return
        val name = nameField.text.trim().ifEmpty { "カスタム" }
        val col = colCombo.selectedIndex.coerceAtLeast(0)
        if (existing == null) {
            val curBands = EqPresets.serializeBands(EqPresets.uiBandsFor(Prefs.eqPreset))
            val created = CustomEqStore.create(name, col, curBands)
            Prefs.eqPreset = created.id
            Prefs.eqCustomBands = created.bandsRaw
            if (!Prefs.eqEnabled) { Prefs.eqEnabled = true; eqSwitch.checked = true }
            Player.refreshAudioEffects()
        } else {
            CustomEqStore.updateMeta(existing.id, name, col)
        }
        refreshAll()
    }

    private class WaveBanner(
        private val bands: FloatArray,
        private val accent: Int,
        private val isNew: Boolean,
    ) : JComponent() {
        init { isOpaque = false; preferredSize = Dimension(130, 58) }
        override fun paintComponent(g: Graphics) {
            val g2 = g.create() as Graphics2D
            try {
                g2.enableHq()
                val w = width.toFloat(); val h = height.toFloat()
                if (w <= 4f || h <= 4f) return
                val s = DesktopTheme.scheme
                val effCol = if (AppTheme.isEverything()) s.onSurface else accent
                val rr = RoundRectangle2D.Float(0f, 0f, w, h, 16f, 16f)
                g2.clip(rr)
                g2.color = ColorMath.blend(s.surfaceContainerHighest, effCol, if (s.dark) 0.22f else 0.14f).toAwtColor()
                g2.fill(rr)

                val midY = h * 0.54f
                g2.color = ColorMath.withAlpha(effCol, 0.22f).toAwtColor()
                g2.stroke = BasicStroke(0.8f)
                g2.drawLine(0, midY.roundToInt(), width, midY.roundToInt())

                if (isNew) {
                    val p = Path2D.Float()
                    for (k in 0..24) {
                        val fx = w * k / 24f; val fy = midY + sin(k * 0.42f) * (h * 0.16f)
                        if (k == 0) p.moveTo(fx, fy) else p.lineTo(fx, fy)
                    }
                    g2.color = ColorMath.withAlpha(effCol, 0.38f).toAwtColor()
                    g2.stroke = BasicStroke(1.6f)
                    g2.draw(p)
                    return
                }

                val xs = FloatArray(EqPresets.BAND_COUNT)
                val ys = FloatArray(EqPresets.BAND_COUNT)
                val padX = 6f; val span = (w - padX * 2f).coerceAtLeast(1f)
                for (i in 0 until EqPresets.BAND_COUNT) {
                    xs[i] = padX + span * i / (EqPresets.BAND_COUNT - 1)
                    ys[i] = (midY - (bands[i] / EqPresets.MAX_DB).coerceIn(-1f, 1f) * h * 0.36f).coerceIn(5f, h - 5f)
                }
                val curve = Path2D.Float(); val fill = Path2D.Float()
                curve.moveTo(0f, ys[0]); curve.lineTo(xs[0], ys[0])
                fill.moveTo(0f, h); fill.lineTo(0f, ys[0]); fill.lineTo(xs[0], ys[0])
                for (i in 0 until EqPresets.BAND_COUNT - 1) {
                    val mx = (xs[i] + xs[i + 1]) * 0.5f
                    curve.curveTo(mx, ys[i], mx, ys[i + 1], xs[i + 1], ys[i + 1])
                    fill.curveTo(mx, ys[i], mx, ys[i + 1], xs[i + 1], ys[i + 1])
                }
                curve.lineTo(w, ys.last()); fill.lineTo(w, ys.last()); fill.lineTo(w, h); fill.closePath()
                g2.paint = LinearGradientPaint(
                    0f, 0f, 0f, h, floatArrayOf(0f, 1f),
                    arrayOf(ColorMath.withAlpha(effCol, 0.44f).toAwtColor(), ColorMath.withAlpha(effCol, 0.03f).toAwtColor()),
                )
                g2.fill(fill)
                g2.color = effCol.toAwtColor()
                g2.stroke = BasicStroke(2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
                g2.draw(curve)
            } finally { g2.dispose() }
        }
    }

    private inner class GraphicEqCanvas : JComponent() {
        private val bands = FloatArray(EqPresets.BAND_COUNT)
        private var dragBand = -1

        init {
            isOpaque = false
            preferredSize = Dimension(560, 210)
            cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
            addMouseListener(object : MouseAdapter() {
                override fun mousePressed(e: MouseEvent) {
                    dragBand = bandIndexAt(e.x)
                    applyDrag(e.x, e.y, finished = false)
                }
                override fun mouseReleased(e: MouseEvent) {
                    if (dragBand >= 0) applyDrag(e.x, e.y, finished = true)
                    dragBand = -1
                    repaint()
                }
            })
            addMouseMotionListener(object : MouseMotionAdapter() {
                override fun mouseDragged(e: MouseEvent) {
                    if (Prefs.eqCurveMode) dragBand = bandIndexAt(e.x)
                    if (dragBand >= 0) applyDrag(e.x, e.y, finished = false)
                }
            })
        }

        fun setBands(src: FloatArray) {
            for (i in 0 until EqPresets.BAND_COUNT) bands[i] = src.getOrElse(i) { 0f }
            repaint()
        }

        private fun cLeft() = 38f
        private fun cRight() = (width - 14f).coerceAtLeast(cLeft() + 20f)
        private fun cTop() = 20f
        private fun cBot() = (height - 26f).coerceAtLeast(cTop() + 20f)
        private fun bandX(i: Int) = cLeft() + ((cRight() - cLeft()) / EqPresets.BAND_COUNT) * (i + 0.5f)
        private fun bandIndexAt(x: Int): Int {
            val step = (cRight() - cLeft()) / EqPresets.BAND_COUNT
            return ((x - cLeft()) / step).toInt().coerceIn(0, EqPresets.BAND_COUNT - 1)
        }
        private fun dbToY(db: Float): Float {
            val n = ((EqPresets.MAX_DB - db.coerceIn(EqPresets.MIN_DB, EqPresets.MAX_DB)) / (EqPresets.MAX_DB - EqPresets.MIN_DB)).coerceIn(0f, 1f)
            return cTop() + (cBot() - cTop()) * n
        }
        private fun yToDb(y: Int): Float {
            val n = ((y - cTop()) / (cBot() - cTop())).coerceIn(0f, 1f)
            val raw = EqPresets.MAX_DB - n * (EqPresets.MAX_DB - EqPresets.MIN_DB)
            if (abs(raw) < 0.36f) return 0f
            return (round(raw * 2f) / 2f).coerceIn(EqPresets.MIN_DB, EqPresets.MAX_DB)
        }

        private fun applyDrag(x: Int, y: Int, finished: Boolean) {
            val idx = if (Prefs.eqCurveMode) bandIndexAt(x) else dragBand
            if (idx !in 0 until EqPresets.BAND_COUNT) return
            val db = yToDb(y)
            if (abs(bands[idx] - db) > 0.01f || finished) {
                bands[idx] = db
                val raw = EqPresets.serializeBands(bands)
                if (!Prefs.eqEnabled) { Prefs.eqEnabled = true; eqSwitch.checked = true }
                if (Prefs.eqPreset > CustomEqStore.BASE_ID) {
                    val created = CustomEqStore.create("カスタム ${CustomEqStore.list().size + 1}", 0, raw)
                    Prefs.eqPreset = created.id
                } else {
                    CustomEqStore.updateBands(Prefs.eqPreset, raw)
                }
                Prefs.eqCustomBands = raw
                Player.refreshAudioEffects()
                repaint()
                if (finished) refreshAll()
            }
        }

        override fun paintComponent(g: Graphics) {
            val g2 = g.create() as Graphics2D
            try {
                g2.enableHq()
                val s = DesktopTheme.scheme
                val col = if (Prefs.eqEnabled) EqPresets.cardColorFor(Prefs.eqPreset) else s.onSurfaceVariant
                val l = cLeft(); val r = cRight(); val t = cTop(); val b = cBot()

                // dB gridlines (+12, +6, 0, -6, -12)
                g2.font = DesktopFonts.mono(10f)
                listOf(12f, 6f, 0f, -6f, -12f).forEach { db ->
                    val y = dbToY(db)
                    g2.color = ColorMath.withAlpha(s.onSurface, if (db == 0f) 0.25f else 0.08f).toAwtColor()
                    g2.stroke = BasicStroke(if (db == 0f) 1.2f else 0.8f)
                    g2.drawLine(l.roundToInt(), y.roundToInt(), r.roundToInt(), y.roundToInt())
                    g2.color = s.onSurfaceVariant.toAwtColor()
                    val txt = if (db > 0) "+${db.toInt()}" else "${db.toInt()}"
                    g2.drawString(txt, 6, y.roundToInt() + 4)
                }

                val xs = FloatArray(EqPresets.BAND_COUNT) { bandX(it) }
                val ys = FloatArray(EqPresets.BAND_COUNT) { dbToY(bands[it]) }

                // Vertical tracks & active stems
                val zeroY = dbToY(0f)
                for (i in 0 until EqPresets.BAND_COUNT) {
                    g2.color = ColorMath.withAlpha(s.onSurface, 0.10f).toAwtColor()
                    g2.stroke = BasicStroke(4f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
                    g2.drawLine(xs[i].roundToInt(), t.roundToInt(), xs[i].roundToInt(), b.roundToInt())
                    g2.color = ColorMath.withAlpha(col, 0.55f).toAwtColor()
                    g2.drawLine(xs[i].roundToInt(), zeroY.roundToInt(), xs[i].roundToInt(), ys[i].roundToInt())
                }

                // Smooth frequency curve + gradient fill
                val curve = Path2D.Float(); val fill = Path2D.Float()
                curve.moveTo(xs[0], ys[0])
                fill.moveTo(xs[0], zeroY); fill.lineTo(xs[0], ys[0])
                for (i in 0 until EqPresets.BAND_COUNT - 1) {
                    val mx = (xs[i] + xs[i + 1]) * 0.5f
                    curve.curveTo(mx, ys[i], mx, ys[i + 1], xs[i + 1], ys[i + 1])
                    fill.curveTo(mx, ys[i], mx, ys[i + 1], xs[i + 1], ys[i + 1])
                }
                fill.lineTo(xs.last(), zeroY); fill.closePath()
                g2.paint = LinearGradientPaint(
                    0f, t, 0f, b, floatArrayOf(0f, 1f),
                    arrayOf(ColorMath.withAlpha(col, 0.32f).toAwtColor(), ColorMath.withAlpha(col, 0.04f).toAwtColor()),
                )
                g2.fill(fill)
                g2.color = col.toAwtColor()
                g2.stroke = BasicStroke(2.6f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
                g2.draw(curve)

                // Thumbs & frequency labels
                g2.font = DesktopFonts.mono(10.5f)
                val fm = g2.fontMetrics
                for (i in 0 until EqPresets.BAND_COUNT) {
                    val active = i == dragBand
                    val rad = if (active) 7.5f else 5.5f
                    if (active) {
                        g2.color = ColorMath.withAlpha(col, 0.28f).toAwtColor()
                        g2.fill(Ellipse2D.Float(xs[i] - 13f, ys[i] - 13f, 26f, 26f))
                    }
                    g2.color = col.toAwtColor()
                    g2.fill(Ellipse2D.Float(xs[i] - rad, ys[i] - rad, rad * 2f, rad * 2f))
                    val lbl = EqPresets.LABELS[i]
                    g2.color = (if (active) s.onSurface else s.onSurfaceVariant).toAwtColor()
                    g2.drawString(lbl, (xs[i] - fm.stringWidth(lbl) * 0.5f).roundToInt(), height - 6)
                    if (active) {
                        val dbTxt = String.format("%+.1f dB", bands[i])
                        g2.color = s.onSurface.toAwtColor()
                        g2.drawString(dbTxt, (xs[i] - fm.stringWidth(dbTxt) * 0.5f).roundToInt().coerceIn(4, width - 56), 14)
                    }
                }
            } finally { g2.dispose() }
        }
    }
}
