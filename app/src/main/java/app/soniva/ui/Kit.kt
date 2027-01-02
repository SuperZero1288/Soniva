package app.soniva.ui

import android.annotation.SuppressLint
import android.annotation.TargetApi
import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RenderEffect
import android.graphics.Shader
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.window.OnBackAnimationCallback
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import android.window.BackEvent
import app.soniva.App

const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT

fun Context.vbox(gravity: Int = Gravity.NO_GRAVITY, block: LinearLayout.() -> Unit = {}) =
    LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; this.gravity = gravity; block() }

fun Context.hbox(gravity: Int = Gravity.CENTER_VERTICAL, block: LinearLayout.() -> Unit = {}) =
    LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; this.gravity = gravity; block() }

fun Context.text(s: CharSequence, t: Type, color: Int = Theme.scheme.onSurface, lines: Int = 0, block: TextView.() -> Unit = {}) =
    TextView(this).apply {
        text = s; type(t, color)
        if (lines > 0) { maxLines = lines; ellipsize = TextUtils.TruncateAt.END; if (lines == 1) setSingleLine() }
        block()
    }

fun lp(w: Int = MATCH, h: Int = WRAP, weight: Float = 0f, l: Int = 0, t: Int = 0, r: Int = 0, b: Int = 0, gravity: Int = -1) =
    LinearLayout.LayoutParams(w, h, weight).apply { setMargins(l, t, r, b); if (gravity != -1) this.gravity = gravity }

fun flp(w: Int = MATCH, h: Int = WRAP, gravity: Int = Gravity.NO_GRAVITY, l: Int = 0, t: Int = 0, r: Int = 0, b: Int = 0) =
    FrameLayout.LayoutParams(w, h, gravity).apply { setMargins(l, t, r, b) }

fun ViewGroup.space(dpSize: Int) = addView(View(context), LinearLayout.LayoutParams(dp(dpSize), dp(dpSize)))

fun View.gone() { visibility = View.GONE }

/** setBackground() is API 16+; this works on Android 4.0 too. */
@Suppress("DEPRECATION")
var View.bgd: android.graphics.drawable.Drawable?
    get() = background
    set(v) { setBackgroundDrawable(v) }

/** Tap to expand / collapse with smooth spring height animation (TextView.getMaxLines() is API 16+, so keep our own state). */
fun TextView.expandable(collapsed: Int) {
    var open = false
    var animH = Spring(0f, Motion.spatialDefault) { v ->
        layoutParams?.let { lp ->
            val h = v.toInt().coerceAtLeast(1)
            if (lp.height != h) { lp.height = h; requestLayout() }
        }
    }
    maxLines = collapsed
    setOnClickListener {
        val w = width
        if (w <= 0) { open = !open; maxLines = if (open) 500 else collapsed; return@setOnClickListener }
        val startH = height.toFloat()
        open = !open
        maxLines = if (open) 500 else collapsed
        measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        val targetH = measuredHeight.toFloat().coerceAtLeast(1f)
        if (!open) maxLines = 500 // keep full text visible while collapsing smoothly
        animH.snapTo(startH)
        animH.animateTo(targetH, Motion.spatialDefault) {
            if (!open) maxLines = collapsed
            layoutParams?.let { it.height = WRAP; requestLayout() }
        }
    }
}

/** Smoothly expands or collapses a section with calm M3E spring height, alpha, glide, and soft top/bottom edge fade masks. */
class Collapsible(ctx: Context, private val child: View, initiallyExpanded: Boolean = true) : FrameLayout(ctx) {
    var expanded = initiallyExpanded
        private set
    private var frac = if (initiallyExpanded) 1f else 0f
    private var fullH = 0
    private val maskPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN) }
    private var lastMaskH = -1
    private var lastEdgePx = -1f
    private val spring = Spring(frac, Motion.spatialDefault) { v ->
        frac = v.coerceIn(0f, 1f)
        alpha = frac
        child.translationY = -(1f - frac) * dpf(10f)
        if (fullH > 0) {
            layoutParams?.let { lp ->
                val h = (fullH * frac + 0.5f).toInt()
                if (lp.height != h) { lp.height = h; requestLayout() }
            }
        }
        invalidate()
    }

    init {
        clipChildren = true
        clipToPadding = true
        addView(child, flp(MATCH, WRAP))
        alpha = frac
        visibility = if (initiallyExpanded) View.VISIBLE else View.GONE
    }

    override fun dispatchDraw(canvas: Canvas) {
        val h = height
        val w = width
        val maskStrength = if (frac in 0.01f..0.99f) (1f - kotlin.math.abs(frac - 0.5f) * 0.4f).coerceIn(0f, 1f) else 0f
        if (maskStrength > 0.02f && h > dp(12) && w > 0) {
            val edgePx = minOf(dpf(20f), h * 0.38f) * (1f - (frac - 0.72f).coerceAtLeast(0f) / 0.28f).coerceIn(0.15f, 1f)
            @Suppress("DEPRECATION")
            val sc = canvas.saveLayer(0f, 0f, w.toFloat(), h.toFloat(), null, Canvas.ALL_SAVE_FLAG)
            super.dispatchDraw(canvas)
            if (lastMaskH != h || kotlin.math.abs(lastEdgePx - edgePx) > 0.5f) {
                lastMaskH = h; lastEdgePx = edgePx
                val stop = (edgePx / h.toFloat()).coerceIn(0.02f, 0.45f)
                maskPaint.shader = LinearGradient(
                    0f, 0f, 0f, h.toFloat(),
                    intArrayOf(Color.TRANSPARENT, Color.BLACK, Color.BLACK, Color.TRANSPARENT),
                    floatArrayOf(0f, stop, 1f - stop, 1f),
                    Shader.TileMode.CLAMP
                )
            }
            canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), maskPaint)
            canvas.restoreToCount(sc)
        } else {
            super.dispatchDraw(canvas)
        }
    }

    fun setExpanded(show: Boolean, animate: Boolean = true) {
        if (show == expanded && (visibility == View.VISIBLE) == show) return
        expanded = show
        if (!animate) {
            frac = if (show) 1f else 0f
            spring.snapTo(frac)
            alpha = frac
            child.translationY = 0f
            visibility = if (show) View.VISIBLE else View.GONE
            layoutParams?.let { it.height = if (show) WRAP else 0; requestLayout() }
            return
        }
        val parentW = width.takeIf { it > 0 }
            ?: (parent as? View)?.let { it.width - it.paddingLeft - it.paddingRight }?.takeIf { it > 0 }
            ?: resources.displayMetrics.widthPixels
        child.measure(
            MeasureSpec.makeMeasureSpec(parentW, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        )
        fullH = if (!show && height > 0) height else child.measuredHeight.coerceAtLeast(1)
        if (show) {
            visibility = View.VISIBLE
            layoutParams?.let { it.height = (fullH * frac + 0.5f).toInt(); requestLayout() }
            spring.animateTo(1f, Motion.spatialDefault) {
                if (expanded) {
                    alpha = 1f; child.translationY = 0f
                    layoutParams?.let { it.height = WRAP; requestLayout() }
                    invalidate()
                }
            }
        } else {
            layoutParams?.let { it.height = (fullH * frac + 0.5f).toInt(); requestLayout() }
            spring.animateTo(0f, Motion.spatialDefault) {
                if (!expanded) {
                    visibility = View.GONE
                    layoutParams?.let { it.height = 0; requestLayout() }
                }
            }
        }
    }
}

/** Standard helper so every show/hide section across the app automatically uses the unified Collapsible reveal animation. */
fun LinearLayout.addCollapsible(
    child: View,
    initiallyExpanded: Boolean = true,
    l: Int = 0,
    t: Int = 0,
    r: Int = 0,
    b: Int = 0,
): Collapsible {
    val wrap = Collapsible(context, child, initiallyExpanded = initiallyExpanded)
    addView(wrap, lp(MATCH, if (initiallyExpanded) WRAP else 0, l = l, t = t, r = r, b = b))
    return wrap
}

/** Smoothly animates container height transitions (e.g. loader -> loaded playlist list inside a bottom sheet). */
class SmoothHeightBox(ctx: Context) : FrameLayout(ctx) {
    private var curH = -1f
    private val hSpring = Spring(0f, Motion.liquid) { v ->
        curH = v.coerceAtLeast(0f)
        layoutParams?.let { lp ->
            val px = (curH + 0.5f).toInt()
            if (lp.height != px) { lp.height = px; requestLayout() }
        }
    }

    /** Captures current height, runs [update] to swap content, then springs smoothly to the new measured height. */
    fun transitionContent(update: () -> Unit) {
        val oldH = height.takeIf { it > 0 }?.toFloat()
        update()
        if (oldH == null || width <= 0) {
            layoutParams?.let { it.height = WRAP; requestLayout() }
            return
        }
        measure(
            MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        )
        val newH = measuredHeight.coerceAtLeast(1).toFloat()
        if (kotlin.math.abs(newH - oldH) < dpf(4f)) {
            layoutParams?.let { it.height = WRAP; requestLayout() }
            return
        }
        layoutParams?.let { it.height = oldH.toInt(); requestLayout() }
        hSpring.snapTo(oldH)
        hSpring.animateTo(newH, Motion.liquid) {
            layoutParams?.let { it.height = WRAP; requestLayout() }
        }
    }
}

/** Cascading top-to-bottom reveal animation helper for freshly loaded lists/lyrics. */
object Reveal {
    fun cascade(container: ViewGroup, maxStaggerItems: Int = 10, stepDelayMs: Long = 34L) {
        val n = container.childCount
        for (i in 0 until n) {
            val v = container.getChildAt(i)
            val delay = minOf(i, maxStaggerItems) * stepDelayMs
            v.alpha = 0f
            v.springs.alpha.snapTo(0f)
            v.springs.ty.snapTo(dpf(14f))
            v.postDelayed({
                v.springs.alpha.animateTo(1f, Motion.effectsDefault)
                v.springs.ty.animateTo(0f, Motion.spatialDefault)
            }, delay)
        }
    }

    /** Reveals a single tall block (like unsynced plain lyrics) softly from top to bottom. */
    fun topDown(view: View) {
        view.alpha = 0f
        view.springs.alpha.snapTo(0f)
        view.springs.ty.snapTo(dpf(18f))
        view.springs.alpha.animateTo(1f, Motion.effectsSlow)
        view.springs.ty.animateTo(0f, Motion.liquid)
    }
}

/** Smoothly fades + scales a transient indicator/overlay view in or out. */
fun View.fadeVisible(show: Boolean, gone: Boolean = true) {
    val hidden = if (gone) View.GONE else View.INVISIBLE
    if (show) {
        if (visibility != View.VISIBLE) {
            visibility = View.VISIBLE
            alpha = 0f; springs.alpha.snapTo(0f)
            springs.scale.snapTo(0.88f)
        }
        springs.alpha.animateTo(1f, Motion.effectsDefault)
        springs.scale.animateTo(1f, Motion.spatialFast)
    } else if (visibility == View.VISIBLE) {
        springs.scale.animateTo(0.88f, Motion.spatialFast)
        springs.alpha.animateTo(0f, Motion.effectsDefault) {
            if (springs.alpha.target < 0.5f) visibility = hidden
        }
    }
}
fun View.show(v: Boolean = true) { visibility = if (v) View.VISIBLE else View.GONE }

fun fmtTime(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    val h = s / 3600; val m = (s % 3600) / 60; val sec = s % 60
    return if (h > 0) String.format("%d:%02d:%02d", h, m, sec) else String.format("%d:%02d", m, sec)
}

/** System bar insets (edge-to-edge on Android 5+, mandatory on 15+). */
object Insets {
    var left = 0
        private set
    var top = 0
        private set
    var right = 0
        private set
    var bottom = 0
        private set
    @Volatile var statusBarHidden = false
        private set
    @Volatile var frozen = false
    private var savedPortraitTop = 0
    private var savedPortraitBottom = 0
    private val listeners = ArrayList<() -> Unit>()

    private fun fallbackStatusBarTop(act: Activity): Int = try {
        val id = act.resources.getIdentifier("status_bar_height", "dimen", "android")
        if (id > 0) act.resources.getDimensionPixelSize(id) else dp(24)
    } catch (_: Throwable) { dp(24) }

    fun setup(act: Activity) {
        if (Build.VERSION.SDK_INT >= 21) {
            Api21Insets.setup(act, Theme.scheme.dark) { l, t, r, b ->
                if (frozen) return@setup
                val isPort = try {
                    act.resources.configuration.orientation != android.content.res.Configuration.ORIENTATION_LANDSCAPE
                } catch (_: Throwable) { true }
                if (isPort) {
                    if (t > 0) savedPortraitTop = t
                    if (b > 0) savedPortraitBottom = b
                }
                if (l != left || t != top || r != right || b != bottom) {
                    left = l; top = t; right = r; bottom = b
                    listeners.toList().forEach { it() }
                }
            }
            if (statusBarHidden) applyWindowStatusBarHidden(act.window, true, Theme.scheme.dark)
        }
    }

    fun request(act: Activity) {
        if (Build.VERSION.SDK_INT >= 20) Api20Insets.request(act.window.decorView)
    }

    @Suppress("DEPRECATION")
    fun applyWindowStatusBarHidden(w: Window, hidden: Boolean, dark: Boolean) {
        when {
            Build.VERSION.SDK_INT >= 30 -> Api30Insets.setStatusBarHidden(w, hidden)
            Build.VERSION.SDK_INT >= 21 -> Api21Insets.setStatusBarHidden(w, hidden, dark)
            else -> {
                if (hidden) w.addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
                else w.clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
            }
        }
    }

    /** Hides or shows the system status bar across Android 4.0 ICS – Android 17 (used in landscape fullscreen mode). */
    fun setStatusBarHidden(act: Activity, hidden: Boolean) {
        statusBarHidden = hidden
        applyWindowStatusBarHidden(act.window, hidden, Theme.scheme.dark)
        if (hidden && top != 0) { top = 0; listeners.toList().forEach { it() } }
        request(act)
    }

    /**
     * Synchronizes status/navigation bar insets across orientation transitions so synchronous rebuilds inside
     * onConfigurationChanged never read stale Landscape side-nav / hidden-status insets after returning to Portrait.
     */
    fun syncForOrientation(act: Activity, landscape: Boolean, hideStatusBarInLandscape: Boolean) {
        setStatusBarHidden(act, landscape && hideStatusBarInLandscape)
        if (!landscape) {
            var changed = false
            if (Build.VERSION.SDK_INT >= 21 && top == 0) {
                val restoredTop = if (savedPortraitTop > 0) savedPortraitTop else fallbackStatusBarTop(act)
                if (restoredTop > 0) { top = restoredTop; changed = true }
            }
            if (bottom == 0 && (left > 0 || right > 0)) {
                bottom = if (savedPortraitBottom > 0) savedPortraitBottom else maxOf(left, right)
                left = 0
                right = 0
                changed = true
            }
            if (changed) listeners.toList().forEach { it() }
        }
        act.window?.decorView?.post { request(act) }
    }

    fun listen(l: () -> Unit) { listeners.add(l); l() }
    fun unlisten(l: () -> Unit) { listeners.remove(l) }

    fun applyPadding(v: View, top: Boolean = false, bottom: Boolean = false, left: Boolean = false, right: Boolean = false) {
        val pl = v.paddingLeft; val pt = v.paddingTop; val pr = v.paddingRight; val pb = v.paddingBottom
        listen {
            v.setPadding(
                pl + if (left) this.left else 0,
                pt + if (top) this.top else 0,
                pr + if (right) this.right else 0,
                pb + if (bottom) this.bottom else 0,
            )
        }
    }
}

@TargetApi(20)
private object Api20Insets {
    fun request(v: View) { v.requestApplyInsets() }
}

@TargetApi(21)
private object Api21Insets {
    @Suppress("DEPRECATION")
    fun setup(act: Activity, dark: Boolean, onChange: (Int, Int, Int, Int) -> Unit) {
        val w = act.window
        w.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
        w.statusBarColor = Color.TRANSPARENT
        w.navigationBarColor = if (Build.VERSION.SDK_INT >= 26 || dark) Color.TRANSPARENT else 0x66000000
        var flags = View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
        if (!dark && Build.VERSION.SDK_INT >= 23) flags = flags or View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
        if (!dark && Build.VERSION.SDK_INT >= 26) flags = flags or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        w.decorView.systemUiVisibility = flags
        if (Build.VERSION.SDK_INT >= 29) Api29Window.disableContrast(w)
        if (Build.VERSION.SDK_INT >= 28) Api28Window.shortEdges(w)
        w.decorView.setOnApplyWindowInsetsListener { v, ins ->
            val res = v.onApplyWindowInsets(ins)
            if (Build.VERSION.SDK_INT >= 30) Api30Insets.extract(ins, onChange)
            else onChange(ins.systemWindowInsetLeft, ins.systemWindowInsetTop, ins.systemWindowInsetRight, ins.systemWindowInsetBottom)
            res
        }
    }

    @Suppress("DEPRECATION")
    fun setStatusBarHidden(w: Window, hidden: Boolean, dark: Boolean) {
        var flags = View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
        if (!dark && Build.VERSION.SDK_INT >= 23) flags = flags or View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
        if (!dark && Build.VERSION.SDK_INT >= 26) flags = flags or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        if (hidden) {
            flags = flags or View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
            w.addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
        } else {
            w.clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
        }
        w.decorView.systemUiVisibility = flags
    }
}

@TargetApi(28)
private object Api28Window {
    fun shortEdges(w: Window) {
        w.attributes = w.attributes.apply { layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES }
    }
}

@TargetApi(29)
private object Api29Window {
    fun disableContrast(w: Window) {
        w.isNavigationBarContrastEnforced = false; w.isStatusBarContrastEnforced = false
    }
}

@TargetApi(30)
private object Api30Insets {
    fun extract(ins: WindowInsets, onChange: (Int, Int, Int, Int) -> Unit) {
        val sb = ins.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
        val statusVisible = ins.isVisible(WindowInsets.Type.statusBars())
        onChange(sb.left, if (statusVisible) sb.top else 0, sb.right, sb.bottom)
    }

    fun setStatusBarHidden(w: Window, hidden: Boolean) {
        val ctrl = w.insetsController ?: return
        ctrl.systemBarsBehavior = android.view.WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        if (hidden) ctrl.hide(WindowInsets.Type.statusBars())
        else ctrl.show(WindowInsets.Type.statusBars())
    }
}

/** Back handling that works from Android 4.0 through predictive back on 14+/16+. */
class BackDispatcher(private val act: Activity, private val onBack: () -> Unit, private val onProgress: ((Float) -> Unit)? = null, private val onCancel: (() -> Unit)? = null) {
    private var registered = false
    private var cb: Any? = null

    fun setEnabled(enabled: Boolean) {
        if (Build.VERSION.SDK_INT < 33 || enabled == registered) return
        if (enabled) {
            cb = Api33Back.register(act, onBack, onProgress, onCancel)
        } else {
            Api33Back.unregister(act, cb)
            cb = null
        }
        registered = enabled
    }
}

@TargetApi(33)
private object Api33Back {
    fun register(act: Activity, onBack: () -> Unit, onProgress: ((Float) -> Unit)?, onCancel: (() -> Unit)?): Any {
        val c: OnBackInvokedCallback = if (Build.VERSION.SDK_INT >= 34) Api34Back.create(onBack, onProgress, onCancel)
        else OnBackInvokedCallback { onBack() }
        act.onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, c)
        return c
    }
    fun unregister(act: Activity, cb: Any?) {
        (cb as? OnBackInvokedCallback)?.let { act.onBackInvokedDispatcher.unregisterOnBackInvokedCallback(it) }
    }
}

@TargetApi(34)
private object Api34Back {
    fun create(onBack: () -> Unit, onProgress: ((Float) -> Unit)?, onCancel: (() -> Unit)?): OnBackInvokedCallback =
        object : OnBackAnimationCallback {
            override fun onBackInvoked() = onBack()
            override fun onBackProgressed(backEvent: BackEvent) { onProgress?.invoke(backEvent.progress) }
            override fun onBackCancelled() { onCancel?.invoke() }
        }
}

/** Material 3 dialog / modal bottom sheet (edge-to-edge & IME-safe across Android 4.0 ICS – Android 17). */
class M3Dialog(private val ctx: Context) {
    private val dialog = Dialog(ctx, android.R.style.Theme_Translucent_NoTitleBar)
    private val card = ctx.vbox()
    private val buttons = ctx.hbox(Gravity.END or Gravity.CENTER_VERTICAL)
    private var content: View? = null
    private var sheetMode = false
    private var scrimView: View? = null
    private var sheetContainer: View? = null
    private var dismissing = false
    private var backdropDepthActive = false

    private fun releaseBackdropDepth() {
        if (backdropDepthActive) {
            backdropDepthActive = false
            ModalBackdropDepth.pop(ctx)
        }
    }

    init {
        val s = Theme.scheme
        val sol = app.soniva.AppTheme.isSolid()
        val gr = app.soniva.AppTheme.isGraphite()
        val rad = when { gr -> 16f; sol -> 18f; else -> Shape.XL }
        card.bgd = shape(if (sol || gr) s.surfaceContainer else s.surfaceContainerHigh, rad)
        card.setPadding(dp(24), dp(24), dp(24), dp(20))
        buttons.setPadding(0, dp(20), 0, 0)
    }

    /** Presents as a modern Material 3 Expressive / Apple HIG / Graphite edge-to-edge modal bottom sheet. */
    fun asBottomSheet() = apply {
        sheetMode = true
        val s = Theme.scheme
        val sol = app.soniva.AppTheme.isSolid()
        val gr = app.soniva.AppTheme.isGraphite()
        val r = dpf(when { gr -> 20f; sol -> 22f; else -> Shape.XL })
        card.bgd = GradientDrawable().apply {
            setColor(if (sol || gr) s.surfaceContainer else s.surfaceContainerHigh)
            cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
        }
        card.setPadding(dp(20), dp(10), dp(20), dp(18) + Insets.bottom)
        card.addView(View(ctx).apply {
            bgd = shape(s.onSurfaceVariant, 2.5f)
            alpha = if (sol || gr) 0.44f else 0.38f
        }, 0, lp(dp(36), dp(if (sol) 5 else 4), gravity = Gravity.CENTER_HORIZONTAL, b = dp(14)))
    }

    fun icon(path: String) = apply {
        card.addView(View(ctx).apply { bgd = IconDrawable(path, Theme.scheme.secondary) }, lp(dp(24), dp(24), gravity = Gravity.CENTER_HORIZONTAL, b = dp(14)))
    }
    fun title(t: String, centered: Boolean = false, bold: Boolean = false) = apply {
        card.addView(ctx.text(t, Type.HeadlineSmall, Theme.scheme.onSurface) {
            if (centered) gravity = Gravity.CENTER_HORIZONTAL
            if (bold) {
                typeface = Fonts.weight(700)
                if (App.sdk < 21) paint.isFakeBoldText = true
            }
        }, lp(MATCH, WRAP, b = dp(12)))
    }
    fun message(t: CharSequence) = apply { card.addView(ctx.text(t, Type.BodyMedium, Theme.scheme.onSurfaceVariant)) }
    fun view(v: View) = apply { content = v; card.addView(v, lp(t = dp(6))) }
    fun button(label: String, primary: Boolean = false, action: (M3Dialog) -> Unit) = apply {
        val b = M3Button(ctx, label, if (primary) BtnStyle.FILLED else BtnStyle.TEXT, BtnSize.S)
        b.setOnClickListener { action(this) }
        buttons.addView(b, lp(WRAP, WRAP, l = dp(8)))
    }
    fun onDismiss(fn: () -> Unit) = apply { userDismissListener = fn }
    private var userDismissListener: (() -> Unit)? = null

    fun dismiss() {
        if (dismissing) return
        dismissing = true
        releaseBackdropDepth()
        if (sheetMode) {
            scrimView?.springs?.alpha?.animateTo(0f, Motion.effectsFast)
            val sheet = sheetContainer ?: card
            val off = sheet.height.toFloat().coerceAtLeast(dpf(260f)) + dpf(48f)
            sheet.springs.ty.animateTo(off, Motion.spatialFast) { try { dialog.dismiss() } catch (_: Throwable) { } }
        } else {
            scrimView?.springs?.alpha?.animateTo(0f, Motion.effectsFast)
            card.springs.scale.animateTo(0.92f, Motion.effectsFast)
            card.springs.alpha.animateTo(0f, Motion.effectsFast) { try { dialog.dismiss() } catch (_: Throwable) { } }
        }
    }

    fun show(): M3Dialog {
        if (buttons.childCount > 0) card.addView(buttons, lp())
        val dm = ctx.resources.displayMetrics
        val maxW = if (sheetMode) minOf(dm.widthPixels, dp(560)) else minOf(dm.widthPixels - dp(40), dp(440))
        val scroll = ScrollView(ctx).apply {
            isFillViewport = false
            isVerticalScrollBarEnabled = false
            addView(card)
        }
        val hMargin = if (sheetMode) 0 else dp(20)
        val bMargin = if (sheetMode) 0 else dp(20)
        val scrim = View(ctx).apply {
            setBackgroundColor(0x78000000.toInt())
            alpha = 0f
            setOnClickListener { dismiss() }
        }
        val insetHost = FrameLayout(ctx).apply {
            addView(scroll, flp(maxW, WRAP, (if (sheetMode) Gravity.BOTTOM else Gravity.CENTER) or Gravity.CENTER_HORIZONTAL, hMargin, maxOf(dp(16), Insets.top + dp(12)), hMargin, bMargin))
        }
        val root = FrameLayout(ctx).apply {
            addView(scrim, flp(MATCH, MATCH))
            addView(insetHost, flp(MATCH, MATCH))
        }
        scrimView = scrim
        sheetContainer = scroll
        card.isClickable = true
        dialog.setContentView(root)
        dialog.setOnDismissListener {
            releaseBackdropDepth()
            Snack.detachOverlayRoot(root)
            if (ctx is Activity && Insets.statusBarHidden) {
                Insets.setStatusBarHidden(ctx, true)
                ctx.window?.decorView?.postDelayed({
                    if (Insets.statusBarHidden) Insets.setStatusBarHidden(ctx, true)
                }, 120L)
            }
            userDismissListener?.invoke()
        }
        Snack.attachOverlayRoot(root)
        dialog.setOnKeyListener { _, keyCode, event ->
            if (keyCode == android.view.KeyEvent.KEYCODE_BACK && event.action == android.view.KeyEvent.ACTION_UP) {
                dismiss(); true
            } else false
        }
        val hideSb = Insets.statusBarHidden
        dialog.window?.let { win ->
            win.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            win.setWindowAnimations(0)
            @Suppress("DEPRECATION")
            win.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
            win.setLayout(MATCH, MATCH)
            if (sheetMode) {
                insetHost.setPadding(Insets.left, Insets.top, Insets.right, 0)
                card.setPadding(dp(20), dp(10), dp(20), dp(18) + Insets.bottom)
            } else {
                insetHost.setPadding(Insets.left, Insets.top, Insets.right, Insets.bottom)
            }
            if (Build.VERSION.SDK_INT >= 21) Api21DialogWin.setup(win)
            if (Build.VERSION.SDK_INT >= 30) {
                Api30DialogInsets.attach(win, insetHost, if (sheetMode) card else null, dp(20), dp(10), dp(20), dp(18), hideStatusBar = hideSb)
            }
            // Prevent SystemUI from flashing the status bar when opening a sheet/dialog in fullscreen landscape!
            if (hideSb) {
                win.addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
                Insets.applyWindowStatusBarHidden(win, true, Theme.scheme.dark)
            }
        }
        if (sheetMode) scroll.visibility = View.INVISIBLE
        backdropDepthActive = true
        ModalBackdropDepth.push(ctx)
        dialog.show()
        if (hideSb) {
            dialog.window?.let { win ->
                Insets.applyWindowStatusBarHidden(win, true, Theme.scheme.dark)
                win.clearFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
                win.decorView.post {
                    if (Insets.statusBarHidden) Insets.applyWindowStatusBarHidden(win, true, Theme.scheme.dark)
                }
            }
        }
        if (Build.VERSION.SDK_INT >= 30) Api30DialogInsets.request(insetHost)
        scrim.springs.alpha.snapTo(0f)
        scrim.springs.alpha.animateTo(1f, Motion.effectsDefault)
        if (sheetMode) {
            scroll.post {
                val off = scroll.height.toFloat().coerceAtLeast(dpf(260f)) + dpf(48f)
                scroll.visibility = View.VISIBLE
                scroll.springs.ty.snapTo(off)
                scroll.springs.ty.animateTo(0f, Motion.liquid)
            }
        } else {
            card.alpha = 0f; card.scaleX = 0.88f; card.scaleY = 0.88f
            card.springs.scale.snapTo(0.88f)
            card.springs.scale.animateTo(1f, Motion.spatialDefault)
            card.springs.alpha.animateTo(1f, Motion.effectsDefault)
        }
        return this
    }

    companion object {
        fun input(ctx: Context, hint: String, multiline: Boolean = true): EditText = EditText(ctx).apply {
            this.hint = hint
            type(Type.BodyMedium, Theme.scheme.onSurface)
            setHintTextColor(Theme.scheme.onSurfaceVariant)
            bgd = shape(Theme.scheme.surfaceContainerHighest, if (app.soniva.AppTheme.isGraphite()) 10f else Shape.M)
            setPadding(dp(16), dp(13), dp(16), dp(13))
            if (multiline) { minLines = 3; maxLines = 6; inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS }
            else { setSingleLine(); inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS }
        }
    }
}

/**
 * App-wide modal backdrop depth controller applied automatically to every [M3Dialog] popup & bottom sheet:
 * smoothly pushes the underlying Activity content slightly back into depth (`1.00 -> 0.958` scale) while
 * seamlessly extending all 4 edges (including top/bottom header & tab gradients!) off-screen via a scale-synced
 * [Shader.TileMode.CLAMP] snapshot behind [target], then GPU-blurs the parent container (API 31+) as one unified plane.
 */
internal object ModalBackdropDepth {
    private class EdgeBleedView(ctx: Context) : View(ctx) {
        private var shader: android.graphics.BitmapShader? = null
        var contentScale: Float = 1f
            set(v) {
                val c = v.coerceIn(0.85f, 1.05f)
                if (kotlin.math.abs(field - c) > 0.0005f) {
                    field = c
                    invalidate()
                }
            }
        var bmp: android.graphics.Bitmap? = null
            set(v) {
                val old = field
                field = v
                shader = if (v != null && !v.isRecycled) {
                    android.graphics.BitmapShader(v, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
                } else null
                if (old != null && old !== v && !old.isRecycled) old.recycle()
                invalidate()
            }
        private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG or android.graphics.Paint.FILTER_BITMAP_FLAG)
        private val mtx = android.graphics.Matrix()

        override fun onDraw(canvas: android.graphics.Canvas) {
            val w = width.toFloat(); val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            val b = bmp
            val sh = shader
            if (b != null && sh != null && !b.isRecycled && b.width > 0 && b.height > 0) {
                // Align snapshot pixel-for-pixel with receding target's exact scale: CLAMP extends top/bottom gradients
                // and left/right borders seamlessly all the way off-screen with 0.0 RGB discontinuity!
                val sc = contentScale
                mtx.reset()
                mtx.setScale((w * sc) / b.width.toFloat(), (h * sc) / b.height.toFloat())
                mtx.postTranslate(w * (1f - sc) * 0.5f, h * (1f - sc) * 0.5f)
                sh.setLocalMatrix(mtx)
                paint.shader = sh
                canvas.drawRect(0f, 0f, w, h, paint)
                paint.shader = null
            } else {
                canvas.drawColor(Theme.scheme.surface)
            }
        }

        override fun onDetachedFromWindow() {
            bmp = null
            super.onDetachedFromWindow()
        }
    }

    private class HostState(val content: ViewGroup, val target: View) {
        var count = 0
        var lastBucket = 0
        var bleedView: EdgeBleedView? = null
        val spring = Spring(0f, SpringSpec(210f, 0.94f)) { p -> apply(p) }

        fun attachBleed() {
            if (bleedView != null && bleedView?.parent === content) return
            val bv = EdgeBleedView(content.context).apply {
                contentScale = target.scaleX.coerceIn(0.90f, 1f)
                bmp = captureBackdropEdge(target)
            }
            bleedView = bv
            content.addView(bv, 0, FrameLayout.LayoutParams(MATCH, MATCH))
        }

        private fun detachBleed() {
            val bv = bleedView ?: return
            bleedView = null
            try { content.removeView(bv) } catch (_: Throwable) { }
            bv.bmp = null
        }

        fun apply(raw: Float) {
            val p = raw.coerceIn(0f, 1f)
            val sc = 1f - 0.042f * p
            if (target.width > 0 && target.height > 0) {
                target.pivotX = target.width * 0.5f
                target.pivotY = target.height * 0.5f
            }
            target.scaleX = sc
            target.scaleY = sc
            bleedView?.contentScale = sc
            if (Build.VERSION.SDK_INT >= 31) {
                // Blur the parent content container (EdgeBleedView + receding target together) so all edges & gradients stay seamless
                val bucket = (p * 16f + 0.5f).toInt().coerceIn(0, 16)
                if (bucket != lastBucket) {
                    lastBucket = bucket
                    Api31ModalBlur.apply(content, bucket)
                }
            } else {
                target.alpha = 1f - 0.08f * p
            }
            if (count == 0 && p <= 0.004f) {
                target.scaleX = 1f
                target.scaleY = 1f
                target.alpha = 1f
                if (Build.VERSION.SDK_INT >= 31 && lastBucket != 0) {
                    lastBucket = 0
                    Api31ModalBlur.apply(content, 0)
                }
                detachBleed()
            }
        }
    }

    private fun captureBackdropEdge(target: View): android.graphics.Bitmap? {
        val w = target.width; val h = target.height
        if (w <= 0 || h <= 0) return null
        return try {
            // Keep GlassLayout top/bottom fade gradients intact (do NOT set Blur.capturing = true!).
            // On API 31+, content's GPU RenderEffect handles blurring cleanly so skip CPU pre-blur for exact 0-seam edge match.
            val maxSide = if (Build.VERSION.SDK_INT >= 31) 480f else 220f
            val sc = (maxSide / maxOf(w, h).toFloat()).coerceAtMost(0.5f)
            val bw = (w * sc).toInt().coerceIn(32, maxSide.toInt())
            val bh = (h * sc).toInt().coerceIn(32, maxSide.toInt())
            val bmp = android.graphics.Bitmap.createBitmap(bw, bh, android.graphics.Bitmap.Config.ARGB_8888)
            val c = android.graphics.Canvas(bmp)
            c.drawColor(Theme.scheme.surface)
            c.scale(bw / w.toFloat(), bh / h.toFloat())
            target.draw(c)
            if (Build.VERSION.SDK_INT < 31) {
                Blur.blur(bmp, radius = 3, passes = 2)
            }
            bmp
        } catch (_: Throwable) {
            null
        }
    }

    private val hosts = java.util.WeakHashMap<Activity, HostState>()

    private fun resolveActivity(ctx: Context): Activity? {
        var c: Context? = ctx
        while (c is ContextWrapper) {
            if (c is Activity) return c
            c = c.baseContext
        }
        return c as? Activity
    }

    private fun findMainChild(content: ViewGroup): View? {
        for (i in 0 until content.childCount) {
            val ch = content.getChildAt(i)
            if (ch !is EdgeBleedView) return ch
        }
        return null
    }

    fun push(ctx: Context) {
        val act = resolveActivity(ctx) ?: return
        val content = act.findViewById<View>(android.R.id.content) as? ViewGroup ?: return
        val target = findMainChild(content) ?: return
        var st = hosts[act]
        if (st == null || st.target !== target || st.content !== content) {
            st = HostState(content, target)
            hosts[act] = st
        }
        st.count++
        if (st.count == 1) {
            st.attachBleed()
            st.spring.animateTo(1f, SpringSpec(210f, 0.94f))
        }
    }

    fun pop(ctx: Context) {
        val act = resolveActivity(ctx) ?: return
        val st = hosts[act] ?: return
        st.count = (st.count - 1).coerceAtLeast(0)
        if (st.count == 0) {
            st.spring.animateTo(0f, SpringSpec(240f, 0.96f))
        }
    }
}

@TargetApi(31)
private object Api31ModalBlur {
    private val cache = arrayOfNulls<RenderEffect>(17)
    private var lastDensity = -1f

    fun apply(v: View, bucket: Int) {
        val b = bucket.coerceIn(0, 16)
        if (b == 0) {
            v.setRenderEffect(null)
            return
        }
        val d = Theme.density.coerceAtLeast(0.5f)
        if (kotlin.math.abs(d - lastDensity) > 0.01f) {
            lastDensity = d
            cache.fill(null)
        }
        var eff = cache[b]
        if (eff == null) {
            val rPx = b * 0.55f * d
            eff = RenderEffect.createBlurEffect(rPx, rPx, Shader.TileMode.CLAMP)
            cache[b] = eff
        }
        v.setRenderEffect(eff)
    }
}

@TargetApi(21)
private object Api21DialogWin {
    @Suppress("DEPRECATION")
    fun setup(win: android.view.Window) {
        win.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
        win.statusBarColor = Color.TRANSPARENT
        win.navigationBarColor = Color.TRANSPARENT
        if (Build.VERSION.SDK_INT < 30) {
            win.decorView.systemUiVisibility =
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
        }
    }
}

@TargetApi(30)
private object Api30DialogInsets {
    fun attach(
        win: android.view.Window,
        root: View,
        sheetCard: View? = null,
        padL: Int = 0,
        padT: Int = 0,
        padR: Int = 0,
        padB: Int = 0,
        hideStatusBar: Boolean = false,
    ) {
        win.setDecorFitsSystemWindows(false)
        win.isNavigationBarContrastEnforced = false
        win.attributes = win.attributes.apply {
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        }
        root.setOnApplyWindowInsetsListener { v, ins ->
            if (hideStatusBar && ins.isVisible(WindowInsets.Type.statusBars())) {
                Api30Insets.setStatusBarHidden(win, true)
            }
            val sys = ins.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            val ime = ins.getInsets(WindowInsets.Type.ime())
            val effTop = if (hideStatusBar) 0 else sys.top
            if (sheetCard != null) {
                // Edge-to-edge bottom sheet: card background extends behind transparent nav bar; lift only for IME
                v.setPadding(sys.left, effTop, sys.right, ime.bottom)
                val navPad = (sys.bottom - ime.bottom).coerceAtLeast(0)
                sheetCard.setPadding(padL, padT, padR, padB + navPad)
            } else {
                v.setPadding(sys.left, effTop, sys.right, maxOf(sys.bottom, ime.bottom))
            }
            ins
        }
    }

    fun request(root: View) {
        root.requestApplyInsets()
    }
}

/**
 * Unified bottom floating chip notification system for the entire app (Likes, DSEE/EQ live apply progress,
 * playlist updates, clipboard confirmations, errors). Slides & springs up from the bottom edge as a compact capsule chip,
 * and automatically attaches above any open M3Dialog bottom sheet when present.
 */
object Snack {
    private var overlayRootRef: java.lang.ref.WeakReference<FrameLayout>? = null
    private var activeChipRef: java.lang.ref.WeakReference<NoticeChipView>? = null
    private var activeHostRef: java.lang.ref.WeakReference<FrameLayout>? = null
    private var hideToken = 0
    private var chipGen = 0

    // Pure slide-only motion (no fade, no scale/resize)
    private val slideSpec = SpringSpec(360f, 0.94f)

    internal fun attachOverlayRoot(root: FrameLayout) {
        overlayRootRef = java.lang.ref.WeakReference(root)
    }

    internal fun detachOverlayRoot(root: FrameLayout) {
        if (overlayRootRef?.get() === root) overlayRootRef = null
    }

    private fun resolveHost(fallback: FrameLayout?): FrameLayout? {
        val ov = overlayRootRef?.get()?.takeIf { it.windowToken != null || it.isShown }
        return ov ?: fallback
    }

    /** Computes vertical translation required to push the chip 100% below the bottom edge of the screen with zero fade. */
    fun computeOffscreenSlidePx(bottomMarginPx: Int, chipHeightPx: Int, minHeightPx: Int, extraClearancePx: Int): Float =
        (bottomMarginPx + maxOf(chipHeightPx, minHeightPx) + extraClearancePx).toFloat()

    /** Infers a contextual icon for standard app notifications (Likes, Pins, Deletes, Warnings, etc.). */
    fun inferIcon(msg: String): String = when {
        msg.contains("プレミアム") || msg.contains("非対応") -> Ic.LOCK
        msg.contains("失敗") || msg.contains("エラー") || msg.contains("できません") || msg.contains("ありません") -> Ic.WARNING
        msg.contains("高く評価しました") -> Ic.FAV
        msg.contains("高評価を取り消し") -> Ic.FAV_O
        msg.contains("ピン留め") -> Ic.PIN
        msg.contains("削除") || msg.contains("消去") -> Ic.DELETE
        msg.contains("セットリスト") || msg.contains("Mix") || msg.contains("イコライザ") -> Ic.EQUALIZER
        msg.contains("DSEE") || msg.contains("補完") || msg.contains("アイコン") -> Ic.SPARKLE
        msg.contains("キュー") || msg.contains("次に再生") || msg.contains("プレイリスト") -> Ic.QUEUE
        else -> Ic.CHECK
    }

    fun show(root: FrameLayout?, msg: String, action: String? = null, onAction: (() -> Unit)? = null, icon: String? = null) {
        val host = resolveHost(root) ?: return
        val ic = icon ?: inferIcon(msg)
        val isOverlay = host === overlayRootRef?.get()
        val chip = obtainOrCreateChip(host, isOverlay)
        chip.bindMessage(ic, msg, action) {
            dismissActive()
            onAction?.invoke()
        }
        scheduleAutoHide(if (action != null) 4500L else 2400L)
    }

    /** Shows animated bottom chip ("〇〇を適用中…" -> "〇〇を適用完了") for DSEE & Equalizer live updates. */
    fun showEffectApply(root: FrameLayout?, effectLabel: String, delayMs: Long) {
        val host = resolveHost(root) ?: return
        val isOverlay = host === overlayRootRef?.get()
        val chip = obtainOrCreateChip(host, isOverlay)
        val effDur = if (delayMs > 0L) delayMs.coerceIn(220L, 2600L) else 180L
        chip.bindEffectApply(effectLabel, effDur)
        scheduleAutoHide(effDur + 950L)
    }

    private fun obtainOrCreateChip(host: FrameLayout, @Suppress("UNUSED_PARAMETER") isOverlay: Boolean): NoticeChipView {
        // Play button bottom sits at 76dp + Insets.bottom (72dp on compact); 22dp + Insets.bottom places the 42dp chip's top
        // ~12dp directly below the Play button on Now Playing ("再生ボタンのちょい下くらい").
        val bottomMargin = dp(22) + Insets.bottom
        val existing = activeChipRef?.get()
        val existingHost = activeHostRef?.get()
        if (existing != null && existing.parent === host && existingHost === host) {
            ++chipGen
            existing.alpha = 1f
            existing.scaleX = 1f
            existing.scaleY = 1f
            (existing.layoutParams as? FrameLayout.LayoutParams)?.let { lp ->
                if (lp.bottomMargin != bottomMargin) {
                    lp.bottomMargin = bottomMargin
                    existing.layoutParams = lp
                }
            }
            existing.springs.ty.animateTo(0f, slideSpec)
            return existing
        }
        if (existing != null) {
            (existing.parent as? ViewGroup)?.removeView(existing)
        }
        ++chipGen
        val ctx = host.context
        val chip = NoticeChipView(ctx)
        host.addView(chip, flp(WRAP, WRAP, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL, dp(16), 0, dp(16), bottomMargin))
        activeChipRef = java.lang.ref.WeakReference(chip)
        activeHostRef = java.lang.ref.WeakReference(host)
        val startTy = computeOffscreenSlidePx(bottomMargin, 0, dp(68), dp(20))
        chip.alpha = 1f
        chip.scaleX = 1f
        chip.scaleY = 1f
        chip.springs.ty.snapTo(startTy)
        chip.springs.ty.animateTo(0f, slideSpec)
        return chip
    }

    private fun scheduleAutoHide(delayMs: Long) {
        val tok = ++hideToken
        App.main.postDelayed({
            if (tok == hideToken) dismissActive()
        }, delayMs)
    }

    fun refreshTheme() {
        activeChipRef?.get()?.refreshTheme()
    }

    fun dismissActive() {
        ++hideToken
        val chip = activeChipRef?.get() ?: return
        val host = activeHostRef?.get()
        val gen = ++chipGen
        val bm = (chip.layoutParams as? FrameLayout.LayoutParams)?.bottomMargin ?: (dp(22) + Insets.bottom)
        val exitTy = computeOffscreenSlidePx(bm, chip.height, dp(68), dp(20))
        chip.springs.ty.animateTo(exitTy, slideSpec) {
            if (gen == chipGen) {
                if (activeChipRef?.get() === chip) {
                    activeChipRef = null
                    activeHostRef = null
                }
                (chip.parent as? ViewGroup ?: host)?.removeView(chip)
            }
        }
    }

    @SuppressLint("ViewConstructor")
    private class NoticeChipView(ctx: Context) : LinearLayout(ctx) {
        private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val progPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val spinPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }
        private val rect = android.graphics.RectF()
        private val arcRect = android.graphics.RectF()
        private val clipPath = android.graphics.Path()

        private val leadView: View
        private val msgTv: TextView
        private val actionTv: TextView

        private var applyMode = false
        private var applyLabel = ""
        private var applyStartMs = 0L
        private var applyDurMs = 200L
        private var applyDoneAnnounced = false
        private var leadIconPath: String = Ic.CHECK

        init {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setWillNotDraw(false)
            minimumHeight = dp(42)
            setPadding(dp(14), dp(9), dp(16), dp(9))

            leadView = object : View(ctx) {
                override fun onDraw(c: Canvas) {
                    val s = Theme.scheme
                    val ev = app.soniva.AppTheme.isEverything()
                    val tint = when {
                        leadIconPath == Ic.WARNING -> s.error
                        ev -> s.onSurface
                        else -> s.primary
                    }
                    if (applyMode) {
                        val elapsed = (android.os.SystemClock.uptimeMillis() - applyStartMs).coerceAtLeast(0L)
                        if (elapsed < applyDurMs) {
                            spinPaint.color = tint
                            spinPaint.strokeWidth = dpf(1.9f)
                            val cx = width * 0.5f; val cy = height * 0.5f
                            val r = minOf(width, height) * 0.38f
                            val deg = ((elapsed % 650L) / 650f) * 360f
                            arcRect.set(cx - r, cy - r, cx + r, cy + r)
                            c.drawArc(arcRect, deg, 250f, false, spinPaint)
                            postInvalidateOnAnimation()
                            this@NoticeChipView.postInvalidateOnAnimation()
                            return
                        }
                    }
                    val d = IconDrawable(if (applyMode) Ic.CHECK else leadIconPath, tint, width.coerceAtLeast(dp(18)))
                    d.setBounds(0, 0, width, height)
                    d.draw(c)
                }
            }
            addView(leadView, lp(dp(18), dp(18), r = dp(9)))

            msgTv = ctx.text("", Type.LabelLarge, Theme.scheme.onSurface, 2) {
                typeface = Fonts.weight(600)
                if (App.sdk < 21) paint.isFakeBoldText = true
                maxWidth = (ctx.resources.displayMetrics.widthPixels - dp(120)).coerceAtLeast(dp(160))
            }
            addView(msgTv, lp(WRAP, WRAP))

            actionTv = ctx.text("", Type.LabelLarge, Theme.scheme.primary, 1) {
                typeface = Fonts.weight(700)
                if (App.sdk < 21) paint.isFakeBoldText = true
                setPadding(dp(10), dp(4), dp(6), dp(4))
                visibility = View.GONE
            }
            Press.attach(actionTv, 0.93f)
            addView(actionTv, lp(WRAP, WRAP, l = dp(6)))
        }

        fun refreshTheme() {
            val s = Theme.scheme
            msgTv.setTextColor(s.onSurface)
            actionTv.setTextColor(s.primary)
            leadView.invalidate()
            invalidate()
        }

        fun bindMessage(icon: String, msg: String, action: String?, onAction: () -> Unit) {
            applyMode = false
            leadIconPath = icon
            val s = Theme.scheme
            msgTv.text = msg
            msgTv.setTextColor(s.onSurface)
            if (action != null) {
                actionTv.text = action
                actionTv.setTextColor(s.primary)
                actionTv.visibility = View.VISIBLE
                actionTv.setOnClickListener { onAction() }
            } else {
                actionTv.visibility = View.GONE
                actionTv.setOnClickListener(null)
            }
            leadView.invalidate()
            invalidate()
        }

        fun bindEffectApply(label: String, durMs: Long) {
            applyMode = true
            applyLabel = label
            applyStartMs = android.os.SystemClock.uptimeMillis()
            applyDurMs = durMs.coerceAtLeast(150L)
            applyDoneAnnounced = false
            leadIconPath = Ic.CHECK
            actionTv.visibility = View.GONE
            msgTv.setTextColor(Theme.scheme.onSurface)
            msgTv.text = "${label}を適用中…"
            leadView.invalidate()
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat(); val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            val s = Theme.scheme
            val ev = app.soniva.AppTheme.isEverything()
            val gr = app.soniva.AppTheme.isGraphite()
            val rad = h * 0.5f
            rect.set(dpf(0.75f), dpf(0.75f), w - dpf(0.75f), h - dpf(0.75f))

            val baseBg = when {
                ev -> s.surfaceContainerHigh
                gr -> s.surfaceContainerHighest
                else -> ColorMath.blend(s.surfaceContainerHighest, s.primaryContainer, if (s.dark) 0.28f else 0.34f)
            }
            bgPaint.color = baseBg
            canvas.drawRoundRect(rect, rad, rad, bgPaint)

            if (applyMode) {
                val elapsed = (android.os.SystemClock.uptimeMillis() - applyStartMs).coerceAtLeast(0L)
                val prog = (elapsed.toFloat() / applyDurMs.toFloat()).coerceIn(0f, 1f)
                val done = elapsed >= applyDurMs
                if (done && !applyDoneAnnounced) {
                    applyDoneAnnounced = true
                    msgTv.text = "${applyLabel}を適用完了"
                    leadView.invalidate()
                }
                canvas.save()
                clipPath.reset()
                clipPath.addRoundRect(rect, rad, rad, android.graphics.Path.Direction.CW)
                canvas.clipPath(clipPath)
                val accent = if (ev) s.onSurface else s.primary
                progPaint.color = ColorMath.withAlpha(accent, if (done) 0.18f else 0.15f)
                canvas.drawRect(0f, 0f, w * prog, h, progPaint)
                canvas.restore()
                if (!done) postInvalidateOnAnimation()
            }
        }
    }
}
