package app.soniva.desktop.ui

import androidx.compose.animation.AnimatedContent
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
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.WindowScope
import app.soniva.ui.QrCode
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.sin

/** Modern frameless desktop titlebar (custom window chrome matching Windows 11 / macOS aesthetic). */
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
            .height(42.dp)
            .background(cs.surfaceContainerLowest)
            .padding(start = 16.dp, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        WindowDraggableArea(modifier = Modifier.weight(1f).height(42.dp)) {
            Row(
                modifier = Modifier.fillMaxSize(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                SonivaLogoMark(size = 20.dp)
                Text(
                    text = "Soniva",
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                    color = cs.onSurface,
                )
                Spacer(Modifier.width(4.dp))
                if (ytmSynced) SyncDotChip("YTM", Color(0xFFFF4E45))
                if (scSynced) SyncDotChip("SC", Color(0xFFFF7700))
                if (discordConnected) SyncDotChip("Discord", Color(0xFF5865F2))
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
            ChromeControlBtn("—", isClose = false, onClick = onMinimize)
            ChromeControlBtn(if (isMaximized) "❐" else "□", isClose = false, onClick = onToggleMaximize)
            ChromeControlBtn("✕", isClose = true, onClick = onClose)
        }
    }
}

@Composable
private fun SyncDotChip(label: String, dotColor: Color) {
    val cs = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(99.dp))
            .background(cs.surfaceContainerHigh.copy(alpha = 0.85f))
            .padding(horizontal = 8.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Box(modifier = Modifier.size(6.dp).clip(CircleShape).background(dotColor))
        Text(label, style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant)
    }
}

@Composable
private fun ChromeControlBtn(glyph: String, isClose: Boolean, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val bg by animateColorAsState(
        targetValue = when {
            hovered && isClose -> Color(0xFFD93040)
            hovered -> cs.onSurface.copy(alpha = 0.08f)
            else -> Color.Transparent
        },
        animationSpec = tween(130),
        label = "chromeBg",
    )
    val fg by animateColorAsState(
        targetValue = if (hovered && isClose) Color.White else if (hovered) cs.onSurface else cs.onSurfaceVariant,
        animationSpec = tween(130),
        label = "chromeFg",
    )
    Box(
        modifier = Modifier
            .size(width = 36.dp, height = 28.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(bg)
            .hoverable(interaction)
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(glyph, fontSize = if (isClose) 12.sp else 11.sp, color = fg)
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
        animationSpec = spring(dampingRatio = 0.65f, stiffness = Spring.StiffnessMediumLow),
        label = "icScale",
    )
    val animatedCorner by animateDpAsState(
        targetValue = if (pressed) cornerRadius * 0.68f else cornerRadius,
        animationSpec = spring(stiffness = Spring.StiffnessMedium),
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
        animationSpec = spring(dampingRatio = 0.7f, stiffness = Spring.StiffnessMedium),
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

/** Material 3 Expressive animated seekbar: subtle flowing sine wave while playing + precision drag scrub. */
@Composable
fun SonivaWavySeekBar(
    positionMs: Long,
    durationMs: Long,
    bufferedFraction: Float,
    isPlaying: Boolean,
    onSeekMs: (Long) -> Unit,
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
        animationSpec = infiniteRepeatable(tween(1500, easing = LinearEasing), RepeatMode.Restart),
        label = "phase",
    )
    val waveAmp by animateFloatAsState(
        targetValue = if (isPlaying && !dragging) 2.5f else 0f,
        animationSpec = tween(320, easing = FastOutSlowInEasing),
        label = "amp",
    )
    val thumbH by animateFloatAsState(
        targetValue = if (dragging) 18f else if (hovered) 15f else 12f,
        animationSpec = spring(stiffness = Spring.StiffnessMedium),
        label = "thumbH",
    )

    val frac = if (dragging) dragFrac else if (durationMs > 0L) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f
    val activeCol = cs.primary
    val trackCol = cs.onSurface.copy(alpha = 0.14f)
    val bufCol = cs.primary.copy(alpha = 0.28f)

    Canvas(
        modifier = modifier
            .height(26.dp)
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
        val pad = 8f
        val left = pad
        val right = (size.width - pad).coerceAtLeast(left + 1f)
        val span = right - left
        val cy = size.height * 0.5f
        val thumbX = left + span * frac
        val trackH = 4f

        // Background track
        drawRoundRect(
            color = trackCol,
            topLeft = Offset(left, cy - trackH * 0.5f),
            size = Size(span, trackH),
            cornerRadius = CornerRadius(trackH, trackH),
        )
        // Buffered track
        if (bufferedFraction > 0.01f) {
            drawRoundRect(
                color = bufCol,
                topLeft = Offset(left, cy - trackH * 0.5f),
                size = Size(span * bufferedFraction.coerceIn(0f, 1f), trackH),
                cornerRadius = CornerRadius(trackH, trackH),
            )
        }
        // Active track (flowing M3E wave when playing!)
        if (waveAmp > 0.15f && thumbX > left + 6f) {
            val p = Path()
            var x = left
            p.moveTo(x, cy)
            while (x <= thumbX) {
                val edge = min((x - left) / 14f, (thumbX - x) / 10f).coerceIn(0f, 1f)
                val y = cy + sin((x - left) * 0.18f - phase) * waveAmp * edge
                p.lineTo(x, y)
                x += 2.5f
            }
            drawPath(p, color = activeCol, style = Stroke(width = 3.2f, cap = StrokeCap.Round, join = StrokeJoin.Round))
        } else if (thumbX > left) {
            drawRoundRect(
                color = activeCol,
                topLeft = Offset(left, cy - trackH * 0.5f),
                size = Size((thumbX - left).coerceAtLeast(trackH), trackH),
                cornerRadius = CornerRadius(trackH, trackH),
            )
        }
        // Expressive vertical pill thumb
        val tw = 4.5f
        drawRoundRect(
            color = activeCol,
            topLeft = Offset(thumbX - tw * 0.5f, cy - thumbH * 0.5f),
            size = Size(tw, thumbH),
            cornerRadius = CornerRadius(tw, tw),
        )
    }
}

/** Live rolling BPM pill with vertical odometer transition & optional Camelot Key chip. */
@Composable
fun RollingBpmPill(bpmInt: Int, camelotKey: String) {
    val cs = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(99.dp))
            .background(cs.primaryContainer.copy(alpha = 0.72f))
            .padding(horizontal = 9.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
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
                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                color = cs.onPrimaryContainer,
            )
        }
        if (camelotKey.isNotEmpty()) {
            Text(
                text = camelotKey,
                style = MaterialTheme.typography.labelSmall,
                color = cs.primary,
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
