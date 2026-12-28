package app.soniva.desktop.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.soniva.PlayerTheme
import app.soniva.Prefs
import app.soniva.WaveformPos
import app.soniva.ui.ColorMath
import app.soniva.ui.HomeCategoryBg
import app.soniva.ui.Ic
import app.soniva.ui.Scheme
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sin

/**
 * Exact Desktop port of Mobile `PreviewFocus` (`PlayerThemePreviewView.kt`):
 * Changing any Appearance setting smoothly zooms & pans the dual preview camera onto the affected
 * region with zero Skia full-tree blur stalls!
 */
enum class PreviewFocus {
    FULL,
    ARTWORK,
    CONTROLS,
    SPEED_DIAL,
    SPECTRUM,
}

/** Pure layout math helper for testing horizontal-first dual preview aspect ratio & focus camera framing. */
object DesktopPreviewMath {
    const val DEFAULT_LANDSCAPE_ASPECT = 1.66f
    const val PORTRAIT_ASPECT = 0.54f

    /** True when the dual horizontal windows should stack vertically (tall left pane) vs sit side-by-side (wide banner). */
    fun stackHorizontalsVertically(containerWidthPx: Float, containerHeightPx: Float): Boolean {
        if (containerHeightPx <= 1f) return false
        return (containerWidthPx / containerHeightPx) < 1.55f
    }
}

/**
 * Simultaneous Live Home + Now Playing Mini-Replicas (`設定のプレビューは基本横です`):
 *  - Defaults to **Horizontal / Landscape (`landscapeMode = true`)** so BOTH Home and Now Playing
 *    render as genuine `16:9.6` (`aspect = 1.66f`) horizontal PC windows!
 *  - Clicking `Ic.ROTATE` in the bottom-right smoothly toggles into Portrait (`9:16.7`) mobile layout preview.
 *  - Renders all 4 App Themes (`Material / Solid / Graphite / Everything`) and all 4 Jacket × 4 Control
 *    Player Themes (`NothingArtHalo` plinth, `Solid` full-bleed watercolor melt, `Lean` sharp sleeve & stroke rings,
 *    `Everything` Signal Red `#D71921` LED & playhead, waveform, and live spectrum) at locked 60–144fps!
 */
@Composable
fun AppearanceDualLivePreview(
    playerUi: SonivaPlayerUiState,
    focus: PreviewFocus,
    onResetFocus: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val _rev = DesktopMaterialThemeState.prefsRev
    val cs = MaterialTheme.colorScheme
    val tw = LocalAppThemeWeights.current
    var landscapeMode by remember { mutableStateOf(true) }

    var blurBmp by remember(playerUi.current?.thumb) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(playerUi.current?.thumb) {
        DesktopArtCache.loadBlurredBackdropAsync(playerUi.current?.thumb) { blurBmp = it }
    }

    val homeFocused = focus == PreviewFocus.FULL || focus == PreviewFocus.SPEED_DIAL
    val playerFocused = focus == PreviewFocus.FULL || focus == PreviewFocus.ARTWORK || focus == PreviewFocus.CONTROLS || focus == PreviewFocus.SPECTRUM
    val homeAlpha by animateFloatAsState(if (homeFocused) 1f else 0.24f, M3.effectsDefault(), label = "pvHomeAlpha")
    val playerAlpha by animateFloatAsState(if (playerFocused) 1f else 0.24f, M3.effectsDefault(), label = "pvPlAlpha")
    val homeScale by animateFloatAsState(if (homeFocused) 1f else 0.96f, M3.spatialDefault(), label = "pvHomeSc")
    val playerScale by animateFloatAsState(if (playerFocused) 1f else 0.96f, M3.spatialDefault(), label = "pvPlSc")
    val rotateDeg by animateFloatAsState(if (landscapeMode) 0f else -90f, M3.spatialDefault(), label = "pvRotDeg")

    val outerCorner = tw.cardRadiusDp.dp
    val outerShape = RoundedCornerShape(outerCorner)

    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .clip(outerShape)
            .background(lerp(cs.surfaceContainerLow, cs.surfaceContainer, 0.5f))
            .border(
                width = 1.dp,
                color = cs.outlineVariant.copy(alpha = if (tw.everything > 0.4f || tw.graphite > 0.4f) 0.75f else 0.34f),
                shape = outerShape,
            ),
    ) {
        val stageW = constraints.maxWidth.toFloat().coerceAtLeast(1f)
        val stageH = constraints.maxHeight.toFloat().coerceAtLeast(1f)
        val stackVertically = landscapeMode && DesktopPreviewMath.stackHorizontalsVertically(stageW, stageH)

        // Camera zoom & pan fractions tailored to stacked-horizontal, side-by-side-horizontal, or portrait layout!
        val targetScale = when (focus) {
            PreviewFocus.FULL -> 1.00f
            PreviewFocus.SPEED_DIAL -> if (stackVertically) 1.48f else 1.58f
            PreviewFocus.ARTWORK -> if (landscapeMode) (if (stackVertically) 1.62f else 1.68f) else 1.58f
            PreviewFocus.CONTROLS -> if (landscapeMode) (if (stackVertically) 1.66f else 1.72f) else 1.68f
            PreviewFocus.SPECTRUM -> if (stackVertically) 1.52f else 1.60f
        }
        val targetShiftXFrac = when (focus) {
            PreviewFocus.FULL -> 0f
            PreviewFocus.SPEED_DIAL -> if (stackVertically) 0.04f else 0.24f
            PreviewFocus.ARTWORK -> if (landscapeMode) (if (stackVertically) 0.17f else -0.11f) else -0.22f
            PreviewFocus.CONTROLS -> if (landscapeMode) (if (stackVertically) -0.17f else -0.30f) else -0.22f
            PreviewFocus.SPECTRUM -> if (stackVertically) 0f else -0.24f
        }
        val targetShiftYFrac = when (focus) {
            PreviewFocus.FULL -> 0f
            PreviewFocus.SPEED_DIAL -> if (stackVertically) 0.22f else 0.04f
            PreviewFocus.ARTWORK -> if (stackVertically) -0.22f else (if (landscapeMode) 0f else 0.10f)
            PreviewFocus.CONTROLS -> if (stackVertically) -0.22f else (if (landscapeMode) -0.02f else -0.16f)
            PreviewFocus.SPECTRUM -> if (stackVertically) -0.26f else -0.14f
        }

        val camScale by animateFloatAsState(targetScale, M3.liquid(), label = "pvCamSc")
        val camShiftX by animateFloatAsState(targetShiftXFrac, M3.liquid(), label = "pvCamX")
        val camShiftY by animateFloatAsState(targetShiftYFrac, M3.liquid(), label = "pvCamY")

        // Camera Stage (pure GPU matrix transform — zero offscreen blur FBO stalls!)
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    scaleX = camScale
                    scaleY = camScale
                    translationX = camShiftX * stageW * camScale
                    translationY = camShiftY * stageH * camScale
                }
                .padding(horizontal = 16.dp, vertical = 14.dp),
            contentAlignment = Alignment.Center,
        ) {
            if (stackVertically) {
                // Default Wide Settings Split: TWO HORIZONTAL 16:9.6 PC WINDOWS stacked Top (Home) + Bottom (Player)!
                Column(
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .aspectRatio(DesktopPreviewMath.DEFAULT_LANDSCAPE_ASPECT, matchHeightConstraintsFirst = true)
                            .graphicsLayer { alpha = homeAlpha; scaleX = homeScale; scaleY = homeScale }
                            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {
                                if (focus != PreviewFocus.FULL) onResetFocus()
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        MiniHomeReplicaCard(playerUi = playerUi, landscape = true)
                    }

                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .aspectRatio(DesktopPreviewMath.DEFAULT_LANDSCAPE_ASPECT, matchHeightConstraintsFirst = true)
                            .graphicsLayer { alpha = playerAlpha; scaleX = playerScale; scaleY = playerScale }
                            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {
                                if (focus != PreviewFocus.FULL) onResetFocus()
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        MiniNowPlayingReplicaCard(
                            playerUi = playerUi,
                            blurBmp = blurBmp,
                            landscape = true,
                        )
                    }
                }
            } else {
                // Side-by-Side Horizontal (in top-banner narrow window) OR Side-by-Side Portrait (when toggled via Rotate!)
                val cardAspect = if (landscapeMode) DesktopPreviewMath.DEFAULT_LANDSCAPE_ASPECT else DesktopPreviewMath.PORTRAIT_ASPECT
                Row(
                    modifier = Modifier.fillMaxSize(),
                    horizontalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterHorizontally),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .weight(1f, fill = false)
                            .fillMaxHeight(if (landscapeMode) 0.94f else 0.90f)
                            .aspectRatio(cardAspect, matchHeightConstraintsFirst = !landscapeMode)
                            .graphicsLayer { alpha = homeAlpha; scaleX = homeScale; scaleY = homeScale }
                            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {
                                if (focus != PreviewFocus.FULL) onResetFocus()
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        MiniHomeReplicaCard(playerUi = playerUi, landscape = landscapeMode)
                    }

                    Box(
                        modifier = Modifier
                            .weight(1f, fill = false)
                            .fillMaxHeight(if (landscapeMode) 0.94f else 0.90f)
                            .aspectRatio(cardAspect, matchHeightConstraintsFirst = !landscapeMode)
                            .graphicsLayer { alpha = playerAlpha; scaleX = playerScale; scaleY = playerScale }
                            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {
                                if (focus != PreviewFocus.FULL) onResetFocus()
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        MiniNowPlayingReplicaCard(
                            playerUi = playerUi,
                            blurBmp = blurBmp,
                            landscape = landscapeMode,
                        )
                    }
                }
            }
        }

        // Bottom-Right Controls: Conditional "全体表示" Reset Pill + Orientation Toggle (`横 <-> 縦`)
        Row(
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(10.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AnimatedVisibility(
                visible = focus != PreviewFocus.FULL,
                enter = fadeIn(M3.effectsDefault()) + scaleIn(M3.spatialFast(), initialScale = 0.86f),
                exit = fadeOut(tween(130)) + scaleOut(tween(130), targetScale = 0.88f),
            ) {
                Row(
                    modifier = Modifier
                        .height(32.dp)
                        .shadow(6.dp, CircleShape)
                        .clip(CircleShape)
                        .background(cs.secondaryContainer.copy(alpha = 0.95f))
                        .border(1.dp, cs.outlineVariant.copy(alpha = 0.45f), CircleShape)
                        .pointerHoverIcon(PointerIcon.Hand)
                        .clickable(onClick = onResetFocus)
                        .padding(horizontal = 11.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    SonivaIcon(Ic.FULLSCREEN, modifier = Modifier.size(13.5.dp), tint = cs.onSecondaryContainer)
                    Text("全体表示", style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold), color = cs.onSecondaryContainer)
                }
            }

            val rotInteraction = remember { MutableInteractionSource() }
            val rotHovered by rotInteraction.collectIsHoveredAsState()
            Row(
                modifier = Modifier
                    .height(32.dp)
                    .shadow(6.dp, CircleShape)
                    .clip(CircleShape)
                    .background(if (rotHovered) cs.primaryContainer else cs.surfaceContainerHighest.copy(alpha = 0.94f))
                    .border(1.dp, cs.outlineVariant.copy(alpha = 0.45f), CircleShape)
                    .hoverable(rotInteraction)
                    .pointerHoverIcon(PointerIcon.Hand)
                    .clickable(interactionSource = rotInteraction, indication = null) {
                        landscapeMode = !landscapeMode
                    }
                    .padding(horizontal = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                SonivaIcon(
                    pathData = Ic.ROTATE,
                    modifier = Modifier.size(15.dp).graphicsLayer { rotationZ = rotateDeg },
                    tint = if (rotHovered) cs.onPrimaryContainer else cs.onSurface,
                )
                Text(
                    text = if (landscapeMode) "横" else "縦",
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                    color = if (rotHovered) cs.onPrimaryContainer else cs.onSurface,
                )
            }
        }
    }
}

@Composable
private fun MiniHomeReplicaCard(
    playerUi: SonivaPlayerUiState,
    landscape: Boolean,
) {
    val cs = MaterialTheme.colorScheme
    val tw = LocalAppThemeWeights.current
    val core = DesktopMaterialThemeState.currentCoreScheme()
    val rows = Prefs.speedDialRows.coerceIn(1, 4)
    val catFillArgb = HomeCategoryBg.cardFillColor(Prefs.homeCategoryBg, core)
    val showLabels = DesktopMaterialThemeState.showTabLabels
    val isEv = tw.everything > 0.5f
    val isGr = tw.graphite > 0.5f
    val isSolid = tw.solid > 0.5f

    val winCorner = when {
        isEv -> 12.dp
        isGr -> 13.dp
        isSolid -> 15.dp
        else -> 16.dp
    }
    val winShape = RoundedCornerShape(winCorner)
    val secShape = RoundedCornerShape((tw.cardRadiusDp * 0.36f).dp)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .shadow(8.dp, winShape)
            .clip(winShape)
            .background(cs.surface)
            .border(
                width = 1.dp,
                color = if (isEv) cs.outline else cs.outlineVariant.copy(alpha = if (isGr) 0.85f else 0.45f),
                shape = winShape,
            ),
    ) {
        // Nothing OS Dot-Matrix Canvas in Everything AppTheme!
        if (tw.everything > 0.05f) {
            val dotCol = cs.onSurface.copy(alpha = 0.13f * tw.everything)
            Canvas(modifier = Modifier.fillMaxSize()) {
                val step = 10.dp.toPx()
                var y = step * 0.5f
                while (y < size.height) {
                    var x = step * 0.5f
                    while (x < size.width) {
                        drawCircle(dotCol, 0.7.dp.toPx(), Offset(x, y))
                        x += step
                    }
                    y += step
                }
            }
        }

        Column(
            modifier = Modifier.fillMaxSize().padding(horizontal = 10.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            // 1) Mini Window Titlebar
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    SonivaAppIcon(size = 10.dp)
                    Text(
                        text = if (isEv) "SONIVA" else "Soniva",
                        fontSize = 8.sp,
                        fontFamily = if (isEv) SonivaFonts.mono else SonivaFonts.sans,
                        fontWeight = FontWeight.Bold,
                        color = cs.onSurface,
                    )
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(if (isEv) Color(Scheme.NOTHING_RED).copy(alpha = 0.18f) else cs.primaryContainer)
                            .padding(horizontal = 4.dp, vertical = 1.dp),
                    ) {
                        Text(
                            text = "YTM",
                            fontSize = 5.5.sp,
                            fontFamily = SonivaFonts.mono,
                            fontWeight = FontWeight.Bold,
                            color = if (isEv) Color(Scheme.NOTHING_RED) else cs.onPrimaryContainer,
                        )
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                    repeat(3) { idx ->
                        Box(
                            modifier = Modifier
                                .size(4.5.dp)
                                .clip(CircleShape)
                                .background(if (idx == 2 && isEv) Color(Scheme.NOTHING_RED) else cs.onSurfaceVariant.copy(alpha = 0.35f)),
                        )
                    }
                }
            }

            // 2) Workspace Body: Horizontal PC layout shows Speed Dial + Paged Mix side-by-side or cleanly stacked!
            val cols = if (landscape) 6 else 4
            val targetTileH = when (rows) {
                1 -> if (landscape) 34.dp else 30.dp
                2 -> if (landscape) 20.dp else 20.dp
                3 -> if (landscape) 14.dp else 15.dp
                else -> if (landscape) 10.5.dp else 12.dp
            }
            val animTileH by animateDpAsState(targetTileH, M3.spatialFast(), label = "pvTileH")

            Column(
                modifier = Modifier.weight(1f).fillMaxWidth().padding(vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Text(
                    text = if (Prefs.loggedIn && Prefs.ytName.isNotBlank()) Prefs.ytName else "ホーム",
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    color = cs.onSurface,
                    maxLines = 1,
                )

                val sdMod = if (catFillArgb != 0) {
                    Modifier
                        .fillMaxWidth()
                        .clip(secShape)
                        .background(Color(catFillArgb))
                        .then(if (isEv || isGr) Modifier.border(0.7.dp, cs.outlineVariant, secShape) else Modifier)
                        .padding(5.dp)
                } else Modifier.fillMaxWidth()

                Column(modifier = sdMod, verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "スピードダイヤル",
                            fontSize = 7.sp,
                            fontFamily = if (isEv) SonivaFonts.mono else SonivaFonts.sans,
                            fontWeight = FontWeight.Bold,
                            color = cs.onSurface,
                        )
                        Text(
                            text = "${rows}列",
                            fontSize = 6.sp,
                            fontFamily = SonivaFonts.mono,
                            color = if (isEv) Color(Scheme.NOTHING_RED) else cs.primary,
                        )
                    }

                    val palette = if (isEv) {
                        listOf(cs.surfaceContainerHigh, cs.surfaceContainerHighest, cs.surfaceContainer)
                    } else {
                        listOf(cs.primaryContainer, cs.tertiaryContainer, cs.secondaryContainer, cs.surfaceContainerHighest)
                    }
                    val tileCorner = if (isEv || isGr) 3.dp else 4.5.dp
                    Column(verticalArrangement = Arrangement.spacedBy(2.5.dp)) {
                        for (r in 0 until rows) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(2.5.dp),
                            ) {
                                for (c in 0 until cols) {
                                    val isDice = r == rows - 1 && c == cols - 1
                                    Box(
                                        modifier = Modifier
                                            .weight(1f)
                                            .height(animTileH)
                                            .clip(RoundedCornerShape(tileCorner))
                                            .background(
                                                if (isDice) {
                                                    if (isEv) Color(Scheme.NOTHING_RED).copy(alpha = 0.22f)
                                                    else Color(ColorMath.blend(core.surfaceContainerHighest, core.primaryContainer, 0.5f))
                                                } else palette[(r * 3 + c) % palette.size],
                                            )
                                            .then(
                                                if (isEv) Modifier.border(0.6.dp, cs.outlineVariant, RoundedCornerShape(tileCorner)) else Modifier,
                                            ),
                                    ) {
                                        if (isDice) {
                                            val pip = if (isEv) Color(Scheme.NOTHING_RED) else cs.primary
                                            Canvas(modifier = Modifier.fillMaxSize()) {
                                                val pr = minOf(size.width, size.height) * 0.10f
                                                listOf(0.3f to 0.3f, 0.7f to 0.3f, 0.5f to 0.5f, 0.3f to 0.7f, 0.7f to 0.7f).forEach { (fx, fy) ->
                                                    drawCircle(pip, pr, Offset(size.width * fx, size.height * fy))
                                                }
                                            }
                                        } else if (r == 0 && c == 0 && playerUi.current?.thumb != null) {
                                            SonivaArtwork(url = playerUi.current?.thumb, modifier = Modifier.fillMaxSize(), cornerRadius = tileCorner, fetchSizePx = 96)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // Mini "曲のミックス" row when space allows (1..3 rows in landscape, or always in portrait)
                if (!landscape || rows <= 3) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(top = 1.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        repeat(if (landscape) 2 else 1) { colIdx ->
                            Row(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(4.dp))
                                    .background(if (catFillArgb != 0) Color(catFillArgb) else cs.surfaceContainerLow)
                                    .padding(horizontal = 5.dp, vertical = 3.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(8.dp)
                                        .clip(RoundedCornerShape(2.dp))
                                        .background(if (colIdx == 0) (if (isEv) Color(Scheme.NOTHING_RED) else cs.primary) else cs.secondaryContainer),
                                )
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(3.dp)
                                        .clip(CircleShape)
                                        .background(cs.onSurface.copy(alpha = 0.45f)),
                                )
                            }
                        }
                    }
                }
            }

            // 3) Mini 4-Part Desktop Floating Dock ([Tabs] — [再生バー] — [Volume] — [Settings])
            val dockCorner = if (isGr) 6.dp else 99.dp
            val dockShape = RoundedCornerShape(dockCorner)
            val dockBg = when {
                isEv -> cs.surfaceContainer
                isGr -> cs.surfaceContainerHigh
                isSolid -> cs.surfaceContainerLow.copy(alpha = 0.85f)
                else -> cs.surfaceContainerHigh
            }
            val activePillBg = when {
                isEv -> cs.inverseSurface
                isGr || isSolid -> lerp(cs.surfaceContainerHighest, cs.primary, 0.25f)
                else -> cs.secondaryContainer
            }
            val activePillFg = when {
                isEv -> cs.inverseOnSurface
                isGr || isSolid -> cs.primary
                else -> cs.onSecondaryContainer
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(3.5.dp, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    modifier = Modifier
                        .height(15.dp)
                        .clip(dockShape)
                        .background(dockBg)
                        .then(if (isEv || isGr) Modifier.border(0.6.dp, cs.outlineVariant, dockShape) else Modifier)
                        .padding(horizontal = 3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    Row(
                        modifier = Modifier
                            .clip(dockShape)
                            .background(activePillBg)
                            .padding(horizontal = 3.5.dp, vertical = 1.5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        SonivaIcon(Ic.HOME, modifier = Modifier.size(6.5.dp), tint = activePillFg)
                        if (showLabels) {
                            Text("ホーム", fontSize = 5.sp, fontWeight = FontWeight.Bold, color = activePillFg)
                        }
                    }
                    SonivaIcon(Ic.SEARCH, modifier = Modifier.size(6.5.dp), tint = cs.onSurfaceVariant)
                    SonivaIcon(Ic.LIBRARY_O, modifier = Modifier.size(6.5.dp), tint = cs.onSurfaceVariant)
                }

                Row(
                    modifier = Modifier
                        .weight(1f)
                        .height(15.dp)
                        .clip(dockShape)
                        .background(if (isEv || isGr || isSolid) dockBg else lerp(cs.surfaceContainerHigh, cs.primaryContainer, 0.28f))
                        .then(if (isEv || isGr) Modifier.border(0.6.dp, cs.outlineVariant, dockShape) else Modifier)
                        .padding(horizontal = 3.5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(9.dp)
                            .clip(CircleShape)
                            .background(if (isEv) Color(Scheme.NOTHING_RED) else cs.primary),
                    )
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(3.dp)
                            .clip(CircleShape)
                            .background(cs.onSurface.copy(alpha = 0.42f)),
                    )
                }

                if (landscape) {
                    Row(
                        modifier = Modifier
                            .width(30.dp)
                            .height(15.dp)
                            .clip(dockShape)
                            .background(dockBg)
                            .then(if (isEv || isGr) Modifier.border(0.6.dp, cs.outlineVariant, dockShape) else Modifier)
                            .padding(horizontal = 3.5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Box(modifier = Modifier.weight(1f).height(2.dp).clip(CircleShape).background(if (isEv) Color(Scheme.NOTHING_RED) else cs.primary))
                    }
                }

                Box(
                    modifier = Modifier
                        .size(15.dp)
                        .clip(dockShape)
                        .background(dockBg)
                        .then(if (isEv || isGr) Modifier.border(0.6.dp, cs.outlineVariant, dockShape) else Modifier),
                    contentAlignment = Alignment.Center,
                ) {
                    SonivaIcon(Ic.SETTINGS, modifier = Modifier.size(7.5.dp), tint = cs.onSurfaceVariant)
                }
            }
        }
    }
}

@Composable
private fun MiniNowPlayingReplicaCard(
    playerUi: SonivaPlayerUiState,
    blurBmp: ImageBitmap?,
    landscape: Boolean,
) {
    SonivaPlayerTheme {
        val cs = MaterialTheme.colorScheme
        val artTheme = Prefs.playerArtTheme
        val ctrlTheme = Prefs.playerCtrlTheme
        val isSolidArt = PlayerTheme.isSolidArt(artTheme)
        val isLeanArt = PlayerTheme.isLeanArt(artTheme)
        val isEvArt = PlayerTheme.isEverythingArt(artTheme)
        val isEvCtrl = PlayerTheme.isEverythingCtrl(ctrlTheme)
        val isLeanCtrl = PlayerTheme.isLeanCtrl(ctrlTheme)
        val isEvStage = isEvArt || isEvCtrl

        val solidFeather by animateFloatAsState(if (isSolidArt) 1f else 0f, M3.spatialDefault(), label = "pvSolF")
        val shape = RoundedCornerShape(if (isEvStage) 12.dp else 16.dp)

        Box(
            modifier = Modifier
                .fillMaxSize()
                .shadow(8.dp, shape)
                .clip(shape)
                .background(if (isEvStage) cs.surface else lerp(cs.surface, cs.primaryContainer, 0.26f))
                .border(1.dp, if (isEvStage) cs.outline else cs.outlineVariant.copy(alpha = 0.45f), shape),
        ) {
            if (isEvStage) {
                // Nothing OS Dot-Matrix Field
                val dotCol = cs.onSurface.copy(alpha = 0.14f)
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val step = 10.dp.toPx()
                    var y = step * 0.5f
                    while (y < size.height) {
                        var x = step * 0.5f
                        while (x < size.width) {
                            drawCircle(dotCol, 0.7.dp.toPx(), Offset(x, y))
                            x += step
                        }
                        y += step
                    }
                }
            } else {
                if ((DesktopMaterialThemeState.blurEnabled || isSolidArt) && blurBmp != null) {
                    Image(
                        bitmap = blurBmp,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize().graphicsLayer { alpha = if (isSolidArt) 0.94f else 0.72f },
                    )
                }
                Box(
                    modifier = Modifier.fillMaxSize().background(
                        Brush.verticalGradient(
                            listOf(
                                lerp(cs.surface, cs.primaryContainer, 0.34f).copy(alpha = if (isSolidArt) 0.26f else if (DesktopMaterialThemeState.blurEnabled) 0.46f else 0.94f),
                                lerp(cs.surfaceContainerLowest, cs.primaryContainer, 0.16f).copy(alpha = if (isSolidArt) 0.78f else 0.92f),
                            ),
                        ),
                    ),
                )
            }

            if (Prefs.spectrumEnabled) {
                PlayerBackdropSpectrum(
                    accentColor = if (isEvCtrl) cs.onSurface else cs.primary,
                    isPlaying = true,
                    syntheticPreview = !playerUi.isPlaying,
                    dotMatrixMode = isEvCtrl,
                    modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().fillMaxHeight(0.50f),
                )
            }

            if (landscape) {
                // 50% | 50% Horizontal PC Now Playing Replica
                Row(
                    modifier = Modifier.fillMaxSize().padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Box(
                        modifier = Modifier.weight(0.5f).fillMaxHeight(),
                        contentAlignment = Alignment.Center,
                    ) {
                        MiniJacketPreviewUnit(
                            thumbUrl = playerUi.current?.thumb,
                            isSolidArt = isSolidArt,
                            isLeanArt = isLeanArt,
                            isEvArt = isEvArt,
                            solidFeather = solidFeather,
                        )
                    }
                    Column(
                        modifier = Modifier.weight(0.5f),
                        verticalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        Text(
                            text = playerUi.current?.title ?: "新宝島",
                            fontSize = 10.5.sp,
                            fontFamily = if (isEvCtrl) SonivaFonts.mono else SonivaFonts.sans,
                            fontWeight = if (isLeanCtrl) FontWeight.Medium else FontWeight.Bold,
                            color = cs.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = playerUi.current?.artistText ?: "サカナクション",
                            fontSize = 7.5.sp,
                            color = cs.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        MiniSeekPreviewCanvas(ctrlTheme = ctrlTheme)
                        MiniTransportPreviewRow(ctrlTheme = ctrlTheme)
                    }
                }
            } else {
                // Mobile Portrait Now Playing Replica
                Column(
                    modifier = Modifier.fillMaxSize().padding(10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.SpaceBetween,
                ) {
                    Box(
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                        contentAlignment = Alignment.Center,
                    ) {
                        MiniJacketPreviewUnit(
                            thumbUrl = playerUi.current?.thumb,
                            isSolidArt = isSolidArt,
                            isLeanArt = isLeanArt,
                            isEvArt = isEvArt,
                            solidFeather = solidFeather,
                        )
                    }
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = playerUi.current?.title ?: "新宝島",
                            fontSize = 9.5.sp,
                            fontFamily = if (isEvCtrl) SonivaFonts.mono else SonivaFonts.sans,
                            fontWeight = if (isLeanCtrl) FontWeight.Medium else FontWeight.Bold,
                            color = cs.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        MiniSeekPreviewCanvas(ctrlTheme = ctrlTheme)
                        MiniTransportPreviewRow(ctrlTheme = ctrlTheme)
                    }
                }
            }
        }
    }
}

/** Authentically renders all 4 Jacket styles (`Material`, `Solid`, `Lean`, `Everything NothingArtHalo`) in the preview! */
@Composable
private fun MiniJacketPreviewUnit(
    thumbUrl: String?,
    isSolidArt: Boolean,
    isLeanArt: Boolean,
    isEvArt: Boolean,
    solidFeather: Float,
) {
    val cs = MaterialTheme.colorScheme
    when {
        isEvArt -> {
            // Exact Miniature NothingArtHaloView Plinth (corner brackets + Signal Red live LED + 5-dot telemetry!)
            val plinthShape = RoundedCornerShape(9.dp)
            Box(
                modifier = Modifier
                    .fillMaxHeight(0.92f)
                    .aspectRatio(1f)
                    .clip(plinthShape)
                    .background(cs.surfaceContainer)
                    .border(1.dp, cs.outline, plinthShape)
                    .padding(6.dp),
            ) {
                val bracketCol = cs.outline
                val redCol = Color(Scheme.NOTHING_RED)
                val dotMuted = cs.onSurfaceVariant.copy(alpha = 0.45f)
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val b = 5.dp.toPx()
                    val sw = 1.1.dp.toPx()
                    val w = size.width
                    val h = size.height
                    // 4 Corner Registration L-Brackets
                    drawLine(bracketCol, Offset(0f, b), Offset(0f, 0f), sw)
                    drawLine(bracketCol, Offset(0f, 0f), Offset(b, 0f), sw)
                    drawLine(bracketCol, Offset(w - b, 0f), Offset(w, 0f), sw)
                    drawLine(bracketCol, Offset(w, 0f), Offset(w, b), sw)
                    drawLine(bracketCol, Offset(0f, h - b), Offset(0f, h), sw)
                    drawLine(bracketCol, Offset(0f, h), Offset(b, h), sw)
                    drawLine(bracketCol, Offset(w - b, h), Offset(w, h), sw)
                    drawLine(bracketCol, Offset(w, h - b), Offset(w, h), sw)

                    // Top-left 2 micro-dots + Top-right Signal Red live LED
                    drawCircle(dotMuted, 1.5.dp.toPx(), Offset(4.dp.toPx(), 4.dp.toPx()))
                    drawCircle(dotMuted, 1.5.dp.toPx(), Offset(8.5.dp.toPx(), 4.dp.toPx()))
                    drawCircle(redCol, 2.3.dp.toPx(), Offset(w - 4.5.dp.toPx(), 4.dp.toPx()))

                    // Bottom 5-dot Glyph telemetry bar
                    val cy = h - 3.5.dp.toPx()
                    for (i in 0 until 5) {
                        val dx = w * 0.5f + (i - 2) * 5.dp.toPx()
                        val col = when {
                            i == 2 -> redCol
                            i < 2 -> cs.onSurface
                            else -> dotMuted
                        }
                        drawCircle(col, 1.3.dp.toPx(), Offset(dx, cy))
                    }
                }
                SonivaArtwork(
                    url = thumbUrl,
                    modifier = Modifier
                        .align(Alignment.Center)
                        .fillMaxSize(0.76f)
                        .border(0.8.dp, cs.outlineVariant, RoundedCornerShape(5.dp)),
                    cornerRadius = 5.dp,
                    placeholderIcon = Ic.ALBUM,
                    fetchSizePx = 220,
                )
            }
        }
        isLeanArt -> {
            // Crisp 0dp sharp studio vinyl sleeve + thin 1dp frame
            Box(
                modifier = Modifier
                    .fillMaxHeight(0.84f)
                    .aspectRatio(1f)
                    .border(0.8.dp, Color.White.copy(alpha = 0.24f)),
            ) {
                SonivaArtwork(
                    url = thumbUrl,
                    modifier = Modifier.fillMaxSize(),
                    cornerRadius = 0.dp,
                    placeholderIcon = Ic.ALBUM,
                    fetchSizePx = 220,
                )
            }
        }
        isSolidArt -> {
            // Full-bleed feathered watercolor melt
            SonivaArtwork(
                url = thumbUrl,
                modifier = Modifier
                    .fillMaxHeight(0.96f)
                    .aspectRatio(1f)
                    .fourSidedFeatherMask(strength = solidFeather.coerceAtLeast(0.95f), horizontalSpanFrac = 0.22f, verticalSpanFrac = 0.22f),
                cornerRadius = 0.dp,
                placeholderIcon = Ic.ALBUM,
                fetchSizePx = 220,
            )
        }
        else -> {
            // Material 28dp proportional rounded jacket + soft radial primary bloom
            Box(
                modifier = Modifier.fillMaxHeight(0.88f).aspectRatio(1f),
                contentAlignment = Alignment.Center,
            ) {
                val glow = cs.primary.copy(alpha = 0.24f)
                Canvas(modifier = Modifier.fillMaxSize()) {
                    drawCircle(
                        brush = Brush.radialGradient(listOf(glow, Color.Transparent)),
                        radius = min(size.width, size.height) * 0.62f,
                    )
                }
                SonivaArtwork(
                    url = thumbUrl,
                    modifier = Modifier.fillMaxSize(0.94f),
                    cornerRadius = 13.dp,
                    placeholderIcon = Ic.ALBUM,
                    fetchSizePx = 220,
                )
            }
        }
    }
}

@Composable
private fun MiniSeekPreviewCanvas(ctrlTheme: Int) {
    val cs = MaterialTheme.colorScheme
    val showWave = Prefs.seekWaveform
    val wavePos = Prefs.seekWaveformPos
    val isLean = PlayerTheme.isLeanCtrl(ctrlTheme)
    val isEv = PlayerTheme.isEverythingCtrl(ctrlTheme)
    val isSolid = PlayerTheme.isSolidCtrl(ctrlTheme)
    val activeCol = when {
        isSolid -> Color.White
        isLean || isEv -> cs.onSurface
        else -> cs.primary
    }
    val trackCol = cs.onSurface.copy(alpha = 0.22f)
    val redCol = Color(Scheme.NOTHING_RED)

    Canvas(modifier = Modifier.fillMaxWidth().height(16.dp)) {
        val cy = size.height * 0.5f
        val w = size.width.coerceAtLeast(1f)
        val progX = w * 0.44f
        if (showWave) {
            val n = 20
            val pitch = w / n
            val maxAmp = size.height * 0.44f
            if (isEv) {
                val dotR = 1.1.dp.toPx()
                val stepY = dotR * 2.8f
                for (i in 0 until n) {
                    val bx = (i + 0.5f) * pitch
                    val played = bx <= progX
                    val amp = (0.28f + 0.70f * abs(sin(i * 0.48f))) * maxAmp
                    val dots = (amp / stepY).toInt().coerceAtLeast(1)
                    for (d in 0 until dots) {
                        val c = if (played && d == dots - 1 && dots >= 2) redCol else if (played) activeCol else trackCol
                        val dy = (d + 0.5f) * stepY
                        if (wavePos != WaveformPos.LOWER) drawCircle(c, dotR, Offset(bx, cy - dy))
                        if (wavePos != WaveformPos.UPPER) drawCircle(c, dotR, Offset(bx, cy + dy))
                    }
                }
            } else {
                val bw = if (isLean) 1.1f else (pitch * 0.56f).coerceAtLeast(1.3f)
                for (i in 0 until n) {
                    val bx = (i + 0.5f) * pitch
                    val amp = (0.24f + 0.72f * abs(sin(i * 0.45f))) * maxAmp
                    val topY = if (wavePos == WaveformPos.LOWER) cy else cy - amp
                    val botY = if (wavePos == WaveformPos.UPPER) cy else cy + amp
                    val cr = if (isLean) 0f else bw
                    drawRoundRect(
                        color = if (bx <= progX) activeCol else trackCol,
                        topLeft = Offset(bx - bw * 0.5f, topY),
                        size = Size(bw, (botY - topY).coerceAtLeast(1.5f)),
                        cornerRadius = CornerRadius(cr, cr),
                    )
                }
            }
        } else {
            when {
                isSolid -> {
                    val th = 4.2f
                    drawRoundRect(trackCol, Offset(0f, cy - th * 0.5f), Size(w, th), CornerRadius(th, th))
                    drawRoundRect(activeCol, Offset(0f, cy - th * 0.5f), Size(progX.coerceAtLeast(th), th), CornerRadius(th, th))
                }
                isLean -> {
                    drawLine(trackCol, Offset(0f, cy), Offset(w, cy), strokeWidth = 1.2f, cap = StrokeCap.Butt)
                    drawLine(activeCol, Offset(0f, cy), Offset(progX, cy), strokeWidth = 1.2f, cap = StrokeCap.Butt)
                }
                isEv -> {
                    val th = 2.0f
                    drawRoundRect(trackCol, Offset(0f, cy - th * 0.5f), Size(w, th), CornerRadius(th, th))
                    drawRoundRect(activeCol, Offset(0f, cy - th * 0.5f), Size(progX, th), CornerRadius(th, th))
                }
                else -> {
                    // Material wavy sine preview!
                    val th = 2.4f
                    drawRoundRect(trackCol, Offset(progX + 3f, cy - th * 0.5f), Size((w - progX - 3f).coerceAtLeast(1f), th), CornerRadius(th, th))
                    val p = androidx.compose.ui.graphics.Path()
                    var x = 0f
                    p.moveTo(0f, cy)
                    while (x <= progX - 2f) {
                        val y = cy + sin(x * (2.0 * PI / 18.0)).toFloat() * 1.6f
                        p.lineTo(x, y)
                        x += 1.8f
                    }
                    drawPath(p, color = activeCol, style = Stroke(width = 2.1f, cap = StrokeCap.Round))
                    drawCircle(activeCol, radius = 1.3f, center = Offset(w - 1.5f, cy))
                }
            }
        }
        when {
            isEv -> drawCircle(redCol, radius = 3.6f, center = Offset(progX, cy))
            isLean -> drawRect(activeCol, Offset(progX - 0.7f, 2f), Size(1.4f, size.height - 4f))
            !isSolid -> drawRoundRect(activeCol, Offset(progX - 1.3f, cy - 5.5f), Size(2.6f, 11f), CornerRadius(2f, 2f))
        }
    }
}

@Composable
private fun MiniTransportPreviewRow(ctrlTheme: Int) {
    val cs = MaterialTheme.colorScheme
    val isLean = PlayerTheme.isLeanCtrl(ctrlTheme)
    val isSolid = PlayerTheme.isSolidCtrl(ctrlTheme)
    val isEv = PlayerTheme.isEverythingCtrl(ctrlTheme)
    val redCol = Color(Scheme.NOTHING_RED)

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Prev
        Box(
            modifier = Modifier
                .size(16.dp)
                .clip(CircleShape)
                .then(
                    when {
                        isLean -> Modifier.border(1.dp, cs.onSurface.copy(alpha = 0.7f), CircleShape)
                        isEv -> Modifier.background(cs.inverseSurface)
                        isSolid -> Modifier
                        else -> Modifier.background(cs.secondaryContainer)
                    },
                ),
            contentAlignment = Alignment.Center,
        ) {
            SonivaIcon(
                Ic.PREV,
                modifier = Modifier.size(if (isSolid) 12.dp else 9.dp),
                tint = when {
                    isEv -> cs.inverseOnSurface
                    isSolid -> Color.White
                    isLean -> cs.onSurface
                    else -> cs.onSecondaryContainer
                },
            )
        }

        Spacer(Modifier.width(8.dp))

        // Play / Pause
        Box(
            modifier = Modifier
                .size(22.dp)
                .clip(CircleShape)
                .then(
                    when {
                        isLean -> Modifier.border(1.2.dp, cs.onSurface, CircleShape)
                        isEv -> Modifier.background(redCol)
                        isSolid -> Modifier
                        else -> Modifier.background(cs.primary)
                    },
                ),
            contentAlignment = Alignment.Center,
        ) {
            SonivaIcon(
                Ic.PAUSE,
                modifier = Modifier.size(if (isSolid) 16.dp else 11.dp),
                tint = when {
                    isEv || isSolid -> Color.White
                    isLean -> cs.onSurface
                    else -> cs.onPrimary
                },
            )
        }

        Spacer(Modifier.width(8.dp))

        // Next
        Box(
            modifier = Modifier
                .size(16.dp)
                .clip(CircleShape)
                .then(
                    when {
                        isLean -> Modifier.border(1.dp, cs.onSurface.copy(alpha = 0.7f), CircleShape)
                        isEv -> Modifier.background(cs.inverseSurface)
                        isSolid -> Modifier
                        else -> Modifier.background(cs.secondaryContainer)
                    },
                ),
            contentAlignment = Alignment.Center,
        ) {
            SonivaIcon(
                Ic.NEXT,
                modifier = Modifier.size(if (isSolid) 12.dp else 9.dp),
                tint = when {
                    isEv -> cs.inverseOnSurface
                    isSolid -> Color.White
                    isLean -> cs.onSurface
                    else -> cs.onSecondaryContainer
                },
            )
        }
    }
}
