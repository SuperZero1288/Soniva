package app.soniva.net

import android.content.Context
import android.util.Log
import app.soniva.Prefs
import app.soniva.model.Account
import app.soniva.model.BrowsePage
import app.soniva.model.Playlist
import app.soniva.model.Ref
import app.soniva.model.Shelf
import app.soniva.model.Song
import app.soniva.model.Stream
import app.soniva.player.Mp4
import app.soniva.player.StreamProxy
import okhttp3.CacheControl
import okhttp3.MediaType
import okhttp3.Request
import okhttp3.RequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedOutputStream
import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.Callable
import java.util.concurrent.Executors

/**
 * Lightweight SoundCloud Web API v2 client (API 14–37, zero extra dependencies).
 * - Dynamically extracts and caches the public web client_id (auto-refreshes on 401/403).
 * - Supports optional OAuth user account sign-in (liked tracks, playlists, likes).
 * - Streams both progressive MP3 and modern fMP4/MP3 HLS tracks by assembling into local cached files
 *   (remuxed to ADTS AAC when needed so Android 4.0 ICS–17 all play & seek cleanly).
 */
object SoundCloud {
    private const val TAG = "SoundCloud"
    const val TRACK_PREFIX = "sc:"
    const val PLAYLIST_PREFIX = "sc_pl:"
    private const val API = "https://api-v2.soundcloud.com"
    private val dlPool = Executors.newFixedThreadPool(4) { r ->
        Thread(r, "sc-dl").apply { isDaemon = true }
    }
    private val descCache = object : LinkedHashMap<String, String>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean = size > 64
    }
    private val bpmCache = object : LinkedHashMap<String, Float>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Float>?): Boolean = size > 64
    }
    private val waveformUrlCache = object : LinkedHashMap<String, String>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean = size > 64
    }
    private val secretTokenCache = object : LinkedHashMap<String, String>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean = size > 64
    }
    /** Tracks an OAuth token proven rejected (401/403) by SoundCloud so public requests bypass it without failing. */
    @Volatile private var deadOAuthToken: String? = null
    @Volatile private var lastClientIdRefreshAtMs: Long = 0L
    @Volatile private var lastRefreshExhausted: Boolean = false
    @Volatile private var scrapedCandidates: List<String> = emptyList()

    /** Resets transient auth rejection state whenever the user signs in, switches, or signs out of SoundCloud. */
    fun clearAuthState() {
        deadOAuthToken = null
    }

    private fun sanitizeOAuthToken(raw: String?): String? =
        raw?.trim()?.trim('"')?.removePrefix("OAuth ")?.removePrefix("oauth_token=")?.trim()?.ifEmpty { null }

    private fun rememberSecretToken(trackId: String, token: String?) {
        val t = token?.trim()?.takeIf { it.isNotEmpty() && !it.equals("null", ignoreCase = true) } ?: return
        synchronized(secretTokenCache) { secretTokenCache[trackId] = t }
    }

    internal fun secretTokenFromPermalink(url: String?): String? {
        if (url.isNullOrBlank()) return null
        val path = url.substringBefore('?').substringBefore('#').trimEnd('/')
        val seg = path.substringAfterLast('/', "")
        return if (seg.startsWith("s-") && seg.length >= 6 && seg.all { it.isLetterOrDigit() || it == '-' || it == '_' }) seg else null
    }

    private fun rememberDesc(trackId: String, desc: String?) {
        val d = desc?.trim()?.takeIf { it.isNotEmpty() && !it.equals("null", ignoreCase = true) } ?: return
        synchronized(descCache) { descCache[trackId] = d }
    }

    private fun rememberBpm(trackId: String, bpm: Double) {
        if (bpm.isFinite() && bpm in 40.0..320.0) synchronized(bpmCache) { bpmCache[trackId] = bpm.toFloat() }
    }

    private fun rememberWaveformUrl(trackId: String, url: String?) {
        val u = url?.trim()?.takeIf { it.startsWith("http://") || it.startsWith("https://") } ?: return
        synchronized(waveformUrlCache) { waveformUrlCache[trackId] = u }
    }

    /** Returns SoundCloud native BPM metadata when present on the track JSON. */
    fun trackBpm(trackId: String): Float? = synchronized(bpmCache) { bpmCache[trackId] }

    /** Returns SoundCloud native waveform_url from cache, or fetches track metadata once if missing. */
    fun trackWaveformUrl(trackId: String): String? {
        synchronized(waveformUrlCache) { waveformUrlCache[trackId]?.let { return it } }
        return try {
            val j = JSONObject(apiGet("/tracks/$trackId"))
            val u = j.optString("waveform_url").trim().takeIf { it.startsWith("http://") || it.startsWith("https://") }
            if (u != null) rememberWaveformUrl(trackId, u)
            u
        } catch (_: Throwable) { null }
    }

    /** Returns SoundCloud track description from cache, or fetches track metadata once if missing. */
    fun trackDescription(trackId: String): String? {
        synchronized(descCache) { descCache[trackId]?.let { return it } }
        return try {
            val j = JSONObject(apiGet("/tracks/$trackId"))
            val d = j.optString("description").trim().takeIf { it.isNotEmpty() && !it.equals("null", ignoreCase = true) }
            if (d != null) rememberDesc(trackId, d)
            d
        } catch (_: Throwable) { null }
    }

    fun isTrack(videoId: String?): Boolean = videoId != null && videoId.startsWith(TRACK_PREFIX)
    fun trackId(videoId: String): String = videoId.removePrefix(TRACK_PREFIX)
    fun isPlaylist(browseId: String?): Boolean = browseId != null && browseId.startsWith(PLAYLIST_PREFIX)
    fun playlistId(browseId: String): String = browseId.removePrefix(PLAYLIST_PREFIX)

    fun highResArt(url: String?): String? {
        if (url.isNullOrBlank() || url == "null") return null
        return url.replace("-large.", "-t500x500.").replace("-t200x200.", "-t500x500.")
    }

    /** Parses an HLS .m3u8 manifest with `#EXTINF` durations into (optional `#EXT-X-MAP` init URI, timed segments). */
    internal fun parseM3u8Timed(raw: String, fallbackTotalMs: Long = 0L): Pair<String?, List<StreamProxy.HlsSegment>> {
        var initUri: String? = null
        val urls = ArrayList<String>()
        val durs = ArrayList<Long>()
        var pendingDurMs = -1L
        val mapRx = Regex("""#EXT-X-MAP:.*URI="([^"]+)"""")
        val extInfRx = Regex("""#EXTINF:\s*([0-9]+(?:\.[0-9]+)?)""")
        raw.lineSequence().forEach { rawLine ->
            val line = rawLine.trim()
            if (line.isEmpty()) return@forEach
            if (line.startsWith("#EXT-X-MAP:")) {
                mapRx.find(line)?.groupValues?.getOrNull(1)?.let { initUri = it }
            } else if (line.startsWith("#EXTINF:")) {
                val sec = extInfRx.find(line)?.groupValues?.getOrNull(1)?.toDoubleOrNull()
                if (sec != null && sec > 0.0) pendingDurMs = (sec * 1000.0).toLong().coerceAtLeast(100L)
            } else if (!line.startsWith("#") && (line.startsWith("http://") || line.startsWith("https://"))) {
                urls.add(line)
                durs.add(pendingDurMs)
                pendingDurMs = -1L
            }
        }
        if (urls.isEmpty()) return initUri to emptyList()
        val fallbackPerSeg = if (fallbackTotalMs > 0L) (fallbackTotalMs / urls.size).coerceAtLeast(500L) else 10_000L
        val out = ArrayList<StreamProxy.HlsSegment>(urls.size)
        var cursorMs = 0L
        for (i in urls.indices) {
            val d = if (durs[i] > 0L) durs[i] else fallbackPerSeg
            out.add(StreamProxy.HlsSegment(urls[i], cursorMs, d))
            cursorMs += d
        }
        return initUri to out
    }

    /** Parses an HLS .m3u8 manifest into (optional #EXT-X-MAP init URI, ordered segment URIs). */
    internal fun parseM3u8(raw: String): Pair<String?, List<String>> {
        val (initUri, segs) = parseM3u8Timed(raw)
        return initUri to segs.map { it.url }
    }

    /** Extracts all SoundCloud asset script URLs (preserving order; normalizes protocol-relative URLs). */
    internal fun extractScriptUrls(html: String): List<String> {
        val rx = Regex("""(?:https?:)?//a-v2\.sndcdn\.com/assets/[^"'\s<>]+\.js""")
        val out = LinkedHashSet<String>()
        for (m in rx.findAll(html)) {
            val raw = m.value
            out.add(if (raw.startsWith("//")) "https:$raw" else raw)
        }
        return out.toList()
    }

    /** Extracts candidate SoundCloud client_id tokens from JS source, prioritizing standard 32-char alphanumeric IDs. */
    internal fun extractClientIds(js: String): List<String> {
        val seen = LinkedHashSet<String>()
        val propRx = Regex("""["']?client_id["']?\s*:\s*["']([A-Za-z0-9_-]{20,40})["']""")
        val queryRx = Regex("""[?&]client_id=([A-Za-z0-9_-]{20,40})""")
        for (m in propRx.findAll(js)) seen.add(m.groupValues[1])
        for (m in queryRx.findAll(js)) seen.add(m.groupValues[1])
        return seen.sortedByDescending { c ->
            (if (c.length == 32 && c.all { it.isLetterOrDigit() }) 2 else 0) +
                (if (c.any { it.isDigit() } && c.any { it.isUpperCase() } && c.any { it.isLowerCase() }) 1 else 0)
        }
    }

    internal data class ApiHttpResult(val code: Int, val body: String)

    /**
     * Pure-Kotlin 401/403 recovery engine for SoundCloud API v2 (unit-tested on JVM):
     * 1) Public endpoints (`requireAuth == false`): if an OAuth request returns 401/403, retries anonymously with the
     *    same client_id first — if 2xx, the OAuth token expired while client_id is healthy (marks token dead and plays
     *    normally instead of bricking all SoundCloud tracks with HTTP 401).
     * 2) If still 401/403, refreshes client_id (skipping rejected IDs) and retries; handles double expiry where both
     *    client_id and OAuth token expired simultaneously.
     * 3) Auth-required endpoints (`requireAuth == true`): refreshes client_id once, then surfaces a clear re-login error
     *    if still 401 instead of leaking anonymous results.
     */
    internal fun executeApiWithRecovery(
        rawToken: String?,
        requireAuth: Boolean,
        isTokenKnownDead: (String) -> Boolean,
        onTokenDead: (String) -> Unit,
        onTokenAlive: (String) -> Unit,
        getClientId: (force: Boolean, failedCid: String?, exclude: Set<String>) -> String,
        perform: (cid: String, oauthToken: String?) -> ApiHttpResult,
    ): String {
        val cleanTok = rawToken?.trim()?.ifEmpty { null }
        val activeTok = if (requireAuth) cleanTok else cleanTok?.takeUnless { isTokenKnownDead(it) }

        val cid0 = getClientId(false, null, emptySet())
        val r0 = perform(cid0, activeTok)
        if (r0.code in 200..299) {
            if (activeTok != null) onTokenAlive(activeTok)
            return r0.body
        }
        if (r0.code != 401 && r0.code != 403) throw IOException("SoundCloud HTTP ${r0.code}")

        var lastCode = r0.code

        // Step 1: On public endpoints with OAuth attached, isolate expired OAuth vs stale client_id immediately.
        if (!requireAuth && activeTok != null) {
            val rAnon = perform(cid0, null)
            if (rAnon.code in 200..299) {
                onTokenDead(activeTok)
                return rAnon.body
            }
            lastCode = rAnon.code
            if (rAnon.code != 401 && rAnon.code != 403) throw IOException("SoundCloud HTTP ${rAnon.code}")
        }

        // Step 2: Refresh client_id (up to 2 distinct fresh candidates in case a JS bundle contains a non-API client_id).
        val tried = LinkedHashSet<String>().apply { add(cid0) }
        var prevCid = cid0
        for (round in 0..1) {
            val nextCid = try {
                getClientId(true, prevCid, tried)
            } catch (e: Throwable) {
                if (round == 0 && requireAuth && lastCode == 401) {
                    if (cleanTok != null) onTokenDead(cleanTok)
                    throw IOException("SoundCloud のログイン有効期限が切れました (401)。設定から再ログインしてください")
                }
                if (round == 0) throw e
                break
            }
            if (nextCid.isEmpty() || !tried.add(nextCid)) break
            prevCid = nextCid

            val rNext = perform(nextCid, activeTok)
            if (rNext.code in 200..299) {
                if (activeTok != null) onTokenAlive(activeTok)
                return rNext.body
            }
            lastCode = rNext.code
            if (rNext.code != 401 && rNext.code != 403) throw IOException("SoundCloud HTTP ${rNext.code}")

            // Handle simultaneous client_id rotation + expired OAuth token on public endpoints.
            if (!requireAuth && activeTok != null) {
                val rNextAnon = perform(nextCid, null)
                if (rNextAnon.code in 200..299) {
                    onTokenDead(activeTok)
                    return rNextAnon.body
                }
                lastCode = rNextAnon.code
                if (rNextAnon.code != 401 && rNextAnon.code != 403) throw IOException("SoundCloud HTTP ${rNextAnon.code}")
            }
        }

        if (requireAuth && lastCode == 401) {
            if (cleanTok != null) onTokenDead(cleanTok)
            throw IOException("SoundCloud のログイン有効期限が切れました (401)。設定から再ログインしてください")
        }
        throw IOException("SoundCloud HTTP $lastCode")
    }

    @Synchronized
    fun ensureClientId(
        force: Boolean = false,
        failedClientId: String? = null,
        exclude: Set<String> = emptySet(),
    ): String {
        val cur = Prefs.scClientId
        val blocked = if (failedClientId != null) exclude + failedClientId else exclude
        if (!force && cur.length >= 20 && cur !in blocked) return cur
        // Stampede guard: if another concurrent thread already rotated scClientId past failedClientId, reuse it immediately!
        if (force && failedClientId != null && cur.length >= 20 && cur != failedClientId && cur !in exclude) return cur
        // Try any alternate candidate already extracted from the latest scrape before hitting soundcloud.com again
        scrapedCandidates.firstOrNull { it.length >= 20 && it !in blocked }?.let { alt ->
            Prefs.scClientId = alt
            return alt
        }
        // Cooldown guard: only throttle re-scraping if a full scan already exhausted all scripts within the last 10s
        val now = System.currentTimeMillis()
        if (force && lastRefreshExhausted && cur.length >= 20 && now - lastClientIdRefreshAtMs < 10_000L && scrapedCandidates.isNotEmpty()) {
            return cur
        }

        val found = LinkedHashSet<String>()
        var lastHttpErr: IOException? = null
        for (pageUrl in listOf("https://soundcloud.com", "https://m.soundcloud.com")) {
            val html = try {
                val req = Request.Builder().url(pageUrl)
                    .cacheControl(CacheControl.FORCE_NETWORK)
                    .header("User-Agent", Http.desktopUA)
                    .build()
                Http.client.newCall(req).execute().use { r ->
                    if (!r.isSuccessful) {
                        lastHttpErr = IOException("SoundCloud HTTP ${r.code()}")
                        ""
                    } else r.body()?.string() ?: ""
                }
            } catch (e: IOException) {
                lastHttpErr = e
                ""
            }
            if (html.isEmpty()) continue
            val scripts = extractScriptUrls(html)
            for (url in scripts.asReversed()) {
                val js = try {
                    val jsReq = Request.Builder().url(url).header("User-Agent", Http.desktopUA).build()
                    Http.client.newCall(jsReq).execute().use { r ->
                        if (r.isSuccessful) r.body()?.string() ?: "" else ""
                    }
                } catch (_: Throwable) { "" }
                if (js.isEmpty()) continue
                val cids = extractClientIds(js)
                found.addAll(cids)
                val fresh = cids.firstOrNull { it !in blocked }
                if (fresh != null) {
                    scrapedCandidates = found.toList()
                    lastClientIdRefreshAtMs = System.currentTimeMillis()
                    lastRefreshExhausted = false
                    Prefs.scClientId = fresh
                    return fresh
                }
            }
        }
        if (found.isNotEmpty()) {
            scrapedCandidates = found.toList()
            lastClientIdRefreshAtMs = System.currentTimeMillis()
            lastRefreshExhausted = true
            val pick = found.firstOrNull { it !in blocked } ?: found.first()
            Prefs.scClientId = pick
            return pick
        }
        throw (lastHttpErr ?: RuntimeException("SoundCloud の client_id を取得できませんでした"))
    }

    private fun apiGetUrl(
        baseUrlNoCid: String,
        explicitToken: String? = null,
        requireAuth: Boolean = false,
    ): String {
        val rawTok = sanitizeOAuthToken(explicitToken ?: Prefs.scToken)
        val isExplicit = explicitToken != null
        return executeApiWithRecovery(
            rawToken = rawTok,
            requireAuth = requireAuth,
            isTokenKnownDead = { tok -> !isExplicit && deadOAuthToken == tok },
            onTokenDead = { tok -> if (!isExplicit) deadOAuthToken = tok },
            onTokenAlive = { tok -> if (!isExplicit && deadOAuthToken == tok) deadOAuthToken = null },
            getClientId = { force, failedCid, exclude -> ensureClientId(force, failedCid, exclude) },
            perform = { cid, oauthTok ->
                val sep = if (baseUrlNoCid.contains('?')) '&' else '?'
                val url = "$baseUrlNoCid${sep}client_id=$cid"
                val rb = Request.Builder().url(url).header("User-Agent", Http.desktopUA)
                if (!oauthTok.isNullOrEmpty()) rb.header("Authorization", "OAuth $oauthTok")
                Http.client.newCall(rb.build()).execute().use { r ->
                    ApiHttpResult(r.code(), r.body()?.string() ?: "")
                }
            },
        )
    }

    private fun apiGet(
        pathAndQuery: String,
        token: String? = null,
        requireAuth: Boolean = false,
    ): String = apiGetUrl("$API$pathAndQuery", explicitToken = token, requireAuth = requireAuth)

    /** Verifies a SoundCloud OAuth token and returns (userId, Account). */
    fun me(token: String): Pair<Long, Account> {
        val j = JSONObject(apiGet("/me", token = token, requireAuth = true))
        val id = j.optLong("id", 0L)
        if (id <= 0L) throw RuntimeException("SoundCloud アカウント情報を取得できませんでした")
        val name = j.optString("full_name").ifEmpty { j.optString("username", "SoundCloud") }
        val handle = j.optString("permalink").let { if (it.isNotEmpty()) "@$it" else "" }
        val avatar = highResArt(j.optString("avatar_url"))
        return id to Account(name, handle, avatar)
    }

    internal fun parseTrack(o: JSONObject?): Song? {
        if (o == null) return null
        val id = o.optLong("id", 0L)
        if (id <= 0L) return null
        val title = o.optString("title").trim()
        if (title.isEmpty()) return null
        val user = o.optJSONObject("user")
        val artistName = user?.optString("username")?.ifEmpty { user.optString("full_name") } ?: ""
        val art = highResArt(o.optString("artwork_url").takeIf { it.isNotEmpty() && it != "null" })
            ?: highResArt(user?.optString("avatar_url"))
        val durSec = ((o.optLong("duration", 0L) + 500L) / 1000L).toInt().coerceAtLeast(0)
        val permalink = o.optString("permalink_url")
        rememberDesc(id.toString(), o.optString("description"))
        rememberBpm(id.toString(), o.optDouble("bpm", 0.0))
        rememberWaveformUrl(id.toString(), o.optString("waveform_url"))
        rememberSecretToken(id.toString(), o.optString("secret_token").ifEmpty { secretTokenFromPermalink(permalink) })
        return Song(
            videoId = "$TRACK_PREFIX$id",
            title = title,
            artists = if (artistName.isNotEmpty()) listOf(Ref(artistName, null)) else emptyList(),
            album = Ref("SoundCloud", null),
            durationSec = durSec,
            thumb = art,
            extra = permalink
        )
    }

    fun searchTracks(query: String, limit: Int = 25): List<Song> {
        val enc = URLEncoder.encode(query.trim(), "UTF-8")
        val j = JSONObject(apiGet("/search/tracks?q=$enc&limit=$limit"))
        return j.optJSONArray("collection").objs().mapNotNull { parseTrack(it) }
    }

    fun related(trackId: String, limit: Int = 20): List<Song> {
        val j = JSONObject(apiGet("/tracks/$trackId/related?limit=$limit"))
        return j.optJSONArray("collection").objs().mapNotNull { parseTrack(it) }
    }

    /** Resolves and caches [Prefs.scUserId] via `/me` whenever an OAuth token is present without a saved userId. */
    private fun ensureUserId(explicitUserId: Long = Prefs.scUserId): Long {
        if (explicitUserId > 0L) return explicitUserId
        if (Prefs.scUserId > 0L) return Prefs.scUserId
        val tok = sanitizeOAuthToken(Prefs.scToken) ?: return 0L
        return try {
            val (uid, acc) = me(tok)
            if (uid > 0L) {
                Prefs.scUserId = uid
                if (Prefs.scName.isEmpty()) Prefs.scName = acc.name
                if (Prefs.scAvatar.isEmpty() && !acc.photo.isNullOrEmpty()) Prefs.scAvatar = acc.photo
            }
            uid
        } catch (_: Throwable) {
            0L
        }
    }

    /** Pure-Kotlin fast parser for `/me/track_likes/ids` (`{"collection":[12345, ...]}`) — zero JSONObject boxing. */
    fun parseLikedIdsJson(json: String): Set<String> {
        val colIdx = json.indexOf("\"collection\"")
        if (colIdx < 0) return emptySet()
        val open = json.indexOf('[', colIdx)
        val close = if (open >= 0) json.indexOf(']', open + 1) else -1
        if (open < 0 || close <= open) return emptySet()
        val out = HashSet<String>()
        var i = open + 1
        while (i < close) {
            while (i < close && (json[i] <= ' ' || json[i] == ',' || json[i] == '"')) i++
            if (i >= close) break
            var neg = false
            if (json[i] == '-') { neg = true; i++ }
            var num = 0L
            var hasDigit = false
            while (i < close && json[i] in '0'..'9') {
                num = num * 10L + (json[i] - '0')
                hasDigit = true
                i++
            }
            if (hasDigit && !neg && num > 0L) out.add("$TRACK_PREFIX$num")
            while (i < close && json[i] != ',') i++
        }
        return out
    }

    fun likedTracks(userId: Long = Prefs.scUserId, limit: Int = 50): List<Song> {
        val uid = ensureUserId(userId)
        if (uid <= 0L) return emptyList()
        val j = JSONObject(apiGet("/users/$uid/track_likes?limit=$limit", requireAuth = true))
        return j.optJSONArray("collection").objs().mapNotNull { parseTrack(it.optJSONObject("track") ?: it) }
    }

    /** Returns SoundCloud liked video IDs (`sc:<id>`) for hydrating heart state across restarts & account switches. */
    fun likedTrackIds(userId: Long = Prefs.scUserId, limit: Int = 5000): Set<String> {
        if (!Prefs.scLoggedIn) return emptySet()
        try {
            val ids = parseLikedIdsJson(apiGet("/me/track_likes/ids?limit=$limit", requireAuth = true))
            if (ids.isNotEmpty()) return ids
        } catch (_: Throwable) { }
        return try {
            likedTracks(userId, minOf(limit, 200)).map { it.videoId }.toHashSet()
        } catch (_: Throwable) {
            emptySet()
        }
    }

    /** Fetches authenticated SoundCloud listening history (`/me/play-history/tracks`). */
    fun playHistoryTracks(limit: Int = 50): List<Song> {
        if (!Prefs.scLoggedIn) return emptyList()
        val j = JSONObject(apiGet("/me/play-history/tracks?limit=$limit", requireAuth = true))
        return j.optJSONArray("collection").objs().mapNotNull { parseTrack(it.optJSONObject("track") ?: it) }
    }

    /** Pure-Kotlin JSON payload builder for SoundCloud `playHistoryAdd` (`POST /me/play-history`). */
    fun buildPlayHistoryPayload(trackId: String, contextPlaylistId: String? = null): String {
        fun esc(s: String) = s.replace("\\", "\\\\").replace("\"", "\\\"")
        val tid = esc(trackId.trim())
        val rawCtx = contextPlaylistId?.removePrefix(PLAYLIST_PREFIX)?.trim().orEmpty()
        return if (rawCtx.isNotEmpty() && rawCtx != "sc_radio") {
            val urn = esc(if (rawCtx.startsWith("soundcloud:")) rawCtx else "soundcloud:playlists:$rawCtx")
            """{"track_urn":"soundcloud:tracks:$tid","context_urn":"$urn"}"""
        } else {
            """{"track_urn":"soundcloud:tracks:$tid"}"""
        }
    }

    /** Reports track playback to SoundCloud's authenticated listening history (`POST /me/play-history`). */
    fun reportPlayHistory(trackId: String, contextPlaylistId: String? = null) {
        val tok = sanitizeOAuthToken(Prefs.scToken) ?: return
        if (!Prefs.scLoggedIn || trackId.isBlank()) return
        val payload = buildPlayHistoryPayload(trackId, contextPlaylistId)
        val body = RequestBody.create(MediaType.parse("application/json; charset=utf-8"), payload)
        try {
            executeApiWithRecovery(
                rawToken = tok,
                requireAuth = true,
                isTokenKnownDead = { false },
                onTokenDead = { dead -> deadOAuthToken = dead },
                onTokenAlive = { alive -> if (deadOAuthToken == alive) deadOAuthToken = null },
                getClientId = { force, failedCid, exclude -> ensureClientId(force, failedCid, exclude) },
                perform = { cid, oauthTok ->
                    val req = Request.Builder().url("$API/me/play-history?client_id=$cid")
                        .header("User-Agent", Http.desktopUA)
                        .header("Accept", "application/json, text/javascript, */*; q=0.01")
                        .header("Authorization", "OAuth ${oauthTok ?: tok}")
                        .header("Origin", "https://soundcloud.com")
                        .header("Referer", "https://soundcloud.com/")
                        .post(body)
                        .build()
                    Http.client.newCall(req).execute().use { r ->
                        ApiHttpResult(r.code(), r.body()?.string() ?: "")
                    }
                },
            )
        } catch (t: Throwable) {
            Log.w(TAG, "SC play-history failed", t)
        }
    }

    fun userPlaylists(userId: Long = Prefs.scUserId, limit: Int = 30): List<Playlist> {
        val uid = ensureUserId(userId)
        if (uid <= 0L) return emptyList()
        val j = JSONObject(apiGet("/users/$uid/playlists_without_albums?limit=$limit", requireAuth = true))
        return j.optJSONArray("collection").objs().mapNotNull { p ->
            val id = p.optLong("id", 0L)
            if (id <= 0L) return@mapNotNull null
            val title = p.optString("title").ifEmpty { return@mapNotNull null }
            val count = p.optInt("track_count", 0)
            val thumb = highResArt(p.optString("artwork_url").takeIf { it.isNotEmpty() && it != "null" })
                ?: p.optJSONArray("tracks").objs().firstNotNullOfOrNull { highResArt(it.optString("artwork_url")) }
            Playlist("$PLAYLIST_PREFIX$id", title, "SoundCloud • ${count}曲", thumb)
        }
    }

    fun playlist(id: String): BrowsePage {
        val path = if (id.startsWith("soundcloud:")) "/system-playlists/${URLEncoder.encode(id, "UTF-8")}" else "/playlists/$id"
        val j = JSONObject(apiGet(path))
        val title = j.optString("title", "SoundCloud プレイリスト")
        val author = j.optJSONObject("user")?.optString("username")?.ifEmpty { null } ?: "SoundCloud"
        val thumb = highResArt(j.optString("artwork_url").takeIf { it.isNotEmpty() && it != "null" })
            ?: highResArt(j.optString("calculated_artwork_url").takeIf { it.isNotEmpty() && it != "null" })
        val rawTracks = j.optJSONArray("tracks").objs()
        // SoundCloud playlists include full JSON for the first ~5 tracks and stub {id} for the rest; hydrate stubs in batch
        val parsedById = HashMap<Long, Song>()
        val missingIds = ArrayList<Long>()
        val orderedIds = ArrayList<Long>()
        for (t in rawTracks) {
            val tid = t.optLong("id", 0L)
            if (tid <= 0L) continue
            orderedIds.add(tid)
            val s = parseTrack(t)
            if (s != null) parsedById[tid] = s else missingIds.add(tid)
        }
        missingIds.chunked(40).forEach { chunk ->
            try {
                val arr = JSONArray(apiGet("/tracks?ids=${chunk.joinToString(",")}"))
                arr.objs().forEach { o -> parseTrack(o)?.let { parsedById[o.optLong("id")] = it } }
            } catch (e: Throwable) { Log.w(TAG, "hydrate tracks", e) }
        }
        val songs = orderedIds.mapNotNull { parsedById[it] }
        return BrowsePage(
            title = title,
            subtitle = "$author • ${songs.size}曲",
            description = j.optString("description").takeIf { it != "null" } ?: "",
            thumb = thumb ?: songs.firstOrNull()?.thumb,
            songs = songs
        )
    }

    fun trendingTracks(genre: String = "soundcloud:genres:all-music", limit: Int = 20): List<Song> {
        val enc = URLEncoder.encode(genre, "UTF-8")
        val j = JSONObject(apiGet("/charts?kind=trending&genre=$enc&limit=$limit"))
        return j.optJSONArray("collection").objs().mapNotNull { parseTrack(it.optJSONObject("track")) }
    }

    /** Builds SoundCloud home shelves (trending songs + curated selections + signed-in likes/playlists). */
    fun homeShelves(compact: Boolean = false): List<Shelf> {
        val out = ArrayList<Shelf>()
        try {
            val trending = trendingTracks(limit = if (compact) 12 else 20)
            if (trending.isNotEmpty()) out.add(Shelf("SoundCloud トレンド", trending, "注目のトラック", listStyle = true))
        } catch (e: Throwable) { Log.w(TAG, "SC trending failed", e) }

        if (Prefs.scLoggedIn && !compact) {
            try {
                val likes = likedTracks(limit = 16)
                if (likes.isNotEmpty()) out.add(Shelf("SoundCloud いいね", likes, listStyle = true))
            } catch (_: Throwable) { }
            try {
                val pls = userPlaylists(limit = 16)
                if (pls.isNotEmpty()) out.add(Shelf("あなたの SoundCloud プレイリスト", pls))
            } catch (_: Throwable) { }
        }

        try {
            val j = JSONObject(apiGet("/mixed-selections?limit=${if (compact) 2 else 6}"))
            j.optJSONArray("collection").objs().forEach { sel ->
                val title = sel.optString("title").ifEmpty { return@forEach }
                val desc = sel.optString("description").takeIf { it.isNotEmpty() && it != "null" }
                val items = sel.obj("items")?.optJSONArray("collection").objs().mapNotNull { itObj ->
                    val kind = itObj.optString("kind")
                    if (kind == "track") {
                        parseTrack(itObj)
                    } else {
                        val pid = itObj.optString("urn").ifEmpty { itObj.optString("id") }
                        val t = itObj.optString("title").ifEmpty { return@mapNotNull null }
                        val art = highResArt(itObj.optString("artwork_url").takeIf { it.isNotEmpty() && it != "null" })
                            ?: highResArt(itObj.optString("calculated_artwork_url").takeIf { it.isNotEmpty() && it != "null" })
                            ?: itObj.optJSONArray("tracks").objs().firstNotNullOfOrNull { highResArt(it.optString("artwork_url")) }
                        val sub = itObj.optJSONObject("user")?.optString("username")?.ifEmpty { null }
                            ?: itObj.optString("description").takeIf { it.isNotEmpty() && it != "null" }
                            ?: "SoundCloud"
                        if (pid.isEmpty()) null else Playlist("$PLAYLIST_PREFIX$pid", t, sub, art)
                    }
                }
                if (items.isNotEmpty()) out.add(Shelf(title, items, desc))
            }
        } catch (e: Throwable) { Log.w(TAG, "SC selections failed", e) }
        return out
    }

    fun like(trackId: String, like: Boolean) {
        val tok = sanitizeOAuthToken(Prefs.scToken) ?: ""
        val uid = if (tok.isNotEmpty()) ensureUserId() else 0L
        if (uid <= 0L || tok.isEmpty()) throw RuntimeException("SoundCloud にログインしてください")
        val emptyJson = RequestBody.create(MediaType.parse("application/json; charset=utf-8"), "")
        var captchaDetected = false
        try {
            executeApiWithRecovery(
                rawToken = tok,
                requireAuth = true,
                isTokenKnownDead = { false },
                onTokenDead = { dead -> deadOAuthToken = dead },
                onTokenAlive = { alive -> if (deadOAuthToken == alive) deadOAuthToken = null },
                getClientId = { force, failedCid, exclude -> ensureClientId(force, failedCid, exclude) },
                perform = { cid, oauthTok ->
                    val url = "$API/users/$uid/track_likes/$trackId?client_id=$cid"
                    val rb = Request.Builder().url(url)
                        .header("User-Agent", Http.desktopUA)
                        .header("Accept", "application/json, text/javascript, */*; q=0.01")
                        .header("Authorization", "OAuth ${oauthTok ?: tok}")
                        .header("Origin", "https://soundcloud.com")
                        .header("Referer", "https://soundcloud.com/")
                    if (like) rb.put(emptyJson) else rb.delete()
                    Http.client.newCall(rb.build()).execute().use { r ->
                        val bodyStr = try { r.body()?.string().orEmpty() } catch (_: Throwable) { "" }
                        if (!r.isSuccessful && (bodyStr.contains("captcha", ignoreCase = true) || bodyStr.contains("captcha-delivery", ignoreCase = true))) {
                            captchaDetected = true
                        }
                        ApiHttpResult(r.code(), bodyStr)
                    }
                },
            )
        } catch (e: Throwable) {
            if (captchaDetected) {
                throw IOException("SoundCloud 側でボット確認 (CAPTCHA) が求められたため高評価を反映できませんでした")
            }
            throw e
        }
    }

    internal data class TranscodingMeta(
        val protocol: String,
        val mimeType: String,
        val quality: String,
        val snipped: Boolean,
    )

    /** Ranks playable SoundCloud transcoding indices: HQ (256k AAC) > AAC fMP4 > progressive MP3 > HLS MP3, avoiding snipped previews when full tracks exist. */
    internal fun orderTranscodingIndices(transcodings: List<TranscodingMeta>, lowQuality: Boolean): List<Int> {
        val supported = transcodings.indices.filter { idx ->
            val tc = transcodings[idx]
            (tc.protocol == "progressive" || tc.protocol == "hls") &&
                (tc.mimeType.contains("mp4") || tc.mimeType.contains("mpeg") || tc.mimeType.contains("aac"))
        }
        val full = supported.filterNot { transcodings[it].snipped }.ifEmpty { supported }
        fun score(idx: Int): Int {
            val tc = transcodings[idx]
            val isHq = tc.quality == "hq"
            val isAac = tc.mimeType.contains("mp4") || tc.mimeType.contains("aac")
            return if (lowQuality) {
                (if (!isHq) 40 else 0) + (if (isAac) 20 else 10) + (if (tc.protocol == "progressive") 5 else 0)
            } else {
                (if (isHq) 100 else 0) + (if (isAac) 25 else 10) + (if (tc.protocol == "progressive") 5 else 0)
            }
        }
        return full.sortedByDescending(::score)
    }

    private fun orderTranscodings(transcodings: List<JSONObject>, lowQuality: Boolean): List<JSONObject> {
        val metas = transcodings.map { tc ->
            val f = tc.obj("format")
            TranscodingMeta(
                protocol = f?.optString("protocol") ?: "",
                mimeType = f?.optString("mime_type") ?: "",
                quality = tc.optString("quality"),
                snipped = tc.optBoolean("snipped", false),
            )
        }
        return orderTranscodingIndices(metas, lowQuality).map { transcodings[it] }
    }

    sealed class PlaybackSource {
        data class CachedFile(val stream: Stream, val file: File) : PlaybackSource()
        data class Progressive(val stream: Stream, val track: StreamProxy.ProgressiveTrack) : PlaybackSource()
        data class Hls(val stream: Stream, val track: StreamProxy.HlsTrack) : PlaybackSource()
    }

    /** Probes total byte length and HTTP Range support for progressive SoundCloud MP3 URLs (1-byte probe). */
    private fun probeRangeLength(url: String): Long {
        val req = Request.Builder().url(url)
            .header("User-Agent", Http.desktopUA)
            .header("Range", "bytes=0-0")
            .build()
        return try {
            Http.streamClient.newCall(req).execute().use { r ->
                if (r.code() == 206) {
                    val cr = r.header("Content-Range") ?: ""
                    val total = cr.substringAfter('/', "").trim().toLongOrNull()
                    if (total != null && total > 4096L) return total
                }
                -1L
            }
        } catch (_: Throwable) { -1L }
    }

    /**
     * Streaming-first SoundCloud resolver:
     * - Fully cached local files play immediately (0 ms).
     * - Progressive MP3 streams via 256 KB block-indexed [StreamProxy.ProgressiveTrack] with HTTP Range seek priority.
     * - HLS fMP4/MP3 streams via [StreamProxy.HlsTrack]: starts immediately after downloading ONLY the target segment at
     *   [startMs] (~0.25s even for 1–2 hour mixes!), downloads ahead in background, and re-targets instantly on seek.
     */
    fun resolveForPlayback(
        ctx: Context,
        trackId: String,
        videoId: String,
        metered: Boolean,
        startMs: Long = 0L,
        knownDurationMs: Long = 0L,
        permalinkUrl: String = "",
        onProgress: (Float) -> Unit,
        isCancelled: () -> Boolean,
    ): PlaybackSource {
        val dir = File(ctx.cacheDir, "stream").apply { mkdirs() }
        // Fast path: play complete local cache immediately with zero network dependency (works even offline or on API errors)
        val cachedAac = File(dir, "sc_${trackId}.aac").takeIf { it.exists() && it.length() > 4096L }
        if (cachedAac != null) {
            cachedAac.setLastModified(System.currentTimeMillis())
            onProgress(1f)
            val s = Stream("", 0, "audio/aac", cachedAac.length(), -1, -1, -1, knownDurationMs.coerceAtLeast(0L), 0.0, "SOUNDCLOUD", System.currentTimeMillis() + 3600_000, Http.desktopUA)
            return PlaybackSource.CachedFile(s, cachedAac)
        }
        val cachedMp3 = File(dir, "sc_${trackId}.mp3").takeIf { it.exists() && it.length() > 4096L }
        if (cachedMp3 != null) {
            cachedMp3.setLastModified(System.currentTimeMillis())
            onProgress(1f)
            val s = Stream("", 0, "audio/mpeg", cachedMp3.length(), -1, -1, -1, knownDurationMs.coerceAtLeast(0L), 0.0, "SOUNDCLOUD", System.currentTimeMillis() + 3600_000, Http.desktopUA)
            return PlaybackSource.CachedFile(s, cachedMp3)
        }

        val secretTok = synchronized(secretTokenCache) { secretTokenCache[trackId] } ?: secretTokenFromPermalink(permalinkUrl)
        val trackPath = if (!secretTok.isNullOrEmpty()) "/tracks/$trackId?secret_token=${URLEncoder.encode(secretTok, "UTF-8")}" else "/tracks/$trackId"
        val j = JSONObject(apiGet(trackPath))
        rememberDesc(trackId, j.optString("description"))
        val durMs = j.optLong("duration", 0L).coerceAtLeast(knownDurationMs.coerceAtLeast(0L))

        val trackAuth = j.optString("track_authorization")
        val transcodings = j.optJSONObject("media")?.optJSONArray("transcodings").objs()
        if (transcodings.isEmpty()) throw RuntimeException("SoundCloud の音声ストリームが見つかりません")

        val ordered = orderTranscodings(transcodings, Prefs.lowQuality)

        var lastErr: Throwable? = null
        for (tc in ordered) {
            if (isCancelled()) throw IOException("cancelled")
            try {
                val proto = tc.obj("format")?.optString("protocol") ?: ""
                val mime = tc.obj("format")?.optString("mime_type") ?: "audio/mpeg"
                val tcUrl = tc.optString("url")
                if (tcUrl.isEmpty()) continue
                val resolveBase = if (trackAuth.isNotEmpty()) {
                    val sep = if (tcUrl.contains('?')) '&' else '?'
                    "$tcUrl${sep}track_authorization=${URLEncoder.encode(trackAuth, "UTF-8")}"
                } else tcUrl
                val mediaUrl = JSONObject(apiGetUrl(resolveBase, requireAuth = false)).optString("url")
                if (mediaUrl.isEmpty()) continue

                if (proto == "progressive") {
                    val totalLen = probeRangeLength(mediaUrl)
                    if (totalLen > 4096L) {
                        val s = Stream(mediaUrl, 9001, "audio/mpeg", totalLen, -1, -1, -1, durMs, 0.0, "SC_PROG", System.currentTimeMillis() + 3600_000, Http.desktopUA)
                        val pt = StreamProxy.prepareProgressive(videoId, s, metered, onProgress, isCancelled)
                        if (pt != null) return PlaybackSource.Progressive(s, pt)
                    }
                    // Fallback if CDN does not accept HTTP Range header
                    val out = File(dir, "sc_${trackId}.mp3")
                    downloadFile(mediaUrl, out, onProgress, isCancelled)
                    val s = Stream(mediaUrl, 0, "audio/mpeg", out.length(), -1, -1, -1, durMs, 0.0, "SOUNDCLOUD", System.currentTimeMillis() + 3600_000, Http.desktopUA)
                    return PlaybackSource.CachedFile(s, out)
                }

                // HLS manifest -> instant streaming from startMs segment + background lookahead + seek-anywhere download!
                val m3u8 = Http.streamClient.newCall(Request.Builder().url(mediaUrl).header("User-Agent", Http.desktopUA).build()).execute().use { r ->
                    if (!r.isSuccessful) throw IOException("SC m3u8 HTTP ${r.code()}")
                    r.body()?.string() ?: ""
                }
                val (initUri, segs) = parseM3u8Timed(m3u8, durMs)
                if (segs.isEmpty()) continue

                val isFmp4 = initUri != null || mime.contains("mp4")
                val target = File(dir, if (isFmp4) "sc_${trackId}.aac" else "sc_${trackId}.mp3")
                val initBytes = initUri?.let { fetchBytes(it) }
                val mp4Info = initBytes?.let { Mp4.parseHeader(it) }
                val estTotalMs = maxOf(durMs, segs.last().let { it.startMs + it.durationMs })
                val hlsTrack = StreamProxy.HlsTrack(
                    videoId = videoId,
                    target = target,
                    isAdts = isFmp4,
                    mp4Info = mp4Info,
                    initBytes = initBytes,
                    segments = segs,
                    totalDurationMs = estTotalMs,
                    ua = Http.desktopUA,
                )
                if (!hlsTrack.prepareFrom(startMs, metered, onProgress, isCancelled)) {
                    hlsTrack.cancel()
                    if (isCancelled()) throw IOException("cancelled")
                    continue
                }
                val s = Stream(
                    url = mediaUrl,
                    itag = 0,
                    mime = if (isFmp4) "audio/aac" else "audio/mpeg",
                    contentLength = -1L,
                    initEnd = -1,
                    indexStart = -1,
                    indexEnd = -1,
                    durationMs = estTotalMs,
                    loudnessDb = 0.0,
                    client = "SC_HLS",
                    expiresAt = System.currentTimeMillis() + 3600_000,
                    userAgent = Http.desktopUA,
                )
                return PlaybackSource.Hls(s, hlsTrack)
            } catch (e: Throwable) {
                lastErr = e
                Log.w(TAG, "SC transcoding failed", e)
            }
        }
        throw RuntimeException(lastErr?.message ?: "SoundCloud の曲を再生できませんでした")
    }

    private fun fetchBytes(url: String): ByteArray {
        val req = Request.Builder().url(url).header("User-Agent", Http.desktopUA).build()
        var lastErr: IOException? = null
        for (attempt in 0 until 3) {
            try {
                Http.streamClient.newCall(req).execute().use { r ->
                    if (!r.isSuccessful) throw IOException("HTTP ${r.code()}")
                    return r.body()!!.bytes()
                }
            } catch (e: IOException) {
                lastErr = e
                try { Thread.sleep(200L * (attempt + 1)) } catch (_: InterruptedException) { throw IOException("interrupted") }
            }
        }
        throw lastErr ?: IOException("segment fetch failed")
    }

    private fun downloadFile(url: String, target: File, onProgress: (Float) -> Unit, isCancelled: () -> Boolean) {
        val part = File(target.parentFile, "${target.name}.${System.nanoTime()}.part")
        val req = Request.Builder().url(url).header("User-Agent", Http.desktopUA).build()
        try {
            Http.streamClient.newCall(req).execute().use { r ->
                if (!r.isSuccessful) throw IOException("HTTP ${r.code()}")
                val body = r.body()!!
                val total = body.contentLength()
                val inp = body.byteStream()
                val buf = ByteArray(32 * 1024)
                var got = 0L
                BufferedOutputStream(FileOutputStream(part), 64 * 1024).use { out ->
                    while (true) {
                        if (isCancelled()) throw IOException("cancelled")
                        val n = inp.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        got += n
                        if (total > 0L) onProgress((got.toFloat() / total.toFloat()).coerceIn(0f, 1f))
                    }
                    out.flush()
                }
            }
            if (target.exists()) target.delete()
            part.renameTo(target)
            onProgress(1f)
        } catch (e: Throwable) {
            part.delete()
            throw e
        }
    }
}
