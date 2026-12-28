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
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.onPointerEvent
import androidx.compose.ui.input.pointer.pointerInput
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

/**
 * Faithful 120 Hz Sub-Stepped Desktop Port of Mobile's `SUPERNOVA` Easter Egg (`SupernovaEasterEgg.kt` + `SupernovaArt.kt`):
 *  - Act 1 (reversible 4.6s hold):
 *    - Elastic pointer pull (`dragWeight = 0.12f`) on the singularity focal center!
 *    - Hollowing bottom `再生バー` & `FloatingTabBar` shells shrinking (`collapse = ramp(0.40f, 0.64f, charge)`)
 *      toward `(focusX, focusY)` while EVERY still-docked real vector `Ic.*` button, circular artwork, and individual
 *      character glyph sits in its exact slot until `charge >= seed.detachCharge` rips it loose into orbit!
 *    - Velocity-proportional 5-sample motion-exposure ghost trails (`motion.exposure`) behind fast-orbiting items!
 *    - Authentic Soniva logo (`COOKIE_PATH` + inner `PLAY_PATH` triangle cutout, `210°` quadratic spin + tremor)
 *      converging into the singularity core, plus full `ColorMatrix` silhouette (`INK`) inversion at whiteout!
 *  - Act 2 (singularity born): concentric shockwaves, 92-star parallax sky steered by cursor X, 512-unit lensed
 *    accretion disk + `soniva_supernova.png` wordmark + `WINE`/`PEACH` animated arrival close button + `220ms`
 *    core long-press gate!
 *  - Act 3 (2.35s core hold): 8-ray flower supernova burst -> 3-layer chromatic CRT phosphor fold (`PINK`, `CORAL`,
 *    `WHITE`) -> 190ms pitch-black Home switch -> `3×5` offset-seam (`±0.17f` row stagger) `HomeReturnFlight`
 *    surface fragments + foreground flying jacket/pill return flights!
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
    onSwitchToHome: () -> Unit,
    onFinished: () -> Unit,
) {
    if (!active) return

    val cs = MaterialTheme.colorScheme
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
        var pointerPos by remember {
            mutableStateOf(
                if (!stageGeo.aboutLogoRect.isEmpty) stageGeo.aboutLogoRect.center else Offset(winW * 0.5f, winH * 0.5f),
            )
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
                "settings" to PathParser().parsePathString(Ic.SETTINGS).toPath(),
            )
        }

        // Build flying bodies (exact docked controls/glyphs + real cached jackets + Home glyphs)
        val bodiesAndItems = remember(winW.roundToInt(), winH.roundToInt()) {
            val bodies = ArrayList<DesktopSupernovaBody>()

            val pb = stageGeo.playBarRect
            val pa = stageGeo.playBarArtRect
            if (!pb.isEmpty) {
                val curBmp = DesktopArtCache.getCached(playerUi.current?.thumb, 180)?.bitmap
                    ?: DesktopArtCache.getCached(playerUi.current?.thumb, 640)?.bitmap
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
                val btnY = pb.center.y
                val rightX = pb.right - 24f
                bodies.add(
                    DesktopSupernovaBody.IconControl(
                        iconPath = parsedIcons[if (playerUi.isPlaying) "pause" else "play"]!!,
                        bg = cs.primary,
                        fg = cs.onPrimary,
                        hasCircleBg = true,
                        w = 36f,
                        h = 36f,
                        exactX = rightX - 32f,
                        exactY = btnY,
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
                        exactX = rightX - 66f,
                        exactY = btnY,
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
                        exactX = rightX,
                        exactY = btnY,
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
                                exactY = btnY - 5f,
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
            val urls = buildList {
                playerUi.current?.thumb?.takeIf { it.isNotBlank() }?.let(::add)
                History.list().take(14).forEach { sg -> sg.thumb?.takeIf { it.isNotBlank() }?.let(::add) }
            }.distinct()
            var jacketCount = 0
            for (u in urls) {
                if (jacketCount >= 10) break
                val bmp = DesktopArtCache.getCached(u, 280)?.bitmap
                    ?: DesktopArtCache.getCached(u, 300)?.bitmap
                    ?: DesktopArtCache.getCached(u, 180)?.bitmap
                    ?: DesktopArtCache.getCached(u, 128)?.bitmap
                if (bmp != null) {
                    val side = 82f + (jacketCount % 3) * 12f
                    bodies.add(DesktopSupernovaBody.Jacket(bmp, cs.surfaceContainerHigh, false, side, side))
                    jacketCount++
                }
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

        // Exact Mobile `SupernovaEasterEgg.kt:406-435` 3x5 offset-seam paper fragments + foreground return flights!
        val returnSurfaceFragments = remember {
            val cols = 3
            val rows = 5
            buildList {
                var idx = 0
                for (r in 0 until rows) {
                    val seamShift = if (r % 2 == 0) -0.17f / cols else 0.17f / cols
                    for (c in 0 until cols) {
                        val tx = ((c + 0.5f) / cols + seamShift).coerceIn(0.08f, 0.92f)
                        val ty = (r + 0.5f) / rows
                        add(Triple(tx, ty, HomeReturnFlight(tx, ty, idx++, paper = true)))
                    }
                }
            }
        }
        val returnForegroundItems = remember(bodiesAndItems) {
            val jackets = bodiesAndItems.first.filterIsInstance<DesktopSupernovaBody.Jacket>().take(8)
            jackets.mapIndexed { idx, jk ->
                val tx = 0.16f + (idx % 4) * 0.22f
                val ty = 0.24f + (idx / 4) * 0.26f
                jk to HomeReturnFlight(tx, ty, idx + 15, paper = false)
            }
        }

        // Elastic pointer pull focal center (`dragWeight = 0.12f` decaying as `converge` approaches 1)
        fun currentFocalPoint(): Offset {
            val cx = winW * 0.5f
            val cy = winH * 0.5f
            if (motion.born) return Offset(cx, cy)
            val pull = 0.12f * (1f - motion.converge) * motion.logoToCenter
            return Offset(
                x = cx + (pointerPos.x - cx) * pull,
                y = cy + (pointerPos.y - cy) * pull,
            )
        }

        // 120 Hz fixed-timestep physics loop — zero animation drift across any monitor Hz!
        LaunchedEffect(winW, winH) {
            var lastNs = System.nanoTime()
            while (true) {
                var done = false
                withFrameNanos { nowNs ->
                    val rawDt = ((nowNs - lastNs) / 1_000_000_000f).coerceIn(0f, 0.05f)
                    lastNs = nowNs
                    val steps = ceil(rawDt * 120f).toInt().coerceAtLeast(1)
                    val subDt = rawDt / steps
                    val focal = currentFocalPoint()
                    val (_, items) = bodiesAndItems

                    repeat(steps) {
                        motion.advance(subDt)
                        if (!motion.born) {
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
                                    it.shake(motion, 2.4f * motion.tremble)
                                }
                            }
                            if (!motion.returning) {
                                for (i in 0 until items.size) {
                                    val a = items[i]
                                    if (!a.detached || a.state.absorbed) continue
                                    for (j in i + 1 until items.size) {
                                        val b = items[j]
                                        if (!b.detached || b.state.absorbed) continue
                                        SupernovaMath.collide(a.state, b.state, gap = 6f, dt = subDt)
                                    }
                                }
                            }
                        }
                    }

                    val tr = motion.tremor
                    if (!motion.born && tr > 0.005f) {
                        val t = motion.elapsed
                        onTremorOffset(Offset(sin(t * 67f) * 3.8f * tr, cos(t * 59f) * 3.2f * tr))
                    } else {
                        onTremorOffset(Offset.Zero)
                    }

                    // Hide real bottom dock as soon as Act 1 starts lifting (we draw the hollowing shells + docked items here!)
                    val hideDock = (motion.charge >= SupernovaMath.FIRST_LIFT * 0.6f && !motion.finished) &&
                        !(motion.exploding && motion.homeProgress >= HomeReturnFlight.BARS_RETURN)
                    onHideDockChanged(hideDock)

                    if (motion.empty && !switchedToHome) {
                        switchedToHome = true
                        onSwitchToHome()
                    }

                    if (motion.finished || (motion.exploding && motion.novaAge >= SupernovaMotion.HOME_END)) {
                        done = true
                    }
                    frameTick = nowNs
                }
                if (done) {
                    onTremorOffset(Offset.Zero)
                    onHideDockChanged(false)
                    onFinished()
                    break
                }
            }
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .onPointerEvent(PointerEventType.Move) { ev ->
                    val pos = ev.changes.firstOrNull()?.position ?: return@onPointerEvent
                    pointerPos = pos
                    motion.steer(pos.x / winW)
                }
                .pointerInput(winW, winH) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        pointerPos = down.position
                        var coreGateJob: Job? = null
                        if (motion.born && !motion.exploding) {
                            val dist = hypot(down.position.x - winW * 0.5f, down.position.y - winH * 0.5f)
                            val hitR = min(winW, winH) * 0.25f
                            if (dist <= hitR) {
                                // Mobile 220ms hold gate before core compression begins!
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
                    // ================= ACT 1: SINGULARITY IMPLOSION =================
                    val dimA = (motion.dim * 0.90f).coerceIn(0f, 1f)
                    if (dimA > 0.005f) {
                        drawRect(Color(DesktopSupernovaArtGeometry.SPACE).copy(alpha = dimA))
                    }
                    val whiteA = motion.whiteout.coerceIn(0f, 1f)
                    if (whiteA > 0.005f) {
                        drawRect(Color.White.copy(alpha = whiteA))
                    }

                    val sil = motion.silhouette
                    val inkCol = Color(DesktopSupernovaArtGeometry.INK)

                    // 1) Hollowing Bottom Dock Shells (`SupernovaEasterEgg.kt:650-735`):
                    //    Collapse & fly into focal center over charge 0.40..0.64 as their buttons/glyphs rip free!
                    if (motion.charge >= SupernovaMath.FIRST_LIFT * 0.6f && motion.charge < 0.66f) {
                        val shellCollapse = ramp(0.40f, 0.64f, motion.charge)
                        val shellAlpha = (1f - shellCollapse) * (1f - sil * 0.5f)
                        if (shellAlpha > 0.01f) {
                            fun drawCollapsingPill(r: Rect, baseFill: Color) {
                                if (r.isEmpty) return
                                val cx = r.center.x + (focal.x - r.center.x) * shellCollapse
                                val cy = r.center.y + (focal.y - r.center.y) * shellCollapse
                                val sc = (1f - 0.86f * shellCollapse).coerceAtLeast(0.04f)
                                val rw = r.width * sc
                                val rh = r.height * sc
                                val fill = lerp(baseFill, inkCol, sil).copy(alpha = shellAlpha)
                                drawRoundRect(
                                    color = fill,
                                    topLeft = Offset(cx - rw * 0.5f, cy - rh * 0.5f),
                                    size = Size(rw, rh),
                                    cornerRadius = CornerRadius(rh * 0.5f, rh * 0.5f),
                                )
                            }
                            drawCollapsingPill(stageGeo.tabBarRect, cs.surfaceContainerHigh)
                            drawCollapsingPill(stageGeo.playBarRect, lerp(cs.surfaceContainerHigh, cs.primaryContainer, 0.28f))
                        }
                    }

                    // 2) Emerging Singularity Core at Focal Center
                    artGeo.drawCore(this, focal.x, focal.y, side, motion.charge)

                    // 3) Flying About Hero Soniva Logo (`COOKIE_PATH` + inner `PLAY_PATH` triangle cutout + 210° quadratic spin + tremor!)
                    val startLogoCenter = if (!stageGeo.aboutLogoRect.isEmpty) {
                        stageGeo.aboutLogoRect.center
                    } else Offset(w * 0.5f, h * 0.28f)
                    val toC = motion.logoToCenter
                    val conv = motion.converge
                    val trLogo = motion.tremor * 4.2f
                    val lx = startLogoCenter.x + (focal.x - startLogoCenter.x) * toC + sin(motion.elapsed * 83f) * trLogo
                    val ly = startLogoCenter.y + (focal.y - startLogoCenter.y) * toC + cos(motion.elapsed * 71f) * trLogo
                    val logoScale = (1f + 0.16f * toC) * (1f - 0.82f * conv)
                    val logoAlpha = (1f - ramp(0.74f, 0.90f, motion.charge)).coerceIn(0f, 1f)
                    if (logoAlpha > 0.01f && logoScale > 0.02f) {
                        val rad = 43.dp.toPx() * logoScale
                        val circleCol = lerp(cs.primaryContainer, inkCol, sil)
                        val cookieCol = lerp(SonivaBrandIcon.FG, inkCol, sil)
                        val playCol = lerp(SonivaBrandIcon.BG, Color.White, sil)
                        val spinDeg = 210f * motion.charge * motion.charge
                        drawCircle(circleCol.copy(alpha = logoAlpha), radius = rad, center = Offset(lx, ly))
                        withTransform({
                            translate(lx, ly)
                            rotate(spinDeg, Offset.Zero)
                            val s = rad / 36f
                            scale(s, s, Offset.Zero)
                            translate(-54f, -54f)
                        }) {
                            drawPath(artGeo.brandCookiePath, color = cookieCol.copy(alpha = logoAlpha))
                            drawPath(artGeo.brandPlayPath, color = playCol.copy(alpha = logoAlpha))
                        }
                    }

                    // 4) Still-Docked Items (sitting in their exact slots!) + Orbiting Items with Motion-Exposure Trails!
                    val (bodies, items) = bodiesAndItems
                    val exposure = motion.exposure

                    // ColorFilter turning bitmap jackets into crisp INK silhouettes during whiteout (`sil -> 1f`)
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

                    fun drawSingleBody(
                        body: DesktopSupernovaBody,
                        px: Float,
                        py: Float,
                        rotDeg: Float,
                        sc: Float,
                        alpha: Float,
                    ) {
                        if (alpha <= 0.008f || sc <= 0.015f) return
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

                    for (item in items) {
                        val body = bodies.getOrNull(item.seed.id) ?: continue
                        if (!item.detached) {
                            // Still-docked item: draw right in its exact resting slot with subtle pre-detach tremble!
                            if (body.fromDocked && body.exactX != null && body.exactY != null && motion.charge >= SupernovaMath.FIRST_LIFT * 0.6f) {
                                val preTremble = motion.tremble * 1.8f
                                val jx = sin(motion.elapsed * 91f + item.seed.id) * preTremble
                                val jy = cos(motion.elapsed * 77f + item.seed.id) * preTremble
                                drawSingleBody(body, body.exactX + jx, body.exactY + jy, 0f, 1f, 1f)
                            }
                            continue
                        }
                        if (item.state.absorbed || item.state.alpha <= 0.01f) continue

                        val st = item.state
                        val sc = (st.scale * body.scaleBoost).coerceAtLeast(0.02f)
                        val a = st.alpha.coerceIn(0f, 1f)
                        val curX = st.x + item.jitterX
                        val curY = st.y + item.jitterY

                        // Motion-exposure ghost trails behind fast-moving bodies (`SupernovaEasterEgg.kt:940-1015`)
                        if (exposure > 0.06f) {
                            val speed = hypot(st.vx, st.vy)
                            if (speed > 140f) {
                                val trailSpan = (exposure * 0.030f).coerceAtMost(0.028f)
                                for (g in 4 downTo 1) {
                                    val lag = trailSpan * (g / 4f)
                                    val gx = curX - st.vx * lag
                                    val gy = curY - st.vy * lag
                                    val gRot = st.rotationDeg - st.spin * lag
                                    val ga = a * exposure * (0.24f * (5 - g) / 4f)
                                    drawSingleBody(body, gx, gy, gRot, sc * (1f - 0.03f * g), ga)
                                }
                            }
                        }

                        drawSingleBody(body, curX, curY, st.rotationDeg, sc, a)
                    }
                } else {
                    // ================= ACT 2 & ACT 3: BLACK HOLE -> SUPERNOVA -> CRT -> BIG BANG =================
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
                        // Act 3 Big Bang + Offset-Seam 3x5 HomeReturnFlight + Foreground Jacket Flights over live Home!
                        val t = motion.homeProgress
                        val fadeVeil = (1f - SupernovaMotion.ease(0.24f, 0.86f, t)).coerceIn(0f, 1f)
                        if (fadeVeil > 0.004f) {
                            drawRect(Color(DesktopSupernovaArtGeometry.SPACE).copy(alpha = fadeVeil * 0.86f))
                        }

                        // 3x5 Offset-Seam Surface Fragments erupting & settling onto Home
                        val tileW = w / 2.75f
                        val tileH = h / 4.6f
                        for ((_, _, flight) in returnSurfaceFragments) {
                            flight.sample(t)
                            val tileAlpha = ((1f - flight.settled) * 0.88f).coerceIn(0f, 1f)
                            if (tileAlpha > 0.01f && flight.size > 0.01f) {
                                withTransform({
                                    translate(flight.x * w, flight.y * h)
                                    rotate(flight.rotation, Offset.Zero)
                                    scale(flight.size, flight.size, Offset.Zero)
                                }) {
                                    drawRoundRect(
                                        color = cs.surfaceContainerHigh.copy(alpha = tileAlpha),
                                        topLeft = Offset(-tileW * 0.48f, -tileH * 0.48f),
                                        size = Size(tileW * 0.96f, tileH * 0.96f),
                                        cornerRadius = CornerRadius(24f, 24f),
                                    )
                                }
                            }
                        }

                        // Foreground Album Jackets flying out at golden angles onto Home Speed Dial!
                        for ((jk, flight) in returnForegroundItems) {
                            flight.sample(t)
                            val fgAlpha = ((1f - flight.settled) * 0.92f).coerceIn(0f, 1f)
                            if (fgAlpha > 0.01f && flight.size > 0.01f) {
                                withTransform({
                                    translate(flight.x * w, flight.y * h)
                                    rotate(flight.rotation, Offset.Zero)
                                    scale(flight.size, flight.size, Offset.Zero)
                                }) {
                                    val sidePx = 92f
                                    if (jk.bitmap != null) {
                                        drawImage(
                                            image = jk.bitmap,
                                            dstOffset = IntOffset((-sidePx * 0.5f).roundToInt(), (-sidePx * 0.5f).roundToInt()),
                                            dstSize = IntSize(sidePx.roundToInt(), sidePx.roundToInt()),
                                            alpha = fgAlpha,
                                        )
                                    } else {
                                        drawRoundRect(
                                            color = jk.fallbackBg.copy(alpha = fgAlpha),
                                            topLeft = Offset(-sidePx * 0.5f, -sidePx * 0.5f),
                                            size = Size(sidePx, sidePx),
                                            cornerRadius = CornerRadius(16f, 16f),
                                        )
                                    }
                                }
                            }
                        }

                        // Central Big Bang clover -> squircle bloom
                        if (t < 0.78f) {
                            val bloomA = (1f - ramp(0.45f, 0.76f, t)).coerceIn(0f, 1f)
                            artGeo.drawBigBangBloom(this, w, h, t, bloomA)
                        }
                    }
                }
            }

            // Mobile WINE circle / PEACH 'x' animated arrival exit button (`arrival(age - 0.72f)`) in Act 2!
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
                        onFinished()
                    }
                }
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
                        val shake = side * compression * compression * 0.022f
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
