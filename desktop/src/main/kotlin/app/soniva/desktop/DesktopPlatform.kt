package app.soniva.desktop

import app.soniva.AppTheme
import app.soniva.DiscordPlaybackSnapshot
import app.soniva.PlatformBridge
import app.soniva.PrefStore
import app.soniva.Prefs
import app.soniva.SonivaRuntime
import app.soniva.model.SetlistStore
import app.soniva.model.Song
import app.soniva.net.BpmProvider
import app.soniva.net.Http
import app.soniva.net.LocalLyricsStore
import app.soniva.net.LyricsResult
import app.soniva.player.CustomEqStore
import app.soniva.player.Player
import app.soniva.player.WaveformProvider
import app.soniva.ui.Ticker
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import javax.swing.SwingUtilities
import javax.swing.Timer

/** Cross-platform OS-standard config/data & cache directories (Windows / macOS / Linux). */
object DesktopPaths {
    private val os: String get() = System.getProperty("os.name", "").lowercase()
    private val home: File get() = File(System.getProperty("user.home", "."))

    fun filesDir(): File {
        val dir = when {
            "win" in os -> {
                val appData = System.getenv("APPDATA")?.takeIf { it.isNotBlank() }
                if (appData != null) File(appData, "Soniva") else File(home, "AppData/Roaming/Soniva")
            }
            "mac" in os -> File(home, "Library/Application Support/Soniva")
            else -> {
                val xdg = System.getenv("XDG_CONFIG_HOME")?.takeIf { it.isNotBlank() }
                if (xdg != null) File(xdg, "soniva") else File(home, ".config/soniva")
            }
        }
        dir.mkdirs()
        return dir
    }

    fun cacheDir(): File {
        val dir = when {
            "win" in os -> {
                val localApp = System.getenv("LOCALAPPDATA")?.takeIf { it.isNotBlank() }
                if (localApp != null) File(localApp, "Soniva/Cache") else File(home, "AppData/Local/Soniva/Cache")
            }
            "mac" in os -> File(home, "Library/Caches/Soniva")
            else -> {
                val xdg = System.getenv("XDG_CACHE_HOME")?.takeIf { it.isNotBlank() }
                if (xdg != null) File(xdg, "soniva") else File(home, ".cache/soniva")
            }
        }
        dir.mkdirs()
        return dir
    }
}

/**
 * Typed JSON file-backed [PrefStore] for Desktop with atomic writes and owner-only (0600) POSIX permissions.
 * Keeps keys separated by type (s/i/l/f/b) so types round-trip faithfully like Android SharedPreferences.
 */
class FilePrefStore(private val file: File) : PrefStore {
    private val strMap = ConcurrentHashMap<String, String>()
    private val intMap = ConcurrentHashMap<String, Int>()
    private val longMap = ConcurrentHashMap<String, Long>()
    private val floatMap = ConcurrentHashMap<String, Float>()
    private val boolMap = ConcurrentHashMap<String, Boolean>()

    private val ioLock = Any()
    private val writer = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "soniva-prefs").apply { isDaemon = true }
    }
    @Volatile private var pendingFlush: ScheduledFuture<*>? = null

    init {
        load()
    }

    private fun load() {
        if (!file.isFile) return
        try {
            val root = JSONObject(file.readText(Charsets.UTF_8))
            root.optJSONObject("s")?.let { o -> o.keys().forEachRemaining { k -> strMap[k] = o.optString(k, "") } }
            root.optJSONObject("i")?.let { o -> o.keys().forEachRemaining { k -> intMap[k] = o.optInt(k, 0) } }
            root.optJSONObject("l")?.let { o -> o.keys().forEachRemaining { k -> longMap[k] = o.optLong(k, 0L) } }
            root.optJSONObject("f")?.let { o -> o.keys().forEachRemaining { k -> floatMap[k] = o.optDouble(k, 0.0).toFloat() } }
            root.optJSONObject("b")?.let { o -> o.keys().forEachRemaining { k -> boolMap[k] = o.optBoolean(k, false) } }
        } catch (t: Throwable) {
            System.err.println("[FilePrefStore] failed to load ${file.path}: ${t.message}")
        }
    }

    private fun scheduleFlush() {
        synchronized(ioLock) {
            pendingFlush?.cancel(false)
            pendingFlush = writer.schedule({ flushSync() }, 250L, TimeUnit.MILLISECONDS)
        }
    }

    fun flushSync() {
        synchronized(ioLock) {
            pendingFlush?.cancel(false)
            pendingFlush = null
            try {
                file.parentFile?.mkdirs()
                val root = JSONObject()
                root.put("s", JSONObject().apply { strMap.forEach { (k, v) -> put(k, v) } })
                root.put("i", JSONObject().apply { intMap.forEach { (k, v) -> put(k, v) } })
                root.put("l", JSONObject().apply { longMap.forEach { (k, v) -> put(k, v) } })
                root.put("f", JSONObject().apply { floatMap.forEach { (k, v) -> put(k, v.toDouble()) } })
                root.put("b", JSONObject().apply { boolMap.forEach { (k, v) -> put(k, v) } })
                val tmp = File(file.parentFile, "${file.name}.tmp")
                tmp.writeText(root.toString(), Charsets.UTF_8)
                try {
                    Files.setPosixFilePermissions(tmp.toPath(), PosixFilePermissions.fromString("rw-------"))
                } catch (_: UnsupportedOperationException) {
                    // Windows ACLs already scope %APPDATA% to the current user account
                } catch (_: Throwable) { }
                if (!tmp.renameTo(file)) {
                    file.writeText(root.toString(), Charsets.UTF_8)
                    tmp.delete()
                }
            } catch (t: Throwable) {
                System.err.println("[FilePrefStore] failed to save ${file.path}: ${t.message}")
            }
        }
    }

    override fun getString(key: String, default: String): String = strMap[key] ?: default
    override fun getInt(key: String, default: Int): Int = intMap[key] ?: default
    override fun getLong(key: String, default: Long): Long = longMap[key] ?: default
    override fun getFloat(key: String, default: Float): Float = floatMap[key] ?: default
    override fun getBoolean(key: String, default: Boolean): Boolean = boolMap[key] ?: default
    override fun contains(key: String): Boolean =
        strMap.containsKey(key) || intMap.containsKey(key) || longMap.containsKey(key) ||
            floatMap.containsKey(key) || boolMap.containsKey(key)

    override fun putString(key: String, value: String) { strMap[key] = value; scheduleFlush() }
    override fun putInt(key: String, value: Int) { intMap[key] = value; scheduleFlush() }
    override fun putLong(key: String, value: Long) { longMap[key] = value; scheduleFlush() }
    override fun putFloat(key: String, value: Float) { floatMap[key] = value; scheduleFlush() }
    override fun putBoolean(key: String, value: Boolean) { boolMap[key] = value; scheduleFlush() }
    override fun remove(key: String) {
        strMap.remove(key); intMap.remove(key); longMap.remove(key); floatMap.remove(key); boolMap.remove(key)
        scheduleFlush()
    }
}

class DesktopPlatformBridge(
    override val filesDir: File,
    override val cacheDir: File,
    private val headless: Boolean = false,
) : PlatformBridge {
    override val deviceInfo: String
        get() = "${System.getProperty("os.name", "Desktop")} ${System.getProperty("os.version", "")}; ${System.getProperty("os.arch", "")}".trim()

    override fun runOnUi(r: () -> Unit) {
        if (headless || SwingUtilities.isEventDispatchThread()) r()
        else SwingUtilities.invokeLater(r)
    }

    override fun log(level: Char, tag: String, msg: String, t: Throwable?) {
        if (level == 'w' || level == 'e') {
            System.err.println("[$level/$tag] $msg" + (t?.let { " (${it.javaClass.simpleName}: ${it.message})" } ?: ""))
        }
    }

    override fun localSidecarLyrics(song: Song): LyricsResult? = DesktopLocalLibrary.loadSidecarLyrics(song)
    override fun localCachedOnlineArtUrl(videoId: String): String? = DesktopLocalLibrary.cachedOnlineArtUrl(videoId)
    override fun analyzeLocalBpm(file: File, durationMs: Long): Float? = DesktopMediaProbe.analyzeLocalBpm(file, durationMs)
    override fun extractLocalWaveform(file: File, durationMs: Long, bins: Int): FloatArray? =
        DesktopMediaProbe.extractWaveform(file, durationMs, bins)

    override fun discordPlaybackSnapshot(): DiscordPlaybackSnapshot =
        DiscordPlaybackSnapshot(Player.current, Player.state, Player.position, Player.duration)
}

object DesktopTicker {
    @Volatile private var pending: (() -> Unit)? = null
    private val timer = Timer(16) {
        val r = pending
        pending = null
        if (r != null) r()
    }.apply { isRepeats = false }

    fun install(headless: Boolean) {
        if (headless) return
        Ticker.frameScheduler = { step ->
            pending = step
            if (SwingUtilities.isEventDispatchThread()) {
                timer.restart()
            } else {
                SwingUtilities.invokeLater { timer.restart() }
            }
        }
    }
}

object DesktopBootstrap {
    @Volatile private var initialized = false
    @Volatile private var servicesReady = false
    private val servicesLatch = java.util.concurrent.CountDownLatch(1)
    private var prefStore: FilePrefStore? = null

    /** Applies PC-specific dark monochrome Graphite + purple accent defaults on a fresh desktop profile. */
    fun ensureDesktopThemeDefaults(store: PrefStore) {
        if (!store.contains("app_theme")) {
            store.putInt("app_theme", AppTheme.GRAPHITE)
        }
        if (!store.contains("theme_mode")) {
            store.putInt("theme_mode", 2) // Dark
        }
        if (!store.contains("seed")) {
            store.putInt("seed", 0xFF6750A4.toInt()) // Soniva signature purple accent
        }
        if (!store.contains("dyn_player")) {
            // Keep default dark monochrome Graphite + purple palette stable unless user enables dynamic artwork colors
            store.putBoolean("dyn_player", false)
        }
    }

    @Synchronized
    fun init(
        filesDir: File = DesktopPaths.filesDir(),
        cacheDir: File = DesktopPaths.cacheDir(),
        headless: Boolean = false,
        asyncServices: Boolean = false,
        onMonochromeChanged: ((Boolean) -> Unit)? = null,
    ) {
        if (initialized) {
            if (!asyncServices) awaitServicesReady()
            return
        }
        val store = FilePrefStore(File(filesDir, "prefs.json"))
        ensureDesktopThemeDefaults(store)
        prefStore = store
        SonivaRuntime.init(DesktopPlatformBridge(filesDir, cacheDir, headless), store)
        DesktopTicker.install(headless)
        Player.installHost(DesktopPlayerHost(DesktopMasterMixer.shared, onMonochromeChanged))

        val initServices = Runnable {
            try {
                CustomEqStore.initAndSyncActive()
                LocalLyricsStore.initDir(File(filesDir, "local_lrc"))
                BpmProvider.init(filesDir)
                WaveformProvider.init(filesDir)
                SetlistStore.init(filesDir)
                Http.init(cacheDir)
                if (!headless) DesktopWinWmControl.warmUpAsync()
            } finally {
                servicesReady = true
                servicesLatch.countDown()
            }
        }

        if (asyncServices && !headless) {
            SonivaRuntime.io.execute(initServices)
        } else {
            initServices.run()
        }

        Runtime.getRuntime().addShutdownHook(Thread {
            try { Player.stop() } catch (_: Throwable) { }
            try { DesktopDiscordIpc.disconnect() } catch (_: Throwable) { }
            try { DesktopMasterMixer.shared.shutdown() } catch (_: Throwable) { }
            try { store.flushSync() } catch (_: Throwable) { }
        })
        initialized = true
    }

    fun awaitServicesReady(timeoutMs: Long = 5000L) {
        if (servicesReady) return
        try { servicesLatch.await(timeoutMs, TimeUnit.MILLISECONDS) } catch (_: Throwable) { }
    }

    fun flushPrefs() { prefStore?.flushSync() }
}

/**
 * Windows native HWND style & DWM corner switcher:
 *  - Preserves Windows Taskbar & Alt+Tab icon at all times (`WS_EX_APPWINDOW` without `WS_EX_TOOLWINDOW`).
 *  - Toggles tiling-WM management (`WS_THICKFRAME`) and applies Win11 hardware DWM rounded corners (`DWMWCP_ROUND`).
 */
object DesktopWinWmControl {
    @Volatile private var extracted: String? = null

    val isWindows: Boolean
        get() = System.getProperty("os.name", "").lowercase().contains("win")

    fun warmUpAsync() {
        if (!isWindows || extracted != null) return
        SonivaRuntime.io.execute { helperPath() }
    }

    private fun helperPath(): String? {
        if (!isWindows) return null
        extracted?.let { if (File(it).isFile) return it }
        val res = DesktopWinWmControl::class.java.classLoader.getResourceAsStream("bin/soniva-win-wm.exe") ?: return null
        return try {
            val out = File(SonivaRuntime.cacheDir, "bin/soniva-win-wm.exe")
            out.parentFile?.mkdirs()
            val bytes = res.use { it.readBytes() }
            if (!out.isFile || out.length() != bytes.size.toLong()) out.writeBytes(bytes)
            extracted = out.absolutePath
            extracted
        } catch (_: Throwable) { null }
    }

    fun applyAsync(
        hwnd: Long,
        wmManaged: Boolean,
        logicalW: Int = 1360,
        logicalH: Int = 840,
        maximized: Boolean = false,
        recenter: Boolean = false,
    ) {
        if (!isWindows || hwnd == 0L) return
        SonivaRuntime.io.execute {
            val exe = helperPath() ?: return@execute
            try {
                ProcessBuilder(
                    exe,
                    hwnd.toString(),
                    if (wmManaged) "1" else "0",
                    logicalW.toString(),
                    logicalH.toString(),
                    if (maximized) "1" else "0",
                    if (recenter) "1" else "0",
                ).start().waitFor(1200, TimeUnit.MILLISECONDS)
            } catch (_: Throwable) { }
        }
    }
}
