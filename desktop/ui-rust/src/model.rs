use serde::{Deserialize, Serialize};

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
pub struct RefItem {
    #[serde(default)]
    pub n: String,
    #[serde(default)]
    pub i: String,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
pub struct Song {
    #[serde(default)]
    pub v: String,
    #[serde(default)]
    pub t: String,
    #[serde(default)]
    pub d: i32,
    #[serde(default)]
    pub th: String,
    #[serde(default)]
    pub a: Vec<RefItem>,
    #[serde(default)]
    pub al: Option<RefItem>,
    #[serde(default)]
    pub e: bool,
    #[serde(default)]
    pub vid: bool,
    #[serde(default, rename = "artistText")]
    pub artist_text: String,
    #[serde(default, rename = "sourceChip")]
    pub source_chip: String,
    #[serde(default, rename = "playerChip")]
    pub player_chip: String,
    #[serde(default)]
    pub extra: String,
}

impl Song {
    pub fn display_artist(&self) -> String {
        if !self.artist_text.is_empty() {
            return self.artist_text.clone();
        }
        if !self.a.is_empty() {
            return self.a.iter().map(|r| r.n.as_str()).collect::<Vec<_>>().join("、");
        }
        self.extra.clone()
    }

    pub fn is_local(&self) -> bool {
        self.v.starts_with("local:")
    }

    pub fn is_soundcloud(&self) -> bool {
        self.v.starts_with("sc:")
    }
}

#[derive(Debug, Clone, Default, Deserialize)]
pub struct MediaItem {
    #[serde(default)]
    pub kind: String,
    // Song fields
    #[serde(default)]
    pub v: String,
    #[serde(default)]
    pub t: String,
    #[serde(default)]
    pub d: i32,
    #[serde(default)]
    pub th: String,
    #[serde(default)]
    pub a: Vec<RefItem>,
    #[serde(default)]
    pub al: Option<RefItem>,
    #[serde(default)]
    pub e: bool,
    #[serde(default)]
    pub vid: bool,
    #[serde(default, rename = "artistText")]
    pub artist_text: String,
    #[serde(default, rename = "sourceChip")]
    pub source_chip: String,
    #[serde(default, rename = "playerChip")]
    pub player_chip: String,
    #[serde(default)]
    pub extra: String,
    // Non-song fields
    #[serde(default, rename = "browseId")]
    pub browse_id: String,
    #[serde(default)]
    pub params: String,
    #[serde(default)]
    pub title: String,
    #[serde(default)]
    pub subtitle: String,
    #[serde(default)]
    pub thumb: String,
    #[serde(default)]
    pub year: String,
    #[serde(default)]
    pub color: i32,
}

impl MediaItem {
    pub fn as_song(&self) -> Option<Song> {
        if self.kind == "song" || !self.v.is_empty() {
            Some(Song {
                v: self.v.clone(),
                t: if !self.t.is_empty() { self.t.clone() } else { self.title.clone() },
                d: self.d,
                th: if !self.th.is_empty() { self.th.clone() } else { self.thumb.clone() },
                a: self.a.clone(),
                al: self.al.clone(),
                e: self.e,
                vid: self.vid,
                artist_text: self.artist_text.clone(),
                source_chip: self.source_chip.clone(),
                player_chip: self.player_chip.clone(),
                extra: self.extra.clone(),
            })
        } else {
            None
        }
    }

    pub fn display_title(&self) -> &str {
        if !self.t.is_empty() { &self.t } else { &self.title }
    }

    pub fn display_subtitle(&self) -> &str {
        if !self.artist_text.is_empty() { &self.artist_text } else { &self.subtitle }
    }

    pub fn display_thumb(&self) -> &str {
        if !self.th.is_empty() { &self.th } else { &self.thumb }
    }
}

#[derive(Debug, Clone, Default, Deserialize)]
pub struct Shelf {
    #[serde(default)]
    pub title: String,
    #[serde(default)]
    pub strapline: String,
    #[serde(default, rename = "isSongList")]
    pub is_song_list: bool,
    #[serde(default, rename = "listStyle")]
    pub list_style: bool,
    #[serde(default)]
    pub items: Vec<MediaItem>,
}

#[derive(Debug, Clone, Default, Deserialize)]
pub struct MoodChip {
    #[serde(default)]
    pub title: String,
    #[serde(default)]
    pub params: String,
    #[serde(default, rename = "browseId")]
    pub browse_id: String,
}

#[derive(Debug, Clone, Default, Deserialize)]
pub struct HomeData {
    #[serde(default)]
    pub chips: Vec<MoodChip>,
    #[serde(default, rename = "speedDial")]
    pub speed_dial: Vec<Song>,
    #[serde(default)]
    pub shelves: Vec<Shelf>,
}

#[derive(Debug, Clone, Default, Deserialize)]
pub struct SearchData {
    #[serde(default)]
    pub shelves: Vec<Shelf>,
    #[serde(default)]
    pub items: Vec<MediaItem>,
}

#[derive(Debug, Clone, Default, Deserialize)]
pub struct BrowseData {
    #[serde(default)]
    pub title: String,
    #[serde(default)]
    pub subtitle: String,
    #[serde(default, rename = "secondSubtitle")]
    pub second_subtitle: String,
    #[serde(default)]
    pub description: String,
    #[serde(default)]
    pub thumb: String,
    #[serde(default, rename = "isArtist")]
    pub is_artist: bool,
    #[serde(default, rename = "isAlbum")]
    pub is_album: bool,
    #[serde(default)]
    pub songs: Vec<Song>,
    #[serde(default)]
    pub shelves: Vec<Shelf>,
}

#[derive(Debug, Clone, Default, Deserialize)]
pub struct SetlistItem {
    #[serde(default)]
    pub id: String,
    #[serde(default)]
    pub name: String,
    #[serde(default)]
    pub count: usize,
    #[serde(default)]
    pub songs: Vec<Song>,
}

#[derive(Debug, Clone, Default, Deserialize)]
pub struct LibraryData {
    #[serde(default, rename = "ytmPlaylists")]
    pub ytm_playlists: Vec<MediaItem>,
    #[serde(default, rename = "ytmLiked")]
    pub ytm_liked: Vec<Song>,
    #[serde(default, rename = "scLiked")]
    pub sc_liked: Vec<Song>,
    #[serde(default, rename = "localSongs")]
    pub local_songs: Vec<Song>,
    #[serde(default)]
    pub history: Vec<Song>,
    #[serde(default)]
    pub setlists: Vec<SetlistItem>,
}

#[derive(Debug, Clone, Default, Deserialize)]
pub struct BpmInfo {
    #[serde(default)]
    pub value: f32,
    #[serde(default, rename = "isEst")]
    pub is_est: bool,
    #[serde(default, rename = "isLiveAudio")]
    pub is_live_audio: bool,
    #[serde(default, rename = "hasTimeline")]
    pub has_timeline: bool,
    #[serde(default, rename = "rangeSummary")]
    pub range_summary: String,
    #[serde(default)]
    pub key: String,
    #[serde(default)]
    pub camelot: String,
    #[serde(default, rename = "sourceLabel")]
    pub source_label: String,
    #[serde(default)]
    pub caution: String,
}

#[derive(Debug, Clone, Default, Deserialize)]
pub struct LyricLine {
    #[serde(default)]
    pub s: i64,
    #[serde(default)]
    pub e: i64,
    #[serde(default)]
    pub t: String,
}

#[derive(Debug, Clone, Default, Deserialize)]
pub struct LyricsInfo {
    #[serde(default)]
    pub synced: bool,
    #[serde(default, rename = "formatLabel")]
    pub format_label: String,
    #[serde(default, rename = "plainText")]
    pub plain_text: String,
    #[serde(default)]
    pub footer: String,
    #[serde(default, rename = "subeanaStyle")]
    pub subeana_style: bool,
    #[serde(default)]
    pub lines: Vec<LyricLine>,
}

#[derive(Debug, Clone, Default, Deserialize)]
pub struct EqPresetInfo {
    #[serde(default)]
    pub id: i32,
    #[serde(default)]
    pub name: String,
    #[serde(default)]
    pub color: i32,
    #[serde(default, rename = "colorIdx")]
    pub color_idx: i32,
    #[serde(default)]
    pub bands: Vec<f32>,
}

#[derive(Debug, Clone, Default, Deserialize)]
pub struct SavedYtmAccount {
    #[serde(default)]
    pub id: String,
    #[serde(default)]
    pub name: String,
    #[serde(default)]
    pub handle: String,
    #[serde(default)]
    pub photo: String,
}

#[derive(Debug, Clone, Default, Deserialize)]
pub struct AuthInfo {
    #[serde(default, rename = "ytmLoggedIn")]
    pub ytm_logged_in: bool,
    #[serde(default, rename = "ytmName")]
    pub ytm_name: String,
    #[serde(default, rename = "ytmHandle")]
    pub ytm_handle: String,
    #[serde(default, rename = "ytmPhoto")]
    pub ytm_photo: String,
    #[serde(default, rename = "ytmPendingCode")]
    pub ytm_pending_code: String,
    #[serde(default, rename = "ytmPendingUrl")]
    pub ytm_pending_url: String,
    #[serde(default, rename = "ytmError")]
    pub ytm_error: String,
    #[serde(default, rename = "ytmAccounts")]
    pub ytm_accounts: Vec<SavedYtmAccount>,
    #[serde(default, rename = "scLoggedIn")]
    pub sc_logged_in: bool,
    #[serde(default, rename = "scName")]
    pub sc_name: String,
    #[serde(default, rename = "scAvatar")]
    pub sc_avatar: String,
}

#[derive(Debug, Clone, Default, Deserialize)]
pub struct DiscordInfo {
    #[serde(default)]
    pub status: String,
    #[serde(default)]
    pub active: bool,
}

#[derive(Debug, Clone, Default, Deserialize)]
pub struct UpdateInfo {
    #[serde(default)]
    pub status: String,
    #[serde(default)]
    pub tag: String,
    #[serde(default)]
    pub name: String,
    #[serde(default)]
    pub notes: String,
    #[serde(default, rename = "htmlUrl")]
    pub html_url: String,
    #[serde(default, rename = "assetUrl")]
    pub asset_url: String,
    #[serde(default, rename = "assetName")]
    pub asset_name: String,
    #[serde(default)]
    pub latest: String,
    #[serde(default)]
    pub error: String,
}

#[derive(Debug, Clone, Deserialize)]
pub struct PrefsData {
    #[serde(default = "def_material")]
    pub app_theme: i32,
    #[serde(default)]
    pub player_art_theme: i32,
    #[serde(default)]
    pub player_ctrl_theme: i32,
    #[serde(default = "def_two")]
    pub theme_mode: i32,
    #[serde(default = "def_seed")]
    pub seed: i32,
    #[serde(default = "def_true")]
    pub dyn_player: bool,
    #[serde(default = "def_true")]
    pub blur: bool,
    #[serde(default)]
    pub seek_waveform: bool,
    #[serde(default)]
    pub seek_waveform_pos: i32,
    #[serde(default)]
    pub spectrum_enabled: bool,
    #[serde(default)]
    pub spectrum_layout: i32,
    #[serde(default = "def_true")]
    pub spectrum_motion_blur: bool,
    #[serde(default = "def_spec_density")]
    pub spectrum_density: i32,
    #[serde(default = "def_spec_gap")]
    pub spectrum_gap: i32,
    #[serde(default = "def_spec_height")]
    pub spectrum_height: i32,
    #[serde(default = "def_spec_opacity")]
    pub spectrum_opacity: i32,
    #[serde(default = "def_spec_smooth")]
    pub spectrum_smooth_pct: i32,
    #[serde(default)]
    pub home_category_bg: i32,
    #[serde(default = "def_two")]
    pub speed_dial_rows: i32,
    #[serde(default = "def_seven")]
    pub speed_dial_mask: i32,
    #[serde(default)]
    pub dsee_enabled: bool,
    #[serde(default)]
    pub dsee_mode: i32,
    #[serde(default)]
    pub eq_enabled: bool,
    #[serde(default)]
    pub eq_preset: i32,
    #[serde(default)]
    pub eq_custom_bands: String,
    #[serde(default)]
    pub eq_curve_mode: bool,
    #[serde(default = "def_true")]
    pub normalize_audio: bool,
    #[serde(default = "def_true")]
    pub skip_outro_silence: bool,
    #[serde(default = "def_five")]
    pub seek_step_sec: i32,
    #[serde(default)]
    pub local_media_enabled: bool,
    #[serde(default = "def_one")]
    pub service_mode: i32,
    #[serde(default)]
    pub single_service: i32,
    #[serde(default = "def_true")]
    pub show_source_chip: bool,
    #[serde(default)]
    pub lyrics_center_align: bool,
    #[serde(default = "def_one")]
    pub lyrics_font_size: i32,
    #[serde(default = "def_true")]
    pub dc_rpc: bool,
    #[serde(default)]
    pub dc_act_mode: i32,
    #[serde(default)]
    pub dc_act_name: String,
    #[serde(default = "def_true")]
    pub dc_show_art: bool,
    #[serde(default = "def_true")]
    pub dc_show_title: bool,
    #[serde(default = "def_true")]
    pub dc_show_artist: bool,
    #[serde(default = "def_true")]
    pub dc_show_album: bool,
    #[serde(default = "def_true")]
    pub dc_show_ts: bool,
    #[serde(default = "def_true")]
    pub auto_update_check: bool,
    #[serde(default = "def_true")]
    pub stop_on_task_kill: bool,
    #[serde(default)]
    pub setup_done: bool,
    #[serde(default)]
    pub last_app_version: String,
    #[serde(default = "def_true")]
    pub desktop_show_tab_labels: bool,
    #[serde(default)]
    pub desktop_wm_managed: bool,
    #[serde(default = "def_one")]
    pub desktop_ui_scale_idx: i32,
}

fn def_true() -> bool { true }
fn def_one() -> i32 { 1 }
fn def_two() -> i32 { 2 }
fn def_material() -> i32 { 0 }
fn def_five() -> i32 { 5 }
fn def_seven() -> i32 { 7 }
fn def_seed() -> i32 { 0xFF6750A4_u32 as i32 }
fn def_spec_density() -> i32 { 36 }
fn def_spec_gap() -> i32 { 35 }
fn def_spec_height() -> i32 { 65 }
fn def_spec_opacity() -> i32 { 45 }
fn def_spec_smooth() -> i32 { 55 }

impl Default for PrefsData {
    fn default() -> Self {
        serde_json::from_str("{}").expect("default PrefsData")
    }
}

#[allow(non_snake_case)]
#[derive(Debug, Clone, Deserialize)]
pub struct SchemeArgb {
    #[serde(default = "def_true")]
    pub dark: bool,
    #[serde(default = "d_prim")]
    pub primary: i32,
    #[serde(default = "d_on_prim")]
    pub onPrimary: i32,
    #[serde(default = "d_prim_c")]
    pub primaryContainer: i32,
    #[serde(default = "d_on_prim_c")]
    pub onPrimaryContainer: i32,
    #[serde(default = "d_sec")]
    pub secondary: i32,
    #[serde(default = "d_on_prim")]
    pub onSecondary: i32,
    #[serde(default = "d_sec_c")]
    pub secondaryContainer: i32,
    #[serde(default = "d_on_surf")]
    pub onSecondaryContainer: i32,
    #[serde(default = "d_tert")]
    pub tertiary: i32,
    #[serde(default = "d_on_prim")]
    pub onTertiary: i32,
    #[serde(default = "d_prim_c")]
    pub tertiaryContainer: i32,
    #[serde(default = "d_on_surf")]
    pub onTertiaryContainer: i32,
    #[serde(default = "d_surf")]
    pub surface: i32,
    #[serde(default = "d_surf_0")]
    pub surfaceContainerLowest: i32,
    #[serde(default = "d_surf_1")]
    pub surfaceContainerLow: i32,
    #[serde(default = "d_surf_2")]
    pub surfaceContainer: i32,
    #[serde(default = "d_surf_3")]
    pub surfaceContainerHigh: i32,
    #[serde(default = "d_surf_4")]
    pub surfaceContainerHighest: i32,
    #[serde(default = "d_on_surf")]
    pub onSurface: i32,
    #[serde(default = "d_on_surf_v")]
    pub onSurfaceVariant: i32,
    #[serde(default = "d_outline")]
    pub outline: i32,
    #[serde(default = "d_outline_v")]
    pub outlineVariant: i32,
    #[serde(default = "d_on_surf")]
    pub inverseSurface: i32,
    #[serde(default = "d_surf")]
    pub inverseOnSurface: i32,
    #[serde(default = "d_err")]
    pub error: i32,
    #[serde(default = "d_on_prim")]
    pub onError: i32,
}

fn d_prim() -> i32 { 0xFFD0BCFF_u32 as i32 }
fn d_on_prim() -> i32 { 0xFF381E72_u32 as i32 }
fn d_prim_c() -> i32 { 0xFF4F378B_u32 as i32 }
fn d_on_prim_c() -> i32 { 0xFFEADDFF_u32 as i32 }
fn d_sec() -> i32 { 0xFFCCC2DC_u32 as i32 }
fn d_sec_c() -> i32 { 0xFF28262E_u32 as i32 }
fn d_tert() -> i32 { 0xFFEFB8C8_u32 as i32 }
fn d_surf() -> i32 { 0xFF0A0A0C_u32 as i32 }
fn d_surf_0() -> i32 { 0xFF060608_u32 as i32 }
fn d_surf_1() -> i32 { 0xFF101013_u32 as i32 }
fn d_surf_2() -> i32 { 0xFF151518_u32 as i32 }
fn d_surf_3() -> i32 { 0xFF1C1C20_u32 as i32 }
fn d_surf_4() -> i32 { 0xFF242429_u32 as i32 }
fn d_on_surf() -> i32 { 0xFFEAEAF0_u32 as i32 }
fn d_on_surf_v() -> i32 { 0xFF9C9CA8_u32 as i32 }
fn d_outline() -> i32 { 0xFF3D3D46_u32 as i32 }
fn d_outline_v() -> i32 { 0xFF26262E_u32 as i32 }
fn d_err() -> i32 { 0xFFFFB4AB_u32 as i32 }

impl Default for SchemeArgb {
    fn default() -> Self {
        serde_json::from_str("{}").expect("default SchemeArgb")
    }
}

#[derive(Debug, Clone, Default, Deserialize)]
pub struct EngineState {
    #[serde(default)]
    pub version: String,
    #[serde(default)]
    pub os: String,
    #[serde(default)]
    pub current: Option<Song>,
    #[serde(default)]
    pub state: String,
    #[serde(default)]
    pub playing: bool,
    #[serde(default)]
    pub pos: i64,
    #[serde(default)]
    pub dur: i64,
    #[serde(default)]
    pub buf: f32,
    #[serde(default)]
    pub shuffle: bool,
    #[serde(default)]
    pub repeat: String,
    #[serde(default, rename = "queueTitle")]
    pub queue_title: String,
    #[serde(default, rename = "queueIndex")]
    pub queue_index: i32,
    #[serde(default)]
    pub queue: Vec<Song>,
    #[serde(default, rename = "likedIds")]
    pub liked_ids: Vec<String>,
    #[serde(default, rename = "relatedId")]
    pub related_id: String,
    #[serde(default)]
    pub error: String,
    #[serde(default = "def_vol")]
    pub volume: f32,
    #[serde(default, rename = "outputName")]
    pub output_name: String,
    #[serde(default)]
    pub outputs: Vec<String>,
    #[serde(default, rename = "hasLocalLyrics")]
    pub has_local_lyrics: bool,
    #[serde(default)]
    pub bpm: Option<BpmInfo>,
    #[serde(default, rename = "lyricsResolved")]
    pub lyrics_resolved: bool,
    #[serde(default)]
    pub lyrics: Option<LyricsInfo>,
    #[serde(default)]
    pub waveform: Option<Vec<f32>>,
    #[serde(default)]
    pub prefs: PrefsData,
    #[serde(default, rename = "eqBuiltins")]
    pub eq_builtins: Vec<EqPresetInfo>,
    #[serde(default, rename = "eqCustoms")]
    pub eq_customs: Vec<EqPresetInfo>,
    #[serde(default)]
    pub auth: AuthInfo,
    #[serde(default)]
    pub discord: DiscordInfo,
    #[serde(default, rename = "watchedDirs")]
    pub watched_dirs: Vec<String>,
    #[serde(default, rename = "coreScheme")]
    pub core_scheme: SchemeArgb,
    #[serde(default, rename = "playerScheme")]
    pub player_scheme: SchemeArgb,
    #[serde(default)]
    pub update: Option<UpdateInfo>,
}

fn def_vol() -> f32 { 1.0 }

#[derive(Debug, Clone, Default, Deserialize)]
pub struct TickFrame {
    #[serde(default)]
    pub pos: i64,
    #[serde(default)]
    pub dur: i64,
    #[serde(default)]
    pub buf: f32,
    #[serde(default)]
    pub playing: bool,
    #[serde(default, rename = "liveBpm")]
    pub live_bpm: Option<f32>,
    #[serde(default, rename = "liveBpmEst")]
    pub live_bpm_est: bool,
    #[serde(default)]
    pub spec: Vec<f32>,
}

pub fn fmt_time_ms(ms: i64) -> String {
    let total_sec = (ms.max(0)) / 1000;
    let h = total_sec / 3600;
    let m = (total_sec % 3600) / 60;
    let s = total_sec % 60;
    if h > 0 {
        format!("{h}:{m:02}:{s:02}")
    } else {
        format!("{m}:{s:02}")
    }
}
