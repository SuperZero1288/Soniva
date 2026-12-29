package app.soniva.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.RemoteViews
import app.soniva.App
import app.soniva.MainActivity
import app.soniva.PlayerTheme
import app.soniva.Prefs
import app.soniva.R
import app.soniva.player.MediaButtonReceiver
import app.soniva.player.PState
import app.soniva.player.Player
import app.soniva.ui.SolidBleed
import app.soniva.ui.ColorMath
import app.soniva.ui.Ic
import app.soniva.ui.IconDrawable
import app.soniva.ui.ImageLoader
import app.soniva.ui.NothingAtmosphere
import app.soniva.ui.NothingDotField
import app.soniva.ui.Scheme
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Colours and proportions of the transport buttons. A colour of 0 means "not drawn". */
data class ControlLook(
    val playFill: Int,
    val playIcon: Int,
    val skipFill: Int,
    val skipIcon: Int,
    val ring: Int,
    /** Glyph size relative to the button diameter. */
    val playGlyph: Float,
    val skipGlyph: Float,
)

/** Pure widget theming rules (JVM unit-tested). */
object JacketWidgetMath {
    private const val WHITE = 0xFFFFFFFF.toInt()

    /** Same look as the Now Playing transport row (PlayerView.PlayButton / skip buttons) for each control theme, over dark artwork. */
    fun controlLook(theme: Int, primary: Int, onPrimary: Int, secondaryContainer: Int, onSecondaryContainer: Int): ControlLook = when (theme) {
        PlayerTheme.SOLID -> ControlLook(0, WHITE, 0, WHITE, 0, 46f / 70f, 26f * 1.14f / 54f)
        PlayerTheme.LEAN -> ControlLook(0, WHITE, 0, WHITE, 0xDEFFFFFF.toInt(), 31f / 70f, 26f / 54f)
        PlayerTheme.EVERYTHING -> ControlLook(Scheme.NOTHING_RED, WHITE, 0xFFEDEDED.toInt(), 0xFF0A0A0A.toInt(), 0, 37.4f / 70f, 26f / 54f)
        else -> ControlLook(primary, onPrimary, secondaryContainer, onSecondaryContainer, 0, 36f / 70f, 26f / 54f)
    }

    /** Supported artwork themes per widget kind (Everything removed from all jacket widgets; Solid also removed from 2x2). */
    fun allowedArtThemes(kind: WidgetKind): List<Int> = when (kind) {
        WidgetKind.JACKET -> listOf(PlayerTheme.MATERIAL, PlayerTheme.LEAN)
        WidgetKind.PLAYER -> listOf(PlayerTheme.MATERIAL, PlayerTheme.SOLID, PlayerTheme.LEAN)
        WidgetKind.CONTROLS, WidgetKind.RECORD -> emptyList()
    }

    /** Resolves an allowed artwork theme for [kind], falling back to Material when inherited/legacy theme is unsupported. */
    fun effectiveArtTheme(kind: WidgetKind, rawArt: Int, appArtTheme: Int): Int {
        val allowed = allowedArtThemes(kind)
        if (allowed.isEmpty()) return PlayerTheme.MATERIAL
        val raw = if (rawArt >= 0) rawArt else appArtTheme
        return if (raw in allowed) raw else PlayerTheme.MATERIAL
    }

    /** Supported background themes for 4x2 Player, 2x1 Controls & 2x2 Record widgets. */
    val BG_THEMES: List<Int> = listOf(PlayerTheme.MATERIAL, PlayerTheme.SOLID, PlayerTheme.EVERYTHING)

    /** Resolves effective background theme for [kind] (Material / Solid / Everything for Player, Controls & Record; Material for 2x2 Jacket). */
    fun effectiveBgTheme(kind: WidgetKind, rawBgTheme: Int, appArtTheme: Int): Int {
        if (kind == WidgetKind.JACKET) return PlayerTheme.MATERIAL
        val raw = if (rawBgTheme >= 0) rawBgTheme else appArtTheme
        return when (raw) {
            PlayerTheme.SOLID -> PlayerTheme.SOLID
            PlayerTheme.EVERYTHING -> PlayerTheme.EVERYTHING
            else -> PlayerTheme.MATERIAL
        }
    }

    /** Number of pre-rotated vinyl disc frames in the launcher ViewFlipper (matches -45deg inAnimation @ 800ms = 6.4s/rev). */
    const val RECORD_SPIN_FRAMES = 8
    const val RECORD_FLIP_MS = 800

    fun recordSpinAngles(): List<Float> = List(RECORD_SPIN_FRAMES) { it * (360f / RECORD_SPIN_FRAMES) }

    /**
     * Safe square pixel size for each spinning vinyl frame so 8 frames + sheen + optional needle + backdrop
     * always remain well under Android's 6 bytes/screen-pixel RemoteViews bitmap limit.
     */
    fun recordSpinPx(screenW: Int, screenH: Int): Int {
        val pixels = screenW.coerceAtLeast(1).toDouble() * screenH.coerceAtLeast(1).toDouble()
        return min(280, sqrt(pixels * 0.09).toInt()).coerceIn(112, 280)
    }

    /** From this height (dp) a widget covers two rows. */
    const val TWO_ROWS = 160

    /**
     * Height (dp) at which a widget lines up with a 2x2 square: as tall as two columns are wide, or half that for one row.
     * shortcut: launchers do not report the span, so the columns are guessed from the usual cell shape; a wrong guess only changes the height.
     */
    fun surfaceHeight(w: Int, h: Int): Int {
        if (w <= 0 || h <= 0) return h
        val rows = if (h < TWO_ROWS) 1 else 2
        val cols = (w / (h / rows.toFloat() * 0.85f)).roundToInt().coerceAtLeast(1)
        return min(h, w * rows / cols)
    }
}

/** What the user chose for one widget. A theme of -1 follows the app's player theme. */
data class WidgetConfig(
    val bg: Boolean = true,
    val chip: Boolean = false,
    val slides: Boolean = false,
    val art: Int = -1,
    val ctrl: Int = -1,
    val bgTheme: Int = -1,
    val needle: Boolean = true,
) {
    fun encode() = listOf(if (bg) 1 else 0, if (chip) 1 else 0, if (slides) 1 else 0, art, ctrl, bgTheme, if (needle) 1 else 0).joinToString(",")

    fun summary(kind: WidgetKind): String = listOfNotNull(
        if (!bg) "背景なし" else if (chip) "チップ" else "カード",
        if (bg && bgTheme >= 0 && kind != WidgetKind.JACKET) "背景: ${PlayerTheme.label(bgTheme)}" else null,
        if (bg && needle && kind == WidgetKind.RECORD) "針あり" else null,
        if (slides && (kind == WidgetKind.JACKET || kind == WidgetKind.PLAYER)) "スクロールあり" else null,
        if (art >= 0 && art in JacketWidgetMath.allowedArtThemes(kind)) "ジャケット: ${PlayerTheme.label(art)}" else null,
        if (ctrl >= 0 && (kind == WidgetKind.PLAYER || kind == WidgetKind.CONTROLS)) "コントロール: ${PlayerTheme.label(ctrl)}" else null,
    ).joinToString(" • ")

    companion object {
        fun decode(s: String?): WidgetConfig? {
            val v = s?.split(',')?.mapNotNull { it.toIntOrNull() } ?: return null
            if (v.size !in 5..7) return null
            val bgt = if (v.size >= 6) v[5].coerceIn(-1, 3) else -1
            val ndl = if (v.size >= 7) v[6] == 1 else true
            return WidgetConfig(v[0] == 1, v[1] == 1, v[2] == 1, v[3].coerceIn(-1, 3), v[4].coerceIn(-1, 3), bgt, ndl)
        }
    }
}

/** [w] x [h] dp is the size of the settings preview, and of a widget whose launcher reports none. */
enum class WidgetKind(val label: String, val size: String, val provider: Class<out AppWidgetProvider>, val w: Int, val h: Int) {
    JACKET("ジャケット", "2x2", JacketWidgetProvider::class.java, 160, 160),
    PLAYER("プレイヤー", "4x2", CardWidgetProvider::class.java, 320, 187),
    CONTROLS("コントロール", "2x1", ControlsWidgetProvider::class.java, 176, 88),
    RECORD("レコード", "2x2", RecordWidgetProvider::class.java, 160, 160),
}

/** Shared Material 3 Expressive picture-disc vinyl & turntable tonearm renderer used by both Home widgets and [app.soniva.ui.WidgetPreviewView]. */
object VinylDiscRenderer {
    /**
     * Draws a clean Material 3 Expressive picture-disc vinyl record centered at ([cx], [cy]) with radius [radius],
     * rotated by [angleDeg]. Uses tonal Material You surfaces, uncluttered geometric grooves, and a punched spindle hole.
     */
    fun drawDisc(
        c: Canvas,
        cx: Float,
        cy: Float,
        radius: Float,
        art: Bitmap?,
        angleDeg: Float,
        accentColor: Int,
        onAccentColor: Int = 0xFF21005D.toInt(),
        containerColor: Int = 0xFF332D41.toInt(),
        punchHole: Boolean = true,
        holeFillColor: Int = 0xFF1C1B1F.toInt(),
    ) {
        if (radius <= 2f) return
        val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }

        c.save()
        c.rotate(angleDeg, cx, cy)

        // 1) Clean Material 3 tonal outer bezel (tinted with Material You secondaryContainer)
        val rimTint = ColorMath.blend(0xFF1D1B20.toInt(), containerColor, 0.52f)
        p.shader = null
        p.color = rimTint
        c.drawCircle(cx, cy, radius, p)

        // 2) Picture-disc printed artwork (vibrant, clean, minimal vignetting) or tonal Material idle disc
        val printR = radius * 0.948f
        val validArt = art?.takeIf { !it.isRecycled && it.width > 0 && it.height > 0 }
        if (validArt != null) {
            val d = printR * 2f
            val sc = max(d / validArt.width, d / validArt.height)
            p.shader = BitmapShader(validArt, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
                setLocalMatrix(Matrix().apply {
                    setScale(sc, sc)
                    postTranslate(cx - validArt.width * sc * 0.5f, cy - validArt.height * sc * 0.5f)
                })
            }
            c.drawCircle(cx, cy, printR, p)
            p.shader = null
        } else {
            val discInner = ColorMath.blend(0xFF2B2930.toInt(), containerColor, 0.42f)
            val discOuter = ColorMath.blend(0xFF1D1B20.toInt(), containerColor, 0.22f)
            p.shader = RadialGradient(
                cx, cy, printR,
                intArrayOf(discInner, discOuter),
                floatArrayOf(0.25f, 1f),
                Shader.TileMode.CLAMP,
            )
            c.drawCircle(cx, cy, printR, p)
            p.shader = null

            // Material You primary center label + crisp onPrimary note glyph
            val labelR = radius * 0.37f
            p.color = accentColor
            c.drawCircle(cx, cy, labelR, p)

            val noteSz = (radius * 0.28f).roundToInt().coerceAtLeast(10)
            val noteY = cy - labelR * 0.43f
            IconDrawable(Ic.NOTE, onAccentColor, noteSz).apply {
                val l = (cx - noteSz * 0.5f).roundToInt()
                val t = (noteY - noteSz * 0.5f).roundToInt()
                setBounds(l, t, l + noteSz, t + noteSz)
            }.draw(c)
        }

        // 3) Minimalist geometric Material concentric grooves (clean & uncluttered)
        val grooveW = max(0.85f, radius * 0.0085f)
        stroke.strokeWidth = grooveW
        val grooveFracs = if (validArt != null) {
            floatArrayOf(0.36f, 0.52f, 0.68f, 0.82f, 0.91f)
        } else {
            floatArrayOf(0.49f, 0.62f, 0.74f, 0.85f, 0.92f)
        }
        for (i in grooveFracs.indices) {
            stroke.color = if (i % 2 == 0) 0x1BFFFFFF else 0x16000000
            c.drawCircle(cx, cy, radius * grooveFracs[i], stroke)
        }

        // Crisp Material tonal outer hairline border
        stroke.color = ColorMath.withAlpha(accentColor, 0.28f)
        stroke.strokeWidth = max(1f, radius * 0.013f)
        c.drawCircle(cx, cy, radius - stroke.strokeWidth * 0.5f, stroke)

        // Material You tonal center hub collar + subtle primary accent ring & rotation index dot
        val collarR = radius * 0.185f
        p.color = ColorMath.withAlpha(containerColor, 0.90f)
        c.drawCircle(cx, cy, collarR, p)
        stroke.color = ColorMath.withAlpha(accentColor, 0.72f)
        stroke.strokeWidth = max(1.1f, radius * 0.014f)
        c.drawCircle(cx, cy, radius * 0.145f, stroke)

        p.color = ColorMath.withAlpha(ColorMath.blend(accentColor, Color.WHITE, 0.35f), 0.88f)
        c.drawCircle(cx, cy - radius * 0.225f, max(1.6f, radius * 0.019f), p)

        c.restore()

        // 4) Clean center spindle hole
        val holeR = radius * 0.092f
        if (punchHole) {
            val clear = Paint(Paint.ANTI_ALIAS_FLAG).apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR) }
            c.drawCircle(cx, cy, holeR, clear)
        } else {
            p.shader = null
            p.color = holeFillColor
            c.drawCircle(cx, cy, holeR, p)
        }
        stroke.color = 0x36000000
        stroke.strokeWidth = max(1f, radius * 0.012f)
        c.drawCircle(cx, cy, holeR + stroke.strokeWidth * 0.4f, stroke)
    }

    /**
     * Draws a soft, understated Material ambient light sweep layered statically above the rotating disc.
     */
    fun drawSheen(c: Canvas, cx: Float, cy: Float, radius: Float) {
        if (radius <= 2f) return
        val innerR = radius * 0.17f
        val outerR = radius * 0.948f
        val ringPath = Path().apply {
            addCircle(cx, cy, outerR, Path.Direction.CW)
            addCircle(cx, cy, innerR, Path.Direction.CCW)
            fillType = Path.FillType.EVEN_ODD
        }
        c.save()
        c.clipPath(ringPath)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.shader = SweepGradient(
            cx, cy,
            intArrayOf(
                0x00FFFFFF,
                0x00FFFFFF,
                0x1EFFFFFF,
                0x0BFFFFFF,
                0x00FFFFFF,
                0x00FFFFFF,
                0x1AFFFFFF,
                0x09FFFFFF,
                0x00FFFFFF,
            ),
            floatArrayOf(0f, 0.28f, 0.375f, 0.45f, 0.55f, 0.78f, 0.875f, 0.94f, 1f),
        )
        c.drawCircle(cx, cy, outerR, p)
        c.restore()

        val arc = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeWidth = max(1f, radius * 0.012f)
            color = 0x26FFFFFF
        }
        val rimR = radius - arc.strokeWidth * 0.7f
        c.drawArc(RectF(cx - rimR, cy - rimR, cx + rimR, cy + rimR), 205f, 62f, false, arc)
    }

    /**
     * Draws a clean Material 3 Expressive geometric turntable tonearm / needle anchored in the top-right corner
     * of a square widget box ([left], [top], [side]). Smoothly adapts pivot inset between Card (`chipFrac = 0`)
     * and circular Chip (`chipFrac = 1`), and swings onto the grooves when [engaged] (`playing`) vs parked when paused.
     */
    fun drawNeedle(
        c: Canvas,
        left: Float,
        top: Float,
        side: Float,
        chipFrac: Float,
        engaged: Boolean,
        primary: Int,
        onPrimary: Int,
        container: Int,
        alphaFrac: Float = 1f,
    ) {
        if (side <= 8f || alphaFrac <= 0.01f) return
        val cf = chipFrac.coerceIn(0f, 1f)
        val a = alphaFrac.coerceIn(0f, 1f)

        // Pivot sits cleanly in the top-right card corner, pulling inward along 45deg when morphed into a circle chip
        val px = left + side * (0.860f - 0.065f * cf)
        val py = top + side * (0.145f + 0.060f * cf)
        val pivotR = side * (0.064f - 0.008f * cf)
        val armW = max(2.2f, side * 0.030f)
        val armLen = side * (0.380f - 0.060f * cf)
        val headLen = side * 0.096f
        val headW = side * 0.048f
        val parkAngleDeg = if (engaged) (4f - 5f * cf) else -13f

        val shadowP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            strokeWidth = armW * 1.18f
            color = ColorMath.withAlpha(Color.BLACK, 0.18f * a)
        }
        val fillP = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        val armP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            strokeWidth = armW
            color = ColorMath.withAlpha(ColorMath.blend(Color.WHITE, primary, 0.22f), 0.96f * a)
        }

        c.save()
        c.translate(px, py)
        c.rotate(parkAngleDeg)

        // Geometric Material 3 tonearm path landing smoothly on the outer-mid grooves (~60% disc radius)
        val kneeY = armLen * 0.72f
        val tipX = -armLen * 0.16f
        val tipY = armLen
        val armPath = Path().apply {
            moveTo(0f, 0f)
            lineTo(0f, kneeY)
            lineTo(tipX, tipY)
        }

        // 1) Soft Material elevation shadow under arm
        c.save()
        c.translate(0f, side * 0.013f)
        c.drawPath(armPath, shadowP)
        c.restore()

        // 2) Material 3 tonal tonearm shaft
        c.drawPath(armPath, armP)

        // 3) Full-stadium Material 3 Expressive headshell / cartridge aligned to the bent arm segment
        val segAngleDeg = Math.toDegrees(kotlin.math.atan2((tipY - kneeY).toDouble(), tipX.toDouble())).toFloat() - 90f
        c.save()
        c.translate(tipX, tipY)
        c.rotate(segAngleDeg)
        val headRect = RectF(-headW * 0.5f, -headLen * 0.20f, headW * 0.5f, headLen * 0.80f)
        val headRad = headW * 0.5f
        fillP.color = ColorMath.withAlpha(Color.BLACK, 0.18f * a)
        c.drawRoundRect(
            RectF(headRect.left, headRect.top + side * 0.011f, headRect.right, headRect.bottom + side * 0.011f),
            headRad, headRad, fillP,
        )
        fillP.color = ColorMath.withAlpha(primary, a)
        c.drawRoundRect(headRect, headRad, headRad, fillP)
        fillP.color = ColorMath.withAlpha(onPrimary, 0.92f * a)
        c.drawCircle(0f, headLen * 0.48f, headW * 0.19f, fillP)
        c.restore()

        // 4) Tactile Material 3 circular pivot mount (echoing M3 circular FAB / icon container)
        fillP.color = ColorMath.withAlpha(Color.BLACK, 0.18f * a)
        c.drawCircle(0f, side * 0.012f, pivotR * 1.02f, fillP)
        val baseCol = ColorMath.blend(container, primary, 0.22f)
        fillP.color = ColorMath.withAlpha(baseCol, a)
        c.drawCircle(0f, 0f, pivotR, fillP)
        fillP.color = ColorMath.withAlpha(primary, a)
        c.drawCircle(0f, 0f, pivotR * 0.52f, fillP)
        fillP.color = ColorMath.withAlpha(onPrimary, 0.88f * a)
        c.drawCircle(0f, 0f, pivotR * 0.20f, fillP)

        c.restore()
    }

    fun renderDiscBitmap(
        art: Bitmap?,
        px: Int,
        angleDeg: Float,
        accentColor: Int,
        onAccentColor: Int = 0xFF21005D.toInt(),
        containerColor: Int = 0xFF332D41.toInt(),
    ): Bitmap {
        val out = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        val mid = px * 0.5f
        drawDisc(c, mid, mid, mid - 1f, art, angleDeg, accentColor, onAccentColor, containerColor, punchHole = true)
        return out
    }

    fun renderSheenBitmap(px: Int): Bitmap {
        val out = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        val mid = px * 0.5f
        drawSheen(c, mid, mid, mid - 1f)
        return out
    }

    fun renderNeedleBitmap(
        px: Int,
        chip: Boolean,
        engaged: Boolean,
        primary: Int,
        onPrimary: Int,
        container: Int,
    ): Bitmap {
        val out = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        drawNeedle(c, 0f, 0f, px.toFloat(), if (chip) 1f else 0f, engaged, primary, onPrimary, container)
        return out
    }
}

/**
 * Home screen widgets. Runs on the main thread.
 * [refresh] is cheap to call often: a widget is only pushed when something visible changed.
 */
object JacketWidget {
    private const val ART_PX = 600

    /** App settings the widgets show. */
    private val prefKeys = setOf("player_ctrl_theme", "player_art_theme", "seed", "speed_dial_thumbs")
    private val prefListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key in prefKeys) App.ui { refresh(App.instance) }
    }

    private var artKey: String? = null
    private var art: Bitmap? = null
    private var backdropSource: Bitmap? = null
    private var cachedSolidPlayerBg: Bitmap? = null
    private var cachedSolidPlayerBarBg: Bitmap? = null
    private var cachedSolidUnifiedBg: Bitmap? = null
    private var cachedSolidUnifiedBarBg: Bitmap? = null
    private var cachedSolidControlsBg: Bitmap? = null
    private var cachedEvFrost: Bitmap? = null
    private var cachedArtSeed: Int = 0
    private var cachedRecordSource: Bitmap? = null
    private var cachedRecordPx: Int = 0
    private var cachedRecordAccent: Int = 0
    private var cachedRecordFrames: List<Bitmap> = emptyList()
    private var cachedRecordStatic: Bitmap? = null
    private var cachedRecordSheenPx: Int = 0
    private var cachedRecordSheen: Bitmap? = null
    private var cachedRecordNeedleKey: String? = null
    private var cachedRecordNeedle: Bitmap? = null
    private var slideKey: List<String> = emptyList()
    private var slides: List<Bitmap> = emptyList()
    private var note: Bitmap? = null

    /** What each widget currently shows. */
    private val shown = HashMap<Int, List<Any?>>()

    /** Previews on a visible settings screen. */
    val previews = HashSet<() -> Unit>()

    private val idle get() = Player.current == null || Player.state == PState.IDLE

    fun install(app: App) {
        Prefs.raw.registerOnSharedPreferenceChangeListener(prefListener)
        // A new process has no queue, so replace whatever song the previous process left on the home screen.
        App.main.post { refresh(app) }
    }

    /** The settings a new widget of this kind starts with. */
    fun defaults(kind: WidgetKind): WidgetConfig = WidgetConfig.decode(Prefs.raw.getString("widget_cfg_$kind", null))
        // "widget_idle" is the 2x2 setting of 1.3.69 and 1.3.70.
        ?: when (kind) {
            WidgetKind.JACKET -> WidgetConfig(bg = false, slides = Prefs.raw.getInt("widget_idle", 0) == 1)
            WidgetKind.RECORD -> WidgetConfig(bg = false)
            else -> WidgetConfig()
        }

    fun setDefaults(kind: WidgetKind, cfg: WidgetConfig) = Prefs.raw.edit().putString("widget_cfg_$kind", cfg.encode()).apply()

    /** A widget keeps the settings it was added with until its own are changed. */
    fun config(id: Int, kind: WidgetKind): WidgetConfig = WidgetConfig.decode(Prefs.raw.getString("widget_cfg_$id", null))
        ?: defaults(kind).also { setConfig(id, it) }

    fun setConfig(id: Int, cfg: WidgetConfig) = Prefs.raw.edit().putString("widget_cfg_$id", cfg.encode()).apply()

    fun forget(ids: IntArray) = Prefs.raw.edit().apply { ids.forEach { remove("widget_cfg_$it") } }.apply()

    /** Asks the launcher to add a widget. The new one picks up [defaults]. */
    fun pin(ctx: Context, kind: WidgetKind): Boolean {
        if (Build.VERSION.SDK_INT < 26) return false
        val mgr = AppWidgetManager.getInstance(ctx) ?: return false
        return mgr.isRequestPinAppWidgetSupported && mgr.requestPinAppWidget(ComponentName(ctx, kind.provider), null, null)
    }

    fun placed(ctx: Context): List<Pair<Int, WidgetKind>> = try {
        val mgr = AppWidgetManager.getInstance(ctx)
        WidgetKind.entries.flatMap { k -> mgr.getAppWidgetIds(ComponentName(ctx, k.provider)).map { it to k } }
    } catch (_: Throwable) { emptyList() }

    /** @param force push even if nothing changed (the launcher asked for an update). */
    fun refresh(context: Context, force: Boolean = false) {
        val ctx = context.applicationContext
        val widgets = placed(ctx)
        if (force) shown.clear() else shown.keys.retainAll(widgets.map { it.first }.toSet())
        if (widgets.isEmpty() && previews.isEmpty()) {
            artKey = null; art = null; clearBackdropCache(); clearRecordCache(); slideKey = emptyList(); slides = emptyList()
            return
        }
        loadArt(ctx)
        val mgr = AppWidgetManager.getInstance(ctx)
        for ((id, kind) in widgets) {
            val cfg = config(id, kind)
            if (idle && cfg.slides && (kind == WidgetKind.JACKET || kind == WidgetKind.PLAYER)) loadSlides(ctx)
            val (w, h) = size(ctx, mgr, id, kind)
            val song = Player.current
            val state = listOf(cfg, w, h, art, if (idle && cfg.slides) slides else null, idle, song?.title, song?.artistText, Player.isActive,
                Prefs.playerArtTheme, Prefs.playerCtrlTheme, colors(ctx))
            if (shown[id] == state) continue
            shown[id] = state
            try {
                mgr.updateAppWidget(id, render(ctx, kind, cfg, w, h))
            } catch (t: Throwable) {
                android.util.Log.w("Soniva", "widget update failed", t)
                shown.remove(id)
            }
        }
        previews.toList().forEach { it() }
    }

    private fun size(ctx: Context, mgr: AppWidgetManager, id: Int, kind: WidgetKind): Pair<Int, Int> {
        if (Build.VERSION.SDK_INT >= 16) {
            val o = mgr.getAppWidgetOptions(id)
            val land = ctx.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
            val w = o.getInt(if (land) AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH else AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH)
            val h = o.getInt(if (land) AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT else AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT)
            if (w > 0 && h > 0) return w to h
        }
        return kind.w to kind.h
    }

    /** Android's own accent (Material You): primary, onPrimary, container, onContainer, background. The app accent only stands in before Android 12. */
    private fun colors(ctx: Context): List<Int> {
        if (Build.VERSION.SDK_INT >= 31) return listOf(
            android.R.color.system_accent1_200, android.R.color.system_accent1_800,
            android.R.color.system_accent2_700, android.R.color.system_accent2_100, android.R.color.system_accent1_900,
        ).map { ctx.getColor(it) }
        val s = Scheme(Prefs.seedColor, dark = true)
        return listOf(s.primary, s.onPrimary, s.secondaryContainer, s.onSecondaryContainer, s.surfaceContainer)
    }

    /** Read-only snapshot accessors shared with [app.soniva.ui.WidgetPreviewView] so live preview colors, artwork, and slides match real widgets 1:1. */
    fun previewColors(ctx: Context): List<Int> = colors(ctx)
    fun currentArt(): Bitmap? = art?.takeIf { !it.isRecycled }
    fun currentSlides(): List<Bitmap> = slides.filter { !it.isRecycled }
    fun currentSolidBackdrop(anchorLeft: Boolean, barMode: Boolean, unifiedSolid: Boolean, primaryFallback: Int): Bitmap? {
        syncBackdropCache()
        val src = backdropSource?.takeIf { !it.isRecycled } ?: return null
        val seed = if (cachedArtSeed != 0) cachedArtSeed else primaryFallback
        return when {
            !anchorLeft -> cachedSolidControlsBg?.takeIf { !it.isRecycled } ?: SolidBleed.composeWidgetBackdrop(
                src, null, cw = 240, ch = 120, anchorLeft = false, tintSeed = seed, unifiedSolid = false,
            )?.also { cachedSolidControlsBg = it }
            unifiedSolid && barMode -> cachedSolidUnifiedBarBg?.takeIf { !it.isRecycled } ?: SolidBleed.composeWidgetBackdrop(
                src, null, cw = 560, ch = 161, anchorLeft = true, tintSeed = seed, unifiedSolid = true,
            )?.also { cachedSolidUnifiedBarBg = it }
            unifiedSolid -> cachedSolidUnifiedBg?.takeIf { !it.isRecycled } ?: SolidBleed.composeWidgetBackdrop(
                src, null, cw = 560, ch = 280, anchorLeft = true, tintSeed = seed, unifiedSolid = true,
            )?.also { cachedSolidUnifiedBg = it }
            barMode -> cachedSolidPlayerBarBg?.takeIf { !it.isRecycled } ?: SolidBleed.composeWidgetBackdrop(
                src, null, cw = 320, ch = 92, anchorLeft = true, tintSeed = seed, unifiedSolid = false,
            )?.also { cachedSolidPlayerBarBg = it }
            else -> cachedSolidPlayerBg?.takeIf { !it.isRecycled } ?: SolidBleed.composeWidgetBackdrop(
                src, null, cw = 320, ch = 160, anchorLeft = true, tintSeed = seed, unifiedSolid = false,
            )?.also { cachedSolidPlayerBg = it }
        }
    }
    fun currentEvFrost(): Bitmap? { syncBackdropCache(); return cachedEvFrost?.takeIf { !it.isRecycled } }
    fun currentArtSeed(): Int { syncBackdropCache(); return cachedArtSeed }
    fun ensurePreviewLoaded(ctx: Context, needSlides: Boolean) {
        loadArt(ctx.applicationContext)
        if (needSlides) loadSlides(ctx.applicationContext)
    }

    private fun clearBackdropCache() {
        backdropSource = null
        cachedSolidPlayerBg?.let { if (!it.isRecycled) it.recycle() }; cachedSolidPlayerBg = null
        cachedSolidPlayerBarBg?.let { if (!it.isRecycled) it.recycle() }; cachedSolidPlayerBarBg = null
        cachedSolidUnifiedBg?.let { if (!it.isRecycled) it.recycle() }; cachedSolidUnifiedBg = null
        cachedSolidUnifiedBarBg?.let { if (!it.isRecycled) it.recycle() }; cachedSolidUnifiedBarBg = null
        cachedSolidControlsBg?.let { if (!it.isRecycled) it.recycle() }; cachedSolidControlsBg = null
        cachedEvFrost?.let { if (!it.isRecycled) it.recycle() }; cachedEvFrost = null
        cachedArtSeed = 0
    }

    private fun clearRecordCache() {
        cachedRecordSource = null
        cachedRecordPx = 0
        cachedRecordAccent = 0
        cachedRecordFrames.forEach { if (!it.isRecycled) it.recycle() }
        cachedRecordFrames = emptyList()
        cachedRecordStatic?.let { if (!it.isRecycled) it.recycle() }; cachedRecordStatic = null
        cachedRecordSheen?.let { if (!it.isRecycled) it.recycle() }; cachedRecordSheen = null
        cachedRecordSheenPx = 0
        cachedRecordNeedle?.let { if (!it.isRecycled) it.recycle() }; cachedRecordNeedle = null
        cachedRecordNeedleKey = null
    }

    private fun recordNeedle(px: Int, chip: Boolean, engaged: Boolean, primary: Int, onPrimary: Int, container: Int): Bitmap {
        val key = "$px|$chip|$engaged|$primary|$onPrimary|$container"
        val cur = cachedRecordNeedle
        if (cur != null && !cur.isRecycled && cachedRecordNeedleKey == key) return cur
        cur?.let { if (!it.isRecycled) it.recycle() }
        return VinylDiscRenderer.renderNeedleBitmap(px, chip, engaged, primary, onPrimary, container).also {
            cachedRecordNeedle = it
            cachedRecordNeedleKey = key
        }
    }

    private fun recordSheen(px: Int): Bitmap {
        val cur = cachedRecordSheen
        if (cur != null && !cur.isRecycled && cachedRecordSheenPx == px) return cur
        cur?.let { if (!it.isRecycled) it.recycle() }
        return VinylDiscRenderer.renderSheenBitmap(px).also {
            cachedRecordSheen = it
            cachedRecordSheenPx = px
        }
    }

    private fun recordFrames(src: Bitmap?, px: Int, accent: Int, onAccent: Int, container: Int, spinning: Boolean): List<Bitmap> {
        val validSrc = src?.takeIf { !it.isRecycled }
        val colorKey = accent * 31 + container
        val sameKey = validSrc === cachedRecordSource && px == cachedRecordPx && colorKey == cachedRecordAccent
        if (!sameKey) {
            cachedRecordFrames.forEach { if (!it.isRecycled) it.recycle() }
            cachedRecordFrames = emptyList()
            cachedRecordStatic?.let { if (!it.isRecycled) it.recycle() }
            cachedRecordStatic = null
            cachedRecordSource = validSrc
            cachedRecordPx = px
            cachedRecordAccent = colorKey
        }
        if (spinning) {
            if (cachedRecordFrames.size == JacketWidgetMath.RECORD_SPIN_FRAMES && cachedRecordFrames.none { it.isRecycled }) {
                return cachedRecordFrames
            }
            val built = JacketWidgetMath.recordSpinAngles().map { deg ->
                VinylDiscRenderer.renderDiscBitmap(validSrc, px, deg, accent, onAccent, container)
            }
            cachedRecordFrames = built
            return built
        } else {
            val stat = cachedRecordStatic?.takeIf { !it.isRecycled }
                ?: VinylDiscRenderer.renderDiscBitmap(validSrc, px, 0f, accent, onAccent, container).also { cachedRecordStatic = it }
            return listOf(stat)
        }
    }

    private fun syncBackdropCache() {
        val src = art?.takeIf { !it.isRecycled }
        if (src === backdropSource) return
        clearBackdropCache()
        if (src == null) return
        backdropSource = src
        cachedArtSeed = ColorMath.seedFromBitmap(src) ?: 0
        cachedEvFrost = NothingAtmosphere.frostedBackdrop(src, size = 120, dark = true)
    }

    /** Renders a Solid (unified optical bokeh-dissolve or vibrant bloom) or Everything (frosted glass + Nothing dot grid) widget surface bitmap. */
    private fun themedBackdropBitmap(
        theme: Int,
        kind: WidgetKind,
        wDp: Int,
        hDp: Int,
        chip: Boolean,
        density: Float,
        bgFallback: Int,
        primary: Int,
        allowSlideArt: Boolean,
        unifiedSolid: Boolean,
    ): Bitmap {
        val maxSide = if (unifiedSolid) 640f else 360f
        val maxInt = maxSide.toInt()
        val rawW = (wDp * density).coerceAtLeast(64f)
        val rawH = (hDp * density).coerceAtLeast(48f)
        val scale = min(1f, maxSide / max(rawW, rawH))
        val w = (rawW * scale).roundToInt().coerceIn(64, maxInt)
        val h = (rawH * scale).roundToInt().coerceIn(48, maxInt)
        val rad = if (chip) min(w, h) * 0.5f else 24f * density * scale

        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        val rect = RectF(0f, 0f, w.toFloat(), h.toFloat())
        val clip = Path().apply { addRoundRect(rect, rad, rad, Path.Direction.CW) }
        c.save()
        c.clipPath(clip)

        val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        syncBackdropCache()
        if (theme == PlayerTheme.SOLID) {
            val activeSrc = if (!idle) art?.takeIf { !it.isRecycled } else null
            val slideSrc = if (activeSrc == null && allowSlideArt) slides.firstOrNull()?.takeIf { !it.isRecycled } else null
            val src = activeSrc ?: slideSrc
            if (src != null) {
                val seed = (if (src === backdropSource && cachedArtSeed != 0) cachedArtSeed else ColorMath.seedFromBitmap(src)) ?: primary
                val composed = SolidBleed.composeWidgetBackdrop(
                    src = src,
                    tiers = null,
                    cw = w,
                    ch = h,
                    anchorLeft = kind == WidgetKind.PLAYER,
                    tintSeed = seed,
                    unifiedSolid = unifiedSolid && activeSrc != null,
                )
                if (composed != null) {
                    c.drawBitmap(composed, 0f, 0f, p)
                    composed.recycle()
                }
            } else {
                val s = Scheme.solid(primary, dark = true)
                val tintMid = ColorMath.blend(s.surface, s.primaryContainer, 0.28f)
                val tintBot = ColorMath.blend(s.surfaceContainerLowest, s.primaryContainer, 0.22f)
                p.shader = LinearGradient(
                    0f, 0f, w.toFloat(), h.toFloat(),
                    intArrayOf(ColorMath.blend(bgFallback, primary, 0.34f), tintMid, tintBot),
                    floatArrayOf(0f, 0.55f, 1f),
                    Shader.TileMode.CLAMP,
                )
                c.drawRect(rect, p)
            }
        } else {
            // Everything: frosted-grain dark obsidian glass + sparse Nothing dot field (identical to Now Playing Everything)
            val frost = if (!idle) cachedEvFrost?.takeIf { !it.isRecycled } else null
            if (frost != null) {
                val sc = max(w.toFloat() / frost.width, h.toFloat() / frost.height)
                val mtx = Matrix().apply {
                    postScale(sc, sc)
                    postTranslate((w - frost.width * sc) * 0.5f, (h - frost.height * sc) * 0.45f)
                }
                c.drawBitmap(frost, mtx, p)
            }
            NothingAtmosphere.draw(
                c, 0f, 0f, w.toFloat(), h.toFloat(), 1f,
                fallbackGlow = frost == null,
                hasFrostedBitmap = frost != null,
                dark = true,
            )
            NothingDotField.draw(c, w.toFloat(), h.toFloat(), dark = true, strength = 1f)
        }
        c.restore()
        return out
    }

    private fun loadArt(ctx: Context) {
        val url = Player.current?.thumb
        if (url.isNullOrEmpty()) { artKey = null; art = null; return }
        val key = ImageLoader.sized(url, ART_PX)
        if (key == artKey) return
        artKey = key
        // Until the full-size image arrives, show any cached size; otherwise keep the previous jacket rather than flashing a placeholder.
        ImageLoader.anyCached(url)?.let { art = it }
        ImageLoader.get(key, ART_PX) { bmp ->
            if (artKey != key) return@get
            if (bmp != null || ImageLoader.anyCached(url) == null) art = bmp
            refresh(ctx)
        }
    }

    fun loadSlides(ctx: Context) {
        val urls = Prefs.speedDialThumbs
        if (urls == slideKey) return
        slideKey = urls
        val px = slidePx(ctx)
        val loaded = arrayOfNulls<Bitmap>(urls.size)
        var left = urls.size
        urls.forEachIndexed { i, url ->
            ImageLoader.get(ImageLoader.sized(url, px), px) { bmp ->
                loaded[i] = bmp
                if (--left > 0 || slideKey != urls) return@get
                val ok = loaded.filterNotNull()
                // Offline: keep the note and try again at the next refresh.
                if (ok.isEmpty()) slideKey = emptyList() else { slides = ok; refresh(ctx) }
            }
        }
    }

    /** Android rejects widgets whose bitmaps exceed 6 bytes per screen pixel in total; 8 slides stay under 5. */
    private fun slidePx(ctx: Context): Int {
        val dm = ctx.resources.displayMetrics
        return min(400, sqrt(dm.widthPixels * dm.heightPixels * 0.15f).toInt())
    }

    /** @param w width, @param h height the launcher gives the widget, in dp. */
    fun render(ctx: Context, kind: WidgetKind, cfg: WidgetConfig, w: Int, h: Int): RemoteViews {
        val density = ctx.resources.displayMetrics.density
        fun px(dp: Int) = (dp * density).roundToInt()
        val (primary, onPrimary, container, onContainer, bg) = colors(ctx)
        val artTheme = JacketWidgetMath.effectiveArtTheme(kind, cfg.art, Prefs.playerArtTheme)
        val ctrlTheme = if (cfg.ctrl >= 0) cfg.ctrl else Prefs.playerCtrlTheme
        val bgTheme = JacketWidgetMath.effectiveBgTheme(kind, cfg.bgTheme, Prefs.playerArtTheme)
        val look = JacketWidgetMath.controlLook(ctrlTheme, primary, onPrimary, container, onContainer)
        val chip = cfg.bg && cfg.chip
        val tall = h >= JacketWidgetMath.TWO_ROWS
        val rv = RemoteViews(ctx.packageName, when (kind) {
            WidgetKind.JACKET -> R.layout.widget_jacket
            WidgetKind.PLAYER -> if (tall) R.layout.widget_card else R.layout.widget_bar
            WidgetKind.CONTROLS -> R.layout.widget_controls
            WidgetKind.RECORD -> R.layout.widget_record
        })
        fun pad(id: Int, l: Int, t: Int, r: Int, b: Int) { if (Build.VERSION.SDK_INT >= 16) rv.setViewPadding(id, px(l), px(t), px(r), px(b)) }
        val song = Player.current
        rv.setOnClickPendingIntent(if (kind == WidgetKind.JACKET || kind == WidgetKind.RECORD) android.R.id.background else R.id.w_root, openPi(ctx, song != null))
        rv.setViewVisibility(R.id.w_bg, if (cfg.bg) View.VISIBLE else View.GONE)
        val bleed = artTheme == PlayerTheme.SOLID && kind == WidgetKind.PLAYER

        if (kind == WidgetKind.JACKET) {
            rv.setImageViewResource(R.id.w_bg, if (chip) R.drawable.widget_circle else R.drawable.widget_square)
            rv.setInt(R.id.w_bg, "setColorFilter", bg)
            val inset = if (cfg.bg) min(w, h) * 7 / 100 else 0
            pad(R.id.w_slot, inset, inset, inset, inset)
            fillSlot(rv, ctx, cfg, artTheme, chip, 0f, if (idle) null else art)
            return rv
        }

        if (kind == WidgetKind.RECORD) {
            val sideDp = min(w, h).coerceAtLeast(80)
            if (cfg.bg) {
                if (bgTheme == PlayerTheme.MATERIAL) {
                    rv.setImageViewResource(R.id.w_bg, if (chip) R.drawable.widget_circle else R.drawable.widget_square)
                    rv.setInt(R.id.w_bg, "setColorFilter", bg)
                } else {
                    rv.setInt(R.id.w_bg, "setColorFilter", 0)
                    rv.setImageViewBitmap(
                        R.id.w_bg,
                        themedBackdropBitmap(
                            bgTheme, kind, sideDp, sideDp, chip, density, bg, primary,
                            allowSlideArt = false,
                            unifiedSolid = false,
                        ),
                    )
                }
            }
            val inset = if (cfg.bg) sideDp * 8 / 100 else 0
            pad(R.id.w_disc_wrap, inset, inset, inset, inset)
            val spinning = !idle && Player.isActive
            val dm = ctx.resources.displayMetrics
            val discPx = if (spinning) JacketWidgetMath.recordSpinPx(dm.widthPixels, dm.heightPixels) else min(480, ART_PX)
            val activeArt = if (idle) null else art?.takeIf { !it.isRecycled }
            val frames = recordFrames(activeArt, discPx, primary, onPrimary, container, spinning)
            rv.removeAllViews(R.id.w_slot)
            if (spinning) {
                val flipper = RemoteViews(ctx.packageName, R.layout.widget_record_spin).apply {
                    removeAllViews(R.id.w_record_spin)
                    frames.forEach { frame ->
                        addView(R.id.w_record_spin, RemoteViews(ctx.packageName, R.layout.widget_art).apply {
                            setImageViewBitmap(R.id.w_art, frame)
                        })
                    }
                }
                rv.addView(R.id.w_slot, flipper)
            } else {
                rv.addView(R.id.w_slot, RemoteViews(ctx.packageName, R.layout.widget_art).apply {
                    setImageViewBitmap(R.id.w_art, frames.first())
                })
            }
            val overlayPx = min(discPx, 280)
            rv.setImageViewBitmap(R.id.w_sheen, recordSheen(overlayPx))
            val showNeedle = cfg.bg && cfg.needle
            rv.setViewVisibility(R.id.w_needle, if (showNeedle) View.VISIBLE else View.GONE)
            if (showNeedle) {
                rv.setImageViewBitmap(R.id.w_needle, recordNeedle(overlayPx, chip, engaged = spinning, primary, onPrimary, container))
            }
            return rv
        }

        val surface = JacketWidgetMath.surfaceHeight(w, h)
        val gap = (h - surface) / 2
        pad(R.id.w_root, 0, gap, 0, gap)
        val activeArt = if (!idle) art?.takeIf { !it.isRecycled } else null
        val unifiedSolid = kind == WidgetKind.PLAYER && cfg.bg && bgTheme == PlayerTheme.SOLID && bleed && !(idle && cfg.slides) && activeArt != null
        if (cfg.bg) {
            if (bgTheme == PlayerTheme.MATERIAL) {
                rv.setImageViewResource(R.id.w_bg, if (chip) R.drawable.widget_pill else R.drawable.widget_card)
                rv.setInt(R.id.w_bg, "setColorFilter", bg)
            } else {
                rv.setInt(R.id.w_bg, "setColorFilter", 0)
                rv.setImageViewBitmap(
                    R.id.w_bg,
                    themedBackdropBitmap(
                        bgTheme, kind, w, surface, chip, density, bg, primary,
                        allowSlideArt = idle && cfg.slides && kind != WidgetKind.CONTROLS,
                        unifiedSolid = unifiedSolid,
                    ),
                )
            }
        }

        // Nothing to control yet: let the buttons open the app instead of being dead.
        fun click(id: Int, action: String, code: Int) =
            rv.setOnClickPendingIntent(id, if (song != null) actionPi(ctx, action, code) else openPi(ctx, false))
        val playing = Player.isActive
        val playIcon = if (playing) Ic.PAUSE else Ic.PLAY
        val playText = if (playing) "一時停止" else "再生"
        rv.setCharSequence(R.id.w_play, "setContentDescription", playText)
        click(R.id.w_play, Player.ACTION_TOGGLE, 712)

        if (kind == WidgetKind.PLAYER) {
            val p = if (tall) 12 else 10
            val end = if (!chip) p else if (tall) 24 else 18
            val maxArt = if (bleed) (w * 44 / 100) else min(w * 42 / 100, (surface - 2 * p).coerceAtLeast(44))
            if (bleed) pad(R.id.w_row, 0, 0, end, 0) else pad(R.id.w_row, p, p, end, p)
            val col = if (bleed) p else 0
            pad(R.id.w_col, 0, col, 0, col)
            val spare = if (bleed) 0 else max(0, surface - 2 * p - maxArt) / 2
            pad(R.id.w_slot, 0, spare, 0, spare)
            val cardRadFrac = if (chip) 0.5f else min(0.5f, 24f / surface.coerceAtLeast(48).toFloat())
            val slotSide = min(1f, maxArt / surface.toFloat())
            if (unifiedSolid) {
                // Keep w_slot's exact layout width with a tiny transparent spacer so unified full-card Solid shines seamlessly
                rv.removeAllViews(R.id.w_slot)
                val sw = (100f * slotSide).roundToInt().coerceAtLeast(16)
                rv.addView(R.id.w_slot, RemoteViews(ctx.packageName, R.layout.widget_art).apply {
                    setImageViewBitmap(R.id.w_art, Bitmap.createBitmap(sw, 100, Bitmap.Config.ARGB_8888))
                })
            } else {
                fillSlot(rv, ctx, cfg, artTheme, chip, slotSide, art, cardRadFrac)
            }
            rv.setViewVisibility(R.id.w_note, if (chip) View.GONE else View.VISIBLE)
            rv.setTextViewText(R.id.w_title, song?.title ?: "Soniva")
            if (tall) {
                val artist = song?.artistText ?: "タップして音楽を再生"
                rv.setTextViewText(R.id.w_status, if (playing) "再生中" else "一時停止中")
                rv.setViewVisibility(R.id.w_status, if (song != null) View.VISIBLE else View.GONE)
                rv.setTextViewText(R.id.w_artist, artist)
                rv.setViewVisibility(R.id.w_artist, if (artist.isBlank()) View.GONE else View.VISIBLE)
            }
        }
        val skipDp = if (kind == WidgetKind.PLAYER && tall) 38 else 40
        val playDp = if (kind == WidgetKind.PLAYER && tall) 44 else 46
        rv.setImageViewBitmap(R.id.w_prev, button(Ic.FAST_REWIND, px(skipDp), look.skipGlyph, look.skipFill, look.skipIcon, look.ring, density))
        rv.setImageViewBitmap(R.id.w_play, button(playIcon, px(playDp), look.playGlyph, look.playFill, look.playIcon, look.ring, density))
        rv.setImageViewBitmap(R.id.w_next, button(Ic.FAST_FORWARD, px(skipDp), look.skipGlyph, look.skipFill, look.skipIcon, look.ring, density))
        click(R.id.w_prev, Player.ACTION_PREV, 711)
        click(R.id.w_next, Player.ACTION_NEXT, 713)
        return rv
    }

    private fun fillSlot(rv: RemoteViews, ctx: Context, cfg: WidgetConfig, theme: Int, chip: Boolean, side: Float, song: Bitmap?, cardRadFrac: Float = 0.125f) {
        fun view(src: Bitmap, px: Int) = RemoteViews(ctx.packageName, R.layout.widget_art).apply {
            setImageViewBitmap(R.id.w_art, jacket(src, theme, px, chip, side, cardRadFrac))
        }
        rv.removeAllViews(R.id.w_slot)
        rv.addView(R.id.w_slot, if (idle && cfg.slides && slides.isNotEmpty()) {
            RemoteViews(ctx.packageName, if (theme == PlayerTheme.SOLID) R.layout.widget_jacket_fades else R.layout.widget_jacket_slides).apply {
                removeAllViews(R.id.w_slides)
                slides.forEach { addView(R.id.w_slides, view(it, slidePx(ctx))) }
            }
        } else view(song ?: noteArt(ctx), ART_PX))
    }

    /** Material grey with a centred note: the jacket while there is none. */
    private fun noteArt(ctx: Context): Bitmap = note ?: Bitmap.createBitmap(ART_PX, ART_PX, Bitmap.Config.ARGB_8888).also { b ->
        val c = Canvas(b)
        c.drawColor(0xFF36343B.toInt())
        val o = ART_PX * 5 / 16
        @Suppress("DEPRECATION")
        ctx.resources.getDrawable(R.drawable.ic_n_note).apply { setBounds(o, o, ART_PX - o, ART_PX - o) }.draw(c)
        note = b
    }

    /**
     * The jacket in the shape of the player's artwork theme.
     * @param side 0 for the jacket-only widget, otherwise the widest the jacket may be beside the text, relative to its height.
     */
    private fun jacket(src: Bitmap, theme: Int, h: Int, chip: Boolean, side: Float, cardRadFrac: Float = 0.125f): Bitmap {
        val bleed = theme == PlayerTheme.SOLID
        val w = if (bleed && side > 0f) (h * side).roundToInt() else h
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        // Square corners would stick out of a chip, so Lean sits further in.
        val inset = if (theme == PlayerTheme.LEAN && chip) h * 0.14f else 0f
        val r = when {
            theme == PlayerTheme.LEAN -> 0f
            chip -> h / 2f
            bleed && side > 0f -> h * cardRadFrac.coerceIn(0.125f, 0.5f)
            else -> h / 8f
        }
        val box = RectF(inset, inset, w - inset, h - inset)
        val k = max(box.width() / src.width, box.height() / src.height)
        p.shader = BitmapShader(src, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
            setLocalMatrix(Matrix().apply {
                setScale(k, k)
                postTranslate((w - src.width * k) / 2f, (h - src.height * k) / 2f)
            })
        }
        // Beside text only the outer corners are round; the inner side fades out instead.
        if (bleed && side > 0f) box.right += r
        c.drawRoundRect(box, r, r, p)
        p.shader = null
        if (bleed) {
            p.xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
            val stops = SolidBleed.smoothstepWhiteStops(6, 0f)
            p.shader = if (side > 0f) LinearGradient(w * 0.44f, 0f, w.toFloat(), 0f, stops, null, Shader.TileMode.CLAMP)
            else LinearGradient(0f, h * 0.50f, 0f, h.toFloat(), stops, null, Shader.TileMode.CLAMP)
            c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)
        }
        return out
    }

    private fun button(path: String, px: Int, glyph: Float, fill: Int, icon: Int, ring: Int, density: Float): Bitmap {
        val bmp = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        val mid = px / 2f
        if (fill != 0) { p.color = fill; c.drawCircle(mid, mid, mid, p) }
        if (ring != 0) {
            p.color = ring; p.style = Paint.Style.STROKE; p.strokeWidth = 1.5f * density
            c.drawCircle(mid, mid, mid - p.strokeWidth, p)
        }
        val s = (px * glyph).roundToInt()
        val o = (px - s) / 2
        IconDrawable(path, icon, s).apply { setBounds(o, o, o + s, o + s) }.draw(c)
        return bmp
    }

    private fun piFlags() = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_IMMUTABLE else 0)

    private fun actionPi(ctx: Context, action: String, code: Int): PendingIntent =
        PendingIntent.getBroadcast(ctx, code, Intent(ctx, MediaButtonReceiver::class.java).setAction(action), piFlags())

    private fun openPi(ctx: Context, expand: Boolean): PendingIntent = PendingIntent.getActivity(
        ctx, 701,
        Intent(ctx, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra("expand", expand),
        piFlags(),
    )
}

/** 2x2, jacket only. The class names stay as they are: a renamed provider would remove its widgets from the home screen. */
open class JacketWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) =
        JacketWidget.refresh(context, force = true)

    override fun onAppWidgetOptionsChanged(context: Context, appWidgetManager: AppWidgetManager, appWidgetId: Int, newOptions: Bundle?) =
        JacketWidget.refresh(context)

    override fun onDeleted(context: Context, appWidgetIds: IntArray) = JacketWidget.forget(appWidgetIds)
}

/** The player: a bar in one row, a card in two. */
class CardWidgetProvider : JacketWidgetProvider()

/** 2x1, transport buttons only. */
class ControlsWidgetProvider : JacketWidgetProvider()

/** 2x2, picture-disc vinyl record with continuous spinning animation during playback. */
class RecordWidgetProvider : JacketWidgetProvider()
