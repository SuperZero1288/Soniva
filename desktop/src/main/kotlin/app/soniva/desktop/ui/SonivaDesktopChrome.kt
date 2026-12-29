package app.soniva.desktop.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDecay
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
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.scrollBy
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
import androidx.compose.animation.core.animateDecay
import androidx.compose.animation.splineBasedDecay
import androidx.compose.runtime.rememberCoroutineScope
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
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.onPointerEvent
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.graphics.drawscope.DrawScope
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
import app.soniva.PlayerTheme
import app.soniva.Prefs
import app.soniva.WaveformPos
import app.soniva.net.GitHubUpdater
import app.soniva.player.PState
import app.soniva.player.Player
import app.soniva.player.WaveformMath
import app.soniva.ui.ColorMath
import app.soniva.ui.Ic
import app.soniva.ui.QrCode
import app.soniva.ui.Scheme
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.jetbrains.skia.FilterTileMode
import org.jetbrains.skia.ImageFilter
import org.jetbrains.skia.RRect
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

const val SONIVA_TITLEBAR_HEIGHT_DP = 42

private const val IC_MAXIMIZE = "M6 5h12c.55 0 1 .45 1 1v12c0 .55-.45 1-1 1H6c-.55 0-1-.45-1-1V6c0-.55.45-1 1-1zm1 2v10h10V7H7z"
private const val IC_RESTORE = "M8 4h11c.55 0 1 .45 1 1v11h-2V6H8V4zM5 8h10c.55 0 1 .45 1 1v10c0 .55-.45 1-1 1H5c-.55 0-1-.45-1-1V9c0-.55.45-1 1-1zm1 2v8h8v-8H6z"
private const val IC_VOLUME_MUTE = "M16.5 12c0-1.77-1.02-3.29-2.5-4.03v2.21l2.45 2.45c.03-.2.05-.41.05-.63zm2.5 0c0 .94-.2 1.82-.54 2.64l1.51 1.51C20.63 14.91 21 13.5 21 12c0-4.28-2.99-7.86-7-8.77v2.06c2.89.86 5 3.54 5 6.71zM4.27 3L3 4.27 7.73 9H3v6h4l5 5v-6.73l4.25 4.25c-.67.52-1.42.93-2.25 1.18v2.06c1.38-.31 2.63-.95 3.69-1.81L19.73 21 21 19.73l-9-9L4.27 3zM12 4L9.91 6.09 12 8.18V4z"
private const val IC_VOLUME_UP = "M3 9v6h4l5 5V4L7 9H3zm13.5 3c0-1.77-1.02-3.29-2.5-4.03v8.05c1.48-.73 2.5-2.25 2.5-4.02zM14 3.23v2.06c2.89.86 5 3.54 5 6.71s-2.11 5.85-5 6.71v2.06c4.01-.91 7-4.49 7-8.77s-2.99-7.86-7-8.77z"

/**
 * Borderless overlaid Material titlebar:
 *  - 100% transparent background with ZERO bottom divider line so there is no seam between top chrome and content.
 *  - Smoothly interpolates text/icon tints into the Full Player's scheme as [playerExpandP] goes 0 -> 1.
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
    val tw = LocalAppThemeWeights.current
    val plSch = DesktopMaterialThemeState.currentPlayerScheme()
    val t = playerExpandP.coerceIn(0f, 1f)
    val fgMain = lerp(cs.onSurface, Color(plSch.onSurface), t)
    val fgMuted = lerp(cs.onSurfaceVariant, Color(plSch.onSurfaceVariant), t)
    val isEv = tw.everything > 0.5f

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
                    text = if (isEv) "SONIVA" else "Soniva",
                    style = MaterialTheme.typography.titleSmall.copy(
                        fontFamily = if (isEv) SonivaFonts.mono else SonivaFonts.sans,
                        fontWeight = FontWeight.Bold,
                    ),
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
                        if (ytmSynced) SyncDotChip("YTM", cs.primaryContainer, cs.onPrimaryContainer, isEv)
                        if (scSynced) SyncDotChip("SC", cs.tertiaryContainer, cs.onTertiaryContainer, isEv)
                        if (discordConnected) SyncDotChip("Discord", cs.secondaryContainer, cs.onSecondaryContainer, isEv)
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
private fun SyncDotChip(label: String, bg: Color, fg: Color, isEv: Boolean) {
    val dotCol = if (isEv) Color(Scheme.NOTHING_RED) else fg
    Row(
        modifier = Modifier
            .clip(CircleShape)
            .background(bg.copy(alpha = 0.82f))
            .then(if (isEv) Modifier.border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape) else Modifier)
            .padding(horizontal = 9.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Box(modifier = Modifier.size(6.dp).clip(CircleShape).background(dotCol))
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(
                fontFamily = if (isEv) SonivaFonts.mono else SonivaFonts.sans,
                fontWeight = FontWeight.SemiBold,
            ),
            color = fg,
        )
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
 */
@Composable
fun SonivaMobileNoticeChip(
    controller: SonivaSnackController,
    bottomInset: Dp,
    usePlayerScheme: Boolean,
    modifier: Modifier = Modifier,
) {
    val tw = LocalAppThemeWeights.current
    val sch = if (usePlayerScheme) DesktopMaterialThemeState.currentPlayerScheme() else DesktopMaterialThemeState.currentCoreScheme()
    val chipBgInt = if (tw.everything > 0.5f) {
        sch.surfaceContainerHigh
    } else {
        ColorMath.blend(sch.surfaceContainerHighest, sch.primaryContainer, if (sch.dark) 0.28f else 0.34f)
    }
    val chipBg = Color(chipBgInt)
    val primary = if (tw.everything > 0.5f) Color(Scheme.NOTHING_RED) else Color(sch.primary)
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
            .shadow(8.dp, CircleShape)
            .clip(CircleShape)
            .sonivaFrostedSurface(chipBg, 99.dp)
            .then(
                // Graphite is strictly borderless (like mobile); reserve 1.dp rim strictly for Everything!
                if (tw.everything > 0.4f) {
                    Modifier.border(1.dp, Color(sch.outlineVariant), CircleShape)
                } else Modifier,
            )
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
 * Zero-Readback GPU Translucent Frosted Chrome (`Prefs.blur` port for UI Chrome — Tabs, PlayBar, Buttons, Chips):
 *  - Avoids Windows D3D12 `SaveLayerRec(backdrop)` full-framebuffer copies (~56 MB/frame across dock pills at 144Hz)
 *    which previously caused heavy scroll/animation stutter.
 *  - When `blurEnabled == true`, renders silky hardware-blended translucent glass with a subtle top specular sheen
 *    (0.02 ms GPU cost, locked 100-240 FPS!). When `false`, renders crisp opaque solid chrome.
 */
fun Modifier.sonivaFrostedSurface(
    fillColor: Color,
    cornerRadius: Dp,
    blurRadius: Dp = 18.dp,
    frostedAlpha: Float = 0.78f,
): Modifier = composed {
    val blurOn = DesktopMaterialThemeState.blurEnabled
    if (!blurOn) {
        this.background(fillColor.copy(alpha = 1f))
    } else {
        val isDark = DesktopMaterialThemeState.isDark()
        val effAlpha = (fillColor.alpha * frostedAlpha).coerceIn(0.64f, 0.88f)
        val topTint = fillColor.copy(alpha = effAlpha)
        val botTint = fillColor.copy(alpha = (effAlpha + 0.08f).coerceAtMost(0.94f))
        val sheenTop = (if (isDark) Color.White else Color.White).copy(alpha = if (isDark) 0.09f else 0.34f)
        this.drawBehind {
            val w = size.width
            val h = size.height
            if (w > 1f && h > 1f) {
                val rad = cornerRadius.toPx().coerceIn(0f, min(w, h) * 0.5f)
                drawRoundRect(
                    brush = Brush.verticalGradient(listOf(topTint, botTint)),
                    size = size,
                    cornerRadius = CornerRadius(rad, rad),
                )
                drawRoundRect(
                    brush = Brush.verticalGradient(0f to sheenTop, 0.38f to Color.Transparent),
                    size = size,
                    cornerRadius = CornerRadius(rad, rad),
                )
            }
        }
    }
}

/**
 * Pure testable macOS-like critically-damped exponential smooth-scroll step integrator:
 * converts discrete Windows mouse-wheel ticks into silky refresh-rate-independent 100-240 Hz glide!
 */
object DesktopSmoothScrollMath {
    const val DEFAULT_DAMPING_HZ = 15.5f
    const val SETTLE_EPS_PX = 0.35f

    /** Returns `(stepPx, nextRemainingPx)` for one display frame of duration [dtSec]. */
    fun step(remainingPx: Float, dtSec: Float, dampingHz: Float = DEFAULT_DAMPING_HZ): Pair<Float, Float> {
        if (abs(remainingPx) <= SETTLE_EPS_PX) return remainingPx to 0f
        val dt = dtSec.coerceIn(0.0005f, 0.05f)
        val frac = (1.0 - exp(-dampingHz.toDouble() * dt.toDouble())).toFloat().coerceIn(0.01f, 1f)
        val delta = remainingPx * frac
        val next = remainingPx - delta
        return if (abs(next) <= SETTLE_EPS_PX) remainingPx to 0f else delta to next
    }
}

private class SmoothWheelController {
    var remainingPx = 0f
    var job: Job? = null
}

/**
 * Reusable Mouse Click-Drag Scroll + Fling Inertia + macOS-Smooth High-FPS Vertical Wheel Scroll:
 *  - `Orientation.Vertical`: intercepts discrete mouse-wheel ticks (`PointerEventPass.Initial`) and drives a silky
 *    `withFrameNanos` exponential integrator at full monitor Hz (100-240+ FPS) PLUS mouse-drag + inertia fling!
 *  - `Orientation.Horizontal`: mouse click-drag + fling inertia ONLY — NEVER hijacks the mouse wheel!
 */
@OptIn(ExperimentalComposeUiApi::class)
fun Modifier.mouseDragScroll(
    state: ScrollableState,
    orientation: Orientation = Orientation.Vertical,
    enabled: Boolean = true,
): Modifier = composed {
    if (!enabled) return@composed this
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val decay = splineBasedDecay<Float>(density)
    val wheel = remember(state, orientation) { SmoothWheelController() }
    val pxPerNotch = with(density) { 86.dp.toPx() }

    val wheelMod = if (orientation == Orientation.Vertical) {
        Modifier.onPointerEvent(PointerEventType.Scroll, PointerEventPass.Initial) { ev ->
            val dy = ev.changes.firstOrNull()?.scrollDelta?.y ?: 0f
            if (abs(dy) > 0.001f) {
                ev.changes.forEach { it.consume() }
                val impulse = dy * pxPerNotch
                // Instant direction reversal feels crisp like macOS NSScrollView
                if (wheel.remainingPx * impulse < 0f) wheel.remainingPx = 0f
                wheel.remainingPx = (wheel.remainingPx + impulse).coerceIn(-pxPerNotch * 14f, pxPerNotch * 14f)
                if (wheel.job?.isActive != true) {
                    wheel.job = scope.launch {
                        var lastNs = System.nanoTime()
                        state.scroll {
                            while (abs(wheel.remainingPx) > 0.01f) {
                                var stepPx = 0f
                                withFrameNanos { nowNs ->
                                    val dt = ((nowNs - lastNs) / 1_000_000_000f).coerceIn(0.0005f, 0.05f)
                                    lastNs = nowNs
                                    val (d, next) = DesktopSmoothScrollMath.step(wheel.remainingPx, dt)
                                    stepPx = d
                                    wheel.remainingPx = next
                                }
                                if (abs(stepPx) > 0.001f) {
                                    val consumed = scrollBy(stepPx)
                                    if (abs(consumed) < 0.05f && abs(stepPx) > 1.0f) {
                                        wheel.remainingPx = 0f
                                        break
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    } else Modifier

    this
        .then(wheelMod)
        .pointerInput(state, orientation) {
            val tracker = VelocityTracker()
            detectDragGestures(
                onDragStart = { offset ->
                    wheel.remainingPx = 0f
                    wheel.job?.cancel()
                    tracker.resetTracking()
                    tracker.addPosition(System.currentTimeMillis(), offset)
                },
                onDrag = { change, dragAmount ->
                    change.consume()
                    tracker.addPosition(change.uptimeMillis, change.position)
                    val delta = if (orientation == Orientation.Horizontal) dragAmount.x else dragAmount.y
                    if (abs(delta) > 0.1f) {
                        scope.launch {
                            state.scrollBy(-delta)
                        }
                    }
                },
                onDragEnd = {
                    val vel = tracker.calculateVelocity()
                    val v0 = -(if (orientation == Orientation.Horizontal) vel.x else vel.y)
                    if (abs(v0) > 120f) {
                        scope.launch {
                            var lastVal = 0f
                            state.scroll {
                                AnimationState(0f, v0.coerceIn(-9500f, 9500f)).animateDecay(decay) {
                                    val step = value - lastVal
                                    lastVal = value
                                    val consumed = scrollBy(step)
                                    if (abs(step - consumed) > 0.5f) cancelAnimation()
                                }
                            }
                        }
                    }
                },
            )
        }
}

/** Shared helper computing theme-specific floating dock surface, border, and active pill colors. */
@Composable
private fun rememberDockSurfaceStyle(darkBackdropOverride: Boolean?): Triple<Color, Color, Dp> {
    val cs = MaterialTheme.colorScheme
    val tw = LocalAppThemeWeights.current
    val dark = darkBackdropOverride ?: DesktopMaterialThemeState.isDark()

    val matFill = lerp(cs.surfaceContainerHigh, cs.primaryContainer, if (dark) 0.24f else 0.14f)
    val solidFill = if (dark) Color(0xFF1C1C20) else Color(0xFFF6F6FA)
    val grFill = if (dark) Color(0xFF161616) else Color(0xFFFFFFFF)
    val evFill = cs.surfaceContainer

    val fill = when {
        tw.everything > 0.5f -> evFill
        tw.graphite > 0.5f -> grFill
        tw.solid > 0.5f -> solidFill
        else -> matFill
    }
    val border = when {
        tw.everything > 0.5f -> cs.outline.copy(alpha = 0.85f)
        tw.graphite > 0.5f -> Color.Transparent // Graphite has ZERO outline (matches Mobile SettingsScreen.cardBg)
        tw.solid > 0.5f -> if (dark) Color.White.copy(alpha = 0.12f) else Color.Black.copy(alpha = 0.07f)
        else -> Color.Transparent
    }
    val corner = when {
        tw.graphite > 0.5f -> 20.dp
        else -> 29.dp
    }
    return Triple(fill, border, corner)
}

/**
 * Bottom Floating Dock:
 *  [ フローティングタブバー (ホーム | 検索 | ライブラリ) ] — [ 再生バー (常時表示・再生画面と7パーツ完全共有) ] — [ 音量スライダー (中央寄り配置 + 上部オドメーターチップ) ] — [ 設定ボタン (一番右端) ]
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
    // Hide the resting dock PlayBar immediately once MobilePlayerMorphLayer takes over its 7 shared parts (zero ghosting!)
    val hasMorphTakeover = p > 0.002f && playerUi.current != null
    val playBarAlpha = when {
        hiddenForEasterEgg -> 0f
        hasMorphTakeover -> 0f
        else -> (1f - p * 3.6f).coerceIn(0f, 1f)
    }

    BoxWithConstraints(
        modifier = modifier.fillMaxWidth(),
        contentAlignment = Alignment.Center,
    ) {
        val compactWindow = maxWidth < 880.dp
        val ultraCompact = maxWidth < 640.dp
        val restingBarW = when {
            ultraCompact -> 192.dp
            compactWindow -> 246.dp
            else -> 332.dp
        }
        val currentBarSlotW = lerp(restingBarW, 0.dp, p)
        val dockGap = if (ultraCompact) 6.dp else 8.dp
        val barGapW = lerp(dockGap, 0.dp, p)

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
                inverseSurface = lerp(appCs.inverseSurface, Color(plSch.inverseSurface), p),
                inverseOnSurface = lerp(appCs.inverseOnSurface, Color(plSch.inverseOnSurface), p),
                error = lerp(appCs.error, Color(plSch.error), p),
            )
        }

        MaterialTheme(colorScheme = dockCs, typography = MaterialTheme.typography) {
            Row(
                modifier = Modifier
                    .padding(horizontal = if (ultraCompact) 10.dp else 18.dp, vertical = 14.dp)
                    .graphicsLayer { alpha = dockAlpha },
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier.onGloballyPositioned { stageGeo.tabBarRect = it.boundsInWindow() },
                ) {
                    FloatingTabBar(
                        activeTab = if (onFullPlayer) null else activeTab,
                        forceCompactLabels = compactWindow,
                        darkBackdropOverride = if (onFullPlayer) !DesktopMaterialThemeState.isPlayerLight() else null,
                        onSelectTab = onSelectTab,
                    )
                }

                if (currentBarSlotW > 0.5.dp) {
                    Spacer(Modifier.width(barGapW))
                    Box(
                        modifier = Modifier.width(currentBarSlotW),
                        contentAlignment = Alignment.Center,
                    ) {
                        FloatingPlayBar(
                            playerUi = playerUi,
                            stageGeo = stageGeo,
                            recordRestingBounds = p <= 0.002f,
                            visibleAlpha = playBarAlpha,
                            interactive = p < 0.04f && !hiddenForEasterEgg,
                            onExpand = onExpandPlayer,
                            modifier = Modifier.width(restingBarW),
                        )
                    }
                }

                Spacer(Modifier.width(dockGap))

                FloatingVolumePill(
                    volume = playerUi.masterVolume,
                    muted = muted,
                    compact = ultraCompact,
                    darkBackdropOverride = if (onFullPlayer) !DesktopMaterialThemeState.isPlayerLight() else null,
                    onToggleMute = onToggleMute,
                    onVolumeChange = onVolumeChange,
                )

                Spacer(Modifier.width(dockGap))

                FloatingSettingsButton(
                    selected = !onFullPlayer && !hasBrowse && activeTab == DesktopTab.SETTINGS,
                    darkBackdropOverride = if (onFullPlayer) !DesktopMaterialThemeState.isPlayerLight() else null,
                    onClick = { onSelectTab(DesktopTab.SETTINGS) },
                )
            }
        }
    }
}

/** Mobile Floating Tab Bar adapting authentically across Material / Solid / Graphite / Everything! */
@Composable
fun FloatingTabBar(
    activeTab: DesktopTab?,
    forceCompactLabels: Boolean = false,
    darkBackdropOverride: Boolean? = null,
    onSelectTab: (DesktopTab) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val tw = LocalAppThemeWeights.current
    val dark = darkBackdropOverride ?: DesktopMaterialThemeState.isDark()
    val showLabels = DesktopMaterialThemeState.showTabLabels && !forceCompactLabels
    val (dockFill, dockBorder, dockCorner) = rememberDockSurfaceStyle(darkBackdropOverride)
    val dockShape = RoundedCornerShape(dockCorner)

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

    val pillFill = when {
        tw.everything > 0.5f -> cs.inverseSurface
        tw.graphite > 0.5f -> lerp(cs.surfaceContainerHighest, cs.primary, if (dark) 0.22f else 0.14f)
        tw.solid > 0.5f -> lerp(if (dark) Color(0xFF34343C) else Color.White, cs.primary, if (dark) 0.26f else 0.14f)
        else -> cs.secondaryContainer
    }
    val activeFg = when {
        tw.everything > 0.5f -> cs.inverseOnSurface
        tw.graphite > 0.5f -> cs.primary
        tw.solid > 0.5f -> cs.primary
        else -> cs.onSecondaryContainer
    }
    val pillShape = RoundedCornerShape(if (tw.graphite > 0.5f) 14.dp else 21.dp)

    BoxWithConstraints(
        modifier = Modifier
            .width(dockW)
            .height(58.dp)
            .shadow(10.dp, dockShape, ambientColor = Color.Black.copy(alpha = 0.24f), spotColor = Color.Black.copy(alpha = 0.28f))
            .clip(dockShape)
            .sonivaFrostedSurface(dockFill, dockCorner)
            .then(if (dockBorder != Color.Transparent) Modifier.border(1.dp, dockBorder, dockShape) else Modifier),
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
                    .then(if (tw.solid > 0.5f && !dark) Modifier.shadow(3.dp, pillShape) else Modifier)
                    .clip(pillShape)
                    .background(pillFill),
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
                    targetValue = if (selected) activeFg else if (hovered) cs.onSurface else cs.onSurfaceVariant,
                    animationSpec = tween(150),
                    label = "tabFg",
                )

                Row(
                    modifier = Modifier
                        .width(slotW)
                        .fillMaxHeight()
                        .graphicsLayer { scaleX = cellScale; scaleY = cellScale }
                        .clip(pillShape)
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
                            fontFamily = if (tw.everything > 0.5f) SonivaFonts.mono else SonivaFonts.sans,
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
 * Always-visible 再生バー (Floating Play Bar) adapting across Material / Solid / Graphite / Everything!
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
    val tw = LocalAppThemeWeights.current
    val dark = DesktopMaterialThemeState.isDark()
    val playerSch = DesktopMaterialThemeState.currentPlayerScheme()
    val isEv = tw.everything > 0.5f
    val isSolid = tw.solid > 0.5f
    val isGr = tw.graphite > 0.5f

    val targetPlayBg = when {
        !hasSong -> cs.surfaceContainerHighest
        isEv -> Color(Scheme.NOTHING_RED)
        isSolid -> Color.Transparent
        isGr -> cs.primary
        else -> Color(playerSch.primary)
    }
    val targetPlayFg = when {
        !hasSong -> cs.onSurfaceVariant.copy(alpha = 0.55f)
        isEv -> Color.White
        isSolid -> cs.onSurface
        isGr -> cs.onPrimary
        else -> Color(playerSch.onPrimary)
    }
    val playBtnBg by animateColorAsState(targetPlayBg, tween(240), label = "mpPlayBg")
    val playBtnFg by animateColorAsState(targetPlayFg, tween(240), label = "mpPlayFg")

    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val pressed by interaction.collectIsPressedAsState()
    var dragDx by remember { mutableStateOf(0f) }
    val dragAnimX by animateFloatAsState(dragDx, M3.spatialFast(), label = "mpDragX")

    // Smooth directional track-skip slide inside 再生バー (`再生バーでの曲送りも滑らかなアニメーションにする`)
    var lastBarVid by remember { mutableStateOf(song?.videoId) }
    var lastBarIdx by remember { mutableStateOf(playerUi.queueIndex) }
    var barSkipDir by remember { mutableStateOf(1f) }
    val barSkipSlide = remember { Animatable(0f) }
    LaunchedEffect(song?.videoId) {
        val vid = song?.videoId
        if (vid != null && vid != lastBarVid && lastBarVid != null) {
            val dir = if (playerUi.queueIndex >= lastBarIdx) 1f else -1f
            barSkipDir = dir
            lastBarVid = vid
            lastBarIdx = playerUi.queueIndex
            barSkipSlide.snapTo(1f)
            barSkipSlide.animateTo(0f, M3.spatialDefault())
        } else {
            lastBarVid = vid
            lastBarIdx = playerUi.queueIndex
        }
    }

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

    val (baseDockFill, dockBorder, dockCorner) = rememberDockSurfaceStyle(null)
    val pillFill = when {
        isEv || isGr || isSolid -> baseDockFill
        else -> lerp(cs.surfaceContainerHigh, cs.primaryContainer, if (dark) 0.30f else 0.18f)
    }
    val barShape = RoundedCornerShape(dockCorner)

    val progActive = if (isEv) Color(Scheme.NOTHING_RED) else cs.primary
    val progBuf = progActive.copy(alpha = 0.32f)
    val progTrack = cs.onSurface.copy(alpha = if (dark) 0.15f else 0.11f)

    val density = LocalDensity.current
    val progressInsetPx = with(density) { (if (isGr) 16.dp else 24.dp).toPx() }
    val progressHeightPx = with(density) { (if (isEv) 2.dp else 2.5.dp).toPx() }
    val progressBottomOffsetPx = with(density) { 3.dp.toPx() }

    Box(
        modifier = modifier
            .height(58.dp)
            .onGloballyPositioned { coords ->
                if (recordRestingBounds) {
                    val b = coords.boundsInWindow()
                    val rootSz = coords.findRootCoordinates().size
                    stageGeo.playBarWinW = rootSz.width.toFloat()
                    stageGeo.playBarWinH = rootSz.height.toFloat()
                    stageGeo.playBarRect = b
                    val x0 = b.left + progressInsetPx
                    val x1 = (b.right - progressInsetPx).coerceAtLeast(x0 + 2f)
                    val cy = b.bottom - progressBottomOffsetPx
                    stageGeo.playBarProgressRect = Rect(
                        left = x0,
                        top = cy - progressHeightPx * 0.5f,
                        right = x1,
                        bottom = cy + progressHeightPx * 0.5f,
                    )
                }
            }
            .graphicsLayer {
                alpha = visibleAlpha
                scaleX = pillScale
                scaleY = pillScale
                translationX = dragAnimX
            }
            .shadow(10.dp, barShape, ambientColor = Color.Black.copy(alpha = 0.24f), spotColor = Color.Black.copy(alpha = 0.28f))
            .clip(barShape)
            .sonivaFrostedSurface(pillFill, dockCorner)
            .then(if (dockBorder != Color.Transparent) Modifier.border(1.dp, dockBorder, barShape) else Modifier)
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
                // Draw-phase read of positionMs/bufferedFraction -> ZERO 25Hz FloatingPlayBar recompositions during playback!
                val dur = playerUi.durationMs
                val progress = if (hasSong && dur > 0L) (playerUi.positionMs.toFloat() / dur).coerceIn(0f, 1f) else 0f
                val buffered = if (hasSong) playerUi.bufferedFraction.coerceIn(0f, 1f) else 0f
                val inset = if (isGr) 16.dp.toPx() else 24.dp.toPx()
                val y = size.height - 3.dp.toPx()
                val x0 = inset
                val x1 = (size.width - inset).coerceAtLeast(x0 + 1f)
                val span = x1 - x0
                val sw = if (isEv) 2.dp.toPx() else 2.5.dp.toPx()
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
        val barTrackOffsetPx = with(density) { 18.dp.toPx() } * barSkipSlide.value * barSkipDir + dragAnimX * 0.45f
        val barTrackAlpha = (1f - 0.45f * barSkipSlide.value).coerceIn(0f, 1f)
        Row(
            modifier = Modifier.fillMaxSize(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .onGloballyPositioned { if (recordRestingBounds) stageGeo.playBarArtRect = it.boundsInWindow() }
                    .graphicsLayer {
                        translationX = barTrackOffsetPx * 0.6f
                        alpha = barTrackAlpha
                    },
            ) {
                SonivaArtwork(
                    url = song?.thumb,
                    modifier = Modifier.fillMaxSize(),
                    cornerRadius = if (isGr || isSolid) 10.dp else 20.dp,
                    circle = !isGr && !isSolid && !isEv,
                    fetchSizePx = 180,
                    placeholderIcon = Ic.NOTE,
                    extractSeed = hasSong,
                    onSeedExtracted = { seed -> if (hasSong) DesktopMaterialThemeState.adaptiveSeed = seed },
                )
            }

            Column(
                modifier = Modifier
                    .weight(1f)
                    .graphicsLayer {
                        translationX = barTrackOffsetPx
                        alpha = barTrackAlpha
                    },
                verticalArrangement = Arrangement.Center,
            ) {
                if (song != null) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .onGloballyPositioned { if (recordRestingBounds) stageGeo.playBarTitleRect = it.boundsInWindow() },
                    ) {
                        SonivaDraggableMarqueeText(
                            text = song.title,
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.Medium,
                            color = cs.onSurface,
                            marqueeActive = interactive,
                            onClick = if (interactive) onExpand else null,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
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
                        modifier = Modifier
                            .fillMaxWidth()
                            .onGloballyPositioned { if (recordRestingBounds) stageGeo.playBarArtistRect = it.boundsInWindow() },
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
                SonivaIconBtn(
                    iconPath = Ic.PREV,
                    size = 30.dp,
                    iconSize = 15.5.dp,
                    contentColor = ctrlTint,
                    modifier = Modifier.onGloballyPositioned { if (recordRestingBounds) stageGeo.playBarPrevRect = it.boundsInWindow() },
                ) {
                    if (interactive && hasSong) Player.previous()
                }
                SonivaIconBtn(
                    iconPath = if (playerUi.isPlaying) Ic.PAUSE else Ic.PLAY,
                    size = 36.dp,
                    iconSize = if (isSolid) 21.dp else 18.dp,
                    containerColor = playBtnBg,
                    contentColor = playBtnFg,
                    cornerRadius = if (isGr) 11.dp else 18.dp,
                    modifier = Modifier.onGloballyPositioned { if (recordRestingBounds) stageGeo.playBarPlayRect = it.boundsInWindow() },
                ) { if (interactive && hasSong) Player.toggle() }
                SonivaIconBtn(
                    iconPath = Ic.NEXT,
                    size = 30.dp,
                    iconSize = 15.5.dp,
                    contentColor = ctrlTint,
                    modifier = Modifier.onGloballyPositioned { if (recordRestingBounds) stageGeo.playBarNextRect = it.boundsInWindow() },
                ) {
                    if (interactive && hasSong) Player.next()
                }
            }
        }
    }
}

/**
 * Balanced Volume Slider Pill + Floating Mechanical Odometer Percentage Chip ABOVE the bar:
 *  - Clean symmetric width (`146.dp` desktop / `118.dp` compact) without right-heavy inline `%` space.
 *  - Hovering, focusing, dragging, wheel-scrolling, or muting smoothly pops a stadium chip ABOVE the bar
 *    whose `0..100%` digits roll on the exact same cylindrical drum odometer as BPM!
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
    val tw = LocalAppThemeWeights.current
    val (dockFill, dockBorder, dockCorner) = rememberDockSurfaceStyle(darkBackdropOverride)
    val pillShape = RoundedCornerShape(dockCorner)

    val effVol = if (muted) 0f else volume.coerceIn(0f, 1f)
    val animVol by animateFloatAsState(effVol, M3.spatialFast(), label = "volAnim")

    val pillInteraction = remember { MutableInteractionSource() }
    val hovered by pillInteraction.collectIsHoveredAsState()
    var dragging by remember { mutableStateOf(false) }
    var revealToken by remember { mutableStateOf(0) }
    var transientReveal by remember { mutableStateOf(false) }
    var initialSeenVol by remember { mutableStateOf(effVol) }

    LaunchedEffect(effVol) {
        if (abs(effVol - initialSeenVol) > 0.004f) {
            initialSeenVol = effVol
            revealToken++
        }
    }
    LaunchedEffect(revealToken) {
        if (revealToken == 0) return@LaunchedEffect
        transientReveal = true
        delay(1250L)
        transientReveal = false
    }

    val showChip = hovered || dragging || transientReveal
    val chipAlpha by animateFloatAsState(if (showChip) 1f else 0f, M3.effectsFast(), label = "volChipA")
    val chipScale by animateFloatAsState(if (showChip) 1f else 0.85f, M3.spatialFast(), label = "volChipSc")
    val chipSlideY by animateDpAsState(if (showChip) (-42).dp else (-28).dp, M3.spatialFast(), label = "volChipY")

    val isEv = tw.everything > 0.5f
    val isGr = tw.graphite > 0.5f
    val isSolid = tw.solid > 0.5f
    val activeCol = if (isEv) Color(Scheme.NOTHING_RED) else cs.primary
    val trackCol = cs.onSurface.copy(alpha = 0.17f)
    val pctFloat = (effVol * 100f).coerceIn(0f, 100f)
    val isZeroOrMuted = muted || pctFloat < 0.5f

    Box(
        modifier = Modifier
            .width(if (compact) 118.dp else 146.dp)
            .height(58.dp),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .shadow(8.dp, pillShape, ambientColor = Color.Black.copy(alpha = 0.22f), spotColor = Color.Black.copy(alpha = 0.24f))
                .clip(pillShape)
                .sonivaFrostedSurface(dockFill, dockCorner)
                .then(
                    if (dockBorder != Color.Transparent) Modifier.border(1.dp, dockBorder, pillShape)
                    else Modifier,
                )
                .hoverable(pillInteraction)
                .onPointerEvent(PointerEventType.Scroll) { ev ->
                    val dy = ev.changes.firstOrNull()?.scrollDelta?.y ?: 0f
                    if (abs(dy) > 0.01f) {
                        val base = if (muted) 0f else volume
                        val next = (base - dy * 0.05f).coerceIn(0f, 1f)
                        revealToken++
                        onVolumeChange(next)
                    }
                }
                .padding(start = 8.dp, end = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SonivaIconBtn(
                iconPath = if (isZeroOrMuted) IC_VOLUME_MUTE else IC_VOLUME_UP,
                size = 34.dp,
                iconSize = 18.dp,
                contentColor = if (isZeroOrMuted) cs.error else if (showChip) cs.onSurface else cs.onSurfaceVariant,
                onClick = {
                    revealToken++
                    onToggleMute()
                },
            )

            Canvas(
                modifier = Modifier
                    .weight(1f)
                    .height(30.dp)
                    .pointerHoverIcon(PointerIcon.Hand)
                    .pointerInput(Unit) {
                        detectTapGestures(
                            onPress = { off ->
                                dragging = true
                                onVolumeChange((off.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f))
                                tryAwaitRelease()
                                dragging = false
                            },
                        )
                    }
                    .pointerInput(Unit) {
                        detectHorizontalDragGestures(
                            onDragStart = { off ->
                                dragging = true
                                onVolumeChange((off.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f))
                            },
                            onHorizontalDrag = { change, _ ->
                                change.consume()
                                onVolumeChange((change.position.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f))
                            },
                            onDragEnd = { dragging = false },
                            onDragCancel = { dragging = false },
                        )
                    },
            ) {
                val cy = size.height * 0.5f
                val h = when {
                    isSolid -> if (showChip) 6.5.dp.toPx() else 5.dp.toPx()
                    isEv -> 2.5.dp.toPx()
                    else -> 5.dp.toPx()
                }
                val w = size.width.coerceAtLeast(1f)
                val fillW = w * animVol.coerceIn(0f, 1f)
                drawRoundRect(trackCol, Offset(0f, cy - h * 0.5f), Size(w, h), CornerRadius(h, h))
                if (fillW > 1f) {
                    val barCol = if (isEv) cs.onSurface else activeCol
                    drawRoundRect(barCol, Offset(0f, cy - h * 0.5f), Size(fillW.coerceAtLeast(h), h), CornerRadius(h, h))
                }
                when {
                    isEv -> {
                        val r = if (dragging) 6.5.dp.toPx() else 5.dp.toPx()
                        val tx = fillW.coerceIn(r, (w - r).coerceAtLeast(r))
                        drawCircle(Color(Scheme.NOTHING_RED), radius = r, center = Offset(tx, cy))
                    }
                    isSolid -> {
                        val r = if (dragging) 7.5.dp.toPx() else if (showChip) 6.5.dp.toPx() else 0f
                        if (r > 0.5f) {
                            val tx = fillW.coerceIn(r, (w - r).coerceAtLeast(r))
                            drawCircle(Color.Black.copy(alpha = 0.25f), radius = r + 1.2f, center = Offset(tx, cy + 1f))
                            drawCircle(Color.White, radius = r, center = Offset(tx, cy))
                        }
                    }
                    else -> {
                        val thW = if (dragging) 2.6.dp.toPx() else 3.5.dp.toPx()
                        val thH = if (showChip) 18.dp.toPx() else 15.dp.toPx()
                        val tx = fillW.coerceIn(thW * 0.5f, (w - thW * 0.5f).coerceAtLeast(thW * 0.5f))
                        drawRoundRect(activeCol, Offset(tx - thW * 0.5f, cy - thH * 0.5f), Size(thW, thH), CornerRadius(thW, thW))
                    }
                }
            }
        }

        // Floating Stadium Chip ABOVE Volume Bar with Mechanical Odometer Counter!
        if (chipAlpha > 0.01f) {
            val floatShape = RoundedCornerShape(if (isGr) 11.dp else 99.dp)
            var rollDim by remember { mutableStateOf(0f) }
            val rollScale = DesktopOdometerMath.chipRollScale(rollDim)
            Row(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .offset(y = chipSlideY)
                    .graphicsLayer {
                        alpha = chipAlpha
                        scaleX = chipScale * rollScale
                        scaleY = chipScale * rollScale
                    }
                    .height(31.dp)
                    .shadow(6.dp, floatShape, ambientColor = Color.Black.copy(alpha = 0.24f))
                    .clip(floatShape)
                    .sonivaFrostedSurface(cs.surfaceContainerHighest, if (isGr) 11.dp else 99.dp)
                    .then(if (isEv) Modifier.border(1.dp, cs.outline, floatShape) else Modifier)
                    .padding(horizontal = 11.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                SonivaIcon(
                    pathData = if (isZeroOrMuted) IC_VOLUME_MUTE else IC_VOLUME_UP,
                    modifier = Modifier.size(13.5.dp),
                    tint = if (isZeroOrMuted) cs.error else activeCol,
                )
                DesktopOdometerText(
                    targetValue = pctFloat.roundToInt().toFloat(),
                    suffix = "%",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    color = if (isZeroOrMuted) cs.error else cs.onSurface,
                    onRollProgress = { rollDim = it },
                )
            }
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
    val tw = LocalAppThemeWeights.current
    val (dockFill, dockBorder, dockCorner) = rememberDockSurfaceStyle(darkBackdropOverride)
    val btnShape = RoundedCornerShape(dockCorner)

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

    val selFill = when {
        tw.everything > 0.5f -> cs.inverseSurface
        tw.graphite > 0.5f || tw.solid > 0.5f -> lerp(cs.surfaceContainerHighest, cs.primary, 0.25f)
        else -> cs.secondaryContainer
    }
    val selFg = when {
        tw.everything > 0.5f -> cs.inverseOnSurface
        tw.graphite > 0.5f || tw.solid > 0.5f -> cs.primary
        else -> cs.onSecondaryContainer
    }
    val fg by animateColorAsState(
        targetValue = if (selected) selFg else if (hovered) cs.onSurface else cs.onSurfaceVariant,
        animationSpec = tween(160),
        label = "setFg",
    )
    val innerShape = RoundedCornerShape(if (tw.graphite > 0.5f) 14.dp else 22.dp)

    Box(
        modifier = Modifier
            .size(58.dp)
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .shadow(10.dp, btnShape, ambientColor = Color.Black.copy(alpha = 0.24f), spotColor = Color.Black.copy(alpha = 0.28f))
            .clip(btnShape)
            .sonivaFrostedSurface(dockFill, dockCorner)
            .then(if (dockBorder != Color.Transparent) Modifier.border(1.dp, dockBorder, btnShape) else Modifier)
            .hoverable(interaction)
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(44.dp)
                .graphicsLayer { alpha = pillAlpha; scaleX = 0.85f + 0.15f * pillAlpha; scaleY = 0.85f + 0.15f * pillAlpha }
                .clip(innerShape)
                .background(selFill),
        )
        if (hovered && !selected) {
            Box(modifier = Modifier.size(44.dp).clip(innerShape).background(cs.onSurface.copy(alpha = 0.08f)))
        }
        SonivaIcon(
            pathData = Ic.SETTINGS,
            modifier = Modifier.size(22.dp).graphicsLayer { rotationZ = gearRot },
            tint = fg,
        )
    }
}

/**
 * Multi-Theme Switch (`Widgets.kt:1058-1126` port):
 *  - `Material`: 52x32dp, 2dp border when off, thumb grows 16->24dp with `Ic.CHECK`.
 *  - `Solid`: Apple iOS toggle (51x31dp, zero border, 27dp pure white shadowed circular thumb that stretches horizontally on press!).
 *  - `Graphite`: 50x29dp neutral precision toggle with 23dp clean thumb.
 *  - `Everything`: 52x30dp Nothing OS hardware toggle with `inverseSurface` fill & Signal Red `#D71921` live dot when ON!
 */
@Composable
fun M3Switch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val tw = LocalAppThemeWeights.current
    val dark = DesktopMaterialThemeState.isDark()
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()

    val isSolid = tw.solid > 0.5f
    val isGr = tw.graphite > 0.5f
    val isEv = tw.everything > 0.5f

    val targetW = when { isSolid -> 51.dp; isGr -> 50.dp; else -> 52.dp }
    val targetH = when { isSolid -> 31.dp; isGr -> 29.dp; isEv -> 30.dp; else -> 32.dp }

    val targetTrackBg = when {
        isEv -> if (checked) cs.inverseSurface else cs.surfaceContainerHigh
        isSolid -> if (checked) cs.primary else (if (dark) Color(0xFF39393D) else Color(0xFFE5E5EA))
        isGr -> if (checked) cs.primary else (if (dark) Color(0xFF242428) else Color(0xFFDEDEE2))
        else -> if (checked) cs.primary else cs.surfaceContainerHighest
    }
    val targetThumbBg = when {
        isEv -> if (checked) cs.inverseOnSurface else cs.onSurfaceVariant
        isSolid -> Color.White
        isGr -> if (checked) cs.onPrimary else (if (dark) Color(0xFFA0A0A6) else Color.White)
        else -> if (checked) cs.onPrimary else cs.outline
    }
    val trackBg by animateColorAsState(targetTrackBg, tween(180), label = "swTr")
    val thumbBg by animateColorAsState(targetThumbBg, tween(180), label = "swTh")
    val trackBorder by animateColorAsState(
        targetValue = when {
            isSolid -> Color.Transparent
            isEv -> cs.outline
            isGr -> if (checked) cs.primary else cs.outlineVariant
            else -> if (checked) cs.primary else cs.outline
        },
        animationSpec = tween(180),
        label = "swBd",
    )

    val baseThumbD = when {
        isSolid -> 27.dp
        isGr -> 23.dp
        isEv -> 22.dp
        else -> if (pressed) 26.dp else if (checked) 24.dp else 16.dp
    }
    val thumbW by animateDpAsState(if (isSolid && pressed) 30.dp else baseThumbD, M3.spatialFast(), label = "swTW")
    val thumbH by animateDpAsState(baseThumbD, M3.spatialFast(), label = "swTH")
    val travel = (targetW - baseThumbD) * 0.5f - (if (isSolid) 2.dp else 4.dp)
    val thumbOffset by animateDpAsState(if (checked) travel else -travel, M3.spatialFast(), label = "swOff")
    val checkAlpha by animateFloatAsState(if (checked && !isSolid && !isGr && !isEv) 1f else 0f, tween(150), label = "swCk")

    Box(
        modifier = modifier
            .size(width = targetW, height = targetH)
            .clip(CircleShape)
            .background(trackBg)
            .then(
                when {
                    isSolid || isGr -> Modifier // Graphite & Solid switches have clean borderless tracks
                    isEv -> Modifier.border(1.dp, trackBorder, CircleShape)
                    else -> Modifier.border(2.dp, trackBorder, CircleShape)
                },
            )
            .hoverable(interaction)
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(interactionSource = interaction, indication = null) { onCheckedChange(!checked) },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .offset(x = thumbOffset)
                .size(width = thumbW, height = thumbH)
                .then(if (isSolid) Modifier.shadow(3.dp, CircleShape) else Modifier)
                .clip(CircleShape)
                .background(thumbBg),
            contentAlignment = Alignment.Center,
        ) {
            if (isEv && checked) {
                Box(modifier = Modifier.size(6.dp).clip(CircleShape).background(Color(Scheme.NOTHING_RED)))
            } else if (checkAlpha > 0.05f) {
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
 * Multi-Theme Segmented Control (`Widgets2.kt:23-220` port):
 *  - `Material`: Expressive connected segments with morphing inner corners (21dp <-> 8dp <-> 4dp) + `Ic.CHECK`.
 *  - `Solid`: Apple iOS segmented rail (`11.dp` radius, subtle vertical hairline separators, shadowed sliding thumb!).
 *  - `Graphite`: Precision bordered rail (`11.5.dp` radius, zero separators, primary-tinted sliding thumb!).
 *  - `Everything`: Nothing OS stadium hardware rail + `inverseSurface` sliding thumb + `GeistMono` typography!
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
    val tw = LocalAppThemeWeights.current
    val dark = DesktopMaterialThemeState.isDark()
    if (options.isEmpty()) return

    if (tw.nonMaterial > 0.5f) {
        val isSolid = tw.solid >= tw.graphite && tw.solid >= tw.everything
        val isEv = tw.everything > 0.5f
        val isGr = !isSolid && !isEv

        val railCorner = when {
            isEv -> 21.dp
            isGr -> 11.5.dp
            else -> 11.dp
        }
        val thumbCorner = when {
            isEv -> 18.dp
            isGr -> 9.dp
            else -> 8.5.dp
        }
        val railBg = when {
            isEv -> cs.surfaceContainerLow
            isGr -> if (dark) Color(0xFF1A1A1D) else Color(0xFFE8E8EC)
            else -> if (dark) Color(0xFF1F1F24) else Color(0xFFE5E5EB)
        }
        val thumbBg = when {
            isEv -> cs.inverseSurface
            isGr -> if (dark) lerp(Color(0xFF2B2B30), cs.primary, 0.22f) else Color.White
            else -> if (dark) Color(0xFF636366) else Color.White
        }
        val railShape = RoundedCornerShape(railCorner)
        val thumbShape = RoundedCornerShape(thumbCorner)
        val inset = 3.dp

        BoxWithConstraints(
            modifier = modifier
                .fillMaxWidth()
                .height(42.dp)
                .clip(railShape)
                .background(railBg)
                .then(
                    when {
                        isEv -> Modifier.border(1.dp, cs.outline, railShape)
                        else -> Modifier // Graphite & Solid rails have zero outer outline
                    },
                )
                .padding(inset),
        ) {
            val segW = maxWidth / options.size.coerceAtLeast(1)
            val safeIdx = selectedIndex.coerceIn(0, options.lastIndex)
            val thumbX by animateDpAsState(segW * safeIdx, M3.spatialDefault(), label = "segThumbX")

            // Solid iOS vertical hairline separators between unselected segments
            if (isSolid && options.size > 1) {
                val sepCol = cs.onSurface.copy(alpha = if (dark) 0.14f else 0.12f)
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val sw = size.width / options.size
                    for (i in 1 until options.size) {
                        if (i != safeIdx && i != safeIdx + 1) {
                            val x = sw * i
                            drawLine(sepCol, Offset(x, size.height * 0.24f), Offset(x, size.height * 0.76f), strokeWidth = 1f)
                        }
                    }
                }
            }

            // Smoothly sliding thumb indicator
            Box(
                modifier = Modifier
                    .offset(x = thumbX)
                    .width(segW)
                    .fillMaxHeight()
                    .then(if (isSolid) Modifier.shadow(3.dp, thumbShape) else Modifier)
                    .clip(thumbShape)
                    .background(thumbBg),
            )

            Row(modifier = Modifier.fillMaxSize()) {
                options.forEachIndexed { idx, label ->
                    val selected = idx == safeIdx
                    val interaction = remember { MutableInteractionSource() }
                    val hovered by interaction.collectIsHoveredAsState()
                    val pressed by interaction.collectIsPressedAsState()
                    val scale by animateFloatAsState(if (pressed) 0.96f else 1f, M3.spatialFast(), label = "segSc")
                    val fg by animateColorAsState(
                        targetValue = when {
                            selected && isEv -> cs.inverseOnSurface
                            selected && isGr -> cs.onSurface
                            selected -> cs.onSurface
                            hovered -> cs.onSurface
                            else -> cs.onSurfaceVariant
                        },
                        animationSpec = tween(150),
                        label = "segFg",
                    )

                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .graphicsLayer { scaleX = scale; scaleY = scale }
                            .clip(thumbShape)
                            .hoverable(interaction)
                            .pointerHoverIcon(PointerIcon.Hand)
                            .clickable(interactionSource = interaction, indication = null) { onSelect(idx) }
                            .padding(horizontal = 6.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val ic = icons?.getOrNull(idx)
                        if (ic != null) {
                            SonivaIcon(
                                ic,
                                modifier = Modifier.size(15.dp),
                                tint = if (selected && isGr) cs.primary else fg,
                            )
                            Spacer(Modifier.width(5.dp))
                        }
                        Text(
                            text = label,
                            fontSize = if (options.size >= 4) 12.sp else 13.sp,
                            fontFamily = if (isEv) SonivaFonts.mono else SonivaFonts.sans,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                            color = fg,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
        return
    }

    // Material 3 Expressive Morphing Connected Segments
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

            val startRad by animateDpAsState(if (pressed) 6.dp else if (selected || isFirst) 21.dp else 8.dp, M3.spatialFast(), label = "cgL")
            val endRad by animateDpAsState(if (pressed) 6.dp else if (selected || isLast) 21.dp else 8.dp, M3.spatialFast(), label = "cgR")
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
    val tw = LocalAppThemeWeights.current
    val shape = RoundedCornerShape(if (tw.graphite > 0.5f) 12.dp else 20.dp)
    Row(
        modifier = Modifier
            .clip(shape)
            .background(cs.surfaceContainerHigh)
            .then(if (tw.everything > 0.5f) Modifier.border(1.dp, cs.outlineVariant, shape) else Modifier)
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
            cornerRadius = if (tw.graphite > 0.5f) 9.dp else 16.dp,
        ) { if (value > range.first) onValueChange((value - 1).coerceIn(range)) }
        Text(
            text = "$value$suffix",
            style = MaterialTheme.typography.titleSmall.copy(fontFamily = SonivaFonts.mono, fontWeight = FontWeight.Bold),
            color = cs.onSurface,
            modifier = Modifier.padding(horizontal = 10.dp),
        )
        SonivaIconBtn(
            iconPath = Ic.ADD,
            size = 32.dp,
            iconSize = 16.dp,
            containerColor = cs.secondaryContainer,
            contentColor = cs.onSecondaryContainer.copy(alpha = if (value < range.last) 1f else 0.35f),
            cornerRadius = if (tw.graphite > 0.5f) 9.dp else 16.dp,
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
    borderColor: Color = Color.Transparent,
    borderWidth: Dp = 0.dp,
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
    val shape = RoundedCornerShape(animatedCorner)
    Box(
        modifier = modifier
            .size(size)
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .clip(shape)
            .background(effBg)
            .then(if (borderWidth > 0.dp && borderColor != Color.Transparent) Modifier.border(borderWidth, borderColor, shape) else Modifier)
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
    val tw = LocalAppThemeWeights.current
    val isEv = tw.everything > 0.5f
    val isGr = tw.graphite > 0.5f
    val isSolid = tw.solid > 0.5f

    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = when { pressed -> 0.96f; hovered -> 1.02f; else -> 1f },
        animationSpec = M3.spatialFast(),
        label = "btnScale",
    )
    val baseBg = when {
        primary && isEv -> cs.inverseSurface
        primary -> cs.primary
        tonal -> cs.secondaryContainer
        else -> cs.surfaceContainerHigh
    }
    val fg = when {
        primary && isEv -> cs.inverseOnSurface
        primary -> cs.onPrimary
        tonal -> cs.onSecondaryContainer
        else -> cs.onSurface
    }
    val bg by animateColorAsState(
        targetValue = if (hovered) baseBg.copy(alpha = 0.88f) else baseBg,
        animationSpec = tween(140),
        label = "btnBg",
    )
    val corner = when {
        isGr -> 11.dp
        isSolid -> 12.dp
        else -> 99.dp
    }
    val shape = RoundedCornerShape(corner)
    Row(
        modifier = modifier
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .clip(shape)
            .background(bg)
            .then(
                if (!primary && !isGr && (!tonal || isEv)) {
                    Modifier.border(1.dp, cs.outlineVariant.copy(alpha = 0.7f), shape)
                } else Modifier,
            )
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

/** PC-calibrated waveform & spectrum bar density helper matching Mobile's ~3.3dp visual pitch across wide PC windows. */
object DesktopWaveformDensityMath {
    const val MOBILE_REF_WIDTH_DP = 336f
    const val TARGET_BAR_PITCH_DP = 3.35f
    const val MIN_WAVE_BINS = 56
    const val MAX_WAVE_BINS = 280

    fun targetWaveformBins(spanPx: Float, densityScale: Float): Int {
        val dpSpan = (spanPx / densityScale.coerceAtLeast(0.5f)).coerceAtLeast(64f)
        return (dpSpan / TARGET_BAR_PITCH_DP).roundToInt().coerceIn(MIN_WAVE_BINS, MAX_WAVE_BINS)
    }

    fun targetSpectrumBars(canvasWidthPx: Float, densityScale: Float, baseDensity: Int): Int {
        val refPx = (MOBILE_REF_WIDTH_DP * densityScale.coerceAtLeast(0.5f)).coerceAtLeast(120f)
        return app.soniva.SpectrumParams.effectiveBarCount(canvasWidthPx, refPx, baseDensity)
    }
}

/**
 * 1:1 Desktop port of Mobile `SeekWaveformRenderer` (`app/src/main/java/app/soniva/ui/Widgets.kt:603-716`):
 *  - Physically separates upper waveform bars (`cy - gap - bh .. cy - gap`) and lower mirror bars
 *    (`cy + gap .. cy + gap + bh`) with Mobile's exact center gap, baseline bias (`0.80 / 0.20 / 0.59`),
 *    softer lower reflection alpha (`0.42..0.56`), smooth anti-aliased playhead blend, and Everything
 *    dot-matrix LED columns with Signal Red `#D71921` peaks.
 */
object DesktopSeekWaveformRenderer {
    data class BarSplit(
        val cy: Float,
        val gapPx: Float,
        val upperTop: Float,
        val upperBottom: Float,
        val lowerTop: Float,
        val lowerBottom: Float,
    )

    fun targetBaselineFrac(pos: Int): Float = when (pos) {
        WaveformPos.UPPER -> 0.80f
        WaveformPos.LOWER -> 0.20f
        else -> 0.59f
    }

    fun gapPx(unitPx: Float, matW: Float, solidW: Float, leanW: Float, evW: Float): Float =
        (2.1f * matW + 1.5f * solidW + 0.85f * leanW + 2.2f * evW) * unitPx

    /** Pure-Kotlin geometry helper (unit-tested on JVM) verifying upper & lower bars stay strictly separated. */
    fun computeBarSplit(
        top: Float,
        bottom: Float,
        waveformPos: Int,
        amp: Float,
        unitPx: Float,
        matW: Float = 1f,
        solidW: Float = 0f,
        leanW: Float = 0f,
        evW: Float = 0f,
    ): BarSplit {
        val cy = top + (bottom - top) * targetBaselineFrac(waveformPos)
        val gap = gapPx(unitPx, matW, solidW, leanW, evW)
        val upAvail = (cy - top - gap - 0.8f * unitPx).coerceAtLeast(1.5f * unitPx)
        val downAvail = (bottom - cy - gap - 0.8f * unitPx).coerceAtLeast(1.5f * unitPx)
        val minBarH = 1.6f * unitPx
        val a = amp.coerceIn(0.06f, 1f)
        val upH = if (waveformPos == WaveformPos.LOWER) 0f else maxOf(minBarH, upAvail * a).coerceAtMost(upAvail)
        val dnH = if (waveformPos == WaveformPos.UPPER) 0f else maxOf(minBarH, downAvail * a).coerceAtMost(downAvail)
        return BarSplit(
            cy = cy,
            gapPx = gap,
            upperTop = cy - gap - upH,
            upperBottom = cy - gap,
            lowerTop = cy + gap,
            lowerBottom = cy + gap + dnH,
        )
    }

    fun draw(
        scope: DrawScope,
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
        evW: Float,
        activeColor: Color,
        inactiveColor: Color,
        unitPx: Float,
        dragFrac: Float = 0f,
        maxBarsOverride: Int = 0,
    ) {
        if (vis <= 0.01f || peaks.isEmpty()) return
        val w = right - left
        if (w <= 4f) return

        val pitch = (5.2f * matW + 3.9f * solidW + 2.7f * leanW + 7.4f * evW) * unitPx
        val capBars = if (maxBarsOverride > 0) maxBarsOverride else if (evW > 0.5f) 76 else 184
        val count = (w / pitch.coerceAtLeast(1.5f)).roundToInt().coerceIn(18, capBars)
        val step = w / count
        val fillRatio = 0.62f * matW + 0.64f * solidW + 0.58f * leanW + 0.64f * evW
        val barW = (step * fillRatio).coerceAtLeast(1.0f * unitPx)
        val cornerR = barW * (0.50f * matW + 0.42f * solidW + 0.50f * evW)
        val gap = gapPx(unitPx, matW, solidW, leanW, evW)

        val upAvail = (cy - top - gap - 0.8f * unitPx).coerceAtLeast(1.5f * unitPx)
        val downAvail = (bottom - cy - gap - 0.8f * unitPx).coerceAtLeast(1.5f * unitPx)
        val minBarH = 1.6f * unitPx

        val playedBase = lerp(activeColor, Color.White, (0.52f * solidW + 0.82f * leanW).coerceIn(0f, 1f))
        val unplayedAlpha = (0.24f * matW + 0.26f * solidW + 0.40f * leanW + 0.26f * evW).coerceIn(0.15f, 0.50f)
        val unplayedBase = lerp(
            inactiveColor.copy(alpha = unplayedAlpha),
            Color.White.copy(alpha = unplayedAlpha),
            (solidW + leanW).coerceIn(0f, 1f),
        )
        val bufferedBase = lerp(unplayedBase, playedBase, 0.28f)
        val lowerAlphaScale = 1f + ((0.56f * matW + 0.50f * solidW + 0.42f * leanW + 0.52f * evW) - 1f) * bothWeight.coerceIn(0f, 1f)
        val redCol = Color(Scheme.NOTHING_RED)

        val pLen = peaks.size
        val dotMode = evW > 0.5f
        val dotR = (step * 0.32f).coerceAtLeast(1.35f * unitPx)
        val dotPitchY = (dotR * 2.35f).coerceAtLeast(2.9f * unitPx)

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
                else -> lerp(if (f <= buffered) bufferedBase else unplayedBase, playedBase, playedMix)
            }
            val baseA = (colBase.alpha * vis).coerceIn(0f, 1f)
            val bxL = left + i * step + (step - barW) * 0.5f
            val bxC = bxL + barW * 0.5f

            if (upWeight > 0.01f) {
                val bh = (maxOf(minBarH, upAvail * amp * dragBoost) * upWeight * vis).coerceAtMost(upAvail)
                if (bh > 0.5f) {
                    val aUp = (baseA * upWeight).coerceIn(0f, 1f)
                    if (dotMode) {
                        val dots = (bh / dotPitchY).toInt().coerceAtLeast(1)
                        for (d in 0 until dots) {
                            val isRedPeak = playedMix >= 0.5f && d == dots - 1 && amp > 0.76f
                            scope.drawCircle(
                                color = (if (isRedPeak) redCol else colBase).copy(alpha = aUp),
                                radius = dotR,
                                center = Offset(bxC, cy - gap - dotR - d * dotPitchY),
                            )
                        }
                    } else {
                        val barCol = colBase.copy(alpha = aUp)
                        if (cornerR > 0.4f) {
                            scope.drawRoundRect(
                                color = barCol,
                                topLeft = Offset(bxL, cy - gap - bh),
                                size = Size(barW, bh),
                                cornerRadius = CornerRadius(cornerR, cornerR),
                            )
                        } else {
                            scope.drawRect(barCol, Offset(bxL, cy - gap - bh), Size(barW, bh))
                        }
                    }
                }
            }
            if (downWeight > 0.01f) {
                val bh = (maxOf(minBarH, downAvail * amp * dragBoost) * downWeight * vis).coerceAtMost(downAvail)
                if (bh > 0.5f) {
                    val aDn = (baseA * downWeight * lowerAlphaScale).coerceIn(0f, 1f)
                    if (dotMode) {
                        val dots = (bh / dotPitchY).toInt().coerceAtLeast(1)
                        val dnCol = colBase.copy(alpha = aDn)
                        for (d in 0 until dots) {
                            scope.drawCircle(
                                color = dnCol,
                                radius = dotR,
                                center = Offset(bxC, cy + gap + dotR + d * dotPitchY),
                            )
                        }
                    } else {
                        val dnCol = colBase.copy(alpha = aDn)
                        if (cornerR > 0.4f) {
                            scope.drawRoundRect(
                                color = dnCol,
                                topLeft = Offset(bxL, cy + gap),
                                size = Size(barW, bh),
                                cornerRadius = CornerRadius(cornerR, cornerR),
                            )
                        } else {
                            scope.drawRect(dnCol, Offset(bxL, cy + gap), Size(barW, bh))
                        }
                    }
                }
            }
        }
    }
}

/**
 * Zero-Recomposition Multi-Theme Seekbar + Mobile-Separated Loudness Waveform (`WavySeek` / `SeekWaveformRenderer` port):
 *  - Reads live `positionMsProvider()` AND wave `phaseState.value` strictly inside the GPU `Canvas` draw phase
 *    -> ZERO recompositions/second during playback or 144 Hz wave animation!
 */
@Composable
fun SonivaWavySeekBar(
    positionMs: Long = 0L,
    durationMs: Long,
    bufferedFraction: Float,
    isPlaying: Boolean,
    onSeekMs: (Long) -> Unit,
    onScrubStateChange: ((Long?) -> Unit)? = null,
    positionMsProvider: (() -> Long)? = null,
    bufferedProvider: (() -> Float)? = null,
    waveform: FloatArray? = null,
    showWaveform: Boolean = DesktopMaterialThemeState.seekWaveform,
    waveformPos: Int = DesktopMaterialThemeState.seekWaveformPos,
    ctrlTheme: Int = DesktopMaterialThemeState.playerCtrlTheme,
    morphProgress: Float = 1f,
    interactive: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val mp = morphProgress.coerceIn(0f, 1f)
    val cs = MaterialTheme.colorScheme
    var dragging by remember { mutableStateOf(false) }
    var dragFrac by remember { mutableStateOf(0f) }
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()

    val isSolid = PlayerTheme.isSolidCtrl(ctrlTheme)
    val isLean = PlayerTheme.isLeanCtrl(ctrlTheme)
    val isEv = PlayerTheme.isEverythingCtrl(ctrlTheme)
    val isMaterial = !isSolid && !isLean && !isEv

    val hasWaveBars = showWaveform && waveform != null && waveform.isNotEmpty()
    val wantSineWave = isMaterial && isPlaying && !dragging && !hasWaveBars

    // Draw-phase wave phase state (ZERO composition-phase recompositions at 144+ Hz!)
    val phaseState = remember { mutableStateOf(0f) }
    LaunchedEffect(wantSineWave) {
        if (!wantSineWave) return@LaunchedEffect
        var lastNs = System.nanoTime()
        while (true) {
            withFrameNanos { nowNs ->
                val dt = ((nowNs - lastNs) / 1_000_000_000f).coerceIn(0f, 0.1f)
                lastNs = nowNs
                phaseState.value = (phaseState.value + dt * (2.0 * PI / 2.4).toFloat()) % (2.0 * PI).toFloat()
            }
        }
    }

    val waveAmp by animateFloatAsState(
        targetValue = if (wantSineWave) 3.0f else 0f,
        animationSpec = M3.spatialSlow(),
        label = "amp",
    )
    val solidBarDp by animateFloatAsState(
        targetValue = if (dragging) 8.5f else if (hovered) 7.0f else 5.5f,
        animationSpec = M3.spatialFast(),
        label = "solidBarH",
    )
    val thumbH by animateFloatAsState(
        targetValue = if (dragging) 28f else if (hovered) 26f else 22f,
        animationSpec = M3.spatialFast(),
        label = "thumbH",
    )
    val thumbW by animateFloatAsState(if (dragging) 2.2f else 4.0f, M3.spatialFast(), label = "thumbW")
    val waveUpW by animateFloatAsState(if (waveformPos != WaveformPos.LOWER) 1f else 0f, M3.spatialDefault(), label = "skWaveUp")
    val waveDownW by animateFloatAsState(if (waveformPos != WaveformPos.UPPER) 1f else 0f, M3.spatialDefault(), label = "skWaveDn")
    val waveBothW by animateFloatAsState(if (waveformPos == WaveformPos.BOTH) 1f else 0f, M3.spatialDefault(), label = "skWaveBoth")
    val baselineFrac by animateFloatAsState(
        targetValue = if (hasWaveBars) DesktopSeekWaveformRenderer.targetBaselineFrac(waveformPos) else 0.5f,
        animationSpec = M3.spatialDefault(),
        label = "skBaseFrac",
    )

    val activeCol = when {
        isEv -> cs.onSurface
        isSolid -> cs.onSurface
        isLean -> cs.onSurface
        else -> cs.primary
    }
    val trackCol = cs.onSurface.copy(alpha = if (isSolid) 0.22f else 0.17f)
    val bufCol = activeCol.copy(alpha = if (isLean) 0.28f else 0.36f)
    val redCol = Color(Scheme.NOTHING_RED)

    Canvas(
        modifier = modifier
            .height(lerp(3.dp, if (hasWaveBars) 48.dp else 38.dp, mp))
            .then(
                if (interactive) {
                    Modifier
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
                        }
                } else Modifier,
            ),
    ) {
        val pad = 8.dp.toPx() * mp
        val left = pad
        val right = (size.width - pad).coerceAtLeast(left + 1f)
        val span = right - left
        val curPosMs = positionMsProvider?.invoke() ?: positionMs
        val curBuf = (bufferedProvider?.invoke() ?: bufferedFraction).coerceIn(0f, 1f)
        val rawFrac = if (dragging) dragFrac else if (durationMs > 0L) (curPosMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f
        val cy = size.height * baselineFrac
        val thumbX = left + span * rawFrac

        if (hasWaveBars && waveform != null && mp > 0.08f) {
            // Exact Mobile SeekWaveformRenderer: separated upper & lower bars + thin center baseline track!
            val baseTrackH = (if (isLean) 1.2f else 1.8f).dp.toPx()
            drawRoundRect(trackCol.copy(alpha = trackCol.alpha * 0.85f), Offset(left, cy - baseTrackH * 0.5f), Size(span, baseTrackH), CornerRadius(baseTrackH, baseTrackH))
            val fillW = (thumbX - left).coerceAtLeast(0f)
            if (fillW > 1f) {
                drawRoundRect(activeCol.copy(alpha = 0.85f), Offset(left, cy - baseTrackH * 0.5f), Size(fillW, baseTrackH), CornerRadius(baseTrackH, baseTrackH))
            }
            DesktopSeekWaveformRenderer.draw(
                scope = this,
                left = left,
                right = right,
                top = 2.dp.toPx(),
                bottom = (size.height - 2.dp.toPx()).coerceAtLeast(6.dp.toPx()),
                cy = cy,
                progress = rawFrac,
                buffered = curBuf,
                peaks = waveform,
                upWeight = waveUpW,
                downWeight = waveDownW,
                bothWeight = waveBothW,
                vis = mp,
                matW = if (isMaterial) 1f else 0f,
                solidW = if (isSolid) 1f else 0f,
                leanW = if (isLean) 1f else 0f,
                evW = if (isEv) 1f else 0f,
                activeColor = activeCol,
                inactiveColor = cs.onSurface,
                unitPx = density,
                dragFrac = if (dragging) 1f else 0f,
            )
        } else {
            when {
                isSolid -> {
                    val h = solidBarDp.dp.toPx()
                    drawRoundRect(trackCol, Offset(left, cy - h * 0.5f), Size(span, h), CornerRadius(h, h))
                    val bufW = span * curBuf
                    if (bufW > 2f) {
                        drawRoundRect(bufCol, Offset(left, cy - h * 0.5f), Size(bufW.coerceAtLeast(h), h), CornerRadius(h, h))
                    }
                    val fillW = (thumbX - left).coerceAtLeast(0f)
                    if (fillW > 1f) {
                        drawRoundRect(activeCol.copy(alpha = if (dragging) 1f else 0.90f), Offset(left, cy - h * 0.5f), Size(fillW.coerceAtLeast(h), h), CornerRadius(h, h))
                    }
                }
                isLean -> {
                    val h = 1.5.dp.toPx()
                    drawLine(trackCol, Offset(left, cy), Offset(right, cy), strokeWidth = h, cap = StrokeCap.Butt)
                    val bufX = left + span * curBuf
                    if (bufX > thumbX + 1f) {
                        drawLine(bufCol, Offset(thumbX, cy), Offset(bufX, cy), strokeWidth = h, cap = StrokeCap.Butt)
                    }
                    if (thumbX > left + 1f) {
                        drawLine(activeCol, Offset(left, cy), Offset(thumbX, cy), strokeWidth = h, cap = StrokeCap.Butt)
                    }
                }
                isEv -> {
                    val h = 2.2.dp.toPx()
                    drawRoundRect(trackCol, Offset(left, cy - h * 0.5f), Size(span, h), CornerRadius(h, h))
                    val bufW = span * curBuf
                    if (bufW > 2f) {
                        drawRoundRect(bufCol, Offset(left, cy - h * 0.5f), Size(bufW, h), CornerRadius(h, h))
                    }
                    val fillW = (thumbX - left).coerceAtLeast(0f)
                    if (fillW > 1f) {
                        drawRoundRect(activeCol, Offset(left, cy - h * 0.5f), Size(fillW, h), CornerRadius(h, h))
                    }
                }
                else -> {
                    val trackH = lerp(2.4.dp, 4.dp, mp).toPx()
                    val thumbGap = 6.dp.toPx() * mp
                    val rightStart = (thumbX + thumbGap).coerceAtLeast(left)
                    if (right > rightStart + 2f) {
                        drawRoundRect(trackCol, Offset(rightStart, cy - trackH * 0.5f), Size(right - rightStart, trackH), CornerRadius(trackH, trackH))
                    }
                    val bufEnd = left + span * curBuf
                    if (bufEnd > rightStart + 2f) {
                        drawRoundRect(bufCol, Offset(rightStart, cy - trackH * 0.5f), Size((bufEnd - rightStart).coerceAtMost(right - rightStart), trackH), CornerRadius(trackH, trackH))
                    }
                    val activeEnd = (thumbX - thumbGap).coerceAtMost(right)
                    val effWaveAmp = waveAmp * mp
                    if (effWaveAmp > 0.12f && activeEnd > left + 8f) {
                        val ph = phaseState.value
                        val wavelength = 36.dp.toPx()
                        val k = (2.0 * PI / wavelength).toFloat()
                        val p = Path()
                        var x = left
                        p.moveTo(x, cy)
                        while (x <= activeEnd) {
                            val edge = min((x - left) / 14f, (activeEnd - x) / 12f).coerceIn(0f, 1f)
                            val y = cy + sin((x - left) * k - ph) * effWaveAmp.dp.toPx() * edge
                            p.lineTo(x, y)
                            x += 2.2f
                        }
                        drawPath(p, color = activeCol, style = Stroke(width = trackH * 0.92f, cap = StrokeCap.Round, join = StrokeJoin.Round))
                    } else if (activeEnd > left + 1f) {
                        drawRoundRect(activeCol, Offset(left, cy - trackH * 0.5f), Size((activeEnd - left).coerceAtLeast(trackH), trackH), CornerRadius(trackH, trackH))
                    }
                    if (mp > 0.25f && right - thumbX > 10.dp.toPx()) {
                        drawCircle(color = activeCol.copy(alpha = mp), radius = 2.dp.toPx() * mp, center = Offset(right - 2.dp.toPx(), cy))
                    }
                }
            }
        }

        // Theme-specific Playhead Thumb (grows smoothly with morphProgress `0 -> 1`)
        if (mp > 0.08f) {
            when {
                isSolid -> {
                    if (dragging || hovered) {
                        val r = (if (dragging) 7.5.dp.toPx() else 5.5.dp.toPx()) * mp
                        drawCircle(activeCol.copy(alpha = 0.28f * mp), radius = r * 1.65f, center = Offset(thumbX, cy))
                        drawCircle(activeCol, radius = r, center = Offset(thumbX, cy))
                    }
                }
                isLean -> {
                    val w = (if (dragging) 2.2.dp.toPx() else 1.5.dp.toPx()) * mp
                    val h = (if (dragging) 23.dp.toPx() else 18.dp.toPx()) * mp
                    drawRect(activeCol, Offset(thumbX - w * 0.5f, cy - h * 0.5f), Size(w, h))
                }
                isEv -> {
                    val r = (if (dragging) 7.5.dp.toPx() else if (hovered) 6.5.dp.toPx() else 5.5.dp.toPx()) * mp
                    if (dragging || hovered) {
                        drawCircle(redCol.copy(alpha = 0.26f * mp), radius = r * 1.75f, center = Offset(thumbX, cy))
                    }
                    drawCircle(redCol, radius = r, center = Offset(thumbX, cy))
                }
                else -> {
                    val tw = (thumbW.dp.toPx() * mp).coerceAtLeast(1.5f)
                    val th = (thumbH.dp.toPx() * mp).coerceAtLeast(2.5f)
                    drawRoundRect(
                        color = activeCol,
                        topLeft = Offset(thumbX - tw * 0.5f, cy - th * 0.5f),
                        size = Size(tw, th),
                        cornerRadius = CornerRadius(tw, tw),
                    )
                }
            }
        }
    }
}

/**
 * Pure-Kotlin cylindrical drum odometer math ported from Mobile `BpmCounterMath` (`PlayerView.kt:274-628`):
 *  - Every digit column rotates independently on a 3D vertical drum (`drumScaleY = 1 - 0.22 * u^2`, `sin(u * PI/2)`).
 *  - Propagates carries across `9 -> 0` boundaries (`59 -> 60`, `99 -> 100`, `159 -> 160`) with C0 continuity in both
 *    upward and downward rolling directions, plus smooth `.1` decimal column reveal for BPM popup inspection!
 */
object DesktopOdometerMath {
    data class ColumnSample(
        val lowerChar: Char,
        val upperChar: Char,
        val fraction: Float,
        val widthFrac: Float = 1f,
        val alpha: Float = 1f,
    )

    fun smoothstep(t: Float): Float {
        val x = t.coerceIn(0f, 1f)
        return x * x * (3f - 2f * x)
    }

    fun drumScaleY(u: Float): Float = (1f - 0.22f * u * u).coerceIn(0.45f, 1f)

    fun drumOffsetY(u: Float, radiusPx: Float): Float =
        (sin(u.coerceIn(-1f, 1f) * (PI * 0.5)).toFloat()) * radiusPx

    fun drumGlyphAlpha(u: Float): Float = (1f - smoothstep(abs(u).coerceIn(0f, 1f))).coerceIn(0f, 1f)

    fun chipRollScale(rollDimP: Float): Float = 1f - 0.065f * rollDimP.coerceIn(0f, 1f)

    /**
     * Samples continuous cylindrical drum columns for [displayValue].
     * When [tenthsReveal] > 0, smoothly reveals a `.d` tenths column (`0f` = integer only, `1f` = full `.d`).
     */
    fun sampleColumns(displayValue: Float, tenthsReveal: Float = 0f): List<ColumnSample> {
        val safeVal = displayValue.coerceAtLeast(0f)
        val decP = smoothstep(tenthsReveal.coerceIn(0f, 1f))

        if (decP <= 0.002f) {
            return sampleIntegerUnits(safeVal, minDigits = 1)
        }

        // Full tenths mode or morphing between integer chip & tenths popup
        val scaledTenths = safeVal * 10f
        val baseTenths = floor(scaledTenths.toDouble()).toLong().coerceAtLeast(0L)
        val remTenths = (scaledTenths - baseTenths.toFloat()).coerceIn(0f, 0.9999f)

        // Integer part rolls ONLY when tenths digit crosses 9 -> 0 (carry into ones place!)
        val intCols = sampleIntegerFromScaled(baseTenths = baseTenths, rem = remTenths)
        val tLow = ('0'.code + (baseTenths % 10L).toInt()).toChar()
        val tHigh = ('0'.code + ((baseTenths + 1L) % 10L).toInt()).toChar()

        val out = ArrayList<ColumnSample>(intCols.size + 2)
        out.addAll(intCols)
        out.add(ColumnSample('.', '.', fraction = 0f, widthFrac = decP, alpha = decP))
        out.add(ColumnSample(tLow, tHigh, fraction = remTenths, widthFrac = decP, alpha = decP))
        return out
    }

    private fun sampleIntegerUnits(v: Float, minDigits: Int): List<ColumnSample> {
        val base = floor(v.toDouble()).toLong().coerceAtLeast(0L)
        val rem = (v - base.toFloat()).coerceIn(0f, 0.9999f)
        val upper = base + 1L
        val maxDigits = maxOf(minDigits, upper.toString().length)
        val pow10 = LongArray(maxDigits + 1).also { arr ->
            arr[0] = 1L
            for (i in 1..maxDigits) arr[i] = arr[i - 1] * 10L
        }

        val cols = ArrayList<ColumnSample>(maxDigits)
        for (k in (maxDigits - 1) downTo 0) {
            val div = pow10[k]
            val lowVal = base / div
            val highVal = upper / div
            if (lowVal == 0L && highVal == 0L && k >= minDigits) continue
            if (lowVal == 0L && highVal > 0L && k >= minDigits) {
                // Leading digit emerging (e.g. 99 -> 100) or collapsing (100 -> 99)
                if (rem <= 0.001f) continue
                val s = smoothstep(rem)
                val upCh = ('0'.code + (highVal % 10L).toInt()).toChar()
                cols.add(ColumnSample(' ', upCh, fraction = rem, widthFrac = s, alpha = s))
            } else {
                val lowCh = ('0'.code + (lowVal % 10L).toInt()).toChar()
                val highCh = ('0'.code + (highVal % 10L).toInt()).toChar()
                val frac = if (lowVal != highVal) rem else 0f
                cols.add(ColumnSample(lowCh, highCh, fraction = frac, widthFrac = 1f, alpha = 1f))
            }
        }
        if (cols.isEmpty()) cols.add(ColumnSample('0', '0', 0f))
        return cols
    }

    private fun sampleIntegerFromScaled(baseTenths: Long, rem: Float): List<ColumnSample> {
        val baseInt = baseTenths / 10L
        val upperInt = (baseTenths + 1L) / 10L
        if (baseInt == upperInt) {
            val str = baseInt.toString()
            return str.map { ch -> ColumnSample(ch, ch, fraction = 0f) }
        }
        // Carry propagated from tenths 9 -> 0 into integer digits!
        return sampleIntegerUnits(baseInt.toFloat() + rem, minDigits = 1)
    }
}

/**
 * Mechanical Cylindrical Drum Odometer Counter used by both BPM (`RollingBpmPill`, BPM Popup Hero)
 * and the Floating Volume Percentage Chip above the dock volume bar!
 */
@Composable
fun DesktopOdometerText(
    targetValue: Float,
    tenthsReveal: Float = 0f,
    suffix: String = "",
    fontSize: TextUnit = 12.sp,
    fontWeight: FontWeight = FontWeight.SemiBold,
    color: Color = MaterialTheme.colorScheme.onSurface,
    suffixColor: Color = color,
    onRollProgress: ((Float) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val animVal = remember { Animatable(targetValue) }

    LaunchedEffect(targetValue) {
        val delta = abs(targetValue - animVal.value)
        when {
            delta < 0.001f -> animVal.snapTo(targetValue)
            delta > 45f -> {
                // Cap huge jumps (e.g. initial load 0 -> 158) to last 14 units so roll stays crisp & readable
                val lead = if (targetValue > animVal.value) targetValue - 12f else targetValue + 12f
                animVal.snapTo(lead)
                animVal.animateTo(targetValue, spring(dampingRatio = 0.96f, stiffness = 150f))
            }
            delta <= 2.2f -> animVal.animateTo(targetValue, spring(dampingRatio = 1f, stiffness = 320f))
            else -> animVal.animateTo(targetValue, spring(dampingRatio = 0.95f, stiffness = 165f))
        }
    }

    val isRolling = abs(targetValue - animVal.value) > 0.045f
    val rollDimP by animateFloatAsState(
        targetValue = if (isRolling) 1f else 0f,
        animationSpec = if (isRolling) tween(90) else tween(220),
        label = "odoDimP",
    )
    LaunchedEffect(rollDimP) { onRollProgress?.invoke(rollDimP) }

    val baseStyle = remember(fontSize, fontWeight) {
        TextStyle(
            fontFamily = SonivaFonts.mono,
            fontSize = fontSize,
            fontWeight = fontWeight,
        )
    }
    val digitMeasure = remember(baseStyle) { measurer.measure("8", style = baseStyle, maxLines = 1, softWrap = false) }
    val dotMeasure = remember(baseStyle) { measurer.measure(".", style = baseStyle, maxLines = 1, softWrap = false) }
    val suffixMeasure = remember(suffix, baseStyle) {
        if (suffix.isEmpty()) null else measurer.measure(suffix, style = baseStyle, maxLines = 1, softWrap = false)
    }
    val glyphCache = remember(baseStyle) {
        HashMap<Char, androidx.compose.ui.text.TextLayoutResult>(14).apply {
            for (c in '0'..'9') put(c, measurer.measure(c.toString(), style = baseStyle, maxLines = 1, softWrap = false))
            put('.', dotMeasure)
        }
    }

    val digitW = digitMeasure.size.width.toFloat().coerceAtLeast(4f)
    val dotW = dotMeasure.size.width.toFloat().coerceAtLeast(2f)
    val glyphH = digitMeasure.size.height.toFloat().coerceAtLeast(8f)
    val suffixW = suffixMeasure?.size?.width?.toFloat() ?: 0f

    val cols = DesktopOdometerMath.sampleColumns(animVal.value, tenthsReveal)
    val colsWidthPx = cols.sumOf { col ->
        val w = if (col.lowerChar == '.' && col.upperChar == '.') dotW else digitW
        (w * col.widthFrac).toDouble()
    }.toFloat()
    val totalWidthDp = with(density) { (colsWidthPx + suffixW + 1f).toDp() }
    val boxHeightDp = with(density) { (glyphH * 1.24f).toDp() }
    val textDimFactor = 1f - 0.16f * rollDimP

    Canvas(
        modifier = modifier
            .size(width = totalWidthDp, height = boxHeightDp)
            .graphicsLayer { clip = true },
    ) {
        val cy = size.height * 0.5f
        val drumRadius = glyphH * 0.72f
        var cursorX = 0f

        for (col in cols) {
            val slotBaseW = if (col.lowerChar == '.' && col.upperChar == '.') dotW else digitW
            val slotW = slotBaseW * col.widthFrac
            if (slotW <= 0.25f || col.alpha <= 0.004f) {
                cursorX += slotW
                continue
            }
            val f = col.fraction.coerceIn(0f, 1f)
            if (f <= 0.001f || col.lowerChar == col.upperChar) {
                val lay = glyphCache[col.lowerChar]
                if (lay != null) {
                    val gx = cursorX + (slotW - lay.size.width) * 0.5f
                    val gy = cy - lay.size.height * 0.5f
                    drawText(
                        textLayoutResult = lay,
                        color = color.copy(alpha = (color.alpha * col.alpha * textDimFactor).coerceIn(0f, 1f)),
                        topLeft = Offset(gx, gy),
                    )
                }
            } else {
                // Lower digit rotating UP out of view (u in [-1, 0])
                if (col.lowerChar != ' ') {
                    val uLow = -f
                    val aLow = DesktopOdometerMath.drumGlyphAlpha(uLow) * col.alpha * textDimFactor
                    val layLow = glyphCache[col.lowerChar]
                    if (layLow != null && aLow > 0.005f) {
                        val sy = DesktopOdometerMath.drumScaleY(uLow)
                        val dy = DesktopOdometerMath.drumOffsetY(uLow, drumRadius)
                        val gx = cursorX + (slotW - layLow.size.width) * 0.5f
                        val gy = cy + dy - (layLow.size.height * sy) * 0.5f
                        drawContext.canvas.save()
                        drawContext.canvas.translate(gx, gy)
                        drawContext.canvas.scale(1f, sy)
                        drawText(
                            textLayoutResult = layLow,
                            color = color.copy(alpha = (color.alpha * aLow).coerceIn(0f, 1f)),
                            topLeft = Offset.Zero,
                        )
                        drawContext.canvas.restore()
                    }
                }
                // Upper digit rotating UP from bottom into center (u in [0, 1])
                if (col.upperChar != ' ') {
                    val uUp = 1f - f
                    val aUp = DesktopOdometerMath.drumGlyphAlpha(uUp) * col.alpha * textDimFactor
                    val layUp = glyphCache[col.upperChar]
                    if (layUp != null && aUp > 0.005f) {
                        val sy = DesktopOdometerMath.drumScaleY(uUp)
                        val dy = DesktopOdometerMath.drumOffsetY(uUp, drumRadius)
                        val gx = cursorX + (slotW - layUp.size.width) * 0.5f
                        val gy = cy + dy - (layUp.size.height * sy) * 0.5f
                        drawContext.canvas.save()
                        drawContext.canvas.translate(gx, gy)
                        drawContext.canvas.scale(1f, sy)
                        drawText(
                            textLayoutResult = layUp,
                            color = color.copy(alpha = (color.alpha * aUp).coerceIn(0f, 1f)),
                            topLeft = Offset.Zero,
                        )
                        drawContext.canvas.restore()
                    }
                }
            }
            cursorX += slotW
        }

        if (suffixMeasure != null) {
            drawText(
                textLayoutResult = suffixMeasure,
                color = suffixColor,
                topLeft = Offset(cursorX, cy - suffixMeasure.size.height * 0.5f),
            )
        }
    }
}

/** Mobile rolling BPM chip with cylindrical drum odometer, subtle roll scale, & bounds reporting for ChipMorphPopup! */
@Composable
fun RollingBpmPill(
    bpmValue: Float,
    isLocalEstimate: Boolean = false,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
) {
    val cs = MaterialTheme.colorScheme
    val pw = LocalPlayerThemeWeights.current
    val isEv = pw.evCtrl > 0.5f
    val amber = Color(0xFFFFC145)
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    var rollDimP by remember { mutableStateOf(0f) }
    val pressScale by animateFloatAsState(if (pressed) 0.94f else 1f, M3.spatialFast(), label = "bpmChSc")
    val effScale = pressScale * DesktopOdometerMath.chipRollScale(rollDimP)

    Row(
        modifier = modifier
            .graphicsLayer { scaleX = effScale; scaleY = effScale }
            .height(28.dp)
            .clip(CircleShape)
            .sonivaFrostedSurface(if (isEv) cs.surfaceContainer else cs.surfaceContainerHigh.copy(alpha = 0.55f), 99.dp, blurRadius = 14.dp)
            .then(if (isEv) Modifier.border(1.dp, cs.outline, CircleShape) else Modifier)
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
            tint = when {
                isLocalEstimate -> amber
                isEv -> Color(Scheme.NOTHING_RED)
                else -> cs.primary
            },
        )
        DesktopOdometerText(
            targetValue = bpmValue.roundToInt().toFloat(),
            suffix = " BPM",
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            color = if (isLocalEstimate) amber else cs.onSurface,
            suffixColor = if (isLocalEstimate) amber else cs.onSurface.copy(alpha = 0.88f),
            onRollProgress = { rollDimP = it },
        )
    }
}

/** Backwards-compatible int overload for callers passing rounded BPM. */
@Composable
fun RollingBpmPill(
    bpmInt: Int,
    isLocalEstimate: Boolean = false,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
) = RollingBpmPill(bpmValue = bpmInt.toFloat(), isLocalEstimate = isLocalEstimate, modifier = modifier, onClick = onClick)

/**
 * Mobile FORM Version Channel Chip (`Widgets2.kt:379-442` port):
 * Renders `"BETA 1"`, `"ALPHA 2"`, `"RC 1"`, `"DEV 1"` across Material / Solid / Graphite / Everything!
 */
@Composable
fun SonivaVersionChannelChip(
    label: String,
    channel: String,
    emphasized: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val tw = LocalAppThemeWeights.current
    val isEv = tw.everything > 0.5f
    val isGr = tw.graphite > 0.5f
    val ch = channel.lowercase()

    val (bg, fg, borderCol) = when {
        isEv -> if (emphasized || ch == "dev" || ch == "alpha") {
            Triple(Color(Scheme.NOTHING_RED), Color.White, Color.Transparent)
        } else {
            Triple(cs.surfaceContainerHighest, cs.onSurface, cs.outline)
        }
        emphasized -> Triple(cs.primary, cs.onPrimary, Color.Transparent)
        ch == "rc" -> Triple(
            cs.secondaryContainer,
            cs.onSecondaryContainer,
            Color.Transparent,
        )
        ch == "alpha" || ch == "dev" -> Triple(
            cs.tertiaryContainer,
            cs.onTertiaryContainer,
            Color.Transparent,
        )
        else -> Triple(
            if (isGr) lerp(cs.surfaceContainerHighest, cs.primary, 0.24f) else cs.primaryContainer,
            if (isGr) cs.primary else cs.onPrimaryContainer,
            Color.Transparent,
        )
    }
    val shape = RoundedCornerShape(if (isGr) 6.dp else 99.dp)

    Box(
        modifier = modifier
            .clip(shape)
            .background(bg)
            .then(if (borderCol != Color.Transparent) Modifier.border(1.dp, borderCol, shape) else Modifier)
            .padding(horizontal = 7.dp, vertical = 2.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            fontSize = 10.sp,
            lineHeight = 13.sp,
            fontFamily = SonivaFonts.mono,
            fontWeight = FontWeight.Bold,
            color = fg,
            maxLines = 1,
        )
    }
}

/**
 * Mobile `VersionBadgeRow` (`Widgets2.kt:445-485` port):
 * Splits `"FORM 00.01.000-beta.1"` into clean base `"FORM 00.01.000"` + styled `"BETA 1"` channel chip!
 */
@Composable
fun SonivaVersionBadgeRow(
    version: String,
    compact: Boolean = false,
    addVPrefix: Boolean = true,
    emphasizedChip: Boolean = false,
    fontSize: TextUnit = 12.5.sp,
    color: Color = MaterialTheme.colorScheme.onSurface,
    modifier: Modifier = Modifier,
) {
    val split = remember(version, compact, addVPrefix) {
        GitHubUpdater.splitDisplay(version, compact = compact, addVPrefix = addVPrefix)
    }
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = split.base,
            fontSize = fontSize,
            fontFamily = SonivaFonts.mono,
            fontWeight = FontWeight.SemiBold,
            color = color,
            maxLines = 1,
        )
        if (!split.chip.isNullOrBlank()) {
            SonivaVersionChannelChip(
                label = split.chip!!,
                channel = split.channel,
                emphasized = emphasizedChip,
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
 *  - Renders unblurred and razor-sharp above a dim scrim.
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
        targetValue = if (visible) 0.52f else 0f,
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
    val tw = LocalAppThemeWeights.current
    val topCorner = if (tw.graphite > 0.5f) 18.dp else if (tw.everything > 0.5f) 16.dp else M3.XL
    val shape = RoundedCornerShape(topStart = topCorner, topEnd = topCorner)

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
                .clip(shape)
                .background(cs.surfaceContainerHigh)
                .then(if (tw.everything > 0.4f) Modifier.border(1.dp, cs.outlineVariant.copy(alpha = 0.65f), shape) else Modifier)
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
 *  - Sleeps cleanly (`delay`) while paused/stationary or dragging so idle titles use 0% CPU/GPU!
 *  - Allocates `CompositingStrategy.Offscreen` ONLY on this tiny single-line text box when `canScroll == true`!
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
    // Omit color from TextStyle key so color animations NEVER re-measure Skia text layout!
    val style = remember(fontSize, fontWeight, fontFamily) {
        TextStyle(
            fontFamily = fontFamily,
            fontSize = fontSize,
            fontWeight = fontWeight,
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
    // Draw-phase marquee offset & left fade -> ZERO 144Hz composition-phase recompositions!
    val offsetState = remember(text) { mutableStateOf(0f) }
    val leftFadeState = remember(text) { mutableStateOf(0f) }
    val draggingRef = remember(text) { booleanArrayOf(false) }
    val pauseUntilRef = remember(text) { longArrayOf(System.currentTimeMillis() + DesktopTitleScrollMath.START_PAUSE_MS) }
    val leftThresholdPx = with(density) { 2.dp.toPx() }

    val canScroll = boxWidthPx > 4f && textW > boxWidthPx + leftThresholdPx
    val loopSpan = (textW + loopGapPx).coerceAtLeast(1f)

    LaunchedEffect(text, canScroll, marqueeActive) {
        if (!canScroll) {
            offsetState.value = 0f
            leftFadeState.value = 0f
            return@LaunchedEffect
        }
        if (!marqueeActive) return@LaunchedEffect
        var lastNs = System.nanoTime()
        while (true) {
            if (draggingRef[0]) {
                delay(60L)
                lastNs = System.nanoTime()
                continue
            }
            val waitMs = pauseUntilRef[0] - System.currentTimeMillis()
            if (waitMs > 0L && leftFadeState.value <= 0.005f) {
                delay(waitMs.coerceAtMost(200L))
                lastNs = System.nanoTime()
                continue
            }
            withFrameNanos { nowNs ->
                val dt = ((nowNs - lastNs) / 1_000_000_000f).coerceIn(0f, 0.08f)
                lastNs = nowNs
                if (!draggingRef[0] && System.currentTimeMillis() >= pauseUntilRef[0]) {
                    val prev = offsetState.value
                    val next = DesktopTitleScrollMath.wrapOffset(prev + speedPxPerSec * dt, loopSpan)
                    if (prev > loopSpan * 0.8f && next < loopSpan * 0.2f) {
                        offsetState.value = 0f
                        pauseUntilRef[0] = System.currentTimeMillis() + DesktopTitleScrollMath.START_PAUSE_MS
                    } else {
                        offsetState.value = next
                    }
                }
                val wantFade = if (draggingRef[0] || offsetState.value > leftThresholdPx) 1f else 0f
                val curF = leftFadeState.value
                if (abs(wantFade - curF) > 0.004f) {
                    leftFadeState.value = curF + (wantFade - curF) * (1f - exp((-11f * dt).toDouble()).toFloat())
                } else if (curF != wantFade) {
                    leftFadeState.value = wantFade
                }
            }
        }
    }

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
                    Modifier
                        .pointerInput(text, loopSpan) {
                            detectHorizontalDragGestures(
                                onDragStart = {
                                    draggingRef[0] = true
                                    pauseUntilRef[0] = Long.MAX_VALUE
                                    leftFadeState.value = 1f
                                },
                                onHorizontalDrag = { change, dragAmount ->
                                    change.consume()
                                    offsetState.value = DesktopTitleScrollMath.wrapOffset(offsetState.value - dragAmount, loopSpan)
                                },
                                onDragEnd = {
                                    draggingRef[0] = false
                                    pauseUntilRef[0] = System.currentTimeMillis() + DesktopTitleScrollMath.RESUME_DELAY_MS
                                },
                                onDragCancel = {
                                    draggingRef[0] = false
                                    pauseUntilRef[0] = System.currentTimeMillis() + DesktopTitleScrollMath.RESUME_DELAY_MS
                                },
                            )
                        }
                        .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                } else Modifier,
            )
            .drawWithContent {
                val w = size.width
                val h = size.height
                if (w <= 1f || h <= 1f) return@drawWithContent
                val y = ((h - measured.size.height) * 0.5f)
                if (!canScroll) {
                    drawText(measured, color = color, topLeft = Offset(0f, y))
                } else {
                    val off = offsetState.value
                    val lFade = leftFadeState.value
                    val x1 = -off
                    val x2 = x1 + loopSpan
                    drawText(measured, color = color, topLeft = Offset(x1, y))
                    if (x2 < w) {
                        drawText(measured, color = color, topLeft = Offset(x2, y))
                    }
                    val rStop = (1f - (edgeFadePx / w).coerceIn(0.03f, 0.26f))
                    val lStop = ((edgeFadePx / w).coerceIn(0.03f, 0.26f)) * lFade
                    val maskBrush = if (lStop > 0.004f) {
                        Brush.horizontalGradient(
                            0f to Color.Black.copy(alpha = 1f - lFade),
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
 * Zero-FBO Scroll-Aware Vertical Edge Fade (`EdgeFadeFrame` port from `Widgets.kt:1718-1755`):
 *  - Draws lightweight surface gradient strips over top & bottom scroll edges using standard `SrcOver`
 *    with ZERO `CompositingStrategy.Offscreen` full-screen FBO allocation!
 */
fun Modifier.lazyListVerticalFadeMask(
    state: LazyListState,
    topMaskOffset: Dp = 0.dp,
    topFade: Dp = 26.dp,
    bottomFade: Dp = 40.dp,
    persistentBottomFade: Dp = 0.dp,
): Modifier = composed {
    val fadeColor = MaterialTheme.colorScheme.surface
    val canBack by remember(state) { derivedStateOf { state.canScrollBackward } }
    val canFwd by remember(state) { derivedStateOf { state.canScrollForward } }
    val topStrength by animateFloatAsState(if (canBack) 1f else 0f, tween(180), label = "vMaskTop")
    val botStrength by animateFloatAsState(if (canFwd) 1f else 0f, tween(180), label = "vMaskBot")

    this.drawWithContent {
        drawContent()
        val h = size.height
        val w = size.width
        if (h <= 8f || w <= 4f) return@drawWithContent
        val tOff = topMaskOffset.toPx().coerceIn(0f, h * 0.35f)
        val tBand = (topFade.toPx() * topStrength).coerceIn(0f, h * 0.25f)
        if (topStrength > 0.01f && (tOff + tBand) > 1f) {
            val topCol = fadeColor.copy(alpha = topStrength)
            if (tOff > 0.5f) {
                drawRect(color = topCol, topLeft = Offset.Zero, size = Size(w, tOff))
            }
            if (tBand > 0.5f) {
                drawRect(
                    brush = Brush.verticalGradient(
                        colors = listOf(topCol, Color.Transparent),
                        startY = tOff,
                        endY = tOff + tBand,
                    ),
                    topLeft = Offset(0f, tOff),
                    size = Size(w, tBand),
                )
            }
        }
        val bBand = maxOf(bottomFade.toPx() * botStrength, persistentBottomFade.toPx()).coerceIn(0f, h * 0.30f)
        if (bBand > 1f) {
            drawRect(
                brush = Brush.verticalGradient(
                    colors = listOf(Color.Transparent, fadeColor),
                    startY = h - bBand,
                    endY = h,
                ),
                topLeft = Offset(0f, h - bBand),
                size = Size(w, bBand),
            )
        }
    }
}

/**
 * `DstIn` alpha fade mask reserved ONLY for the compact inline Now Playing stage (`Queue` / `Lyrics` / `Related`)
 * which sits over a textured blurred artwork backdrop rather than flat `cs.surface`.
 */
fun Modifier.playerStageVerticalFadeMask(
    state: LazyListState,
    topFade: Dp = 24.dp,
    bottomFade: Dp = 36.dp,
): Modifier = composed {
    val canBack by remember(state) { derivedStateOf { state.canScrollBackward } }
    val canFwd by remember(state) { derivedStateOf { state.canScrollForward } }
    val topStrength by animateFloatAsState(if (canBack) 1f else 0f, tween(180), label = "psMaskTop")
    val botStrength by animateFloatAsState(if (canFwd) 1f else 0f, tween(180), label = "psMaskBot")

    this
        .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
        .drawWithContent {
            drawContent()
            val h = size.height
            if (h <= 8f || (topStrength < 0.02f && botStrength < 0.02f)) return@drawWithContent
            val s1 = ((topFade.toPx() * topStrength) / h).coerceIn(0.001f, 0.35f)
            val s2 = (1f - ((bottomFade.toPx() * botStrength) / h)).coerceIn(0.65f, 0.999f)
            drawRect(
                brush = Brush.verticalGradient(
                    0.00f to Color.Black.copy(alpha = 1f - topStrength),
                    s1 to Color.Black,
                    s2 to Color.Black,
                    1.00f to Color.Black.copy(alpha = 1f - botStrength),
                ),
                blendMode = BlendMode.DstIn,
            )
        }
}

/** Zero-FBO horizontal scroll edge fade for horizontal shelves & Speed Dial! */
fun Modifier.lazyRowHorizontalFadeMask(
    state: LazyListState,
    edgeFade: Dp = 24.dp,
    fadeColorOverride: Color? = null,
): Modifier = composed {
    val fadeColor = fadeColorOverride ?: MaterialTheme.colorScheme.surface
    val canLeft by remember(state) { derivedStateOf { state.canScrollBackward } }
    val canRight by remember(state) { derivedStateOf { state.canScrollForward } }
    val leftS by animateFloatAsState(if (canLeft) 1f else 0f, tween(160), label = "hMaskL")
    val rightS by animateFloatAsState(if (canRight) 1f else 0f, tween(160), label = "hMaskR")

    this.drawWithContent {
        drawContent()
        val w = size.width
        val h = size.height
        if (w <= 12f || h <= 4f) return@drawWithContent
        val lBand = edgeFade.toPx() * leftS
        if (lBand > 1f) {
            drawRect(
                brush = Brush.horizontalGradient(
                    colors = listOf(fadeColor.copy(alpha = leftS), Color.Transparent),
                    startX = 0f,
                    endX = lBand,
                ),
                topLeft = Offset.Zero,
                size = Size(lBand, h),
            )
        }
        val rBand = edgeFade.toPx() * rightS
        if (rBand > 1f) {
            drawRect(
                brush = Brush.horizontalGradient(
                    colors = listOf(Color.Transparent, fadeColor.copy(alpha = rightS)),
                    startX = w - rBand,
                    endX = w,
                ),
                topLeft = Offset(w - rBand, 0f),
                size = Size(rBand, h),
            )
        }
    }
}

/**
 * 4-sided `BlendMode.DstIn` soft edge feather (`Blur.kt:726-751` Solid jacket melt):
 * allocates an offscreen layer ONLY on the single jacket box when `strength > 0.005f`!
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
            val hx = (horizontalSpanFrac * s).coerceIn(0.005f, 0.36f)
            val vy = (verticalSpanFrac * s).coerceIn(0.005f, 0.36f)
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
