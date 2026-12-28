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
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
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
import app.soniva.player.Player
import app.soniva.ui.HomeReturnFlight
import app.soniva.ui.Ic
import app.soniva.ui.SupernovaMath
import app.soniva.ui.SupernovaMath.ramp
import app.soniva.ui.SupernovaMotion
import app.soniva.ui.SupernovaMotion.Companion.arrival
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

    class ControlBadge(
        val bg: Color,
        val fg: Color,
        val isFilledCircle: Boolean,
        w: Float,
        h: Float,
        exactX: Float,
        exactY: Float,
    ) : DesktopSupernovaBody(w, h, exactX, exactY, fromDocked = true, scaleBoost = 1.42f)

    class Glyph(
        val ch: String,
        val color: Color,
        val sizeSp: Float,
        w: Float,
        h: Float,
        exactX: Float? = null,
        exactY: Float? = null,
        fromDocked: Boolean = false,
    ) : DesktopSupernovaBody(w, h, exactX, exactY, fromDocked, if (fromDocked) 1.85f else 1f)
}

/**
 * 120 Hz sub-stepped Desktop port of Mobile's 3-Act `SUPERNOVA` Easter Egg (`SupernovaEasterEgg.kt` + `SupernovaArt.kt`):
 *  - Zero animation drift (`withFrameNanos` + 120 Hz fixed physics sub-steps driving `:core` [SupernovaMotion],
 *    [SupernovaMath.collide], and [HomeReturnFlight]).
 *  - Act 1 (reversible 4.6s hold): screen tremor, About hero logo flies to center, real album jackets & bottom-dock
 *    items/characters rip loose and spiral/collide into the singularity, inverting into silhouettes at whiteout!
 *  - Act 2 (singularity born): concentric shockwaves, 92-star parallax starfield steered by mouse X, 512-unit lensed
 *    accretion disk + `soniva_supernova.png` wordmark!
 *  - Act 3 (2.35s hold on black hole core): 8-ray flower supernova burst -> CRT chromatic phosphor fold -> 190ms
 *    blackout switching to Home -> Big Bang clover/squircle bloom & golden-angle [HomeReturnFlight] reveal!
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

    // Load 1120x1120 arched SUPERNOVA wordmark from shared drawable-nodpi classpath resource
    val wordmarkBmp = remember {
        try {
            val bytes = Thread.currentThread().contextClassLoader
                ?.getResourceAsStream("soniva_supernova.png")
                ?.use { it.readBytes() }
            if (bytes != null) SkiaImage.makeFromEncoded(bytes).toComposeImageBitmap() else null
        } catch (_: Throwable) { null }
    }

    // Precomputed 512-unit SupernovaArt vector paths (exact coordinates from SupernovaArt.kt!)
    val artGeo = remember { DesktopSupernovaArtGeometry() }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val winW = constraints.maxWidth.toFloat().coerceAtLeast(1f)
        val winH = constraints.maxHeight.toFloat().coerceAtLeast(1f)

        val motion = remember { SupernovaMotion() }
        var frameTick by remember { mutableStateOf(0L) }
        var switchedToHome by remember { mutableStateOf(false) }

        // Forward initial hold release during Act 1 (makes Act 1 100% reversible if released before 4.6s!)
        LaunchedEffect(initialHoldReleased) {
            if (initialHoldReleased && !motion.born) {
                motion.release()
            }
        }

        // Build flying bodies (live bottom-dock items + real cached jackets + Home character glyphs)
        val bodiesAndItems = remember(winW.roundToInt(), winH.roundToInt()) {
            val bodies = ArrayList<DesktopSupernovaBody>()

            // 1) Live PlayBar & TabBar docked items ripping straight out of their measured screen bounds!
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
                            w = pa.width.coerceAtLeast(36f),
                            h = pa.height.coerceAtLeast(36f),
                            exactX = pa.center.x,
                            exactY = pa.center.y,
                            fromDocked = true,
                        ),
                    )
                }
                val btnY = pb.center.y
                val rightX = pb.right - 28f
                bodies.add(DesktopSupernovaBody.ControlBadge(cs.primary, cs.onPrimary, true, 36f, 36f, rightX - 34f, btnY))
                bodies.add(DesktopSupernovaBody.ControlBadge(cs.secondaryContainer, cs.onSecondaryContainer, false, 28f, 28f, rightX - 68f, btnY))
                bodies.add(DesktopSupernovaBody.ControlBadge(cs.secondaryContainer, cs.onSecondaryContainer, false, 28f, 28f, rightX, btnY))

                val titleStr = (playerUi.current?.title ?: "Soniva").take(9)
                var tx = (if (!pa.isEmpty) pa.right else pb.left + 48f) + 14f
                for (ch in titleStr) {
                    if (!ch.isWhitespace()) {
                        bodies.add(DesktopSupernovaBody.Glyph(ch.toString(), cs.onSurface, 14f, 18f, 22f, exactX = tx, exactY = btnY - 6f, fromDocked = true))
                    }
                    tx += 14f
                }
            }

            val tb = stageGeo.tabBarRect
            if (!tb.isEmpty) {
                val step = tb.width / 3f
                listOf("ホ", "検", "ラ").forEachIndexed { i, g ->
                    bodies.add(
                        DesktopSupernovaBody.Glyph(
                            ch = g,
                            color = cs.onSecondaryContainer,
                            sizeSp = 14f,
                            w = 20f,
                            h = 22f,
                            exactX = tb.left + step * (i + 0.5f),
                            exactY = tb.center.y,
                            fromDocked = true,
                        ),
                    )
                }
            }

            // 2) Big real album jackets flying in from off-left!
            val urls = buildList {
                playerUi.current?.thumb?.takeIf { it.isNotBlank() }?.let(::add)
                History.list().take(12).forEach { sg -> sg.thumb?.takeIf { it.isNotBlank() }?.let(::add) }
            }.distinct()
            var jacketCount = 0
            for (u in urls) {
                if (jacketCount >= 9) break
                val bmp = DesktopArtCache.getCached(u, 280)?.bitmap
                    ?: DesktopArtCache.getCached(u, 300)?.bitmap
                    ?: DesktopArtCache.getCached(u, 180)?.bitmap
                    ?: DesktopArtCache.getCached(u, 128)?.bitmap
                if (bmp != null) {
                    val side = 78f + (jacketCount % 3) * 10f
                    bodies.add(DesktopSupernovaBody.Jacket(bmp, cs.surfaceContainerHigh, false, side, side))
                    jacketCount++
                }
            }
            while (jacketCount < 5) {
                val side = 78f + (jacketCount % 2) * 12f
                val fb = if (jacketCount % 2 == 0) cs.primaryContainer else cs.tertiaryContainer
                bodies.add(DesktopSupernovaBody.Jacket(null, fb, false, side, side))
                jacketCount++
            }

            // 3) Home characters flying in from off-left
            val glyphCols = listOf(Color.White, Color(DesktopSupernovaArtGeometry.PEACH), cs.primary)
            "Sonivaスピードダイヤル".take(10).forEachIndexed { idx, ch ->
                bodies.add(
                    DesktopSupernovaBody.Glyph(
                        ch = ch.toString(),
                        color = glyphCols[idx % glyphCols.size],
                        sizeSp = 28f + (idx % 3) * 4f,
                        w = 34f,
                        h = 38f,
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

        // Paper fragment grid for Act 3 Big Bang HomeReturnFlight reveal (4x3 staggered tiles)
        val returnFragments = remember {
            val cols = 4
            val rows = 3
            buildList {
                var idx = 0
                for (r in 0 until rows) {
                    for (c in 0 until cols) {
                        val tx = (c + 0.5f) / cols
                        val ty = (r + 0.5f) / rows
                        add(Triple(tx, ty, HomeReturnFlight(tx, ty, idx++, paper = true)))
                    }
                }
            }
        }

        // 120 Hz fixed-timestep physics loop — guarantees zero animation drift across any monitor Hz!
        LaunchedEffect(winW, winH) {
            var lastNs = System.nanoTime()
            while (true) {
                var done = false
                withFrameNanos { nowNs ->
                    val rawDt = ((nowNs - lastNs) / 1_000_000_000f).coerceIn(0f, 0.05f)
                    lastNs = nowNs
                    val steps = ceil(rawDt * 120f).toInt().coerceAtLeast(1)
                    val subDt = rawDt / steps
                    val focusX = winW * 0.5f
                    val focusY = winH * 0.5f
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
                                    focusX = focusX,
                                    focusY = focusY,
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
                                        SupernovaMath.collide(a.state, b.state, gap = 6f, dt = subDt)
                                    }
                                }
                            }
                        }
                    }

                    // Screen tremor on underlying app container during Act 1
                    val tr = motion.tremor
                    if (!motion.born && tr > 0.005f) {
                        val t = motion.elapsed
                        onTremorOffset(Offset(sin(t * 67f) * 3.5f * tr, cos(t * 59f) * 3.0f * tr))
                    } else {
                        onTremorOffset(Offset.Zero)
                    }

                    // Hide bottom dock once items rip loose until Big Bang HomeReturnFlight settles!
                    val hideDock = (motion.charge >= SupernovaMath.FIRST_LIFT && !motion.finished) &&
                        !(motion.exploding && motion.homeProgress >= HomeReturnFlight.BARS_RETURN)
                    onHideDockChanged(hideDock)

                    // Switch underlying screen to Home during the pitch-black 1.43s..1.62s window!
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
                    motion.steer(pos.x / winW)
                }
                .pointerInput(winW, winH) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        if (motion.born && !motion.exploding) {
                            val dist = hypot(down.position.x - winW * 0.5f, down.position.y - winH * 0.5f)
                            val hitR = min(winW, winH) * 0.24f
                            if (dist <= hitR) {
                                motion.pressCore()
                            }
                        }
                        waitForUpOrCancellation()
                        motion.release()
                    }
                },
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val _t = frameTick
                val w = size.width
                val h = size.height
                val side = min(w, h)

                if (!motion.born) {
                    // ================= ACT 1: SINGULARITY IMPLOSION =================
                    val dimA = (motion.dim * 0.88f).coerceIn(0f, 1f)
                    if (dimA > 0.005f) {
                        drawRect(Color(DesktopSupernovaArtGeometry.SPACE).copy(alpha = dimA))
                    }
                    val whiteA = motion.whiteout.coerceIn(0f, 1f)
                    if (whiteA > 0.005f) {
                        drawRect(Color.White.copy(alpha = whiteA))
                    }

                    // Singularity core emerging at window center
                    artGeo.drawCore(this, w * 0.5f, h * 0.5f, side, motion.charge)

                    // Flying About Hero Logo (glides from About hero card center -> window center, shrinking into core!)
                    val startLogoCenter = if (!stageGeo.aboutLogoRect.isEmpty) {
                        stageGeo.aboutLogoRect.center
                    } else Offset(w * 0.5f, h * 0.28f)
                    val toC = motion.logoToCenter
                    val conv = motion.converge
                    val lx = startLogoCenter.x + (w * 0.5f - startLogoCenter.x) * toC
                    val ly = startLogoCenter.y + (h * 0.5f - startLogoCenter.y) * toC
                    val logoScale = (1f + 0.14f * toC) * (1f - 0.85f * conv)
                    val logoAlpha = (1f - ramp(0.76f, 0.92f, motion.charge)).coerceIn(0f, 1f)
                    if (logoAlpha > 0.01f && logoScale > 0.02f) {
                        val rad = 43.dp.toPx() * logoScale
                        val sil = motion.silhouette
                        val circleCol = androidx.compose.ui.graphics.lerp(cs.primaryContainer, Color(DesktopSupernovaArtGeometry.INK), sil)
                        val cookieCol = androidx.compose.ui.graphics.lerp(cs.primary, Color(DesktopSupernovaArtGeometry.INK), sil)
                        drawCircle(circleCol.copy(alpha = logoAlpha), radius = rad, center = Offset(lx, ly))
                        withTransform({
                            translate(lx, ly)
                            rotate(motion.charge * 420f, Offset.Zero)
                            scale(rad * 0.62f, rad * 0.62f, Offset.Zero)
                        }) {
                            drawPath(artGeo.sealPath, color = cookieCol.copy(alpha = logoAlpha))
                        }
                    }

                    // Orbiting & colliding jackets, dock badges, and character glyphs!
                    val (bodies, items) = bodiesAndItems
                    val sil = motion.silhouette
                    val inkCol = Color(DesktopSupernovaArtGeometry.INK)
                    for (item in items) {
                        if (!item.detached || item.state.absorbed || item.state.alpha <= 0.01f) continue
                        val body = bodies.getOrNull(item.seed.id) ?: continue
                        val st = item.state
                        val sc = (st.scale * body.scaleBoost).coerceAtLeast(0.02f)
                        val a = st.alpha.coerceIn(0f, 1f)

                        withTransform({
                            translate(st.x + item.jitterX, st.y + item.jitterY)
                            rotate(st.rotationDeg, Offset.Zero)
                            scale(sc, sc, Offset.Zero)
                        }) {
                            val hw = body.widthPx * 0.5f
                            val hh = body.heightPx * 0.5f
                            when (body) {
                                is DesktopSupernovaBody.Jacket -> {
                                    val cr = if (body.circle) min(hw, hh) else 14f
                                    if (body.bitmap != null && sil < 0.85f) {
                                        drawImage(
                                            image = body.bitmap,
                                            dstOffset = IntOffset((-hw).roundToInt(), (-hh).roundToInt()),
                                            dstSize = IntSize((hw * 2f).roundToInt().coerceAtLeast(2), (hh * 2f).roundToInt().coerceAtLeast(2)),
                                            alpha = a * (1f - sil),
                                            colorFilter = if (sil > 0.05f) ColorFilter.tint(inkCol.copy(alpha = sil)) else null,
                                        )
                                    } else {
                                        val fill = androidx.compose.ui.graphics.lerp(body.fallbackBg, inkCol, sil)
                                        drawRoundRect(fill.copy(alpha = a), Offset(-hw, -hh), Size(hw * 2f, hh * 2f), CornerRadius(cr, cr))
                                    }
                                    if (sil > 0.15f) {
                                        drawRoundRect(inkCol.copy(alpha = a * sil), Offset(-hw, -hh), Size(hw * 2f, hh * 2f), CornerRadius(cr, cr))
                                    }
                                }
                                is DesktopSupernovaBody.ControlBadge -> {
                                    val fill = androidx.compose.ui.graphics.lerp(body.bg, inkCol, sil)
                                    drawCircle(fill.copy(alpha = a), radius = min(hw, hh), center = Offset.Zero)
                                }
                                is DesktopSupernovaBody.Glyph -> {
                                    val gCol = androidx.compose.ui.graphics.lerp(body.color, inkCol, sil).copy(alpha = a)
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
                        // Act 3 Big Bang + HomeReturnFlight reveal over live Home screen underneath!
                        val t = motion.homeProgress
                        val fadeVeil = (1f - SupernovaMotion.ease(0.28f, 0.88f, t)).coerceIn(0f, 1f)
                        if (fadeVeil > 0.004f) {
                            drawRect(Color(DesktopSupernovaArtGeometry.SPACE).copy(alpha = fadeVeil * 0.82f))
                        }

                        // Golden-angle staggered surface tiles flying out from singularity & settling onto Home!
                        val tileW = w / 4f
                        val tileH = h / 3f
                        for ((_, _, flight) in returnFragments) {
                            flight.sample(t)
                            val tileAlpha = ((1f - flight.settled) * 0.85f).coerceIn(0f, 1f)
                            if (tileAlpha > 0.01f && flight.size > 0.01f) {
                                withTransform({
                                    translate(flight.x * w, flight.y * h)
                                    rotate(flight.rotation, Offset.Zero)
                                    scale(flight.size, flight.size, Offset.Zero)
                                }) {
                                    drawRoundRect(
                                        color = cs.surfaceContainerHigh.copy(alpha = tileAlpha),
                                        topLeft = Offset(-tileW * 0.46f, -tileH * 0.46f),
                                        size = Size(tileW * 0.92f, tileH * 0.92f),
                                        cornerRadius = CornerRadius(24f, 24f),
                                    )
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

            // Subtle exit button in Act 2 before explosion commitment
            if (motion.born && !motion.exploding && motion.age > 0.85f) {
                SonivaIconBtn(
                    iconPath = Ic.CLOSE,
                    size = 38.dp,
                    iconSize = 18.dp,
                    containerColor = Color.White.copy(alpha = 0.12f),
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
