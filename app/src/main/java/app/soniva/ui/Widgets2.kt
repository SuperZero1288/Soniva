package app.soniva.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import app.soniva.AppTheme
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** Connected segmented control: M3E connected pills ("Material"), Framework7 v8 .segmented-strong ("Solid"), or Nothing modular pill ("Everything"). */
@SuppressLint("ViewConstructor")
class ConnectedGroup(ctx: Context, labels: List<Pair<String, String?>>, initial: Int, val onSelect: (Int) -> Unit) : LinearLayout(ctx) {
    private val items = ArrayList<Item>()
    private val railPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val hiPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val divPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val railRect = RectF()
    private val hiRect = RectF()
    private val hiLeft = Spring(0f, Motion.spatialDefault) { invalidate() }
    private val hiRight = Spring(0f, Motion.spatialDefault) { invalidate() }
    private var laidOut = false
    var selected = initial
        private set

    @SuppressLint("ViewConstructor")
    private inner class Item(c: Context, val index: Int, val count: Int, label: String, val icon: String?) : TextView(c) {
        val sel = Spring(if (index == selected) 1f else 0f, Motion.spatialDefault) { applyVisual(); invalidate() }
        val press = Spring(0f, Motion.spatialFast) { invalidate() }
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        private val path = Path()
        private val r = RectF()
        private var lastIconChecked: Boolean? = null
        private var lastIconTint = 0
        private val compact4 = count >= 4
        private val compact3Icon = count == 3 && icon != null
        init {
            text = label; type(Type.LabelLarge); gravity = Gravity.CENTER
            if (compact4) setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 12f)
            else if (compact3Icon) setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setWillNotDraw(false); maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
            val hPad = if (compact4 || compact3Icon) 4 else 8
            minHeight = dp(HigLayout.MIN_HIT_TARGET_DP)
            setPadding(dp(hPad), dp(10), dp(hPad), dp(10))
            setOnClickListener { select(index) }
            Press.attach(this, 0.96f) { d -> press.animateTo(if (d) 1f else 0f) }
            applyVisual()
        }
        fun applyVisual() {
            val s = Theme.scheme
            val solP = Theme.appThemeP.coerceIn(0f, 1f)
            val grP = Theme.graphiteAppP.coerceIn(0f, 1f)
            val evP = Theme.everythingAppP.coerceIn(0f, 1f)
            val cleanP = (solP + grP).coerceIn(0f, 1f)
            val t = sel.value.coerceIn(0f, 1f)
            val matFg = ColorMath.blend(s.onSecondaryContainer, s.onPrimary, t)
            val cleanFg = ColorMath.blend(s.onSurfaceVariant, s.onSurface, t)
            val evFg = ColorMath.blend(s.onSurfaceVariant, s.inverseOnSurface, t)
            val fg = ColorMath.blend(ColorMath.blend(matFg, cleanFg, cleanP), evFg, evP)
            if (currentTextColor != fg) setTextColor(fg)
            if (grP > 0.5f) typeface = Fonts.geist(context, semiBold = t >= 0.5f)
            if (compact4) setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, if (evP > 0.5f) 11.5f else 12f)
            else if (compact3Icon) setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, if (evP > 0.5f) 12f else 12.5f)
            if (icon != null && !compact4) {
                val showCheck = cleanP < 0.5f && evP < 0.5f && t >= 0.5f
                val cleanIcCol = if (t >= 0.5f) s.primary else fg
                val icCol = ColorMath.blend(ColorMath.blend(fg, cleanIcCol, cleanP), fg, evP)
                if (lastIconChecked != showCheck || lastIconTint != icCol) {
                    lastIconChecked = showCheck
                    lastIconTint = icCol
                    val icPx = dp(if (compact3Icon) 15 else 18)
                    val d = IconDrawable(if (showCheck) Ic.CHECK else icon, icCol, icPx).apply { setBounds(0, 0, icPx, icPx) }
                    setCompoundDrawables(d, null, null, null); compoundDrawablePadding = dp(if (compact3Icon) 5 else 8)
                }
            } else {
                setCompoundDrawables(null, null, null, null)
            }
        }
        fun refreshColors() { lastIconTint = 0; lastIconChecked = null; applyVisual(); invalidate() }
        override fun onDraw(canvas: Canvas) {
            val matVis = Theme.materialAppP
            if (matVis > 0.01f) {
                val s = Theme.scheme
                val t = sel.value.coerceIn(0f, 1f)
                val full = height / 2f
                val inner = dpf(8f)
                val pr = press.value
                val outer = full
                val innerR = lerp(lerp(inner, full, t), dpf(4f), pr)
                val leftR = if (index == 0) lerp(outer, dpf(12f), pr * (1 - t)) else innerR
                val rightR = if (index == count - 1) lerp(outer, dpf(12f), pr * (1 - t)) else innerR
                r.set(0f, 0f, width.toFloat(), height.toFloat())
                path.reset()
                path.addRoundRect(r, floatArrayOf(leftR, leftR, rightR, rightR, rightR, rightR, leftR, leftR), Path.Direction.CW)
                p.color = ColorMath.withAlpha(ColorMath.blend(s.secondaryContainer, s.primary, t), matVis)
                canvas.drawPath(path, p)
            }
            super.onDraw(canvas)
        }
    }

    init {
        orientation = HORIZONTAL
        isBaselineAligned = false
        setWillNotDraw(false)
        labels.forEachIndexed { i, (l, ic) ->
            val it = Item(ctx, i, labels.size, l, ic)
            items.add(it)
            // Dynamic-Type-safe WRAP_CONTENT height with 44dp minimum hit target so enlarged fonts never clip vertically
            addView(it, LayoutParams(0, android.view.ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { if (i > 0) leftMargin = dp(2) })
        }
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        val selItem = items.getOrNull(selected)
        if (selItem != null && (!laidOut || changed)) {
            hiLeft.snapTo(selItem.left.toFloat())
            hiRight.snapTo(selItem.right.toFloat())
            laidOut = true
        }
    }

    override fun onDraw(canvas: Canvas) {
        val solP = Theme.appThemeP.coerceIn(0f, 1f)
        val grP = Theme.graphiteAppP.coerceIn(0f, 1f)
        val evP = Theme.everythingAppP.coerceIn(0f, 1f)
        val railVis = (solP + grP + evP).coerceIn(0f, 1f)
        if (railVis > 0.01f && width > 0 && height > 0) {
            val s = Theme.scheme
            val evRatio = (evP / railVis.coerceAtLeast(0.01f)).coerceIn(0f, 1f)
            val grRatio = (grP / railVis.coerceAtLeast(0.01f)).coerceIn(0f, 1f)
            val baseRad = lerp(dpf(11f), dpf(11.5f), grRatio)
            val railRad = lerp(baseRad, height / 2f, evRatio)
            val f7RailCol = if (s.dark) 0xFF1F1F24.toInt() else 0xFFE5E5EB.toInt()
            val grRailCol = if (s.dark) 0xFF1C1C1C.toInt() else 0xFFE8E8E8.toInt()
            val evRailCol = if (s.dark) 0xFF1C1C20.toInt() else 0xFFE8E8ED.toInt()
            railRect.set(0f, 0f, width.toFloat(), height.toFloat())
            val railRgb = ColorMath.blend(ColorMath.blend(f7RailCol, grRailCol, grRatio), evRailCol, evRatio)
            railPaint.color = ColorMath.withAlpha(railRgb, railVis)
            canvas.drawRoundRect(railRect, railRad, railRad, railPaint)

            // Crisp 0.6dp vertical separators ONLY for Solid (Graphite stays clean & undivided)
            val hl = hiLeft.value
            val hr = hiRight.value
            if (solP > 0.02f) {
                val divW = dpf(0.6f)
                val divPad = dpf(10f)
                for (i in 1 until items.size) {
                    val sepX = (items[i - 1].right + items[i].left) * 0.5f
                    val dist = minOf(kotlin.math.abs(sepX - hl), kotlin.math.abs(sepX - hr))
                    val inside = sepX > hl + dpf(2f) && sepX < hr - dpf(2f)
                    val edgeFade = if (inside) 0f else (dist / dpf(10f)).coerceIn(0f, 1f)
                    val divA = (if (s.dark) 0.30f else 0.24f) * solP * edgeFade
                    if (divA > 0.01f) {
                        divPaint.color = ColorMath.withAlpha(s.outlineVariant, divA)
                        canvas.drawRect(sepX - divW * 0.5f, divPad, sepX + divW * 0.5f, height - divPad, divPaint)
                    }
                }
            }

            if (hr > hl + dpf(6f)) {
                val inset = lerp(dpf(2.6f), dpf(2.8f), evRatio)
                val lPx = hl + inset
                val rPx = hr - inset
                val tPx = inset
                val bPx = height - inset
                val thumbBaseRad = lerp(dpf(8.5f), dpf(9.0f), grRatio)
                val thumbRad = lerp(thumbBaseRad, (bPx - tPx) * 0.5f, evRatio)

                val shVis = (solP + 0.75f * grP).coerceIn(0f, 1f)
                if (shVis > 0.02f) {
                    hiPaint.color = ColorMath.withAlpha(0xFF000000.toInt(), (if (s.dark) 0.32f else 0.12f) * shVis)
                    hiRect.set(lPx, tPx + dpf(1.2f), rPx, bPx + dpf(1.2f))
                    canvas.drawRoundRect(hiRect, thumbRad, thumbRad, hiPaint)
                }

                val solFill = if (s.dark) 0xFF636366.toInt() else 0xFFFFFFFF.toInt()
                val grFill = if (s.dark) ColorMath.blend(0xFF2B2B2B.toInt(), s.primary, 0.12f) else 0xFFFFFFFF.toInt()
                val evFill = s.inverseSurface
                val fillCol = ColorMath.blend(ColorMath.blend(solFill, grFill, grRatio), evFill, evRatio)
                hiPaint.color = ColorMath.withAlpha(fillCol, railVis)
                hiRect.set(lPx, tPx, rPx, bPx)
                canvas.drawRoundRect(hiRect, thumbRad, thumbRad, hiPaint)
            }
        }
        super.onDraw(canvas)
    }

    fun refreshColors() { items.forEach { it.refreshColors() }; invalidate() }

    fun select(i: Int, notify: Boolean = true) {
        if (i == selected) return
        selected = i
        items.forEach { it.sel.animateTo(if (it.index == i) 1f else 0f, Motion.spatialDefault) }
        items.getOrNull(i)?.let { target ->
            if (laidOut) {
                hiLeft.animateTo(target.left.toFloat(), Motion.spatialDefault)
                hiRight.animateTo(target.right.toFloat(), Motion.spatialDefault)
            }
        }
        if (notify) onSelect(i)
    }
}

/** Slowly morphing M3 Expressive scalloped blob; when [colorCycle] is true, its gradient hue shifts smoothly over time. */
class MorphBlob(ctx: Context) : View(ctx) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private var t = 0f
    private var lastColorT = -1f
    var colors = intArrayOf(Theme.scheme.primaryContainer, Theme.scheme.tertiaryContainer)
        set(v) { field = v; shaderDirty = true; invalidate() }
    var colorCycle = false
    private var shaderDirty = true
    var lobes = 9
    var wobble = 0.085f
    private val baseHue = Theme.scheme.hue
    private val tick: (Float) -> Boolean = { dt -> t += dt; invalidate(); isShown }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); Ticker.add(tick) }
    override fun onDetachedFromWindow() { Ticker.remove(tick); super.onDetachedFromWindow() }
    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility == VISIBLE && windowToken != null) Ticker.add(tick)
    }
    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) { shaderDirty = true }

    override fun onDraw(canvas: Canvas) {
        if (colorCycle && (shaderDirty || t - lastColorT >= 0.09f)) {
            lastColorT = t
            val dark = Theme.scheme.dark
            val toneA = if (dark) 34.0 else 86.0
            val toneB = if (dark) 26.0 else 80.0
            val h1 = (baseHue + t * 20.0) % 360.0
            val h2 = (h1 + 55.0) % 360.0
            val c1 = ColorMath.fromHct(h1, 46.0, toneA)
            val c2 = ColorMath.fromHct(h2, 42.0, toneB)
            p.shader = LinearGradient(0f, 0f, width.toFloat(), height.toFloat(), c1, c2, Shader.TileMode.CLAMP)
            shaderDirty = false
        } else if (shaderDirty) {
            p.shader = LinearGradient(0f, 0f, width.toFloat(), height.toFloat(), colors[0], colors[1], Shader.TileMode.CLAMP)
            shaderDirty = false
        }
        val cx = width / 2f; val cy = height / 2f
        val base = minOf(width, height) * 0.42f
        path.reset()
        val steps = 96
        val rot = t * 0.24f
        val w2 = wobble * (0.85f + 0.15f * sin(t * 0.9f))
        for (i in 0..steps) {
            val a = i * 2 * PI / steps
            val r = base * (1 + w2 * cos(lobes * a + t * 0.5) + 0.025 * sin(3 * a - t * 1.1))
            val x = cx + (r * cos(a + rot)).toFloat(); val y = cy + (r * sin(a + rot)).toFloat()
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        path.close()
        canvas.drawPath(path, p)
    }
}

/** Playful M3 Expressive scalloped badge / music play button (like Material 3 music widgets). */
@SuppressLint("ViewConstructor")
class ScallopedBadge(ctx: Context, icon: String, val sizeDp: Int = 52, val iconDp: Int = 24, val lobes: Int = 10) : View(ctx) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private var iconPath = icon
    private var d = IconDrawable(icon, Theme.scheme.onPrimary, dp(iconDp))
    var containerColor = Theme.scheme.primary
        set(v) { field = v; invalidate() }
    var iconColor = Theme.scheme.onPrimary
        set(v) { field = v; d = IconDrawable(iconPath, v, dp(iconDp)); invalidate() }

    fun setIcon(pathStr: String) { iconPath = pathStr; d = IconDrawable(pathStr, iconColor, dp(iconDp)); invalidate() }

    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(dp(sizeDp), dp(sizeDp))

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        val cx = w / 2f; val cy = h / 2f
        val base = minOf(w, h) * 0.45f
        path.reset()
        val steps = 80
        for (i in 0..steps) {
            val a = i * 2 * PI / steps
            val r = base * (1 + 0.095 * cos(lobes * a))
            val x = cx + (r * cos(a)).toFloat(); val y = cy + (r * sin(a)).toFloat()
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        path.close()
    }

    override fun onDraw(canvas: Canvas) {
        p.color = containerColor
        canvas.drawPath(path, p)
        val isz = dp(iconDp)
        d.setBounds((width - isz) / 2, (height - isz) / 2, (width + isz) / 2, (height + isz) / 2)
        d.draw(canvas)
    }
}

/** Dot-to-pill stepper progress indicator (● ● ▬▬▬ ● ●) with spring transitions. */
@SuppressLint("ViewConstructor")
class StepIndicator(ctx: Context, val count: Int) : View(ctx) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val r = RectF()
    private val pos = Spring(0f, Motion.spatialDefault) { invalidate() }

    fun setStep(index: Int, animate: Boolean = true) {
        val target = index.coerceIn(0, (count - 1).coerceAtLeast(0)).toFloat()
        if (animate) pos.animateTo(target, Motion.spatialDefault) else pos.snapTo(target)
    }

    override fun onMeasure(w: Int, h: Int) {
        val dot = dp(8); val pill = dp(28); val gap = dp(7)
        val totalW = if (count <= 0) 0 else pill + (count - 1) * (dot + gap)
        setMeasuredDimension(totalW, dp(12))
    }

    override fun onDraw(canvas: Canvas) {
        val s = Theme.scheme
        val dot = dpf(8f); val pill = dpf(28f); val gap = dpf(7f)
        val cy = height / 2f
        val cur = pos.value
        val inactiveColor = ColorMath.withAlpha(s.onSurfaceVariant, if (s.dark) 0.36f else 0.28f)
        val activeColor = s.primary
        var x = 0f
        for (i in 0 until count) {
            val weight = (1f - kotlin.math.abs(cur - i)).coerceIn(0f, 1f)
            val w = lerp(dot, pill, weight)
            p.color = ColorMath.blend(inactiveColor, activeColor, weight)
            r.set(x, cy - dot / 2f, x + w, cy + dot / 2f)
            canvas.drawRoundRect(r, dot / 2f, dot / 2f, p)
            x += w + gap
        }
    }
}

/** Single-colour Material swatch – round when idle, morphs to a squircle when selected. */
@SuppressLint("ViewConstructor")
class Swatch(ctx: Context, val seed: Int) : View(ctx) {
    var checked = false
        set(v) { field = v; morph.animateTo(if (v) 1f else 0f, Motion.spatialFast) }
    private val morph = Spring(0f, Motion.spatialFast) { invalidate() }
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val r = RectF()
    private val sch = Scheme(seed, true)
    init { isClickable = true; Press.attach(this, 0.88f) }
    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(dp(52), dp(52))
    override fun onDraw(canvas: Canvas) {
        val m = morph.value.coerceIn(0f, 1f)
        r.set(0f, 0f, width.toFloat(), height.toFloat())
        val rad = lerp(width / 2f, dpf(16f), m)
        p.color = sch.primaryP.tone(if (Theme.scheme.dark) 75 else 50)
        canvas.drawRoundRect(r, rad, rad, p)
        if (m > 0.05f) {
            p.color = sch.primaryP.tone(if (Theme.scheme.dark) 25 else 95)
            val cr = dpf(13f) * m
            canvas.drawCircle(width / 2f, height / 2f, cr, p)
            val d = IconDrawable(Ic.CHECK, sch.primaryP.tone(if (Theme.scheme.dark) 90 else 25))
            val s = (dp(16) * m).toInt().coerceAtLeast(1)
            d.setBounds(width / 2 - s / 2, height / 2 - s / 2, width / 2 + s / 2, height / 2 + s / 2)
            d.draw(canvas)
        }
    }
}

/** Pill chip for FORM prerelease channels (BETA 1, ALPHA 2, DEV 12, RC 1), themed live across all 4 app themes. */
fun versionChannelChip(
    ctx: Context,
    label: String,
    channel: String,
    compact: Boolean = false,
    muted: Boolean = false,
    onContainer: Boolean = false,
): TextView {
    val ch = channel.lowercase()
    return TextView(ctx).apply {
        text = label
        maxLines = 1
        setSingleLine(true)
        includeFontPadding = false
        gravity = Gravity.CENTER
        typeface = Fonts.weight(700)
        if (android.os.Build.VERSION.SDK_INT < 21) paint.isFakeBoldText = true
        setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, if (compact) 10f else 11f)
        if (android.os.Build.VERSION.SDK_INT >= 21) letterSpacing = 0.03f
        val hp = dp(if (compact) 7 else 9)
        val vp = dp(if (compact) 2 else 3)
        setPadding(hp, vp, hp, vp)
    }.themeBind { sch ->
        val isEv = AppTheme.isEverything()
        val (bg, fg) = when {
            muted -> ColorMath.withAlpha(sch.onSurfaceVariant, if (sch.dark) 0.20f else 0.14f) to sch.onSurfaceVariant
            onContainer && isEv -> sch.inverseSurface to sch.inverseOnSurface
            onContainer -> when (ch) {
                "alpha", "dev" -> sch.tertiary to sch.onTertiary
                "rc" -> sch.secondary to sch.onSecondary
                else -> sch.primary to sch.onPrimary
            }
            isEv && (ch == "alpha" || ch == "dev") -> ColorMath.withAlpha(Scheme.NOTHING_RED, if (sch.dark) 0.24f else 0.16f) to Scheme.NOTHING_RED
            isEv -> sch.inverseSurface to sch.inverseOnSurface
            ch == "alpha" || ch == "dev" -> ColorMath.withAlpha(sch.tertiary, if (sch.dark) 0.24f else 0.16f) to sch.tertiary
            ch == "rc" -> ColorMath.withAlpha(sch.secondary, if (sch.dark) 0.24f else 0.16f) to sch.secondary
            else -> ColorMath.withAlpha(sch.primary, if (sch.dark) 0.24f else 0.16f) to sch.primary
        }
        bgd = shape(bg, Shape.FULL)
        setTextColor(fg)
    }
}

/**
 * Single-line version text + optional prerelease chip that scales down smoothly in [onMeasure]
 * so narrow cards ("更新を確認") and spec rows never clip or overflow on any screen width or font scale.
 */
@SuppressLint("ViewConstructor")
class VersionBadgeRow(
    ctx: Context,
    baseText: String,
    chipLabel: String?,
    channel: String,
    private val maxSp: Float = 20f,
    private val minSp: Float = 11.5f,
    bold: Boolean = true,
    compactChip: Boolean = true,
    alignEnd: Boolean = false,
    mutedChip: Boolean = false,
    onContainerChip: Boolean = false,
    private val textColorProvider: (Scheme) -> Int = { it.onSurface },
) : LinearLayout(ctx) {
    val baseTv: TextView
    val chipTv: TextView?
    private val gapPx = dp(6)

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL or if (alignEnd) Gravity.END else Gravity.START
        baseTv = TextView(ctx).apply {
            text = baseText
            maxLines = 1
            setSingleLine(true)
            ellipsize = android.text.TextUtils.TruncateAt.END
            typeface = Fonts.weight(if (bold) 700 else 600)
            if (bold && android.os.Build.VERSION.SDK_INT < 21) paint.isFakeBoldText = true
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, maxSp)
        }.themeBind { sch -> setTextColor(textColorProvider(sch)) }
        addView(baseTv, LayoutParams(WRAP, WRAP))

        chipTv = if (!chipLabel.isNullOrEmpty()) {
            versionChannelChip(ctx, chipLabel, channel, compact = compactChip, muted = mutedChip, onContainer = onContainerChip).also {
                addView(it, LayoutParams(WRAP, WRAP).apply { leftMargin = gapPx })
            }
        } else null
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val mode = MeasureSpec.getMode(widthMeasureSpec)
        val avail = MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight
        if (mode != MeasureSpec.UNSPECIFIED && avail > 0) {
            val chipW = if (chipTv != null) {
                chipTv.measure(MeasureSpec.makeMeasureSpec(avail, MeasureSpec.AT_MOST), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
                chipTv.measuredWidth + gapPx
            } else 0
            val maxBaseW = (avail - chipW).coerceAtLeast(1)
            val txt = baseTv.text?.toString() ?: ""
            baseTv.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, maxSp)
            val naturalW = baseTv.paint.measureText(txt) + baseTv.paddingLeft + baseTv.paddingRight
            if (naturalW > maxBaseW && naturalW > 1f) {
                val fittedSp = (maxSp * (maxBaseW / naturalW) * 0.98f).coerceIn(minSp, maxSp)
                baseTv.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, fittedSp)
            }
        } else {
            baseTv.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, maxSp)
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }
}
