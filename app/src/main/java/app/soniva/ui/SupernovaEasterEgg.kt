package app.soniva.ui

import android.annotation.SuppressLint
import android.annotation.TargetApi
import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.RenderNode
import android.graphics.Shader
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.text.TextPaint
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.Window
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.TextView
import app.soniva.App
import app.soniva.AppTheme
import app.soniva.MainActivity
import app.soniva.R
import app.soniva.player.History
import app.soniva.player.Player
import app.soniva.ui.SupernovaMath.ramp
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

/** Shared Soniva logo vector paths (108x108 icon space) reused by About logo and Supernova Easter Egg. */
internal object SonivaLogoPaths {
    const val SCALLOP_PATH =
        "M54,30 C57.5,30 59,33.5 62,35 C65,36.5 69,35 71,38 C73,41 71,44.5 72,48 C73,51.5 77,53.5 77,57 C77,60.5 73,62 71.5,65 C70,68 71.5,72 68.5,74 C65.5,76 62,73.5 58.5,74 C55,74.5 53,78 49.5,77.5 C46,77 45,72.5 42,70.5 C39,68.5 35,69 33.5,65.5 C32,62 35.5,59.5 35.5,56 C35.5,52.5 31.5,49.5 33,46 C34.5,42.5 38.5,42.5 40.5,39.5 C42.5,36.5 42,32.5 45.5,31 C49,29.5 50.5,30 54,30 Z"
    const val PLAY_PATH =
        "M49,44 L49,66 C49,67.5 50.5,68.3 52,67.5 L66.5,56.6 C67.6,55.8 67.6,54.2 66.5,53.4 L52,42.5 C50.5,41.7 49,42.5 49,44 Z"
}

/** Pure-Android haptic cues mirroring F Launcher's ControlHaptics (API 14–37 safe). */
internal object SupernovaHaptics {
    fun click(v: View) = perform(
        v,
        if (Build.VERSION.SDK_INT >= 23) HapticFeedbackConstants.CONTEXT_CLICK
        else HapticFeedbackConstants.VIRTUAL_KEY,
    )

    fun choose(v: View) = perform(
        v,
        when {
            Build.VERSION.SDK_INT >= 34 -> HapticFeedbackConstants.SEGMENT_TICK
            Build.VERSION.SDK_INT >= 23 -> HapticFeedbackConstants.CONTEXT_CLICK
            else -> HapticFeedbackConstants.CLOCK_TICK
        },
    )

    fun tick(v: View) = perform(
        v,
        if (Build.VERSION.SDK_INT >= 34) HapticFeedbackConstants.SEGMENT_FREQUENT_TICK
        else HapticFeedbackConstants.CLOCK_TICK,
    )

    fun confirm(v: View) = perform(
        v,
        if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.CONFIRM
        else HapticFeedbackConstants.VIRTUAL_KEY,
    )

    fun threshold(v: View) = perform(
        v,
        if (Build.VERSION.SDK_INT >= 34) HapticFeedbackConstants.GESTURE_THRESHOLD_ACTIVATE
        else HapticFeedbackConstants.CLOCK_TICK,
    )

    private fun perform(v: View, constant: Int) {
        try {
            v.performHapticFeedback(constant)
        } catch (_: Throwable) {
        }
    }
}

/** Temporarily hides only currently visible system bars during supernova explosion without shifting live Insets. */
internal class SupernovaSystemBars(private val activity: Activity) {
    private var undo: (() -> Unit)? = null
    private val unfreezeInsets = Runnable {
        Insets.frozen = false
        try {
            if (!activity.isFinishing) Insets.request(activity)
        } catch (_: Throwable) {
        }
    }

    fun hide() {
        if (undo != null || activity.isFinishing) return
        val window = activity.window ?: return
        val decor = window.decorView
        if (Build.VERSION.SDK_INT >= 19 && !decor.isAttachedToWindow) return
        decor.removeCallbacks(unfreezeInsets)
        // Freeze live Insets so hiding/restoring system bars never shifts HomeScreen/NavBar under the Big Bang!
        Insets.frozen = true
        undo = when {
            Build.VERSION.SDK_INT >= 30 -> Api30SupernovaBars.hide(window, decor)
            Build.VERSION.SDK_INT >= 19 -> hideApi19(decor)
            else -> hideApi14(window)
        }
        if (undo == null) Insets.frozen = false
    }

    @Suppress("DEPRECATION")
    private fun hideApi19(decor: View): () -> Unit {
        val mask = View.SYSTEM_UI_FLAG_FULLSCREEN or
            View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
            View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        val saved = decor.systemUiVisibility and mask
        decor.systemUiVisibility = decor.systemUiVisibility or mask
        return {
            decor.systemUiVisibility = (decor.systemUiVisibility and mask.inv()) or saved
        }
    }

    @Suppress("DEPRECATION")
    private fun hideApi14(window: Window): () -> Unit {
        val had = (window.attributes.flags and WindowManager.LayoutParams.FLAG_FULLSCREEN) != 0
        if (!had) window.addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
        return {
            if (!had) window.clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
        }
    }

    fun restore(immediateUnfreeze: Boolean = false) {
        val reset = undo
        undo = null
        if (reset != null) {
            try {
                reset()
            } catch (_: Throwable) {
            }
        }
        val decor = activity.window?.decorView
        if (immediateUnfreeze || decor == null) {
            decor?.removeCallbacks(unfreezeInsets)
            Insets.frozen = false
            try {
                if (!activity.isFinishing) Insets.request(activity)
            } catch (_: Throwable) {
            }
        } else {
            decor.removeCallbacks(unfreezeInsets)
            decor.postDelayed(unfreezeInsets, 560L)
        }
    }
}

@TargetApi(30)
private object Api30SupernovaBars {
    fun hide(window: Window, decor: View): (() -> Unit)? {
        val insets = decor.rootWindowInsets
        var types = 0
        if (insets?.isVisible(WindowInsets.Type.statusBars()) != false) types = types or WindowInsets.Type.statusBars()
        if (insets?.isVisible(WindowInsets.Type.navigationBars()) != false) types = types or WindowInsets.Type.navigationBars()
        if (types == 0) return null
        val controller = window.insetsController ?: return null
        val savedBehavior = controller.systemBarsBehavior
        controller.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(types)
        return {
            controller.systemBarsBehavior = savedBehavior
            controller.show(types)
        }
    }
}

/** Visual payload for each body flying in from off-left OR ripping out of the live Mini-Player / Bottom Tab Bar. */
internal sealed class SupernovaFlyingVisual(
    val widthPx: Float,
    val heightPx: Float,
    val exactX: Float? = null,
    val exactY: Float? = null,
    val fromDocked: Boolean = false,
    val flightScaleBoost: Float = 1f,
) {
    /** Real jacket bitmap placed on Home (or currently playing mini-player artwork). */
    class Jacket(
        val bitmap: Bitmap?,
        val cornerRadiusPx: Float,
        val circle: Boolean,
        val fallbackBg: Int,
        val fallbackFg: Int,
        w: Float,
        h: Float,
        exactX: Float? = null,
        exactY: Float? = null,
        fromDocked: Boolean = false,
        flightScaleBoost: Float = 1f,
    ) : SupernovaFlyingVisual(w, h, exactX, exactY, fromDocked, flightScaleBoost)

    /** Mini-player control / bottom tab icon / mini progress bar in current theme colors. */
    class MiniControl(
        val iconPath: String?,
        val bgColor: Int,
        val fgColor: Int,
        val isProgressPill: Boolean,
        val progressFrac: Float,
        w: Float,
        h: Float,
        exactX: Float? = null,
        exactY: Float? = null,
        fromDocked: Boolean = false,
        flightScaleBoost: Float = 1f,
    ) : SupernovaFlyingVisual(w, h, exactX, exactY, fromDocked, flightScaleBoost)

    /** Single character broken off from live Mini-Player, Bottom Tab Bar, or Home text. */
    class CharGlyph(
        val glyph: String,
        val textColor: Int,
        val textSizePx: Float,
        val bold: Boolean,
        w: Float,
        h: Float,
        exactX: Float? = null,
        exactY: Float? = null,
        fromDocked: Boolean = false,
        flightScaleBoost: Float = 1f,
    ) : SupernovaFlyingVisual(w, h, exactX, exactY, fromDocked, flightScaleBoost)
}

/** Collects real Home jackets (from left), live Mini-Player contents (exact slots), and live Bottom Tab Bar items (exact slots). */
internal object SupernovaContentCollector {
    private const val MAX_JACKETS = 10
    private const val MAX_HOME_CHARS = 8

    fun collect(
        main: MainActivity,
        miniGeom: app.soniva.screens.PlayerView.MiniEasterEggGeometry?,
        navGeom: NavBar.NavEasterEggGeometry?,
        screenW: Float,
        screenH: Float,
    ): List<SupernovaFlyingVisual> {
        val density = main.resources.displayMetrics.density
        val scaledDensity = main.resources.displayMetrics.scaledDensity
        val s = Theme.scheme
        val sol = AppTheme.isSolid()
        val ev = AppTheme.isEverything()
        val gr = AppTheme.isGraphite()

        // 1) BIG real jackets placed on HomeScreen (flying in from the left edge)
        val jackets = ArrayList<SupernovaFlyingVisual.Jacket>()
        val seenBitmaps = LinkedHashSet<Bitmap>()
        val secondaryAvatars = ArrayList<ArtView>()
        val homeView = main.homeScreenOrNull()?.view

        fun walkArts(v: View) {
            if (jackets.size >= MAX_JACKETS) return
            if (v is ArtView) {
                val bmp = v.currentBitmap
                if (bmp != null && !bmp.isRecycled && bmp !in seenBitmaps) {
                    if (v.circle) {
                        secondaryAvatars.add(v)
                    } else {
                        seenBitmaps.add(bmp)
                        val side = (74f + (jackets.size % 3) * 8f) * density
                        jackets.add(
                            SupernovaFlyingVisual.Jacket(
                                bitmap = bmp,
                                cornerRadiusPx = v.radiusDp.coerceIn(6f, 18f) * density,
                                circle = false,
                                fallbackBg = s.surfaceContainerHigh,
                                fallbackFg = s.primary,
                                w = side,
                                h = side,
                            ),
                        )
                    }
                }
                return
            }
            if (v is ViewGroup) {
                for (i in 0 until v.childCount) {
                    walkArts(v.getChildAt(i))
                    if (jackets.size >= MAX_JACKETS) return
                }
            }
        }
        if (homeView != null) walkArts(homeView)

        for (av in secondaryAvatars) {
            if (jackets.size >= MAX_JACKETS) break
            val bmp = av.currentBitmap ?: continue
            if (!bmp.isRecycled && seenBitmaps.add(bmp)) {
                val side = 74f * density
                jackets.add(
                    SupernovaFlyingVisual.Jacket(
                        bitmap = bmp,
                        cornerRadiusPx = side * 0.5f,
                        circle = true,
                        fallbackBg = s.surfaceContainerHigh,
                        fallbackFg = s.primary,
                        w = side,
                        h = side,
                    ),
                )
            }
        }

        if (jackets.size < 5) {
            val urls = ArrayList<String>()
            Player.current?.thumb?.let { if (it.isNotEmpty()) urls.add(it) }
            for (song in History.list().take(12)) {
                song.thumb?.takeIf { it.isNotEmpty() }?.let { urls.add(it) }
            }
            for (u in urls) {
                if (jackets.size >= MAX_JACKETS) break
                val bmp = ImageLoader.anyCached(u) ?: continue
                if (!bmp.isRecycled && seenBitmaps.add(bmp)) {
                    val side = (74f + (jackets.size % 3) * 8f) * density
                    jackets.add(
                        SupernovaFlyingVisual.Jacket(
                            bitmap = bmp,
                            cornerRadiusPx = 14f * density,
                            circle = false,
                            fallbackBg = s.surfaceContainerHigh,
                            fallbackFg = s.primary,
                            w = side,
                            h = side,
                        ),
                    )
                }
            }
        }

        while (jackets.size < 4) {
            val side = (76f + (jackets.size % 2) * 10f) * density
            jackets.add(
                SupernovaFlyingVisual.Jacket(
                    bitmap = null,
                    cornerRadiusPx = 14f * density,
                    circle = false,
                    fallbackBg = if (jackets.size % 2 == 0) s.primaryContainer else s.secondaryContainer,
                    fallbackFg = if (jackets.size % 2 == 0) s.onPrimaryContainer else s.onSecondaryContainer,
                    w = side,
                    h = side,
                ),
            )
        }

        val measurePaint = TextPaint(Paint.ANTI_ALIAS_FLAG)
        val dockedItems = ArrayList<SupernovaFlyingVisual>()

        // 2) Live Mini-Player contents — vacuum EVERYTHING right out of the live mini-player pill!
        if (miniGeom != null) {
            // 2a) Mini-player jacket
            dockedItems.add(
                SupernovaFlyingVisual.Jacket(
                    bitmap = miniGeom.artBitmap,
                    cornerRadiusPx = if (miniGeom.artCircle) miniGeom.artRect.width() * 0.5f else 9f * density,
                    circle = miniGeom.artCircle,
                    fallbackBg = s.primaryContainer,
                    fallbackFg = s.onPrimaryContainer,
                    w = miniGeom.artRect.width(),
                    h = miniGeom.artRect.height(),
                    exactX = miniGeom.artRect.centerX(),
                    exactY = miniGeom.artRect.centerY(),
                    fromDocked = true,
                    flightScaleBoost = 1.38f,
                ),
            )
            // 2b) Mini-player transport controls (Prev, Play/Pause, Next — seek bar stays on shell!)
            val playBg = if (sol) 0 else if (ev) s.inverseSurface else s.primary
            val playFg = if (sol) s.onSurface else if (ev) s.inverseOnSurface else s.onPrimary
            dockedItems.add(
                SupernovaFlyingVisual.MiniControl(
                    iconPath = Ic.PREV,
                    bgColor = 0,
                    fgColor = s.onSurface,
                    isProgressPill = false,
                    progressFrac = 0f,
                    w = miniGeom.prevRect.width(),
                    h = miniGeom.prevRect.height(),
                    exactX = miniGeom.prevRect.centerX(),
                    exactY = miniGeom.prevRect.centerY(),
                    fromDocked = true,
                    flightScaleBoost = 1.45f,
                ),
            )
            dockedItems.add(
                SupernovaFlyingVisual.MiniControl(
                    iconPath = if (miniGeom.isPlaying) Ic.PAUSE else Ic.PLAY,
                    bgColor = playBg,
                    fgColor = playFg,
                    isProgressPill = false,
                    progressFrac = 0f,
                    w = miniGeom.playRect.width(),
                    h = miniGeom.playRect.height(),
                    exactX = miniGeom.playRect.centerX(),
                    exactY = miniGeom.playRect.centerY(),
                    fromDocked = true,
                    flightScaleBoost = 1.40f,
                ),
            )
            dockedItems.add(
                SupernovaFlyingVisual.MiniControl(
                    iconPath = Ic.NEXT,
                    bgColor = 0,
                    fgColor = s.onSurface,
                    isProgressPill = false,
                    progressFrac = 0f,
                    w = miniGeom.nextRect.width(),
                    h = miniGeom.nextRect.height(),
                    exactX = miniGeom.nextRect.centerX(),
                    exactY = miniGeom.nextRect.centerY(),
                    fromDocked = true,
                    flightScaleBoost = 1.45f,
                ),
            )
            // 2c) Mini-player title & artist text — ONE CHARACTER AT A TIME right from their live positions!
            fun addMiniLineChars(text: String, topY: Float, sp: Float, color: Int, bold: Boolean, limit: Int) {
                if (text.isBlank()) return
                val px = sp * scaledDensity
                measurePaint.typeface = Fonts.weight(if (bold) 600 else 400)
                measurePaint.textSize = px
                val fm = measurePaint.fontMetrics
                val lineH = (fm.descent - fm.ascent).coerceAtLeast(12f * density)
                val cy = topY + lineH * 0.5f
                var curX = miniGeom.titleLeft
                var added = 0
                for (ch in text) {
                    val g = ch.toString()
                    val cw = measurePaint.measureText(g)
                    if (curX + cw > miniGeom.titleRight || added >= limit) break
                    if (!ch.isWhitespace() && !ch.isISOControl()) {
                        dockedItems.add(
                            SupernovaFlyingVisual.CharGlyph(
                                glyph = g,
                                textColor = color,
                                textSizePx = px,
                                bold = bold,
                                w = max(cw, 8f * density),
                                h = lineH,
                                exactX = curX + cw * 0.5f,
                                exactY = cy,
                                fromDocked = true,
                                flightScaleBoost = 1.95f,
                            ),
                        )
                        added++
                    }
                    curX += cw
                }
            }
            addMiniLineChars(miniGeom.titleText, miniGeom.titleTop, 13.5f, s.onSurface, bold = true, limit = 10)
            addMiniLineChars(miniGeom.artistText, miniGeom.artistTop, 11.5f, s.onSurfaceVariant, bold = false, limit = 6)
        } else {
            // No song loaded: still launch Prev / Play / Next / Progress from the bottom mini-player zone!
            val baseY = (screenH - main.navBarHeight() - 36f * density).coerceAtLeast(screenH * 0.65f)
            val cx = screenW * 0.5f
            val skipBg = if (sol || ev || gr) s.surfaceContainerHigh else s.secondaryContainer
            val skipFg = if (sol || ev || gr) s.onSurface else s.onSecondaryContainer
            val playBg = if (ev) s.inverseSurface else s.primary
            val playFg = if (ev) s.inverseOnSurface else s.onPrimary
            dockedItems.add(SupernovaFlyingVisual.MiniControl(Ic.PREV, skipBg, skipFg, false, 0f, 48f * density, 48f * density, exactX = cx - 64f * density, exactY = baseY, fromDocked = false))
            dockedItems.add(SupernovaFlyingVisual.MiniControl(Ic.PLAY, playBg, playFg, false, 0f, 56f * density, 56f * density, exactX = cx, exactY = baseY, fromDocked = false))
            dockedItems.add(SupernovaFlyingVisual.MiniControl(Ic.NEXT, skipBg, skipFg, false, 0f, 48f * density, 48f * density, exactX = cx + 64f * density, exactY = baseY, fromDocked = false))
        }

        // 3) Live Bottom Tab Bar items (Home, Search, Library icons + individual label chars!)
        if (navGeom != null) {
            for (tab in navGeom.tabs) {
                dockedItems.add(
                    SupernovaFlyingVisual.MiniControl(
                        iconPath = tab.iconPath,
                        bgColor = 0,
                        fgColor = tab.iconColor,
                        isProgressPill = false,
                        progressFrac = 0f,
                        w = tab.iconRect.width(),
                        h = tab.iconRect.height(),
                        exactX = tab.iconRect.centerX(),
                        exactY = tab.iconRect.centerY(),
                        fromDocked = true,
                        flightScaleBoost = 1.75f,
                    ),
                )
                if (tab.labelVisible && tab.label.isNotBlank()) {
                    measurePaint.typeface = Fonts.weight(600)
                    measurePaint.textSize = tab.labelTextSizePx
                    val totalW = measurePaint.measureText(tab.label)
                    val fm = measurePaint.fontMetrics
                    val lineH = (fm.descent - fm.ascent).coerceAtLeast(11f * density)
                    var curX = tab.labelCenterX - totalW * 0.5f
                    for (ch in tab.label) {
                        val g = ch.toString()
                        val cw = measurePaint.measureText(g)
                        if (!ch.isWhitespace() && !ch.isISOControl()) {
                            dockedItems.add(
                                SupernovaFlyingVisual.CharGlyph(
                                    glyph = g,
                                    textColor = tab.labelColor,
                                    textSizePx = tab.labelTextSizePx,
                                    bold = true,
                                    w = max(cw, 8f * density),
                                    h = lineH,
                                    exactX = curX + cw * 0.5f,
                                    exactY = tab.labelCenterY,
                                    fromDocked = true,
                                    flightScaleBoost = 1.95f,
                                ),
                            )
                        }
                        curX += cw
                    }
                }
            }
        }

        // 4) Real Home texts broken down into ONE CHARACTER EACH (flying in from the left edge alongside jackets)
        val homeChars = ArrayList<SupernovaFlyingVisual.CharGlyph>()
        val homeCharLimit = if (miniGeom != null) MAX_HOME_CHARS else 14
        val rawStrings = ArrayList<String>()
        fun walkTexts(v: View) {
            if (rawStrings.size >= 10) return
            if (v.visibility != View.VISIBLE) return
            if (v is TextView) {
                val txt = v.text?.toString()?.trim().orEmpty()
                if (txt.length >= 2 && txt != "ホーム") rawStrings.add(txt)
                return
            }
            if (v is ViewGroup) {
                for (i in 0 until v.childCount) {
                    walkTexts(v.getChildAt(i))
                    if (rawStrings.size >= 10) return
                }
            }
        }
        if (homeView != null) walkTexts(homeView)
        if (rawStrings.isEmpty()) {
            rawStrings.add("Soniva")
            rawStrings.add("スピードダイヤル")
        }
        measurePaint.typeface = Fonts.weight(700)
        val textColors = intArrayOf(
            Color.WHITE,
            SupernovaArt.PEACH,
            ColorMath.blend(Color.WHITE, s.primary, 0.35f),
            Color.WHITE,
        )
        for (str in rawStrings) {
            if (homeChars.size >= homeCharLimit) break
            var takenFromStr = 0
            for (ch in str) {
                if (homeChars.size >= homeCharLimit || takenFromStr >= 4) break
                if (ch.isWhitespace() || ch.isISOControl()) continue
                val glyph = ch.toString()
                val textSz = (30f + (homeChars.size % 3) * 5f) * density
                measurePaint.textSize = textSz
                val gw = measurePaint.measureText(glyph).coerceAtLeast(22f * density) + 8f * density
                val fm = measurePaint.fontMetrics
                val gh = (fm.descent - fm.ascent).coerceAtLeast(28f * density)
                homeChars.add(
                    SupernovaFlyingVisual.CharGlyph(
                        glyph = glyph,
                        textColor = textColors[homeChars.size % textColors.size],
                        textSizePx = textSz,
                        bold = true,
                        w = gw,
                        h = gh,
                    ),
                )
                takenFromStr++
            }
        }

        val out = ArrayList<SupernovaFlyingVisual>(jackets.size + dockedItems.size + homeChars.size)
        out.addAll(dockedItems)
        var ji = 0; var hi = 0
        while (ji < jackets.size || hi < homeChars.size) {
            if (ji < jackets.size) out.add(jackets[ji++])
            if (hi < homeChars.size) out.add(homeChars[hi++])
        }
        return out
    }
}

/**
 * Reassembles the real live Soniva Home screen after the Supernova Big Bang using F Launcher's
 * exact offset-seam staggered surface fragments + golden-angle item return flights.
 */
internal class SupernovaHomeReturn private constructor(
    private val baseSnapshot: Bitmap?,
    private val fullSnapshot: Bitmap?,
    private val snapW: Float,
    private val snapH: Float,
    private val surfaceColor: Int,
    itemSpecs: List<Pair<RectF, Float>>,
) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val clip = Path()
    private val srcRect = Rect()
    private val dstRect = RectF()
    private val fullDst = RectF(0f, 0f, snapW, snapH)

    private inner class Fragment(
        val bounds: RectF,
        index: Int,
        val isItem: Boolean,
        val itemCornerPx: Float = 0f,
    ) {
        val flight = HomeReturnFlight(
            bounds.centerX() / snapW,
            bounds.centerY() / snapH,
            index,
            paper = !isItem,
        )

        fun draw(canvas: Canvas, time: Float) {
            flight.sample(time)
            if (flight.size < 0.001f) return
            val bmp = if (isItem) fullSnapshot else baseSnapshot
            val saved = canvas.save()
            canvas.translate(snapW * flight.x, snapH * flight.y)
            canvas.rotate(flight.rotation)
            canvas.scale(flight.size, flight.size)
            canvas.translate(-bounds.centerX(), -bounds.centerY())
            val radius = if (isItem) {
                itemCornerPx
            } else {
                min(bounds.width(), bounds.height()) * 0.42f * (1f - flight.settled)
            }
            if (radius >= 1f) {
                clip.rewind()
                clip.addRoundRect(bounds, radius, radius, Path.Direction.CW)
                canvas.clipPath(clip)
            } else {
                canvas.clipRect(bounds)
            }
            if (bmp != null && !bmp.isRecycled) {
                srcRect.set(
                    bounds.left.roundToInt().coerceIn(0, bmp.width),
                    bounds.top.roundToInt().coerceIn(0, bmp.height),
                    bounds.right.roundToInt().coerceIn(0, bmp.width),
                    bounds.bottom.roundToInt().coerceIn(0, bmp.height),
                )
                dstRect.set(bounds)
                if (srcRect.width() > 0 && srcRect.height() > 0) {
                    canvas.drawBitmap(bmp, srcRect, dstRect, paint)
                }
            } else {
                paint.color = surfaceColor
                canvas.drawRect(bounds, paint)
            }
            canvas.restoreToCount(saved)
        }
    }

    private val pieces = buildList {
        val rows = if (snapH > snapW) 5 else 3
        val cols = if (snapH > snapW) 3 else 5
        for (row in 0 until rows) {
            val shift = if (row % 2 == 0) 0.17f else -0.17f
            fun edge(index: Int) = if (index == 0) 0f else if (index == cols) snapW else snapW * (index + shift) / cols
            for (col in 0 until cols) {
                val bounds = RectF(edge(col), snapH * row / rows, edge(col + 1), snapH * (row + 1) / rows)
                add(Fragment(bounds, row * cols + col, isItem = false))
            }
        }
    }

    private val items = itemSpecs.mapIndexed { index, (bounds, cornerPx) ->
        Fragment(bounds, index, isItem = true, itemCornerPx = cornerPx)
    }

    fun draw(canvas: Canvas, w: Float, h: Float, time: Float) {
        val saved = canvas.save()
        canvas.scale(w / snapW, h / snapH)
        if (time < HomeReturnFlight.PAPER_JOINED) {
            pieces.forEach { it.draw(canvas, time) }
        } else {
            val base = baseSnapshot
            if (base != null && !base.isRecycled) {
                paint.alpha = 255
                canvas.drawBitmap(base, null, fullDst, paint)
            } else {
                paint.color = surfaceColor
                canvas.drawRect(fullDst, paint)
            }
        }
        items.forEach { it.draw(canvas, time) }
        canvas.restoreToCount(saved)
    }

    fun drawFinalFrame(canvas: Canvas, w: Float, h: Float) {
        val full = fullSnapshot
        if (full != null && !full.isRecycled) {
            paint.alpha = 255
            dstRect.set(0f, 0f, w, h)
            canvas.drawBitmap(full, null, dstRect, paint)
        } else {
            canvas.drawColor(surfaceColor)
        }
    }

    fun release() {
        baseSnapshot?.let { if (!it.isRecycled) it.recycle() }
        fullSnapshot?.let { if (!it.isRecycled) it.recycle() }
    }

    companion object {
        private const val MAX_ITEMS = 28

        /** Captures the live Home screen (clean base + foreground flying items) behind the black CRT beat. */
        fun capture(main: MainActivity): SupernovaHomeReturn {
            val root = main.root
            val rw = root.width.coerceAtLeast(1)
            val rh = root.height.coerceAtLeast(1)
            if (root.isLayoutRequested) {
                root.measure(
                    View.MeasureSpec.makeMeasureSpec(rw, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(rh, View.MeasureSpec.EXACTLY),
                )
                root.layout(0, 0, rw, rh)
            }
            val maxSide = if (Build.VERSION.SDK_INT <= 26) 720f else 1600f
            val scale = min(1f, maxSide / max(rw, rh).toFloat())
            val sw = (rw * scale).roundToInt().coerceAtLeast(1)
            val sh = (rh * scale).roundToInt().coerceAtLeast(1)
            val surfaceColor = Theme.scheme.surface
            val density = main.resources.displayMetrics.density

            // Collect visible foreground views (Home jackets, chips, mini player, bottom nav bar)
            val itemViews = ArrayList<Pair<View, Float>>() // view -> cornerRadiusPx in snapshot space
            val itemRects = ArrayList<RectF>()
            val rootLoc = IntArray(2)
            val childLoc = IntArray(2)
            root.getLocationInWindow(rootLoc)

            fun addCandidate(v: View, cornerPx: Float): Boolean {
                if (itemViews.size >= MAX_ITEMS) return false
                if (v.visibility != View.VISIBLE || v.alpha < 0.05f || v.width <= 0 || v.height <= 0) return false
                v.getLocationInWindow(childLoc)
                val l = (childLoc[0] - rootLoc[0]) * scale
                val t = (childLoc[1] - rootLoc[1]) * scale
                val r = l + v.width * scale
                val b = t + v.height * scale
                if (r <= 0f || b <= 0f || l >= sw || t >= sh) return false
                val cl = l.coerceIn(0f, sw.toFloat())
                val ct = t.coerceIn(0f, sh.toFloat())
                val cr = r.coerceIn(0f, sw.toFloat())
                val cb = b.coerceIn(0f, sh.toFloat())
                if (cr - cl < 4f || cb - ct < 4f) return false
                // Skip if heavily overlapping an already collected foreground item
                val rect = RectF(cl, ct, cr, cb)
                for (existing in itemRects) {
                    val ox = min(existing.right, rect.right) - max(existing.left, rect.left)
                    val oy = min(existing.bottom, rect.bottom) - max(existing.top, rect.top)
                    if (ox > 0f && oy > 0f && ox * oy > 0.45f * rect.width() * rect.height()) return false
                }
                itemViews.add(v to cornerPx * scale)
                itemRects.add(rect)
                return true
            }

            // 1) Bottom nav bar & Mini-player pill (if visible)
            val navView = main.navGlassView()
            if (navView.visibility == View.VISIBLE && navView.height > 0) {
                addCandidate(navView, 24f * density)
            }
            if (main.player.visibility == View.VISIBLE && Player.current != null) {
                val miniRect = main.player.miniShellSnapshotRect()
                if (miniRect != null && miniRect.width() > 0f && miniRect.height() > 0f) {
                    val scaled = RectF(
                        (miniRect.left * scale).coerceIn(0f, sw.toFloat()),
                        (miniRect.top * scale).coerceIn(0f, sh.toFloat()),
                        (miniRect.right * scale).coerceIn(0f, sw.toFloat()),
                        (miniRect.bottom * scale).coerceIn(0f, sh.toFloat()),
                    )
                    if (scaled.width() > 4f && scaled.height() > 4f) {
                        itemViews.add(main.player to (scaled.height() * 0.5f))
                        itemRects.add(scaled)
                    }
                }
            }

            // 2) Visible ArtViews & Chips inside HomeScreen
            val homeView = main.homeScreenOrNull()?.view
            fun walkForeground(v: View) {
                if (itemViews.size >= MAX_ITEMS) return
                if (v.visibility != View.VISIBLE || v.alpha < 0.05f) return
                when (v) {
                    is ArtView -> {
                        val rad = if (v.circle) min(v.width, v.height) * 0.5f else v.radiusDp * density
                        addCandidate(v, rad)
                        return
                    }
                    is Chip -> {
                        addCandidate(v, Shape.M * density)
                        return
                    }
                }
                if (v is ViewGroup) {
                    for (i in 0 until v.childCount) {
                        walkForeground(v.getChildAt(i))
                        if (itemViews.size >= MAX_ITEMS) return
                    }
                }
            }
            if (homeView != null) walkForeground(homeView)

            // Capture fullSnapshot (complete live Home) and baseSnapshot (same Home without the flying items)
            var fullBmp: Bitmap? = null
            var baseBmp: Bitmap? = null
            try {
                fullBmp = Bitmap.createBitmap(sw, sh, Bitmap.Config.ARGB_8888)
                Canvas(fullBmp).apply {
                    scale(scale, scale)
                    root.draw(this)
                }
                val savedAlphas = FloatArray(itemViews.size) { i -> itemViews[i].first.alpha }
                try {
                    for (i in itemViews.indices) itemViews[i].first.alpha = 0f
                    baseBmp = Bitmap.createBitmap(sw, sh, Bitmap.Config.ARGB_8888)
                    Canvas(baseBmp).apply {
                        scale(scale, scale)
                        root.draw(this)
                    }
                } finally {
                    for (i in itemViews.indices) itemViews[i].first.alpha = savedAlphas[i]
                }
            } catch (_: OutOfMemoryError) {
                baseBmp?.recycle(); baseBmp = null
                fullBmp?.recycle(); fullBmp = null
            } catch (_: Throwable) {
                // Keep whatever captured safely
            }

            val specs = itemRects.mapIndexed { i, r -> r to itemViews[i].second }
            return SupernovaHomeReturn(baseBmp, fullBmp, sw.toFloat(), sh.toFloat(), surfaceColor, specs)
        }
    }
}

/**
 * Full-window SUPERNOVA Easter Egg overlay ported faithfully from F Launcher's BlackHoleStageOverlay.
 *
 * Act 1 (Reversible Hold): Soniva logo trembles & glides from the About hero card to the center
 * while real Home jackets, mini-player controls, and per-character texts fly in from the left,
 * collide, swirl with motion blur, silhouette in whiteout, and vanish into the singularity.
 *
 * Act 2 (Born Event Horizon): Material 3 Expressive SUPERNOVA / 100,000,000 accretion disk with
 * parallax starfield tilt, close button, Back support, and long-press on the core.
 *
 * Act 3 (Supernova -> CRT Collapse -> Big Bang -> Home Restore): Full supernova burst, white
 * sheet folding into pill & dot with phosphor trails, silent switch to Home, Big Bang burst,
 * and golden-angle restoration of Soniva's live Home screen.
 */
@SuppressLint("ViewConstructor")
class SupernovaStageOverlay private constructor(
    private val main: MainActivity,
    private val startRect: RectF,
    private val miniGeom: app.soniva.screens.PlayerView.MiniEasterEggGeometry?,
    private val navGeom: NavBar.NavEasterEggGeometry?,
    private var miniShellBmp: Bitmap?,
    private val sourceLogo: View,
    private val onLogoVisibility: (Boolean) -> Unit,
    private val onDismissed: () -> Unit,
) : View(main), Runnable {

    private val density = resources.displayMetrics.density
    private val touchSlop = ViewConfiguration.get(main).scaledTouchSlop
    private val animated = isMotionEnabled(main)
    private val motion = SupernovaMotion()
    private val systemBars = SupernovaSystemBars(main)
    private val art = SupernovaArt()
    private var homeReturn: SupernovaHomeReturn? = null

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        typeface = Fonts.weight(700)
        textAlign = Paint.Align.CENTER
    }
    private val silhouettePaint = Paint()
    private val silhouetteMatrix = ColorMatrix()
    private var lastSilhouette = -1f
    private val tmpRect = RectF()
    private val tmpPath = Path()
    private val tmpMatrix = Matrix()

    // Exact Soniva logo vector paths (matches SonivaAppIconView on "Soniva について")
    private val scallopSrc = PathParser.parse(SonivaLogoPaths.SCALLOP_PATH)
    private val playSrc = PathParser.parse(SonivaLogoPaths.PLAY_PATH)
    private val drawScallop = Path()
    private val drawPlay = Path()
    private val logoCircleBg = Theme.scheme.primaryContainer
    private val logoFlowerColor = Theme.scheme.primary
    private val logoPlayColor = Theme.scheme.onPrimary
    private val startSize = min(startRect.width(), startRect.height()).coerceAtLeast(48f * density)

    private val closeButton = RectF()
    private val bodies = ArrayList<Body>()
    private var lastFrameMs = 0L
    private var lastPulse = 0f
    private var closing = false
    private var closeTime = 0f
    private var targetX = startRect.centerX()
    private var targetY = startRect.centerY()
    private var startTouchX = startRect.centerX()
    private var startTouchY = startRect.centerY()
    private var fingerX = targetX
    private var fingerY = targetY
    private var focusX = startRect.centerX()
    private var focusY = startRect.centerY()
    private var closePressed = false
    private var coreTouch = false
    private var downX = 0f
    private var downY = 0f
    private var dismissed = false
    var transferringHome = false
        private set
    private var homePrepared = false
    private var transferPosted = false

    private val transfer = Runnable {
        if (!dismissed && isAttachedToWindow) {
            transferringHome = true
            dismiss()
        } else {
            dismiss()
        }
    }

    private val coreHold = Runnable {
        if (coreTouch && !closing && !dismissed && isAttachedToWindow && hasWindowFocus()) {
            motion.pressCore()
            lastPulse = motion.elapsed
            SupernovaHaptics.threshold(this)
            if (!animated) {
                removeCallbacks(this)
                lastFrameMs = SystemClock.uptimeMillis()
                postOnAnimation(this)
            }
        }
    }

    private class Body(
        val visual: SupernovaFlyingVisual,
        val item: SupernovaMotion.Item,
        val iconDrawable: IconDrawable? = null,
        val jacketShader: BitmapShader? = null,
    ) {
        var trail: OrbitTrail? = null
    }

    /** Hardware-cached RenderNode exposure trail on API 29+ (exact port of F Launcher's Trail). */
    @TargetApi(29)
    private class OrbitTrail(halfW: Float, halfH: Float, drawCentered: (Canvas) -> Unit) {
        private val node = RenderNode("Supernova exposure")
        private val scale = min(1f, 384f / max(halfW * 2f, halfH * 2f).coerceAtLeast(1f))
        private val w = (halfW * 2f * scale).roundToInt() + 12
        private val h = (halfH * 2f * scale).roundToInt() + 12

        init {
            node.setPosition(0, 0, w, h)
            node.setUseCompositingLayer(true, null)
            val recording = node.beginRecording()
            try {
                recording.translate(w * 0.5f, h * 0.5f)
                recording.scale(scale, scale)
                drawCentered(recording)
            } finally {
                node.endRecording()
            }
        }

        fun draw(canvas: Canvas, opacity: Float) {
            node.setAlpha(opacity)
            canvas.scale(1f / scale, 1f / scale)
            canvas.translate(-w * 0.5f, -h * 0.5f)
            canvas.drawRenderNode(node)
        }
    }

    init {
        isClickable = true
        isFocusable = true
        contentDescription = "SUPERNOVA"
        // Decode arched MotorBlock SUPERNOVA / 100,000,000 lettering asynchronously during Act 1 hold.
        val res = resources
        App.io.execute {
            val options = BitmapFactory.Options().apply {
                if (min(res.displayMetrics.widthPixels, res.displayMetrics.heightPixels) <= 600) inSampleSize = 2
            }
            val bitmap = try {
                BitmapFactory.decodeResource(res, R.drawable.soniva_supernova, options)
            } catch (_: Throwable) {
                null
            }
            App.main.post {
                if (!dismissed) {
                    art.lettering = bitmap
                    invalidate()
                } else {
                    bitmap?.recycle()
                }
            }
        }
    }

    private fun startHold(x: Float, y: Float) {
        startTouchX = x
        startTouchY = y
        targetX = x
        targetY = y
        fingerX = x
        fingerY = y
        focusX = startRect.centerX()
        focusY = startRect.centerY()
        onLogoVisibility(true)
        if (miniGeom != null) main.player.hiddenForSupernova = true
        // Keep navGlass visible underneath the SPACE dim veil so the tab bar fades out with the background,
        // hiding only its icons/labels so the overlay can rip them cleanly out of their exact slots.
        if (navGeom != null) {
            main.navBarView().hideContentForSupernova = true
            main.navBarView().invalidate()
        }
        SupernovaHaptics.threshold(this)
        lastFrameMs = SystemClock.uptimeMillis()
        postOnAnimation(this)
    }

    private fun restoreDockedChrome() {
        main.player.hiddenForSupernova = false
        main.navBarView().hideContentForSupernova = false
        main.navBarView().invalidate()
    }

    fun updatePointer(x: Float, y: Float) {
        if (motion.returning || closing || motion.exploding) return
        if (motion.born) {
            if (width > 0 && height > 0 && animated) motion.steer(x / width, y / height)
            return
        }
        targetX = x.coerceIn(0f, max(width.toFloat(), startRect.right))
        targetY = y.coerceIn(0f, max(height.toFloat(), startRect.bottom))
    }

    fun releaseHold() {
        removeCallbacks(coreHold)
        coreTouch = false
        motion.release()
        if (!animated && !motion.born) dismiss()
    }

    fun requestClose(): Boolean {
        if (homePrepared) return true
        releaseHold()
        if (motion.born && !closing) {
            systemBars.restore()
            if (!animated) {
                dismiss()
            } else {
                closing = true
            }
        }
        return true
    }

    fun onHostPause() {
        systemBars.restore(immediateUnfreeze = true)
        if (!transferringHome) dismiss()
    }

    private fun releaseShellBitmaps() {
        miniShellBmp?.let { if (!it.isRecycled) it.recycle() }
        miniShellBmp = null
    }

    fun dismiss() {
        if (dismissed) return
        dismissed = true
        removeCallbacks(transfer)
        removeCallbacks(coreHold)
        removeCallbacks(this)
        systemBars.restore(immediateUnfreeze = !transferringHome)
        restoreDockedChrome()
        onLogoVisibility(false)
        if (main.supernovaOverlay === this) {
            main.supernovaOverlay = null
            main.updateBack()
        }
        releaseShellBitmaps()
        homeReturn?.release()
        homeReturn = null
        art.lettering?.let { if (!it.isRecycled) it.recycle() }
        art.lettering = null
        (parent as? ViewGroup)?.removeView(this)
        onDismissed()
    }

    override fun onDetachedFromWindow() {
        systemBars.restore(immediateUnfreeze = !transferringHome)
        restoreDockedChrome()
        removeCallbacks(transfer)
        removeCallbacks(coreHold)
        removeCallbacks(this)
        onLogoVisibility(false)
        if (main.supernovaOverlay === this) {
            main.supernovaOverlay = null
            main.updateBack()
        }
        releaseShellBitmaps()
        homeReturn?.release()
        homeReturn = null
        art.lettering?.let { if (!it.isRecycled) it.recycle() }
        art.lettering = null
        super.onDetachedFromWindow()
    }

    override fun performClick(): Boolean {
        super.performClick()
        return requestClose()
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (dismissed || closing || motion.returning) return true
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (motion.exploding) return true
                closePressed = motion.born && closeButton.contains(event.x, event.y)
                downX = event.x
                downY = event.y
                coreTouch = !closePressed && motion.born && (motion.age >= 0.42f || !animated) &&
                    hypot(downX - width * 0.5f, downY - height * 0.5f) < min(width, height) * 0.25f
                if (coreTouch) {
                    postDelayed(coreHold, ViewConfiguration.getLongPressTimeout().toLong())
                } else if (!closePressed) {
                    updatePointer(event.x, event.y)
                }
            }
            MotionEvent.ACTION_MOVE -> if (!closePressed && event.pointerCount == 1) {
                val tolerance = if (motion.pressingCore) min(width, height) * 0.1f else touchSlop * 1.5f
                if (coreTouch && hypot(event.x - downX, event.y - downY) > tolerance) {
                    releaseHold()
                }
                if (!coreTouch) updatePointer(event.x, event.y)
            }
            MotionEvent.ACTION_UP -> {
                if (closePressed && closeButton.contains(event.x, event.y)) performClick() else releaseHold()
                closePressed = false
            }
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> {
                closePressed = false
                releaseHold()
            }
        }
        return true
    }

    private fun ensureBodies() {
        if (bodies.isNotEmpty() || width <= 0 || height <= 0) return
        val visuals = SupernovaContentCollector.collect(main, miniGeom, navGeom, width.toFloat(), height.toFloat())
        val seeds = SupernovaMath.buildOrbitSeedsFromSpecs(
            specs = visuals.map {
                SupernovaMath.SpawnSpec(
                    widthPx = it.widthPx,
                    heightPx = it.heightPx,
                    exactX = it.exactX,
                    exactY = it.exactY,
                    fromMiniPlayer = it.fromDocked,
                )
            },
            screenW = width.toFloat(),
            screenH = height.toFloat(),
            seed = Random.nextLong(),
        )
        for (seed in seeds) {
            val visual = visuals[seed.id]
            val iconDrawable = when (visual) {
                is SupernovaFlyingVisual.MiniControl -> visual.iconPath?.let { IconDrawable(it, visual.fgColor) }
                is SupernovaFlyingVisual.Jacket -> if (visual.bitmap == null) IconDrawable(Ic.NOTE, visual.fallbackFg) else null
                else -> null
            }
            val shader = (visual as? SupernovaFlyingVisual.Jacket)?.bitmap?.takeIf { !it.isRecycled }?.let { bmp ->
                BitmapShader(bmp, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
            }
            bodies.add(Body(visual, SupernovaMotion.Item(seed), iconDrawable, shader))
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w > 0 && h > 0 && !motion.born) ensureBodies()
    }

    override fun run() {
        if (!isAttachedToWindow || dismissed) return
        val now = SystemClock.uptimeMillis()
        val delta = ((now - lastFrameMs) / 1000f).coerceIn(0f, 0.08f)
        lastFrameMs = now
        if (width > 0 && height > 0) {
            if (closing) {
                closeTime += delta
                alpha = 1f - ramp(0.04f, 0.28f, closeTime)
                if (alpha <= 0f) return dismiss()
            }
            val wasBorn = motion.born
            val previousCharge = motion.charge
            val previousNova = motion.novaAge
            val steps = ceil(delta * 120f).toInt().coerceAtLeast(1)
            repeat(steps) { advance(delta / steps) }
            if (motion.finished) return dismiss()
            if (animated && !closing && motion.exploding) {
                if (previousNova < 0f) systemBars.hide()
                if (motion.homeProgress >= HomeReturnFlight.BARS_RETURN) systemBars.restore()
            }
            if (motion.born && !wasBorn) {
                contentDescription = "閉じる"
                restoreDockedChrome()
                releaseShellBitmaps()
                bodies.clear()
            }
            if (!closing && !motion.returning && hasWindowFocus()) {
                pulse(previousCharge, previousNova)
            }
            invalidate()
            if (!closing && motion.exploding && (!animated || motion.novaAge >= SupernovaMotion.NOVA_END)) {
                // Behind the opaque black frame, switch silently to Home and capture its live fragments.
                if (!homePrepared) {
                    homePrepared = true
                    transferringHome = true
                    main.prepareSupernovaHomeTransfer()
                    if (animated) homeReturn = SupernovaHomeReturn.capture(main)
                }
                if (!animated || motion.novaAge >= SupernovaMotion.HOME_END) {
                    if (!transferPosted) {
                        transferPosted = true
                        postOnAnimation(transfer)
                    }
                    return
                }
            }
        }
        if (animated || !motion.born || motion.pressingCore || motion.compression > 0f) {
            postOnAnimation(this)
        }
    }

    /** Exact F Launcher timed haptic progression across Act 1, Act 2, and Act 3. */
    private fun pulse(previousCharge: Float, previousNova: Float) {
        val nova = motion.novaAge
        val c = motion.charge
        val pressure = motion.compression
        val elapsed = motion.elapsed - lastPulse
        when {
            previousCharge < 1f && motion.born -> SupernovaHaptics.confirm(this)
            !animated -> {
                if (previousNova < 0f && motion.exploding) SupernovaHaptics.confirm(this)
            }
            motion.exploding -> when {
                previousNova < 0f -> SupernovaHaptics.threshold(this)
                previousNova < SupernovaMotion.IGNITION && nova >= SupernovaMotion.IGNITION ->
                    try { performHapticFeedback(HapticFeedbackConstants.LONG_PRESS) } catch (_: Throwable) {}
                previousNova < 0.39f && nova >= 0.39f -> SupernovaHaptics.confirm(this)
                previousNova < SupernovaMotion.COLLAPSE && nova >= SupernovaMotion.COLLAPSE ->
                    SupernovaHaptics.choose(this)
                previousNova < SupernovaMotion.NOVA_END && motion.empty -> SupernovaHaptics.click(this)
                previousNova < SupernovaMotion.BANG && nova >= SupernovaMotion.BANG ->
                    SupernovaHaptics.confirm(this)
                else -> return
            }
            motion.pressingCore && elapsed >= 0.24f - 0.19f * pressure ->
                if (pressure > 0.62f) SupernovaHaptics.click(this) else SupernovaHaptics.choose(this)
            motion.born -> return
            previousCharge < SupernovaMath.FIRST_LIFT && c >= SupernovaMath.FIRST_LIFT ->
                SupernovaHaptics.threshold(this)
            previousCharge < 0.735f && c >= 0.735f -> SupernovaHaptics.click(this)
            elapsed > 0.32f - 0.24f * c && c < 0.97f -> SupernovaHaptics.tick(this)
            else -> return
        }
        lastPulse = motion.elapsed
    }

    private fun advance(dt: Float) {
        motion.advance(dt)
        if (motion.born || !animated) return
        val w = width.toFloat()
        val h = height.toFloat()
        val follow = 1f - exp(-dt * 21f)
        fingerX += (targetX - fingerX) * follow
        fingerY += (targetY - fingerY) * follow

        // Logo migrates smoothly to screen center with only subtle elastic pull toward finger drag
        // (never chasing the finger 1:1 across the screen), then locks dead-center on convergence.
        val screenCX = w * 0.5f
        val screenCY = h * 0.5f
        val moveT = motion.logoToCenter
        val dragWeight = 0.12f * ramp(0.02f, 0.20f, motion.charge) * (1f - motion.converge)
        val maxPull = 28f * density
        val dragDX = ((fingerX - startTouchX) * dragWeight).coerceIn(-maxPull, maxPull)
        val dragDY = ((fingerY - startTouchY) * dragWeight).coerceIn(-maxPull, maxPull)
        val baseX = startRect.centerX() + (screenCX - startRect.centerX()) * moveT
        val baseY = startRect.centerY() + (screenCY - startRect.centerY()) * moveT
        focusX = (baseX + dragDX).coerceIn(w * 0.12f, w * 0.88f)
        focusY = (baseY + dragDY).coerceIn(h * 0.12f, h * 0.88f)

        ensureBodies()
        val jitter = motion.tremble * density * 3.2f
        val inset = jitter + 4f * density
        val left = inset
        val top = inset
        val right = max(left + 1f, w - inset)
        val bottom = max(top + 1f, h - inset)
        // Exact F Launcher pre-contact spring repulsion + full edge-to-edge unpadded contact (0.96f)
        // so enlarged jackets, mini-player controls, tab items, and letters crisply repel & bounce.
        val gap = density * 4.5f * (1f - ramp(0.88f, 0.99f, motion.charge))

        for (i in bodies.indices) {
            val body = bodies[i]
            val item = body.item
            val spawnX = item.seed.spawnNormX * w
            val spawnY = item.seed.spawnNormY * h
            item.step(motion, spawnX, spawnY, focusX, focusY, dt, density)
            if (!item.detached || item.state.absorbed) continue
            item.shake(motion, jitter)
            val boost = flightBoostOf(body)
            item.state.setFootprint(item.seed.widthPx * boost, item.seed.heightPx * boost)
            item.markEnteredIfInside(left)
            if (!motion.returning) {
                item.state.confine(left, top, right, bottom, clampLeft = item.entered)
                for (j in 0 until i) {
                    val other = bodies[j].item
                    if (other.detached && !other.state.absorbed) {
                        SupernovaMath.collide(item.state, other.state, gap, dt, contactScale = 0.96f)
                    }
                }
            }
        }
        if (!motion.returning) {
            for (i in bodies.indices) {
                val item = bodies[i].item
                if (item.detached && !item.state.absorbed) {
                    item.state.confine(left, top, right, bottom, clampLeft = item.entered)
                }
            }
        }
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val dim = if (motion.born) 1f else if (animated) motion.dim else motion.charge
        if (motion.born || !animated || motion.whiteout < 1f) {
            canvas.drawColor((SupernovaArt.SPACE and 0x00FFFFFF) or ((dim * 255f).roundToInt().coerceIn(0, 255) shl 24))
        }
        if (motion.born) {
            val progress = if (!animated && motion.exploding) 1f else motion.homeProgress
            if (progress >= 1f && homePrepared) {
                homeReturn?.drawFinalFrame(canvas, w, h)
                if (!transferPosted) {
                    transferPosted = true
                    postOnAnimation(transfer)
                }
                return
            }
            val age = if (animated) motion.age else 2f
            val saved = canvas.save()
            if (closing) {
                val scale = 1f - 0.14f * SupernovaMotion.ease(0f, 0.28f, closeTime)
                canvas.scale(scale, scale, w * 0.5f, h * 0.5f)
            }
            if (animated) {
                art.draw(
                    canvas,
                    w,
                    h,
                    age,
                    motion.tilt,
                    motion.compression,
                    motion.travel,
                    motion.novaAge,
                    tiltY = motion.tiltY,
                    animated = true,
                )
            } else {
                art.draw(canvas, w, h, age, 0f, animated = false)
            }
            canvas.restoreToCount(saved)
            if (progress > 0f) homeReturn?.draw(canvas, w, h, progress)
            drawCloseButton(canvas, w, age)
            return
        }

        // Act 1: Hollowing Mini-Player & Bottom Tab shells + still-docked contents + Centering Soniva logo + emerging core
        if (!animated || motion.whiteout < 1f) {
            ensureBodies()
            drawDockedShellsAndContents(canvas, w, h)
            drawCenteredSonivaLogo(canvas)
            if (animated) art.drawCore(canvas, focusX, focusY, min(w, h), motion.charge)
        }
        if (!animated) return

        // Whiteout flash + black silhouette layer over orbiting left-entry jackets, mini controls & 1-char texts
        if (motion.whiteout > 0f) {
            canvas.drawColor(Color.argb((motion.whiteout * 255f).roundToInt().coerceIn(0, 255), 255, 255, 255))
        }
        val saved = canvas.save()
        if (motion.silhouette > 0f) beginSilhouetteLayer(canvas, w, h, motion.silhouette)
        drawItems(canvas)
        canvas.restoreToCount(saved)
    }

    /** Draws the Soniva brand logo trembling, gliding to center, and merging smoothly into the singularity core. */
    private fun drawCenteredSonivaLogo(canvas: Canvas) {
        val c = motion.charge
        val absorb = if (animated) ramp(0.56f, 0.80f, c) else 0f
        if (absorb >= 1f) return
        val shake = if (animated) motion.tremor * density else 0f
        val phase = motion.elapsed * 55f
        val jx = shake * (0.72f * sin(phase) + 0.28f * sin(phase * 1.63f))
        val jy = shake * (0.59f * cos(phase * 1.23f) + 0.14f * sin(phase * 1.82f))
        val swell = 1f + 0.16f * motion.logoToCenter
        val scale = swell * (1f - absorb * 0.72f)
        val spin = if (animated) 210f * ramp(0.28f, 0.82f, c) * ramp(0.28f, 0.82f, c) else 0f
        val alphaF = (1f - absorb).coerceIn(0f, 1f)
        val size = startSize * scale

        val saved = canvas.save()
        canvas.translate(focusX + jx, focusY + jy)
        canvas.rotate(spin)

        // Pure circular backdrop (matches SonivaAppIconView circleBg = true)
        paint.shader = null
        paint.style = Paint.Style.FILL
        paint.color = logoCircleBg
        paint.alpha = (255f * alphaF).roundToInt()
        canvas.drawCircle(0f, 0f, size * 0.5f, paint)

        // Transform 108x108 icon paths around center (54.5, 53.75), span 48
        val pathScale = size * 0.72f / 48f
        tmpMatrix.reset()
        tmpMatrix.postTranslate(-54.5f, -53.75f)
        tmpMatrix.postScale(pathScale, pathScale)
        scallopSrc.transform(tmpMatrix, drawScallop)
        playSrc.transform(tmpMatrix, drawPlay)

        paint.color = logoFlowerColor
        paint.alpha = (255f * alphaF).roundToInt()
        canvas.drawPath(drawScallop, paint)

        paint.color = logoPlayColor
        paint.alpha = (255f * alphaF).roundToInt()
        canvas.drawPath(drawPlay, paint)
        paint.alpha = 255
        canvas.restoreToCount(saved)
    }

    @Suppress("DEPRECATION")
    private fun beginSilhouetteLayer(canvas: Canvas, w: Float, h: Float, amount: Float) {
        if (lastSilhouette != amount) {
            val rgb = 1f - amount
            silhouetteMatrix.setScale(rgb, rgb, rgb, 1f + amount * amount * 4f)
            silhouettePaint.colorFilter = ColorMatrixColorFilter(silhouetteMatrix)
            lastSilhouette = amount
        }
        canvas.saveLayer(0f, 0f, w, h, silhouettePaint, Canvas.ALL_SAVE_FLAG)
    }

    private fun drawItems(canvas: Canvas) {
        val exposure = motion.exposure
        val gain = 1f + motion.silhouette * motion.silhouette * 4f
        for (i in bodies.indices) {
            val body = bodies[i]
            val st = body.item.state
            if (!body.item.detached || st.absorbed || st.alpha <= 0f) continue
            if (exposure > 0f) {
                val speed = body.item.edgeSpeed()
                val travel = speed * exposure / density
                if (travel > 0.7f) {
                    val cached = Build.VERSION.SDK_INT >= 29 && canvas.isHardwareAccelerated
                    if (cached && body.trail == null) {
                        body.trail = OrbitTrail(body.visual.widthPx * 0.5f, body.visual.heightPx * 0.5f) { rec ->
                            drawVisualCentered(rec, body, 1f)
                        }
                    }
                    val count = if (cached) 7 else 2
                    val interval = exposure * min(1f, count * 1.9f / travel) / count
                    val opacity = st.alpha * ramp(0.7f, 7f, travel) * 0.88f / (count * gain)
                    for (sample in count downTo 1) {
                        drawPose(canvas, body, interval * sample, opacity)
                    }
                }
            }
            drawPose(canvas, body, 0f, st.alpha)
        }
    }

    private fun flightBoostOf(body: Body): Float {
        val target = body.visual.flightScaleBoost
        if (target <= 1.001f) return 1f
        val seed = body.item.seed
        val p = if (motion.returning) {
            1f - motion.returnFraction(seed.detachCharge)
        } else {
            ramp(seed.detachCharge, seed.detachCharge + 0.06f, motion.charge)
        }
        return 1f + (target - 1f) * p
    }

    /** Draws the live Mini-Player pill & Bottom Tab shell while their insides tear out one by one, then shrinks the hollow shells away. */
    private fun drawDockedShellsAndContents(canvas: Canvas, w: Float, h: Float) {
        val shake = if (animated) motion.tremor * density * 0.65f else 0f
        val phase = motion.elapsed * 55f
        val jx = shake * (0.72f * sin(phase) + 0.28f * sin(phase * 1.63f))
        val jy = shake * (0.59f * cos(phase * 1.23f) + 0.14f * sin(phase * 1.82f))
        val shellCollapse = if (animated) ramp(0.40f, 0.64f, motion.charge) else 0f
        val shellAlpha = (1f - shellCollapse).coerceIn(0f, 1f)
        val s = Theme.scheme

        if (shellAlpha > 0.01f) {
            val mBmp = miniShellBmp?.takeIf { !it.isRecycled }
            miniGeom?.let { mg ->
                val cx = mg.shellRect.centerX()
                val cy = mg.shellRect.centerY()
                val sc = 1f - 0.42f * shellCollapse
                val pullX = (focusX - cx) * shellCollapse * 0.36f
                val pullY = (focusY - cy) * shellCollapse * 0.36f
                val saved = canvas.save()
                canvas.translate(cx + jx + pullX, cy + jy + pullY)
                canvas.scale(sc, sc)
                tmpRect.set(-mg.shellRect.width() * 0.5f, -mg.shellRect.height() * 0.5f, mg.shellRect.width() * 0.5f, mg.shellRect.height() * 0.5f)
                paint.shader = null
                if (mBmp != null) {
                    paint.alpha = (255f * shellAlpha).roundToInt().coerceIn(0, 255)
                    canvas.drawBitmap(mBmp, null, tmpRect, paint)
                } else {
                    val pillFill = if (s.dark) ColorMath.blend(s.surfaceContainerHigh, s.primaryContainer, 0.14f)
                    else ColorMath.blend(s.surfaceContainerHigh, Color.WHITE, 0.25f)
                    paint.style = Paint.Style.FILL
                    paint.color = pillFill
                    paint.alpha = (232f * shellAlpha).roundToInt().coerceIn(0, 255)
                    canvas.drawRoundRect(tmpRect, mg.shellRadiusPx, mg.shellRadiusPx, paint)
                }
                paint.alpha = 255
                canvas.restoreToCount(saved)
            }
        }

        // Draw every still-docked Mini-Player & Bottom Tab Bar item right in its exact slot until it rips out!
        for (i in bodies.indices) {
            val body = bodies[i]
            val seed = body.item.seed
            if (!seed.fromMiniPlayer || body.item.detached) continue
            val saved = canvas.save()
            canvas.translate(seed.spawnNormX * w + jx, seed.spawnNormY * h + jy)
            drawVisualCentered(canvas, body, 1f)
            canvas.restoreToCount(saved)
        }
    }

    private fun drawPose(canvas: Canvas, body: Body, lag: Float, opacity: Float) {
        val item = body.item
        val st = item.state
        val boost = flightBoostOf(body)
        val saved = canvas.save()
        canvas.translate(st.x + item.jitterX - st.vx * lag, st.y + item.jitterY - st.vy * lag)
        canvas.rotate(st.rotationDeg - st.spin * lag)
        canvas.scale(st.scale * boost, st.scale * boost)
        val trail = body.trail
        if (lag > 0f && trail != null && Build.VERSION.SDK_INT >= 29 && canvas.isHardwareAccelerated) {
            trail.draw(canvas, opacity)
        } else {
            drawVisualCentered(canvas, body, opacity)
        }
        canvas.restoreToCount(saved)
    }

    private fun drawVisualCentered(canvas: Canvas, body: Body, opacity: Float) {
        val alphaI = (opacity * 255f).roundToInt().coerceIn(0, 255)
        if (alphaI <= 0) return
        when (val v = body.visual) {
            is SupernovaFlyingVisual.Jacket -> {
                val hw = v.widthPx * 0.5f
                val hh = v.heightPx * 0.5f
                tmpRect.set(-hw, -hh, hw, hh)
                val bmp = v.bitmap
                val sh = body.jacketShader
                if (bmp != null && !bmp.isRecycled && sh != null) {
                    val bw = bmp.width.toFloat().coerceAtLeast(1f)
                    val bh = bmp.height.toFloat().coerceAtLeast(1f)
                    val sc = max(v.widthPx / bw, v.heightPx / bh)
                    tmpMatrix.reset()
                    tmpMatrix.setScale(sc, sc)
                    tmpMatrix.postTranslate(-bw * sc * 0.5f, -bh * sc * 0.5f)
                    sh.setLocalMatrix(tmpMatrix)
                    paint.shader = sh
                    paint.style = Paint.Style.FILL
                    paint.alpha = alphaI
                    if (v.circle) {
                        canvas.drawCircle(0f, 0f, min(hw, hh), paint)
                    } else {
                        canvas.drawRoundRect(tmpRect, v.cornerRadiusPx, v.cornerRadiusPx, paint)
                    }
                    paint.shader = null
                } else {
                    paint.shader = null
                    paint.style = Paint.Style.FILL
                    paint.color = v.fallbackBg
                    paint.alpha = alphaI
                    if (v.circle) canvas.drawCircle(0f, 0f, min(hw, hh), paint)
                    else canvas.drawRoundRect(tmpRect, v.cornerRadiusPx, v.cornerRadiusPx, paint)
                    body.iconDrawable?.let { ic ->
                        val isz = (min(v.widthPx, v.heightPx) * 0.44f).roundToInt()
                        ic.setBounds(-isz / 2, -isz / 2, isz / 2, isz / 2)
                        ic.alpha = alphaI
                        ic.draw(canvas)
                    }
                }
                paint.alpha = 255
            }
            is SupernovaFlyingVisual.MiniControl -> {
                val hw = v.widthPx * 0.5f
                val hh = v.heightPx * 0.5f
                tmpRect.set(-hw, -hh, hw, hh)
                paint.shader = null
                paint.style = Paint.Style.FILL
                val rad = min(hw, hh)
                if (v.bgColor != 0) {
                    paint.color = v.bgColor
                    paint.alpha = (((v.bgColor ushr 24) and 0xFF) * opacity).roundToInt().coerceIn(0, 255)
                    canvas.drawRoundRect(tmpRect, rad, rad, paint)
                }
                if (v.isProgressPill) {
                    val pad = if (v.bgColor != 0) 5f * density else 0f
                    val trackH = if (v.bgColor != 0) 4f * density else max(3f * density, v.heightPx * 0.68f)
                    tmpRect.set(-hw + pad, -trackH * 0.5f, hw - pad, trackH * 0.5f)
                    paint.color = v.fgColor
                    paint.alpha = (alphaI * 0.28f).roundToInt()
                    canvas.drawRoundRect(tmpRect, trackH * 0.5f, trackH * 0.5f, paint)
                    val activeR = (-hw + pad) + (v.widthPx - pad * 2f) * v.progressFrac
                    tmpRect.set(-hw + pad, -trackH * 0.5f, activeR, trackH * 0.5f)
                    paint.color = v.fgColor
                    paint.alpha = alphaI
                    canvas.drawRoundRect(tmpRect, trackH * 0.5f, trackH * 0.5f, paint)
                    if (v.bgColor != 0) canvas.drawCircle(activeR, 0f, 4.2f * density, paint)
                } else {
                    body.iconDrawable?.let { ic ->
                        val frac = if (v.bgColor != 0) 0.54f else 0.92f
                        val isz = (min(v.widthPx, v.heightPx) * frac).roundToInt().coerceAtLeast(1)
                        ic.setBounds(-isz / 2, -isz / 2, isz / 2, isz / 2)
                        ic.alpha = alphaI
                        ic.draw(canvas)
                    }
                }
                paint.alpha = 255
            }
            is SupernovaFlyingVisual.CharGlyph -> {
                textPaint.typeface = Fonts.weight(if (v.bold) 700 else 400)
                textPaint.textSize = v.textSizePx
                textPaint.color = v.textColor
                textPaint.alpha = alphaI
                val fm = textPaint.fontMetrics
                val baseline = -(fm.ascent + fm.descent) * 0.5f
                canvas.drawText(v.glyph, 0f, baseline, textPaint)
                textPaint.alpha = 255
            }
        }
    }

    private fun drawCloseButton(canvas: Canvas, w: Float, age: Float) {
        val fade = ramp(0.72f, 1.04f, age) * (1f - ramp(0f, 0.19f, motion.novaAge))
        if (fade <= 0f) return
        val size = 48f * density
        val right = w - 16f * density - Insets.right
        val top = max(Insets.top + 12f * density, min(56f * density, height * 0.10f))
        closeButton.set(right - size, top, right, top + size)
        val x = closeButton.centerX()
        val y = closeButton.centerY()
        val sizeScale = SupernovaMotion.arrival(age - 0.72f)
        paint.shader = null
        paint.style = Paint.Style.FILL
        paint.color = SupernovaArt.WINE
        paint.alpha = (255f * fade).roundToInt()
        canvas.drawCircle(x, y, 20f * density * sizeScale, paint)
        paint.style = Paint.Style.STROKE
        paint.color = SupernovaArt.PEACH
        paint.alpha = (255f * fade).roundToInt()
        paint.strokeWidth = 1.8f * density
        paint.strokeCap = Paint.Cap.ROUND
        val arm = 6f * density * sizeScale
        canvas.drawLine(x - arm, y - arm, x + arm, y + arm, paint)
        canvas.drawLine(x + arm, y - arm, x - arm, y + arm, paint)
        paint.style = Paint.Style.FILL
        paint.alpha = 255
    }

    companion object {
        const val HOLD_START_DELAY_MS = 220L

        private fun isMotionEnabled(ctx: Context): Boolean = try {
            val scale = if (Build.VERSION.SDK_INT >= 17) {
                Settings.Global.getFloat(ctx.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
            } else {
                @Suppress("DEPRECATION")
                Settings.System.getFloat(ctx.contentResolver, Settings.System.ANIMATOR_DURATION_SCALE, 1f)
            }
            scale > 0f
        } catch (_: Throwable) {
            true
        }

        fun launch(
            main: MainActivity,
            sourceLogo: View,
            fingerInLogoX: Float,
            fingerInLogoY: Float,
            onLogoVisibility: (Boolean) -> Unit,
            onDismissed: () -> Unit,
        ): SupernovaStageOverlay? {
            val root = main.findViewById<ViewGroup>(android.R.id.content) ?: return null
            val logoLoc = IntArray(2)
            val rootLoc = IntArray(2)
            sourceLogo.getLocationInWindow(logoLoc)
            root.getLocationInWindow(rootLoc)
            val startRect = RectF(
                (logoLoc[0] - rootLoc[0]).toFloat(),
                (logoLoc[1] - rootLoc[1]).toFloat(),
                (logoLoc[0] - rootLoc[0] + sourceLogo.width).toFloat(),
                (logoLoc[1] - rootLoc[1] + sourceLogo.height).toFloat(),
            )
            val fingerX = startRect.left + fingerInLogoX
            val fingerY = startRect.top + fingerInLogoY
            val miniGeom = main.player.miniEasterEggGeometry(rootLoc)
            val navGeom = main.navBarView().navEasterEggGeometry(rootLoc)
            val miniShellBmp = if (miniGeom != null) main.player.captureMiniShellBitmap() else null

            val overlay = SupernovaStageOverlay(
                main,
                startRect,
                miniGeom,
                navGeom,
                miniShellBmp,
                sourceLogo,
                onLogoVisibility,
                onDismissed,
            )
            main.supernovaOverlay = overlay
            main.updateBack()
            root.addView(overlay, ViewGroup.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            if (Build.VERSION.SDK_INT >= 21) {
                Api21Z.elevate(overlay, 96f * root.resources.displayMetrics.density)
            } else {
                overlay.bringToFront()
            }
            overlay.startHold(fingerX, fingerY)
            return overlay
        }
    }
}

@TargetApi(21)
private object Api21Z {
    fun elevate(v: View, z: Float) {
        v.translationZ = z
    }
}
