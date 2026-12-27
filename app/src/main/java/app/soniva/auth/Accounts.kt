package app.soniva.auth

import app.soniva.App
import app.soniva.Prefs
import app.soniva.discord.DiscordRpc
import app.soniva.net.SoundCloud
import app.soniva.net.TvAuth
import app.soniva.net.YTM
import app.soniva.net.YtmChannel
import java.io.BufferedOutputStream
import java.io.IOException
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder

import org.json.JSONArray
import org.json.JSONObject

enum class AccountService(val chip: String, val label: String) {
    YT("YT", "YouTube Music"),
    SC("SC", "SoundCloud"),
}

data class SavedAccount(
    val id: String,
    val name: String,
    val handle: String,
    val photo: String,
    val cookie: String,
    val oauthAccess: String,
    val oauthRefresh: String,
    val oauthExpiry: Long,
    val pageId: String = "",
    val email: String = "",
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("name", name)
        .put("handle", handle)
        .put("photo", photo)
        .put("cookie", cookie)
        .put("oauthAccess", oauthAccess)
        .put("oauthRefresh", oauthRefresh)
        .put("oauthExpiry", oauthExpiry)
        .put("pageId", pageId)
        .put("email", email)

    companion object {
        fun fromJson(o: JSONObject): SavedAccount = SavedAccount(
            id = o.optString("id"),
            name = o.optString("name"),
            handle = o.optString("handle"),
            photo = o.optString("photo"),
            cookie = o.optString("cookie"),
            oauthAccess = o.optString("oauthAccess"),
            oauthRefresh = o.optString("oauthRefresh"),
            oauthExpiry = o.optLong("oauthExpiry", 0L),
            pageId = o.optString("pageId"),
            email = o.optString("email"),
        )
    }
}

data class SavedScAccount(
    val id: String,
    val userId: Long,
    val name: String,
    val handle: String,
    val avatar: String,
    val token: String,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("userId", userId)
        .put("name", name)
        .put("handle", handle)
        .put("avatar", avatar)
        .put("token", token)

    companion object {
        fun fromJson(o: JSONObject): SavedScAccount = SavedScAccount(
            id = o.optString("id"),
            userId = o.optLong("userId", 0L),
            name = o.optString("name"),
            handle = o.optString("handle"),
            avatar = o.optString("avatar"),
            token = o.optString("token"),
        )
    }
}

data class UnifiedAccountEntry(
    val service: AccountService,
    val id: String,
    val name: String,
    val subtitle: String,
    val photo: String,
    val active: Boolean,
    val yt: SavedAccount? = null,
    val sc: SavedScAccount? = null,
)

object Accounts {
    /** Stable per-channel account ID (JVM unit-tested): Brand Accounts key on pageId so multi-channel Google logins never collide. */
    fun channelAccountId(pageId: String, handle: String, name: String, email: String = ""): String = when {
        pageId.isNotBlank() -> "page:${pageId.trim()}"
        handle.isNotBlank() -> handle.trim()
        email.isNotBlank() -> "email:${email.trim().lowercase()}"
        else -> name.trim().ifEmpty { "default" }
    }

    private fun activeId(): String = channelAccountId(Prefs.ytPageId, Prefs.ytHandle, Prefs.ytName, Prefs.ytEmail)

    private fun extractSapisid(cookie: String): String =
        cookie.split(";").map { it.trim() }.firstOrNull { it.startsWith("SAPISID=") }?.substringAfter("=")?.trim().orEmpty()

    /**
     * Pure-Kotlin sanitizer (JVM unit-tested): removes invalid/empty phantom accounts
     * (such as duplicated "YouTube チャンネル" / "default" entries) and deduplicates by stable ID.
     */
    fun sanitizeSavedAccounts(raw: List<SavedAccount>): List<SavedAccount> {
        val validCreds = raw.filter { it.cookie.contains("SAPISID") || it.oauthRefresh.isNotEmpty() }
        val nonPhantom = validCreds.filterNot { acc ->
            acc.pageId.isEmpty() && YTM.isPlaceholderChannelName(acc.name, acc.handle)
        }
        val base = if (nonPhantom.isNotEmpty()) nonPhantom else validCreds.filterNot { acc ->
            acc.pageId.isEmpty() && (acc.name.isBlank() || acc.name.replace(" ", "").equals("YouTubeチャンネル", true))
        }
        val hasReal = base.any { it.id != "default" && !YTM.isPlaceholderChannelName(it.name, it.handle) }
        val filtered = if (hasReal) base.filterNot { it.id == "default" && it.pageId.isEmpty() } else base

        val byId = LinkedHashMap<String, SavedAccount>()
        for (acc in filtered) {
            val normId = acc.id.ifBlank { channelAccountId(acc.pageId, acc.handle, acc.name, acc.email) }
            val normalized = if (normId == acc.id) acc else acc.copy(id = normId)
            val prev = byId[normId]
            if (prev == null) {
                byId[normId] = normalized
            } else {
                // Keep whichever copy has richer profile details (photo/handle/email)
                val prevScore = (if (prev.photo.isNotEmpty()) 2 else 0) + (if (prev.handle.isNotEmpty()) 1 else 0) + (if (prev.email.isNotEmpty()) 1 else 0)
                val curScore = (if (normalized.photo.isNotEmpty()) 2 else 0) + (if (normalized.handle.isNotEmpty()) 1 else 0) + (if (normalized.email.isNotEmpty()) 1 else 0)
                if (curScore > prevScore) byId[normId] = normalized
            }
        }
        return byId.values.toList()
    }

    /** Orders saved accounts so the currently active account is always first. */
    fun orderActiveFirst(accounts: List<SavedAccount>, activeId: String?): List<SavedAccount> {
        if (activeId.isNullOrEmpty() || accounts.size <= 1) return accounts
        val active = accounts.filter { it.id == activeId }
        if (active.isEmpty()) return accounts
        return active + accounts.filter { it.id != activeId }
    }

    /** Returns all saved Google/YouTube accounts (sanitized, active account guaranteed first). */
    fun savedAccounts(): List<SavedAccount> {
        val raw = ArrayList<SavedAccount>()
        try {
            val arr = JSONArray(Prefs.ytAccountsJson)
            for (i in 0 until arr.length()) raw.add(SavedAccount.fromJson(arr.getJSONObject(i)))
        } catch (_: Throwable) { }
        val cleaned = sanitizeSavedAccounts(raw).toMutableList()
        var dirty = cleaned.size != raw.size

        if (Prefs.loggedIn && !YTM.isPlaceholderChannelName(Prefs.ytName, Prefs.ytHandle)) {
            val curId = activeId()
            if (cleaned.none { it.id == curId }) {
                val cur = SavedAccount(
                    id = curId,
                    name = Prefs.ytName,
                    handle = Prefs.ytHandle,
                    photo = Prefs.ytPhoto,
                    cookie = Prefs.ytCookie,
                    oauthAccess = Prefs.ytOAuthAccess,
                    oauthRefresh = Prefs.ytOAuthRefresh,
                    oauthExpiry = Prefs.ytOAuthExpiry,
                    pageId = Prefs.ytPageId,
                    email = Prefs.ytEmail,
                )
                cleaned.add(0, cur)
                dirty = true
            }
            if (dirty) writeSaved(cleaned)
            return orderActiveFirst(cleaned, curId)
        }
        if (dirty) writeSaved(cleaned)
        return cleaned
    }

    private fun writeSaved(list: List<SavedAccount>) {
        val arr = JSONArray()
        list.forEach { arr.put(it.toJson()) }
        Prefs.ytAccountsJson = arr.toString()
    }

    /**
     * Keeps the active SavedAccount (and any sibling channels sharing the same Google session)
     * synchronized after background cookie rotation or OAuth access-token refresh.
     * Never writes a phantom entry before profile resolution completes.
     */
    fun syncActiveCredentials() {
        try {
            if (!Prefs.loggedIn || YTM.isPlaceholderChannelName(Prefs.ytName, Prefs.ytHandle)) return
            val curId = activeId()
            val curSap = extractSapisid(Prefs.ytCookie)
            val curRef = Prefs.ytOAuthRefresh
            val existing = savedAccounts()
            val updated = existing.map { acc ->
                when {
                    acc.id == curId -> acc.copy(
                        name = Prefs.ytName,
                        handle = Prefs.ytHandle,
                        photo = Prefs.ytPhoto.ifEmpty { acc.photo },
                        cookie = Prefs.ytCookie,
                        oauthAccess = Prefs.ytOAuthAccess,
                        oauthRefresh = Prefs.ytOAuthRefresh,
                        oauthExpiry = Prefs.ytOAuthExpiry,
                        pageId = Prefs.ytPageId,
                        email = Prefs.ytEmail.ifEmpty { acc.email },
                    )
                    curSap.isNotEmpty() && extractSapisid(acc.cookie) == curSap -> acc.copy(cookie = Prefs.ytCookie)
                    curRef.isNotEmpty() && acc.oauthRefresh == curRef -> acc.copy(
                        oauthAccess = Prefs.ytOAuthAccess,
                        oauthExpiry = Prefs.ytOAuthExpiry,
                    )
                    else -> acc
                }
            }.toMutableList()
            if (updated.none { it.id == curId }) {
                updated.add(
                    0,
                    SavedAccount(
                        id = curId,
                        name = Prefs.ytName,
                        handle = Prefs.ytHandle,
                        photo = Prefs.ytPhoto,
                        cookie = Prefs.ytCookie,
                        oauthAccess = Prefs.ytOAuthAccess,
                        oauthRefresh = Prefs.ytOAuthRefresh,
                        oauthExpiry = Prefs.ytOAuthExpiry,
                        pageId = Prefs.ytPageId,
                        email = Prefs.ytEmail,
                    ),
                )
            }
            writeSaved(sanitizeSavedAccounts(updated))
        } catch (_: Throwable) { }
    }

    private fun saveCurrentToList() {
        if (!Prefs.loggedIn || YTM.isPlaceholderChannelName(Prefs.ytName, Prefs.ytHandle)) return
        val curId = activeId()
        val cur = SavedAccount(
            id = curId,
            name = Prefs.ytName,
            handle = Prefs.ytHandle,
            photo = Prefs.ytPhoto,
            cookie = Prefs.ytCookie,
            oauthAccess = Prefs.ytOAuthAccess,
            oauthRefresh = Prefs.ytOAuthRefresh,
            oauthExpiry = Prefs.ytOAuthExpiry,
            pageId = Prefs.ytPageId,
            email = Prefs.ytEmail,
        )
        val list = savedAccounts().filter { it.id != curId }.toMutableList()
        list.add(0, cur)
        writeSaved(sanitizeSavedAccounts(list))
    }

    fun isActive(acc: SavedAccount): Boolean =
        Prefs.loggedIn && activeId() == acc.id && acc.pageId == Prefs.ytPageId &&
            ((acc.cookie.isNotEmpty() && acc.cookie == Prefs.ytCookie) || (acc.oauthRefresh.isNotEmpty() && acc.oauthRefresh == Prefs.ytOAuthRefresh))

    /** Switches active YouTube Music session to another saved Google account or Brand Channel cleanly. */
    fun switchTo(acc: SavedAccount) {
        saveCurrentToList()
        Prefs.ytCookie = acc.cookie
        Prefs.ytOAuthAccess = acc.oauthAccess
        Prefs.ytOAuthRefresh = acc.oauthRefresh
        Prefs.ytOAuthExpiry = acc.oauthExpiry
        Prefs.ytName = acc.name
        Prefs.ytHandle = acc.handle
        Prefs.ytPhoto = acc.photo
        Prefs.ytPageId = acc.pageId
        Prefs.ytEmail = acc.email
        Prefs.visitorData = ""
        saveCurrentToList()
    }

    fun removeSaved(id: String) {
        val wasActive = Prefs.loggedIn && activeId() == id
        val rest = savedAccounts().filter { it.id != id }
        writeSaved(rest)
        if (wasActive) {
            if (rest.isNotEmpty()) switchTo(rest.first())
            else clearActiveOnly()
        }
    }

    /** Probes all YouTube channels for a Cookie WITHOUT mutating [Prefs] (eliminates phantom account races). */
    fun probeCookieChannels(cookie: String, done: (Result<List<YtmChannel>>) -> Unit) {
        val c = cookie.trim().removePrefix("Cookie:").removePrefix("cookie:").trim()
        if (!c.contains("SAPISID")) {
            done(Result.failure(RuntimeException("Cookie に SAPISID が含まれていません")))
            return
        }
        App.bg({ YTM.fetchChannels(cookie = c, oauthBearer = null) }) { r ->
            r.onSuccess { list ->
                if (list.isEmpty()) done(Result.failure(RuntimeException("アカウント情報を取得できませんでした")))
                else done(Result.success(list))
            }
            r.onFailure { done(Result.failure(it)) }
        }
    }

    /** Probes all YouTube channels for a TV OAuth token WITHOUT mutating [Prefs]. */
    fun probeOAuthChannels(access: String, refresh: String, expiresInSec: Int, done: (Result<List<YtmChannel>>) -> Unit) {
        App.bg({ YTM.fetchChannels(cookie = "", oauthBearer = access) }) { r ->
            val list = r.getOrNull().orEmpty()
            if (list.isNotEmpty()) {
                done(Result.success(list))
            } else {
                // Keep OAuth sign-in functional even if accounts_list/account_menu is unavailable, without creating proliferating empty rows
                done(Result.success(listOf(YtmChannel(name = "Google アカウント", handle = "YouTube TV 連携", photo = "", pageId = "", selected = true))))
            }
        }
    }

    /** Probes all YouTube channels available under the currently active Google session so users can split/add sibling channels. */
    fun probeActiveChannels(done: (Result<List<YtmChannel>>) -> Unit) {
        if (!Prefs.loggedIn) {
            done(Result.failure(RuntimeException("YouTube Music にログインしていません")))
            return
        }
        val cookie = Prefs.ytCookie
        val useCookie = cookie.contains("SAPISID")
        App.bg({
            val bearer = if (!useCookie) TvAuth.ensureAccessToken() ?: TvAuth.ensureAccessToken(forceRefresh = true) else null
            YTM.fetchChannels(cookie = if (useCookie) cookie else "", oauthBearer = bearer)
        }) { r ->
            r.onSuccess { list ->
                if (list.isEmpty()) done(Result.failure(RuntimeException("チャンネル一覧を取得できませんでした")))
                else done(Result.success(list))
            }
            r.onFailure { done(Result.failure(it)) }
        }
    }

    private fun toSavedAccount(
        ch: YtmChannel,
        cookie: String,
        oauthAccess: String,
        oauthRefresh: String,
        oauthExpiry: Long,
    ): SavedAccount = SavedAccount(
        id = channelAccountId(ch.pageId, ch.handle, ch.name, ch.email),
        name = ch.name,
        handle = ch.handle,
        photo = ch.photo,
        cookie = cookie,
        oauthAccess = oauthAccess,
        oauthRefresh = oauthRefresh,
        oauthExpiry = oauthExpiry,
        pageId = ch.pageId,
        email = ch.email,
    )

    private fun commitChannels(
        channels: List<YtmChannel>,
        activeChannel: YtmChannel,
        cookie: String,
        oauthAccess: String,
        oauthRefresh: String,
        oauthExpiry: Long,
    ): String {
        saveCurrentToList()
        val toAdd = (listOf(activeChannel) + channels.filter { it.pageId != activeChannel.pageId || it.name != activeChannel.name })
            .map { toSavedAccount(it, cookie, oauthAccess, oauthRefresh, oauthExpiry) }
        val newIds = toAdd.map { it.id }.toSet()
        val kept = savedAccounts().filter { it.id !in newIds }
        val activeAcc = toAdd.first()
        Prefs.ytCookie = activeAcc.cookie
        Prefs.ytOAuthAccess = activeAcc.oauthAccess
        Prefs.ytOAuthRefresh = activeAcc.oauthRefresh
        Prefs.ytOAuthExpiry = activeAcc.oauthExpiry
        Prefs.ytName = activeAcc.name
        Prefs.ytHandle = activeAcc.handle
        Prefs.ytPhoto = activeAcc.photo
        Prefs.ytPageId = activeAcc.pageId
        Prefs.ytEmail = activeAcc.email
        Prefs.visitorData = ""
        writeSaved(sanitizeSavedAccounts(toAdd + kept))
        return activeAcc.name
    }

    fun commitCookieChannels(cookie: String, channels: List<YtmChannel>, activeChannel: YtmChannel): String {
        val c = cookie.trim().removePrefix("Cookie:").removePrefix("cookie:").trim()
        return commitChannels(channels, activeChannel, cookie = c, oauthAccess = "", oauthRefresh = "", oauthExpiry = 0L)
    }

    fun commitOAuthChannels(access: String, refresh: String, expiresInSec: Int, channels: List<YtmChannel>, activeChannel: YtmChannel): String {
        val exp = System.currentTimeMillis() + expiresInSec * 1000L
        return commitChannels(channels, activeChannel, cookie = "", oauthAccess = access, oauthRefresh = refresh, oauthExpiry = exp)
    }

    fun commitChannelsForActive(channels: List<YtmChannel>, activeChannel: YtmChannel): String =
        commitChannels(
            channels = channels,
            activeChannel = activeChannel,
            cookie = Prefs.ytCookie,
            oauthAccess = Prefs.ytOAuthAccess,
            oauthRefresh = Prefs.ytOAuthRefresh,
            oauthExpiry = Prefs.ytOAuthExpiry,
        )

    /** Save YouTube Music cookies and load the account profile (atomic, zero phantom accounts). */
    fun applyCookie(cookie: String, done: (Result<String>) -> Unit) {
        probeCookieChannels(cookie) { r ->
            r.onSuccess { list ->
                val active = list.firstOrNull { it.selected } ?: list.first()
                done(Result.success(commitCookieChannels(cookie, listOf(active), active)))
            }
            r.onFailure { done(Result.failure(it)) }
        }
    }

    fun applyOAuth(access: String, refresh: String, expiresInSec: Int, done: (Result<String>) -> Unit) {
        probeOAuthChannels(access, refresh, expiresInSec) { r ->
            r.onSuccess { list ->
                val active = list.firstOrNull { it.selected } ?: list.first()
                done(Result.success(commitOAuthChannels(access, refresh, expiresInSec, listOf(active), active)))
            }
            r.onFailure { done(Result.failure(it)) }
        }
    }

    private fun clearActiveOnly() {
        Prefs.ytCookie = ""; Prefs.ytOAuthAccess = ""; Prefs.ytOAuthRefresh = ""; Prefs.ytOAuthExpiry = 0L
        Prefs.ytName = ""; Prefs.ytHandle = ""; Prefs.ytPhoto = ""; Prefs.ytPageId = ""; Prefs.ytEmail = ""; Prefs.visitorData = ""
        try {
            val cm = android.webkit.CookieManager.getInstance()
            if (App.sdk >= 21) cm.removeAllCookies(null) else @Suppress("DEPRECATION") cm.removeAllCookie()
        } catch (_: Throwable) { }
    }

    fun signOutGoogle() {
        val id = activeId()
        val rest = savedAccounts().filter { it.id != id }
        writeSaved(rest)
        if (rest.isNotEmpty()) switchTo(rest.first())
        else clearActiveOnly()
    }

    fun applyDiscordToken(token: String, done: (Result<String>) -> Unit) {
        val t = token.trim().trim('"')
        if (t.length < 20) { done(Result.failure(RuntimeException("トークンが短すぎます"))); return }
        App.bg({ DiscordRpc.fetchUser(t) }) { r ->
            r.onSuccess { (name, avatar) ->
                Prefs.discordToken = t; Prefs.discordName = name; Prefs.discordAvatar = avatar ?: ""
                DiscordRpc.onPlayback()
                done(Result.success(name))
            }
            r.onFailure { done(Result.failure(it)) }
        }
    }

    private fun activeScId(): String =
        if (Prefs.scUserId > 0L) Prefs.scUserId.toString() else Prefs.scName.ifEmpty { "sc_default" }

    /** Pure helper (JVM unit-tested): groups YT accounts first, then SC accounts, active-first within each service. */
    fun groupUnifiedEntries(
        ytAccounts: List<SavedAccount>,
        activeYtId: String?,
        scAccounts: List<SavedScAccount>,
        activeScId: String?,
    ): List<UnifiedAccountEntry> {
        val out = ArrayList<UnifiedAccountEntry>(ytAccounts.size + scAccounts.size)
        val orderedYt = orderActiveFirst(ytAccounts, activeYtId)
        for (a in orderedYt) {
            val sub = when {
                a.handle.isNotEmpty() -> a.handle
                a.pageId.isNotEmpty() && a.email.isNotEmpty() -> "チャンネル • ${a.email}"
                a.email.isNotEmpty() -> a.email
                a.pageId.isNotEmpty() -> "ブランドチャンネル"
                a.oauthRefresh.isNotEmpty() -> "YouTube TV 連携"
                else -> "YouTube Music"
            }
            out.add(UnifiedAccountEntry(AccountService.YT, a.id, a.name, sub, a.photo, active = activeYtId != null && a.id == activeYtId, yt = a))
        }
        val activeSc = if (activeScId != null) scAccounts.filter { it.id == activeScId } else emptyList()
        val orderedSc = if (activeSc.isNotEmpty()) activeSc + scAccounts.filter { it.id != activeScId } else scAccounts
        for (a in orderedSc) {
            val sub = a.handle.ifEmpty { "SoundCloud" }
            out.add(UnifiedAccountEntry(AccountService.SC, a.id, a.name, sub, a.avatar, active = activeScId != null && a.id == activeScId, sc = a))
        }
        return out
    }

    /** Returns all registered accounts grouped by service (YT first, then SC) with active accounts first in each group. */
    fun unifiedAccounts(): List<UnifiedAccountEntry> {
        val yts = savedAccounts()
        val scs = savedScAccounts()
        val actYt = yts.firstOrNull { isActive(it) }?.id
        val actSc = scs.firstOrNull { isActiveSc(it) }?.id
        return groupUnifiedEntries(yts, actYt, scs, actSc)
    }

    /** Returns all saved SoundCloud accounts with the active account guaranteed first. */
    fun savedScAccounts(): List<SavedScAccount> {
        val list = ArrayList<SavedScAccount>()
        try {
            val arr = JSONArray(Prefs.scAccountsJson)
            for (i in 0 until arr.length()) {
                val acc = SavedScAccount.fromJson(arr.getJSONObject(i))
                if (acc.token.isNotEmpty()) list.add(acc)
            }
        } catch (_: Throwable) { }
        if (Prefs.scLoggedIn) {
            val curId = activeScId()
            if (list.none { it.id == curId }) {
                val cur = SavedScAccount(curId, Prefs.scUserId, Prefs.scName.ifEmpty { "SoundCloud" }, "", Prefs.scAvatar, Prefs.scToken)
                list.add(0, cur)
                writeSavedSc(list)
            }
            val act = list.filter { it.id == curId }
            return if (act.isNotEmpty()) act + list.filter { it.id != curId } else list
        }
        return list
    }

    private fun writeSavedSc(list: List<SavedScAccount>) {
        val arr = JSONArray()
        list.forEach { arr.put(it.toJson()) }
        Prefs.scAccountsJson = arr.toString()
    }

    private fun saveCurrentScToList(handle: String = "") {
        if (!Prefs.scLoggedIn) return
        val curId = activeScId()
        val prevHandle = savedScAccounts().firstOrNull { it.id == curId }?.handle.orEmpty()
        val cur = SavedScAccount(curId, Prefs.scUserId, Prefs.scName.ifEmpty { "SoundCloud" }, handle.ifEmpty { prevHandle }, Prefs.scAvatar, Prefs.scToken)
        val list = savedScAccounts().filter { it.id != curId }.toMutableList()
        list.add(0, cur)
        writeSavedSc(list)
    }

    fun isActiveSc(acc: SavedScAccount): Boolean =
        Prefs.scLoggedIn && activeScId() == acc.id && acc.token == Prefs.scToken

    fun switchToSc(acc: SavedScAccount) {
        saveCurrentScToList()
        Prefs.scToken = acc.token
        Prefs.scUserId = acc.userId
        Prefs.scName = acc.name
        Prefs.scAvatar = acc.avatar
        SoundCloud.clearAuthState()
        saveCurrentScToList(acc.handle)
    }

    fun removeSavedSc(id: String) {
        val wasActive = Prefs.scLoggedIn && activeScId() == id
        val rest = savedScAccounts().filter { it.id != id }
        writeSavedSc(rest)
        if (wasActive) {
            if (rest.isNotEmpty()) switchToSc(rest.first())
            else clearActiveScOnly()
        }
    }

    private fun clearActiveScOnly() {
        Prefs.scToken = ""; Prefs.scUserId = 0L; Prefs.scName = ""; Prefs.scAvatar = ""
        SoundCloud.clearAuthState()
    }

    fun applySoundCloudToken(token: String, done: (Result<String>) -> Unit) {
        val t = token.trim().trim('"').removePrefix("OAuth ").removePrefix("oauth_token=").trim()
        if (t.length < 16) { done(Result.failure(RuntimeException("SoundCloud トークンが短すぎます"))); return }
        saveCurrentScToList()
        App.bg({ SoundCloud.me(t) }) { r ->
            r.onSuccess { (uid, acc) ->
                Prefs.scToken = t; Prefs.scUserId = uid; Prefs.scName = acc.name; Prefs.scAvatar = acc.photo ?: ""
                SoundCloud.clearAuthState()
                saveCurrentScToList(acc.handle)
                done(Result.success(acc.name))
            }
            r.onFailure { done(Result.failure(it)) }
        }
    }

    fun signOutSoundCloud() {
        val id = activeScId()
        val rest = savedScAccounts().filter { it.id != id }
        writeSavedSc(rest)
        if (rest.isNotEmpty()) switchToSc(rest.first())
        else clearActiveScOnly()
    }
}

/**
 * "Set up from your PC": a tiny LAN web page where the user can paste the YouTube Music cookie and/or
 * Discord token from a desktop browser. Essential on Android 4.x where WebView can't render modern sign-in pages.
 */
class PairServer(private val onData: (cookie: String?, discord: String?) -> Unit) {
    private var server: ServerSocket? = null
    var port = 8642
        private set

    fun start(): String? {
        for (p in listOf(8642, 8643, 8644, 0)) {
            try { server = ServerSocket(p); port = server!!.localPort; break } catch (_: IOException) { }
        }
        val s = server ?: return null
        Thread({
            while (!s.isClosed) {
                val c = try { s.accept() } catch (e: IOException) { break }
                Thread { handle(c) }.start()
            }
        }, "pair-server").apply { isDaemon = true }.start()
        return ip()?.let { "http://$it:$port/" }
    }

    fun stop() { try { server?.close() } catch (_: IOException) { } }

    private fun ip(): String? = try {
        NetworkInterface.getNetworkInterfaces().toList().flatMap { it.inetAddresses.toList() }
            .firstOrNull { !it.isLoopbackAddress && it is Inet4Address }?.hostAddress
    } catch (_: Throwable) { null }

    private fun handle(sock: Socket) {
        try {
            val input = sock.getInputStream()
            val head = StringBuilder()
            var last4 = 0
            while (true) {
                val b = input.read(); if (b < 0) break
                head.append(b.toChar()); last4 = (last4 shl 8) or b
                if (last4 == 0x0D0A0D0A || head.length > 32768) break
            }
            val lines = head.toString().split("\r\n")
            val req = lines.firstOrNull()?.split(" ") ?: return
            val len = lines.firstOrNull { it.lowercase().startsWith("content-length:") }?.substringAfter(":")?.trim()?.toIntOrNull() ?: 0
            val out = BufferedOutputStream(sock.getOutputStream())
            if (req.getOrNull(0) == "POST" && len in 1..2_000_000) {
                val body = ByteArray(len); var read = 0
                while (read < len) { val n = input.read(body, read, len - read); if (n < 0) break; read += n }
                val form = String(body, 0, read, Charsets.UTF_8).split("&").associate {
                    URLDecoder.decode(it.substringBefore("="), "UTF-8") to URLDecoder.decode(it.substringAfter("=", ""), "UTF-8")
                }
                App.main.post { onData(form["cookie"]?.trim()?.ifEmpty { null }, form["discord"]?.trim()?.ifEmpty { null }) }
                respond(out, "<h2>✅ 送信しました</h2><p>端末の画面を確認してください。このページは閉じて構いません。</p>")
            } else respond(out, FORM)
        } catch (_: Throwable) { } finally { try { sock.close() } catch (_: IOException) { } }
    }

    private fun respond(out: BufferedOutputStream, html: String) {
        val page = "<!doctype html><html lang=ja><head><meta charset=utf-8><meta name=viewport content='width=device-width,initial-scale=1'><title>Soniva セットアップ</title>" +
            "<style>body{font-family:system-ui,sans-serif;background:#141218;color:#e6e0e9;max-width:720px;margin:40px auto;padding:0 20px}" +
            "textarea{width:100%;height:120px;background:#211f26;color:#e6e0e9;border:1px solid #49454f;border-radius:16px;padding:12px;font-family:monospace}" +
            "button{background:#d0bcff;color:#381e72;border:0;border-radius:100px;padding:14px 28px;font-size:16px;font-weight:600;margin-top:16px}" +
            "code{background:#2b2930;padding:2px 6px;border-radius:6px}.card{background:#1d1b20;border-radius:28px;padding:20px 24px;margin:16px 0}</style></head><body>$html</body></html>"
        val bytes = page.toByteArray(Charsets.UTF_8)
        out.write("HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray())
        out.write(bytes); out.flush()
    }

    companion object {
        private const val FORM = "<h1>Soniva を PC から設定</h1>" +
            "<form method=post>" +
            "<div class=card><h3>YouTube Music（Google アカウント）</h3><ol>" +
            "<li>PC のブラウザで <code>music.youtube.com</code> にログインします</li>" +
            "<li>F12 → [ネットワーク] タブを開き、ページを再読み込みします</li>" +
            "<li><code>browse</code> などのリクエストを選び、リクエストヘッダーの <code>cookie:</code> の値をすべてコピーします</li></ol>" +
            "<textarea name=cookie placeholder='SAPISID=...; __Secure-3PSID=...; ...'></textarea></div>" +
            "<div class=card><h3>Discord（リッチプレゼンス）</h3><ol>" +
            "<li>PC のブラウザで <code>discord.com/app</code> にログインします</li>" +
            "<li>F12 → [ネットワーク] で <code>api/v9</code> へのリクエストを選び、<code>authorization</code> ヘッダーの値をコピーします</li></ol>" +
            "<p style='color:#f2b8b5'>⚠ トークンはパスワードと同等です。他人に共有しないでください。</p>" +
            "<textarea name=discord placeholder='トークン（任意）'></textarea></div>" +
            "<button type=submit>端末に送信</button></form>"
    }
}
