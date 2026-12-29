//! Clean, focused Material 3 Expressive Design System & GPU Canvas Primitives:
//! - Embedded `Geist`, `Geist Mono`, and `GenZenGothic Kai` (hidden Subeana lyrics Easter egg font!)
//! - `MaterialScheme`: Lerpable HCT Material 3 Expressive color tokens from `:core`
//! - Blurred artwork backdrop generator, Material Wavy Seekbar + Separated Waveform,
//!   144Hz Audio Spectrum, 3D Cylindrical Drum Odometer, Material Switch, Speed Dial Dice,
//!   10-Band Interactive Graphic EQ, and Live Material Dual Preview.

use crate::model::{PrefsData, SchemeArgb};
use iced::font::{Family, Weight};
use iced::mouse;
use iced::widget::canvas::{self, Canvas, Frame, Geometry, Path, Stroke, Text as CanvasText};
use iced::widget::image::Handle as ImgHandle;
use iced::widget::svg;
use iced::{
    Background, Color, Element, Font, Gradient, Length, Point, Rectangle, Renderer, Size, Theme,
    alignment, gradient,
};
use image::RgbaImage;
use std::f32::consts::PI;

pub const FONT_GEIST_REGULAR: &[u8] = include_bytes!("../../../app/src/main/assets/fonts/Geist-Regular.ttf");
pub const FONT_GEIST_SEMIBOLD: &[u8] = include_bytes!("../../../app/src/main/assets/fonts/Geist-SemiBold.ttf");
pub const FONT_GEIST_MONO: &[u8] = include_bytes!("../../../app/src/main/assets/fonts/GeistMono-Regular.ttf");
pub const FONT_GENZEN: &[u8] = include_bytes!("../../../app/src/main/assets/fonts/GenZenGothicKai.ttf");

pub const AMBER_WARN: Color = Color::from_rgb(1.0, 0.757, 0.271);

pub const FONT_SANS: Font = Font { family: Family::Name("Geist"), weight: Weight::Normal, ..Font::DEFAULT };
pub const FONT_SANS_BOLD: Font = Font { family: Family::Name("Geist"), weight: Weight::Semibold, ..Font::DEFAULT };
pub const FONT_MONO: Font = Font { family: Family::Name("Geist Mono"), weight: Weight::Normal, ..Font::DEFAULT };
/// Hidden Subeana ("全て歌詞の所為です。") lyrics typography font — exact TTF family `'GenZenGothic Kai'`!
pub const FONT_SUBEANA: Font = Font { family: Family::Name("GenZenGothic Kai"), weight: Weight::Normal, ..Font::DEFAULT };

pub fn argb_to_color(argb: i32) -> Color {
    let u = argb as u32;
    Color::from_rgba(
        ((u >> 16) & 0xFF) as f32 / 255.0,
        ((u >> 8) & 0xFF) as f32 / 255.0,
        (u & 0xFF) as f32 / 255.0,
        ((u >> 24) & 0xFF) as f32 / 255.0,
    )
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

/// Material 3 frosted surface gradient (no slow backdrop FBO readback).
pub fn frosted_bg(fill: Color, dark: bool, blur: bool) -> Background {
    if !blur {
        return Background::Color(Color { a: 1.0, ..fill });
    }
    let eff_a = (fill.a * 0.80).clamp(0.68, 0.90);
    let sheen = if dark { 0.08 } else { 0.30 };
    let top = Color { a: eff_a, ..lerp_color(fill, Color::WHITE, sheen) };
    let mid = Color { a: (eff_a + 0.04).min(0.93), ..fill };
    let bot = Color { a: (eff_a + 0.08).min(0.95), ..fill };
    Background::Gradient(Gradient::Linear(
        gradient::Linear::new(PI).add_stop(0.0, top).add_stop(0.38, mid).add_stop(1.0, bot),
    ))
}

#[derive(Debug, Clone, Copy)]
pub struct MaterialScheme {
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
    pub error: Color,
    pub on_error: Color,
}

impl From<&SchemeArgb> for MaterialScheme {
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
            error: argb_to_color(s.error),
            on_error: argb_to_color(s.onError),
        }
    }
}

impl MaterialScheme {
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
            error: lerp_color(a.error, b.error, tc),
            on_error: lerp_color(a.on_error, b.on_error, tc),
        }
    }

    pub fn approx_eq(&self, o: &Self) -> bool {
        self.dark == o.dark
            && (self.surface.r - o.surface.r).abs() < 0.002
            && (self.surface.g - o.surface.g).abs() < 0.002
            && (self.surface.b - o.surface.b).abs() < 0.002
            && (self.primary.r - o.primary.r).abs() < 0.002
            && (self.primary.g - o.primary.g).abs() < 0.002
            && (self.primary.b - o.primary.b).abs() < 0.002
    }

    /// Material 3 Expressive tinted floating dock surface (`lerp(surfaceHigh, primaryContainer, 0.24 / 0.14)`).
    pub fn dock_fill(&self, is_playbar: bool) -> Color {
        let mix = if is_playbar {
            if self.dark { 0.30 } else { 0.18 }
        } else if self.dark {
            0.22
        } else {
            0.14
        };
        lerp_color(self.surface_high, self.primary_container, mix)
    }
}

/// Seasonal Home shelf gradient matching `:core` `SeasonStyle`.
pub struct SeasonVisual {
    pub tag: &'static str,
    pub bg_start: Color,
    pub bg_end: Color,
    pub accent: Color,
}

pub fn detect_season_visual(title: &str, dark: bool) -> Option<SeasonVisual> {
    let low = title.to_lowercase();
    if low.contains("winter") || title.contains('冬') || title.contains("クリスマス") || title.contains('雪') {
        Some(if dark {
            SeasonVisual { tag: "WINTER", bg_start: Color::from_rgb8(0x13, 0x22, 0x38), bg_end: Color::from_rgb8(0x1D, 0x33, 0x52), accent: Color::from_rgb8(0x90, 0xCA, 0xF9) }
        } else {
            SeasonVisual { tag: "WINTER", bg_start: Color::from_rgb8(0xE3, 0xF2, 0xFD), bg_end: Color::from_rgb8(0xD2, 0xE7, 0xFA), accent: Color::from_rgb8(0x15, 0x65, 0xC0) }
        })
    } else if low.contains("spring") || title.contains('春') || title.contains('桜') || title.contains("卒業") {
        Some(if dark {
            SeasonVisual { tag: "SPRING", bg_start: Color::from_rgb8(0x2D, 0x19, 0x24), bg_end: Color::from_rgb8(0x42, 0x22, 0x34), accent: Color::from_rgb8(0xF4, 0x8F, 0xB1) }
        } else {
            SeasonVisual { tag: "SPRING", bg_start: Color::from_rgb8(0xFC, 0xE4, 0xEC), bg_end: Color::from_rgb8(0xF8, 0xD3, 0xE0), accent: Color::from_rgb8(0xAD, 0x14, 0x57) }
        })
    } else if low.contains("summer") || title.contains('夏') || title.contains('海') || title.contains("花火") {
        Some(if dark {
            SeasonVisual { tag: "SUMMER", bg_start: Color::from_rgb8(0x0E, 0x2C, 0x36), bg_end: Color::from_rgb8(0x17, 0x45, 0x52), accent: Color::from_rgb8(0x4D, 0xD0, 0xE1) }
        } else {
            SeasonVisual { tag: "SUMMER", bg_start: Color::from_rgb8(0xE0, 0xF7, 0xFA), bg_end: Color::from_rgb8(0xC8, 0xEE, 0xF5), accent: Color::from_rgb8(0x00, 0x69, 0x78) }
        })
    } else if low.contains("autumn") || low.contains("fall") || title.contains('秋') || title.contains("紅葉") {
        Some(if dark {
            SeasonVisual { tag: "AUTUMN", bg_start: Color::from_rgb8(0x2F, 0x1D, 0x14), bg_end: Color::from_rgb8(0x48, 0x2B, 0x1B), accent: Color::from_rgb8(0xFF, 0xB7, 0x4D) }
        } else {
            SeasonVisual { tag: "AUTUMN", bg_start: Color::from_rgb8(0xFF, 0xF3, 0xE0), bg_end: Color::from_rgb8(0xFC, 0xE2, 0xC2), accent: Color::from_rgb8(0xBF, 0x36, 0x0C) }
        })
    } else {
        None
    }
}

// ============================================================================
// Blurred Material Backdrop Generator (off-thread separable 3-pass box blur)
// ============================================================================

pub fn box_blur_rgba(pixels: &mut [u8], w: usize, h: usize, radius: usize, passes: usize) {
    if w == 0 || h == 0 || radius == 0 || pixels.len() < w * h * 4 {
        return;
    }
    let mut tmp = vec![0u8; w * h * 4];
    let diam = (radius * 2 + 1) as u32;
    for _ in 0..passes {
        for y in 0..h {
            let row = y * w * 4;
            let (mut sr, mut sg, mut sb, mut sa) = (0u32, 0u32, 0u32, 0u32);
            for dx in -(radius as isize)..=(radius as isize) {
                let cx = dx.clamp(0, (w - 1) as isize) as usize;
                let idx = row + cx * 4;
                sr += pixels[idx] as u32;
                sg += pixels[idx + 1] as u32;
                sb += pixels[idx + 2] as u32;
                sa += pixels[idx + 3] as u32;
            }
            for x in 0..w {
                let dst = row + x * 4;
                tmp[dst] = (sr / diam) as u8;
                tmp[dst + 1] = (sg / diam) as u8;
                tmp[dst + 2] = (sb / diam) as u8;
                tmp[dst + 3] = (sa / diam) as u8;
                let rem = (x as isize - radius as isize).clamp(0, (w - 1) as isize) as usize;
                let add = (x as isize + radius as isize + 1).clamp(0, (w - 1) as isize) as usize;
                let ri = row + rem * 4;
                let ai = row + add * 4;
                sr = sr + pixels[ai] as u32 - pixels[ri] as u32;
                sg = sg + pixels[ai + 1] as u32 - pixels[ri + 1] as u32;
                sb = sb + pixels[ai + 2] as u32 - pixels[ri + 2] as u32;
                sa = sa + pixels[ai + 3] as u32 - pixels[ri + 3] as u32;
            }
        }
        for x in 0..w {
            let (mut sr, mut sg, mut sb, mut sa) = (0u32, 0u32, 0u32, 0u32);
            for dy in -(radius as isize)..=(radius as isize) {
                let cy = dy.clamp(0, (h - 1) as isize) as usize;
                let idx = (cy * w + x) * 4;
                sr += tmp[idx] as u32;
                sg += tmp[idx + 1] as u32;
                sb += tmp[idx + 2] as u32;
                sa += tmp[idx + 3] as u32;
            }
            for y in 0..h {
                let dst = (y * w + x) * 4;
                pixels[dst] = (sr / diam) as u8;
                pixels[dst + 1] = (sg / diam) as u8;
                pixels[dst + 2] = (sb / diam) as u8;
                pixels[dst + 3] = (sa / diam) as u8;
                let rem = (y as isize - radius as isize).clamp(0, (h - 1) as isize) as usize;
                let add = (y as isize + radius as isize + 1).clamp(0, (h - 1) as isize) as usize;
                let ri = (rem * w + x) * 4;
                let ai = (add * w + x) * 4;
                sr = sr + tmp[ai] as u32 - tmp[ri] as u32;
                sg = sg + tmp[ai + 1] as u32 - tmp[ri + 1] as u32;
                sb = sb + tmp[ai + 2] as u32 - tmp[ri + 2] as u32;
                sa = sa + tmp[ai + 3] as u32 - tmp[ri + 3] as u32;
            }
        }
    }
}

pub fn make_blurred_backdrop_handle(src: &RgbaImage) -> ImgHandle {
    let small = image::imageops::resize(src, 96, 96, image::imageops::FilterType::Triangle);
    let mut raw = small.into_raw();
    box_blur_rgba(&mut raw, 96, 96, 8, 3);
    ImgHandle::from_rgba(96, 96, raw)
}

// ============================================================================
// Material 3 Expressive Wavy Seekbar + Separated Loudness Waveform
// ============================================================================

pub struct MaterialSeekbar<'a, M> {
    pub progress: f32,
    pub buffered: f32,
    pub playing: bool,
    pub wave_phase: f32,
    pub show_waveform: bool,
    pub waveform_pos: i32,
    pub peaks: Option<&'a [f32]>,
    pub cs: MaterialScheme,
    pub on_scrub: Box<dyn Fn(f32, bool) -> M + 'a>,
}

#[derive(Default)]
pub struct SeekbarState {
    dragging: bool,
    hovered: bool,
}

impl<'a, M: Clone + 'static> canvas::Program<M> for MaterialSeekbar<'a, M> {
    type State = SeekbarState;

    fn update(&self, st: &mut SeekbarState, event: &canvas::Event, bounds: Rectangle, cursor: mouse::Cursor) -> Option<canvas::Action<M>> {
        let over = cursor.is_over(bounds);
        st.hovered = over;
        let pad_x = 8.0_f32;
        let frac_at = |p: Point| ((p.x - pad_x) / (bounds.width - pad_x * 2.0).max(1.0)).clamp(0.0, 1.0);
        match event {
            canvas::Event::Mouse(mouse::Event::ButtonPressed(mouse::Button::Left)) if over => {
                if let Some(p) = cursor.position_in(bounds) {
                    st.dragging = true;
                    return Some(canvas::Action::publish((self.on_scrub)(frac_at(p), false)).and_capture());
                }
            }
            canvas::Event::Mouse(mouse::Event::CursorMoved { .. }) if st.dragging => {
                if let Some(p) = cursor.position_in(bounds) {
                    return Some(canvas::Action::publish((self.on_scrub)(frac_at(p), false)).and_capture());
                }
            }
            canvas::Event::Mouse(mouse::Event::ButtonReleased(mouse::Button::Left)) if st.dragging => {
                st.dragging = false;
                let f = cursor.position_in(bounds).map(frac_at).unwrap_or(self.progress);
                return Some(canvas::Action::publish((self.on_scrub)(f, true)).and_capture());
            }
            _ => {}
        }
        None
    }

    fn mouse_interaction(&self, st: &SeekbarState, bounds: Rectangle, cursor: mouse::Cursor) -> mouse::Interaction {
        if st.dragging { mouse::Interaction::Grabbing } else if cursor.is_over(bounds) { mouse::Interaction::Pointer } else { mouse::Interaction::None }
    }

    fn draw(&self, st: &SeekbarState, renderer: &Renderer, _t: &Theme, bounds: Rectangle, _c: mouse::Cursor) -> Vec<Geometry> {
        let mut frame = Frame::new(renderer, bounds.size());
        let w = bounds.width;
        let h = bounds.height;
        let pad_x = 8.0_f32;
        let left = pad_x;
        let right = (w - pad_x).max(left + 8.0);
        let span = right - left;
        let p = self.progress.clamp(0.0, 1.0);
        let thumb_x = left + span * p;

        if self.show_waveform {
            if let Some(peaks) = self.peaks {
                if !peaks.is_empty() {
                    draw_material_waveform(&mut frame, left, right, 2.0, h - 2.0, p, self.buffered, peaks, self.waveform_pos, self.cs);
                    // Vertical pill thumb
                    let tw = if st.dragging { 2.4 } else { 3.6 };
                    let th = if st.dragging { h * 0.72 } else { h * 0.56 };
                    frame.fill(
                        &Path::rounded_rectangle(Point::new(thumb_x - tw * 0.5, (h - th) * 0.5), Size::new(tw, th), (tw * 0.5).into()),
                        self.cs.primary,
                    );
                    return vec![frame.into_geometry()];
                }
            }
        }

        // Material 3 Expressive Wavy Seekbar (`4px` track, `6px` thumb gap, `3px` sine wave while playing, `4×22..28px` vertical pill thumb)
        let cy = h * 0.5;
        let gap = 6.0_f32;
        let active_end = (thumb_x - gap).max(left);
        let inactive_start = (thumb_x + gap).min(right);
        let track_col = with_alpha(self.cs.on_surface, if self.cs.dark { 0.18 } else { 0.14 });

        if inactive_start < right {
            frame.stroke(
                &Path::line(Point::new(inactive_start, cy), Point::new(right, cy)),
                Stroke::default().with_width(4.0).with_color(track_col).with_line_cap(canvas::LineCap::Round),
            );
            let buf_x = left + span * self.buffered.clamp(p, 1.0);
            if buf_x > inactive_start {
                frame.stroke(
                    &Path::line(Point::new(inactive_start, cy), Point::new(buf_x, cy)),
                    Stroke::default().with_width(4.0).with_color(with_alpha(self.cs.primary, 0.30)).with_line_cap(canvas::LineCap::Round),
                );
            }
        }

        // Active wavy or flat stroke
        if active_end > left + 1.0 {
            let amp = if self.playing && !st.dragging { 3.0_f32 } else { 0.0 };
            let wave_path = Path::new(|b| {
                let steps = ((active_end - left) / 3.0).ceil().max(4.0) as usize;
                for i in 0..=steps {
                    let t = i as f32 / steps as f32;
                    let x = left + (active_end - left) * t;
                    let env = ((x - left) / 14.0).min((active_end - x) / 14.0).clamp(0.0, 1.0);
                    let y = cy + ((x / 36.0) * PI * 2.0 - self.wave_phase).sin() * amp * env;
                    if i == 0 { b.move_to(Point::new(x, y)); } else { b.line_to(Point::new(x, y)); }
                }
            });
            frame.stroke(
                &wave_path,
                Stroke::default().with_width(4.0).with_color(self.cs.primary).with_line_cap(canvas::LineCap::Round),
            );
        }

        // End stop dot
        frame.fill(&Path::circle(Point::new(right, cy), 2.0), with_alpha(self.cs.primary, 0.55));

        // Vertical M3E pill thumb
        let tw = if st.dragging { 2.4 } else { 4.0 };
        let th = if st.dragging { 28.0 } else if st.hovered { 26.0 } else { 22.0 };
        frame.fill(
            &Path::rounded_rectangle(Point::new(thumb_x - tw * 0.5, cy - th * 0.5), Size::new(tw, th), (tw * 0.5).into()),
            self.cs.primary,
        );
        vec![frame.into_geometry()]
    }
}

/// Mobile-parity separated loudness waveform (positive center gap around baseline `cy`).
pub fn draw_material_waveform(
    frame: &mut Frame,
    left: f32,
    right: f32,
    top: f32,
    bottom: f32,
    progress: f32,
    buffered: f32,
    peaks: &[f32],
    pos_mode: i32,
    cs: MaterialScheme,
) {
    let w = (right - left).max(16.0);
    let cy_frac = match pos_mode { 1 => 0.80, 2 => 0.20, _ => 0.59 };
    let cy = top + (bottom - top) * cy_frac;
    let gap = 2.1_f32;
    let step = 5.0_f32;
    let count = ((w / step) as usize).clamp(16, 180);
    let bar_w = (step * 0.60).clamp(2.0, 3.6);
    let r = bar_w * 0.5;
    let up_avail = (cy - top - gap - 1.0).max(2.0);
    let dn_avail = (bottom - cy - gap - 1.0).max(2.0);

    // Center reference hairline
    frame.stroke(
        &Path::line(Point::new(left, cy), Point::new(right, cy)),
        Stroke::default().with_width(1.6).with_color(with_alpha(cs.on_surface, 0.16)),
    );

    let unplayed = with_alpha(cs.on_surface, 0.24);
    let buf_col = lerp_color(unplayed, cs.primary, 0.28);

    for i in 0..count {
        let f = (i as f32 + 0.5) / count as f32;
        let x = left + f * w - bar_w * 0.5;
        let pi = ((f * peaks.len() as f32) as usize).min(peaks.len() - 1);
        let amp = peaks[pi].clamp(0.06, 1.0);
        let col = if f <= progress { cs.primary } else if f <= buffered { buf_col } else { unplayed };

        if pos_mode != 2 {
            let bh = (amp * up_avail).max(2.0);
            frame.fill(&Path::rounded_rectangle(Point::new(x, cy - gap - bh), Size::new(bar_w, bh), r.into()), col);
        }
        if pos_mode != 1 {
            let scale = if pos_mode == 0 { 0.56 } else { 1.0 };
            let bh = (amp * dn_avail * scale).max(2.0);
            let lc = if pos_mode == 0 { with_alpha(col, col.a * 0.55) } else { col };
            frame.fill(&Path::rounded_rectangle(Point::new(x, cy + gap), Size::new(bar_w, bh), r.into()), lc);
        }
    }
}

// ============================================================================
// Live 144 Hz Material Audio Spectrum (3-frame motion trails)
// ============================================================================

pub struct MaterialSpectrum<'a> {
    pub live: &'a [f32],
    pub t1: &'a [f32],
    pub t2: &'a [f32],
    pub t3: &'a [f32],
    pub color: Color,
    pub motion_blur: bool,
    pub opacity_pct: i32,
}

impl<'a, M> canvas::Program<M> for MaterialSpectrum<'a> {
    type State = ();
    fn draw(&self, _s: &(), renderer: &Renderer, _t: &Theme, bounds: Rectangle, _c: mouse::Cursor) -> Vec<Geometry> {
        let mut frame = Frame::new(renderer, bounds.size());
        let n = self.live.len();
        if n == 0 || bounds.width < 20.0 {
            return vec![frame.into_geometry()];
        }
        let op = (self.opacity_pct as f32 / 100.0).clamp(0.15, 1.0);
        let step = bounds.width / n as f32;
        let bw = (step * 0.66).max(2.0);
        let r = bw * 0.5;
        let max_h = bounds.height * 0.92;

        let draw_pass = |f: &mut Frame, vals: &[f32], alpha: f32| {
            let c = with_alpha(self.color, alpha * op);
            for (i, &v) in vals.iter().enumerate() {
                let bh = (v.clamp(0.0, 1.0) * max_h).max(2.0);
                let x = i as f32 * step + (step - bw) * 0.5;
                f.fill(&Path::rounded_rectangle(Point::new(x, bounds.height - bh), Size::new(bw, bh), r.into()), c);
            }
        };

        if self.motion_blur {
            draw_pass(&mut frame, self.t3, 0.14);
            draw_pass(&mut frame, self.t2, 0.24);
            draw_pass(&mut frame, self.t1, 0.36);
        }
        draw_pass(&mut frame, self.live, 0.56);
        vec![frame.into_geometry()]
    }
}

// ============================================================================
// 3D Cylindrical Drum Odometer (BPM + Volume Chip)
// ============================================================================

#[derive(Debug, Clone, Copy)]
pub struct OdometerCol {
    pub lower: char,
    pub upper: char,
    pub frac: f32,
}

pub fn sample_odometer_columns(val: f32) -> Vec<OdometerCol> {
    let v = val.max(0.0);
    let fl = v.floor() as u32;
    let frac = v - fl as f32;
    let next = fl + 1;
    let s0 = fl.to_string();
    let s1 = next.to_string();
    let len = s0.len().max(s1.len());
    let b0: Vec<char> = format!("{s0:>len$}").chars().collect();
    let b1: Vec<char> = format!("{s1:>len$}").chars().collect();
    (0..len)
        .map(|i| {
            let c0 = b0[i];
            let c1 = b1[i];
            OdometerCol { lower: c0, upper: c1, frac: if c0 == c1 { 0.0 } else { frac } }
        })
        .collect()
}

pub struct OdometerCanvas {
    pub display_value: f32,
    pub suffix: String,
    pub font_size: f32,
    pub color: Color,
    pub suffix_color: Color,
}

impl<M> canvas::Program<M> for OdometerCanvas {
    type State = ();
    fn draw(&self, _s: &(), renderer: &Renderer, _t: &Theme, bounds: Rectangle, _c: mouse::Cursor) -> Vec<Geometry> {
        let mut frame = Frame::new(renderer, bounds.size());
        let cols = sample_odometer_columns(self.display_value);
        let char_w = self.font_size * 0.62;
        let cy = bounds.height * 0.5;
        let drum_r = self.font_size * 0.72;
        let mut x = 2.0;

        for c in cols {
            let u = c.frac.clamp(0.0, 1.0);
            if c.lower != ' ' {
                let a = (1.0 - u * u * (3.0 - 2.0 * u)).clamp(0.0, 1.0);
                let dy = -(u * PI * 0.5).sin() * drum_r;
                if a > 0.02 {
                    frame.fill_text(CanvasText {
                        content: c.lower.to_string(),
                        position: Point::new(x + char_w * 0.5, cy + dy),
                        color: with_alpha(self.color, self.color.a * a),
                        size: self.font_size.into(),
                        font: FONT_MONO,
                        align_x: alignment::Horizontal::Center.into(),
                        align_y: alignment::Vertical::Center,
                        ..CanvasText::default()
                    });
                }
            }
            if u > 0.01 && c.upper != ' ' {
                let rem = 1.0 - u;
                let a = (1.0 - rem * rem * (3.0 - 2.0 * rem)).clamp(0.0, 1.0);
                let dy = (rem * PI * 0.5).sin() * drum_r;
                if a > 0.02 {
                    frame.fill_text(CanvasText {
                        content: c.upper.to_string(),
                        position: Point::new(x + char_w * 0.5, cy + dy),
                        color: with_alpha(self.color, self.color.a * a),
                        size: self.font_size.into(),
                        font: FONT_MONO,
                        align_x: alignment::Horizontal::Center.into(),
                        align_y: alignment::Vertical::Center,
                        ..CanvasText::default()
                    });
                }
            }
            x += char_w;
        }
        if !self.suffix.is_empty() {
            frame.fill_text(CanvasText {
                content: self.suffix.clone(),
                position: Point::new(x + 2.0, cy),
                color: self.suffix_color,
                size: (self.font_size * 0.85).into(),
                font: FONT_MONO,
                align_x: alignment::Horizontal::Left.into(),
                align_y: alignment::Vertical::Center,
                ..CanvasText::default()
            });
        }
        vec![frame.into_geometry()]
    }
}

// ============================================================================
// Material 3 Switch, Speed Dial 5-Pip Dice, 10-Band EQ & Live Material Preview
// ============================================================================

pub struct MaterialSwitch {
    pub checked: bool,
    pub cs: MaterialScheme,
}

impl<M> canvas::Program<M> for MaterialSwitch {
    type State = ();
    fn draw(&self, _s: &(), renderer: &Renderer, _t: &Theme, bounds: Rectangle, _c: mouse::Cursor) -> Vec<Geometry> {
        let mut frame = Frame::new(renderer, bounds.size());
        let (w, h) = (bounds.width, bounds.height);
        let track = Path::rounded_rectangle(Point::ORIGIN, bounds.size(), (h * 0.5).into());
        frame.fill(&track, if self.checked { self.cs.primary } else { self.cs.surface_highest });
        if !self.checked {
            frame.stroke(&track, Stroke::default().with_width(2.0).with_color(self.cs.outline));
        }
        let r = if self.checked { 12.0 } else { 8.0 };
        let cx = if self.checked { w - h * 0.5 } else { h * 0.5 };
        frame.fill(&Path::circle(Point::new(cx, h * 0.5), r), if self.checked { self.cs.on_primary } else { self.cs.outline });
        vec![frame.into_geometry()]
    }
}

pub struct SpeedDialDice {
    pub bg: Color,
    pub pip: Color,
}

impl<M> canvas::Program<M> for SpeedDialDice {
    type State = ();
    fn draw(&self, _s: &(), renderer: &Renderer, _t: &Theme, bounds: Rectangle, _c: mouse::Cursor) -> Vec<Geometry> {
        let mut frame = Frame::new(renderer, bounds.size());
        frame.fill(&Path::rounded_rectangle(Point::ORIGIN, bounds.size(), 12.0.into()), self.bg);
        let r = (bounds.width.min(bounds.height) * 0.072).max(3.5);
        for (fx, fy) in [(0.28, 0.28), (0.72, 0.28), (0.50, 0.50), (0.28, 0.72), (0.72, 0.72)] {
            frame.fill(&Path::circle(Point::new(bounds.width * fx, bounds.height * fy), r), self.pip);
        }
        vec![frame.into_geometry()]
    }
}

pub struct GraphicEqCanvas<'a, M> {
    pub bands: [f32; 10],
    pub cs: MaterialScheme,
    pub accent: Color,
    pub enabled: bool,
    pub curve_mode: bool,
    pub on_change: Box<dyn Fn(usize, f32) -> M + 'a>,
}

#[derive(Default)]
pub struct EqState {
    dragging_band: Option<usize>,
}

impl<'a, M: Clone + 'static> canvas::Program<M> for GraphicEqCanvas<'a, M> {
    type State = EqState;

    fn update(&self, st: &mut EqState, event: &canvas::Event, bounds: Rectangle, cursor: mouse::Cursor) -> Option<canvas::Action<M>> {
        let pad_l = 38.0_f32;
        let pad_r = 16.0_f32;
        let pad_v = 18.0_f32;
        let band_at = |x: f32| -> usize {
            let f = ((x - pad_l) / (bounds.width - pad_l - pad_r).max(1.0)).clamp(0.0, 1.0);
            ((f * 9.0).round() as usize).min(9)
        };
        let db_at = |y: f32| -> f32 {
            let f = ((y - pad_v) / (bounds.height - pad_v * 2.0).max(1.0)).clamp(0.0, 1.0);
            let raw = (0.5 - f) * 24.0;
            if raw.abs() < 0.38 { 0.0 } else { (raw * 2.0).round() * 0.5 }
        };
        match event {
            canvas::Event::Mouse(mouse::Event::ButtonPressed(mouse::Button::Left)) if cursor.is_over(bounds) => {
                if let Some(p) = cursor.position_in(bounds) {
                    let b = band_at(p.x);
                    st.dragging_band = Some(b);
                    return Some(canvas::Action::publish((self.on_change)(b, db_at(p.y))).and_capture());
                }
            }
            canvas::Event::Mouse(mouse::Event::CursorMoved { .. }) => {
                if let Some(prev_b) = st.dragging_band {
                    if let Some(p) = cursor.position_in(bounds) {
                        let b = if self.curve_mode { band_at(p.x) } else { prev_b };
                        return Some(canvas::Action::publish((self.on_change)(b, db_at(p.y))).and_capture());
                    }
                }
            }
            canvas::Event::Mouse(mouse::Event::ButtonReleased(mouse::Button::Left)) if st.dragging_band.is_some() => {
                st.dragging_band = None;
                return Some(canvas::Action::capture());
            }
            _ => {}
        }
        None
    }

    fn draw(&self, _s: &EqState, renderer: &Renderer, _t: &Theme, bounds: Rectangle, _c: mouse::Cursor) -> Vec<Geometry> {
        let mut frame = Frame::new(renderer, bounds.size());
        let (pad_l, pad_r, pad_v) = (38.0_f32, 16.0_f32, 18.0_f32);
        let w = (bounds.width - pad_l - pad_r).max(40.0);
        let h = (bounds.height - pad_v * 2.0).max(40.0);
        let mid_y = pad_v + h * 0.5;
        let col = if self.enabled { self.accent } else { with_alpha(self.cs.on_surface_variant, 0.5) };

        for (lbl, frac) in [("+12", 0.0), ("+6", 0.25), ("0dB", 0.5), ("-6", 0.75), ("-12", 1.0)] {
            let y = pad_v + h * frac;
            frame.stroke(
                &Path::line(Point::new(pad_l, y), Point::new(pad_l + w, y)),
                Stroke::default().with_width(if frac == 0.5 { 1.4 } else { 0.8 }).with_color(with_alpha(self.cs.on_surface, if frac == 0.5 { 0.22 } else { 0.08 })),
            );
            frame.fill_text(CanvasText {
                content: lbl.into(),
                position: Point::new(pad_l - 6.0, y),
                color: self.cs.on_surface_variant,
                size: 10.0.into(),
                font: FONT_MONO,
                align_x: alignment::Horizontal::Right.into(),
                align_y: alignment::Vertical::Center,
                ..CanvasText::default()
            });
        }

        let pts: Vec<Point> = (0..10)
            .map(|i| {
                let x = pad_l + (i as f32 / 9.0) * w;
                let y = mid_y - (self.bands[i].clamp(-12.0, 12.0) / 12.0) * (h * 0.5);
                // Vertical fader rail + active fill from 0dB
                frame.stroke(&Path::line(Point::new(x, pad_v), Point::new(x, pad_v + h)), Stroke::default().with_width(3.5).with_color(with_alpha(self.cs.on_surface, 0.10)).with_line_cap(canvas::LineCap::Round));
                frame.stroke(&Path::line(Point::new(x, mid_y), Point::new(x, y)), Stroke::default().with_width(3.5).with_color(with_alpha(col, 0.75)).with_line_cap(canvas::LineCap::Round));
                Point::new(x, y)
            })
            .collect();

        let curve = Path::new(|b| {
            b.move_to(pts[0]);
            for i in 0..9 {
                let mx = (pts[i].x + pts[i + 1].x) * 0.5;
                b.bezier_curve_to(Point::new(mx, pts[i].y), Point::new(mx, pts[i + 1].y), pts[i + 1]);
            }
        });
        let fill = Path::new(|b| {
            b.move_to(Point::new(pts[0].x, mid_y));
            b.line_to(pts[0]);
            for i in 0..9 {
                let mx = (pts[i].x + pts[i + 1].x) * 0.5;
                b.bezier_curve_to(Point::new(mx, pts[i].y), Point::new(mx, pts[i + 1].y), pts[i + 1]);
            }
            b.line_to(Point::new(pts[9].x, mid_y));
            b.close();
        });
        frame.fill(&fill, with_alpha(col, 0.14));
        frame.stroke(&curve, Stroke::default().with_width(2.5).with_color(col).with_line_cap(canvas::LineCap::Round));
        for pt in pts {
            frame.fill(&Path::circle(pt, 7.5), with_alpha(col, 0.22));
            frame.fill(&Path::rounded_rectangle(Point::new(pt.x - 9.0, pt.y - 4.5), Size::new(18.0, 9.0), 4.5.into()), col);
        }
        vec![frame.into_geometry()]
    }
}

pub struct EqMiniCurve {
    pub bands: Vec<f32>,
    pub color: Color,
    pub zero: Color,
}

impl<M> canvas::Program<M> for EqMiniCurve {
    type State = ();
    fn draw(&self, _s: &(), renderer: &Renderer, _t: &Theme, bounds: Rectangle, _c: mouse::Cursor) -> Vec<Geometry> {
        let mut frame = Frame::new(renderer, bounds.size());
        let (w, h) = (bounds.width, bounds.height);
        let mid = h * 0.5;
        frame.stroke(&Path::line(Point::new(0.0, mid), Point::new(w, mid)), Stroke::default().with_width(1.0).with_color(self.zero));
        if self.bands.len() < 2 {
            return vec![frame.into_geometry()];
        }
        let n = self.bands.len();
        let pts: Vec<Point> = self.bands.iter().enumerate().map(|(i, &db)| {
            Point::new((i as f32 / (n - 1) as f32) * w, mid - (db.clamp(-12.0, 12.0) / 12.0) * (h * 0.40))
        }).collect();
        let curve = Path::new(|b| {
            b.move_to(pts[0]);
            for i in 0..n - 1 {
                let mx = (pts[i].x + pts[i + 1].x) * 0.5;
                b.bezier_curve_to(Point::new(mx, pts[i].y), Point::new(mx, pts[i + 1].y), pts[i + 1]);
            }
        });
        frame.stroke(&curve, Stroke::default().with_width(2.0).with_color(self.color).with_line_cap(canvas::LineCap::Round));
        vec![frame.into_geometry()]
    }
}

/// Clean Material 3 Expressive Live Dual Preview (Home + Now Playing, smooth `横 <-> 縦` morph with zero overlap).
pub struct MaterialDualPreview<'a> {
    pub cs: MaterialScheme,
    pub ps: MaterialScheme,
    pub prefs: &'a PrefsData,
    pub title: String,
    pub artist: String,
    pub land_p: f32,
    pub anim_time: f32,
    pub spec: &'a [f32],
}

impl<'a, M> canvas::Program<M> for MaterialDualPreview<'a> {
    type State = ();
    fn draw(&self, _s: &(), renderer: &Renderer, _t: &Theme, bounds: Rectangle, _c: mouse::Cursor) -> Vec<Geometry> {
        let mut frame = Frame::new(renderer, bounds.size());
        let (w, h) = (bounds.width, bounds.height);
        if w < 60.0 || h < 60.0 {
            return vec![frame.into_geometry()];
        }
        let lp = self.land_p.clamp(0.0, 1.0);
        let gap = 12.0;

        let pw = ((w - gap) * 0.5).min(h * 0.54);
        let ph = (pw / 0.54).min(h);
        let px0 = (w - (pw * 2.0 + gap)) * 0.5;
        let py0 = (h - ph) * 0.5;

        let lh = ((h - gap) * 0.5).min(w / 1.66);
        let lw = (lh * 1.66).min(w);
        let lx0 = (w - lw) * 0.5;
        let ly0 = (h - (lh * 2.0 + gap)) * 0.5;

        let lerp_r = |a: Rectangle, b: Rectangle| Rectangle {
            x: a.x + (b.x - a.x) * lp,
            y: a.y + (b.y - a.y) * lp,
            width: a.width + (b.width - a.width) * lp,
            height: a.height + (b.height - a.height) * lp,
        };
        let mut hr = lerp_r(Rectangle { x: px0, y: py0, width: pw, height: ph }, Rectangle { x: lx0, y: ly0, width: lw, height: lh });
        let mut pr = lerp_r(Rectangle { x: px0 + pw + gap, y: py0, width: pw, height: ph }, Rectangle { x: lx0, y: ly0 + lh + gap, width: lw, height: lh });

        let ov_x = (hr.x + hr.width).min(pr.x + pr.width) - hr.x.max(pr.x);
        let ov_y = (hr.y + hr.height).min(pr.y + pr.height) - hr.y.max(pr.y);
        if ov_x > 0.0 && ov_y > 0.0 {
            let sep = ov_x.min(ov_y) * 0.52;
            hr.x -= sep * 0.6;
            hr.y -= sep * 0.6;
            pr.x += sep * 0.6;
            pr.y += sep * 0.6;
        }

        // Mini Home
        let u = ((hr.width / 190.0) * (1.0 - lp) + (hr.height / 160.0) * lp).max(0.45);
        frame.fill(&Path::rounded_rectangle(hr.position(), hr.size(), (14.0 * u).into()), self.cs.surface);
        frame.fill_text(CanvasText { content: "ホーム".into(), position: Point::new(hr.x + 10.0 * u, hr.y + 10.0 * u), color: self.cs.on_surface, size: (9.5 * u).into(), font: FONT_SANS_BOLD, ..CanvasText::default() });
        let rows = self.prefs.speed_dial_rows.clamp(1, 4) as usize;
        let dock_h = 16.0 * u;
        let sd_top = hr.y + 26.0 * u;
        let sd_h = (hr.height - dock_h - 40.0 * u).max(20.0);
        let tile = ((sd_h - (rows.saturating_sub(1)) as f32 * 3.0 * u) / rows as f32).clamp(9.0 * u, 24.0 * u);
        let cols = ((hr.width - 10.0 * u) / (tile + 3.0 * u)).ceil() as usize + 1;
        let pal = [self.cs.primary_container, self.cs.secondary_container, self.cs.tertiary_container, self.cs.surface_highest];
        for r in 0..rows {
            for c in 0..cols {
                let tx = hr.x + 10.0 * u + c as f32 * (tile + 3.0 * u);
                if tx >= hr.x + hr.width - 2.0 { continue; }
                let cw = tile.min(hr.x + hr.width - 2.0 - tx);
                frame.fill(&Path::rounded_rectangle(Point::new(tx, sd_top + r as f32 * (tile + 3.0 * u)), Size::new(cw, tile), (5.0 * u).into()), pal[(r * 5 + c) % pal.len()]);
            }
        }
        let dock_y = hr.y + hr.height - dock_h - 6.0 * u;
        frame.fill(&Path::rounded_rectangle(Point::new(hr.x + 8.0 * u, dock_y), Size::new(hr.width - 16.0 * u, dock_h), (dock_h * 0.5).into()), self.cs.dock_fill(false));
        frame.fill(&Path::rounded_rectangle(Point::new(hr.x + 11.0 * u, dock_y + 3.0 * u), Size::new(hr.width * 0.28, dock_h - 6.0 * u), (dock_h * 0.4).into()), self.cs.secondary_container);

        // Mini Now Playing
        frame.fill(&Path::rounded_rectangle(pr.position(), pr.size(), (14.0 * u).into()), lerp_color(self.ps.surface, self.ps.primary_container, 0.26));
        if self.prefs.spectrum_enabled {
            let n = 24usize;
            let sw = pr.width / n as f32;
            for i in 0..n {
                let v = self.spec.get(i * self.spec.len() / n.max(1)).copied().unwrap_or_else(|| 0.25 + 0.5 * ((self.anim_time * 2.5 + i as f32 * 0.45).sin() * 0.5 + 0.5));
                let bh = (v * pr.height * 0.34).max(2.0);
                frame.fill(&Path::rounded_rectangle(Point::new(pr.x + i as f32 * sw + 1.0, pr.y + pr.height - bh), Size::new((sw - 2.0).max(1.5), bh), 2.0.into()), with_alpha(self.ps.primary, 0.35));
            }
        }
        let art_s = (pr.width * (0.60 * (1.0 - lp) + 0.38 * lp)).min(pr.height * (0.42 * (1.0 - lp) + 0.66 * lp));
        let art_x = pr.x + pr.width * (0.50 * (1.0 - lp) + 0.26 * lp) - art_s * 0.5;
        let art_y = pr.y + pr.height * (0.31 * (1.0 - lp) + 0.50 * lp) - art_s * 0.5;
        frame.fill(&Path::rounded_rectangle(Point::new(art_x, art_y), Size::new(art_s, art_s), (11.0 * u).into()), lerp_color(self.ps.primary, self.ps.tertiary, 0.35));
        let ctrl_l = pr.x + 10.0 * u + (pr.width * 0.50 - 10.0 * u) * lp;
        let ctrl_w = (pr.x + pr.width - 10.0 * u - ctrl_l).max(28.0);
        let ty = pr.y + pr.height * (0.58 * (1.0 - lp) + 0.28 * lp);
        frame.fill_text(CanvasText { content: self.title.clone(), position: Point::new(ctrl_l, ty), color: self.ps.on_surface, size: (9.0 * u).into(), font: FONT_SANS_BOLD, ..CanvasText::default() });
        frame.fill_text(CanvasText { content: self.artist.clone(), position: Point::new(ctrl_l, ty + 11.0 * u), color: self.ps.on_surface_variant, size: (6.5 * u).into(), font: FONT_SANS, ..CanvasText::default() });
        let sy = ty + 25.0 * u;
        frame.fill(&Path::rounded_rectangle(Point::new(ctrl_l, sy - 1.5 * u), Size::new(ctrl_w, 3.0 * u), (1.5 * u).into()), with_alpha(self.ps.on_surface, 0.2));
        frame.fill(&Path::rounded_rectangle(Point::new(ctrl_l, sy - 1.5 * u), Size::new(ctrl_w * 0.45, 3.0 * u), (1.5 * u).into()), self.ps.primary);
        let cy = sy + 18.0 * u;
        let cx = ctrl_l + ctrl_w * 0.5;
        frame.fill(&Path::rounded_rectangle(Point::new(cx - 10.0 * u, cy - 10.0 * u), Size::new(20.0 * u, 20.0 * u), (7.0 * u).into()), self.ps.primary);
        frame.fill(&Path::circle(Point::new(cx - 21.0 * u, cy), 4.0 * u), self.ps.secondary_container);
        frame.fill(&Path::circle(Point::new(cx + 21.0 * u, cy), 4.0 * u), self.ps.secondary_container);
        vec![frame.into_geometry()]
    }
}

pub fn seekbar_widget<'a, M: Clone + 'static>(p: MaterialSeekbar<'a, M>, h: f32) -> Element<'a, M> {
    Canvas::new(p).width(Length::Fill).height(Length::Fixed(h)).into()
}
pub fn spectrum_widget<'a, M: 'static>(p: MaterialSpectrum<'a>) -> Element<'a, M> {
    Canvas::new(p).width(Length::Fill).height(Length::Fill).into()
}
pub fn odometer_widget<'a, M: 'static>(p: OdometerCanvas, w: f32, h: f32) -> Element<'a, M> {
    Canvas::new(p).width(Length::Fixed(w)).height(Length::Fixed(h)).into()
}
pub fn switch_widget<'a, M: 'static>(checked: bool, cs: MaterialScheme) -> Element<'a, M> {
    Canvas::new(MaterialSwitch { checked, cs }).width(Length::Fixed(52.0)).height(Length::Fixed(32.0)).into()
}
pub fn dice_widget<'a, M: 'static>(bg: Color, pip: Color, side: f32) -> Element<'a, M> {
    Canvas::new(SpeedDialDice { bg, pip }).width(Length::Fixed(side)).height(Length::Fixed(side)).into()
}
pub fn eq_widget<'a, M: Clone + 'static>(p: GraphicEqCanvas<'a, M>, h: f32) -> Element<'a, M> {
    Canvas::new(p).width(Length::Fill).height(Length::Fixed(h)).into()
}
pub fn eq_mini_curve_widget<'a, M: 'static>(bands: Vec<f32>, color: Color, zero: Color) -> Element<'a, M> {
    Canvas::new(EqMiniCurve { bands, color, zero }).width(Length::Fill).height(Length::Fixed(44.0)).into()
}
pub fn dual_preview_widget<'a, M: 'static>(p: MaterialDualPreview<'a>, h: f32) -> Element<'a, M> {
    Canvas::new(p).width(Length::Fill).height(Length::Fixed(h)).into()
}

pub mod icons {
    use super::svg;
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
    pub const CHEVRON_RIGHT: &str = "M9.29 6.71a.996.996 0 0 0 0 1.41L13.17 12l-3.88 3.88a.996.996 0 1 0 1.41 1.41l4.59-4.59a.996.996 0 0 0 0-1.41L10.7 6.7c-.38-.38-1.02-.38-1.41.01z";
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
    pub const HISTORY: &str = "M13 3a9 9 0 0 0-9 9H1l3.89 3.89.07.14L9 12H6c0-3.87 3.13-7 7-7s7 3.13 7 7-3.13 7-7 7c-1.93 0-3.68-.79-4.94-2.06l-1.42 1.42A8.954 8.954 0 0 0 13 21a9 9 0 0 0 0-18zm-1 5v5l4.28 2.54.72-1.21-3.5-2.08V8H12z";
    pub const ADD: &str = "M19 13h-6v6h-2v-6H5v-2h6V5h2v6h6v2z";
    pub const PLAY_NEXT: &str = "M3 10h11v2H3v-2zm0-4h11v2H3V6zm0 8h7v2H3v-2zm13-1v8l6-4-6-4z";
    pub const PLAYLIST_ADD: &str = "M14 10H3v2h11v-2zm0-4H3v2h11V6zm4 8v-4h-2v4h-4v2h4v4h2v-4h4v-2h-4zM3 16h7v-2H3v2z";
    pub const ROTATE: &str = "M16.48 2.52c3.27 1.55 5.61 4.72 5.97 8.48h1.5C23.44 4.84 18.29 0 12 0l-.66.03 3.81 3.81 1.33-1.32zm-6.25-.77c-.59-.59-1.54-.59-2.12 0L1.75 8.11c-.59.59-.59 1.54 0 2.12l12.02 12.02c.59.59 1.54.59 2.12 0l6.36-6.36c.59-.59.59-1.54 0-2.12L10.23 1.75z";
    pub const OPEN_IN_NEW: &str = "M18 19H6c-.55 0-1-.45-1-1V6c0-.55.45-1 1-1h5c.55 0 1-.45 1-1s-.45-1-1-1H5c-1.11 0-2 .9-2 2v14c0 1.1.9 2 2 2h14c1.1 0 2-.9 2-2v-6c0-.55-.45-1-1-1s-1 .45-1 1v5c0 .55-.45 1-1 1zM14 4c0 .55.45 1 1 1h2.59l-9.13 9.13c-.39.39-.39 1.02 0 1.41.39.39 1.02.39 1.41 0L19 6.41V9c0 .55.45 1 1 1s1-.45 1-1V4c0-.55-.45-1-1-1h-5c-.55 0-1 .45-1 1z";
    pub const MINIMIZE: &str = "M5 11h14v2H5z";
    pub const MAXIMIZE: &str = "M5 5h14v14H5V5zm2 2v10h10V7H7z";
    pub const DELETE: &str = "M6 19c0 1.1.9 2 2 2h8c1.1 0 2-.9 2-2V9c0-1.1-.9-2-2-2H8c-1.1 0-2 .9-2 2v10zM18 4h-2.5l-.71-.71c-.18-.18-.44-.29-.7-.29H9.91c-.26 0-.52.11-.7.29L8.5 4H6c-.55 0-1 .45-1 1s.45 1 1 1h12c.55 0 1-.45 1-1s-.45-1-1-1z";

    pub const SONIVA_BRAND_SVG: &str = r##"<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 72 72">
        <rect x="0.8" y="0.8" width="70.4" height="70.4" rx="16" fill="#0F0F12" stroke="#2C2C34" stroke-width="1.6"/>
        <g transform="translate(-18.89, -17.72)">
            <path d="M54,30 C57.5,30 59,33.5 62,35 C65,36.5 69,35 71,38 C73,41 71,44.5 72,48 C73,51.5 77,53.5 77,57 C77,60.5 73,62 71.5,65 C70,68 71.5,72 68.5,74 C65.5,76 62,73.5 58.5,74 C55,74.5 53,78 49.5,77.5 C46,77 45,72.5 42,70.5 C39,68.5 35,69 33.5,65.5 C32,62 35.5,59.5 35.5,56 C35.5,52.5 31.5,49.5 33,46 C34.5,42.5 38.5,42.5 40.5,39.5 C42.5,36.5 42,32.5 45.5,31 C49,29.5 50.5,30 54,30 Z" fill="#D0D0D8"/>
            <path d="M49,44 L49,66 C49,67.5 50.5,68.3 52,67.5 L66.5,56.6 C67.6,55.8 67.6,54.2 66.5,53.4 L52,42.5 C50.5,41.7 49,42.5 49,44 Z" fill="#0F0F12"/>
        </g>
    </svg>"##;

    pub fn handle(path: &str) -> svg::Handle {
        svg::Handle::from_memory(format!(r#"<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 24 24"><path fill="white" d="{path}"/></svg>"#).into_bytes())
    }
    pub fn brand_handle() -> svg::Handle {
        svg::Handle::from_memory(SONIVA_BRAND_SVG.as_bytes().to_vec())
    }
}
