package app.soniva.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.text.TextPaint
import android.text.TextUtils
import android.view.MotionEvent
import android.view.View
import app.soniva.App
import app.soniva.AppTheme
import app.soniva.PlayerTheme
import app.soniva.Prefs
import app.soniva.TabBarStyle
import app.soniva.WaveformPos
import app.soniva.player.AudioSpectrumRenderer
import app.soniva.player.Player
import app.soniva.player.SpectrumMath
import app.soniva.player.WaveformMath
import app.soniva.screens.SpeedDialData
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

enum class PreviewFocus { FULL, ARTWORK, CONTROLS, SPEED_DIAL, SPECTRUM, TAB_BAR }

/** Pure-Kotlin continuous camera framing calculator for dual-phone (Home left, Player right) portrait <-> landscape preview (unit-tested on JVM). */
object PreviewCameraMath {
    data class Transform(val zoom: Float, val panX: Float, val panY: Float)

    data class PairLayout(
        val homeL: Float,
        val homeT: Float,
        val playerL: Float,
        val playerT: Float,
        val phoneW: Float,
        val phoneH: Float,
        val gap: Float,
    ) {
        val homeRelX: Float get() = -(phoneW + gap) * 0.5f
        val playerRelX: Float get() = (phoneW + gap) * 0.5f
    }

    /** Places two equal-size phones side-by-side centered inside [availW] x [availH]: Home on the LEFT, Player on the RIGHT. */
    fun pairLayout(
        availW: Float,
        availH: Float,
        aspect: Float,
        gapFrac: Float = 0.085f,
    ): PairLayout {
        val aw = availW.coerceAtLeast(1f)
        val ah = availH.coerceAtLeast(1f)
        val a = aspect.coerceAtLeast(0.1f)
        val gf = gapFrac.coerceIn(0.02f, 0.25f)
        val ph = min(ah, aw / (a * (2f + gf)))
        val pw = ph * a
        val gap = pw * gf
        val totalW = pw * 2f + gap
        val left = (aw - totalW) * 0.5f
        val top = (ah - ph) * 0.5f
        return PairLayout(
            homeL = left,
            homeT = top,
            playerL = left + pw + gap,
            playerT = top,
            phoneW = pw,
            phoneH = ph,
            gap = gap,
        )
    }

    fun target(
        focus: PreviewFocus,
        basePhoneW: Float,
        basePhoneH: Float,
        availW: Float,
        availH: Float,
        landscape: Boolean = false,
    ): Transform {
        if (focus == PreviewFocus.FULL || basePhoneW <= 1f || basePhoneH <= 1f || availW <= 1f || availH <= 1f) {
            return Transform(1f, 0f, 0f)
        }
        if (landscape) {
            val maxZoomH = ((availH * 0.94f) / basePhoneH).coerceAtLeast(1f)
            val z = min(1.34f, maxZoomH)
            if (z <= 1.02f) return Transform(1f, 0f, 0f)
            val anchorX = when (focus) {
                PreviewFocus.ARTWORK -> 0.27f
                PreviewFocus.CONTROLS -> 0.73f
                PreviewFocus.SPECTRUM -> 0.30f
                PreviewFocus.SPEED_DIAL -> 0.50f
                PreviewFocus.TAB_BAR -> 0.50f
                PreviewFocus.FULL -> 0.50f
            }
            val rawPanX = (0.50f - anchorX) * basePhoneW * z
            val maxPanX = ((basePhoneW * z - availW) * 0.5f + availW * 0.06f).coerceAtLeast(0f)
            return Transform(z, rawPanX.coerceIn(-maxPanX, maxPanX), 0f)
        }
        val maxZoomW = ((availW * 0.94f) / basePhoneW).coerceAtLeast(1f)
        val z = min(1.36f, maxZoomW)
        if (z <= 1.02f) return Transform(1f, 0f, 0f)
        val anchorFrac = when (focus) {
            PreviewFocus.ARTWORK -> 0.34f
            PreviewFocus.CONTROLS -> 0.74f
            PreviewFocus.SPECTRUM -> 0.52f
            PreviewFocus.SPEED_DIAL -> 0.44f
            PreviewFocus.TAB_BAR -> 0.88f
            PreviewFocus.FULL -> 0.50f
        }
        val rawPan = (0.50f - anchorFrac) * basePhoneH * z
        val maxPan = ((basePhoneH * z - availH) * 0.5f + availH * 0.06f).coerceAtLeast(0f)
        return Transform(z, 0f, rawPan.coerceIn(-maxPan, maxPan))
    }

    /** Continuously interpolates single-phone focus camera between Portrait (landFrac=0) and Landscape (landFrac=1). */
    fun targetContinuous(
        focus: PreviewFocus,
        portW: Float,
        portH: Float,
        landW: Float,
        landH: Float,
        availW: Float,
        availH: Float,
        landFrac: Float,
    ): Transform {
        val lf = landFrac.coerceIn(0f, 1f)
        if (focus == PreviewFocus.FULL) return Transform(1f, 0f, 0f)
        val p = target(focus, portW, portH, availW, availH, landscape = false)
        val l = target(focus, landW, landH, availW, availH, landscape = true)
        return Transform(
            zoom = lerp(p.zoom, l.zoom, lf),
            panX = lerp(p.panX, l.panX, lf),
            panY = lerp(p.panY, l.panY, lf),
        )
    }

    /** Dual-phone camera target: FULL shows both phones; SPEED_DIAL/TAB_BAR focus LEFT (Home); ARTWORK/CONTROLS/SPECTRUM focus RIGHT (Player). */
    fun targetDual(
        focus: PreviewFocus,
        pair: PairLayout,
        availW: Float,
        availH: Float,
        landscape: Boolean = false,
    ): Transform {
        if (focus == PreviewFocus.FULL || pair.phoneW <= 1f || pair.phoneH <= 1f || availW <= 1f || availH <= 1f) {
            return Transform(1f, 0f, 0f)
        }
        val isHome = focus == PreviewFocus.SPEED_DIAL || focus == PreviewFocus.TAB_BAR
        val phoneRelX = if (isHome) pair.homeRelX else pair.playerRelX
        if (landscape) {
            val maxZoomH = ((availH * 0.92f) / pair.phoneH).coerceAtLeast(1f)
            val singleFitW = ((availW * 0.94f) / pair.phoneW).coerceAtLeast(1f)
            val wantZoom = when {
                focus == PreviewFocus.TAB_BAR -> min(maxZoomH, singleFitW * 1.24f).coerceIn(1f, 2.40f)
                isHome -> min(maxZoomH, singleFitW * 1.12f).coerceIn(1f, 2.25f)
                else -> min(maxZoomH, singleFitW * 1.32f).coerceIn(1f, 2.55f)
            }
            val z = wantZoom.coerceAtLeast(1f)
            val anchorX = when (focus) {
                PreviewFocus.ARTWORK -> 0.27f
                PreviewFocus.CONTROLS -> 0.73f
                PreviewFocus.SPECTRUM -> 0.68f
                else -> 0.50f
            }
            val maxInnerPanX = ((pair.phoneW * z - availW) * 0.5f + availW * 0.06f).coerceAtLeast(0f)
            val innerPanX = ((0.50f - anchorX) * pair.phoneW * z).coerceIn(-maxInnerPanX, maxInnerPanX)
            val anchorY = when (focus) {
                PreviewFocus.TAB_BAR -> 0.84f
                PreviewFocus.SPEED_DIAL -> 0.52f
                PreviewFocus.SPECTRUM -> 0.56f
                else -> 0.50f
            }
            val maxPanY = ((pair.phoneH * z - availH) * 0.5f + availH * 0.05f).coerceAtLeast(0f)
            val panY = ((0.50f - anchorY) * pair.phoneH * z).coerceIn(-maxPanY, maxPanY)
            return Transform(z, -phoneRelX * z + innerPanX, panY)
        }
        val maxZoomW = ((availW * 0.90f) / pair.phoneW).coerceAtLeast(1f)
        val wantPortZoom = when {
            focus == PreviewFocus.TAB_BAR -> 1.54f
            isHome -> 1.42f
            else -> 1.38f
        }
        val z = min(wantPortZoom, maxZoomW).coerceAtLeast(1f)
        val anchorY = when (focus) {
            PreviewFocus.ARTWORK -> 0.34f
            PreviewFocus.CONTROLS -> 0.74f
            PreviewFocus.SPECTRUM -> 0.68f
            PreviewFocus.SPEED_DIAL -> 0.44f
            PreviewFocus.TAB_BAR -> 0.88f
            PreviewFocus.FULL -> 0.50f
        }
        val maxPanY = ((pair.phoneH * z - availH) * 0.5f + availH * 0.06f).coerceAtLeast(0f)
        val panY = ((0.50f - anchorY) * pair.phoneH * z).coerceIn(-maxPanY, maxPanY)
        return Transform(z, -phoneRelX * z, panY)
    }

    /** Continuously interpolates dual-phone focus camera between Portrait (landFrac=0) and Landscape (landFrac=1). */
    fun targetDualContinuous(
        focus: PreviewFocus,
        portPair: PairLayout,
        landPair: PairLayout,
        availW: Float,
        availH: Float,
        landFrac: Float,
    ): Transform {
        val lf = landFrac.coerceIn(0f, 1f)
        if (focus == PreviewFocus.FULL) return Transform(1f, 0f, 0f)
        val p = targetDual(focus, portPair, availW, availH, landscape = false)
        val l = targetDual(focus, landPair, availW, availH, landscape = true)
        return Transform(
            zoom = lerp(p.zoom, l.zoom, lf),
            panX = lerp(p.panX, l.panX, lf),
            panY = lerp(p.panY, l.panY, lf),
        )
    }

    /**
     * Vertical stack for Cover-Display Appearance preview:
     * TOP = Cover-Display Now Playing, BOTTOM = Cover-Display Home.
     */
    fun coverVerticalStack(
        availW: Float,
        availH: Float,
        aspect: Float = 374f / 360f,
        gapFrac: Float = 0.085f,
    ): PairLayout {
        val aw = availW.coerceAtLeast(1f)
        val ah = availH.coerceAtLeast(1f)
        val a = aspect.coerceAtLeast(0.4f)
        val gf = gapFrac.coerceIn(0.03f, 0.25f)
        val ph = min(aw / a, ah / (2f + gf))
        val pw = ph * a
        val gap = ph * gf
        val totalH = ph * 2f + gap
        val left = (aw - pw) * 0.5f
        val top = (ah - totalH) * 0.5f
        return PairLayout(
            homeL = left,
            homeT = top + ph + gap,
            playerL = left,
            playerT = top,
            phoneW = pw,
            phoneH = ph,
            gap = gap,
        )
    }

    /** Focus camera target for the vertical Cover-Display stack (Player TOP, Home BOTTOM). */
    fun targetCoverVertical(
        focus: PreviewFocus,
        stack: PairLayout,
        availW: Float,
        availH: Float,
    ): Transform {
        if (focus == PreviewFocus.FULL || stack.phoneW <= 1f || stack.phoneH <= 1f || availW <= 1f || availH <= 1f) {
            return Transform(1f, 0f, 0f)
        }
        val isHome = focus == PreviewFocus.SPEED_DIAL || focus == PreviewFocus.TAB_BAR
        val relY = if (isHome) (stack.phoneH + stack.gap) * 0.5f else -(stack.phoneH + stack.gap) * 0.5f
        val maxZoomW = ((availW * 0.96f) / stack.phoneW).coerceAtLeast(1f)
        val maxZoomH = ((availH * 0.86f) / stack.phoneH).coerceAtLeast(1f)
        val z = min(1.38f, min(maxZoomW, maxZoomH)).coerceAtLeast(1f)
        return Transform(z, 0f, -relY * z)
    }
}

/** Pure-Kotlin persistent-tile Speed Dial geometry & smooth morph interpolator for Home preview (JVM unit-tested). */
object HomePreviewGridMath {
    const val DICE_ID = -1

    data class TileSlot(val id: Int, val left: Float, val top: Float, val size: Float, val alpha: Float = 1f)
    data class GridLayout(val tiles: List<TileSlot>, val gridBottom: Float)

    /**
     * Computes persistent-ID tile rects in phone-local coordinates (relative to phone top-left `(0, 0)`).
     * Song jackets keep stable IDs `0, 1, 2...` and Dice keeps [DICE_ID], so changing rows / paged / square
     * glides existing jackets directly to their new slots while smoothly fading added/removed tiles.
     */
    fun compute(
        phoneW: Float,
        u: Float,
        lp: Float,
        pad: Float,
        gridTop: Float,
        maxGridH: Float,
        rows: Int,
        paged: Boolean,
        square: Boolean,
    ): GridLayout {
        val rCount = rows.coerceIn(1, 4)
        val innerW = (phoneW - pad * 2f).coerceAtLeast(36f)
        val tileGap = (if (rCount >= 4) 3.0f else 4.2f) * u
        val out = ArrayList<TileSlot>(18)
        if (paged) {
            val cols = SpeedDialData.pageCols(rCount, square)
            val maxTileW = (innerW - tileGap * (cols - 1)) / cols.toFloat()
            val maxTileH = (maxGridH - tileGap * (rCount - 1)) / rCount.toFloat()
            val tileSz = min(maxTileW, maxTileH).coerceAtLeast(10f * u)
            val gridW = tileSz * cols + tileGap * (cols - 1)
            val gridH = tileSz * rCount + tileGap * (rCount - 1)
            val gridL = pad + (innerW - gridW) * 0.5f
            val hasDice = SpeedDialData.pagedHasStationaryDice(rCount, cols)
            var idx = 0
            for (r in 0 until rCount) {
                for (c in 0 until cols) {
                    val tx = gridL + c * (tileSz + tileGap)
                    val ty = gridTop + r * (tileSz + tileGap)
                    if (hasDice && r == rCount - 1 && c == cols - 1) {
                        out.add(TileSlot(DICE_ID, tx, ty, tileSz, 1f))
                    } else {
                        out.add(TileSlot(idx++, tx, ty, tileSz, 1f))
                    }
                }
            }
            return GridLayout(out, gridTop + gridH)
        } else {
            val visCols = lerp(2.35f, 4.6f, lp)
            val maxTileW = (innerW - tileGap * 2f) / visCols
            val maxTileH = (maxGridH - tileGap * (rCount - 1)) / rCount.toFloat()
            val tileSz = min(maxTileW, maxTileH).coerceAtLeast(10f * u)
            val gridH = tileSz * rCount + tileGap * (rCount - 1)
            val gridL = pad
            val colsToDraw = (((phoneW - gridL) / (tileSz + tileGap)).toInt() + 2).coerceIn(3, 7)
            val diceCol = (colsToDraw - 2).coerceAtLeast(2)
            var idx = 0
            for (c in 0 until colsToDraw) {
                for (r in 0 until rCount) {
                    val tx = gridL + c * (tileSz + tileGap)
                    val ty = gridTop + r * (tileSz + tileGap)
                    if (tx > phoneW + 2f) continue
                    if (c == diceCol && r == rCount - 1) {
                        out.add(TileSlot(DICE_ID, tx, ty, tileSz, 1f))
                    } else {
                        out.add(TileSlot(idx++, tx, ty, tileSz, 1f))
                    }
                }
            }
            return GridLayout(out, gridTop + gridH)
        }
    }

    /** Glides persistent jackets/Dice smoothly from [from] to [to] while fading added and removed tiles with zero pop. */
    fun interpolate(from: List<TileSlot>, to: List<TileSlot>, tRaw: Float): List<TileSlot> {
        val t = tRaw.coerceIn(0f, 1f)
        if (from.isEmpty() || t >= 0.999f) return to
        if (t <= 0.001f) return from
        val fromMap = HashMap<Int, TileSlot>(from.size * 2)
        for (s in from) fromMap[s.id] = s
        val toMap = HashMap<Int, TileSlot>(to.size * 2)
        for (s in to) toMap[s.id] = s

        val out = ArrayList<TileSlot>(maxOf(from.size, to.size) + 4)
        val exitAlpha = (1f - t * 1.45f).coerceIn(0f, 1f)
        if (exitAlpha > 0.01f) {
            val shrink = lerp(1f, 0.85f, t)
            for (f in from) {
                if (!toMap.containsKey(f.id)) {
                    val ns = f.size * shrink
                    val d = (f.size - ns) * 0.5f
                    out.add(TileSlot(f.id, f.left + d, f.top + d, ns, f.alpha * exitAlpha))
                }
            }
        }
        val enterAlpha = ((t - 0.12f) / 0.88f).coerceIn(0f, 1f)
        val enterScale = lerp(0.85f, 1f, t)
        for (dst in to) {
            val src = fromMap[dst.id]
            if (src != null) {
                out.add(
                    TileSlot(
                        id = dst.id,
                        left = lerp(src.left, dst.left, t),
                        top = lerp(src.top, dst.top, t),
                        size = lerp(src.size, dst.size, t),
                        alpha = lerp(src.alpha, dst.alpha, t),
                    )
                )
            } else if (enterAlpha > 0.01f) {
                val ns = dst.size * enterScale
                val d = (dst.size - ns) * 0.5f
                out.add(TileSlot(dst.id, dst.left + d, dst.top + d, ns, dst.alpha * enterAlpha))
            }
        }
        return out
    }
}

/**
 * Flicker-free 60fps full Now Playing preview card for Settings ("外観とテーマ") and Setup.
 * - Pre-composites the 3-tier Solid watercolor bleed into cached Bitmaps (ZERO saveLayer() calls in onDraw!).
 * - Seamlessly morphs EVERY element continuously across Portrait <-> Landscape (landP: 0..1), even while focused!
 * - Bottom-right overlay: icon-only circular rotate button, plus a matching-shape "全体表示" pill on its left ONLY while focused.
 */
@SuppressLint("ViewConstructor")
class PlayerThemePreviewView(ctx: Context) : View(ctx) {
    private var solidArtP = if (PlayerTheme.isSolidArt()) 1f else 0f
    private var leanArtP = if (PlayerTheme.isLeanArt()) 1f else 0f
    private var evArtP = if (PlayerTheme.isEverythingArt()) 1f else 0f
    private var solidCtrlP = if (PlayerTheme.isSolidCtrl()) 1f else 0f
    private var leanCtrlP = if (PlayerTheme.isLeanCtrl()) 1f else 0f
    private var evCtrlP = if (PlayerTheme.isEverythingCtrl()) 1f else 0f
    private var artFxP = 1f
    private var artFxTarget = Prefs.playerArtTheme
    private var ctrlFxP = 1f
    private var ctrlFxTarget = Prefs.playerCtrlTheme
    private var wavePhase = 0f
    private var playingAnim = true
    private var tickerOn = false

    // Waveform preview springs (synced to Prefs.seekWaveform + Prefs.seekWaveformPos)
    private var waveOnP = if (Prefs.seekWaveform) 1f else 0f
    private val waveOnSpring = Spring(waveOnP, Motion.spatialDefault) { v -> waveOnP = v.coerceIn(0f, 1f); invalidate() }
    private val waveUpSpring = Spring(if (Prefs.seekWaveformPos != WaveformPos.LOWER) 1f else 0f, Motion.spatialDefault) { invalidate() }
    private val waveDownSpring = Spring(if (Prefs.seekWaveformPos != WaveformPos.UPPER) 1f else 0f, Motion.spatialDefault) { invalidate() }
    private val waveBothSpring = Spring(if (Prefs.seekWaveformPos == WaveformPos.BOTH) 1f else 0f, Motion.spatialDefault) { invalidate() }
    private val waveCySpring = Spring(if (Prefs.seekWaveform) SeekWaveformRenderer.targetBaselineFrac(Prefs.seekWaveformPos) else 0.5f, Motion.spatialDefault) { invalidate() }
    private val sampleWavePeaks = WaveformMath.fallbackEnvelope("soniva_preview_waveform")

    // Seamless Portrait (0f) <-> Landscape (1f) morph state
    var isPreviewLandscape: Boolean = false
        private set
    var isCoverPreviewMode: Boolean = false
        private set
    private var landP = 0f
    private val landSpring = Spring(0f, Motion.liquid) { v ->
        landP = v.coerceIn(0f, 1f)
        invalidate()
    }

    // Bottom-right button pair: [ 全体表示 (focus-only) ]  (↻)
    private val rotateBtnRect = RectF()
    private val fullBtnRect = RectF()
    private var rotateBtnPress = 1f
    private var fullBtnPress = 1f
    private val rotatePressSpring = Spring(1f, Motion.spatialFast) { v -> rotateBtnPress = v; invalidate() }
    private val fullPressSpring = Spring(1f, Motion.spatialFast) { v -> fullBtnPress = v; invalidate() }
    private var pressTarget = 0 // 0=none, 1=rotate, 2=fullBtn

    // Focus weights (0..1 springs): composed continuously with landP so rotating while focused glides seamlessly!
    var focusMode: PreviewFocus = PreviewFocus.FULL
        private set
    private var artFocusW = 0f
    private var ctrlFocusW = 0f
    private var sdFocusW = 0f
    private var specFocusW = 0f
    private var tabFocusW = 0f
    private val artFocusSpring = Spring(0f, Motion.liquid) { v -> artFocusW = v.coerceIn(0f, 1f); invalidate() }
    private val ctrlFocusSpring = Spring(0f, Motion.liquid) { v -> ctrlFocusW = v.coerceIn(0f, 1f); invalidate() }
    private val sdFocusSpring = Spring(0f, Motion.liquid) { v -> sdFocusW = v.coerceIn(0f, 1f); invalidate() }
    private val specFocusSpring = Spring(0f, Motion.liquid) { v -> specFocusW = v.coerceIn(0f, 1f); invalidate() }
    private val tabFocusSpring = Spring(0f, Motion.liquid) { v -> tabFocusW = v.coerceIn(0f, 1f); invalidate() }

    // Home preview state springs (Tab Bar style + persistent-tile Speed Dial morph)
    private var tabFloatP = if (TabBarStyle.isFloating()) 1f else 0f
    private val tabFloatSpring = Spring(tabFloatP, Motion.spatialDefault) { v -> tabFloatP = v.coerceIn(0f, 1f); homeBlurDirty = true; invalidate() }
    private var sdPagedP = if (Prefs.speedDialPaged) 1f else 0f
    private val sdPagedSpring = Spring(sdPagedP, Motion.spatialDefault) { v -> sdPagedP = v.coerceIn(0f, 1f); homeBlurDirty = true; invalidate() }
    private var sdMorphP = 1f
    private val sdMorphSpring = Spring(1f, Motion.liquid) { v -> sdMorphP = v.coerceIn(0f, 1f); homeBlurDirty = true; invalidate() }
    private var sdFromTiles: List<HomePreviewGridMath.TileSlot> = emptyList()
    private var sdFromGridBot: Float = -1f
    private var lastHomeGridTiles: List<HomePreviewGridMath.TileSlot> = emptyList()
    private var lastHomeGridBot: Float = -1f
    private var lastSdRows = Prefs.speedDialRows
    private var lastSdPaged = Prefs.speedDialPaged
    private var lastSdSquare = Prefs.speedDialSquarePage
    private val homeFrameRect = RectF()
    private val tmpRect2 = RectF()

    // Live Audio Spectrum preview state & buffers (Wide-Backdrop upward vertical bars)
    private var specOnP = if (Prefs.spectrumEnabled) 1f else 0f
    private val specOnSpring = Spring(specOnP, Motion.spatialDefault) { v -> specOnP = v.coerceIn(0f, 1f); playerBlurDirty = true; invalidate() }
    private val specLogBands = FloatArray(SpectrumMath.MAX_BANDS)
    private val specArranged = FloatArray(SpectrumMath.MAX_BANDS)
    private val specSmoothed = FloatArray(SpectrumMath.MAX_BANDS)
    private val specScratch = FloatArray(SpectrumMath.MAX_BANDS)
    private val specTrail1 = FloatArray(SpectrumMath.MAX_BANDS)
    private val specTrail2 = FloatArray(SpectrumMath.MAX_BANDS)
    private val specTrail3 = FloatArray(SpectrumMath.MAX_BANDS)
    private var specActiveCount = Prefs.spectrumDensity
    private var specTargetCount = Prefs.spectrumDensity
    private var specTimeSec = 0f

    // Reusable 1/4-scale padded premultiplied Gaussian bokeh cache for the unfocused phone (zero per-frame allocs!)
    private var homeBlurBmp: Bitmap? = null
    private var playerBlurBmp: Bitmap? = null
    private var homeBlurCoreW = 0
    private var homeBlurCoreH = 0
    private var playerBlurCoreW = 0
    private var playerBlurCoreH = 0
    private var homeBlurDirty = true
    private var playerBlurDirty = true
    private var lastBlurLp = -1f
    private var blurPxBuf: IntArray? = null
    private var blurTmpBuf: IntArray? = null
    private val blurCanvas = Canvas()
    private val blurLocalRect = RectF()
    private val blurDstRect = RectF()
    private val blurShadowRect = RectF()
    private val blurClipPath = Path()

    private val solidArtSpring = Spring(solidArtP, Motion.liquid) { v -> solidArtP = v.coerceIn(0f, 1f); playerBlurDirty = true; invalidate() }
    private val leanArtSpring = Spring(leanArtP, Motion.liquid) { v -> leanArtP = v.coerceIn(0f, 1f); playerBlurDirty = true; invalidate() }
    private val evArtSpring = Spring(evArtP, Motion.liquid) { v -> evArtP = v.coerceIn(0f, 1f); playerBlurDirty = true; invalidate() }
    private val solidCtrlSpring = Spring(solidCtrlP, Motion.liquid) { v -> solidCtrlP = v.coerceIn(0f, 1f); playerBlurDirty = true; invalidate() }
    private val leanCtrlSpring = Spring(leanCtrlP, Motion.liquid) { v -> leanCtrlP = v.coerceIn(0f, 1f); playerBlurDirty = true; invalidate() }
    private val evCtrlSpring = Spring(evCtrlP, Motion.liquid) { v -> evCtrlP = v.coerceIn(0f, 1f); playerBlurDirty = true; invalidate() }
    private val artFxSpring = Spring(1f, Motion.effectsSlow) { v -> artFxP = v.coerceIn(0f, 1f); invalidate() }
    private val ctrlFxSpring = Spring(1f, Motion.effectsSlow) { v -> ctrlFxP = v.coerceIn(0f, 1f); invalidate() }

    // Cached smooth player scheme (Everything Jacket respects Light/Dark mode; Material/Solid/Lean remain dark-first and isolated from AppTheme!)
    private var cachedDarkSeed = Theme.effectiveSeed()
    private var cachedDarkMono = Theme.isMonochromeActive()
    private var cachedPlayerEv = PlayerTheme.isEverythingArt() || PlayerTheme.isEverythingCtrl()
    private var cachedPlayerDark = !Theme.isEverythingPlayerLight(context)
    private var fromDarkSch: Scheme = Theme.buildActivePlayerScheme(context)
    private var toDarkSch: Scheme = fromDarkSch
    private var curDarkSch: Scheme = fromDarkSch
    private val darkColorSpring = Spring(1f, Motion.effectsSlow) { t ->
        curDarkSch = if (t >= 0.995f) toDarkSch else Scheme.lerp(fromDarkSch, toDarkSch, t.coerceIn(0f, 1f))
        if (coverBmp == null) { bleedCacheDirty = true; bleedCacheLandDirty = true }
        playerBlurDirty = true
        invalidate()
    }

    private var loadedThumb: String? = null
    private var coverBmp: Bitmap? = null
    private var bleedTiers: SolidBleed.Tiers? = null
    private var blurBmp: Bitmap? = null
    private var frostDarkBmp: Bitmap? = null
    private var frostLightBmp: Bitmap? = null
    private var bleedAmbBmp: Bitmap? = null
    private var bleedSharpBmp: Bitmap? = null
    private var bleedAmbLandBmp: Bitmap? = null
    private var bleedSharpLandBmp: Bitmap? = null
    private var bleedCacheDirty = true
    private var bleedCacheLandDirty = true
    private var bleedCacheSeed = 0
    private var bleedCacheLandSeed = 0
    private var trackTitle = "Morning Lo-Fi"
    private var trackArtist = "Soniva Sound"

    private val frameRect = RectF()
    private val clipPath = Path()
    private val sqClipPath = Path()
    private val tmpRect = RectF()
    private val wavePath = Path()
    private val mtx = Matrix()

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bmpPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG)

    private val tick: (Float) -> Boolean = { dt ->
        val matCtrl = (1f - solidCtrlP - leanCtrlP - evCtrlP).coerceIn(0f, 1f)
        val needWave = playingAnim && matCtrl >= 0.02f
        val needSpec = playingAnim && (Prefs.spectrumEnabled || specOnP > 0.01f)
        if (!isShown || (!needWave && !needSpec)) {
            tickerOn = false
            false
        } else {
            if (needWave) wavePhase += dt * 3.0f
            if (needSpec) {
                val count = specTargetCount.coerceIn(app.soniva.SpectrumParams.MIN_BARS, SpectrumMath.MAX_BANDS)
                if (count != specActiveCount) {
                    val oldCount = specActiveCount
                    specActiveCount = count
                    app.soniva.SpectrumParams.resampleBands(specSmoothed, oldCount, specSmoothed, count, specScratch)
                    app.soniva.SpectrumParams.resampleBands(specTrail1, oldCount, specTrail1, count, specScratch)
                    app.soniva.SpectrumParams.resampleBands(specTrail2, oldCount, specTrail2, count, specScratch)
                    app.soniva.SpectrumParams.resampleBands(specTrail3, oldCount, specTrail3, count, specScratch)
                }
                specTimeSec += dt.coerceIn(0.001f, 0.08f)
                SpectrumMath.syntheticLogBands(specTimeSec, 0.88f, specLogBands, count)
                SpectrumMath.arrangeLayout(specLogBands, Prefs.spectrumLayout, specArranged, count)
                SpectrumMath.smoothStep(specSmoothed, specArranged, dt, Prefs.spectrumSmoothPct, count, specScratch)
                if (Prefs.spectrumMotionBlur) {
                    SpectrumMath.stepMotionTrails(specSmoothed, specTrail1, specTrail2, specTrail3, dt, count)
                }
            }
            invalidate()
            true
        }
    }

    init {
        isClickable = true
        refreshTrack()
    }

    private fun hit(r: RectF, x: Float, y: Float): Boolean {
        val pad = dpf(6f)
        return r.width() > 1f && x in (r.left - pad)..(r.right + pad) && y in (r.top - pad)..(r.bottom + pad)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(ev: MotionEvent): Boolean {
        val inRotate = hit(rotateBtnRect, ev.x, ev.y)
        val inFull = focusMode != PreviewFocus.FULL && hit(fullBtnRect, ev.x, ev.y)
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                pressTarget = when {
                    inRotate -> 1
                    inFull -> 2
                    else -> 0
                }
                if (pressTarget == 1) rotatePressSpring.animateTo(0.88f, Motion.spatialFast)
                if (pressTarget == 2) fullPressSpring.animateTo(0.92f, Motion.spatialFast)
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                if (pressTarget == 1) rotatePressSpring.animateTo(1f, Motion.spatialFast)
                if (pressTarget == 2) fullPressSpring.animateTo(1f, Motion.spatialFast)
                pressTarget = 0
                return true
            }
            MotionEvent.ACTION_UP -> {
                val prev = pressTarget
                pressTarget = 0
                if (prev == 1) {
                    rotatePressSpring.animateTo(1f, Motion.spatialFast)
                    if (inRotate) toggleLandscape(animate = true)
                    return true
                }
                if (prev == 2) {
                    fullPressSpring.animateTo(1f, Motion.spatialFast)
                    if (inFull) setFocus(PreviewFocus.FULL, animate = true)
                    return true
                }
                if (focusMode != PreviewFocus.FULL) {
                    setFocus(PreviewFocus.FULL, animate = true)
                } else {
                    playingAnim = !playingAnim
                    syncTicker()
                    invalidate()
                }
                return true
            }
        }
        return super.onTouchEvent(ev)
    }

    fun toggleLandscape(animate: Boolean = true) {
        if (isCoverPreviewMode) return
        setPreviewLandscape(!isPreviewLandscape, animate)
    }

    /** Switches to Cover-Display right-column vertical stack: Cover Now Playing (top) + Cover Home (bottom). */
    fun setCoverPreviewMode(enabled: Boolean) {
        if (isCoverPreviewMode == enabled) return
        isCoverPreviewMode = enabled
        homeBlurDirty = true
        playerBlurDirty = true
        invalidate()
    }

    /** Smoothly morphs Portrait <-> Landscape WITHOUT discarding current Artwork/Controls camera focus! */
    fun setPreviewLandscape(landscape: Boolean, animate: Boolean = true) {
        if (landscape == isPreviewLandscape && abs(landP - (if (landscape) 1f else 0f)) < 0.01f) return
        isPreviewLandscape = landscape
        val target = if (landscape) 1f else 0f
        if (animate) landSpring.animateTo(target, Motion.liquid)
        else { landSpring.snapTo(target); landP = target; invalidate() }
    }

    fun setFocus(mode: PreviewFocus, animate: Boolean = true) {
        focusMode = mode
        val wantArt = if (mode == PreviewFocus.ARTWORK) 1f else 0f
        val wantCtrl = if (mode == PreviewFocus.CONTROLS) 1f else 0f
        val wantSd = if (mode == PreviewFocus.SPEED_DIAL) 1f else 0f
        val wantSpec = if (mode == PreviewFocus.SPECTRUM) 1f else 0f
        val wantTab = if (mode == PreviewFocus.TAB_BAR) 1f else 0f
        if (mode == PreviewFocus.SPEED_DIAL || mode == PreviewFocus.TAB_BAR) playerBlurDirty = true
        else if (mode != PreviewFocus.FULL) homeBlurDirty = true
        if (animate) {
            artFocusSpring.animateTo(wantArt, Motion.liquid)
            ctrlFocusSpring.animateTo(wantCtrl, Motion.liquid)
            sdFocusSpring.animateTo(wantSd, Motion.liquid)
            specFocusSpring.animateTo(wantSpec, Motion.liquid)
            tabFocusSpring.animateTo(wantTab, Motion.liquid)
        } else {
            artFocusSpring.snapTo(wantArt); artFocusW = wantArt
            ctrlFocusSpring.snapTo(wantCtrl); ctrlFocusW = wantCtrl
            sdFocusSpring.snapTo(wantSd); sdFocusW = wantSd
            specFocusSpring.snapTo(wantSpec); specFocusW = wantSpec
            tabFocusSpring.snapTo(wantTab); tabFocusW = wantTab
            invalidate()
        }
    }

    fun refreshTheme() {
        homeBlurDirty = true
        playerBlurDirty = true
        val seed = Theme.effectiveSeed()
        val mono = Theme.isMonochromeActive()
        val pEv = PlayerTheme.isEverythingArt() || PlayerTheme.isEverythingCtrl()
        val pDark = !Theme.isEverythingPlayerLight(context)
        if (seed != cachedDarkSeed || mono != cachedDarkMono || pEv != cachedPlayerEv || pDark != cachedPlayerDark) {
            cachedDarkSeed = seed
            cachedDarkMono = mono
            cachedPlayerEv = pEv
            cachedPlayerDark = pDark
            val target = Theme.buildPlayerScheme(pDark)
            fromDarkSch = curDarkSch
            toDarkSch = target
            darkColorSpring.snapTo(0f)
            darkColorSpring.animateTo(1f, Motion.effectsSlow)
        } else {
            invalidate()
        }
    }

    fun syncState(animate: Boolean = true, focus: PreviewFocus? = null) {
        if (focus != null) setFocus(focus, animate = animate)
        val wantSolidArt = if (PlayerTheme.isSolidArt()) 1f else 0f
        val wantLeanArt = if (PlayerTheme.isLeanArt()) 1f else 0f
        val wantEvArt = if (PlayerTheme.isEverythingArt()) 1f else 0f
        val wantSolidCtrl = if (PlayerTheme.isSolidCtrl()) 1f else 0f
        val wantLeanCtrl = if (PlayerTheme.isLeanCtrl()) 1f else 0f
        val wantEvCtrl = if (PlayerTheme.isEverythingCtrl()) 1f else 0f
        val artChanged = abs(wantSolidArt - solidArtSpring.target) > 0.01f || abs(wantLeanArt - leanArtSpring.target) > 0.01f || abs(wantEvArt - evArtSpring.target) > 0.01f
        val ctrlChanged = abs(wantSolidCtrl - solidCtrlSpring.target) > 0.01f || abs(wantLeanCtrl - leanCtrlSpring.target) > 0.01f || abs(wantEvCtrl - evCtrlSpring.target) > 0.01f

        refreshTheme()
        homeBlurDirty = true

        val wantWave = if (Prefs.seekWaveform) 1f else 0f
        val pos = Prefs.seekWaveformPos
        val wantUp = if (pos != WaveformPos.LOWER) 1f else 0f
        val wantDn = if (pos != WaveformPos.UPPER) 1f else 0f
        val wantBoth = if (pos == WaveformPos.BOTH) 1f else 0f
        val wantCy = if (Prefs.seekWaveform) SeekWaveformRenderer.targetBaselineFrac(pos) else 0.5f
        val wantTabFloat = if (TabBarStyle.isFloating()) 1f else 0f
        val wantSdPaged = if (Prefs.speedDialPaged) 1f else 0f
        val sdChanged = Prefs.speedDialRows != lastSdRows || Prefs.speedDialPaged != lastSdPaged || Prefs.speedDialSquarePage != lastSdSquare
        lastSdRows = Prefs.speedDialRows
        lastSdPaged = Prefs.speedDialPaged
        lastSdSquare = Prefs.speedDialSquarePage

        val wantSpecOn = if (Prefs.spectrumEnabled) 1f else 0f
        val baseSpecW = frameRect.width()
        val refPortW = if (baseSpecW > 1f) (210f * lerp(baseSpecW / 210f, frameRect.height() / 205f, landP)) else 210f
        val wantSpecCount = if (baseSpecW > 1f) {
            app.soniva.SpectrumParams.effectiveBarCount(baseSpecW, refPortW, Prefs.spectrumDensity)
        } else Prefs.spectrumDensity
        specTargetCount = wantSpecCount
        if (wantSpecCount != specActiveCount) {
            specActiveCount = wantSpecCount
            SpectrumMath.syntheticLogBands(specTimeSec.coerceAtLeast(0.7f), 0.88f, specLogBands, wantSpecCount)
            SpectrumMath.arrangeLayout(specLogBands, Prefs.spectrumLayout, specSmoothed, wantSpecCount)
        }
        homeBlurDirty = true
        playerBlurDirty = true

        if (animate) {
            if (artChanged) {
                artFxTarget = Prefs.playerArtTheme
                val spec = when (artFxTarget) {
                    PlayerTheme.SOLID -> SpringSpec(140f, 0.98f)
                    PlayerTheme.LEAN -> SpringSpec(210f, 0.94f)
                    PlayerTheme.EVERYTHING -> SpringSpec(240f, 0.92f)
                    else -> SpringSpec(180f, 0.94f)
                }
                solidArtSpring.animateTo(wantSolidArt, spec)
                leanArtSpring.animateTo(wantLeanArt, spec)
                evArtSpring.animateTo(wantEvArt, spec)
                artFxSpring.snapTo(0f)
                artFxSpring.animateTo(1f, if (artFxTarget == PlayerTheme.SOLID) SpringSpec(110f, 0.96f) else SpringSpec(180f, 0.90f))
            }
            if (ctrlChanged) {
                ctrlFxTarget = Prefs.playerCtrlTheme
                val spec = when (ctrlFxTarget) {
                    PlayerTheme.SOLID -> SpringSpec(145f, 0.96f)
                    PlayerTheme.LEAN -> SpringSpec(215f, 0.94f)
                    PlayerTheme.EVERYTHING -> SpringSpec(255f, 0.88f)
                    else -> SpringSpec(265f, 0.58f)
                }
                solidCtrlSpring.animateTo(wantSolidCtrl, spec)
                leanCtrlSpring.animateTo(wantLeanCtrl, spec)
                evCtrlSpring.animateTo(wantEvCtrl, spec)
                ctrlFxSpring.snapTo(0f)
                ctrlFxSpring.animateTo(1f, if (ctrlFxTarget == PlayerTheme.SOLID) SpringSpec(125f, 0.96f) else SpringSpec(200f, 0.80f))
            }
            waveOnSpring.animateTo(wantWave, Motion.spatialDefault)
            waveUpSpring.animateTo(wantUp, Motion.spatialDefault)
            waveDownSpring.animateTo(wantDn, Motion.spatialDefault)
            waveBothSpring.animateTo(wantBoth, Motion.spatialDefault)
            waveCySpring.animateTo(wantCy, Motion.spatialDefault)
            tabFloatSpring.animateTo(wantTabFloat, Motion.spatialDefault)
            sdPagedSpring.animateTo(wantSdPaged, Motion.spatialDefault)
            if (sdChanged && lastHomeGridTiles.isNotEmpty()) {
                sdFromTiles = lastHomeGridTiles
                sdFromGridBot = lastHomeGridBot
                sdMorphP = 0f
                sdMorphSpring.snapTo(0f)
                sdMorphSpring.animateTo(1f, Motion.liquid)
            }
            specOnSpring.animateTo(wantSpecOn, Motion.spatialDefault)
        } else {
            solidArtSpring.snapTo(wantSolidArt); solidArtP = wantSolidArt
            leanArtSpring.snapTo(wantLeanArt); leanArtP = wantLeanArt
            evArtSpring.snapTo(wantEvArt); evArtP = wantEvArt
            solidCtrlSpring.snapTo(wantSolidCtrl); solidCtrlP = wantSolidCtrl
            leanCtrlSpring.snapTo(wantLeanCtrl); leanCtrlP = wantLeanCtrl
            evCtrlSpring.snapTo(wantEvCtrl); evCtrlP = wantEvCtrl
            artFxSpring.snapTo(1f); artFxP = 1f
            ctrlFxSpring.snapTo(1f); ctrlFxP = 1f
            waveOnSpring.snapTo(wantWave); waveOnP = wantWave
            waveUpSpring.snapTo(wantUp)
            waveDownSpring.snapTo(wantDn)
            waveBothSpring.snapTo(wantBoth)
            waveCySpring.snapTo(wantCy)
            tabFloatSpring.snapTo(wantTabFloat); tabFloatP = wantTabFloat
            sdPagedSpring.snapTo(wantSdPaged); sdPagedP = wantSdPaged
            sdFromTiles = emptyList(); sdFromGridBot = -1f
            sdMorphSpring.snapTo(1f); sdMorphP = 1f
            specOnSpring.snapTo(wantSpecOn); specOnP = wantSpecOn
        }
        if (Prefs.spectrumEnabled && (0 until specActiveCount).all { specSmoothed[it] <= 0.001f }) {
            SpectrumMath.syntheticLogBands(specTimeSec.coerceAtLeast(0.7f), 0.85f, specLogBands, specActiveCount)
            SpectrumMath.arrangeLayout(specLogBands, Prefs.spectrumLayout, specSmoothed, specActiveCount)
        }
        syncTicker()
        invalidate()
    }

    fun refreshTrack() {
        val song = Player.current
        if (song == null) {
            trackTitle = "Morning Lo-Fi"
            trackArtist = "Soniva Sound"
            loadedThumb = null
            coverBmp = null; bleedTiers = null; blurBmp = null; frostDarkBmp = null; frostLightBmp = null
            bleedCacheDirty = true; bleedCacheLandDirty = true; homeBlurDirty = true; playerBlurDirty = true
            invalidate()
            return
        }
        trackTitle = song.title.ifEmpty { "Morning Lo-Fi" }
        trackArtist = song.artistText.ifEmpty { "Soniva Sound" }
        val thumb = song.thumb
        if (!thumb.isNullOrEmpty() && thumb != loadedThumb) {
            loadedThumb = thumb
            ImageLoader.get(ImageLoader.sized(thumb, 480), 480) { bmp ->
                if (loadedThumb == thumb && bmp != null) {
                    coverBmp = bmp
                    bleedTiers = null
                    bleedCacheDirty = true; bleedCacheLandDirty = true; homeBlurDirty = true; playerBlurDirty = true
                    invalidate()
                    App.bg({ Triple(SolidBleed.prepareTiers(bmp), Blur.backdrop(bmp, 48, 6), NothingAtmosphere.frostedBackdropPair(bmp)) }) { r ->
                        if (loadedThumb == thumb) {
                            r.getOrNull()?.let { (tiers, bg, frostPair) ->
                                bleedTiers = tiers; blurBmp = bg
                                frostDarkBmp = frostPair?.first; frostLightBmp = frostPair?.second
                                bleedCacheDirty = true; bleedCacheLandDirty = true; homeBlurDirty = true; playerBlurDirty = true
                                invalidate()
                            }
                        }
                    }
                }
            }
        }
        invalidate()
    }

    private fun syncTicker() {
        val matCtrl = (1f - solidCtrlP - leanCtrlP - evCtrlP).coerceIn(0f, 1f)
        val want = windowToken != null && isShown && playingAnim && (matCtrl > 0.02f || Prefs.spectrumEnabled || specOnP > 0.01f)
        if (want && !tickerOn) { tickerOn = true; Ticker.add(tick) }
        else if (!want && tickerOn) { tickerOn = false; Ticker.remove(tick) }
    }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); refreshTrack(); syncTicker() }
    override fun onDetachedFromWindow() { tickerOn = false; Ticker.remove(tick); super.onDetachedFromWindow() }
    override fun onVisibilityChanged(changedView: View, visibility: Int) { super.onVisibilityChanged(changedView, visibility); syncTicker() }

    private fun drawCenterCrop(canvas: Canvas, b: Bitmap, rect: RectF, alphaByte: Int = 255, biasY: Float = 0.45f) {
        if (b.isRecycled || b.width <= 0 || b.height <= 0 || alphaByte <= 0) return
        val bw = b.width.toFloat(); val bh = b.height.toFloat()
        val sc = maxOf(rect.width() / bw, rect.height() / bh)
        val dx = rect.left + (rect.width() - bw * sc) * 0.5f
        val dy = rect.top + (rect.height() - bh * sc) * biasY
        mtx.reset()
        mtx.postScale(sc, sc)
        mtx.postTranslate(dx, dy)
        bmpPaint.alpha = alphaByte
        canvas.drawBitmap(b, mtx, bmpPaint)
    }

    private fun drawSampleCover(canvas: Canvas, rect: RectF, s: Scheme, diffused: Boolean = false, alphaFrac: Float = 1f) {
        val a = alphaFrac.coerceIn(0f, 1f)
        if (a <= 0.005f) return
        paint.alpha = 255
        val c1 = ColorMath.withAlpha(ColorMath.blend(s.primary, s.primaryContainer, if (diffused) 0.50f else 0.32f), a)
        val c2 = ColorMath.withAlpha(ColorMath.blend(s.tertiary, s.primaryContainer, if (diffused) 0.55f else 0.42f), a)
        val c3 = ColorMath.withAlpha(ColorMath.blend(s.surfaceContainerHigh, s.primary, if (diffused) 0.45f else 0.30f), a)
        paint.shader = LinearGradient(rect.left, rect.top, rect.right, rect.bottom, intArrayOf(c1, c2, c3), floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
        canvas.drawRect(rect, paint)

        val boost = if (diffused) 1.30f else 1.0f
        val r1 = min(rect.width(), rect.height()) * 0.52f * boost
        paint.shader = RadialGradient(rect.left + rect.width() * 0.28f, rect.top + rect.height() * 0.34f, r1.coerceAtLeast(1f),
            intArrayOf(ColorMath.withAlpha(Color.WHITE, (if (diffused) 0.28f else 0.38f) * a), Color.TRANSPARENT), null, Shader.TileMode.CLAMP)
        canvas.drawCircle(rect.left + rect.width() * 0.28f, rect.top + rect.height() * 0.34f, r1, paint)

        val r2 = min(rect.width(), rect.height()) * 0.52f * boost
        paint.shader = RadialGradient(rect.left + rect.width() * 0.72f, rect.top + rect.height() * 0.68f, r2.coerceAtLeast(1f),
            intArrayOf(ColorMath.withAlpha(s.tertiaryContainer, (if (diffused) 0.68f else 0.56f) * a), Color.TRANSPARENT), null, Shader.TileMode.CLAMP)
        canvas.drawCircle(rect.left + rect.width() * 0.72f, rect.top + rect.height() * 0.68f, r2, paint)

        val r3 = min(rect.width(), rect.height()) * 0.44f * boost
        paint.shader = RadialGradient(rect.left + rect.width() * 0.36f, rect.top + rect.height() * 0.78f, r3.coerceAtLeast(1f),
            intArrayOf(ColorMath.withAlpha(s.primary, (if (diffused) 0.58f else 0.36f) * a), Color.TRANSPARENT), null, Shader.TileMode.CLAMP)
        canvas.drawCircle(rect.left + rect.width() * 0.36f, rect.top + rect.height() * 0.78f, r3, paint)
        paint.shader = null

        if (!diffused) {
            val icoSz = (min(rect.width(), rect.height()) * 0.34f).roundToInt().coerceAtLeast(12)
            val ic = IconDrawable(Ic.DOUBLE_NOTE, ColorMath.withAlpha(Color.WHITE, 0.88f * a), icoSz)
            val cx = rect.centerX().roundToInt()
            val cy = (rect.top + rect.height() * 0.48f).roundToInt()
            ic.setBounds(cx - icoSz / 2, cy - icoSz / 2, cx + icoSz / 2, cy + icoSz / 2)
            ic.draw(canvas)
        }
    }

    /** Pre-composites BOTH ambient (blurOut) and sharp (sharpOut) Solid caches centered on exact Material/Solid anchors. */
    private fun ensureBleedCaches(s: Scheme, landscape: Boolean): Pair<Bitmap?, Bitmap?> {
        val colorKey = s.primary xor (s.tertiary shl 1)
        if (landscape) {
            if (!bleedCacheLandDirty && bleedSharpLandBmp != null && (coverBmp != null || bleedCacheLandSeed == colorKey)) {
                return bleedAmbLandBmp to bleedSharpLandBmp
            }
            bleedCacheLandDirty = false
            bleedCacheLandSeed = colorKey
        } else {
            if (!bleedCacheDirty && bleedSharpBmp != null && (coverBmp != null || bleedCacheSeed == colorKey)) {
                return bleedAmbBmp to bleedSharpBmp
            }
            bleedCacheDirty = false
            bleedCacheSeed = colorKey
        }

        val cw = if (landscape) 520 else 300
        val ch = if (landscape) 268 else 606
        val srcBmp: Bitmap
        val tiers: SolidBleed.Tiers?
        var ownSrc = false
        val cb = coverBmp
        if (cb != null && !cb.isRecycled) {
            srcBmp = cb
            tiers = bleedTiers
        } else {
            srcBmp = try { Bitmap.createBitmap(180, 180, Bitmap.Config.ARGB_8888) } catch (_: Throwable) { return null to null }
            drawSampleCover(Canvas(srcBmp), RectF(0f, 0f, 180f, 180f), s, diffused = false, alphaFrac = 1f)
            tiers = SolidBleed.prepareTiers(srcBmp)
            ownSrc = true
        }
        val composed = SolidBleed.compose(
            src = srcBmp,
            tiers = tiers,
            cw = cw,
            ch = ch,
            cxFrac = if (landscape) 0.258f else 0.50f,
            cyFrac = if (landscape) 0.50f else 0.316f,
            landscape = landscape,
        )
        if (ownSrc) {
            srcBmp.recycle()
            tiers?.soft?.recycle(); tiers?.mid?.recycle(); tiers?.deep?.recycle()
        }
        val amb = composed?.first
        val shp = composed?.second
        if (landscape) {
            bleedAmbLandBmp = amb; bleedSharpLandBmp = shp
        } else {
            bleedAmbBmp = amb; bleedSharpBmp = shp
        }
        return amb to shp
    }

    override fun onDraw(canvas: Canvas) {
        if (width <= 0 || height <= 0) return
        val appS = Theme.scheme
        if (isCoverPreviewMode) {
            drawCoverVerticalPreview(canvas, appS)
            return
        }
        val lp = landP

        val padH = dpf(18f); val padV = dpf(6f)
        val availW = (width - padH * 2f).coerceAtLeast(dpf(68f))
        val availH = (height - padV * 2f).coerceAtLeast(dpf(104f))
        val portPair = PreviewCameraMath.pairLayout(availW, availH, 0.495f, gapFrac = 0.085f)
        val landPair = PreviewCameraMath.pairLayout(availW, availH, 1.94f, gapFrac = 0.055f)

        val phoneW = lerp(portPair.phoneW, landPair.phoneW, lp)
        val phoneH = lerp(portPair.phoneH, landPair.phoneH, lp)
        val homeL = padH + lerp(portPair.homeL, landPair.homeL, lp)
        val homeT = padV + lerp(portPair.homeT, landPair.homeT, lp)
        val playerL = padH + lerp(portPair.playerL, landPair.playerL, lp)
        val playerT = padV + lerp(portPair.playerT, landPair.playerT, lp)
        homeFrameRect.set(homeL, homeT, homeL + phoneW, homeT + phoneH)
        frameRect.set(playerL, playerT, playerL + phoneW, playerT + phoneH)
        val u = lerp(portPair.phoneW / 210f, landPair.phoneH / 205f, lp)
        val bezelRad = 20f * u

        // Continuous focus-safe dual-phone camera:
        // FULL = Home (left) + Player (right); SPEED_DIAL / TAB_BAR = left phone; ARTWORK / CONTROLS / SPECTRUM = right phone.
        val tArt = PreviewCameraMath.targetDualContinuous(PreviewFocus.ARTWORK, portPair, landPair, availW, availH, lp)
        val tCtrl = PreviewCameraMath.targetDualContinuous(PreviewFocus.CONTROLS, portPair, landPair, availW, availH, lp)
        val tSd = PreviewCameraMath.targetDualContinuous(PreviewFocus.SPEED_DIAL, portPair, landPair, availW, availH, lp)
        val tSpec = PreviewCameraMath.targetDualContinuous(PreviewFocus.SPECTRUM, portPair, landPair, availW, availH, lp)
        val tTab = PreviewCameraMath.targetDualContinuous(PreviewFocus.TAB_BAR, portPair, landPair, availW, availH, lp)
        val curZoom = 1f + (tArt.zoom - 1f) * artFocusW + (tCtrl.zoom - 1f) * ctrlFocusW + (tSd.zoom - 1f) * sdFocusW + (tSpec.zoom - 1f) * specFocusW + (tTab.zoom - 1f) * tabFocusW
        val curPanX = tArt.panX * artFocusW + tCtrl.panX * ctrlFocusW + tSd.panX * sdFocusW + tSpec.panX * specFocusW + tTab.panX * tabFocusW
        val curPanY = tArt.panY * artFocusW + tCtrl.panY * ctrlFocusW + tSd.panY * sdFocusW + tSpec.panY * specFocusW + tTab.panY * tabFocusW

        if (abs(lp - lastBlurLp) > 0.05f) {
            homeBlurDirty = true
            playerBlurDirty = true
            lastBlurLp = lp
        }

        val camSave = canvas.save()
        if (abs(curZoom - 1f) > 0.002f || abs(curPanX) > 0.3f || abs(curPanY) > 0.3f) {
            canvas.translate(curPanX, curPanY)
            canvas.scale(curZoom, curZoom, width * 0.5f, height * 0.5f)
        }

        val homeBlurAmt = maxOf(artFocusW, ctrlFocusW, specFocusW).coerceIn(0f, 1f)
        val playerBlurAmt = maxOf(sdFocusW, tabFocusW).coerceIn(0f, 1f)

        // Draw the unfocused (blurred) phone FIRST so its feathered bokeh boundary sits naturally behind the focused foreground phone
        if (playerBlurAmt > homeBlurAmt) {
            drawPlayerPhone(canvas, frameRect, u, bezelRad, lp, appS, blurAmt = playerBlurAmt)
            drawHomePhone(canvas, homeFrameRect, u, bezelRad, lp, appS, blurAmt = homeBlurAmt)
        } else {
            drawHomePhone(canvas, homeFrameRect, u, bezelRad, lp, appS, blurAmt = homeBlurAmt)
            drawPlayerPhone(canvas, frameRect, u, bezelRad, lp, appS, blurAmt = playerBlurAmt)
        }

        canvas.restoreToCount(camSave)

        // Bottom-right button pair: [ 全体表示 (ONLY when focused) ] + (↻) (icon-only circular rotate button)
        val btnH = dpf(32f)
        val btnR = btnH * 0.5f
        val rR = width - dpf(18f)
        val rB = (height - dpf(22f)).coerceAtLeast(btnH + dpf(8f))

        // 1) Rightmost: Icon-only circular rotate button
        rotateBtnRect.set(rR - btnH, rB - btnH, rR, rB)
        canvas.save()
        canvas.scale(rotateBtnPress, rotateBtnPress, rotateBtnRect.centerX(), rotateBtnRect.centerY())
        paint.color = ColorMath.withAlpha(appS.surfaceContainerHighest, 0.94f)
        canvas.drawRoundRect(rotateBtnRect, btnR, btnR, paint)
        val icCX = rotateBtnRect.centerX()
        val icCY = rotateBtnRect.centerY()
        canvas.save()
        canvas.rotate(lp * 90f, icCX, icCY)
        drawSmallIcon(canvas, Ic.ROTATE, icCX, icCY, dpf(16f), appS.primary)
        canvas.restore()
        canvas.restore()

        // 2) Left neighbor: same-shape text pill shown ONLY when focused (resets focus back to full preview)
        val focusVis = maxOf(artFocusW, ctrlFocusW, sdFocusW, specFocusW, tabFocusW).coerceIn(0f, 1f)
        if (focusVis > 0.02f) {
            val fullLabel = "全体表示"
            textPaint.typeface = Fonts.weight(600)
            textPaint.textSize = dpf(11f)
            textPaint.textAlign = Paint.Align.CENTER
            val fullW = (textPaint.measureText(fullLabel) + dpf(24f)).coerceAtLeast(dpf(68f))
            val fR = rotateBtnRect.left - dpf(8f)
            val slideX = (1f - focusVis) * dpf(14f)
            fullBtnRect.set(fR - fullW, rB - btnH, fR, rB)

            canvas.save()
            canvas.translate(slideX, 0f)
            val sc = lerp(0.88f, 1f, focusVis) * fullBtnPress
            canvas.scale(sc, sc, fullBtnRect.centerX(), fullBtnRect.centerY())
            paint.color = ColorMath.withAlpha(appS.surfaceContainerHighest, 0.94f * focusVis)
            canvas.drawRoundRect(fullBtnRect, btnR, btnR, paint)
            textPaint.color = ColorMath.withAlpha(appS.onSurface, focusVis)
            val rfm = textPaint.fontMetrics
            canvas.drawText(fullLabel, fullBtnRect.centerX(), fullBtnRect.centerY() - (rfm.ascent + rfm.descent) * 0.5f, textPaint)
            canvas.restore()
        } else {
            fullBtnRect.setEmpty()
        }
    }

    /**
     * Captures a reusable 1/4-scale padded premultiplied Gaussian bokeh snapshot of the unfocused phone.
     * Transparent padding (`BLUR_PAD_PX > BLUR_RADIUS * BLUR_PASSES`) lets the phone's rounded bezel soften
     * directly into the background with zero hard border and zero dark-halo edge artifacts.
     */
    private fun obtainBlurredPhone(
        isHome: Boolean,
        rect: RectF,
        u: Float,
        bezelRad: Float,
        appS: Scheme,
        drawBody: (Canvas, RectF, Float) -> Unit,
    ): Bitmap? {
        val aspect = (rect.width() / rect.height().coerceAtLeast(1f)).coerceIn(0.35f, 2.5f)
        val bw: Int
        val bh: Int
        if (aspect < 1f) {
            bw = 72
            bh = (bw / aspect).roundToInt().coerceIn(80, 160)
        } else {
            bh = 72
            bw = (bh * aspect).roundToInt().coerceIn(80, 160)
        }
        val totalW = bw + BLUR_PAD_PX * 2
        val totalH = bh + BLUR_PAD_PX * 2
        val cur = if (isHome) homeBlurBmp else playerBlurBmp
        val dirty = (if (isHome) homeBlurDirty else playerBlurDirty) || cur == null || cur.isRecycled || cur.width != totalW || cur.height != totalH
        if (!dirty) return cur

        val bmp = if (cur != null && !cur.isRecycled && cur.width == totalW && cur.height == totalH) cur else {
            cur?.recycle()
            try { Bitmap.createBitmap(totalW, totalH, Bitmap.Config.ARGB_8888) } catch (_: Throwable) { return null }
        }
        if (isHome) {
            homeBlurBmp = bmp; homeBlurCoreW = bw; homeBlurCoreH = bh; homeBlurDirty = false
        } else {
            playerBlurBmp = bmp; playerBlurCoreW = bw; playerBlurCoreH = bh; playerBlurDirty = false
        }

        bmp.eraseColor(Color.TRANSPARENT)
        blurCanvas.setBitmap(bmp)
        val padF = BLUR_PAD_PX.toFloat()
        blurLocalRect.set(padF, padF, padF + bw, padF + bh)
        val scale = bw.toFloat() / rect.width().coerceAtLeast(1f)
        val scaleU = u * scale
        val scaledRad = bezelRad * scale

        // Soft diffused shadow included inside the bokeh pass so light-on-light previews stay softly grounded
        paint.shader = null
        paint.style = Paint.Style.FILL
        paint.color = ColorMath.withAlpha(Color.BLACK, if (appS.dark) 0.24f else 0.14f)
        blurShadowRect.set(
            blurLocalRect.left - 1.0f * scaleU,
            blurLocalRect.top + 2.5f * scaleU,
            blurLocalRect.right + 1.0f * scaleU,
            blurLocalRect.bottom + 5.5f * scaleU,
        )
        blurCanvas.drawRoundRect(blurShadowRect, scaledRad + 1.5f * scaleU, scaledRad + 1.5f * scaleU, paint)

        val saveClip = blurCanvas.save()
        blurClipPath.reset()
        blurClipPath.addRoundRect(blurLocalRect, scaledRad, scaledRad, Path.Direction.CW)
        try { blurCanvas.clipPath(blurClipPath) } catch (_: Throwable) { }
        drawBody(blurCanvas, blurLocalRect, scaleU)
        blurCanvas.restoreToCount(saveClip)
        blurCanvas.setBitmap(null)

        val need = totalW * totalH
        val px = blurPxBuf?.takeIf { it.size >= need } ?: IntArray(need).also { blurPxBuf = it }
        val tmp = blurTmpBuf?.takeIf { it.size >= need } ?: IntArray(need).also { blurTmpBuf = it }
        Blur.blurPremultiplied(bmp, radius = BLUR_RADIUS, pxBuf = px, tmpBuf = tmp, passes = BLUR_PASSES)
        return bmp
    }

    /** Draws a preview phone cleanly at rest and smoothly dissolves both interior and bezel edge into optical bokeh when unfocused. */
    private fun drawPhoneWithBokeh(
        canvas: Canvas,
        isHome: Boolean,
        rect: RectF,
        u: Float,
        bezelRad: Float,
        appS: Scheme,
        blurAmt: Float,
        drawBody: (Canvas, RectF, Float, Boolean) -> Unit,
    ) {
        val b = blurAmt.coerceIn(0f, 1f)
        val smoothB = b * b * (3f - 2f * b)
        val sharpA = (1f - smoothB).coerceIn(0f, 1f)
        val blurA = (smoothB * (2f - smoothB)).coerceIn(0f, 1f)

        if (sharpA > 0.005f) {
            val layerSave = if (sharpA < 0.995f) {
                val sa = (sharpA * 255f).roundToInt().coerceIn(0, 255)
                val l = rect.left - 4f * u; val t = rect.top - 2f * u
                val r = rect.right + 4f * u; val bt = rect.bottom + 10f * u
                if (App.sdk >= 21) canvas.saveLayerAlpha(l, t, r, bt, sa)
                else @Suppress("DEPRECATION") canvas.saveLayerAlpha(l, t, r, bt, sa, Canvas.ALL_SAVE_FLAG)
            } else {
                -1
            }
            paint.shader = null
            paint.style = Paint.Style.FILL
            paint.color = ColorMath.withAlpha(Color.BLACK, if (appS.dark) 0.34f else 0.16f)
            tmpRect.set(rect.left - 1.5f * u, rect.top + 3f * u, rect.right + 1.5f * u, rect.bottom + 7f * u)
            canvas.drawRoundRect(tmpRect, bezelRad + 2f * u, bezelRad + 2f * u, paint)

            val saveClip = canvas.save()
            if (App.sdk >= 18) {
                clipPath.reset()
                clipPath.addRoundRect(rect, bezelRad, bezelRad, Path.Direction.CW)
                try { canvas.clipPath(clipPath) } catch (_: Throwable) { }
            }
            drawBody(canvas, rect, u, true)
            canvas.restoreToCount(saveClip)
            if (layerSave >= 0) canvas.restoreToCount(layerSave)
        }

        if (blurA > 0.005f) {
            val blurred = obtainBlurredPhone(isHome, rect, u, bezelRad, appS) { bc, br, bu ->
                drawBody(bc, br, bu, false)
            }
            if (blurred != null && !blurred.isRecycled) {
                val coreW = (if (isHome) homeBlurCoreW else playerBlurCoreW).coerceAtLeast(1)
                val coreH = (if (isHome) homeBlurCoreH else playerBlurCoreH).coerceAtLeast(1)
                val sx = rect.width() / coreW.toFloat()
                val sy = rect.height() / coreH.toFloat()
                blurDstRect.set(
                    rect.left - BLUR_PAD_PX * sx,
                    rect.top - BLUR_PAD_PX * sy,
                    rect.right + BLUR_PAD_PX * sx,
                    rect.bottom + BLUR_PAD_PX * sy,
                )
                bmpPaint.alpha = (blurA * lerp(1f, 0.90f, smoothB) * 255f).roundToInt().coerceIn(0, 255)
                canvas.drawBitmap(blurred, null, blurDstRect, bmpPaint)
                bmpPaint.alpha = 255
            }
        }
    }

    /** Draws Cover-Display vertical stack inside the slim left Settings pane: TOP = Cover Now Playing, BOTTOM = Cover Home. */
    private fun drawCoverVerticalPreview(canvas: Canvas, appS: Scheme) {
        val padH = dpf(2f); val padV = dpf(4f)
        val availW = (width - padH * 2f).coerceAtLeast(dpf(60f))
        val availH = (height - padV * 2f).coerceAtLeast(dpf(120f))
        val stack = PreviewCameraMath.coverVerticalStack(availW, availH, aspect = 374f / 360f, gapFrac = 0.045f)
        frameRect.set(padH + stack.playerL, padV + stack.playerT, padH + stack.playerL + stack.phoneW, padV + stack.playerT + stack.phoneH)
        homeFrameRect.set(padH + stack.homeL, padV + stack.homeT, padH + stack.homeL + stack.phoneW, padV + stack.homeT + stack.phoneH)
        val u = (stack.phoneW / 187f).coerceAtLeast(0.25f)
        val bezelRad = 12f * u

        val tArt = PreviewCameraMath.targetCoverVertical(PreviewFocus.ARTWORK, stack, availW, availH)
        val tCtrl = PreviewCameraMath.targetCoverVertical(PreviewFocus.CONTROLS, stack, availW, availH)
        val tSd = PreviewCameraMath.targetCoverVertical(PreviewFocus.SPEED_DIAL, stack, availW, availH)
        val tSpec = PreviewCameraMath.targetCoverVertical(PreviewFocus.SPECTRUM, stack, availW, availH)
        val tTab = PreviewCameraMath.targetCoverVertical(PreviewFocus.TAB_BAR, stack, availW, availH)
        val curZoom = 1f + (tArt.zoom - 1f) * artFocusW + (tCtrl.zoom - 1f) * ctrlFocusW + (tSd.zoom - 1f) * sdFocusW + (tSpec.zoom - 1f) * specFocusW + (tTab.zoom - 1f) * tabFocusW
        val curPanX = tArt.panX * artFocusW + tCtrl.panX * ctrlFocusW + tSd.panX * sdFocusW + tSpec.panX * specFocusW + tTab.panX * tabFocusW
        val curPanY = tArt.panY * artFocusW + tCtrl.panY * ctrlFocusW + tSd.panY * sdFocusW + tSpec.panY * specFocusW + tTab.panY * tabFocusW

        val camSave = canvas.save()
        if (abs(curZoom - 1f) > 0.002f || abs(curPanX) > 0.3f || abs(curPanY) > 0.3f) {
            canvas.translate(curPanX, curPanY)
            canvas.scale(curZoom, curZoom, width * 0.5f, height * 0.5f)
        }
        val homeBlurAmt = maxOf(artFocusW, ctrlFocusW, specFocusW).coerceIn(0f, 1f)
        val playerBlurAmt = maxOf(sdFocusW, tabFocusW).coerceIn(0f, 1f)

        if (playerBlurAmt > homeBlurAmt) {
            drawPhoneWithBokeh(canvas, isHome = false, frameRect, u, bezelRad, appS, playerBlurAmt) { c, r, su, _ ->
                drawCoverPlayerPhoneBody(c, r, su)
            }
            drawPhoneWithBokeh(canvas, isHome = true, homeFrameRect, u, bezelRad, appS, homeBlurAmt) { c, r, su, recordGrid ->
                drawCoverHomePhoneBody(c, r, su, appS, recordGrid)
            }
        } else {
            drawPhoneWithBokeh(canvas, isHome = true, homeFrameRect, u, bezelRad, appS, homeBlurAmt) { c, r, su, recordGrid ->
                drawCoverHomePhoneBody(c, r, su, appS, recordGrid)
            }
            drawPhoneWithBokeh(canvas, isHome = false, frameRect, u, bezelRad, appS, playerBlurAmt) { c, r, su, _ ->
                drawCoverPlayerPhoneBody(c, r, su)
            }
        }
        canvas.restoreToCount(camSave)

        // No portrait/landscape rotation button in Cover Preview; show [ 全体表示 ] pill only when zoomed onto one frame
        rotateBtnRect.setEmpty()
        val focusVis = maxOf(artFocusW, ctrlFocusW, sdFocusW, specFocusW, tabFocusW).coerceIn(0f, 1f)
        if (focusVis > 0.02f) {
            val btnH = dpf(28f)
            val btnR = btnH * 0.5f
            val fullLabel = "全体表示"
            textPaint.typeface = Fonts.weight(600)
            textPaint.textSize = dpf(10.5f)
            textPaint.textAlign = Paint.Align.CENTER
            val fullW = (textPaint.measureText(fullLabel) + dpf(20f)).coerceAtLeast(dpf(60f))
            val fR = width - dpf(8f)
            val fB = (height - dpf(8f)).coerceAtLeast(btnH + dpf(4f))
            fullBtnRect.set(fR - fullW, fB - btnH, fR, fB)
            canvas.save()
            val sc = lerp(0.88f, 1f, focusVis) * fullBtnPress
            canvas.scale(sc, sc, fullBtnRect.centerX(), fullBtnRect.centerY())
            paint.color = ColorMath.withAlpha(appS.surfaceContainerHighest, 0.94f * focusVis)
            canvas.drawRoundRect(fullBtnRect, btnR, btnR, paint)
            textPaint.color = ColorMath.withAlpha(appS.onSurface, focusVis)
            val rfm = textPaint.fontMetrics
            canvas.drawText(fullLabel, fullBtnRect.centerX(), fullBtnRect.centerY() - (rfm.ascent + rfm.descent) * 0.5f, textPaint)
            canvas.restore()
        } else {
            fullBtnRect.setEmpty()
        }
    }

    /** TOP cover preview: full-bleed Cover-Display Now Playing with active Control Theme, waveform, spectrum, and single-row bottom bar. */
    private fun drawCoverPlayerPhoneBody(canvas: Canvas, rect: RectF, u: Float) {
        val s = if (curDarkSch.dark) curDarkSch else Theme.buildActivePlayerScheme(context, forceDark = true)
        val pL = rect.left; val pT = rect.top; val pR = rect.right; val pB = rect.bottom
        val w = rect.width(); val h = rect.height()
        val solidCtrl = solidCtrlP.coerceIn(0f, 1f)
        val leanCtrl = leanCtrlP.coerceIn(0f, 1f)
        val evCtrl = evCtrlP.coerceIn(0f, 1f)
        val matCtrl = (1f - solidCtrl - leanCtrl - evCtrl).coerceIn(0f, 1f)

        // 1) Full-bleed edge-to-edge cover artwork across ALL artwork themes
        paint.shader = null
        paint.style = Paint.Style.FILL
        paint.color = s.surface
        canvas.drawRect(rect, paint)
        val cb = coverBmp
        if (cb != null && !cb.isRecycled) drawCenterCrop(canvas, cb, rect, 255, biasY = 0.45f)
        else drawSampleCover(canvas, rect, s, diffused = false, alphaFrac = 1f)

        // 2) Authentic cover legibility scrim
        paint.shader = LinearGradient(
            pL, pT, pL, pB,
            intArrayOf(
                ColorMath.withAlpha(Color.BLACK, 0.26f),
                ColorMath.withAlpha(Color.BLACK, 0.10f),
                ColorMath.withAlpha(Color.BLACK, 0.56f),
                ColorMath.withAlpha(Color.BLACK, 0.80f),
            ),
            floatArrayOf(0f, 0.28f, 0.62f, 1f),
            Shader.TileMode.CLAMP,
        )
        canvas.drawRect(rect, paint)
        paint.shader = null

        // Optional Wide Backdrop Audio Spectrum
        val specVis = specOnP.coerceIn(0f, 1f)
        if (specVis > 0.01f) {
            val desiredBars = app.soniva.SpectrumParams.effectiveBarCount(w, 187f * u, Prefs.spectrumDensity)
            specTargetCount = desiredBars
            AudioSpectrumRenderer.drawUpwardBars(
                canvas = canvas,
                bands = specSmoothed,
                barCount = specActiveCount.coerceAtMost(desiredBars),
                left = pL,
                top = pT + h * 0.52f,
                right = pR,
                bottom = pB,
                scheme = s,
                artTheme = Prefs.playerArtTheme,
                ctrlTheme = Prefs.playerCtrlTheme,
                alphaScale = specVis,
                unitPx = u * 0.55f,
                paint = paint,
                tmpRect = tmpRect2,
                gapPct = Prefs.spectrumGap,
                heightPct = Prefs.spectrumHeight,
                opacityPct = Prefs.spectrumOpacity,
                motionBlur = Prefs.spectrumMotionBlur,
                trail1 = specTrail1,
                trail2 = specTrail2,
                trail3 = specTrail3,
            )
        }

        val pad = 7f * u
        val safeL = pL + pad
        val safeR = pR - pad
        val safeW = (safeR - safeL).coerceAtLeast(20f)

        // 3) Slim top bar (comfortably below rounded top corners)
        val topY = pT + 14f * u
        drawSmallIcon(canvas, Ic.DOWN, safeL + 6f * u, topY, 10f * u, Color.WHITE)
        drawSmallIcon(canvas, Ic.EQUALIZER, safeR - 18f * u, topY, 9f * u, Color.WHITE)
        drawSmallIcon(canvas, Ic.MORE, safeR - 5f * u, topY, 9.5f * u, Color.WHITE)
        textPaint.textAlign = Paint.Align.CENTER
        textPaint.typeface = Fonts.weight(600)
        textPaint.textSize = (5.2f * u).coerceAtLeast(3.5f)
        textPaint.color = ColorMath.withAlpha(Color.WHITE, 0.80f)
        canvas.drawText("再生中", rect.centerX(), topY + 2f * u, textPaint)

        // 4) Bottom-packed controls (exact CoverCompact single-row bottom bar + full-size 54:10:74:10:54 ratios)
        val botY = pB - 18f * u // leaves space for Z Flip5 cutout area
        val playSz = 27.5f * u
        val skipSz = playSz * (54f / 74f)
        val btnGap = playSz * (10f / 74f)
        val ctrlCY = botY - playSz * 0.5f

        // Left: [Prev | Play/Pause | Next]
        val prevCX = safeL + skipSz * 0.5f
        val playCX = safeL + skipSz + btnGap + playSz * 0.5f
        val nextCX = safeL + skipSz + btnGap + playSz + btnGap + skipSz * 0.5f
        val skipFillW = (matCtrl + evCtrl).coerceIn(0f, 1f)
        if (skipFillW > 0.01f) {
            val evSkipCol = 0xFFEDEDED.toInt()
            val sc = ColorMath.blend(s.secondaryContainer, evSkipCol, (evCtrl / skipFillW).coerceIn(0f, 1f))
            paint.color = ColorMath.withAlpha(sc, skipFillW)
            canvas.drawCircle(prevCX, ctrlCY, skipSz * 0.5f, paint)
            canvas.drawCircle(nextCX, ctrlCY, skipSz * 0.5f, paint)
        }
        if (leanCtrl > 0.01f) {
            strokePaint.strokeWidth = (0.9f * u).coerceAtLeast(0.75f)
            strokePaint.color = ColorMath.withAlpha(Color.WHITE, 0.85f * leanCtrl)
            canvas.drawCircle(prevCX, ctrlCY, skipSz * 0.5f - strokePaint.strokeWidth * 0.5f, strokePaint)
            canvas.drawCircle(nextCX, ctrlCY, skipSz * 0.5f - strokePaint.strokeWidth * 0.5f, strokePaint)
        }
        val skipIcCol = ColorMath.blend(ColorMath.blend(s.onSecondaryContainer, Color.WHITE, (solidCtrl + leanCtrl).coerceIn(0f, 1f)), 0xFF0A0A0A.toInt(), evCtrl)
        val skipIcSz = skipSz * (26f / 54f)
        drawSmallIcon(canvas, Ic.PREV, prevCX, ctrlCY, skipIcSz, skipIcCol)
        drawSmallIcon(canvas, Ic.NEXT, nextCX, ctrlCY, skipIcSz, skipIcCol)

        val playFillW = (matCtrl + evCtrl).coerceIn(0f, 1f)
        if (playFillW > 0.01f) {
            paint.color = ColorMath.withAlpha(ColorMath.blend(s.primary, Scheme.NOTHING_RED, (evCtrl / playFillW).coerceIn(0f, 1f)), playFillW)
            canvas.drawCircle(playCX, ctrlCY, playSz * 0.5f, paint)
        }
        if (leanCtrl > 0.01f) {
            strokePaint.strokeWidth = (0.95f * u).coerceAtLeast(0.8f)
            strokePaint.color = ColorMath.withAlpha(Color.WHITE, 0.88f * leanCtrl)
            canvas.drawCircle(playCX, ctrlCY, playSz * 0.5f - strokePaint.strokeWidth * 0.5f, strokePaint)
        }
        val playIcCol = ColorMath.blend(ColorMath.blend(s.onPrimary, Color.WHITE, (solidCtrl + leanCtrl).coerceIn(0f, 1f)), Color.WHITE, evCtrl)
        drawSmallIcon(canvas, Ic.PAUSE, playCX, ctrlCY, playSz * (36f / 74f), playIcCol)

        // Right: 3 borderless icon-only tab chips (Queue / Lyrics / Related)
        val tabH = 18f * u
        val tabChipW = 22f * u
        val tabGap = 3f * u
        val tabBaseCol = if (!Prefs.blur && matCtrl > 0.5f) {
            ColorMath.blend(s.surfaceContainerHigh, s.primaryContainer, 0.24f) or (0xFF shl 24)
        } else {
            ColorMath.blend(ColorMath.withAlpha(Color.WHITE, 0.14f), ColorMath.withAlpha(0xFF141416.toInt(), 0.96f), evCtrl)
        }
        val tabIcons = arrayOf(Ic.QUEUE, Ic.LYRICS, Ic.EXPLORE)
        var tx = safeR - (tabChipW * 3f + tabGap * 2f)
        for (ic in tabIcons) {
            tmpRect.set(tx, ctrlCY - tabH * 0.5f, tx + tabChipW, ctrlCY + tabH * 0.5f)
            paint.color = tabBaseCol
            canvas.drawRoundRect(tmpRect, tabH * 0.5f, tabH * 0.5f, paint)
            drawSmallIcon(canvas, ic, tmpRect.centerX(), tmpRect.centerY(), 10.5f * u, Color.WHITE)
            tx += tabChipW + tabGap
        }

        // Timestamps & Seekbar cleanly lifted above bottom row
        val timeBot = botY - playSz - 5f * u
        val timeTop = timeBot - 7f * u
        textPaint.typeface = if (evCtrl > 0.5f) Fonts.geistMono(context) else Fonts.weight(500)
        textPaint.textSize = (5.0f * u).coerceAtLeast(3.5f)
        textPaint.color = ColorMath.withAlpha(Color.WHITE, 0.72f)
        textPaint.textAlign = Paint.Align.LEFT
        canvas.drawText("1:42", safeL + 2f * u, timeBot, textPaint)
        textPaint.textAlign = Paint.Align.RIGHT
        canvas.drawText("3:28", safeR - 2f * u, timeBot, textPaint)

        val seekH = (if (waveOnP > 0.5f) 14f else 12f) * u
        val seekBot = timeTop - 2.5f * u
        val seekTop = seekBot - seekH
        val seekCY = lerp((seekTop + seekBot) * 0.5f, seekTop + seekH * waveCySpring.value.coerceIn(0.2f, 0.8f), waveOnP)
        val prog = 0.44f
        val thumbX = safeL + safeW * prog
        val activeCol = ColorMath.blend(ColorMath.blend(s.primary, Color.WHITE, (solidCtrl + leanCtrl).coerceIn(0f, 1f)), Scheme.NOTHING_RED, evCtrl)
        val inactCol = ColorMath.withAlpha(Color.WHITE, 0.24f)
        if (waveOnP > 0.02f) {
            SeekWaveformRenderer.draw(
                canvas = canvas, paint = paint, rect = tmpRect,
                left = safeL, right = safeR, top = seekTop + u, bottom = seekBot - u, cy = seekCY,
                progress = prog, buffered = 0.72f, peaks = sampleWavePeaks,
                upWeight = waveUpSpring.value, downWeight = waveDownSpring.value, bothWeight = waveBothSpring.value,
                vis = waveOnP, matW = matCtrl, solidW = solidCtrl, leanW = leanCtrl,
                activeColor = activeCol, inactiveColor = inactCol, unitPx = u * 0.48f, dragFrac = 0f, evW = evCtrl,
            )
        }
        strokePaint.strokeCap = if (leanCtrl > 0.5f) Paint.Cap.BUTT else Paint.Cap.ROUND
        strokePaint.strokeWidth = (lerp(2.2f, 1.2f, waveOnP) * matCtrl + 2.4f * solidCtrl + 0.8f * leanCtrl + 1.4f * evCtrl) * u
        strokePaint.color = inactCol
        canvas.drawLine(thumbX + 2f * u * matCtrl, seekCY, safeR, seekCY, strokePaint)
        strokePaint.color = activeCol
        canvas.drawLine(safeL, seekCY, thumbX - 2f * u * matCtrl, seekCY, strokePaint)
        if (matCtrl > 0.05f) {
            paint.color = ColorMath.withAlpha(activeCol, matCtrl)
            val th = min(5.5f * u, seekH * 0.44f)
            tmpRect.set(thumbX - 1.1f * u, seekCY - th, thumbX + 1.1f * u, seekCY + th)
            canvas.drawRoundRect(tmpRect, 1.1f * u, 1.1f * u, paint)
        }
        if (evCtrl > 0.05f) {
            paint.color = ColorMath.withAlpha(Scheme.NOTHING_RED, evCtrl)
            canvas.drawCircle(thumbX, seekCY, 2.6f * u, paint)
        }

        // 3 borderless info chips (exact same design as normal player!)
        val chipH = 11.5f * u
        val chipBot = seekTop - 4f * u
        val chipTop = chipBot - chipH
        val chipBg = when {
            evCtrl > 0.5f -> 0xFF0E0E0E.toInt()
            !Prefs.blur && matCtrl > 0.5f -> ColorMath.blend(s.surfaceContainerHigh, s.primaryContainer, 0.24f) or (0xFF shl 24)
            else -> ColorMath.withAlpha(Color.WHITE, 0.13f)
        }
        paint.color = chipBg
        tmpRect.set(safeL, chipTop, safeL + 44f * u, chipBot)
        canvas.drawRoundRect(tmpRect, chipH * 0.5f, chipH * 0.5f, paint)
        tmpRect.set(safeL + 47f * u, chipTop, safeL + 74f * u, chipBot)
        canvas.drawRoundRect(tmpRect, chipH * 0.5f, chipH * 0.5f, paint)
        tmpRect.set(safeR - 38f * u, chipTop, safeR, chipBot)
        canvas.drawRoundRect(tmpRect, chipH * 0.5f, chipH * 0.5f, paint)
        textPaint.typeface = Fonts.weight(600)
        textPaint.textSize = (4.8f * u).coerceAtLeast(3.2f)
        textPaint.color = ColorMath.withAlpha(Color.WHITE, 0.88f)
        textPaint.textAlign = Paint.Align.CENTER
        val cfm = textPaint.fontMetrics
        val chipTextY = (chipTop + chipBot) * 0.5f - (cfm.ascent + cfm.descent) * 0.5f
        canvas.drawText("スピーカー", safeL + 22f * u, chipTextY, textPaint)
        canvas.drawText("YTM", safeL + 60.5f * u, chipTextY, textPaint)
        canvas.drawText("128 BPM", safeR - 19f * u, chipTextY, textPaint)

        // Left-aligned Title/Artist + 3 right-aligned action icons on SAME row
        val titleBot = chipTop - 5f * u
        val actCY = titleBot - 9f * u
        val actStep = 13.5f * u
        drawSmallIcon(canvas, Ic.SHARE, safeR - 6f * u, actCY, 9.5f * u, ColorMath.withAlpha(Color.WHITE, 0.85f))
        drawSmallIcon(canvas, Ic.PLAYLIST_ADD, safeR - 6f * u - actStep, actCY, 9.5f * u, ColorMath.withAlpha(Color.WHITE, 0.85f))
        drawSmallIcon(canvas, Ic.FAV_O, safeR - 6f * u - actStep * 2f, actCY, 9.5f * u, ColorMath.withAlpha(Color.WHITE, 0.85f))

        val titleMaxW = (safeW - actStep * 3f - 4f * u).coerceAtLeast(24f)
        textPaint.textAlign = Paint.Align.LEFT
        textPaint.typeface = Fonts.weight(700)
        textPaint.textSize = (9.0f * u).coerceAtLeast(4.5f)
        textPaint.color = Color.WHITE
        val ellTitle = TextUtils.ellipsize(trackTitle, textPaint, titleMaxW, TextUtils.TruncateAt.END).toString()
        canvas.drawText(ellTitle, safeL, titleBot - 9.5f * u, textPaint)
        textPaint.typeface = Fonts.weight(500)
        textPaint.textSize = (6.2f * u).coerceAtLeast(3.5f)
        textPaint.color = ColorMath.withAlpha(Color.WHITE, 0.80f)
        val ellArt = TextUtils.ellipsize(trackArtist, textPaint, titleMaxW, TextUtils.TruncateAt.END).toString()
        canvas.drawText(ellArt, safeL, titleBot - 1f * u, textPaint)
    }

    /** BOTTOM cover preview: Cover-Display Home with active AppTheme, Speed Dial grid, and single-row [Mini Player | 3-icon Floating Tab]. */
    private fun drawCoverHomePhoneBody(canvas: Canvas, rect: RectF, u: Float, appS: Scheme, recordGrid: Boolean) {
        val hL = rect.left; val hT = rect.top; val hR = rect.right; val hB = rect.bottom
        val hW = rect.width(); val hH = rect.height()
        val solP = Theme.appThemeP.coerceIn(0f, 1f)
        val grP = Theme.graphiteAppP.coerceIn(0f, 1f)
        val evP = Theme.everythingAppP.coerceIn(0f, 1f)
        val matP = Theme.materialAppP.coerceIn(0f, 1f)

        // 1) Home surface (+ Nothing dot field in Everything)
        paint.shader = null
        paint.style = Paint.Style.FILL
        paint.color = appS.surface
        canvas.drawRect(rect, paint)
        if (evP > 0.02f) {
            paint.color = ColorMath.withAlpha(if (appS.dark) Color.WHITE else Color.BLACK, (if (appS.dark) 0.13f else 0.11f) * evP)
            val step = (min(hW, hH) / 14f).coerceAtLeast(7f)
            val dr = (0.50f * u).coerceAtLeast(0.45f)
            var gy = hT + step * 0.5f
            while (gy < hB) {
                var gx = hL + step * 0.5f
                while (gx < hR) { canvas.drawCircle(gx, gy, dr, paint); gx += step }
                gy += step
            }
        }

        val pad = 7f * u
        val headingTf = when {
            evP > 0.5f -> Fonts.geistMono(context)
            grP > 0.5f -> Fonts.geist(context, semiBold = true)
            else -> Fonts.weight(700)
        }
        val bodyTf = when {
            evP > 0.5f -> Fonts.geistMono(context)
            grP > 0.5f -> Fonts.geist(context, semiBold = false)
            else -> Fonts.weight(500)
        }

        // 2) Compact Header
        val hdrY = hT + 14f * u
        textPaint.textAlign = Paint.Align.LEFT
        textPaint.typeface = headingTf
        textPaint.textSize = (10.5f * u).coerceAtLeast(5f)
        textPaint.color = appS.onSurface
        canvas.drawText("Soniva", hL + pad, hdrY + 5f * u, textPaint)
        val avR = 6f * u
        paint.color = ColorMath.blend(appS.primaryContainer, appS.surfaceContainerHigh, evP)
        canvas.drawCircle(hR - pad - 15f * u, hdrY + 1.5f * u, avR, paint)
        drawSmallIcon(canvas, Ic.ACCOUNT, hR - pad - 15f * u, hdrY + 1.5f * u, avR * 1.4f, ColorMath.blend(appS.onPrimaryContainer, appS.onSurface, evP))
        drawSmallIcon(canvas, Ic.SETTINGS, hR - pad - 4f * u, hdrY + 1.5f * u, 8.5f * u, appS.onSurfaceVariant)

        // 3) Unified Cover Bottom Dock: Left = Mini Player, Right = 3-icon Floating Tab (EXACT same height & Y!)
        val dockH = 26f * u
        val dockBot = hB - 10f * u
        val dockTop = dockBot - dockH
        val dockSafeL = hL + 5f * u
        val dockSafeR = hR - 5f * u
        val tabW = (dockSafeR - dockSafeL) * 0.405f
        val dockGap = 4f * u
        val tabL = dockSafeR - tabW
        val miniR = tabL - dockGap

        // 4) Speed Dial preview grid above the dock
        val sdLabelY = hdrY + 18f * u
        val homeCardFill = HomeCategoryBg.cardFillColor(Prefs.homeCategoryBg, appS, isEverything = evP > 0.5f, isGraphite = grP > 0.5f)
        val gridTopLocal = (sdLabelY + 5f * u) - hT
        val maxGridH = ((dockTop - hT) - 7f * u - gridTopLocal).coerceAtLeast(24f * u)
        val targetGrid = HomePreviewGridMath.compute(
            phoneW = hW, u = u, lp = 0f, pad = pad,
            gridTop = gridTopLocal, maxGridH = maxGridH,
            rows = Prefs.speedDialRows.coerceIn(1, 3), paged = Prefs.speedDialPaged, square = Prefs.speedDialSquarePage,
        )
        val drawTiles = if (recordGrid && sdFromTiles.isNotEmpty() && sdMorphP < 0.999f) {
            HomePreviewGridMath.interpolate(sdFromTiles, targetGrid.tiles, sdMorphP)
        } else targetGrid.tiles
        if (recordGrid) {
            lastHomeGridTiles = targetGrid.tiles
            lastHomeGridBot = targetGrid.gridBottom
        }
        if (homeCardFill != 0) {
            paint.color = homeCardFill
            tmpRect.set(hL + pad * 0.5f, sdLabelY - 7f * u, hR - pad * 0.5f, (hT + targetGrid.gridBottom + 4f * u).coerceAtMost(dockTop - 3f * u))
            canvas.drawRoundRect(tmpRect, 8f * u, 8f * u, paint)
        }
        textPaint.typeface = headingTf
        textPaint.textSize = (6.8f * u).coerceAtLeast(4f)
        textPaint.color = appS.onSurface
        textPaint.textAlign = Paint.Align.LEFT
        canvas.drawText("スピードダイヤル", hL + pad, sdLabelY, textPaint)

        val tileRad = (6.5f * matP + 5f * solP + 5f * grP + 4f * evP) * u
        for (slot in drawTiles) {
            val tl = hL + slot.left
            val tt = hT + slot.top
            if (tt + slot.size > dockTop - 2f * u) continue
            tmpRect.set(tl, tt, tl + slot.size, tt + slot.size)
            val a = slot.alpha.coerceIn(0f, 1f)
            if (slot.id == HomePreviewGridMath.DICE_ID) {
                drawMiniDiceTile(canvas, tmpRect, tileRad, appS, grP, evP, a)
            } else {
                val save = canvas.save()
                sqClipPath.reset()
                sqClipPath.addRoundRect(tmpRect, tileRad, tileRad, Path.Direction.CW)
                try { canvas.clipPath(sqClipPath) } catch (_: Throwable) { }
                val cb = coverBmp
                if (slot.id == 0 && cb != null && !cb.isRecycled) {
                    drawCenterCrop(canvas, cb, tmpRect, (a * 255f).roundToInt().coerceIn(0, 255))
                } else {
                    paint.color = ColorMath.withAlpha(ColorMath.blend(appS.surfaceContainerHigh, appS.primaryContainer, ((slot.id % 3) * 0.14f + 0.10f) * (1f - evP)), a)
                    canvas.drawRect(tmpRect, paint)
                    drawSmallIcon(canvas, Ic.NOTE, tmpRect.centerX(), tmpRect.centerY(), slot.size * 0.36f, ColorMath.withAlpha(appS.onSurfaceVariant, 0.72f * a))
                }
                canvas.restoreToCount(save)
            }
        }

        // 5) Draw Unified Bottom Dock on TOP: Left = Mini Player pill, Right = Compact 3-icon Floating Tab
        val dockRad = dockH * 0.5f
        val matDockFill = ColorMath.blend(appS.surfaceContainerHigh, appS.surfaceContainer, 0.28f)
        val solDockFill = ColorMath.blend(appS.surfaceContainerLow, appS.surfaceContainerHigh, if (appS.dark) 0.45f else 0.55f)
        val grDockFill = if (appS.dark) 0xFF151515.toInt() else 0xFFF0F0F0.toInt()
        val evDockFill = if (appS.dark) 0xFF141417.toInt() else 0xFFF0F0F4.toInt()
        val dockFill = ColorMath.blend(ColorMath.blend(ColorMath.blend(matDockFill, solDockFill, solP), grDockFill, grP), evDockFill, evP)

        // Left: Mini Player stadium capsule
        tmpRect.set(dockSafeL, dockTop, miniR, dockBot)
        paint.color = ColorMath.withAlpha(dockFill, 0.94f)
        canvas.drawRoundRect(tmpRect, dockRad, dockRad, paint)
        val artSz = 18f * u
        val artL = dockSafeL + 4f * u
        val artT = (dockTop + dockBot - artSz) * 0.5f
        tmpRect2.set(artL, artT, artL + artSz, artT + artSz)
        val artSv = canvas.save()
        sqClipPath.reset()
        sqClipPath.addRoundRect(tmpRect2, artSz * 0.5f, artSz * 0.5f, Path.Direction.CW)
        try { canvas.clipPath(sqClipPath) } catch (_: Throwable) { }
        val cb = coverBmp
        if (cb != null && !cb.isRecycled) drawCenterCrop(canvas, cb, tmpRect2, 255)
        else drawSampleCover(canvas, tmpRect2, appS, diffused = false, alphaFrac = 1f)
        canvas.restoreToCount(artSv)

        val playCX = miniR - 11f * u
        val playCY = (dockTop + dockBot) * 0.5f
        drawSmallIcon(canvas, Ic.PLAY, playCX, playCY, 11f * u, appS.onSurface)

        val mTextL = artL + artSz + 3.5f * u
        val mTextMaxW = (playCX - 7f * u - mTextL).coerceAtLeast(10f)
        textPaint.textAlign = Paint.Align.LEFT
        textPaint.typeface = headingTf
        textPaint.textSize = (5.4f * u).coerceAtLeast(3.2f)
        textPaint.color = appS.onSurface
        val mTitle = TextUtils.ellipsize(trackTitle, textPaint, mTextMaxW, TextUtils.TruncateAt.END).toString()
        canvas.drawText(mTitle, mTextL, playCY - 1f * u, textPaint)
        textPaint.typeface = bodyTf
        textPaint.textSize = (4.2f * u).coerceAtLeast(2.8f)
        textPaint.color = appS.onSurfaceVariant
        val mArt = TextUtils.ellipsize(trackArtist, textPaint, mTextMaxW, TextUtils.TruncateAt.END).toString()
        canvas.drawText(mArt, mTextL, playCY + 5.5f * u, textPaint)

        // Right: Compact 3-icon Floating Tab capsule (EXACT same height & Y!)
        tmpRect.set(tabL, dockTop, dockSafeR, dockBot)
        paint.color = ColorMath.withAlpha(dockFill, 0.94f)
        canvas.drawRoundRect(tmpRect, dockRad, dockRad, paint)
        val inset = 2.6f * u
        val slotW = ((tabW - inset * 2f) / 3f).coerceAtLeast(8f)
        val pillH = dockH - inset * 2f
        val activeSlotRect = tmpRect2
        activeSlotRect.set(tabL + inset, dockTop + inset, tabL + inset + slotW, dockTop + inset + pillH)
        val matPill = appS.secondaryContainer
        val solPill = if (appS.dark) ColorMath.blend(0xFF34343A.toInt(), appS.primary, 0.28f) else ColorMath.blend(0xFFE6E6EC.toInt(), appS.primary, 0.20f)
        val grPill = if (appS.dark) ColorMath.blend(0xFF252525.toInt(), appS.primary, 0.22f) else ColorMath.blend(0xFFE6E6E6.toInt(), appS.primary, 0.14f)
        val evPill = appS.inverseSurface
        paint.color = ColorMath.blend(ColorMath.blend(ColorMath.blend(matPill, solPill, solP), grPill, grP), evPill, evP)
        canvas.drawRoundRect(activeSlotRect, pillH * 0.5f, pillH * 0.5f, paint)

        val navIcons = arrayOf(Ic.HOME, Ic.SEARCH, Ic.LIBRARY_O)
        val selIcCol = ColorMath.blend(ColorMath.blend(appS.onSecondaryContainer, appS.primary, (solP + grP).coerceIn(0f, 1f)), appS.inverseOnSurface, evP)
        for (i in 0..2) {
            val icX = tabL + inset + (i + 0.5f) * slotW
            drawSmallIcon(canvas, navIcons[i], icX, playCY, 10.5f * u, if (i == 0) selIcCol else appS.onSurfaceVariant)
        }
    }

    /** Draws the LEFT phone: live Home screen reflecting AppTheme, Light/Dark, Accent, TabBarStyle, and Speed Dial settings. */
    private fun drawHomePhone(
        canvas: Canvas,
        rect: RectF,
        u: Float,
        bezelRad: Float,
        lp: Float,
        appS: Scheme,
        blurAmt: Float,
    ) = drawPhoneWithBokeh(canvas, isHome = true, rect, u, bezelRad, appS, blurAmt) { c, r, su, recordGrid ->
        drawHomePhoneBody(c, r, su, lp, appS, recordGrid = recordGrid)
    }

    private fun drawHomePhoneBody(
        canvas: Canvas,
        rect: RectF,
        u: Float,
        lp: Float,
        appS: Scheme,
        recordGrid: Boolean,
    ) {
        val hL = rect.left; val hT = rect.top; val hR = rect.right; val hB = rect.bottom
        val hW = rect.width(); val hH = rect.height()
        val solP = Theme.appThemeP.coerceIn(0f, 1f)
        val grP = Theme.graphiteAppP.coerceIn(0f, 1f)
        val evP = Theme.everythingAppP.coerceIn(0f, 1f)
        val matP = Theme.materialAppP.coerceIn(0f, 1f)
        val nonMatP = (1f - matP).coerceIn(0f, 1f)
        val cleanP = (solP + grP).coerceIn(0f, 1f)
        val fp = tabFloatP.coerceIn(0f, 1f)

        // 1) Home surface background (+ subtle Everything dot field)
        paint.shader = null
        paint.style = Paint.Style.FILL
        paint.color = appS.surface
        canvas.drawRect(rect, paint)
        if (evP > 0.02f) {
            paint.color = ColorMath.withAlpha(if (appS.dark) Color.WHITE else Color.BLACK, (if (appS.dark) 0.13f else 0.11f) * evP)
            val shortSide = min(hW, hH).coerceAtLeast(36f)
            val step = (shortSide / (360f / NothingDotField.STEP_DP)).coerceAtLeast(8f)
            val dr = (0.55f * u).coerceAtLeast(0.45f)
            var gy = hT + step * 0.5f
            while (gy < hB) {
                var gx = hL + step * 0.5f
                while (gx < hR) {
                    canvas.drawCircle(gx, gy, dr, paint)
                    gx += step
                }
                gy += step
            }
        }

        val pad = 11f * u
        val innerW = (hW - pad * 2f).coerceAtLeast(24f)
        val headingTf = when {
            evP > 0.5f -> Fonts.geistMono(context)
            grP > 0.5f -> Fonts.geist(context, semiBold = true)
            else -> Fonts.weight(700)
        }
        val bodyTf = when {
            evP > 0.5f -> Fonts.geistMono(context)
            grP > 0.5f -> Fonts.geist(context, semiBold = false)
            else -> Fonts.weight(500)
        }

        // 2) Status pill (Portrait only) & Greeting Header (zero hard color flips across AppThemes!)
        val statusA = 0.55f * (1f - lp)
        if (statusA > 0.02f) {
            paint.color = ColorMath.withAlpha(appS.onSurface, statusA)
            tmpRect.set(hL + hW * 0.40f, hT + 6f * u, hL + hW * 0.60f, hT + 9f * u)
            canvas.drawRoundRect(tmpRect, 2f * u, 2f * u, paint)
        }
        val hdrTop = hT + lerp(16f, 8f, lp) * u
        textPaint.textAlign = Paint.Align.LEFT
        if (lp < 0.85f) {
            textPaint.typeface = bodyTf
            textPaint.textSize = (6.4f * u).coerceAtLeast(3.5f)
            textPaint.color = ColorMath.withAlpha(appS.onSurfaceVariant, (1f - lp / 0.85f).coerceIn(0f, 1f))
            canvas.drawText("こんにちは", hL + pad, hdrTop + 7f * u, textPaint)
        }
        textPaint.typeface = headingTf
        textPaint.textSize = (lerp(13.5f, 11.0f, lp) * u).coerceAtLeast(5f)
        textPaint.color = appS.onSurface
        canvas.drawText("Soniva", hL + pad, hdrTop + lerp(21f, 11f, lp) * u, textPaint)

        val hdrIconY = hdrTop + lerp(14f, 8f, lp) * u
        val avR = lerp(8.0f, 6.4f, lp) * u
        val avCX = hR - pad - 18f * u
        paint.color = ColorMath.blend(appS.primaryContainer, appS.surfaceContainerHigh, evP)
        canvas.drawCircle(avCX, hdrIconY, avR, paint)
        drawSmallIcon(canvas, Ic.ACCOUNT, avCX, hdrIconY, avR * 1.45f, ColorMath.blend(appS.onPrimaryContainer, appS.onSurface, evP))
        drawSmallIcon(canvas, Ic.SETTINGS, hR - pad - 4.5f * u, hdrIconY, lerp(10.5f, 9.0f, lp) * u, appS.onSurfaceVariant)

        // 3) Mood chips (Portrait only; fades smoothly in Landscape)
        val moodAlpha = (1f - lp * 1.35f).coerceIn(0f, 1f)
        val moodY = hdrTop + 28f * u
        val moodH = 14.5f * u
        if (moodAlpha > 0.02f) {
            val chipRad = (6.5f * matP + 6f * solP + 5f * grP + 9f * evP) * u
            val moods = arrayOf("リラックス", "エナジー", "ポジティブ")
            var mx = hL + pad
            textPaint.typeface = bodyTf
            textPaint.textSize = (6.2f * u).coerceAtLeast(3.5f)
            textPaint.textAlign = Paint.Align.CENTER
            for (m in moods) {
                val mw = (textPaint.measureText(m) + 11f * u).coerceAtLeast(24f * u)
                if (mx > hR - 4f * u) break
                paint.color = ColorMath.withAlpha(appS.surfaceContainerHigh, moodAlpha)
                tmpRect.set(mx, moodY, mx + mw, moodY + moodH)
                canvas.drawRoundRect(tmpRect, chipRad, chipRad, paint)
                textPaint.color = ColorMath.withAlpha(appS.onSurface, 0.88f * moodAlpha)
                val fm = textPaint.fontMetrics
                canvas.drawText(m, tmpRect.centerX(), tmpRect.centerY() - (fm.ascent + fm.descent) * 0.5f, textPaint)
                mx += mw + 4.5f * u
            }
        }

        // Bottom anchors for NavBar + Mini Player
        val navH = lerp(lerp(34f, 28f, fp), lerp(25f, 22f, fp), lp) * u
        val miniH = lerp(23f, 18f, lp) * u
        val miniBot = hB - navH - lerp(4f, 3f, lp) * u
        val miniTop = miniBot - miniH

        // 4) Speed Dial section header + source filter chips (with optional category card backdrop preview)
        val sdHeadY = lerp(moodY + moodH + 17f * u, hdrTop + 26f * u, lp)
        val homeCatBg = Prefs.homeCategoryBg
        val homeCardFill = HomeCategoryBg.cardFillColor(homeCatBg, appS, isEverything = evP > 0.5f, isGraphite = grP > 0.5f)
        val rows = Prefs.speedDialRows.coerceIn(1, 4)
        val paged = Prefs.speedDialPaged
        val square = Prefs.speedDialSquarePage
        val chipH = lerp(13.5f, 11.5f, lp) * u
        val pChipY = sdHeadY + 6f * u
        val gridTopLocal = lerp(pChipY + chipH + 7f * u, sdHeadY + 7f * u, lp) - hT
        val dotsReserve = 10f * u * sdPagedP
        val maxGridH = ((miniTop - hT) - 8f * u - gridTopLocal - dotsReserve).coerceAtLeast(16f * u)
        val targetGrid = HomePreviewGridMath.compute(
            phoneW = hW, u = u, lp = lp, pad = pad,
            gridTop = gridTopLocal, maxGridH = maxGridH,
            rows = rows, paged = paged, square = square,
        )
        val morphT = if (recordGrid) sdMorphP else 1f
        val drawTiles = if (recordGrid && sdFromTiles.isNotEmpty() && morphT < 0.999f) {
            HomePreviewGridMath.interpolate(sdFromTiles, targetGrid.tiles, morphT)
        } else {
            targetGrid.tiles
        }
        val interpGridBotLocal = if (recordGrid && sdFromGridBot > 0f && morphT < 0.999f) {
            lerp(sdFromGridBot, targetGrid.gridBottom, morphT)
        } else {
            targetGrid.gridBottom
        }
        if (recordGrid) {
            lastHomeGridTiles = drawTiles
            lastHomeGridBot = interpGridBotLocal
        }
        if (homeCardFill != 0) {
            val cardRad = (10f * matP + 9f * cleanP + 7f * evP) * u
            paint.color = homeCardFill
            val cardTop = sdHeadY - 12f * u
            val cardBot = (hT + interpGridBotLocal + (if (sdPagedP > 0.02f) 11f * u * sdPagedP else 0f) + 6f * u).coerceAtMost(miniTop - 2f * u)
            if (cardBot > cardTop + 8f * u) {
                tmpRect.set(hL + pad * 0.52f, cardTop, hR - pad * 0.52f, cardBot)
                canvas.drawRoundRect(tmpRect, cardRad, cardRad, paint)
            }
        }
        textPaint.typeface = headingTf
        textPaint.textSize = (lerp(11.4f, 9.8f, lp) * u).coerceAtLeast(4.5f)
        textPaint.textAlign = Paint.Align.LEFT
        textPaint.color = ColorMath.blend(appS.primary, appS.onSurface, nonMatP)
        canvas.drawText("スピードダイヤル", hL + pad, sdHeadY, textPaint)

        // Filter pills: [ YT(M) ] [ SC ] (continuous color blends — zero snaps!)
        val chipRad = chipH * (0.48f * matP + 0.34f * cleanP + 0.50f * evP)
        val lChipY = sdHeadY - chipH * 0.78f
        val chipY = lerp(pChipY, lChipY, lp)
        val fChipL = lerp(hL + pad, hL + pad + 88f * u, lp)
        val ytW = 34f * u; val scW = 22f * u
        paint.color = ColorMath.blend(appS.primary, appS.inverseSurface, evP)
        tmpRect.set(fChipL, chipY, fChipL + ytW, chipY + chipH)
        canvas.drawRoundRect(tmpRect, chipRad, chipRad, paint)
        textPaint.typeface = headingTf
        textPaint.textSize = (5.8f * u).coerceAtLeast(3.5f)
        textPaint.textAlign = Paint.Align.CENTER
        textPaint.color = ColorMath.blend(appS.onPrimary, appS.inverseOnSurface, evP)
        val cfm = textPaint.fontMetrics
        canvas.drawText("YT(M)", tmpRect.centerX(), tmpRect.centerY() - (cfm.ascent + cfm.descent) * 0.5f, textPaint)

        paint.color = appS.surfaceContainerHigh
        tmpRect.set(fChipL + ytW + 4f * u, chipY, fChipL + ytW + 4f * u + scW, chipY + chipH)
        canvas.drawRoundRect(tmpRect, chipRad, chipRad, paint)
        textPaint.color = appS.onSurfaceVariant
        canvas.drawText("SC", tmpRect.centerX(), tmpRect.centerY() - (cfm.ascent + cfm.descent) * 0.5f, textPaint)

        // 5) Persistent-tile animated Speed Dial Grid (existing jackets & Dice glide seamlessly; new/old tiles fade smoothly!)
        val tileRad = (7.2f * matP + 6.0f * solP + 5.2f * grP + 3.2f * evP) * u

        val tileColors = intArrayOf(
            ColorMath.blend(appS.primaryContainer, appS.primary, 0.28f),
            ColorMath.blend(appS.tertiaryContainer, appS.tertiary, 0.25f),
            ColorMath.blend(appS.secondaryContainer, appS.primary, 0.18f),
            ColorMath.blend(appS.surfaceContainerHighest, appS.primaryContainer, 0.55f),
            ColorMath.blend(appS.surfaceContainerHigh, appS.tertiaryContainer, 0.45f),
            ColorMath.blend(appS.primary, appS.surfaceContainerHighest, 0.55f),
        )

        for (slot in drawTiles) {
            if (slot.alpha <= 0.01f) continue
            val tx = hL + slot.left
            val ty = hT + slot.top
            if (tx > hR + 2f) continue
            tmpRect.set(tx, ty, tx + slot.size, ty + slot.size)
            if (slot.id == HomePreviewGridMath.DICE_ID) {
                drawMiniDiceTile(canvas, tmpRect, tileRad, appS, grP, evP, slot.alpha)
            } else {
                drawMiniSpeedTile(canvas, tmpRect, tileRad, slot.id, tileColors, appS, evP, u, alphaFrac = slot.alpha)
            }
        }

        var gridActualBottom = hT + interpGridBotLocal
        // Page indicator dots smoothly fade in/out with sdPagedP (zero snap!)
        if (sdPagedP > 0.02f) {
            val dotY = gridActualBottom + 5.5f * u
            val activeDotCol = ColorMath.withAlpha(ColorMath.blend(appS.primary, appS.onSurface, evP), sdPagedP)
            val idleDotCol = ColorMath.withAlpha(appS.onSurfaceVariant, 0.34f * sdPagedP)
            val dotCX = hL + hW * 0.5f
            val dR = 1.6f * u
            paint.color = activeDotCol
            tmpRect.set(dotCX - 9f * u, dotY - dR, dotCX - 2f * u, dotY + dR)
            canvas.drawRoundRect(tmpRect, dR, dR, paint)
            paint.color = idleDotCol
            canvas.drawCircle(dotCX + 2.5f * u, dotY, dR, paint)
            canvas.drawCircle(dotCX + 7.5f * u, dotY, dR, paint)
            gridActualBottom += 8.5f * u * sdPagedP
        }

        // 6) Below Speed Dial: "曲のミックス" smoothly glides vertically & fades cleanly as space opens/closes
        val mixTop = gridActualBottom + 10f * u
        val mixAlpha = ((miniTop - (mixTop + 14f * u)) / (18f * u)).coerceIn(0f, 1f)
        if (mixAlpha > 0.02f) {
            if (homeCardFill != 0) {
                val cardRad = (10f * matP + 9f * cleanP + 7f * evP) * u
                paint.color = ColorMath.withAlpha(homeCardFill, mixAlpha)
                val mcTop = mixTop - 3f * u
                val mcBot = (miniTop - 2f * u).coerceAtLeast(mcTop + 14f * u)
                tmpRect.set(hL + pad * 0.52f, mcTop, hR - pad * 0.52f, mcBot)
                canvas.drawRoundRect(tmpRect, cardRad, cardRad, paint)
            }
            textPaint.typeface = headingTf
            textPaint.textSize = (9.5f * u).coerceAtLeast(4.5f)
            textPaint.textAlign = Paint.Align.LEFT
            textPaint.color = ColorMath.withAlpha(appS.onSurface, mixAlpha)
            canvas.drawText("曲のミックス", hL + pad, mixTop + 8f * u, textPaint)

            var rowY = mixTop + 14f * u
            val rowH = 22f * u
            var rIdx = 0
            while (rIdx < 2) {
                val rowA = (((miniTop - (rowY + rowH * 0.35f)) / (14f * u)).coerceIn(0f, 1f)) * mixAlpha
                if (rowA <= 0.02f) break
                tmpRect.set(hL + pad, rowY, hL + pad + rowH, rowY + rowH)
                drawMiniSpeedTile(canvas, tmpRect, 4.5f * u, rIdx + 3, tileColors, appS, evP, u, withLabel = false, alphaFrac = rowA)
                paint.color = ColorMath.withAlpha(appS.onSurface, 0.72f * rowA)
                tmpRect.set(hL + pad + rowH + 6f * u, rowY + 4f * u, hL + pad + rowH + 6f * u + innerW * (if (rIdx == 0) 0.44f else 0.36f), rowY + 9f * u)
                canvas.drawRoundRect(tmpRect, 2.5f * u, 2.5f * u, paint)
                paint.color = ColorMath.withAlpha(appS.onSurfaceVariant, 0.45f * rowA)
                tmpRect.set(hL + pad + rowH + 6f * u, rowY + 12.5f * u, hL + pad + rowH + 6f * u + innerW * 0.30f, rowY + 16.5f * u)
                canvas.drawRoundRect(tmpRect, 2f * u, 2f * u, paint)
                rowY += rowH + 6f * u
                rIdx++
            }
        }

        // 7) Bottom surface gradient behind Mini Player & NavBar
        val gradTop = miniTop - 10f * u
        paint.alpha = 255
        paint.shader = LinearGradient(
            hL, gradTop, hL, hB,
            intArrayOf(Color.TRANSPARENT, ColorMath.withAlpha(appS.surface, 0.88f), appS.surface),
            floatArrayOf(0f, 0.35f, 1f),
            Shader.TileMode.CLAMP,
        )
        canvas.drawRect(hL, gradTop, hR, hB, paint)
        paint.shader = null

        // 8) Mini Player Pill (continuous color blends — zero snaps!)
        val miniRad = (10f * matP + 9f * solP + 7.5f * grP + 5f * evP) * u
        val evSurfaceCol = if (appS.dark) 0xFF141416.toInt() else 0xFFEFEFF2.toInt()
        val stdMiniBg = ColorMath.blend(appS.surfaceContainerHigh, appS.surfaceContainerHighest, if (Prefs.blur) 0.45f else 0.88f)
        paint.color = ColorMath.blend(stdMiniBg, evSurfaceCol, evP)
        tmpRect.set(hL + pad * 0.85f, miniTop, hR - pad * 0.85f, miniBot)
        canvas.drawRoundRect(tmpRect, miniRad, miniRad, paint)

        val miniArtPad = 3.2f * u
        val miniArtSz = (miniH - miniArtPad * 2f).coerceAtLeast(6f)
        tmpRect2.set(tmpRect.left + miniArtPad, miniTop + miniArtPad, tmpRect.left + miniArtPad + miniArtSz, miniTop + miniArtPad + miniArtSz)
        val svMini = canvas.save()
        if (App.sdk >= 18) {
            sqClipPath.reset()
            sqClipPath.addRoundRect(tmpRect2, 3.5f * u, 3.5f * u, Path.Direction.CW)
            try { canvas.clipPath(sqClipPath) } catch (_: Throwable) { }
        }
        val cb = coverBmp
        if (cb != null && !cb.isRecycled) drawCenterCrop(canvas, cb, tmpRect2, 255, 0.5f)
        else drawSampleCover(canvas, tmpRect2, appS, diffused = false, alphaFrac = 1f)
        canvas.restoreToCount(svMini)

        val mtL = tmpRect2.right + 5f * u
        val mtMaxW = (tmpRect.right - 22f * u - mtL).coerceAtLeast(10f)
        textPaint.textAlign = Paint.Align.LEFT
        textPaint.typeface = headingTf
        textPaint.textSize = (lerp(6.8f, 6.0f, lp) * u).coerceAtLeast(3.5f)
        textPaint.color = appS.onSurface
        canvas.drawText(TextUtils.ellipsize(trackTitle, textPaint, mtMaxW, TextUtils.TruncateAt.END).toString(), mtL, miniTop + miniH * 0.58f, textPaint)
        drawSmallIcon(canvas, if (playingAnim) Ic.PAUSE else Ic.PLAY, tmpRect.right - 10f * u, miniTop + miniH * 0.5f, 9f * u, appS.onSurface)

        // 9) Bottom Navigation Bar (continuous AppTheme + Default <-> Floating morph!)
        val navTop = hB - navH
        val dockMx = 9f * u * fp
        val dockBotPad = 4f * u * fp
        val dockTopPad = 2f * u * fp
        val dockL = hL + dockMx
        val dockR = hR - dockMx
        val dockT = navTop + dockTopPad
        val dockB = hB - dockBotPad
        val dockH = (dockB - dockT).coerceAtLeast(10f * u)
        val dockRCorner = dockH * 0.5f

        if (fp > 0.02f) {
            val stdDockBg = ColorMath.blend(appS.surfaceContainerHigh, appS.surfaceContainerHighest, 0.55f)
            paint.color = ColorMath.withAlpha(ColorMath.blend(stdDockBg, evSurfaceCol, evP), 0.96f * fp)
            tmpRect.set(dockL, dockT, dockR, dockB)
            canvas.drawRoundRect(tmpRect, dockRCorner, dockRCorner, paint)
        }

        val floatInset = (dockH * 0.14f).coerceIn(1.8f * u, 4.2f * u)
        val barInnerL = lerp(hL + 4f * u, dockL + floatInset, fp)
        val barInnerR = lerp(hR - 4f * u, dockR - floatInset, fp)
        val cellW = (barInnerR - barInnerL) / 3f
        val pillH = lerp(14f * u, (dockH - floatInset * 2f).coerceAtLeast(8f * u), fp)
        val pillCY = lerp(navTop + navH * 0.38f, (dockT + dockB) * 0.5f, fp)
        val pillW = lerp(min(cellW * 0.72f, 34f * u), cellW, fp)
        val homeCX = barInnerL + cellW * 0.5f

        val cleanPill = ColorMath.withAlpha(appS.primary, if (appS.dark) 0.24f else 0.16f)
        val activePillCol = ColorMath.blend(ColorMath.blend(appS.secondaryContainer, cleanPill, cleanP), appS.inverseSurface, evP)
        paint.color = activePillCol
        tmpRect.set(homeCX - pillW * 0.5f, pillCY - pillH * 0.5f, homeCX + pillW * 0.5f, pillCY + pillH * 0.5f)
        canvas.drawRoundRect(tmpRect, pillH * 0.5f, pillH * 0.5f, paint)

        val navIcons = arrayOf(Ic.HOME, Ic.SEARCH, Ic.LIBRARY_O)
        val navLabels = arrayOf("ホーム", "検索", "ライブラリ")
        val selIcCol = ColorMath.blend(ColorMath.blend(appS.onSecondaryContainer, appS.primary, cleanP), appS.inverseOnSurface, evP)
        val unselIcCol = appS.onSurfaceVariant
        val selLblCol = ColorMath.blend(appS.onSurface, appS.primary, cleanP)
        val lblAlpha = (1f - fp * 1.4f).coerceIn(0f, 1f)
        for (i in 0..2) {
            val cx = barInnerL + cellW * (i + 0.5f)
            drawSmallIcon(canvas, navIcons[i], cx, pillCY, lerp(10f, 9.2f, lp) * u, if (i == 0) selIcCol else unselIcCol)
            if (lblAlpha > 0.02f) {
                textPaint.typeface = if (i == 0) headingTf else bodyTf
                textPaint.textSize = (5.4f * u).coerceAtLeast(3.4f)
                textPaint.textAlign = Paint.Align.CENTER
                textPaint.color = ColorMath.withAlpha(if (i == 0) selLblCol else unselIcCol, lblAlpha)
                canvas.drawText(navLabels[i], cx, navTop + navH * 0.84f, textPaint)
            }
        }
    }

    private fun drawMiniSpeedTile(
        canvas: Canvas,
        rect: RectF,
        rad: Float,
        idx: Int,
        palette: IntArray,
        appS: Scheme,
        evP: Float,
        u: Float,
        withLabel: Boolean = true,
        alphaFrac: Float = 1f,
    ) {
        val a = alphaFrac.coerceIn(0f, 1f)
        if (a <= 0.01f) return
        val sv = canvas.save()
        if (App.sdk >= 18) {
            sqClipPath.reset()
            sqClipPath.addRoundRect(rect, rad, rad, Path.Direction.CW)
            try { canvas.clipPath(sqClipPath) } catch (_: Throwable) { }
        }
        val cb = coverBmp
        if (idx == 0 && cb != null && !cb.isRecycled) {
            drawCenterCrop(canvas, cb, rect, (a * 255f).roundToInt().coerceIn(0, 255), 0.5f)
        } else {
            val luma1 = if (appS.dark) (0x24 + (idx % 4) * 0x0A) else (0xDC - (idx % 4) * 0x0C)
            val luma2 = if (appS.dark) (0x16 + (idx % 3) * 0x08) else (0xC8 - (idx % 3) * 0x0A)
            val c1 = ColorMath.withAlpha(ColorMath.blend(palette[idx % palette.size], Color.rgb(luma1, luma1, luma1), evP), a)
            val c2 = ColorMath.withAlpha(ColorMath.blend(palette[(idx + 2) % palette.size], Color.rgb(luma2, luma2, luma2), evP), a)
            // Reset paint alpha before binding shader so fading exiting tiles never dim subsequent jacket gradients!
            paint.alpha = 255
            paint.shader = LinearGradient(rect.left, rect.top, rect.right, rect.bottom, c1, c2, Shader.TileMode.CLAMP)
            canvas.drawRect(rect, paint)
            paint.shader = null
            val noteA = lerp(0.38f, if (!appS.dark) 0.55f else 0.38f, evP) * a
            drawSmallIcon(canvas, Ic.DOUBLE_NOTE, rect.centerX(), rect.centerY() - rect.height() * 0.06f, rect.width() * 0.34f, ColorMath.withAlpha(Color.WHITE, noteA))
        }
        if (withLabel && rect.height() >= 14f * u) {
            paint.alpha = 255
            paint.shader = LinearGradient(rect.left, rect.bottom - rect.height() * 0.44f, rect.left, rect.bottom, Color.TRANSPARENT, ColorMath.withAlpha(Color.BLACK, 0.68f * a), Shader.TileMode.CLAMP)
            canvas.drawRect(rect.left, rect.bottom - rect.height() * 0.44f, rect.right, rect.bottom, paint)
            paint.shader = null
            val barH = (rect.height() * 0.10f).coerceIn(1.2f, 3.6f * u)
            paint.color = ColorMath.withAlpha(Color.WHITE, 0.84f * a)
            val barL = rect.left + rect.width() * 0.12f
            val barW = rect.width() * (0.46f + (idx % 3) * 0.12f)
            tmpRect2.set(barL, rect.bottom - barH * 2.1f, barL + barW, rect.bottom - barH * 1.1f)
            canvas.drawRoundRect(tmpRect2, barH * 0.5f, barH * 0.5f, paint)
        }
        canvas.restoreToCount(sv)
    }

    private fun drawMiniDiceTile(canvas: Canvas, rect: RectF, rad: Float, appS: Scheme, grP: Float, evP: Float, alphaFrac: Float = 1f) {
        val a = alphaFrac.coerceIn(0f, 1f)
        if (a <= 0.01f) return
        val matBg = ColorMath.blend(appS.surfaceContainerHighest, appS.primaryContainer, 0.50f)
        val grBg = ColorMath.blend(matBg, appS.surfaceContainerHigh, grP)
        paint.color = ColorMath.withAlpha(ColorMath.blend(grBg, if (appS.dark) 0xFF1E1E20.toInt() else 0xFFE5E5EA.toInt(), evP), a)
        canvas.drawRoundRect(rect, rad, rad, paint)
        val pipBase = if (appS.dark) appS.primary else appS.onPrimaryContainer
        paint.color = ColorMath.withAlpha(ColorMath.blend(pipBase, appS.onSurface, evP), a)
        val w = rect.width(); val h = rect.height()
        val r = (w * 0.082f).coerceAtLeast(1.0f)
        val lo = 0.28f; val mid = 0.50f; val hi = 0.72f
        canvas.drawCircle(rect.left + w * lo, rect.top + h * lo, r, paint)
        canvas.drawCircle(rect.left + w * hi, rect.top + h * lo, r, paint)
        canvas.drawCircle(rect.left + w * mid, rect.top + h * mid, r, paint)
        canvas.drawCircle(rect.left + w * lo, rect.top + h * hi, r, paint)
        canvas.drawCircle(rect.left + w * hi, rect.top + h * hi, r, paint)
    }

    /** Draws the RIGHT phone: Now Playing preview (Artwork, Controls, Waveform, Audio Spectrum — blurred when Home is focused). */
    private fun drawPlayerPhone(
        canvas: Canvas,
        rect: RectF,
        u: Float,
        bezelRad: Float,
        lp: Float,
        appS: Scheme,
        blurAmt: Float,
    ) = drawPhoneWithBokeh(canvas, isHome = false, rect, u, bezelRad, appS, blurAmt) { c, r, su, _ ->
        drawPlayerPhoneBody(c, r, su, lp)
    }

    private fun drawPlayerPhoneBody(
        canvas: Canvas,
        rect: RectF,
        u: Float,
        lp: Float,
    ) {
        val s = curDarkSch // strictly isolated from AppTheme!
        val artClamped = solidArtP.coerceIn(0f, 1f)
        val leanArtW = leanArtP.coerceIn(0f, 1f)
        val evArtW = evArtP.coerceIn(0f, 1f)
        val matArtW = (1f - artClamped - leanArtW - evArtW).coerceIn(0f, 1f)
        val solidCtrlW = solidCtrlP.coerceIn(0f, 1f)
        val leanCtrlW = leanCtrlP.coerceIn(0f, 1f)
        val evCtrlW = evCtrlP.coerceIn(0f, 1f)
        val matCtrlW = (1f - solidCtrlW - leanCtrlW - evCtrlW).coerceIn(0f, 1f)
        val waveVis = waveOnP.coerceIn(0f, 1f)
        val specVis = specOnP.coerceIn(0f, 1f)

        val pL = rect.left; val pT = rect.top
        val phoneW = rect.width(); val phoneH = rect.height()

        // 1) Base blurred / tinted player backdrop
        paint.style = Paint.Style.FILL
        val baseTop = ColorMath.blend(s.surface, s.primaryContainer, if (Prefs.blur) 0.42f else 0.28f)
        val baseMid = ColorMath.blend(s.surface, s.primaryContainer, if (Prefs.blur) 0.28f else 0.18f)
        val baseBot = ColorMath.blend(s.surfaceContainerLowest, s.primaryContainer, 0.18f)
        paint.shader = LinearGradient(pL, pT, pL, rect.bottom, intArrayOf(baseTop, baseMid, baseBot), floatArrayOf(0f, 0.56f, 1f), Shader.TileMode.CLAMP)
        canvas.drawRect(rect, paint)
        paint.shader = null
        val bgB = blurBmp ?: coverBmp
        val bgAlphaByte = lerp(if (Prefs.blur) 155f else 80f, 245f, evArtW).roundToInt().coerceIn(0, 255)
        if (bgB != null && !bgB.isRecycled) drawCenterCrop(canvas, bgB, rect, bgAlphaByte)

        // 2) Full-bleed Solid Artwork:
        //    - Pure ambient color wash rises smoothly early (0..0.78) with ZERO recognizable shapes -> zero double image!
        //    - Crisp Solid composite only fades in once expanding square reaches exact solidSide & exact center (0.80..0.98)!
        if (artClamped > 0.01f) {
            val ambA = (artClamped / 0.78f).coerceIn(0f, 1f)
            val sharpA = ((artClamped - 0.80f) / 0.18f).coerceIn(0f, 1f)
            tmpRect.set(pL, pT, rect.right, rect.bottom)
            if (lp < 0.995f) {
                val (pAmb, pShp) = ensureBleedCaches(s, landscape = false)
                if (pAmb != null && !pAmb.isRecycled && ambA > 0.01f) {
                    bmpPaint.alpha = (ambA * (1f - lp) * 255f).roundToInt().coerceIn(0, 255)
                    canvas.drawBitmap(pAmb, null, tmpRect, bmpPaint)
                }
                if (pShp != null && !pShp.isRecycled && sharpA > 0.01f) {
                    bmpPaint.alpha = (sharpA * (1f - lp) * 255f).roundToInt().coerceIn(0, 255)
                    canvas.drawBitmap(pShp, null, tmpRect, bmpPaint)
                }
            }
            if (lp > 0.005f) {
                val (lAmb, lShp) = ensureBleedCaches(s, landscape = true)
                if (lAmb != null && !lAmb.isRecycled && ambA > 0.01f) {
                    bmpPaint.alpha = (ambA * lp * 255f).roundToInt().coerceIn(0, 255)
                    canvas.drawBitmap(lAmb, null, tmpRect, bmpPaint)
                }
                if (lShp != null && !lShp.isRecycled && sharpA > 0.01f) {
                    bmpPaint.alpha = (sharpA * lp * 255f).roundToInt().coerceIn(0, 255)
                    canvas.drawBitmap(lShp, null, tmpRect, bmpPaint)
                }
            }
        }

        // 3) Smoothly crossfaded Portrait <-> Landscape Scrim (fades out cleanly as Everything Atmosphere takes over!)
        val nonEvScrim = (1f - evArtW).coerceIn(0f, 1f)
        if (lp < 0.995f && nonEvScrim > 0.005f) {
            val wP = (1f - lp) * nonEvScrim
            val sTop = ColorMath.withAlpha(ColorMath.blend(baseTop, Color.BLACK, artClamped), lerp(0.32f, 0.15f, artClamped) * wP)
            val sClr = ColorMath.withAlpha(baseMid, 0.44f * (1f - artClamped) * wP)
            val sEdge = ColorMath.withAlpha(baseMid, lerp(0.64f, 0.40f, artClamped) * wP)
            val sLow = ColorMath.withAlpha(baseMid, lerp(0.84f, 0.66f, artClamped) * wP)
            val sBot = ColorMath.withAlpha(baseBot, lerp(0.92f, 0.82f, artClamped) * wP)
            paint.shader = LinearGradient(pL, pT, pL, rect.bottom, intArrayOf(sTop, sClr, sClr, sEdge, sLow, sBot), floatArrayOf(0f, 0.11f, 0.46f, 0.62f, 0.78f, 1f), Shader.TileMode.CLAMP)
            canvas.drawRect(rect, paint)
            paint.shader = null
        }
        if (lp > 0.005f && nonEvScrim > 0.005f) {
            val lW = lp * nonEvScrim
            val c0 = ColorMath.withAlpha(baseMid, 0.42f * (1f - artClamped) * lW)
            val c1 = ColorMath.withAlpha(baseMid, lerp(0.62f, 0.56f, artClamped) * lW)
            val c2 = ColorMath.withAlpha(baseBot, lerp(0.88f, 0.86f, artClamped) * lW)
            paint.shader = LinearGradient(pL, pT, rect.right, pT, intArrayOf(c0, c0, c1, c2), floatArrayOf(0f, 0.30f, 0.56f, 1f), Shader.TileMode.CLAMP)
            canvas.drawRect(rect, paint)
            paint.shader = null
        }
        // Everything (Nothing OS blurred + subtle 1px grain backdrop, dark or light):
        val fgInk = if (s.dark) Color.WHITE else s.onSurface
        if (evArtW > 0.01f) {
            paint.shader = null
            val fb = if (s.dark) frostDarkBmp else frostLightBmp
            val hasFrost = fb != null && !fb.isRecycled
            if (hasFrost) {
                drawCenterCrop(canvas, fb!!, rect, (evArtW * 255f).roundToInt().coerceIn(0, 255))
            }
            NothingAtmosphere.draw(
                canvas, pL, pT, rect.right, rect.bottom,
                strength = evArtW,
                fallbackGlow = (!hasFrost && (bgB == null || bgB.isRecycled)),
                hasFrostedBitmap = hasFrost,
                dark = s.dark,
            )
            paint.color = ColorMath.withAlpha(if (s.dark) Color.WHITE else Color.BLACK, (if (s.dark) 0.24f else 0.17f) * evArtW)
            val shortPhoneSide = min(phoneW, phoneH).coerceAtLeast(36f)
            val step = (shortPhoneSide / (360f / NothingDotField.STEP_DP)).coerceAtLeast(8f)
            val dr = (0.60f * u).coerceAtLeast(0.45f)
            var gy = pT + step * 0.5f
            while (gy < rect.bottom) {
                var gx = pL + step * 0.5f
                while (gx < rect.right) {
                    canvas.drawCircle(gx, gy, dr, paint)
                    gx += step
                }
                gy += step
            }
        }

        // Optional Wide Backdrop Audio Spectrum (upward vertical bars behind controls, orientation-invariant pitch/thickness)
        if (specVis > 0.01f) {
            val sbTop = rect.top + phoneH * lerp(0.48f, 0.42f, lp)
            val desiredBars = app.soniva.SpectrumParams.effectiveBarCount(phoneW, 210f * u, Prefs.spectrumDensity)
            specTargetCount = desiredBars
            if (desiredBars != specActiveCount) {
                val oldCount = specActiveCount
                specActiveCount = desiredBars
                app.soniva.SpectrumParams.resampleBands(specSmoothed, oldCount, specSmoothed, desiredBars, specScratch)
                app.soniva.SpectrumParams.resampleBands(specTrail1, oldCount, specTrail1, desiredBars, specScratch)
                app.soniva.SpectrumParams.resampleBands(specTrail2, oldCount, specTrail2, desiredBars, specScratch)
                app.soniva.SpectrumParams.resampleBands(specTrail3, oldCount, specTrail3, desiredBars, specScratch)
            }
            AudioSpectrumRenderer.drawUpwardBars(
                canvas = canvas,
                bands = specSmoothed,
                barCount = specActiveCount,
                left = pL,
                top = sbTop,
                right = rect.right,
                bottom = rect.bottom,
                scheme = s,
                artTheme = Prefs.playerArtTheme,
                ctrlTheme = Prefs.playerCtrlTheme,
                alphaScale = specVis,
                unitPx = u * 0.55f,
                paint = paint,
                tmpRect = tmpRect2,
                gapPct = Prefs.spectrumGap,
                heightPct = Prefs.spectrumHeight,
                opacityPct = Prefs.spectrumOpacity,
                motionBlur = Prefs.spectrumMotionBlur,
                trail1 = specTrail1,
                trail2 = specTrail2,
                trail3 = specTrail3,
            )
        }

        // 4) Continuous interpolated geometry for EVERY part across Portrait (lp=0) <-> Landscape (lp=1)!
        val sidePad = 14f * u
        val pTopBarY = pT + 18f * u
        val lTopBarY = pT + 10f * u
        val topBarY = lerp(pTopBarY, lTopBarY, lp)

        val statusA = 0.72f * (1f - lp)
        if (statusA > 0.02f) {
            paint.color = ColorMath.withAlpha(fgInk, statusA)
            tmpRect.set(pL + phoneW * 0.40f, pT + 6f * u, pL + phoneW * 0.60f, pT + 9f * u)
            canvas.drawRoundRect(tmpRect, 2f * u, 2f * u, paint)
        }
        drawSmallIcon(canvas, Ic.DOWN, pL + sidePad + 6f * u, topBarY + 5f * u, 11f * u, ColorMath.withAlpha(fgInk, 0.88f))
        textPaint.typeface = Fonts.weight(600, solid = false)
        textPaint.textSize = (7.2f * u).coerceAtLeast(4.5f)
        textPaint.color = ColorMath.withAlpha(fgInk, 0.82f)
        textPaint.textAlign = Paint.Align.CENTER
        canvas.drawText("再生中", rect.centerX(), topBarY + 7.5f * u, textPaint)
        drawSmallIcon(canvas, Ic.EQUALIZER, rect.right - sidePad - 19f * u, topBarY + 5f * u, 10.2f * u, ColorMath.withAlpha(fgInk, 0.88f))
        drawSmallIcon(canvas, Ic.MORE, rect.right - sidePad - 6f * u, topBarY + 5f * u, 11f * u, ColorMath.withAlpha(fgInk, 0.88f))

        val ctrlL = lerp(pL + sidePad, pL + phoneW * 0.515f, lp)
        val ctrlR = rect.right - sidePad
        val ctrlW = (ctrlR - ctrlL).coerceAtLeast(32f)

        val pTitleY = pT + phoneH * 0.575f
        val lTitleY = pT + phoneH * 0.17f
        val titleY = lerp(pTitleY, lTitleY, lp)
        val artistY = titleY + lerp(14.5f, 14f, lp) * u
        val chipY = artistY + lerp(11.5f, 11f, lp) * u
        val seekY = chipY + (lerp(23f, 24f, lp) + 3.2f * waveVis) * u
        val timeY = seekY + lerp(11.5f, 16.2f, waveVis) * u
        val ctrlY = timeY + lerp(25f, 24f, lp) * u
        val tabsY = rect.bottom - lerp(20f, 17f, lp) * u

        // 5) Crisp jacket morphing seamlessly 100% OPAQUE across Material (rounded) <-> Solid (full-bleed) <-> Lean (sharp square)
        val pArtTop = pTopBarY + 18f * u
        val pArtBot = pTitleY - 12f * u
        val pMatSide = min(phoneW - sidePad * 2f, (pArtBot - pArtTop).coerceAtLeast(24f))
        val pMatCX = rect.centerX()
        val pMatCY = (pArtTop + pArtBot) * 0.5f
        val pSolidSide = phoneW
        val pSolidCX = pL + phoneW * 0.50f
        val pSolidCY = pT + phoneH * 0.316f

        val lLeftW = (phoneW * 0.44f - sidePad).coerceAtLeast(24f)
        val lArtTop = lTopBarY + 14f * u
        val lArtBot = rect.bottom - 12f * u
        val lMatSide = min(lLeftW, (lArtBot - lArtTop).coerceAtLeast(24f))
        val lMatCX = pL + sidePad + lLeftW * 0.5f
        val lMatCY = (lArtTop + lArtBot) * 0.5f
        val lSolidSide = min(phoneH, phoneW * 0.52f)
        val lSolidL = (phoneW * 0.258f - lSolidSide * 0.5f).coerceIn(0f, (phoneW - lSolidSide).coerceAtLeast(0f))
        val lSolidT = (phoneH * 0.50f - lSolidSide * 0.5f).coerceIn(0f, (phoneH - lSolidSide).coerceAtLeast(0f))
        val lSolidCX = pL + lSolidL + lSolidSide * 0.5f
        val lSolidCY = pT + lSolidT + lSolidSide * 0.5f

        val matCX = lerp(pMatCX, lMatCX, lp)
        val matCY = lerp(pMatCY, lMatCY, lp)
        val solidCX = lerp(pSolidCX, lSolidCX, lp)
        val solidCY = lerp(pSolidCY, lSolidCY, lp)
        val sqCX = lerp(matCX, solidCX, artClamped)
        val sqCY = lerp(matCY, solidCY, artClamped)
        val matSide = lerp(pMatSide, lMatSide, lp)
        val solidSide = lerp(pSolidSide, lSolidSide, lp)
        val leanSide = matSide * 0.94f
        val evSide = matSide * 0.88f
        val side = (matSide * matArtW + solidSide * artClamped + leanSide * leanArtW + evSide * evArtW).coerceAtLeast(20f)
        val sqRad = 14f * u * matArtW + 7.4f * u * evArtW

        val sqAlpha = (1f - ((artClamped - 0.86f) / 0.14f).coerceIn(0f, 1f))
        if (sqAlpha > 0.01f) {

            if (artFxTarget == PlayerTheme.MATERIAL && artFxP < 0.98f) {
                val ringA = sin(artFxP * PI).toFloat() * 0.36f
                val ringR = side * lerp(0.52f, 0.84f, artFxP)
                paint.shader = RadialGradient(
                    sqCX, sqCY, ringR.coerceAtLeast(1f),
                    intArrayOf(ColorMath.withAlpha(s.primary, ringA), Color.TRANSPARENT),
                    floatArrayOf(0.45f, 1f),
                    Shader.TileMode.CLAMP,
                )
                canvas.drawCircle(sqCX, sqCY, ringR, paint)
                paint.shader = null
            }

            if (evArtW > 0.02f) {
                // Mirror NothingArtHaloView 1:1 (#0E0E0E dark / #FFFFFF light plinth + 1dp bezel + 4 corner brackets + red live LED + 5-dot bar)
                val fxPulse = if (artFxTarget == PlayerTheme.EVERYTHING && artFxP < 0.98f) sin(artFxP * PI).toFloat() else 0f
                val plPad = 7.6f * u
                val pbPad = 8.2f * u
                val plL = sqCX - side * 0.5f - plPad
                val plT = sqCY - side * 0.5f - plPad
                val plR = sqCX + side * 0.5f + plPad
                val plB = sqCY + side * 0.5f + pbPad
                val plRad = 9.0f * u
                tmpRect.set(plL, plT, plR, plB)
                paint.color = ColorMath.withAlpha(if (s.dark) 0xFF0E0E0E.toInt() else 0xFFFFFFFF.toInt(), 0.98f * evArtW)
                canvas.drawRoundRect(tmpRect, plRad, plRad, paint)

                // 4 precision corner registration brackets
                val bk = 3.8f * u; val bo = 2.6f * u
                val bL = plL - bo; val bT = plT - bo; val bR = plR + bo; val bB = plB + bo
                strokePaint.strokeCap = Paint.Cap.SQUARE
                strokePaint.strokeWidth = 0.85f * u
                val tkBase = if (s.dark) 0xFF4A4A4A.toInt() else 0xFF9A9A9A.toInt()
                strokePaint.color = ColorMath.withAlpha(ColorMath.blend(tkBase, fgInk, fxPulse * 0.85f), lerp(0.68f, 1f, fxPulse) * evArtW)
                canvas.drawLine(bL, bT + bk, bL, bT, strokePaint); canvas.drawLine(bL, bT, bL + bk, bT, strokePaint)
                canvas.drawLine(bR - bk, bT, bR, bT, strokePaint); canvas.drawLine(bR, bT, bR, bT + bk, strokePaint)
                canvas.drawLine(bL, bB - bk, bL, bB, strokePaint); canvas.drawLine(bL, bB, bL + bk, bB, strokePaint)
                canvas.drawLine(bR - bk, bB, bR, bB, strokePaint); canvas.drawLine(bR, bB - bk, bR, bB, strokePaint)

                // Top-left 2 micro-dots & top-right larger single solid Signal Red dot (#D71921) centered inward in corner pockets
                val leftDotY = plT + 5.8f * u
                paint.color = ColorMath.withAlpha(if (s.dark) 0xFF5A5A5A.toInt() else 0xFF9A9A9A.toInt(), evArtW)
                canvas.drawCircle(plL + 5.2f * u, leftDotY, 0.80f * u, paint)
                canvas.drawCircle(plL + 7.7f * u, leftDotY, 0.80f * u, paint)
                val ledX = plR - 6.0f * u
                val ledY = plT + 6.0f * u
                paint.color = ColorMath.withAlpha(if (playingAnim) Scheme.NOTHING_RED else if (s.dark) 0xFF333333.toInt() else 0xFFCFCFCF.toInt(), evArtW)
                canvas.drawCircle(ledX, ledY, 2.05f * u, paint)

                // Bottom 5-dot Glyph telemetry bar
                val botY = plB - pbPad * 0.45f
                val dPitch = 3.8f * u
                val lit = ((if (playingAnim) 0.86f else 0.26f) + fxPulse * 0.35f).coerceIn(0f, 1f)
                for (di in -2..2) {
                    val sc = if (abs(di) == 2) 0.45f else if (abs(di) == 1) 0.72f else 1f
                    paint.color = ColorMath.withAlpha(fgInk, lit * sc * evArtW)
                    canvas.drawCircle(sqCX + di * dPitch, botY, 0.78f * u, paint)
                }
            }

            tmpRect.set(sqCX - side * 0.5f, sqCY - side * 0.5f, sqCX + side * 0.5f, sqCY + side * 0.5f)
            val svSq = canvas.save()
            if (App.sdk >= 18 && sqRad > 0.5f) {
                sqClipPath.reset()
                sqClipPath.addRoundRect(tmpRect, sqRad, sqRad, Path.Direction.CW)
                try { canvas.clipPath(sqClipPath) } catch (_: Throwable) { }
            }
            val cb = coverBmp
            if (cb != null && !cb.isRecycled) drawCenterCrop(canvas, cb, tmpRect, (sqAlpha * 255f).roundToInt().coerceIn(0, 255), 0.50f)
            else drawSampleCover(canvas, tmpRect, s, diffused = false, alphaFrac = sqAlpha)
            canvas.restoreToCount(svSq)

            if (evArtW > 0.02f) {
                strokePaint.strokeWidth = 0.75f * u
                strokePaint.color = ColorMath.withAlpha(if (s.dark) 0xFF333333.toInt() else 0xFFD4D4D4.toInt(), 0.92f * evArtW)
                canvas.drawRoundRect(tmpRect, sqRad, sqRad, strokePaint)
            }
            if (artFxTarget == PlayerTheme.LEAN && artFxP < 0.98f) {
                strokePaint.strokeWidth = 1.1f * u
                strokePaint.color = ColorMath.withAlpha(fgInk, sin(artFxP * PI).toFloat() * 0.65f)
                canvas.drawRect(tmpRect, strokePaint)
            }
        }

        // 6) Title, Artist & Right Action Icons
        val maxTitleW = (ctrlW - 46f * u).coerceAtLeast(24f)
        textPaint.textAlign = Paint.Align.LEFT
        textPaint.typeface = Fonts.weight(if (leanCtrlW > 0.5f) 500 else 700, solid = false)
        textPaint.textSize = (13.2f * u).coerceAtLeast(8f)
        textPaint.color = s.onSurface
        val drawTitle = TextUtils.ellipsize(trackTitle, textPaint, maxTitleW, TextUtils.TruncateAt.END).toString()
        canvas.drawText(drawTitle, ctrlL, titleY + 11f * u, textPaint)

        textPaint.typeface = Fonts.weight(400, solid = false)
        textPaint.textSize = (8.8f * u).coerceAtLeast(6.5f)
        textPaint.color = s.onSurfaceVariant
        val drawArtist = TextUtils.ellipsize(trackArtist, textPaint, maxTitleW, TextUtils.TruncateAt.END).toString()
        canvas.drawText(drawArtist, ctrlL, artistY + 8.5f * u, textPaint)

        drawSmallIcon(canvas, Ic.FAV_O, ctrlR - 32f * u, titleY + 11f * u, 11.5f * u, ColorMath.withAlpha(fgInk, 0.85f))
        drawSmallIcon(canvas, Ic.PLAYLIST_ADD, ctrlR - 18f * u, titleY + 11f * u, 11.5f * u, ColorMath.withAlpha(fgInk, 0.85f))
        drawSmallIcon(canvas, Ic.SHARE, ctrlR - 5f * u, titleY + 11f * u, 10.5f * u, ColorMath.withAlpha(fgInk, 0.85f))

        // 7) 3-chip row (width-adaptive so chips never collide mid-transition!)
        val chipH = 12.5f * u
        val devW = min(55f * u, ctrlW * 0.37f)
        val srcW = min(33f * u, ctrlW * 0.23f)
        val bpmW = min(44f * u, ctrlW * 0.30f)
        val evModFill = if (s.dark) 0xFF0E0E0E.toInt() else 0xFFFFFFFF.toInt()
        val evModRing = if (s.dark) 0xFF333333.toInt() else 0xFFCFCFCF.toInt()
        paint.color = ColorMath.blend(ColorMath.withAlpha(fgInk, 0.12f), evModFill, evCtrlW)
        tmpRect.set(ctrlL, chipY, ctrlL + devW, chipY + chipH)
        canvas.drawRoundRect(tmpRect, chipH * 0.5f, chipH * 0.5f, paint)
        val srcL = ctrlL + devW + 4f * u
        val showMidSrc = srcL + srcW < ctrlR - bpmW - 3f * u
        if (showMidSrc) {
            tmpRect.set(srcL, chipY, srcL + srcW, chipY + chipH)
            canvas.drawRoundRect(tmpRect, chipH * 0.5f, chipH * 0.5f, paint)
        }
        tmpRect.set(ctrlR - bpmW, chipY, ctrlR, chipY + chipH)
        canvas.drawRoundRect(tmpRect, chipH * 0.5f, chipH * 0.5f, paint)

        val chipIcCol = ColorMath.blend(s.primary, s.onSurface, evCtrlW)
        textPaint.typeface = Fonts.weight(500, solid = false)
        textPaint.textSize = (6.2f * u).coerceAtLeast(5.2f)
        textPaint.color = ColorMath.withAlpha(s.onSurface, 0.90f)
        canvas.drawText(TextUtils.ellipsize("スピーカー", textPaint, (devW - 16f * u).coerceAtLeast(10f), TextUtils.TruncateAt.END).toString(), ctrlL + 13.5f * u, chipY + 8.6f * u, textPaint)
        if (showMidSrc) {
            drawSmallIcon(canvas, Ic.CIRCLE_PLAY, srcL + 6.0f * u, chipY + chipH * 0.5f, 6.8f * u, chipIcCol)
            canvas.drawText("YTM", srcL + 10.6f * u, chipY + 8.6f * u, textPaint)
        }
        canvas.drawText("128 BPM", ctrlR - bpmW + 9f * u, chipY + 8.6f * u, textPaint)
        drawSmallIcon(canvas, Ic.PHONE, ctrlL + 7.2f * u, chipY + chipH * 0.5f, 7.2f * u, chipIcCol)
        drawSmallIcon(canvas, Ic.DOUBLE_NOTE, ctrlR - bpmW + 5f * u, chipY + chipH * 0.5f, 6.8f * u, chipIcCol)

        // 8) Seekbar + Optional Theme-Adapted Loudness Waveform
        val prog = 0.44f
        val splitX = ctrlL + ctrlW * prog
        val activeCol = ColorMath.blend(s.primary, fgInk, (0.72f * solidCtrlW + 0.84f * leanCtrlW + 0.92f * evCtrlW).coerceIn(0f, 1f))
        val inactiveCol = ColorMath.withAlpha(fgInk, (0.18f * matCtrlW + 0.24f * solidCtrlW + 0.28f * leanCtrlW + 0.24f * evCtrlW).coerceIn(0.16f, 0.34f))

        val seekBandH = lerp(12f * u, 19.5f * u, waveVis)
        val bandTop = seekY - seekBandH * 0.5f
        val bandBot = seekY + seekBandH * 0.5f
        val baseCy = lerp(seekY, bandTop + seekBandH * waveCySpring.value.coerceIn(0.18f, 0.82f), waveVis)

        if (waveVis > 0.01f) {
            val peaks = Player.currentWaveform ?: sampleWavePeaks
            SeekWaveformRenderer.draw(
                canvas = canvas,
                paint = paint,
                rect = tmpRect,
                left = ctrlL,
                right = ctrlR,
                top = bandTop,
                bottom = bandBot,
                cy = baseCy,
                progress = prog,
                buffered = 0.72f,
                peaks = peaks,
                upWeight = waveUpSpring.value.coerceIn(0f, 1f),
                downWeight = waveDownSpring.value.coerceIn(0f, 1f),
                bothWeight = waveBothSpring.value.coerceIn(0f, 1f),
                vis = waveVis,
                matW = matCtrlW,
                solidW = solidCtrlW,
                leanW = leanCtrlW,
                activeColor = activeCol,
                inactiveColor = inactiveCol,
                unitPx = u * 0.54f,
                evW = evCtrlW,
            )
        }

        // Solid straight capsule seekbar
        if (solidCtrlW > 0.01f) {
            val barH = lerp(4.6f * u, 2.0f * u, waveVis)
            val barR = barH * 0.5f
            paint.color = ColorMath.withAlpha(inactiveCol, (Color.alpha(inactiveCol) / 255f) * solidCtrlW)
            tmpRect.set(ctrlL, baseCy - barR, ctrlR, baseCy + barR)
            canvas.drawRoundRect(tmpRect, barR, barR, paint)
            paint.color = ColorMath.withAlpha(activeCol, solidCtrlW)
            tmpRect.set(ctrlL, baseCy - barR, splitX, baseCy + barR)
            canvas.drawRoundRect(tmpRect, barR, barR, paint)
            if (ctrlFxTarget == PlayerTheme.SOLID && ctrlFxP < 0.98f) {
                val sheenX = lerp(ctrlL - 14f * u, ctrlR + 14f * u, ctrlFxP)
                val sheenA = sin(ctrlFxP * PI).toFloat() * 0.75f
                paint.shader = LinearGradient(
                    sheenX - 18f * u, baseCy, sheenX + 18f * u, baseCy,
                    intArrayOf(Color.TRANSPARENT, ColorMath.withAlpha(Color.WHITE, sheenA), Color.TRANSPARENT),
                    floatArrayOf(0f, 0.5f, 1f),
                    Shader.TileMode.CLAMP,
                )
                tmpRect.set(ctrlL, baseCy - barR, ctrlR, baseCy + barR)
                canvas.drawRoundRect(tmpRect, barR, barR, paint)
                paint.shader = null
            }
        }
        // Material wavy seekbar + vertical pill thumb
        if (matCtrlW > 0.01f) {
            val gap = 3f * u * (1f - 0.5f * waveVis)
            strokePaint.strokeCap = Paint.Cap.ROUND
            strokePaint.strokeWidth = lerp(3.2f * u, 1.8f * u, waveVis)
            strokePaint.color = ColorMath.withAlpha(inactiveCol, (Color.alpha(inactiveCol) / 255f) * matCtrlW)
            canvas.drawLine(splitX + gap, baseCy, ctrlR, baseCy, strokePaint)

            val wavePulse = if (ctrlFxTarget == PlayerTheme.MATERIAL && ctrlFxP < 0.98f) 1f + sin(ctrlFxP * PI).toFloat() * 0.85f else 1f
            wavePath.reset()
            val amp = (if (playingAnim) 2.2f else 0f) * u * matCtrlW * (1f - 0.85f * waveVis) * wavePulse
            val wl = 18f * u
            val endX = (splitX - gap).coerceAtLeast(ctrlL)
            if (amp > 0.12f) {
                var x = ctrlL
                var first = true
                while (x <= endX) {
                    val y = baseCy + sin(((x - ctrlL) / wl) * 2.0 * PI + wavePhase).toFloat() * amp
                    if (first) { wavePath.moveTo(x, y); first = false } else wavePath.lineTo(x, y)
                    x += 2f * u
                }
                strokePaint.color = ColorMath.withAlpha(activeCol, matCtrlW)
                canvas.drawPath(wavePath, strokePaint)
            } else {
                strokePaint.color = ColorMath.withAlpha(activeCol, matCtrlW)
                canvas.drawLine(ctrlL, baseCy, endX, baseCy, strokePaint)
            }

            paint.color = ColorMath.withAlpha(activeCol, matCtrlW)
            val thumbTop = lerp(baseCy - 7f * u, bandTop + 0.5f * u, waveVis)
            val thumbBot = lerp(baseCy + 7f * u, bandBot - 0.5f * u, waveVis)
            val tMid = (thumbTop + thumbBot) * 0.5f
            val tHalf = ((thumbBot - thumbTop) * 0.5f) * lerp(1f, 1.12f, (1f - ctrlFxP).coerceIn(0f, 1f))
            tmpRect.set(splitX - 1.8f * u, tMid - tHalf, splitX + 1.8f * u, tMid + tHalf)
            canvas.drawRoundRect(tmpRect, 1.8f * u, 1.8f * u, paint)
        }
        // Lean hairline horizontal baseline + equally thin tall vertical playhead line
        if (leanCtrlW > 0.01f) {
            val lw = 1.05f * u
            strokePaint.strokeCap = Paint.Cap.BUTT
            strokePaint.strokeWidth = lw
            strokePaint.color = ColorMath.withAlpha(inactiveCol, (Color.alpha(inactiveCol) / 255f) * leanCtrlW)
            canvas.drawLine(splitX, baseCy, ctrlR, baseCy, strokePaint)
            strokePaint.color = ColorMath.withAlpha(activeCol, leanCtrlW)
            canvas.drawLine(ctrlL, baseCy, splitX, baseCy, strokePaint)

            val cursorTop = lerp(baseCy - 8.2f * u, bandTop, waveVis)
            val cursorBot = lerp(baseCy + 8.2f * u, bandBot, waveVis)
            val cMid = (cursorTop + cursorBot) * 0.5f
            val cHalf = ((cursorBot - cursorTop) * 0.5f) * leanCtrlW
            paint.color = ColorMath.withAlpha(fgInk, 0.96f * leanCtrlW)
            tmpRect.set(splitX - lw * 0.5f, cMid - cHalf, splitX + lw * 0.5f, cMid + cHalf)
            canvas.drawRect(tmpRect, paint)
        }
        // Everything (Nothing OS) crisp thin track + crimson red playhead dot
        if (evCtrlW > 0.01f) {
            strokePaint.strokeCap = Paint.Cap.ROUND
            strokePaint.strokeWidth = 1.6f * u
            strokePaint.color = ColorMath.withAlpha(fgInk, 0.24f * evCtrlW)
            canvas.drawLine(splitX, baseCy, ctrlR, baseCy, strokePaint)
            strokePaint.color = ColorMath.withAlpha(fgInk, 0.96f * evCtrlW)
            canvas.drawLine(ctrlL, baseCy, splitX, baseCy, strokePaint)
            val dotPulse = if (ctrlFxTarget == PlayerTheme.EVERYTHING && ctrlFxP < 0.98f) 1f + sin(ctrlFxP * PI).toFloat() * 0.55f else 1f
            paint.color = ColorMath.withAlpha(Scheme.NOTHING_RED, evCtrlW)
            canvas.drawCircle(splitX, baseCy, 3.0f * u * evCtrlW * dotPulse, paint)
        }

        // Timestamps
        textPaint.typeface = Fonts.weight(400, solid = false)
        textPaint.textSize = (6.8f * u).coerceAtLeast(5.5f)
        textPaint.color = s.onSurfaceVariant
        textPaint.textAlign = Paint.Align.LEFT
        canvas.drawText("1:42", ctrlL, timeY, textPaint)
        textPaint.textAlign = Paint.Align.RIGHT
        canvas.drawText("3:28", ctrlR, timeY, textPaint)

        // 9) Transport Row (Material = tonal circles, Solid = bold borderless, Lean = thin stroke rings, Everything = Nothing Red Play + off-white/white Prev/Next!)
        val cx = (ctrlL + ctrlR) * 0.5f
        val ctrlFit = (ctrlW / (168f * u)).coerceIn(0.76f, 1f)
        val borderlessOrRingW = (solidCtrlW + leanCtrlW).coerceIn(0f, 1f)
        val pillBounce = if (ctrlFxTarget == PlayerTheme.MATERIAL || ctrlFxTarget == PlayerTheme.EVERYTHING) {
            (1f - borderlessOrRingW * 0.14f + sin(ctrlFxP * PI).toFloat() * 0.08f * (if (ctrlFxP < 0.98f) 1f else 0f)).coerceIn(0.84f, 1.14f)
        } else lerp(1f, 0.86f, borderlessOrRingW)
        val playD = 39f * u * ctrlFit * pillBounce
        val skipD = 30f * u * ctrlFit * lerp(1f, pillBounce, 0.8f)
        val skipOff = min(46f * u * ctrlFit, ctrlW * 0.27f)
        val prevCX = cx - skipOff
        val nextCX = cx + skipOff

        val fillCircleW = (matCtrlW + evCtrlW).coerceIn(0f, 1f)
        if (fillCircleW > 0.01f) {
            val evShare = (evCtrlW / fillCircleW).coerceIn(0f, 1f)
            val evSkipFill = if (s.dark) 0xFFEDEDED.toInt() else 0xFFFFFFFF.toInt()
            val skipFill = ColorMath.blend(s.secondaryContainer, evSkipFill, evShare)
            val playFill = ColorMath.blend(s.primary, Scheme.NOTHING_RED, evShare)
            paint.color = ColorMath.withAlpha(skipFill, fillCircleW)
            canvas.drawCircle(prevCX, ctrlY, skipD * 0.5f, paint)
            canvas.drawCircle(nextCX, ctrlY, skipD * 0.5f, paint)
            paint.color = ColorMath.withAlpha(playFill, fillCircleW)
            canvas.drawCircle(cx, ctrlY, playD * 0.5f, paint)
        }
        if (leanCtrlW > 0.01f) {
            val ringScale = if (ctrlFxTarget == PlayerTheme.LEAN && ctrlFxP < 0.98f) lerp(0.86f, 1f, ctrlFxP) else 1f
            strokePaint.strokeWidth = 1.15f * u
            strokePaint.color = ColorMath.withAlpha(fgInk, 0.86f * leanCtrlW)
            val playR = 17.5f * u * ctrlFit * ringScale
            val skipR = 13.5f * u * ctrlFit * ringScale
            canvas.drawCircle(cx, ctrlY, playR, strokePaint)
            canvas.drawCircle(prevCX, ctrlY, skipR, strokePaint)
            canvas.drawCircle(nextCX, ctrlY, skipR, strokePaint)
        }
        if (evCtrlW > 0.05f) {
            paint.color = ColorMath.withAlpha(if (s.dark) 0xFF141416.toInt() else 0xFFEAEAEF.toInt(), 0.92f * evCtrlW)
            canvas.drawCircle(ctrlL + 9f * u, ctrlY, 9.5f * u * ctrlFit, paint)
            canvas.drawCircle(ctrlR - 9f * u, ctrlY, 9.5f * u * ctrlFit, paint)
        }

        val skipIcBase = ColorMath.blend(s.onSecondaryContainer, fgInk, borderlessOrRingW)
        val skipIcCol = ColorMath.blend(skipIcBase, 0xFF0D0E10.toInt(), evCtrlW)
        val playIcCol = ColorMath.blend(ColorMath.blend(s.onPrimary, fgInk, borderlessOrRingW), Color.WHITE, evCtrlW)
        val sideIcCol = ColorMath.withAlpha(fgInk, 0.76f)
        val glyphPulse = if (ctrlFxTarget == PlayerTheme.SOLID && ctrlFxP < 0.98f) 1f + sin(ctrlFxP * PI).toFloat() * 0.06f else 1f
        val skipIcSz = (15f * matCtrlW + 18.5f * solidCtrlW + 14.5f * leanCtrlW + 14.5f * evCtrlW) * u * ctrlFit * glyphPulse
        val playIcSz = (20f * matCtrlW + 26f * solidCtrlW + 17.5f * leanCtrlW + 21f * evCtrlW) * u * ctrlFit * glyphPulse
        drawSmallIcon(canvas, Ic.SHUFFLE, ctrlL + 9f * u, ctrlY, 12f * u * ctrlFit, sideIcCol)
        drawSmallIcon(canvas, Ic.PREV, prevCX, ctrlY, skipIcSz, skipIcCol)
        drawSmallIcon(canvas, if (playingAnim) Ic.PAUSE else Ic.PLAY, cx, ctrlY, playIcSz, playIcCol)
        drawSmallIcon(canvas, Ic.NEXT, nextCX, ctrlY, skipIcSz, skipIcCol)
        drawSmallIcon(canvas, Ic.REPEAT, ctrlR - 9f * u, ctrlY, 12f * u * ctrlFit, sideIcCol)

        // 10) Bottom Drawer Tabs
        val tabGap = 5f * u
        val tabW = ((ctrlW - tabGap * 2f) / 3f).coerceAtLeast(18f)
        val tabH = 18.5f * u
        val tabIcons = arrayOf(Ic.QUEUE, Ic.LYRICS, Ic.EXPLORE)
        val tabNames = arrayOf("次に再生", "歌詞", "関連")
        textPaint.typeface = Fonts.weight(500, solid = false)
        textPaint.textSize = (6.3f * u * ctrlFit).coerceAtLeast(5.2f)
        textPaint.textAlign = Paint.Align.CENTER
        for (i in 0..2) {
            val tl = ctrlL + i * (tabW + tabGap)
            val tr = tl + tabW
            if (matCtrlW > 0.01f) {
                paint.color = ColorMath.withAlpha(fgInk, 0.14f * matCtrlW)
                tmpRect.set(tl, tabsY - tabH * 0.5f, tr, tabsY + tabH * 0.5f)
                canvas.drawRoundRect(tmpRect, tabH * 0.5f, tabH * 0.5f, paint)
            }
            if (evCtrlW > 0.01f) {
                tmpRect.set(tl, tabsY - tabH * 0.5f, tr, tabsY + tabH * 0.5f)
                paint.color = ColorMath.withAlpha(evModFill, 0.96f * evCtrlW)
                canvas.drawRoundRect(tmpRect, tabH * 0.5f, tabH * 0.5f, paint)
            }
            if (leanCtrlW > 0.01f) {
                paint.color = ColorMath.withAlpha(fgInk, 0.14f * leanCtrlW)
                tmpRect.set(tl, tabsY - tabH * 0.5f, tr, tabsY + tabH * 0.5f)
                canvas.drawRoundRect(tmpRect, tabH * 0.5f, tabH * 0.5f, paint)
            }
            val midX = (tl + tr) * 0.5f
            val icOff = min(13f * u, tabW * 0.28f)
            drawSmallIcon(canvas, tabIcons[i], midX - icOff, tabsY, 8.2f * u * ctrlFit, ColorMath.withAlpha(fgInk, 0.88f))
            textPaint.color = ColorMath.withAlpha(fgInk, 0.88f)
            canvas.drawText(tabNames[i], midX + icOff * 0.45f, tabsY + 2.4f * u, textPaint)
        }
    }

    private fun drawSmallIcon(canvas: Canvas, pathData: String, cx: Float, cy: Float, sizePx: Float, color: Int) {
        val sz = sizePx.roundToInt().coerceAtLeast(6)
        val d = IconDrawable(pathData, color, sz)
        val half = sz / 2
        d.setBounds(cx.roundToInt() - half, cy.roundToInt() - half, cx.roundToInt() + half, cy.roundToInt() + half)
        d.draw(canvas)
    }

    companion object {
        private const val BLUR_RADIUS = 5
        private const val BLUR_PASSES = 3
        private const val BLUR_PAD_PX = 18
    }
}
