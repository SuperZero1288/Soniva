package app.soniva.screens

import app.soniva.ui.bgd
import app.soniva.ui.fadeVisible

import android.annotation.SuppressLint
import android.annotation.TargetApi
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.graphics.RenderEffect
import android.graphics.Shader
import android.graphics.Typeface
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.SystemClock
import android.text.SpannableString
import android.text.Spanned
import android.text.TextUtils
import android.text.style.RelativeSizeSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import app.soniva.App
import app.soniva.AppTheme
import app.soniva.MainActivity
import app.soniva.PlayerTheme
import app.soniva.Prefs
import app.soniva.ServicePolicy
import app.soniva.model.Song
import app.soniva.model.TrackSource
import app.soniva.net.LrcParser
import app.soniva.net.LyricLine
import app.soniva.net.LyricWord
import app.soniva.net.LyricsResult
import app.soniva.net.SoundCloud
import app.soniva.net.YTM
import app.soniva.player.AudioSpectrumView
import app.soniva.player.DseeMode
import app.soniva.player.EqPresets
import app.soniva.player.LocalMusic
import app.soniva.player.PState
import app.soniva.player.Player
import app.soniva.player.PlayerListener
import app.soniva.player.Repeat
import app.soniva.player.WaveformMath
import app.soniva.ui.ArtView
import app.soniva.ui.Blur
import app.soniva.ui.SolidBleed
import app.soniva.ui.ColorMath
import app.soniva.ui.Fonts
import app.soniva.ui.GlassLayout
import app.soniva.ui.IconBtn
import app.soniva.ui.IconDrawable
import app.soniva.ui.IconStyle
import app.soniva.ui.Ic
import app.soniva.ui.Insets
import app.soniva.ui.LoadingIndicator
import app.soniva.ui.MATCH
import app.soniva.ui.Motion
import app.soniva.ui.NothingAtmosphere
import app.soniva.ui.NothingDotField
import app.soniva.ui.Press
import app.soniva.ui.Rows
import app.soniva.ui.Scheme
import app.soniva.ui.Shape
import app.soniva.ui.Spring
import app.soniva.ui.SpringSpec
import app.soniva.ui.SubeanaTypography
import app.soniva.ui.Theme
import app.soniva.ui.Ticker
import app.soniva.ui.Type
import app.soniva.ui.WRAP
import app.soniva.ui.WavySeek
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
import app.soniva.ui.type
import app.soniva.ui.vbox
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Unified Mini Player (expandP = 0) <-> Full Now Playing (expandP = 1).
 * The exact same shell, artwork, title, artist, seekbar, prev, play, and next views morph continuously
 * in size, position, typography, and colour. Full-only extras (top bar, timestamps, like, share,
 * shuffle, repeat, bottom drawer tabs) remain completely absent when collapsed.
 */
/** Pure-Kotlin lyrics typography, landscape sizing & tab retention policy (unit-tested on JVM). */
object LyricsStyleMath {
    fun fontScale(level: Int): Float = when (level.coerceIn(0, 3)) {
        0 -> 0.84f
        2 -> 1.16f
        3 -> 1.32f
        else -> 1.00f
    }

    fun landscapeScale(landscape: Boolean): Float = if (landscape) 0.84f else 1.00f

    fun horizontalPaddingDp(landscape: Boolean): Int = if (landscape) 10 else 24

    fun topCenterPaddingPx(viewportH: Int, density: Float, landscape: Boolean): Int {
        if (viewportH <= 0) return 0
        val frac = if (landscape) 0.22f else 0.34f
        val minPx = ((if (landscape) 8f else 16f) * density + 0.5f).toInt()
        return (viewportH * frac).roundToInt().coerceAtLeast(minPx)
    }

    fun activeSp(compact: Boolean, level: Int, landscape: Boolean = false): Float =
        (if (compact) 22.5f else 25.5f) * fontScale(level) * landscapeScale(landscape)

    fun plainSp(compact: Boolean, level: Int, landscape: Boolean = false): Float =
        (if (compact) 20.0f else 22.0f) * fontScale(level) * landscapeScale(landscape)

    /** Keeps the Lyrics tab visible while the user is viewing it or while lyrics are still resolving for the active track. */
    fun shouldKeepLyricsTabVisible(
        lyricsTabOpen: Boolean,
        hasLyrics: Boolean,
        lyricsResolved: Boolean,
        hasSong: Boolean,
    ): Boolean = lyricsTabOpen || hasLyrics || (!lyricsResolved && hasSong)
}

/** Pure-Kotlin bottom-to-top landscape controls legibility scrim strength while Lyrics / Queue / Related is open (unit-tested on JVM). */
object LandscapeControlsScrimMath {
    fun scrimAlpha(landFrac: Float, drawerFrac: Float): Float {
        val lf = landFrac.coerceIn(0f, 1f)
        val df = drawerFrac.coerceIn(0f, 1f)
        val raw = lf * df
        return raw * raw * (3f - 2f * raw)
    }
}

/** Pure-Kotlin jacket swipe pose helper: Material uses expressive shrink+tilt+fade+slide; all other sliding themes slide horizontally only (unit-tested on JVM). */
object JacketSwipeMath {
    data class Pose(val tx: Float, val rot: Float, val alpha: Float)

    fun downScale(isMaterial: Boolean): Float = if (isMaterial) 0.92f else 1f

    fun flingOutScale(isMaterial: Boolean): Float = if (isMaterial) 0.88f else 1f

    fun dragPose(dx: Float, viewWidth: Float, isMaterial: Boolean): Pose {
        val w = viewWidth.coerceAtLeast(1f)
        return if (isMaterial) {
            Pose(
                tx = dx * 0.85f,
                rot = dx / 48f,
                alpha = 1f - min(0.45f, abs(dx) / (w * 1.1f)),
            )
        } else {
            Pose(tx = dx * 0.92f, rot = 0f, alpha = 1f)
        }
    }

    fun incomingStartTx(dir: Int, viewWidth: Float, isMaterial: Boolean): Float =
        if (isMaterial) -dir * viewWidth * 0.65f else -dir * viewWidth
}

/** Pure-Kotlin Cover-Display full-bleed swipe-to-skip physics & visual cue math (unit-tested on JVM). */
object CoverSwipeMath {
    const val COMMIT_DIST_FRAC = 0.22f
    const val COMMIT_VEL_PX = 1150f
    const val MIN_SCALE = 0.90f
    const val MAX_CORNER_DP = 24f

    data class Pose(
        val tx: Float,
        val pull: Float,
        val scale: Float,
        val alpha: Float,
        val cornerDp: Float,
        val cueProgress: Float,
        val committed: Boolean,
    )

    fun cornerDpForPull(pull: Float): Float =
        (pull.coerceIn(0f, 1f) * 1.45f).coerceIn(0f, 1f) * MAX_CORNER_DP

    fun dragPose(dx: Float, viewWidth: Float): Pose {
        val w = viewWidth.coerceAtLeast(1f)
        val absDx = abs(dx)
        val raw = absDx / (w * COMMIT_DIST_FRAC)
        val pull = (absDx / (w * 0.55f)).coerceIn(0f, 1f)
        return Pose(
            tx = dx * 0.46f,
            pull = pull,
            scale = 1f + (MIN_SCALE - 1f) * pull,
            alpha = 1f - 0.54f * pull,
            cornerDp = cornerDpForPull(pull),
            cueProgress = raw.coerceIn(0f, 1f),
            committed = raw >= 1f,
        )
    }

    fun shouldCommit(dx: Float, vx: Float, viewWidth: Float): Boolean {
        val w = viewWidth.coerceAtLeast(1f)
        return abs(dx) >= w * COMMIT_DIST_FRAC || (abs(vx) >= COMMIT_VEL_PX && abs(dx) >= w * 0.08f && dx * vx > 0f)
    }

    fun flingOutTx(dir: Int, viewWidth: Float): Float = dir * viewWidth.coerceAtLeast(1f) * 0.62f

    fun incomingStartTx(dir: Int, viewWidth: Float): Float = -dir * viewWidth.coerceAtLeast(1f) * 0.34f
}

/** Pure-Kotlin edge zone and target-position calculator for jacket double-tap seek (unit-tested on JVM). */
object ArtSeekEdge {
    const val EDGE_FRACTION = 0.35f
    const val DOUBLE_TAP_MS = 320L
    const val COMBO_WINDOW_MS = 750L
    const val MIN_STEP_SEC = 1
    const val MAX_STEP_SEC = 60
    const val DEFAULT_STEP_SEC = 5
    const val STEP_MS = DEFAULT_STEP_SEC * 1_000L

    fun clampStepSec(sec: Int): Int = sec.coerceIn(MIN_STEP_SEC, MAX_STEP_SEC)
    fun adjustStepSec(current: Int, delta: Int): Int = clampStepSec(current + delta)
    fun stepMs(sec: Int): Long = clampStepSec(sec) * 1_000L

    /** Returns -1 for left edge, +1 for right edge, 0 for center dead-zone. */
    fun edgeZone(relX: Float): Int = when {
        relX < EDGE_FRACTION -> -1
        relX > 1f - EDGE_FRACTION -> 1
        else -> 0
    }

    fun computeTarget(posMs: Long, durMs: Long, dir: Int, stepMs: Long = STEP_MS): Long {
        val raw = posMs + dir * stepMs
        return if (durMs > 0L) raw.coerceIn(0L, durMs) else raw.coerceAtLeast(0L)
    }
}

/** Pure-Kotlin offset wrapper and hit-testing math for finger-draggable looping marquee text (unit-tested on JVM). */
object TitleScrollMath {
    const val RESUME_DELAY_MS = 3_500L

    data class TextSegment(val startX: Float, val endX: Float, val index: Int)

    fun wrapOffset(offset: Float, loopSpan: Float): Float {
        if (loopSpan <= 0f) return 0f
        var v = offset % loopSpan
        if (v < 0f) v += loopSpan
        return v
    }

    /**
     * Maps a view-local tap [touchX] onto content-space X in `[0, textW]`, tracking live marquee [offset]
     * across both wrapped copies and rejecting taps inside the blank loop gap (`-1f`).
     */
    fun resolveContentX(
        touchX: Float,
        viewW: Float,
        textW: Float,
        offset: Float,
        loopSpan: Float,
        canScroll: Boolean,
        centerWhenFits: Boolean = false,
        edgeSlopPx: Float = 0f,
    ): Float {
        if (textW <= 0f || viewW <= 0f || touchX < -edgeSlopPx || touchX > viewW + edgeSlopPx) return -1f
        if (!canScroll) {
            val drawX = if (centerWhenFits) ((viewW - textW) * 0.5f).coerceAtLeast(0f) else 0f
            val local = touchX - drawX
            return if (local in -edgeSlopPx..(textW + edgeSlopPx)) local.coerceIn(0f, textW) else -1f
        }
        val wrapped = wrapOffset(offset, loopSpan)
        val local1 = touchX + wrapped
        if (local1 in -edgeSlopPx..(textW + edgeSlopPx)) return local1.coerceIn(0f, textW)
        val local2 = local1 - loopSpan
        if (local2 in -edgeSlopPx..(textW + edgeSlopPx)) return local2.coerceIn(0f, textW)
        return -1f
    }

    /** Returns the segment index containing [contentX] (or nearest within [tolerancePx]), or `-1` if none. */
    fun hitSegmentIndex(contentX: Float, segments: List<TextSegment>, tolerancePx: Float = 0f): Int {
        if (contentX < 0f || segments.isEmpty()) return -1
        for (seg in segments) {
            if (contentX >= seg.startX && contentX <= seg.endX) return seg.index
        }
        var bestIdx = -1
        var bestDist = Float.MAX_VALUE
        for (seg in segments) {
            val d = when {
                contentX < seg.startX -> seg.startX - contentX
                contentX > seg.endX -> contentX - seg.endX
                else -> 0f
            }
            if (d <= tolerancePx && d < bestDist) {
                bestDist = d
                bestIdx = seg.index
            }
        }
        return bestIdx
    }
}

/** Pure-Kotlin dual-jacket crossfade geometry & per-jacket BPM chip formatter (unit-tested on JVM). */
object CrossfadeStageMath {
    data class Stage(
        val dualSide: Float,
        val leftCX: Float,
        val rightCX: Float,
        val artCY: Float,
        val chipTop: Float,
        val labelTop: Float,
    )

    /** Formats a single-jacket BPM pill ("175 BPM"), or "" when BPM is unknown. */
    fun formatBpmChip(bpm: Float?): String = when {
        bpm != null && bpm.isFinite() && bpm > 0f -> "${bpm.roundToInt()} BPM"
        else -> ""
    }

    /** Computes dual-jacket horizontal/vertical anchors + top floating BPM chips + bottom labels inside the art stage. */
    fun computeStage(
        stageCX: Float,
        stageTop: Float,
        stageBot: Float,
        stageW: Float,
        dualGap: Float,
        topChipReserve: Float,
        labelReserve: Float,
        minSide: Float,
    ): Stage {
        val availW = ((stageW - dualGap) * 0.5f).coerceAtLeast(minSide)
        val availH = (stageBot - stageTop - topChipReserve - labelReserve).coerceAtLeast(minSide)
        val dualSide = min(availW, availH).coerceAtLeast(minSide)
        val totalH = topChipReserve + dualSide + labelReserve
        val blockTop = stageTop + ((stageBot - stageTop - totalH) * 0.5f).coerceAtLeast(0f)
        val dualArtTop = blockTop + topChipReserve
        return Stage(
            dualSide = dualSide,
            leftCX = stageCX - dualGap * 0.5f - dualSide * 0.5f,
            rightCX = stageCX + dualGap * 0.5f + dualSide * 0.5f,
            artCY = dualArtTop + dualSide * 0.5f,
            chipTop = blockTop,
            labelTop = dualArtTop + dualSide,
        )
    }

    /** Returns true once crossfade progress reaches the crisp spring handoff threshold for the incoming title. */
    fun shouldTriggerTitleHandoff(xfProg: Float): Boolean = xfProg >= 0.80f
}

/**
 * Pure-Kotlin Solid <-> Material dual-jacket morph schedule during Setlist MIX transitions (unit-tested on JVM):
 * - Entry (`xfActive == true`, `xfVis: 0 -> 1`): outgoing Track A morphs smoothly from full-bleed Solid (`0dp` corners,
 *   4-edge optical feather) into the left Material `Shape.L` card while incoming Track B enters directly as the right
 *   Material `Shape.L` card (`incomingArtSolidWeight = 0f`), deferring Track B's full-bleed staging until hidden.
 * - Exit (`xfActive == false`, `xfVis: 1 -> 0`): outgoing Track A exits left as a Material `Shape.L` card while incoming
 *   Track B expands smoothly from the right Material `Shape.L` card into Track B's pre-composed full-bleed Solid artwork.
 */
object SolidMixMorphMath {
    data class Pose(
        val effSolidExpandP: Float,
        val backdropSolidWeight: Float,
        val incomingArtSolidWeight: Float,
        val incomingCardScale: Float,
        val outgoingStartSide: Float,
        val outgoingRadiusDp: Float,
        val outgoingFeatherWeight: Float,
        val shouldFlushDeferredBleed: Boolean,
    )

    fun compute(
        expandP: Float,
        xfVis: Float,
        xfActive: Boolean,
        xfProg: Float,
        solidArtP: Float,
        portDrawerP: Float,
        isCoverCompact: Boolean,
        matArtSide: Float,
        solidFullSide: Float,
        dualSide: Float,
    ): Pose {
        val p = expandP.coerceIn(0f, 1f)
        val xv = xfVis.coerceIn(0f, 1f)
        val solidMode = if (isCoverCompact) 0f else (solidArtP * (1f - portDrawerP)).coerceIn(0f, 1f)
        val effSolidP = (p * (1f - xv)).coerceIn(0f, 1f)
        val backdropW = solidMode * (1f - xv)
        val incomingSolidW = if (xfActive && xv > 0.001f) 0f else backdropW
        val incomingScale = if (xfActive) {
            (0.88f + 0.12f * xv) * (0.94f + 0.09f * xfProg.coerceIn(0f, 1f))
        } else 1f
        val outStartSide = matArtSide + (solidFullSide - matArtSide) * solidMode
        val outStartRad = Shape.XL * (1f - solidMode)
        val outRad = if (xfActive) (outStartRad + (Shape.L - outStartRad) * xv) else Shape.L
        val outFeatherW = if (xfActive) solidMode * (1f - xv) else 0f
        val flushDeferred = !xfActive || xv >= 0.88f || solidMode <= 0.01f
        return Pose(
            effSolidExpandP = effSolidP,
            backdropSolidWeight = backdropW,
            incomingArtSolidWeight = incomingSolidW,
            incomingCardScale = incomingScale,
            outgoingStartSide = outStartSide.coerceAtLeast(dualSide * 0.5f),
            outgoingRadiusDp = outRad,
            outgoingFeatherWeight = outFeatherW,
            shouldFlushDeferredBleed = flushDeferred,
        )
    }
}

/** Pure-Kotlin vertical counter drum, text-only dim, and pause-style shrink math for BPM chip & popup (unit-tested on JVM). */
object BpmCounterMath {
    class ColReel(
        val chars: CharArray,
        val fromPrefixLen: Int,
        val toPrefixLen: Int,
    )

    private fun buildDigitWheel(c0: Char, c1: Char, dir: Int, higherChangedIn: Boolean): Pair<CharArray, Boolean> {
        var higherChanged = higherChangedIn
        if (c0 == c1 && !higherChanged) return charArrayOf(c0) to false
        if (!c0.isDigit() || !c1.isDigit()) {
            if (c0 != c1) higherChanged = true
            return (if (c0 == c1) charArrayOf(c0) else charArrayOf(c0, c1)) to higherChanged
        }
        val d0 = c0 - '0'
        val d1 = c1 - '0'
        val rawSteps = if (dir > 0) (d1 - d0 + 10) % 10 else (d0 - d1 + 10) % 10
        if (rawSteps > 0) higherChanged = true
        val chars = when {
            rawSteps in 1..5 -> CharArray(rawSteps + 1) { k ->
                '0' + ((d0 + dir * k) % 10 + 10) % 10
            }
            rawSteps > 5 -> {
                val stops = 5
                CharArray(stops + 1) { k ->
                    val off = when (k) {
                        0 -> 0
                        stops -> rawSteps
                        stops - 1 -> rawSteps - 1
                        else -> ((k.toFloat() / (stops - 1)) * (rawSteps - 1)).roundToInt().coerceIn(1, rawSteps - 2)
                    }
                    '0' + ((d0 + dir * off) % 10 + 10) % 10
                }
            }
            else -> {
                val offsets = intArrayOf(0, 3, 6, 9, 10)
                CharArray(offsets.size) { k ->
                    '0' + ((d0 + dir * offsets[k]) % 10 + 10) % 10
                }
            }
        }
        return chars to higherChanged
    }

    /** Builds vertical counter drum columns supporting both integer ("158" -> "180") and decimal ("178.5" -> "200") BPM strings. */
    fun buildStringReels(fromText: String, toText: String, increasing: Boolean): List<ColReel> {
        val fClean = fromText.trim().ifEmpty { "0" }
        val tClean = toText.trim().ifEmpty { "0" }
        if (fClean == tClean) {
            return List(tClean.length) { i -> ColReel(charArrayOf(tClean[i]), i, i) }
        }
        val fDot = fClean.indexOf('.')
        val tDot = tClean.indexOf('.')
        val fInt = if (fDot >= 0) fClean.substring(0, fDot) else fClean
        val fFrac = if (fDot >= 0) fClean.substring(fDot) else ""
        val tInt = if (tDot >= 0) tClean.substring(0, tDot) else tClean
        val tFrac = if (tDot >= 0) tClean.substring(tDot) else ""
        val intCols = maxOf(fInt.length, tInt.length)
        val fracCols = maxOf(fFrac.length, tFrac.length)
        val fIntOff = intCols - fInt.length
        val tIntOff = intCols - tInt.length
        val dir = if (increasing) 1 else -1
        var higherChanged = false
        val out = ArrayList<ColReel>(intCols + fracCols)
        for (col in 0 until intCols) {
            val fIdx = col - fIntOff
            val tIdx = col - tIntOff
            val c0 = if (fIdx >= 0) fInt[fIdx] else ' '
            val c1 = if (tIdx >= 0) tInt[tIdx] else ' '
            val (chars, hc) = buildDigitWheel(c0, c1, dir, higherChanged)
            higherChanged = hc
            out.add(ColReel(chars, if (fIdx <= 0) 0 else fIdx, if (tIdx <= 0) 0 else tIdx))
        }
        for (fCol in 0 until fracCols) {
            val c0 = if (fCol < fFrac.length) fFrac[fCol] else ' '
            val c1 = if (fCol < tFrac.length) tFrac[fCol] else ' '
            val chars = if (c0 == '.' && c1 == '.') {
                charArrayOf('.')
            } else {
                val (ch, hc) = buildDigitWheel(c0, c1, dir, higherChanged)
                higherChanged = hc
                ch
            }
            val fromPrefix = if (fCol < fFrac.length) fInt.length + fCol else fClean.length
            val toPrefix = if (fCol < tFrac.length) tInt.length + fCol else tClean.length
            out.add(ColReel(chars, fromPrefix, toPrefix))
        }
        return out
    }

    /** Builds vertical counter wheel stops for each right-aligned digit column from [fromBpm] to [toBpm]. */
    fun buildReels(fromBpm: Int, toBpm: Int): List<CharArray> {
        val fSafe = fromBpm.coerceAtLeast(1)
        val tSafe = toBpm.coerceAtLeast(1)
        return buildStringReels(fSafe.toString(), tSafe.toString(), tSafe >= fSafe).map { it.chars }
    }

    /** Pause-jacket-style shrink scale (`1.0f` at rest -> `0.915f` while rolling). */
    fun chipRollScale(dimP: Float): Float = 1f - 0.085f * dimP.coerceIn(0f, 1f)

    /** Physical-margin-matched popup card shrink (`1.0f` -> `0.978f` ~3.4dp inward while hero text shrinks to `0.915f`). */
    fun popupCardRollScale(dimP: Float): Float = 1f - 0.022f * dimP.coerceIn(0f, 1f)

    const val DEFAULT_ROLL_WINDOW_MS = 480L
    const val MIN_ROLL_WINDOW_MS = 75L

    /**
     * Predicts the available animation time budget (ms) before the next BPM change so consecutive BPM updates
     * automatically shorten their settle window to avoid colliding, combining future [TimingPoints] lookahead
     * with real-time measured inter-change cadence.
     */
    fun predictiveWindowMs(nextTimelineDeltaMs: Long?, measuredGapMs: Long): Long {
        var win = DEFAULT_ROLL_WINDOW_MS
        if (nextTimelineDeltaMs != null && nextTimelineDeltaMs in 1L..620L) {
            win = minOf(win, (nextTimelineDeltaMs * 80L) / 100L)
        }
        if (measuredGapMs in 1L..620L) {
            win = minOf(win, (measuredGapMs * 80L) / 100L)
        }
        return win.coerceIn(MIN_ROLL_WINDOW_MS, DEFAULT_ROLL_WINDOW_MS)
    }

    /** Critically-damped spring tuned to settle ~98% within [windowMs] (monotonically stiffer as consecutive changes speed up). */
    fun predictiveRollSpec(windowMs: Long): SpringSpec {
        val wSec = windowMs.coerceIn(MIN_ROLL_WINDOW_MS, DEFAULT_ROLL_WINDOW_MS) / 1000f
        val omega = 4.25f / wSec
        val stiffness = (omega * omega).coerceIn(110f, 2600f)
        val damping = if (windowMs < 350L) 0.99f else 0.96f
        return SpringSpec(stiffness, damping)
    }

    fun predictiveDimInSpec(windowMs: Long): SpringSpec {
        val mult = (DEFAULT_ROLL_WINDOW_MS.toFloat() / windowMs.coerceIn(MIN_ROLL_WINDOW_MS, DEFAULT_ROLL_WINDOW_MS)).coerceIn(1f, 4.5f)
        return SpringSpec((280f * mult).coerceAtMost(1450f), 0.98f)
    }

    fun predictiveDimOutSpec(windowMs: Long): SpringSpec {
        val mult = (DEFAULT_ROLL_WINDOW_MS.toFloat() / windowMs.coerceIn(MIN_ROLL_WINDOW_MS, DEFAULT_ROLL_WINDOW_MS)).coerceIn(1f, 4.0f)
        return SpringSpec((180f * mult).coerceAtMost(1150f), 0.98f)
    }

    /** Softens pause-shrink & dim peak amplitude slightly during ultra-fast (<240ms) consecutive BPM bursts to prevent visual pumping. */
    fun predictiveDimPeak(windowMs: Long): Float =
        ((windowMs.coerceIn(MIN_ROLL_WINDOW_MS, DEFAULT_ROLL_WINDOW_MS) - 40f) / 220f).coerceIn(0.45f, 1.0f)

    data class OdoColumn(
        val primary: Char,
        val next: Char,
        val frac: Float,
        val widthWeight: Float,
        val powerUnits: Float,
        val alphaWeight: Float = 1f,
    )

    private fun smoothstep(edge0: Float, edge1: Float, x: Float): Float {
        val t = ((x - edge0) / (edge1 - edge0).coerceAtLeast(0.0001f)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    /**
     * Smoothly morphs odometer columns between the chip's integer BPM ([chipBpm]) and the popup's 1-decimal BPM ([popupBpm]):
     * - At [decReveal] = 0 (chip): displays pure integer matching the chip pill (e.g. "176"), with zero decimal width/alpha.
     * - Across 0..1: integer units smoothly roll between rounded chip integer (176) and tenths-floor integer (175) while
     *   "." and the tenths digit smoothly expand horizontally & fade in (e.g. "175.6"), remaining C1-continuous even during
     *   active dynamic BPM changes!
     */
    fun sampleMorphOdometerColumns(chipBpm: Float, popupBpm: Float, decReveal: Float): List<OdoColumn> {
        val dr = decReveal.coerceIn(0f, 1f)
        val uChip = chipBpm.coerceIn(1f, 999.9f)
        if (dr <= 0.001f) return sampleOdometerColumns(uChip, showTenths = false)
        val uPop = popupBpm.coerceIn(1f, 999.9f)
        val pFloor = kotlin.math.floor(uPop.toDouble()).toFloat()
        val pFrac = (uPop - pFloor).coerceIn(0f, 1f)
        // In tenths space, the integer carry occurs smoothly over [x.9 .. x+1.0]
        val uIntAtPopup = pFloor + ((pFrac - 0.9f) / 0.1f).coerceIn(0f, 1f)
        val blendedInt = lerp(uChip, uIntAtPopup, dr).coerceIn(1f, 999.99f)
        val intCols = sampleOdometerColumns(blendedInt, showTenths = false)
        val out = ArrayList<OdoColumn>(intCols.size + 2)
        out.addAll(intCols)
        out.add(OdoColumn('.', '.', 0f, widthWeight = dr, powerUnits = 0f, alphaWeight = dr))
        val uTenths = uPop * 10f
        val qt = kotlin.math.floor(uTenths.toDouble()).toInt().coerceAtLeast(0)
        val ft = (uTenths - qt).coerceIn(0f, 1f)
        out.add(OdoColumn('0' + (qt % 10), '0' + ((qt + 1) % 10), ft, widthWeight = dr, powerUnits = 1f, alphaWeight = dr))
        return out
    }

    /** Reveal weight for fractional tenths across chip <-> popup morph progress [morphP]. */
    fun decimalRevealWeight(morphP: Float, showTenthsWeight: Float): Float =
        smoothstep(0.16f, 0.78f, morphP.coerceIn(0f, 1f)) * showTenthsWeight.coerceIn(0f, 1f)

    /**
     * Pure continuous mechanical-odometer column sampler:
     * Evaluates exact primary/next digits and vertical scroll fraction directly from continuous [displayBpm],
     * guaranteeing C0/C1 continuity across arbitrary mid-roll retargets, overlaps, carries (159.9 -> 160.0),
     * digit-count transitions (99.0 -> 100.0), and mid-flight direction reversals without resetting velocity.
     */
    fun sampleOdometerColumns(displayBpm: Float, showTenths: Boolean = false): List<OdoColumn> {
        val clamped = displayBpm.coerceIn(1f, 999.9f)
        if (!showTenths) {
            val u = clamped
            val powers = when {
                u >= 999.001f -> intArrayOf(1000, 100, 10, 1)
                u >= 99.001f -> intArrayOf(100, 10, 1)
                u >= 9.001f -> intArrayOf(10, 1)
                else -> intArrayOf(1)
            }
            val out = ArrayList<OdoColumn>(powers.size)
            for (p in powers) {
                val pf = p.toFloat()
                val q = kotlin.math.floor((u / pf).toDouble()).toInt().coerceAtLeast(0)
                val rem = (u - q * pf).coerceIn(0f, pf)
                val frac = if (p == 1) rem.coerceIn(0f, 1f) else (rem - (pf - 1f)).coerceIn(0f, 1f)
                val c0 = if (q == 0 && p > 1) ' ' else ('0' + (q % 10))
                val qNext = q + 1
                val c1 = if (qNext == 0 && p > 1) ' ' else ('0' + (qNext % 10))
                val wWeight = if (c0 == ' ' && c1 != ' ') frac else 1f
                out.add(OdoColumn(c0, c1, frac, wWeight, pf))
            }
            return out
        } else {
            val u = clamped * 10f // tenths space
            val intPowers = when {
                u >= 9999.001f -> intArrayOf(10000, 1000, 100, 10)
                u >= 999.001f -> intArrayOf(1000, 100, 10)
                u >= 99.001f -> intArrayOf(100, 10)
                else -> intArrayOf(10)
            }
            val out = ArrayList<OdoColumn>(intPowers.size + 2)
            for (p in intPowers) {
                val pf = p.toFloat()
                val q = kotlin.math.floor((u / pf).toDouble()).toInt().coerceAtLeast(0)
                val rem = (u - q * pf).coerceIn(0f, pf)
                val frac = (rem - (pf - 1f)).coerceIn(0f, 1f)
                val c0 = if (q == 0 && p > 10) ' ' else ('0' + (q % 10))
                val qNext = q + 1
                val c1 = if (qNext == 0 && p > 10) ' ' else ('0' + (qNext % 10))
                val wWeight = if (c0 == ' ' && c1 != ' ') frac else 1f
                out.add(OdoColumn(c0, c1, frac, wWeight, pf))
            }
            out.add(OdoColumn('.', '.', 0f, 1f, 0f))
            val qt = kotlin.math.floor(u.toDouble()).toInt().coerceAtLeast(0)
            val ft = (u - qt).coerceIn(0f, 1f)
            out.add(OdoColumn('0' + (qt % 10), '0' + ((qt + 1) % 10), ft, 1f, 1f))
            return out
        }
    }

    /** Measures total rendered horizontal advance of [cols] for [paint], smoothly expanding leading carry digits. */
    fun measureOdometerWidth(paint: Paint, cols: List<OdoColumn>, charBuf: CharArray): Float {
        var total = 0f
        charBuf[0] = '0'
        val zeroW = paint.measureText(charBuf, 0, 1)
        for (i in cols.indices) {
            val c = cols[i]
            val ch = if (c.primary != ' ') c.primary else c.next
            val cw = if (ch == '.') {
                charBuf[0] = '.'
                paint.measureText(charBuf, 0, 1)
            } else if (ch in '0'..'9') {
                charBuf[0] = ch
                val mw = paint.measureText(charBuf, 0, 1)
                if (c.frac > 0.001f && c.next in '0'..'9') {
                    charBuf[0] = c.next
                    lerp(mw, paint.measureText(charBuf, 0, 1), c.frac)
                } else mw
            } else zeroW
            total += cw * c.widthWeight
        }
        return total
    }

    /** Draws velocity-continuous odometer columns onto [canvas] and returns the total X advance. */
    fun drawContinuousOdometer(
        canvas: Canvas,
        paint: Paint,
        cols: List<OdoColumn>,
        speedUnitsPerSec: Float,
        leftX: Float,
        baseY: Float,
        rowStep: Float,
        glyphCenterOffset: Float,
        charBuf: CharArray,
    ): Float {
        val baseAlpha = (paint.color ushr 24) and 0xFF
        var curX = leftX

        fun drawDrumChar(ch: Char, x: Float, offsetRows: Float, alphaScale: Float = 1f) {
            if (ch == ' ' || alphaScale <= 0.005f) return
            val absU = abs(offsetRows)
            if (absU >= 1.12f) return
            val aFrac = (1f - absU / 1.06f).coerceIn(0f, 1f)
            val smoothA = aFrac * aFrac * (3f - 2f * aFrac) * alphaScale
            val clampedU = absU.coerceAtMost(1f)
            val drumScaleY = (1f - 0.22f * clampedU * clampedU).coerceIn(0.74f, 1f)
            val y = baseY + offsetRows * rowStep
            val pivY = y + glyphCenterOffset
            paint.alpha = (baseAlpha * smoothA).roundToInt().coerceIn(0, 255)
            val sc = canvas.save()
            canvas.scale(1f, drumScaleY, x, pivY)
            charBuf[0] = ch
            canvas.drawText(charBuf, 0, 1, x, y, paint)
            canvas.restoreToCount(sc)
        }

        for (i in cols.indices) {
            val c = cols[i]
            val colA = c.alphaWeight.coerceIn(0f, 1f)
            if (c.primary == '.' && c.next == '.') {
                charBuf[0] = '.'
                val dotW = paint.measureText(charBuf, 0, 1)
                if (colA > 0.005f) {
                    val dotSlide = (1f - colA) * 0.28f
                    paint.alpha = (baseAlpha * colA).roundToInt().coerceIn(0, 255)
                    canvas.drawText(charBuf, 0, 1, curX, baseY + dotSlide * rowStep, paint)
                }
                curX += dotW * c.widthWeight
                continue
            }
            val colSpeed = if (c.powerUnits > 0f) abs(speedUnitsPerSec) / c.powerUnits else 0f
            val motionSoft = ((colSpeed - 42f) / 95f).coerceIn(0f, 0.28f)
            val mainA = (1f - motionSoft) * colA
            val emergeSlide = (1f - colA) * 0.30f
            val w0 = if (c.primary != ' ') { charBuf[0] = c.primary; paint.measureText(charBuf, 0, 1) } else 0f
            val w1 = if (c.next != ' ') { charBuf[0] = c.next; paint.measureText(charBuf, 0, 1) } else w0
            val adv = (if (c.primary == ' ') w1 else lerp(w0, w1, c.frac)) * c.widthWeight
            val drawX = curX - (1f - c.widthWeight) * w1 * 0.35f
            if (c.frac <= 0.001f) {
                drawDrumChar(c.primary, drawX, emergeSlide, mainA)
            } else {
                drawDrumChar(c.primary, drawX, -c.frac + emergeSlide, mainA)
                drawDrumChar(c.next, drawX, 1f - c.frac + emergeSlide, mainA)
            }
            if (motionSoft > 0.02f && c.primary in '0'..'9') {
                val twin = '0' + (((c.primary - '0') + 5) % 10)
                drawDrumChar(twin, drawX, 0.5f - c.frac + emergeSlide, motionSoft * 0.85f * colA)
            }
            curX += adv
        }
        paint.alpha = baseAlpha
        return curX - leftX
    }

    /** Dims ONLY the BPM text color during counter rotation (chip & popup backgrounds stay completely undarkened). */
    fun dimTextColor(baseColor: Int, darkSurface: Boolean, dimP: Float): Int {
        val p = dimP.coerceIn(0f, 1f)
        if (p <= 0.001f) return baseColor
        return if (darkSurface) {
            val a = (baseColor ushr 24) and 0xFF
            val darkened = ColorMath.blend(baseColor or (0xFF shl 24), 0xFF000000.toInt(), 0.48f * p)
            (darkened and 0x00FFFFFF) or (a shl 24)
        } else {
            val origA = ((baseColor ushr 24) and 0xFF) / 255f
            ColorMath.withAlpha(baseColor, origA * (1f - 0.46f * p))
        }
    }

    /** Draws spinning cylindrical counter drum columns onto [canvas] for both the 12sp BPM chip and 54sp BPM popup hero. */
    fun drawDrumCounter(
        canvas: Canvas,
        paint: Paint,
        fromStr: String,
        toStr: String,
        reels: List<ColReel>,
        rollDir: Int,
        rollP: Float,
        leftX: Float,
        baseY: Float,
        rowStep: Float,
        glyphCenterOffset: Float,
        charBuf: CharArray,
    ) {
        val cols = reels.size
        val tc = rollP.coerceIn(0f, 1f)
        val baseAlpha = (paint.color ushr 24) and 0xFF

        fun drawDrumChar(ch: Char, x: Float, offsetRows: Float) {
            if (ch == ' ') return
            val absU = abs(offsetRows)
            if (absU >= 1.14f) return
            val aFrac = (1f - absU / 1.08f).coerceIn(0f, 1f)
            val smoothA = aFrac * aFrac * (3f - 2f * aFrac)
            val clampedU = absU.coerceAtMost(1f)
            val drumScaleY = (1f - 0.22f * clampedU * clampedU).coerceIn(0.74f, 1f)
            val y = baseY + offsetRows * rowStep
            val pivY = y + glyphCenterOffset
            paint.alpha = (baseAlpha * smoothA).roundToInt().coerceIn(0, 255)
            val sc = canvas.save()
            canvas.scale(1f, drumScaleY, x, pivY)
            charBuf[0] = ch
            canvas.drawText(charBuf, 0, 1, x, y, paint)
            canvas.restoreToCount(sc)
        }

        for (col in 0 until cols) {
            val r = reels[col]
            val startX = leftX + if (r.fromPrefixLen <= 0) 0f else paint.measureText(fromStr, 0, r.fromPrefixLen.coerceAtMost(fromStr.length))
            val endX = leftX + if (r.toPrefixLen <= 0) 0f else paint.measureText(toStr, 0, r.toPrefixLen.coerceAtMost(toStr.length))
            val drawX = lerp(startX, endX, tc)
            val chars = r.chars
            if (chars.size <= 1) {
                if (chars.isNotEmpty() && chars[0] != ' ') {
                    paint.alpha = baseAlpha
                    charBuf[0] = chars[0]
                    canvas.drawText(charBuf, 0, 1, drawX, baseY, paint)
                }
            } else {
                val lag = (0.045f * (cols - 1 - col)).coerceAtMost(0.12f)
                val colP = if (rollP <= 1f) ((rollP - lag) / (1f - lag)).coerceAtLeast(0f) else rollP
                val lastIdx = chars.size - 1
                val idxF = colP * lastIdx
                if (idxF > lastIdx) {
                    val over = (idxF - lastIdx).coerceAtMost(0.16f)
                    drawDrumChar(chars[lastIdx], drawX, -rollDir * over)
                } else {
                    val i0 = idxF.toInt().coerceIn(0, lastIdx - 1)
                    val frac = idxF - i0
                    drawDrumChar(chars[i0], drawX, -rollDir * frac)
                    if (frac > 0.001f) {
                        drawDrumChar(chars[i0 + 1], drawX, rollDir * (1f - frac))
                    }
                }
            }
        }
        paint.alpha = baseAlpha
    }
}

/** Pure-Kotlin background color resolver ensuring Now Playing chip popups preserve the tapped chip's semi-transparency or opacity (unit-tested on JVM). */
object ChipPopupColorMath {
    /** True when the tapped chip is semi-transparent (Material with Blur ON, Solid, or Lean). */
    fun isTranslucentChip(chipBgColor: Int): Boolean = ((chipBgColor ushr 24) and 0xFF) < 250

    /**
     * Resolves the expanded popup card's background color:
     * - When [blurEnabled] is false: ALWAYS resolves to a 100% opaque solid single color (alpha = 255) composited cleanly over [underChipSurface].
     * - When [blurEnabled] is true:
     *   - Opaque chips keep their base RGB (frosted blur backdrop handles glass depth underneath when active).
     *   - Semi-transparent chips resolve to a genuinely semi-transparent frosted tint (alpha ~0.56 dark / ~0.62 light)
     *     whose premultiplied composite over [underChipSurface] equals the exact on-screen RGB of the chip!
     */
    fun resolvePopupBgColor(
        chipBgColor: Int,
        underChipSurface: Int,
        darkSurface: Boolean = true,
        blurEnabled: Boolean = true,
    ): Int {
        val aByte = (chipBgColor ushr 24) and 0xFF
        val baseOpaque = underChipSurface or (0xFF shl 24)
        val chipOpaque = chipBgColor or (0xFF shl 24)
        if (!blurEnabled) {
            if (aByte >= 250) return chipOpaque
            val chipA = (aByte / 255f).coerceIn(0f, 1f)
            return ColorMath.blend(baseOpaque, chipOpaque, chipA) or (0xFF shl 24)
        }
        if (aByte >= 250) return chipBgColor
        val chipA = aByte / 255f
        val minPopupA = if (darkSurface) 0.56f else 0.62f
        val popupA = maxOf(chipA, minPopupA).coerceIn(0.10f, 0.88f)
        val mix = (chipA / popupA).coerceIn(0f, 1f)
        val rgb = ColorMath.blend(baseOpaque, chipOpaque, mix) and 0x00FFFFFF
        val outAByte = (popupA * 255f).roundToInt().coerceIn(1, 249)
        return rgb or (outAByte shl 24)
    }

    /** Premultiplied-alpha interpolation from exact chip fill (t=0) to popup fill (t=1) with zero mid-morph alpha dip. */
    fun interpolateMorphBgColor(startColor: Int, endColor: Int, t: Float): Int {
        val tc = t.coerceIn(0f, 1f)
        if (tc <= 0.001f) return startColor
        if (tc >= 0.999f) return endColor
        val a0 = ((startColor ushr 24) and 0xFF) / 255f
        val a1 = ((endColor ushr 24) and 0xFF) / 255f
        val a = lerp(a0, a1, tc)
        if (a <= 0.002f) return 0
        val r0 = ((startColor ushr 16) and 0xFF) * a0
        val g0 = ((startColor ushr 8) and 0xFF) * a0
        val b0 = (startColor and 0xFF) * a0
        val r1 = ((endColor ushr 16) and 0xFF) * a1
        val g1 = ((endColor ushr 8) and 0xFF) * a1
        val b1 = (endColor and 0xFF) * a1
        val r = (lerp(r0, r1, tc) / a).roundToInt().coerceIn(0, 255)
        val g = (lerp(g0, g1, tc) / a).roundToInt().coerceIn(0, 255)
        val b = (lerp(b0, b1, tc) / a).roundToInt().coerceIn(0, 255)
        val aOut = (a * 255f).roundToInt().coerceIn(0, 255)
        return (aOut shl 24) or (r shl 16) or (g shl 8) or b
    }
}

/**
 * Pure-Kotlin Portrait Now Playing controls layout solver guaranteeing the entire controls stack
 * (Title/Artist/Actions, Chips, Seekbar/Waveform, Timestamps, Transport buttons, and Bottom Tab Strip)
 * fits strictly within the bottom half of the screen (titleTop >= (screenH + 1) / 2), even on compact
 * screens like Xperia Z5 Compact (720x1280 with 48dp navigation bar) (unit-tested on JVM).
 */
object PortraitControlsLayoutMath {
    data class Metrics(
        val titleTop: Int,
        val titleBlockH: Int,
        val titleRowH: Int,
        val artistTopOffset: Int,
        val artistBottomOffset: Int,
        val chipTop: Int,
        val chipH: Int,
        val seekTop: Int,
        val seekH: Int,
        val timeTop: Int,
        val timeH: Int,
        val ctrlTop: Int,
        val playSize: Int,
        val skipSize: Int,
        val sideBtnSize: Int,
        val actBtnSize: Int,
        val tabSpaceH: Int,
        val collapsedDrawerH: Int,
        val handleZoneH: Int,
        val artGapAboveTitle: Int,
        val fontScale: Float,
    )

    fun compute(
        screenH: Int,
        insetBottom: Int,
        density: Float,
        ctrlScale: Float,
        compact: Boolean,
        waveformEnabled: Boolean,
    ): Metrics {
        val d = density.coerceAtLeast(0.5f)
        fun px(dpVal: Float): Int = (dpVal * d + 0.5f).toInt()
        fun csPx(baseDp: Int): Int = ((baseDp * ctrlScale).toInt() * d + 0.5f).toInt()

        val halfFloor = (screenH + 1) / 2

        val natBotPad = px(8f)
        val natTabSpace = px(54f)
        val natGapCtrlTab = px(if (compact) 10f else 14f)
        val natPlay = csPx(74)
        val natSkip = csPx(54)
        val natSide = csPx(42)
        val natAct = csPx(40)
        val natGapTimeCtrl = px(if (compact) 6f else 10f)
        val natTimeH = px(18f)
        val natSeekH = px(if (waveformEnabled) 48f else 40f)
        val natGapChipSeek = px(if (compact) 4f else 8f)
        val natChipH = px(28f)
        val natGapTitleChip = px(if (compact) 6f else 10f)
        val natTitleBlockH = px(58f)

        val natBotY = screenH - insetBottom - natBotPad
        val natSpan = natTitleBlockH + natGapTitleChip + natChipH + natGapChipSeek + natSeekH +
            natTimeH + natGapTimeCtrl + natPlay + natGapCtrlTab + natTabSpace
        val natTitleTop = natBotY - natSpan

        if (natTitleTop >= halfFloor) {
            val ctrlTop = natBotY - natTabSpace - natGapCtrlTab - natPlay
            val timeTop = ctrlTop - natGapTimeCtrl - natTimeH
            val seekTop = timeTop - natSeekH
            val chipTop = seekTop - natGapChipSeek - natChipH
            return Metrics(
                titleTop = natTitleTop,
                titleBlockH = natTitleBlockH,
                titleRowH = px(32f),
                artistTopOffset = px(34f),
                artistBottomOffset = px(56f),
                chipTop = chipTop,
                chipH = natChipH,
                seekTop = seekTop,
                seekH = natSeekH,
                timeTop = timeTop,
                timeH = natTimeH,
                ctrlTop = ctrlTop,
                playSize = natPlay,
                skipSize = natSkip,
                sideBtnSize = natSide,
                actBtnSize = natAct,
                tabSpaceH = natTabSpace,
                collapsedDrawerH = px(78f) + insetBottom,
                handleZoneH = px(32f),
                artGapAboveTitle = px(if (compact) 10f else 18f),
                fontScale = 1f,
            )
        }

        // Stage 1: Tighten vertical whitespace & drawer handle padding first so buttons stay generously sized
        val tightBotPad = px(4f)
        val tightTabSpace = px(44f)
        val tightGapCtrlTab = px(5f)
        val tightGapTimeCtrl = px(3f)
        val tightGapChipSeek = px(2f)
        val tightGapTitleChip = px(4f)
        val tightSeekH = px(if (waveformEnabled) 42f else 35f)
        val tightChipH = px(26f)
        val tightTimeH = px(16f)
        val tightTitleBlockH = px(52f)

        val natOnlyBotY = natBotY
        val tightBotY = screenH - insetBottom - tightBotPad
        val availTight = (tightBotY - halfFloor).coerceAtLeast(px(140f))
        val tightSpan = tightTitleBlockH + tightGapTitleChip + tightChipH + tightGapChipSeek + tightSeekH +
            tightTimeH + tightGapTimeCtrl + natPlay + tightGapCtrlTab + tightTabSpace

        if (tightSpan <= availTight) {
            val needSave = (halfFloor - natTitleTop).toFloat()
            val maxSave = ((natSpan + natBotPad) - (tightSpan + tightBotPad)).coerceAtLeast(1).toFloat()
            val t = (needSave / maxSave).coerceIn(0f, 1f)
            fun mixI(a: Int, b: Int): Int = (a + (b - a) * t + 0.5f).toInt()
            val botY = natOnlyBotY + ((tightBotY - natOnlyBotY) * t + 0.5f).toInt()
            val tabSpace = mixI(natTabSpace, tightTabSpace)
            val gCtrlTab = mixI(natGapCtrlTab, tightGapCtrlTab)
            val gTimeCtrl = mixI(natGapTimeCtrl, tightGapTimeCtrl)
            val gChipSeek = mixI(natGapChipSeek, tightGapChipSeek)
            val gTitleChip = mixI(natGapTitleChip, tightGapTitleChip)
            val seekH = mixI(natSeekH, tightSeekH)
            val chipH = mixI(natChipH, tightChipH)
            val timeH = mixI(natTimeH, tightTimeH)
            val titleBlockH = mixI(natTitleBlockH, tightTitleBlockH)

            val ctrlTop = botY - tabSpace - gCtrlTab - natPlay
            val timeTop = ctrlTop - gTimeCtrl - timeH
            val seekTop = timeTop - seekH
            val chipTop = seekTop - gChipSeek - chipH
            val titleTop = maxOf(halfFloor, chipTop - gTitleChip - titleBlockH)
            val tScale = (titleBlockH.toFloat() / natTitleBlockH.coerceAtLeast(1)).coerceIn(0.84f, 1f)
            return Metrics(
                titleTop = titleTop,
                titleBlockH = titleBlockH,
                titleRowH = (px(32f) * tScale).roundToInt().coerceAtLeast(px(22f)),
                artistTopOffset = (px(34f) * tScale).roundToInt().coerceAtLeast(px(22f)),
                artistBottomOffset = (px(56f) * tScale).roundToInt().coerceAtLeast(px(38f)),
                chipTop = chipTop,
                chipH = chipH,
                seekTop = seekTop,
                seekH = seekH,
                timeTop = timeTop,
                timeH = timeH,
                ctrlTop = ctrlTop,
                playSize = natPlay,
                skipSize = natSkip,
                sideBtnSize = natSide,
                actBtnSize = natAct,
                tabSpaceH = tabSpace,
                collapsedDrawerH = mixI(px(78f), px(58f)) + insetBottom,
                handleZoneH = mixI(px(32f), px(14f)),
                artGapAboveTitle = mixI(px(if (compact) 10f else 18f), px(10f)),
                fontScale = lerp(1f, 0.92f, t),
            )
        }

        // Stage 2: Proportional component scaling for compact vertical budgets (e.g. Xperia Z5C 640dp with 48dp nav bar)
        val vScale = (availTight.toFloat() / tightSpan.toFloat()).coerceIn(0.45f, 1f)
        fun sc(v: Int, minDp: Float): Int = (v * vScale).toInt().coerceAtLeast(px(minDp))
        val playSz = sc(natPlay, 44f)
        val skipSz = sc(natSkip, 34f)
        val sideSz = sc(natSide, 28f)
        val actSz = sc(natAct, 28f)
        val tabSpace = (tightTabSpace * vScale).toInt().coerceAtLeast(px(32f))
        val gCtrlTab = (tightGapCtrlTab * vScale).toInt().coerceAtLeast(px(2f))
        val gTimeCtrl = (tightGapTimeCtrl * vScale).toInt().coerceAtLeast(px(1f))
        val gChipSeek = (tightGapChipSeek * vScale).toInt().coerceAtLeast(px(1f))
        val gTitleChip = (tightGapTitleChip * vScale).toInt().coerceAtLeast(px(2f))
        val timeH = sc(tightTimeH, 12f)
        val seekH = sc(tightSeekH, if (waveformEnabled) 28f else 24f)
        val chipH = sc(tightChipH, 22f)
        val titleBlockH = sc(tightTitleBlockH, 36f)

        // Anchor from halfFloor downward when needed so titleTop >= halfFloor is strictly guaranteed!
        val totalScaled = titleBlockH + gTitleChip + chipH + gChipSeek + seekH + timeH + gTimeCtrl + playSz + gCtrlTab + tabSpace
        val titleTop = maxOf(halfFloor, tightBotY - totalScaled)
        val chipTop = titleTop + titleBlockH + gTitleChip
        val seekTop = chipTop + chipH + gChipSeek
        val timeTop = seekTop + seekH
        val ctrlTop = timeTop + timeH + gTimeCtrl
        val rowRatio = (titleBlockH.toFloat() / natTitleBlockH.coerceAtLeast(1)).coerceIn(0.64f, 1f)
        val drawerContentH = (tabSpace + px(12f) * vScale).roundToInt().coerceIn(px(44f), px(74f))
        val handleH = (drawerContentH - px(42f)).coerceIn(px(8f), px(24f))
        return Metrics(
            titleTop = titleTop,
            titleBlockH = titleBlockH,
            titleRowH = (px(32f) * rowRatio).roundToInt().coerceAtLeast(px(18f)),
            artistTopOffset = (px(33f) * rowRatio).roundToInt().coerceAtLeast(px(18f)),
            artistBottomOffset = titleBlockH.coerceAtLeast(px(34f)),
            chipTop = chipTop,
            chipH = chipH,
            seekTop = seekTop,
            seekH = seekH,
            timeTop = timeTop,
            timeH = timeH,
            ctrlTop = ctrlTop,
            playSize = playSz,
            skipSize = skipSz,
            sideBtnSize = sideSz,
            actBtnSize = actSz,
            tabSpaceH = tabSpace,
            collapsedDrawerH = drawerContentH + insetBottom,
            handleZoneH = handleH,
            artGapAboveTitle = (px(10f) * vScale).roundToInt().coerceAtLeast(px(6f)),
            fontScale = lerp(0.80f, 0.92f, ((vScale - 0.65f) / 0.35f).coerceIn(0f, 1f)),
        )
    }
}

/**
 * Pure-Kotlin Landscape Now Playing controls layout solver (unit-tested on JVM):
 *  - State 1 (Closed): confines 100% of the controls column + bottom-right tab strip strictly within the RIGHT HALF
 *    of the screen (`rightL >= (screenW + 1) / 2`) while keeping artwork strictly in the LEFT HALF (`leftR <= screenW / 2`),
 *    and compresses/scales vertically so controls never overflow into the top bar or bottom tab strip.
 *  - State 2 (Tab Open): confines the compact controls under the jacket strictly within the BOTTOM-LEFT QUADRANT
 *    (`loColR <= screenW / 2` AND `loTitleTop >= (screenH + 1) / 2`).
 */
object LandscapeControlsLayoutMath {
    data class Metrics(
        val safeL: Int,
        val safeR: Int,
        val topY: Int,
        val topBarH: Int,
        val contentTop: Int,
        val botBound: Int,
        val leftL: Int,
        val leftR: Int,
        val leftW: Int,
        val rightL: Int,
        val rightR: Int,
        val rightW: Int,
        val tabBarH: Int,
        val tabChipH: Int,
        // State 1 (Closed right-half controls)
        val titleTop: Int,
        val titleBlockH: Int,
        val titleRowH: Int,
        val artistTopOffset: Int,
        val artistBottomOffset: Int,
        val chipTop: Int,
        val chipH: Int,
        val seekTop: Int,
        val seekH: Int,
        val timeTop: Int,
        val timeH: Int,
        val ctrlTop: Int,
        val playSize: Int,
        val skipSize: Int,
        val sideBtnSize: Int,
        val actBtnSize: Int,
        // State 2 (Drawer-open bottom-left compact controls)
        val loColL: Int,
        val loColR: Int,
        val loColW: Int,
        val loArtTop: Int,
        val loTitleTop: Int,
        val loTitleBlockH: Int,
        val loTitleRowH: Int,
        val loArtistTopOffset: Int,
        val loArtistBottomOffset: Int,
        val loSeekTop: Int,
        val loSeekH: Int,
        val loTimeTop: Int,
        val loTimeH: Int,
        val loCtrlTop: Int,
        val loPlaySize: Int,
        val loSkipSize: Int,
        val loSideBtnSize: Int,
        val loActBtnSize: Int,
        val loChipTop: Int,
        val loChipH: Int,
    )

    fun compute(
        screenW: Int,
        screenH: Int,
        insetLeft: Int,
        insetTop: Int,
        insetRight: Int,
        insetBottom: Int,
        density: Float,
        ctrlScale: Float,
        waveformEnabled: Boolean,
    ): Metrics {
        val d = density.coerceAtLeast(0.5f)
        fun px(dpVal: Float): Int = (dpVal * d + 0.5f).toInt()
        fun csPx(baseDp: Int): Int = ((baseDp * ctrlScale).toInt() * d + 0.5f).toInt()

        val halfX = (screenW + 1) / 2
        val halfY = (screenH + 1) / 2
        val midGap = px(20f)
        val safeL = insetLeft + px(18f)
        val rawSafeR = screenW - insetRight - px(18f)
        val leftL = safeL
        val leftR = (screenW / 2 - midGap / 2).coerceAtLeast(leftL + px(100f))
        val leftW = (leftR - leftL).coerceAtLeast(px(100f))

        // Hard right-half boundary: controls column ALWAYS starts at >= (screenW + 1) / 2
        val rightL = maxOf(halfX, halfX + midGap / 4)
        val rightR = maxOf(rawSafeR, rightL + px(160f))
        val rightW = (rightR - rightL).coerceAtLeast(px(160f))

        val topY = insetTop + px(4f)
        val topBarH = px(36f)
        val contentTop = topY + topBarH + px(4f)
        val botBound = (screenH - insetBottom - px(6f)).coerceAtLeast(contentTop + px(120f))

        val basePlay = csPx(74)
        val baseSkip = csPx(54)
        val baseSide = csPx(42)
        val baseAct = csPx(40)

        // State 1 (Closed right-half controls)
        val rawAvailH = (botBound - contentTop).coerceAtLeast(px(120f))
        val lUltraTight = rawAvailH < px(210f)
        val lTight = rawAvailH < px(285f)
        val tabBarH = px(when {
            lUltraTight -> 38f
            lTight -> 44f
            else -> 48f
        })
        val tabChipH = px(when {
            lUltraTight -> 32f
            else -> 38f
        })
        val tabGap = px(if (lUltraTight) 2f else 4f)
        val ctrlBot = (botBound - tabBarH - tabGap).coerceAtLeast(contentTop + px(64f))
        val availRightH = (ctrlBot - contentTop).coerceAtLeast(px(64f))

        val baseCScale = if (lTight) 0.72f else 0.80f
        val baseAScale = if (lTight) 0.82f else 0.88f
        val natPlay = (basePlay * baseCScale).roundToInt()
        val natSkip = (baseSkip * baseCScale).roundToInt()
        val natSide = (baseSide * baseCScale).roundToInt()
        val natAct = (baseAct * baseAScale).roundToInt()
        val natTimeH = px(16f)
        val natSeekH = px(if (lTight) (if (waveformEnabled) 34f else 30f) else (if (waveformEnabled) 40f else 34f))
        val natChipH = px(26f)
        val natTitleH = px(if (lTight) 46f else 50f)
        val g1 = px(if (lTight) 4f else 6f)
        val g2 = px(if (lTight) 4f else 6f)
        val g3 = px(if (lTight) 2f else 4f)
        val g4 = px(if (lTight) 4f else 6f)
        val natStack = natTitleH + g1 + natChipH + g2 + natSeekH + g3 + natTimeH + g4 + natPlay

        val vScale = if (natStack <= availRightH) 1f else (availRightH.toFloat() / natStack.toFloat()).coerceIn(0.40f, 1f)
        fun sc1(v: Int, minDp: Float): Int = if (vScale >= 0.999f) v else (v * vScale).toInt().coerceAtLeast(px(minDp))
        var lPlay = sc1(natPlay, 30f)
        var lSkip = sc1(natSkip, 24f)
        var lSide = sc1(natSide, 20f)
        var lAct = sc1(natAct, 20f)
        var lTimeH = sc1(natTimeH, 11f)
        var lSeekH = sc1(natSeekH, if (waveformEnabled) 18f else 16f)
        var lChipH = sc1(natChipH, 18f)
        var lTitleH = sc1(natTitleH, 26f)
        var sg1 = (g1 * vScale).toInt().coerceAtLeast(if (vScale < 0.7f) 0 else px(1f))
        var sg2 = (g2 * vScale).toInt().coerceAtLeast(if (vScale < 0.7f) 0 else px(1f))
        var sg3 = (g3 * vScale).toInt().coerceAtLeast(0)
        var sg4 = (g4 * vScale).toInt().coerceAtLeast(if (vScale < 0.7f) 0 else px(1f))
        var stackH = lTitleH + sg1 + lChipH + sg2 + lSeekH + sg3 + lTimeH + sg4 + lPlay
        if (stackH > availRightH && stackH > 0) {
            val fit = availRightH.toFloat() / stackH.toFloat()
            lPlay = (lPlay * fit).toInt().coerceAtLeast(1)
            lSkip = (lSkip * fit).toInt().coerceAtLeast(1)
            lSide = (lSide * fit).toInt().coerceAtLeast(1)
            lAct = (lAct * fit).toInt().coerceAtLeast(1)
            lTimeH = (lTimeH * fit).toInt().coerceAtLeast(1)
            lSeekH = (lSeekH * fit).toInt().coerceAtLeast(1)
            lChipH = (lChipH * fit).toInt().coerceAtLeast(1)
            lTitleH = (lTitleH * fit).toInt().coerceAtLeast(1)
            sg1 = (sg1 * fit).toInt()
            sg2 = (sg2 * fit).toInt()
            sg3 = (sg3 * fit).toInt()
            sg4 = (sg4 * fit).toInt()
            stackH = lTitleH + sg1 + lChipH + sg2 + lSeekH + sg3 + lTimeH + sg4 + lPlay
        }
        // Horizontal transport button guard so Shuffle/Prev/Play/Next/Repeat can never collide on narrower landscape viewports
        val minBtnGap1 = px(4f)
        val ctrlSum1 = lPlay + 2 * lSkip + 2 * lSide
        val maxCtrlW1 = (rightW - 4 * minBtnGap1).coerceAtLeast(px(110f))
        if (ctrlSum1 > maxCtrlW1 && ctrlSum1 > 0) {
            val hFit1 = maxCtrlW1.toFloat() / ctrlSum1.toFloat()
            lPlay = (lPlay * hFit1).toInt().coerceAtLeast(1)
            lSkip = (lSkip * hFit1).toInt().coerceAtLeast(1)
            lSide = (lSide * hFit1).toInt().coerceAtLeast(1)
            stackH = lTitleH + sg1 + lChipH + sg2 + lSeekH + sg3 + lTimeH + sg4 + lPlay
        }
        val lTitleTop = contentTop + ((availRightH - stackH) / 2).coerceAtLeast(0)
        val lChipTop = lTitleTop + lTitleH + sg1
        val lSeekTop = lChipTop + lChipH + sg2
        val lTimeTop = lSeekTop + lSeekH + sg3
        val lCtrlTop = lTimeTop + lTimeH + sg4
        val tRatio1 = (lTitleH.toFloat() / natTitleH.coerceAtLeast(1)).coerceIn(0.60f, 1f)

        // State 2 (Tab-open compact controls strictly inside bottom-left quadrant: loColR <= screenW/2, loTitleTop >= halfY)
        val loColL = leftL
        val loColR = minOf(leftR, screenW / 2).coerceAtLeast(loColL + px(100f))
        val loColW = (loColR - loColL).coerceAtLeast(px(100f))
        val loArtTop = topY + px(18f)
        val loAvailFullH = (botBound - loArtTop).coerceAtLeast(px(120f))
        val loBaseC = if (loAvailFullH < px(320f)) 0.48f else 0.54f
        val loBaseA = if (loAvailFullH < px(320f)) 0.62f else 0.68f
        val rawLoPlay = (basePlay * loBaseC).roundToInt()
        val rawLoSkip = (baseSkip * loBaseC).roundToInt()
        val rawLoSide = (baseSide * loBaseC).roundToInt()
        val rawLoAct = (baseAct * loBaseA).roundToInt()
        val rawLoTimeH = px(13f)
        val rawLoSeekH = px(if (waveformEnabled) 30f else 26f)
        val rawLoTitleH = px(32f)
        val rawLoG1 = px(3f)
        val rawLoG2 = px(2f)
        val rawLoStack = rawLoTitleH + rawLoG1 + rawLoSeekH + rawLoTimeH + rawLoG2 + rawLoPlay
        val availLoHalf = (botBound - halfY).coerceAtLeast(px(56f))
        val loScale = if (rawLoStack <= availLoHalf) 1f else (availLoHalf.toFloat() / rawLoStack.toFloat()).coerceIn(0.40f, 1f)
        fun sc2(v: Int, minDp: Float): Int = if (loScale >= 0.999f) v else (v * loScale).toInt().coerceAtLeast(px(minDp))
        var loPlay = sc2(rawLoPlay, 24f)
        var loSkip = sc2(rawLoSkip, 18f)
        var loSide = sc2(rawLoSide, 16f)
        var loAct = sc2(rawLoAct, 16f)
        var loTimeH = sc2(rawLoTimeH, 9f)
        var loSeekH = sc2(rawLoSeekH, 16f)
        var loTitleH = sc2(rawLoTitleH, 20f)
        var loG1 = (rawLoG1 * loScale).toInt().coerceAtLeast(if (loScale < 0.7f) 0 else px(1f))
        var loG2 = (rawLoG2 * loScale).toInt().coerceAtLeast(if (loScale < 0.7f) 0 else px(1f))
        var loStack = loTitleH + loG1 + loSeekH + loTimeH + loG2 + loPlay
        if (loStack > availLoHalf && loStack > 0) {
            val fit = availLoHalf.toFloat() / loStack.toFloat()
            loPlay = (loPlay * fit).toInt().coerceAtLeast(1)
            loSkip = (loSkip * fit).toInt().coerceAtLeast(1)
            loSide = (loSide * fit).toInt().coerceAtLeast(1)
            loAct = (loAct * fit).toInt().coerceAtLeast(1)
            loTimeH = (loTimeH * fit).toInt().coerceAtLeast(1)
            loSeekH = (loSeekH * fit).toInt().coerceAtLeast(1)
            loTitleH = (loTitleH * fit).toInt().coerceAtLeast(1)
            loG1 = (loG1 * fit).toInt()
            loG2 = (loG2 * fit).toInt()
            loStack = loTitleH + loG1 + loSeekH + loTimeH + loG2 + loPlay
        }
        val minBtnGap2 = px(3f)
        val ctrlSum2 = loPlay + 2 * loSkip + 2 * loSide
        val maxCtrlW2 = (loColW - 4 * minBtnGap2).coerceAtLeast(px(90f))
        if (ctrlSum2 > maxCtrlW2 && ctrlSum2 > 0) {
            val hFit2 = maxCtrlW2.toFloat() / ctrlSum2.toFloat()
            loPlay = (loPlay * hFit2).toInt().coerceAtLeast(1)
            loSkip = (loSkip * hFit2).toInt().coerceAtLeast(1)
            loSide = (loSide * hFit2).toInt().coerceAtLeast(1)
            loStack = loTitleH + loG1 + loSeekH + loTimeH + loG2 + loPlay
        }
        val loTitleTop = maxOf(halfY, botBound - loStack)
        val loSeekTop = loTitleTop + loTitleH + loG1
        val loTimeTop = loSeekTop + loSeekH
        val loCtrlTop = loTimeTop + loTimeH + loG2
        val loChipH = px(20f)
        val loChipTop = botBound - loChipH
        val tRatio2 = (loTitleH.toFloat() / rawLoTitleH.coerceAtLeast(1)).coerceIn(0.65f, 1f)

        return Metrics(
            safeL = safeL,
            safeR = rightR,
            topY = topY,
            topBarH = topBarH,
            contentTop = contentTop,
            botBound = botBound,
            leftL = leftL,
            leftR = leftR,
            leftW = leftW,
            rightL = rightL,
            rightR = rightR,
            rightW = rightW,
            tabBarH = tabBarH,
            tabChipH = tabChipH,
            titleTop = lTitleTop,
            titleBlockH = lTitleH,
            titleRowH = (px(28f) * tRatio1).roundToInt().coerceAtLeast(px(18f)),
            artistTopOffset = (px(27f) * tRatio1).roundToInt().coerceAtLeast(px(17f)),
            artistBottomOffset = (px(47f) * tRatio1).roundToInt().coerceAtLeast(px(30f)),
            chipTop = lChipTop,
            chipH = lChipH,
            seekTop = lSeekTop,
            seekH = lSeekH,
            timeTop = lTimeTop,
            timeH = lTimeH,
            ctrlTop = lCtrlTop,
            playSize = lPlay,
            skipSize = lSkip,
            sideBtnSize = lSide,
            actBtnSize = lAct,
            loColL = loColL,
            loColR = loColR,
            loColW = loColW,
            loArtTop = loArtTop,
            loTitleTop = loTitleTop,
            loTitleBlockH = loTitleH,
            loTitleRowH = (px(18f) * tRatio2).roundToInt().coerceAtLeast(px(12f)),
            loArtistTopOffset = (px(17f) * tRatio2).roundToInt().coerceAtLeast(px(11f)),
            loArtistBottomOffset = loTitleH.coerceAtLeast(px(22f)),
            loSeekTop = loSeekTop,
            loSeekH = loSeekH,
            loTimeTop = loTimeTop,
            loTimeH = loTimeH,
            loCtrlTop = loCtrlTop,
            loPlaySize = loPlay,
            loSkipSize = loSkip,
            loSideBtnSize = loSide,
            loActBtnSize = loAct,
            loChipTop = loChipTop,
            loChipH = loChipH,
        )
    }
}

/**
 * Pure-Kotlin Cover-Display / Compact-Square Now Playing layout solver (unit-tested on JVM).
 * Full-bleed One UI-style album artwork across ALL artwork themes, with spacious single-row bottom controls:
 *  - Slim top bar + generous upper artwork showcase
 *  - Controls anchored cleanly at the bottom above Z Flip5's 33dp (66px) camera cutout:
 *      Left-aligned Title/Artist + 3 right-aligned action buttons (like / playlist / share) on the same row
 *      -> Full-width 3 info chips -> Seekbar & timestamps
 *      -> Single combined bottom row: [Prev | Play/Pause | Next] flush-left + [Queue | Lyrics | Related] flush-right
 *  - Maximizes vertical viewport for Lyrics / Queue / Related when a bottom tab is open (~170dp+ on Z Flip5 360dp!)
 */
object CoverCompactControlsLayoutMath {
    data class Metrics(
        val safeL: Int,
        val safeR: Int,
        val topY: Int,
        val topBarH: Int,
        val botY: Int,
        val artL: Int,
        val artT: Int,
        val artSide: Int,
        val titleL: Int,
        val titleR: Int,
        val titleTop: Int,
        val titleBlockH: Int,
        val titleRowH: Int,
        val artistTop: Int,
        val artistBot: Int,
        val actTop: Int,
        val actBtnSize: Int,
        val likeL: Int,
        val plL: Int,
        val shareL: Int,
        val chipTop: Int,
        val chipH: Int,
        val seekTop: Int,
        val seekH: Int,
        val timeTop: Int,
        val timeH: Int,
        val ctrlTop: Int,
        val prevL: Int,
        val playL: Int,
        val nextL: Int,
        val playSize: Int,
        val skipSize: Int,
        val sideBtnSize: Int,
        val btnGap: Int,
        val tabL: Int,
        val tabR: Int,
        val tabTop: Int,
        val tabH: Int,
        val tabChipW: Int,
        val tabChipGap: Int,
        val openHeaderTop: Int,
        val openArtSize: Int,
        val stageTop: Int,
        val stageBot: Int,
        val fontScale: Float,
    )

    fun compute(
        screenW: Int,
        screenH: Int,
        insetLeft: Int,
        insetTop: Int,
        insetRight: Int,
        insetBottom: Int,
        density: Float,
        ctrlScale: Float,
        waveformEnabled: Boolean,
        canLike: Boolean,
        canPl: Boolean,
    ): Metrics {
        val d = density.coerceAtLeast(0.5f)
        fun px(dpVal: Float): Int = (dpVal * d + 0.5f).toInt()
        fun csPx(baseDp: Int): Int = ((baseDp * ctrlScale).toInt() * d + 0.5f).toInt()

        val sidePad = px(14f)
        val safeL = insetLeft + sidePad
        val safeR = (screenW - insetRight - sidePad).coerceAtLeast(safeL + px(200f))
        val safeW = (safeR - safeL).coerceAtLeast(px(200f))

        val topY = insetTop + px(14f)
        val topBarH = px(34f)
        val contentTop = topY + topBarH + px(4f)
        val botY = (screenH - insetBottom - px(6f)).coerceAtLeast(contentTop + px(130f))
        val availH = (botY - contentTop).coerceAtLeast(px(130f))

        // Airier vertical stack with full-size 74:54:10 play/skip/gap proportions scaled to fit strictly inside current left footprint
        val natTitleBlockH = px(40f)
        val natGTitleChip = px(7f)
        val natChipH = px(24f)
        val natGChipSeek = px(6f)
        val natSeekH = px(if (waveformEnabled) 30f else 26f)
        val natGSeekTime = px(4f)
        val natTimeH = px(18f)
        val natGTimeCtrl = px(9f)
        // Full-size Portrait transport ratios: play=74, skip=54 (0.730x), gap=10 (0.135x) -> sum=202
        val baseRatioScale = (0.74f * ctrlScale).coerceIn(0.62f, 0.76f)
        val natPlay = px(74f * baseRatioScale)
        val natSkip = px(54f * baseRatioScale)
        val natSide = (csPx(42) * 0.68f).roundToInt().coerceIn(px(26f), px(32f))
        val natAct = (csPx(40) * 0.76f).roundToInt().coerceIn(px(28f), px(34f))
        val natTabH = px(36f).coerceAtMost(natPlay)
        val natStack = natTitleBlockH + natGTitleChip + natChipH + natGChipSeek +
            natSeekH + natGSeekTime + natTimeH + natGTimeCtrl + natPlay

        var titleBlockH = natTitleBlockH
        var gTitleChip = natGTitleChip
        var chipH = natChipH
        var gChipSeek = natGChipSeek
        var seekH = natSeekH
        var gSeekTime = natGSeekTime
        var timeH = natTimeH
        var gTimeCtrl = natGTimeCtrl
        var playSz = natPlay
        var skipSz = natSkip
        val sideSz = natSide
        var actSz = natAct
        var tabH = natTabH

        if (availH < natStack) {
            val vScale = (availH.toFloat() / natStack.toFloat()).coerceIn(0.45f, 1f)
            fun sc(v: Int, minDp: Float): Int = (v * vScale).toInt().coerceAtLeast(px(minDp))
            titleBlockH = sc(natTitleBlockH, 28f)
            gTitleChip = (natGTitleChip * vScale).toInt().coerceAtLeast(px(2f))
            chipH = sc(natChipH, 18f)
            gChipSeek = (natGChipSeek * vScale).toInt().coerceAtLeast(px(2f))
            seekH = sc(natSeekH, 20f)
            gSeekTime = (natGSeekTime * vScale).toInt().coerceAtLeast(px(2f))
            timeH = sc(natTimeH, 14f)
            gTimeCtrl = (natGTimeCtrl * vScale).toInt().coerceAtLeast(px(4f))
            playSz = sc(natPlay, 38f)
            skipSz = (playSz * (54f / 74f)).roundToInt().coerceAtLeast(px(28f))
            actSz = sc(natAct, 22f)
            tabH = sc(natTabH, 26f).coerceAtMost(playSz)
            val sum = titleBlockH + gTitleChip + chipH + gChipSeek + seekH + gSeekTime + timeH + gTimeCtrl + playSz
            if (sum > availH && sum > 0) {
                val fit = availH.toFloat() / sum.toFloat()
                titleBlockH = (titleBlockH * fit).toInt().coerceAtLeast(1)
                gTitleChip = (gTitleChip * fit).toInt()
                chipH = (chipH * fit).toInt().coerceAtLeast(1)
                gChipSeek = (gChipSeek * fit).toInt()
                seekH = (seekH * fit).toInt().coerceAtLeast(1)
                gSeekTime = (gSeekTime * fit).toInt()
                timeH = (timeH * fit).toInt().coerceAtLeast(1)
                gTimeCtrl = (gTimeCtrl * fit).toInt()
                playSz = (playSz * fit).toInt().coerceAtLeast(1)
                skipSz = (playSz * (54f / 74f)).roundToInt().coerceAtLeast(1)
                actSz = (actSz * fit).toInt().coerceAtLeast(1)
                tabH = tabH.coerceAtMost(playSz)
            }
        }

        // Combined single bottom row: Left = exact full-size 54:10:74:10:54 ratio capped strictly within <=156dp; Right = 3 Tabs
        var btnGap = (playSz * (10f / 74f)).roundToInt().coerceAtLeast(px(4f))
        var tabChipW = px(44f)
        var tabChipGap = px(6f)
        val minMidGap = px(14f)
        val maxLeftSlot = minOf(px(156f), (safeW - minMidGap - (3 * tabChipW + 2 * tabChipGap)).coerceAtLeast(px(96f)))
        val rawLeftW = playSz + 2 * skipSz + 2 * btnGap
        if (rawLeftW > maxLeftSlot && rawLeftW > 0) {
            val lFit = maxLeftSlot.toFloat() / rawLeftW.toFloat()
            playSz = (playSz * lFit).roundToInt().coerceAtLeast(px(32f))
            skipSz = (playSz * (54f / 74f)).roundToInt().coerceAtLeast(px(23f))
            btnGap = (playSz * (10f / 74f)).roundToInt().coerceAtLeast(px(4f))
            tabH = tabH.coerceAtMost(playSz)
        }
        val leftW = playSz + 2 * skipSz + 2 * btnGap
        val rightW = 3 * tabChipW + 2 * tabChipGap
        val maxRowW = (safeW - minMidGap).coerceAtLeast(px(140f))
        if (leftW + rightW > maxRowW && leftW + rightW > 0) {
            val hFit = maxRowW.toFloat() / (leftW + rightW).toFloat()
            playSz = (playSz * hFit).roundToInt().coerceAtLeast(px(28f))
            skipSz = (playSz * (54f / 74f)).roundToInt().coerceAtLeast(px(20f))
            btnGap = (playSz * (10f / 74f)).roundToInt().coerceAtLeast(px(3f))
            tabChipW = (tabChipW * hFit).toInt().coerceAtLeast(px(28f))
            tabChipGap = (tabChipGap * hFit).toInt().coerceAtLeast(px(3f))
            tabH = tabH.coerceAtMost(playSz)
        }
        val prevL = safeL
        val playL = prevL + skipSz + btnGap
        val nextL = playL + playSz + btnGap
        val tabW = 3 * tabChipW + 2 * tabChipGap
        val tabR = safeR
        val tabL = (tabR - tabW).coerceAtLeast(nextL + skipSz + px(4f))

        // Pack the bottom row cleanly to botY and lift seekbar + upper items cleanly above timestamps
        val ctrlTop = botY - playSz
        val tabTop = ctrlTop + (playSz - tabH) / 2
        val timeTop = ctrlTop - gTimeCtrl - timeH
        val seekTop = timeTop - gSeekTime - seekH
        val chipTop = seekTop - gChipSeek - chipH
        val titleTop = maxOf(contentTop, chipTop - gTitleChip - titleBlockH)

        // Left-aligned Title/Artist + 3 right-aligned action buttons (Like / Playlist / Share) on the SAME row
        val actStep = (actSz - px(2f)).coerceAtLeast(px(22f))
        val shareL = safeR - actSz
        val plL = if (canPl) shareL - actStep else shareL
        val likeL = if (canLike) plL - actStep else plL
        val actTop = titleTop + (titleBlockH - actSz) / 2
        val titleL = safeL
        val titleR = (likeL - px(4f)).coerceAtLeast(titleL + px(80f))

        val tRatio = (titleBlockH.toFloat() / natTitleBlockH.coerceAtLeast(1)).coerceIn(0.75f, 1f)
        val titleRowH = (px(22f) * tRatio).roundToInt().coerceAtLeast(px(16f))
        val artistTop = titleTop + (px(21f) * tRatio).roundToInt().coerceAtLeast(px(15f))
        val artistBot = (titleTop + titleBlockH).coerceAtLeast(artistTop + px(12f))

        // Compact open-tab header comfortably below rounded cover-display top edge while maximizing Lyrics / Queue / Related height
        val openHeaderTop = insetTop + px(12f)
        val openArtSz = px(34f)
        val stageTop = openHeaderTop + openArtSz + px(6f)
        val stageBot = (seekTop - px(6f)).coerceAtLeast(stageTop + px(64f))
        val fontScale = tRatio.coerceIn(0.80f, 1.0f)

        val fullSide = maxOf(screenW, screenH).coerceAtLeast(px(120f))
        return Metrics(
            safeL = safeL,
            safeR = safeR,
            topY = topY,
            topBarH = topBarH,
            botY = botY,
            artL = (screenW - fullSide) / 2,
            artT = (screenH - fullSide) / 2,
            artSide = fullSide,
            titleL = titleL,
            titleR = titleR,
            titleTop = titleTop,
            titleBlockH = titleBlockH,
            titleRowH = titleRowH,
            artistTop = artistTop,
            artistBot = artistBot,
            actTop = actTop,
            actBtnSize = actSz,
            likeL = likeL,
            plL = plL,
            shareL = shareL,
            chipTop = chipTop,
            chipH = chipH,
            seekTop = seekTop,
            seekH = seekH,
            timeTop = timeTop,
            timeH = timeH,
            ctrlTop = ctrlTop,
            prevL = prevL,
            playL = playL,
            nextL = nextL,
            playSize = playSz,
            skipSize = skipSz,
            sideBtnSize = sideSz,
            btnGap = btnGap,
            tabL = tabL,
            tabR = tabR,
            tabTop = tabTop,
            tabH = tabH,
            tabChipW = tabChipW,
            tabChipGap = tabChipGap,
            openHeaderTop = openHeaderTop,
            openArtSize = openArtSz,
            stageTop = stageTop,
            stageBot = stageBot,
            fontScale = fontScale,
        )
    }
}

/** Pure-Kotlin mini-player title X-position resolver keeping title snugly next to the mini jacket in both Portrait and Landscape (unit-tested on JVM). */
object MiniPlayerTitleMath {
    const val ART_LEFT_PAD_DP = 8f
    const val TITLE_GAP_FROM_ART_DP = 6f

    fun miniTitleLeft(miniShellLeft: Float, artLeftPadPx: Float, miniArtSizePx: Float, titleGapPx: Float, swipeTx: Float): Float =
        miniShellLeft + artLeftPadPx + miniArtSizePx + titleGapPx + swipeTx

    fun resolveTitleLeft(
        miniTitleL: Float,
        fullTitleL: Float,
        artRightEdge: Float,
        clearGapPx: Float,
        expandP: Float,
        landP: Float,
    ): Float {
        val p = expandP.coerceIn(0f, 1f)
        val lp = landP.coerceIn(0f, 1f)
        val baseL = lerp(miniTitleL, fullTitleL, p)
        val clearW = (1f - ((p - 0.10f) / 0.22f).coerceIn(0f, 1f)) * (1f - lp)
        val artClearL = artRightEdge + clearGapPx
        return lerp(baseL, maxOf(baseL, artClearL), clearW)
    }
}

@SuppressLint("ViewConstructor")
class PlayerView(private val main: MainActivity, private val host: app.soniva.ui.ItemHost, private val onCollapse: () -> Unit) : FrameLayout(main), PlayerListener {
    private var sch: Scheme = Theme.buildActivePlayerScheme(main)
    private var liveSch: Scheme = sch
    private var fromSch: Scheme = sch
    private var toSch: Scheme = sch
    private var curT = 1f
    private val colorSpring = Spring(1f, Motion.effectsSlow) { applyColorBlend(it) }

    // Clipped morphing container (mini pill rect at p=0 -> full screen at p=1)
    private val shellGlass: GlassLayout
    private val backdropClip: RoundedClipFrame
    private val bg = ImageView(main).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
    private val bg2 = ImageView(main).apply { scaleType = ImageView.ScaleType.CENTER_CROP; alpha = 0f }
    private val fullBleedArt = FullBleedArtView()
    private val coverFullArt = CoverFullArtView().apply { visibility = View.GONE }
    private val coverSwipeCue = CoverSwipeCueView().apply { visibility = View.GONE }
    private val scrim = ScrimView()

    // Responsive sizing (anchored on shortest screen width so portrait/landscape startup behaves identically)
    private val baseShortW = main.resources.configuration.let { cfg ->
        if (cfg.smallestScreenWidthDp > 0) cfg.smallestScreenWidthDp else min(cfg.screenWidthDp, cfg.screenHeightDp)
    }.coerceAtLeast(280)
    private val compact = baseShortW < 360
    private val sidePadDp = if (compact) 16 else 20
    private val ctrlScale = ((baseShortW - sidePadDp * 2) / 320f).coerceIn(0.80f, 1.12f)
    private fun cs(v: Int): Int = (v * ctrlScale).toInt()

    // ---- Shared morphing views (100% reused in BOTH mini bar and full player) ----
    val art = ArtView(main).apply { radiusDp = Shape.XL }
    private val xfOutArt = ArtView(main).apply { radiusDp = Shape.XL; visibility = View.GONE }
    private val xfOutTitle = TextView(main).apply {
        setSingleLine()
        ellipsize = TextUtils.TruncateAt.END
        includeFontPadding = false
        visibility = View.GONE
    }
    private val xfOutArtist = TextView(main).apply {
        setSingleLine()
        ellipsize = TextUtils.TruncateAt.END
        includeFontPadding = false
        visibility = View.GONE
    }
    val title = DraggableMarqueeTitle(main)
    val artist = DraggableMarqueeTitle(main).apply {
        fontWeight = 400
        bold = false
        textSizeSp = 15f
    }
    private val seek = WavySeek(main)
    private val prevBtn = IconBtn(main, Ic.PREV, IconStyle.TONAL, cs(54), cs(26), cs(54)).apply { forceCircle = true }
    val playBtn: PlayButton
    private val nextBtn = IconBtn(main, Ic.NEXT, IconStyle.TONAL, cs(54), cs(26), cs(54)).apply { forceCircle = true }

    // ---- Full-player-only views (hidden completely when collapsed, fade in near p=1) ----
    private val topBarRow: LinearLayout
    private lateinit var topDownBtn: IconBtn
    private lateinit var topPlayingLabel: TextView
    private lateinit var topFxBtn: IconBtn
    private lateinit var topMoreBtn: IconBtn
    private lateinit var queueLabel: TextView
    private val like = IconBtn(main, Ic.FAV_O, IconStyle.STANDARD, cs(40), cs(22))
    private val playlistBtn = IconBtn(main, Ic.PLAYLIST_ADD, IconStyle.STANDARD, cs(40), cs(22))
    private val shareBtn = IconBtn(main, Ic.SHARE, IconStyle.STANDARD, cs(40), cs(20))
    private val deviceChip: LinearLayout
    private val deviceChipIcon: View
    private val deviceChipText: TextView
    private val sourceChip: LinearLayout
    private val sourceChipIcon: View
    private val sourceChipText: TextView
    private val bpmChip: BpmChipView
    private val bpmChipIcon: View
    private val bpmChipText: RollingBpmTextView
    private val xfOutBpmChip: LinearLayout
    private val xfOutBpmChipIcon: View
    private val xfOutBpmChipText: TextView
    private val chipPopup: ChipMorphPopup
    private var showSourceChipOnly = false
    private var showOutBpmChip = false
    private var hasCurBpm = false
    private var deviceIconPath: String = Ic.PHONE
    private var audioCb: Any? = null
    private val timeRow: LinearLayout
    private val tPos = TextView(main)
    private val tDur = TextView(main)
    private val shuffleBtn = IconBtn(main, Ic.SHUFFLE, IconStyle.STANDARD, cs(42), cs(21))
    private val repeatBtn = IconBtn(main, Ic.REPEAT, IconStyle.STANDARD, cs(42), cs(21))
    private val loader = LoadingIndicator(main, 40)
    private val artSeekOverlay: ArtSeekOverlay

    // Top collapse hit/handle overlay when an inline bottom tab (Queue / Lyrics / Related) is active in Portrait
    private val topCollapseZone: FrameLayout
    private val topCollapsePill: View
    private lateinit var topCollapseBtn: IconBtn
    private lateinit var topLyricsSettingsBtn: IconBtn
    private var lyricsSettingsBtnP = 0f
    private var landFxIsLyricsMode = false
    private var lastLyricsFontSize = Prefs.lyricsFontSize
    private var lastLyricsCenterAlign = Prefs.lyricsCenterAlign
    private val lyricsSettingsBtnSpring = Spring(0f, Motion.spatialFast) { v ->
        lyricsSettingsBtnP = v.coerceIn(0f, 1f)
        applyMorphLayout()
    }

    private interface SyncedLyricsController {
        fun ensureTicker()
        fun stopTicker()
        fun stopScrollSpring()
        fun recolor()
        fun refreshAlignment()
        fun onViewportResized()
        fun updatePosition(posMs: Long, immediate: Boolean)
        fun playEntranceCascade(dir: Int)
    }

    // Drawer-less inline stage (Queue / Dynamic Lyrics / Related) + permanent bottom 3-tab strip
    private val inlineStage: FrameLayout
    private lateinit var tabStrip: PlayerTabStrip
    private lateinit var sheetScroll: FadingScrollView
    private lateinit var sheetBody: LinearLayout
    private var syncedLyrics: SyncedLyricsController? = null
    private var renderedLyricsKey: String? = null
    private var lyricsWasLoading = false
    private var lyricsScrollTouch = false
    private var lyricsManualPauseUntil = 0L
    private var sheetTab = 0
    val isSyncedLyricsActive: Boolean get() = expandP > 0.5f && drawerP > 0.05f && sheetTab == 1 && syncedLyrics != null
    private var drawerP = 0f
    private val drawerSpring = Spring(0f, Motion.liquid) { applyDrawer(it) }
    private var portraitFontScale: Float = 1f

    // Orientation morph state (0 = portrait, 1 = landscape)
    private var isLand = false
    private var isCoverCompact = false
    private var landP = 0f
    private val landSpring = Spring(0f, Motion.liquid) { v -> landP = v.coerceIn(0f, 1f); applyMorphLayout() }
    private val useCompactLyrics: Boolean get() = isLand || isCoverCompact
    private val activeLyricsCenterAlign: Boolean get() = Prefs.lyricsCenterAlignFor(isCoverCompact)
    private val activeLyricsFontSize: Int get() = Prefs.lyricsFontSizeFor(isCoverCompact)

    // Modular Now Playing theme state (0 = Material, 1 = Solid, 2 = Lean, 3 = Everything) + AppTheme non-Material mini-bar morph (Solid & Graphite share clean mini-bar; full controls/artwork remain isolated!)
    private var solidAppP = (Theme.appThemeP + Theme.graphiteAppP).coerceIn(0f, 1f)
    private var solidArtP = if (PlayerTheme.isSolidArt()) 1f else 0f
    private var leanArtP = if (PlayerTheme.isLeanArt()) 1f else 0f
    private var evArtP = if (PlayerTheme.isEverythingArt()) 1f else 0f
    private var solidCtrlP = if (PlayerTheme.isSolidCtrl()) 1f else 0f
    private var leanCtrlP = if (PlayerTheme.isLeanCtrl()) 1f else 0f
    private var evCtrlP = if (PlayerTheme.isEverythingCtrl()) 1f else 0f
    private var evArtGlyphPulse = 0f
    private var lastCtrlEvFont = false
    private var lastWaveEnabled = Prefs.seekWaveform
    private var lastWaveSongId: String? = null
    private var lastWaveRef: FloatArray? = null
    private var lastDeviceLabel = ""
    private var bpmChipVisP = 0f
    private var sourceChipVisP = 0f
    private var devChipPopP = 1f
    private var bpmRollDimP = 0f
    private var lastBpmFloat = 0f
    private var lastBpmChangeAtMs = 0L
    private var activeBpmWindowMs = BpmCounterMath.DEFAULT_ROLL_WINDOW_MS
    private val bpmChipSpring = Spring(0f, Motion.spatialDefault) { v -> bpmChipVisP = v.coerceIn(0f, 1f); applyMorphLayout() }
    private val sourceChipSpring = Spring(0f, Motion.spatialDefault) { v -> sourceChipVisP = v.coerceIn(0f, 1f); applyMorphLayout() }
    private val devChipPopSpring = Spring(1f, Motion.spatialFast) { v -> devChipPopP = v.coerceIn(0.85f, 1.08f); applyMorphLayout() }
    private val bpmRollDimSpring = Spring(0f, Motion.spatialDefault) { v ->
        bpmRollDimP = v.coerceIn(0f, 1f)
        val bpmStagger = ((expandP - 0.54f) / 0.42f).coerceIn(0f, 1f)
        val bpmAnim = bpmChipVisP * bpmStagger
        bpmChip.springs.baseScale = lerp(0.76f, 1f, bpmAnim) * BpmCounterMath.chipRollScale(bpmRollDimP)
        bpmChipText.invalidate()
        if (chipPopup.isMorphingChip(bpmChip)) chipPopup.onBpmRollFrame()
    }
    private val solidArtSpring = Spring(solidArtP, Motion.liquid) { v ->
        solidArtP = v.coerceIn(0f, 1f)
        scrim.setArtTheme(solidArtP, evArtP, landP, drawerP * landP)
        if (solidArtP <= 0.005f && !PlayerTheme.isSolidArt()) fullBleedArt.releaseCaches()
        applyMorphLayout()
    }
    private val leanArtSpring = Spring(leanArtP, Motion.liquid) { v ->
        leanArtP = v.coerceIn(0f, 1f)
        applyMorphLayout()
    }
    private val evArtSpring = Spring(evArtP, Motion.liquid) { v ->
        evArtP = v.coerceIn(0f, 1f)
        scrim.setArtTheme(solidArtP, evArtP, landP, drawerP * landP)
        if (evArtP <= 0.005f && !PlayerTheme.isEverythingArt()) scrim.clearFrost()
        applyMorphLayout()
    }
    private val evGlyphPulseSpring = Spring(0f, Motion.effectsSlow) { v ->
        evArtGlyphPulse = v.coerceIn(0f, 1f)
        nothingArtHalo.pulse = evArtGlyphPulse
    }
    private val solidCtrlSpring = Spring(solidCtrlP, Motion.liquid) { v ->
        solidCtrlP = v.coerceIn(0f, 1f)
        applyCtrlThemeVisuals()
        applyMorphLayout()
    }
    private val leanCtrlSpring = Spring(leanCtrlP, Motion.liquid) { v ->
        leanCtrlP = v.coerceIn(0f, 1f)
        applyCtrlThemeVisuals()
        applyMorphLayout()
    }
    private val evCtrlSpring = Spring(evCtrlP, Motion.liquid) { v ->
        evCtrlP = v.coerceIn(0f, 1f)
        applyCtrlThemeVisuals()
        applyMorphLayout()
    }

    // Morph / gesture / pause state
    private var expandP = 0f
    private var shellTx = 0f // pure horizontal swipe offset on mini bar (zero tilt)
    private val shellTxSpring = Spring(0f, Motion.liquid) { v -> shellTx = v; applyMorphLayout() }
    private var miniPressScale = 1f
    private val miniPressSpring = Spring(1f, Motion.effectsFast) { v -> miniPressScale = v; applyMorphLayout() }
    private var pauseDimP = 0f
    private val pauseSpring = Spring(0f, Motion.spatialDefault) { p ->
        pauseDimP = p.coerceIn(0f, 1f)
        applyMorphLayout()
    }
    private var artSwipeTx = 0f
    private var artSwipeRot = 0f
    private var artSwipeAlpha = 1f
    private var artSwipeScale = 1f
    private var solidSkipBlurP = 0f
    private val artSwipeTxSpring = Spring(0f, Motion.liquid) { v -> artSwipeTx = v; applyMorphLayout() }
    private val artSwipeRotSpring = Spring(0f, Motion.liquid) { v -> artSwipeRot = v; applyMorphLayout() }
    private val artSwipeAlphaSpring = Spring(1f, Motion.effectsDefault) { v -> artSwipeAlpha = v; applyMorphLayout() }
    private val artSwipeScaleSpring = Spring(1f, Motion.spatialFast) { v -> artSwipeScale = v; applyMorphLayout() }
    // Cover-display full-bleed swipe-to-skip motion & edge cue springs
    private var coverSwipeTx = 0f
    private var coverSwipePull = 0f
    private var coverSwipeAlpha = 1f
    private var coverSwipeDir = 0
    private var coverSwipeCommitted = false
    private var coverSwipeCueVisP = 0f
    private var coverSwipeCueCommitP = 0f
    private val coverSwipeTxSpring = Spring(0f, Motion.liquid) { v -> coverSwipeTx = v; applyMorphLayout() }
    private val coverSwipePullSpring = Spring(0f, Motion.liquid) { v -> coverSwipePull = v.coerceIn(0f, 1f); applyMorphLayout() }
    private val coverSwipeAlphaSpring = Spring(1f, Motion.effectsDefault) { v -> coverSwipeAlpha = v.coerceIn(0f, 1f); applyMorphLayout() }
    private val coverSwipeCueVisSpring = Spring(0f, Motion.effectsFast) { v -> coverSwipeCueVisP = v.coerceIn(0f, 1f); applyMorphLayout() }
    private val coverSwipeCueCommitSpring = Spring(0f, Motion.spatialFast) { v -> coverSwipeCueCommitP = v.coerceIn(0f, 1f); applyMorphLayout() }
    private val solidSkipBlurSpring = Spring(0f, Motion.effectsSlow) { v -> solidSkipBlurP = v.coerceIn(0f, 1f); applyMorphLayout() }

    // Dual-jacket crossfade visual transition (0 = single jacket, 1 = dual left/right stage)
    private var xfStageP = 0f
    private val xfStageSpring = Spring(0f, Motion.liquid) { v ->
        val next = v.coerceIn(0f, 1f)
        val prevMatOpaque = !Prefs.blur && (solidArtP * (1f - xfStageP)) < 0.05f && evArtP < 0.05f
        xfStageP = next
        val nowMatOpaque = !Prefs.blur && (solidArtP * (1f - xfStageP)) < 0.05f && evArtP < 0.05f
        if (prevMatOpaque != nowMatOpaque) applyColorBlend(curT)
        applyMorphLayout()
    }
    private var xfHandoffP = 1f
    private val xfHandoffSpring = Spring(1f, Motion.spatialDefault) { v -> xfHandoffP = v.coerceIn(0f, 1f); applyMorphLayout() }
    private var xfActive = false
    private var xfProg = 0f
    private var xfOutThumb: String? = null
    private var deferredSolidBleedBmp: Bitmap? = null
    private var deferredSolidBleedUpgrade = false
    private var lastOutTitleSp = -1f
    private var lastOutArtistSp = -1f
    private var outTitleNeedLayout = true
    private var outArtistNeedLayout = true

    private fun mixStageSpringSpec(): SpringSpec =
        if (solidArtP > 0.5f && !isCoverCompact) SpringSpec(145f, 0.94f) else Motion.liquid

    // Cached portrait & landscape anchor rects computed from W, H, Insets
    private val miniShell = RectF()
    private val curShell = RectF()
    internal var hiddenForSupernova: Boolean = false
        set(v) {
            if (field != v) {
                field = v
                invalidate()
            }
        }

    internal data class MiniEasterEggGeometry(
        val shellRect: RectF,
        val shellRadiusPx: Float,
        val artRect: RectF,
        val artCircle: Boolean,
        val artBitmap: Bitmap?,
        val titleLeft: Float,
        val titleRight: Float,
        val titleTop: Float,
        val artistTop: Float,
        val titleText: String,
        val artistText: String,
        val prevRect: RectF,
        val playRect: RectF,
        val nextRect: RectF,
        val seekRect: RectF,
        val progressFrac: Float,
        val isPlaying: Boolean,
    )

    internal fun miniShellSnapshotRect(): RectF? =
        if (miniShell.width() > 0f && miniShell.height() > 0f) RectF(miniShell) else null

    internal fun miniEasterEggGeometry(rootLoc: IntArray): MiniEasterEggGeometry? {
        val song = Player.current ?: return null
        if (visibility != View.VISIBLE || expandP > 0.05f || miniShell.width() <= 0f || miniShell.height() <= 0f) {
            return null
        }
        val myLoc = IntArray(2)
        getLocationInWindow(myLoc)
        val ox = (myLoc[0] - rootLoc[0]).toFloat()
        val oy = (myLoc[1] - rootLoc[1]).toFloat()
        val shellRect = RectF(miniShell).apply { offset(ox, oy) }
        val shellRadius = lerp(miniShell.height() / 2f, dpf(18f), solidAppP)
        val compact = miniShell.height() < dp(58)
        val mArtSz = dpf(if (compact) 40f else 42f)
        val mArtPadL = dpf(MiniPlayerTitleMath.ART_LEFT_PAD_DP)
        val mArtCX = miniShell.left + mArtPadL + mArtSz / 2f + ox
        val mArtCY = miniShell.centerY() - dp(1) + oy
        val artRect = RectF(mArtCX - mArtSz / 2f, mArtCY - mArtSz / 2f, mArtCX + mArtSz / 2f, mArtCY + mArtSz / 2f)

        val mSkipH = dpf(if (compact) 28f else 32f)
        val mPlayH = dpf(if (compact) 34f else 38f)
        val mSkipW = if (pPrevRect.height() > 0f) pPrevRect.width() * (mSkipH / pPrevRect.height()) else mSkipH
        val mPlayW = if (pPlayRect.height() > 0f) pPlayRect.width() * (mPlayH / pPlayRect.height()) else mPlayH
        val mBtnGap = dpf(2f)
        val mNextCX = miniShell.right - dp(9) - mSkipW / 2f + ox
        val mPlayCX = mNextCX - mSkipW / 2f - mBtnGap - mPlayW / 2f
        val mPrevCX = mPlayCX - mPlayW / 2f - mBtnGap - mSkipW / 2f
        val mCtrlCY = miniShell.centerY() - dp(1) + oy
        val prevRect = RectF(mPrevCX - mSkipW / 2f, mCtrlCY - mSkipH / 2f, mPrevCX + mSkipW / 2f, mCtrlCY + mSkipH / 2f)
        val playRect = RectF(mPlayCX - mPlayW / 2f, mCtrlCY - mPlayH / 2f, mPlayCX + mPlayW / 2f, mCtrlCY + mPlayH / 2f)
        val nextRect = RectF(mNextCX - mSkipW / 2f, mCtrlCY - mSkipH / 2f, mNextCX + mSkipW / 2f, mCtrlCY + mSkipH / 2f)

        val titleLeft = MiniPlayerTitleMath.miniTitleLeft(
            miniShellLeft = miniShell.left,
            artLeftPadPx = mArtPadL,
            miniArtSizePx = mArtSz,
            titleGapPx = dpf(MiniPlayerTitleMath.TITLE_GAP_FROM_ART_DP),
            swipeTx = 0f,
        ) + ox
        val titleRight = (mPrevCX - mSkipW / 2f - dp(4)).coerceAtLeast(titleLeft + dp(40))
        val titleTop = miniShell.centerY() - dp(18) + oy
        val artistTop = miniShell.centerY() + dp(1) + oy
        val seekRect = RectF(
            miniShell.left + dp(24) + ox,
            miniShell.bottom - dp(5) + oy,
            miniShell.right - dp(24) + ox,
            miniShell.bottom - dp(1) + oy,
        )
        val frac = if (Player.duration > 0L) (Player.position.toFloat() / Player.duration.toFloat()).coerceIn(0.05f, 1f) else 0.42f
        return MiniEasterEggGeometry(
            shellRect = shellRect,
            shellRadiusPx = shellRadius,
            artRect = artRect,
            artCircle = solidAppP < 0.5f,
            artBitmap = art.currentBitmap,
            titleLeft = titleLeft,
            titleRight = titleRight,
            titleTop = titleTop,
            artistTop = artistTop,
            titleText = song.title,
            artistText = song.artists.joinToString(", ") { it.name },
            prevRect = prevRect,
            playRect = playRect,
            nextRect = nextRect,
            seekRect = seekRect,
            progressFrac = frac,
            isPlaying = Player.isPlaying,
        )
    }

    /** Captures a 1:1 live snapshot of the mini-player shell + bottom seekbar with jacket/text/controls hidden. */
    internal fun captureMiniShellBitmap(): Bitmap? {
        if (visibility != View.VISIBLE || expandP > 0.05f || miniShell.width() <= 0f || miniShell.height() <= 0f) return null
        val bw = miniShell.width().roundToInt().coerceAtLeast(1)
        val bh = miniShell.height().roundToInt().coerceAtLeast(1)
        val bmp = try {
            Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
        } catch (_: OutOfMemoryError) {
            return null
        }
        val targets = arrayOf<View>(art, title, artist, prevBtn, playBtn, nextBtn)
        val saved = FloatArray(targets.size) { i -> targets[i].alpha }
        try {
            for (v in targets) v.alpha = 0f
            val c = Canvas(bmp)
            c.translate(-miniShell.left, -miniShell.top)
            super.dispatchDraw(c)
        } catch (_: Throwable) {
            bmp.recycle()
            return null
        } finally {
            for (i in targets.indices) targets[i].alpha = saved[i]
        }
        return bmp
    }

    override fun dispatchDraw(canvas: Canvas) {
        if (hiddenForSupernova) return
        super.dispatchDraw(canvas)
    }
    private val pTopBarRect = RectF(); private val lTopBarRect = RectF()
    private val pArtRect = RectF(); private val lArtRect = RectF(); private val loArtRect = RectF()
    private val pSpecRect = RectF(); private val lSpecRect = RectF()
    private val spectrumView = AudioSpectrumView(main)
    private var lastSpecEnabled = Prefs.spectrumEnabled
    private val pTitleRect = RectF(); private val lTitleRect = RectF(); private val loTitleRect = RectF()
    private val pArtistRect = RectF(); private val lArtistRect = RectF(); private val loArtistRect = RectF()
    private val pLikeRect = RectF(); private val lLikeRect = RectF(); private val loLikeRect = RectF()
    private val pPlRect = RectF(); private val lPlRect = RectF(); private val loPlRect = RectF()
    private val pShareRect = RectF(); private val lShareRect = RectF(); private val loShareRect = RectF()
    private val pChipRect = RectF(); private val lChipRect = RectF(); private val loChipRect = RectF()
    private val pSeekRect = RectF(); private val lSeekRect = RectF(); private val loSeekRect = RectF()
    private val pTimeRect = RectF(); private val lTimeRect = RectF(); private val loTimeRect = RectF()
    private val pShuffleRect = RectF(); private val lShuffleRect = RectF(); private val loShuffleRect = RectF()
    private val pPrevRect = RectF(); private val lPrevRect = RectF(); private val loPrevRect = RectF()
    private val pPlayRect = RectF(); private val lPlayRect = RectF(); private val loPlayRect = RectF()
    private val pNextRect = RectF(); private val lNextRect = RectF(); private val loNextRect = RectF()
    private val pRepeatRect = RectF(); private val lRepeatRect = RectF(); private val loRepeatRect = RectF()
    private val pInlineRect = RectF(); private val lInlineRect = RectF()
    private val pTabStripRect = RectF(); private val lTabStripRect = RectF()
    private var lCtrlScale = 0.82f
    private var loCtrlScale = 0.70f
    private var lActScale = 0.88f
    private var loActScale = 0.78f
    private var loShowChip = true
    private var lastTitleSp = -1f
    private var lastArtistSp = -1f
    private var lastNotifiedErrorSeq = 0
    private var lastTimeSp = -1f
    private var lastTitleBold = false
    private var titleNeedLayout = true
    private var artistNeedLayout = true
    private var lastPosText = ""
    private var lastDurText = ""

    private var artFor: String? = null
    private var currentArtBitmap: Bitmap? = null
    private var lastSongId: String? = null
    private var lastActionMask = -1
    private var resettingSeek = false
    private var seeking = false

    /**
     * Smooth looping horizontal marquee text that supports direct finger dragging when text overflows,
     * plus tap hit-testing that follows the live scroll offset (including per-segment artist taps).
     */
    @SuppressLint("ViewConstructor")
    class DraggableMarqueeTitle(ctx: Context) : View(ctx) {
        private val tp = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
        private val maskPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN) }
        private val touchSlop = android.view.ViewConfiguration.get(ctx).scaledTouchSlop.toFloat()
        private var textW = 0f
        private var offset = 0f
        private var dragging = false
        private var movedBeyondSlop = false
        private var downX = 0f
        private var downY = 0f
        private var lastTouchX = 0f
        private var autoPauseUntilMs = 0L
        private var lastMaskW = -1
        private var lastMaskLeftFade = false
        private var tickerAttached = false
        private var measuredSegments: List<TitleScrollMath.TextSegment> = emptyList()

        var text: String = ""
            set(v) {
                if (field == v) return
                field = v
                offset = 0f
                autoPauseUntilMs = SystemClock.uptimeMillis() + 1400L
                recalcWidth()
                updateTicker()
                invalidate()
            }
        var clickableSegments: List<String> = emptyList()
            set(v) {
                if (field == v) return
                field = v
                recalcWidth()
            }
        var onTapText: ((segmentIndex: Int) -> Unit)? = null
        var textSizeSp: Float = 22f
            set(v) {
                if (abs(field - v) < 0.05f) return
                field = v
                tp.textSize = v * resources.displayMetrics.scaledDensity
                recalcWidth()
                updateTicker()
                invalidate()
            }
        var fontWeight: Int = 700
            set(v) {
                if (field == v) return
                field = v
                tp.typeface = Fonts.weight(v, solid = false)
                if (App.sdk < 21) tp.isFakeBoldText = v >= 600
                recalcWidth()
                invalidate()
            }
        var bold: Boolean = true
            set(v) {
                if (field == v) return
                field = v
                val w = if (v) 700 else if (fontWeight >= 600) 500 else fontWeight
                tp.typeface = Fonts.weight(w, solid = false)
                if (App.sdk < 21) tp.isFakeBoldText = v
                recalcWidth()
                invalidate()
            }
        var textColor: Int = Color.WHITE
            set(v) {
                if (field == v) return
                field = v; tp.color = v; invalidate()
            }
        var centerWhenFits: Boolean = false
            set(v) {
                if (field == v) return
                field = v; invalidate()
            }
        var textShadow: Boolean = false
            set(v) {
                if (field == v) return
                field = v
                if (v) tp.setShadowLayer(dpf(3f), 0f, dpf(1f), 0x99000000.toInt())
                else tp.clearShadowLayer()
                invalidate()
            }
        var marqueeActive: Boolean = false
            set(v) {
                if (field == v) return
                field = v
                if (!v && !dragging) offset = 0f
                if (v) autoPauseUntilMs = maxOf(autoPauseUntilMs, SystemClock.uptimeMillis() + 900L)
                updateTicker()
                invalidate()
            }
        var dragEnabled: Boolean = false
        val canScroll: Boolean get() = width > 0 && textW > width + dpf(2f)

        private val loopGapPx get() = dpf(48f)
        private val loopSpanPx get() = textW + loopGapPx

        private val tick: (Float) -> Boolean = { dt ->
            if (!isShown || !marqueeActive || !canScroll) {
                tickerAttached = false
                false
            } else {
                if (!dragging && SystemClock.uptimeMillis() >= autoPauseUntilMs) {
                    val prev = offset
                    val next = TitleScrollMath.wrapOffset(offset + dpf(36f) * dt, loopSpanPx)
                    // Brief natural pause whenever the loop returns to the start
                    if (prev > loopSpanPx * 0.8f && next < loopSpanPx * 0.2f) {
                        offset = 0f
                        autoPauseUntilMs = SystemClock.uptimeMillis() + 1400L
                    } else {
                        offset = next
                    }
                    invalidate()
                }
                true
            }
        }

        init {
            tp.textSize = textSizeSp * resources.displayMetrics.scaledDensity
            tp.typeface = Fonts.weight(fontWeight, solid = false)
            if (App.sdk < 21) tp.isFakeBoldText = bold
        }

        private fun recalcWidth() {
            textW = if (text.isEmpty()) 0f else tp.measureText(text)
            if (!canScroll) offset = 0f
            if (clickableSegments.isEmpty() || text.isEmpty()) {
                measuredSegments = emptyList()
            } else {
                val out = ArrayList<TitleScrollMath.TextSegment>(clickableSegments.size)
                var cursor = 0
                clickableSegments.forEachIndexed { idx, name ->
                    if (name.isNotEmpty()) {
                        val pos = text.indexOf(name, cursor)
                        if (pos >= 0) {
                            val startX = if (pos == 0) 0f else tp.measureText(text, 0, pos)
                            val endX = tp.measureText(text, 0, pos + name.length)
                            out.add(TitleScrollMath.TextSegment(startX, endX, idx))
                            cursor = pos + name.length
                        }
                    }
                }
                measuredSegments = out
            }
        }

        private fun updateTicker() {
            val want = windowToken != null && isShown && marqueeActive && canScroll
            if (want && !tickerAttached) {
                tickerAttached = true
                Ticker.add(tick)
            } else if (!want && tickerAttached) {
                tickerAttached = false
                Ticker.remove(tick)
            }
        }

        override fun onAttachedToWindow() { super.onAttachedToWindow(); updateTicker() }
        override fun onDetachedFromWindow() { tickerAttached = false; Ticker.remove(tick); super.onDetachedFromWindow() }
        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) { super.onSizeChanged(w, h, oldw, oldh); updateTicker() }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val w = MeasureSpec.getSize(widthMeasureSpec)
            val fm = tp.fontMetrics
            val naturalH = (fm.descent - fm.ascent + dpf(4f)).roundToInt().coerceAtLeast(dp(18))
            val h = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.AT_MOST) {
                min(naturalH, MeasureSpec.getSize(heightMeasureSpec))
            } else naturalH
            setMeasuredDimension(w, h)
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(ev: MotionEvent): Boolean {
            val allowDrag = dragEnabled && canScroll
            val allowTap = onTapText != null
            if (!allowDrag && !allowTap) return false
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = ev.x
                    downY = ev.y
                    lastTouchX = ev.x
                    movedBeyondSlop = false
                    dragging = false
                    if (allowDrag && !allowTap) {
                        dragging = true
                        autoPauseUntilMs = Long.MAX_VALUE
                        parent?.requestDisallowInterceptTouchEvent(true)
                    }
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    val totalDx = ev.x - downX
                    val totalDy = ev.y - downY
                    if (!movedBeyondSlop && hypot(totalDx, totalDy) > touchSlop) {
                        movedBeyondSlop = true
                        if (allowDrag && abs(totalDx) >= abs(totalDy)) {
                            dragging = true
                            lastTouchX = ev.x
                            autoPauseUntilMs = Long.MAX_VALUE
                            parent?.requestDisallowInterceptTouchEvent(true)
                        }
                    }
                    if (dragging) {
                        val dx = ev.x - lastTouchX
                        lastTouchX = ev.x
                        offset = TitleScrollMath.wrapOffset(offset - dx, loopSpanPx)
                        invalidate()
                    }
                    return true
                }
                MotionEvent.ACTION_UP -> {
                    if (dragging) {
                        dragging = false
                        autoPauseUntilMs = SystemClock.uptimeMillis() + TitleScrollMath.RESUME_DELAY_MS
                        parent?.requestDisallowInterceptTouchEvent(false)
                        updateTicker()
                    } else if (!movedBeyondSlop && allowTap) {
                        val edgeSlop = if (canScroll) dpf(6f) else dpf(16f)
                        val contentX = TitleScrollMath.resolveContentX(
                            touchX = ev.x,
                            viewW = width.toFloat(),
                            textW = textW,
                            offset = offset,
                            loopSpan = loopSpanPx,
                            canScroll = canScroll,
                            centerWhenFits = centerWhenFits,
                            edgeSlopPx = edgeSlop,
                        )
                        if (contentX >= 0f) {
                            val segIdx = TitleScrollMath.hitSegmentIndex(contentX, measuredSegments, dpf(8f))
                            onTapText?.invoke(segIdx)
                        }
                    }
                    movedBeyondSlop = false
                    return true
                }
                MotionEvent.ACTION_CANCEL -> {
                    if (dragging) {
                        dragging = false
                        autoPauseUntilMs = SystemClock.uptimeMillis() + TitleScrollMath.RESUME_DELAY_MS
                        parent?.requestDisallowInterceptTouchEvent(false)
                        updateTicker()
                    }
                    movedBeyondSlop = false
                    return true
                }
            }
            return false
        }

        override fun onDraw(canvas: Canvas) {
            if (text.isEmpty() || width <= 0 || height <= 0) return
            val fm = tp.fontMetrics
            val baseline = (height - (fm.descent + fm.ascent)) / 2f
            if (!canScroll) {
                val drawX = if (centerWhenFits) ((width - textW) * 0.5f).coerceAtLeast(0f) else 0f
                canvas.drawText(text, drawX, baseline, tp)
                return
            }
            val w = width.toFloat(); val h = height.toFloat()
            val x1 = -offset
            val x2 = x1 + loopSpanPx
            if (App.sdk <= 28 || !Prefs.blur) {
                val sc = canvas.save()
                canvas.clipRect(0f, 0f, w, h)
                canvas.drawText(text, x1, baseline, tp)
                if (x2 < w) canvas.drawText(text, x2, baseline, tp)
                canvas.restoreToCount(sc)
                return
            }
            val showLeftFade = offset > dpf(1f)
            @Suppress("DEPRECATION")
            val sc = canvas.saveLayer(0f, 0f, w, h, null, Canvas.ALL_SAVE_FLAG)
            canvas.drawText(text, x1, baseline, tp)
            if (x2 < w) canvas.drawText(text, x2, baseline, tp)
            if (lastMaskW != width || lastMaskLeftFade != showLeftFade) {
                lastMaskW = width; lastMaskLeftFade = showLeftFade
                val edge = (dpf(14f) / w).coerceIn(0.02f, 0.25f)
                maskPaint.shader = if (showLeftFade) {
                    LinearGradient(
                        0f, 0f, w, 0f,
                        intArrayOf(Color.TRANSPARENT, Color.BLACK, Color.BLACK, Color.TRANSPARENT),
                        floatArrayOf(0f, edge, 1f - edge, 1f),
                        Shader.TileMode.CLAMP
                    )
                } else {
                    LinearGradient(
                        0f, 0f, w, 0f,
                        intArrayOf(Color.BLACK, Color.BLACK, Color.TRANSPARENT),
                        floatArrayOf(0f, 1f - edge, 1f),
                        Shader.TileMode.CLAMP
                    )
                }
            }
            canvas.drawRect(0f, 0f, w, h, maskPaint)
            canvas.restoreToCount(sc)
        }
    }

    /** Soft top-to-bottom reveal curtain used after a lyrics loading spinner finishes. */
    private inner class TopDownRevealBox : FrameLayout(main) {
        private var revealP = 0f
        private val maskPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN) }
        private val spring = Spring(0f, Motion.effectsSlow) { v ->
            revealP = v.coerceIn(0f, 1f)
            invalidate()
        }

        fun startReveal() {
            revealP = 0f
            spring.snapTo(0f)
            spring.animateTo(1f, Motion.effectsSlow)
        }

        override fun dispatchDraw(canvas: Canvas) {
            if (revealP >= 0.992f || height <= 0 || width <= 0) {
                super.dispatchDraw(canvas)
                return
            }
            val w = width.toFloat()
            val viewH = sheetScroll.height.takeIf { it > 0 }?.toFloat() ?: height.toFloat()
            val curTop = sheetScroll.scrollY.toFloat().coerceAtLeast(0f)
            val fadeBand = dpf(64f)
            val edgeY = curTop + revealP * (viewH + fadeBand)
            @Suppress("DEPRECATION")
            val sc = canvas.saveLayer(0f, curTop, w, (curTop + viewH).coerceAtMost(height.toFloat()), null, Canvas.ALL_SAVE_FLAG)
            super.dispatchDraw(canvas)
            maskPaint.shader = LinearGradient(
                0f, (edgeY - fadeBand).coerceAtLeast(0f), 0f, edgeY.coerceAtLeast(1f),
                intArrayOf(Color.BLACK, Color.TRANSPARENT),
                floatArrayOf(0f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawRect(0f, curTop, w, (curTop + viewH).coerceAtMost(height.toFloat()), maskPaint)
            canvas.restoreToCount(sc)
        }
    }

    private class RoundedClipFrame(ctx: android.content.Context) : FrameLayout(ctx) {
        var cornerRadius = 0f
            set(v) { if (abs(field - v) > 0.25f) { field = v; invalidate() } }
        private val clip = Path()
        private val rect = RectF()
        override fun dispatchDraw(canvas: Canvas) {
            if (cornerRadius > 0.5f && App.sdk >= 18) {
                clip.reset()
                rect.set(0f, 0f, width.toFloat(), height.toFloat())
                clip.addRoundRect(rect, cornerRadius, cornerRadius, Path.Direction.CW)
                val s = canvas.save()
                try { canvas.clipPath(clip) } catch (_: Throwable) { }
                super.dispatchDraw(canvas)
                canvas.restoreToCount(s)
            } else super.dispatchDraw(canvas)
        }
    }

    /**
     * Full-bleed edge-to-edge artwork with 3-tier optical watercolor bleed ("Solid" jacket theme).
     * Centered at the EXACT same optical center as Material's jacket (never pushed too high),
     * pre-composited strictly off-thread (ZERO main-thread compose stalls!), and crossfaded smoothly
     * across track changes without snapping to blur or dropping a frame.
     */
    private inner class FullBleedArtView : View(main) {
        private var bmp: Bitmap? = null
        private var tiers: SolidBleed.Tiers? = null
        private var cachedSharpComposite: Bitmap? = null
        private var cachedBlurComposite: Bitmap? = null
        private var prevSharpComposite: Bitmap? = null
        private var prevBlurComposite: Bitmap? = null
        private var loadGen = 0
        private var pendingCrossfade = false
        private var fadeP = 1f
        private val fadeSpring = Spring(1f, Motion.effectsSlow) { v ->
            fadeP = v.coerceIn(0f, 1f)
            if (fadeP >= 0.995f) recyclePrev()
            invalidate()
        }
        private var visualAlpha = 0f
        private var centerXFrac = 0.5f
        private var centerYFrac = 0.34f
        private var landFrac = 0f
        private var ambientScale = 1f
        private var sharpScale = 1f
        private var pivotScreenX = 0f
        private var pivotScreenY = 0f
        private var blurDissolve = 0f

        private val bmpPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val dstRect = RectF()
        private var cacheKeyW = -1
        private var cacheKeyH = -1
        private var cacheKeyLand = false
        private var cacheDirty = true
        private var composeGen = 0
        private var composingInFlight = false

        private fun recycleTiers(t: SolidBleed.Tiers?) {
            t ?: return
            if (t.soft != null && !t.soft.isRecycled) t.soft.recycle()
            if (t.mid != null && t.mid !== t.soft && !t.mid.isRecycled) t.mid.recycle()
            if (t.deep != null && t.deep !== t.mid && t.deep !== t.soft && !t.deep.isRecycled) t.deep.recycle()
        }

        private fun recyclePrev() {
            val ps = prevSharpComposite
            val pb = prevBlurComposite
            prevSharpComposite = null
            prevBlurComposite = null
            if (ps != null && ps !== cachedSharpComposite && ps !== cachedBlurComposite && !ps.isRecycled) ps.recycle()
            if (pb != null && pb !== ps && pb !== cachedSharpComposite && pb !== cachedBlurComposite && !pb.isRecycled) pb.recycle()
        }

        fun releaseCaches() {
            loadGen++
            composeGen++
            composingInFlight = false
            pendingCrossfade = false
            val b1 = cachedBlurComposite
            val b2 = cachedSharpComposite
            val oldT = tiers
            bmp = null
            tiers = null
            cachedBlurComposite = null
            cachedSharpComposite = null
            recyclePrev()
            cacheDirty = true
            recycleTiers(oldT)
            if (b1 != null && !b1.isRecycled) b1.recycle()
            if (b2 != null && b2 !== b1 && !b2.isRecycled) b2.recycle()
        }

        fun clearBitmap() {
            releaseCaches()
            invalidate()
        }

        fun setBitmap(b: Bitmap, isUpgrade: Boolean = false, allowCrossfade: Boolean = true) {
            if (bmp === b && (cachedSharpComposite != null || composingInFlight)) return
            loadGen++
            composeGen++
            composingInFlight = false
            bmp = b
            val oldT = tiers
            tiers = null
            recycleTiers(oldT)
            cacheDirty = true
            if (!allowCrossfade) {
                recyclePrev()
                pendingCrossfade = false
            } else if (!isUpgrade && cachedSharpComposite != null) {
                // Keep the currently visible sharp & ambient composites untouched on GPU while the new track
                // prepares tiers + composes completely off-thread (zero UI-thread stall, zero snap to blur!).
                pendingCrossfade = true
            } else if (!isUpgrade) {
                pendingCrossfade = false
            }
            val refW = this@PlayerView.width.takeIf { it > 0 } ?: width
            val refH = this@PlayerView.height.takeIf { it > 0 } ?: height
            if (refW > 0 && refH > 0) {
                launchAsyncCompose(b, refW, refH, landFrac >= 0.5f, crossfade = pendingCrossfade)
            }
            invalidate()
        }

        fun update(
            alpha: Float,
            cxFrac: Float,
            cyFrac: Float,
            landFrac: Float,
            ambScale: Float,
            shpScale: Float,
            pivX: Float,
            pivY: Float,
            blurP: Float,
        ) {
            val a = alpha.coerceIn(0f, 1f)
            val cxf = cxFrac.coerceIn(0.10f, 0.90f)
            val cyf = cyFrac.coerceIn(0.15f, 0.70f)
            val lf = landFrac.coerceIn(0f, 1f)
            val aSc = ambScale.coerceIn(1f, 1.25f)
            val sSc = shpScale.coerceIn(0.10f, 1.25f)
            val bp = blurP.coerceIn(0f, 1f)
            val changed = abs(a - visualAlpha) > 0.003f || abs(cxf - centerXFrac) > 0.004f ||
                abs(cyf - centerYFrac) > 0.004f || abs(lf - this.landFrac) > 0.01f ||
                abs(aSc - ambientScale) > 0.002f || abs(sSc - sharpScale) > 0.002f ||
                abs(pivX - pivotScreenX) > 0.5f || abs(pivY - pivotScreenY) > 0.5f || abs(bp - blurDissolve) > 0.004f
            if (!changed) return
            visualAlpha = a; centerXFrac = cxf; centerYFrac = cyf; this.landFrac = lf
            ambientScale = aSc; sharpScale = sSc; pivotScreenX = pivX; pivotScreenY = pivY; blurDissolve = bp
            visibility = if (a > 0.005f) View.VISIBLE else View.GONE
            invalidate()
        }

        private fun launchAsyncCompose(cur: Bitmap, refW: Int, refH: Int, isL: Boolean, crossfade: Boolean) {
            if (cur.isRecycled || refW <= 0 || refH <= 0) return
            cacheKeyW = refW; cacheKeyH = refH; cacheKeyLand = isL
            cacheDirty = false
            composingInFlight = true

            val maxShort = if (App.sdk >= 29) 720f else if (App.sdk >= 21) 540f else 420f
            val down = (maxShort / min(refW, refH).coerceAtLeast(1)).coerceAtMost(1f)
            val cw = (refW * down).roundToInt().coerceAtLeast(64)
            val ch = (refH * down).roundToInt().coerceAtLeast(64)
            val cxf = centerXFrac
            val cyf = centerYFrac
            val existingTiers = tiers
            val myGen = ++composeGen
            val myLoadGen = loadGen

            App.bg({
                val useTiers = existingTiers ?: SolidBleed.prepareTiers(cur)
                val pair = SolidBleed.compose(cur, useTiers, cw, ch, cxf, cyf, isL)
                Triple(useTiers, existingTiers == null, pair)
            }) { r ->
                val res = r.getOrNull()
                if (myGen != composeGen || myLoadGen != loadGen) {
                    if (res != null) {
                        if (res.second) recycleTiers(res.first)
                        res.third?.let { (b, s) ->
                            if (!b.isRecycled) b.recycle()
                            if (s !== b && !s.isRecycled) s.recycle()
                        }
                    }
                    return@bg
                }
                composingInFlight = false
                if (res == null || res.third == null) return@bg
                if (res.second) {
                    val oldT = tiers
                    tiers = res.first
                    if (oldT !== res.first) recycleTiers(oldT)
                }
                val (newBlur, newSharp) = res.third!!
                val oldBlur = cachedBlurComposite
                val oldSharp = cachedSharpComposite
                if (crossfade && oldSharp != null && !oldSharp.isRecycled) {
                    recyclePrev()
                    prevBlurComposite = oldBlur ?: oldSharp
                    prevSharpComposite = oldSharp
                    cachedBlurComposite = newBlur
                    cachedSharpComposite = newSharp
                    pendingCrossfade = false
                    fadeP = 0f
                    fadeSpring.snapTo(0f)
                    fadeSpring.animateTo(1f, Motion.effectsSlow) { recyclePrev() }
                    if (solidSkipBlurP > 0.01f) {
                        solidSkipBlurSpring.animateTo(0f, Motion.effectsSlow)
                    }
                } else {
                    cachedBlurComposite = newBlur
                    cachedSharpComposite = newSharp
                    if (oldBlur != null && oldBlur !== prevBlurComposite && oldBlur !== prevSharpComposite && !oldBlur.isRecycled) oldBlur.recycle()
                    if (oldSharp != null && oldSharp !== oldBlur && oldSharp !== prevBlurComposite && oldSharp !== prevSharpComposite && !oldSharp.isRecycled) oldSharp.recycle()
                    if (prevSharpComposite == null) {
                        fadeP = 1f
                        fadeSpring.snapTo(1f)
                    }
                }
                invalidate()
            }
        }

        private fun ensureComposite(refW: Int, refH: Int, isL: Boolean) {
            val dimsChanged = cacheKeyW != refW || cacheKeyH != refH || cacheKeyLand != isL
            if (!cacheDirty && !dimsChanged && (cachedSharpComposite != null || composingInFlight)) return
            val cur = bmp ?: return
            if (cur.isRecycled || refW <= 0 || refH <= 0) return
            launchAsyncCompose(cur, refW, refH, isL, crossfade = pendingCrossfade && !dimsChanged)
        }

        override fun onDraw(canvas: Canvas) {
            if (visualAlpha <= 0.005f) return
            val refW = this@PlayerView.width.takeIf { it > 0 } ?: width
            val refH = this@PlayerView.height.takeIf { it > 0 } ?: height
            if (refW <= 0 || refH <= 0) return
            val isL = landFrac >= 0.5f
            ensureComposite(refW, refH, isL)
            val sharp = cachedSharpComposite
            val blurred = cachedBlurComposite ?: sharp
            val prevSharp = prevSharpComposite
            val prevBlur = prevBlurComposite ?: prevSharp
            if (sharp == null && prevSharp == null) return

            dstRect.set(0f, 0f, refW.toFloat(), refH.toFloat())
            val origCX = refW * centerXFrac
            val origCY = refH * centerYFrac
            val sharpShare = (1f - blurDissolve).coerceIn(0f, 1f)
            val crossfading = prevSharp != null && !prevSharp.isRecycled && fadeP < 0.995f

            // 1) Pure ambient edge-stretched wash: ALWAYS >= 1.0x centered in PlayerView space -> zero side seams!
            if (blurDissolve > 0.005f || sharpScale < 0.995f) {
                canvas.save()
                canvas.translate(-backdropClip.left.toFloat(), -backdropClip.top.toFloat())
                canvas.scale(ambientScale, ambientScale, origCX, origCY)
                if (crossfading && prevBlur != null && !prevBlur.isRecycled) {
                    bmpPaint.alpha = (visualAlpha * 255f).roundToInt().coerceIn(0, 255)
                    canvas.drawBitmap(prevBlur, null, dstRect, bmpPaint)
                }
                if (blurred != null && !blurred.isRecycled) {
                    bmpPaint.alpha = (visualAlpha * fadeP * 255f).roundToInt().coerceIn(0, 255)
                    canvas.drawBitmap(blurred, null, dstRect, bmpPaint)
                }
                canvas.restore()
            }

            // 2) Full 4-tier sharp composite: tracks ArtView's exact (pivotScreenX, pivotScreenY, sharpScale) with 100% opaque crossfade!
            if (sharpShare > 0.005f) {
                canvas.save()
                canvas.translate(-backdropClip.left.toFloat(), -backdropClip.top.toFloat())
                canvas.translate(pivotScreenX - origCX, pivotScreenY - origCY)
                canvas.scale(sharpScale, sharpScale, origCX, origCY)
                if (crossfading) {
                    bmpPaint.alpha = (visualAlpha * sharpShare * 255f).roundToInt().coerceIn(0, 255)
                    canvas.drawBitmap(prevSharp!!, null, dstRect, bmpPaint)
                }
                if (sharp != null && !sharp.isRecycled) {
                    bmpPaint.alpha = (visualAlpha * fadeP * sharpShare * 255f).roundToInt().coerceIn(0, 255)
                    canvas.drawBitmap(sharp, null, dstRect, bmpPaint)
                }
                canvas.restore()
            }
        }
    }

    private inner class ScrimView : View(main) {
        private val p = Paint()
        private val topVigPaint = Paint()
        private val landCtrlPaint = Paint()
        private val dimPaint = Paint()
        private var grad: LinearGradient? = null
        private var topVigGrad: LinearGradient? = null
        private var landCtrlGrad: LinearGradient? = null
        private var lastLandCtrlH = 0
        private var lastLandCtrlDark = true
        private var lastW = 0
        private var lastH = 0
        private var lastSolidBucket = -1
        private var lastLandFlag = false
        private var cTop = 0; private var cMid = 0; private var cBot = 0
        private var solidMidTint = 0xFF1A1418.toInt()
        private var solidBotTint = 0xFF120E10.toInt()
        private var solidFrac = 0f
        private var evFrac = 0f
        private var landFrac = 0f
        private var landDrawerFrac = 0f
        private var coverMode = false
        private var coverDrawerFrac = 0f
        private var lastCoverMode = false
        private var lastCoverBucket = -1
        private var dimFrac = 0f
        private var curFrostDark: Bitmap? = null
        private var curFrostLight: Bitmap? = null
        private var prevFrostDark: Bitmap? = null
        private var prevFrostLight: Bitmap? = null
        private var frostFade = 1f
        private val frostPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val frostMtx = Matrix()
        private val frostSpring = Spring(1f, Motion.effectsSlow) { v ->
            frostFade = v.coerceIn(0f, 1f)
            if (evFrac > 0.01f) invalidate()
        }

        fun clearFrost() {
            val d1 = curFrostDark; val l1 = curFrostLight
            val d2 = prevFrostDark; val l2 = prevFrostLight
            curFrostDark = null; curFrostLight = null
            prevFrostDark = null; prevFrostLight = null
            if (d1 != null && !d1.isRecycled) d1.recycle()
            if (l1 != null && l1 !== d1 && !l1.isRecycled) l1.recycle()
            if (d2 != null && d2 !== d1 && !d2.isRecycled) d2.recycle()
            if (l2 != null && l2 !== l1 && l2 !== d2 && !l2.isRecycled) l2.recycle()
        }

        fun setFrostPair(pair: Pair<Bitmap, Bitmap>?) {
            if (pair == null) return
            val (dBmp, lBmp) = pair
            if (curFrostDark == null && curFrostLight == null) {
                curFrostDark = dBmp; curFrostLight = lBmp
                prevFrostDark = null; prevFrostLight = null
                frostFade = 1f; frostSpring.snapTo(1f)
                if (evFrac > 0.01f) invalidate()
                return
            }
            if (frostFade >= 0.96f) {
                val oldPd = prevFrostDark; val oldPl = prevFrostLight
                prevFrostDark = curFrostDark
                prevFrostLight = curFrostLight
                if (oldPd != null && oldPd !== prevFrostDark && !oldPd.isRecycled) oldPd.recycle()
                if (oldPl != null && oldPl !== prevFrostLight && !oldPl.isRecycled) oldPl.recycle()
            } else {
                val dropD = curFrostDark; val dropL = curFrostLight
                if (dropD != null && dropD !== prevFrostDark && !dropD.isRecycled) dropD.recycle()
                if (dropL != null && dropL !== prevFrostLight && !dropL.isRecycled) dropL.recycle()
            }
            curFrostDark = dBmp; curFrostLight = lBmp
            frostFade = 0f
            frostSpring.snapTo(0f)
            frostSpring.animateTo(1f, Motion.effectsSlow) {
                val oldPd = prevFrostDark; val oldPl = prevFrostLight
                prevFrostDark = null; prevFrostLight = null
                if (oldPd != null && oldPd !== curFrostDark && !oldPd.isRecycled) oldPd.recycle()
                if (oldPl != null && oldPl !== curFrostLight && !oldPl.isRecycled) oldPl.recycle()
            }
            if (evFrac > 0.01f) invalidate()
        }

        private fun drawFrostCenterCrop(canvas: Canvas, b: Bitmap, w: Float, h: Float, alphaFrac: Float) {
            if (b.isRecycled || b.width <= 0 || b.height <= 0 || alphaFrac <= 0.004f) return
            val sc = maxOf(w / b.width.toFloat(), h / b.height.toFloat())
            frostMtx.reset()
            frostMtx.postScale(sc, sc)
            frostMtx.postTranslate((w - b.width * sc) * 0.5f, (h - b.height * sc) * 0.45f)
            frostPaint.alpha = (alphaFrac.coerceIn(0f, 1f) * 255f).roundToInt().coerceIn(0, 255)
            canvas.drawBitmap(b, frostMtx, frostPaint)
        }

        fun setColors(top: Int, mid: Int, bot: Int, solidMid: Int = mid, solidBot: Int = bot) {
            if (cTop == top && cMid == mid && cBot == bot && solidMidTint == solidMid && solidBotTint == solidBot) return
            cTop = top; cMid = mid; cBot = bot; solidMidTint = solidMid; solidBotTint = solidBot
            grad = null; invalidate()
        }

        fun setArtTheme(solidF: Float, evF: Float, landF: Float = landFrac, landDrawerF: Float = landDrawerFrac) {
            val cf = solidF.coerceIn(0f, 1f)
            val ce = evF.coerceIn(0f, 1f)
            val cl = landF.coerceIn(0f, 1f)
            val cld = landDrawerF.coerceIn(0f, 1f)
            val gradChanged = abs(cf - solidFrac) > 0.004f || abs(ce - evFrac) > 0.004f || abs(cl - landFrac) > 0.10f
            val drawerChanged = abs(cld - landDrawerFrac) > 0.004f
            if (gradChanged || drawerChanged) {
                solidFrac = cf; evFrac = ce; landFrac = cl; landDrawerFrac = cld
                if (gradChanged) grad = null
                invalidate()
            }
        }

        fun setCoverMode(active: Boolean, drawerF: Float) {
            val cd = drawerF.coerceIn(0f, 1f)
            if (coverMode != active || abs(cd - coverDrawerFrac) > 0.008f) {
                coverMode = active
                coverDrawerFrac = cd
                grad = null
                invalidate()
            }
        }

        fun setDim(f: Float) {
            val c = f.coerceIn(0f, 1f)
            if (abs(c - dimFrac) > 0.002f) { dimFrac = c; invalidate() }
        }

        override fun onDraw(canvas: Canvas) {
            if (height <= 0 || width <= 0) return
            val w = width.toFloat(); val h = height.toFloat()
            if (coverMode) {
                val coverBucket = (coverDrawerFrac * 40f).roundToInt()
                if (grad == null || lastW != width || lastH != height || !lastCoverMode || lastCoverBucket != coverBucket) {
                    lastW = width; lastH = height; lastCoverMode = true; lastCoverBucket = coverBucket
                    val df = coverDrawerFrac
                    // Keep the upper full-bleed cover vivid while deepening smoothly over the bottom-packed controls (and full screen when Lyrics/Queue/Related opens)
                    val aTop = lerp(0.26f, 0.78f, df)
                    val aUpper = lerp(0.10f, 0.78f, df)
                    val aMid = lerp(0.56f, 0.82f, df)
                    val aBot = lerp(0.78f, 0.88f, df)
                    grad = LinearGradient(
                        0f, 0f, 0f, h,
                        intArrayOf(
                            ColorMath.withAlpha(Color.BLACK, aTop),
                            ColorMath.withAlpha(Color.BLACK, aUpper),
                            ColorMath.withAlpha(Color.BLACK, aMid),
                            ColorMath.withAlpha(Color.BLACK, aBot),
                        ),
                        floatArrayOf(0f, 0.24f, 0.50f, 1f),
                        Shader.TileMode.CLAMP,
                    )
                    p.shader = grad
                    topVigGrad = null
                }
                canvas.drawRect(0f, 0f, w, h, p)
                if (dimFrac > 0.002f) {
                    dimPaint.color = ColorMath.withAlpha(Color.BLACK, dimFrac * 0.22f)
                    canvas.drawRect(0f, 0f, w, h, dimPaint)
                }
                return
            }
            val solidBucket = (solidFrac * 60f).roundToInt()
            val isL = landFrac >= 0.5f
            if (grad == null || lastW != width || lastH != height || lastCoverMode || lastSolidBucket != solidBucket || lastLandFlag != isL) {
                lastW = width; lastH = height; lastCoverMode = false; lastSolidBucket = solidBucket; lastLandFlag = isL
                val sf = solidFrac
                if (sf <= 0.005f) {
                    grad = LinearGradient(0f, 0f, 0f, h, intArrayOf(cTop, cMid, cBot), floatArrayOf(0f, 0.52f, 1f), Shader.TileMode.CLAMP)
                    topVigGrad = null
                } else if (isL) {
                    val c0 = ColorMath.blend(cTop, 0x00000000, sf)
                    val c1 = ColorMath.blend(cMid, ColorMath.withAlpha(solidMidTint, 0.78f), sf)
                    val c2 = ColorMath.blend(cBot, ColorMath.withAlpha(solidBotTint, 0.94f), sf)
                    grad = LinearGradient(0f, 0f, w, 0f, intArrayOf(c0, c0, c1, c2), floatArrayOf(0f, 0.30f, 0.56f, 1f), Shader.TileMode.CLAMP)
                    topVigGrad = LinearGradient(
                        0f, 0f, 0f, (Insets.top + dp(72)).toFloat().coerceAtMost(h * 0.35f),
                        intArrayOf(ColorMath.withAlpha(Color.BLACK, 0.44f * sf), Color.TRANSPARENT),
                        floatArrayOf(0f, 1f),
                        Shader.TileMode.CLAMP,
                    )
                } else {
                    val sTop = ColorMath.blend(cTop, ColorMath.withAlpha(Color.BLACK, 0.16f), sf)
                    val sClr = ColorMath.blend(cTop, 0x00000000, sf)
                    val sMidClr = ColorMath.blend(cMid, 0x00000000, sf)
                    val sEdge = ColorMath.blend(cMid, ColorMath.withAlpha(solidMidTint, 0.40f), sf)
                    val sLow = ColorMath.blend(cBot, ColorMath.withAlpha(solidMidTint, 0.66f), sf)
                    val sBot = ColorMath.blend(cBot, ColorMath.withAlpha(solidBotTint, 0.82f), sf)
                    grad = LinearGradient(
                        0f, 0f, 0f, h,
                        intArrayOf(sTop, sClr, sMidClr, sEdge, sLow, sBot),
                        floatArrayOf(0f, 0.11f, 0.46f, 0.62f, 0.78f, 1f),
                        Shader.TileMode.CLAMP,
                    )
                    topVigGrad = null
                }
                p.shader = grad
                topVigPaint.shader = topVigGrad
            }
            val baseScrimA = ((1f - evFrac) * 255f).roundToInt().coerceIn(0, 255)
            if (baseScrimA > 0) {
                p.alpha = baseScrimA
                canvas.drawRect(0f, 0f, w, h, p)
                p.alpha = 255
                if (topVigGrad != null) {
                    topVigPaint.alpha = baseScrimA
                    canvas.drawRect(0f, 0f, w, (Insets.top + dp(72)).toFloat().coerceAtMost(h * 0.35f), topVigPaint)
                    topVigPaint.alpha = 255
                }
            }
            if (evFrac > 0.01f) {
                // Anchor blurred backdrop, 1px micro-grain shader, and dot field strictly to fixed root PlayerView coordinates (0, 0, fullW, fullH)
                // so the grain & dots NEVER slide, zoom, or swim while backdropClip expands/collapses into the mini bar!
                val isDark = sch.dark
                val fullW = (this@PlayerView.width.takeIf { it > 0 } ?: width).toFloat()
                val fullH = (this@PlayerView.height.takeIf { it > 0 } ?: height).toFloat()
                val saveEv = canvas.save()
                canvas.translate(-backdropClip.left.toFloat(), -backdropClip.top.toFloat())
                val cf = if (isDark) curFrostDark else curFrostLight
                val pf = if (isDark) prevFrostDark else prevFrostLight
                val hasFrost = cf != null && !cf.isRecycled
                if (hasFrost) {
                    if (pf != null && !pf.isRecycled && frostFade < 0.995f) {
                        drawFrostCenterCrop(canvas, pf, fullW, fullH, evFrac)
                        drawFrostCenterCrop(canvas, cf!!, fullW, fullH, evFrac * frostFade)
                    } else {
                        drawFrostCenterCrop(canvas, cf!!, fullW, fullH, evFrac)
                    }
                }
                val noBackdrop = !hasFrost && bg.drawable == null && bg2.drawable == null
                NothingAtmosphere.draw(
                    canvas, 0f, 0f, fullW, fullH, evFrac,
                    fallbackGlow = noBackdrop,
                    hasFrostedBitmap = hasFrost,
                    dark = isDark,
                )
                NothingDotField.draw(canvas, fullW, fullH, dark = isDark, strength = evFrac)
                canvas.restoreToCount(saveEv)
            }
            val landCtrlA = LandscapeControlsScrimMath.scrimAlpha(landFrac, landDrawerFrac)
            if (landCtrlA > 0.004f) {
                val isDark = sch.dark
                val gradTop = h * 0.28f
                if (landCtrlGrad == null || lastLandCtrlH != height || lastLandCtrlDark != isDark) {
                    lastLandCtrlH = height
                    lastLandCtrlDark = isDark
                    val baseCol = if (isDark) Color.BLACK else 0xFFF2F2F2.toInt()
                    landCtrlGrad = LinearGradient(
                        0f, gradTop, 0f, h,
                        intArrayOf(
                            Color.TRANSPARENT,
                            ColorMath.withAlpha(baseCol, if (isDark) 0.48f else 0.56f),
                            ColorMath.withAlpha(baseCol, if (isDark) 0.84f else 0.88f),
                        ),
                        floatArrayOf(0f, 0.50f, 1f),
                        Shader.TileMode.CLAMP,
                    )
                    landCtrlPaint.shader = landCtrlGrad
                }
                landCtrlPaint.alpha = (landCtrlA * 255f).roundToInt().coerceIn(0, 255)
                canvas.drawRect(0f, gradTop, w, h, landCtrlPaint)
                landCtrlPaint.alpha = 255
            }
            if (dimFrac > 0.004f) {
                dimPaint.color = ColorMath.withAlpha(Color.BLACK, (if (sch.dark) 0.30f else 0.14f) * dimFrac)
                canvas.drawRect(0f, 0f, w, h, dimPaint)
            }
        }
    }

    /**
     * Nothing OS / NThing-UI / vibe-nothing-ui-design modular hardware enclosure framing the jacket in Everything mode:
     * matte #0E0E0E plinth covering the sparse background dot grid + 1dp precision bezel + 4 industrial corner brackets
     * + top-right live Signal Red LED (#D71921) + bottom 5-dot Glyph telemetry bar.
     */
    private fun resolveCoverSwipeLabel(dir: Int): String {
        val q = Player.queue
        val idx = Player.index
        return if (dir < 0) {
            q.getOrNull(idx + 1)?.title?.takeIf { it.isNotBlank() } ?: "次の曲"
        } else {
            if (Player.position > 3000L || idx <= 0) "最初から再生"
            else q.getOrNull(idx - 1)?.title?.takeIf { it.isNotBlank() } ?: "前の曲"
        }
    }

    private fun resetCoverSwipe(animate: Boolean) {
        coverSwipeCommitted = false
        if (animate) {
            coverSwipeTxSpring.snapTo(coverSwipeTx); coverSwipeTxSpring.animateTo(0f, Motion.liquid)
            coverSwipePullSpring.snapTo(coverSwipePull); coverSwipePullSpring.animateTo(0f, Motion.liquid)
            coverSwipeAlphaSpring.snapTo(coverSwipeAlpha); coverSwipeAlphaSpring.animateTo(1f, Motion.effectsDefault)
            coverSwipeCueVisSpring.snapTo(coverSwipeCueVisP); coverSwipeCueVisSpring.animateTo(0f, Motion.effectsFast) {
                coverSwipeDir = 0
            }
            coverSwipeCueCommitSpring.snapTo(coverSwipeCueCommitP); coverSwipeCueCommitSpring.animateTo(0f, Motion.spatialFast)
        } else {
            coverSwipeTx = 0f; coverSwipePull = 0f; coverSwipeAlpha = 1f; coverSwipeDir = 0
            coverSwipeCueVisP = 0f; coverSwipeCueCommitP = 0f
            coverSwipeTxSpring.snapTo(0f); coverSwipePullSpring.snapTo(0f); coverSwipeAlphaSpring.snapTo(1f)
            coverSwipeCueVisSpring.snapTo(0f); coverSwipeCueCommitSpring.snapTo(0f)
        }
    }

    /** Full-bleed CENTER_CROP cover artwork view that rounds cleanly into a floating card during cover swipe. */
    private inner class CoverFullArtView : View(main) {
        private var bitmap: Bitmap? = null
        private val bmpPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val mtx = Matrix()
        private val clipPath = Path()
        private val clipRect = RectF()
        var cornerRadius = 0f
            set(v) {
                val c = v.coerceAtLeast(0f)
                if (abs(field - c) > 0.25f) { field = c; invalidate() }
            }

        fun setImageBitmap(b: Bitmap?) {
            if (bitmap === b) return
            bitmap = b
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            val b = bitmap ?: return
            if (b.isRecycled || b.width <= 0 || b.height <= 0 || width <= 0 || height <= 0) return
            val w = width.toFloat(); val h = height.toFloat()
            val s = maxOf(w / b.width.toFloat(), h / b.height.toFloat())
            mtx.reset()
            mtx.setScale(s, s)
            mtx.postTranslate((w - b.width * s) * 0.5f, (h - b.height * s) * 0.5f)
            if (cornerRadius > 0.5f) {
                clipRect.set(0f, 0f, w, h)
                clipPath.reset()
                clipPath.addRoundRect(clipRect, cornerRadius, cornerRadius, Path.Direction.CW)
                val sv = canvas.save()
                canvas.clipPath(clipPath)
                canvas.drawBitmap(b, mtx, bmpPaint)
                canvas.restoreToCount(sv)
            } else {
                canvas.drawBitmap(b, mtx, bmpPaint)
            }
        }
    }

    /** Borderless edge-gliding pill shown during Cover-Display horizontal track swipe (icon + live adjacent song title). */
    private inner class CoverSwipeCueView : View(main) {
        private val pillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = dpf(12.5f)
            typeface = Fonts.weight(600, solid = false)
            color = Color.WHITE
        }
        private val rect = RectF()
        private var dir = 0
        private var vis = 0f
        private var commit = 0f
        private var centerY = 0f
        private var pillBg = 0xB8141418.toInt()
        private var fgCol = Color.WHITE
        private var label = ""
        private var ellipsized = ""
        private var lastMaxTextW = -1f
        private var iconDraw = IconDrawable(Ic.NEXT, Color.WHITE, dp(18))
        private var iconDir = 0
        private var iconFg = Color.WHITE

        fun setLabel(text: String) {
            if (label != text) {
                label = text
                lastMaxTextW = -1f
                invalidate()
            }
        }

        fun update(dir: Int, vis: Float, commit: Float, centerY: Float, scheme: Scheme, evFrac: Float) {
            val baseBg = ColorMath.withAlpha(0xFF141418.toInt(), 0.74f)
            val activeBg = if (evFrac > 0.5f) Scheme.NOTHING_RED else scheme.primaryContainer
            val activeFg = if (evFrac > 0.5f) Color.WHITE else scheme.onPrimaryContainer
            val nextBg = ColorMath.blend(baseBg, activeBg, commit)
            val nextFg = ColorMath.blend(Color.WHITE, activeFg, commit)
            this.dir = dir
            this.vis = vis.coerceIn(0f, 1f)
            this.commit = commit.coerceIn(0f, 1f)
            this.centerY = centerY
            this.pillBg = nextBg
            this.fgCol = nextFg
            if (iconDir != dir || iconFg != nextFg) {
                iconDir = dir; iconFg = nextFg
                iconDraw = IconDrawable(if (dir < 0) Ic.NEXT else Ic.PREV, nextFg, dp(18))
            }
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            if (vis <= 0.01f || dir == 0 || width <= 0 || height <= 0) return
            val pillH = dpf(38f)
            val padH = dpf(12f)
            val icSz = dpf(18f)
            val gap = dpf(6f)
            val maxPillW = minOf(width * 0.64f, dpf(224f))
            val maxTextW = (maxPillW - padH * 2f - icSz - gap).coerceAtLeast(dpf(40f))
            if (abs(maxTextW - lastMaxTextW) > 1f) {
                lastMaxTextW = maxTextW
                ellipsized = android.text.TextUtils.ellipsize(label, android.text.TextPaint(textPaint), maxTextW, android.text.TextUtils.TruncateAt.END).toString()
            }
            val textW = textPaint.measureText(ellipsized)
            val pillW = (padH * 2f + icSz + gap + textW).coerceAtMost(maxPillW)
            val ease = 1f - (1f - vis) * (1f - vis)
            val margin = dpf(14f)
            val left = if (dir < 0) {
                lerp(width + dpf(8f), width - margin - pillW, ease)
            } else {
                lerp(-pillW - dpf(8f), margin, ease)
            }
            val top = (centerY - pillH * 0.5f).coerceIn(dpf(48f), (height - pillH - dpf(100f)).coerceAtLeast(dpf(48f)))
            val cx = left + pillW * 0.5f
            val cy = top + pillH * 0.5f
            val sc = lerp(0.88f, 1f, ease) * (1f + 0.06f * commit)
            val alphaMul = (vis * 1.25f).coerceIn(0f, 1f)

            canvas.save()
            canvas.scale(sc, sc, cx, cy)
            rect.set(left, top, left + pillW, top + pillH)
            pillPaint.color = ColorMath.withAlpha(pillBg, (Color.alpha(pillBg) / 255f) * alphaMul)
            canvas.drawRoundRect(rect, pillH * 0.5f, pillH * 0.5f, pillPaint)

            val icL = if (dir < 0) (left + pillW - padH - icSz) else (left + padH)
            val icT = cy - icSz * 0.5f
            iconDraw.alpha = (255f * alphaMul).roundToInt().coerceIn(0, 255)
            iconDraw.setBounds(icL.roundToInt(), icT.roundToInt(), (icL + icSz).roundToInt(), (icT + icSz).roundToInt())
            iconDraw.draw(canvas)

            textPaint.color = ColorMath.withAlpha(fgCol, alphaMul)
            val fm = textPaint.fontMetrics
            val textY = cy - (fm.ascent + fm.descent) * 0.5f
            val textX = if (dir < 0) (left + padH) else (icL + icSz + gap)
            canvas.drawText(ellipsized, textX, textY, textPaint)
            canvas.restore()
        }
    }

    private inner class NothingArtHaloView : View(main) {
        var strength = 0f
            set(v) { val c = v.coerceIn(0f, 1f); if (abs(field - c) > 0.004f) { field = c; visibility = if (c > 0.01f) VISIBLE else GONE; invalidate() } }
        var playingGlow = 1f
            set(v) { val c = v.coerceIn(0f, 1f); if (abs(field - c) > 0.005f) { field = c; invalidate() } }
        var pulse = 0f
            set(v) { val c = v.coerceIn(0f, 1f); if (abs(field - c) > 0.005f) { field = c; invalidate() } }
        var artCornerPx = dpf(14f)
            set(v) { if (abs(field - v) > 0.25f) { field = v; invalidate() } }
        var lightMode = false
            set(v) { if (field != v) { field = v; invalidate() } }
        private val plinthPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val bezelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = dpf(1.0f) }
        private val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.SQUARE; strokeWidth = dpf(1.1f) }
        private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val rect = RectF()

        init { visibility = GONE }

        override fun onDraw(canvas: Canvas) {
            val s = strength
            if (s <= 0.01f || width <= 16 || height <= 16) return
            val w = width.toFloat(); val h = height.toFloat()

            // 1) Opaque matte hardware plinth (#0E0E0E dark / #FFFFFF light) cleanly covering the background dot field (borderless)
            val pl = dpf(5f); val pt = dpf(5f); val pr = w - dpf(5f); val pb = h - dpf(4f)
            val plinthR = dpf(16f).coerceAtMost(min(pr - pl, pb - pt) * 0.25f)
            rect.set(pl, pt, pr, pb)
            val plinthCol = if (lightMode) 0xFFFFFFFF.toInt() else 0xFF0E0E0E.toInt()
            plinthPaint.color = ColorMath.withAlpha(plinthCol, 0.98f * s)
            canvas.drawRoundRect(rect, plinthR, plinthR, plinthPaint)

            // 3) Four precision corner registration brackets (L-ticks) outside the plinth
            val tk = dpf(6f); val o = dpf(1.5f)
            val tickBase = if (lightMode) 0xFF9A9A9A.toInt() else 0xFF4A4A4A.toInt()
            val tickHi = if (lightMode) 0xFF1C1C1C.toInt() else Color.WHITE
            val tickCol = ColorMath.blend(tickBase, tickHi, (pulse * 0.85f).coerceIn(0f, 1f))
            tickPaint.color = ColorMath.withAlpha(tickCol, lerp(0.65f, 1f, pulse) * s)
            // Top-left
            canvas.drawLine(o, o + tk, o, o, tickPaint); canvas.drawLine(o, o, o + tk, o, tickPaint)
            // Top-right
            canvas.drawLine(w - o - tk, o, w - o, o, tickPaint); canvas.drawLine(w - o, o, w - o, o + tk, tickPaint)
            // Bottom-left
            canvas.drawLine(o, h - o - tk, o, h - o, tickPaint); canvas.drawLine(o, h - o, o + tk, h - o, tickPaint)
            // Bottom-right
            canvas.drawLine(w - o - tk, h - o, w - o, h - o, tickPaint); canvas.drawLine(w - o, h - o - tk, w - o, h - o, tickPaint)

            // 4) Top corner details centered inward inside the corner pockets:
            //    left 2 micro-index dots + right single solid larger Signal Red dot (#D71921, zero outer glow ring)
            val leftCornerY = pt + dpf(10.4f)
            dotPaint.color = ColorMath.withAlpha(if (lightMode) 0xFF9A9A9A.toInt() else 0xFF5A5A5A.toInt(), s)
            val leftCornerX1 = pl + dpf(9.2f)
            val leftCornerX2 = pl + dpf(13.6f)
            canvas.drawCircle(leftCornerX1, leftCornerY, dpf(1.25f), dotPaint)
            canvas.drawCircle(leftCornerX2, leftCornerY, dpf(1.25f), dotPaint)

            val ledX = pr - dpf(10.8f)
            val ledY = pt + dpf(10.8f)
            val ledCol = ColorMath.blend(if (lightMode) 0xFFCFCFCF.toInt() else 0xFF333333.toInt(), Scheme.NOTHING_RED, playingGlow)
            dotPaint.color = ColorMath.withAlpha(ledCol, s)
            canvas.drawCircle(ledX, ledY, dpf(3.25f), dotPaint)

            // 5) Bottom bezel 5-dot Glyph Matrix indicator strip
            val botMidY = pb - dpf(5.5f)
            val pitch = dpf(6.0f)
            val baseLit = (lerp(0.24f, 0.86f, playingGlow) + pulse * 0.35f).coerceIn(0f, 1f)
            val glyphCol = if (lightMode) 0xFF1C1C1C.toInt() else Color.WHITE
            for (i in -2..2) {
                val distScale = if (abs(i) == 2) 0.45f else if (abs(i) == 1) 0.72f else 1f
                dotPaint.color = ColorMath.withAlpha(glyphCol, baseLit * distScale * s)
                canvas.drawCircle(w * 0.5f + i * pitch, botMidY, dpf(1.15f), dotPaint)
            }
        }
    }

    private lateinit var nothingArtHalo: NothingArtHaloView

    private inner class ArtSeekOverlay : View(main) {
        var cornerRadius = 0f
            set(v) { if (abs(field - v) > 0.25f) { field = v; invalidate() } }
        var solidMode = false
        var isLandSolid = false
        var focalCX = 0f
        var focalCY = 0f
        var focalW = 0f
        var focalH = 0f
        private var dir = 0
        private var totalSec = 5
        private var animAlpha = 0f
        private val alphaSpring = Spring(0f, Motion.effectsDefault) { a ->
            animAlpha = a.coerceIn(0f, 1f)
            invalidate()
        }
        private val hideTask = Runnable {
            alphaSpring.animateTo(0f, Motion.effectsDefault) {
                if (animAlpha <= 0.01f) visibility = View.GONE
            }
        }
        private val clipPath = Path()
        private val triPath = Path()
        private val rect = RectF()
        private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val fgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; style = Paint.Style.FILL }
        private val txtPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textAlign = Paint.Align.CENTER
            typeface = Fonts.weight(700, solid = false)
            if (App.sdk < 21) isFakeBoldText = true
        }

        init { visibility = View.GONE }

        fun flash(seekDir: Int, seconds: Int) {
            dir = seekDir
            totalSec = seconds
            removeCallbacks(hideTask)
            visibility = View.VISIBLE
            alphaSpring.snapTo(1f)
            postDelayed(hideTask, 680L)
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            if (animAlpha <= 0.005f || dir == 0 || width <= 0 || height <= 0) return
            val w = width.toFloat(); val h = height.toFloat()
            val save = canvas.save()
            if (!solidMode && cornerRadius > 0.5f && App.sdk >= 18) {
                clipPath.reset()
                rect.set(0f, 0f, w, h)
                clipPath.addRoundRect(rect, cornerRadius, cornerRadius, Path.Direction.CW)
                try { canvas.clipPath(clipPath) } catch (_: Throwable) { }
            }
            val edgeAlpha = (0x88 * animAlpha).roundToInt().coerceIn(0, 255)
            val edgeCol = Color.argb(edgeAlpha, 0, 0, 0)
            val midCol = Color.argb((0x48 * animAlpha).roundToInt().coerceIn(0, 255), 0, 0, 0)

            val cx: Float
            val cy: Float
            val refSide: Float
            if (solidMode) {
                val fw = focalW.coerceAtLeast(dpf(140f))
                val fh = focalH.coerceAtLeast(dpf(140f))
                refSide = min(fw, fh)
                cx = (focalCX + dir * fw * 0.27f).coerceIn(dpf(52f), (w - dpf(52f)).coerceAtLeast(dpf(52f)))
                cy = focalCY.coerceIn(dpf(56f), (h - dpf(56f)).coerceAtLeast(dpf(56f)))
                // Seamless radial glow across full-screen overlay -> ZERO hard cut edge in Landscape OR Portrait Solid!
                val glowX: Float
                val glowR: Float
                if (isLandSolid) {
                    // Right side of left-half landscape cover sits mid-screen (no bezel) -> center radial softly behind icon;
                    // Left side sits at left bezel -> anchor softly near left edge. Both fade to 0x00 in every direction!
                    glowX = if (dir > 0) cx else (cx * 0.42f)
                    glowR = (if (dir > 0) fw * 0.48f else fw * 0.60f).coerceAtLeast(dpf(104f))
                } else {
                    glowX = if (dir < 0) 0f else w
                    glowR = min(w * 0.58f, fh * 0.66f).coerceAtLeast(dpf(116f))
                }
                bgPaint.shader = android.graphics.RadialGradient(
                    glowX, cy, glowR,
                    intArrayOf(edgeCol, midCol, Color.TRANSPARENT),
                    floatArrayOf(0f, 0.46f, 1f),
                    Shader.TileMode.CLAMP,
                )
                canvas.drawCircle(glowX, cy, glowR, bgPaint)
            } else {
                cx = if (dir < 0) w * 0.23f else w * 0.77f
                cy = h * 0.5f
                refSide = min(w, h)
                bgPaint.shader = if (dir < 0) {
                    LinearGradient(0f, 0f, w * 0.52f, 0f, edgeCol, Color.TRANSPARENT, Shader.TileMode.CLAMP)
                } else {
                    LinearGradient(w, 0f, w * 0.48f, 0f, edgeCol, Color.TRANSPARENT, Shader.TileMode.CLAMP)
                }
                canvas.drawRect(0f, 0f, w, h, bgPaint)
            }

            val fgA = (255 * animAlpha).roundToInt().coerceIn(0, 255)
            fgPaint.alpha = fgA
            txtPaint.alpha = fgA
            val triW = (refSide * 0.048f).coerceIn(dpf(11f), dpf(19f))
            val triH = (refSide * 0.060f).coerceIn(dpf(14f), dpf(24f))
            val iconY = cy - refSide * 0.04f
            for (k in 0..1) {
                val offset = (k - 0.5f) * triW * 1.15f
                val tx = cx + offset
                triPath.reset()
                if (dir > 0) {
                    triPath.moveTo(tx - triW * 0.5f, iconY - triH * 0.5f)
                    triPath.lineTo(tx + triW * 0.5f, iconY)
                    triPath.lineTo(tx - triW * 0.5f, iconY + triH * 0.5f)
                } else {
                    triPath.moveTo(tx + triW * 0.5f, iconY - triH * 0.5f)
                    triPath.lineTo(tx - triW * 0.5f, iconY)
                    triPath.lineTo(tx + triW * 0.5f, iconY + triH * 0.5f)
                }
                triPath.close()
                canvas.drawPath(triPath, fgPaint)
            }
            txtPaint.textSize = (refSide * 0.060f).coerceIn(dpf(13f), dpf(20f))
            val label = if (dir > 0) "+${totalSec}秒" else "-${totalSec}秒"
            canvas.drawText(label, cx, iconY + triH * 0.5f + txtPaint.textSize * 1.35f, txtPaint)
            canvas.restoreToCount(save)
        }
    }

    init {
        clipChildren = false
        clipToPadding = false
        playBtn = PlayButton()
        artSeekOverlay = ArtSeekOverlay()

        // 1) Frosted glass shell (mini pill at p=0 -> expands into full screen at p=1)
        shellGlass = GlassLayout(main).apply {
            source = main.content
            radius = dpf(Shape.FULL)
            tint = Theme.frostTint(Theme.scheme, if (Theme.scheme.dark) 0.30f else 0.18f)
            tintAlpha = 0.86f
            rim = true
        }
        addView(shellGlass, flp(MATCH, MATCH))

        // 2) Full-player blurred artwork backdrop + full-bleed Solid artwork + cover-display crisp artwork + scrim (clipped to morphing shell)
        backdropClip = RoundedClipFrame(main).apply {
            addView(bg, flp(MATCH, MATCH))
            addView(bg2, flp(MATCH, MATCH))
            addView(fullBleedArt, flp(MATCH, MATCH))
            addView(coverFullArt, flp(MATCH, MATCH))
            addView(scrim, flp(MATCH, MATCH))
            alpha = 0f
        }
        addView(backdropClip, flp(MATCH, MATCH))
        addView(spectrumView, flp(dp(42), dp(42)))

        // 3) Full-only top bar (left: collapse, center: playing label, right: DSEE/Equalizer + 3-dot menu)
        topBarRow = main.hbox {
            topDownBtn = IconBtn(main, Ic.DOWN, IconStyle.STANDARD, 44, 28).apply { tint = Color.WHITE; setOnClickListener { onCollapse() } }
            addView(topDownBtn)
            addView(View(main), lp(dp(40), dp(1))) // symmetric visual balance against 2 right-side icons
            addView(main.vbox(Gravity.CENTER_HORIZONTAL) {
                topPlayingLabel = main.text("再生中", Type.LabelMedium, 0xCCFFFFFF.toInt()) { gravity = Gravity.CENTER }
                addView(topPlayingLabel)
                queueLabel = main.text("", Type.TitleSmall, Color.WHITE, 1) { gravity = Gravity.CENTER }
                addView(queueLabel)
            }, lp(0, WRAP, 1f))
            topFxBtn = IconBtn(main, Ic.EQUALIZER, IconStyle.STANDARD, 40, 21).apply {
                tint = Color.WHITE
                contentDescription = "DSEE・イコライザー"
                setOnClickListener {
                    if (landFxIsLyricsMode) openLyricsSettingsSheet() else openAudioFxSheet()
                }
            }
            addView(topFxBtn)
            topMoreBtn = IconBtn(main, Ic.MORE, IconStyle.STANDARD, 44).apply { tint = Color.WHITE; setOnClickListener { Player.current?.let { host.more(it) } } }
            addView(topMoreBtn)
        }
        addView(topBarRow, flp(MATCH, dp(48)))

        // 4) Shared morphing parts (direct children so they morph seamlessly without nested clipping!)
        nothingArtHalo = NothingArtHaloView()
        addView(nothingArtHalo, flp(dp(42), dp(42)))
        addView(xfOutArt, flp(dp(42), dp(42)))
        addView(art, flp(dp(42), dp(42)))
        addView(artSeekOverlay, flp(dp(42), dp(42)))
        addView(coverSwipeCue, flp(MATCH, MATCH))
        addView(loader, flp(dp(40), dp(40)))
        addView(xfOutTitle, flp(WRAP, WRAP))
        addView(xfOutArtist, flp(WRAP, WRAP))
        addView(title, flp(WRAP, WRAP))
        artist.isClickable = true
        artist.onTapText = { segIdx ->
            if (expandP > 0.5f) {
                if (Player.state == PState.ERROR && Player.isPremiumBlocked) {
                    main.snack(Player.PREMIUM_UNSUPPORTED_MSG)
                } else {
                    Player.current?.let { s ->
                        val hitRef = s.artists.getOrNull(segIdx)
                        if (hitRef != null) main.openSpecificArtist(s, hitRef)
                        else main.openArtistForSong(s)
                    }
                }
            }
        }
        addView(artist, flp(WRAP, WRAP))
        addView(seek, flp(MATCH, dp(44)))

        // 5) Full-only title action icons, output audio device chip (left) & source+BPM chip (right), timestamps & outer controls
        like.setOnClickListener { Player.current?.let { s -> main.like(s, !Player.likedIds.contains(s.videoId)) } }
        playlistBtn.setOnClickListener { Player.current?.let { s -> main.showAddToPlaylistDialog(s) } }
        shareBtn.setOnClickListener { Player.current?.let { s -> main.shareSong(s) } }
        addView(like, flp(dp(cs(40)), dp(cs(40))))
        addView(playlistBtn, flp(dp(cs(40)), dp(cs(40))))
        addView(shareBtn, flp(dp(cs(40)), dp(cs(40))))

        deviceChipIcon = View(main)
        deviceChipText = main.text("本体スピーカー", Type.LabelMedium, Color.WHITE, 1) {
            typeface = Fonts.weight(600, solid = false)
            ellipsize = TextUtils.TruncateAt.END
        }
        deviceChip = main.hbox(Gravity.CENTER_VERTICAL) {
            setPadding(dp(10), 0, dp(12), 0)
            addView(deviceChipIcon, lp(dp(15), dp(15), r = dp(6)))
            addView(deviceChipText, lp(WRAP, WRAP))
            setOnClickListener { openDevicePopup() }
        }
        Press.attach(deviceChip, 0.94f)
        addView(deviceChip, flp(WRAP, dp(28)))

        sourceChipIcon = View(main)
        sourceChipText = main.text("YTM", Type.LabelMedium, Color.WHITE, 1) {
            typeface = Fonts.weight(600, solid = false)
            ellipsize = TextUtils.TruncateAt.END
        }
        sourceChip = main.hbox(Gravity.CENTER_VERTICAL) {
            setPadding(dp(9), 0, dp(10), 0)
            addView(sourceChipIcon, lp(dp(14), dp(14), r = dp(5)))
            addView(sourceChipText, lp(WRAP, WRAP))
            setOnClickListener {
                fireHaptic(strong = false)
                pivotX = width * 0.5f; pivotY = height * 0.5f
                springs.scale.snapTo(0.92f); springs.scale.animateTo(1f, Motion.spatialFast)
            }
        }
        Press.attach(sourceChip, 0.94f)
        addView(sourceChip, flp(WRAP, dp(28)))

        bpmChipIcon = View(main)
        bpmChipText = RollingBpmTextView()
        bpmChip = BpmChipView().apply {
            setPadding(dp(9), 0, dp(11), 0)
            addView(bpmChipIcon, lp(dp(14), dp(14), r = dp(5)))
            addView(bpmChipText, lp(WRAP, MATCH))
            setOnClickListener { openBpmPopup() }
            visibility = View.GONE
        }
        Press.attach(bpmChip, 0.94f)
        addView(bpmChip, flp(WRAP, dp(28)))

        xfOutBpmChipIcon = View(main)
        xfOutBpmChipText = main.text("", Type.LabelMedium, Color.WHITE, 1) {
            typeface = Fonts.weight(600, solid = false)
            ellipsize = TextUtils.TruncateAt.END
        }
        xfOutBpmChip = main.hbox(Gravity.CENTER_VERTICAL) {
            setPadding(dp(9), 0, dp(11), 0)
            addView(xfOutBpmChipIcon, lp(dp(14), dp(14), r = dp(5)))
            addView(xfOutBpmChipText, lp(WRAP, WRAP))
            visibility = View.GONE
        }
        addView(xfOutBpmChip, flp(WRAP, dp(28)))

        timeRow = main.hbox {
            tPos.gravity = Gravity.START or Gravity.CENTER_VERTICAL
            tDur.gravity = Gravity.END or Gravity.CENTER_VERTICAL
            addView(tPos, lp(dp(56), MATCH))
            addView(View(main), lp(0, 1, 1f))
            addView(tDur, lp(dp(56), MATCH))
        }
        addView(timeRow, flp(MATCH, dp(18)))

        shuffleBtn.setOnClickListener { Player.toggleShuffle() }
        repeatBtn.setOnClickListener { Player.cycleRepeat() }
        prevBtn.setOnClickListener { Player.previous() }
        nextBtn.setOnClickListener { Player.next() }
        addView(shuffleBtn, flp(dp(cs(42)), dp(cs(42))))
        addView(prevBtn, flp(dp(cs(60)), dp(cs(54))))
        addView(playBtn, flp(dp(cs(82)), dp(cs(70))))
        addView(nextBtn, flp(dp(cs(60)), dp(cs(54))))
        addView(repeatBtn, flp(dp(cs(42)), dp(cs(42))))

        // 6) Drawer-less inline stage for Queue / Lyrics / Related (edge alpha feather clears cleanly at scroll top & bottom so lyrics footer sits flush with zero blank gap!)
        inlineStage = object : FrameLayout(main) {
            private val edgeMaskPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
            }
            private var maskGrad: LinearGradient? = null
            private var maskH = -1
            private var maskTopQ = -1
            private var maskBotQ = -1

            override fun dispatchDraw(canvas: Canvas) {
                val w = width.toFloat()
                val h = height.toFloat()
                if (w <= 2f || h <= 2f) return
                val childH = sheetScroll.getChildAt(0)?.height ?: 0
                val maxSc = (childH - sheetScroll.height).coerceAtLeast(0)
                val curSc = sheetScroll.scrollY.coerceIn(0, maxSc)
                val topFrac = (curSc / dpf(28f)).coerceIn(0f, 1f)
                val botFrac = ((maxSc - curSc) / dpf(40f)).coerceIn(0f, 1f)
                val topQ = (topFrac * 16f).roundToInt()
                val botQ = (botFrac * 16f).roundToInt()
                if (topQ == 0 && botQ == 0) {
                    super.dispatchDraw(canvas)
                    return
                }
                val isLandStage = landP >= 0.5f
                val topFade = (if (isLandStage) dpf(16f) else dpf(28f)).coerceAtMost(h * (if (isLandStage) 0.14f else 0.22f)) * (topQ / 16f)
                val botFade = (if (isLandStage) dpf(22f) else dpf(40f)).coerceAtMost(h * (if (isLandStage) 0.18f else 0.28f)) * (botQ / 16f)
                if (maskGrad == null || maskH != height || maskTopQ != topQ || maskBotQ != botQ) {
                    maskH = height; maskTopQ = topQ; maskBotQ = botQ
                    val topStop = (topFade / h).coerceIn(0f, 0.30f)
                    val botStop = (1f - botFade / h).coerceIn(0.70f, 1f)
                    val topEdgeCol = if (topQ == 0) 0xFF000000.toInt() else 0x00000000
                    val botEdgeCol = if (botQ == 0) 0xFF000000.toInt() else 0x00000000
                    maskGrad = LinearGradient(
                        0f, 0f, 0f, h,
                        intArrayOf(topEdgeCol, 0xFF000000.toInt(), 0xFF000000.toInt(), botEdgeCol),
                        floatArrayOf(0f, topStop, botStop, 1f),
                        Shader.TileMode.CLAMP,
                    )
                    edgeMaskPaint.shader = maskGrad
                }
                @Suppress("DEPRECATION")
                val sc = canvas.saveLayer(0f, 0f, w, h, null, Canvas.ALL_SAVE_FLAG)
                super.dispatchDraw(canvas)
                canvas.drawRect(0f, 0f, w, h, edgeMaskPaint)
                canvas.restoreToCount(sc)
            }
        }.apply {
            clipChildren = true
            clipToPadding = true
            visibility = View.GONE
            alpha = 0f
        }
        sheetScroll = FadingScrollView(main).apply {
            isVerticalScrollBarEnabled = false
            clipChildren = false
            clipToPadding = false
            onScrollEdgeChange = { inlineStage.invalidate() }
            onViewportSizeChanged = { _, _ ->
                if (sheetTab == 1) syncedLyrics?.onViewportResized()
                inlineStage.invalidate()
            }
            setOnTouchListener { _, ev ->
                if (sheetTab == 1 && syncedLyrics != null) {
                    when (ev.actionMasked) {
                        MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                            lyricsScrollTouch = true
                            lyricsManualPauseUntil = SystemClock.uptimeMillis() + 4500L
                            syncedLyrics?.stopScrollSpring()
                        }
                        MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                            lyricsScrollTouch = false
                            lyricsManualPauseUntil = SystemClock.uptimeMillis() + 4500L
                        }
                    }
                }
                false
            }
        }
        sheetBody = main.vbox().apply {
            clipChildren = false
            clipToPadding = false
        }
        sheetScroll.addView(sheetBody)
        inlineStage.addView(sheetScroll, flp(MATCH, MATCH))
        addView(inlineStage, flp(MATCH, MATCH))

        // 7) Permanent bottom 3-tab strip (Queue / Lyrics / Related — zero drawer sheet!)
        tabStrip = PlayerTabStrip { idx -> onTabTapped(idx) }
        addView(tabStrip, flp(MATCH, WRAP))

        // 8) Top collapse zone covering the pushed-up [Jacket + Title/Artist] header when a tab is open in Portrait
        topCollapsePill = View(main).apply {
            bgd = shape(Color.WHITE, 2f)
            alpha = 0.42f
        }
        topCollapseZone = object : FrameLayout(main) {
            private var startY = 0f
            private var dragged = false
            @SuppressLint("ClickableViewAccessibility")
            override fun onTouchEvent(ev: MotionEvent): Boolean {
                when (ev.actionMasked) {
                    MotionEvent.ACTION_DOWN -> { startY = ev.rawY; dragged = false; return true }
                    MotionEvent.ACTION_MOVE -> {
                        if (ev.rawY - startY > dp(16)) { dragged = true; closeDrawer(); return true }
                    }
                    MotionEvent.ACTION_UP -> {
                        if (!dragged) closeDrawer()
                        return true
                    }
                }
                return super.onTouchEvent(ev)
            }
        }.apply {
            addView(topCollapsePill, flp(dp(38), dp(4), Gravity.TOP or Gravity.CENTER_HORIZONTAL))
            topLyricsSettingsBtn = IconBtn(main, Ic.SETTINGS, IconStyle.STANDARD, 40, 21).apply {
                tint = Color.WHITE
                contentDescription = "歌詞設定"
                visibility = View.GONE
                alpha = 0f
                setOnClickListener { openLyricsSettingsSheet() }
            }
            addView(topLyricsSettingsBtn, flp(dp(40), dp(40), Gravity.END or Gravity.CENTER_VERTICAL, r = dp(42)))
            topCollapseBtn = IconBtn(main, Ic.DOWN, IconStyle.STANDARD, 40, 24).apply {
                tint = Color.WHITE
                setOnClickListener { closeDrawer() }
            }
            addView(topCollapseBtn, flp(dp(40), dp(40), Gravity.END or Gravity.CENTER_VERTICAL))
            visibility = View.GONE
            alpha = 0f
        }
        addView(topCollapseZone, flp(MATCH, WRAP, Gravity.TOP))

        chipPopup = ChipMorphPopup()
        addView(chipPopup, flp(MATCH, MATCH))

        Insets.listen {
            sheetBody.setPadding(0, dp(6), 0, if (sheetTab == 1) 0 else dp(16))
            requestLayout()
        }

        seek.onSeek = { f -> Player.seekTo((f * Player.duration).toLong()) }
        seek.onDrag = { f ->
            val wasSeeking = seeking
            seeking = f != null
            if (f != null) {
                val scrubPos = (f * Player.duration).toLong()
                tPos.text = fmtTime(scrubPos)
                syncLiveBpmAt(scrubPos)
            }
            if (wasSeeking != seeking) updatePauseDim()
        }

        Player.addListener(this)
        refreshOutputDevice()
        if (Build.VERSION.SDK_INT >= 23) {
            val am = main.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            audioCb = Api23AudioRoute.register(am) {
                App.ui {
                    Player.onAudioDevicesChanged()
                    refreshOutputDevice()
                }
            }
        }
        Theme.freezeMaterialTypography(this)
        recolor()
        refreshPlayerTheme(animate = false)
        onPlayerState()
        applyExpand(0f)
    }

    override fun onDetachedFromWindow() {
        if (Build.VERSION.SDK_INT >= 23 && audioCb != null) {
            val am = main.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            Api23AudioRoute.unregister(am, audioCb)
            audioCb = null
        }
        super.onDetachedFromWindow()
    }

    private fun refreshOutputDevice() {
        val dev = AudioRoute.current(main, Player.preferredDeviceId, Player.actualRoutedDeviceId, Player.blockedRoutesSnapshot())
        val changed = lastDeviceLabel.isNotEmpty() && lastDeviceLabel != dev.label
        lastDeviceLabel = dev.label
        deviceIconPath = dev.icon
        deviceChipText.text = dev.label
        deviceChipIcon.bgd = IconDrawable(dev.icon, if (evCtrlP > 0.5f) sch.onSurface else sch.primary, dp(15))
        if (changed && expandP > 0.6f) {
            devChipPopSpring.snapTo(0.86f)
            devChipPopSpring.animateTo(1f, Motion.spatialFast)
        }
        requestLayout()
    }

    private fun isMaterialCtrlBlurOff(): Boolean = !Prefs.blur && solidCtrlP < 0.5f && leanCtrlP < 0.5f && evCtrlP < 0.5f
    private fun materialOpaqueChipBg(s: Scheme): Int =
        ColorMath.blend(s.surfaceContainerHigh, s.primaryContainer, if (s.dark) 0.24f else 0.18f) or (0xFF shl 24)
    private fun underChipSurfaceColor(s: Scheme = sch): Int = when {
        evArtP > 0.5f -> if (s.dark) 0xFF0A0A0C.toInt() else 0xFFF2F2F4.toInt()
        solidArtP > 0.5f -> ColorMath.blend(s.surface, s.primaryContainer, 0.25f) or (0xFF shl 24)
        else -> ColorMath.blend(s.surfaceContainerLowest, s.primaryContainer, 0.16f) or (0xFF shl 24)
    }

    fun onBlurChanged() {
        syncedLyrics?.recolor()
        if (!Prefs.blur) {
            bg.setImageDrawable(null)
            bg2.setImageDrawable(null)
            bg.visibility = View.GONE
            bg2.visibility = View.GONE
        } else {
            bg.visibility = View.VISIBLE
            bg2.visibility = View.VISIBLE
            currentArtBitmap?.let { setBackdrop(it) }
        }
        recolor(animate = false)
        applyStaticTextAndIcons(sch)
        applyColorBlend(curT)
        tabStrip.invalidate()
        invalidate()
    }

    fun refreshSourceChip() {
        val cur = Player.current
        if (cur == null) {
            showSourceChipOnly = false
            showOutBpmChip = false
            hasCurBpm = false
            sourceChipSpring.snapTo(0f); sourceChipVisP = 0f
            bpmChipSpring.snapTo(0f); bpmChipVisP = 0f
            lastBpmFloat = 0f
            bpmChipText.resetBpm()
            bpmRollDimSpring.snapTo(0f)
            sourceChip.visibility = View.GONE
            bpmChip.visibility = View.GONE
            xfOutBpmChip.visibility = View.GONE
            return
        }
        // Chip 2 (right of output device): YTM / YT / SoundCloud / ローカル
        val srcKind = TrackSource.classify(cur)
        val prevSrc = showSourceChipOnly
        showSourceChipOnly = TrackSource.shouldShowChip(cur)
        if (showSourceChipOnly != prevSrc || abs((if (showSourceChipOnly) 1f else 0f) - sourceChipSpring.target) > 0.01f) {
            val tgt = if (showSourceChipOnly) 1f else 0f
            if (expandP > 0.5f) sourceChipSpring.animateTo(tgt, Motion.spatialDefault)
            else { sourceChipSpring.snapTo(tgt); sourceChipVisP = tgt }
        }
        val isEvCtrl = evCtrlP > 0.5f
        val matOpaqueOff = isMaterialCtrlBlurOff()
        val evChipFill = if (sch.dark) 0xFF0E0E0E.toInt() else 0xFFFFFFFF.toInt()
        val evChipBorder = if (sch.dark) 0xFF333333.toInt() else 0xFFCFCFCF.toInt()
        if (showSourceChipOnly) {
            sourceChipText.text = TrackSource.playerChipLabel(cur)
            val srcIcon = when (srcKind) {
                TrackSource.Kind.SOUNDCLOUD -> Ic.CLOUD
                TrackSource.Kind.LOCAL -> Ic.FOLDER
                TrackSource.Kind.YT -> Ic.PLAY
                TrackSource.Kind.YTM -> Ic.CIRCLE_PLAY
            }
            val srcTint = when {
                isEvCtrl -> sch.onSurface
                srcKind == TrackSource.Kind.SOUNDCLOUD -> sch.tertiary
                srcKind == TrackSource.Kind.LOCAL -> sch.secondary
                else -> sch.primary
            }
            sourceChipIcon.bgd = IconDrawable(srcIcon, srcTint, dp(14))
            sourceChip.bgd = when {
                isEvCtrl -> shape(evChipFill, Shape.FULL, evChipBorder, 1f)
                matOpaqueOff -> shape(materialOpaqueChipBg(sch), Shape.FULL)
                else -> shape(ColorMath.withAlpha(sch.onSurface, 0.11f), Shape.FULL)
            }
            sourceChipText.setTextColor(sch.onSurface)
            sourceChipText.typeface = if (isEvCtrl) Fonts.geistMono(main) else Fonts.weight(600, solid = false)
        }

        // Chip 3 (far right edge -> glides over RIGHT jacket during Setlist Mix): ♫ (or ⚠ when local analysis) + BPM
        val curBpmRes = Player.currentBpm
        val curBpmVal = curBpmRes?.bpmAt(Player.position)
        val curBpmLabel = CrossfadeStageMath.formatBpmChip(curBpmVal)
        val prevBpm = hasCurBpm
        hasCurBpm = curBpmLabel.isNotEmpty()
        if (hasCurBpm != prevBpm || abs((if (hasCurBpm) 1f else 0f) - bpmChipSpring.target) > 0.01f) {
            val tgt = if (hasCurBpm) 1f else 0f
            if (expandP > 0.5f) bpmChipSpring.animateTo(tgt, Motion.spatialDefault)
            else { bpmChipSpring.snapTo(tgt); bpmChipVisP = tgt }
        }
        if (hasCurBpm) {
            val isLocalBpm = curBpmRes?.source?.isLocal == true
            updateBpmChipValue(curBpmVal, animate = prevBpm && expandP > 0.5f && (bpmChipVisP > 0.35f || chipPopup.isMorphingChip(bpmChip)))
            val bpmBg = when {
                xfActive -> if (matOpaqueOff) (sch.primaryContainer or (0xFF shl 24)) else ColorMath.withAlpha(sch.primaryContainer, 0.78f)
                isEvCtrl -> evChipFill
                matOpaqueOff -> materialOpaqueChipBg(sch)
                else -> ColorMath.withAlpha(sch.onSurface, 0.11f)
            }
            val bpmTxt = if (xfActive) sch.onPrimaryContainer else sch.onSurface
            val bpmIco = when {
                xfActive -> sch.onPrimaryContainer
                isLocalBpm && isEvCtrl -> if (sch.dark) Scheme.NOTHING_RED_FG_DARK else Scheme.NOTHING_RED_FG_LIGHT
                isLocalBpm && !Theme.isMonochromeActive() -> 0xFFFFC145.toInt()
                isEvCtrl -> sch.onSurface
                else -> sch.primary
            }
            bpmChip.bgd = if (isEvCtrl && !xfActive) shape(bpmBg, Shape.FULL, evChipBorder, 1f) else shape(bpmBg, Shape.FULL)
            bpmChipText.setTextColor(bpmTxt)
            bpmChipText.typeface = if (isEvCtrl) Fonts.geistMono(main) else Fonts.weight(600, solid = false)
            bpmChipIcon.bgd = IconDrawable(if (isLocalBpm) Ic.WARNING else Ic.DOUBLE_NOTE, bpmIco, dp(14))
        } else {
            lastBpmFloat = 0f
            bpmChipText.resetBpm()
            bpmRollDimSpring.snapTo(0f)
        }

        // Crossfade LEFT jacket BPM chip (outgoing track's own BPM with ♫ or ⚠ icon)
        val outBpmRes = Player.outgoingBpm
        val outBpmLabel = CrossfadeStageMath.formatBpmChip(outBpmRes?.bpm)
        showOutBpmChip = outBpmLabel.isNotEmpty()
        if (showOutBpmChip) {
            val outLocal = outBpmRes?.source?.isLocal == true
            val outIcoCol = if (outLocal && !Theme.isMonochromeActive()) 0xFFFFC145.toInt() else sch.primary
            xfOutBpmChipText.text = outBpmLabel
            xfOutBpmChip.bgd = shape(if (matOpaqueOff) materialOpaqueChipBg(sch) else ColorMath.withAlpha(sch.onSurface, 0.18f), Shape.FULL)
            xfOutBpmChipText.setTextColor(sch.onSurface)
            xfOutBpmChipIcon.bgd = IconDrawable(if (outLocal) Ic.WARNING else Ic.DOUBLE_NOTE, outIcoCol, dp(14))
        }
        applyMorphLayout()
    }

    private fun canLikeCurrent(): Boolean {
        val cur = Player.current ?: return false
        return !LocalMusic.isLocal(cur.videoId)
    }

    private fun canPlaylistCurrent(): Boolean = Player.current != null

    fun setLandscape(landscape: Boolean, animate: Boolean = true) {
        val changed = isLand != landscape
        isLand = landscape
        val target = if (landscape) 1f else 0f
        if (animate) landSpring.animateTo(target, Motion.liquid)
        else { landSpring.snapTo(target); landP = target }
        requestLayout()
        if (changed && drawerP > 0.05f && sheetTab == 1) {
            if (syncedLyrics != null) {
                sheetScroll.post { syncedLyrics?.onViewportResized() }
            } else if (Player.currentLyrics != null) {
                renderedLyricsKey = null
                loadLyrics(animateRows = false)
            }
        }
    }

    // --------------------------------------------------------------- unified layout & morph

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        val w = right - left
        val h = bottom - top
        if (w <= 0 || h <= 0) return
        val actualLand = Prefs.landscapeEnabled && app.soniva.ui.HigLayout.isWideLandscape(w, h, Theme.density)
        val coverNow = !actualLand && app.soniva.ui.HigLayout.isCoverCompact(w, h, Theme.density)
        val coverChanged = isCoverCompact != coverNow
        isCoverCompact = coverNow
        if (changed || coverChanged) {
            titleNeedLayout = true; artistNeedLayout = true
            if (coverChanged) {
                if (coverNow) currentArtBitmap?.takeIf { !it.isRecycled }?.let { coverFullArt.setImageBitmap(it) }
                lastLyricsCenterAlign = activeLyricsCenterAlign
                lastLyricsFontSize = activeLyricsFontSize
                if (Player.current == null) {
                    if (coverNow) post { onPlayerState() } else visibility = View.GONE
                }
                post { recolor(animate = false) }
            }
            if (!landSpring.isRunning && actualLand != (landP > 0.5f)) {
                isLand = actualLand
                landP = if (actualLand) 1f else 0f
                landSpring.snapTo(landP)
            }
            if (coverChanged && drawerP > 0.05f && sheetTab == 1) {
                renderedLyricsKey = null
                loadLyrics(animateRows = false)
            }
        }

        val sidePad = dp(sidePadDp)
        val topY = Insets.top + dp(6)
        val canLike = canLikeCurrent()
        val canPl = canPlaylistCurrent()

        val playW: Int; val playH: Int
        val skipW: Int; val skipH: Int
        val sideBtnSz: Int
        val actSz: Int
        val pArtSide: Int
        val pShareL: Int; val pPlL: Int; val pLikeL: Int; val pActT: Int
        val pPL: Int; val pPT: Int; val pPrL: Int; val pPrT: Int; val pNxL: Int; val pNxT: Int
        val pCy: Int
        val pShuffleL: Int; val pRepeatL: Int
        val pTargetTabChipH: Int
        var pTabChipW = dp(44)
        var pTabChipGap = dp(6)

        if (coverNow) {
            // ==================== 1A) COVER / COMPACT-SQUARE ANCHOR RECTS (e.g. Galaxy Z Flip5 374x360dp) ====================
            val cm = CoverCompactControlsLayoutMath.compute(
                screenW = w,
                screenH = h,
                insetLeft = Insets.left,
                insetTop = Insets.top,
                insetRight = Insets.right,
                insetBottom = Insets.bottom,
                density = Theme.density,
                ctrlScale = ctrlScale,
                waveformEnabled = Prefs.seekWaveform,
                canLike = canLike,
                canPl = canPl,
            )
            portraitFontScale = cm.fontScale
            playW = cm.playSize; playH = cm.playSize
            skipW = cm.skipSize; skipH = cm.skipSize
            sideBtnSz = cm.sideBtnSize
            actSz = cm.actBtnSize
            pArtSide = cm.artSide

            pTopBarRect.set(cm.safeL.toFloat(), cm.topY.toFloat(), cm.safeR.toFloat(), (cm.topY + cm.topBarH).toFloat())
            pArtRect.set(cm.artL.toFloat(), cm.artT.toFloat(), (cm.artL + cm.artSide).toFloat(), (cm.artT + cm.artSide).toFloat())
            pSpecRect.set(0f, h * 0.54f, w.toFloat(), h.toFloat())

            pShareL = cm.shareL; pPlL = cm.plL; pLikeL = cm.likeL; pActT = cm.actTop
            pShareRect.set(pShareL.toFloat(), pActT.toFloat(), (pShareL + actSz).toFloat(), (pActT + actSz).toFloat())
            pPlRect.set(pPlL.toFloat(), pActT.toFloat(), (pPlL + actSz).toFloat(), (pActT + actSz).toFloat())
            pLikeRect.set(pLikeL.toFloat(), pActT.toFloat(), (pLikeL + actSz).toFloat(), (pActT + actSz).toFloat())

            pTitleRect.set(cm.titleL.toFloat(), cm.titleTop.toFloat(), cm.titleR.toFloat(), (cm.titleTop + cm.titleRowH).toFloat())
            pArtistRect.set(cm.titleL.toFloat(), cm.artistTop.toFloat(), cm.titleR.toFloat(), cm.artistBot.toFloat())

            pChipRect.set(cm.safeL.toFloat(), cm.chipTop.toFloat(), cm.safeR.toFloat(), (cm.chipTop + cm.chipH).toFloat())
            pSeekRect.set(cm.safeL.toFloat(), cm.seekTop.toFloat(), cm.safeR.toFloat(), (cm.seekTop + cm.seekH).toFloat())
            pTimeRect.set((cm.safeL + dp(6)).toFloat(), cm.timeTop.toFloat(), (cm.safeR - dp(6)).toFloat(), (cm.timeTop + cm.timeH).toFloat())

            // Single combined bottom row: [Prev | Play/Pause | Next] flush-left, [Queue | Lyrics | Related] flush-right
            pCy = cm.ctrlTop + playH / 2
            pPL = cm.playL; pPT = pCy - playH / 2
            pPlayRect.set(pPL.toFloat(), pPT.toFloat(), (pPL + playW).toFloat(), (pPT + playH).toFloat())
            pPrL = cm.prevL; pPrT = pCy - skipH / 2
            pPrevRect.set(pPrL.toFloat(), pPrT.toFloat(), (pPrL + skipW).toFloat(), (pPrT + skipH).toFloat())
            pNxL = cm.nextL; pNxT = pCy - skipH / 2
            pNextRect.set(pNxL.toFloat(), pNxT.toFloat(), (pNxL + skipW).toFloat(), (pNxT + skipH).toFloat())
            pShuffleL = cm.safeL
            pRepeatL = cm.safeR - sideBtnSz
            pShuffleRect.set(pShuffleL.toFloat(), (pCy - sideBtnSz / 2).toFloat(), (pShuffleL + sideBtnSz).toFloat(), (pCy + sideBtnSz / 2).toFloat())
            pRepeatRect.set(pRepeatL.toFloat(), (pCy - sideBtnSz / 2).toFloat(), (pRepeatL + sideBtnSz).toFloat(), (pCy + sideBtnSz / 2).toFloat())

            pInlineRect.set(0f, cm.stageTop.toFloat(), w.toFloat(), cm.stageBot.toFloat())
            pTargetTabChipH = cm.tabH
            pTabChipW = cm.tabChipW
            pTabChipGap = cm.tabChipGap
            pTabStripRect.set(cm.tabL.toFloat(), cm.tabTop.toFloat(), cm.tabR.toFloat(), (cm.tabTop + cm.tabH).toFloat())
            topCollapseZone.setPadding(cm.safeL, dp(10), cm.safeL - dp(4), 0)
            val tcH = (cm.stageTop - Insets.top).coerceAtLeast(dp(50))
            topCollapseZone.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(tcH, MeasureSpec.EXACTLY))
            topCollapseZone.layout(0, Insets.top, w, Insets.top + tcH)
        } else {
            val pMetrics = PortraitControlsLayoutMath.compute(
                screenH = h,
                insetBottom = Insets.bottom,
                density = Theme.density,
                ctrlScale = ctrlScale,
                compact = compact,
                waveformEnabled = Prefs.seekWaveform,
            )
            portraitFontScale = pMetrics.fontScale
            playW = pMetrics.playSize; playH = pMetrics.playSize
            skipW = pMetrics.skipSize; skipH = pMetrics.skipSize
            sideBtnSz = pMetrics.sideBtnSize
            actSz = pMetrics.actBtnSize
            val gap = dp(cs(10))

            // ==================== 1B) PORTRAIT ANCHOR RECTS (STRICTLY WITHIN BOTTOM HALF >= h/2) ====================
            val pTopBarH = dp(48)
            pTopBarRect.set(sidePad.toFloat(), topY.toFloat(), (w - sidePad).toFloat(), (topY + pTopBarH).toFloat())

            val pCtrlTop = pMetrics.ctrlTop
            val pTimeH = pMetrics.timeH
            val pTimeTop = pMetrics.timeTop
            val pSeekH = pMetrics.seekH
            val pSeekTop = pMetrics.seekTop
            val pChipH = pMetrics.chipH
            val pChipTop = pMetrics.chipTop
            val pTitleBlockH = pMetrics.titleBlockH
            val pTitleTop = pMetrics.titleTop

            val pArtTopBound = topY + pTopBarH + dp(6)
            val pArtBotBound = pTitleTop - pMetrics.artGapAboveTitle
            val pAvailArtH = (pArtBotBound - pArtTopBound).coerceAtLeast(dp(110))
            val pAvailArtW = (w - 2 * sidePad).coerceAtLeast(dp(110))
            pArtSide = min(pAvailArtW, pAvailArtH)
            val pArtL = (w - pArtSide) / 2
            val pArtT = pArtTopBound + (pAvailArtH - pArtSide) / 2
            pArtRect.set(pArtL.toFloat(), pArtT.toFloat(), (pArtL + pArtSide).toFloat(), (pArtT + pArtSide).toFloat())
            // Wide Backdrop Audio Spectrum rises upward across the lower half behind controls
            pSpecRect.set(0f, h * 0.48f, w.toFloat(), h.toFloat())

            val pActStep = (actSz - dp(2)).coerceAtLeast(dp(26))
            pShareL = w - sidePad - actSz
            pPlL = if (canPl) pShareL - pActStep else pShareL
            pLikeL = if (canLike) pPlL - pActStep else pPlL
            pActT = pTitleTop + (pTitleBlockH - actSz) / 2
            pShareRect.set(pShareL.toFloat(), pActT.toFloat(), (pShareL + actSz).toFloat(), (pActT + actSz).toFloat())
            pPlRect.set(pPlL.toFloat(), pActT.toFloat(), (pPlL + actSz).toFloat(), (pActT + actSz).toFloat())
            pLikeRect.set(pLikeL.toFloat(), pActT.toFloat(), (pLikeL + actSz).toFloat(), (pActT + actSz).toFloat())

            val pTitleR = (pLikeL - dp(4)).coerceAtLeast(sidePad + dp(60))
            pTitleRect.set(sidePad.toFloat(), pTitleTop.toFloat(), pTitleR.toFloat(), (pTitleTop + pMetrics.titleRowH).toFloat())
            pArtistRect.set(sidePad.toFloat(), (pTitleTop + pMetrics.artistTopOffset).toFloat(), pTitleR.toFloat(), (pTitleTop + pMetrics.artistBottomOffset).toFloat())

            pChipRect.set(sidePad.toFloat(), pChipTop.toFloat(), (w - sidePad).toFloat(), (pChipTop + pChipH).toFloat())

            pSeekRect.set(sidePad.toFloat(), pSeekTop.toFloat(), (w - sidePad).toFloat(), (pSeekTop + pSeekH).toFloat())
            pTimeRect.set((sidePad + dp(8)).toFloat(), pTimeTop.toFloat(), (w - sidePad - dp(8)).toFloat(), (pTimeTop + pTimeH).toFloat())

            val pCx = w / 2
            pCy = pCtrlTop + playH / 2
            pPL = pCx - playW / 2; pPT = pCy - playH / 2
            pPlayRect.set(pPL.toFloat(), pPT.toFloat(), (pPL + playW).toFloat(), (pPT + playH).toFloat())
            pPrL = pPL - gap - skipW; pPrT = pCy - skipH / 2
            pPrevRect.set(pPrL.toFloat(), pPrT.toFloat(), (pPrL + skipW).toFloat(), (pPrT + skipH).toFloat())
            pNxL = pPL + playW + gap; pNxT = pCy - skipH / 2
            pNextRect.set(pNxL.toFloat(), pNxT.toFloat(), (pNxL + skipW).toFloat(), (pNxT + skipH).toFloat())
            pShuffleL = sidePad
            pRepeatL = w - sidePad - sideBtnSz
            pShuffleRect.set(pShuffleL.toFloat(), (pCy - sideBtnSz / 2).toFloat(), (pShuffleL + sideBtnSz).toFloat(), (pCy + sideBtnSz / 2).toFloat())
            pRepeatRect.set(pRepeatL.toFloat(), (pCy - sideBtnSz / 2).toFloat(), (pRepeatL + sideBtnSz).toFloat(), (pCy + sideBtnSz / 2).toFloat())

            val pOpenHeaderTop = Insets.top + dp(16)
            val pOpenArtSz = dp(50)
            val pStageTop = pOpenHeaderTop + pOpenArtSz + dp(8)
            val pStageBot = (pSeekTop - dp(6)).coerceAtLeast(pStageTop + dp(120))
            pInlineRect.set(0f, pStageTop.toFloat(), w.toFloat(), pStageBot.toFloat())
            pTargetTabChipH = (pMetrics.tabSpaceH - dp(8)).coerceIn(dp(34), dp(38))
            val pTabBot = h - Insets.bottom - dp(10)
            pTabStripRect.set(dp(12).toFloat(), (pTabBot - pTargetTabChipH).toFloat(), (w - dp(12)).toFloat(), pTabBot.toFloat())
            topCollapseZone.setPadding(sidePad, dp(6), sidePad - dp(4), 0)
            val tcH = pStageTop - Insets.top
            topCollapseZone.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(tcH.coerceAtLeast(dp(48)), MeasureSpec.EXACTLY))
            topCollapseZone.layout(0, Insets.top, w, Insets.top + tcH.coerceAtLeast(dp(48)))
        }

        // ==================== 2) LANDSCAPE 2-COLUMN ANCHOR RECTS (RIGHT-HALF & QUADRANT BOUNDED) ====================
        val lMetrics = LandscapeControlsLayoutMath.compute(
            screenW = w,
            screenH = h,
            insetLeft = Insets.left,
            insetTop = Insets.top,
            insetRight = Insets.right,
            insetBottom = Insets.bottom,
            density = Theme.density,
            ctrlScale = ctrlScale,
            waveformEnabled = Prefs.seekWaveform,
        )
        val lSafeL = lMetrics.safeL
        val lSafeR = lMetrics.safeR
        val lTopY = lMetrics.topY
        val lTopBarH = lMetrics.topBarH
        lTopBarRect.set(lSafeL.toFloat(), lTopY.toFloat(), lSafeR.toFloat(), (lTopY + lTopBarH).toFloat())

        val lLeftW = lMetrics.leftW
        val lRightL = lMetrics.rightL
        val lRightR = lMetrics.rightR
        val lRightW = lMetrics.rightW
        val lBotBound = lMetrics.botBound
        val lContentTop = lMetrics.contentTop

        tabStrip.setIconOnlyMode(coverNow, pTabChipW, pTabChipGap)
        tabStrip.setChipHeightPx(if (actualLand) lMetrics.tabChipH else pTargetTabChipH)

        // State 1 (Closed): Left half = large 1:1 album art centered cleanly inside [leftL .. leftR] (<= w / 2)
        val lArtTopBound = lContentTop
        val lAvailArtH = (lBotBound - lArtTopBound).coerceAtLeast(dp(110))
        val lArtSide = min((lLeftW - dp(8)).coerceAtLeast(dp(110)), lAvailArtH)
        val lArtL = lMetrics.leftL + (lLeftW - lArtSide) / 2
        val lArtT = lArtTopBound + (lAvailArtH - lArtSide) / 2
        lArtRect.set(lArtL.toFloat(), lArtT.toFloat(), (lArtL + lArtSide).toFloat(), (lArtT + lArtSide).toFloat())
        lSpecRect.set(0f, h * 0.42f, w.toFloat(), h.toFloat())

        // State 1 (Closed): Right half = Controls strictly inside [rightL >= w/2 .. rightR] above enlarged modern tab strip
        val lPlayH = lMetrics.playSize; val lPlayW = lMetrics.playSize
        val lSkipH = lMetrics.skipSize; val lSkipW = lMetrics.skipSize
        val lSideSz = lMetrics.sideBtnSize
        val lActSz = lMetrics.actBtnSize
        val lTimeH = lMetrics.timeH
        val lSeekH = lMetrics.seekH
        val lChipH = lMetrics.chipH
        val lTitleBlockH = lMetrics.titleBlockH
        val lTitleTop = lMetrics.titleTop
        val lChipTop = lMetrics.chipTop
        val lSeekTop = lMetrics.seekTop
        val lTimeTop = lMetrics.timeTop
        val lCtrlTop = lMetrics.ctrlTop

        val lActStep = (lActSz - dp(2)).coerceAtLeast(dp(22))
        val lShareL = lRightR - lActSz
        val lPlL = if (canPl) lShareL - lActStep else lShareL
        val lLikeL = if (canLike) lPlL - lActStep else lPlL
        val lActT = lTitleTop + (lTitleBlockH - lActSz) / 2
        lShareRect.set(lShareL.toFloat(), lActT.toFloat(), (lShareL + lActSz).toFloat(), (lActT + lActSz).toFloat())
        lPlRect.set(lPlL.toFloat(), lActT.toFloat(), (lPlL + lActSz).toFloat(), (lActT + lActSz).toFloat())
        lLikeRect.set(lLikeL.toFloat(), lActT.toFloat(), (lLikeL + lActSz).toFloat(), (lActT + lActSz).toFloat())

        val lTitleR = (lLikeL - dp(4)).coerceAtLeast(lRightL + dp(60))
        lTitleRect.set(lRightL.toFloat(), lTitleTop.toFloat(), lTitleR.toFloat(), (lTitleTop + lMetrics.titleRowH).toFloat())
        lArtistRect.set(lRightL.toFloat(), (lTitleTop + lMetrics.artistTopOffset).toFloat(), lTitleR.toFloat(), (lTitleTop + lMetrics.artistBottomOffset).toFloat())

        lChipRect.set(lRightL.toFloat(), lChipTop.toFloat(), lRightR.toFloat(), (lChipTop + lChipH).toFloat())
        lSeekRect.set(lRightL.toFloat(), lSeekTop.toFloat(), lRightR.toFloat(), (lSeekTop + lSeekH).toFloat())
        lTimeRect.set((lRightL + dp(4)).toFloat(), lTimeTop.toFloat(), (lRightR - dp(4)).toFloat(), (lTimeTop + lTimeH).toFloat())

        val lCx = (lRightL + lRightR) / 2; val lCy = lCtrlTop + lPlayH / 2
        val lBtnGap = minOf(dp(10), ((lRightW - lPlayW - 2 * lSkipW - 2 * lSideSz) / 4).coerceAtLeast(dp(4)))
        val lPL = lCx - lPlayW / 2; val lPT = lCy - lPlayH / 2
        lPlayRect.set(lPL.toFloat(), lPT.toFloat(), (lPL + lPlayW).toFloat(), (lPT + lPlayH).toFloat())
        val lPrL = lPL - lBtnGap - lSkipW; val lPrT = lCy - lSkipH / 2
        lPrevRect.set(lPrL.toFloat(), lPrT.toFloat(), (lPrL + lSkipW).toFloat(), (lPrT + lSkipH).toFloat())
        val lNxL = lPL + lPlayW + lBtnGap; val lNxT = lCy - lSkipH / 2
        lNextRect.set(lNxL.toFloat(), lNxT.toFloat(), (lNxL + lSkipW).toFloat(), (lNxT + lSkipH).toFloat())
        lShuffleRect.set(lRightL.toFloat(), (lCy - lSideSz / 2).toFloat(), (lRightL + lSideSz).toFloat(), (lCy + lSideSz / 2).toFloat())
        lRepeatRect.set((lRightR - lSideSz).toFloat(), (lCy - lSideSz / 2).toFloat(), lRightR.toFloat(), (lCy + lSideSz / 2).toFloat())

        // State 2 (Landscape Tab Active — jacket in upper-left quadrant, compact controls strictly in bottom-left quadrant >= h/2 & <= w/2)
        val loColL = lMetrics.loColL
        val loColR = lMetrics.loColR
        val loColW = lMetrics.loColW
        val loArtTop = lMetrics.loArtTop
        loShowChip = false

        val loPlayH = lMetrics.loPlaySize; val loPlayW = lMetrics.loPlaySize
        val loSkipH = lMetrics.loSkipSize; val loSkipW = lMetrics.loSkipSize
        val loSideSz = lMetrics.loSideBtnSize
        val loActSz = lMetrics.loActBtnSize
        val loChipH = lMetrics.loChipH
        val loTimeH = lMetrics.loTimeH
        val loSeekH = lMetrics.loSeekH
        val loTitleBlockH = lMetrics.loTitleBlockH
        val loChipTop = lMetrics.loChipTop
        val loCtrlTop = lMetrics.loCtrlTop
        val loTimeTop = lMetrics.loTimeTop
        val loSeekTop = lMetrics.loSeekTop
        val loTitleTop = lMetrics.loTitleTop

        val loArtAvailH = (loTitleTop - dp(6) - loArtTop).coerceAtLeast(dp(84))
        val loArtSide = min((loColW - dp(4)).coerceAtLeast(dp(84)), loArtAvailH)
        val loArtL = loColL + (loColW - loArtSide) / 2
        val loArtT = loArtTop + (loArtAvailH - loArtSide) / 2
        loArtRect.set(loArtL.toFloat(), loArtT.toFloat(), (loArtL + loArtSide).toFloat(), (loArtT + loArtSide).toFloat())

        val loActStep = (loActSz - dp(2)).coerceAtLeast(dp(20))
        val loShareL = loColR - loActSz
        val loPlL = if (canPl) loShareL - loActStep else loShareL
        val loLikeL = if (canLike) loPlL - loActStep else loPlL
        val loActT = loTitleTop + (loTitleBlockH - loActSz) / 2
        loShareRect.set(loShareL.toFloat(), loActT.toFloat(), (loShareL + loActSz).toFloat(), (loActT + loActSz).toFloat())
        loPlRect.set(loPlL.toFloat(), loActT.toFloat(), (loPlL + loActSz).toFloat(), (loActT + loActSz).toFloat())
        loLikeRect.set(loLikeL.toFloat(), loActT.toFloat(), (loLikeL + loActSz).toFloat(), (loActT + loActSz).toFloat())

        val loTitleR = (loLikeL - dp(4)).coerceAtLeast(loColL + dp(60))
        loTitleRect.set(loColL.toFloat(), loTitleTop.toFloat(), loTitleR.toFloat(), (loTitleTop + lMetrics.loTitleRowH).toFloat())
        loArtistRect.set(loColL.toFloat(), (loTitleTop + lMetrics.loArtistTopOffset).toFloat(), loTitleR.toFloat(), (loTitleTop + lMetrics.loArtistBottomOffset).toFloat())

        loChipRect.set(loColL.toFloat(), loChipTop.toFloat(), loColR.toFloat(), (loChipTop + loChipH).toFloat())
        loSeekRect.set(loColL.toFloat(), loSeekTop.toFloat(), loColR.toFloat(), (loSeekTop + loSeekH).toFloat())
        loTimeRect.set((loColL + dp(2)).toFloat(), loTimeTop.toFloat(), (loColR - dp(2)).toFloat(), (loTimeTop + loTimeH).toFloat())

        val loCx = (loColL + loColR) / 2; val loCy = loCtrlTop + loPlayH / 2
        val loBtnGap = minOf(dp(6), ((loColW - loPlayW - 2 * loSkipW - 2 * loSideSz) / 4).coerceAtLeast(dp(3)))
        val loPL = loCx - loPlayW / 2; val loPT = loCy - loPlayH / 2
        loPlayRect.set(loPL.toFloat(), loPT.toFloat(), (loPL + loPlayW).toFloat(), (loPT + loPlayH).toFloat())
        val loPrL = loPL - loBtnGap - loSkipW; val loPrT = loCy - loSkipH / 2
        loPrevRect.set(loPrL.toFloat(), loPrT.toFloat(), (loPrL + loSkipW).toFloat(), (loPrT + loSkipH).toFloat())
        val loNxL = loPL + loPlayW + loBtnGap; val loNxT = loCy - loSkipH / 2
        loNextRect.set(loNxL.toFloat(), loNxT.toFloat(), (loNxL + loSkipW).toFloat(), (loNxT + loSkipH).toFloat())
        loShuffleRect.set(loColL.toFloat(), (loCy - loSideSz / 2).toFloat(), (loColL + loSideSz).toFloat(), (loCy + loSideSz / 2).toFloat())
        loRepeatRect.set((loColR - loSideSz).toFloat(), (loCy - loSideSz / 2).toFloat(), loColR.toFloat(), (loCy + loSideSz / 2).toFloat())

        // Right-half borderless inline stage (lyrics/queue/related above, 3 pill tabs anchored at bottom-right)
        val lTabTop = lBotBound - lMetrics.tabChipH
        lTabStripRect.set(lRightL.toFloat(), lTabTop.toFloat(), lRightR.toFloat(), lBotBound.toFloat())
        lInlineRect.set(lRightL.toFloat(), lContentTop.toFloat(), lRightR.toFloat(), (lTabTop - dp(8)).coerceAtLeast(lContentTop + dp(72)).toFloat())

        // Keep lCtrlScale / loCtrlScale relative to the laid-out Portrait button sizes (playH / actSz)
        lCtrlScale = lPlayH.toFloat() / playH.coerceAtLeast(1)
        loCtrlScale = loPlayH.toFloat() / playH.coerceAtLeast(1)
        lActScale = lActSz.toFloat() / actSz.coerceAtLeast(1)
        loActScale = loActSz.toFloat() / actSz.coerceAtLeast(1)

        // ==================== 3) BASE CHILD LAYOUTS (SCALED/TRANSLATED AT 60FPS) ====================
        val artBase = maxOf(pArtSide, lArtSide).coerceAtLeast(dp(120))
        xfOutArt.measure(MeasureSpec.makeMeasureSpec(artBase, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(artBase, MeasureSpec.EXACTLY))
        xfOutArt.layout(0, 0, artBase, artBase)
        art.measure(MeasureSpec.makeMeasureSpec(artBase, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(artBase, MeasureSpec.EXACTLY))
        art.layout(0, 0, artBase, artBase)
        artSeekOverlay.measure(MeasureSpec.makeMeasureSpec(artBase, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(artBase, MeasureSpec.EXACTLY))
        artSeekOverlay.layout(0, 0, artBase, artBase)

        val lSz = dp(40)
        loader.measure(MeasureSpec.makeMeasureSpec(lSz, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(lSz, MeasureSpec.EXACTLY))
        loader.layout(0, 0, lSz, lSz)

        shareBtn.measure(MeasureSpec.makeMeasureSpec(actSz, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(actSz, MeasureSpec.EXACTLY))
        shareBtn.layout(pShareL, pActT, pShareL + actSz, pActT + actSz)
        playlistBtn.measure(MeasureSpec.makeMeasureSpec(actSz, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(actSz, MeasureSpec.EXACTLY))
        playlistBtn.layout(pPlL, pActT, pPlL + actSz, pActT + actSz)
        like.measure(MeasureSpec.makeMeasureSpec(actSz, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(actSz, MeasureSpec.EXACTLY))
        like.layout(pLikeL, pActT, pLikeL + actSz, pActT + actSz)

        playBtn.measure(MeasureSpec.makeMeasureSpec(playW, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(playH, MeasureSpec.EXACTLY))
        playBtn.layout(pPL, pPT, pPL + playW, pPT + playH)
        prevBtn.measure(MeasureSpec.makeMeasureSpec(skipW, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(skipH, MeasureSpec.EXACTLY))
        prevBtn.layout(pPrL, pPrT, pPrL + skipW, pPrT + skipH)
        nextBtn.measure(MeasureSpec.makeMeasureSpec(skipW, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(skipH, MeasureSpec.EXACTLY))
        nextBtn.layout(pNxL, pNxT, pNxL + skipW, pNxT + skipH)
        shuffleBtn.measure(MeasureSpec.makeMeasureSpec(sideBtnSz, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(sideBtnSz, MeasureSpec.EXACTLY))
        shuffleBtn.layout(pShuffleL, pCy - sideBtnSz / 2, pShuffleL + sideBtnSz, pCy + sideBtnSz / 2)
        repeatBtn.measure(MeasureSpec.makeMeasureSpec(sideBtnSz, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(sideBtnSz, MeasureSpec.EXACTLY))
        repeatBtn.layout(pRepeatL, pCy - sideBtnSz / 2, pRepeatL + sideBtnSz, pCy + sideBtnSz / 2)

        // ==================== 4) MINI PILL ANCHOR RECT (SIZE-CLASS & LIQUID GLASS ALIGNED) ====================
        if (coverNow) {
            // Cover display: Mini Player occupies all remaining left space at the EXACT height & Y of the right compact 3-icon Floating Tab
            val dock = app.soniva.ui.CoverBottomDockMath.compute(w, h, Insets.left, Insets.right, Insets.bottom, Theme.density, hasPlayer = true)
            miniShell.set(dock.miniL.toFloat(), dock.dockTop.toFloat(), dock.miniR.toFloat(), dock.dockBottom.toFloat())
        } else {
            val navH = main.navBarHeight()
            val solP = (Theme.appThemeP + Theme.graphiteAppP).coerceIn(0f, 1f)
            val floatingTabs = app.soniva.TabBarStyle.isFloating()
            val dockPadDp = 16f
            val mPadH = dp(if (floatingTabs) dockPadDp else lerp(12f, 16f, solP))
            val mSafeL = Insets.left + mPadH
            val mSafeR = w - Insets.right - mPadH
            val mSafeW = (mSafeR - mSafeL).coerceAtLeast(dp(220))
            val isCurLand = actualLand
            val solRegularW = floatingTabs && solP > 0.5f && app.soniva.ui.HigLayout.traitsOf(main, this, isCurLand).isRegularWidth
            val miniW = when {
                solRegularW -> minOf(mSafeW, dp(428)) // 460dp nav outer - 2*16dp = 428dp exact 1:1 edge alignment!
                isCurLand -> minOf(mSafeW, dp(520))
                else -> mSafeW
            }
            val centerMini = solRegularW || isCurLand
            val miniL = if (centerMini) ((w - miniW) / 2).coerceIn(mSafeL, (mSafeR - miniW).coerceAtLeast(mSafeL)) else mSafeL
            val miniH = dp(if (isCurLand) 52f else lerp(60f, 56f, solP))
            val miniGapBot = dp(lerp(4f, 6f, solP))
            val miniB = (h - navH - miniGapBot).coerceAtLeast(miniH + dp(12))
            miniShell.set(miniL.toFloat(), (miniB - miniH).toFloat(), (miniL + miniW).toFloat(), miniB.toFloat())
        }
        layoutIfChanged(chipPopup, 0, 0, w, h, forceIfRequested = true)

        applyMorphLayout()
    }

    fun applyExpand(pRaw: Float) {
        expandP = pRaw.coerceIn(0f, 1f)
        if (expandP < 0.05f && drawerP > 0.01f) drawerSpring.snapTo(0f)
        if (expandP < 0.70f && chipPopup.isOpen) chipPopup.dismiss(immediate = true)
        applyMorphLayout()
    }

    private fun layoutIfChanged(v: View, l: Int, t: Int, r: Int, b: Int, forceIfRequested: Boolean = false) {
        val ww = (r - l).coerceAtLeast(1)
        val hh = (b - t).coerceAtLeast(1)
        if (v.left != l || v.top != t || v.width != ww || v.height != hh || (forceIfRequested && v.isLayoutRequested)) {
            v.measure(MeasureSpec.makeMeasureSpec(ww, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(hh, MeasureSpec.EXACTLY))
            v.layout(l, t, l + ww, t + hh)
        }
    }

    /** Continuously morphs every shared view between mini pill (expandP=0) and portrait/landscape full player (expandP=1, landP=0..1). */
    private fun applyMorphLayout() {
        val w = width; val h = height
        if (w <= 0 || h <= 0 || art.width <= 0) return
        val p = expandP
        val lpF = landP
        val tx = shellTx * (1f - p)
        val pressSc = lerp(miniPressScale, 1f, p)

        // 1) Shell bounds (mini pill -> full screen)
        val sL = lerp(miniShell.left, 0f, p) + tx
        val sT = lerp(miniShell.top, 0f, p)
        val sR = lerp(miniShell.right, w.toFloat(), p) + tx
        val sB = lerp(miniShell.bottom, h.toFloat(), p)
        curShell.set(sL, sT, sR, sB)
        val miniRad = if (isCoverCompact) miniShell.height() / 2f else lerp(miniShell.height() / 2f, dpf(18f), solidAppP)
        val sRad = lerp(miniRad, 0f, p)

        shellGlass.radius = sRad
        shellGlass.rim = p < 0.85f
        shellGlass.paused = p > 0.92f
        shellGlass.alpha = (1f - ((p - 0.55f) / 0.45f).coerceIn(0f, 1f))
        layoutIfChanged(shellGlass, sL.roundToInt(), sT.roundToInt(), sR.roundToInt(), sB.roundToInt())
        shellGlass.scaleX = pressSc; shellGlass.scaleY = pressSc

        backdropClip.cornerRadius = sRad
        backdropClip.alpha = (p * 1.18f).coerceIn(0f, 1f)
        val oldClipL = backdropClip.left; val oldClipT = backdropClip.top
        layoutIfChanged(backdropClip, sL.roundToInt(), sT.roundToInt(), sR.roundToInt(), sB.roundToInt())
        if (evArtP > 0.01f && (backdropClip.left != oldClipL || backdropClip.top != oldClipT)) {
            scrim.invalidate()
        }

        // Inline stage choreography:
        // - Portrait (lpF=0): Jacket & Title/Artist glide smoothly UP to the compact top-left header,
        //   middle clutter (topBarRow, 3-chip row, like/playlist/share) gently dissolves away to open the inline stage,
        //   while Controls (Seekbar, TimeRow, Transport Row, Bottom 3 Tabs) remain 100% intact in place!
        // - Landscape (lpF=1): Jacket + Controls glide into the left column while the inline stage fills the right column.
        val portDrawerP = drawerP * (1f - lpF)
        val dContentA = 1f
        val dContentSc = 1f
        val dContentTy = 0f
        val artDrawerA = 1f
        val artDrawerSc = 1f
        val artDrawerTy = 0f
        val midClearA = (1f - portDrawerP * 1.85f).coerceIn(0f, 1f)
        val midClearTy = -dpf(14f) * portDrawerP

        val openPadH = if (isCoverCompact) dp(14) else dp(sidePadDp)
        val pOpenHeaderTopF = Insets.top + dpf(if (isCoverCompact) 12f else 16f)
        val pOpenArtSzF = dpf(if (isCoverCompact) 34f else 50f)
        val pOpenArtCX = openPadH + pOpenArtSzF * 0.5f
        val pOpenArtCY = pOpenHeaderTopF + pOpenArtSzF * 0.5f
        val pOpenTitleL = openPadH + pOpenArtSzF + dpf(if (isCoverCompact) 8f else 12f)
        val pOpenTitleR = (w - openPadH - dpf(40f) - dpf(42f) * lyricsSettingsBtnP).coerceAtLeast(pOpenTitleL + dpf(80f))
        val pOpenTitleT = pOpenHeaderTopF + dpf(if (isCoverCompact) 1f else 3f)
        val pOpenArtistT = pOpenHeaderTopF + dpf(if (isCoverCompact) 17f else 27f)

        val portArtCX = if (isCoverCompact && p > 0.5f) {
            // Smoothly glide the compact header jacket into top-left without flashing a huge foreground square over the full-bleed cover
            pOpenArtCX
        } else {
            lerp(pArtRect.centerX(), pOpenArtCX, portDrawerP)
        }
        val portArtCY = if (isCoverCompact && p > 0.5f) {
            lerp(pOpenArtCY + dpf(16f), pOpenArtCY, portDrawerP)
        } else {
            lerp(pArtRect.centerY(), pOpenArtCY, portDrawerP)
        }
        val portArtSide = if (isCoverCompact && p > 0.5f) {
            lerp(pOpenArtSzF * 0.84f, pOpenArtSzF, portDrawerP)
        } else {
            lerp(pArtRect.width(), pOpenArtSzF, portDrawerP)
        }
        val portTitleL = lerp(pTitleRect.left, pOpenTitleL, portDrawerP)
        val portTitleR = lerp(pTitleRect.right, pOpenTitleR, portDrawerP)
        val portTitleT = lerp(pTitleRect.top, pOpenTitleT, portDrawerP)
        val portArtistT = lerp(pArtistRect.top, pOpenArtistT, portDrawerP)

        // 2-stage interpolation: Landscape interpolates closed (drawerP=0) <-> left-column under jacket (drawerP=1); then Portrait <-> Landscape by lpF
        val ltArtCX = lerp(lArtRect.centerX(), loArtRect.centerX(), drawerP)
        val ltArtCY = lerp(lArtRect.centerY(), loArtRect.centerY(), drawerP)
        val ltArtSide = lerp(lArtRect.width(), loArtRect.width(), drawerP)
        val ltTitleL = lerp(lTitleRect.left, loTitleRect.left, drawerP)
        val ltTitleR = lerp(lTitleRect.right, loTitleRect.right, drawerP)
        val ltTitleT = lerp(lTitleRect.top, loTitleRect.top, drawerP)
        val ltArtistT = lerp(lArtistRect.top, loArtistRect.top, drawerP)
        val ltSeekL = lerp(lSeekRect.left, loSeekRect.left, drawerP)
        val ltSeekR = lerp(lSeekRect.right, loSeekRect.right, drawerP)
        val ltSeekCY = lerp(lSeekRect.centerY(), loSeekRect.centerY(), drawerP)
        val ltSeekH = lerp(lSeekRect.height(), loSeekRect.height(), drawerP)
        val ltPlayCX = lerp(lPlayRect.centerX(), loPlayRect.centerX(), drawerP)
        val ltPlayCY = lerp(lPlayRect.centerY(), loPlayRect.centerY(), drawerP)
        val ltPrevCX = lerp(lPrevRect.centerX(), loPrevRect.centerX(), drawerP)
        val ltNextCX = lerp(lNextRect.centerX(), loNextRect.centerX(), drawerP)
        val ltCtrlSc = lerp(lCtrlScale, loCtrlScale, drawerP)
        val ltActSc = lerp(lActScale, loActScale, drawerP)

        val fArtCX = lerp(portArtCX, ltArtCX, lpF)
        val fArtCY = lerp(portArtCY, ltArtCY, lpF)
        val fArtSide = lerp(portArtSide, ltArtSide, lpF)
        val fTitleL = lerp(portTitleL, ltTitleL, lpF)
        val fTitleR = lerp(portTitleR, ltTitleR, lpF)
        val fTitleT = lerp(portTitleT, ltTitleT, lpF)
        val fArtistT = lerp(portArtistT, ltArtistT, lpF)
        val fSeekL = lerp(pSeekRect.left, ltSeekL, lpF)
        val fSeekR = lerp(pSeekRect.right, ltSeekR, lpF)
        val fSeekCY = lerp(pSeekRect.centerY(), ltSeekCY, lpF)
        val fSeekH = lerp(pSeekRect.height(), ltSeekH, lpF)
        val fPlayCX = lerp(pPlayRect.centerX(), ltPlayCX, lpF)
        val fPlayCY = lerp(pPlayRect.centerY(), ltPlayCY, lpF)
        val fPrevCX = lerp(pPrevRect.centerX(), ltPrevCX, lpF)
        val fNextCX = lerp(pNextRect.centerX(), ltNextCX, lpF)
        val fCtrlSc = lerp(1f, ltCtrlSc, lpF)
        val fActSc = lerp(1f, ltActSc, lpF)

        // 2) Artwork + Dual-Jacket Crossfade Stage
        val liftP = 1f - (1f - p) * (1f - p)
        val scaleP = p * p * (3f - 2f * p)
        val mArtSz = dpf(if (isCoverCompact) 36f else if (miniShell.height() < dp(58)) 40f else 42f)
        val mArtPadL = dpf(MiniPlayerTitleMath.ART_LEFT_PAD_DP)
        val mArtCX = miniShell.left + mArtPadL + mArtSz / 2f + tx
        val mArtCY = miniShell.centerY() - dp(1)
        val artW = art.width.toFloat().coerceAtLeast(1f)
        val swipeWeight = ((p - 0.90f) / 0.10f).coerceIn(0f, 1f) * (1f - portDrawerP)
        val xfVis = xfStageP * ((p - 0.80f) / 0.20f).coerceIn(0f, 1f) * (1f - portDrawerP)
        val stageW = if (isCoverCompact) {
            (w - 2 * dp(12)).toFloat().coerceAtLeast(dpf(140f))
        } else {
            lerp((w - 2 * dp(sidePadDp)).toFloat(), fArtSide, lpF).coerceAtLeast(dpf(140f))
        }
        val stageTop = if (isCoverCompact) {
            (pTopBarRect.bottom + dp(2)).coerceAtLeast(dpf(32f))
        } else {
            (fArtCY - fArtSide * 0.5f).coerceAtLeast(lerp(pTopBarRect.bottom, lTopBarRect.bottom, lpF) + dp(4))
        }
        val stageBot = if (isCoverCompact) {
            (pTitleRect.top - dp(4)).coerceAtLeast(stageTop + dpf(110f))
        } else {
            fArtCY + fArtSide * 0.5f
        }
        val xfStage = CrossfadeStageMath.computeStage(
            stageCX = if (isCoverCompact) w * 0.5f else fArtCX,
            stageTop = stageTop,
            stageBot = stageBot,
            stageW = stageW,
            dualGap = dpf(if (isCoverCompact) 10f else 12f),
            topChipReserve = dpf(if (isCoverCompact) 30f else 38f),
            labelReserve = dpf(if (isCoverCompact) 40f else 48f),
            minSide = dpf(if (isCoverCompact) 58f else 68f),
        )

        val solidPortSide = w.toFloat().coerceAtLeast(dpf(120f))
        val solidLandSide = min(h.toFloat(), w * 0.52f).coerceAtLeast(dpf(120f))
        val solidFullSide = lerp(solidPortSide, solidLandSide, lpF)
        val solidMixPose = SolidMixMorphMath.compute(
            expandP = p,
            xfVis = xfVis,
            xfActive = xfActive,
            xfProg = xfProg,
            solidArtP = solidArtP,
            portDrawerP = portDrawerP,
            isCoverCompact = isCoverCompact,
            matArtSide = fArtSide,
            solidFullSide = solidFullSide,
            dualSide = xfStage.dualSide,
        )
        if (solidMixPose.shouldFlushDeferredBleed && deferredSolidBleedBmp != null) {
            val staged = deferredSolidBleedBmp
            val stagedUpgrade = deferredSolidBleedUpgrade
            deferredSolidBleedBmp = null
            deferredSolidBleedUpgrade = false
            if (staged != null && !staged.isRecycled && (PlayerTheme.isSolidArt() || solidArtP > 0.01f)) {
                fullBleedArt.setBitmap(staged, isUpgrade = stagedUpgrade, allowCrossfade = false)
            }
        }

        val inXfMode = xfVis > 0.01f
        val targetFullCX = when {
            !inXfMode -> fArtCX
            xfActive -> xfStage.rightCX + dpf(36f) * (1f - xfVis)
            else -> lerp(fArtCX, xfStage.rightCX, xfVis)
        }
        val targetFullCY = when {
            !inXfMode -> fArtCY
            xfActive -> xfStage.artCY
            else -> lerp(fArtCY, xfStage.artCY, xfVis)
        }
        val targetFullSide = when {
            !inXfMode -> fArtSide
            xfActive -> xfStage.dualSide * solidMixPose.incomingCardScale
            else -> lerp(fArtSide, xfStage.dualSide, xfVis)
        }
        // Solid Artwork shares the EXACT Material center (targetFullCX, targetFullCY).
        // During MIX Entry (xfActive), incoming Track B stays pure Material (solidWeight = 0) while Track A shrinks into the left Material card;
        // During MIX Exit (!xfActive), incoming Track B expands smoothly from right Material card -> full-bleed Solid.
        val solidBackdropWeight = solidMixPose.backdropSolidWeight
        val solidWeight = solidMixPose.incomingArtSolidWeight
        val leanWeight = if (isCoverCompact) 0f else leanArtP * (1f - xfVis) * (1f - portDrawerP)
        val evArtWeight = if (isCoverCompact) 0f else evArtP * (1f - xfVis)
        val matWeight = (1f - solidWeight - leanWeight - evArtWeight).coerceIn(0f, 1f)
        val leanFullSide = targetFullSide * 0.94f
        val evFullSide = targetFullSide * lerp(0.89f, 1f, portDrawerP)
        val effArtSide = targetFullSide * matWeight + solidFullSide * solidWeight + leanFullSide * leanWeight + evFullSide * evArtWeight

        val pauseShrink = lerp(1f - 0.075f * pauseDimP * (1f - portDrawerP), 1f, solidWeight)
        val artScaleProg = lerp(scaleP, p, solidWeight)
        val artYProg = lerp(liftP, p, solidWeight)
        val baseArtSc = lerp(mArtSz / artW, (effArtSide / artW) * pauseShrink, artScaleProg) * pressSc * artDrawerSc
        // Non-Material themes slide horizontally ONLY (tilt, shrink, and swipe-fade apply exclusively to Material!)
        val finalArtSc = baseArtSc * lerp(1f, artSwipeScale, swipeWeight * matWeight)
        val curArtCX = lerp(mArtCX, targetFullCX, p) + artSwipeTx * swipeWeight * (1f - solidWeight)
        val curArtCY = lerp(mArtCY, targetFullCY, artYProg) + artDrawerTy
        art.scaleX = finalArtSc; art.scaleY = finalArtSc
        art.translationX = curArtCX - artW / 2f
        art.translationY = curArtCY - artW / 2f
        art.rotation = artSwipeRot * swipeWeight * matWeight

        val inArtFocusA = if (inXfMode && xfActive) (xfVis * lerp(0.76f, 1f, xfProg)) else 1f
        val morph = SolidBleed.expandMorph(solidMixPose.effSolidExpandP)
        val solidArtVis = solidBackdropWeight * morph.bleedAlpha * artDrawerA
        val solidPauseBreath = 1f + 0.03f * (1f - pauseDimP) * ((p - 0.85f) / 0.15f).coerceIn(0f, 1f)
        val ambScale = lerp(1.04f, 1f, morph.bleedAlpha) * solidPauseBreath * (1f + 0.02f * solidSkipBlurP)
        val bleedRefCX = if (xfActive && inXfMode) lerp(fArtCX, xfStage.leftCX, xfVis) else curArtCX
        val bleedRefCY = if (xfActive && inXfMode) lerp(fArtCY, xfStage.artCY, xfVis) + artDrawerTy else curArtCY
        val bleedRefSide = if (xfActive && inXfMode) lerp(solidFullSide, xfStage.dualSide, xfVis) else (artW * finalArtSc)
        val shpScale = (bleedRefSide / solidFullSide.coerceAtLeast(1f)) * solidPauseBreath * (1f + 0.02f * solidSkipBlurP)
        val effPauseDim = SolidBleed.pauseDimForExpand(pauseDimP, p)
        scrim.setDim(effPauseDim)
        scrim.setCoverMode(isCoverCompact && xfVis < 0.995f, maxOf(portDrawerP, xfVis * 0.85f))
        scrim.setArtTheme(solidBackdropWeight * morph.bleedAlpha, evArtWeight * p, lpF, drawerP * lpF)
        if (isCoverCompact) {
            // Smoothly dissolve the full-bleed cover photo into the clean dark backdrop as the drawer or dual-jacket MIX opens!
            val dOutRaw = (portDrawerP / 0.44f).coerceIn(0f, 1f)
            val dOutSmooth = dOutRaw * dOutRaw * (3f - 2f * dOutRaw)
            val coverVis = ((p - 0.10f) / 0.72f).coerceIn(0f, 1f) * (1f - dOutSmooth) * (1f - xfVis)
            val swPull = (coverSwipePull * swipeWeight).coerceIn(0f, 1f)
            val effCoverAlpha = coverVis * lerp(1f, coverSwipeAlpha, swipeWeight)
            if (effCoverAlpha > 0.005f) {
                if (coverFullArt.visibility != View.VISIBLE) coverFullArt.visibility = View.VISIBLE
                coverFullArt.alpha = effCoverAlpha
                val cBreath = 1f + 0.03f * (1f - pauseDimP) * ((p - 0.85f) / 0.15f).coerceIn(0f, 1f)
                val cScale = lerp(cBreath, 0.92f, dOutSmooth) * lerp(1f, CoverSwipeMath.MIN_SCALE, swPull)
                coverFullArt.scaleX = cScale
                coverFullArt.scaleY = cScale
                coverFullArt.translationX = coverSwipeTx * swipeWeight
                coverFullArt.cornerRadius = dpf(CoverSwipeMath.cornerDpForPull(swPull))
            } else if (coverFullArt.visibility != View.GONE) {
                coverFullArt.visibility = View.GONE
            }
            val cueVis = coverSwipeCueVisP * swipeWeight
            if (cueVis > 0.01f && coverSwipeDir != 0) {
                if (coverSwipeCue.visibility != View.VISIBLE) coverSwipeCue.visibility = View.VISIBLE
                layoutIfChanged(coverSwipeCue, 0, 0, w, h)
                coverSwipeCue.update(
                    dir = coverSwipeDir,
                    vis = cueVis,
                    commit = coverSwipeCueCommitP,
                    centerY = (pTopBarRect.bottom + pTitleRect.top) * 0.5f,
                    scheme = liveSch,
                    evFrac = evCtrlP,
                )
            } else if (coverSwipeCue.visibility != View.GONE) {
                coverSwipeCue.visibility = View.GONE
            }
        } else {
            if (coverFullArt.visibility != View.GONE) coverFullArt.visibility = View.GONE
            if (coverSwipeCue.visibility != View.GONE) coverSwipeCue.visibility = View.GONE
        }
        val anchorCX = if (isLand) ltArtCX else pArtRect.centerX()
        val anchorCY = if (isLand) ltArtCY else pArtRect.centerY()
        fullBleedArt.update(
            alpha = solidArtVis,
            cxFrac = (anchorCX / w.toFloat()).coerceIn(0.10f, 0.90f),
            cyFrac = (anchorCY / h.toFloat()).coerceIn(0.15f, 0.70f),
            landFrac = lpF,
            ambScale = ambScale,
            shpScale = shpScale,
            pivX = bleedRefCX,
            pivY = bleedRefCY,
            blurP = maxOf(solidSkipBlurP, morph.bleedBlurMix),
        )
        // ArtView progressively feathers ALL 4 edges (top/bottom AND left/right) during Solid expand/exit -> zero hard edges mid-flight!
        val artHideForSolid = solidWeight * morph.artHide
        val artHideForCover = if (isCoverCompact) {
            val expHide = ((p - 0.20f) / 0.42f).coerceIn(0f, 1f)
            val drInRaw = ((portDrawerP - 0.20f) / 0.62f).coerceIn(0f, 1f)
            val drInSmooth = drInRaw * drInRaw * (3f - 2f * drInRaw)
            expHide * (1f - drInSmooth) * (1f - xfVis)
        } else 0f
        val isArtLand = lpF >= 0.5f
        art.edgeFeatherLandscape = isArtLand
        art.edgeFeatherV = solidWeight * (if (isArtLand) morph.artEdgeFeatherSecondary else morph.artEdgeFeatherPrimary)
        art.edgeFeatherH = solidWeight * (if (isArtLand) morph.artEdgeFeatherPrimary else morph.artEdgeFeatherSecondary)
        art.edgeFeatherSpanV = if (isArtLand) morph.artSecondarySpan else 0.16f
        art.edgeFeatherSpanH = if (isArtLand) 0.16f else morph.artSecondarySpan
        art.dimAlpha = solidWeight * effPauseDim * 0.30f
        art.alpha = lerp(1f, artSwipeAlpha, swipeWeight * matWeight) * artDrawerA * inArtFocusA * (1f - maxOf(artHideForSolid, artHideForCover))
        val circleRadDp = (artW / 2f) / Theme.density
        val solidMiniArtRadDp = (9f * (artW / mArtSz.coerceAtLeast(1f))).coerceAtMost(circleRadDp)
        val miniArtRadDp = lerp(circleRadDp, solidMiniArtRadDp, solidAppP)
        val matRadDp = lerp(miniArtRadDp, lerp(if (isCoverCompact) Shape.M else Shape.XL, Shape.L, xfVis), p)
        val effSolidRadP = solidMixPose.effSolidExpandP
        val solidEntryStartRadDp = if (inXfMode) Shape.L else Shape.XL
        val solidRadDp = if (effSolidRadP >= 0.62f) {
            lerp(solidEntryStartRadDp, 0f, ((effSolidRadP - 0.62f) / 0.38f).coerceIn(0f, 1f))
        } else if (inXfMode) {
            Shape.L
        } else {
            val u = (1f - effSolidRadP / 0.62f).coerceIn(0f, 1f)
            lerp(Shape.XL, miniArtRadDp, u * u)
        }
        val leanRadDp = lerp(miniArtRadDp, lerp(0f, Shape.S, xfVis), p)
        val evRadDp = lerp(miniArtRadDp, 13f, p)
        val baseFullRadDp = matRadDp * matWeight + solidRadDp * solidWeight + leanRadDp * leanWeight + evRadDp * evArtWeight
        val pushedHeaderRadDp = (10f * (artW / effArtSide.coerceAtLeast(1f))).coerceAtMost(circleRadDp)
        art.radiusDp = lerp(baseFullRadDp, pushedHeaderRadDp, portDrawerP)
        val artRimA = evArtWeight * ((p - 0.50f) / 0.50f).coerceIn(0f, 1f) * artDrawerA * inArtFocusA * (1f - portDrawerP)
        val artRimCol = if (sch.dark) 0xFF333333.toInt() else 0xFFD4D4D4.toInt()
        art.borderColor = if (artRimA > 0.02f) ColorMath.withAlpha(artRimCol, artRimA) else 0

        val haloStrength = evArtWeight * ((p - 0.35f) / 0.65f).coerceIn(0f, 1f) * artDrawerA * inArtFocusA * (1f - portDrawerP)
        nothingArtHalo.lightMode = !sch.dark
        nothingArtHalo.strength = haloStrength
        if (haloStrength > 0.01f) {
            val padPx = dp(18)
            val drawnSide = (artW * finalArtSc).roundToInt().coerceAtLeast(dp(40))
            val haloSz = drawnSide + padPx * 2
            layoutIfChanged(nothingArtHalo, 0, 0, haloSz, haloSz)
            nothingArtHalo.translationX = curArtCX - haloSz * 0.5f
            nothingArtHalo.translationY = curArtCY - haloSz * 0.5f
            nothingArtHalo.rotation = art.rotation
            nothingArtHalo.artCornerPx = (dpf(art.radiusDp) * finalArtSc).coerceAtLeast(dpf(6f))
            nothingArtHalo.playingGlow = 1f - pauseDimP
        }

        // Outgoing previous song jacket (in Solid mode: shrinks & rounds smoothly from full-bleed Solid -> left Material card; exits left as Material card)
        if (xfVis > 0.01f) {
            val outBaseCX = if (isCoverCompact) w * 0.5f else fArtCX
            val outBaseCY = if (isCoverCompact) xfStage.artCY else fArtCY
            val outArtCX = if (xfActive) lerp(outBaseCX, xfStage.leftCX, xfVis) else (xfStage.leftCX - dpf(28f) * (1f - xfVis))
            val outArtCY = if (xfActive) lerp(outBaseCY, xfStage.artCY, xfVis) else xfStage.artCY
            val outArtSide = (if (xfActive) lerp(solidMixPose.outgoingStartSide, xfStage.dualSide, xfVis) else xfStage.dualSide) * lerp(1f, 0.93f, xfProg)
            val outSc = (outArtSide / artW) * artDrawerSc
            val outFeatherW = solidMixPose.outgoingFeatherWeight
            val outHideForSolid = if (xfActive) solidBackdropWeight * morph.artHide else 0f
            xfOutArt.visibility = View.VISIBLE
            xfOutArt.scaleX = outSc; xfOutArt.scaleY = outSc
            xfOutArt.translationX = outArtCX - artW / 2f
            xfOutArt.translationY = outArtCY - artW / 2f + artDrawerTy
            xfOutArt.radiusDp = solidMixPose.outgoingRadiusDp
            xfOutArt.edgeFeatherLandscape = isArtLand
            xfOutArt.edgeFeatherV = outFeatherW * (if (isArtLand) morph.artEdgeFeatherSecondary else morph.artEdgeFeatherPrimary)
            xfOutArt.edgeFeatherH = outFeatherW * (if (isArtLand) morph.artEdgeFeatherPrimary else morph.artEdgeFeatherSecondary)
            xfOutArt.edgeFeatherSpanV = if (isArtLand) morph.artSecondarySpan else 0.16f
            xfOutArt.edgeFeatherSpanH = if (isArtLand) 0.16f else morph.artSecondarySpan
            xfOutArt.alpha = (if (xfActive) lerp(1f, 0.56f, xfProg) else xfVis * 0.56f) * artDrawerA * (1f - outHideForSolid)
        } else {
            xfOutArt.edgeFeatherV = 0f
            xfOutArt.edgeFeatherH = 0f
            xfOutArt.visibility = View.GONE
        }

        // Sync edge double-tap seek feedback overlay (full-screen soft radial in Solid & Cover modes -> ZERO cut edges!)
        if ((isCoverCompact || solidArtP > 0.5f) && xfVis < 0.05f && p > 0.85f) {
            val isL = lpF >= 0.5f
            layoutIfChanged(artSeekOverlay, 0, 0, w, h)
            artSeekOverlay.scaleX = 1f; artSeekOverlay.scaleY = 1f
            artSeekOverlay.translationX = 0f; artSeekOverlay.translationY = 0f
            artSeekOverlay.rotation = 0f
            artSeekOverlay.cornerRadius = 0f
            artSeekOverlay.solidMode = true
            artSeekOverlay.isLandSolid = isL
            artSeekOverlay.focalCX = if (isL) targetFullCX else w * 0.5f
            artSeekOverlay.focalCY = targetFullCY + artDrawerTy
            artSeekOverlay.focalW = if (isL) solidLandSide else w.toFloat()
            artSeekOverlay.focalH = if (isL) {
                if (drawerP > 0.5f) (loTitleRect.top - lTopBarRect.bottom).coerceAtLeast(dpf(110f)) else h.toFloat()
            } else {
                pTitleRect.top.coerceAtLeast(dpf(140f))
            }
        } else {
            val awI = art.width.coerceAtLeast(1)
            layoutIfChanged(artSeekOverlay, 0, 0, awI, awI)
            artSeekOverlay.scaleX = finalArtSc; artSeekOverlay.scaleY = finalArtSc
            artSeekOverlay.translationX = art.translationX
            artSeekOverlay.translationY = art.translationY
            artSeekOverlay.rotation = art.rotation
            artSeekOverlay.cornerRadius = dpf(art.radiusDp)
            artSeekOverlay.solidMode = false
        }

        // Sync Wide Backdrop Audio Spectrum view (blooms upward from bottom edge as Mini Player expands -> Full Now Playing)
        if (!Prefs.spectrumEnabled) {
            if (spectrumView.visibility != View.GONE) {
                spectrumView.visibility = View.GONE
                spectrumView.syncLoop()
            }
        } else {
            val spReveal = ((p - 0.28f) / 0.72f).coerceIn(0f, 1f) * (1f - drawerP * 2.0f).coerceIn(0f, 1f)
            if (spReveal <= 0.005f) {
                spectrumView.alpha = 0f
                spectrumView.setStyleParams(sch, 0f, 0f)
            } else {
                if (spectrumView.visibility != View.VISIBLE) spectrumView.visibility = View.VISIBLE
                val spL = lerp(pSpecRect.left, lSpecRect.left, lpF)
                val spT = lerp(pSpecRect.top, lSpecRect.top, lpF)
                val spR = lerp(pSpecRect.right, lSpecRect.right, lpF)
                val spB = lerp(pSpecRect.bottom, lSpecRect.bottom, lpF)
                layoutIfChanged(spectrumView, spL.roundToInt(), spT.roundToInt(), spR.roundToInt(), spB.roundToInt())
                spectrumView.alpha = 1f
                spectrumView.setStyleParams(liveSch, spReveal, spReveal)
            }
        }

        // Center loader directly over artwork
        loader.translationX = targetFullCX - loader.width / 2f
        loader.translationY = targetFullCY - loader.height / 2f + artDrawerTy

        // 3) Transport buttons (on narrow Cover mini pill, show Play/Pause only while collapsed and blossom Prev/Next on expand)
        val mSkipH = dpf(if (compact) 28f else 32f)
        val mPlayH = dpf(if (compact || isCoverCompact) 34f else 38f)
        val mSkipW = pPrevRect.width() * (mSkipH / pPrevRect.height())
        val mPlayW = pPlayRect.width() * (mPlayH / pPlayRect.height())
        val mBtnGap = dpf(2f)
        val mNextCX: Float
        val mPlayCX: Float
        val mPrevCX: Float
        if (isCoverCompact) {
            mPlayCX = miniShell.right - dp(9) - mPlayW / 2f + tx
            mPrevCX = mPlayCX - mPlayW * 0.45f
            mNextCX = mPlayCX + mPlayW * 0.35f
        } else {
            mNextCX = miniShell.right - dp(9) - mSkipW / 2f + tx
            mPlayCX = mNextCX - mSkipW / 2f - mBtnGap - mPlayW / 2f
            mPrevCX = mPlayCX - mPlayW / 2f - mBtnGap - mSkipW / 2f
        }
        val mCtrlCY = miniShell.centerY() - dp(if (isCoverCompact) 0 else 1)
        val ctrlArcY = kotlin.math.sin(p * Math.PI).toFloat() * dpf(20f) * (1f - lpF * 0.45f)
        val curCtrlCY = lerp(mCtrlCY, fPlayCY, p) + ctrlArcY + dContentTy

        val playSc = lerp(mPlayH / pPlayRect.height(), fCtrlSc, p) * pressSc * dContentSc
        playBtn.springs.baseScale = playSc
        playBtn.translationX = lerp(mPlayCX, fPlayCX, p) - pPlayRect.centerX()
        playBtn.translationY = curCtrlCY - pPlayRect.centerY()
        playBtn.alpha = dContentA

        val skipSolidBoost = lerp(1f, 1.14f, solidCtrlP * p)
        val miniSkipVis = if (isCoverCompact) ((p - 0.14f) / 0.34f).coerceIn(0f, 1f) else 1f
        val skipSc = lerp(mSkipH / pPrevRect.height(), fCtrlSc, p) * pressSc * dContentSc * skipSolidBoost
        prevBtn.springs.baseScale = skipSc
        prevBtn.translationX = lerp(mPrevCX, fPrevCX, p) - pPrevRect.centerX()
        prevBtn.translationY = curCtrlCY - pPrevRect.centerY()
        prevBtn.alpha = dContentA * miniSkipVis

        nextBtn.springs.baseScale = skipSc
        nextBtn.translationX = lerp(mNextCX, fNextCX, p) - pNextRect.centerX()
        nextBtn.translationY = curCtrlCY - pNextRect.centerY()
        nextBtn.alpha = dContentA * miniSkipVis

        // Blend prev/play/next container, outline ring & icon colours smoothly from mini pill (p=0) -> full player (p=1)
        val appSch = Theme.scheme
        val matCtrlW = (1f - solidCtrlP - leanCtrlP - evCtrlP).coerceIn(0f, 1f)
        val borderlessOrRingW = (solidCtrlP + leanCtrlP).coerceIn(0f, 1f)
        val fgInk = if (sch.dark) Color.WHITE else sch.onSurface
        playBtn.miniExpandP = p
        playBtn.solidAppFrac = solidAppP
        playBtn.solidIconTint = ColorMath.blend(appSch.onSurface, fgInk, p)
        val fullVisP = ((p - 0.15f) / 0.85f).coerceIn(0f, 1f)
        val fillCtrlW = (matCtrlW + evCtrlP).coerceIn(0f, 1f)
        val evSkipFill = if (sch.dark) 0xFFEDEDED.toInt() else 0xFFFFFFFF.toInt()
        val evDarkIc = 0xFF0A0A0A.toInt()
        val skipBaseCont = if (fillCtrlW > 0.01f) ColorMath.blend(sch.secondaryContainer, evSkipFill, (evCtrlP / fillCtrlW).coerceIn(0f, 1f)) else sch.secondaryContainer
        val skipCont = ColorMath.withAlpha(skipBaseCont, fullVisP * fillCtrlW)
        val leanRingA = 0.86f * fullVisP * leanCtrlP
        val skipRing = ColorMath.withAlpha(fgInk, leanRingA)
        val matOrLightSkipIc = ColorMath.blend(sch.onSecondaryContainer, fgInk, borderlessOrRingW)
        val fullSkipIcon = ColorMath.blend(matOrLightSkipIc, evDarkIc, evCtrlP)
        val skipIcon = ColorMath.blend(appSch.onSurface, fullSkipIcon, p)
        if (prevBtn.containerTint != skipCont) prevBtn.containerTint = skipCont
        if (nextBtn.containerTint != skipCont) nextBtn.containerTint = skipCont
        if (prevBtn.ringColor != skipRing) prevBtn.ringColor = skipRing
        if (nextBtn.ringColor != skipRing) nextBtn.ringColor = skipRing
        if (prevBtn.tint != skipIcon) {
            prevBtn.tint = skipIcon
            nextBtn.tint = skipIcon
        }

        // 4) Title & Artist (mini -> full morph + 60fps GPU-only dual-jacket crossfade migration:
        //    previous song glides smoothly from normal title slot -> under LEFT jacket;
        //    incoming song starts under RIGHT jacket -> springs crisply into normal title slot via GPU transform!)
        val mTitleL = MiniPlayerTitleMath.miniTitleLeft(
            miniShellLeft = miniShell.left,
            artLeftPadPx = mArtPadL,
            miniArtSizePx = mArtSz,
            titleGapPx = dpf(MiniPlayerTitleMath.TITLE_GAP_FROM_ART_DP),
            swipeTx = tx,
        )
        val mTitleR = if (isCoverCompact) {
            (mPlayCX - mPlayW / 2f - dp(4)).coerceAtLeast(mTitleL + dp(40))
        } else {
            (mPrevCX - mSkipW / 2f - dp(4)).coerceAtLeast(mTitleL + dp(40))
        }
        val mTitleT = miniShell.centerY() - dp(if (isCoverCompact) 16 else 18)
        val mArtistT = miniShell.centerY() + dp(1)

        val inUnderRightP = if (inXfMode) ((1f - xfHandoffP) * xfVis).coerceIn(0f, 1f) else 0f
        val rightLabelL = xfStage.rightCX - xfStage.dualSide * 0.5f
        val dualTitleTop = xfStage.labelTop + dpf(8f)
        val dualArtistTop = dualTitleTop + dpf(19f)

        // Keep mini title snugly next to the mini jacket at p=0 (both Portrait & Landscape!) while clearing the growing jacket during Portrait mid-expand
        val curTL = MiniPlayerTitleMath.resolveTitleLeft(
            miniTitleL = mTitleL,
            fullTitleL = fTitleL,
            artRightEdge = curArtCX + (artW * finalArtSc) * 0.5f,
            clearGapPx = dpf(MiniPlayerTitleMath.TITLE_GAP_FROM_ART_DP),
            expandP = p,
            landP = lpF,
        )
        val curTR = lerp(mTitleR, fTitleR, p)
        val curTW = (curTR - curTL).roundToInt().coerceAtLeast(dp(20))
        val curTT = lerp(mTitleT, fTitleT, p) + dContentTy
        val curAT = lerp(mArtistT, fArtistT, p) + dContentTy

        val basePortTitleSp = if (isCoverCompact) 18.5f else 24f
        val basePortArtistSp = if (isCoverCompact) 12.5f else 16f
        val portFullTitleSp = lerp(basePortTitleSp * portraitFontScale, if (isCoverCompact) 14.5f else 17.5f, portDrawerP)
        val portFullArtistSp = lerp(basePortArtistSp * portraitFontScale, if (isCoverCompact) 11f else 13.5f, portDrawerP)
        val baseFullTitleSp = lerp(portFullTitleSp, lerp(20f, 14f, drawerP), lpF)
        val baseFullArtistSp = lerp(portFullArtistSp, lerp(13.5f, 11f, drawerP), lpF)
        val targetTSp = (lerp(13.5f, baseFullTitleSp, p) * 2f).roundToInt() / 2f
        val targetASp = (lerp(11.5f, baseFullArtistSp, p) * 2f).roundToInt() / 2f
        val targetTimeSp = if ((lpF > 0.5f && drawerP > 0.5f) || isCoverCompact) 10f else 11.5f
        if (targetTimeSp != lastTimeSp) {
            lastTimeSp = targetTimeSp
            tPos.setTextSize(TypedValue.COMPLEX_UNIT_SP, targetTimeSp)
            tDur.setTextSize(TypedValue.COMPLEX_UNIT_SP, targetTimeSp)
        }
        val wantBold = p > 0.45f && leanCtrlP < 0.5f
        if (targetTSp != lastTitleSp || wantBold != lastTitleBold) {
            lastTitleSp = targetTSp; lastTitleBold = wantBold
            title.textSizeSp = targetTSp
            title.bold = wantBold
            titleNeedLayout = true
        }
        if (targetASp != lastArtistSp) {
            lastArtistSp = targetASp
            artist.textSizeSp = targetASp
            artistNeedLayout = true
        }
        val wantMarquee = (p <= 0.02f || (p >= 0.98f && inUnderRightP < 0.02f)) && !landSpring.isRunning && !drawerSpring.isRunning
        title.marqueeActive = wantMarquee
        title.dragEnabled = p >= 0.90f && inUnderRightP < 0.02f
        title.centerWhenFits = false
        title.textShadow = isCoverCompact && p > 0.45f
        artist.marqueeActive = wantMarquee
        artist.dragEnabled = p >= 0.90f && inUnderRightP < 0.02f
        artist.centerWhenFits = false
        artist.textShadow = isCoverCompact && p > 0.45f
        val tCol = ColorMath.blend(appSch.onSurface, if (isCoverCompact) Color.WHITE else sch.onSurface, p)
        title.textColor = tCol
        val aCol = ColorMath.blend(appSch.onSurfaceVariant, if (isCoverCompact) 0xE6FFFFFF.toInt() else sch.onSurfaceVariant, p)
        artist.textColor = aCol

        val tL = curTL.roundToInt(); val tT = curTT.roundToInt()
        if (titleNeedLayout || title.left != tL || title.top != tT || title.width != curTW) {
            titleNeedLayout = false
            title.measure(MeasureSpec.makeMeasureSpec(curTW, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(dp(36), MeasureSpec.AT_MOST))
            title.layout(tL, tT, tL + curTW, tT + title.measuredHeight)
        }
        val aT = curAT.roundToInt()
        if (artistNeedLayout || artist.left != tL || artist.top != aT || artist.width != curTW) {
            artistNeedLayout = false
            artist.measure(MeasureSpec.makeMeasureSpec(curTW, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(dp(26), MeasureSpec.AT_MOST))
            artist.layout(tL, aT, tL + curTW, aT + artist.measuredHeight)
        }

        val homeTitleW = (fTitleR - fTitleL).coerceAtLeast(dpf(60f))
        val dualTitleSc = min(13.5f / baseFullTitleSp.coerceAtLeast(12f), xfStage.dualSide / homeTitleW).coerceIn(0.48f, 0.85f)
        val dualArtistSc = min(11.5f / baseFullArtistSp.coerceAtLeast(10f), xfStage.dualSide / homeTitleW).coerceIn(0.55f, 0.88f)
        val inTitleEnterA = if (inXfMode && xfActive) xfVis else 1f
        if (inUnderRightP > 0.002f) {
            val enterSlideX = if (xfActive) dpf(24f) * (1f - xfVis) * inUnderRightP else 0f
            val scT = lerp(1f, dualTitleSc, inUnderRightP)
            title.pivotX = 0f; title.pivotY = 0f
            title.scaleX = scT; title.scaleY = scT
            title.translationX = lerp(0f, rightLabelL - curTL, inUnderRightP) + enterSlideX
            title.translationY = lerp(0f, (dualTitleTop + dContentTy) - curTT, inUnderRightP)

            val scA = lerp(1f, dualArtistSc, inUnderRightP)
            artist.pivotX = 0f; artist.pivotY = 0f
            artist.scaleX = scA; artist.scaleY = scA
            artist.translationX = lerp(0f, rightLabelL - curTL, inUnderRightP) + enterSlideX
            artist.translationY = lerp(0f, (dualArtistTop + dContentTy) - curAT, inUnderRightP)
        } else {
            val coverTitleTx = if (isCoverCompact) coverSwipeTx * 0.42f * swipeWeight else 0f
            val coverTitleFade = if (isCoverCompact) lerp(1f, 0.42f, (coverSwipePull * swipeWeight).coerceIn(0f, 1f)) else 1f
            if (title.scaleX != 1f || title.translationX != coverTitleTx || title.translationY != 0f) {
                title.scaleX = 1f; title.scaleY = 1f; title.translationX = coverTitleTx; title.translationY = 0f
            }
            if (artist.scaleX != 1f || artist.translationX != coverTitleTx || artist.translationY != 0f) {
                artist.scaleX = 1f; artist.scaleY = 1f; artist.translationX = coverTitleTx; artist.translationY = 0f
            }
            title.alpha = dContentA * inTitleEnterA * coverTitleFade
            artist.alpha = dContentA * inTitleEnterA * coverTitleFade
        }
        if (inUnderRightP > 0.002f) {
            title.alpha = dContentA * inTitleEnterA
            artist.alpha = dContentA * inTitleEnterA
        }

        // Outgoing previous song title & artist: laid out ONCE at home rect and migrated via 60fps GPU transform -> under LEFT jacket
        if (xfVis > 0.01f) {
            val oHomeW = homeTitleW.roundToInt().coerceAtLeast(dp(60))
            val oHomeL = fTitleL.roundToInt()
            val oHomeTT = fTitleT.roundToInt()
            val oHomeAT = fArtistT.roundToInt()
            val oTSp = (baseFullTitleSp * 2f).roundToInt() / 2f
            val oASp = (baseFullArtistSp * 2f).roundToInt() / 2f
            if (oTSp != lastOutTitleSp) {
                lastOutTitleSp = oTSp
                xfOutTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, oTSp)
                xfOutTitle.typeface = Fonts.weight(700, solid = false)
                if (App.sdk < 21) xfOutTitle.paint.isFakeBoldText = true
                outTitleNeedLayout = true
            }
            if (oASp != lastOutArtistSp) {
                lastOutArtistSp = oASp
                xfOutArtist.setTextSize(TypedValue.COMPLEX_UNIT_SP, oASp)
                xfOutArtist.typeface = Fonts.weight(400, solid = false)
                outArtistNeedLayout = true
            }
            xfOutTitle.setTextColor(sch.onSurface)
            xfOutArtist.setTextColor(sch.onSurfaceVariant)
            if (outTitleNeedLayout || xfOutTitle.left != oHomeL || xfOutTitle.top != oHomeTT || xfOutTitle.width != oHomeW) {
                outTitleNeedLayout = false
                xfOutTitle.measure(MeasureSpec.makeMeasureSpec(oHomeW, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(dp(36), MeasureSpec.AT_MOST))
                xfOutTitle.layout(oHomeL, oHomeTT, oHomeL + oHomeW, oHomeTT + xfOutTitle.measuredHeight)
            }
            if (outArtistNeedLayout || xfOutArtist.left != oHomeL || xfOutArtist.top != oHomeAT || xfOutArtist.width != oHomeW) {
                outArtistNeedLayout = false
                xfOutArtist.measure(MeasureSpec.makeMeasureSpec(oHomeW, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(dp(24), MeasureSpec.AT_MOST))
                xfOutArtist.layout(oHomeL, oHomeAT, oHomeL + oHomeW, oHomeAT + xfOutArtist.measuredHeight)
            }
            val leftLabelL = xfStage.leftCX - xfStage.dualSide * 0.5f
            val oMoveP = if (xfActive) xfVis else 1f
            val oExitSlideX = if (xfActive) 0f else -dpf(24f) * (1f - xfVis)
            val oScT = lerp(1f, dualTitleSc, oMoveP)
            xfOutTitle.pivotX = 0f; xfOutTitle.pivotY = 0f
            xfOutTitle.scaleX = oScT; xfOutTitle.scaleY = oScT
            xfOutTitle.translationX = lerp(0f, leftLabelL - oHomeL, oMoveP) + oExitSlideX
            xfOutTitle.translationY = lerp(0f, dualTitleTop - oHomeTT, oMoveP) + dContentTy

            val oScA = lerp(1f, dualArtistSc, oMoveP)
            xfOutArtist.pivotX = 0f; xfOutArtist.pivotY = 0f
            xfOutArtist.scaleX = oScA; xfOutArtist.scaleY = oScA
            xfOutArtist.translationX = lerp(0f, leftLabelL - oHomeL, oMoveP) + oExitSlideX
            xfOutArtist.translationY = lerp(0f, dualArtistTop - oHomeAT, oMoveP) + dContentTy

            val outLabelA = (if (xfActive) lerp(1f, 0.52f, xfProg) else xfVis * 0.52f) * dContentA
            xfOutTitle.visibility = View.VISIBLE; xfOutTitle.alpha = outLabelA
            xfOutArtist.visibility = View.VISIBLE; xfOutArtist.alpha = outLabelA
        } else {
            xfOutTitle.visibility = View.GONE
            xfOutArtist.visibility = View.GONE
        }

        // 5) Seekbar (simple slim horizontal bar inside mini pill bottom -> full interactive wavy seekbar!)
        val mSeekL = miniShell.left + dp(if (isCoverCompact) 18 else 24) + tx
        val mSeekR = miniShell.right - dp(if (isCoverCompact) 18 else 24) + tx
        val mSeekH = dp(6)
        val mSeekCY = miniShell.bottom - dp(3)
        val curSL = lerp(mSeekL, fSeekL, p)
        val curSR = lerp(mSeekR, fSeekR, p)
        val curSH = lerp(mSeekH.toFloat(), fSeekH, p).roundToInt().coerceAtLeast(dp(4))
        val curSCY = lerp(mSeekCY, fSeekCY, liftP) + dContentTy
        val curSW = (curSR - curSL).roundToInt().coerceAtLeast(dp(20))
        val curST = (curSCY - curSH / 2f).roundToInt()
        val seekCrossClear = if (p <= 0.02f || p >= 0.98f) 1f else (abs(curSCY - curCtrlCY) / dpf(28f)).coerceIn(0f, 1f)
        seek.expandFraction = p
        applySeekColors(liveSch)
        layoutIfChanged(seek, curSL.roundToInt(), curST, curSL.roundToInt() + curSW, curST + curSH)
        seek.alpha = dContentA * (0.22f + 0.78f * seekCrossClear)

        // 6) Full-player-only extras (strictly hidden when collapsed; interpolate cleanly between portrait & landscape!)
        val showExtras = p > 0.40f
        val extraA = if (showExtras) (((p - 0.40f) / 0.60f).coerceIn(0f, 1f)) * dContentA else 0f
        val topBarA = if (showExtras) (((p - 0.40f) / 0.60f).coerceIn(0f, 1f)) * artDrawerA else 0f
        val extraVis = if (showExtras) View.VISIBLE else View.GONE

        if (showExtras) {
            layoutIfChanged(
                topBarRow,
                lerp(pTopBarRect.left, lTopBarRect.left, lpF).roundToInt(),
                lerp(pTopBarRect.top, lTopBarRect.top, lpF).roundToInt(),
                lerp(pTopBarRect.right, lTopBarRect.right, lpF).roundToInt(),
                lerp(pTopBarRect.bottom, lTopBarRect.bottom, lpF).roundToInt(),
                forceIfRequested = true
            )
            layoutIfChanged(
                timeRow,
                lerp(pTimeRect.left, lerp(lTimeRect.left, loTimeRect.left, drawerP), lpF).roundToInt(),
                lerp(pTimeRect.top, lerp(lTimeRect.top, loTimeRect.top, drawerP), lpF).roundToInt(),
                lerp(pTimeRect.right, lerp(lTimeRect.right, loTimeRect.right, drawerP), lpF).roundToInt(),
                lerp(pTimeRect.bottom, lerp(lTimeRect.bottom, loTimeRect.bottom, drawerP), lpF).roundToInt(),
                forceIfRequested = true
            )
            val chipRowL = lerp(pChipRect.left, lerp(lChipRect.left, loChipRect.left, drawerP), lpF)
            val chipRowR = lerp(pChipRect.right, lerp(lChipRect.right, loChipRect.right, drawerP), lpF)
            val chipRowT = lerp(pChipRect.top, lerp(lChipRect.top, loChipRect.top, drawerP), lpF)
            val chipRowW = (chipRowR - chipRowL).roundToInt().coerceAtLeast(dp(80))
            val chipH = lerp(pChipRect.height(), lerp(lChipRect.height(), loChipRect.height(), drawerP), lpF).roundToInt().coerceAtLeast(dp(22))
            val chipGap = dp(6)

            // 3-chip row: [Device (left)] [YTM/SC (next to device)] ...... [BPM (far right, when known)]
            val homeBpmT = chipRowT.roundToInt()
            var bpmW = 0
            var homeBpmL = chipRowR.roundToInt()
            if (hasCurBpm) {
                val bpmNeedLay = bpmChip.isLayoutRequested
                val maxBpmW = (chipRowW * 0.34f).roundToInt().coerceAtLeast(dp(56))
                bpmChip.measure(MeasureSpec.makeMeasureSpec(maxBpmW, MeasureSpec.AT_MOST), MeasureSpec.makeMeasureSpec(chipH, MeasureSpec.EXACTLY))
                bpmW = bpmChip.measuredWidth.coerceAtMost(maxBpmW)
                homeBpmL = (chipRowR - bpmW).roundToInt()
                if (bpmNeedLay) {
                    bpmChip.measure(MeasureSpec.makeMeasureSpec(bpmW.coerceAtLeast(1), MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(chipH.coerceAtLeast(1), MeasureSpec.EXACTLY))
                    bpmChip.layout(homeBpmL, homeBpmT, homeBpmL + bpmW, homeBpmT + chipH)
                } else {
                    layoutIfChanged(bpmChip, homeBpmL, homeBpmT, homeBpmL + bpmW, homeBpmT + chipH, forceIfRequested = true)
                }
                bpmChip.pivotX = bpmW * 0.5f; bpmChip.pivotY = chipH * 0.5f
            }

            var srcW = 0
            if (showSourceChipOnly) {
                val maxSrcW = (chipRowW * 0.32f).roundToInt().coerceAtLeast(dp(44))
                sourceChip.measure(MeasureSpec.makeMeasureSpec(maxSrcW, MeasureSpec.AT_MOST), MeasureSpec.makeMeasureSpec(chipH, MeasureSpec.EXACTLY))
                srcW = sourceChip.measuredWidth.coerceAtMost(maxSrcW)
            }

            val reservedRight = (if (hasCurBpm) bpmW + chipGap else 0) + (if (showSourceChipOnly) srcW + chipGap else 0)
            val maxDevW = (chipRowW - reservedRight).coerceAtLeast(dp(54))
            deviceChip.measure(MeasureSpec.makeMeasureSpec(maxDevW, MeasureSpec.AT_MOST), MeasureSpec.makeMeasureSpec(chipH, MeasureSpec.EXACTLY))
            val devW = deviceChip.measuredWidth.coerceAtMost(maxDevW)
            val devL = chipRowL.roundToInt()
            layoutIfChanged(deviceChip, devL, homeBpmT, devL + devW, homeBpmT + chipH, forceIfRequested = true)
            deviceChip.pivotX = devW * 0.5f; deviceChip.pivotY = chipH * 0.5f

            if (showSourceChipOnly) {
                val srcL = devL + devW + chipGap
                layoutIfChanged(sourceChip, srcL, homeBpmT, srcL + srcW, homeBpmT + chipH, forceIfRequested = true)
                sourceChip.pivotX = srcW * 0.5f; sourceChip.pivotY = chipH * 0.5f
            }

            // Per-jacket BPM chips during crossfade: GPU translation only (zero relayout!)
            if (xfVis > 0.01f && hasCurBpm) {
                val floatRightL = xfStage.rightCX - bpmW * 0.5f
                bpmChip.translationX = lerp(0f, floatRightL - homeBpmL, xfVis)
                bpmChip.translationY = lerp(dContentTy, xfStage.chipTop - homeBpmT + artDrawerTy, xfVis)
            } else {
                bpmChip.translationX = 0f
                bpmChip.translationY = dContentTy
            }

            if (xfVis > 0.01f && showOutBpmChip) {
                val maxOutW = xfStage.dualSide.roundToInt().coerceAtLeast(dp(64))
                xfOutBpmChip.measure(MeasureSpec.makeMeasureSpec(maxOutW, MeasureSpec.AT_MOST), MeasureSpec.makeMeasureSpec(chipH, MeasureSpec.EXACTLY))
                val outW = xfOutBpmChip.measuredWidth.coerceAtMost(maxOutW)
                layoutIfChanged(xfOutBpmChip, 0, 0, outW, chipH, forceIfRequested = true)
                val outX = if (xfActive) xfStage.leftCX - outW * 0.5f else (xfStage.leftCX - outW * 0.5f - dpf(24f) * (1f - xfVis))
                xfOutBpmChip.translationX = outX
                xfOutBpmChip.translationY = xfStage.chipTop + artDrawerTy
            }

            like.springs.baseScale = fActSc * lerp(1f, 0.90f, portDrawerP)
            like.translationX = lerp(pLikeRect.centerX(), lerp(lLikeRect.centerX(), loLikeRect.centerX(), drawerP), lpF) - pLikeRect.centerX()
            like.translationY = lerp(pLikeRect.centerY(), lerp(lLikeRect.centerY(), loLikeRect.centerY(), drawerP), lpF) - pLikeRect.centerY() + midClearTy

            playlistBtn.springs.baseScale = fActSc * lerp(1f, 0.90f, portDrawerP)
            playlistBtn.translationX = lerp(pPlRect.centerX(), lerp(lPlRect.centerX(), loPlRect.centerX(), drawerP), lpF) - pPlRect.centerX()
            playlistBtn.translationY = lerp(pPlRect.centerY(), lerp(lPlRect.centerY(), loPlRect.centerY(), drawerP), lpF) - pPlRect.centerY() + midClearTy

            shareBtn.springs.baseScale = fActSc * lerp(1f, 0.90f, portDrawerP)
            shareBtn.translationX = lerp(pShareRect.centerX(), lerp(lShareRect.centerX(), loShareRect.centerX(), drawerP), lpF) - pShareRect.centerX()
            shareBtn.translationY = lerp(pShareRect.centerY(), lerp(lShareRect.centerY(), loShareRect.centerY(), drawerP), lpF) - pShareRect.centerY() + midClearTy

            shuffleBtn.springs.baseScale = fCtrlSc
            shuffleBtn.translationX = lerp(pShuffleRect.centerX(), lerp(lShuffleRect.centerX(), loShuffleRect.centerX(), drawerP), lpF) - pShuffleRect.centerX()
            shuffleBtn.translationY = lerp(pShuffleRect.centerY(), lerp(lShuffleRect.centerY(), loShuffleRect.centerY(), drawerP), lpF) - pShuffleRect.centerY()

            repeatBtn.springs.baseScale = fCtrlSc
            repeatBtn.translationX = lerp(pRepeatRect.centerX(), lerp(lRepeatRect.centerX(), loRepeatRect.centerX(), drawerP), lpF) - pRepeatRect.centerX()
            repeatBtn.translationY = lerp(pRepeatRect.centerY(), lerp(lRepeatRect.centerY(), loRepeatRect.centerY(), drawerP), lpF) - pRepeatRect.centerY()
        }

        if (p > 0.45f) {
            layoutIfChanged(
                tabStrip,
                lerp(pTabStripRect.left, lTabStripRect.left, lpF).roundToInt(),
                lerp(pTabStripRect.top, lTabStripRect.top, lpF).roundToInt(),
                lerp(pTabStripRect.right, lTabStripRect.right, lpF).roundToInt(),
                lerp(pTabStripRect.bottom, lTabStripRect.bottom, lpF).roundToInt(),
                forceIfRequested = true,
            )
            layoutIfChanged(
                inlineStage,
                lerp(pInlineRect.left, lInlineRect.left, lpF).roundToInt(),
                lerp(pInlineRect.top, lInlineRect.top, lpF).roundToInt(),
                lerp(pInlineRect.right, lInlineRect.right, lpF).roundToInt(),
                lerp(pInlineRect.bottom, lInlineRect.bottom, lpF).roundToInt(),
                forceIfRequested = true,
            )
        }

        val chipHideForStage = (if (!loShowChip) (1f - drawerP * lpF * 1.6f).coerceIn(0f, 1f) else 1f) * midClearA
        val actFadeForXf = (1f - inUnderRightP * 0.85f).coerceIn(0f, 1f) * midClearA
        val effTopBarA = topBarA * midClearA
        topBarRow.visibility = if (showExtras && effTopBarA > 0.02f) View.VISIBLE else View.GONE
        topBarRow.alpha = effTopBarA
        topBarRow.translationY = -dpf(12f) * portDrawerP
        timeRow.visibility = extraVis; timeRow.alpha = extraA; timeRow.translationY = 0f
        like.visibility = if (showExtras && actFadeForXf > 0.02f && canLikeCurrent()) View.VISIBLE else View.GONE; like.alpha = extraA * actFadeForXf
        playlistBtn.visibility = if (showExtras && actFadeForXf > 0.02f && canPlaylistCurrent()) View.VISIBLE else View.GONE; playlistBtn.alpha = extraA * actFadeForXf
        shareBtn.visibility = if (showExtras && actFadeForXf > 0.02f) View.VISIBLE else View.GONE; shareBtn.alpha = extraA * actFadeForXf
        val hideDevForMorph = chipPopup.isMorphingChip(deviceChip)
        val hideBpmForMorph = chipPopup.isMorphingChip(bpmChip)
        val devStagger = ((p - 0.42f) / 0.42f).coerceIn(0f, 1f)
        val srcStagger = ((p - 0.48f) / 0.42f).coerceIn(0f, 1f)
        val bpmStagger = ((p - 0.54f) / 0.42f).coerceIn(0f, 1f)

        val devVisA = extraA * chipHideForStage * devStagger
        deviceChip.visibility = if (showExtras && devVisA > 0.02f) View.VISIBLE else View.GONE
        deviceChip.alpha = if (hideDevForMorph) 0f else devVisA
        deviceChip.springs.baseScale = lerp(0.84f, 1f, devStagger) * devChipPopP * lerp(1f, 0.90f, portDrawerP)
        deviceChip.translationY = midClearTy + dpf(6f) * (1f - devStagger)

        val srcAnim = sourceChipVisP * srcStagger
        val srcVisA = extraA * chipHideForStage * srcAnim
        sourceChip.visibility = if (showExtras && srcVisA > 0.02f) View.VISIBLE else View.GONE
        sourceChip.alpha = srcVisA
        sourceChip.springs.baseScale = lerp(0.78f, 1f, srcAnim) * lerp(1f, 0.90f, portDrawerP)
        sourceChip.translationY = midClearTy + dpf(6f) * (1f - srcAnim)

        val bpmAnim = bpmChipVisP * bpmStagger
        val bpmChipAlpha = if (bpmAnim <= 0.02f || hideBpmForMorph) 0f else if (xfVis > 0.02f) extraA * bpmAnim * (if (xfActive) lerp(0.78f, 1f, xfProg) else 1f) else extraA * chipHideForStage * bpmAnim
        bpmChip.visibility = if (showExtras && (bpmChipAlpha > 0.02f || (hasCurBpm && hideBpmForMorph && midClearA > 0.1f))) View.VISIBLE else View.GONE
        bpmChip.alpha = bpmChipAlpha
        bpmChip.springs.baseScale = lerp(0.76f, 1f, bpmAnim) * BpmCounterMath.chipRollScale(bpmRollDimP) * lerp(1f, 0.90f, portDrawerP)
        if (xfVis <= 0.01f) bpmChip.translationY = midClearTy + dpf(6f) * (1f - bpmAnim)
        val outBpmA = if (showExtras && xfVis > 0.02f && showOutBpmChip) {
            (if (xfActive) lerp(1f, 0.54f, xfProg) else xfVis * 0.54f) * extraA
        } else 0f
        xfOutBpmChip.visibility = if (outBpmA > 0.02f) View.VISIBLE else View.GONE
        xfOutBpmChip.alpha = outBpmA
        shuffleBtn.visibility = if (isCoverCompact) View.GONE else extraVis; shuffleBtn.alpha = if (isCoverCompact) 0f else extraA
        repeatBtn.visibility = if (isCoverCompact) View.GONE else extraVis; repeatBtn.alpha = if (isCoverCompact) 0f else extraA
        tabStrip.visibility = if (p > 0.45f) View.VISIBLE else View.GONE
        tabStrip.alpha = if (p > 0.45f) ((p - 0.45f) / 0.55f).coerceIn(0f, 1f) else 0f
        if (p <= 0.45f) {
            inlineStage.visibility = View.GONE
            topCollapseZone.visibility = View.GONE
        }

        applyDrawerVisuals()
    }

    private fun applyDrawer(pRaw: Float) {
        drawerP = pRaw.coerceIn(0f, 1f)
        applyMorphLayout()
    }

    private fun applyDrawerVisuals() {
        val p = drawerP
        val expVis = ((expandP - 0.45f) / 0.55f).coerceIn(0f, 1f)
        val rawStage = ((p - 0.08f) / 0.92f).coerceIn(0f, 1f)
        val eased = rawStage * rawStage * (3f - 2f * rawStage)
        val showStage = p > 0.015f && expandP > 0.45f
        inlineStage.visibility = if (showStage) View.VISIBLE else View.GONE
        if (showStage) {
            inlineStage.alpha = eased * expVis
            inlineStage.pivotX = inlineStage.width * 0.5f
            inlineStage.pivotY = inlineStage.height * 0.40f
            val sc = lerp(0.94f, 1f, eased)
            inlineStage.scaleX = sc
            inlineStage.scaleY = sc
            inlineStage.translationY = (1f - eased) * dpf(24f)
            sheetScroll.visibility = View.VISIBLE
        } else {
            sheetScroll.visibility = View.INVISIBLE
            syncedLyrics?.stopTicker()
        }
        tabStrip.setOpenProgress(p)
        val portOpen = p * (1f - landP).coerceIn(0f, 1f)
        val showCollapse = expandP > 0.5f && portOpen > 0.14f
        topCollapseZone.visibility = if (showCollapse) View.VISIBLE else View.GONE
        if (showCollapse) {
            val colA = ((portOpen - 0.14f) / 0.86f).coerceIn(0f, 1f) * expVis
            topCollapseZone.alpha = colA
            topCollapseZone.translationY = -(1f - portOpen) * dpf(10f)
            val showLyrGear = lyricsSettingsBtnP > 0.02f
            topLyricsSettingsBtn.visibility = if (showLyrGear) View.VISIBLE else View.GONE
            if (showLyrGear) {
                topLyricsSettingsBtn.alpha = lyricsSettingsBtnP
                val lSc = lerp(0.76f, 1f, lyricsSettingsBtnP)
                topLyricsSettingsBtn.scaleX = lSc
                topLyricsSettingsBtn.scaleY = lSc
                topLyricsSettingsBtn.translationX = (1f - lyricsSettingsBtnP) * dpf(12f)
            }
        } else {
            topLyricsSettingsBtn.visibility = View.GONE
        }
        val wantLyrGear = expandP > 0.5f && drawerP > 0.14f && sheetTab == 1 && landP < 0.5f
        val wantLyrTarget = if (wantLyrGear) 1f else 0f
        if (abs(lyricsSettingsBtnSpring.target - wantLyrTarget) > 0.01f) {
            lyricsSettingsBtnSpring.animateTo(wantLyrTarget, Motion.spatialFast)
        }
        // In Landscape, swap the top-bar DSEE/EQ icon smoothly into Lyrics Settings whenever Lyrics is open
        val wantLandLyrics = expandP > 0.5f && landP >= 0.5f && drawerP > 0.14f && sheetTab == 1
        if (wantLandLyrics != landFxIsLyricsMode) {
            landFxIsLyricsMode = wantLandLyrics
            topFxBtn.setIconPath(if (wantLandLyrics) Ic.SETTINGS else Ic.EQUALIZER)
            topFxBtn.contentDescription = if (wantLandLyrics) "歌詞設定" else "DSEE・イコライザー"
            topFxBtn.springs.scale.snapTo(0.68f)
            topFxBtn.springs.scale.animateTo(1f, Motion.spatialFast)
        }
        if (showStage && sheetTab == 1) syncedLyrics?.ensureTicker()
    }

    // --------------------------------------------------------------- unified touch dispatch (passthrough outside mini pill!)

    private var touchMode = 0 // 0=none, 1=miniTapOrDrag, 2=fullArtSwipe, 3=fullDismissDrag, 4=coverMiniPlayExpanded, 5=coverTabExpanded
    private var downX = 0f
    private var downY = 0f
    private var dragAxis = 0 // 1=vert, 2=horiz
    private var vt: VelocityTracker? = null
    private var lastArtTapAtMs = 0L
    private var lastArtTapDir = 0
    private var seekComboUntilMs = 0L
    private var seekComboDir = 0
    private var seekComboSec = 0

    private fun fireHaptic(strong: Boolean = false) {
        val code = when {
            strong -> android.view.HapticFeedbackConstants.VIRTUAL_KEY
            Build.VERSION.SDK_INT >= 21 -> android.view.HapticFeedbackConstants.CLOCK_TICK
            else -> android.view.HapticFeedbackConstants.KEYBOARD_TAP
        }
        try {
            performHapticFeedback(code, android.view.HapticFeedbackConstants.FLAG_IGNORE_VIEW_SETTING)
        } catch (_: Throwable) { }
    }

    private fun performArtEdgeSeek(dir: Int, totalSec: Int, stepSec: Int) {
        if (Player.current == null) return
        val dur = Player.duration
        val target = ArtSeekEdge.computeTarget(Player.position, dur, dir, ArtSeekEdge.stepMs(stepSec))
        fireHaptic(strong = false)
        Player.seekTo(target)
        if (dur > 0L) seek.animateProgressTo((target.toFloat() / dur).coerceIn(0f, 1f))
        val pt = fmtTime(target)
        lastPosText = pt
        tPos.text = pt
        artSeekOverlay.flash(dir, totalSec)
    }

    private fun hitChild(v: View, x: Float, y: Float): Boolean {
        if (v.visibility != View.VISIBLE || v.alpha < 0.1f) return false
        val cx = (v.left + v.right) / 2f + v.translationX
        val cy = (v.top + v.bottom) / 2f + v.translationY
        val pad = dp(if (isCoverCompact && (v === prevBtn || v === playBtn || v === nextBtn || v === tabStrip)) 8 else 4)
        val hw = (v.width * v.scaleX) / 2f + pad
        val hh = (v.height * v.scaleY) / 2f + pad
        return x >= cx - hw && x <= cx + hw && y >= cy - hh && y <= cy + hh
    }

    /** Generous expanded touch zone around the Cover Mini Player Play/Pause button (larger than its 34dp visual circle). */
    private fun hitMiniPlayExpanded(x: Float, y: Float, extraDp: Int = 0): Boolean {
        if (!isCoverCompact || expandP >= 0.08f) return false
        val ex = dp(extraDp)
        return x in (miniShell.right - dp(58) - ex)..(miniShell.right + dp(4) + ex) &&
            y in (miniShell.top - dp(10) - ex)..(miniShell.bottom + dp(10) + ex)
    }

    /** Generous expanded touch zone around the Cover Full Player bottom-right 3 tab chips. */
    private fun hitCoverTabStripExpanded(x: Float, y: Float): Boolean {
        if (!isCoverCompact || expandP <= 0.85f || tabStrip.visibility != View.VISIBLE) return false
        return x in (tabStrip.left - dp(8)).toFloat()..width.toFloat() &&
            y in (tabStrip.top - dp(12)).toFloat()..height.toFloat()
    }

    private fun hitArtArea(x: Float, y: Float): Boolean {
        if (isCoverCompact && xfStageP < 0.1f && expandP > 0.85f && drawerP < 0.1f) {
            return y in pTopBarRect.bottom..pSeekRect.top
        }
        if (solidArtP > 0.5f && !isCoverCompact && xfStageP < 0.1f && expandP > 0.85f) {
            return if (landP >= 0.5f) {
                val rightBound = width * 0.54f
                val botBound = if (drawerP > 0.5f) loTitleRect.top else height.toFloat()
                x in 0f..rightBound && y in lTopBarRect.bottom..botBound
            } else {
                y in pTopBarRect.bottom..pTitleRect.top
            }
        }
        return hitChild(art, x, y)
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (visibility != View.VISIBLE) return false
        // When collapsed, pass through all touches outside the mini pill (with vertical & play-zone buffer on Cover) to screens/NavBar underneath
        if (expandP < 0.08f && ev.actionMasked == MotionEvent.ACTION_DOWN) {
            val inMini = if (isCoverCompact) {
                ev.x in (curShell.left - dp(4))..(curShell.right + dp(4)) &&
                    ev.y in (curShell.top - dp(10))..(curShell.bottom + dp(10))
            } else {
                curShell.contains(ev.x, ev.y)
            }
            if (!inMini) return false
        }
        return super.dispatchTouchEvent(ev)
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (chipPopup.isOpen) return false
                downX = ev.rawX; downY = ev.rawY; dragAxis = 0; touchMode = 0
                if (expandP < 0.08f) {
                    if (isCoverCompact && hitMiniPlayExpanded(ev.x, ev.y)) {
                        touchMode = 4
                        return true
                    }
                    // Let visible transport button(s) handle direct taps inside mini pill
                    if (hitChild(playBtn, ev.x, ev.y) || (!isCoverCompact && (hitChild(prevBtn, ev.x, ev.y) || hitChild(nextBtn, ev.x, ev.y)))) {
                        return false
                    }
                    touchMode = 1
                    return true
                }
                if (drawerP > 0.1f) {
                    val inInlineStage = inlineStage.visibility == View.VISIBLE &&
                        ev.x >= inlineStage.left && ev.x <= inlineStage.right &&
                        ev.y >= inlineStage.top && ev.y <= inlineStage.bottom
                    if (inInlineStage || hitChild(tabStrip, ev.x, ev.y) || hitChild(topCollapseZone, ev.x, ev.y)) return false
                    if (hitCoverTabStripExpanded(ev.x, ev.y)) { touchMode = 5; return true }
                    if (hitChild(seek, ev.x, ev.y) || hitChild(playBtn, ev.x, ev.y) || hitChild(prevBtn, ev.x, ev.y) ||
                        hitChild(nextBtn, ev.x, ev.y) || hitChild(shuffleBtn, ev.x, ev.y) || hitChild(repeatBtn, ev.x, ev.y) ||
                        hitChild(like, ev.x, ev.y) || hitChild(playlistBtn, ev.x, ev.y) || hitChild(shareBtn, ev.x, ev.y) ||
                        hitChild(deviceChip, ev.x, ev.y) || hitChild(sourceChip, ev.x, ev.y) || hitChild(bpmChip, ev.x, ev.y) ||
                        hitChild(artist, ev.x, ev.y) || (title.canScroll && hitChild(title, ev.x, ev.y)) || hitChild(topBarRow, ev.x, ev.y)
                    ) return false
                    touchMode = if (landP >= 0.5f && hitArtArea(ev.x, ev.y)) 2 else 3
                    return true
                }
                // In full player, let interactive children handle their own clicks/scrubbing
                if (hitChild(tabStrip, ev.x, ev.y) || hitChild(seek, ev.x, ev.y) || hitChild(playBtn, ev.x, ev.y) || hitChild(prevBtn, ev.x, ev.y) ||
                    hitChild(nextBtn, ev.x, ev.y) || hitChild(shuffleBtn, ev.x, ev.y) || hitChild(repeatBtn, ev.x, ev.y) ||
                    hitChild(like, ev.x, ev.y) || hitChild(playlistBtn, ev.x, ev.y) || hitChild(shareBtn, ev.x, ev.y) ||
                    hitChild(deviceChip, ev.x, ev.y) || hitChild(sourceChip, ev.x, ev.y) || hitChild(bpmChip, ev.x, ev.y) ||
                    hitChild(artist, ev.x, ev.y) || (title.canScroll && hitChild(title, ev.x, ev.y)) || hitChild(topBarRow, ev.x, ev.y)
                ) return false
                if (hitCoverTabStripExpanded(ev.x, ev.y)) { touchMode = 5; return true }
                touchMode = if (hitArtArea(ev.x, ev.y)) 2 else 3
                return true
            }
        }
        return false
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (touchMode == 0) return expandP >= 0.08f
        val h = height.toFloat().coerceAtLeast(1f)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                vt = VelocityTracker.obtain(); vt?.addMovement(e)
                if (touchMode == 1) miniPressSpring.animateTo(0.97f, Motion.effectsFast)
                if (touchMode == 4) playBtn.springs.scale.animateTo(playBtn.springs.baseScale * 0.88f, Motion.spatialFast)
                if (touchMode == 2) {
                    if (isCoverCompact && xfStageP < 0.1f) {
                        coverSwipeTxSpring.cancel(); coverSwipePullSpring.cancel(); coverSwipeAlphaSpring.cancel()
                        coverSwipeCueVisSpring.cancel(); coverSwipeCueCommitSpring.cancel()
                        coverSwipeCommitted = false
                    } else if (solidArtP > 0.5f && xfStageP < 0.1f) {
                        solidSkipBlurSpring.cancel()
                    } else {
                        val isMatSwipe = (1f - solidArtP - leanArtP - evArtP) > 0.5f
                        artSwipeTxSpring.cancel(); artSwipeRotSpring.cancel(); artSwipeAlphaSpring.cancel()
                        if (isMatSwipe) artSwipeScaleSpring.animateTo(JacketSwipeMath.downScale(true), Motion.spatialFast)
                        else { artSwipeScaleSpring.snapTo(1f); artSwipeRotSpring.snapTo(0f); artSwipeAlphaSpring.snapTo(1f) }
                    }
                }
            }
            MotionEvent.ACTION_MOVE -> {
                vt?.addMovement(e)
                val dx = e.rawX - downX; val dy = e.rawY - downY
                when (touchMode) {
                    4 -> {
                        if (abs(dx) > dp(12) || abs(dy) > dp(12)) {
                            playBtn.springs.scale.animateTo(playBtn.springs.baseScale, Motion.spatialFast)
                            touchMode = 1
                            miniPressSpring.animateTo(0.97f, Motion.effectsFast)
                        }
                    }
                    1 -> {
                        if (Player.current == null) return true
                        if (dragAxis == 0) {
                            if (abs(dy) > dp(10) && abs(dy) > abs(dx)) dragAxis = 1
                            else if (abs(dx) > dp(10)) dragAxis = 2
                        }
                        if (dragAxis == 1) main.onPlayerDragProgress((-dy / h).coerceIn(0f, 1f))
                        if (dragAxis == 2) { shellTx = dx * 0.72f; applyMorphLayout() } // pure horizontal, zero tilt!
                    }
                    2 -> {
                        if (dragAxis == 0) {
                            if (abs(dx) > dp(12) && abs(dx) > abs(dy)) dragAxis = 2
                            else if (dy > dp(12)) dragAxis = 1
                            else if (dy < -dp(12) && drawerP < 0.1f) {
                                dragAxis = 3
                                val targetTab = resolveSwipeUpTab()
                                sheetTab = targetTab
                                tabStrip.select(targetTab, animate = false)
                                populateTab(targetTab, dir = 0, openingFromClosed = true)
                                drawerSpring.cancel()
                            }
                        }
                        if (dragAxis == 2) {
                            if (isCoverCompact && xfStageP < 0.1f) {
                                val pose = CoverSwipeMath.dragPose(dx, width.toFloat())
                                coverSwipeTx = pose.tx
                                coverSwipePull = pose.pull
                                coverSwipeAlpha = pose.alpha
                                coverSwipeCueVisP = pose.cueProgress
                                val dir = if (dx < 0f) -1 else 1
                                if (dir != coverSwipeDir) {
                                    coverSwipeDir = dir
                                    coverSwipeCue.setLabel(resolveCoverSwipeLabel(dir))
                                }
                                if (pose.committed != coverSwipeCommitted) {
                                    coverSwipeCommitted = pose.committed
                                    if (pose.committed) fireHaptic(strong = false)
                                    coverSwipeCueCommitSpring.animateTo(if (pose.committed) 1f else 0f, Motion.spatialFast)
                                }
                                applyMorphLayout()
                            } else if (solidArtP > 0.5f && xfStageP < 0.1f) {
                                // Solid jacket: no sideways swipe — smoothly dissolve into vivid soft-focus blur while dragging!
                                solidSkipBlurP = (abs(dx) / (width * 0.36f)).coerceIn(0f, 0.78f)
                                applyMorphLayout()
                            } else {
                                val isMatSwipe = (1f - solidArtP - leanArtP - evArtP) > 0.5f
                                val pose = JacketSwipeMath.dragPose(dx, width.toFloat(), isMatSwipe)
                                artSwipeTx = pose.tx; artSwipeRot = pose.rot; artSwipeAlpha = pose.alpha
                                applyMorphLayout()
                            }
                        } else if (dragAxis == 1) {
                            artSwipeScaleSpring.animateTo(1f, Motion.spatialFast)
                            if (solidSkipBlurP > 0.01f) solidSkipBlurSpring.animateTo(0f, Motion.effectsFast)
                            if (isCoverCompact && (coverSwipePull > 0.01f || coverSwipeCueVisP > 0.01f)) resetCoverSwipe(animate = true)
                            main.onPlayerDragProgress((1f - dy / h).coerceIn(0f, 1f))
                        } else if (dragAxis == 3) {
                            artSwipeScaleSpring.animateTo(1f, Motion.spatialFast)
                            if (solidSkipBlurP > 0.01f) solidSkipBlurSpring.animateTo(0f, Motion.effectsFast)
                            if (isCoverCompact && (coverSwipePull > 0.01f || coverSwipeCueVisP > 0.01f)) resetCoverSwipe(animate = true)
                            applyDrawer((-dy / (h * 0.34f)).coerceIn(0f, 1f))
                        }
                    }
                    3 -> {
                        if (dragAxis == 0 && dy > dp(12)) dragAxis = 1
                        if (dragAxis == 1) main.onPlayerDragProgress((1f - dy / h).coerceIn(0f, 1f))
                    }
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                vt?.addMovement(e); vt?.computeCurrentVelocity(1000)
                val vx = vt?.xVelocity ?: 0f; val vy = vt?.yVelocity ?: 0f
                vt?.recycle(); vt = null
                val dx = e.rawX - downX
                when (touchMode) {
                    4 -> {
                        playBtn.springs.scale.animateTo(playBtn.springs.baseScale, Motion.spatialFast)
                        if (e.actionMasked == MotionEvent.ACTION_UP && hitMiniPlayExpanded(e.x, e.y, extraDp = 8)) {
                            playBtn.performClick()
                        }
                    }
                    5 -> {
                        if (e.actionMasked == MotionEvent.ACTION_UP && hitCoverTabStripExpanded(e.x, e.y)) {
                            tabStrip.pickNearestAt(e.x - tabStrip.left)
                        }
                    }
                    1 -> {
                        miniPressSpring.animateTo(1f, Motion.liquid)
                        if (Player.current != null) {
                            when (dragAxis) {
                                0 -> if (e.actionMasked == MotionEvent.ACTION_UP) main.expandPlayer()
                                1 -> main.onPlayerDragEnd(vy, fromMini = true)
                                2 -> {
                                    if (abs(dx) > dp(80) || abs(vx) > 1400) { if (dx < 0) Player.next() else Player.previous() }
                                    shellTxSpring.snapTo(shellTx); shellTxSpring.animateTo(0f, Motion.liquid)
                                }
                            }
                        }
                    }
                    2 -> {
                        if (dragAxis == 3) {
                            artSwipeScaleSpring.animateTo(1f, Motion.liquid)
                            drawerSpring.snapTo(drawerP)
                            if (e.actionMasked == MotionEvent.ACTION_UP && (drawerP > 0.24f || vy < -900f)) {
                                fireHaptic(strong = false)
                                drawerSpring.animateTo(1f, Motion.liquid)
                                main.updateBack()
                            } else {
                                drawerSpring.animateTo(0f, Motion.spatialDefault)
                            }
                        } else if (dragAxis == 1) {
                            artSwipeScaleSpring.animateTo(1f, Motion.liquid)
                            if (solidSkipBlurP > 0.01f) solidSkipBlurSpring.animateTo(0f, Motion.effectsDefault)
                            main.onPlayerDragEnd(vy, fromMini = false)
                        } else if (dragAxis == 2 && isCoverCompact && xfStageP < 0.1f) {
                            if (e.actionMasked == MotionEvent.ACTION_UP && CoverSwipeMath.shouldCommit(dx, vx, width.toFloat())) {
                                val dir = if (dx < 0f) -1 else 1
                                if (!coverSwipeCommitted) {
                                    coverSwipeCommitted = true
                                    fireHaptic(strong = false)
                                    coverSwipeCueCommitSpring.snapTo(1f)
                                }
                                coverSwipeTxSpring.snapTo(coverSwipeTx)
                                coverSwipePullSpring.snapTo(coverSwipePull)
                                coverSwipeAlphaSpring.snapTo(coverSwipeAlpha)
                                coverSwipeCueVisSpring.snapTo(coverSwipeCueVisP)
                                coverSwipeCueVisSpring.animateTo(0f, Motion.effectsFast)
                                coverSwipePullSpring.animateTo(1f, Motion.spatialFast)
                                coverSwipeAlphaSpring.animateTo(0f, Motion.effectsFast)
                                coverSwipeTxSpring.animateTo(CoverSwipeMath.flingOutTx(dir, width.toFloat()), Motion.spatialFast) {
                                    if (dir < 0) Player.next() else Player.previous()
                                    coverSwipeDir = 0
                                    coverSwipeCommitted = false
                                    coverSwipeCueCommitSpring.snapTo(0f)
                                    coverSwipeTxSpring.snapTo(CoverSwipeMath.incomingStartTx(dir, width.toFloat()))
                                    coverSwipePullSpring.snapTo(0.85f)
                                    coverSwipeAlphaSpring.snapTo(0.08f)
                                    coverSwipeTxSpring.animateTo(0f, Motion.liquid)
                                    coverSwipePullSpring.animateTo(0f, Motion.liquid)
                                    coverSwipeAlphaSpring.animateTo(1f, Motion.effectsDefault)
                                }
                            } else {
                                resetCoverSwipe(animate = true)
                            }
                        } else if (dragAxis == 2 && solidArtP > 0.5f && xfStageP < 0.1f) {
                            // Solid jacket seamless blur-dissolve track skip (no sideways swipe!)
                            if (abs(dx) > width / 5 || abs(vx) > 1200) {
                                solidSkipBlurSpring.snapTo(solidSkipBlurP)
                                solidSkipBlurSpring.animateTo(1f, Motion.effectsFast) {
                                    if (dx < 0) Player.next() else Player.previous()
                                    solidSkipBlurSpring.animateTo(0f, Motion.effectsSlow)
                                }
                            } else {
                                solidSkipBlurSpring.snapTo(solidSkipBlurP)
                                solidSkipBlurSpring.animateTo(0f, Motion.effectsDefault)
                            }
                        } else if (dragAxis == 2 && (abs(dx) > width / 4 || abs(vx) > 1400)) {
                            val dir = if (dx < 0) -1 else 1
                            val isMatSwipe = (1f - solidArtP - leanArtP - evArtP) > 0.5f
                            if (isMatSwipe) artSwipeScaleSpring.animateTo(JacketSwipeMath.flingOutScale(true), Motion.spatialFast)
                            else artSwipeScaleSpring.snapTo(1f)
                            artSwipeTxSpring.snapTo(artSwipeTx)
                            artSwipeTxSpring.animateTo(dir * width.toFloat(), Motion.spatialFast) {
                                if (dir < 0) Player.next() else Player.previous()
                                artSwipeTxSpring.snapTo(JacketSwipeMath.incomingStartTx(dir, width.toFloat(), isMatSwipe))
                                artSwipeTxSpring.animateTo(0f, if (isMatSwipe) Motion.liquid else Motion.spatialDefault)
                                if (isMatSwipe) {
                                    artSwipeScaleSpring.snapTo(0.90f)
                                    artSwipeScaleSpring.animateTo(1f, Motion.liquid)
                                }
                            }
                            if (isMatSwipe) {
                                artSwipeRotSpring.snapTo(artSwipeRot); artSwipeRotSpring.animateTo(0f, Motion.liquid)
                                artSwipeAlphaSpring.snapTo(artSwipeAlpha); artSwipeAlphaSpring.animateTo(1f, Motion.effectsDefault)
                            } else {
                                artSwipeRotSpring.snapTo(0f); artSwipeAlphaSpring.snapTo(1f)
                            }
                        } else {
                            if (e.actionMasked == MotionEvent.ACTION_UP && dragAxis == 0 && expandP > 0.85f) {
                                val relX = if (isCoverCompact || (solidArtP > 0.5f && xfStageP < 0.1f)) {
                                    val spanW = (if (!isCoverCompact && landP >= 0.5f) width * 0.54f else width.toFloat()).coerceAtLeast(1f)
                                    (e.x / spanW).coerceIn(0f, 1f)
                                } else {
                                    val acx = (art.left + art.right) / 2f + art.translationX
                                    val aw = (art.width * art.scaleX).coerceAtLeast(1f)
                                    ((e.x - (acx - aw / 2f)) / aw).coerceIn(0f, 1f)
                                }
                                val dir = ArtSeekEdge.edgeZone(relX)
                                val now = SystemClock.uptimeMillis()
                                if (dir != 0) {
                                    val inCombo = now <= seekComboUntilMs && dir == seekComboDir
                                    val isDouble = now - lastArtTapAtMs <= ArtSeekEdge.DOUBLE_TAP_MS && dir == lastArtTapDir
                                    if (inCombo || isDouble) {
                                        val stepSec = Prefs.seekStepSec
                                        val nextSec = if (inCombo) seekComboSec + stepSec else stepSec
                                        seekComboDir = dir
                                        seekComboSec = nextSec
                                        seekComboUntilMs = now + ArtSeekEdge.COMBO_WINDOW_MS
                                        lastArtTapAtMs = 0L; lastArtTapDir = 0
                                        performArtEdgeSeek(dir, nextSec, stepSec)
                                    } else {
                                        lastArtTapAtMs = now; lastArtTapDir = dir
                                    }
                                } else {
                                    lastArtTapAtMs = 0L; lastArtTapDir = 0
                                }
                            }
                            artSwipeTxSpring.snapTo(artSwipeTx); artSwipeTxSpring.animateTo(0f, Motion.liquid)
                            artSwipeRotSpring.snapTo(artSwipeRot); artSwipeRotSpring.animateTo(0f, Motion.liquid)
                            artSwipeAlphaSpring.snapTo(artSwipeAlpha); artSwipeAlphaSpring.animateTo(1f, Motion.effectsDefault)
                            artSwipeScaleSpring.animateTo(1f, Motion.liquid)
                        }
                    }
                    3 -> {
                        if (dragAxis == 1) main.onPlayerDragEnd(vy, fromMini = false)
                    }
                }
                touchMode = 0; dragAxis = 0
            }
        }
        return true
    }

    // --------------------------------------------------------------- inline stage & tabs

    private fun resolveSwipeUpTab(): Int {
        if (sheetTab == 1 && !tabStrip.isLyricsShown) return 0
        return sheetTab.coerceIn(0, 2)
    }

    private fun onTabTapped(idx: Int) {
        val wasOpen = drawerSpring.target > 0.5f
        val prev = sheetTab
        if (wasOpen && prev == idx) { closeDrawer(); return }
        sheetTab = idx
        tabStrip.select(idx, animate = wasOpen)
        if (!wasOpen) {
            populateTab(idx, dir = 0, openingFromClosed = true)
            drawerSpring.animateTo(1f, Motion.liquid)
            main.updateBack()
        } else {
            populateTab(idx, dir = if (idx > prev) 1 else -1, openingFromClosed = false)
            if (idx != 1) syncLyricsTabVisibility(lyricsTabOpen = false)
        }
    }

    private fun closeDrawer() {
        if (drawerSpring.target <= 0.01f && drawerP <= 0.01f) return
        drawerSpring.animateTo(0f, Motion.spatialDefault)
        syncLyricsTabVisibility(lyricsTabOpen = false)
        main.updateBack()
    }

    private fun syncLyricsTabVisibility(lyricsTabOpen: Boolean) {
        tabStrip.setLyricsVisible(
            LyricsStyleMath.shouldKeepLyricsTabVisible(
                lyricsTabOpen = lyricsTabOpen,
                hasLyrics = Player.currentLyrics != null,
                lyricsResolved = Player.lyricsResolved,
                hasSong = Player.current != null,
            )
        )
    }

    /** Lightweight ScrollView inside [inlineStage] (top/bottom alpha feather is composited once by [inlineStage], avoiding duplicate saveLayer FBOs). */
    private class FadingScrollView(ctx: android.content.Context) : ScrollView(ctx) {
        var onScrollEdgeChange: (() -> Unit)? = null
        var onViewportSizeChanged: ((Int, Int) -> Unit)? = null
        init {
            isVerticalFadingEdgeEnabled = false
            overScrollMode = OVER_SCROLL_NEVER
        }
        override fun onScrollChanged(l: Int, t: Int, oldl: Int, oldt: Int) {
            super.onScrollChanged(l, t, oldl, oldt)
            onScrollEdgeChange?.invoke()
        }
        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            if (w > 0 && h > 0 && (w != oldw || h != oldh)) {
                onViewportSizeChanged?.invoke(w, h)
            }
        }
    }

    @SuppressLint("ViewConstructor")
    private inner class PlayerTabStrip(private val onPick: (Int) -> Unit) : LinearLayout(main) {
        private val labels = listOf(if (compact) "キュー" else "次に再生", "歌詞", "関連")
        private val icons = listOf(Ic.QUEUE, Ic.LYRICS, Ic.EXPLORE)
        private val chips = ArrayList<LinearLayout>()
        private val iconViews = ArrayList<View>()
        private val textViews = ArrayList<TextView>()
        private val chipPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val activePaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val rect = RectF()
        private var selected = 0
        private var openProg = 0f
        var solidFrac = 0f
            set(v) { val c = v.coerceIn(0f, 1f); if (abs(field - c) > 0.004f) { field = c; invalidate() } }
        var leanFrac = 0f
            set(v) { val c = v.coerceIn(0f, 1f); if (abs(field - c) > 0.004f) { field = c; invalidate() } }
        var evFrac = 0f
            set(v) {
                val c = v.coerceIn(0f, 1f)
                if (abs(field - c) > 0.004f) {
                    val cross = (field > 0.5f) != (c > 0.5f)
                    field = c
                    if (cross) refreshColors() else invalidate()
                }
            }
        private var lyricsShown = false
        private val indLeft = Spring(0f, Motion.spatialDefault) { invalidate() }
        private val indRight = Spring(0f, Motion.spatialDefault) { invalidate() }
        private var compactStrip = false
        private var iconOnlyMode = false
        private var iconChipW = dp(44)
        private var iconChipGap = dp(6)
        private val lyricsWeight = Spring(0f, Motion.spatialDefault) { w ->
            val c = chips[1]
            val lpc = c.layoutParams as LayoutParams
            val clamped = w.coerceIn(0f, 1f)
            if (iconOnlyMode) {
                lpc.width = (iconChipW * clamped).roundToInt()
                lpc.weight = 0f
                lpc.leftMargin = 0
                lpc.rightMargin = (iconChipGap * clamped).roundToInt()
            } else {
                val m = if (compactStrip) dp(2) else dp(4)
                lpc.width = 0
                lpc.weight = clamped
                lpc.leftMargin = (m * clamped).toInt()
                lpc.rightMargin = (m * clamped).toInt()
            }
            c.alpha = clamped
            c.visibility = if (clamped < 0.02f) View.GONE else View.VISIBLE
            c.layoutParams = lpc
            post { snapIndicatorToSelected() }
        }

        init {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER
            setWillNotDraw(false)
            for (i in 0..2) {
                val cell = main.hbox(Gravity.CENTER) {
                    setPadding(dp(6), 0, dp(6), 0)
                    val iv = View(main); iconViews.add(iv)
                    addView(iv, lp(dp(18), dp(18), r = dp(6)))
                    val tv = main.text(labels[i], Type.LabelLarge, Color.WHITE, 1)
                    textViews.add(tv)
                    addView(tv, lp(WRAP, WRAP))
                    setOnClickListener { onPick(i) }
                }
                Press.attach(cell, 0.94f)
                chips.add(cell)
                addView(cell, lp(0, dp(38), if (i == 1) 0f else 1f, l = if (i == 1) 0 else dp(4), r = if (i == 1) 0 else dp(4)))
                if (i == 1) { cell.alpha = 0f; cell.visibility = View.GONE }
            }
            refreshColors()
        }

        fun setIconOnlyMode(iconOnly: Boolean, chipW: Int = dp(44), chipGap: Int = dp(6)) {
            val targetW = chipW.coerceAtLeast(dp(28))
            val targetGap = chipGap.coerceAtLeast(dp(2))
            if (iconOnlyMode == iconOnly && (!iconOnly || (iconChipW == targetW && iconChipGap == targetGap))) return
            iconOnlyMode = iconOnly
            iconChipW = targetW
            iconChipGap = targetGap
            gravity = if (iconOnly) (Gravity.END or Gravity.CENTER_VERTICAL) else Gravity.CENTER
            val icPx = dp(if (iconOnly) 21 else if (compactStrip) 16 else 18)
            val gapPx = if (iconOnly) 0 else dp(if (compactStrip) 4 else 6)
            val sideMargin = dp(if (compactStrip) 2 else 4)
            val padH = if (iconOnly) 0 else dp(if (compactStrip) 4 else 6)
            val w1 = lyricsWeight.value.coerceIn(0f, 1f)
            for (i in 0..2) {
                textViews[i].visibility = if (iconOnly) View.GONE else View.VISIBLE
                chips[i].setPadding(padH, 0, padH, 0)
                val ivLp = iconViews[i].layoutParams as LayoutParams
                ivLp.width = icPx
                ivLp.height = icPx
                ivLp.rightMargin = gapPx
                iconViews[i].layoutParams = ivLp
                val clp = chips[i].layoutParams as LayoutParams
                if (iconOnly) {
                    clp.weight = 0f
                    clp.leftMargin = 0
                    when (i) {
                        0 -> { clp.width = iconChipW; clp.rightMargin = iconChipGap }
                        1 -> { clp.width = (iconChipW * w1).roundToInt(); clp.rightMargin = (iconChipGap * w1).roundToInt() }
                        else -> { clp.width = iconChipW; clp.rightMargin = 0 }
                    }
                } else {
                    clp.width = 0
                    if (i == 1) {
                        clp.weight = w1
                        clp.leftMargin = (sideMargin * w1).toInt()
                        clp.rightMargin = (sideMargin * w1).toInt()
                    } else {
                        clp.weight = 1f
                        clp.leftMargin = sideMargin
                        clp.rightMargin = sideMargin
                    }
                }
                chips[i].layoutParams = clp
            }
            refreshColors()
            requestLayout()
            post { snapIndicatorToSelected() }
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val availW = MeasureSpec.getSize(widthMeasureSpec)
            val wantCompact = availW in 1 until dp(305)
            if (!iconOnlyMode && wantCompact != compactStrip) {
                compactStrip = wantCompact
                val icPx = dp(if (wantCompact) 16 else 18)
                val gapPx = dp(if (wantCompact) 4 else 6)
                val sideMargin = dp(if (wantCompact) 2 else 4)
                val padH = dp(if (wantCompact) 4 else 6)
                for (i in 0..2) {
                    chips[i].setPadding(padH, 0, padH, 0)
                    if (i != 1) {
                        val clp = chips[i].layoutParams as LayoutParams
                        clp.leftMargin = sideMargin; clp.rightMargin = sideMargin
                        chips[i].layoutParams = clp
                    }
                    val ivLp = iconViews[i].layoutParams as LayoutParams
                    ivLp.width = icPx; ivLp.height = icPx; ivLp.rightMargin = gapPx
                    iconViews[i].layoutParams = ivLp
                }
                refreshColors()
            }
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        }

        fun setChipHeightPx(targetPx: Int) {
            val hPx = targetPx.coerceIn(dp(26), dp(38))
            var changed = false
            for (c in chips) {
                val clp = c.layoutParams as LayoutParams
                if (clp.height != hPx) {
                    clp.height = hPx
                    c.layoutParams = clp
                    changed = true
                }
            }
            if (changed) {
                refreshColors()
                requestLayout()
            }
        }

        val isLyricsShown: Boolean get() = lyricsShown

        fun setLyricsVisible(show: Boolean) {
            if (show == lyricsShown) return
            lyricsShown = show
            if (show) chips[1].visibility = View.VISIBLE
            lyricsWeight.animateTo(if (show) 1f else 0f, Motion.spatialDefault)
            // Never kick an open Lyrics view back to Queue on track changes; only reset tab index when closed!
            if (!show && selected == 1 && drawerSpring.target <= 0.5f && drawerP <= 0.05f) {
                sheetTab = 0
                select(0, animate = false)
            }
        }

        fun setOpenProgress(p: Float) { openProg = p.coerceIn(0f, 1f); refreshColors(); invalidate() }

        fun select(i: Int, animate: Boolean) {
            val prev = selected; selected = i
            val c = chips.getOrNull(i) ?: return
            if (c.width > 0) {
                if (animate && openProg > 0.2f) {
                    if (i > prev) { indRight.animateTo(c.right.toFloat(), Motion.spatialFast); indLeft.animateTo(c.left.toFloat(), Motion.liquidSoft) }
                    else { indLeft.animateTo(c.left.toFloat(), Motion.spatialFast); indRight.animateTo(c.right.toFloat(), Motion.liquidSoft) }
                } else {
                    indLeft.snapTo(c.left.toFloat()); indRight.snapTo(c.right.toFloat())
                }
            }
            refreshColors(); invalidate()
        }

        fun snapIndicatorToSelected() {
            val c = chips.getOrNull(selected) ?: return
            if (c.width > 0 && c.visibility == View.VISIBLE) { indLeft.snapTo(c.left.toFloat()); indRight.snapTo(c.right.toFloat()) }
        }

        /** Picks the visible tab chip horizontally closest to [localX] (handles taps in gaps & expanded cover hit area). */
        fun pickNearestAt(localX: Float) {
            var best = -1
            var bestDist = Float.MAX_VALUE
            for (i in 0..2) {
                val c = chips[i]
                if (c.visibility != View.VISIBLE || c.width <= 4) continue
                val cx = c.left + c.width * 0.5f
                val d = abs(localX - cx)
                if (d < bestDist) { bestDist = d; best = i }
            }
            if (best >= 0) onPick(best)
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(ev: MotionEvent): Boolean {
            if (ev.actionMasked == MotionEvent.ACTION_DOWN) return true
            if (ev.actionMasked == MotionEvent.ACTION_UP) {
                pickNearestAt(ev.x)
                return true
            }
            return super.onTouchEvent(ev)
        }

        fun refreshColors() {
            val s = liveSch
            val isEv = evFrac > 0.5f
            val baseFg = if (s.dark) Color.WHITE else s.onSurface
            for (i in 0..2) {
                val active = i == selected && openProg > 0.35f
                val col = when {
                    isEv && active -> s.inverseOnSurface
                    isEv -> s.onSurface
                    active -> s.onPrimaryContainer
                    else -> baseFg
                }
                val slimChip = chips[0].layoutParams.height in 1..dp(30)
                val icPx = dp(if (iconOnlyMode) 21 else if (compactStrip || slimChip) 15 else 18)
                val sp = if (compactStrip || slimChip) (if (isEv) 10.5f else 11f) else Type.LabelLarge.size
                iconViews[i].bgd = IconDrawable(icons[i], col, icPx)
                textViews[i].setTextColor(col)
                textViews[i].setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
                textViews[i].typeface = if (isEv) Fonts.geist(main, semiBold = active) else Fonts.weight(if (active) 700 else 500, solid = false)
                if (App.sdk < 21) textViews[i].paint.isFakeBoldText = active
            }
            invalidate()
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            super.onLayout(changed, l, t, r, b)
            if (!indLeft.isRunning && !indRight.isRunning) snapIndicatorToSelected()
        }

        override fun dispatchDraw(canvas: Canvas) {
            val s = liveSch
            val matW = (1f - solidFrac - leanFrac - evFrac).coerceIn(0f, 1f)
            val fgNeutral = if (s.dark) Color.WHITE else s.onSurface
            if (!Prefs.blur && matW > 0.5f) {
                chipPaint.color = materialOpaqueChipBg(s)
                for (c in chips) {
                    if (c.visibility != View.VISIBLE || c.width <= 4) continue
                    rect.set(c.left.toFloat(), c.top.toFloat(), c.right.toFloat(), c.bottom.toFloat())
                    canvas.drawRoundRect(rect, rect.height() / 2f, rect.height() / 2f, chipPaint)
                }
            } else {
                // Keep exact same borderless chip look as normal display, extending it to Solid when cover icon-only tabs are shown
                val pillW = if (iconOnlyMode) (matW + solidFrac).coerceIn(0f, 1f) else matW
                val basePillA = (if (openProg > 0.5f) 0.10f else 0.14f) * pillW
                if (basePillA > 0.004f) {
                    chipPaint.color = ColorMath.withAlpha(fgNeutral, basePillA)
                    for (c in chips) {
                        if (c.visibility != View.VISIBLE || c.width <= 4) continue
                        rect.set(c.left.toFloat(), c.top.toFloat(), c.right.toFloat(), c.bottom.toFloat())
                        canvas.drawRoundRect(rect, rect.height() / 2f, rect.height() / 2f, chipPaint)
                    }
                }
            }
            if (evFrac > 0.01f) {
                val evPillBg = if (s.dark) 0xFF141416.toInt() else 0xFFFFFFFF.toInt()
                chipPaint.color = ColorMath.withAlpha(evPillBg, 0.96f * evFrac)
                val inset = if (iconOnlyMode) 0f else dpf(0.6f)
                for (c in chips) {
                    if (c.visibility != View.VISIBLE || c.width <= 4) continue
                    rect.set(c.left + inset, c.top + inset, c.right - inset, c.bottom - inset)
                    canvas.drawRoundRect(rect, rect.height() / 2f, rect.height() / 2f, chipPaint)
                }
            }
            val leanPillA = (if (openProg > 0.5f) 0.08f else 0.14f) * leanFrac
            if (leanPillA > 0.004f) {
                chipPaint.color = ColorMath.withAlpha(fgNeutral, leanPillA)
                for (c in chips) {
                    if (c.visibility != View.VISIBLE || c.width <= 4) continue
                    rect.set(c.left.toFloat(), c.top.toFloat(), c.right.toFloat(), c.bottom.toFloat())
                    canvas.drawRoundRect(rect, rect.height() / 2f, rect.height() / 2f, chipPaint)
                }
            }
            if (openProg > 0.02f && indRight.value > indLeft.value + 4f) {
                val ref = chips[selected]
                rect.set(indLeft.value, ref.top.toFloat(), indRight.value, ref.bottom.toFloat())
                val activeBg = ColorMath.blend(s.primaryContainer, s.inverseSurface, evFrac)
                activePaint.color = if (!Prefs.blur && matW > 0.5f && openProg >= 0.98f) (activeBg or (0xFF shl 24)) else ColorMath.withAlpha(activeBg, openProg)
                canvas.drawRoundRect(rect, rect.height() / 2f, rect.height() / 2f, activePaint)
            }
            super.dispatchDraw(canvas)
        }
    }

    /** Play/pause button: circular M3E button ("Material"), bold borderless glyph ("Solid"), or thin circular ring ("Lean"). */
    @SuppressLint("ViewConstructor")
    inner class PlayButton : View(main) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        private val ringP = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = dpf(1.5f) }
        private val r = RectF()
        private val matIconPx = dp(cs(36))
        private val solidIconPx = dp(cs(46))
        private val leanIconPx = dp(cs(31))
        private val press = Spring(0f, Motion.spatialFast) { invalidate() }
        var playing = false
            set(v) { if (field != v) { field = v; rebuildIcon(); invalidate() } }
        var locked = false
            set(v) { if (field != v) { field = v; rebuildIcon(); invalidate() } }
        var container = Color.WHITE
            set(v) { if (field != v) { field = v; invalidate() } }
        var iconColor = Color.BLACK
            set(v) { if (field != v) { field = v; rebuildIcon(); invalidate() } }
        var solidIconTint = Color.WHITE
            set(v) { if (field != v) { field = v; rebuildIcon(); invalidate() } }
        var miniExpandP = 0f
            set(v) { val c = v.coerceIn(0f, 1f); if (abs(field - c) > 0.005f) { field = c; rebuildIcon(); invalidate() } }
        var solidAppFrac = (Theme.appThemeP + Theme.graphiteAppP).coerceIn(0f, 1f)
            set(v) { val c = v.coerceIn(0f, 1f); if (abs(field - c) > 0.005f) { field = c; rebuildIcon(); invalidate() } }
        var solidFrac = 0f
            set(v) {
                val c = v.coerceIn(0f, 1f)
                if (abs(field - c) > 0.004f) {
                    field = c; rebuildIcon(); invalidate()
                }
            }
        var leanFrac = 0f
            set(v) {
                val c = v.coerceIn(0f, 1f)
                if (abs(field - c) > 0.004f) {
                    field = c; rebuildIcon(); invalidate()
                }
            }
        var evFrac = 0f
            set(v) {
                val c = v.coerceIn(0f, 1f)
                if (abs(field - c) > 0.004f) {
                    field = c; rebuildIcon(); invalidate()
                }
            }
        private var drawnIconColor = Color.BLACK
        private var icon = IconDrawable(Ic.PLAY, iconColor, solidIconPx)
        init {
            isClickable = true
            setOnClickListener {
                if (locked) {
                    main.snack(Player.PREMIUM_UNSUPPORTED_MSG)
                } else if (Player.current != null) {
                    Player.toggle()
                }
            }
            Press.attach(this, 0.92f) { d -> press.animateTo(if (d) 1f else 0f) }
            rebuildIcon()
        }
        private fun miniWindow(): Float = (1f - ((miniExpandP - 0.08f) / 0.40f).coerceIn(0f, 1f))
        private fun miniBorderlessWeight(): Float = solidAppFrac * miniWindow()
        private fun rebuildIcon() {
            val mw = miniWindow()
            val nonMat = maxOf((solidFrac + leanFrac + evFrac * mw).coerceIn(0f, 1f), miniBorderlessWeight())
            val evRedW = (evFrac * (1f - mw)).coerceIn(0f, 1f)
            val baseCol = ColorMath.blend(iconColor, solidIconTint, nonMat)
            val col = ColorMath.blend(baseCol, Color.WHITE, evRedW)
            drawnIconColor = col
            val path = when {
                locked -> Ic.LOCK
                playing -> Ic.PAUSE
                else -> Ic.PLAY
            }
            icon = IconDrawable(path, col, solidIconPx)
        }
        override fun onDraw(canvas: Canvas) {
            val miniPlain = miniBorderlessWeight()
            val evRedW = (evFrac * (1f - miniWindow())).coerceIn(0f, 1f)
            val matW = (1f - solidFrac - leanFrac - evFrac).coerceIn(0f, 1f) * (1f - miniPlain)
            val leanW = leanFrac * (1f - miniPlain)
            val circleW = (matW + evRedW).coerceIn(0f, 1f)
            if (circleW > 0.01f) {
                val rad = min(width, height) * 0.5f - press.value * dpf(1.5f)
                val fillCol = ColorMath.blend(container, Scheme.NOTHING_RED, (evRedW / circleW).coerceIn(0f, 1f))
                p.color = ColorMath.withAlpha(fillCol, circleW)
                canvas.drawCircle(width * 0.5f, height * 0.5f, rad.coerceAtLeast(2f), p)
            }
            if (leanW > 0.01f) {
                val sw = dpf(1.5f)
                ringP.strokeWidth = sw
                ringP.color = ColorMath.withAlpha(solidIconTint, 0.88f * leanW)
                val rad = (min(width, height) - sw) * 0.5f - dpf(2f) - press.value * dpf(1.5f)
                if (rad > 2f) canvas.drawCircle(width * 0.5f, height * 0.5f, rad, ringP)
            }
            val matPlainW = (1f - solidFrac - leanFrac - evFrac).coerceIn(0f, 1f)
            val baseTargetPx = matIconPx * matPlainW + solidIconPx * solidFrac + leanIconPx * leanFrac + (matIconPx * 1.04f) * evFrac
            val sizeFit = (min(width, height).toFloat() / dpf(cs(74).toFloat()).coerceAtLeast(1f)).coerceIn(0.45f, 1f)
            val targetPx = lerp(baseTargetPx, solidIconPx.toFloat(), miniPlain) * sizeFit
            val sc = (targetPx / solidIconPx.toFloat()) * (if (locked) 0.72f else 1f)
            canvas.save()
            canvas.scale(sc, sc, width * 0.5f, height * 0.5f)
            icon.setBounds((width - solidIconPx) / 2, (height - solidIconPx) / 2, (width + solidIconPx) / 2, (height + solidIconPx) / 2)
            icon.draw(canvas)
            canvas.restore()
        }
    }

    fun refreshPlayerTheme(animate: Boolean = true) {
        solidAppP = (Theme.appThemeP + Theme.graphiteAppP).coerceIn(0f, 1f)
        playBtn.solidAppFrac = solidAppP
        val wantSolidArt = if (PlayerTheme.isSolidArt()) 1f else 0f
        val wantLeanArt = if (PlayerTheme.isLeanArt()) 1f else 0f
        val wantEvArt = if (PlayerTheme.isEverythingArt()) 1f else 0f
        val wantSolidCtrl = if (PlayerTheme.isSolidCtrl()) 1f else 0f
        val wantLeanCtrl = if (PlayerTheme.isLeanCtrl()) 1f else 0f
        val wantEvCtrl = if (PlayerTheme.isEverythingCtrl()) 1f else 0f
        val solidArtChanged = abs(wantSolidArt - solidArtSpring.target) > 0.01f
        val leanArtChanged = abs(wantLeanArt - leanArtSpring.target) > 0.01f
        val evArtChanged = abs(wantEvArt - evArtSpring.target) > 0.01f
        val solidCtrlChanged = abs(wantSolidCtrl - solidCtrlSpring.target) > 0.01f
        val leanCtrlChanged = abs(wantLeanCtrl - leanCtrlSpring.target) > 0.01f
        val evCtrlChanged = abs(wantEvCtrl - evCtrlSpring.target) > 0.01f

        if (evArtChanged || evCtrlChanged) recolor(animate = animate)
        currentArtBitmap?.let { bmp ->
            if (PlayerTheme.isSolidArt()) fullBleedArt.setBitmap(bmp)
            if (solidArtChanged || evArtChanged) setBackdrop(bmp)
        }

        val waveOn = Prefs.seekWaveform
        val specOn = Prefs.spectrumEnabled
        seek.syncThemeState(Prefs.playerCtrlTheme, waveOn, Prefs.seekWaveformPos, animate = animate)
        if (waveOn != lastWaveEnabled || specOn != lastSpecEnabled) {
            lastWaveEnabled = waveOn
            lastSpecEnabled = specOn
            requestLayout()
        }
        val spRevNow = if (specOn) ((expandP - 0.28f) / 0.72f).coerceIn(0f, 1f) * (1f - drawerP * 2.0f).coerceIn(0f, 1f) else 0f
        spectrumView.setStyleParams(liveSch, spRevNow, spRevNow)
        if (waveOn) {
            Player.ensureWaveform()
            syncWaveformData(animate = animate)
        }

        if (animate) {
            val artSpec = when (Prefs.playerArtTheme) {
                PlayerTheme.SOLID -> SpringSpec(140f, 0.96f)
                PlayerTheme.LEAN -> SpringSpec(210f, 0.94f)
                PlayerTheme.EVERYTHING -> SpringSpec(240f, 0.92f)
                else -> SpringSpec(260f, 0.62f)
            }
            val ctrlSpec = when (Prefs.playerCtrlTheme) {
                PlayerTheme.SOLID -> SpringSpec(150f, 0.96f)
                PlayerTheme.LEAN -> SpringSpec(220f, 0.94f)
                PlayerTheme.EVERYTHING -> SpringSpec(255f, 0.90f)
                else -> SpringSpec(270f, 0.60f)
            }
            if (solidArtChanged) solidArtSpring.animateTo(wantSolidArt, artSpec)
            if (leanArtChanged) leanArtSpring.animateTo(wantLeanArt, artSpec)
            if (evArtChanged) {
                evArtSpring.animateTo(wantEvArt, artSpec)
                if (Prefs.playerArtTheme == PlayerTheme.EVERYTHING) {
                    evGlyphPulseSpring.snapTo(1f); evGlyphPulseSpring.animateTo(0f, Motion.effectsSlow)
                }
            }
            if (solidCtrlChanged || leanCtrlChanged || evCtrlChanged) {
                if (solidCtrlChanged) solidCtrlSpring.animateTo(wantSolidCtrl, ctrlSpec)
                if (leanCtrlChanged) leanCtrlSpring.animateTo(wantLeanCtrl, ctrlSpec)
                if (evCtrlChanged) evCtrlSpring.animateTo(wantEvCtrl, ctrlSpec)
                if (Prefs.playerCtrlTheme == PlayerTheme.MATERIAL || Prefs.playerCtrlTheme == PlayerTheme.EVERYTHING) {
                    val popSpec = if (Prefs.playerCtrlTheme == PlayerTheme.EVERYTHING) SpringSpec(340f, 0.78f) else SpringSpec(280f, 0.58f)
                    playBtn.springs.scale.snapTo(0.86f); playBtn.springs.scale.animateTo(1f, popSpec)
                    prevBtn.springs.scale.snapTo(0.88f); prevBtn.springs.scale.animateTo(1f, popSpec)
                    nextBtn.springs.scale.snapTo(0.88f); nextBtn.springs.scale.animateTo(1f, popSpec)
                }
            }
        } else {
            solidArtSpring.snapTo(wantSolidArt); solidArtP = wantSolidArt
            leanArtSpring.snapTo(wantLeanArt); leanArtP = wantLeanArt
            evArtSpring.snapTo(wantEvArt); evArtP = wantEvArt
            solidCtrlSpring.snapTo(wantSolidCtrl); solidCtrlP = wantSolidCtrl
            leanCtrlSpring.snapTo(wantLeanCtrl); leanCtrlP = wantLeanCtrl
            evCtrlSpring.snapTo(wantEvCtrl); evCtrlP = wantEvCtrl
            if (wantSolidArt <= 0.005f) fullBleedArt.releaseCaches()
            if (wantEvArt <= 0.005f) scrim.clearFrost()
            scrim.setArtTheme(solidArtP, evArtP, landP)
            applyCtrlThemeVisuals()
            applyMorphLayout()
        }
    }

    private fun applyCtrlThemeVisuals() {
        playBtn.solidFrac = solidCtrlP
        playBtn.leanFrac = leanCtrlP
        playBtn.evFrac = evCtrlP
        tabStrip.solidFrac = solidCtrlP
        tabStrip.leanFrac = leanCtrlP
        tabStrip.evFrac = evCtrlP
        val isEvCtrl = evCtrlP > 0.5f
        if (isEvCtrl != lastCtrlEvFont) {
            lastCtrlEvFont = isEvCtrl
            applyStaticTextAndIcons(sch)
        }
        applyColorBlend(curT)
        refreshToggles()
    }

    private fun syncWaveformData(animate: Boolean) {
        if (!Prefs.seekWaveform) return
        val song = Player.current ?: return
        val real = Player.currentWaveform
        if (song.videoId == lastWaveSongId && real === lastWaveRef) return
        lastWaveSongId = song.videoId
        lastWaveRef = real
        seek.setWaveformPeaks(real ?: WaveformMath.fallbackEnvelope(song.videoId), animate = animate)
    }

    // --------------------------------------------------------------- theming & player state

    fun recolor(animate: Boolean = false) {
        val target = Theme.buildActivePlayerScheme(main, forceDark = isCoverCompact)
        val changed = target.dark != toSch.dark || target.seed != toSch.seed || target.primary != toSch.primary || target.surface != toSch.surface
        val appS = Theme.scheme
        val solP = (Theme.appThemeP + Theme.graphiteAppP).coerceIn(0f, 1f)
        solidAppP = solP
        playBtn.solidAppFrac = solP
        val matMiniTint = ColorMath.blend(appS.surfaceContainerHigh, appS.primaryContainer, if (appS.dark) 0.30f else 0.18f)
        val solMiniTint = ColorMath.blend(appS.surfaceContainerLow, appS.surfaceContainer, if (appS.dark) 0.35f else 0.50f)
        shellGlass.tint = ColorMath.blend(matMiniTint, solMiniTint, solP)
        shellGlass.tintAlpha = lerp(0.74f, 0.78f, solP)
        if (animate && changed) {
            fromSch = if (curT >= 0.99f) toSch else liveSch
            toSch = target; sch = target
            applyStaticTextAndIcons(liveSch)
            colorSpring.snapTo(0f); colorSpring.animateTo(1f, Motion.effectsSlow)
        } else if (changed || curT >= 0.99f) {
            fromSch = target; toSch = target; sch = target; liveSch = target
            applyStaticTextAndIcons(target)
            colorSpring.snapTo(1f); applyColorBlend(1f)
        }
        applyMorphLayout()
    }

    private fun applySeekColors(s: Scheme) {
        val appS = Theme.scheme
        val p = expandP
        val surfLow = s.surfaceContainerLowest
        val pCont = s.primaryContainer
        val prim = s.primary
        val onSurf = s.onSurface
        val seekNeutral = if (s.dark) Color.WHITE else onSurf
        val playerBaseOpaque = ColorMath.blend(surfLow, pCont, 0.16f) or (0xFF shl 24)
        val matCtrlW = (1f - solidCtrlP - leanCtrlP - evCtrlP).coerceIn(0f, 1f)
        val matOpaqueCtrl = !Prefs.blur && matCtrlW > 0.5f
        val fullActiveSeek = ColorMath.blend(prim, seekNeutral, (0.68f * solidCtrlP + 0.82f * leanCtrlP + 0.92f * evCtrlP).coerceIn(0f, 1f))
        val activeSeekCol = ColorMath.blend(appS.primary, fullActiveSeek, p)
        val fullBuf = if (matOpaqueCtrl) {
            ColorMath.blend(playerBaseOpaque, fullActiveSeek or (0xFF shl 24), 0.40f) or (0xFF shl 24)
        } else {
            ColorMath.withAlpha(fullActiveSeek, 0.36f)
        }
        val miniBuf = ColorMath.withAlpha(appS.primary, 0.32f)
        val fullInact = if (matOpaqueCtrl) {
            ColorMath.blend(playerBaseOpaque, onSurf or (0xFF shl 24), 0.20f) or (0xFF shl 24)
        } else {
            ColorMath.withAlpha(onSurf, (0.16f * matCtrlW + 0.24f * solidCtrlP + 0.28f * leanCtrlP + 0.24f * evCtrlP).coerceIn(0.14f, 0.35f))
        }
        val miniInact = ColorMath.withAlpha(appS.onSurface, if (appS.dark) 0.16f else 0.12f)
        val nextBuf = ColorMath.blend(miniBuf, fullBuf, p)
        val nextInact = ColorMath.blend(miniInact, fullInact, p)
        if (seek.activeColor != activeSeekCol || seek.bufferedColor != nextBuf || seek.inactiveColor != nextInact) {
            seek.activeColor = activeSeekCol
            seek.bufferedColor = nextBuf
            seek.inactiveColor = nextInact
            seek.invalidate()
        }
    }

    private fun applyStaticTextAndIcons(s: Scheme) {
        val matOpaqueOff = isMaterialCtrlBlurOff()
        val playerBase = underChipSurfaceColor(s)
        topDownBtn.tint = s.onSurface
        topPlayingLabel.setTextColor(if (!Prefs.blur) ColorMath.blend(playerBase, s.onSurface or (0xFF shl 24), 0.78f) else ColorMath.withAlpha(s.onSurface, 0.78f))
        queueLabel.setTextColor(s.onSurface)
        topFxBtn.tint = s.onSurface
        topMoreBtn.tint = s.onSurface
        tPos.setTextColor(s.onSurfaceVariant); tDur.setTextColor(s.onSurfaceVariant)
        val tsp = if (lastTimeSp > 0f) lastTimeSp else 11.5f
        tPos.setTextSize(TypedValue.COMPLEX_UNIT_SP, tsp); tDur.setTextSize(TypedValue.COMPLEX_UNIT_SP, tsp)
        playBtn.iconColor = s.onPrimary
        playlistBtn.tint = s.onSurfaceVariant
        shareBtn.tint = s.onSurfaceVariant
        val isEvCtrl = evCtrlP > 0.5f
        val evChipFill = if (s.dark) 0xFF0E0E0E.toInt() else 0xFFFFFFFF.toInt()
        val evChipBorder = if (s.dark) 0xFF333333.toInt() else 0xFFCFCFCF.toInt()
        deviceChip.bgd = when {
            isEvCtrl -> shape(evChipFill, Shape.FULL, evChipBorder, 1f)
            matOpaqueOff -> shape(materialOpaqueChipBg(s), Shape.FULL)
            else -> shape(ColorMath.withAlpha(s.onSurface, 0.11f), Shape.FULL)
        }
        deviceChipText.setTextColor(s.onSurface)
        deviceChipText.typeface = if (isEvCtrl) Fonts.geist(main, semiBold = true) else Fonts.weight(600, solid = false)
        deviceChipIcon.bgd = IconDrawable(deviceIconPath, if (isEvCtrl) s.onSurface else s.primary, dp(15))
        refreshSourceChip()
        topCollapsePill.bgd = shape(s.onSurface, 2f)
        topCollapseBtn.tint = s.onSurface
        topLyricsSettingsBtn.tint = s.onSurface
        tabStrip.refreshColors()
        syncedLyrics?.recolor()
        if (drawerP > 0.05f && sheetTab != 1) tintStageViewsToPlayerScheme(sheetBody)
        refreshToggles()
        refreshLike()
    }

    private fun applyColorBlend(tRaw: Float) {
        val t = tRaw.coerceIn(0f, 1f)
        curT = t
        val a = fromSch; val b = toSch
        val blended = if (t >= 0.999f) b else if (t <= 0.001f) a else Scheme.lerp(a, b, t)
        liveSch = blended
        val surf = blended.surface
        val surfLow = blended.surfaceContainerLowest
        val pCont = blended.primaryContainer
        val prim = blended.primary
        val onSurf = blended.onSurface
        val invSurf = blended.inverseSurface

        val effSolidBackdropP = solidArtP * (1f - xfStageP)
        val opaqueMatBackdrop = !Prefs.blur && effSolidBackdropP < 0.05f && evArtP < 0.05f
        if (opaqueMatBackdrop) {
            if (bg.visibility != View.GONE) bg.visibility = View.GONE
            if (bg2.visibility != View.GONE) bg2.visibility = View.GONE
            scrim.setColors(
                ColorMath.blend(surf, pCont, 0.30f) or (0xFF shl 24),
                ColorMath.blend(surf, pCont, 0.20f) or (0xFF shl 24),
                ColorMath.blend(surfLow, pCont, 0.14f) or (0xFF shl 24),
                solidMid = ColorMath.blend(surf, pCont, 0.28f),
                solidBot = ColorMath.blend(surfLow, pCont, 0.22f),
            )
        } else {
            if (Prefs.blur && bg.visibility != View.VISIBLE) { bg.visibility = View.VISIBLE; bg2.visibility = View.VISIBLE }
            scrim.setColors(
                ColorMath.withAlpha(ColorMath.blend(surf, pCont, 0.36f), 0.44f),
                ColorMath.withAlpha(ColorMath.blend(surf, pCont, 0.24f), 0.68f),
                ColorMath.withAlpha(ColorMath.blend(surfLow, pCont, 0.16f), 0.94f),
                solidMid = ColorMath.blend(surf, pCont, 0.28f),
                solidBot = ColorMath.blend(surfLow, pCont, 0.22f),
            )
        }
        if (evArtP > 0.01f) scrim.invalidate()
        backdropClip.setBackgroundColor(ColorMath.blend(surf, pCont, 0.22f) or (0xFF shl 24))
        applySeekColors(blended)
        playBtn.container = prim
        playBtn.iconColor = blended.onPrimary
        val matCtrlW = (1f - solidCtrlP - leanCtrlP - evCtrlP).coerceIn(0f, 1f)
        val matOpaqueCtrl = !Prefs.blur && matCtrlW > 0.5f
        val togAlpha = 0.18f * matCtrlW + 0.10f * solidCtrlP + 1.0f * evCtrlP
        val togBgCol = ColorMath.blend(prim, invSurf, evCtrlP)
        val opaqueTogBg = ColorMath.blend(blended.surfaceContainerHigh, prim, 0.26f) or (0xFF shl 24)
        val evOffTogFill = if (b.dark) 0xFF141416.toInt() else 0xFFEAEAEF.toInt()
        val offTogTint = if (evCtrlP > 0.02f) ColorMath.withAlpha(evOffTogFill, 0.92f * evCtrlP) else 0
        shuffleBtn.containerTint = if (Player.shuffle && togAlpha > 0.01f) (if (matOpaqueCtrl) opaqueTogBg else ColorMath.withAlpha(togBgCol, togAlpha)) else offTogTint
        repeatBtn.containerTint = if (Player.repeat != Repeat.OFF && togAlpha > 0.01f) (if (matOpaqueCtrl) opaqueTogBg else ColorMath.withAlpha(togBgCol, togAlpha)) else offTogTint
        shuffleBtn.ringColor = 0
        repeatBtn.ringColor = 0
        if (expandP > 0.15f) {
            val fillCtrlW = (matCtrlW + evCtrlP).coerceIn(0f, 1f)
            val sCont = blended.secondaryContainer
            val evSkipCont = ColorMath.blend(if (a.dark) 0xFFEDEDED.toInt() else 0xFFFFFFFF.toInt(), if (b.dark) 0xFFEDEDED.toInt() else 0xFFFFFFFF.toInt(), t)
            val baseSkipCont = if (fillCtrlW > 0.01f) ColorMath.blend(sCont, evSkipCont, (evCtrlP / fillCtrlW).coerceIn(0f, 1f)) else sCont
            val skipCont = ColorMath.withAlpha(baseSkipCont, ((expandP - 0.15f) / 0.85f).coerceIn(0f, 1f) * fillCtrlW)
            prevBtn.containerTint = skipCont; nextBtn.containerTint = skipCont
        }
        // Keep spectrum, chips, like & bottom tab strip smoothly synced to dynamic artwork accent on every transition frame!
        if (Prefs.spectrumEnabled && spectrumView.visibility == View.VISIBLE) {
            val spRev = ((expandP - 0.28f) / 0.72f).coerceIn(0f, 1f) * (1f - drawerP * 2.0f).coerceIn(0f, 1f)
            spectrumView.setStyleParams(blended, spRev, spRev)
        }
        val liked = Player.current?.let { Player.likedIds.contains(it.videoId) } == true
        if (liked && evCtrlP <= 0.5f) like.tint = prim
        if (evCtrlP <= 0.5f) {
            deviceChipIcon.bgd = IconDrawable(deviceIconPath, prim, dp(15))
            if (isMaterialCtrlBlurOff()) {
                val chipBg = materialOpaqueChipBg(blended)
                deviceChip.bgd = shape(chipBg, Shape.FULL)
                if (showSourceChipOnly) sourceChip.bgd = shape(chipBg, Shape.FULL)
                if (hasCurBpm && !xfActive) bpmChip.bgd = shape(chipBg, Shape.FULL)
            }
        }
        tabStrip.invalidate()
        if (t >= 0.999f) applyStaticTextAndIcons(b)
    }

    private fun refreshToggles() {
        val s = sch
        val matCtrlW = (1f - solidCtrlP - leanCtrlP - evCtrlP).coerceIn(0f, 1f)
        val matOpaqueCtrl = !Prefs.blur && matCtrlW > 0.5f
        val togAlpha = 0.18f * matCtrlW + 0.10f * solidCtrlP + 1.0f * evCtrlP
        val fgNeutral = if (s.dark) Color.WHITE else s.onSurface
        val baseActive = ColorMath.blend(s.primary, fgNeutral, (0.35f * solidCtrlP + 0.72f * leanCtrlP).coerceIn(0f, 1f))
        // Everything controls: crisp black<->white inversion on active Shuffle/Repeat toggles (vibe-nothing-ui-design Principle #2)
        val activeIconCol = ColorMath.blend(baseActive, s.inverseOnSurface, evCtrlP)
        val activeBgCol = ColorMath.blend(baseActive, s.inverseSurface, evCtrlP)
        val opaqueTogBg = ColorMath.blend(s.surfaceContainerHigh, s.primary, 0.26f) or (0xFF shl 24)
        val evOffFill = if (s.dark) 0xFF141416.toInt() else 0xFFEAEAEF.toInt()
        val offTogTint = if (evCtrlP > 0.02f) ColorMath.withAlpha(evOffFill, 0.92f * evCtrlP) else 0
        shuffleBtn.tint = if (Player.shuffle) activeIconCol else s.onSurfaceVariant
        shuffleBtn.containerTint = if (Player.shuffle && togAlpha > 0.01f) (if (matOpaqueCtrl) opaqueTogBg else ColorMath.withAlpha(activeBgCol, togAlpha)) else offTogTint
        repeatBtn.setIconPath(if (Player.repeat == Repeat.ONE) Ic.REPEAT_ONE else Ic.REPEAT)
        repeatBtn.tint = if (Player.repeat != Repeat.OFF) activeIconCol else s.onSurfaceVariant
        repeatBtn.containerTint = if (Player.repeat != Repeat.OFF && togAlpha > 0.01f) (if (matOpaqueCtrl) opaqueTogBg else ColorMath.withAlpha(activeBgCol, togAlpha)) else offTogTint
        shuffleBtn.ringColor = 0
        repeatBtn.ringColor = 0
    }

    fun refreshLike() {
        val liked = Player.current?.let { Player.likedIds.contains(it.videoId) } == true
        like.setIconPath(if (liked) Ic.FAV else Ic.FAV_O)
        val activeCol = if (evCtrlP > 0.5f) Scheme.NOTHING_RED else sch.primary
        like.tint = if (liked) activeCol else sch.onSurfaceVariant
        if (liked) { like.springs.scale.snapTo(0.75f); like.springs.scale.animateTo(1f, Motion.spatialFast) }
    }

    private fun updatePauseDim() {
        val shouldDim = !Player.isPlaying || seeking
        pauseSpring.animateTo(if (shouldDim) 1f else 0f, Motion.spatialDefault)
    }

    override fun onPlayerState() {
        val song = Player.current
        if (song == null) {
            val keepCoverIdle = isCoverCompact || (main.isCoverCompact && !main.isLandscape)
            if (keepCoverIdle) {
                if (!main.isFullScreenOverlay && visibility != View.VISIBLE) {
                    visibility = View.VISIBLE
                    alpha = 1f; springs.alpha.snapTo(1f); springs.ty.snapTo(0f)
                }
                lastSongId = null
                if (artFor != null) {
                    artFor = null
                    currentArtBitmap = null
                    coverFullArt.setImageBitmap(null)
                    art.loadImmediate(null, playerArtPx())
                }
                if (title.text != "再生停止中") { title.text = "再生停止中"; titleNeedLayout = true }
                if (artist.text != "曲を選択") { artist.text = "曲を選択"; artist.clickableSegments = emptyList(); artistNeedLayout = true }
                playBtn.locked = false
                playBtn.playing = false
                seek.playing = false
                seek.progress = 0f
                applyMorphLayout()
            } else if (visibility == View.VISIBLE) {
                springs.ty.animateTo(dpf(80f), Motion.spatialFast)
                springs.alpha.animateTo(0f, Motion.effectsDefault) { if (Player.current == null && !isCoverCompact) visibility = View.GONE }
            }
            return
        }
        if (visibility != View.VISIBLE && !main.isFullScreenOverlay) {
            visibility = View.VISIBLE
            alpha = 0f; springs.alpha.snapTo(0f); springs.alpha.animateTo(1f, Motion.effectsDefault)
            springs.ty.snapTo(dpf(64f)); springs.ty.animateTo(0f, Motion.liquid)
        }
        val songChanged = song.videoId != lastSongId
        if (songChanged) {
            val hadPrev = lastSongId != null
            lastSongId = song.videoId
            if (hadPrev && seek.progress > 0.01f) {
                resettingSeek = true
                seek.animateProgressTo(0f) { resettingSeek = false }
            }
        }
        // Sync dual-jacket crossfade visual state with Player
        val nowXf = Player.isCrossfading && Player.outgoingSong != null
        if (nowXf && !xfActive) {
            val outSg = Player.outgoingSong!!
            xfActive = true
            xfProg = Player.crossfadeProgress
            xfHandoffP = 0f
            xfHandoffSpring.snapTo(0f)
            xfOutTitle.text = outSg.title
            xfOutArtist.text = outSg.artistText
            outTitleNeedLayout = true; outArtistNeedLayout = true
            val warmOutBmp = currentArtBitmap?.takeIf { outSg.thumb == artFor && !it.isRecycled }
            if (warmOutBmp != null) {
                xfOutThumb = outSg.thumb
                xfOutArt.setBitmap(warmOutBmp, animate = false)
            } else if (outSg.thumb != xfOutThumb) {
                xfOutThumb = outSg.thumb
                xfOutArt.loadImmediate(outSg.thumb, playerArtPx())
            }
            xfStageSpring.animateTo(1f, mixStageSpringSpec())
        } else if (!nowXf && xfActive) {
            xfActive = false
            if (xfHandoffSpring.target < 0.5f) xfHandoffSpring.animateTo(1f, Motion.spatialDefault)
            xfStageSpring.animateTo(0f, mixStageSpringSpec())
        }
        if (title.text != song.title) {
            title.text = song.title
            titleNeedLayout = true
            title.marqueeActive = expandP <= 0.02f || expandP >= 0.98f
            if (expandP > 0.5f && !xfActive) {
                title.springs.alpha.snapTo(0.35f)
                title.springs.alpha.animateTo(1f, Motion.effectsDefault)
            }
        }
        val isPremErr = Player.state == PState.ERROR && Player.isPremiumBlocked
        val subText = if (Player.state == PState.ERROR) (Player.error ?: "エラー") else song.artistText
        artist.clickableSegments = if (Player.state == PState.ERROR) emptyList() else song.artists.map { it.name }
        if (artist.text != subText) {
            artist.text = subText
            artistNeedLayout = true
            artist.marqueeActive = expandP <= 0.02f || expandP >= 0.98f
        }
        queueLabel.text = Player.queueTitle.ifEmpty { song.album?.name ?: "キュー" }
        playBtn.locked = isPremErr
        playBtn.playing = !isPremErr && Player.isActive
        if (Player.state == PState.ERROR && Player.errorSeq != lastNotifiedErrorSeq) {
            lastNotifiedErrorSeq = Player.errorSeq
            main.snack(Player.error ?: "再生できません")
        }
        loader.fadeVisible(Player.state == PState.LOADING && expandP > 0.5f)
        seek.playing = Player.isPlaying
        syncWaveformData(animate = true)
        updatePauseDim()
        val lyricsTabOpen = (drawerP > 0.05f || drawerSpring.target > 0.5f) && sheetTab == 1
        syncLyricsTabVisibility(lyricsTabOpen = lyricsTabOpen)
        if (song.thumb != artFor) {
            val thumb = song.thumb
            artFor = thumb
            currentArtBitmap = null
            deferredSolidBleedBmp = null
            deferredSolidBleedUpgrade = false
            var deliveredInitial = false
            art.onBitmap = { b ->
                if (artFor == thumb) {
                    if (b != null) {
                        val isUpgrade = deliveredInitial
                        deliveredInitial = true
                        currentArtBitmap = b
                        coverFullArt.setImageBitmap(b)
                        if (PlayerTheme.isSolidArt() || solidArtP > 0.01f) {
                            val curXfVis = xfStageP * ((expandP - 0.80f) / 0.20f).coerceIn(0f, 1f) * (1f - drawerP * (1f - landP))
                            if (xfActive && curXfVis < 0.88f) {
                                // Keep outgoing Track A's full-bleed composite untouched while it shrinks/dissolves into the left Material card;
                                // applyMorphLayout() stages Track B into fullBleedArt once invisible so Exit expands with zero flash!
                                deferredSolidBleedBmp = b
                                deferredSolidBleedUpgrade = isUpgrade
                            } else {
                                deferredSolidBleedBmp = null
                                deferredSolidBleedUpgrade = false
                                fullBleedArt.setBitmap(b, isUpgrade = isUpgrade, allowCrossfade = !xfActive)
                            }
                        }
                        if (!isUpgrade) {
                            main.applyArtworkSeed(thumb, b)
                            setBackdrop(b)
                        }
                    } else if (thumb.isNullOrEmpty()) {
                        deferredSolidBleedBmp = null
                        coverFullArt.setImageBitmap(null)
                        fullBleedArt.clearBitmap()
                        main.clearArtworkSeed()
                    }
                }
            }
            art.loadImmediate(thumb, playerArtPx())
        }
        prefetchNeighborArtwork()
        refreshToggles()
        refreshLike()
        refreshSourceChip()
        val actMask = (if (canLikeCurrent()) 1 else 0) or (if (canPlaylistCurrent()) 2 else 0)
        if (actMask != lastActionMask) {
            lastActionMask = actMask
            requestLayout()
        }
        refreshOutputDevice()
        tick()
        if (drawerP > 0.05f || drawerSpring.target > 0.5f) {
            if (sheetTab == 0) refreshQueue()
            else if (sheetTab == 1) {
                val key = "${song.videoId}:${Player.lyricsResolved}:${Player.currentLyrics?.source}:${Player.currentLyrics?.subeanaStyle}:${activeLyricsCenterAlign}:${activeLyricsFontSize}:${useCompactLyrics}:${System.identityHashCode(Player.currentLyrics)}"
                if (key != renderedLyricsKey) loadLyrics()
            }
        }
    }

    private fun playerArtPx(): Int = if (Build.VERSION.SDK_INT <= 28) 540 else 720

    private fun prefetchNeighborArtwork() {
        val q = Player.queue
        val idx = Player.index
        val px = playerArtPx()
        q.getOrNull(idx + 1)?.thumb?.let { app.soniva.ui.ImageLoader.prefetch(it, px) }
        q.getOrNull(idx - 1)?.thumb?.let { app.soniva.ui.ImageLoader.prefetch(it, px) }
        q.getOrNull(idx + 2)?.thumb?.let { app.soniva.ui.ImageLoader.prefetch(it, px) }
    }

    override fun onQueueChanged() {
        prefetchNeighborArtwork()
        if (drawerP > 0.5f && sheetTab == 0) refreshQueue()
    }

    private var backdropGen = 0

    private fun setBackdrop(b: Bitmap) {
        val gen = ++backdropGen
        // Keep tiny 48x48 blurred Material backdrop ready even in Solid mode (~9 KB) so dual-jacket MIX transitions
        // immediately reveal a rich Material blurred backdrop behind the twin cards without any blank gap.
        val needBlurBg = Prefs.blur && !PlayerTheme.isEverythingArt()
        val needFrost = PlayerTheme.isEverythingArt()
        if (!needBlurBg) {
            bg.setImageDrawable(null)
            bg2.setImageDrawable(null)
            bg.visibility = View.GONE
            bg2.visibility = View.GONE
        } else {
            bg.visibility = View.VISIBLE
            bg2.visibility = View.VISIBLE
        }
        if (!needBlurBg && !needFrost) return
        App.bg({
            val blurBmp = if (needBlurBg) Blur.backdrop(b, 48, 6) else null
            val frost = if (needFrost) NothingAtmosphere.frostedBackdropPair(b) else null
            blurBmp to frost
        }) { r ->
            val pair = r.getOrNull()
            if (gen != backdropGen) {
                if (pair != null) {
                    pair.first?.let { if (!it.isRecycled) it.recycle() }
                    pair.second?.let { (d, l) ->
                        if (!d.isRecycled) d.recycle()
                        if (l !== d && !l.isRecycled) l.recycle()
                    }
                }
                return@bg
            }
            if (pair != null) {
                val (bmp, frostPair) = pair
                if (bmp != null) {
                    bg2.setImageBitmap(bmp)
                    bg2.springs.alpha.snapTo(0f)
                    bg2.springs.alpha.animateTo(1f, Motion.effectsSlow) { bg.setImageBitmap(bmp); bg2.alpha = 0f }
                }
                if (frostPair != null) scrim.setFrostPair(frostPair)
            }
        }
    }

    private fun formatPopupBpmMain(bpmVal: Float): String =
        if (abs(bpmVal - bpmVal.roundToInt()) < 0.05f) "${bpmVal.roundToInt()}" else String.format(java.util.Locale.US, "%.1f", bpmVal)

    private fun syncLiveBpmAt(posMs: Long) {
        val res = Player.currentBpm ?: return
        if (!hasCurBpm || !res.hasDynamicTimeline) return
        val liveBpm = res.bpmAt(posMs)
        val liveInt = if (liveBpm.isFinite() && liveBpm > 0f) liveBpm.roundToInt() else 0
        if (liveInt <= 0) return
        val popupOpen = chipPopup.isMorphingChip(bpmChip)
        val popupNumChanged = popupOpen && formatPopupBpmMain(liveBpm) != chipPopup.currentMainText
        if (liveInt != bpmChipText.currentTargetBpm || popupNumChanged) {
            updateBpmChipValue(
                bpmVal = liveBpm,
                animate = expandP > 0.5f && (bpmChipVisP > 0.35f || popupOpen),
                posMsHint = posMs,
            )
            applyMorphLayout()
        }
    }

    fun tick() {
        val d = Player.duration
        val p = Player.position
        seek.buffered = Player.bufferedFraction
        if (!seeking && !resettingSeek && !seek.isAnimating) {
            seek.progress = if (d > 0) p.toFloat() / d else 0f
            val ps = fmtTime(p)
            if (ps != lastPosText) { lastPosText = ps; tPos.text = ps }
        }
        val ds = fmtTime(d)
        if (ds != lastDurText) { lastDurText = ds; tDur.text = ds }
        if (!seeking) syncLiveBpmAt(p)
        if (isSyncedLyricsActive) syncedLyrics?.updatePosition(p, immediate = false)
        if (xfActive && Player.isCrossfading) {
            val np = Player.crossfadeProgress
            if (CrossfadeStageMath.shouldTriggerTitleHandoff(np) && xfHandoffSpring.target < 0.5f) {
                xfHandoffSpring.animateTo(1f, Motion.spatialDefault)
            }
            if (abs(np - xfProg) > 0.002f) {
                xfProg = np
                applyMorphLayout()
            }
        } else if (xfActive && !Player.isCrossfading) {
            xfActive = false
            if (xfHandoffSpring.target < 0.5f) xfHandoffSpring.animateTo(1f, Motion.spatialDefault)
            xfStageSpring.animateTo(0f, mixStageSpringSpec())
            refreshSourceChip()
        }
    }

    // --------------------------------------------------------------- shared-element chip-to-popup liquid morphs

    private fun openDevicePopup() {
        val outputs = AudioRoute.listOutputs(main, Player.blockedRoutesSnapshot())
        // If no external / Bluetooth / wired / home output is connected, give pure center-anchored scale feedback (ZERO sideways shift!)
        if (outputs.size <= 1) {
            fireHaptic(strong = false)
            deviceChip.pivotX = deviceChip.width * 0.5f
            deviceChip.pivotY = deviceChip.height * 0.5f
            deviceChip.springs.tx.snapTo(0f)
            deviceChip.springs.scale.snapTo(0.92f)
            deviceChip.springs.scale.animateTo(1f, Motion.spatialFast)
            return
        }
        val s = sch
        val matOpaqueOff = isMaterialCtrlBlurOff()
        val chipBg = when {
            evCtrlP > 0.5f -> if (s.dark) 0xFF0E0E0E.toInt() else 0xFFFFFFFF.toInt()
            matOpaqueOff -> materialOpaqueChipBg(s)
            else -> ColorMath.withAlpha(s.onSurface, 0.11f)
        }
        val popupCardBg = ChipPopupColorMath.resolvePopupBgColor(chipBg, underChipSurfaceColor(s), s.dark, blurEnabled = Prefs.blur)
        chipPopup.open(
            anchor = deviceChip,
            anchorIconView = deviceChipIcon,
            anchorLabelView = deviceChipText,
            iconPath = deviceIconPath,
            iconTint = if (evCtrlP > 0.5f) s.onSurface else s.primary,
            sharedMain = deviceChipText.text.toString(),
            sharedSuffix = "",
            endMainSp = 18f,
            endSuffixSp = 18f,
            sharedStartColor = s.onSurface,
            sharedEndColor = s.onSurface,
            centeredHero = false,
            subHeaderText = "出力機器を選択",
            chipBgColor = chipBg,
        ) { col ->
            val activeOpt = AudioRoute.resolveActiveOption(outputs, Player.preferredDeviceId, Player.actualRoutedDeviceId)
            val listCol = main.vbox()
            outputs.forEach { opt ->
                val selected = activeOpt != null && opt.deviceId == activeOpt.deviceId && opt.label == activeOpt.label
                val disabled = !opt.selectable && !selected
                val row = main.hbox(Gravity.CENTER_VERTICAL) {
                    bgd = shape(
                        when {
                            selected -> if (matOpaqueOff) (ColorMath.blend(popupCardBg, s.primaryContainer, 0.78f) or (0xFF shl 24)) else ColorMath.withAlpha(s.primaryContainer, 0.78f)
                            disabled -> if (matOpaqueOff) (ColorMath.blend(popupCardBg, s.onSurface, 0.04f) or (0xFF shl 24)) else ColorMath.withAlpha(s.onSurface, 0.04f)
                            else -> if (matOpaqueOff) (ColorMath.blend(popupCardBg, s.onSurface, 0.08f) or (0xFF shl 24)) else ColorMath.withAlpha(s.onSurface, 0.08f)
                        },
                        Shape.L
                    )
                    alpha = if (disabled) 0.42f else 1f
                    setPadding(dp(12), dp(11), dp(12), dp(11))
                    val icCol = when {
                        selected -> s.onPrimaryContainer
                        disabled -> s.onSurfaceVariant
                        else -> s.primary
                    }
                    addView(View(main).apply { bgd = IconDrawable(opt.icon, icCol, dp(20)) }, lp(dp(20), dp(20), r = dp(12)))
                    addView(main.vbox {
                        val titleCol = when {
                            selected -> s.onPrimaryContainer
                            disabled -> s.onSurfaceVariant
                            else -> s.onSurface
                        }
                        addView(main.text(opt.label, Type.TitleSmall, titleCol, 1) {
                            if (selected) { typeface = Fonts.weight(700, solid = false); if (App.sdk < 21) paint.isFakeBoldText = true }
                        })
                        val subTxt = when {
                            selected -> "再生中 • ${opt.sub}"
                            disabled && !opt.lockReason.isNullOrEmpty() -> opt.lockReason
                            else -> opt.sub
                        }
                        val subCol = if (selected) {
                            if (matOpaqueOff) (ColorMath.blend(s.primaryContainer, s.onPrimaryContainer, 0.80f) or (0xFF shl 24)) else ColorMath.withAlpha(s.onPrimaryContainer, 0.80f)
                        } else s.onSurfaceVariant
                        addView(main.text(subTxt, Type.BodySmall, subCol, 2))
                    }, lp(0, WRAP, 1f))
                    if (selected) {
                        addView(View(main).apply { bgd = IconDrawable(Ic.CHECK, s.onPrimaryContainer, dp(18)) }, lp(dp(18), dp(18), l = dp(8)))
                    }
                    setOnClickListener {
                        if (disabled) {
                            fireHaptic(strong = false)
                            main.snack(opt.lockReason ?: "この出力機器には切り替えできません")
                            return@setOnClickListener
                        }
                        if (selected) {
                            chipPopup.dismiss()
                            return@setOnClickListener
                        }
                        Player.switchOutputDevice(opt.deviceId, opt.isSystemDefault) { switched ->
                            refreshOutputDevice()
                            if (switched) {
                                main.snack("「${opt.label}」に切り替えました")
                            } else {
                                main.snack("Android の仕様により「${opt.label}」へは直接切り替えできません")
                            }
                            chipPopup.dismiss()
                        }
                    }
                }
                if (!disabled) Press.attach(row, 0.97f)
                listCol.addView(row, lp(MATCH, WRAP, b = dp(6)))
            }
            col.addView(listCol, lp(MATCH, WRAP, b = dp(6)))

            // System Output Switcher / Bluetooth Settings shortcut
            val sysBtn = main.hbox(Gravity.CENTER) {
                bgd = shape(
                    if (matOpaqueOff) (ColorMath.blend(popupCardBg, s.onSurface, 0.10f) or (0xFF shl 24)) else ColorMath.withAlpha(s.onSurface, 0.10f),
                    Shape.FULL
                )
                setPadding(dp(14), dp(10), dp(14), dp(10))
                addView(View(main).apply { bgd = IconDrawable(Ic.SETTINGS, s.primary, dp(16)) }, lp(dp(16), dp(16), r = dp(8)))
                addView(main.text("システム出力 / Bluetooth 設定", Type.LabelLarge, s.onSurface, 1))
                setOnClickListener {
                    chipPopup.dismiss()
                    openSystemOutputSettings()
                }
            }
            Press.attach(sysBtn, 0.96f)
            col.addView(sysBtn, lp(MATCH, WRAP))
        }
    }

    private fun openSystemOutputSettings() {
        val launched = if (Build.VERSION.SDK_INT >= 30) {
            try {
                main.startActivity(
                    Intent("com.android.systemui.action.LAUNCH_MEDIA_OUTPUT_DIALOG")
                        .putExtra("package_name", main.packageName)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
                true
            } catch (_: Throwable) { false }
        } else false
        if (!launched) {
            try {
                main.startActivity(Intent(android.provider.Settings.ACTION_BLUETOOTH_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (_: Throwable) {
                try {
                    val am = main.getSystemService(Context.AUDIO_SERVICE) as AudioManager
                    am.adjustVolume(AudioManager.ADJUST_SAME, AudioManager.FLAG_SHOW_UI)
                } catch (_: Throwable) { }
            }
        }
    }

    private fun openBpmPopup() {
        val res = Player.currentBpm ?: return
        val s = sch
        val isLocal = res.source.isLocal
        val warnCol = when {
            evCtrlP > 0.5f -> if (s.dark) Scheme.NOTHING_RED_FG_DARK else Scheme.NOTHING_RED_FG_LIGHT
            Theme.isMonochromeActive() -> s.primary
            else -> 0xFFFFC145.toInt()
        }
        val matOpaqueOff = isMaterialCtrlBlurOff()
        val chipBg = when {
            xfActive -> if (matOpaqueOff) (s.primaryContainer or (0xFF shl 24)) else ColorMath.withAlpha(s.primaryContainer, 0.78f)
            evCtrlP > 0.5f -> if (s.dark) 0xFF0E0E0E.toInt() else 0xFFFFFFFF.toInt()
            matOpaqueOff -> materialOpaqueChipBg(s)
            else -> ColorMath.withAlpha(s.onSurface, 0.11f)
        }
        val popupCardBg = ChipPopupColorMath.resolvePopupBgColor(chipBg, underChipSurfaceColor(s), s.dark, blurEnabled = Prefs.blur)
        val bpmVal = res.bpmAt(Player.position)
        val bpmNum = formatPopupBpmMain(bpmVal)
        // True vector font-size morph: exact same SemiBold weight & interpolated letterSpacing -> zero snap on open/close!
        chipPopup.open(
            anchor = bpmChip,
            anchorIconView = bpmChipIcon,
            anchorLabelView = bpmChipText,
            iconPath = if (isLocal) Ic.WARNING else Ic.DOUBLE_NOTE,
            iconTint = if (isLocal) warnCol else s.primary,
            sharedMain = bpmNum,
            sharedSuffix = " BPM",
            endMainSp = 54f,
            endSuffixSp = 20f,
            sharedStartColor = if (xfActive) s.onPrimaryContainer else s.onSurface,
            sharedEndColor = s.primary,
            centeredHero = true,
            subHeaderText = null,
            chipBgColor = chipBg,
        ) { col ->
            col.gravity = Gravity.CENTER_HORIZONTAL
            res.rangeSummary()?.let { range ->
                val pillBg = when {
                    evCtrlP > 0.5f -> s.surfaceContainerHigh
                    matOpaqueOff -> ColorMath.blend(popupCardBg, s.primaryContainer, 0.55f) or (0xFF shl 24)
                    else -> ColorMath.withAlpha(s.primaryContainer, 0.55f)
                }
                val pillFg = if (evCtrlP > 0.5f) s.onSurface else s.onPrimaryContainer
                col.addView(main.text("BPM変化: $range（リアルタイム追従）", Type.LabelMedium, pillFg, 1) {
                    bgd = shape(pillBg, Shape.FULL, if (evCtrlP > 0.5f) s.outlineVariant else 0, if (evCtrlP > 0.5f) 0.9f else 0f)
                    setPadding(dp(11), dp(4), dp(11), dp(4))
                    typeface = Fonts.weight(600, solid = false)
                }, lp(WRAP, WRAP, gravity = Gravity.CENTER_HORIZONTAL, b = dp(10)))
            }
            if (res.key.isNotEmpty()) {
                val cam = app.soniva.model.CamelotKey.toCamelot(res.key)
                val keyRow = main.hbox(Gravity.CENTER) {
                    if (cam.isNotEmpty()) {
                        addView(main.text(cam, Type.LabelMedium, 0xFF121212.toInt(), 1) {
                            bgd = shape(app.soniva.model.CamelotKey.badgeColor(cam), 6f)
                            typeface = Fonts.weight(700, solid = false)
                            if (App.sdk < 21) paint.isFakeBoldText = true
                            setPadding(dp(7), dp(2), dp(7), dp(2))
                        }, lp(WRAP, WRAP, r = dp(7)))
                    }
                    addView(main.text(res.key, Type.LabelMedium, s.onSurfaceVariant, 1))
                }
                col.addView(keyRow, lp(WRAP, WRAP, gravity = Gravity.CENTER_HORIZONTAL, b = dp(10)))
            }

            // Small source label centered directly below the large BPM hero
            col.addView(main.text("ソース: ${res.source.label}", Type.BodySmall, s.onSurfaceVariant, 1) {
                gravity = Gravity.CENTER
            }, lp(MATCH, WRAP, b = if (isLocal || res.source.license.isNotEmpty()) dp(8) else dp(2)))

            // Local PCM estimation disclaimer shown directly under source when resolved locally
            if (isLocal) {
                val noteBox = main.hbox(Gravity.CENTER) {
                    bgd = shape(
                        if (matOpaqueOff) (ColorMath.blend(popupCardBg, warnCol, 0.14f) or (0xFF shl 24)) else ColorMath.withAlpha(warnCol, 0.14f),
                        Shape.M
                    )
                    setPadding(dp(10), dp(7), dp(12), dp(7))
                    addView(View(main).apply { bgd = IconDrawable(Ic.WARNING, warnCol, dp(14)) }, lp(dp(14), dp(14), r = dp(7)))
                    addView(main.text(app.soniva.net.BpmSource.LOCAL_CAUTION_NOTE, Type.LabelSmall, ColorMath.blend(warnCol, s.onSurface, 0.45f), 2) {
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                    }, lp(0, WRAP, 1f))
                }
                col.addView(noteBox, lp(MATCH, WRAP, b = if (res.source.license.isNotEmpty()) dp(6) else dp(2)))
            }

            // Even smaller license notice (shown ONLY when the source has a license)
            if (res.source.license.isNotEmpty()) {
                col.addView(main.text(res.source.license, Type.LabelSmall, ColorMath.withAlpha(s.onSurfaceVariant, 0.70f), 2) {
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
                    gravity = Gravity.CENTER
                }, lp(MATCH, WRAP))
            }
        }
    }

    /**
     * Zero-layout, true Shared-Element M3E Container Transform matching Full <-> Mini player smoothness.
     * Preserves genuine semi-transparency when the tapped chip is semi-transparent (outside-only dim scrim +
     * optional 1-shot soft frost + premultiplied chip-matched glass fill), and drives a velocity-continuous
     * predictive BPM odometer when displaying dynamic BPM changes.
     */
    private inner class ChipMorphPopup : FrameLayout(main) {
        private val scrimView = OutsideScrimView()
        private val morphStage = MorphStageView()
        private val bodyScroll = ScrollView(main).apply { isVerticalScrollBarEnabled = false; overScrollMode = OVER_SCROLL_NEVER }
        private val bodyCol = main.vbox().apply { setPadding(dp(20), dp(4), dp(20), dp(18)) }
        private val subHeaderTv = main.text("", Type.BodySmall, Color.WHITE, 1)
        private val closeBtn = IconBtn(main, Ic.CLOSE, IconStyle.STANDARD, 36, 18).apply {
            setOnClickListener { dismiss() }
        }
        // True shared icon + Canvas-drawn vector font-size morphing label (12sp -> 54sp / 18sp with zero bitmap blur!)
        private val sharedIcon = View(main)
        private val sharedMainPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Fonts.weight(700, solid = false)
            if (App.sdk < 21) isFakeBoldText = true
        }
        private val sharedSuffixPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Fonts.weight(600, solid = false)
            if (App.sdk < 21) isFakeBoldText = true
        }
        private var sharedMainText = ""
        private var sharedSuffixText = ""
        private var popupTargetBpmFloat = 0f
        private var popupRolling = false
        private var popupShowTenths = false
        private var tenthsVisP = 0f
        private val popupCharBuf = CharArray(1)
        private val popupBpmSpring = Spring(0f, SpringSpec(120f, 0.96f)) { _ ->
            onBpmRollFrame()
        }.apply { threshold = 0.0015f }
        private val tenthsVisSpring = Spring(0f, SpringSpec(190f, 0.98f)) { v ->
            tenthsVisP = v.coerceIn(0f, 1f)
            onBpmRollFrame()
        }
        private var startMainPx = dpf(12f)
        private var endMainPx = dpf(54f)
        private var startSuffixPx = dpf(12f)
        private var endSuffixPx = dpf(20f)
        private var startTextTotalW = 0f
        private var startBaselineY = 0f
        private var targetBaselineY = 0f
        private var startLetterSpacing = 0f
        private var startTypeface = Fonts.weight(600, solid = false)
        private var sharedCenteredHero = false

        private val anchorRect = RectF()
        private val targetRect = RectF()
        private val curRect = RectF()
        private val scaledCutoutRect = RectF()
        private val anchorIconRect = RectF()
        private val targetIconRect = RectF()
        private val anchorLabelRect = RectF()
        private val targetLabelRect = RectF()
        private var headerH = 0
        private var hasSubHeader = false
        private var startTextColor = Color.WHITE
        private var endTextColor = Color.WHITE
        private var curRadPx = 0f
        private var curBgColor = 0
        private var curStrokeColor = 0
        private var curShadowAlpha = 0f
        private var curScrimAlpha = 0f
        private var isTranslucentPopup = false
        private var useBlurBackdrop = false
        private var frostedSnapBmp: Bitmap? = null
        private var frostPxBuf: IntArray? = null
        private var frostTmpBuf: IntArray? = null
        private var anchorChip: View? = null
        private var anchorIconViewRef: View? = null
        private var anchorLabelViewRef: TextView? = null
        private var startBgColor = 0
        private var endBgColor = 0
        private var morphP = 0f
        private var openState = false

        private val closeSpec = SpringSpec(250f, 1.0f) // critically damped -> zero undershoot/bounce on close!
        private val morphSpring = Spring(0f, Motion.liquid) { v ->
            morphP = v.coerceIn(0f, 1.06f)
            applyMorphFrame()
        }

        val isOpen: Boolean get() = openState || morphP > 0.0015f
        val currentMainText: String get() = sharedMainText
        fun isMorphingChip(v: View): Boolean = anchorChip === v && (openState || morphP > 0.0015f)

        private fun releaseFrostSnap() {
            val b = frostedSnapBmp
            frostedSnapBmp = null
            if (b != null && !b.isRecycled) b.recycle()
        }

        private fun captureFrostSnapshot(pw: Int, ph: Int) {
            releaseFrostSnap()
            if (!useBlurBackdrop || !Prefs.blur || pw <= 16 || ph <= 16 || Blur.capturing) return
            val ds = if (App.sdk <= 28) 7f else 6f
            val bw = (pw / ds).roundToInt().coerceAtLeast(16)
            val bh = (ph / ds).roundToInt().coerceAtLeast(16)
            val prevVis = visibility
            Blur.capturing = true
            try {
                visibility = View.GONE
                val snap = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
                val c = Canvas(snap)
                c.scale(bw.toFloat() / pw.toFloat(), bh.toFloat() / ph.toFloat())
                this@PlayerView.draw(c)
                val n = bw * bh
                val pBuf = frostPxBuf?.takeIf { it.size >= n } ?: IntArray(n).also { frostPxBuf = it }
                val tBuf = frostTmpBuf?.takeIf { it.size >= n } ?: IntArray(n).also { frostTmpBuf = it }
                Blur.blur(snap, radius = if (App.sdk <= 28) 5 else 6, pxBuf = pBuf, tmpBuf = tBuf, passes = 3)
                frostedSnapBmp = snap
            } catch (_: Throwable) {
                releaseFrostSnap()
            } finally {
                visibility = prevVis
                Blur.capturing = false
            }
        }

        private fun updateScaledCutoutRect(stageScale: Float) {
            val cx = curRect.centerX()
            val cy = curRect.centerY()
            val hw = curRect.width() * 0.5f * stageScale
            val hh = curRect.height() * 0.5f * stageScale
            scaledCutoutRect.set(cx - hw, cy - hh, cx + hw, cy + hh)
        }

        private fun refreshStartTextTotalW() {
            if (Build.VERSION.SDK_INT >= 21) {
                val feat = if (anchorChip === bpmChip) "tnum" else null
                sharedMainPaint.fontFeatureSettings = feat
                sharedSuffixPaint.fontFeatureSettings = feat
                sharedMainPaint.letterSpacing = startLetterSpacing
                sharedSuffixPaint.letterSpacing = startLetterSpacing
            }
            sharedMainPaint.textSize = startMainPx
            sharedSuffixPaint.textSize = startSuffixPx
            val chipLabel = if (anchorChip === bpmChip) {
                val chipInt = if (bpmChipText.currentTargetBpm > 0) bpmChipText.currentTargetBpm else popupTargetBpmFloat.roundToInt().coerceAtLeast(1)
                "$chipInt"
            } else sharedMainText
            startTextTotalW = sharedMainPaint.measureText(chipLabel) +
                if (sharedSuffixText.isNotEmpty()) sharedSuffixPaint.measureText(sharedSuffixText) else 0f
        }

        fun updateSharedMainLive(newMain: String, newBpmFloat: Float, animate: Boolean = false, windowMs: Long = BpmCounterMath.DEFAULT_ROLL_WINDOW_MS) {
            val cleanTarget = (newBpmFloat.coerceAtLeast(1f) * 10f).roundToInt() / 10f
            val targetHasTenths = abs(cleanTarget - cleanTarget.roundToInt()) >= 0.05f
            if (sharedMainText == newMain && abs(cleanTarget - popupTargetBpmFloat) < 0.02f) return
            sharedMainText = newMain
            popupTargetBpmFloat = cleanTarget
            if (animate && popupBpmSpring.value > 0f) {
                popupShowTenths = popupShowTenths || targetHasTenths
                if (targetHasTenths) tenthsVisSpring.animateTo(1f, SpringSpec(210f, 0.98f))
                popupRolling = true
                // Velocity-preserving predictive retarget (NO snapTo reset -> zero stutter on consecutive/overlapping changes!)
                popupBpmSpring.animateTo(cleanTarget, BpmCounterMath.predictiveRollSpec(windowMs)) {
                    popupRolling = false
                    val needTenths = abs(popupTargetBpmFloat - popupTargetBpmFloat.roundToInt()) >= 0.05f
                    popupShowTenths = needTenths
                    tenthsVisSpring.animateTo(if (needTenths) 1f else 0f, SpringSpec(180f, 0.98f))
                    onBpmRollFrame()
                }
            } else {
                popupRolling = false
                popupShowTenths = targetHasTenths
                tenthsVisP = if (targetHasTenths) 1f else 0f
                tenthsVisSpring.snapTo(tenthsVisP)
                popupBpmSpring.snapTo(cleanTarget)
            }
            val a = anchorChip
            if (a != null) {
                captureAnchorMetrics(a, anchorIconViewRef, anchorLabelViewRef)
                refreshStartTextTotalW()
            }
            onBpmRollFrame()
        }

        fun onBpmRollFrame() {
            if (!isOpen) return
            val tc = morphP.coerceIn(0f, 1f)
            val stageScale = if (anchorChip === bpmChip) {
                lerp(BpmCounterMath.chipRollScale(bpmRollDimP), BpmCounterMath.popupCardRollScale(bpmRollDimP), tc)
            } else 1f
            if (curRect.width() > 1f && curRect.height() > 1f) {
                morphStage.pivotX = curRect.centerX()
                morphStage.pivotY = curRect.centerY()
            }
            morphStage.scaleX = stageScale
            morphStage.scaleY = stageScale
            updateScaledCutoutRect(stageScale)
            scrimView.invalidate()
            morphStage.invalidate()
        }

        init {
            visibility = View.GONE
            scrimView.setOnClickListener { dismiss() }
            addView(scrimView, flp(MATCH, MATCH))

            bodyScroll.addView(bodyCol, flp(MATCH, WRAP))
            bodyScroll.isClickable = true
            morphStage.addView(bodyScroll)
            morphStage.addView(subHeaderTv)
            morphStage.addView(closeBtn)
            morphStage.addView(sharedIcon)
            addView(morphStage, flp(MATCH, MATCH))
        }

        private fun forceLayoutChild(v: View, l: Int, t: Int, r: Int, b: Int) {
            val ww = (r - l).coerceAtLeast(1)
            val hh = (b - t).coerceAtLeast(1)
            v.forceLayout()
            v.measure(MeasureSpec.makeMeasureSpec(ww, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(hh, MeasureSpec.EXACTLY))
            v.layout(l, t, l + ww, t + hh)
        }

        /** Draws the outside dim backdrop ONLY outside the popup card when translucent so the card stays genuinely semi-transparent. */
        private inner class OutsideScrimView : View(main) {
            private val scrimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
            private val fullPath = Path()
            private val cutoutPath = Path()
            private val diffPath = Path()

            override fun onDraw(canvas: Canvas) {
                if (!isOpen || curScrimAlpha <= 0.004f || width <= 0 || height <= 0) return
                val wf = width.toFloat()
                val hf = height.toFloat()
                scrimPaint.color = ColorMath.withAlpha(Color.BLACK, 0.56f * curScrimAlpha)
                if ((!isTranslucentPopup && !useBlurBackdrop) || scaledCutoutRect.width() <= 1f || scaledCutoutRect.height() <= 1f) {
                    canvas.drawRect(0f, 0f, wf, hf, scrimPaint)
                    return
                }
                val stageSc = morphStage.scaleX.coerceAtLeast(0.5f)
                val rad = (curRadPx * stageSc).coerceAtLeast(0f)
                if (Build.VERSION.SDK_INT >= 19 && Api19ScrimPathOp.subtractRoundRect(wf, hf, scaledCutoutRect, rad, fullPath, cutoutPath, diffPath)) {
                    canvas.drawPath(diffPath, scrimPaint)
                } else {
                    val cl = scaledCutoutRect.left.coerceIn(0f, wf)
                    val ct = scaledCutoutRect.top.coerceIn(0f, hf)
                    val cr = scaledCutoutRect.right.coerceIn(cl, wf)
                    val cb = scaledCutoutRect.bottom.coerceIn(ct, hf)
                    if (ct > 0f) canvas.drawRect(0f, 0f, wf, ct, scrimPaint)
                    if (cb < hf) canvas.drawRect(0f, cb, wf, hf, scrimPaint)
                    if (cl > 0f && cb > ct) canvas.drawRect(0f, ct, cl, cb, scrimPaint)
                    if (cr < wf && cb > ct) canvas.drawRect(cr, ct, wf, cb, scrimPaint)
                }
            }
        }

        private inner class MorphStageView : FrameLayout(main) {
            private val clipPath = Path()
            private val shadowOuterPath = Path()
            private val shadowCutPath = Path()
            private val shadowRingPath = Path()
            private val shadowRect = RectF()
            private val snapDstRect = RectF()
            private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
            private val snapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = dpf(1f) }
            private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

            init {
                setWillNotDraw(false)
                clipChildren = false
                clipToPadding = false
            }

            override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
                if (targetRect.width() > 1f) layoutPopupChildren()
            }

            @SuppressLint("ClickableViewAccessibility")
            override fun onTouchEvent(ev: MotionEvent): Boolean = isOpen && curRect.contains(ev.x, ev.y)

            private fun drawExteriorShadowRing(canvas: Canvas, sRect: RectF, sRad: Float, color: Int) {
                shadowPaint.color = color
                if (isTranslucentPopup && Build.VERSION.SDK_INT >= 19 &&
                    Api19ScrimPathOp.subtractRoundRectObj(sRect, sRad, curRect, curRadPx, shadowOuterPath, shadowCutPath, shadowRingPath)
                ) {
                    canvas.drawPath(shadowRingPath, shadowPaint)
                } else if (!isTranslucentPopup) {
                    canvas.drawRoundRect(sRect, sRad, sRad, shadowPaint)
                }
            }

            override fun dispatchDraw(canvas: Canvas) {
                if (!isOpen || curRect.width() <= 1f || curRect.height() <= 1f) return
                if (curShadowAlpha > 0.01f) {
                    val lift = dpf(10f) * curShadowAlpha
                    shadowRect.set(curRect.left - dpf(2f), curRect.top + lift * 0.45f, curRect.right + dpf(2f), curRect.bottom + lift)
                    drawExteriorShadowRing(canvas, shadowRect, curRadPx + dpf(2f), ColorMath.withAlpha(Color.BLACK, 0.18f * curShadowAlpha))
                    shadowRect.set(curRect.left - dpf(5f), curRect.top + lift * 0.8f, curRect.right + dpf(5f), curRect.bottom + lift * 1.5f)
                    drawExteriorShadowRing(canvas, shadowRect, curRadPx + dpf(5f), ColorMath.withAlpha(Color.BLACK, 0.11f * curShadowAlpha))
                }
                val tc = morphP.coerceIn(0f, 1f)

                val save = canvas.save()
                if (App.sdk >= 18) {
                    clipPath.reset()
                    clipPath.addRoundRect(curRect, curRadPx, curRadPx, Path.Direction.CW)
                    try { canvas.clipPath(clipPath) } catch (_: Throwable) { }
                } else {
                    canvas.clipRect(curRect)
                }

                // Full frosted backdrop blur when Prefs.blur is ON (0% sharp unblurred leakage); pure solid single color when Prefs.blur is OFF
                val snap = frostedSnapBmp
                if (useBlurBackdrop && snap != null && !snap.isRecycled && tc > 0.01f) {
                    snapDstRect.set(0f, 0f, width.toFloat(), height.toFloat())
                    snapPaint.alpha = (tc * 255f).roundToInt().coerceIn(0, 255)
                    canvas.drawBitmap(snap, null, snapDstRect, snapPaint)
                }

                // Single premultiplied frosted glass tint (blur ON) or 100% opaque solid single color (blur OFF)
                if (Color.alpha(curBgColor) > 0) {
                    bgPaint.color = curBgColor
                    canvas.drawRoundRect(curRect, curRadPx, curRadPx, bgPaint)
                }

                super.dispatchDraw(canvas)
                drawMorphingSharedLabel(canvas)
                canvas.restoreToCount(save)
            }

            private fun drawMorphingSharedLabel(canvas: Canvas) {
                if (sharedMainText.isEmpty()) return
                val t = morphP
                val tc = t.coerceIn(0f, 1f)
                val ts = t.coerceIn(0f, 1.04f)
                val curMainPx = lerp(startMainPx, endMainPx, ts).coerceAtLeast(dpf(8f))
                val curSuffixPx = lerp(startSuffixPx, endSuffixPx, ts).coerceAtLeast(dpf(8f))
                // Use ONE consistent typeface across 0..1 AND smoothly interpolate letterSpacing from chip's exact tracking -> 0 (ZERO snap!)
                val isBpmHero = anchorChip === bpmChip
                if (sharedMainPaint.typeface !== startTypeface) sharedMainPaint.typeface = startTypeface
                if (sharedSuffixPaint.typeface !== startTypeface) sharedSuffixPaint.typeface = startTypeface
                if (Build.VERSION.SDK_INT >= 21) {
                    val feat = if (isBpmHero) "tnum" else null
                    sharedMainPaint.fontFeatureSettings = feat
                    sharedSuffixPaint.fontFeatureSettings = feat
                    val curLs = lerp(startLetterSpacing, 0f, tc)
                    sharedMainPaint.letterSpacing = curLs
                    sharedSuffixPaint.letterSpacing = curLs
                }
                sharedMainPaint.textSize = curMainPx
                sharedSuffixPaint.textSize = curSuffixPx
                val rawCol = ColorMath.blend(startTextColor, endTextColor, tc)
                val col = if (isBpmHero) BpmCounterMath.dimTextColor(rawCol, sch.dark, bpmRollDimP) else rawCol
                val colAlpha = ((col ushr 24) and 0xFF) / 255f
                sharedMainPaint.color = col
                sharedSuffixPaint.color = if (sharedSuffixText.isNotEmpty()) ColorMath.withAlpha(col, colAlpha * lerp(1f, 0.84f, tc)) else col

                // Interpolate from exact TextView baseline at t=0 -> centered hero baseline at t=1 (0.0px vertical shift!)
                val baseline = lerp(startBaselineY, targetBaselineY, t)

                if (sharedCenteredHero) {
                    val stageScale = if (isBpmHero) lerp(BpmCounterMath.chipRollScale(bpmRollDimP), BpmCounterMath.popupCardRollScale(bpmRollDimP), tc) else 1f
                    val heroInnerScale = if (isBpmHero) (BpmCounterMath.chipRollScale(bpmRollDimP) / stageScale.coerceAtLeast(0.5f)) else 1f
                    val fm = sharedMainPaint.fontMetrics
                    val glyphCenterOffset = (fm.ascent + fm.descent) * 0.5f
                    val rollingInPopup = isBpmHero && (popupRolling || popupBpmSpring.isRunning || bpmChipText.isRolling) && popupBpmSpring.value > 0f
                    val useMorphOdo = isBpmHero && popupBpmSpring.value > 0f && (rollingInPopup || tenthsVisP > 0.005f)
                    if (useMorphOdo) {
                        val chipLiveVal = if (bpmChipText.isRolling && bpmChipText.liveBpmValue > 0f) {
                            bpmChipText.liveBpmValue
                        } else if (bpmChipText.currentTargetBpm > 0) {
                            bpmChipText.currentTargetBpm.toFloat()
                        } else {
                            popupTargetBpmFloat.roundToInt().coerceAtLeast(1).toFloat()
                        }
                        val popupLiveVal = if (rollingInPopup) popupBpmSpring.value else popupTargetBpmFloat.coerceAtLeast(1f)
                        val decReveal = BpmCounterMath.decimalRevealWeight(tc, tenthsVisP)
                        val cols = BpmCounterMath.sampleMorphOdometerColumns(chipLiveVal, popupLiveVal, decReveal)
                        val mW = BpmCounterMath.measureOdometerWidth(sharedMainPaint, cols, popupCharBuf)
                        val sW = if (sharedSuffixText.isNotEmpty()) sharedSuffixPaint.measureText(sharedSuffixText) else 0f
                        val totW = mW + sW
                        val startCX = anchorLabelRect.left + startTextTotalW * 0.5f
                        val heroCX = lerp(startCX, targetLabelRect.centerX(), t)
                        val heroCY = baseline + glyphCenterOffset
                        val drawX = heroCX - totW * 0.5f
                        val glyphH = (fm.descent - fm.ascent).coerceAtLeast(dpf(10f))
                        val rowStep = (glyphH * 0.86f).coerceAtLeast(dpf(11f))
                        val speedUnits = if (decReveal > 0.5f) popupBpmSpring.velocity * 10f else popupBpmSpring.velocity

                        val scOuter = canvas.save()
                        if (abs(heroInnerScale - 1f) > 0.002f) {
                            canvas.scale(heroInnerScale, heroInnerScale, heroCX, heroCY)
                        }
                        val scDrum = canvas.save()
                        val clipTop = lerp(curRect.top, baseline + fm.ascent - dpf(4f), tc)
                        val clipBot = lerp(curRect.bottom, baseline + fm.descent + dpf(8f), tc)
                        canvas.clipRect(curRect.left, clipTop, curRect.right, clipBot)
                        val drawnW = BpmCounterMath.drawContinuousOdometer(
                            canvas = canvas,
                            paint = sharedMainPaint,
                            cols = cols,
                            speedUnitsPerSec = speedUnits,
                            leftX = drawX,
                            baseY = baseline,
                            rowStep = rowStep,
                            glyphCenterOffset = glyphCenterOffset,
                            charBuf = popupCharBuf,
                        )
                        canvas.restoreToCount(scDrum)
                        if (sharedSuffixText.isNotEmpty()) {
                            canvas.drawText(sharedSuffixText, drawX + drawnW, baseline, sharedSuffixPaint)
                        }
                        canvas.restoreToCount(scOuter)
                    } else {
                        val mW = sharedMainPaint.measureText(sharedMainText)
                        val sW = if (sharedSuffixText.isNotEmpty()) sharedSuffixPaint.measureText(sharedSuffixText) else 0f
                        val totW = mW + sW
                        val startCX = anchorLabelRect.left + startTextTotalW * 0.5f
                        val heroCX = lerp(startCX, targetLabelRect.centerX(), t)
                        val heroCY = baseline + glyphCenterOffset
                        val drawX = heroCX - totW * 0.5f
                        val scOuter = if (abs(heroInnerScale - 1f) > 0.002f) {
                            val sc = canvas.save()
                            canvas.scale(heroInnerScale, heroInnerScale, heroCX, heroCY)
                            sc
                        } else -1
                        canvas.drawText(sharedMainText, drawX, baseline, sharedMainPaint)
                        if (sharedSuffixText.isNotEmpty()) {
                            canvas.drawText(sharedSuffixText, drawX + mW, baseline, sharedSuffixPaint)
                        }
                        if (scOuter >= 0) canvas.restoreToCount(scOuter)
                    }
                } else {
                    val drawX = lerp(anchorLabelRect.left, targetLabelRect.left, t)
                    // Only reserve close-button width once the close button actually fades in -> zero mid-flight ellipsis snap!
                    val closeReserve = dpf(40f) * ((tc - 0.30f) / 0.50f).coerceIn(0f, 1f)
                    val availW = (curRect.right - drawX - dpf(12f) - closeReserve).coerceAtLeast(dpf(24f))
                    val mainDraw = if (sharedMainPaint.measureText(sharedMainText) > availW) {
                        val tp = android.text.TextPaint(sharedMainPaint)
                        TextUtils.ellipsize(sharedMainText, tp, availW, TextUtils.TruncateAt.END).toString()
                    } else sharedMainText
                    canvas.drawText(mainDraw, drawX, baseline, sharedMainPaint)
                }
            }
        }

        private fun layoutPopupChildren() {
            val tL = targetRect.left.roundToInt()
            val tT = targetRect.top.roundToInt()
            val tR = targetRect.right.roundToInt()
            val tB = targetRect.bottom.roundToInt()
            val bodyTop = (tT + headerH).coerceAtMost(tB - 1)
            forceLayoutChild(bodyScroll, tL, bodyTop, tR, tB)

            val closeSz = dp(36)
            val cR = tR - dp(12)
            val cT = tT + dp(12)
            forceLayoutChild(closeBtn, cR - closeSz, cT, cR, cT + closeSz)

            if (hasSubHeader) {
                val subL = targetLabelRect.left.roundToInt()
                val subT = targetLabelRect.bottom.roundToInt() + dp(1)
                forceLayoutChild(subHeaderTv, subL, subT, cR - closeSz - dp(4), subT + dp(18))
                subHeaderTv.visibility = View.VISIBLE
            } else {
                subHeaderTv.visibility = View.GONE
            }

            forceLayoutChild(
                sharedIcon,
                targetIconRect.left.roundToInt(),
                targetIconRect.top.roundToInt(),
                targetIconRect.right.roundToInt(),
                targetIconRect.bottom.roundToInt(),
            )
            sharedIcon.pivotX = sharedIcon.width * 0.5f
            sharedIcon.pivotY = sharedIcon.height * 0.5f
            bodyScroll.pivotX = (tR - tL) * 0.5f
            bodyScroll.pivotY = (tB - bodyTop) * 0.25f
        }

        private fun captureAnchorMetrics(anchor: View, iconV: View?, labelV: TextView?) {
            val al = anchor.left + anchor.translationX
            val at = anchor.top + anchor.translationY
            val aw = anchor.width.coerceAtLeast(dp(44))
            val ah = anchor.height.coerceAtLeast(dp(24))
            anchorRect.set(al, at, al + aw, at + ah)
            if (iconV != null && iconV.width > 0 && iconV.height > 0) {
                val il = al + iconV.left
                val itop = at + iconV.top
                anchorIconRect.set(il, itop, il + iconV.width, itop + iconV.height)
            }
            if (labelV != null && labelV.width > 0 && labelV.height > 0) {
                val ll = al + labelV.left + labelV.paddingLeft
                val ltop = at + labelV.top
                anchorLabelRect.set(ll, ltop, ll + (labelV.width - labelV.paddingLeft - labelV.paddingRight).coerceAtLeast(dp(16)), ltop + labelV.height)
                val bl = labelV.baseline
                startBaselineY = if (bl > 0) (ltop + bl.toFloat()) else {
                    val fm = labelV.paint.fontMetrics
                    anchorLabelRect.centerY() - (fm.ascent + fm.descent) * 0.5f
                }
            }
        }

        fun open(
            anchor: View,
            anchorIconView: View,
            anchorLabelView: TextView,
            iconPath: String,
            iconTint: Int,
            sharedMain: String,
            sharedSuffix: String,
            endMainSp: Float,
            endSuffixSp: Float,
            sharedStartColor: Int,
            sharedEndColor: Int,
            centeredHero: Boolean,
            subHeaderText: String?,
            chipBgColor: Int,
            populateBody: (LinearLayout) -> Unit,
        ) {
            val pw = this@PlayerView.width
            val ph = this@PlayerView.height
            if (pw <= 0 || ph <= 0) return
            anchorChip?.alpha = 1f
            anchor.springs.scale.snapTo(1f)
            anchorChip = anchor
            anchorIconViewRef = anchorIconView
            anchorLabelViewRef = anchorLabelView
            val blurOn = Prefs.blur
            useBlurBackdrop = blurOn
            val chipTranslucent = ChipPopupColorMath.isTranslucentChip(chipBgColor)
            isTranslucentPopup = blurOn && chipTranslucent
            val resolvedEndBg = ChipPopupColorMath.resolvePopupBgColor(chipBgColor, underChipSurfaceColor(sch), sch.dark, blurEnabled = blurOn)
            startBgColor = chipBgColor
            endBgColor = if (blurOn && !chipTranslucent) {
                ColorMath.withAlpha(resolvedEndBg, if (sch.dark) 0.72f else 0.78f)
            } else {
                resolvedEndBg
            }
            captureFrostSnapshot(pw, ph)
            startTextColor = sharedStartColor
            endTextColor = sharedEndColor
            sharedMainText = sharedMain
            sharedSuffixText = sharedSuffix
            sharedCenteredHero = centeredHero
            if (anchor === bpmChip) {
                val rawLive = Player.currentBpm?.bpmAt(Player.position) ?: sharedMain.toFloatOrNull() ?: 0f
                val cleanTarget = (rawLive.coerceAtLeast(1f) * 10f).roundToInt() / 10f
                popupTargetBpmFloat = cleanTarget
                popupShowTenths = abs(cleanTarget - cleanTarget.roundToInt()) >= 0.05f
                tenthsVisP = if (popupShowTenths) 1f else 0f
                tenthsVisSpring.snapTo(tenthsVisP)
                if (bpmChipText.isRolling && bpmChipText.liveBpmValue > 0f) {
                    popupBpmSpring.snapTo(bpmChipText.liveBpmValue)
                    popupBpmSpring.velocity = bpmChipText.liveBpmVelocity
                    popupRolling = true
                    popupBpmSpring.animateTo(cleanTarget, BpmCounterMath.predictiveRollSpec(activeBpmWindowMs)) {
                        popupRolling = false
                        val needTenths = abs(popupTargetBpmFloat - popupTargetBpmFloat.roundToInt()) >= 0.05f
                        popupShowTenths = needTenths
                        tenthsVisSpring.animateTo(if (needTenths) 1f else 0f, SpringSpec(180f, 0.98f))
                        onBpmRollFrame()
                    }
                } else {
                    popupRolling = false
                    popupBpmSpring.snapTo(cleanTarget)
                }
            } else {
                popupRolling = false
                tenthsVisP = 0f
                tenthsVisSpring.snapTo(0f)
            }
            startTypeface = anchorLabelView.typeface ?: Fonts.weight(600, solid = false)
            startLetterSpacing = if (Build.VERSION.SDK_INT >= 21) anchorLabelView.letterSpacing else 0f

            // Exact unscaled chip + child icon/label/baseline coordinates in PlayerView space
            captureAnchorMetrics(anchor, anchorIconView, anchorLabelView)

            // Configure exact start & end vector font sizes + exact chip letterSpacing so frame 0 matches chip pixel-for-pixel!
            val spScale = resources.displayMetrics.scaledDensity
            val chipTextPx = anchorLabelView.textSize.coerceAtLeast(11f * spScale)
            startMainPx = chipTextPx
            startSuffixPx = chipTextPx
            endMainPx = endMainSp * spScale
            endSuffixPx = endSuffixSp * spScale

            sharedMainPaint.typeface = startTypeface
            sharedSuffixPaint.typeface = startTypeface
            if (App.sdk < 21) {
                val fakeBold = anchorLabelView.paint.isFakeBoldText
                sharedMainPaint.isFakeBoldText = fakeBold
                sharedSuffixPaint.isFakeBoldText = fakeBold
            }
            if (Build.VERSION.SDK_INT >= 21) {
                val feat = if (anchor === bpmChip) "tnum" else null
                sharedMainPaint.fontFeatureSettings = feat
                sharedSuffixPaint.fontFeatureSettings = feat
                sharedMainPaint.letterSpacing = startLetterSpacing
                sharedSuffixPaint.letterSpacing = startLetterSpacing
            }
            sharedMainPaint.textSize = startMainPx
            sharedSuffixPaint.textSize = startSuffixPx
            val startMeasureMain = if (anchor === bpmChip) {
                val chipInt = if (bpmChipText.currentTargetBpm > 0) bpmChipText.currentTargetBpm else popupTargetBpmFloat.roundToInt().coerceAtLeast(1)
                "$chipInt"
            } else sharedMain
            startTextTotalW = sharedMainPaint.measureText(startMeasureMain) +
                if (sharedSuffix.isNotEmpty()) sharedSuffixPaint.measureText(sharedSuffix) else 0f

            val targetIconPx = dp(if (centeredHero) 20 else 22)
            sharedIcon.bgd = IconDrawable(iconPath, iconTint, targetIconPx)
            closeBtn.tint = sch.onSurfaceVariant

            val cardW = min(pw - dp(36), dp(if (centeredHero) 308 else 356))
            val maxCardH = (ph - Insets.top - Insets.bottom - dp(72)).coerceAtLeast(dp(180))

            // Measure shared label at its final vector font size (letterSpacing=0, same continuous typeface!)
            if (Build.VERSION.SDK_INT >= 21) {
                sharedMainPaint.letterSpacing = 0f
                sharedSuffixPaint.letterSpacing = 0f
            }
            sharedMainPaint.textSize = endMainPx
            sharedSuffixPaint.textSize = endSuffixPx
            val endFm = sharedMainPaint.fontMetrics
            val endTextW = sharedMainPaint.measureText(sharedMain) +
                if (sharedSuffix.isNotEmpty()) sharedSuffixPaint.measureText(sharedSuffix) else 0f
            val labelMaxW = if (centeredHero) (cardW - dp(32)).toFloat() else (cardW - dp(20 + 22 + 10 + 48)).coerceAtLeast(dp(100)).toFloat()
            val lblW = endTextW.coerceIn(dpf(24f), labelMaxW)
            val lblH = (endFm.descent - endFm.ascent).coerceAtLeast(dpf(22f))

            hasSubHeader = !subHeaderText.isNullOrEmpty()
            if (hasSubHeader) {
                subHeaderTv.text = subHeaderText
                subHeaderTv.setTextColor(sch.onSurfaceVariant)
            }

            // Populate & measure extra body underneath the shared header/hero
            bodyCol.gravity = Gravity.START
            bodyCol.removeAllViews()
            populateBody(bodyCol)
            Theme.freezeMaterialTypography(bodyCol)
            bodyScroll.scrollTo(0, 0)
            headerH = if (centeredHero) dp(24) + targetIconPx + dp(6) + lblH.roundToInt() + dp(10) else dp(18) + maxOf(targetIconPx, lblH.roundToInt() + dp(18)) + dp(12)
            bodyCol.measure(
                MeasureSpec.makeMeasureSpec(cardW, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec((maxCardH - headerH).coerceAtLeast(dp(40)), MeasureSpec.AT_MOST),
            )
            val cardH = (headerH + bodyCol.measuredHeight).coerceIn(dp(132), maxCardH)
            val tL = (pw - cardW) / 2f
            val tT = ((ph - cardH) * 0.45f).coerceIn(Insets.top + dp(28).toFloat(), (ph - Insets.bottom - cardH - dp(20)).coerceAtLeast(Insets.top + dp(28)).toFloat())
            targetRect.set(tL, tT, tL + cardW, tT + cardH)

            // Final target rects for the shared Icon & shared Label
            if (centeredHero) {
                val icL = targetRect.centerX() - targetIconPx * 0.5f
                val icT = tT + dp(22)
                targetIconRect.set(icL, icT, icL + targetIconPx, icT + targetIconPx)
                val lbL = targetRect.centerX() - lblW * 0.5f
                val lbT = icT + targetIconPx + dp(6)
                targetLabelRect.set(lbL, lbT, lbL + lblW, lbT + lblH)
            } else {
                val icL = tL + dp(20)
                val icT = tT + dp(22)
                targetIconRect.set(icL, icT, icL + targetIconPx, icT + targetIconPx)
                val lbL = icL + targetIconPx + dp(10)
                val lbT = tT + dp(18)
                targetLabelRect.set(lbL, lbT, lbL + lblW, lbT + lblH)
            }
            targetBaselineY = targetLabelRect.centerY() - (endFm.ascent + endFm.descent) * 0.5f

            // Explicit unconditional layout ONCE before animating — guarantees 100% visible content on frame 0!
            openState = true
            visibility = View.VISIBLE
            bringToFront()
            forceLayoutChild(scrimView, 0, 0, pw, ph)
            forceLayoutChild(morphStage, 0, 0, pw, ph)
            layoutPopupChildren()

            morphSpring.snapTo(0f)
            morphP = 0f
            applyMorphFrame()
            morphSpring.animateTo(1f, Motion.liquid)
            main.updateBack()
        }

        fun dismiss(immediate: Boolean = false) {
            if (!openState && morphP <= 0.0015f) return
            openState = false
            if (immediate) {
                popupBpmSpring.cancel()
                popupRolling = false
                morphSpring.snapTo(0f)
                morphP = 0f
                releaseFrostSnap()
                visibility = View.GONE
                anchorChip?.alpha = 1f
                anchorChip = null; anchorIconViewRef = null; anchorLabelViewRef = null
                applyMorphLayout()
            } else {
                // Re-capture exact current chip + child icon/label/baseline bounds (e.g. if output device name or BPM digit count changed while open)
                anchorChip?.let { ac ->
                    ac.springs.scale.snapTo(1f)
                    if (ac.width > 0 && ac.height > 0) {
                        captureAnchorMetrics(ac, anchorIconViewRef, anchorLabelViewRef)
                        refreshStartTextTotalW()
                    }
                }
                morphSpring.animateTo(0f, closeSpec) {
                    if (!openState) {
                        popupBpmSpring.cancel()
                        popupRolling = false
                        releaseFrostSnap()
                        visibility = View.GONE
                        anchorChip?.alpha = 1f
                        anchorChip = null; anchorIconViewRef = null; anchorLabelViewRef = null
                        applyMorphLayout()
                    }
                }
            }
            main.updateBack()
        }

        private fun applyMorphFrame() {
            val t = morphP
            val tc = t.coerceIn(0f, 1f)
            curScrimAlpha = tc
            curShadowAlpha = tc

            curRect.set(
                lerp(anchorRect.left, targetRect.left, t),
                lerp(anchorRect.top, targetRect.top, t),
                lerp(anchorRect.right, targetRect.right, t),
                lerp(anchorRect.bottom, targetRect.bottom, t),
            )
            curRadPx = lerp(anchorRect.height() * 0.5f, dpf(Shape.XL), tc)
            curBgColor = ChipPopupColorMath.interpolateMorphBgColor(startBgColor, endBgColor, tc)
            val rimAlpha = if (isTranslucentPopup) (if (sch.dark) 0.42f else 0.48f) * tc else 0.34f * tc
            curStrokeColor = ColorMath.withAlpha(if (isTranslucentPopup && sch.dark) ColorMath.blend(sch.outlineVariant, Color.WHITE, 0.35f) else sch.outlineVariant, rimAlpha)

            // 1) Shared Icon glides smoothly from exact integer layout center -> exact chip icon center (0.0px close shift!)
            val laidIconCX = (sharedIcon.left + sharedIcon.right) * 0.5f
            val laidIconCY = (sharedIcon.top + sharedIcon.bottom) * 0.5f
            sharedIcon.translationX = (anchorIconRect.centerX() - laidIconCX) * (1f - t)
            sharedIcon.translationY = (anchorIconRect.centerY() - laidIconCY) * (1f - t)
            val icSc = lerp(anchorIconRect.width() / sharedIcon.width.toFloat().coerceAtLeast(1f), 1f, t).coerceIn(0.4f, 1.15f)
            sharedIcon.scaleX = icSc
            sharedIcon.scaleY = icSc

            // 2) Extra body content & subheader/close button reveal smoothly inside the expanding card
            val bodyA = ((tc - 0.18f) / 0.62f).coerceIn(0f, 1f)
            val cTx = curRect.centerX() - targetRect.centerX()
            val cTy = curRect.centerY() - targetRect.centerY()
            val bSc = lerp(0.86f, 1f, tc)
            bodyScroll.translationX = cTx
            bodyScroll.translationY = cTy + dpf(10f) * (1f - tc)
            bodyScroll.scaleX = bSc
            bodyScroll.scaleY = bSc
            bodyScroll.alpha = bodyA

            subHeaderTv.translationX = (anchorLabelRect.left - targetLabelRect.left) * (1f - t)
            subHeaderTv.translationY = (anchorLabelRect.centerY() - targetLabelRect.centerY()) * (1f - t) + dpf(4f) * (1f - tc)
            subHeaderTv.alpha = ((tc - 0.25f) / 0.55f).coerceIn(0f, 1f)
            closeBtn.translationX = curRect.right - targetRect.right
            closeBtn.translationY = curRect.top - targetRect.top
            closeBtn.alpha = ((tc - 0.35f) / 0.55f).coerceIn(0f, 1f)

            anchorChip?.alpha = if (openState || tc > 0.0015f) 0f else 1f
            val stageScale = if (anchorChip === bpmChip) {
                lerp(BpmCounterMath.chipRollScale(bpmRollDimP), BpmCounterMath.popupCardRollScale(bpmRollDimP), tc)
            } else 1f
            if (curRect.width() > 1f && curRect.height() > 1f) {
                morphStage.pivotX = curRect.centerX()
                morphStage.pivotY = curRect.centerY()
            }
            morphStage.scaleX = stageScale
            morphStage.scaleY = stageScale
            updateScaledCutoutRect(stageScale)
            scrimView.invalidate()
            morphStage.invalidate()
        }
    }

    // --------------------------------------------------------------- inline stage content & Dynamic Lyrics

    fun handleBack(): Boolean {
        if (chipPopup.isOpen) { chipPopup.dismiss(); return true }
        if (drawerSpring.target > 0.5f) { closeDrawer(); return true }
        return false
    }

    /** Ensures Queue / Related rows rendered onto the drawer-less Now Playing stage always match PlayerView's active [sch] contrast. */
    private fun tintStageViewsToPlayerScheme(rootView: View) {
        val appS = Theme.scheme
        if (appS.dark == sch.dark) return
        when (rootView) {
            is TextView -> {
                val c = rootView.currentTextColor
                val mapped = when (c) {
                    appS.onSurface -> sch.onSurface
                    appS.onSurfaceVariant -> sch.onSurfaceVariant
                    appS.primary -> sch.primary
                    else -> null
                }
                if (mapped != null) rootView.setTextColor(mapped)
            }
            is IconBtn -> {
                if (rootView.tint == null || rootView.tint == appS.onSurfaceVariant) {
                    rootView.tint = sch.onSurfaceVariant
                }
            }
            is ViewGroup -> {
                for (i in 0 until rootView.childCount) tintStageViewsToPlayerScheme(rootView.getChildAt(i))
            }
        }
    }

    /** Staggered top-to-bottom cascade entrance for visible rows inside the drawer-less inline stage. */
    private fun cascadeRevealStageRows(container: ViewGroup, dir: Int = 0, maxStaggerItems: Int = 8) {
        val count = minOf(container.childCount, maxStaggerItems)
        for (i in 0 until count) {
            val child = container.getChildAt(i) ?: continue
            child.alpha = 0f
            child.springs.alpha.snapTo(0f)
            child.springs.ty.snapTo(dpf(18f + i * 3f))
            if (dir != 0) child.springs.tx.snapTo(dpf(28f) * dir) else child.springs.tx.snapTo(0f)
            val delay = i * 22L
            if (delay == 0L) {
                child.springs.alpha.animateTo(1f, Motion.effectsDefault)
                child.springs.ty.animateTo(0f, Motion.spatialDefault)
                if (dir != 0) child.springs.tx.animateTo(0f, Motion.spatialDefault)
            } else {
                child.postDelayed({
                    if (child.isAttachedToWindow) {
                        child.springs.alpha.animateTo(1f, Motion.effectsDefault)
                        child.springs.ty.animateTo(0f, Motion.spatialDefault)
                        if (dir != 0) child.springs.tx.animateTo(0f, Motion.spatialDefault)
                    }
                }, delay)
            }
        }
    }

    private fun populateTab(tab: Int, dir: Int, openingFromClosed: Boolean = false) {
        sheetBody.setPadding(0, dp(6), 0, if (tab == 1) 0 else dp(16))
        if (tab != 1) {
            syncedLyrics?.stopTicker()
            syncedLyrics?.stopScrollSpring()
            syncedLyrics = null
            renderedLyricsKey = null
        }
        when (tab) { 0 -> refreshQueue(animateRows = openingFromClosed || dir != 0, dir = dir); 1 -> loadLyrics(animateRows = openingFromClosed || dir != 0, dir = dir); else -> loadRelated(dir = dir) }
        if (tab != 1 || syncedLyrics == null) sheetScroll.scrollTo(0, 0)
        sheetScroll.post { inlineStage.invalidate() }
        applyDrawerVisuals()
        if (dir != 0 && tab != 1) {
            sheetBody.springs.alpha.snapTo(0.25f); sheetBody.springs.alpha.animateTo(1f, Motion.effectsDefault)
            sheetBody.springs.tx.snapTo(dpf(32f) * dir); sheetBody.springs.tx.animateTo(0f, Motion.spatialDefault)
        } else {
            sheetBody.springs.tx.snapTo(0f)
            sheetBody.springs.alpha.snapTo(1f)
            sheetBody.alpha = 1f
        }
    }

    private fun refreshQueue(animateRows: Boolean = false, dir: Int = 0) {
        if (!::sheetBody.isInitialized) return
        sheetBody.removeAllViews()
        val q = Player.queue
        val start = maxOf(0, Player.index - 1)
        val end = minOf(q.size, start + 80)
        for (i in start until end) {
            val row = Rows.song(main, q[i], qHost, q, i)
            if (i == Player.index) {
                val qSelCol = if (!Prefs.blur) (ColorMath.blend(sch.surfaceContainerHigh, sch.primary, 0.22f) or (0xFF shl 24))
                else ColorMath.withAlpha(if (sch.dark) Color.WHITE else sch.primary, if (sch.dark) 0.13f else 0.16f)
                row.bgd = shape(qSelCol, Shape.L)
            }
            tintStageViewsToPlayerScheme(row)
            sheetBody.addView(row, lp(l = dp(8), r = dp(8)))
        }
        if (q.isEmpty()) {
            val emp = Rows.empty(main, Ic.QUEUE, "キューは空です", "")
            tintStageViewsToPlayerScheme(emp)
            sheetBody.addView(emp)
        } else if (animateRows) {
            cascadeRevealStageRows(sheetBody, dir)
        }
    }

    private val qHost = object : app.soniva.ui.ItemHost {
        override fun open(item: app.soniva.model.Item, context: List<Song>?, index: Int) { Player.playAt(index) }
        override fun more(item: app.soniva.model.Item) { host.more(item) }
    }

    fun refreshLyricsLayout(animate: Boolean = true) {
        val oldScale = LyricsStyleMath.fontScale(lastLyricsFontSize)
        val newScale = LyricsStyleMath.fontScale(activeLyricsFontSize)
        val oldCenter = lastLyricsCenterAlign
        val newCenter = activeLyricsCenterAlign
        lastLyricsFontSize = activeLyricsFontSize
        lastLyricsCenterAlign = newCenter
        renderedLyricsKey = null
        if (drawerP > 0.05f && sheetTab == 1) {
            loadLyrics(animateRows = false)
            if (animate) {
                sheetBody.post {
                    val w = sheetBody.width.toFloat().coerceAtLeast(1f)
                    val h = sheetBody.height.toFloat().coerceAtLeast(1f)
                    sheetBody.pivotX = if (newCenter) w * 0.5f else dpf(24f)
                    sheetBody.pivotY = (sheetScroll.scrollY + sheetScroll.height * 0.5f).coerceIn(0f, h)
                    when {
                        abs(oldScale - newScale) > 0.005f -> {
                            val ratio = (oldScale / newScale).coerceIn(0.74f, 1.32f)
                            sheetBody.springs.scale.snapTo(ratio)
                            sheetBody.springs.scale.animateTo(1f, Motion.spatialDefault)
                            sheetBody.springs.alpha.snapTo(0.62f)
                            sheetBody.springs.alpha.animateTo(1f, Motion.effectsDefault)
                        }
                        oldCenter != newCenter -> {
                            val dir = if (newCenter) 1f else -1f
                            sheetBody.springs.tx.snapTo(-dpf(22f) * dir)
                            sheetBody.springs.tx.animateTo(0f, Motion.spatialDefault)
                            sheetBody.springs.scale.snapTo(0.96f)
                            sheetBody.springs.scale.animateTo(1f, Motion.spatialDefault)
                            sheetBody.springs.alpha.snapTo(0.42f)
                            sheetBody.springs.alpha.animateTo(1f, Motion.effectsDefault)
                        }
                        else -> {
                            sheetBody.springs.ty.snapTo(dpf(14f))
                            sheetBody.springs.ty.animateTo(0f, Motion.spatialDefault)
                            sheetBody.springs.alpha.snapTo(0.35f)
                            sheetBody.springs.alpha.animateTo(1f, Motion.effectsDefault)
                        }
                    }
                }
            }
        }
    }

    /** Quick lyrics settings sheet opened from Portrait top-right gear (beside ∨) or Landscape swapped top-bar button while viewing lyrics. */
    private fun openLyricsSettingsSheet() {
        val s = Theme.scheme
        val ev = AppTheme.isEverything()
        val cur = Player.current
        val hasCurLrc = cur != null && app.soniva.net.LocalLyricsStore.has(cur.videoId)
        var sheetDlg: app.soniva.ui.M3Dialog? = null

        val editCover = isCoverCompact
        val body = main.vbox {
            val styleCard = main.vbox {
                bgd = shape(s.surfaceContainer, if (ev) 12f else Shape.L)
                setPadding(dp(14), dp(12), dp(14), dp(14))
                val alignRow = main.hbox(Gravity.CENTER_VERTICAL) {
                    addView(View(main).apply { bgd = IconDrawable(Ic.LYRICS, s.primary) }, lp(dp(20), dp(20), r = dp(10)))
                    addView(main.vbox {
                        addView(main.text("歌詞を中央揃えにする", Type.TitleSmall, s.onSurface))
                        addView(
                            main.text(
                                if (editCover) "サブディスプレイ専用の配置設定（通常画面と独立）" else "歌詞テキストを中央寄せで表示します",
                                Type.BodySmall,
                                s.onSurfaceVariant,
                                1,
                            ),
                        )
                    }, lp(0, WRAP, 1f, r = dp(8)))
                    val sw = app.soniva.ui.M3Switch(main).apply {
                        setInitial(Prefs.lyricsCenterAlignFor(editCover))
                        onChange = { on ->
                            Prefs.setLyricsCenterAlignFor(editCover, on)
                            refreshLyricsLayout(animate = true)
                        }
                    }
                    addView(sw)
                    setOnClickListener { sw.performClick() }
                }
                addView(alignRow, lp(MATCH, WRAP, b = dp(12)))
                addView(main.text(if (editCover) "文字の大きさ（サブディスプレイ）" else "文字の大きさ", Type.LabelLarge, s.onSurfaceVariant), lp(b = dp(8)))
                addView(
                    app.soniva.ui.ConnectedGroup(
                        main,
                        listOf("小" to null, "標準" to null, "大" to null, "特大" to null),
                        Prefs.lyricsFontSizeFor(editCover),
                    ) { idx ->
                        Prefs.setLyricsFontSizeFor(editCover, idx)
                        refreshLyricsLayout(animate = true)
                    },
                    lp(MATCH, WRAP),
                )
            }
            addView(styleCard, lp(MATCH, WRAP, b = dp(10)))

            if (cur != null) {
                val lrcCard = main.vbox {
                    bgd = shape(s.surfaceContainer, if (ev) 12f else Shape.L)
                    val loadRow = main.hbox(Gravity.CENTER_VERTICAL) {
                        setPadding(dp(14), dp(13), dp(14), dp(13))
                        addView(View(main).apply { bgd = IconDrawable(Ic.FOLDER, s.primary) }, lp(dp(20), dp(20), r = dp(10)))
                        addView(main.vbox {
                            addView(main.text("ローカル歌詞 (.lrc) を読み込む", Type.TitleSmall, s.onSurface))
                            addView(main.text(if (hasCurLrc) "この曲に適用中（差し替え可能）" else "端末の .lrc / .txt ファイルを適用", Type.BodySmall, s.onSurfaceVariant, 1))
                        }, lp(0, WRAP, 1f))
                        setOnClickListener {
                            sheetDlg?.dismiss()
                            main.pickLocalLrcFor(cur) { refreshLyricsLayout(animate = true) }
                        }
                    }
                    Press.attach(loadRow, 0.98f)
                    addView(loadRow, lp(MATCH, WRAP))

                    if (hasCurLrc) {
                        addView(View(main).apply { setBackgroundColor(ColorMath.withAlpha(s.outlineVariant, 0.35f)) }, lp(MATCH, dp(1), l = dp(44), r = dp(14)))
                        val clearRow = main.hbox(Gravity.CENTER_VERTICAL) {
                            setPadding(dp(14), dp(13), dp(14), dp(13))
                            addView(View(main).apply { bgd = IconDrawable(Ic.DELETE, s.error) }, lp(dp(20), dp(20), r = dp(10)))
                            addView(main.vbox {
                                addView(main.text("この曲のローカル歌詞を削除", Type.TitleSmall, s.onSurface))
                                addView(main.text("オンライン歌詞の自動取得に戻します", Type.BodySmall, s.onSurfaceVariant, 1))
                            }, lp(0, WRAP, 1f))
                            setOnClickListener {
                                sheetDlg?.dismiss()
                                main.clearLocalLrcFor(cur) { refreshLyricsLayout(animate = true) }
                            }
                        }
                        Press.attach(clearRow, 0.98f)
                        addView(clearRow, lp(MATCH, WRAP))
                    }
                }
                addView(lrcCard, lp(MATCH, WRAP))
            }
        }

        sheetDlg = app.soniva.ui.M3Dialog(main).asBottomSheet()
            .title("歌詞設定")
            .view(body)
            .button("詳細設定") { d ->
                d.dismiss()
                onCollapse()
                main.push(SettingsScreen(main, SettingsCat.PLAYBACK))
            }
            .button("閉じる", true) { it.dismiss() }
            .show()
    }

    private fun buildLyricsSourceHeader(res: LyricsResult): View {
        val pillBg = ColorMath.withAlpha(if (sch.dark) Color.WHITE else sch.primary, if (sch.dark) 0.14f else 0.12f)
        val pillFg = ColorMath.withAlpha(sch.onSurface, 0.88f)
        val centered = activeLyricsCenterAlign
        val padH = dp(LyricsStyleMath.horizontalPaddingDp(useCompactLyrics))
        return main.hbox(if (centered) Gravity.CENTER else Gravity.CENTER_VERTICAL) {
            setPadding(padH, dp(if (useCompactLyrics) 8 else 14), padH, dp(6))
            addView(main.hbox(Gravity.CENTER_VERTICAL) {
                bgd = shape(pillBg, Shape.FULL)
                setPadding(dp(11), dp(5), dp(12), dp(5))
                addView(View(main).apply { bgd = IconDrawable(Ic.LYRICS, pillFg, dp(14)) }, lp(dp(14), dp(14), r = dp(6)))
                addView(main.text(res.formatLabel, Type.LabelMedium, pillFg, 1) {
                    typeface = Fonts.weight(600, solid = false)
                })
            })
        }
    }

    private fun buildLyricsFooter(res: LyricsResult): View {
        val centered = activeLyricsCenterAlign
        val textGrav = if (centered) Gravity.CENTER_HORIZONTAL else Gravity.START
        val padH = dp(LyricsStyleMath.horizontalPaddingDp(useCompactLyrics))
        return main.vbox(if (centered) Gravity.CENTER_HORIZONTAL else Gravity.START) {
            setPadding(padH, dp(if (useCompactLyrics) 14 else 22), padH, dp(12))
            addView(View(main).apply {
                setBackgroundColor(ColorMath.withAlpha(sch.onSurfaceVariant, 0.24f))
            }, lp(MATCH, dp(1), b = dp(12)))
            addView(main.text("ソース: ${res.formatLabel}", Type.LabelMedium, ColorMath.withAlpha(sch.onSurface, 0.82f)) {
                gravity = textGrav
                typeface = Fonts.weight(600, solid = false)
            }, lp(MATCH, WRAP))
            if (res.footer.isNotEmpty()) {
                addView(main.text(res.footer, Type.BodySmall, ColorMath.withAlpha(sch.onSurfaceVariant, 0.78f)) {
                    gravity = textGrav
                }, lp(MATCH, WRAP, t = dp(4)))
            }
            addView(main.text(LyricsResult.NOTICE_DESC, Type.BodySmall, ColorMath.withAlpha(sch.onSurfaceVariant, 0.74f)) {
                gravity = textGrav
            }, lp(MATCH, WRAP, t = dp(4)))
        }
    }

    private fun loadLyrics(animateRows: Boolean = false, dir: Int = 0) {
        syncedLyrics?.stopTicker()
        syncedLyrics?.stopScrollSpring()
        syncedLyrics = null
        sheetBody.removeAllViews()
        sheetBody.setPadding(0, dp(6), 0, 0)
        val song = Player.current
        if (song == null) {
            renderedLyricsKey = null
            val emp = Rows.empty(main, Ic.LYRICS, "歌詞はありません", "", "閉じる") { closeDrawer() }
            tintStageViewsToPlayerScheme(emp)
            sheetBody.addView(emp)
            return
        }
        renderedLyricsKey = "${song.videoId}:${Player.lyricsResolved}:${Player.currentLyrics?.source}:${Player.currentLyrics?.subeanaStyle}:${activeLyricsCenterAlign}:${activeLyricsFontSize}:${useCompactLyrics}:${System.identityHashCode(Player.currentLyrics)}"
        if (!Player.lyricsResolved) {
            lyricsWasLoading = true
            sheetBody.addView(Rows.loading(main))
            Player.ensureLyrics()
            return
        }
        val animateTopDown = lyricsWasLoading
        lyricsWasLoading = false
        val res = Player.currentLyrics
        if (res == null) {
            val emp = Rows.empty(main, Ic.LYRICS, "歌詞はありません", "この曲の歌詞は提供されていません", "閉じる") { closeDrawer() }
            tintStageViewsToPlayerScheme(emp)
            sheetBody.addView(emp)
            return
        }

        val shouldCascade = animateTopDown || animateRows
        val cascadeDir = if (animateTopDown) 0 else dir
        if (res.isSynced) {
            lyricsManualPauseUntil = 0L
            val sv = SyncedLyricsView(res, prepareEntrance = shouldCascade)
            syncedLyrics = sv
            sheetBody.addView(sv, lp(MATCH, WRAP))
            // Use OnPreDrawListener so topPadding, scroll centering, and initial hidden/blurred row staging ALL settle
            // BEFORE Android draws the very first frame (eliminates the 1-frame flash & layout/scroll jolt!).
            val vto = sheetScroll.viewTreeObserver
            vto.addOnPreDrawListener(object : android.view.ViewTreeObserver.OnPreDrawListener {
                override fun onPreDraw(): Boolean {
                    if (syncedLyrics !== sv) {
                        try { sheetScroll.viewTreeObserver.removeOnPreDrawListener(this) } catch (_: Throwable) { }
                        return true
                    }
                    if (sv.syncTopCenterPadding()) {
                        // Padding changed -> wait for the immediate re-layout pass before drawing frame 0!
                        return false
                    }
                    try { sheetScroll.viewTreeObserver.removeOnPreDrawListener(this) } catch (_: Throwable) { }
                    sv.updatePosition(Player.position, immediate = true)
                    if (shouldCascade) {
                        sv.playEntranceCascade(cascadeDir)
                    } else {
                        sv.alpha = 1f
                    }
                    inlineStage.invalidate()
                    return true
                }
            })
        } else {
            val centered = activeLyricsCenterAlign
            val padH = dp(LyricsStyleMath.horizontalPaddingDp(useCompactLyrics))
            val lineSp = LyricsStyleMath.plainSp(compact, activeLyricsFontSize, landscape = useCompactLyrics)
            val lineViews = ArrayList<View>()
            val plainBox = main.vbox {
                setPadding(0, 0, 0, 0)
                if (shouldCascade) alpha = 0f
                val hdr = buildLyricsSourceHeader(res)
                addView(hdr, lp(MATCH, WRAP))
                lineViews.add(hdr)
                val rawLines = res.plainText.lines()
                rawLines.forEach { rawLine ->
                    val trimmed = rawLine.trimEnd()
                    if (trimmed.isEmpty()) {
                        addView(View(main), lp(MATCH, dp(10)))
                    } else {
                        val tv = main.text(trimmed, Type.TitleLarge, sch.onSurface) {
                            includeFontPadding = true
                            gravity = if (centered) Gravity.CENTER_HORIZONTAL else Gravity.START
                            setTextSize(TypedValue.COMPLEX_UNIT_SP, lineSp)
                            setLineSpacing(dpf(6f), 1f)
                            typeface = Fonts.weight(700, solid = false)
                            if (App.sdk < 21) paint.isFakeBoldText = true
                        }
                        if (res.subeanaStyle) SubeanaTypography.applyTo(tv, trimmed)
                        addView(tv, lp(MATCH, WRAP, l = padH, r = padH, t = dp(5), b = dp(5)))
                        lineViews.add(tv)
                    }
                }
                val footer = buildLyricsFooter(res)
                addView(footer, lp(MATCH, WRAP))
                lineViews.add(footer)
            }
            sheetBody.addView(plainBox, lp(MATCH, WRAP))
            if (shouldCascade) {
                sheetScroll.viewTreeObserver.addOnPreDrawListener(object : android.view.ViewTreeObserver.OnPreDrawListener {
                    override fun onPreDraw(): Boolean {
                        try { sheetScroll.viewTreeObserver.removeOnPreDrawListener(this) } catch (_: Throwable) { }
                        if (plainBox.isAttachedToWindow) {
                            plainBox.alpha = 1f
                            triggerPlainLyricsBlurCascade(lineViews, cascadeDir)
                            inlineStage.invalidate()
                        }
                        return true
                    }
                })
            } else {
                sheetScroll.post { inlineStage.invalidate() }
            }
        }
    }

    /** Line-by-line blur-dissolve entrance cascade for unsynced lyrics rows (staged before first drawn frame -> zero flash!). */
    private fun triggerPlainLyricsBlurCascade(rows: List<View>, dir: Int) {
        val vh = sheetScroll.height.takeIf { it > 0 } ?: dp(420)
        val visible = rows.filter { it.top <= vh + dp(32) }.take(12)
        val targets = if (visible.isNotEmpty()) visible else rows.take(10)
        for (i in targets.indices) {
            val v = targets[i]
            val delayMs = i * 36L
            v.alpha = 0f
            v.translationY = dpf(14f)
            if (dir != 0) v.translationX = dpf(14f) * dir
            var lastBucket = 12
            if (App.sdk >= 31) Api31Blur.applyBucket(v, 12)
            val blurSpring = Spring(1f, SpringSpec(95f, 0.98f)) { b ->
                val bk = (b.coerceIn(0f, 1f) * 12f).roundToInt().coerceIn(0, 12)
                if (bk != lastBucket) {
                    lastBucket = bk
                    if (App.sdk >= 31) Api31Blur.applyBucket(v, bk)
                }
            }
            val start = Runnable {
                if (v.isAttachedToWindow) {
                    v.springs.alpha.snapTo(0f)
                    v.springs.alpha.animateTo(1f, SpringSpec(115f, 0.98f))
                    v.springs.ty.snapTo(dpf(14f))
                    v.springs.ty.animateTo(0f, SpringSpec(140f, 0.96f))
                    if (dir != 0) {
                        v.springs.tx.snapTo(dpf(14f) * dir)
                        v.springs.tx.animateTo(0f, SpringSpec(140f, 0.96f))
                    }
                    blurSpring.animateTo(0f, SpringSpec(95f, 0.98f))
                }
            }
            if (delayMs <= 0L) start.run() else v.postDelayed(start, delayMs)
        }
    }

    /** Bold line-by-line synced lyrics view: keeps active lyric centered at 50% of viewport, ultra-stable critically-damped motion, landscape-safe sizing & padding, pre-staged zero-jank blur-dissolve entrance, and flush bottom footer. */
    @SuppressLint("ViewConstructor")
    private inner class SyncedLyricsView(private val res: LyricsResult, prepareEntrance: Boolean = false) : LinearLayout(main), SyncedLyricsController {
        private val headerView: View
        private val footerView: View
        private val rows = ArrayList<LyricLineRow>(res.lines.size)
        private var activeIdx = -2
        private var lastViewportSyncScrollY = -99999
        private var lastTopPadPx = -1
        private var lastAppliedLand = isLand
        private val scrollSpec = SpringSpec(105f, 1.0f) // critically damped -> zero overshoot/jolt
        private val scrollSpring = Spring(0f, scrollSpec) { y ->
            if (!lyricsScrollTouch) {
                sheetScroll.scrollTo(0, y.roundToInt().coerceAtLeast(0))
                inlineStage.invalidate()
            }
            syncViewportBlurIfScrolled()
        }
        private val scrollObserver = android.view.ViewTreeObserver.OnScrollChangedListener {
            syncViewportBlurIfScrolled()
        }

        init {
            orientation = VERTICAL
            clipChildren = false
            clipToPadding = false
            setPadding(0, 0, 0, 0)
            // Pre-hide whole view until OnPreDrawListener completes layout + scroll centering + row staging (0-frame flash!)
            if (prepareEntrance) alpha = 0f
            headerView = buildLyricsSourceHeader(res)
            addView(headerView, lp(MATCH, WRAP))
            val initialActive = LrcParser.activeIndex(res.lines, Player.position)
            activeIdx = initialActive
            res.lines.forEachIndexed { idx, line ->
                val row = LyricLineRow(idx, line, initialActive)
                rows.add(row)
                addView(row, lp(MATCH, WRAP))
            }
            footerView = buildLyricsFooter(res)
            addView(footerView, lp(MATCH, WRAP))
            syncTopCenterPadding()
        }

        /** Updates top centering padding for current viewport height & orientation. Returns true if padding changed. */
        fun syncTopCenterPadding(): Boolean {
            val vh = sheetScroll.height
            if (vh <= 0) return false
            val desiredTop = LyricsStyleMath.topCenterPaddingPx(vh, Theme.density, useCompactLyrics)
            if (desiredTop != lastTopPadPx) {
                lastTopPadPx = desiredTop
                setPadding(0, desiredTop, 0, 0) // strictly 0 bottom padding -> scroll stops flush at the footer!
                return true
            }
            return false
        }

        override fun onViewportResized() {
            val compactChanged = lastAppliedLand != useCompactLyrics
            lastAppliedLand = useCompactLyrics
            if (compactChanged) {
                val padH = dp(LyricsStyleMath.horizontalPaddingDp(useCompactLyrics))
                headerView.setPadding(padH, dp(if (useCompactLyrics) 8 else 14), padH, dp(6))
                footerView.setPadding(padH, dp(if (useCompactLyrics) 14 else 22), padH, dp(12))
                rows.forEach { it.applyResponsiveTypography() }
            }
            syncTopCenterPadding()
            // Re-center active lyric AFTER the resize layout pass finishes (never read stale row.top!)
            sheetScroll.viewTreeObserver.addOnPreDrawListener(object : android.view.ViewTreeObserver.OnPreDrawListener {
                override fun onPreDraw(): Boolean {
                    if (syncedLyrics !== this@SyncedLyricsView) {
                        try { sheetScroll.viewTreeObserver.removeOnPreDrawListener(this) } catch (_: Throwable) { }
                        return true
                    }
                    if (syncTopCenterPadding()) return false
                    try { sheetScroll.viewTreeObserver.removeOnPreDrawListener(this) } catch (_: Throwable) { }
                    updatePosition(Player.position, immediate = true)
                    return true
                }
            })
        }

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            sheetScroll.viewTreeObserver.addOnScrollChangedListener(scrollObserver)
        }

        override fun onDetachedFromWindow() {
            try { sheetScroll.viewTreeObserver.removeOnScrollChangedListener(scrollObserver) } catch (_: Throwable) { }
            super.onDetachedFromWindow()
        }

        private fun syncViewportBlurIfScrolled(force: Boolean = false) {
            if (App.sdk < 31) return
            val sy = sheetScroll.scrollY
            if (!force && abs(sy - lastViewportSyncScrollY) < dp(18)) return
            lastViewportSyncScrollY = sy
            val vh = sheetScroll.height.takeIf { it > 0 } ?: dp(400)
            val visTop = sy - dp(90)
            val visBot = sy + vh + dp(90)
            for (i in rows.indices) {
                val r = rows[i]
                val ry = this.top + r.top
                val inView = (ry + r.height >= visTop) && (ry <= visBot)
                r.setInViewport(inView)
            }
        }

        override fun ensureTicker() {}
        override fun stopTicker() {}
        override fun stopScrollSpring() { scrollSpring.snapTo(sheetScroll.scrollY.toFloat()) }
        override fun recolor() { rows.forEach { it.refreshVisual(activeIdx) } }
        override fun refreshAlignment() { rows.forEach { it.applyAlignment() } }

        override fun playEntranceCascade(dir: Int) {
            val sy = sheetScroll.scrollY
            val vh = sheetScroll.height.takeIf { it > 0 } ?: dp(420)
            val visTop = sy - dp(24)
            val visBot = sy + vh + dp(24)
            val staged = ArrayList<LyricLineRow>(12)
            for (i in rows.indices) {
                val r = rows[i]
                val ry = this.top + r.top
                if (ry + r.height >= visTop && ry <= visBot) {
                    staged.add(r)
                }
            }
            if (staged.isEmpty() && rows.isNotEmpty()) {
                val center = activeIdx.coerceIn(0, rows.lastIndex)
                val lo = (center - 2).coerceAtLeast(0)
                val hi = (center + 8).coerceAtMost(rows.lastIndex)
                for (i in lo..hi) staged.add(rows[i])
            }
            // Gently reveal header if it sits inside the initial viewport
            val hdrY = this.top + headerView.top
            if (hdrY + headerView.height >= visTop && hdrY <= visBot) {
                headerView.alpha = 0f
                headerView.springs.alpha.snapTo(0f)
                headerView.springs.alpha.animateTo(1f, SpringSpec(115f, 0.98f))
            }
            staged.forEachIndexed { step, child ->
                child.triggerEntrance(step * 36L, dir)
            }
            alpha = 1f
        }

        override fun updatePosition(posMs: Long, immediate: Boolean) {
            syncTopCenterPadding()
            val next = LrcParser.activeIndex(res.lines, posMs)
            if (next == activeIdx && !immediate) return
            activeIdx = next
            rows.forEach { row -> row.setTarget(next, animate = !immediate) }
            if (next in rows.indices) {
                val now = SystemClock.uptimeMillis()
                if (immediate || (!lyricsScrollTouch && now >= lyricsManualPauseUntil)) {
                    val viewH = sheetScroll.height
                    if (viewH > 0) {
                        val maxScroll = (sheetBody.height - viewH).coerceAtLeast(0)
                        val row = rows[next]
                        // Always keep the active picked-up lyric centered at 50% of the lyrics viewport (clamped cleanly at bottom footer)
                        val target = (this.top + row.top + row.height / 2 - viewH / 2).coerceIn(0, maxScroll)
                        if (!immediate) {
                            // Preserve running velocity across consecutive lines (zero brake-and-lurch snap!)
                            if (!scrollSpring.isRunning || abs(scrollSpring.value - sheetScroll.scrollY) > dp(6)) {
                                scrollSpring.snapTo(sheetScroll.scrollY.toFloat())
                            }
                            scrollSpring.animateTo(target.toFloat(), scrollSpec)
                        } else {
                            scrollSpring.snapTo(target.toFloat())
                            sheetScroll.scrollTo(0, target)
                            inlineStage.invalidate()
                        }
                    }
                }
            }
            syncViewportBlurIfScrolled(force = true)
        }

        @SuppressLint("ViewConstructor")
        private inner class LyricLineRow(private val idx: Int, private val line: LyricLine, initialActive: Int) : TextView(main) {
            private var focus = if (idx == initialActive) 1f else 0f
            private var lastActive = initialActive
            private var enterA = 1f
            private var enterTy = 0f
            private var enterTx = 0f
            private var enterBlurP = 0f
            private var inViewport = true
            private var lastBlurBucket = 0

            private val focusSpec = SpringSpec(140f, 0.98f) // smooth critically-damped pickup scale (zero bounce/jolt)
            private val focusSpring = Spring(focus, focusSpec) { f ->
                focus = f.coerceIn(0f, 1f)
                applyVisualState()
            }
            private val enterAlphaSpring = Spring(1f, SpringSpec(115f, 0.98f)) { v ->
                enterA = v.coerceIn(0f, 1f)
                applyVisualState()
            }
            private val enterTySpring = Spring(0f, SpringSpec(140f, 0.96f)) { v ->
                enterTy = v
                applyVisualState()
            }
            private val enterTxSpring = Spring(0f, SpringSpec(140f, 0.96f)) { v ->
                enterTx = v
                applyVisualState()
            }
            private val enterBlurSpring = Spring(0f, SpringSpec(95f, 0.98f)) { v ->
                enterBlurP = v.coerceIn(0f, 1f)
                updateBlurBucket()
            }

            init {
                val nl = line.text.indexOf('\n')
                type(Type.HeadlineSmall)
                Theme.freezeMaterialTypography(this)
                includeFontPadding = true // prevents Kanji/Kana ascenders & RenderEffect blur from ever clipping vertically
                if (res.subeanaStyle) {
                    SubeanaTypography.applyTo(this, line.text, dualLineNewlineIdx = nl)
                } else {
                    text = if (nl > 0) {
                        SpannableString(line.text).apply {
                            setSpan(RelativeSizeSpan(0.68f), nl + 1, line.text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        }
                    } else line.text
                    typeface = Fonts.weight(700, solid = false)
                    if (App.sdk < 21) paint.isFakeBoldText = true
                }
                applyResponsiveTypography()
                applyAlignment()
                isClickable = true
                setOnClickListener {
                    fireHaptic(strong = false)
                    lyricsManualPauseUntil = 0L
                    Player.seekTo(line.startMs)
                    updatePosition(line.startMs, immediate = false)
                }
                applyVisualState()
            }

            fun applyResponsiveTypography() {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, LyricsStyleMath.activeSp(compact, activeLyricsFontSize, landscape = useCompactLyrics))
                setLineSpacing(dpf(if (useCompactLyrics) 3f else 5f), 1f)
                val padH = dp(LyricsStyleMath.horizontalPaddingDp(useCompactLyrics))
                val padV = dp(if (useCompactLyrics) 8 else 10)
                setPadding(padH, padV, padH, padV)
                pivotX = if (activeLyricsCenterAlign) width * 0.5f else padH.toFloat()
            }

            fun applyAlignment() {
                val centered = activeLyricsCenterAlign
                gravity = if (centered) Gravity.CENTER_HORIZONTAL else Gravity.START
                pivotX = if (centered) width * 0.5f else paddingLeft.toFloat()
                pivotY = height * 0.5f
                invalidate()
            }

            override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
                super.onSizeChanged(w, h, oldw, oldh)
                pivotX = if (activeLyricsCenterAlign) w * 0.5f else paddingLeft.toFloat()
                pivotY = h * 0.5f
            }

            fun setInViewport(vis: Boolean) {
                if (inViewport == vis) return
                inViewport = vis
                updateBlurBucket()
            }

            fun triggerEntrance(delayMs: Long, dir: Int) {
                enterA = 0f
                enterAlphaSpring.snapTo(0f)
                enterTy = dpf(14f)
                enterTySpring.snapTo(enterTy)
                enterTx = if (dir != 0) dpf(14f) * dir else 0f
                enterTxSpring.snapTo(enterTx)
                enterBlurP = 1f
                enterBlurSpring.snapTo(1f)
                applyVisualState()
                val run = Runnable {
                    if (isAttachedToWindow) {
                        enterAlphaSpring.animateTo(1f, SpringSpec(115f, 0.98f))
                        enterTySpring.animateTo(0f, SpringSpec(140f, 0.96f))
                        if (dir != 0) enterTxSpring.animateTo(0f, SpringSpec(140f, 0.96f))
                        enterBlurSpring.animateTo(0f, SpringSpec(95f, 0.98f))
                    }
                }
                if (delayMs <= 0L) run.run() else postDelayed(run, delayMs)
            }

            fun setTarget(active: Int, animate: Boolean) {
                lastActive = active
                val target = if (idx == active) 1f else 0f
                if (animate) focusSpring.animateTo(target, focusSpec) else { focusSpring.snapTo(target); focus = target }
                applyVisualState()
            }

            fun refreshVisual(active: Int) {
                lastActive = active
                applyVisualState()
            }

            private fun updateBlurBucket() {
                if (App.sdk < 31) return
                val isTargetActive = lastActive >= 0 && idx == lastActive
                // Clear blur immediately before scaling up and only apply steady soft blur once settled inactive;
                // combine with smooth entrance blur dissolve (enterBlurP: 1 -> 0) when lines appear one by one.
                val dist = if (lastActive >= 0) abs(idx - lastActive) else 1
                val restBucket = if (!isTargetActive && inViewport && Prefs.blur && lastActive >= 0 && focus < 0.25f) {
                    if (dist <= 1) 2 else 3
                } else 0
                val enterBucket = if (enterBlurP > 0.02f) (enterBlurP * 12f).roundToInt().coerceIn(0, 12) else 0
                val bucket = maxOf(restBucket, enterBucket)
                if (bucket != lastBlurBucket) {
                    lastBlurBucket = bucket
                    Api31Blur.applyBucket(this, bucket)
                }
            }

            private fun applyVisualState() {
                val sc = 0.81f + 0.19f * focus // +23.5% pickup emphasis at crisp 1.0x active scale
                scaleX = sc; scaleY = sc
                val dist = if (lastActive >= 0) abs(idx - lastActive) else 1
                val restAlpha = when {
                    lastActive < 0 -> 0.56f
                    idx < lastActive -> if (dist == 1) 0.30f else 0.22f
                    dist == 1 -> 0.48f
                    dist == 2 -> 0.38f
                    else -> 0.30f
                }
                alpha = (restAlpha + (1f - restAlpha) * focus) * enterA
                translationY = enterTy
                translationX = enterTx
                val activeCol = if (sch.dark) Color.WHITE else ColorMath.blend(sch.onSurface, Color.BLACK, 0.25f)
                setTextColor(ColorMath.blend(sch.onSurface, activeCol, focus))
                updateBlurBucket()
            }
        }
    }

    private fun loadRelated(dir: Int = 0) {
        sheetBody.removeAllViews()
        val id = Player.currentRelatedId
        if (id == null) {
            val emp = Rows.empty(main, Ic.EXPLORE, "関連コンテンツはありません", "")
            tintStageViewsToPlayerScheme(emp)
            sheetBody.addView(emp)
            return
        }
        sheetBody.addView(Rows.loading(main))
        if (SoundCloud.isTrack(id)) {
            App.bg({ SoundCloud.related(SoundCloud.trackId(id)) }) { r ->
                if (sheetTab != 2) return@bg
                sheetBody.removeAllViews()
                val songs = r.getOrNull().orEmpty()
                if (songs.isEmpty()) {
                    val emp = Rows.empty(main, Ic.EXPLORE, "関連トラックはありません", "")
                    tintStageViewsToPlayerScheme(emp)
                    sheetBody.addView(emp)
                } else {
                    songs.forEachIndexed { idx, sg ->
                        val row = Rows.song(main, sg, relHost, songs, idx)
                        tintStageViewsToPlayerScheme(row)
                        sheetBody.addView(row, lp(l = dp(8), r = dp(8)))
                    }
                    cascadeRevealStageRows(sheetBody, dir)
                }
            }
            return
        }
        App.bg({ YTM.related(id) }) { r ->
            if (sheetTab != 2) return@bg
            sheetBody.removeAllViews()
            val stageW = inlineStage.width.takeIf { it > 0 } ?: width
            r.getOrNull()?.forEach { sh ->
                val shView = Rows.shelf(main, sh, relHost, stageW)
                tintStageViewsToPlayerScheme(shView)
                sheetBody.addView(shView)
            }
            cascadeRevealStageRows(sheetBody, dir, maxStaggerItems = 5)
        }
    }

    private val relHost = object : app.soniva.ui.ItemHost {
        override fun open(item: app.soniva.model.Item, context: List<Song>?, index: Int) {
            if (item !is Song) { closeDrawer(); onCollapse() }
            host.open(item, context, index)
        }
        override fun more(item: app.soniva.model.Item) { host.more(item) }
    }

    /** Live bottom sheet on Now Playing for immediate DSEE & 10-band Equalizer adjustments while listening (settings expand ONLY when their toggle is ON). */
    private fun openAudioFxSheet() {
        val s = Theme.scheme
        val ev = AppTheme.isEverything()
        var eqMasterSw: app.soniva.ui.M3Switch? = null
        var presetChipTv: TextView? = null
        var syncEqToggle: ((Boolean) -> Unit)? = null

        fun refreshEqHeaderChip() {
            presetChipTv?.text = EqPresets.presetName(Prefs.eqPreset)
            presetChipTv?.visibility = if (Prefs.eqEnabled) View.VISIBLE else View.GONE
        }

        val body = main.vbox {
            // 1) DSEE Card — options collapse completely when toggle is OFF
            val dseeCard = main.vbox {
                bgd = shape(s.surfaceContainer, if (ev) 12f else Shape.L, if (ev) s.outlineVariant else 0, if (ev) 1f else 0f)
                setPadding(dp(14), dp(12), dp(14), dp(12))
                val modeBox = main.vbox {
                    addView(
                        app.soniva.ui.ConnectedGroup(
                            main,
                            listOf("ナチュラル" to null, "クリア" to null, "ダイナミック" to null),
                            Prefs.dseeMode
                        ) { idx ->
                            Prefs.dseeMode = idx
                            main.snackEffectApply("DSEE", Player.refreshAudioEffectsAndEstimateDelayMs())
                        },
                        lp(MATCH, WRAP, t = dp(10))
                    )
                }
                val modeWrap = app.soniva.ui.Collapsible(main, modeBox, initiallyExpanded = Prefs.dseeEnabled)
                addView(main.hbox(Gravity.CENTER_VERTICAL) {
                    addView(View(main).apply { bgd = IconDrawable(Ic.SPARKLE, s.primary) }, lp(dp(20), dp(20), r = dp(10)))
                    addView(main.vbox {
                        addView(main.text("DSEE（高音域補完）", Type.TitleSmall, s.onSurface))
                        addView(main.text("圧縮で失われた倍音と空気感をリアルタイム復元", Type.BodySmall, s.onSurfaceVariant, 1))
                    }, lp(0, WRAP, 1f, r = dp(8)))
                    val sw = app.soniva.ui.M3Switch(main).apply {
                        setInitial(Prefs.dseeEnabled)
                        onChange = { on ->
                            Prefs.dseeEnabled = on
                            modeWrap.setExpanded(on, animate = true)
                            main.snackEffectApply("DSEE", Player.refreshAudioEffectsAndEstimateDelayMs())
                        }
                    }
                    addView(sw)
                    setOnClickListener { sw.performClick() }
                })
                addView(modeWrap, lp(MATCH, if (Prefs.dseeEnabled) WRAP else 0))
            }
            addView(dseeCard, lp(MATCH, WRAP, b = dp(10)))

            // 2) 10-Band Equalizer Card — preset cards & custom curve appear ONLY when toggle switch is ON!
            val eqCard = main.vbox {
                bgd = shape(s.surfaceContainer, if (ev) 12f else Shape.L, if (ev) s.outlineVariant else 0, if (ev) 1f else 0f)
                setPadding(dp(12), dp(12), dp(12), dp(12))

                lateinit var eqBodyWrap: app.soniva.ui.Collapsible

                addView(main.hbox(Gravity.CENTER_VERTICAL) {
                    addView(View(main).apply { bgd = IconDrawable(Ic.EQUALIZER, s.primary) }, lp(dp(20), dp(20), r = dp(10)))
                    addView(main.text("イコライザー", Type.TitleSmall, s.onSurface))
                    val chip = main.text(EqPresets.presetName(Prefs.eqPreset), Type.LabelMedium, if (ev) s.onSurface else s.primary, 1) {
                        bgd = shape(
                            if (ev) s.surfaceContainerHigh else ColorMath.withAlpha(s.primaryContainer, 0.75f),
                            Shape.FULL,
                            if (ev) s.outlineVariant else 0,
                            if (ev) 1f else 0f
                        )
                        setPadding(dp(9), dp(3), dp(9), dp(3))
                        typeface = Fonts.weight(600)
                        visibility = if (Prefs.eqEnabled) View.VISIBLE else View.GONE
                    }
                    presetChipTv = chip
                    addView(chip, lp(WRAP, WRAP, l = dp(8)))
                    addView(View(main), lp(0, dp(1), 1f))
                    val sw = app.soniva.ui.M3Switch(main).apply {
                        setInitial(Prefs.eqEnabled)
                        onChange = { on ->
                            Prefs.eqEnabled = on
                            eqBodyWrap.setExpanded(on, animate = true)
                            syncEqToggle?.invoke(on)
                            refreshEqHeaderChip()
                            main.snackEffectApply("イコライザ", Player.refreshAudioEffectsAndEstimateDelayMs())
                        }
                    }
                    eqMasterSw = sw
                    addView(sw)
                    setOnClickListener { sw.performClick() }
                })

                val (eqSection, toggleHook) = SettingsScreen.buildEqualizerCardsSection(
                    ctx = main,
                    main = main,
                    land = isLand,
                    compact = true,
                    onEnsureMasterOn = {
                        if (!Prefs.eqEnabled) {
                            Prefs.eqEnabled = true
                            eqMasterSw?.checked = true
                            eqBodyWrap.setExpanded(true, animate = true)
                        }
                    },
                    onPresetOrStateChanged = { refreshEqHeaderChip() },
                )
                syncEqToggle = toggleHook
                eqBodyWrap = app.soniva.ui.Collapsible(main, eqSection, initiallyExpanded = Prefs.eqEnabled)
                addView(eqBodyWrap, lp(MATCH, if (Prefs.eqEnabled) WRAP else 0))
            }
            addView(eqCard, lp(MATCH, WRAP))
        }

        app.soniva.ui.M3Dialog(main).asBottomSheet()
            .title("DSEE・イコライザー")
            .view(body)
            .button("詳細設定") { d ->
                d.dismiss()
                onCollapse()
                main.push(SettingsScreen(main, SettingsCat.EQUALIZER))
            }
            .button("閉じる", true) { it.dismiss() }
            .show()
    }

    private fun updateBpmChipValue(bpmVal: Float?, animate: Boolean, posMsHint: Long = Player.position) {
        val newInt = if (bpmVal != null && bpmVal.isFinite() && bpmVal > 0f) bpmVal.roundToInt() else 0
        if (newInt <= 0 || bpmVal == null) {
            lastBpmFloat = 0f
            lastBpmChangeAtMs = 0L
            activeBpmWindowMs = BpmCounterMath.DEFAULT_ROLL_WINDOW_MS
            bpmChipText.resetBpm()
            bpmRollDimSpring.snapTo(0f)
            return
        }
        lastBpmFloat = bpmVal
        val newLabel = "$newInt BPM"
        val popupOpen = chipPopup.isMorphingChip(bpmChip)
        val newPopupMain = formatPopupBpmMain(bpmVal)
        val chipChanged = newInt != bpmChipText.currentTargetBpm
        val popupChanged = popupOpen && newPopupMain != chipPopup.currentMainText
        if (!chipChanged && !popupChanged) {
            if (bpmChipText.text.toString() != newLabel) bpmChipText.text = newLabel
            return
        }
        val nowMs = SystemClock.uptimeMillis()
        val measuredGap = if (lastBpmChangeAtMs > 0L) (nowMs - lastBpmChangeAtMs).coerceAtLeast(1L) else Long.MAX_VALUE
        lastBpmChangeAtMs = nowMs
        if (animate && bpmChipText.currentTargetBpm > 0) {
            val nextTimelineMs = Player.currentBpm?.msUntilNextChange(posMsHint)
            val winMs = BpmCounterMath.predictiveWindowMs(nextTimelineMs, measuredGap)
            activeBpmWindowMs = winMs
            val dimPeak = BpmCounterMath.predictiveDimPeak(winMs)
            bpmRollDimSpring.animateTo(dimPeak, BpmCounterMath.predictiveDimInSpec(winMs))
            if (chipChanged) {
                bpmChipText.rollTo(newInt, newLabel, winMs)
            } else {
                // Sub-integer tenth change while popup is open: release dim smoothly after popup settles
                App.main.postDelayed({
                    if (!bpmChipText.isRolling && bpmRollDimSpring.target > 0.01f) {
                        bpmRollDimSpring.animateTo(0f, BpmCounterMath.predictiveDimOutSpec(winMs))
                    }
                }, (winMs * 72L) / 100L)
            }
            if (popupOpen) {
                chipPopup.updateSharedMainLive(newPopupMain, bpmVal, animate = true, windowMs = winMs)
            }
        } else {
            activeBpmWindowMs = BpmCounterMath.DEFAULT_ROLL_WINDOW_MS
            bpmChipText.setImmediate(newInt, newLabel)
            bpmRollDimSpring.snapTo(0f)
            if (popupOpen) {
                chipPopup.updateSharedMainLive(newPopupMain, bpmVal, animate = false)
            }
        }
    }

    /** Pill container for the BPM chip: clips rolling counter digits to the capsule outline WITHOUT darkening the pill itself. */
    private inner class BpmChipView : LinearLayout(main) {
        private val pillRect = RectF()
        private val clipPath = Path()

        init {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        override fun dispatchDraw(canvas: Canvas) {
            val needClip = App.sdk >= 18 && bpmChipText.isRolling && width > 2 && height > 2
            val save = if (needClip) canvas.save() else -1
            if (needClip) {
                pillRect.set(0f, 0f, width.toFloat(), height.toFloat())
                val r = height * 0.5f
                clipPath.reset()
                clipPath.addRoundRect(pillRect, r, r, Path.Direction.CW)
                try { canvas.clipPath(clipPath) } catch (_: Throwable) { }
            }
            super.dispatchDraw(canvas)
            if (save >= 0) canvas.restoreToCount(save)
        }
    }

    /**
     * Predictive, velocity-continuous mechanical odometer TextView for BPM transitions ("158 BPM" -> "180 BPM"):
     * - Automatically shortens settle duration when consecutive BPM updates arrive rapidly.
     * - Preserves continuous BPM position and velocity on mid-roll overlap (zero snapTo(0) reset or stutter).
     * - Dims ONLY the text while rolling.
     */
    private inner class RollingBpmTextView : TextView(main) {
        var currentTargetBpm: Int = 0
            private set
        var isRolling: Boolean = false
            private set
        private var lastDrawnDigits: Int = 0
        private val charBuf = CharArray(1)

        private val liveBpmSpring = Spring(0f, SpringSpec(120f, 0.96f)) { v ->
            val rem = abs(v - currentTargetBpm.toFloat())
            if (rem <= 0.48f && bpmRollDimSpring.target > 0.05f) {
                bpmRollDimSpring.animateTo(0f, BpmCounterMath.predictiveDimOutSpec(activeBpmWindowMs))
            }
            val curDigits = when {
                v >= 999.001f -> 4
                v >= 99.001f -> 3
                v >= 9.001f -> 2
                else -> 1
            }
            val inWidthCross = (v in 98.8f..100.2f) || (v in 8.8f..10.2f) || curDigits != lastDrawnDigits
            lastDrawnDigits = curDigits
            if (inWidthCross) {
                requestLayout()
                applyMorphLayout()
            } else {
                invalidate()
            }
            if (chipPopup.isMorphingChip(bpmChip)) chipPopup.onBpmRollFrame()
        }.apply { threshold = 0.002f }

        val liveBpmValue: Float get() = liveBpmSpring.value
        val liveBpmVelocity: Float get() = liveBpmSpring.velocity

        init {
            type(Type.LabelMedium, Color.WHITE)
            typeface = Fonts.weight(600, solid = false)
            gravity = Gravity.CENTER_VERTICAL
            setSingleLine()
            ellipsize = TextUtils.TruncateAt.END
            includeFontPadding = false
            minHeight = dp(20)
            if (Build.VERSION.SDK_INT >= 21) fontFeatureSettings = "tnum"
        }

        override fun setTypeface(tf: android.graphics.Typeface?) {
            super.setTypeface(tf)
            if (Build.VERSION.SDK_INT >= 21) fontFeatureSettings = "tnum"
        }

        fun resetBpm() {
            liveBpmSpring.cancel()
            isRolling = false
            currentTargetBpm = 0
            lastDrawnDigits = 0
            text = ""
        }

        fun setImmediate(bpmInt: Int, label: String) {
            isRolling = false
            currentTargetBpm = bpmInt
            lastDrawnDigits = bpmInt.toString().length
            liveBpmSpring.snapTo(bpmInt.toFloat())
            text = label
            invalidate()
        }

        fun rollTo(newBpm: Int, label: String, windowMs: Long) {
            if (currentTargetBpm <= 0 || liveBpmSpring.value <= 0f) {
                setImmediate(newBpm, label)
                bpmRollDimSpring.animateTo(0f, Motion.spatialDefault)
                return
            }
            val prevLen = currentTargetBpm.toString().length
            currentTargetBpm = newBpm
            isRolling = true
            text = label
            if (newBpm.toString().length != prevLen) {
                requestLayout()
            }
            // Velocity-continuous predictive retarget: NEVER reset liveBpmSpring with snapTo()!
            liveBpmSpring.animateTo(newBpm.toFloat(), BpmCounterMath.predictiveRollSpec(windowMs)) {
                isRolling = false
                if (bpmRollDimSpring.target > 0.01f) {
                    bpmRollDimSpring.animateTo(0f, BpmCounterMath.predictiveDimOutSpec(activeBpmWindowMs))
                }
                requestLayout()
                applyMorphLayout()
                invalidate()
            }
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            if (isRolling && liveBpmSpring.value > 0f && currentTargetBpm > 0) {
                val cols = BpmCounterMath.sampleOdometerColumns(liveBpmSpring.value, showTenths = false)
                val numW = BpmCounterMath.measureOdometerWidth(paint, cols, charBuf)
                val sufW = paint.measureText(" BPM")
                val curW = (numW + sufW + paddingLeft + paddingRight + 0.5f).toInt().coerceAtLeast(1)
                setMeasuredDimension(View.resolveSize(curW, widthMeasureSpec), measuredHeight)
            }
        }

        override fun onDraw(canvas: Canvas) {
            if (!isRolling && !liveBpmSpring.isRunning && bpmRollDimP <= 0.003f) {
                super.onDraw(canvas)
                return
            }
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 1f || h <= 1f || currentTargetBpm <= 0) {
                super.onDraw(canvas)
                return
            }
            val fm = paint.fontMetrics
            val bl = baseline
            val baseY = if (bl > 0) bl.toFloat() else (h * 0.5f - (fm.ascent + fm.descent) * 0.5f)
            val origColor = currentTextColor
            val dimmedCol = BpmCounterMath.dimTextColor(origColor, sch.dark, bpmRollDimP)
            paint.color = dimmedCol

            if ((!isRolling && !liveBpmSpring.isRunning) || liveBpmSpring.value <= 0f) {
                canvas.drawText(text.toString(), paddingLeft.toFloat(), baseY, paint)
                paint.color = origColor
                return
            }

            val glyphH = (fm.descent - fm.ascent).coerceAtLeast(dpf(10f))
            val rowStep = (glyphH * 0.88f).coerceAtLeast(dpf(11f))
            val glyphCenterOffset = (fm.ascent + fm.descent) * 0.5f
            val cols = BpmCounterMath.sampleOdometerColumns(liveBpmSpring.value, showTenths = false)

            val save = canvas.save()
            canvas.clipRect(0f, 0f, w, h)
            val drawnW = BpmCounterMath.drawContinuousOdometer(
                canvas = canvas,
                paint = paint,
                cols = cols,
                speedUnitsPerSec = liveBpmSpring.velocity,
                leftX = paddingLeft.toFloat(),
                baseY = baseY,
                rowStep = rowStep,
                glyphCenterOffset = glyphCenterOffset,
                charBuf = charBuf,
            )
            canvas.drawText(" BPM", paddingLeft + drawnW, baseY, paint)
            canvas.restoreToCount(save)
            paint.color = origColor
        }
    }
}

@TargetApi(19)
private object Api19ScrimPathOp {
    fun subtractRoundRect(
        fullW: Float,
        fullH: Float,
        cutout: RectF,
        rad: Float,
        fullPath: Path,
        cutPath: Path,
        outPath: Path,
    ): Boolean = try {
        fullPath.reset()
        fullPath.addRect(0f, 0f, fullW, fullH, Path.Direction.CW)
        cutPath.reset()
        cutPath.addRoundRect(cutout, rad, rad, Path.Direction.CW)
        outPath.op(fullPath, cutPath, Path.Op.DIFFERENCE)
    } catch (_: Throwable) { false }

    fun subtractRoundRectObj(
        outer: RectF,
        outerRad: Float,
        inner: RectF,
        innerRad: Float,
        outerPath: Path,
        innerPath: Path,
        outPath: Path,
    ): Boolean = try {
        outerPath.reset()
        outerPath.addRoundRect(outer, outerRad, outerRad, Path.Direction.CW)
        innerPath.reset()
        innerPath.addRoundRect(inner, innerRad, innerRad, Path.Direction.CW)
        outPath.op(outerPath, innerPath, Path.Op.DIFFERENCE)
    } catch (_: Throwable) { false }
}

@TargetApi(31)
private object Api31Blur {
    // 16-bucket static RenderEffect cache (1..6 = 0.36..2.16dp steady depth; 7..16 = 2.6..9.5dp smooth entrance dissolve)
    private val buckets = arrayOfNulls<RenderEffect>(17)
    private var lastDensity = -1f

    fun applyBucket(v: View, bucket: Int) {
        val b = bucket.coerceIn(0, 16)
        if (b == 0) {
            v.setRenderEffect(null)
            return
        }
        val d = Theme.density.coerceAtLeast(0.5f)
        if (abs(d - lastDensity) > 0.01f) {
            lastDensity = d
            buckets.fill(null)
        }
        var eff = buckets[b]
        if (eff == null) {
            val rDp = if (b <= 6) b * 0.36f else (2.16f + (b - 6) * 0.74f)
            val rPx = rDp * d
            eff = RenderEffect.createBlurEffect(rPx, rPx, Shader.TileMode.CLAMP)
            buckets[b] = eff
        }
        v.setRenderEffect(eff)
    }
}

/** Pure-Kotlin audio output device classifier + API 14-37 detector & multi-device list. */
object AudioRoute {
    data class OutputDevice(val icon: String, val label: String)
    data class OutputOption(
        val deviceId: Int,
        val icon: String,
        val label: String,
        val sub: String,
        val isSystemDefault: Boolean = false,
        val selectable: Boolean = true,
        val lockReason: String? = null,
        val rawType: Int = 0,
    )

    const val WIRED_SPEAKER_LOCK_REASON = "有線イヤホン接続中は切り替え不可"
    const val HAL_ROUTE_LOCK_REASON = "Android の制限により切り替え不可"
    const val LEGACY_OS_LOCK_REASON = "システム設定から切り替え"

    private val SPEAKER_NAME_RE = Regex("speaker|スピーカー|jbl|soundlink|flip|charge|boom|nest|echo|homepod|soundbar|srs-|soundcore", RegexOption.IGNORE_CASE)

    /** Pure classification helper (unit-tested on JVM without Android framework). */
    fun pickBest(devices: List<Pair<Int, String?>>, phoneModel: String? = null): OutputDevice {
        val all = classifyAll(devices.mapIndexed { idx, (t, n) -> Triple(idx + 1, t, n) }, phoneModel)
        val top = all.firstOrNull() ?: return OutputDevice(Ic.PHONE, "本体スピーカー")
        return OutputDevice(top.icon, top.label)
    }

    /** Resolves which option in [outputs] is currently active, honoring real hardware routing & ignoring locked/unselectable overrides. */
    fun resolveActiveOption(
        outputs: List<OutputOption>,
        preferredId: Int? = null,
        actualRoutedId: Int = 0,
    ): OutputOption? {
        if (outputs.isEmpty()) return null
        if (actualRoutedId > 0) {
            outputs.firstOrNull { it.deviceId == actualRoutedId }?.let { return it }
        }
        if (preferredId != null) {
            outputs.firstOrNull { it.deviceId == preferredId && it.selectable }?.let { return it }
        }
        return outputs.firstOrNull { it.selectable } ?: outputs.first()
    }

    /** Enumerates & deduplicates output devices sorted by priority, marking OS/hardware-restricted routes as unselectable (grayed out). */
    fun classifyAll(
        raw: List<Triple<Int, Int, String?>>,
        phoneModel: String? = null,
        canAppSwitch: Boolean = true,
        blockedIds: Set<Int> = emptySet(),
    ): List<OutputOption> {
        fun cleanName(sRaw: String?, fallback: String): String {
            val s = sRaw?.trim().orEmpty()
            return if (s.isEmpty() || (phoneModel != null && s.equals(phoneModel, ignoreCase = true))) fallback else s
        }
        // Physical 3.5mm wired headset/headphones (types 3, 4) share the primary codec HAL with built-in speaker (type 2):
        // Android AudioPolicyManager blocks routing USAGE_MEDIA to built-in speaker while 3.5mm wired earphones are inserted.
        val has35mmWired = raw.any { it.second == 3 || it.second == 4 }
        val bt = ArrayList<OutputOption>()
        val wired = ArrayList<OutputOption>()
        val home = ArrayList<OutputOption>()
        var speaker: OutputOption? = null
        val seen = HashSet<String>()

        for ((id, type, rawName) in raw) {
            val halBlocked = id > 0 && id in blockedIds
            when (type) {
                8, 26, 27, 23 -> {
                    val n = rawName?.trim().orEmpty()
                    val isSpk = type == 27 || (n.isNotEmpty() && SPEAKER_NAME_RE.containsMatchIn(n))
                    val label = if (isSpk) n.ifEmpty { "Bluetooth スピーカー" } else n.ifEmpty { "Bluetooth イヤホン" }
                    if (seen.add("bt:$label")) {
                        bt.add(
                            OutputOption(
                                deviceId = id,
                                icon = if (isSpk) Ic.SPEAKER else Ic.HEADPHONES,
                                label = label,
                                sub = if (isSpk) "Bluetooth スピーカー" else "Bluetooth オーディオ",
                                selectable = canAppSwitch && !halBlocked,
                                lockReason = when {
                                    !canAppSwitch -> LEGACY_OS_LOCK_REASON
                                    halBlocked -> HAL_ROUTE_LOCK_REASON
                                    else -> null
                                },
                                rawType = type,
                            )
                        )
                    }
                }
                3, 4, 22, 11 -> {
                    val label = cleanName(rawName, "有線イヤホン")
                    if (seen.add("w:$label")) {
                        wired.add(
                            OutputOption(
                                deviceId = id,
                                icon = Ic.HEADPHONES,
                                label = label,
                                sub = if (type == 22 || type == 11) "USB オーディオ" else "有線ヘッドホン",
                                selectable = canAppSwitch && !halBlocked,
                                lockReason = when {
                                    !canAppSwitch -> LEGACY_OS_LOCK_REASON
                                    halBlocked -> HAL_ROUTE_LOCK_REASON
                                    else -> null
                                },
                                rawType = type,
                            )
                        )
                    }
                }
                9, 10, 29, 5, 6, 13, 19, 25 -> {
                    val label = cleanName(rawName, "ホームデバイス")
                    if (seen.add("h:$label")) {
                        home.add(
                            OutputOption(
                                deviceId = id,
                                icon = Ic.HOME_SPEAKER,
                                label = label,
                                sub = "外部スピーカー / HDMI",
                                selectable = canAppSwitch && !halBlocked,
                                lockReason = when {
                                    !canAppSwitch -> LEGACY_OS_LOCK_REASON
                                    halBlocked -> HAL_ROUTE_LOCK_REASON
                                    else -> null
                                },
                                rawType = type,
                            )
                        )
                    }
                }
                2 -> {
                    if (speaker == null) {
                        val spkLocked = has35mmWired || halBlocked || !canAppSwitch
                        val reason = when {
                            has35mmWired -> WIRED_SPEAKER_LOCK_REASON
                            halBlocked -> HAL_ROUTE_LOCK_REASON
                            !canAppSwitch -> LEGACY_OS_LOCK_REASON
                            else -> null
                        }
                        speaker = OutputOption(
                            deviceId = id,
                            icon = Ic.PHONE,
                            label = "本体スピーカー",
                            sub = "この端末のスピーカー",
                            selectable = !spkLocked,
                            lockReason = reason,
                            rawType = type,
                        )
                    }
                }
            }
        }
        val out = ArrayList<OutputOption>()
        out.addAll(bt); out.addAll(wired); out.addAll(home)
        val fallbackSpkLocked = has35mmWired || !canAppSwitch
        out.add(
            speaker ?: OutputOption(
                deviceId = 0,
                icon = Ic.PHONE,
                label = "本体スピーカー",
                sub = "この端末のスピーカー",
                selectable = !fallbackSpkLocked,
                lockReason = if (has35mmWired) WIRED_SPEAKER_LOCK_REASON else if (!canAppSwitch) LEGACY_OS_LOCK_REASON else null,
                rawType = 2,
            )
        )
        if (out.isNotEmpty()) {
            out[0] = out[0].copy(isSystemDefault = true, selectable = true, lockReason = null)
        }
        return out
    }

    @Suppress("DEPRECATION")
    fun listOutputs(ctx: Context, blockedIds: Set<Int> = emptySet()): List<OutputOption> = try {
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        if (Build.VERSION.SDK_INT >= 23) {
            Api23AudioRoute.list(am, blockedIds)
        } else {
            val out = ArrayList<OutputOption>()
            val wiredOn = am.isWiredHeadsetOn
            if (am.isBluetoothA2dpOn) out.add(OutputOption(0, Ic.HEADPHONES, "Bluetooth オーディオ", "接続中", selectable = false, lockReason = LEGACY_OS_LOCK_REASON, rawType = 8))
            if (wiredOn) out.add(OutputOption(0, Ic.HEADPHONES, "有線イヤホン", "接続中", selectable = false, lockReason = LEGACY_OS_LOCK_REASON, rawType = 4))
            out.add(
                OutputOption(
                    0, Ic.PHONE, "本体スピーカー", "この端末のスピーカー",
                    selectable = false,
                    lockReason = if (wiredOn) WIRED_SPEAKER_LOCK_REASON else LEGACY_OS_LOCK_REASON,
                    rawType = 2,
                )
            )
            out[0] = out[0].copy(isSystemDefault = true, selectable = true, lockReason = null)
            out
        }
    } catch (_: Throwable) {
        listOf(OutputOption(0, Ic.PHONE, "本体スピーカー", "この端末のスピーカー", isSystemDefault = true, rawType = 2))
    }

    fun current(
        ctx: Context,
        preferredId: Int? = null,
        actualRoutedId: Int = 0,
        blockedIds: Set<Int> = emptySet(),
    ): OutputDevice {
        val all = listOutputs(ctx, blockedIds)
        val picked = resolveActiveOption(all, preferredId, actualRoutedId)
        return if (picked != null) OutputDevice(picked.icon, picked.label) else OutputDevice(Ic.PHONE, "本体スピーカー")
    }

    /** Formats active + connected output device summary for "Sonivaについて" -> "再生デバイス" (pure JVM-testable). */
    fun formatConnectedSummary(options: List<OutputOption>, active: OutputOption?): String {
        if (options.isEmpty()) return active?.label ?: "本体スピーカー"
        val cur = active ?: options.first()
        val externals = options.filter { it.rawType != 2 }.map { it.label }.distinct()
        if (externals.isEmpty()) return cur.label
        val others = externals.filter { it != cur.label }
        return if (others.isEmpty()) cur.label else "${cur.label}（接続中: ${others.joinToString("・")}）"
    }

    fun connectedSummary(
        ctx: Context,
        preferredId: Int? = null,
        actualRoutedId: Int = 0,
        blockedIds: Set<Int> = emptySet(),
    ): String {
        val all = listOutputs(ctx, blockedIds)
        val picked = resolveActiveOption(all, preferredId, actualRoutedId)
        return formatConnectedSummary(all, picked)
    }
}

@TargetApi(23)
private object Api23AudioRoute {
    fun list(am: AudioManager, blockedIds: Set<Int>): List<AudioRoute.OutputOption> {
        val devs = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).map { Triple(it.id, it.type, it.productName?.toString()) }
        return AudioRoute.classifyAll(devs, Build.MODEL, canAppSwitch = true, blockedIds = blockedIds)
    }

    fun register(am: AudioManager, onChanged: () -> Unit): AudioDeviceCallback {
        val cb = object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) = onChanged()
            override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) = onChanged()
        }
        try { am.registerAudioDeviceCallback(cb, App.main) } catch (_: Throwable) { }
        return cb
    }

    fun unregister(am: AudioManager, cb: Any?) {
        try { (cb as? AudioDeviceCallback)?.let { am.unregisterAudioDeviceCallback(it) } } catch (_: Throwable) { }
    }
}
