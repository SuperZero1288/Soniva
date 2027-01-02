package app.soniva

import app.soniva.ui.bgd

import android.annotation.TargetApi
import android.app.Activity
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import app.soniva.auth.AccountUi
import app.soniva.model.Album
import app.soniva.model.Artist
import app.soniva.model.Category
import app.soniva.model.Item
import app.soniva.model.PinnedItem
import app.soniva.model.PinnedStore
import app.soniva.model.Playlist
import app.soniva.model.Ref
import app.soniva.model.Setlist
import app.soniva.model.SetlistStore
import app.soniva.model.Song
import app.soniva.model.TrackSource
import app.soniva.net.LocalLyricsStore
import app.soniva.net.LyricsProvider
import app.soniva.net.SoundCloud
import app.soniva.net.YTM
import app.soniva.player.LocalMusic
import app.soniva.player.Player
import app.soniva.player.PlayerListener
import app.soniva.screens.AppDrawerScreen
import app.soniva.screens.BrowseScreen
import app.soniva.screens.HomeScreen
import app.soniva.screens.LibraryScreen
import app.soniva.screens.MixEditorScreen
import app.soniva.screens.PlayerView
import app.soniva.screens.Screen
import app.soniva.screens.SearchScreen
import app.soniva.screens.SetlistScreen
import app.soniva.ui.ArtView
import app.soniva.ui.BackDispatcher
import app.soniva.ui.ColorMath
import app.soniva.ui.GlassLayout
import app.soniva.ui.IconDrawable
import app.soniva.ui.Ic
import app.soniva.ui.Insets
import app.soniva.ui.ItemHost
import app.soniva.ui.LoadingIndicator
import app.soniva.ui.M3Dialog
import app.soniva.ui.MATCH
import app.soniva.ui.Motion
import app.soniva.ui.NavBar
import app.soniva.ui.NothingCanvasFrame
import app.soniva.ui.Press
import app.soniva.ui.Reveal
import app.soniva.ui.Shape
import app.soniva.ui.SmoothHeightBox
import app.soniva.ui.Snack
import app.soniva.ui.Spring
import app.soniva.ui.Theme
import app.soniva.ui.Type
import app.soniva.ui.WRAP
import app.soniva.ui.dp
import app.soniva.ui.dpf
import app.soniva.ui.flp
import app.soniva.ui.hbox
import app.soniva.ui.lerp
import app.soniva.ui.lp
import app.soniva.ui.shape
import app.soniva.ui.springs
import app.soniva.ui.text
import app.soniva.ui.vbox

class MainActivity : Activity(), ItemHost, PlayerListener {
    lateinit var root: FrameLayout
    lateinit var content: FrameLayout
    private lateinit var navGlass: GlassLayout
    private lateinit var nav: NavBar
    lateinit var player: PlayerView
    internal var supernovaOverlay: app.soniva.ui.SupernovaStageOverlay? = null
    private lateinit var back: BackDispatcher
    private var menuLayer: FrameLayout? = null

    private val tabRoots = arrayOfNulls<Screen>(3)
    private val stack = ArrayList<Screen>()
    private var tab = 0
    private var tickRunning = false
    private var seedForThumb: String? = null
    private var pendingLrcSong: Song? = null
    private var pendingLrcDone: (() -> Unit)? = null
    private var pendingAudioDone: ((Song) -> Unit)? = null
    private var pendingPermDone: ((Boolean) -> Unit)? = null
    private val themeListener: () -> Unit = { applyLiveTheme() }
    private val autoUpdateRunnable = Runnable { app.soniva.net.UpdateUi.runAutoCheckIfDue(this) }

    /** 0 = collapsed mini pill, 1 = expanded full player */
    private val expand = Spring(0f, Motion.liquid) { applyExpand(it) }

    val isLandscape: Boolean
        get() = Prefs.landscapeEnabled && app.soniva.ui.HigLayout.isWideLandscape(resources.configuration, resources.displayMetrics)

    val isCoverCompact: Boolean
        get() = app.soniva.ui.HigLayout.isCoverCompact(resources.configuration, resources.displayMetrics)

    val bottomPad: Int get() {
        if (isCoverCompact && !isLandscape) return dp(52 + 12) + Insets.bottom
        val navDp = if (isLandscape) 66 else 78
        val miniDp = if (isLandscape) 54 + 4 else 60 + 6
        return dp(miniDp + navDp) + Insets.bottom
    }
    fun navBarHeight(): Int {
        if (isCoverCompact && !isLandscape) return dp(52 + 4) + Insets.bottom
        val fallbackDp = if (isLandscape) 66 else 78
        return navGlass.height.takeIf { it > 0 } ?: (dp(fallbackDp) + Insets.bottom)
    }

    fun applyOrientationPolicy() {
        val want = if (Prefs.landscapeEnabled) ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        if (requestedOrientation != want) requestedOrientation = want
        val hideSb = isLandscape && Prefs.hideStatusBarLandscape
        Insets.setStatusBarHidden(this, hideSb)
        if (::player.isInitialized) player.setLandscape(isLandscape, animate = true)
    }

    private var isCharging = false
    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val st = intent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
            val plugged = intent?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0
            isCharging = plugged != 0 || st == BatteryManager.BATTERY_STATUS_CHARGING || st == BatteryManager.BATTERY_STATUS_FULL
            updateKeepScreenOn()
        }
    }

    fun updateKeepScreenOn() {
        val keep = ScreenWakePolicy.shouldKeepOn(
            Prefs.keepScreenOnMode,
            Prefs.keepScreenOnOnlyPlaying,
            isCharging,
            Player.isActive
        )
        if (keep) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    override fun onResume() {
        super.onResume()
        try {
            val sticky = registerReceiver(batteryReceiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            if (sticky != null) batteryReceiver.onReceive(this, sticky)
        } catch (_: Throwable) { }
        updateKeepScreenOn()
        if (::root.isInitialized) {
            applyOrientationPolicy()
            applyNavGlassStyle()
            if (::nav.isInitialized) nav.refresh()
            if (::player.isInitialized) player.refreshPlayerTheme(animate = false)
            notifyLauncherStateChanged()
            updateBack()
        }
    }

    fun notifyLauncherStateChanged(refreshSettings: Boolean = true) {
        val lib = tabRoots[2] as? LibraryScreen
        lib?.refreshLauncherDrawerIcon()
        val top = stack.lastOrNull()
        if (top is LibraryScreen && top !== lib) top.refreshLauncherDrawerIcon()
        if (refreshSettings && top is app.soniva.screens.SettingsScreen) top.onShown()
    }

    fun refreshPlayerTheme() {
        if (::player.isInitialized) player.refreshPlayerTheme(animate = true)
    }

    fun refreshLyricsLayout() {
        if (::player.isInitialized) player.refreshLyricsLayout()
    }

    fun refreshSpeedDialLayout() {
        val home = tabRoots[0] as? HomeScreen
        home?.refreshSpeedDialLayout()
        val top = stack.lastOrNull()
        if (top is HomeScreen && top !== home) top.refreshSpeedDialLayout()
    }

    fun refreshHomeLayout() {
        val home = tabRoots[0] as? HomeScreen
        home?.refreshHomeLayout()
        val top = stack.lastOrNull()
        if (top is HomeScreen && top !== home) top.refreshHomeLayout()
    }

    fun onBlurSettingChanged(enabled: Boolean) {
        GlassLayout.animateBlur(enabled)
        applyNavGlassStyle()
        updateNavBarLayout()
        if (::nav.isInitialized) nav.refresh()
        if (::player.isInitialized) player.onBlurChanged()
        val live = LinkedHashSet<Screen>()
        tabRoots.forEach { if (it != null) live.add(it) }
        live.addAll(stack)
        live.forEach { it.onThemeChanged() }
    }

    /** Smoothly switches App-wide theme (Material <-> Framework7 v8 classic iOS Solid) across chrome, nav, mini bar, fonts & motion without altering full Now Playing artwork/controls. */
    fun refreshAppTheme() {
        Theme.transitionTo(this)
        Insets.setup(this)
        if (::content.isInitialized && content.width > 0 && content.height > 0) {
            content.pivotX = content.width * 0.5f
            content.pivotY = content.height * 0.5f
            content.springs.scale.snapTo(0.988f)
            content.springs.scale.animateTo(1f, Motion.spatialDefault)
        }
        applyNavGlassStyle()
        updateNavBarLayout()
        if (::nav.isInitialized) nav.refresh(animateTheme = true)
        if (::player.isInitialized) {
            player.recolor(animate = true)
            player.requestLayout()
        }
    }

    /** Smoothly switches bottom Tab Design (Default buttons-on-gradient <-> Floating dock) with zero layout jump. */
    fun refreshTabBarStyle() {
        val wantFloat = TabBarStyle.isFloating()
        if (::nav.isInitialized) {
            nav.setFloating(wantFloat, animate = true)
            applyNavGlassStyle(nav.floatProgress)
        } else {
            applyNavGlassStyle(if (wantFloat) 1f else 0f)
        }
    }

    private fun applyNavGlassStyle(floatProgressOverride: Float? = null) {
        if (!::navGlass.isInitialized) return
        val s = Theme.scheme
        val solP = Theme.appThemeP.coerceIn(0f, 1f)
        val grP = Theme.graphiteAppP.coerceIn(0f, 1f)
        val evP = Theme.everythingAppP.coerceIn(0f, 1f)
        val cleanP = (solP + grP).coerceIn(0f, 1f)
        val forceCoverFloat = isCoverCompact && !isLandscape
        val fp = if (forceCoverFloat) 1f else (floatProgressOverride ?: if (::nav.isInitialized) nav.floatProgress else if (TabBarStyle.isFloating()) 1f else 0f).coerceIn(0f, 1f)
        // Fade out the full-width gradient bar & blur before fp crosses 0.45 so the Floating capsule swaps to clean uniform blur with zero seam
        val barVis = (1f - fp / 0.45f).coerceIn(0f, 1f)
        navGlass.fadeEdge = 2
        navGlass.edgeFadeStrength = 1f
        navGlass.fadeProgress = barVis
        navGlass.topHairline = false
        navGlass.dotHairline = false
        navGlass.hairlineAlpha = 0f
        navGlass.tint = Theme.frostTint(s, if (s.dark) 0.34f else 0.22f)
        navGlass.captureEvenWhenTransparent = true
        navGlass.paused = false
        val baseTintA = lerp(0.90f, 0.88f, cleanP) * (1f - 0.04f * evP)
        navGlass.tintAlpha = baseTintA * barVis
        navGlass.invalidate()
    }

    override fun onPause() {
        supernovaOverlay?.onHostPause()
        try { unregisterReceiver(batteryReceiver) } catch (_: Throwable) { }
        super.onPause()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && ::root.isInitialized && supernovaOverlay == null) {
            Insets.setStatusBarHidden(this, isLandscape && Prefs.hideStatusBarLandscape)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val stamp = App.installStamp(this)
        val curVer = App.versionName(this)
        if (!Prefs.setupDone) {
            startActivity(Intent(this, SetupActivity::class.java).putExtra("skippable", false))
            finish()
            return
        }
        if (stamp != 0L && Prefs.lastSetupStamp != stamp) {
            val fromVer = Prefs.lastAppVersion.ifEmpty { "1.0.0" }
            startActivity(
                Intent(this, SetupActivity::class.java)
                    .putExtra("update_mode", true)
                    .putExtra("from_version", fromVer)
                    .putExtra("to_version", curVer)
            )
            finish()
            return
        }
        if (Prefs.lastAppVersion.isEmpty()) Prefs.lastAppVersion = curVer
        Theme.init(this)
        Player.restore()
        buildUi()
        back = BackDispatcher(this, { handleBack() }, { p -> previewBack(p) }, { cancelPreview() })
        Player.addListener(this)
        Theme.listeners.add(themeListener)
        onPlayerState(); onQueueChanged()
        ensureTick()
        if (intent?.getBooleanExtra("expand", false) == true) expandPlayer()
        App.main.postDelayed(autoUpdateRunnable, 2500L)
    }

    override fun onDestroy() {
        App.main.removeCallbacks(autoUpdateRunnable)
        supernovaOverlay?.dismiss()
        supernovaOverlay = null
        Theme.listeners.remove(themeListener)
        Player.removeListener(this)
        App.main.removeCallbacks(progressTick)
        super.onDestroy()
    }

    private fun buildUi() {
        val s = Theme.scheme
        Insets.setup(this)
        root = NothingCanvasFrame(this).apply { setBackgroundColor(s.surface) }
        content = FrameLayout(this)
        root.addView(content, flp(MATCH, MATCH))

        // Full-width bottom navigation bar: Material fading gradient or Solid (Apple Music) frosted translucent bar with top hairline
        navGlass = GlassLayout(this).apply {
            source = content; radius = 0f; rim = false
            clipChildren = false; clipToPadding = false
            // Expand Cover-Display 3-icon Floating Tab touch area beyond its visual pill (above, below into cutout pad, and right edge)
            var downHitNav = false
            setOnTouchListener { _, ev ->
                if (!isCoverCompact || isLandscape || !::nav.isInitialized || expand.value > 0.08f) return@setOnTouchListener false
                val inExpanded = ev.x >= nav.left - dp(4) && ev.y >= nav.top - dp(10)
                when (ev.actionMasked) {
                    android.view.MotionEvent.ACTION_DOWN -> {
                        downHitNav = inExpanded
                        inExpanded
                    }
                    android.view.MotionEvent.ACTION_UP -> {
                        val hit = downHitNav && ev.x >= nav.left - dp(8) && ev.y >= nav.top - dp(16)
                        downHitNav = false
                        if (hit) nav.selectNearestAt(ev.x - nav.left)
                        hit
                    }
                    android.view.MotionEvent.ACTION_CANCEL -> { downHitNav = false; false }
                    else -> downHitNav
                }
            }
        }
        applyNavGlassStyle()
        nav = NavBar(this, listOf(
            Triple("ホーム", Ic.HOME, Ic.HOME_O),
            Triple("検索", Ic.SEARCH, Ic.SEARCH),
            Triple("ライブラリ", Ic.LIBRARY, Ic.LIBRARY_O)
        )) { i -> switchTab(i) }.apply {
            onFloatProgress = { fp -> applyNavGlassStyle(fp) }
        }
        navGlass.addView(nav, flp(MATCH, WRAP, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL))
        root.addView(navGlass, flp(MATCH, WRAP, Gravity.BOTTOM))
        navGlass.addOnLayoutChangeListener { _, _, t, _, b, _, ot, _, ob ->
            if ((b - t) != (ob - ot) && ::player.isInitialized) player.requestLayout()
        }
        root.addOnLayoutChangeListener { _, l, t, r, b, ol, ot, orr, ob ->
            if ((r - l) != (orr - ol) || (b - t) != (ob - ot)) {
                updateNavBarLayout()
                if (::player.isInitialized) player.requestLayout()
            }
        }
        Insets.listen {
            updateNavBarLayout()
            if (::player.isInitialized) player.requestLayout()
        }

        // Unified morphing player (serves as BOTH mini pill at p=0 AND full player at p=1)
        player = PlayerView(this, this) { collapsePlayer() }
        player.setLandscape(isLandscape, animate = false)
        root.addView(player, flp(MATCH, MATCH))
        if (Player.current == null && !(isCoverCompact && !isLandscape)) player.visibility = View.GONE

        setContentView(root)
        applyOrientationPolicy()
        updateNavBarLayout()
        switchTab(0)
        root.post { applyExpand(expand.value) }
    }

    fun viewportSize(landOverride: Boolean = isLandscape): Pair<Int, Int> {
        val dm = resources.displayMetrics
        val rw = if (::root.isInitialized) root.width else 0
        val rh = if (::root.isInitialized) root.height else 0
        return app.soniva.ui.HigLayout.coherentViewportPx(rw, rh, dm.widthPixels, dm.heightPixels, landOverride)
    }

    private fun updateNavBarLayout(landOverride: Boolean = isLandscape) {
        if (!::navGlass.isInitialized || !::nav.isInitialized) return
        val land = landOverride
        val (w, h) = viewportSize(land)
        val coverCompact = !land && app.soniva.ui.HigLayout.isCoverCompact(w, h, Theme.density)
        nav.setCoverCompact(coverCompact, animate = false)
        val nlp = nav.layoutParams as FrameLayout.LayoutParams
        var needNavRelayout = false
        if (coverCompact) {
            // Cover display ALWAYS shows the left Mini Player (even when idle), keeping the right 3-icon Floating Tab anchored right
            val dock = app.soniva.ui.CoverBottomDockMath.compute(w, h, Insets.left, Insets.right, Insets.bottom, Theme.density, hasPlayer = true)
            val targetGravity = Gravity.BOTTOM or Gravity.START
            if (nlp.width != dock.tabW || nlp.height != dock.dockH || nlp.gravity != targetGravity || nlp.leftMargin != dock.tabL) {
                nlp.width = dock.tabW
                nlp.height = dock.dockH
                nlp.gravity = targetGravity
                nlp.leftMargin = dock.tabL
                nav.layoutParams = nlp
                needNavRelayout = true
            }
            val padT = dp(10) // extra 10dp top touch buffer above the 3-icon floating pill while keeping visual Y anchored at dockBottom
            val padB = dock.padB
            if (navGlass.paddingLeft != 0 || navGlass.paddingTop != padT || navGlass.paddingRight != 0 || navGlass.paddingBottom != padB) {
                navGlass.setPadding(0, padT, 0, padB)
                needNavRelayout = true
            }
            applyNavGlassStyle(1f)
        } else {
            val availW = (w - Insets.left - Insets.right).coerceAtLeast(dp(240))
            val traits = app.soniva.ui.HigLayout.traitsOf(this, root, land)
            // Keep identical bar width and vertical padding across Default <-> Floating so toggling Tab Design never jumps!
            val useRegularBar = land || traits.isRegularWidth
            nav.setSideBySide(false)
            val targetNavW = if (useRegularBar) minOf(availW, dp(460)) else MATCH
            val targetGravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            if (nlp.width != targetNavW || nlp.height != WRAP || nlp.gravity != targetGravity || nlp.leftMargin != 0) {
                nlp.width = targetNavW
                nlp.height = WRAP
                nlp.gravity = targetGravity
                nlp.leftMargin = 0
                nav.layoutParams = nlp
                needNavRelayout = true
            }
            val symH = if (land) maxOf(Insets.left, Insets.right) else 0
            val padL = if (land) symH else Insets.left
            val padT = dp(if (land) 6f else 12f)
            val padR = if (land) symH else Insets.right
            val padB = Insets.bottom + dp(if (land) 4 else 6)
            if (navGlass.paddingLeft != padL || navGlass.paddingTop != padT || navGlass.paddingRight != padR || navGlass.paddingBottom != padB) {
                navGlass.setPadding(padL, padT, padR, padB)
                needNavRelayout = true
            }
            applyNavGlassStyle()
        }
        if (needNavRelayout) {
            nav.requestLayout()
            navGlass.requestLayout()
        }
    }

    private fun syncScreenOrientation(scr: Screen?, land: Boolean = isLandscape) {
        val cover = !land && isCoverCompact
        if (scr == null || scr.view == null || (scr.lastOrientationLand == land && scr.lastCoverCompact == cover)) return
        scr.lastOrientationLand = land
        scr.lastCoverCompact = cover
        scr.onOrientationChanged(land)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (!::root.isInitialized) return
        val land = Prefs.landscapeEnabled && app.soniva.ui.HigLayout.isWideLandscape(newConfig, resources.displayMetrics)
        GlassLayout.suspendCapturesFor(340L)
        Insets.setup(this)
        Insets.syncForOrientation(this, land, Prefs.hideStatusBarLandscape)
        updateNavBarLayout(land)
        if (::player.isInitialized) player.setLandscape(land, animate = expand.value > 0.08f)
        // Only relayout the currently visible top screen (defer hidden tabs & behind-player screen until shown!)
        if (expand.target <= 0.5f) {
            syncScreenOrientation(stack.lastOrNull(), land)
        }
        root.post {
            updateNavBarLayout()
            if (expand.target <= 0.5f) {
                syncScreenOrientation(stack.lastOrNull(), isLandscape)
                (stack.lastOrNull() as? app.soniva.screens.SettingsScreen)?.onPostRotationLayout()
            }
        }
    }

    // ---------------------------------------------------------------- navigation

    private fun rootFor(i: Int): Screen = tabRoots[i] ?: when (i) { 0 -> HomeScreen(this); 1 -> SearchScreen(this); else -> LibraryScreen(this) }.also { tabRoots[i] = it }

    private fun rebuildAllRootTabs() {
        val oldRoot = stack.firstOrNull()
        for (i in tabRoots.indices) {
            if (tabRoots[i] !== oldRoot) tabRoots[i]?.onDestroy()
            tabRoots[i] = null
        }
        if (oldRoot != null) {
            val fresh = rootFor(tab)
            val oldV = oldRoot.view
            val newV = fresh.ensureView()
            val idx = if (oldV != null) content.indexOfChild(oldV) else -1
            if (oldV != null) content.removeView(oldV)
            oldRoot.onDestroy()
            stack[0] = fresh
            if (stack.size > 1) newV.visibility = View.INVISIBLE
            if (idx >= 0) content.addView(newV, idx, flp(MATCH, MATCH)) else content.addView(newV, 0, flp(MATCH, MATCH))
            if (stack.size == 1) fresh.onShown()
        }
    }

    /** Rebuilds ALL 3 root tabs (Home, Search, Library) including the live stack[0] root after login/logout/switch. */
    fun reloadAccountTabs() {
        rebuildAllRootTabs()
        Player.syncLikedIds()
        if (::player.isInitialized) player.onPlayerState()
    }

    /** Refreshes LibraryScreen's playlists tab immediately or on next visit after creating/editing a playlist or setlist. */
    fun notifyPlaylistsChanged() {
        val lib = tabRoots[2] as? LibraryScreen
        lib?.onPlaylistsChanged()
        val top = stack.lastOrNull() as? LibraryScreen
        if (top != null && top !== lib) top.onPlaylistsChanged()
    }

    /** Refreshes HomeScreen's pinned playlists/setlists section immediately above Speed Dial. */
    fun notifyPinnedChanged() {
        val home = tabRoots[0] as? HomeScreen
        home?.refreshPinned(animate = true)
        val top = stack.lastOrNull() as? HomeScreen
        if (top != null && top !== home) top.refreshPinned(animate = true)
    }

    /** Rebuilds root tabs & updates player source chip when service mode or source-chip setting changes. */
    fun onServiceModeChanged() {
        if (::player.isInitialized) player.refreshSourceChip()
        rebuildAllRootTabs()
    }

    /** Switches active service (YTM <-> SoundCloud) across live screens in Mode Switch mode. */
    fun setActiveService(svc: Int) {
        if (Prefs.activeService == svc) return
        Prefs.activeService = svc
        val live = LinkedHashSet<Screen>()
        tabRoots.forEach { if (it != null) live.add(it) }
        live.addAll(stack)
        live.forEach { it.onServiceChanged() }
    }

    fun switchTab(i: Int) {
        if (i == tab && stack.isNotEmpty()) {
            if (stack.size > 1) { while (stack.size > 1) popInternal(animate = stack.size == 2) }
            else {
                stack.last().view?.let { v ->
                    v.visibility = View.VISIBLE
                    v.alpha = 1f
                    v.translationX = 0f; v.translationY = 0f
                    v.scaleX = 1f; v.scaleY = 1f
                }
                stack.last().scrollToTop()
            }
            return
        }
        val prevStack = stack.toList()
        val old = prevStack.lastOrNull()
        stack.clear()
        tab = i
        val scr = rootFor(i)
        stack.add(scr)
        val v = scr.ensureView()
        syncScreenOrientation(scr)
        // Destroy & detach any abandoned non-root screens left underneath `old`
        prevStack.forEach { s ->
            if (s !== old && s !== scr) {
                s.view?.let { sv -> if (sv !== v) content.removeView(sv) }
                if (tabRoots.none { it === s }) s.onDestroy()
            }
        }
        // Reset ALL transform & visibility state (pushed screens set underlying root tab to INVISIBLE + shifted!)
        v.visibility = View.VISIBLE
        v.scaleX = 1f; v.scaleY = 1f
        v.springs.tx.snapTo(0f); v.translationX = 0f
        (v.parent as? ViewGroup)?.removeView(v)
        content.addView(v, flp(MATCH, MATCH))
        val solidAnim = AppTheme.isSolid()
        val grAnim = AppTheme.isGraphite()
        val evAnim = AppTheme.isEverything()
        v.alpha = 0f; v.springs.alpha.snapTo(0f); v.springs.alpha.animateTo(1f, if (solidAnim || grAnim || evAnim) Motion.effectsFast else Motion.effectsDefault)
        when {
            solidAnim -> { v.springs.ty.snapTo(0f); v.translationY = 0f }
            grAnim -> { v.springs.ty.snapTo(dpf(6f)); v.springs.ty.animateTo(0f, Motion.spatialFast) }
            evAnim -> { v.springs.ty.snapTo(dpf(10f)); v.springs.ty.animateTo(0f, Motion.spatialFast) }
            else -> { v.springs.ty.snapTo(dpf(24f)); v.springs.ty.animateTo(0f, Motion.spatialDefault) }
        }
        old?.view?.let { ov ->
            if (ov !== v) {
                val destroyOld = tabRoots.none { it === old }
                ov.springs.alpha.animateTo(0f, Motion.effectsFast) {
                    if (stack.none { it.view === ov }) content.removeView(ov)
                    if (destroyOld && stack.none { it === old }) old.onDestroy()
                }
            }
        }
        if (nav.selected != i) nav.select(i, false)
        updateChromeForTopScreen()
        scr.onShown()
        GlassLayout.markAllDirty()
        updateBack()
    }

    val isFullScreenOverlay: Boolean
        get() = stack.lastOrNull() is MixEditorScreen

    private fun updateChromeForTopScreen() {
        if (!::navGlass.isInitialized || !::player.isInitialized) return
        val full = isFullScreenOverlay
        if (full) {
            navGlass.visibility = View.GONE
            navGlass.paused = true
            player.visibility = View.GONE
        } else {
            navGlass.visibility = View.VISIBLE
            applyExpand(expand.value)
            player.visibility = if (Player.current != null || (isCoverCompact && !isLandscape)) View.VISIBLE else View.GONE
            if (isCoverCompact && !isLandscape) updateNavBarLayout()
        }
    }

    fun push(scr: Screen) {
        val top = stack.lastOrNull()
        stack.add(scr)
        val v = scr.ensureView()
        content.addView(v, flp(MATCH, MATCH))
        val w = root.width.toFloat().coerceAtLeast(1f)
        val h = root.height.toFloat().coerceAtLeast(1f)
        val solidAnim = AppTheme.isSolid()
        val grAnim = AppTheme.isGraphite()
        val evAnim = AppTheme.isEverything()
        if (scr is MixEditorScreen || scr is AppDrawerScreen) {
            v.springs.ty.snapTo(h * 0.22f); v.springs.ty.animateTo(0f, Motion.liquid)
            v.alpha = 0f; v.springs.alpha.snapTo(0f); v.springs.alpha.animateTo(1f, Motion.effectsDefault)
            top?.view?.let { it.springs.alpha.animateTo(0f, Motion.effectsSlow) { if (stack.lastOrNull() !== top) it.visibility = View.INVISIBLE } }
        } else if (solidAnim) {
            v.springs.tx.snapTo(w * 0.72f); v.springs.tx.animateTo(0f, Motion.liquid)
            v.alpha = 0f; v.springs.alpha.snapTo(0f); v.springs.alpha.animateTo(1f, Motion.effectsFast)
            top?.view?.let { it.springs.tx.animateTo(-w * 0.20f, Motion.liquid); it.springs.alpha.animateTo(0f, Motion.effectsDefault) { if (stack.lastOrNull() !== top) it.visibility = View.INVISIBLE } }
        } else if (grAnim) {
            v.springs.tx.snapTo(w * 0.18f); v.springs.tx.animateTo(0f, Motion.spatialFast)
            v.springs.scale.snapTo(0.985f); v.springs.scale.animateTo(1f, Motion.spatialFast)
            v.alpha = 0f; v.springs.alpha.snapTo(0f); v.springs.alpha.animateTo(1f, Motion.effectsFast)
            top?.view?.let { it.springs.tx.animateTo(-w * 0.06f, Motion.spatialFast); it.springs.alpha.animateTo(0f, Motion.effectsFast) { if (stack.lastOrNull() !== top) it.visibility = View.INVISIBLE } }
        } else if (evAnim) {
            v.springs.tx.snapTo(w * 0.16f); v.springs.tx.animateTo(0f, Motion.spatialFast)
            v.springs.scale.snapTo(0.97f); v.springs.scale.animateTo(1f, Motion.spatialFast)
            v.alpha = 0f; v.springs.alpha.snapTo(0f); v.springs.alpha.animateTo(1f, Motion.effectsFast)
            top?.view?.let { it.springs.tx.animateTo(-w * 0.06f, Motion.spatialFast); it.springs.alpha.animateTo(0f, Motion.effectsFast) { if (stack.lastOrNull() !== top) it.visibility = View.INVISIBLE } }
        } else {
            v.springs.tx.snapTo(w * 0.25f); v.springs.tx.animateTo(0f, Motion.spatialDefault)
            v.alpha = 0f; v.springs.alpha.snapTo(0f); v.springs.alpha.animateTo(1f, Motion.effectsDefault)
            top?.view?.let { it.springs.tx.animateTo(-w * 0.08f, Motion.spatialDefault); it.springs.alpha.animateTo(0f, Motion.effectsSlow) { if (stack.lastOrNull() !== top) it.visibility = View.INVISIBLE } }
        }
        updateChromeForTopScreen()
        scr.onShown()
        GlassLayout.markAllDirty()
        updateBack()
    }

    fun pop() { popInternal(true) }

    private fun popInternal(animate: Boolean) {
        if (stack.size <= 1) return
        val top = stack.removeAt(stack.size - 1)
        val under = stack.last()
        syncScreenOrientation(under)
        val w = root.width.toFloat()
        val h = root.height.toFloat().coerceAtLeast(1f)
        val solidAnim = AppTheme.isSolid()
        under.view?.let { u ->
            u.visibility = View.VISIBLE
            u.springs.tx.animateTo(0f, if (solidAnim) Motion.liquid else Motion.spatialDefault)
            u.springs.alpha.animateTo(1f, Motion.effectsDefault)
            u.scaleX = 1f; u.scaleY = 1f
        }
        top.view?.let { tv ->
            if (animate) {
                if (top is MixEditorScreen || top is AppDrawerScreen) tv.springs.ty.animateTo(h * 0.26f, Motion.spatialFast)
                else tv.springs.tx.animateTo(w * if (solidAnim) 0.72f else 0.3f, if (solidAnim) Motion.liquid else Motion.spatialDefault)
                tv.springs.alpha.animateTo(0f, Motion.effectsFast) { content.removeView(tv) }
            } else content.removeView(tv)
        }
        top.onDestroy()
        updateChromeForTopScreen()
        under.onShown()
        GlassLayout.markAllDirty()
        updateBack()
    }

    internal fun homeScreenOrNull(): HomeScreen? = tabRoots[0] as? HomeScreen

    internal fun navGlassView(): View = navGlass

    internal fun navBarView(): NavBar = nav

    /** Silently switches directly to the live Home tab under the opaque supernova blackout so Home can reassemble seamlessly. */
    internal fun prepareSupernovaHomeTransfer() {
        if (!::root.isInitialized) return
        if (menuLayer != null) closeMenu()
        if (expand.value > 0.001f || expand.target > 0.001f) {
            expand.snapTo(0f)
            applyExpand(0f)
        }
        player.hiddenForSupernova = false
        nav.hideContentForSupernova = false
        nav.invalidate()
        navGlass.alpha = 1f
        val home = rootFor(0)
        val prevStack = stack.toList()
        stack.clear()
        tab = 0
        stack.add(home)
        val hv = home.ensureView()
        syncScreenOrientation(home)
        prevStack.forEach { s ->
            if (s !== home) {
                s.view?.let { sv -> if (sv !== hv) content.removeView(sv) }
                if (tabRoots.none { it === s }) s.onDestroy()
            }
        }
        hv.visibility = View.VISIBLE
        hv.alpha = 1f
        hv.scaleX = 1f
        hv.scaleY = 1f
        hv.springs.tx.snapTo(0f); hv.translationX = 0f
        hv.springs.ty.snapTo(0f); hv.translationY = 0f
        hv.springs.alpha.snapTo(1f)
        (hv.parent as? ViewGroup)?.removeView(hv)
        content.addView(hv, flp(MATCH, MATCH))
        if (nav.selected != 0) nav.select(0, false)
        updateChromeForTopScreen()
        home.onShown()
        val cw = content.width
        val ch = content.height
        if (cw > 0 && ch > 0) {
            hv.measure(
                View.MeasureSpec.makeMeasureSpec(cw, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(ch, View.MeasureSpec.EXACTLY),
            )
            hv.layout(0, 0, cw, ch)
        }
        navGlass.forceCaptureNow()
        (home as? app.soniva.screens.ScrollScreen)?.topBar?.forceCaptureNow()
        GlassLayout.markAllDirty()
        updateBack()
    }

    private fun previewBack(p: Float) {
        if (supernovaOverlay != null || menuLayer != null || expand.target > 0.5f) return
        val v = stack.lastOrNull()?.view ?: return
        if (stack.size <= 1) return
        val sc = 1f - 0.1f * p
        v.scaleX = sc; v.scaleY = sc
        v.translationX = dpf(24f) * p
        stack[stack.size - 2].view?.let { it.visibility = View.VISIBLE; it.alpha = p }
    }

    private fun cancelPreview() {
        val v = stack.lastOrNull()?.view ?: return
        v.springs.tx.animateTo(0f); v.animate().scaleX(1f).scaleY(1f).setDuration(200).start()
        if (stack.size > 1) stack[stack.size - 2].view?.let { it.springs.alpha.animateTo(0f) }
    }

    fun updateBack() {
        if (!::back.isInitialized) return
        back.setEnabled(supernovaOverlay != null || menuLayer != null || expand.target > 0.5f || stack.size > 1 || tab != 0 || LauncherMode.isDefaultHome(this))
    }

    private fun handleBack(): Boolean {
        when {
            supernovaOverlay != null -> supernovaOverlay?.requestClose()
            menuLayer != null -> closeMenu()
            player.handleBack() -> {}
            expand.target > 0.5f -> collapsePlayer()
            stack.lastOrNull()?.handleBack() == true -> {}
            stack.size > 1 -> pop()
            tab != 0 -> switchTab(0)
            LauncherMode.isDefaultHome(this) -> return true
            else -> return false
        }
        return true
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() { if (!handleBack()) super.onBackPressed() }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_PICK_LRC) { handlePickLrcResult(resultCode, data); return }
        if (requestCode == REQ_PICK_AUDIO) { handlePickAudioResult(resultCode, data); return }
        AccountUi.handleResult(this, requestCode, resultCode, data)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_PERM_AUDIO) {
            val cb = pendingPermDone
            pendingPermDone = null
            val ok = grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED
            if (!ok) snack("ストレージ権限が許可されませんでした（「ファイルを追加」から個別に選択できます）")
            cb?.invoke(ok)
        }
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        if (intent?.hasCategory(Intent.CATEGORY_HOME) == true) {
            if (menuLayer != null) closeMenu()
            if (expand.target > 0.5f) collapsePlayer()
            if (stack.size > 1) { while (stack.size > 1) popInternal(animate = stack.size == 2) }
            if (tab != 0) switchTab(0)
            return
        }
        if (Player.current != null) expandPlayer()
    }

    fun applyArtworkSeed(thumbUrl: String?, bmp: android.graphics.Bitmap?) {
        if (bmp == null || bmp.isRecycled) return
        if (thumbUrl != null && thumbUrl == seedForThumb) return
        seedForThumb = thumbUrl
        App.bg({ ColorMath.seedFromBitmap(bmp) }) { r ->
            r.getOrNull()?.let { seed -> Theme.setAdaptiveSeed(this, seed) }
        }
    }

    fun clearArtworkSeed() {
        if (seedForThumb == null && Theme.adaptiveSeed == null) return
        seedForThumb = null
        Theme.setAdaptiveSeed(this, null)
    }

    private fun applyLiveTheme() {
        if (!::root.isInitialized) return
        val s = Theme.scheme
        root.setBackgroundColor(s.surface)
        root.invalidate()
        applyNavGlassStyle()
        updateNavBarLayout()
        nav.refresh()
        player.recolor(animate = true)
        Snack.refreshTheme()
        val live = LinkedHashSet<Screen>()
        tabRoots.forEach { if (it != null) live.add(it) }
        live.addAll(stack)
        live.forEach { it.onThemeChanged() }
        GlassLayout.markAllDirty()
    }

    fun recreateUi() {
        Theme.init(this)
        for (i in tabRoots.indices) tabRoots[i]?.onDestroy()
        tabRoots.fill(null); stack.clear(); menuLayer = null
        Player.removeListener(player)
        buildUi()
        onPlayerState(); onQueueChanged()
    }

    fun snack(msg: String) = Snack.show(root, msg)
    fun snackEffectApply(label: String, delayMs: Long) = Snack.showEffectApply(root, label, delayMs)

    // ---------------------------------------------------------------- item actions

    override fun open(item: Item, context: List<Song>?, index: Int) {
        when (item) {
            is Song -> if (context != null && context.size > 1) Player.playQueue(context, index, "") else Player.playRadio(item)
            is Album -> push(BrowseScreen(this, item.browseId, null, item.title, item.thumb))
            is Playlist -> {
                val mixId = item.watchPlaylistId
                if (item.isMix && mixId != null) Player.playPlaylistId(mixId, null, item.title)
                else push(BrowseScreen(this, item.browseId, null, item.title, item.thumb))
            }
            is Artist -> push(BrowseScreen(this, item.browseId, null, item.title, item.thumb))
            is Category -> push(BrowseScreen(this, item.browseId, item.params, item.title, null))
        }
    }

    fun openArtist(id: String, name: String) = push(BrowseScreen(this, id, null, name, null))
    fun openAlbum(id: String, name: String) = push(BrowseScreen(this, id, null, name, null))

    fun openSearch(q: String) {
        if (q.isBlank()) return
        switchTab(1)
        (rootFor(1) as? SearchScreen)?.searchFor(q)
    }

    /** Opens a specific tapped [artistRef] directly (used by scrolling multi-artist hit-testing in PlayerView). */
    fun openSpecificArtist(song: Song, artistRef: Ref) {
        val id = artistRef.id?.trim().orEmpty()
        if (id.isNotEmpty()) {
            collapsePlayer()
            openArtist(id, artistRef.name)
            return
        }
        val name = artistRef.name.trim()
        if (name.isEmpty()) { openArtistForSong(song); return }
        if (SoundCloud.isTrack(song.videoId) || ServicePolicy.effectiveBrowseService() == ServicePolicy.SVC_SC) {
            collapsePlayer()
            openSearch(name)
            return
        }
        App.bg({
            YTM.search(name, "EgWKAQIgAWoKEAkQChAFEAMQBA==").items.filterIsInstance<Artist>().firstOrNull { it.browseId.isNotBlank() }
        }) { r ->
            val hit = r.getOrNull()
            collapsePlayer()
            if (hit != null) openArtist(hit.browseId, hit.title) else openSearch(name)
        }
    }

    /** Opens the Artist screen for [song] (with bottom-sheet picker for multi-artist tracks, and search fallback if browseId is missing). */
    fun openArtistForSong(song: Song) {
        val linked = song.artists.filter { !it.id.isNullOrBlank() }
        if (linked.size == 1) {
            collapsePlayer()
            openArtist(linked[0].id!!, linked[0].name)
            return
        }
        if (linked.size > 1) {
            val s = Theme.scheme
            var dlg: M3Dialog? = null
            val col = vbox()
            linked.forEach { a ->
                val row = hbox(Gravity.CENTER_VERTICAL) {
                    bgd = shape(s.surfaceContainer, Shape.L)
                    setPadding(dp(14), dp(12), dp(12), dp(12))
                    addView(View(this@MainActivity).apply { bgd = IconDrawable(Ic.ARTIST, s.primary) }, lp(dp(22), dp(22), r = dp(12)))
                    addView(text(a.name, Type.TitleMedium, s.onSurface, 1), lp(0, WRAP, 1f))
                    addView(View(this@MainActivity).apply { bgd = IconDrawable(Ic.CHEVRON_RIGHT, s.onSurfaceVariant) }, lp(dp(18), dp(18)))
                    setOnClickListener {
                        dlg?.dismiss()
                        collapsePlayer()
                        openArtist(a.id!!, a.name)
                    }
                    Press.attach(this, 0.97f)
                }
                col.addView(row, lp(MATCH, WRAP, b = dp(6)))
            }
            dlg = M3Dialog(this).asBottomSheet().title("アーティストを選択")
                .view(col)
                .button("閉じる") { it.dismiss() }
                .show()
            return
        }
        val name = song.artists.firstOrNull()?.name?.trim().orEmpty().ifEmpty { song.artistText.substringBefore(",").trim() }
        if (name.isEmpty()) return
        if (SoundCloud.isTrack(song.videoId) || ServicePolicy.effectiveBrowseService() == ServicePolicy.SVC_SC) {
            collapsePlayer()
            openSearch(name)
            return
        }
        App.bg({
            YTM.search(name, "EgWKAQIgAWoKEAkQChAFEAMQBA==").items.filterIsInstance<Artist>().firstOrNull { it.browseId.isNotBlank() }
        }) { r ->
            val hit = r.getOrNull()
            collapsePlayer()
            if (hit != null) openArtist(hit.browseId, hit.title) else openSearch(name)
        }
    }

    override fun more(item: Item) {
        val actions = ArrayList<Triple<String, String, () -> Unit>>()
        when (item) {
            is Song -> {
                val isSc = SoundCloud.isTrack(item.videoId)
                val isLocal = LocalMusic.isLocal(item.videoId)
                actions.add(Triple(Ic.PLAY_NEXT, "次に再生") { Player.playNext(item); snack("次に再生します") })
                actions.add(Triple(Ic.QUEUE, "キューに追加") { Player.addToQueue(item); snack("キューに追加しました") })
                if (!isLocal) {
                    actions.add(Triple(Ic.RADIO, "ラジオを開始") { Player.playRadio(item) })
                }
                if (!isSc && !isLocal) {
                    item.artists.firstOrNull { it.id != null }?.let { a -> actions.add(Triple(Ic.ARTIST, "アーティストへ移動") { collapsePlayer(); openArtist(a.id!!, a.name) }) }
                    item.album?.let { alb -> alb.id?.let { id -> actions.add(Triple(Ic.ALBUM, "アルバムへ移動") { collapsePlayer(); openAlbum(id, alb.name) }) } }
                } else if (isLocal && item.artistText.isNotBlank()) {
                    actions.add(Triple(Ic.ARTIST, "アーティストを検索") { collapsePlayer(); openArtistForSong(item) })
                }
                if (!isLocal) {
                    val liked = Player.likedIds.contains(item.videoId)
                    actions.add(Triple(if (liked) Ic.FAV else Ic.FAV_O, if (liked) "高評価を取り消す" else "高く評価") { like(item, !liked) })
                }
                actions.add(Triple(Ic.EQUALIZER, "セットリストに追加") { showAddToSetlistDialog(item) })
                if (!isSc && !isLocal && Prefs.loggedIn) {
                    actions.add(Triple(Ic.PLAYLIST_ADD, "プレイリストに追加") { showAddToPlaylistDialog(item) })
                    val pid = item.playlistId; val svid = item.setVideoId
                    if (!pid.isNullOrEmpty() && !svid.isNullOrEmpty()) {
                        actions.add(Triple(Ic.DELETE, "プレイリストから削除") { removeFromPlaylist(pid, item.videoId, svid) })
                    }
                }
                if (LocalLyricsStore.has(item.videoId)) {
                    actions.add(Triple(Ic.LYRICS, "ローカル歌詞 (.lrc) を変更") { pickLocalLrcFor(item) })
                    actions.add(Triple(Ic.DELETE, "ローカル歌詞を削除") { clearLocalLrcFor(item) })
                } else {
                    actions.add(Triple(Ic.LYRICS, "ローカル歌詞 (.lrc) を読み込む") { pickLocalLrcFor(item) })
                }
                actions.add(Triple(Ic.SHARE, "共有") { shareSong(item) })
            }
            is Album, is Playlist -> {
                val pid = (item as? Album)?.playlistId ?: (item as? Playlist)?.watchPlaylistId ?: (item as? Playlist)?.browseId?.removePrefix("VL")
                if (pid != null) {
                    actions.add(Triple(Ic.PLAY, "再生") { Player.playPlaylistId(pid, null, item.title) })
                    actions.add(Triple(Ic.SHUFFLE, "シャッフル再生") { Player.playPlaylistId(pid, "wAEB8gECGAE%3D", item.title) })
                }
                if (item is Playlist) {
                    val pinnedItem = PinnedItem.fromPlaylist(item)
                    val pinned = PinnedStore.isPinned(pinnedItem.id)
                    actions.add(Triple(Ic.PIN, if (pinned) "ホームのピン留めを解除" else "ホームにピン留め") {
                        val now = PinnedStore.toggle(pinnedItem)
                        notifyPinnedChanged()
                        snack(if (now) "ホームにピン留めしました" else "ピン留めを解除しました")
                    })
                }
                actions.add(Triple(Ic.CHEVRON_RIGHT, "開く") { open(item) })
                val id = (item as? Album)?.browseId ?: (item as Playlist).browseId
                val url = if (item is Playlist && SoundCloud.isPlaylist(id)) "https://soundcloud.com" else "https://music.youtube.com/browse/$id"
                actions.add(Triple(Ic.SHARE, "共有") {
                    openCustomShareSheet(
                        title = item.title,
                        subtitle = item.subtitle.ifEmpty { if (item is Album) "アルバム" else "プレイリスト" },
                        thumb = item.thumb,
                        badge = if (item is Album) "アルバム" else "プレイリスト",
                        song = null,
                        fixedUrl = url,
                    )
                })
                if (item is Playlist && Prefs.loggedIn && !SoundCloud.isPlaylist(item.browseId) && !item.isMix && pid != null && pid != "LM" && pid != "SE") {
                    actions.add(Triple(Ic.DELETE, "プレイリストを削除") {
                        confirmDeletePlaylistDouble(item.title, isSetlist = false) {
                            App.bg({ YTM.deletePlaylist(pid) }) { r ->
                                r.onSuccess {
                                    PinnedStore.unpin("pl:$pid")
                                    notifyPlaylistsChanged()
                                    notifyPinnedChanged()
                                    snack("「${item.title}」を削除しました")
                                }
                                r.onFailure { snack("削除に失敗しました: ${it.message}") }
                            }
                        }
                    })
                }
            }
            else -> { open(item); return }
        }
        showMenu(item, actions)
    }

    /** Opens the 3-dot bottom sheet for a user-created Setlist (Play Mix, Edit, Pin to Home, Delete with double warning). */
    fun moreSetlist(sl: Setlist) {
        val pinItem = PinnedItem.fromSetlist(sl)
        val pinned = PinnedStore.isPinned(pinItem.id)
        val actions = listOf(
            Triple(Ic.PLAY, "Mix 再生") {
                if (sl.songs.isEmpty()) snack("先に曲を追加してください") else Player.playSetlist(sl, 0)
            },
            Triple(Ic.EQUALIZER, "開く・Mix を編集") { push(SetlistScreen(this, sl.id)) },
            Triple(Ic.PIN, if (pinned) "ホームのピン留めを解除" else "ホームにピン留め") {
                val now = PinnedStore.toggle(pinItem)
                notifyPinnedChanged()
                snack(if (now) "ホームにピン留めしました" else "ピン留めを解除しました")
            },
            Triple(Ic.DELETE, "セットリストを削除") {
                confirmDeletePlaylistDouble(sl.title, isSetlist = true) {
                    SetlistStore.delete(sl.id)
                    PinnedStore.unpin("sl:${sl.id}")
                    notifyPlaylistsChanged()
                    notifyPinnedChanged()
                    snack("「${sl.title}」を削除しました")
                }
            }
        )
        showMenu(Playlist(sl.id, sl.title, "セットリスト • ${sl.songs.size}曲", sl.thumb), actions)
    }

    /** Two-step double warning confirmation before permanently deleting a Playlist or Setlist. */
    fun confirmDeletePlaylistDouble(title: String, isSetlist: Boolean, onConfirmed: () -> Unit) {
        val kind = if (isSetlist) "セットリスト" else "プレイリスト"
        M3Dialog(this).icon(Ic.DELETE).title("${kind}を削除")
            .message("「$title」を削除しますか？")
            .button("キャンセル") { it.dismiss() }
            .button("次へ（削除）", true) { d1 ->
                d1.dismiss()
                val warn2 = if (isSetlist) {
                    "本当に「$title」を完全に削除しますか？\n作成した曲間の Mix 設定もすべて失われ、元に戻せません。"
                } else {
                    "本当に「$title」を完全に削除しますか？\nYouTube Music アカウントからも完全に削除され、元に戻せません。"
                }
                M3Dialog(this).icon(Ic.DELETE).title("最終確認：完全に削除")
                    .message(warn2)
                    .button("キャンセル") { it.dismiss() }
                    .button("完全に削除", true) { d2 ->
                        d2.dismiss()
                        onConfirmed()
                    }.show()
            }.show()
    }

    fun like(song: Song, like: Boolean) {
        if (LocalMusic.isLocal(song.videoId)) {
            snack("エラー: ローカル曲は高く評価できません")
            return
        }
        val isSc = SoundCloud.isTrack(song.videoId)
        if (isSc && !Prefs.scLoggedIn) {
            snack("エラー: 高く評価するには SoundCloud にログインしてください")
            return
        }
        if (!isSc && !Prefs.loggedIn) {
            snack("エラー: 高く評価するには YouTube Music にログインしてください")
            return
        }
        if (like) Player.likedIds.add(song.videoId) else Player.likedIds.remove(song.videoId)
        player.refreshLike()
        App.bg({
            if (isSc) SoundCloud.like(SoundCloud.trackId(song.videoId), like)
            else YTM.like(song.videoId, like)
        }) { r ->
            r.onSuccess { snack(if (like) "高く評価しました" else "高評価を取り消しました") }
            r.onFailure {
                // Roll back optimistic state if YouTube/SoundCloud rejected the request
                if (like) Player.likedIds.remove(song.videoId) else Player.likedIds.add(song.videoId)
                player.refreshLike()
                snack("操作に失敗しました: ${it.message}")
            }
        }
    }

    fun showCreatePlaylistDialog(initialSong: Song? = null, onCreated: (() -> Unit)? = null) {
        val s = Theme.scheme
        val titleIn = M3Dialog.input(this, "プレイリスト名", false)
        val descIn = M3Dialog.input(this, "説明（任意）", false)
        var privacyIdx = 0
        val privacies = listOf("非公開" to "PRIVATE", "限定公開" to "UNLISTED", "公開" to "PUBLIC")
        val body = vbox {
            if (initialSong != null) {
                addView(hbox(Gravity.CENTER_VERTICAL) {
                    bgd = shape(s.surfaceContainerHighest, Shape.L)
                    setPadding(dp(10), dp(8), dp(12), dp(8))
                    val art = ArtView(this@MainActivity).apply { radiusDp = Shape.S; placeholderIcon = Ic.NOTE }
                    addView(art, lp(dp(38), dp(38), r = dp(10)))
                    art.load(initialSong.thumb, dp(80))
                    addView(vbox {
                        addView(text(initialSong.title, Type.TitleSmall, s.onSurface, 1))
                        addView(text(initialSong.artistText.ifEmpty { "この曲を追加します" }, Type.BodySmall, s.onSurfaceVariant, 1))
                    }, lp(0, WRAP, 1f))
                }, lp(MATCH, WRAP, b = dp(12)))
            }
            addView(titleIn, lp(MATCH, WRAP, b = dp(10)))
            addView(descIn, lp(MATCH, WRAP, b = dp(12)))
            addView(text("公開設定", Type.LabelLarge, s.onSurfaceVariant), lp(l = dp(4), b = dp(8)))
            addView(app.soniva.ui.ConnectedGroup(this@MainActivity, privacies.map { it.first to null }, 0) { privacyIdx = it })
        }
        M3Dialog(this).asBottomSheet().title("新しいプレイリスト").view(body)
            .button("キャンセル") { it.dismiss() }
            .button("作成", true) { d ->
                val name = titleIn.text.toString().trim()
                if (name.isEmpty()) { snack("タイトルを入力してください"); return@button }
                d.dismiss()
                val vids = if (initialSong != null) listOf(initialSong.videoId) else emptyList()
                App.bg({ YTM.createPlaylist(name, descIn.text.toString(), privacies[privacyIdx].second, vids, initialSong?.thumb) }) { r ->
                    r.onSuccess {
                        snack(if (initialSong != null) "「$name」を作成して追加しました" else "「$name」を作成しました")
                        notifyPlaylistsChanged()
                        onCreated?.invoke()
                    }
                    r.onFailure { snack("作成に失敗しました: ${it.message}") }
                }
            }.show()
    }

    fun showCreateSetlistDialog(initialSong: Song? = null, onCreated: ((Setlist) -> Unit)? = null) {
        val s = Theme.scheme
        val titleIn = M3Dialog.input(this, "セットリスト名（例: ドライブ Mix）", false)
        val body = vbox {
            if (initialSong != null) {
                addView(hbox(Gravity.CENTER_VERTICAL) {
                    bgd = shape(s.surfaceContainerHighest, Shape.L)
                    setPadding(dp(10), dp(8), dp(12), dp(8))
                    val art = ArtView(this@MainActivity).apply { radiusDp = Shape.S; placeholderIcon = Ic.NOTE }
                    addView(art, lp(dp(38), dp(38), r = dp(10)))
                    art.load(initialSong.thumb, dp(80))
                    addView(vbox {
                        addView(text(initialSong.title, Type.TitleSmall, s.onSurface, 1))
                        addView(text(initialSong.artistText.ifEmpty { "この曲を追加します" }, Type.BodySmall, s.onSurfaceVariant, 1))
                    }, lp(0, WRAP, 1f))
                }, lp(MATCH, WRAP, b = dp(12)))
            }
            addView(titleIn, lp(MATCH, WRAP, b = dp(6)))
            addView(text("YouTube Music と SoundCloud の曲を混ぜて、曲ごとのつなぎ（Mix）を自由に編集できます。", Type.BodySmall, s.onSurfaceVariant), lp(l = dp(4), r = dp(4)))
        }
        M3Dialog(this).asBottomSheet().title("新しいセットリスト").view(body)
            .button("キャンセル") { it.dismiss() }
            .button("作成", true) { d ->
                val name = titleIn.text.toString().trim()
                if (name.isEmpty()) { snack("セットリスト名を入力してください"); return@button }
                d.dismiss()
                val sl = SetlistStore.create(name, if (initialSong != null) listOf(initialSong) else emptyList())
                notifyPlaylistsChanged()
                if (initialSong != null) {
                    snack("「$name」を作成して追加しました")
                    onCreated?.invoke(sl)
                } else {
                    snack("「$name」を作成しました")
                    onCreated?.invoke(sl)
                    if (expand.value > 0.2f) collapsePlayer()
                    push(SetlistScreen(this, sl.id))
                }
            }.show()
    }

    fun showAddToSetlistDialog(song: Song) {
        val s = Theme.scheme
        val col = vbox()
        col.addView(hbox(Gravity.CENTER_VERTICAL) {
            bgd = shape(s.surfaceContainerHighest, Shape.L)
            setPadding(dp(10), dp(8), dp(12), dp(8))
            val art = ArtView(this@MainActivity).apply { radiusDp = Shape.S; placeholderIcon = Ic.NOTE }
            addView(art, lp(dp(40), dp(40), r = dp(10)))
            art.load(song.thumb, dp(80))
            addView(vbox {
                addView(text(song.title, Type.TitleSmall, s.onSurface, 1))
                addView(text(song.artistText, Type.BodySmall, s.onSurfaceVariant, 1))
            }, lp(0, WRAP, 1f))
        }, lp(MATCH, WRAP, b = dp(10)))

        var dlg: M3Dialog? = null
        val createRow = hbox(Gravity.CENTER_VERTICAL) {
            bgd = shape(s.primaryContainer, Shape.L)
            setPadding(dp(12), dp(11), dp(12), dp(11))
            val badge = FrameLayout(this@MainActivity).apply {
                bgd = shape(s.primary, Shape.FULL)
                addView(View(this@MainActivity).apply { bgd = IconDrawable(Ic.ADD, s.onPrimary) }, flp(dp(20), dp(20), Gravity.CENTER))
            }
            addView(badge, lp(dp(36), dp(36), r = dp(12)))
            addView(text("新しいセットリストを作成", Type.TitleSmall, s.onPrimaryContainer, 1), lp(0, WRAP, 1f))
            addView(View(this@MainActivity).apply { bgd = IconDrawable(Ic.CHEVRON_RIGHT, s.onPrimaryContainer) }, lp(dp(18), dp(18)))
            setOnClickListener { dlg?.dismiss(); showCreateSetlistDialog(initialSong = song) }
            Press.attach(this, 0.97f)
        }
        col.addView(createRow, lp(MATCH, WRAP, b = dp(10)))

        val setlists = SetlistStore.list()
        if (setlists.isEmpty()) {
            col.addView(text("まだセットリストがありません。上のボタンから作成できます。", Type.BodyMedium, s.onSurfaceVariant), lp(l = dp(4), r = dp(4), t = dp(6), b = dp(6)))
        } else {
            setlists.forEach { sl ->
                val row = hbox(Gravity.CENTER_VERTICAL) {
                    bgd = shape(s.surfaceContainer, Shape.L)
                    setPadding(dp(10), dp(9), dp(12), dp(9))
                    val art = ArtView(this@MainActivity).apply { radiusDp = Shape.S; placeholderIcon = Ic.EQUALIZER }
                    addView(art, lp(dp(44), dp(44), r = dp(12)))
                    art.load(sl.thumb, dp(88))
                    addView(vbox {
                        addView(text(sl.title, Type.TitleMedium, s.onSurface, 1))
                        addView(text("セットリスト • ${sl.songs.size}曲", Type.BodySmall, s.onSurfaceVariant, 1))
                    }, lp(0, WRAP, 1f))
                    addView(View(this@MainActivity).apply { bgd = IconDrawable(Ic.ADD, s.primary) }, lp(dp(20), dp(20)))
                    setOnClickListener {
                        dlg?.dismiss()
                        SetlistStore.addSong(sl.id, song)?.let { updated ->
                            PinnedStore.syncSetlistMeta(updated)
                            notifyPlaylistsChanged()
                            notifyPinnedChanged()
                            snack("「${sl.title}」に追加しました")
                        }
                    }
                    Press.attach(this, 0.97f)
                }
                col.addView(row, lp(MATCH, WRAP, b = dp(6)))
            }
        }
        dlg = M3Dialog(this).asBottomSheet().title("セットリストに追加").view(col)
            .button("閉じる") { it.dismiss() }.show()
    }

    fun showAddToPlaylistDialog(song: Song) {
        if (!Prefs.loggedIn || SoundCloud.isTrack(song.videoId) || LocalMusic.isLocal(song.videoId)) {
            showAddToSetlistDialog(song)
            return
        }
        val s = Theme.scheme
        val container = vbox()
        // Song preview header inside the modern M3E bottom sheet
        container.addView(hbox(Gravity.CENTER_VERTICAL) {
            bgd = shape(s.surfaceContainerHighest, Shape.L)
            setPadding(dp(10), dp(8), dp(12), dp(8))
            val art = ArtView(this@MainActivity).apply { radiusDp = Shape.S; placeholderIcon = Ic.NOTE }
            addView(art, lp(dp(40), dp(40), r = dp(10)))
            art.load(song.thumb, dp(80))
            addView(vbox {
                addView(text(song.title, Type.TitleSmall, s.onSurface, 1))
                addView(text(song.artistText, Type.BodySmall, s.onSurfaceVariant, 1))
            }, lp(0, WRAP, 1f))
        }, lp(MATCH, WRAP, b = dp(10)))

        var dlg: M3Dialog? = null
        // Prominent "新しいプレイリストを作成" & "セットリストに追加" rows
        val createRow = hbox(Gravity.CENTER_VERTICAL) {
            bgd = shape(s.primaryContainer, Shape.L)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            val badge = FrameLayout(this@MainActivity).apply {
                bgd = shape(s.primary, Shape.FULL)
                addView(View(this@MainActivity).apply { bgd = IconDrawable(Ic.ADD, s.onPrimary) }, flp(dp(20), dp(20), Gravity.CENTER))
            }
            addView(badge, lp(dp(34), dp(34), r = dp(12)))
            addView(text("新しいプレイリストを作成", Type.TitleSmall, s.onPrimaryContainer, 1), lp(0, WRAP, 1f))
            addView(View(this@MainActivity).apply { bgd = IconDrawable(Ic.CHEVRON_RIGHT, s.onPrimaryContainer) }, lp(dp(18), dp(18)))
            setOnClickListener { dlg?.dismiss(); showCreatePlaylistDialog(initialSong = song) }
            Press.attach(this, 0.97f)
        }
        container.addView(createRow, lp(MATCH, WRAP, b = dp(6)))

        val setlistRow = hbox(Gravity.CENTER_VERTICAL) {
            bgd = shape(s.secondaryContainer, Shape.L)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            val badge = FrameLayout(this@MainActivity).apply {
                bgd = shape(s.secondary, Shape.FULL)
                addView(View(this@MainActivity).apply { bgd = IconDrawable(Ic.EQUALIZER, s.onSecondary) }, flp(dp(18), dp(18), Gravity.CENTER))
            }
            addView(badge, lp(dp(34), dp(34), r = dp(12)))
            addView(text("セットリストに追加（Mix用）", Type.TitleSmall, s.onSecondaryContainer, 1), lp(0, WRAP, 1f))
            addView(View(this@MainActivity).apply { bgd = IconDrawable(Ic.CHEVRON_RIGHT, s.onSecondaryContainer) }, lp(dp(18), dp(18)))
            setOnClickListener { dlg?.dismiss(); showAddToSetlistDialog(song) }
            Press.attach(this, 0.97f)
        }
        container.addView(setlistRow, lp(MATCH, WRAP, b = dp(10)))

        val listHost = SmoothHeightBox(this)
        val listCol = vbox()
        listCol.addView(LoadingIndicator(this, 36), lp(dp(36), dp(36), gravity = Gravity.CENTER_HORIZONTAL, t = dp(14), b = dp(14)))
        listHost.addView(listCol, flp(MATCH, WRAP))
        container.addView(listHost, lp(MATCH, WRAP))

        dlg = M3Dialog(this).asBottomSheet().title("プレイリスト / セットリストに追加")
            .view(container)
            .button("閉じる") { it.dismiss() }
            .show()

        App.bg({ YTM.editablePlaylists() }) { r ->
            listHost.transitionContent {
                listCol.removeAllViews()
                r.onSuccess { pls ->
                    if (pls.isEmpty()) {
                        listCol.addView(text("既存のプレイリストがありません。上のボタンから新規作成できます。", Type.BodyMedium, s.onSurfaceVariant), lp(l = dp(4), r = dp(4), t = dp(8), b = dp(8)))
                    } else {
                        pls.forEach { pl ->
                            val pid = (pl.watchPlaylistId ?: pl.browseId).removePrefix("VL")
                            val row = hbox(Gravity.CENTER_VERTICAL) {
                                bgd = shape(s.surfaceContainer, Shape.L)
                                setPadding(dp(10), dp(9), dp(12), dp(9))
                                val art = ArtView(this@MainActivity).apply { radiusDp = Shape.S; placeholderIcon = Ic.QUEUE }
                                addView(art, lp(dp(44), dp(44), r = dp(12)))
                                art.load(pl.thumb, dp(88))
                                addView(vbox {
                                    addView(text(pl.title, Type.TitleMedium, s.onSurface, 1))
                                    if (pl.subtitle.isNotEmpty()) addView(text(pl.subtitle, Type.BodySmall, s.onSurfaceVariant, 1))
                                }, lp(0, WRAP, 1f))
                                addView(View(this@MainActivity).apply { bgd = IconDrawable(Ic.ADD, s.primary) }, lp(dp(20), dp(20)))
                                setOnClickListener {
                                    dlg?.dismiss()
                                    App.bg({ YTM.addToPlaylist(pid, song.videoId, song.thumb) }) { ar ->
                                        ar.onSuccess {
                                            snack("「${pl.title}」に追加しました")
                                            notifyPlaylistsChanged()
                                        }
                                        ar.onFailure { snack("追加に失敗しました: ${it.message}") }
                                    }
                                }
                                Press.attach(this, 0.97f)
                            }
                            listCol.addView(row, lp(MATCH, WRAP, b = dp(6)))
                        }
                    }
                }
                r.onFailure { listCol.addView(text("読み込み失敗: ${it.message}", Type.BodyMedium, s.error)) }
            }
            Reveal.cascade(listCol)
        }
    }

    private fun removeFromPlaylist(playlistId: String, videoId: String, setVideoId: String) {
        App.bg({ YTM.removeFromPlaylist(playlistId, videoId, setVideoId) }) { r ->
            r.onSuccess {
                snack("プレイリストから削除しました")
                (stack.lastOrNull() as? BrowseScreen)?.removeTrackLocally(videoId, setVideoId)
            }
            r.onFailure { snack("削除に失敗しました: ${it.message}") }
        }
    }

    fun shareSong(song: Song) {
        val srcBadge = TrackSource.playerChipLabel(song)
        val fixedUrl = when {
            LocalMusic.isLocal(song.videoId) -> LocalMusic.cachedOnlineArtUrl(song.videoId)?.takeIf { false } ?: ""
            SoundCloud.isTrack(song.videoId) -> song.extra.takeIf { it.startsWith("http") } ?: "https://soundcloud.com"
            else -> ""
        }
        openCustomShareSheet(
            title = song.title,
            subtitle = song.artistText,
            thumb = song.thumb,
            badge = srcBadge,
            song = song,
            fixedUrl = fixedUrl,
        )
    }

    /**
     * Custom Soniva Share UI (replaces raw system chooser with themed preview card, YTM/YouTube & timestamp format chips,
     * one-tap link/info clipboard copy, and a direct grid of installed share target apps).
     */
    private fun openCustomShareSheet(
        title: String,
        subtitle: String,
        thumb: String?,
        badge: String,
        song: Song?,
        fixedUrl: String,
    ) {
        val s = Theme.scheme
        val ev = AppTheme.isEverything()
        val isLocal = song != null && LocalMusic.isLocal(song.videoId)
        val isSc = song != null && SoundCloud.isTrack(song.videoId)
        val isYtFamily = song != null && !isLocal && !isSc
        val activePlayingThis = song != null && Player.current?.videoId == song.videoId && Player.position >= 3_000L
        val snapPosSec = if (activePlayingThis) (Player.position / 1000L).toInt().coerceAtLeast(1) else 0

        var usePlainYt = song?.isVideo == true
        var includeTime = false
        var dlg: M3Dialog? = null

        fun currentUrl(): String {
            if (isLocal) return ""
            if (!isYtFamily) return fixedUrl
            val vid = song!!.videoId
            return if (usePlainYt) {
                if (includeTime && snapPosSec > 0) "https://youtu.be/$vid?t=$snapPosSec"
                else "https://youtu.be/$vid"
            } else {
                if (includeTime && snapPosSec > 0) "https://music.youtube.com/watch?v=$vid&t=${snapPosSec}s"
                else "https://music.youtube.com/watch?v=$vid"
            }
        }

        fun currentFullPayload(): String {
            val head = if (subtitle.isNotBlank()) "$title - $subtitle" else title
            val u = currentUrl()
            return if (u.isNotEmpty()) "$head\n$u" else head
        }

        fun copyToClipboard(label: String, content: String, notice: String) {
            try {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText(label, content))
                dlg?.dismiss()
                snack(notice)
            } catch (_: Throwable) {
                snack("コピーに失敗しました")
            }
        }

        lateinit var urlPreviewTv: android.widget.TextView
        fun refreshPreviewUrl() {
            val u = currentUrl()
            urlPreviewTv.text = u.ifEmpty { currentFullPayload() }
        }

        val rootCol = vbox {
            // 1) Media preview card
            addView(vbox {
                bgd = app.soniva.ui.shape(
                    s.surfaceContainerHighest,
                    if (ev) 12f else Shape.L,
                    if (ev) s.outlineVariant else 0,
                    if (ev) 1f else 0f
                )
                setPadding(dp(12), dp(12), dp(12), dp(10))
                addView(hbox(Gravity.CENTER_VERTICAL) {
                    val art = ArtView(this@MainActivity).apply {
                        radiusDp = if (ev) 8f else Shape.M
                        placeholderIcon = Ic.NOTE
                    }
                    addView(art, lp(dp(54), dp(54), r = dp(12)))
                    art.load(thumb, dp(112))
                    addView(vbox {
                        addView(text(title, Type.TitleMedium, s.onSurface, 2) {
                            typeface = app.soniva.ui.Fonts.weight(700)
                            if (App.sdk < 21) paint.isFakeBoldText = true
                        })
                        addView(hbox(Gravity.CENTER_VERTICAL) {
                            addView(text(badge, Type.LabelSmall, if (ev) s.inverseOnSurface else s.onPrimaryContainer, 1) {
                                bgd = app.soniva.ui.shape(if (ev) s.inverseSurface else s.primaryContainer, Shape.FULL)
                                setPadding(dp(7), dp(2), dp(7), dp(2))
                                typeface = app.soniva.ui.Fonts.weight(700)
                            }, lp(WRAP, WRAP, r = dp(6)))
                            if (subtitle.isNotBlank()) {
                                addView(text(subtitle, Type.BodySmall, s.onSurfaceVariant, 1), lp(0, WRAP, 1f))
                            }
                        }, lp(MATCH, WRAP, t = dp(4)))
                    }, lp(0, WRAP, 1f))
                })
                urlPreviewTv = text("", Type.LabelSmall, s.onSurfaceVariant, 1) {
                    bgd = app.soniva.ui.shape(s.surfaceContainer, if (ev) 6f else Shape.S)
                    setPadding(dp(10), dp(6), dp(10), dp(6))
                    if (ev) typeface = app.soniva.ui.Fonts.geistMono(this@MainActivity)
                }
                addView(urlPreviewTv, lp(MATCH, WRAP, t = dp(10)))
            }, lp(MATCH, WRAP, b = dp(10)))

            // 2) Format & timestamp toggle pills (for YTM / YT songs)
            if (isYtFamily) {
                val optRow = hbox(Gravity.CENTER_VERTICAL)
                lateinit var ytmPill: android.widget.TextView
                lateinit var ytPill: android.widget.TextView
                var timePill: android.widget.TextView? = null

                fun styleOptPill(tv: android.widget.TextView, active: Boolean) {
                    val bg = if (active) (if (ev) s.inverseSurface else s.primaryContainer) else s.surfaceContainer
                    val fg = if (active) (if (ev) s.inverseOnSurface else s.onPrimaryContainer) else s.onSurfaceVariant
                    val st = if (active) (if (ev) s.inverseSurface else s.primary) else s.outlineVariant
                    tv.bgd = app.soniva.ui.shape(bg, Shape.FULL, st, 1f)
                    tv.setTextColor(fg)
                    tv.typeface = app.soniva.ui.Fonts.weight(if (active) 700 else 500)
                }

                fun syncOptPills() {
                    styleOptPill(ytmPill, !usePlainYt)
                    styleOptPill(ytPill, usePlainYt)
                    timePill?.let { styleOptPill(it, includeTime) }
                    refreshPreviewUrl()
                }

                ytmPill = text("YouTube Music", Type.LabelMedium, s.onSurface, 1) {
                    setPadding(dp(12), dp(6), dp(12), dp(6))
                    setOnClickListener { usePlainYt = false; syncOptPills() }
                    Press.attach(this, 0.94f)
                }
                ytPill = text("YouTube", Type.LabelMedium, s.onSurface, 1) {
                    setPadding(dp(12), dp(6), dp(12), dp(6))
                    setOnClickListener { usePlainYt = true; syncOptPills() }
                    Press.attach(this, 0.94f)
                }
                optRow.addView(ytmPill, lp(WRAP, WRAP, r = dp(6)))
                optRow.addView(ytPill, lp(WRAP, WRAP, r = dp(6)))

                if (snapPosSec > 0) {
                    val tp = text("${app.soniva.ui.fmtTime(snapPosSec * 1000L)} から", Type.LabelMedium, s.onSurface, 1) {
                        setPadding(dp(12), dp(6), dp(12), dp(6))
                        setOnClickListener { includeTime = !includeTime; syncOptPills() }
                        Press.attach(this, 0.94f)
                    }
                    timePill = tp
                    optRow.addView(tp, lp(WRAP, WRAP))
                }
                syncOptPills()
                val optScroll = android.widget.HorizontalScrollView(this@MainActivity).apply {
                    isHorizontalScrollBarEnabled = false
                    addView(optRow)
                }
                addView(optScroll, lp(MATCH, WRAP, b = dp(10)))
            }

            // 3) Quick clipboard copy actions
            addView(hbox(Gravity.CENTER_VERTICAL) {
                fun actionCard(icon: String, lbl: String, primary: Boolean, onTap: () -> Unit): View = hbox(Gravity.CENTER) {
                    val bg = if (primary) (if (ev) s.inverseSurface else s.primaryContainer) else s.surfaceContainer
                    val fg = if (primary) (if (ev) s.inverseOnSurface else s.onPrimaryContainer) else s.onSurface
                    val st = if (primary) 0 else ColorMath.withAlpha(s.outlineVariant, 0.7f)
                    bgd = app.soniva.ui.shape(bg, if (ev) 10f else Shape.M, st, if (primary) 0f else 1f)
                    setPadding(dp(10), dp(11), dp(10), dp(11))
                    addView(View(this@MainActivity).apply { bgd = IconDrawable(icon, fg, dp(17)) }, lp(dp(17), dp(17), r = dp(7)))
                    addView(text(lbl, Type.LabelLarge, fg, 1) {
                        typeface = app.soniva.ui.Fonts.weight(600)
                        if (App.sdk < 21) paint.isFakeBoldText = true
                    })
                    setOnClickListener { onTap() }
                    Press.attach(this, 0.95f)
                }

                if (!isLocal) {
                    addView(actionCard(Ic.PASTE, "リンクをコピー", true) {
                        copyToClipboard(title, currentUrl(), "リンクをコピーしました")
                    }, lp(0, WRAP, 1f, r = dp(5)))
                    addView(actionCard(Ic.SHARE, "曲名＋リンク", false) {
                        copyToClipboard(title, currentFullPayload(), "曲名とリンクをコピーしました")
                    }, lp(0, WRAP, 1f, l = dp(5)))
                } else {
                    addView(actionCard(Ic.PASTE, "曲情報をコピー", true) {
                        copyToClipboard(title, currentFullPayload(), "曲情報をコピーしました")
                    }, lp(0, WRAP, 1f))
                }
            }, lp(MATCH, WRAP, b = dp(14)))

            // 4) Direct installed apps share grid
            addView(text("アプリで共有", Type.LabelLarge, s.onSurfaceVariant), lp(l = dp(4), b = dp(8)))
            val appsGrid = vbox()
            appsGrid.addView(hbox(Gravity.CENTER) {
                setPadding(0, dp(14), 0, dp(14))
                addView(LoadingIndicator(this@MainActivity, 32))
            })
            addView(appsGrid, lp(MATCH, WRAP))

            data class ShareTarget(
                val pkg: String,
                val cls: String,
                val label: String,
                val icon: android.graphics.drawable.Drawable?,
                val priority: Int,
            )

            App.bg({
                val pm = packageManager
                val probe = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, title)
                val rawList = pm.queryIntentActivities(probe, 0)
                val seen = HashSet<String>()
                val targets = ArrayList<ShareTarget>()
                for (ri in rawList) {
                    val ai = ri.activityInfo ?: continue
                    if (ai.packageName == packageName) continue
                    val key = "${ai.packageName}/${ai.name}"
                    if (!seen.add(key)) continue
                    val lbl = try { ri.loadLabel(pm)?.toString()?.trim().orEmpty() } catch (_: Throwable) { "" }
                    val ic = try { ri.loadIcon(pm) } catch (_: Throwable) { null }
                    val pLow = ai.packageName.lowercase()
                    val prio = when {
                        pLow.contains("discord") -> 0
                        pLow.contains("jp.naver.line") -> 1
                        pLow.contains("twitter") || pLow.contains("com.x.") -> 2
                        pLow.contains("instagram") -> 3
                        pLow.contains("Slack", ignoreCase = true) -> 4
                        pLow.contains("messaging") || pLow.contains("mms") -> 5
                        pLow.contains("gm") || pLow.contains("mail") -> 6
                        pLow.contains("keep") || pLow.contains("notes") -> 7
                        else -> 20
                    }
                    targets.add(ShareTarget(ai.packageName, ai.name, lbl.ifEmpty { ai.packageName }, ic, prio))
                }
                targets.sortedWith(compareBy<ShareTarget> { it.priority }.thenBy { it.label.lowercase() }).take(16)
            }) { r ->
                appsGrid.removeAllViews()
                val targets = r.getOrNull().orEmpty()
                if (targets.isEmpty()) {
                    appsGrid.addView(text("共有先アプリが見つかりません。「その他…」から共有できます。", Type.BodySmall, s.onSurfaceVariant), lp(l = dp(4), t = dp(6), b = dp(6)))
                    return@bg
                }
                val cols = if (isLandscape) 5 else 4
                var idx = 0
                while (idx < targets.size) {
                    val row = hbox(Gravity.TOP)
                    for (c in 0 until cols) {
                        val t = targets.getOrNull(idx + c)
                        if (t != null) {
                            val cell = vbox(Gravity.CENTER_HORIZONTAL) {
                                setPadding(dp(4), dp(8), dp(4), dp(8))
                                val iconBox = FrameLayout(this@MainActivity).apply {
                                    bgd = app.soniva.ui.shape(s.surfaceContainer, Shape.L)
                                    val iv = android.widget.ImageView(this@MainActivity).apply {
                                        scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
                                        if (t.icon != null) setImageDrawable(t.icon)
                                        else bgd = IconDrawable(Ic.SHARE, s.primary, dp(24))
                                    }
                                    addView(iv, flp(dp(36), dp(36), Gravity.CENTER))
                                }
                                addView(iconBox, lp(dp(50), dp(50), b = dp(5)))
                                addView(text(t.label, Type.LabelSmall, s.onSurface, 1) {
                                    gravity = Gravity.CENTER
                                }, lp(MATCH, WRAP))
                                setOnClickListener {
                                    val payload = currentFullPayload()
                                    dlg?.dismiss()
                                    try {
                                        val send = Intent(Intent.ACTION_SEND).apply {
                                            type = "text/plain"
                                            component = ComponentName(t.pkg, t.cls)
                                            putExtra(Intent.EXTRA_SUBJECT, title)
                                            putExtra(Intent.EXTRA_TEXT, payload)
                                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                        }
                                        startActivity(send)
                                    } catch (_: Throwable) {
                                        openSystemShareFallback(payload)
                                    }
                                }
                                Press.attach(this, 0.93f)
                            }
                            row.addView(cell, lp(0, WRAP, 1f))
                        } else {
                            row.addView(View(this@MainActivity), lp(0, dp(1), 1f))
                        }
                    }
                    appsGrid.addView(row, lp(MATCH, WRAP, b = dp(2)))
                    idx += cols
                }
            }
        }

        refreshPreviewUrl()
        dlg = M3Dialog(this).asBottomSheet()
            .title("共有")
            .view(rootCol)
            .button("その他…") { d ->
                val payload = currentFullPayload()
                d.dismiss()
                openSystemShareFallback(payload)
            }
            .button("閉じる", true) { it.dismiss() }
            .show()
    }

    private fun openSystemShareFallback(text: String) {
        try { startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), "共有")) } catch (_: Throwable) { }
    }

    private fun showMenu(item: Item, actions: List<Triple<String, String, () -> Unit>>) {
        closeMenu()
        val s = Theme.scheme
        val rootH = root.height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels
        val isShortSheet = isCoverCompact || rootH < dp(520)
        val layer = FrameLayout(this)
        val scrim = View(this).apply { setBackgroundColor(0x88000000.toInt()); alpha = 0f; setOnClickListener { closeMenu() } }
        layer.addView(scrim, flp(MATCH, MATCH))
        val frostTint = ColorMath.blend(s.surfaceContainerHigh, s.primaryContainer, if (s.dark) 0.28f else 0.16f)
        val sheet = GlassLayout(this).apply { source = if (expand.value > 0.5f) player else content; radius = dpf(Shape.XL); tint = frostTint; tintAlpha = 0.80f }
        val col = vbox {
            setPadding(0, dp(8), 0, dp(if (isShortSheet) 12 else 16) + Insets.bottom)
            val handleCol = if (!Prefs.blur && !AppTheme.isSolid() && !AppTheme.isEverything()) {
                ColorMath.blend(frostTint or (0xFF shl 24), s.onSurfaceVariant or (0xFF shl 24), 0.42f) or (0xFF shl 24)
            } else s.onSurfaceVariant
            val handleAlpha = if (!Prefs.blur && !AppTheme.isSolid() && !AppTheme.isEverything()) 1f else 0.4f
            addView(View(context).apply { bgd = app.soniva.ui.shape(handleCol, 2f); alpha = handleAlpha }, lp(dp(32), dp(4), gravity = Gravity.CENTER_HORIZONTAL, b = dp(if (isShortSheet) 8 else 12)))
            addView(hbox {
                setPadding(dp(if (isShortSheet) 16 else 20), dp(if (isShortSheet) 2 else 4), dp(if (isShortSheet) 16 else 20), dp(if (isShortSheet) 8 else 12))
                val artSz = dp(if (isShortSheet) 42 else 56)
                val art = ArtView(context).apply { radiusDp = Shape.M; circle = item is Artist }
                addView(art, lp(artSz, artSz, r = dp(if (isShortSheet) 12 else 16)))
                art.load(item.thumb, dp(112))
                addView(vbox {
                    addView(text(item.title, Type.TitleMedium, s.onSurface, 2))
                    addView(text(item.subtitle, Type.BodyMedium, s.onSurfaceVariant, 1))
                }, lp(0, WRAP, 1f))
            })
            addView(View(context).apply { setBackgroundColor(s.outlineVariant) }, lp(MATCH, 1, l = dp(if (isShortSheet) 16 else 20), r = dp(if (isShortSheet) 16 else 20), b = dp(if (isShortSheet) 4 else 8)))
            val rowPadH = dp(if (isShortSheet) 18 else 24)
            val rowPadV = dp(if (isShortSheet) 11 else 14)
            actions.forEach { (icon, label, act) ->
                val r = hbox {
                    setPadding(rowPadH, rowPadV, rowPadH, rowPadV)
                    addView(View(context).apply { bgd = IconDrawable(icon, s.onSurfaceVariant) }, lp(dp(22), dp(22), r = dp(if (isShortSheet) 16 else 20)))
                    addView(text(label, if (isShortSheet) Type.BodyMedium else Type.BodyLarge, s.onSurface))
                    setOnClickListener { closeMenu(); act() }
                }
                Press.attach(r, 0.97f)
                addView(r)
            }
        }
        val scroll = android.widget.ScrollView(this).apply {
            isFillViewport = false
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            addView(col, flp(MATCH, WRAP))
        }
        sheet.addView(scroll, flp(MATCH, WRAP))
        val sheetW = if (isLandscape) minOf((root.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels) - dp(32), dp(520)) else MATCH
        layer.addView(sheet, flp(sheetW, WRAP, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL, dp(8), Insets.top + dp(12), dp(8), dp(8)))
        root.addView(layer, flp(MATCH, MATCH))
        menuLayer = layer
        scrim.springs.alpha.animateTo(1f, Motion.effectsDefault)
        sheet.post {
            sheet.springs.ty.snapTo(sheet.height.toFloat() + dp(40))
            sheet.springs.ty.animateTo(0f, Motion.liquid)
        }
        updateBack()
    }

    fun closeMenu() {
        val layer = menuLayer ?: return
        menuLayer = null
        val sheet = layer.getChildAt(1); val scrim = layer.getChildAt(0)
        scrim.springs.alpha.animateTo(0f, Motion.effectsFast)
        sheet.springs.ty.animateTo(sheet.height.toFloat() + dp(40), Motion.spatialFast) { root.removeView(layer) }
        updateBack()
    }

    fun pickLocalLrcFor(song: Song, onUpdated: (() -> Unit)? = null) {
        pendingLrcSong = song
        pendingLrcDone = onUpdated
        val act = if (Build.VERSION.SDK_INT >= 19) Intent.ACTION_OPEN_DOCUMENT else Intent.ACTION_GET_CONTENT
        val intent = Intent(act).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
        }
        try {
            startActivityForResult(intent, REQ_PICK_LRC)
        } catch (_: Throwable) {
            pendingLrcSong = null; pendingLrcDone = null
            snack("ファイル選択画面を開けませんでした")
        }
    }

    fun clearLocalLrcFor(song: Song, onUpdated: (() -> Unit)? = null) {
        if (LocalLyricsStore.delete(song.videoId)) {
            LyricsProvider.invalidate(song.videoId)
            if (Player.current?.videoId == song.videoId) Player.reloadCurrentLyrics()
            snack("ローカル歌詞を削除しました")
            onUpdated?.invoke()
        }
    }

    private fun handlePickLrcResult(resultCode: Int, data: Intent?) {
        val song = pendingLrcSong
        val cb = pendingLrcDone
        pendingLrcSong = null
        pendingLrcDone = null
        if (resultCode != RESULT_OK || song == null) return
        val uri = data?.data ?: return
        App.bg({
            val out = java.io.ByteArrayOutputStream()
            val buf = ByteArray(8192)
            contentResolver.openInputStream(uri)?.use { ins ->
                var total = 0
                while (true) {
                    val n = ins.read(buf)
                    if (n <= 0) break
                    total += n
                    if (total > LocalLyricsStore.MAX_BYTES) throw IllegalArgumentException("ファイルサイズが大きすぎます（512KB 以下）")
                    out.write(buf, 0, n)
                }
            } ?: throw IllegalStateException("ファイルを開けませんでした")
            LocalLyricsStore.save(song.videoId, out.toByteArray())
                ?: throw IllegalArgumentException("歌詞ファイル（.lrc / .txt）として読み込めませんでした")
        }) { r ->
            r.onSuccess { res ->
                LyricsProvider.invalidate(song.videoId)
                if (Player.current?.videoId == song.videoId) Player.reloadCurrentLyrics()
                snack("ローカル歌詞を読み込みました（${if (res.isSynced) "同期" else "非同期"}）")
                cb?.invoke()
            }
            r.onFailure { snack(it.message ?: "読み込みに失敗しました") }
        }
    }

    fun requestLocalMusicPermission(onResult: (Boolean) -> Unit) {
        if (LocalMusic.hasPermission(this)) {
            onResult(true)
            return
        }
        if (Build.VERSION.SDK_INT >= 23) {
            pendingPermDone = onResult
            Api23ReqPerm.request(this, arrayOf(LocalMusic.requiredPermission()), REQ_PERM_AUDIO)
        } else {
            onResult(true)
        }
    }

    fun pickLocalAudioFile(onAdded: ((Song) -> Unit)? = null) {
        pendingAudioDone = onAdded
        val act = if (Build.VERSION.SDK_INT >= 19) Intent.ACTION_OPEN_DOCUMENT else Intent.ACTION_GET_CONTENT
        val intent = Intent(act).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "audio/*"
            if (Build.VERSION.SDK_INT >= 19) {
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
            }
        }
        try {
            startActivityForResult(intent, REQ_PICK_AUDIO)
        } catch (_: Throwable) {
            pendingAudioDone = null
            snack("音声ファイル選択画面を開けませんでした")
        }
    }

    private fun handlePickAudioResult(resultCode: Int, data: Intent?) {
        val cb = pendingAudioDone
        pendingAudioDone = null
        if (resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        App.bg({
            LocalMusic.registerPickedUri(this, uri) ?: throw IllegalArgumentException("音声ファイルを読み込めませんでした")
        }) { r ->
            r.onSuccess { song ->
                snack("「${song.title}」をローカルに追加しました")
                notifyLocalMusicChanged()
                cb?.invoke(song)
            }
            r.onFailure { snack(it.message ?: "音声ファイルの追加に失敗しました") }
        }
    }

    fun notifyLocalMusicChanged() {
        (tabRoots[0] as? HomeScreen)?.reloadLocalSongs()
        (tabRoots[1] as? SearchScreen)?.reloadLocalIfActive()
        (tabRoots[2] as? LibraryScreen)?.reloadLocalSectionIfActive()
    }

    companion object {
        private const val REQ_PICK_LRC = 4102
        private const val REQ_PICK_AUDIO = 4103
        private const val REQ_PERM_AUDIO = 4104
    }

    // ---------------------------------------------------------------- unified player morph

    fun expandPlayer() {
        if (Player.current == null) return
        ensureTick()
        expand.animateTo(1f, Motion.liquid)
        updateBack()
    }

    fun collapsePlayer() {
        syncScreenOrientation(stack.lastOrNull())
        expand.animateTo(0f, Motion.spatialDefault)
        GlassLayout.markAllDirty()
        updateBack()
    }

    fun onPlayerDragProgress(p: Float) {
        if (Player.current == null && p > 0f) return
        if (p < 0.96f) syncScreenOrientation(stack.lastOrNull())
        expand.snapTo(p.coerceIn(0f, 1f))
    }

    fun onPlayerDragEnd(vy: Float, fromMini: Boolean) {
        val shouldExpand = if (fromMini) (expand.value > 0.25f || vy < -1100f) else (expand.value > 0.72f && vy < 1100f)
        if (shouldExpand) expandPlayer() else collapsePlayer()
    }

    private fun applyExpand(p: Float) {
        val pc = p.coerceIn(0f, 1f)
        if (::player.isInitialized) player.applyExpand(pc)
        navGlass.alpha = (1f - pc * 1.6f).coerceIn(0f, 1f)
        navGlass.translationY = pc * dp(64)
        navGlass.paused = pc > 0.65f
        content.visibility = if (pc > 0.995f) View.INVISIBLE else View.VISIBLE
    }

    // ---------------------------------------------------------------- player state

    override fun onPlayerState() {
        if (Player.isActive) ensureTick()
        updateKeepScreenOn()
        if (isCoverCompact && !isLandscape) updateNavBarLayout()
        val live = LinkedHashSet<Screen>()
        tabRoots.forEach { if (it != null) live.add(it) }
        live.addAll(stack)
        live.forEach { it.onPlayerChanged() }
    }

    override fun onQueueChanged() {
        val live = LinkedHashSet<Screen>()
        tabRoots.forEach { if (it != null) live.add(it) }
        live.addAll(stack)
        live.forEach { it.onPlayerChanged() }
    }

    private fun ensureTick() {
        if (!tickRunning) { tickRunning = true; App.main.post(progressTick) }
    }

    private val progressTick = object : Runnable {
        override fun run() {
            if (::player.isInitialized && Player.current != null) player.tick()
            if (Player.isActive || expand.value > 0.01f) {
                val interval = when {
                    Player.isCrossfading && expand.value > 0.5f -> 33L
                    ::player.isInitialized && (player.isSyncedLyricsActive || (Player.isPlaying && expand.value > 0.5f && Player.currentBpm?.hasDynamicTimeline == true)) -> 60L
                    expand.value > 0.01f -> 250L
                    else -> 500L
                }
                App.main.postDelayed(this, interval)
            } else {
                tickRunning = false
            }
        }
    }
}

@TargetApi(23)
private object Api23ReqPerm {
    fun request(act: Activity, perms: Array<String>, code: Int) {
        act.requestPermissions(perms, code)
    }
}
