package app.soniva.desktop.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.onPointerEvent
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.soniva.player.History
import app.soniva.ui.HomeReturnFlight
import app.soniva.ui.Ic
import app.soniva.ui.SupernovaMath
import app.soniva.ui.SupernovaMath.ramp
import app.soniva.ui.SupernovaMotion
import app.soniva.ui.SupernovaMotion.Companion.arrival
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.jetbrains.skia.Image as SkiaImage
import java.awt.AWTEvent
import java.awt.Toolkit
import java.awt.event.AWTEventListener
import java.awt.event.InputEvent
import java.awt.event.MouseEvent
import javax.swing.SwingUtilities
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Pure testable screen-shake envelope for the Desktop SUPERNOVA Easter Egg:
 *  - Starts at `0f`, grows smoothly and monotonically (`u^2.35`), and reaches its gentle peak (`maxPx`, default `5.2f`)
 *    right before the Black Hole birth explosion (`charge -> 0.98f`), then settles cleanly to `0f` once `born`.
 *  - In Act 2 core compression (`born && !exploding`), grows monotonically (`compression^2.2`) right up to the
 *    Act 3 supernova ignition, then stays `0f` during Home reassembly.
 */
object DesktopSupernovaShakeMath {
    fun shakeAmplitudePx(
        charge: Float,
        born: Boolean,
        compression: Float,
        exploding: Boolean,
        maxPx: Float = 5.2f,
    ): Float {
        if (exploding) return 0f
        if (born) {
            val c = compression.coerceIn(0f, 1f)
            return if (c <= 0.01f) 0f else (maxPx * 0.95f) * c.pow(2.2f)
        }
        val ch = charge.coerceIn(0f, 1f)
        if (ch <= 0.06f) return 0f
        val u = ((ch - 0.06f) / 0.92f).coerceIn(0f, 1f)
        val settle = 1f - ramp(0.988f, 1.0f, ch)
        return maxPx * u.pow(2.35f) * settle
    }
}

private sealed class DesktopSupernovaBody(
    val widthPx: Float,
    val heightPx: Float,
    val exactX: Float? = null,
    val exactY: Float? = null,
    val fromDocked: Boolean = false,
    val scaleBoost: Float = 1f,
) {
    class Jacket(
        val bitmap: ImageBitmap?,
        val fallbackBg: Color,
        val circle: Boolean,
        w: Float,
        h: Float,
        exactX: Float? = null,
        exactY: Float? = null,
        fromDocked: Boolean = false,
    ) : DesktopSupernovaBody(w, h, exactX, exactY, fromDocked, if (fromDocked) 1.38f else 1f)

    class IconControl(
        val iconPath: Path,
        val bg: Color,
        val fg: Color,
        val hasCircleBg: Boolean,
        w: Float,
        h: Float,
        exactX: Float,
        exactY: Float,
    ) : DesktopSupernovaBody(w, h, exactX, exactY, fromDocked = true, scaleBoost = 1.44f)

    class Glyph(
        val ch: String,
        val color: Color,
        val sizeSp: Float,
        w: Float,
        h: Float,
        exactX: Float? = null,
        exactY: Float? = null,
        fromDocked: Boolean = false,
    ) : DesktopSupernovaBody(w, h, exactX, exactY, fromDocked, if (fromDocked) 1.75f else 1f)
}

private sealed class DesktopHomeReturnPart(
    val targetRect: Rect,
    val flight: HomeReturnFlight,
) {
    class DockPill(
        target: Rect,
        flight: HomeReturnFlight,
        val fill: Color,
        val cornerPx: Float,
        val kind: Int, // 0=tabs, 1=playBar, 2=volume, 3=settings
    ) : DesktopHomeReturnPart(target, flight)

    class SpeedDialTile(
        target: Rect,
        flight: HomeReturnFlight,
        val bitmap: ImageBitmap?,
        val fallbackFill: Color,
    ) : DesktopHomeReturnPart(target, flight)

    class SongMixCard(
        target: Rect,
        flight: HomeReturnFlight,
        val bitmap: ImageBitmap?,
        val pillFill: Color,
        val barFill: Color,
    ) : DesktopHomeReturnPart(target, flight)
}

/**
 * Faithful 120 Hz Sub-Stepped Desktop Port of Mobile's `SUPERNOVA` Easter Egg (`SupernovaEasterEgg.kt` + `SupernovaArt.kt`):
 *  - Physical AWT `MOUSE_RELEASED` tracking ensures Act 1 NEVER stops early while the user holds the mouse button!
 *  - Moves the exact `Soniva について` monochrome squircle `SonivaAppIcon` (`stageGeo.aboutLogoRect`) seamlessly to center!
 *  - Matches Mobile draw & phase order 1:1 (`SPACE` dim -> hollowing dock shells & docked items -> centering Soniva icon ->
 *    emerging core ON TOP of absorbing icon -> whiteout flash -> `INK` silhouette orbiting debris!).
 *  - Gradual monotonic screen shake (`DesktopSupernovaShakeMath`) peaking right before Black Hole birth!
 *  - Act 3 Big Bang locks out all other user inputs (`onInputLockedChanged(true)` + full pointer consumption) and flies the
 *    scattered UI parts (Speed Dial jackets, Song Mix rows, and Bottom Dock pills) directly back into their Home seats!
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun SonivaSupernovaOverlay(
    active: Boolean,
    initialHoldReleased: Boolean,
    stageGeo: DesktopStageGeometry,
    playerUi: SonivaPlayerUiState,
    onTremorOffset: (Offset) -> Unit,
    onHideDockChanged: (Boolean) -> Unit,
    onInputLockedChanged: (Boolean) -> Unit = {},
    onHomeReassembleProgress: (Float) -> Unit = {},
    onSwitchToHome: () -> Unit,
    onFinished: () -> Unit,
) {
    if (!active) return

    val cs = MaterialTheme.colorScheme
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer()
    val scope = rememberCoroutineScope()

    val wordmarkBmp = remember {
        try {
            val bytes = Thread.currentThread().contextClassLoader
                ?.getResourceAsStream("soniva_supernova.png")
                ?.use { it.readBytes() }
            if (bytes != null) SkiaImage.makeFromEncoded(bytes).toComposeImageBitmap() else null
        } catch (_: Throwable) { null }
    }

    val artGeo = remember { DesktopSupernovaArtGeometry() }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val winW = constraints.maxWidth.toFloat().coerceAtLeast(1f)
        val winH = constraints.maxHeight.toFloat().coerceAtLeast(1f)

        val motion = remember { SupernovaMotion() }
        var frameTick by remember { mutableStateOf(0L) }
        var switchedToHome by remember { mutableStateOf(false) }
        val startLogoRect = remember {
            if (!stageGeo.aboutLogoRect.isEmpty) {
                stageGeo.aboutLogoRect
            } else {
                val sz = with(density) { 88.dp.toPx() }
                val cx = winW * 0.5f
                val cy = winH * 0.28f
                Rect(cx - sz * 0.5f, cy - sz * 0.5f, cx + sz * 0.5f, cy + sz * 0.5f)
            }
        }
        var pointerPos by remember { mutableStateOf(startLogoRect.center) }
        var startTouchPos by remember { mutableStateOf(startLogoRect.center) }
        var startTouchCaptured by remember { mutableStateOf(false) }

        // Global AWT physical mouse-button tracker: immune to Compose hit-test / Z-order / scroll cancellations!
        DisposableEffect(Unit) {
            val awtListener = AWTEventListener { event ->
                val me = event as? MouseEvent ?: return@AWTEventListener
                when (me.id) {
                    MouseEvent.MOUSE_DRAGGED, MouseEvent.MOUSE_MOVED -> {
                        val comp = me.component
                        if (comp != null) {
                            val root = SwingUtilities.getRoot(comp) ?: comp
                            val pt = SwingUtilities.convertPoint(comp, me.point, root)
                            val scaleX = if (root.width > 0) winW / root.width.toFloat() else 1f
                            val scaleY = if (root.height > 0) winH / root.height.toFloat() else 1f
                            val mapped = Offset(pt.x * scaleX, pt.y * scaleY)
                            if (!startTouchCaptured) {
                                startTouchPos = mapped
                                startTouchCaptured = true
                            }
                            pointerPos = mapped
                            if (motion.born && !motion.exploding) {
                                motion.steer((mapped.x / winW).coerceIn(0f, 1f))
                            }
                        }
                        // Failsafe: if button 1 was released outside the window while unfocused, release cleanly on next move
                        if (me.id == MouseEvent.MOUSE_MOVED &&
                            (me.modifiersEx and InputEvent.BUTTON1_DOWN_MASK) == 0 &&
                            !motion.born
                        ) {
                            motion.release()
                        }
                    }
                    MouseEvent.MOUSE_RELEASED -> {
                        if (me.button == MouseEvent.BUTTON1 || (me.modifiersEx and InputEvent.BUTTON1_DOWN_MASK) == 0) {
                            motion.release()
                        }
                    }
                }
            }
            try {
                Toolkit.getDefaultToolkit().addAWTEventListener(
                    awtListener,
                    AWTEvent.MOUSE_EVENT_MASK or AWTEvent.MOUSE_MOTION_EVENT_MASK,
                )
            } catch (_: Throwable) { }

            onDispose {
                try { Toolkit.getDefaultToolkit().removeAWTEventListener(awtListener) } catch (_: Throwable) { }
                onTremorOffset(Offset.Zero)
                onHideDockChanged(false)
                onInputLockedChanged(false)
                onHomeReassembleProgress(1f)
            }
        }

        LaunchedEffect(initialHoldReleased) {
            if (initialHoldReleased && !motion.born) {
                motion.release()
            }
        }

        // Pre-parsed 24x24 vector Paths for real docked controls
        val parsedIcons = remember {
            mapOf(
                "prev" to PathParser().parsePathString(Ic.PREV).toPath(),
                "play" to PathParser().parsePathString(Ic.PLAY).toPath(),
                "pause" to PathParser().parsePathString(Ic.PAUSE).toPath(),
                "next" to PathParser().parsePathString(Ic.NEXT).toPath(),
                "home" to PathParser().parsePathString(Ic.HOME_O).toPath(),
                "search" to PathParser().parsePathString(Ic.SEARCH).toPath(),
                "lib" to PathParser().parsePathString(Ic.LIBRARY_O).toPath(),
                "vol" to PathParser().parsePathString(Ic.SPEAKER).toPath(),
                "settings" to PathParser().parsePathString(Ic.SETTINGS).toPath(),
            )
        }

        // Real cached album jackets for Act 1 orbit + Act 3 Home Speed Dial / Song Mix return!
        val cachedJackets = remember {
            val urls = buildList {
                playerUi.current?.thumb?.takeIf { it.isNotBlank() }?.let(::add)
                History.list().take(16).forEach { sg -> sg.thumb?.takeIf { it.isNotBlank() }?.let(::add) }
            }.distinct()
            val out = ArrayList<ImageBitmap>()
            for (u in urls) {
                if (out.size >= 12) break
                val bmp = DesktopArtCache.getBestCached(u, 280)?.first?.bitmap
                if (bmp != null) out.add(bmp)
            }
            out
        }

        // Build Act 1 flying bodies (exact docked controls/glyphs + real cached jackets + Home glyphs)
        val bodiesAndItems = remember(winW.roundToInt(), winH.roundToInt()) {
            val bodies = ArrayList<DesktopSupernovaBody>()

            val pb = stageGeo.playBarRect
            val pa = stageGeo.playBarArtRect
            if (!pb.isEmpty) {
                val curBmp = DesktopArtCache.getBestCached(playerUi.current?.thumb, 180)?.first?.bitmap
                if (!pa.isEmpty) {
                    bodies.add(
                        DesktopSupernovaBody.Jacket(
                            bitmap = curBmp,
                            fallbackBg = cs.primaryContainer,
                            circle = true,
                            w = pa.width.coerceAtLeast(38f),
                            h = pa.height.coerceAtLeast(38f),
                            exactX = pa.center.x,
                            exactY = pa.center.y,
                            fromDocked = true,
                        ),
                    )
                }
                val playC = if (!stageGeo.playBarPlayRect.isEmpty) stageGeo.playBarPlayRect.center else Offset(pb.right - 56f, pb.center.y)
                val prevC = if (!stageGeo.playBarPrevRect.isEmpty) stageGeo.playBarPrevRect.center else Offset(playC.x - 34f, pb.center.y)
                val nextC = if (!stageGeo.playBarNextRect.isEmpty) stageGeo.playBarNextRect.center else Offset(playC.x + 34f, pb.center.y)
                bodies.add(
                    DesktopSupernovaBody.IconControl(
                        iconPath = parsedIcons[if (playerUi.isPlaying) "pause" else "play"]!!,
                        bg = cs.primary,
                        fg = cs.onPrimary,
                        hasCircleBg = true,
                        w = 36f,
                        h = 36f,
                        exactX = playC.x,
                        exactY = playC.y,
                    ),
                )
                bodies.add(
                    DesktopSupernovaBody.IconControl(
                        iconPath = parsedIcons["prev"]!!,
                        bg = cs.secondaryContainer,
                        fg = cs.onSurface,
                        hasCircleBg = false,
                        w = 28f,
                        h = 28f,
                        exactX = prevC.x,
                        exactY = prevC.y,
                    ),
                )
                bodies.add(
                    DesktopSupernovaBody.IconControl(
                        iconPath = parsedIcons["next"]!!,
                        bg = cs.secondaryContainer,
                        fg = cs.onSurface,
                        hasCircleBg = false,
                        w = 28f,
                        h = 28f,
                        exactX = nextC.x,
                        exactY = nextC.y,
                    ),
                )

                val titleStr = (playerUi.current?.title ?: "再生中の曲はありません").take(10)
                var tx = (if (!pa.isEmpty) pa.right else pb.left + 48f) + 14f
                for (ch in titleStr) {
                    if (!ch.isWhitespace()) {
                        bodies.add(
                            DesktopSupernovaBody.Glyph(
                                ch = ch.toString(),
                                color = cs.onSurface,
                                sizeSp = 13.5f,
                                w = 18f,
                                h = 22f,
                                exactX = tx,
                                exactY = pb.center.y - 5f,
                                fromDocked = true,
                            ),
                        )
                    }
                    tx += 14f
                }
            }

            val tb = stageGeo.tabBarRect
            if (!tb.isEmpty) {
                val step = tb.width / 3f
                val tabDefs = listOf(
                    Triple(parsedIcons["home"]!!, "ホーム", cs.onSurfaceVariant),
                    Triple(parsedIcons["search"]!!, "検索", cs.onSurfaceVariant),
                    Triple(parsedIcons["lib"]!!, "ライブラリ", cs.onSurfaceVariant),
                )
                tabDefs.forEachIndexed { i, (icPath, lbl, tint) ->
                    val cx = tb.left + step * (i + 0.5f)
                    val cy = tb.center.y
                    val showLbl = DesktopMaterialThemeState.showTabLabels && tb.width > 240f
                    bodies.add(
                        DesktopSupernovaBody.IconControl(
                            iconPath = icPath,
                            bg = Color.Transparent,
                            fg = tint,
                            hasCircleBg = false,
                            w = 24f,
                            h = 24f,
                            exactX = if (showLbl) cx - 20f else cx,
                            exactY = cy,
                        ),
                    )
                    if (showLbl) {
                        lbl.forEachIndexed { cIdx, ch ->
                            bodies.add(
                                DesktopSupernovaBody.Glyph(
                                    ch = ch.toString(),
                                    color = tint,
                                    sizeSp = 12.5f,
                                    w = 15f,
                                    h = 18f,
                                    exactX = cx - 2f + cIdx * 13f,
                                    exactY = cy,
                                    fromDocked = true,
                                ),
                            )
                        }
                    }
                }
            }

            // Big real album jackets flying in from off-left!
            var jacketCount = 0
            for (bmp in cachedJackets) {
                if (jacketCount >= 10) break
                val side = 82f + (jacketCount % 3) * 12f
                bodies.add(DesktopSupernovaBody.Jacket(bmp, cs.surfaceContainerHigh, false, side, side))
                jacketCount++
            }
            while (jacketCount < 6) {
                val side = 80f + (jacketCount % 2) * 14f
                val fb = if (jacketCount % 2 == 0) cs.primaryContainer else cs.tertiaryContainer
                bodies.add(DesktopSupernovaBody.Jacket(null, fb, false, side, side))
                jacketCount++
            }

            // Home & Settings characters flying in from off-left
            val glyphCols = listOf(Color.White, Color(DesktopSupernovaArtGeometry.PEACH), cs.primary)
            "Sonivaスピードダイヤル音楽".take(12).forEachIndexed { idx, ch ->
                bodies.add(
                    DesktopSupernovaBody.Glyph(
                        ch = ch.toString(),
                        color = glyphCols[idx % glyphCols.size],
                        sizeSp = 28f + (idx % 3) * 5f,
                        w = 36f,
                        h = 40f,
                    ),
                )
            }

            val specs = bodies.map { b ->
                SupernovaMath.SpawnSpec(b.widthPx, b.heightPx, b.exactX, b.exactY, b.fromDocked)
            }
            val seeds = SupernovaMath.buildOrbitSeedsFromSpecs(specs, winW, winH)
            val items = seeds.map { SupernovaMotion.Item(it) }
            bodies to items
        }

        // Act 3 Scattered-Parts-to-Home Flights:
        //  1) 3x5 offset-seam surface tiles (Mobile `SupernovaHomeReturn.pieces`)
        //  2) Real Speed Dial square album tiles, Song Mix rows, and Bottom Dock pills (`Tabs`, `再生バー`, `Volume`, `Settings`)
        //     flying outward from `(0.5, 0.5)` directly into their exact resting Home screen coordinates!
        val returnSurfaceFragments = remember(winW.roundToInt(), winH.roundToInt()) {
            val rows = if (winH > winW) 5 else 3
            val cols = if (winH > winW) 3 else 5
            buildList {
                var idx = 0
                for (r in 0 until rows) {
                    val shift = if (r % 2 == 0) 0.17f else -0.17f
                    fun edgeX(c: Int) = if (c == 0) 0f else if (c == cols) winW else winW * (c + shift) / cols
                    for (c in 0 until cols) {
                        val rect = Rect(edgeX(c), winH * r / rows, edgeX(c + 1), winH * (r + 1) / rows)
                        add(rect to HomeReturnFlight(rect.center.x / winW, rect.center.y / winH, idx++, paper = true))
                    }
                }
            }
        }

        val returnHomeParts = remember(winW.roundToInt(), winH.roundToInt(), cachedJackets) {
            val parts = ArrayList<DesktopHomeReturnPart>()
            var fIdx = 20
            val padX = with(density) { 36.dp.toPx() }.coerceAtMost(winW * 0.08f)
            val topY = with(density) { 108.dp.toPx() }

            // (a) Speed Dial square tiles landing directly into the Home Speed Dial grid!
            val sdRows = DesktopMaterialThemeState.speedDialRows.coerceIn(1, 3)
            val sdTile = with(density) { 112.dp.toPx() }.coerceAtMost((winW - padX * 2f) / 6f)
            val sdGap = with(density) { 10.dp.toPx() }
            val sdCols = (((winW - padX * 2f) / (sdTile + sdGap)).toInt()).coerceIn(4, 7)
            for (r in 0 until sdRows) {
                for (c in 0 until sdCols) {
                    val k = r * sdCols + c
                    val l = padX + c * (sdTile + sdGap)
                    val t = topY + r * (sdTile + sdGap)
                    val rect = Rect(l, t, l + sdTile, t + sdTile)
                    val bmp = cachedJackets.getOrNull(k % cachedJackets.size.coerceAtLeast(1))
                    val fb = if (k % 2 == 0) cs.primaryContainer else cs.secondaryContainer
                    parts.add(
                        DesktopHomeReturnPart.SpeedDialTile(
                            target = rect,
                            flight = HomeReturnFlight(rect.center.x / winW, rect.center.y / winH, fIdx++, paper = false),
                            bitmap = bmp,
                            fallbackFill = fb,
                        ),
                    )
                }
            }

            // (b) Multi-column Song Mix cards landing directly into the middle Home Song Mix section!
            val mixTop = topY + sdRows * (sdTile + sdGap) + with(density) { 54.dp.toPx() }
            if (mixTop + 120f < winH - 110f) {
                val mixCols = if (winW >= with(density) { 880.dp.toPx() }) 2 else 1
                val colGap = with(density) { 16.dp.toPx() }
                val colW = ((winW - padX * 2f - colGap * (mixCols - 1)) / mixCols).coerceAtLeast(160f)
                val rowH = with(density) { 52.dp.toPx() }
                for (mc in 0 until mixCols) {
                    for (mr in 0 until 3) {
                        val ry = mixTop + mr * (rowH + with(density) { 8.dp.toPx() })
                        if (ry + rowH > winH - 104f) break
                        val rx = padX + mc * (colW + colGap)
                        val rect = Rect(rx, ry, rx + colW, ry + rowH)
                        val bmp = cachedJackets.getOrNull((mc * 3 + mr) % cachedJackets.size.coerceAtLeast(1))
                        parts.add(
                            DesktopHomeReturnPart.SongMixCard(
                                target = rect,
                                flight = HomeReturnFlight(rect.center.x / winW, rect.center.y / winH, fIdx++, paper = false),
                                bitmap = bmp,
                                pillFill = cs.surfaceContainer,
                                barFill = cs.onSurface.copy(alpha = 0.24f),
                            ),
                        )
                    }
                }
            }

            // (c) The 4 Bottom Dock pills flying straight into their exact resting `stageGeo` seats!
            val dockH = with(density) { 58.dp.toPx() }
            val dockBottom = winH - with(density) { 16.dp.toPx() }
            val tabRect = if (!stageGeo.tabBarRect.isEmpty) {
                stageGeo.tabBarRect
            } else {
                Rect(winW * 0.5f - 360f, dockBottom - dockH, winW * 0.5f - 100f, dockBottom)
            }
            val playRect = if (!stageGeo.playBarRect.isEmpty) {
                stageGeo.playBarRect
            } else {
                Rect(tabRect.right + 12f, dockBottom - dockH, tabRect.right + 332f, dockBottom)
            }
            val volRect = Rect(playRect.right + 12f, dockBottom - dockH, (playRect.right + 180f).coerceAtMost(winW - 82f), dockBottom)
            val setRect = Rect(volRect.right + 12f, dockBottom - dockH, volRect.right + 12f + dockH, dockBottom)
            val dockCorner = if (DesktopMaterialThemeState.appTheme == 2) with(density) { 20.dp.toPx() } else dockH * 0.5f

            parts.add(DesktopHomeReturnPart.DockPill(tabRect, HomeReturnFlight(tabRect.center.x / winW, tabRect.center.y / winH, fIdx++, paper = false), cs.surfaceContainerHigh, dockCorner, 0))
            parts.add(DesktopHomeReturnPart.DockPill(playRect, HomeReturnFlight(playRect.center.x / winW, playRect.center.y / winH, fIdx++, paper = false), lerp(cs.surfaceContainerHigh, cs.primaryContainer, 0.24f), dockCorner, 1))
            parts.add(DesktopHomeReturnPart.DockPill(volRect, HomeReturnFlight(volRect.center.x / winW, volRect.center.y / winH, fIdx++, paper = false), cs.surfaceContainerHigh, dockCorner, 2))
            parts.add(DesktopHomeReturnPart.DockPill(setRect, HomeReturnFlight(setRect.center.x / winW, setRect.center.y / winH, fIdx++, paper = false), cs.surfaceContainerHigh, dockCorner, 3))
            parts
        }

        // Exact Mobile `SupernovaStageOverlay.advance` focal trajectory:
        // Starts at `startLogoRect.center`, glides smoothly to `(winW * 0.5f, winH * 0.5f)` along `motion.logoToCenter`,
        // with subtle clamped elastic pull (`dragWeight = 0.12f`) decaying to dead-center on convergence!
        fun currentFocalPoint(): Offset {
            val screenCX = winW * 0.5f
            val screenCY = winH * 0.5f
            if (motion.born) return Offset(screenCX, screenCY)
            val moveT = motion.logoToCenter
            val dragWeight = 0.12f * ramp(0.02f, 0.20f, motion.charge) * (1f - motion.converge)
            val maxPull = with(density) { 28.dp.toPx() }
            val dragDX = ((pointerPos.x - startTouchPos.x) * dragWeight).coerceIn(-maxPull, maxPull)
            val dragDY = ((pointerPos.y - startTouchPos.y) * dragWeight).coerceIn(-maxPull, maxPull)
            val baseX = startLogoRect.center.x + (screenCX - startLogoRect.center.x) * moveT
            val baseY = startLogoRect.center.y + (screenCY - startLogoRect.center.y) * moveT
            return Offset(
                x = (baseX + dragDX).coerceIn(winW * 0.12f, winW * 0.88f),
                y = (baseY + dragDY).coerceIn(winH * 0.12f, winH * 0.88f),
            )
        }

        // 120 Hz fixed-timestep physics loop — zero animation drift across any monitor refresh rate!
        LaunchedEffect(winW, winH) {
            var lastNs = System.nanoTime()
            while (true) {
                var done = false
                withFrameNanos { nowNs ->
                    val rawDt = ((nowNs - lastNs) / 1_000_000_000f).coerceIn(0f, 0.05f)
                    lastNs = nowNs
                    val steps = ceil(rawDt * 120f).toInt().coerceAtLeast(1)
                    val subDt = rawDt / steps
                    val (_, items) = bodiesAndItems

                    repeat(steps) {
                        motion.advance(subDt)
                        if (!motion.born) {
                            val focal = currentFocalPoint()
                            val gap = 5.5f * (1f - ramp(0.88f, 0.99f, motion.charge))
                            for (it in items) {
                                val s = it.seed
                                it.step(
                                    motion = motion,
                                    spawnX = s.spawnNormX * winW,
                                    spawnY = s.spawnNormY * winH,
                                    focusX = focal.x,
                                    focusY = focal.y,
                                    dt = subDt,
                                    density = 1f,
                                )
                                if (it.detached && !it.state.absorbed) {
                                    it.state.setFootprint(s.widthPx, s.heightPx)
                                    it.markEnteredIfInside(0f)
                                    if (!motion.returning) {
                                        it.confineToViewport(winW, winH)
                                    }
                                    it.shake(motion, 2.2f * motion.tremble)
                                }
                            }
                            if (!motion.returning) {
                                for (i in 0 until items.size) {
                                    val a = items[i]
                                    if (!a.detached || a.state.absorbed) continue
                                    for (j in i + 1 until items.size) {
                                        val b = items[j]
                                        if (!b.detached || b.state.absorbed) continue
                                        SupernovaMath.collide(a.state, b.state, gap = gap, dt = subDt, contactScale = 0.96f)
                                    }
                                }
                            }
                        }
                    }

                    // Gradual monotonic screen shake: starts at 0, peaks right before Black Hole birth (and right before Act 3 explosion)!
                    val shakeAmp = DesktopSupernovaShakeMath.shakeAmplitudePx(
                        charge = motion.charge,
                        born = motion.born,
                        compression = motion.compression,
                        exploding = motion.exploding,
                        maxPx = with(density) { 4.8.dp.toPx() },
                    )
                    if (shakeAmp > 0.02f) {
                        val t = motion.elapsed
                        val sx = shakeAmp * (0.72f * sin(t * 63f) + 0.28f * sin(t * 101f))
                        val sy = shakeAmp * (0.68f * cos(t * 57f) + 0.32f * sin(t * 89f))
                        onTremorOffset(Offset(sx, sy))
                    } else {
                        onTremorOffset(Offset.Zero)
                    }

                    // Lock out all user inputs during Act 3 supernova explosion & Home reassembly!
                    onInputLockedChanged(motion.exploding)

                    // Hide real bottom dock during Act 1 lift/Act 2/early Act 3 until flying dock pills land at BARS_RETURN!
                    val hideDock = (motion.charge >= SupernovaMath.FIRST_LIFT * 0.6f && !motion.finished) &&
                        !(motion.exploding && motion.homeProgress >= HomeReturnFlight.BARS_RETURN)
                    onHideDockChanged(hideDock)

                    // Behind the pitch-black CRT collapse beat (`NOVA_END..BANG`), switch silently to Home with reassembleP = 0f!
                    if (motion.exploding && motion.novaAge >= SupernovaMotion.NOVA_END) {
                        if (!switchedToHome) {
                            switchedToHome = true
                            onHomeReassembleProgress(0f)
                            onSwitchToHome()
                        }
                        if (motion.novaAge >= SupernovaMotion.BANG) {
                            onHomeReassembleProgress(motion.homeProgress)
                        }
                    }

                    if (motion.finished || (motion.exploding && motion.novaAge >= SupernovaMotion.HOME_END)) {
                        done = true
                    }
                    frameTick = nowNs
                }
                if (done) {
                    onTremorOffset(Offset.Zero)
                    onHideDockChanged(false)
                    onInputLockedChanged(false)
                    onHomeReassembleProgress(1f)
                    onFinished()
                    break
                }
            }
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                // Consume ALL pointer & scroll wheel events at Initial pass while Act 3 explosion / Home return is running!
                .pointerInput(Unit) {
                    awaitPointerEventScope {
                        while (true) {
                            val ev = awaitPointerEvent(PointerEventPass.Initial)
                            if (motion.exploding) {
                                ev.changes.forEach { it.consume() }
                            }
                        }
                    }
                }
                .onPointerEvent(PointerEventType.Move) { ev ->
                    if (motion.exploding) return@onPointerEvent
                    val pos = ev.changes.firstOrNull()?.position ?: return@onPointerEvent
                    pointerPos = pos
                    motion.steer(pos.x / winW)
                }
                .pointerInput(winW, winH) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        if (motion.exploding) {
                            down.consume()
                            return@awaitEachGesture
                        }
                        pointerPos = down.position
                        var coreGateJob: Job? = null
                        // Mobile 0.42s post-birth reveal gate + 220ms hold gate before core compression begins!
                        if (motion.born && !motion.exploding && motion.age >= 0.42f) {
                            val dist = hypot(down.position.x - winW * 0.5f, down.position.y - winH * 0.5f)
                            val hitR = min(winW, winH) * 0.26f
                            if (dist <= hitR) {
                                coreGateJob = scope.launch {
                                    delay(220L)
                                    if (motion.born && !motion.exploding) motion.pressCore()
                                }
                            }
                        }
                        waitForUpOrCancellation()
                        coreGateJob?.cancel()
                        motion.release()
                    }
                },
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val _t = frameTick
                val w = size.width
                val h = size.height
                val side = min(w, h)
                val focal = currentFocalPoint()

                if (!motion.born) {
                    // ================= ACT 1: EXACT MOBILE DRAW & PHASE ORDER =================
                    // 1) SPACE dim background (drawn only while whiteout < 1f)
                    if (motion.whiteout < 1f) {
                        val dimA = motion.dim.coerceIn(0f, 1f)
                        if (dimA > 0.004f) {
                            drawRect(Color(DesktopSupernovaArtGeometry.SPACE).copy(alpha = dimA))
                        }

                        // 2) Hollowing Bottom Dock Shells + Still-Docked Items (sitting in their exact slots until ripped free!)
                        if (motion.charge >= SupernovaMath.FIRST_LIFT * 0.6f && motion.charge < 0.66f) {
                            val shellCollapse = ramp(0.40f, 0.64f, motion.charge)
                            val shellAlpha = (1f - shellCollapse).coerceIn(0f, 1f)
                            if (shellAlpha > 0.01f) {
                                fun drawCollapsingPill(r: Rect, baseFill: Color) {
                                    if (r.isEmpty) return
                                    val cx = r.center.x + (focal.x - r.center.x) * shellCollapse * 0.42f
                                    val cy = r.center.y + (focal.y - r.center.y) * shellCollapse * 0.42f
                                    val sc = (1f - 0.52f * shellCollapse).coerceAtLeast(0.06f)
                                    val rw = r.width * sc
                                    val rh = r.height * sc
                                    drawRoundRect(
                                        color = baseFill.copy(alpha = shellAlpha),
                                        topLeft = Offset(cx - rw * 0.5f, cy - rh * 0.5f),
                                        size = Size(rw, rh),
                                        cornerRadius = CornerRadius(rh * 0.5f, rh * 0.5f),
                                    )
                                }
                                drawCollapsingPill(stageGeo.tabBarRect, cs.surfaceContainerHigh)
                                drawCollapsingPill(stageGeo.playBarRect, lerp(cs.surfaceContainerHigh, cs.primaryContainer, 0.28f))
                            }
                        }

                        val (bodies, items) = bodiesAndItems
                        for (item in items) {
                            if (item.detached) continue
                            val body = bodies.getOrNull(item.seed.id) ?: continue
                            if (body.fromDocked && body.exactX != null && body.exactY != null && motion.charge >= SupernovaMath.FIRST_LIFT * 0.6f) {
                                val preTremble = motion.tremble * 1.4f
                                val jx = sin(motion.elapsed * 83f + item.seed.id) * preTremble
                                val jy = cos(motion.elapsed * 71f + item.seed.id) * preTremble
                                drawSingleSupernovaBody(body, body.exactX + jx, body.exactY + jy, 0f, 1f, 1f, 0f, null, measurer)
                            }
                        }

                        // 3) Exact `Soniva について` Monochrome Squircle Icon (`SonivaAppIcon`) dropping & gliding from `startLogoRect` to `focal`!
                        val c = motion.charge
                        val absorb = ramp(0.56f, 0.80f, c)
                        if (absorb < 1f) {
                            val iconShake = DesktopSupernovaShakeMath.shakeAmplitudePx(c, false, 0f, false, 3.2f)
                            val jx = iconShake * (0.72f * sin(motion.elapsed * 55f) + 0.28f * sin(motion.elapsed * 89f))
                            val jy = iconShake * (0.59f * cos(motion.elapsed * 67f) + 0.21f * sin(motion.elapsed * 97f))
                            val swell = 1f + 0.14f * motion.logoToCenter
                            val logoScale = swell * (1f - absorb * 0.74f)
                            val spinTrigger = ramp(0.28f, 0.82f, c)
                            val spinDeg = 210f * spinTrigger * spinTrigger
                            val logoAlpha = (1f - absorb).coerceIn(0f, 1f)
                            val baseIconSide = min(startLogoRect.width, startLogoRect.height) * (86f / 88f)
                            val drawSide = baseIconSide * logoScale
                            // Squircle morphs gently into a circle as it merges into the circular singularity core
                            val cornerFrac = 0.25f + 0.25f * absorb

                            withTransform({
                                translate(focal.x + jx, focal.y + jy)
                                rotate(spinDeg, Offset.Zero)
                            }) {
                                drawRoundRect(
                                    color = SonivaBrandIcon.BG.copy(alpha = logoAlpha),
                                    topLeft = Offset(-drawSide * 0.5f, -drawSide * 0.5f),
                                    size = Size(drawSide, drawSide),
                                    cornerRadius = CornerRadius(drawSide * cornerFrac, drawSide * cornerFrac),
                                )
                                val pathScale = (drawSide * (56f / 72f)) / 56f
                                withTransform({
                                    scale(pathScale, pathScale, Offset.Zero)
                                    translate(-54f, -54f)
                                }) {
                                    drawPath(artGeo.brandCookiePath, color = SonivaBrandIcon.FG.copy(alpha = logoAlpha))
                                    drawPath(artGeo.brandPlayPath, color = SonivaBrandIcon.BG.copy(alpha = logoAlpha))
                                }
                            }
                        }

                        // 4) Emerging Singularity Core drawn ON TOP of the absorbing Soniva icon (`SupernovaEasterEgg.kt:1508`)!
                        artGeo.drawCore(this, focal.x, focal.y, side, motion.charge)
                    }

                    // 5) Whiteout Flash (`SupernovaEasterEgg.kt:1512-1514`)
                    val whiteA = motion.whiteout.coerceIn(0f, 1f)
                    if (whiteA > 0.004f) {
                        drawRect(Color.White.copy(alpha = whiteA))
                    }

                    // 6) Detached Orbiting Bodies + Motion-Exposure Trails + Crisp INK Silhouette Inversion over Whiteout!
                    val (bodies, items) = bodiesAndItems
                    val sil = motion.silhouette
                    val exposure = motion.exposure
                    val silFilter = if (sil > 0.04f) {
                        val inv = 1f - sil
                        val rInk = ((DesktopSupernovaArtGeometry.INK ushr 16) and 0xFF) * sil
                        val gInk = ((DesktopSupernovaArtGeometry.INK ushr 8) and 0xFF) * sil
                        val bInk = (DesktopSupernovaArtGeometry.INK and 0xFF) * sil
                        ColorFilter.colorMatrix(
                            ColorMatrix(
                                floatArrayOf(
                                    inv, 0f, 0f, 0f, rInk,
                                    0f, inv, 0f, 0f, gInk,
                                    0f, 0f, inv, 0f, bInk,
                                    0f, 0f, 0f, 1f, 0f,
                                ),
                            ),
                        )
                    } else null

                    for (item in items) {
                        if (!item.detached || item.state.absorbed || item.state.alpha <= 0.01f) continue
                        val body = bodies.getOrNull(item.seed.id) ?: continue
                        val st = item.state
                        val rampBoost = ramp(item.seed.detachCharge, item.seed.detachCharge + 0.06f, motion.charge)
                        val boost = 1f + (body.scaleBoost - 1f) * rampBoost
                        val sc = (st.scale * boost).coerceAtLeast(0.02f)
                        val a = st.alpha.coerceIn(0f, 1f)
                        val curX = st.x + item.jitterX
                        val curY = st.y + item.jitterY

                        if (exposure > 0.004f) {
                            val speed = item.edgeSpeed()
                            if (speed > 130f) {
                                val trailSpan = (exposure * 1.15f).coerceAtMost(0.030f)
                                for (g in 4 downTo 1) {
                                    val lag = trailSpan * (g / 4f)
                                    val gx = curX - st.vx * lag
                                    val gy = curY - st.vy * lag
                                    val gRot = st.rotationDeg - st.spin * lag
                                    val ga = a * (0.24f * (5 - g) / 4f)
                                    drawSingleSupernovaBody(body, gx, gy, gRot, sc * (1f - 0.025f * g), ga, sil, silFilter, measurer)
                                }
                            }
                        }

                        drawSingleSupernovaBody(body, curX, curY, st.rotationDeg, sc, a, sil, silFilter, measurer)
                    }
                } else {
                    // ================= ACT 2 & ACT 3: BLACK HOLE -> SUPERNOVA -> CRT -> SCATTERED PARTS FLY HOME =================
                    if (motion.novaAge < SupernovaMotion.BANG) {
                        artGeo.drawBlackHoleAndNova(
                            scope = this,
                            w = w,
                            h = h,
                            age = motion.age,
                            tilt = motion.tilt,
                            compression = motion.compression,
                            travel = motion.travel,
                            novaAge = motion.novaAge,
                            wordmark = wordmarkBmp,
                        )
                    } else {
                        val t = motion.homeProgress
                        // Space backdrop dissolves away as the 3x5 surface fragments & live Home screen join together!
                        val spaceVeil = (1f - SupernovaMotion.ease(0.18f, HomeReturnFlight.PAPER_JOINED, t)).coerceIn(0f, 1f)
                        if (spaceVeil > 0.004f) {
                            drawRect(Color(DesktopSupernovaArtGeometry.SPACE).copy(alpha = spaceVeil * 0.92f))
                        }

                        // 1) 3x5 Offset-Seam Surface Fragments erupting & joining into the Home canvas
                        if (t < HomeReturnFlight.PAPER_JOINED + 0.10f) {
                            for ((bounds, flight) in returnSurfaceFragments) {
                                flight.sample(t)
                                val fragAlpha = ((1f - ramp(HomeReturnFlight.PAPER_JOINED - 0.14f, HomeReturnFlight.PAPER_JOINED + 0.08f, t)) * 0.90f)
                                    .coerceIn(0f, 1f)
                                if (fragAlpha > 0.01f && flight.size > 0.01f) {
                                    val rad = min(bounds.width, bounds.height) * 0.40f * (1f - flight.settled)
                                    withTransform({
                                        translate(flight.x * w, flight.y * h)
                                        rotate(flight.rotation, Offset.Zero)
                                        scale(flight.size, flight.size, Offset.Zero)
                                    }) {
                                        drawRoundRect(
                                            color = cs.surface.copy(alpha = fragAlpha),
                                            topLeft = Offset(-bounds.width * 0.5f, -bounds.height * 0.5f),
                                            size = Size(bounds.width, bounds.height),
                                            cornerRadius = CornerRadius(rad, rad),
                                        )
                                    }
                                }
                            }
                        }

                        // 2) Scattered Home UI Parts (Speed Dial album tiles, Song Mix rows, and Bottom Dock pills)
                        //    flying outward from `(w/2, h/2)` directly into their exact resting Home screen coordinates!
                        val curArtBmp = DesktopArtCache.getBestCached(playerUi.current?.thumb, 180)?.first?.bitmap
                        for (part in returnHomeParts) {
                            val fl = part.flight
                            fl.sample(t)
                            if (fl.size <= 0.01f) continue
                            // Cross-dissolve smoothly into the real live Home / Dock widgets right as each part settles into its seat!
                            val handoffFade = 1f - ramp(0.86f, 1.0f, fl.settled)
                            if (handoffFade <= 0.01f) continue
                            val tr = part.targetRect
                            val hw = tr.width * 0.5f
                            val hh = tr.height * 0.5f

                            withTransform({
                                translate(fl.x * w, fl.y * h)
                                rotate(fl.rotation, Offset.Zero)
                                scale(fl.size, fl.size, Offset.Zero)
                            }) {
                                when (part) {
                                    is DesktopHomeReturnPart.SpeedDialTile -> {
                                        val cr = 18.dp.toPx()
                                        drawRoundRect(
                                            color = part.fallbackFill.copy(alpha = handoffFade),
                                            topLeft = Offset(-hw, -hh),
                                            size = Size(tr.width, tr.height),
                                            cornerRadius = CornerRadius(cr, cr),
                                        )
                                        if (part.bitmap != null) {
                                            val inset = 2f
                                            drawImage(
                                                image = part.bitmap,
                                                dstOffset = IntOffset((-hw + inset).roundToInt(), (-hh + inset).roundToInt()),
                                                dstSize = IntSize((tr.width - inset * 2f).roundToInt().coerceAtLeast(2), (tr.height - inset * 2f).roundToInt().coerceAtLeast(2)),
                                                alpha = handoffFade,
                                            )
                                        }
                                    }
                                    is DesktopHomeReturnPart.SongMixCard -> {
                                        val cr = 14.dp.toPx()
                                        drawRoundRect(
                                            color = part.pillFill.copy(alpha = handoffFade * 0.94f),
                                            topLeft = Offset(-hw, -hh),
                                            size = Size(tr.width, tr.height),
                                            cornerRadius = CornerRadius(cr, cr),
                                        )
                                        val thumbSz = (tr.height - 12f).coerceAtLeast(20f)
                                        if (part.bitmap != null) {
                                            drawImage(
                                                image = part.bitmap,
                                                dstOffset = IntOffset((-hw + 8f).roundToInt(), (-thumbSz * 0.5f).roundToInt()),
                                                dstSize = IntSize(thumbSz.roundToInt(), thumbSz.roundToInt()),
                                                alpha = handoffFade,
                                            )
                                        } else {
                                            drawRoundRect(
                                                color = cs.primaryContainer.copy(alpha = handoffFade),
                                                topLeft = Offset(-hw + 8f, -thumbSz * 0.5f),
                                                size = Size(thumbSz, thumbSz),
                                                cornerRadius = CornerRadius(8f, 8f),
                                            )
                                        }
                                        val lineStart = -hw + 18f + thumbSz
                                        val titleW = (tr.width * 0.48f).coerceAtMost(hw - lineStart - 16f).coerceAtLeast(24f)
                                        val subW = (titleW * 0.65f).coerceAtLeast(18f)
                                        drawRoundRect(part.barFill.copy(alpha = handoffFade * 0.52f), Offset(lineStart, -9f), Size(titleW, 7f), CornerRadius(4f, 4f))
                                        drawRoundRect(part.barFill.copy(alpha = handoffFade * 0.30f), Offset(lineStart, 4f), Size(subW, 6f), CornerRadius(3f, 3f))
                                    }
                                    is DesktopHomeReturnPart.DockPill -> {
                                        drawRoundRect(
                                            color = part.fill.copy(alpha = handoffFade * 0.96f),
                                            topLeft = Offset(-hw, -hh),
                                            size = Size(tr.width, tr.height),
                                            cornerRadius = CornerRadius(part.cornerPx, part.cornerPx),
                                        )
                                        when (part.kind) {
                                            0 -> { // Tabs pill: Home / Search / Library icons
                                                val icons = listOf(parsedIcons["home"]!!, parsedIcons["search"]!!, parsedIcons["lib"]!!)
                                                val step = tr.width / 3f
                                                icons.forEachIndexed { idx, ic ->
                                                    val ix = -hw + step * (idx + 0.5f)
                                                    val col = if (idx == 0) cs.primary else cs.onSurfaceVariant
                                                    withTransform({
                                                        translate(ix, 0f)
                                                        scale(0.85f, 0.85f, Offset.Zero)
                                                        translate(-12f, -12f)
                                                    }) {
                                                        drawPath(ic, color = col.copy(alpha = handoffFade))
                                                    }
                                                }
                                            }
                                            1 -> { // Play bar pill: art + title bar + play circle
                                                val aSz = (tr.height - 16f).coerceAtLeast(24f)
                                                if (curArtBmp != null) {
                                                    drawImage(
                                                        image = curArtBmp,
                                                        dstOffset = IntOffset((-hw + 10f).roundToInt(), (-aSz * 0.5f).roundToInt()),
                                                        dstSize = IntSize(aSz.roundToInt(), aSz.roundToInt()),
                                                        alpha = handoffFade,
                                                    )
                                                } else {
                                                    drawCircle(cs.primaryContainer.copy(alpha = handoffFade), aSz * 0.5f, Offset(-hw + 10f + aSz * 0.5f, 0f))
                                                }
                                                drawCircle(cs.primary.copy(alpha = handoffFade), 16f, Offset(hw - 42f, 0f))
                                                withTransform({
                                                    translate(hw - 42f, 0f)
                                                    scale(0.72f, 0.72f, Offset.Zero)
                                                    translate(-12f, -12f)
                                                }) {
                                                    drawPath(parsedIcons[if (playerUi.isPlaying) "pause" else "play"]!!, color = cs.onPrimary.copy(alpha = handoffFade))
                                                }
                                            }
                                            2 -> { // Volume pill
                                                withTransform({
                                                    translate(-hw + 24f, 0f)
                                                    scale(0.8f, 0.8f, Offset.Zero)
                                                    translate(-12f, -12f)
                                                }) {
                                                    drawPath(parsedIcons["vol"]!!, color = cs.onSurface.copy(alpha = handoffFade))
                                                }
                                                val barL = -hw + 44f
                                                val barR = (hw - 18f).coerceAtLeast(barL + 12f)
                                                drawLine(cs.primary.copy(alpha = handoffFade), Offset(barL, 0f), Offset(barL + (barR - barL) * playerUi.masterVolume.coerceIn(0.15f, 1f), 0f), strokeWidth = 4f, cap = StrokeCap.Round)
                                            }
                                            3 -> { // Settings circle
                                                withTransform({
                                                    scale(0.88f, 0.88f, Offset.Zero)
                                                    translate(-12f, -12f)
                                                }) {
                                                    drawPath(parsedIcons["settings"]!!, color = cs.onSurface.copy(alpha = handoffFade))
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        // 3) Central Big Bang clover -> squircle bloom
                        if (t < 0.76f) {
                            val bloomA = (1f - ramp(0.42f, 0.74f, t)).coerceIn(0f, 1f)
                            artGeo.drawBigBangBloom(this, w, h, t, bloomA)
                        }
                    }
                }
            }

            // Mobile WINE circle / PEACH 'x' animated arrival exit button (`arrival(age - 0.72f)`) in Act 2 only!
            if (motion.born && !motion.exploding && motion.age > 0.72f) {
                val btnArr = arrival(motion.age - 0.72f).coerceIn(0f, 1.15f)
                if (btnArr > 0.02f) {
                    SonivaIconBtn(
                        iconPath = Ic.CLOSE,
                        size = 40.dp,
                        iconSize = 18.dp,
                        containerColor = Color(DesktopSupernovaArtGeometry.WINE),
                        contentColor = Color(DesktopSupernovaArtGeometry.PEACH),
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(top = (SONIVA_TITLEBAR_HEIGHT_DP + 10).dp, end = 22.dp),
                    ) {
                        onTremorOffset(Offset.Zero)
                        onHideDockChanged(false)
                        onInputLockedChanged(false)
                        onHomeReassembleProgress(1f)
                        onFinished()
                    }
                }
            }
        }
    }
}

private fun DrawScope.drawSingleSupernovaBody(
    body: DesktopSupernovaBody,
    px: Float,
    py: Float,
    rotDeg: Float,
    sc: Float,
    alpha: Float,
    sil: Float,
    silFilter: ColorFilter?,
    measurer: androidx.compose.ui.text.TextMeasurer,
) {
    if (alpha <= 0.008f || sc <= 0.015f) return
    val inkCol = Color(DesktopSupernovaArtGeometry.INK)
    withTransform({
        translate(px, py)
        if (abs(rotDeg) > 0.05f) rotate(rotDeg, Offset.Zero)
        scale(sc, sc, Offset.Zero)
    }) {
        val hw = body.widthPx * 0.5f
        val hh = body.heightPx * 0.5f
        when (body) {
            is DesktopSupernovaBody.Jacket -> {
                val cr = if (body.circle) min(hw, hh) else 14f
                if (body.bitmap != null) {
                    drawImage(
                        image = body.bitmap,
                        dstOffset = IntOffset((-hw).roundToInt(), (-hh).roundToInt()),
                        dstSize = IntSize((hw * 2f).roundToInt().coerceAtLeast(2), (hh * 2f).roundToInt().coerceAtLeast(2)),
                        alpha = alpha,
                        colorFilter = silFilter,
                    )
                } else {
                    val fill = lerp(body.fallbackBg, inkCol, sil)
                    drawRoundRect(fill.copy(alpha = alpha), Offset(-hw, -hh), Size(hw * 2f, hh * 2f), CornerRadius(cr, cr))
                }
            }
            is DesktopSupernovaBody.IconControl -> {
                if (body.hasCircleBg) {
                    val bgCol = lerp(body.bg, inkCol, sil)
                    drawCircle(bgCol.copy(alpha = alpha), radius = min(hw, hh), center = Offset.Zero)
                }
                val fgCol = lerp(body.fg, if (body.hasCircleBg && sil > 0.5f) Color.White else inkCol, sil)
                val icScale = (min(body.widthPx, body.heightPx) * (if (body.hasCircleBg) 0.52f else 0.78f)) / 24f
                withTransform({
                    scale(icScale, icScale, Offset.Zero)
                    translate(-12f, -12f)
                }) {
                    drawPath(body.iconPath, color = fgCol.copy(alpha = alpha))
                }
            }
            is DesktopSupernovaBody.Glyph -> {
                val gCol = lerp(body.color, inkCol, sil).copy(alpha = alpha)
                val res = measurer.measure(
                    text = body.ch,
                    style = TextStyle(
                        fontFamily = SonivaFonts.sans,
                        fontSize = body.sizeSp.sp,
                        fontWeight = FontWeight.Bold,
                        color = gCol,
                    ),
                )
                drawText(res, color = gCol, topLeft = Offset(-res.size.width * 0.5f, -res.size.height * 0.5f))
            }
        }
    }
}

private fun SupernovaMotion.Item.confineToViewport(winW: Float, winH: Float) {
    state.confine(0f, 0f, winW, winH, clampLeft = entered)
}

/** Exact 512-unit vector artwork & palette ported from `app/src/main/java/app/soniva/ui/SupernovaArt.kt`. */
private class DesktopSupernovaArtGeometry {
    val sealPath: Path = polarOutline { angle -> 1.0 + 0.12 * cos(8.0 * angle) }
    val cloverPath: Path = polarOutline { angle -> 1.0 + 0.24 * cos(4.0 * angle) }
    val squirclePath: Path = polarOutline { angle ->
        (abs(cos(angle)).pow(4.0) + abs(sin(angle)).pow(4.0)).pow(-0.25)
    }

    val brandCookiePath: Path = PathParser().parsePathString(SonivaBrandIcon.COOKIE_PATH).toPath()
    val brandPlayPath: Path = PathParser().parsePathString(SonivaBrandIcon.PLAY_PATH).toPath()

    private val streamPath: Path = PathParser().parsePathString(
        "M-237,44 C-141,35 -183,-139 -22,-139 C55,-139 113,-93 126,-23 C77,-117 -43,-105 -88,-46 C-133,13 -148,69 -236,58 Q-247,51 -237,44 Z",
    ).toPath()

    private val filamentPath: Path = PathParser().parsePathString(
        "M-179,33 C-134,1 -136,-94 -44,-117",
    ).toPath()

    private val starsX = FloatArray(92) { cos(2.399963f * it) }
    private val starsY = FloatArray(92) { sin(2.399963f * it) }

    private val diskBrush = Brush.linearGradient(
        0.00f to Color(GOLD),
        0.36f to Color(RED),
        0.72f to Color(PINK),
        1.00f to Color(CORAL),
        start = Offset(-205f, 65f),
        end = Offset(106f, -106f),
    )

    private fun polarOutline(reach: (Double) -> Double): Path {
        val count = 192
        val radii = FloatArray(count)
        var farthest = 0.0
        for (i in 0 until count) {
            val d = reach(2.0 * PI * i / count)
            radii[i] = d.toFloat()
            farthest = max(farthest, d)
        }
        val path = Path()
        for (i in 0 until count) {
            val r = (radii[i] / farthest).toFloat()
            val angle = (2.0 * PI * i / count).toFloat()
            val x = r * cos(angle)
            val y = r * sin(angle)
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        path.close()
        return path
    }

    fun drawCore(scope: DrawScope, cx: Float, cy: Float, side: Float, charge: Float) {
        val progress = ramp(0.54f, 0.80f, charge)
        if (progress <= 0f) return
        val radius = side * 0.069f * progress
        scope.withTransform({ translate(cx, cy) }) {
            drawSun(this, radius, 240f * progress, Color(CORAL), sealPath)
            drawCircle(Color(INK), radius = radius * 0.70f, center = Offset.Zero)
        }
    }

    fun drawBlackHoleAndNova(
        scope: DrawScope,
        w: Float,
        h: Float,
        age: Float,
        tilt: Float,
        compression: Float,
        travel: Float,
        novaAge: Float,
        wordmark: ImageBitmap?,
    ) {
        val side = min(w, h)
        if (side <= 0f) return
        if (novaAge >= SupernovaMotion.WHITE_FRAME) {
            drawCrtFinale(scope, w, h, novaAge)
            return
        }

        scope.drawRect(Color(SPACE))

        scope.withTransform({ translate(w * 0.5f, h * 0.5f) }) {
            if (age < 0.94f) {
                val edge = hypot(w, h) * 0.51f
                drawCircle(Color.White, radius = edge, center = Offset.Zero)
                drawWave(this, edge, age, Color(PEACH))
                drawWave(this, edge, age - 0.09f, Color(CORAL))
                drawWave(this, edge, age - 0.17f, Color(SPACE))
            }

            val intake = ramp(0f, SupernovaMotion.IGNITION, novaAge)
            if (intake < 1f) {
                val sc = (1f - intake).coerceAtLeast(0.001f)
                withTransform({ scale(sc, sc, Offset.Zero) }) {
                    drawSky(this, w, h, side, age, tilt, compression, travel)
                    val open = arrival(age - 0.19f)
                    if (open > 0f) {
                        val shake = side * compression * compression * 0.016f
                        val sx = shake * (0.7f * sin(age * 71f) + 0.3f * sin(age * 103f))
                        val sy = shake * (0.7f * cos(age * 79f) + 0.3f * sin(age * 93f))
                        val unit = (side / 512f * (1f - 0.14f * compression)).coerceAtLeast(0.001f)
                        withTransform({
                            translate(sx, sy)
                            scale(unit, unit, Offset.Zero)
                        }) {
                            val spin = travel * 230f + intake * 132f
                            drawSun(this, 157f * open, 38f * open + age * 4f + spin, Color(WINE), sealPath)
                            val disk = arrival(age - 0.29f)
                            if (disk > 0f) {
                                withTransform({
                                    scale(disk, disk, Offset.Zero)
                                    rotate(6f * tilt + 1.6f * sin(age * 0.85f) - 12f * (1f - disk), Offset.Zero)
                                }) {
                                    drawDisk(this, age, spin)
                                }
                                val reveal = ramp(0.46f, 0.82f, age) * (1f - ramp(0f, 0.76f, intake))
                                if (wordmark != null && reveal > 0.005f) {
                                    val ext = (224f * (0.94f + 0.06f * reveal)).roundToInt()
                                    drawImage(
                                        image = wordmark,
                                        dstOffset = IntOffset(-ext, -ext),
                                        dstSize = IntSize(ext * 2, ext * 2),
                                        alpha = reveal.coerceIn(0f, 1f),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        if (novaAge >= 0f) {
            drawNovaBurst(scope, w, h, novaAge)
        }
    }

    private fun drawSky(
        scope: DrawScope,
        w: Float,
        h: Float,
        side: Float,
        age: Float,
        tilt: Float,
        compression: Float,
        travel: Float,
    ) {
        val fade = ramp(0.23f, 0.56f, age)
        if (fade <= 0f) return
        val burst = SupernovaMotion.ease(0.2f, 1.22f, age, 0.2f, 0f)
        val radius = hypot(w, h) * 0.52f
        val inner = 0.34f * side
        for (i in starsX.indices) {
            val near = i % 4 == 0
            val d = (i * 0.17713f + age * (if (near) 0.026f else 0.011f) +
                travel * (if (near) 3.4f else 1.78f)) % 1f
            val r = (inner + (radius - inner) * d) * burst
            val opacity = (fade * ramp(0f, 0.09f, d) * (1f - ramp(0.89f, 1f, d))).coerceIn(0f, 1f)
            if (opacity <= 0.005f) continue
            val x = starsX[i]
            val y = starsY[i]
            val offset = tilt * side * (if (near) 0.08f else 0.025f)
            val sz = side * (if (near) 0.004f else 0.0022f)
            val col = Color(if (near) PEACH else STAR).copy(alpha = opacity)
            if (burst < 1f || compression > 0f) {
                val tail = r * (1f - (1f - burst) * 0.78f - compression * compression * 0.33f)
                scope.drawLine(col, Offset(x * tail + offset, y * tail), Offset(x * r + offset, y * r), strokeWidth = 2f * sz, cap = StrokeCap.Round)
            } else {
                scope.drawCircle(col, radius = sz, center = Offset(x * r + offset, y * r))
            }
        }
    }

    private fun drawDisk(scope: DrawScope, age: Float, spin: Float) {
        scope.drawCircle(Color(ROSE), radius = 143f, center = Offset.Zero)
        for (half in 0..1) {
            scope.withTransform({ rotate(half * 180f, Offset.Zero) }) {
                drawPath(streamPath, brush = diskBrush)
                drawPath(filamentPath, color = Color(if (half == 0) GOLD else PEACH), style = Stroke(width = 6f, cap = StrokeCap.Round))
            }
        }
        scope.drawCircle(Color(PINK), radius = 109f, center = Offset.Zero)
        scope.drawCircle(Color(PEACH), radius = 103f, center = Offset.Zero)
        val angle = (age * 42f + spin) % 360f
        scope.drawArc(Color(CORAL), startAngle = angle, sweepAngle = 82f, useCenter = false, topLeft = Offset(-110f, -110f), size = Size(220f, 220f), style = Stroke(width = 9f, cap = StrokeCap.Round))
        scope.drawArc(Color(PEACH), startAngle = (angle + 174f) % 360f, sweepAngle = 44f, useCenter = false, topLeft = Offset(-110f, -110f), size = Size(220f, 220f), style = Stroke(width = 9f, cap = StrokeCap.Round))
        val inkR = 96f * arrival(age - 0.38f)
        if (inkR > 0f) scope.drawCircle(Color(INK), radius = inkR, center = Offset.Zero)
    }

    private fun drawNovaBurst(scope: DrawScope, w: Float, h: Float, age: Float) {
        scope.withTransform({ translate(w * 0.5f, h * 0.5f) }) {
            val t = (age - SupernovaMotion.IGNITION) / (SupernovaMotion.WHITE_FRAME - SupernovaMotion.IGNITION)
            val radius = hypot(w, h) * 0.52f
            val seed = min(w, h) * 0.05f * ramp(0.06f, SupernovaMotion.IGNITION, age)
            val core = seed + (radius - seed) * SupernovaMotion.coreExpansion(age)
            if (t > 0f) {
                val open = SupernovaMotion.ease(0f, 0.62f, t, 0.25f, 0.18f)
                val front = radius * (0.32f * open + 0.68f * t)
                val release = SupernovaMotion.ease(0.1f, 0.56f, t)
                withTransform({ rotate(-18f + 30f * open, Offset.Zero) }) {
                    if (release < 1f) {
                        val base = front * (1.19f + 0.35f * release)
                        val tip = base + front * 0.4f * (1f - release)
                        val thickness = (front * 0.18f * (1f - release)).coerceAtLeast(1f)
                        for (ray in 0 until 8) {
                            val deg = ray * 45f
                            withTransform({ rotate(deg, Offset.Zero) }) {
                                drawLine(Color(RED), Offset(base, 0f), Offset(tip, 0f), strokeWidth = thickness, cap = StrokeCap.Round)
                            }
                            withTransform({ rotate(deg + 22.5f, Offset.Zero) }) {
                                drawCircle(Color(PEACH), radius = thickness * 0.44f, center = Offset(front * (0.96f + 0.42f * release), 0f))
                            }
                        }
                    }
                    drawSun(this, front, 0f, Color(RED), sealPath)
                    val inner = front * 0.74f * SupernovaMotion.ease(0.06f, 0.39f, t)
                    if (inner > core) drawCircle(Color(CORAL), radius = inner, center = Offset.Zero)
                }
            }
            if (core > 0f) drawCircle(Color.White, radius = core, center = Offset.Zero)
        }
    }

    private fun drawCrtFinale(scope: DrawScope, w: Float, h: Float, age: Float) {
        scope.drawRect(Color.Black)
        if (age >= SupernovaMotion.NOVA_END) return
        val rBase = min(w, h) * 0.021f
        val delay = 0.032f * (1f - SupernovaMotion.foldToDot(age))
        scope.withTransform({ translate(w * 0.5f, h * 0.5f) }) {
            drawFoldRect(this, w, h, rBase, age - delay * 2f, Color(PINK))
            drawFoldRect(this, w, h, rBase, age - delay, Color(CORAL))
            drawFoldRect(this, w, h, rBase, age, Color.White)
        }
    }

    private fun drawFoldRect(scope: DrawScope, w: Float, h: Float, radius: Float, time: Float, color: Color) {
        val vertical = SupernovaMotion.foldToBar(time)
        val horizontal = SupernovaMotion.foldToDot(time)
        val pin = radius * SupernovaMotion.dotScale(time)
        val x = (pin + (0.5f * w - pin) * (1f - 0.24f * vertical) * (1f - horizontal)).coerceAtLeast(0.5f)
        val y = (pin + (0.5f * h - pin) * (1f - vertical)).coerceAtLeast(0.5f)
        val corner = min(x, y) * vertical
        scope.drawRoundRect(color, topLeft = Offset(-x, -y), size = Size(x * 2f, y * 2f), cornerRadius = CornerRadius(corner, corner))
    }

    fun drawBigBangBloom(scope: DrawScope, w: Float, h: Float, t: Float, alpha: Float) {
        if (alpha <= 0.005f) return
        val radius = hypot(w, h) * 0.34f
        val pin = (min(w, h) * 0.003f).coerceAtLeast(1f)
        val bloom = SupernovaMotion.ease(0f, 0.52f, t, 0.28f, 0.21f)
        val unfold = SupernovaMotion.ease(0.06f, 0.63f, t, 0.30f, 0.23f)
        scope.withTransform({ translate(w * 0.5f, h * 0.5f) }) {
            if (unfold < 0.93f) {
                drawSun(this, pin + radius * 1.15f * bloom, -26f * (1f - bloom), Color(RED).copy(alpha = alpha * (1f - unfold)), cloverPath)
            }
            if (unfold > 0f) {
                drawSun(this, radius * 0.95f * unfold, 23f * (1f - unfold), Color(CORAL).copy(alpha = alpha * 0.72f), squirclePath)
            }
            val dotR = (pin + radius * bloom * 0.22f) * (1f - ramp(0.10f, 0.26f, t))
            if (dotR > 0.5f) drawCircle(Color(PEACH).copy(alpha = alpha), radius = dotR, center = Offset.Zero)
        }
    }

    private fun drawWave(scope: DrawScope, radius: Float, time: Float, color: Color) {
        if (time > 0f) {
            val r = radius * SupernovaMotion.ease(0f, 0.74f, time, 0.32f, 0.15f)
            if (r > 0.5f) scope.drawCircle(color, radius = r, center = Offset.Zero)
        }
    }

    private fun drawSun(scope: DrawScope, radius: Float, angleDeg: Float, color: Color, shape: Path) {
        if (radius <= 0.5f) return
        scope.withTransform({
            rotate(angleDeg, Offset.Zero)
            scale(radius, radius, Offset.Zero)
        }) {
            drawPath(shape, color = color)
        }
    }

    companion object {
        const val SPACE = 0xFF120B19.toInt()
        const val WINE = 0xFF530D3A.toInt()
        const val PEACH = 0xFFFFDFEE.toInt()
        const val CORAL = 0xFFFF80B1.toInt()
        const val GOLD = 0xFFFFB820.toInt()
        const val ROSE = 0xFFAE0639.toInt()
        const val RED = 0xFFFF2642.toInt()
        const val PINK = 0xFFFF007F.toInt()
        const val STAR = 0xFFB08AA4.toInt()
        const val INK = 0xFF190312.toInt()
    }
}
