package app.soniva

import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import app.soniva.model.Song
import app.soniva.net.AndroidBpmStreams
import app.soniva.net.Api16LocalBpm
import app.soniva.net.Api16Metered
import app.soniva.net.Http
import app.soniva.net.LyricsResult
import app.soniva.net.init
import app.soniva.player.Api16WaveformExtractor
import app.soniva.player.LocalMusic
import app.soniva.player.Player
import app.soniva.ui.ImageLoader
import java.io.File
import java.io.InputStream
import java.security.Security
import java.util.concurrent.ExecutorService

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        instance = this
        if (Build.VERSION.SDK_INT < 21) {
            try {
                // Modern TLS (1.2/1.3) on Android 4.x which only ships TLS 1.0 (Android 5+ already has native TLS 1.2+).
                Security.insertProviderAt(org.conscrypt.Conscrypt.newProvider(), 1)
            } catch (t: Throwable) {
                Log.w("Soniva", "Conscrypt unavailable", t)
            }
        }
        val sp = getSharedPreferences("soniva", Context.MODE_PRIVATE)
        androidSp = sp
        SonivaRuntime.init(AndroidPlatformBridge(this), AndroidPrefStore(sp))
        app.soniva.ui.AndroidTicker.install()
        app.soniva.player.Player.installHost(app.soniva.player.AndroidPlayerHost(this))
        app.soniva.player.CustomEqStore.initAndSyncActive()
        LauncherMode.syncComponent(this)
        AppIconStyle.syncComponent(this)
        Http.init(this)
        app.soniva.net.LocalLyricsStore.initDir(File(filesDir, "local_lrc"))
        app.soniva.net.BpmProvider.init(filesDir)
        app.soniva.player.WaveformProvider.init(filesDir)
        app.soniva.model.SetlistStore.init(filesDir)
        ImageLoader.init(this)
        DebugHooks.install(this)
        app.soniva.widget.JacketWidget.install(this)
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        app.soniva.widget.JacketWidget.refresh(this)
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        ImageLoader.trimMemory(level)
        app.soniva.net.BpmProvider.trimMemory(level)
        if (level >= TRIM_MEMORY_RUNNING_LOW) app.soniva.player.StreamProxy.trimMemory(
            Player.current?.videoId,
            Player.queue.getOrNull(Player.index + 1)?.videoId,
        )
    }

    override fun onLowMemory() {
        super.onLowMemory()
        ImageLoader.trimMemory(TRIM_MEMORY_COMPLETE)
        app.soniva.net.BpmProvider.trimMemory(TRIM_MEMORY_COMPLETE)
        app.soniva.player.StreamProxy.trimMemory(
            Player.current?.videoId,
            Player.queue.getOrNull(Player.index + 1)?.videoId,
        )
    }

    companion object {
        lateinit var instance: App
            private set
        internal lateinit var androidSp: SharedPreferences
        val main = Handler(Looper.getMainLooper())
        val io: ExecutorService get() = SonivaRuntime.io
        val playIo: ExecutorService get() = SonivaRuntime.playIo
        val mediaScanIo: ExecutorService get() = SonivaRuntime.mediaScanIo

        fun ui(r: () -> Unit) { if (Looper.myLooper() == Looper.getMainLooper()) r() else main.post(r) }
        fun <T> bg(work: () -> T, done: (Result<T>) -> Unit) = SonivaRuntime.bg(work, done)
        fun <T> playBg(work: () -> T, done: (Result<T>) -> Unit) = SonivaRuntime.playBg(work, done)
        val sdk get() = Build.VERSION.SDK_INT
        fun installStamp(ctx: Context): Long = try {
            val pi = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
            pi.lastUpdateTime
        } catch (_: Throwable) { 0L }
        fun versionName(ctx: Context): String = try {
            ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: "1.0.0"
        } catch (_: Throwable) { "1.0.0" }
    }
}

/** Exposes underlying SharedPreferences for Android-only widgets (JacketWidget) without leaking Android types into :core. */
val Prefs.raw: SharedPreferences get() = App.androidSp

internal class AndroidPrefStore(val sp: SharedPreferences) : PrefStore {
    override fun getString(key: String, default: String): String = sp.getString(key, default) ?: default
    override fun getInt(key: String, default: Int): Int = sp.getInt(key, default)
    override fun getLong(key: String, default: Long): Long = sp.getLong(key, default)
    override fun getFloat(key: String, default: Float): Float = sp.getFloat(key, default)
    override fun getBoolean(key: String, default: Boolean): Boolean = sp.getBoolean(key, default)
    override fun contains(key: String): Boolean = sp.contains(key)
    override fun putString(key: String, value: String) { sp.edit().putString(key, value).apply() }
    override fun putInt(key: String, value: Int) { sp.edit().putInt(key, value).apply() }
    override fun putLong(key: String, value: Long) { sp.edit().putLong(key, value).apply() }
    override fun putFloat(key: String, value: Float) { sp.edit().putFloat(key, value).apply() }
    override fun putBoolean(key: String, value: Boolean) { sp.edit().putBoolean(key, value).apply() }
    override fun remove(key: String) { sp.edit().remove(key).apply() }
}

private class AndroidPlatformBridge(private val ctx: Context) : PlatformBridge {
    override val cacheDir: File get() = ctx.cacheDir
    override val filesDir: File get() = ctx.filesDir
    override val deviceInfo: String get() = "Android ${Build.VERSION.RELEASE}; ${Build.MODEL}"
    override val sdkInt: Int get() = Build.VERSION.SDK_INT
    override val lowMemoryDevice: Boolean get() = Build.VERSION.SDK_INT <= 28

    override fun runOnUi(r: () -> Unit) = App.ui(r)

    override fun log(level: Char, tag: String, msg: String, t: Throwable?) {
        when (level) {
            'd' -> if (t != null) Log.d(tag, msg, t) else Log.d(tag, msg)
            'i' -> if (t != null) Log.i(tag, msg, t) else Log.i(tag, msg)
            'e' -> if (t != null) Log.e(tag, msg, t) else Log.e(tag, msg)
            else -> if (t != null) Log.w(tag, msg, t) else Log.w(tag, msg)
        }
    }

    override fun isMeteredNetwork(): Boolean = try {
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        if (cm == null) true
        else if (Build.VERSION.SDK_INT >= 16) Api16Metered.isMetered(cm)
        else @Suppress("DEPRECATION") (cm.activeNetworkInfo?.type != ConnectivityManager.TYPE_WIFI)
    } catch (_: Throwable) { true }

    override fun clearWebCookies() {
        try {
            val cm = android.webkit.CookieManager.getInstance()
            if (Build.VERSION.SDK_INT >= 21) cm.removeAllCookies(null)
            else @Suppress("DEPRECATION") cm.removeAllCookie()
        } catch (_: Throwable) { }
    }

    override fun localSidecarLyrics(song: Song): LyricsResult? = LocalMusic.loadSidecarLyrics(song)
    override fun localCachedOnlineArtUrl(videoId: String): String? = LocalMusic.cachedOnlineArtUrl(videoId)

    override fun parseArcadeSongsStream(input: InputStream, game: String, out: MutableMap<String, Pair<Float, String>>) =
        AndroidBpmStreams.parseArcade(input, game, out)

    override fun parseTaikoSongsStream(input: InputStream, out: MutableMap<String, Pair<Float, String>>) =
        AndroidBpmStreams.parseTaiko(input, out)

    override fun analyzeLocalBpm(file: File, durationMs: Long): Float? =
        if (Build.VERSION.SDK_INT >= 16) Api16LocalBpm.analyze(file, durationMs) else null

    override fun extractLocalWaveform(file: File, durationMs: Long, bins: Int): FloatArray? =
        if (Build.VERSION.SDK_INT >= 16) Api16WaveformExtractor.extract(file, durationMs, bins) else null

    override fun discordPlaybackSnapshot(): DiscordPlaybackSnapshot =
        DiscordPlaybackSnapshot(Player.current, Player.state, Player.position, Player.duration)
}

/** Opt-in Dedicated Device / Home Launcher helper (Manifest alias disabled by default). */
object LauncherMode {
    const val ALIAS_CLASS = "app.soniva.LauncherHomeAlias"

    /** Pure helper (unit-tested on JVM): true only when resolved default HOME package matches ownPkg. */
    fun isPackageDefaultHome(resolvedPkg: String?, ownPkg: String): Boolean =
        !resolvedPkg.isNullOrEmpty() && resolvedPkg == ownPkg

    /** Pure helper (unit-tested on JVM): target PackageManager component state for the HOME alias. */
    fun desiredComponentState(enabled: Boolean): Int =
        if (enabled) PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        else PackageManager.COMPONENT_ENABLED_STATE_DISABLED

    fun setEnabled(ctx: Context, enabled: Boolean) {
        Prefs.launcherMode = enabled
        syncComponent(ctx)
    }

    fun syncComponent(ctx: Context) {
        try {
            val pm = ctx.packageManager
            val cn = ComponentName(ctx.packageName, ALIAS_CLASS)
            val want = desiredComponentState(Prefs.launcherMode)
            val cur = pm.getComponentEnabledSetting(cn)
            if (cur == want || (!Prefs.launcherMode && cur == PackageManager.COMPONENT_ENABLED_STATE_DEFAULT)) return
            pm.setComponentEnabledSetting(cn, want, PackageManager.DONT_KILL_APP)
        } catch (_: Throwable) { }
    }

    /** True ONLY when Soniva is explicitly chosen as the system's default HOME launcher. */
    fun isDefaultHome(ctx: Context): Boolean = try {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        val ri = ctx.packageManager.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)
        isPackageDefaultHome(ri?.activityInfo?.packageName, ctx.packageName)
    } catch (_: Throwable) { false }

    /** Opens Android's Home App selector so the user can choose Soniva (or revert). */
    fun openHomeChooser(ctx: Context): Boolean {
        if (Build.VERSION.SDK_INT >= 21) {
            try {
                ctx.startActivity(Intent(android.provider.Settings.ACTION_HOME_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                return true
            } catch (_: Throwable) { }
        }
        return try {
            val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ctx.startActivity(Intent.createChooser(home, "ホームアプリを選択").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            true
        } catch (_: Throwable) { false }
    }
}

/** Multi-colorway home screen App Icon switcher backed by AndroidManifest <activity-alias> entries (API 14-37). */
object AppIconStyle {
    data class Variant(
        val id: Int,
        val label: String,
        val aliasClass: String,
        val bgColor: Int,
        val flowerColor: Int,
        val playColor: Int,
    )

    val ALL: List<Variant> = listOf(
        Variant(0, "バイオレット", "app.soniva.IconPurpleAlias", 0xFF381E72.toInt(), 0xFFD0BCFF.toInt(), 0xFF381E72.toInt()),
        Variant(1, "オーシャン", "app.soniva.IconOceanAlias", 0xFF0B305B.toInt(), 0xFFA8C8FF.toInt(), 0xFF0B305B.toInt()),
        Variant(2, "エメラルド", "app.soniva.IconMintAlias", 0xFF083D2E.toInt(), 0xFF89F8C7.toInt(), 0xFF083D2E.toInt()),
        Variant(3, "サンセット", "app.soniva.IconSunsetAlias", 0xFF5C2308.toInt(), 0xFFFFB596.toInt(), 0xFF5C2308.toInt()),
        Variant(4, "サクラ", "app.soniva.IconSakuraAlias", 0xFF5A1636.toInt(), 0xFFFFB0CE.toInt(), 0xFF5A1636.toInt()),
        Variant(5, "クリムゾン", "app.soniva.IconCrimsonAlias", 0xFF5E1119.toInt(), 0xFFFFB3B6.toInt(), 0xFF5E1119.toInt()),
        Variant(6, "アンバー", "app.soniva.IconGoldAlias", 0xFF473100.toInt(), 0xFFFFDF92.toInt(), 0xFF473100.toInt()),
        Variant(7, "オニキス", "app.soniva.IconOnyxAlias", 0xFF121215.toInt(), 0xFFF2F2F6.toInt(), 0xFFD71921.toInt()),
        Variant(8, "フロスト", "app.soniva.IconFrostAlias", 0xFFF0F1F6.toInt(), 0xFF1E1E24.toInt(), 0xFFF0F1F6.toInt()),
    )

    fun variant(id: Int): Variant = ALL[id.coerceIn(0, ALL.lastIndex)]

    /** Pure JVM-testable desired state helper for alias [aliasId] when [selectedId] is active. */
    fun desiredAliasState(aliasId: Int, selectedId: Int): Int =
        if (aliasId == selectedId.coerceIn(0, ALL.lastIndex)) PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        else PackageManager.COMPONENT_ENABLED_STATE_DISABLED

    fun setStyle(ctx: Context, styleId: Int): Variant {
        val v = variant(styleId)
        Prefs.appIconStyle = v.id
        syncComponent(ctx)
        return v
    }

    fun syncComponent(ctx: Context) {
        try {
            val pm = ctx.packageManager
            val pkg = ctx.packageName
            val active = variant(Prefs.appIconStyle)
            // 1) Always enable the chosen alias FIRST so the launcher never sees zero LAUNCHER components
            val activeCn = ComponentName(pkg, active.aliasClass)
            val activeCur = pm.getComponentEnabledSetting(activeCn)
            if (activeCur != PackageManager.COMPONENT_ENABLED_STATE_ENABLED &&
                !(active.id == 0 && activeCur == PackageManager.COMPONENT_ENABLED_STATE_DEFAULT)
            ) {
                pm.setComponentEnabledSetting(activeCn, PackageManager.COMPONENT_ENABLED_STATE_ENABLED, PackageManager.DONT_KILL_APP)
            }
            // 2) Disable all inactive aliases cleanly
            for (v in ALL) {
                if (v.id == active.id) continue
                val cn = ComponentName(pkg, v.aliasClass)
                val cur = pm.getComponentEnabledSetting(cn)
                val alreadyOff = cur == PackageManager.COMPONENT_ENABLED_STATE_DISABLED ||
                    (v.id != 0 && cur == PackageManager.COMPONENT_ENABLED_STATE_DEFAULT)
                if (!alreadyOff) {
                    pm.setComponentEnabledSetting(cn, PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.DONT_KILL_APP)
                }
            }
        } catch (_: Throwable) { }
    }
}
