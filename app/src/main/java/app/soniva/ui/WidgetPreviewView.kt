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
import android.graphics.RectF
import android.graphics.Shader
import android.text.TextPaint
import android.text.TextUtils
import android.view.MotionEvent
import android.view.View
import app.soniva.PlayerTheme
import app.soniva.Prefs
import app.soniva.player.PState
import app.soniva.player.Player
import app.soniva.widget.JacketWidget
import app.soniva.widget.JacketWidgetMath
import app.soniva.widget.VinylDiscRenderer
import app.soniva.widget.WidgetConfig
import app.soniva.widget.WidgetKind
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/** Pure-Kotlin widget preview geometry, theme-blend math & spring specs (JVM unit-tested). */
object WidgetPreviewMath {
    data class BoundsSpec(val wDp: Float, val hDp: Float)

    fun targetBounds(kind: WidgetKind, playerBarMode: Boolean): BoundsSpec = when (kind) {
        WidgetKind.JACKET -> BoundsSpec(160f, 160f)
        WidgetKind.PLAYER -> if (playerBarMode) BoundsSpec(320f, 92f) else BoundsSpec(320f, 160f)
        WidgetKind.CONTROLS -> BoundsSpec(188f, 88f)
        WidgetKind.RECORD -> BoundsSpec(160f, 160f)
    }

    /** Background surface corner radius: smoothly morphs between rounded card/square and full pill/circle. */
    fun surfaceCornerRadius(w: Float, h: Float, chipP: Float, jacketW: Float, unit: Float): Float {
        val cardRad = lerp(24f * unit, min(w, h) * 0.22f, jacketW.coerceIn(0f, 1f))
        val chipRad = min(w, h) * 0.5f
        return lerp(cardRad, chipRad, chipP.coerceIn(0f, 1f))
    }

    /** Jacket inner inset ratio across Material / Solid / Lean × card/chip × background on/off. */
    fun jacketInsetFrac(
        solidW: Float,
        leanW: Float,
        chipP: Float,
        bgP: Float,
        jacketW: Float,
    ): Float {
        val chip = chipP.coerceIn(0f, 1f)
        val bg = bgP.coerceIn(0f, 1f)
        val jw = jacketW.coerceIn(0f, 1f)
        val baseFrame = 0.07f * bg * jw * (1f - solidW)
        val leanInset = lerp(0f, 0.14f, chip) * leanW
        return (baseFrame + leanInset).coerceIn(0f, 0.24f)
    }

    /** Jacket corner radius ratio relative to jacket height across Material / Solid / Lean × card/chip. */
    fun jacketCornerFrac(solidW: Float, leanW: Float, chipP: Float): Float {
        val nonLean = (1f - leanW).coerceIn(0f, 1f)
        val roundBase = lerp(0.125f, 0.50f, chipP.coerceIn(0f, 1f))
        return (roundBase * nonLean + 0f * solidW).coerceIn(0f, 0.5f)
    }

    /** Theme-matched spring physics matching [PlayerThemePreviewView]. */
    fun artSpringSpec(theme: Int): SpringSpec = when (theme) {
        PlayerTheme.SOLID -> SpringSpec(140f, 0.98f)
        PlayerTheme.LEAN -> SpringSpec(210f, 0.94f)
        PlayerTheme.EVERYTHING -> SpringSpec(240f, 0.92f)
        else -> SpringSpec(180f, 0.94f)
    }

    fun ctrlSpringSpec(theme: Int): SpringSpec = when (theme) {
        PlayerTheme.SOLID -> SpringSpec(145f, 0.96f)
        PlayerTheme.LEAN -> SpringSpec(215f, 0.94f)
        PlayerTheme.EVERYTHING -> SpringSpec(255f, 0.88f)
        else -> SpringSpec(265f, 0.58f)
    }
}

/**
 * Spring-animated live Canvas preview for Home Screen Widgets — floats cleanly directly over the settings
 * surface with zero backdrop box (identical to [PlayerThemePreviewView] in "外観とテーマ").
 */
@SuppressLint("ViewConstructor")
class WidgetPreviewView(
    ctx: Context,
    initialKind: WidgetKind,
    initialCfg: WidgetConfig,
) : View(ctx) {

    private var kind: WidgetKind = initialKind
    private var cfg: WidgetConfig = initialCfg
    private var playerBarMode: Boolean = false

    // Dimensions & layout mode springs
    private val initBounds = WidgetPreviewMath.targetBounds(initialKind, false)
    private var boxW = initBounds.wDp
    private var boxH = initBounds.hDp
    private var jacketW = if (initialKind == WidgetKind.JACKET) 1f else 0f
    private var playerW = if (initialKind == WidgetKind.PLAYER) 1f else 0f
    private var controlsW = if (initialKind == WidgetKind.CONTROLS) 1f else 0f
    private var recordW = if (initialKind == WidgetKind.RECORD) 1f else 0f
    private var barModeP = 0f

    private val boxWSpring = Spring(boxW, Motion.liquid) { v -> boxW = v.coerceAtLeast(48f); invalidate() }
    private val boxHSpring = Spring(boxH, Motion.liquid) { v -> boxH = v.coerceAtLeast(48f); invalidate() }
    private val jacketWSpring = Spring(jacketW, Motion.liquid) { v -> jacketW = v.coerceIn(0f, 1f); invalidate() }
    private val playerWSpring = Spring(playerW, Motion.liquid) { v -> playerW = v.coerceIn(0f, 1f); invalidate() }
    private val controlsWSpring = Spring(controlsW, Motion.liquid) { v -> controlsW = v.coerceIn(0f, 1f); invalidate() }
    private val recordWSpring = Spring(recordW, Motion.liquid) { v -> recordW = v.coerceIn(0f, 1f); syncTicker(); invalidate() }
    private val barModeSpring = Spring(0f, Motion.liquid) { v -> barModeP = v.coerceIn(0f, 1f); invalidate() }

    // Setting springs (Background ON/OFF, Card <-> Chip, Record Needle, Idle Scroll)
    private var bgP = if (initialCfg.bg) 1f else 0f
    private var chipP = if (initialCfg.bg && initialCfg.chip) 1f else 0f
    private var needleP = if (initialCfg.bg && initialCfg.needle) 1f else 0f
    private var slidesP = if (initialCfg.slides) 1f else 0f
    private val bgSpring = Spring(bgP, Motion.spatialDefault) { v -> bgP = v.coerceIn(0f, 1f); invalidate() }
    private val chipSpring = Spring(chipP, Motion.liquid) { v -> chipP = v.coerceIn(0f, 1f); invalidate() }
    private val needleSpring = Spring(needleP, Motion.spatialDefault) { v -> needleP = v.coerceIn(0f, 1f); invalidate() }
    private val slidesSpring = Spring(slidesP, Motion.effectsDefault) { v -> slidesP = v.coerceIn(0f, 1f); syncTicker(); invalidate() }

    private fun effArt(k: WidgetKind, c: WidgetConfig): Int = JacketWidgetMath.effectiveArtTheme(k, c.art, Prefs.playerArtTheme)
    private fun effCtrl(c: WidgetConfig): Int = if (c.ctrl >= 0) c.ctrl else Prefs.playerCtrlTheme
    private fun effBg(k: WidgetKind, c: WidgetConfig): Int = JacketWidgetMath.effectiveBgTheme(k, c.bgTheme, Prefs.playerArtTheme)

    // Background theme springs (Material / Solid / Everything — 4x2 Player & 2x1 Controls)
    private var solidBgP = if (effBg(initialKind, initialCfg) == PlayerTheme.SOLID) 1f else 0f
    private var evBgP = if (effBg(initialKind, initialCfg) == PlayerTheme.EVERYTHING) 1f else 0f
    private val solidBgSpring = Spring(solidBgP, Motion.liquid) { v -> solidBgP = v.coerceIn(0f, 1f); invalidate() }
    private val evBgSpring = Spring(evBgP, Motion.liquid) { v -> evBgP = v.coerceIn(0f, 1f); invalidate() }

    // Artwork theme springs (Material / Solid / Lean; Everything removed from jackets, Solid removed from 2x2)
    private var solidArtP = if (effArt(initialKind, initialCfg) == PlayerTheme.SOLID) 1f else 0f
    private var leanArtP = if (effArt(initialKind, initialCfg) == PlayerTheme.LEAN) 1f else 0f
    private var artFxP = 1f

    // 4-way Control theme springs (Material / Solid / Lean / Everything)
    private var solidCtrlP = if (effCtrl(initialCfg) == PlayerTheme.SOLID) 1f else 0f
    private var leanCtrlP = if (effCtrl(initialCfg) == PlayerTheme.LEAN) 1f else 0f
    private var evCtrlP = if (effCtrl(initialCfg) == PlayerTheme.EVERYTHING) 1f else 0f
    private var ctrlFxP = 1f

    private val solidArtSpring = Spring(solidArtP, Motion.liquid) { v -> solidArtP = v.coerceIn(0f, 1f); invalidate() }
    private val leanArtSpring = Spring(leanArtP, Motion.liquid) { v -> leanArtP = v.coerceIn(0f, 1f); invalidate() }
    private val artFxSpring = Spring(1f, Motion.effectsSlow) { v -> artFxP = v.coerceIn(0f, 1f); invalidate() }

    private val solidCtrlSpring = Spring(solidCtrlP, Motion.liquid) { v -> solidCtrlP = v.coerceIn(0f, 1f); invalidate() }
    private val leanCtrlSpring = Spring(leanCtrlP, Motion.liquid) { v -> leanCtrlP = v.coerceIn(0f, 1f); invalidate() }
    private val evCtrlSpring = Spring(evCtrlP, Motion.liquid) { v -> evCtrlP = v.coerceIn(0f, 1f); invalidate() }
    private val ctrlFxSpring = Spring(1f, Motion.effectsSlow) { v -> ctrlFxP = v.coerceIn(0f, 1f); invalidate() }

    // Smooth color transition when system/app theme or seed changes
    private var fromColors = JacketWidget.previewColors(ctx)
    private var toColors = fromColors
    private var curColors = fromColors
    private val colorSpring = Spring(1f, Motion.effectsSlow) { t ->
        val p = t.coerceIn(0f, 1f)
        curColors = List(5) { i -> ColorMath.blend(fromColors[i], toColors[i], p) }
        invalidate()
    }

    // Bottom-right compact "4x2 / 4x1" toggle pill visible only for PLAYER widget
    private val rowToggleRect = RectF()
    private var rowTogglePress = 1f
    private val rowTogglePressSpring = Spring(1f, Motion.spatialFast) { v -> rowTogglePress = v; invalidate() }
    private var pressingToggle = false

    // Live idle jacket carousel + live spinning vinyl animation
    private var tickerOn = false
    private var slideHoldSec = 0f
    private var slideIdx = 0
    private var slidePrevIdx = 0
    private var slideTransP = 1f
    private val slideTransSpring = Spring(1f, Motion.liquid) { v -> slideTransP = v.coerceIn(0f, 1f); invalidate() }
    private var previewSlidesNudgeSec = 0f
    private var recordAngleDeg = 0f
    private var recordSpinVel = 0f

    private val tick: (Float) -> Boolean = { dt ->
        val wantSlides = slidesP > 0.05f && (jacketW + playerW) > 0.15f && (isIdleNow() || previewSlidesNudgeSec > 0f)
        val wantRecord = recordW > 0.05f
        if (!isShown || (!wantSlides && !wantRecord)) {
            tickerOn = false
            false
        } else {
            val cdt = dt.coerceIn(0.001f, 0.08f)
            if (wantSlides) {
                if (previewSlidesNudgeSec > 0f) previewSlidesNudgeSec = (previewSlidesNudgeSec - cdt).coerceAtLeast(0f)
                slideHoldSec += cdt
                if (slideHoldSec >= 2.2f) {
                    slideHoldSec = 0f
                    val count = slideCount()
                    if (count > 1) {
                        slidePrevIdx = slideIdx % count
                        slideIdx = (slideIdx + 1) % count
                        slideTransP = 0f
                        slideTransSpring.snapTo(0f)
                        slideTransSpring.animateTo(1f, if (solidArtP > 0.5f) Motion.effectsSlow else Motion.liquid)
                    }
                }
            }
            if (wantRecord) {
                val targetVel = (360f / (JacketWidgetMath.RECORD_SPIN_FRAMES * JacketWidgetMath.RECORD_FLIP_MS / 1000f)) * recordW
                recordSpinVel += (targetVel - recordSpinVel) * (cdt * 6f).coerceIn(0f, 1f)
                recordAngleDeg = (recordAngleDeg + recordSpinVel * cdt) % 360f
            }
            invalidate()
            true
        }
    }

    private val redrawCb: () -> Unit = {
        refreshTheme(animate = true)
        syncTicker()
        invalidate()
    }

    // Reusable drawing objects (zero per-frame allocs)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bmpPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val maskPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN) }
    private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val widgetRect = RectF()
    private val tmpRect = RectF()
    private val jacketDstRect = RectF()
    private val jacketLocalRect = RectF()
    private val clipPath = Path()
    private val jacketClipPath = Path()
    private val mtx = Matrix()
    private val sampleArtColors = intArrayOf(0xFF4A5D8F.toInt(), 0xFF7B4E6E.toInt(), 0xFF3E6B64.toInt(), 0xFF8C5D3C.toInt())

    // Reusable offscreen jacket buffer for Solid right-edge fade (ZERO canvas.saveLayer() in onDraw!)
    private var jacketBuf: Bitmap? = null
    private var jacketBufCanvas: Canvas? = null

    // Cached SolidBleed fallback backdrops for idle preview (separate ambient & unified slots so crossfades allocate 0 bitmaps!)
    private var idleAmbientKey: Int = 0
    private var idleAmbientSrc: Bitmap? = null
    private var idleAmbientBmp: Bitmap? = null
    private var idleUnifiedKey: Int = 0
    private var idleUnifiedSrc: Bitmap? = null
    private var idleUnifiedBmp: Bitmap? = null

    // Cached preview vinyl artwork fallback when idle (so the settings preview always demonstrates a jacket printed onto a record)
    private var synthRecordKey: Int = 0
    private var synthRecordBmp: Bitmap? = null

    private fun recyclePreviewBuffers() {
        jacketBuf?.let { if (!it.isRecycled) it.recycle() }
        jacketBuf = null
        jacketBufCanvas = null
        idleAmbientBmp?.let { if (!it.isRecycled) it.recycle() }
        idleAmbientBmp = null; idleAmbientSrc = null; idleAmbientKey = 0
        idleUnifiedBmp?.let { if (!it.isRecycled) it.recycle() }
        idleUnifiedBmp = null; idleUnifiedSrc = null; idleUnifiedKey = 0
        synthRecordBmp?.let { if (!it.isRecycled) it.recycle() }
        synthRecordBmp = null; synthRecordKey = 0
    }

    private fun previewRecordArt(primary: Int, container: Int): Bitmap? {
        JacketWidget.currentArt()?.let { return it }
        JacketWidget.currentSlides().firstOrNull()?.let { return it }
        val key = primary * 31 + container
        if (synthRecordBmp != null && !synthRecordBmp!!.isRecycled && synthRecordKey == key) return synthRecordBmp
        synthRecordBmp?.let { if (!it.isRecycled) it.recycle() }
        synthRecordBmp = null; synthRecordKey = key
        val sz = 220
        val bmp = try { Bitmap.createBitmap(sz, sz, Bitmap.Config.ARGB_8888) } catch (_: Throwable) { return null }
        val c = Canvas(bmp)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        val c0 = ColorMath.blend(primary, Color.WHITE, 0.22f)
        val c1 = ColorMath.blend(container, primary, 0.55f)
        val c2 = ColorMath.blend(0xFF15121E.toInt(), primary, 0.28f)
        p.shader = LinearGradient(0f, 0f, sz.toFloat(), sz.toFloat(), intArrayOf(c0, c1, c2), floatArrayOf(0f, 0.52f, 1f), Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, sz.toFloat(), sz.toFloat(), p)
        p.shader = null
        p.color = ColorMath.withAlpha(Color.WHITE, 0.22f)
        c.drawCircle(sz * 0.72f, sz * 0.28f, sz * 0.30f, p)
        p.color = ColorMath.withAlpha(primary, 0.42f)
        c.drawCircle(sz * 0.26f, sz * 0.76f, sz * 0.24f, p)
        val icSz = (sz * 0.26f).roundToInt()
        IconDrawable(Ic.NOTE, 0xCCFFFFFF.toInt(), icSz).apply {
            val l = (sz * 0.5f - icSz * 0.5f).roundToInt()
            val t = (sz * 0.22f - icSz * 0.5f).roundToInt()
            setBounds(l, t, l + icSz, t + icSz)
        }.draw(c)
        synthRecordBmp = bmp
        return bmp
    }

    private fun ensureJacketBuf(bw: Int, bh: Int): Pair<Bitmap, Canvas>? {
        val cur = jacketBuf
        if (cur != null && !cur.isRecycled && cur.width == bw && cur.height == bh) {
            return cur to (jacketBufCanvas ?: Canvas(cur).also { jacketBufCanvas = it })
        }
        cur?.let { if (!it.isRecycled) it.recycle() }
        jacketBuf = null
        jacketBufCanvas = null
        val fresh = try { Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888) } catch (_: Throwable) { return null }
        val c = Canvas(fresh)
        jacketBuf = fresh
        jacketBufCanvas = c
        return fresh to c
    }

    private fun idleSolidBackdrop(anchorLeft: Boolean, barMode: Boolean, unifiedSolid: Boolean, primary: Int, container: Int): Bitmap? {
        val slideSrc = if (slidesP > 0.05f) JacketWidget.currentSlides().firstOrNull()?.takeIf { !it.isRecycled } else null
        val modeBit = (if (anchorLeft) 1 else 0) or (if (barMode) 2 else 0) or (if (unifiedSolid) 4 else 0)
        val key = (primary * 31 + container) * 13 + modeBit
        if (unifiedSolid) {
            if (idleUnifiedBmp != null && !idleUnifiedBmp!!.isRecycled && idleUnifiedKey == key && idleUnifiedSrc === slideSrc) return idleUnifiedBmp
            idleUnifiedBmp?.let { if (!it.isRecycled) it.recycle() }
            idleUnifiedBmp = null; idleUnifiedKey = key; idleUnifiedSrc = slideSrc
        } else {
            if (idleAmbientBmp != null && !idleAmbientBmp!!.isRecycled && idleAmbientKey == key && idleAmbientSrc === slideSrc) return idleAmbientBmp
            idleAmbientBmp?.let { if (!it.isRecycled) it.recycle() }
            idleAmbientBmp = null; idleAmbientKey = key; idleAmbientSrc = slideSrc
        }

        val cw = when {
            !anchorLeft -> 240
            unifiedSolid -> 560
            else -> 320
        }
        val ch = when {
            !anchorLeft -> 120
            unifiedSolid && barMode -> 161
            unifiedSolid -> 280
            barMode -> 92
            else -> 160
        }
        val composed = if (slideSrc != null) {
            val seed = ColorMath.seedFromBitmap(slideSrc) ?: primary
            SolidBleed.composeWidgetBackdrop(slideSrc, null, cw, ch, anchorLeft, seed, unifiedSolid = unifiedSolid)
        } else {
            val synth = try { Bitmap.createBitmap(180, 180, Bitmap.Config.ARGB_8888) } catch (_: Throwable) { null }
            if (synth != null) {
                val sc = Canvas(synth)
                val sp = Paint(Paint.ANTI_ALIAS_FLAG)
                val c0 = ColorMath.blend(primary, Color.WHITE, 0.14f)
                val c1 = ColorMath.blend(container, primary, 0.45f)
                val c2 = ColorMath.blend(0xFF141218.toInt(), primary, 0.25f)
                sp.shader = LinearGradient(0f, 0f, 180f, 180f, intArrayOf(c0, c1, c2), floatArrayOf(0f, 0.52f, 1f), Shader.TileMode.CLAMP)
                sc.drawRect(0f, 0f, 180f, 180f, sp)
                sp.shader = null
                sp.color = ColorMath.withAlpha(primary, 0.58f)
                sc.drawCircle(134f, 52f, 64f, sp)
                sp.color = ColorMath.withAlpha(Color.WHITE, 0.24f)
                sc.drawCircle(54f, 126f, 46f, sp)
                val out = SolidBleed.composeWidgetBackdrop(synth, null, cw, ch, anchorLeft, primary, unifiedSolid = unifiedSolid)
                synth.recycle()
                out
            } else null
        }
        if (unifiedSolid) idleUnifiedBmp = composed else idleAmbientBmp = composed
        return composed
    }

    private fun isIdleNow(): Boolean = Player.current == null || Player.state == PState.IDLE
    private fun slideCount(): Int = JacketWidget.currentSlides().size.takeIf { it > 1 } ?: sampleArtColors.size

    fun syncState(newKind: WidgetKind, newCfg: WidgetConfig, animate: Boolean = true) {
        val slidesTurnedOn = newCfg.slides && !cfg.slides
        kind = newKind
        cfg = newCfg
        if (newKind != WidgetKind.PLAYER && playerBarMode) playerBarMode = false
        JacketWidget.ensurePreviewLoaded(context, needSlides = newCfg.slides || newKind == WidgetKind.RECORD)
        if (slidesTurnedOn) {
            previewSlidesNudgeSec = 6.5f
            slideHoldSec = 1.6f
        }
        applyTargets(animate)
    }

    fun refreshTheme(animate: Boolean = true) {
        val fresh = JacketWidget.previewColors(context)
        if (fresh != toColors) {
            fromColors = curColors
            toColors = fresh
            if (animate) {
                colorSpring.snapTo(0f)
                colorSpring.animateTo(1f, Motion.effectsSlow)
            } else {
                curColors = fresh
                colorSpring.snapTo(1f)
            }
        }
        applyTargets(animate)
    }

    private fun applyTargets(animate: Boolean) {
        val b = WidgetPreviewMath.targetBounds(kind, playerBarMode)
        val wantJ = if (kind == WidgetKind.JACKET) 1f else 0f
        val wantP = if (kind == WidgetKind.PLAYER) 1f else 0f
        val wantC = if (kind == WidgetKind.CONTROLS) 1f else 0f
        val wantR = if (kind == WidgetKind.RECORD) 1f else 0f
        val wantBar = if (kind == WidgetKind.PLAYER && playerBarMode) 1f else 0f
        val wantBg = if (cfg.bg) 1f else 0f
        val wantChip = if (cfg.bg && cfg.chip) 1f else 0f
        val wantNeedle = if (cfg.bg && cfg.needle) 1f else 0f
        val wantSlides = if (cfg.slides && (kind == WidgetKind.JACKET || kind == WidgetKind.PLAYER)) 1f else 0f

        val bgTheme = effBg(kind, cfg)
        val wantSolidBg = if (bgTheme == PlayerTheme.SOLID) 1f else 0f
        val wantEvBg = if (bgTheme == PlayerTheme.EVERYTHING) 1f else 0f

        val aTheme = effArt(kind, cfg)
        val cTheme = effCtrl(cfg)
        val wantSolidArt = if (aTheme == PlayerTheme.SOLID) 1f else 0f
        val wantLeanArt = if (aTheme == PlayerTheme.LEAN) 1f else 0f
        val wantSolidCtrl = if (cTheme == PlayerTheme.SOLID) 1f else 0f
        val wantLeanCtrl = if (cTheme == PlayerTheme.LEAN) 1f else 0f
        val wantEvCtrl = if (cTheme == PlayerTheme.EVERYTHING) 1f else 0f

        val bgThemeChanged = abs(wantSolidBg - solidBgSpring.target) > 0.01f || abs(wantEvBg - evBgSpring.target) > 0.01f
        val artChanged = abs(wantSolidArt - solidArtSpring.target) > 0.01f || abs(wantLeanArt - leanArtSpring.target) > 0.01f
        val ctrlChanged = abs(wantSolidCtrl - solidCtrlSpring.target) > 0.01f ||
            abs(wantLeanCtrl - leanCtrlSpring.target) > 0.01f ||
            abs(wantEvCtrl - evCtrlSpring.target) > 0.01f

        if (animate) {
            boxWSpring.animateTo(b.wDp, Motion.liquid)
            boxHSpring.animateTo(b.hDp, Motion.liquid)
            jacketWSpring.animateTo(wantJ, Motion.liquid)
            playerWSpring.animateTo(wantP, Motion.liquid)
            controlsWSpring.animateTo(wantC, Motion.liquid)
            recordWSpring.animateTo(wantR, Motion.liquid)
            barModeSpring.animateTo(wantBar, Motion.liquid)
            bgSpring.animateTo(wantBg, Motion.spatialDefault)
            chipSpring.animateTo(wantChip, Motion.liquid)
            needleSpring.animateTo(wantNeedle, Motion.spatialDefault)
            slidesSpring.animateTo(wantSlides, Motion.effectsDefault)

            if (bgThemeChanged) {
                val spec = WidgetPreviewMath.artSpringSpec(bgTheme)
                solidBgSpring.animateTo(wantSolidBg, spec)
                evBgSpring.animateTo(wantEvBg, spec)
            }
            if (artChanged) {
                val spec = WidgetPreviewMath.artSpringSpec(aTheme)
                solidArtSpring.animateTo(wantSolidArt, spec)
                leanArtSpring.animateTo(wantLeanArt, spec)
                artFxSpring.snapTo(0f)
                artFxSpring.animateTo(1f, if (aTheme == PlayerTheme.SOLID) SpringSpec(110f, 0.96f) else SpringSpec(180f, 0.90f))
            }
            if (ctrlChanged) {
                val spec = WidgetPreviewMath.ctrlSpringSpec(cTheme)
                solidCtrlSpring.animateTo(wantSolidCtrl, spec)
                leanCtrlSpring.animateTo(wantLeanCtrl, spec)
                evCtrlSpring.animateTo(wantEvCtrl, spec)
                ctrlFxSpring.snapTo(0f)
                ctrlFxSpring.animateTo(1f, if (cTheme == PlayerTheme.SOLID) SpringSpec(125f, 0.96f) else SpringSpec(200f, 0.80f))
            }
        } else {
            boxWSpring.snapTo(b.wDp); boxW = b.wDp
            boxHSpring.snapTo(b.hDp); boxH = b.hDp
            jacketWSpring.snapTo(wantJ); jacketW = wantJ
            playerWSpring.snapTo(wantP); playerW = wantP
            controlsWSpring.snapTo(wantC); controlsW = wantC
            recordWSpring.snapTo(wantR); recordW = wantR
            barModeSpring.snapTo(wantBar); barModeP = wantBar
            bgSpring.snapTo(wantBg); bgP = wantBg
            chipSpring.snapTo(wantChip); chipP = wantChip
            needleSpring.snapTo(wantNeedle); needleP = wantNeedle
            slidesSpring.snapTo(wantSlides); slidesP = wantSlides
            solidBgSpring.snapTo(wantSolidBg); solidBgP = wantSolidBg
            evBgSpring.snapTo(wantEvBg); evBgP = wantEvBg
            solidArtSpring.snapTo(wantSolidArt); solidArtP = wantSolidArt
            leanArtSpring.snapTo(wantLeanArt); leanArtP = wantLeanArt
            artFxSpring.snapTo(1f); artFxP = 1f
            solidCtrlSpring.snapTo(wantSolidCtrl); solidCtrlP = wantSolidCtrl
            leanCtrlSpring.snapTo(wantLeanCtrl); leanCtrlP = wantLeanCtrl
            evCtrlSpring.snapTo(wantEvCtrl); evCtrlP = wantEvCtrl
            ctrlFxSpring.snapTo(1f); ctrlFxP = 1f
        }
        syncTicker()
        invalidate()
    }

    private fun syncTicker() {
        val wantSlides = slidesP > 0.05f && (jacketW + playerW) > 0.15f && (isIdleNow() || previewSlidesNudgeSec > 0f)
        val wantRecord = recordW > 0.05f
        val want = windowToken != null && isShown && (wantSlides || wantRecord)
        if (want && !tickerOn) {
            tickerOn = true
            Ticker.add(tick)
        } else if (!want && tickerOn) {
            tickerOn = false
            Ticker.remove(tick)
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        JacketWidget.previews.add(redrawCb)
        JacketWidget.ensurePreviewLoaded(context, needSlides = cfg.slides || kind == WidgetKind.RECORD)
        JacketWidget.refresh(context)
        syncTicker()
    }

    override fun onDetachedFromWindow() {
        JacketWidget.previews.remove(redrawCb)
        tickerOn = false
        Ticker.remove(tick)
        recyclePreviewBuffers()
        super.onDetachedFromWindow()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        syncTicker()
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(ev: MotionEvent): Boolean {
        if (playerW < 0.5f) return false
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (rowToggleRect.contains(ev.x, ev.y)) {
                    pressingToggle = true
                    rowTogglePressSpring.animateTo(0.90f, Motion.spatialFast)
                    return true
                }
            }
            MotionEvent.ACTION_UP -> {
                if (pressingToggle) {
                    pressingToggle = false
                    rowTogglePressSpring.animateTo(1f, Motion.spatialDefault)
                    if (rowToggleRect.contains(ev.x, ev.y)) {
                        playerBarMode = !playerBarMode
                        applyTargets(animate = true)
                    }
                    return true
                }
            }
            MotionEvent.ACTION_CANCEL -> {
                if (pressingToggle) {
                    pressingToggle = false
                    rowTogglePressSpring.animateTo(1f, Motion.spatialDefault)
                }
            }
        }
        return false
    }

    override fun onDraw(canvas: Canvas) {
        if (width <= 0 || height <= 0) return
        val w = width.toFloat()
        val h = height.toFloat()
        val innerW = (w - dpf(36f)).coerceAtLeast(32f)
        val innerH = (h - dpf(24f)).coerceAtLeast(32f)

        // Float widget cleanly directly over the Settings surface (no backdrop box — identical to PlayerThemePreviewView!)
        val refScale = min(innerW / 320f, innerH / 168f).coerceIn(0.35f, Theme.density * 1.15f)
        val ww = (boxW * refScale).coerceAtMost(innerW)
        val wh = (boxH * refScale).coerceAtMost(innerH)
        val cx = w * 0.5f
        val cy = h * 0.5f
        widgetRect.set(cx - ww * 0.5f, cy - wh * 0.5f, cx + ww * 0.5f, cy + wh * 0.5f)

        drawWidget(canvas, widgetRect, refScale)

        if (playerW > 0.05f) {
            drawRowModeButton(canvas, w, h, playerW)
        } else {
            rowToggleRect.setEmpty()
        }
    }

    private fun drawWidget(canvas: Canvas, r: RectF, u: Float) {
        val primary = curColors[0]
        val onPrimary = curColors[1]
        val container = curColors[2]
        val onContainer = curColors[3]
        val bgCol = curColors[4]

        val squareW = (jacketW + recordW).coerceIn(0f, 1f)
        val bgCorner = WidgetPreviewMath.surfaceCornerRadius(r.width(), r.height(), chipP, squareW, u)

        val carouselActive = slidesP > 0.05f && (isIdleNow() || previewSlidesNudgeSec > 0f)
        val unifiedSolidP = if (carouselActive) 0f else (bgP * solidBgP * solidArtP * playerW).coerceIn(0f, 1f)

        // Animated widget surface supporting Material / Solid / Everything backgrounds
        if (bgP > 0.01f) {
            val bgScale = lerp(0.94f, 1f, bgP)
            canvas.save()
            canvas.scale(bgScale, bgScale, r.centerX(), r.centerY())

            // Soft elevation shadow
            paint.style = Paint.Style.FILL
            paint.shader = null
            paint.color = ColorMath.withAlpha(Color.BLACK, (if (Theme.scheme.dark) 0.28f else 0.14f) * bgP)
            tmpRect.set(r.left, r.top + 3f * u, r.right, r.bottom + 6f * u)
            canvas.drawRoundRect(tmpRect, bgCorner, bgCorner, paint)

            val clipBg = canvas.save()
            clipPath.reset()
            clipPath.addRoundRect(r, bgCorner, bgCorner, Path.Direction.CW)
            canvas.clipPath(clipPath)

            val nonJacketW = (1f - jacketW).coerceIn(0f, 1f)
            val sBgW = solidBgP * nonJacketW
            val eBgW = evBgP * nonJacketW
            val mBgW = (1f - sBgW - eBgW).coerceIn(0f, 1f)

            // 1) Material background (unchanged Material You accent container)
            if (mBgW > 0.005f) {
                paint.shader = null
                paint.color = ColorMath.withAlpha(bgCol, bgP * mBgW)
                canvas.drawRect(r, paint)
            }

            // 2) Solid background (unified optical bokeh-dissolve when Jacket=Solid too, or lush vibrant bloom otherwise!)
            if (sBgW > 0.005f) {
                val sAlpha = bgP * sBgW
                val anchorLeft = playerW > 0.5f
                val barMode = barModeP > 0.5f
                val ambientShare = (1f - unifiedSolidP).coerceIn(0f, 1f)
                if (ambientShare > 0.005f) {
                    val ambBmp = (if (!isIdleNow()) JacketWidget.currentSolidBackdrop(anchorLeft, barMode, unifiedSolid = false, primaryFallback = primary) else null)
                        ?: idleSolidBackdrop(anchorLeft, barMode, unifiedSolid = false, primary = primary, container = container)
                    val aAmb = sAlpha * ambientShare
                    if (ambBmp != null && !ambBmp.isRecycled) {
                        bmpPaint.alpha = (aAmb.coerceIn(0f, 1f) * 255f).roundToInt()
                        canvas.drawBitmap(ambBmp, null, r, bmpPaint)
                        bmpPaint.alpha = 255
                    } else {
                        val s = Scheme.solid(primary, dark = true)
                        val tintMid = ColorMath.blend(s.surface, s.primaryContainer, 0.28f)
                        val tintBot = ColorMath.blend(s.surfaceContainerLowest, s.primaryContainer, 0.22f)
                        paint.shader = LinearGradient(
                            r.left, r.top, r.right, r.bottom,
                            intArrayOf(
                                ColorMath.withAlpha(ColorMath.blend(bgCol, primary, 0.34f), aAmb),
                                ColorMath.withAlpha(tintMid, aAmb),
                                ColorMath.withAlpha(tintBot, aAmb),
                            ),
                            floatArrayOf(0f, 0.55f, 1f),
                            Shader.TileMode.CLAMP,
                        )
                        canvas.drawRect(r, paint)
                        paint.shader = null
                    }
                }
                if (unifiedSolidP > 0.005f) {
                    val uniBmp = (if (!isIdleNow()) JacketWidget.currentSolidBackdrop(anchorLeft = true, barMode = barMode, unifiedSolid = true, primaryFallback = primary) else null)
                        ?: idleSolidBackdrop(anchorLeft = true, barMode = barMode, unifiedSolid = true, primary = primary, container = container)
                    if (uniBmp != null && !uniBmp.isRecycled) {
                        bmpPaint.alpha = ((bgP * unifiedSolidP).coerceIn(0f, 1f) * 255f).roundToInt()
                        canvas.drawBitmap(uniBmp, null, r, bmpPaint)
                        bmpPaint.alpha = 255
                    }
                }
            }

            // 3) Everything background (frosted fine-grain obsidian glass + sparse Nothing dot matrix, matching Now Playing Everything!)
            if (eBgW > 0.005f) {
                val eAlpha = bgP * eBgW
                val frost = if (!isIdleNow()) JacketWidget.currentEvFrost() else null
                if (frost != null && !frost.isRecycled) {
                    drawBitmapCenterCrop(canvas, r, frost, eAlpha, biasY = 0.45f)
                }
                NothingAtmosphere.draw(
                    canvas, r.left, r.top, r.right, r.bottom, eAlpha,
                    fallbackGlow = frost == null,
                    hasFrostedBitmap = frost != null,
                    dark = true,
                )
                val dotSave = canvas.save()
                canvas.translate(r.left, r.top)
                NothingDotField.draw(canvas, r.width(), r.height(), dark = true, strength = eAlpha)
                canvas.restoreToCount(dotSave)
            }

            canvas.restoreToCount(clipBg)
            canvas.restore()
        }

        // Clip widget contents to rounded surface when background is ON or Solid jacket bleed is active
        val save = canvas.save()
        if (bgP > 0.05f || (solidArtP > 0.05f && playerW > 0.05f)) {
            clipPath.reset()
            clipPath.addRoundRect(r, bgCorner, bgCorner, Path.Direction.CW)
            canvas.clipPath(clipPath)
        }

        val hasJacketW = ((jacketW + playerW) * (1f - unifiedSolidP)).coerceIn(0f, 1f)
        if (hasJacketW > 0.01f) {
            drawJacketSlot(canvas, r, u, hasJacketW, bgCorner)
        }
        if (playerW > 0.01f) {
            drawPlayerContent(canvas, r, u, primary, onPrimary, container, onContainer, playerW)
        }
        if (controlsW > 0.01f) {
            drawTransportButtons(
                canvas,
                r.left + 8f * u, r.top, r.right - 8f * u, r.bottom,
                u, primary, onPrimary, container, onContainer, controlsW,
                playMaxDp = 46f, skipMaxDp = 40f,
            )
        }
        if (recordW > 0.01f) {
            drawRecordDisc(canvas, r, primary, onPrimary, container, recordW)
        }
        canvas.restoreToCount(save)
    }

    private fun drawRecordDisc(canvas: Canvas, r: RectF, primary: Int, onPrimary: Int, container: Int, alphaW: Float) {
        val side = min(r.width(), r.height())
        val inset = side * 0.08f * bgP
        val dia = (side - inset * 2f).coerceAtLeast(16f)
        val rad = dia * 0.5f
        val cx = r.centerX()
        val cy = r.centerY()
        val artBmp = previewRecordArt(primary, container)
        val sc = lerp(0.86f, 1f, alphaW)
        val bw = dia.roundToInt().coerceIn(32, 360)
        val pair = ensureJacketBuf(bw, bw) ?: return
        val (buf, jc) = pair
        buf.eraseColor(Color.TRANSPARENT)
        val mid = bw * 0.5f
        VinylDiscRenderer.drawDisc(jc, mid, mid, mid - 1f, artBmp, recordAngleDeg, primary, onPrimary, container, punchHole = true)
        VinylDiscRenderer.drawSheen(jc, mid, mid, mid - 1f)

        canvas.save()
        canvas.scale(sc, sc, cx, cy)
        if (bgP < 0.95f) {
            paint.style = Paint.Style.FILL
            paint.shader = null
            paint.color = ColorMath.withAlpha(Color.BLACK, (if (Theme.scheme.dark) 0.34f else 0.16f) * (1f - bgP) * alphaW)
            canvas.drawCircle(cx, cy + rad * 0.05f, rad * 0.985f, paint)
        }
        jacketDstRect.set(cx - rad, cy - rad, cx + rad, cy + rad)
        bmpPaint.alpha = (alphaW.coerceIn(0f, 1f) * 255f).roundToInt()
        canvas.drawBitmap(buf, null, jacketDstRect, bmpPaint)
        bmpPaint.alpha = 255

        val needleAlpha = (bgP * needleP * alphaW).coerceIn(0f, 1f)
        if (needleAlpha > 0.01f) {
            val boxL = cx - side * 0.5f
            val boxT = cy - side * 0.5f
            val pivX = boxL + side * (0.860f - 0.065f * chipP)
            val pivY = boxT + side * (0.145f + 0.060f * chipP)
            val nScale = lerp(0.86f, 1f, needleP)
            canvas.save()
            canvas.scale(nScale, nScale, pivX, pivY)
            VinylDiscRenderer.drawNeedle(
                canvas, boxL, boxT, side,
                chipFrac = chipP,
                engaged = true,
                primary = primary,
                onPrimary = onPrimary,
                container = container,
                alphaFrac = needleAlpha,
            )
            canvas.restore()
        }
        canvas.restore()
    }

    private fun drawBitmapCenterCrop(canvas: Canvas, dst: RectF, bmp: Bitmap, alphaFrac: Float, biasY: Float) {
        val a = (alphaFrac.coerceIn(0f, 1f) * 255f).roundToInt()
        if (a <= 1 || bmp.isRecycled || bmp.width <= 0 || bmp.height <= 0) return
        val sc = max(dst.width() / bmp.width, dst.height() / bmp.height)
        mtx.reset()
        mtx.postScale(sc, sc)
        mtx.postTranslate(dst.left + (dst.width() - bmp.width * sc) * 0.5f, dst.top + (dst.height() - bmp.height * sc) * biasY)
        val clipSave = canvas.save()
        canvas.clipRect(dst)
        bmpPaint.alpha = a
        canvas.drawBitmap(bmp, mtx, bmpPaint)
        bmpPaint.alpha = 255
        canvas.restoreToCount(clipSave)
    }

    private fun drawJacketSlot(canvas: Canvas, r: RectF, u: Float, alphaW: Float, bgCorner: Float) {
        val bleed = solidArtP * playerW // Solid bleed only applies on Player (removed from 2x2)
        val padBase = lerp(12f, 10f, barModeP) * u * (1f - bleed)
        val jSize = min(r.width(), r.height())
        val pSideH = (r.height() - padBase * 2f).coerceAtLeast(16f)
        val pMaxW = r.width() * lerp(0.42f, 0.28f, barModeP)
        val pArtSize = min(pSideH, pMaxW)
        val pArtW = lerp(pArtSize, r.width() * lerp(0.44f, 0.34f, barModeP), bleed)
        val pArtH = lerp(pArtSize, r.height(), bleed)
        val pLeft = r.left + padBase
        val pTop = r.centerY() - pArtH * 0.5f

        val jLeft = r.centerX() - jSize * 0.5f
        val jTop = r.centerY() - jSize * 0.5f

        val wSum = (jacketW + playerW).coerceAtLeast(0.001f)
        val jFrac = jacketW / wSum
        val slotL = lerp(pLeft, jLeft, jFrac)
        val slotT = lerp(pTop, jTop, jFrac)
        val slotW = lerp(pArtW, jSize, jFrac)
        val slotH = lerp(pArtH, jSize, jFrac)

        // Keep full-bleed Solid edges locked flush to the widget card (no 3-sided inward gap during spring animation)
        val fxPulse = lerp(1f - 0.035f * sin(artFxP * Math.PI).toFloat(), 1f, bleed)
        canvas.save()
        canvas.scale(fxPulse, fxPulse, slotL + slotW * 0.5f, slotT + slotH * 0.5f)

        val insetFrac = WidgetPreviewMath.jacketInsetFrac(bleed, leanArtP, chipP, bgP, jFrac)
        val insetPx = slotH * insetFrac
        val baseCorner = slotH * WidgetPreviewMath.jacketCornerFrac(bleed, leanArtP, chipP)
        val cornerRad = lerp(baseCorner, bgCorner, bleed)

        val artL = slotL + insetPx
        val artT = slotT + insetPx
        val artR = (slotL + slotW - insetPx).coerceAtLeast(artL + 8f)
        val artB = (slotT + slotH - insetPx).coerceAtLeast(artT + 8f)

        val showCarousel = slidesP > 0.05f && (isIdleNow() || previewSlidesNudgeSec > 0f)
        val activeBmp = JacketWidget.currentArt()
        val slideList = JacketWidget.currentSlides()

        fun drawCoversInto(target: Canvas, dst: RectF, coverAlpha: Float) {
            if (showCarousel) {
                val cnt = slideCount()
                val prevI = slidePrevIdx % cnt
                val curI = slideIdx % cnt
                val t = slideTransP.coerceIn(0f, 1f)
                val prevBmp = slideList.getOrNull(prevI)
                val curBmp = slideList.getOrNull(curI)
                if (bleed > 0.5f) {
                    drawSingleCover(target, dst, prevBmp, prevI, coverAlpha * (1f - t))
                    drawSingleCover(target, dst, curBmp, curI, coverAlpha * t)
                } else {
                    val dx = dst.width()
                    val rPrev = RectF(dst.left - dx * t, dst.top, dst.right - dx * t, dst.bottom)
                    val rCur = RectF(dst.left + dx * (1f - t), dst.top, dst.right + dx * (1f - t), dst.bottom)
                    if (t < 0.995f) drawSingleCover(target, rPrev, prevBmp, prevI, coverAlpha)
                    drawSingleCover(target, rCur, curBmp, curI, coverAlpha)
                }
            } else {
                drawSingleCover(target, dst, if (isIdleNow() && jFrac > 0.5f) null else activeBmp, 0, coverAlpha)
            }
        }

        if (bleed > 0.005f) {
            // Render Solid right-edge bleed into a reusable software Bitmap (ZERO canvas.saveLayer() in onDraw, ZERO overflow bar!)
            val artW = artR - artL
            val artH = artB - artT
            val scale = min(1f, 360f / max(artW, artH).coerceAtLeast(1f))
            val bw = (artW * scale).roundToInt().coerceIn(8, 360)
            val bh = (artH * scale).roundToInt().coerceIn(8, 360)
            val pair = ensureJacketBuf(bw, bh)
            if (pair != null) {
                val (buf, jc) = pair
                buf.eraseColor(Color.TRANSPARENT)
                val locRad = cornerRad * scale
                val locClipRect = RectF(0f, 0f, bw + locRad * bleed * (1f - jFrac), bh.toFloat())
                jacketLocalRect.set(0f, 0f, bw.toFloat(), bh.toFloat())

                val jcSave = jc.save()
                jacketClipPath.reset()
                jacketClipPath.addRoundRect(locClipRect, locRad, locRad, Path.Direction.CW)
                jc.clipPath(jacketClipPath)
                drawCoversInto(jc, jacketLocalRect, 1f)
                jc.restoreToCount(jcSave)

                // Mask the ENTIRE offscreen buffer with a silky C1 smoothstep curve (zero linear crease, zero overflow!)
                val stops = SolidBleed.smoothstepWhiteStops(6, 1f - bleed)
                maskPaint.shader = LinearGradient(bw * 0.44f, 0f, bw.toFloat(), 0f, stops, null, Shader.TileMode.CLAMP)
                jc.drawRect(0f, 0f, bw.toFloat(), bh.toFloat(), maskPaint)
                maskPaint.shader = null

                jacketDstRect.set(artL, artT, artR, artB)
                bmpPaint.alpha = (alphaW.coerceIn(0f, 1f) * 255f).roundToInt()
                canvas.drawBitmap(buf, null, jacketDstRect, bmpPaint)
                bmpPaint.alpha = 255
            }
        } else {
            tmpRect.set(artL, artT, artR, artB)
            val clipSave = canvas.save()
            jacketClipPath.reset()
            jacketClipPath.addRoundRect(tmpRect, cornerRad, cornerRad, Path.Direction.CW)
            canvas.clipPath(jacketClipPath)
            drawCoversInto(canvas, tmpRect, alphaW)
            canvas.restoreToCount(clipSave)
        }
        canvas.restore()
    }

    private fun drawSingleCover(canvas: Canvas, dst: RectF, bmp: Bitmap?, sampleIdx: Int, alphaFrac: Float) {
        val a = (alphaFrac.coerceIn(0f, 1f) * 255f).roundToInt()
        if (a <= 1) return
        if (bmp != null && !bmp.isRecycled && bmp.width > 0 && bmp.height > 0) {
            drawBitmapCenterCrop(canvas, dst, bmp, alphaFrac, biasY = 0.5f)
        } else {
            paint.style = Paint.Style.FILL
            paint.shader = null
            val baseCol = if (sampleIdx == 0 && slidesP < 0.05f) 0xFF36343B.toInt()
            else sampleArtColors[sampleIdx % sampleArtColors.size]
            paint.color = ColorMath.withAlpha(baseCol, alphaFrac)
            canvas.drawRect(dst, paint)
            val icSz = (min(dst.width(), dst.height()) * 0.36f).roundToInt().coerceAtLeast(10)
            val d = IconDrawable(Ic.NOTE, ColorMath.withAlpha(0xCCFFFFFF.toInt(), alphaFrac), icSz)
            val l = (dst.centerX() - icSz * 0.5f).roundToInt()
            val t = (dst.centerY() - icSz * 0.5f).roundToInt()
            d.setBounds(l, t, l + icSz, t + icSz)
            d.draw(canvas)
        }
    }

    private fun floatingFgColor(): Int =
        if (!Theme.scheme.dark && bgP < 0.45f) ColorMath.blend(Theme.scheme.onSurface, Color.WHITE, bgP / 0.45f)
        else Color.WHITE

    private fun drawPlayerContent(
        canvas: Canvas,
        r: RectF,
        u: Float,
        primary: Int,
        onPrimary: Int,
        container: Int,
        onContainer: Int,
        alphaW: Float,
    ) {
        val bleed = solidArtP * playerW
        val padL = lerp(12f, 10f, barModeP) * u
        val padR = lerp(lerp(12f, 24f, chipP), lerp(10f, 18f, chipP), barModeP) * u
        val pSideH = (r.height() - padL * 2f * (1f - bleed)).coerceAtLeast(16f)
        val pArtW = lerp(min(pSideH, r.width() * lerp(0.42f, 0.28f, barModeP)), r.width() * lerp(0.44f, 0.34f, barModeP), bleed)
        val colL = r.left + padL * (1f - bleed) + pArtW + lerp(14f, 10f, barModeP) * u
        val colR = (r.right - padR).coerceAtLeast(colL + 24f)
        val colW = colR - colL

        val song = Player.current
        val playing = Player.isActive
        val titleStr = song?.title ?: "Soniva"
        val artistStr = song?.artistText?.ifEmpty { "タップして音楽を再生" } ?: "タップして音楽を再生"
        val cardW = (1f - barModeP) * alphaW
        val barW = barModeP * alphaW
        val fg = floatingFgColor()

        // Top-right musical note icon (smoothly fades out when chip shape is active)
        val noteA = (1f - chipP) * alphaW
        if (noteA > 0.02f) {
            val nSz = (lerp(19f, 16f, barModeP) * u).roundToInt().coerceAtLeast(8)
            val nl = (r.right - lerp(12f, 10f, barModeP) * u - nSz).roundToInt()
            val nt = (r.top + lerp(12f, 10f, barModeP) * u).roundToInt()
            val d = IconDrawable(Ic.NOTE, ColorMath.withAlpha(fg, 0.80f * noteA), nSz)
            d.setBounds(nl, nt, nl + nSz, nt + nSz)
            d.draw(canvas)
        }

        // A) 2-Row Card Layout (status + title + artist + same 3-button transport row as 2x1 Controls!)
        if (cardW > 0.02f) {
            val blockH = (12f + 20f + 17f + 10f + 46f) * u
            var y = r.centerY() - blockH * 0.5f

            textPaint.typeface = Fonts.weight(500)
            textPaint.textSize = (11f * u).coerceAtLeast(6f)
            textPaint.textAlign = Paint.Align.LEFT
            textPaint.color = ColorMath.withAlpha(fg, 0.72f * cardW)
            val statusStr = if (song != null) (if (playing) "再生中" else "一時停止中") else "ウィジェット"
            canvas.drawText(statusStr, colL, y + 10f * u, textPaint)
            y += 14f * u

            textPaint.typeface = Fonts.weight(700)
            textPaint.textSize = (16f * u).coerceAtLeast(8f)
            textPaint.color = ColorMath.withAlpha(fg, cardW)
            val ellTitle = TextUtils.ellipsize(titleStr, textPaint, (colW - 18f * u).coerceAtLeast(16f), TextUtils.TruncateAt.END).toString()
            canvas.drawText(ellTitle, colL, y + 15f * u, textPaint)
            y += 20f * u

            textPaint.typeface = Fonts.weight(500)
            textPaint.textSize = (13f * u).coerceAtLeast(7f)
            textPaint.color = ColorMath.withAlpha(fg, 0.80f * cardW)
            val ellArtist = TextUtils.ellipsize(artistStr, textPaint, colW, TextUtils.TruncateAt.END).toString()
            canvas.drawText(ellArtist, colL, y + 12f * u, textPaint)
            y += 19f * u

            drawTransportButtons(
                canvas,
                colL, y + 6f * u, colR, y + 52f * u,
                u, primary, onPrimary, container, onContainer, cardW,
                playMaxDp = 44f, skipMaxDp = 38f,
            )
        }

        // B) 1-Row Compact Bar Layout (title + 3 themed transport buttons)
        if (barW > 0.02f) {
            val topY = r.top + 10f * u
            textPaint.typeface = Fonts.weight(600)
            textPaint.textSize = (12.5f * u).coerceAtLeast(7f)
            textPaint.textAlign = Paint.Align.LEFT
            textPaint.color = ColorMath.withAlpha(fg, barW)
            val ellTitle = TextUtils.ellipsize(titleStr, textPaint, (colW - 22f * u).coerceAtLeast(16f), TextUtils.TruncateAt.END).toString()
            canvas.drawText(ellTitle, colL, topY + 12f * u, textPaint)
            drawTransportButtons(
                canvas,
                colL, topY + 18f * u, colR, r.bottom - 8f * u,
                u, primary, onPrimary, container, onContainer, barW,
                playMaxDp = 44f, skipMaxDp = 38f,
            )
        }
    }

    private fun drawTransportButtons(
        canvas: Canvas,
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        u: Float,
        primary: Int,
        onPrimary: Int,
        container: Int,
        onContainer: Int,
        alphaW: Float,
        playMaxDp: Float,
        skipMaxDp: Float,
    ) {
        val matCtrl = (1f - solidCtrlP - leanCtrlP - evCtrlP).coerceIn(0f, 1f)
        val cy = (top + bottom) * 0.5f
        val availW = (right - left).coerceAtLeast(36f)
        val availH = (bottom - top).coerceAtLeast(24f)
        val playDia = min(playMaxDp * u, min(availH * 0.94f, availW * 0.36f))
        val skipDia = min(skipMaxDp * u, min(availH * 0.82f, availW * 0.30f))
        val step = availW / 3f
        val centers = floatArrayOf(left + step * 0.5f, left + step * 1.5f, left + step * 2.5f)
        val playing = Player.isActive
        val neutralFg = floatingFgColor()

        val playFillAlpha = (matCtrl + evCtrlP).coerceIn(0f, 1f) * alphaW
        val skipFillAlpha = (matCtrl + evCtrlP).coerceIn(0f, 1f) * alphaW
        val playFill = ColorMath.blend(primary, Scheme.NOTHING_RED, evCtrlP / (matCtrl + evCtrlP).coerceAtLeast(0.001f))
        val skipFill = ColorMath.blend(container, 0xFFEDEDED.toInt(), evCtrlP / (matCtrl + evCtrlP).coerceAtLeast(0.001f))
        val playInk = blend4Color(onPrimary, neutralFg, neutralFg, Color.WHITE, matCtrl, solidCtrlP, leanCtrlP, evCtrlP)
        val skipInk = blend4Color(onContainer, neutralFg, neutralFg, 0xFF0A0A0A.toInt(), matCtrl, solidCtrlP, leanCtrlP, evCtrlP)
        val playGlyphFrac = 36f / 70f * matCtrl + 46f / 70f * solidCtrlP + 31f / 70f * leanCtrlP + 37.4f / 70f * evCtrlP
        val skipGlyphFrac = 26f / 54f * matCtrl + (26f * 1.14f / 54f) * solidCtrlP + 26f / 54f * (leanCtrlP + evCtrlP)

        val fxBounce = 1f + 0.06f * sin(ctrlFxP * Math.PI).toFloat() * (1f - solidCtrlP)

        fun drawBtn(cx: Float, dia: Float, path: String, fill: Int, fillA: Float, ink: Int, glyphFrac: Float, isPlay: Boolean) {
            val sc = if (isPlay) fxBounce else 1f
            canvas.save()
            canvas.scale(sc, sc, cx, cy)
            val rad = dia * 0.5f
            if (fillA > 0.01f) {
                paint.style = Paint.Style.FILL
                paint.shader = null
                paint.color = ColorMath.withAlpha(fill, fillA)
                canvas.drawCircle(cx, cy, rad, paint)
            }
            if (leanCtrlP > 0.02f) {
                strokePaint.color = ColorMath.withAlpha(neutralFg, 0.87f * leanCtrlP * alphaW)
                strokePaint.strokeWidth = 1.5f * u
                canvas.drawCircle(cx, cy, rad - strokePaint.strokeWidth * 0.5f, strokePaint)
            }
            val gSz = (dia * glyphFrac).roundToInt().coerceAtLeast(10)
            val d = IconDrawable(path, ColorMath.withAlpha(ink, alphaW), gSz)
            val l = (cx - gSz * 0.5f).roundToInt()
            val t = (cy - gSz * 0.5f).roundToInt()
            d.setBounds(l, t, l + gSz, t + gSz)
            d.draw(canvas)
            canvas.restore()
        }

        drawBtn(centers[0], skipDia, Ic.FAST_REWIND, skipFill, skipFillAlpha, skipInk, skipGlyphFrac, false)
        drawBtn(centers[1], playDia, if (playing) Ic.PAUSE else Ic.PLAY, playFill, playFillAlpha, playInk, playGlyphFrac, true)
        drawBtn(centers[2], skipDia, Ic.FAST_FORWARD, skipFill, skipFillAlpha, skipInk, skipGlyphFrac, false)
    }

    private fun drawRowModeButton(canvas: Canvas, w: Float, h: Float, alphaW: Float) {
        val s = Theme.scheme
        val label = if (playerBarMode) "4x1" else "4x2"
        textPaint.typeface = Fonts.weight(700)
        textPaint.textSize = dpf(11.5f)
        val bw = (textPaint.measureText(label) + dpf(22f)).coerceAtLeast(dpf(44f))
        val bh = dpf(30f)
        val br = w - dpf(16f)
        val bb = h - dpf(10f)
        rowToggleRect.set(br - bw, bb - bh, br, bb)

        val sc = rowTogglePress
        canvas.save()
        canvas.scale(sc, sc, rowToggleRect.centerX(), rowToggleRect.centerY())
        paint.style = Paint.Style.FILL
        paint.shader = null
        paint.color = ColorMath.withAlpha(s.surfaceContainerHigh, 0.92f * alphaW)
        canvas.drawRoundRect(rowToggleRect, bh * 0.5f, bh * 0.5f, paint)
        textPaint.textAlign = Paint.Align.CENTER
        textPaint.color = ColorMath.withAlpha(s.onSurface, 0.92f * alphaW)
        val fm = textPaint.fontMetrics
        canvas.drawText(label, rowToggleRect.centerX(), rowToggleRect.centerY() - (fm.ascent + fm.descent) * 0.5f, textPaint)
        canvas.restore()
    }

    private fun blend4Color(c0: Int, c1: Int, c2: Int, c3: Int, w0: Float, w1: Float, w2: Float, w3: Float): Int {
        val sum = (w0 + w1 + w2 + w3).coerceAtLeast(0.0001f)
        val a = (((c0 ushr 24) and 0xFF) * w0 + ((c1 ushr 24) and 0xFF) * w1 + ((c2 ushr 24) and 0xFF) * w2 + ((c3 ushr 24) and 0xFF) * w3) / sum
        val r = (((c0 ushr 16) and 0xFF) * w0 + ((c1 ushr 16) and 0xFF) * w1 + ((c2 ushr 16) and 0xFF) * w2 + ((c3 ushr 16) and 0xFF) * w3) / sum
        val g = (((c0 ushr 8) and 0xFF) * w0 + ((c1 ushr 8) and 0xFF) * w1 + ((c2 ushr 8) and 0xFF) * w2 + ((c3 ushr 8) and 0xFF) * w3) / sum
        val b = ((c0 and 0xFF) * w0 + (c1 and 0xFF) * w1 + (c2 and 0xFF) * w2 + (c3 and 0xFF) * w3) / sum
        return (a.roundToInt().coerceIn(0, 255) shl 24) or
            (r.roundToInt().coerceIn(0, 255) shl 16) or
            (g.roundToInt().coerceIn(0, 255) shl 8) or
            b.roundToInt().coerceIn(0, 255)
    }
}
