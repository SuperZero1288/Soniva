package app.soniva.desktop

import app.soniva.Prefs
import app.soniva.SonivaRuntime
import app.soniva.model.Album
import app.soniva.model.Artist
import app.soniva.model.Chip
import app.soniva.model.HomePage
import app.soniva.model.Item
import app.soniva.model.Playlist
import app.soniva.model.Ref
import app.soniva.model.Shelf
import app.soniva.model.Song
import app.soniva.net.TvAuth
import app.soniva.net.YTM
import app.soniva.net.arr
import app.soniva.net.obj
import app.soniva.net.objs
import app.soniva.net.runsText
import app.soniva.net.str
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/**
 * Personalized YouTube Music Home & Speed Dial builder for YouTube TV OAuth logins.
 *
 * `WEB_REMIX` (`FEmusic_home`) rejects TV OAuth Bearer tokens and falls back to guest charts.
 * When signed in via TV OAuth without a `SAPISID` cookie, this object queries the user's
 * authenticated `TVHTML5` endpoints (`FEtopics_music`, `FEmusic_mixed_for_you`, `VLLM`,
 * `FEmusic_history`/`FEhistory`, `FElibrary`) and seeds `YTM.next`/`YTM.related` from the
 * user's own tracks so Speed Dial and Home are personalized even on a clean install.
 */
object DesktopTvHome {
    data class TvAuthHomeResult(
        val chips: List<Chip>,
        val speedDialSongs: List<Song>,
        val shelves: List<Shelf>,
    )

    private val GENERIC_CHART_PATTERNS = listOf(
        "人気ランキング",
        "トップ 20",
        "トップ20",
        "トップ 100",
        "トップ100",
        "お住まいの地域",
        "急上昇",
        "charts",
        "top music videos",
        "trending",
    )

    private val LISTEN_AGAIN_PATTERNS = listOf(
        "もう一度聴く",
        "最近再生",
        "listen again",
        "recently played",
    )

    private val MUSIC_TITLE_HINTS = listOf(
        "official music video",
        "music video",
        "official video",
        "official audio",
        "lyric video",
        "mv",
        "m/v",
        "feat.",
        "ft.",
        "remix",
        "cover",
        "vocaloid",
        "vevo",
        "audio",
        "歌ってみた",
        "オリジナル曲",
        "オリジナル",
        "ボカロ",
        "初音ミク",
        "重音テト",
        "可不",
        "ずんだもん",
        "リミックス",
        "歌詞",
        "音源",
        "full ver",
    )

    private val VIEW_NOISE_PATTERNS = listOf(
        "回視聴",
        "回再生",
        "views",
        "watching",
        "か月前",
        "年前",
        "日前",
        "時間前",
        "週間前",
        "ago",
    )

    fun isGenericChartShelf(title: String): Boolean {
        val low = title.trim().lowercase(Locale.ROOT)
        if (low.isEmpty()) return true
        return GENERIC_CHART_PATTERNS.any { it in low }
    }

    private val COVER_REMIX_PATTERNS = listOf(
        "カバーとリミックス",
        "covers and remixes",
        "リミックス",
        "カバー",
        "remixes",
    )

    private fun isCoverRemixShelf(title: String): Boolean {
        val low = title.trim().lowercase(Locale.ROOT)
        return COVER_REMIX_PATTERNS.any { it in low }
    }

    private fun isRecentVideosShelf(title: String): Boolean {
        val low = title.trim().lowercase(Locale.ROOT)
        return low.contains("最近再生した動画") || low.contains("recently played videos") ||
            low.contains("ミュージック ビデオ") || low.contains("music videos")
    }

    private fun bestThumb(thumbs: JSONArray?): String? {
        val list = thumbs.objs()
        if (list.isEmpty()) return null
        // Prefer <= 640px wide so artwork is crisp without downloading 1200px+ banners on Home
        val capped = list.filter { it.optInt("width", 0) in 1..640 }.maxByOrNull { it.optInt("width", 0) }
        return (capped ?: list.last()).optString("url").ifBlank { null }
    }

    private fun cleanArtistFromMenuSubtitle(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        val first = trimmed.substringBefore(" • ").trim()
        return if (first.startsWith("@") && trimmed.contains(" • ")) {
            trimmed.substringAfter(" • ").substringBefore(" • ").trim()
        } else {
            first
        }
    }

    private fun isViewNoise(text: String): Boolean {
        val low = text.trim().lowercase(Locale.ROOT)
        return low.isEmpty() || VIEW_NOISE_PATTERNS.any { it in low }
    }

    /** Parses a `TVHTML5` `tileRenderer` with full fallback for carousel/menu metadata, duration overlays, and Mixes. */
    fun parseTvTile(tile: JSONObject): Item? {
        val meta = tile.obj("metadata", "tileMetadataRenderer")
        val menu = tile.obj("onLongPressCommand", "showMenuCommand")
        var title = meta?.optJSONObject("title").runsText().trim()
        if (title.isEmpty()) title = menu?.optJSONObject("title").runsText().trim()
        if (title.isEmpty()) {
            val cmds = tile.arr("onFocusCommand", "commandExecutorCommand", "commands").objs()
            title = cmds.firstNotNullOfOrNull {
                it.obj("updateCarouselHeaderCommand", "spotlight", "entityMetadataRenderer", "title")
                    ?.runsText()?.trim()?.ifEmpty { null }
            }.orEmpty()
        }
        if (title.isEmpty()) return null

        val lines = meta?.arr("lines").objs().map { ln ->
            val parts = ln.obj("lineRenderer")?.arr("items").objs()
                .mapNotNull { it.obj("lineItemRenderer", "text")?.runsText()?.trim()?.ifEmpty { null } }
                .filter { it != "•" && it != "·" }
            parts.joinToString(" • ")
        }.filter { it.isNotEmpty() }

        val menuSubRaw = menu?.optJSONObject("subtitle").runsText().trim()
        val menuArtist = cleanArtistFromMenuSubtitle(menuSubRaw)
        val channelId = menu?.arr("subtitle", "runs").objs().firstNotNullOfOrNull { run ->
            val bid = run.str("navigationEndpoint", "browseEndpoint", "browseId").orEmpty()
            bid.takeIf { it.startsWith("UC") }
        }

        var durationSec = 0
        var hasAudioIcon = false
        for (ov in tile.arr("header", "tileHeaderRenderer", "thumbnailOverlays").objs()) {
            val ts = ov.optJSONObject("thumbnailOverlayTimeStatusRenderer") ?: continue
            val d = YTM.parseDuration(ts.optJSONObject("text").runsText().trim())
            if (d > 0) durationSec = d
            if (ts.str("icon", "iconType")?.equals("AUDIO", ignoreCase = true) == true) {
                hasAudioIcon = true
            }
        }

        val thumb = bestThumb(tile.arr("header", "tileHeaderRenderer", "thumbnail", "thumbnails"))
            ?: bestThumb(menu?.arr("thumbnail", "thumbnails"))

        val cmd = tile.optJSONObject("onSelectCommand") ?: tile.optJSONObject("navigationEndpoint")
        val contentType = tile.optString("contentType", "")
        val watchPlEp = cmd?.optJSONObject("watchPlaylistEndpoint")
        if (watchPlEp != null) {
            val pid = watchPlEp.optString("playlistId").trim()
            if (pid.isNotEmpty()) {
                val sub = lines.filterNot(::isViewNoise).joinToString(" • ").ifEmpty { menuArtist }
                return Playlist("VL$pid", title, sub, thumb, pid, isMix = pid.startsWith("RD"))
            }
        }

        val watchEp = cmd?.optJSONObject("watchEndpoint")
        if (watchEp != null) {
            val vid = watchEp.optString("videoId").trim()
            val pid = watchEp.optString("playlistId").trim().ifEmpty { null }
            val isMixOrPlaylistTile = contentType.contains("MIX", ignoreCase = true) ||
                contentType.contains("PLAYLIST", ignoreCase = true)
            if (pid != null && (vid.isEmpty() || isMixOrPlaylistTile)) {
                val sub = lines.filterNot(::isViewNoise).joinToString(" • ").ifEmpty { menuArtist }
                return Playlist("VL$pid", title, sub, thumb, pid, isMix = pid.startsWith("RD"))
            }
            if (vid.isNotEmpty()) {
                val primaryArtist = lines.firstOrNull { !isViewNoise(it) }?.substringBefore(" • ")?.trim()
                    ?.ifEmpty { menuArtist }
                    ?: menuArtist
                val artists = if (primaryArtist.isNotEmpty()) listOf(Ref(primaryArtist, channelId)) else emptyList()
                val isArtThumb = thumb?.contains("lh3.googleusercontent.com", ignoreCase = true) == true
                val isVideo = if (hasAudioIcon || isArtThumb) false else YTM.isVideoType(watchEp, thumb)
                val cleanSub = lines.filterNot(::isViewNoise).joinToString(" • ").ifEmpty { primaryArtist }
                val extra = if (hasAudioIcon && cleanSub.isEmpty()) "AUDIO" else cleanSub
                return Song(
                    videoId = vid,
                    title = title,
                    artists = artists,
                    album = null,
                    durationSec = durationSec,
                    thumb = thumb,
                    explicit = false,
                    isVideo = isVideo,
                    playlistId = pid,
                    extra = extra,
                )
            }
        }

        val browseEp = cmd?.optJSONObject("browseEndpoint") ?: return null
        val bid = browseEp.optString("browseId").trim()
        if (bid.isEmpty()) return null
        val pt = browseEp.str("browseEndpointContextSupportedConfigs", "browseEndpointContextMusicConfig", "pageType").orEmpty()
        val sub = lines.filterNot(::isViewNoise).joinToString(" • ").ifEmpty { menuArtist }
        return when {
            pt == "MUSIC_PAGE_TYPE_ALBUM" || bid.startsWith("MPRE") -> Album(bid, title, sub, thumb)
            pt == "MUSIC_PAGE_TYPE_ARTIST" || pt == "MUSIC_PAGE_TYPE_USER_CHANNEL" || bid.startsWith("UC") -> Artist(bid, title, sub, thumb)
            else -> Playlist(bid, title, sub, thumb, bid.removePrefix("VL").takeIf { bid.startsWith("VL") }, isMix = bid.startsWith("VLRD") || bid.startsWith("RD"))
        }
    }

    /** Parses a `TVHTML5` browse or continuation response into shelves and an optional next continuation token. */
    fun parseTvBrowsePage(j: JSONObject): Pair<List<Shelf>, String?> {
        val sl = j.obj("contents", "tvBrowseRenderer", "content", "tvSurfaceContentRenderer", "content", "sectionListRenderer")
            ?: j.obj("contents", "tvBrowseRenderer", "content", "tvSecondaryNavRenderer", "sections", 0, "tvSecondaryNavSectionRenderer", "tabs", 0, "tabRenderer", "content", "tvSurfaceContentRenderer", "content", "sectionListRenderer")
            ?: j.obj("contents", "singleColumnBrowseResultsRenderer", "tabs", 0, "tabRenderer", "content", "sectionListRenderer")
            ?: j.obj("continuationContents", "sectionListContinuation")
            ?: return emptyList<Shelf>() to null

        val out = ArrayList<Shelf>()
        val contents = sl.optJSONArray("contents").objs()
        for (entry in contents) {
            val sr = entry.optJSONObject("shelfRenderer")
            if (sr != null) {
                val hdr = sr.optJSONObject("headerRenderer")
                val shHdr = hdr?.optJSONObject("shelfHeaderRenderer")
                val title = shHdr?.optJSONObject("title").runsText().trim()
                    .ifEmpty { shHdr?.obj("avatarLockup", "avatarLockupRenderer", "title").runsText().trim() }
                    .ifEmpty { sr.optJSONObject("title").runsText().trim() }
                // Skip nameless promotional hero spotlight carousels so generic promo banners don't pollute Home
                if (title.isEmpty()) continue

                val rawItems = sr.obj("content", "horizontalListRenderer")?.optJSONArray("items")
                    ?: sr.obj("content", "gridRenderer")?.optJSONArray("items")
                val items = rawItems.objs().mapNotNull { obj ->
                    obj.optJSONObject("tileRenderer")?.let { parseTvTile(it) } ?: YTM.parseItem(obj)
                }
                if (items.isNotEmpty()) {
                    out.add(Shelf(title, items, listStyle = false))
                }
            } else {
                val parsed = YTM.parseShelves(JSONArray().put(entry))
                parsed.forEach { if (it.items.isNotEmpty()) out.add(it) }
            }
        }
        return out to YTM.nextToken(sl)
    }

    /** Recursively collects TV/YTM [Song] items using [parseTvTile] so durations, AUDIO badges & channel IDs are preserved. */
    fun collectTvSongs(node: Any?): List<Song> {
        val out = ArrayList<Song>()
        val seen = HashSet<String>()
        fun walk(n: Any?) {
            when (n) {
                is JSONObject -> {
                    val tile = n.optJSONObject("tileRenderer")
                    if (tile != null) {
                        val parsed = parseTvTile(tile)
                        if (parsed is Song && parsed.videoId.isNotBlank() && seen.add(parsed.videoId)) out.add(parsed)
                        return
                    }
                    if (n.has("musicTwoRowItemRenderer") || n.has("musicResponsiveListItemRenderer") ||
                        n.has("playlistPanelVideoRenderer") || n.has("gridVideoRenderer") ||
                        n.has("compactVideoRenderer") || n.has("playlistVideoRenderer")
                    ) {
                        val parsed = YTM.parseItem(n)
                        if (parsed is Song && parsed.videoId.isNotBlank() && seen.add(parsed.videoId)) out.add(parsed)
                        return
                    }
                    val keys = n.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        if (k != "menu" && k != "header" && k != "thumbnail" && k != "onLongPressCommand") {
                            walk(n.opt(k))
                        }
                    }
                }
                is JSONArray -> for (i in 0 until n.length()) walk(n.opt(i))
            }
        }
        walk(node)
        return out
    }

    /**
     * Filters raw YouTube watch history (`FEhistory`) to music tracks while dropping non-music videos
     * (long streams, vlogs, gameplay) so Speed Dial & Listen Again stay focused on music.
     */
    fun filterMusicHistorySongs(
        historySongs: List<Song>,
        knownMusicVideoIds: Set<String> = emptySet(),
    ): List<Song> {
        val seen = LinkedHashSet<String>()
        val out = ArrayList<Song>()
        for (s in historySongs) {
            if (s.videoId.isBlank() || s.videoId.startsWith("local:") || s.videoId.startsWith("sc:")) continue
            if (!seen.add(s.videoId)) continue
            val isKnown = s.videoId in knownMusicVideoIds
            val isArtTrack = !s.isVideo || (s.thumb?.contains("lh3.googleusercontent.com", ignoreCase = true) == true)
            val isTopicArtist = s.artistText.endsWith(" - Topic", ignoreCase = true) ||
                s.artistText.endsWith(" - トピック")
            val isMusicPlaylist = s.playlistId?.startsWith("RD") == true || s.playlistId == "LM"
            val reasonableDur = s.durationSec == 0 || s.durationSec in 45..600
            val titleLow = s.title.lowercase(Locale.ROOT)
            val artistLow = s.artistText.lowercase(Locale.ROOT)
            val hasHint = reasonableDur && (
                MUSIC_TITLE_HINTS.any { it in titleLow } ||
                    artistLow.contains("vevo") ||
                    artistLow.contains("music") ||
                    s.extra.contains("AUDIO", ignoreCase = true)
                )
            if (isKnown || isArtTrack || isTopicArtist || isMusicPlaylist || hasHint) {
                out.add(s)
            }
        }
        return out
    }

    /** Picks up to [maxSeeds] recent user tracks from distinct artists to seed personalized `YTM.next` mixes. */
    fun pickDiverseSeeds(candidates: List<Song>, maxSeeds: Int = 2): List<Song> {
        val out = ArrayList<Song>(maxSeeds)
        val seenVids = HashSet<String>()
        val seenArtists = HashSet<String>()
        for (s in candidates) {
            if (out.size >= maxSeeds) break
            if (s.videoId.isBlank() || s.videoId.startsWith("local:") || s.videoId.startsWith("sc:")) continue
            if (!seenVids.add(s.videoId)) continue
            val artistKey = s.artistText.trim().lowercase(Locale.ROOT)
            if (artistKey.isNotEmpty() && !seenArtists.add(artistKey)) continue
            out.add(s)
        }
        // If all candidates shared one artist, still take a second distinct track when available
        if (out.size < maxSeeds) {
            for (s in candidates) {
                if (out.size >= maxSeeds) break
                if (s.videoId.isBlank() || s.videoId.startsWith("local:") || s.videoId.startsWith("sc:")) continue
                if (out.none { it.videoId == s.videoId }) out.add(s)
            }
        }
        return out
    }

    private fun interleaveDistinctSongs(lists: List<List<Song>>, limit: Int): List<Song> {
        val out = ArrayList<Song>(limit)
        val seen = HashSet<String>()
        val maxLen = lists.maxOfOrNull { it.size } ?: 0
        for (i in 0 until maxLen) {
            for (lst in lists) {
                if (out.size >= limit) return out
                val s = lst.getOrNull(i) ?: continue
                if (s.videoId.isNotBlank() && seen.add(s.videoId)) out.add(s)
            }
        }
        return out
    }

    private fun isListenAgainShelf(title: String): Boolean {
        val low = title.trim().lowercase(Locale.ROOT)
        return LISTEN_AGAIN_PATTERNS.any { it in low }
    }

    /**
     * Pure deterministic assembler (unit-tested): combines authenticated user signals into
     * personalized Speed Dial tracks & alternating PC Bento Home shelves:
     *   Row 1 (2:1): 曲のミックス (2 cols) + カバーとリミックス (jacket carousel)
     *   Row 2 (full-width 1 block): もう一度聴く
     *   Row 3 (1:2 alternating): おすすめのプレイリスト (jacket carousel) + おすすめ (2 cols)
     */
    fun assembleHome(
        chips: List<Chip>,
        localHistory: List<Song>,
        musicHistory: List<Song>,
        likedSongs: List<Song>,
        userPlaylists: List<Playlist>,
        mixSongs: List<Song>,
        relatedShelves: List<Shelf>,
        tvTopicsShelves: List<Shelf>,
        tvMixedShelves: List<Shelf>,
        guestFallback: HomePage? = null,
        @Suppress("UNUSED_PARAMETER") recentVideoSongs: List<Song> = emptyList(),
        coverRemixSongs: List<Song> = emptyList(),
    ): TvAuthHomeResult {
        val personalTvShelves = ArrayList<Shelf>()
        val genericTvShelves = ArrayList<Shelf>()
        for (sh in tvTopicsShelves) {
            if (sh.items.isEmpty()) continue
            if (isGenericChartShelf(sh.title)) genericTvShelves.add(sh)
            else personalTvShelves.add(sh)
        }

        // 1) Personalized Speed Dial YTM songs (user's own history -> likes -> personalized mixes -> personal TV shelves)
        val sdSongs = ArrayList<Song>()
        val sdSeen = HashSet<String>()
        fun addSd(s: Song) {
            if (sdSongs.size >= 63) return
            if (s.videoId.isBlank() || s.videoId.startsWith("local:") || s.videoId.startsWith("sc:")) return
            if (sdSeen.add(s.videoId)) sdSongs.add(s)
        }
        localHistory.forEach(::addSd)
        musicHistory.forEach(::addSd)
        likedSongs.forEach(::addSd)
        mixSongs.forEach(::addSd)
        tvMixedShelves.forEach { it.items.filterIsInstance<Song>().forEach(::addSd) }
        personalTvShelves.forEach { it.items.filterIsInstance<Song>().forEach(::addSd) }

        // Helper to deduplicate songs preserving order
        fun distinctSongs(vararg lists: List<Song>, limit: Int = 24): List<Song> {
            val out = ArrayList<Song>(limit)
            val seen = HashSet<String>()
            for (lst in lists) {
                for (s in lst) {
                    if (out.size >= limit) return out
                    if (s.videoId.isNotBlank() && seen.add(s.videoId)) out.add(s)
                }
            }
            return out
        }

        // Extract specialized shelves if TV/related already returned them
        val tvListenAgainSongs = personalTvShelves
            .filter { isListenAgainShelf(it.title) }
            .flatMap { it.items.filterIsInstance<Song>() }
        val tvCoverSongs = (personalTvShelves + relatedShelves)
            .filter { isCoverRemixShelf(it.title) }
            .flatMap { it.items.filterIsInstance<Song>() }

        // Row 1 Left (2 cols): 曲のミックス (mobile Quick Picks parity, taps play Radio)
        val quickPicksSongs = distinctSongs(
            mixSongs,
            tvMixedShelves.flatMap { it.items.filterIsInstance<Song>() },
            likedSongs,
            limit = 24,
        )
        // Row 2 (full-width 1 block, up to 3 cols): もう一度聴く
        val listenAgainSongs = distinctSongs(
            localHistory.filter { !it.videoId.startsWith("local:") && !it.videoId.startsWith("sc:") },
            musicHistory,
            tvListenAgainSongs,
            likedSongs,
            limit = 24,
        )
        // Block 1 Right (jacket carousel): カバーとリミックス
        val coversRemixesList = distinctSongs(
            tvCoverSongs,
            coverRemixSongs,
            limit = 24,
        )

        // 2) Personalized Home shelves ordered for the alternating Bento grid!
        val shelves = ArrayList<Shelf>()
        val usedTitles = HashSet<String>()
        fun addShelf(sh: Shelf) {
            if (sh.items.isEmpty()) return
            val key = sh.title.trim().lowercase(Locale.ROOT)
            if (key.isNotEmpty() && !usedTitles.add(key)) return
            shelves.add(sh)
        }

        // Row 1 (2:1 — Wide List Left, Jacket Carousel Right): 曲のミックス + カバーとリミックス
        if (quickPicksSongs.isNotEmpty()) {
            addShelf(Shelf("曲のミックス", quickPicksSongs, strapline = "曲からラジオを開始", listStyle = true))
        }
        if (coversRemixesList.isNotEmpty()) {
            addShelf(Shelf("カバーとリミックス", coversRemixesList, listStyle = false))
        }

        // Row 2 (full-width 1 block): もう一度聴く
        if (listenAgainSongs.isNotEmpty()) {
            addShelf(Shelf("もう一度聴く", listenAgainSongs, listStyle = true))
        }

        // Row 3 (1:2 swapped — Carousel Left, Song List Right): おすすめのプレイリスト + おすすめ
        val recPlaylists = ArrayList<Item>()
        val seenPl = HashSet<String>()
        fun addPlItem(it: Item) {
            val k = when (it) {
                is Playlist -> "p:${it.browseId}"
                is Album -> "a:${it.browseId}"
                else -> return
            }
            if (seenPl.add(k)) recPlaylists.add(it)
        }
        relatedShelves.filter { !it.isSongList && !isCoverRemixShelf(it.title) }
            .forEach { it.items.forEach(::addPlItem) }
        tvMixedShelves.forEach { it.items.forEach(::addPlItem) }
        userPlaylists.forEach(::addPlItem)

        if (recPlaylists.isNotEmpty()) {
            addShelf(Shelf("おすすめのプレイリスト", recPlaylists.take(16), listStyle = false))
        }
        val recSongs = distinctSongs(
            likedSongs,
            relatedShelves.filter { it.isSongList && !isCoverRemixShelf(it.title) }.flatMap { it.items.filterIsInstance<Song>() },
            limit = 20,
        )
        if (recSongs.isNotEmpty()) {
            addShelf(Shelf("おすすめ", recSongs, listStyle = true))
        }

        // Remaining personal TV / Related / Playlist shelves
        if (userPlaylists.isNotEmpty()) {
            addShelf(Shelf("あなたのプレイリスト", userPlaylists.take(16), listStyle = false))
        }
        for (sh in personalTvShelves) {
            if (isListenAgainShelf(sh.title) || isCoverRemixShelf(sh.title) || isRecentVideosShelf(sh.title)) continue
            addShelf(sh)
        }
        for (sh in tvMixedShelves) {
            if (isRecentVideosShelf(sh.title)) continue
            addShelf(sh)
        }
        for (rel in relatedShelves) {
            if (rel.items.isEmpty()) continue
            val t = rel.title.trim()
            if (t.isEmpty() || t == "曲について" || t.equals("About the song", ignoreCase = true)) continue
            if (isCoverRemixShelf(t) || isRecentVideosShelf(t)) continue
            addShelf(rel)
        }

        // Only append generic regional TV music shelves if the account has very little personal data
        if (shelves.size < 4) {
            genericTvShelves.forEach(::addShelf)
        }

        // Brand-new empty Google account fallback so Home/Speed Dial is never blank
        if (sdSongs.isEmpty()) {
            genericTvShelves.forEach { it.items.filterIsInstance<Song>().forEach(::addSd) }
            guestFallback?.shelves?.forEach { it.items.filterIsInstance<Song>().forEach(::addSd) }
        }
        if (shelves.isEmpty() && guestFallback != null) {
            guestFallback.shelves.forEach(::addShelf)
        }

        val finalChips = if (chips.isNotEmpty()) chips else guestFallback?.chips.orEmpty()
        return TvAuthHomeResult(finalChips, sdSongs, shelves)
    }

    /** Executes authenticated TV OAuth calls in parallel and builds a personalized Home & Speed Dial payload. */
    fun fetchAuthenticatedHome(
        localHistory: List<Song>,
        fallbackGuestProvider: () -> HomePage?,
    ): TvAuthHomeResult? {
        if (!Prefs.loggedIn || Prefs.ytCookie.contains("SAPISID")) return null
        val bearer = TvAuth.ensureAccessToken() ?: TvAuth.ensureAccessToken(forceRefresh = true) ?: return null

        val tvTopicsF = CompletableFuture.supplyAsync({
            try {
                val (s1, cont1) = parseTvBrowsePage(
                    YTM.postTv("browse", JSONObject().put("browseId", "FEtopics_music"), "", bearer),
                )
                val merged = ArrayList<Shelf>(s1)
                if (cont1 != null && merged.size < 6) {
                    try {
                        val (s2, _) = parseTvBrowsePage(
                            YTM.postTv("browse", JSONObject().put("continuation", cont1), "", bearer),
                        )
                        merged.addAll(s2)
                    } catch (_: Throwable) { }
                }
                merged
            } catch (t: Throwable) {
                SonivaRuntime.logW("TvHome", "FEtopics_music failed: ${t.message}")
                emptyList()
            }
        }, SonivaRuntime.io)

        val tvMixedF = CompletableFuture.supplyAsync({
            try {
                parseTvBrowsePage(
                    YTM.postTv("browse", JSONObject().put("browseId", "FEmusic_mixed_for_you"), "", bearer),
                ).first
            } catch (_: Throwable) {
                emptyList()
            }
        }, SonivaRuntime.io)

        val likedF = CompletableFuture.supplyAsync({
            try {
                val j = try {
                    YTM.postTv("browse", JSONObject().put("browseId", "VLLM"), "", bearer)
                } catch (_: Throwable) {
                    YTM.postTv("browse", JSONObject().put("browseId", "VLLL"), "", bearer)
                }
                collectTvSongs(j.opt("contents"))
            } catch (_: Throwable) {
                try { YTM.browse("VLLM", null).songs } catch (_: Throwable) { emptyList() }
            }
        }, SonivaRuntime.io)

        val playlistsF = CompletableFuture.supplyAsync({
            try { DesktopEngineServer.extractLibraryPlaylists(YTM.library("FEmusic_liked_playlists").first) }
            catch (_: Throwable) { emptyList() }
        }, SonivaRuntime.io)

        val historyF = CompletableFuture.supplyAsync({
            try {
                val j = YTM.postTv("browse", JSONObject().put("browseId", "FEhistory"), "", bearer)
                collectTvSongs(j.opt("contents"))
            } catch (_: Throwable) {
                try { YTM.library("FEmusic_history").first.filterIsInstance<Song>() } catch (_: Throwable) { emptyList() }
            }
        }, SonivaRuntime.io)

        val guestChipsF = CompletableFuture.supplyAsync({
            try { fallbackGuestProvider() } catch (_: Throwable) { null }
        }, SonivaRuntime.io)

        fun <T> joinSafe(f: CompletableFuture<T>, default: T): T =
            try { f.get(8, TimeUnit.SECONDS) } catch (_: Throwable) { default }

        val tvTopics = joinSafe(tvTopicsF, emptyList())
        val tvMixed = joinSafe(tvMixedF, emptyList())
        val liked = joinSafe(likedF, emptyList())
        val playlists = joinSafe(playlistsF, emptyList())
        val rawHistory = joinSafe(historyF, emptyList())

        val knownMusicIds = HashSet<String>()
        liked.forEach { knownMusicIds.add(it.videoId) }
        tvTopics.forEach { sh -> sh.items.filterIsInstance<Song>().forEach { knownMusicIds.add(it.videoId) } }
        tvMixed.forEach { sh -> sh.items.filterIsInstance<Song>().forEach { knownMusicIds.add(it.videoId) } }
        val musicHistory = filterMusicHistorySongs(rawHistory, knownMusicIds)

        // Seed YTM.next / YTM.related from the user's own tracks (local history -> music history -> liked -> first playlist)
        val seedCandidates = ArrayList<Song>()
        seedCandidates.addAll(localHistory)
        seedCandidates.addAll(musicHistory)
        seedCandidates.addAll(liked)
        if (seedCandidates.isEmpty() && playlists.isNotEmpty()) {
            try {
                seedCandidates.addAll(YTM.browse(playlists.first().browseId, null).songs)
            } catch (_: Throwable) { }
        }
        val seeds = pickDiverseSeeds(seedCandidates, maxSeeds = 2)

        val mixQueues = if (seeds.isNotEmpty()) {
            val fs = seeds.map { seed ->
                CompletableFuture.supplyAsync({
                    try { YTM.next(seed.videoId) } catch (_: Throwable) { null }
                }, SonivaRuntime.io)
            }
            fs.mapNotNull { joinSafe(it, null) }
        } else emptyList()

        val mixSongs = interleaveDistinctSongs(mixQueues.map { it.songs }, limit = 24)
        val relatedId = mixQueues.firstNotNullOfOrNull { it.relatedId }
        val relatedF = CompletableFuture.supplyAsync({
            if (relatedId != null) {
                try { YTM.related(relatedId) } catch (_: Throwable) { emptyList() }
            } else emptyList()
        }, SonivaRuntime.io)

        // Fetch personalized covers & remixes in parallel with YTM.related from the user's top seed artist/title
        val coverF = CompletableFuture.supplyAsync({
            val s0 = seeds.firstOrNull() ?: return@supplyAsync emptyList<Song>()
            val seedIds = seeds.mapTo(HashSet()) { it.videoId }
            val query = when {
                s0.artistText.isNotBlank() && s0.title.isNotBlank() -> "${s0.artistText} remix cover"
                s0.title.isNotBlank() -> "${s0.title} remix cover"
                else -> return@supplyAsync emptyList<Song>()
            }
            try {
                YTM.search(query, null).items
                    .filterIsInstance<Song>()
                    .filter { it.videoId !in seedIds }
                    .take(24)
            } catch (_: Throwable) {
                emptyList()
            }
        }, SonivaRuntime.io)

        val relatedShelves = joinSafe(relatedF, emptyList())
        val coverRemixSongs = joinSafe(coverF, emptyList())
        val recentVideoSongs = rawHistory.filter {
            !it.videoId.startsWith("local:") && !it.videoId.startsWith("sc:") &&
                (it.isVideo || it.thumb?.contains("ytimg.com", ignoreCase = true) == true)
        }.take(16)

        val guestPage = joinSafe(guestChipsF, null)
        return assembleHome(
            chips = guestPage?.chips.orEmpty(),
            localHistory = localHistory,
            musicHistory = musicHistory,
            likedSongs = liked,
            userPlaylists = playlists,
            mixSongs = mixSongs,
            relatedShelves = relatedShelves,
            tvTopicsShelves = tvTopics,
            tvMixedShelves = tvMixed,
            guestFallback = guestPage,
            recentVideoSongs = recentVideoSongs,
            coverRemixSongs = coverRemixSongs,
        )
    }
}
