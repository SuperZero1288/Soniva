package app.soniva.desktop.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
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
import androidx.compose.foundation.layout.offset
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
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.soniva.PlayerTheme
import app.soniva.Prefs
import app.soniva.WaveformPos
import app.soniva.player.WaveformMath
import app.soniva.ui.ColorMath
import app.soniva.ui.HomeCategoryBg
import app.soniva.ui.Ic
import app.soniva.ui.Scheme
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt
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

/** Pure layout math helper for continuous non-overlapping Portrait <-> Landscape dual preview interpolation (unit-tested on JVM). */
object DesktopPreviewMath {
    const val DEFAULT_LANDSCAPE_ASPECT = 1.66f
    const val PORTRAIT_ASPECT = 0.54f

    data class PairBoxes(
        val home: Rect,
        val player: Rect,
    )

    /** True when the dual horizontal windows should stack vertically (tall left pane) vs sit side-by-side (wide banner). */
    fun stackHorizontalsVertically(containerWidthPx: Float, containerHeightPx: Float): Boolean {
        if (containerHeightPx <= 1f) return false
        return (containerWidthPx / containerHeightPx) < 1.55f
    }

    private fun sideBySidePair(availW: Float, availH: Float, aspect: Float, gap: Float): PairBoxes {
        val aw = availW.coerceAtLeast(32f)
        val ah = availH.coerceAtLeast(32f)
        val maxCardW = ((aw - gap) * 0.5f).coerceAtLeast(16f)
        val cardH = min(ah * 0.94f, maxCardW / aspect).coerceAtLeast(16f)
        val cardW = cardH * aspect
        val totalW = cardW * 2f + gap
        val startX = (aw - totalW) * 0.5f
        val topY = (ah - cardH) * 0.5f
        return PairBoxes(
            home = Rect(startX, topY, startX + cardW, topY + cardH),
            player = Rect(startX + cardW + gap, topY, startX + cardW * 2f + gap, topY + cardH),
        )
    }

    private fun stackedPair(availW: Float, availH: Float, aspect: Float, gap: Float): PairBoxes {
        val aw = availW.coerceAtLeast(32f)
        val ah = availH.coerceAtLeast(32f)
        val maxCardH = ((ah - gap) * 0.5f).coerceAtLeast(16f)
        val cardW = min(aw * 0.96f, maxCardH * aspect).coerceAtLeast(16f)
        val cardH = cardW / aspect
        val totalH = cardH * 2f + gap
        val leftX = (aw - cardW) * 0.5f
        val startY = (ah - totalH) * 0.5f
        return PairBoxes(
            home = Rect(leftX, startY, leftX + cardW, startY + cardH),
            player = Rect(leftX, startY + cardH + gap, leftX + cardW, startY + cardH * 2f + gap),
        )
    }

    /**
     * Continuously interpolates Home & Player preview cards across `landFrac` (`0f = Portrait`, `1f = Landscape`)
     * with smooth diagonal orbital separation (`s = min(ovX, ovY) * 0.54f`) guaranteeing ZERO overlap at every `t in [0, 1]`!
     */
    fun computePairLayout(availW: Float, availH: Float, landFrac: Float, gapPx: Float): PairBoxes {
        val t = landFrac.coerceIn(0f, 1f)
        val gap = gapPx.coerceAtLeast(4f)
        val port = sideBySidePair(availW, availH, PORTRAIT_ASPECT, gap)
        val land = if (stackHorizontalsVertically(availW, availH)) {
            stackedPair(availW, availH, DEFAULT_LANDSCAPE_ASPECT, gap)
        } else {
            sideBySidePair(availW, availH, DEFAULT_LANDSCAPE_ASPECT, gap)
        }
        val rawHome = Rect(
            left = port.home.left + (land.home.left - port.home.left) * t,
            top = port.home.top + (land.home.top - port.home.top) * t,
            right = port.home.right + (land.home.right - port.home.right) * t,
            bottom = port.home.bottom + (land.home.bottom - port.home.bottom) * t,
        )
        val rawPlayer = Rect(
            left = port.player.left + (land.player.left - port.player.left) * t,
            top = port.player.top + (land.player.top - port.player.top) * t,
            right = port.player.right + (land.player.right - port.player.right) * t,
            bottom = port.player.bottom + (land.player.bottom - port.player.bottom) * t,
        )
        val ovX = (rawHome.right + gap) - rawPlayer.left
        val ovY = (rawHome.bottom + gap) - rawPlayer.top
        if (ovX > 0f && ovY > 0f) {
            val sep = min(ovX, ovY) * 0.54f
            return PairBoxes(
                home = rawHome.translate(-sep, -sep),
                player = rawPlayer.translate(sep, sep),
            )
        }
        return PairBoxes(rawHome, rawPlayer)
    }

    /** Computes Speed Dial square tile size & growing grid height (`1..4` rows expand downward without squishing tiles!). */
    fun speedDialSectionHeightDp(tileSizeDp: Float, rows: Int, gapDp: Float): Float {
        val r = rows.coerceIn(1, 4)
        return r * tileSizeDp + (r - 1) * gapDp
    }
}

/**
 * Simultaneous Live Home + Now Playing Mini-Replicas (`設定のプレビューは基本横です`):
 *  - Driven by a continuous `landP` spring (`1f` = Horizontal PC Windows, `0f` = Portrait Mobile layout)
 *    with orbital separation so orientation switches glide smoothly with ZERO overlap!
 *  - Home Preview renders true `1:1` square Speed Dial jackets whose section height expands dynamically with `rows (1..4)`,
 *    and a centered intrinsic-width floating dock (never stretched horizontally!).
 *  - Player Preview reflects Light/Dark mode, real-time Seekbar Waveform, real-time Audio Spectrum, and Mobile's
 *    `artFx` / `ctrlFx` micro-animations whenever Jacket or Control themes change!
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
    val density = LocalDensity.current
    var landscapeMode by remember { mutableStateOf(true) }
    val landP by animateFloatAsState(if (landscapeMode) 1f else 0f, M3.liquid(), label = "pvLandP")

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
            .then(
                // Reserve outline border strictly for Everything; Graphite is clean & borderless!
                if (tw.everything > 0.4f) Modifier.border(1.dp, cs.outlineVariant.copy(alpha = 0.75f), outerShape)
                else Modifier,
            ),
    ) {
        val stageW = constraints.maxWidth.toFloat().coerceAtLeast(1f)
        val stageH = constraints.maxHeight.toFloat().coerceAtLeast(1f)
        val padH = with(density) { 16.dp.toPx() }
        val padV = with(density) { 14.dp.toPx() }
        val availW = (stageW - padH * 2f).coerceAtLeast(32f)
        val availH = (stageH - padV * 2f).coerceAtLeast(32f)
        val gapPx = with(density) { 13.dp.toPx() }

        val pair = DesktopPreviewMath.computePairLayout(availW, availH, landP, gapPx)
        val homeBox = pair.home.translate(padH, padV)
        val playerBox = pair.player.translate(padH, padV)

        // Focus camera target centered directly on the focused card or sub-region!
        val targetScale = when (focus) {
            PreviewFocus.FULL -> 1.00f
            PreviewFocus.SPEED_DIAL -> 1.46f
            PreviewFocus.ARTWORK -> 1.56f
            PreviewFocus.CONTROLS -> 1.62f
            PreviewFocus.SPECTRUM -> 1.48f
        }
        val focusAnchor: Offset = when (focus) {
            PreviewFocus.FULL -> Offset(stageW * 0.5f, stageH * 0.5f)
            PreviewFocus.SPEED_DIAL -> Offset(homeBox.center.x, homeBox.top + homeBox.height * 0.42f)
            PreviewFocus.ARTWORK -> if (landP >= 0.5f) {
                Offset(playerBox.left + playerBox.width * 0.27f, playerBox.center.y)
            } else {
                Offset(playerBox.center.x, playerBox.top + playerBox.height * 0.36f)
            }
            PreviewFocus.CONTROLS -> if (landP >= 0.5f) {
                Offset(playerBox.left + playerBox.width * 0.74f, playerBox.center.y)
            } else {
                Offset(playerBox.center.x, playerBox.top + playerBox.height * 0.76f)
            }
            PreviewFocus.SPECTRUM -> Offset(playerBox.center.x, playerBox.top + playerBox.height * 0.66f)
        }
        val targetPanX = if (focus == PreviewFocus.FULL) 0f else (stageW * 0.5f - focusAnchor.x) * targetScale
        val targetPanY = if (focus == PreviewFocus.FULL) 0f else (stageH * 0.5f - focusAnchor.y) * targetScale

        val camScale by animateFloatAsState(targetScale, M3.liquid(), label = "pvCamSc")
        val camPanX by animateFloatAsState(targetPanX, M3.liquid(), label = "pvCamX")
        val camPanY by animateFloatAsState(targetPanY, M3.liquid(), label = "pvCamY")

        // Continuous Absolute Camera Stage (zero Row/Column swap, zero overlap!)
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    scaleX = camScale
                    scaleY = camScale
                    translationX = camPanX
                    translationY = camPanY
                },
        ) {
            Box(
                modifier = Modifier
                    .offset { IntOffset(homeBox.left.roundToInt(), homeBox.top.roundToInt()) }
                    .size(
                        width = with(density) { homeBox.width.coerceAtLeast(16f).toDp() },
                        height = with(density) { homeBox.height.coerceAtLeast(16f).toDp() },
                    )
                    .graphicsLayer { alpha = homeAlpha; scaleX = homeScale; scaleY = homeScale }
                    .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {
                        if (focus != PreviewFocus.FULL) onResetFocus()
                    },
            ) {
                MiniHomeReplicaCard(playerUi = playerUi, landP = landP)
            }

            Box(
                modifier = Modifier
                    .offset { IntOffset(playerBox.left.roundToInt(), playerBox.top.roundToInt()) }
                    .size(
                        width = with(density) { playerBox.width.coerceAtLeast(16f).toDp() },
                        height = with(density) { playerBox.height.coerceAtLeast(16f).toDp() },
                    )
                    .graphicsLayer { alpha = playerAlpha; scaleX = playerScale; scaleY = playerScale }
                    .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {
                        if (focus != PreviewFocus.FULL) onResetFocus()
                    },
            ) {
                MiniNowPlayingReplicaCard(
                    playerUi = playerUi,
                    blurBmp = blurBmp,
                    landP = landP,
                )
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
                        .sonivaFrostedSurface(cs.secondaryContainer, 99.dp)
                        .then(if (tw.everything > 0.4f) Modifier.border(1.dp, cs.outlineVariant, CircleShape) else Modifier)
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
                    .sonivaFrostedSurface(if (rotHovered) cs.primaryContainer else cs.surfaceContainerHighest, 99.dp)
                    .then(if (tw.everything > 0.4f) Modifier.border(1.dp, cs.outlineVariant, CircleShape) else Modifier)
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
    landP: Float,
) {
    val _rev = DesktopMaterialThemeState.prefsRev
    val cs = MaterialTheme.colorScheme
    val tw = LocalAppThemeWeights.current
    val core = DesktopMaterialThemeState.currentCoreScheme()
    val rows = DesktopMaterialThemeState.speedDialRows.coerceIn(1, 4)
    val catFillArgb = HomeCategoryBg.cardFillColor(DesktopMaterialThemeState.homeCategoryBg, core, isEverything = tw.everything > 0.5f, isGraphite = tw.graphite > 0.5f)
    val showLabels = DesktopMaterialThemeState.showTabLabels
    val isEv = tw.everything > 0.5f
    val isGr = tw.graphite > 0.5f
    val isSolid = tw.solid > 0.5f
    val landscape = landP >= 0.5f

    val winCorner = when {
        isEv -> 12.dp
        isGr -> 13.dp
        isSolid -> 15.dp
        else -> 16.dp
    }
    val winShape = RoundedCornerShape(winCorner)
    val secShape = RoundedCornerShape((tw.cardRadiusDp * 0.36f).dp)

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .shadow(8.dp, winShape)
            .clip(winShape)
            .background(cs.surface)
            .then(
                if (isEv) Modifier.border(1.dp, cs.outline, winShape)
                else if (!isGr) Modifier.border(1.dp, cs.outlineVariant.copy(alpha = 0.38f), winShape)
                else Modifier,
            ),
    ) {
        val innerAvailW = (maxWidth - 20.dp).coerceAtLeast(60.dp)
        // Nothing OS Dot-Matrix Canvas in Everything AppTheme (1-draw-call GPU ShaderBrush!)
        if (tw.everything > 0.05f) {
            val dotBrush = rememberEverythingDotBrush(
                dotColor = cs.onSurface.copy(alpha = 0.13f * tw.everything),
                stepDp = 10.dp,
                radiusDp = 0.7.dp,
            )
            Box(modifier = Modifier.fillMaxSize().background(dotBrush))
        }

        Column(
            modifier = Modifier.fillMaxSize().padding(horizontal = 10.dp, vertical = 8.dp),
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
                        fontSize = 7.5.sp,
                        fontFamily = if (isEv) SonivaFonts.mono else SonivaFonts.sans,
                        fontWeight = FontWeight.Bold,
                        color = cs.onSurface,
                    )
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(if (isEv) Color(Scheme.NOTHING_RED).copy(alpha = 0.18f) else cs.primaryContainer)
                            .padding(horizontal = 4.dp, vertical = 0.8.dp),
                    ) {
                        Text(
                            text = "YTM",
                            fontSize = 5.sp,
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
                                .size(4.2.dp)
                                .clip(CircleShape)
                                .background(if (idx == 2 && isEv) Color(Scheme.NOTHING_RED) else cs.onSurfaceVariant.copy(alpha = 0.35f)),
                        )
                    }
                }
            }

            Spacer(Modifier.height(4.dp))

            // 2) Scrollable-looking Home Body clipped cleanly above the centered Floating Dock:
            //    Speed Dial renders TRUE 1:1 SQUARE tiles (`size(tileSide)`) and GROWS taller with `rows (1..4)`,
            //    pushing "曲のミックス" naturally downward with a bottom surface fade!
            val cols = if (landscape) 7 else 4
            val gapDp = 3.dp
            val sdPadDp = if (catFillArgb != 0) 10.dp else 0.dp
            val tileSide = (((innerAvailW - sdPadDp - gapDp * (cols - 1)) / cols)).coerceIn(13.dp, 30.dp)
            val targetGridH = DesktopPreviewMath.speedDialSectionHeightDp(tileSide.value, rows, gapDp.value).dp
            val animGridH by animateDpAsState(targetGridH, M3.spatialDefault(), label = "pvSdGridH")
            val fadeCol = cs.surface

            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(4.dp))
                    .drawWithContent {
                        drawContent()
                        val bBand = 14.dp.toPx().coerceAtMost(size.height * 0.3f)
                        drawRect(
                            brush = Brush.verticalGradient(
                                colors = listOf(Color.Transparent, fadeCol),
                                startY = size.height - bBand,
                                endY = size.height,
                            ),
                            topLeft = Offset(0f, size.height - bBand),
                            size = Size(size.width, bBand),
                        )
                    },
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Text(
                        text = if (Prefs.loggedIn && Prefs.ytName.isNotBlank()) Prefs.ytName else "ホーム",
                        fontSize = 9.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = cs.onSurface,
                        maxLines = 1,
                    )

                    val sdMod = if (catFillArgb != 0) {
                        Modifier
                            .fillMaxWidth()
                            .clip(secShape)
                            .background(Color(catFillArgb))
                            .then(if (isEv) Modifier.border(0.7.dp, cs.outlineVariant, secShape) else Modifier)
                            .padding(5.dp)
                    } else Modifier.fillMaxWidth()

                    Column(modifier = sdMod, verticalArrangement = Arrangement.spacedBy(3.5.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "スピードダイヤル",
                                fontSize = 6.8.sp,
                                fontFamily = if (isEv) SonivaFonts.mono else SonivaFonts.sans,
                                fontWeight = FontWeight.Bold,
                                color = if (tw.material > 0.5f) cs.primary else cs.onSurface,
                            )
                            Text(
                                text = "${rows}列",
                                fontSize = 5.8.sp,
                                fontFamily = SonivaFonts.mono,
                                color = if (isEv) Color(Scheme.NOTHING_RED) else cs.primary,
                            )
                        }

                        val palette = if (isEv) {
                            listOf(cs.surfaceContainerHigh, cs.surfaceContainerHighest, cs.surfaceContainer)
                        } else {
                            listOf(cs.primaryContainer, cs.tertiaryContainer, cs.secondaryContainer, cs.surfaceContainerHighest)
                        }
                        val tileCorner = if (isEv || isGr) 3.2.dp else 5.dp

                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(animGridH)
                                .clip(RoundedCornerShape(tileCorner)),
                        ) {
                            Column(verticalArrangement = Arrangement.spacedBy(gapDp)) {
                                for (r in 0 until rows) {
                                    Row(horizontalArrangement = Arrangement.spacedBy(gapDp)) {
                                        for (c in 0 until cols) {
                                            val isDice = r == rows - 1 && c == cols - 1
                                            Box(
                                                modifier = Modifier
                                                    .size(tileSide)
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
                                                        val pr = minOf(size.width, size.height) * 0.095f
                                                        listOf(0.28f to 0.28f, 0.72f to 0.28f, 0.5f to 0.5f, 0.28f to 0.72f, 0.72f to 0.72f).forEach { (fx, fy) ->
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
                    }

                    // Mini "曲のミックス" section pushed downward naturally as Speed Dial rows grow!
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .then(
                                if (catFillArgb != 0) {
                                    Modifier.clip(secShape).background(Color(catFillArgb)).padding(5.dp)
                                } else Modifier,
                            ),
                        verticalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        Text(
                            text = "曲のミックス",
                            fontSize = 6.6.sp,
                            fontWeight = FontWeight.Bold,
                            color = cs.onSurface,
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            repeat(if (landscape) 2 else 1) { colIdx ->
                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(2.5.dp),
                                ) {
                                    repeat(2) { rIdx ->
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .size(9.dp)
                                                    .clip(RoundedCornerShape(2.5.dp))
                                                    .background(
                                                        if (colIdx == 0 && rIdx == 0) (if (isEv) Color(Scheme.NOTHING_RED) else cs.primary)
                                                        else cs.secondaryContainer,
                                                    ),
                                            )
                                            Column(verticalArrangement = Arrangement.spacedBy(1.5.dp)) {
                                                Box(
                                                    modifier = Modifier
                                                        .width(if (rIdx == 0) 44.dp else 36.dp)
                                                        .height(2.6.dp)
                                                        .clip(CircleShape)
                                                        .background(cs.onSurface.copy(alpha = 0.65f)),
                                                )
                                                Box(
                                                    modifier = Modifier
                                                        .width(26.dp)
                                                        .height(2.dp)
                                                        .clip(CircleShape)
                                                        .background(cs.onSurfaceVariant.copy(alpha = 0.42f)),
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(4.dp))

            // 3) Centered Intrinsic-Width Desktop Floating Dock (NEVER stretched horizontally!)
            val dockCorner = if (isGr) 5.5.dp else 99.dp
            val dockShape = RoundedCornerShape(dockCorner)
            val blurOn = DesktopMaterialThemeState.blurEnabled
            val dockAlpha = if (blurOn) 0.78f else 1f
            val dockBg = when {
                isEv -> cs.surfaceContainer
                isGr -> cs.surfaceContainerHigh
                isSolid -> cs.surfaceContainerLow
                else -> lerp(cs.surfaceContainerHigh, cs.primaryContainer, 0.22f)
            }.copy(alpha = dockAlpha)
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
                horizontalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // Compact Tab Pill (intrinsic width, zero stretch!)
                Row(
                    modifier = Modifier
                        .height(14.dp)
                        .clip(dockShape)
                        .background(dockBg)
                        .then(if (isEv) Modifier.border(0.6.dp, cs.outlineVariant, dockShape) else Modifier)
                        .padding(horizontal = 2.5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.5.dp),
                ) {
                    Row(
                        modifier = Modifier
                            .clip(dockShape)
                            .background(activePillBg)
                            .padding(horizontal = 3.dp, vertical = 1.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(1.5.dp),
                    ) {
                        SonivaIcon(Ic.HOME, modifier = Modifier.size(6.dp), tint = activePillFg)
                        if (showLabels && landscape) {
                            Text("ホーム", fontSize = 4.6.sp, fontWeight = FontWeight.Bold, color = activePillFg, maxLines = 1)
                        }
                    }
                    SonivaIcon(Ic.SEARCH, modifier = Modifier.size(6.dp), tint = cs.onSurfaceVariant)
                    SonivaIcon(Ic.LIBRARY_O, modifier = Modifier.size(6.dp), tint = cs.onSurfaceVariant)
                }

                // Compact Fixed-Proportion PlayBar Pill (NEVER weight(1f)!)
                Row(
                    modifier = Modifier
                        .width(if (landscape) 54.dp else 40.dp)
                        .height(14.dp)
                        .clip(dockShape)
                        .background(if (isEv || isGr || isSolid) dockBg else lerp(cs.surfaceContainerHigh, cs.primaryContainer, 0.30f).copy(alpha = dockAlpha))
                        .then(if (isEv) Modifier.border(0.6.dp, cs.outlineVariant, dockShape) else Modifier)
                        .padding(horizontal = 3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.5.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(if (isGr || isSolid) RoundedCornerShape(2.2.dp) else CircleShape)
                            .background(if (isEv) Color(Scheme.NOTHING_RED) else cs.primary),
                    )
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(2.4.dp)
                            .clip(CircleShape)
                            .background(cs.onSurface.copy(alpha = 0.45f)),
                    )
                    SonivaIcon(Ic.PLAY, modifier = Modifier.size(5.5.dp), tint = cs.onSurface)
                }

                if (landscape) {
                    Row(
                        modifier = Modifier
                            .width(22.dp)
                            .height(14.dp)
                            .clip(dockShape)
                            .background(dockBg)
                            .then(if (isEv) Modifier.border(0.6.dp, cs.outlineVariant, dockShape) else Modifier)
                            .padding(horizontal = 3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(modifier = Modifier.fillMaxWidth(0.72f).height(2.dp).clip(CircleShape).background(if (isEv) Color(Scheme.NOTHING_RED) else cs.primary))
                    }
                }

                Box(
                    modifier = Modifier
                        .size(14.dp)
                        .clip(dockShape)
                        .background(dockBg)
                        .then(if (isEv) Modifier.border(0.6.dp, cs.outlineVariant, dockShape) else Modifier),
                    contentAlignment = Alignment.Center,
                ) {
                    SonivaIcon(Ic.SETTINGS, modifier = Modifier.size(7.dp), tint = cs.onSurfaceVariant)
                }
            }
        }
    }
}

@Composable
private fun MiniNowPlayingReplicaCard(
    playerUi: SonivaPlayerUiState,
    blurBmp: ImageBitmap?,
    landP: Float,
) {
    val _rev = DesktopMaterialThemeState.prefsRev
    SonivaPlayerTheme {
        val cs = MaterialTheme.colorScheme
        val artTheme = DesktopMaterialThemeState.playerArtTheme
        val ctrlTheme = DesktopMaterialThemeState.playerCtrlTheme
        val isSolidArt = PlayerTheme.isSolidArt(artTheme)
        val isLeanArt = PlayerTheme.isLeanArt(artTheme)
        val isEvArt = PlayerTheme.isEverythingArt(artTheme)
        val isEvCtrl = PlayerTheme.isEverythingCtrl(ctrlTheme)
        val isLeanCtrl = PlayerTheme.isLeanCtrl(ctrlTheme)
        val isEvStage = isEvArt || isEvCtrl
        val landscape = landP >= 0.5f

        // Mobile PlayerThemePreviewView artFx & ctrlFx micro-animations on theme switch!
        val artFx = remember { Animatable(1f) }
        val ctrlFx = remember { Animatable(1f) }
        var seenArtTok by remember { mutableStateOf(DesktopMaterialThemeState.playerArtFxToken) }
        var seenCtrlTok by remember { mutableStateOf(DesktopMaterialThemeState.playerCtrlFxToken) }
        LaunchedEffect(DesktopMaterialThemeState.playerArtFxToken) {
            val tok = DesktopMaterialThemeState.playerArtFxToken
            if (tok != seenArtTok) {
                seenArtTok = tok
                artFx.snapTo(0f)
                artFx.animateTo(1f, spring(dampingRatio = 0.84f, stiffness = 360f))
            }
        }
        LaunchedEffect(DesktopMaterialThemeState.playerCtrlFxToken) {
            val tok = DesktopMaterialThemeState.playerCtrlFxToken
            if (tok != seenCtrlTok) {
                seenCtrlTok = tok
                ctrlFx.snapTo(0f)
                ctrlFx.animateTo(1f, spring(dampingRatio = 0.72f, stiffness = 420f))
            }
        }

        val solidFeather by animateFloatAsState(if (isSolidArt) 1f else 0f, M3.spatialDefault(), label = "pvSolF")
        val specVis by animateFloatAsState(if (DesktopMaterialThemeState.spectrumEnabled) 1f else 0f, M3.spatialDefault(), label = "pvSpecVis")
        val shape = RoundedCornerShape(if (isEvStage) 12.dp else 16.dp)
        val isDarkStage = DesktopMaterialThemeState.isDark()

        Box(
            modifier = Modifier
                .fillMaxSize()
                .shadow(8.dp, shape)
                .clip(shape)
                .background(if (isEvStage) cs.surface else lerp(cs.surface, cs.primaryContainer, if (isDarkStage) 0.26f else 0.34f))
                .then(
                    if (isEvStage) Modifier.border(1.dp, cs.outline, shape)
                    else Modifier,
                ),
        ) {
            if (isEvStage) {
                // Frosted NothingAtmosphere + Dot-Matrix Field honoring Light & Dark mode!
                if (blurBmp != null) {
                    Image(
                        bitmap = blurBmp,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize().graphicsLayer { alpha = if (isDarkStage) 0.22f else 0.18f },
                    )
                }
                val dotBrush = rememberEverythingDotBrush(
                    dotColor = cs.onSurface.copy(alpha = if (isDarkStage) 0.15f else 0.13f),
                    stepDp = 10.dp,
                    radiusDp = 0.7.dp,
                )
                Box(modifier = Modifier.fillMaxSize().background(dotBrush))
            } else {
                // Now Playing artwork blur ALWAYS renders (independent of UI chrome Material Blur toggle!)
                if (blurBmp != null) {
                    Image(
                        bitmap = blurBmp,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize().graphicsLayer {
                            alpha = if (isSolidArt) 0.92f else if (isDarkStage) 0.70f else 0.42f
                        },
                    )
                }
                Box(
                    modifier = Modifier.fillMaxSize().background(
                        Brush.verticalGradient(
                            listOf(
                                lerp(cs.surface, cs.primaryContainer, 0.34f).copy(alpha = if (isSolidArt) 0.32f else if (isDarkStage) 0.54f else 0.74f),
                                lerp(cs.surfaceContainerLowest, cs.primaryContainer, 0.18f).copy(alpha = if (isSolidArt) 0.82f else 0.92f),
                            ),
                        ),
                    ),
                )
            }

            // Live Reactive Audio Spectrum in Preview (animates synthetic bands smoothly even when idle!)
            if (specVis > 0.01f) {
                PlayerBackdropSpectrum(
                    accentColor = if (isEvCtrl) cs.onSurface else cs.primary,
                    isPlaying = true,
                    syntheticPreview = !playerUi.isPlaying,
                    dotMatrixMode = isEvCtrl,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .fillMaxHeight(0.54f)
                        .graphicsLayer { alpha = specVis },
                )
            }

            val artPulseScale = 1f - 0.085f * sin(artFx.value.coerceIn(0f, 1f) * PI).toFloat()
            val ctrlPulseScale = 1f - 0.065f * sin(ctrlFx.value.coerceIn(0f, 1f) * PI).toFloat()

            if (landscape) {
                // 50% | 50% Horizontal PC Now Playing Replica
                Row(
                    modifier = Modifier.fillMaxSize().padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .weight(0.5f)
                            .fillMaxHeight()
                            .graphicsLayer { scaleX = artPulseScale; scaleY = artPulseScale },
                        contentAlignment = Alignment.Center,
                    ) {
                        MiniJacketPreviewUnit(
                            thumbUrl = playerUi.current?.thumb,
                            artTheme = artTheme,
                            solidFeather = solidFeather,
                            artFxP = artFx.value,
                        )
                    }
                    Column(
                        modifier = Modifier
                            .weight(0.5f)
                            .graphicsLayer { scaleX = ctrlPulseScale; scaleY = ctrlPulseScale },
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
                        MiniSeekPreviewCanvas(
                            ctrlTheme = ctrlTheme,
                            waveform = playerUi.currentWaveform,
                            ctrlFxP = ctrlFx.value,
                        )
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
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .graphicsLayer { scaleX = artPulseScale; scaleY = artPulseScale },
                        contentAlignment = Alignment.Center,
                    ) {
                        MiniJacketPreviewUnit(
                            thumbUrl = playerUi.current?.thumb,
                            artTheme = artTheme,
                            solidFeather = solidFeather,
                            artFxP = artFx.value,
                        )
                    }
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .graphicsLayer { scaleX = ctrlPulseScale; scaleY = ctrlPulseScale },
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
                        MiniSeekPreviewCanvas(
                            ctrlTheme = ctrlTheme,
                            waveform = playerUi.currentWaveform,
                            ctrlFxP = ctrlFx.value,
                        )
                        MiniTransportPreviewRow(ctrlTheme = ctrlTheme)
                    }
                }
            }
        }
    }
}

/** Authentically renders all 4 Jacket styles (`Material`, `Solid`, `Lean`, `Everything NothingArtHalo`) + `artFx` switch pulses! */
@Composable
private fun MiniJacketPreviewUnit(
    thumbUrl: String?,
    artTheme: Int,
    solidFeather: Float,
    artFxP: Float,
) {
    val cs = MaterialTheme.colorScheme
    val isEvArt = PlayerTheme.isEverythingArt(artTheme)
    val isLeanArt = PlayerTheme.isLeanArt(artTheme)
    val isSolidArt = PlayerTheme.isSolidArt(artTheme)
    val fxPulse = if (artFxP < 0.98f) sin(artFxP.coerceIn(0f, 1f) * PI).toFloat() else 0f

    when {
        isEvArt -> {
            val plinthShape = RoundedCornerShape(9.dp)
            Box(
                modifier = Modifier
                    .fillMaxHeight(0.92f)
                    .aspectRatio(1f)
                    .clip(plinthShape)
                    .background(cs.surfaceContainer)
                    .border(1.dp, lerp(cs.outline, cs.onSurface, fxPulse * 0.7f), plinthShape)
                    .padding(6.dp),
            ) {
                val bracketCol = lerp(cs.outline, cs.onSurface, fxPulse * 0.85f)
                val redCol = Color(Scheme.NOTHING_RED)
                val dotMuted = cs.onSurfaceVariant.copy(alpha = 0.45f)
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val b = 5.dp.toPx()
                    val sw = 1.1.dp.toPx()
                    val w = size.width
                    val h = size.height
                    drawLine(bracketCol, Offset(0f, b), Offset(0f, 0f), sw)
                    drawLine(bracketCol, Offset(0f, 0f), Offset(b, 0f), sw)
                    drawLine(bracketCol, Offset(w - b, 0f), Offset(w, 0f), sw)
                    drawLine(bracketCol, Offset(w, 0f), Offset(w, b), sw)
                    drawLine(bracketCol, Offset(0f, h - b), Offset(0f, h), sw)
                    drawLine(bracketCol, Offset(0f, h), Offset(b, h), sw)
                    drawLine(bracketCol, Offset(w - b, h), Offset(w, h), sw)
                    drawLine(bracketCol, Offset(w, h - b), Offset(w, h), sw)

                    drawCircle(dotMuted, 1.5.dp.toPx(), Offset(4.dp.toPx(), 4.dp.toPx()))
                    drawCircle(dotMuted, 1.5.dp.toPx(), Offset(8.5.dp.toPx(), 4.dp.toPx()))
                    if (fxPulse > 0.05f) {
                        drawCircle(redCol.copy(alpha = 0.35f * fxPulse), 4.6.dp.toPx(), Offset(w - 4.5.dp.toPx(), 4.dp.toPx()))
                    }
                    drawCircle(redCol, 2.3.dp.toPx(), Offset(w - 4.5.dp.toPx(), 4.dp.toPx()))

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
            Box(
                modifier = Modifier
                    .fillMaxHeight(0.84f)
                    .aspectRatio(1f)
                    .border(if (fxPulse > 0.05f) 1.3.dp else 0.8.dp, cs.onSurface.copy(alpha = 0.24f + 0.55f * fxPulse)),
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
            Box(
                modifier = Modifier.fillMaxHeight(0.88f).aspectRatio(1f),
                contentAlignment = Alignment.Center,
            ) {
                val glow = cs.primary.copy(alpha = 0.24f + 0.28f * fxPulse)
                Canvas(modifier = Modifier.fillMaxSize()) {
                    drawCircle(
                        brush = Brush.radialGradient(listOf(glow, Color.Transparent)),
                        radius = min(size.width, size.height) * (0.62f + 0.18f * fxPulse),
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
private fun MiniSeekPreviewCanvas(
    ctrlTheme: Int,
    waveform: FloatArray?,
    ctrlFxP: Float,
) {
    val cs = MaterialTheme.colorScheme
    val showWave = DesktopMaterialThemeState.seekWaveform
    val wavePos = DesktopMaterialThemeState.seekWaveformPos
    val waveVis by animateFloatAsState(if (showWave) 1f else 0f, M3.spatialDefault(), label = "pvWaveVis")
    val isLean = PlayerTheme.isLeanCtrl(ctrlTheme)
    val isEv = PlayerTheme.isEverythingCtrl(ctrlTheme)
    val isSolid = PlayerTheme.isSolidCtrl(ctrlTheme)
    val activeCol = when {
        isSolid || isLean || isEv -> cs.onSurface
        else -> cs.primary
    }
    val trackCol = cs.onSurface.copy(alpha = 0.22f)
    val redCol = Color(Scheme.NOTHING_RED)
    val sampleWave = remember { WaveformMath.fallbackEnvelope("soniva_preview_waveform", 38) }
    val wavePeaks = remember(waveform) {
        if (waveform != null && waveform.isNotEmpty()) WaveformMath.resample(waveform, 38) else sampleWave
    }

    Canvas(modifier = Modifier.fillMaxWidth().height(18.dp)) {
        val cy = size.height * 0.5f
        val w = size.width.coerceAtLeast(1f)
        val progX = w * 0.44f
        if (waveVis > 0.02f) {
            val n = wavePeaks.size
            val pitch = w / n
            val maxAmp = size.height * 0.45f * waveVis
            if (isEv) {
                val dotR = 1.0.dp.toPx()
                val stepY = dotR * 2.5f
                for (i in 0 until n) {
                    val bx = (i + 0.5f) * pitch
                    val played = bx <= progX
                    val amp = wavePeaks[i].coerceIn(0.16f, 1f) * maxAmp
                    val dots = (amp / stepY).toInt().coerceAtLeast(1)
                    for (d in 0 until dots) {
                        val c = if (played && d == dots - 1 && dots >= 2) redCol else if (played) activeCol else trackCol
                        val dy = (d + 0.5f) * stepY
                        if (wavePos != WaveformPos.LOWER) drawCircle(c, dotR, Offset(bx, cy - dy))
                        if (wavePos != WaveformPos.UPPER) drawCircle(c, dotR, Offset(bx, cy + dy))
                    }
                }
            } else {
                val bw = if (isLean) 1.1f else (pitch * 0.60f).coerceAtLeast(1.3f)
                for (i in 0 until n) {
                    val bx = (i + 0.5f) * pitch
                    val amp = wavePeaks[i].coerceIn(0.14f, 1f) * maxAmp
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
                    if (ctrlFxP < 0.96f) {
                        val sheenX = w * ctrlFxP
                        drawCircle(cs.onSurface.copy(alpha = 0.45f * sin(ctrlFxP * PI).toFloat()), radius = 7f, center = Offset(sheenX, cy))
                    }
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
                    val th = 2.4f
                    drawRoundRect(trackCol, Offset(progX + 3f, cy - th * 0.5f), Size((w - progX - 3f).coerceAtLeast(1f), th), CornerRadius(th, th))
                    val p = Path()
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
                    isSolid || isLean -> cs.onSurface
                    else -> cs.onSecondaryContainer
                },
            )
        }

        Spacer(Modifier.width(8.dp))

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
                    isEv -> Color.White
                    isSolid || isLean -> cs.onSurface
                    else -> cs.onPrimary
                },
            )
        }

        Spacer(Modifier.width(8.dp))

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
                    isSolid || isLean -> cs.onSurface
                    else -> cs.onSecondaryContainer
                },
            )
        }
    }
}
