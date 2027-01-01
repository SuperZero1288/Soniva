package app.soniva.desktop

import app.soniva.AppTheme
import app.soniva.PlayerTheme
import app.soniva.Prefs
import app.soniva.ServicePolicy
import app.soniva.SonivaRuntime
import app.soniva.SpectrumParams
import app.soniva.auth.Accounts
import app.soniva.model.Album
import app.soniva.model.Artist
import app.soniva.model.BrowsePage
import app.soniva.model.CamelotKey
import app.soniva.model.Category
import app.soniva.model.HomePage
import app.soniva.model.Item
import app.soniva.model.MixTransition
import app.soniva.model.Playlist
import app.soniva.model.Setlist
import app.soniva.model.SetlistStore
import app.soniva.model.Shelf
import app.soniva.model.Song
import app.soniva.model.TrackSource
import app.soniva.net.BpmProvider
import app.soniva.net.BpmSource
import app.soniva.net.GitHubUpdater
import app.soniva.net.Http
import app.soniva.net.LocalLyricsStore
import app.soniva.net.LyricsProvider
import app.soniva.net.SoundCloud
import app.soniva.net.YTM
import app.soniva.player.CustomEqStore
import app.soniva.player.EqPresets
import app.soniva.player.History
import app.soniva.player.LocalTrackMeta
import app.soniva.player.PState
import app.soniva.player.Player
import app.soniva.player.PlayerListener
import app.soniva.player.Repeat
import app.soniva.player.SpectrumMath
import app.soniva.player.SpectrumTap
import app.soniva.ui.ColorMath
import app.soniva.ui.ImageUrls
import app.soniva.ui.Scheme
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URLDecoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import javax.imageio.ImageIO
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Headless loopback HTTP + SSE IPC bridge for the native Rust `iced` (`wgpu`) frontend:
 *  - Strictly binds to `127.0.0.1` with a per-session cryptographic token (`X-Soniva-Token`).
 *  - Zero AWT / Swing / Skiko / Compose dependency -> launches cleanly with `-Djava.awt.headless=true`
 *    on Arch Linux + Hyprland + NVIDIA, Windows 11, and macOS!
 *  - Pushes real-time 60 Hz playback progress, live PCM BPM tracking, and 48-band FFT audio spectrum
 *    frames over SSE (`/api/stream`), plus exposes 100% of `:core` (YTM, SoundCloud, Local, DSP/DSEE/EQ,
 *    Lyrics, BPM, Discord RPC, Accounts, Setlists, and GitHub Updater).
 */
class DesktopEngineServer(
    requestedPort: Int = 0,
    val token: String = generateToken(),
    private val version: String = ENGINE_VERSION,
) {
    companion object {
        const val ENGINE_VERSION = "00.02.000-beta.2"
        const val DESKTOP_REPOSITORY = "SuperZero1288/Soniva-Desktop"
        const val DESKTOP_RELEASES_API = "https://api.github.com/repos/$DESKTOP_REPOSITORY/releases?per_page=15"
        const val DESKTOP_TRUSTED_DOWNLOAD_PREFIX = "https://github.com/$DESKTOP_REPOSITORY/releases/download/"
        const val KEY_MASTER_VOLUME = "desktop_master_volume"
        const val KEY_UI_SCALE = "desktop_ui_scale"
        private const val KEY_AUTO_UPDATE_CHECK = "auto_update_check"
        private const val KEY_TAB_LABELS = "desktop_show_tab_labels"
        private const val KEY_ALWAYS_COMPACT_DOCK = "desktop_always_compact_dock"
        private const val KEY_WM_MANAGED = "desktop_wm_managed"
        private const val KEY_UI_SCALE_IDX = "desktop_ui_scale_idx"
        private const val KEY_EV_FG_INVERT_DOTS = "desktop_ev_foreground_invert_dots"
        private const val KEY_CONFIRM_CLOSE_PLAYING = "desktop_confirm_close_playing"
        private const val KEY_MOTION_BLUR = "desktop_motion_blur"

        fun isTrustedDesktopDownloadUrl(url: String): Boolean =
            url.startsWith(DESKTOP_TRUSTED_DOWNLOAD_PREFIX) && !url.contains("..")

        fun pickDesktopReleaseAsset(
            assets: List<GitHubUpdater.AssetInfo>,
            osName: String = System.getProperty("os.name", ""),
            osArch: String = System.getProperty("os.arch", ""),
        ): GitHubUpdater.AssetInfo? {
            val os = osName.lowercase()
            val arch = osArch.lowercase()
            val isArm = "aarch64" in arch || "arm64" in arch
            val exts = when {
                "win" in os -> listOf("-setup.exe", ".exe", ".zip")
                "mac" in os -> listOf(".dmg", ".pkg", ".zip")
                else -> listOf(".appimage", ".tar.gz", ".deb")
            }
            val trusted = assets.filter { isTrustedDesktopDownloadUrl(it.downloadUrl) }
            for (ext in exts) {
                val matching = trusted.filter { it.name.lowercase().endsWith(ext) }
                if (matching.isEmpty()) continue
                if ("mac" in os) {
                    matching.firstOrNull { "universal" in it.name.lowercase() }?.let { return it }
                    val archHint = if (isArm) "arm64" else "x64"
                    matching.firstOrNull { archHint in it.name.lowercase() }?.let { return it }
                }
                return matching.first()
            }
            return null
        }

        fun evaluateDesktopReleases(
            installedVersion: String,
            releases: List<GitHubUpdater.ReleaseInfo>,
            osName: String = System.getProperty("os.name", ""),
        ): GitHubUpdater.UpdateResult {
            val normVer = installedVersion.trim().let { if (it.startsWith("FORM ")) it else "FORM $it" }
            val result = GitHubUpdater.evaluateReleases(
                installedVersion = normVer,
                releases = releases,
                assetPicker = { assets -> pickDesktopReleaseAsset(assets, osName) },
            )
            return if (result is GitHubUpdater.UpdateResult.Available) {
                val safeTag = java.net.URLEncoder.encode(result.tag, "UTF-8").replace("+", "%20")
                result.copy(htmlUrl = "https://github.com/$DESKTOP_REPOSITORY/releases/tag/$safeTag")
            } else {
                result
            }
        }

        fun checkDesktopUpdate(
            installedVersion: String,
            osName: String = System.getProperty("os.name", ""),
        ): GitHubUpdater.UpdateResult = try {
            val req = Request.Builder()
                .url(DESKTOP_RELEASES_API)
                .header("Accept", "application/vnd.github+json")
                .header("X-GitHub-Api-Version", "2022-11-28")
                .header("User-Agent", "Soniva-Desktop/$installedVersion")
                .build()
            Http.client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    GitHubUpdater.mapHttpFailure(
                        resp.code(),
                        resp.header("X-RateLimit-Remaining"),
                        resp.header("Retry-After"),
                    )
                } else {
                    val raw = resp.body()?.byteStream()?.use { ins ->
                        val cap = 512 * 1024
                        val buf = ByteArray(8192)
                        val out = java.io.ByteArrayOutputStream()
                        var total = 0
                        while (true) {
                            val n = ins.read(buf)
                            if (n <= 0) break
                            total += n
                            if (total > cap) break
                            out.write(buf, 0, n)
                        }
                        out.toString("UTF-8")
                    }.orEmpty()
                    evaluateDesktopReleases(installedVersion, GitHubUpdater.parseReleasesJson(raw), osName)
                }
            }
        } catch (t: Throwable) {
            GitHubUpdater.UpdateResult.Failed(t.message ?: "ネットワークエラー")
        }

        fun resolveDesktopUiScale(): Float {
            val s = Prefs.prefStore
            if (s.contains(KEY_UI_SCALE)) {
                return s.getFloat(KEY_UI_SCALE, 1.15f).coerceIn(0.85f, 1.40f)
            }
            return when (s.getInt(KEY_UI_SCALE_IDX, 1)) {
                0 -> 1.04f
                2 -> 1.26f
                else -> 1.15f
            }
        }

        private val IGNORED_LIBRARY_BROWSE_IDS = setOf(
            "FEhistory",
            "FEmy_youtube",
            "FElibrary",
            "VLLM",
            "VLLL",
            "VLYS",
        )

        /**
         * Pure-Kotlin sanitizer for YTM/TVHTML5 `FElibrary` playlist results (unit-tested):
         * drops non-playlist watch-history `Song` tiles, TV nav stubs (`FEhistory`, `FEmy_youtube`, `VLYS`),
         * and duplicates while preserving real user playlists in order.
         */
        fun extractLibraryPlaylists(rawItems: List<Item>): List<Playlist> {
            val seen = LinkedHashSet<String>()
            val out = ArrayList<Playlist>()
            for (item in rawItems) {
                if (item !is Playlist) continue
                val id = item.browseId.trim()
                val title = item.title.trim()
                if (id.isEmpty() || title.isEmpty()) continue
                if (id in IGNORED_LIBRARY_BROWSE_IDS || id.startsWith("FE")) continue
                if (seen.add(id)) out.add(item)
            }
            return out
        }

        /**
         * Derives unique clickable YTM Albums (`MPRE...`) and Artists (`UC...`) from the user's liked songs
         * & playback history when TV OAuth cannot hit WEB_REMIX-only `FEmusic_liked_albums` endpoints (unit-tested).
         */
        fun deriveLibraryAlbumsAndArtists(songs: List<Song>): Pair<List<Album>, List<Artist>> {
            val albums = LinkedHashMap<String, Album>()
            val artists = LinkedHashMap<String, Artist>()
            for (s in songs) {
                if (s.videoId.startsWith("local:") || s.videoId.startsWith("sc:")) continue
                val al = s.album
                val alId = al?.id?.trim().orEmpty()
                if (al != null && alId.startsWith("MPRE") && al.name.isNotBlank() && !albums.containsKey(alId)) {
                    albums[alId] = Album(
                        browseId = alId,
                        title = al.name.trim(),
                        subtitle = s.artistText,
                        thumb = s.thumb,
                    )
                }
                for (ar in s.artists) {
                    val arId = ar.id?.trim().orEmpty()
                    if (arId.startsWith("UC") && ar.name.isNotBlank() && !artists.containsKey(arId)) {
                        artists[arId] = Artist(
                            browseId = arId,
                            title = ar.name.trim(),
                            subtitle = "アーティスト",
                            thumb = s.thumb,
                        )
                    }
                }
            }
            return albums.values.take(24) to artists.values.take(24)
        }

        fun generateToken(): String {
            val bytes = ByteArray(16)
            SecureRandom().nextBytes(bytes)
            return bytes.joinToString("") { "%02x".format(it) }
        }
    }

    private val server: HttpServer = HttpServer.create(InetSocketAddress(InetAddress.getByName("127.0.0.1"), requestedPort), 32)
    // Bounded worker pools prevent 100+ OS thread bursts on Home thumbnails & isolate SSE from SonivaRuntime.io!
    private val httpPool = Executors.newFixedThreadPool(12) { r -> Thread(r, "soniva-ipc-http").apply { isDaemon = true } }
    private val sseExec = Executors.newFixedThreadPool(2) { r -> Thread(r, "soniva-ipc-sse").apply { isDaemon = true } }
    private val tickExec = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "soniva-ipc-tick").apply { isDaemon = true } }
    private val sseClients = CopyOnWriteArrayList<SseClient>()
    private val statePushQueued = java.util.concurrent.atomic.AtomicBoolean(false)
    private val artPruneQueued = java.util.concurrent.atomic.AtomicBoolean(false)
    private var tickFuture: ScheduledFuture<*>? = null
    @Volatile private var spectrumTapHeld: Boolean = false
    private val tickSb = StringBuilder(512)

    @Volatile private var adaptiveSeed: Int? = null
    @Volatile private var monochromeAdaptive: Boolean = false
    @Volatile private var liveAudioBpm: Float? = null
    @Volatile private var lastTrackedVideoId: String? = null
    @Volatile private var lastTickPosMs: Long = 0L
    @Volatile private var lastLiveBpmPollMs: Long = 0L
    @Volatile private var systemDarkCached: Boolean = true
    @Volatile private var systemDarkProbed: Boolean = false

    @Volatile private var authYtmStarting: Boolean = false
    @Volatile private var authYtmCode: String? = null
    @Volatile private var authYtmUrl: String? = null
    @Volatile private var authYtmError: String? = null
    @Volatile private var authYtmHandle: DesktopLogin.CancelHandle? = null
    @Volatile private var authYtmErrClear: ScheduledFuture<*>? = null
    @Volatile private var authScPending: Boolean = false
    @Volatile private var authScStatus: String? = null
    @Volatile private var authScError: String? = null
    @Volatile private var authScHandle: DesktopLogin.CancelHandle? = null
    @Volatile private var authScErrClear: ScheduledFuture<*>? = null
    @Volatile private var lastUpdateJson: JSONObject? = null
    @Volatile private var shutdownHookCallback: (() -> Unit)? = null

    /** Dedicated OkHttp Dispatcher for /api/art so 60+ thumbnail bursts never starve LyricsProvider / Subekashi! */
    private val artHttpClient by lazy {
        Http.client.newBuilder()
            .dispatcher(okhttp3.Dispatcher().apply {
                maxRequests = 24
                maxRequestsPerHost = 6
            })
            .build()
    }

    private fun setYtmAuthError(msg: String?) {
        authYtmErrClear?.cancel(false)
        authYtmErrClear = null
        authYtmError = msg
        if (!msg.isNullOrBlank()) {
            authYtmErrClear = tickExec.schedule({
                if (authYtmError == msg) {
                    authYtmError = null
                    broadcastStateAsync()
                }
            }, 10L, TimeUnit.SECONDS)
        }
    }

    private fun setScAuthError(msg: String?) {
        authScErrClear?.cancel(false)
        authScErrClear = null
        authScError = msg
        if (!msg.isNullOrBlank()) {
            authScErrClear = tickExec.schedule({
                if (authScError == msg) {
                    authScError = null
                    broadcastStateAsync()
                }
            }, 10L, TimeUnit.SECONDS)
        }
    }

    private val pcmBuf = FloatArray(SpectrumMath.FFT_SIZE)
    private val reBuf = FloatArray(SpectrumMath.FFT_SIZE)
    private val imBuf = FloatArray(SpectrumMath.FFT_SIZE)
    private val logBands = FloatArray(SpectrumMath.MAX_BANDS)
    private val arrangedBands = FloatArray(SpectrumMath.MAX_BANDS)
    private val agcRef = floatArrayOf(0.08f)

    private val artDiskDir: File get() = File(SonivaRuntime.cacheDir, "img").apply { mkdirs() }
    private val seedCache = java.util.concurrent.ConcurrentHashMap<String, Int>()
    private fun putSeedCached(url: String, seed: Int) {
        if (seedCache.size >= 128) seedCache.clear()
        seedCache[url] = seed
    }

    init {
        try { ImageIO.setUseCache(false) } catch (_: Throwable) { }
    }

    private fun syncSpectrumTap(wantActive: Boolean) {
        if (wantActive == spectrumTapHeld) return
        spectrumTapHeld = wantActive
        if (wantActive) SpectrumTap.activeReaders++
        else SpectrumTap.activeReaders = (SpectrumTap.activeReaders - 1).coerceAtLeast(0)
    }

    private class SseClient(val exchange: HttpExchange, val out: OutputStream) {
        @Synchronized
        fun send(event: String, data: String): Boolean = try {
            val payload = "event: $event\ndata: $data\n\n".toByteArray(Charsets.UTF_8)
            out.write(payload)
            out.flush()
            true
        } catch (_: Throwable) {
            false
        }

        fun closeQuietly() {
            try { out.close() } catch (_: Throwable) { }
            try { exchange.close() } catch (_: Throwable) { }
        }
    }

    private fun ensureSeedAsync(rawThumb: String?) {
        val u = rawThumb?.trim().orEmpty()
        if (u.isEmpty() || seedCache.containsKey(u)) return
        SonivaRuntime.io.execute {
            try {
                val bytes = fetchArtworkBytes(u, 160) ?: return@execute
                val s = extractSeedHeadless(bytes) ?: return@execute
                putSeedCached(u, s)
                broadcastStateAsync()
            } catch (_: Throwable) { }
        }
    }

    private fun runOnActor(block: () -> Unit) {
        val bridge = SonivaRuntime.platform as? DesktopPlatformBridge
        if (bridge != null) bridge.callOnActorSync(block) else block()
    }

    private val playerListener = object : PlayerListener {
        override fun onPlayerState() {
            val cur = Player.current
            if (cur?.videoId != lastTrackedVideoId) {
                lastTrackedVideoId = cur?.videoId
                lastTickPosMs = 0L
                lastLiveBpmPollMs = 0L
                liveAudioBpm = null
                DesktopRealtimeBpmTracker.reset()
                if (cur == null) {
                    adaptiveSeed = null
                    monochromeAdaptive = false
                } else {
                    ensureSeedAsync(cur.thumb)
                }
            }
            if (Player.isCrossfading) {
                ensureSeedAsync(Player.outgoingSong?.thumb)
                ensureSeedAsync(cur?.thumb)
            }
            monochromeAdaptive = Player.currentLyrics?.subeanaStyle == true
            broadcastStateAsync()
        }
    }

    val port: Int get() = server.address.port

    fun start(onShutdownRequested: (() -> Unit)? = null) {
        shutdownHookCallback = onShutdownRequested
        server.executor = httpPool
        server.createContext("/api/state") { ex -> handleAuth(ex) { handleGetState(ex) } }
        server.createContext("/api/stream") { ex -> handleAuth(ex, isSse = true) { handleSseStream(ex) } }
        server.createContext("/api/art") { ex -> handleAuth(ex) { handleGetArt(ex) } }
        server.createContext("/api/home") { ex -> handleAuth(ex) { handleGetHome(ex) } }
        server.createContext("/api/search") { ex -> handleAuth(ex) { handleGetSearch(ex) } }
        server.createContext("/api/suggest") { ex -> handleAuth(ex) { handleGetSuggest(ex) } }
        server.createContext("/api/browse") { ex -> handleAuth(ex) { handleGetBrowse(ex) } }
        server.createContext("/api/related") { ex -> handleAuth(ex) { handleGetRelated(ex) } }
        server.createContext("/api/library") { ex -> handleAuth(ex) { handleGetLibrary(ex) } }
        server.createContext("/api/setlist") { ex -> handleAuth(ex) { handleGetSetlist(ex) } }
        server.createContext("/api/playlists/editable") { ex -> handleAuth(ex) { handleGetEditablePlaylists(ex) } }
        server.createContext("/api/action") { ex -> handleAuth(ex) { handlePostAction(ex) } }
        server.start()

        Player.addListener(playerListener)
        if (Prefs.themeMode == 0) probeOsDarkModeAsync()

        var idleSkip = 0
        tickFuture = tickExec.scheduleAtFixedRate({
            try {
                val hasClients = sseClients.isNotEmpty()
                val playing = Player.isPlaying
                syncSpectrumTap(hasClients && playing && Prefs.spectrumEnabled)
                if (!playing && !hasClients) return@scheduleAtFixedRate

                val pos = Player.position
                if (abs(pos - lastTickPosMs) > 1500L && lastTickPosMs > 0L) {
                    DesktopRealtimeBpmTracker.reset()
                    lastLiveBpmPollMs = 0L
                }
                lastTickPosMs = pos

                if (playing && Player.current != null && Player.currentBpm?.hasDynamicTimeline != true) {
                    val now = System.currentTimeMillis()
                    if (now - lastLiveBpmPollMs >= 650L) {
                        lastLiveBpmPollMs = now
                        val est = DesktopRealtimeBpmTracker.estimateLiveBpm(anchorBpm = Player.currentBpm?.bpm)
                        if (est != null && (liveAudioBpm == null || abs(est - liveAudioBpm!!) >= 0.4f)) {
                            liveAudioBpm = est
                        }
                    }
                }

                if (!hasClients) return@scheduleAtFixedRate
                if (!playing) {
                    idleSkip++
                    if (idleSkip < 16) return@scheduleAtFixedRate // ~256ms heartbeat when idle
                }
                idleSkip = 0

                val tickPayload = buildTickJsonString(pos, playing)
                sseExec.execute { broadcast("tick", tickPayload) }
            } catch (_: Throwable) { }
        }, 20L, 16L, TimeUnit.MILLISECONDS)
    }

    fun stop() {
        try { authYtmHandle?.cancel(); authYtmHandle = null } catch (_: Throwable) { }
        try { authScHandle?.cancel(); authScHandle = null } catch (_: Throwable) { }
        try { Player.removeListener(playerListener) } catch (_: Throwable) { }
        syncSpectrumTap(false)
        tickFuture?.cancel(true)
        tickExec.shutdownNow()
        sseClients.forEach { it.closeQuietly() }
        sseClients.clear()
        sseExec.shutdownNow()
        try { server.stop(0) } catch (_: Throwable) { }
        httpPool.shutdownNow()
    }

    private fun handleAuth(ex: HttpExchange, isSse: Boolean = false, block: () -> Unit) {
        try {
            val hdr = ex.requestHeaders.getFirst("X-Soniva-Token")
            val qTok = parseQuery(ex.requestURI.rawQuery)["token"]
            if (hdr != token && qTok != token) {
                sendJson(ex, 403, JSONObject().put("error", "forbidden"))
                return
            }
            block()
        } catch (t: Throwable) {
            try {
                sendJson(ex, 500, JSONObject().put("error", t.message ?: t.javaClass.simpleName))
            } catch (_: Throwable) {
                if (!isSse) try { ex.close() } catch (_: Throwable) { }
            }
        }
    }

    /** Coalesced state push on dedicated SSE pool (never starves SonivaRuntime.io!). */
    private fun broadcastStateAsync() {
        if (sseClients.isEmpty()) return
        if (!statePushQueued.compareAndSet(false, true)) return
        sseExec.execute {
            try {
                statePushQueued.set(false)
                if (sseClients.isEmpty()) return@execute
                broadcast("state", buildStateJson().toString())
            } catch (_: Throwable) {
                statePushQueued.set(false)
            }
        }
    }

    private fun broadcast(event: String, data: String) {
        for (client in sseClients) {
            if (!client.send(event, data)) {
                sseClients.remove(client)
                client.closeQuietly()
            }
        }
    }

    private fun handleSseStream(ex: HttpExchange) {
        // Bound concurrent SSE clients so abandoned reconnects never accumulate
        while (sseClients.size >= 8) {
            sseClients.removeFirstOrNull()?.closeQuietly()
        }
        ex.responseHeaders.set("Content-Type", "text/event-stream; charset=utf-8")
        ex.responseHeaders.set("Cache-Control", "no-cache")
        ex.responseHeaders.set("Connection", "keep-alive")
        ex.sendResponseHeaders(200, 0L)
        val client = SseClient(ex, ex.responseBody)
        sseClients.add(client)
        if (!client.send("state", buildStateJson().toString())) {
            sseClients.remove(client)
            client.closeQuietly()
        }
    }

    private fun handleGetState(ex: HttpExchange) {
        sendJson(ex, 200, buildStateJson())
    }

    private fun handleGetArt(ex: HttpExchange) {
        DesktopBootstrap.awaitServicesReady()
        val q = parseQuery(ex.requestURI.rawQuery)
        val url = q["url"].orEmpty()
        val sizePx = (q["size"]?.toIntOrNull() ?: 360).coerceIn(48, 1024)
        val wantSeed = q["seed"] == "1"
        if (url.isBlank()) {
            sendJson(ex, 400, JSONObject().put("error", "missing url"))
            return
        }
        val bytes = fetchArtworkBytes(url, sizePx)
        if (bytes == null || bytes.isEmpty()) {
            ex.sendResponseHeaders(404, -1L)
            ex.close()
            return
        }
        // Only run ImageIO.read dominant-color extraction when explicitly requested (`seed=1`)!
        // Saves 80-120 simultaneous full BufferedImage decodes inside -Xmx192m on every Home load!
        val seed = if (wantSeed) {
            seedCache[url] ?: extractSeedHeadless(bytes)?.also { putSeedCached(url, it) }
        } else {
            seedCache[url]
        }
        if (wantSeed && seed != null && seed != adaptiveSeed) {
            adaptiveSeed = seed
            broadcastStateAsync()
        }
        val mime = if (bytes.size >= 4 && bytes[0] == 0x89.toByte() && bytes[1] == 0x50.toByte()) "image/png" else "image/jpeg"
        ex.responseHeaders.set("Content-Type", mime)
        ex.responseHeaders.set("Cache-Control", "public, max-age=86400")
        if (seed != null) {
            ex.responseHeaders.set("X-Soniva-Seed", "%08X".format(seed))
        }
        ex.sendResponseHeaders(200, bytes.size.toLong())
        ex.responseBody.use { it.write(bytes) }
    }

    private fun handleGetHome(ex: HttpExchange) {
        DesktopBootstrap.awaitServicesReady()
        val q = parseQuery(ex.requestURI.rawQuery)
        val moodParams = q["mood"]?.takeIf { it.isNotBlank() }
        val hist = History.list()
        val useTvAuthHome = ServicePolicy.ytmEnabled() &&
            moodParams == null &&
            Prefs.loggedIn &&
            !Prefs.ytCookie.contains("SAPISID")

        // Fetch YTM, SoundCloud, and Local in parallel instead of sequentially!
        val ytmF = java.util.concurrent.CompletableFuture.supplyAsync({
            if (!ServicePolicy.ytmEnabled()) return@supplyAsync null
            fun fetchWebPage(params: String?): HomePage? = try {
                YTM.home(params)
            } catch (t: Throwable) {
                SonivaRuntime.logW("Home", "YTM.home failed: ${t.message}", t)
                null
            }
            if (Prefs.visitorData.isEmpty()) {
                try { YTM.warmup() } catch (_: Throwable) { }
            }
            if (useTvAuthHome) {
                val tvHome = DesktopTvHome.fetchAuthenticatedHome(hist) { fetchWebPage(null) }
                if (tvHome != null) return@supplyAsync tvHome
            }
            var page = fetchWebPage(moodParams)
            if (page == null || page.shelves.isEmpty()) {
                try { YTM.warmup() } catch (_: Throwable) { }
                page = fetchWebPage(moodParams) ?: page
            }
            if (page != null && moodParams == null) {
                val merged = ArrayList<Shelf>(page.shelves)
                var cont = page.continuation
                var rounds = 0
                while (cont != null && merged.size < 6 && rounds < 2) {
                    rounds++
                    val next = try {
                        YTM.homeContinuation(cont)
                    } catch (t: Throwable) {
                        SonivaRuntime.logW("Home", "YTM.homeContinuation($rounds) failed: ${t.message}")
                        null
                    }
                    if (next == null || next.shelves.isEmpty()) break
                    merged.addAll(next.shelves)
                    cont = next.continuation
                }
                page = HomePage(page.chips, merged, cont)
            }
            page
        }, SonivaRuntime.io)
        val scF = java.util.concurrent.CompletableFuture.supplyAsync({
            if (ServicePolicy.scEnabled() && moodParams == null) {
                try {
                    SoundCloud.homeShelves(compact = false)
                } catch (t: Throwable) {
                    SonivaRuntime.logW("Home", "SoundCloud.homeShelves failed: ${t.message}", t)
                    emptyList()
                }
            } else emptyList()
        }, SonivaRuntime.io)
        val locF = java.util.concurrent.CompletableFuture.supplyAsync({
            if (Prefs.localMediaEnabled && moodParams == null) {
                try {
                    DesktopLocalLibrary.scanAll()
                } catch (t: Throwable) {
                    SonivaRuntime.logW("Home", "LocalLibrary scan failed: ${t.message}", t)
                    emptyList()
                }
            } else emptyList()
        }, SonivaRuntime.io)
        val ytmResult = ytmF.join()
        val scShelves = scF.join()
        val localSongs = locF.join()

        val tvHome = ytmResult as? DesktopTvHome.TvAuthHomeResult
        val webHome = ytmResult as? HomePage
        val mask = Prefs.speedDialMask
        val speedDial = ArrayList<Song>()
        val seenIds = HashSet<String>()
        fun addSd(s: Song) {
            if (speedDial.size >= 63) return
            val kind = TrackSource.classify(s)
            val allow = when (kind) {
                TrackSource.Kind.LOCAL -> Prefs.localMediaEnabled && ((mask and 4) != 0)
                TrackSource.Kind.SOUNDCLOUD -> ServicePolicy.scEnabled() && ((mask and 2) != 0)
                else -> ServicePolicy.ytmEnabled() && ((mask and 1) != 0)
            }
            if (allow && seenIds.add(s.videoId)) speedDial.add(s)
        }
        hist.forEach(::addSd)
        if (tvHome != null) {
            tvHome.speedDialSongs.forEach(::addSd)
        } else {
            webHome?.shelves?.forEach { sh -> sh.items.filterIsInstance<Song>().forEach(::addSd) }
        }
        scShelves.forEach { sh -> sh.items.filterIsInstance<Song>().forEach(::addSd) }
        localSongs.forEach(::addSd)

        val allShelves = ArrayList<Shelf>()
        if (tvHome != null) allShelves.addAll(tvHome.shelves)
        else webHome?.shelves?.let { allShelves.addAll(it) }
        allShelves.addAll(scShelves)

        val chips = tvHome?.chips ?: webHome?.chips.orEmpty()
        val root = JSONObject().apply {
            put("chips", JSONArray().apply {
                chips.forEach { c ->
                    put(JSONObject().put("title", c.title).put("params", c.params ?: "").put("browseId", c.browseId))
                }
            })
            put("speedDial", JSONArray().apply { speedDial.forEach { put(songToJson(it)) } })
            put("shelves", JSONArray().apply { allShelves.forEach { put(shelfToJson(it)) } })
        }
        sendJson(ex, 200, root)
    }

    private fun handleGetSearch(ex: HttpExchange) {
        DesktopBootstrap.awaitServicesReady()
        val q = parseQuery(ex.requestURI.rawQuery)["q"].orEmpty().trim()
        if (q.isEmpty()) {
            sendJson(ex, 200, JSONObject().put("shelves", JSONArray()).put("items", JSONArray()))
            return
        }
        val ytmF = java.util.concurrent.CompletableFuture.supplyAsync({
            if (ServicePolicy.ytmEnabled()) try { YTM.search(q, null) } catch (_: Throwable) { null } else null
        }, SonivaRuntime.io)
        val scF = java.util.concurrent.CompletableFuture.supplyAsync({
            if (ServicePolicy.scEnabled()) try { SoundCloud.searchTracks(q, limit = 20) } catch (_: Throwable) { emptyList() } else emptyList()
        }, SonivaRuntime.io)
        val locF = java.util.concurrent.CompletableFuture.supplyAsync({
            if (Prefs.localMediaEnabled) {
                val lq = q.lowercase()
                DesktopLocalLibrary.scanAll().filter {
                    it.title.lowercase().contains(lq) || it.artistText.lowercase().contains(lq)
                }
            } else emptyList()
        }, SonivaRuntime.io)

        val shelves = ArrayList<Shelf>()
        val items = ArrayList<Item>()
        ytmF.join()?.let { res -> shelves.addAll(res.shelves); items.addAll(res.items) }
        val sc = scF.join()
        if (sc.isNotEmpty()) shelves.add(Shelf("SoundCloud", sc, listStyle = true))
        val loc = locF.join()
        if (loc.isNotEmpty()) shelves.add(Shelf("ローカル音楽", loc, listStyle = true))
        val root = JSONObject().apply {
            put("shelves", JSONArray().apply { shelves.forEach { put(shelfToJson(it)) } })
            put("items", JSONArray().apply { items.forEach { put(itemToJson(it)) } })
        }
        sendJson(ex, 200, root)
    }

    private fun handleGetSuggest(ex: HttpExchange) {
        DesktopBootstrap.awaitServicesReady()
        val q = parseQuery(ex.requestURI.rawQuery)["q"].orEmpty().trim()
        val list = if (q.isBlank()) emptyList() else try { YTM.suggestions(q) } catch (_: Throwable) { emptyList() }
        sendJson(ex, 200, JSONObject().put("suggestions", JSONArray(list)))
    }

    private fun handleGetBrowse(ex: HttpExchange) {
        DesktopBootstrap.awaitServicesReady()
        val q = parseQuery(ex.requestURI.rawQuery)
        val id = q["id"].orEmpty()
        val params = q["params"]?.takeIf { it.isNotBlank() }
        val page = if (SoundCloud.isPlaylist(id)) {
            SoundCloud.playlist(SoundCloud.playlistId(id))
        } else {
            try {
                YTM.browse(id, params)
            } catch (t: Throwable) {
                if (id.startsWith("VLRD") || id.startsWith("RD")) {
                    val pid = id.removePrefix("VL")
                    val wq = try { YTM.next(null, pid) } catch (_: Throwable) { null }
                    if (wq != null && wq.songs.isNotEmpty()) {
                        BrowsePage(title = "ミックス", songs = wq.songs, thumb = wq.songs.firstOrNull()?.thumb, playlistId = pid)
                    } else throw t
                } else throw t
            }
        }
        val finalSongs = if (page.songs.isEmpty() && (id.startsWith("VLRD") || id.startsWith("RD"))) {
            try { YTM.next(null, id.removePrefix("VL")).songs } catch (_: Throwable) { emptyList() }
        } else page.songs
        val root = JSONObject().apply {
            put("title", page.title.ifEmpty { if (id.startsWith("VLRD") || id.startsWith("RD")) "ミックス" else "" })
            put("subtitle", page.subtitle)
            put("secondSubtitle", page.secondSubtitle)
            put("description", page.description)
            put("thumb", page.thumb ?: finalSongs.firstOrNull()?.thumb ?: "")
            put("bannerThumb", page.bannerThumb ?: "")
            put("isArtist", page.isArtist)
            put("isAlbum", page.isAlbum)
            put("songs", JSONArray().apply { finalSongs.forEach { put(songToJson(it)) } })
            put("shelves", JSONArray().apply { page.shelves.forEach { put(shelfToJson(it)) } })
        }
        sendJson(ex, 200, root)
    }

    private fun handleGetRelated(ex: HttpExchange) {
        DesktopBootstrap.awaitServicesReady()
        val id = parseQuery(ex.requestURI.rawQuery)["id"].orEmpty()
        val shelves = when {
            id.isBlank() -> emptyList()
            SoundCloud.isTrack(id) -> {
                val rel = try { SoundCloud.related(SoundCloud.trackId(id), limit = 20) } catch (_: Throwable) { emptyList() }
                if (rel.isNotEmpty()) listOf(Shelf("関連トラック", rel, listStyle = true)) else emptyList()
            }
            else -> try { YTM.related(id) } catch (_: Throwable) { emptyList() }
        }
        sendJson(ex, 200, JSONObject().put("shelves", JSONArray().apply { shelves.forEach { put(shelfToJson(it)) } }))
    }

    private fun handleGetLibrary(ex: HttpExchange) {
        DesktopBootstrap.awaitServicesReady()
        val plF = java.util.concurrent.CompletableFuture.supplyAsync({
            if (Prefs.loggedIn && ServicePolicy.ytmEnabled()) {
                try { YTM.library("FEmusic_liked_playlists").first } catch (_: Throwable) { emptyList() }
            } else emptyList()
        }, SonivaRuntime.io)
        val likeF = java.util.concurrent.CompletableFuture.supplyAsync({
            if (Prefs.loggedIn && ServicePolicy.ytmEnabled()) {
                try { YTM.browse("VLLM", null).songs } catch (_: Throwable) { emptyList() }
            } else emptyList()
        }, SonivaRuntime.io)
        val albF = java.util.concurrent.CompletableFuture.supplyAsync({
            if (Prefs.loggedIn && ServicePolicy.ytmEnabled()) {
                try { YTM.library("FEmusic_liked_albums").first.filterIsInstance<Album>() } catch (_: Throwable) { emptyList() }
            } else emptyList()
        }, SonivaRuntime.io)
        val artF = java.util.concurrent.CompletableFuture.supplyAsync({
            if (Prefs.loggedIn && ServicePolicy.ytmEnabled()) {
                try { YTM.library("FEmusic_library_corpus_track_artists").first.filterIsInstance<Artist>() } catch (_: Throwable) { emptyList() }
            } else emptyList()
        }, SonivaRuntime.io)
        val scF = java.util.concurrent.CompletableFuture.supplyAsync({
            if (Prefs.scLoggedIn && ServicePolicy.scEnabled()) {
                try { SoundCloud.likedTracks(limit = 50) } catch (_: Throwable) { emptyList() }
            } else emptyList()
        }, SonivaRuntime.io)
        val scPlF = java.util.concurrent.CompletableFuture.supplyAsync({
            if (Prefs.scLoggedIn && ServicePolicy.scEnabled()) {
                try { SoundCloud.userPlaylists(limit = 30) } catch (_: Throwable) { emptyList() }
            } else emptyList()
        }, SonivaRuntime.io)
        val locF = java.util.concurrent.CompletableFuture.supplyAsync({
            if (Prefs.localMediaEnabled) DesktopLocalLibrary.scanAll() else emptyList()
        }, SonivaRuntime.io)

        val rawYtmItems = plF.join()
        val ytmLiked = likeF.join()
        val rawAlbums = albF.join()
        val rawArtists = artF.join()
        val scLiked = scF.join()
        val scPlaylists = scPlF.join()
        val localSongs = locF.join()
        val setlists = SetlistStore.list()
        val hist = History.list().take(40)

        val ytmPlaylists = extractLibraryPlaylists(rawYtmItems)
        val (derivedAlbums, derivedArtists) = deriveLibraryAlbumsAndArtists(ytmLiked + hist)
        val ytmAlbums = if (rawAlbums.isNotEmpty()) rawAlbums else derivedAlbums
        val ytmArtists = if (rawArtists.isNotEmpty()) rawArtists else derivedArtists

        val root = JSONObject().apply {
            put("ytmPlaylists", JSONArray().apply { ytmPlaylists.forEach { put(itemToJson(it)) } })
            put("ytmAlbums", JSONArray().apply { ytmAlbums.forEach { put(itemToJson(it)) } })
            put("ytmArtists", JSONArray().apply { ytmArtists.forEach { put(itemToJson(it)) } })
            put("ytmLiked", JSONArray().apply { ytmLiked.forEach { put(songToJson(it)) } })
            put("scPlaylists", JSONArray().apply { scPlaylists.forEach { put(itemToJson(it)) } })
            put("scLiked", JSONArray().apply { scLiked.forEach { put(songToJson(it)) } })
            put("localSongs", JSONArray().apply { localSongs.forEach { put(songToJson(it)) } })
            put("history", JSONArray().apply { hist.forEach { put(songToJson(it)) } })
            put("setlists", JSONArray().apply {
                setlists.forEach { sl -> put(setlistToJson(sl)) }
            })
        }
        sendJson(ex, 200, root)
    }

    private fun handleGetSetlist(ex: HttpExchange) {
        DesktopBootstrap.awaitServicesReady()
        val id = parseQuery(ex.requestURI.rawQuery)["id"].orEmpty().trim()
        val sl = SetlistStore.get(id)
        if (sl == null) {
            sendJson(ex, 404, JSONObject().put("error", "setlist not found"))
            return
        }
        resolveSetlistBpmsAsync(sl)
        sendJson(ex, 200, setlistToJson(sl))
    }

    private fun handleGetEditablePlaylists(ex: HttpExchange) {
        DesktopBootstrap.awaitServicesReady()
        val list = if (Prefs.loggedIn && ServicePolicy.ytmEnabled()) {
            try { YTM.editablePlaylists() } catch (_: Throwable) { emptyList() }
        } else emptyList()
        sendJson(ex, 200, JSONObject().put("playlists", JSONArray().apply {
            list.forEach { put(itemToJson(it)) }
        }))
    }

    private fun resolveSetlistBpmsAsync(sl: Setlist) {
        for (sg in sl.songs) {
            if (BpmProvider.getCached(sg.videoId) == null) {
                BpmProvider.resolveAsync(sg) { res ->
                    if (res != null) broadcastStateAsync()
                }
            }
        }
    }

    private fun setlistToJson(sl: Setlist): JSONObject = JSONObject().apply {
        put("id", sl.id)
        put("name", sl.title)
        put("count", sl.songs.size)
        put("activeMixCount", sl.transitions.values.count { it.enabled })
        put("songs", JSONArray().apply {
            sl.songs.forEach { sg ->
                val b = BpmProvider.getCached(sg.videoId)
                val cam = CamelotKey.toCamelot(b?.key)
                put(songToJson(sg).apply {
                    if (b != null) put("bpm", b.bpm.toDouble())
                    if (!b?.key.isNullOrEmpty()) put("key", b!!.key)
                    if (cam.isNotEmpty()) {
                        put("camelot", cam)
                        put("camelotColor", CamelotKey.badgeColor(cam))
                    }
                })
            }
        })
        put("transitions", JSONObject().apply {
            sl.transitions.forEach { (k, tr) -> put(k.toString(), tr.toJson()) }
        })
        put("compat", JSONObject().apply {
            for (i in 0 until sl.songs.lastIndex) {
                val a = BpmProvider.getCached(sl.songs[i].videoId)
                val b = BpmProvider.getCached(sl.songs[i + 1].videoId)
                val c = CamelotKey.compatibility(a?.key, b?.key)
                if (c != null) {
                    put(i.toString(), JSONObject().put("level", c.level).put("label", c.label))
                }
            }
        })
    }

    private fun readBodyBounded(ex: HttpExchange, maxBytes: Int = 4 * 1024 * 1024): String {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0
        ex.requestBody.use { ins ->
            while (true) {
                val n = ins.read(buf)
                if (n < 0) break
                total += n
                if (total > maxBytes) throw IllegalArgumentException("Request body too large")
                out.write(buf, 0, n)
            }
        }
        return out.toString(Charsets.UTF_8.name())
    }

    private fun handlePostAction(ex: HttpExchange) {
        val bodyStr = readBodyBounded(ex)
        val req = if (bodyStr.isBlank()) JSONObject() else JSONObject(bodyStr)
        val cmd = req.optString("cmd")
        val res = JSONObject().put("ok", true)

        when (cmd) {
            "play_queue" -> {
                val arr = req.optJSONArray("songs") ?: JSONArray()
                val songs = (0 until arr.length()).map { songFromJson(arr.getJSONObject(it)) }
                val idx = req.optInt("index", 0).coerceIn(0, (songs.size - 1).coerceAtLeast(0))
                val title = req.optString("title", "")
                if (songs.isNotEmpty()) runOnActor { Player.playQueue(songs, idx, title) }
            }
            "play_radio" -> {
                val s = songFromJson(req.getJSONObject("song"))
                val title = req.optString("title", s.title)
                runOnActor { Player.playRadio(s, title = title) }
            }
            "play_setlist" -> {
                val id = req.optString("id")
                val idx = req.optInt("index", 0)
                SetlistStore.list().firstOrNull { it.id == id }?.let { sl ->
                    runOnActor { Player.playSetlist(sl, idx) }
                }
            }
            "toggle" -> runOnActor { Player.toggle() }
            "next" -> runOnActor { Player.next() }
            "prev" -> runOnActor { Player.previous() }
            "seek" -> {
                val ms = req.optLong("ms", 0L)
                runOnActor { Player.seekTo(ms) }
            }
            "volume" -> {
                val vol = req.optDouble("value", 1.0).toFloat().coerceIn(0f, 1f)
                runOnActor { Player.setMasterVolume(vol) }
                Prefs.prefStore.putFloat(KEY_MASTER_VOLUME, vol)
            }
            "shuffle" -> runOnActor { Player.toggleShuffle() }
            "repeat" -> runOnActor { Player.cycleRepeat() }
            "queue_jump" -> {
                val idx = req.optInt("index", 0)
                runOnActor { Player.playAt(idx) }
            }
            "queue_remove" -> {
                val idx = req.optInt("index", 0)
                runOnActor { Player.removeAt(idx) }
            }
            "queue_next" -> {
                val s = songFromJson(req.getJSONObject("song"))
                runOnActor { Player.playNext(s) }
            }
            "queue_add" -> {
                val s = songFromJson(req.getJSONObject("song"))
                runOnActor { Player.addToQueue(s) }
            }
            "playlist_add_song" -> {
                val pid = req.optString("playlistId").trim()
                val songObj = req.optJSONObject("song")
                if (!Prefs.loggedIn) {
                    res.put("ok", false).put("error", "YouTube Music にログインしてください")
                } else if (pid.isNotEmpty() && songObj != null) {
                    val sg = songFromJson(songObj)
                    if (SoundCloud.isTrack(sg.videoId) || LocalTrackMeta.isLocal(sg.videoId)) {
                        res.put("ok", false).put("error", "YouTube Music の曲のみプレイリストに追加できます")
                    } else {
                        YTM.addToPlaylist(pid, sg.videoId, sg.thumb)
                    }
                }
            }
            "playlist_create" -> {
                val title = req.optString("title").trim()
                val songObj = req.optJSONObject("song")
                if (!Prefs.loggedIn) {
                    res.put("ok", false).put("error", "YouTube Music にログインしてください")
                } else if (title.isNotEmpty()) {
                    val sg = songObj?.let(::songFromJson)
                    val vids = if (sg != null && !SoundCloud.isTrack(sg.videoId) && !LocalTrackMeta.isLocal(sg.videoId)) {
                        listOf(sg.videoId)
                    } else emptyList()
                    val pid = YTM.createPlaylist(title, "", "PRIVATE", vids, sg?.thumb)
                    res.put("playlistId", pid)
                }
            }
            "set_output" -> {
                val name = req.optString("name", "").takeIf { it.isNotBlank() }
                DesktopAudioOutputs.invalidateCache()
                Player.setPreferredOutputName(name)
            }
            "refresh_outputs" -> {
                DesktopAudioOutputs.invalidateCache()
            }
            "like" -> {
                val s = songFromJson(req.getJSONObject("song"))
                val targetLiked = req.optBoolean("liked", true)
                try {
                    if (SoundCloud.isTrack(s.videoId)) SoundCloud.like(SoundCloud.trackId(s.videoId), targetLiked)
                    else YTM.like(s.videoId, targetLiked)
                    runOnActor {
                        if (targetLiked) Player.likedIds.add(s.videoId) else Player.likedIds.remove(s.videoId)
                    }
                } catch (e: Throwable) {
                    res.put("ok", false).put("error", e.message ?: "高評価の更新に失敗しました")
                }
            }
            "ensure_lyrics" -> Player.ensureLyrics()
            "reload_lyrics" -> {
                Player.current?.let { LyricsProvider.invalidate(it.videoId) }
                Player.reloadCurrentLyrics()
            }
            "import_lrc" -> {
                val vid = req.optString("videoId", Player.current?.videoId.orEmpty())
                val path = req.optString("path")
                val f = File(path)
                if (vid.isNotBlank() && f.isFile && f.length() <= 2L * 1024 * 1024) {
                    val saved = LocalLyricsStore.save(vid, f.readBytes())
                    if (saved != null) Player.reloadCurrentLyrics()
                    res.put("imported", saved != null)
                }
            }
            "delete_lrc" -> {
                val vid = req.optString("videoId", Player.current?.videoId.orEmpty())
                if (vid.isNotBlank()) {
                    LocalLyricsStore.delete(vid)
                    LyricsProvider.invalidate(vid)
                    Player.reloadCurrentLyrics()
                }
            }
            "set_prefs" -> {
                val p = req.optJSONObject("prefs") ?: JSONObject()
                var audioChanged = false
                var discordChanged = false
                p.keys().forEachRemaining { k ->
                    when (k) {
                        "app_theme" -> Prefs.appTheme = p.optInt(k)
                        "player_art_theme" -> Prefs.playerArtTheme = p.optInt(k)
                        "player_ctrl_theme" -> Prefs.playerCtrlTheme = p.optInt(k)
                        "theme_mode" -> { Prefs.themeMode = p.optInt(k); if (Prefs.themeMode == 0) probeOsDarkModeAsync() }
                        "seed" -> Prefs.seedColor = p.optInt(k)
                        "dyn_player" -> Prefs.dynamicPlayer = p.optBoolean(k)
                        "blur" -> Prefs.blur = p.optBoolean(k)
                        "seek_waveform" -> { Prefs.seekWaveform = p.optBoolean(k); if (Prefs.seekWaveform) Player.ensureWaveform() }
                        "seek_waveform_pos" -> Prefs.seekWaveformPos = p.optInt(k)
                        "spectrum_enabled" -> Prefs.spectrumEnabled = p.optBoolean(k)
                        "spectrum_layout" -> Prefs.spectrumLayout = p.optInt(k)
                        "spectrum_motion_blur" -> Prefs.spectrumMotionBlur = p.optBoolean(k)
                        "spectrum_density" -> Prefs.spectrumDensity = p.optInt(k)
                        "spectrum_gap" -> Prefs.spectrumGap = p.optInt(k)
                        "spectrum_height" -> Prefs.spectrumHeight = p.optInt(k)
                        "spectrum_opacity" -> Prefs.spectrumOpacity = p.optInt(k)
                        "spectrum_smooth_pct" -> Prefs.spectrumSmoothPct = p.optInt(k)
                        "spectrum_advanced" -> Prefs.spectrumAdvanced = p.optBoolean(k)
                        "home_category_bg" -> Prefs.homeCategoryBg = p.optInt(k)
                        "speed_dial_rows" -> Prefs.speedDialRows = p.optInt(k)
                        "speed_dial_mask" -> Prefs.speedDialMask = p.optInt(k)
                        "dsee_enabled" -> { Prefs.dseeEnabled = p.optBoolean(k); audioChanged = true }
                        "dsee_mode" -> { Prefs.dseeMode = p.optInt(k); audioChanged = true }
                        "eq_enabled" -> { Prefs.eqEnabled = p.optBoolean(k); audioChanged = true }
                        "eq_preset" -> {
                            val id = p.optInt(k)
                            Prefs.eqPreset = id
                            if (id <= CustomEqStore.BASE_ID) {
                                CustomEqStore.get(id)?.let { Prefs.eqCustomBands = it.bandsRaw }
                            }
                            audioChanged = true
                        }
                        "eq_custom_bands" -> { Prefs.eqCustomBands = p.optString(k); audioChanged = true }
                        "eq_curve_mode" -> Prefs.eqCurveMode = p.optBoolean(k)
                        "normalize_audio" -> Prefs.normalizeAudio = p.optBoolean(k)
                        "skip_outro_silence" -> Prefs.skipOutroSilence = p.optBoolean(k)
                        "seek_step_sec" -> Prefs.seekStepSec = p.optInt(k)
                        "local_media_enabled" -> Prefs.localMediaEnabled = p.optBoolean(k)
                        "service_mode" -> Prefs.serviceMode = p.optInt(k)
                        "single_service" -> Prefs.singleService = p.optInt(k)
                        "show_source_chip" -> Prefs.showSourceChip = p.optBoolean(k)
                        "lyrics_center_align" -> Prefs.lyricsCenterAlign = p.optBoolean(k)
                        "lyrics_font_size" -> Prefs.lyricsFontSize = p.optInt(k)
                        "dc_rpc" -> { Prefs.discordRpc = p.optBoolean(k); discordChanged = true }
                        "dc_act_mode" -> { Prefs.discordActivityMode = p.optInt(k); discordChanged = true }
                        "dc_act_name" -> { Prefs.discordActivityName = p.optString(k); discordChanged = true }
                        "dc_show_art" -> { Prefs.discordShowArt = p.optBoolean(k); discordChanged = true }
                        "dc_show_title" -> { Prefs.discordShowTitle = p.optBoolean(k); discordChanged = true }
                        "dc_show_artist" -> { Prefs.discordShowArtist = p.optBoolean(k); discordChanged = true }
                        "dc_show_album" -> { Prefs.discordShowAlbum = p.optBoolean(k); discordChanged = true }
                        "dc_show_ts" -> { Prefs.discordShowTimestamps = p.optBoolean(k); discordChanged = true }
                        "dc_btn_ytm" -> { Prefs.discordBtnYtm = p.optBoolean(k); discordChanged = true }
                        "dc_btn_sc" -> { Prefs.discordBtnSc = p.optBoolean(k); discordChanged = true }
                        KEY_AUTO_UPDATE_CHECK -> Prefs.prefStore.putBoolean(KEY_AUTO_UPDATE_CHECK, p.optBoolean(k))
                        "stop_on_task_kill" -> Prefs.stopOnTaskKill = p.optBoolean(k)
                        "setup_done" -> {
                            Prefs.setupDone = p.optBoolean(k)
                            if (Prefs.setupDone) Prefs.lastAppVersion = version
                        }
                        KEY_TAB_LABELS -> Prefs.prefStore.putBoolean(KEY_TAB_LABELS, p.optBoolean(k))
                        KEY_ALWAYS_COMPACT_DOCK -> Prefs.prefStore.putBoolean(KEY_ALWAYS_COMPACT_DOCK, p.optBoolean(k))
                        KEY_WM_MANAGED -> Prefs.prefStore.putBoolean(KEY_WM_MANAGED, p.optBoolean(k))
                        KEY_UI_SCALE_IDX -> Prefs.prefStore.putInt(KEY_UI_SCALE_IDX, p.optInt(k).coerceIn(0, 2))
                        KEY_UI_SCALE -> Prefs.prefStore.putFloat(KEY_UI_SCALE, p.optDouble(k, 1.15).toFloat().coerceIn(0.85f, 1.40f))
                        KEY_EV_FG_INVERT_DOTS -> Prefs.prefStore.putBoolean(KEY_EV_FG_INVERT_DOTS, p.optBoolean(k))
                        KEY_CONFIRM_CLOSE_PLAYING -> Prefs.prefStore.putBoolean(KEY_CONFIRM_CLOSE_PLAYING, p.optBoolean(k))
                        KEY_MOTION_BLUR -> Prefs.prefStore.putBoolean(KEY_MOTION_BLUR, p.optBoolean(k))
                    }
                }
                if (audioChanged) {
                    res.put("effectDelayMs", Player.refreshAudioEffectsAndEstimateDelayMs())
                }
                if (discordChanged) {
                    DesktopDiscordIpc.onPlayback(forceRefresh = true)
                }
            }
            "eq_create_custom" -> {
                val entry = CustomEqStore.create(
                    name = req.optString("name", "カスタム"),
                    colorIdx = req.optInt("colorIdx", 0),
                    bandsRaw = req.optString("bands", CustomEqStore.FLAT_RAW),
                )
                Prefs.eqPreset = entry.id
                Prefs.eqCustomBands = entry.bandsRaw
                Prefs.eqEnabled = true
                res.put("id", entry.id)
                res.put("effectDelayMs", Player.refreshAudioEffectsAndEstimateDelayMs())
                DesktopBootstrap.flushPrefs()
            }
            "eq_update_custom" -> {
                val id = req.optInt("id", 0)
                val bands = req.optString("bands", "")
                if (bands.isNotEmpty() && id <= CustomEqStore.BASE_ID) {
                    CustomEqStore.updateBands(id, bands)?.let { updated ->
                        Prefs.eqCustomBands = updated.bandsRaw
                        res.put("effectDelayMs", Player.refreshAudioEffectsAndEstimateDelayMs())
                    }
                }
            }
            "eq_delete_custom" -> {
                val id = req.optInt("id", 0)
                if (CustomEqStore.delete(id)) {
                    Player.refreshAudioEffects()
                    DesktopBootstrap.flushPrefs()
                }
            }
            "auth_ytm_start" -> {
                authYtmHandle?.cancel()
                authYtmStarting = true
                setYtmAuthError(null)
                authYtmCode = null
                authYtmUrl = null
                authYtmHandle = DesktopLogin.startGoogleBrowserLogin(
                    onCodeReady = { code, url ->
                        authYtmStarting = false
                        authYtmCode = code
                        authYtmUrl = url
                        broadcastStateAsync()
                    },
                    onComplete = { r ->
                        authYtmStarting = false
                        authYtmCode = null
                        authYtmUrl = null
                        authYtmHandle = null
                        r.onFailure { err ->
                            if (err is DesktopLogin.LoginCancelledException) setYtmAuthError(null)
                            else setYtmAuthError(err.message ?: "ログインに失敗しました")
                        }
                        r.onSuccess {
                            setYtmAuthError(null)
                            Player.syncLikedIds()
                            DesktopBootstrap.flushPrefs()
                        }
                        broadcastStateAsync()
                    },
                )
            }
            "auth_ytm_cancel" -> {
                authYtmHandle?.cancel()
                authYtmHandle = null
                authYtmStarting = false
                authYtmCode = null
                authYtmUrl = null
                setYtmAuthError(null)
            }
            "auth_ytm_switch" -> {
                val id = req.optString("id")
                setYtmAuthError(null)
                Accounts.savedAccounts().firstOrNull { it.id == id }?.let {
                    Accounts.switchTo(it)
                    Player.syncLikedIds()
                    DesktopBootstrap.flushPrefs()
                }
            }
            "auth_ytm_remove" -> {
                val id = req.optString("id")
                if (id.isNotEmpty()) {
                    Accounts.removeSaved(id)
                    DesktopBootstrap.flushPrefs()
                }
            }
            "auth_ytm_cookie" -> {
                val ck = req.optString("cookie").trim()
                val latch = java.util.concurrent.CountDownLatch(1)
                var err: String? = null
                Accounts.applyCookie(ck) { r ->
                    r.onFailure { err = it.message ?: "Cookie が無効です" }
                    r.onSuccess { Player.syncLikedIds() }
                    DesktopBootstrap.flushPrefs()
                    latch.countDown()
                }
                latch.await(10, TimeUnit.SECONDS)
                if (err != null) res.put("ok", false).put("error", err)
            }
            "auth_ytm_logout" -> {
                setYtmAuthError(null)
                Accounts.signOutGoogle()
                DesktopBootstrap.flushPrefs()
            }
            "setlist_create" -> {
                val title = req.optString("title").trim()
                if (title.isNotEmpty()) {
                    val created = SetlistStore.create(title)
                    res.put("setlist", setlistToJson(created))
                    DesktopBootstrap.flushPrefs()
                }
            }
            "setlist_rename" -> {
                val id = req.optString("id").trim()
                val title = req.optString("title").trim()
                val sl = if (id.isNotEmpty() && title.isNotEmpty()) SetlistStore.get(id) else null
                if (sl != null) {
                    val updated = SetlistStore.save(sl.copy(title = title))
                    Player.updateActiveSetlist(updated)
                    res.put("setlist", setlistToJson(updated))
                    DesktopBootstrap.flushPrefs()
                }
            }
            "setlist_delete" -> {
                val id = req.optString("id").trim()
                if (id.isNotEmpty()) {
                    SetlistStore.delete(id)
                    DesktopBootstrap.flushPrefs()
                }
            }
            "setlist_add_song" -> {
                val id = req.optString("id").trim()
                val songObj = req.optJSONObject("song")
                if (id.isNotEmpty() && songObj != null) {
                    val sg = songFromJson(songObj)
                    SetlistStore.addSong(id, sg)?.let { updated ->
                        Player.updateActiveSetlist(updated)
                        resolveSetlistBpmsAsync(updated)
                        res.put("setlist", setlistToJson(updated))
                    }
                    DesktopBootstrap.flushPrefs()
                }
            }
            "setlist_remove_song" -> {
                val id = req.optString("id").trim()
                val idx = req.optInt("index", -1)
                val sl = if (id.isNotEmpty() && idx >= 0) SetlistStore.get(id) else null
                if (sl != null) {
                    val updated = SetlistStore.save(sl.withSongRemoved(idx))
                    Player.updateActiveSetlist(updated)
                    res.put("setlist", setlistToJson(updated))
                    DesktopBootstrap.flushPrefs()
                }
            }
            "setlist_move_song" -> {
                val id = req.optString("id").trim()
                val from = req.optInt("from", -1)
                val to = req.optInt("to", -1)
                val sl = if (id.isNotEmpty() && from >= 0 && to >= 0) SetlistStore.get(id) else null
                if (sl != null) {
                    val updated = SetlistStore.save(sl.withSongMoved(from, to))
                    Player.updateActiveSetlist(updated)
                    res.put("setlist", setlistToJson(updated))
                    DesktopBootstrap.flushPrefs()
                }
            }
            "setlist_auto_mix_all" -> {
                val id = req.optString("id").trim()
                val sl = if (id.isNotEmpty()) SetlistStore.get(id) else null
                if (sl != null) {
                    val bpmMap = sl.songs.mapNotNull { sg -> BpmProvider.getCached(sg.videoId)?.bpm?.let { sg.videoId to it } }.toMap()
                    val updated = SetlistStore.save(sl.withAutoMixAll(bpmMap))
                    Player.updateActiveSetlist(updated)
                    res.put("setlist", setlistToJson(updated))
                    DesktopBootstrap.flushPrefs()
                }
            }
            "setlist_sort_for_mix" -> {
                val id = req.optString("id").trim()
                val sl = if (id.isNotEmpty()) SetlistStore.get(id) else null
                if (sl != null) {
                    val bpmMap = sl.songs.mapNotNull { sg -> BpmProvider.getCached(sg.videoId)?.bpm?.let { sg.videoId to it } }.toMap()
                    val keyMap = sl.songs.mapNotNull { sg -> BpmProvider.getCached(sg.videoId)?.key?.takeIf { it.isNotEmpty() }?.let { sg.videoId to it } }.toMap()
                    if (bpmMap.size < 2) {
                        resolveSetlistBpmsAsync(sl)
                        res.put("ok", false).put("error", "BPM を解析中です。少し待ってからお試しください")
                    } else {
                        val updated = SetlistStore.save(sl.sortedForMix(bpmMap, keyMap))
                        Player.updateActiveSetlist(updated)
                        res.put("setlist", setlistToJson(updated))
                        DesktopBootstrap.flushPrefs()
                    }
                }
            }
            "setlist_set_transition" -> {
                val id = req.optString("id").trim()
                val pairIdx = req.optInt("pairIdx", -1)
                val trObj = req.optJSONObject("transition")
                val sl = if (id.isNotEmpty() && pairIdx >= 0) SetlistStore.get(id) else null
                if (sl != null) {
                    val tr = trObj?.let { MixTransition.fromJson(it) }
                    val updated = SetlistStore.save(sl.withTransition(pairIdx, tr))
                    Player.updateActiveSetlist(updated)
                    res.put("setlist", setlistToJson(updated))
                    DesktopBootstrap.flushPrefs()
                }
            }
            "setlist_preview_mix" -> {
                val aObj = req.optJSONObject("songA")
                val bObj = req.optJSONObject("songB")
                val trObj = req.optJSONObject("transition")
                if (aObj != null && bObj != null && trObj != null) {
                    val sa = songFromJson(aObj)
                    val sb = songFromJson(bObj)
                    val tr = MixTransition.fromJson(trObj)
                    runOnActor { Player.previewSetlistTransition(sa, sb, tr) }
                }
            }
            "setlist_resolve_bpms" -> {
                val id = req.optString("id").trim()
                SetlistStore.get(id)?.let { resolveSetlistBpmsAsync(it) }
            }
            "auth_sc_start" -> {
                authScHandle?.cancel()
                authScPending = true
                authScStatus = "ログインウィンドウを起動しています…"
                setScAuthError(null)
                authScHandle = DesktopLogin.startSoundCloudBrowserLogin(
                    onStatus = { st ->
                        authScStatus = st
                        broadcastStateAsync()
                    },
                    onComplete = { r ->
                        authScPending = false
                        authScStatus = null
                        authScHandle = null
                        r.onFailure { err ->
                            // User closing the login window manually is a normal cancel, not a persistent error!
                            if (err is DesktopLogin.LoginCancelledException) setScAuthError(null)
                            else setScAuthError(err.message ?: "SoundCloud ログインに失敗しました")
                        }
                        r.onSuccess {
                            setScAuthError(null)
                            Player.syncLikedIds()
                            DesktopBootstrap.flushPrefs()
                        }
                        broadcastStateAsync()
                    },
                )
            }
            "auth_sc_cancel" -> {
                authScHandle?.cancel()
                authScHandle = null
                authScPending = false
                authScStatus = null
                setScAuthError(null)
            }
            "auth_clear_error" -> {
                val svc = req.optString("service", "")
                if (svc.isEmpty() || svc == "ytm") setYtmAuthError(null)
                if (svc.isEmpty() || svc == "sc") setScAuthError(null)
            }
            "auth_sc_token" -> {
                val tok = req.optString("token").trim()
                val latch = java.util.concurrent.CountDownLatch(1)
                var err: String? = null
                Accounts.applySoundCloudToken(tok) { r ->
                    r.onFailure { err = it.message ?: "トークンが無効です" }
                    DesktopBootstrap.flushPrefs()
                    latch.countDown()
                }
                latch.await(10, TimeUnit.SECONDS)
                if (err != null) res.put("ok", false).put("error", err)
            }
            "auth_sc_logout" -> {
                setScAuthError(null)
                Accounts.signOutSoundCloud()
                DesktopBootstrap.flushPrefs()
            }
            "local_add_dir" -> {
                val dir = File(req.optString("path"))
                if (dir.isDirectory) {
                    DesktopLocalLibrary.addDirectory(dir)
                    DesktopBootstrap.flushPrefs()
                }
            }
            "local_remove_dir" -> {
                val dir = File(req.optString("path"))
                DesktopLocalLibrary.removeDirectory(dir)
                DesktopBootstrap.flushPrefs()
            }
            "local_open_file" -> {
                val f = File(req.optString("path"))
                if (f.isFile) {
                    val song = DesktopLocalLibrary.registerFile(f, persist = true)
                    Player.playQueue(listOf(song), 0, song.title)
                    DesktopBootstrap.flushPrefs()
                }
            }
            "discord_reconnect" -> DesktopDiscordIpc.onPlayback(forceRefresh = true)
            "check_update" -> {
                val upd = checkDesktopUpdate(version)
                lastUpdateJson = updateResultToJson(upd)
                res.put("update", lastUpdateJson)
            }
            "clear_cache" -> {
                try { artDiskDir.listFiles()?.forEach { it.delete() } } catch (_: Throwable) { }
                seedCache.clear()
            }
            "open_url" -> DesktopLogin.openBrowser(req.optString("url"))
            "shutdown" -> {
                res.put("state", buildStateJson())
                sendJson(ex, 200, res)
                SonivaRuntime.io.execute { shutdownHookCallback?.invoke() }
                return
            }
            else -> res.put("ok", false).put("error", "unknown cmd: $cmd")
        }

        val stateJson = buildStateJson()
        res.put("state", stateJson)
        sendJson(ex, 200, res)
        // Only fan out over SSE when multiple clients are attached; single Flutter client already applies `res.state`!
        if (sseClients.size > 1) broadcastStateAsync()
    }

    /** Low-allocation tick serializer (~0 boxed Doubles at 62.5Hz; omits spectrum when disabled/idle). */
    private fun buildTickJsonString(posMs: Long, playing: Boolean): String {
        val wantSpec = playing && Prefs.spectrumEnabled
        val bands = if (wantSpec) Prefs.spectrumDensity.coerceIn(SpectrumParams.MIN_BARS, SpectrumParams.MAX_BARS) else 0
        if (wantSpec) {
            val sr = SpectrumTap.readSpeakerWindow(pcmBuf, SpectrumMath.FFT_SIZE)
            if (sr > 0) {
                SpectrumMath.fftLogBands(pcmBuf, sr, reBuf, imBuf, logBands, bands, agcRef)
                SpectrumMath.arrangeLayout(logBands, Prefs.spectrumLayout, arrangedBands, bands)
            } else {
                arrangedBands.fill(0f, 0, bands)
            }
        }
        val (bpmVal, bpmEst) = resolveLiveBpm(posMs)
        val sb = tickSb
        sb.setLength(0)
        sb.append("{\"pos\":").append(posMs)
        sb.append(",\"dur\":").append(Player.duration)
        sb.append(",\"buf\":").append((Player.bufferedFraction * 1000f).roundToInt() / 1000.0)
        sb.append(",\"playing\":").append(playing)
        if (Player.isCrossfading) {
            sb.append(",\"crossfading\":true,\"crossfadeProgress\":")
                .append((Player.crossfadeProgress * 1000f).roundToInt() / 1000.0)
        }
        if (bpmVal != null) {
            sb.append(",\"liveBpm\":").append((bpmVal * 10f).roundToInt() / 10.0)
            sb.append(",\"liveBpmEst\":").append(bpmEst)
        }
        sb.append(",\"spec\":[")
        for (i in 0 until bands) {
            if (i > 0) sb.append(',')
            val v = (arrangedBands[i] * 1000f).roundToInt()
            if (v <= 0) sb.append('0') else sb.append(v / 1000.0)
        }
        sb.append("]}")
        return sb.toString()
    }

    private fun resolveLiveBpm(posMs: Long): Pair<Float?, Boolean> {
        val ext = Player.currentBpm
        if (ext != null && ext.hasDynamicTimeline) return ext.bpmAt(posMs) to false
        val live = liveAudioBpm
        if (live != null && live in 45f..250f) return live to (ext == null || ext.source.isLocal)
        if (ext != null) return ext.bpmAt(posMs) to ext.source.isLocal
        return null to false
    }

    private fun isDark(): Boolean = when (Prefs.themeMode) {
        1 -> false
        2 -> true
        else -> systemDarkCached
    }

    private fun effectiveSeed(): Int = if (Prefs.dynamicPlayer && adaptiveSeed != null) adaptiveSeed!! else Prefs.seedColor
    private fun isMono(): Boolean = Prefs.dynamicPlayer && monochromeAdaptive

    private fun buildCoreScheme(): Scheme {
        val dark = isDark()
        return when {
            AppTheme.isEverything() -> Scheme.everything(dark)
            isMono() && AppTheme.isGraphite() -> Scheme.lerp(
                Scheme.graphite(0xFF808080.toInt(), dark),
                Scheme.monochrome(dark),
                0.45f,
            )
            isMono() -> Scheme.monochrome(dark)
            AppTheme.isGraphite() -> Scheme.graphite(effectiveSeed(), dark)
            AppTheme.isSolid() -> Scheme.solid(effectiveSeed(), dark)
            else -> Scheme(effectiveSeed(), dark)
        }
    }

    private fun buildPlayerScheme(): Scheme {
        val dark = isDark()
        return when {
            PlayerTheme.isEverythingArt() || PlayerTheme.isEverythingCtrl() ->
                Scheme.everything(dark = dark || !PlayerTheme.isEverythingArt())
            isMono() -> Scheme.monochrome(dark)
            else -> Scheme(effectiveSeed(), dark)
        }
    }

    private fun schemeToJson(
        s: Scheme,
        appThemeId: Int = AppTheme.MATERIAL,
        artThemeId: Int = PlayerTheme.MATERIAL,
        ctrlThemeId: Int = PlayerTheme.MATERIAL,
    ): JSONObject = JSONObject().apply {
        put("appTheme", appThemeId)
        put("artTheme", artThemeId)
        put("ctrlTheme", ctrlThemeId)
        put("dark", s.dark)
        put("primary", s.primary)
        put("onPrimary", s.onPrimary)
        put("primaryContainer", s.primaryContainer)
        put("onPrimaryContainer", s.onPrimaryContainer)
        put("secondary", s.secondary)
        put("onSecondary", s.onSecondary)
        put("secondaryContainer", s.secondaryContainer)
        put("onSecondaryContainer", s.onSecondaryContainer)
        put("tertiary", s.tertiary)
        put("onTertiary", s.onTertiary)
        put("tertiaryContainer", s.tertiaryContainer)
        put("onTertiaryContainer", s.onTertiaryContainer)
        put("surface", s.surface)
        put("surfaceContainerLowest", s.surfaceContainerLowest)
        put("surfaceContainerLow", s.surfaceContainerLow)
        put("surfaceContainer", s.surfaceContainer)
        put("surfaceContainerHigh", s.surfaceContainerHigh)
        put("surfaceContainerHighest", s.surfaceContainerHighest)
        put("onSurface", s.onSurface)
        put("onSurfaceVariant", s.onSurfaceVariant)
        put("outline", s.outline)
        put("outlineVariant", s.outlineVariant)
        put("inverseSurface", s.inverseSurface)
        put("inverseOnSurface", s.inverseOnSurface)
        put("error", s.error)
        put("onError", s.onError)
    }

    fun buildStateJson(): JSONObject {
        val pos = Player.position
        val (bpmVal, bpmEst) = resolveLiveBpm(pos)
        val bpmObj = Player.currentBpm
        val lyr = Player.currentLyrics
        val wf = Player.currentWaveform
        val cur = Player.current

        return JSONObject().apply {
            put("version", version)
            put("os", System.getProperty("os.name", "Desktop"))
            put("current", cur?.let(::songToJson) ?: JSONObject.NULL)
            put("activeSetlistId", Player.activeSetlistId ?: "")
            put("isCrossfading", Player.isCrossfading)
            put("crossfadeProgress", Player.crossfadeProgress.toDouble())
            put("isTempoMatched", Player.isTempoMatched)
            val outSg = Player.outgoingSong
            outSg?.let { put("outgoingSong", songToJson(it)) }
            Player.outgoingBpm?.let { ob ->
                put("outgoingBpm", JSONObject().apply {
                    put("value", ob.bpm.toDouble())
                    put("isEst", ob.source.isLocal)
                    put("key", ob.key)
                    put("camelot", CamelotKey.toCamelot(ob.key))
                })
            }
            val outSeed = outSg?.thumb?.let { seedCache[it] } ?: adaptiveSeed ?: Prefs.seedColor
            val curSeed = cur?.thumb?.let { seedCache[it] } ?: adaptiveSeed ?: Prefs.seedColor
            put("outgoingSeed", outSeed)
            put("currentSeed", curSeed)
            put("state", Player.state.name)
            put("playing", Player.isPlaying)
            put("pos", pos)
            put("dur", Player.duration)
            put("buf", Player.bufferedFraction.toDouble())
            put("shuffle", Player.shuffle)
            put("repeat", Player.repeat.name)
            put("queueTitle", Player.queueTitle)
            put("queueIndex", Player.index)
            put("queue", JSONArray().apply { Player.queue.forEach { put(songToJson(it)) } })
            put("likedIds", JSONArray(Player.likedIds.toList()))
            put("relatedId", Player.currentRelatedId ?: "")
            put("error", Player.error ?: "")
            put("volume", Player.masterVolume.toDouble())
            put("outputName", Player.preferredOutputName ?: "")
            put("outputBackend", DesktopAudioOutputs.backendName())
            put("outputs", JSONArray(DesktopAudioOutputs.listOutputNames()))
            put("hasLocalLyrics", cur != null && LocalLyricsStore.has(cur.videoId))

            if (bpmVal != null) {
                put("bpm", JSONObject().apply {
                    put("value", bpmVal.toDouble())
                    put("isEst", bpmEst)
                    put("isLiveAudio", bpmObj?.hasDynamicTimeline != true && liveAudioBpm != null)
                    put("hasTimeline", bpmObj?.hasDynamicTimeline == true)
                    put("rangeSummary", bpmObj?.rangeSummary() ?: "")
                    put("key", bpmObj?.key ?: "")
                    put("camelot", bpmObj?.let { CamelotKey.toCamelot(it.key) } ?: "")
                    put("sourceLabel", bpmObj?.source?.label ?: "リアルタイム音声解析（ローカル）")
                    put("caution", if (bpmEst) BpmSource.LOCAL_CAUTION_NOTE else "")
                })
            }

            put("lyricsResolved", Player.lyricsResolved)
            if (lyr != null) {
                put("lyrics", JSONObject().apply {
                    put("synced", lyr.isSynced)
                    put("formatLabel", lyr.formatLabel)
                    put("plainText", lyr.plainText)
                    put("footer", lyr.footer)
                    put("subeanaStyle", lyr.subeanaStyle)
                    put("lines", JSONArray().apply {
                        lyr.lines.forEach { ln ->
                            put(JSONObject().put("s", ln.startMs).put("e", ln.endMs).put("t", ln.text))
                        }
                    })
                })
            }

            if (wf != null && wf.isNotEmpty()) {
                val arr = JSONArray()
                for (v in wf) arr.put((v * 1000f).roundToInt() / 1000.0)
                put("waveform", arr)
            }

            put("prefs", JSONObject().apply {
                put("app_theme", Prefs.appTheme)
                put("player_art_theme", Prefs.playerArtTheme)
                put("player_ctrl_theme", Prefs.playerCtrlTheme)
                put("theme_mode", Prefs.themeMode)
                put("seed", Prefs.seedColor)
                put("dyn_player", Prefs.dynamicPlayer)
                put("blur", Prefs.blur)
                put("seek_waveform", Prefs.seekWaveform)
                put("seek_waveform_pos", Prefs.seekWaveformPos)
                put("spectrum_enabled", Prefs.spectrumEnabled)
                put("spectrum_layout", Prefs.spectrumLayout)
                put("spectrum_motion_blur", Prefs.spectrumMotionBlur)
                put("spectrum_density", Prefs.spectrumDensity)
                put("spectrum_gap", Prefs.spectrumGap)
                put("spectrum_height", Prefs.spectrumHeight)
                put("spectrum_opacity", Prefs.spectrumOpacity)
                put("spectrum_smooth_pct", Prefs.spectrumSmoothPct)
                put("spectrum_advanced", Prefs.spectrumAdvanced)
                put("home_category_bg", Prefs.homeCategoryBg)
                put("speed_dial_rows", Prefs.speedDialRows)
                put("speed_dial_mask", Prefs.speedDialMask)
                put("dsee_enabled", Prefs.dseeEnabled)
                put("dsee_mode", Prefs.dseeMode)
                put("eq_enabled", Prefs.eqEnabled)
                put("eq_preset", Prefs.eqPreset)
                put("eq_custom_bands", Prefs.eqCustomBands)
                put("eq_curve_mode", Prefs.eqCurveMode)
                put("normalize_audio", Prefs.normalizeAudio)
                put("skip_outro_silence", Prefs.skipOutroSilence)
                put("seek_step_sec", Prefs.seekStepSec)
                put("local_media_enabled", Prefs.localMediaEnabled)
                put("service_mode", Prefs.serviceMode)
                put("single_service", Prefs.singleService)
                put("show_source_chip", Prefs.showSourceChip)
                put("lyrics_center_align", Prefs.lyricsCenterAlign)
                put("lyrics_font_size", Prefs.lyricsFontSize)
                put("dc_rpc", Prefs.discordRpc)
                put("dc_act_mode", Prefs.discordActivityMode)
                put("dc_act_name", Prefs.discordActivityName)
                put("dc_show_art", Prefs.discordShowArt)
                put("dc_show_title", Prefs.discordShowTitle)
                put("dc_show_artist", Prefs.discordShowArtist)
                put("dc_show_album", Prefs.discordShowAlbum)
                put("dc_show_ts", Prefs.discordShowTimestamps)
                put("dc_btn_ytm", Prefs.discordBtnYtm)
                put("dc_btn_sc", Prefs.discordBtnSc)
                put(KEY_AUTO_UPDATE_CHECK, Prefs.prefStore.getBoolean(KEY_AUTO_UPDATE_CHECK, true))
                put("stop_on_task_kill", Prefs.stopOnTaskKill)
                put("setup_done", Prefs.setupDone)
                put("last_app_version", Prefs.lastAppVersion)
                put(KEY_TAB_LABELS, Prefs.prefStore.getBoolean(KEY_TAB_LABELS, true))
                put(KEY_ALWAYS_COMPACT_DOCK, Prefs.prefStore.getBoolean(KEY_ALWAYS_COMPACT_DOCK, false))
                put(KEY_WM_MANAGED, Prefs.prefStore.getBoolean(KEY_WM_MANAGED, false))
                put(KEY_UI_SCALE_IDX, Prefs.prefStore.getInt(KEY_UI_SCALE_IDX, 1))
                put(KEY_UI_SCALE, resolveDesktopUiScale().toDouble())
                put(KEY_EV_FG_INVERT_DOTS, Prefs.prefStore.getBoolean(KEY_EV_FG_INVERT_DOTS, false))
                put(KEY_CONFIRM_CLOSE_PLAYING, Prefs.prefStore.getBoolean(KEY_CONFIRM_CLOSE_PLAYING, true))
                put(KEY_MOTION_BLUR, Prefs.prefStore.getBoolean(KEY_MOTION_BLUR, true))
            })

            put("eqBuiltins", JSONArray().apply {
                EqPresets.ALL.forEach { pr ->
                    put(JSONObject().put("id", pr.id).put("name", pr.name).put("color", pr.cardColor)
                        .put("bands", JSONArray().apply { pr.bands.forEach { put(it.toDouble()) } }))
                }
            })
            put("eqCustoms", JSONArray().apply {
                CustomEqStore.list().forEach { e ->
                    put(JSONObject().put("id", e.id).put("name", e.name).put("colorIdx", e.colorIdx)
                        .put("color", EqPresets.customColor(e.colorIdx))
                        .put("bands", JSONArray().apply { EqPresets.parseBands(e.bandsRaw).forEach { put(it.toDouble()) } }))
                }
            })

            put("auth", JSONObject().apply {
                put("ytmLoggedIn", Prefs.loggedIn)
                put("ytmName", Prefs.ytName)
                put("ytmHandle", Prefs.ytHandle)
                put("ytmPhoto", Prefs.ytPhoto)
                put("ytmStarting", authYtmStarting)
                put("ytmPendingCode", authYtmCode ?: "")
                put("ytmPendingUrl", authYtmUrl ?: "")
                put("ytmError", authYtmError ?: "")
                put("ytmAccounts", JSONArray().apply {
                    Accounts.savedAccounts().forEach { a ->
                        put(JSONObject().put("id", a.id).put("name", a.name).put("handle", a.handle).put("photo", a.photo))
                    }
                })
                put("scLoggedIn", Prefs.scLoggedIn)
                put("scName", Prefs.scName)
                put("scAvatar", Prefs.scAvatar)
                put("scPending", authScPending)
                put("scStatus", authScStatus ?: "")
                put("scError", authScError ?: "")
            })

            put("discord", JSONObject().put("status", DesktopDiscordIpc.status).put("active", DesktopDiscordIpc.isActive))
            put("watchedDirs", JSONArray(DesktopLocalLibrary.watchedDirectories().map { it.absolutePath }))
            put("coreScheme", schemeToJson(buildCoreScheme(), appThemeId = Prefs.appTheme))
            put(
                "playerScheme",
                schemeToJson(
                    buildPlayerScheme(),
                    appThemeId = AppTheme.MATERIAL,
                    artThemeId = Prefs.playerArtTheme,
                    ctrlThemeId = Prefs.playerCtrlTheme,
                ),
            )
            lastUpdateJson?.let { put("update", it) }
        }
    }

    private fun updateResultToJson(r: GitHubUpdater.UpdateResult): JSONObject = when (r) {
        is GitHubUpdater.UpdateResult.Available -> JSONObject()
            .put("status", "available")
            .put("tag", r.tag)
            .put("name", r.title)
            .put("notes", r.notes)
            .put("htmlUrl", r.htmlUrl)
            .put("assetUrl", r.apkUrl ?: "")
            .put("assetName", r.apkName ?: "")
            .put("assetSizeBytes", r.apkSizeBytes)
        is GitHubUpdater.UpdateResult.UpToDate -> JSONObject().put("status", "up_to_date").put("latest", r.latestVersion)
        is GitHubUpdater.UpdateResult.NoReleases -> JSONObject().put("status", "up_to_date").put("latest", version)
        is GitHubUpdater.UpdateResult.RateLimited -> JSONObject().put("status", "failed").put("error", "GitHub API レート制限中")
        is GitHubUpdater.UpdateResult.Failed -> JSONObject().put("status", "failed").put("error", r.reason)
    }

    private fun songToJson(s: Song): JSONObject = s.toJson().apply {
        put("artistText", s.artistText)
        put("sourceChip", TrackSource.listChipLabel(s))
        put("playerChip", TrackSource.playerChipLabel(s))
        put("extra", s.extra)
    }

    private fun songFromJson(o: JSONObject): Song = Song.fromJson(o).copy(extra = o.optString("extra", ""))

    private fun itemToJson(it: Item): JSONObject = when (it) {
        is Song -> songToJson(it).put("kind", "song")
        is Album -> JSONObject().put("kind", "album").put("browseId", it.browseId).put("title", it.title)
            .put("subtitle", it.subtitle).put("thumb", it.thumb ?: "").put("year", it.year ?: "")
        is Playlist -> JSONObject().put("kind", "playlist").put("browseId", it.browseId).put("title", it.title)
            .put("subtitle", it.subtitle).put("thumb", it.thumb ?: "").put("isMix", it.isMix)
        is Artist -> JSONObject().put("kind", "artist").put("browseId", it.browseId).put("title", it.title)
            .put("subtitle", it.subtitle).put("thumb", it.thumb ?: "")
        is Category -> JSONObject().put("kind", "category").put("browseId", it.browseId).put("params", it.params ?: "")
            .put("title", it.title).put("color", it.color)
    }

    private fun shelfToJson(sh: Shelf): JSONObject = JSONObject().apply {
        put("title", sh.title)
        put("strapline", sh.strapline ?: "")
        put("isSongList", sh.isSongList)
        put("listStyle", sh.listStyle)
        put("items", JSONArray().apply { sh.items.forEach { put(itemToJson(it)) } })
    }

    private fun fetchArtworkBytes(url: String, sizePx: Int): ByteArray? {
        if (url.startsWith(LocalTrackMeta.ART_SCHEME)) {
            return DesktopLocalLibrary.loadArtworkBytes(url)
        }
        val resolved = ImageUrls.sized(url, sizePx)
        val f = File(artDiskDir, "${md5(resolved)}.img")
        if (f.isFile && f.length() > 128L) {
            try { return f.readBytes() } catch (_: Throwable) { }
        }
        return try {
            val req = Request.Builder().url(resolved).header("User-Agent", Http.desktopUA).build()
            artHttpClient.newCall(req).execute().use { r ->
                if (!r.isSuccessful) null
                else r.body()?.bytes()?.takeIf { it.isNotEmpty() }?.also { data ->
                    // Atomic temp+move write prevents truncated/corrupted cache files under concurrent loads!
                    try {
                        val tmp = File(artDiskDir, "${f.name}.${Thread.currentThread().id}.tmp")
                        tmp.writeBytes(data)
                        java.nio.file.Files.move(
                            tmp.toPath(),
                            f.toPath(),
                            java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                        )
                        scheduleArtCachePrune()
                    } catch (_: Throwable) { }
                }
            }
        } catch (_: Throwable) { null }
    }

    /** Caps disk artwork cache to 120 MB / 500 entries (LRU by lastModified). */
    private fun scheduleArtCachePrune() {
        if (!artPruneQueued.compareAndSet(false, true)) return
        SonivaRuntime.io.execute {
            try {
                val files = artDiskDir.listFiles { f -> f.isFile && f.name.endsWith(".img") } ?: return@execute
                var total = files.sumOf { it.length() }
                if (files.size <= 500 && total <= 120L * 1024 * 1024) return@execute
                files.sortBy { it.lastModified() }
                var count = files.size
                for (f in files) {
                    if (count <= 400 && total <= 96L * 1024 * 1024) break
                    val len = f.length()
                    if (f.delete()) {
                        total -= len
                        count--
                    }
                }
            } catch (_: Throwable) {
            } finally {
                artPruneQueued.set(false)
            }
        }
    }

    private fun extractSeedHeadless(bytes: ByteArray): Int? {
        return try {
            val img = ImageIO.read(ByteArrayInputStream(bytes)) ?: return null
            val w = img.width; val h = img.height
            if (w <= 0 || h <= 0) return null
            val sz = 24
            val sq = min(w, h)
            val sx0 = (w - sq) / 2; val sy0 = (h - sq) / 2
            val px = IntArray(sz * sz)
            for (y in 0 until sz) {
                val sy = sy0 + (y * sq) / sz
                for (x in 0 until sz) {
                    val sx = sx0 + (x * sq) / sz
                    px[y * sz + x] = img.getRGB(sx.coerceIn(0, w - 1), sy.coerceIn(0, h - 1))
                }
            }
            val res = ColorMath.seedFromPixels(px)
            img.flush()
            res
        } catch (_: Throwable) { null }
    }

    private fun probeOsDarkModeAsync() {
        if (systemDarkProbed) return
        systemDarkProbed = true
        SonivaRuntime.io.execute {
            val os = System.getProperty("os.name", "").lowercase()
            val detected = try {
                when {
                    "win" in os -> {
                        val out = DesktopMediaProbe.runBoundedProcess(
                            listOf("reg", "query", "HKCU\\Software\\Microsoft\\Windows\\CurrentVersion\\Themes\\Personalize", "/v", "AppsUseLightTheme"),
                            timeoutMs = 2_000L,
                            maxBytes = 8192,
                        )?.toString(Charsets.UTF_8).orEmpty()
                        !out.contains("0x1")
                    }
                    "mac" in os -> {
                        val out = DesktopMediaProbe.runBoundedProcess(
                            listOf("defaults", "read", "-g", "AppleInterfaceStyle"),
                            timeoutMs = 2_000L,
                            maxBytes = 4096,
                        )?.toString(Charsets.UTF_8).orEmpty()
                        out.contains("Dark", ignoreCase = true)
                    }
                    else -> {
                        val gtk = System.getenv("GTK_THEME").orEmpty()
                        if (gtk.isNotEmpty()) gtk.contains("dark", ignoreCase = true) else true
                    }
                }
            } catch (_: Throwable) { true }
            if (detected != systemDarkCached) {
                systemDarkCached = detected
                broadcastStateAsync()
            }
        }
    }

    private fun sendJson(ex: HttpExchange, code: Int, json: JSONObject) {
        val bytes = json.toString().toByteArray(Charsets.UTF_8)
        ex.responseHeaders.set("Content-Type", "application/json; charset=utf-8")
        ex.sendResponseHeaders(code, bytes.size.toLong())
        ex.responseBody.use { it.write(bytes) }
    }

    private fun parseQuery(raw: String?): Map<String, String> {
        if (raw.isNullOrEmpty()) return emptyMap()
        val out = LinkedHashMap<String, String>()
        for (pair in raw.split('&')) {
            val eq = pair.indexOf('=')
            if (eq > 0) {
                val k = URLDecoder.decode(pair.substring(0, eq), "UTF-8")
                val v = URLDecoder.decode(pair.substring(eq + 1), "UTF-8")
                out[k] = v
            }
        }
        return out
    }

    private fun md5(s: String): String =
        MessageDigest.getInstance("MD5").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }
}
