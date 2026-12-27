package app.soniva.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import app.soniva.App
import app.soniva.AppTheme
import app.soniva.ServicePolicy
import app.soniva.model.Album
import app.soniva.model.Artist
import app.soniva.model.Category
import app.soniva.model.Item
import app.soniva.model.Playlist
import app.soniva.model.Shelf
import app.soniva.model.Song
import app.soniva.model.TrackSource
import app.soniva.net.SoundCloud
import app.soniva.player.Player

class ObsScroll(ctx: Context) : ScrollView(ctx) {
    var onScroll: ((Int) -> Unit)? = null
    var onNearEnd: (() -> Unit)? = null
    init { isVerticalScrollBarEnabled = false; isFillViewport = true }
    override fun onScrollChanged(l: Int, t: Int, oldl: Int, oldt: Int) {
        super.onScrollChanged(l, t, oldl, oldt)
        GlassLayout.markAllDirty()
        onScroll?.invoke(t)
        val c = getChildAt(0) ?: return
        if (t + height >= c.height - dp(900)) onNearEnd?.invoke()
    }
}

/** Callbacks a list item needs. Implemented by MainActivity. */
interface ItemHost {
    fun open(item: Item, context: List<Song>? = null, index: Int = 0)
    fun more(item: Item)
}

object Rows {
    /** Compact tonal pill badge identifying YTM / YT / SC / Local in track & item lists (auto-updates live with dynamic accent). */
    private fun sourceChipBadge(ctx: Context, label: String, accentProvider: (Scheme) -> Int): View {
        return ctx.text(label, Type.LabelSmall, Theme.scheme.onSurfaceVariant, 1) {
            setPadding(dp(6), dp(1), dp(6), dp(1))
        }.themeBind { s ->
            val accent = accentProvider(s)
            when {
                AppTheme.isEverything() -> {
                    typeface = Fonts.geistMono(ctx)
                    setTextColor(s.onSurfaceVariant)
                    bgd = shape(s.surfaceContainerHigh, 5f)
                    setPadding(dp(5), dp(1), dp(5), dp(1))
                }
                AppTheme.isGraphite() -> {
                    typeface = Fonts.geist(ctx, semiBold = true)
                    setTextColor(accent)
                    bgd = shape(ColorMath.withAlpha(accent, 0.16f), 6f)
                    setPadding(dp(6), dp(1), dp(6), dp(1))
                }
                else -> {
                    typeface = Fonts.weight(700)
                    if (App.sdk < 21) paint.isFakeBoldText = true
                    setTextColor(accent)
                    bgd = shape(ColorMath.withAlpha(accent, 0.16f), Shape.FULL)
                    setPadding(dp(6), dp(1), dp(6), dp(1))
                }
            }
        }
    }

    private fun songSourceChip(ctx: Context, song: Song): View {
        val kind = TrackSource.classify(song)
        return sourceChipBadge(ctx, TrackSource.listChipLabel(song, compactMono = AppTheme.isEverything())) { s ->
            when (kind) {
                TrackSource.Kind.SOUNDCLOUD -> s.tertiary
                TrackSource.Kind.LOCAL -> s.secondary
                TrackSource.Kind.YT, TrackSource.Kind.YTM -> s.primary
            }
        }
    }

    private fun sourceChip(ctx: Context, isSoundCloud: Boolean): View =
        sourceChipBadge(ctx, if (isSoundCloud) "SC" else "YTM") { s -> if (isSoundCloud) s.tertiary else s.primary }

    /** Song list row (Material M3E / Apple HIG Solid with indented subordinate separator & Dynamic Type / Nothing Everything). */
    fun song(ctx: Context, song: Song, host: ItemHost, queue: List<Song>? = null, index: Int = 0, number: Int? = null): View {
        val s = Theme.scheme
        val solid = AppTheme.isSolid()
        val gr = AppTheme.isGraphite()
        val ev = AppTheme.isEverything()
        val traits = if (solid || gr) HigLayout.traitsOf(ctx) else null
        val mDp = traits?.marginDp ?: 16
        val titleMaxLines = if (traits?.isLargeDynamicType == true) 2 else 1
        val playing = Player.current?.videoId == song.videoId
        val row = ctx.hbox {
            setPadding(dp(mDp), dp(if (solid || gr) 9 else 8), dp(if (solid || gr) (mDp - 10).coerceAtLeast(4) else 4), dp(if (solid || gr) 9 else 8))
            minimumHeight = dp(64)
            if (number != null) {
                addView(ctx.text(number.toString(), if (ev) Type.LabelMedium else Type.TitleMedium, if (playing) s.primary else s.onSurfaceVariant) {
                    gravity = Gravity.CENTER
                }.themeBind { sch ->
                    setTextColor(if (Player.current?.videoId == song.videoId) sch.primary else sch.onSurfaceVariant)
                }, lp(dp(40), WRAP, r = dp(12)))
            } else {
                val art = ArtView(ctx).apply {
                    radiusDp = when { ev -> 8f; gr -> 9f; solid -> 8f; else -> Shape.S }
                }
                addView(art, lp(dp(52), dp(52), r = dp(if (solid || gr) 14 else 16)))
                art.load(song.thumb, dp(52))
            }
            addView(ctx.vbox {
                if (ev && playing) {
                    val titleRow = ctx.hbox(Gravity.CENTER_VERTICAL) {
                        addView(View(ctx).apply { bgd = shape(Scheme.NOTHING_RED, Shape.FULL) }, lp(dp(6), dp(6), r = dp(7)))
                        addView(ctx.text(song.title, Type.BodyLarge, s.primary, 1) { typeface = Fonts.geist(ctx, semiBold = true) }.themeBind { sch ->
                            setTextColor(if (Player.current?.videoId == song.videoId) sch.primary else sch.onSurface)
                        }, lp(0, WRAP, 1f))
                    }
                    addView(titleRow)
                } else {
                    addView(ctx.text(song.title, Type.BodyLarge, if (playing) s.primary else s.onSurface, titleMaxLines) {
                        if (playing) typeface = if (ev || gr) Fonts.geist(ctx, semiBold = true) else Fonts.weight(600)
                    }.themeBind { sch ->
                        val isNow = Player.current?.videoId == song.videoId
                        setTextColor(if (isNow) sch.primary else sch.onSurface)
                    })
                }
                val sub = ctx.hbox()
                if (TrackSource.shouldShowChip(song)) {
                    sub.addView(songSourceChip(ctx, song), lp(WRAP, WRAP, r = dp(6)))
                }
                if (song.explicit) sub.addView(View(ctx).themeBind { sch -> bgd = IconDrawable(Ic.EXPLICIT, sch.onSurfaceVariant) }, lp(dp(16), dp(16), r = dp(4)))
                val parts = listOfNotNull(song.artistText.ifEmpty { null }, if (number == null) song.album?.name else null, if (song.durationSec > 0) fmtTime(song.durationSec * 1000L) else null)
                sub.addView(ctx.text(parts.joinToString(" • "), Type.BodyMedium, s.onSurfaceVariant, titleMaxLines).themeBind { sch -> setTextColor(sch.onSurfaceVariant) }, lp(0, WRAP, 1f))
                addView(sub, lp(t = dp(2)))
            }, lp(0, WRAP, 1f))
            addView(IconBtn(ctx, Ic.MORE, IconStyle.STANDARD, 48, 22).apply { setOnClickListener { host.more(song) } })
        }
        row.setOnClickListener { host.open(song, queue, index) }
        row.setOnLongClickListener { host.more(song); true }
        Press.attach(row, if (ev) 0.985f else 0.97f)
        if (!solid && !ev) return row
        val leadIndentDp = if (solid) (mDp + if (number != null) 52 else 66) else (if (number != null) 68 else 84)
        val trailDp = if (solid) mDp else 16
        return ctx.vbox {
            addView(row, lp(MATCH, WRAP))
            addView(View(ctx).themeBind { sch -> setBackgroundColor(ColorMath.withAlpha(sch.outlineVariant, if (AppTheme.isEverything()) 0.82f else 0.42f)) }, lp(MATCH, maxOf(1, dp(0.55f)), l = dp(leadIndentDp), r = dp(trailDp)))
        }
    }

    /** Generic row for albums / playlists / artists in library and search (with HIG indented subordinate separator & disclosure in Solid). */
    fun item(ctx: Context, item: Item, host: ItemHost): View {
        if (item is Song) return song(ctx, item, host)
        val s = Theme.scheme
        val solid = AppTheme.isSolid()
        val ev = AppTheme.isEverything()
        val traits = if (solid) HigLayout.traitsOf(ctx) else null
        val mDp = traits?.marginDp ?: 16
        val titleMaxLines = if (traits?.isLargeDynamicType == true) 2 else 1
        val row = ctx.hbox {
            setPadding(dp(mDp), dp(if (solid) 9 else 8), dp(if (solid) (mDp - 10).coerceAtLeast(4) else 4), dp(if (solid) 9 else 8))
            minimumHeight = dp(if (solid) 68 else 56)
            val art = ArtView(ctx).apply {
                radiusDp = when { ev -> 8f; solid -> 10f; else -> Shape.S }
                circle = item is Artist
                borderColor = when {
                    ev -> s.outlineVariant
                    solid && item !is Artist -> ColorMath.withAlpha(s.outlineVariant, 0.28f)
                    else -> 0
                }
                placeholderIcon = when (item) { is Artist -> Ic.ARTIST; is Album -> Ic.ALBUM; else -> Ic.QUEUE }
            }
            addView(art, lp(dp(56), dp(56), r = dp(if (solid) 14 else 16)))
            art.load(item.thumb, dp(56))
            addView(ctx.vbox {
                addView(ctx.text(item.title, Type.BodyLarge, s.onSurface, titleMaxLines) {
                    if (solid) typeface = Fonts.weight(500)
                }.themeBind { sch -> setTextColor(sch.onSurface) })
                val sub = ctx.hbox()
                if (ServicePolicy.shouldShowSourceChip()) {
                    val isSc = item is Playlist && SoundCloud.isPlaylist(item.browseId)
                    sub.addView(sourceChip(ctx, isSc), lp(WRAP, WRAP, r = dp(6)))
                }
                sub.addView(ctx.text(item.subtitle, Type.BodyMedium, s.onSurfaceVariant, titleMaxLines).themeBind { sch -> setTextColor(sch.onSurfaceVariant) }, lp(0, WRAP, 1f))
                addView(sub, lp(t = dp(2)))
            }, lp(0, WRAP, 1f))
            if (item !is Artist) addView(IconBtn(ctx, Ic.MORE, IconStyle.STANDARD, 48, 22).apply { setOnClickListener { host.more(item) } })
            else addView(View(ctx).themeBind { sch -> bgd = IconDrawable(Ic.CHEVRON_RIGHT, ColorMath.withAlpha(sch.onSurfaceVariant, if (AppTheme.isSolid()) 0.55f else 1f)) }, lp(dp(if (solid) 20 else 24), dp(if (solid) 20 else 24), r = dp(if (solid) 10 else 16)))
        }
        row.setOnClickListener { host.open(item) }
        row.setOnLongClickListener { host.more(item); true }
        Press.attach(row, if (ev) 0.985f else 0.97f)
        if (!ev && !solid) return row
        val leadIndentDp = if (solid) (mDp + 70) else 88
        val trailDp = if (solid) mDp else 16
        return ctx.vbox {
            addView(row, lp(MATCH, WRAP))
            addView(View(ctx).themeBind { sch -> setBackgroundColor(ColorMath.withAlpha(sch.outlineVariant, if (AppTheme.isEverything()) 0.82f else 0.42f)) }, lp(MATCH, maxOf(1, dp(0.55f)), l = dp(leadIndentDp), r = dp(trailDp)))
        }
    }

    /** Carousel card. Preserves strict artwork aspect ratio; supports exact pixel dimensions from HigLayout.computeCarouselMetrics. */
    fun card(ctx: Context, item: Item, host: ItemHost, widthDp: Int = 152, heightDp: Int = 152, widthPx: Int = 0, heightPx: Int = 0): View {
        val s = Theme.scheme
        val sol = AppTheme.isSolid()
        val ev = AppTheme.isEverything()
        val wPx = if (widthPx > 0) widthPx else dp(widthDp)
        val hPx = if (heightPx > 0) heightPx else dp(heightDp)
        val col = ctx.vbox {
            val art = ArtView(ctx).apply {
                radiusDp = when { ev -> 10f; sol -> 12f; else -> Shape.L }
                circle = item is Artist
                borderColor = when {
                    ev -> s.outlineVariant
                    sol && item !is Artist -> ColorMath.withAlpha(s.outlineVariant, 0.28f)
                    else -> 0
                }
                placeholderIcon = when (item) { is Artist -> Ic.ARTIST; is Album -> Ic.ALBUM; is Song -> Ic.NOTE; else -> Ic.QUEUE }
            }
            addView(art, lp(wPx, hPx))
            art.load(item.thumb, wPx)
            addView(ctx.text(item.title, Type.TitleSmall, s.onSurface, 2) { if (item is Artist) gravity = Gravity.CENTER_HORIZONTAL }.themeBind { sch -> setTextColor(sch.onSurface) }, lp(wPx, WRAP, t = dp(8)))
            val sub = if (item is Song) item.subtitle.ifEmpty { item.extra } else item.subtitle
            if (sub.isNotEmpty()) addView(ctx.text(sub, Type.BodySmall, s.onSurfaceVariant, 2) { if (item is Artist) gravity = Gravity.CENTER_HORIZONTAL }.themeBind { sch -> setTextColor(sch.onSurfaceVariant) }, lp(wPx, WRAP, t = dp(2)))
        }
        col.setOnClickListener { host.open(item) }
        col.setOnLongClickListener { host.more(item); true }
        Press.attach(col, if (ev) 0.97f else 0.95f)
        return col
    }

    /** Spotify-style colourful genre tile (monochrome modular hardware tile in Everything theme). */
    fun category(ctx: Context, c: Category, host: ItemHost): View {
        val ev = AppTheme.isEverything()
        val f = object : FrameLayout(ctx) {
            private val p = Paint(Paint.ANTI_ALIAS_FLAG)
            private val st = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = dpf(1f) }
            private val r = RectF()
            init { setWillNotDraw(false) }
            override fun onDraw(canvas: Canvas) {
                val s = Theme.scheme
                val evP = Theme.everythingAppP.coerceIn(0f, 1f)
                r.set(0f, 0f, width.toFloat(), height.toFloat())
                if (evP > 0.5f) {
                    val rad = dpf(12f)
                    p.color = s.surfaceContainer
                    canvas.drawRoundRect(r, rad, rad, p)
                    // Subtle 3x3 hardware dot matrix accent in bottom-right corner
                    p.color = ColorMath.withAlpha(s.onSurfaceVariant, 0.36f)
                    val step = dpf(7f); val dr = dpf(1.4f)
                    val bx = width - dpf(28f); val by = height - dpf(28f)
                    for (ry in 0..2) for (rx in 0..2) {
                        canvas.drawCircle(bx + rx * step, by + ry * step, dr, p)
                    }
                } else {
                    val rad = if (AppTheme.isSolid()) dpf(14f) else dpf(Shape.L)
                    p.color = ColorMath.blend(c.color, s.surfaceContainerHighest, if (AppTheme.isSolid()) 0.24f else 0.35f)
                    canvas.drawRoundRect(r, rad, rad, p)
                    canvas.save()
                    canvas.rotate(22f, width * 0.9f, height * 0.8f)
                    p.color = ColorMath.withAlpha(c.color, 0.9f)
                    r.set(width * 0.72f, height * 0.42f, width * 0.72f + dpf(56f), height * 0.42f + dpf(56f))
                    canvas.drawRoundRect(r, dpf(10f), dpf(10f), p)
                    canvas.restore()
                }
            }
        }
        f.themeBind { invalidate() }
        f.addView(ctx.text(c.title, Type.TitleMediumE, if (ev) Theme.scheme.onSurface else 0xFFFFFFFF.toInt(), 2).themeBind { sch ->
            setTextColor(if (AppTheme.isEverything()) sch.onSurface else 0xFFFFFFFF.toInt())
        }, flp(MATCH, WRAP, Gravity.TOP, dp(14), dp(12), dp(40)))
        f.setOnClickListener { host.open(c) }
        Press.attach(f, if (ev) 0.97f else 0.95f)
        return f
    }

    fun shelfTitle(
        ctx: Context,
        title: String,
        strap: String?,
        onMore: (() -> Unit)?,
        moreLabel: String? = null,
        season: SeasonStyle.Season? = null,
        compactTop: Boolean = false,
    ): View {
        val s = Theme.scheme
        val solid = AppTheme.isSolid()
        val ev = AppTheme.isEverything()
        val traits = if (solid) HigLayout.traitsOf(ctx) else null
        val mDp = traits?.marginDp ?: 16
        val topDp = when {
            compactTop -> 16
            solid -> if (traits?.isRegularHeight == true) 30 else 26
            ev -> 24
            else -> 28
        }
        val botDp = if (solid) 12 else 10
        val pal = season?.let { SeasonStyle.palette(it, s.dark) }
        return ctx.hbox(Gravity.CENTER_VERTICAL) {
            setPadding(dp(mDp), dp(topDp), dp(if (solid) (mDp - 4).coerceAtLeast(8) else if (ev) 12 else 8), dp(botDp))
            addView(ctx.vbox {
                if (pal != null) {
                    val badge = ctx.text(pal.season.jaLabel, Type.LabelSmall, pal.chipFg, 1) {
                        setPadding(dp(8), dp(2), dp(8), dp(2))
                        typeface = Fonts.weight(700)
                        if (App.sdk < 21) paint.isFakeBoldText = true
                        bgd = shape(pal.chipBg, Shape.FULL)
                    }.themeBind { sch ->
                        val p2 = SeasonStyle.palette(pal.season, sch.dark)
                        setTextColor(p2.chipFg)
                        bgd = shape(p2.chipBg, Shape.FULL)
                    }
                    addView(ctx.hbox(Gravity.CENTER_VERTICAL) {
                        addView(badge, lp(WRAP, WRAP, r = dp(8)))
                        if (!strap.isNullOrEmpty()) {
                            addView(ctx.text(strap, Type.LabelMedium, pal.subColor, 1).themeBind { sch ->
                                setTextColor(SeasonStyle.palette(pal.season, sch.dark).subColor)
                            })
                        }
                    }, lp(WRAP, WRAP, b = dp(4)))
                    addView(ctx.text(title, Type.HeadlineSmallE, pal.titleColor, 2).themeBind { sch ->
                        setTextColor(SeasonStyle.palette(pal.season, sch.dark).titleColor)
                    })
                } else {
                    if (!strap.isNullOrEmpty()) addView(ctx.text(strap, if (ev) Type.LabelMedium else Type.LabelLarge, s.onSurfaceVariant, 1).themeBind { sch -> setTextColor(sch.onSurfaceVariant) })
                    addView(ctx.text(title, Type.HeadlineSmallE, s.onSurface, 2).themeBind { sch -> setTextColor(sch.onSurface) })
                }
            }, lp(0, WRAP, 1f))
            if (onMore != null) {
                if (solid || pal != null) {
                    val accentCol = pal?.accent ?: s.primary
                    val moreBtn = ctx.hbox(Gravity.CENTER_VERTICAL) {
                        minimumHeight = dp(HigLayout.MIN_HIT_TARGET_DP)
                        setPadding(dp(10), dp(6), dp(6), dp(6))
                        addView(ctx.text(moreLabel ?: "すべて表示", Type.LabelLarge, accentCol, 1).themeBind { sch ->
                            setTextColor(pal?.let { SeasonStyle.palette(it.season, sch.dark).accent } ?: sch.primary)
                        })
                        if (moreLabel == null) {
                            addView(View(ctx).themeBind { sch ->
                                bgd = IconDrawable(Ic.CHEVRON_RIGHT, pal?.let { SeasonStyle.palette(it.season, sch.dark).accent } ?: sch.primary)
                            }, lp(dp(18), dp(18)))
                        }
                        setOnClickListener { onMore() }
                    }
                    Press.attach(moreBtn, 0.94f)
                    addView(moreBtn)
                } else {
                    addView(M3Button(ctx, moreLabel ?: "もっと見る", BtnStyle.OUTLINED, BtnSize.XS).apply { setOnClickListener { onMore() } })
                }
            }
        }
    }

    /** Pure page-snap target resolver for paged list shelves (e.g. 曲のミックス / Quick Picks, unit-tested on JVM). */
    fun resolvePagedSnapTarget(scrollX: Int, stepW: Int, pageCount: Int, startPage: Int, flingVelocityX: Int = 0): Int {
        if (pageCount <= 1 || stepW <= 0) return 0
        val dir = when {
            flingVelocityX > 220 -> 1
            flingVelocityX < -220 -> -1
            else -> 0
        }
        val base = ((scrollX + stepW / 2) / stepW).coerceIn(0, pageCount - 1)
        return (if (dir != 0) startPage + dir else base).coerceIn(0, pageCount - 1)
    }

    /** Horizontal page-snapping ScrollView for list-style song shelves (e.g. 曲のミックス / Quick Picks). */
    @SuppressLint("ViewConstructor")
    private class PagedListScroll(
        ctx: Context,
        private val stepW: Int,
        private val pageCount: Int,
        private val onProgress: (Float) -> Unit,
    ) : HorizontalScrollView(ctx) {
        private var startPage = 0
        private var didFling = false
        private var downX = 0f
        private var downY = 0f

        init {
            isHorizontalScrollBarEnabled = false
            clipToPadding = false
            overScrollMode = OVER_SCROLL_NEVER
        }

        override fun onInterceptTouchEvent(ev: android.view.MotionEvent): Boolean {
            if (ev.actionMasked == android.view.MotionEvent.ACTION_DOWN) {
                downX = ev.x; downY = ev.y; didFling = false
                startPage = if (stepW > 0) ((scrollX + stepW / 2) / stepW).coerceIn(0, (pageCount - 1).coerceAtLeast(0)) else 0
            } else if (ev.actionMasked == android.view.MotionEvent.ACTION_MOVE) {
                val dx = kotlin.math.abs(ev.x - downX); val dy = kotlin.math.abs(ev.y - downY)
                if (dx > dp(8) && dx > dy) parent?.requestDisallowInterceptTouchEvent(true)
            }
            return super.onInterceptTouchEvent(ev)
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(ev: android.view.MotionEvent): Boolean {
            val handled = super.onTouchEvent(ev)
            if (ev.actionMasked == android.view.MotionEvent.ACTION_UP || ev.actionMasked == android.view.MotionEvent.ACTION_CANCEL) {
                if (!didFling && stepW > 0 && pageCount > 1) {
                    val target = resolvePagedSnapTarget(scrollX, stepW, pageCount, startPage, 0)
                    smoothScrollTo(target * stepW, 0)
                }
            }
            return handled
        }

        override fun fling(velocityX: Int) {
            if (stepW <= 0 || pageCount <= 1) { super.fling(velocityX); return }
            didFling = true
            val target = resolvePagedSnapTarget(scrollX, stepW, pageCount, startPage, velocityX)
            smoothScrollTo(target * stepW, 0)
        }

        override fun onScrollChanged(l: Int, t: Int, oldl: Int, oldt: Int) {
            super.onScrollChanged(l, t, oldl, oldt)
            if (stepW > 0) onProgress(l.toFloat() / stepW.toFloat())
        }
    }

    @SuppressLint("ViewConstructor")
    private class ShelfPageDots(ctx: Context, private val count: Int, private val season: SeasonStyle.Season? = null) : View(ctx) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private var prog = 0f

        init { themeBind { invalidate() } }

        fun setProgress(p: Float) {
            val c = p.coerceIn(0f, (count - 1).coerceAtLeast(0).toFloat())
            if (kotlin.math.abs(c - prog) > 0.005f) { prog = c; invalidate() }
        }

        override fun onDraw(c: Canvas) {
            if (count <= 1) return
            val s = Theme.scheme
            val r = dpf(3.2f)
            val step = dpf(13f)
            val totalW = (count - 1) * step
            val startX = (width - totalW) / 2f
            val cy = height / 2f
            val active = season?.let { SeasonStyle.palette(it, s.dark).accent } ?: s.primary
            val inactive = ColorMath.withAlpha(s.onSurfaceVariant, 0.35f)
            for (i in 0 until count) {
                val focus = (1f - kotlin.math.abs(prog - i)).coerceIn(0f, 1f)
                paint.color = ColorMath.blend(inactive, active, focus)
                c.drawCircle(startX + i * step, cy, r * (1f + 0.14f * focus), paint)
            }
        }
    }

    /** One home / artist shelf: paged quick-picks grid for list-style song shelves, horizontal carousel otherwise. Set [radioOnSongClick] for personalized mixes. */
    fun shelf(
        ctx: Context,
        shelf: Shelf,
        host: ItemHost,
        screenW: Int,
        onMore: (() -> Unit)? = null,
        radioOnSongClick: Boolean = false,
        season: SeasonStyle.Season? = null,
        compactTop: Boolean = false,
    ): View {
        val solid = AppTheme.isSolid()
        val box = ctx.vbox()
        box.addView(shelfTitle(ctx, shelf.title, shelf.strapline, onMore, season = season, compactTop = compactTop))
        if (shelf.listStyle && shelf.items.firstOrNull() is Song && shelf.items.size > 2) {
            val songs = shelf.items.filterIsInstance<Song>()
            val chunks = songs.chunked(4)
            val pageCount = chunks.size
            val colW = if (solid) {
                val traits = HigLayout.traitsOf(ctx)
                if (traits.isRegularWidth) minOf((screenW * 0.47f).toInt(), dp(420)) else minOf((screenW * 0.90f).toInt(), dp(368))
            } else {
                if (screenW >= dp(600)) minOf((screenW * 0.48f).toInt(), dp(420)) else minOf((screenW * 0.88f).toInt(), dp(368))
            }
            var dots: ShelfPageDots? = null
            val pager = PagedListScroll(ctx, colW, pageCount) { p -> dots?.setProgress(p) }
            val row = ctx.hbox(Gravity.TOP)
            chunks.forEach { chunk ->
                val col = ctx.vbox()
                chunk.forEach { sg ->
                    val qArg = if (radioOnSongClick) null else songs
                    col.addView(song(ctx, sg, host, qArg, songs.indexOf(sg)), LinearLayout.LayoutParams(colW, WRAP))
                }
                row.addView(col)
            }
            val endPad = if (pageCount > 1) (screenW - colW).coerceAtLeast(dp(16)) else dp(16)
            pager.setPadding(0, 0, endPad, 0)
            pager.addView(row)
            box.addView(pager)
            if (pageCount > 1) {
                dots = ShelfPageDots(ctx, pageCount, season)
                box.addView(dots, lp(MATCH, dp(18), t = dp(4)))
            }
            return box
        }
        val hs = HorizontalScrollView(ctx).apply { isHorizontalScrollBarEnabled = false; clipToPadding = false }
        val row = ctx.hbox(Gravity.TOP)
        if (solid) {
            // HIG Layout ("Use consistent spacing", "Make partially hidden content look symmetrical", "Make it apparent when content is scrollable")
            val isVidShelf = shelf.items.firstOrNull()?.let { it is Song && it.isVideo } == true
            val baseMetrics = HigLayout.computeCarouselMetrics(screenW, Theme.density, isVideoCard = isVidShelf)
            hs.setPadding(baseMetrics.marginPx, 0, baseMetrics.marginPx, 0)
            val lastIdx = shelf.items.lastIndex
            shelf.items.forEachIndexed { idx, it ->
                val isVid = it is Song && it.isVideo
                val m = if (isVid == isVidShelf) baseMetrics else HigLayout.computeCarouselMetrics(screenW, Theme.density, isVideoCard = isVid)
                row.addView(
                    card(ctx, it, host, widthPx = m.cardWidthPx, heightPx = baseMetrics.cardHeightPx),
                    lp(WRAP, WRAP, r = if (idx < lastIdx) baseMetrics.gutterPx else 0)
                )
            }
        } else {
            hs.setPadding(dp(8), 0, dp(16), 0)
            shelf.items.forEach {
                val wDp = if (it is Song && it.isVideo) 264 else 152
                row.addView(card(ctx, it, host, wDp, 152), lp(WRAP, WRAP, l = dp(8), r = dp(4)))
            }
        }
        hs.addView(row)
        box.addView(hs)
        return box
    }

    fun empty(ctx: Context, icon: String, title: String, sub: String, action: String? = null, onAction: (() -> Unit)? = null): View {
        val s = Theme.scheme
        val ev = AppTheme.isEverything()
        val gr = AppTheme.isGraphite()
        return ctx.vbox(Gravity.CENTER_HORIZONTAL) {
            setPadding(dp(28), dp(28), dp(28), dp(36))
            val blob = FrameLayout(ctx).themeBind { sch ->
                bgd = when {
                    AppTheme.isEverything() -> shape(sch.surfaceContainer, Shape.FULL)
                    AppTheme.isGraphite() -> shape(sch.surfaceContainerHigh, 20f)
                    else -> shape(sch.secondaryContainer, Shape.XXL)
                }
            }
            blob.addView(View(ctx).themeBind { sch ->
                bgd = IconDrawable(icon, when {
                    AppTheme.isEverything() -> sch.onSurface
                    AppTheme.isGraphite() -> sch.primary
                    else -> sch.onSecondaryContainer
                })
            }, flp(dp(36), dp(36), Gravity.CENTER))
            addView(blob, lp(dp(80), dp(80), b = dp(18)))
            addView(ctx.text(title, Type.TitleLarge, s.onSurface) { gravity = Gravity.CENTER }.themeBind { sch -> setTextColor(sch.onSurface) })
            if (sub.isNotEmpty()) addView(ctx.text(sub, Type.BodyMedium, s.onSurfaceVariant) { gravity = Gravity.CENTER }.themeBind { sch -> setTextColor(sch.onSurfaceVariant) }, lp(t = dp(6)))
            if (action != null) addView(M3Button(ctx, action, BtnStyle.FILLED, BtnSize.M).apply { setOnClickListener { onAction?.invoke() } }, lp(WRAP, WRAP, t = dp(18)))
        }
    }

    fun loading(ctx: Context): View = FrameLayout(ctx).apply {
        addView(LoadingIndicator(ctx, 48), flp(WRAP, WRAP, Gravity.CENTER))
        minimumHeight = dp(160)
    }

    fun error(ctx: Context, msg: String, retry: () -> Unit): View =
        empty(ctx, Ic.INFO, "読み込めませんでした", msg, "再試行", retry)
}

/** Text that scrolls (marquee) – used for long titles in the player. */
@SuppressLint("ViewConstructor")
class Marquee(ctx: Context, t: Type, color: Int) : TextView(ctx) {
    init {
        type(t, color); setSingleLine(); ellipsize = TextUtils.TruncateAt.MARQUEE
        marqueeRepeatLimit = -1; isSelected = true; setHorizontallyScrolling(true)
    }
    override fun isFocused() = true
}

fun ViewGroup.clearAnd(block: ViewGroup.() -> Unit) { removeAllViews(); block() }
