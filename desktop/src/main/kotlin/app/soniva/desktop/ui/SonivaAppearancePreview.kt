package app.soniva.desktop.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.soniva.PlayerTheme
import app.soniva.Prefs
import app.soniva.SpectrumParams
import app.soniva.WaveformPos
import app.soniva.player.History
import app.soniva.player.SpectrumMath
import app.soniva.player.SpectrumTap
import app.soniva.player.WaveformMath
import app.soniva.ui.ColorMath
import app.soniva.ui.HomeCategoryBg
import app.soniva.ui.Ic
import app.soniva.ui.Scheme
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Exact Desktop port of Mobile `PreviewFocus` (`PlayerThemePreviewView.kt`):
 * Changing any Appearance setting smoothly zooms & pans the dual preview camera onto the affected
 * region at 100-240+ FPS!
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
 * Exact Desktop port of Mobile `HomePreviewGridMath` (`PlayerThemePreviewView.kt:212-307`):
 *  - Computes persistent-ID Speed Dial square tiles extending cleanly PAST the right edge of the Home preview card
 *    (`外まで並んでる感じ`, clipped by the preview frame just like the real scrolling horizontal Speed Dial!).
 *  - Interpolates persistent tile positions smoothly when `speedDialRows` changes (`1..4`).
 */
object DesktopHomePreviewGridMath {
    const val DICE_ID = -1

    data class TileSlot(val id: Int, val left: Float, val top: Float, val size: Float, val alpha: Float = 1f)
    data class GridLayout(val tiles: List<TileSlot>, val gridBottom: Float)

    fun computeOverflowing(
        cardW: Float,
        u: Float,
        lp: Float,
        leftPad: Float,
        gridTop: Float,
        maxGridH: Float,
        rows: Int,
    ): GridLayout {
        val rCount = rows.coerceIn(1, 4)
        val innerW = (cardW - leftPad * 2f).coerceAtLeast(36f)
        val tileGap = (if (rCount >= 4) 3.0f else 4.2f) * u
        // Fractional visible columns (e.g. 2.55 in portrait, 5.35 in landscape) ensure tiles naturally extend past right edge!
        val visCols = 2.55f + (5.35f - 2.55f) * lp.coerceIn(0f, 1f)
        val maxTileW = (innerW - tileGap * 2f) / visCols
        val maxTileH = (maxGridH - tileGap * (rCount - 1)) / rCount.toFloat()
        val tileSz = min(maxTileW, maxTileH).coerceAtLeast(10f * u)
        val gridH = tileSz * rCount + tileGap * (rCount - 1)
        // Always generate enough columns so the rightmost column extends cleanly beyond `cardW`!
        val colsToDraw = (((cardW - leftPad) / (tileSz + tileGap)).toInt() + 2).coerceIn(4, 10)
        val diceCol = (colsToDraw - 2).coerceAtLeast(2)
        val out = ArrayList<TileSlot>(colsToDraw * rCount)
        var idx = 0
        for (c in 0 until colsToDraw) {
            for (r in 0 until rCount) {
                val tx = leftPad + c * (tileSz + tileGap)
                val ty = gridTop + r * (tileSz + tileGap)
                if (c == diceCol && r == rCount - 1) {
                    out.add(TileSlot(DICE_ID, tx, ty, tileSz, 1f))
                } else {
                    out.add(TileSlot(idx++, tx, ty, tileSz, 1f))
                }
            }
        }
        return GridLayout(out, gridTop + gridH)
    }

    fun interpolate(from: List<TileSlot>, to: List<TileSlot>, tRaw: Float): List<TileSlot> {
        val t = tRaw.coerceIn(0f, 1f)
        if (from.isEmpty() || t >= 0.999f) return to
        if (t <= 0.001f) return from
        val fromMap = HashMap<Int, TileSlot>(from.size * 2).apply { for (s in from) put(s.id, s) }
        val toMap = HashMap<Int, TileSlot>(to.size * 2).apply { for (s in to) put(s.id, s) }
        val out = ArrayList<TileSlot>(max(from.size, to.size) + 4)

        val exitAlpha = (1f - t * 1.45f).coerceIn(0f, 1f)
        if (exitAlpha > 0.01f) {
            val shrink = 1f - 0.15f * t
            for (f in from) {
                if (!toMap.containsKey(f.id)) {
                    val ns = f.size * shrink
                    val d = (f.size - ns) * 0.5f
                    out.add(TileSlot(f.id, f.left + d, f.top + d, ns, f.alpha * exitAlpha))
                }
            }
        }
        val enterAlpha = ((t - 0.12f) / 0.88f).coerceIn(0f, 1f)
        val enterScale = 0.85f + 0.15f * t
        for (dst in to) {
            val src = fromMap[dst.id]
            if (src != null) {
                out.add(
                    TileSlot(
                        id = dst.id,
                        left = src.left + (dst.left - src.left) * t,
                        top = src.top + (dst.top - src.top) * t,
                        size = src.size + (dst.size - src.size) * t,
                        alpha = src.alpha + (dst.alpha - src.alpha) * t,
                    ),
                )
            } else if (enterAlpha > 0.01f) {
                val ns = dst.size * enterScale
                val d = (dst.size - ns) * 0.5f
                out.add(TileSlot(dst.id, dst.left + d, dst.top + d, ns, dst.alpha * enterAlpha))
            }
        }
        return out
    }
}

/** Pre-parsed 24x24 vector icon paths used inside the 144+ FPS Canvas theme preview (zero per-frame PathParser allocs!). */
private class PreviewVectorPaths {
    val down = parse(Ic.DOWN)
    val eq = parse(Ic.EQUALIZER)
    val speaker = parse(Ic.SPEAKER)
    val more = parse(Ic.MORE)
    val fav = parse(Ic.FAV_O)
    val playlistAdd = parse(Ic.PLAYLIST_ADD)
    val share = parse(Ic.SHARE)
    val circlePlay = parse(Ic.CIRCLE_PLAY)
    val doubleNote = parse(Ic.DOUBLE_NOTE)
    val shuffle = parse(Ic.SHUFFLE)
    val prev = parse(Ic.PREV)
    val play = parse(Ic.PLAY)
    val pause = parse(Ic.PAUSE)
    val next = parse(Ic.NEXT)
    val repeat = parse(Ic.REPEAT)
    val queue = parse(Ic.QUEUE)
    val lyrics = parse(Ic.LYRICS)
    val explore = parse(Ic.EXPLORE)
    val home = parse(Ic.HOME)
    val search = parse(Ic.SEARCH)
    val library = parse(Ic.LIBRARY_O)
    val settings = parse(Ic.SETTINGS)
    val account = parse(Ic.ACCOUNT)
    val brandCookie = parse(SonivaBrandIcon.COOKIE_PATH)
    val brandPlay = parse(SonivaBrandIcon.PLAY_PATH)

    private fun parse(d: String): Path = PathParser().parsePathString(d).toPath()
}

private fun DrawScope.drawPreviewIcon(path: Path, cx: Float, cy: Float, sizePx: Float, color: Color) {
    if (color.alpha <= 0.005f || sizePx <= 0.5f) return
    val sc = sizePx / 24f
    withTransform({
        translate(cx, cy)
        scale(sc, sc, Offset.Zero)
        translate(-12f, -12f)
    }) {
        drawPath(path, color = color)
    }
}

private fun DrawScope.drawCroppedBitmap(bmp: ImageBitmap, dst: Rect, alpha: Float = 1f) {
    if (alpha <= 0.005f || dst.width < 1f || dst.height < 1f) return
    val bw = bmp.width.toFloat().coerceAtLeast(1f)
    val bh = bmp.height.toFloat().coerceAtLeast(1f)
    val sc = max(dst.width / bw, dst.height / bh)
    val dw = (bw * sc).roundToInt().coerceAtLeast(1)
    val dh = (bh * sc).roundToInt().coerceAtLeast(1)
    val ox = (dst.left + (dst.width - dw) * 0.5f).roundToInt()
    val oy = (dst.top + (dst.height - dh) * 0.5f).roundToInt()
    clipRect(dst.left, dst.top, dst.right, dst.bottom) {
        drawImage(
            image = bmp,
            dstOffset = IntOffset(ox, oy),
            dstSize = IntSize(dw, dh),
            alpha = alpha.coerceIn(0f, 1f),
        )
    }
}

private fun DrawScope.drawPreviewLabel(
    measurer: TextMeasurer,
    text: String,
    x: Float,
    yCenter: Float,
    maxW: Float,
    sizePx: Float,
    color: Color,
    family: FontFamily,
    weight: FontWeight,
    align: Int = 0, // 0=Left, 1=Center, 2=Right
) {
    if (text.isEmpty() || color.alpha <= 0.005f || maxW <= 2f || sizePx < 3f) return
    val sp = (sizePx / density).coerceIn(4f, 36f).sp
    val res: TextLayoutResult = measurer.measure(
        text = text,
        style = TextStyle(fontFamily = family, fontSize = sp, fontWeight = weight, color = color),
        overflow = TextOverflow.Ellipsis,
        maxLines = 1,
        constraints = Constraints(maxWidth = maxW.roundToInt().coerceAtLeast(4)),
    )
    val drawX = when (align) {
        1 -> x - res.size.width * 0.5f
        2 -> x - res.size.width
        else -> x
    }
    drawText(res, color = color, topLeft = Offset(drawX, yCenter - res.size.height * 0.5f))
}

/**
 * 1:1 Mobile `PlayerThemePreviewView.kt` Port rendered on GPU Canvas at 100-240+ FPS:
 *  - Simultaneous Live Home + Now Playing Replicas morphing continuously between Horizontal (`横`, default) and Portrait (`縦`).
 *  - ZERO missing parts and ZERO content differences between `横` and `縦` — EVERY Now Playing element (Top Bar, Spectrum,
 *    Themed Jacket, Title/Artist + Like/Add/Share, 3 Chips, Multi-Theme Seekbar + Waveform + Timestamps, 5-Button Transport,
 *    and 3 Bottom Stage Tabs) glides continuously in one GPU pass!
 *  - Home Preview Speed Dial overflows cleanly past the right edge (`外まで並んでる感じ`) with real cached album covers + Dice tile
 *    and persistent-tile glide animation when switching `1..4` rows!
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
    val paths = remember { PreviewVectorPaths() }
    val measurer = rememberTextMeasurer()

    var landscapeMode by remember { mutableStateOf(true) }
    val landP by animateFloatAsState(if (landscapeMode) 1f else 0f, M3.liquid(), label = "pvLandP")

    val thumbUrl = playerUi.current?.thumb
    var coverBmp by remember(thumbUrl) { mutableStateOf<ImageBitmap?>(DesktopArtCache.getBestCached(thumbUrl, 300)?.first?.bitmap) }
    var blurBmp by remember(thumbUrl) { mutableStateOf<ImageBitmap?>(null) }
    var nothingFrost by remember(thumbUrl) { mutableStateOf<DesktopNothingAtmosphere.FrostPair?>(DesktopArtCache.getCachedNothingFrost(thumbUrl)) }
    var solidLandPair by remember(thumbUrl) { mutableStateOf<DesktopSolidBleed.PairBitmap?>(null) }
    var solidPortPair by remember(thumbUrl) { mutableStateOf<DesktopSolidBleed.PairBitmap?>(null) }
    LaunchedEffect(thumbUrl) {
        if (!thumbUrl.isNullOrBlank()) {
            DesktopArtCache.loadAsync(thumbUrl, 300, extractSeed = false) { loaded ->
                if (loaded != null) coverBmp = loaded.bitmap
            }
            DesktopArtCache.loadNothingFrostPairAsync(thumbUrl) { nothingFrost = it }
            DesktopArtCache.loadSolidBleedAsync(thumbUrl, 360, 210, 0.25f, 0.50f, landscape = true) { solidLandPair = it }
            DesktopArtCache.loadSolidBleedAsync(thumbUrl, 210, 360, 0.50f, 0.31f, landscape = false) { solidPortPair = it }
        } else {
            coverBmp = null
            nothingFrost = null
            solidLandPair = null
            solidPortPair = null
        }
        DesktopArtCache.loadBlurredBackdropAsync(thumbUrl) { blurBmp = it }
    }

    // Real cached album jackets for the overflowing Speed Dial preview grid
    val speedDialThumbs = remember(thumbUrl, coverBmp) {
        buildList {
            if (coverBmp != null) add(coverBmp!!)
            val hist = History.list().take(12)
            for (s in hist) {
                val u = s.thumb ?: continue
                if (u == thumbUrl) continue
                DesktopArtCache.getBestCached(u, 220)?.first?.bitmap?.let { add(it) }
                if (size >= 8) break
            }
        }
    }

    val homeFocused = focus == PreviewFocus.FULL || focus == PreviewFocus.SPEED_DIAL
    val playerFocused = focus == PreviewFocus.FULL || focus == PreviewFocus.ARTWORK || focus == PreviewFocus.CONTROLS || focus == PreviewFocus.SPECTRUM
    val homeAlpha by animateFloatAsState(if (homeFocused) 1f else 0.28f, M3.effectsDefault(), label = "pvHomeA")
    val playerAlpha by animateFloatAsState(if (playerFocused) 1f else 0.28f, M3.effectsDefault(), label = "pvPlA")
    val homeScale by animateFloatAsState(if (homeFocused) 1f else 0.96f, M3.spatialDefault(), label = "pvHomeS")
    val playerScale by animateFloatAsState(if (playerFocused) 1f else 0.96f, M3.spatialDefault(), label = "pvPlS")
    val rotateDeg by animateFloatAsState(if (landscapeMode) 0f else -90f, M3.spatialDefault(), label = "pvRot")

    val outerCorner = tw.cardRadiusDp.dp
    val outerShape = RoundedCornerShape(outerCorner)

    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .clip(outerShape)
            .background(lerp(cs.surfaceContainerLow, cs.surfaceContainer, 0.5f))
            .then(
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

        val targetScale = when (focus) {
            PreviewFocus.FULL -> 1.00f
            PreviewFocus.SPEED_DIAL -> 1.44f
            PreviewFocus.ARTWORK -> 1.54f
            PreviewFocus.CONTROLS -> 1.58f
            PreviewFocus.SPECTRUM -> 1.46f
        }
        val focusAnchor: Offset = when (focus) {
            PreviewFocus.FULL -> Offset(stageW * 0.5f, stageH * 0.5f)
            PreviewFocus.SPEED_DIAL -> Offset(homeBox.center.x, homeBox.top + homeBox.height * 0.44f)
            PreviewFocus.ARTWORK -> Offset(
                playerBox.left + playerBox.width * (0.50f + (0.26f - 0.50f) * landP),
                playerBox.top + playerBox.height * (0.34f + (0.52f - 0.34f) * landP),
            )
            PreviewFocus.CONTROLS -> Offset(
                playerBox.left + playerBox.width * (0.50f + (0.74f - 0.50f) * landP),
                playerBox.top + playerBox.height * (0.74f + (0.54f - 0.74f) * landP),
            )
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
                MiniHomeCanvasReplica(
                    playerUi = playerUi,
                    coverBmp = coverBmp,
                    speedDialThumbs = speedDialThumbs,
                    landP = landP,
                    paths = paths,
                    measurer = measurer,
                )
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
                MiniNowPlayingCanvasReplica(
                    playerUi = playerUi,
                    coverBmp = coverBmp,
                    blurBmp = blurBmp,
                    nothingFrost = nothingFrost,
                    solidPair = if (landscapeMode) solidLandPair else solidPortPair,
                    landP = landP,
                    paths = paths,
                    measurer = measurer,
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
                enter = fadeIn(M3.effectsDefault()) + scaleIn(M3.spatialFast(), initialScale = 0.88f),
                exit = fadeOut(tween(130)) + scaleOut(tween(130), targetScale = 0.90f),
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

/**
 * 1:1 Mobile `drawHomePhoneBody` + Desktop Floating Dock Canvas Replica:
 *  - Identical info across Portrait (`landP = 0`) and Landscape (`landP = 1`).
 *  - Speed Dial tiles extend cleanly past the right edge (`外まで並んでる感じ`) with persistent-tile glide when `rows` changes!
 */
@Composable
private fun MiniHomeCanvasReplica(
    playerUi: SonivaPlayerUiState,
    coverBmp: ImageBitmap?,
    speedDialThumbs: List<ImageBitmap>,
    landP: Float,
    paths: PreviewVectorPaths,
    measurer: TextMeasurer,
) {
    val _rev = DesktopMaterialThemeState.prefsRev
    val cs = MaterialTheme.colorScheme
    val tw = LocalAppThemeWeights.current
    val core = DesktopMaterialThemeState.currentCoreScheme()
    val rows = DesktopMaterialThemeState.speedDialRows.coerceIn(1, 4)
    val catBgMode = DesktopMaterialThemeState.homeCategoryBg
    val showLabels = DesktopMaterialThemeState.showTabLabels
    val blurOn = DesktopMaterialThemeState.blurEnabled
    val trackTitle = playerUi.current?.title?.ifBlank { null } ?: "新宝島"
    val playing = playerUi.isPlaying

    // Smooth persistent-tile Speed Dial morph when row count changes (1..4)
    var lastRows by remember { mutableStateOf(rows) }
    var fromTiles by remember { mutableStateOf<List<DesktopHomePreviewGridMath.TileSlot>>(emptyList()) }
    var fromBot by remember { mutableStateOf(-1f) }
    val curTilesRef = remember { arrayOf<List<DesktopHomePreviewGridMath.TileSlot>>(emptyList()) }
    val curBotRef = remember { floatArrayOf(-1f) }
    val sdMorphAnim = remember { Animatable(1f) }

    LaunchedEffect(rows) {
        if (rows != lastRows) {
            lastRows = rows
            if (curTilesRef[0].isNotEmpty()) {
                fromTiles = curTilesRef[0]
                fromBot = curBotRef[0]
                sdMorphAnim.snapTo(0f)
                sdMorphAnim.animateTo(1f, M3.liquid())
            }
        }
    }

    val winCorner = (16f * tw.material + 15f * tw.solid + 13f * tw.graphite + 12f * tw.everything).dp
    val winShape = RoundedCornerShape(winCorner)

    Canvas(
        modifier = Modifier
            .fillMaxSize()
            .shadow(8.dp, winShape)
            .clip(winShape)
            .then(
                if (tw.everything > 0.4f) Modifier.border(1.dp, cs.outline, winShape)
                else Modifier,
            ),
    ) {
        val hW = size.width
        val hH = size.height
        if (hW < 24f || hH < 24f) return@Canvas
        val lp = landP.coerceIn(0f, 1f)
        val u = ((hW / 210f) * (1f - lp) + (hH / 205f) * lp).coerceAtLeast(0.35f)
        val matP = tw.material
        val solP = tw.solid
        val grP = tw.graphite
        val evP = tw.everything
        val nonMatP = tw.nonMaterial
        val cleanP = (solP + grP).coerceIn(0f, 1f)
        val headFam = if (evP > 0.5f) SonivaFonts.mono else SonivaFonts.sans
        val pad = 11f * u

        // 1) Home Surface + Everything Dot-Matrix Field
        drawRect(cs.surface)
        if (evP > 0.02f) {
            val dotCol = cs.onSurface.copy(alpha = (if (core.dark) 0.14f else 0.11f) * evP)
            val step = (min(hW, hH) / 18f).coerceAtLeast(8f)
            val dr = (0.58f * u).coerceAtLeast(0.45f)
            var gy = step * 0.5f
            while (gy < hH) {
                var gx = step * 0.5f
                while (gx < hW) {
                    drawCircle(dotCol, dr, Offset(gx, gy))
                    gx += step
                }
                gy += step
            }
        }

        // 2) Top Window Titlebar + Header (consistent in both 横 & 縦!)
        val barY = 10f * u
        val logoSz = 10.5f * u
        drawRoundRect(
            color = SonivaBrandIcon.BG,
            topLeft = Offset(pad, barY - logoSz * 0.5f),
            size = Size(logoSz, logoSz),
            cornerRadius = CornerRadius(logoSz * 0.28f, logoSz * 0.28f),
        )
        withTransform({
            translate(pad + logoSz * 0.5f, barY)
            val s = (logoSz * 0.72f) / 56f
            scale(s, s, Offset.Zero)
            translate(-54f, -54f)
        }) {
            drawPath(paths.brandCookie, SonivaBrandIcon.FG)
            drawPath(paths.brandPlay, SonivaBrandIcon.BG)
        }
        drawPreviewLabel(
            measurer, if (evP > 0.5f) "SONIVA" else "Soniva",
            pad + logoSz + 4.5f * u, barY, hW * 0.36f, 8.2f * u, cs.onSurface, headFam, FontWeight.Bold,
        )
        // Right window control dots
        for (i in 0..2) {
            val col = if (i == 2 && evP > 0.5f) Color(Scheme.NOTHING_RED) else cs.onSurfaceVariant.copy(alpha = 0.36f)
            drawCircle(col, 2.0f * u, Offset(hW - pad - (2 - i) * 6.5f * u, barY))
        }

        val greetingY = barY + (15f + (12f - 15f) * lp) * u
        val headerTitle = if (Prefs.loggedIn && Prefs.ytName.isNotBlank()) Prefs.ytName else "ホーム"
        drawPreviewLabel(
            measurer, headerTitle, pad, greetingY, hW * 0.6f, (11.5f + (10.2f - 11.5f) * lp) * u,
            cs.onSurface, headFam, FontWeight.Bold,
        )

        // 3) Mood chips row (consistent across 横 & 縦!)
        val moodY = greetingY + 10.5f * u
        val moodH = 12.2f * u
        val moodRad = (6.5f * matP + 6f * solP + 4.8f * grP + 8f * evP) * u
        val moods = arrayOf("リラックス", "エナジー", "ポジティブ", "フォーカス")
        var mx = pad
        for (m in moods) {
            val mw = (m.length * 6.2f + 10f) * u
            if (mx > hW + 2f) break
            drawRoundRect(cs.surfaceContainerHigh, Offset(mx, moodY), Size(mw, moodH), CornerRadius(moodRad, moodRad))
            drawPreviewLabel(measurer, m, mx + mw * 0.5f, moodY + moodH * 0.5f, mw - 2f, 5.4f * u, cs.onSurface.copy(alpha = 0.88f), headFam, FontWeight.Medium, align = 1)
            mx += mw + 4f * u
        }

        // Bottom Floating Dock reserve
        val dockH = (20.5f + (18.5f - 20.5f) * lp) * u
        val dockTop = hH - dockH - 6f * u

        // 4) Speed Dial section header + [YT(M)] [SC] filter chips + OVERFLOWING square jacket grid!
        val sdHeadY = moodY + moodH + 12.5f * u
        val chipH = 11f * u
        val chipY = sdHeadY + (8f + (-5.5f - 8f) * lp) * u
        val chipX = pad + (0f + 78f * lp) * u
        val gridTop = sdHeadY + (24f + (11.5f - 24f) * lp) * u
        val maxGridH = (dockTop - 10f * u - gridTop).coerceAtLeast(18f * u)

        val targetGrid = DesktopHomePreviewGridMath.computeOverflowing(
            cardW = hW, u = u, lp = lp, leftPad = pad, gridTop = gridTop, maxGridH = maxGridH, rows = rows,
        )
        val mT = sdMorphAnim.value
        val drawTiles = if (fromTiles.isNotEmpty() && mT < 0.999f) {
            DesktopHomePreviewGridMath.interpolate(fromTiles, targetGrid.tiles, mT)
        } else targetGrid.tiles
        val interpGridBot = if (fromBot > 0f && mT < 0.999f) fromBot + (targetGrid.gridBottom - fromBot) * mT else targetGrid.gridBottom
        curTilesRef[0] = drawTiles
        curBotRef[0] = interpGridBot

        val catFillArgb = HomeCategoryBg.cardFillColor(catBgMode, core, isEverything = evP > 0.5f, isGraphite = grP > 0.5f)
        val secCardRad = (10f * matP + 9f * cleanP + 7f * evP) * u
        if (catFillArgb != 0) {
            val cTop = sdHeadY - 8.5f * u
            val cBot = (interpGridBot + 6f * u).coerceAtMost(dockTop - 3f * u)
            if (cBot > cTop + 8f * u) {
                drawRoundRect(
                    color = Color(catFillArgb),
                    topLeft = Offset(pad * 0.52f, cTop),
                    size = Size(hW - pad * 1.04f, cBot - cTop),
                    cornerRadius = CornerRadius(secCardRad, secCardRad),
                )
            }
        }

        drawPreviewLabel(
            measurer, "スピードダイヤル", pad, sdHeadY, 82f * u, 8.8f * u,
            lerp(cs.primary, cs.onSurface, nonMatP), headFam, FontWeight.Bold,
        )
        // [YT(M)] & [SC] chips
        val chipRad = chipH * (0.48f * matP + 0.34f * cleanP + 0.50f * evP)
        val ytW = 28f * u; val scW = 19f * u
        drawRoundRect(lerp(cs.primary, cs.inverseSurface, evP), Offset(chipX, chipY), Size(ytW, chipH), CornerRadius(chipRad, chipRad))
        drawPreviewLabel(measurer, "YT(M)", chipX + ytW * 0.5f, chipY + chipH * 0.5f, ytW, 5.2f * u, lerp(cs.onPrimary, cs.inverseOnSurface, evP), headFam, FontWeight.Bold, align = 1)
        drawRoundRect(cs.surfaceContainerHigh, Offset(chipX + ytW + 3.5f * u, chipY), Size(scW, chipH), CornerRadius(chipRad, chipRad))
        drawPreviewLabel(measurer, "SC", chipX + ytW + 3.5f * u + scW * 0.5f, chipY + chipH * 0.5f, scW, 5.2f * u, cs.onSurfaceVariant, headFam, FontWeight.Bold, align = 1)

        // Speed Dial Tiles extending cleanly past the right edge (`外まで並んでる感じ`)!
        val tileRad = (6.8f * matP + 5.8f * solP + 4.8f * grP + 3.2f * evP) * u
        val palette = listOf(
            lerp(cs.primaryContainer, cs.primary, 0.26f),
            lerp(cs.tertiaryContainer, cs.tertiary, 0.24f),
            lerp(cs.secondaryContainer, cs.primary, 0.18f),
            lerp(cs.surfaceContainerHighest, cs.primaryContainer, 0.48f),
            lerp(cs.surfaceContainerHigh, cs.tertiaryContainer, 0.42f),
        )

        clipRect(0f, gridTop - 2f, hW, dockTop - 2f) {
            for (slot in drawTiles) {
                if (slot.alpha <= 0.01f || slot.left > hW + 2f) continue
                val r = Rect(slot.left, slot.top, slot.left + slot.size, slot.top + slot.size)
                val rPath = Path().apply { addRoundRect(RoundRect(r, CornerRadius(tileRad, tileRad))) }
                if (slot.id == DesktopHomePreviewGridMath.DICE_ID) {
                    val matDice = lerp(cs.surfaceContainerHighest, cs.primaryContainer, 0.50f)
                    val grDice = lerp(matDice, cs.surfaceContainerHigh, grP)
                    val evDice = if (core.dark) Color(0xFF1E1E20) else Color(0xFFE5E5EA)
                    drawRoundRect(lerp(grDice, evDice, evP).copy(alpha = slot.alpha), Offset(r.left, r.top), Size(r.width, r.height), CornerRadius(tileRad, tileRad))
                    val pip = lerp(if (core.dark) cs.primary else cs.onPrimaryContainer, cs.onSurface, evP).copy(alpha = slot.alpha)
                    val pr = (r.width * 0.082f).coerceAtLeast(1.1f)
                    listOf(0.28f to 0.28f, 0.72f to 0.28f, 0.50f to 0.50f, 0.28f to 0.72f, 0.72f to 0.72f).forEach { (fx, fy) ->
                        drawCircle(pip, pr, Offset(r.left + r.width * fx, r.top + r.height * fy))
                    }
                } else {
                    clipPath(rPath) {
                        val bmp = speedDialThumbs.getOrNull(slot.id)
                        if (bmp != null) {
                            drawCroppedBitmap(bmp, r, alpha = slot.alpha)
                        } else {
                            val base = palette[slot.id % palette.size]
                            val base2 = palette[(slot.id + 2) % palette.size]
                            val evTone = if (core.dark) Color(0xFF262629) else Color(0xFFD8D8DC)
                            val c1 = lerp(base, evTone, evP).copy(alpha = slot.alpha)
                            val c2 = lerp(base2, evTone.copy(alpha = 0.85f), evP).copy(alpha = slot.alpha)
                            drawRect(Brush.linearGradient(listOf(c1, c2), Offset(r.left, r.top), Offset(r.right, r.bottom)), Offset(r.left, r.top), Size(r.width, r.height))
                            drawPreviewIcon(paths.doubleNote, r.center.x, r.center.y - r.height * 0.06f, r.width * 0.34f, Color.White.copy(alpha = 0.36f * slot.alpha))
                        }
                        // Bottom scrim + song title micro-bar inside tile
                        drawRect(
                            Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.65f * slot.alpha)), r.bottom - r.height * 0.44f, r.bottom),
                            Offset(r.left, r.bottom - r.height * 0.44f),
                            Size(r.width, r.height * 0.44f),
                        )
                        val barH = (r.height * 0.10f).coerceIn(1.2f, 3.2f * u)
                        val barW = r.width * (0.46f + (slot.id % 3) * 0.12f)
                        drawRoundRect(
                            Color.White.copy(alpha = 0.84f * slot.alpha),
                            Offset(r.left + r.width * 0.12f, r.bottom - barH * 2.1f),
                            Size(barW, barH),
                            CornerRadius(barH * 0.5f, barH * 0.5f),
                        )
                    }
                }
            }
            // Subtle right-edge surface fade matching real Speed Dial's `lazyRowHorizontalFadeMask`!
            val rFade = 16f * u
            drawRect(
                Brush.horizontalGradient(listOf(Color.Transparent, cs.surface.copy(alpha = 0.92f)), hW - rFade, hW),
                Offset(hW - rFade, gridTop - 2f),
                Size(rFade, (interpGridBot - gridTop + 4f).coerceAtLeast(4f)),
            )
        }

        // 5) "曲のミックス" below Speed Dial (glides smoothly vertically as Speed Dial rows grow!)
        val mixTop = interpGridBot + 9f * u
        val mixAlpha = ((dockTop - (mixTop + 12f * u)) / (16f * u)).coerceIn(0f, 1f)
        if (mixAlpha > 0.02f) {
            if (catFillArgb != 0) {
                val mTop = mixTop - 4f * u
                val mBot = (dockTop - 3f * u).coerceAtLeast(mTop + 14f * u)
                drawRoundRect(
                    Color(catFillArgb).copy(alpha = mixAlpha),
                    Offset(pad * 0.52f, mTop),
                    Size(hW - pad * 1.04f, mBot - mTop),
                    CornerRadius(secCardRad, secCardRad),
                )
            }
            drawPreviewLabel(measurer, "曲のミックス", pad, mixTop + 4f * u, hW * 0.6f, 8.0f * u, cs.onSurface.copy(alpha = mixAlpha), headFam, FontWeight.Bold)
            val mixCols = if (lp > 0.5f) 2 else 1
            val colW = (hW - pad * 2f - (mixCols - 1) * 8f * u) / mixCols
            val rowH = 16.5f * u
            for (mc in 0 until mixCols) {
                val cx0 = pad + mc * (colW + 8f * u)
                for (mr in 0 until 2) {
                    val ry = mixTop + 12f * u + mr * (rowH + 4f * u)
                    val rA = (((dockTop - (ry + rowH * 0.35f)) / (12f * u)).coerceIn(0f, 1f)) * mixAlpha
                    if (rA <= 0.02f) break
                    val thumbR = Rect(cx0, ry, cx0 + rowH, ry + rowH)
                    val tPath = Path().apply { addRoundRect(RoundRect(thumbR, CornerRadius(3.5f * u, 3.5f * u))) }
                    clipPath(tPath) {
                        val b = speedDialThumbs.getOrNull((mc * 2 + mr + 1) % speedDialThumbs.size.coerceAtLeast(1))
                        if (b != null) drawCroppedBitmap(b, thumbR, alpha = rA)
                        else drawRect(palette[(mc * 2 + mr) % palette.size].copy(alpha = rA), Offset(thumbR.left, thumbR.top), Size(thumbR.width, thumbR.height))
                    }
                    val lx = thumbR.right + 5f * u
                    val maxBarW = (colW - rowH - 8f * u).coerceAtLeast(12f)
                    drawRoundRect(cs.onSurface.copy(alpha = 0.68f * rA), Offset(lx, ry + 3.2f * u), Size(maxBarW * (if (mr == 0) 0.72f else 0.56f), 3.4f * u), CornerRadius(2f * u, 2f * u))
                    drawRoundRect(cs.onSurfaceVariant.copy(alpha = 0.42f * rA), Offset(lx, ry + 9.5f * u), Size(maxBarW * 0.45f, 2.6f * u), CornerRadius(1.5f * u, 1.5f * u))
                }
            }
        }

        // 6) Bottom surface fade + Centered Intrinsic-Width Desktop Floating Dock ([Tabs] [再生バー] [Vol] [Settings])
        val gradTop = dockTop - 10f * u
        drawRect(Brush.verticalGradient(listOf(Color.Transparent, cs.surface.copy(alpha = 0.88f), cs.surface), gradTop, hH), Offset(0f, gradTop), Size(hW, hH - gradTop))

        val dockRad = (dockH * 0.5f) * (1f - grP * 0.58f)
        val dockAlpha = if (blurOn) 0.76f else 1f
        val matDock = lerp(cs.surfaceContainerHigh, cs.primaryContainer, if (core.dark) 0.24f else 0.14f)
        val grDock = if (core.dark) Color(0xFF161616) else Color.White
        val solDock = if (core.dark) Color(0xFF1C1C20) else Color(0xFFF6F6FA)
        val dockBg = lerp(lerp(lerp(matDock, solDock, solP), grDock, grP), cs.surfaceContainer, evP).copy(alpha = dockAlpha)
        val activePillBg = lerp(lerp(cs.secondaryContainer, lerp(cs.surfaceContainerHighest, cs.primary, 0.25f), cleanP), cs.inverseSurface, evP)
        val activePillFg = lerp(lerp(cs.onSecondaryContainer, cs.primary, cleanP), cs.inverseOnSurface, evP)

        val dGap = 3.5f * u
        val tabPillW = (if (showLabels && lp > 0.45f) 84f else 54f) * u
        val playPillW = (62f + (86f - 62f) * lp) * u
        val volPillW = 34f * u * lp
        val setPillW = dockH
        val totalDockW = (tabPillW + dGap + playPillW + (if (volPillW > 1f) dGap + volPillW else 0f) + dGap + setPillW).coerceAtMost(hW - pad * 1.4f)
        val scaleDock = (totalDockW / (tabPillW + dGap + playPillW + (if (volPillW > 1f) dGap + volPillW else 0f) + dGap + setPillW)).coerceAtMost(1f)
        val dTabW = tabPillW * scaleDock
        val dPlayW = playPillW * scaleDock
        val dVolW = volPillW * scaleDock
        val dSetW = setPillW * scaleDock
        val dGapS = dGap * scaleDock
        var dx = (hW - (dTabW + dGapS + dPlayW + (if (dVolW > 1f) dGapS + dVolW else 0f) + dGapS + dSetW)) * 0.5f
        val dCY = dockTop + dockH * 0.5f

        // (a) Tabs Pill
        drawRoundRect(dockBg, Offset(dx, dockTop), Size(dTabW, dockH), CornerRadius(dockRad, dockRad))
        if (evP > 0.4f) drawRoundRect(cs.outlineVariant, Offset(dx, dockTop), Size(dTabW, dockH), CornerRadius(dockRad, dockRad), style = Stroke(0.7f * u))
        val tabCellW = (dTabW - 4f * u) / 3f
        val actH = dockH - 4f * u
        drawRoundRect(activePillBg, Offset(dx + 2f * u, dockTop + 2f * u), Size(tabCellW, actH), CornerRadius(actH * 0.5f, actH * 0.5f))
        val tabIcons = arrayOf(paths.home, paths.search, paths.library)
        for (i in 0..2) {
            val tcx = dx + 2f * u + tabCellW * (i + 0.5f)
            drawPreviewIcon(tabIcons[i], tcx, dCY, 8.2f * u * scaleDock, if (i == 0) activePillFg else cs.onSurfaceVariant)
        }
        dx += dTabW + dGapS

        // (b) 再生バー Pill (real cover art + track title + Play/Pause button!)
        val barFill = lerp(lerp(cs.surfaceContainerHigh, cs.primaryContainer, 0.30f).copy(alpha = dockAlpha), dockBg, nonMatP)
        drawRoundRect(barFill, Offset(dx, dockTop), Size(dPlayW, dockH), CornerRadius(dockRad, dockRad))
        if (evP > 0.4f) drawRoundRect(cs.outlineVariant, Offset(dx, dockTop), Size(dPlayW, dockH), CornerRadius(dockRad, dockRad), style = Stroke(0.7f * u))
        val mArtSz = dockH - 6f * u
        val mArtRect = Rect(dx + 3.5f * u, dCY - mArtSz * 0.5f, dx + 3.5f * u + mArtSz, dCY + mArtSz * 0.5f)
        val mArtRad = mArtSz * 0.5f + (3.2f * u - mArtSz * 0.5f) * cleanP
        val mArtPath = Path().apply { addRoundRect(RoundRect(mArtRect, CornerRadius(mArtRad, mArtRad))) }
        clipPath(mArtPath) {
            if (coverBmp != null) drawCroppedBitmap(coverBmp, mArtRect)
            else drawRect(lerp(cs.primary, Color(Scheme.NOTHING_RED), evP), Offset(mArtRect.left, mArtRect.top), Size(mArtRect.width, mArtRect.height))
        }
        val mTextL = mArtRect.right + 4f * u
        val mTextMaxW = (dx + dPlayW - 14f * u - mTextL).coerceAtLeast(6f)
        drawPreviewLabel(measurer, trackTitle, mTextL, dCY, mTextMaxW, 5.6f * u, cs.onSurface, headFam, FontWeight.SemiBold)
        drawPreviewIcon(if (playing) paths.pause else paths.play, dx + dPlayW - 8.5f * u, dCY, 7.6f * u, cs.onSurface)
        dx += dPlayW + dGapS

        // (c) Volume Pill (smoothly scales in horizontally!)
        if (dVolW > 4f) {
            drawRoundRect(dockBg, Offset(dx, dockTop), Size(dVolW, dockH), CornerRadius(dockRad, dockRad))
            if (evP > 0.4f) drawRoundRect(cs.outlineVariant, Offset(dx, dockTop), Size(dVolW, dockH), CornerRadius(dockRad, dockRad), style = Stroke(0.7f * u))
            val vl = dx + 5f * u
            val vr = dx + dVolW - 5f * u
            if (vr > vl + 2f) {
                drawLine(cs.onSurface.copy(alpha = 0.20f), Offset(vl, dCY), Offset(vr, dCY), strokeWidth = 2.2f * u, cap = StrokeCap.Round)
                drawLine(lerp(cs.primary, Color(Scheme.NOTHING_RED), evP), Offset(vl, dCY), Offset(vl + (vr - vl) * 0.72f, dCY), strokeWidth = 2.2f * u, cap = StrokeCap.Round)
            }
            dx += dVolW + dGapS
        }

        // (d) Settings Circle Button
        drawRoundRect(dockBg, Offset(dx, dockTop), Size(dSetW, dockH), CornerRadius(dockRad, dockRad))
        if (evP > 0.4f) drawRoundRect(cs.outlineVariant, Offset(dx, dockTop), Size(dSetW, dockH), CornerRadius(dockRad, dockRad), style = Stroke(0.7f * u))
        drawPreviewIcon(paths.settings, dx + dSetW * 0.5f, dCY, 8.6f * u * scaleDock, cs.onSurfaceVariant)
    }
}

/**
 * 1:1 Mobile `drawPlayerPhoneBody` Canvas Replica (`PlayerThemePreviewView.kt:1620-2215`):
 *  - EVERY single Now Playing element (Top Bar, Spectrum, Themed Jacket, Title/Artist + Like/Add/Share,
 *    3 Chips, Multi-Theme Seekbar + Live Waveform + Timestamps, 5-Button Transport, Bottom 3 Tabs)
 *    is ALWAYS present and continuously morphs geometry across `landP: 0 -> 1` (ZERO missing parts,
 *    ZERO info differences between 縦 and 横, locked 144+ FPS)!
 */
@Composable
private fun MiniNowPlayingCanvasReplica(
    playerUi: SonivaPlayerUiState,
    coverBmp: ImageBitmap?,
    blurBmp: ImageBitmap?,
    nothingFrost: DesktopNothingAtmosphere.FrostPair?,
    solidPair: DesktopSolidBleed.PairBitmap?,
    landP: Float,
    paths: PreviewVectorPaths,
    measurer: TextMeasurer,
) {
    val _rev = DesktopMaterialThemeState.prefsRev
    SonivaPlayerTheme {
        val cs = MaterialTheme.colorScheme
        val pw = LocalPlayerThemeWeights.current
        val plSch = DesktopMaterialThemeState.currentPlayerScheme()
        val isDarkStage = plSch.dark
        val artTheme = DesktopMaterialThemeState.playerArtTheme
        val ctrlTheme = DesktopMaterialThemeState.playerCtrlTheme
        val showWave = DesktopMaterialThemeState.seekWaveform
        val wavePos = DesktopMaterialThemeState.seekWaveformPos
        val showSpec = DesktopMaterialThemeState.spectrumEnabled
        val specLayout = DesktopMaterialThemeState.spectrumLayout
        val specMotionBlur = DesktopMaterialThemeState.spectrumMotionBlur
        val specDensity = DesktopMaterialThemeState.spectrumDensity
        val specGap = DesktopMaterialThemeState.spectrumGap
        val specHeight = DesktopMaterialThemeState.spectrumHeight
        val specOpacity = DesktopMaterialThemeState.spectrumOpacity
        val specSmooth = DesktopMaterialThemeState.spectrumSmoothPct

        val trackTitle = playerUi.current?.title?.ifBlank { null } ?: "新宝島"
        val trackArtist = playerUi.current?.artistText?.ifBlank { null } ?: "サカナクション"
        val bpmText = playerUi.resolveLiveDisplayBpm(0L)?.let { "${it.first.roundToInt()} BPM" } ?: "128 BPM"
        val devLabel = (playerUi.outputName ?: "スピーカー").take(10)
        val playing = playerUi.isPlaying

        // Smooth springs for waveform, waveform position, spectrum visibility, and Mobile artFx / ctrlFx micro-animations!
        val waveVis by animateFloatAsState(if (showWave) 1f else 0f, M3.spatialDefault(), label = "pvWaveVis")
        val waveUpW by animateFloatAsState(if (wavePos != WaveformPos.LOWER) 1f else 0f, M3.spatialDefault(), label = "pvWaveUp")
        val waveDownW by animateFloatAsState(if (wavePos != WaveformPos.UPPER) 1f else 0f, M3.spatialDefault(), label = "pvWaveDn")
        val waveBothW by animateFloatAsState(if (wavePos == WaveformPos.BOTH) 1f else 0f, M3.spatialDefault(), label = "pvWaveBoth")
        val specVis by animateFloatAsState(if (showSpec) 1f else 0f, M3.spatialDefault(), label = "pvSpecVis")

        val artFx = remember { Animatable(1f) }
        val ctrlFx = remember { Animatable(1f) }
        var seenArtTok by remember { mutableStateOf(DesktopMaterialThemeState.playerArtFxToken) }
        var seenCtrlTok by remember { mutableStateOf(DesktopMaterialThemeState.playerCtrlFxToken) }
        var artFxTarget by remember { mutableStateOf(artTheme) }
        var ctrlFxTarget by remember { mutableStateOf(ctrlTheme) }

        LaunchedEffect(DesktopMaterialThemeState.playerArtFxToken) {
            val tok = DesktopMaterialThemeState.playerArtFxToken
            if (tok != seenArtTok) {
                seenArtTok = tok
                artFxTarget = artTheme
                artFx.snapTo(0f)
                artFx.animateTo(1f, spring(dampingRatio = 0.94f, stiffness = if (artTheme == PlayerTheme.SOLID) 130f else 190f))
            }
        }
        LaunchedEffect(DesktopMaterialThemeState.playerCtrlFxToken) {
            val tok = DesktopMaterialThemeState.playerCtrlFxToken
            if (tok != seenCtrlTok) {
                seenCtrlTok = tok
                ctrlFxTarget = ctrlTheme
                ctrlFx.snapTo(0f)
                ctrlFx.animateTo(1f, spring(dampingRatio = 0.92f, stiffness = if (ctrlTheme == PlayerTheme.SOLID) 140f else 210f))
            }
        }

        // Draw-phase animation ticker (ZERO recompositions while wave or audio spectrum animates at 144+ FPS!)
        val sampleWave = remember { WaveformMath.fallbackEnvelope("soniva_preview_waveform", 44) }
        val wavePeaks = remember(playerUi.currentWaveform) {
            val w = playerUi.currentWaveform
            if (w != null && w.isNotEmpty()) WaveformMath.resample(w, 44) else sampleWave
        }
        val specState = remember {
            object {
                val logBands = FloatArray(SpectrumMath.MAX_BANDS)
                val arranged = FloatArray(SpectrumMath.MAX_BANDS)
                val smoothed = FloatArray(SpectrumMath.MAX_BANDS)
                val scratch = FloatArray(SpectrumMath.MAX_BANDS)
                val trail1 = FloatArray(SpectrumMath.MAX_BANDS)
                val trail2 = FloatArray(SpectrumMath.MAX_BANDS)
                val trail3 = FloatArray(SpectrumMath.MAX_BANDS)
                val win = FloatArray(SpectrumMath.FFT_SIZE)
                val re = FloatArray(SpectrumMath.FFT_SIZE)
                val im = FloatArray(SpectrumMath.FFT_SIZE)
                var activeCount = 36
                var wavePhase = 0f
                var timeSec = 0.8f
            }
        }
        val animTick = remember { mutableStateOf(0L) }
        val needAnim = pw.materialCtrl > 0.02f || specVis > 0.01f
        LaunchedEffect(needAnim, specLayout, specMotionBlur, specDensity, specSmooth, playing) {
            if (!needAnim) return@LaunchedEffect
            var lastNs = System.nanoTime()
            while (true) {
                withFrameNanos { nowNs ->
                    val dt = ((nowNs - lastNs) / 1_000_000_000f).coerceIn(0.001f, 0.05f)
                    lastNs = nowNs
                    specState.wavePhase = (specState.wavePhase + dt * 3.0f) % (2.0 * PI).toFloat()
                    if (specVis > 0.01f) {
                        val cnt = specState.activeCount.coerceIn(SpectrumParams.MIN_BARS, SpectrumMath.MAX_BANDS)
                        specState.timeSec += dt
                        val gotReal = if (playing) {
                            val sr = SpectrumTap.readSpeakerWindow(specState.win, SpectrumMath.FFT_SIZE)
                            if (sr > 0) {
                                SpectrumMath.fftLogBands(specState.win, sr, specState.re, specState.im, specState.logBands, cnt)
                                true
                            } else false
                        } else false
                        if (!gotReal) {
                            SpectrumMath.syntheticLogBands(specState.timeSec, 0.88f, specState.logBands, cnt)
                        }
                        SpectrumMath.arrangeLayout(specState.logBands, specLayout, specState.arranged, cnt)
                        SpectrumMath.smoothStep(specState.smoothed, specState.arranged, dt, specSmooth, cnt, specState.scratch)
                        if (specMotionBlur) {
                            SpectrumMath.stepMotionTrails(specState.smoothed, specState.trail1, specState.trail2, specState.trail3, dt, cnt)
                        }
                    }
                    animTick.value = nowNs
                }
            }
        }

        val cardCorner = (16f - 4f * pw.evArt).dp
        val cardShape = RoundedCornerShape(cardCorner)

        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .shadow(8.dp, cardShape)
                .clip(cardShape)
                .then(if (pw.evArt > 0.5f) Modifier.border(1.dp, cs.outline, cardShape) else Modifier),
        ) {
            val _t = animTick.value
            val phoneW = size.width
            val phoneH = size.height
            if (phoneW < 24f || phoneH < 24f) return@Canvas
            val lp = landP.coerceIn(0f, 1f)
            val u = ((phoneW / 210f) * (1f - lp) + (phoneH / 205f) * lp).coerceAtLeast(0.35f)

            val matArtW = pw.materialArt
            val solArtW = pw.solidArt
            val leanArtW = pw.leanArt
            val evArtW = pw.evArt
            val matCtrlW = pw.materialCtrl
            val solCtrlW = pw.solidCtrl
            val leanCtrlW = pw.leanCtrl
            val evCtrlW = pw.evCtrl
            val fgInk = cs.onSurface
            val redCol = Color(Scheme.NOTHING_RED)
            val headFam = if (evCtrlW > 0.5f) SonivaFonts.mono else SonivaFonts.sans

            // 1) Base Tinted / Blurred / SolidBleed / NothingAtmosphere Backdrop (strictly owned by `playerArtTheme`!)
            val baseTop = lerp(cs.surface, cs.primaryContainer, if (isDarkStage) 0.36f else 0.24f)
            val baseMid = lerp(cs.surface, cs.primaryContainer, if (isDarkStage) 0.24f else 0.16f)
            val baseBot = lerp(cs.surfaceContainerLowest, cs.primaryContainer, if (isDarkStage) 0.18f else 0.12f)
            drawRect(Brush.verticalGradient(listOf(baseTop, baseMid, baseBot)))

            val bgBmp = blurBmp ?: coverBmp
            val nonEvW = (1f - evArtW).coerceIn(0f, 1f)
            if (bgBmp != null && nonEvW > 0.01f) {
                val bgA = (if (isDarkStage) 0.70f else 0.36f) * nonEvW * (1f - solArtW * 0.75f)
                if (bgA > 0.01f) drawCroppedBitmap(bgBmp, Rect(0f, 0f, phoneW, phoneH), alpha = bgA)
            }
            // True Mobile SolidBleed full-bleed backdrop inside Preview when Solid Jacket is selected!
            if (solArtW > 0.02f && solidPair != null) {
                drawImage(
                    image = solidPair.sharpOut,
                    dstOffset = IntOffset.Zero,
                    dstSize = IntSize(phoneW.roundToInt().coerceAtLeast(1), phoneH.roundToInt().coerceAtLeast(1)),
                    alpha = solArtW.coerceIn(0f, 1f),
                )
            }
            // Standard Material/Lean Scrim + Solid Watercolor Control-Side Scrim
            if (nonEvW > 0.01f) {
                val stdWeight = (nonEvW - solArtW).coerceIn(0f, 1f)
                if (stdWeight > 0.01f) {
                    val topScrimA = (if (isDarkStage) 0.44f else 0.66f) * stdWeight
                    val botScrimA = (if (isDarkStage) 0.90f else 0.92f) * stdWeight
                    drawRect(
                        Brush.verticalGradient(
                            0f to baseTop.copy(alpha = topScrimA),
                            0.55f to baseMid.copy(alpha = (topScrimA + botScrimA) * 0.5f),
                            1f to baseBot.copy(alpha = botScrimA),
                        ),
                    )
                }
                if (solArtW > 0.01f) {
                    val sBase = if (isDarkStage) Color.Black else cs.surface
                    val sBrush = if (lp > 0.5f) {
                        Brush.horizontalGradient(
                            0f to Color.Transparent,
                            0.44f to Color.Transparent,
                            0.60f to sBase.copy(alpha = (if (isDarkStage) 0.42f else 0.58f) * solArtW),
                            1f to sBase.copy(alpha = (if (isDarkStage) 0.72f else 0.80f) * solArtW),
                        )
                    } else {
                        Brush.verticalGradient(
                            0f to sBase.copy(alpha = (if (isDarkStage) 0.16f else 0.24f) * solArtW),
                            0.45f to Color.Transparent,
                            0.64f to sBase.copy(alpha = (if (isDarkStage) 0.46f else 0.62f) * solArtW),
                            1f to sBase.copy(alpha = (if (isDarkStage) 0.82f else 0.88f) * solArtW),
                        )
                    }
                    drawRect(sBrush)
                }
            }

            // True Mobile `NothingAtmosphere` (frosted art + 4-stop veil + 1px grain + dot-matrix) strictly when `evArtW > 0`!
            if (evArtW > 0.01f) {
                drawRect((if (isDarkStage) Color(0xFF070809) else Color(0xFFF2F2F4)).copy(alpha = evArtW))
                val fBmp = nothingFrost?.let { if (isDarkStage) it.dark else it.light }
                if (fBmp != null) {
                    drawCroppedBitmap(fBmp, Rect(0f, 0f, phoneW, phoneH), alpha = evArtW)
                }
                drawRect(DesktopNothingAtmosphere.veilBrush(hasFrostedBitmap = fBmp != null, dark = isDarkStage, strength = evArtW))
                drawRect(DesktopNothingAtmosphere.grainBrush, alpha = evArtW)
                val dotCol = fgInk.copy(alpha = (if (isDarkStage) 0.20f else 0.15f) * evArtW)
                val step = (min(phoneW, phoneH) / 18f).coerceAtLeast(8f)
                val dr = (0.58f * u).coerceAtLeast(0.45f)
                var gy = step * 0.5f
                while (gy < phoneH) {
                    var gx = step * 0.5f
                    while (gx < phoneW) {
                        drawCircle(dotCol, dr, Offset(gx, gy))
                        gx += step
                    }
                    gy += step
                }
            }

            // 2) Live Audio Spectrum Backdrop (PC-dense, honors density/gap/height/opacity/motionBlur/layout!)
            if (specVis > 0.01f) {
                val desiredBars = SpectrumParams.effectiveBarCount(phoneW, 210f * u, specDensity)
                if (desiredBars != specState.activeCount) {
                    val old = specState.activeCount
                    specState.activeCount = desiredBars
                    SpectrumParams.resampleBands(specState.smoothed, old, specState.smoothed, desiredBars, specState.scratch)
                    SpectrumParams.resampleBands(specState.trail1, old, specState.trail1, desiredBars, specState.scratch)
                    SpectrumParams.resampleBands(specState.trail2, old, specState.trail2, desiredBars, specState.scratch)
                    SpectrumParams.resampleBands(specState.trail3, old, specState.trail3, desiredBars, specState.scratch)
                }
                val cnt = specState.activeCount.coerceAtLeast(8)
                val sbTop = phoneH * (0.48f + (0.40f - 0.48f) * lp)
                val maxH = (phoneH - sbTop) * (specHeight / 100f).coerceIn(0.20f, 1f)
                val slotW = phoneW / cnt
                val gapFrac = (specGap / 100f).coerceIn(0.10f, 0.85f)
                val barW = (slotW * (1f - gapFrac)).coerceAtLeast(1.2f)
                val baseOp = (specOpacity / 100f).coerceIn(0.12f, 1f) * specVis * 0.52f
                val barCol = lerp(cs.primary, fgInk, evCtrlW)

                fun drawBandPass(arr: FloatArray, aMul: Float) {
                    val col = barCol.copy(alpha = (baseOp * aMul).coerceIn(0f, 0.9f))
                    if (evCtrlW > 0.5f) {
                        val dotR = (barW * 0.48f).coerceIn(1.0f, 2.4f * u)
                        val stepY = dotR * 2.7f
                        for (i in 0 until cnt) {
                            val bh = arr[i].coerceIn(0f, 1f) * maxH
                            if (bh < 2f) continue
                            val bx = (i + 0.5f) * slotW
                            val dots = (bh / stepY).toInt().coerceAtLeast(1)
                            for (d in 0 until dots) {
                                val cy = phoneH - (d + 0.5f) * stepY
                                val dc = if (d == dots - 1 && arr[i] > 0.72f) redCol.copy(alpha = baseOp * aMul * 1.4f) else col
                                drawCircle(dc, dotR, Offset(bx, cy))
                            }
                        }
                    } else {
                        val cr = if (leanCtrlW > 0.5f) 0f else barW * 0.5f
                        for (i in 0 until cnt) {
                            val bh = arr[i].coerceIn(0f, 1f) * maxH
                            if (bh < 1.5f) continue
                            val bx = (i + 0.5f) * slotW
                            drawRoundRect(col, Offset(bx - barW * 0.5f, phoneH - bh), Size(barW, bh), CornerRadius(cr, cr))
                        }
                    }
                }
                if (specMotionBlur) {
                    drawBandPass(specState.trail3, 0.22f)
                    drawBandPass(specState.trail2, 0.36f)
                    drawBandPass(specState.trail1, 0.54f)
                }
                drawBandPass(specState.smoothed, 1f)
            }

            // 3) Top Header Bar (ALWAYS present in BOTH 横 & 縦: ↓ | 再生中 | EQ / Speaker / More)
            val sidePad = 14f * u
            val topBarY = (16f + (11f - 16f) * lp) * u
            drawPreviewIcon(paths.down, sidePad + 5.5f * u, topBarY, 10.5f * u, fgInk.copy(alpha = 0.88f))
            drawPreviewLabel(measurer, "再生中", phoneW * 0.5f, topBarY, phoneW * 0.40f, 6.8f * u, fgInk.copy(alpha = 0.82f), headFam, FontWeight.SemiBold, align = 1)
            drawPreviewIcon(paths.eq, phoneW - sidePad - 27f * u, topBarY, 9.2f * u, fgInk.copy(alpha = 0.88f))
            drawPreviewIcon(paths.speaker, phoneW - sidePad - 15.5f * u, topBarY, 8.8f * u, fgInk.copy(alpha = 0.88f))
            drawPreviewIcon(paths.more, phoneW - sidePad - 5f * u, topBarY, 9.5f * u, fgInk.copy(alpha = 0.88f))

            // 4) Continuous Portrait (lp=0) <-> Landscape 50/50 (lp=1) Geometry Anchors!
            val ctrlL = sidePad + (phoneW * 0.515f - sidePad) * lp
            val ctrlR = phoneW - sidePad
            val ctrlW = (ctrlR - ctrlL).coerceAtLeast(36f)

            val pTitleY = phoneH * 0.555f
            val lTitleY = phoneH * 0.21f
            val titleY = pTitleY + (lTitleY - pTitleY) * lp
            val artistY = titleY + (13.5f + (12.8f - 13.5f) * lp) * u
            val chipY = artistY + 10.5f * u
            val seekY = chipY + (21.5f + 3.0f * waveVis) * u
            val timeY = seekY + (10.5f + 4.2f * waveVis) * u
            val ctrlY = timeY + (23.5f + (22.5f - 23.5f) * lp) * u
            val tabsY = phoneH - (17.5f + (15.5f - 17.5f) * lp) * u

            // 5) Themed Jacket Stage (morphs smoothly across Material / Solid / Lean / Everything + artFx micro-animations!)
            val pArtTop = topBarY + 13f * u
            val pArtBot = pTitleY - 12f * u
            val pMatSide = min(phoneW - sidePad * 2f, (pArtBot - pArtTop).coerceAtLeast(24f))
            val pMatCX = phoneW * 0.5f
            val pMatCY = (pArtTop + pArtBot) * 0.5f

            val lLeftW = (phoneW * 0.45f - sidePad).coerceAtLeast(24f)
            val lArtTop = topBarY + 13f * u
            val lArtBot = phoneH - 13f * u
            val lMatSide = min(lLeftW, (lArtBot - lArtTop).coerceAtLeast(24f))
            val lMatCX = sidePad + lLeftW * 0.5f
            val lMatCY = (lArtTop + lArtBot) * 0.5f

            val sqCX = pMatCX + (lMatCX - pMatCX) * lp
            val sqCY = pMatCY + (lMatCY - pMatCY) * lp
            val matSide = pMatSide + (lMatSide - pMatSide) * lp
            val side = (matSide * matArtW + matSide * 1.12f * solArtW + matSide * 0.94f * leanArtW + matSide * 0.84f * evArtW).coerceAtLeast(20f)
            val sqRad = 13f * u * matArtW + 6.8f * u * evArtW
            val artRect = Rect(sqCX - side * 0.5f, sqCY - side * 0.5f, sqCX + side * 0.5f, sqCY + side * 0.5f)

            val artFxP = artFx.value
            val artPulse = if (artFxP < 0.98f) sin(artFxP * PI).toFloat() else 0f

            // Material radial halo ring pulse on theme switch
            if (artFxTarget == PlayerTheme.MATERIAL && artPulse > 0.01f) {
                val ringR = side * (0.52f + 0.30f * artFxP)
                drawCircle(
                    Brush.radialGradient(listOf(cs.primary.copy(alpha = 0.34f * artPulse), Color.Transparent), Offset(sqCX, sqCY), ringR.coerceAtLeast(1f)),
                    radius = ringR,
                    center = Offset(sqCX, sqCY),
                )
            }

            // Everything NothingArtHalo plinth + 4 corner brackets + 2 micro-dots + red live LED + 5-dot bar!
            if (evArtW > 0.02f) {
                val plPad = 7.4f * u
                val pbPad = 8.0f * u
                val plL = artRect.left - plPad
                val plT = artRect.top - plPad
                val plR = artRect.right + plPad
                val plB = artRect.bottom + pbPad
                val plRad = 8.8f * u
                val plBg = if (isDarkStage) Color(0xFF0E0E0E) else Color.White
                drawRoundRect(plBg.copy(alpha = 0.98f * evArtW), Offset(plL, plT), Size(plR - plL, plB - plT), CornerRadius(plRad, plRad))

                val bk = 3.8f * u; val bo = 2.4f * u
                val bL = plL - bo; val bT = plT - bo; val bR = plR + bo; val bB = plB + bo
                val tkBase = if (isDarkStage) Color(0xFF4A4A4A) else Color(0xFF9A9A9A)
                val evPulse = if (artFxTarget == PlayerTheme.EVERYTHING) artPulse else 0f
                val bCol = lerp(tkBase, fgInk, evPulse * 0.85f).copy(alpha = (0.70f + 0.30f * evPulse) * evArtW)
                val bSw = 0.85f * u
                drawLine(bCol, Offset(bL, bT + bk), Offset(bL, bT), bSw); drawLine(bCol, Offset(bL, bT), Offset(bL + bk, bT), bSw)
                drawLine(bCol, Offset(bR - bk, bT), Offset(bR, bT), bSw); drawLine(bCol, Offset(bR, bT), Offset(bR, bT + bk), bSw)
                drawLine(bCol, Offset(bL, bB - bk), Offset(bL, bB), bSw); drawLine(bCol, Offset(bL, bB), Offset(bL + bk, bB), bSw)
                drawLine(bCol, Offset(bR - bk, bB), Offset(bR, bB), bSw); drawLine(bCol, Offset(bR, bB - bk), Offset(bR, bB), bSw)

                val lDotCol = (if (isDarkStage) Color(0xFF5A5A5A) else Color(0xFF9A9A9A)).copy(alpha = evArtW)
                drawCircle(lDotCol, 0.8f * u, Offset(plL + 5.0f * u, plT + 5.4f * u))
                drawCircle(lDotCol, 0.8f * u, Offset(plL + 7.5f * u, plT + 5.4f * u))
                drawCircle(redCol.copy(alpha = evArtW), 2.0f * u, Offset(plR - 5.8f * u, plT + 5.4f * u))

                val botDotY = plB - pbPad * 0.45f
                val dPitch = 3.8f * u
                for (di in -2..2) {
                    val wgt = if (abs(di) == 2) 0.45f else if (abs(di) == 1) 0.72f else 1f
                    drawCircle(fgInk.copy(alpha = (0.85f * wgt) * evArtW), 0.76f * u, Offset(sqCX + di * dPitch, botDotY))
                }
            }

            // Jacket Image / Gradient Fill (hidden when SolidBleed full-bleed composite already renders the seamless jacket!)
            val showCardArtA = (1f - (if (solidPair != null) solArtW else 0f)).coerceIn(0f, 1f)
            if (showCardArtA > 0.01f) {
                val artPath = Path().apply { addRoundRect(RoundRect(artRect, CornerRadius(sqRad, sqRad))) }
                clipPath(artPath) {
                    if (coverBmp != null) {
                        drawCroppedBitmap(coverBmp, artRect, alpha = showCardArtA)
                    } else {
                        drawRect(
                            Brush.linearGradient(
                                listOf(lerp(cs.primary, cs.primaryContainer, 0.35f), lerp(cs.tertiary, cs.primaryContainer, 0.45f), cs.surfaceContainerHigh),
                                Offset(artRect.left, artRect.top),
                                Offset(artRect.right, artRect.bottom),
                            ),
                            Offset(artRect.left, artRect.top),
                            Size(artRect.width, artRect.height),
                            alpha = showCardArtA,
                        )
                        drawPreviewIcon(paths.doubleNote, sqCX, sqCY, side * 0.34f, Color.White.copy(alpha = 0.85f * showCardArtA))
                    }
                }
            }

            if (evArtW > 0.02f) {
                drawRoundRect((if (isDarkStage) Color(0xFF333333) else Color(0xFFD4D4D4)).copy(alpha = 0.9f * evArtW), Offset(artRect.left, artRect.top), Size(side, side), CornerRadius(sqRad, sqRad), style = Stroke(0.75f * u))
            }
            if (leanArtW > 0.02f || (artFxTarget == PlayerTheme.LEAN && artPulse > 0.01f)) {
                val leanPulse = if (artFxTarget == PlayerTheme.LEAN) artPulse else 0f
                drawRect(fgInk.copy(alpha = (0.22f * leanArtW + 0.58f * leanPulse).coerceIn(0f, 1f)), Offset(artRect.left, artRect.top), Size(side, side), style = Stroke(0.95f * u))
            }

            // 6) Title, Artist & 3 Right Action Icons (ALWAYS present in BOTH 横 & 縦!)
            val maxTitleW = (ctrlW - 44f * u).coerceAtLeast(24f)
            drawPreviewLabel(measurer, trackTitle, ctrlL, titleY + 6f * u, maxTitleW, 11.4f * u, fgInk, headFam, if (leanCtrlW > 0.5f) FontWeight.Medium else FontWeight.Bold)
            drawPreviewLabel(measurer, trackArtist, ctrlL, artistY + 5f * u, maxTitleW, 7.8f * u, cs.onSurfaceVariant, SonivaFonts.sans, FontWeight.Normal)
            drawPreviewIcon(paths.fav, ctrlR - 30f * u, titleY + 6.5f * u, 10.2f * u, fgInk.copy(alpha = 0.84f))
            drawPreviewIcon(paths.playlistAdd, ctrlR - 17f * u, titleY + 6.5f * u, 10.2f * u, fgInk.copy(alpha = 0.84f))
            drawPreviewIcon(paths.share, ctrlR - 4.5f * u, titleY + 6.5f * u, 9.4f * u, fgInk.copy(alpha = 0.84f))

            // 7) 3-Chip Row (Output Device | YTM Source | BPM — ALWAYS present in BOTH 横 & 縦!)
            val chipH = 11.8f * u
            val devW = min(54f * u, ctrlW * 0.37f)
            val srcW = min(31f * u, ctrlW * 0.22f)
            val bpmW = min(44f * u, ctrlW * 0.31f)
            val evModFill = if (isDarkStage) Color(0xFF0E0E0E) else Color.White
            val chipFill = lerp(fgInk.copy(alpha = 0.12f), evModFill, evCtrlW)
            val chipIcCol = lerp(cs.primary, fgInk, evCtrlW)

            drawRoundRect(chipFill, Offset(ctrlL, chipY), Size(devW, chipH), CornerRadius(chipH * 0.5f, chipH * 0.5f))
            drawPreviewIcon(paths.speaker, ctrlL + 6.5f * u, chipY + chipH * 0.5f, 6.6f * u, chipIcCol)
            drawPreviewLabel(measurer, devLabel, ctrlL + 12.2f * u, chipY + chipH * 0.5f, (devW - 14f * u).coerceAtLeast(8f), 5.6f * u, fgInk.copy(alpha = 0.90f), headFam, FontWeight.Medium)

            val srcL = ctrlL + devW + 3.5f * u
            if (srcL + srcW < ctrlR - bpmW - 2.5f * u) {
                drawRoundRect(chipFill, Offset(srcL, chipY), Size(srcW, chipH), CornerRadius(chipH * 0.5f, chipH * 0.5f))
                drawPreviewIcon(paths.circlePlay, srcL + 6.0f * u, chipY + chipH * 0.5f, 6.4f * u, chipIcCol)
                drawPreviewLabel(measurer, "YTM", srcL + 10.6f * u, chipY + chipH * 0.5f, srcW - 11f * u, 5.5f * u, fgInk.copy(alpha = 0.90f), headFam, FontWeight.Medium)
            }

            drawRoundRect(chipFill, Offset(ctrlR - bpmW, chipY), Size(bpmW, chipH), CornerRadius(chipH * 0.5f, chipH * 0.5f))
            drawPreviewIcon(paths.doubleNote, ctrlR - bpmW + 5.8f * u, chipY + chipH * 0.5f, 6.4f * u, chipIcCol)
            drawPreviewLabel(measurer, bpmText, ctrlR - bpmW + 10.2f * u, chipY + chipH * 0.5f, (bpmW - 12f * u).coerceAtLeast(10f), 5.5f * u, fgInk.copy(alpha = 0.90f), headFam, FontWeight.Medium)

            // 8) Multi-Theme Seekbar + Live Loudness Waveform + Timestamps (`1:42` / `3:28`)
            val prog = 0.44f
            val splitX = ctrlL + ctrlW * prog
            val activeCol = lerp(cs.primary, fgInk, (0.76f * solCtrlW + 0.88f * leanCtrlW + 0.94f * evCtrlW).coerceIn(0f, 1f))
            val trackCol = fgInk.copy(alpha = 0.22f)
            val ctrlFxP = ctrlFx.value
            val ctrlPulse = if (ctrlFxP < 0.98f) sin(ctrlFxP * PI).toFloat() else 0f

            if (waveVis > 0.01f) {
                // Exact Mobile SeekWaveformRenderer: separated upper & lower bars around seekY!
                val waveHalfH = 9.5f * u
                DesktopSeekWaveformRenderer.draw(
                    scope = this,
                    left = ctrlL,
                    right = ctrlR,
                    top = seekY - waveHalfH,
                    bottom = seekY + waveHalfH,
                    cy = seekY,
                    progress = prog,
                    buffered = 0.72f,
                    peaks = wavePeaks,
                    upWeight = waveUpW,
                    downWeight = waveDownW,
                    bothWeight = waveBothW,
                    vis = waveVis,
                    matW = matCtrlW,
                    solidW = solCtrlW,
                    leanW = leanCtrlW,
                    evW = evCtrlW,
                    activeColor = activeCol,
                    inactiveColor = fgInk,
                    unitPx = u * 0.65f,
                    maxBarsOverride = 48,
                )
            }
            if (solCtrlW > 0.01f) {
                val barH = (4.4f - 2.4f * waveVis) * u
                val barR = barH * 0.5f
                drawRoundRect(trackCol.copy(alpha = trackCol.alpha * solCtrlW), Offset(ctrlL, seekY - barR), Size(ctrlW, barH), CornerRadius(barR, barR))
                drawRoundRect(activeCol.copy(alpha = solCtrlW), Offset(ctrlL, seekY - barR), Size((splitX - ctrlL).coerceAtLeast(barH), barH), CornerRadius(barR, barR))
                if (ctrlFxTarget == PlayerTheme.SOLID && ctrlPulse > 0.01f) {
                    val sx = ctrlL + ctrlW * ctrlFxP
                    drawRect(
                        Brush.horizontalGradient(listOf(Color.Transparent, Color.White.copy(alpha = 0.7f * ctrlPulse), Color.Transparent), sx - 16f * u, sx + 16f * u),
                        Offset(ctrlL, seekY - barR),
                        Size(ctrlW, barH),
                    )
                }
            }
            if (matCtrlW > 0.01f) {
                val gap = 2.8f * u * (1f - 0.5f * waveVis)
                val sw = (3.0f - 1.3f * waveVis) * u
                drawLine(trackCol.copy(alpha = trackCol.alpha * matCtrlW), Offset(splitX + gap, seekY), Offset(ctrlR, seekY), strokeWidth = sw, cap = StrokeCap.Round)
                val amp = 2.1f * u * matCtrlW * (1f - 0.85f * waveVis) * (1f + if (ctrlFxTarget == PlayerTheme.MATERIAL) ctrlPulse * 0.8f else 0f)
                val endX = (splitX - gap).coerceAtLeast(ctrlL)
                if (amp > 0.14f && endX > ctrlL + 4f) {
                    val wp = Path()
                    val wl = 17f * u
                    var x = ctrlL
                    wp.moveTo(x, seekY)
                    while (x <= endX) {
                        val y = seekY + sin(((x - ctrlL) / wl) * 2.0 * PI + specState.wavePhase).toFloat() * amp
                        wp.lineTo(x, y)
                        x += 2f * u
                    }
                    drawPath(wp, activeCol.copy(alpha = matCtrlW), style = Stroke(width = sw, cap = StrokeCap.Round))
                } else {
                    drawLine(activeCol.copy(alpha = matCtrlW), Offset(ctrlL, seekY), Offset(endX, seekY), strokeWidth = sw, cap = StrokeCap.Round)
                }
                val thH = (12.5f + 2.5f * waveVis) * u
                val thW = 3.0f * u
                drawRoundRect(activeCol.copy(alpha = matCtrlW), Offset(splitX - thW * 0.5f, seekY - thH * 0.5f), Size(thW, thH), CornerRadius(thW, thW))
            }
            if (leanCtrlW > 0.01f) {
                val lw = 1.05f * u
                drawLine(trackCol.copy(alpha = trackCol.alpha * leanCtrlW), Offset(splitX, seekY), Offset(ctrlR, seekY), strokeWidth = lw, cap = StrokeCap.Butt)
                drawLine(activeCol.copy(alpha = leanCtrlW), Offset(ctrlL, seekY), Offset(splitX, seekY), strokeWidth = lw, cap = StrokeCap.Butt)
                val cH = (15f + 2.5f * waveVis) * u * leanCtrlW
                drawRect(fgInk.copy(alpha = 0.96f * leanCtrlW), Offset(splitX - lw * 0.5f, seekY - cH * 0.5f), Size(lw, cH))
            }
            if (evCtrlW > 0.01f) {
                drawLine(fgInk.copy(alpha = 0.24f * evCtrlW), Offset(splitX, seekY), Offset(ctrlR, seekY), strokeWidth = 1.5f * u, cap = StrokeCap.Round)
                drawLine(fgInk.copy(alpha = 0.96f * evCtrlW), Offset(ctrlL, seekY), Offset(splitX, seekY), strokeWidth = 1.5f * u, cap = StrokeCap.Round)
                val dotR = 2.9f * u * evCtrlW * (1f + if (ctrlFxTarget == PlayerTheme.EVERYTHING) ctrlPulse * 0.45f else 0f)
                drawCircle(redCol.copy(alpha = evCtrlW), dotR, Offset(splitX, seekY))
            }

            // Timestamps
            drawPreviewLabel(measurer, "1:42", ctrlL, timeY, 32f * u, 6.2f * u, cs.onSurfaceVariant, SonivaFonts.mono, FontWeight.Normal, align = 0)
            drawPreviewLabel(measurer, "3:28", ctrlR, timeY, 32f * u, 6.2f * u, cs.onSurfaceVariant, SonivaFonts.mono, FontWeight.Normal, align = 2)

            // 9) Complete 5-Button Transport Row (Shuffle | Prev | Play/Pause | Next | Repeat — ALWAYS present!)
            val cx = (ctrlL + ctrlR) * 0.5f
            val ctrlFit = (ctrlW / (164f * u)).coerceIn(0.76f, 1f)
            val borderlessOrRingW = (solCtrlW + leanCtrlW).coerceIn(0f, 1f)
            val playD = 36f * u * ctrlFit
            val skipD = 27.5f * u * ctrlFit
            val skipOff = min(43f * u * ctrlFit, ctrlW * 0.27f)
            val prevCX = cx - skipOff
            val nextCX = cx + skipOff

            val fillCircleW = (matCtrlW + evCtrlW).coerceIn(0f, 1f)
            if (fillCircleW > 0.01f) {
                val evShare = (evCtrlW / fillCircleW).coerceIn(0f, 1f)
                val skipFill = lerp(cs.secondaryContainer, if (isDarkStage) Color(0xFFEDEDED) else Color.White, evShare).copy(alpha = fillCircleW)
                val playFill = lerp(cs.primary, redCol, evShare).copy(alpha = fillCircleW)
                drawCircle(skipFill, skipD * 0.5f, Offset(prevCX, ctrlY))
                drawCircle(skipFill, skipD * 0.5f, Offset(nextCX, ctrlY))
                drawCircle(playFill, playD * 0.5f, Offset(cx, ctrlY))
            }
            if (leanCtrlW > 0.01f) {
                val ringCol = fgInk.copy(alpha = 0.85f * leanCtrlW)
                val rSw = 1.1f * u
                drawCircle(ringCol, 16.5f * u * ctrlFit, Offset(cx, ctrlY), style = Stroke(rSw))
                drawCircle(ringCol, 12.5f * u * ctrlFit, Offset(prevCX, ctrlY), style = Stroke(rSw))
                drawCircle(ringCol, 12.5f * u * ctrlFit, Offset(nextCX, ctrlY), style = Stroke(rSw))
            }
            if (evCtrlW > 0.05f) {
                val sideFill = (if (isDarkStage) Color(0xFF141416) else Color(0xFFEAEAEF)).copy(alpha = 0.92f * evCtrlW)
                drawCircle(sideFill, 9.0f * u * ctrlFit, Offset(ctrlL + 8.5f * u, ctrlY))
                drawCircle(sideFill, 9.0f * u * ctrlFit, Offset(ctrlR - 8.5f * u, ctrlY))
            }

            val skipIcCol = lerp(lerp(cs.onSecondaryContainer, fgInk, borderlessOrRingW), Color(0xFF0D0E10), evCtrlW)
            val playIcCol = lerp(lerp(cs.onPrimary, fgInk, borderlessOrRingW), Color.White, evCtrlW)
            val sideIcCol = fgInk.copy(alpha = 0.76f)
            val skipIcSz = (14.5f * matCtrlW + 17.5f * solCtrlW + 14.0f * leanCtrlW + 14.0f * evCtrlW) * u * ctrlFit
            val playIcSz = (19.0f * matCtrlW + 24.5f * solCtrlW + 17.0f * leanCtrlW + 19.5f * evCtrlW) * u * ctrlFit
            drawPreviewIcon(paths.shuffle, ctrlL + 8.5f * u, ctrlY, 11.2f * u * ctrlFit, sideIcCol)
            drawPreviewIcon(paths.prev, prevCX, ctrlY, skipIcSz, skipIcCol)
            drawPreviewIcon(if (playing) paths.pause else paths.play, cx, ctrlY, playIcSz, playIcCol)
            drawPreviewIcon(paths.next, nextCX, ctrlY, skipIcSz, skipIcCol)
            drawPreviewIcon(paths.repeat, ctrlR - 8.5f * u, ctrlY, 11.2f * u * ctrlFit, sideIcCol)

            // 10) Bottom Stage Tab Strip (`次に再生` | `歌詞` | `関連` — ALWAYS present in BOTH 横 & 縦!)
            val tabGap = 4.5f * u
            val tabW = ((ctrlW - tabGap * 2f) / 3f).coerceAtLeast(18f)
            val tabH = 16.5f * u
            val tabIcons = arrayOf(paths.queue, paths.lyrics, paths.explore)
            val tabNames = arrayOf("次に再生", "歌詞", "関連")
            val pillFill = lerp(fgInk.copy(alpha = 0.14f), evModFill.copy(alpha = 0.96f), evCtrlW)
            val showPill = (matCtrlW + leanCtrlW + evCtrlW).coerceIn(0f, 1f)
            for (i in 0..2) {
                val tl = ctrlL + i * (tabW + tabGap)
                if (showPill > 0.02f) {
                    drawRoundRect(pillFill.copy(alpha = pillFill.alpha * showPill), Offset(tl, tabsY - tabH * 0.5f), Size(tabW, tabH), CornerRadius(tabH * 0.5f, tabH * 0.5f))
                }
                val midX = tl + tabW * 0.5f
                val icOff = min(12f * u, tabW * 0.28f)
                drawPreviewIcon(tabIcons[i], midX - icOff, tabsY, 7.6f * u * ctrlFit, fgInk.copy(alpha = 0.88f))
                drawPreviewLabel(measurer, tabNames[i], midX + icOff * 0.42f, tabsY, tabW * 0.65f, 5.8f * u * ctrlFit, fgInk.copy(alpha = 0.88f), headFam, FontWeight.Medium, align = 1)
            }
        }
    }
}
