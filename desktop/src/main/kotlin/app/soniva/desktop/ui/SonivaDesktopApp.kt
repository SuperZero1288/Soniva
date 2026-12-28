package app.soniva.desktop.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import app.soniva.Prefs
import app.soniva.SonivaRuntime
import app.soniva.desktop.DesktopBootstrap
import app.soniva.desktop.DesktopDiscordIpc
import app.soniva.desktop.DesktopLocalLibrary
import app.soniva.desktop.DesktopMasterMixer
import app.soniva.model.CamelotKey
import app.soniva.net.LocalLyricsStore
import app.soniva.net.SoundCloud
import app.soniva.net.YTM
import app.soniva.player.PState
import app.soniva.player.Player
import app.soniva.player.PlayerListener
import app.soniva.player.Repeat
import app.soniva.ui.Ic
import kotlinx.coroutines.delay
import java.awt.Cursor
import java.awt.Dimension
import java.awt.FileDialog
import java.awt.Frame
import java.awt.MouseInfo
import java.io.File
import kotlin.math.roundToInt

/** Launches the modern GPU-accelerated Compose Desktop Soniva application. */
fun launchSonivaDesktopApp() = application {
    DesktopMaterialThemeState.syncFromPrefs()
    val windowState = rememberWindowState(size = DpSize(1240.dp, 780.dp))
    val playerUi = remember { SonivaPlayerUiState() }

    var activeTab by remember { mutableStateOf(DesktopTab.HOME) }
    val browseStack = remember { mutableStateListOf<BrowseRoute>() }
    var rightDrawerMode by remember { mutableStateOf(1) } // 0=closed, 1=Lyrics, 2=Queue
    var immersiveOpen by remember { mutableStateOf(false) }
    var refreshKey by remember { mutableStateOf(0) }
    var toastMsg by remember { mutableStateOf<String?>(null) }
    var muted by remember { mutableStateOf(false) }
    var savedVol by remember { mutableStateOf(1f) }

    fun showToast(msg: String) { toastMsg = msg }

    fun exitCleanly() {
        try { Player.stop() } catch (_: Throwable) { }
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

    Window(
        onCloseRequest = { exitCleanly() },
        state = windowState,
        title = playerUi.current?.let { if (playerUi.isPlaying) "${it.title} — ${it.artistText} | Soniva" else "Soniva" } ?: "Soniva",
        undecorated = true,
        onPreviewKeyEvent = { ev ->
            if (ev.type != KeyEventType.KeyDown) return@Window false
            when {
                ev.key == Key.Escape -> {
                    when {
                        immersiveOpen -> { immersiveOpen = false; true }
                        browseStack.isNotEmpty() -> { browseStack.removeAt(browseStack.lastIndex); true }
                        else -> false
                    }
                }
                ev.isCtrlPressed && ev.key == Key.F -> {
                    immersiveOpen = false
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
            when (ev.key) {
                Key.Spacebar -> { Player.toggle(); true }
                Key.DirectionRight -> { Player.seekTo((Player.position + 5_000L).coerceAtMost(Player.duration.coerceAtLeast(0L))); true }
                Key.DirectionLeft -> { Player.seekTo((Player.position - 5_000L).coerceAtLeast(0L)); true }
                Key.M -> {
                    if (muted) { muted = false; Player.setMasterVolume(savedVol) }
                    else { savedVol = playerUi.masterVolume.coerceAtLeast(0.1f); muted = true; Player.setMasterVolume(0f) }
                    playerUi.syncFromPlayer()
                    true
                }
                Key.L -> { rightDrawerMode = if (rightDrawerMode == 1) 0 else 1; true }
                else -> false
            }
        },
    ) {
        window.minimumSize = Dimension(940, 600)

        SonivaMaterialTheme {
            val cs = MaterialTheme.colorScheme
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(cs.surface)
                    .border(1.dp, cs.outlineVariant.copy(alpha = 0.30f)),
            ) {
                Column(modifier = Modifier.fillMaxSize()) {
                    // 1) Custom frameless modern desktop titlebar
                    SonivaTitleBar(
                        isMaximized = windowState.placement == WindowPlacement.Maximized,
                        ytmSynced = playerUi.ytmLoggedIn,
                        scSynced = playerUi.scLoggedIn,
                        discordConnected = DesktopDiscordIpc.isActive,
                        onMinimize = { windowState.isMinimized = true },
                        onToggleMaximize = {
                            windowState.placement = if (windowState.placement == WindowPlacement.Maximized) {
                                WindowPlacement.Floating
                            } else WindowPlacement.Maximized
                        },
                        onClose = { exitCleanly() },
                    )
                    HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.22f))

                    // 2) Main 3-Zone PC Workspace (Sidebar | Main Stage | Collapsible Lyrics & Queue Drawer)
                    Row(modifier = Modifier.weight(1f).fillMaxWidth()) {
                        DesktopSidebar(
                            activeTab = activeTab,
                            hasBrowse = browseStack.isNotEmpty(),
                            onSelectTab = { t ->
                                browseStack.clear()
                                activeTab = t
                            },
                            onOpenLocalFile = {
                                val fd = FileDialog(null as Frame?, "音声ファイルを開く", FileDialog.LOAD).apply { isVisible = true }
                                if (fd.file != null && fd.directory != null) {
                                    val sg = DesktopLocalLibrary.registerFile(File(fd.directory, fd.file))
                                    Player.playQueue(listOf(sg), 0, sg.title)
                                }
                            },
                        )
                        VerticalDivider(color = cs.outlineVariant.copy(alpha = 0.20f))

                        // Center stage with smooth AnimatedContent transitions
                        Box(modifier = Modifier.weight(1f).fillMaxHeight()) {
                            val currentBrowse = browseStack.lastOrNull()
                            AnimatedContent(
                                targetState = currentBrowse ?: activeTab,
                                transitionSpec = {
                                    (fadeIn(tween(220, easing = FastOutSlowInEasing)) + scaleIn(tween(240), initialScale = 0.985f))
                                        .togetherWith(fadeOut(tween(150)))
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
                                        onOpenSettings = { activeTab = DesktopTab.SETTINGS },
                                        onToast = ::showToast,
                                    )
                                    DesktopTab.SETTINGS -> DesktopSettingsScreen(
                                        playerUi = playerUi,
                                        onSyncedChanged = { playerUi.syncFromPlayer(); refreshKey++ },
                                        onToast = ::showToast,
                                    )
                                }
                            }
                        }

                        // Collapsible Right Drawer: Synced Lyrics / Queue
                        AnimatedVisibility(
                            visible = rightDrawerMode != 0,
                            enter = expandHorizontally(tween(260, easing = FastOutSlowInEasing)) + fadeIn(tween(220)),
                            exit = shrinkHorizontally(tween(200, easing = FastOutSlowInEasing)) + fadeOut(tween(160)),
                        ) {
                            Row(modifier = Modifier.fillMaxHeight()) {
                                VerticalDivider(color = cs.outlineVariant.copy(alpha = 0.20f))
                                DesktopContextDrawer(
                                    mode = rightDrawerMode,
                                    playerUi = playerUi,
                                    onSwitchMode = { rightDrawerMode = it },
                                    onToast = ::showToast,
                                )
                            }
                        }
                    }

                    // 3) Modern Bottom Desktop Player Dock
                    HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.25f))
                    DesktopPlayerDock(
                        playerUi = playerUi,
                        rightDrawerMode = rightDrawerMode,
                        muted = muted,
                        onToggleLyrics = { rightDrawerMode = if (rightDrawerMode == 1) 0 else 1 },
                        onToggleQueue = { rightDrawerMode = if (rightDrawerMode == 2) 0 else 2 },
                        onOpenImmersive = { if (playerUi.current != null) immersiveOpen = true },
                        onToggleMute = {
                            if (!muted) { savedVol = playerUi.masterVolume; muted = true; Player.setMasterVolume(0f) }
                            else { muted = false; Player.setMasterVolume(savedVol) }
                            playerUi.syncFromPlayer()
                        },
                        onVolumeChange = { v -> muted = false; Player.setMasterVolume(v); playerUi.masterVolume = v },
                        onToast = ::showToast,
                    )
                }

                // 4) Full-Screen Immersive Now Playing View (Blurred Artwork + Rolling BPM + Giant Synced Lyrics)
                AnimatedVisibility(
                    visible = immersiveOpen,
                    enter = fadeIn(tween(280, easing = FastOutSlowInEasing)) + scaleIn(tween(300), initialScale = 0.96f),
                    exit = fadeOut(tween(220, easing = FastOutSlowInEasing)) + scaleOut(tween(220), targetScale = 0.97f),
                ) {
                    ImmersiveNowPlayingOverlay(
                        playerUi = playerUi,
                        onClose = { immersiveOpen = false },
                        onToast = ::showToast,
                    )
                }

                // 5) Floating Pill Toast
                AnimatedVisibility(
                    visible = toastMsg != null,
                    enter = fadeIn(tween(180)) + scaleIn(tween(200), initialScale = 0.92f),
                    exit = fadeOut(tween(160)),
                    modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 104.dp),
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

                // 6) Edge & corner drag-resize grips for frameless floating window
                if (windowState.placement == WindowPlacement.Floating) {
                    var startPt by remember { mutableStateOf<java.awt.Point?>(null) }
                    var startSize by remember { mutableStateOf(windowState.size) }
                    fun beginResize() {
                        startPt = MouseInfo.getPointerInfo()?.location
                        startSize = windowState.size
                    }
                    fun applyResize(resizeW: Boolean, resizeH: Boolean) {
                        val p0 = startPt ?: return
                        val p1 = MouseInfo.getPointerInfo()?.location ?: return
                        val w = if (resizeW) (startSize.width + (p1.x - p0.x).dp).coerceAtLeast(940.dp) else startSize.width
                        val h = if (resizeH) (startSize.height + (p1.y - p0.y).dp).coerceAtLeast(600.dp) else startSize.height
                        windowState.size = DpSize(w, h)
                    }
                    Box(
                        Modifier.align(Alignment.CenterEnd).fillMaxHeight().width(6.dp)
                            .pointerHoverIcon(PointerIcon(Cursor.getPredefinedCursor(Cursor.E_RESIZE_CURSOR)))
                            .pointerInput(Unit) { detectDragGestures(onDragStart = { beginResize() }) { _, _ -> applyResize(true, false) } },
                    )
                    Box(
                        Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(6.dp)
                            .pointerHoverIcon(PointerIcon(Cursor.getPredefinedCursor(Cursor.S_RESIZE_CURSOR)))
                            .pointerInput(Unit) { detectDragGestures(onDragStart = { beginResize() }) { _, _ -> applyResize(false, true) } },
                    )
                    Box(
                        Modifier.align(Alignment.BottomEnd).size(14.dp)
                            .pointerHoverIcon(PointerIcon(Cursor.getPredefinedCursor(Cursor.SE_RESIZE_CURSOR)))
                            .pointerInput(Unit) { detectDragGestures(onDragStart = { beginResize() }) { _, _ -> applyResize(true, true) } },
                    )
                }
            }
        }
    }
}

@Composable
private fun DesktopSidebar(
    activeTab: DesktopTab,
    hasBrowse: Boolean,
    onSelectTab: (DesktopTab) -> Unit,
    onOpenLocalFile: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Column(
        modifier = Modifier
            .width(214.dp)
            .fillMaxHeight()
            .background(cs.surfaceContainerLowest)
            .padding(horizontal = 12.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        SidebarNavRow("ホーム", Ic.HOME, Ic.HOME_O, activeTab == DesktopTab.HOME && !hasBrowse) { onSelectTab(DesktopTab.HOME) }
        SidebarNavRow("検索", Ic.SEARCH, Ic.SEARCH, activeTab == DesktopTab.SEARCH && !hasBrowse) { onSelectTab(DesktopTab.SEARCH) }
        SidebarNavRow("ライブラリ", Ic.LIBRARY, Ic.LIBRARY_O, activeTab == DesktopTab.LIBRARY && !hasBrowse) { onSelectTab(DesktopTab.LIBRARY) }
        SidebarNavRow("同期・設定", Ic.SETTINGS, Ic.SETTINGS, activeTab == DesktopTab.SETTINGS && !hasBrowse) { onSelectTab(DesktopTab.SETTINGS) }

        Spacer(Modifier.weight(1f))
        HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.22f), modifier = Modifier.padding(vertical = 8.dp))
        SidebarNavRow("ローカル曲を開く", Ic.FOLDER, Ic.FOLDER, false, onClick = onOpenLocalFile)
    }
}

@Composable
private fun SidebarNavRow(
    label: String,
    activeIcon: String,
    inactiveIcon: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val bg by animateColorAsState(
        targetValue = when {
            selected -> cs.secondaryContainer
            hovered -> cs.surfaceContainerHigh
            else -> Color.Transparent
        },
        animationSpec = tween(160),
        label = "navBg",
    )
    val fg by animateColorAsState(
        targetValue = if (selected) cs.onSecondaryContainer else if (hovered) cs.onSurface else cs.onSurfaceVariant,
        animationSpec = tween(160),
        label = "navFg",
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(42.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(bg)
            .hoverable(interaction)
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        SonivaIcon(if (selected) activeIcon else inactiveIcon, modifier = Modifier.size(19.dp), tint = fg)
        Text(
            text = label,
            style = MaterialTheme.typography.titleSmall.copy(fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium),
            color = fg,
        )
    }
}

/** Collapsible right drawer with Apple-Music/Spotify-grade synced Lyrics & Queue. */
@Composable
private fun DesktopContextDrawer(
    mode: Int,
    playerUi: SonivaPlayerUiState,
    onSwitchMode: (Int) -> Unit,
    onToast: (String) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Column(
        modifier = Modifier
            .width(344.dp)
            .fillMaxHeight()
            .background(cs.surfaceContainerLowest)
            .padding(14.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FilterPill("歌詞", mode == 1) { onSwitchMode(1) }
            FilterPill("キュー (${playerUi.queue.size})", mode == 2) { onSwitchMode(2) }
            Spacer(Modifier.weight(1f))
            if (mode == 1 && playerUi.current != null) {
                SonivaIconBtn(Ic.FOLDER, size = 32.dp, iconSize = 16.dp) {
                    val vid = playerUi.current?.videoId ?: return@SonivaIconBtn
                    val fd = FileDialog(null as Frame?, "歌詞ファイル (.lrc / .txt) を選択", FileDialog.LOAD).apply { isVisible = true }
                    if (fd.file != null && fd.directory != null) {
                        val res = LocalLyricsStore.save(vid, File(fd.directory, fd.file).readBytes())
                        if (res != null) {
                            Player.reloadCurrentLyrics()
                            onToast("ローカル歌詞を読み込みました")
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(14.dp))
        if (mode == 1) {
            SyncedLyricsList(playerUi = playerUi, largeStyle = false, modifier = Modifier.weight(1f).fillMaxWidth())
        } else {
            LazyColumn(modifier = Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                itemsIndexed(playerUi.queue) { idx, sg ->
                    val isCur = idx == playerUi.queueIndex
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (isCur) cs.primaryContainer.copy(alpha = 0.42f) else Color.Transparent)
                            .pointerHoverIcon(PointerIcon.Hand)
                            .clickable { Player.playAt(idx) }
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        SonivaArtwork(url = sg.thumb, modifier = Modifier.size(38.dp), cornerRadius = 7.dp, fetchSizePx = 96)
                        Column(modifier = Modifier.weight(1f)) {
                            Text(sg.title, style = MaterialTheme.typography.titleSmall, color = if (isCur) cs.primary else cs.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(sg.artistText, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        SonivaIconBtn(Ic.CLOSE, size = 26.dp, iconSize = 14.dp) { Player.removeAt(idx); playerUi.syncFromPlayer() }
                    }
                }
            }
        }
    }
}

/** Smoothly scrolling, animated active-line synced lyrics viewer (supports Subeana GenZenGothicKai + click-to-seek). */
@Composable
fun SyncedLyricsList(
    playerUi: SonivaPlayerUiState,
    largeStyle: Boolean,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val lyr = playerUi.currentLyrics
    val listState = rememberLazyListState()

    if (lyr == null) {
        Box(modifier = modifier, contentAlignment = Alignment.Center) {
            Text(
                text = when {
                    playerUi.current == null -> "曲を再生すると歌詞が表示されます"
                    playerUi.lyricsResolved -> "この曲の歌詞はありません"
                    else -> "歌詞を検索中…"
                },
                style = MaterialTheme.typography.bodyLarge,
                color = cs.onSurfaceVariant,
            )
        }
        return
    }

    val activeIdx = remember(lyr, playerUi.positionMs) {
        if (!lyr.isSynced) -1
        else {
            var hit = -1
            for (i in lyr.lines.indices) {
                if (lyr.lines[i].startMs <= playerUi.positionMs + 140L) hit = i else break
            }
            hit
        }
    }

    LaunchedEffect(activeIdx) {
        if (activeIdx >= 0) {
            listState.animateScrollToItem((activeIdx - 2).coerceAtLeast(0))
        }
    }

    val fontFam = if (lyr.subeanaStyle) SonivaFonts.genZen else SonivaFonts.sans
    val baseSp = if (largeStyle) 24.sp else 17.sp

    LazyColumn(
        state = listState,
        modifier = modifier,
        contentPadding = PaddingValues(vertical = 18.dp, horizontal = 6.dp),
        verticalArrangement = Arrangement.spacedBy(if (largeStyle) 18.dp else 12.dp),
    ) {
        item {
            Text(
                text = lyr.formatLabel + if (lyr.subeanaStyle) " ・ 源全ゴシック改" else "",
                style = MaterialTheme.typography.labelSmall,
                color = cs.onSurfaceVariant.copy(alpha = 0.7f),
            )
        }
        if (lyr.isSynced) {
            itemsIndexed(lyr.lines) { idx, line ->
                val isActive = idx == activeIdx
                val isPast = activeIdx >= 0 && idx < activeIdx
                val alpha by animateFloatAsState(
                    targetValue = when {
                        isActive -> 1f
                        isPast -> 0.30f
                        else -> 0.50f
                    },
                    animationSpec = tween(260),
                    label = "lyrA",
                )
                val scale by animateFloatAsState(
                    targetValue = if (isActive) 1.03f else 0.98f,
                    animationSpec = spring(dampingRatio = 0.75f, stiffness = Spring.StiffnessMediumLow),
                    label = "lyrS",
                )
                Text(
                    text = line.text.ifBlank { "♪" },
                    fontFamily = fontFam,
                    fontSize = baseSp,
                    lineHeight = baseSp * 1.4f,
                    fontWeight = if (isActive) FontWeight.Bold else FontWeight.SemiBold,
                    color = cs.onSurface.copy(alpha = alpha),
                    modifier = Modifier
                        .fillMaxWidth()
                        .graphicsLayer { scaleX = scale; scaleY = scale }
                        .clip(RoundedCornerShape(10.dp))
                        .pointerHoverIcon(PointerIcon.Hand)
                        .clickable { Player.seekTo(line.startMs) }
                        .padding(vertical = 3.dp, horizontal = 4.dp),
                )
            }
        } else {
            items(lyr.plainText.lines()) { ln ->
                Text(
                    text = ln.ifEmpty { " " },
                    fontFamily = fontFam,
                    fontSize = if (largeStyle) 18.sp else 14.5.sp,
                    lineHeight = if (largeStyle) 28.sp else 22.sp,
                    color = cs.onSurface.copy(alpha = 0.88f),
                )
            }
        }
    }
}

/** Persistent bottom desktop playback dock (artwork, title/artist, rolling BPM, transport, wavy seekbar, volume). */
@Composable
private fun DesktopPlayerDock(
    playerUi: SonivaPlayerUiState,
    rightDrawerMode: Int,
    muted: Boolean,
    onToggleLyrics: () -> Unit,
    onToggleQueue: () -> Unit,
    onOpenImmersive: () -> Unit,
    onToggleMute: () -> Unit,
    onVolumeChange: (Float) -> Unit,
    onToast: (String) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val song = playerUi.current
    val liked = song != null && song.videoId in playerUi.likedIds
    val playCorner by animateDpAsState(if (playerUi.isPlaying) 14.dp else 22.dp, spring(stiffness = Spring.StiffnessMedium), label = "playRad")

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(86.dp)
            .background(cs.surfaceContainerLow)
            .padding(horizontal = 18.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        // Left: Artwork + Title/Artist + Rolling BPM + Like
        Row(
            modifier = Modifier.width(320.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SonivaArtwork(
                url = song?.thumb,
                modifier = Modifier
                    .size(54.dp)
                    .pointerHoverIcon(PointerIcon.Hand)
                    .clickable(onClick = onOpenImmersive),
                cornerRadius = 11.dp,
                fetchSizePx = 256,
                extractSeed = true,
                onSeedExtracted = { seed -> DesktopMaterialThemeState.adaptiveSeed = seed },
            )
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = song?.title ?: "再生していません",
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = cs.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.pointerHoverIcon(PointerIcon.Hand).clickable(onClick = onOpenImmersive),
                )
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    val sub = when {
                        playerUi.state == PState.ERROR -> playerUi.errorMsg ?: "再生エラー"
                        playerUi.state == PState.LOADING -> "読み込み中…"
                        song != null -> song.artistText
                        else -> "曲を選択して再生"
                    }
                    Text(
                        text = sub,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (playerUi.state == PState.ERROR) cs.error else cs.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    playerUi.currentBpm?.let { b ->
                        RollingBpmPill(b.bpmAt(playerUi.positionMs).roundToInt(), CamelotKey.toCamelot(b.key))
                    }
                }
            }
            if (song != null && !song.videoId.startsWith("local:")) {
                SonivaIconBtn(
                    iconPath = if (liked) Ic.FAV else Ic.FAV_O,
                    size = 34.dp,
                    iconSize = 18.dp,
                    contentColor = if (liked) cs.primary else cs.onSurfaceVariant,
                ) {
                    SonivaRuntime.bg({
                        if (SoundCloud.isTrack(song.videoId)) SoundCloud.like(SoundCloud.trackId(song.videoId), !liked)
                        else YTM.like(song.videoId, !liked)
                    }) { r ->
                        if (r.isSuccess) {
                            if (!liked) Player.likedIds.add(song.videoId) else Player.likedIds.remove(song.videoId)
                            playerUi.syncFromPlayer()
                            onToast(if (!liked) "高く評価しました" else "評価を解除しました")
                        }
                    }
                }
            }
        }

        // Center: Transport + Animated Wavy Seekbar
        Column(
            modifier = Modifier.weight(1f),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                SonivaIconBtn(Ic.SHUFFLE, size = 32.dp, iconSize = 17.dp, contentColor = if (playerUi.shuffle) cs.primary else cs.onSurfaceVariant) {
                    Player.toggleShuffle()
                }
                SonivaIconBtn(Ic.PREV, size = 34.dp, iconSize = 19.dp, contentColor = cs.onSurface) { Player.previous() }
                SonivaIconBtn(
                    iconPath = if (playerUi.isPlaying) Ic.PAUSE else Ic.PLAY,
                    size = 42.dp,
                    iconSize = 22.dp,
                    containerColor = cs.primary,
                    contentColor = cs.onPrimary,
                    cornerRadius = playCorner,
                ) { Player.toggle() }
                SonivaIconBtn(Ic.NEXT, size = 34.dp, iconSize = 19.dp, contentColor = cs.onSurface) { Player.next() }
                SonivaIconBtn(
                    iconPath = if (playerUi.repeat == Repeat.ONE) Ic.REPEAT_ONE else Ic.REPEAT,
                    size = 32.dp,
                    iconSize = 17.dp,
                    contentColor = if (playerUi.repeat != Repeat.OFF) cs.primary else cs.onSurfaceVariant,
                ) { Player.cycleRepeat() }
            }
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(fmtTimeMs(playerUi.positionMs), style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant)
                SonivaWavySeekBar(
                    positionMs = playerUi.positionMs,
                    durationMs = playerUi.durationMs,
                    bufferedFraction = playerUi.bufferedFraction,
                    isPlaying = playerUi.isPlaying,
                    onSeekMs = { Player.seekTo(it) },
                    modifier = Modifier.weight(1f),
                )
                Text(fmtTimeMs(playerUi.durationMs), style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant)
            }
        }

        // Right: Lyrics / Queue / Immersive / Volume
        Row(
            modifier = Modifier.width(260.dp),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SonivaIconBtn(Ic.LYRICS, size = 34.dp, iconSize = 18.dp, contentColor = if (rightDrawerMode == 1) cs.primary else cs.onSurfaceVariant, onClick = onToggleLyrics)
            SonivaIconBtn(Ic.QUEUE, size = 34.dp, iconSize = 18.dp, contentColor = if (rightDrawerMode == 2) cs.primary else cs.onSurfaceVariant, onClick = onToggleQueue)
            SonivaIconBtn(Ic.FULLSCREEN, size = 34.dp, iconSize = 18.dp, contentColor = cs.onSurfaceVariant, onClick = onOpenImmersive)
            Spacer(Modifier.width(4.dp))
            SonivaIconBtn(Ic.SPEAKER, size = 32.dp, iconSize = 17.dp, contentColor = if (muted) cs.error else cs.onSurfaceVariant, onClick = onToggleMute)
            Slider(
                value = if (muted) 0f else playerUi.masterVolume,
                onValueChange = onVolumeChange,
                modifier = Modifier.width(88.dp),
                colors = SliderDefaults.colors(
                    thumbColor = cs.primary,
                    activeTrackColor = cs.primary,
                    inactiveTrackColor = cs.onSurface.copy(alpha = 0.16f),
                ),
            )
        }
    }
}

/** Full-Screen Immersive Material Now Playing View: Blurred artwork + Large Jacket + Rolling BPM + Giant Synced Lyrics. */
@Composable
private fun ImmersiveNowPlayingOverlay(
    playerUi: SonivaPlayerUiState,
    onClose: () -> Unit,
    onToast: (String) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val song = playerUi.current
    var blurred by remember(song?.thumb) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(song?.thumb) {
        DesktopArtCache.loadBlurredBackdropAsync(song?.thumb) { blurred = it }
    }
    val playCorner by animateDpAsState(if (playerUi.isPlaying) 18.dp else 30.dp, spring(stiffness = Spring.StiffnessMedium), label = "immPlayR")

    Box(modifier = Modifier.fillMaxSize().background(cs.surface)) {
        blurred?.let { bmp ->
            Image(
                bitmap = bmp,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize().graphicsLayer { alpha = 0.55f },
            )
            Box(
                modifier = Modifier.fillMaxSize().background(
                    Brush.verticalGradient(listOf(cs.surface.copy(alpha = 0.58f), cs.surface.copy(alpha = 0.78f), cs.surfaceContainerLowest.copy(alpha = 0.94f))),
                ),
            )
        }

        Column(modifier = Modifier.fillMaxSize().padding(28.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                SonivaIconBtn(Ic.DOWN, size = 40.dp, iconSize = 22.dp, containerColor = cs.surfaceContainerHigh.copy(alpha = 0.6f), contentColor = cs.onSurface, onClick = onClose)
                playerUi.currentBpm?.let { b ->
                    RollingBpmPill(b.bpmAt(playerUi.positionMs).roundToInt(), CamelotKey.toCamelot(b.key))
                }
            }

            Row(
                modifier = Modifier.weight(1f).fillMaxWidth().padding(horizontal = 24.dp, vertical = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(48.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // Left: Giant Jacket & Controls
                Column(
                    modifier = Modifier.width(380.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    SonivaArtwork(url = song?.thumb, modifier = Modifier.size(320.dp), cornerRadius = 24.dp, fetchSizePx = 544)
                    Spacer(Modifier.height(22.dp))
                    Text(song?.title ?: "", style = MaterialTheme.typography.headlineSmall, color = cs.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Spacer(Modifier.height(4.dp))
                    Text(song?.artistText ?: "", style = MaterialTheme.typography.bodyLarge, color = cs.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Spacer(Modifier.height(18.dp))
                    SonivaWavySeekBar(
                        positionMs = playerUi.positionMs,
                        durationMs = playerUi.durationMs,
                        bufferedFraction = playerUi.bufferedFraction,
                        isPlaying = playerUi.isPlaying,
                        onSeekMs = { Player.seekTo(it) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(modifier = Modifier.fillMaxWidth().padding(horizontal = 6.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(fmtTimeMs(playerUi.positionMs), style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant)
                        Text(fmtTimeMs(playerUi.durationMs), style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant)
                    }
                    Spacer(Modifier.height(14.dp))
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        SonivaIconBtn(Ic.SHUFFLE, size = 40.dp, iconSize = 20.dp, contentColor = if (playerUi.shuffle) cs.primary else cs.onSurfaceVariant) { Player.toggleShuffle() }
                        SonivaIconBtn(Ic.PREV, size = 48.dp, iconSize = 24.dp, containerColor = cs.secondaryContainer.copy(alpha = 0.8f), contentColor = cs.onSecondaryContainer) { Player.previous() }
                        SonivaIconBtn(
                            iconPath = if (playerUi.isPlaying) Ic.PAUSE else Ic.PLAY,
                            size = 62.dp,
                            iconSize = 30.dp,
                            containerColor = cs.primary,
                            contentColor = cs.onPrimary,
                            cornerRadius = playCorner,
                        ) { Player.toggle() }
                        SonivaIconBtn(Ic.NEXT, size = 48.dp, iconSize = 24.dp, containerColor = cs.secondaryContainer.copy(alpha = 0.8f), contentColor = cs.onSecondaryContainer) { Player.next() }
                        SonivaIconBtn(if (playerUi.repeat == Repeat.ONE) Ic.REPEAT_ONE else Ic.REPEAT, size = 40.dp, iconSize = 20.dp, contentColor = if (playerUi.repeat != Repeat.OFF) cs.primary else cs.onSurfaceVariant) { Player.cycleRepeat() }
                    }
                }

                // Right: Giant Apple-Music-grade Synced Lyrics
                SyncedLyricsList(
                    playerUi = playerUi,
                    largeStyle = true,
                    modifier = Modifier.weight(1f).fillMaxHeight().padding(vertical = 12.dp),
                )
            }
        }
    }
}
