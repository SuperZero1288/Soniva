package app.soniva.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.os.SystemClock
import android.view.View
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import app.soniva.App
import app.soniva.Prefs
import java.lang.ref.WeakReference
import kotlin.math.min
import kotlin.math.roundToInt

object Blur {
    /** In-place box blur (≈ gaussian). Reusable scratch buffers avoid per-frame GC pauses. */
    fun blur(bmp: Bitmap, radius: Int, pxBuf: IntArray? = null, tmpBuf: IntArray? = null, passes: Int = 3) {
        if (radius < 1) return
        val w = bmp.width; val h = bmp.height
        val n = w * h
        val px = if (pxBuf != null && pxBuf.size >= n) pxBuf else IntArray(n)
        val tmp = if (tmpBuf != null && tmpBuf.size >= n) tmpBuf else IntArray(n)
        bmp.getPixels(px, 0, w, 0, 0, w, h)
        blurPixels(px, tmp, w, h, radius, passes)
        bmp.setPixels(px, 0, w, 0, 0, w, h)
    }

    /** In-place premultiplied-alpha Gaussian box blur so shapes with transparent margins feather cleanly with zero dark halo. */
    fun blurPremultiplied(bmp: Bitmap, radius: Int, pxBuf: IntArray? = null, tmpBuf: IntArray? = null, passes: Int = 3) {
        if (radius < 1) return
        val w = bmp.width; val h = bmp.height
        val n = w * h
        val px = if (pxBuf != null && pxBuf.size >= n) pxBuf else IntArray(n)
        val tmp = if (tmpBuf != null && tmpBuf.size >= n) tmpBuf else IntArray(n)
        bmp.getPixels(px, 0, w, 0, 0, w, h)
        blurPremultipliedPixels(px, tmp, w, h, radius, passes)
        bmp.setPixels(px, 0, w, 0, 0, w, h)
    }

    /** True when Material theme has blur disabled on a non-gradient surface — top/bottom edge gradients (fadeEdge != 0) always stay smooth gradients. */
    fun shouldRenderOpaqueMaterial(materialAppWeight: Float, blurEnabled: Boolean, blurMix: Float, fadeEdge: Int = 0): Boolean =
        fadeEdge == 0 && materialAppWeight > 0.5f && !blurEnabled && blurMix <= 0.01f

    internal fun blurPremultipliedPixels(px: IntArray, tmp: IntArray, w: Int, h: Int, radius: Int, passes: Int = 3) {
        if (radius < 1 || w <= 1 || h <= 1) return
        val n = w * h
        for (i in 0 until n) {
            val p = px[i]
            val a = p ushr 24
            if (a == 0) {
                px[i] = 0
            } else if (a < 255) {
                val r = (((p shr 16) and 0xFF) * a + 127) / 255
                val g = (((p shr 8) and 0xFF) * a + 127) / 255
                val b = ((p and 0xFF) * a + 127) / 255
                px[i] = (a shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
        blurPixels(px, tmp, w, h, radius, passes)
        for (i in 0 until n) {
            val p = px[i]
            val a = p ushr 24
            if (a == 0) {
                px[i] = 0
            } else if (a < 255) {
                val half = a ushr 1
                val r = ((((p shr 16) and 0xFF) * 255 + half) / a).coerceIn(0, 255)
                val g = ((((p shr 8) and 0xFF) * 255 + half) / a).coerceIn(0, 255)
                val b = (((p and 0xFF) * 255 + half) / a).coerceIn(0, 255)
                px[i] = (a shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
    }

    internal fun blurPixels(px: IntArray, tmp: IntArray, w: Int, h: Int, radius: Int, passes: Int = 3) {
        if (radius < 1 || w <= 1 || h <= 1) return
        repeat(passes) {
            boxH(px, tmp, w, h, radius)
            boxV(tmp, px, w, h, radius)
        }
    }

    private fun boxH(src: IntArray, dst: IntArray, w: Int, h: Int, r: Int) {
        val div = r * 2 + 1
        for (y in 0 until h) {
            val row = y * w
            var a = 0; var rr = 0; var g = 0; var b = 0
            for (i in -r..r) {
                val p = src[row + i.coerceIn(0, w - 1)]
                a += p ushr 24; rr += (p shr 16) and 0xFF; g += (p shr 8) and 0xFF; b += p and 0xFF
            }
            for (x in 0 until w) {
                dst[row + x] = ((a / div) shl 24) or ((rr / div) shl 16) or ((g / div) shl 8) or (b / div)
                val pOut = src[row + (x - r).coerceIn(0, w - 1)]
                val pIn = src[row + (x + r + 1).coerceIn(0, w - 1)]
                a += (pIn ushr 24) - (pOut ushr 24)
                rr += ((pIn shr 16) and 0xFF) - ((pOut shr 16) and 0xFF)
                g += ((pIn shr 8) and 0xFF) - ((pOut shr 8) and 0xFF)
                b += (pIn and 0xFF) - (pOut and 0xFF)
            }
        }
    }

    private fun boxV(src: IntArray, dst: IntArray, w: Int, h: Int, r: Int) {
        val div = r * 2 + 1
        for (x in 0 until w) {
            var a = 0; var rr = 0; var g = 0; var b = 0
            for (i in -r..r) {
                val p = src[i.coerceIn(0, h - 1) * w + x]
                a += p ushr 24; rr += (p shr 16) and 0xFF; g += (p shr 8) and 0xFF; b += p and 0xFF
            }
            for (y in 0 until h) {
                dst[y * w + x] = ((a / div) shl 24) or ((rr / div) shl 16) or ((g / div) shl 8) or (b / div)
                val pOut = src[(y - r).coerceIn(0, h - 1) * w + x]
                val pIn = src[(y + r + 1).coerceIn(0, h - 1) * w + x]
                a += (pIn ushr 24) - (pOut ushr 24)
                rr += ((pIn shr 16) and 0xFF) - ((pOut shr 16) and 0xFF)
                g += ((pIn shr 8) and 0xFF) - ((pOut shr 8) and 0xFF)
                b += (pIn and 0xFF) - (pOut and 0xFF)
            }
        }
    }

    /** Heavily blurred, small copy of an artwork – used for player / header backdrops. */
    fun backdrop(src: Bitmap, size: Int = 40, radius: Int = 5): Bitmap? = try {
        val small = Bitmap.createScaledBitmap(src, size, size, true)
        val out = if (small.isMutable && small !== src && small.config == Bitmap.Config.ARGB_8888) small
        else small.copy(Bitmap.Config.ARGB_8888, true)
        if (small !== src && small !== out) small.recycle()
        blur(out, radius)
        out
    } catch (_: Throwable) { null }

    /** Alpha multiplier for edge-fade gradient (fadeTop=false: 1 at top -> 0 at bottom; fadeTop=true: 0 at top -> 1 at bottom). */
    fun edgeFadeFactor(y: Int, h: Int, fadeTop: Boolean = false): Float {
        if (h <= 1) return 1f
        val raw = (y.toFloat() / (h - 1)).coerceIn(0f, 1f)
        val t = if (fadeTop) 1f - raw else raw
        if (t <= 0.35f) return 1f
        val u = (t - 0.35f) / 0.65f
        return (1f - u) * (1f - u)
    }

    fun bottomFadeFactor(y: Int, h: Int): Float = edgeFadeFactor(y, h, false)

    /** Softly fades a bitmap's alpha toward top or bottom edge (API 14+ safe, zero saveLayer). */
    fun applyEdgeFade(bmp: Bitmap, fadeTop: Boolean, pxBuf: IntArray? = null) {
        val w = bmp.width; val h = bmp.height
        if (h <= 1) return
        val n = w * h
        val px = if (pxBuf != null && pxBuf.size >= n) pxBuf else IntArray(n)
        bmp.getPixels(px, 0, w, 0, 0, w, h)
        for (y in 0 until h) {
            val fade = edgeFadeFactor(y, h, fadeTop)
            val row = y * w
            if (fade < 0.999f) {
                for (x in 0 until w) {
                    val p = px[row + x]
                    val a = ((p ushr 24) * fade).toInt()
                    px[row + x] = (a shl 24) or (p and 0x00FFFFFF)
                }
            }
        }
        bmp.setPixels(px, 0, w, 0, 0, w, h)
    }

    var capturing = false
}

/**
 * Material 3 Expressive frosted tonal blur surface (Android 16 QPR1 style):
 * deep, creamy matte blur with tonal Material tint and zero glossy glass glare.
 * Dirty-gated and throttled with zero per-frame allocations so old Android 4.x stays smooth.
 */
open class GlassLayout(ctx: Context) : FrameLayout(ctx) {
    var source: View? = null
        set(v) { field = v; dirty = true; syncPreDraw() }
    var radius = dpf(Shape.XL)
        set(v) { field = v; invalidate() }
    var tint = ColorMath.blend(Theme.scheme.surfaceContainerHigh, Theme.scheme.primaryContainer, if (Theme.scheme.dark) 0.28f else 0.16f)
        set(v) { field = v; invalidate() }
    var tintAlpha = 0.74f
        set(v) { field = v; invalidate() }
    var rim = true
    var topHairline = false
        set(v) { if (field != v) { field = v; invalidate() } }
    var bottomHairline = false
        set(v) { if (field != v) { field = v; invalidate() } }
    var dotHairline = false
        set(v) { if (field != v) { field = v; invalidate() } }
    var hairlineAlpha = 1f
        set(v) { val c = v.coerceIn(0f, 1f); if (kotlin.math.abs(field - c) > 0.005f) { field = c; invalidate() } }
    /** 0 = none, 1 = fade toward bottom edge (top bar), 2 = fade toward top edge (bottom bar). */
    var fadeEdge = 0
        set(v) { if (field != v) { field = v; dirty = true; fadeGrad = null; invalidate() } }
    /** 0..1 animation progress for edge-faded bar blur & gradient reveal (1f = fully revealed, 0f = hidden). */
    var fadeProgress = 1f
        set(v) {
            val c = v.coerceIn(0f, 1f)
            val cross = captureEvenWhenTransparent && fadeEdge != 0 && ((field > 0.005f) != (c > 0.005f))
            if (cross || kotlin.math.abs(field - c) > 0.004f) {
                field = c
                fadeGrad = null
                if (cross) {
                    dirty = true
                    lastCaptureMs = 0L
                }
                invalidate()
            }
        }
    /** 1f = full transparent edge fade (Material), 0f = flat frosted edge-to-edge bar (Framework7 v8 Solid). */
    var edgeFadeStrength = 1f
        set(v) {
            val c = v.coerceIn(0f, 1f)
            if (kotlin.math.abs(field - c) > 0.005f) {
                val cross = (field > 0.5f) != (c > 0.5f)
                field = c
                if (cross) dirty = true
                fadeGrad = null
                invalidate()
            }
        }
    var fadeBottom: Boolean
        get() = fadeEdge == 1
        set(v) { fadeEdge = if (v) 1 else 0 }
    var downscale = if (App.sdk <= 28) 12f else 10f
    var blurRadius = 3
    var paused = false
        set(v) { field = v; if (!v) dirty = true }
    /** Keep capturing backdrop blur even when tintAlpha == 0 (used so Floating NavBar capsule can draw live blur). */
    var captureEvenWhenTransparent = false

    internal val hasActiveBlur: Boolean
        get() = !paused && source != null && bmp != null && blurMix.value > 0.01f

    internal fun forceCaptureNow() {
        dirty = true
        lastCaptureMs = 0L
        capture()
    }

    /** Draws this GlassLayout's live blurred backdrop clipped to [childRect] in [child]'s coordinate space. */
    internal fun drawBlurredChildRegion(canvas: Canvas, child: View, childRect: RectF, cornerRadius: Float, alphaMul: Float) {
        val b = bmp ?: return
        val mix = blurMix.value.coerceIn(0f, 1f)
        if (paused || source == null || mix <= 0.01f || alphaMul <= 0.01f || width <= 0 || height <= 0) return
        val sx = width.toFloat() / b.width
        val sy = height.toFloat() / b.height
        shaderMatrix.setScale(sx, sy)
        shaderMatrix.postTranslate(-child.left.toFloat(), -child.top.toFloat())
        blurPaint.shader?.setLocalMatrix(shaderMatrix)
        blurPaint.alpha = (mix * alphaMul * 255f).roundToInt().coerceIn(0, 255)
        canvas.drawRoundRect(childRect, cornerRadius, cornerRadius, blurPaint)
    }

    private val blurMix = Spring(if (Prefs.blur) 1f else 0f, Motion.effectsSlow) { v ->
        if (!Prefs.blur && v <= 0.01f) {
            releaseBlurBuffers()
            syncPreDraw()
        }
        invalidate()
    }
    private var preDrawAttached = false
    private var bmp: Bitmap? = null
    private var bmpCanvas: Canvas? = null
    private var pxBuf: IntArray? = null
    private var tmpBuf: IntArray? = null
    private var dirty = true
    private var lastCaptureMs = 0L
    private var lastSrcScrollX = Int.MIN_VALUE
    private var lastSrcScrollY = Int.MIN_VALUE
    private val shaderMatrix = Matrix()
    private val blurPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
        colorFilter = ColorMatrixColorFilter(ColorMatrix().apply { setSaturation(1.35f) })
    }
    private val tintPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var fadeGrad: android.graphics.LinearGradient? = null
    private var fadeGradH = 0
    private var fadeGradTint = 0
    private var fadeGradAlpha = -1f
    private var fadeGradEdge = -1
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = dpf(0.75f) }
    private val rect = RectF()
    private val clip = Path()
    private val selfLoc = IntArray(2)
    private val srcLoc = IntArray(2)
    private val minIntervalMs = if (App.sdk < 21) 80L else if (App.sdk <= 28) 56L else 32L
    private val blurPasses = if (App.sdk <= 28) 2 else 3

    private val preDraw = ViewTreeObserver.OnPreDrawListener { capture(); true }
    private val retryCapture = Runnable { if (dirty && enabled()) invalidate() }

    init { setWillNotDraw(false) }

    fun markDirty() { dirty = true }

    private fun releaseBlurBuffers() {
        bmp?.recycle()
        bmp = null
        bmpCanvas = null
        pxBuf = null
        tmpBuf = null
        blurPaint.shader = null
    }

    private fun syncPreDraw() {
        val want = windowToken != null && source != null && (Prefs.blur || blurMix.value > 0.01f)
        if (want && !preDrawAttached) {
            preDrawAttached = true
            viewTreeObserver.addOnPreDrawListener(preDraw)
        } else if (!want && preDrawAttached) {
            preDrawAttached = false
            try { viewTreeObserver.removeOnPreDrawListener(preDraw) } catch (_: Throwable) { }
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        instances.add(WeakReference(this))
        dirty = true
        syncPreDraw()
    }

    override fun onDetachedFromWindow() {
        if (preDrawAttached) {
            preDrawAttached = false
            try { viewTreeObserver.removeOnPreDrawListener(preDraw) } catch (_: Throwable) { }
        }
        removeCallbacks(retryCapture)
        instances.removeAll { it.get() == null || it.get() === this }
        super.onDetachedFromWindow()
        releaseBlurBuffers()
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        super.onSizeChanged(w, h, ow, oh)
        dirty = true
    }

    private fun enabled() = (Prefs.blur || blurMix.value > 0.01f) && source != null && !paused && visibility == View.VISIBLE && alpha > 0.01f && width > 0 && height > 0

    private fun capture() {
        if (!enabled() || Blur.capturing) return
        val now = SystemClock.uptimeMillis()
        if (now < suspendCapturesUntilMs) return
        val src = source ?: return
        if (src.width == 0) return
        if (src.scrollX != lastSrcScrollX || src.scrollY != lastSrcScrollY) {
            lastSrcScrollX = src.scrollX; lastSrcScrollY = src.scrollY
            dirty = true
        }
        if (!dirty && bmp != null) return
        val elapsed = now - lastCaptureMs
        if (bmp != null && elapsed < minIntervalMs) {
            removeCallbacks(retryCapture)
            postDelayed(retryCapture, minIntervalMs - elapsed + 4)
            return
        }
        dirty = false
        lastCaptureMs = now

        val bw = (width / downscale).toInt().coerceAtLeast(2)
        val bh = (height / downscale).toInt().coerceAtLeast(2)
        var b = bmp
        if (b == null || b.width != bw || b.height != bh) {
            b?.recycle()
            b = try { Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888) } catch (_: OutOfMemoryError) { return }
            bmp = b; bmpCanvas = Canvas(b)
            pxBuf = IntArray(bw * bh); tmpBuf = IntArray(bw * bh)
            blurPaint.shader = BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        }
        getLocationInWindow(selfLoc)
        src.getLocationInWindow(srcLoc)
        val c = bmpCanvas!!
        b.eraseColor(Theme.scheme.surface)
        val save = c.save()
        c.scale(1f / downscale, 1f / downscale)
        c.translate((srcLoc[0] - selfLoc[0]).toFloat(), (srcLoc[1] - selfLoc[1]).toFloat())
        Blur.capturing = true
        try { src.draw(c) } catch (_: Throwable) { } finally { Blur.capturing = false }
        c.restoreToCount(save)
        Blur.blur(b, blurRadius, pxBuf, tmpBuf, blurPasses)
        val bakeEdgeFade = fadeEdge != 0 && edgeFadeStrength > 0.5f && (!captureEvenWhenTransparent || fadeProgress > 0.005f)
        if (bakeEdgeFade) Blur.applyEdgeFade(b, fadeTop = fadeEdge == 2, pxBuf)
        invalidate()
        if (captureEvenWhenTransparent) {
            for (i in 0 until childCount) getChildAt(i).invalidate()
        }
    }

    override fun draw(canvas: Canvas) {
        if (Blur.capturing) return
        super.draw(canvas)
    }

    override fun onDraw(canvas: Canvas) {
        if ((tintAlpha <= 0.005f || (fadeEdge != 0 && fadeProgress <= 0.005f)) && !rim) return
        rect.set(0f, 0f, width.toFloat(), height.toFloat())
        val r = min(radius, min(width, height) / 2f)
        val b = bmp
        val mix = blurMix.value.coerceIn(0f, 1f)
        val hasBlur = !paused && source != null && b != null && mix > 0.01f
        val effFadeEdge = if (edgeFadeStrength > 0.01f) fadeEdge else 0
        val opaqueMat = !hasBlur && Blur.shouldRenderOpaqueMaterial(Theme.materialAppP, Prefs.blur, mix, effFadeEdge)
        if (opaqueMat) {
            if (tintAlpha <= 0.04f) return
            val opaqueFill = tint or (0xFF shl 24)
            tintPaint.shader = null
            tintPaint.color = opaqueFill
            canvas.drawRoundRect(rect, r, r, tintPaint)
            super.onDraw(canvas)
            return
        }
        if (hasBlur) {
            shaderMatrix.setScale(width.toFloat() / b!!.width, height.toFloat() / b.height)
            blurPaint.shader?.setLocalMatrix(shaderMatrix)
            val blurFade = if (fadeEdge != 0) fadeProgress else 1f
            blurPaint.alpha = (mix * blurFade * 255).toInt().coerceIn(0, 255)
            canvas.drawRoundRect(rect, r, r, blurPaint)
        }
        val solidAlpha = (tintAlpha * 1.09f).coerceIn(0f, 0.96f)
        val effectiveAlpha = if (hasBlur) lerp(solidAlpha, tintAlpha, mix) else solidAlpha
        if (fadeEdge != 0 && edgeFadeStrength > 0.01f) {
            val reachH = if (fadeEdge == 1) (height * lerp(0.42f, 1.0f, fadeProgress)).coerceAtLeast(1f) else height.toFloat()
            val reachHInt = reachH.roundToInt()
            if (fadeGrad == null || fadeGradH != reachHInt || fadeGradTint != tint || fadeGradEdge != fadeEdge || kotlin.math.abs(fadeGradAlpha - effectiveAlpha) > 0.005f) {
                fadeGradH = reachHInt; fadeGradTint = tint; fadeGradAlpha = effectiveAlpha; fadeGradEdge = fadeEdge
                val e = edgeFadeStrength
                val aOpaque = lerp(effectiveAlpha, (effectiveAlpha * 1.08f).coerceAtMost(0.98f), e)
                val aHigh = lerp(effectiveAlpha, (effectiveAlpha * 0.96f).coerceAtMost(0.95f), e)
                val aMid = lerp(effectiveAlpha, effectiveAlpha * 0.65f, e)
                val aClear = lerp(effectiveAlpha, 0f, e)
                val cOpaque = ColorMath.withAlpha(tint, aOpaque)
                val cHigh = ColorMath.withAlpha(tint, aHigh)
                val cMid = ColorMath.withAlpha(tint, aMid)
                val cClear = ColorMath.withAlpha(tint, aClear)
                val colors = if (fadeEdge == 2) intArrayOf(cClear, cMid, cHigh, cOpaque) else intArrayOf(cOpaque, cMid, cClear)
                val stops = if (fadeEdge == 2) floatArrayOf(0f, 0.28f, 0.55f, 1f) else floatArrayOf(0f, 0.55f, 1f)
                fadeGrad = android.graphics.LinearGradient(0f, 0f, 0f, reachH, colors, stops, Shader.TileMode.CLAMP)
            }
            tintPaint.color = 0xFFFFFFFF.toInt()
            tintPaint.shader = fadeGrad
            canvas.drawRoundRect(rect, r, r, tintPaint)
            tintPaint.shader = null
        } else {
            tintPaint.shader = null
            tintPaint.color = ColorMath.withAlpha(tint, effectiveAlpha)
            canvas.drawRoundRect(rect, r, r, tintPaint)
        }
        super.onDraw(canvas)
    }

    override fun dispatchDraw(canvas: Canvas) {
        if (radius > 0 && App.sdk >= 18) {
            clip.reset()
            rect.set(0f, 0f, width.toFloat(), height.toFloat())
            val r = min(radius, min(width, height) / 2f)
            clip.addRoundRect(rect, r, r, Path.Direction.CW)
            val s = canvas.save()
            try { canvas.clipPath(clip) } catch (_: Throwable) { }
            super.dispatchDraw(canvas)
            canvas.restoreToCount(s)
        } else super.dispatchDraw(canvas)
    }

    companion object {
        private val instances = ArrayList<WeakReference<GlassLayout>>()
        @Volatile private var suspendCapturesUntilMs = 0L
        private var pendingInvalidate = false
        private val flush = Runnable {
            pendingInvalidate = false
            val it = instances.iterator()
            while (it.hasNext()) {
                val g = it.next().get()
                if (g == null) it.remove()
                else if (g.enabled()) { g.dirty = true; g.invalidate() }
            }
        }

        /** Temporarily pauses CPU blur re-captures during heavy transitions (e.g. screen rotation) then refreshes cleanly once settled. */
        fun suspendCapturesFor(ms: Long) {
            suspendCapturesUntilMs = maxOf(suspendCapturesUntilMs, SystemClock.uptimeMillis() + ms)
            App.main.removeCallbacks(flush)
            App.main.postDelayed(flush, ms + 24L)
        }

        /** Smoothly animates all live blur surfaces ON or OFF. */
        fun animateBlur(enabled: Boolean) {
            val it = instances.iterator()
            while (it.hasNext()) {
                val g = it.next().get()
                if (g == null) it.remove()
                else {
                    if (enabled) {
                        g.dirty = true
                        g.syncPreDraw()
                    }
                    g.blurMix.animateTo(if (enabled) 1f else 0f, Motion.effectsSlow) {
                        if (!Prefs.blur && g.blurMix.value <= 0.01f) {
                            g.releaseBlurBuffers()
                            g.syncPreDraw()
                            g.invalidate()
                        }
                    }
                    g.invalidate()
                }
            }
        }

        /** Coalesced dirty mark when content behind frosted bars changes (scroll, images, navigation). */
        fun markAllDirty() {
            val it = instances.iterator()
            while (it.hasNext()) {
                val g = it.next().get()
                if (g == null) it.remove() else g.dirty = true
            }
            if (!pendingInvalidate) {
                pendingInvalidate = true
                App.main.postDelayed(flush, if (App.sdk < 21) 80L else 16L)
            }
        }
    }
}

/**
 * Shared edge-stretched watercolor bleed renderer for "Solid" jacket theme (used by both PlayerView and PlayerThemePreviewView).
 * Mirrors & vertically/horizontally stretches the jacket's actual outer edge strips outward across 4 progressive blur tiers
 * so the cover flows organically into the top status bar and bottom controls with zero seam and zero per-frame saveLayer.
 */
object SolidBleed {
    data class Tiers(val soft: Bitmap?, val mid: Bitmap?, val deep: Bitmap?)
    data class AxisMap(val scale: Float, val translate: Float)

    /** Pure-Kotlin edge strip fraction for a given margin, keeping stretch factor smooth without pulling faces/text into margins. */
    fun stripFrac(marginPx: Float, coverSide: Float, stretch: Float, minFrac: Float, maxFrac: Float): Float {
        if (marginPx <= 0.5f || coverSide <= 1f || stretch <= 0.1f) return minFrac
        return ((marginPx / coverSide) / stretch).coerceIn(minFrac, maxFrac)
    }

    /** Pure-Kotlin affine 1D mapping from [srcStart..srcEnd] to [dstStart..dstEnd] (reversed when mirrored=true for C0 edge continuity). */
    fun axisMap(srcStart: Float, srcEnd: Float, dstStart: Float, dstEnd: Float, mirrored: Boolean): AxisMap {
        val sSpan = (srcEnd - srcStart).coerceAtLeast(1e-4f)
        val dSpan = dstEnd - dstStart
        return if (!mirrored) {
            val sc = dSpan / sSpan
            AxisMap(sc, dstStart - srcStart * sc)
        } else {
            val sc = -dSpan / sSpan
            AxisMap(sc, dstEnd - srcStart * sc)
        }
    }

    /** Pause dim alpha smoothly linked to expand progress (p=1 full Solid dark -> p=0 bright mini player, and reverse). */
    fun pauseDimForExpand(pauseDimP: Float, expandP: Float): Float =
        pauseDimP.coerceIn(0f, 1f) * expandP.coerceIn(0f, 1f)

    data class ExpandMorph(
        val artEdgeFeatherPrimary: Float,
        val artEdgeFeatherSecondary: Float,
        val artSecondarySpan: Float,
        val bleedAlpha: Float,
        val bleedBlurMix: Float,
        val artHide: Float,
    )

    private fun smoothstep(edge0: Float, edge1: Float, x: Float): Float {
        val t = ((x - edge0) / (edge1 - edge0)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    /**
     * Coordinated Solid expand/collapse transition schedule:
     * - ALL 4 edges of ArtView (top/bottom AND left/right) dissolve early (p=0.14..0.68) into pure ambient wash (0.14..0.72).
     * - Secondary edges (L/R in Portrait, T/B in Landscape) melt deep (14%) mid-flight, then ease to 7% bezel bleed matching SolidBleed Tier-3!
     * - FullBleedArtView stays ambient-only (bleedBlurMix=1) until p=0.88 -> zero double image!
     */
    fun expandMorph(expandP: Float): ExpandMorph {
        val p = expandP.coerceIn(0f, 1f)
        val f = smoothstep(0.14f, 0.68f, p)
        val settle = smoothstep(0.76f, 0.98f, p)
        return ExpandMorph(
            artEdgeFeatherPrimary = f,
            artEdgeFeatherSecondary = f,
            artSecondarySpan = 0.14f - 0.07f * settle,
            bleedAlpha = smoothstep(0.14f, 0.72f, p),
            bleedBlurMix = 1f - smoothstep(0.88f, 0.98f, p),
            artHide = smoothstep(0.90f, 0.99f, p),
        )
    }

    /** Creates 1:1 center-cropped blurred square copy so wide 16:9 thumbnails align pixel-for-pixel with the crisp jacket. */
    private fun makeSquareBlur(src: Bitmap, size: Int, radius: Int): Bitmap? = try {
        val out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        val bw = src.width.toFloat(); val bh = src.height.toFloat()
        val sc = maxOf(size / bw, size / bh)
        val m = Matrix().apply {
            postScale(sc, sc)
            postTranslate((size - bw * sc) * 0.5f, (size - bh * sc) * 0.5f)
        }
        c.drawBitmap(src, m, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
        Blur.blur(out, radius)
        out
    } catch (_: Throwable) { null }

    /** Generates 3 progressive square-aligned blur tiers (< 75 KB total, ~3 ms on background thread). */
    fun prepareTiers(src: Bitmap): Tiers = Tiers(
        soft = makeSquareBlur(src, 120, 3),
        mid = makeSquareBlur(src, 64, 5),
        deep = makeSquareBlur(src, 24, 6),
    )

    private fun drawMappedStrip(
        c: Canvas,
        sh: BitmapShader,
        p: Paint,
        sL: Float,
        sT: Float,
        sR: Float,
        sB: Float,
        dL: Float,
        dT: Float,
        dR: Float,
        dB: Float,
        flipX: Boolean,
        flipY: Boolean,
    ) {
        if (dR - dL <= 0.5f || dB - dT <= 0.5f) return
        val mx = axisMap(sL, sR, dL, dR, flipX)
        val my = axisMap(sT, sB, dT, dB, flipY)
        val m = Matrix()
        m.setScale(mx.scale, my.scale)
        m.postTranslate(mx.translate, my.translate)
        sh.setLocalMatrix(m)
        p.shader = sh
        c.drawRect(dL, dT, dR, dB, p)
    }

    /** Draws bitmap centered at [artL, artT, artR, artB] with seamlessly mirrored & stretched outer edge strips to [0..wf, 0..hf]. */
    private fun drawEdgeStretched(
        c: Canvas,
        b: Bitmap,
        wf: Float,
        hf: Float,
        artL: Float,
        artT: Float,
        artR: Float,
        artB: Float,
    ) {
        if (b.isRecycled || b.width <= 0 || b.height <= 0) return
        val bw = b.width.toFloat(); val bh = b.height.toFloat()
        val sq = min(bw, bh)
        val srcL = (bw - sq) * 0.5f
        val srcT = (bh - sq) * 0.5f
        val srcR = srcL + sq
        val srcB = srcT + sq
        val side = (artR - artL).coerceAtLeast(1f)
        val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        val sh = BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)

        // Base clamped fill guarantees corner quadrants (if both X & Y margins exist on tablets) are seamlessly colored
        if ((artL > 0.5f || artR < wf - 0.5f) && (artT > 0.5f || artB < hf - 0.5f)) {
            drawMappedStrip(c, sh, p, srcL, srcT, srcR, srcB, 0f, 0f, wf, hf, flipX = false, flipY = false)
        }

        // Center 1:1 square
        drawMappedStrip(c, sh, p, srcL, srcT, srcR, srcB, artL, artT, artR, artB, flipX = false, flipY = false)

        // Top stretched edge (mirrored at artT so row srcT aligns pixel-for-pixel and elongates upward to y=0)
        if (artT > 0.5f) {
            val tf = stripFrac(artT, side, stretch = 2.3f, minFrac = 0.06f, maxFrac = 0.16f)
            drawMappedStrip(c, sh, p, srcL, srcT, srcR, srcT + sq * tf, artL, 0f, artR, artT, flipX = false, flipY = true)
        }
        // Bottom stretched edge (mirrored at artB so bottom petals/hues stretch ~3.2x downward across title & controls)
        val botH = hf - artB
        if (botH > 0.5f) {
            val bf = stripFrac(botH, side, stretch = 3.2f, minFrac = 0.12f, maxFrac = 0.28f)
            drawMappedStrip(c, sh, p, srcL, srcB - sq * bf, srcR, srcB, artL, artB, artR, hf, flipX = false, flipY = true)
        }
        // Left stretched edge (landscape)
        if (artL > 0.5f) {
            val lf = stripFrac(artL, side, stretch = 2.3f, minFrac = 0.06f, maxFrac = 0.16f)
            drawMappedStrip(c, sh, p, srcL, srcT, srcL + sq * lf, srcB, 0f, artT, artL, artB, flipX = true, flipY = false)
        }
        // Right stretched edge (landscape)
        val rightW = wf - artR
        if (rightW > 0.5f) {
            val rf = stripFrac(rightW, side, stretch = 3.2f, minFrac = 0.12f, maxFrac = 0.28f)
            drawMappedStrip(c, sh, p, srcR - sq * rf, srcT, srcR, srcB, artR, artT, wf, artB, flipX = true, flipY = false)
        }
        p.shader = null
    }

    private fun drawMaskedLayer(
        c: Canvas,
        wf: Float,
        hf: Float,
        isL: Boolean,
        stops: IntArray,
        pos: FloatArray,
        drawContent: (Canvas) -> Unit,
    ) {
        val lp = Paint(Paint.ANTI_ALIAS_FLAG)
        val mp = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
            shader = if (isL) LinearGradient(0f, 0f, wf, 0f, stops, pos, Shader.TileMode.CLAMP)
            else LinearGradient(0f, 0f, 0f, hf, stops, pos, Shader.TileMode.CLAMP)
        }
        @Suppress("DEPRECATION")
        val sc = c.saveLayer(0f, 0f, wf, hf, lp, Canvas.ALL_SAVE_FLAG)
        drawContent(c)
        c.drawRect(0f, 0f, wf, hf, mp)
        c.restoreToCount(sc)
    }

    /**
     * Composes offscreen (blurOut, sharpOut) bitmaps for Solid artwork mode:
     * - blurOut: deep + mid edge-stretched blur (used for blur-dissolve track skip)
     * - sharpOut: blurOut + near-seam soft-blurred stretch + feathered razor-sharp 1:1 jacket
     */
    fun compose(
        src: Bitmap,
        tiers: Tiers?,
        cw: Int,
        ch: Int,
        cxFrac: Float,
        cyFrac: Float,
        landscape: Boolean,
    ): Pair<Bitmap, Bitmap>? {
        if (src.isRecycled || cw <= 0 || ch <= 0) return null
        val blurOut = try { Bitmap.createBitmap(cw, ch, Bitmap.Config.ARGB_8888) } catch (_: Throwable) { return null }
        val sharpOut = try { Bitmap.createBitmap(cw, ch, Bitmap.Config.ARGB_8888) } catch (_: Throwable) {
            blurOut.recycle()
            return null
        }
        val wf = cw.toFloat(); val hf = ch.toFloat()
        val cx = wf * cxFrac; val cy = hf * cyFrac
        val side = if (!landscape) wf else min(hf, wf * 0.52f)
        val artL = if (!landscape) 0f else (cx - side * 0.5f).coerceIn(0f, (wf - side).coerceAtLeast(0f))
        val artR = (artL + side).coerceAtMost(wf)
        val artT = (cy - side * 0.5f).coerceIn(0f, (hf - side).coerceAtLeast(0f))
        val artB = (artT + side).coerceAtMost(hf)

        val bc = Canvas(blurOut)
        val deep = tiers?.deep
        val mid = tiers?.mid
        val soft = tiers?.soft

        // Before the 3ms background blur finishes, avoid flashing an unblurred mirror: draw simple CLAMP center cover
        if (deep == null && mid == null) {
            val bw = src.width.toFloat(); val bh = src.height.toFloat()
            val sc = maxOf(side / bw, side / bh)
            val m = Matrix().apply { postScale(sc, sc); postTranslate(artL + (side - bw * sc) * 0.5f, artT + (side - bh * sc) * 0.5f) }
            val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            p.shader = BitmapShader(src, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply { setLocalMatrix(m) }
            bc.drawRect(0f, 0f, wf, hf, p)
            Canvas(sharpOut).drawBitmap(blurOut, 0f, 0f, null)
            return blurOut to sharpOut
        }

        // 1) Tier 0 (pure deep ambient wash in blurOut: ZERO recognizable shapes so expanding ArtView NEVER casts a double image!)
        drawEdgeStretched(bc, deep ?: mid ?: src, wf, hf, artL, artT, artR, artB)

        val axisLen = if (!landscape) hf else wf
        val startPos = (if (!landscape) artT else artL) / axisLen
        val endPos = (if (!landscape) artB else artR) / axisLen
        val tailLen = (1f - endPos).coerceAtLeast(0.01f)

        // Copy pure ambient wash to sharpOut, then layer mid + soft + crisp jacket ONLY on sharpOut
        val scCanvas = Canvas(sharpOut)
        scCanvas.drawBitmap(blurOut, 0f, 0f, null)

        // 2) Tier 1 (mid edge-stretched watercolor melt across jacket & deep into title/controls)
        if (mid != null && !mid.isRecycled) {
            val midTail1 = (endPos + tailLen * 0.36f).coerceAtMost(0.96f)
            val midTail2 = (endPos + tailLen * 0.72f).coerceAtMost(0.99f)
            val midEnd = (endPos + tailLen * 0.90f).coerceAtMost(1f)
            drawMaskedLayer(
                scCanvas, wf, hf, landscape,
                stops = intArrayOf(0xD8000000.toInt(), 0xFF000000.toInt(), 0xFF000000.toInt(), 0x9E000000.toInt(), 0x26000000, 0x00000000),
                pos = floatArrayOf(0f, startPos.coerceIn(0f, 0.45f), endPos.coerceIn(0.20f, 0.94f), midTail1, midTail2, midEnd),
            ) { c -> drawEdgeStretched(c, mid, wf, hf, artL, artT, artR, artB) }
        }

        // 3) Tier 2 (soft r=3 stretched melt right across top & bottom borders so petals/colors visibly stretch & dissolve)
        if (soft != null && !soft.isRecycled) {
            val softTail1 = (endPos + tailLen * 0.16f).coerceAtMost(0.96f)
            val softTail2 = (endPos + tailLen * 0.34f).coerceAtMost(0.98f)
            val softEnd = (endPos + tailLen * 0.48f).coerceAtMost(1f)
            drawMaskedLayer(
                scCanvas, wf, hf, landscape,
                stops = intArrayOf(0x38000000, 0xE6000000.toInt(), 0xFF000000.toInt(), 0x99000000.toInt(), 0x28000000, 0x00000000),
                pos = floatArrayOf(0f, startPos.coerceIn(0f, 0.45f), endPos.coerceIn(0.20f, 0.94f), softTail1, softTail2, softEnd),
            ) { c -> drawEdgeStretched(c, soft, wf, hf, artL, artT, artR, artB) }
        }

        // 4) Tier 3 (razor-sharp 1:1 jacket ONLY inside [artL..artR, artT..artB], softly feathered on ALL 4 SIDES into stretched borders!)
        val bw = src.width.toFloat(); val bh = src.height.toFloat()
        val sq = min(bw, bh)
        val sL = (bw - sq) * 0.5f; val sT = (bh - sq) * 0.5f
        val sideFrac = (side / axisLen).coerceAtLeast(0.10f)
        val inStart = (startPos + sideFrac * 0.08f).coerceAtMost(endPos - sideFrac * 0.20f)
        val outStart = (endPos - sideFrac * 0.15f).coerceAtLeast(inStart + 0.05f)
        val outMid = (endPos - sideFrac * 0.05f).coerceAtLeast(outStart + 0.02f)
        val hasLeadMargin = startPos > 0.008f
        val perpStops = intArrayOf(0x00000000, 0xFF000000.toInt(), 0xFF000000.toInt(), 0x00000000)
        val perpPos = floatArrayOf(0f, 0.07f, 0.93f, 1f)
        val perpMask = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
            shader = if (!landscape) LinearGradient(artL, 0f, artR, 0f, perpStops, perpPos, Shader.TileMode.CLAMP)
            else LinearGradient(0f, artT, 0f, artB, perpStops, perpPos, Shader.TileMode.CLAMP)
        }
        drawMaskedLayer(
            scCanvas, wf, hf, landscape,
            stops = if (hasLeadMargin) {
                intArrayOf(0x00000000, 0x00000000, 0xFF000000.toInt(), 0xFF000000.toInt(), 0x8C000000.toInt(), 0x00000000)
            } else {
                intArrayOf(0xFF000000.toInt(), 0xFF000000.toInt(), 0xFF000000.toInt(), 0x8C000000.toInt(), 0x00000000)
            },
            pos = if (hasLeadMargin) {
                floatArrayOf(0f, startPos, inStart, outStart, outMid, endPos)
            } else {
                floatArrayOf(0f, inStart, outStart, outMid, endPos)
            },
        ) { c ->
            val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            val sh = BitmapShader(src, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
            drawMappedStrip(c, sh, p, sL, sT, sL + sq, sT + sq, artL, artT, artR, artB, flipX = false, flipY = false)
            p.shader = null
            // Gentle 7% soft edge melt on perpendicular edges (L/R in Portrait, T/B in Landscape) into softBlur underneath
            c.drawRect(artL, artT, artR, artB, perpMask)
        }

        return blurOut to sharpOut
    }

    data class WidgetBox(val artL: Float, val artT: Float, val artR: Float, val artB: Float)

    /** Pure-Kotlin 1:1 artwork anchor box inside a horizontal widget surface (JVM unit-tested). */
    fun widgetBackdropBox(wf: Float, hf: Float, anchorLeft: Boolean): WidgetBox {
        val side = min(hf, wf * if (anchorLeft) 0.52f else 0.56f).coerceAtLeast(1f)
        val artL = if (anchorLeft) {
            // Align 1:1 square center with Player's Solid jacket slot (w * 0.44 capped by h) for sub-pixel melt parity
            val slotW = min(hf, wf * 0.44f)
            slotW * 0.5f - side * 0.5f
        } else {
            ((wf - side) * 0.5f).coerceIn(0f, (wf - side).coerceAtLeast(0f))
        }
        val artR = (artL + side).coerceAtMost(wf)
        val artT = ((hf - side) * 0.5f).coerceIn(0f, (hf - side).coerceAtLeast(0f))
        val artB = (artT + side).coerceAtMost(hf)
        return WidgetBox(artL, artT, artR, artB)
    }

    /** Pure-Kotlin C1-continuous smoothstep fade alpha stops (255 -> endAlpha), eliminating linear fade creases. */
    fun smoothstepFadeAlphas(steps: Int = 6, endAlphaFrac: Float = 0f): IntArray {
        val n = steps.coerceAtLeast(2)
        val endA = endAlphaFrac.coerceIn(0f, 1f)
        return IntArray(n) { i ->
            val t = i.toFloat() / (n - 1)
            val s = t * t * (3f - 2f * t)
            val a = 1f - s * (1f - endA)
            (a * 255f).roundToInt().coerceIn(0, 255)
        }
    }

    /** Builds matching white-alpha ARGB stops for [PorterDuff.Mode.DST_IN] smoothstep feathering. */
    fun smoothstepWhiteStops(steps: Int = 6, endAlphaFrac: Float = 0f): IntArray =
        smoothstepFadeAlphas(steps, endAlphaFrac).map { (it shl 24) or 0x00FFFFFF }.toIntArray()

    private fun vibrantCoverBlur(
        src: Bitmap,
        w: Int,
        h: Int,
        zoom: Float,
        sat: Float,
        radius: Int,
        biasX: Float = 0.5f,
    ): Bitmap? = try {
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        val bw = src.width.toFloat(); val bh = src.height.toFloat()
        val sc = maxOf(w / bw, h / bh) * zoom
        val m = Matrix().apply {
            postScale(sc, sc)
            postTranslate((w - bw * sc) * biasX, (h - bh * sc) * 0.5f)
        }
        val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
            if (sat != 1f) colorFilter = ColorMatrixColorFilter(ColorMatrix().apply { setSaturation(sat) })
        }
        c.drawBitmap(src, m, p)
        if (radius > 0) Blur.blur(out, radius, passes = 3)
        out
    } catch (_: Throwable) { null }

    /** Draws [src] center-cropped 1:1 into [dstL..dstR, dstT..dstB] with optional saturation boost. */
    private fun drawCenterCroppedRect(
        c: Canvas,
        src: Bitmap,
        dstL: Float,
        dstT: Float,
        dstR: Float,
        dstB: Float,
        sat: Float = 1f,
    ) {
        val dw = dstR - dstL; val dh = dstB - dstT
        if (dw <= 0.5f || dh <= 0.5f || src.isRecycled) return
        val bw = src.width.toFloat(); val bh = src.height.toFloat()
        val sc = maxOf(dw / bw, dh / bh)
        val m = Matrix().apply {
            postScale(sc, sc)
            postTranslate(dstL + (dw - bw * sc) * 0.5f, dstT + (dh - bh * sc) * 0.5f)
        }
        val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
            if (sat != 1f) colorFilter = ColorMatrixColorFilter(ColorMatrix().apply { setSaturation(sat) })
        }
        val save = c.save()
        c.clipRect(dstL, dstT, dstR, dstB)
        c.drawBitmap(src, m, p)
        c.restoreToCount(save)
    }

    /**
     * Composes a flagship Solid widget surface without 1D mirrored edge-stretching artifacts:
     * - [unifiedSolid] = true (Player with BOTH Jacket=Solid & Background=Solid): renders ONE seamless
     *   full-card optical composite — crisp 1:1 left artwork melting continuously through smoothstep
     *   f/1.2 bokeh layers (r=2 halo -> r=6 optical melt -> r=12 vibrant saturated color bloom) and a
     *   color-harmonized readability scrim on the right. Zero double-jacket seam, zero stretched stripes.
     * - [unifiedSolid] = false (Player with Material/Lean jacket, or 2x1 Controls): renders a silky,
     *   vibrant saturated two-tier optical bloom derived organically from the full artwork.
     */
    fun composeWidgetBackdrop(
        src: Bitmap,
        tiers: Tiers?,
        cw: Int,
        ch: Int,
        anchorLeft: Boolean,
        tintSeed: Int,
        unifiedSolid: Boolean = false,
    ): Bitmap? {
        if (src.isRecycled || cw <= 0 || ch <= 0) return null
        val out = try { Bitmap.createBitmap(cw, ch, Bitmap.Config.ARGB_8888) } catch (_: Throwable) { return null }
        val c = Canvas(out)
        val wf = cw.toFloat(); val hf = ch.toFloat()
        val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

        // Small proportional working sizes for velvety, banding-free optical blur
        val aspect = (wf / hf.coerceAtLeast(1f)).coerceIn(1f, 4.5f)
        val deepH = 72
        val deepW = (deepH * aspect).roundToInt().coerceIn(72, 220)
        val midH = 104
        val midW = (midH * aspect).roundToInt().coerceIn(104, 300)

        val deepBloom = vibrantCoverBlur(src, deepW, deepH, zoom = 1.32f, sat = 1.48f, radius = 11, biasX = if (anchorLeft) 0.38f else 0.50f)
        val midBokeh = vibrantCoverBlur(src, midW, midH, zoom = 1.16f, sat = 1.24f, radius = 5, biasX = if (anchorLeft) 0.25f else 0.50f)

        try {
            // 1) Base layer: lush, saturated atmospheric color cloud spanning the entire card (ZERO 1D stretch!)
            if (deepBloom != null) {
                c.drawBitmap(deepBloom, null, RectF(0f, 0f, wf, hf), p)
            } else {
                drawCenterCroppedRect(c, src, 0f, 0f, wf, hf, sat = 1.35f)
            }

            val s = Scheme.solid(tintSeed, dark = true)
            val solidMid = ColorMath.blend(s.surface, s.primaryContainer, 0.28f)
            val solidBot = ColorMath.blend(s.surfaceContainerLowest, s.primaryContainer, 0.22f)

            if (unifiedSolid && anchorLeft) {
                // Unified Jacket=Solid + Background=Solid masterpiece!
                val artSpan = min(hf, wf * 0.50f)
                val endFrac = (artSpan / wf).coerceIn(0.24f, 0.54f)

                // Softly ground the deep ambient base on the right before optical layers so colors feel deep & luminous
                p.shader = LinearGradient(
                    0f, 0f, wf, 0f,
                    intArrayOf(
                        0x00000000,
                        ColorMath.withAlpha(solidMid, 0.26f),
                        ColorMath.withAlpha(solidBot, 0.54f),
                    ),
                    floatArrayOf(0f, (endFrac + 0.16f).coerceAtMost(0.84f), 1f),
                    Shader.TileMode.CLAMP,
                )
                c.drawRect(0f, 0f, wf, hf, p)
                p.shader = null

                // 2) Mid optical bokeh layer melting smoothly rightward across the transition (smoothstep C1 falloff)
                if (midBokeh != null) {
                    val mStart = (endFrac * 0.40f).coerceIn(0.08f, 0.35f)
                    val mEnd = (endFrac + 0.34f).coerceAtMost(0.94f)
                    val mStops = smoothstepFadeAlphas(6).map { (it shl 24) }.toIntArray()
                    val mPos = FloatArray(6) { i -> mStart + (mEnd - mStart) * (i / 5f) }
                    drawMaskedLayer(c, wf, hf, isL = true, stops = intArrayOf(0xFF000000.toInt()) + mStops, pos = floatArrayOf(0f) + mPos) { lc ->
                        lc.drawBitmap(midBokeh, null, RectF(0f, 0f, wf, hf), Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
                    }
                }

                // 3) Near-focus soft optical halo (r=2) bridging sharp jacket into mid bokeh with zero hard edge
                val softH = 140
                val softHalo = vibrantCoverBlur(src, softH, softH, zoom = 1.0f, sat = 1.08f, radius = 2)
                if (softHalo != null) {
                    try {
                        val haloR = (artSpan * 1.14f).coerceAtMost(wf * 0.72f)
                        val hStart = (artSpan * 0.50f / wf).coerceIn(0.10f, 0.45f)
                        val hEnd = (haloR / wf).coerceIn(hStart + 0.08f, 0.80f)
                        val hStops = smoothstepFadeAlphas(6).map { (it shl 24) }.toIntArray()
                        val hPos = FloatArray(6) { i -> hStart + (hEnd - hStart) * (i / 5f) }
                        drawMaskedLayer(c, wf, hf, isL = true, stops = intArrayOf(0xFF000000.toInt()) + hStops, pos = floatArrayOf(0f) + hPos) { lc ->
                            drawCenterCroppedRect(lc, softHalo, 0f, 0f, haloR, hf)
                        }
                    } finally {
                        if (!softHalo.isRecycled) softHalo.recycle()
                    }
                }

                // 4) Razor-sharp 1:1 foreground artwork dissolving out via C1 smoothstep S-curve (zero linear crease!)
                val fStart = (artSpan * 0.44f / wf).coerceIn(0.08f, 0.40f)
                val fEnd = (artSpan * 0.98f / wf).coerceIn(fStart + 0.08f, 0.62f)
                val fStops = smoothstepFadeAlphas(6).map { (it shl 24) }.toIntArray()
                val fPos = FloatArray(6) { i -> fStart + (fEnd - fStart) * (i / 5f) }
                drawMaskedLayer(c, wf, hf, isL = true, stops = intArrayOf(0xFF000000.toInt()) + fStops, pos = floatArrayOf(0f) + fPos) { lc ->
                    drawCenterCroppedRect(lc, src, 0f, 0f, artSpan, hf)
                }

                // 5) Harmonized readability scrim ONLY on right text/controls side (left artwork stays 100% pure & vivid!)
                val clearEnd = (endFrac * 0.68f).coerceIn(0.14f, 0.38f)
                val midStop = (endFrac + (1f - endFrac) * 0.24f).coerceIn(clearEnd + 0.12f, 0.78f)
                p.shader = LinearGradient(
                    0f, 0f, wf, 0f,
                    intArrayOf(
                        0x00000000,
                        0x00000000,
                        ColorMath.withAlpha(solidMid, 0.44f),
                        ColorMath.withAlpha(solidBot, 0.68f),
                    ),
                    floatArrayOf(0f, clearEnd, midStop, 1f),
                    Shader.TileMode.CLAMP,
                )
                c.drawRect(0f, 0f, wf, hf, p)
                p.shader = null
            } else if (anchorLeft) {
                // Player card with Material/Lean jacket on top of Solid background: silky luminous two-tier bloom
                if (midBokeh != null) {
                    val mStops = smoothstepFadeAlphas(6).map { ((it * 0.68f).roundToInt() shl 24) }.toIntArray()
                    val mPos = FloatArray(6) { i -> 0.18f + 0.66f * (i / 5f) }
                    drawMaskedLayer(c, wf, hf, isL = true, stops = intArrayOf(0xAD000000.toInt()) + mStops, pos = floatArrayOf(0f) + mPos) { lc ->
                        lc.drawBitmap(midBokeh, null, RectF(0f, 0f, wf, hf), Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
                    }
                }
                p.shader = LinearGradient(
                    0f, 0f, wf, 0f,
                    intArrayOf(
                        ColorMath.withAlpha(solidMid, 0.16f),
                        ColorMath.withAlpha(solidMid, 0.42f),
                        ColorMath.withAlpha(solidBot, 0.66f),
                    ),
                    floatArrayOf(0f, 0.52f, 1f),
                    Shader.TileMode.CLAMP,
                )
                c.drawRect(0f, 0f, wf, hf, p)
                p.shader = null
            } else {
                // 2x1 Controls: organic centered optical bokeh bloom (ZERO horizontal strip stretch!)
                if (midBokeh != null) {
                    drawMaskedLayer(
                        c, wf, hf, isL = true,
                        stops = intArrayOf(0x30000000, 0xB8000000.toInt(), 0xD4000000.toInt(), 0xB8000000.toInt(), 0x30000000),
                        pos = floatArrayOf(0f, 0.22f, 0.50f, 0.78f, 1f),
                    ) { lc ->
                        lc.drawBitmap(midBokeh, null, RectF(0f, 0f, wf, hf), Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
                    }
                }
                p.shader = LinearGradient(
                    0f, 0f, 0f, hf,
                    intArrayOf(
                        ColorMath.withAlpha(solidMid, 0.22f),
                        ColorMath.withAlpha(solidMid, 0.34f),
                        ColorMath.withAlpha(solidBot, 0.52f),
                    ),
                    floatArrayOf(0f, 0.50f, 1f),
                    Shader.TileMode.CLAMP,
                )
                c.drawRect(0f, 0f, wf, hf, p)
                p.shader = null
            }
        } finally {
            deepBloom?.let { if (!it.isRecycled) it.recycle() }
            midBokeh?.let { if (!it.isRecycled) it.recycle() }
        }
        return out
    }
}

/**
 * Unified sparse architectural dot-field backdrop shared by BOTH App-wide "Everything" theme and Now Playing "Everything" Jacket theme.
 * STEP_DP = 60dp (~3x wider than the previous 18-20dp grid, leaving 2 dot slots open between every dot; 6 symmetric columns on 360dp).
 * Uses a single repeating BitmapShader tile so drawing costs one rect call even on Android 4.0 ICS.
 */
object NothingDotField {
    const val STEP_DP = 60f
    const val DOT_RADIUS_DP = 0.95f
    private var tileDark: Bitmap? = null
    private var tileLight: Bitmap? = null
    private var shaderDark: BitmapShader? = null
    private var shaderLight: BitmapShader? = null
    private var cachedStepPx = 0
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    private fun shader(dark: Boolean): BitmapShader? {
        val step = dp(STEP_DP).coerceAtLeast(24)
        if (cachedStepPx != step) {
            cachedStepPx = step
            tileDark?.recycle(); tileDark = null; shaderDark = null
            tileLight?.recycle(); tileLight = null; shaderLight = null
        }
        val existing = if (dark) shaderDark else shaderLight
        if (existing != null) return existing
        val bmp = try { Bitmap.createBitmap(step, step, Bitmap.Config.ARGB_8888) } catch (_: Throwable) { return null }
        val c = Canvas(bmp)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (dark) ColorMath.withAlpha(0xFFFFFFFF.toInt(), 0.24f) else ColorMath.withAlpha(0xFF000000.toInt(), 0.18f)
        }
        val r = dpf(DOT_RADIUS_DP).coerceAtLeast(1.0f)
        c.drawCircle(step * 0.5f, step * 0.5f, r, p)
        val sh = BitmapShader(bmp, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
        if (dark) { tileDark = bmp; shaderDark = sh } else { tileLight = bmp; shaderLight = sh }
        return sh
    }

    fun draw(canvas: Canvas, w: Float, h: Float, dark: Boolean, strength: Float) {
        val a = strength.coerceIn(0f, 1f)
        if (a <= 0.01f || w <= 1f || h <= 1f) return
        val sh = shader(dark) ?: return
        paint.shader = sh
        paint.alpha = (a * 255f).roundToInt().coerceIn(0, 255)
        canvas.drawRect(0f, 0f, w, h, paint)
    }
}

/**
 * Nothing OS gentle blurred + ultra-fine 1px subtle grain backdrop renderer for Everything Jacket theme.
 * - Dark mode ("暗め"): smooth natural blur graded deep dark (lum ~ 3..82 / 255) so white controls & #0E0E0E modules pop cleanly.
 * - Light mode ("ライトテーマなら明るめ"): smooth natural blur graded bright airy pastel-light (lum ~ 188..244 / 255) for crisp dark ink.
 * - Grain ("粒子を小さく・普通にぼかしかけて若干粒子化"): ZERO low-res baked blotches; 100% 1:1 native physical-pixel (1px = 1 screen pixel) subtle micro-grain.
 */
object NothingAtmosphere {
    const val TILE_SIZE = 256
    const val FROST_SIZE = 160
    private var grainBmp: Bitmap? = null
    private var grainShader: BitmapShader? = null
    private val veilPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    // FILTER_BITMAP_FLAG intentionally OFF + no scale matrix -> 1 texel == 1 physical OLED pixel (smallest possible razor-fine grain!)
    private val grainPaint = Paint()
    private var cachedVeilTop = -1f
    private var cachedVeilBot = -1f
    private var cachedVeilBucket = -1
    private var cachedVeilHasFrost = false
    private var cachedVeilDark = true
    private var veilGrad: LinearGradient? = null

    /**
     * Pure-Kotlin smooth normal blur + dark/light tone grading (unit-tested on JVM).
     * Zero low-res jitter/noise so upscaling never creates magnified blotches.
     */
    fun frostedGlassPixels(srcPx: IntArray, w: Int, h: Int, dark: Boolean = true): IntArray {
        val n = w * h
        if (n <= 0 || srcPx.size < n) return IntArray(0)
        val blurred = srcPx.copyOf(n)
        val tmp = IntArray(n)
        val rad = (min(w, h) * 0.088f).roundToInt().coerceAtLeast(4)
        Blur.blurPixels(blurred, tmp, w, h, rad, passes = 3)
        return gradeBlurredPixels(blurred, n, dark)
    }

    internal fun gradeBlurredPixels(blurred: IntArray, n: Int, dark: Boolean): IntArray {
        var minL = 255f
        var maxL = 0f
        for (i in 0 until n) {
            val p = blurred[i]
            val r = (p ushr 16) and 0xFF; val g = (p ushr 8) and 0xFF; val b = p and 0xFF
            val lum = 0.299f * r + 0.587f * g + 0.114f * b
            if (lum < minL) minL = lum
            if (lum > maxL) maxL = lum
        }
        val spanL = (maxL - minL).coerceAtLeast(20f)
        val out = IntArray(n)
        for (i in 0 until n) {
            val p = blurred[i]
            var r = ((p ushr 16) and 0xFF).toFloat()
            var g = ((p ushr 8) and 0xFF).toFloat()
            var b = (p and 0xFF).toFloat()
            val lum = 0.299f * r + 0.587f * g + 0.114f * b
            val normT = ((lum - minL) / spanL).coerceIn(0f, 1f)
            val absT = (lum / 255f).coerceIn(0f, 1f)
            val t = (normT * 0.62f + absT * 0.38f).coerceIn(0f, 1f)
            val smooth = t * t * (3f - 2f * t)

            if (dark) {
                // Darker Everything dark-mode grading: deep #030304 shadows -> moody ~82/255 soft highlights
                r = lum + (r - lum) * 0.82f
                g = lum + (g - lum) * 0.82f
                b = lum + (b - lum) * 0.82f
                val curved = smooth * kotlin.math.sqrt(smooth.toDouble()).toFloat()
                val targetLum = 2.5f + curved * 79.5f
                val gain = targetLum / lum.coerceAtLeast(1.5f)
                val nr = (r * gain + 1.5f).roundToInt().coerceIn(0, 118)
                val ng = (g * gain + 1.5f).roundToInt().coerceIn(0, 118)
                val nb = (b * gain + 2.0f).roundToInt().coerceIn(0, 122)
                out[i] = (0xFF shl 24) or (nr shl 16) or (ng shl 8) or nb
            } else {
                // Bright Everything light-mode grading: soft airy #BCBEC4..#F5F5F7 pastel frosted wash
                r = lum + (r - lum) * 0.72f
                g = lum + (g - lum) * 0.72f
                b = lum + (b - lum) * 0.72f
                val targetLum = 186.0f + smooth * 56.0f // [186..242]
                // Blend jacket tint gently into crisp bright paper #F4F4F6
                val tintMix = 0.28f
                val base = targetLum
                val nr = (base * (1f - tintMix) + (175f + r * 0.30f) * tintMix).roundToInt().coerceIn(168, 246)
                val ng = (base * (1f - tintMix) + (175f + g * 0.30f) * tintMix).roundToInt().coerceIn(168, 246)
                val nb = (base * (1f - tintMix) + (177f + b * 0.30f) * tintMix).roundToInt().coerceIn(170, 248)
                out[i] = (0xFF shl 24) or (nr shl 16) or (ng shl 8) or nb
            }
        }
        return out
    }

    /** Generates BOTH dark-mode and light-mode smoothly blurred backdrops from one shared blur pass (~2ms off-thread). */
    fun frostedBackdropPair(src: Bitmap, size: Int = FROST_SIZE): Pair<Bitmap, Bitmap>? = try {
        if (src.isRecycled) null else {
            val small = Bitmap.createScaledBitmap(src, size, size, true)
            val n = size * size
            val px = IntArray(n)
            small.getPixels(px, 0, size, 0, 0, size, size)
            if (small !== src) small.recycle()
            val tmp = IntArray(n)
            val rad = (size * 0.088f).roundToInt().coerceAtLeast(4)
            Blur.blurPixels(px, tmp, size, size, rad, passes = 3)
            val darkPx = gradeBlurredPixels(px, n, dark = true)
            val lightPx = gradeBlurredPixels(px, n, dark = false)
            val darkBmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888).apply { setPixels(darkPx, 0, size, 0, 0, size, size) }
            val lightBmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888).apply { setPixels(lightPx, 0, size, 0, 0, size, size) }
            darkBmp to lightBmp
        }
    } catch (_: Throwable) { null }

    fun frostedBackdrop(src: Bitmap, size: Int = FROST_SIZE, dark: Boolean = true): Bitmap? = try {
        if (src.isRecycled) null else {
            val small = Bitmap.createScaledBitmap(src, size, size, true)
            val px = IntArray(size * size)
            small.getPixels(px, 0, size, 0, 0, size, size)
            if (small !== src) small.recycle()
            val graded = frostedGlassPixels(px, size, size, dark)
            Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888).apply { setPixels(graded, 0, size, 0, 0, size, size) }
        }
    } catch (_: Throwable) { null }

    /**
     * Uncorrelated 1-physical-pixel subtle micro-grain ("若干粒子化"):
     * ZERO neighbor clumping and ZERO scale magnification -> smallest possible crisp 1px grain on screen.
     */
    fun generateGrainPixels(size: Int = TILE_SIZE): IntArray {
        val n = size * size
        val out = IntArray(n)
        var state = 0x4E544847_31505847L // "NTHG1PXG"
        fun nextUnit(): Float {
            state += -0x61c8864680b583ebL
            var z = state
            z = (z xor (z ushr 30)) * -0x40a7b892e31b1a47L
            z = (z xor (z ushr 27)) * -0x6b2fb644ecceee15L
            z = z xor (z ushr 31)
            return ((z ushr 40).toInt() / 8388607.5f) - 1f
        }
        for (i in 0 until n) {
            val v = ((nextUnit() + nextUnit() + nextUnit()) * 0.57735f).coerceIn(-1.4f, 1.4f)
            if (v >= 0f) {
                val a = (v * 0.032f * 255f).toInt().coerceIn(0, 11)
                out[i] = (a shl 24) or 0x00FFFFFF
            } else {
                val a = (-v * 0.040f * 255f).toInt().coerceIn(0, 14)
                out[i] = (a shl 24)
            }
        }
        return out
    }

    private fun ensureGrainShader(): BitmapShader? {
        var sh = grainShader
        if (sh == null) {
            val bmp = try { Bitmap.createBitmap(TILE_SIZE, TILE_SIZE, Bitmap.Config.ARGB_8888) } catch (_: Throwable) { return null }
            val px = generateGrainPixels(TILE_SIZE)
            bmp.setPixels(px, 0, TILE_SIZE, 0, 0, TILE_SIZE, TILE_SIZE)
            sh = BitmapShader(bmp, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
            grainBmp = bmp
            grainShader = sh
        }
        return sh
    }

    fun draw(
        canvas: Canvas,
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        strength: Float,
        fallbackGlow: Boolean = false,
        hasFrostedBitmap: Boolean = false,
        dark: Boolean = true,
    ) {
        val a = strength.coerceIn(0f, 1f)
        val w = right - left
        val h = bottom - top
        if (a <= 0.01f || w <= 1f || h <= 1f) return

        if (fallbackGlow) {
            veilPaint.shader = null
            veilPaint.color = ColorMath.withAlpha(if (dark) 0xFF070809.toInt() else 0xFFF2F2F4.toInt(), a)
            canvas.drawRect(left, top, right, bottom, veilPaint)

            val r1 = min(w, h) * 0.80f
            glowPaint.shader = RadialGradient(
                left + w * 0.58f, top + h * 0.34f, r1.coerceAtLeast(1f),
                intArrayOf(ColorMath.withAlpha(if (dark) 0xFF3E4148.toInt() else 0xFFFFFFFF.toInt(), (if (dark) 0.45f else 0.78f) * a), 0x00000000),
                floatArrayOf(0f, 1f),
                Shader.TileMode.CLAMP,
            )
            canvas.drawRect(left, top, right, bottom, glowPaint)

            val r2 = min(w, h) * 0.72f
            glowPaint.shader = RadialGradient(
                left + w * 0.44f, top + h * 0.84f, r2.coerceAtLeast(1f),
                intArrayOf(ColorMath.withAlpha(if (dark) 0xFF242830.toInt() else 0xFFDFE1E6.toInt(), (if (dark) 0.42f else 0.65f) * a), 0x00000000),
                floatArrayOf(0f, 1f),
                Shader.TileMode.CLAMP,
            )
            canvas.drawRect(left, top, right, bottom, glowPaint)
            glowPaint.shader = null
        }

        val bucket = (a * 100f).roundToInt()
        if (veilGrad == null || kotlin.math.abs(top - cachedVeilTop) > 0.5f || kotlin.math.abs(bottom - cachedVeilBot) > 0.5f ||
            bucket != cachedVeilBucket || hasFrostedBitmap != cachedVeilHasFrost || dark != cachedVeilDark
        ) {
            cachedVeilTop = top; cachedVeilBot = bottom; cachedVeilBucket = bucket
            cachedVeilHasFrost = hasFrostedBitmap; cachedVeilDark = dark
            val veilBase = if (dark) 0xFF000000.toInt() else 0xFFF4F4F6.toInt()
            val c0 = ColorMath.withAlpha(veilBase, (if (hasFrostedBitmap) (if (dark) 0.34f else 0.24f) else (if (dark) 0.66f else 0.74f)) * a)
            val c1 = ColorMath.withAlpha(veilBase, (if (hasFrostedBitmap) (if (dark) 0.14f else 0.06f) else (if (dark) 0.50f else 0.62f)) * a)
            val c2 = ColorMath.withAlpha(veilBase, (if (hasFrostedBitmap) (if (dark) 0.18f else 0.10f) else (if (dark) 0.54f else 0.66f)) * a)
            val c3 = ColorMath.withAlpha(veilBase, (if (hasFrostedBitmap) (if (dark) 0.44f else 0.32f) else (if (dark) 0.72f else 0.80f)) * a)
            veilGrad = LinearGradient(0f, top, 0f, bottom, intArrayOf(c0, c1, c2, c3), floatArrayOf(0f, 0.34f, 0.70f, 1f), Shader.TileMode.CLAMP)
        }
        veilPaint.shader = veilGrad
        canvas.drawRect(left, top, right, bottom, veilPaint)
        veilPaint.shader = null

        // Subtle 1:1 native physical-pixel micro-grain ("若干粒子化")
        val sh = ensureGrainShader()
        if (sh != null) {
            grainPaint.shader = sh
            grainPaint.alpha = (a * 255f).roundToInt().coerceIn(0, 255)
            canvas.drawRect(left, top, right, bottom, grainPaint)
        }
    }
}

/** Root screen container that smoothly fades in the Nothing sparse dot field behind cards when Everything theme is active. */
open class NothingCanvasFrame(ctx: Context) : FrameLayout(ctx) {
    init { setWillNotDraw(false) }
    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val evP = Theme.everythingAppP
        if (evP > 0.01f) {
            NothingDotField.draw(canvas, width.toFloat(), height.toFloat(), Theme.scheme.dark, evP)
        }
    }
}
