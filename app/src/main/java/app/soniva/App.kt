package app.soniva

import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import app.soniva.net.Http
import app.soniva.ui.ImageLoader
import java.security.Security
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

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
        Prefs.init(this)
        app.soniva.player.CustomEqStore.initAndSyncActive()
        LauncherMode.syncComponent(this)
        AppIconStyle.syncComponent(this)
        Http.init(this)
        app.soniva.net.LocalLyricsStore.init(this)
        app.soniva.net.BpmProvider.init(this)
        app.soniva.player.WaveformProvider.init(this)
        app.soniva.model.SetlistStore.init(this)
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
        if (level >= TRIM_MEMORY_RUNNING_LOW) app.soniva.player.StreamProxy.trimMemory()
    }

    override fun onLowMemory() {
        super.onLowMemory()
        ImageLoader.trimMemory(TRIM_MEMORY_COMPLETE)
        app.soniva.net.BpmProvider.trimMemory(TRIM_MEMORY_COMPLETE)
        app.soniva.player.StreamProxy.trimMemory()
    }

    companion object {
        lateinit var instance: App
            private set
        val main = Handler(Looper.getMainLooper())
        val io: ExecutorService = Executors.newFixedThreadPool(if (Build.VERSION.SDK_INT <= 28) 4 else 6) { r ->
            Thread(r, "soniva-io").apply { isDaemon = true }
        }
        /** Dedicated non-starvable executor strictly for starting/releasing audio playback so slow lyrics/blur/API tasks never stall audio. */
        val playIo: ExecutorService = Executors.newCachedThreadPool { r ->
            Thread(r, "soniva-play-io").apply { isDaemon = true; priority = Thread.NORM_PRIORITY + 1 }
        }
        /** Single low-priority queue for background MediaCodec analyzers (OutroScan / LocalBPM / Waveform) so decoders never contend with playback. */
        val mediaScanIo: ExecutorService = Executors.newSingleThreadExecutor { r ->
            Thread(r, "soniva-media-scan").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }
        }
        fun ui(r: () -> Unit) { if (Looper.myLooper() == Looper.getMainLooper()) r() else main.post(r) }
        fun <T> bg(work: () -> T, done: (Result<T>) -> Unit) {
            io.execute {
                val r = try { Result.success(work()) } catch (t: Throwable) {
                    Log.w("Soniva", "bg task failed", t); Result.failure(t)
                }
                main.post { done(r) }
            }
        }
        fun <T> playBg(work: () -> T, done: (Result<T>) -> Unit) {
            playIo.execute {
                val r = try { Result.success(work()) } catch (t: Throwable) {
                    Log.w("Soniva", "playBg task failed", t); Result.failure(t)
                }
                main.post { done(r) }
            }
        }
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

object Prefs {
    private lateinit var sp: SharedPreferences
    // Lock-free real-time mirrors for THREAD_PRIORITY_AUDIO PCM loop (zero SharedPreferences lock contention)
    @Volatile var rtDseeEnabled: Boolean = false
        private set
    @Volatile var rtDseeMode: Int = 0
        private set
    @Volatile var rtEqEnabled: Boolean = false
        private set
    @Volatile var rtEqPreset: Int = 0
        private set
    @Volatile var rtEqCustomBands: String = "0,0,0,0,0,0,0,0,0,0"
        private set

    fun init(c: Context) {
        sp = c.getSharedPreferences("soniva", Context.MODE_PRIVATE)
        rtDseeEnabled = sp.getBoolean("dsee_enabled", false)
        rtDseeMode = sp.getInt("dsee_mode", 0).coerceIn(0, 2)
        rtEqEnabled = sp.getBoolean("eq_enabled", false)
        rtEqPreset = sp.getInt("eq_preset", 0)
        rtEqCustomBands = sp.getString("eq_custom_bands", "0,0,0,0,0,0,0,0,0,0") ?: "0,0,0,0,0,0,0,0,0,0"
    }
    val raw: SharedPreferences get() = sp

    private fun str(k: String, d: String = "") = sp.getString(k, d) ?: d
    private fun put(k: String, v: Any?) {
        val e = sp.edit()
        when (v) {
            null -> e.remove(k)
            is String -> e.putString(k, v)
            is Int -> e.putInt(k, v)
            is Boolean -> e.putBoolean(k, v)
            is Long -> e.putLong(k, v)
            is Float -> e.putFloat(k, v)
        }
        e.apply()
    }

    var setupDone: Boolean get() = sp.getBoolean("setup_done", false); set(v) = put("setup_done", v)
    var lastSetupStamp: Long get() = sp.getLong("last_setup_stamp", 0L); set(v) = put("last_setup_stamp", v)
    var lastAppVersion: String get() = str("last_app_version"); set(v) = put("last_app_version", v)
    /** Automatically check GitHub Releases for newer Soniva versions on app launch (default ON). */
    var autoUpdateCheck: Boolean get() = sp.getBoolean("auto_update_check", true); set(v) = put("auto_update_check", v)
    /** Epoch millis of the last completed GitHub Releases update check (throttles background checks). */
    var lastAutoUpdateCheckMs: Long get() = sp.getLong("last_auto_update_check_ms", 0L); set(v) = put("last_auto_update_check_ms", v)
    /** Release tag explicitly skipped by the user from an automatic update prompt (manual checks still display it). */
    var skippedUpdateTag: String get() = str("skipped_update_tag"); set(v) = put("skipped_update_tag", v)
    var stopOnTaskKill: Boolean get() = sp.getBoolean("stop_on_task_kill", true); set(v) = put("stop_on_task_kill", v)
    /** 0 = system, 1 = light, 2 = dark */
    var themeMode: Int get() = sp.getInt("theme_mode", 2); set(v) = put("theme_mode", v)
    var seedColor: Int get() = sp.getInt("seed", 0xFF6750A4.toInt()); set(v) = put("seed", v)
    /** Android 9 (API 28) and below default Material blur OFF; Android 10+ (API 29+) default ON. */
    fun defaultBlurForSdk(sdkInt: Int = Build.VERSION.SDK_INT): Boolean = sdkInt >= 29

    var dynamicPlayer: Boolean get() = sp.getBoolean("dyn_player", true); set(v) = put("dyn_player", v)
    var blur: Boolean get() = sp.getBoolean("blur", defaultBlurForSdk()); set(v) = put("blur", v)
    var landscapeEnabled: Boolean get() = sp.getBoolean("landscape_enabled", true); set(v) = put("landscape_enabled", v)
    var hideStatusBarLandscape: Boolean get() = sp.getBoolean("hide_sb_landscape", true); set(v) = put("hide_sb_landscape", v)
    var lowQuality: Boolean get() = sp.getBoolean("low_quality", false); set(v) = put("low_quality", v)
    var normalizeAudio: Boolean get() = sp.getBoolean("normalize_audio", true); set(v) = put("normalize_audio", v)
    var dseeEnabled: Boolean
        get() = if (::sp.isInitialized) rtDseeEnabled else false
        set(v) { rtDseeEnabled = v; put("dsee_enabled", v) }
    /** 0 = Natural (ナチュラル), 1 = Clear (クリア), 2 = Dynamic (ダイナミック) */
    var dseeMode: Int
        get() = if (::sp.isInitialized) rtDseeMode else 0
        set(v) { val c = v.coerceIn(0, 2); rtDseeMode = c; put("dsee_mode", c) }
    var eqEnabled: Boolean
        get() = if (::sp.isInitialized) rtEqEnabled else false
        set(v) { rtEqEnabled = v; put("eq_enabled", v) }
    /** 0..11 = built-in EqPresets, <= -100 = saved CustomEqStore preset (-1 = legacy custom) */
    var eqPreset: Int
        get() = if (::sp.isInitialized) rtEqPreset else 0
        set(v) { rtEqPreset = v; put("eq_preset", v) }
    /** 10 comma-separated dB values (-12..+12) for 31Hz..16kHz (active custom curve mirror) */
    var eqCustomBands: String
        get() = if (::sp.isInitialized) rtEqCustomBands else "0,0,0,0,0,0,0,0,0,0"
        set(v) { rtEqCustomBands = v; put("eq_custom_bands", v) }
    /** JSON array of user-saved custom EQ cards (id, name, colorIdx, bandsRaw) */
    var eqSavedCustomsJson: String get() = str("eq_saved_customs", "[]"); set(v) = put("eq_saved_customs", v)
    /** false = single-slider lock mode (1本ずつ, default), true = horizontal swipe curve-draw mode (曲線描き) */
    var eqCurveMode: Boolean get() = sp.getBoolean("eq_curve_mode", false); set(v) = put("eq_curve_mode", v)
    var skipOutroSilence: Boolean get() = sp.getBoolean("skip_outro_silence", true); set(v) = put("skip_outro_silence", v)
    var seekStepSec: Int get() = sp.getInt("seek_step_sec", 5).coerceIn(1, 60); set(v) = put("seek_step_sec", v.coerceIn(1, 60))
    /** 0 auto, 1 direct mp4, 2 adts remux */
    var streamMode: Int get() = sp.getInt("stream_mode", 0); set(v) = put("stream_mode", v)
    /** 0 ja-JP, 1 en-US, 2 system */
    var contentRegion: Int get() = sp.getInt("content_region", 0); set(v) = put("content_region", v)

    var ytCookie: String get() = str("yt_cookie"); set(v) = put("yt_cookie", v)
    var ytOAuthAccess: String get() = str("yt_oauth_access"); set(v) = put("yt_oauth_access", v)
    var ytOAuthRefresh: String get() = str("yt_oauth_refresh"); set(v) = put("yt_oauth_refresh", v)
    var ytOAuthExpiry: Long get() = sp.getLong("yt_oauth_exp", 0L); set(v) = put("yt_oauth_exp", v)
    var ytName: String get() = str("yt_name"); set(v) = put("yt_name", v)
    var ytHandle: String get() = str("yt_handle"); set(v) = put("yt_handle", v)
    var ytPhoto: String get() = str("yt_photo"); set(v) = put("yt_photo", v)
    var ytPageId: String get() = str("yt_page_id"); set(v) = put("yt_page_id", v)
    var ytEmail: String get() = str("yt_email"); set(v) = put("yt_email", v)
    var ytAccountsJson: String get() = str("yt_accounts", "[]"); set(v) = put("yt_accounts", v)
    var visitorData: String get() = str("visitor"); set(v) = put("visitor", v)
    val loggedIn get() = ytCookie.contains("SAPISID") || ytOAuthRefresh.isNotEmpty()

    var discordToken: String get() = str("dc_token"); set(v) = put("dc_token", v)
    var discordName: String get() = str("dc_name"); set(v) = put("dc_name", v)
    var discordAvatar: String get() = str("dc_avatar"); set(v) = put("dc_avatar", v)
    var discordRpc: Boolean get() = sp.getBoolean("dc_rpc", true); set(v) = put("dc_rpc", v)
    var discordAppId: String get() = str("dc_app"); set(v) = put("dc_app", v)
    /** 0 = Soniva・[YTM/SC] (default), 1 = 作曲者・曲名, 2 = カスタム */
    var discordActivityMode: Int get() = sp.getInt("dc_act_mode", 0); set(v) = put("dc_act_mode", v)
    var discordActivityName: String get() = str("dc_act_name", "Soniva"); set(v) = put("dc_act_name", v)
    var discordForcePriority: Boolean get() = sp.getBoolean("dc_force_prio", true); set(v) = put("dc_force_prio", v)
    var discordShowArt: Boolean get() = sp.getBoolean("dc_show_art", true); set(v) = put("dc_show_art", v)
    var discordShowTitle: Boolean get() = sp.getBoolean("dc_show_title", true); set(v) = put("dc_show_title", v)
    var discordShowArtist: Boolean get() = sp.getBoolean("dc_show_artist", true); set(v) = put("dc_show_artist", v)
    var discordShowAlbum: Boolean get() = sp.getBoolean("dc_show_album", true); set(v) = put("dc_show_album", v)
    var discordShowTimestamps: Boolean get() = sp.getBoolean("dc_show_ts", true); set(v) = put("dc_show_ts", v)
    var discordBtnYtm: Boolean get() = sp.getBoolean("dc_btn_ytm", true); set(v) = put("dc_btn_ytm", v)
    var discordBtnSc: Boolean get() = sp.getBoolean("dc_btn_sc", true); set(v) = put("dc_btn_sc", v)
    var discordBtnSoniva: Boolean get() = sp.getBoolean("dc_btn_soniva", false); set(v) = put("dc_btn_soniva", v)
    /** 0 = Sonivaで聴く, 1 = Sonivaをインストール */
    var discordBtnSonivaMode: Int get() = sp.getInt("dc_btn_soniva_mode", 0); set(v) = put("dc_btn_soniva_mode", v)
    var discordSonivaUrl: String get() = str("dc_soniva_url"); set(v) = put("dc_soniva_url", v)

    var scClientId: String get() = str("sc_cid"); set(v) = put("sc_cid", v)
    var scToken: String get() = str("sc_token"); set(v) = put("sc_token", v)
    var scUserId: Long get() = sp.getLong("sc_uid", 0L); set(v) = put("sc_uid", v)
    var scName: String get() = str("sc_name"); set(v) = put("sc_name", v)
    var scAvatar: String get() = str("sc_avatar"); set(v) = put("sc_avatar", v)
    var scAccountsJson: String get() = str("sc_accounts", "[]"); set(v) = put("sc_accounts", v)
    val scLoggedIn get() = scToken.isNotEmpty()

    /** 0 = mode switch, 1 = mix both (default), 2 = single service only */
    var serviceMode: Int get() = sp.getInt("service_mode", ServicePolicy.MODE_MIX); set(v) = put("service_mode", v)
    /** Used when serviceMode == 2: 0 = YouTube Music, 1 = SoundCloud */
    var singleService: Int get() = sp.getInt("single_service", 0); set(v) = put("single_service", v)
    /** Active mode when serviceMode == 0: 0 = YT(M), 1 = SoundCloud, 2 = Local */
    var activeService: Int get() = sp.getInt("active_service", 0).coerceIn(0, 2); set(v) = put("active_service", v.coerceIn(0, 2))
    /** Show YTM / SoundCloud source badge chips on PlayerView & track lists (auto-hidden in single-service mode). */
    var showSourceChip: Boolean get() = sp.getBoolean("show_source_chip", true); set(v) = put("show_source_chip", v)
    /** Master visibility toggle for on-device local audio files across the entire app (default OFF). */
    var localMediaEnabled: Boolean
        get() = if (::sp.isInitialized) sp.getBoolean("local_media_enabled", false) else false
        set(v) = put("local_media_enabled", v)
    /** Multi-select toggle bitmask for Speed Dial sources (1 = YT(M), 2 = SC, 4 = Local; default 7 = all available ON). */
    var speedDialMask: Int
        get() = if (::sp.isInitialized) (sp.getInt("speed_dial_mask", 7) and 7) else 7
        set(v) = put("speed_dial_mask", v and 7)
    /** Speed Dial vertical row count (1..4, default 2). */
    var speedDialRows: Int
        get() = if (::sp.isInitialized) sp.getInt("speed_dial_rows", 2).coerceIn(1, 4) else 2
        set(v) = put("speed_dial_rows", v.coerceIn(1, 4))
    /** Speed Dial layout mode: false = free horizontal scroll with Dice at the end (default), true = paged snapping. */
    var speedDialPaged: Boolean
        get() = if (::sp.isInitialized) sp.getBoolean("speed_dial_paged", false) else false
        set(v) = put("speed_dial_paged", v)
    /** When Speed Dial is in paged mode: true = square NxN grid matching row count, false = standard column count. */
    var speedDialSquarePage: Boolean
        get() = if (::sp.isInitialized) sp.getBoolean("speed_dial_square_page", true) else true
        set(v) = put("speed_dial_square_page", v)
    /** Jackets of the Speed Dial last shown on Home, for the widget (which runs without the Home screen). */
    var speedDialThumbs: List<String>
        get() = str("speed_dial_thumbs").split('\n').filter { it.isNotEmpty() }
        set(v) = put("speed_dial_thumbs", v.joinToString("\n"))
    /** Home category card background style: 0 = none (default), 1 = accent color, 2 = neutral gray. */
    var homeCategoryBg: Int
        get() = if (::sp.isInitialized) sp.getInt("home_category_bg", 0).coerceIn(0, 2) else 0
        set(v) = put("home_category_bg", v.coerceIn(0, 2))
    /** Persisted Home tab section ordering, hidden flags, and optional per-category background override (JSON array). */
    var homeLayoutJson: String
        get() = if (::sp.isInitialized) str("home_layout_json", "[]") else "[]"
        set(v) = put("home_layout_json", v)
    /** Center-align lyrics lines in Now Playing (default false = left-aligned). */
    var lyricsCenterAlign: Boolean
        get() = if (::sp.isInitialized) sp.getBoolean("lyrics_center_align", false) else false
        set(v) = put("lyrics_center_align", v)
    /** Lyrics font size level: 0 = 小 (0.84x), 1 = 標準 (1.00x, default), 2 = 大 (1.16x), 3 = 特大 (1.32x). */
    var lyricsFontSize: Int
        get() = if (::sp.isInitialized) sp.getInt("lyrics_font_size", 1).coerceIn(0, 3) else 1
        set(v) = put("lyrics_font_size", v.coerceIn(0, 3))
    /** Separate cover-display lyrics alignment (default true = centered on flip cover displays). */
    var coverLyricsCenterAlign: Boolean
        get() = if (::sp.isInitialized) sp.getBoolean("cover_lyrics_center_align", true) else true
        set(v) = put("cover_lyrics_center_align", v)
    /** Separate cover-display lyrics font size level (0..3, default 1 = 標準). */
    var coverLyricsFontSize: Int
        get() = if (::sp.isInitialized) sp.getInt("cover_lyrics_font_size", 1).coerceIn(0, 3) else 1
        set(v) = put("cover_lyrics_font_size", v.coerceIn(0, 3))

    fun lyricsCenterAlignFor(cover: Boolean): Boolean = if (cover) coverLyricsCenterAlign else lyricsCenterAlign
    fun setLyricsCenterAlignFor(cover: Boolean, v: Boolean) {
        if (cover) coverLyricsCenterAlign = v else lyricsCenterAlign = v
    }
    fun lyricsFontSizeFor(cover: Boolean): Int = if (cover) coverLyricsFontSize else lyricsFontSize
    fun setLyricsFontSizeFor(cover: Boolean, v: Int) {
        if (cover) coverLyricsFontSize = v else lyricsFontSize = v
    }

    var history: String get() = str("history", "[]"); set(v) = put("history", v)
    var lastQueue: String get() = str("last_queue", ""); set(v) = put("last_queue", v)
    var searchHistory: String get() = str("search_history", "[]"); set(v) = put("search_history", v)
    var createdPlaylistsJson: String get() = str("created_playlists", "[]"); set(v) = put("created_playlists", v)
    var pinnedItemsJson: String get() = str("pinned_items", "[]"); set(v) = put("pinned_items", v)

    /** 0 = off, 1 = while charging only, 2 = always */
    var keepScreenOnMode: Int get() = sp.getInt("keep_screen_mode", 0); set(v) = put("keep_screen_mode", v)
    var keepScreenOnOnlyPlaying: Boolean get() = sp.getBoolean("keep_screen_playing", true); set(v) = put("keep_screen_playing", v)

    var bpmArcadeIndexUpdatedMs: Long get() = sp.getLong("bpm_arcade_idx_ms", 0L); set(v) = put("bpm_arcade_idx_ms", v)
    /** Opt-in HOME launcher mode for dedicated audio-player devices (disabled by default so Home never prompts). */
    var launcherMode: Boolean get() = sp.getBoolean("launcher_mode", false); set(v) = put("launcher_mode", v)
    /** App-wide design theme: 0 = Material (M3 Expressive), 1 = Solid (Apple Music inspired), 2 = Everything (Nothing OS inspired). */
    var appTheme: Int get() = sp.getInt("app_theme", AppTheme.MATERIAL); set(v) = put("app_theme", v)
    /** Bottom tab bar design: 0 = Default (Material-style buttons on gradient across all themes), 1 = Floating dock. */
    var tabBarStyle: Int get() = sp.getInt("tab_bar_style", TabBarStyle.DEFAULT).coerceIn(0, 1); set(v) = put("tab_bar_style", v.coerceIn(0, 1))
    /** Now Playing artwork style: 0 = Material (rounded card), 1 = Solid (full-bleed feathered), 2 = Lean (sharp square). */
    var playerArtTheme: Int get() = sp.getInt("player_art_theme", PlayerTheme.MATERIAL); set(v) = put("player_art_theme", v)
    /** Now Playing controls style: 0 = Material (M3E pills & wavy seek), 1 = Solid (minimal bold), 2 = Lean (outlined rings & hairline seek). */
    var playerCtrlTheme: Int get() = sp.getInt("player_ctrl_theme", PlayerTheme.MATERIAL); set(v) = put("player_ctrl_theme", v)
    /** Optional loudness waveform along the Now Playing seekbar (default OFF). */
    var seekWaveform: Boolean get() = sp.getBoolean("seek_waveform", false); set(v) = put("seek_waveform", v)
    /** Seekbar waveform placement: 0 = Upper only, 1 = Lower only, 2 = Both (mirrored). */
    var seekWaveformPos: Int get() = sp.getInt("seek_waveform_pos", WaveformPos.BOTH); set(v) = put("seek_waveform_pos", v)
    /** Real-time Wide-Backdrop Audio Spectrum bars on Now Playing (default OFF). */
    var spectrumEnabled: Boolean
        get() = if (::sp.isInitialized) sp.getBoolean("spectrum_enabled", false) else false
        set(v) = put("spectrum_enabled", v)
    /** Spectrum frequency layout: 0 = Bass->Treble, 1 = Center Pressure, 2 = Symmetric Mirror. */
    var spectrumLayout: Int
        get() = if (::sp.isInitialized) sp.getInt("spectrum_layout", SpectrumLayout.LINEAR).coerceIn(0, 2) else SpectrumLayout.LINEAR
        set(v) = put("spectrum_layout", v.coerceIn(0, 2))
    /** Spectrum bar count (16..96, default 48; auto-migrates legacy 0/1/2 density tiers to 28/48/76). */
    var spectrumDensity: Int
        get() = if (::sp.isInitialized) SpectrumParams.resolveBarCount(sp.getInt("spectrum_density", SpectrumParams.DEFAULT_BARS)) else SpectrumParams.DEFAULT_BARS
        set(v) = put("spectrum_density", v.coerceIn(SpectrumParams.MIN_BARS, SpectrumParams.MAX_BARS))
    /** Spectrum inter-bar gap percentage (10..85%, default 50%). */
    var spectrumGap: Int
        get() = if (::sp.isInitialized) sp.getInt("spectrum_gap", SpectrumParams.DEFAULT_GAP).coerceIn(SpectrumParams.MIN_GAP, SpectrumParams.MAX_GAP) else SpectrumParams.DEFAULT_GAP
        set(v) = put("spectrum_gap", v.coerceIn(SpectrumParams.MIN_GAP, SpectrumParams.MAX_GAP))
    /** Spectrum bar height percentage of backdrop area (25..100%, default 82%). */
    var spectrumHeight: Int
        get() = if (::sp.isInitialized) sp.getInt("spectrum_height", SpectrumParams.DEFAULT_HEIGHT).coerceIn(SpectrumParams.MIN_HEIGHT, SpectrumParams.MAX_HEIGHT) else SpectrumParams.DEFAULT_HEIGHT
        set(v) = put("spectrum_height", v.coerceIn(SpectrumParams.MIN_HEIGHT, SpectrumParams.MAX_HEIGHT))
    /** Spectrum bar opacity percentage (15..100%, default 55%). */
    var spectrumOpacity: Int
        get() = if (::sp.isInitialized) sp.getInt("spectrum_opacity", SpectrumParams.DEFAULT_OPACITY).coerceIn(SpectrumParams.MIN_OPACITY, SpectrumParams.MAX_OPACITY) else SpectrumParams.DEFAULT_OPACITY
        set(v) = put("spectrum_opacity", v.coerceIn(SpectrumParams.MIN_OPACITY, SpectrumParams.MAX_OPACITY))
    /** Spectrum smoothness percentage (0 = ultra-snappy .. 100 = silky smooth; migrates legacy 0/1 toggle cleanly). */
    var spectrumSmoothPct: Int
        get() = if (::sp.isInitialized) {
            if (sp.contains("spectrum_smooth_pct")) {
                sp.getInt("spectrum_smooth_pct", SpectrumParams.DEFAULT_SMOOTH).coerceIn(SpectrumParams.MIN_SMOOTH, SpectrumParams.MAX_SMOOTH)
            } else {
                if (sp.getInt("spectrum_smooth", 0) == 1) 80 else SpectrumParams.DEFAULT_SMOOTH
            }
        } else SpectrumParams.DEFAULT_SMOOTH
        set(v) = put("spectrum_smooth_pct", v.coerceIn(SpectrumParams.MIN_SMOOTH, SpectrumParams.MAX_SMOOTH))
    /** Spectrum vertical motion-blur afterimage trails (default OFF). */
    var spectrumMotionBlur: Boolean
        get() = if (::sp.isInitialized) sp.getBoolean("spectrum_motion_blur", false) else false
        set(v) = put("spectrum_motion_blur", v)
    /** Advanced Custom toggle for Audio Spectrum: OFF = button presets, ON = precision sliders (default OFF). */
    var spectrumAdvanced: Boolean
        get() = if (::sp.isInitialized) sp.getBoolean("spectrum_advanced", false) else false
        set(v) = put("spectrum_advanced", v)
    /** Selected home screen launcher icon colorway (0 = バイオレット default .. 8 = フロスト). */
    var appIconStyle: Int get() = sp.getInt("app_icon_style", 0).coerceIn(0, 8); set(v) = put("app_icon_style", v.coerceIn(0, 8))
}

/** Pure style specification for App-wide UI theme (chrome, tabs, mini player, fonts, and motion). */
object AppTheme {
    const val MATERIAL = 0
    const val SOLID = 1
    const val EVERYTHING = 2
    const val GRAPHITE = 3

    /** Visual picker order placing Graphite right between Solid and Everything while preserving saved preference IDs. */
    val PICKER_ORDER = intArrayOf(MATERIAL, SOLID, GRAPHITE, EVERYTHING)

    fun label(theme: Int): String = when (theme) {
        SOLID -> "Solid"
        GRAPHITE -> "Graphite"
        EVERYTHING -> "Everything"
        else -> "Material"
    }

    fun pickerIndex(theme: Int = Prefs.appTheme): Int {
        val idx = PICKER_ORDER.indexOf(theme)
        return if (idx >= 0) idx else 0
    }

    fun fromPickerIndex(index: Int): Int =
        PICKER_ORDER.getOrElse(index) { MATERIAL }

    fun isSolid(theme: Int = Prefs.appTheme): Boolean = theme == SOLID
    fun isGraphite(theme: Int = Prefs.appTheme): Boolean = theme == GRAPHITE
    fun isEverything(theme: Int = Prefs.appTheme): Boolean = theme == EVERYTHING
}

/** Pure style specification for bottom navigation Tab Design (0 = Default buttons over gradient, 1 = Floating dock). */
object TabBarStyle {
    const val DEFAULT = 0
    const val FLOATING = 1

    fun label(style: Int = Prefs.tabBarStyle): String = when (style) {
        FLOATING -> "フローティング"
        else -> "デフォルト"
    }
    fun isFloating(style: Int = Prefs.tabBarStyle): Boolean = style == FLOATING
}

/** Pure style specification for Now Playing modular themes (Artwork and Controls chosen independently). */
object PlayerTheme {
    const val MATERIAL = 0
    const val SOLID = 1
    const val LEAN = 2
    const val EVERYTHING = 3

    fun label(theme: Int): String = when (theme) {
        SOLID -> "Solid"
        LEAN -> "Lean"
        EVERYTHING -> "Everything"
        else -> "Material"
    }
    fun isSolidArt(theme: Int = Prefs.playerArtTheme): Boolean = theme == SOLID
    fun isLeanArt(theme: Int = Prefs.playerArtTheme): Boolean = theme == LEAN
    fun isEverythingArt(theme: Int = Prefs.playerArtTheme): Boolean = theme == EVERYTHING
    fun isSolidCtrl(theme: Int = Prefs.playerCtrlTheme): Boolean = theme == SOLID
    fun isLeanCtrl(theme: Int = Prefs.playerCtrlTheme): Boolean = theme == LEAN
    fun isEverythingCtrl(theme: Int = Prefs.playerCtrlTheme): Boolean = theme == EVERYTHING
    fun summary(art: Int = Prefs.playerArtTheme, ctrl: Int = Prefs.playerCtrlTheme): String =
        if (art == ctrl) label(art) else "ジャケット: ${label(art)} / コントロール: ${label(ctrl)}"
}

/** Seekbar loudness waveform placement options. */
object WaveformPos {
    const val UPPER = 0
    const val LOWER = 1
    const val BOTH = 2

    fun label(pos: Int): String = when (pos) {
        UPPER -> "上側のみ"
        LOWER -> "下側のみ"
        else -> "両方"
    }
}

/** Real-time Audio Spectrum frequency mapping modes. */
object SpectrumLayout {
    const val LINEAR = 0        // Left = Bass, Right = Treble
    const val CENTER_ENERGY = 1 // Center = Sound Pressure tapering outward
    const val MIRROR = 2        // Line-symmetric mirror of Left-Bass -> Right-Treble
}

/** Real-time Audio Spectrum slider ranges, button presets & pure visual mapping helpers (unit-tested on JVM). */
object SpectrumParams {
    const val MIN_BARS = 16
    const val MAX_BARS = 96
    /** Expanded render ceiling so landscape keeps the exact same physical bar pitch & thickness as portrait. */
    const val MAX_RENDER_BARS = 240
    const val DEFAULT_BARS = 48
    val DENSITY_PRESETS = intArrayOf(28, 48, 76)

    const val MIN_GAP = 10
    const val MAX_GAP = 85
    const val DEFAULT_GAP = 50
    val GAP_PRESETS = intArrayOf(25, 50, 75)

    const val MIN_HEIGHT = 25
    const val MAX_HEIGHT = 100
    const val DEFAULT_HEIGHT = 82
    val HEIGHT_PRESETS = intArrayOf(45, 75, 100)

    const val MIN_OPACITY = 15
    const val MAX_OPACITY = 100
    const val DEFAULT_OPACITY = 55
    val OPACITY_PRESETS = intArrayOf(30, 55, 85)

    const val MIN_SMOOTH = 0
    const val MAX_SMOOTH = 100
    const val DEFAULT_SMOOTH = 20
    val SMOOTH_PRESETS = intArrayOf(15, 45, 80)

    /** Maps legacy 0/1/2 density tiers (28/48/76) or direct slider counts cleanly into [MIN_BARS..MAX_BARS]. */
    fun resolveBarCount(raw: Int): Int = when (raw) {
        0 -> 28
        1 -> 48
        2 -> 76
        else -> raw.coerceIn(MIN_BARS, MAX_BARS)
    }

    /**
     * Scales rendered bar count proportionally when canvas width exceeds [refPortraitWidthPx] (e.g. Landscape),
     * keeping physical bar pitch (dp), gap (dp), and bar thickness (dp) identical between Portrait and Landscape.
     */
    fun effectiveBarCount(canvasWidthPx: Float, refPortraitWidthPx: Float, configuredBars: Int): Int {
        val base = configuredBars.coerceIn(MIN_BARS, MAX_BARS)
        if (canvasWidthPx <= 1f || refPortraitWidthPx <= 1f) return base
        val ratio = (canvasWidthPx / refPortraitWidthPx).coerceAtLeast(1f)
        return (base * ratio + 0.5f).toInt().coerceIn(MIN_BARS, MAX_RENDER_BARS)
    }

    /** Linearly resamples [oldCount] values from [src] into [newCount] slots in [dst] (safe when src === dst via [scratch]). */
    fun resampleBands(src: FloatArray, oldCount: Int, dst: FloatArray, newCount: Int, scratch: FloatArray? = null) {
        val oc = oldCount.coerceIn(1, src.size)
        val nc = newCount.coerceIn(1, dst.size)
        if (oc == nc && src === dst) return
        val buf = if (src === dst) {
            if (scratch != null && scratch.size >= nc) scratch else FloatArray(nc)
        } else dst
        val maxOld = (oc - 1).coerceAtLeast(1).toFloat()
        val maxNew = (nc - 1).coerceAtLeast(1).toFloat()
        for (i in 0 until nc) {
            val pos = (i / maxNew) * maxOld
            val lo = pos.toInt().coerceIn(0, oc - 1)
            val hi = (lo + 1).coerceAtMost(oc - 1)
            val f = pos - lo
            buf[i] = src[lo] + (src[hi] - src[lo]) * f
        }
        if (buf !== dst) {
            for (i in 0 until nc) dst[i] = buf[i]
        }
    }

    /** Converts gap percentage [MIN_GAP..MAX_GAP] into bar width fraction of cell pitch. */
    fun barWidthRatio(gapPct: Int): Float = (1f - gapPct.coerceIn(MIN_GAP, MAX_GAP) / 100f).coerceIn(0.15f, 0.90f)

    /** Converts height percentage [MIN_HEIGHT..MAX_HEIGHT] into height scale factor [0.25..1.0]. */
    fun heightScale(heightPct: Int): Float = heightPct.coerceIn(MIN_HEIGHT, MAX_HEIGHT) / 100f

    /** Converts opacity percentage [MIN_OPACITY..MAX_OPACITY] into rendered backdrop alpha multiplier (~50% max). */
    fun opacityScale(opacityPct: Int): Float = (opacityPct.coerceIn(MIN_OPACITY, MAX_OPACITY) / 100f) * 0.50f

    /** Resets all Audio Spectrum visual customization parameters back to clean defaults. */
    fun resetDefaults() {
        Prefs.spectrumLayout = SpectrumLayout.LINEAR
        Prefs.spectrumMotionBlur = false
        Prefs.spectrumDensity = DEFAULT_BARS
        Prefs.spectrumGap = DEFAULT_GAP
        Prefs.spectrumHeight = DEFAULT_HEIGHT
        Prefs.spectrumOpacity = DEFAULT_OPACITY
        Prefs.spectrumSmoothPct = DEFAULT_SMOOTH
    }

    /** Finds the closest button preset index for a continuous slider value when switching Advanced Custom OFF. */
    fun nearestPresetIndex(value: Int, presets: IntArray): Int {
        var bestIdx = 0
        var bestDist = Int.MAX_VALUE
        for (i in presets.indices) {
            val d = kotlin.math.abs(value - presets[i])
            if (d < bestDist) { bestDist = d; bestIdx = i }
        }
        return bestIdx
    }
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

/** Pure policy for FLAG_KEEP_SCREEN_ON (car / desk dock mode). */
object ScreenWakePolicy {
    const val OFF = 0
    const val CHARGING = 1
    const val ALWAYS = 2

    fun shouldKeepOn(mode: Int, onlyPlaying: Boolean, isCharging: Boolean, isPlaying: Boolean): Boolean {
        val modeOk = when (mode) {
            ALWAYS -> true
            CHARGING -> isCharging
            else -> false
        }
        if (!modeOk) return false
        return !onlyPlaying || isPlaying
    }
}

/** Pure policy governing YouTube Music + SoundCloud + Local mode visibility and source chip display. */
object ServicePolicy {
    const val MODE_SWITCH = 0
    const val MODE_MIX = 1
    const val MODE_SINGLE = 2
    const val SVC_YTM = 0
    const val SVC_SC = 1
    const val SVC_LOCAL = 2

    fun ytmEnabled(mode: Int = Prefs.serviceMode, single: Int = Prefs.singleService): Boolean =
        mode != MODE_SINGLE || single == SVC_YTM

    fun scEnabled(mode: Int = Prefs.serviceMode, single: Int = Prefs.singleService): Boolean =
        mode != MODE_SINGLE || single == SVC_SC

    fun localEnabled(localPref: Boolean = Prefs.localMediaEnabled): Boolean = localPref

    /** Automatically hides source chips when restricted to a single service. */
    fun shouldShowSourceChip(mode: Int = Prefs.serviceMode, prefEnabled: Boolean = Prefs.showSourceChip): Boolean =
        prefEnabled && mode != MODE_SINGLE

    /** Returns SVC_YTM, SVC_SC, SVC_LOCAL (only when [localPref] is true), or -1 (all mixed). */
    fun effectiveBrowseService(
        mode: Int = Prefs.serviceMode,
        single: Int = Prefs.singleService,
        active: Int = Prefs.activeService,
        localPref: Boolean = Prefs.localMediaEnabled,
    ): Int = when (mode) {
        MODE_SINGLE -> if (single == SVC_LOCAL && !localPref) SVC_YTM else single
        MODE_MIX -> -1
        else -> {
            val maxSvc = if (localPref) SVC_LOCAL else SVC_SC
            active.coerceIn(SVC_YTM, maxSvc)
        }
    }

    fun modeLabel(mode: Int = Prefs.serviceMode, single: Int = Prefs.singleService): String = when (mode) {
        MODE_MIX -> "すべて混ぜる"
        MODE_SINGLE -> when (single) {
            SVC_SC -> "SoundCloud のみ"
            SVC_LOCAL -> "ローカルのみ"
            else -> "YouTube Music のみ"
        }
        else -> "モード切替"
    }
}
