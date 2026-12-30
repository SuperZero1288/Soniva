package app.soniva

/** Shared application preferences backed by a platform [PrefStore]. */
object Prefs {
    @Volatile private var store: PrefStore = MemoryPrefStore()

    // Lock-free real-time mirrors for audio PCM loop (zero PrefStore lock contention)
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

    fun init(prefStore: PrefStore) {
        store = prefStore
        rtDseeEnabled = prefStore.getBoolean("dsee_enabled", false)
        rtDseeMode = prefStore.getInt("dsee_mode", 0).coerceIn(0, 2)
        rtEqEnabled = prefStore.getBoolean("eq_enabled", false)
        rtEqPreset = prefStore.getInt("eq_preset", 0)
        rtEqCustomBands = prefStore.getString("eq_custom_bands", "0,0,0,0,0,0,0,0,0,0")
    }

    val prefStore: PrefStore get() = store

    private fun str(k: String, d: String = "") = store.getString(k, d)
    private fun put(k: String, v: Any?) {
        when (v) {
            null -> store.remove(k)
            is String -> store.putString(k, v)
            is Int -> store.putInt(k, v)
            is Boolean -> store.putBoolean(k, v)
            is Long -> store.putLong(k, v)
            is Float -> store.putFloat(k, v)
        }
    }

    var setupDone: Boolean get() = store.getBoolean("setup_done", false); set(v) = put("setup_done", v)
    var lastSetupStamp: Long get() = store.getLong("last_setup_stamp", 0L); set(v) = put("last_setup_stamp", v)
    var lastAppVersion: String get() = str("last_app_version"); set(v) = put("last_app_version", v)
    /** Automatically check GitHub Releases for newer Soniva versions on app launch (default ON). */
    var autoUpdateCheck: Boolean get() = store.getBoolean("auto_update_check", true); set(v) = put("auto_update_check", v)
    /** Epoch millis of the last completed GitHub Releases update check (throttles background checks). */
    var lastAutoUpdateCheckMs: Long get() = store.getLong("last_auto_update_check_ms", 0L); set(v) = put("last_auto_update_check_ms", v)
    /** Release tag explicitly skipped by the user from an automatic update prompt (manual checks still display it). */
    var skippedUpdateTag: String get() = str("skipped_update_tag"); set(v) = put("skipped_update_tag", v)
    var stopOnTaskKill: Boolean get() = store.getBoolean("stop_on_task_kill", true); set(v) = put("stop_on_task_kill", v)
    /** 0 = system, 1 = light, 2 = dark */
    var themeMode: Int get() = store.getInt("theme_mode", 2); set(v) = put("theme_mode", v)
    var seedColor: Int get() = store.getInt("seed", 0xFF6750A4.toInt()); set(v) = put("seed", v)
    /** Android 9 (API 28) and below default Material blur OFF; Android 10+ (API 29+) and Desktop default ON. */
    fun defaultBlurForSdk(sdkInt: Int = SonivaRuntime.platform.sdkInt): Boolean = sdkInt >= 29

    var dynamicPlayer: Boolean get() = store.getBoolean("dyn_player", true); set(v) = put("dyn_player", v)
    var blur: Boolean get() = store.getBoolean("blur", defaultBlurForSdk()); set(v) = put("blur", v)
    var landscapeEnabled: Boolean get() = store.getBoolean("landscape_enabled", true); set(v) = put("landscape_enabled", v)
    var hideStatusBarLandscape: Boolean get() = store.getBoolean("hide_sb_landscape", true); set(v) = put("hide_sb_landscape", v)
    var lowQuality: Boolean get() = store.getBoolean("low_quality", false); set(v) = put("low_quality", v)
    var normalizeAudio: Boolean get() = store.getBoolean("normalize_audio", true); set(v) = put("normalize_audio", v)
    var dseeEnabled: Boolean
        get() = rtDseeEnabled
        set(v) { rtDseeEnabled = v; put("dsee_enabled", v) }
    /** 0 = Natural (ナチュラル), 1 = Clear (クリア), 2 = Dynamic (ダイナミック) */
    var dseeMode: Int
        get() = rtDseeMode
        set(v) { val c = v.coerceIn(0, 2); rtDseeMode = c; put("dsee_mode", c) }
    var eqEnabled: Boolean
        get() = rtEqEnabled
        set(v) { rtEqEnabled = v; put("eq_enabled", v) }
    /** 0..11 = built-in EqPresets, <= -100 = saved CustomEqStore preset (-1 = legacy custom) */
    var eqPreset: Int
        get() = rtEqPreset
        set(v) { rtEqPreset = v; put("eq_preset", v) }
    /** 10 comma-separated dB values (-12..+12) for 31Hz..16kHz (active custom curve mirror) */
    var eqCustomBands: String
        get() = rtEqCustomBands
        set(v) { rtEqCustomBands = v; put("eq_custom_bands", v) }
    /** JSON array of user-saved custom EQ cards (id, name, colorIdx, bandsRaw) */
    var eqSavedCustomsJson: String get() = str("eq_saved_customs", "[]"); set(v) = put("eq_saved_customs", v)
    /** false = single-slider lock mode (1本ずつ, default), true = horizontal swipe curve-draw mode (曲線描き) */
    var eqCurveMode: Boolean get() = store.getBoolean("eq_curve_mode", false); set(v) = put("eq_curve_mode", v)
    var skipOutroSilence: Boolean get() = store.getBoolean("skip_outro_silence", true); set(v) = put("skip_outro_silence", v)
    var seekStepSec: Int get() = store.getInt("seek_step_sec", 5).coerceIn(1, 60); set(v) = put("seek_step_sec", v.coerceIn(1, 60))
    /** 0 auto, 1 direct mp4, 2 adts remux */
    var streamMode: Int get() = store.getInt("stream_mode", 0); set(v) = put("stream_mode", v)
    /** 0 ja-JP, 1 en-US, 2 system */
    var contentRegion: Int get() = store.getInt("content_region", 0); set(v) = put("content_region", v)

    var ytCookie: String get() = str("yt_cookie"); set(v) = put("yt_cookie", v)
    var ytOAuthAccess: String get() = str("yt_oauth_access"); set(v) = put("yt_oauth_access", v)
    var ytOAuthRefresh: String get() = str("yt_oauth_refresh"); set(v) = put("yt_oauth_refresh", v)
    var ytOAuthExpiry: Long get() = store.getLong("yt_oauth_exp", 0L); set(v) = put("yt_oauth_exp", v)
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
    var discordRpc: Boolean get() = store.getBoolean("dc_rpc", true); set(v) = put("dc_rpc", v)
    var discordAppId: String get() = str("dc_app"); set(v) = put("dc_app", v)
    /** 0 = Soniva・[YTM/SC] (default), 1 = 作曲者・曲名, 2 = カスタム */
    var discordActivityMode: Int get() = store.getInt("dc_act_mode", 0); set(v) = put("dc_act_mode", v)
    var discordActivityName: String get() = str("dc_act_name", "Soniva"); set(v) = put("dc_act_name", v)
    var discordForcePriority: Boolean get() = store.getBoolean("dc_force_prio", true); set(v) = put("dc_force_prio", v)
    var discordShowArt: Boolean get() = store.getBoolean("dc_show_art", true); set(v) = put("dc_show_art", v)
    var discordShowTitle: Boolean get() = store.getBoolean("dc_show_title", true); set(v) = put("dc_show_title", v)
    var discordShowArtist: Boolean get() = store.getBoolean("dc_show_artist", true); set(v) = put("dc_show_artist", v)
    var discordShowAlbum: Boolean get() = store.getBoolean("dc_show_album", true); set(v) = put("dc_show_album", v)
    var discordShowTimestamps: Boolean get() = store.getBoolean("dc_show_ts", true); set(v) = put("dc_show_ts", v)
    var discordBtnYtm: Boolean get() = store.getBoolean("dc_btn_ytm", true); set(v) = put("dc_btn_ytm", v)
    var discordBtnSc: Boolean get() = store.getBoolean("dc_btn_sc", true); set(v) = put("dc_btn_sc", v)
    var discordBtnSoniva: Boolean get() = store.getBoolean("dc_btn_soniva", false); set(v) = put("dc_btn_soniva", v)
    /** 0 = Sonivaで聴く, 1 = Sonivaをインストール */
    var discordBtnSonivaMode: Int get() = store.getInt("dc_btn_soniva_mode", 0); set(v) = put("dc_btn_soniva_mode", v)
    var discordSonivaUrl: String get() = str("dc_soniva_url"); set(v) = put("dc_soniva_url", v)

    var scClientId: String get() = str("sc_cid"); set(v) = put("sc_cid", v)
    var scToken: String get() = str("sc_token"); set(v) = put("sc_token", v)
    var scUserId: Long get() = store.getLong("sc_uid", 0L); set(v) = put("sc_uid", v)
    var scName: String get() = str("sc_name"); set(v) = put("sc_name", v)
    var scAvatar: String get() = str("sc_avatar"); set(v) = put("sc_avatar", v)
    var scAccountsJson: String get() = str("sc_accounts", "[]"); set(v) = put("sc_accounts", v)
    val scLoggedIn get() = scToken.isNotEmpty()

    /** 0 = mode switch, 1 = mix both (default), 2 = single service only */
    var serviceMode: Int get() = store.getInt("service_mode", ServicePolicy.MODE_MIX); set(v) = put("service_mode", v)
    /** Used when serviceMode == 2: 0 = YouTube Music, 1 = SoundCloud */
    var singleService: Int get() = store.getInt("single_service", 0); set(v) = put("single_service", v)
    /** Active mode when serviceMode == 0: 0 = YT(M), 1 = SoundCloud, 2 = Local */
    var activeService: Int get() = store.getInt("active_service", 0).coerceIn(0, 2); set(v) = put("active_service", v.coerceIn(0, 2))
    /** Show YTM / SoundCloud source badge chips on PlayerView & track lists (auto-hidden in single-service mode). */
    var showSourceChip: Boolean get() = store.getBoolean("show_source_chip", true); set(v) = put("show_source_chip", v)
    /** Master visibility toggle for on-device local audio files across the entire app (default OFF). */
    var localMediaEnabled: Boolean
        get() = store.getBoolean("local_media_enabled", false)
        set(v) = put("local_media_enabled", v)
    /** Multi-select toggle bitmask for Speed Dial sources (1 = YT(M), 2 = SC, 4 = Local; default 7 = all available ON). */
    var speedDialMask: Int
        get() = store.getInt("speed_dial_mask", 7) and 7
        set(v) = put("speed_dial_mask", v and 7)
    /** Speed Dial vertical row count (1..4, default 2). */
    var speedDialRows: Int
        get() = store.getInt("speed_dial_rows", 2).coerceIn(1, 4)
        set(v) = put("speed_dial_rows", v.coerceIn(1, 4))
    /** Speed Dial layout mode: false = free horizontal scroll with Dice at the end (default), true = paged snapping. */
    var speedDialPaged: Boolean
        get() = store.getBoolean("speed_dial_paged", false)
        set(v) = put("speed_dial_paged", v)
    /** When Speed Dial is in paged mode: true = square NxN grid matching row count, false = standard column count. */
    var speedDialSquarePage: Boolean
        get() = store.getBoolean("speed_dial_square_page", true)
        set(v) = put("speed_dial_square_page", v)
    /** Jackets of the Speed Dial last shown on Home, for the widget (which runs without the Home screen). */
    var speedDialThumbs: List<String>
        get() = str("speed_dial_thumbs").split('\n').filter { it.isNotEmpty() }
        set(v) = put("speed_dial_thumbs", v.joinToString("\n"))
    /** Home category card background style: 0 = none (default), 1 = accent color, 2 = neutral gray. */
    var homeCategoryBg: Int
        get() = store.getInt("home_category_bg", 0).coerceIn(0, 2)
        set(v) = put("home_category_bg", v.coerceIn(0, 2))
    /** Persisted Home tab section ordering, hidden flags, and optional per-category background override (JSON array). */
    var homeLayoutJson: String
        get() = str("home_layout_json", "[]")
        set(v) = put("home_layout_json", v)
    /** Center-align lyrics lines in Now Playing (default false = left-aligned). */
    var lyricsCenterAlign: Boolean
        get() = store.getBoolean("lyrics_center_align", false)
        set(v) = put("lyrics_center_align", v)
    /** Lyrics font size level: 0 = 小 (0.84x), 1 = 標準 (1.00x, default), 2 = 大 (1.16x), 3 = 特大 (1.32x). */
    var lyricsFontSize: Int
        get() = store.getInt("lyrics_font_size", 1).coerceIn(0, 3)
        set(v) = put("lyrics_font_size", v.coerceIn(0, 3))
    /** Separate cover-display lyrics alignment (default true = centered on flip cover displays). */
    var coverLyricsCenterAlign: Boolean
        get() = store.getBoolean("cover_lyrics_center_align", true)
        set(v) = put("cover_lyrics_center_align", v)
    /** Separate cover-display lyrics font size level (0..3, default 1 = 標準). */
    var coverLyricsFontSize: Int
        get() = store.getInt("cover_lyrics_font_size", 1).coerceIn(0, 3)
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
    var keepScreenOnMode: Int get() = store.getInt("keep_screen_mode", 0); set(v) = put("keep_screen_mode", v)
    var keepScreenOnOnlyPlaying: Boolean get() = store.getBoolean("keep_screen_playing", true); set(v) = put("keep_screen_playing", v)

    var bpmArcadeIndexUpdatedMs: Long get() = store.getLong("bpm_arcade_idx_ms", 0L); set(v) = put("bpm_arcade_idx_ms", v)
    /** Opt-in HOME launcher mode for dedicated audio-player devices (disabled by default so Home never prompts). */
    var launcherMode: Boolean get() = store.getBoolean("launcher_mode", false); set(v) = put("launcher_mode", v)
    /** App-wide design theme: 0 = Material (M3 Expressive), 1 = Solid (Apple Music inspired), 2 = Everything (Nothing OS inspired), 3 = Graphite. */
    var appTheme: Int get() = store.getInt("app_theme", AppTheme.MATERIAL); set(v) = put("app_theme", v)
    /** Bottom tab bar design: 0 = Default (Material-style buttons on gradient across all themes), 1 = Floating dock. */
    var tabBarStyle: Int get() = store.getInt("tab_bar_style", TabBarStyle.DEFAULT).coerceIn(0, 1); set(v) = put("tab_bar_style", v.coerceIn(0, 1))
    /** Now Playing artwork style: 0 = Material (rounded card), 1 = Solid (full-bleed feathered), 2 = Lean (sharp square). */
    var playerArtTheme: Int get() = store.getInt("player_art_theme", PlayerTheme.MATERIAL); set(v) = put("player_art_theme", v)
    /** Now Playing controls style: 0 = Material (M3E pills & wavy seek), 1 = Solid (minimal bold), 2 = Lean (outlined rings & hairline seek). */
    var playerCtrlTheme: Int get() = store.getInt("player_ctrl_theme", PlayerTheme.MATERIAL); set(v) = put("player_ctrl_theme", v)
    /** Optional loudness waveform along the Now Playing seekbar (default OFF). */
    var seekWaveform: Boolean get() = store.getBoolean("seek_waveform", false); set(v) = put("seek_waveform", v)
    /** Seekbar waveform placement: 0 = Upper only, 1 = Lower only, 2 = Both (mirrored). */
    var seekWaveformPos: Int get() = store.getInt("seek_waveform_pos", WaveformPos.BOTH); set(v) = put("seek_waveform_pos", v)
    /** Real-time Wide-Backdrop Audio Spectrum bars on Now Playing (default OFF). */
    var spectrumEnabled: Boolean
        get() = store.getBoolean("spectrum_enabled", false)
        set(v) = put("spectrum_enabled", v)
    /** Spectrum frequency layout: 0 = Bass->Treble, 1 = Center Pressure, 2 = Symmetric Mirror. */
    var spectrumLayout: Int
        get() = store.getInt("spectrum_layout", SpectrumLayout.LINEAR).coerceIn(0, 2)
        set(v) = put("spectrum_layout", v.coerceIn(0, 2))
    /** Spectrum bar count (16..96, default 48; auto-migrates legacy 0/1/2 density tiers to 28/48/76). */
    var spectrumDensity: Int
        get() = SpectrumParams.resolveBarCount(store.getInt("spectrum_density", SpectrumParams.DEFAULT_BARS))
        set(v) = put("spectrum_density", v.coerceIn(SpectrumParams.MIN_BARS, SpectrumParams.MAX_BARS))
    /** Spectrum inter-bar gap percentage (10..85%, default 50%). */
    var spectrumGap: Int
        get() = store.getInt("spectrum_gap", SpectrumParams.DEFAULT_GAP).coerceIn(SpectrumParams.MIN_GAP, SpectrumParams.MAX_GAP)
        set(v) = put("spectrum_gap", v.coerceIn(SpectrumParams.MIN_GAP, SpectrumParams.MAX_GAP))
    /** Spectrum bar height percentage of backdrop area (25..100%, default 82%). */
    var spectrumHeight: Int
        get() = store.getInt("spectrum_height", SpectrumParams.DEFAULT_HEIGHT).coerceIn(SpectrumParams.MIN_HEIGHT, SpectrumParams.MAX_HEIGHT)
        set(v) = put("spectrum_height", v.coerceIn(SpectrumParams.MIN_HEIGHT, SpectrumParams.MAX_HEIGHT))
    /** Spectrum bar opacity percentage (15..100%, default 55%). */
    var spectrumOpacity: Int
        get() = store.getInt("spectrum_opacity", SpectrumParams.DEFAULT_OPACITY).coerceIn(SpectrumParams.MIN_OPACITY, SpectrumParams.MAX_OPACITY)
        set(v) = put("spectrum_opacity", v.coerceIn(SpectrumParams.MIN_OPACITY, SpectrumParams.MAX_OPACITY))
    /** Spectrum smoothness percentage (0 = ultra-snappy .. 100 = silky smooth; migrates legacy 0/1 toggle cleanly). */
    var spectrumSmoothPct: Int
        get() = if (store.contains("spectrum_smooth_pct")) {
            store.getInt("spectrum_smooth_pct", SpectrumParams.DEFAULT_SMOOTH).coerceIn(SpectrumParams.MIN_SMOOTH, SpectrumParams.MAX_SMOOTH)
        } else {
            if (store.getInt("spectrum_smooth", 0) == 1) 80 else SpectrumParams.DEFAULT_SMOOTH
        }
        set(v) = put("spectrum_smooth_pct", v.coerceIn(SpectrumParams.MIN_SMOOTH, SpectrumParams.MAX_SMOOTH))
    /** Spectrum vertical motion-blur afterimage trails (default OFF). */
    var spectrumMotionBlur: Boolean
        get() = store.getBoolean("spectrum_motion_blur", false)
        set(v) = put("spectrum_motion_blur", v)
    /** Advanced Custom toggle for Audio Spectrum: OFF = button presets, ON = precision sliders (default OFF). */
    var spectrumAdvanced: Boolean
        get() = store.getBoolean("spectrum_advanced", false)
        set(v) = put("spectrum_advanced", v)
    /** Selected home screen launcher icon colorway (0 = バイオレット default .. 8 = フロスト). */
    var appIconStyle: Int get() = store.getInt("app_icon_style", 0).coerceIn(0, 8); set(v) = put("app_icon_style", v.coerceIn(0, 8))
}
