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

    /** Applies PC-specific dark monochrome Graphite + dynamic artwork accent + highest stream quality defaults. */
    fun ensureDesktopThemeDefaults(store: PrefStore) {
        if (!store.contains("app_theme")) {
            store.putInt("app_theme", AppTheme.GRAPHITE)
        }
        if (!store.contains("theme_mode")) {
            store.putInt("theme_mode", 2) // Dark
        }
        if (!store.contains("seed")) {
            store.putInt("seed", 0xFF6750A4.toInt()) // Soniva signature purple fallback accent
        }
        if (!store.contains("dyn_player")) {
            // Default to artwork-based dynamic accent color (falls back to signature purple when no track art is active)
            store.putBoolean("dyn_player", true)
        }
        // PC edition always enforces highest stream quality & direct high-bitrate Opus/AAC stream mode
        store.putBoolean("low_quality", false)
        store.putInt("stream_mode", 1)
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
            try { DesktopWinWmControl.shutdown() } catch (_: Throwable) { }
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

/** Pure bitmask helper mirroring D:\MverseXR's tiling-WM exemption style flags (unit-tested on JVM). */
object DesktopWinWmStyleMath {
    const val WS_CAPTION = 0x00C00000
    const val WS_BORDER = 0x00800000
    const val WS_DLGFRAME = 0x00400000
    const val WS_THICKFRAME = 0x00040000
    const val WS_MAXIMIZEBOX = 0x00010000
    const val WS_MINIMIZEBOX = 0x00020000
    const val WS_SYSMENU = 0x00080000
    const val WS_CLIPCHILDREN = 0x02000000
    const val WS_CLIPSIBLINGS = 0x04000000
    const val WS_POPUP = 0x80000000.toInt()

    const val WS_EX_DLGMODALFRAME = 0x00000001
    const val WS_EX_TOOLWINDOW = 0x00000080
    const val WS_EX_WINDOWEDGE = 0x00000100
    const val WS_EX_CLIENTEDGE = 0x00000200
    const val WS_EX_APPWINDOW = 0x00040000

    fun computeWmExemptStyles(style: Int, exStyle: Int): Pair<Int, Int> {
        val clearStyle = WS_CAPTION or WS_THICKFRAME or WS_MAXIMIZEBOX or WS_BORDER or WS_DLGFRAME
        val addStyle = WS_POPUP or WS_MINIMIZEBOX or WS_SYSMENU or WS_CLIPCHILDREN or WS_CLIPSIBLINGS
        val clearEx = WS_EX_TOOLWINDOW or WS_EX_WINDOWEDGE or WS_EX_CLIENTEDGE or WS_EX_DLGMODALFRAME
        val nextStyle = (style and clearStyle.inv()) or addStyle
        val nextEx = (exStyle and clearEx.inv()) or WS_EX_APPWINDOW
        return nextStyle to nextEx
    }
}

/**
 * Windows native HWND guardian & window-transition daemon bridge (`soniva-win-wm.exe --daemon`):
 *  - Holds a live hidden `STATIC` `WS_POPUP` owner HWND (`GWLP_HWNDPARENT`) when `wmManaged == false`
 *    so GlazeWM / komorebi / FancyZones skip Soniva 100%, while `WS_EX_APPWINDOW` preserves the Taskbar button.
 *  - Drives smooth native Win32 Minimize, Restore, Maximize/Unmaximize, and Close animations.
 */
object DesktopWinWmControl {
    @Volatile private var extracted: String? = null
    private val procLock = Any()
    private var daemonProc: Process? = null
    private var daemonWriter: java.io.BufferedWriter? = null
    private var daemonHwnd: Long = 0L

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

    private fun ensureDaemonLocked(hwnd: Long, wmManaged: Boolean, logicalW: Int, logicalH: Int): java.io.BufferedWriter? {
        val cur = daemonProc
        if (cur != null && cur.isAlive && daemonHwnd == hwnd && daemonWriter != null) {
            return daemonWriter
        }
        try { daemonProc?.destroyForcibly() } catch (_: Throwable) { }
        daemonProc = null
        daemonWriter = null
        val exe = helperPath() ?: return null
        val pid = ProcessHandle.current().pid()
        return try {
            val p = ProcessBuilder(
                exe,
                "--daemon",
                pid.toString(),
                hwnd.toString(),
                if (wmManaged) "1" else "0",
                logicalW.toString(),
                logicalH.toString(),
            ).start()
            val w = p.outputStream.bufferedWriter(Charsets.UTF_8)
            daemonProc = p
            daemonWriter = w
            daemonHwnd = hwnd
            w
        } catch (_: Throwable) {
            null
        }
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
            synchronized(procLock) {
                val existed = daemonProc?.isAlive == true && daemonHwnd == hwnd
                val w = ensureDaemonLocked(hwnd, wmManaged, logicalW, logicalH) ?: return@execute
                if (existed || recenter || maximized) {
                    try {
                        w.write("MODE ${if (wmManaged) 1 else 0} ${if (maximized) 1 else 0} ${if (recenter) 1 else 0} $logicalW $logicalH\n")
                        w.flush()
                    } catch (_: Throwable) { }
                }
            }
        }
    }

    fun animateMinimizeAsync(hwnd: Long, onFallback: () -> Unit) {
        if (!isWindows || hwnd == 0L) {
            onFallback()
            return
        }
        SonivaRuntime.io.execute {
            var sent = false
            synchronized(procLock) {
                val w = ensureDaemonLocked(hwnd, false, 1360, 840)
                if (w != null) {
                    try {
                        w.write("MINIMIZE\n")
                        w.flush()
                        sent = true
                    } catch (_: Throwable) { }
                }
            }
            if (!sent) SonivaRuntime.ui(onFallback)
        }
    }

    fun animateBoundsAsync(hwnd: Long, x: Int, y: Int, width: Int, height: Int, maximized: Boolean, onDoneUi: () -> Unit) {
        if (!isWindows || hwnd == 0L) {
            onDoneUi()
            return
        }
        SonivaRuntime.io.execute {
            synchronized(procLock) {
                val w = ensureDaemonLocked(hwnd, false, 1360, 840)
                if (w != null) {
                    try {
                        w.write("BOUNDS $x $y $width $height ${if (maximized) 1 else 0}\n")
                        w.flush()
                    } catch (_: Throwable) { }
                }
            }
            Thread.sleep(150L)
            SonivaRuntime.ui(onDoneUi)
        }
    }

    fun animateCloseAndWait(hwnd: Long) {
        if (!isWindows || hwnd == 0L) return
        synchronized(procLock) {
            val p = daemonProc
            val w = daemonWriter
            if (p != null && p.isAlive && w != null) {
                try {
                    w.write("CLOSE\n")
                    w.flush()
                    p.waitFor(180, TimeUnit.MILLISECONDS)
                } catch (_: Throwable) { }
            }
        }
    }

    fun shutdown() {
        synchronized(procLock) {
            try {
                daemonWriter?.write("QUIT\n")
                daemonWriter?.flush()
            } catch (_: Throwable) { }
            try { daemonProc?.destroyForcibly() } catch (_: Throwable) { }
            daemonProc = null
            daemonWriter = null
        }
    }
}
