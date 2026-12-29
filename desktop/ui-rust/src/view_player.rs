//! Full Now Playing Screen:
//!  - 50% | 50% Landscape (`width >= height`) AND Mobile Portrait (`height > width`) layouts
//!  - Strict Mobile theme ownership: `player_art_theme` owns Jacket & Backdrop (`SolidBleed` / `NothingAtmosphere` / Blurred);
//!    `player_ctrl_theme` owns Transport, Seekbar/Waveform, Chips, Tabs, Spectrum, and Mono typography!
//!  - True 2-phase Jacket Swipe (Phase 1 fling completely off-screen -> Phase 2 switch & slide from opposite side; Solid blur-dissolve!)
//!  - Real-time rolling cylindrical drum odometer BPM chip + Output Device & BPM Popups
//!  - Inline Queue / Synced Lyrics (large crisp font + click-to-seek + local `.lrc`) / Related tabs + Quick DSEE/EQ sheet!

use crate::model::{fmt_time_ms, Song};
use crate::render_fx::{
    OdometerCanvas, SeekbarProgram, SpectrumCanvas, dot_matrix_bg_widget, everything_plinth_widget,
    odometer_widget, seekbar_widget, solid_bleed, spectrum_widget,
};
use crate::theme::{
    AMBER_WARN, FONT_MONO, FONT_SANS, FONT_SANS_BOLD, NOTHING_RED, UiScheme, frosted_surface_bg,
    icons, lerp_color, with_alpha,
};
use crate::view_chrome::{icon_btn, icon_svg, m3_connected_group, pill_btn};
use crate::{App, ChipPopup, Message};
use iced::widget::{
    Space, button, column, container, image, mouse_area, opaque, row, scrollable, slider, stack,
    text,
};
use iced::{Alignment, Background, Border, Color, ContentFit, Element, Length, Padding, Shadow, Vector};

/// Pure-Rust 2-phase jacket swipe math matching Mobile `PlayerView.JacketSwipeMath`.
pub fn should_commit_swipe(drag_dx: f32, jacket_w: f32) -> i32 {
    let thresh = (jacket_w * 0.19).max(48.0);
    if drag_dx <= -thresh {
        1 // Next track (exit left)
    } else if drag_dx >= thresh {
        -1 // Previous track (exit right)
    } else {
        0
    }
}

pub fn swipe_exit_target(skip_dir: i32, exit_span: f32) -> f32 {
    if skip_dir > 0 { -exit_span } else if skip_dir < 0 { exit_span } else { 0.0 }
}

pub fn swipe_incoming_start(skip_dir: i32, exit_span: f32, is_material: bool) -> f32 {
    let visual_dir = if skip_dir > 0 { -1.0 } else { 1.0 };
    if is_material {
        -visual_dir * exit_span * 0.65
    } else {
        -visual_dir * exit_span
    }
}

pub fn view_full_player<'a>(app: &'a App) -> Option<Element<'a, Message>> {
    let p = app.expand_spring.value.clamp(0.0, 1.0);
    if p <= 0.004 {
        return None;
    }
    let song = app.engine_state.current.as_ref()?;
    let cs = app.active_player_scheme();
    let pw = app.active_player_weights();
    let prefs = &app.engine_state.prefs;
    let is_portrait = app.win_size.height > app.win_size.width;

    // Strict Mobile ownership: Backdrop & Jacket strictly from `player_art_theme`, Controls strictly from `player_ctrl_theme`!
    let is_solid_art = pw.solid_art > 0.5;
    let is_lean_art = pw.lean_art > 0.5;
    let is_ev_art = pw.ev_art > 0.5;
    let is_solid_ctrl = pw.solid_ctrl > 0.5;
    let is_lean_ctrl = pw.lean_ctrl > 0.5;
    let is_ev_ctrl = pw.ev_ctrl > 0.5;
    let is_mat_ctrl = !is_solid_ctrl && !is_lean_ctrl && !is_ev_ctrl;

    let ctrl_font = if is_ev_ctrl { FONT_MONO } else { FONT_SANS_BOLD };

    // ------------------------------------------------------------------
    // 1) Backdrop Layer (100% owned by `player_art_theme`!)
    // ------------------------------------------------------------------
    let mut bg_layers: Vec<Element<'a, Message>> = Vec::new();
    let base_bg = if is_ev_art {
        if cs.dark { Color::from_rgb8(7, 8, 9) } else { Color::from_rgb8(242, 242, 244) }
    } else {
        lerp_color(cs.surface, cs.primary_container, if cs.dark { 0.24 } else { 0.16 })
    };
    bg_layers.push(
        container(Space::new().width(Length::Fill).height(Length::Fill))
            .width(Length::Fill)
            .height(Length::Fill)
            .style(move |_| container::Style {
                background: Some(Background::Color(with_alpha(base_bg, p))),
                ..container::Style::default()
            })
            .into(),
    );

    if is_ev_art {
        // 1:1 Mobile NothingAtmosphere: tone-graded 3-pass blurred art + veil + 1:1 micro-grain + dot-matrix!
        if let Some((dark_h, light_h)) = app.nothing_frost.as_ref() {
            let h = if cs.dark { dark_h } else { light_h };
            bg_layers.push(
                image(h.clone())
                    .width(Length::Fill)
                    .height(Length::Fill)
                    .content_fit(ContentFit::Cover)
                    .opacity(p)
                    .into(),
            );
        }
        // 4-stop vertical atmospheric veil
        let veil_base = if cs.dark { Color::BLACK } else { Color::from_rgb8(244, 244, 246) };
        let veil_a = if app.nothing_frost.is_some() {
            if cs.dark { 0.28 } else { 0.18 }
        } else {
            if cs.dark { 0.58 } else { 0.68 }
        } * p;
        bg_layers.push(
            container(Space::new().width(Length::Fill).height(Length::Fill))
                .style(move |_| container::Style {
                    background: Some(Background::Color(with_alpha(veil_base, veil_a))),
                    ..container::Style::default()
                })
                .into(),
        );
        // 1:1 physical-pixel subtle micro-grain ("若干粒子化")
        bg_layers.push(
            image(app.grain_handle.clone())
                .width(Length::Fill)
                .height(Length::Fill)
                .content_fit(ContentFit::Cover)
                .opacity(p)
                .into(),
        );
        // Crisp 20px Nothing dot-matrix grid overlay
        bg_layers.push(dot_matrix_bg_widget(cs.on_surface, (if cs.dark { 0.14 } else { 0.12 }) * p));
    } else if is_solid_art {
        // 1:1 Mobile SolidBleed 3-tier edge-stretched watercolor full-bleed composite + blur-dissolve skip!
        let sm = solid_bleed::expand_morph(p);
        let blur_mix = sm.bleed_blur_mix.max(app.solid_skip_blur.value).clamp(0.0, 1.0);
        if let Some((blur_h, sharp_h)) = app.solid_bleed.as_ref() {
            bg_layers.push(
                image(blur_h.clone())
                    .width(Length::Fill)
                    .height(Length::Fill)
                    .content_fit(ContentFit::Fill)
                    .opacity((sm.bleed_alpha * p).clamp(0.0, 1.0))
                    .into(),
            );
            let sharp_a = ((1.0 - blur_mix) * sm.bleed_alpha * p).clamp(0.0, 1.0);
            if sharp_a > 0.01 && !(is_portrait && app.player_stage_tab != 0) {
                bg_layers.push(
                    image(sharp_h.clone())
                        .width(Length::Fill)
                        .height(Length::Fill)
                        .content_fit(ContentFit::Fill)
                        .opacity(sharp_a)
                        .into(),
                );
            }
        } else if let Some(b) = app.blur_backdrop.as_ref() {
            bg_layers.push(
                image(b.clone())
                    .width(Length::Fill)
                    .height(Length::Fill)
                    .content_fit(ContentFit::Cover)
                    .opacity(0.88 * p)
                    .into(),
            );
        }
        // Directional Solid control-side gradient scrim (jacket stays crystal clear; controls stay razor-readable!)
        let sc_col = if cs.dark { Color::BLACK } else { cs.surface };
        let grad = if !is_portrait {
            iced::gradient::Linear::new(std::f32::consts::FRAC_PI_2)
                .add_stop(0.0, Color::TRANSPARENT)
                .add_stop(0.42, Color::TRANSPARENT)
                .add_stop(0.58, with_alpha(sc_col, (if cs.dark { 0.38 } else { 0.56 }) * p))
                .add_stop(0.78, with_alpha(sc_col, (if cs.dark { 0.58 } else { 0.72 }) * p))
                .add_stop(1.0, with_alpha(sc_col, (if cs.dark { 0.72 } else { 0.80 }) * p))
        } else {
            iced::gradient::Linear::new(std::f32::consts::PI)
                .add_stop(0.0, with_alpha(sc_col, (if cs.dark { 0.16 } else { 0.24 }) * p))
                .add_stop(0.14, Color::TRANSPARENT)
                .add_stop(0.46, Color::TRANSPARENT)
                .add_stop(0.62, with_alpha(sc_col, (if cs.dark { 0.40 } else { 0.58 }) * p))
                .add_stop(1.0, with_alpha(sc_col, (if cs.dark { 0.82 } else { 0.88 }) * p))
        };
        bg_layers.push(
            container(Space::new().width(Length::Fill).height(Length::Fill))
                .style(move |_| container::Style {
                    background: Some(Background::Gradient(iced::Gradient::Linear(grad))),
                    ..container::Style::default()
                })
                .into(),
        );
    } else {
        // Material / Lean blurred artwork backdrop + 3-stop vertical scrim
        if let Some(b) = app.blur_backdrop.as_ref() {
            bg_layers.push(
                image(b.clone())
                    .width(Length::Fill)
                    .height(Length::Fill)
                    .content_fit(ContentFit::Cover)
                    .opacity((if cs.dark { 0.78 } else { 0.36 }) * p)
                    .into(),
            );
        }
        let sc_top = lerp_color(cs.surface, cs.primary_container, if cs.dark { 0.36 } else { 0.24 });
        let sc_bot = lerp_color(cs.surface_lowest, cs.primary_container, if cs.dark { 0.16 } else { 0.12 });
        let grad = iced::gradient::Linear::new(std::f32::consts::PI)
            .add_stop(0.0, with_alpha(sc_top, (if cs.dark { 0.48 } else { 0.68 }) * p))
            .add_stop(0.52, with_alpha(sc_top, (if cs.dark { 0.72 } else { 0.84 }) * p))
            .add_stop(1.0, with_alpha(sc_bot, 0.94 * p));
        bg_layers.push(
            container(Space::new().width(Length::Fill).height(Length::Fill))
                .style(move |_| container::Style {
                    background: Some(Background::Gradient(iced::Gradient::Linear(grad))),
                    ..container::Style::default()
                })
                .into(),
        );
    }

    // Pause / Scrub backdrop dim veil
    let dim_a = (if cs.dark { 0.28 } else { 0.10 }) * app.pause_dim_spring.value.clamp(0.0, 1.0) * p;
    if dim_a > 0.005 {
        bg_layers.push(
            container(Space::new().width(Length::Fill).height(Length::Fill))
                .style(move |_| container::Style {
                    background: Some(Background::Color(Color::from_rgba(0.0, 0.0, 0.0, dim_a))),
                    ..container::Style::default()
                })
                .into(),
        );
    }

    // Live 144–240 Hz PC-Dense Audio Spectrum Backdrop (dotMatrix strictly owned by `player_ctrl_theme`!)
    if prefs.spectrum_enabled && p > 0.2 {
        bg_layers.push(
            container(spectrum_widget(SpectrumCanvas {
                live: &app.spec_live,
                trail1: &app.spec_t1,
                trail2: &app.spec_t2,
                trail3: &app.spec_t3,
                accent: if is_ev_ctrl { cs.on_surface } else { cs.primary },
                dot_matrix: is_ev_ctrl,
                motion_blur: prefs.spectrum_motion_blur,
                gap_pct: prefs.spectrum_gap,
                height_pct: prefs.spectrum_height,
                opacity_pct: prefs.spectrum_opacity,
            }))
            .width(Length::Fill)
            .height(Length::Fill)
            .padding(Padding { top: app.win_size.height * 0.42, right: 0.0, bottom: 0.0, left: 0.0 })
            .into(),
        );
    }

    // ------------------------------------------------------------------
    // 2) Top Header Bar (↓ | 再生中 / Queue Title | EQ / Output / More)
    // ------------------------------------------------------------------
    let top_header = row![
        icon_btn(icons::DOWN, 40.0, 24.0, Color::TRANSPARENT, cs.on_surface, 20.0, None, Message::CollapsePlayer),
        column![
            text("再生中").size(11.5).font(ctrl_font).color(with_alpha(cs.on_surface, 0.72)),
            text(if app.engine_state.queue_title.is_empty() { song.t.clone() } else { app.engine_state.queue_title.clone() })
                .size(13.5)
                .font(FONT_SANS_BOLD)
                .color(cs.on_surface),
        ]
        .width(Length::Fill)
        .align_x(Alignment::Center),
        row![
            icon_btn(
                if app.player_stage_tab == 2 { icons::SETTINGS } else { icons::EQUALIZER },
                38.0,
                20.0,
                Color::TRANSPARENT,
                if prefs.dsee_enabled || prefs.eq_enabled { cs.primary } else { cs.on_surface },
                19.0,
                None,
                Message::ToggleQuickSheet,
            ),
            icon_btn(
                if app.engine_state.output_name.is_empty() { icons::SPEAKER } else { icons::HEADPHONES },
                38.0,
                19.0,
                Color::TRANSPARENT,
                cs.on_surface,
                19.0,
                None,
                Message::OpenChipPopup(ChipPopup::Output),
            ),
        ]
        .spacing(4),
    ]
    .align_y(Alignment::Center);

    // ------------------------------------------------------------------
    // 3) Themed Jacket Widget (with Pause/Scrub shrink + 2-phase mouse swipe!)
    // ------------------------------------------------------------------
    let shrink_scale = 1.0 - 0.075 * app.pause_dim_spring.value.clamp(0.0, 1.0);
    let max_jacket = if !is_portrait {
        ((app.win_size.width * 0.44).min(app.win_size.height - 210.0)).clamp(180.0, 540.0)
    } else if app.player_stage_tab != 0 {
        54.0
    } else {
        ((app.win_size.width - 72.0).min(app.win_size.height * 0.38)).clamp(160.0, 380.0)
    };
    let jacket_sz = (max_jacket * shrink_scale).max(52.0);
    let swipe_tx = if is_solid_art { 0.0 } else { app.swipe_tx.value };

    let art_img: Element<'a, Message> = if let Some(h) = app.art_cache.get(&song.th) {
        image(h.clone())
            .width(Length::Fill)
            .height(Length::Fill)
            .content_fit(ContentFit::Cover)
            .into()
    } else {
        container(icon_svg(icons::DOUBLE_NOTE, jacket_sz * 0.32, with_alpha(cs.on_surface_variant, 0.5)))
            .width(Length::Fill)
            .height(Length::Fill)
            .align_x(Alignment::Center)
            .align_y(Alignment::Center)
            .style(move |_| container::Style {
                background: Some(Background::Color(cs.surface_highest)),
                ..container::Style::default()
            })
            .into()
    };

    let themed_jacket: Element<'a, Message> = if is_solid_art && app.solid_bleed.is_some() && !(is_portrait && app.player_stage_tab != 0) {
        // SolidBleed full-bleed composite already renders the seamless feathered jacket -> keep invisible swipe target!
        Space::new().width(Length::Fixed(jacket_sz)).height(Length::Fixed(jacket_sz)).into()
    } else if is_ev_art && !(is_portrait && app.player_stage_tab != 0) {
        // Everything Nothing OS hardware plinth: 4 corner L-brackets, 2 micro-dots, live red LED + 5-dot progress bar!
        let prog_f = if app.engine_state.dur > 0 {
            (app.display_pos_ms() as f32 / app.engine_state.dur as f32).clamp(0.0, 1.0)
        } else { 0.0 };

        container(
            stack![
                everything_plinth_widget(cs, app.engine_state.playing, prog_f),
                container(
                    container(art_img)
                        .width(Length::Fill)
                        .height(Length::Fill)
                        .clip(true)
                        .style(move |_| container::Style {
                            border: Border { radius: 14.0.into(), color: cs.outline_variant, width: 1.0 },
                            ..container::Style::default()
                        }),
                )
                .width(Length::Fill)
                .height(Length::Fill)
                .padding(Padding { top: 22.0, right: 18.0, bottom: 22.0, left: 18.0 }),
            ],
        )
        .width(Length::Fixed(jacket_sz))
        .height(Length::Fixed(jacket_sz))
        .style(move |_| container::Style {
            background: Some(Background::Color(cs.surface_container)),
            border: Border { radius: 24.0.into(), color: cs.outline, width: 1.2 },
            shadow: Shadow { color: Color::from_rgba(0.0, 0.0, 0.0, 0.28), offset: Vector::new(0.0, 8.0), blur_radius: 22.0 },
            ..container::Style::default()
        })
        .into()
    } else {
        let art_rad = if is_portrait && app.player_stage_tab != 0 {
            10.0
        } else if is_lean_art || is_solid_art {
            0.0
        } else {
            28.0
        };
        let border_c = if is_lean_art { with_alpha(cs.on_surface, 0.26) } else { Color::TRANSPARENT };
        container(art_img)
            .width(Length::Fixed(jacket_sz))
            .height(Length::Fixed(jacket_sz))
            .clip(true)
            .style(move |_| container::Style {
                border: Border { radius: art_rad.into(), color: border_c, width: if is_lean_art { 1.0 } else { 0.0 } },
                shadow: Shadow { color: Color::from_rgba(0.0, 0.0, 0.0, 0.34), offset: Vector::new(0.0, 10.0), blur_radius: 24.0 },
                ..container::Style::default()
            })
            .into()
    };

    // Interactive swipe gesture wrapper + horizontal translation pad for 2-phase swipe animation!
    let pad_l = swipe_tx.max(0.0);
    let pad_r = (-swipe_tx).max(0.0);
    let swipeable_jacket = mouse_area(
        container(themed_jacket)
            .padding(Padding { top: 0.0, right: pad_r, bottom: 0.0, left: pad_l }),
    )
    .on_press(Message::JacketDragStart)
    .on_move(Message::JacketDragMove)
    .on_release(Message::JacketDragEnd);

    // ------------------------------------------------------------------
    // 4) Controls Column (100% owned by `player_ctrl_theme`!)
    // ------------------------------------------------------------------
    let liked = app.engine_state.liked_ids.iter().any(|id| id == &song.v);
    let title_block = row![
        column![
            text(song.t.clone())
                .size(if app.player_stage_tab != 0 { 18.0 } else { 25.0 })
                .font(if is_ev_ctrl { FONT_MONO } else if is_lean_ctrl { FONT_SANS } else { FONT_SANS_BOLD })
                .color(cs.on_surface),
            text(song.display_artist())
                .size(if app.player_stage_tab != 0 { 13.0 } else { 15.5 })
                .font(FONT_SANS)
                .color(cs.on_surface_variant),
        ]
        .spacing(3)
        .width(Length::Fill),
        row![
            icon_btn(
                if liked { icons::FAV } else { icons::FAV_O },
                38.0,
                21.0,
                Color::TRANSPARENT,
                if liked { if is_ev_ctrl { NOTHING_RED } else { cs.primary } } else { cs.on_surface_variant },
                19.0,
                None,
                Message::ToggleLike(song.clone(), !liked),
            ),
            icon_btn(icons::PLAYLIST_ADD, 38.0, 20.0, Color::TRANSPARENT, cs.on_surface_variant, 19.0, None, Message::AddToQueue(song.clone())),
        ]
        .spacing(4),
    ]
    .align_y(Alignment::Center);

    // 3-Chip Row (Output Device | Source Badge | Live Real-Time Rolling BPM Odometer!)
    let chip_bg = if is_ev_ctrl { cs.surface_container } else { with_alpha(cs.surface_high, 0.58) };
    let chip_border = if is_ev_ctrl { Some(cs.outline) } else { None };
    let dev_label = if app.engine_state.output_name.is_empty() {
        "システム出力".to_string()
    } else {
        app.engine_state.output_name.chars().take(18).collect()
    };

    let dev_ic = if app.engine_state.output_name.is_empty() { icons::SPEAKER } else { icons::HEADPHONES };
    let mut chips = row![
        button(
            row![
                icon_svg(dev_ic, 14.0, if is_ev_ctrl { NOTHING_RED } else { cs.on_surface }),
                text(dev_label).size(12.0).font(ctrl_font).color(cs.on_surface),
            ]
            .spacing(6)
            .align_y(Alignment::Center),
        )
        .padding(Padding::from([6, 11]))
        .style(move |_t, status| button::Style {
            background: Some(Background::Color(if matches!(status, button::Status::Hovered) {
                lerp_color(chip_bg, Color::WHITE, 0.08)
            } else {
                chip_bg
            })),
            text_color: cs.on_surface,
            border: Border { color: chip_border.unwrap_or(Color::TRANSPARENT), width: if chip_border.is_some() { 1.0 } else { 0.0 }, radius: 99.0.into() },
            shadow: Shadow::default(),
            snap: true,
        })
        .on_press(Message::OpenChipPopup(ChipPopup::Output)),
    ]
    .spacing(8)
    .align_y(Alignment::Center);

    if prefs.show_source_chip && !song.player_chip.is_empty() {
        let src_ic = if song.is_local() { icons::FOLDER } else if song.is_soundcloud() { icons::CLOUD } else { icons::DOUBLE_NOTE };
        chips = chips.push(
            container(
                row![
                    icon_svg(src_ic, 13.5, cs.on_surface_variant),
                    text(song.player_chip.clone()).size(12).font(ctrl_font).color(cs.on_surface),
                ]
                .spacing(5)
                .align_y(Alignment::Center),
            )
            .padding(Padding::from([6, 11]))
            .style(move |_| container::Style {
                background: Some(Background::Color(chip_bg)),
                border: Border { color: chip_border.unwrap_or(Color::TRANSPARENT), width: if chip_border.is_some() { 1.0 } else { 0.0 }, radius: 99.0.into() },
                ..container::Style::default()
            }),
        );
    }
    chips = chips.push(Space::new().width(Length::Fill));

    if let Some(bpm_val) = app.live_bpm_val {
        let is_est = app.live_bpm_est;
        let bpm_fg = if is_est { AMBER_WARN } else { cs.on_surface };
        let bpm_ic_col = if is_est { AMBER_WARN } else if is_ev_ctrl { NOTHING_RED } else { cs.primary };
        let bpm_btn = button(
            row![
                icon_svg(if is_est { icons::WARNING } else { icons::DOUBLE_NOTE }, 14.0, bpm_ic_col),
                odometer_widget(
                    OdometerCanvas {
                        display_value: app.bpm_odo_spring.value.max(1.0),
                        suffix: " BPM".into(),
                        font_size: 12.0,
                        color: bpm_fg,
                        suffix_color: with_alpha(bpm_fg, 0.88),
                    },
                    64.0,
                    18.0,
                ),
            ]
            .spacing(5)
            .align_y(Alignment::Center),
        )
        .padding(Padding::from([5, 11]))
        .style(move |_t, status| button::Style {
            background: Some(Background::Color(if matches!(status, button::Status::Hovered) {
                lerp_color(chip_bg, Color::WHITE, 0.08)
            } else {
                chip_bg
            })),
            text_color: bpm_fg,
            border: Border { color: chip_border.unwrap_or(Color::TRANSPARENT), width: if chip_border.is_some() { 1.0 } else { 0.0 }, radius: 99.0.into() },
            shadow: Shadow::default(),
            snap: true,
        })
        .on_press(Message::OpenChipPopup(ChipPopup::Bpm));
        let _ = bpm_val;
        chips = chips.push(bpm_btn);
    }

    // Multi-Theme Seekbar + Mobile Separated Loudness Waveform + Live Timestamps
    let disp_pos = app.display_pos_ms();
    let dur_ms = app.engine_state.dur.max(1);
    let prog_frac = (disp_pos as f32 / dur_ms as f32).clamp(0.0, 1.0);
    let seekbar = seekbar_widget(
        SeekbarProgram {
            progress: prog_frac,
            buffered: app.engine_state.buf,
            is_playing: app.engine_state.playing,
            wave_phase: app.wave_phase,
            waveform: app.engine_state.waveform.as_deref(),
            show_waveform: prefs.seek_waveform && app.player_stage_tab == 0,
            waveform_pos: prefs.seek_waveform_pos,
            pw,
            scheme: cs,
            on_scrub: Box::new(|f, done| Message::SeekScrub(f, done)),
        },
        if prefs.seek_waveform && app.player_stage_tab == 0 { 48.0 } else { 36.0 },
    );

    let timestamps = row![
        text(fmt_time_ms(disp_pos)).size(11.5).font(FONT_MONO).color(cs.on_surface_variant),
        Space::new().width(Length::Fill),
        text(fmt_time_ms(app.engine_state.dur)).size(11.5).font(FONT_MONO).color(cs.on_surface_variant),
    ]
    .padding(Padding::from([0, 6]));

    // 5-Button Transport Row (owned 100% by `player_ctrl_theme`!)
    let edge_active = if is_ev_ctrl { NOTHING_RED } else { cs.primary };
    let skip_bg = if is_solid_ctrl || is_lean_ctrl {
        Color::TRANSPARENT
    } else if is_ev_ctrl {
        if cs.dark { Color::from_rgb8(237, 237, 237) } else { Color::from_rgb8(20, 20, 22) }
    } else {
        cs.secondary_container
    };
    let skip_fg = if is_solid_ctrl || is_lean_ctrl {
        cs.on_surface
    } else if is_ev_ctrl {
        if cs.dark { Color::from_rgb8(13, 14, 16) } else { Color::WHITE }
    } else {
        cs.on_secondary_container
    };
    let play_bg = if is_solid_ctrl || is_lean_ctrl {
        Color::TRANSPARENT
    } else if is_ev_ctrl {
        NOTHING_RED
    } else {
        cs.primary
    };
    let play_fg = if is_ev_ctrl {
        Color::WHITE
    } else if is_solid_ctrl || is_lean_ctrl {
        cs.on_surface
    } else {
        cs.on_primary
    };
    let play_sz = if app.player_stage_tab != 0 { 54.0 } else { 68.0 };
    let skip_sz = if app.player_stage_tab != 0 { 42.0 } else { 50.0 };
    let play_rad = if is_mat_ctrl && app.engine_state.playing { play_sz * 0.34 } else { play_sz * 0.5 };
    let lean_ring = if is_lean_ctrl { Some(with_alpha(cs.on_surface, 0.78)) } else { None };

    let transport = row![
        icon_btn(
            icons::SHUFFLE,
            38.0,
            19.0,
            if app.engine_state.shuffle { with_alpha(edge_active, 0.18) } else { Color::TRANSPARENT },
            if app.engine_state.shuffle { edge_active } else { cs.on_surface_variant },
            19.0,
            None,
            Message::ToggleShuffle,
        ),
        Space::new().width(Length::Fill),
        row![
            icon_btn(icons::PREV, skip_sz, if is_solid_ctrl { skip_sz * 0.60 } else { skip_sz * 0.48 }, skip_bg, skip_fg, skip_sz * 0.5, lean_ring, Message::PrevTrack),
            icon_btn(
                if app.engine_state.playing { icons::PAUSE } else { icons::PLAY },
                play_sz,
                if is_solid_ctrl { play_sz * 0.64 } else { play_sz * 0.46 },
                play_bg,
                play_fg,
                play_rad,
                lean_ring,
                Message::TogglePlay,
            ),
            icon_btn(icons::NEXT, skip_sz, if is_solid_ctrl { skip_sz * 0.60 } else { skip_sz * 0.48 }, skip_bg, skip_fg, skip_sz * 0.5, lean_ring, Message::NextTrack),
        ]
        .spacing(16)
        .align_y(Alignment::Center),
        Space::new().width(Length::Fill),
        icon_btn(
            if app.engine_state.repeat == "ONE" { icons::REPEAT_ONE } else { icons::REPEAT },
            38.0,
            19.0,
            if app.engine_state.repeat != "OFF" { with_alpha(edge_active, 0.18) } else { Color::TRANSPARENT },
            if app.engine_state.repeat != "OFF" { edge_active } else { cs.on_surface_variant },
            19.0,
            None,
            Message::CycleRepeat,
        ),
    ]
    .align_y(Alignment::Center);

    // Bottom Stage Tab Strip (`次に再生` | `歌詞` | `関連` — 110px slots × 42px pill, owned by `player_ctrl_theme`!)
    let stage_tabs = [(1, "次に再生", icons::QUEUE), (2, "歌詞", icons::LYRICS), (3, "関連", icons::EXPLORE)];
    let mut tab_strip = row![].spacing(4).align_y(Alignment::Center);
    for (id, label, ic) in stage_tabs {
        let sel = app.player_stage_tab == id;
        let bg = if sel {
            if is_ev_ctrl { cs.inverse_surface } else { cs.primary_container }
        } else {
            Color::TRANSPARENT
        };
        let fg = if sel {
            if is_ev_ctrl { cs.inverse_on_surface } else { cs.on_primary_container }
        } else {
            with_alpha(cs.on_surface, 0.86)
        };
        tab_strip = tab_strip.push(
            button(
                container(
                    row![icon_svg(ic, 16.0, fg), text(label).size(12.5).font(ctrl_font).color(fg)]
                        .spacing(6)
                        .align_y(Alignment::Center),
                )
                .width(Length::Fill)
                .height(Length::Fill)
                .align_x(Alignment::Center)
                .align_y(Alignment::Center),
            )
            .width(Length::Fixed(108.0))
            .height(Length::Fixed(34.0))
            .padding(0)
            .style(move |_t, status| {
                let fill = if sel { bg } else if matches!(status, button::Status::Hovered) { with_alpha(cs.on_surface, 0.08) } else { Color::TRANSPARENT };
                button::Style {
                    background: if fill.a > 0.005 { Some(Background::Color(fill)) } else { None },
                    text_color: fg,
                    border: Border { radius: 99.0.into(), ..Border::default() },
                    shadow: Shadow::default(),
                    snap: true,
                }
            })
            .on_press(Message::TogglePlayerStage(id)),
        );
    }
    let stage_strip_box = container(tab_strip)
        .height(Length::Fixed(42.0))
        .padding(4)
        .align_y(Alignment::Center)
        .style(move |_| container::Style {
            background: if is_solid_ctrl {
                None
            } else if is_ev_ctrl {
                Some(Background::Color(cs.surface_container))
            } else {
                Some(frosted_surface_bg(with_alpha(cs.surface_high, 0.68), cs.dark, prefs.blur))
            },
            border: Border {
                color: if is_ev_ctrl { cs.outline } else { Color::TRANSPARENT },
                width: if is_ev_ctrl { 1.0 } else { 0.0 },
                radius: 99.0.into(),
            },
            ..container::Style::default()
        });

    // Responsive 50% | 50% Landscape vs Mobile Portrait Body (including Portrait 50px mini-jacket drawer header!)
    let (active_header, main_body): (Element<'a, Message>, Element<'a, Message>) = if !is_portrait {
        let mut ctrl_col = column![].spacing(10).align_x(Alignment::Center);
        if app.player_stage_tab != 0 {
            ctrl_col = ctrl_col.push(container(view_inline_stage(app, cs, song)).width(Length::Fill).height(Length::Fill));
        } else {
            ctrl_col = ctrl_col.push(Space::new().height(Length::Fill));
        }
        let mut core_ctrl = column![title_block].spacing(10).max_width(560.0);
        if app.player_stage_tab == 0 {
            core_ctrl = core_ctrl.push(chips);
        }
        core_ctrl = core_ctrl.push(column![seekbar, timestamps].spacing(2)).push(transport);
        ctrl_col = ctrl_col.push(core_ctrl);
        if app.player_stage_tab == 0 {
            ctrl_col = ctrl_col.push(Space::new().height(Length::Fill));
        }
        ctrl_col = ctrl_col.push(stage_strip_box);

        let body = row![
            container(swipeable_jacket)
                .width(Length::FillPortion(1))
                .height(Length::Fill)
                .align_x(Alignment::Center)
                .align_y(Alignment::Center),
            container(ctrl_col)
                .width(Length::FillPortion(1))
                .height(Length::Fill)
                .padding(Padding { top: 0.0, right: 8.0, bottom: 0.0, left: 16.0 })
                .align_x(Alignment::Center),
        ]
        .height(Length::Fill)
        .into();
        (top_header.into(), body)
    } else if app.player_stage_tab != 0 {
        // Mobile Portrait Drawer Mode: 58px compact header with 50px mini jacket + full inline Queue/Lyrics/Related!
        let mini_art: Element<'a, Message> = if let Some(h) = app.art_cache.get(&song.th) {
            container(image(h.clone()).width(Length::Fixed(50.0)).height(Length::Fixed(50.0)).content_fit(ContentFit::Cover))
                .width(Length::Fixed(50.0))
                .height(Length::Fixed(50.0))
                .clip(true)
                .style(|_| container::Style { border: Border { radius: 10.0.into(), ..Border::default() }, ..container::Style::default() })
                .into()
        } else {
            container(icon_svg(icons::NOTE, 20.0, cs.on_surface_variant))
                .width(Length::Fixed(50.0))
                .height(Length::Fixed(50.0))
                .align_x(Alignment::Center)
                .align_y(Alignment::Center)
                .style(move |_| container::Style { background: Some(Background::Color(cs.surface_highest)), border: Border { radius: 10.0.into(), ..Border::default() }, ..container::Style::default() })
                .into()
        };
        let mini_header = row![
            mini_art,
            column![
                text(song.t.clone()).size(17.5).font(FONT_SANS_BOLD).color(cs.on_surface).wrapping(text::Wrapping::None),
                text(song.display_artist()).size(13.5).font(FONT_SANS).color(cs.on_surface_variant).wrapping(text::Wrapping::None),
            ]
            .spacing(2)
            .width(Length::Fill)
            .clip(true),
            icon_btn(if app.player_stage_tab == 2 { icons::SETTINGS } else { icons::EQUALIZER }, 40.0, 20.0, Color::TRANSPARENT, cs.on_surface, 20.0, None, Message::ToggleQuickSheet),
            icon_btn(icons::DOWN, 40.0, 22.0, Color::TRANSPARENT, cs.on_surface, 20.0, None, Message::TogglePlayerStage(app.player_stage_tab)),
        ]
        .spacing(12)
        .height(Length::Fixed(58.0))
        .align_y(Alignment::Center);

        let body = column![
            container(view_inline_stage(app, cs, song)).width(Length::Fill).height(Length::Fill),
            column![
                column![seekbar, timestamps].spacing(2),
                transport,
                stage_strip_box,
            ]
            .spacing(10)
            .max_width(520.0)
            .align_x(Alignment::Center),
        ]
        .spacing(10)
        .align_x(Alignment::Center)
        .height(Length::Fill)
        .into();
        (mini_header.into(), body)
    } else {
        // Mobile Portrait Normal Mode: Centered Jacket + Meta/Chips + Seekbar + Transport + Pill Tabs
        let body = column![
            container(swipeable_jacket)
                .width(Length::Fill)
                .height(Length::Fill)
                .align_x(Alignment::Center)
                .align_y(Alignment::Center),
            column![
                title_block,
                chips,
                column![seekbar, timestamps].spacing(2),
                transport,
                stage_strip_box,
            ]
            .spacing(10)
            .max_width(520.0)
            .align_x(Alignment::Center),
        ]
        .spacing(8)
        .align_x(Alignment::Center)
        .height(Length::Fill)
        .into();
        (top_header.into(), body)
    };

    let side_pad = if is_portrait { 20.0 } else { 28.0 };
    let foreground = container(
        column![active_header, main_body]
            .spacing(6)
            .width(Length::Fill)
            .height(Length::Fill),
    )
    .width(Length::Fill)
    .height(Length::Fill)
    .padding(Padding { top: 44.0, right: side_pad, bottom: 86.0, left: side_pad });

    bg_layers.push(foreground.into());

    // Optional ChipMorphPopup Overlay (Output Device / BPM & Key Details)
    if let Some(kind) = app.chip_popup {
        bg_layers.push(view_chip_popup(app, cs, kind));
    }

    // Optional Quick DSEE/EQ or Lyrics Options Modal
    if app.show_quick_sheet {
        bg_layers.push(view_quick_sheet(app, cs));
    }

    Some(opaque(stack(bg_layers).width(Length::Fill).height(Length::Fill)).into())
}

fn view_inline_stage<'a>(app: &'a App, cs: UiScheme, song: &'a Song) -> Element<'a, Message> {
    match app.player_stage_tab {
        1 => {
            // 次に再生 (Queue)
            let mut col = column![].spacing(6);
            for (idx, s) in app.engine_state.queue.iter().enumerate() {
                let is_cur = idx as i32 == app.engine_state.queue_index;
                let bg = if is_cur { with_alpha(cs.primary_container, 0.72) } else { with_alpha(cs.surface_container, 0.48) };
                col = col.push(
                    button(
                        row![
                            text(format!("{}", idx + 1)).size(11.5).font(FONT_MONO).color(cs.on_surface_variant).width(24),
                            column![
                                text(s.t.clone()).size(13.5).font(if is_cur { FONT_SANS_BOLD } else { FONT_SANS }).color(if is_cur { cs.on_primary_container } else { cs.on_surface }),
                                text(s.display_artist()).size(11.5).font(FONT_SANS).color(cs.on_surface_variant),
                            ].width(Length::Fill),
                            text(fmt_time_ms(s.d as i64 * 1000)).size(11.5).font(FONT_MONO).color(cs.on_surface_variant),
                        ]
                        .spacing(8)
                        .align_y(Alignment::Center),
                    )
                    .width(Length::Fill)
                    .padding(Padding::from([8, 12]))
                    .style(move |_t, status| button::Style {
                        background: Some(Background::Color(if matches!(status, button::Status::Hovered) {
                            lerp_color(bg, Color::WHITE, 0.06)
                        } else { bg })),
                        text_color: cs.on_surface,
                        border: Border { radius: 12.0.into(), ..Border::default() },
                        shadow: Shadow::default(),
                        snap: true,
                    })
                    .on_press(Message::QueueJump(idx)),
                );
            }
            scrollable(col.padding(Padding::from([4, 6]))).height(Length::Fill).into()
        }
        2 => {
            // 歌詞 (Exact enlarged Java PC lyrics sizes: Synced 26/32/38/44px Bold, Plain 20/24/28/32px!)
            let tw = app.active_app_weights();
            let scale: f32 = match app.engine_state.prefs.lyrics_font_size {
                0 => 26.0,
                1 => 32.0,
                2 => 38.0,
                _ => 44.0,
            };
            let plain_scale: f32 = match app.engine_state.prefs.lyrics_font_size {
                0 => 20.0,
                1 => 24.0,
                2 => 28.0,
                _ => 32.0,
            };
            let align_x = if app.engine_state.prefs.lyrics_center_align { Alignment::Center } else { Alignment::Start };
            let mut col = column![].spacing(16).align_x(align_x);
            if let Some(lyr) = app.engine_state.lyrics.as_ref() {
                col = col.push(
                    row![
                        container(text(lyr.format_label.clone()).size(11.5).font(FONT_MONO).color(cs.on_surface_variant))
                            .padding(Padding::from([4, 10]))
                            .style(move |_| container::Style {
                                background: Some(Background::Color(with_alpha(cs.surface_high, 0.55))),
                                border: Border { radius: 99.0.into(), ..Border::default() },
                                ..container::Style::default()
                            }),
                        Space::new().width(Length::Fill),
                        pill_btn("ローカル .lrc".into(), Some(icons::FOLDER), false, false, cs, tw, Message::PickLrcFile),
                    ]
                    .align_y(Alignment::Center),
                );
                if lyr.synced && !lyr.lines.is_empty() {
                    let pos = app.display_pos_ms();
                    let active_idx = lyr.lines.iter().rposition(|l| pos >= l.s).unwrap_or(0);
                    for (i, ln) in lyr.lines.iter().enumerate() {
                        let is_act = i == active_idx;
                        let is_past = i < active_idx;
                        let col_txt = if is_act {
                            cs.on_surface
                        } else if is_past {
                            with_alpha(cs.on_surface, 0.30)
                        } else {
                            with_alpha(cs.on_surface, 0.48)
                        };
                        let line_txt = if ln.t.trim().is_empty() { "♪" } else { ln.t.as_str() };
                        col = col.push(
                            button(
                                text(line_txt)
                                    .size(if is_act { scale } else { scale * 0.86 })
                                    .font(FONT_SANS_BOLD)
                                    .color(col_txt),
                            )
                            .width(Length::Fill)
                            .padding(Padding::from([4, 6]))
                            .style(move |_t, _| button::Style {
                                background: None,
                                text_color: col_txt,
                                border: Border::default(),
                                shadow: Shadow::default(),
                                snap: true,
                            })
                            .on_press(Message::SeekMs(ln.s)),
                        );
                    }
                } else if !lyr.plain_text.is_empty() {
                    col = col.push(text(lyr.plain_text.clone()).size(plain_scale).font(FONT_SANS).color(cs.on_surface));
                }
            } else {
                col = col.push(
                    column![
                        text(if app.engine_state.lyrics_resolved { "歌詞が見つかりませんでした" } else { "歌詞を検索中…" })
                            .size(16)
                            .font(FONT_SANS_BOLD)
                            .color(cs.on_surface_variant),
                        pill_btn("ローカル .lrc を読み込む".into(), Some(icons::FOLDER), false, true, cs, tw, Message::PickLrcFile),
                    ]
                    .spacing(12)
                    .align_x(Alignment::Center),
                );
            }
            let _ = song;
            scrollable(col.padding(Padding { top: 8.0, right: 12.0, bottom: 140.0, left: 12.0 })).height(Length::Fill).into()
        }
        _ => {
            // 関連トラック
            let mut col = column![].spacing(10);
            if app.related_shelves.is_empty() {
                col = col.push(text("関連曲を読み込み中…").size(14).color(cs.on_surface_variant));
            } else {
                for sh in &app.related_shelves {
                    if !sh.title.is_empty() {
                        col = col.push(text(sh.title.clone()).size(14).font(FONT_SANS_BOLD).color(cs.on_surface));
                    }
                    let songs: Vec<Song> = sh.items.iter().filter_map(|i| i.as_song()).collect();
                    for (idx, sg) in songs.iter().take(12).enumerate() {
                        let q_songs = songs.clone();
                        let q_title = sh.title.clone();
                        col = col.push(
                            button(
                                row![
                                    column![
                                        text(sg.t.clone()).size(13.5).font(FONT_SANS_BOLD).color(cs.on_surface),
                                        text(sg.display_artist()).size(11.5).color(cs.on_surface_variant),
                                    ].width(Length::Fill),
                                    icon_svg(icons::PLAY, 16.0, cs.primary),
                                ]
                                .align_y(Alignment::Center),
                            )
                            .width(Length::Fill)
                            .padding(Padding::from([8, 12]))
                            .style(move |_t, status| button::Style {
                                background: Some(Background::Color(with_alpha(
                                    cs.surface_container,
                                    if matches!(status, button::Status::Hovered) { 0.85 } else { 0.55 },
                                ))),
                                text_color: cs.on_surface,
                                border: Border { radius: 12.0.into(), ..Border::default() },
                                shadow: Shadow::default(),
                                snap: true,
                            })
                            .on_press(Message::PlayQueue(q_songs, idx, q_title)),
                        );
                    }
                }
            }
            scrollable(col.padding(Padding::from([4, 6]))).height(Length::Fill).into()
        }
    }
}

fn view_chip_popup<'a>(app: &'a App, cs: UiScheme, kind: ChipPopup) -> Element<'a, Message> {
    let card_bg = lerp_color(cs.surface_high, cs.primary_container, 0.18);
    let content: Element<'a, Message> = match kind {
        ChipPopup::Output => {
            let mut devs = column![].spacing(6);
            let mut all_opts: Vec<Option<String>> = vec![None];
            for o in &app.engine_state.outputs {
                all_opts.push(Some(o.clone()));
            }
            for dev in all_opts.into_iter().take(8) {
                let sel = match &dev {
                    None => app.engine_state.output_name.is_empty(),
                    Some(n) => &app.engine_state.output_name == n,
                };
                let label = dev.clone().unwrap_or_else(|| "システム出力（既定）".into());
                devs = devs.push(
                    button(
                        row![
                            icon_svg(if dev.is_some() { icons::HEADPHONES } else { icons::SPEAKER }, 17.0, if sel { cs.on_primary_container } else { cs.on_surface_variant }),
                            text(label).size(13.5).font(if sel { FONT_SANS_BOLD } else { FONT_SANS }).color(if sel { cs.on_primary_container } else { cs.on_surface }).width(Length::Fill),
                            if sel { icon_svg(icons::CHECK, 16.0, cs.on_primary_container) } else { Space::new().width(16).into() },
                        ]
                        .spacing(10)
                        .align_y(Alignment::Center),
                    )
                    .width(Length::Fill)
                    .padding(Padding::from([10, 12]))
                    .style(move |_t, _| button::Style {
                        background: Some(Background::Color(if sel { cs.primary_container } else { with_alpha(cs.surface_container, 0.72) })),
                        text_color: cs.on_surface,
                        border: Border { radius: 14.0.into(), ..Border::default() },
                        shadow: Shadow::default(),
                        snap: true,
                    })
                    .on_press(Message::SetOutput(dev)),
                );
            }
            column![
                row![
                    text("出力デバイスと音量").size(16.5).font(FONT_SANS_BOLD).color(cs.on_surface).width(Length::Fill),
                    icon_btn(icons::CLOSE, 30.0, 16.0, Color::TRANSPARENT, cs.on_surface_variant, 15.0, None, Message::CloseChipPopup),
                ].align_y(Alignment::Center),
                row![
                    icon_svg(icons::VOLUME_UP, 18.0, cs.primary),
                    slider(0.0..=1.0, app.engine_state.volume, Message::SetVolume).step(0.01_f32).width(Length::Fill),
                    text(format!("{}%", (app.engine_state.volume * 100.0).round() as i32)).size(12.5).font(FONT_MONO).color(cs.on_surface),
                ].spacing(10).align_y(Alignment::Center),
                scrollable(devs).height(Length::Shrink),
            ]
            .spacing(12)
            .into()
        }
        ChipPopup::Bpm => {
            let bpm_info = app.engine_state.bpm.as_ref();
            let val = app.live_bpm_val.unwrap_or(0.0);
            let is_est = app.live_bpm_est;
            let mut info_col = column![
                row![
                    text("テンポ・キー解析").size(15).font(FONT_SANS_BOLD).color(cs.on_surface_variant).width(Length::Fill),
                    icon_btn(icons::CLOSE, 30.0, 16.0, Color::TRANSPARENT, cs.on_surface_variant, 15.0, None, Message::CloseChipPopup),
                ].align_y(Alignment::Center),
                row![
                    odometer_widget(
                        OdometerCanvas {
                            display_value: app.bpm_odo_spring.value.max(1.0),
                            suffix: "".into(),
                            font_size: 42.0,
                            color: if is_est { AMBER_WARN } else { cs.on_surface },
                            suffix_color: cs.primary,
                        },
                        115.0,
                        52.0,
                    ),
                    text("BPM").size(17).font(FONT_SANS_BOLD).color(cs.primary),
                ].spacing(6).align_y(Alignment::End),
            ]
            .spacing(10);

            if let Some(b) = bpm_info {
                if !b.range_summary.is_empty() {
                    info_col = info_col.push(text(format!("BPM変化: {}（リアルタイム追従）", b.range_summary)).size(12.5).font(FONT_SANS_BOLD).color(cs.primary));
                } else if b.is_live_audio {
                    info_col = info_col.push(text("リアルタイム音声ビート追従中").size(12.5).font(FONT_SANS_BOLD).color(cs.primary));
                }
                if !b.key.is_empty() || !b.camelot.is_empty() {
                    info_col = info_col.push(text(format!("キー: {}  {}", b.key, b.camelot)).size(13.5).font(FONT_MONO).color(cs.on_surface));
                }
                info_col = info_col.push(text(format!("ソース: {}", b.source_label)).size(12).color(cs.on_surface_variant));
                if !b.caution.is_empty() {
                    info_col = info_col.push(text(b.caution.clone()).size(11.5).color(AMBER_WARN));
                }
            } else {
                info_col = info_col.push(text(format!("リアルタイム推定: {:.1} BPM", val)).size(12.5).color(cs.on_surface_variant));
            }
            info_col.into()
        }
    };

    mouse_area(
        container(
            mouse_area(
                container(content)
                    .width(Length::Fixed(372.0))
                    .padding(20)
                    .style(move |_| container::Style {
                        background: Some(Background::Color(card_bg)),
                        border: Border { radius: 24.0.into(), color: with_alpha(cs.outline, 0.45), width: 1.0 },
                        shadow: Shadow { color: Color::from_rgba(0.0, 0.0, 0.0, 0.42), offset: Vector::new(0.0, 12.0), blur_radius: 28.0 },
                        ..container::Style::default()
                    }),
            )
            .on_press(Message::Noop),
        )
        .width(Length::Fill)
        .height(Length::Fill)
        .align_x(Alignment::Center)
        .align_y(Alignment::Center)
        .style(|_| container::Style {
            background: Some(Background::Color(Color::from_rgba(0.0, 0.0, 0.0, 0.54))),
            ..container::Style::default()
        }),
    )
    .on_press(Message::CloseChipPopup)
    .into()
}

fn view_quick_sheet<'a>(app: &'a App, cs: UiScheme) -> Element<'a, Message> {
    let p = &app.engine_state.prefs;
    let tw = app.active_app_weights();
    let body: Element<'a, Message> = if app.player_stage_tab == 2 {
        // Lyrics Display Options
        column![
            row![
                text("歌詞の表示設定").size(17).font(FONT_SANS_BOLD).color(cs.on_surface).width(Length::Fill),
                icon_btn(icons::CLOSE, 30.0, 16.0, Color::TRANSPARENT, cs.on_surface_variant, 15.0, None, Message::ToggleQuickSheet),
            ].align_y(Alignment::Center),
            row![
                text("中央揃え").size(14).color(cs.on_surface).width(Length::Fill),
                pill_btn(if p.lyrics_center_align { "オン".into() } else { "オフ".into() }, None, p.lyrics_center_align, !p.lyrics_center_align, cs, tw, Message::SetPrefBool("lyrics_center_align", !p.lyrics_center_align)),
            ].align_y(Alignment::Center),
            text("文字サイズ").size(13).color(cs.on_surface_variant),
            m3_connected_group(&["小", "標準", "大", "特大"], p.lyrics_font_size.clamp(0, 3) as usize, cs, tw, |i| Message::SetPrefInt("lyrics_font_size", i as i32)),
            row![
                pill_btn("ローカル .lrc を読込".into(), Some(icons::FOLDER), false, true, cs, tw, Message::PickLrcFile),
                pill_btn("再取得".into(), Some(icons::REFRESH), false, false, cs, tw, Message::ReloadLyrics),
            ].spacing(8),
        ]
        .spacing(14)
        .into()
    } else {
        // Quick DSEE & EQ Sheet
        column![
            row![
                text("サウンドエフェクト").size(17).font(FONT_SANS_BOLD).color(cs.on_surface).width(Length::Fill),
                icon_btn(icons::CLOSE, 30.0, 16.0, Color::TRANSPARENT, cs.on_surface_variant, 15.0, None, Message::ToggleQuickSheet),
            ].align_y(Alignment::Center),
            row![
                text("DSEE 高音質補完").size(14).font(FONT_SANS_BOLD).color(cs.on_surface).width(Length::Fill),
                pill_btn(if p.dsee_enabled { "オン".into() } else { "オフ".into() }, None, p.dsee_enabled, !p.dsee_enabled, cs, tw, Message::SetPrefBool("dsee_enabled", !p.dsee_enabled)),
            ].align_y(Alignment::Center),
            m3_connected_group(&["ナチュラル", "クリア", "ダイナミック"], p.dsee_mode.clamp(0, 2) as usize, cs, tw, |i| Message::SetPrefInt("dsee_mode", i as i32)),
            row![
                text("イコライザー").size(14).font(FONT_SANS_BOLD).color(cs.on_surface).width(Length::Fill),
                pill_btn(if p.eq_enabled { "オン".into() } else { "オフ".into() }, None, p.eq_enabled, !p.eq_enabled, cs, tw, Message::SetPrefBool("eq_enabled", !p.eq_enabled)),
            ].align_y(Alignment::Center),
            pill_btn("詳細イコライザー設定を開く".into(), Some(icons::EQUALIZER), false, true, cs, tw, Message::OpenEqSettings),
        ]
        .spacing(12)
        .into()
    };

    mouse_area(
        container(
            mouse_area(
                container(body)
                    .width(Length::Fixed(420.0))
                    .padding(22)
                    .style(move |_| container::Style {
                        background: Some(Background::Color(cs.surface_high)),
                        border: Border { radius: 24.0.into(), ..Border::default() },
                        shadow: Shadow { color: Color::from_rgba(0.0, 0.0, 0.0, 0.42), offset: Vector::new(0.0, 12.0), blur_radius: 28.0 },
                        ..container::Style::default()
                    }),
            )
            .on_press(Message::Noop),
        )
        .width(Length::Fill)
        .height(Length::Fill)
        .align_x(Alignment::Center)
        .align_y(Alignment::Center)
        .style(|_| container::Style {
            background: Some(Background::Color(Color::from_rgba(0.0, 0.0, 0.0, 0.54))),
            ..container::Style::default()
        }),
    )
    .on_press(Message::ToggleQuickSheet)
    .into()
}
