package app.soniva.screens

import app.soniva.ui.bgd
import app.soniva.ui.expandable
import app.soniva.ui.fadeVisible

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import app.soniva.App
import app.soniva.AppTheme
import app.soniva.MainActivity
import app.soniva.Prefs
import app.soniva.ServicePolicy
import app.soniva.model.Album
import app.soniva.model.Artist
import app.soniva.model.BrowsePage
import app.soniva.model.Category
import app.soniva.model.HomePage
import app.soniva.model.Item
import app.soniva.model.PinnedItem
import app.soniva.model.PinnedStore
import app.soniva.model.Playlist
import app.soniva.model.Setlist
import app.soniva.model.SetlistStore
import app.soniva.model.Shelf
import app.soniva.model.Song
import app.soniva.net.SoundCloud
import app.soniva.net.YTM
import app.soniva.player.History
import app.soniva.player.LocalMusic
import app.soniva.player.Player
import app.soniva.ui.ArtView
import app.soniva.ui.Blur
import app.soniva.ui.BtnSize
import app.soniva.ui.BtnStyle
import app.soniva.ui.Chip
import app.soniva.ui.ColorMath
import app.soniva.ui.ConnectedGroup
import app.soniva.ui.Fonts
import app.soniva.ui.GlassLayout
import app.soniva.ui.HomeCategoryBg
import app.soniva.ui.HomeLayoutStore
import app.soniva.ui.NothingCanvasFrame
import app.soniva.ui.SeasonStyle
import app.soniva.ui.IconBtn
import app.soniva.ui.IconDrawable
import app.soniva.ui.IconStyle
import app.soniva.ui.Ic
import app.soniva.ui.ImageLoader
import app.soniva.ui.Insets
import app.soniva.ui.M3Button
import app.soniva.ui.MATCH
import app.soniva.ui.Motion
import app.soniva.ui.ObsScroll
import app.soniva.ui.Press
import app.soniva.ui.Rows
import app.soniva.ui.Shape
import app.soniva.ui.SmoothHeightBox
import app.soniva.ui.Spring
import app.soniva.ui.SpringSpec
import app.soniva.ui.Theme
import app.soniva.ui.Ticker
import app.soniva.ui.Type
import app.soniva.ui.WRAP
import app.soniva.ui.dp
import app.soniva.ui.dpf
import app.soniva.ui.flp
import app.soniva.ui.hbox
import app.soniva.ui.lp
import app.soniva.ui.shape
import app.soniva.ui.springs
import app.soniva.ui.text
import app.soniva.ui.themeBind
import app.soniva.ui.type
import app.soniva.ui.vbox
import java.util.Calendar
import java.util.Random
import kotlin.math.abs
import kotlin.math.roundToInt

abstract class Screen(val main: MainActivity) {
    var view: View? = null
        private set
    internal var lastOrientationLand: Boolean? = null
    internal var lastCoverCompact: Boolean? = null
    val ctx: Context get() = main
    fun ensureView(): View = view ?: build().also { view = it; lastOrientationLand = main.isLandscape; lastCoverCompact = main.isCoverCompact }
    protected abstract fun build(): View
    open fun onShown() {}
    open fun onDestroy() {}
    open fun onPlayerChanged() {}
    open fun onThemeChanged() {}
    open fun onServiceChanged() {}
    open fun onOrientationChanged(landscape: Boolean) {}
    open fun scrollToTop() {}
    open fun handleBack(): Boolean = false
}

/** Common scaffold: scrolling column + a liquid-glass top app bar that fades in on scroll. */
abstract class ScrollScreen(main: MainActivity) : Screen(main) {
    protected lateinit var scaffoldRoot: FrameLayout
    lateinit var scroll: ObsScroll
    lateinit var column: LinearLayout
    lateinit var topBar: GlassLayout
    lateinit var topTitle: android.widget.TextView
    private var backBtn: IconBtn? = null
    private var insetListener: (() -> Unit)? = null
    protected var barThreshold = dp(120)
    private var barShown = false
    private var hasPersistentBar = false
    private var topGradP = 0f
    private val topGradSpring = Spring(0f, SpringSpec(190f, 0.96f)) { p ->
        topGradP = p.coerceIn(0f, 1f)
        applyTopBarGradient(topGradP)
    }
    private var morphTitle: android.widget.TextView? = null
    private var morphAnchor: android.widget.TextView? = null
    private var morphBigSp = Type.HeadlineLargeE.size
    private var morphFadeViews: List<View> = emptyList()
    protected var extraScrollListener: ((Int) -> Unit)? = null
    protected var pullRefresh: PullRefreshContainer? = null
    protected open fun onInsetsChanged() {}

    protected fun pinTopBarVisible() {
        topGradSpring.snapTo(1f)
        topGradP = 1f
        applyTopBarGradient(1f)
    }

    private fun applyTopBarGradient(p: Float) {
        if (!::topBar.isInitialized) return
        val c = p.coerceIn(0f, 1f)
        topBar.fadeProgress = c
        topBar.tintAlpha = 0.88f * c
        topBar.paused = c < 0.03f
        if (!hasPersistentBar) {
            topBar.alpha = c
            topBar.translationY = if (morphTitle == null) -(1f - c) * dpf(14f) else 0f
        } else {
            topBar.alpha = 1f
            topBar.translationY = 0f
        }
    }

    /** Attaches fixed-header pull-to-refresh so [anchorHeader] stays put while [pullBody] glides down, revealing the refresh pill in the gap. */
    protected fun attachPullRefresh(f: FrameLayout, anchorHeader: View, pullBody: View, onRefresh: () -> Unit) {
        f.removeView(scroll)
        val ptr = PullRefreshContainer(ctx, scroll, anchorHeader, pullBody, onRefresh)
        ptr.addView(scroll, 0, flp(MATCH, MATCH))
        f.addView(ptr, 0, flp(MATCH, MATCH))
        val prev = scroll.onScroll
        scroll.onScroll = { y -> prev?.invoke(y); ptr.onScrollMoved() }
        pullRefresh = ptr
    }

    protected fun scaffold(title: String, showBack: Boolean, actions: List<IconBtn> = emptyList()): FrameLayout {
        val s = Theme.scheme
        val f = NothingCanvasFrame(ctx).apply { setBackgroundColor(s.surface) }
        scaffoldRoot = f
        scroll = ObsScroll(ctx)
        column = ctx.vbox()
        column.setPadding(Insets.left, 0, Insets.right, main.bottomPad + dp(16))
        scroll.addView(column)
        f.addView(scroll, flp(MATCH, MATCH))
        // HIG Layout ("Differentiate controls from content"): Solid uses a soft scroll-edge blur fade + Liquid Glass control pills (NEVER a flat opaque bar or hard bottom hairline!)
        val evP = Theme.everythingAppP.coerceIn(0f, 1f)
        topBar = GlassLayout(ctx).apply {
            source = scroll; radius = 0f; rim = false
            fadeEdge = 1
            edgeFadeStrength = (1f - evP).coerceIn(0f, 1f)
            bottomHairline = evP > 0.02f
            dotHairline = false
            hairlineAlpha = evP
            tint = Theme.frostTint(s, if (s.dark) 0.26f else 0.14f); tintAlpha = 0.88f
        }
        val solChrome = AppTheme.isSolid()
        val bar = ctx.hbox {
            setPadding(dp(if (solChrome) 8 else 4), 0, dp(if (solChrome) 8 else 4), 0)
            if (showBack) {
                backBtn = IconBtn(ctx, Ic.BACK, if (solChrome) IconStyle.GLASS else IconStyle.STANDARD, if (solChrome) 44 else 48).apply {
                    tint = s.onSurface
                    setOnClickListener { main.pop() }
                }
                addView(backBtn)
            } else addView(android.view.View(ctx), lp(dp(12), 1))
            topTitle = ctx.text(title, Type.TitleLargeE, s.onSurface, 1)
            addView(topTitle, lp(0, WRAP, 1f, l = dp(if (solChrome) 8 else 4), r = dp(4)))
            actions.forEachIndexed { idx, act ->
                if (solChrome && act.style == IconStyle.STANDARD) act.style = IconStyle.GLASS
                addView(act, lp(WRAP, WRAP, l = if (idx > 0 && solChrome) dp(4) else 0))
            }
        }
        topBar.addView(bar, flp(MATCH, dp(64), Gravity.BOTTOM))
        f.addView(topBar, flp(MATCH, WRAP, Gravity.TOP))
        hasPersistentBar = showBack || actions.isNotEmpty()
        val l: () -> Unit = {
            val bh = dp(if (main.isLandscape) 52 else 64)
            topBar.setPadding(Insets.left, Insets.top, Insets.right, 0)
            (bar.layoutParams as FrameLayout.LayoutParams).height = bh
            column.setPadding(Insets.left, 0, Insets.right, main.bottomPad + dp(16))
            updateMorphTitle(scroll.scrollY)
            onInsetsChanged()
        }
        insetListener = l
        Insets.listen(l)
        topGradP = 0f
        topGradSpring.snapTo(0f)
        applyTopBarGradient(0f)
        topTitle.alpha = 0f
        scroll.onScroll = { y ->
            if (morphTitle != null) {
                updateMorphTitle(y)
            } else if (hasPersistentBar) {
                val wantG = if (y <= dp(4)) 0f else (y / barThreshold.toFloat()).coerceIn(0f, 1f)
                if (abs(topGradSpring.target - wantG) > 0.005f) {
                    topGradSpring.animateTo(wantG, SpringSpec(210f, 0.98f))
                }
                val titleT = ((y - barThreshold * 0.6f) / (barThreshold * 0.4f)).coerceIn(0f, 1f)
                if (abs(topTitle.springs.alpha.target - titleT) > 0.01f) {
                    topTitle.springs.alpha.animateTo(titleT, Motion.effectsFast)
                }
            } else {
                val show = y > barThreshold
                if (show != barShown) {
                    barShown = show
                    topGradSpring.animateTo(if (show) 1f else 0f, SpringSpec(175f, 0.96f))
                    topTitle.springs.alpha.animateTo(if (show) 1f else 0f, Motion.effectsDefault)
                    topTitle.springs.ty.snapTo(if (show) -dpf(8f) else 0f)
                    topTitle.springs.ty.animateTo(0f, Motion.spatialFast)
                }
            }
            extraScrollListener?.invoke(y)
        }
        return f
    }

    /**
     * Replaces the duplicate large-title / banner-title pair with ONE unified TextView that continuously
     * morphs in position and size in real time from [anchor] into the top accent gradient banner as you scroll.
     */
    protected fun attachMorphTitle(
        anchor: android.widget.TextView,
        bigType: Type = Type.HeadlineLargeE,
        fadeOut: List<View> = emptyList()
    ) {
        val s = Theme.scheme
        morphAnchor = anchor
        morphBigSp = bigType.size
        morphFadeViews = fadeOut
        anchor.visibility = View.INVISIBLE
        topTitle.visibility = View.INVISIBLE
        val mt = morphTitle ?: ctx.text(anchor.text, bigType, s.onSurface, 1).also { tv ->
            tv.pivotX = 0f
            tv.pivotY = 0f
            scaffoldRoot.addView(tv, flp(WRAP, WRAP, Gravity.TOP or Gravity.START))
            morphTitle = tv
        }
        mt.text = anchor.text
        mt.type(bigType, s.onSurface)
        mt.visibility = View.VISIBLE
        val relayout = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> updateMorphTitle(scroll.scrollY) }
        anchor.addOnLayoutChangeListener(relayout)
        topBar.addOnLayoutChangeListener(relayout)
        anchor.post { updateMorphTitle(scroll.scrollY) }
    }

    protected fun detachMorphTitle() {
        morphTitle?.visibility = View.GONE
        morphAnchor?.visibility = View.VISIBLE
        morphFadeViews.forEach { it.alpha = 1f }
        morphFadeViews = emptyList()
        morphAnchor = null
        topTitle.visibility = View.VISIBLE
    }

    private fun offsetRelativeTo(child: View, ancestor: View): Pair<Float, Float> {
        var x = 0f; var y = 0f
        var v: View? = child
        while (v != null && v !== ancestor) {
            x += v.left.toFloat()
            y += v.top.toFloat()
            v = v.parent as? View
        }
        return x to y
    }

    protected fun updateMorphTitle(scrollY: Int) {
        val mt = morphTitle ?: return
        val anc = morphAnchor ?: return
        if (anc.width <= 0 || topBar.height <= 0) return
        val (sx, sy) = offsetRelativeTo(anc, scroll)
        val (ex, eyRaw) = offsetRelativeTo(topTitle, scaffoldRoot)
        val endScale = (Type.TitleLargeE.size / morphBigSp).coerceIn(0.55f, 1f)
        val mtH = (mt.height.takeIf { it > 0 } ?: anc.height).toFloat()
        val endH = mtH * endScale
        val ey = eyRaw + (topTitle.height - endH) / 2f
        val collapseDist = (sy - ey).coerceAtLeast(dpf(56f))
        val t = (scrollY / collapseDist).coerceIn(0f, 1f)
        val sc = app.soniva.ui.lerp(1f, endScale, t)
        val xt = if (morphFadeViews.isNotEmpty() && sx > ex + dp(8)) ((t - 0.3f) / 0.7f).coerceIn(0f, 1f) else t
        mt.scaleX = sc
        mt.scaleY = sc
        mt.translationX = app.soniva.ui.lerp(sx, ex, xt)
        mt.translationY = app.soniva.ui.lerp(sy, ey, t)
        val maxW = (scaffoldRoot.width - mt.translationX - dp(16)).toInt().coerceAtLeast(dp(80))
        val unscaledW = (maxW / sc).toInt()
        if (mt.maxWidth != unscaledW) mt.maxWidth = unscaledW
        if (morphFadeViews.isNotEmpty()) {
            val fa = (1f - t * 2.5f).coerceIn(0f, 1f)
            morphFadeViews.forEach { it.alpha = fa }
        }

        val wantGrad = if (scrollY <= dp(4)) 0f else ((t - 0.02f) / 0.98f).coerceIn(0f, 1f)
        if (abs(topGradSpring.target - wantGrad) > 0.005f) {
            topGradSpring.animateTo(wantGrad, SpringSpec(210f, 0.98f))
        }
    }

    protected fun animateOrientationSettle(target: View? = if (::column.isInitialized) column else view) {
        target ?: return
        target.alpha = 0.68f
        target.springs.alpha.snapTo(0.68f)
        target.springs.alpha.animateTo(1f, Motion.effectsDefault)
        target.springs.scale.snapTo(0.975f)
        target.springs.scale.animateTo(1f, Motion.liquid)
    }

    override fun onOrientationChanged(landscape: Boolean) {
        insetListener?.invoke()
    }

    override fun onDestroy() {
        pullRefresh?.stopSpin()
        insetListener?.let { Insets.unlisten(it) }
        insetListener = null
    }

    override fun onThemeChanged() {
        val s = Theme.scheme
        val sol = AppTheme.isSolid()
        val evP = Theme.everythingAppP.coerceIn(0f, 1f)
        view?.setBackgroundColor(s.surface)
        view?.invalidate()
        if (::topBar.isInitialized) {
            topBar.fadeEdge = 1
            topBar.edgeFadeStrength = (1f - evP).coerceIn(0f, 1f)
            topBar.bottomHairline = evP > 0.02f
            topBar.dotHairline = false
            topBar.hairlineAlpha = evP
            topBar.tint = Theme.frostTint(s, if (s.dark) 0.26f else 0.14f)
        }
        if (::topTitle.isInitialized) topTitle.setTextColor(s.onSurface)
        morphTitle?.setTextColor(s.onSurface)
        backBtn?.let { btn ->
            btn.style = if (sol) IconStyle.GLASS else IconStyle.STANDARD
            btn.tint = s.onSurface
        }
        pullRefresh?.refreshColors()
        Theme.refreshTree(view)
    }

    override fun scrollToTop() { scroll.smoothScrollTo(0, 0) }

    protected fun headerSpace(): View = View(ctx).also { v -> Insets.listen { v.layoutParams = LinearLayout.LayoutParams(MATCH, Insets.top + dp(8)) } }
}

// ======================================================================= HOME

/** Pure helper resolving Home top-right account avatar badge(s): shows 2 avatars when both YTM & SoundCloud are logged in (unit-tested on JVM). */
object HomeAccountBadges {
    data class Badge(val photo: String, val placeholderIcon: String, val isSoundCloud: Boolean)

    fun resolve(ytmLoggedIn: Boolean, ytPhoto: String, scLoggedIn: Boolean, scAvatar: String): List<Badge> = when {
        ytmLoggedIn && scLoggedIn -> listOf(
            Badge(ytPhoto, Ic.ACCOUNT, isSoundCloud = false),
            Badge(scAvatar, Ic.CLOUD, isSoundCloud = true),
        )
        ytmLoggedIn -> listOf(Badge(ytPhoto, Ic.ACCOUNT, isSoundCloud = false))
        scLoggedIn -> listOf(Badge(scAvatar, Ic.CLOUD, isSoundCloud = true))
        else -> listOf(Badge("", Ic.ACCOUNT, isSoundCloud = false))
    }
}

private fun modeSwitchTabs(): List<Pair<String, String?>> =
    if (ServicePolicy.localEnabled()) {
        listOf(
            "YT(M)" to Ic.CIRCLE_PLAY,
            "SoundCloud" to Ic.CLOUD,
            "ローカル" to Ic.FOLDER,
        )
    } else {
        listOf(
            "YT(M)" to Ic.CIRCLE_PLAY,
            "SoundCloud" to Ic.CLOUD,
        )
    }

class HomeScreen(main: MainActivity) : ScrollScreen(main) {
    private lateinit var shelvesBox: LinearLayout
    private lateinit var pinnedBox: LinearLayout
    private lateinit var chipsRow: LinearLayout
    private var chipsScroll: HorizontalScrollView? = null
    private var serviceSwitch: ConnectedGroup? = null
    private var speedDialView: SpeedDialView? = null
    private var cachedFirstPage: HomePage? = null
    private val cachedMorePages = ArrayList<HomePage>()
    private var cachedLocalSongs: List<Song> = emptyList()
    private var cont: String? = null
    private var loadingMore = false
    private var chipParams: String? = null
    private var loaded = false
    private var serviceDirty = false
    private var loadGen = 0
    private var lastRenderedAppTheme = Prefs.appTheme

    override fun build(): View {
        val s = Theme.scheme
        val f = scaffold("ホーム", false)
        barThreshold = dp(68)
        column.addView(headerSpace())
        // Fixed top header region: greeting + name + account avatar(s) (2 avatars when both YTM & SC logged in!) + settings
        val displayName = when {
            ServicePolicy.ytmEnabled() && Prefs.loggedIn -> Prefs.ytName
            ServicePolicy.scEnabled() && Prefs.scLoggedIn -> Prefs.scName.ifEmpty { "SoundCloud" }
            Prefs.loggedIn -> Prefs.ytName
            Prefs.scLoggedIn -> Prefs.scName.ifEmpty { "SoundCloud" }
            else -> "Soniva"
        }
        val badges = HomeAccountBadges.resolve(Prefs.loggedIn, Prefs.ytPhoto, Prefs.scLoggedIn, Prefs.scAvatar)
        val headerRow = ctx.hbox(Gravity.CENTER_VERTICAL) {
            setPadding(dp(20), dp(8), dp(8), dp(4))
            addView(ctx.vbox {
                addView(ctx.text(greeting(), Type.LabelLarge, s.onSurfaceVariant).themeBind { sch -> setTextColor(sch.onSurfaceVariant) })
                addView(ctx.text(displayName, Type.HeadlineMediumE, s.onSurface, 1).themeBind { sch -> setTextColor(sch.onSurface) })
            }, lp(0, WRAP, 1f))
            val avSize = if (badges.size > 1) dp(34) else dp(40)
            badges.forEachIndexed { idx, b ->
                val av = ArtView(ctx).apply { circle = true; placeholderIcon = b.placeholderIcon }
                if (b.photo.isNotEmpty()) av.load(b.photo, dp(80))
                val holder: View = av
                holder.setOnClickListener { main.push(SettingsScreen(main, SettingsCat.ACCOUNTS)) }
                Press.attach(holder)
                val gapRight = dp(6)
                addView(holder, lp(avSize, avSize, r = gapRight))
            }
            addView(IconBtn(ctx, Ic.SETTINGS, IconStyle.STANDARD, 48).apply { setOnClickListener { main.push(SettingsScreen(main)) } })
        }
        column.addView(headerRow)

        val pullBody = ctx.vbox()
        if (Prefs.serviceMode == ServicePolicy.MODE_SWITCH) {
            val tabs = modeSwitchTabs()
            val sw = ConnectedGroup(ctx, tabs, Prefs.activeService.coerceIn(0, tabs.lastIndex)) { i ->
                main.setActiveService(i)
            }
            serviceSwitch = sw
            pullBody.addView(sw, lp(MATCH, WRAP, l = dp(16), t = dp(10), r = dp(16), b = dp(2)))
        }
        val cs = HorizontalScrollView(ctx).apply { isHorizontalScrollBarEnabled = false }
        chipsRow = ctx.hbox().apply { setPadding(dp(16), dp(12), dp(16), dp(4)) }
        cs.addView(chipsRow)
        chipsScroll = cs
        pullBody.addView(cs)
        pinnedBox = ctx.vbox()
        shelvesBox = ctx.vbox()
        pullBody.addView(shelvesBox)
        column.addView(pullBody)
        scroll.onNearEnd = { loadMore() }
        attachPullRefresh(f, headerRow, pullBody) { load(fromPull = true) }
        return f
    }

    private fun greeting(): String {
        val h = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        return when (h) { in 5..10 -> "おはようございます"; in 11..17 -> "こんにちは"; else -> "こんばんは" }
    }

    override fun onShown() {
        if (!loaded || serviceDirty) { serviceDirty = false; load() }
    }

    override fun onServiceChanged() {
        serviceSwitch?.select(Prefs.activeService, notify = false)
        chipParams = null
        if (view?.isShown == true) {
            serviceDirty = false
            load()
        } else {
            serviceDirty = true
        }
    }

    override fun onPlayerChanged() {
        Theme.refreshTree(view)
    }

    override fun onThemeChanged() {
        super.onThemeChanged()
        serviceSwitch?.refreshColors()
        speedDialView?.refreshTheme()
        if (!Theme.isTransitioning && lastRenderedAppTheme != Prefs.appTheme) {
            lastRenderedAppTheme = Prefs.appTheme
            refreshPinned()
            val first = cachedFirstPage
            if (first != null && ::shelvesBox.isInitialized) {
                shelvesBox.removeAllViews()
                speedDialView = null
                render(first, first = true, animate = false)
                cachedMorePages.forEach { render(it, first = false, animate = false) }
            }
        }
    }

    fun refreshSpeedDialLayout() {
        speedDialView?.refreshLayout()
    }

    /** Immediately reapplies Home section order, visibility, seasonal decoration, and category card backgrounds. */
    fun refreshHomeLayout() {
        val first = cachedFirstPage ?: return
        if (!::shelvesBox.isInitialized) return
        val keepDial = speedDialView
        (keepDial?.parent as? ViewGroup)?.removeView(keepDial)
        shelvesBox.removeAllViews()
        render(first, first = true, animate = false, reuseDial = keepDial)
        cachedMorePages.forEach { render(it, first = false, animate = false) }
    }

    fun refreshPinned(landHint: Boolean = main.isLandscape, animate: Boolean = false) {
        if (!::pinnedBox.isInitialized) return
        val hadVisible = pinnedBox.visibility == View.VISIBLE && pinnedBox.childCount > 0
        pinnedBox.removeAllViews()
        val items = PinnedStore.list()
        if (items.isEmpty()) {
            pinnedBox.visibility = View.GONE
            return
        }
        pinnedBox.visibility = View.VISIBLE
        val s = Theme.scheme
        val sol = AppTheme.isSolid()
        val traits = if (sol) app.soniva.ui.HigLayout.traitsOf(ctx, main.root, landHint) else null
        val mDp = traits?.marginDp ?: 16
        val land = landHint
        val cols = if (sol) (if (traits!!.isRegularWidth) 3 else 2) else (if (land) 3 else 2)
        val gap = dp(if (sol) traits!!.gridGutterDp else 8)
        pinnedBox.addView(ctx.hbox(Gravity.CENTER_VERTICAL) {
            setPadding(dp(mDp), dp(if (sol) 18 else 14), dp(mDp), dp(8))
            addView(View(ctx).themeBind { sch -> bgd = IconDrawable(Ic.PIN, sch.primary, dp(16)) }, lp(dp(16), dp(16), r = dp(6)))
            addView(ctx.text("ピン留め", Type.TitleMedium, s.primary, 1) {
                typeface = Fonts.weight(700)
                if (App.sdk < 21) paint.isFakeBoldText = true
            }.themeBind { sch -> setTextColor(sch.primary) })
        })
        var i = 0
        while (i < items.size) {
            val row = ctx.hbox(Gravity.CENTER_VERTICAL)
            row.setPadding(dp(mDp), 0, dp(mDp), dp(if (sol) 10 else 8))
            for (c in 0 until cols) {
                val p = items.getOrNull(i + c)
                if (p != null) {
                    row.addView(buildPinnedCard(p), lp(0, if (sol) WRAP else dp(56), 1f, r = if (c < cols - 1) gap else 0))
                } else {
                    row.addView(View(ctx), lp(0, dp(56), 1f, r = if (c < cols - 1) gap else 0))
                }
            }
            pinnedBox.addView(row)
            i += cols
        }
        if (animate || !hadVisible) {
            app.soniva.ui.Reveal.cascade(pinnedBox, maxStaggerItems = 6, stepDelayMs = 24L)
        }
    }

    private fun buildPinnedCard(p: PinnedItem): View {
        val s = Theme.scheme
        val sol = AppTheme.isSolid()
        val cardRad = if (sol) 12f else Shape.M
        val liveSl = if (p.isSetlist) SetlistStore.get(p.browseId) else null
        val displayTitle = liveSl?.title ?: p.title
        val displayThumb = liveSl?.thumb ?: p.thumb
        val displaySub = if (liveSl != null) "セットリスト • ${liveSl.songs.size}曲" else p.subtitle
        return ctx.hbox(Gravity.CENTER_VERTICAL) {
            minimumHeight = dp(56)
            themeBind { sch ->
                val isSol = AppTheme.isSolid()
                bgd = shape(if (isSol) sch.surfaceContainer else sch.surfaceContainerHigh, cardRad)
            }
            val artBox: View = if (!displayThumb.isNullOrEmpty()) {
                ArtView(ctx).apply { radiusDp = cardRad; placeholderIcon = if (p.isSetlist) Ic.EQUALIZER else Ic.QUEUE }
                    .also { it.load(displayThumb, dp(112)) }
            } else {
                FrameLayout(ctx).themeBind { sch ->
                    bgd = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(sch.primaryContainer, sch.tertiaryContainer)).apply { cornerRadius = dpf(cardRad) }
                }.apply {
                    addView(View(ctx).themeBind { sch -> bgd = IconDrawable(if (p.isSetlist) Ic.EQUALIZER else Ic.QUEUE, sch.onPrimaryContainer, dp(22)) }, flp(dp(24), dp(24), Gravity.CENTER))
                }
            }
            addView(artBox, lp(dp(56), dp(56), r = dp(10)))
            addView(ctx.vbox {
                addView(ctx.text(displayTitle, Type.TitleSmall, s.onSurface, 1) {
                    typeface = Fonts.weight(600)
                    if (App.sdk < 21) paint.isFakeBoldText = true
                }.themeBind { sch -> setTextColor(sch.onSurface) })
                addView(ctx.text(displaySub, Type.LabelSmall, s.onSurfaceVariant, 1).themeBind { sch -> setTextColor(sch.onSurfaceVariant) }, lp(t = dp(1)))
            }, lp(0, WRAP, 1f, r = dp(if (sol) 6 else 10)))
            if (sol) {
                addView(View(ctx).themeBind { sch -> bgd = IconDrawable(Ic.CHEVRON_RIGHT, ColorMath.withAlpha(sch.onSurfaceVariant, 0.50f)) }, lp(dp(16), dp(16), r = dp(8)))
            }
            setOnClickListener {
                if (p.isSetlist) {
                    if (SetlistStore.get(p.browseId) != null) main.push(SetlistScreen(main, p.browseId))
                    else { PinnedStore.unpin(p.id); refreshPinned() }
                } else {
                    main.push(BrowseScreen(main, p.browseId, null, p.title, p.thumb))
                }
            }
            setOnLongClickListener {
                if (p.isSetlist) {
                    SetlistStore.get(p.browseId)?.let { main.moreSetlist(it) }
                } else {
                    main.more(Playlist(p.browseId, p.title, p.subtitle, p.thumb, p.playlistId))
                }
                true
            }
            Press.attach(this, 0.96f)
        }
    }

    override fun onOrientationChanged(landscape: Boolean) {
        super.onOrientationChanged(landscape)
        speedDialView?.setLandscapeMode(landscape)
        val first = cachedFirstPage ?: return
        if (!::shelvesBox.isInitialized) return
        val keepDial = speedDialView
        (keepDial?.parent as? ViewGroup)?.removeView(keepDial)
        shelvesBox.removeAllViews()
        render(first, first = true, animate = false, landHint = landscape, reuseDial = keepDial)
        cachedMorePages.forEach { render(it, first = false, animate = false, landHint = landscape) }
        animateOrientationSettle(shelvesBox)
    }

    override fun onInsetsChanged() {
        speedDialView?.setLandscapeMode(main.isLandscape)
    }

    fun reloadLocalSongs() {
        if (!ServicePolicy.localEnabled()) {
            cachedLocalSongs = emptyList()
            speedDialView?.updateLocalSongs(emptyList())
            return
        }
        val svc = ServicePolicy.effectiveBrowseService()
        if (svc == ServicePolicy.SVC_LOCAL) {
            if (view?.isShown == true) load() else serviceDirty = true
            return
        }
        App.bg({ LocalMusic.scanDeviceSongs(ctx) }) { r ->
            r.onSuccess { list ->
                cachedLocalSongs = list
                speedDialView?.updateLocalSongs(list)
            }
        }
    }

    private fun load(fromPull: Boolean = false) {
        loaded = true
        val gen = ++loadGen
        val svc = ServicePolicy.effectiveBrowseService()
        val localOn = ServicePolicy.localEnabled()
        speedDialView = null
        cachedFirstPage = null
        cachedMorePages.clear()
        cont = null
        val hideChips = svc == ServicePolicy.SVC_SC || svc == ServicePolicy.SVC_LOCAL
        chipsScroll?.visibility = if (hideChips) View.GONE else View.VISIBLE
        if (hideChips) chipsRow.removeAllViews()
        if (!fromPull) {
            shelvesBox.removeAllViews()
            shelvesBox.addView(Rows.loading(ctx))
        }
        App.bg({
            val local = if (localOn) {
                try { LocalMusic.scanDeviceSongs(ctx) } catch (_: Throwable) { emptyList() }
            } else emptyList()
            val page = when (svc) {
                ServicePolicy.SVC_LOCAL -> {
                    val sh = if (local.isNotEmpty()) {
                        listOf(Shelf("ローカルの曲", local, strapline = "${local.size}曲 • この端末", listStyle = true))
                    } else emptyList()
                    HomePage(emptyList(), sh, null)
                }
                ServicePolicy.SVC_SC -> HomePage(emptyList(), SoundCloud.homeShelves(compact = false), null)
                -1 -> {
                    var scShelves: List<Shelf> = emptyList()
                    val scThread = if (chipParams == null) Thread {
                        scShelves = try { SoundCloud.homeShelves(compact = true) } catch (_: Throwable) { emptyList() }
                    }.apply { start() } else null
                    val ytm = YTM.home(chipParams)
                    scThread?.join(5000)
                    if (scShelves.isEmpty()) ytm
                    else {
                        val merged = ArrayList<Shelf>(ytm.shelves.size + scShelves.size)
                        val insertAt = minOf(2, ytm.shelves.size)
                        merged.addAll(ytm.shelves.subList(0, insertAt))
                        merged.addAll(scShelves)
                        if (insertAt < ytm.shelves.size) merged.addAll(ytm.shelves.subList(insertAt, ytm.shelves.size))
                        HomePage(ytm.chips, merged, ytm.continuation)
                    }
                }
                else -> YTM.home(chipParams)
            }
            page to local
        }) { r ->
            if (fromPull) pullRefresh?.finishRefreshing()
            if (gen != loadGen) return@bg
            shelvesBox.removeAllViews()
            r.onSuccess { (page, local) ->
                cachedLocalSongs = local
                cachedFirstPage = page
                render(page, true)
            }
            r.onFailure { e -> shelvesBox.addView(Rows.error(ctx, e.message ?: "") { load() }) }
        }
    }

    private fun buildLocalHomeBarAndEmpty(): View {
        val s = Theme.scheme
        val ev = AppTheme.isEverything()
        val hasPerm = LocalMusic.hasPermission(ctx)
        val songs = cachedLocalSongs
        return ctx.vbox {
            val bar = ctx.hbox(Gravity.CENTER_VERTICAL) {
                setPadding(dp(16), dp(12), dp(16), dp(4))
                val addBtn = ctx.hbox(Gravity.CENTER) {
                    setPadding(dp(14), dp(8), dp(16), dp(8))
                    addView(View(ctx).themeBind { sch -> bgd = IconDrawable(Ic.ADD, if (AppTheme.isEverything()) sch.onSurface else sch.onSecondaryContainer) }, lp(dp(18), dp(18), r = dp(6)))
                    addView(ctx.text("ファイルを追加", Type.LabelLarge, if (ev) s.onSurface else s.onSecondaryContainer, 1).themeBind { sch -> setTextColor(if (AppTheme.isEverything()) sch.onSurface else sch.onSecondaryContainer) })
                    setOnClickListener { main.pickLocalAudioFile { load() } }
                    Press.attach(this, 0.96f)
                }.themeBind { sch -> bgd = shape(if (AppTheme.isEverything()) sch.surfaceContainerHigh else sch.secondaryContainer, Shape.FULL) }
                addView(addBtn)
                if (songs.size > 1) {
                    val shufBtn = ctx.hbox(Gravity.CENTER) {
                        setPadding(dp(14), dp(8), dp(16), dp(8))
                        addView(View(ctx).themeBind { sch -> bgd = IconDrawable(Ic.SHUFFLE, if (AppTheme.isEverything()) sch.inverseOnSurface else sch.onPrimaryContainer) }, lp(dp(17), dp(17), r = dp(6)))
                        addView(ctx.text("シャッフル (${songs.size}曲)", Type.LabelLarge, if (ev) s.inverseOnSurface else s.onPrimaryContainer, 1).themeBind { sch -> setTextColor(if (AppTheme.isEverything()) sch.inverseOnSurface else sch.onPrimaryContainer) })
                        setOnClickListener { Player.playQueue(songs.shuffled(), 0, "ローカル") }
                        Press.attach(this, 0.96f)
                    }.themeBind { sch -> bgd = shape(if (AppTheme.isEverything()) sch.inverseSurface else sch.primaryContainer, Shape.FULL) }
                    addView(shufBtn, lp(WRAP, WRAP, l = dp(8)))
                }
            }
            addView(HorizontalScrollView(ctx).apply { isHorizontalScrollBarEnabled = false; addView(bar) })
            if (!hasPerm) {
                addView(Rows.empty(
                    ctx,
                    Ic.FOLDER,
                    "端末内の音楽を読み込む",
                    "音声ファイルへのアクセスを許可すると、端末内の楽曲を一覧表示してオフライン再生できます。",
                    "アクセスを許可"
                ) {
                    main.requestLocalMusicPermission { ok ->
                        if (ok) main.notifyLocalMusicChanged()
                        load()
                    }
                })
            } else if (songs.isEmpty()) {
                addView(Rows.empty(
                    ctx,
                    Ic.FOLDER,
                    "ローカルの音楽が見つかりません",
                    "端末の Music フォルダに曲を入れるか、「ファイルを追加」から音声ファイルを選択してください。"
                ))
            }
        }
    }

    private fun render(
        page: HomePage,
        first: Boolean,
        animate: Boolean = true,
        landHint: Boolean = main.isLandscape,
        reuseDial: SpeedDialView? = null,
    ) {
        val sol = AppTheme.isSolid()
        val (rawW, _) = main.viewportSize(landHint)
        val availW = (rawW - Insets.left - Insets.right).coerceAtLeast(dp(280))
        val traits = app.soniva.ui.HigLayout.traitsOf(ctx, main.root, landHint)
        val sideGuide = if (sol) app.soniva.ui.HigLayout.centeredGuideInsetPx(availW, Theme.density, app.soniva.ui.HigLayout.WIDE_MAX_WIDTH_DP) else 0
        if (::shelvesBox.isInitialized) shelvesBox.setPadding(sideGuide, 0, sideGuide, 0)
        val mPx = if (sol) dp(traits.marginDp) else dp(16)
        chipsRow.setPadding(sideGuide + mPx, dp(12), sideGuide + mPx, dp(4))
        serviceSwitch?.let { sw ->
            val l = sw.layoutParams as LinearLayout.LayoutParams
            l.leftMargin = sideGuide + mPx
            l.rightMargin = sideGuide + mPx
            sw.layoutParams = l
        }
        if (first && page.chips.isNotEmpty()) {
            chipsRow.removeAllViews()
            page.chips.forEach { c ->
                val chipSeason = SeasonStyle.detectSeason(c.title)
                val chip = Chip(ctx, c.title)
                chip.checked = c.params != null && c.params == chipParams
                if (chipSeason != null) {
                    val pal = SeasonStyle.palette(chipSeason, Theme.scheme.dark)
                    chip.setTextColor(if (chip.checked) pal.titleColor else pal.chipFg)
                    chip.bgd = shape(if (chip.checked) ColorMath.withAlpha(pal.accent, if (Theme.scheme.dark) 0.36f else 0.28f) else pal.chipBg, Shape.M)
                    chip.themeBind { sch ->
                        val p2 = SeasonStyle.palette(chipSeason, sch.dark)
                        setTextColor(if (checked) p2.titleColor else p2.chipFg)
                        bgd = shape(if (checked) ColorMath.withAlpha(p2.accent, if (sch.dark) 0.36f else 0.28f) else p2.chipBg, Shape.M)
                    }
                }
                chip.setOnClickListener { chipParams = if (chipParams == c.params) null else c.params; load() }
                chipsRow.addView(chip, lp(WRAP, WRAP, r = dp(8)))
            }
        }
        val w = (availW - sideGuide * 2).coerceAtLeast(dp(280))
        val land = if (sol) !traits.isRegularHeight else landHint
        val shelves = if (first) page.shelves.filterNot { SpeedDialData.isSpeedDialShelf(it.title) } else page.shelves
        val svc = ServicePolicy.effectiveBrowseService()
        val localOn = ServicePolicy.localEnabled()
        val allHist = if (localOn) History.list() else History.list().filterNot { LocalMusic.isLocal(it.videoId) }
        val dialLocals = if (localOn) cachedLocalSongs else emptyList()
        val availMasks = SpeedDialData.availableToggleMasks()
        val hasAnyDialSource = SpeedDialData.collect(page.shelves, allHist, dialLocals, SpeedDialData.MASK_ALL, 1).isNotEmpty()
        val dial = if (first && (hasAnyDialSource || svc == ServicePolicy.SVC_LOCAL || availMasks.size >= 2)) {
            if (reuseDial != null) {
                reuseDial.setLandscapeMode(land)
                speedDialView = reuseDial
                reuseDial
            } else {
                SpeedDialView(ctx, main, page.shelves, allHist, dialLocals, land).also { speedDialView = it }
            }
        } else null
        val mixIdx = if (dial != null) shelves.indexOfFirst { SpeedDialData.isMixShelf(it.title) }.let { if (it < 0) 0 else it } else -1

        var animIdx = 0
        fun addAnimated(v: View) {
            val idx = animIdx++
            shelvesBox.addView(v)
            if (animate && App.sdk >= 21) {
                v.alpha = 0f; v.springs.ty.snapTo(dpf(24f))
                v.postDelayed({ v.springs.alpha.animateTo(1f, Motion.effectsSlow); v.springs.ty.animateTo(0f, Motion.spatialDefault) }, 40L * idx)
            }
        }

        fun shelfSourceTag(sh: Shelf): String {
            if (SeasonStyle.detectSeason(sh.title) != null) return "季節"
            val firstItem = sh.items.firstOrNull()
            return when {
                firstItem is Song && LocalMusic.isLocal(firstItem.videoId) -> "ローカル"
                (firstItem is Song && SoundCloud.isTrack(firstItem.videoId)) ||
                    (firstItem is Playlist && SoundCloud.isPlaylist(firstItem.browseId)) ||
                    sh.title.contains("SoundCloud", ignoreCase = true) -> "SC"
                else -> "YTM"
            }
        }

        fun wrapCategoryCard(child: View, sectionId: String, season: SeasonStyle.Season?): View {
            val overrideMode = HomeLayoutStore.bgOverrideFor(sectionId)
            val useSeasonBg = season != null && overrideMode == HomeCategoryBg.INHERIT
            val effBg = if (useSeasonBg) HomeCategoryBg.NONE else HomeCategoryBg.resolveEffective(overrideMode)
            if (!useSeasonBg && effBg == HomeCategoryBg.NONE) return child
            val cardRadDp = when {
                AppTheme.isEverything() -> 14f
                AppTheme.isSolid() -> 18f
                else -> 20f
            }
            val card = FrameLayout(ctx).apply {
                clipToPadding = false
                setPadding(0, 0, 0, dp(14))
                if (useSeasonBg) {
                    val secSeason = season!!
                    var lastDark = Theme.scheme.dark
                    bgd = SeasonStyle.SeasonDecorDrawable(secSeason, lastDark, dpf(cardRadDp))
                    themeBind { sch ->
                        if (sch.dark != lastDark) {
                            lastDark = sch.dark
                            bgd = SeasonStyle.SeasonDecorDrawable(secSeason, lastDark, dpf(cardRadDp))
                        }
                    }
                } else {
                    bgd = shape(HomeCategoryBg.cardFillColor(effBg, Theme.scheme), cardRadDp)
                    themeBind { sch ->
                        val curRad = when {
                            AppTheme.isEverything() -> 14f
                            AppTheme.isSolid() -> 18f
                            else -> 20f
                        }
                        bgd = shape(HomeCategoryBg.cardFillColor(effBg, sch), curRad)
                    }
                }
                addView(child, flp(MATCH, WRAP))
            }
            return ctx.vbox {
                addView(card, lp(MATCH, WRAP, l = dp(12), t = dp(10), r = dp(12), b = dp(2)))
            }
        }

        fun buildShelfView(sh: Shelf): View {
            val secId = HomeLayoutStore.shelfId(sh.title)
            val season = SeasonStyle.detectSeason(sh.title)
            val overrideMode = HomeLayoutStore.bgOverrideFor(secId)
            val useSeasonDecor = season != null && overrideMode == HomeCategoryBg.INHERIT
            val hasCard = useSeasonDecor || HomeCategoryBg.resolveEffective(overrideMode) != HomeCategoryBg.NONE
            val innerW = if (hasCard) (w - dp(24)).coerceAtLeast(dp(240)) else w
            val v = Rows.shelf(
                ctx,
                sh,
                main,
                innerW,
                sh.more?.let { ep -> { main.push(BrowseScreen(main, ep.browseId, ep.params, sh.title, null)) } },
                radioOnSongClick = svc != ServicePolicy.SVC_LOCAL,
                season = if (useSeasonDecor) season else null,
                compactTop = hasCard,
            )
            return wrapCategoryCard(v, secId, season)
        }

        // Build natural default section order, merge with persisted HomeLayoutStore (only when unfiltered by mood chip),
        // and render strictly in user's chosen order & visibility!
        val naturalItems = ArrayList<Pair<String, () -> View>>()
        val discovered = ArrayList<HomeLayoutStore.Entry>()

        if (first) {
            val hasPinned = PinnedStore.list().isNotEmpty()
            var insertedBuiltin = false
            fun addBuiltins() {
                if (insertedBuiltin) return
                insertedBuiltin = true
                if (hasPinned) {
                    discovered.add(HomeLayoutStore.Entry(HomeLayoutStore.ID_PINNED, "ピン留め", "機能"))
                    naturalItems.add(HomeLayoutStore.ID_PINNED to {
                        (pinnedBox.parent as? ViewGroup)?.removeView(pinnedBox)
                        refreshPinned(landHint)
                        wrapCategoryCard(pinnedBox, HomeLayoutStore.ID_PINNED, null)
                    })
                }
                if (dial != null) {
                    discovered.add(HomeLayoutStore.Entry(HomeLayoutStore.ID_SPEED_DIAL, "スピードダイヤル", "機能"))
                    naturalItems.add(HomeLayoutStore.ID_SPEED_DIAL to {
                        (dial.parent as? ViewGroup)?.removeView(dial)
                        wrapCategoryCard(dial, HomeLayoutStore.ID_SPEED_DIAL, null)
                    })
                }
                if (svc == ServicePolicy.SVC_LOCAL) {
                    naturalItems.add("__local_bar__" to { buildLocalHomeBarAndEmpty() })
                }
            }

            if (dial == null || shelves.isEmpty()) addBuiltins()
            shelves.forEachIndexed { i, sh ->
                if (dial != null && i == mixIdx) addBuiltins()
                val secId = HomeLayoutStore.shelfId(sh.title)
                discovered.add(HomeLayoutStore.Entry(secId, sh.title, shelfSourceTag(sh)))
                naturalItems.add(secId to { buildShelfView(sh) })
            }
            if (!insertedBuiltin) addBuiltins()
        } else {
            shelves.forEach { sh ->
                val secId = HomeLayoutStore.shelfId(sh.title)
                discovered.add(HomeLayoutStore.Entry(secId, sh.title, shelfSourceTag(sh)))
                naturalItems.add(secId to { buildShelfView(sh) })
            }
        }

        val layoutEntries = if (chipParams == null) HomeLayoutStore.syncDiscovered(discovered) else HomeLayoutStore.list()
        val ordered = if (chipParams == null) HomeLayoutStore.applyOrder(naturalItems, layoutEntries) else naturalItems
        ordered.forEach { (_, builder) -> addAnimated(builder()) }

        GlassLayout.markAllDirty()
        cont = page.continuation
    }

    private fun loadMore() {
        val svc = ServicePolicy.effectiveBrowseService()
        if (svc == ServicePolicy.SVC_SC || svc == ServicePolicy.SVC_LOCAL) return
        val c = cont ?: return
        if (loadingMore) return
        val gen = loadGen
        loadingMore = true
        App.bg({ YTM.homeContinuation(c) }) { r ->
            loadingMore = false
            if (gen != loadGen) return@bg
            r.onSuccess { cachedMorePages.add(it); render(it, false) }
        }
    }
}

/** Pure data helpers for the 3x3 Speed Dial tile grid (also unit-tested on JVM). */
object SpeedDialData {
    const val MASK_YTM = 1
    const val MASK_SC = 2
    const val MASK_LOCAL = 4
    const val MASK_ALL = MASK_YTM or MASK_SC or MASK_LOCAL
    /** Jacket-like pause shrink ratio applied to the stationary Dice tile while gripping or scrolling Speed Dial. */
    const val DICE_PAUSE_SHRINK = 0.085f

    fun diceShouldPause(gripping: Boolean, scrolling: Boolean): Boolean = gripping || scrolling

    fun dicePauseScale(pauseP: Float): Float = 1f - DICE_PAUSE_SHRINK * pauseP.coerceIn(0f, 1f)

    fun isMidPageSnap(scrollX: Int, pageW: Int, pageCount: Int): Boolean {
        if (pageCount <= 1 || pageW <= 0) return false
        val maxScroll = (pageCount - 1) * pageW
        if (scrollX <= 0 || scrollX >= maxScroll) return false
        return (scrollX % pageW) != 0
    }

    /**
     * Hit-test rule when [SnapPager] sits ABOVE [DiceTile] in Z-order:
     * routes touch-down at (x, y) to the underlying [DiceTile] ONLY when inside the Dice cell bounds
     * AND the pager is settled on a page (no song jacket currently passing over the Dice cell).
     */
    fun shouldRouteTouchToDice(
        x: Float,
        y: Float,
        diceLeft: Int,
        diceTop: Int,
        tilePx: Int,
        scrollX: Int,
        pageW: Int,
        pageCount: Int,
    ): Boolean {
        if (isMidPageSnap(scrollX, pageW, pageCount)) return false
        return x >= diceLeft && x <= diceLeft + tilePx && y >= diceTop && y <= diceTop + tilePx
    }

    data class FixedOrientationMetrics(
        val portraitTilePx: Int,
        val portraitPageW: Int,
        val portraitGridH: Int,
        val landscapeTilePx: Int,
        val landscapePageW: Int,
        val landscapeGridH: Int,
        val rows: Int = 3,
        val cols: Int = 3,
    )

    fun pageCols(rows: Int, squarePage: Boolean): Int {
        val r = rows.coerceIn(1, 4)
        return if (squarePage) r else 3
    }

    fun pagedHasStationaryDice(rows: Int, cols: Int): Boolean =
        rows.coerceIn(1, 4) * cols.coerceIn(1, 4) >= 2

    fun pagedItemsPerPage(rows: Int, cols: Int): Int {
        val cells = (rows.coerceIn(1, 4) * cols.coerceIn(1, 4)).coerceAtLeast(1)
        return if (cells >= 2) cells - 1 else 1
    }

    /** Chunks items into pages matching arbitrary [rows] x [cols] Speed Dial grids. */
    fun pagesForGrid(items: List<Item>, rows: Int, cols: Int, maxPages: Int = 4): List<List<Item>> {
        if (items.isEmpty()) return emptyList()
        val perPage = pagedItemsPerPage(rows, cols)
        return items.take(maxPages * perPage).chunked(perPage)
    }

    /** Number of vertical columns needed in continuous horizontal scroll mode (includes trailing Dice tile). */
    fun freeScrollColumnCount(itemCount: Int, rows: Int): Int {
        val r = rows.coerceIn(1, 4)
        val total = itemCount.coerceAtLeast(0) + 1
        return (total + r - 1) / r
    }

    /**
     * Computes immutable Portrait and Landscape Speed Dial metrics from physical display dimensions (min/max of dmWidth/dmHeight),
     * completely immune to transient root.width or side navigation-bar insets during Landscape <-> Portrait rotation.
     */
    fun computeFixedMetrics(
        dmWidthPx: Int,
        dmHeightPx: Int,
        density: Float,
        padPx: Int,
        gapPx: Int,
        landscapeTilePx: Int,
        solidCenteredGuideMaxDp: Int = 0,
        rows: Int = 3,
        paged: Boolean = true,
        squarePage: Boolean = true,
    ): FixedOrientationMetrics {
        val d = density.coerceAtLeast(0.5f)
        val r = rows.coerceIn(1, 4)
        val cols = if (paged) pageCols(r, squarePage) else r
        val minTile = (if (r >= 4) 64f else 72f) * d
        val minTilePx = (minTile + 0.5f).toInt()
        val physShortPx = minOf(dmWidthPx, dmHeightPx).coerceAtLeast((280f * d + 0.5f).toInt())
        val physLongPx = maxOf(dmWidthPx, dmHeightPx).coerceAtLeast(physShortPx)
        val portGuide = if (solidCenteredGuideMaxDp > 0) {
            app.soniva.ui.HigLayout.centeredGuideInsetPx(physShortPx, d, solidCenteredGuideMaxDp)
        } else 0
        val portStageW = (physShortPx - portGuide * 2).coerceAtLeast((280f * d + 0.5f).toInt())

        if (!paged) {
            val visibleCols = when (r) {
                1 -> 2.35f
                2 -> 2.60f
                3 -> 3.15f
                else -> 3.80f
            }
            val maxFreeTile = (176f * d + 0.5f).toInt()
            val pTile = ((portStageW - padPx * 2 - gapPx * 2) / visibleCols).roundToInt().coerceIn(minTilePx, maxFreeTile)
            val pGridH = pTile * r + gapPx * (r - 1)
            val lMult = when (r) { 1 -> 1.40f; 2 -> 1.18f; 4 -> 0.82f; else -> 1.0f }
            val lTile = (landscapeTilePx * lMult).roundToInt().coerceIn(minTilePx, (164f * d + 0.5f).toInt())
            val lGridH = lTile * r + gapPx * (r - 1)
            return FixedOrientationMetrics(
                portraitTilePx = pTile,
                portraitPageW = portStageW,
                portraitGridH = pGridH,
                landscapeTilePx = lTile,
                landscapePageW = physLongPx,
                landscapeGridH = lGridH,
                rows = r,
                cols = cols,
            )
        }

        val maxPagedTile = (210f * d + 0.5f).toInt()
        val pTile = ((portStageW - padPx * 2 - gapPx * (cols - 1)) / cols).coerceIn(minTilePx, maxPagedTile)
        val pPageW = pTile * cols + gapPx * (cols - 1) + padPx * 2
        val pGridH = pTile * r + gapPx * (r - 1)

        val lMult = when (r) { 1 -> 1.45f; 2 -> 1.18f; 4 -> 0.82f; else -> 1.0f }
        val lTile = (landscapeTilePx * lMult).roundToInt().coerceIn(minTilePx, maxPagedTile)
        val lPageW = lTile * cols + gapPx * (cols - 1) + padPx * 2
        val lGridH = lTile * r + gapPx * (r - 1)
        return FixedOrientationMetrics(
            portraitTilePx = pTile,
            portraitPageW = pPageW,
            portraitGridH = pGridH,
            landscapeTilePx = lTile,
            landscapePageW = lPageW,
            landscapeGridH = lGridH,
            rows = r,
            cols = cols,
        )
    }

    /** Returns the source toggle buttons visible in Speed Dial (omitting Local completely when local media is disabled). */
    fun availableToggleMasks(
        ytmEnabled: Boolean = ServicePolicy.ytmEnabled(),
        scEnabled: Boolean = ServicePolicy.scEnabled(),
        localEnabled: Boolean = ServicePolicy.localEnabled(),
    ): IntArray {
        val out = ArrayList<Int>(3)
        if (ytmEnabled) out.add(MASK_YTM)
        if (scEnabled) out.add(MASK_SC)
        if (localEnabled) out.add(MASK_LOCAL)
        return out.toIntArray()
    }

    fun toggleBit(currentMask: Int, bit: Int): Int = (currentMask xor bit) and MASK_ALL

    fun effectiveMask(rawMask: Int, availableMasks: IntArray = availableToggleMasks()): Int {
        var avail = 0
        for (b in availableMasks) avail = avail or b
        return rawMask and avail
    }

    fun toggleLabel(bit: Int): String = when (bit) {
        MASK_YTM -> "YT(M)"
        MASK_SC -> "SC"
        MASK_LOCAL -> "ローカル"
        else -> ""
    }

    /** Multi-select bitmask matcher: MASK_YTM matches both YTM Art Tracks and YT video uploads. */
    fun matchesMask(item: Item, mask: Int): Boolean {
        if (mask == 0) return false
        return when {
            item is Song && LocalMusic.isLocal(item.videoId) -> (mask and MASK_LOCAL) != 0
            (item is Song && SoundCloud.isTrack(item.videoId)) ||
                (item is Playlist && SoundCloud.isPlaylist(item.browseId)) -> (mask and MASK_SC) != 0
            else -> (mask and MASK_YTM) != 0
        }
    }

    fun isSpeedDialShelf(title: String): Boolean {
        val t = title.trim().lowercase()
        return t.contains("スピードダイヤル") || t.contains("speed dial")
    }

    fun isMixShelf(title: String): Boolean {
        val t = title.trim().lowercase()
        return t.contains("曲のミックス") || t.contains("quick picks")
    }

    private fun keyOf(item: Item): String = when (item) {
        is Song -> "s:${item.videoId}"
        is Album -> "a:${item.browseId}"
        is Playlist -> "p:${item.browseId}"
        is Artist -> "r:${item.browseId}"
        is Category -> "c:${item.params}"
    }

    fun collect(shelves: List<Shelf>, history: List<Song>, maxItems: Int): List<Item> =
        collect(shelves, history, emptyList(), MASK_ALL, maxItems)

    /** Merges Speed Dial shelf, play history, Home shelves, and on-device local tracks filtered by [mask] BEFORE capping at [maxItems]. */
    fun collect(
        shelves: List<Shelf>,
        history: List<Song>,
        localSongs: List<Song> = emptyList(),
        mask: Int = MASK_ALL,
        maxItems: Int = 24,
    ): List<Item> {
        if (mask == 0) return emptyList()
        val out = ArrayList<Item>(maxItems)
        val seen = HashSet<String>()
        fun add(item: Item) {
            if (!matchesMask(item, mask)) return
            if (out.size >= maxItems) return
            if (seen.add(keyOf(item))) out.add(item)
        }
        shelves.filter { isSpeedDialShelf(it.title) }.forEach { sh -> sh.items.forEach(::add) }
        history.forEach(::add)
        shelves.filter { isMixShelf(it.title) }.forEach { sh -> sh.items.forEach(::add) }
        if (mask == MASK_LOCAL) localSongs.forEach(::add)
        shelves.filterNot { isSpeedDialShelf(it.title) || isMixShelf(it.title) }.forEach { sh -> sh.items.forEach(::add) }
        if ((mask and MASK_LOCAL) != 0 && mask != MASK_LOCAL) localSongs.forEach(::add)
        return out
    }

    /** Chunks up to [maxPages] pages of 8 items each (9th cell is reserved for the stationary Dice random-play tile). */
    fun pages(items: List<Item>, maxPages: Int = 3): List<List<Item>> {
        if (items.isEmpty()) return emptyList()
        return items.take(maxPages * 8).chunked(8)
    }

    /** Picks a random playable track (avoiding [currentVideoId] when possible) and shuffles remaining Speed Dial songs as queue. */
    fun pickRandom(items: List<Item>, currentVideoId: String?, rng: Random = Random()): Pair<List<Song>, Item?> {
        val songs = items.filterIsInstance<Song>()
        if (songs.isNotEmpty()) {
            val candidates = if (songs.size > 1 && currentVideoId != null) songs.filter { it.videoId != currentVideoId }.ifEmpty { songs } else songs
            val chosen = candidates[rng.nextInt(candidates.size)]
            val rest = songs.filter { it.videoId != chosen.videoId }.toMutableList()
            for (i in rest.size - 1 downTo 1) {
                val j = rng.nextInt(i + 1)
                val tmp = rest[i]; rest[i] = rest[j]; rest[j] = tmp
            }
            return (listOf(chosen) + rest) to chosen
        }
        if (items.isNotEmpty()) return emptyList<Song>() to items[rng.nextInt(items.size)]
        return emptyList<Song>() to null
    }
}

/**
 * 3x3 Speed Dial grid with independent multi-select source toggle pills (YT(M) / SC / ローカル),
 * maintaining TWO separate fixed-geometry stages (Portrait & Landscape) and switching cleanly between them
 * on rotation so Landscape <-> Portrait transitions never corrupt tile dimensions or paging!
 */
@SuppressLint("ViewConstructor")
private class SpeedDialView(
    ctx: Context,
    private val main: MainActivity,
    private val baseShelves: List<Shelf>,
    private val allHistory: List<Song>,
    initialLocalSongs: List<Song>,
    initialLandscape: Boolean = false
) : LinearLayout(ctx) {
    private val titleView: TextView
    private val availMasks: IntArray = SpeedDialData.availableToggleMasks()
    private val filterPills = ArrayList<TextView>()
    private val stageBox: SmoothHeightBox
    private val stageInner: LinearLayout
    private val portraitStageHolder = ctx.vbox()
    private val landscapeStageHolder = ctx.vbox()
    private var isLandscapeMode: Boolean = initialLandscape
    private var currentPageIdx: Int = 0
    private var portraitPager: SnapPager? = null
    private var landscapePager: SnapPager? = null
    private var portraitPageW: Int = 0
    private var landscapePageW: Int = 0
    private var localSongs: List<Song> = initialLocalSongs
    private var extraScShelves: List<Shelf>? = null
    private var extraYtmShelves: List<Shelf>? = null
    private var loadingSc = false
    private var loadingYtm = false
    private var activePool: List<Item> = emptyList()
    private var portraitDice: DiceTile? = null
    private var landscapeDice: DiceTile? = null
    private val artistBgs = ArrayList<View>()
    private var portraitDots: DotStrip? = null
    private var landscapeDots: DotStrip? = null

    init {
        orientation = VERTICAL
        val s = Theme.scheme
        val nonMatHead = AppTheme.isSolid() || AppTheme.isGraphite() || AppTheme.isEverything()
        titleView = ctx.text("スピードダイヤル", Type.HeadlineSmallE, if (nonMatHead) s.onSurface else s.primary, 1).apply {
            typeface = if (AppTheme.isGraphite() || AppTheme.isEverything()) Fonts.geist(ctx, semiBold = true) else Fonts.weight(700)
            if (App.sdk < 21) paint.isFakeBoldText = true
        }
        addView(titleView, lp(MATCH, WRAP, l = dp(16), t = dp(16), r = dp(16), b = dp(8)))

        if (availMasks.size >= 2) {
            val pillRow = ctx.hbox(Gravity.CENTER_VERTICAL).apply {
                setPadding(dp(16), 0, dp(16), dp(12))
            }
            availMasks.forEachIndexed { idx, bit ->
                val pill = ctx.text(SpeedDialData.toggleLabel(bit), Type.LabelLarge, s.onSurfaceVariant, 1) {
                    gravity = Gravity.CENTER
                    minHeight = dp(35)
                    setPadding(dp(16), dp(6), dp(16), dp(6))
                    isClickable = true
                    setOnClickListener {
                        Prefs.speedDialMask = SpeedDialData.toggleBit(Prefs.speedDialMask, bit)
                        currentPageIdx = 0
                        styleFilterPills()
                        ensureSourcesLoadedIfNeeded(currentEffectiveMask())
                        rebuildStage(animate = true)
                    }
                    Press.attach(this, 0.94f)
                }
                filterPills.add(pill)
                pillRow.addView(pill, lp(WRAP, dp(35), r = if (idx < availMasks.lastIndex) dp(8) else 0))
            }
            addView(HorizontalScrollView(ctx).apply { isHorizontalScrollBarEnabled = false; addView(pillRow) })
        }

        stageBox = SmoothHeightBox(ctx)
        stageInner = ctx.vbox()
        stageInner.addView(portraitStageHolder, lp(MATCH, WRAP))
        stageInner.addView(landscapeStageHolder, lp(MATCH, WRAP))
        stageBox.addView(stageInner, flp(MATCH, WRAP))
        addView(stageBox, lp(MATCH, WRAP))

        styleFilterPills()
        ensureSourcesLoadedIfNeeded(currentEffectiveMask())
        rebuildStage(animate = false)
        applyOrientationVisibility(syncScroll = false)
    }

    private fun currentEffectiveMask(): Int {
        if (availMasks.size == 1) return availMasks[0]
        return SpeedDialData.effectiveMask(Prefs.speedDialMask, availMasks)
    }

    /** Switches between the fixed Portrait stage and fixed Landscape stage without rebuilding or distorting tile geometry. */
    fun setLandscapeMode(land: Boolean) {
        if (isLandscapeMode == land &&
            portraitStageHolder.visibility == (if (land) View.GONE else View.VISIBLE)
        ) return
        isLandscapeMode = land
        applyOrientationVisibility(syncScroll = true)
    }

    private fun applyOrientationVisibility(syncScroll: Boolean) {
        portraitStageHolder.visibility = if (isLandscapeMode) View.GONE else View.VISIBLE
        landscapeStageHolder.visibility = if (isLandscapeMode) View.VISIBLE else View.GONE
        if (syncScroll) {
            val activePager = if (isLandscapeMode) landscapePager else portraitPager
            val activePW = if (isLandscapeMode) landscapePageW else portraitPageW
            val activeDots = if (isLandscapeMode) landscapeDots else portraitDots
            if (activePager != null && activePW > 0) {
                val targetX = currentPageIdx * activePW
                activePager.scrollTo(targetX, 0)
                activePager.post { activePager.scrollTo(targetX, 0) }
                activeDots?.setProgress(currentPageIdx.toFloat())
            }
            requestLayout()
        }
    }

    fun refreshLayout() {
        currentPageIdx = 0
        rebuildStage(animate = true)
    }

    fun updateLocalSongs(songs: List<Song>) {
        localSongs = songs
        if ((currentEffectiveMask() and SpeedDialData.MASK_LOCAL) != 0) {
            rebuildStage(animate = true)
        }
    }

    private fun ensureSourcesLoadedIfNeeded(effMask: Int) {
        if ((effMask and SpeedDialData.MASK_SC) != 0) {
            val hasScInBase = baseShelves.any { sh -> sh.items.any { SpeedDialData.matchesMask(it, SpeedDialData.MASK_SC) } }
            if (!hasScInBase && extraScShelves == null && !loadingSc) {
                loadingSc = true
                App.bg({ SoundCloud.homeShelves(compact = false) }) { r ->
                    loadingSc = false
                    extraScShelves = r.getOrNull().orEmpty()
                    if ((currentEffectiveMask() and SpeedDialData.MASK_SC) != 0) rebuildStage(animate = true)
                }
            }
        }
        if ((effMask and SpeedDialData.MASK_YTM) != 0) {
            val hasYtmInBase = baseShelves.any { sh -> sh.items.any { SpeedDialData.matchesMask(it, SpeedDialData.MASK_YTM) } }
            if (!hasYtmInBase && extraYtmShelves == null && !loadingYtm) {
                loadingYtm = true
                App.bg({ YTM.home(null).shelves }) { r ->
                    loadingYtm = false
                    extraYtmShelves = r.getOrNull().orEmpty()
                    if ((currentEffectiveMask() and SpeedDialData.MASK_YTM) != 0) rebuildStage(animate = true)
                }
            }
        }
    }

    private fun combinedShelves(): List<Shelf> {
        val sc = extraScShelves
        val ytm = extraYtmShelves
        if (sc.isNullOrEmpty() && ytm.isNullOrEmpty()) return baseShelves
        val out = ArrayList<Shelf>(baseShelves.size + (sc?.size ?: 0) + (ytm?.size ?: 0))
        out.addAll(baseShelves)
        if (!ytm.isNullOrEmpty()) out.addAll(ytm)
        if (!sc.isNullOrEmpty()) out.addAll(sc)
        return out
    }

    private fun styleFilterPills() {
        if (filterPills.isEmpty()) return
        val s = Theme.scheme
        val ev = AppTheme.isEverything()
        val gr = AppTheme.isGraphite()
        val sol = AppTheme.isSolid()
        val curMask = currentEffectiveMask()
        availMasks.forEachIndexed { idx, bit ->
            val pill = filterPills.getOrNull(idx) ?: return@forEachIndexed
            val on = (curMask and bit) != 0
            val rad = when {
                sol -> Shape.FULL
                gr -> 10f
                ev -> 8f
                else -> Shape.M
            }
            if (on) {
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
                pill.bgd = shape(bg, rad)
                pill.setTextColor(fg)
                pill.typeface = when {
                    ev -> Fonts.geistMono(context)
                    gr -> Fonts.geist(context, semiBold = true)
                    else -> Fonts.weight(700)
                }
                if (App.sdk < 21) pill.paint.isFakeBoldText = true
            } else {
                pill.bgd = shape(s.surfaceContainer, rad)
                pill.setTextColor(if (sol) s.onSurface else s.onSurfaceVariant)
                pill.typeface = when {
                    ev -> Fonts.geistMono(context)
                    gr -> Fonts.geist(context, semiBold = false)
                    else -> Fonts.weight(500)
                }
                if (App.sdk < 21) pill.paint.isFakeBoldText = false
            }
        }
    }

    private fun makeDiceTile(effMask: Int): DiceTile = DiceTile(context).also { d ->
        d.setOnClickListener {
            d.roll()
            val (queue, item) = SpeedDialData.pickRandom(activePool, Player.current?.videoId)
            if (queue.isNotEmpty()) {
                val chosen = queue.first()
                val radioTitle = when (effMask) {
                    SpeedDialData.MASK_LOCAL -> "スピードダイヤル (ローカル)"
                    SpeedDialData.MASK_SC -> "スピードダイヤル (SC)"
                    else -> "スピードダイヤル ラジオ"
                }
                Player.playRadio(chosen, chosen.playlistId, chosen.params, title = radioTitle, fallbackQueue = queue.drop(1))
            } else if (item != null) {
                main.open(item)
            }
        }
    }

    private fun buildFreeScrollStage(
        holder: LinearLayout,
        pool: List<Item>,
        effMask: Int,
        rows: Int,
        tilePx: Int,
        gridH: Int,
        pad: Int,
        gap: Int,
        forLandscape: Boolean,
    ) {
        val dice = makeDiceTile(effMask)
        val colCount = SpeedDialData.freeScrollColumnCount(pool.size, rows)
        val strip = context.hbox(Gravity.TOP)
        for (col in 0 until colCount) {
            val colBox = context.vbox()
            for (r in 0 until rows) {
                val slot = col * rows + r
                val cell: View = when {
                    slot < pool.size -> buildTile(context, pool[slot], tilePx)
                    slot == pool.size -> dice // Dice sits cleanly at the very end!
                    else -> View(context)
                }
                colBox.addView(cell, lp(tilePx, tilePx, b = if (r < rows - 1) gap else 0))
            }
            strip.addView(colBox, lp(tilePx, gridH, r = if (col < colCount - 1) gap else 0))
        }
        val hs = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            clipToPadding = false
            setPadding(pad, 0, pad, 0)
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            addView(strip, LayoutParams(WRAP, gridH))
        }
        holder.addView(hs, lp(MATCH, gridH))
        if (forLandscape) {
            landscapeDice = dice; landscapePager = null; landscapeDots = null; landscapePageW = 0
        } else {
            portraitDice = dice; portraitPager = null; portraitDots = null; portraitPageW = 0
        }
    }

    private fun buildFixedOrientationStage(
        holder: LinearLayout,
        pages: List<List<Item>>,
        effMask: Int,
        rows: Int,
        cols: Int,
        tilePx: Int,
        pageW: Int,
        gridH: Int,
        pad: Int,
        gap: Int,
        forLandscape: Boolean,
    ) {
        val stationaryDice = SpeedDialData.pagedHasStationaryDice(rows, cols)
        val singleDice = makeDiceTile(effMask)
        val totalPages = if (stationaryDice) pages.size else pages.size + 1
        var dotRef: DotStrip? = null
        val pager = SnapPager(
            context,
            pageW,
            totalPages,
            snapEnabled = true,
            onProgress = { pageF ->
                if (forLandscape == isLandscapeMode) {
                    currentPageIdx = pageF.roundToInt().coerceIn(0, (totalPages - 1).coerceAtLeast(0))
                }
                dotRef?.setProgress(pageF)
            },
            onActiveChange = { active -> if (stationaryDice) singleDice.setPaused(active) },
        )
        val strip = context.hbox(Gravity.TOP)
        val diceSlot = rows * cols - 1
        pages.forEach { pageItems ->
            val pageBox = context.vbox { setPadding(pad, 0, pad, 0) }
            for (r in 0 until rows) {
                val row = context.hbox(Gravity.CENTER_VERTICAL)
                for (c in 0 until cols) {
                    val slot = r * cols + c
                    val cell: View = when {
                        stationaryDice && slot == diceSlot -> View(context) // transparent window revealing underlying stationary DiceTile at rest
                        slot < pageItems.size -> buildTile(context, pageItems[slot], tilePx)
                        else -> View(context)
                    }
                    row.addView(cell, lp(tilePx, tilePx, r = if (c < cols - 1) gap else 0))
                }
                pageBox.addView(row, lp(WRAP, WRAP, b = if (r < rows - 1) gap else 0))
            }
            strip.addView(pageBox, lp(pageW, gridH))
        }
        if (!stationaryDice) {
            val dicePage = context.vbox { setPadding(pad, 0, pad, 0) }
            dicePage.addView(singleDice, lp(tilePx, tilePx))
            strip.addView(dicePage, lp(pageW, gridH))
        }
        pager.addView(strip, LayoutParams(WRAP, WRAP))

        if (stationaryDice) {
            val diceLeft = pad + (tilePx + gap) * (cols - 1)
            val diceTop = (tilePx + gap) * (rows - 1)
            // Z-order: DiceTile at child 0 (underneath), SnapPager at child 1 (on top) so song jackets glide OVER the Dice button!
            val stageFrame = StageFrame(context, singleDice, pager, diceLeft, diceTop, tilePx, pageW, totalPages)
            stageFrame.addView(singleDice, flp(tilePx, tilePx, Gravity.TOP or Gravity.LEFT, diceLeft, diceTop, 0, 0))
            stageFrame.addView(pager, flp(pageW, gridH))
            holder.addView(stageFrame, lp(pageW, gridH, gravity = Gravity.CENTER_HORIZONTAL))
        } else {
            holder.addView(pager, lp(pageW, gridH, gravity = Gravity.CENTER_HORIZONTAL))
        }
        if (totalPages > 1) {
            dotRef = DotStrip(context, totalPages).also {
                it.setProgress(currentPageIdx.coerceIn(0, totalPages - 1).toFloat())
                holder.addView(it, lp(MATCH, dp(22), t = dp(10)))
            }
        }
        if (currentPageIdx > 0 && currentPageIdx < totalPages) {
            val initX = currentPageIdx * pageW
            pager.post { pager.scrollTo(initX, 0) }
        }
        if (forLandscape) {
            landscapeDice = singleDice; landscapePager = pager; landscapeDots = dotRef; landscapePageW = pageW
        } else {
            portraitDice = singleDice; portraitPager = pager; portraitDots = dotRef; portraitPageW = pageW
        }
    }

    private fun rebuildStage(animate: Boolean) {
        val update = {
            portraitStageHolder.removeAllViews()
            landscapeStageHolder.removeAllViews()
            artistBgs.clear()
            portraitDots = null; landscapeDots = null
            portraitDice = null; landscapeDice = null
            portraitPager = null; landscapePager = null

            val effMask = currentEffectiveMask()
            val rows = Prefs.speedDialRows
            val paged = Prefs.speedDialPaged
            val square = Prefs.speedDialSquarePage
            val maxCollect = if (!paged) 23 else {
                val cols = SpeedDialData.pageCols(rows, square)
                (SpeedDialData.pagedItemsPerPage(rows, cols) * 4).coerceIn(12, 36)
            }
            val pool = SpeedDialData.collect(combinedShelves(), allHistory, localSongs, effMask, maxItems = maxCollect)
            activePool = pool
            if (pool.isNotEmpty()) Prefs.speedDialThumbs = pool.mapNotNull { it.thumb }.filter { it.isNotEmpty() }.distinct().take(8)

            val isFetching = ((effMask and SpeedDialData.MASK_SC) != 0 && loadingSc) ||
                ((effMask and SpeedDialData.MASK_YTM) != 0 && loadingYtm)

            if (pool.isEmpty()) {
                portraitStageHolder.addView(buildEmptyFilterState(effMask, isFetching), lp(MATCH, WRAP, l = dp(16), r = dp(16), b = dp(6)))
                landscapeStageHolder.addView(buildEmptyFilterState(effMask, isFetching), lp(MATCH, WRAP, l = dp(16), r = dp(16), b = dp(6)))
            } else {
                val pad = dp(16)
                val gap = dp(8)
                val dm = resources.displayMetrics
                val guideMaxDp = if (AppTheme.isSolid()) app.soniva.ui.HigLayout.WIDE_MAX_WIDTH_DP else 0
                val fm = SpeedDialData.computeFixedMetrics(
                    dmWidthPx = dm.widthPixels,
                    dmHeightPx = dm.heightPixels,
                    density = dm.density,
                    padPx = pad,
                    gapPx = gap,
                    landscapeTilePx = dp(92),
                    solidCenteredGuideMaxDp = guideMaxDp,
                    rows = rows,
                    paged = paged,
                    squarePage = square,
                )
                if (!paged) {
                    buildFreeScrollStage(
                        holder = portraitStageHolder,
                        pool = pool,
                        effMask = effMask,
                        rows = fm.rows,
                        tilePx = fm.portraitTilePx,
                        gridH = fm.portraitGridH,
                        pad = pad,
                        gap = gap,
                        forLandscape = false,
                    )
                    buildFreeScrollStage(
                        holder = landscapeStageHolder,
                        pool = pool,
                        effMask = effMask,
                        rows = fm.rows,
                        tilePx = fm.landscapeTilePx,
                        gridH = fm.landscapeGridH,
                        pad = pad,
                        gap = gap,
                        forLandscape = true,
                    )
                } else {
                    val pages = SpeedDialData.pagesForGrid(pool, fm.rows, fm.cols, maxPages = 4)
                    val totalPages = if (SpeedDialData.pagedHasStationaryDice(fm.rows, fm.cols)) pages.size else pages.size + 1
                    if (currentPageIdx >= totalPages) currentPageIdx = 0
                    buildFixedOrientationStage(
                        holder = portraitStageHolder,
                        pages = pages,
                        effMask = effMask,
                        rows = fm.rows,
                        cols = fm.cols,
                        tilePx = fm.portraitTilePx,
                        pageW = fm.portraitPageW,
                        gridH = fm.portraitGridH,
                        pad = pad,
                        gap = gap,
                        forLandscape = false,
                    )
                    buildFixedOrientationStage(
                        holder = landscapeStageHolder,
                        pages = pages,
                        effMask = effMask,
                        rows = fm.rows,
                        cols = fm.cols,
                        tilePx = fm.landscapeTilePx,
                        pageW = fm.landscapePageW,
                        gridH = fm.landscapeGridH,
                        pad = pad,
                        gap = gap,
                        forLandscape = true,
                    )
                }
            }
            applyOrientationVisibility(syncScroll = false)
        }
        if (animate) {
            stageBox.transitionContent(update)
            stageInner.alpha = 0f
            stageInner.springs.alpha.snapTo(0f)
            stageInner.springs.alpha.animateTo(1f, Motion.effectsFast)
        } else {
            update()
        }
    }

    private fun buildEmptyFilterState(effMask: Int, isFetching: Boolean): View {
        val s = Theme.scheme
        if (isFetching) {
            return context.vbox(Gravity.CENTER) {
                bgd = shape(s.surfaceContainer, Shape.L)
                setPadding(dp(20), dp(22), dp(20), dp(22))
                addView(Rows.loading(context))
            }
        }
        return context.vbox(Gravity.CENTER_HORIZONTAL) {
            bgd = shape(s.surfaceContainerHigh, Shape.L)
            setPadding(dp(20), dp(20), dp(20), dp(20))
            when (effMask) {
                0 -> {
                    addView(context.text("表示するソースを上のボタンから選択してください", Type.BodyMedium, s.onSurfaceVariant) { gravity = Gravity.CENTER })
                }
                SpeedDialData.MASK_LOCAL -> {
                    val hasPerm = LocalMusic.hasPermission(context)
                    val msg = if (!hasPerm) "音声ファイルへのアクセスを許可するか、ファイルを追加するとスピードダイヤルに表示されます"
                    else "端末内にローカルの曲がありません"
                    addView(context.text(msg, Type.BodyMedium, s.onSurfaceVariant) { gravity = Gravity.CENTER })
                    val btnRow = context.hbox(Gravity.CENTER) {
                        if (!hasPerm) {
                            addView(M3Button(context, "アクセスを許可", BtnStyle.FILLED, BtnSize.XS, Ic.FOLDER).apply {
                                setOnClickListener {
                                    main.requestLocalMusicPermission { ok ->
                                        if (ok) {
                                            main.notifyLocalMusicChanged()
                                            App.bg({ LocalMusic.scanDeviceSongs(context) }) { r ->
                                                r.onSuccess { updateLocalSongs(it) }
                                            }
                                        }
                                    }
                                }
                            }, lp(WRAP, dp(34), r = dp(8)))
                        }
                        addView(M3Button(context, "ファイルを追加", if (hasPerm) BtnStyle.FILLED else BtnStyle.TONAL, BtnSize.XS, Ic.ADD).apply {
                            setOnClickListener {
                                main.pickLocalAudioFile {
                                    App.bg({ LocalMusic.scanDeviceSongs(context) }) { r ->
                                        r.onSuccess { updateLocalSongs(it) }
                                    }
                                }
                            }
                        }, lp(WRAP, dp(34)))
                    }
                    addView(btnRow, lp(WRAP, WRAP, t = dp(12)))
                }
                SpeedDialData.MASK_SC -> {
                    addView(context.text("SoundCloud の再生履歴・おすすめがまだありません", Type.BodyMedium, s.onSurfaceVariant) { gravity = Gravity.CENTER })
                }
                else -> {
                    addView(context.text("表示できる項目がまだありません", Type.BodyMedium, s.onSurfaceVariant) { gravity = Gravity.CENTER })
                }
            }
        }
    }

    private fun buildTile(ctx: Context, item: Item, tilePx: Int): View {
        val s = Theme.scheme
        val isArtist = item is Artist
        val tile = FrameLayout(ctx).apply {
            bgd = shape(
                if (isArtist) ColorMath.blend(s.surfaceContainerLowest, Color.BLACK, 0.45f) else s.surfaceContainerHigh,
                Shape.M
            )
        }
        if (isArtist) artistBgs.add(tile)

        val art = ArtView(ctx).apply {
            if (isArtist) {
                circle = true
                placeholderIcon = Ic.ARTIST
            } else {
                radiusDp = Shape.M
                placeholderIcon = when (item) { is Album -> Ic.ALBUM; is Song -> Ic.NOTE; else -> Ic.QUEUE }
            }
        }
        val inset = if (isArtist) dp(4) else 0
        tile.addView(art, flp(MATCH, MATCH, Gravity.CENTER, inset, inset, inset, inset))
        art.load(item.thumb, tilePx.coerceAtLeast(dp(120)))

        // Bottom dark scrim rounded on bottom corners (no clipPath needed, API 14+)
        val rad = dpf(Shape.M)
        val scrim = View(ctx).apply {
            bgd = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(0x00000000, 0xD2000000.toInt())).apply {
                cornerRadii = floatArrayOf(0f, 0f, 0f, 0f, rad, rad, rad, rad)
            }
        }
        tile.addView(scrim, flp(MATCH, (tilePx * 0.52f).roundToInt(), Gravity.BOTTOM))

        val labelRow = ctx.hbox(Gravity.CENTER_VERTICAL) {
            setPadding(dp(8), 0, dp(if (isArtist) 6 else 8), dp(7))
            addView(ctx.text(item.title, Type.TitleSmall, Color.WHITE, 1) {
                typeface = Fonts.weight(700)
                if (App.sdk < 21) paint.isFakeBoldText = true
                setShadowLayer(dpf(2f), 0f, dpf(1f), 0x80000000.toInt())
            }, lp(0, WRAP, 1f))
            if (isArtist) {
                addView(View(ctx).apply { bgd = IconDrawable(Ic.CHEVRON_RIGHT, Color.WHITE) }, lp(dp(16), dp(16), l = dp(2)))
            }
        }
        tile.addView(labelRow, flp(MATCH, WRAP, Gravity.BOTTOM))

        tile.setOnClickListener { main.open(item) }
        tile.setOnLongClickListener { main.more(item); true }
        Press.attach(tile, 0.95f)
        return tile
    }

    fun refreshTheme() {
        val s = Theme.scheme
        val nonMatHead = AppTheme.isSolid() || AppTheme.isGraphite() || AppTheme.isEverything()
        titleView.setTextColor(if (nonMatHead) s.onSurface else s.primary)
        titleView.typeface = if (AppTheme.isGraphite() || AppTheme.isEverything()) Fonts.geist(context, semiBold = true) else Fonts.weight(700)
        styleFilterPills()
        val artistBg = ColorMath.blend(s.surfaceContainerLowest, Color.BLACK, 0.45f)
        artistBgs.forEach { it.bgd = shape(artistBg, Shape.M) }
        portraitDice?.invalidate()
        landscapeDice?.invalidate()
        portraitDots?.invalidate()
        landscapeDots?.invalidate()
    }

    /**
     * Viewport hosting [DiceTile] UNDERNEATH [SnapPager] so swiped song jackets pass ABOVE the stationary random button,
     * while routing taps at the resting bottom-right window to [DiceTile] and handing horizontal drags seamlessly to [SnapPager].
     */
    @SuppressLint("ViewConstructor")
    private class StageFrame(
        ctx: Context,
        private val dice: DiceTile,
        private val pager: SnapPager,
        private val diceLeft: Int,
        private val diceTop: Int,
        private val tilePx: Int,
        private val pageW: Int,
        private val pageCount: Int,
    ) : FrameLayout(ctx) {
        private var routingToDice = false
        private var routedToPager = false
        private var downX = 0f
        private var downY = 0f
        private var downTime = 0L

        private fun dispatchToDice(ev: MotionEvent, actionOverride: Int = ev.action): Boolean {
            val copy = MotionEvent.obtain(ev)
            copy.action = actionOverride
            copy.offsetLocation(-dice.left.toFloat(), -dice.top.toFloat())
            val res = dice.dispatchTouchEvent(copy)
            copy.recycle()
            return res
        }

        override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    routedToPager = false
                    downX = ev.x; downY = ev.y; downTime = ev.downTime
                    if (SpeedDialData.shouldRouteTouchToDice(ev.x, ev.y, diceLeft, diceTop, tilePx, pager.scrollX, pageW, pageCount)) {
                        routingToDice = true
                        dispatchToDice(ev)
                        return true
                    }
                    routingToDice = false
                }
                MotionEvent.ACTION_MOVE -> {
                    if (routingToDice) {
                        val dx = abs(ev.x - downX); val dy = abs(ev.y - downY)
                        if (dx > dp(8) && dx > dy) {
                            dispatchToDice(ev, MotionEvent.ACTION_CANCEL)
                            routingToDice = false
                            routedToPager = true
                            parent?.requestDisallowInterceptTouchEvent(true)
                            val synthDown = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, downX, downY, 0)
                            pager.dispatchTouchEvent(synthDown)
                            synthDown.recycle()
                            return pager.dispatchTouchEvent(ev)
                        }
                        dispatchToDice(ev)
                        return true
                    }
                    if (routedToPager) return pager.dispatchTouchEvent(ev)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (routingToDice) {
                        routingToDice = false
                        dispatchToDice(ev)
                        return true
                    }
                    if (routedToPager) {
                        routedToPager = false
                        return pager.dispatchTouchEvent(ev)
                    }
                }
                else -> {
                    if (routingToDice) {
                        dispatchToDice(ev)
                        return true
                    }
                    if (routedToPager) return pager.dispatchTouchEvent(ev)
                }
            }
            return super.dispatchTouchEvent(ev)
        }
    }

    private class DiceTile(ctx: Context) : View(ctx) {
        private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val pipPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val dimPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val rect = RectF()
        private var spinDeg = 0f
        private var pauseP = 0f
        private var pausedTarget = false
        private val spinSpring = Spring(0f, Motion.spatialDefault) { v -> spinDeg = v; invalidate() }
        // Mirrors PlayerView's jacket pauseSpring (Motion.spatialDefault shrink + subtle dim veil)
        private val pauseSpring = Spring(0f, Motion.spatialDefault) { v -> pauseP = v.coerceIn(0f, 1f); invalidate() }

        init {
            isClickable = true
            contentDescription = "ランダム再生"
            Press.attach(this, 0.92f)
        }

        fun setPaused(paused: Boolean) {
            if (pausedTarget == paused) return
            pausedTarget = paused
            pauseSpring.animateTo(if (paused) 1f else 0f, Motion.spatialDefault)
        }

        fun roll() {
            spinSpring.snapTo(-28f)
            spinSpring.animateTo(0f, Motion.spatialDefault)
        }

        override fun onDraw(c: Canvas) {
            val w = width.toFloat(); val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            val s = Theme.scheme
            val p = pauseP
            val sc = SpeedDialData.dicePauseScale(p)
            val corner = dpf(Shape.M + (Shape.L - Shape.M) * 0.5f * p)
            rect.set(0f, 0f, w, h)

            c.save()
            if (sc < 0.999f) c.scale(sc, sc, w * 0.5f, h * 0.5f)

            val gr = Theme.graphiteAppP.coerceIn(0f, 1f)
            val matBg = ColorMath.blend(s.surfaceContainerHighest, s.primaryContainer, 0.50f)
            val activeBg = ColorMath.blend(matBg, s.surfaceContainerHigh, gr)
            bgPaint.color = ColorMath.blend(activeBg, s.surfaceContainer, 0.32f * p)
            c.drawRoundRect(rect, corner, corner, bgPaint)

            val activePip = if (s.dark) s.primary else s.onPrimaryContainer
            pipPaint.color = ColorMath.blend(activePip, ColorMath.withAlpha(s.onSurfaceVariant, 0.72f), 0.38f * p)
            val r = w * 0.078f
            val lo = 0.28f; val mid = 0.50f; val hi = 0.72f
            c.save()
            if (abs(spinDeg) > 0.1f) c.rotate(spinDeg, w / 2f, h / 2f)
            c.drawCircle(w * lo, h * lo, r, pipPaint)
            c.drawCircle(w * hi, h * lo, r, pipPaint)
            c.drawCircle(w * mid, h * mid, r, pipPaint)
            c.drawCircle(w * lo, h * hi, r, pipPaint)
            c.drawCircle(w * hi, h * hi, r, pipPaint)
            c.restore()

            if (p > 0.005f) {
                dimPaint.color = ColorMath.withAlpha(Color.BLACK, (if (s.dark) 0.22f else 0.10f) * p)
                c.drawRoundRect(rect, corner, corner, dimPaint)
            }
            c.restore()
        }
    }

    @SuppressLint("ViewConstructor")
    private class SnapPager(
        ctx: Context,
        private val pageW: Int,
        private val pageCount: Int,
        private val snapEnabled: Boolean = true,
        private val onProgress: (Float) -> Unit,
        private val onActiveChange: (Boolean) -> Unit = {},
    ) : HorizontalScrollView(ctx) {
        private var downX = 0f
        private var downY = 0f
        private var startPage = 0
        private var didFling = false
        private var pointerDown = false
        private var gripping = false
        private var scrolling = false
        private var reportedActive = false
        private var lastCheckedScrollX = -1

        private val gripHoldCheck = Runnable {
            if (pointerDown && !gripping) {
                gripping = true
                reportActive()
            }
        }

        private val scrollIdleCheck = object : Runnable {
            override fun run() {
                if (!scrolling) return
                val curX = scrollX
                val midSnap = snapEnabled && SpeedDialData.isMidPageSnap(curX, pageW, pageCount)
                if (midSnap && curX != lastCheckedScrollX) {
                    lastCheckedScrollX = curX
                    postDelayed(this, 48L)
                    return
                }
                scrolling = false
                lastCheckedScrollX = -1
                reportActive()
            }
        }

        init {
            isHorizontalScrollBarEnabled = false
            overScrollMode = OVER_SCROLL_NEVER
        }

        private fun reportActive() {
            val now = SpeedDialData.diceShouldPause(gripping, scrolling)
            if (now != reportedActive) {
                reportedActive = now
                onActiveChange(now)
            }
        }

        private fun scheduleScrollIdle(delayMs: Long) {
            removeCallbacks(scrollIdleCheck)
            postDelayed(scrollIdleCheck, delayMs)
        }

        override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    pointerDown = true
                    downX = ev.x; downY = ev.y
                    removeCallbacks(gripHoldCheck)
                    if (scrolling || (snapEnabled && SpeedDialData.isMidPageSnap(scrollX, pageW, pageCount))) {
                        gripping = true
                        reportActive()
                    } else {
                        postDelayed(gripHoldCheck, 75L)
                    }
                }
                MotionEvent.ACTION_MOVE -> {
                    if (pointerDown && !gripping) {
                        val dx = abs(ev.x - downX); val dy = abs(ev.y - downY)
                        if (dx > dp(4) && dx >= dy * 0.8f) {
                            removeCallbacks(gripHoldCheck)
                            gripping = true
                            reportActive()
                        } else if (dy > dp(10) && dy > dx) {
                            removeCallbacks(gripHoldCheck)
                        }
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    pointerDown = false
                    removeCallbacks(gripHoldCheck)
                }
            }
            val handled = super.dispatchTouchEvent(ev)
            if (ev.actionMasked == MotionEvent.ACTION_UP || ev.actionMasked == MotionEvent.ACTION_CANCEL) {
                gripping = false
                if (snapEnabled && SpeedDialData.isMidPageSnap(scrollX, pageW, pageCount)) {
                    scrolling = true
                    scheduleScrollIdle(64L)
                }
                reportActive()
            }
            return handled
        }

        override fun onDetachedFromWindow() {
            pointerDown = false
            gripping = false
            scrolling = false
            removeCallbacks(gripHoldCheck)
            removeCallbacks(scrollIdleCheck)
            reportActive()
            super.onDetachedFromWindow()
        }

        override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
            if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
                downX = ev.x; downY = ev.y; didFling = false
                startPage = if (pageW > 0) ((scrollX + pageW / 2) / pageW).coerceIn(0, (pageCount - 1).coerceAtLeast(0)) else 0
            } else if (ev.actionMasked == MotionEvent.ACTION_MOVE) {
                val dx = abs(ev.x - downX); val dy = abs(ev.y - downY)
                if (dx > dp(8) && dx > dy) parent?.requestDisallowInterceptTouchEvent(true)
            }
            return super.onInterceptTouchEvent(ev)
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(ev: MotionEvent): Boolean {
            val handled = super.onTouchEvent(ev)
            if (ev.actionMasked == MotionEvent.ACTION_UP || ev.actionMasked == MotionEvent.ACTION_CANCEL) {
                if (snapEnabled && !didFling && pageW > 0 && pageCount > 1) {
                    val target = ((scrollX + pageW / 2) / pageW).coerceIn(0, pageCount - 1)
                    smoothScrollTo(target * pageW, 0)
                }
            }
            return handled
        }

        override fun fling(velocityX: Int) {
            if (!snapEnabled) { super.fling(velocityX); return }
            if (pageW <= 0 || pageCount <= 1) return
            didFling = true
            val dir = when { velocityX > 250 -> 1; velocityX < -250 -> -1; else -> 0 }
            val base = ((scrollX + pageW / 2) / pageW).coerceIn(0, pageCount - 1)
            val target = (if (dir != 0) startPage + dir else base).coerceIn(0, pageCount - 1)
            smoothScrollTo(target * pageW, 0)
        }

        override fun onScrollChanged(l: Int, t: Int, oldl: Int, oldt: Int) {
            super.onScrollChanged(l, t, oldl, oldt)
            if (pageW > 0) onProgress(l.toFloat() / pageW.toFloat())
            if (l != oldl) {
                scrolling = true
                lastCheckedScrollX = -1
                reportActive()
                val landed = !pointerDown && snapEnabled && !SpeedDialData.isMidPageSnap(l, pageW, pageCount)
                scheduleScrollIdle(if (landed) 32L else 72L)
            }
        }
    }

    @SuppressLint("ViewConstructor")
    private class DotStrip(ctx: Context, private val count: Int) : View(ctx) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private var prog = 0f

        fun setProgress(p: Float) {
            val clamped = p.coerceIn(0f, (count - 1).coerceAtLeast(0).toFloat())
            if (abs(clamped - prog) > 0.005f) { prog = clamped; invalidate() }
        }

        override fun onDraw(c: Canvas) {
            if (count <= 1) return
            val s = Theme.scheme
            val r = dpf(3.5f)
            val step = dpf(14f)
            val totalW = (count - 1) * step
            val startX = (width - totalW) / 2f
            val cy = height / 2f
            val active = s.primary
            val inactive = ColorMath.withAlpha(s.onSurfaceVariant, 0.35f)
            for (i in 0 until count) {
                val focus = (1f - abs(prog - i)).coerceIn(0f, 1f)
                paint.color = ColorMath.blend(inactive, active, focus)
                c.drawCircle(startX + i * step, cy, r * (1f + 0.14f * focus), paint)
            }
        }
    }
}

// ======================================================================= SEARCH

class SearchScreen(main: MainActivity) : ScrollScreen(main) {
    private lateinit var field: EditText
    private lateinit var body: LinearLayout
    private var searchBar: View? = null
    private var serviceSwitch: ConnectedGroup? = null
    private var cachedMoods: List<Category>? = null
    private var cachedScTrending: List<Song>? = null
    private var query = ""
    private var filter = 0
    private var cont: String? = null
    private var loadingMore = false
    private var serviceDirty = false
    private var searchGen = 0
    private val filters = listOf(
        "すべて" to null,
        "曲" to "EgWKAQIIAWoKEAkQBRAKEAMQBA==",
        "動画" to "EgWKAQIQAWoKEAkQChAFEAMQBA==",
        "アルバム" to "EgWKAQIYAWoKEAkQChAFEAMQBA==",
        "アーティスト" to "EgWKAQIgAWoKEAkQChAFEAMQBA==",
        "プレイリスト" to "EgeKAQQoAEABagoQAxAEEAoQCRAF",
        "SoundCloud" to "__sc__"
    )
    private val suggest = Runnable { fetchSuggestions() }

    private fun activeFilters(): List<Pair<String, String?>> =
        if (Prefs.serviceMode == ServicePolicy.MODE_MIX) filters else filters.filter { it.second != "__sc__" }

    override fun build(): View {
        val s = Theme.scheme
        val f = scaffold("検索", false)
        column.addView(headerSpace())
        val searchTitleAnchor = ctx.text("検索", Type.HeadlineLargeE, s.onSurface)
        val searchHeader = ctx.hbox(Gravity.CENTER_VERTICAL) {
            setPadding(dp(20), dp(8), dp(20), dp(12))
            addView(searchTitleAnchor, lp(0, WRAP, 1f))
        }
        column.addView(searchHeader)
        attachMorphTitle(searchTitleAnchor, Type.HeadlineLargeE)
        val pullBody = ctx.vbox()
        // M3 search bar (full-rounded, 56dp)
        val bar = ctx.hbox {
            bgd = searchBarBg()
            setPadding(dp(16), 0, dp(4), 0)
            addView(View(ctx).themeBind { sch -> bgd = IconDrawable(Ic.SEARCH, sch.onSurface) }, lp(dp(24), dp(24), r = dp(12)))
            field = EditText(ctx).apply {
                hint = "曲、アーティスト、ポッドキャスト"
                type(Type.BodyLarge, s.onSurface); setHintTextColor(s.onSurfaceVariant)
                bgd = null; setSingleLine(); imeOptions = EditorInfo.IME_ACTION_SEARCH
                setPadding(0, 0, 0, 0)
            }.themeBind { sch -> setTextColor(sch.onSurface); setHintTextColor(sch.onSurfaceVariant) }
            addView(field, lp(0, dp(56), 1f))
            addView(IconBtn(ctx, Ic.CLOSE, IconStyle.STANDARD, 48).apply { setOnClickListener { field.setText(""); showLanding() } })
        }
        searchBar = bar
        pullBody.addView(bar, lp(MATCH, dp(56), l = dp(16), r = dp(16), b = dp(8)))
        if (Prefs.serviceMode == ServicePolicy.MODE_SWITCH) {
            val tabs = modeSwitchTabs()
            val sw = ConnectedGroup(ctx, tabs, Prefs.activeService.coerceIn(0, tabs.lastIndex)) { i ->
                main.setActiveService(i)
            }
            serviceSwitch = sw
            pullBody.addView(sw, lp(MATCH, WRAP, l = dp(16), t = dp(2), r = dp(16), b = dp(8)))
        }
        syncSearchHint()
        body = ctx.vbox()
        pullBody.addView(body)
        column.addView(pullBody)
        field.setOnEditorActionListener { _, id, ev ->
            if (id == EditorInfo.IME_ACTION_SEARCH || ev?.keyCode == KeyEvent.KEYCODE_ENTER) { submit(field.text.toString()); true } else false
        }
        field.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(e: Editable?) {
                App.main.removeCallbacks(suggest)
                if (field.hasFocus() && !e.isNullOrBlank()) App.main.postDelayed(suggest, 280)
            }
        })
        scroll.onNearEnd = { loadMore() }
        attachPullRefresh(f, searchHeader, pullBody) {
            if (query.isNotEmpty()) runSearch(fromPull = true)
            else {
                cachedMoods = null
                cachedScTrending = null
                showLanding(fromPull = true)
            }
        }
        showLanding()
        return f
    }

    private fun hideKeyboard() {
        (ctx.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(field.windowToken, 0)
        field.clearFocus()
    }

    private fun history(): MutableList<String> = try {
        val a = org.json.JSONArray(Prefs.searchHistory); (0 until a.length()).map { a.getString(it) }.toMutableList()
    } catch (_: Throwable) { mutableListOf() }

    private fun syncSearchHint() {
        if (!::field.isInitialized) return
        field.hint = if (ServicePolicy.effectiveBrowseService() == ServicePolicy.SVC_LOCAL) {
            "端末内の曲、アーティスト、アルバム"
        } else {
            "曲、アーティスト、ポッドキャスト"
        }
    }

    fun reloadLocalIfActive() {
        if (!::body.isInitialized) return
        if (ServicePolicy.effectiveBrowseService() == ServicePolicy.SVC_LOCAL) {
            if (query.isNotEmpty()) runSearch() else showLanding()
        }
    }

    private fun showLanding(fromPull: Boolean = false) {
        query = ""
        cont = null
        val gen = ++searchGen
        val svc = ServicePolicy.effectiveBrowseService()
        syncSearchHint()
        body.removeAllViews()
        val hist = history()
        if (hist.isNotEmpty()) {
            body.addView(Rows.shelfTitle(ctx, "最近の検索", null, { Prefs.searchHistory = "[]"; showLanding() }, moreLabel = "消去"))
            hist.take(8).forEach { q -> body.addView(simpleRow(Ic.HISTORY, q) { field.setText(q); submit(q) }) }
        }
        if (svc == ServicePolicy.SVC_LOCAL) {
            body.addView(Rows.shelfTitle(ctx, "端末内の音楽", "オフラインで再生・検索", null))
            val box = ctx.vbox()
            body.addView(box)
            val hasPerm = LocalMusic.hasPermission(ctx)
            if (!fromPull) box.addView(Rows.loading(ctx))
            App.bg({ LocalMusic.scanDeviceSongs(ctx) }) { r ->
                if (fromPull) pullRefresh?.finishRefreshing()
                if (gen != searchGen) return@bg
                box.removeAllViews()
                val songs = r.getOrNull().orEmpty()
                if (!hasPerm) {
                    box.addView(Rows.empty(
                        ctx,
                        Ic.FOLDER,
                        "端末内の音楽を読み込む",
                        "アクセスを許可すると端末内の楽曲を検索・再生できます。",
                        "アクセスを許可"
                    ) {
                        main.requestLocalMusicPermission { ok ->
                            if (ok) main.notifyLocalMusicChanged()
                            showLanding()
                        }
                    })
                } else if (songs.isEmpty()) {
                    box.addView(Rows.empty(
                        ctx,
                        Ic.FOLDER,
                        "ローカルの音楽が見つかりません",
                        "音声ファイルを追加するとここに表示されます。",
                        "ファイルを追加"
                    ) {
                        main.pickLocalAudioFile { showLanding() }
                    })
                }
                songs.forEachIndexed { idx, sg -> box.addView(Rows.song(ctx, sg, main, songs, idx)) }
            }
            return
        }
        if (svc == ServicePolicy.SVC_SC) {
            body.addView(Rows.shelfTitle(ctx, "SoundCloud トレンド", "いま人気のトラック", null))
            val box = ctx.vbox()
            body.addView(box)
            val cached = cachedScTrending
            if (cached != null) {
                cached.forEachIndexed { idx, sg -> box.addView(Rows.song(ctx, sg, main, cached, idx)) }
                if (fromPull) pullRefresh?.finishRefreshing()
                return
            }
            if (!fromPull) box.addView(Rows.loading(ctx))
            App.bg({ SoundCloud.trendingTracks(limit = 20) }) { r ->
                if (fromPull) pullRefresh?.finishRefreshing()
                if (gen != searchGen) return@bg
                box.removeAllViews()
                r.onSuccess { list ->
                    cachedScTrending = list
                    if (list.isEmpty()) box.addView(Rows.empty(ctx, Ic.CLOUD, "トレンドを取得できませんでした", "キーワードを入力して検索できます"))
                    list.forEachIndexed { idx, sg -> box.addView(Rows.song(ctx, sg, main, list, idx)) }
                }
                r.onFailure { box.addView(Rows.error(ctx, it.message ?: "") { showLanding() }) }
            }
            return
        }
        body.addView(Rows.shelfTitle(ctx, "すべてを見る", "ジャンルと気分", null))
        val grid = ctx.vbox { setPadding(dp(12), 0, dp(12), 0) }
        body.addView(grid)
        val cached = cachedMoods
        if (cached != null) {
            renderMoodGrid(grid, cached)
            if (fromPull) pullRefresh?.finishRefreshing()
            return
        }
        if (!fromPull) grid.addView(Rows.loading(ctx))
        App.bg({ YTM.moods() }) { r ->
            if (fromPull) pullRefresh?.finishRefreshing()
            if (gen != searchGen) return@bg
            grid.removeAllViews()
            r.onSuccess { shelves ->
                val cats = shelves.flatMap { it.items }.filterIsInstance<Category>().take(40)
                cachedMoods = cats
                renderMoodGrid(grid, cats)
            }
            r.onFailure { grid.addView(Rows.error(ctx, it.message ?: "") { showLanding() }) }
        }
    }

    private fun renderMoodGrid(grid: LinearLayout, cats: List<Category>) {
        grid.removeAllViews()
        val sol = AppTheme.isSolid()
        val traits = if (sol) app.soniva.ui.HigLayout.traitsOf(ctx, main.root) else null
        val land = main.isLandscape
        val cols = when {
            sol && traits!!.availWidthDp >= 840 -> 4
            sol && traits!!.isRegularWidth -> 3
            sol -> 2
            land -> 4
            else -> 2
        }
        val gutterHalf = if (sol) dp(traits!!.gridGutterDp / 2) else dp(4)
        val outerPad = if (sol) (dp(traits!!.marginDp) - gutterHalf).coerceAtLeast(0) else dp(12)
        grid.setPadding(outerPad, 0, outerPad, 0)
        val tileH = dp(if (sol) (if (traits!!.isRegularHeight) 98 else 82) else (if (land) 82 else 100))
        val rowGap = if (sol) dp(traits!!.gridGutterDp) else dp(8)
        cats.chunked(cols).forEach { chunk ->
            val row = ctx.hbox()
            chunk.forEach { c -> row.addView(Rows.category(ctx, c, main), lp(0, tileH, 1f, l = gutterHalf, r = gutterHalf)) }
            repeat(cols - chunk.size) { row.addView(View(ctx), lp(0, 1, 1f, l = gutterHalf, r = gutterHalf)) }
            grid.addView(row, lp(b = rowGap))
        }
    }

    private fun applySearchMargins() {
        if (!::body.isInitialized) return
        val sol = AppTheme.isSolid()
        val traits = if (sol) app.soniva.ui.HigLayout.traitsOf(ctx, main.root) else null
        val land = main.isLandscape
        val rawW = main.root.width.takeIf { it > 0 } ?: main.resources.displayMetrics.widthPixels
        val availW = (rawW - Insets.left - Insets.right).coerceAtLeast(dp(240))
        val side = if (sol) app.soniva.ui.HigLayout.centeredGuideInsetPx(availW, Theme.density, app.soniva.ui.HigLayout.WIDE_MAX_WIDTH_DP)
        else if (land) ((availW - dp(760)) / 2).coerceAtLeast(0) else 0
        val mPx = if (sol) dp(traits!!.marginDp) else dp(16)
        body.setPadding(side, 0, side, 0)
        searchBar?.let { sb ->
            val l = sb.layoutParams as LinearLayout.LayoutParams
            l.leftMargin = side + mPx
            l.rightMargin = side + mPx
            sb.layoutParams = l
        }
        serviceSwitch?.let { sw ->
            val l = sw.layoutParams as LinearLayout.LayoutParams
            l.leftMargin = side + mPx
            l.rightMargin = side + mPx
            sw.layoutParams = l
        }
    }

    private fun simpleRow(icon: String, label: String, onClick: () -> Unit): View {
        val s = Theme.scheme
        val sol = AppTheme.isSolid()
        val mDp = if (sol) app.soniva.ui.HigLayout.traitsOf(ctx).marginDp else 20
        val row = ctx.hbox {
            minimumHeight = dp(48)
            setPadding(dp(mDp), dp(12), dp(mDp), dp(12))
            addView(View(ctx).apply { bgd = IconDrawable(icon, s.onSurfaceVariant) }, lp(dp(22), dp(22), r = dp(if (sol) 14 else 20)))
            addView(ctx.text(label, Type.BodyLarge, s.onSurface, if (sol && app.soniva.ui.HigLayout.traitsOf(ctx).isLargeDynamicType) 2 else 1), lp(0, WRAP, 1f))
            if (sol) {
                addView(View(ctx).apply { bgd = IconDrawable(Ic.CHEVRON_RIGHT, ColorMath.withAlpha(s.onSurfaceVariant, 0.45f)) }, lp(dp(18), dp(18)))
            }
            setOnClickListener { onClick() }
            Press.attach(this, 0.98f)
        }
        if (!sol) return row
        return ctx.vbox {
            addView(row, lp(MATCH, WRAP))
            addView(View(ctx).apply { setBackgroundColor(ColorMath.withAlpha(s.outlineVariant, 0.42f)) }, lp(MATCH, maxOf(1, dp(0.55f)), l = dp(mDp + 36), r = dp(mDp)))
        }
    }

    private fun fetchSuggestions() {
        val svc = ServicePolicy.effectiveBrowseService()
        if (svc == ServicePolicy.SVC_SC) return
        val q = field.text.toString()
        if (svc == ServicePolicy.SVC_LOCAL) {
            val ql = q.trim().lowercase()
            if (ql.isEmpty()) return
            App.bg({
                val songs = LocalMusic.scanDeviceSongs(ctx)
                val cands = LinkedHashSet<String>()
                songs.forEach { sg ->
                    if (sg.title.lowercase().contains(ql)) cands.add(sg.title)
                    if (sg.artistText.isNotEmpty() && sg.artistText.lowercase().contains(ql)) cands.add(sg.artistText)
                }
                cands.take(8)
            }) { r ->
                r.onSuccess { list ->
                    if (field.text.toString() != q || !field.hasFocus()) return@onSuccess
                    body.removeAllViews()
                    list.forEach { sg -> body.addView(simpleRow(Ic.SEARCH, sg) { field.setText(sg); submit(sg) }) }
                }
            }
            return
        }
        App.bg({ YTM.suggestions(q) }) { r ->
            r.onSuccess { list ->
                if (field.text.toString() != q || !field.hasFocus()) return@onSuccess
                body.removeAllViews()
                list.forEach { sg -> body.addView(simpleRow(Ic.SEARCH, sg) { field.setText(sg); submit(sg) }) }
            }
        }
    }

    fun searchFor(q: String) {
        if (q.isBlank()) return
        if (::field.isInitialized) field.setText(q.trim())
        submit(q)
    }

    private fun submit(q: String) {
        if (q.isBlank()) return
        query = q.trim()
        hideKeyboard()
        val h = history(); h.remove(query); h.add(0, query)
        Prefs.searchHistory = org.json.JSONArray(h.take(20)).toString()
        runSearch()
    }

    private fun runSearch(fromPull: Boolean = false) {
        body.removeAllViews()
        val svc = ServicePolicy.effectiveBrowseService()
        syncSearchHint()
        val gen = ++searchGen
        val q = query
        if (svc == ServicePolicy.SVC_LOCAL) {
            val results = ctx.vbox()
            body.addView(results)
            if (!fromPull) results.addView(Rows.loading(ctx))
            App.bg({
                val ql = q.lowercase()
                LocalMusic.scanDeviceSongs(ctx).filter { sg ->
                    sg.title.lowercase().contains(ql) ||
                        sg.artistText.lowercase().contains(ql) ||
                        sg.album?.name?.lowercase()?.contains(ql) == true
                }
            }) { r ->
                if (fromPull) pullRefresh?.finishRefreshing()
                if (gen != searchGen) return@bg
                results.removeAllViews()
                cont = null
                r.onSuccess { list ->
                    if (list.isEmpty()) {
                        results.addView(Rows.empty(ctx, Ic.FOLDER, "見つかりませんでした", "端末内のローカル曲から一致する項目がありません"))
                        return@onSuccess
                    }
                    list.forEachIndexed { idx, sg -> results.addView(Rows.song(ctx, sg, main, list, idx)) }
                }
                r.onFailure { results.addView(Rows.error(ctx, it.message ?: "") { runSearch() }) }
            }
            return
        }
        if (svc == ServicePolicy.SVC_SC) {
            val results = ctx.vbox()
            body.addView(results)
            if (!fromPull) results.addView(Rows.loading(ctx))
            App.bg({ SoundCloud.searchTracks(q, 25) }) { r ->
                if (fromPull) pullRefresh?.finishRefreshing()
                if (gen != searchGen) return@bg
                results.removeAllViews()
                cont = null
                r.onSuccess { list ->
                    if (list.isEmpty()) { results.addView(Rows.empty(ctx, Ic.CLOUD, "見つかりませんでした", "別のキーワードをお試しください")); return@onSuccess }
                    list.forEachIndexed { idx, sg -> results.addView(Rows.song(ctx, sg, main, list, idx)) }
                }
                r.onFailure { results.addView(Rows.error(ctx, it.message ?: "") { runSearch() }) }
            }
            return
        }

        val fs = activeFilters()
        if (filter >= fs.size) filter = 0
        val f = filter
        val sol = AppTheme.isSolid()
        val mDp = if (sol) app.soniva.ui.HigLayout.traitsOf(ctx).marginDp else 16
        val chips = ctx.hbox().apply { setPadding(dp(mDp), dp(4), dp(mDp), dp(8)) }
        fs.forEachIndexed { i, (label, _) ->
            val c = Chip(ctx, label); c.checked = i == f
            c.setOnClickListener { filter = i; runSearch() }
            chips.addView(c, lp(WRAP, WRAP, r = dp(8)))
        }
        body.addView(HorizontalScrollView(ctx).apply { isHorizontalScrollBarEnabled = false; addView(chips) })
        val results = ctx.vbox()
        body.addView(results)
        if (!fromPull) results.addView(Rows.loading(ctx))

        if (fs[f].second == "__sc__") {
            App.bg({ SoundCloud.searchTracks(q) }) { r ->
                if (fromPull) pullRefresh?.finishRefreshing()
                if (gen != searchGen) return@bg
                results.removeAllViews()
                cont = null
                r.onSuccess { list ->
                    if (list.isEmpty()) { results.addView(Rows.empty(ctx, Ic.CLOUD, "見つかりませんでした", "別のキーワードをお試しください")); return@onSuccess }
                    list.forEachIndexed { idx, sg -> results.addView(Rows.song(ctx, sg, main, list, idx)) }
                }
                r.onFailure { results.addView(Rows.error(ctx, it.message ?: "") { runSearch() }) }
            }
            return
        }

        if (svc == -1 && f == 0) {
            val localOn = ServicePolicy.localEnabled()
            App.bg({
                var scList: List<Song> = emptyList()
                val scThread = Thread {
                    scList = try { SoundCloud.searchTracks(q, 10) } catch (_: Throwable) { emptyList() }
                }.apply { start() }
                val ql = q.lowercase()
                val localMatches = if (localOn) {
                    try {
                        LocalMusic.scanDeviceSongs(ctx).filter { sg ->
                            sg.title.lowercase().contains(ql) ||
                                sg.artistText.lowercase().contains(ql) ||
                                sg.album?.name?.lowercase()?.contains(ql) == true
                        }.take(12)
                    } catch (_: Throwable) { emptyList() }
                } else emptyList()
                val ytmRes = YTM.search(q, null)
                scThread.join(5000)
                Triple(ytmRes, scList, localMatches)
            }) { r ->
                if (fromPull) pullRefresh?.finishRefreshing()
                if (gen != searchGen) return@bg
                results.removeAllViews()
                r.onSuccess { (res, scList, localMatches) ->
                    cont = null
                    if (res.items.isEmpty() && scList.isEmpty() && localMatches.isEmpty()) {
                        results.addView(Rows.empty(ctx, Ic.SEARCH, "見つかりませんでした", "別のキーワードをお試しください"))
                        return@onSuccess
                    }
                    if (localMatches.isNotEmpty()) {
                        results.addView(Rows.shelfTitle(ctx, "ローカル", null, null))
                        localMatches.forEachIndexed { idx, sg -> results.addView(Rows.song(ctx, sg, main, localMatches, idx)) }
                    }
                    res.shelves.forEach { sh ->
                        results.addView(Rows.shelfTitle(ctx, sh.title, null, null))
                        sh.items.forEach { results.addView(Rows.item(ctx, it, main)) }
                    }
                    if (scList.isNotEmpty()) {
                        results.addView(Rows.shelfTitle(ctx, "SoundCloud", null, null))
                        scList.forEachIndexed { idx, sg -> results.addView(Rows.song(ctx, sg, main, scList, idx)) }
                    }
                }
                r.onFailure { results.addView(Rows.error(ctx, it.message ?: "") { runSearch() }) }
            }
            return
        }

        App.bg({ YTM.search(q, fs[f].second) }) { r ->
            if (fromPull) pullRefresh?.finishRefreshing()
            if (gen != searchGen) return@bg
            results.removeAllViews()
            r.onSuccess { res ->
                cont = if (f != 0) res.continuation else null
                if (res.items.isEmpty()) { results.addView(Rows.empty(ctx, Ic.SEARCH, "見つかりませんでした", "別のキーワードをお試しください")); return@onSuccess }
                if (f == 0) {
                    res.shelves.forEach { sh ->
                        results.addView(Rows.shelfTitle(ctx, sh.title, null, null))
                        sh.items.forEach { results.addView(Rows.item(ctx, it, main)) }
                    }
                } else {
                    res.items.forEach { results.addView(if (it is Song) Rows.song(ctx, it, main) else Rows.item(ctx, it, main)) }
                }
            }
            r.onFailure { results.addView(Rows.error(ctx, it.message ?: "") { runSearch() }) }
        }
    }

    private fun loadMore() {
        val c = cont ?: return
        if (loadingMore) return
        val gen = searchGen
        loadingMore = true
        val target = body.getChildAt(body.childCount - 1) as? LinearLayout ?: return
        App.bg({ YTM.searchContinuation(c) }) { r ->
            loadingMore = false
            if (gen != searchGen) return@bg
            r.onSuccess { res -> cont = res.continuation; res.items.forEach { target.addView(Rows.item(ctx, it, main)) } }
        }
    }

    override fun onServiceChanged() {
        serviceSwitch?.select(Prefs.activeService, notify = false)
        filter = 0
        if (view?.isShown == true) {
            serviceDirty = false
            if (query.isNotEmpty()) runSearch() else showLanding()
        } else {
            serviceDirty = true
        }
    }

    private fun searchBarBg(): GradientDrawable {
        val s = Theme.scheme
        val evP = Theme.everythingAppP.coerceIn(0f, 1f)
        val grP = Theme.graphiteAppP.coerceIn(0f, 1f)
        val solP = Theme.appThemeP.coerceIn(0f, 1f)
        val matP = Theme.materialAppP
        val rad = 28f * matP + 10f * solP + 12f * grP + 8f * evP
        val bg = ColorMath.blend(s.surfaceContainerHigh, s.surfaceContainer, (evP + 0.5f * grP).coerceIn(0f, 1f))
        return shape(bg, rad)
    }

    override fun onPlayerChanged() {
        Theme.refreshTree(view)
    }

    override fun onThemeChanged() {
        super.onThemeChanged()
        searchBar?.bgd = searchBarBg()
        serviceSwitch?.refreshColors()
    }

    override fun onOrientationChanged(landscape: Boolean) {
        super.onOrientationChanged(landscape)
        applySearchMargins()
        if (query.isEmpty() && ::body.isInitialized) showLanding()
        animateOrientationSettle(body)
    }

    override fun onShown() {
        applySearchMargins()
        if (serviceDirty) {
            serviceDirty = false
            if (query.isNotEmpty()) runSearch() else showLanding()
        }
    }

    override fun handleBack(): Boolean {
        if (query.isNotEmpty() || field.text.isNotEmpty()) { field.setText(""); showLanding(); return true }
        return false
    }
}

// ======================================================================= LIBRARY

class LibraryScreen(main: MainActivity) : ScrollScreen(main) {
    private lateinit var list: LinearLayout
    private lateinit var chipsRow: LinearLayout
    private var libHeaderBox: LinearLayout? = null
    private var appDrawerBtn: IconBtn? = null
    private var serviceSwitch: ConnectedGroup? = null
    private var likedBox: View? = null
    private var section = 0
    private var cont: String? = null
    private var loadingMore = false
    private var serviceDirty = false
    private var loadGen = 0
    private var sections: List<Pair<String, String>> = emptyList()

    private fun computeSections(): List<Pair<String, String>> {
        val localOn = ServicePolicy.localEnabled()
        val base = when (ServicePolicy.effectiveBrowseService()) {
            ServicePolicy.SVC_LOCAL -> listOf(
                "ローカル" to "local_music",
                "セットリスト" to "local_setlists"
            )
            ServicePolicy.SVC_SC -> buildList {
                add("いいね" to "sc_likes")
                add("プレイリスト" to "sc_pls")
                if (localOn) add("ローカル" to "local_music")
            }
            ServicePolicy.SVC_YTM -> buildList {
                add("プレイリスト" to "FEmusic_liked_playlists")
                add("曲" to "FEmusic_liked_videos")
                add("アルバム" to "FEmusic_liked_albums")
                add("アーティスト" to "FEmusic_library_corpus_track_artists")
                if (localOn) add("ローカル" to "local_music")
            }
            else -> buildList {
                add("プレイリスト" to "FEmusic_liked_playlists")
                add("曲" to "FEmusic_liked_videos")
                add("アルバム" to "FEmusic_liked_albums")
                add("アーティスト" to "FEmusic_library_corpus_track_artists")
                add("SoundCloud" to "soundcloud")
                if (localOn) add("ローカル" to "local_music")
            }
        }
        return base
    }

    private fun rebuildSectionChips() {
        sections = computeSections()
        if (section >= sections.size) section = 0
        val sol = AppTheme.isSolid()
        chipsRow.removeAllViews()
        sections.forEachIndexed { i, (label, _) ->
            val c = Chip(ctx, label); c.checked = i == section
            c.setOnClickListener {
                section = i
                for (k in 0 until chipsRow.childCount) (chipsRow.getChildAt(k) as Chip).checked = k == i
                load()
            }
            chipsRow.addView(c, lp(WRAP, WRAP, r = dp(8)))
        }
    }

    override fun build(): View {
        val s = Theme.scheme
        val f = scaffold("ライブラリ", false)
        column.addView(headerSpace())
        val displayPhoto = when {
            ServicePolicy.ytmEnabled() && Prefs.ytPhoto.isNotEmpty() -> Prefs.ytPhoto
            ServicePolicy.scEnabled() && Prefs.scAvatar.isNotEmpty() -> Prefs.scAvatar
            else -> ""
        }
        lateinit var libTitleAnchor: TextView
        lateinit var libAv: ArtView
        lateinit var libDrawer: IconBtn
        lateinit var libHistory: IconBtn
        lateinit var libGear: IconBtn
        val showDrawer = app.soniva.LauncherMode.isDefaultHome(ctx)
        val libHeader = ctx.hbox(Gravity.CENTER_VERTICAL) {
            setPadding(dp(if (showDrawer) 8 else 20), dp(8), dp(8), dp(8))
            // App Drawer icon at the far left edge (only when Soniva is default launcher)
            libDrawer = IconBtn(ctx, Ic.APPS_4, IconStyle.STANDARD, 44).apply {
                visibility = if (showDrawer) View.VISIBLE else View.GONE
                contentDescription = "アプリ一覧"
                setOnClickListener { main.push(AppDrawerScreen(main)) }
            }
            appDrawerBtn = libDrawer
            addView(libDrawer, lp(dp(44), dp(44), r = dp(4)))
            libAv = ArtView(ctx).apply { circle = true; placeholderIcon = Ic.ACCOUNT }
            if (displayPhoto.isNotEmpty()) libAv.load(displayPhoto, dp(80))
            addView(libAv, lp(dp(36), dp(36), r = dp(12)))
            libTitleAnchor = ctx.text("ライブラリ", Type.HeadlineLargeE, s.onSurface)
            addView(libTitleAnchor, lp(0, WRAP, 1f))
            // History button immediately to the left of Settings button
            libHistory = IconBtn(ctx, Ic.HISTORY, IconStyle.STANDARD, 48).apply {
                contentDescription = "再生履歴"
                setOnClickListener { main.push(HistoryScreen(main)) }
            }
            addView(libHistory)
            libGear = IconBtn(ctx, Ic.SETTINGS, IconStyle.STANDARD, 48).apply { setOnClickListener { main.push(SettingsScreen(main)) } }
            addView(libGear)
        }
        libHeaderBox = libHeader
        column.addView(libHeader)
        attachMorphTitle(libTitleAnchor, Type.HeadlineLargeE, listOf(libDrawer, libAv, libHistory, libGear))
        val pullBody = ctx.vbox()
        if (Prefs.serviceMode == ServicePolicy.MODE_SWITCH) {
            val tabs = modeSwitchTabs()
            val sw = ConnectedGroup(ctx, tabs, Prefs.activeService.coerceIn(0, tabs.lastIndex)) { i ->
                main.setActiveService(i)
            }
            serviceSwitch = sw
            pullBody.addView(sw, lp(MATCH, WRAP, l = dp(16), t = dp(2), r = dp(16), b = dp(8)))
        }
        chipsRow = ctx.hbox().apply { setPadding(dp(16), dp(4), dp(16), dp(8)) }
        rebuildSectionChips()
        pullBody.addView(HorizontalScrollView(ctx).apply { isHorizontalScrollBarEnabled = false; addView(chipsRow) })
        list = ctx.vbox()
        pullBody.addView(list)
        column.addView(pullBody)
        scroll.onNearEnd = { loadMore() }
        attachPullRefresh(f, libHeader, pullBody) { load(fromPull = true) }
        return f
    }

    private var loadedOnce = false
    private var playlistsDirty = false
    private var lastRenderedAppTheme = Prefs.appTheme

    private fun isPlaylistsTab(): Boolean {
        val k = sections.getOrNull(section)?.second
        return k == "FEmusic_liked_playlists" || k == "sc_pls" || k == "local_setlists"
    }

    fun onPlaylistsChanged() {
        if (!::list.isInitialized) return
        if (isPlaylistsTab() && view?.isShown == true) {
            playlistsDirty = false
            load()
        } else {
            playlistsDirty = true
        }
    }

    fun refreshLauncherDrawerIcon() {
        val show = app.soniva.LauncherMode.isDefaultHome(ctx)
        appDrawerBtn?.visibility = if (show) View.VISIBLE else View.GONE
        libHeaderBox?.setPadding(dp(if (show) 8 else 20), dp(8), dp(8), dp(8))
    }

    fun reloadLocalSectionIfActive() {
        if (!::list.isInitialized) return
        if (sections.getOrNull(section)?.second == "local_music") load()
    }

    override fun onShown() {
        applyLibraryMargins()
        refreshLauncherDrawerIcon()
        if (!loadedOnce || serviceDirty || (playlistsDirty && isPlaylistsTab())) {
            loadedOnce = true; serviceDirty = false; playlistsDirty = false
            load()
        }
    }

    override fun onServiceChanged() {
        serviceSwitch?.select(Prefs.activeService, notify = false)
        section = 0
        rebuildSectionChips()
        if (view?.isShown == true) {
            serviceDirty = false
            load()
        } else {
            serviceDirty = true
        }
    }

    private fun applyLibraryMargins() {
        if (!::list.isInitialized) return
        val sol = AppTheme.isSolid()
        val traits = if (sol) app.soniva.ui.HigLayout.traitsOf(ctx, main.root) else null
        val rawW = main.root.width.takeIf { it > 0 } ?: main.resources.displayMetrics.widthPixels
        val availW = (rawW - Insets.left - Insets.right).coerceAtLeast(dp(240))
        val side = if (sol) app.soniva.ui.HigLayout.centeredGuideInsetPx(availW, Theme.density, app.soniva.ui.HigLayout.READABLE_MAX_WIDTH_DP)
        else if (main.isLandscape) ((availW - dp(760)) / 2).coerceAtLeast(0) else 0
        val mPx = if (sol) dp(traits!!.marginDp) else dp(16)
        list.setPadding(side, 0, side, 0)
        chipsRow.setPadding(side + mPx, dp(4), side + mPx, dp(8))
        serviceSwitch?.let { sw ->
            val l = sw.layoutParams as LinearLayout.LayoutParams
            l.leftMargin = side + mPx
            l.rightMargin = side + mPx
            sw.layoutParams = l
        }
    }

    override fun onOrientationChanged(landscape: Boolean) {
        super.onOrientationChanged(landscape)
        applyLibraryMargins()
        animateOrientationSettle(list)
    }

    private fun wrapSolidLibraryRow(row: View, mDp: Int, s: app.soniva.ui.Scheme): View {
        if (!AppTheme.isSolid()) return row
        return ctx.vbox {
            addView(row, lp(MATCH, WRAP))
            addView(View(ctx).themeBind { sch -> setBackgroundColor(ColorMath.withAlpha(sch.outlineVariant, 0.42f)) }, lp(MATCH, maxOf(1, dp(0.55f)), l = dp(mDp + 70), r = dp(mDp)))
        }
    }

    private fun likedTile(): View {
        val s = Theme.scheme
        val sol = AppTheme.isSolid()
        val gr = AppTheme.isGraphite()
        val mDp = if (sol) app.soniva.ui.HigLayout.traitsOf(ctx).marginDp else 16
        val rad = if (sol || gr) 10f else Shape.S
        val row = ctx.hbox {
            minimumHeight = dp(if (sol) 68 else 56)
            setPadding(dp(mDp), dp(if (sol) 9 else 8), dp(mDp), dp(if (sol) 9 else 8))
            val box = FrameLayout(ctx).themeBind { sch ->
                val isGr = AppTheme.isGraphite()
                val r = if (AppTheme.isSolid() || isGr) 10f else Shape.S
                bgd = if (isGr) shape(sch.primary, r)
                else GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(sch.primary, sch.tertiary)).apply { cornerRadius = dpf(r) }
            }
            likedBox = box
            box.addView(View(ctx).themeBind { sch -> bgd = IconDrawable(Ic.FAV, sch.onPrimary) }, flp(dp(28), dp(28), Gravity.CENTER))
            addView(box, lp(dp(56), dp(56), r = dp(if (sol || gr) 14 else 16)))
            addView(ctx.vbox {
                addView(ctx.text("高く評価した曲", Type.BodyLarge, s.onSurface) { if (sol) typeface = Fonts.weight(500) }.themeBind { sch -> setTextColor(sch.onSurface) })
                addView(ctx.text("自動プレイリスト", Type.BodyMedium, s.onSurfaceVariant).themeBind { sch -> setTextColor(sch.onSurfaceVariant) })
            }, lp(0, WRAP, 1f))
            if (sol) {
                addView(View(ctx).themeBind { sch -> bgd = IconDrawable(Ic.CHEVRON_RIGHT, ColorMath.withAlpha(sch.onSurfaceVariant, 0.55f)) }, lp(dp(20), dp(20)))
            }
            setOnClickListener { main.push(BrowseScreen(main, "VLLM", null, "高く評価した曲", null)) }
            Press.attach(this, 0.97f)
        }
        return wrapSolidLibraryRow(row, mDp, s)
    }

    private fun createPlaylistTile(): View {
        val s = Theme.scheme
        val sol = AppTheme.isSolid()
        val gr = AppTheme.isGraphite()
        val mDp = if (sol) app.soniva.ui.HigLayout.traitsOf(ctx).marginDp else 16
        val row = ctx.hbox {
            minimumHeight = dp(if (sol) 68 else 56)
            setPadding(dp(mDp), dp(if (sol) 9 else 8), dp(mDp), dp(if (sol) 9 else 8))
            val box = FrameLayout(ctx).themeBind { sch ->
                val r = if (AppTheme.isSolid() || AppTheme.isGraphite()) 10f else Shape.S
                bgd = shape(sch.secondaryContainer, r)
            }
            box.addView(View(ctx).themeBind { sch ->
                bgd = IconDrawable(Ic.PLAYLIST_ADD, if (AppTheme.isSolid() || AppTheme.isGraphite()) sch.primary else sch.onSecondaryContainer)
            }, flp(dp(26), dp(26), Gravity.CENTER))
            addView(box, lp(dp(56), dp(56), r = dp(if (sol || gr) 14 else 16)))
            addView(ctx.vbox {
                addView(ctx.text("新しいプレイリストを作成", Type.BodyLarge, if (sol) s.primary else s.onSurface) { if (sol) typeface = Fonts.weight(500) }.themeBind { sch ->
                    setTextColor(if (AppTheme.isSolid()) sch.primary else sch.onSurface)
                })
                addView(ctx.text("YouTube Music アカウントに保存", Type.BodyMedium, s.onSurfaceVariant).themeBind { sch -> setTextColor(sch.onSurfaceVariant) })
            }, lp(0, WRAP, 1f))
            setOnClickListener { main.showCreatePlaylistDialog() }
            Press.attach(this, 0.97f)
        }
        return wrapSolidLibraryRow(row, mDp, s)
    }

    private fun createSetlistTile(): View {
        val s = Theme.scheme
        val sol = AppTheme.isSolid()
        val gr = AppTheme.isGraphite()
        val mDp = if (sol) app.soniva.ui.HigLayout.traitsOf(ctx).marginDp else 16
        val row = ctx.hbox {
            minimumHeight = dp(if (sol) 68 else 56)
            setPadding(dp(mDp), dp(if (sol) 9 else 8), dp(mDp), dp(if (sol) 9 else 8))
            val box = FrameLayout(ctx).themeBind { sch ->
                val isGr = AppTheme.isGraphite()
                val r = if (AppTheme.isSolid() || isGr) 10f else Shape.S
                bgd = if (isGr) shape(sch.secondaryContainer, r)
                else GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(sch.primaryContainer, sch.tertiaryContainer)).apply { cornerRadius = dpf(r) }
            }
            box.addView(View(ctx).themeBind { sch ->
                bgd = IconDrawable(Ic.EQUALIZER, if (AppTheme.isGraphite()) sch.primary else sch.onPrimaryContainer)
            }, flp(dp(26), dp(26), Gravity.CENTER))
            addView(box, lp(dp(56), dp(56), r = dp(if (sol || gr) 14 else 16)))
            addView(ctx.vbox {
                addView(ctx.text("新しいセットリストを作成", Type.BodyLarge, if (sol) s.primary else s.onSurface) { if (sol) typeface = Fonts.weight(500) }.themeBind { sch ->
                    setTextColor(if (AppTheme.isSolid()) sch.primary else sch.onSurface)
                })
                addView(ctx.text("曲間を自由に繋いで Mix を作成", Type.BodyMedium, s.onSurfaceVariant).themeBind { sch -> setTextColor(sch.onSurfaceVariant) })
            }, lp(0, WRAP, 1f))
            setOnClickListener { main.showCreateSetlistDialog() }
            Press.attach(this, 0.97f)
        }
        return wrapSolidLibraryRow(row, mDp, s)
    }

    private fun setlistRow(sl: Setlist): View {
        val s = Theme.scheme
        val sol = AppTheme.isSolid()
        val mDp = if (sol) app.soniva.ui.HigLayout.traitsOf(ctx).marginDp else 16
        val rad = if (sol) 10f else Shape.S
        val mixCnt = sl.transitions.values.count { it.enabled }
        val sub = "セットリスト • ${sl.songs.size}曲" + if (mixCnt > 0) " • Mix ${mixCnt}箇所" else ""
        val row = ctx.hbox(Gravity.CENTER_VERTICAL) {
            minimumHeight = dp(if (sol) 68 else 56)
            setPadding(dp(mDp), dp(if (sol) 9 else 8), dp(if (sol) (mDp - 10).coerceAtLeast(4) else 8), dp(if (sol) 9 else 8))
            val artView: View = if (!sl.thumb.isNullOrEmpty()) {
                ArtView(ctx).apply {
                    radiusDp = rad
                    placeholderIcon = Ic.EQUALIZER
                }.also { it.load(sl.thumb, dp(112)) }
            } else {
                FrameLayout(ctx).themeBind { sch ->
                    bgd = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(sch.primaryContainer, sch.tertiaryContainer)).apply { cornerRadius = dpf(rad) }
                }.apply {
                    addView(View(ctx).themeBind { sch -> bgd = IconDrawable(Ic.EQUALIZER, sch.onPrimaryContainer) }, flp(dp(24), dp(24), Gravity.CENTER))
                }
            }
            addView(artView, lp(dp(56), dp(56), r = dp(if (sol) 14 else 16)))
            addView(ctx.vbox {
                addView(ctx.text(sl.title, Type.BodyLarge, s.onSurface, if (sol && app.soniva.ui.HigLayout.traitsOf(ctx).isLargeDynamicType) 2 else 1) {
                    if (sol) typeface = Fonts.weight(500)
                }.themeBind { sch -> setTextColor(sch.onSurface) })
                addView(ctx.text(sub, Type.BodyMedium, s.onSurfaceVariant, 1).themeBind { sch -> setTextColor(sch.onSurfaceVariant) })
            }, lp(0, WRAP, 1f))
            addView(IconBtn(ctx, Ic.MORE, IconStyle.STANDARD, if (sol) 44 else 40, 20).apply {
                setOnClickListener { main.moreSetlist(sl) }
            })
            setOnClickListener { main.push(SetlistScreen(main, sl.id)) }
            setOnLongClickListener { main.moreSetlist(sl); true }
            Press.attach(this, 0.97f)
        }
        return wrapSolidLibraryRow(row, mDp, s)
    }

    private fun loadLocalMusic(gen: Int, donePull: () -> Unit) {
        val s = Theme.scheme
        val ev = AppTheme.isEverything()
        val hasPerm = LocalMusic.hasPermission(ctx)
        list.addView(Rows.loading(ctx))
        App.bg({ LocalMusic.scanDeviceSongs(ctx) }) { r ->
            if (gen != loadGen) return@bg
            list.removeAllViews()
            donePull()
            val songs = r.getOrNull().orEmpty()

            // Top action bar: Add audio file + Scan permission / Shuffle all
            val bar = ctx.hbox(Gravity.CENTER_VERTICAL) {
                setPadding(dp(16), dp(4), dp(16), dp(8))
                val addBtn = ctx.hbox(Gravity.CENTER) {
                    setPadding(dp(14), dp(8), dp(16), dp(8))
                    addView(View(ctx).themeBind { sch -> bgd = IconDrawable(Ic.ADD, if (AppTheme.isEverything()) sch.onSurface else sch.onSecondaryContainer) }, lp(dp(18), dp(18), r = dp(6)))
                    addView(ctx.text("ファイルを追加", Type.LabelLarge, if (ev) s.onSurface else s.onSecondaryContainer, 1).themeBind { sch -> setTextColor(if (AppTheme.isEverything()) sch.onSurface else sch.onSecondaryContainer) })
                    setOnClickListener { main.pickLocalAudioFile { load() } }
                    Press.attach(this, 0.96f)
                }.themeBind { sch -> bgd = shape(if (AppTheme.isEverything()) sch.surfaceContainerHigh else sch.secondaryContainer, Shape.FULL) }
                addView(addBtn)
                if (songs.size > 1) {
                    val shufBtn = ctx.hbox(Gravity.CENTER) {
                        setPadding(dp(14), dp(8), dp(16), dp(8))
                        addView(View(ctx).themeBind { sch -> bgd = IconDrawable(Ic.SHUFFLE, if (AppTheme.isEverything()) sch.inverseOnSurface else sch.onPrimaryContainer) }, lp(dp(17), dp(17), r = dp(6)))
                        addView(ctx.text("シャッフル (${songs.size}曲)", Type.LabelLarge, if (ev) s.inverseOnSurface else s.onPrimaryContainer, 1).themeBind { sch -> setTextColor(if (AppTheme.isEverything()) sch.inverseOnSurface else sch.onPrimaryContainer) })
                        setOnClickListener { Player.playQueue(songs.shuffled(), 0, "ローカル") }
                        Press.attach(this, 0.96f)
                    }.themeBind { sch -> bgd = shape(if (AppTheme.isEverything()) sch.inverseSurface else sch.primaryContainer, Shape.FULL) }
                    addView(shufBtn, lp(WRAP, WRAP, l = dp(8)))
                }
            }
            list.addView(HorizontalScrollView(ctx).apply { isHorizontalScrollBarEnabled = false; addView(bar) })

            if (!hasPerm) {
                list.addView(Rows.empty(
                    ctx,
                    Ic.FOLDER,
                    "端末内の音楽を読み込む",
                    "音声ファイルへのアクセスを許可すると、端末内の楽曲を自動で一覧表示します（曲名・作曲者が一致する場合はジャケットと歌詞も自動取得します）。",
                    "アクセスを許可"
                ) {
                    main.requestLocalMusicPermission { load() }
                })
            } else if (songs.isEmpty()) {
                list.addView(Rows.empty(
                    ctx,
                    Ic.FOLDER,
                    "ローカルの音楽が見つかりません",
                    "端末の Music フォルダに曲を入れるか、「ファイルを追加」から音声ファイルを選択してください。"
                ))
            }

            songs.forEachIndexed { idx, sg ->
                list.addView(Rows.song(ctx, sg, main, songs, idx))
            }
        }
    }

    private fun load(fromPull: Boolean = false) {
        val gen = ++loadGen
        cont = null
        list.removeAllViews()
        fun donePull() { if (fromPull) pullRefresh?.finishRefreshing() }
        val key = sections.getOrNull(section)?.second ?: run { donePull(); return }
        if (key == "local_music") {
            loadLocalMusic(gen, ::donePull)
            return
        }
        if (key == "local_setlists") {
            list.addView(createSetlistTile())
            val sls = SetlistStore.list()
            if (sls.isEmpty()) {
                list.addView(Rows.empty(ctx, Ic.EQUALIZER, "セットリストがありません", "端末内の曲などを繋いでオリジナルの Mix セットリストを作成できます"))
            } else {
                sls.forEach { list.addView(setlistRow(it)) }
            }
            app.soniva.ui.Reveal.cascade(list, maxStaggerItems = 10, stepDelayMs = 22L)
            donePull()
            return
        }
        if (key == "sc_likes" || key == "sc_pls" || key == "soundcloud") {
            if (key == "sc_pls") {
                list.addView(createSetlistTile())
                SetlistStore.list().forEach { list.addView(setlistRow(it)) }
            }
            if (!Prefs.scLoggedIn) {
                list.addView(Rows.empty(ctx, Ic.CLOUD, "SoundCloud を連携", "SoundCloud アカウントでログインすると、いいねした曲やプレイリストが表示されます", "アカウント設定") {
                    main.push(SettingsScreen(main, SettingsCat.ACCOUNTS))
                })
                donePull()
                return
            }
            list.addView(Rows.loading(ctx))
            when (key) {
                "sc_likes" -> App.bg({ SoundCloud.likedTracks() }) { r ->
                    if (gen != loadGen) return@bg
                    list.removeAllViews()
                    donePull()
                    r.onSuccess { likes ->
                        if (likes.isEmpty()) list.addView(Rows.empty(ctx, Ic.CLOUD, "いいねした曲がありません", "再生画面の♡ボタンからいいねできます"))
                        likes.forEachIndexed { idx, sg -> list.addView(Rows.song(ctx, sg, main, likes, idx)) }
                    }
                    r.onFailure { list.addView(Rows.error(ctx, it.message ?: "") { load() }) }
                }
                "sc_pls" -> App.bg({ SoundCloud.userPlaylists() }) { r ->
                    if (gen != loadGen) return@bg
                    if (list.childCount > 0) list.removeViewAt(list.childCount - 1)
                    donePull()
                    r.onSuccess { pls ->
                        if (pls.isEmpty() && SetlistStore.list().isEmpty()) list.addView(Rows.empty(ctx, Ic.CLOUD, "プレイリストがありません", "SoundCloud 上のプレイリストがここに表示されます"))
                        pls.forEach { list.addView(Rows.item(ctx, it, main)) }
                    }
                    r.onFailure { list.addView(Rows.error(ctx, it.message ?: "") { load() }) }
                }
                else -> App.bg({ SoundCloud.userPlaylists() to SoundCloud.likedTracks() }) { r ->
                    if (gen != loadGen) return@bg
                    list.removeAllViews()
                    donePull()
                    r.onSuccess { (pls, likes) ->
                        if (pls.isEmpty() && likes.isEmpty()) {
                            list.addView(Rows.empty(ctx, Ic.CLOUD, "SoundCloud に項目がありません", "検索タブの「SoundCloud」から曲を探して再生できます"))
                        }
                        if (pls.isNotEmpty()) {
                            list.addView(Rows.shelfTitle(ctx, "SoundCloud プレイリスト", null, null))
                            pls.forEach { list.addView(Rows.item(ctx, it, main)) }
                        }
                        if (likes.isNotEmpty()) {
                            list.addView(Rows.shelfTitle(ctx, "SoundCloud いいね", null, null))
                            likes.forEachIndexed { idx, sg -> list.addView(Rows.song(ctx, sg, main, likes, idx)) }
                        }
                    }
                    r.onFailure { list.addView(Rows.error(ctx, it.message ?: "") { load() }) }
                }
            }
            return
        }
        val savedSetlists = if (key == "FEmusic_liked_playlists") SetlistStore.list() else emptyList()
        if (!Prefs.loggedIn) {
            if (key == "FEmusic_liked_playlists") {
                list.addView(createSetlistTile())
                savedSetlists.forEach { list.addView(setlistRow(it)) }
            }
            list.addView(Rows.empty(ctx, Ic.LIBRARY, "ライブラリを同期", "Google アカウントでログインすると YouTube Music のライブラリが表示されます", "ログイン") { main.push(SettingsScreen(main, SettingsCat.ACCOUNTS)) })
            donePull()
            return
        }
        if (key == "FEmusic_liked_playlists") {
            list.addView(likedTile())
            list.addView(createPlaylistTile())
            list.addView(createSetlistTile())
            savedSetlists.forEach { list.addView(setlistRow(it)) }
        }
        list.addView(Rows.loading(ctx))
        App.bg({ YTM.library(key) }) { r ->
            if (gen != loadGen) return@bg
            if (list.childCount > 0) list.removeViewAt(list.childCount - 1)
            donePull()
            r.onSuccess { (items, c) ->
                cont = c
                if (items.isEmpty() && savedSetlists.isEmpty()) list.addView(Rows.empty(ctx, Ic.LIBRARY, "何もありません", "YouTube Music で追加した項目がここに表示されます"))
                val songs = items.filterIsInstance<Song>()
                items.forEach { if (it is Song) list.addView(Rows.song(ctx, it, main, songs, songs.indexOf(it))) else list.addView(Rows.item(ctx, it, main)) }
            }
            r.onFailure { list.addView(Rows.error(ctx, it.message ?: "") { load() }) }
        }
    }

    override fun onPlayerChanged() {
        Theme.refreshTree(view)
    }

    override fun onThemeChanged() {
        super.onThemeChanged()
        serviceSwitch?.refreshColors()
        if (!Theme.isTransitioning && lastRenderedAppTheme != Prefs.appTheme) {
            lastRenderedAppTheme = Prefs.appTheme
            if (::chipsRow.isInitialized) rebuildSectionChips()
            if (loadedOnce && ::list.isInitialized) load()
        }
    }

    private fun loadMore() {
        val c = cont ?: return
        if (loadingMore) return
        val gen = loadGen
        loadingMore = true
        App.bg({ YTM.continuation(c) }) { r ->
            loadingMore = false
            if (gen != loadGen) return@bg
            r.onSuccess { (items, next) -> cont = next; items.forEach { list.addView(Rows.item(ctx, it, main)) } }
        }
    }
}

/**
 * Fixed-header M3E pull-to-refresh container (API 14-37, zero AndroidX).
 * Keeps [anchorHeader] (account, tab title, app drawer icon, settings icon) completely stationary
 * while sliding ONLY [pullBody] down and revealing the refresh pill smoothly in the gap between them.
 */
@SuppressLint("ViewConstructor")
class PullRefreshContainer(
    ctx: Context,
    private val target: ObsScroll,
    private val anchorHeader: View,
    private val pullBody: View,
    private val onRefresh: () -> Unit,
) : FrameLayout(ctx) {
    private val thresholdPx = dp(68).toFloat()
    private val maxPullPx = dp(104).toFloat()
    private val touchSlop = dp(10).toFloat()
    private var downX = 0f
    private var downY = 0f
    private var pulling = false
    private var refreshing = false
    private var crossedThreshold = false
    private var pullPx = 0f
    private var spinDeg = 0f
    private val pill: LinearLayout
    private val pillIcon: View
    private val pillText: TextView
    private val spring = Spring(0f, Motion.liquid) { v ->
        pullPx = v.coerceAtLeast(0f)
        applyPull()
    }
    private val spinTick: (Float) -> Boolean = { dt ->
        if (!refreshing) false
        else {
            spinDeg = (spinDeg + dt * 360f) % 360f
            pillIcon.rotation = spinDeg
            true
        }
    }

    init {
        val s = Theme.scheme
        pillIcon = View(ctx).apply { bgd = IconDrawable(Ic.REFRESH, s.onPrimaryContainer, dp(16)) }
        pillText = ctx.text("引っ張って更新", Type.LabelMedium, s.onPrimaryContainer, 1)
        pill = ctx.hbox(Gravity.CENTER_VERTICAL) {
            bgd = shape(s.primaryContainer, Shape.FULL)
            setPadding(dp(14), dp(8), dp(16), dp(8))
            addView(pillIcon, lp(dp(16), dp(16), r = dp(8)))
            addView(pillText)
            alpha = 0f
            visibility = View.GONE
        }
        addView(pill, flp(WRAP, WRAP, Gravity.TOP or Gravity.CENTER_HORIZONTAL))
    }

    fun refreshColors() {
        val s = Theme.scheme
        pill.bgd = shape(s.primaryContainer, Shape.FULL)
        pillIcon.bgd = IconDrawable(Ic.REFRESH, s.onPrimaryContainer, dp(16))
        pillText.setTextColor(s.onPrimaryContainer)
    }

    fun stopSpin() {
        Ticker.remove(spinTick)
    }

    fun onScrollMoved() {
        if (pullPx > 1f || refreshing) applyPull()
    }

    override fun onDetachedFromWindow() {
        stopSpin()
        super.onDetachedFromWindow()
    }

    private fun headerBottomInContainer(): Float {
        var y = anchorHeader.bottom.toFloat()
        var p = anchorHeader.parent
        while (p is View && p !== target) {
            y += p.top
            p = p.parent
        }
        return (y - target.scrollY).coerceAtLeast((Insets.top + dp(52)).toFloat())
    }

    private fun applyPull() {
        // Only the content below the top header glides down; anchorHeader stays locked in place!
        pullBody.translationY = pullPx
        val frac = (pullPx / thresholdPx).coerceIn(0f, 1f)
        if (pullPx <= 1f && !refreshing) {
            pill.visibility = View.GONE
            pill.alpha = 0f
            return
        }
        pill.visibility = View.VISIBLE
        pill.alpha = (frac * 1.25f).coerceIn(0f, 1f)
        val sc = 0.78f + 0.22f * frac
        pill.scaleX = sc
        pill.scaleY = sc
        val pillH = pill.height.takeIf { it > 0 }?.toFloat() ?: dpf(34f)
        // Center the refresh pill cleanly inside the newly opened gap between anchorHeader and pullBody
        pill.translationY = headerBottomInContainer() + (pullPx - pillH) * 0.5f
        if (!refreshing) {
            spinDeg = pullPx * 2.4f
            pillIcon.rotation = spinDeg
            pillText.text = if (pullPx >= thresholdPx) "離して更新" else "引っ張って更新"
        }
    }

    fun finishRefreshing() {
        refreshing = false
        stopSpin()
        spring.animateTo(0f, Motion.liquid)
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        if (refreshing) return false
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> { downX = ev.rawX; downY = ev.rawY; pulling = false; crossedThreshold = false }
            MotionEvent.ACTION_MOVE -> {
                val dx = abs(ev.rawX - downX)
                val dy = ev.rawY - downY
                if (target.scrollY <= 0 && dy > touchSlop && dy > dx * 1.25f) {
                    pulling = true
                    spring.cancel()
                    return true
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> pulling = false
        }
        return false
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(ev: MotionEvent): Boolean {
        if (!pulling) return super.onTouchEvent(ev)
        when (ev.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                val dy = (ev.rawY - downY).coerceAtLeast(0f)
                pullPx = (dy * 0.45f).coerceIn(0f, maxPullPx)
                val nowCrossed = pullPx >= thresholdPx
                if (nowCrossed && !crossedThreshold) {
                    crossedThreshold = true
                    val hc = if (android.os.Build.VERSION.SDK_INT >= 21) android.view.HapticFeedbackConstants.CLOCK_TICK else android.view.HapticFeedbackConstants.KEYBOARD_TAP
                    try { performHapticFeedback(hc, android.view.HapticFeedbackConstants.FLAG_IGNORE_VIEW_SETTING) } catch (_: Throwable) { }
                } else if (!nowCrossed) {
                    crossedThreshold = false
                }
                applyPull()
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                pulling = false
                if (ev.actionMasked == MotionEvent.ACTION_UP && pullPx >= thresholdPx) {
                    refreshing = true
                    pillText.text = "更新中…"
                    Ticker.add(spinTick)
                    spring.snapTo(pullPx)
                    spring.animateTo(dp(56).toFloat(), Motion.spatialDefault)
                    onRefresh()
                } else {
                    spring.snapTo(pullPx)
                    spring.animateTo(0f, Motion.liquid)
                }
                return true
            }
        }
        return true
    }
}

// ======================================================================= BROWSE (album / playlist / artist / category)

class BrowseScreen(main: MainActivity, val browseId: String, val params: String?, val title: String, val thumb: String?) : ScrollScreen(main) {
    private lateinit var body: LinearLayout
    private lateinit var backdrop: ImageView
    private var fadeView: View? = null
    private var page: BrowsePage? = null
    private val songs = ArrayList<Song>()
    private var cont: String? = null
    private var rendered = 0
    private var loadingMore = false
    private lateinit var songsBox: LinearLayout
    private var artistPlayBtn: M3Button? = null

    override fun build(): View {
        val s = Theme.scheme
        val f = scaffold(title, true)
        barThreshold = dp(260)
        val backBox = FrameLayout(ctx)
        backdrop = ImageView(ctx).apply { scaleType = ImageView.ScaleType.CENTER_CROP; alpha = 0f }
        val fade = View(ctx).apply {
            bgd = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(ColorMath.withAlpha(s.surface, 0.25f), ColorMath.withAlpha(s.surface, 0.72f), s.surface))
        }
        fadeView = fade
        backBox.addView(backdrop, flp(MATCH, MATCH))
        backBox.addView(fade, flp(MATCH, MATCH))
        f.addView(backBox, 0, flp(MATCH, dp(420)))
        body = ctx.vbox()
        column.addView(body)
        body.addView(headerSpace())
        body.addView(View(ctx), lp(MATCH, dp(56)))
        body.addView(Rows.loading(ctx))
        val oldScroll = scroll.onScroll
        scroll.onScroll = { y -> oldScroll?.invoke(y); backBox.translationY = -y * 0.5f }
        scroll.onNearEnd = { renderMore() }
        load()
        return f
    }

    private fun load() {
        App.bg({
            if (SoundCloud.isPlaylist(browseId)) SoundCloud.playlist(SoundCloud.playlistId(browseId))
            else YTM.browse(browseId, params)
        }) { r ->
            r.onSuccess { render(it) }
            r.onFailure { e -> body.removeViewAt(body.childCount - 1); body.addView(Rows.error(ctx, e.message ?: "") { body.addView(Rows.loading(ctx)); load() }) }
        }
    }

    fun removeTrackLocally(videoId: String, setVideoId: String) {
        val idx = songs.indexOfFirst { it.videoId == videoId && it.setVideoId == setVideoId }
        if (idx >= 0) {
            songs.removeAt(idx)
            if (::songsBox.isInitialized && idx < songsBox.childCount) {
                songsBox.removeViewAt(idx)
                rendered = (rendered - 1).coerceAtLeast(0)
            }
        }
    }

    private fun render(p: BrowsePage, animate: Boolean = true) {
        page = p
        val s = Theme.scheme
        val sol = AppTheme.isSolid()
        val traits = if (sol) app.soniva.ui.HigLayout.traitsOf(ctx, main.root) else null
        val land = main.isLandscape
        val useHorizontalHero = if (sol) (!traits!!.isRegularHeight || traits.isRegularWidth) else land
        val rawW = main.root.width.takeIf { it > 0 } ?: main.resources.displayMetrics.widthPixels
        val availW = (rawW - Insets.left - Insets.right).coerceAtLeast(dp(280))
        val side = if (sol) app.soniva.ui.HigLayout.centeredGuideInsetPx(availW, Theme.density, app.soniva.ui.HigLayout.WIDE_MAX_WIDTH_DP)
        else if (land) ((availW - dp(780)) / 2).coerceAtLeast(0) else 0
        val mDp = traits?.marginDp ?: 16
        body.setPadding(side, 0, side, 0)
        body.removeAllViews()
        artistPlayBtn = null
        body.addView(headerSpace())
        val topSpacerDp = when {
            p.isArtist && useHorizontalHero -> 42
            p.isArtist -> 78
            useHorizontalHero -> 44
            else -> 56
        }
        body.addView(View(ctx), lp(MATCH, dp(topSpacerDp)))
        topTitle.text = p.title.ifEmpty { title }
        updateFadeGradient(p.isArtist)
        if (p.isArtist) {
            val heroUrl = p.bannerThumb ?: p.thumb ?: thumb
            if (heroUrl != null) ImageLoader.get(ImageLoader.sized(heroUrl, 900), 900) { b -> setArtistHeroBackdrop(b) }
        } else {
            val art = p.thumb ?: thumb
            if (art != null) ImageLoader.get(ImageLoader.sized(art, 300), 300) { b -> setBackdrop(b) }
        }
        val w = (availW - side * 2).coerceAtLeast(dp(280))
        if (p.isArtist) artistHeader(p, useHorizontalHero, w, mDp) else if (p.songs.isNotEmpty() || p.playlistId != null) collectionHeader(p, useHorizontalHero)
        else body.addView(ctx.text(p.title.ifEmpty { title }, Type.HeadlineLargeE, s.onSurface), lp(l = dp(mDp), r = dp(mDp), b = dp(8)))
        if (songs.isEmpty()) { songs.addAll(p.songs); cont = p.continuation }
        rendered = 0
        songsBox = ctx.vbox()
        if (p.isArtist && songs.isNotEmpty()) {
            body.addView(artistTopSongsHeader(p, mDp))
        }
        body.addView(songsBox)
        renderMore()
        if (!p.isArtist && p.playlistId != null && songs.isEmpty() && p.shelves.isEmpty()) {
            body.addView(Rows.empty(ctx, Ic.QUEUE, "まだ曲がありません", "再生画面や曲メニューの「プレイリストに追加」から追加できます"))
        }
        p.shelves.forEach { sh -> body.addView(Rows.shelf(ctx, sh, main, w, sh.more?.let { ep -> { main.push(BrowseScreen(main, ep.browseId, ep.params, sh.title, null)) } })) }
        if (animate) { body.alpha = 0f; body.springs.alpha.snapTo(0f); body.springs.alpha.animateTo(1f, Motion.effectsSlow) }
    }

    override fun onOrientationChanged(landscape: Boolean) {
        super.onOrientationChanged(landscape)
        val p = page ?: return
        if (::body.isInitialized) {
            render(p, animate = false)
            animateOrientationSettle(body)
        }
    }

    private fun updateFadeGradient(isArtistHero: Boolean) {
        val s = Theme.scheme
        val stops = if (isArtistHero) {
            intArrayOf(
                ColorMath.withAlpha(s.surface, 0.34f),
                ColorMath.withAlpha(s.surface, 0.14f),
                ColorMath.withAlpha(s.surface, 0.68f),
                s.surface,
            )
        } else {
            intArrayOf(ColorMath.withAlpha(s.surface, 0.25f), ColorMath.withAlpha(s.surface, 0.72f), s.surface)
        }
        fadeView?.bgd = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, stops)
    }

    private fun setArtistHeroBackdrop(b: Bitmap?) {
        if (b == null) return
        backdrop.setImageBitmap(b)
        backdrop.springs.alpha.animateTo(1f, Motion.effectsSlow)
    }

    private fun setBackdrop(b: Bitmap?) {
        if (b == null) return
        App.bg({ Blur.backdrop(b, 64, 5) }) { r ->
            r.getOrNull()?.let { bmp ->
                backdrop.setImageBitmap(bmp)
                backdrop.springs.alpha.animateTo(1f, Motion.effectsSlow)
            }
        }
    }

    private fun collectionHeader(p: BrowsePage, land: Boolean) {
        val s = Theme.scheme
        val sol = AppTheme.isSolid()
        val mDp = if (sol) app.soniva.ui.HigLayout.traitsOf(ctx).marginDp else 16
        val coverRad = if (sol) 14f else Shape.XL
        val btnGap = dp(if (sol) 6 else 4)
        val play = M3Button(ctx, "再生", BtnStyle.FILLED, BtnSize.M, Ic.PLAY).apply { setPadding(dp(14), 0, dp(14), 0) }
        play.setOnClickListener { if (songs.isNotEmpty()) Player.playQueue(songs, 0, p.title) else p.playlistId?.let { Player.playPlaylistId(it, null, p.title) } }
        val shuffle = M3Button(ctx, "シャッフル", BtnStyle.TONAL, BtnSize.M, Ic.SHUFFLE).apply { setPadding(dp(14), 0, dp(14), 0) }
        shuffle.setOnClickListener {
            if (songs.isNotEmpty()) { Player.playQueue(songs.shuffled(), 0, p.title) }
            else p.playlistId?.let { Player.playPlaylistId(it, "wAEB8gECGAE%3D", p.title) }
        }
        val btns = ctx.hbox(Gravity.CENTER) {
            addView(play, lp(0, dp(if (sol) 48 else 52), 1f, r = btnGap))
            addView(shuffle, lp(0, dp(if (sol) 48 else 52), 1f, l = btnGap))
        }
        if (land) {
            val row = ctx.hbox(Gravity.CENTER_VERTICAL) {
                val art = ArtView(ctx).apply {
                    radiusDp = coverRad
                    borderColor = if (sol) ColorMath.withAlpha(s.outlineVariant, 0.28f) else 0
                }
                addView(art, lp(dp(164), dp(164), r = dp(20)))
                art.load(p.thumb ?: thumb, dp(360))
                addView(ctx.vbox {
                    addView(ctx.text(p.title.ifEmpty { title }, Type.HeadlineMediumE, s.onSurface, 2).themeBind { sch -> setTextColor(sch.onSurface) })
                    if (p.subtitle.isNotEmpty()) addView(ctx.text(p.subtitle, Type.BodyMedium, if (sol && p.artistRef?.id != null) s.primary else s.onSurfaceVariant, 2) {
                        p.artistRef?.id?.let { id -> setOnClickListener { main.openArtist(id, p.artistRef.name) } }
                    }.themeBind { sch -> setTextColor(if (AppTheme.isSolid() && p.artistRef?.id != null) sch.primary else sch.onSurfaceVariant) }, lp(t = dp(4)))
                    if (p.secondSubtitle.isNotEmpty()) addView(ctx.text(p.secondSubtitle, Type.BodySmall, s.onSurfaceVariant).themeBind { sch -> setTextColor(sch.onSurfaceVariant) }, lp(t = dp(2)))
                    addView(btns, lp(t = dp(14)))
                }, lp(0, WRAP, 1f))
            }
            body.addView(row, lp(l = dp(mDp), r = dp(mDp), b = dp(12)))
        } else {
            val art = ArtView(ctx).apply {
                radiusDp = coverRad
                borderColor = if (sol) ColorMath.withAlpha(s.outlineVariant, 0.28f) else 0
            }
            body.addView(art, lp(dp(240), dp(240), gravity = Gravity.CENTER_HORIZONTAL, b = dp(20)))
            art.load(p.thumb ?: thumb, dp(480))
            art.springs.scale.snapTo(0.85f); art.springs.scale.animateTo(1f, Motion.spatialDefault)
            body.addView(ctx.text(p.title.ifEmpty { title }, Type.HeadlineMediumE, s.onSurface, 2) { gravity = Gravity.CENTER }.themeBind { sch -> setTextColor(sch.onSurface) }, lp(l = dp(24), r = dp(24)))
            if (p.subtitle.isNotEmpty()) body.addView(ctx.text(p.subtitle, Type.BodyMedium, if (sol && p.artistRef?.id != null) s.primary else s.onSurfaceVariant, 2) {
                gravity = Gravity.CENTER
                p.artistRef?.id?.let { id -> setOnClickListener { main.openArtist(id, p.artistRef.name) } }
            }.themeBind { sch -> setTextColor(if (AppTheme.isSolid() && p.artistRef?.id != null) sch.primary else sch.onSurfaceVariant) }, lp(l = dp(24), r = dp(24), t = dp(6)))
            if (p.secondSubtitle.isNotEmpty()) body.addView(ctx.text(p.secondSubtitle, Type.BodySmall, s.onSurfaceVariant) { gravity = Gravity.CENTER }.themeBind { sch -> setTextColor(sch.onSurfaceVariant) }, lp(t = dp(4)))
            body.addView(btns, lp(l = dp(mDp), r = dp(mDp), t = dp(20), b = dp(12)))
        }
        if (p.description.isNotEmpty()) body.addView(ctx.text(p.description, Type.BodyMedium, s.onSurfaceVariant, 3) {
            expandable(3)
        }.themeBind { sch -> setTextColor(sch.onSurfaceVariant) }, lp(l = dp(mDp), r = dp(mDp), b = dp(8)))
    }

    private fun isPlayingThisArtist(p: BrowsePage): Boolean {
        val cur = Player.current ?: return false
        if (songs.any { it.videoId == cur.videoId }) return true
        if (cur.artists.any { it.id == browseId || (p.title.isNotEmpty() && it.name.equals(p.title, ignoreCase = true)) }) return true
        return false
    }

    private fun syncArtistPlayButton(p: BrowsePage) {
        val btn = artistPlayBtn ?: return
        val s = Theme.scheme
        val activeNow = isPlayingThisArtist(p) && Player.isPlaying
        btn.text = if (activeNow) "一時停止" else "再生"
        btn.setIcon(if (activeNow) Ic.PAUSE else Ic.PLAY)
        btn.setColors(s.onSurface, s.surface)
    }

    private fun artistHeader(p: BrowsePage, land: Boolean, contentW: Int, mDp: Int) {
        val s = Theme.scheme
        val avatarSz = dp(if (land) 84 else 96)
        val art = ArtView(ctx).apply { circle = true; placeholderIcon = Ic.ARTIST }
        body.addView(art, lp(avatarSz, avatarSz, gravity = Gravity.CENTER_HORIZONTAL, b = dp(12)))
        art.load(p.thumb ?: p.bannerThumb ?: thumb, dp(360))
        art.springs.scale.snapTo(0.86f); art.springs.scale.animateTo(1f, Motion.spatialDefault)

        body.addView(
            ctx.text(p.title.ifEmpty { title }, Type.HeadlineLargeE, s.onSurface, 2) { gravity = Gravity.CENTER },
            lp(l = dp(24), r = dp(24)),
        )
        if (p.subtitle.isNotEmpty()) {
            body.addView(
                ctx.text(p.subtitle, Type.BodySmall, s.onSurfaceVariant, 2) { gravity = Gravity.CENTER },
                lp(l = dp(24), r = dp(24), t = dp(4)),
            )
        }

        val playPill = M3Button(ctx, "再生", BtnStyle.FILLED, BtnSize.S, Ic.PLAY).apply {
            setPadding(dp(20), 0, dp(22), 0)
            setOnClickListener {
                if (isPlayingThisArtist(p)) {
                    Player.toggle()
                } else if (songs.isNotEmpty()) {
                    Player.playQueue(songs, 0, p.title)
                } else {
                    p.shufflePlaylistId?.let { Player.playPlaylistId(it, null, p.title) }
                }
            }
        }
        artistPlayBtn = playPill
        syncArtistPlayButton(p)

        val circleFill = ColorMath.withAlpha(s.onSurface, if (s.dark) 0.14f else 0.09f)
        val shuffleCircle = IconBtn(ctx, Ic.SHUFFLE, IconStyle.TONAL, 40, 20).apply {
            forceCircle = true
            contentDescription = "シャッフル"
            setOnClickListener {
                p.shufflePlaylistId?.let { Player.playPlaylistId(it, "wAEB8gECGAE%3D", p.title) }
                    ?: if (songs.isNotEmpty()) Player.playQueue(songs.shuffled(), 0, p.title) else Unit
            }
        }.themeBind { sch ->
            containerTint = ColorMath.withAlpha(sch.onSurface, if (sch.dark) 0.14f else 0.09f)
            tint = sch.onSurface
        }
        val radioCircle = IconBtn(ctx, Ic.RADIO, IconStyle.TONAL, 40, 20).apply {
            forceCircle = true
            contentDescription = "ラジオ"
            setOnClickListener {
                p.radioPlaylistId?.let { Player.playPlaylistId(it, null, "${p.title} ラジオ") }
                    ?: songs.firstOrNull()?.let { Player.playRadio(it) }
            }
        }.themeBind { sch ->
            containerTint = ColorMath.withAlpha(sch.onSurface, if (sch.dark) 0.14f else 0.09f)
            tint = sch.onSurface
        }

        val actionsRow = ctx.hbox(Gravity.CENTER) {
            addView(playPill, lp(WRAP, dp(40), r = dp(8)))
            addView(shuffleCircle, lp(dp(40), dp(40), r = dp(8)))
            addView(radioCircle, lp(dp(40), dp(40)))
        }
        body.addView(actionsRow, lp(MATCH, WRAP, l = dp(mDp), r = dp(mDp), t = dp(14), b = dp(12)))

        val featuredRelease = p.shelves
            .sortedBy { sh ->
                val t = sh.title.lowercase()
                when {
                    t.contains("最新") || t.contains("new") || t.contains("release") -> 0
                    t.contains("アルバム") || t.contains("album") || t.contains("シングル") || t.contains("single") -> 1
                    else -> 2
                }
            }
            .firstNotNullOfOrNull { sh -> sh.items.firstOrNull { it is Album || it is Playlist } }
        val hasAbout = p.description.isNotEmpty()
        if (featuredRelease != null || hasAbout) {
            val bothCards = featuredRelease != null && hasAbout
            val cardW = if (bothCards) minOf((contentW * 0.80f).toInt(), dp(320)) else (contentW - dp(mDp) * 2).coerceAtLeast(dp(240))
            val cardRad = if (AppTheme.isEverything()) 14f else 18f
            val cardBg = if (s.dark) ColorMath.withAlpha(s.surfaceContainerHigh, 0.86f) else s.surfaceContainer

            fun buildReleaseCard(rel: Item): View {
                val yearLabel = (rel as? Album)?.year?.takeIf { it.isNotEmpty() } ?: ""
                return ctx.vbox {
                    bgd = shape(cardBg, cardRad)
                    setPadding(dp(14), dp(12), dp(14), dp(12))
                    addView(ctx.hbox(Gravity.CENTER_VERTICAL) {
                        addView(ctx.text("最新リリース", Type.LabelMedium, s.onSurface, 1) { typeface = Fonts.weight(700) }, lp(0, WRAP, 1f))
                        if (yearLabel.isNotEmpty()) addView(ctx.text(yearLabel, Type.LabelSmall, s.onSurfaceVariant, 1))
                    }, lp(MATCH, WRAP, b = dp(10)))
                    addView(ctx.hbox(Gravity.CENTER_VERTICAL) {
                        val cov = ArtView(ctx).apply { radiusDp = 10f; placeholderIcon = Ic.ALBUM }
                        addView(cov, lp(dp(50), dp(50), r = dp(12)))
                        cov.load(rel.thumb, dp(120))
                        addView(ctx.vbox {
                            addView(ctx.text(rel.title, Type.TitleSmall, s.onSurface, 1) { typeface = Fonts.weight(700) })
                            if (rel.subtitle.isNotEmpty()) addView(ctx.text(rel.subtitle, Type.BodySmall, s.onSurfaceVariant, 1), lp(t = dp(2)))
                        }, lp(0, WRAP, 1f, r = dp(8)))
                        val relPlay = IconBtn(ctx, Ic.PLAY, IconStyle.FILLED, 36, 18).apply {
                            forceCircle = true
                            containerTint = s.onSurface
                            tint = s.surface
                            setOnClickListener {
                                when (rel) {
                                    is Album -> rel.playlistId?.let { pid -> Player.playPlaylistId(pid, null, rel.title) } ?: main.open(rel)
                                    is Playlist -> rel.watchPlaylistId?.let { pid -> Player.playPlaylistId(pid, null, rel.title) } ?: main.open(rel)
                                    else -> main.open(rel)
                                }
                            }
                        }
                        val relMore = IconBtn(ctx, Ic.ADD, IconStyle.TONAL, 36, 18).apply {
                            forceCircle = true
                            containerTint = ColorMath.withAlpha(s.onSurface, if (s.dark) 0.14f else 0.09f)
                            tint = s.onSurface
                            setOnClickListener { main.more(rel) }
                        }
                        addView(relPlay, lp(dp(36), dp(36), r = dp(6)))
                        addView(relMore, lp(dp(36), dp(36)))
                    })
                    setOnClickListener { main.open(rel) }
                    Press.attach(this, 0.97f)
                }
            }

            fun buildAboutCard(): View = ctx.vbox {
                bgd = shape(cardBg, cardRad)
                setPadding(dp(14), dp(12), dp(14), dp(12))
                addView(ctx.hbox(Gravity.CENTER_VERTICAL) {
                    addView(ctx.text("概要", Type.LabelMedium, s.onSurface, 1) { typeface = Fonts.weight(700) }, lp(0, WRAP, 1f))
                    addView(View(ctx).apply { bgd = IconDrawable(Ic.CHEVRON_RIGHT, s.onSurfaceVariant) }, lp(dp(16), dp(16)))
                }, lp(MATCH, WRAP, b = dp(8)))
                addView(ctx.text(p.description, Type.BodySmall, s.onSurfaceVariant, 3))
                setOnClickListener {
                    val tv = ctx.text(p.description, Type.BodyMedium, s.onSurface) { setLineSpacing(dpf(4f), 1f) }
                    app.soniva.ui.M3Dialog(main).asBottomSheet().title(p.title.ifEmpty { "概要" }).view(tv)
                        .button("閉じる") { dlg -> dlg.dismiss() }.show()
                }
                Press.attach(this, 0.97f)
            }

            if (bothCards) {
                val hs = android.widget.HorizontalScrollView(ctx).apply {
                    isHorizontalScrollBarEnabled = false
                    clipToPadding = false
                    setPadding(dp(mDp), 0, dp(mDp), 0)
                }
                val strip = ctx.hbox(Gravity.TOP) {
                    addView(buildReleaseCard(featuredRelease!!), lp(cardW, WRAP, r = dp(10)))
                    addView(buildAboutCard(), lp(cardW, WRAP))
                }
                hs.addView(strip)
                body.addView(hs, lp(MATCH, WRAP, t = dp(6), b = dp(4)))
            } else {
                val single = if (featuredRelease != null) buildReleaseCard(featuredRelease) else buildAboutCard()
                body.addView(single, lp(cardW, WRAP, gravity = Gravity.CENTER_HORIZONTAL, l = dp(mDp), r = dp(mDp), t = dp(6), b = dp(4)))
            }
        }
    }

    private fun artistTopSongsHeader(p: BrowsePage, mDp: Int): View {
        val s = Theme.scheme
        val moreEp = p.topSongsMore
        return ctx.hbox(Gravity.CENTER_VERTICAL) {
            setPadding(dp(mDp), dp(18), dp(mDp), dp(8))
            val titleRow = ctx.hbox(Gravity.CENTER_VERTICAL) {
                addView(ctx.text("人気曲", Type.TitleLargeE, s.onSurface, 1))
                if (moreEp != null) {
                    addView(View(ctx).apply { bgd = IconDrawable(Ic.CHEVRON_RIGHT, s.onSurfaceVariant) }, lp(dp(20), dp(20), l = dp(4)))
                }
            }
            if (moreEp != null) {
                titleRow.setOnClickListener { main.push(BrowseScreen(main, moreEp.browseId, moreEp.params, "${p.title} • 人気曲", p.thumb)) }
                Press.attach(titleRow, 0.96f)
            }
            addView(titleRow, lp(WRAP, WRAP))
            addView(View(ctx), lp(0, dp(1), 1f))
            if (moreEp != null) {
                val allBtn = M3Button(ctx, "すべて表示", BtnStyle.OUTLINED, BtnSize.XS).apply {
                    setOnClickListener { main.push(BrowseScreen(main, moreEp.browseId, moreEp.params, "${p.title} • 人気曲", p.thumb)) }
                }
                addView(allBtn)
            }
        }
    }

    private fun renderMore() {
        if (!::songsBox.isInitialized) return
        val p = page ?: return
        val end = minOf(songs.size, rendered + 40)
        for (i in rendered until end) {
            songsBox.addView(Rows.song(ctx, songs[i], main, songs, i, if (p.isAlbum) i + 1 else null))
        }
        rendered = end
        if (rendered >= songs.size) fetchMore()
    }

    private fun fetchMore() {
        val c = cont ?: return
        if (loadingMore) return
        loadingMore = true
        App.bg({ YTM.continuation(c) }) { r ->
            loadingMore = false
            r.onSuccess { (items, next) -> cont = next; songs.addAll(items.filterIsInstance<Song>()); renderMore() }
        }
    }

    override fun onThemeChanged() {
        super.onThemeChanged()
        updateFadeGradient(page?.isArtist == true)
        onPlayerChanged()
    }

    override fun onPlayerChanged() {
        page?.let { if (it.isArtist) syncArtistPlayButton(it) }
        // refresh highlighting of the currently playing row cheaply (supports both direct rows and hairline-wrapped rows)
        if (!::songsBox.isInitialized) return
        val cur = Player.current?.videoId
        for (i in 0 until songsBox.childCount) {
            val outer = songsBox.getChildAt(i) as? LinearLayout ?: continue
            val row = if (outer.orientation == LinearLayout.VERTICAL) outer.getChildAt(0) as? LinearLayout ?: continue else outer
            val col = row.getChildAt(1) as? LinearLayout ?: continue
            val t = col.getChildAt(0) as? android.widget.TextView ?: continue
            t.setTextColor(if (songs.getOrNull(i)?.videoId == cur) Theme.scheme.primary else Theme.scheme.onSurface)
        }
    }
}

// ======================================================================= HISTORY SCREEN

class HistoryScreen(main: MainActivity) : ScrollScreen(main) {
    private lateinit var list: LinearLayout
    private var tabKey = "local" // "local" | "ytm" | "sc"
    private var loadGen = 0

    override fun build(): View {
        val s = Theme.scheme
        val clearBtn = IconBtn(ctx, Ic.DELETE, IconStyle.STANDARD, 48).apply {
            contentDescription = "端末の履歴を消去"
            themeBind { sch -> tint = sch.onSurface }
            setOnClickListener {
                if (History.list().isEmpty()) {
                    main.snack("消去する履歴がありません")
                    return@setOnClickListener
                }
                app.soniva.ui.M3Dialog(ctx).icon(Ic.DELETE).title("端末の再生履歴を消去")
                    .message("この端末に保存されている再生履歴をすべて消去しますか？")
                    .button("キャンセル") { it.dismiss() }
                    .button("消去", true) { d ->
                        d.dismiss()
                        History.clear()
                        if (tabKey == "local") load()
                        main.snack("再生履歴を消去しました")
                    }.show()
            }
        }
        val f = scaffold("再生履歴", true, listOf(clearBtn))
        column.addView(headerSpace())
        val titleAnchor = ctx.text("再生履歴", Type.HeadlineLargeE, s.onSurface)
        val hdr = ctx.hbox(Gravity.CENTER_VERTICAL) {
            setPadding(dp(20), dp(8), dp(20), dp(8))
            addView(titleAnchor, lp(0, WRAP, 1f))
        }
        column.addView(hdr)
        attachMorphTitle(titleAnchor, Type.HeadlineLargeE)

        val pullBody = ctx.vbox()
        val effSvc = ServicePolicy.effectiveBrowseService()
        val showYtm = Prefs.loggedIn && ServicePolicy.ytmEnabled() && (effSvc == -1 || effSvc == ServicePolicy.SVC_YTM)
        val showSc = Prefs.scLoggedIn && ServicePolicy.scEnabled() && (effSvc == -1 || effSvc == ServicePolicy.SVC_SC)
        if (showYtm || showSc) {
            val tabSpecs = ArrayList<Triple<String, String, String?>>()
            tabSpecs.add(Triple("local", "この端末", Ic.HISTORY))
            if (showYtm) tabSpecs.add(Triple("ytm", "YouTube Music", Ic.PLAY))
            if (showSc) tabSpecs.add(Triple("sc", "SoundCloud", Ic.CLOUD))
            val sw = ConnectedGroup(ctx, tabSpecs.map { it.second to it.third }, 0) { i ->
                tabKey = tabSpecs.getOrNull(i)?.first ?: "local"
                clearBtn.fadeVisible(tabKey == "local")
                load()
            }
            pullBody.addView(sw, lp(MATCH, WRAP, l = dp(16), t = dp(4), r = dp(16), b = dp(10)))
        }
        list = ctx.vbox()
        pullBody.addView(list)
        column.addView(pullBody)
        attachPullRefresh(f, hdr, pullBody) { load(fromPull = true) }
        return f
    }

    override fun onPlayerChanged() {
        Theme.refreshTree(view)
    }

    override fun onShown() {
        applyMargins()
        load()
    }

    override fun onOrientationChanged(landscape: Boolean) {
        super.onOrientationChanged(landscape)
        applyMargins()
    }

    private fun applyMargins() {
        if (!::list.isInitialized) return
        val rawW = main.root.width.takeIf { it > 0 } ?: main.resources.displayMetrics.widthPixels
        val availW = (rawW - Insets.left - Insets.right).coerceAtLeast(dp(240))
        val side = if (AppTheme.isSolid()) app.soniva.ui.HigLayout.centeredGuideInsetPx(availW, Theme.density, app.soniva.ui.HigLayout.READABLE_MAX_WIDTH_DP)
        else if (main.isLandscape) ((availW - dp(760)) / 2).coerceAtLeast(0) else 0
        list.setPadding(side, 0, side, 0)
    }

    private fun load(fromPull: Boolean = false) {
        val gen = ++loadGen
        list.removeAllViews()
        fun donePull() { if (fromPull) pullRefresh?.finishRefreshing() }
        if (tabKey == "local") {
            val svc = ServicePolicy.effectiveBrowseService()
            val localOn = ServicePolicy.localEnabled()
            val rawHist = if (localOn) History.list() else History.list().filterNot { LocalMusic.isLocal(it.videoId) }
            val h = when (svc) {
                ServicePolicy.SVC_LOCAL -> rawHist.filter { LocalMusic.isLocal(it.videoId) }
                ServicePolicy.SVC_SC -> rawHist.filter { SoundCloud.isTrack(it.videoId) }
                ServicePolicy.SVC_YTM -> rawHist.filterNot { SoundCloud.isTrack(it.videoId) || LocalMusic.isLocal(it.videoId) }
                else -> rawHist
            }
            if (h.isEmpty()) list.addView(Rows.empty(ctx, Ic.HISTORY, "まだ履歴がありません", "再生した曲がここに表示されます"))
            else {
                h.forEachIndexed { i, sg -> list.addView(Rows.song(ctx, sg, main, h, i)) }
                app.soniva.ui.Reveal.cascade(list, maxStaggerItems = 10, stepDelayMs = 20L)
            }
            donePull()
            return
        }
        if (tabKey == "sc") {
            list.addView(Rows.loading(ctx))
            App.bg({ SoundCloud.playHistoryTracks() }) { r ->
                if (gen != loadGen) return@bg
                list.removeAllViews()
                donePull()
                r.onSuccess { songs ->
                    if (songs.isEmpty()) list.addView(Rows.empty(ctx, Ic.CLOUD, "履歴がありません", "SoundCloud の再生履歴がここに表示されます"))
                    else {
                        songs.forEachIndexed { i, sg -> list.addView(Rows.song(ctx, sg, main, songs, i)) }
                        app.soniva.ui.Reveal.cascade(list, maxStaggerItems = 10, stepDelayMs = 20L)
                    }
                }
                r.onFailure { list.addView(Rows.error(ctx, it.message ?: "") { load() }) }
            }
            return
        }
        list.addView(Rows.loading(ctx))
        App.bg({ YTM.library("FEmusic_history") }) { r ->
            if (gen != loadGen) return@bg
            list.removeAllViews()
            donePull()
            r.onSuccess { (items, _) ->
                val songs = items.filterIsInstance<Song>()
                if (items.isEmpty()) list.addView(Rows.empty(ctx, Ic.HISTORY, "履歴がありません", "YouTube Music の再生履歴がここに表示されます"))
                else {
                    items.forEach { item ->
                        if (item is Song) list.addView(Rows.song(ctx, item, main, songs, songs.indexOf(item).coerceAtLeast(0)))
                        else list.addView(Rows.item(ctx, item, main))
                    }
                    app.soniva.ui.Reveal.cascade(list, maxStaggerItems = 10, stepDelayMs = 20L)
                }
            }
            r.onFailure { list.addView(Rows.error(ctx, it.message ?: "") { load() }) }
        }
    }
}
