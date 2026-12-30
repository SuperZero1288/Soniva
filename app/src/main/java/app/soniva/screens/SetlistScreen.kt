package app.soniva.screens

import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewTreeObserver
import android.view.inputmethod.EditorInfo
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import app.soniva.App
import app.soniva.MainActivity
import app.soniva.ServicePolicy
import app.soniva.model.CamelotKey
import app.soniva.model.MixPreset
import app.soniva.model.MixStyle
import app.soniva.model.MixTempo
import app.soniva.model.PinnedItem
import app.soniva.model.PinnedStore
import app.soniva.model.Setlist
import app.soniva.model.SetlistStore
import app.soniva.model.Song
import app.soniva.net.BpmProvider
import app.soniva.net.SoundCloud
import app.soniva.net.YTM
import app.soniva.player.History
import app.soniva.player.Player
import app.soniva.ui.ArtView
import app.soniva.ui.Blur
import app.soniva.ui.BtnSize
import app.soniva.ui.BtnStyle
import app.soniva.ui.Collapsible
import app.soniva.ui.ColorMath
import app.soniva.ui.ConnectedGroup
import app.soniva.ui.Fonts
import app.soniva.ui.Ic
import app.soniva.ui.IconBtn
import app.soniva.ui.IconDrawable
import app.soniva.ui.IconStyle
import app.soniva.ui.ImageLoader
import app.soniva.ui.Insets
import app.soniva.ui.M3Button
import app.soniva.ui.M3Dialog
import app.soniva.ui.MATCH
import app.soniva.ui.Motion
import app.soniva.ui.Press
import app.soniva.ui.Reveal
import app.soniva.ui.Rows
import app.soniva.ui.Shape
import app.soniva.ui.SmoothHeightBox
import app.soniva.ui.Spring
import app.soniva.ui.Theme
import app.soniva.ui.Type
import app.soniva.ui.WRAP
import app.soniva.ui.bgd
import app.soniva.ui.dp
import app.soniva.ui.dpf
import app.soniva.ui.fadeVisible
import app.soniva.ui.flp
import app.soniva.ui.fmtTime
import app.soniva.ui.hbox
import app.soniva.ui.lp
import app.soniva.ui.shape
import app.soniva.ui.springs
import app.soniva.ui.text
import app.soniva.ui.vbox
import kotlin.math.abs
import kotlin.math.roundToInt

/** User-crafted Setlist screen with Spotify-style per-transition Mix editor (Out point -> In point, curves, BPM sync, live preview). */
class SetlistScreen(main: MainActivity, val setlistId: String) : ScrollScreen(main) {
    private lateinit var body: LinearLayout
    private lateinit var backdrop: ImageView
    private var fadeView: View? = null
    private lateinit var pinBtn: IconBtn
    private var lastBackdropUrl: String? = null
    private val bpmResolvedIds = HashSet<String>()

    private var heroTitleTv: TextView? = null
    private var heroSubTv: TextView? = null
    private var autoMixChipRoot: LinearLayout? = null
    private var autoMixChipIcon: View? = null
    private var autoMixChipLabel: TextView? = null
    private var tracksBox: LinearLayout? = null
    private val trackBindings = ArrayList<TrackRowBinding>()
    private val connectorBindings = ArrayList<ConnectorBinding>()
    private var renderedSongSignature: List<String> = emptyList()
    private var renderedHeroHorizontal: Boolean? = null
    private var removingInFlight = false

    private inner class TrackRowBinding(
        val song: Song,
        var idx: Int,
        val key: String,
        val root: LinearLayout,
        val indexTv: TextView,
        val titleTv: TextView,
        val bpmTv: TextView,
        val camelotTv: TextView,
    ) {
        private val rowBg = GradientDrawable().apply { cornerRadius = dpf(Shape.L) }
        private var playingTarget = false
        private var playingP = 0f
        private val playingSpring = Spring(0f, Motion.effectsDefault) { v ->
            playingP = v.coerceIn(0f, 1f)
            applyPlayingVisuals()
        }
        private var hadBpm = false
        private var hadCam = false

        init {
            root.tag = key
            root.bgd = rowBg
        }

        private fun applyPlayingVisuals() {
            val s = Theme.scheme
            rowBg.setColor(ColorMath.withAlpha(s.primary, 0.14f * playingP))
            indexTv.setTextColor(ColorMath.blend(s.onSurfaceVariant, s.primary, playingP))
            titleTv.setTextColor(ColorMath.blend(s.onSurface, s.primary, playingP))
        }

        fun bind(sl: Setlist, newIdx: Int, animate: Boolean) {
            idx = newIdx
            indexTv.text = "${newIdx + 1}"
            root.setOnClickListener {
                val cur = SetlistStore.get(setlistId) ?: sl
                Player.playSetlist(cur, idx)
            }
            root.setOnLongClickListener {
                val cur = SetlistStore.get(setlistId) ?: sl
                cur.songs.getOrNull(idx)?.let { sg -> showTrackMenu(cur, sg, idx) }
                true
            }

            val isPlaying = Player.current?.videoId == song.videoId && Player.activeSetlistId == sl.id
            val target = if (isPlaying) 1f else 0f
            if (!animate && playingTarget == isPlaying) {
                playingSpring.snapTo(target)
                playingP = target
                applyPlayingVisuals()
            } else if (playingTarget != isPlaying) {
                playingTarget = isPlaying
                if (animate) playingSpring.animateTo(target, Motion.effectsDefault)
                else {
                    playingSpring.snapTo(target)
                    playingP = target
                    applyPlayingVisuals()
                }
            } else {
                applyPlayingVisuals()
            }

            val bpm = BpmProvider.getCached(song.videoId)
            val cam = CamelotKey.toCamelot(bpm?.key)
            if (bpm != null) {
                bpmTv.text = "${bpm.bpm.roundToInt()} bpm"
                bpmTv.setTextColor(Theme.scheme.onSurface)
                if (!hadBpm) {
                    hadBpm = true
                    if (animate) {
                        bpmTv.visibility = View.VISIBLE
                        bpmTv.alpha = 0f
                        bpmTv.springs.alpha.snapTo(0f)
                        bpmTv.springs.scale.snapTo(0.86f)
                        bpmTv.springs.alpha.animateTo(1f, Motion.effectsDefault)
                        bpmTv.springs.scale.animateTo(1f, Motion.spatialFast)
                    } else {
                        bpmTv.visibility = View.VISIBLE
                        bpmTv.alpha = 1f
                    }
                }
            } else {
                hadBpm = false
                bpmTv.visibility = View.GONE
            }

            if (cam.isNotEmpty()) {
                camelotTv.text = cam
                camelotTv.bgd = shape(CamelotKey.badgeColor(cam), 4f)
                if (!hadCam) {
                    hadCam = true
                    if (animate) {
                        camelotTv.visibility = View.VISIBLE
                        camelotTv.alpha = 0f
                        camelotTv.springs.alpha.snapTo(0f)
                        camelotTv.springs.scale.snapTo(0.82f)
                        camelotTv.springs.alpha.animateTo(1f, Motion.effectsDefault)
                        camelotTv.springs.scale.animateTo(1f, Motion.spatialFast)
                    } else {
                        camelotTv.visibility = View.VISIBLE
                        camelotTv.alpha = 1f
                    }
                }
            } else {
                hadCam = false
                camelotTv.visibility = View.GONE
            }
        }
    }

    private inner class ConnectorBinding(
        var idx: Int,
        var songA: Song,
        var songB: Song,
        var key: String,
        val root: LinearLayout,
        val stem: View,
        val pill: LinearLayout,
        val iconView: View,
        val labelTv: TextView,
        val matchTv: TextView,
        val chevView: View,
    ) {
        private val stemBg = GradientDrawable().apply { cornerRadius = dpf(2f) }
        private val pillBg = GradientDrawable().apply { cornerRadius = dpf(Shape.M) }
        private var activeTarget = false
        private var activeP = 0f
        private var iconPath = Ic.EQUALIZER
        private var hadMatch = false
        private val activeSpring = Spring(0f, Motion.spatialDefault) { v ->
            activeP = v.coerceIn(0f, 1f)
            applyVisuals()
        }

        init {
            root.tag = key
            stem.bgd = stemBg
            pill.bgd = pillBg
        }

        private fun applyVisuals() {
            val s = Theme.scheme
            val stemIdle = ColorMath.withAlpha(s.outlineVariant, 0.65f)
            stemBg.setColor(ColorMath.blend(stemIdle, s.primary, activeP))
            val pillActiveCol = ColorMath.withAlpha(s.primaryContainer, 0.72f)
            pillBg.setColor(ColorMath.blend(s.surfaceContainerHigh, pillActiveCol, activeP))
            val fg = ColorMath.blend(s.onSurfaceVariant, s.onPrimaryContainer, activeP)
            val icCol = ColorMath.blend(s.onSurfaceVariant, s.primary, activeP)
            labelTv.setTextColor(fg)
            matchTv.setTextColor(icCol)
            iconView.bgd = IconDrawable(iconPath, icCol, dp(15))
            chevView.bgd = IconDrawable(Ic.CHEVRON_RIGHT, fg, dp(15))
        }

        fun bind(sl: Setlist, newIdx: Int, a: Song, b: Song, newKey: String, animate: Boolean) {
            idx = newIdx
            songA = a
            songB = b
            key = newKey
            root.tag = newKey
            val tr = sl.transitions[newIdx]
            val active = tr != null && tr.enabled
            val resA = BpmProvider.getCached(a.videoId)
            val resB = BpmProvider.getCached(b.videoId)
            val compat = CamelotKey.compatibility(resA?.key, resB?.key)

            val label = if (active) {
                val barStr = if (tr!!.curve == MixStyle.CUT) "Slam" else if (tr.bars == 1) "1 bar" else "${tr.bars} bars"
                val outStr = if (tr.outStartMs >= 0L) fmtTime(tr.outStartMs) else "末尾"
                val inStr = fmtTime(tr.inStartMs)
                val spdTag = if (tr.effectiveTempoMode() == MixTempo.CUSTOM_SPEED || tr.effectiveTempoMode() == MixTempo.DIRECT_BPM) {
                    " • ${MixTempo.shortLabel(tr.effectiveTempoMode(), tr.outSpeed, tr.inSpeed)}"
                } else ""
                if (tr.preset == MixPreset.AUTO && tr.outStartMs < 0L && tr.inStartMs == 0L) "Auto • $barStr$spdTag"
                else "${MixPreset.label(tr.preset)} • $barStr$spdTag ($outStr → $inStr)"
            } else {
                "Mix を設定"
            }
            val matchTag = when {
                compat != null && compat.level >= 2 -> "相性◎"
                resA != null && resB != null -> "${resA.bpm.roundToInt()} → ${resB.bpm.roundToInt()}"
                else -> ""
            }
            iconPath = if (active && tr!!.preset == MixPreset.AUTO) Ic.SPARKLE else Ic.EQUALIZER
            val prevLabel = labelTv.text?.toString().orEmpty()
            labelTv.text = label
            labelTv.typeface = Fonts.weight(if (active) 700 else 500)
            if (App.sdk < 21) labelTv.paint.isFakeBoldText = active

            if (matchTag.isNotEmpty()) {
                matchTv.text = matchTag
                if (!hadMatch) {
                    hadMatch = true
                    if (animate) matchTv.fadeVisible(true) else { matchTv.visibility = View.VISIBLE; matchTv.alpha = 1f }
                }
            } else {
                hadMatch = false
                matchTv.visibility = View.GONE
            }

            pill.setOnClickListener { showMixEditor(idx, songA, songB) }

            val target = if (active) 1f else 0f
            if (activeTarget != active) {
                activeTarget = active
                if (animate) {
                    pill.springs.scale.snapTo(0.96f)
                    pill.springs.scale.animateTo(1f, Motion.spatialFast)
                    activeSpring.animateTo(target, Motion.spatialDefault)
                } else {
                    activeSpring.snapTo(target)
                    activeP = target
                    applyVisuals()
                }
            } else {
                if (animate && prevLabel.isNotEmpty() && prevLabel != label) {
                    pill.springs.scale.snapTo(0.97f)
                    pill.springs.scale.animateTo(1f, Motion.spatialFast)
                }
                if (!activeSpring.isRunning) {
                    activeP = target
                    applyVisuals()
                }
            }
        }
    }

    override fun build(): View {
        val s = Theme.scheme
        pinBtn = IconBtn(ctx, Ic.PIN, IconStyle.STANDARD, 44, 21).apply {
            setOnClickListener {
                val sl = SetlistStore.get(setlistId) ?: return@setOnClickListener
                val pinned = PinnedStore.toggle(PinnedItem.fromSetlist(sl))
                springs.scale.snapTo(0.80f)
                springs.scale.animateTo(1f, Motion.spatialFast)
                refreshPinIcon()
                main.notifyPinnedChanged()
                main.snack(if (pinned) "ホームにピン留めしました" else "ピン留めを解除しました")
            }
        }
        val moreBtn = IconBtn(ctx, Ic.MORE, IconStyle.STANDARD, 44).apply {
            tint = s.onSurface
            setOnClickListener { SetlistStore.get(setlistId)?.let { showSetlistMenu(it) } }
        }
        val initialTitle = SetlistStore.get(setlistId)?.title ?: "セットリスト"
        val f = scaffold(initialTitle, true, listOf(pinBtn, moreBtn))
        barThreshold = dp(220)

        val backBox = FrameLayout(ctx)
        backdrop = ImageView(ctx).apply { scaleType = ImageView.ScaleType.CENTER_CROP; alpha = 0f }
        val fade = View(ctx).apply {
            bgd = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(ColorMath.withAlpha(s.surface, 0.25f), ColorMath.withAlpha(s.surface, 0.72f), s.surface)
            )
        }
        fadeView = fade
        backBox.addView(backdrop, flp(MATCH, MATCH))
        backBox.addView(fade, flp(MATCH, MATCH))
        f.addView(backBox, 0, flp(MATCH, dp(380)))

        body = ctx.vbox()
        column.addView(body)
        val oldScroll = scroll.onScroll
        scroll.onScroll = { y -> oldScroll?.invoke(y); backBox.translationY = -y * 0.5f }
        render(animate = true)
        return f
    }

    override fun onShown() {
        if (::body.isInitialized) syncOrRender(animateChanges = true)
    }

    private fun refreshPinIcon() {
        val s = Theme.scheme
        val pinned = PinnedStore.isPinned("sl:$setlistId")
        pinBtn.tint = if (pinned) s.primary else s.onSurfaceVariant
    }

    private fun computeSongKeys(songs: List<Song>): List<String> {
        val counts = HashMap<String, Int>(songs.size)
        return songs.map { sg ->
            val c = (counts[sg.videoId] ?: 0) + 1
            counts[sg.videoId] = c
            "t:$c:${sg.videoId}"
        }
    }

    private fun computeConnectorKey(keyA: String, keyB: String): String = "c:$keyA->$keyB"

    private fun formatSubtitle(sl: Setlist): String {
        val activeMixCount = sl.transitions.values.count { it.enabled }
        return "セットリスト • ${sl.songs.size}曲" + if (activeMixCount > 0) " • Mix ${activeMixCount}箇所" else ""
    }

    private fun refreshAutoMixChipStyle(sl: Setlist) {
        val chip = autoMixChipRoot ?: return
        val s = Theme.scheme
        val activeMixCount = sl.transitions.values.count { it.enabled }
        val accent = sl.songs.size >= 2 && activeMixCount < sl.songs.lastIndex
        val bg = if (accent) ColorMath.withAlpha(s.primaryContainer, 0.85f) else s.surfaceContainerHigh
        val fg = if (accent) s.onPrimaryContainer else s.onSurface
        chip.bgd = shape(bg, Shape.FULL, if (accent) ColorMath.withAlpha(s.primary, 0.35f) else s.outlineVariant, 1f)
        autoMixChipIcon?.bgd = IconDrawable(Ic.SPARKLE, if (accent) s.primary else s.onSurfaceVariant, dp(16))
        autoMixChipLabel?.setTextColor(fg)
    }

    private fun resolveMissingBpms(sl: Setlist) {
        sl.songs.forEach { sg ->
            if (BpmProvider.getCached(sg.videoId) == null && bpmResolvedIds.add(sg.videoId)) {
                BpmProvider.resolveAsync(sg) { res ->
                    if (res != null) {
                        App.ui {
                            if (view?.isShown == true && ::body.isInitialized) {
                                syncOrRender(animateChanges = true)
                            }
                        }
                    }
                }
            }
        }
    }

    /** Updates live metadata, active-track highlight, BPM/Camelot badges, and Mix connectors in-place without rebuilding views. */
    private fun syncOrRender(animateChanges: Boolean) {
        val sl = SetlistStore.get(setlistId)
        if (sl == null) {
            main.pop()
            return
        }
        val useHoriz = computeUseHorizontalHero()
        val sig = computeSongKeys(sl.songs)
        val tb = tracksBox
        if (tb == null || renderedHeroHorizontal != useHoriz || sig != renderedSongSignature || trackBindings.size != sl.songs.size) {
            render(animate = false)
            return
        }
        PinnedStore.syncSetlistMeta(sl)
        refreshPinIcon()
        topTitle.text = sl.title
        heroTitleTv?.text = sl.title
        heroSubTv?.text = formatSubtitle(sl)
        refreshAutoMixChipStyle(sl)
        resolveMissingBpms(sl)
        maybeLoadBackdrop(sl.thumb)

        for (i in sl.songs.indices) {
            trackBindings[i].bind(sl, i, animate = animateChanges)
        }
        for (i in 0 until (sl.songs.size - 1)) {
            connectorBindings.getOrNull(i)?.bind(
                sl = sl,
                newIdx = i,
                a = sl.songs[i],
                b = sl.songs[i + 1],
                newKey = computeConnectorKey(sig[i], sig[i + 1]),
                animate = animateChanges,
            )
        }
    }

    private fun computeUseHorizontalHero(): Boolean {
        val sol = app.soniva.AppTheme.isSolid()
        val traits = if (sol) app.soniva.ui.HigLayout.traitsOf(ctx, main.root) else null
        return if (sol) (!traits!!.isRegularHeight || traits.isRegularWidth) else main.isLandscape
    }

    private fun maybeLoadBackdrop(thumb: String?) {
        if (thumb != null && thumb != lastBackdropUrl) {
            lastBackdropUrl = thumb
            ImageLoader.get(ImageLoader.sized(thumb, 300), 300) { b ->
                if (b != null) App.bg({ Blur.backdrop(b, 64, 5) }) { r ->
                    r.getOrNull()?.let { bmp ->
                        backdrop.setImageBitmap(bmp)
                        backdrop.springs.alpha.animateTo(1f, Motion.effectsSlow)
                    }
                }
            }
        }
    }

    private fun captureTrackBoxTops(): Map<String, Int> {
        val tb = tracksBox ?: return emptyMap()
        val map = HashMap<String, Int>(tb.childCount)
        for (i in 0 until tb.childCount) {
            val ch = tb.getChildAt(i)
            val k = ch.tag as? String ?: continue
            map[k] = ch.top
        }
        return map
    }

    /** Rebuilds only [tracksBox] and optionally runs FLIP position springs or tail-addition entrance springs. */
    private fun rebuildTracksSection(
        sl: Setlist,
        flipOldTops: Map<String, Int>? = null,
        movedKey: String? = null,
        addedKey: String? = null,
        cascadeAll: Boolean = false,
    ) {
        val tb = tracksBox
        if (tb == null || sl.songs.isEmpty() || (renderedSongSignature.size < 2) != (sl.songs.size < 2)) {
            render(animate = false)
            return
        }
        PinnedStore.syncSetlistMeta(sl)
        refreshPinIcon()
        topTitle.text = sl.title
        heroTitleTv?.text = sl.title
        heroSubTv?.text = formatSubtitle(sl)
        refreshAutoMixChipStyle(sl)
        resolveMissingBpms(sl)
        maybeLoadBackdrop(sl.thumb)

        val keys = computeSongKeys(sl.songs)
        renderedSongSignature = keys
        trackBindings.clear()
        connectorBindings.clear()
        tb.removeAllViews()

        var addedConnView: View? = null
        var addedRowView: View? = null

        sl.songs.forEachIndexed { idx, song ->
            val key = keys[idx]
            val rb = createTrackRowBinding(sl, song, idx, key)
            trackBindings.add(rb)
            tb.addView(rb.root)
            if (key == addedKey) addedRowView = rb.root
            if (idx < sl.songs.lastIndex) {
                val cKey = computeConnectorKey(keys[idx], keys[idx + 1])
                val cb = createConnectorBinding(sl, idx, song, sl.songs[idx + 1], cKey)
                connectorBindings.add(cb)
                tb.addView(cb.root)
                if (keys[idx + 1] == addedKey) addedConnView = cb.root
            }
        }

        if (cascadeAll) {
            Reveal.cascade(tb, maxStaggerItems = 12, stepDelayMs = 24L)
        } else if (!flipOldTops.isNullOrEmpty()) {
            tb.viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
                override fun onPreDraw(): Boolean {
                    tb.viewTreeObserver.removeOnPreDrawListener(this)
                    for (i in 0 until tb.childCount) {
                        val ch = tb.getChildAt(i)
                        val k = ch.tag as? String
                        val oldTop = if (k != null) flipOldTops[k] else null
                        if (oldTop != null) {
                            val dy = (oldTop - ch.top).toFloat()
                            if (abs(dy) > 0.5f) {
                                ch.springs.ty.snapTo(dy)
                                ch.springs.ty.animateTo(0f, Motion.liquid)
                            }
                            if (k == movedKey) {
                                ch.springs.scale.snapTo(1.024f)
                                ch.springs.scale.animateTo(1f, Motion.spatialDefault)
                            }
                        } else {
                            ch.alpha = 0f
                            ch.springs.alpha.snapTo(0f)
                            ch.springs.scale.snapTo(0.95f)
                            ch.springs.alpha.animateTo(1f, Motion.effectsDefault)
                            ch.springs.scale.animateTo(1f, Motion.spatialDefault)
                        }
                    }
                    return true
                }
            })
        } else if (addedRowView != null) {
            listOfNotNull(addedConnView, addedRowView).forEachIndexed { step, v ->
                v.alpha = 0f
                v.springs.alpha.snapTo(0f)
                v.springs.ty.snapTo(dpf(16f))
                v.springs.scale.snapTo(0.97f)
                v.postDelayed({
                    v.springs.alpha.animateTo(1f, Motion.effectsDefault)
                    v.springs.ty.animateTo(0f, Motion.spatialDefault)
                    v.springs.scale.animateTo(1f, Motion.spatialDefault)
                }, step * 28L)
            }
        }
    }

    private fun render(animate: Boolean) {
        val sl = SetlistStore.get(setlistId)
        if (sl == null) {
            main.pop()
            return
        }
        PinnedStore.syncSetlistMeta(sl)
        refreshPinIcon()
        topTitle.text = sl.title
        val s = Theme.scheme
        val sol = app.soniva.AppTheme.isSolid()
        val traits = if (sol) app.soniva.ui.HigLayout.traitsOf(ctx, main.root) else null
        val land = main.isLandscape
        val useHorizontalHero = computeUseHorizontalHero()
        renderedHeroHorizontal = useHorizontalHero
        val rawW = main.root.width.takeIf { it > 0 } ?: main.resources.displayMetrics.widthPixels
        val availW = (rawW - Insets.left - Insets.right).coerceAtLeast(dp(280))
        val side = if (sol) app.soniva.ui.HigLayout.centeredGuideInsetPx(availW, Theme.density, app.soniva.ui.HigLayout.READABLE_MAX_WIDTH_DP)
        else if (land) ((availW - dp(780)) / 2).coerceAtLeast(0) else 0
        val mDp = traits?.marginDp ?: 16
        val coverRad = if (sol) 14f else Shape.XL
        body.setPadding(side, 0, side, 0)
        body.removeAllViews()
        heroTitleTv = null
        heroSubTv = null
        autoMixChipRoot = null
        autoMixChipIcon = null
        autoMixChipLabel = null
        tracksBox = null
        trackBindings.clear()
        connectorBindings.clear()

        body.addView(headerSpace())
        body.addView(View(ctx), lp(MATCH, dp(if (useHorizontalHero) 44 else 56)))

        val thumb = sl.thumb
        maybeLoadBackdrop(thumb)
        resolveMissingBpms(sl)

        val sub = formatSubtitle(sl)

        val playBtn = M3Button(ctx, "Mix 再生", BtnStyle.FILLED, BtnSize.M, Ic.PLAY).apply {
            setPadding(dp(14), 0, dp(14), 0)
            setOnClickListener {
                val cur = SetlistStore.get(setlistId) ?: sl
                if (cur.songs.isEmpty()) main.snack("先に曲を追加してください")
                else Player.playSetlist(cur, 0)
            }
        }
        val addBtn = M3Button(ctx, "曲を追加", BtnStyle.TONAL, BtnSize.M, Ic.ADD).apply {
            setPadding(dp(14), 0, dp(14), 0)
            setOnClickListener { showAddSongsSheet() }
        }
        val btnGap = dp(if (sol) 6 else 4)
        val btns = ctx.hbox(Gravity.CENTER) {
            addView(playBtn, lp(0, dp(if (sol) 48 else 50), 1f, r = btnGap))
            addView(addBtn, lp(0, dp(if (sol) 48 else 50), 1f, l = btnGap))
        }

        fun makeCover(szDp: Int): View = if (thumb != null) {
            ArtView(ctx).apply {
                radiusDp = coverRad
                borderColor = if (sol) ColorMath.withAlpha(s.outlineVariant, 0.28f) else 0
                placeholderIcon = Ic.EQUALIZER
            }.also { it.load(thumb, dp(szDp * 2)) }
        } else {
            FrameLayout(ctx).apply {
                bgd = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(s.primaryContainer, s.tertiaryContainer)).apply { cornerRadius = dpf(coverRad) }
                addView(View(ctx).apply { bgd = IconDrawable(Ic.EQUALIZER, s.onPrimaryContainer, dp(52)) }, flp(dp(56), dp(56), Gravity.CENTER))
            }
        }

        val heroView: View = if (useHorizontalHero) {
            ctx.hbox(Gravity.CENTER_VERTICAL) {
                addView(makeCover(156), lp(dp(156), dp(156), r = dp(20)))
                addView(ctx.vbox {
                    val tTv = ctx.text(sl.title, Type.HeadlineMediumE, s.onSurface, 2)
                    val sTv = ctx.text(sub, Type.BodyMedium, s.onSurfaceVariant, 1)
                    heroTitleTv = tTv; heroSubTv = sTv
                    addView(tTv)
                    addView(sTv, lp(t = dp(4)))
                    addView(btns, lp(t = dp(14)))
                }, lp(0, WRAP, 1f))
            }.also { body.addView(it, lp(l = dp(mDp), r = dp(mDp), b = dp(14))) }
        } else {
            ctx.vbox {
                val cov = makeCover(200)
                val tTv = ctx.text(sl.title, Type.HeadlineMediumE, s.onSurface, 2) { gravity = Gravity.CENTER }
                val sTv = ctx.text(sub, Type.BodyMedium, s.onSurfaceVariant, 1) { gravity = Gravity.CENTER }
                heroTitleTv = tTv; heroSubTv = sTv
                addView(cov, lp(dp(200), dp(200), gravity = Gravity.CENTER_HORIZONTAL, b = dp(16)))
                addView(tTv, lp(MATCH, WRAP, l = dp(24), r = dp(24)))
                addView(sTv, lp(MATCH, WRAP, l = dp(24), r = dp(24), t = dp(4)))
                addView(btns, lp(MATCH, WRAP, l = dp(mDp), r = dp(mDp), t = dp(16)))
            }.also { body.addView(it, lp(MATCH, WRAP, b = dp(14))) }
        }

        if (sl.songs.isEmpty()) {
            renderedSongSignature = emptyList()
            val emptyV = Rows.empty(ctx, Ic.EQUALIZER, "セットリストが空です", "「曲を追加」から YouTube Music や SoundCloud の曲を入れて、曲間の Mix を自由に作り込めます", "曲を追加") {
                showAddSongsSheet()
            }
            body.addView(emptyV)
            if (animate) Reveal.topDown(emptyV)
        } else {
            if (sl.songs.size >= 2) {
                val autoIc = View(ctx)
                val autoLbl = ctx.text("Auto Mix 全曲適用", Type.LabelMedium, s.onSurface, 1) {
                    typeface = Fonts.weight(600)
                    if (App.sdk < 21) paint.isFakeBoldText = true
                }
                val autoChip = ctx.hbox(Gravity.CENTER_VERTICAL) {
                    setPadding(dp(12), dp(7), dp(14), dp(7))
                    addView(autoIc, lp(dp(16), dp(16), r = dp(6)))
                    addView(autoLbl)
                    setOnClickListener {
                        val cur = SetlistStore.get(setlistId) ?: return@setOnClickListener
                        val bpmMap = cur.songs.mapNotNull { sg -> BpmProvider.getCached(sg.videoId)?.bpm?.let { sg.videoId to it } }.toMap()
                        val updated = SetlistStore.save(cur.withAutoMixAll(bpmMap))
                        Player.updateActiveSetlist(updated)
                        springs.scale.snapTo(0.93f)
                        springs.scale.animateTo(1f, Motion.spatialFast)
                        syncOrRender(animateChanges = true)
                        main.snack("全曲に Auto Mix を設定しました")
                    }
                    Press.attach(this, 0.95f)
                }
                autoMixChipRoot = autoChip
                autoMixChipIcon = autoIc
                autoMixChipLabel = autoLbl
                refreshAutoMixChipStyle(sl)

                val sortChip = ctx.hbox(Gravity.CENTER_VERTICAL) {
                    bgd = shape(s.surfaceContainerHigh, Shape.FULL, s.outlineVariant, 1f)
                    setPadding(dp(12), dp(7), dp(14), dp(7))
                    addView(View(ctx).apply { bgd = IconDrawable(Ic.SWAP, s.onSurfaceVariant, dp(16)) }, lp(dp(16), dp(16), r = dp(6)))
                    addView(ctx.text("BPM・キー順", Type.LabelMedium, s.onSurface, 1) {
                        typeface = Fonts.weight(600)
                        if (App.sdk < 21) paint.isFakeBoldText = true
                    })
                    setOnClickListener {
                        val cur = SetlistStore.get(setlistId) ?: return@setOnClickListener
                        val bpmMap = cur.songs.mapNotNull { sg -> BpmProvider.getCached(sg.videoId)?.bpm?.let { sg.videoId to it } }.toMap()
                        val keyMap = cur.songs.mapNotNull { sg -> BpmProvider.getCached(sg.videoId)?.key?.takeIf { it.isNotEmpty() }?.let { sg.videoId to it } }.toMap()
                        if (bpmMap.size < 2) {
                            main.snack("BPM を解析中です。少し待ってからお試しください")
                            return@setOnClickListener
                        }
                        val oldTops = captureTrackBoxTops()
                        val updated = SetlistStore.save(cur.sortedForMix(bpmMap, keyMap))
                        Player.updateActiveSetlist(updated)
                        rebuildTracksSection(updated, flipOldTops = oldTops)
                        main.snack("BPM とキー相性順に並び替えました")
                    }
                    Press.attach(this, 0.95f)
                }
                val tools = ctx.hbox(Gravity.CENTER_VERTICAL) {
                    addView(autoChip, lp(WRAP, WRAP, r = dp(8)))
                    addView(sortChip, lp(WRAP, WRAP))
                }
                body.addView(tools, lp(MATCH, WRAP, l = dp(16), r = dp(16), b = dp(10)))
            }

            val tb = ctx.vbox().apply { clipChildren = false; clipToPadding = false }
            tracksBox = tb
            val keys = computeSongKeys(sl.songs)
            renderedSongSignature = keys
            sl.songs.forEachIndexed { idx, song ->
                val rb = createTrackRowBinding(sl, song, idx, keys[idx])
                trackBindings.add(rb)
                tb.addView(rb.root)
                if (idx < sl.songs.lastIndex) {
                    val cKey = computeConnectorKey(keys[idx], keys[idx + 1])
                    val cb = createConnectorBinding(sl, idx, song, sl.songs[idx + 1], cKey)
                    connectorBindings.add(cb)
                    tb.addView(cb.root)
                }
            }
            body.addView(tb, lp(MATCH, WRAP))
            body.addView(
                ctx.text("曲と曲の間のバーをタップすると、Spotify の Mix と同じように波形ドラッグ・小節数・Volume / EQ / Effects を編集できます。", Type.BodySmall, s.onSurfaceVariant),
                lp(l = dp(20), r = dp(20), t = dp(14), b = dp(8))
            )

            if (animate) {
                Reveal.topDown(heroView)
                Reveal.cascade(tb, maxStaggerItems = 12, stepDelayMs = 24L)
                return
            }
        }

        if (animate) {
            Reveal.topDown(heroView)
        }
    }

    private fun createTrackRowBinding(sl: Setlist, song: Song, idx: Int, key: String): TrackRowBinding {
        val s = Theme.scheme
        val isSc = SoundCloud.isTrack(song.videoId)
        val indexTv = ctx.text("${idx + 1}", Type.LabelLarge, s.onSurfaceVariant, 1) { gravity = Gravity.CENTER }
        val titleTv = ctx.text(song.title, Type.TitleSmall, s.onSurface, 1)
        val bpmTv = ctx.text("", Type.LabelMedium, s.onSurface, 1) {
            typeface = Fonts.weight(600)
            if (App.sdk < 21) paint.isFakeBoldText = true
            visibility = View.GONE
        }
        val camelotTv = ctx.text("", Type.LabelSmall, 0xFF121212.toInt(), 1) {
            typeface = Fonts.weight(700)
            if (App.sdk < 21) paint.isFakeBoldText = true
            setPadding(dp(5), dp(1), dp(5), dp(1))
            visibility = View.GONE
        }

        lateinit var binding: TrackRowBinding
        val row = ctx.hbox(Gravity.CENTER_VERTICAL) {
            setPadding(dp(14), dp(8), dp(6), dp(8))
            addView(indexTv, lp(dp(22), WRAP, r = dp(8)))
            val art = ArtView(ctx).apply { radiusDp = Shape.S; placeholderIcon = Ic.NOTE }
            addView(art, lp(dp(48), dp(48), r = dp(12)))
            art.load(song.thumb, dp(96))
            addView(ctx.vbox {
                addView(titleTv)
                val artistStr = song.artistText.ifEmpty { if (isSc) "SoundCloud" else "YouTube Music" }
                addView(ctx.text(artistStr, Type.BodySmall, s.onSurfaceVariant, 1), lp(t = dp(1)))
            }, lp(0, WRAP, 1f, r = dp(8)))

            addView(ctx.vbox {
                gravity = Gravity.END
                addView(bpmTv, lp(WRAP, WRAP, gravity = Gravity.END, b = dp(2)))
                addView(ctx.hbox(Gravity.CENTER_VERTICAL) {
                    addView(camelotTv, lp(WRAP, WRAP, r = dp(5)))
                    if (song.durationSec > 0) {
                        addView(ctx.text(fmtTime(song.durationSec * 1000L), Type.BodySmall, s.onSurfaceVariant, 1))
                    }
                }, lp(WRAP, WRAP, gravity = Gravity.END))
            }, lp(WRAP, WRAP, r = dp(2)))

            addView(IconBtn(ctx, Ic.MORE, IconStyle.STANDARD, 36, 19).apply {
                tint = s.onSurfaceVariant
                setOnClickListener {
                    val cur = SetlistStore.get(setlistId) ?: sl
                    val i = binding.idx
                    cur.songs.getOrNull(i)?.let { sg -> showTrackMenu(cur, sg, i) }
                }
            })
            Press.attach(this, 0.98f)
        }
        binding = TrackRowBinding(song, idx, key, row, indexTv, titleTv, bpmTv, camelotTv)
        binding.bind(sl, idx, animate = false)
        return binding
    }

    private fun createConnectorBinding(sl: Setlist, idx: Int, songA: Song, songB: Song, key: String): ConnectorBinding {
        val s = Theme.scheme
        val stem = View(ctx)
        val iconView = View(ctx)
        val labelTv = ctx.text("", Type.LabelMedium, s.onSurfaceVariant, 1)
        val matchTv = ctx.text("", Type.LabelSmall, s.onSurfaceVariant, 1).apply { visibility = View.GONE }
        val chevView = View(ctx)
        val pill = ctx.hbox(Gravity.CENTER_VERTICAL) {
            setPadding(dp(11), dp(6), dp(9), dp(6))
            addView(iconView, lp(dp(15), dp(15), r = dp(7)))
            addView(labelTv, lp(0, WRAP, 1f))
            addView(matchTv, lp(WRAP, WRAP, l = dp(8), r = dp(2)))
            addView(chevView, lp(dp(15), dp(15), l = dp(2)))
        }
        Press.attach(pill, 0.96f)
        val root = ctx.hbox(Gravity.CENTER_VERTICAL) {
            setPadding(dp(24), dp(2), dp(16), dp(2))
            addView(stem, lp(dp(2), dp(32), r = dp(14)))
            addView(pill, lp(0, WRAP, 1f))
        }
        val binding = ConnectorBinding(idx, songA, songB, key, root, stem, pill, iconView, labelTv, matchTv, chevView)
        binding.bind(sl, idx, songA, songB, key, animate = false)
        return binding
    }

    private fun moveTrackAnimated(fromIdx: Int, toIdx: Int) {
        val cur = SetlistStore.get(setlistId) ?: return
        if (fromIdx !in cur.songs.indices || toIdx !in cur.songs.indices) return
        val movedKey = renderedSongSignature.getOrNull(fromIdx)
        val oldTops = captureTrackBoxTops()
        val updated = SetlistStore.save(cur.withSongMoved(fromIdx, toIdx))
        Player.updateActiveSetlist(updated)
        rebuildTracksSection(updated, flipOldTops = oldTops, movedKey = movedKey)
    }

    private fun removeTrackAnimated(removeIdx: Int) {
        if (removingInFlight) return
        val cur = SetlistStore.get(setlistId) ?: return
        if (removeIdx !in cur.songs.indices) return
        val rowBinding = trackBindings.getOrNull(removeIdx)
        if (rowBinding == null || tracksBox == null) {
            val updated = SetlistStore.save(cur.withSongRemoved(removeIdx))
            Player.updateActiveSetlist(updated)
            main.notifyPlaylistsChanged()
            render(animate = false)
            return
        }
        removingInFlight = true
        val connToFade = connectorBindings.getOrNull(if (removeIdx < connectorBindings.size) removeIdx else removeIdx - 1)
        listOfNotNull(rowBinding.root, connToFade?.root).forEach { v ->
            v.springs.tx.animateTo(dpf(28f), Motion.spatialFast)
            v.springs.scale.animateTo(0.95f, Motion.spatialFast)
            v.springs.alpha.animateTo(0f, Motion.effectsFast)
        }
        rowBinding.root.postDelayed({
            removingInFlight = false
            val latest = SetlistStore.get(setlistId) ?: return@postDelayed
            if (removeIdx !in latest.songs.indices) {
                render(animate = false)
                return@postDelayed
            }
            val oldTops = captureTrackBoxTops()
            val updated = SetlistStore.save(latest.withSongRemoved(removeIdx))
            Player.updateActiveSetlist(updated)
            main.notifyPlaylistsChanged()
            main.notifyPinnedChanged()
            if (updated.songs.isEmpty() || (latest.songs.size >= 2 && updated.songs.size < 2)) {
                render(animate = true)
            } else {
                rebuildTracksSection(updated, flipOldTops = oldTops)
            }
        }, 145L)
    }

    private fun showTrackMenu(sl: Setlist, song: Song, idx: Int) {
        val col = ctx.vbox()
        var dlg: M3Dialog? = null
        fun item(icon: String, label: String, onTap: () -> Unit) {
            val row = ctx.hbox(Gravity.CENTER_VERTICAL) {
                setPadding(dp(12), dp(13), dp(12), dp(13))
                addView(View(ctx).apply { bgd = IconDrawable(icon, Theme.scheme.onSurfaceVariant) }, lp(dp(22), dp(22), r = dp(16)))
                addView(ctx.text(label, Type.BodyLarge, Theme.scheme.onSurface))
                setOnClickListener { dlg?.dismiss(); onTap() }
            }
            Press.attach(row, 0.97f)
            col.addView(row)
        }
        item(Ic.PLAY, "この曲から Mix 再生") { Player.playSetlist(sl, idx) }
        if (idx > 0) item(Ic.UP, "ひとつ上へ移動") { moveTrackAnimated(idx, idx - 1) }
        if (idx < sl.songs.lastIndex) item(Ic.DOWN, "ひとつ下へ移動") { moveTrackAnimated(idx, idx + 1) }
        if (idx < sl.songs.lastIndex) item(Ic.EQUALIZER, "次の曲との Mix を編集") {
            showMixEditor(idx, song, sl.songs[idx + 1])
        }
        item(Ic.DELETE, "セットリストから削除") { removeTrackAnimated(idx) }
        dlg = M3Dialog(ctx).asBottomSheet().title(song.title).view(col)
            .button("閉じる") { it.dismiss() }.show()
    }

    private fun showSetlistMenu(sl: Setlist) {
        val col = ctx.vbox()
        var dlg: M3Dialog? = null
        fun item(icon: String, label: String, tint: Int = Theme.scheme.onSurfaceVariant, onTap: () -> Unit) {
            val row = ctx.hbox(Gravity.CENTER_VERTICAL) {
                setPadding(dp(12), dp(13), dp(12), dp(13))
                addView(View(ctx).apply { bgd = IconDrawable(icon, tint) }, lp(dp(22), dp(22), r = dp(16)))
                addView(ctx.text(label, Type.BodyLarge, if (tint == Theme.scheme.error) tint else Theme.scheme.onSurface))
                setOnClickListener { dlg?.dismiss(); onTap() }
            }
            Press.attach(row, 0.97f)
            col.addView(row)
        }
        val pinned = PinnedStore.isPinned("sl:${sl.id}")
        item(Ic.PIN, if (pinned) "ホームのピン留めを解除" else "ホームにピン留め") {
            val now = PinnedStore.toggle(PinnedItem.fromSetlist(sl))
            refreshPinIcon()
            main.notifyPinnedChanged()
            main.snack(if (now) "ホームにピン留めしました" else "ピン留めを解除しました")
        }
        item(Ic.ADD, "曲を追加") { showAddSongsSheet() }
        item(Ic.SETTINGS, "名前を変更") {
            val inp = M3Dialog.input(ctx, "セットリスト名", false).apply { setText(sl.title) }
            M3Dialog(ctx).asBottomSheet().title("セットリスト名を変更").view(inp)
                .button("キャンセル") { it.dismiss() }
                .button("保存", true) { d ->
                    val name = inp.text.toString().trim()
                    if (name.isEmpty()) return@button
                    d.dismiss()
                    val updated = SetlistStore.save(sl.copy(title = name))
                    PinnedStore.syncSetlistMeta(updated)
                    main.notifyPlaylistsChanged()
                    main.notifyPinnedChanged()
                    syncOrRender(animateChanges = true)
                }.show()
        }
        item(Ic.DELETE, "セットリストを削除", Theme.scheme.error) {
            main.confirmDeletePlaylistDouble(sl.title, isSetlist = true) {
                SetlistStore.delete(sl.id)
                PinnedStore.unpin("sl:${sl.id}")
                main.notifyPlaylistsChanged()
                main.notifyPinnedChanged()
                main.snack("「${sl.title}」を削除しました")
                main.pop()
            }
        }
        dlg = M3Dialog(ctx).asBottomSheet().title(sl.title).view(col)
            .button("閉じる") { it.dismiss() }.show()
    }

    private fun showMixEditor(pairIdx: Int, songA: Song, songB: Song) {
        main.push(MixEditorScreen(main, setlistId, pairIdx, songA, songB))
    }

    // ======================================================================= ADD SONGS SHEET

    private fun showAddSongsSheet() {
        val s = Theme.scheme
        val col = ctx.vbox()
        val listBox = ctx.vbox()
        val smoothListWrap = SmoothHeightBox(ctx).apply { addView(listBox, flp(MATCH, WRAP)) }
        val searchBox = ctx.hbox(Gravity.CENTER_VERTICAL).apply { setPadding(0, 0, 0, dp(8)) }
        val queryIn = M3Dialog.input(ctx, "曲名・アーティストを検索", false)
        val searchGo = M3Button(ctx, "検索", BtnStyle.TONAL, BtnSize.S, Ic.SEARCH).apply { setPadding(dp(12), 0, dp(12), 0) }
        searchBox.addView(queryIn, lp(0, WRAP, 1f, r = dp(8)))
        searchBox.addView(searchGo, lp(WRAP, dp(44)))
        val searchCollapse = Collapsible(ctx, searchBox, initiallyExpanded = false)

        fun addSongRow(sg: Song): View = ctx.hbox(Gravity.CENTER_VERTICAL) {
            bgd = shape(s.surfaceContainer, Shape.L)
            setPadding(dp(10), dp(8), dp(12), dp(8))
            val art = ArtView(ctx).apply { radiusDp = Shape.S; placeholderIcon = Ic.NOTE }
            addView(art, lp(dp(42), dp(42), r = dp(10)))
            art.load(sg.thumb, dp(84))
            addView(ctx.vbox {
                addView(ctx.text(sg.title, Type.TitleSmall, s.onSurface, 1))
                val src = when {
                    app.soniva.player.LocalMusic.isLocal(sg.videoId) -> "ローカル"
                    SoundCloud.isTrack(sg.videoId) -> "SoundCloud"
                    else -> "YTM"
                }
                addView(ctx.text("${sg.artistText} • $src", Type.BodySmall, s.onSurfaceVariant, 1))
            }, lp(0, WRAP, 1f))
            val badge = View(ctx).apply { bgd = IconDrawable(Ic.ADD, s.primary, dp(22)) }
            addView(badge, lp(dp(22), dp(22), l = dp(8)))
            setOnClickListener {
                val updated = SetlistStore.addSong(setlistId, sg)
                if (updated != null) {
                    badge.bgd = IconDrawable(Ic.CHECK, s.primary, dp(22))
                    badge.springs.scale.snapTo(0.62f)
                    badge.springs.scale.animateTo(1f, Motion.spatialFast)
                    PinnedStore.syncSetlistMeta(updated)
                    Player.updateActiveSetlist(updated)
                    main.notifyPlaylistsChanged()
                    main.notifyPinnedChanged()
                    val newKeys = computeSongKeys(updated.songs)
                    rebuildTracksSection(updated, addedKey = newKeys.lastOrNull())
                    main.snack("「${sg.title}」を追加しました")
                }
            }
            Press.attach(this, 0.97f)
        }

        fun runSearch() {
            val q = queryIn.text.toString().trim()
            if (q.isEmpty()) return
            smoothListWrap.transitionContent {
                listBox.removeAllViews()
                listBox.addView(Rows.loading(ctx))
            }
            val svc = ServicePolicy.effectiveBrowseService()
            val localOn = ServicePolicy.localEnabled()
            App.bg({
                val out = ArrayList<Song>()
                if (localOn && (svc == ServicePolicy.SVC_LOCAL || svc == -1)) {
                    val ql = q.lowercase()
                    try {
                        out.addAll(app.soniva.player.LocalMusic.scanDeviceSongs(ctx).filter {
                            it.title.lowercase().contains(ql) || it.artistText.lowercase().contains(ql) || it.album?.name?.lowercase()?.contains(ql) == true
                        }.take(16))
                    } catch (_: Throwable) { }
                }
                if (svc == ServicePolicy.SVC_YTM || svc == -1) {
                    try { out.addAll(YTM.search(q, "EgWKAQIIAWoKEAkQChAFEAMQBA==").items.filterIsInstance<Song>().take(12)) } catch (_: Throwable) { }
                }
                if (svc == ServicePolicy.SVC_SC || svc == -1) {
                    try { out.addAll(SoundCloud.searchTracks(q, 8)) } catch (_: Throwable) { }
                }
                out
            }) { r ->
                val songs = r.getOrNull().orEmpty()
                smoothListWrap.transitionContent {
                    listBox.removeAllViews()
                    if (songs.isEmpty()) listBox.addView(ctx.text("曲が見つかりませんでした", Type.BodyMedium, s.onSurfaceVariant), lp(l = dp(8), t = dp(12), b = dp(12)))
                    else songs.forEach { listBox.addView(addSongRow(it), lp(MATCH, WRAP, b = dp(6))) }
                }
                if (songs.isNotEmpty()) Reveal.cascade(listBox, maxStaggerItems = 8, stepDelayMs = 22L)
            }
        }
        searchGo.setOnClickListener { runSearch() }
        queryIn.imeOptions = EditorInfo.IME_ACTION_SEARCH
        queryIn.setOnEditorActionListener { _, id, _ -> if (id == EditorInfo.IME_ACTION_SEARCH) { runSearch(); true } else false }

        var firstTabInit = true
        fun showSourceTab(tab: Int) {
            searchCollapse.setExpanded(tab == 0, animate = !firstTabInit)
            val populate = {
                listBox.removeAllViews()
                when (tab) {
                    0 -> listBox.addView(ctx.text("曲名を入力して検索すると、YTM・SoundCloud の曲を自由にセットリストへ追加できます。", Type.BodySmall, s.onSurfaceVariant), lp(l = dp(6), t = dp(8), b = dp(8)))
                    1 -> {
                        val h = History.list().take(25)
                        if (h.isEmpty()) listBox.addView(ctx.text("再生履歴がありません", Type.BodyMedium, s.onSurfaceVariant), lp(l = dp(8), t = dp(12), b = dp(12)))
                        else h.forEach { listBox.addView(addSongRow(it), lp(MATCH, WRAP, b = dp(6))) }
                    }
                    else -> {
                        val q = Player.queue.take(25)
                        if (q.isEmpty()) listBox.addView(ctx.text("再生中のキューが空です", Type.BodyMedium, s.onSurfaceVariant), lp(l = dp(8), t = dp(12), b = dp(12)))
                        else q.forEach { listBox.addView(addSongRow(it), lp(MATCH, WRAP, b = dp(6))) }
                    }
                }
            }
            if (firstTabInit) {
                populate()
                firstTabInit = false
            } else {
                smoothListWrap.transitionContent { populate() }
            }
            if (listBox.childCount > 1) Reveal.cascade(listBox, maxStaggerItems = 8, stepDelayMs = 20L)
        }

        col.addView(ConnectedGroup(ctx, listOf("検索" to null, "履歴" to null, "キュー" to null), 1) { showSourceTab(it) }, lp(MATCH, WRAP, b = dp(10)))
        col.addView(searchCollapse, lp(MATCH, 0))
        col.addView(smoothListWrap, lp(MATCH, WRAP))
        showSourceTab(1)

        M3Dialog(ctx).asBottomSheet().title("セットリストに曲を追加").view(col)
            .button("完了", true) { it.dismiss() }.show()
    }

    override fun onOrientationChanged(landscape: Boolean) {
        super.onOrientationChanged(landscape)
        if (::body.isInitialized) { render(animate = false); animateOrientationSettle(body) }
    }

    override fun onThemeChanged() {
        super.onThemeChanged()
        val s = Theme.scheme
        fadeView?.bgd = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(ColorMath.withAlpha(s.surface, 0.25f), ColorMath.withAlpha(s.surface, 0.72f), s.surface)
        )
        if (::body.isInitialized) render(animate = false)
    }

    override fun onPlayerChanged() {
        if (::body.isInitialized && !removingInFlight) syncOrRender(animateChanges = true)
    }
}
