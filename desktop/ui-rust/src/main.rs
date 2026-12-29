#![cfg_attr(all(not(debug_assertions), target_os = "windows"), windows_subsystem = "windows")]

mod chrome;
mod engine;
mod material;
mod model;
mod motion;
mod player;
mod screens;
mod settings;
mod win_wm;

use chrome::{view_bottom_dock, view_setup_overlay, view_snack, view_titlebar, view_update_dialog};
use engine::{EngineClient, EngineEvent, engine_subscription};
use iced::keyboard::{self, Key, key::Named};
use iced::widget::image::Handle as ImgHandle;
use iced::widget::{container, stack};
use iced::{Background, Element, Length, Padding, Size, Subscription, Task, Theme, window};
use material::{
    FONT_GENZEN, FONT_GEIST_MONO, FONT_GEIST_REGULAR, FONT_GEIST_SEMIBOLD, FONT_SANS,
    MaterialScheme, make_blurred_backdrop_handle,
};
use model::{BrowseData, EngineState, HomeData, LibraryData, SearchData, Shelf, Song};
use motion::{MotionBox, Spring};
use serde_json::{Value, json};
use std::collections::{HashMap, HashSet};
use std::time::{Duration, Instant};

const APP_ICON_ICO: &[u8] = include_bytes!("../../icons/soniva.ico");

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum DesktopTab {
    Home,
    Search,
    Library,
    Settings,
}

impl DesktopTab {
    fn order(self) -> i32 {
        match self {
            DesktopTab::Home => 0,
            DesktopTab::Search => 1,
            DesktopTab::Library => 2,
            DesktopTab::Settings => 3,
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum LibraryTab {
    Ytm,
    SoundCloud,
    Local,
    History,
    Setlists,
}

impl LibraryTab {
    fn order(self) -> i32 {
        match self {
            LibraryTab::Ytm => 0,
            LibraryTab::SoundCloud => 1,
            LibraryTab::Local => 2,
            LibraryTab::History => 3,
            LibraryTab::Setlists => 4,
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum PlayerSubTab {
    Queue,
    Lyrics,
    Related,
}

impl PlayerSubTab {
    fn order(self) -> i32 {
        match self {
            PlayerSubTab::Queue => 0,
            PlayerSubTab::Lyrics => 1,
            PlayerSubTab::Related => 2,
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum PlayerPopup {
    Output,
    Bpm,
    Quick,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum SettingsPage {
    Appearance,
    Accounts,
    Playback,
    Equalizer,
    Discord,
    About,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum LaunchOverlay {
    InitialSetup,
    UpdateComplete,
}

#[derive(Debug, Clone)]
pub enum Message {
    Noop,
    Engine(EngineEvent),
    FrameTick(Instant),
    WindowIdReady(Option<window::Id>, Option<u64>),
    WindowOpened(window::Id, Size),
    WindowResized(Size),
    WindowDrag,
    WindowMinimize,
    WindowToggleMaximize,
    WindowClose,

    SelectTab(DesktopTab),
    ExpandPlayer,
    CollapsePlayer,

    TogglePlay,
    NextTrack,
    PrevTrack,
    CommitJacketSwipe(i32),
    SeekScrub(f32, bool),
    SeekToMs(i64),
    ToggleShuffle,
    CycleRepeat,
    ToggleLikeCurrent,

    SetVolume(f32),
    VolumeHover(bool),
    VolumeWheel(f32),
    ToggleMute,

    RefreshHome,
    HomeLoaded(Result<HomeData, String>),
    SelectMood(Option<String>),
    ToggleSpeedDialBit(i32),
    SetMixPage(usize, usize),
    PlaySpeedDialRandom,

    OpenBrowse(String, String),
    BrowseLoaded(Result<BrowseData, String>),
    CloseBrowse,

    SearchInputChanged(String),
    SuggestionsLoaded(String, Vec<String>),
    SubmitSearch(String),
    SearchLoaded(Result<SearchData, String>),
    ClearSearch,
    SetSearchFilter(usize),
    ClearRecentSearches,

    SelectLibraryTab(LibraryTab),
    RefreshLibrary,
    LibraryLoaded(Result<LibraryData, String>),
    NewSetlistNameChanged(String),
    CreateSetlist,
    PlaySetlist(String),
    DeleteSetlist(String),

    PlayQueue(Vec<Song>, usize, String),
    PlayQueueShuffled(Vec<Song>, String),
    PlayRadio(Song),
    QueuePlayNext(Song),
    QueueAddEnd(Song),
    QueueJump(usize),
    QueueRemove(usize),

    TogglePlayerSubTab(PlayerSubTab),
    RelatedLoaded(String, Result<Vec<Shelf>, String>),
    TogglePlayerPopup(PlayerPopup),
    ClosePlayerPopup,
    SelectOutputDevice(String),
    OpenEqFromPlayer,
    PickImportLyrics,
    ReloadLyrics,
    DeleteLocalLyrics,

    OpenSettingsPage(Option<SettingsPage>),
    TogglePreviewOrientation,
    SetPrefInt(&'static str, i32),
    SetPrefBool(&'static str, bool),

    ToggleAccSection(usize),
    StartYtmLogin,
    CancelYtmLogin,
    SwitchYtmAccount(String),
    RemoveYtmAccount(String),
    YtmCookieChanged(String),
    SubmitYtmCookie,
    LogoutYtm,
    ScTokenChanged(String),
    SubmitScToken,
    LogoutSc,

    PickLocalFolder,
    RemoveLocalFolder(String),
    PickLocalAudioFile,

    EqBandChanged(usize, f32),
    ResetEqFlat,
    SelectEqPreset(i32, Vec<f32>),
    EqNewNameChanged(String),
    SetEqNewColorIdx(usize),
    CreateCustomEq,
    DeleteCustomEq(i32),

    ReconnectDiscord,
    DiscordCustomNameChanged(String),
    ApplyDiscordCustomName,

    CheckUpdates,
    ClearCache,
    OpenExternalUrl(String),
    OpenInitialSetup,
    FinishSetup,
    DismissUpdateDialog,

    ArtFetched(String, bool, Option<Vec<u8>>),
    ActionDone(Result<Value, String>, Option<String>),
    KeyEvent(keyboard::Event),
}

pub struct App {
    pub client: Option<EngineClient>,
    pub connected: bool,
    pub engine_status: String,
    pub engine_state: EngineState,

    pub win_id: Option<window::Id>,
    pub raw_win_id: Option<u64>,
    pub win_size: Size,
    pub maximized: bool,
    pub last_wm_managed: Option<bool>,
    pub setup_checked: bool,

    pub active_tab: DesktopTab,
    pub library_tab: LibraryTab,
    pub player_subtab: Option<PlayerSubTab>,
    pub player_popup: Option<PlayerPopup>,
    pub settings_page: Option<SettingsPage>,
    pub launch_overlay: Option<LaunchOverlay>,
    pub show_update_dialog: bool,

    pub home: HomeData,
    pub home_loading: bool,
    pub active_mood: Option<String>,
    pub mix_pages: HashMap<usize, usize>,

    pub browse: Option<BrowseData>,
    pub browse_loading: bool,

    pub search_query: String,
    pub search_submitted_query: String,
    pub search_suggestions: Vec<String>,
    pub search_filter: usize,
    pub search_data: SearchData,
    pub search_loading: bool,
    pub recent_searches: Vec<String>,

    pub library: LibraryData,
    pub new_setlist_name: String,

    pub related_shelves: Vec<Shelf>,
    pub related_for_id: String,
    pub related_loading: bool,

    pub art_cache: HashMap<String, ImgHandle>,
    pub art_blurred_cache: HashMap<String, ImgHandle>,
    pub art_inflight: HashSet<String>,
    pub current_art_url: String,
    pub current_art_handle: Option<ImgHandle>,
    pub current_art_blurred_handle: Option<ImgHandle>,

    pub live_pos_ms: i64,
    pub live_buf_pct: f32,
    pub live_bpm_est: bool,
    pub scrub_fraction: Option<f32>,
    pub wave_phase: f32,
    pub anim_time: f32,
    pub last_frame_at: Option<Instant>,

    pub spec_target: Vec<f32>,
    pub spec_live: Vec<f32>,
    pub spec_t1: Vec<f32>,
    pub spec_t2: Vec<f32>,
    pub spec_t3: Vec<f32>,

    pub muted: bool,
    pub pre_mute_vol: f32,
    pub vol_hovered: bool,
    pub vol_hide_at: Option<Instant>,

    // Springs driving every Material 3 Expressive transition at 120-240 Hz
    pub expand_spring: Spring,
    pub tab_slide_spring: Spring,
    pub lib_slide_spring: Spring,
    pub settings_slide_spring: Spring,
    pub player_subtab_slide: Spring,
    pub pause_dim_spring: Spring,
    pub swipe_tx_spring: Spring,
    pub swipe_pending_dir: i32,
    pub vol_chip_alpha: Spring,
    pub vol_odo_spring: Spring,
    pub bpm_odo_spring: Spring,
    pub snack_spring: Spring,
    pub snack_text: String,
    pub snack_hide_at: Option<Instant>,
    pub preview_landscape: bool,
    pub preview_land_spring: Spring,

    // Smooth Material color-scheme cross-fade morphing
    pub core_prev: MaterialScheme,
    pub core_target: MaterialScheme,
    pub player_prev: MaterialScheme,
    pub player_target: MaterialScheme,
    pub scheme_morph: Spring,

    // Settings inputs & inline accordions
    pub acc_saved_open: bool,
    pub acc_google_open: bool,
    pub acc_cookie_open: bool,
    pub acc_sc_open: bool,
    pub ytm_cookie_input: String,
    pub sc_token_input: String,
    pub dc_custom_name: String,

    pub eq_bands: [f32; 10],
    pub eq_new_name: String,
    pub eq_new_color_idx: usize,
}

impl App {
    fn boot() -> (Self, Task<Message>) {
        let state = EngineState::default();
        let core_s = MaterialScheme::from(&state.core_scheme);
        let player_s = MaterialScheme::from(&state.player_scheme);
        let app = Self {
            client: None,
            connected: false,
            engine_status: "エンジン起動中…".into(),
            engine_state: state,

            win_id: None,
            raw_win_id: None,
            win_size: Size::new(1360.0, 840.0),
            maximized: false,
            last_wm_managed: None,
            setup_checked: false,

            active_tab: DesktopTab::Home,
            library_tab: LibraryTab::Ytm,
            player_subtab: None,
            player_popup: None,
            settings_page: None,
            launch_overlay: None,
            show_update_dialog: false,

            home: HomeData::default(),
            home_loading: true,
            active_mood: None,
            mix_pages: HashMap::new(),

            browse: None,
            browse_loading: false,

            search_query: String::new(),
            search_submitted_query: String::new(),
            search_suggestions: Vec::new(),
            search_filter: 0,
            search_data: SearchData::default(),
            search_loading: false,
            recent_searches: Vec::new(),

            library: LibraryData::default(),
            new_setlist_name: String::new(),

            related_shelves: Vec::new(),
            related_for_id: String::new(),
            related_loading: false,

            art_cache: HashMap::new(),
            art_blurred_cache: HashMap::new(),
            art_inflight: HashSet::new(),
            current_art_url: String::new(),
            current_art_handle: None,
            current_art_blurred_handle: None,

            live_pos_ms: 0,
            live_buf_pct: 0.0,
            live_bpm_est: false,
            scrub_fraction: None,
            wave_phase: 0.0,
            anim_time: 0.0,
            last_frame_at: None,

            spec_target: vec![0.0; 36],
            spec_live: vec![0.0; 36],
            spec_t1: vec![0.0; 36],
            spec_t2: vec![0.0; 36],
            spec_t3: vec![0.0; 36],

            muted: false,
            pre_mute_vol: 1.0,
            vol_hovered: false,
            vol_hide_at: None,

            expand_spring: Spring::liquid(0.0),
            tab_slide_spring: Spring::spatial_fast(0.0),
            lib_slide_spring: Spring::spatial_fast(0.0),
            settings_slide_spring: Spring::spatial_fast(0.0),
            player_subtab_slide: Spring::spatial_fast(0.0),
            pause_dim_spring: Spring::spatial_default(0.0),
            swipe_tx_spring: Spring::spatial_fast(0.0),
            swipe_pending_dir: 0,
            vol_chip_alpha: Spring::spatial_fast(0.0),
            vol_odo_spring: Spring::spatial_fast(100.0),
            bpm_odo_spring: Spring::liquid_soft(0.0),
            snack_spring: Spring::spatial_default(0.0),
            snack_text: String::new(),
            snack_hide_at: None,
            preview_landscape: true,
            preview_land_spring: Spring::liquid(1.0),

            core_prev: core_s,
            core_target: core_s,
            player_prev: player_s,
            player_target: player_s,
            scheme_morph: Spring::theme_morph(1.0),

            acc_saved_open: true,
            acc_google_open: true,
            acc_cookie_open: false,
            acc_sc_open: false,
            ytm_cookie_input: String::new(),
            sc_token_input: String::new(),
            dc_custom_name: String::new(),

            eq_bands: [0.0; 10],
            eq_new_name: String::new(),
            eq_new_color_idx: 0,
        };

        let init_win = window::oldest().and_then(|id| {
            window::raw_id::<Message>(id).map(move |raw| Message::WindowIdReady(Some(id), Some(raw)))
        });
        (app, init_win)
    }

    pub fn active_core_scheme(&self) -> MaterialScheme {
        MaterialScheme::lerp(&self.core_prev, &self.core_target, self.scheme_morph.value)
    }

    pub fn active_player_scheme(&self) -> MaterialScheme {
        MaterialScheme::lerp(&self.player_prev, &self.player_target, self.scheme_morph.value)
    }

    fn title(&self) -> String {
        if let Some(s) = &self.engine_state.current {
            format!("{} — Soniva", s.t)
        } else {
            "Soniva".into()
        }
    }

    fn theme(&self) -> Theme {
        if self.active_core_scheme().dark { Theme::Dark } else { Theme::Light }
    }

    fn scale_factor(&self) -> f32 {
        match self.engine_state.prefs.desktop_ui_scale_idx {
            0 => 1.00,
            2 => 1.28,
            _ => 1.16,
        }
    }

    fn needs_frame_tick(&self) -> bool {
        self.expand_spring.is_active()
            || self.tab_slide_spring.is_active()
            || self.lib_slide_spring.is_active()
            || self.settings_slide_spring.is_active()
            || self.player_subtab_slide.is_active()
            || self.pause_dim_spring.is_active()
            || self.swipe_tx_spring.is_active()
            || self.swipe_pending_dir != 0
            || self.vol_chip_alpha.is_active()
            || self.vol_odo_spring.is_active()
            || self.bpm_odo_spring.is_active()
            || self.snack_spring.is_active()
            || self.preview_land_spring.is_active()
            || self.scheme_morph.is_active()
            || self.snack_hide_at.is_some()
            || self.vol_hide_at.is_some()
            || (self.expand_spring.value > 0.04 && self.engine_state.playing)
            || (self.active_tab == DesktopTab::Settings
                && self.settings_page == Some(SettingsPage::Appearance)
                && self.engine_state.prefs.spectrum_enabled)
    }

    fn subscription(&self) -> Subscription<Message> {
        let mut subs = vec![
            engine_subscription().map(Message::Engine),
            window::events().filter_map(|(id, ev)| match ev {
                window::Event::Resized(sz) => Some(Message::WindowResized(sz)),
                window::Event::Opened { size, .. } => Some(Message::WindowOpened(id, size)),
                window::Event::CloseRequested => Some(Message::WindowClose),
                _ => None,
            }),
            keyboard::listen().map(Message::KeyEvent),
        ];
        if self.needs_frame_tick() {
            subs.push(window::frames().map(Message::FrameTick));
        }
        Subscription::batch(subs)
    }

    fn show_snack(&mut self, msg: impl Into<String>) {
        self.snack_text = msg.into();
        self.snack_spring.set_target(1.0);
        self.snack_hide_at = Some(Instant::now() + Duration::from_millis(2400));
    }

    fn post_cmd(&self, payload: Value, snack_ok: Option<&str>) -> Task<Message> {
        let Some(c) = self.client.clone() else {
            return Task::none();
        };
        let ok_msg = snack_ok.map(str::to_string);
        Task::perform(async move { c.post_action(payload).await }, move |r| {
            Message::ActionDone(r, ok_msg)
        })
    }

    fn queue_art_fetches(&mut self, urls: Vec<(String, u32, bool)>) -> Task<Message> {
        let Some(c) = self.client.clone() else {
            return Task::none();
        };
        let mut tasks = Vec::new();
        for (url, sz, want_seed) in urls {
            if url.is_empty() {
                continue;
            }
            if !want_seed && self.art_cache.contains_key(&url) {
                continue;
            }
            let key = format!("{url}|{want_seed}");
            if !self.art_inflight.insert(key) {
                continue;
            }
            let cl = c.clone();
            let u = url.clone();
            tasks.push(Task::perform(
                async move { cl.get_art_bytes(&u, sz, want_seed).await.ok() },
                move |bytes| Message::ArtFetched(url, want_seed, bytes),
            ));
        }
        Task::batch(tasks)
    }

    fn sync_eq_bands_from_state(&mut self) {
        let raw = &self.engine_state.prefs.eq_custom_bands;
        if let Some(parsed) = parse_eq_bands_csv(raw) {
            self.eq_bands = parsed;
            return;
        }
        let pid = self.engine_state.prefs.eq_preset;
        if let Some(p) = self
            .engine_state
            .eq_builtins
            .iter()
            .chain(self.engine_state.eq_customs.iter())
            .find(|e| e.id == pid)
        {
            for i in 0..10 {
                self.eq_bands[i] = p.bands.get(i).copied().unwrap_or(0.0);
            }
        }
    }

    fn update(&mut self, msg: Message) -> Task<Message> {
        match msg {
            Message::Noop => Task::none(),

            Message::WindowOpened(id, sz) => {
                if sz.width > 100.0 && sz.height > 100.0 {
                    self.win_size = sz;
                }
                self.win_id = Some(id);
                window::raw_id::<Message>(id)
                    .map(move |raw| Message::WindowIdReady(Some(id), Some(raw)))
            }

            Message::WindowIdReady(wid, raw) => {
                self.win_id = wid;
                self.raw_win_id = raw;
                if let Some(r) = raw {
                    let wm = self.engine_state.prefs.desktop_wm_managed;
                    self.last_wm_managed = Some(wm);
                    win_wm::init_and_show_window(r, wm, 1360, 840);
                }
                Task::none()
            }

            Message::WindowResized(sz) => {
                if sz.width > 100.0 && sz.height > 100.0 {
                    self.win_size = sz;
                }
                Task::none()
            }

            Message::WindowDrag => {
                self.win_id.map(window::drag).unwrap_or_else(Task::none)
            }

            Message::WindowMinimize => {
                if let Some(r) = self.raw_win_id {
                    if win_wm::minimize_window(r) {
                        return Task::none();
                    }
                }
                self.win_id.map(|id| window::minimize(id, true)).unwrap_or_else(Task::none)
            }

            Message::WindowToggleMaximize => {
                self.maximized = !self.maximized;
                if let Some(r) = self.raw_win_id {
                    if win_wm::toggle_custom_maximize(
                        r,
                        self.engine_state.prefs.desktop_wm_managed,
                        self.maximized,
                    ) {
                        return Task::none();
                    }
                }
                self.win_id.map(|id| window::maximize(id, self.maximized)).unwrap_or_else(Task::none)
            }

            Message::WindowClose => {
                let shutdown = self.post_cmd(json!({ "cmd": "shutdown" }), None);
                let exit = self.win_id.map(window::close).unwrap_or_else(iced::exit);
                Task::batch([shutdown, exit])
            }

            Message::Engine(ev) => match ev {
                EngineEvent::Connected(c) => {
                    self.client = Some(c.clone());
                    self.connected = true;
                    self.engine_status.clear();
                    self.home_loading = true;
                    let c1 = c.clone();
                    let c2 = c.clone();
                    Task::batch([
                        Task::perform(async move { c1.get_home(None).await }, Message::HomeLoaded),
                        Task::perform(async move { c2.get_library().await }, Message::LibraryLoaded),
                    ])
                }
                EngineEvent::Status(s) => {
                    self.engine_status = s;
                    Task::none()
                }
                EngineEvent::Error(e) => {
                    self.engine_status = e.clone();
                    self.show_snack(e);
                    Task::none()
                }
                EngineEvent::State(boxed) => {
                    let prev_ver = self.engine_state.version.clone();
                    let prev_eq_raw = self.engine_state.prefs.eq_custom_bands.clone();
                    let prev_eq_id = self.engine_state.prefs.eq_preset;
                    self.engine_state = *boxed;

                    // First-launch setup / update-complete check
                    let mut auto_upd_task = Task::none();
                    if !self.setup_checked && !self.engine_state.version.is_empty() {
                        self.setup_checked = true;
                        let setup_done = self.engine_state.prefs.setup_done;
                        let last_ver = self.engine_state.prefs.last_app_version.clone();
                        let dc_name = self.engine_state.prefs.dc_act_name.clone();
                        let auto_upd = self.engine_state.prefs.auto_update_check;
                        if !setup_done {
                            self.launch_overlay = Some(LaunchOverlay::InitialSetup);
                        } else if !last_ver.is_empty() && last_ver != self.engine_state.version {
                            self.launch_overlay = Some(LaunchOverlay::UpdateComplete);
                        }
                        self.dc_custom_name = dc_name;
                        self.sync_eq_bands_from_state();
                        if auto_upd && self.engine_state.update.is_none() {
                            let _ = prev_ver;
                            auto_upd_task = self.post_cmd(json!({ "cmd": "check_update" }), None);
                        }
                    } else if prev_eq_raw != self.engine_state.prefs.eq_custom_bands
                        || prev_eq_id != self.engine_state.prefs.eq_preset
                    {
                        self.sync_eq_bands_from_state();
                    }

                    // Show Update Dialog if engine found an available release
                    if self
                        .engine_state
                        .update
                        .as_ref()
                        .map(|u| u.status == "available")
                        .unwrap_or(false)
                        && !self.show_update_dialog
                        && self.launch_overlay.is_none()
                    {
                        self.show_update_dialog = true;
                    }

                    // Live Windows WM mode application
                    let wm = self.engine_state.prefs.desktop_wm_managed;
                    if self.last_wm_managed != Some(wm) {
                        self.last_wm_managed = Some(wm);
                        if let Some(r) = self.raw_win_id {
                            win_wm::apply_window_wm_mode(r, wm, self.maximized);
                        }
                    }

                    // Smooth Material color-scheme cross-fade morphing
                    let next_core = MaterialScheme::from(&self.engine_state.core_scheme);
                    let next_player = MaterialScheme::from(&self.engine_state.player_scheme);
                    if !self.core_target.approx_eq(&next_core) || !self.player_target.approx_eq(&next_player) {
                        self.core_prev = self.active_core_scheme();
                        self.player_prev = self.active_player_scheme();
                        self.core_target = next_core;
                        self.player_target = next_player;
                        self.scheme_morph.snap(0.0);
                        self.scheme_morph.set_target(1.0);
                    }

                    // Update live playback numbers & springs
                    if self.scrub_fraction.is_none() {
                        self.live_pos_ms = self.engine_state.pos;
                    }
                    self.live_buf_pct = self.engine_state.buf;
                    let eff_vol = if self.muted { 0.0 } else { self.engine_state.volume * 100.0 };
                    self.vol_odo_spring.set_target(eff_vol);
                    if let Some(b) = &self.engine_state.bpm {
                        if b.value >= 25.0 {
                            if self.bpm_odo_spring.value < 25.0 {
                                self.bpm_odo_spring.snap(b.value);
                            } else {
                                self.bpm_odo_spring.set_target(b.value);
                            }
                            self.live_bpm_est = b.is_est;
                        }
                    } else {
                        self.bpm_odo_spring.snap(0.0);
                    }

                    // Pause/Scrub shrink spring target
                    let want_dim = (!self.engine_state.playing && self.engine_state.current.is_some())
                        || self.scrub_fraction.is_some();
                    self.pause_dim_spring.set_target(if want_dim { 1.0 } else { 0.0 });

                    // Fetch current song artwork + adaptive Material seed!
                    let mut art_urls = Vec::new();
                    if let Some(cur) = &self.engine_state.current {
                        if cur.th != self.current_art_url {
                            self.current_art_url = cur.th.clone();
                            self.current_art_handle = self.art_cache.get(&cur.th).cloned();
                            self.current_art_blurred_handle = self.art_blurred_cache.get(&cur.th).cloned();
                            if !cur.th.is_empty() {
                                art_urls.push((cur.th.clone(), 512, true));
                            }
                        }
                    } else {
                        self.current_art_url.clear();
                        self.current_art_handle = None;
                        self.current_art_blurred_handle = None;
                    }
                    for s in self.engine_state.queue.iter().take(24) {
                        if !s.th.is_empty() {
                            art_urls.push((s.th.clone(), 160, false));
                        }
                    }

                    let mut tasks = vec![auto_upd_task, self.queue_art_fetches(art_urls)];
                    // Auto-refresh Related when player Related tab is open and song changed
                    if self.player_subtab == Some(PlayerSubTab::Related) {
                        if let Some(cur) = &self.engine_state.current {
                            let rid = if !self.engine_state.related_id.is_empty() {
                                self.engine_state.related_id.clone()
                            } else {
                                cur.v.clone()
                            };
                            if !rid.is_empty() && rid != self.related_for_id {
                                self.related_for_id = rid.clone();
                                self.related_loading = true;
                                if let Some(cl) = self.client.clone() {
                                    let rid_cb = rid.clone();
                                    tasks.push(Task::perform(
                                        async move { cl.get_related(&rid).await },
                                        move |res| Message::RelatedLoaded(rid_cb, res),
                                    ));
                                }
                            }
                        }
                    }
                    Task::batch(tasks)
                }
                EngineEvent::Tick(tk) => {
                    if self.scrub_fraction.is_none() {
                        self.live_pos_ms = tk.pos;
                    }
                    self.live_buf_pct = tk.buf;
                    self.engine_state.playing = tk.playing;
                    if let Some(bpm) = tk.live_bpm {
                        if bpm >= 25.0 {
                            if self.bpm_odo_spring.value < 25.0 {
                                self.bpm_odo_spring.snap(bpm);
                            } else {
                                self.bpm_odo_spring.set_target(bpm);
                            }
                            self.live_bpm_est = tk.live_bpm_est;
                        }
                    }
                    if !tk.spec.is_empty() {
                        if self.spec_target.len() != tk.spec.len() {
                            self.spec_target = tk.spec.clone();
                            self.spec_live = vec![0.0; tk.spec.len()];
                            self.spec_t1 = vec![0.0; tk.spec.len()];
                            self.spec_t2 = vec![0.0; tk.spec.len()];
                            self.spec_t3 = vec![0.0; tk.spec.len()];
                        } else {
                            self.spec_target = tk.spec;
                        }
                    }
                    Task::none()
                }
            },

            Message::FrameTick(now) => {
                let dt = self
                    .last_frame_at
                    .map(|p| now.duration_since(p).as_secs_f32().clamp(0.001, 0.04))
                    .unwrap_or(1.0 / 120.0);
                self.last_frame_at = Some(now);
                self.anim_time += dt;

                // Step all springs
                self.expand_spring.step(dt);
                self.tab_slide_spring.step(dt);
                self.lib_slide_spring.step(dt);
                self.settings_slide_spring.step(dt);
                self.player_subtab_slide.step(dt);
                self.pause_dim_spring.step(dt);
                self.swipe_tx_spring.step(dt);
                self.vol_chip_alpha.step(dt);
                self.vol_odo_spring.step(dt);
                self.bpm_odo_spring.step(dt);
                self.snack_spring.step(dt);
                self.preview_land_spring.step(dt);
                self.scheme_morph.step(dt);

                // Two-phase jacket swipe completion: once off-screen -> skip track & fly new jacket in from opposite side!
                let mut follow_task = Task::none();
                if self.swipe_pending_dir != 0 && self.swipe_tx_spring.value.abs() > 320.0 {
                    let dir = self.swipe_pending_dir;
                    self.swipe_pending_dir = 0;
                    self.swipe_tx_spring.snap(if dir > 0 { 420.0 } else { -420.0 });
                    self.swipe_tx_spring.set_target(0.0);
                    follow_task = self.post_cmd(json!({ "cmd": if dir > 0 { "next" } else { "prev" } }), None);
                }

                // Auto-hide notification chip & volume odometer chip
                if let Some(t) = self.snack_hide_at {
                    if now >= t {
                        self.snack_hide_at = None;
                        self.snack_spring.set_target(0.0);
                    }
                }
                if let Some(t) = self.vol_hide_at {
                    if !self.vol_hovered && now >= t {
                        self.vol_hide_at = None;
                        self.vol_chip_alpha.set_target(0.0);
                    }
                }

                // Advance wavy seekbar phase & 144Hz spectrum smoothing
                if self.engine_state.playing {
                    self.wave_phase = (self.wave_phase + dt * 4.2) % (std::f32::consts::PI * 2.0);
                }
                if !self.spec_live.is_empty() && self.spec_live.len() == self.spec_target.len() {
                    self.spec_t3.copy_from_slice(&self.spec_t2);
                    self.spec_t2.copy_from_slice(&self.spec_t1);
                    self.spec_t1.copy_from_slice(&self.spec_live);
                    let k = 1.0 - (-22.0 * dt).exp();
                    for i in 0..self.spec_live.len() {
                        let tgt = if self.engine_state.playing { self.spec_target[i] } else { 0.0 };
                        self.spec_live[i] += (tgt - self.spec_live[i]) * k;
                    }
                }

                if !self.needs_frame_tick() {
                    self.last_frame_at = None;
                }
                follow_task
            }

            Message::SelectTab(tab) => {
                // Smoothly collapse Full Player if open
                if self.expand_spring.target > 0.5 {
                    self.expand_spring.set_target(0.0);
                    self.player_popup = None;
                }
                if self.active_tab == tab {
                    if tab == DesktopTab::Settings && self.settings_page.is_some() {
                        self.settings_page = None;
                        self.settings_slide_spring.snap(-52.0);
                        self.settings_slide_spring.set_target(0.0);
                    }
                    if self.browse.is_some() {
                        self.browse = None;
                    }
                    return Task::none();
                }
                let dir = if tab.order() > self.active_tab.order() { 1.0 } else { -1.0 };
                self.active_tab = tab;
                self.browse = None;
                self.tab_slide_spring.snap(dir * 68.0);
                self.tab_slide_spring.set_target(0.0);
                if tab == DesktopTab::Library {
                    if let Some(c) = self.client.clone() {
                        return Task::perform(async move { c.get_library().await }, Message::LibraryLoaded);
                    }
                }
                Task::none()
            }

            Message::ExpandPlayer => {
                self.expand_spring.set_target(1.0);
                self.post_cmd(json!({ "cmd": "ensure_lyrics" }), None)
            }

            Message::CollapsePlayer => {
                self.expand_spring.set_target(0.0);
                self.player_popup = None;
                Task::none()
            }

            Message::TogglePlay => self.post_cmd(json!({ "cmd": "toggle" }), None),
            Message::NextTrack => self.post_cmd(json!({ "cmd": "next" }), None),
            Message::PrevTrack => self.post_cmd(json!({ "cmd": "prev" }), None),

            Message::CommitJacketSwipe(dir) => {
                // Phase 1: Fling current jacket smoothly off-screen before advancing track!
                self.swipe_pending_dir = dir;
                self.swipe_tx_spring.set_target(if dir > 0 { -520.0 } else { 520.0 });
                Task::none()
            }

            Message::SeekScrub(frac, commit) => {
                let f = frac.clamp(0.0, 1.0);
                if commit {
                    self.scrub_fraction = None;
                    let ms = (f * self.engine_state.dur.max(0) as f32).round() as i64;
                    self.live_pos_ms = ms;
                    let want_dim = !self.engine_state.playing && self.engine_state.current.is_some();
                    self.pause_dim_spring.set_target(if want_dim { 1.0 } else { 0.0 });
                    self.post_cmd(json!({ "cmd": "seek", "ms": ms }), None)
                } else {
                    self.scrub_fraction = Some(f);
                    self.pause_dim_spring.set_target(1.0);
                    Task::none()
                }
            }

            Message::SeekToMs(ms) => {
                self.live_pos_ms = ms.max(0);
                self.post_cmd(json!({ "cmd": "seek", "ms": ms.max(0) }), None)
            }

            Message::ToggleShuffle => self.post_cmd(json!({ "cmd": "shuffle" }), None),
            Message::CycleRepeat => self.post_cmd(json!({ "cmd": "repeat" }), None),

            Message::ToggleLikeCurrent => {
                let Some(cur) = self.engine_state.current.clone() else {
                    return Task::none();
                };
                let already = self.engine_state.liked_ids.iter().any(|id| id == &cur.v);
                let next = !already;
                self.post_cmd(
                    json!({ "cmd": "like", "song": cur, "liked": next }),
                    Some(if next { "高評価に追加しました" } else { "高評価を解除しました" }),
                )
            }

            Message::SetVolume(v) => {
                let v = v.clamp(0.0, 1.0);
                self.muted = v <= 0.001;
                if v > 0.01 {
                    self.pre_mute_vol = v;
                }
                self.engine_state.volume = v;
                self.vol_odo_spring.set_target(v * 100.0);
                self.vol_chip_alpha.set_target(1.0);
                self.vol_hide_at = Some(Instant::now() + Duration::from_millis(1200));
                self.post_cmd(json!({ "cmd": "volume", "value": v }), None)
            }

            Message::VolumeHover(h) => {
                self.vol_hovered = h;
                if h {
                    self.vol_hide_at = None;
                    self.vol_chip_alpha.set_target(1.0);
                } else {
                    self.vol_hide_at = Some(Instant::now() + Duration::from_millis(320));
                }
                Task::none()
            }

            Message::VolumeWheel(dy) => {
                let cur = if self.muted { 0.0 } else { self.engine_state.volume };
                let next = (cur + dy.signum() * 0.05).clamp(0.0, 1.0);
                self.update(Message::SetVolume(next))
            }

            Message::ToggleMute => {
                if self.muted {
                    self.muted = false;
                    let v = self.pre_mute_vol.clamp(0.1, 1.0);
                    self.update(Message::SetVolume(v))
                } else {
                    if self.engine_state.volume > 0.01 {
                        self.pre_mute_vol = self.engine_state.volume;
                    }
                    self.muted = true;
                    self.vol_odo_spring.set_target(0.0);
                    self.vol_chip_alpha.set_target(1.0);
                    self.vol_hide_at = Some(Instant::now() + Duration::from_millis(1200));
                    self.post_cmd(json!({ "cmd": "volume", "value": 0.0 }), None)
                }
            }

            Message::RefreshHome => {
                let Some(c) = self.client.clone() else { return Task::none() };
                self.home_loading = true;
                let mood = self.active_mood.clone();
                Task::perform(async move { c.get_home(mood.as_deref()).await }, Message::HomeLoaded)
            }

            Message::HomeLoaded(res) => {
                self.home_loading = false;
                match res {
                    Ok(data) => {
                        let mut urls = Vec::new();
                        for s in &data.speed_dial {
                            if !s.th.is_empty() {
                                urls.push((s.th.clone(), 220, false));
                            }
                        }
                        for sh in &data.shelves {
                            for it in sh.items.iter().take(18) {
                                let u = it.display_thumb();
                                if !u.is_empty() {
                                    urls.push((u.to_string(), 240, false));
                                }
                            }
                        }
                        self.home = data;
                        self.queue_art_fetches(urls)
                    }
                    Err(e) => {
                        self.show_snack(format!("ホーム取得エラー: {e}"));
                        Task::none()
                    }
                }
            }

            Message::SelectMood(mood) => {
                self.active_mood = mood.clone();
                let Some(c) = self.client.clone() else { return Task::none() };
                self.home_loading = true;
                Task::perform(async move { c.get_home(mood.as_deref()).await }, Message::HomeLoaded)
            }

            Message::ToggleSpeedDialBit(bit) => {
                let cur = self.engine_state.prefs.speed_dial_mask;
                let next = cur ^ bit;
                let eff = if next == 0 { bit } else { next };
                self.engine_state.prefs.speed_dial_mask = eff;
                let t1 = self.post_cmd(json!({ "cmd": "set_prefs", "prefs": { "speed_dial_mask": eff } }), None);
                let t2 = self.update(Message::RefreshHome);
                Task::batch([t1, t2])
            }

            Message::SetMixPage(shelf_idx, page) => {
                self.mix_pages.insert(shelf_idx, page);
                Task::none()
            }

            Message::PlaySpeedDialRandom => {
                if self.home.speed_dial.is_empty() {
                    return Task::none();
                }
                let idx = (self.anim_time * 1000.0) as usize % self.home.speed_dial.len();
                self.update(Message::PlayQueue(
                    self.home.speed_dial.clone(),
                    idx,
                    "スピードダイヤル".into(),
                ))
            }

            Message::OpenBrowse(id, params) => {
                let Some(c) = self.client.clone() else { return Task::none() };
                self.browse_loading = true;
                self.browse = Some(BrowseData { title: "読み込み中…".into(), ..BrowseData::default() });
                self.tab_slide_spring.snap(64.0);
                self.tab_slide_spring.set_target(0.0);
                let p_opt = if params.is_empty() { None } else { Some(params) };
                Task::perform(async move { c.get_browse(&id, p_opt.as_deref()).await }, Message::BrowseLoaded)
            }

            Message::BrowseLoaded(res) => {
                self.browse_loading = false;
                match res {
                    Ok(b) => {
                        let mut urls = Vec::new();
                        if !b.thumb.is_empty() {
                            urls.push((b.thumb.clone(), 400, false));
                        }
                        for s in b.songs.iter().take(24) {
                            if !s.th.is_empty() {
                                urls.push((s.th.clone(), 160, false));
                            }
                        }
                        for sh in &b.shelves {
                            for it in sh.items.iter().take(12) {
                                let u = it.display_thumb();
                                if !u.is_empty() {
                                    urls.push((u.to_string(), 220, false));
                                }
                            }
                        }
                        self.browse = Some(b);
                        self.queue_art_fetches(urls)
                    }
                    Err(e) => {
                        self.browse = None;
                        self.show_snack(format!("詳細取得エラー: {e}"));
                        Task::none()
                    }
                }
            }

            Message::CloseBrowse => {
                self.browse = None;
                self.tab_slide_spring.snap(-52.0);
                self.tab_slide_spring.set_target(0.0);
                Task::none()
            }

            Message::SearchInputChanged(q) => {
                self.search_query = q.clone();
                if q.trim().is_empty() {
                    self.search_suggestions.clear();
                    return Task::none();
                }
                let Some(c) = self.client.clone() else { return Task::none() };
                let q_cap = q.clone();
                Task::perform(
                    async move { c.get_suggest(&q_cap).await.unwrap_or_default() },
                    move |list| Message::SuggestionsLoaded(q, list),
                )
            }

            Message::SuggestionsLoaded(q, list) => {
                if self.search_query == q {
                    self.search_suggestions = list;
                }
                Task::none()
            }

            Message::SubmitSearch(q) => {
                let q = q.trim().to_string();
                if q.is_empty() {
                    return Task::none();
                }
                self.search_query = q.clone();
                self.search_submitted_query = q.clone();
                self.search_suggestions.clear();
                self.recent_searches.retain(|x| x != &q);
                self.recent_searches.insert(0, q.clone());
                self.recent_searches.truncate(10);
                self.search_loading = true;
                let Some(c) = self.client.clone() else { return Task::none() };
                Task::perform(async move { c.get_search(&q).await }, Message::SearchLoaded)
            }

            Message::SearchLoaded(res) => {
                self.search_loading = false;
                match res {
                    Ok(d) => {
                        let mut urls = Vec::new();
                        for sh in &d.shelves {
                            for it in sh.items.iter().take(16) {
                                let u = it.display_thumb();
                                if !u.is_empty() {
                                    urls.push((u.to_string(), 200, false));
                                }
                            }
                        }
                        for it in d.items.iter().take(20) {
                            let u = it.display_thumb();
                            if !u.is_empty() {
                                urls.push((u.to_string(), 200, false));
                            }
                        }
                        self.search_data = d;
                        self.queue_art_fetches(urls)
                    }
                    Err(e) => {
                        self.show_snack(format!("検索エラー: {e}"));
                        Task::none()
                    }
                }
            }

            Message::ClearSearch => {
                self.search_query.clear();
                self.search_submitted_query.clear();
                self.search_suggestions.clear();
                self.search_data = SearchData::default();
                Task::none()
            }

            Message::SetSearchFilter(f) => {
                self.search_filter = f;
                Task::none()
            }

            Message::ClearRecentSearches => {
                self.recent_searches.clear();
                Task::none()
            }

            Message::SelectLibraryTab(tab) => {
                if self.library_tab != tab {
                    let dir = if tab.order() > self.library_tab.order() { 1.0 } else { -1.0 };
                    self.library_tab = tab;
                    self.lib_slide_spring.snap(dir * 54.0);
                    self.lib_slide_spring.set_target(0.0);
                }
                Task::none()
            }

            Message::RefreshLibrary => {
                let Some(c) = self.client.clone() else { return Task::none() };
                Task::perform(async move { c.get_library().await }, Message::LibraryLoaded)
            }

            Message::LibraryLoaded(res) => {
                if let Ok(lib) = res {
                    let mut urls = Vec::new();
                    for pl in lib.ytm_playlists.iter().take(16) {
                        let u = pl.display_thumb();
                        if !u.is_empty() {
                            urls.push((u.to_string(), 220, false));
                        }
                    }
                    for s in lib.ytm_liked.iter().chain(lib.sc_liked.iter()).chain(lib.history.iter()).take(30) {
                        if !s.th.is_empty() {
                            urls.push((s.th.clone(), 160, false));
                        }
                    }
                    self.library = lib;
                    return self.queue_art_fetches(urls);
                }
                Task::none()
            }

            Message::NewSetlistNameChanged(s) => {
                self.new_setlist_name = s;
                Task::none()
            }

            Message::CreateSetlist => {
                let title = self.new_setlist_name.trim().to_string();
                if title.is_empty() {
                    return Task::none();
                }
                self.new_setlist_name.clear();
                let t1 = self.post_cmd(json!({ "cmd": "setlist_create", "title": title }), Some("セットリストを作成しました"));
                let t2 = self.update(Message::RefreshLibrary);
                Task::batch([t1, t2])
            }

            Message::PlaySetlist(id) => self.post_cmd(json!({ "cmd": "play_setlist", "id": id, "index": 0 }), None),
            Message::DeleteSetlist(id) => {
                let t1 = self.post_cmd(json!({ "cmd": "setlist_delete", "id": id }), Some("セットリストを削除しました"));
                let t2 = self.update(Message::RefreshLibrary);
                Task::batch([t1, t2])
            }

            Message::PlayQueue(songs, index, title) => {
                self.post_cmd(json!({ "cmd": "play_queue", "songs": songs, "index": index, "title": title }), None)
            }

            Message::PlayQueueShuffled(songs, title) => {
                if songs.is_empty() {
                    return Task::none();
                }
                let t1 = self.post_cmd(json!({ "cmd": "play_queue", "songs": songs, "index": 0, "title": title }), None);
                let t2 = if !self.engine_state.shuffle {
                    self.post_cmd(json!({ "cmd": "shuffle" }), None)
                } else {
                    Task::none()
                };
                Task::batch([t1, t2])
            }

            Message::PlayRadio(song) => {
                self.post_cmd(json!({ "cmd": "play_radio", "song": song, "title": song.t }), None)
            }

            Message::QueuePlayNext(song) => {
                self.post_cmd(json!({ "cmd": "queue_next", "song": song }), Some("次に再生へ追加しました"))
            }

            Message::QueueAddEnd(song) => {
                self.post_cmd(json!({ "cmd": "queue_add", "song": song }), Some("キューの末尾に追加しました"))
            }

            Message::QueueJump(idx) => self.post_cmd(json!({ "cmd": "queue_jump", "index": idx }), None),
            Message::QueueRemove(idx) => self.post_cmd(json!({ "cmd": "queue_remove", "index": idx }), None),

            Message::TogglePlayerSubTab(sub) => {
                if self.player_subtab == Some(sub) {
                    self.player_subtab = None;
                    return Task::none();
                }
                let dir = self
                    .player_subtab
                    .map(|old| if sub.order() > old.order() { 1.0 } else { -1.0 })
                    .unwrap_or(1.0);
                self.player_subtab = Some(sub);
                self.player_subtab_slide.snap(dir * 52.0);
                self.player_subtab_slide.set_target(0.0);

                match sub {
                    PlayerSubTab::Lyrics => self.post_cmd(json!({ "cmd": "ensure_lyrics" }), None),
                    PlayerSubTab::Related => {
                        let Some(c) = self.client.clone() else { return Task::none() };
                        let rid = if !self.engine_state.related_id.is_empty() {
                            self.engine_state.related_id.clone()
                        } else if let Some(cur) = &self.engine_state.current {
                            cur.v.clone()
                        } else {
                            return Task::none();
                        };
                        self.related_for_id = rid.clone();
                        self.related_loading = true;
                        let r_cap = rid.clone();
                        Task::perform(async move { c.get_related(&r_cap).await }, move |res| {
                            Message::RelatedLoaded(rid, res)
                        })
                    }
                    PlayerSubTab::Queue => Task::none(),
                }
            }

            Message::RelatedLoaded(id, res) => {
                if self.related_for_id == id {
                    self.related_loading = false;
                    if let Ok(shelves) = res {
                        let mut urls = Vec::new();
                        for sh in &shelves {
                            for it in sh.items.iter().take(12) {
                                let u = it.display_thumb();
                                if !u.is_empty() {
                                    urls.push((u.to_string(), 200, false));
                                }
                            }
                        }
                        self.related_shelves = shelves;
                        return self.queue_art_fetches(urls);
                    }
                }
                Task::none()
            }

            Message::TogglePlayerPopup(pop) => {
                self.player_popup = if self.player_popup == Some(pop) { None } else { Some(pop) };
                Task::none()
            }

            Message::ClosePlayerPopup => {
                self.player_popup = None;
                Task::none()
            }

            Message::SelectOutputDevice(name) => {
                self.player_popup = None;
                self.post_cmd(json!({ "cmd": "set_output", "name": name }), Some("出力デバイスを切り替えました"))
            }

            Message::OpenEqFromPlayer => {
                self.expand_spring.set_target(0.0);
                self.player_popup = None;
                self.active_tab = DesktopTab::Settings;
                self.settings_page = Some(SettingsPage::Equalizer);
                self.settings_slide_spring.snap(58.0);
                self.settings_slide_spring.set_target(0.0);
                Task::none()
            }

            Message::PickImportLyrics => {
                let Some(vid) = self.engine_state.current.as_ref().map(|s| s.v.clone()) else {
                    return Task::none();
                };
                if let Some(path) = rfd::FileDialog::new()
                    .add_filter("Lyrics", &["lrc", "txt"])
                    .pick_file()
                {
                    let p = path.to_string_lossy().to_string();
                    return self.post_cmd(json!({ "cmd": "import_lrc", "videoId": vid, "path": p }), Some("ローカル歌詞を読み込みました"));
                }
                Task::none()
            }

            Message::ReloadLyrics => self.post_cmd(json!({ "cmd": "reload_lyrics" }), Some("歌詞を再取得しています")),

            Message::DeleteLocalLyrics => {
                let Some(vid) = self.engine_state.current.as_ref().map(|s| s.v.clone()) else {
                    return Task::none();
                };
                self.post_cmd(json!({ "cmd": "delete_lrc", "videoId": vid }), Some("ローカル歌詞を削除しました"))
            }

            Message::OpenSettingsPage(page) => {
                let entering = page.is_some();
                self.settings_page = page;
                self.settings_slide_spring.snap(if entering { 62.0 } else { -56.0 });
                self.settings_slide_spring.set_target(0.0);
                Task::none()
            }

            Message::TogglePreviewOrientation => {
                self.preview_landscape = !self.preview_landscape;
                self.preview_land_spring.set_target(if self.preview_landscape { 1.0 } else { 0.0 });
                Task::none()
            }

            Message::SetPrefInt(key, val) => {
                match key {
                    "theme_mode" => self.engine_state.prefs.theme_mode = val,
                    "seed" => self.engine_state.prefs.seed = val,
                    "desktop_ui_scale_idx" => self.engine_state.prefs.desktop_ui_scale_idx = val,
                    "seek_waveform_pos" => self.engine_state.prefs.seek_waveform_pos = val,
                    "speed_dial_rows" => self.engine_state.prefs.speed_dial_rows = val,
                    "home_category_bg" => self.engine_state.prefs.home_category_bg = val,
                    "service_mode" => self.engine_state.prefs.service_mode = val,
                    "single_service" => self.engine_state.prefs.single_service = val,
                    "dsee_mode" => self.engine_state.prefs.dsee_mode = val,
                    "seek_step_sec" => self.engine_state.prefs.seek_step_sec = val,
                    "lyrics_font_size" => self.engine_state.prefs.lyrics_font_size = val,
                    "dc_act_mode" => self.engine_state.prefs.dc_act_mode = val,
                    _ => {}
                }
                let mut map = serde_json::Map::new();
                map.insert(key.to_string(), json!(val));
                self.post_cmd(json!({ "cmd": "set_prefs", "prefs": Value::Object(map) }), None)
            }

            Message::SetPrefBool(key, val) => {
                match key {
                    "dyn_player" => self.engine_state.prefs.dyn_player = val,
                    "desktop_show_tab_labels" => self.engine_state.prefs.desktop_show_tab_labels = val,
                    "desktop_wm_managed" => {
                        self.engine_state.prefs.desktop_wm_managed = val;
                        self.last_wm_managed = Some(val);
                        if let Some(r) = self.raw_win_id {
                            win_wm::apply_window_wm_mode(r, val, self.maximized);
                        }
                    }
                    "blur" => self.engine_state.prefs.blur = val,
                    "seek_waveform" => self.engine_state.prefs.seek_waveform = val,
                    "spectrum_enabled" => self.engine_state.prefs.spectrum_enabled = val,
                    "show_source_chip" => self.engine_state.prefs.show_source_chip = val,
                    "local_media_enabled" => {
                        self.engine_state.prefs.local_media_enabled = val;
                        if !val && self.library_tab == LibraryTab::Local {
                            self.library_tab = LibraryTab::Ytm;
                        }
                    }
                    "dsee_enabled" => self.engine_state.prefs.dsee_enabled = val,
                    "normalize_audio" => self.engine_state.prefs.normalize_audio = val,
                    "skip_outro_silence" => self.engine_state.prefs.skip_outro_silence = val,
                    "stop_on_task_kill" => self.engine_state.prefs.stop_on_task_kill = val,
                    "lyrics_center_align" => self.engine_state.prefs.lyrics_center_align = val,
                    "eq_enabled" => self.engine_state.prefs.eq_enabled = val,
                    "eq_curve_mode" => self.engine_state.prefs.eq_curve_mode = val,
                    "dc_rpc" => self.engine_state.prefs.dc_rpc = val,
                    "dc_show_art" => self.engine_state.prefs.dc_show_art = val,
                    "dc_show_title" => self.engine_state.prefs.dc_show_title = val,
                    "dc_show_artist" => self.engine_state.prefs.dc_show_artist = val,
                    "dc_show_album" => self.engine_state.prefs.dc_show_album = val,
                    "dc_show_ts" => self.engine_state.prefs.dc_show_ts = val,
                    "auto_update_check" => self.engine_state.prefs.auto_update_check = val,
                    _ => {}
                }
                let mut map = serde_json::Map::new();
                map.insert(key.to_string(), json!(val));
                let t1 = self.post_cmd(json!({ "cmd": "set_prefs", "prefs": Value::Object(map) }), None);
                if key == "local_media_enabled" {
                    let t2 = self.update(Message::RefreshHome);
                    return Task::batch([t1, t2]);
                }
                t1
            }

            Message::ToggleAccSection(idx) => {
                match idx {
                    0 => self.acc_saved_open = !self.acc_saved_open,
                    1 => self.acc_google_open = !self.acc_google_open,
                    2 => self.acc_cookie_open = !self.acc_cookie_open,
                    3 => self.acc_sc_open = !self.acc_sc_open,
                    _ => {}
                }
                Task::none()
            }

            Message::StartYtmLogin => self.post_cmd(json!({ "cmd": "auth_ytm_start" }), None),
            Message::CancelYtmLogin => self.post_cmd(json!({ "cmd": "auth_ytm_cancel" }), None),
            Message::SwitchYtmAccount(id) => self.post_cmd(json!({ "cmd": "auth_ytm_switch", "id": id }), Some("アカウントを切り替えました")),
            Message::RemoveYtmAccount(id) => self.post_cmd(json!({ "cmd": "auth_ytm_remove", "id": id }), Some("アカウントを削除しました")),
            Message::YtmCookieChanged(s) => {
                self.ytm_cookie_input = s;
                Task::none()
            }
            Message::SubmitYtmCookie => {
                let ck = self.ytm_cookie_input.trim().to_string();
                if ck.is_empty() {
                    return Task::none();
                }
                self.ytm_cookie_input.clear();
                self.post_cmd(json!({ "cmd": "auth_ytm_cookie", "cookie": ck }), Some("YouTube Music にログインしました"))
            }
            Message::LogoutYtm => self.post_cmd(json!({ "cmd": "auth_ytm_logout" }), Some("サインアウトしました")),
            Message::ScTokenChanged(s) => {
                self.sc_token_input = s;
                Task::none()
            }
            Message::SubmitScToken => {
                let tok = self.sc_token_input.trim().to_string();
                if tok.is_empty() {
                    return Task::none();
                }
                self.sc_token_input.clear();
                self.post_cmd(json!({ "cmd": "auth_sc_token", "token": tok }), Some("SoundCloud と連携しました"))
            }
            Message::LogoutSc => self.post_cmd(json!({ "cmd": "auth_sc_logout" }), Some("SoundCloud 連携を解除しました")),

            Message::PickLocalFolder => {
                if let Some(dir) = rfd::FileDialog::new().pick_folder() {
                    let p = dir.to_string_lossy().to_string();
                    let t1 = self.post_cmd(json!({ "cmd": "local_add_dir", "path": p }), Some("監視フォルダを追加しました"));
                    let t2 = self.update(Message::RefreshLibrary);
                    return Task::batch([t1, t2]);
                }
                Task::none()
            }

            Message::RemoveLocalFolder(path) => {
                let t1 = self.post_cmd(json!({ "cmd": "local_remove_dir", "path": path }), Some("監視フォルダを削除しました"));
                let t2 = self.update(Message::RefreshLibrary);
                Task::batch([t1, t2])
            }

            Message::PickLocalAudioFile => {
                if let Some(file) = rfd::FileDialog::new()
                    .add_filter("Audio", &["flac", "mp3", "wav", "ogg", "m4a", "opus"])
                    .pick_file()
                {
                    let p = file.to_string_lossy().to_string();
                    return self.post_cmd(json!({ "cmd": "local_open_file", "path": p }), None);
                }
                Task::none()
            }

            Message::EqBandChanged(band, db) => {
                if band < 10 {
                    self.eq_bands[band] = db.clamp(-12.0, 12.0);
                    self.engine_state.prefs.eq_enabled = true;
                    let csv = format_eq_bands_csv(&self.eq_bands);
                    let pid = self.engine_state.prefs.eq_preset;
                    if pid <= -100 {
                        return self.post_cmd(json!({ "cmd": "eq_update_custom", "id": pid, "bands": csv }), None);
                    }
                    return self.post_cmd(
                        json!({ "cmd": "set_prefs", "prefs": { "eq_enabled": true, "eq_preset": -1, "eq_custom_bands": csv } }),
                        None,
                    );
                }
                Task::none()
            }

            Message::ResetEqFlat => {
                self.eq_bands = [0.0; 10];
                let csv = format_eq_bands_csv(&self.eq_bands);
                self.post_cmd(
                    json!({ "cmd": "set_prefs", "prefs": { "eq_preset": 0, "eq_custom_bands": csv } }),
                    Some("イコライザーをフラットに戻しました"),
                )
            }

            Message::SelectEqPreset(id, bands) => {
                for i in 0..10 {
                    self.eq_bands[i] = bands.get(i).copied().unwrap_or(0.0);
                }
                self.engine_state.prefs.eq_enabled = true;
                self.engine_state.prefs.eq_preset = id;
                let csv = format_eq_bands_csv(&self.eq_bands);
                self.post_cmd(
                    json!({ "cmd": "set_prefs", "prefs": { "eq_enabled": true, "eq_preset": id, "eq_custom_bands": csv } }),
                    None,
                )
            }

            Message::EqNewNameChanged(s) => {
                self.eq_new_name = s;
                Task::none()
            }

            Message::SetEqNewColorIdx(idx) => {
                self.eq_new_color_idx = idx;
                Task::none()
            }

            Message::CreateCustomEq => {
                let name = if self.eq_new_name.trim().is_empty() {
                    "カスタムプリセット".to_string()
                } else {
                    self.eq_new_name.trim().to_string()
                };
                self.eq_new_name.clear();
                let csv = format_eq_bands_csv(&self.eq_bands);
                self.post_cmd(
                    json!({ "cmd": "eq_create_custom", "name": name, "colorIdx": self.eq_new_color_idx, "bands": csv }),
                    Some("カスタムプリセットを保存しました"),
                )
            }

            Message::DeleteCustomEq(id) => {
                self.post_cmd(json!({ "cmd": "eq_delete_custom", "id": id }), Some("プリセットを削除しました"))
            }

            Message::ReconnectDiscord => self.post_cmd(json!({ "cmd": "discord_reconnect" }), Some("Discord へ再接続しています")),

            Message::DiscordCustomNameChanged(s) => {
                self.dc_custom_name = s;
                Task::none()
            }

            Message::ApplyDiscordCustomName => {
                let n = self.dc_custom_name.clone();
                self.post_cmd(json!({ "cmd": "set_prefs", "prefs": { "dc_act_name": n } }), Some("カスタム表示名を更新しました"))
            }

            Message::CheckUpdates => self.post_cmd(json!({ "cmd": "check_update" }), Some("アップデートを確認しました")),

            Message::ClearCache => {
                self.art_cache.clear();
                self.art_blurred_cache.clear();
                self.art_inflight.clear();
                self.post_cmd(json!({ "cmd": "clear_cache" }), Some("キャッシュを削除しました"))
            }

            Message::OpenExternalUrl(url) => {
                if !url.is_empty() {
                    return self.post_cmd(json!({ "cmd": "open_url", "url": url }), None);
                }
                Task::none()
            }

            Message::OpenInitialSetup => {
                self.launch_overlay = Some(LaunchOverlay::InitialSetup);
                Task::none()
            }

            Message::FinishSetup => {
                self.launch_overlay = None;
                self.post_cmd(json!({ "cmd": "set_prefs", "prefs": { "setup_done": true } }), None)
            }

            Message::DismissUpdateDialog => {
                self.show_update_dialog = false;
                Task::none()
            }

            Message::ArtFetched(url, want_seed, bytes_opt) => {
                self.art_inflight.remove(&format!("{url}|{want_seed}"));
                if let Some(bytes) = bytes_opt {
                    if let Ok(img) = image::load_from_memory(&bytes) {
                        let rgba = img.to_rgba8();
                        let handle = ImgHandle::from_rgba(rgba.width(), rgba.height(), rgba.as_raw().clone());
                        self.art_cache.insert(url.clone(), handle.clone());
                        let need_blur = want_seed || self.browse.as_ref().map(|b| b.thumb == url).unwrap_or(false);
                        if need_blur {
                            let blurred = make_blurred_backdrop_handle(&rgba);
                            self.art_blurred_cache.insert(url.clone(), blurred.clone());
                            if url == self.current_art_url {
                                self.current_art_blurred_handle = Some(blurred);
                            }
                        }
                        if url == self.current_art_url {
                            self.current_art_handle = Some(handle);
                        }
                    }
                }
                Task::none()
            }

            Message::ActionDone(res, ok_snack) => {
                match res {
                    Ok(v) => {
                        if v.get("ok").and_then(|x| x.as_bool()) == Some(false) {
                            if let Some(err) = v.get("error").and_then(|x| x.as_str()) {
                                self.show_snack(err);
                            }
                        } else if let Some(msg) = ok_snack {
                            self.show_snack(msg);
                        }
                    }
                    Err(e) => self.show_snack(format!("通信エラー: {e}")),
                }
                Task::none()
            }

            Message::KeyEvent(keyboard::Event::KeyPressed { key, modifiers, .. }) => {
                // Skip global shortcuts while user is typing in Search / Settings inputs
                let typing = self.active_tab == DesktopTab::Search
                    || (self.active_tab == DesktopTab::Library && self.library_tab == LibraryTab::Setlists)
                    || (self.active_tab == DesktopTab::Settings
                        && matches!(self.settings_page, Some(SettingsPage::Accounts | SettingsPage::Equalizer | SettingsPage::Discord)));
                match key {
                    Key::Named(Named::Escape) => {
                        if self.player_popup.is_some() {
                            return self.update(Message::ClosePlayerPopup);
                        }
                        if self.expand_spring.target > 0.5 {
                            return self.update(Message::CollapsePlayer);
                        }
                        if self.browse.is_some() {
                            return self.update(Message::CloseBrowse);
                        }
                        if self.active_tab == DesktopTab::Settings && self.settings_page.is_some() {
                            return self.update(Message::OpenSettingsPage(None));
                        }
                        Task::none()
                    }
                    Key::Named(Named::Space) if !typing => self.update(Message::TogglePlay),
                    Key::Named(Named::ArrowRight) if !typing => {
                        if modifiers.control() {
                            self.update(Message::NextTrack)
                        } else {
                            let step = self.engine_state.prefs.seek_step_sec.max(5) as i64 * 1000;
                            self.update(Message::SeekToMs(self.live_pos_ms + step))
                        }
                    }
                    Key::Named(Named::ArrowLeft) if !typing => {
                        if modifiers.control() {
                            self.update(Message::PrevTrack)
                        } else {
                            let step = self.engine_state.prefs.seek_step_sec.max(5) as i64 * 1000;
                            self.update(Message::SeekToMs((self.live_pos_ms - step).max(0)))
                        }
                    }
                    Key::Character(ref c) if !typing && c.eq_ignore_ascii_case("m") => {
                        self.update(Message::ToggleMute)
                    }
                    _ => Task::none(),
                }
            }
            Message::KeyEvent(_) => Task::none(),
        }
    }

    fn view(&self) -> Element<'_, Message> {
        let cs = self.active_core_scheme();

        let main_screen: Element<'_, Message> = if self.browse.is_some() {
            screens::view_browse(self)
        } else {
            match self.active_tab {
                DesktopTab::Home => screens::view_home(self),
                DesktopTab::Search => screens::view_search(self),
                DesktopTab::Library => screens::view_library(self),
                DesktopTab::Settings => settings::view_settings(self),
            }
        };

        let base = container(
            MotionBox::new(main_screen)
                .offset(self.tab_slide_spring.value, 0.0)
                .clip(true),
        )
        .width(Length::Fill)
        .height(Length::Fill)
        .padding(Padding { top: 42.0, right: 0.0, bottom: 0.0, left: 0.0 })
        .style(move |_| container::Style {
            background: Some(Background::Color(cs.surface)),
            ..container::Style::default()
        });

        let mut layers = stack![base];

        // Full Now Playing blooming continuously out of PlayBar via GPU `MorphShell`!
        if let Some(p_view) = player::view_player(self) {
            layers = layers.push(p_view);
        }

        // Always-visible 58px Floating Bottom Dock (stays accessible even over Full Player!)
        if self.launch_overlay.is_none() {
            layers = layers.push(view_bottom_dock(self));
        }

        // Setup Wizard / Update Complete Full-Screen Overlay
        if let Some(ov) = self.launch_overlay {
            layers = layers.push(view_setup_overlay(self, ov));
        }

        // Update Available Dialog
        if let Some(dlg) = view_update_dialog(self) {
            layers = layers.push(dlg);
        }

        // Notification Chip (Pure vertical slide MotionBox)
        if let Some(sn) = view_snack(self) {
            layers = layers.push(sn);
        }

        // Seamless Transparent 42px Titlebar pinned on top!
        layers = layers.push(
            container(view_titlebar(self))
                .width(Length::Fill)
                .height(Length::Fill)
                .align_y(iced::Alignment::Start),
        );

        layers.into()
    }
}

pub fn parse_eq_bands_csv(raw: &str) -> Option<[f32; 10]> {
    let parts: Vec<f32> = raw
        .split(',')
        .filter_map(|s| s.trim().parse::<f32>().ok())
        .collect();
    if parts.len() == 10 {
        let mut arr = [0.0f32; 10];
        for i in 0..10 {
            arr[i] = parts[i].clamp(-12.0, 12.0);
        }
        Some(arr)
    } else {
        None
    }
}

pub fn format_eq_bands_csv(bands: &[f32; 10]) -> String {
    bands.iter().map(|b| format!("{b:.1}")).collect::<Vec<_>>().join(",")
}

fn load_window_icon() -> Option<window::Icon> {
    let img = image::load_from_memory(APP_ICON_ICO).ok()?.to_rgba8();
    let (w, h) = img.dimensions();
    window::icon::from_rgba(img.into_raw(), w, h).ok()
}

fn main() -> iced::Result {
    #[allow(unused_mut)]
    let mut win_settings = window::Settings {
        size: Size::new(1360.0, 840.0),
        min_size: Some(Size::new(460.0, 560.0)),
        decorations: false,
        transparent: false,
        // On Windows, launch hidden so `win_wm::init_and_show_window` attaches WM-exempt owner before first paint!
        visible: !cfg!(target_os = "windows"),
        icon: load_window_icon(),
        ..window::Settings::default()
    };

    #[cfg(target_os = "linux")]
    {
        win_settings.platform_specific.application_id = "app.soniva.desktop".to_string();
    }

    iced::application(App::boot, App::update, App::view)
        .title(App::title)
        .subscription(App::subscription)
        .theme(App::theme)
        .scale_factor(App::scale_factor)
        .font(FONT_GEIST_REGULAR)
        .font(FONT_GEIST_SEMIBOLD)
        .font(FONT_GEIST_MONO)
        .font(FONT_GENZEN)
        .default_font(FONT_SANS)
        .window(win_settings)
        .run()
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::engine::{decode_chunked, parse_http_response};
    use crate::material::sample_odometer_columns;
    use crate::model::LyricsInfo;

    #[test]
    fn spring_converges_without_overshoot() {
        let mut s = Spring::spatial_default(0.0);
        s.set_target(1.0);
        let mut max_v = 0.0f32;
        for _ in 0..240 {
            s.step(1.0 / 120.0);
            max_v = max_v.max(s.value);
        }
        assert!((s.value - 1.0).abs() < 0.01, "expected convergence to 1.0, got {}", s.value);
        assert!(max_v < 1.02, "expected critically damped motion without overshoot, max={max_v}");
    }

    #[test]
    fn wm_exempt_style_masks_drop_thickframe_and_keep_appwindow() {
        let orig = win_wm::WS_CAPTION | win_wm::WS_THICKFRAME | win_wm::WS_MAXIMIZEBOX;
        let orig_ex = win_wm::WS_EX_TOOLWINDOW | win_wm::WS_EX_WINDOWEDGE;
        let (st, ex) = win_wm::compute_wm_exempt_styles(orig, orig_ex);
        assert_eq!(st & win_wm::WS_THICKFRAME, 0);
        assert_eq!(st & win_wm::WS_CAPTION, 0);
        assert_ne!(st & win_wm::WS_POPUP, 0);
        assert_ne!(st & win_wm::WS_MINIMIZEBOX, 0);
        assert_eq!(ex & win_wm::WS_EX_TOOLWINDOW, 0);
        assert_ne!(ex & win_wm::WS_EX_APPWINDOW, 0);
    }

    #[test]
    fn subeana_lyrics_style_deserializes_from_engine_json() {
        let raw = r#"{"synced":true,"formatLabel":"LRC","subeanaStyle":true,"lines":[{"s":0,"e":2000,"t":"全て歌詞の所為です。"}]}"#;
        let info: LyricsInfo = serde_json::from_str(raw).unwrap();
        assert!(info.subeana_style);
        assert!(info.synced);
        assert_eq!(info.lines.len(), 1);
    }

    #[test]
    fn odometer_columns_roll_carry_digits_smoothly() {
        let cols = sample_odometer_columns(99.5);
        assert_eq!(cols.len(), 3);
        assert_eq!(cols[0].lower, ' ');
        assert_eq!(cols[0].upper, '1');
        assert!((cols[0].frac - 0.5).abs() < 0.01);
        assert_eq!(cols[2].lower, '9');
        assert_eq!(cols[2].upper, '0');
    }

    #[test]
    fn eq_bands_csv_roundtrips_and_clamps() {
        let parsed = parse_eq_bands_csv("15, 6.5, 0, -2, -15, 1, 2, 3, 4, 5").unwrap();
        assert_eq!(parsed[0], 12.0);
        assert_eq!(parsed[4], -12.0);
        let csv = format_eq_bands_csv(&parsed);
        assert_eq!(parse_eq_bands_csv(&csv).unwrap(), parsed);
    }

    #[test]
    fn http_chunked_response_decodes_cleanly() {
        let raw = b"HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n5\r\nhello\r\n6\r\n world\r\n0\r\n\r\n";
        let (st, body) = parse_http_response(raw).unwrap();
        assert_eq!(st, 200);
        assert_eq!(body, b"hello world");
        assert_eq!(decode_chunked(b"4\r\ntest\r\n0\r\n\r\n").unwrap(), b"test");
    }

    #[test]
    fn swipe_deck_commits_on_distance_or_fling_velocity() {
        assert_eq!(motion::decide_swipe_dir(-80.0, 0.0, 64.0), 1);
        assert_eq!(motion::decide_swipe_dir(80.0, 0.0, 64.0), -1);
        assert_eq!(motion::decide_swipe_dir(-12.0, -540.0, 64.0), 1);
        assert_eq!(motion::decide_swipe_dir(12.0, 540.0, 64.0), -1);
        assert_eq!(motion::decide_swipe_dir(15.0, 120.0, 64.0), 0);
    }
}
