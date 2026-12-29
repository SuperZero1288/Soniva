#![cfg_attr(target_os = "windows", windows_subsystem = "windows")]

mod engine;
mod model;
mod render_fx;
mod theme;
mod view_chrome;
mod view_player;
mod view_screens;
mod win_wm;

use crate::engine::{EngineClient, EngineEvent, engine_subscription};
use crate::model::{
    BrowseData, EngineState, HomeData, LibraryData, SearchData, Shelf, Song,
};
use crate::render_fx::{
    SupernovaCanvas, SupernovaState, make_blurred_backdrop_handle, nothing_atmosphere, solid_bleed,
    supernova_widget,
};
use crate::theme::{
    AppThemeWeights, FONT_GENZEN, FONT_GEIST_MONO, FONT_GEIST_REGULAR, FONT_GEIST_SEMIBOLD,
    FONT_SANS, PlayerThemeWeights, Spring, UiScheme,
};
use iced::keyboard::{self, Key};
use iced::widget::image::Handle as ImgHandle;
use iced::widget::{Space, container, stack};
use iced::{Background, Color, Element, Length, Point, Size, Subscription, Task, Theme, event, window};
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
    Ytm,
    SoundCloud,
    Setlists,
    History,
    Local,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum SettingsCat {
    Appearance,
    Accounts,
    Playback,
    Equalizer,
    Library,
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
    None,
    InitialSetup,
    UpdateComplete,
}

#[derive(Debug, Clone)]
pub struct BrowseRoute {
    pub id: String,
    pub params: String,
    pub title: String,
    pub thumb: String,
}

#[derive(Debug, Clone)]
pub enum Message {
    Noop,
    Engine(EngineEvent),
    Frame(Instant),
    WindowIdReady(Option<window::Id>, Option<u64>),
    WindowResized(Size),
    WindowDrag,
    WindowMinimize,
    WindowToggleMaximize,
    WindowClose,
    KeyPressed(Key, keyboard::Modifiers),

    // Navigation
    SelectTab(DesktopTab),
    SelectLibraryTab(LibraryTab),
    OpenSettingsCategory(SettingsCat),
    OpenBrowse { id: String, params: String, title: String, thumb: String },
    PopBrowse,

    // Data loads
    RefreshHome,
    SelectMood(Option<String>),
    HomeLoaded(Result<HomeData, String>),
    SearchInput(String),
    SearchSubmit,
    SearchPickSuggestion(String),
    SuggestLoaded(Result<Vec<String>, String>),
    SearchLoaded(Result<SearchData, String>),
    BrowseLoaded(Result<BrowseData, String>),
    RelatedLoaded(Result<Vec<Shelf>, String>),
    RefreshLibrary,
    LibraryLoaded(Result<LibraryData, String>),

    // Artwork & GPU effect textures
    ArtLoaded {
        url: String,
        handle: ImgHandle,
        blur: Option<ImgHandle>,
        solid: Option<(ImgHandle, ImgHandle)>,
        frost: Option<(ImgHandle, ImgHandle)>,
    },

    // Playback & Queue
    PlayQueue(Vec<Song>, usize, String),
    PlayRadio(Song, String),
    PlaySetlist(String),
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

    // Settings, Prefs, EQ, Auth, Local, Updater, Setup, Supernova
    SetPrefInt(&'static str, i32),
    SetPrefBool(&'static str, bool),
    TogglePreviewOrientation,
    SelectEqPreset(i32),
    SetEqBand(usize, f32),
    ResetEqFlat,
    CustomEqNameInput(String),
    CreateCustomEq,
    DeleteCustomEq(i32),
    ToggleAccountsDropdown,
    AuthYtmStart,
    AuthYtmCancel,
    AuthYtmSwitch(String),
    AuthYtmLogout,
    ScTokenInput(String),
    AuthScSubmit,
    AuthScLogout,
    PickLocalFolder,
    LocalFolderPicked(Option<String>),
    RemoveLocalFolder(String),
    PickLocalFile,
    LocalFilePicked(Option<String>),
    ClearCache,
    DiscordReconnect,
    CheckUpdate,
    OpenUrl(String),
    CompleteSetup,
    ReopenSetupWizard,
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

    // 2-Phase Jacket Swipe + Solid Blur-Dissolve
    pub swipe_dragging: bool,
    pub swipe_start_x: Option<f32>,
    pub swipe_last_x: f32,
    pub swipe_tx: Spring,
    pub swipe_phase1_dir: i32, // !=0 while Phase 1 flying completely off-screen
    pub solid_skip_blur: Spring,
    pub solid_skip_pending_dir: i32,

    // Real-time Playback & Live Odometer & 144 Hz Spectrum Trails
    pub live_pos_ms: i64,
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
    pub settings_cat: SettingsCat,
    pub browse_stack: Vec<BrowseRoute>,
    pub browse_data: Option<BrowseData>,
    pub home_data: HomeData,
    pub home_loading: bool,
    pub active_mood: Option<String>,
    pub search_query: String,
    pub search_suggestions: Vec<String>,
    pub search_data: SearchData,
    pub search_loading: bool,
    pub library_data: LibraryData,
    pub related_shelves: Vec<Shelf>,
    pub last_related_id: String,

    // Player UI overlays
    pub player_expanded: bool,
    pub player_stage_tab: i32,
    pub chip_popup: Option<ChipPopup>,
    pub show_quick_sheet: bool,

    // Settings UI state
    pub eq_bands: [f32; 10],
    pub custom_eq_name: String,
    pub accounts_expanded: bool,
    pub sc_token_input: String,
    pub launch_overlay: LaunchOverlay,
    pub snack_visible: bool,
    pub snack_msg: String,
    pub snack_error: bool,
    pub snack_timer: f32,

    // GPU Artwork & Effects Cache
    pub art_cache: HashMap<String, ImgHandle>,
    pub art_inflight: HashSet<String>,
    pub current_art_url: String,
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
            win_size: Size::new(1360.0, 840.0),
            maximized: false,
            client: None,
            connected: false,
            engine_status: "Soniva エンジン接続中…".into(),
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
            swipe_dragging: false,
            swipe_start_x: None,
            swipe_last_x: 0.0,
            swipe_tx: Spring::spatial_fast(0.0),
            swipe_phase1_dir: 0,
            solid_skip_blur: Spring::spatial_default(0.0),
            solid_skip_pending_dir: 0,
            live_pos_ms: 0,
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
            library_tab: LibraryTab::Ytm,
            settings_cat: SettingsCat::Appearance,
            browse_stack: Vec::new(),
            browse_data: None,
            home_data: HomeData::default(),
            home_loading: true,
            active_mood: None,
            search_query: String::new(),
            search_suggestions: Vec::new(),
            search_data: SearchData::default(),
            search_loading: false,
            library_data: LibraryData::default(),
            related_shelves: Vec::new(),
            last_related_id: String::new(),
            player_expanded: false,
            player_stage_tab: 0,
            chip_popup: None,
            show_quick_sheet: false,
            eq_bands: [0.0; 10],
            custom_eq_name: String::new(),
            accounts_expanded: false,
            sc_token_input: String::new(),
            launch_overlay: LaunchOverlay::None,
            snack_visible: false,
            snack_msg: String::new(),
            snack_error: false,
            snack_timer: 0.0,
            art_cache: HashMap::new(),
            art_inflight: HashSet::new(),
            current_art_url: String::new(),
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

    fn show_snack(&mut self, msg: impl Into<String>, is_err: bool) {
        self.snack_msg = msg.into();
        self.snack_error = is_err;
        self.snack_visible = true;
        self.snack_timer = 2.6;
    }

    fn needs_frame_tick(&self) -> bool {
        self.core_morph.is_active()
            || self.player_morph.is_active()
            || self.expand_spring.is_active()
            || self.pause_dim_spring.is_active()
            || self.preview_land_spring.is_active()
            || self.swipe_tx.is_active()
            || self.solid_skip_blur.is_active()
            || self.bpm_odo_spring.is_active()
            || self.vol_chip_alpha.is_active()
            || self.vol_odo_spring.is_active()
            || self.vol_chip_timer > 0.0
            || self.snack_timer > 0.0
            || self.supernova.active
            || (self.engine_state.playing && (self.expand_spring.value > 0.05 || self.active_tab == DesktopTab::Settings))
            || (self.active_tab == DesktopTab::Settings && self.settings_cat == SettingsCat::Appearance && self.engine_state.prefs.spectrum_enabled)
    }

    fn apply_engine_state(&mut self, next: EngineState) -> Task<Message> {
        let prev_wm = self.engine_state.prefs.desktop_wm_managed;
        let first_sync = self.engine_state.version.is_empty();

        // Smooth Mobile Scheme.lerp + AppThemeWeights.lerp morph!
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
            self.player_morph.snap(0.0);
            self.player_morph.set_target(1.0);
        }

        // Initial Setup / Update Complete gate on first sync
        if first_sync {
            if !next.prefs.setup_done {
                self.launch_overlay = LaunchOverlay::InitialSetup;
            } else if !next.prefs.last_app_version.is_empty() && next.prefs.last_app_version != next.version {
                self.launch_overlay = LaunchOverlay::UpdateComplete;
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

        // If local media disabled while on Local tab, step back cleanly
        if !next.prefs.local_media_enabled && self.library_tab == LibraryTab::Local {
            self.library_tab = LibraryTab::Ytm;
        }

        if let Some(b) = next.bpm.as_ref() {
            if b.value > 1.0 {
                self.live_bpm_val = Some(b.value);
                self.live_bpm_est = b.is_est;
                self.bpm_odo_spring.set_target(b.value);
            }
        }

        self.live_pos_ms = next.pos;
        if !self.muted {
            self.vol_odo_spring.set_target((next.volume * 100.0).clamp(0.0, 100.0));
        }

        let want_shrink = !next.playing || self.scrub_pos_ms.is_some() || self.swipe_dragging;
        self.pause_dim_spring.set_target(if want_shrink { 1.0 } else { 0.0 });

        let cur_thumb = next.current.as_ref().map(|s| s.th.clone()).unwrap_or_default();
        let next_wm = next.prefs.desktop_wm_managed;
        self.engine_state = next;

        if first_sync || prev_wm != next_wm {
            if let Some(raw) = self.raw_win_handle {
                win_wm::apply_window_wm_mode(raw, next_wm, self.maximized);
            }
        }

        let mut tasks = Vec::new();
        if !cur_thumb.is_empty() && cur_thumb != self.current_art_url {
            self.current_art_url = cur_thumb.clone();
            tasks.push(self.fetch_art_task(cur_thumb, 720, true));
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
        for u in urls.into_iter().take(40) {
            if !u.is_empty() && !self.art_cache.contains_key(&u) && !self.art_inflight.contains(&u) {
                tasks.push(self.fetch_art_task(u, 220, false));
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

            Message::WindowIdReady(id, raw) => {
                self.win_id = id;
                self.raw_win_handle = raw;
                if let Some(r) = raw {
                    win_wm::apply_window_wm_mode(r, self.engine_state.prefs.desktop_wm_managed, self.maximized);
                }
                Task::none()
            }

            Message::WindowResized(sz) => {
                self.win_size = sz;
                // Re-composite SolidBleed cleanly if orientation flipped!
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
                if let Some(id) = self.win_id { window::minimize(id, true) } else { Task::none() }
            }
            Message::WindowToggleMaximize => {
                self.maximized = !self.maximized;
                if let Some(raw) = self.raw_win_handle {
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

            Message::KeyPressed(key, mods) => {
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
                EngineEvent::Error(e) => { self.engine_status = e.clone(); self.show_snack(e, true); Task::none() }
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
                    // Smooth 3-frame spectrum motion trails at monitor Hz!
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
                self.bpm_odo_spring.step(dt);
                self.vol_odo_spring.step(dt);

                if self.vol_chip_timer > 0.0 {
                    self.vol_chip_timer = (self.vol_chip_timer - dt).max(0.0);
                }
                self.vol_chip_alpha.set_target(if self.vol_hover || self.vol_chip_timer > 0.0 { 1.0 } else { 0.0 });
                self.vol_chip_alpha.step(dt);

                if self.snack_timer > 0.0 {
                    self.snack_timer = (self.snack_timer - dt).max(0.0);
                    if self.snack_timer <= 0.0 { self.snack_visible = false; }
                }

                // 2-Phase Jacket Swipe state machine!
                let mut post_task = Task::none();
                if self.swipe_tx.step(dt) == false && self.swipe_phase1_dir != 0 {
                    // Phase 1 finished completely off-screen -> trigger track skip & snap to opposite side for Phase 2!
                    let dir = self.swipe_phase1_dir;
                    self.swipe_phase1_dir = 0;
                    let is_mat = self.engine_state.prefs.player_art_theme == 0;
                    let span = (self.win_size.width * 0.56).max(440.0);
                    let in_start = view_player::swipe_incoming_start(dir, span, is_mat);
                    self.swipe_tx.snap(in_start);
                    self.swipe_tx.set_target(0.0);
                    post_task = self.send_action(json!({ "cmd": if dir > 0 { "next" } else { "prev" } }));
                }
                if self.solid_skip_blur.step(dt) == false && self.solid_skip_pending_dir != 0 {
                    let dir = self.solid_skip_pending_dir;
                    self.solid_skip_pending_dir = 0;
                    self.solid_skip_blur.set_target(0.0);
                    post_task = self.send_action(json!({ "cmd": if dir > 0 { "next" } else { "prev" } }));
                }

                if self.supernova.active && self.supernova.step(dt) {
                    self.active_tab = DesktopTab::Home;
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
                self.active_tab = tab;
                if tab == DesktopTab::Library {
                    return self.update(Message::RefreshLibrary);
                }
                Task::none()
            }
            Message::SelectLibraryTab(lt) => { self.library_tab = lt; Task::none() }
            Message::OpenSettingsCategory(cat) => {
                self.player_expanded = false;
                self.expand_spring.set_target(0.0);
                self.browse_stack.clear();
                self.active_tab = DesktopTab::Settings;
                self.settings_cat = cat;
                Task::none()
            }
            Message::OpenBrowse { id, params, title, thumb } => {
                self.player_expanded = false;
                self.expand_spring.set_target(0.0);
                self.browse_data = None;
                self.browse_stack.push(BrowseRoute { id: id.clone(), params: params.clone(), title, thumb });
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
            Message::HomeLoaded(r) => {
                self.home_loading = false;
                if let Ok(data) = r {
                    let mut thumbs: Vec<String> = data.speed_dial.iter().map(|s| s.th.clone()).collect();
                    for sh in &data.shelves {
                        for it in sh.items.iter().take(8) {
                            thumbs.push(it.display_thumb().to_string());
                        }
                    }
                    self.home_data = data;
                    return self.prefetch_thumbs(thumbs);
                }
                Task::none()
            }
            Message::SearchInput(q) => {
                self.search_query = q.clone();
                if q.trim().is_empty() {
                    self.search_suggestions.clear();
                    self.search_data = SearchData::default();
                    return Task::none();
                }
                if let Some(c) = self.client.clone() {
                    return Task::perform(async move { c.get_suggest(&q).await }, Message::SuggestLoaded);
                }
                Task::none()
            }
            Message::SearchPickSuggestion(s) => {
                self.search_query = s;
                self.update(Message::SearchSubmit)
            }
            Message::SearchSubmit => {
                let q = self.search_query.trim().to_string();
                if q.is_empty() { return Task::none(); }
                self.search_loading = true;
                self.search_suggestions.clear();
                if let Some(c) = self.client.clone() {
                    return Task::perform(async move { c.get_search(&q).await }, Message::SearchLoaded);
                }
                Task::none()
            }
            Message::SuggestLoaded(r) => {
                if let Ok(list) = r { self.search_suggestions = list; }
                Task::none()
            }
            Message::SearchLoaded(r) => {
                self.search_loading = false;
                if let Ok(d) = r {
                    let mut thumbs = Vec::new();
                    for sh in &d.shelves {
                        for it in sh.items.iter().take(10) { thumbs.push(it.display_thumb().to_string()); }
                    }
                    self.search_data = d;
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
                    self.library_data = d;
                    return self.prefetch_thumbs(thumbs);
                }
                Task::none()
            }

            Message::ArtLoaded { url, handle, blur, solid, frost } => {
                self.art_inflight.remove(&url);
                self.art_cache.insert(url.clone(), handle);
                if url == self.current_art_url {
                    if blur.is_some() { self.blur_backdrop = blur; }
                    if solid.is_some() { self.solid_bleed = solid; }
                    if frost.is_some() { self.nothing_frost = frost; }
                }
                Task::none()
            }

            Message::PlayQueue(songs, idx, title) => self.send_action(json!({ "cmd": "play_queue", "songs": songs, "index": idx, "title": title })),
            Message::PlayRadio(song, title) => self.send_action(json!({ "cmd": "play_radio", "song": song, "title": title })),
            Message::PlaySetlist(id) => self.send_action(json!({ "cmd": "play_setlist", "id": id })),
            Message::PlaySpeedDialRandom => {
                if self.home_data.speed_dial.is_empty() { return Task::none(); }
                let idx = (self.anim_time * 997.0) as usize % self.home_data.speed_dial.len();
                self.send_action(json!({ "cmd": "play_queue", "songs": self.home_data.speed_dial, "index": idx, "title": "スピードダイヤル" }))
            }
            Message::TogglePlay => self.send_action(json!({ "cmd": "toggle" })),
            Message::NextTrack => self.send_action(json!({ "cmd": "next" })),
            Message::PrevTrack => self.send_action(json!({ "cmd": "prev" })),
            Message::ToggleShuffle => self.send_action(json!({ "cmd": "shuffle" })),
            Message::CycleRepeat => self.send_action(json!({ "cmd": "repeat" })),
            Message::QueueJump(idx) => self.send_action(json!({ "cmd": "queue_jump", "index": idx })),
            Message::AddToQueue(song) => {
                self.show_snack("キューの末尾に追加しました", false);
                self.send_action(json!({ "cmd": "queue_add", "song": song }))
            }
            Message::ToggleLike(song, liked) => {
                self.show_snack(if liked { "高く評価しました" } else { "高評価を取り消しました" }, false);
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
                self.show_snack("歌詞を再取得しています…", false);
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
                self.show_snack("ローカル歌詞を適用しました", false);
                self.send_action(json!({ "cmd": "import_lrc", "path": path }))
            }
            Message::LrcPicked(None) => Task::none(),

            Message::ExpandPlayer => {
                if self.engine_state.current.is_some() {
                    self.player_expanded = true;
                    self.expand_spring.set_target(1.0);
                    return self.send_action(json!({ "cmd": "ensure_lyrics" }));
                }
                Task::none()
            }
            Message::CollapsePlayer => {
                self.player_expanded = false;
                self.chip_popup = None;
                self.show_quick_sheet = false;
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
                self.update(Message::OpenSettingsCategory(SettingsCat::Equalizer))
            }

            // 2-Phase Mobile Jacket Swipe + Solid Blur-Dissolve Skip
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
                    // Phase 1: fling old jacket completely off-screen before switching track!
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
            Message::TogglePreviewOrientation => {
                self.preview_landscape = !self.preview_landscape;
                self.preview_land_spring.set_target(if self.preview_landscape { 1.0 } else { 0.0 });
                Task::none()
            }
            Message::SelectEqPreset(id) => {
                self.send_action(json!({ "cmd": "set_prefs", "prefs": { "eq_enabled": true, "eq_preset": id } }))
            }
            Message::SetEqBand(idx, db) => {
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
            Message::ResetEqFlat => {
                self.eq_bands = [0.0; 10];
                self.send_action(json!({ "cmd": "set_prefs", "prefs": { "eq_preset": 0, "eq_custom_bands": "0,0,0,0,0,0,0,0,0,0" } }))
            }
            Message::CustomEqNameInput(s) => { self.custom_eq_name = s; Task::none() }
            Message::CreateCustomEq => {
                let name = self.custom_eq_name.trim().to_string();
                self.custom_eq_name.clear();
                let raw = self.eq_bands.iter().map(|v| format!("{v:.1}")).collect::<Vec<_>>().join(",");
                self.show_snack("カスタムイコライザを保存しました", false);
                self.send_action(json!({ "cmd": "eq_create_custom", "name": name, "colorIdx": 0, "bands": raw }))
            }
            Message::DeleteCustomEq(id) => self.send_action(json!({ "cmd": "eq_delete_custom", "id": id })),

            Message::ToggleAccountsDropdown => { self.accounts_expanded = !self.accounts_expanded; Task::none() }
            Message::AuthYtmStart => self.send_action(json!({ "cmd": "auth_ytm_start" })),
            Message::AuthYtmCancel => self.send_action(json!({ "cmd": "auth_ytm_cancel" })),
            Message::AuthYtmSwitch(id) => self.send_action(json!({ "cmd": "auth_ytm_switch", "id": id })),
            Message::AuthYtmLogout => self.send_action(json!({ "cmd": "auth_ytm_logout" })),
            Message::ScTokenInput(s) => { self.sc_token_input = s; Task::none() }
            Message::AuthScSubmit => {
                let tok = self.sc_token_input.trim().to_string();
                self.sc_token_input.clear();
                self.send_action(json!({ "cmd": "auth_sc_token", "token": tok }))
            }
            Message::AuthScLogout => self.send_action(json!({ "cmd": "auth_sc_logout" })),

            Message::PickLocalFolder => Task::perform(
                async { rfd::AsyncFileDialog::new().pick_folder().await.map(|f| f.path().to_string_lossy().to_string()) },
                Message::LocalFolderPicked,
            ),
            Message::LocalFolderPicked(Some(p)) => {
                self.show_snack("フォルダを追加しました", false);
                self.send_action(json!({ "cmd": "local_add_dir", "path": p }))
            }
            Message::LocalFolderPicked(None) => Task::none(),
            Message::RemoveLocalFolder(p) => self.send_action(json!({ "cmd": "local_remove_dir", "path": p })),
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
                self.show_snack("キャッシュを消去しました", false);
                self.send_action(json!({ "cmd": "clear_cache" }))
            }
            Message::DiscordReconnect => self.send_action(json!({ "cmd": "discord_reconnect" })),
            Message::CheckUpdate => {
                self.show_snack("アップデートを確認しています…", false);
                self.send_action(json!({ "cmd": "check_update" }))
            }
            Message::OpenUrl(url) => self.send_action(json!({ "cmd": "open_url", "url": url })),
            Message::CompleteSetup => {
                self.launch_overlay = LaunchOverlay::None;
                self.send_action(json!({ "cmd": "set_prefs", "prefs": { "setup_done": true } }))
            }
            Message::ReopenSetupWizard => { self.launch_overlay = LaunchOverlay::InitialSetup; Task::none() }

            Message::StartSupernova => { self.supernova.start(); Task::none() }
            Message::ReleaseSupernovaHold => { self.supernova.release_hold(); Task::none() }
            Message::SupernovaPointer(x, y) => { self.supernova.pointer_x = x; self.supernova.pointer_y = y; Task::none() }
            Message::CloseSupernova => { self.supernova.active = false; Task::none() }

            Message::ActionDone(r) => {
                if let Ok(v) = r {
                    if v.get("ok").and_then(|x| x.as_bool()) == Some(false) {
                        if let Some(err) = v.get("error").and_then(|x| x.as_str()) {
                            self.show_snack(err, true);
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
            event::listen_with(|ev, _status, _id| match ev {
                event::Event::Window(window::Event::Resized(sz)) => Some(Message::WindowResized(sz)),
                event::Event::Keyboard(keyboard::Event::KeyPressed { key, modifiers, .. }) => Some(Message::KeyPressed(key, modifiers)),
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

        let main_stage: Element<'_, Message> = if !self.browse_stack.is_empty() {
            view_screens::view_browse(self)
        } else {
            match self.active_tab {
                DesktopTab::Home => view_screens::view_home(self),
                DesktopTab::Search => view_screens::view_search(self),
                DesktopTab::Library => view_screens::view_library(self),
                DesktopTab::Settings => view_screens::view_settings(self),
            }
        };

        let mut layers: Vec<Element<'_, Message>> = vec![
            container(main_stage)
                .width(Length::Fill)
                .height(Length::Fill)
                .style(move |_| container::Style {
                    background: Some(Background::Color(cs.surface)),
                    ..container::Style::default()
                })
                .into(),
        ];

        // Full Now Playing Screen (seamless overlay extending all the way behind the top titlebar!)
        if let Some(pl) = view_player::view_full_player(self) {
            layers.push(pl);
        }

        // Always-visible Bottom Floating Dock (hidden only during Setup Wizard or SUPERNOVA)
        if self.launch_overlay == LaunchOverlay::None && !self.supernova.active {
            layers.push(
                container(view_chrome::view_bottom_dock(self))
                    .width(Length::Fill)
                    .height(Length::Fill)
                    .align_y(iced::Alignment::End)
                    .into(),
            );
        }

        // Initial Setup / Update Complete Overlay
        if let Some(setup) = view_chrome::view_setup_overlay(self) {
            layers.push(setup);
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

        // Notification Chip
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

        let _ = Space::new();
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
        min_size: Some(Size::new(480.0, 560.0)),
        decorations: false,
        transparent: false, // Opaque surface -> zero NVIDIA + Hyprland Wayland transparent ghosting!
        resizable: true,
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
        let mut max_v = 0.0f32;
        for _ in 0..240 {
            s.step(1.0 / 144.0);
            if s.value > max_v { max_v = s.value; }
        }
        assert!((s.value - 1.0).abs() < 0.005, "Expected settle near 1.0, got {}", s.value);
        assert!(max_v <= 1.015, "Critically damped spring must not bounce: max={max_v}");
    }

    #[test]
    fn separated_waveform_keeps_positive_center_gap() {
        let sp = compute_waveform_split(0.0, 48.0, 0, 0.85, 1.5, 1.0, 0.0, 0.0, 0.0);
        assert!(sp.upper_bottom < sp.cy);
        assert!(sp.lower_top > sp.cy);
        assert!(((sp.lower_top - sp.upper_bottom) - sp.gap * 2.0).abs() < 0.01);
    }

    #[test]
    fn two_phase_jacket_swipe_flings_out_then_enters_opposite() {
        assert_eq!(view_player::should_commit_swipe(-120.0, 400.0), 1);
        assert_eq!(view_player::should_commit_swipe(120.0, 400.0), -1);
        assert_eq!(view_player::should_commit_swipe(20.0, 400.0), 0);
        assert!(view_player::swipe_exit_target(1, 500.0) < 0.0);
        assert!(view_player::swipe_incoming_start(1, 500.0, true) > 300.0);
        assert!(view_player::swipe_exit_target(-1, 500.0) > 0.0);
        assert!(view_player::swipe_incoming_start(-1, 500.0, false) < -400.0);
    }

    #[test]
    fn solid_bleed_and_nothing_atmosphere_produce_valid_outputs() {
        let mut img = RgbaImage::new(64, 64);
        for y in 0..64 {
            for x in 0..64 {
                img.put_pixel(x, y, Rgba([(40 + x * 3) as u8, (60 + y * 2) as u8, 210, 255]));
            }
        }
        let (_b, _s) = solid_bleed::compose(&img, 180, 120, 0.25, 0.50, true);
        let dark = nothing_atmosphere::grade_blurred_rgba(img.as_raw(), true);
        let light = nothing_atmosphere::grade_blurred_rgba(img.as_raw(), false);
        let max_dark = dark.chunks_exact(4).map(|c| c[0].max(c[1]).max(c[2])).max().unwrap();
        let min_light = light.chunks_exact(4).map(|c| c[0].min(c[1]).min(c[2])).min().unwrap();
        assert!(max_dark <= 122, "Dark frost max channel <= 122, got {max_dark}");
        assert!(min_light >= 168, "Light frost min channel >= 168, got {min_light}");
        let grain = nothing_atmosphere::generate_grain_rgba(64);
        let max_a = grain.chunks_exact(4).map(|c| c[3]).max().unwrap();
        assert!((1..=14).contains(&max_a), "Grain alpha must be subtle 1..=14, got {max_a}");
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
        // Step through Black Hole compression, Supernova explosion, and Act 3 reassembly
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
