//! Material 3 Expressive Chrome:
//! - Shared Material 3 primitives (`icon_svg`, `icon_btn`, `pill_btn`, `filter_pill`, `m3_segmented`)
//! - Transparent 42px Titlebar (zero divider seam, cross-tints into Full Now Playing)
//! - Always-visible 58px Floating Bottom Dock with TRUE `LiquidTabPill` sliding stretch indicator,
//!   Swipeable PlayBar (collapses smoothly as `MorphShell` blooms out!), Volume Pill + Floating
//!   Cylindrical Odometer Chip, and Settings Circle Button
//! - Pure vertical-slide `MotionBox` Notification Chip, Setup Wizard, and Update Modal.

use crate::material::{
    FONT_MONO, FONT_SANS, FONT_SANS_BOLD, MaterialScheme, OdometerCanvas, frosted_bg, icons,
    lerp_color, odometer_widget, with_alpha,
};
use crate::motion::{LiquidTabPill, MotionBox, SwipeDeck};
use crate::{App, DesktopTab, LaunchOverlay, Message};
use iced::widget::{
    Space, button, column, container, image, mouse_area, opaque, row, slider, stack, svg, text,
};
use iced::{
    Alignment, Background, Border, Color, ContentFit, Element, Length, Padding, Rectangle, Shadow,
    Vector, mouse,
};

pub fn icon_svg<'a>(path: &str, sz: f32, color: Color) -> Element<'a, Message> {
    svg(icons::handle(path))
        .width(Length::Fixed(sz))
        .height(Length::Fixed(sz))
        .style(move |_t, _s| svg::Style { color: Some(color) })
        .into()
}

pub fn icon_btn<'a>(
    path: &str,
    size: f32,
    icon_sz: f32,
    bg: Color,
    fg: Color,
    radius: f32,
    msg: Message,
) -> Element<'a, Message> {
    button(
        container(icon_svg(path, icon_sz, fg))
            .width(Length::Fill)
            .height(Length::Fill)
            .align_x(Alignment::Center)
            .align_y(Alignment::Center),
    )
    .width(Length::Fixed(size))
    .height(Length::Fixed(size))
    .padding(0)
    .style(move |_t, status| {
        let fill = match status {
            button::Status::Hovered => {
                if bg.a < 0.01 { with_alpha(fg, 0.09) } else { lerp_color(bg, Color::WHITE, 0.10) }
            }
            button::Status::Pressed => {
                if bg.a < 0.01 { with_alpha(fg, 0.16) } else { lerp_color(bg, Color::BLACK, 0.12) }
            }
            _ => bg,
        };
        let r = if matches!(status, button::Status::Pressed) { radius * 0.72 } else { radius };
        button::Style {
            background: if fill.a > 0.004 { Some(Background::Color(fill)) } else { None },
            text_color: fg,
            border: Border { radius: r.into(), ..Border::default() },
            shadow: Shadow::default(),
            snap: true,
        }
    })
    .on_press(msg)
    .into()
}

pub fn filter_pill<'a>(
    label: String,
    selected: bool,
    cs: MaterialScheme,
    blur: bool,
    msg: Message,
) -> Element<'a, Message> {
    let base_bg = if selected { cs.secondary_container } else { cs.surface_high };
    let fg = if selected { cs.on_secondary_container } else { cs.on_surface_variant };
    button(text(label).size(13.0).font(if selected { FONT_SANS_BOLD } else { FONT_SANS }).color(fg))
        .padding(Padding::from([7, 14]))
        .style(move |_t, st| {
            let fill = match st {
                button::Status::Hovered => if selected { lerp_color(base_bg, Color::WHITE, 0.07) } else { cs.surface_highest },
                button::Status::Pressed => lerp_color(base_bg, Color::BLACK, 0.08),
                _ => base_bg,
            };
            button::Style {
                background: Some(if selected { Background::Color(fill) } else { frosted_bg(fill, cs.dark, blur) }),
                text_color: fg,
                border: Border { radius: 99.0.into(), ..Border::default() },
                shadow: Shadow::default(),
                snap: true,
            }
        })
        .on_press(msg)
        .into()
}

pub fn pill_btn<'a>(
    label: String,
    icon: Option<&str>,
    primary: bool,
    tonal: bool,
    cs: MaterialScheme,
    msg: Message,
) -> Element<'a, Message> {
    let (bg, fg) = if primary {
        (cs.primary, cs.on_primary)
    } else if tonal {
        (cs.secondary_container, cs.on_secondary_container)
    } else {
        (cs.surface_high, cs.on_surface)
    };
    let mut r = row![].spacing(7).align_y(Alignment::Center);
    if let Some(ic) = icon {
        r = r.push(icon_svg(ic, 16.0, fg));
    }
    if !label.is_empty() {
        r = r.push(text(label).size(13.5).font(FONT_SANS_BOLD).color(fg));
    }
    button(r)
        .padding(Padding::from([9, 16]))
        .style(move |_t, st| {
            let fill = match st {
                button::Status::Hovered => lerp_color(bg, if primary { Color::WHITE } else { cs.on_surface }, 0.08),
                button::Status::Pressed => lerp_color(bg, Color::BLACK, 0.10),
                _ => bg,
            };
            button::Style {
                background: Some(Background::Color(fill)),
                text_color: fg,
                border: Border { radius: 99.0.into(), ..Border::default() },
                shadow: Shadow::default(),
                snap: true,
            }
        })
        .on_press(msg)
        .into()
}

/// Material 3 Expressive Connected Segmented Group (`42px` tall, `3px` gaps, `21px` outer/selected corners, `8px` inner).
pub fn m3_segmented<'a>(
    options: &[&'a str],
    selected: usize,
    cs: MaterialScheme,
    make_msg: impl Fn(usize) -> Message,
) -> Element<'a, Message> {
    let mut r = row![].spacing(3).height(Length::Fixed(42.0));
    let last = options.len().saturating_sub(1);
    for (i, &lbl) in options.iter().enumerate() {
        let sel = i == selected;
        let bg = if sel { cs.primary } else { cs.surface_high };
        let fg = if sel { cs.on_primary } else { cs.on_surface };
        let rad = if sel {
            iced::border::Radius::from(21.0)
        } else {
            iced::border::Radius {
                top_left: if i == 0 { 21.0 } else { 8.0 },
                bottom_left: if i == 0 { 21.0 } else { 8.0 },
                top_right: if i == last { 21.0 } else { 8.0 },
                bottom_right: if i == last { 21.0 } else { 8.0 },
            }
        };
        let mut inner = row![].spacing(5).align_y(Alignment::Center);
        if sel {
            inner = inner.push(icon_svg(icons::CHECK, 14.0, fg));
        }
        inner = inner.push(text(lbl).size(12.5).font(FONT_SANS_BOLD).color(fg));
        r = r.push(
            button(container(inner).width(Length::Fill).height(Length::Fill).align_x(Alignment::Center).align_y(Alignment::Center))
                .width(Length::Fill)
                .height(Length::Fill)
                .padding(Padding::from([0, 8]))
                .style(move |_t, st| button::Style {
                    background: Some(Background::Color(if !sel && matches!(st, button::Status::Hovered) { cs.surface_highest } else { bg })),
                    text_color: fg,
                    border: Border { radius: rad, ..Border::default() },
                    shadow: Shadow::default(),
                    snap: true,
                })
                .on_press(make_msg(i)),
        );
    }
    r.into()
}

/// Computes the exact PlayBar rect in window coordinates so `MorphShell` blooms out of the exact dock seat!
pub fn playbar_origin_rect(app: &App) -> Rectangle {
    let win_w = app.win_size.width;
    let win_h = app.win_size.height;
    let compact = win_w < 880.0;
    let ultra = win_w < 640.0;
    let show_labels = app.engine_state.prefs.desktop_show_tab_labels && !compact;
    let gap = if ultra { 6.0 } else { 8.0 };
    let tab_w = (if show_labels { 104.0 } else { 62.0 }) * 3.0 + 16.0;
    let bar_w = if ultra { 192.0 } else if compact { 246.0 } else { 332.0 };
    let vol_w = if ultra { 118.0 } else { 146.0 };
    let set_w = 58.0;
    let total_w = tab_w + gap + bar_w + gap + vol_w + gap + set_w;
    let start_x = ((win_w - total_w) * 0.5).max(10.0);
    Rectangle {
        x: start_x + tab_w + gap,
        y: (win_h - 14.0 - 58.0).max(0.0),
        width: bar_w,
        height: 58.0,
    }
}

/// Transparent 42px Titlebar — zero bottom seam, smoothly cross-tints into Full Now Playing.
pub fn view_titlebar<'a>(app: &'a App) -> Element<'a, Message> {
    let p = app.expand_spring.value.clamp(0.0, 1.0);
    let cs = app.active_core_scheme();
    let ps = app.active_player_scheme();
    let fg_main = lerp_color(cs.on_surface, ps.on_surface, p);
    let fg_muted = lerp_color(cs.on_surface_variant, ps.on_surface_variant, p);
    let badge_a = (1.0 - 1.4 * p).clamp(0.0, 1.0);

    let mut left_row = row![
        svg(icons::brand_handle()).width(Length::Fixed(20.0)).height(Length::Fixed(20.0)),
        text("Soniva").size(14.0).font(FONT_SANS_BOLD).color(fg_main),
    ]
    .spacing(9)
    .align_y(Alignment::Center);

    if badge_a > 0.04 {
        left_row = left_row.push(Space::new().width(2));
        let auth = &app.engine_state.auth;
        let sync_chip = |lbl: &'static str, bg: Color, fg: Color| -> Element<'a, Message> {
            container(
                row![
                    container(Space::new().width(6).height(6)).style(move |_| container::Style {
                        background: Some(Background::Color(with_alpha(fg, badge_a))),
                        border: Border { radius: 3.0.into(), ..Border::default() },
                        ..container::Style::default()
                    }),
                    text(lbl).size(11.0).font(FONT_SANS_BOLD).color(with_alpha(fg, badge_a)),
                ]
                .spacing(5)
                .align_y(Alignment::Center),
            )
            .padding(Padding::from([3, 9]))
            .style(move |_| container::Style {
                background: Some(Background::Color(with_alpha(bg, 0.84 * badge_a))),
                border: Border { radius: 99.0.into(), ..Border::default() },
                ..container::Style::default()
            })
            .into()
        };
        if auth.ytm_logged_in {
            left_row = left_row.push(sync_chip("YTM", cs.primary_container, cs.on_primary_container));
        }
        if auth.sc_logged_in {
            left_row = left_row.push(sync_chip("SC", cs.tertiary_container, cs.on_tertiary_container));
        }
        if app.engine_state.discord.active {
            left_row = left_row.push(sync_chip("Discord", cs.secondary_container, cs.on_secondary_container));
        }
        if !app.connected && !app.engine_status.is_empty() {
            left_row = left_row.push(text(app.engine_status.as_str()).size(11.0).color(with_alpha(fg_muted, 0.8)));
        }
    }

    let drag_region = mouse_area(
        container(left_row).width(Length::Fill).height(Length::Fill).align_y(Alignment::Center),
    )
    .on_press(Message::WindowDrag)
    .on_double_click(Message::WindowToggleMaximize);

    let win_btn = |path: &str, is_close: bool, msg: Message| -> Element<'a, Message> {
        let err_bg = cs.error;
        let err_fg = cs.on_error;
        button(
            container(icon_svg(path, 15.5, fg_muted))
                .width(Length::Fill)
                .height(Length::Fill)
                .align_x(Alignment::Center)
                .align_y(Alignment::Center),
        )
        .width(Length::Fixed(36.0))
        .height(Length::Fixed(28.0))
        .padding(0)
        .style(move |_t, status| {
            let (bg, tc) = match status {
                button::Status::Hovered => if is_close { (err_bg, err_fg) } else { (with_alpha(fg_main, 0.09), fg_main) },
                button::Status::Pressed => if is_close { (lerp_color(err_bg, Color::BLACK, 0.14), err_fg) } else { (with_alpha(fg_main, 0.16), fg_main) },
                _ => (Color::TRANSPARENT, fg_muted),
            };
            button::Style {
                background: if bg.a > 0.005 { Some(Background::Color(bg)) } else { None },
                text_color: tc,
                border: Border { radius: 14.0.into(), ..Border::default() },
                shadow: Shadow::default(),
                snap: true,
            }
        })
        .on_press(msg)
        .into()
    };

    container(
        row![
            drag_region,
            row![
                win_btn(icons::MINIMIZE, false, Message::WindowMinimize),
                win_btn(icons::MAXIMIZE, false, Message::WindowToggleMaximize),
                win_btn(icons::CLOSE, true, Message::WindowClose),
            ]
            .spacing(4)
            .align_y(Alignment::Center),
        ]
        .align_y(Alignment::Center)
        .height(Length::Fill),
    )
    .width(Length::Fill)
    .height(Length::Fixed(42.0))
    .padding(Padding { top: 0.0, right: 10.0, bottom: 0.0, left: 18.0 })
    .into()
}

/// Always-visible 58px Material 3 Expressive Floating Bottom Dock:
/// `[LiquidTabBar] [Swipeable PlayBar -> collapses smoothly into MorphShell] [Volume + Floating Odometer Chip] [Settings]`
pub fn view_bottom_dock<'a>(app: &'a App) -> Element<'a, Message> {
    let p = app.expand_spring.value.clamp(0.0, 1.0);
    let cs = MaterialScheme::lerp(&app.active_core_scheme(), &app.active_player_scheme(), p);
    let blur = app.engine_state.prefs.blur;

    let win_w = app.win_size.width;
    let compact = win_w < 880.0;
    let ultra = win_w < 640.0;
    let show_labels = app.engine_state.prefs.desktop_show_tab_labels && !compact;
    let dock_gap = if ultra { 6.0 } else { 8.0 };

    let dock_bg = frosted_bg(cs.dock_fill(false), cs.dark, blur);
    let bar_bg = frosted_bg(cs.dock_fill(true), cs.dark, blur);
    let dock_shadow = Shadow {
        color: Color::from_rgba(0.0, 0.0, 0.0, 0.25),
        offset: Vector::new(0.0, 5.0),
        blur_radius: 14.0,
    };

    // (1) Liquid-Stretch FloatingTabBar (`ホーム | 検索 | ライブラリ`)
    let slot_w = if show_labels { 104.0 } else { 62.0 };
    let selected_idx = if p > 0.55 {
        None
    } else {
        match app.active_tab {
            DesktopTab::Home => Some(0),
            DesktopTab::Search => Some(1),
            DesktopTab::Library => Some(2),
            DesktopTab::Settings => None,
        }
    };

    let tabs = [
        (DesktopTab::Home, "ホーム", icons::HOME, icons::HOME_O),
        (DesktopTab::Search, "検索", icons::SEARCH, icons::SEARCH),
        (DesktopTab::Library, "ライブラリ", icons::LIBRARY, icons::LIBRARY_O),
    ];
    let mut tab_row = row![].spacing(0).align_y(Alignment::Center);
    for (idx, (tab, lbl, ic_on, ic_off)) in tabs.into_iter().enumerate() {
        let active = selected_idx == Some(idx);
        let fg = if active { cs.on_secondary_container } else { cs.on_surface_variant };
        let mut inner = row![icon_svg(if active { ic_on } else { ic_off }, 21.0, fg)]
            .spacing(6)
            .align_y(Alignment::Center);
        if show_labels {
            inner = inner.push(text(lbl).size(12.5).font(if active { FONT_SANS_BOLD } else { FONT_SANS }).color(fg));
        }
        tab_row = tab_row.push(
            button(
                container(inner)
                    .width(Length::Fill)
                    .height(Length::Fill)
                    .align_x(Alignment::Center)
                    .align_y(Alignment::Center),
            )
            .width(Length::Fixed(slot_w))
            .height(Length::Fixed(42.0))
            .padding(0)
            .style(move |_t, st| button::Style {
                background: if !active && matches!(st, button::Status::Hovered) {
                    Some(Background::Color(with_alpha(cs.on_surface, 0.07)))
                } else {
                    None
                },
                text_color: fg,
                border: Border { radius: 21.0.into(), ..Border::default() },
                shadow: Shadow::default(),
                snap: true,
            })
            .on_press(Message::SelectTab(tab)),
        );
    }

    let tab_pill = container(LiquidTabPill::new(
        container(tab_row)
            .height(Length::Fixed(58.0))
            .padding(Padding::from([0, 8]))
            .align_y(Alignment::Center),
        selected_idx,
        slot_w,
        8.0,
        42.0,
        cs.secondary_container,
        21.0,
    ))
    .height(Length::Fixed(58.0))
    .style(move |_| container::Style {
        background: Some(dock_bg),
        border: Border { radius: 29.0.into(), ..Border::default() },
        shadow: dock_shadow,
        ..container::Style::default()
    });

    // (2) Swipeable PlayBar — collapses smoothly to 0 as `MorphShell` blooms into Full Player!
    let resting_bar_w = if ultra { 192.0 } else if compact { 246.0 } else { 332.0 };
    let bar_w = resting_bar_w * (1.0 - p);
    let playbar_el: Option<Element<'a, Message>> = if bar_w > 52.0 && p < 0.85 {
        let cur = app.engine_state.current.as_ref();
        let has_song = cur.is_some();
        let title_str = cur.map(|s| s.t.as_str()).unwrap_or("再生中の曲はありません");
        let sub_str = if app.engine_state.state == "ERROR" && !app.engine_state.error.is_empty() {
            app.engine_state.error.clone()
        } else if let Some(s) = cur {
            s.display_artist()
        } else {
            "ホームや検索から曲を選んで再生".into()
        };

        let art_el: Element<'a, Message> = if let Some(h) = app.current_art_handle.as_ref() {
            container(image(h.clone()).width(Length::Fixed(40.0)).height(Length::Fixed(40.0)).content_fit(ContentFit::Cover))
                .width(Length::Fixed(40.0))
                .height(Length::Fixed(40.0))
                .clip(true)
                .style(|_| container::Style { border: Border { radius: 20.0.into(), ..Border::default() }, ..container::Style::default() })
                .into()
        } else {
            container(icon_svg(icons::NOTE, 19.0, with_alpha(cs.on_surface_variant, 0.72)))
                .width(Length::Fixed(40.0))
                .height(Length::Fixed(40.0))
                .align_x(Alignment::Center)
                .align_y(Alignment::Center)
                .style(move |_| container::Style {
                    background: Some(Background::Color(cs.surface_highest)),
                    border: Border { radius: 20.0.into(), ..Border::default() },
                    ..container::Style::default()
                })
                .into()
        };

        let ctrl_fg = if has_song { cs.on_surface } else { with_alpha(cs.on_surface_variant, 0.4) };
        let play_bg = if has_song { cs.primary } else { cs.surface_highest };
        let play_fg = if has_song { cs.on_primary } else { with_alpha(cs.on_surface_variant, 0.55) };
        let play_r = if has_song && app.engine_state.playing { 12.0 } else { 18.0 };

        let dur = app.engine_state.dur.max(1) as f32;
        let prog = if has_song { (app.live_pos_ms as f32 / dur).clamp(0.0, 1.0) } else { 0.0 };
        let buf = if has_song { app.live_buf_pct.clamp(0.0, 1.0) } else { 0.0 };
        let line_w = (bar_w - 48.0).max(0.0);

        let swipeable_meta = SwipeDeck::new(
            row![
                art_el,
                column![
                    text(title_str).size(13.5).font(FONT_SANS_BOLD).color(cs.on_surface).wrapping(text::Wrapping::None),
                    text(sub_str).size(11.5).font(FONT_SANS).color(if app.engine_state.state == "ERROR" { cs.error } else { cs.on_surface_variant }).wrapping(text::Wrapping::None),
                ]
                .spacing(1)
                .width(Length::Fill)
                .clip(true),
            ]
            .spacing(10)
            .align_y(Alignment::Center)
            .width(Length::Fill),
            0.0,
            56.0,
            |dir| if dir > 0 { Message::NextTrack } else { Message::PrevTrack },
        )
        .on_tap(Message::ExpandPlayer);

        let bar_inner = column![
            row![
                swipeable_meta,
                row![
                    icon_btn(icons::PREV, 30.0, 15.5, Color::TRANSPARENT, ctrl_fg, 15.0, Message::PrevTrack),
                    icon_btn(if app.engine_state.playing { icons::PAUSE } else { icons::PLAY }, 36.0, 18.0, play_bg, play_fg, play_r, Message::TogglePlay),
                    icon_btn(icons::NEXT, 30.0, 15.5, Color::TRANSPARENT, ctrl_fg, 15.0, Message::NextTrack),
                ]
                .spacing(2)
                .align_y(Alignment::Center),
            ]
            .spacing(6)
            .align_y(Alignment::Center)
            .padding(Padding::from([0, 9]))
            .height(Length::Fixed(53.0)),
            container(stack![
                container(Space::new().width(Length::Fill).height(2.5)).style(move |_| container::Style {
                    background: Some(Background::Color(with_alpha(cs.on_surface, 0.14))),
                    border: Border { radius: 2.0.into(), ..Border::default() },
                    ..container::Style::default()
                }),
                container(Space::new().width(Length::Fixed(line_w * buf)).height(2.5)).style(move |_| container::Style {
                    background: Some(Background::Color(with_alpha(cs.primary, 0.30))),
                    border: Border { radius: 2.0.into(), ..Border::default() },
                    ..container::Style::default()
                }),
                container(Space::new().width(Length::Fixed(line_w * prog)).height(2.5)).style(move |_| container::Style {
                    background: Some(Background::Color(cs.primary)),
                    border: Border { radius: 2.0.into(), ..Border::default() },
                    ..container::Style::default()
                }),
            ])
            .padding(Padding { top: 0.0, right: 24.0, bottom: 2.5, left: 24.0 }),
        ];

        Some(
            container(bar_inner)
                .width(Length::Fixed(bar_w))
                .height(Length::Fixed(58.0))
                .clip(true)
                .style(move |_| container::Style {
                    background: Some(bar_bg),
                    border: Border { radius: 29.0.into(), ..Border::default() },
                    shadow: dock_shadow,
                    ..container::Style::default()
                })
                .into(),
        )
    } else {
        None
    };

    // (3) Floating Volume Pill + Floating Cylindrical Odometer Chip ABOVE (`-42px`)
    let eff_vol = if app.muted { 0.0 } else { app.engine_state.volume.clamp(0.0, 1.0) };
    let is_zero = app.muted || eff_vol < 0.005;
    let vol_w = if ultra { 118.0 } else { 146.0 };

    let vol_slider = slider(0.0..=1.0, eff_vol, Message::SetVolume)
        .step(0.01_f32)
        .width(Length::Fill)
        .style(move |_t, _s| slider::Style {
            rail: slider::Rail {
                backgrounds: (Background::Color(cs.primary), Background::Color(with_alpha(cs.on_surface, 0.17))),
                width: 5.0,
                border: Border { radius: 4.0.into(), ..Border::default() },
            },
            handle: slider::Handle {
                shape: slider::HandleShape::Circle { radius: 6.5 },
                background: Background::Color(cs.primary),
                border_width: 0.0,
                border_color: Color::TRANSPARENT,
            },
        });

    let vol_pill = mouse_area(
        container(
            row![
                icon_btn(
                    if is_zero { icons::VOLUME_MUTE } else { icons::VOLUME_UP },
                    34.0,
                    18.0,
                    Color::TRANSPARENT,
                    if is_zero { cs.error } else { cs.on_surface_variant },
                    17.0,
                    Message::ToggleMute,
                ),
                vol_slider,
            ]
            .spacing(8)
            .align_y(Alignment::Center),
        )
        .width(Length::Fixed(vol_w))
        .height(Length::Fixed(58.0))
        .padding(Padding { top: 0.0, right: 14.0, bottom: 0.0, left: 8.0 })
        .align_y(Alignment::Center)
        .style(move |_| container::Style {
            background: Some(dock_bg),
            border: Border { radius: 29.0.into(), ..Border::default() },
            shadow: dock_shadow,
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

    let vol_el: Element<'a, Message> = if app.vol_chip_alpha.value > 0.02 {
        let a = app.vol_chip_alpha.value.clamp(0.0, 1.0);
        let chip_col = if is_zero { cs.error } else { cs.on_surface };
        let chip = container(
            row![
                icon_svg(if is_zero { icons::VOLUME_MUTE } else { icons::VOLUME_UP }, 13.5, if is_zero { cs.error } else { cs.primary }),
                odometer_widget(
                    OdometerCanvas {
                        display_value: app.vol_odo_spring.value.clamp(0.0, 100.0),
                        suffix: "%".into(),
                        font_size: 12.0,
                        color: with_alpha(chip_col, a),
                        suffix_color: with_alpha(chip_col, a * 0.9),
                    },
                    44.0,
                    18.0,
                ),
            ]
            .spacing(5)
            .align_y(Alignment::Center),
        )
        .height(Length::Fixed(31.0))
        .padding(Padding::from([0, 11]))
        .align_y(Alignment::Center)
        .style(move |_| container::Style {
            background: Some(frosted_bg(with_alpha(cs.surface_highest, a), cs.dark, blur)),
            border: Border { radius: 99.0.into(), ..Border::default() },
            shadow: Shadow { color: Color::from_rgba(0.0, 0.0, 0.0, 0.24 * a), offset: Vector::new(0.0, 3.0), blur_radius: 8.0 },
            ..container::Style::default()
        });
        column![chip, Space::new().height(8), vol_pill].align_x(Alignment::Center).into()
    } else {
        vol_pill.into()
    };

    // (4) Rightmost Settings Circle Button (`58×58px`, inner `44×44px` active pill)
    let set_active = p <= 0.55 && app.active_tab == DesktopTab::Settings;
    let set_fg = if set_active { cs.on_secondary_container } else { cs.on_surface_variant };
    let set_btn = button(
        container(
            container(icon_svg(icons::SETTINGS, 22.0, set_fg))
                .width(Length::Fixed(44.0))
                .height(Length::Fixed(44.0))
                .align_x(Alignment::Center)
                .align_y(Alignment::Center)
                .style(move |_| container::Style {
                    background: if set_active { Some(Background::Color(cs.secondary_container)) } else { None },
                    border: Border { radius: 22.0.into(), ..Border::default() },
                    ..container::Style::default()
                }),
        )
        .width(Length::Fill)
        .height(Length::Fill)
        .align_x(Alignment::Center)
        .align_y(Alignment::Center),
    )
    .width(Length::Fixed(58.0))
    .height(Length::Fixed(58.0))
    .padding(0)
    .style(move |_t, st| button::Style {
        background: Some(if !set_active && matches!(st, button::Status::Hovered) {
            Background::Color(lerp_color(cs.dock_fill(false), cs.on_surface, 0.08))
        } else {
            dock_bg
        }),
        text_color: set_fg,
        border: Border { radius: 29.0.into(), ..Border::default() },
        shadow: dock_shadow,
        snap: true,
    })
    .on_press(Message::SelectTab(DesktopTab::Settings));

    let mut dock_row = row![tab_pill].spacing(dock_gap).align_y(Alignment::End);
    if let Some(pb) = playbar_el {
        dock_row = dock_row.push(pb);
    }
    dock_row = dock_row.push(vol_el).push(set_btn);

    container(dock_row)
        .width(Length::Fill)
        .height(Length::Fill)
        .align_x(Alignment::Center)
        .align_y(Alignment::End)
        .padding(Padding { top: 0.0, right: if ultra { 10.0 } else { 18.0 }, bottom: 14.0, left: if ultra { 10.0 } else { 18.0 } })
        .into()
}

/// Pure vertical-slide Material Notification Chip via GPU `MotionBox` (zero fade/scale pop!).
pub fn view_snack<'a>(app: &'a App) -> Option<Element<'a, Message>> {
    let slide = app.snack_spring.value.clamp(0.0, 1.0);
    if slide < 0.01 || app.snack_text.is_empty() {
        return None;
    }
    let cs = if app.expand_spring.value > 0.5 { app.active_player_scheme() } else { app.active_core_scheme() };
    let blur = app.engine_state.prefs.blur;
    let fill = lerp_color(cs.surface_highest, cs.primary_container, if cs.dark { 0.28 } else { 0.34 });
    let base_bottom = if app.launch_overlay.is_some() { 28.0 } else { 88.0 };
    let offset_y = (1.0 - slide) * (base_bottom + 72.0);

    let chip = container(
        row![
            icon_svg(icons::CHECK, 18.0, cs.primary),
            text(app.snack_text.as_str()).size(14.0).font(FONT_SANS_BOLD).color(cs.on_surface),
        ]
        .spacing(9)
        .align_y(Alignment::Center),
    )
    .height(Length::Fixed(42.0))
    .padding(Padding { top: 0.0, right: 16.0, bottom: 0.0, left: 14.0 })
    .align_y(Alignment::Center)
    .style(move |_| container::Style {
        background: Some(frosted_bg(fill, cs.dark, blur)),
        border: Border { radius: 99.0.into(), ..Border::default() },
        shadow: Shadow { color: Color::from_rgba(0.0, 0.0, 0.0, 0.28), offset: Vector::new(0.0, 4.0), blur_radius: 12.0 },
        ..container::Style::default()
    });

    Some(
        MotionBox::new(
            container(chip)
                .width(Length::Fill)
                .height(Length::Fill)
                .align_x(Alignment::Center)
                .align_y(Alignment::End)
                .padding(Padding { top: 0.0, right: 16.0, bottom: base_bottom, left: 16.0 }),
        )
        .offset(0.0, offset_y)
        .into(),
    )
}

/// Clean Material 3 Expressive Setup Wizard & Update Complete Hero Overlay.
pub fn view_setup_overlay<'a>(app: &'a App, kind: LaunchOverlay) -> Element<'a, Message> {
    let cs = app.active_core_scheme();
    let ver = &app.engine_state.version;
    let p = &app.engine_state.prefs;

    let hero_blob = container(
        container(svg(icons::brand_handle()).width(Length::Fixed(116.0)).height(Length::Fixed(116.0)))
            .width(Length::Fixed(236.0))
            .height(Length::Fixed(236.0))
            .align_x(Alignment::Center)
            .align_y(Alignment::Center)
            .style(move |_| container::Style {
                background: Some(Background::Color(cs.primary_container)),
                border: Border { radius: 72.0.into(), ..Border::default() },
                shadow: Shadow { color: with_alpha(cs.primary, 0.26), offset: Vector::new(0.0, 12.0), blur_radius: 28.0 },
                ..container::Style::default()
            }),
    )
    .width(Length::FillPortion(46))
    .align_x(Alignment::Center);

    let hero_cta = |label: &'static str, msg: Message| -> Element<'a, Message> {
        button(
            container(row![icon_svg(icons::PLAY, 20.0, cs.on_primary), text(label).size(17.0).font(FONT_SANS_BOLD).color(cs.on_primary)].spacing(10).align_y(Alignment::Center))
                .width(Length::Fixed(256.0))
                .height(Length::Fixed(62.0))
                .align_x(Alignment::Center)
                .align_y(Alignment::Center),
        )
        .padding(0)
        .style(move |_t, st| button::Style {
            background: Some(Background::Color(if matches!(st, button::Status::Hovered) { lerp_color(cs.primary, Color::WHITE, 0.08) } else { cs.primary })),
            text_color: cs.on_primary,
            border: Border { radius: (if matches!(st, button::Status::Pressed) { 16.0 } else { 32.0 }).into(), ..Border::default() },
            shadow: Shadow { color: with_alpha(cs.primary, 0.35), offset: Vector::new(0.0, 8.0), blur_radius: 18.0 },
            snap: true,
        })
        .on_press(msg)
        .into()
    };

    let body: Element<'a, Message> = match kind {
        LaunchOverlay::UpdateComplete => {
            let prev = if p.last_app_version.is_empty() { "旧バージョン" } else { p.last_app_version.as_str() };
            let right = column![
                container(text(format!("FORM {prev}  →  FORM {ver}")).size(12.5).font(FONT_MONO).color(cs.on_surface))
                    .padding(Padding::from([6, 14]))
                    .style(move |_| container::Style { background: Some(Background::Color(cs.surface_high)), border: Border { radius: 99.0.into(), ..Border::default() }, ..container::Style::default() }),
                text("更新完了").size(34).font(FONT_SANS_BOLD).color(cs.on_surface),
                text("さあ、音楽を楽しみましょう").size(16).color(cs.on_surface_variant),
                Space::new().height(10),
                hero_cta("音楽を聴く", Message::FinishSetup),
            ]
            .spacing(12)
            .width(Length::FillPortion(54));
            row![hero_blob, right].spacing(24).align_y(Alignment::Center).into()
        }
        LaunchOverlay::InitialSetup => {
            let right = column![
                container(text(format!("FORM {ver} • Material 3 Expressive")).size(12).font(FONT_MONO).color(cs.on_primary_container))
                    .padding(Padding::from([5, 13]))
                    .style(move |_| container::Style { background: Some(Background::Color(cs.primary_container)), border: Border { radius: 99.0.into(), ..Border::default() }, ..container::Style::default() }),
                text("Soniva へようこそ").size(34).font(FONT_SANS_BOLD).color(cs.on_surface),
                text("YouTube Music・SoundCloud・ローカル音源を滑らかな Material 3 Expressive UI と高音質 DSEE / EQ で楽しめます。").size(14.5).color(cs.on_surface_variant),
                Space::new().height(6),
                m3_segmented(&["ライト", "ダーク", "自動"], match p.theme_mode { 1 => 0, 2 => 1, _ => 2 }, cs, |i| {
                    Message::SetPrefInt("theme_mode", match i { 0 => 1, 1 => 2, _ => 0 })
                }),
                Space::new().height(10),
                hero_cta("はじめる", Message::FinishSetup),
            ]
            .spacing(12)
            .width(Length::FillPortion(54));
            row![hero_blob, right].spacing(24).align_y(Alignment::Center).into()
        }
    };

    opaque(
        container(body)
            .width(Length::Fill)
            .height(Length::Fill)
            .padding(Padding { top: 48.0, right: 36.0, bottom: 24.0, left: 36.0 })
            .align_y(Alignment::Center)
            .style(move |_| container::Style { background: Some(Background::Color(cs.surface)), ..container::Style::default() }),
    )
}

pub fn view_update_dialog<'a>(app: &'a App) -> Option<Element<'a, Message>> {
    let upd = app.engine_state.update.as_ref()?;
    if !app.show_update_dialog || upd.status != "available" {
        return None;
    }
    let next_ver = if !upd.tag.is_empty() { upd.tag.as_str() } else { upd.latest.as_str() };
    let cs = app.active_core_scheme();
    let card = container(
        column![
            row![
                container(icon_svg(icons::SPARKLE, 20.0, cs.on_primary_container))
                    .width(Length::Fixed(38.0))
                    .height(Length::Fixed(38.0))
                    .align_x(Alignment::Center)
                    .align_y(Alignment::Center)
                    .style(move |_| container::Style { background: Some(Background::Color(cs.primary_container)), border: Border { radius: 19.0.into(), ..Border::default() }, ..container::Style::default() }),
                column![
                    text("新しいアップデートが利用可能です").size(17).font(FONT_SANS_BOLD).color(cs.on_surface),
                    text(format!("FORM {} → {}", app.engine_state.version, next_ver)).size(12).font(FONT_MONO).color(cs.primary),
                ].spacing(2),
            ].spacing(12).align_y(Alignment::Center),
            container(text(if upd.notes.is_empty() { "最新の改善と不具合修正が含まれます。" } else { upd.notes.as_str() }).size(13).color(cs.on_surface_variant))
                .width(Length::Fill)
                .padding(14)
                .style(move |_| container::Style { background: Some(Background::Color(cs.surface_container)), border: Border { radius: 16.0.into(), ..Border::default() }, ..container::Style::default() }),
            row![
                pill_btn("GitHub を開く".into(), Some(icons::OPEN_IN_NEW), false, false, cs, Message::OpenExternalUrl(upd.html_url.clone())),
                Space::new().width(Length::Fill),
                pill_btn("あとで".into(), None, false, true, cs, Message::DismissUpdateDialog),
                pill_btn("更新する".into(), Some(icons::OPEN_IN_NEW), true, false, cs, Message::OpenExternalUrl(if upd.asset_url.is_empty() { upd.html_url.clone() } else { upd.asset_url.clone() })),
            ].spacing(8),
        ]
        .spacing(14),
    )
    .width(Length::Fixed(500.0))
    .padding(24)
    .style(move |_| container::Style {
        background: Some(Background::Color(cs.surface_high)),
        border: Border { radius: 28.0.into(), ..Border::default() },
        shadow: Shadow { color: Color::from_rgba(0.0, 0.0, 0.0, 0.44), offset: Vector::new(0.0, 12.0), blur_radius: 28.0 },
        ..container::Style::default()
    });

    Some(opaque(
        container(card)
            .width(Length::Fill)
            .height(Length::Fill)
            .align_x(Alignment::Center)
            .align_y(Alignment::Center)
            .style(|_| container::Style { background: Some(Background::Color(Color::from_rgba(0.0, 0.0, 0.0, 0.58))), ..container::Style::default() }),
    ))
}
