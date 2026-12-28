package app.soniva.desktop.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPlacement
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
import java.awt.Dimension

/** Launches the Material 3 Expressive Compose Desktop Soniva application. */
fun launchSonivaDesktopApp() = application {
    DesktopMaterialThemeState.syncFromPrefs()
    val windowState = rememberWindowState(size = DpSize(1240.dp, 780.dp))
    val playerUi = remember { SonivaPlayerUiState() }
    val snack = remember { SonivaSnackController() }
    val stageGeo = remember { DesktopStageGeometry() }

    // On Windows, apply tiling-WM exemption (default OFF: wmManaged == false) BEFORE initial ShowWindow
    // so GlazeWM / komorebi / FancyZones never force Soniva full-size on startup!
    var windowReady by remember { mutableStateOf(!DesktopWinWmControl.isWindows) }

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
        try { DesktopBootstrap.flushPrefs() } catch (_: Throwable) { }
        exitApplication()
    }

    // Subscribe to :core Player state events + smooth 60fps progress & live BPM / Lyrics / Waveform tick
    DisposableEffect(Unit) {
        val listener = object : PlayerListener {
            override fun onPlayerState() = playerUi.syncFromPlayer()
        }
        Player.addListener(listener)
        Player.restore()
        if (Prefs.loggedIn) SonivaRuntime.bg({ Player.syncLikedIds() }) {}
        playerUi.syncFromPlayer()
        onDispose { Player.removeListener(listener) }
    }

    LaunchedEffect(Unit) {
        while (true) {
            playerUi.tickProgress()
            delay(if (playerUi.isPlaying) 40L else 250L)
        }
    }

    val appIconPainter = rememberVectorPainter(SonivaBrandIcon.vector)

    Window(
        onCloseRequest = { exitCleanly() },
        state = windowState,
        visible = windowReady,
        title = playerUi.current?.let { if (playerUi.isPlaying) "${it.title} — ${it.artistText} | Soniva" else "Soniva" } ?: "Soniva",
        icon = appIconPainter,
        undecorated = true,
        transparent = true,
        onPreviewKeyEvent = { ev ->
            if (ev.type != KeyEventType.KeyDown) return@Window false
            when {
                ev.key == Key.Escape -> {
                    when {
                        supernovaActive -> { supernovaActive = false; supernovaHideDock = false; supernovaTremor = Offset.Zero; true }
                        playerExpanded -> { playerExpanded = false; true }
                        browseStack.isNotEmpty() -> { browseStack.removeAt(browseStack.lastIndex); true }
                        else -> false
                    }
                }
                ev.isCtrlPressed && ev.key == Key.F -> {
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
            if (ev.type != KeyEventType.KeyDown || ev.isCtrlPressed) return@Window false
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
        // Allow resizing down to 460dp width so users can switch seamlessly into Portrait Mobile layout (height > width)!
        window.minimumSize = Dimension(460, 560)

        val wmManaged = DesktopMaterialThemeState.wmManaged
        LaunchedEffect(wmManaged) {
            if (DesktopWinWmControl.isWindows) {
                val targetW = windowState.size.width.value.toInt().coerceAtLeast(460)
                val targetH = windowState.size.height.value.toInt().coerceAtLeast(560)
                DesktopWinWmControl.apply(
                    hwnd = window.windowHandle,
                    wmManaged = wmManaged,
                    logicalW = if (!windowReady) 1240 else targetW,
                    logicalH = if (!windowReady) 780 else targetH,
                )
                if (!windowReady) {
                    windowState.placement = WindowPlacement.Floating
                    windowState.size = DpSize(1240.dp, 780.dp)
                    windowReady = true
                }
            }
        }

        val isMaximized = windowState.placement == WindowPlacement.Maximized
        val windowShape = RoundedCornerShape(if (isMaximized) 0.dp else M3.XL)

        // Single continuous shared-element morph fraction (0f = 再生バー, 1f = Full Player Screen)
        val wantFullPlayer = playerExpanded && playerUi.current != null
        val playerExpandP by animateFloatAsState(
            targetValue = if (wantFullPlayer) 1f else 0f,
            animationSpec = if (wantFullPlayer) M3.liquid() else M3.spatialDefault(),
            label = "playerExpandP",
        )

        // Lightweight GPU scale-only modal depth (zero full-window blur FBO allocation and never blurs internal sheets!)
        val modalOpen = DesktopModalDepthState.openCount > 0 && playerExpanded
        val modalDepthP by animateFloatAsState(
            targetValue = if (modalOpen) 1f else 0f,
            animationSpec = spring(dampingRatio = 0.94f, stiffness = 220f),
            label = "modalDepthP",
        )

        SonivaMaterialTheme {
            val cs = MaterialTheme.colorScheme
            val themeWeights = LocalAppThemeWeights.current
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clip(windowShape)
                    .background(cs.surface)
                    .border(
                        width = if (themeWeights.everything > 0.4f || themeWeights.graphite > 0.4f) 1.2.dp else 1.dp,
                        color = cs.outlineVariant.copy(alpha = 0.34f + 0.36f * (themeWeights.everything + themeWeights.graphite)),
                        shape = windowShape,
                    ),
            ) {
                // Subtle Nothing OS industrial dot-matrix canvas when AppTheme == Everything!
                if (themeWeights.everything > 0.02f) {
                    val dotCol = cs.onSurface.copy(alpha = 0.11f * themeWeights.everything)
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val step = 20.dp.toPx()
                        val r = 0.85.dp.toPx()
                        var y = step * 0.5f
                        while (y < size.height) {
                            var x = step * 0.5f
                            while (x < size.width) {
                                drawCircle(dotCol, r, Offset(x, y))
                                x += step
                            }
                            y += step
                        }
                    }
                }

                // 1) Main Underlying Workspace (fills 100% from y=0 behind transparent titlebar to bottom edge!)
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            val sc = 1f - 0.022f * modalDepthP
                            scaleX = sc
                            scaleY = sc
                            translationX = supernovaTremor.x
                            translationY = supernovaTremor.y
                        },
                ) {
                    val currentBrowse = browseStack.lastOrNull()
                    AnimatedContent(
                        targetState = currentBrowse ?: activeTab,
                        transitionSpec = {
                            (fadeIn(tween(220, easing = FastOutSlowInEasing)) + scaleIn(tween(240), initialScale = 0.988f))
                                .togetherWith(fadeOut(tween(140)))
                        },
                        label = "mainStage",
                    ) { dest ->
                        when (dest) {
                            is BrowseRoute -> DesktopBrowseScreen(
                                route = dest,
                                playerUi = playerUi,
                                onBack = { if (browseStack.isNotEmpty()) browseStack.removeAt(browseStack.lastIndex) },
                                onBrowse = { browseStack.add(it) },
                                onToast = ::showToast,
                            )
                            DesktopTab.HOME -> DesktopHomeScreen(
                                playerUi = playerUi,
                                refreshKey = refreshKey,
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
                                requestedCategory = requestedSettingsCat,
                                onConsumeRequestedCategory = { requestedSettingsCat = null },
                                onSyncedChanged = { playerUi.syncFromPlayer(); refreshKey++ },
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

                // 2) Seamless Morphing Full Player Layer (expands from 再生バー to 100% window including top chrome!)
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

                // 3) Always-Visible Bottom Floating Dock ([Tabs] — [再生バー] — [Volume] — [Settings]):
                //    Stays visible & interactive even on the Full Player; clicking any tab or Settings collapses
                //    the Full Player smoothly back into 再生バー and switches to that tab!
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

                // 4) Transparent Overlaid Top Window Titlebar (zero divider seam; tints seamlessly with Full Player!)
                if (!supernovaActive) {
                    SonivaTitleBar(
                        isMaximized = isMaximized,
                        playerExpandP = playerExpandP,
                        ytmSynced = playerUi.ytmLoggedIn,
                        scSynced = playerUi.scLoggedIn,
                        discordConnected = DesktopDiscordIpc.isActive,
                        onMinimize = { windowState.isMinimized = true },
                        onToggleMaximize = {
                            windowState.placement = if (isMaximized) WindowPlacement.Floating else WindowPlacement.Maximized
                        },
                        onClose = { exitCleanly() },
                        modifier = Modifier.align(Alignment.TopCenter),
                    )
                }

                // 5) Mobile Pure-Slide Notification Chip / DSP Effect-Apply Progress Pill
                SonivaMobileNoticeChip(
                    controller = snack,
                    bottomInset = 88.dp,
                    usePlayerScheme = playerExpandP > 0.5f,
                    modifier = Modifier.align(Alignment.BottomCenter),
                )

                // 6) 120 Hz Sub-Stepped SUPERNOVA Easter Egg Overlay
                SonivaSupernovaOverlay(
                    active = supernovaActive,
                    initialHoldReleased = supernovaInitialHoldReleased,
                    stageGeo = stageGeo,
                    playerUi = playerUi,
                    onTremorOffset = { supernovaTremor = it },
                    onHideDockChanged = { supernovaHideDock = it },
                    onSwitchToHome = {
                        playerExpanded = false
                        browseStack.clear()
                        requestedSettingsCat = null
                        activeTab = DesktopTab.HOME
                    },
                    onFinished = {
                        supernovaActive = false
                        supernovaHideDock = false
                        supernovaTremor = Offset.Zero
                    },
                )
            }
        }
    }
}
