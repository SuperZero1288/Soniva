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
 * Lock-free speaker-synchronized mono PCM ring buffer fed directly from [PcmDseeDeck] (zero RECORD_AUDIO permission,
 * zero allocations, zero CPU cost whenever [Prefs.spectrumEnabled] is false or Now Playing is hidden).
 */
object SpectrumTap {
    private const val RING_SIZE = 16384
    private const val RING_MASK = RING_SIZE - 1

    private val ring = FloatArray(RING_SIZE)
    @Volatile private var writePos: Long = 0L
    @Volatile private var sampleRateHz: Int = 44100
    @Volatile private var queuedFrames: Long = 0L
    @Volatile private var lastPushUptimeMs: Long = 0L
    private val writeLock = Any()
    @Volatile var activeReaders: Int = 0

    fun shouldCapture(): Boolean = activeReaders > 0 && Prefs.spectrumEnabled

    /** Pushes post-DSP interleaved float PCM from the playback thread into the circular buffer. */
    fun pushInterleaved(buf: FloatArray, sampleCount: Int, channels: Int, sampleRate: Int, queuedOutFrames: Long) {
        if (!shouldCapture() || sampleCount <= 0) return
        val ch = channels.coerceAtLeast(1)
        val frames = sampleCount / ch
        if (frames <= 0) return
        synchronized(writeLock) {
            var wp = writePos
            var idx = 0
            if (ch == 1) {
                for (f in 0 until frames) {
                    ring[(wp and RING_MASK.toLong()).toInt()] = buf[idx++]
                    wp++
                }
            } else {
                val invCh = 1f / ch.toFloat()
                for (f in 0 until frames) {
                    var sum = 0f
                    for (c in 0 until ch) sum += buf[idx++]
                    ring[(wp and RING_MASK.toLong()).toInt()] = sum * invCh
                    wp++
                }
            }
            sampleRateHz = sampleRate.coerceIn(16000, 192000)
            queuedFrames = queuedOutFrames.coerceAtLeast(0L)
            writePos = wp
            lastPushUptimeMs = SystemClock.uptimeMillis()
        }
    }

    /** Copies the [windowSize] mono samples currently reaching the speaker into [dst]. Returns sample rate (>0) or 0 if stale. */
    fun readSpeakerWindow(dst: FloatArray, windowSize: Int = SpectrumMath.FFT_SIZE): Int {
        val now = SystemClock.uptimeMillis()
        if (now - lastPushUptimeMs > 320L) return 0
        val wp = writePos
        if (wp < windowSize.toLong()) return 0
        val maxDelay = (RING_SIZE - windowSize - 64).toLong().coerceAtLeast(0L)
        val delay = queuedFrames.coerceIn(0L, maxDelay)
        val endPos = (wp - delay).coerceAtLeast(windowSize.toLong())
        val startPos = endPos - windowSize
        for (i in 0 until windowSize) {
            dst[i] = ring[((startPos + i) and RING_MASK.toLong()).toInt()]
        }
        return sampleRateHz
    }
}

/**
 * Pure-Kotlin 512-point Radix-2 FFT, perceptual log-frequency binner (variable bar count for Low / Medium / High density),
 * layout mapper (Bass->Treble / Center Pressure / Symmetric Mirror), temporal smoother (Snappy / Smooth),
 * and synthetic preview generator (unit-tested on JVM).
 */
object SpectrumMath {
    const val FFT_SIZE = 512
    const val MAX_BANDS = SpectrumParams.MAX_RENDER_BARS

    private val HANN = FloatArray(FFT_SIZE) { i ->
        (0.5 * (1.0 - cos(2.0 * PI * i / (FFT_SIZE - 1)))).toFloat()
    }
    private val BIT_REV = IntArray(FFT_SIZE).also { tbl ->
        var j = 0
        for (i in 0 until FFT_SIZE) {
            tbl[i] = j
            var bit = FFT_SIZE shr 1
            while (j and bit != 0) {
                j = j xor bit
                bit = bit shr 1
            }
            j = j or bit
        }
    }
    private val COS_TAB = FloatArray(FFT_SIZE / 2) { i -> cos(-2.0 * PI * i / FFT_SIZE).toFloat() }
    private val SIN_TAB = FloatArray(FFT_SIZE / 2) { i -> sin(-2.0 * PI * i / FFT_SIZE).toFloat() }

    /** Runs in-place 512-point Radix-2 FFT on windowed [pcm] and fills [count] log-spaced perceptual magnitudes in [0..1]. */
    fun fftLogBands(
        pcm: FloatArray,
        sampleRate: Int,
        re: FloatArray,
        im: FloatArray,
        outBands: FloatArray,
        count: Int = outBands.size,
        agcPeakRef: FloatArray? = null,
    ) {
        val bands = count.coerceIn(4, outBands.size)
        val n = FFT_SIZE
        for (i in 0 until n) {
            val rev = BIT_REV[i]
            val s = if (rev < pcm.size && pcm[rev].isFinite()) pcm[rev] else 0f
            re[i] = s * HANN[rev]
            im[i] = 0f
        }

        var len = 2
        while (len <= n) {
            val half = len shr 1
            val step = n / len
            var i = 0
            while (i < n) {
                var k = 0
                for (j in 0 until half) {
                    val wr = COS_TAB[k]
                    val wi = SIN_TAB[k]
                    val a = i + j
                    val b = a + half
                    val tr = wr * re[b] - wi * im[b]
                    val ti = wr * im[b] + wi * re[b]
                    re[b] = re[a] - tr
                    im[b] = im[a] - ti
                    re[a] += tr
                    im[a] += ti
                    k += step
                }
                i += len
            }
            len = len shl 1
        }

        val sr = sampleRate.coerceIn(16000, 192000).toFloat()
        val nyquist = sr * 0.5f
        val binHz = sr / n.toFloat()
        val fMin = 42f
        val fMax = min(14500f, nyquist * 0.90f).coerceAtLeast(2400f)
        val logRatio = ln(fMax / fMin)
        val normScale = 2.0f / n.toFloat()
        val maxBin = (n / 2) - 1

        var frameMax = 0.0001f
        for (b in 0 until bands) {
            val f0 = fMin * exp(logRatio * (b.toFloat() / bands))
            val f1 = fMin * exp(logRatio * ((b + 1).toFloat() / bands))
            val fc = sqrt(f0 * f1)
            val bStart = f0 / binHz
            val bEnd = f1 / binHz
            val mag: Float = if (bEnd - bStart < 1.15f) {
                val pos = (fc / binHz).coerceIn(1f, maxBin.toFloat())
                val lo = pos.toInt().coerceIn(1, maxBin)
                val hi = (lo + 1).coerceAtMost(maxBin)
                val frac = pos - lo
                val mLo = sqrt(re[lo] * re[lo] + im[lo] * im[lo])
                val mHi = sqrt(re[hi] * re[hi] + im[hi] * im[hi])
                (mLo + (mHi - mLo) * frac) * normScale
            } else {
                val lo = bStart.toInt().coerceIn(1, maxBin)
                val hi = bEnd.toInt().coerceIn(lo, maxBin)
                var energy = 0f
                var peak = 0f
                for (k in lo..hi) {
                    val m = sqrt(re[k] * re[k] + im[k] * im[k])
                    energy += m * m
                    if (m > peak) peak = m
                }
                val rms = sqrt(energy / (hi - lo + 1).coerceAtLeast(1))
                (rms * 0.58f + peak * 0.42f) * normScale
            }
            val tilt = (fc / 260f).coerceAtLeast(0.55f).pow(0.32f).coerceIn(0.75f, 3.6f)
            val weighted = mag * tilt
            if (weighted > frameMax) frameMax = weighted
            outBands[b] = weighted
        }

        val refPeak: Float = if (agcPeakRef != null && agcPeakRef.isNotEmpty()) {
            val prev = agcPeakRef[0].coerceIn(0.035f, 1.5f)
            val next = if (frameMax > prev) prev + (frameMax - prev) * 0.35f else prev + (frameMax.coerceAtLeast(0.035f) - prev) * 0.025f
            agcPeakRef[0] = next.coerceIn(0.035f, 1.5f)
            agcPeakRef[0]
        } else {
            frameMax.coerceAtLeast(0.08f)
        }

        for (b in 0 until bands) {
            val rel = (outBands[b] / refPeak).coerceAtLeast(1e-5f)
            val db = 20f * log10(rel)
            val norm = ((db + 44f) / 44f).coerceIn(0f, 1f)
            outBands[b] = norm.pow(1.22f)
        }
    }

    /** Maps [count] monotonic log-frequency bands (Bass->Treble) into the requested display layout. */
    fun arrangeLayout(logBands: FloatArray, layout: Int, out: FloatArray, count: Int = min(logBands.size, out.size)) {
        val n = count.coerceIn(0, min(logBands.size, out.size))
        if (n <= 0) return
        when (layout) {
            SpectrumLayout.CENTER_ENERGY -> {
                var sumSq = 0f
                var bassSum = 0f
                val bassEnd = (n / 3).coerceAtLeast(1)
                for (i in 0 until n) {
                    val v = logBands[i].coerceIn(0f, 1f)
                    sumSq += v * v
                    if (i < bassEnd) bassSum += v
                }
                val rms = sqrt(sumSq / n)
                val bass = bassSum / bassEnd
                val pressure = (rms * 0.55f + bass * 0.45f).coerceIn(0f, 1f)

                val center = (n - 1) * 0.5f
                val invCenter = if (center > 0.001f) 1f / center else 1f
                for (i in 0 until n) {
                    val dist = (abs(i - center) * invCenter).coerceIn(0f, 1f)
                    val srcPos = dist * (n - 1)
                    val lo = srcPos.toInt().coerceIn(0, n - 1)
                    val hi = (lo + 1).coerceAtMost(n - 1)
                    val freqVal = logBands[lo] + (logBands[hi] - logBands[lo]) * (srcPos - lo)
                    val centerBell = exp(-(dist * dist) * 3.8f)
                    val edgeFalloff = 1f - 0.34f * dist * dist
                    val combined = (pressure * 0.52f * centerBell + freqVal * (0.58f + 0.42f * centerBell)) * edgeFalloff
                    out[i] = combined.coerceIn(0f, 1f)
                }
            }
            SpectrumLayout.MIRROR -> {
                val half = n / 2
                val denom = (half - 1).coerceAtLeast(1).toFloat()
                for (i in 0 until half) {
                    val t = i / denom
                    val srcPos = t * (n - 1)
                    val lo = srcPos.toInt().coerceIn(0, n - 1)
                    val hi = (lo + 1).coerceAtMost(n - 1)
                    val v = (logBands[lo] + (logBands[hi] - logBands[lo]) * (srcPos - lo)).coerceIn(0f, 1f)
                    out[i] = v
                    out[n - 1 - i] = v
                }
                if (n % 2 == 1) out[half] = logBands[n - 1].coerceIn(0f, 1f)
            }
            else -> {
                for (i in 0 until n) out[i] = logBands[i].coerceIn(0f, 1f)
            }
        }
    }

    /** Frame-rate independent continuous smoothing for smoothPct in [0..100] (0 = ultra-snappy, 100 = silky smooth). */
    fun smoothStep(
        current: FloatArray,
        target: FloatArray,
        dtSec: Float,
        smoothPct: Int,
        count: Int = min(current.size, target.size),
        scratch: FloatArray? = null,
    ) {
        val n = count.coerceIn(0, min(current.size, target.size))
        if (n <= 0) return
        val dt = dtSec.coerceIn(0.001f, 0.12f)
        val s = smoothPct.coerceIn(0, 100) / 100f
        val tauAtk = 0.012f + (0.140f - 0.012f) * (s * s)
        val tauRel = 0.045f + (0.340f - 0.045f) * s
        val aAtk = 1f - exp(-dt / tauAtk)
        val aRel = 1f - exp(-dt / tauRel)
        for (i in 0 until n) {
            val tgt = target[i].coerceIn(0f, 1f)
            val cur = current[i].coerceIn(0f, 1f)
            val alpha = if (tgt >= cur) aAtk else aRel
            current[i] = (cur + (tgt - cur) * alpha).coerceIn(0f, 1f)
        }
        val spatialMix = (((s - 0.35f) / 0.65f).coerceIn(0f, 1f)) * 0.22f
        if (spatialMix > 0.005f && n >= 3) {
            val tmp = if (scratch != null && scratch.size >= n) scratch else FloatArray(n)
            val centerW = 1f - spatialMix * 2f
            for (i in 0 until n) {
                val l = current[(i - 1).coerceAtLeast(0)]
                val c = current[i]
                val r = current[(i + 1).coerceAtMost(n - 1)]
                tmp[i] = l * spatialMix + c * centerW + r * spatialMix
            }
            for (i in 0 until n) current[i] = tmp[i]
        }
    }

    /** Updates 3-stage shutter-exposure motion-blur echo buffers chasing [live] at progressively slower lags. */
    fun stepMotionTrails(
        live: FloatArray,
        trail1: FloatArray,
        trail2: FloatArray,
        trail3: FloatArray,
        dtSec: Float,
        count: Int,
    ) {
        val n = count.coerceIn(0, minOf(live.size, trail1.size, trail2.size, trail3.size))
        if (n <= 0) return
        val dt = dtSec.coerceIn(0.001f, 0.12f)
        val a1 = 1f - exp(-dt / 0.032f)
        val a2 = 1f - exp(-dt / 0.072f)
        val a3 = 1f - exp(-dt / 0.135f)
        for (i in 0 until n) {
            val v = live[i].coerceIn(0f, 1f)
            trail1[i] = (trail1[i] + (v - trail1[i]) * a1).coerceIn(0f, 1f)
            trail2[i] = (trail2[i] + (v - trail2[i]) * a2).coerceIn(0f, 1f)
            trail3[i] = (trail3[i] + (v - trail3[i]) * a3).coerceIn(0f, 1f)
        }
    }

    /**
     * Center-out blooming reveal height scale [0..1] for Mini Player -> Full Now Playing expansion.
     * Bars emerge cleanly from the bottom edge as [reveal] goes 0 -> 1 and tuck smoothly back down on collapse.
     */
    fun barRevealScale(barIdx: Int, barCount: Int, reveal: Float): Float {
        val r = reveal.coerceIn(0f, 1f)
        if (r >= 0.999f) return 1f
        if (r <= 0.001f) return 0f
        val n = barCount.coerceAtLeast(1)
        val t = (barIdx + 0.5f) / n.toFloat()
        val distCenter = (abs(t - 0.5f) * 2f).coerceIn(0f, 1f)
        val stagger = 0.24f
        val local = ((r - distCenter * stagger) / (1f - stagger)).coerceIn(0f, 1f)
        val inv = 1f - local
        return 1f - inv * inv * inv
    }

    /** Organic musical synthetic spectrum for Theme Preview and API 14-20 MediaPlayer fallback. */
    fun syntheticLogBands(timeSec: Float, energy: Float, outLogBands: FloatArray, count: Int = outLogBands.size) {
        val n = count.coerceIn(0, outLogBands.size)
        if (n <= 0) return
        val e = energy.coerceIn(0f, 1f)
        val beat = (0.5f + 0.5f * sin(timeSec * 6.8f)).pow(3.2f)
        val snare = (0.5f + 0.5f * sin(timeSec * 3.4f + 1.55f)).pow(5.0f)
        for (i in 0 until n) {
            val t = i.toFloat() / (n - 1).coerceAtLeast(1)
            val bassEnv = exp(-t * 4.4f) * (0.48f + 0.52f * beat)
            val midEnv = exp(-((t - 0.38f) * (t - 0.38f)) * 11f) * (0.42f + 0.36f * sin(timeSec * 2.5f + t * 15f) + 0.28f * snare)
            val highEnv = exp(-((t - 0.78f) * (t - 0.78f)) * 12f) * (0.28f + 0.42f * abs(sin(timeSec * 7.9f + t * 34f)))
            val ripple = 0.08f * (0.5f + 0.5f * sin(timeSec * 4.7f + t * 26f))
            outLogBands[i] = ((bassEnv * 0.92f + midEnv * 0.72f + highEnv * 0.62f + ripple) * e).coerceIn(0f, 1f)
        }
    }
}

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
