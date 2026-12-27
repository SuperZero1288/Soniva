package app.soniva.player

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.os.SystemClock
import android.view.View
import app.soniva.PlayerTheme
import app.soniva.Prefs
import app.soniva.SpectrumLayout
import app.soniva.SpectrumParams
import app.soniva.ui.ColorMath
import app.soniva.ui.Scheme
import app.soniva.ui.Ticker
import app.soniva.ui.dpf
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Shared 60fps zero-allocation Wide-Backdrop Upward Vertical Bars renderer.
 * Draws refined atmospheric upward bars rising from the bottom edge with a soft tip-to-mist vertical gradient
 * so controls and buttons above remain crisp and legible across all themes.
 */
object AudioSpectrumRenderer {
    /**
     * Draws bottom-anchored upward vertical bars sitting flush on [bottom] (flat bottom edge, rounded top caps),
     * with user-configurable density, spacing, height, opacity, and optional 3-tap shutter motion-blur trails.
     */
    fun drawUpwardBars(
        canvas: Canvas,
        bands: FloatArray,
        barCount: Int,
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        scheme: Scheme,
        artTheme: Int,
        ctrlTheme: Int,
        alphaScale: Float,
        unitPx: Float,
        paint: Paint,
        tmpRect: RectF,
        gapPct: Int = Prefs.spectrumGap,
        heightPct: Int = Prefs.spectrumHeight,
        opacityPct: Int = Prefs.spectrumOpacity,
        motionBlur: Boolean = Prefs.spectrumMotionBlur,
        trail1: FloatArray? = null,
        trail2: FloatArray? = null,
        trail3: FloatArray? = null,
        expandReveal: Float = 1f,
    ) {
        val w = right - left
        val h = bottom - top
        val rev = expandReveal.coerceIn(0f, 1f)
        val a = (alphaScale.coerceIn(0f, 1f) * SpectrumParams.opacityScale(opacityPct)).coerceIn(0f, 1f)
        val n = barCount.coerceIn(4, bands.size)
        if (w <= 4f || h <= 4f || a <= 0.005f || rev <= 0.005f) return

        val isEv = artTheme == PlayerTheme.EVERYTHING || ctrlTheme == PlayerTheme.EVERYTHING
        val isLean = ctrlTheme == PlayerTheme.LEAN
        val isSolid = ctrlTheme == PlayerTheme.SOLID
        val fgInk = if (scheme.dark) Color.WHITE else scheme.onSurface

        val baseCol = when {
            isEv -> fgInk
            isLean -> fgInk
            isSolid -> ColorMath.blend(fgInk, scheme.primary, 0.36f)
            else -> scheme.primary
        }
        val tipCol = when {
            isEv -> ColorMath.blend(fgInk, Scheme.NOTHING_RED, 0.35f)
            isLean -> fgInk
            else -> ColorMath.blend(baseCol, Color.WHITE, if (scheme.dark) 0.24f else 0.08f)
        }

        val pitch = w / n.toFloat()
        val widthRatio = SpectrumParams.barWidthRatio(gapPct)
        val barW = (pitch * widthRatio).coerceAtLeast(1.0f * unitPx)
        val capR = if (isLean) 0f else if (isEv) (barW * 0.22f) else (barW * 0.5f)
        val minBarH = (2.5f * unitPx).coerceAtMost(h * 0.08f)
        val effH = (h * SpectrumParams.heightScale(heightPct)).coerceIn(minBarH * 2f, h)
        val gradTop = bottom - effH

        // Clip cleanly to [left, top, right, bottom] so extending each bar by +capR at the bottom yields
        // perfectly flat bottom-anchored feet with smoothly rounded top caps (zero per-bar Path allocations).
        val clipSave = canvas.save()
        canvas.clipRect(left, top, right, bottom)
        paint.style = Paint.Style.FILL
        paint.alpha = 255

        // 1) Optional 3-stage vertical shutter motion-blur echoes behind the live bars
        if (motionBlur && trail1 != null && trail2 != null && trail3 != null) {
            fun drawEchoLayer(echo: FloatArray, echoAlpha: Float, widthExpand: Float) {
                val ew = barW * widthExpand
                val eCap = if (isLean) 0f else (capR * widthExpand)
                paint.alpha = 255
                paint.shader = LinearGradient(
                    left, gradTop, left, bottom,
                    intArrayOf(
                        ColorMath.withAlpha(tipCol, 0.72f * a * echoAlpha),
                        ColorMath.withAlpha(baseCol, 0.42f * a * echoAlpha),
                        ColorMath.withAlpha(baseCol, 0.14f * a * echoAlpha),
                    ),
                    floatArrayOf(0f, 0.50f, 1f),
                    Shader.TileMode.CLAMP,
                )
                for (i in 0 until n) {
                    val bRev = SpectrumMath.barRevealScale(i, n, rev)
                    if (bRev <= 0.005f) continue
                    val liveV = bands[i].coerceIn(0f, 1f)
                    val echoV = echo[i].coerceIn(0f, 1f)
                    val peakV = maxOf(liveV, echoV)
                    val t = (i + 0.5f) / n.toFloat()
                    val edgeSoft = (minOf(t / 0.04f, (1f - t) / 0.04f)).coerceIn(0.45f, 1f)
                    val fullBh = (minBarH + peakV * (effH - minBarH) * edgeSoft).coerceIn(minBarH, effH)
                    val bh = fullBh * bRev
                    val cx = left + t * w
                    tmpRect.set(cx - ew * 0.5f, bottom - bh, cx + ew * 0.5f, bottom + eCap)
                    if (eCap > 0.4f) canvas.drawRoundRect(tmpRect, eCap, eCap, paint)
                    else canvas.drawRect(tmpRect, paint)
                }
            }
            drawEchoLayer(trail3, echoAlpha = 0.22f, widthExpand = 1.18f)
            drawEchoLayer(trail2, echoAlpha = 0.34f, widthExpand = 1.10f)
            drawEchoLayer(trail1, echoAlpha = 0.48f, widthExpand = 1.04f)
        }

        // 2) Crisp bottom-anchored primary bars (grounded strongly at the bottom edge with luminous top tips)
        paint.alpha = 255
        paint.shader = LinearGradient(
            left, gradTop, left, bottom,
            intArrayOf(
                ColorMath.withAlpha(tipCol, 0.94f * a),
                ColorMath.withAlpha(baseCol, 0.78f * a),
                ColorMath.withAlpha(baseCol, 0.88f * a),
            ),
            floatArrayOf(0f, 0.52f, 1f),
            Shader.TileMode.CLAMP,
        )

        for (i in 0 until n) {
            val bRev = SpectrumMath.barRevealScale(i, n, rev)
            if (bRev <= 0.005f) continue
            val v = bands[i].coerceIn(0f, 1f)
            val t = (i + 0.5f) / n.toFloat()
            val edgeSoft = (minOf(t / 0.04f, (1f - t) / 0.04f)).coerceIn(0.45f, 1f)
            val fullBh = (minBarH + v * (effH - minBarH) * edgeSoft).coerceIn(minBarH, effH)
            val bh = fullBh * bRev
            val cx = left + t * w
            val hl = cx - barW * 0.5f
            val hr = cx + barW * 0.5f
            tmpRect.set(hl, bottom - bh, hr, bottom + capR)
            if (capR > 0.4f) canvas.drawRoundRect(tmpRect, capR, capR, paint)
            else canvas.drawRect(tmpRect, paint)
        }
        paint.shader = null
        canvas.restoreToCount(clipSave)
    }
}

/**
 * Live 60fps Wide-Backdrop Upward-Bars Audio Spectrum view placed behind Now Playing.
 * Completely stops its frame ticker and releases [SpectrumTap] capture whenever hidden, collapsed, or disabled.
 */
class AudioSpectrumView(ctx: Context) : View(ctx) {
    private val pcmWin = FloatArray(SpectrumMath.FFT_SIZE)
    private val fftRe = FloatArray(SpectrumMath.FFT_SIZE)
    private val fftIm = FloatArray(SpectrumMath.FFT_SIZE)
    private val logBands = FloatArray(SpectrumMath.MAX_BANDS)
    private val arranged = FloatArray(SpectrumMath.MAX_BANDS)
    private val smoothed = FloatArray(SpectrumMath.MAX_BANDS)
    private val smoothScratch = FloatArray(SpectrumMath.MAX_BANDS)
    private val trail1 = FloatArray(SpectrumMath.MAX_BANDS)
    private val trail2 = FloatArray(SpectrumMath.MAX_BANDS)
    private val trail3 = FloatArray(SpectrumMath.MAX_BANDS)
    private val agcPeak = floatArrayOf(0.14f)

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val tmpRect = RectF()

    private var activeScheme: Scheme = app.soniva.ui.Theme.buildActivePlayerScheme(ctx)
    private var activeAlpha: Float = 1f
    private var activeReveal: Float = 1f
    private var activeCount: Int = Prefs.spectrumDensity
    private var simTimeSec = 0f
    private var tickerOn = false
    private var registeredTap = false

    private val tick: (Float) -> Boolean = { dt ->
        if (!shouldRun()) {
            stopLoop()
            false
        } else {
            stepSpectrum(dt)
            invalidate()
            true
        }
    }

    private fun desiredBarCount(canvasW: Int = width): Int {
        val dm = resources.displayMetrics
        val refPortraitW = minOf(dm.widthPixels, dm.heightPixels).toFloat().coerceAtLeast(1f)
        val effW = if (canvasW > 0) canvasW.toFloat() else refPortraitW
        return SpectrumParams.effectiveBarCount(effW, refPortraitW, Prefs.spectrumDensity)
    }

    private fun syncActiveCount(canvasW: Int = width) {
        val wantCount = desiredBarCount(canvasW)
        if (wantCount == activeCount) return
        val oldCount = activeCount
        activeCount = wantCount
        if (oldCount in 1..SpectrumMath.MAX_BANDS) {
            SpectrumParams.resampleBands(smoothed, oldCount, smoothed, wantCount, smoothScratch)
            SpectrumParams.resampleBands(trail1, oldCount, trail1, wantCount, smoothScratch)
            SpectrumParams.resampleBands(trail2, oldCount, trail2, wantCount, smoothScratch)
            SpectrumParams.resampleBands(trail3, oldCount, trail3, wantCount, smoothScratch)
        } else {
            for (i in smoothed.indices) {
                smoothed[i] = 0f; trail1[i] = 0f; trail2[i] = 0f; trail3[i] = 0f
            }
        }
    }

    fun setStyleParams(scheme: Scheme, visAlpha: Float, expandReveal: Float = visAlpha) {
        activeScheme = scheme
        activeAlpha = visAlpha.coerceIn(0f, 1f)
        activeReveal = expandReveal.coerceIn(0f, 1f)
        syncActiveCount()
        syncLoop()
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w > 0 && w != oldw) syncActiveCount(w)
    }

    fun syncLoop() {
        val want = shouldRun()
        if (want && !tickerOn) {
            tickerOn = true
            if (!registeredTap) { registeredTap = true; SpectrumTap.activeReaders++ }
            Ticker.add(tick)
        } else if (!want && tickerOn) {
            stopLoop()
        }
    }

    private fun shouldRun(): Boolean =
        windowToken != null && isShown && visibility == VISIBLE && Prefs.spectrumEnabled && activeAlpha > 0.01f

    private fun stopLoop() {
        tickerOn = false
        Ticker.remove(tick)
        if (registeredTap) {
            registeredTap = false
            SpectrumTap.activeReaders = (SpectrumTap.activeReaders - 1).coerceAtLeast(0)
        }
    }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); syncLoop() }
    override fun onDetachedFromWindow() { stopLoop(); super.onDetachedFromWindow() }
    override fun onVisibilityChanged(changedView: View, visibility: Int) { super.onVisibilityChanged(changedView, visibility); syncLoop() }

    private fun stepSpectrum(dtSec: Float) {
        syncActiveCount()
        val count = activeCount
        simTimeSec += dtSec.coerceIn(0.001f, 0.1f)
        if (Player.isPlaying) {
            val sr = SpectrumTap.readSpeakerWindow(pcmWin, SpectrumMath.FFT_SIZE)
            if (sr > 0) {
                SpectrumMath.fftLogBands(pcmWin, sr, fftRe, fftIm, logBands, count, agcPeak)
            } else {
                val wf = Player.currentWaveform
                val posEnergy = if (wf != null && wf.isNotEmpty() && Player.duration > 0L) {
                    val idx = ((Player.position.toFloat() / Player.duration.toFloat()).coerceIn(0f, 1f) * (wf.size - 1)).roundToInt()
                    wf[idx].coerceIn(0.22f, 1f)
                } else 0.72f
                SpectrumMath.syntheticLogBands(simTimeSec, posEnergy, logBands, count)
            }
            SpectrumMath.arrangeLayout(logBands, Prefs.spectrumLayout, arranged, count)
        } else {
            for (i in 0 until count) arranged[i] = 0f
        }
        SpectrumMath.smoothStep(smoothed, arranged, dtSec, Prefs.spectrumSmoothPct, count, smoothScratch)
        if (Prefs.spectrumMotionBlur) {
            SpectrumMath.stepMotionTrails(smoothed, trail1, trail2, trail3, dtSec, count)
        }
    }

    override fun onDraw(canvas: Canvas) {
        if (width <= 0 || height <= 0 || !Prefs.spectrumEnabled || activeAlpha <= 0.01f) return
        AudioSpectrumRenderer.drawUpwardBars(
            canvas = canvas,
            bands = smoothed,
            barCount = activeCount,
            left = 0f,
            top = 0f,
            right = width.toFloat(),
            bottom = height.toFloat(),
            scheme = activeScheme,
            artTheme = Prefs.playerArtTheme,
            ctrlTheme = Prefs.playerCtrlTheme,
            alphaScale = activeAlpha,
            unitPx = dpf(1f),
            paint = paint,
            tmpRect = tmpRect,
            gapPct = Prefs.spectrumGap,
            heightPct = Prefs.spectrumHeight,
            opacityPct = Prefs.spectrumOpacity,
            motionBlur = Prefs.spectrumMotionBlur,
            trail1 = trail1,
            trail2 = trail2,
            trail3 = trail3,
            expandReveal = activeReveal,
        )
    }
}