package app.soniva.net

import app.soniva.SonivaRuntime
import app.soniva.Prefs
import app.soniva.model.Account
import app.soniva.model.Album
import app.soniva.model.Artist
import app.soniva.model.BrowsePage
import app.soniva.model.Category
import app.soniva.model.Chip
import app.soniva.model.Endpoint
import app.soniva.model.HomePage
import app.soniva.model.Item
import app.soniva.model.Playlist
import app.soniva.model.Ref
import app.soniva.model.SearchResult
import app.soniva.model.Shelf
import app.soniva.model.Song
import app.soniva.model.Stream
import app.soniva.model.WatchQueue
import okhttp3.MediaType
import okhttp3.Request
import okhttp3.RequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID

// ---------- JSON helpers ----------
fun Any?.at(vararg path: Any): Any? {
    var cur: Any? = this
    for (p in path) {
        cur = when {
            cur is JSONObject && p is String -> cur.opt(p)
            cur is JSONArray && p is Int -> if (p >= 0 && p < cur.length()) cur.opt(p) else if (p < 0 && cur.length() + p >= 0) cur.opt(cur.length() + p) else null
            else -> null
        }
        if (cur == null) return null
    }
    return cur
}
fun Any?.obj(vararg path: Any): JSONObject? = at(*path) as? JSONObject
fun Any?.arr(vararg path: Any): JSONArray? = at(*path) as? JSONArray
fun Any?.str(vararg path: Any): String? = (at(*path) as? String)
fun JSONArray?.objs(): List<JSONObject> = if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }
fun JSONObject?.runsText(): String = this?.optJSONArray("runs").objs().joinToString("") { it.optString("text") }
    .ifEmpty { this?.optString("simpleText") ?: "" }

data class YtmChannel(
    val name: String,
    val handle: String,
    val photo: String,
    val pageId: String = "",
    val email: String = "",
    val selected: Boolean = false,
    val hasChannel: Boolean = true,
)

/**
 * Tracks a single YouTube Music playback session's exact listened intervals (`[st, et]`)
 * and monotonic real-time elapsed seconds (`rt`) for official-spec `/api/stats/playback`
 * and `/api/stats/watchtime` pings (10s initial confirm -> 30s periodic heartbeats, plus
 * flush on pause/seek/finish without prematurely closing the session on pause).
 */
class WatchtimeSession(
    val videoId: String,
    val cpn: String,
    val playbackUrl: String?,
    val watchtimeUrl: String?,
    val durationSec: Int,
    private val startUptimeMs: Long,
    initialPosMs: Long = 0L,
) {
    data class Ping(
        val isInitial: Boolean,
        val startSec: Double,
        val endSec: Double,
        val cmtSec: Double,
        val rtSec: Double,
        val state: String,
        val isFinal: Boolean,
    )

    private var segStartSec: Double = clampMediaSec(initialPosMs)
    private var segStartUptimeMs: Long = startUptimeMs
    private var playing: Boolean = true
    private var totalReportedSec: Double = 0.0
    var finished: Boolean = false
        private set

    fun initialPing(): Ping = Ping(
        isInitial = true,
        startSec = segStartSec,
        endSec = segStartSec,
        cmtSec = segStartSec,
        rtSec = 0.0,
        state = "playing",
        isFinal = false,
    )

    /** Flushes elapsed playback since last flush if playing and >= [minDeltaSec]. */
    fun flush(
        posMs: Long,
        nowMs: Long,
        nextState: String = "playing",
        isFinal: Boolean = false,
        minDeltaSec: Double = 1.0,
    ): Ping? {
        if (finished) return null
        val rt = ((nowMs - startUptimeMs).coerceAtLeast(1L)) / 1000.0
        val rawPos = clampMediaSec(posMs)
        val ping = if (playing) {
            val wallDelta = ((nowMs - segStartUptimeMs).coerceAtLeast(0L)) / 1000.0
            val rawEnd = rawPos.coerceAtLeast(segStartSec)
            // Guard against spurious decoder/seek position jumps exceeding real elapsed time
            val boundedEnd = if (wallDelta > 0.0 && rawEnd - segStartSec > wallDelta + 3.0) {
                val cap = segStartSec + wallDelta
                if (durationSec > 0) minOf(cap, durationSec.toDouble()) else cap
            } else rawEnd
            val delta = boundedEnd - segStartSec
            if (delta >= minDeltaSec) {
                val st = segStartSec
                segStartSec = boundedEnd
                segStartUptimeMs = nowMs
                totalReportedSec += delta
                Ping(false, st, boundedEnd, boundedEnd, rt, nextState, isFinal)
            } else if (isFinal && totalReportedSec > 0.0) {
                Ping(false, rawPos, rawPos, rawPos, rt, "paused", true)
            } else null
        } else if (isFinal && totalReportedSec > 0.0) {
            Ping(false, rawPos, rawPos, rawPos, rt, "paused", true)
        } else null

        if (isFinal) {
            finished = true
            playing = false
        } else if (nextState == "paused") {
            playing = false
        }
        return ping
    }

    fun onResume(posMs: Long, nowMs: Long) {
        if (finished) return
        segStartSec = clampMediaSec(posMs)
        segStartUptimeMs = nowMs
        playing = true
    }

    fun onSeek(fromPosMs: Long, toPosMs: Long, nowMs: Long): Ping? {
        if (finished) return null
        val flushed = if (playing) flush(fromPosMs, nowMs, nextState = "playing", isFinal = false, minDeltaSec = 1.5) else null
        segStartSec = clampMediaSec(toPosMs)
        segStartUptimeMs = nowMs
        return flushed
    }

    private fun clampMediaSec(posMs: Long): Double {
        val s = (posMs.coerceAtLeast(0L)) / 1000.0
        return if (durationSec > 0) minOf(s, durationSec.toDouble()) else s
    }

    companion object {
        const val FIRST_HEARTBEAT_MS = 10_000L
        const val PERIODIC_HEARTBEAT_MS = 30_000L
    }
}

object YTM {
    private const val TAG = "YTM"
    private val JSON = MediaType.parse("application/json; charset=utf-8")
    const val WEB_REMIX_VERSION = "1.20251201.01.00"
    const val VR_VERSION = "1.65.10"
    const val VR_UA = "com.google.android.apps.youtube.vr.oculus/1.65.10 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip"
    const val VR_PICO_UA = "com.google.android.apps.youtube.vr.pico/1.65.10 (Linux; U; Android 12; A8110 Build/SQ3A.220605.009.A1) gzip"
    const val IOS_VERSION = "20.10.4"
    const val IOS_UA = "com.google.ios.youtube/20.10.4 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)"
    const val VISIONOS_VERSION = "0.1"
    const val VISIONOS_UA = "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.4 Safari/605.1.15"
    const val ANDROID_MUSIC_VERSION = "7.29.52"
    const val ANDROID_MUSIC_UA = "com.google.android.apps.youtube.music/7.29.52 (Linux; U; Android 14) gzip"

    @Volatile private var swVisitorData: String = ""
    @Volatile private var preferredClient: String = "VISIONOS"
    @Volatile private var serverTimeOffsetMs: Long = 0L
    private val cookieMergeLock = Any()
    private val descCache = object : LinkedHashMap<String, String>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean = size > 60
    }

    /** Returns the cached YouTube video description (harvested during stream()), fetching once via player if needed. */
    fun videoDescription(videoId: String): String? {
        synchronized(descCache) { descCache[videoId] }?.let { return it.ifBlank { null } }
        return try {
            val vd = ensureSwVisitor(force = false)
            val j = playerVisionOS(videoId, vd)
            val desc = j.optJSONObject("videoDetails")?.optString("shortDescription").orEmpty()
            synchronized(descCache) { descCache[videoId] = desc }
            desc.ifBlank { null }
        } catch (_: Throwable) {
            null
        }
    }

    /** Warms visitorData in the background so the very first track play doesn't block on sw.js_data. */
    fun warmup() { ensureSwVisitor(force = false) }

    private fun fetchFreshSwVisitor(): String {
        for (swUrl in listOf("https://music.youtube.com/sw.js_data", "https://www.youtube.com/sw.js_data")) {
            try {
                val req = Request.Builder().url(swUrl)
                    .cacheControl(okhttp3.CacheControl.FORCE_NETWORK)
                    .header("User-Agent", Http.desktopUA)
                    .build()
                Http.client.newCall(req).execute().use { r ->
                    val raw = r.body()?.string()?.removePrefix(")]}'")?.trim() ?: return@use
                    val vd = JSONArray(raw).arr(0, 2, 0, 0)?.optString(13) ?: ""
                    if (vd.length > 60) return vd
                }
            } catch (t: Throwable) {
                SonivaRuntime.logW(TAG, "sw.js_data failed ($swUrl)", t)
            }
        }
        return ""
    }

    private fun ensureSwVisitor(force: Boolean = false): String {
        if (!force && swVisitorData.length > 60) return swVisitorData
        if (!force && Prefs.visitorData.length > 60) { swVisitorData = Prefs.visitorData; return swVisitorData }
        val fresh = fetchFreshSwVisitor()
        if (fresh.length > 60) {
            swVisitorData = fresh
            if (!force || Prefs.visitorData.length <= 60) Prefs.visitorData = fresh
            return fresh
        }
        return Prefs.visitorData
    }

    val hl: String
        get() = when (Prefs.contentRegion) {
            0 -> "ja"
            1 -> "en"
            else -> Locale.getDefault().language.let { if (it == "zh") "zh-TW" else it }.ifEmpty { "ja" }
        }
    val gl: String
        get() = when (Prefs.contentRegion) {
            0 -> "JP"
            1 -> "US"
            else -> Locale.getDefault().country.ifEmpty { "JP" }
        }

    private fun webContext(pageId: String = Prefs.ytPageId): JSONObject = JSONObject().put("client", JSONObject().apply {
        put("clientName", "WEB_REMIX"); put("clientVersion", WEB_REMIX_VERSION)
        put("hl", hl); put("gl", gl)
        if (Prefs.visitorData.isNotEmpty()) put("visitorData", Prefs.visitorData)
    }).put("user", JSONObject().apply {
        put("lockedSafetyMode", false)
        if (pageId.isNotEmpty()) put("onBehalfOfUser", pageId)
    })

    private fun sha1(s: String): String = MessageDigest.getInstance("SHA-1").digest(s.toByteArray()).joinToString("") { String.format("%02x", it) }

    private fun cookieValue(cookie: String, name: String): String? =
        cookie.split(";").map { it.trim() }.firstOrNull { it.startsWith("$name=") }?.substringAfter("=")

    /** Pure-Kotlin cookie merger persisting Google's rotated Set-Cookie values (e.g. __Secure-1PSIDTS / SAPISID) without losing existing pairs. */
    fun mergeCookies(existing: String, setCookieHeaders: List<String>): String {
        if (setCookieHeaders.isEmpty()) return existing
        val map = LinkedHashMap<String, String>()
        existing.split(";").forEach { raw ->
            val part = raw.trim()
            val eq = part.indexOf('=')
            if (eq > 0) map[part.substring(0, eq).trim()] = part.substring(eq + 1).trim()
        }
        var changed = false
        for (hdr in setCookieHeaders) {
            val first = hdr.substringBefore(';').trim()
            val eq = first.indexOf('=')
            if (eq <= 0) continue
            val k = first.substring(0, eq).trim()
            val v = first.substring(eq + 1).trim()
            if (k.isEmpty() || v.isEmpty() || v.equals("EXPIRED", ignoreCase = true)) continue
            if (map[k] != v) {
                map[k] = v
                changed = true
            }
        }
        return if (!changed) existing else map.entries.joinToString("; ") { "${it.key}=${it.value}" }
    }

    /** Merges two raw Cookie header strings (e.g. music.youtube.com + www.youtube.com), giving precedence to [primary]. */
    fun mergeCookieStrings(primary: String, secondary: String): String {
        if (secondary.isBlank()) return primary.trim()
        if (primary.isBlank()) return secondary.trim()
        val map = LinkedHashMap<String, String>()
        fun ingest(raw: String) {
            raw.split(";").forEach { item ->
                val p = item.trim()
                val eq = p.indexOf('=')
                if (eq > 0) {
                    val k = p.substring(0, eq).trim()
                    val v = p.substring(eq + 1).trim()
                    if (k.isNotEmpty() && v.isNotEmpty()) map[k] = v
                }
            }
        }
        ingest(secondary)
        ingest(primary)
        return map.entries.joinToString("; ") { "${it.key}=${it.value}" }
    }

    private fun updateServerTimeFromResponse(r: okhttp3.Response) {
        try {
            val d = r.headers().getDate("Date") ?: return
            serverTimeOffsetMs = d.time - System.currentTimeMillis()
        } catch (_: Throwable) { }
    }

    private fun persistRotatedCookies(setCookies: List<String>) {
        if (setCookies.isEmpty()) return
        synchronized(cookieMergeLock) {
            val cur = Prefs.ytCookie
            if (!cur.contains("SAPISID")) return
            val merged = mergeCookies(cur, setCookies)
            if (merged != cur) {
                Prefs.ytCookie = merged
                app.soniva.auth.Accounts.syncActiveCredentials()
            }
        }
    }

    fun authHeader(
        cookie: String = Prefs.ytCookie,
        origin: String = "https://music.youtube.com",
        singleSchemeOnly: Boolean = false,
    ): String? {
        val sap = cookieValue(cookie, "SAPISID")
        val p1 = cookieValue(cookie, "__Secure-1PAPISID")
        val p3 = cookieValue(cookie, "__Secure-3PAPISID")
        val base = sap ?: p3 ?: p1 ?: return null
        val ts = (System.currentTimeMillis() + serverTimeOffsetMs) / 1000
        if (singleSchemeOnly) return "SAPISIDHASH ${ts}_${sha1("$ts $base $origin")}"
        val parts = ArrayList<String>(3)
        parts.add("SAPISIDHASH ${ts}_${sha1("$ts $base $origin")}")
        if (!p1.isNullOrEmpty()) parts.add("SAPISID1PHASH ${ts}_${sha1("$ts $p1 $origin")}")
        if (!p3.isNullOrEmpty()) parts.add("SAPISID3PHASH ${ts}_${sha1("$ts $p3 $origin")}")
        return parts.joinToString(" ")
    }

    fun isWriteAuthEndpoint(endpoint: String): Boolean =
        endpoint.startsWith("like/") || endpoint == "playlist/create" || endpoint == "browse/edit_playlist"

    data class TvRoute(val useTv: Boolean, val mappedBrowseId: String? = null)

    fun resolveTvRoute(endpoint: String, browseId: String): TvRoute = when {
        endpoint == "account/account_menu" || endpoint == "account/accounts_list" || endpoint.startsWith("like/") ||
            endpoint == "playlist/create" || endpoint == "browse/edit_playlist" ||
            endpoint == "player" -> TvRoute(true)
        endpoint == "browse" && (browseId == "FEmusic_liked_videos" || browseId == "VLLM" || browseId == "VLLL") ->
            TvRoute(true, if (browseId == "FEmusic_liked_videos") "VLLM" else browseId)
        endpoint == "browse" && browseId == "FEmusic_history" -> TvRoute(true, "FEhistory")
        endpoint == "browse" && (browseId == "FEmusic_liked_playlists" || browseId == "FEmusic_library_landing") ->
            TvRoute(true, "FElibrary")
        endpoint == "browse" && browseId.startsWith("VLPL") -> TvRoute(true)
        else -> TvRoute(false)
    }

    fun post(endpoint: String, body: JSONObject, query: String = "", auth: Boolean = true): JSONObject {
        val cookie = Prefs.ytCookie
        val useCookie = auth && cookie.contains("SAPISID")
        if (useCookie) return postWebRemix(endpoint, body, query, true, cookie, null)
        if (auth && Prefs.ytOAuthRefresh.isNotEmpty()) {
            val bid = body.optString("browseId")
            val route = resolveTvRoute(endpoint, bid)
            if (route.useTv) {
                val bearer = TvAuth.ensureAccessToken() ?: TvAuth.ensureAccessToken(forceRefresh = true)
                if (bearer != null) {
                    val tvBody = if (route.mappedBrowseId != null && route.mappedBrowseId != bid)
                        JSONObject(body.toString()).put("browseId", route.mappedBrowseId)
                    else body
                    return try {
                        postTv(endpoint, tvBody, query, bearer)
                    } catch (e: Throwable) {
                        if (endpoint == "browse" && route.mappedBrowseId == "VLLM")
                            postTv(endpoint, JSONObject(body.toString()).put("browseId", "VLLL"), query, bearer)
                        else throw e
                    }
                } else if (isWriteAuthEndpoint(endpoint)) {
                    throw RuntimeException("認証の有効期限が切れました (401)。設定から Google アカウントに再ログインしてください")
                }
            }
        }
        if (auth && isWriteAuthEndpoint(endpoint)) {
            throw RuntimeException("Google アカウントにログインしてください (401)")
        }
        // WEB_REMIX rejects TV OAuth Bearer tokens with HTTP 400; call public endpoints unauthenticated.
        return postWebRemix(endpoint, body, query, false, "", null)
    }

    private fun postWebRemix(
        endpoint: String,
        body: JSONObject,
        query: String,
        useCookie: Boolean,
        cookie: String,
        bearer: String?,
        retryOn401: Boolean = true,
        singleSchemeAuth: Boolean = false,
        pageId: String = Prefs.ytPageId,
        persistCookies: Boolean = true,
    ): JSONObject {
        val effPageId = if (useCookie) pageId else ""
        val payload = JSONObject(body.toString()).put("context", webContext(effPageId))
        val url = "https://music.youtube.com/youtubei/v1/$endpoint?prettyPrint=false$query"
        val rb = Request.Builder().url(url)
            .post(RequestBody.create(JSON, payload.toString()))
            .header("User-Agent", Http.desktopUA)
            .header("X-YouTube-Client-Name", "67")
            .header("X-YouTube-Client-Version", WEB_REMIX_VERSION)
        if (Prefs.visitorData.isNotEmpty()) rb.header("X-Goog-Visitor-Id", Prefs.visitorData)
        if (useCookie) {
            rb.header("Origin", "https://music.youtube.com")
            rb.header("Referer", "https://music.youtube.com/")
            rb.header("X-Origin", "https://music.youtube.com")
            rb.header("Cookie", cookie)
            authHeader(cookie, singleSchemeOnly = singleSchemeAuth)?.let { rb.header("Authorization", it) }
            rb.header("X-Goog-AuthUser", "0")
            if (effPageId.isNotEmpty()) rb.header("X-Goog-PageId", effPageId)
        } else if (bearer != null) {
            rb.header("Authorization", "Bearer $bearer")
        } else {
            rb.header("Origin", "https://music.youtube.com")
            rb.header("Referer", "https://music.youtube.com/")
            rb.header("X-Origin", "https://music.youtube.com")
        }
        Http.client.newCall(rb.build()).execute().use { r ->
            updateServerTimeFromResponse(r)
            if (useCookie && persistCookies) persistRotatedCookies(r.headers("Set-Cookie"))
            val text = r.body()?.string() ?: ""
            if (r.code() == 401 && useCookie && retryOn401) {
                val freshCookie = if (persistCookies) Prefs.ytCookie.ifEmpty { cookie } else cookie
                return postWebRemix(
                    endpoint, body, query, true, freshCookie, null,
                    retryOn401 = false, singleSchemeAuth = true, pageId = pageId, persistCookies = persistCookies,
                )
            }
            if ((r.code() == 400 || r.code() == 401 || r.code() == 403) && bearer != null) {
                val route = resolveTvRoute(endpoint, body.optString("browseId"))
                return if (route.useTv) postTv(endpoint, body, query, bearer, pageId = pageId)
                else postWebRemix(endpoint, body, query, false, "", null, persistCookies = false)
            }
            if (!r.isSuccessful) {
                if (r.code() == 401 && isWriteAuthEndpoint(endpoint)) {
                    throw RuntimeException("認証エラー (401): Google セッションの期限切れの可能性があります。設定から再ログインしてください")
                }
                throw RuntimeException("HTTP ${r.code()} $endpoint: ${text.take(200)}")
            }
            val j = JSONObject(text)
            j.str("responseContext", "visitorData")?.let { if (persistCookies && Prefs.visitorData.isEmpty()) Prefs.visitorData = it }
            return j
        }
    }

    fun postTv(
        endpoint: String,
        body: JSONObject,
        query: String,
        bearer: String,
        allowRefreshRetry: Boolean = true,
        pageId: String = Prefs.ytPageId,
    ): JSONObject {
        val tvCtx = JSONObject().put("client", JSONObject().apply {
            put("clientName", "TVHTML5"); put("clientVersion", TvAuth.TV_VERSION)
            put("hl", hl); put("gl", gl)
        }).put("user", JSONObject().apply {
            put("lockedSafetyMode", false)
            if (pageId.isNotEmpty()) put("onBehalfOfUser", pageId)
        })
        val payload = JSONObject(body.toString()).put("context", tvCtx)
        val url = "https://www.youtube.com/youtubei/v1/$endpoint?prettyPrint=false$query"
        val rb = Request.Builder().url(url)
            .post(RequestBody.create(JSON, payload.toString()))
            .header("User-Agent", TvAuth.UA)
            .header("X-YouTube-Client-Name", "7")
            .header("X-YouTube-Client-Version", TvAuth.TV_VERSION)
            .header("Authorization", "Bearer $bearer")
        if (pageId.isNotEmpty()) rb.header("X-Goog-PageId", pageId)
        if (Prefs.visitorData.isNotEmpty()) rb.header("X-Goog-Visitor-Id", Prefs.visitorData)
        Http.client.newCall(rb.build()).execute().use { r ->
            updateServerTimeFromResponse(r)
            val text = r.body()?.string() ?: ""
            if (r.code() == 401 && allowRefreshRetry) {
                val refreshed = TvAuth.ensureAccessToken(forceRefresh = true)
                if (refreshed != null && refreshed != bearer) {
                    return postTv(endpoint, body, query, refreshed, allowRefreshRetry = false, pageId = pageId)
                }
            }
            if (!r.isSuccessful) {
                if (r.code() == 401 && isWriteAuthEndpoint(endpoint)) {
                    throw RuntimeException("認証エラー (401): Google 連携の有効期限が切れました。設定から再ログインしてください")
                }
                throw RuntimeException("TV HTTP ${r.code()} $endpoint: ${text.take(200)}")
            }
            return JSONObject(text)
        }
    }

    private fun ctoken(t: String) = "&ctoken=${URLEncoder.encode(t, "UTF-8")}&continuation=${URLEncoder.encode(t, "UTF-8")}&type=next"

    // ---------- endpoints ----------

    fun home(params: String? = null): HomePage {
        val body = JSONObject().put("browseId", "FEmusic_home")
        if (params != null) body.put("params", params)
        val j = post("browse", body)
        val sl = j.obj("contents", "singleColumnBrowseResultsRenderer", "tabs", 0, "tabRenderer", "content", "sectionListRenderer")
        val chips = sl.arr("header", "chipCloudRenderer", "chips").objs().mapNotNull {
            val c = it.optJSONObject("chipCloudChipRenderer") ?: return@mapNotNull null
            val ep = c.obj("navigationEndpoint", "browseEndpoint")
            Chip(c.optJSONObject("text").runsText(), ep?.optString("params"), ep?.optString("browseId") ?: "FEmusic_home")
        }
        return HomePage(chips, parseShelves(sl?.optJSONArray("contents")), nextToken(sl))
    }

    fun homeContinuation(token: String): HomePage {
        val j = post("browse", JSONObject(), ctoken(token))
        val c = j.obj("continuationContents", "sectionListContinuation")
        return HomePage(emptyList(), parseShelves(c?.optJSONArray("contents")), nextToken(c))
    }

    fun browse(browseId: String, params: String? = null): BrowsePage {
        val body = JSONObject().put("browseId", browseId)
        if (params != null) body.put("params", params)
        return parseBrowse(post("browse", body), browseId)
    }

    /** Continuation for long playlist / album / library lists. Returns songs+items and next token. */
    fun continuation(token: String): Pair<List<Item>, String?> {
        val j = post("browse", JSONObject().put("continuation", token), ctoken(token))
        val items = collectItems(j.opt("continuationContents") ?: j.opt("onResponseReceivedActions"))
        return items to nextToken(j)
    }

    fun library(browseId: String): Pair<List<Item>, String?> {
        val j = post("browse", JSONObject().put("browseId", browseId))
        var items = collectItems(j.opt("contents")).filter { !(it is Playlist && it.browseId.isEmpty()) }
        if (browseId == "FEmusic_liked_playlists") {
            items = mergeLocalPlaylists(items, pruneConfirmed = true)
        }
        return items to nextToken(j.opt("contents"))
    }

    fun search(query: String, params: String? = null): SearchResult {
        val body = JSONObject().put("query", query)
        if (params != null) body.put("params", params)
        val j = post("search", body)
        val sl = j.obj("contents", "tabbedSearchResultsRenderer", "tabs", 0, "tabRenderer", "content", "sectionListRenderer")
        val contents = sl?.optJSONArray("contents")
        val shelves = parseShelves(contents)
        return SearchResult(shelves, shelves.flatMap { it.items }, nextToken(contents))
    }

    fun searchContinuation(token: String): SearchResult {
        val j = post("search", JSONObject(), ctoken(token))
        val c = j.obj("continuationContents", "musicShelfContinuation")
        val items = c?.optJSONArray("contents").objs().mapNotNull { parseItem(it) }
        return SearchResult(emptyList(), items, nextToken(c))
    }

    fun suggestions(input: String): List<String> {
        val j = post("music/get_search_suggestions", JSONObject().put("input", input))
        val out = ArrayList<String>()
        j.arr("contents").objs().forEach { sec ->
            sec.arr("searchSuggestionsSectionRenderer", "contents").objs().forEach { s ->
                s.obj("searchSuggestionRenderer", "suggestion")?.runsText()?.let { if (it.isNotEmpty()) out.add(it) }
                s.obj("historySuggestionRenderer", "suggestion")?.runsText()?.let { if (it.isNotEmpty()) out.add(it) }
            }
        }
        return out.distinct()
    }

    fun next(videoId: String?, playlistId: String? = null, params: String? = null, continuation: String? = null): WatchQueue {
        val body = JSONObject().put("isAudioOnly", true).put("enablePersistentPlaylistPanel", true).put("tunerSettingValue", "AUTOMIX_SETTING_NORMAL")
        if (videoId != null) body.put("videoId", videoId)
        if (playlistId != null) body.put("playlistId", playlistId)
        if (params != null) body.put("params", params)
        if (continuation != null) body.put("continuation", continuation)
        val j = post("next", body)
        val panel: JSONObject?
        var lyrics: String? = null; var related: String? = null
        if (continuation != null) {
            panel = j.obj("continuationContents", "playlistPanelContinuation")
        } else {
            val tabs = j.arr("contents", "singleColumnMusicWatchNextResultsRenderer", "tabbedRenderer", "watchNextTabbedResultsRenderer", "tabs")
            panel = tabs.obj(0, "tabRenderer", "content", "musicQueueRenderer", "content", "playlistPanelRenderer")
            tabs.objs().forEachIndexed { i, t ->
                val ep = t.obj("tabRenderer", "endpoint", "browseEndpoint")
                val unselectable = t.obj("tabRenderer")?.optBoolean("unselectable") == true
                if (ep != null && !unselectable) {
                    val id = ep.optString("browseId")
                    if (id.startsWith("MPLYt")) lyrics = id else if (i == 2 || id.startsWith("MPTRt")) related = id
                }
            }
        }
        val songs = panel?.optJSONArray("contents").objs().mapNotNull { parseItem(it) as? Song }
        val cont = panel.str("continuations", 0, "nextRadioContinuationData", "continuation")
            ?: panel.str("continuations", 0, "nextContinuationData", "continuation")
        return WatchQueue(songs, cont, lyrics, related, panel?.optString("playlistId"))
    }

    /** Fetches official YouTube Music time-synced lyrics via ANDROID_MUSIC client (timedLyricsModel). */
    fun timedLyrics(browseId: String): Pair<List<LyricLine>, String>? {
        val ctx = JSONObject().put("client", JSONObject().apply {
            put("clientName", "ANDROID_MUSIC")
            put("clientVersion", ANDROID_MUSIC_VERSION)
            put("androidSdkVersion", 34)
            put("osName", "Android")
            put("osVersion", "14")
            put("hl", hl); put("gl", gl)
            val vd = swVisitorData.ifEmpty { Prefs.visitorData }
            if (vd.isNotEmpty()) put("visitorData", vd)
        }).put("user", JSONObject().put("lockedSafetyMode", false))
        val payload = JSONObject().put("context", ctx).put("browseId", browseId)
        val rb = Request.Builder()
            .url("https://music.youtube.com/youtubei/v1/browse?prettyPrint=false")
            .post(RequestBody.create(JSON, payload.toString()))
            .header("User-Agent", ANDROID_MUSIC_UA)
            .header("X-YouTube-Client-Name", "21")
            .header("X-YouTube-Client-Version", ANDROID_MUSIC_VERSION)
            .header("Origin", "https://music.youtube.com")
        val vd = swVisitorData.ifEmpty { Prefs.visitorData }
        if (vd.isNotEmpty()) rb.header("X-Goog-Visitor-Id", vd)
        val cookie = Prefs.ytCookie
        if (cookie.contains("SAPISID")) {
            rb.header("Cookie", cookie)
            authHeader(cookie)?.let { rb.header("Authorization", it) }
        }
        val j = Http.client.newCall(rb.build()).execute().use { r ->
            if (!r.isSuccessful) return null
            JSONObject(r.body()?.string() ?: "{}")
        }
        // ANDROID_MUSIC may place timedLyricsData under contents OR frameworkUpdates.entityBatchUpdate.mutations
        val arr = (findKey(j, "timedLyricsData") as? JSONArray)
            ?: ((findKey(j, "timedLyricsModel") as? JSONObject)?.let { it.optJSONArray("lyricsData") ?: (findKey(it, "lyricsData") as? JSONArray) })
            ?: ((findKey(j, "timedLyricsRenderer") as? JSONObject)?.optJSONArray("lyricsData"))
            ?: return null
        val raw = ArrayList<LyricLine>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val text = o.optString("lyricLine").trim()
            if (text.isEmpty()) continue
            val cue = o.optJSONObject("cueRange") ?: continue
            val start = cue.optString("startTimeMilliseconds").toLongOrNull() ?: cue.optLong("startTimeMilliseconds", -1L)
            if (start < 0L) continue
            val end = cue.optString("endTimeMilliseconds").toLongOrNull() ?: cue.optLong("endTimeMilliseconds", start + 4000L)
            raw.add(LyricLine(start, maxOf(start + 300L, end), text))
        }
        if (raw.isEmpty()) return null
        raw.sortBy { it.startMs }
        val srcMsg = findKey(j, "sourceMessage")
        val footer = when (srcMsg) {
            is String -> srcMsg
            is JSONObject -> srcMsg.runsText()
            else -> ""
        }
        return raw to footer
    }

    fun lyrics(browseId: String): Pair<String, String>? {
        val j = post("browse", JSONObject().put("browseId", browseId))
        val shelf = findKey(j.opt("contents"), "musicDescriptionShelfRenderer") as? JSONObject ?: return null
        val text = shelf.optJSONObject("description").runsText()
        val footer = shelf.optJSONObject("footer").runsText()
        return if (text.isEmpty()) null else text to footer
    }

    fun related(browseId: String): List<Shelf> {
        val j = post("browse", JSONObject().put("browseId", browseId))
        return parseShelves(j.arr("contents", "sectionListRenderer", "contents"))
    }

    fun moods(): List<Shelf> {
        val j = post("browse", JSONObject().put("browseId", "FEmusic_moods_and_genres"))
        val sl = j.obj("contents", "singleColumnBrowseResultsRenderer", "tabs", 0, "tabRenderer", "content", "sectionListRenderer")
        return parseShelves(sl?.optJSONArray("contents"))
    }

    /** Pure-Kotlin detector for empty/placeholder YouTube channel names (JVM unit-tested). */
    fun isPlaceholderChannelName(name: String, byline: String = ""): Boolean {
        val n = name.trim()
        val b = byline.trim()
        if (n.isEmpty()) return true
        val norm = n.replace(" ", "").replace("\u3000", "").lowercase(Locale.ROOT)
        if (norm == "youtubeチャンネル" || norm == "youtubeアカウント" || norm == "チャンネルを作成" ||
            norm == "youtubechannel" || norm == "youtubeaccount" || norm == "createachannel" ||
            norm == "default"
        ) return true
        // Only treat byline as placeholder if it is specifically a "Create a channel" CTA rather than a real named account without videos
        if (b.contains("チャンネルを作成") || b.contains("create a channel", ignoreCase = true)) return true
        return false
    }

    /** Strips Google's XSSI response guard (`)]}'\n`) before JSON parsing (JVM unit-tested). */
    fun stripXssiPrefix(raw: String): String {
        val s = raw.trimStart()
        return if (s.startsWith(")]}'")) s.substring(4).trimStart('\r', '\n', ' ', '\t') else s
    }

    /** Pure-Kotlin Brand Account pageId extractor from YouTube's `datasyncIdToken` (`"<pageId>||<ownerGaiaId>"` -> `<pageId>`; primary `"<gaiaId>||"` -> `""`). */
    fun extractPageIdFromDatasync(datasyncIdToken: String): String {
        val idx = datasyncIdToken.indexOf("||")
        if (idx <= 0) return ""
        val left = datasyncIdToken.substring(0, idx).trim()
        val right = datasyncIdToken.substring(idx + 2).trim()
        return if (left.isNotEmpty() && right.isNotEmpty() && left != right) left else ""
    }

    /** Extracts `pageid=<id>` from YouTube's `accountSigninToken.signinUrl` as a fallback when `pageIdToken` is absent (JVM unit-tested). */
    fun extractPageIdFromSigninUrl(url: String): String {
        if (url.isEmpty()) return ""
        val qIdx = url.indexOf('?')
        val query = if (qIdx >= 0) url.substring(qIdx + 1) else url
        for (part in query.split('&')) {
            val eq = part.indexOf('=')
            if (eq <= 0) continue
            val k = part.substring(0, eq).trim()
            if (k.equals("pageid", ignoreCase = true)) {
                val v = try { java.net.URLDecoder.decode(part.substring(eq + 1).trim(), "UTF-8") } catch (_: Throwable) { part.substring(eq + 1).trim() }
                if (v.isNotEmpty() && v.all { it.isDigit() }) return v
            }
        }
        return ""
    }

    /** Extracts all valid YouTube channels (primary + Brand Accounts with their pageId) from `getAccountSwitcherEndpoint` or `account/accounts_list`. */
    fun parseChannelsList(j: JSONObject): List<YtmChannel> {
        val raw = ArrayList<YtmChannel>()

        fun extractTokenInfo(item: JSONObject): Pair<String, Boolean?> {
            var pageId = item.optString("pageId").trim()
            var tokenHasChannel: Boolean? = null
            val ep = item.obj("serviceEndpoint", "selectActiveIdentityEndpoint")
                ?: item.obj("navigationEndpoint", "selectActiveIdentityEndpoint")
            if (ep != null) {
                if (pageId.isEmpty()) pageId = ep.optString("delegatedSessionId").trim()
                val tokens = ep.optJSONArray("supportedTokens")
                if (tokens != null) {
                    for (i in 0 until tokens.length()) {
                        val t = tokens.optJSONObject(i) ?: continue
                        val pid = t.obj("pageIdToken")?.optString("pageId")?.trim().orEmpty()
                        if (pid.isNotEmpty()) pageId = pid
                        if (pageId.isEmpty()) {
                            val ds = t.obj("datasyncIdToken")?.optString("datasyncIdToken")?.trim().orEmpty()
                            val fromDs = extractPageIdFromDatasync(ds)
                            if (fromDs.isNotEmpty()) pageId = fromDs
                        }
                        if (pageId.isEmpty()) {
                            val sUrl = t.obj("accountSigninToken")?.optString("signinUrl")?.trim().orEmpty()
                            val fromUrl = extractPageIdFromSigninUrl(sUrl)
                            if (fromUrl.isNotEmpty()) pageId = fromUrl
                        }
                        val st = t.obj("accountStateToken")
                        if (st != null && st.has("hasChannel")) {
                            tokenHasChannel = st.optBoolean("hasChannel", true)
                        }
                    }
                }
            }
            return pageId to tokenHasChannel
        }

        fun ingestItem(item: JSONObject, sectionEmail: String) {
            if (item.optBoolean("isDisabled", false)) return
            val name = item.optJSONObject("accountName").runsText().trim()
            val byline = item.optJSONObject("accountByline").runsText().trim()
            val rawHandle = item.optJSONObject("channelHandle").runsText().trim()
            val handle = when {
                rawHandle.isNotEmpty() -> rawHandle
                byline.startsWith("@") -> byline
                else -> ""
            }
            val photo = item.arr("accountPhoto", "thumbnails").objs().lastOrNull()?.optString("url").orEmpty()
            val selected = item.optBoolean("isSelected", false)
            val (pageId, tokenHasChannel) = extractTokenInfo(item)
            val flagHasChannel = if (item.has("hasChannel")) item.optBoolean("hasChannel", true) else (tokenHasChannel ?: true)
            if (isPlaceholderChannelName(name, byline)) return
            val email = sectionEmail.ifEmpty { if (byline.contains("@") && !byline.startsWith("@")) byline else "" }
            raw.add(YtmChannel(name = name, handle = handle, photo = photo, pageId = pageId, email = email, selected = selected, hasChannel = flagHasChannel))
        }

        fun walk(node: Any?, sectionEmail: String) {
            when (node) {
                is JSONObject -> {
                    val hdr = node.obj("header", "googleAccountHeaderRenderer")
                        ?: node.optJSONObject("googleAccountHeaderRenderer")
                    val nextEmail = hdr?.optJSONObject("email")?.runsText()?.trim()?.ifEmpty { sectionEmail } ?: sectionEmail
                    node.optJSONObject("accountItem")?.let { ingestItem(it, nextEmail) }
                    node.optJSONObject("accountItemRenderer")?.let { ingestItem(it, nextEmail) }
                    val keys = node.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        if (k == "accountItem" || k == "accountItemRenderer") continue
                        walk(node.opt(k), nextEmail)
                    }
                }
                is JSONArray -> {
                    for (i in 0 until node.length()) walk(node.opt(i), sectionEmail)
                }
            }
        }

        walk(j, "")
        // Deduplicate by pageId (or handle/name when primary), keeping selected channel first
        val seen = HashSet<String>()
        val dedup = ArrayList<YtmChannel>(raw.size)
        for (ch in raw.sortedByDescending { it.selected }) {
            val key = ch.pageId.ifEmpty { "primary:${ch.handle.ifEmpty { ch.name }.lowercase(Locale.ROOT)}" }
            if (seen.add(key)) dedup.add(ch)
        }
        return dedup
    }

    private fun extractChannelFromMenu(j: JSONObject, pageId: String = ""): YtmChannel? {
        val h = findKey(j, "activeAccountHeaderRenderer") as? JSONObject
        if (h != null) {
            val name = h.optJSONObject("accountName").runsText().trim()
            val handle = h.optJSONObject("channelHandle").runsText().trim()
            val email = h.optJSONObject("email").runsText().trim()
            val photo = h.arr("accountPhoto", "thumbnails").objs().lastOrNull()?.optString("url").orEmpty()
            if (!isPlaceholderChannelName(name)) {
                return YtmChannel(
                    name = name,
                    handle = handle,
                    photo = photo,
                    pageId = pageId,
                    email = email,
                    selected = true,
                    hasChannel = true,
                )
            }
        }
        val listed = parseChannelsList(j)
        return listed.firstOrNull { it.selected } ?: listed.firstOrNull()
    }

    /** Calls YouTube / YouTube Music's web `getAccountSwitcherEndpoint` (returns all Google accounts & Brand Channels). */
    private fun fetchWebAccountSwitcher(host: String, cookie: String): List<YtmChannel> {
        val isMusic = host.startsWith("music.")
        val url = "https://$host/getAccountSwitcherEndpoint"
        val rb = Request.Builder().url(url).get()
            .header("User-Agent", Http.desktopUA)
            .header("Referer", "https://$host/")
            .header("Origin", "https://$host")
            .header("X-YouTube-Client-Name", if (isMusic) "67" else "1")
            .header("X-YouTube-Client-Version", if (isMusic) WEB_REMIX_VERSION else "2.20250401.00.00")
            .header("Cookie", cookie)
            .header("X-Goog-AuthUser", "0")
            .header("Accept", "application/json, text/plain, */*")
            .header("Accept-Language", "$hl,ja;q=0.9,en;q=0.8")
        authHeader(cookie, "https://$host")?.let { rb.header("Authorization", it) }
        return try {
            Http.client.newCall(rb.build()).execute().use { r ->
                val raw = r.body()?.string() ?: ""
                if (!r.isSuccessful) {
                    SonivaRuntime.logW(TAG, "fetchChannels[$host/getAccountSwitcherEndpoint]: HTTP ${r.code()}")
                    return emptyList()
                }
                val clean = stripXssiPrefix(raw)
                val root = when {
                    clean.startsWith("{") -> JSONObject(clean)
                    clean.startsWith("[") -> JSONObject().put("items", JSONArray(clean))
                    else -> {
                        SonivaRuntime.logW(TAG, "fetchChannels[$host/getAccountSwitcherEndpoint]: non-JSON (${clean.take(40)})")
                        return emptyList()
                    }
                }
                val parsed = parseChannelsList(root)
                SonivaRuntime.logI(TAG, "fetchChannels[$host/getAccountSwitcherEndpoint]: count=${parsed.size}")
                parsed
            }
        } catch (t: Throwable) {
            SonivaRuntime.logW(TAG, "fetchChannels[$host/getAccountSwitcherEndpoint] failed: ${t.message}")
            emptyList()
        }
    }

    /** Calls InnerTube `account/accounts_list` using the WEB (`www.youtube.com`) client with empty body `{}` for Cookie auth. */
    private fun fetchWebAccountsList(cookie: String): List<YtmChannel> {
        val ctx = JSONObject().put("client", JSONObject().apply {
            put("clientName", "WEB")
            put("clientVersion", "2.20250401.00.00")
            put("hl", hl); put("gl", gl)
        }).put("user", JSONObject().put("lockedSafetyMode", false))
        val payload = JSONObject().put("context", ctx)
        val rb = Request.Builder().url("https://www.youtube.com/youtubei/v1/account/accounts_list?prettyPrint=false")
            .post(RequestBody.create(JSON, payload.toString()))
            .header("User-Agent", Http.desktopUA)
            .header("Origin", "https://www.youtube.com")
            .header("Referer", "https://www.youtube.com/")
            .header("X-Origin", "https://www.youtube.com")
            .header("X-YouTube-Client-Name", "1")
            .header("X-YouTube-Client-Version", "2.20250401.00.00")
            .header("Cookie", cookie)
            .header("X-Goog-AuthUser", "0")
        authHeader(cookie, "https://www.youtube.com")?.let { rb.header("Authorization", it) }
        return try {
            Http.client.newCall(rb.build()).execute().use { r ->
                val raw = r.body()?.string() ?: ""
                if (!r.isSuccessful) {
                    SonivaRuntime.logW(TAG, "fetchChannels[WEB/accounts_list]: HTTP ${r.code()}")
                    return emptyList()
                }
                val parsed = parseChannelsList(JSONObject(raw))
                SonivaRuntime.logI(TAG, "fetchChannels[WEB/accounts_list]: count=${parsed.size}")
                parsed
            }
        } catch (t: Throwable) {
            SonivaRuntime.logW(TAG, "fetchChannels[WEB/accounts_list] failed: ${t.message}")
            emptyList()
        }
    }

    /**
     * Fetches all available YouTube channels for the given credentials WITHOUT mutating [Prefs].
     * - Cookie auth: tries `music.youtube.com/getAccountSwitcherEndpoint` -> `www.youtube.com/getAccountSwitcherEndpoint`
     *   -> `WEB_REMIX/account/accounts_list` (`{}`) -> `WEB/account/accounts_list` (`{}`) -> `account/account_menu`.
     * - OAuth auth: tries `TVHTML5/account/accounts_list` (`{}`) -> `TVHTML5/account/account_menu`.
     */
    fun fetchChannels(cookie: String = Prefs.ytCookie, oauthBearer: String? = null): List<YtmChannel> {
        val useCookie = cookie.contains("SAPISID")
        val bearer = if (!useCookie) oauthBearer ?: TvAuth.ensureAccessToken() else null
        if (!useCookie && bearer.isNullOrEmpty()) return emptyList()

        var best: List<YtmChannel> = emptyList()
        fun consider(cand: List<YtmChannel>) {
            if (cand.size > best.size) best = cand
        }

        if (useCookie) {
            consider(fetchWebAccountSwitcher("music.youtube.com", cookie))
            if (best.size < 2) consider(fetchWebAccountSwitcher("www.youtube.com", cookie))
            if (best.size < 2) {
                try {
                    val j = postWebRemix("account/accounts_list", JSONObject(), "", useCookie = true, cookie = cookie, bearer = null, pageId = "", persistCookies = false)
                    val parsed = parseChannelsList(j)
                    SonivaRuntime.logI(TAG, "fetchChannels[WEB_REMIX/accounts_list]: count=${parsed.size}")
                    consider(parsed)
                } catch (t: Throwable) {
                    SonivaRuntime.logW(TAG, "fetchChannels[WEB_REMIX/accounts_list] failed: ${t.message}")
                }
            }
            if (best.size < 2) consider(fetchWebAccountsList(cookie))
            if (best.isNotEmpty()) return best
        } else {
            try {
                val j = postTv("account/accounts_list", JSONObject(), "", bearer = bearer!!, pageId = "")
                val parsed = parseChannelsList(j)
                SonivaRuntime.logI(TAG, "fetchChannels[TVHTML5/accounts_list]: count=${parsed.size}")
                consider(parsed)
            } catch (t: Throwable) {
                SonivaRuntime.logW(TAG, "fetchChannels[TVHTML5/accounts_list] failed: ${t.message}")
            }
            if (best.size < 2) {
                try {
                    val j = postTv("account/accounts_list", JSONObject().put("callCircumstance", "SWITCHING_USERS_FULL"), "", bearer = bearer!!, pageId = "")
                    val parsed = parseChannelsList(j)
                    SonivaRuntime.logI(TAG, "fetchChannels[TVHTML5/accounts_list/switch]: count=${parsed.size}")
                    consider(parsed)
                } catch (t: Throwable) {
                    SonivaRuntime.logW(TAG, "fetchChannels[TVHTML5/accounts_list/switch] failed: ${t.message}")
                }
            }
            if (best.isNotEmpty()) return best
        }

        val menuCh = try {
            val j = if (useCookie) {
                postWebRemix("account/account_menu", JSONObject(), "", useCookie = true, cookie = cookie, bearer = null, pageId = "", persistCookies = false)
            } else {
                postTv("account/account_menu", JSONObject(), "", bearer = bearer!!, pageId = "")
            }
            extractChannelFromMenu(j)
        } catch (t: Throwable) {
            SonivaRuntime.logW(TAG, "fetchChannels[account_menu] failed: ${t.message}")
            null
        }
        return if (menuCh != null) listOf(menuCh) else emptyList()
    }

    fun account(): Account? {
        val cookie = Prefs.ytCookie
        val useCookie = cookie.contains("SAPISID")
        val bearer = if (!useCookie && Prefs.ytOAuthRefresh.isNotEmpty()) TvAuth.ensureAccessToken() else null
        val ch = try {
            val j = when {
                useCookie -> postWebRemix("account/account_menu", JSONObject(), "", useCookie = true, cookie = cookie, bearer = null, pageId = Prefs.ytPageId, persistCookies = true)
                bearer != null -> postTv("account/account_menu", JSONObject(), "", bearer = bearer, pageId = Prefs.ytPageId)
                else -> return null
            }
            extractChannelFromMenu(j, Prefs.ytPageId)
        } catch (_: Throwable) {
            null
        } ?: return null
        return Account(ch.name, ch.handle.ifEmpty { ch.email }, ch.photo.ifEmpty { null })
    }

    fun like(videoId: String, like: Boolean) {
        val j = post(if (like) "like/like" else "like/removelike", JSONObject().put("target", JSONObject().put("videoId", videoId)))
        j.optJSONObject("error")?.let { err ->
            throw RuntimeException(err.optString("message").ifEmpty { "高評価を反映できませんでした" })
        }
    }

    /** Returns the user's liked videoIds from YouTube Music for accurate heart-button sync. */
    fun likedVideoIds(): Set<String> {
        if (!Prefs.loggedIn) return emptySet()
        return try {
            val (items, _) = library("FEmusic_liked_videos")
            items.filterIsInstance<Song>().mapTo(HashSet()) { it.videoId }
        } catch (_: Throwable) {
            emptySet()
        }
    }

    data class LocalPlaylist(
        val playlistId: String,
        val title: String,
        val privacy: String,
        val thumb: String?,
        val trackCount: Int,
        val accountKey: String,
        val createdAtMs: Long,
    )

    private fun currentAccountKey(): String =
        Prefs.ytHandle.ifEmpty { Prefs.ytName }.ifEmpty { "default" }

    private fun privacyLabel(privacy: String): String = when (privacy.uppercase(Locale.US)) {
        "PUBLIC" -> "公開"
        "UNLISTED" -> "限定公開"
        else -> "非公開"
    }

    /** Pure merge of recently created local playlists ahead of server items (deduplicated by normalized playlistId). */
    fun mergeLocalPlaylists(serverItems: List<Item>, locals: List<LocalPlaylist>): List<Item> {
        if (locals.isEmpty()) return serverItems
        val serverIds = HashSet<String>()
        for (it in serverItems) {
            if (it is Playlist) {
                val id1 = it.browseId.removePrefix("VL")
                if (id1.isNotEmpty()) serverIds.add(id1)
                it.watchPlaylistId?.removePrefix("VL")?.takeIf { s -> s.isNotEmpty() }?.let { serverIds.add(it) }
            }
        }
        val missing = locals.filter { it.playlistId.isNotEmpty() && it.playlistId !in serverIds }.map { lp ->
            val sub = "${privacyLabel(lp.privacy)} • ${lp.trackCount}曲"
            Playlist("VL${lp.playlistId}", lp.title, sub, lp.thumb, lp.playlistId)
        }
        if (missing.isEmpty()) return serverItems
        return missing + serverItems
    }

    private fun readLocalPlaylists(): MutableList<LocalPlaylist> {
        val out = ArrayList<LocalPlaylist>()
        try {
            val arr = JSONArray(Prefs.createdPlaylistsJson)
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val pid = o.optString("id").removePrefix("VL")
                val title = o.optString("title")
                if (pid.isEmpty() || title.isEmpty()) continue
                out.add(LocalPlaylist(
                    playlistId = pid,
                    title = title,
                    privacy = o.optString("privacy", "PRIVATE"),
                    thumb = o.optString("thumb").takeIf { it.isNotEmpty() },
                    trackCount = o.optInt("count", 0),
                    accountKey = o.optString("acc", "default"),
                    createdAtMs = o.optLong("at", 0L),
                ))
            }
        } catch (_: Throwable) { }
        return out
    }

    private fun writeLocalPlaylists(list: List<LocalPlaylist>) {
        val arr = JSONArray()
        list.take(30).forEach { lp ->
            arr.put(JSONObject()
                .put("id", lp.playlistId)
                .put("title", lp.title)
                .put("privacy", lp.privacy)
                .put("thumb", lp.thumb ?: "")
                .put("count", lp.trackCount)
                .put("acc", lp.accountKey)
                .put("at", lp.createdAtMs))
        }
        Prefs.createdPlaylistsJson = arr.toString()
    }

    private fun saveLocalPlaylist(pid: String, title: String, privacy: String, thumb: String?, trackCount: Int) {
        val norm = pid.removePrefix("VL")
        if (norm.isEmpty()) return
        val acc = currentAccountKey()
        val list = readLocalPlaylists().filterNot { it.playlistId == norm && it.accountKey == acc }.toMutableList()
        list.add(0, LocalPlaylist(norm, title, privacy, thumb, trackCount, acc, System.currentTimeMillis()))
        writeLocalPlaylists(list)
    }

    private fun updateLocalPlaylistCount(pid: String, delta: Int, thumb: String? = null) {
        val norm = pid.removePrefix("VL")
        val acc = currentAccountKey()
        val list = readLocalPlaylists()
        val idx = list.indexOfFirst { it.playlistId == norm && it.accountKey == acc }
        if (idx >= 0) {
            val cur = list[idx]
            list[idx] = cur.copy(
                trackCount = (cur.trackCount + delta).coerceAtLeast(0),
                thumb = cur.thumb ?: thumb
            )
            writeLocalPlaylists(list)
        }
    }

    private val deletedPlaylistIds = HashSet<String>()

    private fun mergeLocalPlaylists(serverItems: List<Item>, pruneConfirmed: Boolean): List<Item> {
        val delSnap = synchronized(deletedPlaylistIds) { deletedPlaylistIds.toSet() }
        val filteredServer = if (delSnap.isEmpty()) serverItems else serverItems.filterNot { it ->
            if (it is Playlist) {
                val id1 = it.browseId.removePrefix("VL")
                val id2 = it.watchPlaylistId?.removePrefix("VL") ?: ""
                id1 in delSnap || (id2.isNotEmpty() && id2 in delSnap)
            } else false
        }
        val acc = currentAccountKey()
        val all = readLocalPlaylists()
        val mine = all.filter { it.accountKey == acc && it.playlistId !in delSnap }
        if (mine.isEmpty()) return filteredServer
        if (pruneConfirmed) {
            val serverIds = HashSet<String>()
            for (it in filteredServer) {
                if (it is Playlist) {
                    val id1 = it.browseId.removePrefix("VL")
                    if (id1.isNotEmpty()) serverIds.add(id1)
                    it.watchPlaylistId?.removePrefix("VL")?.takeIf { s -> s.isNotEmpty() }?.let { serverIds.add(it) }
                }
            }
            val pruned = all.filterNot { it.accountKey == acc && it.playlistId in serverIds }
            if (pruned.size != all.size) writeLocalPlaylists(pruned)
        }
        return mergeLocalPlaylists(filteredServer, mine)
    }

    /** Permanently deletes a user YouTube Music playlist and hides it immediately from Library. */
    fun deletePlaylist(playlistId: String) {
        val pid = playlistId.removePrefix("VL")
        if (pid.isEmpty()) throw IllegalArgumentException("無効なプレイリスト ID です")
        post("playlist/delete", JSONObject().put("playlistId", pid))
        synchronized(deletedPlaylistIds) { deletedPlaylistIds.add(pid) }
        val acc = currentAccountKey()
        val remaining = readLocalPlaylists().filterNot { it.playlistId == pid && it.accountKey == acc }
        writeLocalPlaylists(remaining)
    }

    /** Creates a new YouTube Music playlist, records it locally for instant visibility, and returns its playlistId. */
    fun createPlaylist(
        title: String,
        description: String = "",
        privacy: String = "PRIVATE",
        videoIds: List<String> = emptyList(),
        initialThumb: String? = null,
    ): String {
        val cleanTitle = title.trim()
        val body = JSONObject().put("title", cleanTitle).put("privacyStatus", privacy)
        if (description.isNotBlank()) body.put("description", description.trim())
        if (videoIds.isNotEmpty()) body.put("videoIds", JSONArray().apply { videoIds.forEach { put(it) } })
        val j = post("playlist/create", body)
        val pid = j.optString("playlistId").ifEmpty { throw RuntimeException("プレイリストを作成できませんでした") }
        saveLocalPlaylist(pid, cleanTitle, privacy, initialThumb, videoIds.size)
        return pid
    }

    /** Adds a track to an existing YouTube Music playlist. */
    fun addToPlaylist(playlistId: String, videoId: String, thumb: String? = null) {
        val pid = playlistId.removePrefix("VL")
        val actions = JSONArray().put(JSONObject().put("action", "ACTION_ADD_VIDEO").put("addedVideoId", videoId))
        post("browse/edit_playlist", JSONObject().put("playlistId", pid).put("actions", actions))
        updateLocalPlaylistCount(pid, +1, thumb)
    }

    /** Removes a track from a YouTube Music playlist using its playlistSetVideoId. */
    fun removeFromPlaylist(playlistId: String, videoId: String, setVideoId: String) {
        val pid = playlistId.removePrefix("VL")
        val actions = JSONArray().put(
            JSONObject().put("action", "ACTION_REMOVE_VIDEO")
                .put("removedVideoId", videoId)
                .put("setVideoId", setVideoId)
        )
        post("browse/edit_playlist", JSONObject().put("playlistId", pid).put("actions", actions))
        updateLocalPlaylistCount(pid, -1)
    }

    /** Returns user playlists eligible for adding tracks (excludes automatic read-only playlists like LM/SE). */
    fun editablePlaylists(): List<Playlist> {
        val (items, _) = library("FEmusic_liked_playlists")
        val seen = HashSet<String>()
        return items.filterIsInstance<Playlist>().filter {
            val pid = (it.watchPlaylistId ?: it.browseId).removePrefix("VL")
            pid.isNotEmpty() && pid != "LM" && pid != "SE" && !it.isMix && seen.add(pid)
        }
    }

    private val authTrackingCache = object : LinkedHashMap<String, Pair<String?, String?>>(24, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Pair<String?, String?>>?): Boolean = size > 16
    }

    private fun fmtTrackSec(sec: Double): String =
        String.format(Locale.US, "%.3f", sec.coerceAtLeast(0.0))

    fun buildTrackingUrl(
        baseUrl: String?,
        videoId: String,
        cpn: String,
        clientName: String,
        clientVersion: String,
        useMusicHost: Boolean,
        elapsedSec: Int? = null,
        durationSec: Int = 0,
        isFinal: Boolean = false,
        startSec: Double? = null,
        endSec: Double? = null,
        cmtSec: Double? = null,
        rtSec: Double? = null,
        stateOverride: String? = null,
    ): String {
        val isWatchtime = elapsedSec != null || (startSec != null && endSec != null)
        val host = if (useMusicHost) "music.youtube.com" else "www.youtube.com"
        var url = if (!baseUrl.isNullOrBlank()) {
            baseUrl.replace("https://s.youtube.com", "https://$host")
                .replace("https://www.youtube.com", "https://$host")
        } else {
            "https://$host/api/stats/${if (!isWatchtime) "playback" else "watchtime"}?ns=yt&el=detailpage&docid=$videoId"
        }
        fun setParam(k: String, v: String) {
            val encV = URLEncoder.encode(v, "UTF-8")
            val m = Regex("([?&])$k=[^&]*").find(url)
            url = if (m != null) {
                url.replaceRange(m.range, "${m.groupValues[1]}$k=$encV")
            } else {
                val sep = if (url.contains('?')) '&' else '?'
                "$url$sep$k=$encV"
            }
        }
        setParam("ver", "2")
        setParam("cpn", cpn)
        setParam("c", clientName)
        setParam("cver", clientVersion)
        setParam("docid", videoId)
        setParam("muted", "0")
        if (durationSec > 0) setParam("len", durationSec.toString())
        if (startSec != null && endSec != null) {
            val st = fmtTrackSec(startSec)
            val et = fmtTrackSec(endSec.coerceAtLeast(startSec))
            val cmt = fmtTrackSec(cmtSec ?: endSec)
            val rt = fmtTrackSec(rtSec ?: (endSec - startSec).coerceAtLeast(0.001))
            setParam("st", st)
            setParam("et", et)
            setParam("cmt", cmt)
            setParam("rt", rt)
            setParam("state", stateOverride ?: if (isFinal) "paused" else "playing")
            if (isFinal) setParam("final", "1")
        } else if (elapsedSec != null) {
            val sec = elapsedSec.coerceAtLeast(1).toString()
            setParam("st", "0")
            setParam("et", sec)
            setParam("cmt", sec)
            setParam("rt", sec)
            setParam("state", stateOverride ?: if (isFinal) "paused" else "playing")
            if (isFinal) setParam("final", "1")
        } else {
            cmtSec?.let { setParam("cmt", fmtTrackSec(it)) }
            rtSec?.let { setParam("rt", fmtTrackSec(it)) }
        }
        return url
    }

    /** Sends an official-spec segmented [WatchtimeSession.Ping] for [session]. */
    fun reportPlaybackPing(session: WatchtimeSession, ping: WatchtimeSession.Ping) {
        if (!Prefs.loggedIn || session.videoId.isBlank() || SoundCloud.isTrack(session.videoId) || session.videoId.startsWith("local:")) return
        val cookie = Prefs.ytCookie
        val useCookie = cookie.contains("SAPISID")
        val bearer = if (!useCookie && Prefs.ytOAuthRefresh.isNotEmpty()) TvAuth.ensureAccessToken() else null
        if (!useCookie && bearer == null) return
        try {
            val (authPb, authWt) = ensureAuthTrackingUrls(session.videoId, session.cpn, session.playbackUrl, session.watchtimeUrl)
            val url = buildTrackingUrl(
                baseUrl = if (ping.isInitial) authPb else authWt,
                videoId = session.videoId,
                cpn = session.cpn,
                clientName = if (useCookie) "WEB_REMIX" else "TVHTML5",
                clientVersion = if (useCookie) WEB_REMIX_VERSION else TvAuth.TV_VERSION,
                useMusicHost = useCookie,
                durationSec = session.durationSec,
                isFinal = ping.isFinal,
                startSec = if (ping.isInitial) null else ping.startSec,
                endSec = if (ping.isInitial) null else ping.endSec,
                cmtSec = ping.cmtSec,
                rtSec = ping.rtSec,
                stateOverride = ping.state,
            )
            val rb = Request.Builder().url(url).get()
                .header("User-Agent", if (useCookie) Http.desktopUA else TvAuth.UA)
            if (useCookie) {
                rb.header("Origin", "https://music.youtube.com")
                rb.header("Referer", "https://music.youtube.com/")
                rb.header("Cookie", cookie)
                authHeader(cookie, "https://music.youtube.com")?.let { rb.header("Authorization", it) }
                rb.header("X-Goog-AuthUser", "0")
                if (Prefs.ytPageId.isNotEmpty()) rb.header("X-Goog-PageId", Prefs.ytPageId)
            } else if (bearer != null) {
                rb.header("Authorization", "Bearer $bearer")
                if (Prefs.ytPageId.isNotEmpty()) rb.header("X-Goog-PageId", Prefs.ytPageId)
            }
            Http.client.newCall(rb.build()).execute().use { r ->
                if (!r.isSuccessful) SonivaRuntime.logW(TAG, "history ping HTTP ${r.code()}")
            }
        } catch (t: Throwable) {
            SonivaRuntime.logW(TAG, "history ping failed", t)
        }
    }

    /** Debug-only privacy-safe probe to check whether YouTube returns badge/recap pages for the signed-in session (logs zero secrets). */
    fun probeBadgesDebug(): String {
        val cookie = Prefs.ytCookie
        val useCookie = cookie.contains("SAPISID")
        val hasTv = Prefs.ytOAuthRefresh.isNotEmpty()
        val sb = StringBuilder("auth: loggedIn=${Prefs.loggedIn} cookie=$useCookie tvOAuth=$hasTv\n")
        if (!Prefs.loggedIn) return sb.toString()

        fun summarize(tag: String, j: JSONObject) {
            val keys = j.keys().asSequence().take(8).joinToString(",")
            val browseIds = LinkedHashSet<String>()
            val rendererHits = LinkedHashSet<String>()
            fun walk(v: Any?, depth: Int) {
                if (depth > 9 || v == null) return
                when (v) {
                    is JSONObject -> {
                        val it = v.keys()
                        while (it.hasNext()) {
                            val k = it.next()
                            if (k == "browseId") {
                                val bid = v.optString(k)
                                if (bid.contains("badge", true) || bid.contains("recap", true) || bid.contains("gamif", true)) browseIds.add(bid)
                            }
                            if (k.contains("badge", true) || k.contains("recap", true) || k.contains("gamif", true)) {
                                rendererHits.add(k)
                            }
                            walk(v.opt(k), depth + 1)
                        }
                    }
                    is JSONArray -> for (i in 0 until minOf(v.length(), 40)) walk(v.opt(i), depth + 1)
                }
            }
            walk(j, 0)
            val err = j.optJSONObject("error")?.let { "err=${it.optInt("code")}:${it.optString("status")}" } ?: "ok"
            sb.append("$tag => $err keys=[$keys] hits=${rendererHits.take(8)} bids=${browseIds.take(8)}\n")
        }

        for (bid in listOf("FEbadges", "FEmusic_badges", "FEmusic_recap")) {
            try {
                summarize("WEB_REMIX/$bid", post("browse", JSONObject().put("browseId", bid), auth = true))
            } catch (t: Throwable) {
                sb.append("WEB_REMIX/$bid => EX: ${t.message}\n")
            }
        }
        try {
            summarize("WEB_REMIX/account_menu", post("account/account_menu", JSONObject(), auth = true))
        } catch (t: Throwable) {
            sb.append("WEB_REMIX/account_menu => EX: ${t.message}\n")
        }
        // Probe ANDROID_MUSIC client for FEbadges
        try {
            val payload = JSONObject()
                .put("context", JSONObject().put("client", JSONObject()
                    .put("clientName", "ANDROID_MUSIC")
                    .put("clientVersion", "7.29.52")
                    .put("androidSdkVersion", 34)
                    .put("hl", hl)
                    .put("gl", gl)))
                .put("browseId", "FEbadges")
            val rb = Request.Builder()
                .url("https://music.youtube.com/youtubei/v1/browse?prettyPrint=false")
                .post(RequestBody.create(JSON, payload.toString()))
                .header("User-Agent", "com.google.android.apps.youtube.music/7.29.52 (Linux; U; Android 14)")
                .header("X-YouTube-Client-Name", "21")
                .header("X-YouTube-Client-Version", "7.29.52")
            if (useCookie) {
                rb.header("Origin", "https://music.youtube.com")
                rb.header("Cookie", cookie)
                authHeader(cookie, "https://music.youtube.com")?.let { rb.header("Authorization", it) }
                rb.header("X-Goog-AuthUser", "0")
                if (Prefs.ytPageId.isNotEmpty()) rb.header("X-Goog-PageId", Prefs.ytPageId)
            } else if (hasTv) {
                TvAuth.ensureAccessToken()?.let { rb.header("Authorization", "Bearer $it") }
            }
            Http.client.newCall(rb.build()).execute().use { resp ->
                val raw = resp.body()?.string() ?: ""
                if (resp.isSuccessful && raw.startsWith("{")) {
                    summarize("ANDROID_MUSIC/FEbadges(HTTP ${resp.code()})", JSONObject(raw))
                } else {
                    sb.append("ANDROID_MUSIC/FEbadges => HTTP ${resp.code()} len=${raw.length}\n")
                }
            }
        } catch (t: Throwable) {
            sb.append("ANDROID_MUSIC/FEbadges => EX: ${t.message}\n")
        }
        return sb.toString()
    }

    /** Obtains user-authenticated playbackTracking URLs (bound to the logged-in account's plid/ei) so YouTube Music records history & updates recommendations. */
    private fun ensureAuthTrackingUrls(videoId: String, cpn: String, fallbackPb: String?, fallbackWt: String?): Pair<String?, String?> {
        val key = "$videoId|$cpn"
        synchronized(authTrackingCache) { authTrackingCache[key]?.let { return it } }
        val resolved = try {
            val body = JSONObject()
                .put("videoId", videoId)
                .put("cpn", cpn)
                .put("contentCheckOk", true)
                .put("racyCheckOk", true)
                .put("playbackContext", JSONObject().put("contentPlaybackContext", JSONObject().put("html5Preference", "HTML5_PREF_WANTS")))
            val j = post("player", body, auth = true)
            val pbTrack = j.optJSONObject("playbackTracking")
            val pb = pbTrack?.obj("videostatsPlaybackUrl")?.optString("baseUrl")?.ifEmpty { null }
            val wt = pbTrack?.obj("videostatsWatchtimeUrl")?.optString("baseUrl")?.ifEmpty { null }
            if (pb != null || wt != null) pb to wt else fallbackPb to fallbackWt
        } catch (t: Throwable) {
            SonivaRuntime.logD(TAG, "auth player tracking lookup fallback: ${t.message}")
            fallbackPb to fallbackWt
        }
        synchronized(authTrackingCache) { authTrackingCache[key] = resolved }
        return resolved
    }

    /** Reports playback start or watchtime to YouTube so songs played in Soniva appear in YouTube Music watch history & Speed Dial. */
    fun reportPlayback(
        videoId: String,
        playbackUrl: String?,
        watchtimeUrl: String?,
        cpn: String,
        elapsedSec: Int,
        isInitial: Boolean,
        durationSec: Int = 0,
        isFinal: Boolean = false,
    ) {
        if (!Prefs.loggedIn || videoId.isBlank() || SoundCloud.isTrack(videoId) || videoId.startsWith("local:")) return
        val cookie = Prefs.ytCookie
        val useCookie = cookie.contains("SAPISID")
        val bearer = if (!useCookie && Prefs.ytOAuthRefresh.isNotEmpty()) TvAuth.ensureAccessToken() else null
        if (!useCookie && bearer == null) return
        try {
            val (authPb, authWt) = ensureAuthTrackingUrls(videoId, cpn, playbackUrl, watchtimeUrl)
            val url = buildTrackingUrl(
                baseUrl = if (isInitial) authPb else authWt,
                videoId = videoId,
                cpn = cpn,
                clientName = if (useCookie) "WEB_REMIX" else "TVHTML5",
                clientVersion = if (useCookie) WEB_REMIX_VERSION else TvAuth.TV_VERSION,
                useMusicHost = useCookie,
                elapsedSec = if (isInitial) null else elapsedSec,
                durationSec = durationSec,
                isFinal = isFinal,
            )
            val rb = Request.Builder().url(url).get()
                .header("User-Agent", if (useCookie) Http.desktopUA else TvAuth.UA)
            if (useCookie) {
                rb.header("Origin", "https://music.youtube.com")
                rb.header("Referer", "https://music.youtube.com/")
                rb.header("Cookie", cookie)
                authHeader(cookie, "https://music.youtube.com")?.let { rb.header("Authorization", it) }
                rb.header("X-Goog-AuthUser", "0")
                if (Prefs.ytPageId.isNotEmpty()) rb.header("X-Goog-PageId", Prefs.ytPageId)
            } else if (bearer != null) {
                rb.header("Authorization", "Bearer $bearer")
                if (Prefs.ytPageId.isNotEmpty()) rb.header("X-Goog-PageId", Prefs.ytPageId)
            }
            Http.client.newCall(rb.build()).execute().use { r ->
                if (!r.isSuccessful) SonivaRuntime.logW(TAG, "history ping HTTP ${r.code()}")
            }
        } catch (t: Throwable) {
            SonivaRuntime.logW(TAG, "history ping failed", t)
        }
    }

    // ---------- streams ----------

    private data class StreamClient(
        val name: String,
        val ua: String,
        val supportsWebmFullTrack: Boolean,
        val call: (String, String) -> JSONObject,
    )

    private fun playerIOS(videoId: String, vd: String): JSONObject {
        val ctx = JSONObject().put("client", JSONObject().apply {
            put("clientName", "IOS"); put("clientVersion", IOS_VERSION)
            put("deviceMake", "Apple"); put("deviceModel", "iPhone16,2")
            put("osName", "iPhone"); put("osVersion", "18.3.2.22D82")
            put("hl", hl); put("gl", gl)
            if (vd.isNotEmpty()) put("visitorData", vd)
        })
        return playerCall(videoId, ctx, IOS_UA, "5", IOS_VERSION)
    }

    private fun playerVisionOS(videoId: String, vd: String): JSONObject {
        val ctx = JSONObject().put("client", JSONObject().apply {
            put("clientName", "VISIONOS"); put("clientVersion", VISIONOS_VERSION)
            put("deviceMake", "Apple"); put("deviceModel", "RealityDevice14,1")
            put("osName", "visionOS"); put("osVersion", "1.3.21O771")
            put("hl", hl); put("gl", gl)
            if (vd.isNotEmpty()) put("visitorData", vd)
        })
        return playerCall(videoId, ctx, VISIONOS_UA, "101", VISIONOS_VERSION)
    }

    private fun playerVR(videoId: String, vd: String): JSONObject {
        val ctx = JSONObject().put("client", JSONObject().apply {
            put("clientName", "ANDROID_VR"); put("clientVersion", VR_VERSION)
            put("deviceMake", "Oculus"); put("deviceModel", "Quest 3")
            put("androidSdkVersion", 32); put("osName", "Android"); put("osVersion", "12L")
            put("hl", hl); put("gl", gl)
            if (vd.isNotEmpty()) put("visitorData", vd)
        })
        return playerCall(videoId, ctx, VR_UA, "28", VR_VERSION)
    }

    private fun playerVRPico(videoId: String, vd: String): JSONObject {
        val ctx = JSONObject().put("client", JSONObject().apply {
            put("clientName", "ANDROID_VR"); put("clientVersion", VR_VERSION)
            put("deviceMake", "Pico"); put("deviceModel", "A8110")
            put("androidSdkVersion", 31); put("osName", "Android"); put("osVersion", "12")
            put("hl", hl); put("gl", gl)
            if (vd.isNotEmpty()) put("visitorData", vd)
        })
        return playerCall(videoId, ctx, VR_PICO_UA, "28", VR_VERSION)
    }

    private fun playerCall(videoId: String, ctx: JSONObject, ua: String, clientId: String, ver: String): JSONObject {
        val body = JSONObject().put("context", ctx).put("videoId", videoId).put("contentCheckOk", true).put("racyCheckOk", true)
        val rb = Request.Builder().url("https://www.youtube.com/youtubei/v1/player?prettyPrint=false")
            .post(RequestBody.create(JSON, body.toString()))
            .header("User-Agent", ua)
            .header("X-YouTube-Client-Name", clientId)
            .header("X-YouTube-Client-Version", ver)
        val vd = ctx.obj("client")?.optString("visitorData") ?: ""
        if (vd.isNotEmpty()) rb.header("X-Goog-Visitor-Id", vd)
        Http.client.newCall(rb.build()).execute().use { r ->
            val t = r.body()?.string() ?: "{}"
            if (!r.isSuccessful) throw RuntimeException("player HTTP ${r.code()}")
            return JSONObject(t)
        }
    }

    data class PlayerResult(val stream: Stream, val song: Song?)

    data class AudioFormatMeta(
        val itag: Int,
        val mimeType: String,
        val bitrate: Int,
        val isDrc: Boolean,
        val isDefaultTrack: Boolean,
        val hasUrl: Boolean = true,
    )

    /**
     * Picks the index of the highest perceived-quality audio stream: prefers original (non-dubbed), non-DRC tracks,
     * ranking 256k Opus/AAC (774/141) > 160k VBR Opus (251, matching official YTM) > 128k AAC (140) > highest bitrate.
     */
    fun pickBestAudioIndex(formats: List<AudioFormatMeta>, allowWebm: Boolean, lowQuality: Boolean): Int {
        val eligible = formats.indices.filter { idx ->
            val f = formats[idx]
            f.hasUrl && f.mimeType.startsWith("audio/") && (allowWebm || f.mimeType.contains("mp4"))
        }
        if (eligible.isEmpty()) return -1
        val pool = eligible.filter { formats[it].isDefaultTrack }.ifEmpty { eligible }
        val preferred = when {
            lowQuality && allowWebm -> listOf(250, 249, 139, 251, 140)
            lowQuality -> listOf(139, 140)
            allowWebm -> listOf(774, 141, 258, 256, 251, 140, 250, 249, 139)
            else -> listOf(141, 258, 256, 140, 139)
        }
        for (tag in preferred) {
            val matches = pool.filter { formats[it].itag == tag }
            if (matches.isNotEmpty()) {
                val clean = matches.filterNot { formats[it].isDrc }.ifEmpty { matches }
                return clean.maxByOrNull { formats[it].bitrate } ?: clean.first()
            }
        }
        val cleanPool = pool.filterNot { formats[it].isDrc }.ifEmpty { pool }
        return if (lowQuality) cleanPool.minByOrNull { formats[it].bitrate } ?: -1
        else cleanPool.maxByOrNull { formats[it].bitrate } ?: -1
    }

    private fun pickBestAudioFormat(formats: List<JSONObject>, allowWebm: Boolean, lowQuality: Boolean): JSONObject? {
        val metas = formats.map { f ->
            val at = f.optJSONObject("audioTrack")
            val br = f.optInt("averageBitrate", 0).takeIf { it > 0 } ?: f.optInt("bitrate", 0)
            AudioFormatMeta(
                itag = f.optInt("itag"),
                mimeType = f.optString("mimeType"),
                bitrate = br,
                isDrc = f.optBoolean("isDrc", false) || f.optString("xtags").contains("drc", ignoreCase = true),
                isDefaultTrack = at == null || at.optBoolean("audioIsDefault", true),
                hasUrl = f.has("url"),
            )
        }
        val idx = pickBestAudioIndex(metas, allowWebm, lowQuality)
        return formats.getOrNull(idx)
    }

    fun stream(videoId: String, allowWebm: Boolean, excludeClient: String? = null): PlayerResult {
        var lastErr = "再生できません"
        val all = listOf(
            StreamClient("VISIONOS", VISIONOS_UA, supportsWebmFullTrack = true, call = ::playerVisionOS),
            // ANDROID_VR 1.65.10 mp4 (itag 140) streams full tracks cleanly; webm (251) 403s past 1MB on VR.
            StreamClient("ANDROID_VR", VR_UA, supportsWebmFullTrack = false, call = ::playerVR),
            StreamClient("ANDROID_VR_PICO", VR_PICO_UA, supportsWebmFullTrack = false, call = ::playerVRPico),
            // shortcut: IOS dropped — its googlevideo URLs 403 past ~1 MB without a GVS PO token; re-add once poToken exists.
        )
        val pref = preferredClient
        val clients = (all.filter { it.name == pref } + all.filter { it.name != pref }).filter { it.name != excludeClient }
        // Round 0 always uses the warm persisted visitorData (which passes YouTube's anti-bot trust checks).
        // Only if every client fails on the warm visitorData do we probe fresh sw.js_data candidates —
        // and we NEVER overwrite a warm Prefs.visitorData until a fresh candidate actually succeeds with status == "OK".
        val triedVds = HashSet<String>()
        for (round in 0..2) {
            val vd = if (round == 0) {
                ensureSwVisitor(force = false)
            } else {
                fetchFreshSwVisitor().ifEmpty { ensureSwVisitor(force = false) }
            }
            if (round > 0 && !triedVds.add(vd)) continue
            triedVds.add(vd)
            var sawBotBlock = false
            for (cl in clients) {
                try {
                    val j = cl.call(videoId, vd)
                    val status = j.str("playabilityStatus", "status")
                    if (status != "OK") {
                        val reason = j.str("playabilityStatus", "reason") ?: status ?: lastErr
                        lastErr = reason
                        if (status == "LOGIN_REQUIRED" || reason.contains("bot", ignoreCase = true) || reason.contains("ログイン")) {
                            sawBotBlock = true
                        }
                        continue
                    }
                    val formats = j.arr("streamingData", "adaptiveFormats").objs().filter { it.optString("mimeType").startsWith("audio/") && it.has("url") }
                    if (formats.isEmpty()) { lastErr = "音声ストリームが見つかりません"; continue }
                    val f = pickBestAudioFormat(formats, allowWebm && cl.supportsWebmFullTrack, Prefs.lowQuality)
                        ?: pickBestAudioFormat(formats, allowWebm, Prefs.lowQuality)
                        ?: continue
                    if (vd.length > 60) {
                        swVisitorData = vd
                        Prefs.visitorData = vd
                    }
                    val url = f.getString("url")
                    val expire = Regex("[?&]expire=(\\d+)").find(url)?.groupValues?.get(1)?.toLongOrNull()?.times(1000) ?: (System.currentTimeMillis() + 3600_000)
                    val vdObj = j.optJSONObject("videoDetails")
                    val song = vdObj?.let {
                        val rawAuthor = it.optString("author")
                        val rawDesc = it.optString("shortDescription")
                        val mvType = it.optString("musicVideoType")
                        val isYtOnly = when {
                            mvType.isNotEmpty() -> mvType != "MUSIC_VIDEO_TYPE_ATV"
                            rawAuthor.endsWith(" - Topic") || rawDesc.contains("Auto-generated by YouTube") || rawDesc.startsWith("Provided to YouTube by") -> false
                            else -> true
                        }
                        Song(
                            videoId,
                            it.optString("title"),
                            listOf(Ref(rawAuthor.removeSuffix(" - Topic"), it.optString("channelId"))),
                            null,
                            it.optString("lengthSeconds").toIntOrNull() ?: 0,
                            it.arr("thumbnail", "thumbnails").objs().lastOrNull()?.optString("url"),
                            isVideo = isYtOnly,
                        )
                    }
                    vdObj?.optString("shortDescription")?.let { d ->
                        synchronized(descCache) { descCache[videoId] = d }
                    }
                    val pbTrack = j.optJSONObject("playbackTracking")
                    val pbUrl = pbTrack?.obj("videostatsPlaybackUrl")?.optString("baseUrl")?.ifEmpty { null }
                    val wtUrl = pbTrack?.obj("videostatsWatchtimeUrl")?.optString("baseUrl")?.ifEmpty { null }
                    preferredClient = cl.name
                    return PlayerResult(Stream(
                        url = url,
                        itag = f.optInt("itag"),
                        mime = f.optString("mimeType"),
                        contentLength = f.optString("contentLength").toLongOrNull() ?: -1,
                        initEnd = f.obj("initRange")?.optString("end")?.toLongOrNull() ?: -1,
                        indexStart = f.obj("indexRange")?.optString("start")?.toLongOrNull() ?: -1,
                        indexEnd = f.obj("indexRange")?.optString("end")?.toLongOrNull() ?: -1,
                        durationMs = f.optString("approxDurationMs").toLongOrNull() ?: ((song?.durationSec ?: 0) * 1000L),
                        loudnessDb = f.optDouble("loudnessDb", 0.0),
                        client = cl.name,
                        expiresAt = expire,
                        userAgent = cl.ua,
                        playbackUrl = pbUrl,
                        watchtimeUrl = wtUrl,
                    ), song)
                } catch (t: Throwable) {
                    SonivaRuntime.logW(TAG, "player ${cl.name} failed", t); lastErr = t.message ?: lastErr
                }
            }
            if (!sawBotBlock) break
        }
        throw RuntimeException(lastErr)
    }

    // ---------- parsing ----------

    private fun thumbOf(o: JSONObject?): String? {
        if (o == null) return null
        val list = o.arr("musicThumbnailRenderer", "thumbnail", "thumbnails")
            ?: o.arr("croppedSquareThumbnailRenderer", "thumbnail", "thumbnails")
            ?: o.arr("tileHeaderRenderer", "thumbnail", "thumbnails")
            ?: o.arr("thumbnail", "thumbnails")
            ?: o.arr("thumbnails")
        return list.objs().lastOrNull()?.optString("url")
    }

    private fun pageType(ep: JSONObject?): String =
        ep.str("browseEndpointContextSupportedConfigs", "browseEndpointContextMusicConfig", "pageType") ?: ""

    fun parseDuration(s: String?): Int {
        if (s.isNullOrEmpty() || !s.matches(Regex("^\\d+(:\\d{1,2})+$"))) return 0
        return s.split(":").fold(0) { acc, p -> acc * 60 + (p.toIntOrNull() ?: 0) }
    }

    private val typeLabels = setOf("曲", "動画", "Song", "Video", "アルバム", "シングル", "EP", "Album", "Single", "プレイリスト", "Playlist", "アーティスト", "Artist", "エピソード", "Episode", "ポッドキャスト", "Podcast", "プロフィール", "Profile")

    private fun refsFromRuns(runs: List<JSONObject>): Pair<List<Ref>, Ref?> {
        val artists = ArrayList<Ref>(); var album: Ref? = null
        for (r in runs) {
            val ep = r.obj("navigationEndpoint", "browseEndpoint") ?: continue
            val pt = pageType(ep); val id = ep.optString("browseId")
            when {
                pt == "MUSIC_PAGE_TYPE_ALBUM" || id.startsWith("MPRE") -> album = Ref(r.optString("text"), id)
                pt == "MUSIC_PAGE_TYPE_ARTIST" || pt == "MUSIC_PAGE_TYPE_USER_CHANNEL" || id.startsWith("UC") -> artists.add(Ref(r.optString("text"), id))
            }
        }
        return artists to album
    }

    /** True when InnerTube identifies a track as a YouTube video (UGC/OMV) rather than a YTM-distributed Art Track (ATV). */
    fun isVideoType(we: JSONObject?, thumb: String? = null): Boolean {
        val t = we.str("watchEndpointMusicSupportedConfigs", "watchEndpointMusicConfig", "musicVideoType")
        if (!t.isNullOrEmpty()) return t != "MUSIC_VIDEO_TYPE_ATV"
        return thumb?.contains("ytimg.com", ignoreCase = true) == true
    }

    private fun explicitBadge(r: JSONObject): Boolean =
        r.arr("badges").objs().any { it.str("musicInlineBadgeRenderer", "icon", "iconType") == "MUSIC_EXPLICIT_BADGE" } ||
            r.arr("subtitleBadges").objs().any { it.str("musicInlineBadgeRenderer", "icon", "iconType") == "MUSIC_EXPLICIT_BADGE" }

    fun parseItem(o: JSONObject): Item? {
        o.optJSONObject("musicTwoRowItemRenderer")?.let { return twoRow(it) }
        o.optJSONObject("musicResponsiveListItemRenderer")?.let { return responsive(it) }
        o.optJSONObject("playlistPanelVideoRenderer")?.let { return panel(it) }
        o.obj("playlistPanelVideoWrapperRenderer", "primaryRenderer", "playlistPanelVideoRenderer")?.let { return panel(it) }
        o.optJSONObject("musicNavigationButtonRenderer")?.let { r ->
            val ep = r.obj("clickCommand", "browseEndpoint") ?: return null
            val c = r.obj("solid")?.optLong("leftStripeColor", 0xFF6750A4) ?: 0xFF6750A4
            return Category(r.optJSONObject("buttonText").runsText(), ep.optString("browseId"), ep.optString("params").ifEmpty { null }, c.toInt() or 0xFF000000.toInt())
        }
        o.optJSONObject("tileRenderer")?.let { return tvTile(it) }
        (o.optJSONObject("gridVideoRenderer") ?: o.optJSONObject("compactVideoRenderer") ?: o.optJSONObject("playlistVideoRenderer"))?.let { return tvVideo(it) }
        (o.optJSONObject("gridPlaylistRenderer") ?: o.optJSONObject("compactPlaylistRenderer"))?.let { return tvPlaylist(it) }
        return null
    }

    private fun tvVideo(r: JSONObject): Song? {
        val vid = r.optString("videoId").ifEmpty { r.str("navigationEndpoint", "watchEndpoint", "videoId") ?: return null }
        val title = r.optJSONObject("title").runsText().ifEmpty { return null }
        val by = r.optJSONObject("shortBylineText").runsText()
            .ifEmpty { r.optJSONObject("longBylineText").runsText() }
            .ifEmpty { r.optJSONObject("ownerText").runsText() }
        val artists = if (by.isNotEmpty()) listOf(Ref(by, null)) else emptyList()
        val dur = parseDuration(r.optJSONObject("lengthText").runsText())
        val thumb = thumbOf(r)
        val we = r.obj("navigationEndpoint", "watchEndpoint")
        return Song(vid, title, artists, null, dur, thumb, false, isVideoType(we, thumb), we?.optString("playlistId"))
    }

    private fun tvTile(r: JSONObject): Item? {
        val meta = r.obj("metadata", "tileMetadataRenderer") ?: return null
        val title = meta.optJSONObject("title").runsText().ifEmpty { return null }
        val lines = meta.arr("lines").objs().map { it.obj("lineRenderer", "items", 0, "lineItemRenderer", "text").runsText() }.filter { it.isNotEmpty() }
        val sub = lines.joinToString(" • ")
        val thumb = thumbOf(r.optJSONObject("header")) ?: thumbOf(r)
        val cmd = r.optJSONObject("onSelectCommand") ?: r.optJSONObject("navigationEndpoint")
        val we = cmd?.optJSONObject("watchEndpoint")
        val vid = we?.optString("videoId")?.ifEmpty { null }
        if (vid != null) {
            val artist = lines.firstOrNull()?.let { listOf(Ref(it, null)) } ?: emptyList()
            return Song(vid, title, artist, null, 0, thumb, false, isVideoType(we, thumb), we.optString("playlistId").ifEmpty { null }, extra = sub)
        }
        val be = cmd?.optJSONObject("browseEndpoint") ?: return null
        val bid = be.optString("browseId").ifEmpty { return null }
        return when {
            bid.startsWith("MPRE") -> Album(bid, title, sub, thumb)
            bid.startsWith("UC") -> Artist(bid, title, sub, thumb)
            else -> Playlist(bid, title, sub, thumb, bid.removePrefix("VL").takeIf { bid.startsWith("VL") })
        }
    }

    private fun tvPlaylist(r: JSONObject): Playlist? {
        val pid = r.optString("playlistId").ifEmpty { r.str("navigationEndpoint", "browseEndpoint", "browseId")?.removePrefix("VL") ?: return null }
        val title = r.optJSONObject("title").runsText().ifEmpty { return null }
        val sub = r.optJSONObject("shortBylineText").runsText().ifEmpty { r.optJSONObject("videoCountText").runsText() }
        val bid = r.str("navigationEndpoint", "browseEndpoint", "browseId")?.ifEmpty { null } ?: "VL$pid"
        return Playlist(bid, title, sub, thumbOf(r), pid)
    }

    private fun twoRow(r: JSONObject): Item? {
        val title = r.optJSONObject("title").runsText()
        val subRuns = r.arr("subtitle", "runs").objs()
        val subtitle = subRuns.joinToString("") { it.optString("text") }
        val thumb = thumbOf(r.optJSONObject("thumbnailRenderer"))
        val nav = r.optJSONObject("navigationEndpoint") ?: return null
        nav.optJSONObject("watchEndpoint")?.let { we ->
            val (artists, album) = refsFromRuns(subRuns)
            return Song(we.optString("videoId"), title, artists, album, 0, thumb, explicitBadge(r), isVideoType(we), we.optString("playlistId").ifEmpty { null }, extra = subtitle)
        }
        nav.optJSONObject("watchPlaylistEndpoint")?.let { wp ->
            val pid = wp.optString("playlistId")
            return Playlist("VL$pid", title, subtitle, thumb, pid, true)
        }
        val be = nav.optJSONObject("browseEndpoint") ?: return null
        val id = be.optString("browseId")
        val overlayPid = r.str("thumbnailOverlay", "musicItemThumbnailOverlayRenderer", "content", "musicPlayButtonRenderer", "playNavigationEndpoint", "watchPlaylistEndpoint", "playlistId")
        return when (pageType(be)) {
            "MUSIC_PAGE_TYPE_ALBUM", "MUSIC_PAGE_TYPE_AUDIOBOOK" -> Album(id, title, subtitle, thumb, overlayPid)
            "MUSIC_PAGE_TYPE_PLAYLIST", "MUSIC_PAGE_TYPE_PODCAST_SHOW_DETAIL_PAGE" -> Playlist(id, title, subtitle, thumb, overlayPid)
            "MUSIC_PAGE_TYPE_ARTIST", "MUSIC_PAGE_TYPE_USER_CHANNEL", "MUSIC_PAGE_TYPE_LIBRARY_ARTIST" -> Artist(id, title, subtitle, thumb)
            else -> when {
                id.startsWith("MPRE") -> Album(id, title, subtitle, thumb, overlayPid)
                id.startsWith("VL") || id.startsWith("PL") || id.startsWith("RD") -> Playlist(id, title, subtitle, thumb, overlayPid)
                id.startsWith("UC") -> Artist(id, title, subtitle, thumb)
                else -> Playlist(id, title, subtitle, thumb, overlayPid)
            }
        }
    }

    private fun responsive(r: JSONObject): Item? {
        val cols = r.arr("flexColumns").objs().map { it.obj("musicResponsiveListItemFlexColumnRenderer", "text") }
        val title = cols.getOrNull(0).runsText()
        if (title.isEmpty()) return null
        val subRuns = cols.drop(1).flatMap { it?.optJSONArray("runs").objs() }
        val thumb = thumbOf(r.optJSONObject("thumbnail"))
        val overlayWatch = r.obj("overlay", "musicItemThumbnailOverlayRenderer", "content", "musicPlayButtonRenderer", "playNavigationEndpoint", "watchEndpoint")
        val titleWatch = cols.getOrNull(0).obj("runs", 0, "navigationEndpoint", "watchEndpoint")
        val videoId = r.str("playlistItemData", "videoId") ?: overlayWatch?.optString("videoId") ?: titleWatch?.optString("videoId")
        val be = r.obj("navigationEndpoint", "browseEndpoint")
        if (!videoId.isNullOrEmpty() && be == null) {
            val (artists, album) = refsFromRuns(subRuns)
            val fixed = r.arr("fixedColumns").objs().map { it.obj("musicResponsiveListItemFixedColumnRenderer", "text").runsText() }
            val dur = fixed.map { parseDuration(it) }.firstOrNull { it > 0 } ?: subRuns.map { parseDuration(it.optString("text")) }.firstOrNull { it > 0 } ?: 0
            val texts = subRuns.map { it.optString("text") }.filter { it != " • " && it.isNotBlank() }.toMutableList()
            if (texts.isNotEmpty() && texts[0] in typeLabels) texts.removeAt(0)
            val extra = texts.filter { parseDuration(it) == 0 && !it.contains("回再生") && !it.endsWith("views") }.joinToString(" • ")
            val we = titleWatch ?: overlayWatch
            val setVid = r.str("playlistItemData", "playlistSetVideoId")?.ifEmpty { null }
            return Song(videoId, title, artists, album, dur, thumb, explicitBadge(r), isVideoType(we), we?.optString("playlistId")?.ifEmpty { null }, we?.optString("params")?.ifEmpty { null }, extra, setVideoId = setVid)
        }
        if (be != null) {
            val id = be.optString("browseId")
            val texts = subRuns.map { it.optString("text") }.toMutableList()
            val sub = texts.joinToString("")
            return when (pageType(be)) {
                "MUSIC_PAGE_TYPE_ALBUM", "MUSIC_PAGE_TYPE_AUDIOBOOK" -> Album(id, title, sub, thumb)
                "MUSIC_PAGE_TYPE_ARTIST", "MUSIC_PAGE_TYPE_USER_CHANNEL", "MUSIC_PAGE_TYPE_LIBRARY_ARTIST" -> Artist(id, title, sub, thumb)
                else -> when {
                    id.startsWith("MPRE") -> Album(id, title, sub, thumb)
                    id.startsWith("UC") || id.startsWith("MPLA") -> Artist(id, title, sub, thumb)
                    else -> Playlist(id, title, sub, thumb)
                }
            }
        }
        return null
    }

    private fun panel(r: JSONObject): Song? {
        val videoId = r.optString("videoId").ifEmpty { return null }
        val runs = r.arr("longBylineText", "runs").objs()
        val (artists, album) = refsFromRuns(runs)
        val fallbackArtist = if (artists.isEmpty()) runs.firstOrNull()?.optString("text")?.let { listOf(Ref(it, null)) } ?: emptyList() else artists
        val we = r.obj("navigationEndpoint", "watchEndpoint")
        return Song(videoId, r.optJSONObject("title").runsText(), fallbackArtist, album,
            parseDuration(r.optJSONObject("lengthText").runsText()), thumbOf(r), explicitBadge(r), isVideoType(we),
            we?.optString("playlistId")?.ifEmpty { null }, we?.optString("params")?.ifEmpty { null })
    }

    fun parseShelves(contents: JSONArray?): List<Shelf> {
        val out = ArrayList<Shelf>()
        val loose = ArrayList<Item>()
        fun flushLoose() {
            if (loose.isNotEmpty()) {
                out.add(Shelf("検索結果", ArrayList(loose)))
                loose.clear()
            }
        }
        fun addFrom(o: JSONObject) {
            o.optJSONObject("itemSectionRenderer")?.let { sec ->
                for (c in sec.optJSONArray("contents").objs()) addFrom(c)
                return
            }
            val sh = parseShelf(o)
            if (sh != null) {
                if (sh.items.isNotEmpty()) { flushLoose(); out.add(sh) }
                return
            }
            // YouTube Music 2025/2026 search returns direct musicResponsiveListItemRenderer entries inside itemSectionRenderer
            parseItem(o)?.let { loose.add(it) }
        }
        for (c in contents.objs()) addFrom(c)
        flushLoose()
        return out
    }

    private fun parseShelf(o: JSONObject): Shelf? {
        o.optJSONObject("musicCarouselShelfRenderer")?.let { s ->
            val h = s.obj("header", "musicCarouselShelfBasicHeaderRenderer")
            val more = h.obj("moreContentButton", "buttonRenderer", "navigationEndpoint", "browseEndpoint")
                ?: h.obj("title", "runs", 0, "navigationEndpoint", "browseEndpoint")
            return Shelf(h?.optJSONObject("title").runsText(), s.optJSONArray("contents").objs().mapNotNull { parseItem(it) },
                h?.optJSONObject("strapline").runsText().ifEmpty { null },
                more?.let { Endpoint(it.optString("browseId"), it.optString("params").ifEmpty { null }) },
                thumbOf(h?.optJSONObject("thumbnail")),
                s.arr("contents").obj(0)?.has("musicResponsiveListItemRenderer") == true)
        }
        o.optJSONObject("musicImmersiveCarouselShelfRenderer")?.let { s ->
            val h = s.obj("header", "musicCarouselShelfBasicHeaderRenderer")
            return Shelf(h?.optJSONObject("title").runsText(), s.optJSONArray("contents").objs().mapNotNull { parseItem(it) })
        }
        o.optJSONObject("musicShelfRenderer")?.let { s ->
            val more = s.obj("bottomEndpoint", "browseEndpoint")
            return Shelf(s.optJSONObject("title").runsText(), s.optJSONArray("contents").objs().mapNotNull { parseItem(it) }, null,
                more?.let { Endpoint(it.optString("browseId"), it.optString("params").ifEmpty { null }) })
        }
        o.optJSONObject("gridRenderer")?.let { s ->
            return Shelf(s.obj("header", "gridHeaderRenderer", "title").runsText(), s.optJSONArray("items").objs().mapNotNull { parseItem(it) })
        }
        o.optJSONObject("musicPlaylistShelfRenderer")?.let { s ->
            return Shelf("", s.optJSONArray("contents").objs().mapNotNull { parseItem(it) })
        }
        o.optJSONObject("musicCardShelfRenderer")?.let { s ->
            val title = s.optJSONObject("title").runsText()
            val overlayNav = s.obj("thumbnailOverlay", "musicItemThumbnailOverlayRenderer", "content", "musicPlayButtonRenderer", "playNavigationEndpoint")
            val btnNav = s.arr("buttons").objs().firstNotNullOfOrNull { b ->
                val br = b.optJSONObject("buttonRenderer")
                br?.optJSONObject("command") ?: br?.optJSONObject("navigationEndpoint")
            }
            val nav = s.obj("title", "runs", 0, "navigationEndpoint") ?: s.optJSONObject("onTap") ?: overlayNav ?: btnNav
            val thumb = thumbOf(s.optJSONObject("thumbnail"))
            val sub = s.optJSONObject("subtitle").runsText()
            val subRuns = s.arr("subtitle", "runs").objs()
            val watchEp = nav?.optJSONObject("watchEndpoint") ?: overlayNav?.optJSONObject("watchEndpoint")
            val browseEp = nav?.optJSONObject("browseEndpoint")
            val top: Item? = when {
                browseEp != null && nav?.optJSONObject("watchEndpoint") == null -> {
                    val id = browseEp.optString("browseId")
                    when (pageType(browseEp)) {
                        "MUSIC_PAGE_TYPE_ARTIST", "MUSIC_PAGE_TYPE_USER_CHANNEL" -> Artist(id, title, sub, thumb)
                        "MUSIC_PAGE_TYPE_ALBUM" -> Album(id, title, sub, thumb)
                        else -> Playlist(id, title, sub, thumb)
                    }
                }
                watchEp != null -> {
                    val (ar, al) = refsFromRuns(subRuns)
                    val extra = subRuns.map { it.optString("text") }.filter { it != " • " && it.isNotBlank() && it !in typeLabels && parseDuration(it) == 0 && !it.contains("回再生") && !it.endsWith("views") }.joinToString(" • ")
                    Song(watchEp.optString("videoId"), title, ar, al, subRuns.map { parseDuration(it.optString("text")) }.firstOrNull { it > 0 } ?: 0, thumb, false, isVideoType(watchEp), watchEp.optString("playlistId").ifEmpty { null }, extra = extra.ifEmpty { sub })
                }
                else -> null
            }
            val rest = s.optJSONArray("contents").objs().mapNotNull { parseItem(it) }
            return Shelf(s.obj("header", "musicCardShelfHeaderBasicRenderer", "title").runsText().ifEmpty { "トップの検索結果" }, listOfNotNull(top) + rest)
        }
        return null
    }

    /** Recursively collect every list/card item in document order (resilient against layout changes). */
    fun collectItems(node: Any?): List<Item> {
        val out = ArrayList<Item>()
        fun walk(n: Any?) {
            when (n) {
                is JSONObject -> {
                    val item = if (n.has("musicTwoRowItemRenderer") || n.has("musicResponsiveListItemRenderer") ||
                        n.has("playlistPanelVideoRenderer") || n.has("tileRenderer") ||
                        n.has("gridVideoRenderer") || n.has("compactVideoRenderer") ||
                        n.has("playlistVideoRenderer") || n.has("gridPlaylistRenderer") ||
                        n.has("compactPlaylistRenderer")) parseItem(n) else null
                    if (item != null) { out.add(item); return }
                    val keys = n.keys()
                    while (keys.hasNext()) { val k = keys.next(); if (k != "menu" && k != "header" && k != "thumbnail") walk(n.opt(k)) }
                }
                is JSONArray -> for (i in 0 until n.length()) walk(n.opt(i))
            }
        }
        walk(node)
        return out
    }

    fun findKey(node: Any?, key: String): Any? {
        when (node) {
            is JSONObject -> {
                if (node.has(key)) return node.opt(key)
                val keys = node.keys()
                while (keys.hasNext()) { findKey(node.opt(keys.next()), key)?.let { return it } }
            }
            is JSONArray -> for (i in 0 until node.length()) findKey(node.opt(i), key)?.let { return it }
        }
        return null
    }

    fun nextToken(node: Any?): String? {
        (findKey(node, "nextContinuationData") as? JSONObject)?.optString("continuation")?.ifEmpty { null }?.let { return it }
        (findKey(node, "continuationCommand") as? JSONObject)?.optString("token")?.ifEmpty { null }?.let { return it }
        return null
    }

    private fun parseBrowse(j: JSONObject, browseId: String): BrowsePage {
        val two = j.obj("contents", "twoColumnBrowseResultsRenderer")
        if (two != null) {
            val primary = two.arr("tabs", 0, "tabRenderer", "content", "sectionListRenderer", "contents")
            val h = primary.obj(0, "musicResponsiveHeaderRenderer")
                ?: primary.obj(0, "musicEditablePlaylistDetailHeaderRenderer", "header", "musicResponsiveHeaderRenderer")
            val secondary = two.arr("secondaryContents", "sectionListRenderer", "contents")
            val mainShelf = secondary.objs().firstOrNull { it.has("musicShelfRenderer") || it.has("musicPlaylistShelfRenderer") }
            val shelfObj = mainShelf?.optJSONObject("musicShelfRenderer") ?: mainShelf?.optJSONObject("musicPlaylistShelfRenderer")
            val thumb = thumbOf(h?.optJSONObject("thumbnail"))
            val strap = h.obj("straplineTextOne")
            val strapRuns = strap?.optJSONArray("runs").objs()
            val artistRef = strapRuns.firstOrNull { it.has("navigationEndpoint") }?.let { Ref(it.optString("text"), it.str("navigationEndpoint", "browseEndpoint", "browseId")) }
            val isAlbum = browseId.startsWith("MPRE")
            var songs = shelfObj?.optJSONArray("contents").objs().mapNotNull { parseItem(it) as? Song }
            if (isAlbum) songs = songs.map { s ->
                s.copy(thumb = s.thumb ?: thumb, album = s.album ?: Ref(h?.optJSONObject("title").runsText(), browseId),
                    artists = if (s.artists.isEmpty() && artistRef != null) listOf(artistRef) else s.artists)
            }
            val playPid = findKey(h, "watchPlaylistEndpoint").let { (it as? JSONObject)?.optString("playlistId") }
                ?: (findKey(h, "watchEndpoint") as? JSONObject)?.optString("playlistId")
                ?: if (browseId.startsWith("VL")) browseId.substring(2) else null
            if (!isAlbum && playPid != null) songs = songs.map { s -> if (s.playlistId == null) s.copy(playlistId = playPid) else s }
            val others = parseShelves(JSONArray().apply { secondary.objs().filter { it !== mainShelf }.forEach { put(it) } })
            return BrowsePage(
                title = h?.optJSONObject("title").runsText(),
                subtitle = listOf(strap.runsText(), h?.optJSONObject("subtitle").runsText()).filter { it.isNotEmpty() }.joinToString(" • "),
                secondSubtitle = h?.optJSONObject("secondSubtitle").runsText() ?: "",
                description = h.obj("description", "musicDescriptionShelfRenderer", "description").runsText(),
                thumb = thumb, songs = songs, shelves = others,
                continuation = nextToken(shelfObj), playlistId = playPid, isAlbum = isAlbum, artistRef = artistRef
            )
        }
        val sl = j.obj("contents", "singleColumnBrowseResultsRenderer", "tabs", 0, "tabRenderer", "content", "sectionListRenderer")
        val contents = sl?.optJSONArray("contents")
        val header = j.optJSONObject("header")
        val imm = header?.optJSONObject("musicImmersiveHeaderRenderer") ?: header?.optJSONObject("musicVisualHeaderRenderer")
        if (imm != null || browseId.startsWith("UC") || browseId.startsWith("MPLA")) {
            val shelves = parseShelves(contents)
            val desc = contents.objs().firstNotNullOfOrNull { it.obj("musicDescriptionShelfRenderer", "description")?.runsText() }
                ?: imm?.optJSONObject("description").runsText()
            val radio = imm.obj("startRadioButton", "buttonRenderer", "navigationEndpoint", "watchPlaylistEndpoint")?.optString("playlistId")
            val shuffle = imm.obj("playButton", "buttonRenderer", "navigationEndpoint", "watchPlaylistEndpoint")?.optString("playlistId")
            val subs = imm.obj("subscriptionButton", "subscribeButtonRenderer", "subscriberCountText").runsText()
            val monthly = imm?.optJSONObject("monthlyListenerCount").runsText()
            val subLine = listOf(if (subs.isNotEmpty()) "登録者 $subs" else "", monthly).filter { it.isNotEmpty() }.joinToString(" • ")
            val banner = thumbOf(imm?.optJSONObject("thumbnail"))
            val avatar = thumbOf(imm?.optJSONObject("foregroundThumbnail")) ?: banner
            val top = shelves.firstOrNull { it.isSongList }
            return BrowsePage(
                title = imm?.optJSONObject("title").runsText(),
                subtitle = subLine,
                description = desc ?: "",
                thumb = avatar,
                bannerThumb = banner ?: avatar,
                songs = top?.items?.filterIsInstance<Song>() ?: emptyList(),
                shelves = shelves.filter { it !== top },
                radioPlaylistId = radio,
                shufflePlaylistId = shuffle,
                topSongsMore = top?.more,
                isArtist = true,
                artistRef = Ref(imm?.optJSONObject("title").runsText(), browseId),
            )
        }
        val det = header?.optJSONObject("musicDetailHeaderRenderer")
            ?: header?.obj("musicEditablePlaylistDetailHeaderRenderer", "header", "musicDetailHeaderRenderer")
            ?: header?.optJSONObject("playlistHeaderRenderer")
            ?: (findKey(j, "playlistHeaderRenderer") as? JSONObject)
        val shelves = parseShelves(contents)
        val main = contents.objs().firstOrNull { it.has("musicShelfRenderer") || it.has("musicPlaylistShelfRenderer") }
        val mainObj = main?.optJSONObject("musicShelfRenderer") ?: main?.optJSONObject("musicPlaylistShelfRenderer")
        val title = det?.optJSONObject("title").runsText()
            .ifEmpty { header?.obj("musicHeaderRenderer", "title").runsText() }
        val thumb = thumbOf(det?.optJSONObject("thumbnail"))
        val plId = if (browseId.startsWith("VL")) browseId.substring(2) else null
        val shelfSongs = mainObj?.optJSONArray("contents").objs().mapNotNull { parseItem(it) as? Song }
        val rawSongs = if (shelfSongs.isNotEmpty()) shelfSongs
        else if (plId != null) collectItems(j.opt("contents")).filterIsInstance<Song>()
        else emptyList()
        val songs = rawSongs.map { s -> if (s.playlistId == null && plId != null) s.copy(playlistId = plId) else s }
        val hasPlaylistHeader = det != null || plId != null
        return BrowsePage(
            title = title,
            subtitle = det?.optJSONObject("subtitle").runsText()
                .ifEmpty { det?.optJSONObject("ownerText").runsText() },
            secondSubtitle = det?.optJSONObject("secondSubtitle").runsText()
                .ifEmpty { det?.optJSONObject("numVideosText").runsText() },
            description = det?.optJSONObject("description").runsText() ?: "",
            thumb = thumb ?: songs.firstOrNull()?.thumb,
            songs = if (hasPlaylistHeader) songs else emptyList(),
            shelves = if (hasPlaylistHeader) shelves.filter { s -> s.items.none { it in songs } } else shelves,
            continuation = nextToken(mainObj ?: j.opt("contents")),
            playlistId = plId,
            isAlbum = browseId.startsWith("MPRE")
        )
    }

    fun colorOf(argb: Long) = (0xFF shl 24) or (argb.toInt() and 0x00FFFFFF)
}

/** YouTube TV OAuth 2.0 Device Code flow: completes sign-in in-app without launching a browser/WebView. */
object TvAuth {
    private val JSON = MediaType.parse("application/json; charset=utf-8")
    // shortcut: hardcoded YouTube TV OAuth client from kabuki JS, scrape dynamically if Google rotates it
    private const val CLIENT_ID = "861556708454-d6dlm3lh05idd8npek18k6be8ba3oc68.apps.googleusercontent.com"
    private const val CLIENT_SECRET = "SboVhoG9s0rNafixCSGGKXAT"
    private const val SCOPE = "http://gdata.youtube.com https://www.googleapis.com/auth/youtube-paid-content"
    const val UA = "Mozilla/5.0 (ChromiumStylePlatform) Cobalt/Version"
    const val TV_VERSION = "7.20251201.00.00"

    data class DeviceCode(
        val deviceCode: String,
        val userCode: String,
        val verificationUrl: String,
        val intervalSec: Int,
        val expiresInSec: Int
    )

    sealed class PollResult {
        object Pending : PollResult()
        object SlowDown : PollResult()
        data class Success(val accessToken: String, val refreshToken: String, val expiresInSec: Int) : PollResult()
        data class Failed(val reason: String) : PollResult()
    }

    fun parseDeviceCode(raw: String): DeviceCode {
        val j = JSONObject(raw)
        val dc = j.optString("device_code")
        val uc = j.optString("user_code")
        if (dc.isEmpty() || uc.isEmpty()) throw RuntimeException("コードを取得できませんでした")
        val rawUrl = j.optString("verification_url", "https://www.google.com/device").trim()
        val httpsUrl = if (rawUrl.startsWith("http://", ignoreCase = true)) "https://${rawUrl.substring(7)}"
        else rawUrl.ifEmpty { "https://www.google.com/device" }
        return DeviceCode(
            deviceCode = dc,
            userCode = uc,
            verificationUrl = httpsUrl,
            intervalSec = j.optInt("interval", 5).coerceIn(3, 30),
            expiresInSec = j.optInt("expires_in", 1800)
        )
    }

    /** Builds an HTTPS Google device activation URL pre-populated with [userCode]. */
    fun buildActivationUrl(verificationUrl: String, userCode: String): String {
        val raw = verificationUrl.trim().ifEmpty { "https://www.google.com/device" }
        val base = if (raw.startsWith("http://", ignoreCase = true)) "https://${raw.substring(7)}" else raw
        val code = userCode.trim()
        if (code.isEmpty()) return base
        val sep = if (base.contains('?')) '&' else '?'
        return "$base${sep}user_code=${URLEncoder.encode(code, "UTF-8")}"
    }

    fun parsePollResponse(httpCode: Int, raw: String): PollResult {
        val j = try { JSONObject(raw) } catch (_: Throwable) { return PollResult.Failed("応答の解析に失敗しました (HTTP $httpCode)") }
        if (httpCode in 200..299 && j.has("access_token")) {
            return PollResult.Success(
                j.getString("access_token"),
                j.optString("refresh_token"),
                j.optInt("expires_in", 3600)
            )
        }
        return when (j.optString("error")) {
            "authorization_pending" -> PollResult.Pending
            "slow_down" -> PollResult.SlowDown
            "access_denied" -> PollResult.Failed("認証が拒否されました")
            "expired_token" -> PollResult.Failed("コードの有効期限が切れました")
            else -> PollResult.Failed(j.optString("error_description").ifEmpty { j.optString("error", "HTTP $httpCode") })
        }
    }

    fun requestDeviceCode(): DeviceCode {
        val body = JSONObject()
            .put("client_id", CLIENT_ID)
            .put("scope", SCOPE)
            .put("device_id", UUID.randomUUID().toString())
            .put("device_model", "ytlr::")
        val req = Request.Builder()
            .url("https://www.youtube.com/o/oauth2/device/code")
            .header("User-Agent", UA)
            .post(RequestBody.create(JSON, body.toString()))
            .build()
        Http.client.newCall(req).execute().use { r ->
            val txt = r.body()?.string() ?: ""
            if (!r.isSuccessful) throw RuntimeException("コード取得エラー (HTTP ${r.code()})")
            return parseDeviceCode(txt)
        }
    }

    fun pollToken(deviceCode: String): PollResult {
        val body = JSONObject()
            .put("client_id", CLIENT_ID)
            .put("client_secret", CLIENT_SECRET)
            .put("code", deviceCode)
            .put("grant_type", "http://oauth.net/grant_type/device/1.0")
        val req = Request.Builder()
            .url("https://www.youtube.com/o/oauth2/token")
            .header("User-Agent", UA)
            .post(RequestBody.create(JSON, body.toString()))
            .build()
        Http.client.newCall(req).execute().use { r ->
            return parsePollResponse(r.code(), r.body()?.string() ?: "")
        }
    }

    @Synchronized
    fun ensureAccessToken(forceRefresh: Boolean = false): String? {
        val ref = Prefs.ytOAuthRefresh
        if (ref.isEmpty()) return null
        val cur = Prefs.ytOAuthAccess
        if (!forceRefresh && cur.isNotEmpty() && System.currentTimeMillis() < Prefs.ytOAuthExpiry - 60_000L) return cur
        return try {
            val body = JSONObject()
                .put("client_id", CLIENT_ID)
                .put("client_secret", CLIENT_SECRET)
                .put("refresh_token", ref)
                .put("grant_type", "refresh_token")
            val req = Request.Builder()
                .url("https://www.youtube.com/o/oauth2/token")
                .header("User-Agent", UA)
                .post(RequestBody.create(JSON, body.toString()))
                .build()
            Http.client.newCall(req).execute().use { r ->
                if (!r.isSuccessful) return null
                val j = JSONObject(r.body()?.string() ?: "{}")
                val tok = j.optString("access_token")
                if (tok.isEmpty()) return null
                Prefs.ytOAuthAccess = tok
                Prefs.ytOAuthExpiry = System.currentTimeMillis() + j.optInt("expires_in", 3600) * 1000L
                app.soniva.auth.Accounts.syncActiveCredentials()
                tok
            }
        } catch (t: Throwable) {
            SonivaRuntime.logW("TvAuth", "refresh failed", t)
            null
        }
    }
}
