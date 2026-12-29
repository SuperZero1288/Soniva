use crate::model::SchemeArgb;
use iced::{Color, Font};
use iced::font::{Family, Weight};

// Embed Android's bundled fonts directly into the native binary -> 100% identical CJK & typography on minimal Arch Linux!
pub const FONT_GEIST_REGULAR: &[u8] = include_bytes!("../../../app/src/main/assets/fonts/Geist-Regular.ttf");
pub const FONT_GEIST_SEMIBOLD: &[u8] = include_bytes!("../../../app/src/main/assets/fonts/Geist-SemiBold.ttf");
pub const FONT_GEIST_MONO: &[u8] = include_bytes!("../../../app/src/main/assets/fonts/GeistMono-Regular.ttf");
pub const FONT_GENZEN: &[u8] = include_bytes!("../../../app/src/main/assets/fonts/GenZenGothicKai.ttf");

pub const NOTHING_RED: Color = Color::from_rgb(0.843, 0.098, 0.129); // #D71921
pub const AMBER_WARN: Color = Color::from_rgb(1.0, 0.757, 0.271);   // #FFC145

pub const FONT_SANS: Font = Font {
    family: Family::Name("Geist"),
    weight: Weight::Normal,
    ..Font::DEFAULT
};

pub const FONT_SANS_BOLD: Font = Font {
    family: Family::Name("Geist"),
    weight: Weight::Semibold,
    ..Font::DEFAULT
};

pub const FONT_MONO: Font = Font {
    family: Family::Name("Geist Mono"),
    weight: Weight::Normal,
    ..Font::DEFAULT
};

pub fn argb_to_color(argb: i32) -> Color {
    let u = argb as u32;
    let a = ((u >> 24) & 0xFF) as f32 / 255.0;
    let r = ((u >> 16) & 0xFF) as f32 / 255.0;
    let g = ((u >> 8) & 0xFF) as f32 / 255.0;
    let b = (u & 0xFF) as f32 / 255.0;
    Color::from_rgba(r, g, b, a)
}

pub fn lerp_color(a: Color, b: Color, t: f32) -> Color {
    let tc = t.clamp(0.0, 1.0);
    Color::from_rgba(
        a.r + (b.r - a.r) * tc,
        a.g + (b.g - a.g) * tc,
        a.b + (b.b - a.b) * tc,
        a.a + (b.a - a.a) * tc,
    )
}

pub fn with_alpha(c: Color, a: f32) -> Color {
    Color { a: a.clamp(0.0, 1.0), ..c }
}

/// Critically-damped macOS-fluid 2nd-order spring integrator (runs at native 120–240 Hz with zero rubbery bounce).
#[derive(Debug, Clone, Copy)]
pub struct Spring {
    pub value: f32,
    pub target: f32,
    pub velocity: f32,
    pub stiffness: f32,
    pub damping_ratio: f32,
}

impl Spring {
    pub fn new(initial: f32, stiffness: f32, damping_ratio: f32) -> Self {
        Self { value: initial, target: initial, velocity: 0.0, stiffness, damping_ratio }
    }

    pub fn spatial_fast(initial: f32) -> Self { Self::new(initial, 540.0, 0.98) }
    pub fn spatial_default(initial: f32) -> Self { Self::new(initial, 340.0, 0.97) }
    pub fn liquid(initial: f32) -> Self { Self::new(initial, 290.0, 0.96) }
    pub fn liquid_soft(initial: f32) -> Self { Self::new(initial, 210.0, 0.98) }
    pub fn effects_fast(initial: f32) -> Self { Self::new(initial, 1150.0, 1.0) }
    pub fn effects_default(initial: f32) -> Self { Self::new(initial, 540.0, 1.0) }
    pub fn theme_morph(initial: f32) -> Self { Self::new(initial, 185.0, 0.98) }

    pub fn snap(&mut self, v: f32) {
        self.value = v;
        self.target = v;
        self.velocity = 0.0;
    }

    pub fn set_target(&mut self, t: f32) {
        self.target = t;
    }

    pub fn is_active(&self) -> bool {
        (self.value - self.target).abs() > 0.0008 || self.velocity.abs() > 0.002
    }

    /// Semi-implicit symplectic Euler sub-stepped so 60–240 Hz and frame hitches stay unconditionally stable.
    pub fn step(&mut self, dt_sec: f32) -> bool {
        if !self.is_active() {
            self.value = self.target;
            self.velocity = 0.0;
            return false;
        }
        let dt = dt_sec.clamp(0.0005, 0.05);
        let substeps = if dt > 0.012 { 3 } else { 1 };
        let h = dt / substeps as f32;
        let omega = self.stiffness.sqrt();
        let c = 2.0 * self.damping_ratio * omega;
        for _ in 0..substeps {
            let x = self.value - self.target;
            let acc = -self.stiffness * x - c * self.velocity;
            self.velocity += acc * h;
            self.value += self.velocity * h;
        }
        if !self.is_active() {
            self.value = self.target;
            self.velocity = 0.0;
            false
        } else {
            true
        }
    }
}

#[derive(Debug, Clone, Copy)]
pub struct UiScheme {
    pub dark: bool,
    pub primary: Color,
    pub on_primary: Color,
    pub primary_container: Color,
    pub on_primary_container: Color,
    pub secondary: Color,
    pub secondary_container: Color,
    pub on_secondary_container: Color,
    pub tertiary: Color,
    pub tertiary_container: Color,
    pub on_tertiary_container: Color,
    pub surface: Color,
    pub surface_lowest: Color,
    pub surface_low: Color,
    pub surface_container: Color,
    pub surface_high: Color,
    pub surface_highest: Color,
    pub on_surface: Color,
    pub on_surface_variant: Color,
    pub outline: Color,
    pub outline_variant: Color,
    pub inverse_surface: Color,
    pub inverse_on_surface: Color,
    pub error: Color,
    pub on_error: Color,
}

impl From<&SchemeArgb> for UiScheme {
    fn from(s: &SchemeArgb) -> Self {
        Self {
            dark: s.dark,
            primary: argb_to_color(s.primary),
            on_primary: argb_to_color(s.onPrimary),
            primary_container: argb_to_color(s.primaryContainer),
            on_primary_container: argb_to_color(s.onPrimaryContainer),
            secondary: argb_to_color(s.secondary),
            secondary_container: argb_to_color(s.secondaryContainer),
            on_secondary_container: argb_to_color(s.onSecondaryContainer),
            tertiary: argb_to_color(s.tertiary),
            tertiary_container: argb_to_color(s.tertiaryContainer),
            on_tertiary_container: argb_to_color(s.onTertiaryContainer),
            surface: argb_to_color(s.surface),
            surface_lowest: argb_to_color(s.surfaceContainerLowest),
            surface_low: argb_to_color(s.surfaceContainerLow),
            surface_container: argb_to_color(s.surfaceContainer),
            surface_high: argb_to_color(s.surfaceContainerHigh),
            surface_highest: argb_to_color(s.surfaceContainerHighest),
            on_surface: argb_to_color(s.onSurface),
            on_surface_variant: argb_to_color(s.onSurfaceVariant),
            outline: argb_to_color(s.outline),
            outline_variant: argb_to_color(s.outlineVariant),
            inverse_surface: argb_to_color(s.inverseSurface),
            inverse_on_surface: argb_to_color(s.inverseOnSurface),
            error: argb_to_color(s.error),
            on_error: argb_to_color(s.onError),
        }
    }
}

impl UiScheme {
    pub fn lerp(a: &Self, b: &Self, t: f32) -> Self {
        let tc = t.clamp(0.0, 1.0);
        Self {
            dark: if tc >= 0.5 { b.dark } else { a.dark },
            primary: lerp_color(a.primary, b.primary, tc),
            on_primary: lerp_color(a.on_primary, b.on_primary, tc),
            primary_container: lerp_color(a.primary_container, b.primary_container, tc),
            on_primary_container: lerp_color(a.on_primary_container, b.on_primary_container, tc),
            secondary: lerp_color(a.secondary, b.secondary, tc),
            secondary_container: lerp_color(a.secondary_container, b.secondary_container, tc),
            on_secondary_container: lerp_color(a.on_secondary_container, b.on_secondary_container, tc),
            tertiary: lerp_color(a.tertiary, b.tertiary, tc),
            tertiary_container: lerp_color(a.tertiary_container, b.tertiary_container, tc),
            on_tertiary_container: lerp_color(a.on_tertiary_container, b.on_tertiary_container, tc),
            surface: lerp_color(a.surface, b.surface, tc),
            surface_lowest: lerp_color(a.surface_lowest, b.surface_lowest, tc),
            surface_low: lerp_color(a.surface_low, b.surface_low, tc),
            surface_container: lerp_color(a.surface_container, b.surface_container, tc),
            surface_high: lerp_color(a.surface_high, b.surface_high, tc),
            surface_highest: lerp_color(a.surface_highest, b.surface_highest, tc),
            on_surface: lerp_color(a.on_surface, b.on_surface, tc),
            on_surface_variant: lerp_color(a.on_surface_variant, b.on_surface_variant, tc),
            outline: lerp_color(a.outline, b.outline, tc),
            outline_variant: lerp_color(a.outline_variant, b.outline_variant, tc),
            inverse_surface: lerp_color(a.inverse_surface, b.inverse_surface, tc),
            inverse_on_surface: lerp_color(a.inverse_on_surface, b.inverse_on_surface, tc),
            error: lerp_color(a.error, b.error, tc),
            on_error: lerp_color(a.on_error, b.on_error, tc),
        }
    }

    pub fn equals_key(&self, o: &Self) -> bool {
        self.dark == o.dark
            && (self.surface.r - o.surface.r).abs() < 0.002
            && (self.surface.g - o.surface.g).abs() < 0.002
            && (self.surface.b - o.surface.b).abs() < 0.002
            && (self.primary.r - o.primary.r).abs() < 0.002
            && (self.primary.g - o.primary.g).abs() < 0.002
            && (self.primary.b - o.primary.b).abs() < 0.002
            && (self.surface_container.r - o.surface_container.r).abs() < 0.002
    }
}

/// 4-theme app simplex weights (`Material + Solid + Graphite + Everything == 1.0`).
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct AppThemeWeights {
    pub material: f32,
    pub solid: f32,
    pub graphite: f32,
    pub everything: f32,
}

impl AppThemeWeights {
    pub fn target_for(app_theme: i32) -> Self {
        match app_theme {
            1 => Self { material: 0.0, solid: 1.0, graphite: 0.0, everything: 0.0 },
            2 => Self { material: 0.0, solid: 0.0, graphite: 0.0, everything: 1.0 },
            3 => Self { material: 0.0, solid: 0.0, graphite: 1.0, everything: 0.0 },
            _ => Self { material: 1.0, solid: 0.0, graphite: 0.0, everything: 0.0 },
        }
    }

    pub fn lerp(a: Self, b: Self, t: f32) -> Self {
        let tc = t.clamp(0.0, 1.0);
        let s = a.solid + (b.solid - a.solid) * tc;
        let g = a.graphite + (b.graphite - a.graphite) * tc;
        let e = a.everything + (b.everything - a.everything) * tc;
        let m = (1.0 - s - g - e).clamp(0.0, 1.0);
        Self { material: m, solid: s, graphite: g, everything: e }
    }

    pub fn card_radius(&self) -> f32 {
        28.0 * self.material + 16.0 * self.solid + 14.0 * self.graphite + 12.0 * self.everything
    }

    pub fn dock_radius(&self) -> f32 {
        29.0 * (1.0 - self.graphite) + 20.0 * self.graphite
    }

    pub fn pill_radius(&self) -> f32 {
        99.0 * (self.material + self.everything) + 12.0 * self.solid + 11.0 * self.graphite
    }

    pub fn chip_radius(&self) -> f32 {
        99.0 * (1.0 - self.graphite) + 11.0 * self.graphite
    }

    pub fn label_font(&self) -> Font {
        if self.everything > 0.5 { FONT_MONO } else { FONT_SANS_BOLD }
    }

    pub fn head_font(&self) -> Font {
        if self.everything > 0.5 { FONT_SANS_BOLD } else { FONT_SANS_BOLD }
    }
}

/// Exact port of Java `sonivaFrostedSurface`: translucent frosted vertical gradient + top specular sheen
/// when Material Blur is enabled (zero expensive FBO readback).
pub fn frosted_surface_bg(fill: Color, dark: bool, blur_enabled: bool) -> iced::Background {
    if !blur_enabled {
        return iced::Background::Color(Color { a: 1.0, ..fill });
    }
    let eff_a = (fill.a * 0.78).clamp(0.64, 0.88);
    let sheen = if dark { 0.09 } else { 0.34 };
    let top_rgb = lerp_color(fill, Color::WHITE, sheen);
    let top = Color { a: eff_a, ..top_rgb };
    let mid = Color { a: (eff_a + 0.04).min(0.92), ..fill };
    let bot = Color { a: (eff_a + 0.08).min(0.94), ..fill };
    iced::Background::Gradient(iced::Gradient::Linear(
        iced::gradient::Linear::new(std::f32::consts::PI)
            .add_stop(0.0, top)
            .add_stop(0.38, mid)
            .add_stop(1.0, bot),
    ))
}

/// Exact port of Java `rememberDockSurfaceStyle`: per-theme frosted fill, border (Graphite strictly ZERO!), and corner radius.
pub fn dock_surface_style(
    cs: UiScheme,
    tw: AppThemeWeights,
    is_play_bar: bool,
    blur_enabled: bool,
) -> (iced::Background, Color, f32) {
    let dark = cs.dark;
    let mat_mix = if is_play_bar {
        if dark { 0.30 } else { 0.18 }
    } else if dark {
        0.24
    } else {
        0.14
    };
    let mat_fill = lerp_color(cs.surface_high, cs.primary_container, mat_mix);
    let sol_fill = if dark { Color::from_rgb8(0x1C, 0x1C, 0x20) } else { Color::from_rgb8(0xF6, 0xF6, 0xFA) };
    let gra_fill = if dark { Color::from_rgb8(0x16, 0x16, 0x16) } else { Color::WHITE };
    let ev_fill = cs.surface_container;

    let fill = Color::from_rgba(
        mat_fill.r * tw.material + sol_fill.r * tw.solid + gra_fill.r * tw.graphite + ev_fill.r * tw.everything,
        mat_fill.g * tw.material + sol_fill.g * tw.solid + gra_fill.g * tw.graphite + ev_fill.g * tw.everything,
        mat_fill.b * tw.material + sol_fill.b * tw.solid + gra_fill.b * tw.graphite + ev_fill.b * tw.everything,
        1.0,
    );

    let sol_border = if dark { with_alpha(Color::WHITE, 0.12) } else { with_alpha(Color::BLACK, 0.07) };
    let ev_border = with_alpha(cs.outline, 0.85);
    let border = Color::from_rgba(
        sol_border.r * tw.solid + ev_border.r * tw.everything,
        sol_border.g * tw.solid + ev_border.g * tw.everything,
        sol_border.b * tw.solid + ev_border.b * tw.everything,
        sol_border.a * tw.solid + ev_border.a * tw.everything,
    );
    (frosted_surface_bg(fill, dark, blur_enabled), border, tw.dock_radius())
}

/// Seasonal Home shelf theme matching `:core` `SeasonStyle.detectSeason`.
pub struct SeasonVisual {
    pub tag: &'static str,
    pub bg_start: Color,
    pub bg_end: Color,
    pub accent: Color,
}

pub fn detect_season_visual(title: &str, dark: bool) -> Option<SeasonVisual> {
    let low = title.to_lowercase();
    let is_winter = low.contains("winter") || title.contains('冬') || title.contains("クリスマス") || low.contains("christmas") || title.contains("雪");
    let is_spring = low.contains("spring") || title.contains('春') || title.contains("桜") || title.contains("卒業");
    let is_summer = low.contains("summer") || title.contains('夏') || title.contains("海") || title.contains("花火");
    let is_autumn = low.contains("autumn") || low.contains("fall") || title.contains('秋') || title.contains("紅葉");
    if is_winter {
        Some(if dark {
            SeasonVisual { tag: "WINTER", bg_start: Color::from_rgb8(0x13, 0x22, 0x38), bg_end: Color::from_rgb8(0x1D, 0x33, 0x52), accent: Color::from_rgb8(0x90, 0xCA, 0xF9) }
        } else {
            SeasonVisual { tag: "WINTER", bg_start: Color::from_rgb8(0xE3, 0xF2, 0xFD), bg_end: Color::from_rgb8(0xD2, 0xE7, 0xFA), accent: Color::from_rgb8(0x15, 0x65, 0xC0) }
        })
    } else if is_spring {
        Some(if dark {
            SeasonVisual { tag: "SPRING", bg_start: Color::from_rgb8(0x2D, 0x19, 0x24), bg_end: Color::from_rgb8(0x42, 0x22, 0x34), accent: Color::from_rgb8(0xF4, 0x8F, 0xB1) }
        } else {
            SeasonVisual { tag: "SPRING", bg_start: Color::from_rgb8(0xFC, 0xE4, 0xEC), bg_end: Color::from_rgb8(0xF8, 0xD3, 0xE0), accent: Color::from_rgb8(0xAD, 0x14, 0x57) }
        })
    } else if is_summer {
        Some(if dark {
            SeasonVisual { tag: "SUMMER", bg_start: Color::from_rgb8(0x0E, 0x2C, 0x36), bg_end: Color::from_rgb8(0x17, 0x45, 0x52), accent: Color::from_rgb8(0x4D, 0xD0, 0xE1) }
        } else {
            SeasonVisual { tag: "SUMMER", bg_start: Color::from_rgb8(0xE0, 0xF7, 0xFA), bg_end: Color::from_rgb8(0xC8, 0xEE, 0xF5), accent: Color::from_rgb8(0x00, 0x69, 0x78) }
        })
    } else if is_autumn {
        Some(if dark {
            SeasonVisual { tag: "AUTUMN", bg_start: Color::from_rgb8(0x2F, 0x1D, 0x14), bg_end: Color::from_rgb8(0x48, 0x2B, 0x1B), accent: Color::from_rgb8(0xFF, 0xB7, 0x4D) }
        } else {
            SeasonVisual { tag: "AUTUMN", bg_start: Color::from_rgb8(0xFF, 0xF3, 0xE0), bg_end: Color::from_rgb8(0xFC, 0xE2, 0xC2), accent: Color::from_rgb8(0xBF, 0x36, 0x0C) }
        })
    } else {
        None
    }
}

/// 4-theme Now Playing Jacket & Control weights (strictly separated just like Mobile!).
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct PlayerThemeWeights {
    pub mat_art: f32,
    pub solid_art: f32,
    pub lean_art: f32,
    pub ev_art: f32,
    pub mat_ctrl: f32,
    pub solid_ctrl: f32,
    pub lean_ctrl: f32,
    pub ev_ctrl: f32,
}

impl PlayerThemeWeights {
    pub fn target_for(art: i32, ctrl: i32) -> Self {
        Self {
            mat_art: if art == 0 { 1.0 } else { 0.0 },
            solid_art: if art == 1 { 1.0 } else { 0.0 },
            lean_art: if art == 2 { 1.0 } else { 0.0 },
            ev_art: if art == 3 { 1.0 } else { 0.0 },
            mat_ctrl: if ctrl == 0 { 1.0 } else { 0.0 },
            solid_ctrl: if ctrl == 1 { 1.0 } else { 0.0 },
            lean_ctrl: if ctrl == 2 { 1.0 } else { 0.0 },
            ev_ctrl: if ctrl == 3 { 1.0 } else { 0.0 },
        }
    }

    pub fn lerp(a: Self, b: Self, t: f32) -> Self {
        let tc = t.clamp(0.0, 1.0);
        let l = |x: f32, y: f32| x + (y - x) * tc;
        Self {
            mat_art: l(a.mat_art, b.mat_art),
            solid_art: l(a.solid_art, b.solid_art),
            lean_art: l(a.lean_art, b.lean_art),
            ev_art: l(a.ev_art, b.ev_art),
            mat_ctrl: l(a.mat_ctrl, b.mat_ctrl),
            solid_ctrl: l(a.solid_ctrl, b.solid_ctrl),
            lean_ctrl: l(a.lean_ctrl, b.lean_ctrl),
            ev_ctrl: l(a.ev_ctrl, b.ev_ctrl),
        }
    }
}

/// Exact Mobile SVG icon path strings (`Ic.kt`) wrapped cleanly as inline SVG handles for crisp GPU rendering.
pub mod icons {
    use iced::widget::svg;

    pub const PLAY: &str = "M8 6.82v10.36c0 .79.87 1.27 1.54.84l8.14-5.18c.62-.39.62-1.29 0-1.69L9.54 5.98C8.87 5.55 8 6.03 8 6.82z";
    pub const PAUSE: &str = "M8 19c1.1 0 2-.9 2-2V7c0-1.1-.9-2-2-2s-2 .9-2 2v10c0 1.1.9 2 2 2zm6-12v10c0 1.1.9 2 2 2s2-.9 2-2V7c0-1.1-.9-2-2-2s-2 .9-2 2z";
    pub const NEXT: &str = "M7.58 16.89l5.77-4.07c.56-.4.56-1.24 0-1.63L7.58 7.11C6.91 6.65 6 7.12 6 7.93v8.14c0 .81.91 1.28 1.58.82zM16 7v10c0 .55.45 1 1 1s1-.45 1-1V7c0-.55-.45-1-1-1s-1 .45-1 1z";
    pub const PREV: &str = "M7 6c.55 0 1 .45 1 1v10c0 .55-.45 1-1 1s-1-.45-1-1V7c0-.55.45-1 1-1zm3.66 6.82l5.77 4.07c.66.47 1.58-.01 1.58-.82V7.93c0-.81-.91-1.28-1.58-.82l-5.77 4.07c-.57.4-.57 1.24 0 1.64z";
    pub const HOME: &str = "M10 19v-5h4v5c0 .55.45 1 1 1h3c.55 0 1-.45 1-1v-7h1.7c.46 0 .68-.57.33-.87L12.67 3.6c-.38-.34-.96-.34-1.34 0l-8.36 7.53c-.34.3-.13.87.33.87H5v7c0 .55.45 1 1 1h3c.55 0 1-.45 1-1z";
    pub const HOME_O: &str = "M12 5.69l5 4.5V18h-2v-6H9v6H7v-7.81l5-4.5M12 3L2 12h3v8h6v-6h2v6h6v-8h3L12 3z";
    pub const SEARCH: &str = "M15.5 14h-.79l-.28-.27C15.41 12.59 16 11.11 16 9.5 16 5.91 13.09 3 9.5 3S3 5.91 3 9.5 5.91 16 9.5 16c1.61 0 3.09-.59 4.23-1.57l.27.28v.79l4.25 4.25c.41.41 1.08.41 1.49 0 .41-.41.41-1.08 0-1.49L15.5 14zm-6 0C7.01 14 5 11.99 5 9.5S7.01 5 9.5 5 14 7.01 14 9.5 11.99 14 9.5 14z";
    pub const LIBRARY: &str = "M20 2H8c-1.1 0-2 .9-2 2v12c0 1.1.9 2 2 2h12c1.1 0 2-.9 2-2V4c0-1.1-.9-2-2-2zm-2 5h-3v5.5c0 1.38-1.12 2.5-2.5 2.5S10 13.88 10 12.5s1.12-2.5 2.5-2.5c.57 0 1.08.19 1.5.51V5h4v2zM4 6H2v14c0 1.1.9 2 2 2h14v-2H4V6z";
    pub const LIBRARY_O: &str = "M20 4v12H8V4h12m0-2H8c-1.1 0-2 .9-2 2v12c0 1.1.9 2 2 2h12c1.1 0 2-.9 2-2V4c0-1.1-.9-2-2-2zm-7.5 13c1.38 0 2.5-1.12 2.5-2.5V7h3V5h-4v5.51c-.42-.32-.93-.51-1.5-.51-1.38 0-2.5 1.12-2.5 2.5s1.12 2.5 2.5 2.5zM4 6H2v14c0 1.1.9 2 2 2h14v-2H4V6z";
    pub const SETTINGS: &str = "M19.14 12.94c.04-.3.06-.61.06-.94 0-.32-.02-.64-.07-.94l2.03-1.58c.18-.14.23-.41.12-.61l-1.92-3.32c-.12-.22-.37-.29-.59-.22l-2.39.96c-.5-.38-1.03-.7-1.62-.94l-.36-2.54c-.04-.24-.24-.41-.48-.41h-3.84c-.24 0-.43.17-.47.41l-.36 2.54c-.59.24-1.13.57-1.62.94l-2.39-.96c-.22-.08-.47 0-.59.22L2.74 8.87c-.12.21-.08.47.12.61l2.03 1.58c-.05.3-.09.63-.09.94s.02.64.07.94l-2.03 1.58c-.18.14-.23.41-.12.61l1.92 3.32c.12.22.37.29.59.22l2.39-.96c.5.38 1.03.7 1.62.94l.36 2.54c.05.24.24.41.48.41h3.84c.24 0 .44-.17.47-.41l.36-2.54c.59-.24 1.13-.56 1.62-.94l2.39.96c.22.08.47 0 .59-.22l1.92-3.32c.12-.22.07-.47-.12-.61l-2.01-1.58zM12 15.6c-1.98 0-3.6-1.62-3.6-3.6s1.62-3.6 3.6-3.6 3.6 1.62 3.6 3.6-1.62 3.6-3.6 3.6z";
    pub const FAV: &str = "M12 21.35l-1.45-1.32C5.4 15.36 2 12.28 2 8.5 2 5.42 4.42 3 7.5 3c1.74 0 3.41.81 4.5 2.09C13.09 3.81 14.76 3 16.5 3 19.58 3 22 5.42 22 8.5c0 3.78-3.4 6.86-8.55 11.54L12 21.35z";
    pub const FAV_O: &str = "M16.5 3c-1.74 0-3.41.81-4.5 2.09C10.91 3.81 9.24 3 7.5 3 4.42 3 2 5.42 2 8.5c0 3.78 3.4 6.86 8.55 11.54L12 21.35l1.45-1.32C18.6 15.36 22 12.28 22 8.5 22 5.42 19.58 3 16.5 3zm-4.4 15.55l-.1.1-.1-.1C7.14 14.24 4 11.39 4 8.5 4 6.5 5.5 5 7.5 5c1.54 0 3.04.99 3.57 2.36h1.87C13.46 5.99 14.96 5 16.5 5c2 0 3.5 1.5 3.5 3.5 0 2.89-3.14 5.74-7.9 10.05z";
    pub const SHUFFLE: &str = "M10.59 9.17L5.41 4 4 5.41l5.17 5.17 1.42-1.41zM14.5 4l2.04 2.04L4 18.59 5.41 20 17.96 7.46 20 9.5V4h-5.5zm.33 9.41l-1.41 1.41 3.13 3.13L14.5 20H20v-5.5l-2.04 2.04-3.13-3.13z";
    pub const REPEAT: &str = "M7 7h10v3l4-4-4-4v3H5v6h2V7zm10 10H7v-3l-4 4 4 4v-3h12v-6h-2v4z";
    pub const REPEAT_ONE: &str = "M7 7h10v3l4-4-4-4v3H5v6h2V7zm10 10H7v-3l-4 4 4 4v-3h12v-6h-2v4zm-4-2V9h-1l-2 1v1h1.5v4H13z";
    pub const BACK: &str = "M19 11H7.83l4.88-4.88c.39-.39.39-1.03 0-1.42-.39-.39-1.02-.39-1.41 0l-6.59 6.59c-.39.39-.39 1.02 0 1.41l6.59 6.59c.39.39 1.02.39 1.41 0 .39-.39.39-1.02 0-1.41L7.83 13H19c.55 0 1-.45 1-1s-.45-1-1-1z";
    pub const DOWN: &str = "M8.12 9.29L12 13.17l3.88-3.88c.39-.39 1.02-.39 1.41 0 .39.39.39 1.02 0 1.41l-4.59 4.59c-.39.39-1.02.39-1.41 0L6.7 10.7c-.39-.39-.39-1.02 0-1.41.39-.38 1.03-.39 1.42 0z";
    pub const QUEUE: &str = "M15 6H3v2h12V6zm0 4H3v2h12v-2zM3 16h8v-2H3v2zM17 6v8.18c-.31-.11-.65-.18-1-.18-1.66 0-3 1.34-3 3s1.34 3 3 3 3-1.34 3-3V8h3V6h-5z";
    pub const LYRICS: &str = "M14 17H4v2h10v-2zm6-8H4v2h16V9zM4 15h16v-2H4v2zM4 5v2h16V5H4z";
    pub const EXPLORE: &str = "M12 10.9c-.61 0-1.1.49-1.1 1.1s.49 1.1 1.1 1.1c.61 0 1.1-.49 1.1-1.1s-.49-1.1-1.1-1.1zM12 2C6.48 2 2 6.48 2 12s4.48 10 10 10 10-4.48 10-10S17.52 2 12 2zm2.19 12.19L6 18l3.81-8.19L18 6l-3.81 8.19z";
    pub const CLOSE: &str = "M18.3 5.71c-.39-.39-1.02-.39-1.41 0L12 10.59 7.11 5.7c-.39-.39-1.02-.39-1.41 0-.39.39-.39 1.02 0 1.41L10.59 12 5.7 16.89c-.39.39-.39 1.02 0 1.41.39.39 1.02.39 1.41 0L12 13.41l4.89 4.89c.39.39 1.02.39 1.41 0 .39-.39.39-1.02 0-1.41L13.41 12l4.89-4.89c.38-.38.38-1.02 0-1.4z";
    pub const CHECK: &str = "M9 16.17L5.53 12.7c-.39-.39-1.02-.39-1.41 0-.39.39-.39 1.02 0 1.41l4.18 4.18c.39.39 1.02.39 1.41 0L20.29 7.71c.39-.39.39-1.02 0-1.41-.39-.39-1.02-.39-1.41 0L9 16.17z";
    pub const EQUALIZER: &str = "M10 20h4V4h-4v16zm-6 0h4v-8H4v8zM16 9v11h4V9h-4z";
    pub const SPEAKER: &str = "M17 2H7c-1.1 0-2 .9-2 2v16c0 1.1.9 1.99 2 1.99L17 22c1.1 0 2-.9 2-2V4c0-1.1-.9-2-2-2zm-5 2c1.1 0 2 .9 2 2s-.89 2-2 2c-1.1 0-2-.9-2-2s.9-2 2-2zm0 16c-2.76 0-5-2.24-5-5s2.24-5 5-5 5 2.24 5 5-2.24 5-5 5zm0-8c-1.66 0-3 1.34-3 3s1.34 3 3 3 3-1.34 3-3-1.34-3-3-3z";
    pub const HEADPHONES: &str = "M12 3a9 9 0 0 0-9 9v7c0 1.1.9 2 2 2h4v-8H5v-1c0-3.87 3.13-7 7-7s7 3.13 7 7v1h-4v8h4c1.1 0 2-.9 2-2v-7a9 9 0 0 0-9-9z";
    pub const VOLUME_UP: &str = "M3 9v6h4l5 5V4L7 9H3zm13.5 3c0-1.77-1.02-3.29-2.5-4.03v8.05c1.48-.73 2.5-2.25 2.5-4.02zM14 3.23v2.06c2.89.86 5 3.54 5 6.71s-2.11 5.85-5 6.71v2.06c4.01-.91 7-4.49 7-8.77s-2.99-7.86-7-8.77z";
    pub const VOLUME_MUTE: &str = "M16.5 12c0-1.77-1.02-3.29-2.5-4.03v2.21l2.45 2.45c.03-.2.05-.41.05-.63zm2.5 0c0 .94-.2 1.82-.54 2.64l1.51 1.51C20.63 14.91 21 13.5 21 12c0-4.28-2.99-7.86-7-8.77v2.06c2.89.86 5 3.54 5 6.71zM4.27 3L3 4.27 7.73 9H3v6h4l5 5v-6.73l4.25 4.25c-.67.52-1.42.93-2.25 1.18v2.06c1.38-.31 2.63-.95 3.69-1.81L19.73 21 21 19.73l-9-9L4.27 3zM12 4L9.91 6.09 12 8.18V4z";
    pub const DOUBLE_NOTE: &str = "M20 3l-11 2v10.55c-.59-.34-1.27-.55-2-.55-2.21 0-4 1.79-4 4s1.79 4 4 4 4-1.79 4-4V9l7-1.27v5.82c-.59-.34-1.27-.55-2-.55-2.21 0-4 1.79-4 4s1.79 4 4 4 4-1.79 4-4V3z";
    pub const NOTE: &str = "M12 5v8.55c-.94-.54-2.1-.75-3.33-.32-1.34.48-2.37 1.67-2.61 3.07-.46 2.74 1.86 5.08 4.59 4.65 1.96-.31 3.35-2.11 3.35-4.1V7h2c1.1 0 2-.9 2-2s-.9-2-2-2h-2c-1.1 0-2 .9-2 2z";
    pub const PALETTE: &str = "M12 3c-4.97 0-9 4.03-9 9s4.03 9 9 9c.83 0 1.5-.67 1.5-1.5 0-.39-.15-.74-.39-1.01-.23-.26-.38-.61-.38-.99 0-.83.67-1.5 1.5-1.5H16c2.76 0 5-2.24 5-5 0-4.42-4.03-8-9-8z";
    pub const ACCOUNT: &str = "M12 2C6.48 2 2 6.48 2 12s4.48 10 10 10 10-4.48 10-10S17.52 2 12 2zm0 4c1.93 0 3.5 1.57 3.5 3.5S13.93 13 12 13s-3.5-1.57-3.5-3.5S10.07 6 12 6zm0 14c-2.03 0-4.43-.82-6.14-2.88C7.55 15.8 9.68 15 12 15s4.45.8 6.14 2.12C16.43 19.18 14.03 20 12 20z";
    pub const DISCORD: &str = "M20.32 4.37a19.8 19.8 0 0 0-4.89-1.52.07.07 0 0 0-.08.04c-.21.38-.44.87-.61 1.25a18.27 18.27 0 0 0-5.49 0 12.64 12.64 0 0 0-.62-1.25.08.08 0 0 0-.08-.04 19.74 19.74 0 0 0-4.88 1.52.07.07 0 0 0-.03.03C.53 9.05-.32 13.58.1 18.06a.08.08 0 0 0 .03.06 19.9 19.9 0 0 0 5.99 3.03.08.08 0 0 0 .08-.03c.46-.63.87-1.3 1.23-1.99a.08.08 0 0 0-.04-.11 13.1 13.1 0 0 1-1.87-.89.08.08 0 0 1-.01-.13c.13-.09.25-.19.37-.29a.07.07 0 0 1 .08-.01c3.93 1.79 8.18 1.79 12.06 0a.07.07 0 0 1 .08.01c.12.1.25.2.37.29a.08.08 0 0 1-.01.13c-.6.35-1.22.65-1.87.89a.08.08 0 0 0-.04.11c.36.7.78 1.36 1.23 1.99a.08.08 0 0 0 .08.03 19.84 19.84 0 0 0 6-3.03.08.08 0 0 0 .03-.05c.5-5.18-.84-9.67-3.55-13.66a.06.06 0 0 0-.03-.03z";
    pub const INFO: &str = "M12 2C6.48 2 2 6.48 2 12s4.48 10 10 10 10-4.48 10-10S17.52 2 12 2zm1 15h-2v-6h2v6zm0-8h-2V7h2v2z";
    pub const REFRESH: &str = "M17.65 6.35C16.2 4.9 14.21 4 12 4c-4.42 0-7.99 3.58-7.99 8s3.57 8 7.99 8c3.73 0 6.84-2.55 7.73-6h-2.08c-.82 2.33-3.04 4-5.65 4-3.31 0-6-2.69-6-6s2.69-6 6-6c1.66 0 3.14.69 4.22 1.78L13 11h7V4l-2.35 2.35z";
    pub const FOLDER: &str = "M10 4H4c-1.1 0-1.99.9-1.99 2L2 18c0 1.1.9 2 2 2h16c1.1 0 2-.9 2-2V8c0-1.1-.9-2-2-2h-8l-2-2z";
    pub const CLOUD: &str = "M19.35 10.04A7.49 7.49 0 0 0 12 4C9.11 4 6.6 5.64 5.35 8.04A5.994 5.994 0 0 0 0 14c0 3.31 2.69 6 6 6h13c2.76 0 5-2.24 5-5 0-2.64-2.05-4.78-4.65-4.96z";
    pub const SPARKLE: &str = "M19 9l1.25-2.75L23 5l-2.75-1.25L19 1l-1.25 2.75L15 5l2.75 1.25L19 9zm-7.5.5L9 4 6.5 9.5 1 12l5.5 2.5L9 20l2.5-5.5L17 12l-5.5-2.5z";
    pub const WARNING: &str = "M4.47 21h15.06c1.54 0 2.5-1.67 1.73-3L13.73 4.99c-.77-1.33-2.69-1.33-3.46 0L2.74 18c-.77 1.33.19 3 1.73 3zM12 14c-.55 0-1-.45-1-1v-2c0-.55.45-1 1-1s1 .45 1 1v2c0 .55-.45 1-1 1zm1 4h-2v-2h2v2z";
    pub const PLAYLIST_ADD: &str = "M14 10H3v2h11v-2zm0-4H3v2h11V6zm4 8v-4h-2v4h-4v2h4v4h2v-4h4v-2h-4zM3 16h7v-2H3v2z";
    #[allow(dead_code)]
    pub const MORE: &str = "M12 8c1.1 0 2-.9 2-2s-.9-2-2-2-2 .9-2 2 .9 2 2 2zm0 2c-1.1 0-2 .9-2 2s.9 2 2 2 2-.9 2-2-.9-2-2-2zm0 6c-1.1 0-2 .9-2 2s.9 2 2 2 2-.9 2-2-.9-2-2-2z";
    pub const ROTATE: &str = "M16.48 2.52c3.27 1.55 5.61 4.72 5.97 8.48h1.5C23.44 4.84 18.29 0 12 0l-.66.03 3.81 3.81 1.33-1.32zm-6.25-.77c-.59-.59-1.54-.59-2.12 0L1.75 8.11c-.59.59-.59 1.54 0 2.12l12.02 12.02c.59.59 1.54.59 2.12 0l6.36-6.36c.59-.59.59-1.54 0-2.12L10.23 1.75z";
    pub const OPEN_IN_NEW: &str = "M18 19H6c-.55 0-1-.45-1-1V6c0-.55.45-1 1-1h5c.55 0 1-.45 1-1s-.45-1-1-1H5c-1.11 0-2 .9-2 2v14c0 1.1.9 2 2 2h14c1.1 0 2-.9 2-2v-6c0-.55-.45-1-1-1s-1 .45-1 1v5c0 .55-.45 1-1 1zM14 4c0 .55.45 1 1 1h2.59l-9.13 9.13c-.39.39-.39 1.02 0 1.41.39.39 1.02.39 1.41 0L19 6.41V9c0 .55.45 1 1 1s1-.45 1-1V4c0-.55-.45-1-1-1h-5c-.55 0-1 .45-1 1z";
    pub const MINIMIZE: &str = "M5 11h14v2H5z";
    pub const MAXIMIZE: &str = "M5 5h14v14H5V5zm2 2v10h10V7H7z";
    pub const CHEVRON_RIGHT: &str = "M9.29 6.71a.996.996 0 0 0 0 1.41L13.17 12l-3.88 3.88a.996.996 0 1 0 1.41 1.41l4.59-4.59a.996.996 0 0 0 0-1.41L10.7 6.7c-.38-.38-1.02-.38-1.41.01z";
    pub const HISTORY: &str = "M13 3a9 9 0 0 0-9 9H1l3.89 3.89.07.14L9 12H6c0-3.87 3.13-7 7-7s7 3.13 7 7-3.13 7-7 7c-1.93 0-3.68-.79-4.94-2.06l-1.42 1.42A8.954 8.954 0 0 0 13 21a9 9 0 0 0 0-18zm-1 5v5l4.28 2.54.72-1.21-3.5-2.08V8H12z";
    pub const FULLSCREEN: &str = "M7 14H5v5h5v-2H7v-3zm-2-4h2V7h3V5H5v5zm12 7h-3v2h5v-5h-2v3zM14 5v2h3v3h2V5h-5z";
    pub const ADD: &str = "M19 13h-6v6h-2v-6H5v-2h6V5h2v6h6v2z";
    pub const PLAY_NEXT: &str = "M3 10h11v2H3v-2zm0-4h11v2H3V6zm0 8h7v2H3v-2zm13-1v8l6-4-6-4z";
    #[allow(dead_code)]
    pub const SHARE: &str = "M18 16.08c-.76 0-1.44.3-1.96.77L8.91 12.7c.05-.23.09-.46.09-.7s-.04-.47-.09-.7l7.05-4.11c.54.5 1.25.81 2.04.81 1.66 0 3-1.34 3-3s-1.34-3-3-3-3 1.34-3 3c0 .24.04.47.09.7L8.04 9.81C7.5 9.31 6.79 9 6 9c-1.66 0-3 1.34-3 3s1.34 3 3 3c.79 0 1.5-.31 2.04-.81l7.12 4.16c-.05.21-.08.43-.08.65 0 1.61 1.31 2.92 2.92 2.92s2.92-1.31 2.92-2.92-1.31-2.92-2.92-2.92z";
    pub const DELETE: &str = "M6 19c0 1.1.9 2 2 2h8c1.1 0 2-.9 2-2V9c0-1.1-.9-2-2-2H8c-1.1 0-2 .9-2 2v10zM18 4h-2.5l-.71-.71c-.18-.18-.44-.29-.7-.29H9.91c-.26 0-.52.11-.7.29L8.5 4H6c-.55 0-1 .45-1 1s.45 1 1 1h12c.55 0 1-.45 1-1s-.45-1-1-1z";

    /// PC Special Monochrome Edition Soniva Brand Icon (black squircle + brushed silver scallop).
    pub const SONIVA_BRAND_SVG: &str = r##"<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 72 72">
        <rect x="0.8" y="0.8" width="70.4" height="70.4" rx="16" fill="#0F0F12" stroke="#2C2C34" stroke-width="1.6"/>
        <g transform="translate(-18.89, -17.72)">
            <path d="M54,30 C57.5,30 59,33.5 62,35 C65,36.5 69,35 71,38 C73,41 71,44.5 72,48 C73,51.5 77,53.5 77,57 C77,60.5 73,62 71.5,65 C70,68 71.5,72 68.5,74 C65.5,76 62,73.5 58.5,74 C55,74.5 53,78 49.5,77.5 C46,77 45,72.5 42,70.5 C39,68.5 35,69 33.5,65.5 C32,62 35.5,59.5 35.5,56 C35.5,52.5 31.5,49.5 33,46 C34.5,42.5 38.5,42.5 40.5,39.5 C42.5,36.5 42,32.5 45.5,31 C49,29.5 50.5,30 54,30 Z" fill="#D0D0D8"/>
            <path d="M49,44 L49,66 C49,67.5 50.5,68.3 52,67.5 L66.5,56.6 C67.6,55.8 67.6,54.2 66.5,53.4 L52,42.5 C50.5,41.7 49,42.5 49,44 Z" fill="#0F0F12"/>
        </g>
    </svg>"##;

    pub fn handle(path: &str) -> svg::Handle {
        let doc = format!(
            r#"<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 24 24"><path fill="white" d="{path}"/></svg>"#
        );
        svg::Handle::from_memory(doc.into_bytes())
    }

    pub fn brand_handle() -> svg::Handle {
        svg::Handle::from_memory(SONIVA_BRAND_SVG.as_bytes().to_vec())
    }
}
