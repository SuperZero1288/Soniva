package app.soniva.desktop.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.WindowScope
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import app.soniva.Prefs
import app.soniva.SonivaRuntime
import app.soniva.desktop.DesktopBootstrap
import app.soniva.desktop.DesktopDiscordIpc
import app.soniva.desktop.DesktopMasterMixer
import app.soniva.desktop.DesktopWinWmControl
import app.soniva.player.Player
import app.soniva.player.PlayerListener
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.runtime.withFrameNanos
import java.awt.Cursor
import java.awt.Dimension
import java.awt.Frame
import java.awt.GraphicsEnvironment
import java.awt.MouseInfo
import java.awt.Rectangle
import java.awt.Toolkit
import java.awt.event.WindowStateListener
import kotlin.math.pow
import kotlin.math.roundToInt

@Immutable
private data class StageNavDestination(
    val tab: DesktopTab,
    val browse: BrowseRoute?,
    val browseDepth: Int,
)

/**
 * Launches the Graphite Monochrome + Soniva Purple Material 3 Expressive Desktop application:
 *  - `transparent = false` unlocks Skiko's native Direct3D 12 hardware flip swapchain (zero CPU layered-DIB readback
 *    stutter on scroll or resize!), paired with Win11 hardware DWM rounded corners (`DWMWCP_ROUND`) and 8-edge resize grips.
 *  - `visible = true` opens the window on frame 1 while background services & AppCDS warm asynchronously.
 */
fun launchSonivaDesktopApp() = application {
    DesktopMaterialThemeState.syncFromPrefs()
    val windowState = rememberWindowState(size = DpSize(1360.dp, 840.dp))
    val playerUi = remember { SonivaPlayerUiState() }
    val snack = remember { SonivaSnackController() }
    val stageGeo = remember { DesktopStageGeometry() }
    val updater = remember { DesktopUpdateController() }

    val previousStoredVer = remember { Prefs.lastAppVersion }
    var launchOverlay by remember {
        val initial = DesktopOnboardingGate.resolveLaunchOverlay(
            setupDone = Prefs.setupDone,
            lastAppVersion = Prefs.lastAppVersion,
        )
        if (Prefs.setupDone && Prefs.lastAppVersion.isBlank()) {
            Prefs.lastAppVersion = DesktopOnboardingGate.CURRENT_FORM_VERSION
            DesktopBootstrap.flushPrefs()
        }
        mutableStateOf(initial)
    }

    var activeTab by remember { mutableStateOf(DesktopTab.HOME) }
    val browseStack = remember { mutableStateListOf<BrowseRoute>() }
    var requestedSettingsCat by remember { mutableStateOf<DesktopSettingsCat?>(null) }
    var playerExpanded by remember { mutableStateOf(false) }
    var refreshKey by remember { mutableStateOf(0) }
    var muted by remember { mutableStateOf(false) }
    var savedVol by remember { mutableStateOf(1f) }

    // SUPERNOVA Easter Egg state
    var supernovaActive by remember { mutableStateOf(false) }
    var supernovaInitialHoldReleased by remember { mutableStateOf(false) }
    var supernovaTremor by remember { mutableStateOf(Offset.Zero) }
    var supernovaHideDock by remember { mutableStateOf(false) }
    var supernovaInputLocked by remember { mutableStateOf(false) }
    var supernovaHomeReassembleP by remember { mutableStateOf(1f) }

    // Windows custom Maximize/Restore & animated Close/Minimize state (100% in-process, zero WS_EX_LAYERED!)
    var customMaximized by remember { mutableStateOf(false) }
    var savedFloatingBounds by remember { mutableStateOf<Rectangle?>(null) }
    var closingInProgress by remember { mutableStateOf(false) }
    var minimizingInProgress by remember { mutableStateOf(false) }
    val windowContentScale = remember { Animatable(0.975f) }
    val windowContentAlpha = remember { Animatable(0f) }
    val appScope = rememberCoroutineScope()

    LaunchedEffect(Unit) {
        launch { windowContentAlpha.animateTo(1f, tween(130)) }
        windowContentScale.animateTo(1f, M3.spatialFast())
    }

    fun showToast(msg: String) = snack.show(msg)

    fun setVolumeSmooth(vol: Float) {
        val v = vol.coerceIn(0f, 1f)
        if (v > 0.005f && muted) muted = false
        if (v > 0.05f) savedVol = v
        Player.setMasterVolume(v)
        playerUi.masterVolume = v
    }

    fun toggleMute() {
        if (muted || playerUi.masterVolume <= 0.005f) {
            muted = false
            val restore = savedVol.coerceAtLeast(0.15f)
            Player.setMasterVolume(restore)
            playerUi.masterVolume = restore
        } else {
            savedVol = playerUi.masterVolume.coerceAtLeast(0.15f)
            muted = true
            Player.setMasterVolume(0f)
            playerUi.masterVolume = 0f
        }
    }

    fun exitCleanly() {
        if (Prefs.stopOnTaskKill) {
            try { Player.stop() } catch (_: Throwable) { }
        }
        try { DesktopDiscordIpc.disconnect() } catch (_: Throwable) { }
        try { DesktopMasterMixer.shared.shutdown() } catch (_: Throwable) { }
        try { DesktopWinWmControl.shutdown() } catch (_: Throwable) { }
        try { DesktopBootstrap.flushPrefs() } catch (_: Throwable) { }
        exitApplication()
    }

    fun requestAnimatedClose() {
        if (closingInProgress) return
        closingInProgress = true
        appScope.launch {
            launch { windowContentAlpha.animateTo(0f, tween(115)) }
            windowContentScale.animateTo(0.965f, tween(115))
            exitCleanly()
        }
    }

    // Subscribe to :core Player state events + smooth progress & live BPM / Lyrics / Waveform tick
    DisposableEffect(Unit) {
        val listener = object : PlayerListener {
            override fun onPlayerState() = playerUi.syncFromPlayer()
        }
        Player.addListener(listener)
        SonivaRuntime.bg({
            DesktopBootstrap.awaitServicesReady()
            Player.restore()
            if (Prefs.loggedIn) Player.syncLikedIds()
        }) {
            playerUi.syncFromPlayer()
        }
        onDispose { Player.removeListener(listener) }
    }

    LaunchedEffect(Unit) {
        while (true) {
            playerUi.tickProgress()
            delay(if (playerUi.isPlaying) 40L else 250L)
        }
    }

    // Automatic GitHub Releases background check 2.5s after entering main workspace (`MainActivity.autoUpdateRunnable`)
    LaunchedEffect(launchOverlay) {
        if (launchOverlay == LaunchOverlayMode.NONE) {
            delay(2500L)
            updater.runAutoCheckIfDue()
        }
    }

    val appIconPainter = rememberVectorPainter(SonivaBrandIcon.vector)

    Window(
        onCloseRequest = { exitCleanly() },
        state = windowState,
        visible = true,
        title = playerUi.current?.let { if (playerUi.isPlaying) "${it.title} — ${it.artistText} | Soniva" else "Soniva" } ?: "Soniva",
        icon = appIconPainter,
        undecorated = true,
        transparent = false,
        onPreviewKeyEvent = { ev ->
            if (supernovaInputLocked) return@Window true
            if (ev.type != KeyEventType.KeyDown) return@Window false
            when {
                ev.key == Key.Escape -> {
                    when {
                        supernovaActive -> { supernovaActive = false; supernovaHideDock = false; supernovaInputLocked = false; supernovaHomeReassembleP = 1f; supernovaTremor = Offset.Zero; true }
                        updater.dialogResult != null -> { updater.dismissDialog(); true }
                        launchOverlay != LaunchOverlayMode.NONE -> false
                        playerExpanded -> { playerExpanded = false; true }
                        browseStack.isNotEmpty() -> { browseStack.removeAt(browseStack.lastIndex); true }
                        else -> false
                    }
                }
                ev.isCtrlPressed && ev.key == Key.F && launchOverlay == LaunchOverlayMode.NONE -> {
                    playerExpanded = false
                    browseStack.clear()
                    activeTab = DesktopTab.SEARCH
                    true
                }
                ev.isCtrlPressed && ev.key == Key.DirectionRight -> { Player.next(); true }
                ev.isCtrlPressed && ev.key == Key.DirectionLeft -> { Player.previous(); true }
                else -> false
            }
        },
        onKeyEvent = { ev ->
            if (supernovaInputLocked) return@Window true
            if (ev.type != KeyEventType.KeyDown || ev.isCtrlPressed || launchOverlay != LaunchOverlayMode.NONE) return@Window false
            val stepMs = Prefs.seekStepSec * 1000L
            when (ev.key) {
                Key.Spacebar -> { Player.toggle(); true }
                Key.DirectionRight -> { Player.seekTo((Player.position + stepMs).coerceAtMost(Player.duration.coerceAtLeast(0L))); true }
                Key.DirectionLeft -> { Player.seekTo((Player.position - stepMs).coerceAtLeast(0L)); true }
                Key.M -> { toggleMute(); true }
                else -> false
            }
        },
    ) {
        window.minimumSize = Dimension(460, 560)

        // In-process invisible AWT owner Frame on Soniva's OWN AWT-Windows Win32 thread:
        // guarantees 100% tiling-WM immunity with ZERO cross-process AttachThreadInput/SendMessage deadlock on Minimize!
        val wmOwnerTitle = remember { "__SonivaWmOwner_${ProcessHandle.current().pid()}" }
        DisposableEffect(window) {
            val ownerFrame: Frame? = if (DesktopWinWmControl.isWindows) {
                try {
                    Frame(wmOwnerTitle).apply {
                        isUndecorated = true
                        setType(java.awt.Window.Type.UTILITY)
                        focusableWindowState = false
                        setBounds(0, 0, 0, 0)
                        addNotify()
                    }
                } catch (_: Throwable) { null }
            } else null

            // Smooth macOS-like spring reveal whenever the window is restored from the Windows taskbar!
            val stateListener = WindowStateListener { ev ->
                val wasMin = (ev.oldState and Frame.ICONIFIED) != 0
                val nowMin = (ev.newState and Frame.ICONIFIED) != 0
                if (wasMin && !nowMin) {
                    minimizingInProgress = false
                    appScope.launch {
                        windowContentAlpha.snapTo(0.76f)
                        windowContentScale.snapTo(0.965f)
                        launch { windowContentAlpha.animateTo(1f, tween(140)) }
                        windowContentScale.animateTo(1f, M3.spatialFast())
                    }
                }
            }
            window.addWindowStateListener(stateListener)

            onDispose {
                window.removeWindowStateListener(stateListener)
                try { ownerFrame?.dispose() } catch (_: Throwable) { }
            }
        }

        val wmManaged = DesktopMaterialThemeState.wmManaged
        val isMaximized = customMaximized || windowState.placement == WindowPlacement.Maximized
        var firstWmApply by remember { mutableStateOf(true) }

        fun animateWindowBoundsInProcess(target: Rectangle) {
            val start = Rectangle(window.bounds)
            if (start == target) return
            appScope.launch {
                val startNs = System.nanoTime()
                val durNs = 145_000_000L
                while (true) {
                    var done = false
                    withFrameNanos { nowNs ->
                        val t = ((nowNs - startNs).toFloat() / durNs.toFloat()).coerceIn(0f, 1f)
                        val inv = 1f - t
                        val e = 1f - inv * inv * inv * inv
                        val cx = (start.x + (target.x - start.x) * e).roundToInt()
                        val cy = (start.y + (target.y - start.y) * e).roundToInt()
                        val cw = (start.width + (target.width - start.width) * e).roundToInt().coerceAtLeast(460)
                        val ch = (start.height + (target.height - start.height) * e).roundToInt().coerceAtLeast(560)
                        window.setBounds(cx, cy, cw, ch)
                        if (t >= 1f) done = true
                    }
                    if (done) break
                }
                window.bounds = target
            }
        }

        fun requestAnimatedMinimize() {
            if (minimizingInProgress || closingInProgress) return
            minimizingInProgress = true
            appScope.launch {
                launch { windowContentAlpha.animateTo(0.72f, tween(85)) }
                windowContentScale.animateTo(0.962f, tween(85))
                window.extendedState = window.extendedState or Frame.ICONIFIED
                windowState.isMinimized = true
                // Reset transform while hidden so first restored frame is clean even if listener races
                delay(40L)
                windowContentAlpha.snapTo(1f)
                windowContentScale.snapTo(1f)
                minimizingInProgress = false
            }
        }

        fun toggleAnimatedMaximize() {
            if (DesktopWinWmControl.isWindows) {
                if (!isMaximized) {
                    savedFloatingBounds = Rectangle(window.bounds)
                    val gc = window.graphicsConfiguration ?: GraphicsEnvironment.getLocalGraphicsEnvironment().defaultScreenDevice.defaultConfiguration
                    val b = gc.bounds
                    val ins = Toolkit.getDefaultToolkit().getScreenInsets(gc)
                    val awtTarget = Rectangle(
                        b.x + ins.left,
                        b.y + ins.top,
                        (b.width - ins.left - ins.right).coerceAtLeast(640),
                        (b.height - ins.top - ins.bottom).coerceAtLeast(520),
                    )
                    customMaximized = true
                    animateWindowBoundsInProcess(awtTarget)
                } else {
                    val restore = savedFloatingBounds ?: Rectangle(160, 100, 1360, 840)
                    customMaximized = false
                    if (windowState.placement == WindowPlacement.Maximized) {
                        windowState.placement = WindowPlacement.Floating
                    }
                    animateWindowBoundsInProcess(restore)
                }
            } else {
                windowState.placement = if (isMaximized) WindowPlacement.Floating else WindowPlacement.Maximized
            }
        }

        LaunchedEffect(wmManaged, isMaximized) {
            if (DesktopWinWmControl.isWindows) {
                val targetW = windowState.size.width.value.toInt().coerceAtLeast(460)
                val targetH = windowState.size.height.value.toInt().coerceAtLeast(560)
                val recenter = firstWmApply
                firstWmApply = false
                DesktopWinWmControl.applyAsync(
                    hwnd = window.windowHandle,
                    wmManaged = wmManaged,
                    logicalW = targetW,
                    logicalH = targetH,
                    maximized = isMaximized,
                    recenter = recenter,
                    ownerTitle = wmOwnerTitle,
                )
            }
        }

        // Single continuous shared-element morph fraction (0f = 再生バー, 1f = Full Player Screen)
        val wantFullPlayer = playerExpanded && playerUi.current != null && launchOverlay == LaunchOverlayMode.NONE
        val playerExpandP by animateFloatAsState(
            targetValue = if (wantFullPlayer) 1f else 0f,
            animationSpec = if (wantFullPlayer) M3.liquid() else M3.spatialDefault(),
            label = "playerExpandP",
        )

        // Lightweight GPU scale-only modal depth (zero full-window blur FBO allocation)
        val modalOpen = DesktopModalDepthState.openCount > 0
        val modalDepthP by animateFloatAsState(
            targetValue = if (modalOpen) 1f else 0f,
            animationSpec = spring(dampingRatio = 0.98f, stiffness = 260f),
            label = "modalDepthP",
        )

        SonivaMaterialTheme {
            val cs = MaterialTheme.colorScheme
            val themeWeights = LocalAppThemeWeights.current
            val borderShape = RoundedCornerShape(if (isMaximized) 0.dp else 10.dp)

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(cs.surface)
                    .graphicsLayer {
                        scaleX = windowContentScale.value
                        scaleY = windowContentScale.value
                        alpha = windowContentAlpha.value
                    }
                    .then(
                        // Reserve crisp industrial outer border strictly for Everything (Nothing OS) theme; Graphite is borderless!
                        if (!isMaximized && themeWeights.everything > 0.4f) {
                            Modifier.border(
                                width = 1.dp,
                                color = cs.outlineVariant.copy(alpha = 0.65f),
                                shape = borderShape,
                            )
                        } else Modifier,
                    ),
            ) {
                // 1-draw-call GPU ShaderBrush dot-matrix canvas when AppTheme == Everything!
                if (themeWeights.everything > 0.02f) {
                    val dotBrush = rememberEverythingDotBrush(
                        dotColor = cs.onSurface.copy(alpha = 0.11f * themeWeights.everything),
                        stepDp = 20.dp,
                        radiusDp = 0.85.dp,
                    )
                    Box(modifier = Modifier.fillMaxSize().background(dotBrush))
                }

                // 1) Main Underlying Workspace with macOS-Fluid Directional Tab & Push/Pop Transitions
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            val sc = 1f - 0.018f * modalDepthP
                            scaleX = sc
                            scaleY = sc
                            translationX = supernovaTremor.x
                            translationY = supernovaTremor.y
                        },
                ) {
                    val stageDest = StageNavDestination(
                        tab = activeTab,
                        browse = browseStack.lastOrNull(),
                        browseDepth = browseStack.size,
                    )
                    val isCrispTheme = themeWeights.graphite > 0.5f || themeWeights.everything > 0.5f
                    val isSolidTheme = themeWeights.solid > 0.5f

                    AnimatedContent(
                        targetState = stageDest,
                        transitionSpec = {
                            when {
                                // Push BrowseRoute: incoming slides from right, outgoing glides subtly left (parallax)
                                targetState.browseDepth > initialState.browseDepth -> {
                                    (slideInHorizontally(M3.spatialDefault()) { it / 12 } +
                                        scaleIn(M3.spatialDefault(), initialScale = 0.986f) +
                                        fadeIn(tween(185)))
                                        .togetherWith(
                                            slideOutHorizontally(M3.spatialFast()) { -it / 24 } +
                                                fadeOut(tween(125)),
                                        )
                                }
                                // Pop BrowseRoute: incoming returns from left, outgoing slides out to right
                                targetState.browseDepth < initialState.browseDepth -> {
                                    (slideInHorizontally(M3.spatialDefault()) { -it / 22 } +
                                        fadeIn(tween(175)))
                                        .togetherWith(
                                            slideOutHorizontally(M3.spatialFast()) { it / 13 } +
                                                scaleOut(tween(130), targetScale = 0.986f) +
                                                fadeOut(tween(120)),
                                        )
                                }
                                // Directional Tab Switch: HOME(0) <-> SEARCH(1) <-> LIBRARY(2) <-> SETTINGS(3)
                                else -> {
                                    val dir = if (targetState.tab.ordinal >= initialState.tab.ordinal) 1 else -1
                                    when {
                                        isCrispTheme -> {
                                            (slideInHorizontally(M3.spatialFast()) { dir * (it / 18) } +
                                                fadeIn(tween(150)))
                                                .togetherWith(
                                                    slideOutHorizontally(M3.spatialFast()) { -dir * (it / 24) } +
                                                        fadeOut(tween(110)),
                                                )
                                        }
                                        isSolidTheme -> {
                                            (slideInHorizontally(M3.liquid()) { dir * (it / 14) } +
                                                fadeIn(tween(210)))
                                                .togetherWith(
                                                    slideOutHorizontally(M3.spatialDefault()) { -dir * (it / 20) } +
                                                        fadeOut(tween(140)),
                                                )
                                        }
                                        else -> {
                                            (slideInHorizontally(M3.spatialDefault()) { dir * (it / 15) } +
                                                scaleIn(M3.spatialDefault(), initialScale = 0.988f) +
                                                fadeIn(tween(185)))
                                                .togetherWith(
                                                    slideOutHorizontally(M3.spatialFast()) { -dir * (it / 22) } +
                                                        fadeOut(tween(125)),
                                                )
                                        }
                                    }
                                }
                            }
                        },
                        label = "mainStage",
                    ) { dest ->
                        val route = dest.browse
                        if (route != null) {
                            DesktopBrowseScreen(
                                route = route,
                                playerUi = playerUi,
                                onBack = { if (browseStack.isNotEmpty()) browseStack.removeAt(browseStack.lastIndex) },
                                onBrowse = { browseStack.add(it) },
                                onToast = ::showToast,
                            )
                        } else {
                            when (dest.tab) {
                                DesktopTab.HOME -> DesktopHomeScreen(
                                    playerUi = playerUi,
                                    refreshKey = refreshKey,
                                    reassembleProgress = supernovaHomeReassembleP,
                                    onBrowse = { browseStack.add(it) },
                                    onToast = ::showToast,
                                )
                                DesktopTab.SEARCH -> DesktopSearchScreen(
                                    playerUi = playerUi,
                                    onBrowse = { browseStack.add(it) },
                                    onToast = ::showToast,
                                )
                                DesktopTab.LIBRARY -> DesktopLibraryScreen(
                                    playerUi = playerUi,
                                    onBrowse = { browseStack.add(it) },
                                    onOpenSettings = {
                                        browseStack.clear()
                                        requestedSettingsCat = DesktopSettingsCat.ACCOUNTS
                                        activeTab = DesktopTab.SETTINGS
                                    },
                                    onToast = ::showToast,
                                )
                                DesktopTab.SETTINGS -> DesktopSettingsScreen(
                                    playerUi = playerUi,
                                    stageGeo = stageGeo,
                                    snack = snack,
                                    updater = updater,
                                    requestedCategory = requestedSettingsCat,
                                    onConsumeRequestedCategory = { requestedSettingsCat = null },
                                    onSyncedChanged = { playerUi.syncFromPlayer(); refreshKey++ },
                                    onReopenSetupWizard = { launchOverlay = LaunchOverlayMode.INITIAL_SETUP },
                                    supernovaActive = supernovaActive,
                                    onStartSupernova = {
                                        supernovaInitialHoldReleased = false
                                        supernovaActive = true
                                    },
                                    onReleaseSupernovaHold = {
                                        supernovaInitialHoldReleased = true
                                    },
                                )
                            }
                        }
                    }
                }

                // 2) Seamless 7-Part Shared-Element Full Player Layer
                MobilePlayerMorphLayer(
                    playerUi = playerUi,
                    stageGeo = stageGeo,
                    expandP = playerExpandP,
                    isMaximized = isMaximized,
                    snack = snack,
                    onCollapse = { playerExpanded = false },
                    onBrowseAndCollapse = { route ->
                        playerExpanded = false
                        browseStack.add(route)
                    },
                    onOpenEqualizerSettings = {
                        playerExpanded = false
                        browseStack.clear()
                        requestedSettingsCat = DesktopSettingsCat.EQUALIZER
                        activeTab = DesktopTab.SETTINGS
                    },
                )

                // 3) Always-Visible Bottom Floating Dock ([Tabs] — [再生バー] — [Volume] — [Settings])
                if (launchOverlay == LaunchOverlayMode.NONE) {
                    SonivaFloatingBottomDock(
                        playerUi = playerUi,
                        stageGeo = stageGeo,
                        activeTab = activeTab,
                        hasBrowse = browseStack.isNotEmpty(),
                        playerExpandP = playerExpandP,
                        muted = muted,
                        hiddenForEasterEgg = supernovaHideDock,
                        onSelectTab = { tab ->
                            playerExpanded = false
                            browseStack.clear()
                            activeTab = tab
                        },
                        onExpandPlayer = { if (playerUi.current != null) playerExpanded = true },
                        onToggleMute = ::toggleMute,
                        onVolumeChange = ::setVolumeSmooth,
                        modifier = Modifier.align(Alignment.BottomCenter),
                    )
                }

                // 4) In-App Initial Setup Wizard / Update Complete Overlay
                AnimatedVisibility(
                    visible = launchOverlay != LaunchOverlayMode.NONE,
                    enter = fadeIn(tween(220)) + scaleIn(M3.spatialDefault(), initialScale = 0.985f),
                    exit = fadeOut(tween(180)) + scaleOut(tween(180), targetScale = 1.015f),
                ) {
                    var retainedMode by remember { mutableStateOf(launchOverlay) }
                    if (launchOverlay != LaunchOverlayMode.NONE) retainedMode = launchOverlay
                    SonivaDesktopSetupOverlay(
                        mode = retainedMode,
                        previousVersion = previousStoredVer,
                        playerUi = playerUi,
                        snack = snack,
                        onCompleted = {
                            launchOverlay = LaunchOverlayMode.NONE
                            refreshKey++
                        },
                    )
                }

                // 5) Latest Mobile GitHub Releases Update Modal Overlay
                SonivaUpdateDialogOverlay(
                    controller = updater,
                    snack = snack,
                )

                // 6) Transparent Overlaid Top Window Titlebar (zero divider seam; tints seamlessly with Full Player!)
                if (!supernovaActive) {
                    SonivaTitleBar(
                        isMaximized = isMaximized,
                        playerExpandP = playerExpandP,
                        ytmSynced = playerUi.ytmLoggedIn,
                        scSynced = playerUi.scLoggedIn,
                        discordConnected = DesktopDiscordIpc.isActive,
                        onMinimize = { requestAnimatedMinimize() },
                        onToggleMaximize = { toggleAnimatedMaximize() },
                        onClose = { requestAnimatedClose() },
                        modifier = Modifier.align(Alignment.TopCenter),
                    )
                }

                // 7) Mobile Pure-Slide Notification Chip / DSP Effect-Apply Progress Pill
                SonivaMobileNoticeChip(
                    controller = snack,
                    bottomInset = if (launchOverlay == LaunchOverlayMode.NONE) 88.dp else 28.dp,
                    usePlayerScheme = playerExpandP > 0.5f,
                    modifier = Modifier.align(Alignment.BottomCenter),
                )

                // 8) 120 Hz Sub-Stepped SUPERNOVA Easter Egg Overlay
                SonivaSupernovaOverlay(
                    active = supernovaActive,
                    initialHoldReleased = supernovaInitialHoldReleased,
                    stageGeo = stageGeo,
                    playerUi = playerUi,
                    onTremorOffset = { supernovaTremor = it },
                    onHideDockChanged = { supernovaHideDock = it },
                    onInputLockedChanged = { supernovaInputLocked = it },
                    onHomeReassembleProgress = { supernovaHomeReassembleP = it },
                    onSwitchToHome = {
                        playerExpanded = false
                        browseStack.clear()
                        requestedSettingsCat = null
                        activeTab = DesktopTab.HOME
                    },
                    onFinished = {
                        supernovaActive = false
                        supernovaHideDock = false
                        supernovaInputLocked = false
                        supernovaHomeReassembleP = 1f
                        supernovaTremor = Offset.Zero
                    },
                )

                // 9) 8-Edge / Corner Hardware Resize Grips (enables silky resizing even when WS_THICKFRAME is omitted!)
                if (!isMaximized && !supernovaActive) {
                    SonivaWindowResizeHandles()
                }
            }
        }
    }
}

/**
 * 8-direction borderless window resize grips driven by global screen mouse coordinates (`MouseInfo.getPointerInfo`),
 * allowing free, jitter-free edge & corner resizing while keeping `WS_THICKFRAME` cleared for tiling-WM immunity!
 */
@Composable
private fun WindowScope.SonivaWindowResizeHandles() {
    Box(modifier = Modifier.fillMaxSize()) {
        // Edges (avoiding top-right window close/max/min buttons!)
        WindowResizeGrip(
            dx = -1, dy = 0, cursor = Cursor.W_RESIZE_CURSOR,
            modifier = Modifier.align(Alignment.CenterStart).width(6.dp).fillMaxHeight().padding(vertical = 14.dp),
        )
        WindowResizeGrip(
            dx = 1, dy = 0, cursor = Cursor.E_RESIZE_CURSOR,
            modifier = Modifier.align(Alignment.CenterEnd).width(6.dp).fillMaxHeight().padding(vertical = 14.dp),
        )
        WindowResizeGrip(
            dx = 0, dy = 1, cursor = Cursor.S_RESIZE_CURSOR,
            modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(6.dp).padding(horizontal = 14.dp),
        )
        WindowResizeGrip(
            dx = 0, dy = -1, cursor = Cursor.N_RESIZE_CURSOR,
            modifier = Modifier.align(Alignment.TopStart).fillMaxWidth().padding(start = 14.dp, end = 136.dp).height(5.dp),
        )
        // 4 Corners
        WindowResizeGrip(
            dx = -1, dy = -1, cursor = Cursor.NW_RESIZE_CURSOR,
            modifier = Modifier.align(Alignment.TopStart).size(13.dp),
        )
        WindowResizeGrip(
            dx = 1, dy = -1, cursor = Cursor.NE_RESIZE_CURSOR,
            modifier = Modifier.align(Alignment.TopEnd).size(10.dp),
        )
        WindowResizeGrip(
            dx = -1, dy = 1, cursor = Cursor.SW_RESIZE_CURSOR,
            modifier = Modifier.align(Alignment.BottomStart).size(14.dp),
        )
        WindowResizeGrip(
            dx = 1, dy = 1, cursor = Cursor.SE_RESIZE_CURSOR,
            modifier = Modifier.align(Alignment.BottomEnd).size(14.dp),
        )
    }
}

@Composable
private fun WindowScope.WindowResizeGrip(
    dx: Int,
    dy: Int,
    cursor: Int,
    modifier: Modifier,
) {
    val icon = remember(cursor) { PointerIcon(Cursor.getPredefinedCursor(cursor)) }
    Box(
        modifier = modifier
            .pointerHoverIcon(icon)
            .pointerInput(dx, dy) {
                var startMouseX = 0
                var startMouseY = 0
                var startBounds = Rectangle()
                detectDragGestures(
                    onDragStart = {
                        val pt = MouseInfo.getPointerInfo()?.location ?: return@detectDragGestures
                        startMouseX = pt.x
                        startMouseY = pt.y
                        startBounds = window.bounds
                    },
                    onDrag = { change, _ ->
                        change.consume()
                        val pt = MouseInfo.getPointerInfo()?.location ?: return@detectDragGestures
                        val deltaX = pt.x - startMouseX
                        val deltaY = pt.y - startMouseY
                        val minW = window.minimumSize.width.coerceAtLeast(460)
                        val minH = window.minimumSize.height.coerceAtLeast(560)

                        var nx = startBounds.x
                        var ny = startBounds.y
                        var nw = startBounds.width
                        var nh = startBounds.height

                        if (dx > 0) {
                            nw = (startBounds.width + deltaX).coerceAtLeast(minW)
                        } else if (dx < 0) {
                            val clampedW = (startBounds.width - deltaX).coerceAtLeast(minW)
                            nx = startBounds.x + (startBounds.width - clampedW)
                            nw = clampedW
                        }

                        if (dy > 0) {
                            nh = (startBounds.height + deltaY).coerceAtLeast(minH)
                        } else if (dy < 0) {
                            val clampedH = (startBounds.height - deltaY).coerceAtLeast(minH)
                            ny = startBounds.y + (startBounds.height - clampedH)
                            nh = clampedH
                        }

                        if (nx != window.x || ny != window.y || nw != window.width || nh != window.height) {
                            window.setBounds(nx, ny, nw, nh)
                        }
                    },
                )
            },
    )
}
