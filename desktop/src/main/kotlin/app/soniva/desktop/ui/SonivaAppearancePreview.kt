package app.soniva.desktop.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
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
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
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
import kotlin.math.abs
import kotlin.math.sin

/**
 * Exact Desktop port of Mobile `PreviewFocus` (`PlayerThemePreviewView.kt`):
 * Changing any Appearance setting smoothly zooms & pans the dual preview camera onto the affected
 * region while dissolving the unfocused replica into GPU bokeh blur!
 */
enum class PreviewFocus {
    FULL,
    ARTWORK,
    CONTROLS,
    SPEED_DIAL,
    SPECTRUM,
}

/**
 * Simultaneous Side-by-Side Live Home + Now Playing Mini-Replicas (`PlayerThemePreviewView.kt`):
 *  - Left replica: Live Home screen (Greeting, Speed Dial 1..4 rows + 5-pip DiceTile, Category Background,
 *    paged "曲のミックス", and bottom floating dock honoring `showTabLabels`).
 *  - Right replica: Live Now Playing screen (toggles smoothly between Landscape 50/50 and Mobile Portrait
 *    via the bottom-right `Ic.ROTATE` button, rendering live Jacket style, Control style, Waveform, Blurred
 *    Backdrop, and Audio Spectrum!).
 *  - `PreviewFocus` camera zoom/pan (`M3.liquid()`) + unfocused GPU `Modifier.blur(...)` bokeh dissolve +
 *    4-sided `BlendMode.DstIn` stage edge feather + `"全体表示"` reset pill!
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
    var landscapePlayer by remember { mutableStateOf(true) }

    var blurBmp by remember(playerUi.current?.thumb) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(playerUi.current?.thumb) {
        DesktopArtCache.loadBlurredBackdropAsync(playerUi.current?.thumb) { blurBmp = it }
    }

    // Target camera zoom & pan fractions in normalized stage width/height
    val targetScale = when (focus) {
        PreviewFocus.FULL -> 1.00f
        PreviewFocus.SPEED_DIAL -> 1.62f
        PreviewFocus.ARTWORK -> if (landscapePlayer) 1.72f else 1.58f
        PreviewFocus.CONTROLS -> if (landscapePlayer) 1.78f else 1.72f
        PreviewFocus.SPECTRUM -> 1.64f
    }
    val targetShiftXFrac = when (focus) {
        PreviewFocus.FULL -> 0f
        PreviewFocus.SPEED_DIAL -> 0.25f
        PreviewFocus.ARTWORK -> if (landscapePlayer) -0.13f else -0.24f
        PreviewFocus.CONTROLS -> if (landscapePlayer) -0.32f else -0.24f
        PreviewFocus.SPECTRUM -> -0.24f
    }
    val targetShiftYFrac = when (focus) {
        PreviewFocus.FULL -> 0f
        PreviewFocus.SPEED_DIAL -> 0.08f
        PreviewFocus.ARTWORK -> if (landscapePlayer) 0.02f else 0.14f
        PreviewFocus.CONTROLS -> if (landscapePlayer) -0.05f else -0.18f
        PreviewFocus.SPECTRUM -> -0.16f
    }

    val homeFocused = focus == PreviewFocus.FULL || focus == PreviewFocus.SPEED_DIAL
    val playerFocused = focus == PreviewFocus.FULL || focus == PreviewFocus.ARTWORK || focus == PreviewFocus.CONTROLS || focus == PreviewFocus.SPECTRUM

    val camScale by animateFloatAsState(targetScale, M3.liquid(), label = "pvCamSc")
    val camShiftX by animateFloatAsState(targetShiftXFrac, M3.liquid(), label = "pvCamX")
    val camShiftY by animateFloatAsState(targetShiftYFrac, M3.liquid(), label = "pvCamY")

    val homeBlur by animateDpAsState(if (homeFocused) 0.dp else 7.dp, M3.effectsDefault(), label = "pvHomeBlur")
    val homeAlpha by animateFloatAsState(if (homeFocused) 1f else 0.34f, M3.effectsDefault(), label = "pvHomeAlpha")
    val playerBlur by animateDpAsState(if (playerFocused) 0.dp else 7.dp, M3.effectsDefault(), label = "pvPlBlur")
    val playerAlpha by animateFloatAsState(if (playerFocused) 1f else 0.34f, M3.effectsDefault(), label = "pvPlAlpha")
    val edgeFeather by animateFloatAsState(if (focus == PreviewFocus.FULL) 0f else 0.85f, M3.effectsDefault(), label = "pvFeather")
    val rotateDeg by animateFloatAsState(if (landscapePlayer) 0f else -90f, M3.spatialDefault(), label = "pvRotDeg")

    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(M3.XL))
            .background(lerp(cs.surfaceContainerLow, cs.surfaceContainer, 0.5f))
            .border(1.dp, cs.outlineVariant.copy(alpha = 0.32f), RoundedCornerShape(M3.XL)),
    ) {
        val stageW = constraints.maxWidth.toFloat().coerceAtLeast(1f)
        val stageH = constraints.maxHeight.toFloat().coerceAtLeast(1f)

        // Camera Stage with 4-sided EdgeFadeFrame feathering when zoomed in!
        Box(
            modifier = Modifier
                .fillMaxSize()
                .fourSidedFeatherMask(strength = edgeFeather, horizontalSpanFrac = 0.08f, verticalSpanFrac = 0.09f)
                .graphicsLayer {
                    scaleX = camScale
                    scaleY = camScale
                    translationX = camShiftX * stageW * camScale
                    translationY = camShiftY * stageH * camScale
                }
                .padding(horizontal = 14.dp, vertical = 14.dp),
            contentAlignment = Alignment.Center,
        ) {
            Row(
                modifier = Modifier.fillMaxSize(),
                horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // 1) LEFT MINI-REPLICA: Live Home Screen
                Box(
                    modifier = Modifier
                        .weight(0.47f)
                        .fillMaxHeight(0.92f)
                        .graphicsLayer { alpha = homeAlpha }
                        .then(if (homeBlur > 0.2.dp && DesktopMaterialThemeState.blurEnabled) Modifier.blur(homeBlur) else Modifier)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                        ) { if (focus != PreviewFocus.FULL) onResetFocus() },
                    contentAlignment = Alignment.Center,
                ) {
                    MiniHomeReplicaCard(playerUi = playerUi)
                }

                // 2) RIGHT MINI-REPLICA: Live Now Playing Screen (Landscape 50/50 <-> Portrait 9:18.5)
                Box(
                    modifier = Modifier
                        .weight(0.53f)
                        .fillMaxHeight(0.92f)
                        .graphicsLayer { alpha = playerAlpha }
                        .then(if (playerBlur > 0.2.dp && DesktopMaterialThemeState.blurEnabled) Modifier.blur(playerBlur) else Modifier)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                        ) { if (focus != PreviewFocus.FULL) onResetFocus() },
                    contentAlignment = Alignment.Center,
                ) {
                    MiniNowPlayingReplicaCard(
                        playerUi = playerUi,
                        blurBmp = blurBmp,
                        landscape = landscapePlayer,
                    )
                }
            }
        }

        // Bottom-Right Controls: Conditional "全体表示" Reset Pill + Rotate Orientation Button
        Row(
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AnimatedVisibility(
                visible = focus != PreviewFocus.FULL,
                enter = fadeIn(M3.effectsDefault()) + scaleIn(M3.spatialFast(), initialScale = 0.86f),
                exit = fadeOut(tween(130)) + scaleOut(tween(130), targetScale = 0.88f),
            ) {
                Row(
                    modifier = Modifier
                        .height(34.dp)
                        .shadow(6.dp, CircleShape)
                        .clip(CircleShape)
                        .background(cs.secondaryContainer.copy(alpha = 0.95f))
                        .border(1.dp, cs.outlineVariant.copy(alpha = 0.35f), CircleShape)
                        .pointerHoverIcon(PointerIcon.Hand)
                        .clickable(onClick = onResetFocus)
                        .padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    SonivaIcon(Ic.FULLSCREEN, modifier = Modifier.size(14.dp), tint = cs.onSecondaryContainer)
                    Text("全体表示", style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold), color = cs.onSecondaryContainer)
                }
            }

            val rotInteraction = remember { MutableInteractionSource() }
            val rotHovered by rotInteraction.collectIsHoveredAsState()
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .shadow(6.dp, CircleShape)
                    .clip(CircleShape)
                    .background(if (rotHovered) cs.primaryContainer else cs.surfaceContainerHighest.copy(alpha = 0.94f))
                    .border(1.dp, cs.outlineVariant.copy(alpha = 0.35f), CircleShape)
                    .hoverable(rotInteraction)
                    .pointerHoverIcon(PointerIcon.Hand)
                    .clickable(interactionSource = rotInteraction, indication = null) {
                        landscapePlayer = !landscapePlayer
                    },
                contentAlignment = Alignment.Center,
            ) {
                SonivaIcon(
                    pathData = Ic.ROTATE,
                    modifier = Modifier.size(17.dp).graphicsLayer { rotationZ = rotateDeg },
                    tint = if (rotHovered) cs.onPrimaryContainer else cs.onSurface,
                )
            }
        }
    }
}

@Composable
private fun MiniHomeReplicaCard(playerUi: SonivaPlayerUiState) {
    val cs = MaterialTheme.colorScheme
    val core = DesktopMaterialThemeState.currentCoreScheme()
    val rows = Prefs.speedDialRows.coerceIn(1, 4)
    val catFillArgb = HomeCategoryBg.cardFillColor(Prefs.homeCategoryBg, core)
    val showLabels = DesktopMaterialThemeState.showTabLabels

    Column(
        modifier = Modifier
            .fillMaxSize()
            .shadow(8.dp, RoundedCornerShape(18.dp))
            .clip(RoundedCornerShape(18.dp))
            .background(cs.surface)
            .border(1.dp, cs.outlineVariant.copy(alpha = 0.42f), RoundedCornerShape(18.dp))
            .padding(10.dp),
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        // Mini Window Titlebar + Greeting
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    SonivaAppIcon(size = 11.dp)
                    Text("Soniva", fontSize = 8.5.sp, fontWeight = FontWeight.Bold, color = cs.onSurface)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                    repeat(3) {
                        Box(modifier = Modifier.size(5.dp).clip(CircleShape).background(cs.onSurfaceVariant.copy(alpha = 0.35f)))
                    }
                }
            }

            Text(
                text = if (Prefs.loggedIn && Prefs.ytName.isNotBlank()) Prefs.ytName else "ホーム",
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                color = cs.onSurface,
                maxLines = 1,
            )

            // Mini Speed Dial Section reflecting Prefs.homeCategoryBg + Prefs.speedDialRows (1..4) + DiceTile
            val sdMod = if (catFillArgb != 0) {
                Modifier.fillMaxWidth().clip(RoundedCornerShape(11.dp)).background(Color(catFillArgb)).padding(6.dp)
            } else Modifier.fillMaxWidth()

            Column(modifier = sdMod, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("スピードダイヤル", fontSize = 7.5.sp, fontWeight = FontWeight.Bold, color = cs.onSurface)
                val cols = 4
                val tileH = when (rows) {
                    1 -> 34.dp
                    2 -> 24.dp
                    3 -> 17.dp
                    else -> 13.dp
                }
                val palette = listOf(cs.primaryContainer, cs.tertiaryContainer, cs.secondaryContainer, cs.surfaceContainerHighest)
                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    for (r in 0 until rows) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            for (c in 0 until cols) {
                                val isDice = r == rows - 1 && c == cols - 1
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(tileH)
                                        .clip(RoundedCornerShape(4.dp))
                                        .background(
                                            if (isDice) Color(ColorMath.blend(core.surfaceContainerHighest, core.primaryContainer, 0.5f))
                                            else palette[(r * 3 + c) % palette.size],
                                        ),
                                ) {
                                    if (isDice) {
                                        val pip = cs.primary
                                        Canvas(modifier = Modifier.fillMaxSize()) {
                                            val pr = minOf(size.width, size.height) * 0.09f
                                            listOf(0.3f to 0.3f, 0.7f to 0.3f, 0.5f to 0.5f, 0.3f to 0.7f, 0.7f to 0.7f).forEach { (fx, fy) ->
                                                drawCircle(pip, pr, Offset(size.width * fx, size.height * fy))
                                            }
                                        }
                                    } else if (r == 0 && c == 0 && playerUi.current?.thumb != null) {
                                        SonivaArtwork(url = playerUi.current?.thumb, modifier = Modifier.fillMaxSize(), cornerRadius = 4.dp, fetchSizePx = 96)
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Mini Paged "曲のミックス" list preview
            val mixMod = if (catFillArgb != 0) {
                Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(Color(catFillArgb)).padding(6.dp)
            } else Modifier.fillMaxWidth()
            Column(modifier = mixMod, verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text("曲のミックス", fontSize = 7.sp, fontWeight = FontWeight.SemiBold, color = cs.onSurfaceVariant)
                repeat(2) { idx ->
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        Box(
                            modifier = Modifier
                                .size(11.dp)
                                .clip(RoundedCornerShape(3.dp))
                                .background(if (idx == 0) cs.primary.copy(alpha = 0.7f) else cs.secondaryContainer),
                        )
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .height(4.dp)
                                .clip(CircleShape)
                                .background(cs.onSurface.copy(alpha = if (idx == 0) 0.55f else 0.28f)),
                        )
                    }
                }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                    Box(modifier = Modifier.width(8.dp).height(2.5.dp).clip(CircleShape).background(cs.primary))
                    Spacer(Modifier.width(2.dp))
                    Box(modifier = Modifier.size(2.5.dp).clip(CircleShape).background(cs.onSurfaceVariant.copy(alpha = 0.35f)))
                }
            }
        }

        // Mini Bottom Floating Dock ([Tabs] [PlayBar] [Settings]) honoring showTabLabels!
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier = Modifier
                    .height(17.dp)
                    .clip(CircleShape)
                    .background(cs.surfaceContainerHigh)
                    .padding(horizontal = 3.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Row(
                    modifier = Modifier.clip(CircleShape).background(cs.secondaryContainer).padding(horizontal = 4.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    SonivaIcon(Ic.HOME, modifier = Modifier.size(7.dp), tint = cs.onSecondaryContainer)
                    if (showLabels) Text("ホーム", fontSize = 5.5.sp, fontWeight = FontWeight.Bold, color = cs.onSecondaryContainer)
                }
                SonivaIcon(Ic.SEARCH, modifier = Modifier.size(7.dp), tint = cs.onSurfaceVariant)
                SonivaIcon(Ic.LIBRARY_O, modifier = Modifier.size(7.dp), tint = cs.onSurfaceVariant)
            }

            Row(
                modifier = Modifier
                    .weight(1f)
                    .height(17.dp)
                    .clip(CircleShape)
                    .background(lerp(cs.surfaceContainerHigh, cs.primaryContainer, 0.28f))
                    .padding(horizontal = 3.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Box(modifier = Modifier.size(11.dp).clip(CircleShape).background(cs.primary))
                Box(modifier = Modifier.weight(1f).height(3.5.dp).clip(CircleShape).background(cs.onSurface.copy(alpha = 0.45f)))
            }

            Box(
                modifier = Modifier.size(17.dp).clip(CircleShape).background(cs.surfaceContainerHigh),
                contentAlignment = Alignment.Center,
            ) {
                SonivaIcon(Ic.SETTINGS, modifier = Modifier.size(8.dp), tint = cs.onSurfaceVariant)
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
        val artCorner = when {
            isSolidArt -> 0.dp
            PlayerTheme.isLeanArt(artTheme) -> 3.dp
            PlayerTheme.isEverythingArt(artTheme) -> 6.dp
            else -> 13.dp
        }
        val solidFeather by animateFloatAsState(if (isSolidArt) 1f else 0f, M3.spatialDefault(), label = "pvSolF")

        val shape = RoundedCornerShape(18.dp)
        val mod = if (landscape) {
            Modifier.fillMaxSize()
        } else {
            Modifier.fillMaxHeight().aspectRatio(0.58f)
        }

        Box(
            modifier = mod
                .shadow(8.dp, shape)
                .clip(shape)
                .background(lerp(cs.surface, cs.primaryContainer, 0.24f))
                .border(1.dp, cs.outlineVariant.copy(alpha = 0.42f), shape),
        ) {
            if ((DesktopMaterialThemeState.blurEnabled || isSolidArt) && blurBmp != null) {
                Image(
                    bitmap = blurBmp,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize().graphicsLayer { alpha = if (isSolidArt) 0.88f else 0.68f },
                )
            }
            Box(
                modifier = Modifier.fillMaxSize().background(
                    Brush.verticalGradient(
                        listOf(
                            lerp(cs.surface, cs.primaryContainer, 0.34f).copy(alpha = if (DesktopMaterialThemeState.blurEnabled) 0.48f else 0.94f),
                            lerp(cs.surfaceContainerLowest, cs.primaryContainer, 0.16f).copy(alpha = 0.92f),
                        ),
                    ),
                ),
            )

            if (Prefs.spectrumEnabled) {
                PlayerBackdropSpectrum(
                    accentColor = cs.primary,
                    isPlaying = true,
                    syntheticPreview = !playerUi.isPlaying,
                    modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().fillMaxHeight(0.52f),
                )
            }

            if (landscape) {
                // 50% | 50% Landscape Now Playing Replica
                Row(
                    modifier = Modifier.fillMaxSize().padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Box(
                        modifier = Modifier.weight(0.5f).fillMaxHeight(),
                        contentAlignment = Alignment.Center,
                    ) {
                        SonivaArtwork(
                            url = playerUi.current?.thumb,
                            modifier = Modifier
                                .fillMaxHeight(0.84f)
                                .aspectRatio(1f)
                                .fourSidedFeatherMask(strength = solidFeather, horizontalSpanFrac = 0.15f, verticalSpanFrac = 0.15f),
                            cornerRadius = artCorner,
                            placeholderIcon = Ic.ALBUM,
                            fetchSizePx = 220,
                        )
                    }
                    Column(
                        modifier = Modifier.weight(0.5f),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = playerUi.current?.title ?: "新宝島",
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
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
                    SonivaArtwork(
                        url = playerUi.current?.thumb,
                        modifier = Modifier
                            .fillMaxWidth(0.86f)
                            .aspectRatio(1f)
                            .fourSidedFeatherMask(strength = solidFeather, horizontalSpanFrac = 0.14f, verticalSpanFrac = 0.16f),
                        cornerRadius = artCorner,
                        placeholderIcon = Ic.ALBUM,
                        fetchSizePx = 220,
                    )
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        Text(
                            text = playerUi.current?.title ?: "新宝島",
                            fontSize = 9.5.sp,
                            fontWeight = FontWeight.Bold,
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

@Composable
private fun MiniSeekPreviewCanvas(ctrlTheme: Int) {
    val cs = MaterialTheme.colorScheme
    val showWave = Prefs.seekWaveform
    val wavePos = Prefs.seekWaveformPos
    val activeCol = cs.primary
    val trackCol = cs.onSurface.copy(alpha = 0.20f)
    val isLean = PlayerTheme.isLeanCtrl(ctrlTheme)
    val isEv = PlayerTheme.isEverythingCtrl(ctrlTheme)
    val isSolid = PlayerTheme.isSolidCtrl(ctrlTheme)

    Canvas(modifier = Modifier.fillMaxWidth().height(16.dp)) {
        val cy = size.height * 0.5f
        val w = size.width.coerceAtLeast(1f)
        val progX = w * 0.44f
        if (showWave) {
            val n = 22
            val pitch = w / n
            val bw = (pitch * 0.58f).coerceAtLeast(1.2f)
            val maxAmp = size.height * 0.44f
            for (i in 0 until n) {
                val bx = (i + 0.5f) * pitch
                val amp = (0.24f + 0.72f * abs(sin(i * 0.45f))) * maxAmp
                val topY = if (wavePos == WaveformPos.LOWER) cy else cy - amp
                val botY = if (wavePos == WaveformPos.UPPER) cy else cy + amp
                drawRoundRect(
                    color = if (bx <= progX) activeCol else trackCol,
                    topLeft = Offset(bx - bw * 0.5f, topY),
                    size = Size(bw, (botY - topY).coerceAtLeast(1.5f)),
                    cornerRadius = CornerRadius(bw, bw),
                )
            }
        } else {
            val th = when {
                isSolid -> 3.5f
                isLean -> 1.3f
                else -> 2.4f
            }
            drawRoundRect(trackCol, Offset(progX + 3f, cy - th * 0.5f), Size((w - progX - 3f).coerceAtLeast(1f), th), CornerRadius(th, th))
            drawRoundRect(activeCol, Offset(0f, cy - th * 0.5f), Size(progX.coerceAtLeast(th), th), CornerRadius(th, th))
        }
        when {
            isEv -> drawCircle(Color(Scheme.NOTHING_RED), radius = 3.2f, center = Offset(progX, cy))
            isLean -> drawRect(activeCol, Offset(progX - 0.8f, 2f), Size(1.6f, size.height - 4f))
            !isSolid -> drawRoundRect(activeCol, Offset(progX - 1.3f, cy - 5.5f), Size(2.6f, 11f), CornerRadius(2f, 2f))
        }
    }
}

@Composable
private fun MiniTransportPreviewRow(ctrlTheme: Int) {
    val cs = MaterialTheme.colorScheme
    val isLean = PlayerTheme.isLeanCtrl(ctrlTheme)
    val isSolid = PlayerTheme.isSolidCtrl(ctrlTheme)
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SonivaIcon(Ic.PREV, modifier = Modifier.size(11.dp), tint = cs.onSurface)
        Spacer(Modifier.width(8.dp))
        Box(
            modifier = Modifier
                .size(20.dp)
                .clip(CircleShape)
                .then(
                    when {
                        isLean -> Modifier.border(1.dp, cs.onSurface, CircleShape)
                        isSolid -> Modifier.background(cs.onSurface.copy(alpha = 0.16f))
                        else -> Modifier.background(cs.primary)
                    },
                ),
            contentAlignment = Alignment.Center,
        ) {
            SonivaIcon(
                Ic.PAUSE,
                modifier = Modifier.size(10.dp),
                tint = if (isLean || isSolid) cs.onSurface else cs.onPrimary,
            )
        }
        Spacer(Modifier.width(8.dp))
        SonivaIcon(Ic.NEXT, modifier = Modifier.size(11.dp), tint = cs.onSurface)
    }
}
