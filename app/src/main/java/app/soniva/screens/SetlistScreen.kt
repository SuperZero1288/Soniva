package app.soniva.screens

import app.soniva.ui.bgd

import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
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
import app.soniva.ui.ColorMath
import app.soniva.ui.ConnectedGroup
import app.soniva.ui.Fonts
import app.soniva.ui.IconBtn
import app.soniva.ui.IconDrawable
import app.soniva.ui.IconStyle
import app.soniva.ui.Ic
import app.soniva.ui.ImageLoader
import app.soniva.ui.Insets
import app.soniva.ui.M3Button
import app.soniva.ui.M3Dialog
import app.soniva.ui.MATCH
import app.soniva.ui.Motion
import app.soniva.ui.Press
import app.soniva.ui.Rows
import app.soniva.ui.Shape
import app.soniva.ui.Theme
import app.soniva.ui.Type
import app.soniva.ui.WRAP
import app.soniva.ui.dp
import app.soniva.ui.dpf
import app.soniva.ui.flp
import app.soniva.ui.fmtTime
import app.soniva.ui.hbox
import app.soniva.ui.lp
import app.soniva.ui.shape
import app.soniva.ui.springs
import app.soniva.ui.text
import app.soniva.ui.vbox
import kotlin.math.roundToInt

/** User-crafted Setlist screen with Spotify-style per-transition Mix editor (Out point -> In point, curves, BPM sync, live preview). */
class SetlistScreen(main: MainActivity, val setlistId: String) : ScrollScreen(main) {
    private lateinit var body: LinearLayout
    private lateinit var backdrop: ImageView
    private var fadeView: View? = null
    private lateinit var pinBtn: IconBtn
    private var lastBackdropUrl: String? = null
    private var bpmResolvedIds = HashSet<String>()

    override fun build(): View {
        val s = Theme.scheme
        pinBtn = IconBtn(ctx, Ic.PIN, IconStyle.STANDARD, 44, 21).apply {
            setOnClickListener {
                val sl = SetlistStore.get(setlistId) ?: return@setOnClickListener
                val pinned = PinnedStore.toggle(PinnedItem.fromSetlist(sl))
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
        if (::body.isInitialized) render(animate = false)
    }

    private fun refreshPinIcon() {
        val s = Theme.scheme
        val pinned = PinnedStore.isPinned("sl:$setlistId")
        pinBtn.tint = if (pinned) s.primary else s.onSurfaceVariant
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
        val useHorizontalHero = if (sol) (!traits!!.isRegularHeight || traits.isRegularWidth) else land
        val rawW = main.root.width.takeIf { it > 0 } ?: main.resources.displayMetrics.widthPixels
        val availW = (rawW - Insets.left - Insets.right).coerceAtLeast(dp(280))
        val side = if (sol) app.soniva.ui.HigLayout.centeredGuideInsetPx(availW, Theme.density, app.soniva.ui.HigLayout.READABLE_MAX_WIDTH_DP)
        else if (land) ((availW - dp(780)) / 2).coerceAtLeast(0) else 0
        val mDp = traits?.marginDp ?: 16
        val coverRad = if (sol) 14f else Shape.XL
        body.setPadding(side, 0, side, 0)
        body.removeAllViews()
        body.addView(headerSpace())
        body.addView(View(ctx), lp(MATCH, dp(if (useHorizontalHero) 44 else 56)))

        val thumb = sl.thumb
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

        // Resolve BPMs in background for all tracks in the setlist so transition connectors display them
        sl.songs.forEach { sg ->
            if (BpmProvider.getCached(sg.videoId) == null && bpmResolvedIds.add(sg.videoId)) {
                BpmProvider.resolveAsync(sg) { res ->
                    if (res != null) App.ui { if (view?.isShown == true && ::body.isInitialized) render(animate = false) }
                }
            }
        }

        val activeMixCount = sl.transitions.values.count { it.enabled }
        val sub = "セットリスト • ${sl.songs.size}曲" + if (activeMixCount > 0) " • Mix ${activeMixCount}箇所" else ""

        val playBtn = M3Button(ctx, "Mix 再生", BtnStyle.FILLED, BtnSize.M, Ic.PLAY).apply {
            setPadding(dp(14), 0, dp(14), 0)
            setOnClickListener {
                if (sl.songs.isEmpty()) main.snack("先に曲を追加してください")
                else Player.playSetlist(sl, 0)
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

        if (useHorizontalHero) {
            val row = ctx.hbox(Gravity.CENTER_VERTICAL) {
                addView(makeCover(156), lp(dp(156), dp(156), r = dp(20)))
                addView(ctx.vbox {
                    addView(ctx.text(sl.title, Type.HeadlineMediumE, s.onSurface, 2))
                    addView(ctx.text(sub, Type.BodyMedium, s.onSurfaceVariant, 1), lp(t = dp(4)))
                    addView(btns, lp(t = dp(14)))
                }, lp(0, WRAP, 1f))
            }
            body.addView(row, lp(l = dp(mDp), r = dp(mDp), b = dp(14)))
        } else {
            val cov = makeCover(200)
            body.addView(cov, lp(dp(200), dp(200), gravity = Gravity.CENTER_HORIZONTAL, b = dp(16)))
            body.addView(ctx.text(sl.title, Type.HeadlineMediumE, s.onSurface, 2) { gravity = Gravity.CENTER }, lp(l = dp(24), r = dp(24)))
            body.addView(ctx.text(sub, Type.BodyMedium, s.onSurfaceVariant, 1) { gravity = Gravity.CENTER }, lp(l = dp(24), r = dp(24), t = dp(4)))
            body.addView(btns, lp(l = dp(mDp), r = dp(mDp), t = dp(16), b = dp(14)))
        }

        if (sl.songs.isEmpty()) {
            body.addView(
                Rows.empty(ctx, Ic.EQUALIZER, "セットリストが空です", "「曲を追加」から YouTube Music や SoundCloud の曲を入れて、曲間の Mix を自由に作り込めます", "曲を追加") {
                    showAddSongsSheet()
                }
            )
        } else {
            if (sl.songs.size >= 2) {
                fun toolChip(icon: String, label: String, accent: Boolean, onTap: () -> Unit): View = ctx.hbox(Gravity.CENTER_VERTICAL) {
                    val bg = if (accent) ColorMath.withAlpha(s.primaryContainer, 0.85f) else s.surfaceContainerHigh
                    val fg = if (accent) s.onPrimaryContainer else s.onSurface
                    bgd = shape(bg, Shape.FULL, if (accent) ColorMath.withAlpha(s.primary, 0.35f) else s.outlineVariant, 1f)
                    setPadding(dp(12), dp(7), dp(14), dp(7))
                    addView(View(ctx).apply { bgd = IconDrawable(icon, if (accent) s.primary else s.onSurfaceVariant, dp(16)) }, lp(dp(16), dp(16), r = dp(6)))
                    addView(ctx.text(label, Type.LabelMedium, fg, 1) {
                        typeface = Fonts.weight(600)
                        if (App.sdk < 21) paint.isFakeBoldText = true
                    })
                    setOnClickListener { onTap() }
                    Press.attach(this, 0.95f)
                }
                val tools = ctx.hbox(Gravity.CENTER_VERTICAL) {
                    addView(toolChip(Ic.SPARKLE, "Auto Mix 全曲適用", activeMixCount < sl.songs.lastIndex) {
                        val bpmMap = sl.songs.mapNotNull { sg -> BpmProvider.getCached(sg.videoId)?.bpm?.let { sg.videoId to it } }.toMap()
                        val updated = SetlistStore.save(sl.withAutoMixAll(bpmMap))
                        Player.updateActiveSetlist(updated)
                        render(animate = false)
                        main.snack("全曲に Auto Mix を設定しました")
                    }, lp(WRAP, WRAP, r = dp(8)))
                    addView(toolChip(Ic.SWAP, "BPM・キー順", false) {
                        val bpmMap = sl.songs.mapNotNull { sg -> BpmProvider.getCached(sg.videoId)?.bpm?.let { sg.videoId to it } }.toMap()
                        val keyMap = sl.songs.mapNotNull { sg -> BpmProvider.getCached(sg.videoId)?.key?.takeIf { it.isNotEmpty() }?.let { sg.videoId to it } }.toMap()
                        if (bpmMap.size < 2) {
                            main.snack("BPM を解析中です。少し待ってからお試しください")
                            return@toolChip
                        }
                        val updated = SetlistStore.save(sl.sortedForMix(bpmMap, keyMap))
                        Player.updateActiveSetlist(updated)
                        render(animate = false)
                        main.snack("BPM とキー相性順に並び替えました")
                    }, lp(WRAP, WRAP))
                }
                body.addView(tools, lp(MATCH, WRAP, l = dp(16), r = dp(16), b = dp(10)))
            }
            sl.songs.forEachIndexed { idx, song ->
                body.addView(buildTrackRow(sl, song, idx))
                if (idx < sl.songs.lastIndex) {
                    body.addView(buildTransitionConnector(sl, idx, song, sl.songs[idx + 1]))
                }
            }
            body.addView(
                ctx.text("曲と曲の間のバーをタップすると、Spotify の Mix と同じように波形ドラッグ・小節数・Volume / EQ / Effects を編集できます。", Type.BodySmall, s.onSurfaceVariant),
                lp(l = dp(20), r = dp(20), t = dp(14), b = dp(8))
            )
        }

        if (animate) {
            body.alpha = 0f
            body.springs.alpha.snapTo(0f)
            body.springs.alpha.animateTo(1f, Motion.effectsSlow)
        }
    }

    private fun buildTrackRow(sl: Setlist, song: Song, idx: Int): View {
        val s = Theme.scheme
        val playing = Player.current?.videoId == song.videoId && Player.activeSetlistId == sl.id
        val bpm = BpmProvider.getCached(song.videoId)
        val cam = CamelotKey.toCamelot(bpm?.key)
        val isSc = SoundCloud.isTrack(song.videoId)
        return ctx.hbox(Gravity.CENTER_VERTICAL) {
            setPadding(dp(14), dp(8), dp(6), dp(8))
            if (playing) bgd = shape(ColorMath.withAlpha(s.primary, 0.14f), Shape.L)
            addView(ctx.text("${idx + 1}", Type.LabelLarge, if (playing) s.primary else s.onSurfaceVariant, 1) {
                gravity = Gravity.CENTER
            }, lp(dp(22), WRAP, r = dp(8)))
            val art = ArtView(ctx).apply { radiusDp = Shape.S; placeholderIcon = Ic.NOTE }
            addView(art, lp(dp(48), dp(48), r = dp(12)))
            art.load(song.thumb, dp(96))
            addView(ctx.vbox {
                addView(ctx.text(song.title, Type.TitleSmall, if (playing) s.primary else s.onSurface, 1))
                val artistStr = song.artistText.ifEmpty { if (isSc) "SoundCloud" else "YouTube Music" }
                addView(ctx.text(artistStr, Type.BodySmall, s.onSurfaceVariant, 1), lp(t = dp(1)))
            }, lp(0, WRAP, 1f, r = dp(8)))

            // Spotify Mix right-hand DJ metadata column: "130 bpm" on top, color-coded Camelot badge + duration below
            addView(ctx.vbox {
                gravity = Gravity.END
                if (bpm != null) {
                    addView(ctx.text("${bpm.bpm.roundToInt()} bpm", Type.LabelMedium, s.onSurface, 1) {
                        typeface = Fonts.weight(600)
                        if (App.sdk < 21) paint.isFakeBoldText = true
                    }, lp(WRAP, WRAP, gravity = Gravity.END, b = dp(2)))
                }
                addView(ctx.hbox(Gravity.CENTER_VERTICAL) {
                    if (cam.isNotEmpty()) {
                        addView(ctx.text(cam, Type.LabelSmall, 0xFF121212.toInt(), 1) {
                            bgd = shape(CamelotKey.badgeColor(cam), 4f)
                            typeface = Fonts.weight(700)
                            if (App.sdk < 21) paint.isFakeBoldText = true
                            setPadding(dp(5), dp(1), dp(5), dp(1))
                        }, lp(WRAP, WRAP, r = dp(5)))
                    }
                    if (song.durationSec > 0) {
                        addView(ctx.text(fmtTime(song.durationSec * 1000L), Type.BodySmall, s.onSurfaceVariant, 1))
                    }
                }, lp(WRAP, WRAP, gravity = Gravity.END))
            }, lp(WRAP, WRAP, r = dp(2)))

            addView(IconBtn(ctx, Ic.MORE, IconStyle.STANDARD, 36, 19).apply {
                tint = s.onSurfaceVariant
                setOnClickListener { showTrackMenu(sl, song, idx) }
            })
            setOnClickListener { Player.playSetlist(sl, idx) }
            setOnLongClickListener { showTrackMenu(sl, song, idx); true }
            Press.attach(this, 0.98f)
        }
    }

    private fun buildTransitionConnector(sl: Setlist, idx: Int, songA: Song, songB: Song): View {
        val s = Theme.scheme
        val tr = sl.transitions[idx]
        val active = tr != null && tr.enabled
        val resA = BpmProvider.getCached(songA.videoId)
        val resB = BpmProvider.getCached(songB.videoId)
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
        val iconPath = if (active && tr!!.preset == MixPreset.AUTO) Ic.SPARKLE else Ic.EQUALIZER

        return ctx.hbox(Gravity.CENTER_VERTICAL) {
            setPadding(dp(24), dp(2), dp(16), dp(2))
            addView(View(ctx).apply {
                bgd = shape(if (active) s.primary else ColorMath.withAlpha(s.outlineVariant, 0.65f), 2f)
            }, lp(dp(2), dp(32), r = dp(14)))

            val pill = ctx.hbox(Gravity.CENTER_VERTICAL) {
                val bgCol = if (active) ColorMath.withAlpha(s.primaryContainer, 0.72f) else s.surfaceContainerHigh
                val fgCol = if (active) s.onPrimaryContainer else s.onSurfaceVariant
                bgd = shape(bgCol, Shape.M)
                setPadding(dp(11), dp(6), dp(9), dp(6))
                addView(View(ctx).apply { bgd = IconDrawable(iconPath, if (active) s.primary else s.onSurfaceVariant, dp(15)) }, lp(dp(15), dp(15), r = dp(7)))
                addView(ctx.text(label, Type.LabelMedium, fgCol, 1) {
                    if (active) {
                        typeface = Fonts.weight(700)
                        if (App.sdk < 21) paint.isFakeBoldText = true
                    }
                }, lp(0, WRAP, 1f))
                if (matchTag.isNotEmpty()) {
                    addView(ctx.text(matchTag, Type.LabelSmall, if (active) s.primary else s.onSurfaceVariant, 1), lp(WRAP, WRAP, l = dp(8), r = dp(2)))
                }
                addView(View(ctx).apply { bgd = IconDrawable(Ic.CHEVRON_RIGHT, fgCol, dp(15)) }, lp(dp(15), dp(15), l = dp(2)))
                setOnClickListener { showMixEditor(idx, songA, songB) }
            }
            Press.attach(pill, 0.96f)
            addView(pill, lp(0, WRAP, 1f))
        }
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
        if (idx > 0) item(Ic.UP, "ひとつ上へ移動") {
            val updated = SetlistStore.save(sl.withSongMoved(idx, idx - 1))
            Player.updateActiveSetlist(updated)
            render(animate = false)
        }
        if (idx < sl.songs.lastIndex) item(Ic.DOWN, "ひとつ下へ移動") {
            val updated = SetlistStore.save(sl.withSongMoved(idx, idx + 1))
            Player.updateActiveSetlist(updated)
            render(animate = false)
        }
        if (idx < sl.songs.lastIndex) item(Ic.EQUALIZER, "次の曲との Mix を編集") {
            showMixEditor(idx, song, sl.songs[idx + 1])
        }
        item(Ic.DELETE, "セットリストから削除") {
            val updated = SetlistStore.save(sl.withSongRemoved(idx))
            Player.updateActiveSetlist(updated)
            main.notifyPlaylistsChanged()
            render(animate = false)
        }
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
                    render(animate = false)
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
        val searchBox = ctx.hbox(Gravity.CENTER_VERTICAL)
        val queryIn = M3Dialog.input(ctx, "曲名・アーティストを検索", false)
        val searchGo = M3Button(ctx, "検索", BtnStyle.TONAL, BtnSize.S, Ic.SEARCH).apply { setPadding(dp(12), 0, dp(12), 0) }
        searchBox.addView(queryIn, lp(0, WRAP, 1f, r = dp(8)))
        searchBox.addView(searchGo, lp(WRAP, dp(44)))

        fun addSongRow(sg: Song): View = ctx.hbox(Gravity.CENTER_VERTICAL) {
            bgd = shape(s.surfaceContainer, Shape.L)
            setPadding(dp(10), dp(8), dp(12), dp(8))
            val art = ArtView(ctx).apply { radiusDp = Shape.S; placeholderIcon = Ic.NOTE }
            addView(art, lp(dp(42), dp(42), r = dp(10)))
            art.load(sg.thumb, dp(84))
            addView(ctx.vbox {
                addView(ctx.text(sg.title, Type.TitleSmall, s.onSurface, 1))
                val src = if (SoundCloud.isTrack(sg.videoId)) "SoundCloud" else "YTM"
                addView(ctx.text("${sg.artistText} • $src", Type.BodySmall, s.onSurfaceVariant, 1))
            }, lp(0, WRAP, 1f))
            val badge = View(ctx).apply { bgd = IconDrawable(Ic.ADD, s.primary, dp(22)) }
            addView(badge, lp(dp(22), dp(22), l = dp(8)))
            setOnClickListener {
                val updated = SetlistStore.addSong(setlistId, sg)
                if (updated != null) {
                    badge.bgd = IconDrawable(Ic.CHECK, s.primary, dp(22))
                    PinnedStore.syncSetlistMeta(updated)
                    main.notifyPlaylistsChanged()
                    render(animate = false)
                    main.snack("「${sg.title}」を追加しました")
                }
            }
            Press.attach(this, 0.97f)
        }

        fun runSearch() {
            val q = queryIn.text.toString().trim()
            if (q.isEmpty()) return
            listBox.removeAllViews()
            listBox.addView(Rows.loading(ctx))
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
                listBox.removeAllViews()
                val songs = r.getOrNull().orEmpty()
                if (songs.isEmpty()) listBox.addView(ctx.text("曲が見つかりませんでした", Type.BodyMedium, s.onSurfaceVariant), lp(l = dp(8), t = dp(12), b = dp(12)))
                else songs.forEach { listBox.addView(addSongRow(it), lp(MATCH, WRAP, b = dp(6))) }
            }
        }
        searchGo.setOnClickListener { runSearch() }
        queryIn.imeOptions = EditorInfo.IME_ACTION_SEARCH
        queryIn.setOnEditorActionListener { _, id, _ -> if (id == EditorInfo.IME_ACTION_SEARCH) { runSearch(); true } else false }

        fun showSourceTab(tab: Int) {
            searchBox.visibility = if (tab == 0) View.VISIBLE else View.GONE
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

        col.addView(ConnectedGroup(ctx, listOf("検索" to null, "履歴" to null, "キュー" to null), 1) { showSourceTab(it) }, lp(MATCH, WRAP, b = dp(10)))
        col.addView(searchBox, lp(MATCH, WRAP, b = dp(8)))
        col.addView(listBox, lp(MATCH, WRAP))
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
        if (::body.isInitialized) render(animate = false)
    }
}
