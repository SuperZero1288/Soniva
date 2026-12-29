package app.soniva.desktop.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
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
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import androidx.compose.ui.unit.sp
import app.soniva.PlayerTheme
import app.soniva.Prefs
import app.soniva.ServicePolicy
import app.soniva.SonivaRuntime
import app.soniva.SpectrumParams
import app.soniva.desktop.DesktopAudioOutputs
import app.soniva.desktop.DesktopBootstrap
import app.soniva.model.CamelotKey
import app.soniva.model.Shelf
import app.soniva.model.Song
import app.soniva.model.TrackSource
import app.soniva.net.BpmSource
import app.soniva.net.LocalLyricsStore
import app.soniva.net.LyricsProvider
import app.soniva.net.SoundCloud
import app.soniva.net.YTM
import app.soniva.player.EqPresets
import app.soniva.player.LocalTrackMeta
import app.soniva.player.PState
import app.soniva.player.Player
import app.soniva.player.Repeat
import app.soniva.player.SpectrumMath
import app.soniva.player.SpectrumTap
import app.soniva.ui.ColorMath
import app.soniva.ui.Ic
import app.soniva.ui.Scheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.awt.Desktop
import java.awt.FileDialog
import java.awt.Frame
import java.awt.Toolkit
import java.awt.datatransfer.StringSelection
import java.io.File
import java.net.URI
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

private enum class ChipPopupKind { OUTPUT, BPM }

/**
 * Pure-Kotlin 7-part shared-element coordinate interpolator (`PlayerView.applyMorphLayout` port):
 *  - Ensures every element of `再生バー` (`Shell`, `Artwork`, `Title`, `Artist`, `Progress/Seekbar`, `Prev`, `Play/Pause`, `Next`)
 *    physically flies and morphs into its exact resting seat in `再生画面` with zero duplicate crossfade!
 *  - Applies natural `sin(p * PI)` transport arc and mid-flight jacket-edge clearance so text never collides with growing art,
 *    while preserving exact endpoint identity at `p = 0f` and `p = 1f`.
 */
object DesktopPlayerMorphMath {
    data class SharedRects(
        val shell: Rect,
        val art: Rect,
        val title: Rect,
        val artist: Rect,
        val seek: Rect,
        val prev: Rect,
        val play: Rect,
        val next: Rect,
    )

    fun compute(
        p: Float,
        barShell: Rect,
        barArt: Rect,
        barTitle: Rect,
        barArtist: Rect,
        barProg: Rect,
        barPrev: Rect,
        barPlay: Rect,
        barNext: Rect,
        fullShell: Rect,
        fullArt: Rect,
        fullTitle: Rect,
        fullArtist: Rect,
        fullSeek: Rect,
        fullPrev: Rect,
        fullPlay: Rect,
        fullNext: Rect,
        arcLiftPx: Float,
        clearanceGapPx: Float,
    ): SharedRects {
        val shell = lerpRect(barShell, fullShell, p)
        val art = lerpRect(barArt, fullArt, p)
        val seek = lerpRect(barProg, fullSeek, p)

        val tc = p.coerceIn(0f, 1f)
        val arc = -sin(tc * PI).toFloat() * arcLiftPx
        val prev = lerpRect(barPrev, fullPrev, p).translate(0f, arc * 0.82f)
        val play = lerpRect(barPlay, fullPlay, p).translate(0f, arc)
        val next = lerpRect(barNext, fullNext, p).translate(0f, arc * 0.82f)

        val rawTitle = lerpRect(barTitle, fullTitle, p)
        val rawArtist = lerpRect(barArtist, fullArtist, p)
        val textBandTop = minOf(rawTitle.top, rawArtist.top)
        val textBandBottom = maxOf(rawTitle.bottom, rawArtist.bottom)
        val verticalOverlap = minOf(art.bottom, textBandBottom) - maxOf(art.top, textBandTop)

        val midWeight = sin(tc * PI).toFloat()
        val titleBump = if (verticalOverlap > 0f) {
            ((art.right + clearanceGapPx) - rawTitle.left).coerceAtLeast(0f) * midWeight
        } else 0f
        val artistBump = if (verticalOverlap > 0f) {
            ((art.right + clearanceGapPx) - rawArtist.left).coerceAtLeast(0f) * midWeight
        } else 0f

        val safeTitleLeft = rawTitle.left + titleBump
        val safeTitleRight = maxOf(rawTitle.right + titleBump * (1f - tc), safeTitleLeft + 48f)
        val safeArtistLeft = rawArtist.left + artistBump
        val safeArtistRight = maxOf(rawArtist.right + artistBump * (1f - tc), safeArtistLeft + 48f)

        return SharedRects(
            shell = shell,
            art = art,
            title = Rect(safeTitleLeft, rawTitle.top, safeTitleRight, rawTitle.bottom),
            artist = Rect(safeArtistLeft, rawArtist.top, safeArtistRight, rawArtist.bottom),
            seek = seek,
            prev = prev,
            play = play,
            next = next,
        )
    }
}

/**
 * Horizontal click-drag / swipe math for skipping tracks directly on the Now Playing jacket
 * (ported from Mobile `PlayerView.JacketSwipeMath`).
 */
object DesktopJacketSwipeMath {
    data class Pose(
        val translationX: Float,
        val rotationDeg: Float,
        val scale: Float,
        val alpha: Float,
    )

    fun shouldCommitSkip(dragDx: Float, jacketWidthPx: Float): Int {
        val threshold = (jacketWidthPx * 0.19f).coerceAtLeast(48f)
        return when {
            dragDx <= -threshold -> 1  // swipe left -> Next track
            dragDx >= threshold -> -1  // swipe right -> Previous track
            else -> 0
        }
    }

    fun dragPose(dragDx: Float, jacketWidthPx: Float, tiltEnabled: Boolean): Pose {
        val w = jacketWidthPx.coerceAtLeast(1f)
        val norm = (dragDx / w).coerceIn(-1.25f, 1.25f)
        val absN = abs(norm).coerceIn(0f, 1f)
        return Pose(
            translationX = dragDx * 0.86f,
            rotationDeg = if (tiltEnabled) norm * 5.5f else 0f,
            scale = 1f - 0.055f * absN,
            alpha = 1f - 0.28f * absN,
        )
    }
}

private class FullPlayerMeasuredRects {
    var jacket by mutableStateOf(Rect.Zero)
    var title by mutableStateOf(Rect.Zero)
    var artist by mutableStateOf(Rect.Zero)
    var seek by mutableStateOf(Rect.Zero)
    var prev by mutableStateOf(Rect.Zero)
    var play by mutableStateOf(Rect.Zero)
    var next by mutableStateOf(Rect.Zero)
}

/**
 * Seamless Shared-Element Morph Layer between `再生バー` (bottom play bar) and Full Now Playing Screen:
 *  - Driven continuously by [expandP] in `0f..1f` (`M3.liquid()` on open, `M3.spatialDefault()` on close).
 *  - Interpolates shell bounds & corner radius from `stageGeo.playBarRect` -> full window `(0, 0, winW, winH)`
 *    so the Full Player backdrop bathes 100% of the window right behind the transparent top titlebar (`y = 0`).
 *  - Flies the single shared Artwork from `stageGeo.playBarArtRect` (40dp circle) into the target jacket rect.
 *  - Landscape (`width >= height`): Exact 50% | 50% vertical split — full 1:1 jacket always fills the left half,
 *    controls (& inline Queue/Lyrics/Related stage) always occupy the right half!
 *  - Portrait (`height > width`): Mobile Portrait `PlayerView` layout (including `50dp` top-left header morph when
 *    Queue/Lyrics/Related opens while Seekbar & Transport stay stationary at the bottom).
 *  - Pause & Seekbar Scrubbing shrink the jacket (`1.000f -> 0.925f`) + dim backdrop (`0.30f`) with live timestamps & BPM!
 *  - Output & BPM chips open via Mobile `ChipMorphPopup` container-transform animation!
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun MobilePlayerMorphLayer(
    playerUi: SonivaPlayerUiState,
    stageGeo: DesktopStageGeometry,
    expandP: Float,
    isMaximized: Boolean,
    snack: SonivaSnackController,
    onCollapse: () -> Unit,
    onBrowseAndCollapse: (BrowseRoute) -> Unit,
    onOpenEqualizerSettings: () -> Unit,
) {
    val p = expandP.coerceIn(0f, 1f)
    if (p <= 0.001f) return

    val _rev = DesktopMaterialThemeState.prefsRev
    val appCs = MaterialTheme.colorScheme
    val appTw = LocalAppThemeWeights.current
    val appDark = DesktopMaterialThemeState.isDark()
    val restingBarTint = when {
        appTw.everything > 0.5f -> appCs.surfaceContainer.copy(alpha = 0.96f)
        appTw.graphite > 0.5f -> if (appDark) Color(0xFF151517) else Color(0xFFF0F0F2)
        appTw.solid > 0.5f -> if (appDark) Color(0xFF1C1C20) else Color(0xFFF6F6FA)
        else -> lerp(appCs.surfaceContainerHigh, appCs.primaryContainer, if (appDark) 0.30f else 0.18f)
    }
    val restingBarCorner = if (appTw.graphite > 0.5f) 20.dp else 29.dp
    val restingArtCorner = if (appTw.graphite > 0.5f || appTw.solid > 0.5f) 10.dp else 20.dp
    val restingPlayBg = when {
        appTw.everything > 0.5f -> Color(Scheme.NOTHING_RED)
        appTw.solid > 0.5f -> Color.Transparent
        else -> appCs.primary
    }
    val restingPlayFg = when {
        appTw.everything > 0.5f -> Color.White
        appTw.solid > 0.5f -> appCs.onSurface
        else -> appCs.onPrimary
    }
    val restingPlayCorner = if (appTw.graphite > 0.5f) 11.dp else 18.dp

    SonivaPlayerTheme {
        val cs = MaterialTheme.colorScheme
        val song = playerUi.current
        if (song == null) {
            LaunchedEffect(Unit) { onCollapse() }
            return@SonivaPlayerTheme
        }

        val density = LocalDensity.current
        val scope = rememberCoroutineScope()
        val isDarkStage = DesktopMaterialThemeState.currentPlayerScheme().dark

        // 0 = closed, 1 = 次に再生, 2 = 歌詞, 3 = 関連
        var stageTab by remember { mutableStateOf(0) }
        var activeChipPopup by remember { mutableStateOf<ChipPopupKind?>(null) }
        var lastChipPopup by remember { mutableStateOf(ChipPopupKind.OUTPUT) }
        if (activeChipPopup != null) lastChipPopup = activeChipPopup!!

        var outputChipRect by remember { mutableStateOf(Rect.Zero) }
        var bpmChipRect by remember { mutableStateOf(Rect.Zero) }
        val fullRects = remember { FullPlayerMeasuredRects() }

        // Non-global theme switch micro-animations (Player Jacket & Control themes)
        val artFxAnim = remember { Animatable(1f) }
        var seenArtFxToken by remember { mutableStateOf(DesktopMaterialThemeState.playerArtFxToken) }
        LaunchedEffect(DesktopMaterialThemeState.playerArtFxToken) {
            if (DesktopMaterialThemeState.playerArtFxToken != seenArtFxToken) {
                seenArtFxToken = DesktopMaterialThemeState.playerArtFxToken
                artFxAnim.snapTo(0f)
                artFxAnim.animateTo(1f, M3.spatialDefault())
            }
        }
        val ctrlFxAnim = remember { Animatable(1f) }
        var seenCtrlFxToken by remember { mutableStateOf(DesktopMaterialThemeState.playerCtrlFxToken) }
        LaunchedEffect(DesktopMaterialThemeState.playerCtrlFxToken) {
            if (DesktopMaterialThemeState.playerCtrlFxToken != seenCtrlFxToken) {
                seenCtrlFxToken = DesktopMaterialThemeState.playerCtrlFxToken
                ctrlFxAnim.snapTo(0f)
                ctrlFxAnim.animateTo(1f, M3.spatialFast())
            }
        }
        val ctrlPulseScale = if (ctrlFxAnim.value < 0.99f) {
            1f - 0.065f * sin(ctrlFxAnim.value.coerceIn(0f, 1f) * PI).toFloat()
        } else 1f

        // Interactive mouse click-drag horizontal swipe on Jacket + track-change directional glide
        var isSwipingJacket by remember { mutableStateOf(false) }
        var swipeDragDx by remember { mutableStateOf(0f) }
        val swipeSettleAnim = remember { Animatable(0f) }

        // Track-change directional glide animation (`JacketSwipeMath` port)
        var lastSeenVideoId by remember { mutableStateOf(song.videoId) }
        var lastSeenQueueIdx by remember { mutableStateOf(playerUi.queueIndex) }
        var trackSlideDir by remember { mutableStateOf(1f) }
        val trackChangeAnim = remember { Animatable(0f) }
        LaunchedEffect(song.videoId) {
            if (song.videoId != lastSeenVideoId) {
                trackSlideDir = if (playerUi.queueIndex >= lastSeenQueueIdx) 1f else -1f
                lastSeenVideoId = song.videoId
                lastSeenQueueIdx = playerUi.queueIndex
                trackChangeAnim.snapTo(1f)
                trackChangeAnim.animateTo(0f, M3.spatialDefault())
            } else {
                lastSeenQueueIdx = playerUi.queueIndex
            }
        }

        var showQuickEqSheet by remember { mutableStateOf(false) }
        var showLyricsOptsSheet by remember { mutableStateOf(false) }
        var showMoreSheet by remember { mutableStateOf(false) }
        var seekFlashText by remember { mutableStateOf<String?>(null) }
        var scrubPosMs by remember { mutableStateOf<Long?>(null) }

        // Close popups/sheets cleanly when collapsing the player
        LaunchedEffect(p < 0.65f) {
            if (p < 0.65f) {
                activeChipPopup = null
                showQuickEqSheet = false
                showLyricsOptsSheet = false
                showMoreSheet = false
            }
        }

        var blurBmp by remember { mutableStateOf<ImageBitmap?>(null) }
        LaunchedEffect(song.thumb) {
            Player.ensureLyrics()
            DesktopArtCache.loadBlurredBackdropAsync(song.thumb) { loaded ->
                if (loaded != null || song.thumb.isNullOrBlank()) blurBmp = loaded
            }
        }
        LaunchedEffect(seekFlashText) {
            if (seekFlashText != null) {
                delay(750L)
                seekFlashText = null
            }
        }

        // Pause, active seekbar scrubbing, OR active jacket swipe shrinks jacket 1.000 -> 0.925 and dims backdrop!
        val shouldShrinkJacket = (!playerUi.isPlaying || scrubPosMs != null || isSwipingJacket) &&
            !(stageTab != 0 && fullRects.jacket.width < with(density) { 90.dp.toPx() })
        val pauseDimP by animateFloatAsState(
            targetValue = if (shouldShrinkJacket) 1f else 0f,
            animationSpec = M3.spatialDefault(),
            label = "pauseScrubSpring",
        )
        val jacketScale = 1f - 0.075f * (pauseDimP * p)
        val displayPosMs = scrubPosMs ?: playerUi.positionMs

        // Now Playing always renders its blurred artwork atmosphere (Material Blur applies to UI chrome, not here!)
        val blurAlpha by animateFloatAsState(
            targetValue = if (blurBmp != null) (if (isDarkStage) 0.78f else 0.36f) else 0f,
            animationSpec = tween(320),
            label = "plBlurA",
        )

        val artTheme = DesktopMaterialThemeState.playerArtTheme
        val ctrlTheme = DesktopMaterialThemeState.playerCtrlTheme
        val isSolidJacket = PlayerTheme.isSolidArt(artTheme)
        val isLeanJacket = PlayerTheme.isLeanArt(artTheme)
        val isEvJacket = PlayerTheme.isEverythingArt(artTheme)
        val isEvCtrl = PlayerTheme.isEverythingCtrl(ctrlTheme)
        val isEvStage = isEvJacket || isEvCtrl
        val solidFeatherStrength by animateFloatAsState(
            targetValue = if (isSolidJacket) 1f else 0f,
            animationSpec = M3.spatialDefault(),
            label = "solidFeather",
        )
        val baseArtCorner = when {
            isSolidJacket -> 0.dp
            isLeanJacket -> 0.dp
            isEvJacket -> 16.dp
            else -> M3.XL // Material 28.dp
        }
        val liked = song.videoId in playerUi.likedIds

        fun importLrcForCurrent() {
            val fd = FileDialog(null as Frame?, "ローカル歌詞 (.lrc / .txt) を選択", FileDialog.LOAD).apply { isVisible = true }
            if (fd.file != null && fd.directory != null) {
                val saved = LocalLyricsStore.save(song.videoId, File(fd.directory, fd.file).readBytes())
                if (saved != null) {
                    Player.reloadCurrentLyrics()
                    playerUi.syncFromPlayer()
                    snack.show("ローカル歌詞を適用しました")
                } else snack.show("歌詞ファイルを読み込めませんでした")
            }
        }

        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val winW = constraints.maxWidth.toFloat().coerceAtLeast(1f)
            val winH = constraints.maxHeight.toFloat().coerceAtLeast(1f)
            val isPortrait = maxHeight > maxWidth

            val fallbackBarW = min(with(density) { 332.dp.toPx() }, winW * 0.5f)
            val fallbackBarH = with(density) { 58.dp.toPx() }
            val fallbackBarBottom = winH - with(density) { 14.dp.toPx() }
            val startBarRect = if (!stageGeo.playBarRect.isEmpty) {
                stageGeo.playBarRect
            } else {
                Rect(
                    left = (winW - fallbackBarW) * 0.5f,
                    top = fallbackBarBottom - fallbackBarH,
                    right = (winW + fallbackBarW) * 0.5f,
                    bottom = fallbackBarBottom,
                )
            }
            val startArtRect = if (!stageGeo.playBarArtRect.isEmpty) {
                stageGeo.playBarArtRect
            } else {
                val aSz = with(density) { 40.dp.toPx() }
                val aLeft = startBarRect.left + with(density) { 9.dp.toPx() }
                val aTop = startBarRect.center.y - aSz * 0.5f
                Rect(aLeft, aTop, aLeft + aSz, aTop + aSz)
            }
            val startPlayRect = if (!stageGeo.playBarPlayRect.isEmpty) {
                stageGeo.playBarPlayRect
            } else {
                val sz = with(density) { 36.dp.toPx() }
                val right = startBarRect.right - with(density) { 41.dp.toPx() }
                Rect(right - sz, startBarRect.center.y - sz * 0.5f, right, startBarRect.center.y + sz * 0.5f)
            }
            val startPrevRect = if (!stageGeo.playBarPrevRect.isEmpty) {
                stageGeo.playBarPrevRect
            } else {
                val sz = with(density) { 30.dp.toPx() }
                val right = startPlayRect.left - with(density) { 2.dp.toPx() }
                Rect(right - sz, startBarRect.center.y - sz * 0.5f, right, startBarRect.center.y + sz * 0.5f)
            }
            val startNextRect = if (!stageGeo.playBarNextRect.isEmpty) {
                stageGeo.playBarNextRect
            } else {
                val sz = with(density) { 30.dp.toPx() }
                val left = startPlayRect.right + with(density) { 2.dp.toPx() }
                Rect(left, startBarRect.center.y - sz * 0.5f, left + sz, startBarRect.center.y + sz * 0.5f)
            }
            val startTitleRect = if (!stageGeo.playBarTitleRect.isEmpty) {
                stageGeo.playBarTitleRect
            } else {
                val l = startArtRect.right + with(density) { 10.dp.toPx() }
                val r = (startPrevRect.left - with(density) { 8.dp.toPx() }).coerceAtLeast(l + 48f)
                Rect(l, startBarRect.center.y - with(density) { 15.dp.toPx() }, r, startBarRect.center.y + with(density) { 2.dp.toPx() })
            }
            val startArtistRect = if (!stageGeo.playBarArtistRect.isEmpty) {
                stageGeo.playBarArtistRect
            } else {
                Rect(startTitleRect.left, startTitleRect.bottom, startTitleRect.right, startTitleRect.bottom + with(density) { 15.dp.toPx() })
            }
            val startProgRect = if (!stageGeo.playBarProgressRect.isEmpty) {
                stageGeo.playBarProgressRect
            } else {
                val ins = with(density) { 20.dp.toPx() }
                Rect(startBarRect.left + ins, startBarRect.bottom - 5f, startBarRect.right - ins, startBarRect.bottom - 2f)
            }

            val fullWindowRect = Rect(0f, 0f, winW, winH)
            val fallbackDestArt = run {
                val side = min(winW * 0.42f, winH * 0.62f)
                val cx = if (isPortrait) winW * 0.5f else winW * 0.25f
                val cy = if (isPortrait) winH * 0.34f else winH * 0.47f
                Rect(cx - side * 0.5f, cy - side * 0.5f, cx + side * 0.5f, cy + side * 0.5f)
            }
            val destArtRaw = if (!fullRects.jacket.isEmpty) fullRects.jacket else fallbackDestArt
            val destArtScaled = scaleRectAroundCenter(destArtRaw, jacketScale)
            val destTitle = if (!fullRects.title.isEmpty) fullRects.title else Rect(winW * 0.52f, winH * 0.40f, winW * 0.85f, winH * 0.45f)
            val destArtist = if (!fullRects.artist.isEmpty) fullRects.artist else Rect(destTitle.left, destTitle.bottom + 4f, destTitle.right, destTitle.bottom + 26f)
            val destSeek = if (!fullRects.seek.isEmpty) fullRects.seek else Rect(winW * 0.52f, winH * 0.55f, winW * 0.94f, winH * 0.60f)
            val destPlay = if (!fullRects.play.isEmpty) fullRects.play else Rect(winW * 0.70f, winH * 0.65f, winW * 0.70f + 68f, winH * 0.65f + 68f)
            val destPrev = if (!fullRects.prev.isEmpty) fullRects.prev else Rect(destPlay.left - 66f, destPlay.center.y - 25f, destPlay.left - 16f, destPlay.center.y + 25f)
            val destNext = if (!fullRects.next.isEmpty) fullRects.next else Rect(destPlay.right + 16f, destPlay.center.y - 25f, destPlay.right + 66f, destPlay.center.y + 25f)

            val shared = DesktopPlayerMorphMath.compute(
                p = p,
                barShell = startBarRect,
                barArt = startArtRect,
                barTitle = startTitleRect,
                barArtist = startArtistRect,
                barProg = startProgRect,
                barPrev = startPrevRect,
                barPlay = startPlayRect,
                barNext = startNextRect,
                fullShell = fullWindowRect,
                fullArt = destArtScaled,
                fullTitle = destTitle,
                fullArtist = destArtist,
                fullSeek = destSeek,
                fullPrev = destPrev,
                fullPlay = destPlay,
                fullNext = destNext,
                arcLiftPx = with(density) { 14.dp.toPx() },
                clearanceGapPx = with(density) { 14.dp.toPx() },
            )

            val tc = p.coerceIn(0f, 1f)
            // Single persistent 7-part shared layer stays mounted across ALL p in 0..1 (ZERO end-of-animation swap!)
            val settled = false
            val interactiveFull = p >= 0.86f
            val extrasAlpha = ((tc - 0.36f) / 0.64f).coerceIn(0f, 1f)
            val extrasSlidePx = (1f - extrasAlpha) * with(density) { 12.dp.toPx() }
            val shellRect = shared.shell
            val targetWinCorner = if (isMaximized) 0.dp else M3.XL
            val shellCorner = lerp(restingBarCorner, targetWinCorner, tc)

            val shellLeftDp = with(density) { shellRect.left.toDp() }
            val shellTopDp = with(density) { shellRect.top.toDp() }
            val shellWDp = with(density) { shellRect.width.coerceAtLeast(1f).toDp() }
            val shellHDp = with(density) { shellRect.height.coerceAtLeast(1f).toDp() }

            // 1) Morphing Container Shell (expands from 再生バー bounds to 100% of window including y=0 titlebar!)
            val stageBaseBg = if (isEvStage) {
                cs.surface
            } else {
                lerp(cs.surface, cs.primaryContainer, if (isDarkStage) 0.22f else 0.16f)
            }
            Box(
                modifier = Modifier
                    .offset(x = shellLeftDp, y = shellTopDp)
                    .size(width = shellWDp, height = shellHDp)
                    .clip(RoundedCornerShape(shellCorner))
                    .background(lerp(restingBarTint, stageBaseBg, tc))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        enabled = p > 0.05f,
                        onClick = {},
                    ),
            ) {
                if (isEvStage) {
                    // Nothing OS Industrial Dot-Matrix Backdrop (adapts cleanly to both Light & Dark mode!)
                    val dotBrush = rememberEverythingDotBrush(
                        dotColor = cs.onSurface.copy(alpha = (if (isDarkStage) 0.12f else 0.10f) * tc),
                        stepDp = 20.dp,
                        radiusDp = 0.9.dp,
                    )
                    Box(modifier = Modifier.fillMaxSize().background(dotBrush))
                } else {
                    // Blurred Artwork Backdrop (always active in Now Playing!) + Light/Dark-Aware 3-Stop Vertical Scrim
                    Crossfade(
                        targetState = blurBmp,
                        animationSpec = tween(360),
                        label = "plBlurCrossfade",
                    ) { bmp ->
                        val baseA = if (isSolidJacket) (if (isDarkStage) 0.94f else 0.56f) else blurAlpha
                        val effBlurA = baseA * tc
                        if (bmp != null && effBlurA > 0.01f) {
                            Image(
                                bitmap = bmp,
                                contentDescription = null,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize().graphicsLayer { alpha = effBlurA },
                            )
                        }
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer { alpha = tc }
                            .background(
                                Brush.verticalGradient(
                                    0.00f to lerp(cs.surface, cs.primaryContainer, if (isDarkStage) 0.36f else 0.24f)
                                        .copy(alpha = if (isSolidJacket) (if (isDarkStage) 0.28f else 0.54f) else (if (isDarkStage) 0.48f else 0.68f)),
                                    0.52f to lerp(cs.surface, cs.primaryContainer, if (isDarkStage) 0.24f else 0.16f)
                                        .copy(alpha = if (isSolidJacket) (if (isDarkStage) 0.52f else 0.72f) else (if (isDarkStage) 0.72f else 0.84f)),
                                    1.00f to lerp(cs.surfaceContainerLowest, cs.primaryContainer, if (isDarkStage) 0.16f else 0.12f)
                                        .copy(alpha = if (isSolidJacket) (if (isDarkStage) 0.86f else 0.90f) else 0.94f),
                                ),
                            ),
                    )
                }
                if (stageTab != 0 && p > 0.2f) {
                    val drawerScrimCol = if (isDarkStage) Color.Black else cs.surface
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer { alpha = tc }
                            .background(
                                Brush.verticalGradient(
                                    0.25f to Color.Transparent,
                                    0.75f to drawerScrimCol.copy(alpha = if (isDarkStage) 0.32f else 0.38f),
                                    1.00f to drawerScrimCol.copy(alpha = if (isDarkStage) 0.62f else 0.70f),
                                ),
                            ),
                    )
                }
                val dimVeil = (if (isDarkStage) 0.30f else 0.11f) * pauseDimP * tc
                if (dimVeil > 0.004f) {
                    Box(modifier = Modifier.fillMaxSize().background(Color.Black.copy(alpha = dimVeil)))
                }

                // Live Real-time Audio Spectrum Backdrop (PC-dense!)
                if (DesktopMaterialThemeState.spectrumEnabled && p > 0.15f) {
                    PlayerBackdropSpectrum(
                        accentColor = if (isEvCtrl) cs.onSurface else cs.primary,
                        isPlaying = playerUi.isPlaying,
                        dotMatrixMode = isEvCtrl,
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .fillMaxHeight(0.58f)
                            .graphicsLayer { alpha = tc },
                    )
                }
            }

            // 2) Full Player Foreground Layout (stationary resting coordinates from frame 1 so all 7 measured rects are exact!)
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    // Clear transparent 42dp top window chrome AND always-visible 86dp bottom dock!
                    .padding(
                        top = (SONIVA_TITLEBAR_HEIGHT_DP + 2).dp,
                        bottom = 86.dp,
                        start = if (isPortrait) 20.dp else 28.dp,
                        end = if (isPortrait) 20.dp else 32.dp,
                    ),
            ) {
                if (!isPortrait) {
                    LandscapeFiftyFiftyPlayerContent(
                        song = song,
                        playerUi = playerUi,
                        displayPosMs = displayPosMs,
                        liked = liked,
                        stageTab = stageTab,
                        artCorner = baseArtCorner,
                        solidFeather = solidFeatherStrength,
                        jacketScale = jacketScale,
                        settled = settled,
                        extrasAlpha = extrasAlpha,
                        extrasSlidePx = extrasSlidePx,
                        trackChangeP = trackChangeAnim.value,
                        trackSlideDir = trackSlideDir,
                        hideOutputChip = activeChipPopup == ChipPopupKind.OUTPUT,
                        hideBpmChip = activeChipPopup == ChipPopupKind.BPM,
                        seekFlashText = seekFlashText,
                        onSeekFlash = { seekFlashText = it },
                        onScrubChange = { scrubPosMs = it },
                        fullRects = fullRects,
                        onOutputChipPositioned = { outputChipRect = it },
                        onBpmChipPositioned = { bpmChipRect = it },
                        onOpenOutputPopup = { activeChipPopup = ChipPopupKind.OUTPUT },
                        onOpenBpmPopup = { activeChipPopup = ChipPopupKind.BPM },
                        onOpenEqOrLyricsOpts = { if (stageTab == 2) showLyricsOptsSheet = true else showQuickEqSheet = true },
                        onOpenMore = { showMoreSheet = true },
                        onToggleStage = { target -> stageTab = if (stageTab == target) 0 else target },
                        onImportLrc = ::importLrcForCurrent,
                        onCollapse = onCollapse,
                        onBrowseAndCollapse = onBrowseAndCollapse,
                        snack = snack,
                    )
                } else {
                    PortraitMobilePlayerContent(
                        song = song,
                        playerUi = playerUi,
                        displayPosMs = displayPosMs,
                        liked = liked,
                        stageTab = stageTab,
                        artCorner = baseArtCorner,
                        solidFeather = solidFeatherStrength,
                        jacketScale = jacketScale,
                        settled = settled,
                        extrasAlpha = extrasAlpha,
                        extrasSlidePx = extrasSlidePx,
                        trackChangeP = trackChangeAnim.value,
                        trackSlideDir = trackSlideDir,
                        hideOutputChip = activeChipPopup == ChipPopupKind.OUTPUT,
                        hideBpmChip = activeChipPopup == ChipPopupKind.BPM,
                        seekFlashText = seekFlashText,
                        onSeekFlash = { seekFlashText = it },
                        onScrubChange = { scrubPosMs = it },
                        fullRects = fullRects,
                        onOutputChipPositioned = { outputChipRect = it },
                        onBpmChipPositioned = { bpmChipRect = it },
                        onOpenOutputPopup = { activeChipPopup = ChipPopupKind.OUTPUT },
                        onOpenBpmPopup = { activeChipPopup = ChipPopupKind.BPM },
                        onOpenEqOrLyricsOpts = { if (stageTab == 2) showLyricsOptsSheet = true else showQuickEqSheet = true },
                        onOpenMore = { showMoreSheet = true },
                        onToggleStage = { target -> stageTab = if (stageTab == target) 0 else target },
                        onCloseStage = { stageTab = 0 },
                        onImportLrc = ::importLrcForCurrent,
                        onCollapse = onCollapse,
                        onBrowseAndCollapse = onBrowseAndCollapse,
                        snack = snack,
                    )
                }
            }

            // 3) Single Persistent 7-Part Shared Layer across ALL p in 0f..1f:
            //    Reuses the exact same 7 visual instances (Jacket, Title, Artist, Seekbar, Prev, Play/Pause, Next)
            //    with in-place 180px -> 720px artwork swap, mouse-drag jacket swipe, and ZERO end-of-animation snap!
            run {
                val stageOpen = stageTab != 0
                val isLeanCtrl = PlayerTheme.isLeanCtrl(ctrlTheme)
                val isSolidCtrl = PlayerTheme.isSolidCtrl(ctrlTheme)
                val isMatArt = !isSolidJacket && !isLeanJacket && !isEvJacket
                val endCorner = if (isPortrait && stageOpen) 10.dp else baseArtCorner
                val flyCorner = lerp(restingArtCorner, endCorner, tc)

                val totalDragDx = if (isSwipingJacket) swipeDragDx else swipeSettleAnim.value
                val swipePose = DesktopJacketSwipeMath.dragPose(
                    dragDx = totalDragDx * tc,
                    jacketWidthPx = shared.art.width.coerceAtLeast(80f),
                    tiltEnabled = isMatArt && !(isPortrait && stageOpen),
                )
                val trackSlidePx = with(density) { 22.dp.toPx() } * trackChangeAnim.value * trackSlideDir * tc
                val trackScale = 1f - 0.042f * trackChangeAnim.value * tc
                val trackTilt = if (isMatArt && !(isPortrait && stageOpen)) 1.5f * trackChangeAnim.value * trackSlideDir * tc else 0f

                // (a) Single Persistent Shared Jacket (morphs 40dp bar art <-> full themed jacket + swipe to skip!)
                Box(
                    modifier = Modifier
                        .offset { IntOffset(shared.art.left.roundToInt(), shared.art.top.roundToInt()) }
                        .size(
                            width = with(density) { shared.art.width.coerceAtLeast(1f).toDp() },
                            height = with(density) { shared.art.height.coerceAtLeast(1f).toDp() },
                        )
                        .graphicsLayer {
                            translationX = swipePose.translationX + trackSlidePx
                            rotationZ = swipePose.rotationDeg + trackTilt
                            scaleX = swipePose.scale * trackScale
                            scaleY = swipePose.scale * trackScale
                            alpha = (swipePose.alpha * (1f - 0.24f * trackChangeAnim.value * tc)).coerceIn(0.15f, 1f)
                        }
                        .then(
                            if (interactiveFull) {
                                Modifier
                                    .pointerHoverIcon(if (isPortrait && stageOpen) PointerIcon.Hand else PointerIcon.Default)
                                    .pointerInput(song.videoId, isPortrait, stageOpen) {
                                        detectTapGestures(
                                            onTap = {
                                                if (isPortrait && stageOpen) stageTab = 0
                                            },
                                            onDoubleTap = { pos ->
                                                if (!(isPortrait && stageOpen)) {
                                                    val stepSec = Prefs.seekStepSec
                                                    val stepMs = stepSec * 1000L
                                                    when {
                                                        pos.x < size.width * 0.35f -> {
                                                            Player.seekTo((Player.position - stepMs).coerceAtLeast(0L))
                                                            seekFlashText = "−${stepSec}秒"
                                                        }
                                                        pos.x > size.width * 0.65f -> {
                                                            Player.seekTo((Player.position + stepMs).coerceAtMost(Player.duration.coerceAtLeast(0L)))
                                                            seekFlashText = "+${stepSec}秒"
                                                        }
                                                    }
                                                }
                                            },
                                        )
                                    }
                                    .pointerInput(song.videoId, isPortrait, stageOpen) {
                                        if (isPortrait && stageOpen) return@pointerInput
                                        detectHorizontalDragGestures(
                                            onDragStart = {
                                                scope.launch { swipeSettleAnim.stop() }
                                                isSwipingJacket = true
                                                swipeDragDx = 0f
                                            },
                                            onHorizontalDrag = { change, dragAmount ->
                                                change.consume()
                                                swipeDragDx = (swipeDragDx + dragAmount).coerceIn(-size.width * 0.72f, size.width * 0.72f)
                                            },
                                            onDragEnd = {
                                                val endDx = swipeDragDx
                                                val skipDir = DesktopJacketSwipeMath.shouldCommitSkip(endDx, size.width.toFloat())
                                                isSwipingJacket = false
                                                swipeDragDx = 0f
                                                if (skipDir > 0) {
                                                    Player.next()
                                                } else if (skipDir < 0) {
                                                    Player.previous()
                                                } else {
                                                    scope.launch {
                                                        swipeSettleAnim.snapTo(endDx)
                                                        swipeSettleAnim.animateTo(0f, M3.spatialDefault())
                                                    }
                                                }
                                            },
                                            onDragCancel = {
                                                val endDx = swipeDragDx
                                                isSwipingJacket = false
                                                swipeDragDx = 0f
                                                scope.launch {
                                                    swipeSettleAnim.snapTo(endDx)
                                                    swipeSettleAnim.animateTo(0f, M3.spatialDefault())
                                                }
                                            },
                                        )
                                    }
                            } else Modifier,
                        ),
                ) {
                    ThemedPlayerJacketStage(
                        song = song,
                        playerUi = playerUi,
                        displayPosMs = displayPosMs,
                        artCorner = flyCorner,
                        solidFeather = if (isPortrait && stageOpen) 0f else solidFeatherStrength * tc,
                        morphProgress = if (isPortrait && stageOpen) 0f else tc,
                        artFxP = artFxAnim.value,
                        fetchFullRes = p > 0.12f,
                        seekFlashText = if (interactiveFull && !(isPortrait && stageOpen)) seekFlashText else null,
                    )
                }

                // (b) Single Persistent Shared Title & Artist
                val fullTitleSp = when {
                    isPortrait && stageOpen -> 17.5f
                    isPortrait -> 24f
                    stageOpen -> 18f
                    else -> 25f
                }
                val fullArtistSp = when {
                    isPortrait && stageOpen -> 13.5f
                    isPortrait -> 16f
                    stageOpen -> 13f
                    else -> 15.5f
                }
                val liveTitleSp = (13.5f + (fullTitleSp - 13.5f) * tc).sp
                val liveArtistSp = (11.5f + (fullArtistSp - 11.5f) * tc).sp
                val liveTitleCol = lerp(appCs.onSurface, cs.onSurface, tc)
                val liveArtistCol = if (playerUi.state == PState.ERROR) {
                    lerp(appCs.error, cs.error, tc)
                } else {
                    lerp(appCs.onSurfaceVariant, cs.onSurfaceVariant, tc)
                }
                val metaSlidePx = with(density) { 12.dp.toPx() } * trackChangeAnim.value * trackSlideDir * tc
                val metaAlpha = 1f - 0.30f * trackChangeAnim.value * tc

                Box(
                    modifier = Modifier
                        .offset { IntOffset((shared.title.left + metaSlidePx).roundToInt(), shared.title.top.roundToInt()) }
                        .width(with(density) { shared.title.width.coerceAtLeast(32f).toDp() })
                        .graphicsLayer { alpha = metaAlpha },
                ) {
                    SonivaDraggableMarqueeText(
                        text = song.title,
                        fontSize = liveTitleSp,
                        fontFamily = if (isEvCtrl && tc > 0.5f) SonivaFonts.mono else SonivaFonts.sans,
                        fontWeight = if (tc < 0.35f || isLeanCtrl) FontWeight.Medium else FontWeight.Bold,
                        color = liveTitleCol,
                        marqueeActive = interactiveFull,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                Box(
                    modifier = Modifier
                        .offset { IntOffset((shared.artist.left + metaSlidePx).roundToInt(), shared.artist.top.roundToInt()) }
                        .width(with(density) { shared.artist.width.coerceAtLeast(32f).toDp() })
                        .graphicsLayer { alpha = metaAlpha },
                ) {
                    PlayerSubtitleArtistLine(
                        song = song,
                        playerUi = playerUi,
                        fontSize = liveArtistSp,
                        colorOverride = liveArtistCol,
                        interactive = interactiveFull,
                        onBrowseAndCollapse = onBrowseAndCollapse,
                    )
                }

                // (c) Single Persistent Shared Progress Line <-> PC-Dense Wavy / Waveform Seekbar
                Box(
                    modifier = Modifier
                        .offset { IntOffset(shared.seek.left.roundToInt(), shared.seek.top.roundToInt()) }
                        .size(
                            width = with(density) { shared.seek.width.coerceAtLeast(8f).toDp() },
                            height = with(density) { shared.seek.height.coerceAtLeast(3f).toDp() },
                        ),
                ) {
                    SonivaWavySeekBar(
                        positionMs = playerUi.positionMs,
                        durationMs = playerUi.durationMs,
                        bufferedFraction = playerUi.bufferedFraction,
                        isPlaying = playerUi.isPlaying,
                        waveform = playerUi.currentWaveform,
                        showWaveform = DesktopMaterialThemeState.seekWaveform && !stageOpen && tc > 0.45f,
                        waveformPos = DesktopMaterialThemeState.seekWaveformPos,
                        ctrlTheme = ctrlTheme,
                        morphProgress = tc,
                        interactive = interactiveFull,
                        onSeekMs = { Player.seekTo(it) },
                        onScrubStateChange = { scrubPosMs = it },
                        modifier = Modifier.fillMaxSize(),
                    )
                }

                // (d) Single Persistent Shared Prev / Play-Pause / Next Transport Buttons
                val fullSkipBg = when {
                    isSolidCtrl || isLeanCtrl -> Color.Transparent
                    isEvCtrl -> cs.inverseSurface
                    else -> cs.secondaryContainer
                }
                val fullSkipFg = when {
                    isSolidCtrl || isLeanCtrl -> cs.onSurface
                    isEvCtrl -> cs.inverseOnSurface
                    else -> cs.onSecondaryContainer
                }
                val fullPlayBg = when {
                    isSolidCtrl || isLeanCtrl -> Color.Transparent
                    isEvCtrl -> Color(Scheme.NOTHING_RED)
                    else -> cs.primary
                }
                val fullPlayFg = when {
                    isEvCtrl -> Color.White
                    isSolidCtrl || isLeanCtrl -> cs.onSurface
                    else -> cs.onPrimary
                }
                val morphSkipBg = lerp(Color.Transparent, fullSkipBg, tc)
                val morphSkipFg = lerp(appCs.onSurface, fullSkipFg, tc)
                val morphPlayBg = lerp(restingPlayBg, fullPlayBg, tc)
                val morphPlayFg = lerp(restingPlayFg, fullPlayFg, tc)
                val leanRingAlpha = if (isLeanCtrl) 0.75f * tc else 0f

                SharedFlyingTransportUnit(
                    rect = shared.prev,
                    iconPath = Ic.PREV,
                    iconFrac = if (isSolidCtrl) 0.52f + 0.10f * tc else 0.50f,
                    bg = morphSkipBg,
                    fg = morphSkipFg,
                    corner = with(density) { (shared.prev.width * 0.5f).toDp() },
                    ringColor = cs.onSurface.copy(alpha = leanRingAlpha * 0.85f),
                    pulseScale = ctrlPulseScale,
                    onClick = if (interactiveFull) ({ Player.previous() }) else null,
                )
                val endPlayCorner = if (!isSolidCtrl && !isLeanCtrl && !isEvCtrl && playerUi.isPlaying) {
                    with(density) { (shared.play.width * 0.34f).toDp() }
                } else {
                    with(density) { (shared.play.width * 0.5f).toDp() }
                }
                SharedFlyingTransportUnit(
                    rect = shared.play,
                    iconPath = if (playerUi.isPlaying) Ic.PAUSE else Ic.PLAY,
                    iconFrac = if (isSolidCtrl) 0.56f + 0.10f * tc else 0.48f,
                    bg = morphPlayBg,
                    fg = morphPlayFg,
                    corner = lerp(restingPlayCorner, endPlayCorner, tc),
                    ringColor = cs.onSurface.copy(alpha = leanRingAlpha),
                    pulseScale = ctrlPulseScale,
                    animateIconSwap = true,
                    onClick = if (interactiveFull) ({ Player.toggle() }) else null,
                )
                SharedFlyingTransportUnit(
                    rect = shared.next,
                    iconPath = Ic.NEXT,
                    iconFrac = if (isSolidCtrl) 0.52f + 0.10f * tc else 0.50f,
                    bg = morphSkipBg,
                    fg = morphSkipFg,
                    corner = with(density) { (shared.next.width * 0.5f).toDp() },
                    ringColor = cs.onSurface.copy(alpha = leanRingAlpha * 0.85f),
                    pulseScale = ctrlPulseScale,
                    onClick = if (interactiveFull) ({ Player.next() }) else null,
                )
            }

            // 4) Mobile ChipMorphPopup Container-Transform Overlay (Output Device & BPM/Key Chips)
            PlayerChipMorphPopupOverlay(
                activeKind = activeChipPopup,
                retainedKind = lastChipPopup,
                outputAnchorRect = outputChipRect,
                bpmAnchorRect = bpmChipRect,
                winW = winW,
                winH = winH,
                playerUi = playerUi,
                displayPosMs = displayPosMs,
                onDismiss = { activeChipPopup = null },
                snack = snack,
            )

            // 5) Smooth Mobile Bottom Sheets for Quick Sound Effects, Lyrics Options, and Track More Actions
            SonivaBottomSheet(
                visible = showQuickEqSheet,
                onDismiss = { showQuickEqSheet = false },
                maxWidth = 480.dp,
            ) {
                var dseeOn by remember(showQuickEqSheet) { mutableStateOf(Prefs.dseeEnabled) }
                var dseeMode by remember(showQuickEqSheet) { mutableStateOf(Prefs.dseeMode) }
                var eqOn by remember(showQuickEqSheet) { mutableStateOf(Prefs.eqEnabled) }
                var eqPreset by remember(showQuickEqSheet) { mutableStateOf(Prefs.eqPreset) }
                Text("サウンドエフェクト", style = MaterialTheme.typography.titleLarge, color = cs.onSurface)
                Spacer(Modifier.height(14.dp))
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("DSEE 高音質補完", style = MaterialTheme.typography.titleSmall, color = cs.onSurface)
                        Text("圧縮音源の高域と空気感をリアルタイム復元", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                    }
                    M3Switch(checked = dseeOn, onCheckedChange = {
                        dseeOn = it; Prefs.dseeEnabled = it
                        val delayMs = Player.refreshAudioEffectsAndEstimateDelayMs()
                        DesktopBootstrap.flushPrefs(); DesktopMaterialThemeState.syncFromPrefs()
                        snack.showEffectApply("DSEE", delayMs)
                    })
                }
                AnimatedVisibility(
                    visible = dseeOn,
                    enter = expandVertically(M3.spatialDefault()) + fadeIn(M3.effectsDefault()),
                    exit = shrinkVertically(M3.spatialFast()) + fadeOut(tween(120)),
                ) {
                    Column {
                        Spacer(Modifier.height(10.dp))
                        M3ConnectedGroup(
                            options = listOf("ナチュラル", "クリア", "ダイナミック"),
                            selectedIndex = dseeMode,
                            onSelect = { m ->
                                dseeMode = m; Prefs.dseeMode = m
                                val delayMs = Player.refreshAudioEffectsAndEstimateDelayMs()
                                DesktopBootstrap.flushPrefs()
                                snack.showEffectApply("DSEE", delayMs)
                            },
                        )
                    }
                }
                HorizontalDivider(modifier = Modifier.padding(vertical = 14.dp), color = cs.outlineVariant.copy(alpha = 0.35f))
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("イコライザー", style = MaterialTheme.typography.titleSmall, color = cs.onSurface)
                        Text(EqPresets.statusSummary(eqOn, eqPreset), style = MaterialTheme.typography.bodySmall, color = cs.primary)
                    }
                    M3Switch(checked = eqOn, onCheckedChange = {
                        eqOn = it; Prefs.eqEnabled = it
                        val delayMs = Player.refreshAudioEffectsAndEstimateDelayMs()
                        DesktopBootstrap.flushPrefs(); DesktopMaterialThemeState.syncFromPrefs()
                        snack.showEffectApply("イコライザ", delayMs)
                    })
                }
                Spacer(Modifier.height(10.dp))
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    EqPresets.ALL.take(4).forEach { pr ->
                        val sel = eqPreset == pr.id && eqOn
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(12.dp))
                                .background(if (sel) cs.primaryContainer else cs.surfaceContainer)
                                .pointerHoverIcon(PointerIcon.Hand)
                                .clickable {
                                    eqPreset = pr.id; eqOn = true
                                    Prefs.eqPreset = pr.id; Prefs.eqEnabled = true
                                    val delayMs = Player.refreshAudioEffectsAndEstimateDelayMs()
                                    DesktopBootstrap.flushPrefs(); DesktopMaterialThemeState.syncFromPrefs()
                                    snack.showEffectApply("イコライザ", delayMs)
                                }
                                .padding(vertical = 9.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(pr.name, style = MaterialTheme.typography.labelMedium, color = if (sel) cs.onPrimaryContainer else cs.onSurface, maxLines = 1)
                        }
                    }
                }
                Spacer(Modifier.height(18.dp))
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    SonivaPillButton("詳細イコライザー設定", Ic.EQUALIZER, primary = false, tonal = true) {
                        showQuickEqSheet = false
                        onOpenEqualizerSettings()
                    }
                    SonivaPillButton("完了", primary = true) { showQuickEqSheet = false }
                }
            }

            SonivaBottomSheet(
                visible = showLyricsOptsSheet,
                onDismiss = { showLyricsOptsSheet = false },
                maxWidth = 440.dp,
            ) {
                var centerAlign by remember(showLyricsOptsSheet) { mutableStateOf(Prefs.lyricsCenterAlign) }
                var fontSizeIdx by remember(showLyricsOptsSheet) { mutableStateOf(Prefs.lyricsFontSize) }
                Text("歌詞の表示設定", style = MaterialTheme.typography.titleLarge, color = cs.onSurface)
                Spacer(Modifier.height(14.dp))
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("歌詞を中央揃えにする", style = MaterialTheme.typography.titleSmall, color = cs.onSurface)
                    M3Switch(checked = centerAlign, onCheckedChange = {
                        centerAlign = it; Prefs.lyricsCenterAlign = it; DesktopBootstrap.flushPrefs(); DesktopMaterialThemeState.syncFromPrefs()
                    })
                }
                Spacer(Modifier.height(14.dp))
                Text("文字サイズ", style = MaterialTheme.typography.labelLarge, color = cs.onSurfaceVariant)
                Spacer(Modifier.height(8.dp))
                M3ConnectedGroup(
                    options = listOf("小", "標準", "大", "特大"),
                    selectedIndex = fontSizeIdx,
                    onSelect = { idx ->
                        fontSizeIdx = idx; Prefs.lyricsFontSize = idx; DesktopBootstrap.flushPrefs(); DesktopMaterialThemeState.syncFromPrefs()
                    },
                )
                Spacer(Modifier.height(18.dp))
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    SonivaPillButton("ローカル .lrc を読込", Ic.LYRICS, primary = false, tonal = true) {
                        showLyricsOptsSheet = false
                        importLrcForCurrent()
                    }
                    SonivaPillButton("閉じる", primary = true) { showLyricsOptsSheet = false }
                }
            }

            SonivaBottomSheet(
                visible = showMoreSheet,
                onDismiss = { showMoreSheet = false },
                maxWidth = 440.dp,
            ) {
                val firstArtist = song.artists.firstOrNull()
                val album = song.album
                Text(song.title, style = MaterialTheme.typography.titleMedium, color = cs.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(song.artistText, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(14.dp))
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (firstArtist != null && !firstArtist.id.isNullOrBlank()) {
                        PlayerMenuActionRow(Ic.ARTIST, "アーティスト「${firstArtist.name}」を表示") {
                            showMoreSheet = false
                            onBrowseAndCollapse(BrowseRoute(firstArtist.id!!, null, firstArtist.name, null))
                        }
                    }
                    if (album != null && !album.id.isNullOrBlank()) {
                        PlayerMenuActionRow(Ic.ALBUM, "アルバム「${album.name}」を表示") {
                            showMoreSheet = false
                            onBrowseAndCollapse(BrowseRoute(album.id!!, null, album.name, null))
                        }
                    }
                    PlayerMenuActionRow(Ic.LYRICS, "ローカル歌詞 (.lrc) を読み込む") {
                        showMoreSheet = false
                        importLrcForCurrent()
                    }
                    if (LocalLyricsStore.has(song.videoId)) {
                        PlayerMenuActionRow(Ic.DELETE, "ローカル歌詞を解除して自動取得に戻す") {
                            LocalLyricsStore.delete(song.videoId)
                            LyricsProvider.invalidate(song.videoId)
                            Player.reloadCurrentLyrics()
                            playerUi.syncFromPlayer()
                            showMoreSheet = false
                            snack.show("ローカル歌詞を削除しました")
                        }
                    }
                    PlayerMenuActionRow(Ic.REFRESH, "歌詞を再取得") {
                        LyricsProvider.invalidate(song.videoId)
                        Player.reloadCurrentLyrics()
                        showMoreSheet = false
                        snack.show("歌詞を再取得しています…")
                    }
                }
                Spacer(Modifier.height(14.dp))
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    SonivaPillButton("閉じる", primary = false, tonal = true) { showMoreSheet = false }
                }
            }
        }
    }
}

/**
 * Landscape Full Player (`width >= height`):
 *  - Splits the window vertically 50% | 50%:
 *    - Left 50% ALWAYS displays the 1:1 square jacket filling the available space generously!
 *    - Right 50% ALWAYS displays controls (and smoothly hosts Queue / Synced Lyrics / Related above compact controls when toggled).
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun LandscapeFiftyFiftyPlayerContent(
    song: Song,
    playerUi: SonivaPlayerUiState,
    displayPosMs: Long,
    liked: Boolean,
    stageTab: Int,
    artCorner: Dp,
    solidFeather: Float,
    jacketScale: Float,
    settled: Boolean,
    extrasAlpha: Float,
    extrasSlidePx: Float,
    trackChangeP: Float,
    trackSlideDir: Float,
    hideOutputChip: Boolean,
    hideBpmChip: Boolean,
    seekFlashText: String?,
    onSeekFlash: (String) -> Unit,
    onScrubChange: (Long?) -> Unit,
    fullRects: FullPlayerMeasuredRects,
    onOutputChipPositioned: (Rect) -> Unit,
    onBpmChipPositioned: (Rect) -> Unit,
    onOpenOutputPopup: () -> Unit,
    onOpenBpmPopup: () -> Unit,
    onOpenEqOrLyricsOpts: () -> Unit,
    onOpenMore: () -> Unit,
    onToggleStage: (Int) -> Unit,
    onImportLrc: () -> Unit,
    onCollapse: () -> Unit,
    onBrowseAndCollapse: (BrowseRoute) -> Unit,
    snack: SonivaSnackController,
) {
    val cs = MaterialTheme.colorScheme
    val density = LocalDensity.current
    val artTheme = DesktopMaterialThemeState.playerArtTheme
    val isMatArt = artTheme == PlayerTheme.MATERIAL
    val extrasMod = Modifier.graphicsLayer {
        alpha = extrasAlpha
        translationY = extrasSlidePx
    }

    Column(modifier = Modifier.fillMaxSize()) {
        Box(modifier = extrasMod) {
            PlayerTopHeaderBar(
                queueTitle = playerUi.queueTitle,
                stageTab = stageTab,
                hasOutputOverride = playerUi.outputName != null,
                onCollapse = onCollapse,
                onOpenEqOrLyricsOpts = onOpenEqOrLyricsOpts,
                onOpenOutput = onOpenOutputPopup,
                onOpenMore = onOpenMore,
            )
        }

        Spacer(Modifier.height(6.dp))

        // Exact 50% | 50% vertical split!
        Row(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // LEFT 50%: Measurement anchor for the single persistent shared Jacket in Layer #3!
            BoxWithConstraints(
                modifier = Modifier
                    .weight(0.5f)
                    .fillMaxHeight()
                    .padding(start = 8.dp, end = 22.dp, top = 6.dp, bottom = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                val jacketSide = minOf(maxWidth, maxHeight)
                Spacer(
                    modifier = Modifier
                        .size(jacketSide)
                        .onGloballyPositioned { fullRects.jacket = it.boundsInWindow() },
                )
            }

            // RIGHT 50%: Always displays controls (+ inline Queue/Lyrics/Related stage when stageTab != 0)
            Column(
                modifier = Modifier
                    .weight(0.5f)
                    .fillMaxHeight()
                    .padding(start = 18.dp, end = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                val stageOpen = stageTab != 0

                // Inline Stage smoothly expands in upper portion of Right Half when toggled open
                AnimatedVisibility(
                    visible = stageOpen,
                    enter = expandVertically(M3.liquid()) + fadeIn(M3.effectsDefault()),
                    exit = shrinkVertically(M3.spatialDefault()) + fadeOut(tween(150)),
                    modifier = Modifier.weight(1f, fill = true).fillMaxWidth().then(extrasMod),
                ) {
                    Box(modifier = Modifier.fillMaxSize().padding(bottom = 8.dp)) {
                        PlayerInlineStageContent(
                            stageTab = stageTab,
                            song = song,
                            playerUi = playerUi,
                            onImportLrc = onImportLrc,
                            onBrowseAndCollapse = onBrowseAndCollapse,
                            snack = snack,
                        )
                    }
                }

                // Controls Block (always present on the right half!)
                val metaSlidePx = with(density) { 12.dp.toPx() } * trackChangeP * trackSlideDir
                Column(
                    modifier = Modifier
                        .then(if (!stageOpen) Modifier.weight(1f) else Modifier)
                        .fillMaxWidth()
                        .widthIn(max = 560.dp),
                    verticalArrangement = if (!stageOpen) Arrangement.Center else Arrangement.Bottom,
                ) {
                    // Title + Artist + Like/Add/Share
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .graphicsLayer {
                                    translationX = if (settled) metaSlidePx else 0f
                                    alpha = if (settled) (1f - 0.35f * trackChangeP) else 0f
                                },
                        ) {
                            val isLeanCtrl = PlayerTheme.isLeanCtrl(DesktopMaterialThemeState.playerCtrlTheme)
                            val isEvCtrl = PlayerTheme.isEverythingCtrl(DesktopMaterialThemeState.playerCtrlTheme)
                            val animTitleSp by animateFloatAsState(if (stageOpen) 18f else 25f, M3.spatialDefault(), label = "plTitleSp")
                            val animSubSp by animateFloatAsState(if (stageOpen) 13f else 15.5f, M3.spatialDefault(), label = "plSubSp")
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .onGloballyPositioned { fullRects.title = it.boundsInWindow() },
                            ) {
                                SonivaDraggableMarqueeText(
                                    text = song.title,
                                    fontSize = animTitleSp.sp,
                                    fontWeight = if (isLeanCtrl) FontWeight.Medium else FontWeight.Bold,
                                    fontFamily = if (isEvCtrl) SonivaFonts.mono else SonivaFonts.sans,
                                    color = cs.onSurface,
                                    marqueeActive = settled,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                            Spacer(Modifier.height(if (stageOpen) 1.dp else 4.dp))
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .onGloballyPositioned { fullRects.artist = it.boundsInWindow() },
                            ) {
                                PlayerSubtitleArtistLine(
                                    song = song,
                                    playerUi = playerUi,
                                    fontSize = animSubSp.sp,
                                    onBrowseAndCollapse = onBrowseAndCollapse,
                                )
                            }
                        }
                        Row(
                            modifier = extrasMod,
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            PlayerLikeButton(song = song, liked = liked, playerUi = playerUi, snack = snack, compact = stageOpen)
                            if (!stageOpen) {
                                SonivaIconBtn(Ic.PLAYLIST_ADD, size = 40.dp, iconSize = 21.dp, contentColor = cs.onSurfaceVariant) {
                                    Player.addToQueue(song)
                                    snack.show("キューの末尾に追加しました")
                                }
                                if (!LocalTrackMeta.isLocal(song.videoId)) {
                                    SonivaIconBtn(Ic.SHARE, size = 40.dp, iconSize = 19.dp, contentColor = cs.onSurfaceVariant) {
                                        copyTrackUrlToClipboard(song, snack)
                                    }
                                }
                            }
                        }
                    }

                    // 3-Chip Row (shown in main state, collapses smoothly when stage is open to give lyrics generous room)
                    AnimatedVisibility(
                        visible = !stageOpen,
                        enter = expandVertically(M3.spatialDefault()) + fadeIn(M3.effectsDefault()),
                        exit = shrinkVertically(M3.spatialFast()) + fadeOut(tween(120)),
                        modifier = extrasMod,
                    ) {
                        PlayerThreeChipsRow(
                            song = song,
                            playerUi = playerUi,
                            displayPosMs = displayPosMs,
                            hideOutputChip = hideOutputChip,
                            hideBpmChip = hideBpmChip,
                            onOutputChipPositioned = onOutputChipPositioned,
                            onBpmChipPositioned = onBpmChipPositioned,
                            onOpenOutputPopup = onOpenOutputPopup,
                            onOpenBpmPopup = onOpenBpmPopup,
                            modifier = Modifier.padding(top = 14.dp, bottom = 6.dp),
                        )
                    }

                    Spacer(Modifier.height(if (stageOpen) 4.dp else 8.dp))

                    // Measurement anchor for the single persistent shared Wavy / Waveform Seekbar in Layer #3 + Live Scrubbing Timestamps
                    Column {
                        Spacer(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(36.dp)
                                .onGloballyPositioned { fullRects.seek = it.boundsInWindow() },
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 6.dp).then(extrasMod),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(fmtTimeMs(displayPosMs), fontSize = 11.5.sp, fontFamily = SonivaFonts.mono, color = cs.onSurfaceVariant)
                            Text(fmtTimeMs(playerUi.durationMs), fontSize = 11.5.sp, fontFamily = SonivaFonts.mono, color = cs.onSurfaceVariant)
                        }
                    }

                    Spacer(Modifier.height(if (stageOpen) 6.dp else 14.dp))

                    val animPlaySz by animateDpAsState(if (stageOpen) 52.dp else 68.dp, M3.spatialDefault(), label = "plPlaySz")
                    val animSkipSz by animateDpAsState(if (stageOpen) 40.dp else 50.dp, M3.spatialDefault(), label = "plSkipSz")
                    val animEdgeSz by animateDpAsState(if (stageOpen) 34.dp else 40.dp, M3.spatialDefault(), label = "plEdgeSz")

                    PlayerTransportRow(
                        playerUi = playerUi,
                        playSize = animPlaySz,
                        skipSize = animSkipSz,
                        edgeSize = animEdgeSz,
                        settled = settled,
                        extrasAlpha = extrasAlpha,
                        fullRects = fullRects,
                    )
                }

                Spacer(Modifier.height(12.dp))

                Box(modifier = extrasMod) {
                    PlayerBottomTabStrip(
                        activeStage = stageTab,
                        onToggleStage = onToggleStage,
                    )
                }
            }
        }
    }
}

/**
 * Mobile Portrait Full Player (`height > width`):
 *  - Replicates Mobile `PlayerView.kt` Portrait layout & drawer header morph with 100% shared-element continuity!
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PortraitMobilePlayerContent(
    song: Song,
    playerUi: SonivaPlayerUiState,
    displayPosMs: Long,
    liked: Boolean,
    stageTab: Int,
    artCorner: Dp,
    solidFeather: Float,
    jacketScale: Float,
    settled: Boolean,
    extrasAlpha: Float,
    extrasSlidePx: Float,
    trackChangeP: Float,
    trackSlideDir: Float,
    hideOutputChip: Boolean,
    hideBpmChip: Boolean,
    seekFlashText: String?,
    onSeekFlash: (String) -> Unit,
    onScrubChange: (Long?) -> Unit,
    fullRects: FullPlayerMeasuredRects,
    onOutputChipPositioned: (Rect) -> Unit,
    onBpmChipPositioned: (Rect) -> Unit,
    onOpenOutputPopup: () -> Unit,
    onOpenBpmPopup: () -> Unit,
    onOpenEqOrLyricsOpts: () -> Unit,
    onOpenMore: () -> Unit,
    onToggleStage: (Int) -> Unit,
    onCloseStage: () -> Unit,
    onImportLrc: () -> Unit,
    onCollapse: () -> Unit,
    onBrowseAndCollapse: (BrowseRoute) -> Unit,
    snack: SonivaSnackController,
) {
    val cs = MaterialTheme.colorScheme
    val density = LocalDensity.current
    val stageOpen = stageTab != 0
    val extrasMod = Modifier.graphicsLayer {
        alpha = extrasAlpha
        translationY = extrasSlidePx
    }

    Column(
        modifier = Modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        // Top Header: swaps smoothly between standard TopBar and Mobile 50dp Mini-Header when stage is open!
        AnimatedContent(
            targetState = stageOpen,
            transitionSpec = {
                (fadeIn(M3.effectsDefault()) + scaleIn(M3.spatialFast(), initialScale = 0.96f))
                    .togetherWith(fadeOut(tween(140)))
            },
            label = "portraitHeaderMorph",
        ) { inDrawer ->
            if (!inDrawer) {
                Box(modifier = extrasMod) {
                    PlayerTopHeaderBar(
                        queueTitle = playerUi.queueTitle,
                        stageTab = 0,
                        hasOutputOverride = playerUi.outputName != null,
                        onCollapse = onCollapse,
                        onOpenEqOrLyricsOpts = onOpenEqOrLyricsOpts,
                        onOpenOutput = onOpenOutputPopup,
                        onOpenMore = onOpenMore,
                    )
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth().height(58.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Spacer(
                        modifier = Modifier
                            .size(50.dp)
                            .onGloballyPositioned { fullRects.jacket = it.boundsInWindow() },
                    )
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .graphicsLayer { alpha = if (settled) 1f else 0f },
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .onGloballyPositioned { fullRects.title = it.boundsInWindow() },
                        ) {
                            SonivaDraggableMarqueeText(
                                text = song.title,
                                fontSize = 17.5.sp,
                                fontWeight = FontWeight.Bold,
                                color = cs.onSurface,
                                marqueeActive = settled,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        Text(
                            text = song.artistText,
                            fontSize = 13.5.sp,
                            color = cs.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .fillMaxWidth()
                                .onGloballyPositioned { fullRects.artist = it.boundsInWindow() },
                        )
                    }
                    Row(modifier = extrasMod) {
                        val eqOrLyrIcon = if (stageTab == 2) Ic.SETTINGS else Ic.EQUALIZER
                        SonivaIconBtn(eqOrLyrIcon, size = 40.dp, iconSize = 20.dp, contentColor = cs.onSurface, onClick = onOpenEqOrLyricsOpts)
                        SonivaIconBtn(Ic.DOWN, size = 40.dp, iconSize = 24.dp, contentColor = cs.onSurface, onClick = onCloseStage)
                    }
                }
            }
        }

        // Upper / Middle Workspace: Large 1:1 Portrait Jacket OR Inline Stage
        BoxWithConstraints(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(vertical = 8.dp),
            contentAlignment = Alignment.Center,
        ) {
            if (!stageOpen) {
                val side = minOf(maxWidth - 16.dp, maxHeight)
                Spacer(
                    modifier = Modifier
                        .size(side.coerceAtLeast(140.dp))
                        .onGloballyPositioned { fullRects.jacket = it.boundsInWindow() },
                )
            } else {
                Box(modifier = Modifier.fillMaxSize().then(extrasMod)) {
                    PlayerInlineStageContent(
                        stageTab = stageTab,
                        song = song,
                        playerUi = playerUi,
                        onImportLrc = onImportLrc,
                        onBrowseAndCollapse = onBrowseAndCollapse,
                        snack = snack,
                    )
                }
            }
        }

        // Middle Title + Actions + 3-Chip Row (fades/collapses smoothly when Portrait stage opens)
        AnimatedVisibility(
            visible = !stageOpen,
            enter = expandVertically(M3.liquid()) + fadeIn(M3.effectsDefault()),
            exit = shrinkVertically(M3.spatialDefault()) + fadeOut(tween(130)),
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().widthIn(max = 520.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .graphicsLayer { alpha = if (settled) 1f else 0f },
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .onGloballyPositioned { if (!stageOpen) fullRects.title = it.boundsInWindow() },
                        ) {
                            SonivaDraggableMarqueeText(
                                text = song.title,
                                fontSize = 24.sp,
                                fontWeight = FontWeight.Bold,
                                color = cs.onSurface,
                                marqueeActive = settled,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        Spacer(Modifier.height(2.dp))
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .onGloballyPositioned { if (!stageOpen) fullRects.artist = it.boundsInWindow() },
                        ) {
                            PlayerSubtitleArtistLine(
                                song = song,
                                playerUi = playerUi,
                                fontSize = 16.sp,
                                onBrowseAndCollapse = onBrowseAndCollapse,
                            )
                        }
                    }
                    Row(modifier = extrasMod) {
                        PlayerLikeButton(song = song, liked = liked, playerUi = playerUi, snack = snack, compact = false)
                        SonivaIconBtn(Ic.PLAYLIST_ADD, size = 40.dp, iconSize = 21.dp, contentColor = cs.onSurfaceVariant) {
                            Player.addToQueue(song)
                            snack.show("キューの末尾に追加しました")
                        }
                        if (!LocalTrackMeta.isLocal(song.videoId)) {
                            SonivaIconBtn(Ic.SHARE, size = 40.dp, iconSize = 19.dp, contentColor = cs.onSurfaceVariant) {
                                copyTrackUrlToClipboard(song, snack)
                            }
                        }
                    }
                }

                Box(modifier = extrasMod) {
                    PlayerThreeChipsRow(
                        song = song,
                        playerUi = playerUi,
                        displayPosMs = displayPosMs,
                        hideOutputChip = hideOutputChip,
                        hideBpmChip = hideBpmChip,
                        onOutputChipPositioned = onOutputChipPositioned,
                        onBpmChipPositioned = onBpmChipPositioned,
                        onOpenOutputPopup = onOpenOutputPopup,
                        onOpenBpmPopup = onOpenBpmPopup,
                    )
                }
            }
        }

        Spacer(Modifier.height(6.dp))

        // Stationary Bottom Seekbar Anchor + Timestamps + Mobile Portrait 74/54/42dp Transport + Tab Strip!
        Column(
            modifier = Modifier.fillMaxWidth().widthIn(max = 520.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(36.dp)
                    .onGloballyPositioned { fullRects.seek = it.boundsInWindow() },
            )
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 6.dp).then(extrasMod),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(fmtTimeMs(displayPosMs), fontSize = 11.5.sp, fontFamily = SonivaFonts.mono, color = cs.onSurfaceVariant)
                Text(fmtTimeMs(playerUi.durationMs), fontSize = 11.5.sp, fontFamily = SonivaFonts.mono, color = cs.onSurfaceVariant)
            }

            Spacer(Modifier.height(10.dp))

            val animPlaySz by animateDpAsState(if (stageOpen) 58.dp else 74.dp, M3.spatialDefault(), label = "ptPlaySz")
            val animSkipSz by animateDpAsState(if (stageOpen) 46.dp else 54.dp, M3.spatialDefault(), label = "ptSkipSz")

            PlayerTransportRow(
                playerUi = playerUi,
                playSize = animPlaySz,
                skipSize = animSkipSz,
                edgeSize = 42.dp,
                settled = settled,
                extrasAlpha = extrasAlpha,
                fullRects = fullRects,
            )

            Spacer(Modifier.height(12.dp))

            Box(modifier = extrasMod) {
                PlayerBottomTabStrip(
                    activeStage = stageTab,
                    onToggleStage = onToggleStage,
                )
            }
        }
    }
}

@Composable
private fun SharedFlyingTransportUnit(
    rect: Rect,
    iconPath: String,
    iconFrac: Float,
    bg: Color,
    fg: Color,
    corner: Dp,
    ringColor: Color,
    pulseScale: Float = 1f,
    animateIconSwap: Boolean = false,
    onClick: (() -> Unit)? = null,
) {
    val density = LocalDensity.current
    val wDp = with(density) { rect.width.coerceAtLeast(1f).toDp() }
    val hDp = with(density) { rect.height.coerceAtLeast(1f).toDp() }
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val pressed by interaction.collectIsPressedAsState()
    val hoverScale by animateFloatAsState(
        targetValue = when {
            onClick == null -> 1f
            pressed -> 0.89f
            hovered -> 1.05f
            else -> 1f
        },
        animationSpec = M3.spatialFast(),
        label = "shTrSc",
    )
    val shape = RoundedCornerShape(corner)
    Box(
        modifier = Modifier
            .offset { IntOffset(rect.left.roundToInt(), rect.top.roundToInt()) }
            .size(width = wDp, height = hDp)
            .graphicsLayer {
                scaleX = hoverScale * pulseScale
                scaleY = hoverScale * pulseScale
            }
            .clip(shape)
            .background(if (hovered && bg == Color.Transparent && onClick != null) fg.copy(alpha = 0.10f) else bg)
            .then(if (ringColor.alpha > 0.01f) Modifier.border(1.5.dp, ringColor, shape) else Modifier)
            .then(
                if (onClick != null) {
                    Modifier
                        .hoverable(interaction)
                        .pointerHoverIcon(PointerIcon.Hand)
                        .clickable(interactionSource = interaction, indication = null, onClick = onClick)
                } else Modifier,
            ),
        contentAlignment = Alignment.Center,
    ) {
        val iconSz = (wDp * iconFrac).coerceAtLeast(12.dp)
        if (animateIconSwap) {
            AnimatedContent(
                targetState = iconPath,
                transitionSpec = {
                    (scaleIn(M3.spatialFast(), initialScale = 0.68f) + fadeIn(tween(95)))
                        .togetherWith(scaleOut(tween(80), targetScale = 0.68f) + fadeOut(tween(80)))
                },
                label = "sharedPlayIconMorph",
            ) { ic ->
                SonivaIcon(pathData = ic, modifier = Modifier.size(iconSz), tint = fg)
            }
        } else {
            SonivaIcon(pathData = iconPath, modifier = Modifier.size(iconSz), tint = fg)
        }
    }
}

@Composable
private fun PlayerTopHeaderBar(
    queueTitle: String,
    stageTab: Int,
    hasOutputOverride: Boolean,
    onCollapse: () -> Unit,
    onOpenEqOrLyricsOpts: () -> Unit,
    onOpenOutput: () -> Unit,
    onOpenMore: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Box(modifier = Modifier.fillMaxWidth().height(44.dp)) {
        SonivaIconBtn(
            iconPath = Ic.DOWN,
            size = 42.dp,
            iconSize = 26.dp,
            contentColor = cs.onSurface,
            modifier = Modifier.align(Alignment.CenterStart),
            onClick = onCollapse,
        )

        Column(
            modifier = Modifier.align(Alignment.Center).widthIn(max = 420.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = "再生中",
                style = MaterialTheme.typography.labelMedium,
                color = cs.onSurface.copy(alpha = 0.76f),
            )
            if (queueTitle.isNotBlank()) {
                Text(
                    text = queueTitle,
                    style = MaterialTheme.typography.titleSmall,
                    color = cs.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        Row(
            modifier = Modifier.align(Alignment.CenterEnd),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val eqOrLyrIcon = if (stageTab == 2) Ic.SETTINGS else Ic.EQUALIZER
            SonivaIconBtn(
                iconPath = eqOrLyrIcon,
                size = 40.dp,
                iconSize = 21.dp,
                contentColor = if (stageTab != 2 && (Prefs.dseeEnabled || Prefs.eqEnabled)) cs.primary else cs.onSurface,
                onClick = onOpenEqOrLyricsOpts,
            )
            SonivaIconBtn(
                iconPath = if (hasOutputOverride) Ic.HEADPHONES else Ic.SPEAKER,
                size = 40.dp,
                iconSize = 20.dp,
                contentColor = cs.onSurface,
                onClick = onOpenOutput,
            )
            SonivaIconBtn(
                iconPath = Ic.MORE,
                size = 40.dp,
                iconSize = 21.dp,
                contentColor = cs.onSurface,
                onClick = onOpenMore,
            )
        }
    }
}

@Composable
private fun PlayerSubtitleArtistLine(
    song: Song,
    playerUi: SonivaPlayerUiState,
    fontSize: androidx.compose.ui.unit.TextUnit,
    colorOverride: Color? = null,
    interactive: Boolean = true,
    onBrowseAndCollapse: (BrowseRoute) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val firstArtistId = song.artists.firstOrNull()?.id
    val subTxt = when {
        playerUi.state == PState.ERROR -> playerUi.errorMsg ?: "再生エラー"
        playerUi.state == PState.LOADING -> "読み込み中…"
        else -> song.artistText
    }
    Text(
        text = subTxt,
        fontSize = fontSize,
        color = colorOverride ?: if (playerUi.state == PState.ERROR) cs.error else cs.onSurfaceVariant,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = if (interactive && !firstArtistId.isNullOrBlank()) {
            Modifier
                .pointerHoverIcon(PointerIcon.Hand)
                .clickable { onBrowseAndCollapse(BrowseRoute(firstArtistId, null, song.artists.first().name, null)) }
        } else Modifier,
    )
}

@Composable
private fun PlayerThreeChipsRow(
    song: Song,
    playerUi: SonivaPlayerUiState,
    displayPosMs: Long,
    hideOutputChip: Boolean,
    hideBpmChip: Boolean,
    onOutputChipPositioned: (Rect) -> Unit,
    onBpmChipPositioned: (Rect) -> Unit,
    onOpenOutputPopup: () -> Unit,
    onOpenBpmPopup: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        PlayerMetaChip(
            icon = if (playerUi.outputName != null) Ic.HEADPHONES else Ic.SPEAKER,
            iconTint = cs.primary,
            label = (playerUi.outputName ?: "システム出力").take(20),
            modifier = Modifier
                .onGloballyPositioned { onOutputChipPositioned(it.boundsInWindow()) }
                .alpha(if (hideOutputChip) 0f else 1f),
            onClick = onOpenOutputPopup,
        )
        if (ServicePolicy.shouldShowSourceChip()) {
            val srcIc = when {
                LocalTrackMeta.isLocal(song.videoId) -> Ic.FOLDER
                SoundCloud.isTrack(song.videoId) -> Ic.CLOUD
                else -> Ic.CIRCLE_PLAY
            }
            PlayerMetaChip(
                icon = srcIc,
                iconTint = cs.onSurfaceVariant,
                label = TrackSource.playerChipLabel(song),
                onClick = null,
            )
        }
        Spacer(Modifier.weight(1f))
        playerUi.currentBpm?.let { bpm ->
            RollingBpmPill(
                bpmInt = bpm.bpmAt(displayPosMs).roundToInt(),
                isLocalEstimate = bpm.source.isLocal,
                modifier = Modifier
                    .onGloballyPositioned { onBpmChipPositioned(it.boundsInWindow()) }
                    .alpha(if (hideBpmChip) 0f else 1f),
                onClick = onOpenBpmPopup,
            )
        }
    }
}

@Composable
private fun ThemedPlayerJacketStage(
    song: Song,
    playerUi: SonivaPlayerUiState,
    displayPosMs: Long,
    artCorner: Dp,
    solidFeather: Float,
    morphProgress: Float = 1f,
    artFxP: Float = 1f,
    fetchFullRes: Boolean = true,
    seekFlashText: String?,
) {
    val cs = MaterialTheme.colorScheme
    val mp = morphProgress.coerceIn(0f, 1f)
    val fxPulse = if (artFxP < 0.98f) sin(artFxP.coerceIn(0f, 1f) * PI).toFloat() else 0f
    val artTheme = DesktopMaterialThemeState.playerArtTheme
    val isEv = PlayerTheme.isEverythingArt(artTheme)
    val isLean = PlayerTheme.isLeanArt(artTheme)
    val isSolid = PlayerTheme.isSolidArt(artTheme)
    val targetFetchPx = if (fetchFullRes) 720 else 180

    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        when {
            isEv && mp > 0.04f -> {
                val plinthShape = RoundedCornerShape(lerp(artCorner, 24.dp, mp))
                val progFrac = if (playerUi.durationMs > 0L) (displayPosMs.toFloat() / playerUi.durationMs).coerceIn(0f, 1f) else 0f
                val activeDot = (progFrac * 4.99f).toInt().coerceIn(0, 4)
                val plinthFillFrac = 1f - 0.04f * mp
                val innerArtFrac = 1f - 0.18f * mp

                Box(
                    modifier = Modifier
                        .fillMaxSize(plinthFillFrac)
                        .shadow((14f * mp).dp, plinthShape, ambientColor = Color.Black.copy(alpha = 0.28f * mp))
                        .clip(plinthShape)
                        .background(cs.surfaceContainer.copy(alpha = mp))
                        .border(1.2.dp, lerp(cs.outline, cs.onSurface, fxPulse * 0.7f).copy(alpha = mp), plinthShape)
                        .padding((18f * mp).dp),
                ) {
                    val bracketCol = lerp(cs.outline, cs.onSurface, fxPulse * 0.85f).copy(alpha = mp)
                    val redCol = Color(Scheme.NOTHING_RED).copy(alpha = mp)
                    val dotMuted = cs.onSurfaceVariant.copy(alpha = 0.42f * mp)
                    val onSurf = cs.onSurface.copy(alpha = mp)
                    val playing = playerUi.isPlaying

                    if (mp > 0.18f) {
                        Canvas(modifier = Modifier.fillMaxSize()) {
                            val b = 14.dp.toPx() * mp
                            val sw = 1.6.dp.toPx()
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

                            drawCircle(dotMuted, 3.dp.toPx() * mp, Offset(10.dp.toPx(), 10.dp.toPx()))
                            drawCircle(dotMuted, 3.dp.toPx() * mp, Offset(20.dp.toPx(), 10.dp.toPx()))
                            if (playing || fxPulse > 0.05f) {
                                drawCircle(redCol.copy(alpha = 0.28f + 0.30f * fxPulse), 8.dp.toPx() * mp, Offset(w - 12.dp.toPx(), 10.dp.toPx()))
                            }
                            drawCircle(if (playing) redCol else dotMuted, 4.5.dp.toPx() * mp, Offset(w - 12.dp.toPx(), 10.dp.toPx()))

                            val cy = h - 9.dp.toPx()
                            for (i in 0 until 5) {
                                val dx = w * 0.5f + (i - 2) * 14.dp.toPx()
                                val col = when {
                                    i == activeDot -> redCol
                                    i < activeDot -> onSurf
                                    else -> dotMuted
                                }
                                drawCircle(col, (if (i == activeDot) 3.4.dp.toPx() else 2.6.dp.toPx()) * mp, Offset(dx, cy))
                            }
                        }
                    }

                    SonivaArtwork(
                        url = song.thumb,
                        modifier = Modifier
                            .align(Alignment.Center)
                            .fillMaxSize(innerArtFrac)
                            .border(1.dp, cs.outlineVariant.copy(alpha = mp), RoundedCornerShape(lerp(artCorner, 14.dp, mp))),
                        cornerRadius = lerp(artCorner, 14.dp, mp),
                        fetchSizePx = targetFetchPx,
                        extractSeed = true,
                        onSeedExtracted = { seed -> DesktopMaterialThemeState.adaptiveSeed = seed },
                    )
                }
            }
            isLean -> {
                val sleeveFrac = 1f - 0.06f * mp
                val leanCorner = lerp(artCorner, 0.dp, mp)
                Box(
                    modifier = Modifier
                        .fillMaxSize(sleeveFrac)
                        .shadow((16f * mp).dp, RoundedCornerShape(leanCorner), ambientColor = Color.Black.copy(alpha = 0.34f * mp))
                        .border(if (fxPulse > 0.05f) 1.6.dp else 1.dp, cs.onSurface.copy(alpha = (0.24f + 0.52f * fxPulse) * mp), RoundedCornerShape(leanCorner)),
                ) {
                    SonivaArtwork(
                        url = song.thumb,
                        modifier = Modifier.fillMaxSize(),
                        cornerRadius = leanCorner,
                        fetchSizePx = targetFetchPx,
                        extractSeed = true,
                        onSeedExtracted = { seed -> DesktopMaterialThemeState.adaptiveSeed = seed },
                    )
                }
            }
            isSolid -> {
                SonivaArtwork(
                    url = song.thumb,
                    modifier = Modifier
                        .fillMaxSize()
                        .fourSidedFeatherMask(strength = solidFeather, horizontalSpanFrac = 0.19f, verticalSpanFrac = 0.19f),
                    cornerRadius = lerp(artCorner, 0.dp, mp),
                    fetchSizePx = targetFetchPx,
                    extractSeed = true,
                    onSeedExtracted = { seed -> DesktopMaterialThemeState.adaptiveSeed = seed },
                )
            }
            else -> {
                val matFrac = 1f - 0.04f * mp
                if (mp > 0.05f) {
                    val glow = cs.primary.copy(alpha = (0.22f + 0.26f * fxPulse) * mp)
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        drawCircle(
                            brush = Brush.radialGradient(listOf(glow, Color.Transparent)),
                            radius = min(size.width, size.height) * (0.56f + 0.18f * fxPulse),
                        )
                    }
                }
                SonivaArtwork(
                    url = song.thumb,
                    modifier = Modifier
                        .fillMaxSize(matFrac)
                        .shadow((18f * mp).dp, RoundedCornerShape(artCorner), ambientColor = Color.Black.copy(alpha = 0.34f * mp)),
                    cornerRadius = artCorner,
                    fetchSizePx = targetFetchPx,
                    extractSeed = true,
                    onSeedExtracted = { seed -> DesktopMaterialThemeState.adaptiveSeed = seed },
                )
            }
        }
        SeekFlashPill(seekFlashText)
    }
}

@Composable
private fun SeekFlashPill(text: String?) {
    AnimatedVisibility(
        visible = text != null,
        enter = fadeIn(tween(110)) + scaleIn(M3.spatialFast(), initialScale = 0.85f),
        exit = fadeOut(tween(170)),
    ) {
        Box(
            modifier = Modifier
                .clip(CircleShape)
                .background(Color.Black.copy(alpha = 0.68f))
                .padding(horizontal = 18.dp, vertical = 9.dp),
        ) {
            Text(text.orEmpty(), style = MaterialTheme.typography.titleMedium, color = Color.White)
        }
    }
}

@Composable
private fun PlayerInlineStageContent(
    stageTab: Int,
    song: Song,
    playerUi: SonivaPlayerUiState,
    onImportLrc: () -> Unit,
    onBrowseAndCollapse: (BrowseRoute) -> Unit,
    snack: SonivaSnackController,
) {
    AnimatedContent(
        targetState = stageTab,
        transitionSpec = {
            (fadeIn(M3.effectsDefault()) + scaleIn(M3.liquid(), initialScale = 0.96f))
                .togetherWith(fadeOut(tween(140)) + scaleOut(tween(140), targetScale = 0.97f))
        },
        label = "playerInlineStage",
    ) { mode ->
        when (mode) {
            1 -> PlayerQueueStage(playerUi = playerUi)
            2 -> SyncedLyricsStage(playerUi = playerUi, onImportLrc = onImportLrc)
            3 -> PlayerRelatedStage(
                song = song,
                relatedBrowseId = playerUi.currentRelatedId,
                currentVideoId = song.videoId,
                onBrowse = onBrowseAndCollapse,
                snack = snack,
            )
            else -> Box(Modifier.fillMaxSize())
        }
    }
}

/**
 * True Single-Instance Shared-Part `ChipMorphPopup` (`PlayerView.kt:5725-6503` port):
 *  - Opens with `M3.liquid()` and closes with critically-damped `spring(1f, 420f)` (zero close bounce!).
 *  - Physically reuses ONE single leading icon and ONE single label / BPM odometer across `morphP in 0f..1f`,
 *    flying and scaling them smoothly from their exact chip coordinates & `12.sp` chip size into the popup's
 *    `48.sp` BPM hero odometer / `16.5.sp` Output Device header (and shrinking right back into the chip on close!).
 */
@Composable
private fun PlayerChipMorphPopupOverlay(
    activeKind: ChipPopupKind?,
    retainedKind: ChipPopupKind,
    outputAnchorRect: Rect,
    bpmAnchorRect: Rect,
    winW: Float,
    winH: Float,
    playerUi: SonivaPlayerUiState,
    displayPosMs: Long,
    onDismiss: () -> Unit,
    snack: SonivaSnackController,
) {
    val isOpen = activeKind != null
    DesktopModalDepthState.TrackOpen(isOpen)
    val morphP by animateFloatAsState(
        targetValue = if (isOpen) 1f else 0f,
        animationSpec = if (isOpen) M3.liquid() else spring(dampingRatio = 1f, stiffness = 420f),
        label = "chipMorphP",
    )
    if (!isOpen && morphP <= 0.002f) return

    val kind = activeKind ?: retainedKind
    if (kind == ChipPopupKind.BPM && playerUi.currentBpm == null) return

    val cs = MaterialTheme.colorScheme
    val plSch = DesktopMaterialThemeState.currentPlayerScheme()
    val isEv = PlayerTheme.isEverythingCtrl(DesktopMaterialThemeState.playerCtrlTheme) ||
        PlayerTheme.isEverythingArt(DesktopMaterialThemeState.playerArtTheme)
    val density = LocalDensity.current
    val tc = morphP.coerceIn(0f, 1f)

    val anchor = when (kind) {
        ChipPopupKind.OUTPUT -> if (!outputAnchorRect.isEmpty) outputAnchorRect else Rect(winW * 0.55f, winH * 0.45f, winW * 0.55f + 120f, winH * 0.45f + 28f)
        ChipPopupKind.BPM -> if (!bpmAnchorRect.isEmpty) bpmAnchorRect else Rect(winW * 0.80f, winH * 0.45f, winW * 0.80f + 98f, winH * 0.45f + 28f)
    }

    val outputs = remember(isOpen, kind) {
        if (kind == ChipPopupKind.OUTPUT) DesktopAudioOutputs.listOutputNames() else emptyList()
    }
    val devCount = (outputs.size + 1).coerceAtMost(7)

    val targetW = with(density) { (if (kind == ChipPopupKind.OUTPUT) 372.dp else 334.dp).toPx() }.coerceAtMost(winW - 32f)
    val targetH = with(density) {
        if (kind == ChipPopupKind.OUTPUT) (184 + devCount * 46).dp.toPx()
        else {
            val b = playerUi.currentBpm
            val extra = (if (b?.rangeSummary() != null) 36 else 0) +
                (if (!b?.key.isNullOrBlank()) 42 else 0) +
                (if (b?.source?.isLocal == true) 58 else 0)
            (224 + extra).dp.toPx()
        }
    }.coerceAtMost(winH - 110f)

    val targetRect = Rect(
        left = (winW - targetW) * 0.5f,
        top = ((winH - 64f - targetH) * 0.5f).coerceAtLeast(52f),
        right = (winW + targetW) * 0.5f,
        bottom = ((winH - 64f - targetH) * 0.5f).coerceAtLeast(52f) + targetH,
    )

    val curRect = lerpRect(anchor, targetRect, morphP)
    val curCorner = lerp(14.dp, M3.XL, tc)
    val chipFill = cs.surfaceContainerHigh.copy(alpha = 0.55f)
    val cardFill = Color(ColorMath.blend(plSch.surfaceContainerHigh, plSch.primaryContainer, 0.20f))
    val curBg = lerp(chipFill, cardFill, tc)
    val detailAlpha = ((tc - 0.34f) / 0.66f).coerceIn(0f, 1f)
    val cardWdp = with(density) { curRect.width.coerceAtLeast(1f).toDp() }
    val cardHdp = with(density) { curRect.height.coerceAtLeast(1f).toDp() }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.54f * tc))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = { if (isOpen) onDismiss() },
            ),
    ) {
        Box(
            modifier = Modifier
                .offset { IntOffset(curRect.left.roundToInt(), curRect.top.roundToInt()) }
                .size(width = cardWdp, height = cardHdp)
                .shadow((18f * tc).dp, RoundedCornerShape(curCorner), ambientColor = Color.Black.copy(alpha = 0.35f * tc))
                .clip(RoundedCornerShape(curCorner))
                .sonivaFrostedSurface(curBg, curCorner, blurRadius = 22.dp, frostedAlpha = 0.88f)
                .then(
                    if (isEv) Modifier.border(1.dp, cs.outline, RoundedCornerShape(curCorner))
                    else Modifier,
                )
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {},
                ),
        ) {
            when (kind) {
                ChipPopupKind.OUTPUT -> {
                    val badgeSz = lerp(14.dp, 34.dp, tc)
                    val iconSz = lerp(14.dp, 18.dp, tc)
                    val badgeLeft = lerp(11.dp, 20.dp, tc)
                    val badgeTop = lerp((cardHdp - 14.dp) * 0.5f, 18.dp, tc)
                    val labelLeft = lerp(31.dp, 64.dp, tc)
                    val labelTop = lerp((cardHdp - 16.dp) * 0.5f, 24.dp, tc)
                    val labelSp = (12f + (16.5f - 12f) * tc).sp
                    val curDevLabel = (playerUi.outputName ?: "システム出力").take(22)

                    Box(
                        modifier = Modifier
                            .offset(x = badgeLeft, y = badgeTop)
                            .size(badgeSz)
                            .clip(CircleShape)
                            .background(cs.primaryContainer.copy(alpha = tc)),
                        contentAlignment = Alignment.Center,
                    ) {
                        SonivaIcon(
                            pathData = if (playerUi.outputName != null) Ic.HEADPHONES else Ic.SPEAKER,
                            modifier = Modifier.size(iconSz),
                            tint = lerp(if (isEv) Color(Scheme.NOTHING_RED) else cs.primary, cs.onPrimaryContainer, tc),
                        )
                    }

                    Text(
                        text = curDevLabel,
                        fontSize = labelSp,
                        fontWeight = FontWeight.Bold,
                        color = cs.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .offset(x = labelLeft, y = labelTop)
                            .widthIn(max = (cardWdp - labelLeft - 48.dp).coerceAtLeast(40.dp)),
                    )

                    if (detailAlpha > 0.01f) {
                        SonivaIconBtn(
                            iconPath = Ic.CLOSE,
                            size = 32.dp,
                            iconSize = 16.dp,
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .padding(top = 18.dp, end = 16.dp)
                                .graphicsLayer { alpha = detailAlpha },
                            onClick = onDismiss,
                        )

                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(start = 20.dp, end = 20.dp, top = 62.dp, bottom = 18.dp)
                                .graphicsLayer { alpha = detailAlpha },
                            verticalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    SonivaIcon(Ic.SPEAKER, modifier = Modifier.size(18.dp), tint = cs.primary)
                                    Slider(
                                        value = playerUi.masterVolume,
                                        onValueChange = { v -> Player.setMasterVolume(v); playerUi.masterVolume = v },
                                        modifier = Modifier.weight(1f).height(30.dp),
                                        colors = SliderDefaults.colors(thumbColor = cs.primary, activeTrackColor = cs.primary),
                                    )
                                    Text(
                                        "${(playerUi.masterVolume * 100).roundToInt()}%",
                                        style = MaterialTheme.typography.labelMedium.copy(fontFamily = SonivaFonts.mono),
                                        color = cs.onSurface,
                                        modifier = Modifier.width(38.dp),
                                    )
                                }

                                Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                    (listOf<String?>(null) + outputs).take(7).forEach { dev ->
                                        val sel = playerUi.outputName == dev
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .height(42.dp)
                                                .clip(RoundedCornerShape(14.dp))
                                                .background(if (sel) cs.primaryContainer else cs.surfaceContainer.copy(alpha = 0.72f))
                                                .pointerHoverIcon(PointerIcon.Hand)
                                                .clickable {
                                                    Player.setPreferredOutputName(dev)
                                                    playerUi.syncFromPlayer()
                                                }
                                                .padding(horizontal = 12.dp),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Row(
                                                modifier = Modifier.weight(1f),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                            ) {
                                                SonivaIcon(
                                                    if (dev != null) Ic.HEADPHONES else Ic.SPEAKER,
                                                    modifier = Modifier.size(17.dp),
                                                    tint = if (sel) cs.onPrimaryContainer else cs.onSurfaceVariant,
                                                )
                                                Text(
                                                    text = dev ?: "システム出力（既定）",
                                                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = if (sel) FontWeight.SemiBold else FontWeight.Normal),
                                                    color = if (sel) cs.onPrimaryContainer else cs.onSurface,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                            }
                                            if (sel) SonivaIcon(Ic.CHECK, modifier = Modifier.size(18.dp), tint = cs.onPrimaryContainer)
                                        }
                                    }
                                }
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                SonivaPillButton("OS サウンド設定", Ic.SETTINGS, primary = false, tonal = true) {
                                    try {
                                        val os = System.getProperty("os.name", "").lowercase()
                                        if ("win" in os) Desktop.getDesktop().browse(URI("ms-settings:sound"))
                                    } catch (_: Throwable) {
                                        snack.show("システム設定を開けませんでした")
                                    }
                                }
                                SonivaPillButton("閉じる", primary = true, onClick = onDismiss)
                            }
                        }
                    }
                }

                ChipPopupKind.BPM -> {
                    val b = playerUi.currentBpm
                    if (b != null) {
                        val exactBpm = b.bpmAt(displayPosMs)
                        val hasFraction = abs(exactBpm - exactBpm.roundToInt()) >= 0.05f
                        val camelot = CamelotKey.toCamelot(b.key)
                        val amber = Color(0xFFFFC145)
                        val iconCol = when {
                            b.source.isLocal -> amber
                            isEv -> Color(Scheme.NOTHING_RED)
                            else -> cs.primary
                        }

                        val iconLeft = lerp(9.dp, 20.dp, tc)
                        val iconTop = lerp((cardHdp - 14.dp) * 0.5f, 22.dp, tc)
                        val iconSz = lerp(14.dp, 18.dp, tc)
                        SonivaIcon(
                            pathData = if (b.source.isLocal) Ic.WARNING else Ic.DOUBLE_NOTE,
                            modifier = Modifier
                                .offset(x = iconLeft, y = iconTop)
                                .size(iconSz),
                            tint = iconCol,
                        )

                        val odoLeft = lerp(28.dp, 20.dp, tc)
                        val odoTop = lerp((cardHdp - 16.dp) * 0.5f, 48.dp, tc)
                        val odoSp = (12f + (48f - 12f) * tc).sp
                        val unitSp = (12f + (17f - 12f) * tc).sp

                        Row(
                            modifier = Modifier.offset(x = odoLeft, y = odoTop),
                            verticalAlignment = Alignment.Bottom,
                            horizontalArrangement = Arrangement.spacedBy(lerp(2.dp, 7.dp, tc)),
                        ) {
                            DesktopOdometerText(
                                targetValue = if (hasFraction && tc > 0.25f) exactBpm else exactBpm.roundToInt().toFloat(),
                                tenthsReveal = if (hasFraction) tc else 0f,
                                fontSize = odoSp,
                                fontWeight = FontWeight.Bold,
                                color = if (b.source.isLocal) amber else cs.onSurface,
                            )
                            Text(
                                text = "BPM",
                                fontSize = unitSp,
                                fontWeight = FontWeight.SemiBold,
                                color = lerp(if (b.source.isLocal) amber else cs.onSurface.copy(alpha = 0.88f), cs.primary, tc),
                                modifier = Modifier.padding(bottom = lerp(0.dp, 8.dp, tc)),
                            )
                        }

                        if (detailAlpha > 0.01f) {
                            Text(
                                text = "テンポ・キー解析",
                                style = MaterialTheme.typography.titleSmall,
                                color = cs.onSurfaceVariant,
                                modifier = Modifier
                                    .offset(x = 46.dp, y = 21.dp)
                                    .graphicsLayer { alpha = detailAlpha },
                            )
                            SonivaIconBtn(
                                iconPath = Ic.CLOSE,
                                size = 30.dp,
                                iconSize = 15.dp,
                                modifier = Modifier
                                    .align(Alignment.TopEnd)
                                    .padding(top = 16.dp, end = 16.dp)
                                    .graphicsLayer { alpha = detailAlpha },
                                onClick = onDismiss,
                            )

                            Column(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(start = 20.dp, end = 20.dp, top = 114.dp, bottom = 18.dp)
                                    .graphicsLayer { alpha = detailAlpha },
                                verticalArrangement = Arrangement.spacedBy(9.dp),
                            ) {
                                b.rangeSummary()?.let { rng ->
                                    Box(
                                        modifier = Modifier
                                            .clip(CircleShape)
                                            .background(cs.secondaryContainer)
                                            .padding(horizontal = 12.dp, vertical = 5.dp),
                                    ) {
                                        Text("BPM変化: $rng（リアルタイム追従）", style = MaterialTheme.typography.labelMedium, color = cs.onSecondaryContainer)
                                    }
                                }

                                if (b.key.isNotBlank() || camelot.isNotBlank()) {
                                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                                        if (camelot.isNotBlank()) {
                                            val badgeCol = Color(CamelotKey.badgeColor(camelot))
                                            Box(
                                                modifier = Modifier
                                                    .clip(CircleShape)
                                                    .background(badgeCol)
                                                    .padding(horizontal = 12.dp, vertical = 5.dp),
                                            ) {
                                                Text(
                                                    camelot,
                                                    style = MaterialTheme.typography.labelLarge.copy(fontFamily = SonivaFonts.mono, fontWeight = FontWeight.Bold),
                                                    color = Color(0xFF141218),
                                                )
                                            }
                                        }
                                        if (b.key.isNotBlank()) {
                                            Text("キー: ${b.key}", style = MaterialTheme.typography.titleSmall, color = cs.onSurface)
                                        }
                                    }
                                }

                                Text("ソース: ${b.source.label}", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)

                                if (b.source.isLocal) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(12.dp))
                                            .background(amber.copy(alpha = 0.14f))
                                            .padding(horizontal = 12.dp, vertical = 8.dp),
                                    ) {
                                        Text(BpmSource.LOCAL_CAUTION_NOTE, style = MaterialTheme.typography.bodySmall, color = amber)
                                    }
                                }
                                if (b.source.license.isNotBlank()) {
                                    Text(b.source.license, style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant.copy(alpha = 0.72f))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun copyTrackUrlToClipboard(song: Song, snack: SonivaSnackController) {
    val url = if (SoundCloud.isTrack(song.videoId)) {
        song.extra.ifBlank { "https://soundcloud.com" }
    } else "https://music.youtube.com/watch?v=${song.videoId}"
    try {
        Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(url), null)
    } catch (_: Throwable) { }
    snack.show("曲のリンクをコピーしました")
}

private fun lerpRect(a: Rect, b: Rect, t: Float): Rect = Rect(
    left = a.left + (b.left - a.left) * t,
    top = a.top + (b.top - a.top) * t,
    right = a.right + (b.right - a.right) * t,
    bottom = a.bottom + (b.bottom - a.bottom) * t,
)

private fun scaleRectAroundCenter(r: Rect, scale: Float): Rect {
    val hw = r.width * 0.5f * scale
    val hh = r.height * 0.5f * scale
    val cx = r.center.x
    val cy = r.center.y
    return Rect(cx - hw, cy - hh, cx + hw, cy + hh)
}

@Composable
private fun PlayerMenuActionRow(icon: String, label: String, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(cs.surfaceContainer)
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        SonivaIcon(icon, modifier = Modifier.size(19.dp), tint = cs.primary)
        Text(label, style = MaterialTheme.typography.bodyMedium, color = cs.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun PlayerLikeButton(
    song: Song,
    liked: Boolean,
    playerUi: SonivaPlayerUiState,
    snack: SonivaSnackController,
    compact: Boolean,
) {
    if (LocalTrackMeta.isLocal(song.videoId)) return
    val cs = MaterialTheme.colorScheme
    val popScale = remember { Animatable(1f) }
    var prevLiked by remember(song.videoId) { mutableStateOf(liked) }
    LaunchedEffect(liked) {
        if (liked != prevLiked) {
            prevLiked = liked
            if (liked) {
                popScale.snapTo(0.76f)
                popScale.animateTo(1f, spring(dampingRatio = 0.46f, stiffness = 420f))
            }
        }
    }
    SonivaIconBtn(
        iconPath = if (liked) Ic.FAV else Ic.FAV_O,
        size = if (compact) 34.dp else 40.dp,
        iconSize = if (compact) 19.dp else 22.dp,
        contentColor = if (liked) cs.primary else cs.onSurfaceVariant,
        modifier = Modifier.graphicsLayer {
            scaleX = popScale.value
            scaleY = popScale.value
        },
    ) {
        SonivaRuntime.bg({
            DesktopBootstrap.awaitServicesReady()
            if (SoundCloud.isTrack(song.videoId)) SoundCloud.like(SoundCloud.trackId(song.videoId), !liked)
            else YTM.like(song.videoId, !liked)
        }) { r ->
            if (r.isSuccess) {
                if (!liked) Player.likedIds.add(song.videoId) else Player.likedIds.remove(song.videoId)
                playerUi.syncFromPlayer()
                snack.show(if (!liked) "高く評価しました" else "高評価を取り消しました")
            } else {
                snack.show("ログインが必要です")
            }
        }
    }
}

@Composable
private fun PlayerMetaChip(
    icon: String,
    iconTint: Color,
    label: String,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)?,
) {
    val cs = MaterialTheme.colorScheme
    val isEv = PlayerTheme.isEverythingCtrl(DesktopMaterialThemeState.playerCtrlTheme) ||
        PlayerTheme.isEverythingArt(DesktopMaterialThemeState.playerArtTheme)
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.94f else 1f, M3.spatialFast(), label = "metaChSc")

    Row(
        modifier = modifier
            .graphicsLayer { scaleX = scale; scaleY = scale }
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
            .padding(horizontal = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        SonivaIcon(icon, modifier = Modifier.size(14.dp), tint = if (isEv && onClick != null) Color(Scheme.NOTHING_RED) else iconTint)
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium.copy(
                fontFamily = if (isEv) SonivaFonts.mono else SonivaFonts.sans,
                fontWeight = FontWeight.SemiBold,
            ),
            color = cs.onSurface,
        )
    }
}

@Composable
private fun PlayerTransportRow(
    playerUi: SonivaPlayerUiState,
    playSize: Dp,
    skipSize: Dp,
    edgeSize: Dp,
    settled: Boolean = true,
    extrasAlpha: Float = 1f,
    fullRects: FullPlayerMeasuredRects? = null,
) {
    val cs = MaterialTheme.colorScheme
    val ctrlTheme = DesktopMaterialThemeState.playerCtrlTheme
    val isSolid = PlayerTheme.isSolidCtrl(ctrlTheme)
    val isLean = PlayerTheme.isLeanCtrl(ctrlTheme)
    val isEv = PlayerTheme.isEverythingCtrl(ctrlTheme)
    val isMaterial = !isSolid && !isLean && !isEv
    val redCol = Color(Scheme.NOTHING_RED)
    val edgeActiveCol = if (isEv) redCol else cs.primary
    val sharedVis = if (settled) 1f else 0f

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SonivaIconBtn(
            iconPath = Ic.SHUFFLE,
            size = edgeSize,
            iconSize = 20.dp,
            containerColor = if (playerUi.shuffle) edgeActiveCol.copy(alpha = 0.18f) else Color.Transparent,
            contentColor = if (playerUi.shuffle) edgeActiveCol else cs.onSurfaceVariant,
            modifier = Modifier.graphicsLayer { alpha = extrasAlpha },
        ) { Player.toggleShuffle() }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(if (isSolid) 22.dp else 16.dp),
        ) {
            val skipBg = when {
                isSolid || isLean -> Color.Transparent
                isEv -> cs.inverseSurface
                else -> cs.secondaryContainer
            }
            val skipFg = when {
                isSolid || isLean -> cs.onSurface
                isEv -> cs.inverseOnSurface
                else -> cs.onSecondaryContainer
            }
            val skipBorder = if (isLean) cs.onSurface.copy(alpha = 0.65f) else Color.Transparent
            val skipBorderW = if (isLean) 1.5.dp else 0.dp
            val skipIconDp = if (isSolid) (skipSize.value * 0.62f).dp else (skipSize.value * 0.48f).dp

            SonivaIconBtn(
                iconPath = Ic.PREV,
                size = skipSize,
                iconSize = skipIconDp,
                containerColor = skipBg,
                contentColor = skipFg,
                borderColor = skipBorder,
                borderWidth = skipBorderW,
                modifier = Modifier
                    .onGloballyPositioned { fullRects?.prev = it.boundsInWindow() }
                    .graphicsLayer { alpha = sharedVis },
            ) { Player.previous() }

            val playBg = when {
                isSolid || isLean -> Color.Transparent
                isEv -> redCol
                else -> cs.primary
            }
            val playFg = when {
                isEv -> Color.White
                isSolid || isLean -> cs.onSurface
                else -> cs.onPrimary
            }
            val playBorder = if (isLean) cs.onSurface.copy(alpha = 0.85f) else Color.Transparent
            val playBorderW = if (isLean) 1.6.dp else 0.dp
            val playIconDp = if (isSolid) (playSize.value * 0.66f).dp else (playSize.value * 0.46f).dp
            // Material 3 Expressive: Circle when paused <-> soft squircle when playing!
            val playCorner by animateDpAsState(
                targetValue = if (isMaterial && playerUi.isPlaying) (playSize * 0.34f) else (playSize * 0.5f),
                animationSpec = M3.spatialFast(),
                label = "plCornerMorph",
            )
            val playInteraction = remember { MutableInteractionSource() }
            val playHovered by playInteraction.collectIsHoveredAsState()
            val playPressed by playInteraction.collectIsPressedAsState()
            val playScale by animateFloatAsState(
                targetValue = when {
                    playPressed -> 0.89f
                    playHovered -> 1.05f
                    else -> 1f
                },
                animationSpec = M3.spatialFast(),
                label = "plBtnScale",
            )
            val playShape = RoundedCornerShape(playCorner)

            Box(
                modifier = Modifier
                    .size(playSize)
                    .onGloballyPositioned { fullRects?.play = it.boundsInWindow() }
                    .graphicsLayer {
                        alpha = sharedVis
                        scaleX = playScale
                        scaleY = playScale
                    }
                    .clip(playShape)
                    .background(playBg)
                    .then(if (playBorderW > 0.dp) Modifier.border(playBorderW, playBorder, playShape) else Modifier)
                    .hoverable(playInteraction)
                    .pointerHoverIcon(PointerIcon.Hand)
                    .clickable(interactionSource = playInteraction, indication = null) { Player.toggle() },
                contentAlignment = Alignment.Center,
            ) {
                AnimatedContent(
                    targetState = playerUi.isPlaying,
                    transitionSpec = {
                        (scaleIn(M3.spatialFast(), initialScale = 0.68f) + fadeIn(tween(110)))
                            .togetherWith(scaleOut(tween(90), targetScale = 0.68f) + fadeOut(tween(90)))
                    },
                    label = "playPauseIconMorph",
                ) { playing ->
                    SonivaIcon(
                        pathData = if (playing) Ic.PAUSE else Ic.PLAY,
                        modifier = Modifier.size(playIconDp),
                        tint = playFg,
                    )
                }
            }

            SonivaIconBtn(
                iconPath = Ic.NEXT,
                size = skipSize,
                iconSize = skipIconDp,
                containerColor = skipBg,
                contentColor = skipFg,
                borderColor = skipBorder,
                borderWidth = skipBorderW,
                modifier = Modifier
                    .onGloballyPositioned { fullRects?.next = it.boundsInWindow() }
                    .graphicsLayer { alpha = sharedVis },
            ) { Player.next() }
        }

        SonivaIconBtn(
            iconPath = if (playerUi.repeat == Repeat.ONE) Ic.REPEAT_ONE else Ic.REPEAT,
            size = edgeSize,
            iconSize = 20.dp,
            containerColor = if (playerUi.repeat != Repeat.OFF) edgeActiveCol.copy(alpha = 0.18f) else Color.Transparent,
            contentColor = if (playerUi.repeat != Repeat.OFF) edgeActiveCol else cs.onSurfaceVariant,
            modifier = Modifier.graphicsLayer { alpha = extrasAlpha },
        ) { Player.cycleRepeat() }
    }
}

/** Mobile Player Bottom Tab Strip: [次に再生 | 歌詞 | 関連] adapting across Dark / Light Everything / Material. */
@Composable
private fun PlayerBottomTabStrip(
    activeStage: Int,
    onToggleStage: (Int) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val isEv = PlayerTheme.isEverythingCtrl(DesktopMaterialThemeState.playerCtrlTheme) ||
        PlayerTheme.isEverythingArt(DesktopMaterialThemeState.playerArtTheme)
    val items = remember {
        listOf(
            Triple(1, "次に再生", Ic.QUEUE),
            Triple(2, "歌詞", Ic.LYRICS),
            Triple(3, "関連", Ic.EXPLORE),
        )
    }
    val slotW = 110.dp
    val pad = 4.dp
    val selIdx = items.indexOfFirst { it.first == activeStage }
    var prevIdx by remember { mutableStateOf(selIdx.coerceAtLeast(0)) }
    val movingRight = selIdx >= prevIdx
    if (selIdx >= 0 && selIdx != prevIdx) prevIdx = selIdx

    val targetLeft = if (selIdx >= 0) pad + slotW * selIdx else pad + slotW * prevIdx
    val targetRight = targetLeft + slotW
    val animLeft by animateDpAsState(targetLeft, if (movingRight) M3.liquidSoft() else M3.spatialFast(), label = "plTabL")
    val animRight by animateDpAsState(targetRight, if (movingRight) M3.spatialFast() else M3.liquidSoft(), label = "plTabR")
    val indAlpha by animateFloatAsState(if (selIdx >= 0) 1f else 0f, M3.effectsDefault(), label = "plTabA")

    Box(
        modifier = Modifier
            .width(slotW * items.size + pad * 2)
            .height(42.dp)
            .clip(CircleShape)
            .sonivaFrostedSurface(
                fillColor = if (isEv) cs.surfaceContainer else cs.surfaceContainerHigh.copy(alpha = 0.62f),
                cornerRadius = 99.dp,
                blurRadius = 16.dp,
            )
            .then(if (isEv) Modifier.border(1.dp, cs.outline, CircleShape) else Modifier),
    ) {
        if (indAlpha > 0.01f) {
            val pillW = (animRight - animLeft).coerceAtLeast(24.dp)
            Box(
                modifier = Modifier
                    .offset(x = animLeft)
                    .align(Alignment.CenterStart)
                    .width(pillW)
                    .height(34.dp)
                    .graphicsLayer { alpha = indAlpha }
                    .clip(CircleShape)
                    .background(if (isEv) cs.inverseSurface else cs.primaryContainer),
            )
        }
        Row(
            modifier = Modifier.fillMaxSize().padding(horizontal = pad),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            items.forEachIndexed { idx, (id, label, icon) ->
                val selected = selIdx == idx
                val fg by animateColorAsState(
                    targetValue = when {
                        selected && isEv -> cs.inverseOnSurface
                        selected -> cs.onPrimaryContainer
                        else -> cs.onSurface.copy(alpha = 0.88f)
                    },
                    animationSpec = tween(150),
                    label = "plTabFg",
                )
                Row(
                    modifier = Modifier
                        .width(slotW)
                        .height(34.dp)
                        .clip(CircleShape)
                        .pointerHoverIcon(PointerIcon.Hand)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                        ) { onToggleStage(id) },
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    SonivaIcon(icon, modifier = Modifier.size(16.5.dp), tint = fg)
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = label,
                        fontSize = 12.5.sp,
                        fontFamily = if (isEv) SonivaFonts.mono else SonivaFonts.sans,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                        color = fg,
                    )
                }
            }
        }
    }
}

/** Inline Queue Stage (次に再生) matching Mobile PlayerView Queue rows. */
@Composable
private fun PlayerQueueStage(playerUi: SonivaPlayerUiState) {
    val cs = MaterialTheme.colorScheme
    val listState = rememberLazyListState()
    LaunchedEffect(playerUi.queueIndex) {
        if (playerUi.queueIndex in playerUi.queue.indices) {
            listState.scrollToItem((playerUi.queueIndex - 1).coerceAtLeast(0))
        }
    }

    LazyColumn(
        state = listState,
        modifier = Modifier
            .fillMaxSize()
            .mouseDragScroll(listState, Orientation.Vertical)
            .playerStageVerticalFadeMask(state = listState, topFade = 24.dp, bottomFade = 36.dp),
        contentPadding = PaddingValues(vertical = 8.dp, horizontal = 4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        itemsIndexed(playerUi.queue) { idx, sg ->
            val isCur = idx == playerUi.queueIndex
            val interaction = remember { MutableInteractionSource() }
            val hovered by interaction.collectIsHoveredAsState()
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(M3.L))
                    .background(
                        when {
                            isCur -> cs.onSurface.copy(alpha = 0.13f)
                            hovered -> cs.onSurface.copy(alpha = 0.07f)
                            else -> Color.Transparent
                        },
                    )
                    .hoverable(interaction)
                    .pointerHoverIcon(PointerIcon.Hand)
                    .clickable(interactionSource = interaction, indication = null) { Player.playAt(idx) }
                    .padding(horizontal = 12.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                SonivaArtwork(url = sg.thumb, modifier = Modifier.size(48.dp), cornerRadius = 8.dp, fetchSizePx = 120)
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = sg.title,
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = if (isCur) FontWeight.Bold else FontWeight.Medium),
                        color = if (isCur) cs.primary else cs.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = sg.artistText,
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (hovered && !isCur) {
                    SonivaIconBtn(Ic.CLOSE, size = 28.dp, iconSize = 15.dp) {
                        Player.removeAt(idx)
                        playerUi.syncFromPlayer()
                    }
                } else if (sg.durationSec > 0) {
                    Text(fmtTimeMs(sg.durationSec * 1000L), style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant)
                }
            }
        }
    }
}

/**
 * Inline Synced Lyrics Stage with significantly enlarged typography:
 *  - Synced sizes: 小=26.sp, 標準(中)=32.sp (one full step larger than old 特大 28.4sp!), 大=38.sp, 特大=44.sp
 *  - Plain unsynced sizes: 20.sp / 24.sp / 28.sp / 32.sp
 */
@Composable
fun SyncedLyricsStage(
    playerUi: SonivaPlayerUiState,
    onImportLrc: () -> Unit,
) {
    val _rev = DesktopMaterialThemeState.prefsRev
    val cs = MaterialTheme.colorScheme
    val lyr = playerUi.currentLyrics
    val resolved = playerUi.lyricsResolved

    if (!resolved && lyr == null) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("歌詞を検索中…", style = MaterialTheme.typography.bodyLarge, color = cs.onSurfaceVariant)
        }
        return
    }
    if (lyr == null || (lyr.lines.isEmpty() && lyr.plainText.isBlank())) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("この曲の歌詞は見つかりませんでした", style = MaterialTheme.typography.bodyLarge, color = cs.onSurfaceVariant)
                SonivaPillButton("ローカル .lrc を読み込む", Ic.LYRICS, primary = false, tonal = true, onClick = onImportLrc)
            }
        }
        return
    }

    val activeIdx = remember(lyr, playerUi.positionMs) {
        if (!lyr.isSynced) -1
        else lyr.lines.indexOfLast { playerUi.positionMs + 90L >= it.startMs }
    }
    val listState = rememberLazyListState()
    val fontFam = if (lyr.subeanaStyle) SonivaFonts.genZen else SonivaFonts.sans
    val syncedSp = when (Prefs.lyricsFontSize) {
        0 -> 26.sp
        2 -> 38.sp
        3 -> 44.sp
        else -> 32.sp // 標準 (中) — larger than previous 特大 (28.4sp)!
    }
    val plainSp = when (Prefs.lyricsFontSize) {
        0 -> 20.sp
        2 -> 28.sp
        3 -> 32.sp
        else -> 24.sp
    }
    val centerAlign = Prefs.lyricsCenterAlign
    val textAlign = if (centerAlign) TextAlign.Center else TextAlign.Start

    // Mobile TopDownRevealBox (`PlayerView.kt:1895`): soft top-to-bottom 64dp DstIn reveal curtain when lyrics arrive!
    var revealTarget by remember(lyr) { mutableStateOf(0f) }
    LaunchedEffect(lyr) { revealTarget = 1f }
    val revealP by animateFloatAsState(revealTarget, M3.effectsSlow(), label = "lyrRevealP")

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val viewportHalfPx = constraints.maxHeight / 2
        LaunchedEffect(activeIdx, lyr) {
            if (lyr.isSynced && activeIdx >= 0) {
                val targetItem = activeIdx + 1
                try {
                    listState.animateScrollToItem(targetItem, scrollOffset = -(viewportHalfPx - 56).coerceAtLeast(0))
                } catch (_: Throwable) { }
            }
        }

        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .mouseDragScroll(listState, Orientation.Vertical)
                .playerStageVerticalFadeMask(state = listState, topFade = 28.dp, bottomFade = 42.dp)
                .then(
                    if (revealP < 0.992f) {
                        Modifier
                            .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                            .drawWithContent {
                                drawContent()
                                val h = size.height.coerceAtLeast(1f)
                                val band = 64.dp.toPx()
                                val edgeY = revealP * (h + band)
                                val s0 = ((edgeY - band).coerceAtLeast(0f) / h).coerceIn(0f, 0.999f)
                                val s1 = (edgeY / h).coerceIn(s0 + 0.001f, 1f)
                                drawRect(
                                    brush = Brush.verticalGradient(
                                        0f to Color.Black,
                                        s0 to Color.Black,
                                        s1 to Color.Transparent,
                                        1f to Color.Transparent,
                                    ),
                                    blendMode = BlendMode.DstIn,
                                )
                            }
                    } else Modifier,
                ),
            contentPadding = PaddingValues(top = 32.dp, bottom = 160.dp, start = 12.dp, end = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
            horizontalAlignment = if (centerAlign) Alignment.CenterHorizontally else Alignment.Start,
        ) {
            item {
                Row(
                    modifier = Modifier
                        .clip(CircleShape)
                        .sonivaFrostedSurface(cs.surfaceContainerHigh.copy(alpha = 0.58f), 99.dp, blurRadius = 12.dp)
                        .padding(horizontal = 12.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    SonivaIcon(Ic.LYRICS, modifier = Modifier.size(14.dp), tint = cs.primary)
                    Text(lyr.formatLabel, style = MaterialTheme.typography.labelMedium, color = cs.onSurfaceVariant)
                }
            }

            if (lyr.isSynced) {
                itemsIndexed(lyr.lines) { idx, line ->
                    val isActive = idx == activeIdx
                    val dist = abs(idx - activeIdx)
                    val isPast = activeIdx >= 0 && idx < activeIdx
                    val targetAlpha = when {
                        isActive -> 1f
                        isPast -> if (dist == 1) 0.30f else 0.22f
                        else -> if (dist == 1) 0.48f else 0.34f
                    }
                    val alpha by animateFloatAsState(targetAlpha, tween(210), label = "lyrA")
                    val scale by animateFloatAsState(
                        targetValue = if (isActive) 1f else 0.86f,
                        animationSpec = M3.liquid(),
                        label = "lyrS",
                    )
                    Text(
                        text = line.text.ifBlank { "♪" },
                        fontFamily = fontFam,
                        fontSize = syncedSp,
                        lineHeight = syncedSp * 1.34f,
                        fontWeight = FontWeight.Bold,
                        textAlign = textAlign,
                        color = cs.onSurface.copy(alpha = alpha),
                        modifier = Modifier
                            .fillMaxWidth()
                            .graphicsLayer {
                                scaleX = scale
                                scaleY = scale
                                transformOrigin = TransformOrigin(if (centerAlign) 0.5f else 0f, 0.5f)
                            }
                            .clip(RoundedCornerShape(14.dp))
                            .pointerHoverIcon(PointerIcon.Hand)
                            .clickable { Player.seekTo(line.startMs) }
                            .padding(vertical = 6.dp, horizontal = 8.dp),
                    )
                }
            } else {
                items(lyr.plainText.lines()) { ln ->
                    Text(
                        text = ln.ifEmpty { " " },
                        fontFamily = fontFam,
                        fontSize = plainSp,
                        lineHeight = plainSp * 1.48f,
                        textAlign = textAlign,
                        color = cs.onSurface.copy(alpha = 0.90f),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }

            if (lyr.footer.isNotBlank()) {
                item {
                    Spacer(Modifier.height(8.dp))
                    HorizontalDivider(color = cs.onSurface.copy(alpha = 0.14f))
                    Spacer(Modifier.height(6.dp))
                    Text(lyr.footer, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant.copy(alpha = 0.7f))
                }
            }
        }
    }
}

/** Inline Related Tracks Stage (関連) inside Full Player. */
@Composable
private fun PlayerRelatedStage(
    song: Song,
    relatedBrowseId: String?,
    currentVideoId: String,
    onBrowse: (BrowseRoute) -> Unit,
    snack: SonivaSnackController,
) {
    val cs = MaterialTheme.colorScheme
    var loading by remember(song.videoId, relatedBrowseId) { mutableStateOf(true) }
    var shelves by remember(song.videoId, relatedBrowseId) { mutableStateOf<List<Shelf>>(emptyList()) }

    LaunchedEffect(song.videoId, relatedBrowseId) {
        loading = true
        SonivaRuntime.bg({
            when {
                LocalTrackMeta.isLocal(song.videoId) -> emptyList()
                SoundCloud.isTrack(song.videoId) -> {
                    val rel = SoundCloud.related(SoundCloud.trackId(song.videoId))
                    if (rel.isNotEmpty()) listOf(Shelf("関連トラック", rel, listStyle = true)) else emptyList()
                }
                !relatedBrowseId.isNullOrBlank() -> YTM.related(relatedBrowseId)
                else -> {
                    val wq = YTM.next(song.videoId)
                    val rid = wq.relatedId
                    if (!rid.isNullOrBlank()) YTM.related(rid)
                    else {
                        val songs = wq.songs.filter { it.videoId != song.videoId }
                        if (songs.isNotEmpty()) listOf(Shelf("おすすめの曲", songs, listStyle = true)) else emptyList()
                    }
                }
            }
        }) { r ->
            shelves = r.getOrNull().orEmpty().filter { it.items.isNotEmpty() }
            loading = false
        }
    }

    if (loading) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("関連コンテンツを読み込み中…", color = cs.onSurfaceVariant)
        }
        return
    }
    if (shelves.isEmpty()) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("関連コンテンツはありません", color = cs.onSurfaceVariant)
        }
        return
    }

    val relListState = rememberLazyListState()
    LazyColumn(
        state = relListState,
        modifier = Modifier
            .fillMaxSize()
            .mouseDragScroll(relListState, Orientation.Vertical)
            .playerStageVerticalFadeMask(state = relListState, topFade = 24.dp, bottomFade = 36.dp),
        contentPadding = PaddingValues(vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        items(shelves) { sh ->
            val songs = sh.items.filterIsInstance<Song>()
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(sh.title.ifBlank { "関連" }, style = MaterialTheme.typography.titleMedium, color = cs.onSurface, modifier = Modifier.padding(horizontal = 8.dp))
                if (songs.isNotEmpty()) {
                    songs.take(12).forEachIndexed { idx, sg ->
                        DesktopTrackRow(
                            song = sg,
                            index = -1,
                            currentVideoId = currentVideoId,
                            onPlay = { Player.playQueue(songs, idx, sh.title) },
                            onQueueNext = { Player.playNext(sg); snack.show("次に再生へ追加しました") },
                        )
                    }
                } else {
                    val relRowState = rememberLazyListState()
                    LazyRow(
                        state = relRowState,
                        modifier = Modifier.mouseDragScroll(relRowState, Orientation.Horizontal),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        items(sh.items) { it -> DesktopMediaCard(it, emptyList(), onBrowse) }
                    }
                }
            }
        }
    }
}

/** Real-time 60fps PC-Dense GPU Audio Spectrum backdrop powered by :core [SpectrumTap] & [SpectrumMath]. */
@Composable
fun PlayerBackdropSpectrum(
    accentColor: Color,
    isPlaying: Boolean,
    syntheticPreview: Boolean = false,
    dotMatrixMode: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val _rev = DesktopMaterialThemeState.prefsRev
    val density = LocalDensity.current
    var frameTick by remember { mutableStateOf(0L) }
    var canvasWidthPx by remember { mutableStateOf(0f) }
    var activeBars by remember { mutableStateOf(DesktopMaterialThemeState.spectrumDensity.coerceIn(SpectrumParams.MIN_BARS, SpectrumParams.MAX_RENDER_BARS)) }
    val pcmBuf = remember { FloatArray(SpectrumMath.FFT_SIZE) }
    val reBuf = remember { FloatArray(SpectrumMath.FFT_SIZE) }
    val imBuf = remember { FloatArray(SpectrumMath.FFT_SIZE) }
    val logBands = remember { FloatArray(SpectrumMath.MAX_BANDS) }
    val targetBands = remember { FloatArray(SpectrumMath.MAX_BANDS) }
    val liveBands = remember { FloatArray(SpectrumMath.MAX_BANDS) }
    val trail1 = remember { FloatArray(SpectrumMath.MAX_BANDS) }
    val trail2 = remember { FloatArray(SpectrumMath.MAX_BANDS) }
    val trail3 = remember { FloatArray(SpectrumMath.MAX_BANDS) }
    val scratch = remember { FloatArray(SpectrumMath.MAX_BANDS) }
    val agcRef = remember { floatArrayOf(0.08f) }

    DisposableEffect(syntheticPreview) {
        if (!syntheticPreview) SpectrumTap.activeReaders++
        onDispose {
            if (!syntheticPreview) SpectrumTap.activeReaders = (SpectrumTap.activeReaders - 1).coerceAtLeast(0)
        }
    }

    LaunchedEffect(isPlaying, syntheticPreview) {
        var lastNs = System.nanoTime()
        while (true) {
            val baseDensity = DesktopMaterialThemeState.spectrumDensity.coerceIn(SpectrumParams.MIN_BARS, SpectrumParams.MAX_BARS)
            val desired = if (canvasWidthPx > 16f) {
                DesktopWaveformDensityMath.targetSpectrumBars(canvasWidthPx, density.density, baseDensity)
            } else baseDensity
            if (desired != activeBars) {
                val old = activeBars
                activeBars = desired
                SpectrumParams.resampleBands(liveBands, old, liveBands, desired, scratch)
                SpectrumParams.resampleBands(trail1, old, trail1, desired, scratch)
                SpectrumParams.resampleBands(trail2, old, trail2, desired, scratch)
                SpectrumParams.resampleBands(trail3, old, trail3, desired, scratch)
            }
            val nCur = activeBars.coerceIn(SpectrumParams.MIN_BARS, SpectrumParams.MAX_RENDER_BARS)
            var peak = 0f
            for (i in 0 until nCur) if (liveBands[i] > peak) peak = liveBands[i]
            if (!isPlaying && !syntheticPreview && peak < 0.003f) {
                delay(120L)
                lastNs = System.nanoTime()
                continue
            }
            withFrameNanos { nowNs ->
                val dt = ((nowNs - lastNs) / 1_000_000_000f).coerceIn(0.004f, 0.08f)
                lastNs = nowNs
                val n = activeBars.coerceIn(SpectrumParams.MIN_BARS, SpectrumParams.MAX_RENDER_BARS)
                if (syntheticPreview) {
                    SpectrumMath.syntheticLogBands(nowNs / 1_000_000_000f, 0.82f, logBands, n)
                } else {
                    val sr = if (isPlaying) SpectrumTap.readSpeakerWindow(pcmBuf, SpectrumMath.FFT_SIZE) else 0
                    if (sr > 0) SpectrumMath.fftLogBands(pcmBuf, sr, reBuf, imBuf, logBands, n, agcRef)
                    else logBands.fill(0f, 0, n)
                }
                SpectrumMath.arrangeLayout(logBands, DesktopMaterialThemeState.spectrumLayout, targetBands, n)
                SpectrumMath.smoothStep(liveBands, targetBands, dt, DesktopMaterialThemeState.spectrumSmoothPct, n, scratch)
                if (DesktopMaterialThemeState.spectrumMotionBlur) {
                    SpectrumMath.stepMotionTrails(liveBands, trail1, trail2, trail3, dt, n)
                }
                frameTick = nowNs
            }
        }
    }

    val redCol = Color(Scheme.NOTHING_RED)
    Canvas(modifier = modifier) {
        val _t = frameTick
        if (abs(size.width - canvasWidthPx) > 8f) canvasWidthPx = size.width
        val n = activeBars.coerceIn(SpectrumParams.MIN_BARS, SpectrumParams.MAX_RENDER_BARS)
        if (n <= 0 || size.width <= 1f || size.height <= 1f) return@Canvas
        val pitch = size.width / n
        val bw = (pitch * SpectrumParams.barWidthRatio(DesktopMaterialThemeState.spectrumGap)).coerceAtLeast(1.5f)
        val maxH = size.height * SpectrumParams.heightScale(DesktopMaterialThemeState.spectrumHeight)
        val baseAlpha = SpectrumParams.opacityScale(DesktopMaterialThemeState.spectrumOpacity)
        val motionBlur = DesktopMaterialThemeState.spectrumMotionBlur

        if (dotMatrixMode) {
            val dotR = (bw * 0.42f).coerceIn(1.5f, 4.2f)
            val stepY = dotR * 2.65f
            for (i in 0 until n) {
                val cx = i * pitch + pitch * 0.5f
                val h = (liveBands[i] * maxH).coerceAtLeast(0f)
                val dots = (h / stepY).toInt()
                for (d in 0 until dots) {
                    val isPeak = d == dots - 1 && dots >= 3
                    val col = if (isPeak) redCol.copy(alpha = (baseAlpha * 1.25f).coerceIn(0f, 1f)) else accentColor.copy(alpha = baseAlpha)
                    drawCircle(col, dotR, Offset(cx, size.height - (d + 0.6f) * stepY))
                }
            }
            return@Canvas
        }

        for (i in 0 until n) {
            val x = i * pitch + (pitch - bw) * 0.5f
            if (motionBlur) {
                val h3 = (trail3[i] * maxH).coerceAtLeast(0f)
                if (h3 > 2f) drawRoundRect(accentColor.copy(alpha = baseAlpha * 0.18f), Offset(x, size.height - h3), Size(bw, h3), CornerRadius(bw * 0.5f))
                val h2 = (trail2[i] * maxH).coerceAtLeast(0f)
                if (h2 > 2f) drawRoundRect(accentColor.copy(alpha = baseAlpha * 0.30f), Offset(x, size.height - h2), Size(bw, h2), CornerRadius(bw * 0.5f))
                val h1 = (trail1[i] * maxH).coerceAtLeast(0f)
                if (h1 > 2f) drawRoundRect(accentColor.copy(alpha = baseAlpha * 0.45f), Offset(x, size.height - h1), Size(bw, h1), CornerRadius(bw * 0.5f))
            }
            val h = (liveBands[i] * maxH).coerceAtLeast(2f)
            drawRoundRect(
                color = accentColor.copy(alpha = baseAlpha),
                topLeft = Offset(x, size.height - h),
                size = Size(bw, h),
                cornerRadius = CornerRadius(bw * 0.5f, bw * 0.5f),
            )
        }
    }
}
