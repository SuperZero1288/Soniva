package app.soniva.discord

import app.soniva.Prefs
import app.soniva.SonivaRuntime
import app.soniva.model.Song
import app.soniva.net.Http
import app.soniva.net.SoundCloud
import app.soniva.player.LocalTrackMeta
import app.soniva.player.PState
import app.soniva.ui.ImageUrls
import okhttp3.MediaType
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * Discord Rich Presence over the Gateway (cross-platform JVM: Android + Windows/macOS/Linux).
 * Shows "Listening to …" with title, artist, album art and a progress bar.
 */
object DiscordRpc {
    private const val TAG = "DiscordRpc"
    // Public neutral Discord RPC application ("RichPresence") so album artwork proxies without manual App ID setup.
    const val DEFAULT_APP_ID = "1054951789318909972"
    const val ACT_MODE_SONIVA_SRC = 0
    const val ACT_MODE_ARTIST_TITLE = 1
    const val ACT_MODE_CUSTOM = 2

    private val sched = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "discord").apply { isDaemon = true }
    }
    private var updateTask: ScheduledFuture<*>? = null
    private var heartbeatTask: ScheduledFuture<*>? = null
    private var reconnectTask: ScheduledFuture<*>? = null

    private var ws: WebSocket? = null
    private var connected = false
    private var ready = false
    private var mySessionId: String? = null
    private var otherActivityActive = false
    private var lastForcePushAt = 0L
    private var seq: Int? = null
    private var heartbeatMs = 41250L
    private var lastPayload: String? = null
    private var pending: JSONObject? = null
    private val assetCache = HashMap<String, String>()
    private var backoff = 2000L
    var status: String = "未接続"
        private set
    val statusListeners = ArrayList<() -> Unit>()

    private fun setStatus(s: String) {
        status = s
        SonivaRuntime.ui { statusListeners.toList().forEach { it() } }
    }

    val enabled get() = Prefs.discordRpc && Prefs.discordToken.isNotEmpty()

    /** Called by playback service or settings whenever playback/RPC preferences change. */
    fun onPlayback(forceRefresh: Boolean = false) {
        if (!enabled) { if (connected) disconnect(); return }
        val snap = SonivaRuntime.platform.discordPlaybackSnapshot()
        val song = snap?.song
        val st = snap?.state ?: PState.IDLE
        val pos = snap?.positionMs ?: 0L
        val dur = snap?.durationMs ?: 0L
        val delayMs = if (forceRefresh) 150L else 600L
        sched.execute {
            updateTask?.cancel(false)
            updateTask = sched.schedule({
                if (forceRefresh) lastPayload = null
                buildAndSend(song, st, pos, dur)
            }, delayMs, TimeUnit.MILLISECONDS)
        }
    }

    fun clear() { sched.execute { sendPresence(null) } }

    fun effectiveAppId(configured: String = Prefs.discordAppId): String =
        configured.trim().ifEmpty { DEFAULT_APP_ID }

    fun resolveActivityName(
        song: Song,
        mode: Int = Prefs.discordActivityMode,
        customName: String = Prefs.discordActivityName,
    ): String {
        val isSc = SoundCloud.isTrack(song.videoId)
        val isLocal = LocalTrackMeta.isLocal(song.videoId)
        val srcTag = when {
            isLocal -> "Soniva・ローカル"
            isSc -> "Soniva・SC"
            song.isVideo -> "Soniva・YT"
            else -> "Soniva・YTM"
        }
        val raw = when (mode) {
            ACT_MODE_ARTIST_TITLE -> listOf(song.artistText.trim(), song.title.trim())
                .filter { it.isNotEmpty() }
                .joinToString("・")
                .ifEmpty { "Soniva" }
            ACT_MODE_CUSTOM -> customName.trim().ifEmpty { srcTag }
            else -> srcTag
        }
        return raw.take(127).padEnd(2, ' ')
    }

    /** Builds up to 2 Discord activity buttons: source ("YTMで聴く"/"SCで聴く") and optional future Soniva button. */
    fun resolveButtons(
        song: Song,
        btnYtm: Boolean = Prefs.discordBtnYtm,
        btnSc: Boolean = Prefs.discordBtnSc,
        btnSoniva: Boolean = Prefs.discordBtnSoniva,
        sonivaMode: Int = Prefs.discordBtnSonivaMode,
        sonivaUrl: String = Prefs.discordSonivaUrl,
        forPreview: Boolean = false,
    ): List<Pair<String, String>> {
        val out = ArrayList<Pair<String, String>>(2)
        val isSc = SoundCloud.isTrack(song.videoId)
        val isLocal = LocalTrackMeta.isLocal(song.videoId)
        if (isSc && btnSc) {
            out.add("SoundCloudで聴く" to song.extra.ifEmpty { "https://soundcloud.com" })
        } else if (!isSc && !isLocal && btnYtm) {
            out.add("YouTube Musicで聴く" to "https://music.youtube.com/watch?v=${song.videoId}")
        }
        if (btnSoniva && out.size < 2) {
            val label = if (sonivaMode == 1) "Sonivaをインストール" else "Sonivaで聴く"
            val url = sonivaUrl.trim()
            val validUrl = url.startsWith("https://") || url.startsWith("http://")
            if (validUrl) out.add(label to url)
            else if (forPreview) out.add(label to "")
        }
        return out
    }

    /** Returns true when another Discord session (PC/game/Spotify) currently displays a non-custom-status activity. */
    fun hasOtherRichPresence(sessions: List<Pair<String, List<Int>>>, ownSessionId: String?): Boolean =
        sessions.any { (sid, types) -> (ownSessionId == null || sid != ownSessionId) && types.any { it != 4 } }

    fun artworkUrls(song: Song): List<String> = buildList {
        if (LocalTrackMeta.isLocal(song.videoId)) {
            LocalTrackMeta.cachedOnlineArtUrl(song.videoId)?.let { add(it) }
            return@buildList
        }
        song.thumb?.takeIf { it.isNotBlank() }?.let { raw ->
            val big = ImageUrls.sized(raw, 512)
            add(big)
            if (big != raw) add(raw)
        }
        if (song.videoId.isNotBlank() && !SoundCloud.isTrack(song.videoId)) {
            add("https://i.ytimg.com/vi/${song.videoId}/hqdefault.jpg")
        }
    }

    private fun buildAndSend(song: Song?, st: PState, pos: Long, dur: Long) {
        if (song == null || st == PState.IDLE || st == PState.ERROR) { sendPresence(null); return }
        if (!Prefs.discordForcePriority && otherActivityActive) { sendPresence(null); return }
        val act = JSONObject()
        act.put("name", resolveActivityName(song))
        act.put("type", 2) // LISTENING
        if (Prefs.discordForcePriority) act.put("created_at", System.currentTimeMillis())
        if (Prefs.discordShowTitle && song.title.isNotBlank()) {
            act.put("details", song.title.take(127).padEnd(2, ' '))
        }
        if (Prefs.discordShowArtist) {
            act.put("state", song.artistText.ifEmpty { "Soniva" }.take(127).padEnd(2, ' '))
        }
        val appId = effectiveAppId()
        act.put("application_id", appId)
        if (Prefs.discordShowTimestamps && st == PState.PLAYING && dur > 0) {
            val start = System.currentTimeMillis() - pos
            act.put("timestamps", JSONObject().put("start", start).put("end", start + dur))
        }
        val assets = JSONObject()
        if (Prefs.discordShowArt) {
            val resolvedArt = artworkUrls(song).firstNotNullOfOrNull { externalAsset(appId, it) }
            if (resolvedArt != null) assets.put("large_image", resolvedArt)
        }
        if (Prefs.discordShowAlbum) {
            val alb = (song.album?.name ?: song.title).trim()
            if (alb.isNotEmpty()) assets.put("large_text", alb.take(127).padEnd(2, ' '))
        }
        if (st != PState.PLAYING) assets.put("small_text", "一時停止中")
        if (assets.length() > 0) act.put("assets", assets)
        val buttons = resolveButtons(song)
        if (buttons.isNotEmpty()) {
            val labels = JSONArray(); val urls = JSONArray()
            buttons.forEach { (l, u) -> labels.put(l); urls.put(u) }
            act.put("buttons", labels)
            act.put("metadata", JSONObject().put("button_urls", urls))
        }
        sendPresence(act)
    }

    /** Proxy an external image through Discord's media proxy so it can be used as an asset ("mp:external/..."). */
    private fun externalAsset(appId: String, url: String): String? {
        val key = "$appId|$url"
        assetCache[key]?.let { return it }
        return try {
            val body = JSONObject().put("urls", JSONArray().put(url)).toString()
            val req = Request.Builder().url("https://discord.com/api/v9/applications/$appId/external-assets")
                .post(RequestBody.create(MediaType.parse("application/json"), body))
                .header("Authorization", Prefs.discordToken.trim().trim('"'))
                .header("User-Agent", Http.desktopUA)
                .header("Origin", "https://discord.com")
                .build()
            Http.client.newCall(req).execute().use { r ->
                val t = r.body()?.string() ?: return null
                if (!r.isSuccessful) { SonivaRuntime.logW(TAG, "external-assets ${r.code()} $t"); return null }
                val path = JSONArray(t).optJSONObject(0)?.optString("external_asset_path")?.takeIf { it.isNotEmpty() && it != "null" } ?: return null
                val mp = if (path.startsWith("mp:")) path else "mp:$path"
                mp.also { assetCache[key] = it }
            }
        } catch (e: Throwable) { SonivaRuntime.logW(TAG, "asset", e); null }
    }

    private fun sendPresence(activity: JSONObject?) {
        val d = JSONObject()
            .put("since", if (activity == null) JSONObject.NULL else System.currentTimeMillis())
            .put("activities", if (activity == null) JSONArray() else JSONArray().put(activity))
            .put("status", "online")
            .put("afk", !Prefs.discordForcePriority)
        val payload = JSONObject().put("op", 3).put("d", d)
        if (activity == null && !connected) return
        pending = payload
        if (!connected) { connect(); return }
        if (ready) flush()
    }

    private fun flush() {
        val p = pending ?: return
        val s = p.toString()
        if (s == lastPayload) return
        if (ws?.send(s) == true) { lastPayload = s; pending = null }
    }

    private fun connect() {
        if (ws != null || !enabled) return
        setStatus("接続中…")
        val req = Request.Builder()
            .url("wss://gateway.discord.gg/?v=9&encoding=json")
            .header("Origin", "https://discord.com")
            .header("User-Agent", Http.desktopUA)
            .build()
        ws = Http.client.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) { sched.execute { connected = true } }
            override fun onMessage(webSocket: WebSocket, text: String) { sched.execute { handle(webSocket, text) } }
            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(1000, null) }
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) { sched.execute { closed(webSocket, code, reason) } }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) { sched.execute { closed(webSocket, -1, t.message ?: "error") } }
        })
    }

    private fun updateSessions(sessionsArr: JSONArray?) {
        if (sessionsArr == null) return
        val parsed = ArrayList<Pair<String, List<Int>>>(sessionsArr.length())
        for (i in 0 until sessionsArr.length()) {
            val s = sessionsArr.optJSONObject(i) ?: continue
            val sid = s.optString("session_id")
            val acts = s.optJSONArray("activities")
            val types = ArrayList<Int>()
            if (acts != null) {
                for (k in 0 until acts.length()) {
                    acts.optJSONObject(k)?.let { types.add(it.optInt("type", 0)) }
                }
            }
            parsed.add(sid to types)
        }
        val wasOther = otherActivityActive
        otherActivityActive = hasOtherRichPresence(parsed, mySessionId)
        if (!enabled) return
        val snap = SonivaRuntime.platform.discordPlaybackSnapshot()
        if (!Prefs.discordForcePriority) {
            if (otherActivityActive != wasOther) onPlayback(forceRefresh = true)
        } else if (otherActivityActive && snap?.song != null && snap.state == PState.PLAYING) {
            val now = SonivaRuntime.uptimeMs()
            if (now - lastForcePushAt >= 6_000L) {
                lastForcePushAt = now
                onPlayback(forceRefresh = true)
            }
        }
    }

    private fun scheduleHeartbeat(delayMs: Long) {
        heartbeatTask?.cancel(false)
        heartbeatTask = sched.schedule({
            ws?.send(JSONObject().put("op", 1).put("d", seq ?: JSONObject.NULL).toString())
            scheduleHeartbeat(heartbeatMs)
        }, delayMs, TimeUnit.MILLISECONDS)
    }

    private fun closed(socket: WebSocket, code: Int, reason: String) {
        if (socket !== ws) return
        SonivaRuntime.logW(TAG, "gateway closed $code $reason")
        ws = null; connected = false; ready = false; mySessionId = null; otherActivityActive = false; lastPayload = null
        heartbeatTask?.cancel(false); heartbeatTask = null
        if (code == 4004) { setStatus("トークンが無効です"); return }
        setStatus("再接続待ち")
        if (enabled && pending != null) {
            reconnectTask?.cancel(false)
            val delay = backoff
            backoff = minOf(backoff * 2, 60_000)
            reconnectTask = sched.schedule({ connect() }, delay, TimeUnit.MILLISECONDS)
        }
    }

    private fun handle(socket: WebSocket, text: String) {
        val j = try { JSONObject(text) } catch (_: Throwable) { return }
        if (j.has("s") && !j.isNull("s")) seq = j.optInt("s")
        when (j.optInt("op")) {
            10 -> {
                heartbeatMs = j.optJSONObject("d")?.optLong("heartbeat_interval", 41250) ?: 41250
                scheduleHeartbeat((heartbeatMs * 0.5).toLong())
                val props = JSONObject()
                    .put("os", "Windows")
                    .put("browser", "Chrome")
                    .put("device", "")
                    .put("system_locale", "ja")
                    .put("browser_user_agent", Http.desktopUA)
                    .put("browser_version", "131.0.0.0")
                    .put("os_version", "10")
                    .put("release_channel", "stable")
                    .put("client_build_number", 350000)
                val identify = JSONObject().put("op", 2).put("d", JSONObject()
                    .put("token", Prefs.discordToken.trim().trim('"'))
                    .put("capabilities", 16381)
                    .put("properties", props)
                    .put("presence", JSONObject().put("status", "online").put("since", 0).put("activities", JSONArray()).put("afk", false))
                    .put("compress", false)
                )
                socket.send(identify.toString())
            }
            0 -> when (j.optString("t")) {
                "READY" -> {
                    ready = true; backoff = 2000
                    val dObj = j.optJSONObject("d")
                    mySessionId = dObj?.optString("session_id")?.takeIf { it.isNotEmpty() }
                    val user = dObj?.optJSONObject("user")
                    user?.let { u ->
                        Prefs.discordName = u.optString("global_name").takeIf { it.isNotEmpty() && it != "null" } ?: u.optString("username")
                        val av = u.optString("avatar")
                        if (av.isNotEmpty() && av != "null") Prefs.discordAvatar = "https://cdn.discordapp.com/avatars/${u.optString("id")}/$av.png?size=128"
                    }
                    updateSessions(dObj?.optJSONArray("sessions"))
                    setStatus("接続済み")
                    if (!Prefs.discordForcePriority && otherActivityActive) sendPresence(null) else flush()
                }
                "SESSIONS_REPLACE" -> updateSessions(j.optJSONArray("d"))
            }
            1 -> socket.send(JSONObject().put("op", 1).put("d", seq ?: JSONObject.NULL).toString())
            7 -> socket.close(4000, "reconnect")
            9 -> { setStatus("セッションが無効です"); socket.close(4000, "invalid") }
            11 -> { /* heartbeat ack */ }
        }
    }

    fun disconnect() {
        sched.execute {
            pending = null
            reconnectTask?.cancel(false); reconnectTask = null
            ws?.close(1000, "bye"); ws = null; connected = false; ready = false; lastPayload = null
            heartbeatTask?.cancel(false); heartbeatTask = null
            setStatus("未接続")
        }
    }

    /** Validate a token and fetch the user profile. */
    fun fetchUser(token: String): Pair<String, String?> {
        val clean = token.trim().trim('"')
        val req = Request.Builder()
            .url("https://discord.com/api/v9/users/@me")
            .header("Authorization", clean)
            .header("User-Agent", Http.desktopUA)
            .header("Origin", "https://discord.com")
            .build()
        Http.client.newCall(req).execute().use { r ->
            val t = r.body()?.string() ?: ""
            if (!r.isSuccessful) throw RuntimeException("Discord: HTTP ${r.code()}")
            val u = JSONObject(t)
            val name = u.optString("global_name").takeIf { it.isNotEmpty() && it != "null" } ?: u.optString("username")
            val av = u.optString("avatar")
            return name to (if (av.isNotEmpty() && av != "null") "https://cdn.discordapp.com/avatars/${u.optString("id")}/$av.png?size=128" else null)
        }
    }

    fun logout() {
        disconnect()
        Prefs.discordToken = ""; Prefs.discordName = ""; Prefs.discordAvatar = ""
    }
}
