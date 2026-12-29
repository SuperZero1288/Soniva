//! Frameless Titlebar (merges seamlessly into Now Playing), Always-Visible Bottom Floating Dock
//! (zero hover/focus outlines, floating cylindrical odometer Volume chip), Notification Chip,
//! Update Dialog, and Initial Setup Wizard.

use crate::model::fmt_time_ms;
use crate::render_fx::{OdometerCanvas, odometer_widget};
use crate::theme::{
    AppThemeWeights, FONT_MONO, FONT_SANS, FONT_SANS_BOLD, NOTHING_RED, UiScheme, icons,
    lerp_color, with_alpha,
};
use crate::{App, DesktopTab, LaunchOverlay, Message};
use iced::widget::{
    Space, button, column, container, image, mouse_area, opaque, row, slider, stack, svg, text,
};
use iced::{Alignment, Background, Border, Color, Element, Length, Padding, Shadow, Vector, mouse};

/// Helper rendering a crisp tinted Material SVG icon (`Ic.kt` parity).
pub fn icon_svg<'a>(path: &str, sz: f32, color: Color) -> Element<'a, Message> {
    svg(icons::handle(path))
        .width(Length::Fixed(sz))
        .height(Length::Fixed(sz))
        .style(move |_t, _s| svg::Style { color: Some(color) })
        .into()
}

/// Zero-focus-outline styled icon button matching Mobile's crisp circular/squircle hit targets.
pub fn icon_btn<'a>(
    path: &str,
    btn_sz: f32,
    ic_sz: f32,
    bg: Color,
    fg: Color,
    radius: f32,
    border_col: Option<Color>,
    msg: Message,
) -> Element<'a, Message> {
    button(
        container(icon_svg(path, ic_sz, fg))
            .width(Length::Fill)
            .height(Length::Fill)
            .align_x(Alignment::Center)
            .align_y(Alignment::Center),
    )
    .width(Length::Fixed(btn_sz))
    .height(Length::Fixed(btn_sz))
    .padding(0)
    .style(move |_t, status| {
        let eff_bg = match status {
            button::Status::Hovered => {
                if bg.a <= 0.01 {
                    with_alpha(fg, 0.10)
                } else {
                    lerp_color(bg, Color::WHITE, 0.08)
                }
            }
            button::Status::Pressed => {
                if bg.a <= 0.01 {
                    with_alpha(fg, 0.16)
                } else {
                    lerp_color(bg, Color::BLACK, 0.10)
                }
            }
            _ => bg,
        };
        button::Style {
            background: Some(Background::Color(eff_bg)),
            text_color: fg,
            border: Border {
                color: border_col.unwrap_or(Color::TRANSPARENT),
                width: if border_col.is_some() { 1.2 } else { 0.0 },
                radius: radius.into(),
            },
            shadow: Shadow::default(),
            snap: true,
        }
    })
    .on_press(msg)
    .into()
}

pub fn pill_btn<'a>(
    label: String,
    ic: Option<&str>,
    bg: Color,
    fg: Color,
    radius: f32,
    border_col: Option<Color>,
    msg: Message,
) -> Element<'a, Message> {
    let mut r = row![].spacing(6).align_y(Alignment::Center);
    if let Some(p) = ic {
        r = r.push(icon_svg(p, 15.0, fg));
    }
    r = r.push(text(label).size(13).font(FONT_SANS_BOLD).color(fg));
    button(r)
        .padding(Padding::from([8, 16]))
        .style(move |_t, status| {
            let eff = match status {
                button::Status::Hovered => lerp_color(bg, Color::WHITE, 0.07),
                button::Status::Pressed => lerp_color(bg, Color::BLACK, 0.08),
                _ => bg,
            };
            button::Style {
                background: Some(Background::Color(eff)),
                text_color: fg,
                border: Border {
                    color: border_col.unwrap_or(Color::TRANSPARENT),
                    width: if border_col.is_some() { 1.0 } else { 0.0 },
                    radius: radius.into(),
                },
                shadow: Shadow::default(),
                snap: true,
            }
        })
        .on_press(msg)
        .into()
}

/// Transparent overlaid top titlebar (zero divider seam — merges seamlessly into Full Player backdrop!).
pub fn view_titlebar<'a>(app: &'a App) -> Element<'a, Message> {
    let p = app.expand_spring.value.clamp(0.0, 1.0);
    let cs = UiScheme::lerp(&app.active_core_scheme(), &app.active_player_scheme(), p);
    let tw = app.active_app_weights();

    let brand = svg(icons::brand_handle()).width(22).height(22);
    let title_txt = text(if tw.everything > 0.5 { "SONIVA" } else { "Soniva" })
        .size(13.5)
        .font(tw.head_font())
        .color(cs.on_surface);

    let mut left = row![brand, title_txt]
        .spacing(8)
        .align_y(Alignment::Center);

    if app.engine_state.discord.active {
        left = left.push(
            container(
                row![
                    container(Space::new().width(6).height(6)).style(|_| container::Style {
                        background: Some(Background::Color(Color::from_rgb8(87, 242, 135))),
                        border: Border { radius: 99.0.into(), ..Border::default() },
                        ..container::Style::default()
                    }),
                    text("Discord").size(11).font(FONT_SANS_BOLD).color(cs.on_surface_variant),
                ]
                .spacing(5)
                .align_y(Alignment::Center),
            )
            .padding(Padding::from([3, 9]))
            .style(move |_| container::Style {
                background: Some(Background::Color(with_alpha(cs.surface_high, 0.72))),
                border: Border { radius: 99.0.into(), ..Border::default() },
                ..container::Style::default()
            }),
        );
    }

    if !app.connected {
        left = left.push(
            text(app.engine_status.clone())
                .size(11.5)
                .font(FONT_SANS)
                .color(cs.on_surface_variant),
        );
    }

    let drag_region = mouse_area(
        container(left)
            .width(Length::Fill)
            .height(Length::Fill)
            .padding(Padding { top: 0.0, right: 8.0, bottom: 0.0, left: 14.0 })
            .align_y(Alignment::Center),
    )
    .on_press(Message::WindowDrag)
    .on_double_click(Message::WindowToggleMaximize);

    let win_btns = row![
        icon_btn(icons::MINIMIZE, 34.0, 14.0, Color::TRANSPARENT, cs.on_surface_variant, 10.0, None, Message::WindowMinimize),
        icon_btn(icons::MAXIMIZE, 34.0, 13.0, Color::TRANSPARENT, cs.on_surface_variant, 10.0, None, Message::WindowToggleMaximize),
        icon_btn(icons::CLOSE, 34.0, 15.0, Color::TRANSPARENT, cs.on_surface_variant, 10.0, None, Message::WindowClose),
    ]
    .spacing(2)
    .align_y(Alignment::Center);

    container(
        row![drag_region, win_btns]
            .align_y(Alignment::Center)
            .padding(Padding { top: 0.0, right: 8.0, bottom: 0.0, left: 0.0 }),
    )
    .width(Length::Fill)
    .height(Length::Fixed(40.0))
    .style(|_| container::Style::default())
    .into()
}

fn dock_surface_style(cs: UiScheme, tw: AppThemeWeights, blur_on: bool) -> (Color, Color, f32) {
    let base = if tw.everything > 0.5 {
        cs.surface_container
    } else if tw.graphite > 0.5 {
        if cs.dark { Color::from_rgb8(22, 22, 24) } else { Color::WHITE }
    } else if tw.solid > 0.5 {
        if cs.dark { Color::from_rgb8(28, 28, 32) } else { Color::from_rgb8(246, 246, 250) }
    } else {
        lerp_color(cs.surface_high, cs.primary_container, if cs.dark { 0.24 } else { 0.14 })
    };
    let fill = if blur_on { with_alpha(base, 0.84) } else { base };
    // Zero border on Material/Graphite/Solid dock pills — industrial border strictly for Everything!
    let border = if tw.everything > 0.5 { with_alpha(cs.outline, 0.85) } else { Color::TRANSPARENT };
    (fill, border, tw.dock_radius())
}

/// Always-visible Bottom Floating Dock: [Tabs] — [再生バー] — [Volume + Odometer Chip] — [Settings]
pub fn view_bottom_dock<'a>(app: &'a App) -> Element<'a, Message> {
    let p = app.expand_spring.value.clamp(0.0, 1.0);
    let cs = UiScheme::lerp(&app.active_core_scheme(), &app.active_player_scheme(), p);
    let tw = app.active_app_weights();
    let blur_on = app.engine_state.prefs.blur;
    let (dock_fill, dock_border, dock_rad) = dock_surface_style(cs, tw, blur_on);
    let on_full_player = p > 0.55;
    let compact = app.win_size.width < 880.0;
    let show_labels = app.engine_state.prefs.desktop_show_tab_labels && !compact;

    let active_pill_bg = if tw.everything > 0.5 {
        cs.inverse_surface
    } else if tw.graphite > 0.5 || tw.solid > 0.5 {
        lerp_color(cs.surface_highest, cs.primary, if cs.dark { 0.22 } else { 0.14 })
    } else {
        cs.secondary_container
    };
    let active_pill_fg = if tw.everything > 0.5 {
        cs.inverse_on_surface
    } else if tw.graphite > 0.5 || tw.solid > 0.5 {
        cs.primary
    } else {
        cs.on_secondary_container
    };
    let cell_rad = if tw.graphite > 0.5 { 13.0 } else { 21.0 };

    // (1) Floating Tab Bar (ホーム | 検索 | ライブラリ) — ZERO hover/focus outlines!
    let tabs = [
        (DesktopTab::Home, "ホーム", icons::HOME, icons::HOME_O),
        (DesktopTab::Search, "検索", icons::SEARCH, icons::SEARCH),
        (DesktopTab::Library, "ライブラリ", icons::LIBRARY, icons::LIBRARY_O),
    ];
    let mut tab_row = row![].spacing(4).align_y(Alignment::Center);
    for (tab, label, ic_on, ic_off) in tabs {
        let selected = !on_full_player && app.browse_stack.is_empty() && app.active_tab == tab;
        let fg = if selected { active_pill_fg } else { cs.on_surface_variant };
        let bg = if selected { active_pill_bg } else { Color::TRANSPARENT };
        let mut inner = row![icon_svg(if selected { ic_on } else { ic_off }, 20.0, fg)]
            .spacing(6)
            .align_y(Alignment::Center);
        if show_labels {
            inner = inner.push(
                text(label)
                    .size(12.5)
                    .font(if tw.everything > 0.5 { FONT_MONO } else if selected { FONT_SANS_BOLD } else { FONT_SANS })
                    .color(fg),
            );
        }
        let slot_w = if show_labels { 100.0 } else { 54.0 };
        let btn = button(
            container(inner)
                .width(Length::Fill)
                .height(Length::Fill)
                .align_x(Alignment::Center)
                .align_y(Alignment::Center),
        )
        .width(Length::Fixed(slot_w))
        .height(Length::Fixed(42.0))
        .padding(0)
        .style(move |_t, status| {
            let eff_bg = if selected {
                bg
            } else if matches!(status, button::Status::Hovered) {
                with_alpha(cs.on_surface, 0.08)
            } else {
                Color::TRANSPARENT
            };
            button::Style {
                background: Some(Background::Color(eff_bg)),
                text_color: fg,
                border: Border { color: Color::TRANSPARENT, width: 0.0, radius: cell_rad.into() },
                shadow: Shadow::default(),
                snap: true,
            }
        })
        .on_press(Message::SelectTab(tab));
        tab_row = tab_row.push(btn);
    }

    let tab_bar = container(tab_row)
        .height(Length::Fixed(56.0))
        .padding(Padding::from([0, 7]))
        .align_y(Alignment::Center)
        .style(move |_| container::Style {
            background: Some(Background::Color(dock_fill)),
            border: Border {
                color: dock_border,
                width: if dock_border.a > 0.01 { 1.0 } else { 0.0 },
                radius: dock_rad.into(),
            },
            shadow: Shadow {
                color: Color::from_rgba(0.0, 0.0, 0.0, 0.24),
                offset: Vector::new(0.0, 4.0),
                blur_radius: 12.0,
            },
            ..container::Style::default()
        });

    // (2) Always-Visible 再生バー (collapses smoothly as Full Player expands!)
    let bar_w = if compact { 246.0 } else { 334.0 } * (1.0 - p);
    let play_bar_opt: Option<Element<'a, Message>> = if bar_w > 12.0 {
        let song = app.engine_state.current.as_ref();
        let has_song = song.is_some();
        let art_el: Element<'a, Message> = if let Some(s) = song {
            if let Some(h) = app.art_cache.get(&s.th) {
                container(image(h.clone()).width(40).height(40).content_fit(iced::ContentFit::Cover))
                    .width(40)
                    .height(40)
                    .clip(true)
                    .style(move |_| container::Style {
                        border: Border { radius: (if tw.graphite > 0.5 || tw.solid > 0.5 { 10.0 } else { 20.0 }).into(), ..Border::default() },
                        ..container::Style::default()
                    })
                    .into()
            } else {
                container(icon_svg(icons::NOTE, 18.0, cs.on_surface_variant))
                    .width(40)
                    .height(40)
                    .align_x(Alignment::Center)
                    .align_y(Alignment::Center)
                    .style(move |_| container::Style {
                        background: Some(Background::Color(cs.surface_highest)),
                        border: Border { radius: 10.0.into(), ..Border::default() },
                        ..container::Style::default()
                    })
                    .into()
            }
        } else {
            container(icon_svg(icons::NOTE, 18.0, cs.on_surface_variant))
                .width(40)
                .height(40)
                .align_x(Alignment::Center)
                .align_y(Alignment::Center)
                .style(move |_| container::Style {
                    background: Some(Background::Color(cs.surface_highest)),
                    border: Border { radius: 10.0.into(), ..Border::default() },
                    ..container::Style::default()
                })
                .into()
        };

        let title_str = song.map(|s| s.t.clone()).unwrap_or_else(|| "再生中の曲はありません".into());
        let sub_str = match song {
            Some(s) => {
                if app.engine_state.state == "ERROR" && !app.engine_state.error.is_empty() {
                    app.engine_state.error.clone()
                } else if app.engine_state.state == "LOADING" {
                    "読み込み中…".into()
                } else {
                    s.display_artist()
                }
            }
            None => "ホームや検索から曲を選んで再生".into(),
        };

        let play_bg = if !has_song {
            cs.surface_highest
        } else if tw.everything > 0.5 {
            NOTHING_RED
        } else if tw.solid > 0.5 {
            Color::TRANSPARENT
        } else {
            cs.primary
        };
        let play_fg = if !has_song {
            with_alpha(cs.on_surface_variant, 0.55)
        } else if tw.everything > 0.5 {
            Color::WHITE
        } else if tw.solid > 0.5 {
            cs.on_surface
        } else {
            cs.on_primary
        };
        let ctrl_fg = if has_song { cs.on_surface } else { with_alpha(cs.on_surface_variant, 0.4) };

        let dur = app.engine_state.dur.max(1) as f32;
        let prog = if has_song { (app.live_pos_ms as f32 / dur).clamp(0.0, 1.0) } else { 0.0 };
        let prog_fill_w = ((bar_w - 36.0_f32).max(0.0) * prog).max(0.0);

        let bar_content = column![
            row![
                mouse_area(
                    row![
                        art_el,
                        column![
                            text(title_str).size(13).font(FONT_SANS_BOLD).color(cs.on_surface).wrapping(text::Wrapping::None),
                            text(sub_str).size(11).font(FONT_SANS).color(if app.engine_state.state == "ERROR" { cs.error } else { cs.on_surface_variant }).wrapping(text::Wrapping::None),
                        ]
                        .spacing(1)
                        .width(Length::Fill)
                        .clip(true),
                    ]
                    .spacing(10)
                    .align_y(Alignment::Center)
                    .width(Length::Fill),
                )
                .on_press(Message::ExpandPlayer),
                row![
                    icon_btn(icons::PREV, 28.0, 15.0, Color::TRANSPARENT, ctrl_fg, 14.0, None, Message::PrevTrack),
                    icon_btn(
                        if app.engine_state.playing { icons::PAUSE } else { icons::PLAY },
                        34.0,
                        17.0,
                        play_bg,
                        play_fg,
                        if tw.graphite > 0.5 { 11.0 } else { 17.0 },
                        None,
                        Message::TogglePlay,
                    ),
                    icon_btn(icons::NEXT, 28.0, 15.0, Color::TRANSPARENT, ctrl_fg, 14.0, None, Message::NextTrack),
                ]
                .spacing(2)
                .align_y(Alignment::Center),
            ]
            .spacing(6)
            .align_y(Alignment::Center)
            .padding(Padding::from([0, 9]))
            .height(Length::Fixed(52.0)),
            // Slim progress line at bottom of PlayBar
            container(
                stack![
                    container(Space::new().width(Length::Fill).height(2.5)).style(move |_| container::Style {
                        background: Some(Background::Color(with_alpha(cs.on_surface, 0.14))),
                        border: Border { radius: 2.0.into(), ..Border::default() },
                        ..container::Style::default()
                    }),
                    container(Space::new().width(Length::Fixed(prog_fill_w)).height(2.5)).style(move |_| container::Style {
                        background: Some(Background::Color(if tw.everything > 0.5 { NOTHING_RED } else { cs.primary })),
                        border: Border { radius: 2.0.into(), ..Border::default() },
                        ..container::Style::default()
                    }),
                ]
            )
            .padding(Padding { top: 0.0, right: 18.0, bottom: 2.0, left: 18.0 }),
        ];

        Some(
            container(bar_content)
                .width(Length::Fixed(bar_w))
                .height(Length::Fixed(56.0))
                .clip(true)
                .style(move |_| container::Style {
                    background: Some(Background::Color(dock_fill)),
                    border: Border {
                        color: dock_border,
                        width: if dock_border.a > 0.01 { 1.0 } else { 0.0 },
                        radius: dock_rad.into(),
                    },
                    shadow: Shadow {
                        color: Color::from_rgba(0.0, 0.0, 0.0, 0.24),
                        offset: Vector::new(0.0, 4.0),
                        blur_radius: 12.0,
                    },
                    ..container::Style::default()
                })
                .into(),
        )
    } else {
        None
    };

    // (3) Balanced Volume Pill + Floating Cylindrical Odometer Chip ABOVE (zero focus outlines!)
    let eff_vol = if app.muted { 0.0 } else { app.engine_state.volume.clamp(0.0, 1.0) };
    let is_zero = app.muted || eff_vol < 0.005;
    let active_vol_col = if tw.everything > 0.5 { NOTHING_RED } else { cs.primary };

    let vol_slider = slider(0.0..=1.0, eff_vol, Message::SetVolume)
        .step(0.01_f32)
        .width(Length::Fill)
        .style(move |_t, _s| slider::Style {
            rail: slider::Rail {
                backgrounds: (
                    Background::Color(if tw.everything > 0.5 { cs.on_surface } else { active_vol_col }),
                    Background::Color(with_alpha(cs.on_surface, 0.17)),
                ),
                width: 4.5,
                border: Border { radius: 4.0.into(), ..Border::default() },
            },
            handle: slider::Handle {
                shape: slider::HandleShape::Circle { radius: 6.5 },
                background: Background::Color(if tw.everything > 0.5 { NOTHING_RED } else { active_vol_col }),
                border_width: 0.0,
                border_color: Color::TRANSPARENT,
            },
        });

    let vol_pill = mouse_area(
        container(
            row![
                icon_btn(
                    if is_zero { icons::VOLUME_MUTE } else { icons::VOLUME_UP },
                    32.0,
                    17.5,
                    Color::TRANSPARENT,
                    if is_zero { cs.error } else { cs.on_surface_variant },
                    16.0,
                    None,
                    Message::ToggleMute,
                ),
                vol_slider,
            ]
            .spacing(6)
            .align_y(Alignment::Center),
        )
        .width(Length::Fixed(if compact { 122.0 } else { 148.0 }))
        .height(Length::Fixed(56.0))
        .padding(Padding { top: 0.0, right: 14.0, bottom: 0.0, left: 8.0 })
        .align_y(Alignment::Center)
        .style(move |_| container::Style {
            background: Some(Background::Color(dock_fill)),
            border: Border {
                color: dock_border,
                width: if dock_border.a > 0.01 { 1.0 } else { 0.0 },
                radius: dock_rad.into(),
            },
            shadow: Shadow {
                color: Color::from_rgba(0.0, 0.0, 0.0, 0.22),
                offset: Vector::new(0.0, 4.0),
                blur_radius: 12.0,
            },
            ..container::Style::default()
        }),
    )
    .on_enter(Message::VolumeHover(true))
    .on_exit(Message::VolumeHover(false))
    .on_scroll(|delta| {
        let dy = match delta {
            mouse::ScrollDelta::Lines { y, .. } => y,
            mouse::ScrollDelta::Pixels { y, .. } => y / 30.0,
        };
        Message::VolumeWheel(dy)
    });

    // Floating Odometer chip ABOVE volume bar on hover / volume change!
    let vol_with_chip: Element<'a, Message> = if app.vol_chip_alpha.value > 0.02 {
        let a = app.vol_chip_alpha.value.clamp(0.0, 1.0);
        let chip_col = if is_zero { cs.error } else { cs.on_surface };
        let chip = container(
            row![
                icon_svg(if is_zero { icons::VOLUME_MUTE } else { icons::VOLUME_UP }, 13.0, if is_zero { cs.error } else { active_vol_col }),
                odometer_widget(
                    OdometerCanvas {
                        display_value: app.vol_odo_spring.value.clamp(0.0, 100.0),
                        suffix: "%".into(),
                        font_size: 12.0,
                        color: with_alpha(chip_col, a),
                        suffix_color: with_alpha(chip_col, a * 0.9),
                    },
                    44.0,
                    20.0,
                ),
            ]
            .spacing(5)
            .align_y(Alignment::Center),
        )
        .padding(Padding::from([4, 10]))
        .style(move |_| container::Style {
            background: Some(Background::Color(with_alpha(cs.surface_highest, 0.94 * a))),
            border: Border {
                color: if tw.everything > 0.5 { with_alpha(cs.outline, a) } else { Color::TRANSPARENT },
                width: if tw.everything > 0.5 { 1.0 } else { 0.0 },
                radius: (if tw.graphite > 0.5 { 11.0 } else { 99.0 }).into(),
            },
            shadow: Shadow {
                color: Color::from_rgba(0.0, 0.0, 0.0, 0.25 * a),
                offset: Vector::new(0.0, 3.0),
                blur_radius: 8.0,
            },
            ..container::Style::default()
        });
        column![chip, vol_pill]
            .spacing(6)
            .align_x(Alignment::Center)
            .into()
    } else {
        vol_pill.into()
    };

    // (4) Far-Right Independent Settings Button
    let set_sel = !on_full_player && app.browse_stack.is_empty() && app.active_tab == DesktopTab::Settings;
    let set_bg = if set_sel { active_pill_bg } else { dock_fill };
    let set_fg = if set_sel { active_pill_fg } else { cs.on_surface_variant };
    let settings_btn = container(
        icon_btn(
            icons::SETTINGS,
            56.0,
            22.0,
            set_bg,
            set_fg,
            dock_rad,
            if dock_border.a > 0.01 { Some(dock_border) } else { None },
            Message::SelectTab(DesktopTab::Settings),
        ),
    )
    .style(move |_| container::Style {
        shadow: Shadow {
            color: Color::from_rgba(0.0, 0.0, 0.0, 0.24),
            offset: Vector::new(0.0, 4.0),
            blur_radius: 12.0,
        },
        ..container::Style::default()
    });

    let mut dock_row = row![tab_bar].spacing(8).align_y(Alignment::End);
    if let Some(pb) = play_bar_opt {
        dock_row = dock_row.push(pb);
    }
    dock_row = dock_row.push(vol_with_chip).push(settings_btn);

    container(dock_row)
        .width(Length::Fill)
        .padding(Padding { top: 0.0, right: 16.0, bottom: 14.0, left: 16.0 })
        .align_x(Alignment::Center)
        .into()
}

/// Mobile-style Notification Chip / Snackbar overlay.
pub fn view_snack<'a>(app: &'a App) -> Option<Element<'a, Message>> {
    if !app.snack_visible || app.snack_msg.is_empty() {
        return None;
    }
    let cs = if app.expand_spring.value > 0.5 { app.active_player_scheme() } else { app.active_core_scheme() };
    let ic = if app.snack_error { icons::WARNING } else { icons::CHECK };
    let ic_col = if app.snack_error { cs.error } else { cs.primary };
    Some(
        container(
            container(
                row![
                    icon_svg(ic, 16.0, ic_col),
                    text(app.snack_msg.clone()).size(13.5).font(FONT_SANS_BOLD).color(cs.on_surface),
                ]
                .spacing(8)
                .align_y(Alignment::Center),
            )
            .padding(Padding::from([10, 18]))
            .style(move |_| container::Style {
                background: Some(Background::Color(cs.surface_highest)),
                border: Border { radius: 99.0.into(), ..Border::default() },
                shadow: Shadow {
                    color: Color::from_rgba(0.0, 0.0, 0.0, 0.32),
                    offset: Vector::new(0.0, 4.0),
                    blur_radius: 14.0,
                },
                ..container::Style::default()
            }),
        )
        .width(Length::Fill)
        .height(Length::Fill)
        .padding(Padding { top: 0.0, right: 16.0, bottom: 86.0, left: 16.0 })
        .align_x(Alignment::Center)
        .align_y(Alignment::End)
        .into(),
    )
}

/// Initial Setup Wizard & Update Complete overlay (reopenable from Settings -> About).
pub fn view_setup_overlay<'a>(app: &'a App) -> Option<Element<'a, Message>> {
    if app.launch_overlay == LaunchOverlay::None {
        return None;
    }
    let cs = app.active_core_scheme();
    let p = &app.engine_state.prefs;

    let body: Element<'a, Message> = match app.launch_overlay {
        LaunchOverlay::UpdateComplete => {
            column![
                svg(icons::brand_handle()).width(72).height(72),
                text("更新完了").size(28).font(FONT_SANS_BOLD).color(cs.on_surface),
                text(format!("Soniva FORM {}", app.engine_state.version))
                    .size(14)
                    .font(FONT_MONO)
                    .color(cs.primary),
                text("新しい Rust + wgpu ネイティブエンジンへアップデートされました。")
                    .size(14)
                    .font(FONT_SANS)
                    .color(cs.on_surface_variant),
                Space::new().height(12),
                pill_btn("音楽を聴く".into(), Some(icons::PLAY), cs.primary, cs.on_primary, 99.0, None, Message::CompleteSetup),
            ]
            .spacing(12)
            .align_x(Alignment::Center)
            .into()
        }
        LaunchOverlay::InitialSetup => {
            let themes = [(0, "Material"), (1, "Solid"), (3, "Graphite"), (2, "Everything")];
            let mut theme_row = row![].spacing(8);
            for (id, name) in themes {
                let sel = p.app_theme == id;
                theme_row = theme_row.push(pill_btn(
                    name.into(),
                    if sel { Some(icons::CHECK) } else { None },
                    if sel { cs.primary } else { cs.surface_high },
                    if sel { cs.on_primary } else { cs.on_surface },
                    99.0,
                    None,
                    Message::SetPrefInt("app_theme", id),
                ));
            }
            let modes = [(0, "システム"), (1, "ライト"), (2, "ダーク")];
            let mut mode_row = row![].spacing(8);
            for (id, name) in modes {
                let sel = p.theme_mode == id;
                mode_row = mode_row.push(pill_btn(
                    name.into(),
                    None,
                    if sel { cs.primary } else { cs.surface_high },
                    if sel { cs.on_primary } else { cs.on_surface },
                    99.0,
                    None,
                    Message::SetPrefInt("theme_mode", id),
                ));
            }
            column![
                svg(icons::brand_handle()).width(64).height(64),
                text("Soniva へようこそ").size(26).font(FONT_SANS_BOLD).color(cs.on_surface),
                text("デザインテーマと外観を選んで音楽を始めましょう（設定からいつでも変更できます）")
                    .size(13.5)
                    .font(FONT_SANS)
                    .color(cs.on_surface_variant),
                Space::new().height(8),
                text("アプリ全体のテーマ").size(13).font(FONT_SANS_BOLD).color(cs.on_surface_variant),
                theme_row,
                Space::new().height(4),
                text("テーマモード").size(13).font(FONT_SANS_BOLD).color(cs.on_surface_variant),
                mode_row,
                Space::new().height(16),
                pill_btn("セットアップを完了して開始".into(), Some(icons::CHECK), cs.primary, cs.on_primary, 99.0, None, Message::CompleteSetup),
            ]
            .spacing(10)
            .align_x(Alignment::Center)
            .into()
        }
        LaunchOverlay::None => unreachable!(),
    };

    Some(
        opaque(
            container(
                container(body)
                    .max_width(580.0)
                    .padding(32)
                    .style(move |_| container::Style {
                        background: Some(Background::Color(cs.surface_container)),
                        border: Border { radius: 28.0.into(), color: cs.outline_variant, width: 1.0 },
                        ..container::Style::default()
                    }),
            )
            .width(Length::Fill)
            .height(Length::Fill)
            .align_x(Alignment::Center)
            .align_y(Alignment::Center)
            .style(move |_| container::Style {
                background: Some(Background::Color(with_alpha(cs.surface, 0.96))),
                ..container::Style::default()
            }),
        )
        .into(),
    )
}

pub fn _keep_fmt_used(ms: i64) -> String { fmt_time_ms(ms) }
