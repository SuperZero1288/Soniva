//! Pixel-exact Rust/iced port of `SonivaDesktopChrome.kt` & `SonivaSetupAndUpdate.kt`:
//! - Transparent 42px Titlebar (zero divider seam, YTM/SC/Discord sync chips, cross-tints into Full Now Playing)
//! - Always-visible 58px Floating Bottom Dock (Tabs | Collapsible PlayBar | Volume + Floating Odometer Chip | Settings)
//! - Pure vertical-slide 42px Notification Chip (`SonivaMobileNoticeChip`)
//! - 4-theme shared primitives (`filter_pill`, `pill_btn`, `icon_btn`, `m3_connected_group`)
//! - 5-step Setup Wizard, Update Complete hero, and Update Available modal dialog.

use crate::model::fmt_time_ms;
use crate::render_fx::{OdometerCanvas, odometer_widget};
use crate::theme::{
    AppThemeWeights, FONT_MONO, FONT_SANS, FONT_SANS_BOLD, NOTHING_RED, UiScheme,
    dock_surface_style, frosted_surface_bg, icons, lerp_color, with_alpha,
};
use crate::{App, DesktopTab, LaunchOverlay, Message};
use iced::widget::{
    Space, button, column, container, image, mouse_area, opaque, row, slider, stack, svg, text,
};
use iced::{Alignment, Background, Border, Color, Element, Length, Padding, Shadow, Vector, mouse};

/// Crisp tinted Material SVG icon (`Ic.kt` parity).
pub fn icon_svg<'a>(path: &str, sz: f32, color: Color) -> Element<'a, Message> {
    svg(icons::handle(path))
        .width(Length::Fixed(sz))
        .height(Length::Fixed(sz))
        .style(move |_t, _s| svg::Style { color: Some(color) })
        .into()
}

/// Zero-outline icon button matching `SonivaIconBtn` (transparent hover fill `onSurface @ 0.09`).
pub fn icon_btn<'a>(
    path: &str,
    size: f32,
    icon_sz: f32,
    bg: Color,
    fg: Color,
    radius: f32,
    border: Option<Color>,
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
        let r = if matches!(status, button::Status::Pressed) { radius * 0.78 } else { radius };
        button::Style {
            background: if fill.a > 0.004 { Some(Background::Color(fill)) } else { None },
            text_color: fg,
            border: Border {
                color: border.unwrap_or(Color::TRANSPARENT),
                width: if border.is_some() { 1.0 } else { 0.0 },
                radius: r.into(),
            },
            shadow: Shadow::default(),
            snap: true,
        }
    })
    .on_press(msg)
    .into()
}

/// Exact port of `FilterPill` (`pad h=14, v=7`, Graphite `11px` / others `99px`, frosted when blur ON, zero focus outline).
pub fn filter_pill<'a>(
    label: String,
    selected: bool,
    cs: UiScheme,
    tw: AppThemeWeights,
    blur: bool,
    msg: Message,
) -> Element<'a, Message> {
    let ev = tw.everything > 0.5;
    let rad = tw.chip_radius();
    let base_bg = if selected {
        if ev { cs.inverse_surface } else { cs.secondary_container }
    } else {
        cs.surface_high
    };
    let fg = if selected {
        if ev { cs.inverse_on_surface } else { cs.on_secondary_container }
    } else {
        cs.on_surface_variant
    };
    let font = if ev { FONT_MONO } else if selected { FONT_SANS_BOLD } else { FONT_SANS };
    let border_col = if ev { cs.outline } else { Color::TRANSPARENT };

    button(text(label).size(13.0).font(font).color(fg))
        .padding(Padding::from([7, 14]))
        .style(move |_t, status| {
            let fill = match status {
                button::Status::Hovered => {
                    if selected { lerp_color(base_bg, Color::WHITE, 0.07) } else { cs.surface_highest }
                }
                button::Status::Pressed => lerp_color(base_bg, Color::BLACK, 0.10),
                _ => base_bg,
            };
            button::Style {
                background: Some(if selected { Background::Color(fill) } else { frosted_surface_bg(fill, cs.dark, blur) }),
                text_color: fg,
                border: Border {
                    color: border_col,
                    width: if ev { 1.0 } else { 0.0 },
                    radius: rad.into(),
                },
                shadow: Shadow::default(),
                snap: true,
            }
        })
        .on_press(msg)
        .into()
}

/// Exact port of `SonivaPillButton` (`pad h=16, v=9`, icon `16`, gap `7`, Graphite `11px` / Solid `12px` / others `99px`).
pub fn pill_btn<'a>(
    label: String,
    icon: Option<&str>,
    primary: bool,
    tonal: bool,
    cs: UiScheme,
    tw: AppThemeWeights,
    msg: Message,
) -> Element<'a, Message> {
    let ev = tw.everything > 0.5;
    let rad = tw.pill_radius();
    let (bg, fg) = if primary {
        if ev { (cs.inverse_surface, cs.inverse_on_surface) } else { (cs.primary, cs.on_primary) }
    } else if tonal {
        (cs.secondary_container, cs.on_secondary_container)
    } else {
        (cs.surface_high, cs.on_surface)
    };
    let font = if ev { FONT_MONO } else { FONT_SANS_BOLD };

    let mut r = row![].spacing(7).align_y(Alignment::Center);
    if let Some(ic) = icon {
        r = r.push(icon_svg(ic, 16.0, fg));
    }
    if !label.is_empty() {
        r = r.push(text(label).size(13.5).font(font).color(fg));
    }

    button(r)
        .padding(Padding::from([9, 16]))
        .style(move |_t, status| {
            let fill = match status {
                button::Status::Hovered => lerp_color(bg, if primary { Color::WHITE } else { cs.on_surface }, 0.09),
                button::Status::Pressed => lerp_color(bg, Color::BLACK, 0.10),
                _ => bg,
            };
            button::Style {
                background: Some(Background::Color(fill)),
                text_color: fg,
                border: Border {
                    color: if ev && !primary { cs.outline } else { Color::TRANSPARENT },
                    width: if ev && !primary { 1.0 } else { 0.0 },
                    radius: rad.into(),
                },
                shadow: Shadow::default(),
                snap: true,
            }
        })
        .on_press(msg)
        .into()
}

/// Exact 4-theme port of `M3ConnectedGroup` (height `42px`):
/// - Material: 3px gaps, `21px` outer/selected corners, `8px` inner corners, `primary`/`onPrimary` + check icon
/// - Solid: `#1F1F24`/`#E5E5EB` borderless rail (`11px`), shadowed thumb (`8.5px`)
/// - Graphite: `#1A1A1D`/`#E8E8EC` strictly borderless rail (`11.5px`), tinted thumb (`9px`), primary text
/// - Everything: `21px` pill rail + `1px outline`, `inverseSurface` thumb (`18px`), `FONT_MONO`
pub fn m3_connected_group<'a>(
    options: &[&'a str],
    selected: usize,
    cs: UiScheme,
    tw: AppThemeWeights,
    make_msg: impl Fn(usize) -> Message,
) -> Element<'a, Message> {
    let ev = tw.everything > 0.5;
    let sol = tw.solid > 0.5;
    let gra = tw.graphite > 0.5;
    let mat = !ev && !sol && !gra;

    if mat {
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
                    .style(move |_t, status| {
                        let fill = if matches!(status, button::Status::Hovered) && !sel { cs.surface_highest } else { bg };
                        button::Style {
                            background: Some(Background::Color(fill)),
                            text_color: fg,
                            border: Border { radius: rad, ..Border::default() },
                            shadow: Shadow::default(),
                            snap: true,
                        }
                    })
                    .on_press(make_msg(i)),
            );
        }
        return r.into();
    }

    let (rail_bg, rail_rad, thumb_rad, rail_border) = if ev {
        (cs.surface_low, 21.0, 18.0, Some(cs.outline))
    } else if sol {
        (if cs.dark { Color::from_rgb8(0x1F, 0x1F, 0x24) } else { Color::from_rgb8(0xE5, 0xE5, 0xEB) }, 11.0, 8.5, None)
    } else {
        // Graphite: strictly borderless rail
        (if cs.dark { Color::from_rgb8(0x1A, 0x1A, 0x1D) } else { Color::from_rgb8(0xE8, 0xE8, 0xEC) }, 11.5, 9.0, None)
    };

    let mut r = row![].spacing(3).height(Length::Fill);
    for (i, &lbl) in options.iter().enumerate() {
        let sel = i == selected;
        let (bg, fg) = if !sel {
            (Color::TRANSPARENT, cs.on_surface_variant)
        } else if ev {
            (cs.inverse_surface, cs.inverse_on_surface)
        } else if sol {
            (if cs.dark { Color::from_rgb8(0x63, 0x63, 0x66) } else { Color::WHITE }, if cs.dark { Color::WHITE } else { Color::BLACK })
        } else {
            // Graphite
            (if cs.dark { lerp_color(Color::from_rgb8(0x2B, 0x2B, 0x30), cs.primary, 0.22) } else { Color::WHITE }, cs.primary)
        };
        let font = if ev { FONT_MONO } else if sel { FONT_SANS_BOLD } else { FONT_SANS };
        r = r.push(
            button(
                container(text(lbl).size(12.5).font(font).color(fg))
                    .width(Length::Fill)
                    .height(Length::Fill)
                    .align_x(Alignment::Center)
                    .align_y(Alignment::Center),
            )
            .width(Length::Fill)
            .height(Length::Fill)
            .padding(Padding::from([0, 6]))
            .style(move |_t, status| {
                let fill = if !sel && matches!(status, button::Status::Hovered) {
                    with_alpha(cs.on_surface, 0.06)
                } else {
                    bg
                };
                button::Style {
                    background: if fill.a > 0.005 { Some(Background::Color(fill)) } else { None },
                    text_color: fg,
                    border: Border { radius: thumb_rad.into(), ..Border::default() },
                    shadow: if sel && sol && !cs.dark {
                        Shadow { color: Color::from_rgba(0.0, 0.0, 0.0, 0.14), offset: Vector::new(0.0, 1.0), blur_radius: 4.0 }
                    } else {
                        Shadow::default()
                    },
                    snap: true,
                }
            })
            .on_press(make_msg(i)),
        );
    }

    container(r)
        .width(Length::Fill)
        .height(Length::Fixed(42.0))
        .padding(3)
        .style(move |_| container::Style {
            background: Some(Background::Color(rail_bg)),
            border: Border {
                color: rail_border.unwrap_or(Color::TRANSPARENT),
                width: if rail_border.is_some() { 1.0 } else { 0.0 },
                radius: rail_rad.into(),
            },
            ..container::Style::default()
        })
        .into()
}

/// Transparent 42px Titlebar (`SonivaTitleBar`) — zero bottom divider seam, merges continuously into Full Now Playing.
pub fn view_titlebar<'a>(app: &'a App) -> Element<'a, Message> {
    let p = app.expand_spring.value.clamp(0.0, 1.0);
    let cs = app.active_core_scheme();
    let ps = app.active_player_scheme();
    let tw = app.active_app_weights();
    let ev = tw.everything > 0.5;

    let fg_main = lerp_color(cs.on_surface, ps.on_surface, p);
    let fg_muted = lerp_color(cs.on_surface_variant, ps.on_surface_variant, p);
    let badge_a = (1.0 - 1.4 * p).clamp(0.0, 1.0);

    let brand_icon = svg(icons::brand_handle())
        .width(Length::Fixed(20.0))
        .height(Length::Fixed(20.0));

    let title_str = if ev { "SONIVA" } else { "Soniva" };
    let title_font = if ev { FONT_MONO } else { FONT_SANS_BOLD };

    let mut left_row = row![
        brand_icon,
        text(title_str).size(14.0).font(title_font).color(fg_main),
    ]
    .spacing(9)
    .align_y(Alignment::Center);

    if badge_a > 0.04 {
        left_row = left_row.push(Space::new().width(2));
        let auth = &app.engine_state.auth;
        let sync_chip = |lbl: &'static str, bg: Color, fg: Color| -> Element<'a, Message> {
            let dot_col = if ev { NOTHING_RED } else { fg };
            let b_col = if ev { with_alpha(cs.outline_variant, badge_a) } else { Color::TRANSPARENT };
            container(
                row![
                    container(Space::new().width(6).height(6)).style(move |_| container::Style {
                        background: Some(Background::Color(with_alpha(dot_col, badge_a))),
                        border: Border { radius: 3.0.into(), ..Border::default() },
                        ..container::Style::default()
                    }),
                    text(lbl).size(11.0).font(if ev { FONT_MONO } else { FONT_SANS_BOLD }).color(with_alpha(fg, badge_a)),
                ]
                .spacing(5)
                .align_y(Alignment::Center),
            )
            .padding(Padding::from([3, 9]))
            .style(move |_| container::Style {
                background: Some(Background::Color(with_alpha(bg, 0.82 * badge_a))),
                border: Border {
                    color: b_col,
                    width: if ev { 1.0 } else { 0.0 },
                    radius: 99.0.into(),
                },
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
            left_row = left_row.push(
                text(app.engine_status.as_str()).size(11.0).font(FONT_SANS).color(with_alpha(fg_muted, 0.8)),
            );
        }
    }

    let drag_region = mouse_area(
        container(left_row)
            .width(Length::Fill)
            .height(Length::Fill)
            .align_y(Alignment::Center),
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
                button::Status::Hovered => {
                    if is_close { (err_bg, err_fg) } else { (with_alpha(fg_main, 0.09), fg_main) }
                }
                button::Status::Pressed => {
                    if is_close { (lerp_color(err_bg, Color::BLACK, 0.14), err_fg) } else { (with_alpha(fg_main, 0.16), fg_main) }
                }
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

/// Exact port of `SonivaFloatingBottomDock` (`58px` height, always visible even on Full Player!).
/// Order left->right: `[FloatingTabBar] [Collapsible PlayBar] [FloatingVolumePill + Floating Odometer Chip] [FloatingSettingsButton]`
pub fn view_bottom_dock<'a>(app: &'a App) -> Element<'a, Message> {
    let p = app.expand_spring.value.clamp(0.0, 1.0);
    let cs_app = app.active_core_scheme();
    let cs_pl = app.active_player_scheme();
    let cs = UiScheme::lerp(&cs_app, &cs_pl, p);
    let tw = app.active_app_weights();
    let ev = tw.everything > 0.5;
    let blur = app.engine_state.prefs.blur;

    let win_w = app.win_size.width;
    let compact = win_w < 880.0;
    let ultra = win_w < 640.0;
    let show_labels = app.engine_state.prefs.desktop_show_tab_labels && !compact;
    let dock_gap = if ultra { 6.0 } else { 8.0 };

    let (dock_bg, dock_border, dock_rad) = dock_surface_style(cs, tw, false, blur);
    let (playbar_bg, playbar_border, _) = dock_surface_style(cs, tw, true, blur);
    let dock_shadow = Shadow {
        color: Color::from_rgba(0.0, 0.0, 0.0, 0.26),
        offset: Vector::new(0.0, 5.0),
        blur_radius: 12.0,
    };

    // (1) FloatingTabBar (`ホーム | 検索 | ライブラリ`) — 3 slots of 104px (labels) or 62px (compact)
    let tab_slot_w = if show_labels { 104.0 } else { 62.0 };
    let ind_rad = if tw.graphite > 0.5 { 14.0 } else { 21.0 };
    let (ind_bg, ind_fg) = if ev {
        (cs.inverse_surface, cs.inverse_on_surface)
    } else if tw.solid > 0.5 {
        let base = if cs.dark { Color::from_rgb8(0x34, 0x34, 0x3C) } else { Color::WHITE };
        (lerp_color(base, cs.primary, if cs.dark { 0.26 } else { 0.14 }), cs.primary)
    } else if tw.graphite > 0.5 {
        (lerp_color(cs.surface_highest, cs.primary, if cs.dark { 0.22 } else { 0.14 }), cs.primary)
    } else {
        (cs.secondary_container, cs.on_secondary_container)
    };

    let tabs = [
        (DesktopTab::Home, "ホーム", icons::HOME, icons::HOME_O),
        (DesktopTab::Search, "検索", icons::SEARCH, icons::SEARCH),
        (DesktopTab::Library, "ライブラリ", icons::LIBRARY, icons::LIBRARY_O),
    ];
    let mut tab_row = row![].spacing(0).align_y(Alignment::Center);
    for (tab, lbl, ic_on, ic_off) in tabs {
        let active = p <= 0.55 && app.active_tab == tab;
        let fg = if active { ind_fg } else { cs.on_surface_variant };
        let mut inner = row![icon_svg(if active { ic_on } else { ic_off }, 21.0, fg)]
            .spacing(6)
            .align_y(Alignment::Center);
        if show_labels {
            inner = inner.push(
                text(lbl)
                    .size(12.5)
                    .font(if ev { FONT_MONO } else if active { FONT_SANS_BOLD } else { FONT_SANS })
                    .color(fg),
            );
        }
        tab_row = tab_row.push(
            button(
                container(inner)
                    .width(Length::Fill)
                    .height(Length::Fill)
                    .align_x(Alignment::Center)
                    .align_y(Alignment::Center),
            )
            .width(Length::Fixed(tab_slot_w))
            .height(Length::Fixed(42.0))
            .padding(0)
            .style(move |_t, status| {
                let fill = if active {
                    ind_bg
                } else if matches!(status, button::Status::Hovered) {
                    with_alpha(cs.on_surface, 0.07)
                } else {
                    Color::TRANSPARENT
                };
                button::Style {
                    background: if fill.a > 0.005 { Some(Background::Color(fill)) } else { None },
                    text_color: fg,
                    border: Border { radius: ind_rad.into(), ..Border::default() },
                    shadow: if active && tw.solid > 0.5 && !cs.dark {
                        Shadow { color: Color::from_rgba(0.0, 0.0, 0.0, 0.14), offset: Vector::new(0.0, 1.5), blur_radius: 4.0 }
                    } else {
                        Shadow::default()
                    },
                    snap: true,
                }
            })
            .on_press(Message::SelectTab(tab)),
        );
    }

    let tab_pill = container(tab_row)
        .height(Length::Fixed(58.0))
        .padding(Padding::from([0, 8]))
        .align_y(Alignment::Center)
        .style(move |_| container::Style {
            background: Some(dock_bg),
            border: Border {
                color: dock_border,
                width: if dock_border.a > 0.01 { 1.0 } else { 0.0 },
                radius: dock_rad.into(),
            },
            shadow: dock_shadow,
            ..container::Style::default()
        });

    // (2) Collapsible FloatingPlayBar (`332 / 246 / 192px` -> collapses smoothly to 0 as Full Player opens!)
    let resting_bar_w: f32 = if ultra { 192.0 } else if compact { 246.0 } else { 332.0 };
    let bar_w = resting_bar_w * (1.0 - p);
    let playbar_el: Option<Element<'a, Message>> = if bar_w > 48.0 {
        let cur = app.engine_state.current.as_ref();
        let has_song = cur.is_some();
        let title_str = cur.map(|s| s.t.as_str()).unwrap_or("再生中の曲はありません");
        let sub_str = if app.engine_state.state == "ERROR" && !app.engine_state.error.is_empty() {
            app.engine_state.error.clone()
        } else if let Some(s) = cur {
            s.display_artist()
        } else {
            "ホームや検索から曲を選んで再生".to_string()
        };

        let art_r = if tw.material > 0.5 || ev { 20.0 } else { 10.0 };
        let art_el: Element<'a, Message> = if let Some(h) = app.current_art_handle.as_ref() {
            container(image(h.clone()).width(Length::Fixed(40.0)).height(Length::Fixed(40.0)).content_fit(iced::ContentFit::Cover))
                .width(Length::Fixed(40.0))
                .height(Length::Fixed(40.0))
                .clip(true)
                .style(move |_| container::Style {
                    border: Border { radius: art_r.into(), ..Border::default() },
                    ..container::Style::default()
                })
                .into()
        } else {
            container(icon_svg(icons::NOTE, 19.0, with_alpha(cs.on_surface_variant, 0.72)))
                .width(Length::Fixed(40.0))
                .height(Length::Fixed(40.0))
                .align_x(Alignment::Center)
                .align_y(Alignment::Center)
                .style(move |_| container::Style {
                    background: Some(Background::Color(cs.surface_highest)),
                    border: Border { radius: art_r.into(), ..Border::default() },
                    ..container::Style::default()
                })
                .into()
        };

        let play_bg = if !has_song {
            cs.surface_highest
        } else if ev {
            NOTHING_RED
        } else if tw.solid > 0.5 {
            Color::TRANSPARENT
        } else {
            cs.primary
        };
        let play_fg = if !has_song {
            with_alpha(cs.on_surface_variant, 0.55)
        } else if ev {
            Color::WHITE
        } else if tw.solid > 0.5 {
            cs.on_surface
        } else {
            cs.on_primary
        };
        let play_r = if tw.graphite > 0.5 { 11.0 } else { 18.0 };
        let play_ic_sz = if tw.solid > 0.5 { 21.0 } else { 18.0 };
        let ctrl_fg = if has_song { cs.on_surface } else { with_alpha(cs.on_surface_variant, 0.4) };

        let dur = app.engine_state.dur.max(1) as f32;
        let prog = if has_song { (app.live_pos_ms as f32 / dur).clamp(0.0, 1.0) } else { 0.0 };
        let buf = if has_song { app.live_buf_pct.clamp(0.0, 1.0) } else { 0.0 };
        let line_inset = if tw.graphite > 0.5 { 16.0 } else { 24.0 };
        let line_w = (bar_w - line_inset * 2.0).max(0.0);
        let prog_active = if ev { NOTHING_RED } else { cs.primary };
        let track_col = with_alpha(cs.on_surface, if cs.dark { 0.15 } else { 0.11 });

        let bar_inner = column![
            row![
                mouse_area(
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
                )
                .on_press(Message::ExpandPlayer),
                row![
                    icon_btn(icons::PREV, 30.0, 15.5, Color::TRANSPARENT, ctrl_fg, 15.0, None, Message::PrevTrack),
                    icon_btn(
                        if app.engine_state.playing { icons::PAUSE } else { icons::PLAY },
                        36.0,
                        play_ic_sz,
                        play_bg,
                        play_fg,
                        play_r,
                        None,
                        Message::TogglePlay,
                    ),
                    icon_btn(icons::NEXT, 30.0, 15.5, Color::TRANSPARENT, ctrl_fg, 15.0, None, Message::NextTrack),
                ]
                .spacing(2)
                .align_y(Alignment::Center),
            ]
            .spacing(8)
            .align_y(Alignment::Center)
            .padding(Padding::from([0, 9]))
            .height(Length::Fixed(53.0)),
            container(
                stack![
                    container(Space::new().width(Length::Fill).height(2.5)).style(move |_| container::Style {
                        background: Some(Background::Color(track_col)),
                        border: Border { radius: 2.0.into(), ..Border::default() },
                        ..container::Style::default()
                    }),
                    container(Space::new().width(Length::Fixed(line_w * buf)).height(2.5)).style(move |_| container::Style {
                        background: Some(Background::Color(with_alpha(prog_active, 0.32))),
                        border: Border { radius: 2.0.into(), ..Border::default() },
                        ..container::Style::default()
                    }),
                    container(Space::new().width(Length::Fixed(line_w * prog)).height(2.5)).style(move |_| container::Style {
                        background: Some(Background::Color(prog_active)),
                        border: Border { radius: 2.0.into(), ..Border::default() },
                        ..container::Style::default()
                    }),
                ]
            )
            .padding(Padding { top: 0.0, right: line_inset, bottom: 2.5, left: line_inset }),
        ];

        Some(
            container(bar_inner)
                .width(Length::Fixed(bar_w))
                .height(Length::Fixed(58.0))
                .clip(true)
                .style(move |_| container::Style {
                    background: Some(playbar_bg),
                    border: Border {
                        color: playbar_border,
                        width: if playbar_border.a > 0.01 { 1.0 } else { 0.0 },
                        radius: dock_rad.into(),
                    },
                    shadow: dock_shadow,
                    ..container::Style::default()
                })
                .into(),
        )
    } else {
        None
    };

    // (3) FloatingVolumePill (`146 / 118px × 58px`) + Floating Cylindrical Odometer Chip ABOVE (`-42px`)
    let eff_vol = if app.muted { 0.0 } else { app.engine_state.volume.clamp(0.0, 1.0) };
    let is_zero = app.muted || eff_vol < 0.005;
    let active_vol_col = if ev { NOTHING_RED } else { cs.primary };
    let vol_w = if ultra { 118.0 } else { 146.0 };

    let vol_slider = slider(0.0..=1.0, eff_vol, Message::SetVolume)
        .step(0.01_f32)
        .width(Length::Fill)
        .style(move |_t, _s| slider::Style {
            rail: slider::Rail {
                backgrounds: (
                    Background::Color(if ev { cs.on_surface } else { active_vol_col }),
                    Background::Color(with_alpha(cs.on_surface, 0.17)),
                ),
                width: if ev { 2.5 } else { 5.0 },
                border: Border { radius: 4.0.into(), ..Border::default() },
            },
            handle: slider::Handle {
                shape: slider::HandleShape::Circle { radius: if ev { 5.5 } else { 6.5 } },
                background: Background::Color(if ev { NOTHING_RED } else { active_vol_col }),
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
                    None,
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
            border: Border {
                color: dock_border,
                width: if dock_border.a > 0.01 { 1.0 } else { 0.0 },
                radius: dock_rad.into(),
            },
            shadow: Shadow {
                color: Color::from_rgba(0.0, 0.0, 0.0, 0.22),
                offset: Vector::new(0.0, 4.0),
                blur_radius: 10.0,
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

    let vol_with_chip: Element<'a, Message> = if app.vol_chip_alpha.value > 0.02 {
        let a = app.vol_chip_alpha.value.clamp(0.0, 1.0);
        let chip_col = if is_zero { cs.error } else { cs.on_surface };
        let chip_rad = if tw.graphite > 0.5 { 11.0 } else { 99.0 };
        let chip = container(
            row![
                icon_svg(if is_zero { icons::VOLUME_MUTE } else { icons::VOLUME_UP }, 13.5, if is_zero { cs.error } else { active_vol_col }),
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
            background: Some(frosted_surface_bg(with_alpha(cs.surface_highest, a), cs.dark, blur)),
            border: Border {
                color: if ev { with_alpha(cs.outline, a) } else { Color::TRANSPARENT },
                width: if ev { 1.0 } else { 0.0 },
                radius: chip_rad.into(),
            },
            shadow: Shadow {
                color: Color::from_rgba(0.0, 0.0, 0.0, 0.24 * a),
                offset: Vector::new(0.0, 3.0),
                blur_radius: 8.0,
            },
            ..container::Style::default()
        });

        column![chip, Space::new().height(8), vol_pill]
            .align_x(Alignment::Center)
            .into()
    } else {
        vol_pill.into()
    };

    // (4) FloatingSettingsButton (`58×58px`, inner `44×44px` active pill, rightmost!)
    let set_active = p <= 0.55 && app.active_tab == DesktopTab::Settings;
    let set_fg = if set_active { ind_fg } else { cs.on_surface_variant };
    let set_inner_r = if tw.graphite > 0.5 { 14.0 } else { 22.0 };
    let set_btn = button(
        container(
            container(icon_svg(icons::SETTINGS, 22.0, set_fg))
                .width(Length::Fixed(44.0))
                .height(Length::Fixed(44.0))
                .align_x(Alignment::Center)
                .align_y(Alignment::Center)
                .style(move |_| container::Style {
                    background: if set_active { Some(Background::Color(ind_bg)) } else { None },
                    border: Border { radius: set_inner_r.into(), ..Border::default() },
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
    .style(move |_t, status| {
        let bg = if matches!(status, button::Status::Hovered) && !set_active {
            Background::Color(lerp_color(cs.surface_high, cs.on_surface, 0.08))
        } else {
            dock_bg
        };
        button::Style {
            background: Some(bg),
            text_color: set_fg,
            border: Border {
                color: dock_border,
                width: if dock_border.a > 0.01 { 1.0 } else { 0.0 },
                radius: dock_rad.into(),
            },
            shadow: dock_shadow,
            snap: true,
        }
    })
    .on_press(Message::SelectTab(DesktopTab::Settings));

    let mut dock_row = row![tab_pill].spacing(dock_gap).align_y(Alignment::End);
    if let Some(pb) = playbar_el {
        dock_row = dock_row.push(pb);
    }
    dock_row = dock_row.push(vol_with_chip).push(set_btn);

    container(dock_row)
        .width(Length::Fill)
        .height(Length::Fill)
        .align_x(Alignment::Center)
        .align_y(Alignment::End)
        .padding(Padding { top: 0.0, right: if ultra { 10.0 } else { 18.0 }, bottom: 14.0, left: if ultra { 10.0 } else { 18.0 } })
        .into()
}

/// Exact port of `SonivaMobileNoticeChip`: 42px capsule, pure vertical slide from offscreen (`bottom = 88px`), ZERO fade/scale pop!
pub fn view_snack<'a>(app: &'a App) -> Option<Element<'a, Message>> {
    let slide = app.snack_spring.value.clamp(0.0, 1.0);
    if slide < 0.01 || app.snack_text.is_empty() {
        return None;
    }
    let cs = if app.expand_spring.value > 0.5 { app.active_player_scheme() } else { app.active_core_scheme() };
    let tw = app.active_app_weights();
    let ev = tw.everything > 0.5;
    let blur = app.engine_state.prefs.blur;

    let fill_col = if ev {
        cs.surface_high
    } else {
        lerp_color(cs.surface_highest, cs.primary_container, if cs.dark { 0.28 } else { 0.34 })
    };
    let icon_col = if ev { NOTHING_RED } else { cs.primary };
    let base_bottom = if app.launch_overlay.is_some() { 28.0 } else { 88.0 };
    // Pure vertical offscreen slide (`slide: 0 -> 1` slides from below window edge up to `base_bottom`)
    let cur_bottom = base_bottom * slide;

    let chip = container(
        row![
            icon_svg(icons::CHECK, 18.0, icon_col),
            text(app.snack_text.as_str()).size(14.0).font(FONT_SANS_BOLD).color(cs.on_surface),
        ]
        .spacing(9)
        .align_y(Alignment::Center),
    )
    .height(Length::Fixed(42.0))
    .padding(Padding { top: 0.0, right: 16.0, bottom: 0.0, left: 14.0 })
    .align_y(Alignment::Center)
    .style(move |_| container::Style {
        background: Some(if ev { Background::Color(fill_col) } else { frosted_surface_bg(fill_col, cs.dark, blur) }),
        border: Border {
            color: if ev { cs.outline_variant } else { Color::TRANSPARENT },
            width: if ev { 1.0 } else { 0.0 },
            radius: 99.0.into(),
        },
        shadow: Shadow {
            color: Color::from_rgba(0.0, 0.0, 0.0, 0.28),
            offset: Vector::new(0.0, 4.0),
            blur_radius: 12.0,
        },
        ..container::Style::default()
    });

    Some(
        container(chip)
            .width(Length::Fill)
            .height(Length::Fill)
            .align_x(Alignment::Center)
            .align_y(Alignment::End)
            .padding(Padding { top: 0.0, right: 16.0, bottom: cur_bottom, left: 16.0 })
            .into(),
    )
}

/// Exact port of `SonivaDesktopSetupOverlay` (5-step Initial Setup & Update Complete 46%|54% hero split).
pub fn view_setup_overlay<'a>(app: &'a App, kind: LaunchOverlay) -> Element<'a, Message> {
    let cs = app.active_core_scheme();
    let tw = app.active_app_weights();
    let ev = tw.everything > 0.5;
    let ver = &app.engine_state.version;
    let p = &app.engine_state.prefs;

    let hero_blob = container(
        container(svg(icons::brand_handle()).width(Length::Fixed(118.0)).height(Length::Fixed(118.0)))
            .width(Length::Fixed(240.0))
            .height(Length::Fixed(240.0))
            .align_x(Alignment::Center)
            .align_y(Alignment::Center)
            .style(move |_| container::Style {
                background: Some(Background::Gradient(iced::Gradient::Linear(
                    iced::gradient::Linear::new(std::f32::consts::FRAC_PI_4)
                        .add_stop(0.0, Color::from_rgb8(0x34, 0x34, 0x3E))
                        .add_stop(0.55, Color::from_rgb8(0x22, 0x22, 0x28))
                        .add_stop(1.0, Color::from_rgb8(0x15, 0x15, 0x19)),
                ))),
                border: Border { color: with_alpha(Color::from_rgb8(0x56, 0x56, 0x64), 0.58), width: 1.4, radius: 74.0.into() },
                shadow: Shadow { color: Color::from_rgba(0.0, 0.0, 0.0, 0.38), offset: Vector::new(0.0, 12.0), blur_radius: 28.0 },
                ..container::Style::default()
            }),
    )
    .width(Length::FillPortion(46))
    .align_x(Alignment::Center);

    let hero_cta = |label: &'static str, msg: Message| -> Element<'a, Message> {
        let bg = if ev { NOTHING_RED } else { cs.primary };
        let fg = if ev { Color::WHITE } else { cs.on_primary };
        let r = if tw.graphite > 0.5 { 20.0 } else { 34.0 };
        button(
            container(
                row![icon_svg(icons::PLAY, 20.0, fg), text(label).size(17.0).font(FONT_SANS_BOLD).color(fg)]
                    .spacing(10)
                    .align_y(Alignment::Center),
            )
            .width(Length::Fixed(256.0))
            .height(Length::Fixed(62.0))
            .align_x(Alignment::Center)
            .align_y(Alignment::Center),
        )
        .padding(0)
        .style(move |_t, status| {
            let rad = if matches!(status, button::Status::Pressed) { 14.0 } else { r };
            button::Style {
                background: Some(Background::Color(if matches!(status, button::Status::Hovered) { lerp_color(bg, Color::WHITE, 0.08) } else { bg })),
                text_color: fg,
                border: Border { radius: rad.into(), ..Border::default() },
                shadow: Shadow { color: with_alpha(bg, 0.35), offset: Vector::new(0.0, 8.0), blur_radius: 18.0 },
                snap: true,
            }
        })
        .on_press(msg)
        .into()
    };

    let body: Element<'a, Message> = match kind {
        LaunchOverlay::UpdateComplete => {
            let prev = if p.last_app_version.is_empty() { "旧バージョン" } else { p.last_app_version.as_str() };
            let ver_pill = container(
                text(format!("FORM {prev}  →  FORM {ver}")).size(12.5).font(FONT_MONO).color(cs.on_surface),
            )
            .padding(Padding::from([6, 14]))
            .style(move |_| container::Style {
                background: Some(Background::Color(cs.surface_high)),
                border: Border { radius: (if tw.graphite > 0.5 { 12.0 } else { 99.0 }).into(), ..Border::default() },
                ..container::Style::default()
            });

            let right = column![
                ver_pill,
                text("更新完了").size(34).font(FONT_SANS_BOLD).color(cs.on_surface),
                text("さあ、音楽を楽しみましょう").size(16).font(FONT_SANS).color(cs.on_surface_variant),
                Space::new().height(10),
                hero_cta("音楽を聴く", Message::FinishSetup),
            ]
            .spacing(12)
            .width(Length::FillPortion(54));

            row![hero_blob, right].spacing(24).align_y(Alignment::Center).into()
        }
        LaunchOverlay::InitialSetup => {
            let step = app.setup_step;
            let mut dots = row![].spacing(7).align_y(Alignment::Center);
            for i in 0..5 {
                let w_dot = if i == step { 28.0 } else { 8.0 };
                let col = if i == step { cs.primary } else if i < step { with_alpha(cs.primary, 0.48) } else { with_alpha(cs.on_surface_variant, 0.25) };
                dots = dots.push(
                    container(Space::new().width(Length::Fixed(w_dot)).height(8)).style(move |_| container::Style {
                        background: Some(Background::Color(col)),
                        border: Border { radius: 4.0.into(), ..Border::default() },
                        ..container::Style::default()
                    }),
                );
            }
            let top_nav = row![
                if step > 0 {
                    pill_btn("戻る".into(), Some(icons::BACK), false, true, cs, tw, Message::SetupStep(step - 1))
                } else {
                    Space::new().width(84).into()
                },
                container(dots).width(Length::Fill).align_x(Alignment::Center),
                if step < 4 {
                    pill_btn("スキップして開始".into(), None, false, false, cs, tw, Message::FinishSetup)
                } else {
                    Space::new().width(120).into()
                },
            ]
            .height(Length::Fixed(42.0))
            .align_y(Alignment::Center);

            let stage: Element<'a, Message> = match step {
                0 => {
                    let right = column![
                        container(text(format!("FORM {ver}")).size(12).font(FONT_MONO).color(cs.on_surface_variant))
                            .padding(Padding::from([5, 12]))
                            .style(move |_| container::Style {
                                background: Some(Background::Color(cs.surface_high)),
                                border: Border { radius: 99.0.into(), ..Border::default() },
                                ..container::Style::default()
                            }),
                        text("Soniva へようこそ").size(34).font(FONT_SANS_BOLD).color(cs.on_surface),
                        text("YouTube Music・SoundCloud・ローカル音源を最高音質 DSEE / 10バンド EQ とネイティブ GPU アニメーションで。").size(14.5).font(FONT_SANS).color(cs.on_surface_variant),
                        Space::new().height(10),
                        hero_cta("開始", Message::SetupStep(1)),
                    ]
                    .spacing(12)
                    .width(Length::FillPortion(54));
                    row![hero_blob, right].spacing(24).align_y(Alignment::Center).into()
                }
                1 => {
                    let card_r = tw.card_radius();
                    let themes = ["Material", "Solid", "Graphite", "Everything"];
                    let cur_t = match p.app_theme { 1 => 1, 3 => 2, 2 => 3, _ => 0 };
                    let modes = ["ライト", "ダーク", "自動"];
                    let cur_m = match p.theme_mode { 1 => 0, 2 => 1, _ => 2 };
                    let box_c = container(
                        column![
                            text("外観とテーマ").size(24).font(FONT_SANS_BOLD).color(cs.on_surface),
                            text("デザインスタイル").size(13).font(FONT_SANS_BOLD).color(cs.on_surface_variant),
                            m3_connected_group(&themes, cur_t, cs, tw, |i| {
                                let v = match i { 1 => 1, 2 => 3, 3 => 2, _ => 0 };
                                Message::SetPrefInt("app_theme", v)
                            }),
                            text("カラーモード").size(13).font(FONT_SANS_BOLD).color(cs.on_surface_variant),
                            m3_connected_group(&modes, cur_m, cs, tw, |i| {
                                let v = match i { 0 => 1, 1 => 2, _ => 0 };
                                Message::SetPrefInt("theme_mode", v)
                            }),
                            row![
                                Space::new().width(Length::Fill),
                                pill_btn("次へ".into(), None, true, false, cs, tw, Message::SetupStep(2)),
                            ],
                        ]
                        .spacing(14),
                    )
                    .width(Length::Fixed(640.0))
                    .padding(24)
                    .style(move |_| container::Style {
                        background: Some(Background::Color(cs.surface_container)),
                        border: Border { color: if ev { cs.outline_variant } else { Color::TRANSPARENT }, width: if ev { 1.0 } else { 0.0 }, radius: card_r.into() },
                        ..container::Style::default()
                    });
                    container(box_c).width(Length::Fill).align_x(Alignment::Center).into()
                }
                2 => {
                    let card_r = tw.card_radius();
                    let box_c = container(
                        column![
                            text("オーディオとサービス").size(24).font(FONT_SANS_BOLD).color(cs.on_surface),
                            text("DSEE 高域補完やローカル音楽メディアを後からいつでも切り替えられます。").size(14).font(FONT_SANS).color(cs.on_surface_variant),
                            row![
                                pill_btn(if p.dsee_enabled { "DSEE 高域補完: ON".into() } else { "DSEE 高域補完: OFF".into() }, Some(icons::SPARKLE), p.dsee_enabled, !p.dsee_enabled, cs, tw, Message::SetPrefBool("dsee_enabled", !p.dsee_enabled)),
                                pill_btn(if p.local_media_enabled { "ローカル音楽: ON".into() } else { "ローカル音楽: OFF".into() }, Some(icons::FOLDER), p.local_media_enabled, !p.local_media_enabled, cs, tw, Message::SetPrefBool("local_media_enabled", !p.local_media_enabled)),
                            ].spacing(10),
                            row![
                                Space::new().width(Length::Fill),
                                pill_btn("次へ".into(), None, true, false, cs, tw, Message::SetupStep(3)),
                            ],
                        ]
                        .spacing(16),
                    )
                    .width(Length::Fixed(640.0))
                    .padding(24)
                    .style(move |_| container::Style {
                        background: Some(Background::Color(cs.surface_container)),
                        border: Border { color: if ev { cs.outline_variant } else { Color::TRANSPARENT }, width: if ev { 1.0 } else { 0.0 }, radius: card_r.into() },
                        ..container::Style::default()
                    });
                    container(box_c).width(Length::Fill).align_x(Alignment::Center).into()
                }
                3 => {
                    let card_r = tw.card_radius();
                    let box_c = container(
                        column![
                            text("アカウントと Discord 連携").size(24).font(FONT_SANS_BOLD).color(cs.on_surface),
                            text("YouTube Music / SoundCloud ログインや Discord Rich Presence は設定からいつでも追加できます。").size(14).font(FONT_SANS).color(cs.on_surface_variant),
                            row![
                                pill_btn(if p.dc_rpc { "Discord RPC: ON".into() } else { "Discord RPC: OFF".into() }, Some(icons::DISCORD), p.dc_rpc, !p.dc_rpc, cs, tw, Message::SetPrefBool("dc_rpc", !p.dc_rpc)),
                                pill_btn("Google でログイン開始".into(), Some(icons::ACCOUNT), false, true, cs, tw, Message::StartGoogleDeviceLogin),
                            ].spacing(10),
                            row![
                                Space::new().width(Length::Fill),
                                pill_btn("次へ".into(), None, true, false, cs, tw, Message::SetupStep(4)),
                            ],
                        ]
                        .spacing(16),
                    )
                    .width(Length::Fixed(640.0))
                    .padding(24)
                    .style(move |_| container::Style {
                        background: Some(Background::Color(cs.surface_container)),
                        border: Border { color: if ev { cs.outline_variant } else { Color::TRANSPARENT }, width: if ev { 1.0 } else { 0.0 }, radius: card_r.into() },
                        ..container::Style::default()
                    });
                    container(box_c).width(Length::Fill).align_x(Alignment::Center).into()
                }
                _ => {
                    let right = column![
                        text("準備完了").size(34).font(FONT_SANS_BOLD).color(cs.on_surface),
                        text("さあ、音楽を楽しみましょう").size(16).font(FONT_SANS).color(cs.on_surface_variant),
                        Space::new().height(10),
                        hero_cta("音楽を聴く", Message::FinishSetup),
                    ]
                    .spacing(12)
                    .width(Length::FillPortion(54));
                    row![hero_blob, right].spacing(24).align_y(Alignment::Center).into()
                }
            };

            column![
                top_nav,
                container(stage).width(Length::Fill).height(Length::Fill).align_y(Alignment::Center),
            ]
            .spacing(14)
            .into()
        }
    };

    opaque(
        container(body)
            .width(Length::Fill)
            .height(Length::Fill)
            .padding(Padding { top: 48.0, right: 36.0, bottom: 24.0, left: 36.0 })
            .align_y(Alignment::Center)
            .style(move |_| container::Style {
                background: Some(Background::Color(cs.surface)),
                ..container::Style::default()
            }),
    )
}

/// Update available modal dialog (`SonivaUpdateDialogOverlay`).
pub fn view_update_dialog<'a>(app: &'a App) -> Option<Element<'a, Message>> {
    let upd = app.engine_state.update.as_ref()?;
    if !app.show_update_dialog || upd.status != "available" {
        return None;
    }
    let next_ver = if !upd.tag.is_empty() { upd.tag.as_str() } else { upd.latest.as_str() };
    let cs = app.active_core_scheme();
    let tw = app.active_app_weights();
    let ev = tw.everything > 0.5;
    let r = tw.card_radius().max(18.0);
    let card = container(
        column![
            row![
                container(icon_svg(icons::SPARKLE, 20.0, cs.on_primary_container))
                    .width(Length::Fixed(38.0))
                    .height(Length::Fixed(38.0))
                    .align_x(Alignment::Center)
                    .align_y(Alignment::Center)
                    .style(move |_| container::Style {
                        background: Some(Background::Color(cs.primary_container)),
                        border: Border { radius: 19.0.into(), ..Border::default() },
                        ..container::Style::default()
                    }),
                column![
                    text("新しいアップデートが利用可能です").size(17).font(FONT_SANS_BOLD).color(cs.on_surface),
                    text(format!("FORM {} → {}", app.engine_state.version, next_ver)).size(12).font(FONT_MONO).color(cs.primary),
                ].spacing(2),
            ].spacing(12).align_y(Alignment::Center),
            container(
                text(if upd.notes.is_empty() { "最新の改善と不具合修正が含まれます。" } else { upd.notes.as_str() })
                    .size(13)
                    .font(FONT_SANS)
                    .color(cs.on_surface_variant)
            )
            .width(Length::Fill)
            .padding(14)
            .style(move |_| container::Style {
                background: Some(Background::Color(cs.surface_container)),
                border: Border { radius: 14.0.into(), ..Border::default() },
                ..container::Style::default()
            }),
            row![
                pill_btn("GitHub を開く".into(), Some(icons::OPEN_IN_NEW), false, false, cs, tw, Message::OpenExternalUrl(upd.html_url.clone())),
                Space::new().width(Length::Fill),
                pill_btn("あとで".into(), None, false, true, cs, tw, Message::DismissUpdateDialog),
                pill_btn("更新する".into(), Some(icons::OPEN_IN_NEW), true, false, cs, tw, Message::OpenExternalUrl(if upd.asset_url.is_empty() { upd.html_url.clone() } else { upd.asset_url.clone() })),
            ].spacing(8),
        ]
        .spacing(14),
    )
    .width(Length::Fixed(500.0))
    .padding(24)
    .style(move |_| container::Style {
        background: Some(Background::Color(cs.surface_high)),
        border: Border { color: if ev { with_alpha(cs.outline_variant, 0.65) } else { Color::TRANSPARENT }, width: if ev { 1.0 } else { 0.0 }, radius: r.into() },
        shadow: Shadow { color: Color::from_rgba(0.0, 0.0, 0.0, 0.45), offset: Vector::new(0.0, 12.0), blur_radius: 26.0 },
        ..container::Style::default()
    });

    Some(
        opaque(
            container(card)
                .width(Length::Fill)
                .height(Length::Fill)
                .align_x(Alignment::Center)
                .align_y(Alignment::Center)
                .style(|_| container::Style {
                    background: Some(Background::Color(Color::from_rgba(0.0, 0.0, 0.0, 0.58))),
                    ..container::Style::default()
                }),
        ),
    )
}

#[allow(dead_code)]
pub fn _keep_fmt_time() -> String { fmt_time_ms(0) }
