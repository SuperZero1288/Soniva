#![cfg_attr(target_os = "windows", windows_subsystem = "windows")]

mod engine;
mod model;
mod render_fx;
mod theme;
mod view_chrome;
mod view_player;
mod view_screens;
mod view_settings;
mod win_wm;

use crate::engine::{EngineClient, EngineEvent, engine_subscription};
use crate::model::{
    BrowseData, EngineState, HomeData, LibraryData, SearchData, Shelf, Song,
};
use crate::render_fx::{
    PreviewFocus, SupernovaCanvas, SupernovaState, dot_matrix_bg_widget,
    make_blurred_backdrop_handle, nothing_atmosphere, solid_bleed, supernova_widget,
};
use crate::theme::{
    AppThemeWeights, FONT_GENZEN, FONT_GEIST_MONO, FONT_GEIST_REGULAR, FONT_GEIST_SEMIBOLD,
    FONT_SANS, PlayerThemeWeights, Spring, UiScheme, with_alpha,
};
use iced::keyboard::{self, Key};
use iced::widget::image::Handle as ImgHandle;
use iced::widget::{container, stack};
use iced::{
    Background, Border, Color, Element, Length, Point, Size, Subscription, Task, Theme, event,
    mouse, window,
};
use serde_json::json;
use std::collections::{HashMap, HashSet};
use std::time::Instant;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum DesktopTab {
    Home,
    Search,
    Library,
    Settings,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum LibraryTab {
    YouTube,
    SoundCloud,
    Local,
    History,
    Setlists,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum SettingsCat {
    Appearance,
    Accounts,
    Playback,
    Equalizer,
    Discord,
    About,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ChipPopup {
    Output,
    Bpm,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum LaunchOverlay {
    InitialSetup,
    UpdateComplete,
}

#[derive(Debug, Clone)]
pub struct BrowseRoute {
    pub id: String,
    pub params: String,
    pub title: String,
}

#[derive(Debug, Clone)]
pub enum Message {
    Noop,
    Engine(EngineEvent),
    Frame(Instant),
    WindowOpened(window::Id),
    WindowIdReady(Option<window::Id>, Option<u64>),
    WindowResized(Size),
    WindowDrag,
    WindowMinimize,
    WindowToggleMaximize,
    WindowClose,
    KeyPressed(Key, keyboard::Modifiers),
    GlobalMouseReleased,

    // Navigation
    SelectTab(DesktopTab),
    SelectLibraryTab(LibraryTab),
    SelectSettingsCat(SettingsCat),
    PopSettingsCat,
    OpenBrowse(String, String, String),
    PopBrowse,

    // Data loads & Home/Search/Library interactions
    RefreshHome,
    SelectMood(Option<String>),
    ToggleSpeedDialBit(i32),
    SetMixPage(usize, usize),
    HomeLoaded(Result<HomeData, String>),
    SearchInput(String),
    SubmitSearch,
    PickSuggestion(String),
    SetSearchFilter(usize),
    RemoveRecentSearch(String),
    ClearRecentSearches,
    SuggestLoaded(Result<Vec<String>, String>),
    SearchLoaded(Result<SearchData, String>),
    BrowseLoaded(Result<BrowseData, String>),
    RelatedLoaded(Result<Vec<Shelf>, String>),
    RefreshLibrary,
    LibraryLoaded(Result<LibraryData, String>),
    NewSetlistNameInput(String),
    CreateSetlist,
    DeleteSetlist(String),

    // Artwork & GPU effect textures
    ArtLoaded {
        url: String,
        handle: ImgHandle,
        blur: Option<ImgHandle>,
        solid: Option<(ImgHandle, ImgHandle)>,
        frost: Option<(ImgHandle, ImgHandle)>,
    },

    // Playback & Queue
    PlaySong(Song),
    PlayQueue(Vec<Song>, usize, String),
    PlayNext(Song),
    PlaySpeedDialRandom,
    TogglePlay,
    NextTrack,
    PrevTrack,
    ToggleShuffle,
    CycleRepeat,
    QueueJump(usize),
    AddToQueue(Song),
    ToggleLike(Song, bool),
    SeekMs(i64),
    SeekScrub(f32, bool),
    SetVolume(f32),
    VolumeWheel(f32),
    VolumeHover(bool),
    ToggleMute,
    SetOutput(Option<String>),
    ReloadLyrics,
    PickLrcFile,
    LrcPicked(Option<String>),

    // Player Morph, Swipe & Popups
    ExpandPlayer,
    CollapsePlayer,
    TogglePlayerStage(i32),
    OpenChipPopup(ChipPopup),
    CloseChipPopup,
    ToggleQuickSheet,
    OpenEqSettings,
    JacketDragStart,
    JacketDragMove(Point),
    JacketDragEnd,

    // Settings, Prefs, Preview, EQ, Auth, Local, Updater, Setup, Supernova
    SetPrefInt(&'static str, i32),
    SetPrefBool(&'static str, bool),
    SetPrefIntAndFocus(&'static str, i32, PreviewFocus),
    SetPrefBoolAndFocus(&'static str, bool, PreviewFocus),
    TogglePreviewOrientation,
    SetPreviewFocus(PreviewFocus),
    SelectEqPreset(i32),
    EqBandChanged(usize, f32),
    EqResetFlat,
    EqColorPick(usize),
    EqCustomNameInput(String),
    SaveCustomEq,
    DeleteCustomEq(i32),
    ToggleAccountsDropdown,
    StartGoogleDeviceLogin,
    SwitchYtmAccount(String),
    RemoveYtmAccount(String),
    YtmCookieInput(String),
    SubmitYtmCookie,
    ScTokenInput(String),
    SubmitScToken,
    LogoutSoundCloud,
    PickLocalFolder,
    LocalFolderPicked(Option<String>),
    PickLocalFile,
    LocalFilePicked(Option<String>),
    ClearCache,
    CheckUpdate,
    DismissUpdateDialog,
    OpenExternalUrl(String),
    SetupStep(usize),
    FinishSetup,
    OpenSetupWizard,
    StartSupernova,
    ReleaseSupernovaHold,
    SupernovaPointer(f32, f32),
    CloseSupernova,
    ActionDone(Result<serde_json::Value, String>),
}

pub struct App {
    pub win_id: Option<window::Id>,
    pub raw_win_handle: Option<u64>,
    pub win_size: Size,
    pub maximized: bool,

    pub client: Option<EngineClient>,
    pub connected: bool,
    pub engine_status: String,
    pub engine_state: EngineState,

    // Smooth critically-damped springs (120–240 Hz!)
    pub last_frame: Option<Instant>,
    pub anim_time: f32,
    pub wave_phase: f32,
    pub core_from: UiScheme,
    pub core_to: UiScheme,
    pub core_morph: Spring,
    pub player_from: UiScheme,
    pub player_to: UiScheme,
    pub player_morph: Spring,
    pub app_w_from: AppThemeWeights,
    pub app_w_to: AppThemeWeights,
    pub player_w_from: PlayerThemeWeights,
    pub player_w_to: PlayerThemeWeights,

    pub expand_spring: Spring,
    pub pause_dim_spring: Spring,
    pub preview_land_spring: Spring,
    pub preview_landscape: bool,
    pub preview_focus: PreviewFocus,
    pub preview_focus_spring: Spring,

    // 2-Phase Jacket Swipe + Solid Blur-Dissolve
    pub swipe_dragging: bool,
    pub swipe_start_x: Option<f32>,
    pub swipe_last_x: f32,
    pub swipe_tx: Spring,
    pub swipe_phase1_dir: i32,
    pub solid_skip_blur: Spring,
    pub solid_skip_pending_dir: i32,

    // Real-time Playback & Live Odometer & 144 Hz Spectrum Trails
    pub live_pos_ms: i64,
    pub live_buf_pct: f32,
    pub scrub_pos_ms: Option<i64>,
    pub live_bpm_val: Option<f32>,
    pub live_bpm_est: bool,
    pub bpm_odo_spring: Spring,
    pub muted: bool,
    pub saved_vol: f32,
    pub vol_hover: bool,
    pub vol_chip_timer: f32,
    pub vol_chip_alpha: Spring,
    pub vol_odo_spring: Spring,
    pub spec_live: Vec<f32>,
    pub spec_t1: Vec<f32>,
    pub spec_t2: Vec<f32>,
    pub spec_t3: Vec<f32>,

    // Navigation & Loaded Data
    pub active_tab: DesktopTab,
    pub library_tab: LibraryTab,
    pub settings_cat: Option<SettingsCat>,
    pub browse_stack: Vec<BrowseRoute>,
    pub browse_data: Option<BrowseData>,
    pub home: Option<HomeData>,
    pub home_loading: bool,
    pub active_mood: Option<String>,
    pub mix_pages: HashMap<usize, usize>,
    pub search_query: String,
    pub search_suggestions: Vec<String>,
    pub search_results: Option<SearchData>,
    pub search_filter: usize,
    pub recent_searches: Vec<String>,
    pub library: Option<LibraryData>,
    pub new_setlist_name: String,
    pub related_shelves: Vec<Shelf>,
    pub last_related_id: String,

    // Player UI overlays
    pub player_expanded: bool,
    pub player_stage_tab: i32,
    pub chip_popup: Option<ChipPopup>,
    pub show_quick_sheet: bool,

    // Settings, Setup, Update & Pure Vertical Slide Snack
    pub eq_bands: [f32; 10],
    pub eq_color_idx: usize,
    pub eq_custom_name: String,
    pub accounts_dropdown_open: bool,
    pub ytm_cookie_input: String,
    pub sc_token_input: String,
    pub launch_overlay: Option<LaunchOverlay>,
    pub setup_step: usize,
    pub show_update_dialog: bool,
    pub snack_spring: Spring,
    pub snack_text: String,
    pub snack_timer: f32,

    // GPU Artwork & Effects Cache
    pub art_cache: HashMap<String, ImgHandle>,
    pub art_inflight: HashSet<String>,
    pub current_art_url: String,
    pub current_art_handle: Option<ImgHandle>,
    pub blur_backdrop: Option<ImgHandle>,
    pub solid_bleed: Option<(ImgHandle, ImgHandle)>,
    pub nothing_frost: Option<(ImgHandle, ImgHandle)>,
    pub grain_handle: ImgHandle,

    // 120 Hz SUPERNOVA Easter Egg
    pub supernova: SupernovaState,
}

impl App {
    fn boot() -> (Self, Task<Message>) {
        let def_core = UiScheme::from(&model::SchemeArgb::default());
        let def_w = AppThemeWeights::target_for(3); // Graphite PC default
        let def_pw = PlayerThemeWeights::target_for(0, 0);

        let app = Self {
            win_id: None,
            raw_win_handle: None,
            win_size: Size::new(1360.0 / 1.16, 840.0 / 1.16),
            maximized: false,
            client: None,
            connected: false,
            engine_status: "エンジン接続中…".into(),
            engine_state: EngineState::default(),
            last_frame: None,
            anim_time: 0.0,
            wave_phase: 0.0,
            core_from: def_core,
            core_to: def_core,
            core_morph: Spring::theme_morph(1.0),
            player_from: def_core,
            player_to: def_core,
            player_morph: Spring::theme_morph(1.0),
            app_w_from: def_w,
            app_w_to: def_w,
            player_w_from: def_pw,
            player_w_to: def_pw,
            expand_spring: Spring::liquid(0.0),
            pause_dim_spring: Spring::spatial_default(0.0),
            preview_land_spring: Spring::liquid(1.0),
            preview_landscape: true,
            preview_focus: PreviewFocus::Full,
            preview_focus_spring: Spring::liquid(0.0),
            swipe_dragging: false,
            swipe_start_x: None,
            swipe_last_x: 0.0,
            swipe_tx: Spring::spatial_fast(0.0),
            swipe_phase1_dir: 0,
            solid_skip_blur: Spring::spatial_default(0.0),
            solid_skip_pending_dir: 0,
            live_pos_ms: 0,
            live_buf_pct: 0.0,
            scrub_pos_ms: None,
            live_bpm_val: None,
            live_bpm_est: false,
            bpm_odo_spring: Spring::spatial_default(120.0),
            muted: false,
            saved_vol: 1.0,
            vol_hover: false,
            vol_chip_timer: 0.0,
            vol_chip_alpha: Spring::spatial_fast(0.0),
            vol_odo_spring: Spring::spatial_fast(100.0),
            spec_live: vec![0.0; 48],
            spec_t1: vec![0.0; 48],
            spec_t2: vec![0.0; 48],
            spec_t3: vec![0.0; 48],
            active_tab: DesktopTab::Home,
            library_tab: LibraryTab::YouTube,
            settings_cat: None, // Mobile-ported Settings Hub (NO left sidebar!)
            browse_stack: Vec::new(),
            browse_data: None,
            home: None,
            home_loading: true,
            active_mood: None,
            mix_pages: HashMap::new(),
            search_query: String::new(),
            search_suggestions: Vec::new(),
            search_results: None,
            search_filter: 0,
            recent_searches: Vec::new(),
            library: None,
            new_setlist_name: String::new(),
            related_shelves: Vec::new(),
            last_related_id: String::new(),
            player_expanded: false,
            player_stage_tab: 0,
            chip_popup: None,
            show_quick_sheet: false,
            eq_bands: [0.0; 10],
            eq_color_idx: 0,
            eq_custom_name: String::new(),
            accounts_dropdown_open: false,
            ytm_cookie_input: String::new(),
            sc_token_input: String::new(),
            launch_overlay: None,
            setup_step: 0,
            show_update_dialog: false,
            snack_spring: Spring::new(0.0, 360.0, 0.94),
            snack_text: String::new(),
            snack_timer: 0.0,
            art_cache: HashMap::new(),
            art_inflight: HashSet::new(),
            current_art_url: String::new(),
            current_art_handle: None,
            blur_backdrop: None,
            solid_bleed: None,
            nothing_frost: None,
            grain_handle: nothing_atmosphere::grain_overlay_handle(),
            supernova: SupernovaState::default(),
        };

        let init_win = window::oldest().and_then(|id| {
            window::raw_id::<Message>(id).map(move |raw| Message::WindowIdReady(Some(id), Some(raw)))
        });
        (app, init_win)
    }

    /// Global FHD UI scale matching Java `DEFAULT_FHD_UI_SCALE = 1.16f` (`[1.00, 1.16, 1.28]`).
    pub fn scale_factor(&self) -> f32 {
        match self.engine_state.prefs.desktop_ui_scale_idx {
            0 => 1.00,
            2 => 1.28,
            _ => 1.16,
        }
    }

    pub fn active_core_scheme(&self) -> UiScheme {
        let t = self.core_morph.value.clamp(0.0, 1.0);
        if t >= 0.996 { self.core_to } else { UiScheme::lerp(&self.core_from, &self.core_to, t) }
    }

    pub fn active_player_scheme(&self) -> UiScheme {
        let t = self.player_morph.value.clamp(0.0, 1.0);
        if t >= 0.996 { self.player_to } else { UiScheme::lerp(&self.player_from, &self.player_to, t) }
    }

    pub fn active_app_weights(&self) -> AppThemeWeights {
        let t = self.core_morph.value.clamp(0.0, 1.0);
        if t >= 0.996 { self.app_w_to } else { AppThemeWeights::lerp(self.app_w_from, self.app_w_to, t) }
    }

    pub fn active_player_weights(&self) -> PlayerThemeWeights {
        let t = self.player_morph.value.clamp(0.0, 1.0);
        if t >= 0.996 { self.player_w_to } else { PlayerThemeWeights::lerp(self.player_w_from, self.player_w_to, t) }
    }

    pub fn display_pos_ms(&self) -> i64 {
        self.scrub_pos_ms.unwrap_or(self.live_pos_ms)
    }

    fn show_snack(&mut self, msg: impl Into<String>) {
        self.snack_text = msg.into();
        self.snack_timer = 2.4;
        self.snack_spring.set_target(1.0);
    }

    fn needs_frame_tick(&self) -> bool {
        self.core_morph.is_active()
            || self.player_morph.is_active()
            || self.expand_spring.is_active()
            || self.pause_dim_spring.is_active()
            || self.preview_land_spring.is_active()
            || self.preview_focus_spring.is_active()
            || self.swipe_tx.is_active()
            || self.solid_skip_blur.is_active()
            || self.bpm_odo_spring.is_active()
            || self.vol_chip_alpha.is_active()
            || self.vol_odo_spring.is_active()
            || self.vol_chip_timer > 0.0
            || self.snack_timer > 0.0
            || self.snack_spring.is_active()
            || self.supernova.active
            || (self.engine_state.playing && (self.expand_spring.value > 0.05 || self.active_tab == DesktopTab::Settings))
            || (self.active_tab == DesktopTab::Settings && self.settings_cat == Some(SettingsCat::Appearance) && self.engine_state.prefs.spectrum_enabled)
    }

    fn apply_engine_state(&mut self, next: EngineState) -> Task<Message> {
        let prev_wm = self.engine_state.prefs.desktop_wm_managed;
        let first_sync = self.engine_state.version.is_empty();

        // Smooth Mobile Scheme.lerp + AppThemeWeights.lerp morph (zero bouncy pop!)
        let next_core = UiScheme::from(&next.core_scheme);
        let next_app_w = AppThemeWeights::target_for(next.prefs.app_theme);
        if first_sync {
            self.core_from = next_core;
            self.core_to = next_core;
            self.app_w_from = next_app_w;
            self.app_w_to = next_app_w;
            self.core_morph.snap(1.0);
        } else if !self.core_to.equals_key(&next_core) || self.app_w_to != next_app_w {
            self.core_from = self.active_core_scheme();
            self.core_to = next_core;
            self.app_w_from = self.active_app_weights();
            self.app_w_to = next_app_w;
            self.core_morph.stiffness = match next.prefs.app_theme { 2 => 210.0, 3 => 190.0, _ => 165.0 };
            self.core_morph.snap(0.0);
            self.core_morph.set_target(1.0);
        }

        let next_pl = UiScheme::from(&next.player_scheme);
        let next_pw = PlayerThemeWeights::target_for(next.prefs.player_art_theme, next.prefs.player_ctrl_theme);
        if first_sync {
            self.player_from = next_pl;
            self.player_to = next_pl;
            self.player_w_from = next_pw;
            self.player_w_to = next_pw;
            self.player_morph.snap(1.0);
        } else if !self.player_to.equals_key(&next_pl) || self.player_w_to != next_pw {
            self.player_from = self.active_player_scheme();
            self.player_to = next_pl;
            self.player_w_from = self.active_player_weights();
            self.player_w_to = next_pw;
            self.player_morph.stiffness = 195.0;
            self.player_morph.snap(0.0);
            self.player_morph.set_target(1.0);
        }

        if first_sync {
            if !next.prefs.setup_done {
                self.launch_overlay = Some(LaunchOverlay::InitialSetup);
                self.setup_step = 0;
            } else if !next.prefs.last_app_version.is_empty() && next.prefs.last_app_version != next.version {
                self.launch_overlay = Some(LaunchOverlay::UpdateComplete);
            }
        }

        if let Some(u) = &next.update {
            if u.status == "available" && self.engine_state.update.as_ref().map(|x| x.status.as_str()) != Some("available") {
                self.show_update_dialog = true;
            }
        }

        // Sync EQ bands
        if next.prefs.eq_preset < 0 {
            let parsed: Vec<f32> = next.prefs.eq_custom_bands.split(',').filter_map(|s| s.trim().parse().ok()).collect();
            for i in 0..10 {
                if let Some(&v) = parsed.get(i) { self.eq_bands[i] = v; }
            }
        } else if let Some(pr) = next.eq_builtins.iter().find(|p| p.id == next.prefs.eq_preset) {
            for i in 0..10 {
                if let Some(&v) = pr.bands.get(i) { self.eq_bands[i] = v; }
            }
        }

        if !next.prefs.local_media_enabled && self.library_tab == LibraryTab::Local {
            self.library_tab = LibraryTab::YouTube;
        }

        if let Some(b) = next.bpm.as_ref() {
            if b.value > 1.0 {
                self.live_bpm_val = Some(b.value);
                self.live_bpm_est = b.is_est;
                self.bpm_odo_spring.set_target(b.value);
            }
        }

        self.live_pos_ms = next.pos;
        self.live_buf_pct = next.buf;
        if !self.muted {
            self.vol_odo_spring.set_target((next.volume * 100.0).clamp(0.0, 100.0));
        }

        let want_shrink = !next.playing || self.scrub_pos_ms.is_some() || self.swipe_dragging;
        self.pause_dim_spring.set_target(if want_shrink { 1.0 } else { 0.0 });

        let cur_thumb = next.current.as_ref().map(|s| s.th.clone()).unwrap_or_default();
        let next_wm = next.prefs.desktop_wm_managed;
        self.engine_state = next;

        if !first_sync && prev_wm != next_wm {
            if let Some(raw) = self.raw_win_handle {
                win_wm::apply_window_wm_mode(raw, next_wm, self.maximized);
            }
        }

        let mut tasks = Vec::new();
        if !cur_thumb.is_empty() && cur_thumb != self.current_art_url {
            self.current_art_url = cur_thumb.clone();
            self.current_art_handle = self.art_cache.get(&cur_thumb).cloned();
            tasks.push(self.fetch_art_task(cur_thumb, 720, true));
        } else if cur_thumb.is_empty() {
            self.current_art_url.clear();
            self.current_art_handle = None;
        }
        if self.player_stage_tab == 3 && !self.engine_state.related_id.is_empty() && self.engine_state.related_id != self.last_related_id {
            self.last_related_id = self.engine_state.related_id.clone();
            if let Some(c) = self.client.clone() {
                let rid = self.last_related_id.clone();
                tasks.push(Task::perform(async move { c.get_related(&rid).await }, Message::RelatedLoaded));
            }
        }
        Task::batch(tasks)
    }

    fn fetch_art_task(&mut self, url: String, size: u32, build_fx: bool) -> Task<Message> {
        if url.is_empty() {
            return Task::none();
        }
        if !build_fx && (self.art_cache.contains_key(&url) || self.art_inflight.contains(&url)) {
            return Task::none();
        }
        self.art_inflight.insert(url.clone());
        let Some(client) = self.client.clone() else {
            return Task::none();
        };
        let win_w = self.win_size.width;
        let win_h = self.win_size.height;
        Task::perform(
            async move {
                let bytes = client.get_art_bytes(&url, size, build_fx).await.ok()?;
                tokio::task::spawn_blocking(move || {
                    let img = image::load_from_memory(&bytes).ok()?.to_rgba8();
                    let (w, h) = img.dimensions();
                    let handle = ImgHandle::from_rgba(w, h, img.clone().into_raw());
                    if build_fx {
                        let blur = Some(make_blurred_backdrop_handle(&img));
                        let frost = Some(nothing_atmosphere::frosted_pair(&img));
                        let land = win_w >= win_h;
                        let cw = if land { 420 } else { 280 };
                        let ch = if land { 260 } else { 420 };
                        let solid = Some(solid_bleed::compose(
                            &img,
                            cw,
                            ch,
                            if land { 0.25 } else { 0.50 },
                            if land { 0.49 } else { 0.31 },
                            land,
                        ));
                        Some((url, handle, blur, solid, frost))
                    } else {
                        Some((url, handle, None, None, None))
                    }
                })
                .await
                .ok()
                .flatten()
            },
            |opt| match opt {
                Some((url, handle, blur, solid, frost)) => Message::ArtLoaded { url, handle, blur, solid, frost },
                None => Message::Noop,
            },
        )
    }

    fn prefetch_thumbs(&mut self, urls: Vec<String>) -> Task<Message> {
        let mut tasks = Vec::new();
        for u in urls.into_iter().take(48) {
            if !u.is_empty() && !self.art_cache.contains_key(&u) && !self.art_inflight.contains(&u) {
                tasks.push(self.fetch_art_task(u, 240, false));
            }
        }
        Task::batch(tasks)
    }

    fn send_action(&self, body: serde_json::Value) -> Task<Message> {
        let Some(c) = self.client.clone() else { return Task::none(); };
        Task::perform(async move { c.post_action(body).await }, Message::ActionDone)
    }

    fn update(&mut self, msg: Message) -> Task<Message> {
        match msg {
            Message::Noop => Task::none(),

            Message::WindowOpened(id) => {
                self.win_id = Some(id);
                window::raw_id::<Message>(id).map(move |raw| Message::WindowIdReady(Some(id), Some(raw)))
            }

            Message::WindowIdReady(id, raw) => {
                if id.is_some() { self.win_id = id; }
                if let Some(r) = raw {
                    self.raw_win_handle = Some(r);
                    // Configure WM-exemption & WndProc subclass BEFORE first SW_SHOW on Windows!
                    win_wm::init_and_show_window(r, self.engine_state.prefs.desktop_wm_managed, 1360, 840);
                }
                Task::none()
            }

            Message::WindowResized(sz) => {
                self.win_size = sz;
                if !self.current_art_url.is_empty() && self.engine_state.prefs.player_art_theme == 1 {
                    let u = self.current_art_url.clone();
                    return self.fetch_art_task(u, 720, true);
                }
                Task::none()
            }

            Message::WindowDrag => {
                if let Some(id) = self.win_id { window::drag(id) } else { Task::none() }
            }
            Message::WindowMinimize => {
                if let Some(raw) = self.raw_win_handle {
                    if win_wm::minimize_window(raw) {
                        return Task::none();
                    }
                }
                if let Some(id) = self.win_id { window::minimize(id, true) } else { Task::none() }
            }
            Message::WindowToggleMaximize => {
                self.maximized = !self.maximized;
                if let Some(raw) = self.raw_win_handle {
                    if win_wm::toggle_custom_maximize(raw, self.engine_state.prefs.desktop_wm_managed, self.maximized) {
                        return Task::none();
                    }
                    win_wm::apply_window_wm_mode(raw, self.engine_state.prefs.desktop_wm_managed, self.maximized);
                }
                if let Some(id) = self.win_id { window::maximize(id, self.maximized) } else { Task::none() }
            }
            Message::WindowClose => {
                if let Some(c) = self.client.clone() {
                    let _ = Task::perform(async move { let _ = c.post_action(json!({"cmd":"shutdown"})).await; }, |_| Message::Noop);
                }
                iced::exit()
            }

            Message::GlobalMouseReleased => {
                if self.supernova.active && self.supernova.holding {
                    self.supernova.release_hold();
                }
                Task::none()
            }

            Message::KeyPressed(key, mods) => {
                // Block ALL keyboard input during Act 3 Supernova reassembly!
                if self.supernova.active && self.supernova.exploded {
                    return Task::none();
                }
                match key.as_ref() {
                    Key::Named(keyboard::key::Named::Escape) => {
                        if self.supernova.active { self.supernova.active = false; }
                        else if self.chip_popup.is_some() { self.chip_popup = None; }
                        else if self.show_quick_sheet { self.show_quick_sheet = false; }
                        else if self.player_expanded { return self.update(Message::CollapsePlayer); }
                        else if !self.browse_stack.is_empty() { return self.update(Message::PopBrowse); }
                        else if self.active_tab == DesktopTab::Settings && self.settings_cat.is_some() {
                            self.settings_cat = None;
                        }
                    }
                    Key::Character("f") if mods.control() => {
                        self.player_expanded = false;
                        self.expand_spring.set_target(0.0);
                        self.browse_stack.clear();
                        self.active_tab = DesktopTab::Search;
                    }
                    Key::Named(keyboard::key::Named::ArrowRight) if mods.control() => return self.update(Message::NextTrack),
                    Key::Named(keyboard::key::Named::ArrowLeft) if mods.control() => return self.update(Message::PrevTrack),
                    _ => {}
                }
                Task::none()
            }

            Message::Engine(ev) => match ev {
                EngineEvent::Connected(client) => {
                    self.client = Some(client.clone());
                    self.connected = true;
                    self.engine_status.clear();
                    let c1 = client.clone();
                    let c2 = client.clone();
                    Task::batch([
                        Task::perform(async move { c1.get_home(None).await }, Message::HomeLoaded),
                        Task::perform(async move { c2.get_library().await }, Message::LibraryLoaded),
                    ])
                }
                EngineEvent::State(st) => self.apply_engine_state(*st),
                EngineEvent::Tick(tk) => {
                    self.live_pos_ms = tk.pos;
                    self.live_buf_pct = tk.buf;
                    self.engine_state.dur = tk.dur;
                    self.engine_state.buf = tk.buf;
                    self.engine_state.playing = tk.playing;
                    if let Some(b) = tk.live_bpm {
                        self.live_bpm_val = Some(b);
                        self.live_bpm_est = tk.live_bpm_est;
                        self.bpm_odo_spring.set_target(b);
                    }
                    if !tk.spec.is_empty() {
                        if self.spec_live.len() != tk.spec.len() {
                            self.spec_live = vec![0.0; tk.spec.len()];
                            self.spec_t1 = vec![0.0; tk.spec.len()];
                            self.spec_t2 = vec![0.0; tk.spec.len()];
                            self.spec_t3 = vec![0.0; tk.spec.len()];
                        }
                        for (i, &target) in tk.spec.iter().enumerate() {
                            let cur = self.spec_live[i];
                            let alpha = if target > cur { 0.45 } else { 0.22 };
                            self.spec_live[i] = cur + (target - cur) * alpha;
                        }
                    }
                    Task::none()
                }
                EngineEvent::Status(s) => { self.engine_status = s; Task::none() }
                EngineEvent::Error(e) => { self.engine_status = e.clone(); self.show_snack(e); Task::none() }
            },

            Message::Frame(now) => {
                let dt = self
                    .last_frame
                    .map(|p| now.duration_since(p).as_secs_f32().clamp(0.001, 0.05))
                    .unwrap_or(1.0 / 120.0);
                self.last_frame = Some(now);
                self.anim_time += dt;
                if self.engine_state.playing {
                    self.wave_phase = (self.wave_phase + dt * (2.0 * std::f32::consts::PI / 2.4)) % (2.0 * std::f32::consts::PI);
                    let k1 = 1.0 - (-dt * 18.0).exp();
                    let k2 = 1.0 - (-dt * 10.0).exp();
                    let k3 = 1.0 - (-dt * 6.0).exp();
                    for i in 0..self.spec_live.len() {
                        self.spec_t1[i] += (self.spec_live[i] - self.spec_t1[i]) * k1;
                        self.spec_t2[i] += (self.spec_t1[i] - self.spec_t2[i]) * k2;
                        self.spec_t3[i] += (self.spec_t2[i] - self.spec_t3[i]) * k3;
                    }
                }

                self.core_morph.step(dt);
                self.player_morph.step(dt);
                self.expand_spring.step(dt);
                self.pause_dim_spring.step(dt);
                self.preview_land_spring.step(dt);
                self.preview_focus_spring.step(dt);
                self.bpm_odo_spring.step(dt);
                self.vol_odo_spring.step(dt);

                if self.vol_chip_timer > 0.0 {
                    self.vol_chip_timer = (self.vol_chip_timer - dt).max(0.0);
                }
                self.vol_chip_alpha.set_target(if self.vol_hover || self.vol_chip_timer > 0.0 { 1.0 } else { 0.0 });
                self.vol_chip_alpha.step(dt);

                if self.snack_timer > 0.0 {
                    self.snack_timer = (self.snack_timer - dt).max(0.0);
                    if self.snack_timer <= 0.0 {
                        self.snack_spring.set_target(0.0);
                    }
                }
                self.snack_spring.step(dt);

                let mut post_task = Task::none();
                if !self.swipe_tx.step(dt) && self.swipe_phase1_dir != 0 {
                    let dir = self.swipe_phase1_dir;
                    self.swipe_phase1_dir = 0;
                    let is_mat = self.engine_state.prefs.player_art_theme == 0;
                    let span = (self.win_size.width * 0.56).max(440.0);
                    let in_start = view_player::swipe_incoming_start(dir, span, is_mat);
                    self.swipe_tx.snap(in_start);
                    self.swipe_tx.set_target(0.0);
                    post_task = self.send_action(json!({ "cmd": if dir > 0 { "next" } else { "prev" } }));
                }
                if !self.solid_skip_blur.step(dt) && self.solid_skip_pending_dir != 0 {
                    let dir = self.solid_skip_pending_dir;
                    self.solid_skip_pending_dir = 0;
                    self.solid_skip_blur.set_target(0.0);
                    post_task = self.send_action(json!({ "cmd": if dir > 0 { "next" } else { "prev" } }));
                }

                if self.supernova.active && self.supernova.step(dt) {
                    self.active_tab = DesktopTab::Home;
                    self.settings_cat = None;
                    self.browse_stack.clear();
                    self.player_expanded = false;
                    self.expand_spring.set_target(0.0);
                }

                post_task
            }

            Message::SelectTab(tab) => {
                self.player_expanded = false;
                self.expand_spring.set_target(0.0);
                self.browse_stack.clear();
                if tab == DesktopTab::Settings && self.active_tab == DesktopTab::Settings {
                    self.settings_cat = None; // Tapping Settings again returns to Settings Hub!
                }
                self.active_tab = tab;
                if tab == DesktopTab::Library {
                    return self.update(Message::RefreshLibrary);
                }
                Task::none()
            }
            Message::SelectLibraryTab(lt) => { self.library_tab = lt; Task::none() }
            Message::SelectSettingsCat(cat) => {
                self.player_expanded = false;
                self.expand_spring.set_target(0.0);
                self.browse_stack.clear();
                self.active_tab = DesktopTab::Settings;
                self.settings_cat = Some(cat);
                self.preview_focus = PreviewFocus::Full;
                self.preview_focus_spring.snap(0.0);
                Task::none()
            }
            Message::PopSettingsCat => {
                self.settings_cat = None;
                self.preview_focus = PreviewFocus::Full;
                self.preview_focus_spring.snap(0.0);
                Task::none()
            }
            Message::OpenBrowse(id, params, title) => {
                self.player_expanded = false;
                self.expand_spring.set_target(0.0);
                self.browse_data = None;
                self.browse_stack.push(BrowseRoute { id: id.clone(), params: params.clone(), title });
                if let Some(c) = self.client.clone() {
                    return Task::perform(async move { c.get_browse(&id, if params.is_empty() { None } else { Some(&params) }).await }, Message::BrowseLoaded);
                }
                Task::none()
            }
            Message::PopBrowse => {
                self.browse_stack.pop();
                if let Some(prev) = self.browse_stack.last().cloned() {
                    self.browse_data = None;
                    if let Some(c) = self.client.clone() {
                        return Task::perform(async move { c.get_browse(&prev.id, if prev.params.is_empty() { None } else { Some(&prev.params) }).await }, Message::BrowseLoaded);
                    }
                } else {
                    self.browse_data = None;
                }
                Task::none()
            }

            Message::RefreshHome => {
                self.home_loading = true;
                let mood = self.active_mood.clone();
                if let Some(c) = self.client.clone() {
                    return Task::perform(async move { c.get_home(mood.as_deref()).await }, Message::HomeLoaded);
                }
                Task::none()
            }
            Message::SelectMood(m) => {
                self.active_mood = m;
                self.update(Message::RefreshHome)
            }
            Message::ToggleSpeedDialBit(bit) => {
                let cur = self.engine_state.prefs.speed_dial_mask;
                let next = cur ^ bit;
                if next == 0 {
                    return Task::none();
                }
                self.update(Message::SetPrefInt("speed_dial_mask", next))
            }
            Message::SetMixPage(sh_idx, page) => {
                self.mix_pages.insert(sh_idx, page);
                Task::none()
            }
            Message::HomeLoaded(r) => {
                self.home_loading = false;
                if let Ok(data) = r {
                    let mut thumbs: Vec<String> = data.speed_dial.iter().map(|s| s.th.clone()).collect();
                    for sh in &data.shelves {
                        for it in sh.items.iter().take(10) {
                            thumbs.push(it.display_thumb().to_string());
                        }
                    }
                    self.home = Some(data);
                    return self.prefetch_thumbs(thumbs);
                }
                Task::none()
            }

            Message::SearchInput(q) => {
                self.search_query = q.clone();
                if q.trim().is_empty() {
                    self.search_suggestions.clear();
                    self.search_results = None;
                    return Task::none();
                }
                if let Some(c) = self.client.clone() {
                    return Task::perform(async move { c.get_suggest(&q).await }, Message::SuggestLoaded);
                }
                Task::none()
            }
            Message::PickSuggestion(s) => {
                self.search_query = s;
                self.update(Message::SubmitSearch)
            }
            Message::SubmitSearch => {
                let q = self.search_query.trim().to_string();
                if q.is_empty() { return Task::none(); }
                self.search_suggestions.clear();
                self.recent_searches.retain(|x| x != &q);
                self.recent_searches.insert(0, q.clone());
                self.recent_searches.truncate(10);
                if let Some(c) = self.client.clone() {
                    return Task::perform(async move { c.get_search(&q).await }, Message::SearchLoaded);
                }
                Task::none()
            }
            Message::SetSearchFilter(id) => {
                self.search_filter = id;
                Task::none()
            }
            Message::RemoveRecentSearch(q) => {
                self.recent_searches.retain(|x| x != &q);
                Task::none()
            }
            Message::ClearRecentSearches => {
                self.recent_searches.clear();
                Task::none()
            }
            Message::SuggestLoaded(r) => {
                if let Ok(list) = r { self.search_suggestions = list; }
                Task::none()
            }
            Message::SearchLoaded(r) => {
                if let Ok(d) = r {
                    let mut thumbs = Vec::new();
                    for sh in &d.shelves {
                        for it in sh.items.iter().take(10) { thumbs.push(it.display_thumb().to_string()); }
                    }
                    self.search_results = Some(d);
                    return self.prefetch_thumbs(thumbs);
                }
                Task::none()
            }
            Message::BrowseLoaded(r) => {
                if let Ok(d) = r {
                    let mut thumbs = vec![d.thumb.clone()];
                    for s in d.songs.iter().take(18) { thumbs.push(s.th.clone()); }
                    self.browse_data = Some(d);
                    return self.prefetch_thumbs(thumbs);
                }
                Task::none()
            }
            Message::RelatedLoaded(r) => {
                if let Ok(shelves) = r { self.related_shelves = shelves; }
                Task::none()
            }
            Message::RefreshLibrary => {
                if let Some(c) = self.client.clone() {
                    return Task::perform(async move { c.get_library().await }, Message::LibraryLoaded);
                }
                Task::none()
            }
            Message::LibraryLoaded(r) => {
                if let Ok(d) = r {
                    let mut thumbs = Vec::new();
                    for it in d.ytm_playlists.iter().take(12) { thumbs.push(it.display_thumb().to_string()); }
                    for s in d.ytm_liked.iter().take(12) { thumbs.push(s.th.clone()); }
                    self.library = Some(d);
                    return self.prefetch_thumbs(thumbs);
                }
                Task::none()
            }
            Message::NewSetlistNameInput(s) => { self.new_setlist_name = s; Task::none() }
            Message::CreateSetlist => {
                let name = self.new_setlist_name.trim().to_string();
                if name.is_empty() { return Task::none(); }
                self.new_setlist_name.clear();
                self.show_snack(format!("セットリスト「{name}」を作成しました"));
                self.send_action(json!({ "cmd": "setlist_create", "title": name }))
            }
            Message::DeleteSetlist(id) => {
                self.show_snack("セットリストを削除しました");
                self.send_action(json!({ "cmd": "setlist_delete", "id": id }))
            }

            Message::ArtLoaded { url, handle, blur, solid, frost } => {
                self.art_inflight.remove(&url);
                self.art_cache.insert(url.clone(), handle.clone());
                if url == self.current_art_url {
                    self.current_art_handle = Some(handle);
                    if blur.is_some() { self.blur_backdrop = blur; }
                    if solid.is_some() { self.solid_bleed = solid; }
                    if frost.is_some() { self.nothing_frost = frost; }
                }
                Task::none()
            }

            Message::PlaySong(song) => self.send_action(json!({ "cmd": "play_radio", "song": song, "title": song.t })),
            Message::PlayQueue(songs, idx, title) => self.send_action(json!({ "cmd": "play_queue", "songs": songs, "index": idx, "title": title })),
            Message::PlayNext(song) => {
                self.show_snack("次に再生に追加しました");
                self.send_action(json!({ "cmd": "queue_next", "song": song }))
            }
            Message::PlaySpeedDialRandom => {
                let Some(home) = &self.home else { return Task::none(); };
                if home.speed_dial.is_empty() { return Task::none(); }
                let idx = (self.anim_time * 997.0) as usize % home.speed_dial.len();
                self.send_action(json!({ "cmd": "play_queue", "songs": home.speed_dial, "index": idx, "title": "スピードダイヤル" }))
            }
            Message::TogglePlay => self.send_action(json!({ "cmd": "toggle" })),
            Message::NextTrack => self.send_action(json!({ "cmd": "next" })),
            Message::PrevTrack => self.send_action(json!({ "cmd": "prev" })),
            Message::ToggleShuffle => self.send_action(json!({ "cmd": "shuffle" })),
            Message::CycleRepeat => self.send_action(json!({ "cmd": "repeat" })),
            Message::QueueJump(idx) => self.send_action(json!({ "cmd": "queue_jump", "index": idx })),
            Message::AddToQueue(song) => {
                self.show_snack("キューの末尾に追加しました");
                self.send_action(json!({ "cmd": "queue_add", "song": song }))
            }
            Message::ToggleLike(song, liked) => {
                self.show_snack(if liked { "高く評価しました" } else { "高評価を取り消しました" });
                self.send_action(json!({ "cmd": "like", "song": song, "liked": liked }))
            }
            Message::SeekMs(ms) => {
                self.live_pos_ms = ms;
                self.send_action(json!({ "cmd": "seek", "ms": ms }))
            }
            Message::SeekScrub(frac, commit) => {
                let target = (self.engine_state.dur.max(0) as f32 * frac.clamp(0.0, 1.0)) as i64;
                if commit {
                    self.scrub_pos_ms = None;
                    self.live_pos_ms = target;
                    self.pause_dim_spring.set_target(if self.engine_state.playing { 0.0 } else { 1.0 });
                    return self.send_action(json!({ "cmd": "seek", "ms": target }));
                } else {
                    self.scrub_pos_ms = Some(target);
                    self.pause_dim_spring.set_target(1.0);
                }
                Task::none()
            }
            Message::SetVolume(v) => {
                let vc = v.clamp(0.0, 1.0);
                self.muted = vc < 0.004;
                if vc >= 0.05 { self.saved_vol = vc; }
                self.engine_state.volume = vc;
                self.vol_odo_spring.set_target(vc * 100.0);
                self.vol_chip_timer = 1.25;
                self.send_action(json!({ "cmd": "volume", "value": vc }))
            }
            Message::VolumeWheel(dy) => {
                let cur = if self.muted { 0.0 } else { self.engine_state.volume };
                self.update(Message::SetVolume((cur + dy * 0.05).clamp(0.0, 1.0)))
            }
            Message::VolumeHover(h) => { self.vol_hover = h; Task::none() }
            Message::ToggleMute => {
                if self.muted {
                    let restore = self.saved_vol.max(0.15);
                    self.muted = false;
                    self.update(Message::SetVolume(restore))
                } else {
                    self.saved_vol = self.engine_state.volume.max(0.15);
                    self.muted = true;
                    self.vol_odo_spring.set_target(0.0);
                    self.vol_chip_timer = 1.25;
                    self.send_action(json!({ "cmd": "volume", "value": 0.0 }))
                }
            }
            Message::SetOutput(name) => self.send_action(json!({ "cmd": "set_output", "name": name.unwrap_or_default() })),
            Message::ReloadLyrics => {
                self.show_snack("歌詞を再取得しています…");
                self.send_action(json!({ "cmd": "reload_lyrics" }))
            }
            Message::PickLrcFile => Task::perform(
                async {
                    rfd::AsyncFileDialog::new()
                        .add_filter("Lyrics", &["lrc", "txt"])
                        .pick_file()
                        .await
                        .map(|f| f.path().to_string_lossy().to_string())
                },
                Message::LrcPicked,
            ),
            Message::LrcPicked(Some(path)) => {
                self.show_snack("ローカル歌詞を適用しました");
                self.send_action(json!({ "cmd": "import_lrc", "path": path }))
            }
            Message::LrcPicked(None) => Task::none(),

            Message::ExpandPlayer => {
                if self.engine_state.current.is_some() {
                    self.player_expanded = true;
                    self.expand_spring.stiffness = 290.0;
                    self.expand_spring.damping_ratio = 0.96;
                    self.expand_spring.set_target(1.0);
                    return self.send_action(json!({ "cmd": "ensure_lyrics" }));
                }
                Task::none()
            }
            Message::CollapsePlayer => {
                self.player_expanded = false;
                self.chip_popup = None;
                self.show_quick_sheet = false;
                self.expand_spring.stiffness = 340.0;
                self.expand_spring.damping_ratio = 0.97;
                self.expand_spring.set_target(0.0);
                Task::none()
            }
            Message::TogglePlayerStage(tab) => {
                self.player_stage_tab = if self.player_stage_tab == tab { 0 } else { tab };
                if self.player_stage_tab == 3 && !self.engine_state.related_id.is_empty() {
                    if let Some(c) = self.client.clone() {
                        let rid = self.engine_state.related_id.clone();
                        self.last_related_id = rid.clone();
                        return Task::perform(async move { c.get_related(&rid).await }, Message::RelatedLoaded);
                    }
                }
                Task::none()
            }
            Message::OpenChipPopup(k) => { self.chip_popup = Some(k); Task::none() }
            Message::CloseChipPopup => { self.chip_popup = None; Task::none() }
            Message::ToggleQuickSheet => { self.show_quick_sheet = !self.show_quick_sheet; Task::none() }
            Message::OpenEqSettings => {
                self.show_quick_sheet = false;
                self.update(Message::SelectSettingsCat(SettingsCat::Equalizer))
            }

            Message::JacketDragStart => {
                self.swipe_dragging = true;
                self.swipe_start_x = None;
                self.pause_dim_spring.set_target(1.0);
                Task::none()
            }
            Message::JacketDragMove(pt) => {
                if self.swipe_dragging {
                    let sx = *self.swipe_start_x.get_or_insert(pt.x);
                    let dx = (pt.x - sx).clamp(-self.win_size.width * 0.45, self.win_size.width * 0.45);
                    self.swipe_last_x = dx;
                    if self.engine_state.prefs.player_art_theme == 1 {
                        self.solid_skip_blur.snap((dx.abs() / 180.0).clamp(0.0, 0.85));
                    } else {
                        self.swipe_tx.snap(dx * 0.86);
                    }
                }
                Task::none()
            }
            Message::JacketDragEnd => {
                if !self.swipe_dragging { return Task::none(); }
                self.swipe_dragging = false;
                self.swipe_start_x = None;
                let dx = self.swipe_last_x;
                self.swipe_last_x = 0.0;
                self.pause_dim_spring.set_target(if self.engine_state.playing { 0.0 } else { 1.0 });
                let skip_dir = view_player::should_commit_swipe(dx, (self.win_size.width * 0.36).max(260.0));
                if self.engine_state.prefs.player_art_theme == 1 {
                    if skip_dir != 0 {
                        self.solid_skip_pending_dir = skip_dir;
                        self.solid_skip_blur.set_target(1.0);
                    } else {
                        self.solid_skip_blur.set_target(0.0);
                    }
                } else if skip_dir != 0 {
                    let span = (self.win_size.width * 0.56).max(440.0);
                    self.swipe_phase1_dir = skip_dir;
                    self.swipe_tx.set_target(view_player::swipe_exit_target(skip_dir, span));
                } else {
                    self.swipe_tx.set_target(0.0);
                }
                Task::none()
            }

            Message::SetPrefInt(k, v) => {
                let mut m = serde_json::Map::new();
                m.insert(k.to_string(), json!(v));
                self.send_action(json!({ "cmd": "set_prefs", "prefs": m }))
            }
            Message::SetPrefBool(k, v) => {
                let mut m = serde_json::Map::new();
                m.insert(k.to_string(), json!(v));
                self.send_action(json!({ "cmd": "set_prefs", "prefs": m }))
            }
            Message::SetPrefIntAndFocus(k, v, focus) => {
                self.preview_focus = focus;
                self.preview_focus_spring.set_target(if focus == PreviewFocus::Full { 0.0 } else { 1.0 });
                self.update(Message::SetPrefInt(k, v))
            }
            Message::SetPrefBoolAndFocus(k, v, focus) => {
                self.preview_focus = focus;
                self.preview_focus_spring.set_target(if focus == PreviewFocus::Full { 0.0 } else { 1.0 });
                self.update(Message::SetPrefBool(k, v))
            }
            Message::TogglePreviewOrientation => {
                self.preview_landscape = !self.preview_landscape;
                self.preview_land_spring.set_target(if self.preview_landscape { 1.0 } else { 0.0 });
                Task::none()
            }
            Message::SetPreviewFocus(f) => {
                self.preview_focus = f;
                self.preview_focus_spring.set_target(if f == PreviewFocus::Full { 0.0 } else { 1.0 });
                Task::none()
            }

            Message::SelectEqPreset(id) => {
                self.send_action(json!({ "cmd": "set_prefs", "prefs": { "eq_enabled": true, "eq_preset": id } }))
            }
            Message::EqBandChanged(idx, db) => {
                if idx < 10 {
                    self.eq_bands[idx] = db;
                    let raw = self.eq_bands.iter().map(|v| format!("{v:.1}")).collect::<Vec<_>>().join(",");
                    if self.engine_state.prefs.eq_preset <= -100 {
                        return self.send_action(json!({ "cmd": "eq_update_custom", "id": self.engine_state.prefs.eq_preset, "bands": raw }));
                    } else {
                        return self.send_action(json!({ "cmd": "set_prefs", "prefs": { "eq_enabled": true, "eq_preset": -1, "eq_custom_bands": raw } }));
                    }
                }
                Task::none()
            }
            Message::EqResetFlat => {
                self.eq_bands = [0.0; 10];
                self.send_action(json!({ "cmd": "set_prefs", "prefs": { "eq_preset": 0, "eq_custom_bands": "0,0,0,0,0,0,0,0,0,0" } }))
            }
            Message::EqColorPick(idx) => { self.eq_color_idx = idx; Task::none() }
            Message::EqCustomNameInput(s) => { self.eq_custom_name = s; Task::none() }
            Message::SaveCustomEq => {
                let name = if self.eq_custom_name.trim().is_empty() { "カスタム EQ".to_string() } else { self.eq_custom_name.trim().to_string() };
                self.eq_custom_name.clear();
                let raw = self.eq_bands.iter().map(|v| format!("{v:.1}")).collect::<Vec<_>>().join(",");
                self.show_snack("カスタムイコライザを保存しました");
                self.send_action(json!({ "cmd": "eq_create_custom", "name": name, "colorIdx": self.eq_color_idx, "bands": raw }))
            }
            Message::DeleteCustomEq(id) => self.send_action(json!({ "cmd": "eq_delete_custom", "id": id })),

            Message::ToggleAccountsDropdown => { self.accounts_dropdown_open = !self.accounts_dropdown_open; Task::none() }
            Message::StartGoogleDeviceLogin => self.send_action(json!({ "cmd": "auth_ytm_start" })),
            Message::SwitchYtmAccount(id) => self.send_action(json!({ "cmd": "auth_ytm_switch", "id": id })),
            Message::RemoveYtmAccount(id) => self.send_action(json!({ "cmd": "auth_ytm_remove", "id": id })),
            Message::YtmCookieInput(s) => { self.ytm_cookie_input = s; Task::none() }
            Message::SubmitYtmCookie => {
                let ck = self.ytm_cookie_input.trim().to_string();
                self.ytm_cookie_input.clear();
                self.show_snack("YouTube Music Cookie でログインしています…");
                self.send_action(json!({ "cmd": "auth_ytm_cookie", "cookie": ck }))
            }
            Message::ScTokenInput(s) => { self.sc_token_input = s; Task::none() }
            Message::SubmitScToken => {
                let tok = self.sc_token_input.trim().to_string();
                self.sc_token_input.clear();
                self.send_action(json!({ "cmd": "auth_sc_token", "token": tok }))
            }
            Message::LogoutSoundCloud => self.send_action(json!({ "cmd": "auth_sc_logout" })),

            Message::PickLocalFolder => Task::perform(
                async { rfd::AsyncFileDialog::new().pick_folder().await.map(|f| f.path().to_string_lossy().to_string()) },
                Message::LocalFolderPicked,
            ),
            Message::LocalFolderPicked(Some(p)) => {
                self.show_snack("フォルダを追加しました");
                self.send_action(json!({ "cmd": "local_add_dir", "path": p }))
            }
            Message::LocalFolderPicked(None) => Task::none(),
            Message::PickLocalFile => Task::perform(
                async {
                    rfd::AsyncFileDialog::new()
                        .add_filter("Audio", &["mp3", "flac", "wav", "m4a", "ogg", "opus", "aac"])
                        .pick_file()
                        .await
                        .map(|f| f.path().to_string_lossy().to_string())
                },
                Message::LocalFilePicked,
            ),
            Message::LocalFilePicked(Some(p)) => self.send_action(json!({ "cmd": "local_open_file", "path": p })),
            Message::LocalFilePicked(None) => Task::none(),

            Message::ClearCache => {
                self.art_cache.clear();
                self.show_snack("キャッシュを消去しました");
                self.send_action(json!({ "cmd": "clear_cache" }))
            }
            Message::CheckUpdate => {
                self.show_snack("アップデートを確認しています…");
                self.send_action(json!({ "cmd": "check_update" }))
            }
            Message::DismissUpdateDialog => { self.show_update_dialog = false; Task::none() }
            Message::OpenExternalUrl(url) => self.send_action(json!({ "cmd": "open_url", "url": url })),
            Message::SetupStep(s) => { self.setup_step = s.min(4); Task::none() }
            Message::FinishSetup => {
                self.launch_overlay = None;
                self.send_action(json!({ "cmd": "set_prefs", "prefs": { "setup_done": true } }))
            }
            Message::OpenSetupWizard => {
                self.launch_overlay = Some(LaunchOverlay::InitialSetup);
                self.setup_step = 0;
                Task::none()
            }

            Message::StartSupernova => { self.supernova.start(); Task::none() }
            Message::ReleaseSupernovaHold => { self.supernova.release_hold(); Task::none() }
            Message::SupernovaPointer(x, y) => { self.supernova.pointer_x = x; self.supernova.pointer_y = y; Task::none() }
            Message::CloseSupernova => { self.supernova.active = false; Task::none() }

            Message::ActionDone(r) => {
                if let Ok(v) = r {
                    if v.get("ok").and_then(|x| x.as_bool()) == Some(false) {
                        if let Some(err) = v.get("error").and_then(|x| x.as_str()) {
                            self.show_snack(err);
                        }
                    }
                    if let Some(st_v) = v.get("state") {
                        if let Ok(st) = serde_json::from_value::<EngineState>(st_v.clone()) {
                            return self.apply_engine_state(st);
                        }
                    }
                }
                Task::none()
            }
        }
    }

    fn subscription(&self) -> Subscription<Message> {
        let mut subs = vec![
            engine_subscription().map(Message::Engine),
            event::listen_with(|ev, _status, id| match ev {
                event::Event::Window(window::Event::Opened { .. }) => Some(Message::WindowOpened(id)),
                event::Event::Window(window::Event::Resized(sz)) => Some(Message::WindowResized(sz)),
                event::Event::Keyboard(keyboard::Event::KeyPressed { key, modifiers, .. }) => Some(Message::KeyPressed(key, modifiers)),
                event::Event::Mouse(mouse::Event::ButtonReleased(mouse::Button::Left)) => Some(Message::GlobalMouseReleased),
                _ => None,
            }),
        ];
        if self.needs_frame_tick() {
            subs.push(window::frames().map(Message::Frame));
        }
        Subscription::batch(subs)
    }

    fn view(&self) -> Element<'_, Message> {
        let cs = self.active_core_scheme();
        let tw = self.active_app_weights();

        let main_stage: Element<'_, Message> = if !self.browse_stack.is_empty() {
            view_screens::view_browse(self)
        } else {
            match self.active_tab {
                DesktopTab::Home => view_screens::view_home(self),
                DesktopTab::Search => view_screens::view_search(self),
                DesktopTab::Library => view_screens::view_library(self),
                DesktopTab::Settings => view_settings::view_settings(self),
            }
        };

        let show_ev_border = !self.maximized && tw.everything > 0.4;
        let mut root_bg: Vec<Element<'_, Message>> = vec![
            container(iced::widget::Space::new().width(Length::Fill).height(Length::Fill))
                .width(Length::Fill)
                .height(Length::Fill)
                .style(move |_| container::Style {
                    background: Some(Background::Color(cs.surface)),
                    border: Border {
                        color: if show_ev_border { with_alpha(cs.outline_variant, 0.65) } else { Color::TRANSPARENT },
                        width: if show_ev_border { 1.0 } else { 0.0 },
                        radius: 0.0.into(),
                    },
                    ..container::Style::default()
                })
                .into(),
        ];
        // Everything theme crisp 20px dot-matrix root canvas
        if tw.everything > 0.02 {
            root_bg.push(dot_matrix_bg_widget(cs.on_surface, 0.11 * tw.everything));
        }
        root_bg.push(main_stage);

        let mut layers: Vec<Element<'_, Message>> = vec![
            stack(root_bg).width(Length::Fill).height(Length::Fill).into(),
        ];

        // Full Now Playing Screen (seamless overlay extending all the way behind the 42px transparent titlebar!)
        if let Some(pl) = view_player::view_full_player(self) {
            layers.push(pl);
        }

        // Always-visible 58px Bottom Floating Dock (hidden only during Setup Wizard or SUPERNOVA)
        if self.launch_overlay.is_none() && !self.supernova.active {
            layers.push(view_chrome::view_bottom_dock(self));
        }

        // Initial Setup / Update Complete Overlay
        if let Some(kind) = self.launch_overlay {
            layers.push(view_chrome::view_setup_overlay(self, kind));
        }

        // Update Available Modal Dialog
        if let Some(upd) = view_chrome::view_update_dialog(self) {
            layers.push(upd);
        }

        // Seamless Transparent Overlaid Top Titlebar
        if !self.supernova.active {
            layers.push(
                container(view_chrome::view_titlebar(self))
                    .width(Length::Fill)
                    .height(Length::Fill)
                    .align_y(iced::Alignment::Start)
                    .into(),
            );
        }

        // Pure vertical-slide Notification Chip
        if let Some(snack) = view_chrome::view_snack(self) {
            layers.push(snack);
        }

        // 120–240 Hz SUPERNOVA Easter Egg Canvas
        if self.supernova.active {
            layers.push(supernova_widget(SupernovaCanvas {
                sn: &self.supernova,
                primary: cs.primary,
                on_move: Box::new(Message::SupernovaPointer),
                on_release: Message::ReleaseSupernovaHold,
                on_close: Message::CloseSupernova,
            }));
        }

        stack(layers).width(Length::Fill).height(Length::Fill).into()
    }

    fn title(&self) -> String {
        if let Some(s) = self.engine_state.current.as_ref() {
            if self.engine_state.playing {
                return format!("{} — {} | Soniva", s.t, s.display_artist());
            }
        }
        "Soniva".into()
    }

    fn theme(&self) -> Theme {
        let cs = self.active_core_scheme();
        Theme::custom(
            "Soniva",
            iced::theme::Palette {
                background: cs.surface,
                text: cs.on_surface,
                primary: cs.primary,
                success: Color::from_rgb8(87, 242, 135),
                warning: Color::from_rgb8(255, 193, 69),
                danger: cs.error,
            },
        )
    }
}

fn load_window_icon() -> Option<window::Icon> {
    const ICO_BYTES: &[u8] = include_bytes!("../../icons/soniva.ico");
    let img = image::load_from_memory(ICO_BYTES).ok()?.to_rgba8();
    let (w, h) = img.dimensions();
    window::icon::from_rgba(img.into_raw(), w, h).ok()
}

fn main() -> iced::Result {
    #[allow(unused_mut)]
    let mut win_settings = window::Settings {
        size: Size::new(1360.0, 840.0),
        min_size: Some(Size::new(460.0, 560.0)),
        decorations: false,
        transparent: false, // Opaque surface -> zero NVIDIA + Hyprland Wayland transparent ghosting!
        resizable: true,
        // On Windows, create hidden so tiling WMs never see the unowned WS_THICKFRAME window before
        // `win_wm::init_and_show_window` attaches hidden owner + WndProc lock + centers + SW_SHOW!
        visible: !cfg!(target_os = "windows"),
        icon: load_window_icon(),
        ..window::Settings::default()
    };

    #[cfg(target_os = "linux")]
    {
        // Arch Linux + Hyprland native Wayland app_id so Hyprland windowrules & rounding bind cleanly!
        win_settings.platform_specific.application_id = "app.soniva.desktop".to_string();
    }

    iced::application(App::boot, App::update, App::view)
        .title(App::title)
        .theme(App::theme)
        .scale_factor(App::scale_factor)
        .subscription(App::subscription)
        .window(win_settings)
        .default_font(FONT_SANS)
        .font(FONT_GEIST_REGULAR)
        .font(FONT_GEIST_SEMIBOLD)
        .font(FONT_GEIST_MONO)
        .font(FONT_GENZEN)
        .run()
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::engine::{decode_chunked, parse_http_response};
    use crate::render_fx::{
        compute_waveform_split, nothing_atmosphere, sample_odometer_columns, solid_bleed,
    };
    use image::{Rgba, RgbaImage};

    #[test]
    fn win_wm_style_mask_clears_caption_and_keeps_appwindow() {
        let raw = win_wm::WS_CAPTION | win_wm::WS_THICKFRAME | win_wm::WS_MAXIMIZEBOX;
        let (st, ex) = win_wm::compute_wm_exempt_styles(raw, win_wm::WS_EX_TOOLWINDOW);
        assert_eq!(st & win_wm::WS_CAPTION, 0);
        assert_eq!(st & win_wm::WS_THICKFRAME, 0);
        assert_ne!(st & win_wm::WS_POPUP, 0);
        assert_ne!(st & win_wm::WS_MINIMIZEBOX, 0);
        assert_eq!(ex & win_wm::WS_EX_TOOLWINDOW, 0);
        assert_ne!(ex & win_wm::WS_EX_APPWINDOW, 0);
    }

    #[test]
    fn spring_converges_critically_without_overshoot() {
        let mut s = Spring::theme_morph(0.0);
        s.set_target(1.0);
        for _ in 0..240 {
            s.step(1.0 / 120.0);
            assert!(s.value <= 1.02, "excessive overshoot: {}", s.value);
        }
        assert!((s.value - 1.0).abs() < 0.01);
    }

    #[test]
    fn separated_waveform_keeps_positive_center_gap() {
        let split = compute_waveform_split(0.0, 48.0, 0, 0.8, 1.0, 1.0, 0.0, 0.0, 0.0);
        assert!(split.upper_bottom < split.cy);
        assert!(split.lower_top > split.cy);
        assert!(split.lower_top - split.upper_bottom >= 3.5);
    }

    #[test]
    fn two_phase_jacket_swipe_flings_out_then_enters_opposite() {
        assert_eq!(view_player::should_commit_swipe(-90.0, 300.0), 1);
        assert_eq!(view_player::should_commit_swipe(90.0, 300.0), -1);
        assert_eq!(view_player::should_commit_swipe(20.0, 300.0), 0);
        let exit = view_player::swipe_exit_target(1, 500.0);
        let enter = view_player::swipe_incoming_start(1, 500.0, false);
        assert!(exit < 0.0 && enter > 0.0);
    }

    #[test]
    fn solid_bleed_and_nothing_atmosphere_produce_valid_outputs() {
        let mut img = RgbaImage::new(64, 64);
        for (x, y, p) in img.enumerate_pixels_mut() {
            *p = Rgba([(x * 4) as u8, (y * 4) as u8, 180, 255]);
        }
        let _ = solid_bleed::compose(&img, 120, 80, 0.25, 0.49, true);
        let _ = nothing_atmosphere::frosted_pair(&img);
        let sm = solid_bleed::expand_morph(0.95);
        assert!(sm.bleed_alpha >= 0.99);
        assert!(sm.bleed_blur_mix < 0.5);
    }

    #[test]
    fn odometer_and_http_chunked_parser_work() {
        let cols = sample_odometer_columns(99.5);
        assert_eq!(cols.len(), 3);
        assert_eq!(cols[2].lower, '9');
        assert_eq!(cols[2].upper, '0');
        let raw = b"HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n5\r\nhello\r\n6\r\n world\r\n0\r\n\r\n";
        let (st, body) = parse_http_response(raw).unwrap();
        assert_eq!(st, 200);
        assert_eq!(body, b"hello world");
        assert_eq!(decode_chunked(b"4\r\ntest\r\n0\r\n\r\n").unwrap(), b"test");
    }

    #[test]
    fn supernova_shake_grows_monotonically_and_finishes() {
        let mut sn = SupernovaState::default();
        sn.start();
        let mut prev = 0.0f32;
        for _ in 0..140 {
            sn.step(0.016);
            if !sn.black_hole {
                let amp = sn.shake_amp();
                assert!(amp >= prev - 0.001);
                prev = amp;
            }
        }
        assert!(sn.black_hole);
        let mut finished = false;
        for _ in 0..600 {
            if sn.step(0.016) {
                finished = true;
                break;
            }
        }
        assert!(sn.exploded && finished);
    }
}
