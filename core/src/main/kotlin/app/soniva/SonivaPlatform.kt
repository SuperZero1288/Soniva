package app.soniva

import app.soniva.model.Song
import app.soniva.net.BpmMath
import app.soniva.net.LyricsResult
import app.soniva.player.PState
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/** Platform-neutral key-value preference store (SharedPreferences on Android, file-backed on Desktop). */
interface PrefStore {
    fun getString(key: String, default: String): String
    fun getInt(key: String, default: Int): Int
    fun getLong(key: String, default: Long): Long
    fun getFloat(key: String, default: Float): Float
    fun getBoolean(key: String, default: Boolean): Boolean
    fun contains(key: String): Boolean
    fun putString(key: String, value: String)
    fun putInt(key: String, value: Int)
    fun putLong(key: String, value: Long)
    fun putFloat(key: String, value: Float)
    fun putBoolean(key: String, value: Boolean)
    fun remove(key: String)
}

/** Thread-safe in-memory [PrefStore] used as safe fallback and for JVM unit tests. */
class MemoryPrefStore : PrefStore {
    private val map = ConcurrentHashMap<String, Any>()
    override fun getString(key: String, default: String): String = map[key] as? String ?: default
    override fun getInt(key: String, default: Int): Int = (map[key] as? Number)?.toInt() ?: default
    override fun getLong(key: String, default: Long): Long = (map[key] as? Number)?.toLong() ?: default
    override fun getFloat(key: String, default: Float): Float = (map[key] as? Number)?.toFloat() ?: default
    override fun getBoolean(key: String, default: Boolean): Boolean = map[key] as? Boolean ?: default
    override fun contains(key: String): Boolean = map.containsKey(key)
    override fun putString(key: String, value: String) { map[key] = value }
    override fun putInt(key: String, value: Int) { map[key] = value }
    override fun putLong(key: String, value: Long) { map[key] = value }
    override fun putFloat(key: String, value: Float) { map[key] = value }
    override fun putBoolean(key: String, value: Boolean) { map[key] = value }
    override fun remove(key: String) { map.remove(key) }
}

data class DiscordPlaybackSnapshot(
    val song: Song?,
    val state: PState,
    val positionMs: Long,
    val durationMs: Long,
)

/** Thin OS bridge implemented once by :app (Android) and once by :desktop (Windows / macOS / Linux). */
interface PlatformBridge {
    val cacheDir: File
    val filesDir: File
    val deviceInfo: String
    val sdkInt: Int get() = 37
    val lowMemoryDevice: Boolean get() = false

    fun runOnUi(r: () -> Unit)
    fun log(level: Char, tag: String, msg: String, t: Throwable? = null)
    fun isMeteredNetwork(): Boolean = false
    fun clearWebCookies() {}
    fun localSidecarLyrics(song: Song): LyricsResult? = null
    fun localCachedOnlineArtUrl(videoId: String): String? = null
    fun analyzeLocalBpm(file: File, durationMs: Long): Float? = null
    fun extractLocalWaveform(file: File, durationMs: Long, bins: Int): FloatArray? = null
    fun discordPlaybackSnapshot(): DiscordPlaybackSnapshot? = null

    /** Default pure-JVM parser for arcade-songs JSON; Android overrides with streaming JsonReader for API 14 RAM safety. */
    fun parseArcadeSongsStream(input: InputStream, game: String, out: MutableMap<String, Pair<Float, String>>) {
        val text = input.readBytes().toString(Charsets.UTF_8)
        val songs = JSONObject(text).optJSONArray("songs") ?: return
        for (i in 0 until songs.length()) {
            val o = songs.optJSONObject(i) ?: continue
            val t = o.optString("title", "")
            val bpm = o.optDouble("bpm", 0.0).toFloat()
            if (t.isNotEmpty() && bpm in 40f..320f) {
                val k = BpmMath.normalizeKey(t)
                if (k.length >= 2 && !out.containsKey(k)) out[k] = bpm to game
            }
        }
    }

    /** Default pure-JVM parser for Taiko Wiki /api/v1/song/all; Android overrides with streaming JsonReader. */
    fun parseTaikoSongsStream(input: InputStream, out: MutableMap<String, Pair<Float, String>>) {
        val text = input.readBytes().toString(Charsets.UTF_8)
        val arr = JSONArray(text)
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val t = o.optString("title", "")
            val bpmMax = o.optJSONObject("bpm")?.optDouble("max", 0.0)?.toFloat() ?: 0f
            if (t.isNotEmpty() && bpmMax in 40f..320f) {
                val k = BpmMath.normalizeKey(t)
                if (k.length >= 2 && !out.containsKey(k)) out[k] = bpmMax to "太鼓"
            }
        }
    }
}

private object DefaultPlatformBridge : PlatformBridge {
    override val cacheDir: File by lazy {
        File(System.getProperty("java.io.tmpdir", "."), "soniva-cache").apply { mkdirs() }
    }
    override val filesDir: File by lazy {
        File(System.getProperty("java.io.tmpdir", "."), "soniva-files").apply { mkdirs() }
    }
    override val deviceInfo: String
        get() = "${System.getProperty("os.name", "JVM")} ${System.getProperty("os.version", "")}".trim()

    override fun runOnUi(r: () -> Unit) { r() }
    override fun log(level: Char, tag: String, msg: String, t: Throwable?) {
        if (level == 'w' || level == 'e') {
            System.err.println("[$level/$tag] $msg" + (t?.let { " (${it.javaClass.simpleName}: ${it.message})" } ?: ""))
        }
    }
}

/** Shared JVM runtime pools, logging, and platform bridge used across :core, :app, and :desktop. */
object SonivaRuntime {
    @Volatile var platform: PlatformBridge = DefaultPlatformBridge
        private set

    val io: ExecutorService by lazy {
        Executors.newFixedThreadPool(if (platform.lowMemoryDevice) 4 else 6) { r ->
            Thread(r, "soniva-io").apply { isDaemon = true }
        }
    }

    /** Dedicated non-starvable executor strictly for starting/releasing audio playback so slow lyrics/blur/API tasks never stall audio. */
    val playIo: ExecutorService by lazy {
        Executors.newCachedThreadPool { r ->
            Thread(r, "soniva-play-io").apply { isDaemon = true; priority = Thread.NORM_PRIORITY + 1 }
        }
    }

    /** Single low-priority queue for background analyzers (OutroScan / LocalBPM / Waveform) so decoders never contend with playback. */
    val mediaScanIo: ExecutorService by lazy {
        Executors.newSingleThreadExecutor { r ->
            Thread(r, "soniva-media-scan").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }
        }
    }

    fun init(bridge: PlatformBridge, prefStore: PrefStore) {
        platform = bridge
        Prefs.init(prefStore)
    }

    val cacheDir: File get() = platform.cacheDir
    val filesDir: File get() = platform.filesDir

    fun uptimeMs(): Long = System.nanoTime() / 1_000_000L

    private class ScheduledUiEntry(
        val cancelled: java.util.concurrent.atomic.AtomicBoolean = java.util.concurrent.atomic.AtomicBoolean(false),
        @Volatile var future: ScheduledFuture<*>? = null,
    )

    private val uiScheduler by lazy {
        Executors.newSingleThreadScheduledExecutor { r ->
            Thread(r, "soniva-ui-sched").apply { isDaemon = true }
        }
    }
    private val scheduledUiTasks = ConcurrentHashMap<Runnable, ScheduledUiEntry>()

    fun ui(r: () -> Unit) = platform.runOnUi(r)

    fun postDelayed(r: Runnable, delayMs: Long) {
        removeCallbacks(r)
        val entry = ScheduledUiEntry()
        scheduledUiTasks[r] = entry
        val future = uiScheduler.schedule({
            scheduledUiTasks.remove(r, entry)
            if (!entry.cancelled.get()) {
                platform.runOnUi {
                    if (!entry.cancelled.get()) r.run()
                }
            }
        }, delayMs.coerceAtLeast(0L), TimeUnit.MILLISECONDS)
        entry.future = future
        if (entry.cancelled.get()) future.cancel(false)
    }

    fun postDelayed(delayMs: Long, block: () -> Unit): Runnable {
        val r = Runnable { block() }
        postDelayed(r, delayMs)
        return r
    }

    fun removeCallbacks(r: Runnable) {
        val entry = scheduledUiTasks.remove(r) ?: return
        entry.cancelled.set(true)
        entry.future?.cancel(false)
    }

    fun <T> bg(work: () -> T, done: (Result<T>) -> Unit) {
        io.execute {
            val r = try {
                Result.success(work())
            } catch (t: Throwable) {
                logW("Soniva", "bg task failed", t)
                Result.failure(t)
            }
            platform.runOnUi { done(r) }
        }
    }

    fun <T> playBg(work: () -> T, done: (Result<T>) -> Unit) {
        playIo.execute {
            val r = try {
                Result.success(work())
            } catch (t: Throwable) {
                logW("Soniva", "playBg task failed", t)
                Result.failure(t)
            }
            platform.runOnUi { done(r) }
        }
    }

    fun logD(tag: String, msg: String, t: Throwable? = null) = platform.log('d', tag, msg, t)
    fun logI(tag: String, msg: String, t: Throwable? = null) = platform.log('i', tag, msg, t)
    fun logW(tag: String, msg: String, t: Throwable? = null) = platform.log('w', tag, msg, t)
    fun logE(tag: String, msg: String, t: Throwable? = null) = platform.log('e', tag, msg, t)
}
