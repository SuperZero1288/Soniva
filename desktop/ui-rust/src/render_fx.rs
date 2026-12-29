//! Pure-Rust GPU Canvas renderers & Mobile-exact pixel pipelines (`SolidBleed`, `NothingAtmosphere`,
//! `SeekWaveformRenderer`, 144 Hz Audio Spectrum, 3D Cylindrical Drum Odometer, Dual Live Preview,
//! PC 10-Band Graphic Equalizer Studio, and 120 Hz SUPERNOVA Easter Egg).

use crate::model::PrefsData;
use crate::theme::{
    AMBER_WARN, AppThemeWeights, FONT_MONO, FONT_SANS, FONT_SANS_BOLD, NOTHING_RED,
    PlayerThemeWeights, UiScheme, lerp_color, with_alpha,
};
use iced::mouse;
use iced::widget::canvas::{self, Canvas, Frame, Geometry, Path, Stroke, Text as CanvasText};
use iced::widget::image::Handle as ImgHandle;
use iced::{Color, Element, Length, Point, Rectangle, Renderer, Size, Theme, alignment};
use image::RgbaImage;
use std::f32::consts::PI;

// ============================================================================
// 1) Pure-Rust Mobile Box Blur + SolidBleed + NothingAtmosphere Pixel Pipelines
// ============================================================================

/// Fast 3-pass separable RGBA box blur matching `:core` `BlurMath.blurPixels`.
pub fn box_blur_rgba(pixels: &mut [u8], w: usize, h: usize, radius: usize, passes: usize) {
    if w == 0 || h == 0 || radius == 0 || pixels.len() < w * h * 4 {
        return;
    }
    let mut tmp = vec![0u8; w * h * 4];
    let r = radius.min(w.saturating_sub(1)).min(h.saturating_sub(1)).max(1);
    let div = (r * 2 + 1) as u32;

    for _ in 0..passes {
        // Horizontal
        for y in 0..h {
            let row = y * w;
            let mut sr = 0u32;
            let mut sg = 0u32;
            let mut sb = 0u32;
            let mut sa = 0u32;
            for k in -(r as isize)..=(r as isize) {
                let x = k.clamp(0, (w - 1) as isize) as usize;
                let idx = (row + x) * 4;
                sr += pixels[idx] as u32;
                sg += pixels[idx + 1] as u32;
                sb += pixels[idx + 2] as u32;
                sa += pixels[idx + 3] as u32;
            }
            for x in 0..w {
                let o = (row + x) * 4;
                tmp[o] = (sr / div) as u8;
                tmp[o + 1] = (sg / div) as u8;
                tmp[o + 2] = (sb / div) as u8;
                tmp[o + 3] = (sa / div) as u8;
                let rem = x.saturating_sub(r);
                let add = (x + r + 1).min(w - 1);
                let ir = (row + rem) * 4;
                let ia = (row + add) * 4;
                sr = sr + pixels[ia] as u32 - pixels[ir] as u32;
                sg = sg + pixels[ia + 1] as u32 - pixels[ir + 1] as u32;
                sb = sb + pixels[ia + 2] as u32 - pixels[ir + 2] as u32;
                sa = sa + pixels[ia + 3] as u32 - pixels[ir + 3] as u32;
            }
        }
        // Vertical
        for x in 0..w {
            let mut sr = 0u32;
            let mut sg = 0u32;
            let mut sb = 0u32;
            let mut sa = 0u32;
            for k in -(r as isize)..=(r as isize) {
                let y = k.clamp(0, (h - 1) as isize) as usize;
                let idx = (y * w + x) * 4;
                sr += tmp[idx] as u32;
                sg += tmp[idx + 1] as u32;
                sb += tmp[idx + 2] as u32;
                sa += tmp[idx + 3] as u32;
            }
            for y in 0..h {
                let o = (y * w + x) * 4;
                pixels[o] = (sr / div) as u8;
                pixels[o + 1] = (sg / div) as u8;
                pixels[o + 2] = (sb / div) as u8;
                pixels[o + 3] = (sa / div) as u8;
                let rem = y.saturating_sub(r);
                let add = (y + r + 1).min(h - 1);
                let ir = (rem * w + x) * 4;
                let ia = (add * w + x) * 4;
                sr = sr + tmp[ia] as u32 - tmp[ir] as u32;
                sg = sg + tmp[ia + 1] as u32 - tmp[ir + 1] as u32;
                sb = sb + tmp[ia + 2] as u32 - tmp[ir + 2] as u32;
                sa = sa + tmp[ia + 3] as u32 - tmp[ir + 3] as u32;
            }
        }
    }
}

pub fn make_blurred_backdrop_handle(src: &RgbaImage) -> ImgHandle {
    let sz = 56u32;
    let sq = center_crop_square_resize(src, sz);
    let mut raw = sq.into_raw();
    box_blur_rgba(&mut raw, sz as usize, sz as usize, 6, 3);
    ImgHandle::from_rgba(sz, sz, raw)
}

pub fn center_crop_square_resize(src: &RgbaImage, dst_size: u32) -> RgbaImage {
    let (w, h) = src.dimensions();
    let sq = w.min(h).max(1);
    let x0 = (w.saturating_sub(sq)) / 2;
    let y0 = (h.saturating_sub(sq)) / 2;
    let cropped = image::imageops::crop_imm(src, x0, y0, sq, sq).to_image();
    image::imageops::resize(&cropped, dst_size, dst_size, image::imageops::FilterType::Triangle)
}

/// 1:1 Rust port of Mobile `SolidBleed` (`app/src/main/java/app/soniva/ui/Blur.kt:453-755`).
pub mod solid_bleed {
    use super::*;

    #[allow(dead_code)]
    #[derive(Debug, Clone, Copy)]
    pub struct ExpandMorph {
        pub bleed_alpha: f32,
        pub bleed_blur_mix: f32,
        pub art_hide: f32,
    }

    fn smoothstep(e0: f32, e1: f32, x: f32) -> f32 {
        let t = ((x - e0) / (e1 - e0)).clamp(0.0, 1.0);
        t * t * (3.0 - 2.0 * t)
    }

    pub fn expand_morph(expand_p: f32) -> ExpandMorph {
        let p = expand_p.clamp(0.0, 1.0);
        ExpandMorph {
            bleed_alpha: smoothstep(0.14, 0.72, p),
            bleed_blur_mix: 1.0 - smoothstep(0.88, 0.98, p),
            art_hide: smoothstep(0.90, 0.99, p),
        }
    }

    pub fn strip_frac(margin: f32, side: f32, stretch: f32, min_f: f32, max_f: f32) -> f32 {
        if margin <= 0.5 || side <= 1.0 || stretch <= 0.1 {
            return min_f;
        }
        ((margin / side) / stretch).clamp(min_f, max_f)
    }

    fn sample_bilinear(img: &RgbaImage, fx: f32, fy: f32) -> [f32; 4] {
        let (w, h) = img.dimensions();
        let x = fx.clamp(0.0, (w - 1) as f32);
        let y = fy.clamp(0.0, (h - 1) as f32);
        let x0 = x.floor() as u32;
        let y0 = y.floor() as u32;
        let x1 = (x0 + 1).min(w - 1);
        let y1 = (y0 + 1).min(h - 1);
        let tx = x - x0 as f32;
        let ty = y - y0 as f32;
        let p00 = img.get_pixel(x0, y0).0;
        let p10 = img.get_pixel(x1, y0).0;
        let p01 = img.get_pixel(x0, y1).0;
        let p11 = img.get_pixel(x1, y1).0;
        let mut out = [0.0f32; 4];
        for c in 0..4 {
            let a = p00[c] as f32 + (p10[c] as f32 - p00[c] as f32) * tx;
            let b = p01[c] as f32 + (p11[c] as f32 - p01[c] as f32) * tx;
            out[c] = a + (b - a) * ty;
        }
        out
    }

    /// Maps canvas coordinate `(px, py)` into mirrored & edge-stretched square UV `[0..1]`.
    fn map_stretched_uv(
        px: f32,
        py: f32,
        wf: f32,
        hf: f32,
        art_l: f32,
        art_t: f32,
        art_r: f32,
        art_b: f32,
    ) -> (f32, f32) {
        let side = (art_r - art_l).max(1.0);
        let u = if px < art_l && art_l > 0.5 {
            let lf = strip_frac(art_l, side, 2.3, 0.06, 0.16);
            ((art_l - px) / art_l).clamp(0.0, 1.0) * lf
        } else if px > art_r && (wf - art_r) > 0.5 {
            let rf = strip_frac(wf - art_r, side, 3.2, 0.12, 0.28);
            1.0 - ((px - art_r) / (wf - art_r)).clamp(0.0, 1.0) * rf
        } else {
            ((px - art_l) / side).clamp(0.0, 1.0)
        };
        let v = if py < art_t && art_t > 0.5 {
            let tf = strip_frac(art_t, side, 2.3, 0.06, 0.16);
            ((art_t - py) / art_t).clamp(0.0, 1.0) * tf
        } else if py > art_b && (hf - art_b) > 0.5 {
            let bf = strip_frac(hf - art_b, side, 3.2, 0.12, 0.28);
            1.0 - ((py - art_b) / (hf - art_b)).clamp(0.0, 1.0) * bf
        } else {
            ((py - art_t) / side).clamp(0.0, 1.0)
        };
        (u, v)
    }

    fn eval_stops(pos: f32, stops: &[(f32, f32)]) -> f32 {
        if pos <= stops[0].0 {
            return stops[0].1;
        }
        for w in stops.windows(2) {
            if pos <= w[1].0 {
                let span = (w[1].0 - w[0].0).max(1e-5);
                let t = (pos - w[0].0) / span;
                return w[0].1 + (w[1].1 - w[0].1) * t;
            }
        }
        stops.last().map(|s| s.1).unwrap_or(0.0)
    }

    pub fn compose(
        src: &RgbaImage,
        cw: u32,
        ch: u32,
        cx_frac: f32,
        cy_frac: f32,
        landscape: bool,
    ) -> (ImgHandle, ImgHandle) {
        let cw = cw.max(64);
        let ch = ch.max(64);
        let wf = cw as f32;
        let hf = ch as f32;
        let side = if !landscape { wf } else { hf.min(wf * 0.50) };
        let art_l = if !landscape { 0.0 } else { (wf * cx_frac - side * 0.5).clamp(0.0, (wf - side).max(0.0)) };
        let art_r = (art_l + side).min(wf);
        let art_t = (hf * cy_frac - side * 0.5).clamp(0.0, (hf - side).max(0.0));
        let art_b = (art_t + side).min(hf);

        let sharp_sq = center_crop_square_resize(src, side.round().clamp(120.0, 420.0) as u32);
        let mut soft_raw = center_crop_square_resize(src, 120).into_raw();
        box_blur_rgba(&mut soft_raw, 120, 120, 3, 3);
        let soft_img = RgbaImage::from_raw(120, 120, soft_raw).unwrap();

        let mut mid_raw = center_crop_square_resize(src, 64).into_raw();
        box_blur_rgba(&mut mid_raw, 64, 64, 5, 3);
        let mid_img = RgbaImage::from_raw(64, 64, mid_raw).unwrap();

        let mut deep_raw = center_crop_square_resize(src, 24).into_raw();
        box_blur_rgba(&mut deep_raw, 24, 24, 6, 3);
        let deep_img = RgbaImage::from_raw(24, 24, deep_raw).unwrap();

        let axis_len = if !landscape { hf } else { wf };
        let start_pos = (if !landscape { art_t } else { art_l }) / axis_len;
        let end_pos = (if !landscape { art_b } else { art_r }) / axis_len;
        let tail = (1.0 - end_pos).max(0.01);
        let side_frac = (side / axis_len).max(0.10);

        let mid_stops = [
            (0.0, 0.85),
            (start_pos.clamp(0.0, 0.45), 1.0),
            (end_pos.clamp(0.20, 0.94), 1.0),
            ((end_pos + tail * 0.36).min(0.96), 0.62),
            ((end_pos + tail * 0.72).min(0.99), 0.15),
            ((end_pos + tail * 0.90).min(1.0), 0.0),
        ];
        let soft_stops = [
            (0.0, 0.22),
            (start_pos.clamp(0.0, 0.45), 0.90),
            (end_pos.clamp(0.20, 0.94), 1.0),
            ((end_pos + tail * 0.16).min(0.96), 0.60),
            ((end_pos + tail * 0.34).min(0.98), 0.16),
            ((end_pos + tail * 0.48).min(1.0), 0.0),
        ];
        let in_start = (start_pos + side_frac * 0.08).min(end_pos - side_frac * 0.20);
        let out_start = (end_pos - side_frac * 0.15).max(in_start + 0.05);
        let out_mid = (end_pos - side_frac * 0.05).max(out_start + 0.02);
        let has_lead = start_pos > 0.008;
        let sharp_stops: &[(f32, f32)] = if has_lead {
            &[(0.0, 0.0), (start_pos, 0.0), (in_start, 1.0), (out_start, 1.0), (out_mid, 0.55), (end_pos, 0.0)]
        } else {
            &[(0.0, 1.0), (in_start, 1.0), (out_start, 1.0), (out_mid, 0.55), (end_pos, 0.0)]
        };

        let mut blur_out = vec![0u8; (cw * ch * 4) as usize];
        let mut sharp_out = vec![0u8; (cw * ch * 4) as usize];
        let sharp_dim = (sharp_sq.width() - 1) as f32;

        for y in 0..ch {
            let py = y as f32 + 0.5;
            for x in 0..cw {
                let px = x as f32 + 0.5;
                let (u, v) = map_stretched_uv(px, py, wf, hf, art_l, art_t, art_r, art_b);
                let c_deep = sample_bilinear(&deep_img, u * 23.0, v * 23.0);
                let off = ((y * cw + x) * 4) as usize;
                blur_out[off] = c_deep[0].clamp(0.0, 255.0) as u8;
                blur_out[off + 1] = c_deep[1].clamp(0.0, 255.0) as u8;
                blur_out[off + 2] = c_deep[2].clamp(0.0, 255.0) as u8;
                blur_out[off + 3] = 255;

                let axis_p = if !landscape { py / hf } else { px / wf };
                let mut acc = c_deep;

                let m_a = eval_stops(axis_p, &mid_stops);
                if m_a > 0.005 {
                    let c_mid = sample_bilinear(&mid_img, u * 63.0, v * 63.0);
                    for ch_i in 0..3 {
                        acc[ch_i] = acc[ch_i] * (1.0 - m_a) + c_mid[ch_i] * m_a;
                    }
                }
                let s_a = eval_stops(axis_p, &soft_stops);
                if s_a > 0.005 {
                    let c_soft = sample_bilinear(&soft_img, u * 119.0, v * 119.0);
                    for ch_i in 0..3 {
                        acc[ch_i] = acc[ch_i] * (1.0 - s_a) + c_soft[ch_i] * s_a;
                    }
                }
                if px >= art_l && px <= art_r && py >= art_t && py <= art_b {
                    let perp_p = if !landscape {
                        ((px - art_l) / side).clamp(0.0, 1.0)
                    } else {
                        ((py - art_t) / side).clamp(0.0, 1.0)
                    };
                    let perp_a = eval_stops(perp_p, &[(0.0, 0.0), (0.07, 1.0), (0.93, 1.0), (1.0, 0.0)]);
                    let sh_a = eval_stops(axis_p, sharp_stops) * perp_a;
                    if sh_a > 0.005 {
                        let su = ((px - art_l) / side).clamp(0.0, 1.0) * sharp_dim;
                        let sv = ((py - art_t) / side).clamp(0.0, 1.0) * sharp_dim;
                        let c_sh = sample_bilinear(&sharp_sq, su, sv);
                        for ch_i in 0..3 {
                            acc[ch_i] = acc[ch_i] * (1.0 - sh_a) + c_sh[ch_i] * sh_a;
                        }
                    }
                }

                sharp_out[off] = acc[0].clamp(0.0, 255.0) as u8;
                sharp_out[off + 1] = acc[1].clamp(0.0, 255.0) as u8;
                sharp_out[off + 2] = acc[2].clamp(0.0, 255.0) as u8;
                sharp_out[off + 3] = 255;
            }
        }

        (
            ImgHandle::from_rgba(cw, ch, blur_out),
            ImgHandle::from_rgba(cw, ch, sharp_out),
        )
    }
}

/// 1:1 Rust port of Mobile `NothingAtmosphere` (`app/src/main/java/app/soniva/ui/Blur.kt:1065-1295`).
pub mod nothing_atmosphere {
    use super::*;

    pub const FROST_SIZE: u32 = 160;
    pub const GRAIN_TILE: u32 = 256;

    pub fn grade_blurred_rgba(blurred: &[u8], dark: bool) -> Vec<u8> {
        let n = blurred.len() / 4;
        let mut min_l = 255.0f32;
        let mut max_l = 0.0f32;
        for i in 0..n {
            let o = i * 4;
            let lum = 0.299 * blurred[o] as f32 + 0.587 * blurred[o + 1] as f32 + 0.114 * blurred[o + 2] as f32;
            if lum < min_l { min_l = lum; }
            if lum > max_l { max_l = lum; }
        }
        let span = (max_l - min_l).max(20.0);
        let mut out = vec![0u8; n * 4];
        for i in 0..n {
            let o = i * 4;
            let mut r = blurred[o] as f32;
            let mut g = blurred[o + 1] as f32;
            let mut b = blurred[o + 2] as f32;
            let lum = 0.299 * r + 0.587 * g + 0.114 * b;
            let norm_t = ((lum - min_l) / span).clamp(0.0, 1.0);
            let abs_t = (lum / 255.0).clamp(0.0, 1.0);
            let t = (norm_t * 0.62 + abs_t * 0.38).clamp(0.0, 1.0);
            let smooth = t * t * (3.0 - 2.0 * t);

            if dark {
                r = lum + (r - lum) * 0.82;
                g = lum + (g - lum) * 0.82;
                b = lum + (b - lum) * 0.82;
                let curved = smooth * smooth.sqrt();
                let target_lum = 2.5 + curved * 79.5;
                let gain = target_lum / lum.max(1.5);
                out[o] = (r * gain + 1.5).round().clamp(0.0, 118.0) as u8;
                out[o + 1] = (g * gain + 1.5).round().clamp(0.0, 118.0) as u8;
                out[o + 2] = (b * gain + 2.0).round().clamp(0.0, 122.0) as u8;
                out[o + 3] = 255;
            } else {
                r = lum + (r - lum) * 0.72;
                g = lum + (g - lum) * 0.72;
                b = lum + (b - lum) * 0.72;
                let target_lum = 186.0 + smooth * 56.0;
                let mix = 0.28;
                out[o] = (target_lum * (1.0 - mix) + (175.0 + r * 0.30) * mix).round().clamp(168.0, 246.0) as u8;
                out[o + 1] = (target_lum * (1.0 - mix) + (175.0 + g * 0.30) * mix).round().clamp(168.0, 246.0) as u8;
                out[o + 2] = (target_lum * (1.0 - mix) + (177.0 + b * 0.30) * mix).round().clamp(170.0, 248.0) as u8;
                out[o + 3] = 255;
            }
        }
        out
    }

    pub fn frosted_pair(src: &RgbaImage) -> (ImgHandle, ImgHandle) {
        let mut raw = center_crop_square_resize(src, FROST_SIZE).into_raw();
        let rad = ((FROST_SIZE as f32) * 0.088).round().max(4.0) as usize;
        box_blur_rgba(&mut raw, FROST_SIZE as usize, FROST_SIZE as usize, rad, 3);
        let dark = grade_blurred_rgba(&raw, true);
        let light = grade_blurred_rgba(&raw, false);
        (
            ImgHandle::from_rgba(FROST_SIZE, FROST_SIZE, dark),
            ImgHandle::from_rgba(FROST_SIZE, FROST_SIZE, light),
        )
    }

    /// 1:1 native physical-pixel uncorrelated subtle micro-grain ("若干粒子化").
    pub fn generate_grain_rgba(size: u32) -> Vec<u8> {
        let n = (size * size) as usize;
        let mut out = vec![0u8; n * 4];
        let mut state: u64 = 0x4E54_4847_3150_5847;
        let mut next_unit = || -> f32 {
            state = state.wrapping_add(0x9E37_79B9_7F4A_7C15);
            let mut z = state;
            z = (z ^ (z >> 30)).wrapping_mul(0xBF58_476D_1CE4_E5B9);
            z = (z ^ (z >> 27)).wrapping_mul(0x94D0_49BB_1331_11EB);
            z ^= z >> 31;
            ((z >> 40) as f32 / 8_388_607.5) - 1.0
        };
        for i in 0..n {
            let v = ((next_unit() + next_unit() + next_unit()) * 0.57735).clamp(-1.4, 1.4);
            let o = i * 4;
            if v >= 0.0 {
                let a = (v * 0.032 * 255.0).clamp(0.0, 11.0) as u8;
                out[o] = 255; out[o + 1] = 255; out[o + 2] = 255; out[o + 3] = a;
            } else {
                let a = (-v * 0.040 * 255.0).clamp(0.0, 14.0) as u8;
                out[o] = 0; out[o + 1] = 0; out[o + 2] = 0; out[o + 3] = a;
            }
        }
        out
    }

    pub fn grain_overlay_handle() -> ImgHandle {
        ImgHandle::from_rgba(GRAIN_TILE, GRAIN_TILE, generate_grain_rgba(GRAIN_TILE))
    }
}

// ============================================================================
// 2) Separated SeekWaveformRenderer + Interactive Multi-Theme Seekbar Canvas
// ============================================================================

#[allow(dead_code)]
#[derive(Debug, Clone, Copy)]
pub struct WaveBarSplit {
    pub cy: f32,
    pub gap: f32,
    pub upper_top: f32,
    pub upper_bottom: f32,
    pub lower_top: f32,
    pub lower_bottom: f32,
}

pub fn waveform_baseline_frac(pos: i32) -> f32 {
    match pos {
        1 => 0.80, // UPPER
        2 => 0.20, // LOWER
        _ => 0.59, // BOTH
    }
}

pub fn waveform_gap(unit: f32, mat_w: f32, solid_w: f32, lean_w: f32, ev_w: f32) -> f32 {
    (2.1 * mat_w + 1.5 * solid_w + 0.85 * lean_w + 2.2 * ev_w) * unit
}

#[allow(dead_code)]
pub fn compute_waveform_split(
    top: f32,
    bottom: f32,
    waveform_pos: i32,
    amp: f32,
    unit: f32,
    mat_w: f32,
    solid_w: f32,
    lean_w: f32,
    ev_w: f32,
) -> WaveBarSplit {
    let cy = top + (bottom - top) * waveform_baseline_frac(waveform_pos);
    let gap = waveform_gap(unit, mat_w, solid_w, lean_w, ev_w);
    let up_avail = (cy - top - gap - 0.8 * unit).max(1.5 * unit);
    let dn_avail = (bottom - cy - gap - 0.8 * unit).max(1.5 * unit);
    let min_h = 1.6 * unit;
    let a = amp.clamp(0.06, 1.0);
    let up_h = if waveform_pos == 2 { 0.0 } else { (up_avail * a).max(min_h).min(up_avail) };
    let dn_h = if waveform_pos == 1 { 0.0 } else { (dn_avail * a).max(min_h).min(dn_avail) };
    WaveBarSplit {
        cy,
        gap,
        upper_top: cy - gap - up_h,
        upper_bottom: cy - gap,
        lower_top: cy + gap,
        lower_bottom: cy + gap + dn_h,
    }
}

#[allow(clippy::too_many_arguments)]
pub fn draw_separated_waveform(
    frame: &mut Frame,
    left: f32,
    right: f32,
    top: f32,
    bottom: f32,
    cy: f32,
    progress: f32,
    buffered: f32,
    peaks: &[f32],
    waveform_pos: i32,
    vis: f32,
    pw: PlayerThemeWeights,
    active_col: Color,
    inactive_col: Color,
    unit: f32,
    max_bars: usize,
) {
    let w = right - left;
    if vis <= 0.01 || peaks.is_empty() || w <= 4.0 {
        return;
    }
    let pitch = (5.2 * pw.mat_ctrl + 3.9 * pw.solid_ctrl + 2.7 * pw.lean_ctrl + 7.4 * pw.ev_ctrl) * unit;
    let count = ((w / pitch.max(1.5)).round() as usize).clamp(18, max_bars.max(18));
    let step = w / count as f32;
    let fill_ratio = 0.62 * pw.mat_ctrl + 0.64 * pw.solid_ctrl + 0.58 * pw.lean_ctrl + 0.64 * pw.ev_ctrl;
    let bar_w = (step * fill_ratio).max(1.0 * unit);
    let corner_r = bar_w * (0.50 * pw.mat_ctrl + 0.42 * pw.solid_ctrl + 0.50 * pw.ev_ctrl);
    let gap = waveform_gap(unit, pw.mat_ctrl, pw.solid_ctrl, pw.lean_ctrl, pw.ev_ctrl);

    let up_avail = (cy - top - gap - 0.8 * unit).max(1.5 * unit);
    let dn_avail = (bottom - cy - gap - 0.8 * unit).max(1.5 * unit);
    let min_h = 1.6 * unit;
    let up_w = if waveform_pos == 2 { 0.0 } else { 1.0 };
    let dn_w = if waveform_pos == 1 { 0.0 } else { 1.0 };
    let both_w = if waveform_pos == 0 { 1.0 } else { 0.0 };

    let played_base = lerp_color(active_col, Color::WHITE, (0.52_f32 * pw.solid_ctrl + 0.82_f32 * pw.lean_ctrl).clamp(0.0, 1.0));
    let unplayed_a = (0.24_f32 * pw.mat_ctrl + 0.26_f32 * pw.solid_ctrl + 0.40_f32 * pw.lean_ctrl + 0.26_f32 * pw.ev_ctrl).clamp(0.15, 0.50);
    let unplayed_base = lerp_color(
        with_alpha(inactive_col, unplayed_a),
        with_alpha(Color::WHITE, unplayed_a),
        (pw.solid_ctrl + pw.lean_ctrl).clamp(0.0, 1.0),
    );
    let buffered_base = lerp_color(unplayed_base, played_base, 0.28);
    let lower_scale = 1.0 + ((0.56 * pw.mat_ctrl + 0.50 * pw.solid_ctrl + 0.42 * pw.lean_ctrl + 0.52 * pw.ev_ctrl) - 1.0) * both_w;
    let dot_mode = pw.ev_ctrl > 0.5;
    let dot_r = (step * 0.32).max(1.35 * unit);
    let dot_pitch = (dot_r * 2.35).max(2.9 * unit);
    let p_len = peaks.len();

    for i in 0..count {
        let f = (i as f32 + 0.5) / count as f32;
        let f_pos = f * (p_len - 1) as f32;
        let lo = (f_pos as usize).min(p_len - 1);
        let hi = (lo + 1).min(p_len - 1);
        let amp = (peaks[lo] + (peaks[hi] - peaks[lo]) * (f_pos - lo as f32)).clamp(0.06, 1.0);
        let played_mix = ((progress - (f - 0.5 / count as f32)) * count as f32).clamp(0.0, 1.0);
        let col_base = if played_mix >= 0.99 {
            played_base
        } else if played_mix <= 0.01 {
            if f <= buffered { buffered_base } else { unplayed_base }
        } else {
            lerp_color(if f <= buffered { buffered_base } else { unplayed_base }, played_base, played_mix)
        };
        let base_a = (col_base.a * vis).clamp(0.0, 1.0);
        let bx_l = left + i as f32 * step + (step - bar_w) * 0.5;
        let bx_c = bx_l + bar_w * 0.5;

        if up_w > 0.01 {
            let bh = ((up_avail * amp).max(min_h) * up_w * vis).min(up_avail);
            if bh > 0.5 {
                let a = (base_a * up_w).clamp(0.0, 1.0);
                if dot_mode {
                    let dots = ((bh / dot_pitch) as usize).max(1);
                    for d in 0..dots {
                        let red_peak = played_mix >= 0.5 && d + 1 == dots && amp > 0.76;
                        let col = with_alpha(if red_peak { NOTHING_RED } else { col_base }, a);
                        frame.fill(&Path::circle(Point::new(bx_c, cy - gap - dot_r - d as f32 * dot_pitch), dot_r), col);
                    }
                } else {
                    let p = Path::rounded_rectangle(Point::new(bx_l, cy - gap - bh), Size::new(bar_w, bh), corner_r.into());
                    frame.fill(&p, with_alpha(col_base, a));
                }
            }
        }
        if dn_w > 0.01 {
            let bh = ((dn_avail * amp).max(min_h) * dn_w * vis).min(dn_avail);
            if bh > 0.5 {
                let a = (base_a * dn_w * lower_scale).clamp(0.0, 1.0);
                if dot_mode {
                    let dots = ((bh / dot_pitch) as usize).max(1);
                    let col = with_alpha(col_base, a);
                    for d in 0..dots {
                        frame.fill(&Path::circle(Point::new(bx_c, cy + gap + dot_r + d as f32 * dot_pitch), dot_r), col);
                    }
                } else {
                    let p = Path::rounded_rectangle(Point::new(bx_l, cy + gap), Size::new(bar_w, bh), corner_r.into());
                    frame.fill(&p, with_alpha(col_base, a));
                }
            }
        }
    }
}

pub struct SeekbarProgram<'a, M> {
    pub progress: f32,
    pub buffered: f32,
    pub is_playing: bool,
    pub wave_phase: f32,
    pub waveform: Option<&'a [f32]>,
    pub show_waveform: bool,
    pub waveform_pos: i32,
    pub pw: PlayerThemeWeights,
    pub scheme: UiScheme,
    pub on_scrub: Box<dyn Fn(f32, bool) -> M + 'a>,
}

#[derive(Default)]
pub struct SeekbarState {
    dragging: bool,
    hovered: bool,
}

impl<'a, M: Clone + 'static> canvas::Program<M> for SeekbarProgram<'a, M> {
    type State = SeekbarState;

    fn update(
        &self,
        state: &mut Self::State,
        event: &canvas::Event,
        bounds: Rectangle,
        cursor: mouse::Cursor,
    ) -> Option<canvas::Action<M>> {
        let pad = 8.0;
        let span = (bounds.width - pad * 2.0).max(1.0);
        let frac_at = |p: Point| ((p.x - pad) / span).clamp(0.0, 1.0);

        match event {
            canvas::Event::Mouse(mouse::Event::CursorMoved { .. }) => {
                let over = cursor.is_over(bounds);
                state.hovered = over;
                if state.dragging {
                    if let Some(pos) = cursor.position_from(bounds.position()) {
                        return Some(canvas::Action::publish((self.on_scrub)(frac_at(pos), false)).and_capture());
                    }
                }
            }
            canvas::Event::Mouse(mouse::Event::ButtonPressed(mouse::Button::Left)) => {
                if let Some(pos) = cursor.position_in(bounds) {
                    state.dragging = true;
                    return Some(canvas::Action::publish((self.on_scrub)(frac_at(pos), false)).and_capture());
                }
            }
            canvas::Event::Mouse(mouse::Event::ButtonReleased(mouse::Button::Left)) => {
                if state.dragging {
                    state.dragging = false;
                    let f = cursor
                        .position_from(bounds.position())
                        .map(frac_at)
                        .unwrap_or(self.progress);
                    return Some(canvas::Action::publish((self.on_scrub)(f, true)).and_capture());
                }
            }
            _ => {}
        }
        None
    }

    fn mouse_interaction(&self, state: &Self::State, bounds: Rectangle, cursor: mouse::Cursor) -> mouse::Interaction {
        if state.dragging || cursor.is_over(bounds) {
            mouse::Interaction::Pointer
        } else {
            mouse::Interaction::default()
        }
    }

    fn draw(&self, state: &Self::State, renderer: &Renderer, _theme: &Theme, bounds: Rectangle, _cursor: mouse::Cursor) -> Vec<Geometry> {
        let mut frame = Frame::new(renderer, bounds.size());
        let pad = 8.0;
        let left = pad;
        let right = (bounds.width - pad).max(left + 1.0);
        let span = right - left;
        let prog = self.progress.clamp(0.0, 1.0);
        let buf = self.buffered.clamp(0.0, 1.0);
        let thumb_x = left + span * prog;

        let is_solid = self.pw.solid_ctrl > 0.5;
        let is_lean = self.pw.lean_ctrl > 0.5;
        let is_ev = self.pw.ev_ctrl > 0.5;
        let has_wave = self.show_waveform && self.waveform.map(|w| !w.is_empty()).unwrap_or(false);
        let cy = bounds.height * if has_wave { waveform_baseline_frac(self.waveform_pos) } else { 0.5 };

        let active_col = if is_ev || is_solid || is_lean { self.scheme.on_surface } else { self.scheme.primary };
        let track_col = with_alpha(self.scheme.on_surface, if is_solid { 0.22 } else { 0.17 });
        let buf_col = with_alpha(active_col, if is_lean { 0.28 } else { 0.36 });

        if has_wave {
            let base_h = if is_lean { 1.2 } else { 1.8 };
            frame.fill(&Path::rounded_rectangle(Point::new(left, cy - base_h * 0.5), Size::new(span, base_h), base_h.into()), with_alpha(track_col, track_col.a * 0.85));
            let fw = (thumb_x - left).max(0.0);
            if fw > 1.0 {
                frame.fill(&Path::rounded_rectangle(Point::new(left, cy - base_h * 0.5), Size::new(fw, base_h), base_h.into()), with_alpha(active_col, 0.85));
            }
            draw_separated_waveform(
                &mut frame,
                left,
                right,
                2.0,
                (bounds.height - 2.0).max(6.0),
                cy,
                prog,
                buf,
                self.waveform.unwrap(),
                self.waveform_pos,
                1.0,
                self.pw,
                active_col,
                self.scheme.on_surface,
                1.0,
                if is_ev { 76 } else { 184 },
            );
        } else if is_solid {
            let h = if state.dragging { 8.5 } else if state.hovered { 7.0 } else { 5.5 };
            frame.fill(&Path::rounded_rectangle(Point::new(left, cy - h * 0.5), Size::new(span, h), (h * 0.5).into()), track_col);
            if buf > 0.01 {
                frame.fill(&Path::rounded_rectangle(Point::new(left, cy - h * 0.5), Size::new((span * buf).max(h), h), (h * 0.5).into()), buf_col);
            }
            let fw = (thumb_x - left).max(0.0);
            if fw > 1.0 {
                frame.fill(&Path::rounded_rectangle(Point::new(left, cy - h * 0.5), Size::new(fw.max(h), h), (h * 0.5).into()), with_alpha(active_col, if state.dragging { 1.0 } else { 0.90 }));
            }
        } else if is_lean {
            let h = 1.5;
            frame.stroke(&Path::line(Point::new(left, cy), Point::new(right, cy)), Stroke::default().with_width(h).with_color(track_col));
            if left + span * buf > thumb_x + 1.0 {
                frame.stroke(&Path::line(Point::new(thumb_x, cy), Point::new(left + span * buf, cy)), Stroke::default().with_width(h).with_color(buf_col));
            }
            if thumb_x > left + 1.0 {
                frame.stroke(&Path::line(Point::new(left, cy), Point::new(thumb_x, cy)), Stroke::default().with_width(h).with_color(active_col));
            }
        } else if is_ev {
            let h = 2.2;
            frame.fill(&Path::rounded_rectangle(Point::new(left, cy - h * 0.5), Size::new(span, h), h.into()), track_col);
            if buf > 0.01 {
                frame.fill(&Path::rounded_rectangle(Point::new(left, cy - h * 0.5), Size::new(span * buf, h), h.into()), buf_col);
            }
            if thumb_x > left + 1.0 {
                frame.fill(&Path::rounded_rectangle(Point::new(left, cy - h * 0.5), Size::new(thumb_x - left, h), h.into()), active_col);
            }
        } else {
            // Material 3 Expressive Wavy Seekbar
            let track_h = 4.0;
            let gap = 6.0;
            let right_s = (thumb_x + gap).max(left);
            if right > right_s + 2.0 {
                frame.fill(&Path::rounded_rectangle(Point::new(right_s, cy - track_h * 0.5), Size::new(right - right_s, track_h), track_h.into()), track_col);
            }
            let buf_end = left + span * buf;
            if buf_end > right_s + 2.0 {
                frame.fill(&Path::rounded_rectangle(Point::new(right_s, cy - track_h * 0.5), Size::new((buf_end - right_s).min(right - right_s), track_h), track_h.into()), buf_col);
            }
            let act_end = (thumb_x - gap).min(right);
            if self.is_playing && !state.dragging && act_end > left + 8.0 {
                let k = (2.0 * PI) / 36.0;
                let p = Path::new(|b| {
                    let mut x = left;
                    b.move_to(Point::new(x, cy));
                    while x <= act_end {
                        let edge = ((x - left) / 14.0).min((act_end - x) / 12.0).clamp(0.0, 1.0);
                        let y = cy + ((x - left) * k - self.wave_phase).sin() * 3.0 * edge;
                        b.line_to(Point::new(x, y));
                        x += 2.2;
                    }
                });
                frame.stroke(&p, Stroke::default().with_width(track_h * 0.92).with_color(active_col).with_line_cap(canvas::LineCap::Round));
            } else if act_end > left + 1.0 {
                frame.fill(&Path::rounded_rectangle(Point::new(left, cy - track_h * 0.5), Size::new((act_end - left).max(track_h), track_h), track_h.into()), active_col);
            }
            if right - thumb_x > 10.0 {
                frame.fill(&Path::circle(Point::new(right - 2.0, cy), 2.0), active_col);
            }
        }

        // Playhead thumb
        if is_solid {
            if state.dragging || state.hovered {
                let r = if state.dragging { 7.5 } else { 5.5 };
                frame.fill(&Path::circle(Point::new(thumb_x, cy), r * 1.6), with_alpha(active_col, 0.25));
                frame.fill(&Path::circle(Point::new(thumb_x, cy), r), active_col);
            }
        } else if is_lean {
            let w = if state.dragging { 2.2 } else { 1.5 };
            let h = if state.dragging { 23.0 } else { 18.0 };
            frame.fill_rectangle(Point::new(thumb_x - w * 0.5, cy - h * 0.5), Size::new(w, h), active_col);
        } else if is_ev {
            let r = if state.dragging { 7.5 } else if state.hovered { 6.5 } else { 5.5 };
            if state.dragging || state.hovered {
                frame.fill(&Path::circle(Point::new(thumb_x, cy), r * 1.75), with_alpha(NOTHING_RED, 0.26));
            }
            frame.fill(&Path::circle(Point::new(thumb_x, cy), r), NOTHING_RED);
        } else {
            let tw = if state.dragging { 2.4 } else { 4.0 };
            let th = if state.dragging { 26.0 } else if state.hovered { 24.0 } else { 21.0 };
            frame.fill(&Path::rounded_rectangle(Point::new(thumb_x - tw * 0.5, cy - th * 0.5), Size::new(tw, th), tw.into()), active_col);
        }

        vec![frame.into_geometry()]
    }
}

// ============================================================================
// 3) 144–240 Hz PC-Dense Audio Spectrum Canvas (with 3-frame motion trails)
// ============================================================================

pub struct SpectrumCanvas<'a> {
    pub live: &'a [f32],
    pub trail1: &'a [f32],
    pub trail2: &'a [f32],
    pub trail3: &'a [f32],
    pub accent: Color,
    pub dot_matrix: bool,
    pub motion_blur: bool,
    pub gap_pct: i32,
    pub height_pct: i32,
    pub opacity_pct: i32,
}

impl<'a, M> canvas::Program<M> for SpectrumCanvas<'a> {
    type State = ();

    fn draw(&self, _state: &(), renderer: &Renderer, _theme: &Theme, bounds: Rectangle, _cursor: mouse::Cursor) -> Vec<Geometry> {
        let mut frame = Frame::new(renderer, bounds.size());
        let n = self.live.len();
        if n == 0 || bounds.width <= 2.0 || bounds.height <= 2.0 {
            return vec![frame.into_geometry()];
        }
        let pitch = bounds.width / n as f32;
        let gap_frac = (self.gap_pct as f32 / 100.0).clamp(0.10, 0.85);
        let bw = (pitch * (1.0 - gap_frac)).max(1.6);
        let max_h = bounds.height * (self.height_pct as f32 / 100.0).clamp(0.20, 1.0);
        let base_a = (self.opacity_pct as f32 / 100.0).clamp(0.10, 1.0) * 0.52;

        if self.dot_matrix {
            let dot_r = (bw * 0.42).clamp(1.5, 4.0);
            let step_y = dot_r * 2.65;
            for (i, &val) in self.live.iter().enumerate() {
                let cx = (i as f32 + 0.5) * pitch;
                let h = (val.clamp(0.0, 1.0) * max_h).max(0.0);
                let dots = (h / step_y) as usize;
                for d in 0..dots {
                    let is_peak = d + 1 == dots && dots >= 3;
                    let col = if is_peak {
                        with_alpha(NOTHING_RED, (base_a * 1.35).min(1.0))
                    } else {
                        with_alpha(self.accent, base_a)
                    };
                    frame.fill(&Path::circle(Point::new(cx, bounds.height - (d as f32 + 0.6) * step_y), dot_r), col);
                }
            }
            return vec![frame.into_geometry()];
        }

        let draw_bars = |f: &mut Frame, arr: &[f32], mul: f32| {
            let col = with_alpha(self.accent, (base_a * mul).clamp(0.0, 0.95));
            for (i, &v) in arr.iter().take(n).enumerate() {
                let h = (v.clamp(0.0, 1.0) * max_h).max(1.5);
                let x = i as f32 * pitch + (pitch - bw) * 0.5;
                let p = Path::rounded_rectangle(Point::new(x, bounds.height - h), Size::new(bw, h), (bw * 0.5).into());
                f.fill(&p, col);
            }
        };
        if self.motion_blur {
            draw_bars(&mut frame, self.trail3, 0.18);
            draw_bars(&mut frame, self.trail2, 0.30);
            draw_bars(&mut frame, self.trail1, 0.45);
        }
        draw_bars(&mut frame, self.live, 1.0);
        vec![frame.into_geometry()]
    }
}

// ============================================================================
// 4) 3D Cylindrical Drum Odometer Canvas (Mobile BpmCounterMath port — BPM & Volume!)
// ============================================================================

#[derive(Debug, Clone, Copy)]
pub struct OdometerCol {
    pub lower: char,
    pub upper: char,
    pub frac: f32,
}

pub fn sample_odometer_columns(val: f32) -> Vec<OdometerCol> {
    let v = val.max(0.0);
    let base = v.floor() as u32;
    let frac = v - base as f32;
    let next = base + 1;
    let s0 = base.to_string();
    let s1 = next.to_string();
    let len = s0.len().max(s1.len());
    let b0: Vec<char> = format!("{s0:>len$}").chars().collect();
    let b1: Vec<char> = format!("{s1:>len$}").chars().collect();
    let mut cols = Vec::with_capacity(len);
    for i in 0..len {
        let f = if b0[i] != b1[i] { frac } else { 0.0 };
        cols.push(OdometerCol { lower: b0[i], upper: b1[i], frac: f });
    }
    cols
}

pub fn drum_offset_y(u: f32, radius: f32) -> f32 {
    (u.clamp(-1.0, 1.0) * (PI * 0.5)).sin() * radius
}

pub fn drum_alpha(u: f32) -> f32 {
    let t = u.abs().clamp(0.0, 1.0);
    (1.0 - t * t * (3.0 - 2.0 * t)).clamp(0.0, 1.0)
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

    fn draw(&self, _state: &(), renderer: &Renderer, _theme: &Theme, bounds: Rectangle, _cursor: mouse::Cursor) -> Vec<Geometry> {
        let mut frame = Frame::new(renderer, bounds.size());
        let cols = sample_odometer_columns(self.display_value);
        let digit_w = self.font_size * 0.64;
        let cy = bounds.height * 0.5;
        let radius = self.font_size * 0.68;
        let mut x = 1.0;

        for c in &cols {
            if c.frac <= 0.002 || c.lower == c.upper {
                if c.lower != ' ' {
                    frame.fill_text(CanvasText {
                        content: c.lower.to_string(),
                        position: Point::new(x + digit_w * 0.5, cy),
                        color: self.color,
                        size: self.font_size.into(),
                        font: FONT_MONO,
                        align_x: alignment::Horizontal::Center.into(),
                        align_y: alignment::Vertical::Center,
                        ..CanvasText::default()
                    });
                }
            } else {
                if c.lower != ' ' {
                    let u = -c.frac;
                    let a = drum_alpha(u);
                    if a > 0.01 {
                        frame.fill_text(CanvasText {
                            content: c.lower.to_string(),
                            position: Point::new(x + digit_w * 0.5, cy + drum_offset_y(u, radius)),
                            color: with_alpha(self.color, self.color.a * a),
                            size: self.font_size.into(),
                            font: FONT_MONO,
                            align_x: alignment::Horizontal::Center.into(),
                            align_y: alignment::Vertical::Center,
                            ..CanvasText::default()
                        });
                    }
                }
                if c.upper != ' ' {
                    let u = 1.0 - c.frac;
                    let a = drum_alpha(u);
                    if a > 0.01 {
                        frame.fill_text(CanvasText {
                            content: c.upper.to_string(),
                            position: Point::new(x + digit_w * 0.5, cy + drum_offset_y(u, radius)),
                            color: with_alpha(self.color, self.color.a * a),
                            size: self.font_size.into(),
                            font: FONT_MONO,
                            align_x: alignment::Horizontal::Center.into(),
                            align_y: alignment::Vertical::Center,
                            ..CanvasText::default()
                        });
                    }
                }
            }
            x += digit_w;
        }
        if !self.suffix.is_empty() {
            frame.fill_text(CanvasText {
                content: self.suffix.clone(),
                position: Point::new(x + 2.0, cy),
                color: self.suffix_color,
                size: (self.font_size * 0.88).into(),
                font: FONT_SANS_BOLD,
                align_x: alignment::Horizontal::Left.into(),
                align_y: alignment::Vertical::Center,
                ..CanvasText::default()
            });
        }
        vec![frame.into_geometry()]
    }
}

// ============================================================================
// 5) PC-Optimized Interactive 10-Band Graphic EQ Studio Canvas
// ============================================================================

pub struct GraphicEqCanvas<'a, M> {
    pub bands: [f32; 10],
    pub enabled: bool,
    pub curve_mode: bool,
    pub accent: Color,
    pub scheme: UiScheme,
    pub on_change: Box<dyn Fn(usize, f32) -> M + 'a>,
}

#[derive(Default)]
pub struct EqCanvasState {
    dragging_band: Option<usize>,
    curve_dragging: bool,
}

const EQ_LABELS: [&str; 10] = ["31", "62", "125", "250", "500", "1k", "2k", "4k", "8k", "16k"];

impl<'a, M: Clone + 'static> canvas::Program<M> for GraphicEqCanvas<'a, M> {
    type State = EqCanvasState;

    fn update(
        &self,
        state: &mut Self::State,
        event: &canvas::Event,
        bounds: Rectangle,
        cursor: mouse::Cursor,
    ) -> Option<canvas::Action<M>> {
        let pad_x = 34.0;
        let pad_t = 22.0;
        let pad_b = 34.0;
        let span_x = (bounds.width - pad_x * 2.0).max(10.0);
        let span_y = (bounds.height - pad_t - pad_b).max(10.0);

        let pos_to_band_db = |p: Point| -> (usize, f32) {
            let idx = (((p.x - pad_x) / span_x) * 9.0).round().clamp(0.0, 9.0) as usize;
            let norm_y = ((p.y - pad_t) / span_y).clamp(0.0, 1.0);
            let db = ((1.0 - norm_y * 2.0) * 12.0 * 2.0).round() / 2.0;
            (idx, db.clamp(-12.0, 12.0))
        };

        match event {
            canvas::Event::Mouse(mouse::Event::ButtonPressed(mouse::Button::Left)) => {
                if let Some(p) = cursor.position_in(bounds) {
                    let (idx, db) = pos_to_band_db(p);
                    if self.curve_mode {
                        state.curve_dragging = true;
                    } else {
                        state.dragging_band = Some(idx);
                    }
                    return Some(canvas::Action::publish((self.on_change)(idx, db)).and_capture());
                }
            }
            canvas::Event::Mouse(mouse::Event::CursorMoved { .. }) => {
                if let Some(p) = cursor.position_from(bounds.position()) {
                    if state.curve_dragging {
                        let (idx, db) = pos_to_band_db(p);
                        return Some(canvas::Action::publish((self.on_change)(idx, db)).and_capture());
                    } else if let Some(locked) = state.dragging_band {
                        let (_, db) = pos_to_band_db(p);
                        return Some(canvas::Action::publish((self.on_change)(locked, db)).and_capture());
                    }
                }
            }
            canvas::Event::Mouse(mouse::Event::ButtonReleased(mouse::Button::Left)) => {
                state.dragging_band = None;
                state.curve_dragging = false;
            }
            _ => {}
        }
        None
    }

    fn mouse_interaction(&self, state: &Self::State, bounds: Rectangle, cursor: mouse::Cursor) -> mouse::Interaction {
        if state.dragging_band.is_some() || state.curve_dragging || cursor.is_over(bounds) {
            mouse::Interaction::Pointer
        } else {
            mouse::Interaction::default()
        }
    }

    fn draw(&self, _state: &Self::State, renderer: &Renderer, _theme: &Theme, bounds: Rectangle, _cursor: mouse::Cursor) -> Vec<Geometry> {
        let mut frame = Frame::new(renderer, bounds.size());
        let pad_x = 34.0;
        let pad_t = 22.0;
        let pad_b = 34.0;
        let span_x = (bounds.width - pad_x * 2.0).max(10.0);
        let span_y = (bounds.height - pad_t - pad_b).max(10.0);
        let mid_y = pad_t + span_y * 0.5;
        let col = if self.enabled { self.accent } else { self.scheme.on_surface_variant };

        // Horizontal dB grid lines (+12, +6, 0, -6, -12)
        for &db in &[12.0f32, 6.0, 0.0, -6.0, -12.0] {
            let y = mid_y - (db / 12.0) * (span_y * 0.5);
            let alpha = if db == 0.0 { 0.30 } else { 0.11 };
            frame.stroke(
                &Path::line(Point::new(pad_x - 8.0, y), Point::new(bounds.width - pad_x + 8.0, y)),
                Stroke::default().with_width(if db == 0.0 { 1.3 } else { 1.0 }).with_color(with_alpha(self.scheme.on_surface, alpha)),
            );
            frame.fill_text(CanvasText {
                content: if db > 0.0 { format!("+{db:.0}") } else { format!("{db:.0}") },
                position: Point::new(4.0, y),
                color: with_alpha(self.scheme.on_surface_variant, 0.65),
                size: 10.0.into(),
                font: FONT_MONO,
                align_y: alignment::Vertical::Center,
                ..CanvasText::default()
            });
        }

        let mut pts = [Point::ORIGIN; 10];
        for i in 0..10 {
            let x = pad_x + (i as f32 / 9.0) * span_x;
            let y = mid_y - (self.bands[i].clamp(-12.0, 12.0) / 12.0) * (span_y * 0.5);
            pts[i] = Point::new(x, y);
            // Vertical fader rail
            frame.stroke(
                &Path::line(Point::new(x, pad_t), Point::new(x, pad_t + span_y)),
                Stroke::default().with_width(2.0).with_color(with_alpha(self.scheme.on_surface, 0.08)),
            );
            // Active fill from 0 dB line
            let (ty, bh) = if y < mid_y { (y, mid_y - y) } else { (mid_y, y - mid_y) };
            if bh > 1.0 {
                frame.fill(&Path::rounded_rectangle(Point::new(x - 2.5, ty), Size::new(5.0, bh), 2.5.into()), with_alpha(col, 0.55));
            }
            // Frequency label + dB value
            frame.fill_text(CanvasText {
                content: EQ_LABELS[i].to_string(),
                position: Point::new(x, bounds.height - 14.0),
                color: self.scheme.on_surface_variant,
                size: 10.5.into(),
                font: FONT_MONO,
                align_x: alignment::Horizontal::Center.into(),
                align_y: alignment::Vertical::Center,
                ..CanvasText::default()
            });
        }

        // Smooth frequency response curve + translucent under-fill
        let curve = Path::new(|b| {
            b.move_to(pts[0]);
            for i in 0..9 {
                let p0 = pts[i];
                let p1 = pts[i + 1];
                let mx = (p0.x + p1.x) * 0.5;
                b.bezier_curve_to(Point::new(mx, p0.y), Point::new(mx, p1.y), p1);
            }
        });
        let fill_poly = Path::new(|b| {
            b.move_to(Point::new(pts[0].x, mid_y));
            b.line_to(pts[0]);
            for i in 0..9 {
                let p0 = pts[i];
                let p1 = pts[i + 1];
                let mx = (p0.x + p1.x) * 0.5;
                b.bezier_curve_to(Point::new(mx, p0.y), Point::new(mx, p1.y), p1);
            }
            b.line_to(Point::new(pts[9].x, mid_y));
            b.close();
        });
        frame.fill(&fill_poly, with_alpha(col, 0.16));
        frame.stroke(&curve, Stroke::default().with_width(2.4).with_color(col).with_line_cap(canvas::LineCap::Round));

        // Band knobs
        for (i, pt) in pts.iter().enumerate() {
            frame.fill(&Path::circle(*pt, 7.0), with_alpha(col, 0.25));
            frame.fill(&Path::circle(*pt, 4.8), col);
            frame.fill(&Path::circle(*pt, 2.0), Color::WHITE);
            let db = self.bands[i];
            if db.abs() >= 0.4 {
                frame.fill_text(CanvasText {
                    content: format!("{db:+.1}"),
                    position: Point::new(pt.x, (pt.y - 13.0).max(8.0)),
                    color: self.scheme.on_surface,
                    size: 9.5.into(),
                    font: FONT_MONO,
                    align_x: alignment::Horizontal::Center.into(),
                    align_y: alignment::Vertical::Center,
                    ..CanvasText::default()
                });
            }
        }
        vec![frame.into_geometry()]
    }
}

// ============================================================================
// 6) 1:1 Mobile Dual Live Preview Canvas (Home + Now Playing, 横 <-> 縦 + Focus)
// ============================================================================

#[derive(Debug, Clone, Copy, PartialEq, Eq, Default)]
pub enum PreviewFocus {
    #[default]
    Full,
    SpeedDial,
    Artwork,
    Controls,
    Spectrum,
}

pub struct DualPreviewCanvas<'a> {
    pub core_scheme: UiScheme,
    pub player_scheme: UiScheme,
    pub tw: AppThemeWeights,
    pub pw: PlayerThemeWeights,
    pub prefs: &'a PrefsData,
    pub track_title: String,
    pub track_artist: String,
    pub bpm_label: String,
    pub land_p: f32,
    pub focus: PreviewFocus,
    pub focus_p: f32,
    pub anim_time: f32,
    pub spec: &'a [f32],
}

impl<'a, M> canvas::Program<M> for DualPreviewCanvas<'a> {
    type State = ();

    fn draw(&self, _state: &(), renderer: &Renderer, _theme: &Theme, bounds: Rectangle, _cursor: mouse::Cursor) -> Vec<Geometry> {
        let mut frame = Frame::new(renderer, bounds.size());
        let w = bounds.width;
        let h = bounds.height;
        if w < 60.0 || h < 60.0 {
            return vec![frame.into_geometry()];
        }
        let lp = self.land_p.clamp(0.0, 1.0);
        let gap = 12.0;

        // Portrait: side-by-side 0.54 aspect; Landscape: stacked vertically if pane is tall (<1.55), side-by-side if wide
        let port_w = ((w - gap) * 0.5).min(h * 0.54);
        let port_h = (port_w / 0.54).min(h);
        let p_off_x = (w - (port_w * 2.0 + gap)) * 0.5;
        let p_off_y = (h - port_h) * 0.5;

        let wide_land = (w / h.max(1.0)) >= 1.55;
        let (l_home, l_player) = if wide_land {
            let lw = ((w - gap) * 0.5).min(h * 1.66);
            let lh = (lw / 1.66).min(h);
            let ox = (w - (lw * 2.0 + gap)) * 0.5;
            let oy = (h - lh) * 0.5;
            (
                Rectangle { x: ox, y: oy, width: lw, height: lh },
                Rectangle { x: ox + lw + gap, y: oy, width: lw, height: lh },
            )
        } else {
            let lh = ((h - gap) * 0.5).min(w / 1.66);
            let lw = (lh * 1.66).min(w);
            let ox = (w - lw) * 0.5;
            let oy = (h - (lh * 2.0 + gap)) * 0.5;
            (
                Rectangle { x: ox, y: oy, width: lw, height: lh },
                Rectangle { x: ox, y: oy + lh + gap, width: lw, height: lh },
            )
        };

        let lerp_rect = |a: Rectangle, b: Rectangle, t: f32| Rectangle {
            x: a.x + (b.x - a.x) * t,
            y: a.y + (b.y - a.y) * t,
            width: a.width + (b.width - a.width) * t,
            height: a.height + (b.height - a.height) * t,
        };
        let mut home_rect = lerp_rect(
            Rectangle { x: p_off_x, y: p_off_y, width: port_w, height: port_h },
            l_home,
            lp,
        );
        let mut player_rect = lerp_rect(
            Rectangle { x: p_off_x + port_w + gap, y: p_off_y, width: port_w, height: port_h },
            l_player,
            lp,
        );

        // Zero-overlap orbital separation during Portrait <-> Landscape morph (`DesktopPreviewMath`)
        let ov_x = (home_rect.x + home_rect.width).min(player_rect.x + player_rect.width) - home_rect.x.max(player_rect.x);
        let ov_y = (home_rect.y + home_rect.height).min(player_rect.y + player_rect.height) - home_rect.y.max(player_rect.y);
        if ov_x > 0.0 && ov_y > 0.0 {
            let sep = ov_x.min(ov_y) * 0.54;
            home_rect.x -= sep * 0.6;
            home_rect.y -= sep * 0.6;
            player_rect.x += sep * 0.6;
            player_rect.y += sep * 0.6;
        }

        // PreviewFocus Camera Zoom + Pan (`SonivaAppearancePreview.kt`)
        let fp = self.focus_p.clamp(0.0, 1.0);
        let (target_scale, anchor) = match self.focus {
            PreviewFocus::Full => (1.0, Point::new(w * 0.5, h * 0.5)),
            PreviewFocus::SpeedDial => (1.44, Point::new(home_rect.x + home_rect.width * 0.5, home_rect.y + home_rect.height * 0.44)),
            PreviewFocus::Artwork => (1.54, Point::new(
                player_rect.x + player_rect.width * (0.50 + (0.26 - 0.50) * lp),
                player_rect.y + player_rect.height * (0.34 + (0.52 - 0.34) * lp),
            )),
            PreviewFocus::Controls => (1.58, Point::new(
                player_rect.x + player_rect.width * (0.50 + (0.74 - 0.50) * lp),
                player_rect.y + player_rect.height * (0.74 + (0.54 - 0.74) * lp),
            )),
            PreviewFocus::Spectrum => (1.46, Point::new(player_rect.x + player_rect.width * 0.5, player_rect.y + player_rect.height * 0.68)),
        };
        let cam_scale = 1.0 + (target_scale - 1.0) * fp;
        let xform_rect = |r: Rectangle| -> Rectangle {
            let sx = w * 0.5 + (r.x - anchor.x) * cam_scale;
            let sy = h * 0.5 + (r.y - anchor.y) * cam_scale;
            Rectangle { x: sx, y: sy, width: r.width * cam_scale, height: r.height * cam_scale }
        };
        let home_x = xform_rect(home_rect);
        let player_x = xform_rect(player_rect);
        let home_dim = match self.focus {
            PreviewFocus::Artwork | PreviewFocus::Controls | PreviewFocus::Spectrum => 1.0 - 0.72 * fp,
            _ => 1.0,
        };
        let player_dim = match self.focus {
            PreviewFocus::SpeedDial => 1.0 - 0.72 * fp,
            _ => 1.0,
        };

        self.draw_home_mini(&mut frame, home_x, lp, home_dim);
        self.draw_player_mini(&mut frame, player_x, lp, player_dim);
        vec![frame.into_geometry()]
    }
}

impl<'a> DualPreviewCanvas<'a> {
    fn draw_home_mini(&self, frame: &mut Frame, r: Rectangle, lp: f32, dim_a: f32) {
        let cs = self.core_scheme;
        let u = ((r.width / 200.0) * (1.0 - lp) + (r.height / 170.0) * lp).max(0.42);
        let rad = (14.0 * self.tw.material + 13.0 * self.tw.solid + 11.0 * self.tw.graphite + 10.0 * self.tw.everything) * u;
        let bg = Path::rounded_rectangle(r.position(), r.size(), rad.into());
        frame.fill(&bg, with_alpha(cs.surface, dim_a));
        if self.tw.everything > 0.4 {
            frame.stroke(&bg, Stroke::default().with_width(1.0).with_color(with_alpha(cs.outline, dim_a)));
            let step = (r.width.min(r.height) / 14.0).max(9.0);
            let dc = with_alpha(cs.on_surface, 0.14 * self.tw.everything * dim_a);
            let mut y = r.y + step * 0.5;
            while y < r.y + r.height {
                let mut x = r.x + step * 0.5;
                while x < r.x + r.width {
                    frame.fill(&Path::circle(Point::new(x, y), 0.7), dc);
                    x += step;
                }
                y += step;
            }
        }

        let pad = 10.0 * u;
        let font_h = if self.tw.everything > 0.5 { FONT_MONO } else { FONT_SANS_BOLD };
        // Mini titlebar & greeting
        frame.fill(&Path::circle(Point::new(r.x + pad + 4.0 * u, r.y + 8.0 * u), 3.4 * u), with_alpha(Color::from_rgb8(0xD0, 0xD0, 0xD8), dim_a));
        frame.fill_text(CanvasText {
            content: if self.tw.everything > 0.5 { "SONIVA".into() } else { "Soniva".into() },
            position: Point::new(r.x + pad + 10.0 * u, r.y + 4.5 * u),
            color: with_alpha(cs.on_surface, dim_a),
            size: (7.4 * u).into(),
            font: font_h,
            ..CanvasText::default()
        });
        frame.fill_text(CanvasText {
            content: "ホーム".into(),
            position: Point::new(r.x + pad, r.y + 16.0 * u),
            color: with_alpha(cs.on_surface, dim_a),
            size: (9.4 * u).into(),
            font: font_h,
            ..CanvasText::default()
        });

        let dock_h = 18.0 * u;
        let dock_top = r.y + r.height - dock_h - 6.0 * u;
        let sd_top = r.y + 29.0 * u;
        let sd_h = (dock_top - sd_top - 26.0 * u).max(26.0 * u);

        // Optional Category BG container
        if self.prefs.home_category_bg != 0 {
            let cat_col = if self.prefs.home_category_bg == 1 {
                lerp_color(cs.surface_container, cs.primary_container, if cs.dark { 0.36 } else { 0.42 })
            } else if cs.dark {
                Color::from_rgb8(0x1A, 0x1B, 0x1F)
            } else {
                Color::from_rgb8(0xED, 0xEE, 0xF2)
            };
            frame.fill(
                &Path::rounded_rectangle(Point::new(r.x + pad * 0.6, sd_top - 3.0 * u), Size::new(r.width - pad * 1.2, sd_h + 6.0 * u), (9.0 * u).into()),
                with_alpha(cat_col, dim_a),
            );
        }

        // Overflowing Speed Dial grid (1..4 rows) extending past right edge just like real Home!
        let rows = self.prefs.speed_dial_rows.clamp(1, 4) as usize;
        let t_gap = 3.2 * u;
        let tile_sz = ((sd_h - t_gap * (rows.saturating_sub(1)) as f32) / rows as f32).clamp(9.0 * u, 26.0 * u);
        let cols = ((r.width - pad) / (tile_sz + t_gap)).ceil() as usize + 1;
        let tile_r = (5.0 * self.tw.material + 4.5 * self.tw.solid + 3.8 * self.tw.graphite + 2.5 * self.tw.everything) * u;
        let pal = [cs.primary_container, cs.secondary_container, cs.tertiary_container, cs.surface_highest];

        for row in 0..rows {
            for col in 0..cols {
                let tx = r.x + pad + col as f32 * (tile_sz + t_gap);
                let ty = sd_top + row as f32 * (tile_sz + t_gap);
                if tx >= r.x + r.width - 2.0 { continue; }
                let clipped_w = tile_sz.min((r.x + r.width - 2.0) - tx);
                let is_dice = row == rows - 1 && col == (cols.saturating_sub(2)).min(3);
                let c = if is_dice {
                    lerp_color(cs.surface_highest, cs.primary_container, 0.50)
                } else {
                    pal[(row * 5 + col) % pal.len()]
                };
                frame.fill(&Path::rounded_rectangle(Point::new(tx, ty), Size::new(clipped_w, tile_sz), tile_r.into()), with_alpha(c, dim_a));
                if is_dice && clipped_w > tile_sz * 0.7 {
                    let pr = (tile_sz * 0.08).max(1.0);
                    for (fx, fy) in [(0.30, 0.30), (0.70, 0.30), (0.50, 0.50), (0.30, 0.70), (0.70, 0.70)] {
                        frame.fill(&Path::circle(Point::new(tx + tile_sz * fx, ty + tile_sz * fy), pr), with_alpha(cs.primary, dim_a));
                    }
                }
            }
        }

        // Mini "曲のミックス" rows below Speed Dial
        let mix_y = sd_top + sd_h + 7.0 * u;
        if mix_y + 12.0 * u < dock_top {
            frame.fill(&Path::rounded_rectangle(Point::new(r.x + pad, mix_y), Size::new(10.0 * u, 10.0 * u), (2.5 * u).into()), with_alpha(cs.primary_container, dim_a));
            frame.fill(&Path::rounded_rectangle(Point::new(r.x + pad + 14.0 * u, mix_y + 1.5 * u), Size::new((r.width - pad * 3.0).max(20.0), 3.0 * u), (1.5 * u).into()), with_alpha(cs.on_surface, 0.55 * dim_a));
            frame.fill(&Path::rounded_rectangle(Point::new(r.x + pad + 14.0 * u, mix_y + 6.5 * u), Size::new((r.width - pad * 5.0).max(14.0), 2.2 * u), (1.1 * u).into()), with_alpha(cs.on_surface_variant, 0.45 * dim_a));
        }

        // Bottom Floating Dock preview (reacts to blurEnabled, showTabLabels, appTheme!)
        let dock_w = (r.width - pad * 1.4).max(40.0);
        let dx = r.x + (r.width - dock_w) * 0.5;
        let d_rad = if self.tw.graphite > 0.5 { 6.0 * u } else { dock_h * 0.5 };
        let dock_a = if self.prefs.blur { 0.80 * dim_a } else { dim_a };
        frame.fill(&Path::rounded_rectangle(Point::new(dx, dock_top), Size::new(dock_w, dock_h), d_rad.into()), with_alpha(cs.surface_high, dock_a));
        if self.tw.everything > 0.4 {
            frame.stroke(&Path::rounded_rectangle(Point::new(dx, dock_top), Size::new(dock_w, dock_h), d_rad.into()), Stroke::default().with_width(0.8).with_color(with_alpha(cs.outline, dim_a)));
        }
        let tab_w = if self.prefs.desktop_show_tab_labels { dock_w * 0.34 } else { dock_w * 0.22 };
        frame.fill(&Path::rounded_rectangle(Point::new(dx + 3.0 * u, dock_top + 3.0 * u), Size::new(tab_w, dock_h - 6.0 * u), (d_rad * 0.78).into()), with_alpha(cs.secondary_container, dim_a));
        frame.fill(&Path::circle(Point::new(dx + dock_w * 0.62, dock_top + dock_h * 0.5), 4.2 * u), with_alpha(if self.tw.everything > 0.5 { NOTHING_RED } else { cs.primary }, dim_a));
        frame.fill(&Path::circle(Point::new(dx + dock_w - 8.5 * u, dock_top + dock_h * 0.5), 3.6 * u), with_alpha(cs.on_surface_variant, 0.7 * dim_a));
    }

    fn draw_player_mini(&self, frame: &mut Frame, r: Rectangle, lp: f32, dim_a: f32) {
        let cs = self.player_scheme;
        let pw = self.pw;
        let u = ((r.width / 200.0) * (1.0 - lp) + (r.height / 170.0) * lp).max(0.42);
        let rad = (14.0 - 4.0 * pw.ev_art) * u;
        let bg = Path::rounded_rectangle(r.position(), r.size(), rad.into());

        // Backdrop owned strictly by player_art_theme (NEVER hijacked by player_ctrl_theme!)
        let base_col = if pw.ev_art > 0.5 {
            if cs.dark { Color::from_rgb8(7, 8, 9) } else { Color::from_rgb8(242, 242, 244) }
        } else {
            lerp_color(cs.surface, cs.primary_container, if pw.solid_art > 0.5 { 0.44 } else { 0.24 })
        };
        frame.fill(&bg, with_alpha(base_col, dim_a));

        if pw.ev_art > 0.4 {
            let step = (r.width.min(r.height) / 14.0).max(9.0);
            let dc = with_alpha(cs.on_surface, 0.16 * pw.ev_art * dim_a);
            let mut y = r.y + step * 0.5;
            while y < r.y + r.height {
                let mut x = r.x + step * 0.5;
                while x < r.x + r.width {
                    frame.fill(&Path::circle(Point::new(x, y), 0.7), dc);
                    x += step;
                }
                y += step;
            }
            frame.stroke(&bg, Stroke::default().with_width(1.0).with_color(with_alpha(cs.outline, dim_a)));
        }

        // Live Audio Spectrum inside Preview (obeys player_ctrl_theme!)
        if self.prefs.spectrum_enabled {
            let n = 28usize;
            let sw = r.width / n as f32;
            let max_h = r.height * 0.40;
            let bar_col = with_alpha(if pw.ev_ctrl > 0.5 { cs.on_surface } else { cs.primary }, 0.36 * dim_a);
            for i in 0..n {
                let v = self.spec.get(i * self.spec.len() / n.max(1)).copied().unwrap_or_else(|| {
                    0.25 + 0.55 * ((self.anim_time * 2.4 + i as f32 * 0.45).sin() * 0.5 + 0.5)
                });
                let bh = (v * max_h).max(2.0);
                frame.fill(&Path::rounded_rectangle(Point::new(r.x + i as f32 * sw + 1.0, r.y + r.height - bh), Size::new((sw - 2.0).max(1.5), bh), 2.0.into()), bar_col);
            }
        }

        // Continuous Portrait <-> Landscape 50/50 Jacket & Controls
        let pad = 11.0 * u;
        let art_side = (r.width * 0.40 * lp + r.width * 0.62 * (1.0 - lp)).min(r.height * (0.68 * lp + 0.40 * (1.0 - lp)));
        let art_cx = r.x + r.width * (0.50 * (1.0 - lp) + 0.26 * lp);
        let art_cy = r.y + r.height * (0.30 * (1.0 - lp) + 0.52 * lp);
        let art_rad = (12.0 * pw.mat_art + 6.0 * pw.ev_art) * u;
        let art_pos = Point::new(art_cx - art_side * 0.5, art_cy - art_side * 0.5);

        if pw.ev_art > 0.4 {
            let pp = 5.0 * u;
            frame.fill(
                &Path::rounded_rectangle(Point::new(art_pos.x - pp, art_pos.y - pp), Size::new(art_side + pp * 2.0, art_side + pp * 2.0), (8.0 * u).into()),
                with_alpha(cs.surface_container, dim_a),
            );
            frame.fill(&Path::circle(Point::new(art_pos.x + art_side, art_pos.y - pp * 0.3), 2.2 * u), with_alpha(NOTHING_RED, dim_a));
        }
        frame.fill(&Path::rounded_rectangle(art_pos, Size::new(art_side, art_side), art_rad.into()), with_alpha(lerp_color(cs.primary, cs.tertiary, 0.35), dim_a));
        if pw.lean_art > 0.4 {
            frame.stroke(&Path::rectangle(art_pos, Size::new(art_side, art_side)), Stroke::default().with_width(1.0).with_color(with_alpha(cs.on_surface, 0.28 * dim_a)));
        }

        let ctrl_l = r.x + pad + (r.width * 0.50 - pad) * lp;
        let ctrl_r = r.x + r.width - pad;
        let ctrl_w = (ctrl_r - ctrl_l).max(30.0);
        let title_y = r.y + r.height * (0.56 * (1.0 - lp) + 0.22 * lp);
        let font_c = if pw.ev_ctrl > 0.5 { FONT_MONO } else { FONT_SANS_BOLD };
        frame.fill_text(CanvasText {
            content: self.track_title.clone(),
            position: Point::new(ctrl_l, title_y),
            color: with_alpha(cs.on_surface, dim_a),
            size: (9.0 * u).into(),
            font: font_c,
            ..CanvasText::default()
        });
        frame.fill_text(CanvasText {
            content: format!("{} • {}", self.track_artist, self.bpm_label),
            position: Point::new(ctrl_l, title_y + 11.0 * u),
            color: with_alpha(cs.on_surface_variant, dim_a),
            size: (6.2 * u).into(),
            font: FONT_SANS,
            ..CanvasText::default()
        });

        // Seekbar / Separated Waveform
        let seek_y = title_y + 26.0 * u;
        let act_col = with_alpha(if pw.ev_ctrl > 0.5 || pw.solid_ctrl > 0.5 || pw.lean_ctrl > 0.5 { cs.on_surface } else { cs.primary }, dim_a);
        if self.prefs.seek_waveform {
            let synth: Vec<f32> = (0..36).map(|i| 0.22 + 0.72 * ((i as f32 * 0.63).sin().abs())).collect();
            draw_separated_waveform(
                frame, ctrl_l, ctrl_r, seek_y - 9.0 * u, seek_y + 9.0 * u, seek_y,
                0.44, 0.72, &synth, self.prefs.seek_waveform_pos, dim_a, pw, act_col, with_alpha(cs.on_surface, dim_a), u * 0.62, 42,
            );
        } else {
            let sh = (3.5 * pw.solid_ctrl + 2.2 * pw.mat_ctrl + 1.2 * pw.lean_ctrl + 1.8 * pw.ev_ctrl) * u;
            frame.fill(&Path::rounded_rectangle(Point::new(ctrl_l, seek_y - sh * 0.5), Size::new(ctrl_w, sh), sh.into()), with_alpha(cs.on_surface, 0.22 * dim_a));
            frame.fill(&Path::rounded_rectangle(Point::new(ctrl_l, seek_y - sh * 0.5), Size::new(ctrl_w * 0.44, sh), sh.into()), act_col);
            if pw.ev_ctrl > 0.5 {
                frame.fill(&Path::circle(Point::new(ctrl_l + ctrl_w * 0.44, seek_y), 3.0 * u), with_alpha(NOTHING_RED, dim_a));
            }
        }

        // Transport Play Button + Prev/Next + Shuffle/Repeat (owned strictly by player_ctrl_theme!)
        let ctrl_y = seek_y + 21.0 * u;
        let cx = ctrl_l + ctrl_w * 0.5;
        let play_r = 11.5 * u;
        if pw.ev_ctrl > 0.5 {
            frame.fill(&Path::circle(Point::new(cx, ctrl_y), play_r), with_alpha(NOTHING_RED, dim_a));
        } else if pw.mat_ctrl > 0.5 {
            frame.fill(&Path::rounded_rectangle(Point::new(cx - play_r, ctrl_y - play_r), Size::new(play_r * 2.0, play_r * 2.0), (play_r * 0.68).into()), with_alpha(cs.primary, dim_a));
        } else if pw.lean_ctrl > 0.5 {
            frame.stroke(&Path::circle(Point::new(cx, ctrl_y), play_r), Stroke::default().with_width(1.2 * u).with_color(with_alpha(cs.on_surface, dim_a)));
        }
        frame.fill(&Path::circle(Point::new(cx - 22.0 * u, ctrl_y), 3.8 * u), with_alpha(cs.on_surface, dim_a));
        frame.fill(&Path::circle(Point::new(cx + 22.0 * u, ctrl_y), 3.8 * u), with_alpha(cs.on_surface, dim_a));
        frame.fill(&Path::circle(Point::new(cx - 38.0 * u, ctrl_y), 2.2 * u), with_alpha(cs.on_surface_variant, 0.7 * dim_a));
        frame.fill(&Path::circle(Point::new(cx + 38.0 * u, ctrl_y), 2.2 * u), with_alpha(cs.on_surface_variant, 0.7 * dim_a));

        // Bottom 3-tab strip replica
        let tab_y = r.y + r.height - 14.0 * u;
        if tab_y > ctrl_y + 13.0 * u {
            let tw_b = (ctrl_w * 0.76).max(36.0);
            frame.fill(
                &Path::rounded_rectangle(Point::new(cx - tw_b * 0.5, tab_y), Size::new(tw_b, 9.0 * u), (4.5 * u).into()),
                with_alpha(cs.surface_high, 0.65 * dim_a),
            );
        }
    }
}

// ============================================================================
// 7) 120–240 Hz GPU SUPERNOVA Easter Egg Canvas (1:1 Mobile physics & inertia)
// ============================================================================

#[derive(Debug, Clone)]
pub struct SupernovaParticle {
    pub x: f32,
    pub y: f32,
    pub vx: f32,
    pub vy: f32,
    pub radius: f32,
    pub hue_mix: f32,
}

#[derive(Debug, Clone)]
pub struct SupernovaState {
    pub active: bool,
    pub holding: bool,
    pub charge: f32,          // 0 -> 1 before Black Hole birth
    pub black_hole: bool,
    pub bh_time: f32,
    pub compress: f32,        // 0 -> 1 core collapse before explosion
    pub exploded: bool,
    pub explode_time: f32,
    pub pointer_x: f32,
    pub pointer_y: f32,
    pub smooth_px: f32,
    pub smooth_py: f32,
    pub particles: Vec<SupernovaParticle>,
}

impl Default for SupernovaState {
    fn default() -> Self {
        Self {
            active: false,
            holding: false,
            charge: 0.0,
            black_hole: false,
            bh_time: 0.0,
            compress: 0.0,
            exploded: false,
            explode_time: 0.0,
            pointer_x: 0.5,
            pointer_y: 0.5,
            smooth_px: 0.5,
            smooth_py: 0.5,
            particles: Vec::new(),
        }
    }
}

impl SupernovaState {
    pub fn start(&mut self) {
        *self = Self::default();
        self.active = true;
        self.holding = true;
        let mut s: u64 = 0x5355_5045_524E_4F56;
        let mut rng = || -> f32 {
            s = s.wrapping_mul(6364136223846793005).wrapping_add(1442695040888963407);
            ((s >> 40) as f32) / 16_777_216.0
        };
        for _ in 0..120 {
            let ang = rng() * PI * 2.0;
            let dist = 0.14 + rng() * 0.44;
            self.particles.push(SupernovaParticle {
                x: 0.5 + ang.cos() * dist,
                y: 0.5 + ang.sin() * dist,
                vx: -ang.sin() * 0.18,
                vy: ang.cos() * 0.18,
                radius: 1.6 + rng() * 3.2,
                hue_mix: rng(),
            });
        }
    }

    pub fn release_hold(&mut self) {
        self.holding = false;
    }

    /// Mobile-exact gradual monotonic shake peaking right before Black Hole birth!
    pub fn shake_amp(&self) -> f32 {
        if !self.active || self.exploded {
            return 0.0;
        }
        if !self.black_hole {
            let c = self.charge.clamp(0.0, 1.0);
            c * c * c * 6.0
        } else {
            self.compress * self.compress * 5.0
        }
    }

    /// Returns `true` when Act 3 supernova reassembly finishes and should return to Home.
    pub fn step(&mut self, dt: f32) -> bool {
        if !self.active {
            return false;
        }
        let dt = dt.clamp(0.001, 0.04);
        // Mobile pointer inertia: exp(-dt * 21.0)
        let follow = 1.0 - (-dt * 21.0).exp();
        self.smooth_px += (self.pointer_x - self.smooth_px) * follow;
        self.smooth_py += (self.pointer_y - self.smooth_py) * follow;

        if !self.black_hole {
            if self.holding {
                self.charge = (self.charge + dt * 0.52).min(1.0);
                if self.charge >= 1.0 {
                    self.black_hole = true;
                }
            } else {
                self.charge = (self.charge - dt * 1.4).max(0.0);
                if self.charge <= 0.001 {
                    self.active = false;
                }
            }
        } else if !self.exploded {
            self.bh_time += dt;
            if self.bh_time > 3.2 {
                self.compress = (self.compress + dt * 0.45).min(1.0);
                if self.compress >= 1.0 {
                    self.exploded = true;
                    for p in &mut self.particles {
                        let dx = p.x - self.smooth_px;
                        let dy = p.y - self.smooth_py;
                        let d = (dx * dx + dy * dy).sqrt().max(0.02);
                        p.vx = (dx / d) * 1.45;
                        p.vy = (dy / d) * 1.45;
                    }
                }
            }
            for p in &mut self.particles {
                let dx = self.smooth_px - p.x;
                let dy = self.smooth_py - p.y;
                let d2 = (dx * dx + dy * dy).max(0.003);
                let d = d2.sqrt();
                let pull = (0.14 + self.compress * 0.45) / d2.max(0.015);
                p.vx += (dx / d) * pull * dt;
                p.vy += (dy / d) * pull * dt;
                // Tangential swirl
                p.vx += (-dy / d) * 0.35 * dt;
                p.vy += (dx / d) * 0.35 * dt;
                let damp = (-dt * 1.2).exp();
                p.vx *= damp;
                p.vy *= damp;
                p.x = (p.x + p.vx * dt).clamp(0.02, 0.98);
                p.y = (p.y + p.vy * dt).clamp(0.02, 0.98);
            }
        } else {
            self.explode_time += dt;
            for p in &mut self.particles {
                p.x += p.vx * dt;
                p.y += p.vy * dt;
                p.vx *= (-dt * 2.2).exp();
                p.vy *= (-dt * 2.2).exp();
            }
            if self.explode_time >= 1.55 {
                self.active = false;
                return true;
            }
        }
        false
    }
}

pub struct SupernovaCanvas<'a, M> {
    pub sn: &'a SupernovaState,
    #[allow(dead_code)]
    pub primary: Color,
    pub on_move: Box<dyn Fn(f32, f32) -> M + 'a>,
    pub on_release: M,
    pub on_close: M,
}

impl<'a, M: Clone + 'static> canvas::Program<M> for SupernovaCanvas<'a, M> {
    type State = ();

    fn update(&self, _state: &mut (), event: &canvas::Event, bounds: Rectangle, cursor: mouse::Cursor) -> Option<canvas::Action<M>> {
        match event {
            canvas::Event::Mouse(mouse::Event::CursorMoved { .. }) => {
                if let Some(p) = cursor.position_in(bounds) {
                    return Some(canvas::Action::publish((self.on_move)(
                        (p.x / bounds.width.max(1.0)).clamp(0.05, 0.95),
                        (p.y / bounds.height.max(1.0)).clamp(0.05, 0.95),
                    )));
                }
            }
            canvas::Event::Mouse(mouse::Event::ButtonReleased(mouse::Button::Left)) => {
                if self.sn.holding {
                    return Some(canvas::Action::publish(self.on_release.clone()));
                }
            }
            canvas::Event::Mouse(mouse::Event::ButtonPressed(mouse::Button::Right)) => {
                if !self.sn.exploded {
                    return Some(canvas::Action::publish(self.on_close.clone()));
                }
            }
            _ => {}
        }
        None
    }

    fn draw(&self, _state: &(), renderer: &Renderer, _theme: &Theme, bounds: Rectangle, _cursor: mouse::Cursor) -> Vec<Geometry> {
        let mut frame = Frame::new(renderer, bounds.size());
        let w = bounds.width;
        let h = bounds.height;
        let cx = self.sn.smooth_px * w;
        let cy = self.sn.smooth_py * h;

        // Exact Mobile SUPERNOVA palette (`DesktopSupernovaArtGeometry`)
        let sn_space = Color::from_rgb8(0x12, 0x0B, 0x19);
        let sn_wine = Color::from_rgb8(0x53, 0x0D, 0x3A);
        let sn_peach = Color::from_rgb8(0xFF, 0xDF, 0xEE);
        let sn_coral = Color::from_rgb8(0xFF, 0x80, 0xB1);
        let sn_gold = Color::from_rgb8(0xFF, 0xB8, 0x20);
        let sn_rose = Color::from_rgb8(0xAE, 0x06, 0x39);
        let sn_red = Color::from_rgb8(0xFF, 0x26, 0x42);
        let sn_pink = Color::from_rgb8(0xFF, 0x00, 0x7F);
        let sn_star = Color::from_rgb8(0xB0, 0x8A, 0xA4);
        let sn_ink = Color::from_rgb8(0x19, 0x03, 0x12);

        let bg_alpha = if self.sn.black_hole {
            if self.sn.exploded {
                (1.0 - ((self.sn.explode_time - 0.95) / 0.55).clamp(0.0, 1.0)) * 0.96
            } else {
                0.96
            }
        } else {
            (self.sn.charge * 1.15).clamp(0.0, 0.94)
        };
        frame.fill_rectangle(Point::ORIGIN, bounds.size(), with_alpha(sn_space, bg_alpha));

        if self.sn.black_hole {
            for p in &self.sn.particles {
                let col = if p.hue_mix > 0.72 { sn_peach } else if p.hue_mix > 0.4 { sn_coral } else { sn_star };
                let a = if self.sn.exploded { (1.0 - self.sn.explode_time / 1.15).clamp(0.0, 1.0) } else { 0.88 };
                frame.fill(&Path::circle(Point::new(p.x * w, p.y * h), p.radius), with_alpha(col, a));
            }
            if !self.sn.exploded {
                // Act 2: Mobile 8-lobe Wine -> Rose -> Gold/Pink -> Peach -> Ink Black Hole
                let sc = (w.min(h) / 512.0).clamp(0.45, 1.55) * (1.0 - 0.14 * self.sn.compress);
                let draw_seal = |f: &mut Frame, base_r: f32, col: Color, rot: f32| {
                    let path = Path::new(|b| {
                        let segs = 64usize;
                        for k in 0..=segs {
                            let a = (k as f32 / segs as f32) * PI * 2.0 + rot;
                            let r = base_r * (1.0 + 0.085 * (a * 8.0).sin());
                            let pt = Point::new(cx + a.cos() * r, cy + a.sin() * r);
                            if k == 0 { b.move_to(pt); } else { b.line_to(pt); }
                        }
                        b.close();
                    });
                    f.fill(&path, col);
                };
                let spin = self.sn.bh_time * (0.9 + self.sn.compress * 2.4);
                draw_seal(&mut frame, 157.0 * sc, sn_wine, spin * 0.4);
                draw_seal(&mut frame, 143.0 * sc, sn_rose, -spin * 0.6);
                frame.stroke(&Path::circle(Point::new(cx, cy), 126.0 * sc), Stroke::default().with_width(6.0 * sc).with_color(with_alpha(sn_gold, 0.82)));
                frame.fill(&Path::circle(Point::new(cx, cy), 109.0 * sc), sn_pink);
                frame.fill(&Path::circle(Point::new(cx, cy), 103.0 * sc), sn_peach);
                frame.fill(&Path::circle(Point::new(cx, cy), 96.0 * sc), sn_ink);
                // Spiral filaments
                frame.stroke(&Path::circle(Point::new(cx, cy), 118.0 * sc), Stroke::default().with_width(3.0 * sc).with_color(with_alpha(sn_coral, 0.78)));
            } else {
                // Act 3: Supernova Starburst -> CRT 3-layer Collapse -> Big Bang Return!
                let t = self.sn.explode_time;
                if t < 0.55 {
                    let p = (t / 0.55).clamp(0.0, 1.0);
                    let r = p * w.max(h) * 0.85;
                    frame.fill(&Path::circle(Point::new(cx, cy), r), with_alpha(sn_red, (1.0 - p) * 0.75));
                    frame.fill(&Path::circle(Point::new(cx, cy), r * 0.78), with_alpha(sn_coral, (1.0 - p * 0.5) * 0.88));
                    frame.fill(&Path::circle(Point::new(cx, cy), r * 0.62), with_alpha(Color::WHITE, p.min(1.0)));
                } else if t < 1.05 {
                    // CRT power-off horizontal -> pin collapse (PINK -> CORAL -> WHITE)
                    let u = ((t - 0.55) / 0.50).clamp(0.0, 1.0);
                    frame.fill_rectangle(Point::ORIGIN, bounds.size(), Color::BLACK);
                    for (delay, col) in [(0.08_f32, sn_pink), (0.04, sn_coral), (0.0, Color::WHITE)] {
                        let lu = (u - delay).clamp(0.0, 1.0);
                        let (rw, rh) = if lu < 0.55 {
                            let v = lu / 0.55;
                            (w, (h * (1.0 - v)).max(4.0))
                        } else {
                            let v = (lu - 0.55) / 0.45;
                            ((w * (1.0 - v)).max(4.0), 4.0)
                        };
                        frame.fill(
                            &Path::rounded_rectangle(Point::new((w - rw) * 0.5, (h - rh) * 0.5), Size::new(rw, rh), 2.0.into()),
                            col,
                        );
                    }
                } else {
                    // Big Bang Bloom dissolving smoothly into Home!
                    let u = ((t - 1.05) / 0.50).clamp(0.0, 1.0);
                    let fade = (1.0 - u).clamp(0.0, 1.0);
                    let rad = u * w.max(h) * 0.65;
                    frame.fill(&Path::circle(Point::new(cx, cy), rad), with_alpha(sn_red, fade * 0.55));
                    frame.fill(&Path::circle(Point::new(cx, cy), rad * 0.62), with_alpha(sn_coral, fade * 0.65));
                    frame.fill(&Path::circle(Point::new(cx, cy), rad * 0.25), with_alpha(sn_peach, fade * 0.85));
                }
            }
        } else {
            // Act 1: Charging coral/ink singularity + orbiting bodies
            let r = (14.0 + self.sn.charge * 46.0).max(10.0);
            for p in &self.sn.particles {
                let a = (self.sn.charge * 1.4).clamp(0.0, 0.85);
                frame.fill(&Path::circle(Point::new(p.x * w, p.y * h), p.radius * 0.85), with_alpha(sn_peach, a));
            }
            frame.fill(&Path::circle(Point::new(w * 0.5, h * 0.5), r * 1.35), with_alpha(sn_coral, 0.35 * self.sn.charge));
            frame.fill(&Path::circle(Point::new(w * 0.5, h * 0.5), r), with_alpha(sn_coral, 0.90 * self.sn.charge));
            frame.fill(&Path::circle(Point::new(w * 0.5, h * 0.5), r * 0.68), with_alpha(sn_ink, 0.95 * self.sn.charge));
            if self.sn.charge > 0.74 {
                let wf = ((self.sn.charge - 0.74) / 0.26).clamp(0.0, 1.0);
                frame.fill_rectangle(Point::ORIGIN, bounds.size(), Color::from_rgba(1.0, 1.0, 1.0, wf * 0.85));
            }
        }

        vec![frame.into_geometry()]
    }
}

// ============================================================================
// 8) Shared GPU Canvas Primitives (DotMatrix, SpeedDial Dice, M3Switch, EqMiniCurve, EverythingPlinth)
// ============================================================================

/// Everything theme 20px crisp dot-matrix background canvas (`onSurface @ 0.11 * w_ev`).
pub struct DotMatrixBgCanvas {
    pub color: Color,
    pub alpha: f32,
}

impl<M> canvas::Program<M> for DotMatrixBgCanvas {
    type State = ();
    fn draw(&self, _s: &(), renderer: &Renderer, _t: &Theme, bounds: Rectangle, _c: mouse::Cursor) -> Vec<Geometry> {
        let mut frame = Frame::new(renderer, bounds.size());
        if self.alpha <= 0.005 {
            return vec![frame.into_geometry()];
        }
        let col = with_alpha(self.color, self.alpha);
        let step = 20.0_f32;
        let mut y = step * 0.5;
        while y < bounds.height {
            let mut x = step * 0.5;
            while x < bounds.width {
                frame.fill(&Path::circle(Point::new(x, y), 0.9), col);
                x += step;
            }
            y += step;
        }
        vec![frame.into_geometry()]
    }
}

/// Exact 5-pip Speed Dial random Dice tile (`SpeedDialDiceTile`).
pub struct SpeedDialDiceCanvas {
    pub bg: Color,
    pub pip: Color,
    pub border: Option<Color>,
    pub radius: f32,
}

impl<M> canvas::Program<M> for SpeedDialDiceCanvas {
    type State = ();
    fn draw(&self, _s: &(), renderer: &Renderer, _t: &Theme, bounds: Rectangle, _c: mouse::Cursor) -> Vec<Geometry> {
        let mut frame = Frame::new(renderer, bounds.size());
        let p = Path::rounded_rectangle(Point::ORIGIN, bounds.size(), self.radius.into());
        frame.fill(&p, self.bg);
        if let Some(bc) = self.border {
            frame.stroke(&p, Stroke::default().with_width(1.0).with_color(bc));
        }
        let side = bounds.width.min(bounds.height);
        let r = (side * 0.072).max(3.5);
        for (fx, fy) in [(0.28, 0.28), (0.72, 0.28), (0.50, 0.50), (0.28, 0.72), (0.72, 0.72)] {
            frame.fill(&Path::circle(Point::new(bounds.width * fx, bounds.height * fy), r), self.pip);
        }
        vec![frame.into_geometry()]
    }
}

/// Exact 4-theme M3Switch (`Material` 52x32 bordered, `Solid` 51x31 Apple, `Graphite` 50x29 borderless, `Everything` 52x30 + #D71921 dot).
pub struct M3SwitchCanvas {
    pub checked: bool,
    pub cs: UiScheme,
    pub tw: AppThemeWeights,
}

impl<M> canvas::Program<M> for M3SwitchCanvas {
    type State = ();
    fn draw(&self, _s: &(), renderer: &Renderer, _t: &Theme, bounds: Rectangle, _c: mouse::Cursor) -> Vec<Geometry> {
        let mut frame = Frame::new(renderer, bounds.size());
        let w = bounds.width;
        let h = bounds.height;
        let cy = h * 0.5;
        let r = h * 0.5;
        let track = Path::rounded_rectangle(Point::ORIGIN, bounds.size(), r.into());

        let ev = self.tw.everything > 0.5;
        let sol = self.tw.solid > 0.5;
        let gra = self.tw.graphite > 0.5;

        let track_col = if self.checked {
            if ev { self.cs.inverse_surface } else { self.cs.primary }
        } else if sol {
            if self.cs.dark { Color::from_rgb8(0x39, 0x39, 0x3D) } else { Color::from_rgb8(0xE5, 0xE5, 0xEA) }
        } else if gra {
            if self.cs.dark { Color::from_rgb8(0x24, 0x24, 0x28) } else { Color::from_rgb8(0xDE, 0xDE, 0xE2) }
        } else {
            self.cs.surface_highest
        };
        frame.fill(&track, track_col);

        if ev {
            frame.stroke(&track, Stroke::default().with_width(1.0).with_color(self.cs.outline));
        } else if !sol && !gra && !self.checked {
            frame.stroke(&track, Stroke::default().with_width(2.0).with_color(self.cs.outline));
        }

        let thumb_d = if sol {
            25.0
        } else if gra {
            22.0
        } else if ev {
            22.0
        } else if self.checked {
            24.0
        } else {
            16.0
        };
        let thumb_r = thumb_d * 0.5;
        let pad_x = (h - thumb_d) * 0.5;
        let cx = if self.checked { w - pad_x - thumb_r } else { pad_x + thumb_r };
        let thumb_col = if sol {
            Color::WHITE
        } else if ev {
            if self.checked { self.cs.inverse_on_surface } else { self.cs.on_surface }
        } else if self.checked {
            self.cs.on_primary
        } else {
            self.cs.outline
        };
        frame.fill(&Path::circle(Point::new(cx, cy), thumb_r), thumb_col);
        if ev && self.checked {
            frame.fill(&Path::circle(Point::new(cx, cy), 3.2), NOTHING_RED);
        }
        vec![frame.into_geometry()]
    }
}

/// 46px mini logarithmic response curve banner for 3-column EQ preset cards (`EqPresetCard`).
pub struct EqMiniCurveCanvas {
    pub bands: Vec<f32>,
    pub color: Color,
    pub zero_line: Color,
}

impl<M> canvas::Program<M> for EqMiniCurveCanvas {
    type State = ();
    fn draw(&self, _s: &(), renderer: &Renderer, _t: &Theme, bounds: Rectangle, _c: mouse::Cursor) -> Vec<Geometry> {
        let mut frame = Frame::new(renderer, bounds.size());
        let w = bounds.width;
        let h = bounds.height;
        let mid = h * 0.5;
        frame.stroke(
            &Path::line(Point::new(0.0, mid), Point::new(w, mid)),
            Stroke::default().with_width(1.0).with_color(self.zero_line),
        );
        if self.bands.len() < 2 {
            return vec![frame.into_geometry()];
        }
        let n = self.bands.len();
        let pts: Vec<Point> = self.bands.iter().enumerate().map(|(i, &db)| {
            let x = (i as f32 / (n - 1) as f32) * w;
            let y = mid - (db.clamp(-12.0, 12.0) / 12.0) * (h * 0.40);
            Point::new(x, y)
        }).collect();
        let curve = Path::new(|b| {
            b.move_to(pts[0]);
            for i in 0..pts.len() - 1 {
                let p0 = pts[i];
                let p1 = pts[i + 1];
                let mx = (p0.x + p1.x) * 0.5;
                b.bezier_curve_to(Point::new(mx, p0.y), Point::new(mx, p1.y), p1);
            }
        });
        let fill_poly = Path::new(|b| {
            b.move_to(Point::new(pts[0].x, mid));
            b.line_to(pts[0]);
            for i in 0..pts.len() - 1 {
                let p0 = pts[i];
                let p1 = pts[i + 1];
                let mx = (p0.x + p1.x) * 0.5;
                b.bezier_curve_to(Point::new(mx, p0.y), Point::new(mx, p1.y), p1);
            }
            b.line_to(Point::new(pts[pts.len() - 1].x, mid));
            b.close();
        });
        frame.fill(&fill_poly, with_alpha(self.color, 0.18));
        frame.stroke(&curve, Stroke::default().with_width(2.0).with_color(self.color).with_line_cap(canvas::LineCap::Round));
        vec![frame.into_geometry()]
    }
}

/// Everything Player Jacket Hardware Plinth decorations: 4 corner L-brackets, 2 micro-dots, live #D71921 LED, bottom 5-dot progress.
pub struct EverythingPlinthCanvas {
    pub cs: UiScheme,
    pub playing: bool,
    pub progress: f32,
}

impl<M> canvas::Program<M> for EverythingPlinthCanvas {
    type State = ();
    fn draw(&self, _s: &(), renderer: &Renderer, _t: &Theme, bounds: Rectangle, _c: mouse::Cursor) -> Vec<Geometry> {
        let mut frame = Frame::new(renderer, bounds.size());
        let w = bounds.width;
        let h = bounds.height;
        let arm = 13.0_f32;
        let pad = 7.0_f32;
        let st = Stroke::default().with_width(1.6).with_color(with_alpha(self.cs.on_surface, 0.42));
        // 4 corner L-brackets
        let corners = [
            (Point::new(pad, pad + arm), Point::new(pad, pad), Point::new(pad + arm, pad)),
            (Point::new(w - pad - arm, pad), Point::new(w - pad, pad), Point::new(w - pad, pad + arm)),
            (Point::new(pad, h - pad - arm), Point::new(pad, h - pad), Point::new(pad + arm, h - pad)),
            (Point::new(w - pad - arm, h - pad), Point::new(w - pad, h - pad), Point::new(w - pad, h - pad - arm)),
        ];
        for (a, b, c) in corners {
            let p = Path::new(|pb| { pb.move_to(a); pb.line_to(b); pb.line_to(c); });
            frame.stroke(&p, st);
        }
        // Top-left 2 micro-dots
        frame.fill(&Path::circle(Point::new(26.0, 11.0), 2.6), with_alpha(self.cs.on_surface_variant, 0.55));
        frame.fill(&Path::circle(Point::new(35.0, 11.0), 2.6), with_alpha(self.cs.on_surface_variant, 0.32));
        // Top-right live LED
        let led_c = Point::new(w - 28.0, 11.0);
        if self.playing {
            frame.fill(&Path::circle(led_c, 7.5), with_alpha(NOTHING_RED, 0.28));
            frame.fill(&Path::circle(led_c, 4.0), NOTHING_RED);
        } else {
            frame.fill(&Path::circle(led_c, 3.6), with_alpha(self.cs.on_surface_variant, 0.42));
        }
        // Bottom 5-dot progress bar
        let active_idx = ((self.progress.clamp(0.0, 0.999)) * 5.0).floor() as usize;
        let pitch = 14.0;
        let start_x = w * 0.5 - 2.0 * pitch;
        let cy = h - 9.5;
        for i in 0..5 {
            let pt = Point::new(start_x + i as f32 * pitch, cy);
            if i == active_idx {
                frame.fill(&Path::circle(pt, 3.4), NOTHING_RED);
            } else if i < active_idx {
                frame.fill(&Path::circle(pt, 2.4), self.cs.on_surface);
            } else {
                frame.fill(&Path::circle(pt, 2.4), with_alpha(self.cs.on_surface_variant, 0.40));
            }
        }
        vec![frame.into_geometry()]
    }
}

pub fn seekbar_widget<'a, M: Clone + 'static>(prog: SeekbarProgram<'a, M>, h: f32) -> Element<'a, M> {
    Canvas::new(prog).width(Length::Fill).height(Length::Fixed(h)).into()
}

pub fn spectrum_widget<'a, M: 'static>(prog: SpectrumCanvas<'a>) -> Element<'a, M> {
    Canvas::new(prog).width(Length::Fill).height(Length::Fill).into()
}

pub fn odometer_widget<'a, M: 'static>(prog: OdometerCanvas, w: f32, h: f32) -> Element<'a, M> {
    Canvas::new(prog).width(Length::Fixed(w)).height(Length::Fixed(h)).into()
}

pub fn eq_widget<'a, M: Clone + 'static>(prog: GraphicEqCanvas<'a, M>, h: f32) -> Element<'a, M> {
    Canvas::new(prog).width(Length::Fill).height(Length::Fixed(h)).into()
}

pub fn dual_preview_widget<'a, M: 'static>(prog: DualPreviewCanvas<'a>, h: f32) -> Element<'a, M> {
    Canvas::new(prog).width(Length::Fill).height(Length::Fixed(h)).into()
}

pub fn supernova_widget<'a, M: Clone + 'static>(prog: SupernovaCanvas<'a, M>) -> Element<'a, M> {
    Canvas::new(prog).width(Length::Fill).height(Length::Fill).into()
}

pub fn dot_matrix_bg_widget<'a, M: 'static>(color: Color, alpha: f32) -> Element<'a, M> {
    Canvas::new(DotMatrixBgCanvas { color, alpha }).width(Length::Fill).height(Length::Fill).into()
}

pub fn speed_dial_dice_widget<'a, M: 'static>(bg: Color, pip: Color, border: Option<Color>, radius: f32, side: f32) -> Element<'a, M> {
    Canvas::new(SpeedDialDiceCanvas { bg, pip, border, radius }).width(Length::Fixed(side)).height(Length::Fixed(side)).into()
}

pub fn m3_switch_widget<'a, M: 'static>(checked: bool, cs: UiScheme, tw: AppThemeWeights) -> Element<'a, M> {
    let (w, h) = if tw.solid > 0.5 { (51.0, 31.0) } else if tw.graphite > 0.5 { (50.0, 29.0) } else if tw.everything > 0.5 { (52.0, 30.0) } else { (52.0, 32.0) };
    Canvas::new(M3SwitchCanvas { checked, cs, tw }).width(Length::Fixed(w)).height(Length::Fixed(h)).into()
}

pub fn eq_mini_curve_widget<'a, M: 'static>(bands: Vec<f32>, color: Color, zero_line: Color) -> Element<'a, M> {
    Canvas::new(EqMiniCurveCanvas { bands, color, zero_line }).width(Length::Fill).height(Length::Fixed(46.0)).into()
}

pub fn everything_plinth_widget<'a, M: 'static>(cs: UiScheme, playing: bool, progress: f32) -> Element<'a, M> {
    Canvas::new(EverythingPlinthCanvas { cs, playing, progress }).width(Length::Fill).height(Length::Fill).into()
}

pub fn _keep_amber_used() -> Color { AMBER_WARN }
