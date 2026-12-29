//! Material 3 Expressive Full Now Playing Screen:
//! - Wrapped in GPU `MorphShell` blooming continuously out of PlayBar's exact dock rect!
//! - Blurred artwork backdrop + 3-stop Material tint scrim + 144Hz `MaterialSpectrum`
//! - 50/50 Landscape & authentic Mobile Portrait (with `50px` mini-jacket drawer header)
//! - `SwipeDeck` velocity-tracked mouse swipe on Jacket + 2-phase fling + pause/scrub shrink
//! - `MaterialSeekbar` (wavy active track + separated waveform) & squircle Play morph
//! - Output Device Popup, 3D Cylindrical BPM Odometer Popup, Quick DSEE/Lyrics Sheet
//! - Hidden Subeana ("全て歌詞の所為です。") lyrics font Easter egg (`FONT_SUBEANA` = `GenZenGothic Kai`, upright)

use crate::chrome::{
    filter_pill, icon_btn, icon_svg, m3_segmented, pill_btn, playbar_origin_rect,
};
use crate::material::{
    AMBER_WARN, FONT_MONO, FONT_SANS, FONT_SANS_BOLD, FONT_SUBEANA, MaterialScheme,
    MaterialSeekbar, MaterialSpectrum, OdometerCanvas, frosted_bg, icons, lerp_color,
    odometer_widget, seekbar_widget, spectrum_widget, switch_widget, with_alpha,
};
use crate::model::{MediaItem, Song, fmt_time_ms};
use crate::motion::{LiquidTabPill, MorphShell, MotionBox, SmoothScroll, SwipeDeck};
use crate::screens::{art_thumb, media_card, song_row};
use crate::{App, Message, PlayerPopup, PlayerSubTab};
use iced::widget::{Space, button, column, container, image, mouse_area, opaque, row, stack, text};
use iced::{
    Alignment, Background, Border, Color, ContentFit, Element, Gradient, Length, Padding, Shadow,
    Vector, gradient,
};
use std::f32::consts::PI;

pub fn view_player<'a>(app: &'a App) -> Option<Element<'a, Message>> {
    let p = app.expand_spring.value.clamp(0.0, 1.0);
    if p <= 0.002 {
        return None;
    }

    let ps = app.active_player_scheme();
    let prefs = &app.engine_state.prefs;
    let base_bg = lerp_color(ps.surface, ps.primary_container, if ps.dark { 0.16 } else { 0.14 });
    let pause_dim = app.pause_dim_spring.value.clamp(0.0, 1.0);
    let portrait = app.win_size.height > app.win_size.width;

    // 1) Backdrop stack: Blurred artwork + 3-stop Material vertical scrim + pause/scrub veil + 144Hz Spectrum
    let mut bg_layers = stack![
        container(Space::new().width(Length::Fill).height(Length::Fill)).style(move |_| container::Style {
            background: Some(Background::Color(base_bg)),
            ..container::Style::default()
        }),
    ];

    if let Some(h) = app.current_art_blurred_handle.as_ref().or(app.current_art_handle.as_ref()) {
        bg_layers = bg_layers.push(
            image(h.clone())
                .width(Length::Fill)
                .height(Length::Fill)
                .content_fit(ContentFit::Cover),
        );
    }

    let scrim = gradient::Linear::new(PI)
        .add_stop(0.0, with_alpha(base_bg, if ps.dark { 0.44 } else { 0.56 }))
        .add_stop(0.55, with_alpha(base_bg, if ps.dark { 0.78 } else { 0.84 }))
        .add_stop(1.0, with_alpha(base_bg, 0.95));
    bg_layers = bg_layers.push(
        container(Space::new().width(Length::Fill).height(Length::Fill)).style(move |_| container::Style {
            background: Some(Background::Gradient(Gradient::Linear(scrim))),
            ..container::Style::default()
        }),
    );

    if pause_dim > 0.01 {
        bg_layers = bg_layers.push(
            container(Space::new().width(Length::Fill).height(Length::Fill)).style(move |_| container::Style {
                background: Some(Background::Color(Color::from_rgba(0.0, 0.0, 0.0, 0.16 * pause_dim))),
                ..container::Style::default()
            }),
        );
    }

    if prefs.spectrum_enabled && !app.spec_live.is_empty() {
        let spec_h = (app.win_size.height * (prefs.spectrum_height as f32 / 100.0) * 0.48).clamp(90.0, 340.0);
        bg_layers = bg_layers.push(
            container(spectrum_widget(MaterialSpectrum {
                live: &app.spec_live,
                t1: &app.spec_t1,
                t2: &app.spec_t2,
                t3: &app.spec_t3,
                color: ps.primary,
                motion_blur: prefs.spectrum_motion_blur,
                opacity_pct: prefs.spectrum_opacity,
            }))
            .width(Length::Fill)
            .height(Length::Fill)
            .align_y(Alignment::End)
            .padding(Padding { top: (app.win_size.height - spec_h - 70.0).max(0.0), right: 0.0, bottom: 70.0, left: 0.0 }),
        );
    }

    // 2) Top Header inside Player (clears transparent 42px titlebar!)
    let header_sub = if !app.engine_state.queue_title.is_empty() {
        app.engine_state.queue_title.as_str()
    } else {
        "再生キュー"
    };
    let top_header = row![
        icon_btn(
            icons::DOWN,
            40.0,
            24.0,
            with_alpha(ps.on_surface, 0.08),
            ps.on_surface,
            20.0,
            Message::CollapsePlayer,
        ),
        Space::new().width(Length::Fill),
        column![
            text("再生中").size(11.0).font(FONT_SANS_BOLD).color(ps.on_surface_variant),
            text(header_sub).size(13.5).font(FONT_SANS_BOLD).color(ps.on_surface),
        ]
        .spacing(1)
        .align_x(Alignment::Center),
        Space::new().width(Length::Fill),
        row![
            icon_btn(
                icons::EQUALIZER,
                38.0,
                19.0,
                if prefs.eq_enabled { ps.primary_container } else { with_alpha(ps.on_surface, 0.08) },
                if prefs.eq_enabled { ps.on_primary_container } else { ps.on_surface },
                19.0,
                Message::OpenEqFromPlayer,
            ),
            icon_btn(
                icons::SPEAKER,
                38.0,
                19.0,
                if app.player_popup == Some(PlayerPopup::Output) { ps.primary_container } else { with_alpha(ps.on_surface, 0.08) },
                if app.player_popup == Some(PlayerPopup::Output) { ps.on_primary_container } else { ps.on_surface },
                19.0,
                Message::TogglePlayerPopup(PlayerPopup::Output),
            ),
            icon_btn(
                icons::SPARKLE,
                38.0,
                18.0,
                if app.player_popup == Some(PlayerPopup::Quick) { ps.primary_container } else { with_alpha(ps.on_surface, 0.08) },
                if app.player_popup == Some(PlayerPopup::Quick) { ps.on_primary_container } else { ps.on_surface },
                19.0,
                Message::TogglePlayerPopup(PlayerPopup::Quick),
            ),
        ]
        .spacing(6)
        .align_y(Alignment::Center),
    ]
    .align_y(Alignment::Center)
    .width(Length::Fill);

    // 3) Main Stage: Landscape 50/50 vs Portrait Mobile
    let stage: Element<'a, Message> = if portrait {
        view_portrait_stage(app, ps, pause_dim)
    } else {
        view_landscape_stage(app, ps, pause_dim)
    };

    // 4) Bottom Stage Strip (`次に再生 | 歌詞 | 関連`) powered by `LiquidTabPill`
    let stage_strip = view_player_stage_strip(app, ps);

    let fg = column![
        top_header,
        container(stage).width(Length::Fill).height(Length::Fill),
        container(stage_strip).width(Length::Fill).align_x(Alignment::Center),
    ]
    .spacing(12)
    .width(Length::Fill)
    .height(Length::Fill)
    .padding(Padding { top: 44.0, right: 28.0, bottom: 84.0, left: 28.0 });

    let mut full_stack = stack![bg_layers, fg];

    // 5) Floating Material Popups (Output Device / BPM Odometer / Quick DSEE & Lyrics Sheet)
    if let Some(pop) = app.player_popup {
        full_stack = full_stack.push(view_player_popup(app, pop, ps));
    }

    Some(
        MorphShell::new(
            full_stack,
            p,
            playbar_origin_rect(app),
            29.0,
            base_bg,
        )
        .into(),
    )
}

fn view_landscape_stage<'a>(
    app: &'a App,
    ps: MaterialScheme,
    pause_dim: f32,
) -> Element<'a, Message> {
    let sub_open = app.player_subtab.is_some();
    let avail_h = (app.win_size.height - 220.0).max(240.0);

    if !sub_open {
        // Pure 50% | 50% Landscape Split
        let max_art = (app.win_size.width * 0.42).min(avail_h * 0.88).clamp(210.0, 460.0);
        let left = container(view_swipe_jacket(app, max_art, ps, pause_dim))
            .width(Length::FillPortion(50))
            .height(Length::Fill)
            .align_x(Alignment::Center)
            .align_y(Alignment::Center);

        let right = container(
            container(view_controls_block(app, ps, false))
                .max_width(520.0)
                .width(Length::Fill),
        )
        .width(Length::FillPortion(50))
        .height(Length::Fill)
        .align_x(Alignment::Center)
        .align_y(Alignment::Center)
        .padding(Padding::from([0, 16]));

        row![left, right].spacing(24).width(Length::Fill).height(Length::Fill).into()
    } else {
        // Drawer Open: Left 44% compact Jacket + Controls, Right 56% Queue/Lyrics/Related!
        let compact_art = (app.win_size.width * 0.24).min(avail_h * 0.46).clamp(156.0, 260.0);
        let left = container(
            column![
                view_swipe_jacket(app, compact_art, ps, pause_dim),
                view_controls_block(app, ps, true),
            ]
            .spacing(16)
            .align_x(Alignment::Center)
            .max_width(420.0),
        )
        .width(Length::FillPortion(44))
        .height(Length::Fill)
        .align_x(Alignment::Center)
        .align_y(Alignment::Center);

        let right = container(view_subtab_panel(app, app.player_subtab.unwrap(), ps))
            .width(Length::FillPortion(56))
            .height(Length::Fill)
            .padding(Padding { top: 4.0, right: 0.0, bottom: 4.0, left: 10.0 });

        row![left, right].spacing(18).width(Length::Fill).height(Length::Fill).into()
    }
}

fn view_portrait_stage<'a>(
    app: &'a App,
    ps: MaterialScheme,
    pause_dim: f32,
) -> Element<'a, Message> {
    if let Some(sub) = app.player_subtab {
        // Mobile Portrait Drawer Mode: `58px` mini-jacket header + full-height panel!
        let cur = app.engine_state.current.as_ref();
        let mini_art = cur
            .map(|s| art_thumb(app, &s.th, 50.0, 12.0, ps))
            .unwrap_or_else(|| art_thumb(app, "", 50.0, 12.0, ps));

        let mini_header = container(
            row![
                button(
                    row![
                        mini_art,
                        column![
                            text(cur.map(|s| s.t.as_str()).unwrap_or("再生中の曲はありません"))
                                .size(14.5)
                                .font(FONT_SANS_BOLD)
                                .color(ps.on_surface)
                                .wrapping(text::Wrapping::None),
                            text(cur.map(Song::display_artist).unwrap_or_default())
                                .size(12.0)
                                .color(ps.on_surface_variant)
                                .wrapping(text::Wrapping::None),
                        ]
                        .spacing(2)
                        .width(Length::Fill)
                        .clip(true),
                    ]
                    .spacing(12)
                    .align_y(Alignment::Center),
                )
                .width(Length::Fill)
                .padding(0)
                .style(|_t, _s| button::Style { background: None, ..button::Style::default() })
                .on_press(Message::TogglePlayerSubTab(sub)),
                icon_btn(
                    if app.engine_state.playing { icons::PAUSE } else { icons::PLAY },
                    40.0,
                    20.0,
                    ps.primary,
                    ps.on_primary,
                    if app.engine_state.playing { 14.0 } else { 20.0 },
                    Message::TogglePlay,
                ),
            ]
            .spacing(10)
            .align_y(Alignment::Center),
        )
        .width(Length::Fill)
        .height(Length::Fixed(64.0))
        .padding(Padding::from([0, 10]))
        .align_y(Alignment::Center)
        .style(move |_| container::Style {
            background: Some(Background::Color(with_alpha(ps.surface_high, 0.72))),
            border: Border { radius: 18.0.into(), ..Border::default() },
            ..container::Style::default()
        });

        column![mini_header, view_subtab_panel(app, sub, ps)]
            .spacing(12)
            .width(Length::Fill)
            .height(Length::Fill)
            .into()
    } else {
        // Mobile Portrait Hero Mode: Centered Jacket above Controls
        let avail_h = (app.win_size.height - 430.0).max(170.0);
        let art_sz = (app.win_size.width - 72.0).min(avail_h).clamp(170.0, 360.0);
        column![
            container(view_swipe_jacket(app, art_sz, ps, pause_dim))
                .width(Length::Fill)
                .height(Length::FillPortion(52))
                .align_x(Alignment::Center)
                .align_y(Alignment::Center),
            container(view_controls_block(app, ps, false))
                .width(Length::Fill)
                .max_width(480.0),
        ]
        .spacing(18)
        .align_x(Alignment::Center)
        .width(Length::Fill)
        .height(Length::Fill)
        .into()
    }
}

fn view_swipe_jacket<'a>(
    app: &'a App,
    size: f32,
    ps: MaterialScheme,
    pause_dim: f32,
) -> Element<'a, Message> {
    // Pause & seekbar-scrub shrink (`1.0 -> 0.925`)
    let scale = 1.0 - 0.075 * pause_dim;
    let rad = 28.0_f32;
    let art_el: Element<'a, Message> = if let Some(h) = app.current_art_handle.as_ref() {
        container(
            image(h.clone())
                .width(Length::Fixed(size))
                .height(Length::Fixed(size))
                .content_fit(ContentFit::Cover),
        )
        .width(Length::Fixed(size))
        .height(Length::Fixed(size))
        .clip(true)
        .style(move |_| container::Style {
            border: Border { radius: rad.into(), ..Border::default() },
            shadow: Shadow {
                color: Color::from_rgba(0.0, 0.0, 0.0, 0.36 * (1.0 - 0.3 * pause_dim)),
                offset: Vector::new(0.0, 14.0),
                blur_radius: 32.0,
            },
            ..container::Style::default()
        })
        .into()
    } else {
        container(icon_svg(icons::DOUBLE_NOTE, size * 0.28, with_alpha(ps.on_surface_variant, 0.55)))
            .width(Length::Fixed(size))
            .height(Length::Fixed(size))
            .align_x(Alignment::Center)
            .align_y(Alignment::Center)
            .style(move |_| container::Style {
                background: Some(Background::Color(ps.surface_high)),
                border: Border { radius: rad.into(), ..Border::default() },
                shadow: Shadow {
                    color: Color::from_rgba(0.0, 0.0, 0.0, 0.28),
                    offset: Vector::new(0.0, 10.0),
                    blur_radius: 26.0,
                },
                ..container::Style::default()
            })
            .into()
    };

    SwipeDeck::new(
        MotionBox::new(art_el)
            .scale(scale)
            .size(Length::Fixed(size), Length::Fixed(size)),
        app.swipe_tx_spring.value,
        (size * 0.26).clamp(64.0, 120.0),
        Message::CommitJacketSwipe,
    )
    .into()
}

fn view_controls_block<'a>(
    app: &'a App,
    ps: MaterialScheme,
    compact: bool,
) -> Element<'a, Message> {
    let cur = app.engine_state.current.as_ref();
    let prefs = &app.engine_state.prefs;
    let is_liked = cur
        .map(|s| app.engine_state.liked_ids.iter().any(|id| id == &s.v))
        .unwrap_or(false);

    let title_str = cur.map(|s| s.t.as_str()).unwrap_or("再生中の曲はありません");
    let artist_str = cur.map(Song::display_artist).unwrap_or_else(|| "曲を選んで再生".into());

    // Metadata + Like button
    let meta_row = row![
        column![
            SmoothScroll::horizontal(
                text(title_str)
                    .size(if compact { 20.0 } else { 26.0 })
                    .font(FONT_SANS_BOLD)
                    .color(ps.on_surface)
                    .wrapping(text::Wrapping::None),
            )
            .fade(Color::TRANSPARENT, 0.0, 0.0),
            text(artist_str)
                .size(if compact { 13.5 } else { 15.5 })
                .color(ps.on_surface_variant)
                .wrapping(text::Wrapping::None),
        ]
        .spacing(3)
        .width(Length::Fill)
        .clip(true),
        icon_btn(
            if is_liked { icons::FAV } else { icons::FAV_O },
            44.0,
            23.0,
            if is_liked { with_alpha(ps.primary_container, 0.72) } else { with_alpha(ps.on_surface, 0.08) },
            if is_liked { ps.primary } else { ps.on_surface },
            22.0,
            Message::ToggleLikeCurrent,
        ),
    ]
    .spacing(12)
    .align_y(Alignment::Center);

    // Status Chips Row: Output Chip + Source Chip + Live Cylindrical BPM Odometer Chip!
    let out_name = if app.engine_state.output_name.is_empty() {
        "システム出力"
    } else {
        app.engine_state.output_name.as_str()
    };
    let out_chip = button(
        row![
            icon_svg(icons::SPEAKER, 13.5, ps.on_secondary_container),
            text(out_name).size(11.5).font(FONT_SANS_BOLD).color(ps.on_secondary_container).wrapping(text::Wrapping::None),
        ]
        .spacing(5)
        .align_y(Alignment::Center),
    )
    .padding(Padding::from([5, 11]))
    .style(move |_t, st| button::Style {
        background: Some(Background::Color(if matches!(st, button::Status::Hovered) {
            lerp_color(ps.secondary_container, Color::WHITE, 0.08)
        } else {
            with_alpha(ps.secondary_container, 0.85)
        })),
        text_color: ps.on_secondary_container,
        border: Border { radius: 99.0.into(), ..Border::default() },
        ..button::Style::default()
    })
    .on_press(Message::TogglePlayerPopup(PlayerPopup::Output));

    let mut chips = row![out_chip].spacing(7).align_y(Alignment::Center);

    if let Some(s) = cur {
        let src_lbl = if !s.player_chip.is_empty() {
            s.player_chip.as_str()
        } else if s.is_local() {
            "LOCAL"
        } else if s.is_soundcloud() {
            "SoundCloud"
        } else {
            "YouTube Music"
        };
        chips = chips.push(
            container(text(src_lbl).size(11.5).font(FONT_SANS_BOLD).color(ps.on_surface_variant))
                .padding(Padding::from([5, 10]))
                .style(move |_| container::Style {
                    background: Some(Background::Color(with_alpha(ps.on_surface, 0.09))),
                    border: Border { radius: 99.0.into(), ..Border::default() },
                    ..container::Style::default()
                }),
        );
    }

    chips = chips.push(Space::new().width(Length::Fill));

    // Live Cylindrical Drum Odometer BPM Chip
    if app.bpm_odo_spring.value >= 25.0 {
        let is_est = app.live_bpm_est || app.engine_state.bpm.as_ref().map(|b| b.is_est).unwrap_or(false);
        let bpm_chip = button(
            row![
                icon_svg(icons::DOUBLE_NOTE, 13.5, if is_est { AMBER_WARN } else { ps.primary }),
                odometer_widget(
                    OdometerCanvas {
                        display_value: app.bpm_odo_spring.value,
                        suffix: if is_est { " BPM~".into() } else { " BPM".into() },
                        font_size: 12.0,
                        color: ps.on_surface,
                        suffix_color: ps.on_surface_variant,
                    },
                    82.0,
                    18.0,
                ),
            ]
            .spacing(5)
            .align_y(Alignment::Center),
        )
        .padding(Padding::from([4, 11]))
        .style(move |_t, st| button::Style {
            background: Some(Background::Color(if matches!(st, button::Status::Hovered) {
                with_alpha(ps.primary_container, 0.92)
            } else {
                with_alpha(ps.surface_high, 0.82)
            })),
            text_color: ps.on_surface,
            border: Border { radius: 99.0.into(), ..Border::default() },
            ..button::Style::default()
        })
        .on_press(Message::TogglePlayerPopup(PlayerPopup::Bpm));
        chips = chips.push(bpm_chip);
    }

    // Material Wavy Seekbar + Separated Loudness Waveform
    let dur = app.engine_state.dur.max(1);
    let pos = if let Some(frac) = app.scrub_fraction {
        (frac * dur as f32).round() as i64
    } else {
        app.live_pos_ms
    };
    let progress = (pos as f32 / dur as f32).clamp(0.0, 1.0);
    let seek_h = if prefs.seek_waveform && app.engine_state.waveform.is_some() { 52.0 } else { 36.0 };

    let seekbar = seekbar_widget(
        MaterialSeekbar {
            progress,
            buffered: app.live_buf_pct,
            playing: app.engine_state.playing,
            wave_phase: app.wave_phase,
            show_waveform: prefs.seek_waveform,
            waveform_pos: prefs.seek_waveform_pos,
            peaks: app.engine_state.waveform.as_deref(),
            cs: ps,
            on_scrub: Box::new(Message::SeekScrub),
        },
        seek_h,
    );

    let time_row = row![
        text(fmt_time_ms(pos)).size(12.0).font(FONT_MONO).color(ps.on_surface_variant),
        Space::new().width(Length::Fill),
        text(fmt_time_ms(app.engine_state.dur)).size(12.0).font(FONT_MONO).color(ps.on_surface_variant),
    ];

    // Transport Controls — Material Squircle-Morphing Play Button (`37px <-> 24px`)
    let play_sz = if compact { 60.0 } else { 74.0 };
    let play_rad = if app.engine_state.playing { play_sz * 0.34 } else { play_sz * 0.50 };
    let rep_icon = if app.engine_state.repeat == "ONE" { icons::REPEAT_ONE } else { icons::REPEAT };
    let rep_on = app.engine_state.repeat != "OFF" && !app.engine_state.repeat.is_empty();

    let transport = row![
        icon_btn(
            icons::SHUFFLE,
            42.0,
            20.0,
            if app.engine_state.shuffle { ps.secondary_container } else { Color::TRANSPARENT },
            if app.engine_state.shuffle { ps.on_secondary_container } else { ps.on_surface_variant },
            21.0,
            Message::ToggleShuffle,
        ),
        Space::new().width(Length::Fill),
        icon_btn(
            icons::PREV,
            if compact { 46.0 } else { 54.0 },
            26.0,
            with_alpha(ps.on_surface, 0.08),
            ps.on_surface,
            27.0,
            Message::PrevTrack,
        ),
        icon_btn(
            if app.engine_state.playing { icons::PAUSE } else { icons::PLAY },
            play_sz,
            if compact { 28.0 } else { 34.0 },
            ps.primary,
            ps.on_primary,
            play_rad,
            Message::TogglePlay,
        ),
        icon_btn(
            icons::NEXT,
            if compact { 46.0 } else { 54.0 },
            26.0,
            with_alpha(ps.on_surface, 0.08),
            ps.on_surface,
            27.0,
            Message::NextTrack,
        ),
        Space::new().width(Length::Fill),
        icon_btn(
            rep_icon,
            42.0,
            20.0,
            if rep_on { ps.secondary_container } else { Color::TRANSPARENT },
            if rep_on { ps.on_secondary_container } else { ps.on_surface_variant },
            21.0,
            Message::CycleRepeat,
        ),
    ]
    .spacing(if compact { 10 } else { 14 })
    .align_y(Alignment::Center)
    .width(Length::Fill);

    let mut col = column![meta_row, chips, seekbar, time_row, Space::new().height(4), transport]
        .spacing(if compact { 8 } else { 11 })
        .width(Length::Fill);

    if app.engine_state.state == "ERROR" && !app.engine_state.error.is_empty() {
        col = col.push(
            container(text(app.engine_state.error.as_str()).size(12.5).color(ps.error))
                .padding(Padding::from([6, 12]))
                .style(move |_| container::Style {
                    background: Some(Background::Color(with_alpha(ps.error, 0.14))),
                    border: Border { radius: 12.0.into(), ..Border::default() },
                    ..container::Style::default()
                }),
        );
    }

    col.into()
}

fn view_player_stage_strip<'a>(app: &'a App, ps: MaterialScheme) -> Element<'a, Message> {
    let blur = app.engine_state.prefs.blur;
    let slot_w = 104.0_f32;
    let selected = app.player_subtab.map(|t| match t {
        PlayerSubTab::Queue => 0,
        PlayerSubTab::Lyrics => 1,
        PlayerSubTab::Related => 2,
    });
    let tabs = [
        (PlayerSubTab::Queue, "次に再生", icons::QUEUE),
        (PlayerSubTab::Lyrics, "歌詞", icons::LYRICS),
        (PlayerSubTab::Related, "関連", icons::EXPLORE),
    ];
    let mut r = row![].spacing(0).align_y(Alignment::Center);
    for (idx, (t, lbl, ic)) in tabs.into_iter().enumerate() {
        let active = selected == Some(idx);
        let fg = if active { ps.on_secondary_container } else { ps.on_surface_variant };
        r = r.push(
            button(
                container(
                    row![icon_svg(ic, 16.0, fg), text(lbl).size(12.5).font(if active { FONT_SANS_BOLD } else { FONT_SANS }).color(fg)]
                        .spacing(6)
                        .align_y(Alignment::Center),
                )
                .width(Length::Fill)
                .height(Length::Fill)
                .align_x(Alignment::Center)
                .align_y(Alignment::Center),
            )
            .width(Length::Fixed(slot_w))
            .height(Length::Fixed(34.0))
            .padding(0)
            .style(|_t, _s| button::Style { background: None, ..button::Style::default() })
            .on_press(Message::TogglePlayerSubTab(t)),
        );
    }

    container(LiquidTabPill::new(
        container(r).height(Length::Fixed(42.0)).padding(Padding::from([0, 5])).align_y(Alignment::Center),
        selected,
        slot_w,
        5.0,
        34.0,
        ps.secondary_container,
        17.0,
    ))
    .height(Length::Fixed(42.0))
    .style(move |_| container::Style {
        background: Some(frosted_bg(with_alpha(ps.surface_high, 0.85), ps.dark, blur)),
        border: Border { radius: 21.0.into(), ..Border::default() },
        ..container::Style::default()
    })
    .into()
}

fn view_subtab_panel<'a>(
    app: &'a App,
    sub: PlayerSubTab,
    ps: MaterialScheme,
) -> Element<'a, Message> {
    let panel_bg = with_alpha(ps.surface_container, if ps.dark { 0.72 } else { 0.82 });
    let content: Element<'a, Message> = match sub {
        PlayerSubTab::Queue => view_queue_panel(app, ps),
        PlayerSubTab::Lyrics => view_lyrics_panel(app, ps),
        PlayerSubTab::Related => view_related_panel(app, ps),
    };

    MotionBox::new(
        container(content)
            .width(Length::Fill)
            .height(Length::Fill)
            .padding(16)
            .style(move |_| container::Style {
                background: Some(Background::Color(panel_bg)),
                border: Border { radius: 28.0.into(), ..Border::default() },
                ..container::Style::default()
            }),
    )
    .offset(app.player_subtab_slide.value, 0.0)
    .into()
}

fn view_queue_panel<'a>(app: &'a App, ps: MaterialScheme) -> Element<'a, Message> {
    let q = &app.engine_state.queue;
    let cur_idx = app.engine_state.queue_index;
    let mut list = column![].spacing(4).width(Length::Fill);

    if q.is_empty() {
        list = list.push(
            container(text("再生キューは空です").size(14.0).color(ps.on_surface_variant))
                .width(Length::Fill)
                .padding(32)
                .align_x(Alignment::Center),
        );
    } else {
        for (i, s) in q.iter().enumerate() {
            let active = i as i32 == cur_idx;
            let row_btn = button(
                row![
                    art_thumb(app, &s.th, 44.0, 10.0, ps),
                    column![
                        text(s.t.as_str())
                            .size(14.0)
                            .font(FONT_SANS_BOLD)
                            .color(if active { ps.primary } else { ps.on_surface })
                            .wrapping(text::Wrapping::None),
                        text(s.display_artist())
                            .size(12.0)
                            .color(ps.on_surface_variant)
                            .wrapping(text::Wrapping::None),
                    ]
                    .spacing(2)
                    .width(Length::Fill)
                    .clip(true),
                    if s.d > 0 {
                        text(fmt_time_ms(s.d as i64 * 1000)).size(11.5).font(FONT_MONO).color(ps.on_surface_variant)
                    } else {
                        text("").size(1.0)
                    },
                ]
                .spacing(12)
                .align_y(Alignment::Center),
            )
            .width(Length::Fill)
            .padding(Padding::from([7, 10]))
            .style(move |_t, st| {
                let bg = if active {
                    with_alpha(ps.primary_container, 0.56)
                } else if matches!(st, button::Status::Hovered) {
                    with_alpha(ps.on_surface, 0.07)
                } else {
                    Color::TRANSPARENT
                };
                button::Style {
                    background: if bg.a > 0.004 { Some(Background::Color(bg)) } else { None },
                    text_color: ps.on_surface,
                    border: Border { radius: 14.0.into(), ..Border::default() },
                    ..button::Style::default()
                }
            })
            .on_press(Message::QueueJump(i));

            list = list.push(
                row![
                    row_btn,
                    icon_btn(icons::CLOSE, 30.0, 15.0, Color::TRANSPARENT, ps.on_surface_variant, 15.0, Message::QueueRemove(i)),
                ]
                .spacing(4)
                .align_y(Alignment::Center),
            );
        }
    }

    column![
        row![
            text(format!("再生キュー ({} 曲)", q.len())).size(16.0).font(FONT_SANS_BOLD).color(ps.on_surface),
            Space::new().width(Length::Fill),
        ],
        SmoothScroll::vertical(list)
            .fade(with_alpha(ps.surface_container, 0.85), 14.0, 26.0)
            .bar_color(with_alpha(ps.on_surface, 0.24)),
    ]
    .spacing(10)
    .height(Length::Fill)
    .into()
}

/// Lyrics Panel with Hidden Subeana Font Easter Egg (`lyrics.subeana_style == true` -> `FONT_SUBEANA` / `GenZenGothic Kai`!)
fn view_lyrics_panel<'a>(app: &'a App, ps: MaterialScheme) -> Element<'a, Message> {
    let prefs = &app.engine_state.prefs;
    let center = prefs.lyrics_center_align;
    let align_x = if center { Alignment::Center } else { Alignment::Start };

    // Generous enlarged desktop lyrics sizes (Medium > previous XL!)
    let synced_sz = match prefs.lyrics_font_size {
        0 => 26.0_f32,
        1 => 32.0,
        2 => 38.0,
        _ => 44.0,
    };
    let plain_sz = match prefs.lyrics_font_size {
        0 => 20.0_f32,
        1 => 24.0,
        2 => 28.0,
        _ => 32.0,
    };

    let lyr = app.engine_state.lyrics.as_ref();
    let is_subeana = lyr.map(|l| l.subeana_style).unwrap_or(false);
    // Exact hidden Subeana typography: GenZenGothic Kai, upright Weight::Normal (never bold!)
    let synced_font = if is_subeana { FONT_SUBEANA } else { FONT_SANS_BOLD };
    let plain_font = if is_subeana { FONT_SUBEANA } else { FONT_SANS };

    let mut head = row![
        text("歌詞").size(16.0).font(FONT_SANS_BOLD).color(ps.on_surface),
    ]
    .spacing(8)
    .align_y(Alignment::Center);

    if is_subeana {
        head = head.push(
            container(
                text("全て歌詞の所為です。")
                    .size(11.5)
                    .font(FONT_SUBEANA)
                    .color(ps.on_surface),
            )
            .padding(Padding::from([3, 10]))
            .style(move |_| container::Style {
                background: Some(Background::Color(with_alpha(ps.on_surface, 0.14))),
                border: Border { radius: 99.0.into(), ..Border::default() },
                ..container::Style::default()
            }),
        );
    } else if let Some(l) = lyr {
        if !l.format_label.is_empty() {
            head = head.push(
                container(text(l.format_label.as_str()).size(11.0).font(FONT_MONO).color(ps.on_secondary_container))
                    .padding(Padding::from([2, 8]))
                    .style(move |_| container::Style {
                        background: Some(Background::Color(ps.secondary_container)),
                        border: Border { radius: 99.0.into(), ..Border::default() },
                        ..container::Style::default()
                    }),
            );
        }
    }

    head = head
        .push(Space::new().width(Length::Fill))
        .push(icon_btn(icons::FOLDER, 32.0, 16.0, with_alpha(ps.on_surface, 0.08), ps.on_surface, 16.0, Message::PickImportLyrics))
        .push(icon_btn(icons::REFRESH, 32.0, 16.0, with_alpha(ps.on_surface, 0.08), ps.on_surface, 16.0, Message::ReloadLyrics));
    if app.engine_state.has_local_lyrics {
        head = head.push(icon_btn(icons::DELETE, 32.0, 16.0, with_alpha(ps.error, 0.14), ps.error, 16.0, Message::DeleteLocalLyrics));
    }

    let body: Element<'a, Message> = match lyr {
        None if !app.engine_state.lyrics_resolved => container(
            text("歌詞を検索中…").size(15.0).color(ps.on_surface_variant),
        )
        .width(Length::Fill)
        .padding(48)
        .align_x(Alignment::Center)
        .into(),
        None => container(
            column![
                text("歌詞が見つかりませんでした").size(15.0).font(FONT_SANS_BOLD).color(ps.on_surface_variant),
                pill_btn("ローカル .lrc / .txt を読み込む".into(), Some(icons::FOLDER), false, true, ps, Message::PickImportLyrics),
            ]
            .spacing(12)
            .align_x(Alignment::Center),
        )
        .width(Length::Fill)
        .padding(48)
        .align_x(Alignment::Center)
        .into(),
        Some(l) if l.synced && !l.lines.is_empty() => {
            let pos = app.live_pos_ms;
            let active_idx = l
                .lines
                .iter()
                .rposition(|ln| pos >= ln.s)
                .unwrap_or(0);

            let mut col = column![Space::new().height(12)]
                .spacing(16)
                .width(Length::Fill)
                .align_x(align_x);
            for (idx, ln) in l.lines.iter().enumerate() {
                let active = idx == active_idx;
                let past = idx < active_idx;
                let col_fg = if active {
                    ps.on_surface
                } else if past {
                    with_alpha(ps.on_surface, 0.36)
                } else {
                    with_alpha(ps.on_surface, 0.50)
                };
                let line_txt = if ln.t.trim().is_empty() { "♪" } else { ln.t.as_str() };
                col = col.push(
                    button(
                        container(
                            text(line_txt)
                                .size(if active { synced_sz } else { (synced_sz * 0.86).max(20.0) })
                                .font(synced_font)
                                .color(col_fg),
                        )
                        .width(Length::Fill)
                        .align_x(align_x),
                    )
                    .width(Length::Fill)
                    .padding(Padding::from([4, 8]))
                    .style(move |_t, st| button::Style {
                        background: if matches!(st, button::Status::Hovered) {
                            Some(Background::Color(with_alpha(ps.on_surface, 0.06)))
                        } else {
                            None
                        },
                        border: Border { radius: 14.0.into(), ..Border::default() },
                        ..button::Style::default()
                    })
                    .on_press(Message::SeekToMs(ln.s)),
                );
            }
            if !l.footer.is_empty() {
                col = col.push(Space::new().height(10));
                col = col.push(text(l.footer.as_str()).size(12.0).font(plain_font).color(ps.on_surface_variant));
            }
            col = col.push(Space::new().height(40));
            SmoothScroll::vertical(col)
                .fade(with_alpha(ps.surface_container, 0.85), 18.0, 32.0)
                .bar_color(with_alpha(ps.on_surface, 0.24))
                .into()
        }
        Some(l) => {
            let mut col = column![
                container(
                    text(l.plain_text.as_str())
                        .size(plain_sz)
                        .font(plain_font)
                        .color(ps.on_surface),
                )
                .width(Length::Fill)
                .align_x(align_x),
            ]
            .spacing(16)
            .padding(Padding::from([12, 8]))
            .width(Length::Fill);
            if !l.footer.is_empty() {
                col = col.push(text(l.footer.as_str()).size(12.0).font(plain_font).color(ps.on_surface_variant));
            }
            SmoothScroll::vertical(col)
                .fade(with_alpha(ps.surface_container, 0.85), 18.0, 32.0)
                .bar_color(with_alpha(ps.on_surface, 0.24))
                .into()
        }
    };

    column![head, body].spacing(10).height(Length::Fill).into()
}

fn view_related_panel<'a>(app: &'a App, ps: MaterialScheme) -> Element<'a, Message> {
    let mut col = column![].spacing(14).width(Length::Fill);
    if app.related_loading {
        col = col.push(
            container(text("関連トラックを読み込み中…").size(14.0).color(ps.on_surface_variant))
                .width(Length::Fill)
                .padding(36)
                .align_x(Alignment::Center),
        );
    } else if app.related_shelves.is_empty() {
        col = col.push(
            container(text("関連コンテンツはありません").size(14.0).color(ps.on_surface_variant))
                .width(Length::Fill)
                .padding(36)
                .align_x(Alignment::Center),
        );
    } else {
        for sh in &app.related_shelves {
            if sh.items.is_empty() {
                continue;
            }
            col = col.push(text(sh.title.as_str()).size(16.0).font(FONT_SANS_BOLD).color(ps.on_surface));
            let s_songs: Vec<Song> = sh.items.iter().filter_map(MediaItem::as_song).collect();
            if sh.is_song_list || sh.list_style {
                for (i, s) in s_songs.iter().enumerate() {
                    col = col.push(song_row(app, s, s_songs.clone(), i, sh.title.clone(), ps, true));
                }
            } else {
                let mut cards = row![].spacing(8);
                for it in &sh.items {
                    cards = cards.push(media_card(app, it, s_songs.clone(), sh.title.clone(), ps));
                }
                col = col.push(SmoothScroll::horizontal(cards).fade(with_alpha(ps.surface_container, 0.85), 14.0, 20.0));
            }
        }
    }
    SmoothScroll::vertical(col)
        .fade(with_alpha(ps.surface_container, 0.85), 14.0, 26.0)
        .bar_color(with_alpha(ps.on_surface, 0.24))
        .into()
}

fn view_player_popup<'a>(
    app: &'a App,
    pop: PlayerPopup,
    ps: MaterialScheme,
) -> Element<'a, Message> {
    let prefs = &app.engine_state.prefs;
    let card_content: Element<'a, Message> = match pop {
        PlayerPopup::Output => {
            let mut list = column![
                row![
                    icon_svg(icons::SPEAKER, 20.0, ps.primary),
                    text("出力デバイス").size(17.0).font(FONT_SANS_BOLD).color(ps.on_surface),
                    Space::new().width(Length::Fill),
                    icon_btn(icons::CLOSE, 32.0, 16.0, Color::TRANSPARENT, ps.on_surface_variant, 16.0, Message::ClosePlayerPopup),
                ]
                .spacing(10)
                .align_y(Alignment::Center),
            ]
            .spacing(8);

            let mut all_outs = vec![String::new()];
            all_outs.extend(app.engine_state.outputs.iter().cloned());
            for dev in all_outs {
                let active = (dev.is_empty() && app.engine_state.output_name.is_empty())
                    || (!dev.is_empty() && dev == app.engine_state.output_name);
                let label = if dev.is_empty() { "システム既定のオーディオ出力".to_string() } else { dev.clone() };
                list = list.push(
                    button(
                        row![
                            text(label).size(13.5).font(if active { FONT_SANS_BOLD } else { FONT_SANS }).color(if active { ps.on_primary_container } else { ps.on_surface }),
                            Space::new().width(Length::Fill),
                            if active { icon_svg(icons::CHECK, 16.0, ps.on_primary_container) } else { Space::new().width(16).into() },
                        ]
                        .align_y(Alignment::Center),
                    )
                    .width(Length::Fill)
                    .padding(Padding::from([10, 14]))
                    .style(move |_t, st| button::Style {
                        background: Some(Background::Color(if active {
                            ps.primary_container
                        } else if matches!(st, button::Status::Hovered) {
                            ps.surface_highest
                        } else {
                            ps.surface_container
                        })),
                        border: Border { radius: 14.0.into(), ..Border::default() },
                        ..button::Style::default()
                    })
                    .on_press(Message::SelectOutputDevice(dev)),
                );
            }
            list.into()
        }
        PlayerPopup::Bpm => {
            let bpm = app.engine_state.bpm.as_ref();
            let mut col = column![
                row![
                    icon_svg(icons::DOUBLE_NOTE, 20.0, ps.primary),
                    text("BPM・テンポ詳細").size(17.0).font(FONT_SANS_BOLD).color(ps.on_surface),
                    Space::new().width(Length::Fill),
                    icon_btn(icons::CLOSE, 32.0, 16.0, Color::TRANSPARENT, ps.on_surface_variant, 16.0, Message::ClosePlayerPopup),
                ]
                .spacing(10)
                .align_y(Alignment::Center),
                container(
                    odometer_widget(
                        OdometerCanvas {
                            display_value: app.bpm_odo_spring.value.max(0.0),
                            suffix: " BPM".into(),
                            font_size: 32.0,
                            color: ps.primary,
                            suffix_color: ps.on_surface_variant,
                        },
                        190.0,
                        46.0,
                    ),
                )
                .width(Length::Fill)
                .align_x(Alignment::Center)
                .padding(Padding::from([8, 0])),
            ]
            .spacing(10);

            if let Some(b) = bpm {
                if !b.range_summary.is_empty() {
                    col = col.push(text(format!("推移レンジ: {}", b.range_summary)).size(13.0).color(ps.on_surface));
                }
                if !b.key.is_empty() {
                    let cam = if b.camelot.is_empty() { String::new() } else { format!(" ({})", b.camelot) };
                    col = col.push(text(format!("キー: {}{}", b.key, cam)).size(13.0).color(ps.on_surface));
                }
                if !b.source_label.is_empty() {
                    col = col.push(text(format!("解析ソース: {}", b.source_label)).size(12.0).color(ps.on_surface_variant));
                }
                if !b.caution.is_empty() {
                    col = col.push(text(b.caution.as_str()).size(12.0).color(AMBER_WARN));
                }
            }
            col.into()
        }
        PlayerPopup::Quick => {
            column![
                row![
                    icon_svg(icons::SPARKLE, 20.0, ps.primary),
                    text("音質・表示クイック設定").size(17.0).font(FONT_SANS_BOLD).color(ps.on_surface),
                    Space::new().width(Length::Fill),
                    icon_btn(icons::CLOSE, 32.0, 16.0, Color::TRANSPARENT, ps.on_surface_variant, 16.0, Message::ClosePlayerPopup),
                ]
                .spacing(10)
                .align_y(Alignment::Center),
                quick_switch_row("DSEE 高域補完", prefs.dsee_enabled, ps, Message::SetPrefBool("dsee_enabled", !prefs.dsee_enabled)),
                m3_segmented(&["標準", "Extreme", "AI"], prefs.dsee_mode.clamp(0, 2) as usize, ps, |i| Message::SetPrefInt("dsee_mode", i as i32)),
                quick_switch_row("シークバー音量波形", prefs.seek_waveform, ps, Message::SetPrefBool("seek_waveform", !prefs.seek_waveform)),
                quick_switch_row("オーディオスペクトラム", prefs.spectrum_enabled, ps, Message::SetPrefBool("spectrum_enabled", !prefs.spectrum_enabled)),
                quick_switch_row("歌詞を中央揃え", prefs.lyrics_center_align, ps, Message::SetPrefBool("lyrics_center_align", !prefs.lyrics_center_align)),
                m3_segmented(&["小", "中", "大", "特大"], prefs.lyrics_font_size.clamp(0, 3) as usize, ps, |i| Message::SetPrefInt("lyrics_font_size", i as i32)),
                row![
                    filter_pill("イコライザーを開く".into(), false, ps, false, Message::OpenEqFromPlayer),
                ],
            ]
            .spacing(10)
            .into()
        }
    };

    let card = opaque(
        container(card_content)
            .width(Length::Fixed(420.0))
            .padding(22)
            .style(move |_| container::Style {
                background: Some(Background::Color(ps.surface_high)),
                border: Border { radius: 28.0.into(), ..Border::default() },
                shadow: Shadow {
                    color: Color::from_rgba(0.0, 0.0, 0.0, 0.44),
                    offset: Vector::new(0.0, 12.0),
                    blur_radius: 28.0,
                },
                ..container::Style::default()
            }),
    );

    stack![
        mouse_area(
            container(Space::new().width(Length::Fill).height(Length::Fill)).style(|_| container::Style {
                background: Some(Background::Color(Color::from_rgba(0.0, 0.0, 0.0, 0.44))),
                ..container::Style::default()
            }),
        )
        .on_press(Message::ClosePlayerPopup),
        container(card)
            .width(Length::Fill)
            .height(Length::Fill)
            .align_x(Alignment::Center)
            .align_y(Alignment::Center),
    ]
    .into()
}

fn quick_switch_row<'a>(
    label: &'static str,
    checked: bool,
    ps: MaterialScheme,
    msg: Message,
) -> Element<'a, Message> {
    button(
        row![
            text(label).size(14.0).font(FONT_SANS_BOLD).color(ps.on_surface),
            Space::new().width(Length::Fill),
            switch_widget(checked, ps),
        ]
        .align_y(Alignment::Center),
    )
    .width(Length::Fill)
    .padding(Padding::from([6, 4]))
    .style(|_t, _s| button::Style { background: None, ..button::Style::default() })
    .on_press(msg)
    .into()
}
