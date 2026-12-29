package app.soniva.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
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
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import app.soniva.AppTheme
import app.soniva.PlayerTheme
import app.soniva.WaveformPos
import app.soniva.player.WaveformMath
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

fun shape(
    color: Int,
    radiusDp: Float,
    @Suppress("UNUSED_PARAMETER") strokeColor: Int = 0,
    @Suppress("UNUSED_PARAMETER") strokeDp: Float = 0f,
): GradientDrawable =
    GradientDrawable().apply {
        setColor(color)
        cornerRadius = dpf(radiusDp)
    }

/** Liquid press feedback: soft squish on touch, jelly spring back on release. */
object Press {
    @SuppressLint("ClickableViewAccessibility")
    fun attach(v: View, scaleTo: Float = 0.92f, listener: ((Boolean) -> Unit)? = null) {
        v.setOnTouchListener { view, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    if (view.width > 0 && view.height > 0) {
                        view.pivotX = view.width * 0.5f
                        view.pivotY = view.height * 0.5f
                    }
                    view.springs.scale.animateTo(scaleTo, Motion.effectsFast)
                    listener?.invoke(true)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (view.width > 0 && view.height > 0) {
                        view.pivotX = view.width * 0.5f
                        view.pivotY = view.height * 0.5f
                    }
                    view.springs.scale.animateTo(1f, Motion.liquid); listener?.invoke(false)
                }
            }
            false
        }
    }
}

fun View.onTap(scale: Float = 0.92f, block: (View) -> Unit): View {
    setOnClickListener { block(it) }
    Press.attach(this, scale)
    return this
}

enum class BtnStyle { FILLED, TONAL, OUTLINED, TEXT, ELEVATED }
enum class BtnSize(val h: Int, val pad: Int, val icon: Int, val type: Type, val square: Float, val pressed: Float) {
    XS(32, 12, 20, Type.LabelLarge, 12f, 8f),
    S(40, 16, 20, Type.LabelLarge, 12f, 8f),
    M(56, 24, 24, Type.TitleMedium, 16f, 12f),
    L(96, 48, 32, Type.HeadlineSmall, 28f, 16f),
    XL(136, 64, 40, Type.HeadlineLarge, 28f, 16f)
}

/** M3 Expressive common button with shape-morph on press. */
@SuppressLint("ViewConstructor")
class M3Button(ctx: Context, label: CharSequence, var style: BtnStyle = BtnStyle.FILLED, val size: BtnSize = BtnSize.S, icon: String? = null, val round: Boolean = true) : TextView(ctx) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private val baseRadius get() = if (round) dpf(size.h / 2f) else dpf(size.square)
    private val corner = Spring(0f, Motion.spatialFast) { invalidate() }
    private var iconPath = icon
    var containerColor = 0
    var contentColor = 0

    init {
        text = label
        type(size.type)
        gravity = Gravity.CENTER
        setSingleLine(); ellipsize = TextUtils.TruncateAt.END
        val effMinH = if (AppTheme.isSolid() && size.h in 36..43) HigLayout.MIN_HIT_TARGET_DP else size.h
        minHeight = dp(effMinH); minimumHeight = dp(effMinH)
        setPadding(dp(size.pad), 0, dp(size.pad), 0)
        setWillNotDraw(false)
        corner.snapTo(baseRadius)
        applyColors()
        Press.attach(this, 0.95f) { down -> corner.animateTo(if (down) dpf(size.pressed) else baseRadius, Motion.spatialFast) }
    }

    fun applyColors(s: Scheme = Theme.scheme) {
        when (style) {
            BtnStyle.FILLED -> { containerColor = s.primary; contentColor = s.onPrimary }
            BtnStyle.TONAL -> { containerColor = s.secondaryContainer; contentColor = s.onSecondaryContainer }
            BtnStyle.OUTLINED -> { containerColor = s.surfaceContainerHigh; contentColor = s.onSurface }
            BtnStyle.TEXT -> { containerColor = 0; contentColor = s.primary }
            BtnStyle.ELEVATED -> { containerColor = s.surfaceContainerLow; contentColor = s.primary }
        }
        setColors(containerColor, contentColor)
    }

    fun setColors(container: Int, content: Int) {
        containerColor = container; contentColor = content
        setTextColor(content)
        val ip = iconPath
        if (ip != null) {
            val d = IconDrawable(ip, content, dp(size.icon)).apply { setBounds(0, 0, dp(size.icon), dp(size.icon)) }
            setCompoundDrawables(d, null, null, null)
            compoundDrawablePadding = dp(8)
        }
        invalidate()
    }

    fun setIcon(path: String?) { iconPath = path; setColors(containerColor, contentColor) }

    override fun setEnabled(enabled: Boolean) {
        super.setEnabled(enabled)
        alpha = if (enabled) 1f else 0.38f
    }

    override fun onDraw(canvas: Canvas) {
        // single-line TextViews may be scrolled horizontally to centre the text – draw the container in view space
        rect.set(scrollX.toFloat(), scrollY.toFloat(), scrollX + width.toFloat(), scrollY + height.toFloat())
        val matP = Theme.materialAppP
        val solP = Theme.appThemeP
        val grP = Theme.graphiteAppP
        val evP = Theme.everythingAppP
        val matR = min(corner.value, height / 2f)
        val solR = min(dpf(if (size.h >= 48) 14f else 12f), height / 2f)
        val grR = min(dpf(if (size.h >= 48) 12f else 10f), height / 2f)
        val evR = min(dpf(7f), height / 2f)
        val r = (matR * matP + solR * solP + grR * grP + evR * evP).coerceAtMost(height / 2f)
        if (containerColor != 0) { paint.color = containerColor; canvas.drawRoundRect(rect, r, r, paint) }
        super.onDraw(canvas)
    }
}

enum class IconStyle { STANDARD, FILLED, TONAL, OUTLINED, GLASS }

/** M3 Expressive icon button (supports toggle + round↔square shape morph). */
@SuppressLint("ViewConstructor")
class IconBtn(ctx: Context, var icon: String, var style: IconStyle = IconStyle.STANDARD, val sizeDp: Int = 40, val iconDp: Int = 24, val widthDp: Int = sizeDp) : View(ctx) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.style = Paint.Style.STROKE; strokeWidth = dpf(1f) }
    private val rect = RectF()
    var selectedIcon: String? = null
    var toggled = false
        set(v) { field = v; corner.animateTo(targetRadius(false), Motion.spatialFast); refresh() }
    var tint: Int? = null
        set(v) { field = v; refresh() }
    var containerTint: Int? = null
        set(v) { field = v; invalidate() }
    /** Optional centered circular outline ring (used by "Lean" transport controls). */
    var ringColor: Int = 0
        set(v) { if (field != v) { field = v; invalidate() } }
    var ringWidthDp: Float = 1.5f
        set(v) { if (field != v) { field = v; invalidate() } }
    /** When true, always keeps a perfect circular container even while pressed. */
    var forceCircle: Boolean = false
        set(v) { if (field != v) { field = v; corner.snapTo(targetRadius(false)); invalidate() } }
    private val corner = Spring(dpf(sizeDp / 2f), Motion.spatialFast) { invalidate() }
    private var drawable = IconDrawable(icon, 0, dp(iconDp))

    init {
        isClickable = true
        Press.attach(this, 0.88f) { down -> corner.animateTo(targetRadius(down), Motion.spatialFast) }
        refresh()
    }

    private fun targetRadius(down: Boolean): Float = when {
        forceCircle -> dpf(sizeDp / 2f)
        down -> dpf(sizeDp * 0.25f)
        toggled && style != IconStyle.STANDARD -> dpf(sizeDp * 0.3f)
        else -> dpf(sizeDp / 2f)
    }

    fun setIconPath(p: String) { icon = p; refresh() }

    fun refresh() {
        val s = Theme.scheme
        val color = tint ?: when (style) {
            IconStyle.STANDARD -> if (toggled) s.primary else s.onSurfaceVariant
            IconStyle.FILLED -> if (toggled || selectedIcon == null) s.onPrimary else s.primary
            IconStyle.TONAL -> s.onSecondaryContainer
            IconStyle.OUTLINED -> if (toggled) s.inverseOnSurface else s.onSurfaceVariant
            IconStyle.GLASS -> s.onSurface
        }
        drawable = IconDrawable(if (toggled && selectedIcon != null) selectedIcon!! else icon, color, dp(iconDp))
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(dp(widthDp), dp(sizeDp))
    }

    override fun onDraw(canvas: Canvas) {
        val s = Theme.scheme
        rect.set(0f, 0f, width.toFloat(), height.toFloat())
        val r = min(corner.value, height / 2f)
        val c = containerTint ?: when (style) {
            IconStyle.STANDARD -> 0
            IconStyle.FILLED -> if (toggled || selectedIcon == null) s.primary else s.surfaceContainerHighest
            IconStyle.TONAL -> s.secondaryContainer
            IconStyle.OUTLINED -> if (toggled) s.inverseSurface else s.surfaceContainerHigh
            IconStyle.GLASS -> ColorMath.withAlpha(s.onSurface, 0.10f)
        }
        if (c != 0) { paint.color = c; canvas.drawRoundRect(rect, r, r, paint) }
        if (ringColor != 0 && Color.alpha(ringColor) > 1) {
            val sw = dpf(ringWidthDp)
            stroke.strokeWidth = sw
            stroke.color = ringColor
            val rad = (min(width, height) - sw) * 0.5f - dpf(1f)
            if (rad > 2f) canvas.drawCircle(width * 0.5f, height * 0.5f, rad, stroke)
        }
        val fit = (min(width, height).toFloat() / dpf(sizeDp.toFloat()).coerceAtLeast(1f)).coerceIn(0.4f, 1f)
        val isz = (dp(iconDp) * fit).roundToInt().coerceAtLeast(dp(10))
        val l = (width - isz) / 2; val t = (height - isz) / 2
        drawable.setBounds(l, t, l + isz, t + isz)
        drawable.draw(canvas)
    }
}

/** Rounded / circular artwork view with placeholder and cross-fade. */
class ArtView(ctx: Context) : View(ctx) {
    var radiusDp = Shape.M
        set(v) { field = v; invalidate() }
    var circle = false
    var placeholderIcon: String = Ic.NOTE
        set(v) { field = v; placeholderDrawable = null }
    private var placeholderDrawable: IconDrawable? = null
    private var bitmap: Bitmap? = null
    private var prevBitmap: Bitmap? = null
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val prevPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val bg = Paint(Paint.ANTI_ALIAS_FLAG)
    private val m = Matrix()
    private val prevM = Matrix()
    private val rect = RectF()
    private var fade = 1f
    private val fadeSpring = Spring(1f, Motion.effectsSlow) { fade = it.coerceIn(0f, 1f); invalidate() }
    var url: String? = null
    var onBitmap: ((Bitmap?) -> Unit)? = null
    var aspect = 1f // height = width * aspect when measured with exact width only
    var borderColor = 0
        set(v) { if (field != v) { field = v; invalidate() } }
    var dimAlpha = 0f // optional pause-dim dark veil matched to Solid player scrim (0..1)
        set(v) { val c = v.coerceIn(0f, 1f); if (abs(field - c) > 0.002f) { field = c; invalidate() } }
    var edgeFeatherV = 0f // 0=crisp top/bottom, 1=softly feathered top/bottom matching SolidBleed
        set(v) { val c = v.coerceIn(0f, 1f); if (abs(field - c) > 0.003f) { field = c; invalidate() } }
    var edgeFeatherH = 0f // 0=crisp left/right, 1=softly feathered left/right for seamless 4-sided Solid morph
        set(v) { val c = v.coerceIn(0f, 1f); if (abs(field - c) > 0.003f) { field = c; invalidate() } }
    var edgeFeatherSpanV = 0.16f // feather band fraction along Y (asymmetric primary=0.16/0.20, symmetric secondary=0.07..0.14)
        set(v) { val c = v.coerceIn(0.03f, 0.30f); if (abs(field - c) > 0.003f) { field = c; invalidate() } }
    var edgeFeatherSpanH = 0.14f // feather band fraction along X
        set(v) { val c = v.coerceIn(0.03f, 0.30f); if (abs(field - c) > 0.003f) { field = c; invalidate() } }
    var edgeFeatherLandscape = false
        set(v) { if (field != v) { field = v; featherGradV = null; featherGradH = null; invalidate() } }
    private val featherPaintV = Paint(Paint.ANTI_ALIAS_FLAG).apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN) }
    private val featherPaintH = Paint(Paint.ANTI_ALIAS_FLAG).apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN) }
    private var featherGradV: LinearGradient? = null
    private var featherGradH: LinearGradient? = null
    private var fKeyW = -1
    private var fKeyH = -1
    private var fKeyVBucket = -1
    private var fKeyHBucket = -1

    fun setBitmap(b: Bitmap?, animate: Boolean = true) {
        if (b === bitmap) {
            onBitmap?.invoke(b)
            return
        }
        val old = bitmap
        bitmap = b
        if (b != null) {
            paint.shader = BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
            if (animate && sdk >= 21) {
                if (old != null && !old.isRecycled) {
                    prevBitmap = old
                    prevPaint.shader = BitmapShader(old, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
                } else {
                    prevBitmap = null
                    prevPaint.shader = null
                }
                fadeSpring.snapTo(0f)
                fadeSpring.animateTo(1f) {
                    prevBitmap = null
                    prevPaint.shader = null
                }
            } else {
                prevBitmap = null
                prevPaint.shader = null
                fadeSpring.snapTo(1f)
            }
        } else {
            prevBitmap = null
            prevPaint.shader = null
            paint.shader = null
            fadeSpring.snapTo(1f)
        }
        onBitmap?.invoke(b)
        invalidate()
    }

    fun load(u: String?, sizePx: Int = 0) {
        url = u
        ImageLoader.load(this, u, if (sizePx > 0) sizePx else maxOf(width, dp(120)))
    }

    /** Loads artwork immediately using any cached thumbnail on frame 0 while upgrading seamlessly to [sizePx]. */
    fun loadImmediate(u: String?, sizePx: Int = 0) {
        url = u
        ImageLoader.loadImmediate(this, u, if (sizePx > 0) sizePx else maxOf(width, dp(120)))
    }

    val currentBitmap get() = bitmap

    private fun drawArtwork(canvas: Canvas, r: Float) {
        val b = bitmap
        val pb = prevBitmap
        if (b == null || fade < 1f) {
            if (pb != null && !pb.isRecycled && b != null) {
                val ps = maxOf(width / pb.width.toFloat(), height / pb.height.toFloat())
                prevM.setScale(ps, ps)
                prevM.postTranslate((width - pb.width * ps) / 2f, (height - pb.height * ps) / 2f)
                prevPaint.shader?.setLocalMatrix(prevM)
                prevPaint.alpha = 255
                canvas.drawRoundRect(rect, r, r, prevPaint)
            } else {
                bg.color = Theme.scheme.surfaceContainerHighest
                canvas.drawRoundRect(rect, r, r, bg)
                if (b == null) {
                    val isz = min(width, height) * 0.4f
                    val d = placeholderDrawable ?: IconDrawable(placeholderIcon, Theme.scheme.onSurfaceVariant).also { it.alpha = 140; placeholderDrawable = it }
                    d.setBounds(((width - isz) / 2).toInt(), ((height - isz) / 2).toInt(), ((width + isz) / 2).toInt(), ((height + isz) / 2).toInt())
                    d.draw(canvas)
                }
            }
        }
        if (b != null && !b.isRecycled) {
            val s = maxOf(width / b.width.toFloat(), height / b.height.toFloat())
            m.setScale(s, s)
            m.postTranslate((width - b.width * s) / 2f, (height - b.height * s) / 2f)
            paint.shader?.setLocalMatrix(m)
            paint.alpha = (fade * 255).toInt().coerceIn(0, 255)
            canvas.drawRoundRect(rect, r, r, paint)
        }
        if (dimAlpha > 0.003f) {
            bg.color = ColorMath.withAlpha(Color.BLACK, dimAlpha)
            canvas.drawRoundRect(rect, r, r, bg)
        }
    }

    override fun onDraw(canvas: Canvas) {
        rect.set(0f, 0f, width.toFloat(), height.toFloat())
        val r = if (circle) min(width, height) / 2f else dpf(radiusDp)
        val hasV = edgeFeatherV > 0.005f
        val hasH = edgeFeatherH > 0.005f
        if (!hasV && !hasH) {
            drawArtwork(canvas, r)
            return
        }
        val wf = width.toFloat().coerceAtLeast(1f)
        val hf = height.toFloat().coerceAtLeast(1f)
        if (hasV) {
            val f = edgeFeatherV
            val span = edgeFeatherSpanV
            val vBucket = ((f * 40f).toInt() shl 8) or (span * 100f).toInt()
            if (featherGradV == null || fKeyH != height || fKeyVBucket != vBucket) {
                fKeyH = height; fKeyVBucket = vBucket
                val edgeA = ((1f - f) * 255f).toInt().coerceIn(0, 255) shl 24
                if (!edgeFeatherLandscape) {
                    val midTrailA = ((1f - 0.50f * f) * 255f).toInt().coerceIn(0, 255) shl 24
                    val stops = intArrayOf(edgeA, 0xFF000000.toInt(), 0xFF000000.toInt(), midTrailA, edgeA)
                    val pos = floatArrayOf(0f, 0.15f * f + 0.001f, 1f - 0.20f * f - 0.002f, 1f - 0.07f * f - 0.001f, 1f)
                    featherGradV = LinearGradient(0f, 0f, 0f, hf, stops, pos, Shader.TileMode.CLAMP)
                } else {
                    val stops = intArrayOf(edgeA, 0xFF000000.toInt(), 0xFF000000.toInt(), edgeA)
                    val pos = floatArrayOf(0f, span * f + 0.001f, 1f - span * f - 0.001f, 1f)
                    featherGradV = LinearGradient(0f, 0f, 0f, hf, stops, pos, Shader.TileMode.CLAMP)
                }
                featherPaintV.shader = featherGradV
            }
        }
        if (hasH) {
            val f = edgeFeatherH
            val span = edgeFeatherSpanH
            val hBucket = ((f * 40f).toInt() shl 8) or (span * 100f).toInt()
            if (featherGradH == null || fKeyW != width || fKeyHBucket != hBucket) {
                fKeyW = width; fKeyHBucket = hBucket
                val edgeA = ((1f - f) * 255f).toInt().coerceIn(0, 255) shl 24
                if (edgeFeatherLandscape) {
                    val midTrailA = ((1f - 0.50f * f) * 255f).toInt().coerceIn(0, 255) shl 24
                    val stops = intArrayOf(edgeA, 0xFF000000.toInt(), 0xFF000000.toInt(), midTrailA, edgeA)
                    val pos = floatArrayOf(0f, 0.15f * f + 0.001f, 1f - 0.20f * f - 0.002f, 1f - 0.07f * f - 0.001f, 1f)
                    featherGradH = LinearGradient(0f, 0f, wf, 0f, stops, pos, Shader.TileMode.CLAMP)
                } else {
                    val stops = intArrayOf(edgeA, 0xFF000000.toInt(), 0xFF000000.toInt(), edgeA)
                    val pos = floatArrayOf(0f, span * f + 0.001f, 1f - span * f - 0.001f, 1f)
                    featherGradH = LinearGradient(0f, 0f, wf, 0f, stops, pos, Shader.TileMode.CLAMP)
                }
                featherPaintH.shader = featherGradH
            }
        }
        @Suppress("DEPRECATION")
        val sc = canvas.saveLayer(0f, 0f, wf, hf, null, Canvas.ALL_SAVE_FLAG)
        drawArtwork(canvas, r)
        if (hasV) canvas.drawRect(rect, featherPaintV)
        if (hasH) canvas.drawRect(rect, featherPaintH)
        canvas.restoreToCount(sc)
    }
}

/** Theme-native filter chip (matte M3 Expressive in Material, capsule in Solid, bordered hardware tag in Everything). */
@SuppressLint("ViewConstructor")
class Chip(ctx: Context, label: String, var onSurfaceGlass: Boolean = false) : TextView(ctx) {
    var checked = false
        set(v) { field = v; refresh() }
    init {
        text = label
        type(Type.LabelLarge)
        gravity = Gravity.CENTER
        minHeight = dp(36)
        setPadding(dp(16), dp(6), dp(16), dp(6))
        isClickable = true
        Press.attach(this, 0.94f)
        refresh()
    }
    fun refresh() {
        val s = Theme.scheme
        val sol = Theme.appThemeP > 0.5f
        val gr = Theme.graphiteAppP > 0.5f
        val ev = Theme.everythingAppP > 0.5f
        minHeight = dp(if (sol) 38 else 36)
        val rad = when {
            sol -> Shape.FULL
            gr -> 10f
            ev -> 8f
            else -> Shape.M
        }
        typeface = when {
            ev -> Fonts.geistMono(context)
            gr -> Fonts.geist(context, semiBold = checked)
            else -> Fonts.weight(if (checked) 700 else 500)
        }
        if (sdk < 21) paint.isFakeBoldText = checked
        if (checked) {
            val bg = when {
                ev -> s.inverseSurface
                sol || gr -> s.primary
                else -> s.secondaryContainer
            }
            val fg = when {
                ev -> s.inverseOnSurface
                sol || gr -> s.onPrimary
                else -> s.onSecondaryContainer
            }
            bgd = shape(bg, rad)
            setTextColor(fg)
            if (ev || sol || gr) {
                setCompoundDrawables(null, null, null, null)
                setPadding(dp(16), dp(6), dp(16), dp(6))
            } else {
                val d = IconDrawable(Ic.CHECK, fg, dp(18)).apply { setBounds(0, 0, dp(18), dp(18)) }
                setCompoundDrawables(d, null, null, null); compoundDrawablePadding = dp(7)
                setPadding(dp(10), dp(6), dp(16), dp(6))
            }
        } else {
            val bg = when {
                ev || sol || gr -> s.surfaceContainer
                onSurfaceGlass -> if (!app.soniva.Prefs.blur) s.surfaceContainerHigh else ColorMath.withAlpha(s.surfaceContainerHigh, 0.6f)
                else -> s.surfaceContainer
            }
            bgd = shape(bg, rad)
            setTextColor(if (sol) s.onSurface else s.onSurfaceVariant)
            setCompoundDrawables(null, null, null, null)
            setPadding(dp(16), dp(6), dp(16), dp(6))
        }
    }
}

/** M3 Expressive loading indicator – a shape that continuously morphs between the expressive shape set. */
class LoadingIndicator(ctx: Context, val sizeDp: Int = 48, val contained: Boolean = false) : View(ctx) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bg = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private var t = 0f
    private val shapes: List<(Double) -> Double> = listOf(
        { a -> 1 + 0.07 * cos(10 * a) },                       // soft burst
        { a -> 1 + 0.10 * cos(9 * a) },                        // cookie 9
        { a -> 1 + 0.09 * cos(5 * a) },                        // pentagon
        { a -> 1 / sqrt((cos(a) * cos(a)) + (sin(a) / 0.62).let { it * it }) },  // pill
        { a -> 1 + 0.05 * cos(8 * a) },                        // sunny
        { a -> 1 + 0.13 * cos(4 * a) },                        // cookie 4
        { a -> 1 / sqrt((cos(a) * cos(a)) + (sin(a) / 0.78).let { it * it }) }   // oval
    )
    private val tick: (Float) -> Boolean = { dt -> t += dt; invalidate(); isShown }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); Ticker.add(tick) }
    override fun onDetachedFromWindow() { Ticker.remove(tick); super.onDetachedFromWindow() }
    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility == VISIBLE && windowToken != null) Ticker.add(tick)
    }

    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(dp(sizeDp), dp(sizeDp))

    private val arcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val arcRect = RectF()

    override fun onDraw(canvas: Canvas) {
        val s = Theme.scheme
        val cx = width / 2f; val cy = height / 2f
        val grP = Theme.graphiteAppP.coerceIn(0f, 1f)
        val evP = Theme.everythingAppP.coerceIn(0f, 1f)
        if (contained) {
            bg.color = if (evP > 0.5f || grP > 0.5f) s.surfaceContainer else s.primaryContainer
            canvas.drawCircle(cx, cy, width / 2f, bg)
        }
        val orgW = (1f - evP - grP).coerceIn(0f, 1f)
        if (orgW > 0.01f) {
            paint.color = ColorMath.withAlpha(if (contained) s.onPrimaryContainer else s.primary, orgW)
            val period = 0.65f
            val idx = (t / period).toInt()
            val raw = (t % period) / period
            val e = 1f - (1f - raw) * (1f - raw) * (1f + 2.2f * raw)
            val a = shapes[idx % shapes.size]; val b = shapes[(idx + 1) % shapes.size]
            val rot = t * 2.2f + idx * 0.6f + e * 0.8f
            val baseR = width * (if (contained) 0.30f else 0.40f)
            path.reset()
            val steps = 96
            for (i in 0..steps) {
                val ang = i * 2 * PI / steps
                val r = baseR * (a(ang) * (1 - e) + b(ang) * e)
                val x = cx + (r * cos(ang + rot)).toFloat()
                val y = cy + (r * sin(ang + rot)).toFloat()
                if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            path.close()
            canvas.drawPath(path, paint)
        }
        if (grP > 0.01f) {
            // Sleek modern precision ring spinner (non-Material, non-Nothing)
            val ringR = width * (if (contained) 0.27f else 0.33f)
            val sw = (width * 0.075f).coerceAtLeast(dpf(2.0f))
            arcPaint.strokeWidth = sw
            arcRect.set(cx - ringR, cy - ringR, cx + ringR, cy + ringR)
            arcPaint.color = ColorMath.withAlpha(s.onSurfaceVariant, 0.18f * grP)
            canvas.drawArc(arcRect, 0f, 360f, false, arcPaint)
            arcPaint.color = ColorMath.withAlpha(s.primary, grP)
            val startDeg = (t * 260f) % 360f
            val sweepDeg = 76f + 135f * (0.5f + 0.5f * sin(t * 3.1f))
            canvas.drawArc(arcRect, startDeg, sweepDeg, false, arcPaint)
        }
        if (evP > 0.01f) {
            // Authentic Nothing 8-dot circular Glyph Matrix ring with a single signal-red leading dot
            val ringR = width * (if (contained) 0.28f else 0.34f)
            val dotR = (width * 0.068f).coerceAtLeast(dpf(1.6f))
            val n = 8
            val head = (t * 6.5f) % n
            for (i in 0 until n) {
                val ang = (i.toDouble() / n) * 2.0 * PI - PI * 0.5
                val dist = ((head - i) % n + n) % n
                val tail = (1f - dist / (n * 0.82f)).coerceIn(0.16f, 1f)
                val isLead = dist < 0.85f
                val col = if (isLead) Scheme.NOTHING_RED else s.primary
                paint.color = ColorMath.withAlpha(col, tail * evP)
                val x = cx + (ringR * cos(ang)).toFloat()
                val y = cy + (ringR * sin(ang)).toFloat()
                canvas.drawCircle(x, y, dotR * if (isLead) 1.15f else 1f, paint)
            }
        }
    }
}

/** Shared theme-adapted loudness waveform bar renderer used by both WavySeek and PlayerThemePreviewView. */
object SeekWaveformRenderer {
    fun targetBaselineFrac(pos: Int): Float = when (pos) {
        WaveformPos.UPPER -> 0.80f
        WaveformPos.LOWER -> 0.20f
        else -> 0.59f
    }

    fun draw(
        canvas: Canvas,
        paint: Paint,
        rect: RectF,
        left: Float,
        right: Float,
        top: Float,
        bottom: Float,
        cy: Float,
        progress: Float,
        buffered: Float,
        peaks: FloatArray,
        upWeight: Float,
        downWeight: Float,
        bothWeight: Float,
        vis: Float,
        matW: Float,
        solidW: Float,
        leanW: Float,
        activeColor: Int,
        inactiveColor: Int,
        unitPx: Float,
        dragFrac: Float = 0f,
        evW: Float = 0f,
    ) {
        if (vis <= 0.01f || peaks.isEmpty()) return
        val w = right - left
        if (w <= 4f) return

        val pitch = (5.2f * matW + 3.9f * solidW + 2.7f * leanW + 7.4f * evW) * unitPx
        val count = (w / pitch.coerceAtLeast(1.5f)).roundToInt().coerceIn(18, if (evW > 0.5f) 52 else 128)
        val step = w / count
        val fillRatio = 0.62f * matW + 0.64f * solidW + 0.58f * leanW + 0.64f * evW
        val barW = (step * fillRatio).coerceAtLeast(1.0f * unitPx)
        val cornerR = barW * (0.50f * matW + 0.42f * solidW + 0.50f * evW)
        val gap = (2.1f * matW + 1.5f * solidW + 0.85f * leanW + 2.2f * evW) * unitPx

        val upAvail = (cy - top - gap - 0.8f * unitPx).coerceAtLeast(1.5f * unitPx)
        val downAvail = (bottom - cy - gap - 0.8f * unitPx).coerceAtLeast(1.5f * unitPx)
        val minBarH = 1.6f * unitPx

        val playedBase = ColorMath.blend(activeColor, Color.WHITE, (0.52f * solidW + 0.82f * leanW).coerceIn(0f, 1f))
        val unplayedAlpha = (0.24f * matW + 0.26f * solidW + 0.40f * leanW + 0.26f * evW).coerceIn(0.15f, 0.50f)
        val unplayedBase = ColorMath.blend(
            ColorMath.withAlpha(inactiveColor, unplayedAlpha),
            ColorMath.withAlpha(Color.WHITE, unplayedAlpha),
            (solidW + leanW).coerceIn(0f, 1f),
        )
        val bufferedBase = ColorMath.blend(unplayedBase, playedBase, 0.28f)

        val lowerAlphaScale = lerp(1f, 0.56f * matW + 0.50f * solidW + 0.42f * leanW + 0.52f * evW, bothWeight)
        val pLen = peaks.size
        paint.style = Paint.Style.FILL
        paint.shader = null
        val dotMode = evW > 0.5f
        val dotR = (step * 0.32f).coerceAtLeast(1.45f * unitPx)
        val dotPitchY = (dotR * 2.35f).coerceAtLeast(3.1f * unitPx)

        for (i in 0 until count) {
            val f = (i + 0.5f) / count
            val fPos = f * (pLen - 1)
            val lo = fPos.toInt().coerceIn(0, pLen - 1)
            val hi = (lo + 1).coerceAtMost(pLen - 1)
            val frac = fPos - lo
            val amp = (peaks[lo] + (peaks[hi] - peaks[lo]) * frac).coerceIn(0.06f, 1f)
            val dragBoost = if (dragFrac > 0.01f) {
                val dist = abs(f - progress)
                if (dist < 0.07f) 1f + 0.14f * dragFrac * (1f - dist / 0.07f) else 1f
            } else 1f
            val playedMix = ((progress - (f - 0.5f / count)) * count).coerceIn(0f, 1f)
            val colBase = when {
                playedMix >= 0.99f -> playedBase
                playedMix <= 0.01f -> if (f <= buffered) bufferedBase else unplayedBase
                else -> ColorMath.blend(if (f <= buffered) bufferedBase else unplayedBase, playedBase, playedMix)
            }
            val baseA = (Color.alpha(colBase) / 255f) * vis

            val bxL = left + i * step + (step - barW) * 0.5f
            val bxR = bxL + barW
            val bxC = (bxL + bxR) * 0.5f

            if (upWeight > 0.01f) {
                val bh = (maxOf(minBarH, upAvail * amp * dragBoost) * upWeight * vis).coerceAtMost(upAvail)
                if (bh > 0.5f) {
                    if (dotMode) {
                        val dots = (bh / dotPitchY).toInt().coerceAtLeast(1)
                        val aUp = baseA * upWeight
                        for (d in 0 until dots) {
                            val isRedPeak = playedMix >= 0.5f && d == dots - 1 && amp > 0.76f
                            paint.color = ColorMath.withAlpha(if (isRedPeak) Scheme.NOTHING_RED else colBase, aUp)
                            canvas.drawCircle(bxC, cy - gap - dotR - d * dotPitchY, dotR, paint)
                        }
                    } else {
                        paint.color = ColorMath.withAlpha(colBase, baseA * upWeight)
                        rect.set(bxL, cy - gap - bh, bxR, cy - gap)
                        if (cornerR > 0.4f) canvas.drawRoundRect(rect, cornerR, cornerR, paint)
                        else canvas.drawRect(rect, paint)
                    }
                }
            }
            if (downWeight > 0.01f) {
                val bh = (maxOf(minBarH, downAvail * amp * dragBoost) * downWeight * vis).coerceAtMost(downAvail)
                if (bh > 0.5f) {
                    if (dotMode) {
                        val dots = (bh / dotPitchY).toInt().coerceAtLeast(1)
                        paint.color = ColorMath.withAlpha(colBase, baseA * downWeight * lowerAlphaScale)
                        for (d in 0 until dots) {
                            canvas.drawCircle(bxC, cy + gap + dotR + d * dotPitchY, dotR, paint)
                        }
                    } else {
                        paint.color = ColorMath.withAlpha(colBase, baseA * downWeight * lowerAlphaScale)
                        rect.set(bxL, cy + gap, bxR, cy + gap + bh)
                        if (cornerR > 0.4f) canvas.drawRoundRect(rect, cornerR, cornerR, paint)
                        else canvas.drawRect(rect, paint)
                    }
                }
            }
        }
    }
}

/** M3 Expressive wavy slider/progress supporting Material, Solid, and Lean themes + optional loudness waveform. */
class WavySeek(ctx: Context) : View(ctx) {
    var progress = 0f
        set(v) {
            if (!dragging && !progSpring.isRunning) {
                val c = v.coerceIn(0f, 1f)
                if (abs(c - field) > 0.0008f) { field = c; invalidate() }
            }
        }
    var buffered = 0f
        set(v) {
            val c = v.coerceIn(0f, 1f)
            if (abs(c - field) > 0.002f) { field = c; bufSpring.animateTo(c, Motion.effectsDefault) }
        }
    /** 0f = slim straight mini progress bar, 1f = full interactive seekbar. */
    var expandFraction = 1f
        set(v) {
            val c = v.coerceIn(0f, 1f)
            if (abs(c - field) > 0.002f) { field = c; invalidate() }
        }
    private val bufSpring = Spring(0f, Motion.effectsDefault) { invalidate() }
    private val progSpring = Spring(0f, Motion.spatialFast) { v ->
        if (!(dragging && dragMoved)) {
            val c = v.coerceIn(0f, 1f)
            progressField(c)
        }
    }
    private fun progressField(v: Float) {
        // bypass isRunning guard when driven by progSpring itself
        if (abs(v - visualProgress) > 0.0005f) { visualProgress = v; invalidate() }
    }
    private var visualProgress = 0f
    val isAnimating: Boolean get() = progSpring.isRunning

    fun animateProgressTo(target: Float, spec: SpringSpec = Motion.spatialDefault, onEnd: (() -> Unit)? = null) {
        val t = target.coerceIn(0f, 1f)
        if (dragging) { onEnd?.invoke(); return }
        val start = if (progSpring.isRunning) visualProgress else progress
        visualProgress = start
        progSpring.snapTo(start)
        progSpring.animateTo(t, spec) {
            visualProgress = t
            // sync backing field
            progress = t
            onEnd?.invoke()
        }
    }

    /** Controls seekbar theme: PlayerTheme.MATERIAL / SOLID / LEAN / EVERYTHING. */
    var controlTheme = PlayerTheme.MATERIAL
        set(v) {
            if (field != v) {
                field = v
                solidSpring.animateTo(if (v == PlayerTheme.SOLID) 1f else 0f, Motion.spatialDefault)
                leanSpring.animateTo(if (v == PlayerTheme.LEAN) 1f else 0f, Motion.spatialDefault)
                evSpring.animateTo(if (v == PlayerTheme.EVERYTHING) 1f else 0f, Motion.spatialDefault)
            }
        }
    private val solidSpring = Spring(0f, Motion.spatialDefault) { invalidate() }
    private val leanSpring = Spring(0f, Motion.spatialDefault) { invalidate() }
    private val evSpring = Spring(0f, Motion.spatialDefault) { invalidate() }

    /** Optional loudness waveform along the seekbar (usable across all themes, hidden in mini bar). */
    var waveformEnabled = false
        set(v) {
            if (field != v) {
                field = v
                waveOnSpring.animateTo(if (v) 1f else 0f, Motion.spatialDefault)
                syncWaveformPosSprings(animate = true)
            }
        }
    var waveformPos = WaveformPos.BOTH
        set(v) {
            if (field != v) {
                field = v
                syncWaveformPosSprings(animate = true)
            }
        }
    private val waveOnSpring = Spring(0f, Motion.spatialDefault) { invalidate() }
    private val waveUpSpring = Spring(1f, Motion.spatialDefault) { invalidate() }
    private val waveDownSpring = Spring(1f, Motion.spatialDefault) { invalidate() }
    private val waveBothSpring = Spring(1f, Motion.spatialDefault) { invalidate() }
    private val waveCySpring = Spring(0.5f, Motion.spatialDefault) { invalidate() }

    private var fromPeaks = WaveformMath.fallbackEnvelope("soniva_default")
    private var toPeaks = fromPeaks.copyOf()
    private val curPeaks = fromPeaks.copyOf()
    private val peaksSpring = Spring(1f, Motion.effectsDefault) { t ->
        val f = t.coerceIn(0f, 1f)
        for (i in curPeaks.indices) {
            curPeaks[i] = fromPeaks[i] + (toPeaks[i] - fromPeaks[i]) * f
        }
        invalidate()
    }

    fun syncThemeState(theme: Int, waveOn: Boolean, pos: Int, animate: Boolean) {
        controlTheme = theme
        waveformEnabled = waveOn
        waveformPos = pos
        if (!animate) {
            solidSpring.snapTo(if (theme == PlayerTheme.SOLID) 1f else 0f)
            leanSpring.snapTo(if (theme == PlayerTheme.LEAN) 1f else 0f)
            evSpring.snapTo(if (theme == PlayerTheme.EVERYTHING) 1f else 0f)
            waveOnSpring.snapTo(if (waveOn) 1f else 0f)
            syncWaveformPosSprings(animate = false)
            invalidate()
        }
    }

    fun setWaveformPeaks(peaks: FloatArray?, animate: Boolean = true) {
        val next = if (peaks != null && peaks.size == WaveformMath.BINS) peaks
        else if (peaks != null && peaks.isNotEmpty()) WaveformMath.resample(peaks, WaveformMath.BINS)
        else WaveformMath.fallbackEnvelope("soniva_default")
        if (next.contentEquals(toPeaks)) return
        fromPeaks = curPeaks.copyOf()
        toPeaks = next.copyOf()
        if (animate && waveformEnabled && expandFraction > 0.3f) {
            peaksSpring.snapTo(0f)
            peaksSpring.animateTo(1f, Motion.effectsDefault)
        } else {
            System.arraycopy(toPeaks, 0, curPeaks, 0, curPeaks.size)
            peaksSpring.snapTo(1f)
            invalidate()
        }
    }

    private fun syncWaveformPosSprings(animate: Boolean) {
        val up = if (waveformPos != WaveformPos.LOWER) 1f else 0f
        val dn = if (waveformPos != WaveformPos.UPPER) 1f else 0f
        val both = if (waveformPos == WaveformPos.BOTH) 1f else 0f
        val cyF = if (waveformEnabled) SeekWaveformRenderer.targetBaselineFrac(waveformPos) else 0.5f
        if (animate) {
            waveUpSpring.animateTo(up, Motion.spatialDefault)
            waveDownSpring.animateTo(dn, Motion.spatialDefault)
            waveBothSpring.animateTo(both, Motion.spatialDefault)
            waveCySpring.animateTo(cyF, Motion.spatialDefault)
        } else {
            waveUpSpring.snapTo(up)
            waveDownSpring.snapTo(dn)
            waveBothSpring.snapTo(both)
            waveCySpring.snapTo(cyF)
        }
    }

    private val dragSpring = Spring(0f, Motion.spatialFast) { invalidate() }
    var playing = false
        set(v) { field = v; amp.animateTo(if (v) 1f else 0f, Motion.spatialSlow); if (v) Ticker.add(tick) }
    var activeColor = Theme.scheme.primary
    var bufferedColor = ColorMath.withAlpha(Theme.scheme.primary, 0.36f)
    var inactiveColor = Theme.scheme.secondaryContainer
    var onSeek: ((Float) -> Unit)? = null
    var onDrag: ((Float?) -> Unit)? = null
    private var dragging = false
    private var dragMoved = false
    private var downX = 0f
    private var dragPos = 0f
    private var phase = 0f
    private val amp = Spring(0f, Motion.spatialSlow) { invalidate() }
    private val thumbW = Spring(dpf(4f), Motion.spatialFast) { invalidate() }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeWidth = dpf(4f) }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private val rect = RectF()
    private val tick: (Float) -> Boolean = { dt -> phase += dt * 2.6f; invalidate(); isShown && (playing || amp.value > 0.01f) }

    override fun onMeasure(w: Int, h: Int) {
        val wantH = if (MeasureSpec.getMode(h) == MeasureSpec.EXACTLY) MeasureSpec.getSize(h) else dp(if (waveformEnabled) 48 else 44)
        setMeasuredDimension(MeasureSpec.getSize(w), wantH)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (expandFraction < 0.85f) return false
        val pad = dpf(8f)
        val f = ((e.x - pad) / (width - 2 * pad).coerceAtLeast(1f)).coerceIn(0f, 1f)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.x; dragMoved = false; dragging = true
                dragPos = if (progSpring.isRunning) visualProgress else progress
                thumbW.animateTo(dpf(2f))
                dragSpring.animateTo(1f, Motion.spatialFast)
                parent?.requestDisallowInterceptTouchEvent(true)
                onDrag?.invoke(f)
                // Smoothly glide handle toward tapped position if user taps rather than drags
                visualProgress = dragPos
                progSpring.snapTo(dragPos)
                progSpring.animateTo(f, Motion.spatialFast)
                invalidate()
            }
            MotionEvent.ACTION_MOVE -> {
                if (!dragMoved && abs(e.x - downX) > dp(8)) {
                    dragMoved = true
                    progSpring.cancel()
                }
                if (dragMoved) {
                    dragPos = f; visualProgress = f
                    onDrag?.invoke(f); invalidate()
                }
            }
            MotionEvent.ACTION_UP -> {
                dragging = false
                thumbW.animateTo(dpf(4f))
                dragSpring.animateTo(0f, Motion.spatialDefault)
                onDrag?.invoke(null)
                if (dragMoved) {
                    visualProgress = f; progress = f
                    onSeek?.invoke(f)
                } else {
                    // Pure tap: keep animating smoothly to tapped position and seek immediately
                    animateProgressTo(f, Motion.spatialFast)
                    onSeek?.invoke(f)
                }
            }
            MotionEvent.ACTION_CANCEL -> {
                dragging = false; progSpring.cancel()
                thumbW.animateTo(dpf(4f)); dragSpring.animateTo(0f, Motion.spatialDefault); onDrag?.invoke(null); invalidate()
            }
        }
        return true
    }

    override fun onDraw(canvas: Canvas) {
        val ef = expandFraction
        val pad = dpf(8f) * ef
        val w = (width - 2 * pad).coerceAtLeast(1f)
        val p = when {
            dragging && dragMoved -> dragPos
            progSpring.isRunning -> visualProgress
            else -> progress
        }
        val x = pad + w * p
        val solidW = solidSpring.value.coerceIn(0f, 1f)
        val leanW = leanSpring.value.coerceIn(0f, 1f)
        val evW = evSpring.value.coerceIn(0f, 1f)
        val matW = (1f - solidW - leanW - evW).coerceIn(0f, 1f)
        val dg = dragSpring.value.coerceIn(0f, 1f)

        val waveVis = waveOnSpring.value.coerceIn(0f, 1f) * ((ef - 0.50f) / 0.50f).coerceIn(0f, 1f)
        val cy = lerp(height * 0.5f, height * waveCySpring.value.coerceIn(0.18f, 0.82f), waveVis)

        // 0) Optional theme-adapted loudness waveform bars (or Nothing circular dot-matrix LED columns when evW > 0.5)
        if (waveVis > 0.01f) {
            SeekWaveformRenderer.draw(
                canvas = canvas,
                paint = fill,
                rect = rect,
                left = pad,
                right = pad + w,
                top = dpf(2f),
                bottom = height - dpf(2f),
                cy = cy,
                progress = p,
                buffered = bufSpring.value.coerceIn(0f, 1f),
                peaks = curPeaks,
                upWeight = waveUpSpring.value.coerceIn(0f, 1f),
                downWeight = waveDownSpring.value.coerceIn(0f, 1f),
                bothWeight = waveBothSpring.value.coerceIn(0f, 1f),
                vis = waveVis,
                matW = matW,
                solidW = solidW,
                leanW = leanW,
                activeColor = activeColor,
                inactiveColor = inactiveColor,
                unitPx = dpf(1f),
                dragFrac = dg,
                evW = evW,
            )
        }

        // Baseline stroke adapts cleanly per theme & waveform state
        val matStroke = lerp(dpf(4f), dpf(2.2f), waveVis)
        val solidStroke = lerp(dpf(5.5f) + dpf(2.5f) * dg, dpf(2.2f) + dpf(1.0f) * dg, waveVis)
        val leanStroke = dpf(1.4f)
        val evStroke = lerp(dpf(2.2f) + dpf(0.8f) * dg, dpf(1.6f), waveVis)
        val fullStroke = matStroke * matW + solidStroke * solidW + leanStroke * leanW + evStroke * evW
        val stroke = lerp(dpf(2.5f), fullStroke, ef)
        paint.strokeCap = if (leanW > 0.5f && ef > 0.5f) Paint.Cap.BUTT else Paint.Cap.ROUND
        paint.strokeWidth = stroke

        val gap = dpf(6f) * ef * matW * (1f - 0.55f * waveVis)

        // 1) Inactive track
        val startI = if (ef > 0.05f && matW > 0.05f && gap > 0.5f) x + gap else pad
        paint.color = inactiveColor
        if (startI < pad + w) canvas.drawLine(startI, cy, pad + w, cy, paint)

        // 2) Buffered (loaded) range
        val bufVal = bufSpring.value.coerceIn(0f, 1f)
        val bufX = pad + w * bufVal
        if (bufX > startI + dpf(1f)) {
            paint.color = bufferedColor
            canvas.drawLine(startI, cy, bufX.coerceAtMost(pad + w), cy, paint)
        }

        // 3) Active track (Material wavy when waveform OFF; sleek straight in Solid, Lean, or mini)
        paint.color = activeColor
        val a = dpf(3f) * amp.value * ef * matW * (1f - 0.85f * waveVis)
        val wl = dpf(36f)
        val endA = (x - gap).coerceAtLeast(pad)
        if (endA > pad) {
            if (a > 0.15f) {
                path.reset()
                path.moveTo(pad, cy + (a * sin(phase + 0.0)).toFloat())
                var px = pad
                while (px < endA) {
                    px = min(px + dpf(2f), endA)
                    path.lineTo(px, cy + (a * sin(((px - pad) / wl) * 2 * PI + phase)).toFloat())
                }
                canvas.drawPath(path, paint)
            } else {
                canvas.drawLine(pad, cy, endA, cy, paint)
            }
        }

        // 4) Theme-specific handle / playhead
        if (ef > 0.05f) {
            // Material vertical pill thumb + stop dot
            val matA = ef * matW
            if (matA > 0.02f) {
                fill.color = ColorMath.withAlpha(activeColor, matA)
                if (waveVis < 0.7f) canvas.drawCircle(pad + w, cy, dpf(2f) * matA * (1f - waveVis), fill)
                val tw = thumbW.value
                val baseTh = min(dpf(14f), (height * 0.5f - dpf(2f)).coerceAtLeast(dpf(6f)))
                val topY = if (waveVis > 0.05f) lerp(cy - baseTh, dpf(3f), waveVis) else cy - baseTh
                val botY = if (waveVis > 0.05f) lerp(cy + baseTh, height - dpf(3f), waveVis) else cy + baseTh
                val halfH = ((botY - topY) * 0.5f) * matA
                val midY = (topY + botY) * 0.5f
                rect.set(x - tw / 2, midY - halfH, x + tw / 2, midY + halfH)
                canvas.drawRoundRect(rect, tw / 2, tw / 2, fill)
            }
            // Solid subtle drag glow dot
            if (solidW > 0.05f && dg > 0.02f) {
                fill.color = ColorMath.withAlpha(activeColor, ef * solidW * dg)
                canvas.drawCircle(x, cy, dpf(6f) * dg, fill)
            }
            // Lean tall thin vertical hairline playhead (same thickness as baseline, spanning tall across track / waveform)
            val leanA = ef * leanW
            if (leanA > 0.02f) {
                val lw = lerp(dpf(1.4f), dpf(2.2f), dg)
                val leanTop = lerp(cy - dpf(13f), dpf(1.5f), waveVis).coerceAtLeast(dpf(1f))
                val leanBot = lerp(cy + dpf(13f), height - dpf(1.5f), waveVis).coerceAtMost(height - dpf(1f))
                val midY = (leanTop + leanBot) * 0.5f
                val halfH = ((leanBot - leanTop) * 0.5f) * leanA
                fill.color = ColorMath.withAlpha(activeColor, leanA)
                rect.set(x - lw * 0.5f, midY - halfH, x + lw * 0.5f, midY + halfH)
                canvas.drawRect(rect, fill)
            }
            // Everything (Nothing OS) crisp circular signal-red playhead dot
            val evA = ef * evW
            if (evA > 0.02f) {
                val dotR = lerp(dpf(4.6f), dpf(6.8f), dg) * evA
                fill.color = ColorMath.withAlpha(Scheme.NOTHING_RED, evA)
                canvas.drawCircle(x, cy, dotR, fill)
            }
        }
    }
}

/** M3 switch with spring thumb. */
class M3Switch(ctx: Context) : View(ctx) {
    var checked = false
        set(v) { field = v; pos.animateTo(if (v) 1f else 0f, Motion.spatialFast) }
    var onChange: ((Boolean) -> Unit)? = null
    private val pos = Spring(0f, Motion.spatialFast) { invalidate() }
    private val press = Spring(0f, Motion.effectsFast) { invalidate() }
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val r = RectF()

    init {
        isClickable = true
        setOnClickListener { checked = !checked; onChange?.invoke(checked) }
        Press.attach(this, 1f) { down -> press.animateTo(if (down) 1f else 0f) }
    }

    fun setInitial(v: Boolean) { checked = v; pos.snapTo(if (v) 1f else 0f) }

    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(dp(52), dp(32))

    override fun onDraw(canvas: Canvas) {
        val s = Theme.scheme
        val t = pos.value.coerceIn(0f, 1f)
        val matP = Theme.materialAppP
        val solP = Theme.appThemeP.coerceIn(0f, 1f)
        val grP = Theme.graphiteAppP.coerceIn(0f, 1f)
        val evP = Theme.everythingAppP.coerceIn(0f, 1f)
        r.set(0f, 0f, width.toFloat(), height.toFloat())
        val f7Off = if (s.dark) 0xFF39393D.toInt() else 0xFFE5E5EA.toInt()
        val grOff = if (s.dark) 0xFF282830.toInt() else 0xFFDCDCE3.toInt()
        val evOff = if (s.dark) 0xFF222222.toInt() else 0xFFD8D8D8.toInt()
        val offTrack = ColorMath.blend(ColorMath.blend(ColorMath.blend(s.surfaceContainerHighest, f7Off, solP), grOff, grP), evOff, evP)
        val onTrack = ColorMath.blend(s.primary, s.inverseSurface, evP)
        p.color = ColorMath.blend(offTrack, onTrack, t)
        canvas.drawRoundRect(r, height / 2f, height / 2f, p)

        val cx = lerp(dpf(16f), width - dpf(16f), t)
        val matRad = lerp(lerp(dpf(9f), dpf(12f), t), dpf(14f), press.value)
        val f7Rad = dpf(13.5f)
        val grRad = lerp(dpf(11.8f), dpf(12.6f), press.value)
        val evRad = lerp(dpf(11.0f), dpf(12.0f), press.value)
        val rad = matRad * matP + f7Rad * solP + grRad * grP + evRad * evP
        val ext = press.value * dpf(2.8f) * (solP + 0.5f * grP).coerceIn(0f, 1f)
        val thL = cx - rad - ext * (1f - t)
        val thR = cx + rad + ext * t

        // Soft drop shadow fades in for Solid / Graphite
        val shW = (solP + 0.6f * grP).coerceIn(0f, 1f)
        if (shW > 0.02f) {
            p.color = ColorMath.withAlpha(Color.BLACK, (if (s.dark) 0.30f else 0.16f) * shW)
            r.set(thL, height / 2f - rad + dpf(1.2f), thR, height / 2f + rad + dpf(1.2f))
            canvas.drawRoundRect(r, rad, rad, p)
        }

        val matThumbCol = ColorMath.blend(s.onSurfaceVariant, s.onPrimary, t)
        val grThumbCol = ColorMath.blend(if (s.dark) 0xFFD4D4DC.toInt() else Color.WHITE, s.onPrimary, t)
        val evOffThumb = if (s.dark) 0xFF6B6B6B.toInt() else 0xFFFFFFFF.toInt()
        val evThumbCol = ColorMath.blend(evOffThumb, s.inverseOnSurface, t)
        p.color = ColorMath.blend(ColorMath.blend(ColorMath.blend(matThumbCol, Color.WHITE, solP), grThumbCol, grP), evThumbCol, evP)
        r.set(thL, height / 2f - rad, thR, height / 2f + rad)
        canvas.drawRoundRect(r, rad, rad, p)

        val checkVis = matP * ((t - 0.5f) * 2f).coerceIn(0f, 1f)
        if (checkVis > 0.02f) {
            val d = IconDrawable(Ic.CHECK, s.onPrimaryContainer)
            val isz = dp(16)
            d.alpha = (checkVis * 255).toInt().coerceIn(0, 255)
            d.setBounds((cx - isz / 2).toInt(), (height / 2 - isz / 2), (cx + isz / 2).toInt(), height / 2 + isz / 2)
            d.draw(canvas)
        }
    }
}

/**
 * Bottom Navigation Bar supporting two user-selectable designs (Prefs.tabBarStyle / TabBarStyle):
 *  - Default (TabBarStyle.DEFAULT, floatP=0): Unified Material-style buttons sitting directly on top of the bottom gradient
 *    across ALL themes (Material, Solid, Everything) — zero outer dock box, 78x36dp flat stretching stadium pill behind icon + label below.
 *  - Floating (TabBarStyle.FLOATING, floatP=1): Elevated floating dock capsule styled per theme
 *    (matte tonal M3E dock in Material, Liquid Glass dock in Solid, 1dp-bordered OLED hardware dock in Everything) + full-tab active chip.
 */
class NavBar(ctx: Context, private val items: List<Triple<String, String, String>>, val onSelect: (Int) -> Unit) : LinearLayout(ctx) {
    private val cells = ArrayList<LinearLayout>()
    private val icons = ArrayList<IconDrawableHolder>()
    private val labels = ArrayList<TextView>()
    private val focusSprings = ArrayList<Spring>()
    private val focusVals = FloatArray(items.size) { i -> if (i == 0) 1f else 0f }
    var selected = 0
        private set
    private var sideBySide = false
    private var coverCompact = false
    private var floatingTarget = app.soniva.TabBarStyle.isFloating()
    var onFloatProgress: ((Float) -> Unit)? = null
    val floatProgress: Float get() = floatP
    private var floatP = if (floatingTarget) 1f else 0f
    private val floatSpring = Spring(floatP, Motion.spatialDefault) { v ->
        floatP = v.coerceIn(0f, 1f)
        updateDynamicColorsOnly()
        updateIconVerticalCenter()
        onFloatProgress?.invoke(floatP)
        invalidate()
    }
    private var forceSnap = true
    private val left = Spring(0f, Motion.liquid) { invalidate() }
    private val right = Spring(0f, Motion.liquid) { invalidate() }
    private val cellL = Spring(0f, Motion.liquid) { invalidate() }
    private val cellR = Spring(0f, Motion.liquid) { invalidate() }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val sheenPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private var cachedSheenGrad: LinearGradient? = null
    private var cachedSheenTop = -1f
    private var cachedSheenBot = -1f
    private var cachedSheenCol = 0
    private var laidOut = false
    internal var hideContentForSupernova = false

    private class IconDrawableHolder(val view: View, var drawable: IconDrawable)

    init {
        orientation = HORIZONTAL
        setWillNotDraw(false)
        items.forEachIndexed { i, (label, _, _) ->
            val cell = LinearLayout(ctx).apply {
                orientation = VERTICAL
                gravity = Gravity.CENTER
                minimumHeight = dp(62)
            }
            cells.add(cell)
            val fSpring = Spring(if (i == 0) 1f else 0f, Motion.spatialFast) { v ->
                focusVals[i] = v.coerceIn(0f, 1f)
                updateIconVerticalCenter()
                icons[i].view.invalidate()
            }
            focusSprings.add(fSpring)
            lateinit var ivHolder: IconDrawableHolder
            val iconView = object : View(ctx) {
                override fun onDraw(canvas: Canvas) {
                    val d = ivHolder.drawable
                    val foc = focusVals[i]
                    val baseDp = if (coverCompact) 21f else if (sideBySide) 22f else lerp(23f, 24f, Theme.appThemeP * floatP)
                    val targetDp = baseDp * (1f + 0.05f * foc)
                    val s = dpf(targetDp).roundToInt()
                    d.setBounds((width - s) / 2, (height - s) / 2, (width + s) / 2, (height + s) / 2)
                    d.draw(canvas)
                }
            }
            ivHolder = IconDrawableHolder(iconView, IconDrawable(items[i].third, 0))
            icons.add(ivHolder)
            cell.addView(iconView, LayoutParams(dp(78), dp(36)).apply { topMargin = dp(6) })
            val tv = TextView(ctx).apply {
                text = label
                type(Type.LabelMedium)
                gravity = Gravity.CENTER
                maxLines = 1
                includeFontPadding = false
            }
            labels.add(tv)
            cell.addView(tv, LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(3); bottomMargin = dp(6) })
            cell.setOnClickListener { select(i, true) }
            Press.attach(cell, 0.94f)
            addView(cell, LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        applyCellOrientation()
        refresh()
    }

    /** Switches between Default (buttons over gradient) and Floating dock mode with zero layout jump. */
    fun setFloating(floating: Boolean, animate: Boolean = true) {
        val effFloat = coverCompact || floating
        floatingTarget = effFloat
        val tgt = if (effFloat) 1f else 0f
        if (animate) {
            floatSpring.animateTo(tgt, Motion.spatialDefault)
        } else {
            floatSpring.snapTo(tgt)
            floatP = tgt
            updateDynamicColorsOnly()
            updateIconVerticalCenter()
            onFloatProgress?.invoke(floatP)
            invalidate()
        }
    }

    /** Forces compact 3-icon Floating capsule on flip cover displays while keeping user's full-size Prefs.tabBarStyle intact. */
    fun setCoverCompact(compact: Boolean, animate: Boolean = false) {
        val changed = coverCompact != compact
        coverCompact = compact
        setFloating(app.soniva.TabBarStyle.isFloating(), animate = animate && !compact)
        if (changed) {
            forceSnap = true
            applyCellOrientation()
            requestLayout()
            invalidate()
        }
    }

    private fun updateIconVerticalCenter() {
        val fp = floatP
        val dockCenterY = height.takeIf { it > 0 }?.let { it * 0.5f } ?: dpf(29f)
        val hasW = width > dp(40)
        val fg = if (hasW) floatingGeometry() else null
        icons.forEachIndexed { idx, h ->
            val iv = h.view
            val cell = cells.getOrNull(idx)
            val defLift = -dpf(0.8f) * focusVals[idx]
            val curCenter = if (iv.height > 0) (iv.top + iv.height * 0.5f) else dockCenterY
            val floatShiftY = dockCenterY - curCenter
            iv.translationY = lerp(defLift, floatShiftY, fp)
            if (fg != null && cell != null && cell.width > 0) {
                val cellCenterX = cell.left + cell.width * 0.5f
                val slotCenterX = (fg.slotLeft(idx) + fg.slotRight(idx)) * 0.5f
                iv.translationX = lerp(0f, slotCenterX - cellCenterX, fp)
            } else {
                iv.translationX = 0f
            }
        }
        val lblA = (1f - fp * 2.2f).coerceIn(0f, 1f)
        labels.forEach { tv ->
            tv.alpha = lblA
            tv.translationY = dpf(4f) * fp
        }
    }

    fun setSideBySide(@Suppress("UNUSED_PARAMETER") horizontal: Boolean) {
        // Unified Floating Tab Bar uses the compact icon-only stadium capsule across all themes.
        if (sideBySide) {
            sideBySide = false
            forceSnap = true
            applyCellOrientation()
            requestLayout()
            invalidate()
        }
    }

    private fun floatingGeometry(barW: Int = width, barH: Int = height): FloatingGeometry =
        if (coverCompact) {
            computeFloatingGeometry(
                barWidth = barW.toFloat(),
                barHeight = (if (barH > 0) barH else dp(52)).toFloat(),
                itemCount = items.size,
                dockMxPx = 0f,
                dockMyPx = 0f,
                maxPillHPx = dpf(42f),
                minVertGapTotalPx = dpf(10f),
                minPillHPx = dpf(28f),
                minInsetPx = dpf(5f),
            )
        } else {
            computeFloatingGeometry(
                barWidth = barW.toFloat(),
                barHeight = (if (barH > 0) barH else dp(54)).toFloat(),
                itemCount = items.size,
                dockMxPx = dpf(16f),
                dockMyPx = dpf(2f),
                maxPillHPx = dpf(38f),
                minVertGapTotalPx = dpf(10f),
                minPillHPx = dpf(28f),
                minInsetPx = dpf(4f),
            )
        }

    private fun applyCellOrientation() {
        // Keep padding, cell height, and label visibility constant across Default <-> Floating so
        // toggling Tab Design animates 100% via GPU transforms & floatP with zero layout jumps.
        val outerPad = if (coverCompact) 0 else dp(6)
        if (paddingLeft != outerPad || paddingRight != outerPad) {
            setPadding(outerPad, 0, outerPad, 0)
            forceSnap = true
        }
        val targetMinH = dp(if (coverCompact) 52 else 58)
        val targetIvW = dp(if (coverCompact) 44 else 72)
        val targetIvTop = if (coverCompact) 0 else dp(6)
        val targetTvVis = if (coverCompact) View.GONE else View.VISIBLE
        cells.forEachIndexed { _, cell ->
            val iv = icons.firstOrNull { it.view.parent === cell }?.view
            val tv = labels.firstOrNull { it.parent === cell }
            cell.orientation = VERTICAL
            cell.gravity = Gravity.CENTER
            cell.minimumHeight = targetMinH
            cell.setPadding(0, 0, 0, 0)
            if (iv != null) {
                val curLp = iv.layoutParams as? LayoutParams
                if (curLp == null || curLp.width != targetIvW || curLp.height != dp(36) || curLp.topMargin != targetIvTop || curLp.bottomMargin != 0) {
                    iv.layoutParams = LayoutParams(targetIvW, dp(36)).apply {
                        topMargin = targetIvTop
                        bottomMargin = 0
                    }
                }
            }
            if (tv != null) {
                if (tv.visibility != targetTvVis) tv.visibility = targetTvVis
                val curLp = tv.layoutParams as? LayoutParams
                if (curLp == null || curLp.topMargin != dp(3) || curLp.bottomMargin != dp(6)) {
                    tv.layoutParams = LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        topMargin = dp(3)
                        bottomMargin = dp(6)
                    }
                }
            }
        }
        updateIconVerticalCenter()
    }

    private fun updateDynamicColorsOnly() {
        val s = Theme.scheme
        val solP = Theme.appThemeP.coerceIn(0f, 1f)
        val grP = Theme.graphiteAppP.coerceIn(0f, 1f)
        val evP = Theme.everythingAppP.coerceIn(0f, 1f)
        val cleanP = (solP + grP).coerceIn(0f, 1f)
        val fp = floatP
        val solSp = if (sideBySide && fp > 0.5f) 13.5f else 11.5f
        val lblSp = 12f * Theme.materialAppP + solSp * solP + 11.5f * grP + 11.5f * evP
        icons.forEachIndexed { i, h ->
            val sel = i == selected
            val matSelIc = s.onSecondaryContainer
            val solDefIc = ColorMath.blend(s.onSecondaryContainer, s.primary, 0.55f)
            val solSelIc = ColorMath.blend(solDefIc, s.primary, fp)
            val evSelIc = s.inverseOnSurface
            val selIconCol = ColorMath.blend(ColorMath.blend(matSelIc, solSelIc, cleanP), evSelIc, evP)

            val unselCol = if (cleanP > 0.5f) ColorMath.blend(s.onSurfaceVariant, s.onSurface, 0.20f) else s.onSurfaceVariant
            val glyph = if (sel || (cleanP > 0.5f && fp > 0.5f)) items[i].second else items[i].third
            h.drawable = IconDrawable(glyph, if (sel) selIconCol else unselCol)
            h.view.invalidate()

            val matDefLbl = ColorMath.blend(s.onSurface, s.primary, 0.55f)
            val matSelLbl = ColorMath.blend(matDefLbl, s.onSecondaryContainer, fp)
            val solSelLbl = s.primary
            val evSelLbl = ColorMath.blend(s.onSurface, s.inverseOnSurface, fp)
            val selLabelCol = ColorMath.blend(ColorMath.blend(matSelLbl, solSelLbl, cleanP), evSelLbl, evP)

            labels[i].setTextColor(if (sel) selLabelCol else unselCol)
            labels[i].setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, lblSp)
            labels[i].typeface = when {
                evP > 0.5f -> Fonts.geistMono(context)
                grP > 0.5f -> Fonts.geist(context, semiBold = sel)
                else -> Fonts.weight(if (sel) 700 else if (solP > 0.5f) 600 else 500)
            }
            if (sdk < 21) labels[i].paint.isFakeBoldText = sel
        }
    }

    fun refresh(@Suppress("UNUSED_PARAMETER") animateTheme: Boolean = false) {
        val wantFloat = coverCompact || app.soniva.TabBarStyle.isFloating()
        if (wantFloat != floatingTarget && !floatSpring.isRunning) {
            floatingTarget = wantFloat
            floatP = if (wantFloat) 1f else 0f
            floatSpring.snapTo(floatP)
        }
        applyCellOrientation()
        updateDynamicColorsOnly()
        invalidate()
    }

    private fun matPillBounds(i: Int): Pair<Float, Float>? {
        val cell = getChildAt(i) ?: return null
        val iv = icons.getOrNull(i)?.view ?: return null
        if (cell.width <= 0 || iv.width <= 0) return null
        val pillW = minOf(iv.width.toFloat(), (cell.width - dpf(10f)).coerceAtLeast(dpf(56f)))
        val cx = cell.left + cell.width * 0.5f
        return (cx - pillW * 0.5f) to (cx + pillW * 0.5f)
    }

    private fun fullTabBounds(i: Int): Pair<Float, Float>? {
        if (width <= 0 || i !in items.indices) return null
        val fg = floatingGeometry()
        return fg.slotLeft(i) to fg.slotRight(i)
    }

    fun select(i: Int, user: Boolean) {
        if (i == selected && laidOut) { if (user) onSelect(i); return }
        val goingRight = i > selected
        selected = i
        focusSprings.forEachIndexed { idx, sp ->
            sp.animateTo(if (idx == i) 1f else 0f, Motion.spatialFast)
        }
        matPillBounds(i)?.let { (l, r) ->
            if (goingRight) {
                right.animateTo(r, Motion.spatialFast)
                left.animateTo(l, Motion.liquidSoft)
            } else {
                left.animateTo(l, Motion.spatialFast)
                right.animateTo(r, Motion.liquidSoft)
            }
        }
        fullTabBounds(i)?.let { (cl, cr) ->
            if (goingRight) {
                cellR.animateTo(cr, Motion.spatialFast)
                cellL.animateTo(cl, Motion.liquidSoft)
            } else {
                cellL.animateTo(cl, Motion.spatialFast)
                cellR.animateTo(cr, Motion.liquidSoft)
            }
        }
        icons[i].view.springs.scale.snapTo(0.88f)
        icons[i].view.springs.scale.animateTo(1f, Motion.spatialFast)
        refresh()
        if (user) onSelect(i)
    }

    /** Selects the tab cell horizontally closest to [localX] (in this NavBar's coordinate space). */
    fun selectNearestAt(localX: Float) {
        if (cells.isEmpty()) return
        var best = 0
        var bestDist = Float.MAX_VALUE
        cells.forEachIndexed { idx, cell ->
            val cx = if (cell.width > 0) (cell.left + cell.width * 0.5f) else (width * (idx + 0.5f) / cells.size.coerceAtLeast(1))
            val d = abs(localX - cx)
            if (d < bestDist) { bestDist = d; best = idx }
        }
        select(best, true)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) return true
        if (ev.actionMasked == MotionEvent.ACTION_UP) {
            selectNearestAt(ev.x)
            return true
        }
        return super.onTouchEvent(ev)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w != oldw || h != oldh) forceSnap = true
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        val snap = !laidOut || changed || forceSnap
        matPillBounds(selected)?.let { (a, bb) ->
            if (snap || (!left.isRunning && !right.isRunning)) {
                left.snapTo(a)
                right.snapTo(bb)
            }
        }
        fullTabBounds(selected)?.let { (cl, cr) ->
            if (snap || (!cellL.isRunning && !cellR.isRunning)) {
                cellL.snapTo(cl)
                cellR.snapTo(cr)
            }
        }
        forceSnap = false
        laidOut = true
        updateIconVerticalCenter()
    }

    override fun dispatchDraw(canvas: Canvas) {
        val s = Theme.scheme
        val matP = Theme.materialAppP.coerceIn(0f, 1f)
        val solP = Theme.appThemeP.coerceIn(0f, 1f)
        val grP = Theme.graphiteAppP.coerceIn(0f, 1f)
        val evP = Theme.everythingAppP.coerceIn(0f, 1f)
        val fp = floatP

        if (width > dp(40) && height > dp(24)) {
            val my = if (coverCompact) 0f else dpf(2f)
            val dockMx = if (coverCompact) 0f else dpf(16f)

            // 1) Unified Floating Stadium Capsule Dock across ALL themes (colors adapt per theme!)
            if (fp > 0.01f) {
                val dockRad = ((height - my * 2f) * 0.5f).coerceAtLeast(dpf(18f))

                val shadowVis = (0.78f * matP + 0.90f * solP + 0.85f * grP + 0.65f * evP) * fp
                if (shadowVis > 0.01f) {
                    rect.set(dockMx, my + dpf(2.2f), width - dockMx, height - my + dpf(2.2f))
                    paint.color = ColorMath.withAlpha(Color.BLACK, (if (s.dark) 0.30f else 0.11f) * shadowVis)
                    canvas.drawRoundRect(rect, dockRad, dockRad, paint)
                }

                rect.set(dockMx, my, width - dockMx, height - my)
                val glass = parent as? GlassLayout
                val capsuleBlurVis = ((fp - 0.45f) / 0.55f).coerceIn(0f, 1f)
                val glassBlurActive = glass?.hasActiveBlur == true
                if (glassBlurActive && capsuleBlurVis > 0.01f) {
                    glass!!.drawBlurredChildRegion(canvas, this, rect, dockRad, capsuleBlurVis)
                }
                val blurBlend = if (glassBlurActive) capsuleBlurVis else 0f
                val matDockFill = ColorMath.blend(s.surfaceContainerHigh, s.surfaceContainer, 0.28f)
                val solDockFill = ColorMath.blend(s.surfaceContainerLow, s.surfaceContainerHigh, if (s.dark) 0.45f else 0.55f)
                val grDockFill = if (s.dark) 0xFF151515.toInt() else 0xFFF0F0F0.toInt()
                val evDockFill = if (s.dark) 0xFF141417.toInt() else 0xFFF0F0F4.toInt()
                val dockRgb = ColorMath.blend(ColorMath.blend(ColorMath.blend(matDockFill, solDockFill, solP), grDockFill, grP), evDockFill, evP)
                val matDockA = lerp(if (app.soniva.Prefs.blur) 0.90f else 1.0f, if (s.dark) 0.60f else 0.66f, blurBlend)
                val solDockA = lerp(if (s.dark) 0.84f else 0.88f, if (s.dark) 0.58f else 0.64f, blurBlend)
                val grDockA = lerp(0.92f, 0.66f, blurBlend)
                val evDockA = lerp(0.93f, 0.72f, blurBlend)
                val dockA = ((matDockA * matP + solDockA * solP + grDockA * grP + evDockA * evP) * fp).coerceIn(0f, 1f)
                paint.color = if (dockA >= 0.995f) (dockRgb or (0xFF shl 24)) else ColorMath.withAlpha(dockRgb, dockA)
                canvas.drawRoundRect(rect, dockRad, dockRad, paint)
            }

            // 2) Active Indicator Pill
            val selCell = getChildAt(selected)
            val selIv = icons.getOrNull(selected)?.view
            if (selCell != null && selIv != null) {
                val matBaseW = selIv.width.toFloat().coerceAtLeast(dpf(56f))
                val matStretch = (abs(right.value - left.value) - matBaseW).coerceAtLeast(0f)
                val matSquash = (matStretch / dpf(150f)).coerceIn(0f, 0.13f) * selIv.height
                val matTop = selCell.top + selIv.top + matSquash * 0.5f
                val matBot = selCell.top + selIv.top + selIv.height - matSquash * 0.5f

                val fg = floatingGeometry()
                val fMinL = fg.dockLeft + fg.inset
                val fMaxR = fg.dockRight - fg.inset
                val fullL = cellL.value.coerceAtLeast(fMinL)
                val fullR = cellR.value.coerceAtMost(fMaxR)
                val pillBaseW = fg.slotWidth.coerceAtLeast(dpf(46f))
                val fullStretch = (abs(fullR - fullL) - pillBaseW).coerceAtLeast(0f)
                val targetPillH = fg.pillBottom - fg.pillTop
                val fullSquash = (fullStretch / dpf(160f)).coerceIn(0f, 0.11f) * targetPillH
                val dockMidY = (fg.dockTop + fg.dockBottom) * 0.5f
                val fullTop = dockMidY - (targetPillH - fullSquash) * 0.5f
                val fullBot = dockMidY + (targetPillH - fullSquash) * 0.5f

                val curL = lerp(left.value, fullL, fp)
                val curR = lerp(right.value, fullR, fp)
                val curT = lerp(matTop, fullTop, fp)
                val curB = lerp(matBot, fullBot, fp)

                if (curR > curL + dpf(12f) && curB > curT + dpf(10f)) {
                    rect.set(curL, curT, curR, curB)
                    val rad = ((curB - curT) * 0.5f).coerceAtLeast(dpf(8f))

                    val matFill = s.secondaryContainer or (0xFF shl 24)
                    val solDefFill = ColorMath.blend(s.secondaryContainer, s.primaryContainer, 0.35f) or (0xFF shl 24)
                    val solFloatFill = if (s.dark) ColorMath.blend(0xFF34343A.toInt(), s.primary, 0.28f)
                    else ColorMath.blend(0xFFE6E6EC.toInt(), s.primary, 0.20f)
                    val solFill = ColorMath.blend(solDefFill, solFloatFill, fp)
                    val grDefFill = ColorMath.blend(s.secondaryContainer, s.primaryContainer, 0.35f) or (0xFF shl 24)
                    val grFloatFill = if (s.dark) ColorMath.blend(0xFF252525.toInt(), s.primary, 0.22f)
                    else ColorMath.blend(0xFFE6E6E6.toInt(), s.primary, 0.14f)
                    val grFill = ColorMath.blend(grDefFill, grFloatFill, fp)
                    val evFill = s.inverseSurface or (0xFF shl 24)

                    val fillRgb = ColorMath.blend(ColorMath.blend(ColorMath.blend(matFill, solFill, solP), grFill, grP), evFill, evP)
                    val solAlpha = lerp(1.0f, if (s.dark) 0.92f else 0.95f, fp)
                    val fillAlpha = (1.0f * matP + solAlpha * solP + 0.96f * grP + 1.0f * evP).coerceIn(0f, 1f)
                    paint.color = if (fillAlpha >= 0.995f) (fillRgb or (0xFF shl 24)) else ColorMath.withAlpha(fillRgb, fillAlpha)
                    canvas.drawRoundRect(rect, rad, rad, paint)
                }
            }
        }
        if (!hideContentForSupernova) super.dispatchDraw(canvas)
    }

    internal data class NavEasterEggTab(
        val iconPath: String,
        val iconColor: Int,
        val iconRect: RectF,
        val label: String,
        val labelColor: Int,
        val labelTextSizePx: Float,
        val labelCenterX: Float,
        val labelCenterY: Float,
        val labelVisible: Boolean,
    )

    internal data class NavEasterEggGeometry(
        val dockRect: RectF,
        val dockRadiusPx: Float,
        val isFloating: Boolean,
        val dockFillColor: Int,
        val tabs: List<NavEasterEggTab>,
    )

    internal fun navEasterEggGeometry(rootLoc: IntArray): NavEasterEggGeometry? {
        if (width <= dp(40) || height <= dp(24)) return null
        val navLoc = IntArray(2)
        getLocationInWindow(navLoc)
        val ox = (navLoc[0] - rootLoc[0]).toFloat()
        val oy = (navLoc[1] - rootLoc[1]).toFloat()
        val s = Theme.scheme
        val matP = Theme.materialAppP.coerceIn(0f, 1f)
        val solP = Theme.appThemeP.coerceIn(0f, 1f)
        val grP = Theme.graphiteAppP.coerceIn(0f, 1f)
        val evP = Theme.everythingAppP.coerceIn(0f, 1f)
        val cleanP = (solP + grP).coerceIn(0f, 1f)
        val fp = floatP
        val isFloat = fp > 0.5f
        val my = if (coverCompact) 0f else dpf(2f)
        val dockMx = if (coverCompact) 0f else if (isFloat) dpf(16f) else 0f
        val dockRect = RectF(ox + dockMx, oy + my, ox + width - dockMx, oy + height - my)
        val dockRad = if (isFloat) ((height - my * 2f) * 0.5f).coerceAtLeast(dpf(18f)) else 0f

        val matDockFill = ColorMath.blend(s.surfaceContainerHigh, s.surfaceContainer, 0.28f)
        val solDockFill = ColorMath.blend(s.surfaceContainerLow, s.surfaceContainerHigh, if (s.dark) 0.45f else 0.55f)
        val grDockFill = if (s.dark) 0xFF151515.toInt() else 0xFFF0F0F0.toInt()
        val evDockFill = if (s.dark) 0xFF141417.toInt() else 0xFFF0F0F4.toInt()
        val dockRgb = ColorMath.blend(ColorMath.blend(ColorMath.blend(matDockFill, solDockFill, solP), grDockFill, grP), evDockFill, evP)
        val dockFillColor = if (isFloat) ColorMath.withAlpha(dockRgb, 0.92f) else ColorMath.withAlpha(s.surfaceContainer, 0.84f)

        val tabs = ArrayList<NavEasterEggTab>(items.size)
        val childLoc = IntArray(2)
        items.forEachIndexed { i, (label, filledIc, outlineIc) ->
            val sel = i == selected
            val iv = icons.getOrNull(i)?.view ?: return@forEachIndexed
            val tv = labels.getOrNull(i)
            iv.getLocationInWindow(childLoc)
            val icSize = dpf(24f * (1f + 0.05f * focusVals[i]))
            val icCX = childLoc[0] - rootLoc[0] + iv.width * 0.5f
            val icCY = childLoc[1] - rootLoc[1] + iv.height * 0.5f
            val iconRect = RectF(icCX - icSize * 0.5f, icCY - icSize * 0.5f, icCX + icSize * 0.5f, icCY + icSize * 0.5f)
            val matSelIc = s.onSecondaryContainer
            val solDefIc = ColorMath.blend(s.onSecondaryContainer, s.primary, 0.55f)
            val solSelIc = ColorMath.blend(solDefIc, s.primary, fp)
            val evSelIc = s.inverseOnSurface
            val selIconCol = ColorMath.blend(ColorMath.blend(matSelIc, solSelIc, cleanP), evSelIc, evP)
            val unselCol = if (cleanP > 0.5f) ColorMath.blend(s.onSurfaceVariant, s.onSurface, 0.20f) else s.onSurfaceVariant
            val glyph = if (sel || (cleanP > 0.5f && fp > 0.5f)) filledIc else outlineIc
            val lblVis = tv != null && tv.alpha > 0.25f && tv.width > 0 && tv.height > 0
            var lblCX = icCX
            var lblCY = icCY + dpf(20f)
            var lblCol = unselCol
            var lblPx = dpf(12f)
            if (tv != null && lblVis) {
                tv.getLocationInWindow(childLoc)
                lblCX = childLoc[0] - rootLoc[0] + tv.width * 0.5f
                lblCY = childLoc[1] - rootLoc[1] + tv.height * 0.5f
                lblCol = tv.currentTextColor
                lblPx = tv.textSize
            }
            tabs.add(
                NavEasterEggTab(
                    iconPath = glyph,
                    iconColor = if (sel) selIconCol else unselCol,
                    iconRect = iconRect,
                    label = label,
                    labelColor = lblCol,
                    labelTextSizePx = lblPx,
                    labelCenterX = lblCX,
                    labelCenterY = lblCY,
                    labelVisible = lblVis,
                ),
            )
        }
        return NavEasterEggGeometry(dockRect, dockRad, isFloat, dockFillColor, tabs)
    }

    companion object {
        data class FloatingGeometry(
            val dockLeft: Float,
            val dockTop: Float,
            val dockRight: Float,
            val dockBottom: Float,
            val pillTop: Float,
            val pillBottom: Float,
            val inset: Float,
            val slotWidth: Float,
        ) {
            fun slotLeft(index: Int): Float = dockLeft + inset + index * slotWidth
            fun slotRight(index: Int): Float = dockLeft + inset + (index + 1) * slotWidth
        }

        /** Pure geometry helper ensuring the selected floating chip's left/right dock whitespace matches its top/bottom whitespace. */
        fun computeFloatingGeometry(
            barWidth: Float,
            barHeight: Float,
            itemCount: Int,
            dockMxPx: Float,
            dockMyPx: Float,
            maxPillHPx: Float,
            minVertGapTotalPx: Float,
            minPillHPx: Float,
            minInsetPx: Float,
        ): FloatingGeometry {
            val dockTop = dockMyPx
            val dockBottom = barHeight - dockMyPx
            val dockInnerH = (dockBottom - dockTop).coerceAtLeast(minPillHPx + minInsetPx * 2f)
            val pillH = minOf(maxPillHPx, dockInnerH - minVertGapTotalPx).coerceAtLeast(minPillHPx)
            val midY = (dockTop + dockBottom) * 0.5f
            val pillTop = midY - pillH * 0.5f
            val pillBottom = midY + pillH * 0.5f
            val inset = ((dockInnerH - pillH) * 0.5f).coerceAtLeast(minInsetPx)
            val dockLeft = dockMxPx
            val dockRight = (barWidth - dockMxPx).coerceAtLeast(dockLeft + inset * 2f + minPillHPx)
            val n = itemCount.coerceAtLeast(1)
            val slotWidth = ((dockRight - dockLeft - inset * 2f) / n).coerceAtLeast(1f)
            return FloatingGeometry(dockLeft, dockTop, dockRight, dockBottom, pillTop, pillBottom, inset, slotWidth)
        }
    }
}

/**
 * Pure-Kotlin Cover-Display unified bottom dock layout:
 * compact 3-icon Floating Tab capsule on the right + Mini Player filling all remaining left space at identical height.
 */
object CoverBottomDockMath {
    data class Metrics(
        val dockH: Int,
        val dockTop: Int,
        val dockBottom: Int,
        val padB: Int,
        val miniL: Int,
        val miniR: Int,
        val tabL: Int,
        val tabR: Int,
        val tabW: Int,
        val gap: Int,
        val inset: Int,
    )

    fun compute(
        screenW: Int,
        screenH: Int,
        insetLeft: Int,
        insetRight: Int,
        insetBottom: Int,
        density: Float,
        itemCount: Int = 3,
        hasPlayer: Boolean = true,
    ): Metrics {
        val d = density.coerceAtLeast(0.5f)
        fun px(dpVal: Float): Int = (dpVal * d + 0.5f).toInt()
        val sidePad = px(10f)
        val safeL = insetLeft + sidePad
        val safeR = (screenW - insetRight - sidePad).coerceAtLeast(safeL + px(200f))
        val safeW = (safeR - safeL).coerceAtLeast(px(200f))
        val dockH = px(52f)
        val padB = insetBottom + px(4f)
        val dockBottom = (screenH - padB).coerceAtLeast(dockH + px(8f))
        val dockTop = dockBottom - dockH
        val inset = px(5f)
        val n = itemCount.coerceAtLeast(1)
        val slotW = px(44f)
        val natTabW = n * slotW + inset * 2
        val gap = px(8f)
        val tabW = natTabW.coerceAtMost((safeW * 0.48f).toInt().coerceAtLeast(px(108f)))
        val tabR: Int
        val tabL: Int
        if (hasPlayer) {
            tabR = safeR
            tabL = (tabR - tabW).coerceAtLeast(safeL + px(110f) + gap)
        } else {
            tabL = safeL + (safeW - tabW) / 2
            tabR = tabL + tabW
        }
        val miniL = safeL
        val miniR = (tabL - gap).coerceAtLeast(miniL + px(100f))
        return Metrics(
            dockH = dockH,
            dockTop = dockTop,
            dockBottom = dockBottom,
            padB = padB,
            miniL = miniL,
            miniR = miniR,
            tabL = tabL,
            tabR = tabR,
            tabW = tabR - tabL,
            gap = gap,
            inset = inset,
        )
    }
}

/**
 * Zero-saveLayer edge-fade container: overlays smooth transparent -> Theme.scheme.surface gradients on edges.
 * Visually identical to DST_IN alpha masking over surface with zero offscreen FBO allocation or HWUI flicker.
 */
@SuppressLint("ViewConstructor")
class EdgeFadeFrame(
    ctx: Context,
    private val topDp: Float = 0f,
    private val bottomDp: Float = 0f,
    private val leftDp: Float = 0f,
    private val rightDp: Float = 0f,
) : FrameLayout(ctx) {
    private val fadePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var topGrad: LinearGradient? = null
    private var botGrad: LinearGradient? = null
    private var leftGrad: LinearGradient? = null
    private var rightGrad: LinearGradient? = null
    private var lastW = -1
    private var lastH = -1
    private var lastSurface = 0

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        val w = width.toFloat(); val h = height.toFloat()
        if (w <= 1f || h <= 1f || (topDp <= 0f && bottomDp <= 0f && leftDp <= 0f && rightDp <= 0f)) return
        val surf = Theme.scheme.surface
        val clr = ColorMath.withAlpha(surf, 0f)
        val tPx = dpf(topDp).coerceAtMost(h * 0.42f)
        val bPx = dpf(bottomDp).coerceAtMost(h * 0.42f)
        val lPx = dpf(leftDp).coerceAtMost(w * 0.42f)
        val rPx = dpf(rightDp).coerceAtMost(w * 0.42f)
        if (lastW != width || lastH != height || lastSurface != surf) {
            lastW = width; lastH = height; lastSurface = surf
            topGrad = if (tPx > 0.5f) LinearGradient(0f, 0f, 0f, tPx, surf, clr, Shader.TileMode.CLAMP) else null
            botGrad = if (bPx > 0.5f) LinearGradient(0f, h - bPx, 0f, h, clr, surf, Shader.TileMode.CLAMP) else null
            leftGrad = if (lPx > 0.5f) LinearGradient(0f, 0f, lPx, 0f, surf, clr, Shader.TileMode.CLAMP) else null
            rightGrad = if (rPx > 0.5f) LinearGradient(w - rPx, 0f, w, 0f, clr, surf, Shader.TileMode.CLAMP) else null
        }
        topGrad?.let { fadePaint.shader = it; canvas.drawRect(0f, 0f, w, tPx, fadePaint) }
        botGrad?.let { fadePaint.shader = it; canvas.drawRect(0f, h - bPx, w, h, fadePaint) }
        leftGrad?.let { fadePaint.shader = it; canvas.drawRect(0f, 0f, lPx, h, fadePaint) }
        rightGrad?.let { fadePaint.shader = it; canvas.drawRect(w - rPx, 0f, w, h, fadePaint) }
    }
}

/** Compact M3E numeric stepper counter ([ − ]  5秒  [ + ]); tap = ±1, long-press = ±5. */
@SuppressLint("ViewConstructor")
class StepCounter(
    ctx: Context,
    initial: Int,
    private val minVal: Int = 1,
    private val maxVal: Int = 60,
    private val suffix: String = "秒",
    private val onChange: (Int) -> Unit,
) : LinearLayout(ctx) {
    var value: Int = initial.coerceIn(minVal, maxVal)
        private set
    private val minusBtn: FrameLayout
    private val minusIcon = View(ctx)
    private val plusBtn: FrameLayout
    private val plusIcon = View(ctx)
    private val valTv = ctx.text("", Type.TitleSmall, Theme.scheme.onSurface, 1) {
        gravity = Gravity.CENTER
        typeface = Fonts.weight(700)
        if (sdk < 21) paint.isFakeBoldText = true
    }

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(4), dp(4), dp(4), dp(4))
        minusBtn = FrameLayout(ctx).apply {
            isClickable = true
            contentDescription = "減らす"
            addView(minusIcon, flp(dp(18), dp(18), Gravity.CENTER))
            setOnClickListener { step(-1) }
            setOnLongClickListener { step(-5); true }
        }
        Press.attach(minusBtn, 0.88f)
        plusBtn = FrameLayout(ctx).apply {
            isClickable = true
            contentDescription = "増やす"
            addView(plusIcon, flp(dp(18), dp(18), Gravity.CENTER))
            setOnClickListener { step(+1) }
            setOnLongClickListener { step(+5); true }
        }
        Press.attach(plusBtn, 0.88f)
        addView(minusBtn, lp(dp(32), dp(32)))
        addView(valTv, lp(dp(46), WRAP))
        addView(plusBtn, lp(dp(32), dp(32)))
        refreshColors()
    }

    private fun step(delta: Int) {
        val next = (value + delta).coerceIn(minVal, maxVal)
        if (next == value) return
        value = next
        try {
            performHapticFeedback(
                if (android.os.Build.VERSION.SDK_INT >= 21) android.view.HapticFeedbackConstants.CLOCK_TICK
                else android.view.HapticFeedbackConstants.KEYBOARD_TAP
            )
        } catch (_: Throwable) { }
        valTv.pivotX = valTv.width * 0.5f; valTv.pivotY = valTv.height * 0.5f
        valTv.springs.scale.snapTo(1.16f)
        valTv.springs.scale.animateTo(1f, Motion.spatialFast)
        refreshColors()
        onChange(value)
    }

    fun refreshColors() {
        val s = Theme.scheme
        val solP = Theme.appThemeP.coerceIn(0f, 1f)
        val grP = Theme.graphiteAppP.coerceIn(0f, 1f)
        val evP = Theme.everythingAppP.coerceIn(0f, 1f)
        val matP = Theme.materialAppP
        val outerRad = 20f * matP + 9f * solP + 11f * grP + 20f * evP
        val btnRad = 16f * matP + 7f * solP + 8f * grP + 16f * evP
        val outerBg = if (evP > 0.5f || grP > 0.5f) s.surfaceContainer else s.surfaceContainerHigh
        bgd = shape(outerBg, outerRad)
        valTv.text = "$value$suffix"
        valTv.setTextColor(s.onSurface)
        valTv.typeface = when {
            evP > 0.5f -> Fonts.geistMono(context)
            grP > 0.5f -> Fonts.geist(context, semiBold = true)
            else -> Fonts.weight(700)
        }
        val canMinus = value > minVal
        val canPlus = value < maxVal
        minusBtn.bgd = shape(if (canMinus) s.secondaryContainer else ColorMath.withAlpha(s.onSurface, 0.06f), btnRad)
        minusIcon.bgd = IconDrawable(Ic.REMOVE, if (canMinus) s.onSecondaryContainer else ColorMath.withAlpha(s.onSurface, 0.30f), dp(18))
        minusBtn.alpha = if (canMinus) 1f else 0.55f
        plusBtn.bgd = shape(if (canPlus) s.secondaryContainer else ColorMath.withAlpha(s.onSurface, 0.06f), btnRad)
        plusIcon.bgd = IconDrawable(Ic.ADD, if (canPlus) s.onSecondaryContainer else ColorMath.withAlpha(s.onSurface, 0.30f), dp(18))
        plusBtn.alpha = if (canPlus) 1f else 0.55f
    }
}

/** Theme-aware horizontal settings slider (Material / Solid / Graphite / Everything) with live callback & tick haptics. */
@SuppressLint("ViewConstructor")
class M3Slider(
    ctx: Context,
    initial: Int,
    private val minVal: Int,
    private val maxVal: Int,
    private val step: Int = 1,
    private val onChange: (Int) -> Unit,
) : View(ctx) {
    var value: Int = snap(initial)
        private set

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val trackRect = RectF()
    private val thumbRect = RectF()
    private var dragging = false
    private var pressScale = 1f
    private val pressSpring = Spring(1f, Motion.spatialFast) { v -> pressScale = v; invalidate() }

    init {
        isClickable = true
    }

    fun setValue(newValue: Int) {
        val next = snap(newValue)
        if (next != value) {
            value = next
            invalidate()
        }
    }

    private fun snap(v: Int): Int {
        val c = v.coerceIn(minVal, maxVal)
        val s = step.coerceAtLeast(1)
        return (minVal + (((c - minVal) + s / 2) / s) * s).coerceIn(minVal, maxVal)
    }

    private fun frac(): Float {
        val span = (maxVal - minVal).coerceAtLeast(1)
        return ((value - minVal).toFloat() / span.toFloat()).coerceIn(0f, 1f)
    }

    override fun onMeasure(wSpec: Int, hSpec: Int) {
        val w = if (MeasureSpec.getMode(wSpec) == MeasureSpec.EXACTLY) MeasureSpec.getSize(wSpec) else dp(220)
        setMeasuredDimension(w, dp(36))
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        val pad = dpf(11f)
        val spanPx = (width - pad * 2f).coerceAtLeast(1f)
        fun updateFromX(x: Float) {
            val f = ((x - pad) / spanPx).coerceIn(0f, 1f)
            val next = snap(minVal + ((maxVal - minVal) * f).roundToInt())
            if (next != value) {
                value = next
                try {
                    performHapticFeedback(
                        if (android.os.Build.VERSION.SDK_INT >= 21) android.view.HapticFeedbackConstants.CLOCK_TICK
                        else android.view.HapticFeedbackConstants.KEYBOARD_TAP
                    )
                } catch (_: Throwable) { }
                invalidate()
                onChange(value)
            }
        }
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                dragging = true
                parent?.requestDisallowInterceptTouchEvent(true)
                pressSpring.animateTo(1.16f, Motion.spatialFast)
                updateFromX(e.x)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (dragging) updateFromX(e.x)
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (dragging) {
                    dragging = false
                    parent?.requestDisallowInterceptTouchEvent(false)
                    pressSpring.animateTo(1f, Motion.spatialFast)
                }
                return true
            }
        }
        return super.onTouchEvent(e)
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val s = Theme.scheme
        val solP = Theme.appThemeP.coerceIn(0f, 1f)
        val evP = Theme.everythingAppP.coerceIn(0f, 1f)
        val pad = dpf(11f)
        val cy = h * 0.5f
        val left = pad
        val right = (w - pad).coerceAtLeast(left + 1f)
        val f = frac()
        val thumbX = lerp(left, right, f)

        val trackH = dpf(lerp(5.5f, 4.0f, maxOf(solP, evP)))
        val trackR = trackH * 0.5f
        val inactiveCol = ColorMath.withAlpha(s.onSurface, if (s.dark) 0.16f else 0.12f)
        val activeCol = ColorMath.blend(s.primary, s.inverseSurface, evP)

        paint.style = Paint.Style.FILL
        paint.color = inactiveCol
        trackRect.set(left, cy - trackH * 0.5f, right, cy + trackH * 0.5f)
        canvas.drawRoundRect(trackRect, trackR, trackR, paint)

        paint.color = activeCol
        trackRect.set(left, cy - trackH * 0.5f, thumbX.coerceAtLeast(left + trackH), cy + trackH * 0.5f)
        canvas.drawRoundRect(trackRect, trackR, trackR, paint)

        // Thumb: Solid = classic circle, Material/Graphite/Everything = crisp expressive vertical pill
        if (solP > 0.5f) {
            val r = dpf(9.5f) * pressScale
            paint.color = ColorMath.withAlpha(Color.BLACK, 0.22f)
            canvas.drawCircle(thumbX, cy + dpf(1.2f), r, paint)
            paint.color = Color.WHITE
            canvas.drawCircle(thumbX, cy, r, paint)
        } else {
            val tw = dpf(5.0f) * lerp(1f, 0.88f, (pressScale - 1f) / 0.16f)
            val th = dpf(20f) * pressScale
            paint.color = if (evP > 0.5f) Scheme.NOTHING_RED else activeCol
            thumbRect.set(thumbX - tw * 0.5f, cy - th * 0.5f, thumbX + tw * 0.5f, cy + th * 0.5f)
            canvas.drawRoundRect(thumbRect, tw * 0.5f, tw * 0.5f, paint)
        }
    }
}
