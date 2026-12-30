package app.soniva.screens

import app.soniva.ui.bgd

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.CornerPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import app.soniva.App
import app.soniva.MainActivity
import app.soniva.model.CamelotKey
import app.soniva.model.MixEq
import app.soniva.model.MixFx
import app.soniva.model.MixPreset
import app.soniva.model.MixStyle
import app.soniva.model.MixTempo
import app.soniva.model.MixTransition
import app.soniva.model.SetlistStore
import app.soniva.model.Song
import app.soniva.net.BpmMath
import app.soniva.net.BpmProvider
import app.soniva.net.BpmResult
import app.soniva.player.Player
import app.soniva.ui.ArtView
import app.soniva.ui.Collapsible
import app.soniva.ui.ColorMath
import app.soniva.ui.Fonts
import app.soniva.ui.IconBtn
import app.soniva.ui.IconDrawable
import app.soniva.ui.IconStyle
import app.soniva.ui.Ic
import app.soniva.ui.Insets
import app.soniva.ui.MATCH
import app.soniva.ui.Motion
import app.soniva.ui.Press
import app.soniva.ui.Reveal
import app.soniva.ui.Shape
import app.soniva.ui.SmoothHeightBox
import app.soniva.ui.Spring
import app.soniva.ui.SpringSpec
import app.soniva.ui.Type
import app.soniva.ui.WRAP
import app.soniva.ui.dp
import app.soniva.ui.dpf
import app.soniva.ui.flp
import app.soniva.ui.fmtTime
import app.soniva.ui.hbox
import app.soniva.ui.lerp
import app.soniva.ui.lp
import app.soniva.ui.shape
import app.soniva.ui.springs
import app.soniva.ui.text
import app.soniva.ui.vbox
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.math.sin

/**
 * Full-screen Spotify Mix transition editor modeled closely after Spotify's official Mix studio:
 *  - Zoomed-out dual-track overview minimap (tap/drag to jump to any drop/chorus)
 *  - Interactive zoomed dual-waveform stage with beat-grid snapping & 3 color-coded spring-morphed curves
 *  - Center Play/Pause preview with live sweeping playhead & 1/2/4/8/12 bars pill selector
 *  - Camelot Wheel harmonic key badges + BPM compatibility indicator + +/-1 beat & +/-10ms micro-alignment
 *  - 3-column outlined Volume/EQ/Effects inspector with gliding caret & 7 Spotify presets (Auto..Slam)
 */
class MixEditorScreen(
    main: MainActivity,
    private val setlistId: String,
    private val pairIdx: Int,
    private val songA: Song,
    private val songB: Song,
) : Screen(main) {

    companion object {
        private const val BG_STUDIO = 0xFF121212.toInt()
        private const val BG_STAGE_CARD = 0xFF232323.toInt()
        private const val BG_CHIP_DARK = 0xFF282828.toInt()
        private const val BG_CARD_IDLE = 0xFF262626.toInt()
        private const val STROKE_SUBTLE = 0xFF3A3A3A.toInt()
        private const val TXT_PRIMARY = 0xFFFFFFFF.toInt()
        private const val TXT_SECONDARY = 0xFFA8A8A8.toInt()
        private const val COL_VOL = 0xFF5CA9F8.toInt()   // Spotify Blue - Volume
        private const val COL_EQ = 0xFFF0C649.toInt()    // Spotify Yellow - EQ
        private const val COL_FX = 0xFFCE8BE6.toInt()    // Spotify Purple - Effects
        private const val COL_GOOD = 0xFF1ED760.toInt()  // Spotify Green - Harmonic / active sync
        private const val WAVE_ACTIVE = 0xFFCFCFCF.toInt()
        private const val WAVE_MUTED = 0xFF3A3A3A.toInt()
    }

    private val durA: Long = (songA.durationSec * 1000L).takeIf { it >= 10_000L } ?: 180_000L
    private val durB: Long = (songB.durationSec * 1000L).takeIf { it >= 10_000L } ?: 180_000L
    private var bpmA: BpmResult? = BpmProvider.getCached(songA.videoId)
    private var bpmB: BpmResult? = BpmProvider.getCached(songB.videoId)

    private var draft: MixTransition = SetlistStore.get(setlistId)?.transitions?.get(pairIdx)
        ?: MixPreset.applyTo(MixPreset.RISE, MixTransition(), bpmB?.bpm ?: bpmA?.bpm)

    private var openParamCol = -1 // -1 none, 0 Volume, 1 EQ, 2 Effects, 3 Speed
    private var barsMenuOpen = false
    private var nudgeOpen = false
    private var tickActive = false
    private var insetListener: (() -> Unit)? = null

    private lateinit var rootBox: LinearLayout
    private lateinit var topSubTv: TextView
    private lateinit var topKeyBadgeA: TextView
    private lateinit var compatBadgeTv: TextView
    private lateinit var mixToggleChip: TextView
    private lateinit var overviewBar: SpotifyOverviewBar
    private lateinit var waveStage: SpotifyWaveStage
    private lateinit var barsPillText: TextView
    private lateinit var barsPillChevron: View
    private val barsChevSpring = Spring(0f, Motion.spatialFast) { deg -> if (::barsPillChevron.isInitialized) barsPillChevron.rotation = deg }
    private lateinit var barsPickerWrap: Collapsible
    private lateinit var barsPickerRow: LinearLayout
    private lateinit var bpmBadgeTv: TextView
    private lateinit var keyBadgeTv: TextView
    private lateinit var timingBadgeTv: TextView
    private lateinit var nudgeWrap: Collapsible
    private lateinit var beatSnapChip: TextView
    private lateinit var bpmSyncChip: TextView
    private lateinit var paramBox: CaretParamFrame
    private lateinit var volValTv: TextView
    private lateinit var eqValTv: TextView
    private lateinit var fxValTv: TextView
    private lateinit var spdValTv: TextView
    private lateinit var paramPickerWrap: Collapsible
    private lateinit var paramPickerSmooth: SmoothHeightBox
    private lateinit var paramPickerRow: LinearLayout
    private val paramColSetters = ArrayList<(Boolean) -> Unit>()
    private lateinit var presetScroll: HorizontalScrollView
    private lateinit var presetRow: LinearLayout
    private val presetCards = ArrayList<PresetCard>()

    private val playheadTick = object : Runnable {
        override fun run() {
            if (!tickActive) return
            waveStage.syncPlayhead()
            App.main.postDelayed(this, 33L)
        }
    }

    override fun build(): View {
        val outer = FrameLayout(ctx).apply { setBackgroundColor(BG_STUDIO) }
        rootBox = ctx.vbox().apply { setBackgroundColor(BG_STUDIO) }

        // 1) Compact studio top bar (Close | Outgoing Track A + Harmonic match | Reset | Mix ON | Save)
        topKeyBadgeA = ctx.text("", Type.LabelSmall, BG_STUDIO, 1) {
            typeface = Fonts.weight(700)
            if (App.sdk < 21) paint.isFakeBoldText = true
            setPadding(dp(5), dp(1), dp(5), dp(1))
            visibility = View.GONE
        }
        topSubTv = ctx.text("", Type.BodySmall, TXT_SECONDARY, 1)
        compatBadgeTv = ctx.text("", Type.LabelSmall, COL_GOOD, 1) {
            setPadding(dp(7), dp(2), dp(7), dp(2))
            visibility = View.GONE
        }

        val topBar = ctx.hbox(Gravity.CENTER_VERTICAL) {
            setPadding(dp(6), dp(5), dp(12), dp(4))
            addView(IconBtn(ctx, Ic.CLOSE, IconStyle.STANDARD, 40, 20).apply {
                tint = TXT_PRIMARY
                setOnClickListener { main.pop() }
            })
            addView(ctx.vbox {
                addView(ctx.hbox(Gravity.CENTER_VERTICAL) {
                    addView(ctx.text(songA.title, Type.TitleSmall, TXT_PRIMARY, 1) {
                        typeface = Fonts.weight(700)
                        if (App.sdk < 21) paint.isFakeBoldText = true
                    }, lp(0, WRAP, 1f))
                    addView(topKeyBadgeA, lp(WRAP, WRAP, l = dp(6)))
                })
                addView(ctx.hbox(Gravity.CENTER_VERTICAL) {
                    addView(topSubTv, lp(WRAP, WRAP))
                    addView(compatBadgeTv, lp(WRAP, WRAP, l = dp(6)))
                }, lp(t = dp(1)))
            }, lp(0, WRAP, 1f, l = dp(2), r = dp(6)))

            // Reset to Auto button
            addView(IconBtn(ctx, Ic.REFRESH, IconStyle.STANDARD, 36, 18).apply {
                tint = TXT_SECONDARY
                setOnClickListener {
                    val refBpm = bpmB?.bpm ?: bpmA?.bpm
                    draft = MixPreset.applyTo(MixPreset.AUTO, MixTransition(outStartMs = -1L, inStartMs = 0L), refBpm)
                    refreshUi(animateCurves = true)
                    main.snack("Auto にリセットしました")
                }
            }, lp(dp(36), dp(36), r = dp(2)))

            mixToggleChip = ctx.text("", Type.LabelSmall, TXT_PRIMARY, 1) {
                setPadding(dp(9), dp(6), dp(9), dp(6))
                gravity = Gravity.CENTER
                setOnClickListener {
                    draft = draft.copy(enabled = !draft.enabled)
                    springs.scale.snapTo(0.90f)
                    springs.scale.animateTo(1f, Motion.spatialFast)
                    refreshUi(animateCurves = true)
                }
            }
            Press.attach(mixToggleChip, 0.94f)
            addView(mixToggleChip, lp(WRAP, WRAP, r = dp(6)))

            val saveBtn = ctx.text("保存", Type.LabelLarge, BG_STUDIO, 1) {
                bgd = shape(TXT_PRIMARY, Shape.FULL)
                typeface = Fonts.weight(700)
                if (App.sdk < 21) paint.isFakeBoldText = true
                setPadding(dp(15), dp(7), dp(15), dp(7))
                gravity = Gravity.CENTER
                setOnClickListener { saveAndExit() }
            }
            Press.attach(saveBtn, 0.93f)
            addView(saveBtn, lp(WRAP, WRAP))
        }
        rootBox.addView(topBar, lp(MATCH, WRAP))

        // 2) Spotify zoomed-out dual-track overview minimap (tap/drag to jump straight to drops/choruses)
        overviewBar = SpotifyOverviewBar(ctx)
        rootBox.addView(overviewBar, lp(MATCH, dp(34), l = dp(16), t = dp(2), r = dp(16), b = dp(2)))

        // 3) Full-bleed interactive zoomed dual-waveform stage + floating "4 bars v" pill
        val stageFrame = FrameLayout(ctx)
        waveStage = SpotifyWaveStage(ctx)
        stageFrame.addView(waveStage, flp(MATCH, MATCH, Gravity.FILL, 0, 0, 0, dp(16)))

        barsPillText = ctx.text("4 bars", Type.LabelMedium, TXT_PRIMARY, 1) {
            typeface = Fonts.weight(600)
            if (App.sdk < 21) paint.isFakeBoldText = true
        }
        barsPillChevron = View(ctx).apply { bgd = IconDrawable(Ic.DOWN, TXT_SECONDARY, dp(16)) }
        val barsPill = ctx.hbox(Gravity.CENTER_VERTICAL) {
            bgd = shape(BG_CHIP_DARK, Shape.FULL, STROKE_SUBTLE, 1f)
            setPadding(dp(14), dp(7), dp(11), dp(7))
            addView(barsPillText)
            addView(barsPillChevron, lp(dp(16), dp(16), l = dp(4)))
            setOnClickListener {
                barsMenuOpen = !barsMenuOpen
                barsChevSpring.animateTo(if (barsMenuOpen) 180f else 0f, Motion.spatialFast)
                if (barsMenuOpen && openParamCol >= 0) {
                    openParamCol = -1
                    syncParamColIndicators()
                }
                barsPickerWrap.setExpanded(barsMenuOpen, animate = true)
                paramPickerWrap.setExpanded(false, animate = true)
                refreshBarsPicker()
            }
        }
        Press.attach(barsPill, 0.94f)
        stageFrame.addView(barsPill, flp(WRAP, WRAP, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL, 0, 0, 0, dp(2)))

        // Inline bar length selector (Spotify: 1 / 2 / 4 / 8 / 12 bars)
        barsPickerRow = ctx.hbox(Gravity.CENTER) { setPadding(dp(14), dp(6), dp(14), dp(4)) }
        barsPickerWrap = Collapsible(ctx, barsPickerRow, initiallyExpanded = false)

        // 4) Track B Info Strip directly below waveform stage (matches Spotify right-hand screenshot)
        val artB = ArtView(ctx).apply { radiusDp = Shape.S; placeholderIcon = Ic.NOTE }
        artB.load(songB.thumb, dp(96))
        bpmBadgeTv = ctx.text("-- bpm", Type.LabelLarge, TXT_PRIMARY, 1) {
            typeface = Fonts.weight(600)
            if (App.sdk < 21) paint.isFakeBoldText = true
        }
        keyBadgeTv = ctx.text("", Type.LabelSmall, BG_STUDIO, 1) {
            typeface = Fonts.weight(700)
            if (App.sdk < 21) paint.isFakeBoldText = true
            setPadding(dp(6), dp(2), dp(6), dp(2))
            visibility = View.GONE
        }
        timingBadgeTv = ctx.text("", Type.BodySmall, TXT_SECONDARY, 1)

        val rightMeta = ctx.vbox {
            gravity = Gravity.END
            addView(bpmBadgeTv, lp(WRAP, WRAP, gravity = Gravity.END, b = dp(3)))
            addView(ctx.hbox(Gravity.CENTER_VERTICAL) {
                addView(keyBadgeTv, lp(WRAP, WRAP, r = dp(6)))
                addView(timingBadgeTv, lp(WRAP, WRAP))
            }, lp(WRAP, WRAP, gravity = Gravity.END))
            setOnClickListener {
                nudgeOpen = !nudgeOpen
                nudgeWrap.setExpanded(nudgeOpen, animate = true)
            }
        }
        Press.attach(rightMeta, 0.95f)

        val trackInfoRow = ctx.hbox(Gravity.CENTER_VERTICAL) {
            setPadding(dp(18), dp(8), dp(18), dp(6))
            addView(artB, lp(dp(44), dp(44), r = dp(12)))
            addView(ctx.vbox {
                addView(ctx.text(songB.title, Type.TitleMedium, TXT_PRIMARY, 1) {
                    typeface = Fonts.weight(700)
                    if (App.sdk < 21) paint.isFakeBoldText = true
                })
                addView(ctx.text(songB.artistText.ifEmpty { "Unknown Artist" }, Type.BodySmall, TXT_SECONDARY, 1), lp(t = dp(2)))
            }, lp(0, WRAP, 1f, r = dp(10)))
            addView(rightMeta, lp(WRAP, WRAP))
        }

        // Pro Beat-Grid & +/-10ms micro-alignment drawer (toggled by tapping rightMeta)
        nudgeWrap = Collapsible(ctx, buildNudgeDrawer(), initiallyExpanded = false)

        // 5) 4-Column Outlined Parameter Box (Volume | EQ | Effects | Speed) with animated downward caret notch
        volValTv = ctx.text("", Type.LabelLarge, TXT_PRIMARY, 1)
        eqValTv = ctx.text("", Type.LabelLarge, TXT_PRIMARY, 1)
        fxValTv = ctx.text("", Type.LabelLarge, TXT_PRIMARY, 1)
        spdValTv = ctx.text("", Type.LabelLarge, TXT_PRIMARY, 1)

        paramColSetters.clear()
        paramBox = CaretParamFrame(ctx)
        val paramRow = ctx.hbox(Gravity.CENTER_VERTICAL) {
            setPadding(dp(4), dp(11), dp(4), dp(11))
            addView(makeParamColumn("Volume", COL_VOL, volValTv, 0), lp(0, WRAP, 1f))
            addView(makeParamColumn("EQ", COL_EQ, eqValTv, 1), lp(0, WRAP, 1f))
            addView(makeParamColumn("Effects", COL_FX, fxValTv, 2), lp(0, WRAP, 1f))
            addView(makeParamColumn("Speed", COL_GOOD, spdValTv, 3), lp(0, WRAP, 1f))
        }
        paramBox.addView(paramRow, flp(MATCH, WRAP, Gravity.TOP, 0, 0, 0, dp(7)))

        // Inline dropdown strip for Volume / EQ / Effects / Speed (with smooth height morph when switching columns)
        paramPickerRow = ctx.vbox(Gravity.CENTER_HORIZONTAL) { setPadding(dp(16), dp(4), dp(16), dp(6)) }
        paramPickerSmooth = SmoothHeightBox(ctx).apply { addView(paramPickerRow, flp(MATCH, WRAP)) }
        paramPickerWrap = Collapsible(ctx, paramPickerSmooth, initiallyExpanded = false)

        // 6) Bottom Horizontal Preset Cards (ALL 7 Spotify presets: Auto, Fade, Rise, Blend, Wave, Melt, Slam)
        presetRow = ctx.hbox(Gravity.CENTER_VERTICAL) { setPadding(dp(16), dp(6), dp(16), dp(10)) }
        presetCards.clear()
        MixPreset.ORDERED.forEachIndexed { idx, p ->
            val card = PresetCard(ctx, p) { selectPreset(p) }
            presetCards.add(card)
            presetRow.addView(card, lp(WRAP, dp(48), r = if (idx < MixPreset.ORDERED.lastIndex) dp(8) else 0))
        }
        presetScroll = HorizontalScrollView(ctx).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(presetRow, flp(WRAP, WRAP))
        }
        presetScroll.viewTreeObserver.addOnScrollChangedListener { updateCaretTarget(animate = false) }

        val lowerCol = ctx.vbox {
            addView(barsPickerWrap, lp(MATCH, 0))
            addView(trackInfoRow, lp(MATCH, WRAP))
            addView(nudgeWrap, lp(MATCH, 0))
            addView(paramBox, lp(MATCH, WRAP, l = dp(16), t = dp(4), r = dp(16), b = dp(4)))
            addView(paramPickerWrap, lp(MATCH, 0))
            addView(presetScroll, lp(MATCH, WRAP, t = dp(2)))
        }

        if (main.isLandscape || main.isCoverCompact) {
            val sc = ScrollView(ctx).apply { isVerticalScrollBarEnabled = false; overScrollMode = View.OVER_SCROLL_NEVER }
            val stageH = if (main.isCoverCompact) dp(196) else dp(248)
            val inner = ctx.vbox {
                addView(stageFrame, lp(MATCH, stageH))
                addView(lowerCol, lp(MATCH, WRAP))
            }
            sc.addView(inner)
            rootBox.addView(sc, lp(MATCH, 0, 1f))
        } else {
            rootBox.addView(stageFrame, lp(MATCH, 0, 1f))
            rootBox.addView(lowerCol, lp(MATCH, WRAP))
        }

        outer.addView(rootBox, flp(MATCH, MATCH))

        val il: () -> Unit = {
            rootBox.setPadding(Insets.left, Insets.top, Insets.right, Insets.bottom + dp(6))
        }
        insetListener = il
        Insets.listen(il)
        il()

        if (bpmA == null) BpmProvider.resolveAsync(songA) { r -> App.ui { bpmA = r; refreshUi(animateCurves = true) } }
        if (bpmB == null) BpmProvider.resolveAsync(songB) { r -> App.ui { bpmB = r; refreshUi(animateCurves = true) } }

        refreshUi(animateCurves = false)
        presetRow.post {
            scrollPresetIntoView(animate = false)
            updateCaretTarget(animate = false)
        }
        Reveal.topDown(stageFrame)
        Reveal.cascade(presetRow, maxStaggerItems = 7, stepDelayMs = 22L)
        return outer
    }

    private fun syncParamColIndicators() {
        paramColSetters.forEachIndexed { idx, setter -> setter(openParamCol == idx) }
    }

    private fun makeParamColumn(title: String, accentColor: Int, valueTv: TextView, colIdx: Int): View {
        valueTv.apply {
            typeface = Fonts.weight(600)
            if (App.sdk < 21) paint.isFakeBoldText = true
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        val chev = View(ctx).apply { bgd = IconDrawable(Ic.DOWN, TXT_SECONDARY, dp(14)) }
        val colBg = GradientDrawable().apply { cornerRadius = dpf(10f) }
        val chevSpring = Spring(0f, Motion.spatialFast) { deg -> chev.rotation = deg }
        val hiSpring = Spring(0f, Motion.effectsFast) { p ->
            colBg.setColor(ColorMath.withAlpha(accentColor, 0.14f * p.coerceIn(0f, 1f)))
        }
        paramColSetters.add { active ->
            chevSpring.animateTo(if (active) 180f else 0f, Motion.spatialFast)
            hiSpring.animateTo(if (active) 1f else 0f, Motion.effectsFast)
        }
        val box = ctx.vbox {
            bgd = colBg
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(4), dp(4), dp(4), dp(4))
            addView(ctx.text(title, Type.LabelMedium, accentColor, 1) {
                typeface = Fonts.weight(600)
                if (App.sdk < 21) paint.isFakeBoldText = true
            }, lp(WRAP, WRAP, gravity = Gravity.CENTER_HORIZONTAL, b = dp(4)))
            addView(ctx.hbox(Gravity.CENTER) {
                addView(valueTv, lp(WRAP, WRAP))
                addView(chev, lp(dp(14), dp(14), l = dp(2)))
            }, lp(WRAP, WRAP, gravity = Gravity.CENTER_HORIZONTAL))
            setOnClickListener {
                if (barsMenuOpen) {
                    barsMenuOpen = false
                    barsChevSpring.animateTo(0f, Motion.spatialFast)
                    barsPickerWrap.setExpanded(false, animate = true)
                }
                val wasOpen = openParamCol >= 0
                val switchingCol = wasOpen && openParamCol != colIdx
                openParamCol = if (openParamCol == colIdx) -1 else colIdx
                syncParamColIndicators()
                if (switchingCol) {
                    paramPickerSmooth.transitionContent { refreshParamPicker(animateChips = true) }
                } else {
                    refreshParamPicker(animateChips = openParamCol >= 0)
                    paramPickerWrap.setExpanded(openParamCol >= 0, animate = true)
                }
            }
        }
        Press.attach(box, 0.95f)
        return box
    }

    private fun buildNudgeDrawer(): View {
        fun chip(label: String, tint: Int, onTap: () -> Unit): View = ctx.text(label, Type.LabelSmall, TXT_PRIMARY, 1) {
            bgd = shape(tint, Shape.FULL)
            setPadding(dp(9), dp(5), dp(9), dp(5))
            gravity = Gravity.CENTER
            setOnClickListener { onTap() }
            Press.attach(this, 0.93f)
        }
        fun beatMs(bpm: Float?): Long = if (bpm != null && bpm in 40f..320f) (60_000.0 / bpm).roundToLong() else 500L
        fun nudgeOut(delta: Long) {
            val cur = MixStyle.computeTriggerMs(draft, durA)
            draft = draft.copy(outStartMs = (cur + delta).coerceIn(500L, (durA - 1_000L).coerceAtLeast(1_000L)), enabled = true)
            refreshUi(animateCurves = false, animateOverview = true)
        }
        fun nudgeIn(delta: Long) {
            draft = draft.copy(inStartMs = (draft.inStartMs + delta).coerceIn(0L, (durB - 4_000L).coerceAtLeast(0L)), enabled = true)
            refreshUi(animateCurves = false, animateOverview = true)
        }
        beatSnapChip = ctx.text("", Type.LabelSmall, TXT_PRIMARY, 1) {
            setPadding(dp(10), dp(5), dp(10), dp(5))
            setOnClickListener {
                draft = draft.copy(beatSnap = !draft.beatSnap)
                springs.scale.snapTo(0.92f)
                springs.scale.animateTo(1f, Motion.spatialFast)
                refreshUi(animateCurves = false)
            }
            Press.attach(this, 0.94f)
        }
        bpmSyncChip = ctx.text("", Type.LabelSmall, TXT_PRIMARY, 1) {
            setPadding(dp(10), dp(5), dp(10), dp(5))
            setOnClickListener {
                val curMode = draft.effectiveTempoMode()
                val nextMode = when (curMode) {
                    MixTempo.OFF -> MixTempo.AUTO_WIDE
                    MixTempo.AUTO_WIDE -> MixTempo.DIRECT_BPM
                    MixTempo.DIRECT_BPM -> MixTempo.AUTO_NEAR
                    else -> MixTempo.OFF
                }
                draft = draft.copy(tempoMode = nextMode, tempoMatch = nextMode != MixTempo.OFF)
                springs.scale.snapTo(0.92f)
                springs.scale.animateTo(1f, Motion.spatialFast)
                if (openParamCol == 3) refreshParamPicker()
                refreshUi(animateCurves = false)
            }
            Press.attach(this, 0.94f)
        }
        return ctx.vbox {
            setPadding(dp(18), dp(2), dp(18), dp(8))
            addView(ctx.hbox(Gravity.CENTER_VERTICAL) {
                addView(beatSnapChip, lp(WRAP, WRAP, r = dp(8)))
                addView(bpmSyncChip, lp(WRAP, WRAP))
            }, lp(MATCH, WRAP, b = dp(7)))
            addView(ctx.hbox(Gravity.CENTER_VERTICAL) {
                addView(ctx.text("Out", Type.LabelMedium, COL_VOL, 1), lp(dp(28), WRAP, r = dp(5)))
                addView(chip("-1拍", BG_CHIP_DARK) { nudgeOut(-beatMs(bpmA?.bpm)) }, lp(WRAP, WRAP, r = dp(4)))
                addView(chip("-10ms", BG_CHIP_DARK) { nudgeOut(-10L) }, lp(WRAP, WRAP, r = dp(4)))
                addView(chip("+10ms", BG_CHIP_DARK) { nudgeOut(10L) }, lp(WRAP, WRAP, r = dp(4)))
                addView(chip("+1拍", BG_CHIP_DARK) { nudgeOut(beatMs(bpmA?.bpm)) }, lp(WRAP, WRAP, r = dp(4)))
                addView(View(ctx), lp(0, 1, 1f))
                addView(chip("末尾自動", 0xFF333333.toInt()) { draft = draft.copy(outStartMs = -1L); refreshUi(animateCurves = false, animateOverview = true) })
            }, lp(MATCH, WRAP, b = dp(6)))
            addView(ctx.hbox(Gravity.CENTER_VERTICAL) {
                addView(ctx.text("In", Type.LabelMedium, COL_FX, 1), lp(dp(28), WRAP, r = dp(5)))
                addView(chip("-1拍", BG_CHIP_DARK) { nudgeIn(-beatMs(bpmB?.bpm)) }, lp(WRAP, WRAP, r = dp(4)))
                addView(chip("-10ms", BG_CHIP_DARK) { nudgeIn(-10L) }, lp(WRAP, WRAP, r = dp(4)))
                addView(chip("+10ms", BG_CHIP_DARK) { nudgeIn(10L) }, lp(WRAP, WRAP, r = dp(4)))
                addView(chip("+1拍", BG_CHIP_DARK) { nudgeIn(beatMs(bpmB?.bpm)) }, lp(WRAP, WRAP, r = dp(4)))
                addView(View(ctx), lp(0, 1, 1f))
                addView(chip("0:00", 0xFF333333.toInt()) { draft = draft.copy(inStartMs = 0L); refreshUi(animateCurves = false, animateOverview = true) })
            }, lp(MATCH, WRAP))
        }
    }

    private fun selectPreset(preset: Int) {
        val refBpm = bpmB?.bpm ?: bpmA?.bpm
        draft = MixPreset.applyTo(preset, draft, refBpm)
        refreshUi(animateCurves = true)
        scrollPresetIntoView(animate = true)
        updateCaretTarget(animate = true)
    }

    private fun scrollPresetIntoView(animate: Boolean) {
        val card = presetCards.firstOrNull { it.preset == draft.preset } ?: return
        val sw = presetScroll.width
        if (sw <= 0 || card.width <= 0) return
        val targetScroll = (card.left + card.width / 2 - sw / 2).coerceAtLeast(0)
        if (animate) presetScroll.smoothScrollTo(targetScroll, 0) else presetScroll.scrollTo(targetScroll, 0)
    }

    private fun refreshBarsPicker() {
        barsPickerRow.removeAllViews()
        val refBpm = bpmB?.bpm ?: bpmA?.bpm
        val opts = listOf(1, 2, 4, 8, 12)
        opts.forEachIndexed { idx, b ->
            val sel = draft.bars == b && draft.curve != MixStyle.CUT
            val chip = ctx.text(if (b == 1) "1 bar" else "$b bars", Type.LabelMedium, if (sel) BG_STUDIO else TXT_PRIMARY, 1) {
                bgd = shape(if (sel) TXT_PRIMARY else BG_CHIP_DARK, Shape.FULL)
                typeface = Fonts.weight(if (sel) 700 else 500)
                if (App.sdk < 21 && sel) paint.isFakeBoldText = true
                setPadding(dp(11), dp(7), dp(11), dp(7))
                setOnClickListener {
                    draft = draft.copy(
                        bars = b,
                        durationMs = MixStyle.barsToMs(b, refBpm, fallbackMs = draft.durationMs),
                        curve = if (draft.curve == MixStyle.CUT) MixStyle.RISE else draft.curve,
                        enabled = true,
                    )
                    barsMenuOpen = false
                    barsChevSpring.animateTo(0f, Motion.spatialFast)
                    barsPickerWrap.setExpanded(false, animate = true)
                    refreshUi(animateCurves = true)
                }
            }
            Press.attach(chip, 0.94f)
            barsPickerRow.addView(chip, lp(WRAP, WRAP, r = if (idx < opts.lastIndex) dp(6) else 0))
        }
    }

    private fun refreshParamPicker(animateChips: Boolean = false) {
        paramPickerRow.removeAllViews()
        if (openParamCol < 0) return
        if (openParamCol == 3) {
            buildSpeedParamPicker(animateChips)
            return
        }
        val accent = when (openParamCol) { 0 -> COL_VOL; 1 -> COL_EQ; else -> COL_FX }
        val opts: List<Pair<Int, String>> = when (openParamCol) {
            0 -> listOf(
                MixStyle.RISE to "Overlap",
                MixStyle.FADE to "Crossfade",
                MixStyle.BLEND to "Smooth",
                MixStyle.CUT to "Slam",
            )
            1 -> listOf(
                MixEq.BASS_SWAP to "End bass swap",
                MixEq.MID_SWAP to "Center bass swap",
                MixEq.START_SWAP to "Start bass swap",
                MixEq.SMOOTH to "Smooth EQ",
                MixEq.OFF to "Off",
            )
            else -> listOf(
                MixFx.LOW_PASS to "Low pass",
                MixFx.HIGH_PASS to "High pass",
                MixFx.ECHO_FADE to "Echo fade",
                MixFx.OFF to "Off",
            )
        }
        val current = when (openParamCol) { 0 -> draft.curve; 1 -> draft.eqMode; else -> draft.fxMode }
        val sc = HorizontalScrollView(ctx).apply { isHorizontalScrollBarEnabled = false; overScrollMode = View.OVER_SCROLL_NEVER }
        val row = ctx.hbox(Gravity.CENTER_VERTICAL)
        opts.forEachIndexed { idx, (code, label) ->
            val sel = code == current
            val c = ctx.text(label, Type.LabelMedium, if (sel) BG_STUDIO else TXT_PRIMARY, 1) {
                bgd = shape(if (sel) accent else BG_CHIP_DARK, Shape.FULL)
                typeface = Fonts.weight(if (sel) 700 else 500)
                if (App.sdk < 21 && sel) paint.isFakeBoldText = true
                setPadding(dp(12), dp(7), dp(12), dp(7))
                setOnClickListener {
                    draft = when (openParamCol) {
                        0 -> draft.copy(curve = code, enabled = true)
                        1 -> draft.copy(eqMode = code, enabled = true)
                        else -> draft.copy(fxMode = code, enabled = true)
                    }
                    openParamCol = -1
                    syncParamColIndicators()
                    paramPickerWrap.setExpanded(false, animate = true)
                    refreshUi(animateCurves = true)
                }
            }
            Press.attach(c, 0.94f)
            row.addView(c, lp(WRAP, WRAP, r = if (idx < opts.lastIndex) dp(8) else 0))
        }
        sc.addView(row)
        paramPickerRow.addView(sc, lp(MATCH, WRAP))
        if (animateChips) Reveal.cascade(row, maxStaggerItems = 5, stepDelayMs = 18L)
    }

    private fun buildSpeedParamPicker(animateChips: Boolean = false) {
        val curMode = draft.effectiveTempoMode()
        data class SpdChoice(val label: String, val mode: Int, val outS: Float = 1f, val inS: Float = 1f)
        val presets = listOf(
            SpdChoice("遠BPM自動", MixTempo.AUTO_WIDE),
            SpdChoice("1:1 BPM同期", MixTempo.DIRECT_BPM),
            SpdChoice("自然 ±12%", MixTempo.AUTO_NEAR),
            SpdChoice("0.5x (曲替時)", MixTempo.CUSTOM_SPEED, 0.50f, 0.50f),
            SpdChoice("曲A→0.5x", MixTempo.CUSTOM_SPEED, 0.50f, 1.00f),
            SpdChoice("0.75x", MixTempo.CUSTOM_SPEED, 0.75f, 0.75f),
            SpdChoice("1.25x", MixTempo.CUSTOM_SPEED, 1.25f, 1.25f),
            SpdChoice("1.5x", MixTempo.CUSTOM_SPEED, 1.50f, 1.50f),
            SpdChoice("2.0x", MixTempo.CUSTOM_SPEED, 2.00f, 2.00f),
            SpdChoice("Off", MixTempo.OFF),
        )
        val sc = HorizontalScrollView(ctx).apply { isHorizontalScrollBarEnabled = false; overScrollMode = View.OVER_SCROLL_NEVER }
        val row = ctx.hbox(Gravity.CENTER_VERTICAL)
        presets.forEachIndexed { idx, p ->
            val sel = curMode == p.mode && (p.mode != MixTempo.CUSTOM_SPEED ||
                (abs(draft.outSpeed - p.outS) < 0.02f && abs(draft.inSpeed - p.inS) < 0.02f))
            val c = ctx.text(p.label, Type.LabelMedium, if (sel) BG_STUDIO else TXT_PRIMARY, 1) {
                bgd = shape(if (sel) COL_GOOD else BG_CHIP_DARK, Shape.FULL)
                typeface = Fonts.weight(if (sel) 700 else 500)
                if (App.sdk < 21 && sel) paint.isFakeBoldText = true
                setPadding(dp(12), dp(7), dp(12), dp(7))
                setOnClickListener {
                    draft = draft.copy(
                        tempoMode = p.mode,
                        tempoMatch = p.mode != MixTempo.OFF,
                        outSpeed = if (p.mode == MixTempo.CUSTOM_SPEED) p.outS else draft.outSpeed,
                        inSpeed = if (p.mode == MixTempo.CUSTOM_SPEED) p.inS else draft.inSpeed,
                        enabled = true,
                    )
                    refreshParamPicker()
                    refreshUi(animateCurves = false)
                }
            }
            Press.attach(c, 0.94f)
            row.addView(c, lp(WRAP, WRAP, r = if (idx < presets.lastIndex) dp(7) else 0))
        }
        sc.addView(row)
        paramPickerRow.addView(sc, lp(MATCH, WRAP, b = dp(6)))

        // Fine per-deck transition-only speed adjusters (0.50x .. 2.00x; Track B always ramps cleanly back to 1.0x!)
        val resolved = BpmMath.resolveMixTempoPlan(bpmA?.bpm, bpmB?.bpm, curMode, draft.outSpeed, draft.inSpeed)
        val dispOut = if (curMode == MixTempo.CUSTOM_SPEED) draft.outSpeed else (resolved?.outTargetSpeed ?: 1f)
        val dispIn = if (curMode == MixTempo.CUSTOM_SPEED) draft.inSpeed else (resolved?.inStartSpeed ?: 1f)

        fun adjustCustom(deltaOut: Float, deltaIn: Float) {
            val baseOut = if (curMode == MixTempo.CUSTOM_SPEED) draft.outSpeed else dispOut
            val baseIn = if (curMode == MixTempo.CUSTOM_SPEED) draft.inSpeed else dispIn
            val nextOut = (((baseOut + deltaOut).coerceIn(0.50f, 2.00f) * 20f).roundToInt() / 20f)
            val nextIn = (((baseIn + deltaIn).coerceIn(0.50f, 2.00f) * 20f).roundToInt() / 20f)
            draft = draft.copy(
                tempoMode = MixTempo.CUSTOM_SPEED,
                tempoMatch = true,
                outSpeed = nextOut,
                inSpeed = nextIn,
                enabled = true,
            )
            refreshParamPicker()
            refreshUi(animateCurves = false)
        }

        fun stepBtn(lbl: String, onTap: () -> Unit): View = ctx.text(lbl, Type.LabelMedium, TXT_PRIMARY, 1) {
            bgd = shape(BG_CHIP_DARK, Shape.FULL, STROKE_SUBTLE, 1f)
            gravity = Gravity.CENTER
            setPadding(dp(9), dp(4), dp(9), dp(4))
            setOnClickListener { onTap() }
            Press.attach(this, 0.92f)
        }

        val fineRow = ctx.hbox(Gravity.CENTER_VERTICAL) {
            addView(ctx.text("曲A終端", Type.LabelSmall, COL_VOL, 1), lp(WRAP, WRAP, r = dp(4)))
            addView(stepBtn("−") { adjustCustom(-0.05f, 0f) })
            addView(ctx.text(MixTempo.fmtSpeed(dispOut), Type.LabelMedium, TXT_PRIMARY, 1) {
                gravity = Gravity.CENTER
                typeface = Fonts.weight(700)
            }, lp(dp(46), WRAP))
            addView(stepBtn("＋") { adjustCustom(+0.05f, 0f) }, lp(WRAP, WRAP, r = dp(10)))

            addView(ctx.text("曲B開始", Type.LabelSmall, COL_FX, 1), lp(WRAP, WRAP, r = dp(4)))
            addView(stepBtn("−") { adjustCustom(0f, -0.05f) })
            addView(ctx.text("${MixTempo.fmtSpeed(dispIn)}→1x", Type.LabelMedium, TXT_PRIMARY, 1) {
                gravity = Gravity.CENTER
                typeface = Fonts.weight(700)
            }, lp(dp(64), WRAP))
            addView(stepBtn("＋") { adjustCustom(0f, +0.05f) })
        }
        val fineSc = HorizontalScrollView(ctx).apply { isHorizontalScrollBarEnabled = false; overScrollMode = View.OVER_SCROLL_NEVER; addView(fineRow) }
        paramPickerRow.addView(fineSc, lp(WRAP, WRAP))
        if (animateChips) Reveal.cascade(row, maxStaggerItems = 6, stepDelayMs = 16L)
    }

    private fun refreshUi(animateCurves: Boolean, animateOverview: Boolean = animateCurves) {
        // Top outgoing track info + Camelot A + Harmonic/BPM match badge
        val camA = CamelotKey.toCamelot(bpmA?.key)
        val camB = CamelotKey.toCamelot(bpmB?.key)
        if (camA.isNotEmpty()) {
            val wasGone = topKeyBadgeA.visibility != View.VISIBLE
            topKeyBadgeA.text = camA
            topKeyBadgeA.bgd = shape(CamelotKey.badgeColor(camA), 4f)
            topKeyBadgeA.visibility = View.VISIBLE
            if (wasGone && animateCurves) {
                topKeyBadgeA.springs.scale.snapTo(0.82f)
                topKeyBadgeA.springs.scale.animateTo(1f, Motion.spatialFast)
            }
        } else {
            topKeyBadgeA.visibility = View.GONE
        }
        val bpmAStr = bpmA?.let { "${it.bpm.roundToInt()} bpm" } ?: "-- bpm"
        topSubTv.text = "曲A • $bpmAStr"

        val compat = CamelotKey.compatibility(bpmA?.key, bpmB?.key)
        val bpmDiff = if (bpmA != null && bpmB != null) abs(bpmA!!.bpm - bpmB!!.bpm).roundToInt() else null
        val effTMode = draft.effectiveTempoMode()
        val resolvedTempo = BpmMath.resolveMixTempoPlan(bpmA?.bpm, bpmB?.bpm, effTMode, draft.outSpeed, draft.inSpeed)
        val matchMsg = when {
            effTMode == MixTempo.CUSTOM_SPEED -> "速度 ${MixTempo.shortLabel(effTMode, draft.outSpeed, draft.inSpeed)}"
            compat != null && compat.level >= 2 -> compat.label
            bpmDiff != null && bpmDiff <= 2 -> "BPM 一致"
            resolvedTempo != null -> "BPM 同期 (${MixTempo.fmtSpeed(resolvedTempo.inStartSpeed)}→1x)"
            compat != null -> compat.label
            else -> ""
        }
        if (matchMsg.isNotEmpty()) {
            val good = (compat?.level ?: 2) >= 1
            val c = if (good) COL_GOOD else COL_EQ
            compatBadgeTv.text = matchMsg
            compatBadgeTv.setTextColor(c)
            compatBadgeTv.bgd = shape(ColorMath.withAlpha(c, 0.16f), Shape.FULL)
            compatBadgeTv.visibility = View.VISIBLE
        } else {
            compatBadgeTv.visibility = View.GONE
        }

        mixToggleChip.text = if (draft.enabled) "Mix ON" else "OFF"
        mixToggleChip.setTextColor(if (draft.enabled) COL_GOOD else TXT_SECONDARY)
        mixToggleChip.bgd = shape(if (draft.enabled) ColorMath.withAlpha(COL_GOOD, 0.16f) else BG_CHIP_DARK, Shape.FULL)

        // Drawer toggles
        beatSnapChip.text = if (draft.beatSnap) "ビート吸着 ON" else "ビート吸着 OFF"
        beatSnapChip.setTextColor(if (draft.beatSnap) COL_VOL else TXT_SECONDARY)
        beatSnapChip.bgd = shape(if (draft.beatSnap) ColorMath.withAlpha(COL_VOL, 0.18f) else BG_CHIP_DARK, Shape.FULL)

        val syncActive = effTMode != MixTempo.OFF && (resolvedTempo != null || bpmA == null || bpmB == null) && Build.VERSION.SDK_INT >= 23
        bpmSyncChip.text = "速度: ${MixTempo.shortLabel(effTMode, draft.outSpeed, draft.inSpeed)}"
        bpmSyncChip.setTextColor(if (syncActive) COL_EQ else TXT_SECONDARY)
        bpmSyncChip.bgd = shape(if (syncActive) ColorMath.withAlpha(COL_EQ, 0.16f) else BG_CHIP_DARK, Shape.FULL)

        // Bar pill & Track B metadata
        barsPillText.text = if (draft.curve == MixStyle.CUT) "Slam" else if (draft.bars == 1) "1 bar" else "${draft.bars} bars"
        val bpmVal = bpmB?.bpm ?: bpmA?.bpm
        bpmBadgeTv.text = if (bpmVal != null) "${bpmVal.roundToInt()} bpm" else "-- bpm"
        val displayKey = camB.ifEmpty { bpmB?.key.orEmpty() }
        if (displayKey.isNotEmpty()) {
            val wasGone = keyBadgeTv.visibility != View.VISIBLE
            keyBadgeTv.text = displayKey
            keyBadgeTv.bgd = shape(CamelotKey.badgeColor(camB), 5f)
            keyBadgeTv.visibility = View.VISIBLE
            if (wasGone && animateCurves) {
                keyBadgeTv.springs.scale.snapTo(0.82f)
                keyBadgeTv.springs.scale.animateTo(1f, Motion.spatialFast)
            }
        } else {
            keyBadgeTv.visibility = View.GONE
        }
        val effOut = MixStyle.computeTriggerMs(draft, durA)
        timingBadgeTv.text = "${fmtTime(effOut)} → ${fmtTime(draft.inStartMs)}"

        // 4-column parameter card
        volValTv.text = MixStyle.volumeLabel(draft.curve)
        eqValTv.text = MixEq.label(draft.eqMode)
        fxValTv.text = MixFx.label(draft.fxMode)
        spdValTv.text = MixTempo.shortLabel(effTMode, draft.outSpeed, draft.inSpeed)

        // Preset card highlights + caret
        presetCards.forEach { it.setSelectedState(it.preset == draft.preset, animate = animateCurves) }
        updateCaretTarget(animate = animateCurves)

        // Minimap + zoomed dual waveform stage
        overviewBar.syncFromDraft(animate = animateOverview)
        waveStage.update(draft, animate = animateCurves)
    }

    private fun updateCaretTarget(animate: Boolean) {
        val activeCard = presetCards.firstOrNull { it.preset == draft.preset } ?: return
        if (activeCard.width <= 0 || paramBox.width <= 0) return
        val cardCenterInScreen = activeCard.left + activeCard.width * 0.5f - presetScroll.scrollX
        val lo = dpf(26f)
        val hi = paramBox.width - dpf(26f)
        val targetInBox = (cardCenterInScreen - paramBox.left).coerceIn(minOf(lo, hi), maxOf(lo, hi))
        paramBox.setCaretX(targetInBox, animate)
    }

    private fun saveAndExit() {
        val latest = SetlistStore.get(setlistId)
        if (latest != null) {
            val updated = SetlistStore.save(latest.withTransition(pairIdx, draft))
            Player.updateActiveSetlist(updated)
            main.snack("Mix 設定を保存しました")
        }
        main.pop()
    }

    override fun onShown() {
        tickActive = true
        App.main.removeCallbacks(playheadTick)
        App.main.post(playheadTick)
        waveStage.syncPlayhead()
    }

    override fun onDestroy() {
        tickActive = false
        App.main.removeCallbacks(playheadTick)
        insetListener?.let { Insets.unlisten(it) }
        insetListener = null
    }

    override fun onPlayerChanged() {
        if (::waveStage.isInitialized) waveStage.syncPlayhead()
    }

    override fun handleBack(): Boolean {
        if (barsMenuOpen) {
            barsMenuOpen = false
            barsChevSpring.animateTo(0f, Motion.spatialFast)
            barsPickerWrap.setExpanded(false, animate = true)
            return true
        }
        if (openParamCol >= 0) {
            openParamCol = -1
            syncParamColIndicators()
            paramPickerWrap.setExpanded(false, animate = true)
            return true
        }
        if (nudgeOpen) { nudgeOpen = false; nudgeWrap.setExpanded(false, animate = true); return true }
        return false
    }

    // ----------------------------------------------------------------------- Zoomed-out dual-track overview minimap

    @SuppressLint("ViewConstructor")
    private inner class SpotifyOverviewBar(ctx: Context) : View(ctx) {
        private val trackBgP = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF232323.toInt(); style = Paint.Style.FILL }
        private val fillAP = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x55FFFFFF; style = Paint.Style.FILL }
        private val fillBP = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x55FFFFFF; style = Paint.Style.FILL }
        private val winAP = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = COL_VOL; style = Paint.Style.FILL }
        private val winBP = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = COL_FX; style = Paint.Style.FILL }
        private val lblP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = TXT_SECONDARY; textSize = dpf(9.5f); typeface = Fonts.weight(700); textAlign = Paint.Align.LEFT
        }
        private val r = RectF()
        private var dragRow = 0 // 1 = Track A, 2 = Track B
        private var animOutFrac = -1f
        private var animInFrac = -1f
        private var animFadeFracA = -1f
        private var animFadeFracB = -1f
        private val outFracSpring = Spring(0f, Motion.spatialFast) { v -> animOutFrac = v.coerceIn(0f, 1f); invalidate() }
        private val inFracSpring = Spring(0f, Motion.spatialFast) { v -> animInFrac = v.coerceIn(0f, 1f); invalidate() }
        private val fadeASpring = Spring(0f, Motion.spatialFast) { v -> animFadeFracA = v.coerceIn(0f, 1f); invalidate() }
        private val fadeBSpring = Spring(0f, Motion.spatialFast) { v -> animFadeFracB = v.coerceIn(0f, 1f); invalidate() }

        fun syncFromDraft(animate: Boolean) {
            val fadeMs = MixStyle.effectiveDurationMs(draft)
            val effOut = MixStyle.computeTriggerMs(draft, durA)
            val tOut = (effOut.toFloat() / durA.coerceAtLeast(1L)).coerceIn(0f, 1f)
            val tIn = (draft.inStartMs.toFloat() / durB.coerceAtLeast(1L)).coerceIn(0f, 1f)
            val tFA = (fadeMs.toFloat() / durA.coerceAtLeast(1L)).coerceIn(0f, 1f)
            val tFB = (fadeMs.toFloat() / durB.coerceAtLeast(1L)).coerceIn(0f, 1f)
            if (!animate || animOutFrac < 0f || dragRow != 0) {
                animOutFrac = tOut; animInFrac = tIn; animFadeFracA = tFA; animFadeFracB = tFB
                outFracSpring.snapTo(tOut); inFracSpring.snapTo(tIn); fadeASpring.snapTo(tFA); fadeBSpring.snapTo(tFB)
                invalidate()
            } else {
                outFracSpring.animateTo(tOut, Motion.spatialFast)
                inFracSpring.animateTo(tIn, Motion.spatialFast)
                fadeASpring.animateTo(tFA, Motion.spatialFast)
                fadeBSpring.animateTo(tFB, Motion.spatialFast)
            }
        }

        override fun onDraw(c: Canvas) {
            val w = width.toFloat(); val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            if (animOutFrac < 0f) syncFromDraft(animate = false)
            val labelW = dpf(16f)
            val barL = labelW
            val barW = (w - labelW).coerceAtLeast(dpf(40f))
            val rowH = dpf(9f)
            val topA = dpf(4f)
            val topB = (h - rowH - dpf(4f)).coerceAtLeast(topA + rowH + dpf(2f))

            // Track A overview (played portion left of Out + highlighted Out window)
            val outFrac = animOutFrac.coerceIn(0f, 1f)
            val winWA = (animFadeFracA * barW).coerceIn(dpf(10f), barW * 0.4f)
            val winLA = (barL + outFrac * barW).coerceIn(barL, (barL + barW - winWA).coerceAtLeast(barL))
            c.drawText("A", 0f, topA + rowH - dpf(1f), lblP)
            r.set(barL, topA, barL + barW, topA + rowH)
            c.drawRoundRect(r, rowH * 0.5f, rowH * 0.5f, trackBgP)
            r.set(barL, topA, winLA + winWA, topA + rowH)
            c.drawRoundRect(r, rowH * 0.5f, rowH * 0.5f, fillAP)
            r.set(winLA, topA, winLA + winWA, topA + rowH)
            c.drawRoundRect(r, rowH * 0.5f, rowH * 0.5f, winAP)

            // Track B overview (highlighted In window + remaining audible portion right of In)
            val inFrac = animInFrac.coerceIn(0f, 1f)
            val winWB = (animFadeFracB * barW).coerceIn(dpf(10f), barW * 0.4f)
            val winLB = (barL + inFrac * barW).coerceIn(barL, (barL + barW - winWB).coerceAtLeast(barL))
            c.drawText("B", 0f, topB + rowH - dpf(1f), lblP)
            r.set(barL, topB, barL + barW, topB + rowH)
            c.drawRoundRect(r, rowH * 0.5f, rowH * 0.5f, trackBgP)
            r.set(winLB, topB, barL + barW, topB + rowH)
            c.drawRoundRect(r, rowH * 0.5f, rowH * 0.5f, fillBP)
            r.set(winLB, topB, winLB + winWB, topB + rowH)
            c.drawRoundRect(r, rowH * 0.5f, rowH * 0.5f, winBP)
        }

        private fun scrubAt(x: Float, snap: Boolean) {
            val labelW = dpf(16f)
            val barW = (width.toFloat() - labelW).coerceAtLeast(1f)
            val frac = ((x - labelW) / barW).coerceIn(0f, 1f)
            if (dragRow == 1) {
                var target = (frac * durA).roundToLong().coerceIn(500L, (durA - 1_000L).coerceAtLeast(1_000L))
                if (snap && draft.beatSnap) target = MixStyle.snapToBeatMs(target, bpmA?.bpm).coerceIn(500L, (durA - 1_000L).coerceAtLeast(1_000L))
                draft = draft.copy(outStartMs = target, enabled = true)
            } else if (dragRow == 2) {
                var target = (frac * durB).roundToLong().coerceIn(0L, (durB - 4_000L).coerceAtLeast(0L))
                if (snap && draft.beatSnap) target = MixStyle.snapToBeatMs(target, bpmB?.bpm).coerceIn(0L, (durB - 4_000L).coerceAtLeast(0L))
                draft = draft.copy(inStartMs = target, enabled = true)
            }
            val effOut = MixStyle.computeTriggerMs(draft, durA)
            timingBadgeTv.text = "${fmtTime(effOut)} → ${fmtTime(draft.inStartMs)}"
            waveStage.update(draft, animate = false)
            syncFromDraft(animate = snap)
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    dragRow = if (e.y < height * 0.5f) 1 else 2
                    parent?.requestDisallowInterceptTouchEvent(true)
                    scrubAt(e.x, snap = false)
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    scrubAt(e.x, snap = false)
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    parent?.requestDisallowInterceptTouchEvent(false)
                    scrubAt(e.x, snap = true)
                    dragRow = 0
                    refreshUi(animateCurves = false)
                    return true
                }
            }
            return super.onTouchEvent(e)
        }
    }

    // ----------------------------------------------------------------------- 3-column outlined card with animated caret notch

    @SuppressLint("ViewConstructor")
    private class CaretParamFrame(ctx: Context) : FrameLayout(ctx) {
        private val fillP = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = 0xFF1A1A1A.toInt() }
        private val strokeP = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = dpf(1f); color = STROKE_SUBTLE }
        private val path = Path()
        private var caretX = 0f
        private val caretSpring = Spring(0f, SpringSpec(220f, 0.88f)) { v -> caretX = v; invalidate() }

        init { setWillNotDraw(false) }

        fun setCaretX(x: Float, animate: Boolean) {
            if (!animate || caretX <= 1f) caretSpring.snapTo(x) else caretSpring.animateTo(x)
        }

        override fun onDraw(c: Canvas) {
            val w = width.toFloat(); val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            val pad = dpf(1f)
            val caretH = dpf(7f)
            val caretHalf = dpf(7.5f)
            val rad = dpf(16f)
            val bot = (h - caretH - pad).coerceAtLeast(pad + rad * 2f)
            val lo = rad + caretHalf + dp(4)
            val hi = w - rad - caretHalf - dp(4)
            val cx = (if (caretX > 1f) caretX else w * 0.5f).coerceIn(minOf(lo, hi), maxOf(lo, hi))

            path.reset()
            path.moveTo(pad + rad, pad)
            path.lineTo(w - pad - rad, pad)
            path.quadTo(w - pad, pad, w - pad, pad + rad)
            path.lineTo(w - pad, bot - rad)
            path.quadTo(w - pad, bot, w - pad - rad, bot)
            path.lineTo(cx + caretHalf, bot)
            path.lineTo(cx, bot + caretH)
            path.lineTo(cx - caretHalf, bot)
            path.lineTo(pad + rad, bot)
            path.quadTo(pad, bot, pad, bot - rad)
            path.lineTo(pad, pad + rad)
            path.quadTo(pad, pad, pad + rad, pad)
            path.close()

            c.drawPath(path, fillP)
        }
    }

    // ----------------------------------------------------------------------- Spotify white/dark preset card

    @SuppressLint("ViewConstructor")
    private class PresetCard(ctx: Context, val preset: Int, onTap: () -> Unit) : LinearLayout(ctx) {
        private val bgDrawable = GradientDrawable().apply { cornerRadius = dpf(13f) }
        private var iconView: View? = null
        private val labelTv: TextView
        private var selP = 0f
        private val selSpring = Spring(0f, SpringSpec(280f, 0.88f)) { v ->
            selP = v.coerceIn(0f, 1f)
            applyStyle()
        }

        init {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER
            minimumWidth = dp(86)
            setPadding(dp(16), 0, dp(16), 0)
            bgd = bgDrawable
            if (preset == MixPreset.AUTO) {
                iconView = View(ctx)
                addView(iconView, lp(dp(15), dp(15), r = dp(5)))
            }
            labelTv = ctx.text(MixPreset.label(preset), Type.LabelLarge, TXT_PRIMARY, 1) {
                typeface = Fonts.weight(700)
                if (App.sdk < 21) paint.isFakeBoldText = true
            }
            addView(labelTv, lp(WRAP, WRAP))
            setOnClickListener { onTap() }
            Press.attach(this, 0.94f)
            applyStyle()
        }

        fun setSelectedState(selected: Boolean, animate: Boolean) {
            val target = if (selected) 1f else 0f
            if (animate) {
                if (selected && selSpring.target < 0.5f) {
                    springs.scale.snapTo(0.95f)
                    springs.scale.animateTo(1f, Motion.spatialFast)
                }
                selSpring.animateTo(target)
            } else {
                selSpring.snapTo(target)
            }
        }

        private fun applyStyle() {
            val bg = ColorMath.blend(BG_CARD_IDLE, TXT_PRIMARY, selP)
            val fg = ColorMath.blend(TXT_PRIMARY, BG_STUDIO, selP)
            bgDrawable.setColor(bg)
            labelTv.setTextColor(fg)
            iconView?.bgd = IconDrawable(Ic.SPARKLE, fg, dp(15))
            invalidate()
        }
    }

    // ----------------------------------------------------------------------- Interactive dual-waveform + 3-curve stage

    @SuppressLint("ViewConstructor")
    private inner class SpotifyWaveStage(ctx: Context) : View(ctx) {
        private val SAMPLES = 32
        private var tr = draft
        private var curVolA = FloatArray(SAMPLES + 1)
        private var curVolB = FloatArray(SAMPLES + 1)
        private var curEqA = FloatArray(SAMPLES + 1)
        private var curEqB = FloatArray(SAMPLES + 1)
        private var curFxA = FloatArray(SAMPLES + 1)
        private var curFxB = FloatArray(SAMPLES + 1)
        private var prevVolA = FloatArray(SAMPLES + 1)
        private var prevVolB = FloatArray(SAMPLES + 1)
        private var prevEqA = FloatArray(SAMPLES + 1)
        private var prevEqB = FloatArray(SAMPLES + 1)
        private var prevFxA = FloatArray(SAMPLES + 1)
        private var prevFxB = FloatArray(SAMPLES + 1)
        private var curEqAlpha = 1f; private var prevEqAlpha = 1f
        private var curFxAlpha = 1f; private var prevFxAlpha = 1f

        private var morphT = 1f
        private val morphSpring = Spring(1f, SpringSpec(210f, 0.88f)) { v -> morphT = v.coerceIn(0f, 1f); invalidate() }
        private var overlapFrac = 0.62f
        private val overlapSpring = Spring(0.62f, SpringSpec(200f, 0.88f)) { v -> overlapFrac = v.coerceIn(0.24f, 0.82f); invalidate() }
        private var enabledAlpha = 1f
        private val enabledSpring = Spring(1f, Motion.effectsDefault) { v -> enabledAlpha = v.coerceIn(0f, 1f); invalidate() }

        private var dragLane = 0 // 0 none, 1 top (Track A Out), 2 bottom (Track B In)
        private var downX = 0f; private var downY = 0f; private var dragging = false
        private var startOutMs = 0L; private var startInMs = 0L
        private val slop = ViewConfiguration.get(ctx).scaledTouchSlop
        private var playBtnRect = RectF()
        private var playPressed = false
        private var playBtnScale = 1f
        private val playBtnScaleSpring = Spring(1f, Motion.spatialFast) { v -> playBtnScale = v.coerceIn(0.82f, 1.12f); invalidate() }
        private var isPreviewPlaying = false
        private var playheadX = -1f
        private var lastDrawnPlayheadX = -1f
        private var playheadAlpha = 0f
        private val playheadAlphaSpring = Spring(0f, Motion.effectsFast) { v -> playheadAlpha = v.coerceIn(0f, 1f); invalidate() }
        private var snapHintUntil = 0L

        private val stageBoxP = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = BG_STAGE_CARD; style = Paint.Style.FILL }
        private val gridP = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = dpf(1f) }
        private val waveActiveP = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = WAVE_ACTIVE; style = Paint.Style.FILL }
        private val waveMutedP = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = WAVE_MUTED; style = Paint.Style.FILL }
        private val curveP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dpf(1.8f)
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            pathEffect = CornerPathEffect(dpf(8f))
        }
        private val playBgP = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF323232.toInt(); style = Paint.Style.FILL }
        private val headP = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xEEFFFFFF.toInt(); strokeWidth = dpf(2f) }
        private val headGlowP = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x44FFFFFF; strokeWidth = dpf(6f) }
        private val badgeBgP = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xDD1E1E1E.toInt(); style = Paint.Style.FILL }
        private val badgeTxtP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = TXT_PRIMARY; textSize = dpf(11.5f); typeface = Fonts.weight(700); textAlign = Paint.Align.CENTER
        }
        private val hintTxtP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x62FFFFFF; textSize = dpf(10f); typeface = Fonts.weight(500)
        }
        private val path = Path()
        private val rTmp = RectF()
        private val playIcon = IconDrawable(Ic.PLAY, TXT_PRIMARY, dp(22))
        private val pauseIcon = IconDrawable(Ic.PAUSE, TXT_PRIMARY, dp(22))
        private val seedA = songA.videoId.hashCode()
        private val seedB = songB.videoId.hashCode()

        init {
            sampleTarget(tr, intoPrev = true)
            sampleTarget(tr, intoPrev = false)
            overlapSpring.snapTo(targetOverlapFrac(tr))
            enabledSpring.snapTo(if (tr.enabled) 1f else 0.28f)
        }

        private fun targetOverlapFrac(t: MixTransition): Float = when {
            !t.enabled -> 0.26f
            t.curve == MixStyle.CUT -> 0.26f
            t.bars <= 1 -> 0.34f
            t.bars == 2 -> 0.48f
            t.bars <= 4 -> 0.62f
            t.bars <= 8 -> 0.72f
            else -> 0.80f
        }

        private fun sampleTarget(t: MixTransition, intoPrev: Boolean) {
            val vA = if (intoPrev) prevVolA else curVolA
            val vB = if (intoPrev) prevVolB else curVolB
            val eA = if (intoPrev) prevEqA else curEqA
            val eB = if (intoPrev) prevEqB else curEqB
            val fA = if (intoPrev) prevFxA else curFxA
            val fB = if (intoPrev) prevFxB else curFxB
            for (i in 0..SAMPLES) {
                val u = i.toFloat() / SAMPLES
                val (va, vb) = MixStyle.computeGains(u, t.curve)
                val (ea, eb) = MixEq.levelsAt(u, t.eqMode)
                val (fa, fb) = MixFx.levelsAt(u, t.fxMode)
                vA[i] = va; vB[i] = vb
                eA[i] = ea; eB[i] = eb
                fA[i] = fa; fB[i] = fb
            }
            val eqA = if (t.eqMode != MixEq.OFF) 1f else 0f
            val fxA = if (t.fxMode != MixFx.OFF) 1f else 0f
            if (intoPrev) { prevEqAlpha = eqA; prevFxAlpha = fxA } else { curEqAlpha = eqA; curFxAlpha = fxA }
        }

        private fun snapshotCurrentToPrev() {
            val m = morphT
            for (i in 0..SAMPLES) {
                prevVolA[i] = lerp(prevVolA[i], curVolA[i], m)
                prevVolB[i] = lerp(prevVolB[i], curVolB[i], m)
                prevEqA[i] = lerp(prevEqA[i], curEqA[i], m)
                prevEqB[i] = lerp(prevEqB[i], curEqB[i], m)
                prevFxA[i] = lerp(prevFxA[i], curFxA[i], m)
                prevFxB[i] = lerp(prevFxB[i], curFxB[i], m)
            }
            prevEqAlpha = lerp(prevEqAlpha, curEqAlpha, m)
            prevFxAlpha = lerp(prevFxAlpha, curFxAlpha, m)
        }

        fun update(next: MixTransition, animate: Boolean) {
            tr = next
            if (animate) {
                snapshotCurrentToPrev()
                sampleTarget(next, intoPrev = false)
                morphSpring.snapTo(0f)
                morphSpring.animateTo(1f)
                overlapSpring.animateTo(targetOverlapFrac(next))
                enabledSpring.animateTo(if (next.enabled) 1f else 0.28f)
            } else {
                sampleTarget(next, intoPrev = true)
                sampleTarget(next, intoPrev = false)
                morphSpring.snapTo(1f)
                overlapSpring.snapTo(targetOverlapFrac(next))
                enabledSpring.snapTo(if (next.enabled) 1f else 0.28f)
            }
            invalidate()
        }

        fun syncPlayhead() {
            val prev = Player.activeSetlistId == "__preview__"
            val active = prev && Player.isActive
            val w = width.toFloat()
            val prevX = playheadX
            val prevPlaying = isPreviewPlaying
            isPreviewPlaying = active
            if (!prev || w <= 0f) {
                playheadX = -1f
            } else {
                val overlapW = w * overlapFrac
                val zL = (w - overlapW) * 0.5f
                val fadeMs = MixStyle.effectiveDurationMs(tr).coerceAtLeast(300L).toFloat()
                val pxPerMs = overlapW / fadeMs
                val trigMs = MixStyle.computeTriggerMs(tr, durA)
                playheadX = when {
                    Player.isCrossfading -> zL + Player.crossfadeProgress.coerceIn(0f, 1f) * overlapW
                    Player.current?.videoId == songA.videoId -> (zL + (Player.position - trigMs) * pxPerMs).coerceIn(0f, w)
                    Player.current?.videoId == songB.videoId -> (zL + (Player.position - tr.inStartMs) * pxPerMs).coerceIn(0f, w)
                    else -> -1f
                }
            }
            if (playheadX >= 0f) lastDrawnPlayheadX = playheadX
            val wantHeadA = if (playheadX >= 0f) 1f else 0f
            if (abs(playheadAlphaSpring.target - wantHeadA) > 0.01f) {
                playheadAlphaSpring.animateTo(wantHeadA, Motion.effectsFast)
            }
            if (prevPlaying != isPreviewPlaying || abs(prevX - playheadX) > 0.5f || android.os.SystemClock.uptimeMillis() < snapHintUntil + 50L) invalidate()
        }

        /** Deterministic continuous waveform envelope with beat transients aligned to song BPM. */
        private fun waveAmp(seed: Int, timeSec: Float, trackBpm: Float?): Float {
            if (timeSec < 0f) return 0.04f
            val beatFreq = (trackBpm ?: 128f) / 60f
            val beatPhase = (timeSec * beatFreq) % 1f
            val kick = if (beatPhase < 0.16f) 1f - beatPhase / 0.16f else 0f
            val idx = (timeSec * 14f).toInt()
            var h = (idx * 374761393) xor (seed * 668265263)
            h = (h xor (h ushr 13)) * 1274126177
            val r = ((h ushr 16) and 0xFF) / 255f
            val phrase = 0.62f + 0.38f * abs(sin(timeSec * 0.37 + (seed and 15))).toFloat()
            return (0.14f + 0.54f * r * phrase + 0.36f * kick).coerceIn(0.10f, 1f)
        }

        override fun onDraw(c: Canvas) {
            val w = width.toFloat(); val h = height.toFloat()
            if (w <= 0f || h <= 0f) return

            val boxTop = dpf(6f)
            val boxBot = (h - dpf(14f)).coerceAtLeast(boxTop + dpf(64f))
            val boxH = (boxBot - boxTop).coerceAtLeast(dpf(64f))
            val overlapW = w * overlapFrac
            val zL = (w - overlapW) * 0.5f
            val zR = zL + overlapW
            val midY = boxTop + boxH * 0.5f

            // 1) Rounded charcoal center overlap frame
            rTmp.set(zL, boxTop, zR, boxBot)
            c.drawRoundRect(rTmp, dpf(18f), dpf(18f), stageBoxP)

            // 2) Musical beatgrid lines (brighter on bar downbeats, subtle on inner beats)
            val totalBeats = (tr.bars * 4).coerceIn(4, 48)
            val stepBeat = if (totalBeats > 32) 2 else 1
            var b = stepBeat
            while (b < totalBeats) {
                val gx = zL + overlapW * (b.toFloat() / totalBeats)
                val isBar = b % 4 == 0
                gridP.color = if (isBar) 0x26FFFFFF else 0x0EFFFFFF
                c.drawLine(gx, boxTop + dpf(10f), gx, (boxBot - dpf(10f)).coerceAtLeast(boxTop + dpf(12f)), gridP)
                b += stepBeat
            }

            // 3) Dense mirrored waveforms for Track A (top) & Track B (bottom) — safe on compact/cover heights
            val laneOuterPad = minOf(dpf(18f), boxH * 0.16f)
            val laneMidGap = minOf(dpf(12f), boxH * 0.10f)
            val laneATop = boxTop + laneOuterPad
            val laneABot = (midY - laneMidGap).coerceAtLeast(laneATop + dpf(8f))
            val laneBTop = midY + laneMidGap
            val laneBBot = (boxBot - laneOuterPad).coerceAtLeast(laneBTop + dpf(8f))
            val cyA = (laneATop + laneABot) * 0.5f
            val cyB = (laneBTop + laneBBot) * 0.5f
            val halfHA = (laneABot - laneATop) * 0.5f
            val halfHB = (laneBBot - laneBTop) * 0.5f

            val effOutMs = MixStyle.computeTriggerMs(tr, durA)
            val fadeMs = MixStyle.effectiveDurationMs(tr).coerceAtLeast(500L)
            val msPerPx = fadeMs.toFloat() / overlapW.coerceAtLeast(1f)
            val barStep = dpf(3.2f)
            val barW = dpf(2.0f)
            val nBars = (w / barStep).toInt().coerceAtLeast(24)

            for (i in 0 until nBars) {
                val x = (i + 0.5f) * barStep
                val tA = (effOutMs + (x - zL) * msPerPx) / 1000f
                val tB = (tr.inStartMs + (x - zL) * msPerPx) / 1000f

                val ampA = waveAmp(seedA, tA, bpmA?.bpm)
                val activeA = x <= zR
                val hA = halfHA * (0.14f + 0.86f * ampA) * (if (tA > durA / 1000f) 0.25f else 1f)
                val pA = if (activeA) waveActiveP else waveMutedP
                pA.alpha = if (activeA) (225 * (0.55f + 0.45f * enabledAlpha)).toInt() else 190
                rTmp.set(x - barW * 0.5f, cyA - hA, x + barW * 0.5f, cyA + hA)
                c.drawRoundRect(rTmp, barW, barW, pA)

                val ampB = waveAmp(seedB, tB, bpmB?.bpm)
                val activeB = x >= zL
                val hB = halfHB * (0.14f + 0.86f * ampB) * (if (tB < 0f) 0.20f else 1f)
                val pB = if (activeB) waveActiveP else waveMutedP
                pB.alpha = if (activeB) (225 * (0.55f + 0.45f * enabledAlpha)).toInt() else 190
                rTmp.set(x - barW * 0.5f, cyB - hB, x + barW * 0.5f, cyB + hB)
                c.drawRoundRect(rTmp, barW, barW, pB)
            }

            // 4) Three color-coded spring-morphed automation curves inside overlap window
            if (enabledAlpha > 0.05f) {
                val eqVis = lerp(prevEqAlpha, curEqAlpha, morphT) * enabledAlpha
                val fxVis = lerp(prevFxAlpha, curFxAlpha, morphT) * enabledAlpha
                if (fxVis > 0.02f) {
                    drawMorphedCurve(c, zL, overlapW, laneATop, laneABot, prevFxA, curFxA, COL_FX, fxVis, offsetPx = dpf(4f))
                    drawMorphedCurve(c, zL, overlapW, laneBTop, laneBBot, prevFxB, curFxB, COL_FX, fxVis, offsetPx = -dpf(4f))
                }
                if (eqVis > 0.02f) {
                    drawMorphedCurve(c, zL, overlapW, laneATop, laneABot, prevEqA, curEqA, COL_EQ, eqVis, offsetPx = dpf(1.5f))
                    drawMorphedCurve(c, zL, overlapW, laneBTop, laneBBot, prevEqB, curEqB, COL_EQ, eqVis, offsetPx = -dpf(1.5f))
                }
                drawMorphedCurve(c, zL, overlapW, laneATop - dpf(4f), laneABot, prevVolA, curVolA, COL_VOL, enabledAlpha, offsetPx = 0f)
                drawMorphedCurve(c, zL, overlapW, laneBTop, laneBBot + dpf(4f), prevVolB, curVolB, COL_VOL, enabledAlpha, offsetPx = 0f)
            }

            // 5) Live playhead line during preview (fades smoothly in/out via spring)
            val drawHeadX = if (playheadX >= 0f) playheadX else lastDrawnPlayheadX
            if (playheadAlpha > 0.01f && drawHeadX in 0f..w) {
                headGlowP.alpha = (0x44 * playheadAlpha).roundToInt().coerceIn(0, 255)
                headP.alpha = (0xEE * playheadAlpha).roundToInt().coerceIn(0, 255)
                c.drawLine(drawHeadX, boxTop + dpf(6f), drawHeadX, (boxBot - dpf(6f)).coerceAtLeast(boxTop + dpf(8f)), headGlowP)
                c.drawLine(drawHeadX, boxTop + dpf(6f), drawHeadX, (boxBot - dpf(6f)).coerceAtLeast(boxTop + dpf(8f)), headP)
            }

            // 6) Center floating circular Play / Pause button (spring-scaled press feedback)
            val btnR = dpf(24f) * playBtnScale
            val cx = w * 0.5f
            playBtnRect.set(cx - dpf(24f), midY - dpf(24f), cx + dpf(24f), midY + dpf(24f))
            c.drawCircle(cx, midY, btnR, playBgP)
            val ic = if (isPreviewPlaying) pauseIcon else playIcon
            val icHalf = (dpf(11f) * playBtnScale).roundToInt().coerceAtLeast(dp(8))
            val icShift = if (isPreviewPlaying) 0 else dp(1)
            ic.setBounds(cx.roundToInt() - icHalf + icShift, midY.roundToInt() - icHalf, cx.roundToInt() + icHalf + icShift, midY.roundToInt() + icHalf)
            ic.draw(c)

            // 7) Live drag timestamp pill or beat-snap confirmation pill
            val now = android.os.SystemClock.uptimeMillis()
            if (dragging && dragLane != 0) {
                val snapTag = if (tr.beatSnap) " • ビート吸着" else ""
                val txt = if (dragLane == 1) "曲A Out  ${fmtTimeTenths(effOutMs)}$snapTag" else "曲B In  ${fmtTimeTenths(tr.inStartMs)}$snapTag"
                val tw = badgeTxtP.measureText(txt) + dpf(24f)
                val th = dpf(24f)
                val by = if (dragLane == 1) boxTop + dpf(8f) else boxBot - th - dpf(8f)
                rTmp.set(cx - tw * 0.5f, by, cx + tw * 0.5f, by + th)
                c.drawRoundRect(rTmp, th * 0.5f, th * 0.5f, badgeBgP)
                c.drawText(txt, cx, by + th * 0.68f, badgeTxtP)
            } else if (now < snapHintUntil) {
                val txt = "ビートグリッドに吸着 ✓"
                val tw = badgeTxtP.measureText(txt) + dpf(22f)
                val th = dpf(22f)
                val by = boxTop + dpf(8f)
                rTmp.set(cx - tw * 0.5f, by, cx + tw * 0.5f, by + th)
                c.drawRoundRect(rTmp, th * 0.5f, th * 0.5f, badgeBgP)
                c.drawText(txt, cx, by + th * 0.68f, badgeTxtP)
            } else {
                hintTxtP.textAlign = Paint.Align.LEFT
                c.drawText("← 横ドラッグで曲A Out", dpf(12f), boxTop + dpf(14f), hintTxtP)
                hintTxtP.textAlign = Paint.Align.RIGHT
                c.drawText("横ドラッグで曲B In →", w - dpf(12f), boxBot - dpf(6f), hintTxtP)
            }
        }

        private fun drawMorphedCurve(
            c: Canvas,
            zL: Float,
            overlapW: Float,
            topY: Float,
            botY: Float,
            prevArr: FloatArray,
            curArr: FloatArray,
            color: Int,
            alphaFactor: Float,
            offsetPx: Float,
        ) {
            val spanY = (botY - topY).coerceAtLeast(1f)
            val minY = minOf(topY - dpf(5f), botY + dpf(5f))
            val maxY = maxOf(topY - dpf(5f), botY + dpf(5f))
            path.reset()
            for (i in 0..SAMPLES) {
                val u = i.toFloat() / SAMPLES
                val x = zL + u * overlapW
                val v = lerp(prevArr[i], curArr[i], morphT).coerceIn(0f, 1f)
                val y = (botY - v * spanY + offsetPx).coerceIn(minY, maxY)
                if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            curveP.color = ColorMath.withAlpha(color, (0.94f * alphaFactor).coerceIn(0f, 1f))
            c.drawPath(path, curveP)
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(e: MotionEvent): Boolean {
            val w = width.toFloat().coerceAtLeast(1f)
            val h = height.toFloat().coerceAtLeast(1f)
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.x; downY = e.y; dragging = false
                    val hitPlay = playBtnRect.contains(e.x, e.y) ||
                        ((e.x - playBtnRect.centerX()) * (e.x - playBtnRect.centerX()) +
                            (e.y - playBtnRect.centerY()) * (e.y - playBtnRect.centerY()) <= dpf(30f) * dpf(30f))
                    if (hitPlay) {
                        playPressed = true
                        playBtnScaleSpring.animateTo(0.90f, Motion.spatialFast)
                        dragLane = 0
                        invalidate()
                        return true
                    }
                    playPressed = false
                    dragLane = if (e.y < h * 0.5f) 1 else 2
                    startOutMs = MixStyle.computeTriggerMs(tr, durA)
                    startInMs = tr.inStartMs
                    parent?.requestDisallowInterceptTouchEvent(true)
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.x - downX
                    if (playPressed) {
                        if (abs(dx) > slop || abs(e.y - downY) > slop) {
                            playPressed = false
                            playBtnScaleSpring.animateTo(1f, Motion.spatialFast)
                            invalidate()
                        }
                        return true
                    }
                    if (!dragging && abs(dx) > slop * 0.6f) {
                        dragging = true
                        parent?.requestDisallowInterceptTouchEvent(true)
                    }
                    if (dragging && dragLane != 0) {
                        val overlapW = (w * overlapFrac).coerceAtLeast(dpf(60f))
                        val fadeMs = MixStyle.effectiveDurationMs(tr).coerceAtLeast(1_500L)
                        val deltaMs = (-dx / overlapW * fadeMs).toLong()
                        if (dragLane == 1) {
                            val nextOut = (startOutMs + deltaMs).coerceIn(500L, (durA - 1_000L).coerceAtLeast(1_000L))
                            draft = draft.copy(outStartMs = nextOut, enabled = true)
                        } else {
                            val nextIn = (startInMs + deltaMs).coerceIn(0L, (durB - 4_000L).coerceAtLeast(0L))
                            draft = draft.copy(inStartMs = nextIn, enabled = true)
                        }
                        tr = draft
                        val effOut = MixStyle.computeTriggerMs(draft, durA)
                        timingBadgeTv.text = "${fmtTime(effOut)} → ${fmtTime(draft.inStartMs)}"
                        overviewBar.syncFromDraft(animate = false)
                        invalidate()
                    }
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    parent?.requestDisallowInterceptTouchEvent(false)
                    if (playPressed && e.actionMasked == MotionEvent.ACTION_UP) {
                        playPressed = false
                        playBtnScaleSpring.snapTo(1.06f)
                        playBtnScaleSpring.animateTo(1f, Motion.spatialFast)
                        if (isPreviewPlaying) {
                            Player.toggle()
                        } else {
                            Player.previewSetlistTransition(songA, songB, draft)
                            main.snack("つなぎをプレビュー再生中…")
                        }
                        syncPlayhead()
                        invalidate()
                        return true
                    }
                    if (playPressed) {
                        playPressed = false
                        playBtnScaleSpring.animateTo(1f, Motion.spatialFast)
                    }
                    if (dragging) {
                        if (draft.beatSnap) {
                            if (dragLane == 1 && bpmA != null) {
                                val snapped = MixStyle.snapToBeatMs(MixStyle.computeTriggerMs(draft, durA), bpmA!!.bpm)
                                    .coerceIn(500L, (durA - 1_000L).coerceAtLeast(1_000L))
                                draft = draft.copy(outStartMs = snapped)
                                snapHintUntil = android.os.SystemClock.uptimeMillis() + 900L
                            } else if (dragLane == 2 && bpmB != null) {
                                val snapped = MixStyle.snapToBeatMs(draft.inStartMs, bpmB!!.bpm)
                                    .coerceIn(0L, (durB - 4_000L).coerceAtLeast(0L))
                                draft = draft.copy(inStartMs = snapped)
                                snapHintUntil = android.os.SystemClock.uptimeMillis() + 900L
                            }
                        }
                        dragging = false
                        dragLane = 0
                        refreshUi(animateCurves = false)
                    } else {
                        dragLane = 0
                    }
                    invalidate()
                    return true
                }
            }
            return super.onTouchEvent(e)
        }

        private fun fmtTimeTenths(ms: Long): String {
            val c = ms.coerceAtLeast(0L)
            val totalSec = c / 1000L
            val tenths = ((c % 1000L) / 100L).toInt()
            return if (tenths == 0) fmtTime(c) else "${totalSec / 60}:${String.format(Locale.US, "%02d", totalSec % 60)}.$tenths"
        }
    }
}
