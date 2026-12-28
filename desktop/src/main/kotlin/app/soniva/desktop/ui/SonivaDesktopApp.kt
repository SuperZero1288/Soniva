package app.soniva.desktop.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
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
import app.soniva.player.Player
import app.soniva.player.PlayerListener
import kotlinx.coroutines.delay
import java.awt.Dimension

/** Launches the Material 3 Compose Desktop Soniva application. */
fun launchSonivaDesktopApp() = application {
    DesktopMaterialThemeState.syncFromPrefs()
    val windowState = rememberWindowState(size = DpSize(1240.dp, 780.dp))
    val playerUi = remember { SonivaPlayerUiState() }

    var activeTab by remember { mutableStateOf(DesktopTab.HOME) }
    val browseStack = remember { mutableStateListOf<BrowseRoute>() }
    var requestedSettingsCat by remember { mutableStateOf<DesktopSettingsCat?>(null) }
    var playerExpanded by remember { mutableStateOf(false) }
    var refreshKey by remember { mutableStateOf(0) }
    var toastMsg by remember { mutableStateOf<String?>(null) }
    var muted by remember { mutableStateOf(false) }
    var savedVol by remember { mutableStateOf(1f) }

    fun showToast(msg: String) { toastMsg = msg }

    fun exitCleanly() {
        if (Prefs.stopOnTaskKill) {
            try { Player.stop() } catch (_: Throwable) { }
        }
        try { DesktopDiscordIpc.disconnect() } catch (_: Throwable) { }
        try { DesktopMasterMixer.shared.shutdown() } catch (_: Throwable) { }
        try { DesktopBootstrap.flushPrefs() } catch (_: Throwable) { }
        exitApplication()
    }

    LaunchedEffect(toastMsg) {
        if (toastMsg != null) {
            delay(2500L)
            toastMsg = null
        }
    }

    // Subscribe to :core Player state events + smooth 60fps progress & live BPM / Lyrics tick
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
            delay(33L)
        }
    }

    val appIconPainter = rememberVectorPainter(SonivaBrandIcon.vector)

    Window(
        onCloseRequest = { exitCleanly() },
        state = windowState,
        title = playerUi.current?.let { if (playerUi.isPlaying) "${it.title} — ${it.artistText} | Soniva" else "Soniva" } ?: "Soniva",
        icon = appIconPainter,
        undecorated = true,
        transparent = true,
        onPreviewKeyEvent = { ev ->
            if (ev.type != KeyEventType.KeyDown) return@Window false
            when {
                ev.key == Key.Escape -> {
                    when {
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
                Key.M -> {
                    if (muted) { muted = false; Player.setMasterVolume(savedVol) }
                    else { savedVol = playerUi.masterVolume.coerceAtLeast(0.1f); muted = true; Player.setMasterVolume(0f) }
                    playerUi.syncFromPlayer()
                    true
                }
                else -> false
            }
        },
    ) {
        window.minimumSize = Dimension(920, 600)
        val isMaximized = windowState.placement == WindowPlacement.Maximized
        // Material Extra-Large rounded window corners (28.dp) when floating/tiled
        val windowShape = RoundedCornerShape(if (isMaximized) 0.dp else M3.XL)

        SonivaMaterialTheme {
            val cs = MaterialTheme.colorScheme
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clip(windowShape)
                    .background(cs.surface)
                    .border(1.dp, cs.outlineVariant.copy(alpha = 0.36f), windowShape),
            ) {
                Column(modifier = Modifier.fillMaxSize()) {
                    // 1) Custom Material frameless desktop titlebar (always draggable at top)
                    SonivaTitleBar(
                        isMaximized = isMaximized,
                        ytmSynced = playerUi.ytmLoggedIn,
                        scSynced = playerUi.scLoggedIn,
                        discordConnected = DesktopDiscordIpc.isActive,
                        onMinimize = { windowState.isMinimized = true },
                        onToggleMaximize = {
                            windowState.placement = if (isMaximized) WindowPlacement.Floating else WindowPlacement.Maximized
                        },
                        onClose = { exitCleanly() },
                    )
                    HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.18f))

                    // 2) Full-width Main Workspace + Floating Bottom Bars + Expandable Landscape Player
                    Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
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
                                    requestedCategory = requestedSettingsCat,
                                    onConsumeRequestedCategory = { requestedSettingsCat = null },
                                    onSyncedChanged = { playerUi.syncFromPlayer(); refreshKey++ },
                                    onToast = ::showToast,
                                )
                            }
                        }

                        // 3) Mobile Floating Mini-Player Bar (left) + Independent Settings Button & Floating Tab Bar (right)
                        SonivaFloatingBottomDock(
                            playerUi = playerUi,
                            activeTab = activeTab,
                            hasBrowse = browseStack.isNotEmpty(),
                            playerExpanded = playerExpanded,
                            onSelectTab = { tab ->
                                browseStack.clear()
                                activeTab = tab
                            },
                            onExpandPlayer = { if (playerUi.current != null) playerExpanded = true },
                            modifier = Modifier.align(Alignment.BottomCenter),
                        )

                        // 4) Full Landscape-Style Material Player Screen (expands over workspace, lyrics/queue closed until requested)
                        androidx.compose.animation.AnimatedVisibility(
                            visible = playerExpanded && playerUi.current != null,
                            enter = fadeIn(M3.effectsDefault()) + slideInVertically(M3.liquid()) { it / 5 },
                            exit = fadeOut(tween(180)) + slideOutVertically(M3.spatialDefault()) { it / 4 },
                        ) {
                            MobileLandscapePlayerOverlay(
                                playerUi = playerUi,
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
                                onToast = ::showToast,
                            )
                        }
                    }
                }

                // 5) Floating Pill Toast
                AnimatedVisibility(
                    visible = toastMsg != null,
                    enter = fadeIn(tween(180)) + scaleIn(tween(200), initialScale = 0.92f),
                    exit = fadeOut(tween(160)),
                    modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = if (playerExpanded) 32.dp else 94.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(99.dp))
                            .background(cs.inverseSurface)
                            .padding(horizontal = 18.dp, vertical = 9.dp),
                    ) {
                        Text(toastMsg.orEmpty(), style = MaterialTheme.typography.labelLarge, color = cs.inverseOnSurface)
                    }
                }
            }
        }
    }
}
