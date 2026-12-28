package app.soniva.desktop.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.window.WindowDraggableArea
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.WindowScope
import app.soniva.Prefs
import app.soniva.TabBarStyle
import app.soniva.WaveformPos
import app.soniva.player.PState
import app.soniva.player.Player
import app.soniva.ui.Ic
import app.soniva.ui.QrCode
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sin

private const val IC_MAXIMIZE = "M6 5h12c.55 0 1 .45 1 1v12c0 .55-.45 1-1 1H6c-.55 0-1-.45-1-1V6c0-.55.45-1 1-1zm1 2v10h10V7H7z"
private const val IC_RESTORE = "M8 4h11c.55 0 1 .45 1 1v11h-2V6H8V4zM5 8h10c.55 0 1 .45 1 1v10c0 .55-.45 1-1 1H5c-.55 0-1-.45-1-1V9c0-.55.45-1 1-1zm1 2v8h8v-8H6z"

/** Modern frameless Material 3 desktop titlebar using mobile brand icon & mobile vector icons. */
@Composable
fun WindowScope.SonivaTitleBar(
    isMaximized: Boolean,
    ytmSynced: Boolean,
    scSynced: Boolean,
    discordConnected: Boolean,
    onMinimize: () -> Unit,
    onToggleMaximize: () -> Unit,
    onClose: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(44.dp)
            .padding(start = 18.dp, end = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        WindowDraggableArea(modifier = Modifier.weight(1f).fillMaxHeight()) {
            Row(
                modifier = Modifier.fillMaxSize(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                SonivaAppIcon(size = 22.dp)
                Text(
                    text = "Soniva",
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                    color = cs.onSurface,
                )
                Spacer(Modifier.width(4.dp))
                if (ytmSynced) SyncDotChip("YTM", cs.primaryContainer, cs.onPrimaryContainer)
                if (scSynced) SyncDotChip("SC", cs.tertiaryContainer, cs.onTertiaryContainer)
                if (discordConnected) SyncDotChip("Discord", cs.secondaryContainer, cs.onSecondaryContainer)
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
            ChromeVectorBtn(Ic.REMOVE, isClose = false, onClick = onMinimize)
            ChromeVectorBtn(if (isMaximized) IC_RESTORE else IC_MAXIMIZE, isClose = false, onClick = onToggleMaximize)
            ChromeVectorBtn(Ic.CLOSE, isClose = true, onClick = onClose)
        }
    }
}

@Composable
private fun SyncDotChip(label: String, bg: Color, fg: Color) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(99.dp))
            .background(bg.copy(alpha = 0.78f))
            .padding(horizontal = 9.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Box(modifier = Modifier.size(6.dp).clip(CircleShape).background(fg))
        Text(label, style = MaterialTheme.typography.labelSmall.copy(fontFamily = SonivaFonts.sans, fontWeight = FontWeight.SemiBold), color = fg)
    }
}

@Composable
private fun ChromeVectorBtn(iconPath: String, isClose: Boolean, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val pressed by interaction.collectIsPressedAsState()
    val bg by animateColorAsState(
        targetValue = when {
            isClose && hovered -> cs.error
            hovered -> cs.onSurface.copy(alpha = if (pressed) 0.14f else 0.08f)
            else -> Color.Transparent
        },
        animationSpec = tween(140),
        label = "chrBg",
    )
    val fg by animateColorAsState(
        targetValue = when {
            isClose && hovered -> cs.onError
            hovered -> cs.onSurface
            else -> cs.onSurfaceVariant
        },
        animationSpec = tween(140),
        label = "chrFg",
    )
    Box(
        modifier = Modifier
            .size(width = 38.dp, height = 30.dp)
            .clip(RoundedCornerShape(15.dp))
            .background(bg)
            .hoverable(interaction)
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        SonivaIcon(iconPath, modifier = Modifier.size(16.dp), tint = fg)
    }
}

/**
 * Bottom Floating Dock porting Mobile's Floating Mini-Player Bar (left) and Floating Tab Bar (right)
 * side-by-side, with an independent Settings button at the leftmost edge of the tab group.
 */
@Composable
fun SonivaFloatingBottomDock(
    playerUi: SonivaPlayerUiState,
    activeTab: DesktopTab,
    hasBrowse: Boolean,
    playerExpanded: Boolean,
    onSelectTab: (DesktopTab) -> Unit,
    onExpandPlayer: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val hideAlpha by animateFloatAsState(
        targetValue = if (playerExpanded) 0f else 1f,
        animationSpec = M3.effectsDefault(),
        label = "dockA",
    )
    val hideOffsetY by animateDpAsState(
        targetValue = if (playerExpanded) 76.dp else 0.dp,
        animationSpec = M3.spatialDefault(),
        label = "dockY",
    )
    if (hideAlpha <= 0.01f && playerExpanded) return

    Row(
        modifier = modifier
            .offset(y = hideOffsetY)
            .graphicsLayer { alpha = hideAlpha }
            .padding(horizontal = 24.dp, vertical = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AnimatedVisibility(
            visible = playerUi.current != null,
            enter = fadeIn(M3.effectsDefault()) + slideInVertically(M3.liquid()) { it },
            exit = fadeOut(M3.effectsFast()) + slideOutVertically(M3.spatialFast()) { it },
        ) {
            FloatingMiniPlayerBar(
                playerUi = playerUi,
                onExpand = onExpandPlayer,
                modifier = Modifier.widthIn(min = 340.dp, max = 460.dp),
            )
        }

        FloatingNavCluster(
            activeTab = activeTab,
            hasBrowse = hasBrowse,
            onSelectTab = onSelectTab,
        )
    }
}

/** Exact port of Mobile Material Floating Mini-Player Pill (PlayerView p=0). */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun FloatingMiniPlayerBar(
    playerUi: SonivaPlayerUiState,
    onExpand: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val song = playerUi.current ?: return
    val cs = MaterialTheme.colorScheme
    val dark = DesktopMaterialThemeState.isDark()
    val playerSch = DesktopMaterialThemeState.currentPlayerScheme()
    val playBtnBg by animateColorAsState(Color(playerSch.primary), tween(360), label = "mpPlayBg")
    val playBtnFg by animateColorAsState(Color(playerSch.onPrimary), tween(360), label = "mpPlayFg")

    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val pressed by interaction.collectIsPressedAsState()
    var dragDx by remember { mutableStateOf(0f) }
    val dragAnimX by animateFloatAsState(dragDx, M3.liquid(), label = "mpDragX")
    val pillScale by animateFloatAsState(
        targetValue = when {
            pressed -> 0.97f
            hovered -> 1.008f
            else -> 1f
        },
        animationSpec = if (pressed) M3.effectsFast() else M3.liquid(),
        label = "mpScale",
    )

    val baseTint = lerp(cs.surfaceContainerHigh, cs.primaryContainer, if (dark) 0.30f else 0.18f)
    val pillFill = baseTint.copy(alpha = if (DesktopMaterialThemeState.blurEnabled) 0.90f else 0.98f)
    val progress = if (playerUi.durationMs > 0L) (playerUi.positionMs.toFloat() / playerUi.durationMs).coerceIn(0f, 1f) else 0f
    val buffered = playerUi.bufferedFraction.coerceIn(0f, 1f)
    val progActive = cs.primary
    val progBuf = cs.primary.copy(alpha = 0.32f)
    val progTrack = cs.onSurface.copy(alpha = if (dark) 0.16f else 0.12f)

    Box(
        modifier = modifier
            .height(60.dp)
            .graphicsLayer {
                scaleX = pillScale
                scaleY = pillScale
                translationX = dragAnimX
            }
            .shadow(12.dp, CircleShape, ambientColor = Color.Black.copy(alpha = 0.28f), spotColor = Color.Black.copy(alpha = 0.32f))
            .clip(CircleShape)
            .background(pillFill)
            .border(1.dp, cs.outlineVariant.copy(alpha = 0.26f), CircleShape)
            .hoverable(interaction)
            .pointerHoverIcon(PointerIcon.Hand)
            .pointerInput(song.videoId) {
                detectHorizontalDragGestures(
                    onHorizontalDrag = { change, amount ->
                        change.consume()
                        dragDx = (dragDx + amount * 0.72f).coerceIn(-120f, 120f)
                    },
                    onDragEnd = {
                        if (abs(dragDx) > 68f) {
                            if (dragDx < 0f) Player.next() else Player.previous()
                        }
                        dragDx = 0f
                    },
                    onDragCancel = { dragDx = 0f },
                )
            }
            .clickable(interactionSource = interaction, indication = null, onClick = onExpand)
            .drawBehind {
                // Mobile slim straight bottom progress indicator (inset 24dp left/right, bottom - 3dp, 2.5dp round stroke)
                val inset = 24.dp.toPx()
                val y = size.height - 3.dp.toPx()
                val x0 = inset
                val x1 = (size.width - inset).coerceAtLeast(x0 + 1f)
                val span = x1 - x0
                val sw = 2.5.dp.toPx()
                drawLine(progTrack, Offset(x0, y), Offset(x1, y), strokeWidth = sw, cap = StrokeCap.Round)
                if (buffered > 0.01f) {
                    drawLine(progBuf, Offset(x0, y), Offset(x0 + span * buffered, y), strokeWidth = sw, cap = StrokeCap.Round)
                }
                if (progress > 0.003f) {
                    drawLine(progActive, Offset(x0, y), Offset(x0 + span * progress, y), strokeWidth = sw, cap = StrokeCap.Round)
                }
            }
            .padding(start = 9.dp, end = 9.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        Row(
            modifier = Modifier.fillMaxSize(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // 42dp Circular Artwork + live dynamic artwork seed extraction
            SonivaArtwork(
                url = song.thumb,
                modifier = Modifier.size(42.dp),
                circle = true,
                fetchSizePx = 180,
                placeholderIcon = Ic.NOTE,
                extractSeed = true,
                onSeedExtracted = { seed -> DesktopMaterialThemeState.adaptiveSeed = seed },
            )

            // Marquee Title (13.5sp w500) + Subtitle/Error (11.5sp w400)
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.Center,
            ) {
                Text(
                    text = song.title,
                    fontSize = 13.5.sp,
                    lineHeight = 18.sp,
                    fontWeight = FontWeight.Medium,
                    color = cs.onSurface,
                    maxLines = 1,
                    modifier = Modifier.basicMarquee(iterations = Int.MAX_VALUE, velocity = 36.dp),
                )
                val sub = when {
                    playerUi.state == PState.ERROR -> playerUi.errorMsg ?: "再生エラー"
                    playerUi.state == PState.LOADING -> "読み込み中…"
                    else -> song.artistText
                }
                Text(
                    text = sub,
                    fontSize = 11.5.sp,
                    lineHeight = 15.sp,
                    color = if (playerUi.state == PState.ERROR) cs.error else cs.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            // Mobile Transport Cluster: Prev (32dp) | Play/Pause (38dp circle in player primary) | Next (32dp)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                SonivaIconBtn(Ic.PREV, size = 32.dp, iconSize = 16.dp, contentColor = cs.onSurface) { Player.previous() }
                SonivaIconBtn(
                    iconPath = if (playerUi.isPlaying) Ic.PAUSE else Ic.PLAY,
                    size = 38.dp,
                    iconSize = 19.dp,
                    containerColor = playBtnBg,
                    contentColor = playBtnFg,
                    cornerRadius = 19.dp,
                ) { Player.toggle() }
                SonivaIconBtn(Ic.NEXT, size = 32.dp, iconSize = 16.dp, contentColor = cs.onSurface) { Player.next() }
            }
        }
    }
}

/**
 * Right-side Floating Navigation Cluster:
 *  - Independent leftmost Settings circle button (as requested: 設定はそのタブの一番左端に独立したボタンとして配置)
 *  - Mobile Floating Tab Bar (ホーム / 検索 / ライブラリ) with stretchy dual-spring sliding pill indicator.
 */
@Composable
fun FloatingNavCluster(
    activeTab: DesktopTab,
    hasBrowse: Boolean,
    onSelectTab: (DesktopTab) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val dark = DesktopMaterialThemeState.isDark()
    val isFloatingStyle = TabBarStyle.isFloating(DesktopMaterialThemeState.tabBarStyle)
    val dockFill = lerp(cs.surfaceContainerHigh, cs.surfaceContainer, 0.28f)
        .copy(alpha = if (DesktopMaterialThemeState.blurEnabled) (if (dark) 0.88f else 0.92f) else 1f)
    val dockBorder = cs.outlineVariant.copy(alpha = 0.28f)

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // 1) Independent Settings button at the far-left of the tab bar
        val settingsSelected = !hasBrowse && activeTab == DesktopTab.SETTINGS
        val setInteraction = remember { MutableInteractionSource() }
        val setHovered by setInteraction.collectIsHoveredAsState()
        val setPressed by setInteraction.collectIsPressedAsState()
        val setScale by animateFloatAsState(
            targetValue = if (setPressed) 0.93f else if (setHovered) 1.04f else 1f,
            animationSpec = M3.spatialFast(),
            label = "setBtnScale",
        )
        val setPillAlpha by animateFloatAsState(if (settingsSelected) 1f else 0f, M3.effectsDefault(), label = "setPillA")
        val setGearRot by animateFloatAsState(if (settingsSelected) 60f else 0f, M3.spatialDefault(), label = "setRot")
        val setFg by animateColorAsState(
            targetValue = if (settingsSelected) cs.onSecondaryContainer else if (setHovered) cs.onSurface else cs.onSurfaceVariant,
            animationSpec = tween(160),
            label = "setFg",
        )

        Box(
            modifier = Modifier
                .size(58.dp)
                .graphicsLayer { scaleX = setScale; scaleY = setScale }
                .shadow(10.dp, CircleShape, ambientColor = Color.Black.copy(alpha = 0.26f), spotColor = Color.Black.copy(alpha = 0.30f))
                .clip(CircleShape)
                .background(dockFill)
                .border(1.dp, dockBorder, CircleShape)
                .hoverable(setInteraction)
                .pointerHoverIcon(PointerIcon.Hand)
                .clickable(interactionSource = setInteraction, indication = null) { onSelectTab(DesktopTab.SETTINGS) },
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .graphicsLayer { alpha = setPillAlpha; scaleX = 0.85f + 0.15f * setPillAlpha; scaleY = 0.85f + 0.15f * setPillAlpha }
                    .clip(CircleShape)
                    .background(cs.secondaryContainer),
            )
            if (setHovered && !settingsSelected) {
                Box(modifier = Modifier.size(44.dp).clip(CircleShape).background(cs.onSurface.copy(alpha = 0.08f)))
            }
            SonivaIcon(
                pathData = Ic.SETTINGS,
                modifier = Modifier.size(22.dp).graphicsLayer { rotationZ = setGearRot },
                tint = setFg,
            )
        }

        // 2) Mobile Floating Tab Bar (ホーム | 検索 | ライブラリ)
        val tabs = remember {
            listOf(
                Triple(DesktopTab.HOME, "ホーム", Ic.HOME to Ic.HOME_O),
                Triple(DesktopTab.SEARCH, "検索", Ic.SEARCH to Ic.SEARCH),
                Triple(DesktopTab.LIBRARY, "ライブラリ", Ic.LIBRARY to Ic.LIBRARY_O),
            )
        }
        val selectedIdx = tabs.indexOfFirst { it.first == activeTab }
        val showIndicator = selectedIdx >= 0
        val slotW = if (isFloatingStyle) 68.dp else 88.dp
        val inset = 8.dp
        val dockW = slotW * tabs.size + inset * 2

        // Stretchy dual-edge spring animation ported from mobile NavBar (Widgets.kt:1425-1458)
        val targetLeft = if (selectedIdx >= 0) inset + slotW * selectedIdx else inset
        val targetRight = targetLeft + slotW
        var prevIdx by remember { mutableStateOf(selectedIdx.coerceAtLeast(0)) }
        val movingRight = selectedIdx >= prevIdx
        if (selectedIdx >= 0 && selectedIdx != prevIdx) prevIdx = selectedIdx

        val animLeft by animateDpAsState(
            targetValue = targetLeft,
            animationSpec = if (movingRight) M3.liquidSoft() else M3.spatialFast(),
            label = "pillL",
        )
        val animRight by animateDpAsState(
            targetValue = targetRight,
            animationSpec = if (movingRight) M3.spatialFast() else M3.liquidSoft(),
            label = "pillR",
        )
        val indAlpha by animateFloatAsState(if (showIndicator) 1f else 0f, M3.effectsDefault(), label = "indA")

        BoxWithConstraints(
            modifier = Modifier
                .width(dockW)
                .height(58.dp)
                .shadow(10.dp, CircleShape, ambientColor = Color.Black.copy(alpha = 0.26f), spotColor = Color.Black.copy(alpha = 0.30f))
                .clip(CircleShape)
                .background(dockFill)
                .border(1.dp, dockBorder, CircleShape),
        ) {
            val pillW = (animRight - animLeft).coerceAtLeast(24.dp)
            val stretchDp = (pillW - slotW).value.coerceAtLeast(0f)
            val squash = (1f - (stretchDp / 260f).coerceIn(0f, 0.11f))
            val pillH = (if (isFloatingStyle) 42.dp else 44.dp) * squash

            if (indAlpha > 0.01f) {
                Box(
                    modifier = Modifier
                        .offset(x = animLeft)
                        .align(Alignment.CenterStart)
                        .width(pillW)
                        .height(pillH)
                        .graphicsLayer { alpha = indAlpha }
                        .clip(CircleShape)
                        .background(cs.secondaryContainer),
                )
            }

            Row(
                modifier = Modifier.fillMaxSize().padding(horizontal = inset),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                tabs.forEachIndexed { idx, (tab, label, icons) ->
                    val selected = selectedIdx == idx
                    val interaction = remember { MutableInteractionSource() }
                    val hovered by interaction.collectIsHoveredAsState()
                    val pressed by interaction.collectIsPressedAsState()
                    val cellScale by animateFloatAsState(
                        targetValue = when {
                            pressed -> 0.92f
                            selected -> 1.04f
                            hovered -> 1.02f
                            else -> 1f
                        },
                        animationSpec = M3.spatialFast(),
                        label = "tabScale",
                    )
                    val fg by animateColorAsState(
                        targetValue = if (selected) cs.onSecondaryContainer else if (hovered) cs.onSurface else cs.onSurfaceVariant,
                        animationSpec = tween(150),
                        label = "tabFg",
                    )

                    Column(
                        modifier = Modifier
                            .width(slotW)
                            .fillMaxHeight()
                            .graphicsLayer { scaleX = cellScale; scaleY = cellScale }
                            .clip(CircleShape)
                            .hoverable(interaction)
                            .pointerHoverIcon(PointerIcon.Hand)
                            .clickable(interactionSource = interaction, indication = null) { onSelectTab(tab) },
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        SonivaIcon(
                            pathData = if (selected) icons.first else icons.second,
                            modifier = Modifier.size(if (isFloatingStyle) 23.dp else 20.dp),
                            tint = fg,
                        )
                        if (!isFloatingStyle) {
                            Spacer(Modifier.height(2.dp))
                            Text(
                                text = label,
                                fontSize = 11.sp,
                                lineHeight = 13.sp,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                color = fg,
                            )
                        }
                    }
                }
            }
        }
    }
}

/** Mobile Material 3 Switch (52x32dp, growing thumb 16->24dp, check icon fade-in). */
@Composable
fun M3Switch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val trackBg by animateColorAsState(if (checked) cs.primary else cs.surfaceContainerHighest, tween(180), label = "swTr")
    val trackBorder by animateColorAsState(if (checked) cs.primary else cs.outline, tween(180), label = "swBd")
    val thumbBg by animateColorAsState(if (checked) cs.onPrimary else cs.outline, tween(180), label = "swTh")
    val thumbSize by animateDpAsState(
        targetValue = when {
            pressed -> 26.dp
            checked -> 24.dp
            else -> 16.dp
        },
        animationSpec = M3.spatialFast(),
        label = "swSz",
    )
    val thumbOffset by animateDpAsState(
        targetValue = if (checked) 10.dp else (-10).dp,
        animationSpec = M3.spatialFast(),
        label = "swOff",
    )
    val checkAlpha by animateFloatAsState(if (checked) 1f else 0f, tween(150), label = "swCk")

    Box(
        modifier = modifier
            .size(width = 52.dp, height = 32.dp)
            .clip(CircleShape)
            .background(trackBg)
            .border(2.dp, trackBorder, CircleShape)
            .hoverable(interaction)
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(interactionSource = interaction, indication = null) { onCheckedChange(!checked) },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .offset(x = thumbOffset)
                .size(thumbSize)
                .clip(CircleShape)
                .background(thumbBg),
            contentAlignment = Alignment.Center,
        ) {
            if (checkAlpha > 0.05f) {
                SonivaIcon(
                    pathData = Ic.CHECK,
                    modifier = Modifier.size(15.dp).graphicsLayer { alpha = checkAlpha },
                    tint = cs.onPrimaryContainer,
                )
            }
        }
    }
}

/**
 * Mobile Material 3 ConnectedGroup (segmented control):
 * Equal-weight pills with 2dp gaps, stadium outer ends, 8dp inner corners that morph to stadium when selected,
 * and a Check icon on the active segment.
 */
@Composable
fun M3ConnectedGroup(
    options: List<String>,
    selectedIndex: Int,
    icons: List<String?>? = null,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    Row(
        modifier = modifier.fillMaxWidth().height(42.dp),
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        options.forEachIndexed { idx, label ->
            val selected = idx == selectedIndex
            val isFirst = idx == 0
            val isLast = idx == options.lastIndex
            val interaction = remember { MutableInteractionSource() }
            val hovered by interaction.collectIsHoveredAsState()
            val pressed by interaction.collectIsPressedAsState()

            val startRad by animateDpAsState(if (selected || isFirst) 21.dp else 8.dp, M3.spatialFast(), label = "cgL")
            val endRad by animateDpAsState(if (selected || isLast) 21.dp else 8.dp, M3.spatialFast(), label = "cgR")
            val bg by animateColorAsState(
                targetValue = when {
                    selected -> cs.primary
                    hovered -> cs.secondaryContainer.copy(alpha = 0.85f)
                    else -> cs.secondaryContainer.copy(alpha = 0.58f)
                },
                animationSpec = tween(160),
                label = "cgBg",
            )
            val fg by animateColorAsState(
                targetValue = if (selected) cs.onPrimary else cs.onSecondaryContainer,
                animationSpec = tween(160),
                label = "cgFg",
            )
            val scale by animateFloatAsState(if (pressed) 0.96f else 1f, M3.spatialFast(), label = "cgSc")
            val shape = RoundedCornerShape(topStart = startRad, bottomStart = startRad, topEnd = endRad, bottomEnd = endRad)

            Row(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .graphicsLayer { scaleX = scale; scaleY = scale }
                    .clip(shape)
                    .background(bg)
                    .hoverable(interaction)
                    .pointerHoverIcon(PointerIcon.Hand)
                    .clickable(interactionSource = interaction, indication = null) { onSelect(idx) }
                    .padding(horizontal = 8.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val ic = if (selected) Ic.CHECK else icons?.getOrNull(idx)
                if (ic != null) {
                    SonivaIcon(ic, modifier = Modifier.size(16.dp), tint = fg)
                    Spacer(Modifier.width(5.dp))
                }
                Text(
                    text = label,
                    fontSize = if (options.size >= 4) 12.sp else 13.sp,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                    color = fg,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** Mobile StepCounter (− / value / +) for integer settings like skip seconds. */
@Composable
fun M3StepCounter(
    value: Int,
    range: IntRange,
    suffix: String = "",
    onValueChange: (Int) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(20.dp))
            .background(cs.surfaceContainerHigh)
            .padding(4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        SonivaIconBtn(
            iconPath = Ic.REMOVE,
            size = 32.dp,
            iconSize = 16.dp,
            containerColor = cs.secondaryContainer,
            contentColor = cs.onSecondaryContainer.copy(alpha = if (value > range.first) 1f else 0.35f),
        ) { if (value > range.first) onValueChange((value - 1).coerceIn(range)) }
        Text(
            text = "$value$suffix",
            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
            color = cs.onSurface,
            modifier = Modifier.padding(horizontal = 10.dp),
        )
        SonivaIconBtn(
            iconPath = Ic.ADD,
            size = 32.dp,
            iconSize = 16.dp,
            containerColor = cs.secondaryContainer,
            contentColor = cs.onSecondaryContainer.copy(alpha = if (value < range.last) 1f else 0.35f),
        ) { if (value < range.last) onValueChange((value + 1).coerceIn(range)) }
    }
}

/** Smooth spring-scaled Material 3 Expressive icon button. */
@Composable
fun SonivaIconBtn(
    iconPath: String,
    modifier: Modifier = Modifier,
    size: Dp = 38.dp,
    iconSize: Dp = 20.dp,
    containerColor: Color = Color.Transparent,
    contentColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    cornerRadius: Dp = size / 2,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = when {
            pressed -> 0.90f
            hovered -> 1.05f
            else -> 1f
        },
        animationSpec = spring(dampingRatio = 0.68f, stiffness = Spring.StiffnessMedium),
        label = "icScale",
    )
    val animatedCorner by animateDpAsState(
        targetValue = if (pressed) cornerRadius * 0.72f else cornerRadius,
        animationSpec = M3.spatialFast(),
        label = "icRad",
    )
    val effBg by animateColorAsState(
        targetValue = when {
            containerColor != Color.Transparent && hovered -> containerColor.copy(alpha = 0.90f)
            containerColor != Color.Transparent -> containerColor
            hovered -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.09f)
            else -> Color.Transparent
        },
        animationSpec = tween(140),
        label = "icBg",
    )
    Box(
        modifier = modifier
            .size(size)
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .clip(RoundedCornerShape(animatedCorner))
            .background(effBg)
            .hoverable(interaction)
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        SonivaIcon(iconPath, modifier = Modifier.size(iconSize), tint = contentColor)
    }
}

/** Material 3 Expressive animated pill button with smooth spring hover/press physics. */
@Composable
fun SonivaPillButton(
    text: String,
    iconPath: String? = null,
    primary: Boolean = true,
    tonal: Boolean = false,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = when { pressed -> 0.96f; hovered -> 1.02f; else -> 1f },
        animationSpec = M3.spatialFast(),
        label = "btnScale",
    )
    val baseBg = when {
        primary -> cs.primary
        tonal -> cs.secondaryContainer
        else -> cs.surfaceContainerHigh
    }
    val fg = when {
        primary -> cs.onPrimary
        tonal -> cs.onSecondaryContainer
        else -> cs.onSurface
    }
    val bg by animateColorAsState(
        targetValue = if (hovered) baseBg.copy(alpha = 0.88f) else baseBg,
        animationSpec = tween(140),
        label = "btnBg",
    )
    Row(
        modifier = modifier
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .clip(RoundedCornerShape(99.dp))
            .background(bg)
            .then(if (!primary && !tonal) Modifier.border(1.dp, cs.outlineVariant.copy(alpha = 0.5f), RoundedCornerShape(99.dp)) else Modifier)
            .hoverable(interaction)
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        if (iconPath != null) SonivaIcon(iconPath, modifier = Modifier.size(16.dp), tint = fg)
        Text(text, style = MaterialTheme.typography.labelLarge, color = fg)
    }
}

/**
 * Mobile Material 3 Expressive Wavy Seekbar + Optional Loudness Waveform:
 *  - Active wave (3dp amplitude, 36dp wavelength) when playing
 *  - 6dp thumb gap, 4x26dp vertical pill thumb, 2dp end stop dot
 *  - Optional loudness waveform bars (Prefs.seekWaveform & Prefs.seekWaveformPos)
 */
@Composable
fun SonivaWavySeekBar(
    positionMs: Long,
    durationMs: Long,
    bufferedFraction: Float,
    isPlaying: Boolean,
    onSeekMs: (Long) -> Unit,
    waveform: FloatArray? = null,
    showWaveform: Boolean = Prefs.seekWaveform,
    waveformPos: Int = Prefs.seekWaveformPos,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    var dragging by remember { mutableStateOf(false) }
    var dragFrac by remember { mutableStateOf(0f) }
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()

    val infinite = rememberInfiniteTransition(label = "wave")
    val phase by infinite.animateFloat(
        initialValue = 0f,
        targetValue = (2.0 * PI).toFloat(),
        animationSpec = infiniteRepeatable(tween(2200, easing = LinearEasing), RepeatMode.Restart),
        label = "phase",
    )
    val waveAmp by animateFloatAsState(
        targetValue = if (isPlaying && !dragging && !(showWaveform && waveform != null)) 3.2f else 0f,
        animationSpec = M3.spatialSlow(),
        label = "amp",
    )
    val thumbH by animateFloatAsState(
        targetValue = if (dragging) 28f else if (hovered) 24f else 20f,
        animationSpec = M3.spatialFast(),
        label = "thumbH",
    )
    val thumbW by animateFloatAsState(if (dragging) 3f else 4.2f, M3.spatialFast(), label = "thumbW")

    val frac = if (dragging) dragFrac else if (durationMs > 0L) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f
    val activeCol = cs.primary
    val trackCol = cs.onSurface.copy(alpha = 0.16f)
    val bufCol = cs.primary.copy(alpha = 0.36f)
    val hasWaveBars = showWaveform && waveform != null && waveform.isNotEmpty()

    Canvas(
        modifier = modifier
            .height(if (hasWaveBars) 40.dp else 32.dp)
            .hoverable(interaction)
            .pointerHoverIcon(PointerIcon.Hand)
            .pointerInput(durationMs) {
                detectTapGestures { off ->
                    if (durationMs <= 0L) return@detectTapGestures
                    val f = (off.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                    onSeekMs((durationMs * f).toLong())
                }
            }
            .pointerInput(durationMs) {
                detectHorizontalDragGestures(
                    onDragStart = { off ->
                        if (durationMs <= 0L) return@detectHorizontalDragGestures
                        dragging = true
                        dragFrac = (off.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                    },
                    onHorizontalDrag = { change, _ ->
                        if (!dragging) return@detectHorizontalDragGestures
                        dragFrac = (change.position.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                    },
                    onDragEnd = {
                        if (dragging && durationMs > 0L) onSeekMs((durationMs * dragFrac).toLong())
                        dragging = false
                    },
                    onDragCancel = { dragging = false },
                )
            },
    ) {
        val pad = 8.dp.toPx()
        val left = pad
        val right = (size.width - pad).coerceAtLeast(left + 1f)
        val span = right - left
        val cy = size.height * 0.5f
        val thumbX = left + span * frac
        val trackH = 4.dp.toPx()
        val thumbGap = 6.dp.toPx()

        if (hasWaveBars) {
            val n = waveform.size
            val pitch = span / n
            val bw = (pitch * 0.58f).coerceIn(1.5f, 5f)
            val maxBar = (size.height * 0.44f).coerceAtLeast(6f)
            for (i in 0 until n) {
                val bx = left + (i + 0.5f) * pitch
                if (abs(bx - thumbX) < thumbGap * 0.7f) continue
                val amp = waveform[i].coerceIn(0.08f, 1f) * maxBar
                val col = when {
                    bx <= thumbX -> activeCol
                    bx <= left + span * bufferedFraction -> bufCol
                    else -> trackCol
                }
                val topY = when (waveformPos) {
                    WaveformPos.LOWER -> cy
                    else -> cy - amp
                }
                val botY = when (waveformPos) {
                    WaveformPos.UPPER -> cy
                    else -> cy + amp
                }
                drawRoundRect(
                    color = col,
                    topLeft = Offset(bx - bw * 0.5f, topY),
                    size = Size(bw, (botY - topY).coerceAtLeast(2f)),
                    cornerRadius = CornerRadius(bw, bw),
                )
            }
        } else {
            // Inactive right track (with 6dp gap around thumb)
            val rightStart = (thumbX + thumbGap).coerceAtLeast(left)
            if (right > rightStart + 2f) {
                drawRoundRect(
                    color = trackCol,
                    topLeft = Offset(rightStart, cy - trackH * 0.5f),
                    size = Size(right - rightStart, trackH),
                    cornerRadius = CornerRadius(trackH, trackH),
                )
            }
            // Buffered segment
            val bufEnd = left + span * bufferedFraction.coerceIn(0f, 1f)
            if (bufEnd > rightStart + 2f) {
                drawRoundRect(
                    color = bufCol,
                    topLeft = Offset(rightStart, cy - trackH * 0.5f),
                    size = Size((bufEnd - rightStart).coerceAtMost(right - rightStart), trackH),
                    cornerRadius = CornerRadius(trackH, trackH),
                )
            }
            // Active left segment (flowing M3E sine wave when playing)
            val activeEnd = (thumbX - thumbGap).coerceAtMost(right)
            if (waveAmp > 0.15f && activeEnd > left + 8f) {
                val wavelength = 36.dp.toPx()
                val k = (2.0 * PI / wavelength).toFloat()
                val p = Path()
                var x = left
                p.moveTo(x, cy)
                while (x <= activeEnd) {
                    val edge = min((x - left) / 14f, (activeEnd - x) / 12f).coerceIn(0f, 1f)
                    val y = cy + sin((x - left) * k - phase) * waveAmp.dp.toPx() * 0.35f * edge
                    p.lineTo(x, y)
                    x += 2.2f
                }
                drawPath(p, color = activeCol, style = Stroke(width = trackH * 0.9f, cap = StrokeCap.Round, join = StrokeJoin.Round))
            } else if (activeEnd > left + 1f) {
                drawRoundRect(
                    color = activeCol,
                    topLeft = Offset(left, cy - trackH * 0.5f),
                    size = Size((activeEnd - left).coerceAtLeast(trackH), trackH),
                    cornerRadius = CornerRadius(trackH, trackH),
                )
            }
            // Stop dot at the end of the track (mobile WavySeek spec)
            if (right - thumbX > 10.dp.toPx()) {
                drawCircle(color = activeCol, radius = 2.2.dp.toPx(), center = Offset(right - 2.dp.toPx(), cy))
            }
        }

        // Expressive vertical pill thumb
        val tw = thumbW.dp.toPx()
        val th = thumbH.dp.toPx()
        drawRoundRect(
            color = activeCol,
            topLeft = Offset(thumbX - tw * 0.5f, cy - th * 0.5f),
            size = Size(tw, th),
            cornerRadius = CornerRadius(tw, tw),
        )
    }
}

/** Mobile rolling BPM chip (DOUBLE_NOTE or amber WARNING for local analysis + odometer BPM roll). */
@Composable
fun RollingBpmPill(
    bpmInt: Int,
    isLocalEstimate: Boolean = false,
    onClick: (() -> Unit)? = null,
) {
    val cs = MaterialTheme.colorScheme
    val amber = Color(0xFFFFC145)
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(99.dp))
            .background(cs.onSurface.copy(alpha = 0.11f))
            .then(
                if (onClick != null) Modifier.pointerHoverIcon(PointerIcon.Hand).clickable(onClick = onClick)
                else Modifier,
            )
            .padding(horizontal = 11.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        SonivaIcon(
            pathData = if (isLocalEstimate) Ic.WARNING else Ic.DOUBLE_NOTE,
            modifier = Modifier.size(14.dp),
            tint = if (isLocalEstimate) amber else cs.primary,
        )
        AnimatedContent(
            targetState = bpmInt,
            transitionSpec = {
                val up = targetState >= initialState
                (slideInVertically(tween(240)) { if (up) it / 2 else -it / 2 } + fadeIn(tween(220)))
                    .togetherWith(slideOutVertically(tween(200)) { if (up) -it / 2 else it / 2 } + fadeOut(tween(180)))
            },
            label = "bpmRoll",
        ) { v ->
            Text(
                text = "$v BPM",
                style = MaterialTheme.typography.labelMedium.copy(fontFamily = SonivaFonts.mono, fontWeight = FontWeight.SemiBold),
                color = if (isLocalEstimate) amber else cs.onSurface,
            )
        }
    }
}

/** Crisp GPU QR Code renderer backed by :core [QrCode]. */
@Composable
fun SonivaQrCodeBox(payload: String, size: Dp = 176.dp) {
    val grid = remember(payload) { try { if (payload.isNotBlank()) QrCode.encode(payload) else null } catch (_: Throwable) { null } }
    Box(
        modifier = Modifier.size(size).clip(RoundedCornerShape(18.dp)).background(Color.White).padding(14.dp),
        contentAlignment = Alignment.Center,
    ) {
        if (grid != null) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val n = grid.size
                val cell = min(this.size.width, this.size.height) / n
                for (y in 0 until n) {
                    for (x in 0 until n) {
                        if (grid[y][x]) {
                            drawRoundRect(
                                color = Color(0xFF101014),
                                topLeft = Offset(x * cell, y * cell),
                                size = Size(cell + 0.4f, cell + 0.4f),
                                cornerRadius = CornerRadius(cell * 0.25f, cell * 0.25f),
                            )
                        }
                    }
                }
            }
        }
    }
}

/** Reusable Material 3 Modal Dialog card with scrim backdrop. */
@Composable
fun SonivaModalDialog(
    onDismiss: () -> Unit,
    width: Dp = 440.dp,
    content: @Composable () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.56f))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onDismiss,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .width(width)
                .clip(RoundedCornerShape(M3.XL))
                .background(cs.surfaceContainerHigh)
                .border(1.dp, cs.outlineVariant.copy(alpha = 0.42f), RoundedCornerShape(M3.XL))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {},
                )
                .padding(24.dp),
        ) {
            content()
        }
    }
}
