package app.soniva.desktop

import app.soniva.AppTheme
import app.soniva.PlayerTheme
import app.soniva.Prefs
import app.soniva.SonivaRuntime
import app.soniva.SpectrumParams
import app.soniva.WaveformPos
import app.soniva.model.CamelotKey
import app.soniva.model.SetlistStore
import app.soniva.model.Shelf
import app.soniva.model.Song
import app.soniva.model.TrackSource
import app.soniva.net.LocalLyricsStore
import app.soniva.net.LyricsResult
import app.soniva.net.SoundCloud
import app.soniva.net.YTM
import app.soniva.player.PState
import app.soniva.player.Player
import app.soniva.player.Repeat
import app.soniva.player.SpectrumMath
import app.soniva.player.SpectrumTap
import app.soniva.player.WaveformMath
import app.soniva.ui.ColorMath
import app.soniva.ui.Ic
import app.soniva.ui.Scheme
import app.soniva.ui.lerp
import java.awt.AlphaComposite
import java.awt.BasicStroke
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Component
import java.awt.Cursor
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Font
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.LinearGradientPaint
import java.awt.Toolkit
import java.awt.datatransfer.StringSelection
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.awt.event.MouseMotionAdapter
import java.awt.geom.Ellipse2D
import java.awt.geom.Path2D
import java.awt.geom.RoundRectangle2D
import java.awt.image.BufferedImage
import javax.swing.BorderFactory
import javax.swing.Box
import javax.swing.BoxLayout
import javax.swing.JComponent
import javax.swing.JFileChooser
import javax.swing.JLabel
import javax.swing.JMenuItem
import javax.swing.JOptionPane
import javax.swing.JPanel
import javax.swing.JPopupMenu
import javax.swing.SwingConstants
import javax.swing.filechooser.FileNameExtensionFilter
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Faithful Java2D port of Android's [AudioSpectrumRenderer.drawUpwardBars]:
 * 60fps wide-backdrop upward bars with 3-tap shutter motion-blur trails, Linear/Center/Mirror layouts,
 * center-out bloom reveal, and theme-native Material / Solid / Lean / Everything palette.
 */
class DesktopAudioSpectrum : JComponent() {
    private val pcmWin = FloatArray(SpectrumMath.FFT_SIZE)
    private val fftRe = FloatArray(SpectrumMath.FFT_SIZE)
    private val fftIm = FloatArray(SpectrumMath.FFT_SIZE)
    private val logBands = FloatArray(SpectrumMath.MAX_BANDS)
    private val arranged = FloatArray(SpectrumMath.MAX_BANDS)
    private val smoothed = FloatArray(SpectrumMath.MAX_BANDS)
    private val scratch = FloatArray(SpectrumMath.MAX_BANDS)
    private val trail1 = FloatArray(SpectrumMath.MAX_BANDS)
    private val trail2 = FloatArray(SpectrumMath.MAX_BANDS)
    private val trail3 = FloatArray(SpectrumMath.MAX_BANDS)
    private val agcPeak = floatArrayOf(0.14f)

    private var activeCount = Prefs.spectrumDensity.coerceIn(16, SpectrumMath.MAX_BANDS)
    private var simTimeSec = 0f
    private var lastNs = System.nanoTime()
    var revealProgress: Float = 1f
    var activeScheme: Scheme = DesktopTheme.buildPlayerScheme()

    init { isOpaque = false }

    fun stepFrame() {
        if (!Prefs.spectrumEnabled) return
        val now = System.nanoTime()
        val dt = ((now - lastNs) / 1e9f).coerceIn(0.004f, 0.08f)
        lastNs = now
        simTimeSec += dt

        val want = Prefs.spectrumDensity.coerceIn(16, SpectrumMath.MAX_BANDS)
        if (want != activeCount) {
            SpectrumParams.resampleBands(smoothed, activeCount, smoothed, want, scratch)
            SpectrumParams.resampleBands(trail1, activeCount, trail1, want, scratch)
            SpectrumParams.resampleBands(trail2, activeCount, trail2, want, scratch)
            SpectrumParams.resampleBands(trail3, activeCount, trail3, want, scratch)
            activeCount = want
        }

        if (Player.isPlaying) {
            val sr = SpectrumTap.readSpeakerWindow(pcmWin, SpectrumMath.FFT_SIZE)
            if (sr > 0) {
                SpectrumMath.fftLogBands(pcmWin, sr, fftRe, fftIm, logBands, activeCount, agcPeak)
            } else {
                val wf = Player.currentWaveform
                val posE = if (wf != null && wf.isNotEmpty() && Player.duration > 0L) {
                    val idx = ((Player.position.toFloat() / Player.duration.toFloat()).coerceIn(0f, 1f) * (wf.size - 1)).roundToInt()
                    wf[idx].coerceIn(0.22f, 1f)
                } else 0.72f
                SpectrumMath.syntheticLogBands(simTimeSec, posE, logBands, activeCount)
            }
            SpectrumMath.arrangeLayout(logBands, Prefs.spectrumLayout, arranged, activeCount)
        } else {
            for (i in 0 until activeCount) arranged[i] = 0f
        }
        SpectrumMath.smoothStep(smoothed, arranged, dt, Prefs.spectrumSmoothPct, activeCount, scratch)
        if (Prefs.spectrumMotionBlur) {
            SpectrumMath.stepMotionTrails(smoothed, trail1, trail2, trail3, dt, activeCount)
        }
        repaint()
    }

    override fun paintComponent(g: Graphics) {
        if (!Prefs.spectrumEnabled || width <= 4 || height <= 4) return
        val g2 = g.create() as Graphics2D
        try {
            g2.enableHq()
            val w = width.toFloat(); val h = height.toFloat()
            val rev = revealProgress.coerceIn(0f, 1f)
            val a = SpectrumParams.opacityScale(Prefs.spectrumOpacity).coerceIn(0f, 1f)
            if (rev <= 0.005f || a <= 0.005f) return

            val s = activeScheme
            val isEv = PlayerTheme.isEverythingArt() || PlayerTheme.isEverythingCtrl()
            val isLean = PlayerTheme.isLeanCtrl()
            val isSolid = PlayerTheme.isSolidCtrl()
            val fgInk = if (s.dark) 0xFFFFFFFF.toInt() else s.onSurface
            val baseCol = when {
                isEv || isLean -> fgInk
                isSolid -> ColorMath.blend(fgInk, s.primary, 0.36f)
                else -> s.primary
            }
            val tipCol = when {
                isEv -> ColorMath.blend(fgInk, Scheme.NOTHING_RED, 0.35f)
                isLean -> fgInk
                else -> ColorMath.blend(baseCol, 0xFFFFFFFF.toInt(), if (s.dark) 0.24f else 0.08f)
            }

            val n = activeCount
            val pitch = w / n
            val barW = (pitch * SpectrumParams.barWidthRatio(Prefs.spectrumGap)).coerceAtLeast(1.5f)
            val capR = if (isLean) 0f else if (isEv) barW * 0.25f else barW * 0.5f
            val minBarH = min(2.5f, h * 0.08f)
            val effH = (h * SpectrumParams.heightScale(Prefs.spectrumHeight)).coerceIn(minBarH * 2f, h)
            val gradTop = (h - effH).coerceAtLeast(0f)
            g2.clipRect(0, 0, width, height)

            fun drawLayer(bands: FloatArray, echoAlpha: Float, widthExpand: Float, isPrimary: Boolean) {
                val bw = barW * widthExpand
                val cr = capR * widthExpand
                val topA = (if (isPrimary) 0.94f else 0.72f * echoAlpha) * a
                val midA = (if (isPrimary) 0.78f else 0.42f * echoAlpha) * a
                val botA = (if (isPrimary) 0.88f else 0.14f * echoAlpha) * a
                g2.paint = LinearGradientPaint(
                    0f, gradTop, 0f, h,
                    floatArrayOf(0f, 0.52f, 1f),
                    arrayOf(
                        ColorMath.withAlpha(tipCol, topA).toAwtColor(),
                        ColorMath.withAlpha(baseCol, midA).toAwtColor(),
                        ColorMath.withAlpha(baseCol, botA).toAwtColor(),
                    ),
                )
                for (i in 0 until n) {
                    val bRev = SpectrumMath.barRevealScale(i, n, rev)
                    if (bRev <= 0.005f) continue
                    val v = (if (isPrimary) smoothed[i] else maxOf(smoothed[i], bands[i])).coerceIn(0f, 1f)
                    val t = (i + 0.5f) / n
                    val edgeSoft = min(t / 0.04f, (1f - t) / 0.04f).coerceIn(0.45f, 1f)
                    val bh = (minBarH + v * (effH - minBarH) * edgeSoft).coerceIn(minBarH, effH) * bRev
                    val cx = t * w
                    if (cr > 0.5f) {
                        g2.fill(RoundRectangle2D.Float(cx - bw * 0.5f, h - bh, bw, bh + cr, cr * 2f, cr * 2f))
                    } else {
                        g2.fillRect((cx - bw * 0.5f).roundToInt(), (h - bh).roundToInt(), bw.roundToInt().coerceAtLeast(1), bh.roundToInt() + 2)
                    }
                }
            }

            if (Prefs.spectrumMotionBlur) {
                drawLayer(trail3, 0.22f, 1.18f, isPrimary = false)
                drawLayer(trail2, 0.34f, 1.10f, isPrimary = false)
                drawLayer(trail1, 0.48f, 1.04f, isPrimary = false)
            }
            drawLayer(smoothed, 1f, 1f, isPrimary = true)
        } finally { g2.dispose() }
    }
}

/**
 * Interactive Now Playing Seekbar supporting:
 *  - Material 3 Expressive animated sinusoidal wave (when playing & Material controls active)
 *  - Solid / Lean / Everything theme-native precision tracks
 *  - Optional Loudness Waveform overlay ([Prefs.seekWaveform], [WaveformPos.UPPER / LOWER / BOTH])
 */
class DesktopSeekBar(private val onSeekMs: (Long) -> Unit) : JComponent() {
    var posMs: Long = 0L
    var durMs: Long = 0L
    var bufFrac: Float = 0f
    var activeScheme: Scheme = DesktopTheme.buildPlayerScheme()

    private var dragging = false
    private var dragFrac = 0f
    private var hoverX = -1
    private var wavePhase = 0f

    init {
        isOpaque = false
        preferredSize = Dimension(320, 40)
        cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
        addMouseListener(object : MouseAdapter() {
            override fun mousePressed(e: MouseEvent) {
                if (durMs <= 0L) return
                dragging = true
                dragFrac = fracAt(e.x)
                repaint()
            }
            override fun mouseReleased(e: MouseEvent) {
                if (dragging && durMs > 0L) {
                    val f = fracAt(e.x)
                    dragging = false
                    onSeekMs((durMs * f).toLong())
                }
                dragging = false
                repaint()
            }
            override fun mouseExited(e: MouseEvent) { hoverX = -1; repaint() }
        })
        addMouseMotionListener(object : MouseMotionAdapter() {
            override fun mouseDragged(e: MouseEvent) {
                if (dragging) { dragFrac = fracAt(e.x); hoverX = e.x; repaint() }
            }
            override fun mouseMoved(e: MouseEvent) { hoverX = e.x; repaint() }
        })
    }

    private fun fracAt(x: Int): Float {
        val pad = 10f
        return ((x - pad) / (width - pad * 2f).coerceAtLeast(1f)).coerceIn(0f, 1f)
    }

    fun tick(pos: Long, dur: Long, buf: Float) {
        posMs = pos; durMs = dur; bufFrac = buf
        if (Player.isPlaying) wavePhase = (wavePhase + 0.14f) % (2f * PI.toFloat())
        repaint()
    }

    override fun paintComponent(g: Graphics) {
        val g2 = g.create() as Graphics2D
        try {
            g2.enableHq()
            val pad = 10f
            val left = pad
            val right = (width - pad).coerceAtLeast(left + 2f)
            val span = right - left
            val cy = height * 0.54f
            val frac = if (dragging) dragFrac else if (durMs > 0L) (posMs.toFloat() / durMs).coerceIn(0f, 1f) else 0f
            val thumbX = left + span * frac

            val s = activeScheme
            val ctrl = Prefs.playerCtrlTheme
            val fg = if (s.dark) 0xFFFFFFFF.toInt() else s.onSurface
            val activeCol = when (ctrl) {
                PlayerTheme.EVERYTHING -> Scheme.NOTHING_RED
                PlayerTheme.SOLID, PlayerTheme.LEAN -> fg
                else -> s.primary
            }
            val trackBg = ColorMath.withAlpha(fg, if (s.dark) 0.18f else 0.14f)
            val bufCol = ColorMath.withAlpha(activeCol, 0.30f)

            val wf = if (Prefs.seekWaveform) Player.currentWaveform else null
            if (wf != null && wf.isNotEmpty()) {
                val bins = wf.size
                val pitch = span / bins
                val bw = (pitch * 0.62f).coerceAtLeast(1.8f)
                val maxH = height * 0.42f
                val wfPos = Prefs.seekWaveformPos
                for (i in 0 until bins) {
                    val x = left + i * pitch
                    val played = (x + bw * 0.5f) <= thumbX
                    g2.color = (if (played) activeCol else trackBg).toAwtColor()
                    val amp = (wf[i].coerceIn(0.08f, 1f) * maxH).coerceAtLeast(2f)
                    when (wfPos) {
                        WaveformPos.UPPER -> g2.fill(RoundRectangle2D.Float(x, cy - amp, bw, amp, bw, bw))
                        WaveformPos.LOWER -> g2.fill(RoundRectangle2D.Float(x, cy, bw, amp, bw, bw))
                        else -> g2.fill(RoundRectangle2D.Float(x, cy - amp * 0.8f, bw, amp * 1.6f, bw, bw))
                    }
                }
            } else {
                val trackH = when (ctrl) {
                    PlayerTheme.LEAN -> 2.5f
                    PlayerTheme.SOLID -> 5f
                    PlayerTheme.EVERYTHING -> 3.5f
                    else -> 4.5f
                }
                g2.color = trackBg.toAwtColor()
                g2.fill(RoundRectangle2D.Float(left, cy - trackH * 0.5f, span, trackH, trackH, trackH))
                if (bufFrac > 0.01f) {
                    g2.color = bufCol.toAwtColor()
                    g2.fill(RoundRectangle2D.Float(left, cy - trackH * 0.5f, span * bufFrac.coerceIn(0f, 1f), trackH, trackH, trackH))
                }
                if (ctrl == PlayerTheme.MATERIAL && Player.isPlaying && thumbX > left + 6f) {
                    // M3 Expressive sinusoidal animated playing wave!
                    val path = Path2D.Float()
                    val amp = 3.0f
                    val step = 2.5f
                    var x = left
                    path.moveTo(x, cy)
                    while (x <= thumbX) {
                        val edgeFade = min((x - left) / 14f, (thumbX - x) / 10f).coerceIn(0f, 1f)
                        val y = cy + sin((x - left) * 0.22f - wavePhase) * amp * edgeFade
                        path.lineTo(x, y)
                        x += step
                    }
                    g2.color = activeCol.toAwtColor()
                    g2.stroke = BasicStroke(3.2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
                    g2.draw(path)
                } else {
                    g2.color = activeCol.toAwtColor()
                    g2.fill(RoundRectangle2D.Float(left, cy - trackH * 0.5f, (thumbX - left).coerceAtLeast(trackH), trackH, trackH, trackH))
                }
            }

            // Thumb styled per Control theme
            when (ctrl) {
                PlayerTheme.MATERIAL -> {
                    g2.color = activeCol.toAwtColor()
                    val th = if (dragging) 20f else 16f
                    g2.fill(RoundRectangle2D.Float(thumbX - 2.5f, cy - th * 0.5f, 5f, th, 4f, 4f))
                }
                PlayerTheme.SOLID -> {
                    val d = if (dragging || hoverX >= 0) 13f else 9f
                    g2.color = Color.WHITE
                    g2.fill(Ellipse2D.Float(thumbX - d * 0.5f, cy - d * 0.5f, d, d))
                }
                PlayerTheme.LEAN -> {
                    val d = if (dragging) 12f else 9f
                    g2.color = fg.toAwtColor()
                    g2.fill(Ellipse2D.Float(thumbX - d * 0.5f, cy - d * 0.5f, d, d))
                }
                PlayerTheme.EVERYTHING -> {
                    g2.color = Scheme.NOTHING_RED.toAwtColor()
                    g2.fill(RoundRectangle2D.Float(thumbX - 3f, cy - 8f, 6f, 16f, 3f, 3f))
                }
            }

            // Hover seek preview timestamp
            if ((hoverX in left.toInt()..right.toInt()) && durMs > 0L) {
                val hf = fracAt(hoverX)
                val ts = fmtTimeMs((durMs * hf).toLong())
                g2.font = DesktopFonts.mono(10.5f)
                val fm = g2.fontMetrics
                val tx = (hoverX - fm.stringWidth(ts) / 2).coerceIn(4, width - fm.stringWidth(ts) - 4)
                g2.color = ColorMath.withAlpha(fg, 0.78f).toAwtColor()
                g2.drawString(ts, tx, (cy - 12f).roundToInt().coerceAtLeast(11))
            }
        } finally { g2.dispose() }
    }
}

/** Persistent bottom Mini Player bar (replaces basic MVP footer; click expands Full Now Playing!). */
class DesktopMiniPlayerBar(
    private val nav: DesktopNavigator,
    private val onToggleMiniWindow: () -> Unit,
) : JPanel(BorderLayout(12, 0)) {
    private val art = SonivaArtBox(46, radiusPx = 10f)
    private val titleLbl = JLabel("再生していません")
    private val subLbl = JLabel("曲を選択して再生")
    private val bpmLbl = JLabel("")
    private val timeLbl = JLabel("0:00 / 0:00")
    private val prevBtn = SonivaIconButton(Ic.PREV, 34, 18) { Player.previous() }
    private val playBtn = SonivaIconButton(Ic.PLAY, 40, 22, SonivaIconStyle.FILLED) { Player.toggle() }
    private val nextBtn = SonivaIconButton(Ic.NEXT, 34, 18) { Player.next() }
    private val volSlider = SonivaSlider(100, 0, 100, 1) { v -> Player.setMasterVolume(v / 100f) }
    private val miniWinBtn = SonivaIconButton(Ic.OPEN_IN_NEW, 32, 16) { onToggleMiniWindow() }
    private val expandBtn = SonivaIconButton(Ic.UP, 32, 18) { nav.openNowPlaying(-1) }
    private var progressFrac = 0f
    private var lastArtUrl: String? = null

    init {
        isOpaque = false
        preferredSize = Dimension(400, 74)
        border = BorderFactory.createEmptyBorder(10, 16, 10, 16)
        cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)

        val left = JPanel(BorderLayout(12, 0)).apply {
            isOpaque = false
            preferredSize = Dimension(300, 50)
            val txt = JPanel().apply {
                layout = BoxLayout(this, BoxLayout.Y_AXIS)
                isOpaque = false
                add(Box.createVerticalGlue())
                add(titleLbl)
                add(subLbl)
                add(Box.createVerticalGlue())
            }
            add(art, BorderLayout.WEST)
            add(txt, BorderLayout.CENTER)
        }
        val center = JPanel(FlowLayout(FlowLayout.CENTER, 8, 6)).apply {
            isOpaque = false
            add(prevBtn); add(playBtn); add(nextBtn)
        }
        val right = JPanel(FlowLayout(FlowLayout.RIGHT, 8, 8)).apply {
            isOpaque = false
            volSlider.preferredSize = Dimension(96, 26)
            miniWinBtn.toolTipText = "ミニプレーヤーウィンドウ (最前面)"
            expandBtn.toolTipText = "フルプレーヤーを開く"
            add(bpmLbl); add(timeLbl); add(volSlider); add(miniWinBtn); add(expandBtn)
        }
        add(left, BorderLayout.WEST)
        add(center, BorderLayout.CENTER)
        add(right, BorderLayout.EAST)

        val expandClick = object : MouseAdapter() {
            override fun mouseClicked(e: MouseEvent) {
                if (Player.current != null) nav.openNowPlaying(-1)
            }
        }
        addMouseListener(expandClick)
        left.addMouseListener(expandClick)
        art.addMouseListener(expandClick)
        applyTheme()
    }

    fun applyTheme() {
        val s = DesktopTheme.scheme
        titleLbl.font = DesktopFonts.themed(13.5f, bold = true, textSample = titleLbl.text)
        titleLbl.foreground = s.onSurface.toAwtColor()
        subLbl.font = DesktopFonts.themed(11.5f, textSample = subLbl.text)
        subLbl.foreground = s.onSurfaceVariant.toAwtColor()
        bpmLbl.font = DesktopFonts.mono(11f)
        bpmLbl.foreground = s.primary.toAwtColor()
        timeLbl.font = DesktopFonts.mono(11f)
        timeLbl.foreground = s.onSurfaceVariant.toAwtColor()
        playBtn.customContainer = s.primary
        playBtn.customTint = s.onPrimary
        repaint()
    }

    fun syncState() {
        val song = Player.current
        titleLbl.text = song?.title ?: "再生していません"
        subLbl.text = when {
            Player.state == PState.ERROR -> "エラー: ${Player.error ?: "再生失敗"}"
            Player.state == PState.LOADING -> "読み込み中…"
            Player.isCrossfading -> "Mix クロスフェード中…"
            song != null -> song.artistText.ifBlank { TrackSource.playerChipLabel(song) }
            else -> "曲を選択して再生"
        }
        playBtn.iconPath = if (Player.isPlaying) Ic.PAUSE else Ic.PLAY
        val bpm = Player.currentBpm
        bpmLbl.text = if (bpm != null) "${bpm.bpmAt(Player.position).roundToInt()} BPM" else ""
        if (song?.thumb != lastArtUrl) {
            lastArtUrl = song?.thumb
            art.onImageLoaded = { img ->
                if (img != null && Prefs.dynamicPlayer) {
                    DesktopTheme.setAdaptiveSeed(DesktopImageLoader.extractSeed(img))
                }
            }
            art.load(song?.thumb, 128)
        }
        applyTheme()
    }

    fun tickTime() {
        val pos = Player.position; val dur = Player.duration
        timeLbl.text = "${fmtTimeMs(pos)} / ${fmtTimeMs(dur)}"
        val nf = if (dur > 0L) (pos.toFloat() / dur).coerceIn(0f, 1f) else 0f
        if (kotlin.math.abs(nf - progressFrac) > 0.001f) {
            progressFrac = nf
            repaint()
        }
    }

    override fun paintComponent(g: Graphics) {
        val g2 = g.create() as Graphics2D
        try {
            g2.enableHq()
            val s = DesktopTheme.scheme
            val rad = DesktopTheme.cardRadius(true).toDouble() * 2.0
            val rr = RoundRectangle2D.Double(8.0, 2.0, width - 16.0, height - 6.0, rad, rad)
            g2.color = DesktopTheme.frostTint(s).toAwtColor()
            g2.fill(rr)
            if (DesktopTheme.everythingAppP > 0.2f || DesktopTheme.graphiteAppP > 0.2f) {
                g2.color = ColorMath.withAlpha(s.outlineVariant, 0.45f).toAwtColor()
                g2.stroke = BasicStroke(1f)
                g2.draw(rr)
            }
            // Sleek hairline progress bar along bottom edge of mini pill
            val barL = 24.0; val barW = (width - 48.0).coerceAtLeast(10.0)
            g2.color = ColorMath.withAlpha(s.onSurface, 0.10f).toAwtColor()
            g2.fill(RoundRectangle2D.Double(barL, height - 7.0, barW, 2.5, 2.5, 2.5))
            if (progressFrac > 0.002f) {
                g2.color = (if (AppTheme.isEverything()) Scheme.NOTHING_RED else s.primary).toAwtColor()
                g2.fill(RoundRectangle2D.Double(barL, height - 7.0, barW * progressFrac, 2.5, 2.5, 2.5))
            }
        } finally { g2.dispose() }
    }
}

/**
 * Full-Screen Now Playing Overlay porting Android Soniva's PlayerView:
 *  - Independent 4 Artwork themes (Material / Solid / Lean / Everything) x 4 Control themes
 *  - 60fps Wide-Backdrop Audio Spectrum with 3-tap motion-blur trails
 *  - Wavy / Loudness Waveform Seekbar, Crossfade Dual-Jacket HUD, Live BPM & Output Device Switcher
 *  - Synced & Plain Lyrics (Subeana GenZenGothicKai + click-to-seek + local .lrc/.txt import/delete)
 *  - Interactive Queue (reorder/remove/save-as-Setlist) & Related tracks tab
 */
class DesktopNowPlayingOverlay(
    private val nav: DesktopNavigator,
    private val onClose: () -> Unit,
) : JPanel(BorderLayout()) {
    private var playerScheme: Scheme = DesktopTheme.buildPlayerScheme()
    private val spectrum = DesktopAudioSpectrum()
    private val artBox = SonivaArtBox(300, radiusPx = 22f)
    private val outArtBox = SonivaArtBox(120, radiusPx = 14f)
    private val titleLbl = JLabel("再生していません")
    private val artistLbl = JLabel("")
    private val xfBanner = JLabel("")
    private val seekBar = DesktopSeekBar { ms -> Player.seekTo(ms) }
    private val posLbl = JLabel("0:00")
    private val durLbl = JLabel("0:00")

    private val likeBtn = SonivaIconButton(Ic.FAV_O, 36, 20) { toggleLike() }
    private val addSlBtn = SonivaIconButton(Ic.PLAYLIST_ADD, 36, 20) { addCurrentToSetlist() }
    private val shareBtn = SonivaIconButton(Ic.SHARE, 36, 18) { copyCurrentLink() }
    private val fxBtn = SonivaIconButton(Ic.EQUALIZER, 36, 20) { onClose(); nav.showSettings(2) }
    private val closeBtn = SonivaIconButton(Ic.DOWN, 38, 22) { onClose() }

    private val shuffleBtn = SonivaIconButton(Ic.SHUFFLE, 40, 20) { Player.toggleShuffle() }
    private val prevBtn = SonivaIconButton(Ic.PREV, 48, 24, SonivaIconStyle.TONAL) { Player.previous() }
    private val playBtn = SonivaIconButton(Ic.PLAY, 62, 30, SonivaIconStyle.FILLED) { Player.toggle() }
    private val nextBtn = SonivaIconButton(Ic.NEXT, 48, 24, SonivaIconStyle.TONAL) { Player.next() }
    private val repeatBtn = SonivaIconButton(Ic.REPEAT, 40, 20) { Player.cycleRepeat() }

    private val deviceBtn = SonivaButton("システム既定", SonivaBtnStyle.OUTLINED, Ic.SPEAKER, compact = true) { showOutputDevicePopup() }
    private val bpmChipBtn = SonivaButton("BPM —", SonivaBtnStyle.OUTLINED, Ic.SPARKLE, compact = true) { showBpmInfoToast() }
    private val sourceChipLbl = JLabel("YTM")

    private val rightTabRow = JPanel(FlowLayout(FlowLayout.LEFT, 8, 0)).apply { isOpaque = false }
    private val rightBody = JPanel().apply { layout = BoxLayout(this, BoxLayout.Y_AXIS); isOpaque = false }
    private val rightScroll = SonivaScrollPane(rightBody)

    private var rightTab = 1 // 0 Queue, 1 Lyrics, 2 Related
    private var backdropUrl: String? = null
    private var rawArtImg: BufferedImage? = null
    private var matBackdrop: BufferedImage? = null
    private var solidBackdrop: BufferedImage? = null
    private var nothingBackdrop: BufferedImage? = null
    private var nothingBackdropDark = true
    private var lastLyricsRef: LyricsResult? = null
    private var lastActiveLyricIdx = -1
    private var lyricLineLabels = ArrayList<JLabel>()
    private var lastRelatedVid: String? = null
    private var cachedRelated: List<Shelf> = emptyList()

    init {
        isOpaque = true
        buildUi()
        applyStyles()
    }

    fun selectTab(tab: Int) {
        if (tab in 0..2) {
            rightTab = tab
            rebuildRightTabStrip()
            rebuildRightContent()
        }
    }

    private fun buildUi() {
        val topBar = JPanel(BorderLayout()).apply {
            isOpaque = false
            border = BorderFactory.createEmptyBorder(14, 18, 8, 18)
            val left = JPanel(FlowLayout(FlowLayout.LEFT, 8, 0)).apply {
                isOpaque = false
                add(closeBtn)
                add(JLabel("再生中").apply {
                    font = DesktopFonts.themed(15f, bold = true, textSample = "再生中")
                    foreground = Color.WHITE
                })
            }
            val right = JPanel(FlowLayout(FlowLayout.RIGHT, 8, 0)).apply {
                isOpaque = false
                fxBtn.toolTipText = "DSEE / イコライザー設定"
                add(SonivaButton("外観切替", SonivaBtnStyle.OUTLINED, Ic.PALETTE, compact = true) { cyclePlayerThemeQuick() })
                add(fxBtn)
            }
            add(left, BorderLayout.WEST)
            add(right, BorderLayout.EAST)
        }

        // Left: Jacket + Metadata + Chips + Seek + Transport
        val leftCol = JPanel().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            isOpaque = false
            border = BorderFactory.createEmptyBorder(8, 36, 28, 24)
            preferredSize = Dimension(460, 560)
        }

        val artStage = JPanel(FlowLayout(FlowLayout.CENTER, 14, 4)).apply {
            isOpaque = false
            alignmentX = Component.CENTER_ALIGNMENT
            outArtBox.isVisible = false
            add(outArtBox)
            add(artBox)
        }
        leftCol.add(Box.createVerticalGlue())
        leftCol.add(artStage)
        leftCol.add(Box.createVerticalStrut(10))

        xfBanner.alignmentX = Component.CENTER_ALIGNMENT
        xfBanner.isVisible = false
        leftCol.add(xfBanner)
        leftCol.add(Box.createVerticalStrut(8))

        val titleRow = JPanel(BorderLayout(8, 0)).apply {
            isOpaque = false
            alignmentX = Component.CENTER_ALIGNMENT
            maximumSize = Dimension(420, 58)
            val meta = JPanel().apply {
                layout = BoxLayout(this, BoxLayout.Y_AXIS)
                isOpaque = false
                artistLbl.cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
                artistLbl.addMouseListener(object : MouseAdapter() {
                    override fun mouseClicked(e: MouseEvent) {
                        val ar = Player.current?.artists?.firstOrNull { !it.id.isNullOrEmpty() } ?: return
                        onClose()
                        nav.showBrowse(ar.id!!, null, ar.name, Player.current?.thumb)
                    }
                })
                add(titleLbl); add(Box.createVerticalStrut(2)); add(artistLbl)
            }
            val acts = JPanel(FlowLayout(FlowLayout.RIGHT, 2, 4)).apply {
                isOpaque = false
                add(likeBtn); add(addSlBtn); add(shareBtn)
            }
            add(meta, BorderLayout.CENTER)
            add(acts, BorderLayout.EAST)
        }
        leftCol.add(titleRow)
        leftCol.add(Box.createVerticalStrut(10))

        val chipsRow = JPanel(FlowLayout(FlowLayout.LEFT, 8, 2)).apply {
            isOpaque = false
            alignmentX = Component.CENTER_ALIGNMENT
            maximumSize = Dimension(420, 40)
            sourceChipLbl.border = BorderFactory.createEmptyBorder(4, 10, 4, 10)
            add(deviceBtn); add(bpmChipBtn); add(sourceChipLbl)
        }
        leftCol.add(chipsRow)
        leftCol.add(Box.createVerticalStrut(8))

        seekBar.alignmentX = Component.CENTER_ALIGNMENT
        seekBar.maximumSize = Dimension(420, 44)
        leftCol.add(seekBar)

        val timeRow = JPanel(BorderLayout()).apply {
            isOpaque = false
            alignmentX = Component.CENTER_ALIGNMENT
            maximumSize = Dimension(420, 20)
            border = BorderFactory.createEmptyBorder(0, 10, 0, 10)
            add(posLbl, BorderLayout.WEST)
            add(durLbl, BorderLayout.EAST)
        }
        leftCol.add(timeRow)
        leftCol.add(Box.createVerticalStrut(12))

        val transport = JPanel(FlowLayout(FlowLayout.CENTER, 14, 4)).apply {
            isOpaque = false
            alignmentX = Component.CENTER_ALIGNMENT
            maximumSize = Dimension(420, 74)
            add(shuffleBtn); add(prevBtn); add(playBtn); add(nextBtn); add(repeatBtn)
        }
        leftCol.add(transport)
        leftCol.add(Box.createVerticalGlue())

        // Right: Queue / Lyrics / Related panel
        val rightCol = JPanel(BorderLayout(0, 10)).apply {
            isOpaque = false
            border = BorderFactory.createEmptyBorder(8, 12, 28, 30)
            add(rightTabRow, BorderLayout.NORTH)
            add(rightScroll, BorderLayout.CENTER)
        }

        val split = JPanel(BorderLayout()).apply {
            isOpaque = false
            add(leftCol, BorderLayout.WEST)
            add(rightCol, BorderLayout.CENTER)
        }

        // Place full-width 60fps spectrum at bottom backdrop layer via custom paintComponent
        add(topBar, BorderLayout.NORTH)
        add(split, BorderLayout.CENTER)
        rebuildRightTabStrip()
    }

    private fun cyclePlayerThemeQuick() {
        val nextArt = (Prefs.playerArtTheme + 1) % 4
        Prefs.playerArtTheme = nextArt
        Prefs.playerCtrlTheme = nextArt
        nav.showToast("プレーヤーテーマ: ${PlayerTheme.label(nextArt)}")
        applyStyles()
    }

    fun applyStyles() {
        playerScheme = DesktopTheme.buildPlayerScheme()
        val s = playerScheme
        val fg = if (s.dark) 0xFFFFFFFF.toInt() else s.onSurface
        val fgSub = ColorMath.withAlpha(fg, 0.72f)
        val artT = Prefs.playerArtTheme
        val ctrlT = Prefs.playerCtrlTheme

        artBox.radiusPx = when (artT) {
            PlayerTheme.LEAN -> 4f
            PlayerTheme.EVERYTHING -> 10f
            PlayerTheme.SOLID -> 16f
            else -> 24f
        }
        titleLbl.font = DesktopFonts.themed(21f, bold = true, textSample = titleLbl.text)
        titleLbl.foreground = fg.toAwtColor()
        artistLbl.font = DesktopFonts.themed(14f, textSample = artistLbl.text)
        artistLbl.foreground = fgSub.toAwtColor()
        xfBanner.font = DesktopFonts.mono(12f)
        xfBanner.foreground = (if (ctrlT == PlayerTheme.EVERYTHING) Scheme.NOTHING_RED else s.primary).toAwtColor()
        posLbl.font = DesktopFonts.mono(11.5f); posLbl.foreground = fgSub.toAwtColor()
        durLbl.font = DesktopFonts.mono(11.5f); durLbl.foreground = fgSub.toAwtColor()
        sourceChipLbl.font = DesktopFonts.mono(11f); sourceChipLbl.foreground = fgSub.toAwtColor()

        // Style transport buttons per Control Theme (Material / Solid / Lean / Everything)
        val isLean = ctrlT == PlayerTheme.LEAN
        val isEv = ctrlT == PlayerTheme.EVERYTHING
        val isSolid = ctrlT == PlayerTheme.SOLID
        playBtn.customContainer = when {
            isLean -> 0
            isEv -> s.inverseSurface
            isSolid -> ColorMath.withAlpha(fg, 0.92f)
            else -> s.primary
        }
        playBtn.customTint = when {
            isLean -> fg
            isEv -> s.inverseOnSurface
            isSolid -> if (s.dark) 0xFF101014.toInt() else 0xFFFFFFFF.toInt()
            else -> s.onPrimary
        }
        playBtn.ringColor = if (isLean) ColorMath.withAlpha(fg, 0.72f) else 0
        playBtn.cornerOverride = if (ctrlT == PlayerTheme.MATERIAL && Player.isPlaying) 18f else null

        listOf(prevBtn, nextBtn).forEach { b ->
            b.customContainer = when {
                isLean -> 0
                isSolid -> ColorMath.withAlpha(fg, 0.14f)
                isEv -> ColorMath.withAlpha(fg, 0.10f)
                else -> ColorMath.withAlpha(s.secondaryContainer, 0.82f)
            }
            b.customTint = if (ctrlT == PlayerTheme.MATERIAL) s.onSecondaryContainer else fg
            b.ringColor = if (isLean) ColorMath.withAlpha(fg, 0.42f) else 0
        }
        listOf(closeBtn, fxBtn, addSlBtn, shareBtn, shuffleBtn, repeatBtn).forEach { b ->
            b.customTint = fgSub
        }
        shuffleBtn.customTint = if (Player.shuffle) (if (isEv) Scheme.NOTHING_RED else s.primary) else fgSub
        repeatBtn.customTint = if (Player.repeat != Repeat.OFF) (if (isEv) Scheme.NOTHING_RED else s.primary) else fgSub
        repeatBtn.iconPath = if (Player.repeat == Repeat.ONE) Ic.REPEAT_ONE else Ic.REPEAT

        val cur = Player.current
        val liked = cur != null && cur.videoId in Player.likedIds
        likeBtn.iconPath = if (liked) Ic.FAV else Ic.FAV_O
        likeBtn.customTint = if (liked) (if (isEv) Scheme.NOTHING_RED else s.primary) else fgSub

        seekBar.activeScheme = s
        spectrum.activeScheme = s
        if (rawArtImg != null && nothingBackdropDark != s.dark) {
            rebuildBackdropsAsync(rawArtImg!!)
        }
        rebuildRightTabStrip()
        rebuildRightContent()
        repaint()
    }

    fun syncPlayerState() {
        val song = Player.current
        titleLbl.text = song?.title ?: "再生していません"
        artistLbl.text = song?.artistText.orEmpty()
        playBtn.iconPath = if (Player.isPlaying) Ic.PAUSE else Ic.PLAY
        sourceChipLbl.text = if (song != null) TrackSource.playerChipLabel(song) else ""
        deviceBtn.label = (Player.preferredOutputName ?: "システム既定").take(18)

        val bpm = Player.currentBpm
        val cam = CamelotKey.toCamelot(bpm?.key)
        bpmChipBtn.label = when {
            bpm != null && cam.isNotEmpty() -> "${bpm.bpmAt(Player.position).roundToInt()} BPM • $cam"
            bpm != null -> "${bpm.bpmAt(Player.position).roundToInt()} BPM"
            else -> "BPM —"
        }

        // Live Crossfade Dual-Jacket HUD
        val out = Player.outgoingSong
        if (Player.isCrossfading && out != null) {
            outArtBox.isVisible = true
            outArtBox.load(out.thumb, 200)
            xfBanner.isVisible = true
            xfBanner.text = "MIX クロスフェード: ${out.title.take(18)} → ${song?.title?.take(18) ?: ""} (${(Player.crossfadeProgress * 100).roundToInt()}%)"
        } else {
            outArtBox.isVisible = false
            xfBanner.isVisible = false
        }

        if (song?.thumb != backdropUrl) {
            backdropUrl = song?.thumb
            artBox.onImageLoaded = { img ->
                rawArtImg = img
                if (img != null) {
                    if (Prefs.dynamicPlayer) DesktopTheme.setAdaptiveSeed(DesktopImageLoader.extractSeed(img))
                    rebuildBackdropsAsync(img)
                } else {
                    matBackdrop = null; solidBackdrop = null; nothingBackdrop = null
                    repaint()
                }
            }
            artBox.load(song?.thumb, 544)
        }

        if (rightTab == 1 && Player.currentLyrics !== lastLyricsRef) {
            rebuildRightContent()
        } else if (rightTab == 0) {
            rebuildRightContent()
        } else if (rightTab == 2 && song?.videoId != lastRelatedVid) {
            fetchRelatedFor(song)
        }
        applyStyles()
    }

    fun tickFrame() {
        val pos = Player.position
        val dur = Player.duration
        posLbl.text = fmtTimeMs(pos)
        durLbl.text = fmtTimeMs(dur)
        seekBar.tick(pos, dur, Player.bufferedFraction)
        if (Player.isCrossfading) {
            val out = Player.outgoingSong
            if (out != null) {
                xfBanner.text = "MIX クロスフェード: ${out.title.take(18)} → ${Player.current?.title?.take(18) ?: ""} (${(Player.crossfadeProgress * 100).roundToInt()}%)"
            }
        }
        if (Prefs.spectrumEnabled) {
            spectrum.setBounds(0, (height * 0.42f).roundToInt(), width, (height * 0.58f).roundToInt())
            spectrum.stepFrame()
            repaint()
        }
        if (rightTab == 1) updateActiveLyricHighlight(pos)
    }

    private fun rebuildBackdropsAsync(src: BufferedImage) {
        val dark = playerScheme.dark
        nothingBackdropDark = dark
        SonivaRuntime.io.execute {
            val mat = DesktopImageLoader.makeBlurredBackdrop(src, size = 64, radius = 6)
            val sol = DesktopImageLoader.composeSolidBleed(src, 360, 220)
            val ev = DesktopImageLoader.makeNothingFrosted(src, dark = dark, size = 128)
            SonivaRuntime.ui {
                matBackdrop = mat
                solidBackdrop = sol
                nothingBackdrop = ev
                repaint()
            }
        }
    }

    override fun paintComponent(g: Graphics) {
        val g2 = g.create() as Graphics2D
        try {
            g2.enableHq()
            val s = playerScheme
            val artT = Prefs.playerArtTheme
            when (artT) {
                PlayerTheme.SOLID -> {
                    val b = solidBackdrop
                    if (b != null) g2.drawImage(b, 0, 0, width, height, null)
                    else {
                        g2.color = s.surface.toAwtColor()
                        g2.fillRect(0, 0, width, height)
                    }
                }
                PlayerTheme.LEAN -> {
                    g2.color = (if (s.dark) 0xFF0A0A0D.toInt() else 0xFFF5F5F7.toInt()).toAwtColor()
                    g2.fillRect(0, 0, width, height)
                }
                PlayerTheme.EVERYTHING -> {
                    val b = nothingBackdrop
                    if (b != null) g2.drawImage(b, 0, 0, width, height, null)
                    DesktopImageLoader.drawNothingAtmosphereOverlay(g2, width, height, s.dark, hasFrosted = b != null)
                    DesktopImageLoader.drawNothingDotField(g2, width, height, s.dark, 0.70f)
                }
                else -> {
                    val b = matBackdrop
                    if (b != null) {
                        g2.drawImage(b, 0, 0, width, height, null)
                        g2.paint = LinearGradientPaint(
                            0f, 0f, 0f, height.toFloat(),
                            floatArrayOf(0f, 0.55f, 1f),
                            arrayOf(
                                ColorMath.withAlpha(s.surface, 0.62f).toAwtColor(),
                                ColorMath.withAlpha(s.surface, 0.78f).toAwtColor(),
                                ColorMath.withAlpha(s.surfaceContainerLowest, 0.92f).toAwtColor(),
                            ),
                        )
                        g2.fillRect(0, 0, width, height)
                    } else {
                        g2.color = s.surface.toAwtColor()
                        g2.fillRect(0, 0, width, height)
                    }
                }
            }

            // Paint 60fps Wide-Backdrop Audio Spectrum directly behind controls
            if (Prefs.spectrumEnabled && height > 120) {
                val specTop = (height * 0.44f).roundToInt()
                val specH = height - specTop
                spectrum.setSize(width, specH)
                val sg = g2.create(0, specTop, width, specH) as Graphics2D
                try { spectrum.paint(sg) } finally { sg.dispose() }
            }
        } finally { g2.dispose() }
    }

    private fun rebuildRightTabStrip() {
        rightTabRow.removeAll()
        val tabs = listOf(0 to "キュー (${Player.queue.size})", 1 to "歌詞", 2 to "関連曲")
        tabs.forEach { (id, label) ->
            rightTabRow.add(SonivaChip(label, rightTab == id) {
                rightTab = id
                rebuildRightTabStrip()
                rebuildRightContent()
            })
        }
        rightTabRow.revalidate(); rightTabRow.repaint()
    }

    private fun rebuildRightContent() {
        rightBody.removeAll()
        lyricLineLabels.clear()
        lastActiveLyricIdx = -1
        when (rightTab) {
            0 -> renderQueueTab()
            1 -> renderLyricsTab()
            2 -> renderRelatedTab()
        }
        rightBody.revalidate(); rightBody.repaint()
    }

    private fun renderQueueTab() {
        val s = playerScheme
        val fg = if (s.dark) 0xFFFFFFFF.toInt() else s.onSurface
        val hdr = JPanel(FlowLayout(FlowLayout.LEFT, 8, 4)).apply {
            isOpaque = false; alignmentX = Component.LEFT_ALIGNMENT; maximumSize = Dimension(Int.MAX_VALUE, 40)
            if (Player.queue.isNotEmpty()) {
                add(SonivaButton("セットリストに保存", SonivaBtnStyle.TONAL, Ic.EQUALIZER, compact = true) {
                    val name = JOptionPane.showInputDialog(nav.ownerWindow(), "セットリスト名:", Player.queueTitle.ifBlank { "マイセットリスト" })?.trim()
                    if (!name.isNullOrEmpty()) {
                        val sl = SetlistStore.create(name, Player.queue.toList())
                        nav.showToast("「${sl.title}」を保存しました")
                    }
                })
            }
        }
        rightBody.add(hdr)
        Player.queue.forEachIndexed { idx, sg ->
            val isCur = idx == Player.index
            val ctrls = JPanel(FlowLayout(FlowLayout.RIGHT, 2, 0)).apply {
                isOpaque = false
                if (idx > 0) add(SonivaIconButton(Ic.UP, 26, 14) { Player.move(idx, idx - 1); rebuildRightContent() })
                if (idx < Player.queue.lastIndex) add(SonivaIconButton(Ic.DOWN, 26, 14) { Player.move(idx, idx + 1); rebuildRightContent() })
                add(SonivaIconButton(Ic.CLOSE, 26, 14) { Player.removeAt(idx); rebuildRightContent() })
            }
            val row = JPanel(BorderLayout(10, 0)).apply {
                isOpaque = false
                border = BorderFactory.createEmptyBorder(6, 10, 6, 6)
                alignmentX = Component.LEFT_ALIGNMENT
                maximumSize = Dimension(Int.MAX_VALUE, 56)
                cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
                add(SonivaArtBox(42, radiusPx = 8f).apply { load(sg.thumb, 96) }, BorderLayout.WEST)
                val info = JPanel().apply {
                    layout = BoxLayout(this, BoxLayout.Y_AXIS)
                    isOpaque = false
                    add(JLabel(sg.title).apply {
                        font = DesktopFonts.themed(13.5f, bold = isCur, textSample = sg.title)
                        foreground = (if (isCur) s.primary else fg).toAwtColor()
                    })
                    add(JLabel(sg.artistText).apply {
                        font = DesktopFonts.themed(11.5f, textSample = sg.artistText)
                        foreground = ColorMath.withAlpha(fg, 0.65f).toAwtColor()
                    })
                }
                add(info, BorderLayout.CENTER)
                add(ctrls, BorderLayout.EAST)
                addMouseListener(object : MouseAdapter() {
                    override fun mouseClicked(e: MouseEvent) { Player.playAt(idx) }
                })
            }
            rightBody.add(row)
        }
    }

    private fun renderLyricsTab() {
        val s = playerScheme
        val fg = if (s.dark) 0xFFFFFFFF.toInt() else s.onSurface
        val lyr = Player.currentLyrics
        lastLyricsRef = lyr
        val vid = Player.current?.videoId

        // Lyrics toolbar: Font size, Alignment, Import local .lrc/.txt, Delete local override
        val bar = JPanel(FlowLayout(FlowLayout.LEFT, 6, 4)).apply {
            isOpaque = false; alignmentX = Component.LEFT_ALIGNMENT; maximumSize = Dimension(Int.MAX_VALUE, 42)
            add(SonivaButton("サイズ ${Prefs.lyricsFontSize + 1}/4", SonivaBtnStyle.OUTLINED, compact = true) {
                Prefs.lyricsFontSize = (Prefs.lyricsFontSize + 1) % 4
                rebuildRightContent()
            })
            add(SonivaButton(if (Prefs.lyricsCenterAlign) "中央揃え" else "左揃え", SonivaBtnStyle.OUTLINED, compact = true) {
                Prefs.lyricsCenterAlign = !Prefs.lyricsCenterAlign
                rebuildRightContent()
            })
            if (vid != null) {
                add(SonivaButton(".lrc / .txt 読込", SonivaBtnStyle.TONAL, Ic.FOLDER, compact = true) { importLocalLyrics(vid) })
                if (LocalLyricsStore.has(vid)) {
                    add(SonivaButton("ローカル歌詞削除", SonivaBtnStyle.OUTLINED, Ic.DELETE, compact = true) {
                        LocalLyricsStore.delete(vid)
                        Player.reloadCurrentLyrics()
                        nav.showToast("ローカル歌詞を削除しました")
                    })
                }
            }
        }
        rightBody.add(bar)
        rightBody.add(Box.createVerticalStrut(8))

        if (lyr == null) {
            rightBody.add(JLabel(if (Player.lyricsResolved) "この曲の歌詞は見つかりませんでした" else "歌詞を検索中…").apply {
                font = DesktopFonts.themed(15f, textSample = "歌詞")
                foreground = ColorMath.withAlpha(fg, 0.65f).toAwtColor()
                alignmentX = Component.LEFT_ALIGNMENT
                border = BorderFactory.createEmptyBorder(24, 10, 10, 10)
            })
            return
        }

        val sizePt = when (Prefs.lyricsFontSize.coerceIn(0, 3)) {
            0 -> 16f; 1 -> 20f; 2 -> 25f; else -> 30f
        }
        val subeana = lyr.subeanaStyle
        val align = if (Prefs.lyricsCenterAlign) SwingConstants.CENTER else SwingConstants.LEFT
        val compAlign = if (Prefs.lyricsCenterAlign) Component.CENTER_ALIGNMENT else Component.LEFT_ALIGNMENT

        rightBody.add(JLabel(lyr.formatLabel + if (subeana) " ・ 源全ゴシック改" else "").apply {
            font = DesktopFonts.mono(11f)
            foreground = ColorMath.withAlpha(fg, 0.55f).toAwtColor()
            alignmentX = Component.LEFT_ALIGNMENT
            border = BorderFactory.createEmptyBorder(0, 8, 12, 8)
        })

        if (lyr.isSynced) {
            lyr.lines.forEachIndexed { idx, line ->
                val txt = line.text.ifBlank { "♪" }
                val lbl = JLabel("<html><div style='text-align:${if (Prefs.lyricsCenterAlign) "center" else "left"};width:440px;'>$txt</div></html>", align).apply {
                    font = if (subeana) DesktopFonts.genZen(sizePt) else DesktopFonts.themed(sizePt, bold = true, textSample = txt)
                    foreground = ColorMath.withAlpha(fg, 0.42f).toAwtColor()
                    alignmentX = compAlign
                    border = BorderFactory.createEmptyBorder(8, 10, 8, 10)
                    cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
                    addMouseListener(object : MouseAdapter() {
                        override fun mouseClicked(e: MouseEvent) { Player.seekTo(line.startMs) }
                    })
                }
                lyricLineLabels.add(lbl)
                rightBody.add(lbl)
            }
            updateActiveLyricHighlight(Player.position)
        } else {
            lyr.plainText.lines().forEach { ln ->
                val lbl = JLabel(ln.ifEmpty { " " }, align).apply {
                    font = if (subeana) DesktopFonts.genZen(sizePt * 0.88f) else DesktopFonts.themed(sizePt * 0.88f, textSample = ln)
                    foreground = ColorMath.withAlpha(fg, 0.88f).toAwtColor()
                    alignmentX = compAlign
                    border = BorderFactory.createEmptyBorder(3, 10, 3, 10)
                }
                rightBody.add(lbl)
            }
        }
    }

    private fun updateActiveLyricHighlight(posMs: Long) {
        val lyr = Player.currentLyrics ?: return
        if (!lyr.isSynced || lyricLineLabels.size != lyr.lines.size) return
        var active = -1
        for (i in lyr.lines.indices) {
            if (lyr.lines[i].startMs <= posMs + 120L) active = i else break
        }
        if (active == lastActiveLyricIdx) return
        lastActiveLyricIdx = active
        val fg = if (playerScheme.dark) 0xFFFFFFFF.toInt() else playerScheme.onSurface
        lyricLineLabels.forEachIndexed { i, lbl ->
            val col = when {
                i == active -> fg
                i < active -> ColorMath.withAlpha(fg, 0.34f)
                else -> ColorMath.withAlpha(fg, 0.50f)
            }
            lbl.foreground = col.toAwtColor()
        }
        if (active in lyricLineLabels.indices) {
            val target = lyricLineLabels[active]
            val rect = target.bounds
            val vpH = rightScroll.viewport.extentSize.height
            val scrollY = (rect.y - vpH / 3).coerceAtLeast(0)
            rightScroll.verticalScrollBar.value = scrollY
        }
    }

    private fun importLocalLyrics(vid: String) {
        val fc = JFileChooser().apply {
            dialogTitle = "歌詞ファイル (.lrc / .txt) を選択"
            fileFilter = FileNameExtensionFilter("歌詞ファイル (*.lrc, *.txt)", "lrc", "txt")
        }
        if (fc.showOpenDialog(nav.ownerWindow()) != JFileChooser.APPROVE_OPTION) return
        val f = fc.selectedFile ?: return
        val res = LocalLyricsStore.save(vid, f.readBytes())
        if (res != null) {
            Player.reloadCurrentLyrics()
            nav.showToast("ローカル歌詞を読み込みました (${res.formatLabel})")
        } else {
            nav.showToast("歌詞ファイルの解析に失敗しました")
        }
    }

    private fun fetchRelatedFor(song: Song?) {
        if (song == null) { cachedRelated = emptyList(); rebuildRightContent(); return }
        lastRelatedVid = song.videoId
        SonivaRuntime.bg({
            when {
                SoundCloud.isTrack(song.videoId) -> listOf(Shelf("関連トラック", SoundCloud.related(SoundCloud.trackId(song.videoId)), listStyle = true))
                !Player.currentRelatedId.isNullOrEmpty() -> YTM.related(Player.currentRelatedId!!)
                else -> emptyList()
            }
        }) { r ->
            cachedRelated = r.getOrNull().orEmpty()
            if (rightTab == 2) rebuildRightContent()
        }
    }

    private fun renderRelatedTab() {
        val s = playerScheme
        val fg = if (s.dark) 0xFFFFFFFF.toInt() else s.onSurface
        if (cachedRelated.isEmpty() && Player.current != null && lastRelatedVid != Player.current?.videoId) {
            fetchRelatedFor(Player.current)
            rightBody.add(JLabel("関連曲を読み込み中…").apply { foreground = ColorMath.withAlpha(fg, 0.65f).toAwtColor() })
            return
        }
        if (cachedRelated.isEmpty()) {
            rightBody.add(JLabel("関連曲はありません").apply { foreground = ColorMath.withAlpha(fg, 0.65f).toAwtColor() })
            return
        }
        cachedRelated.forEach { sh ->
            val songs = sh.items.filterIsInstance<Song>()
            if (songs.isEmpty()) return@forEach
            rightBody.add(JLabel(sh.title.ifBlank { "関連曲" }).apply {
                font = DesktopFonts.themed(15f, bold = true, textSample = sh.title)
                foreground = fg.toAwtColor()
                alignmentX = Component.LEFT_ALIGNMENT
                border = BorderFactory.createEmptyBorder(8, 8, 6, 8)
            })
            songs.take(20).forEach { sg ->
                rightBody.add(DesktopItems.buildSongRow(nav, sg, contextSongs = songs, queueTitle = sh.title).apply { alignmentX = Component.LEFT_ALIGNMENT })
            }
        }
    }

    private fun showOutputDevicePopup() {
        val pm = JPopupMenu()
        val cur = Player.preferredOutputName
        pm.add(JMenuItem((if (cur == null) "✓ " else "   ") + "システム既定").apply {
            addActionListener { Player.setPreferredOutputName(null); syncPlayerState(); nav.showToast("出力: システム既定") }
        })
        pm.addSeparator()
        DesktopAudioOutputs.listOutputNames().forEach { name ->
            pm.add(JMenuItem((if (cur == name) "✓ " else "   ") + name).apply {
                addActionListener { Player.setPreferredOutputName(name); syncPlayerState(); nav.showToast("出力: $name") }
            })
        }
        pm.show(deviceBtn, 0, deviceBtn.height)
    }

    private fun showBpmInfoToast() {
        val b = Player.currentBpm
        if (b == null) nav.showToast("BPM 解析データなし")
        else nav.showToast("BPM ${b.bpmAt(Player.position).roundToInt()} (${b.source.label})" + (if (b.key.isNotEmpty()) " • Key ${CamelotKey.toCamelot(b.key)}" else ""))
    }

    private fun toggleLike() {
        val cur = Player.current ?: return
        if (cur.videoId.startsWith("local:")) { nav.showToast("ローカル曲は評価できません"); return }
        val liked = cur.videoId in Player.likedIds
        SonivaRuntime.bg({
            if (SoundCloud.isTrack(cur.videoId)) SoundCloud.like(SoundCloud.trackId(cur.videoId), !liked)
            else YTM.like(cur.videoId, !liked)
        }) { r ->
            if (r.isSuccess) {
                if (!liked) Player.likedIds.add(cur.videoId) else Player.likedIds.remove(cur.videoId)
                applyStyles()
                nav.showToast(if (!liked) "高く評価しました" else "評価を解除しました")
            }
        }
    }

    private fun addCurrentToSetlist() {
        val cur = Player.current ?: return
        val pm = JPopupMenu()
        SetlistStore.list().forEach { sl ->
            pm.add(JMenuItem(sl.title).apply {
                addActionListener { SetlistStore.addSong(sl.id, cur); nav.showToast("「${sl.title}」に追加しました") }
            })
        }
        pm.add(JMenuItem("+ 新しいセットリスト…").apply {
            addActionListener {
                val name = JOptionPane.showInputDialog(nav.ownerWindow(), "セットリスト名:")?.trim()
                if (!name.isNullOrEmpty()) {
                    val sl = SetlistStore.create(name, listOf(cur))
                    nav.showToast("「${sl.title}」を作成しました")
                }
            }
        })
        pm.show(addSlBtn, 0, addSlBtn.height)
    }

    private fun copyCurrentLink() {
        val url = Player.current?.let { DesktopItems.shareUrlFor(it) }
        if (url != null) {
            Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(url), null)
            nav.showToast("リンクをコピーしました")
        } else {
            nav.showToast("ローカルファイルには共有リンクがありません")
        }
    }
}
