package app.soniva.desktop.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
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
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.window.WindowDraggableArea
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.onPointerEvent
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.WindowScope
import app.soniva.Prefs
import app.soniva.WaveformPos
import app.soniva.player.PState
import app.soniva.player.Player
import app.soniva.ui.ColorMath
import app.soniva.ui.Ic
import app.soniva.ui.QrCode
import kotlinx.coroutines.delay
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sin

const val SONIVA_TITLEBAR_HEIGHT_DP = 42

private const val IC_MAXIMIZE = "M6 5h12c.55 0 1 .45 1 1v12c0 .55-.45 1-1 1H6c-.55 0-1-.45-1-1V6c0-.55.45-1 1-1zm1 2v10h10V7H7z"
private const val IC_RESTORE = "M8 4h11c.55 0 1 .45 1 1v11h-2V6H8V4zM5 8h10c.55 0 1 .45 1 1v10c0 .55-.45 1-1 1H5c-.55 0-1-.45-1-1V9c0-.55.45-1 1-1zm1 2v8h8v-8H6z"
private const val IC_VOLUME_MUTE = "M16.5 12c0-1.77-1.02-3.29-2.5-4.03v2.21l2.45 2.45c.03-.2.05-.41.05-.63zm2.5 0c0 .94-.2 1.82-.54 2.64l1.51 1.51C20.63 14.91 21 13.5 21 12c0-4.28-2.99-7.86-7-8.77v2.06c2.89.86 5 3.54 5 6.71zM4.27 3L3 4.27 7.73 9H3v6h4l5 5v-6.73l4.25 4.25c-.67.52-1.42.93-2.25 1.18v2.06c1.38-.31 2.63-.95 3.69-1.81L19.73 21 21 19.73l-9-9L4.27 3zM12 4L9.91 6.09 12 8.18V4z"
private const val IC_VOLUME_UP = "M3 9v6h4l5 5V4L7 9H3zm13.5 3c0-1.77-1.02-3.29-2.5-4.03v8.05c1.48-.73 2.5-2.25 2.5-4.02zM14 3.23v2.06c2.89.86 5 3.54 5 6.71s-2.11 5.85-5 6.71v2.06c4.01-.91 7-4.49 7-8.77s-2.99-7.86-7-8.77z"

/**
 * Borderless overlaid Material titlebar:
 *  - 100% transparent background with ZERO bottom divider line so there is no seam between top chrome and content.
 *  - Smoothly interpolates text/icon tints into the Full Player's dark scheme as [playerExpandP] goes 0 -> 1,
 *    letting the Full Player's blurred artwork backdrop bathe the entire top region seamlessly.
 */
@Composable
fun WindowScope.SonivaTitleBar(
    isMaximized: Boolean,
    playerExpandP: Float,
    ytmSynced: Boolean,
    scSynced: Boolean,
    discordConnected: Boolean,
    onMinimize: () -> Unit,
    onToggleMaximize: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val plSch = DesktopMaterialThemeState.currentPlayerScheme()
    val t = playerExpandP.coerceIn(0f, 1f)
    val fgMain = lerp(cs.onSurface, Color(plSch.onSurface), t)
    val fgMuted = lerp(cs.onSurfaceVariant, Color(plSch.onSurfaceVariant), t)

    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(SONIVA_TITLEBAR_HEIGHT_DP.dp)
            .padding(start = 18.dp, end = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        WindowDraggableArea(modifier = Modifier.weight(1f).fillMaxHeight()) {
            Row(
                modifier = Modifier.fillMaxSize(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(9.dp),
            ) {
                SonivaAppIcon(size = 20.dp)
                Text(
                    text = "Soniva",
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                    color = fgMain,
                )
                val badgeAlpha = (1f - t * 1.4f).coerceIn(0f, 1f)
                if (badgeAlpha > 0.02f) {
                    Row(
                        modifier = Modifier.graphicsLayer { alpha = badgeAlpha },
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Spacer(Modifier.width(2.dp))
                        if (ytmSynced) SyncDotChip("YTM", cs.primaryContainer, cs.onPrimaryContainer)
                        if (scSynced) SyncDotChip("SC", cs.tertiaryContainer, cs.onTertiaryContainer)
                        if (discordConnected) SyncDotChip("Discord", cs.secondaryContainer, cs.onSecondaryContainer)
                    }
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
            ChromeVectorBtn(Ic.REMOVE, fgMain = fgMain, fgMuted = fgMuted, isClose = false, onClick = onMinimize)
            ChromeVectorBtn(if (isMaximized) IC_RESTORE else IC_MAXIMIZE, fgMain = fgMain, fgMuted = fgMuted, isClose = false, onClick = onToggleMaximize)
            ChromeVectorBtn(Ic.CLOSE, fgMain = fgMain, fgMuted = fgMuted, isClose = true, onClick = onClose)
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
private fun ChromeVectorBtn(
    iconPath: String,
    fgMain: Color,
    fgMuted: Color,
    isClose: Boolean,
    onClick: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val pressed by interaction.collectIsPressedAsState()
    val bg by animateColorAsState(
        targetValue = when {
            isClose && hovered -> cs.error
            hovered -> fgMain.copy(alpha = if (pressed) 0.16f else 0.09f)
            else -> Color.Transparent
        },
        animationSpec = tween(140),
        label = "chrBg",
    )
    val fg by animateColorAsState(
        targetValue = when {
            isClose && hovered -> cs.onError
            hovered -> fgMain
            else -> fgMuted
        },
        animationSpec = tween(140),
        label = "chrFg",
    )
    Box(
        modifier = Modifier
            .size(width = 36.dp, height = 28.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(bg)
            .hoverable(interaction)
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        SonivaIcon(iconPath, modifier = Modifier.size(15.5.dp), tint = fg)
    }
}

/**
 * Exact Mobile Notification Chip / Snackbar port (`NoticeChipView` in Kit.kt:1093-1258):
 *  - Pure vertical slide-only spring (stiffness = 360f, damping = 0.94f), zero alpha/scale pop!
 *  - Full capsule pill (42dp min height), opaque `blend(surfaceContainerHighest, primaryContainer, dark ? 0.28 : 0.34)`
 *  - Auto-inferred leading icon OR `showEffectApply` spinning 250-deg arc + live left-to-right progress fill!
 */
@Composable
fun SonivaMobileNoticeChip(
    controller: SonivaSnackController,
    bottomInset: Dp,
    usePlayerScheme: Boolean,
    modifier: Modifier = Modifier,
) {
    val sch = if (usePlayerScheme) DesktopMaterialThemeState.currentPlayerScheme() else DesktopMaterialThemeState.currentCoreScheme()
    val chipBgInt = ColorMath.blend(sch.surfaceContainerHighest, sch.primaryContainer, if (sch.dark) 0.28f else 0.34f)
    val chipBg = Color(chipBgInt)
    val primary = Color(sch.primary)
    val errorCol = Color(sch.error)
    val onSurface = Color(sch.onSurface)

    var applyProg by remember { mutableStateOf(0f) }
    var applyDone by remember { mutableStateOf(false) }
    var spinAngle by remember { mutableStateOf(0f) }

    LaunchedEffect(controller.triggerToken, controller.visible) {
        if (!controller.visible) return@LaunchedEffect
        if (controller.isEffectApply) {
            applyProg = 0f
            applyDone = false
            val durNs = controller.effectDelayMs * 1_000_000L
            val startNs = System.nanoTime()
            while (true) {
                var finished = false
                withFrameNanos { nowNs ->
                    val elapsedNs = (nowNs - startNs).coerceAtLeast(0L)
                    applyProg = (elapsedNs.toFloat() / durNs.coerceAtLeast(1L)).coerceIn(0f, 1f)
                    spinAngle = ((elapsedNs / 1_000_000.0) / 650.0 * 360.0).toFloat() % 360f
                    if (elapsedNs >= durNs) finished = true
                }
                if (finished) break
            }
            applyProg = 1f
            applyDone = true
            controller.message = "${controller.effectLabel}を適用完了"
            delay(950L)
            controller.visible = false
        } else {
            applyDone = true
            delay(2400L)
            controller.visible = false
        }
    }

    val offscreenY = bottomInset + 96.dp
    val slideY by animateDpAsState(
        targetValue = if (controller.visible) 0.dp else offscreenY,
        animationSpec = spring(dampingRatio = 0.94f, stiffness = 360f),
        label = "snackSlideY",
    )

    if (!controller.visible && slideY >= offscreenY - 1.dp) return

    Box(
        modifier = modifier
            .padding(bottom = bottomInset, start = 16.dp, end = 16.dp)
            .offset(y = slideY)
            .height(42.dp)
            .clip(CircleShape)
            .background(chipBg)
            .drawBehind {
                if (controller.isEffectApply) {
                    val fillA = if (applyDone) 0.18f else 0.15f
                    drawRect(
                        color = primary.copy(alpha = fillA),
                        topLeft = Offset.Zero,
                        size = Size(size.width * applyProg.coerceIn(0f, 1f), size.height),
                    )
                }
            }
            .padding(start = 14.dp, end = 16.dp),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(9.dp),
        ) {
            if (controller.isEffectApply && !applyDone) {
                Canvas(modifier = Modifier.size(18.dp)) {
                    val sw = 1.9.dp.toPx()
                    val pad = sw * 0.6f
                    drawArc(
                        color = primary,
                        startAngle = spinAngle,
                        sweepAngle = 250f,
                        useCenter = false,
                        topLeft = Offset(pad, pad),
                        size = Size(size.width - pad * 2, size.height - pad * 2),
                        style = Stroke(width = sw, cap = StrokeCap.Round),
                    )
                }
            } else {
                SonivaIcon(
                    pathData = if (controller.isEffectApply) Ic.CHECK else controller.iconPath,
                    modifier = Modifier.size(18.dp),
                    tint = if (controller.isError) errorCol else primary,
                )
            }
            Text(
                text = controller.message,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * Bottom Floating Dock with exact user-requested left-to-right arrangement:
 *  [ フローティングタブバー (ホーム | 検索 | ライブラリ) ] — [ 再生バー (常時表示) ] — [ 音量スライダー (ホイール操作可) ] — [ 設定ボタン (一番右端) ]
 *
 * Even when the Full Player (`再生画面`) is open (`playerExpandP -> 1f`), the Tabs (`ホーム | 検索 | ライブラリ`),
 * Volume Slider, and Settings button remain ALWAYS visible and interactive, smoothly tinting to the Full Player's
 * dark palette while the `再生バー` slot collapses as it lifts into the Full Player!
 */
@Composable
fun SonivaFloatingBottomDock(
    playerUi: SonivaPlayerUiState,
    stageGeo: DesktopStageGeometry,
    activeTab: DesktopTab,
    hasBrowse: Boolean,
    playerExpandP: Float,
    muted: Boolean,
    hiddenForEasterEgg: Boolean = false,
    onSelectTab: (DesktopTab) -> Unit,
    onExpandPlayer: () -> Unit,
    onToggleMute: () -> Unit,
    onVolumeChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    val p = playerExpandP.coerceIn(0f, 1f)
    val dockAlpha = if (hiddenForEasterEgg) 0f else 1f
    val onFullPlayer = p > 0.55f
    // PlayBar hands off seamlessly to MobilePlayerMorphLayer as p rises, and its slot smoothly closes/re-opens!
    val playBarAlpha = if (hiddenForEasterEgg) 0f else (1f - p * 3.6f).coerceIn(0f, 1f)

    BoxWithConstraints(
        modifier = modifier.fillMaxWidth(),
        contentAlignment = Alignment.Center,
    ) {
        val compactWindow = maxWidth < 800.dp
        val ultraCompact = maxWidth < 580.dp
        val restingBarW = when {
            ultraCompact -> 210.dp
            compactWindow -> 276.dp
            else -> 382.dp
        }
        val currentBarSlotW = lerp(restingBarW, 0.dp, p)
        val barGapW = lerp(10.dp, 0.dp, p)

        // Wrap dock controls in a color-interpolated MaterialTheme so Tabs / Volume / Settings seamlessly
        // adopt the Full Player's dark artwork palette as playerExpandP goes 0 -> 1!
        val appCs = MaterialTheme.colorScheme
        val plSch = DesktopMaterialThemeState.currentPlayerScheme()
        val dockCs = if (p <= 0.005f) {
            appCs
        } else {
            appCs.copy(
                primary = lerp(appCs.primary, Color(plSch.primary), p),
                onPrimary = lerp(appCs.onPrimary, Color(plSch.onPrimary), p),
                primaryContainer = lerp(appCs.primaryContainer, Color(plSch.primaryContainer), p),
                onPrimaryContainer = lerp(appCs.onPrimaryContainer, Color(plSch.onPrimaryContainer), p),
                secondaryContainer = lerp(appCs.secondaryContainer, Color(plSch.secondaryContainer), p),
                onSecondaryContainer = lerp(appCs.onSecondaryContainer, Color(plSch.onSecondaryContainer), p),
                surfaceContainer = lerp(appCs.surfaceContainer, Color(plSch.surfaceContainer), p),
                surfaceContainerHigh = lerp(appCs.surfaceContainerHigh, Color(plSch.surfaceContainerHigh), p),
                surfaceContainerHighest = lerp(appCs.surfaceContainerHighest, Color(plSch.surfaceContainerHighest), p),
                onSurface = lerp(appCs.onSurface, Color(plSch.onSurface), p),
                onSurfaceVariant = lerp(appCs.onSurfaceVariant, Color(plSch.onSurfaceVariant), p),
                outline = lerp(appCs.outline, Color(plSch.outline), p),
                outlineVariant = lerp(appCs.outlineVariant, Color(plSch.outlineVariant), p),
                error = lerp(appCs.error, Color(plSch.error), p),
            )
        }

        MaterialTheme(colorScheme = dockCs, typography = MaterialTheme.typography) {
            Row(
                modifier = Modifier
                    .padding(horizontal = if (ultraCompact) 10.dp else 20.dp, vertical = 14.dp)
                    .graphicsLayer { alpha = dockAlpha },
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // 1) Left: Floating Tab Bar (ホーム | 検索 | ライブラリ) — ALWAYS visible!
                Box(
                    modifier = Modifier.onGloballyPositioned { stageGeo.tabBarRect = it.boundsInWindow() },
                ) {
                    FloatingTabBar(
                        activeTab = if (onFullPlayer) null else activeTab,
                        forceCompactLabels = compactWindow,
                        darkBackdropOverride = if (onFullPlayer) true else null,
                        onSelectTab = onSelectTab,
                    )
                }

                if (currentBarSlotW > 0.5.dp) {
                    Spacer(Modifier.width(barGapW))
                    // 2) Between Tab Bar and Settings: Always-Visible 再生バー (collapses into Full Player when p -> 1)
                    Box(
                        modifier = Modifier.width(currentBarSlotW),
                        contentAlignment = Alignment.Center,
                    ) {
                        FloatingPlayBar(
                            playerUi = playerUi,
                            stageGeo = stageGeo,
                            recordRestingBounds = p < 0.035f,
                            visibleAlpha = playBarAlpha,
                            interactive = p < 0.05f && !hiddenForEasterEgg,
                            onExpand = onExpandPlayer,
                            modifier = Modifier.width(restingBarW),
                        )
                    }
                }

                Spacer(Modifier.width(10.dp))

                // 3) Right of 再生バー: Compact ~2-button-wide Volume Slider Pill (mouse-wheel + drag + mute)
                FloatingVolumePill(
                    volume = playerUi.masterVolume,
                    muted = muted,
                    compact = ultraCompact,
                    darkBackdropOverride = if (onFullPlayer) true else null,
                    onToggleMute = onToggleMute,
                    onVolumeChange = onVolumeChange,
                )

                Spacer(Modifier.width(10.dp))

                // 4) Far Right: Independent Circular Settings Button — ALWAYS visible!
                FloatingSettingsButton(
                    selected = !onFullPlayer && !hasBrowse && activeTab == DesktopTab.SETTINGS,
                    darkBackdropOverride = if (onFullPlayer) true else null,
                    onClick = { onSelectTab(DesktopTab.SETTINGS) },
                )
            }
        }
    }
}

/** Mobile Floating Tab Bar with smooth horizontal text show/hide toggle & stretchy dual-spring indicator. */
@Composable
fun FloatingTabBar(
    activeTab: DesktopTab?,
    forceCompactLabels: Boolean = false,
    darkBackdropOverride: Boolean? = null,
    onSelectTab: (DesktopTab) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val dark = darkBackdropOverride ?: DesktopMaterialThemeState.isDark()
    val showLabels = DesktopMaterialThemeState.showTabLabels && !forceCompactLabels
    val dockFill = lerp(cs.surfaceContainerHigh, cs.surfaceContainer, 0.28f)
        .copy(alpha = if (DesktopMaterialThemeState.blurEnabled) (if (dark) 0.88f else 0.92f) else 1f)
    val dockBorder = cs.outlineVariant.copy(alpha = 0.28f)

    val tabs = remember {
        listOf(
            Triple(DesktopTab.HOME, "ホーム", Ic.HOME to Ic.HOME_O),
            Triple(DesktopTab.SEARCH, "検索", Ic.SEARCH to Ic.SEARCH),
            Triple(DesktopTab.LIBRARY, "ライブラリ", Ic.LIBRARY to Ic.LIBRARY_O),
        )
    }
    val selectedIdx = tabs.indexOfFirst { it.first == activeTab }
    val showIndicator = selectedIdx >= 0
    val targetSlotW = if (showLabels) 104.dp else 62.dp
    val slotW by animateDpAsState(targetSlotW, M3.spatialDefault(), label = "tabSlotW")
    val inset = 8.dp
    val dockW = slotW * tabs.size + inset * 2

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
        val pillH = 42.dp * squash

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
                        pressed -> 0.93f
                        selected -> 1.03f
                        hovered -> 1.015f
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

                Row(
                    modifier = Modifier
                        .width(slotW)
                        .fillMaxHeight()
                        .graphicsLayer { scaleX = cellScale; scaleY = cellScale }
                        .clip(CircleShape)
                        .hoverable(interaction)
                        .pointerHoverIcon(PointerIcon.Hand)
                        .clickable(interactionSource = interaction, indication = null) { onSelectTab(tab) },
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    SonivaIcon(
                        pathData = if (selected) icons.first else icons.second,
                        modifier = Modifier.size(21.dp),
                        tint = fg,
                    )
                    AnimatedVisibility(
                        visible = showLabels,
                        enter = expandHorizontally(M3.spatialDefault()) + fadeIn(M3.effectsDefault()),
                        exit = shrinkHorizontally(M3.spatialFast()) + fadeOut(tween(120)),
                    ) {
                        Text(
                            text = label,
                            fontSize = 12.5.sp,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                            color = fg,
                            maxLines = 1,
                            modifier = Modifier.padding(start = 6.dp),
                        )
                    }
                }
            }
        }
    }
}

/**
 * Always-visible 再生バー (Floating Play Bar):
 *  - Remains displayed even when no song is playing (`再生バーは曲が流れていなくても表示`)
 *  - Measures its exact window rect & 42dp artwork rect for the seamless Full Player morph!
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun FloatingPlayBar(
    playerUi: SonivaPlayerUiState,
    stageGeo: DesktopStageGeometry,
    recordRestingBounds: Boolean = true,
    visibleAlpha: Float,
    interactive: Boolean,
    onExpand: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val song = playerUi.current
    val hasSong = song != null
    val cs = MaterialTheme.colorScheme
    val dark = DesktopMaterialThemeState.isDark()
    val playerSch = DesktopMaterialThemeState.currentPlayerScheme()
    val playBtnBg by animateColorAsState(
        if (hasSong) Color(playerSch.primary) else cs.surfaceContainerHighest,
        tween(320),
        label = "mpPlayBg",
    )
    val playBtnFg by animateColorAsState(
        if (hasSong) Color(playerSch.onPrimary) else cs.onSurfaceVariant.copy(alpha = 0.55f),
        tween(320),
        label = "mpPlayFg",
    )

    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val pressed by interaction.collectIsPressedAsState()
    var dragDx by remember { mutableStateOf(0f) }
    val dragAnimX by animateFloatAsState(dragDx, M3.liquid(), label = "mpDragX")
    val pillScale by animateFloatAsState(
        targetValue = when {
            !interactive || !hasSong -> 1f
            pressed -> 0.97f
            hovered -> 1.008f
            else -> 1f
        },
        animationSpec = if (pressed) M3.effectsFast() else M3.liquid(),
        label = "mpScale",
    )

    val baseTint = lerp(cs.surfaceContainerHigh, cs.primaryContainer, if (dark) 0.30f else 0.18f)
    val pillFill = baseTint.copy(alpha = if (DesktopMaterialThemeState.blurEnabled) 0.90f else 0.98f)
    val progress = if (hasSong && playerUi.durationMs > 0L) (playerUi.positionMs.toFloat() / playerUi.durationMs).coerceIn(0f, 1f) else 0f
    val buffered = if (hasSong) playerUi.bufferedFraction.coerceIn(0f, 1f) else 0f
    val progActive = cs.primary
    val progBuf = cs.primary.copy(alpha = 0.32f)
    val progTrack = cs.onSurface.copy(alpha = if (dark) 0.15f else 0.11f)

    Box(
        modifier = modifier
            .height(58.dp)
            .onGloballyPositioned { if (recordRestingBounds) stageGeo.playBarRect = it.boundsInWindow() }
            .graphicsLayer {
                alpha = visibleAlpha
                scaleX = pillScale
                scaleY = pillScale
                translationX = dragAnimX
            }
            .shadow(10.dp, CircleShape, ambientColor = Color.Black.copy(alpha = 0.26f), spotColor = Color.Black.copy(alpha = 0.30f))
            .clip(CircleShape)
            .background(pillFill)
            .border(1.dp, cs.outlineVariant.copy(alpha = 0.26f), CircleShape)
            .then(
                if (interactive && hasSong) {
                    Modifier
                        .hoverable(interaction)
                        .pointerHoverIcon(PointerIcon.Hand)
                        .pointerInput(song?.videoId) {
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
                } else Modifier,
            )
            .drawBehind {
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
            .padding(horizontal = 9.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        Row(
            modifier = Modifier.fillMaxSize(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .onGloballyPositioned { if (recordRestingBounds) stageGeo.playBarArtRect = it.boundsInWindow() },
            ) {
                SonivaArtwork(
                    url = song?.thumb,
                    modifier = Modifier.fillMaxSize(),
                    circle = true,
                    fetchSizePx = 180,
                    placeholderIcon = Ic.NOTE,
                    extractSeed = hasSong,
                    onSeedExtracted = { seed -> if (hasSong) DesktopMaterialThemeState.adaptiveSeed = seed },
                )
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.Center,
            ) {
                if (song != null) {
                    SonivaDraggableMarqueeText(
                        text = song.title,
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.Medium,
                        color = cs.onSurface,
                        marqueeActive = interactive,
                        onClick = if (interactive) onExpand else null,
                        modifier = Modifier.fillMaxWidth(),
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
                } else {
                    Text(
                        text = "再生中の曲はありません",
                        fontSize = 13.sp,
                        lineHeight = 17.sp,
                        fontWeight = FontWeight.Medium,
                        color = cs.onSurfaceVariant,
                        maxLines = 1,
                    )
                    Text(
                        text = "ホームや検索から曲を選んで再生",
                        fontSize = 11.sp,
                        lineHeight = 14.sp,
                        color = cs.onSurfaceVariant.copy(alpha = 0.72f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                val ctrlTint = if (hasSong) cs.onSurface else cs.onSurfaceVariant.copy(alpha = 0.38f)
                SonivaIconBtn(Ic.PREV, size = 30.dp, iconSize = 15.5.dp, contentColor = ctrlTint) {
                    if (interactive && hasSong) Player.previous()
                }
                SonivaIconBtn(
                    iconPath = if (playerUi.isPlaying) Ic.PAUSE else Ic.PLAY,
                    size = 36.dp,
                    iconSize = 18.dp,
                    containerColor = playBtnBg,
                    contentColor = playBtnFg,
                    cornerRadius = 18.dp,
                ) { if (interactive && hasSong) Player.toggle() }
                SonivaIconBtn(Ic.NEXT, size = 30.dp, iconSize = 15.5.dp, contentColor = ctrlTint) {
                    if (interactive && hasSong) Player.next()
                }
            }
        }
    }
}

/**
 * Compact ~2-button-wide Volume Slider Pill positioned right of 再生バー:
 *  - Mouse-wheel scroll adjusts volume smoothly (±5% per notch)
 *  - Click speaker icon to mute/unmute; click or drag pill track to set exact volume
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun FloatingVolumePill(
    volume: Float,
    muted: Boolean,
    compact: Boolean = false,
    darkBackdropOverride: Boolean? = null,
    onToggleMute: () -> Unit,
    onVolumeChange: (Float) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val dark = darkBackdropOverride ?: DesktopMaterialThemeState.isDark()
    val dockFill = lerp(cs.surfaceContainerHigh, cs.surfaceContainer, 0.28f)
        .copy(alpha = if (DesktopMaterialThemeState.blurEnabled) (if (dark) 0.88f else 0.92f) else 1f)
    val dockBorder = cs.outlineVariant.copy(alpha = 0.28f)
    val effVol = if (muted) 0f else volume.coerceIn(0f, 1f)
    val animVol by animateFloatAsState(effVol, M3.spatialFast(), label = "volAnim")

    Row(
        modifier = Modifier
            .width(if (compact) 98.dp else 126.dp)
            .height(58.dp)
            .shadow(10.dp, CircleShape, ambientColor = Color.Black.copy(alpha = 0.24f), spotColor = Color.Black.copy(alpha = 0.28f))
            .clip(CircleShape)
            .background(dockFill)
            .border(1.dp, dockBorder, CircleShape)
            .onPointerEvent(PointerEventType.Scroll) { ev ->
                val dy = ev.changes.firstOrNull()?.scrollDelta?.y ?: 0f
                if (abs(dy) > 0.01f) {
                    val base = if (muted) 0f else volume
                    val next = (base - dy * 0.05f).coerceIn(0f, 1f)
                    onVolumeChange(next)
                }
            }
            .padding(start = 8.dp, end = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        SonivaIconBtn(
            iconPath = if (muted || effVol <= 0.005f) IC_VOLUME_MUTE else IC_VOLUME_UP,
            size = 34.dp,
            iconSize = 18.dp,
            contentColor = if (muted || effVol <= 0.005f) cs.error else cs.onSurfaceVariant,
            onClick = onToggleMute,
        )

        val activeCol = cs.primary
        val trackCol = cs.onSurface.copy(alpha = 0.16f)
        Canvas(
            modifier = Modifier
                .weight(1f)
                .height(28.dp)
                .pointerHoverIcon(PointerIcon.Hand)
                .pointerInput(Unit) {
                    detectTapGestures { off ->
                        onVolumeChange((off.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f))
                    }
                }
                .pointerInput(Unit) {
                    detectHorizontalDragGestures { change, _ ->
                        change.consume()
                        onVolumeChange((change.position.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f))
                    }
                },
        ) {
            val cy = size.height * 0.5f
            val h = 5.dp.toPx()
            val w = size.width.coerceAtLeast(1f)
            val fillW = w * animVol.coerceIn(0f, 1f)
            drawRoundRect(trackCol, Offset(0f, cy - h * 0.5f), Size(w, h), CornerRadius(h, h))
            if (fillW > 1f) {
                drawRoundRect(activeCol, Offset(0f, cy - h * 0.5f), Size(fillW.coerceAtLeast(h), h), CornerRadius(h, h))
            }
            val thW = 3.5.dp.toPx()
            val thH = 16.dp.toPx()
            val tx = fillW.coerceIn(thW * 0.5f, (w - thW * 0.5f).coerceAtLeast(thW * 0.5f))
            drawRoundRect(activeCol, Offset(tx - thW * 0.5f, cy - thH * 0.5f), Size(thW, thH), CornerRadius(thW, thW))
        }
    }
}

@Composable
private fun FloatingSettingsButton(
    selected: Boolean,
    darkBackdropOverride: Boolean? = null,
    onClick: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val dark = darkBackdropOverride ?: DesktopMaterialThemeState.isDark()
    val dockFill = lerp(cs.surfaceContainerHigh, cs.surfaceContainer, 0.28f)
        .copy(alpha = if (DesktopMaterialThemeState.blurEnabled) (if (dark) 0.88f else 0.92f) else 1f)
    val dockBorder = cs.outlineVariant.copy(alpha = 0.28f)

    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.93f else if (hovered) 1.04f else 1f,
        animationSpec = M3.spatialFast(),
        label = "setBtnScale",
    )
    val pillAlpha by animateFloatAsState(if (selected) 1f else 0f, M3.effectsDefault(), label = "setPillA")
    val gearRot by animateFloatAsState(if (selected) 60f else 0f, M3.spatialDefault(), label = "setRot")
    val fg by animateColorAsState(
        targetValue = if (selected) cs.onSecondaryContainer else if (hovered) cs.onSurface else cs.onSurfaceVariant,
        animationSpec = tween(160),
        label = "setFg",
    )

    Box(
        modifier = Modifier
            .size(58.dp)
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .shadow(10.dp, CircleShape, ambientColor = Color.Black.copy(alpha = 0.26f), spotColor = Color.Black.copy(alpha = 0.30f))
            .clip(CircleShape)
            .background(dockFill)
            .border(1.dp, dockBorder, CircleShape)
            .hoverable(interaction)
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(44.dp)
                .graphicsLayer { alpha = pillAlpha; scaleX = 0.85f + 0.15f * pillAlpha; scaleY = 0.85f + 0.15f * pillAlpha }
                .clip(CircleShape)
                .background(cs.secondaryContainer),
        )
        if (hovered && !selected) {
            Box(modifier = Modifier.size(44.dp).clip(CircleShape).background(cs.onSurface.copy(alpha = 0.08f)))
        }
        SonivaIcon(
            pathData = Ic.SETTINGS,
            modifier = Modifier.size(22.dp).graphicsLayer { rotationZ = gearRot },
            tint = fg,
        )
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

/** Mobile Material 3 ConnectedGroup (segmented control with morphing inner corners & Check icon). */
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

/** Mobile StepCounter (− / value / +) for integer settings. */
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
 * Mobile Material 3 Expressive Wavy Seekbar + Loudness Waveform:
 *  - Reports live [onScrubStateChange] (non-null scrubPosMs while holding/dragging, null on release)
 *    so the Full Player jacket shrinks & live BPM/timestamps track scrubbing identically to mobile!
 *  - Pill thumb narrows 4dp -> 2.2dp while dragging via spatialFast!
 */
@Composable
fun SonivaWavySeekBar(
    positionMs: Long,
    durationMs: Long,
    bufferedFraction: Float,
    isPlaying: Boolean,
    onSeekMs: (Long) -> Unit,
    onScrubStateChange: ((Long?) -> Unit)? = null,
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
        animationSpec = infiniteRepeatable(tween(2400, easing = LinearEasing), RepeatMode.Restart),
        label = "phase",
    )
    val hasWaveBars = showWaveform && waveform != null && waveform.isNotEmpty()
    val waveAmp by animateFloatAsState(
        targetValue = if (isPlaying && !dragging && !hasWaveBars) 3.0f else 0f,
        animationSpec = M3.spatialSlow(),
        label = "amp",
    )
    val thumbH by animateFloatAsState(
        targetValue = if (dragging) 28f else if (hovered) 26f else 22f,
        animationSpec = M3.spatialFast(),
        label = "thumbH",
    )
    val thumbW by animateFloatAsState(if (dragging) 2.2f else 4.0f, M3.spatialFast(), label = "thumbW")

    val rawFrac = if (dragging) dragFrac else if (durationMs > 0L) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f
    val activeCol = cs.primary
    val trackCol = cs.onSurface.copy(alpha = 0.16f)
    val bufCol = cs.primary.copy(alpha = 0.36f)

    Canvas(
        modifier = modifier
            .height(if (hasWaveBars) 46.dp else 38.dp)
            .hoverable(interaction)
            .pointerHoverIcon(PointerIcon.Hand)
            .pointerInput(durationMs) {
                detectTapGestures(
                    onPress = { off ->
                        if (durationMs <= 0L) return@detectTapGestures
                        val f = (off.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                        dragging = true
                        dragFrac = f
                        onScrubStateChange?.invoke((durationMs * f).toLong())
                        val released = tryAwaitRelease()
                        dragging = false
                        onScrubStateChange?.invoke(null)
                        if (released) onSeekMs((durationMs * dragFrac).toLong())
                    },
                )
            }
            .pointerInput(durationMs) {
                detectHorizontalDragGestures(
                    onDragStart = { off ->
                        if (durationMs <= 0L) return@detectHorizontalDragGestures
                        dragging = true
                        dragFrac = (off.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                        onScrubStateChange?.invoke((durationMs * dragFrac).toLong())
                    },
                    onHorizontalDrag = { change, _ ->
                        if (!dragging) return@detectHorizontalDragGestures
                        change.consume()
                        dragFrac = (change.position.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                        if (durationMs > 0L) onScrubStateChange?.invoke((durationMs * dragFrac).toLong())
                    },
                    onDragEnd = {
                        val target = (durationMs * dragFrac).toLong()
                        val wasDragging = dragging
                        dragging = false
                        onScrubStateChange?.invoke(null)
                        if (wasDragging && durationMs > 0L) onSeekMs(target)
                    },
                    onDragCancel = {
                        dragging = false
                        onScrubStateChange?.invoke(null)
                    },
                )
            },
    ) {
        val pad = 8.dp.toPx()
        val left = pad
        val right = (size.width - pad).coerceAtLeast(left + 1f)
        val span = right - left
        val cy = size.height * 0.5f
        val thumbX = left + span * rawFrac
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
                val topY = if (waveformPos == WaveformPos.LOWER) cy else cy - amp
                val botY = if (waveformPos == WaveformPos.UPPER) cy else cy + amp
                drawRoundRect(
                    color = col,
                    topLeft = Offset(bx - bw * 0.5f, topY),
                    size = Size(bw, (botY - topY).coerceAtLeast(2f)),
                    cornerRadius = CornerRadius(bw, bw),
                )
            }
        } else {
            val rightStart = (thumbX + thumbGap).coerceAtLeast(left)
            if (right > rightStart + 2f) {
                drawRoundRect(trackCol, Offset(rightStart, cy - trackH * 0.5f), Size(right - rightStart, trackH), CornerRadius(trackH, trackH))
            }
            val bufEnd = left + span * bufferedFraction.coerceIn(0f, 1f)
            if (bufEnd > rightStart + 2f) {
                drawRoundRect(bufCol, Offset(rightStart, cy - trackH * 0.5f), Size((bufEnd - rightStart).coerceAtMost(right - rightStart), trackH), CornerRadius(trackH, trackH))
            }
            val activeEnd = (thumbX - thumbGap).coerceAtMost(right)
            if (waveAmp > 0.12f && activeEnd > left + 8f) {
                val wavelength = 36.dp.toPx()
                val k = (2.0 * PI / wavelength).toFloat()
                val p = Path()
                var x = left
                p.moveTo(x, cy)
                while (x <= activeEnd) {
                    val edge = min((x - left) / 14f, (activeEnd - x) / 12f).coerceIn(0f, 1f)
                    val y = cy + sin((x - left) * k - phase) * waveAmp.dp.toPx() * edge
                    p.lineTo(x, y)
                    x += 2.2f
                }
                drawPath(p, color = activeCol, style = Stroke(width = trackH * 0.92f, cap = StrokeCap.Round, join = StrokeJoin.Round))
            } else if (activeEnd > left + 1f) {
                drawRoundRect(activeCol, Offset(left, cy - trackH * 0.5f), Size((activeEnd - left).coerceAtLeast(trackH), trackH), CornerRadius(trackH, trackH))
            }
            if (right - thumbX > 10.dp.toPx()) {
                drawCircle(color = activeCol, radius = 2.dp.toPx(), center = Offset(right - 2.dp.toPx(), cy))
            }
        }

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

/** Mobile rolling BPM chip with press bounce & bounds reporting for ChipMorphPopup container transform. */
@Composable
fun RollingBpmPill(
    bpmInt: Int,
    isLocalEstimate: Boolean = false,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
) {
    val cs = MaterialTheme.colorScheme
    val amber = Color(0xFFFFC145)
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.94f else 1f, M3.spatialFast(), label = "bpmChSc")

    Row(
        modifier = modifier
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .height(28.dp)
            .clip(CircleShape)
            .background(cs.onSurface.copy(alpha = 0.11f))
            .then(
                if (onClick != null) {
                    Modifier
                        .hoverable(interaction)
                        .pointerHoverIcon(PointerIcon.Hand)
                        .clickable(interactionSource = interaction, indication = null, onClick = onClick)
                } else Modifier,
            )
            .padding(start = 9.dp, end = 11.dp),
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

/**
 * Mobile M3BottomSheet (`Kit.kt:544-685`):
 *  - Bottom-anchored card (max 540dp), top-only 28dp rounded corners, top 36x4dp drag handle
 *  - Scrim fades via effectsDefault / effectsFast; sheet slides smoothly via Motion.liquid / spatialFast!
 *  - Automatically triggers [DesktopModalDepthState] so the underlying app content scales back & GPU-blurs!
 */
@Composable
fun SonivaBottomSheet(
    visible: Boolean,
    onDismiss: () -> Unit,
    maxWidth: Dp = 520.dp,
    content: @Composable () -> Unit,
) {
    DesktopModalDepthState.TrackOpen(visible)

    val scrimAlpha by animateFloatAsState(
        targetValue = if (visible) 0.48f else 0f,
        animationSpec = if (visible) M3.effectsDefault() else M3.effectsFast(),
        label = "bsScrim",
    )
    val slideOffset by animateDpAsState(
        targetValue = if (visible) 0.dp else 420.dp,
        animationSpec = if (visible) M3.liquid() else M3.spatialFast(),
        label = "bsSlide",
    )
    if (!visible && scrimAlpha <= 0.005f && slideOffset >= 410.dp) return

    val cs = MaterialTheme.colorScheme
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = scrimAlpha))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = { if (visible) onDismiss() },
            ),
        contentAlignment = Alignment.BottomCenter,
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = maxWidth)
                .fillMaxWidth()
                .offset(y = slideOffset)
                .clip(RoundedCornerShape(topStart = M3.XL, topEnd = M3.XL))
                .background(cs.surfaceContainerHigh)
                .border(1.dp, cs.outlineVariant.copy(alpha = 0.35f), RoundedCornerShape(topStart = M3.XL, topEnd = M3.XL))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {},
                )
                .padding(start = 24.dp, end = 24.dp, top = 12.dp, bottom = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(
                modifier = Modifier
                    .width(36.dp)
                    .height(4.dp)
                    .clip(CircleShape)
                    .background(cs.onSurfaceVariant.copy(alpha = 0.40f)),
            )
            Spacer(Modifier.height(16.dp))
            Column(modifier = Modifier.fillMaxWidth()) {
                content()
            }
        }
    }
}

/**
 * App-wide modal backdrop depth & GPU blur controller (`ModalBackdropDepth` in `Kit.kt:711-915`):
 * smoothly recedes underlying window content (`1.000 -> 0.964` scale + `10.dp` GPU blur when Material Blur is ON)
 * whenever any bottom sheet or chip morph popup opens.
 */
object DesktopModalDepthState {
    var openCount by mutableStateOf(0)
        private set

    @Composable
    fun TrackOpen(open: Boolean) {
        DisposableEffect(open) {
            if (open) openCount++
            onDispose {
                if (open) openCount = (openCount - 1).coerceAtLeast(0)
            }
        }
    }
}

/** Pure-Kotlin offset wrapper for draggable looping marquee titles (`TitleScrollMath` from `PlayerView.kt:214`). */
object DesktopTitleScrollMath {
    const val RESUME_DELAY_MS = 3_500L
    const val START_PAUSE_MS = 1_400L

    fun wrapOffset(offset: Float, loopSpan: Float): Float {
        if (loopSpan <= 0f) return 0f
        var v = offset % loopSpan
        if (v < 0f) v += loopSpan
        return v
    }
}

/**
 * Exact Desktop port of Mobile `DraggableMarqueeTitle` (`PlayerView.kt:1697-1891`):
 *  - Smooth 60fps looping marquee (`36.dp/s`, `48.dp` loop gap) when single-line text overflows container width.
 *  - Directly grab & drag horizontally with the mouse/touchpad (`曲名が長くスクロールする場合掴める`);
 *    pauses auto-scroll for 3.5 seconds after release before gently resuming!
 *  - Applies real Skia GPU `BlendMode.DstIn` horizontal edge-fade masks (right fade + left fade when scrolled).
 */
@Composable
fun SonivaDraggableMarqueeText(
    text: String,
    fontSize: TextUnit,
    fontWeight: FontWeight = FontWeight.Bold,
    fontFamily: FontFamily = SonivaFonts.sans,
    color: Color = MaterialTheme.colorScheme.onSurface,
    marqueeActive: Boolean = true,
    onClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val style = remember(fontSize, fontWeight, fontFamily, color) {
        TextStyle(
            fontFamily = fontFamily,
            fontSize = fontSize,
            fontWeight = fontWeight,
            color = color,
        )
    }
    val measured = remember(text, style) {
        measurer.measure(text = text, style = style, maxLines = 1, softWrap = false)
    }
    val textW = measured.size.width.toFloat()
    val naturalH = with(density) { (measured.size.height + 4.dp.roundToPx()).toDp() }
    val loopGapPx = with(density) { 48.dp.toPx() }
    val speedPxPerSec = with(density) { 36.dp.toPx() }
    val edgeFadePx = with(density) { 18.dp.toPx() }

    var boxWidthPx by remember { mutableStateOf(0f) }
    var offsetPx by remember(text) { mutableStateOf(0f) }
    var dragging by remember(text) { mutableStateOf(false) }
    var pauseUntilMs by remember(text) { mutableStateOf(System.currentTimeMillis() + DesktopTitleScrollMath.START_PAUSE_MS) }

    val canScroll = boxWidthPx > 4f && textW > boxWidthPx + with(density) { 2.dp.toPx() }
    val loopSpan = (textW + loopGapPx).coerceAtLeast(1f)

    LaunchedEffect(text, canScroll, marqueeActive) {
        if (!canScroll) {
            offsetPx = 0f
            return@LaunchedEffect
        }
        if (!marqueeActive) return@LaunchedEffect
        var lastNs = System.nanoTime()
        while (true) {
            withFrameNanos { nowNs ->
                val dt = ((nowNs - lastNs) / 1_000_000_000f).coerceIn(0f, 0.08f)
                lastNs = nowNs
                if (!dragging && System.currentTimeMillis() >= pauseUntilMs) {
                    val prev = offsetPx
                    val next = DesktopTitleScrollMath.wrapOffset(prev + speedPxPerSec * dt, loopSpan)
                    if (prev > loopSpan * 0.8f && next < loopSpan * 0.2f) {
                        offsetPx = 0f
                        pauseUntilMs = System.currentTimeMillis() + DesktopTitleScrollMath.START_PAUSE_MS
                    } else {
                        offsetPx = next
                    }
                }
            }
        }
    }

    val leftFadeFrac by animateFloatAsState(
        targetValue = if (canScroll && (dragging || offsetPx > with(density) { 2.dp.toPx() })) 1f else 0f,
        animationSpec = tween(180),
        label = "mqLeftFade",
    )

    Box(
        modifier = modifier
            .height(naturalH)
            .onGloballyPositioned { boxWidthPx = it.size.width.toFloat() }
            .then(
                if (canScroll || onClick != null) Modifier.pointerHoverIcon(PointerIcon.Hand) else Modifier,
            )
            .then(
                if (onClick != null) {
                    Modifier.pointerInput(onClick) {
                        detectTapGestures { onClick() }
                    }
                } else Modifier,
            )
            .then(
                if (canScroll) {
                    Modifier.pointerInput(text, loopSpan) {
                        detectHorizontalDragGestures(
                            onDragStart = {
                                dragging = true
                                pauseUntilMs = Long.MAX_VALUE
                            },
                            onHorizontalDrag = { change, dragAmount ->
                                change.consume()
                                offsetPx = DesktopTitleScrollMath.wrapOffset(offsetPx - dragAmount, loopSpan)
                            },
                            onDragEnd = {
                                dragging = false
                                pauseUntilMs = System.currentTimeMillis() + DesktopTitleScrollMath.RESUME_DELAY_MS
                            },
                            onDragCancel = {
                                dragging = false
                                pauseUntilMs = System.currentTimeMillis() + DesktopTitleScrollMath.RESUME_DELAY_MS
                            },
                        )
                    }
                } else Modifier,
            )
            .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
            .drawWithContent {
                val w = size.width
                val h = size.height
                if (w <= 1f || h <= 1f) return@drawWithContent
                val y = ((h - measured.size.height) * 0.5f)
                if (!canScroll) {
                    drawText(measured, color = color, topLeft = Offset(0f, y))
                } else {
                    val x1 = -offsetPx
                    val x2 = x1 + loopSpan
                    drawText(measured, color = color, topLeft = Offset(x1, y))
                    if (x2 < w) {
                        drawText(measured, color = color, topLeft = Offset(x2, y))
                    }
                    val rStop = (1f - (edgeFadePx / w).coerceIn(0.03f, 0.26f))
                    val lStop = ((edgeFadePx / w).coerceIn(0.03f, 0.26f)) * leftFadeFrac
                    val maskBrush = if (lStop > 0.004f) {
                        Brush.horizontalGradient(
                            0f to Color.Black.copy(alpha = 1f - leftFadeFrac),
                            lStop to Color.Black,
                            rStop to Color.Black,
                            1f to Color.Transparent,
                        )
                    } else {
                        Brush.horizontalGradient(
                            0f to Color.Black,
                            rStop to Color.Black,
                            1f to Color.Transparent,
                        )
                    }
                    drawRect(brush = maskBrush, blendMode = BlendMode.DstIn)
                }
            },
    )
}

/**
 * Scroll-aware vertical `BlendMode.DstIn` alpha fade mask (`EdgeFadeFrame` / `inlineStage` port):
 *  - Fades top edge over [topFade] when [state] is scrolled away from top (`canScrollBackward`),
 *    starting at [topMaskOffset] (e.g. right under the transparent 42dp window titlebar!).
 *  - Fades bottom edge over [bottomFade] when [state] can scroll further down (`canScrollForward`),
 *    or always over [persistentBottomFade] behind the floating bottom dock.
 */
fun Modifier.lazyListVerticalFadeMask(
    state: LazyListState,
    topMaskOffset: Dp = 0.dp,
    topFade: Dp = 26.dp,
    bottomFade: Dp = 40.dp,
    persistentBottomFade: Dp = 0.dp,
): Modifier = composed {
    val canBack by remember(state) { derivedStateOf { state.canScrollBackward } }
    val canFwd by remember(state) { derivedStateOf { state.canScrollForward } }
    val topStrength by animateFloatAsState(if (canBack) 1f else 0f, tween(200), label = "vMaskTop")
    val botStrength by animateFloatAsState(if (canFwd) 1f else 0f, tween(200), label = "vMaskBot")

    this
        .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
        .drawWithContent {
            drawContent()
            val h = size.height
            if (h <= 8f) return@drawWithContent
            val tOff = topMaskOffset.toPx().coerceIn(0f, h * 0.35f)
            val tBand = (topFade.toPx() * topStrength).coerceIn(0f, h * 0.25f)
            val bBand = maxOf(bottomFade.toPx() * botStrength, persistentBottomFade.toPx()).coerceIn(0f, h * 0.30f)
            if (tBand < 0.5f && bBand < 0.5f) return@drawWithContent

            val s0 = (tOff / h).coerceIn(0f, 0.35f)
            val s1 = ((tOff + tBand) / h).coerceIn(s0 + 0.001f, 0.48f)
            val s2 = ((h - bBand) / h).coerceIn(0.52f, 0.999f)
            val topAlpha = 1f - topStrength
            val botAlpha = if (bBand > 0.5f) 0f else 1f
            drawRect(
                brush = Brush.verticalGradient(
                    0.00f to Color.Black.copy(alpha = topAlpha),
                    s0 to Color.Black.copy(alpha = topAlpha),
                    s1 to Color.Black,
                    s2 to Color.Black,
                    1.00f to Color.Black.copy(alpha = botAlpha),
                ),
                blendMode = BlendMode.DstIn,
            )
        }
}

/** Scroll-aware horizontal `BlendMode.DstIn` edge fade mask for horizontal shelves & Speed Dial! */
fun Modifier.lazyRowHorizontalFadeMask(
    state: LazyListState,
    edgeFade: Dp = 24.dp,
): Modifier = composed {
    val canLeft by remember(state) { derivedStateOf { state.canScrollBackward } }
    val canRight by remember(state) { derivedStateOf { state.canScrollForward } }
    val leftS by animateFloatAsState(if (canLeft) 1f else 0f, tween(180), label = "hMaskL")
    val rightS by animateFloatAsState(if (canRight) 1f else 0f, tween(180), label = "hMaskR")

    this
        .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
        .drawWithContent {
            drawContent()
            val w = size.width
            if (w <= 12f || (leftS < 0.02f && rightS < 0.02f)) return@drawWithContent
            val lStop = ((edgeFade.toPx() * leftS) / w).coerceIn(0.001f, 0.22f)
            val rStop = (1f - ((edgeFade.toPx() * rightS) / w)).coerceIn(0.78f, 0.999f)
            drawRect(
                brush = Brush.horizontalGradient(
                    0.00f to Color.Black.copy(alpha = 1f - leftS),
                    lStop to Color.Black,
                    rStop to Color.Black,
                    1.00f to Color.Black.copy(alpha = 1f - rightS),
                ),
                blendMode = BlendMode.DstIn,
            )
        }
}

/**
 * 4-sided `BlendMode.DstIn` soft edge feather (`Blur.kt:726-751` Solid jacket melt & `EdgeFadeFrame` preview stage):
 * smoothly melts all 4 edges into transparency when [strength] > 0.
 */
fun Modifier.fourSidedFeatherMask(
    strength: Float = 1f,
    horizontalSpanFrac: Float = 0.085f,
    verticalSpanFrac: Float = 0.085f,
): Modifier = if (strength <= 0.005f) {
    this
} else {
    this
        .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
        .drawWithContent {
            drawContent()
            val s = strength.coerceIn(0f, 1f)
            val edgeAlpha = 1f - s
            val hx = (horizontalSpanFrac * s).coerceIn(0.005f, 0.32f)
            val vy = (verticalSpanFrac * s).coerceIn(0.005f, 0.32f)
            drawRect(
                brush = Brush.horizontalGradient(
                    0f to Color.Black.copy(alpha = edgeAlpha),
                    hx to Color.Black,
                    (1f - hx) to Color.Black,
                    1f to Color.Black.copy(alpha = edgeAlpha),
                ),
                blendMode = BlendMode.DstIn,
            )
            drawRect(
                brush = Brush.verticalGradient(
                    0f to Color.Black.copy(alpha = edgeAlpha),
                    vy to Color.Black,
                    (1f - vy) to Color.Black,
                    1f to Color.Black.copy(alpha = edgeAlpha),
                ),
                blendMode = BlendMode.DstIn,
            )
        }
}
