//! Pixel-exact Rust/iced port of `SonivaDesktopScreens.kt`:
//! - Home (Greeting + Refresh, Mood chips, 1–4 row dynamic Speed Dial with overlaid scrim titles + 5-pip Dice,
//!   Responsive 1–3 col paginated Song Mixes + ShelfPageDots, Category BG & Seasonal gradient shelves)
//! - Browse drill-down (290px blurred backdrop scrim, 168px hero cover, Play/Shuffle pills, 64px TrackRows)
//! - Search (52px zero-outline IME search bar, live 7-item autocomplete, conditional source filters,
//!   Recent searches, 3-col 58px accent-stripe Mood cards, grouped results)
//! - Library (42px frosted pill sub-tab rail, strict Local hiding when disabled, responsive MediaCard grid,
//!   History & Setlists).

use crate::model::{MediaItem, Song, fmt_time_ms};
use crate::render_fx::speed_dial_dice_widget;
use crate::theme::{
    AppThemeWeights, FONT_MONO, FONT_SANS, FONT_SANS_BOLD, UiScheme, detect_season_visual,
    frosted_surface_bg, icons, lerp_color, with_alpha,
};
use crate::view_chrome::{filter_pill, icon_btn, icon_svg, pill_btn};
use crate::{App, DesktopTab, LibraryTab, Message};
use iced::widget::{
    Space, button, column, container, image, row, scrollable, stack, text, text_input,
};
use iced::{Alignment, Background, Border, Color, ContentFit, Element, Length, Padding, Shadow};

/// Clean artwork thumbnail helper with rounded corners & tonal fallback.
fn art_box<'a>(
    app: &'a App,
    url: &str,
    w: f32,
    h: f32,
    radius: f32,
    cs: UiScheme,
) -> Element<'a, Message> {
    if !url.is_empty() {
        if let Some(handle) = app.art_cache.get(url) {
            return container(
                image(handle.clone())
                    .width(Length::Fixed(w))
                    .height(Length::Fixed(h))
                    .content_fit(ContentFit::Cover),
            )
            .width(Length::Fixed(w))
            .height(Length::Fixed(h))
            .clip(true)
            .style(move |_| container::Style {
                border: Border { radius: radius.into(), ..Border::default() },
                ..container::Style::default()
            })
            .into();
        }
    }
    container(icon_svg(icons::NOTE, (w.min(h) * 0.36).clamp(16.0, 40.0), with_alpha(cs.on_surface_variant, 0.55)))
        .width(Length::Fixed(w))
        .height(Length::Fixed(h))
        .align_x(Alignment::Center)
        .align_y(Alignment::Center)
        .style(move |_| container::Style {
            background: Some(Background::Color(cs.surface_highest)),
            border: Border { radius: radius.into(), ..Border::default() },
            ..container::Style::default()
        })
        .into()
}

/// Exact port of `DesktopMediaCard` (`174px` wide, `10px` pad, `20px` outer radius, `154×154px` 1:1 artwork).
pub fn desktop_media_card<'a>(
    app: &'a App,
    item: &MediaItem,
    cs: UiScheme,
    tw: AppThemeWeights,
    on_press: Message,
) -> Element<'a, Message> {
    let ev = tw.everything > 0.5;
    let is_artist = item.kind == "artist";
    let art_r = if is_artist { 77.0 } else { 16.0 };
    let art = art_box(app, item.display_thumb(), 154.0, 154.0, art_r, cs);

    let sub_str = if item.kind == "song" && app.engine_state.prefs.show_source_chip && !item.source_chip.is_empty() {
        format!("[{}] {}", item.source_chip, item.display_subtitle())
    } else {
        item.display_subtitle().to_string()
    };

    let card_body = column![
        art,
        Space::new().height(10),
        text(item.display_title().to_string())
            .size(14.0)
            .font(FONT_SANS_BOLD)
            .color(cs.on_surface)
            .wrapping(text::Wrapping::None),
        Space::new().height(2),
        text(sub_str)
            .size(12.2)
            .font(FONT_SANS)
            .color(cs.on_surface_variant)
            .wrapping(text::Wrapping::None),
    ]
    .width(Length::Fixed(154.0))
    .clip(true);

    button(card_body)
        .width(Length::Fixed(174.0))
        .padding(10)
        .style(move |_t, status| {
            let bg = match status {
                button::Status::Hovered => cs.surface_high,
                button::Status::Pressed => cs.surface_highest,
                _ => cs.surface_low,
            };
            button::Style {
                background: Some(Background::Color(bg)),
                text_color: cs.on_surface,
                border: Border {
                    color: if ev { cs.outline_variant } else { Color::TRANSPARENT },
                    width: if ev { 1.0 } else { 0.0 },
                    radius: 20.0.into(),
                },
                shadow: Shadow::default(),
                snap: true,
            }
        })
        .on_press(on_press)
        .into()
}

/// Exact port of `DesktopTrackRow` (`64px` height, `16px` radius, `24px` idx, `48×48px` art, source chip, +Next, duration).
pub fn desktop_track_row<'a>(
    app: &'a App,
    song: &Song,
    idx: usize,
    cs: UiScheme,
    tw: AppThemeWeights,
    on_press: Message,
) -> Element<'a, Message> {
    let ev = tw.everything > 0.5;
    let is_cur = app.engine_state.current.as_ref().map(|c| c.v == song.v).unwrap_or(false);
    let art = art_box(app, &song.th, 48.0, 48.0, 10.0, cs);

    let mut line = row![
        container(
            text(format!("{}", idx + 1))
                .size(11.0)
                .font(FONT_MONO)
                .color(if is_cur { cs.primary } else { cs.on_surface_variant }),
        )
        .width(Length::Fixed(24.0))
        .align_x(Alignment::Center),
        art,
        column![
            text(song.t.clone())
                .size(14.0)
                .font(if is_cur { FONT_SANS_BOLD } else { FONT_SANS })
                .color(if is_cur { cs.primary } else { cs.on_surface })
                .wrapping(text::Wrapping::None),
            text(song.display_artist())
                .size(12.2)
                .font(FONT_SANS)
                .color(cs.on_surface_variant)
                .wrapping(text::Wrapping::None),
        ]
        .spacing(2)
        .width(Length::Fill)
        .clip(true),
    ]
    .spacing(12)
    .align_y(Alignment::Center);

    if app.engine_state.prefs.show_source_chip && !song.source_chip.is_empty() {
        let chip_txt = song.source_chip.clone();
        line = line.push(
            container(text(chip_txt).size(10.5).font(FONT_MONO).color(cs.on_surface_variant))
                .padding(Padding::from([3, 8]))
                .style(move |_| container::Style {
                    background: Some(Background::Color(with_alpha(cs.surface_highest, 0.78))),
                    border: Border { radius: 8.0.into(), ..Border::default() },
                    ..container::Style::default()
                }),
        );
    }

    line = line.push(icon_btn(
        icons::PLAY_NEXT,
        30.0,
        16.0,
        Color::TRANSPARENT,
        cs.on_surface_variant,
        15.0,
        None,
        Message::PlayNext(song.clone()),
    ));

    if song.d > 0 {
        line = line.push(
            container(
                text(fmt_time_ms(song.d as i64 * 1000))
                    .size(11.0)
                    .font(FONT_MONO)
                    .color(cs.on_surface_variant),
            )
            .width(Length::Fixed(42.0))
            .align_x(Alignment::End),
        );
    }

    let idle_bg = if is_cur { with_alpha(cs.primary_container, 0.40) } else { Color::TRANSPARENT };
    let hov_bg = if is_cur { with_alpha(cs.primary_container, 0.58) } else { cs.surface_high };

    button(line)
        .width(Length::Fill)
        .height(Length::Fixed(64.0))
        .padding(Padding::from([8, 12]))
        .style(move |_t, status| {
            let bg = match status {
                button::Status::Hovered => hov_bg,
                button::Status::Pressed => cs.surface_highest,
                _ => idle_bg,
            };
            button::Style {
                background: if bg.a > 0.005 { Some(Background::Color(bg)) } else { None },
                text_color: cs.on_surface,
                border: Border {
                    color: if ev && is_cur { cs.outline } else { Color::TRANSPARENT },
                    width: if ev && is_cur { 1.0 } else { 0.0 },
                    radius: 16.0.into(),
                },
                shadow: Shadow::default(),
                snap: true,
            }
        })
        .on_press(on_press)
        .into()
}

/// Wraps a Home section in `HomeCategoryBg` (NONE / ACCENT / GRAY) or Seasonal gradient card (`SeasonStyle`).
fn wrap_home_section<'a>(
    title: &str,
    content: Element<'a, Message>,
    cs: UiScheme,
    tw: AppThemeWeights,
    cat_bg_mode: i32,
) -> Element<'a, Message> {
    let ev = tw.everything > 0.5;
    if let Some(sv) = detect_season_visual(title, cs.dark) {
        let bg = Background::Gradient(iced::Gradient::Linear(
            iced::gradient::Linear::new(std::f32::consts::FRAC_PI_4)
                .add_stop(0.0, sv.bg_start)
                .add_stop(1.0, sv.bg_end),
        ));
        return container(content)
            .width(Length::Fill)
            .padding(20)
            .style(move |_| container::Style {
                background: Some(bg),
                border: Border {
                    color: if ev { cs.outline_variant } else { Color::TRANSPARENT },
                    width: if ev { 1.0 } else { 0.0 },
                    radius: 28.0.into(),
                },
                ..container::Style::default()
            })
            .into();
    }

    match cat_bg_mode {
        1 => {
            let fill = if ev {
                if cs.dark { Color::from_rgb8(0x1A, 0x1A, 0x1E) } else { Color::from_rgb8(0xEF, 0xEF, 0xF2) }
            } else if tw.graphite > 0.5 {
                lerp_color(cs.surface_container, cs.primary, if cs.dark { 0.14 } else { 0.09 })
            } else {
                lerp_color(cs.surface_container, cs.primary_container, if cs.dark { 0.38 } else { 0.42 })
            };
            container(content)
                .width(Length::Fill)
                .padding(20)
                .style(move |_| container::Style {
                    background: Some(Background::Color(fill)),
                    border: Border {
                        color: if ev { cs.outline_variant } else { Color::TRANSPARENT },
                        width: if ev { 1.0 } else { 0.0 },
                        radius: 28.0.into(),
                    },
                    ..container::Style::default()
                })
                .into()
        }
        2 => {
            let fill = if cs.dark { Color::from_rgb8(0x1A, 0x1B, 0x1F) } else { Color::from_rgb8(0xED, 0xEE, 0xF2) };
            container(content)
                .width(Length::Fill)
                .padding(20)
                .style(move |_| container::Style {
                    background: Some(Background::Color(fill)),
                    border: Border {
                        color: if ev { cs.outline_variant } else { Color::TRANSPARENT },
                        width: if ev { 1.0 } else { 0.0 },
                        radius: 28.0.into(),
                    },
                    ..container::Style::default()
                })
                .into()
        }
        _ => content,
    }
}

/// Exact port of `DesktopHomeScreen` (`32px` margins, `54px` top / `104px` bottom, `22px` spacing).
pub fn view_home<'a>(app: &'a App) -> Element<'a, Message> {
    let cs = app.active_core_scheme();
    let tw = app.active_app_weights();
    let ev = tw.everything > 0.5;
    let prefs = &app.engine_state.prefs;
    let blur = prefs.blur;

    let display_name = if !app.engine_state.auth.ytm_name.is_empty() {
        app.engine_state.auth.ytm_name.as_str()
    } else if !app.engine_state.auth.sc_name.is_empty() {
        app.engine_state.auth.sc_name.as_str()
    } else {
        "Soniva"
    };

    let mut header_right = row![].spacing(8).align_y(Alignment::Center);
    if prefs.service_mode == 0 {
        header_right = header_right.push(filter_pill("YouTube Music".into(), prefs.single_service == 0, cs, tw, blur, Message::SetPrefInt("single_service", 0)));
        header_right = header_right.push(filter_pill("SoundCloud".into(), prefs.single_service == 1, cs, tw, blur, Message::SetPrefInt("single_service", 1)));
        if prefs.local_media_enabled {
            header_right = header_right.push(filter_pill("ローカル".into(), prefs.single_service == 2, cs, tw, blur, Message::SetPrefInt("single_service", 2)));
        }
    }
    header_right = header_right.push(icon_btn(icons::REFRESH, 38.0, 19.0, Color::TRANSPARENT, cs.on_surface_variant, 19.0, None, Message::RefreshHome));

    let header = row![
        column![
            text("こんにちは").size(13.5).font(FONT_SANS).color(cs.on_surface_variant),
            Space::new().height(2),
            text(display_name).size(31.0).font(FONT_SANS_BOLD).color(cs.on_surface),
        ]
        .width(Length::Fill),
        header_right,
    ]
    .align_y(Alignment::End);

    let mut page = column![header].spacing(22).padding(Padding { top: 54.0, right: 32.0, bottom: 104.0, left: 32.0 });

    // Mood Filter Chips row
    if let Some(home) = &app.home {
        if !home.chips.is_empty() {
            let mut chips_row = row![].spacing(8);
            for ch in &home.chips {
                let active = app.active_mood.as_deref() == Some(ch.params.as_str()) && !ch.params.is_empty();
                let next_mood = if active { None } else { Some(ch.params.clone()) };
                chips_row = chips_row.push(filter_pill(ch.title.clone(), active, cs, tw, blur, Message::SelectMood(next_mood)));
            }
            page = page.push(
                scrollable(chips_row)
                    .direction(scrollable::Direction::Horizontal(scrollable::Scrollbar::hidden()))
                    .width(Length::Fill),
            );
        }

        // Speed Dial Section (`MobileSpeedDialSection`: dynamic 1..4 rows, overlaid scrim text, 5-pip Canvas Dice!)
        if !home.speed_dial.is_empty() {
            let mask = prefs.speed_dial_mask;
            let local_on = prefs.local_media_enabled;
            let filtered: Vec<Song> = home
                .speed_dial
                .iter()
                .filter(|s| {
                    if s.is_local() { local_on && (mask & 4) != 0 }
                    else if s.is_soundcloud() { (mask & 2) != 0 }
                    else { (mask & 1) != 0 }
                })
                .take(63)
                .cloned()
                .collect();

            let rows = prefs.speed_dial_rows.clamp(1, 4) as usize;
            let tile_side: f32 = match rows {
                1 => 152.0,
                2 => 124.0,
                3 => 108.0,
                _ => 96.0,
            };
            let total_cells = filtered.len() + 1; // +1 trailing Dice tile
            let col_count = total_cells.div_ceil(rows);
            let mut grid_cols = row![].spacing(10);

            for c in 0..col_count {
                let mut col_stack = column![].spacing(10);
                for r in 0..rows {
                    let idx = c * rows + r;
                    if let Some(song) = filtered.get(idx) {
                        let is_cur = app.engine_state.current.as_ref().map(|x| x.v == song.v).unwrap_or(false);
                        let art = art_box(app, &song.th, tile_side, tile_side, 12.0, cs);
                        let scrim_h = tile_side * 0.54;
                        let scrim = container(
                            container(
                                text(song.t.clone())
                                    .size(13.0)
                                    .font(FONT_SANS_BOLD)
                                    .color(if is_cur { cs.primary } else { Color::WHITE })
                                    .wrapping(text::Wrapping::WordOrGlyph),
                            )
                            .width(Length::Fill)
                            .height(Length::Fixed(scrim_h))
                            .align_y(Alignment::End)
                            .padding(Padding::from([8, 9]))
                            .style(|_| container::Style {
                                background: Some(Background::Gradient(iced::Gradient::Linear(
                                    iced::gradient::Linear::new(std::f32::consts::PI)
                                        .add_stop(0.0, Color::TRANSPARENT)
                                        .add_stop(1.0, Color::from_rgba(0.0, 0.0, 0.0, 0.82)),
                                ))),
                                ..container::Style::default()
                            }),
                        )
                        .width(Length::Fixed(tile_side))
                        .height(Length::Fixed(tile_side))
                        .align_y(Alignment::End);

                        let tile = container(stack![art, scrim])
                            .width(Length::Fixed(tile_side))
                            .height(Length::Fixed(tile_side))
                            .clip(true)
                            .style(move |_| container::Style {
                                border: Border {
                                    color: if is_cur { cs.primary } else { Color::TRANSPARENT },
                                    width: if is_cur { 2.0 } else { 0.0 },
                                    radius: 12.0.into(),
                                },
                                ..container::Style::default()
                            });

                        let q = filtered.clone();
                        col_stack = col_stack.push(
                            button(tile)
                                .padding(0)
                                .style(move |_t, _| button::Style {
                                    background: None,
                                    text_color: cs.on_surface,
                                    border: Border::default(),
                                    shadow: Shadow::default(),
                                    snap: true,
                                })
                                .on_press(Message::PlayQueue(q, idx, "スピードダイヤル".into())),
                        );
                    } else if idx == filtered.len() {
                        // Trailing 5-pip Canvas Dice tile (`SpeedDialDiceTile`)
                        let dice_bg = lerp_color(cs.surface_highest, cs.primary_container, 0.50);
                        let dice_b = if ev { Some(with_alpha(cs.primary, 0.35)) } else { None };
                        let dice = speed_dial_dice_widget(dice_bg, cs.primary, dice_b, 12.0, tile_side);
                        col_stack = col_stack.push(
                            button(dice)
                                .padding(0)
                                .style(move |_t, _| button::Style {
                                    background: None,
                                    text_color: cs.primary,
                                    border: Border::default(),
                                    shadow: Shadow::default(),
                                    snap: true,
                                })
                                .on_press(Message::PlaySpeedDialRandom),
                        );
                    }
                }
                grid_cols = grid_cols.push(col_stack);
            }

            let mut sd_head_r = row![].spacing(6).align_y(Alignment::Center);
            if prefs.service_mode == 1 {
                sd_head_r = sd_head_r
                    .push(filter_pill("YT(M)".into(), (mask & 1) != 0, cs, tw, blur, Message::ToggleSpeedDialBit(1)))
                    .push(filter_pill("SC".into(), (mask & 2) != 0, cs, tw, blur, Message::ToggleSpeedDialBit(2)));
                if local_on {
                    sd_head_r = sd_head_r.push(filter_pill("ローカル".into(), (mask & 4) != 0, cs, tw, blur, Message::ToggleSpeedDialBit(4)));
                }
            }

            let sd_content = column![
                row![
                    text("スピードダイヤル").size(18.5).font(FONT_SANS_BOLD).color(cs.on_surface).width(Length::Fill),
                    sd_head_r,
                ]
                .align_y(Alignment::Center),
                scrollable(grid_cols)
                    .direction(scrollable::Direction::Horizontal(scrollable::Scrollbar::hidden()))
                    .width(Length::Fill),
            ]
            .spacing(12);

            page = page.push(wrap_home_section("スピードダイヤル", sd_content.into(), cs, tw, prefs.home_category_bg));
        }

        // Shelves: Multi-Column Paginated Song Mixes (`PagedSongMixShelf`) + Horizontal MediaCard Carousels
        let avail_w = (app.win_size.width - 64.0).max(320.0);
        let cols_per_page: usize = if avail_w >= 1320.0 { 3 } else if avail_w >= 820.0 { 2 } else { 1 };
        let tracks_per_col: usize = 4;

        for (sh_idx, shelf) in home.shelves.iter().enumerate() {
            if shelf.items.is_empty() {
                continue;
            }
            let season = detect_season_visual(&shelf.title, cs.dark);
            let accent = season.as_ref().map(|s| s.accent).unwrap_or(cs.primary);

            let mut title_row = row![
                text(shelf.title.as_str()).size(18.5).font(FONT_SANS_BOLD).color(cs.on_surface),
            ]
            .spacing(8)
            .align_y(Alignment::Center);

            if let Some(sv) = &season {
                let tag_col = sv.accent;
                title_row = title_row.push(
                    container(text(sv.tag).size(10.5).font(FONT_MONO).color(tag_col))
                        .padding(Padding::from([2, 9]))
                        .style(move |_| container::Style {
                            background: Some(Background::Color(with_alpha(tag_col, 0.16))),
                            border: Border { radius: 99.0.into(), ..Border::default() },
                            ..container::Style::default()
                        }),
                );
            }

            if shelf.is_song_list {
                let songs: Vec<Song> = shelf.items.iter().filter_map(|it| it.as_song()).collect();
                if songs.is_empty() {
                    continue;
                }
                if shelf.list_style && songs.size_gt_two() {
                    let per_page = cols_per_page * tracks_per_col;
                    let page_count = songs.len().div_ceil(per_page).max(1);
                    let cur_page = app.mix_pages.get(&sh_idx).copied().unwrap_or(0).min(page_count - 1);
                    let start = cur_page * per_page;
                    let end = (start + per_page).min(songs.len());
                    let slice = &songs[start..end];

                    let mut header = row![title_row.width(Length::Fill)].align_y(Alignment::Center);
                    if page_count > 1 {
                        let prev_m = Message::SetMixPage(sh_idx, cur_page.saturating_sub(1));
                        let next_m = Message::SetMixPage(sh_idx, (cur_page + 1).min(page_count - 1));
                        header = header.push(
                            row![
                                icon_btn(icons::BACK, 30.0, 15.0, cs.surface_high, with_alpha(cs.on_surface, if cur_page > 0 { 0.9 } else { 0.3 }), 15.0, None, prev_m),
                                icon_btn(icons::CHEVRON_RIGHT, 30.0, 16.0, cs.surface_high, with_alpha(cs.on_surface, if cur_page + 1 < page_count { 0.9 } else { 0.3 }), 15.0, None, next_m),
                            ]
                            .spacing(6),
                        );
                    }

                    let mut grid = row![].spacing(16).width(Length::Fill);
                    for col_i in 0..cols_per_page {
                        let c_start = col_i * tracks_per_col;
                        if c_start >= slice.len() {
                            break;
                        }
                        let c_end = (c_start + tracks_per_col).min(slice.len());
                        let mut col_v = column![].spacing(2).width(Length::Fill);
                        for (rel_i, s) in slice[c_start..c_end].iter().enumerate() {
                            let abs_i = start + c_start + rel_i;
                            col_v = col_v.push(desktop_track_row(
                                app,
                                s,
                                abs_i,
                                cs,
                                tw,
                                Message::PlayQueue(songs.clone(), abs_i, shelf.title.clone()),
                            ));
                        }
                        grid = grid.push(col_v);
                    }

                    let mut sec = column![header, grid].spacing(12);
                    if page_count > 1 {
                        let mut dots = row![].spacing(6).align_y(Alignment::Center);
                        for pi in 0..page_count {
                            let active = pi == cur_page;
                            let dw = if active { 18.0 } else { 6.0 };
                            let dc = if active { accent } else { with_alpha(cs.on_surface_variant, 0.30) };
                            dots = dots.push(
                                button(Space::new().width(Length::Fixed(dw)).height(6))
                                    .padding(0)
                                    .style(move |_t, _| button::Style {
                                        background: Some(Background::Color(dc)),
                                        border: Border { radius: 3.0.into(), ..Border::default() },
                                        text_color: dc,
                                        shadow: Shadow::default(),
                                        snap: true,
                                    })
                                    .on_press(Message::SetMixPage(sh_idx, pi)),
                            );
                        }
                        sec = sec.push(container(dots).width(Length::Fill).align_x(Alignment::Center));
                    }
                    page = page.push(wrap_home_section(&shelf.title, sec.into(), cs, tw, prefs.home_category_bg));
                } else {
                    let mut col_v = column![title_row].spacing(8);
                    for (i, s) in songs.iter().take(6).enumerate() {
                        col_v = col_v.push(desktop_track_row(app, s, i, cs, tw, Message::PlayQueue(songs.clone(), i, shelf.title.clone())));
                    }
                    page = page.push(wrap_home_section(&shelf.title, col_v.into(), cs, tw, prefs.home_category_bg));
                }
            } else {
                let mut strip = row![].spacing(12);
                for it in shelf.items.iter().take(24) {
                    let msg = if let Some(s) = it.as_song() {
                        Message::PlaySong(s)
                    } else {
                        Message::OpenBrowse(it.browse_id.clone(), it.params.clone(), it.display_title().to_string())
                    };
                    strip = strip.push(desktop_media_card(app, it, cs, tw, msg));
                }
                let sec = column![
                    title_row,
                    scrollable(strip)
                        .direction(scrollable::Direction::Horizontal(scrollable::Scrollbar::hidden()))
                        .width(Length::Fill),
                ]
                .spacing(12);
                page = page.push(wrap_home_section(&shelf.title, sec.into(), cs, tw, prefs.home_category_bg));
            }
        }
    } else if app.home_loading {
        page = page.push(text("ホームを読み込んでいます…").size(14).font(FONT_SANS).color(cs.on_surface_variant));
    }

    scrollable(page).height(Length::Fill).into()
}

trait SliceHelper {
    fn size_gt_two(&self) -> bool;
}
impl<T> SliceHelper for Vec<T> {
    fn size_gt_two(&self) -> bool { self.len() > 2 }
}

/// Exact port of `DesktopBrowseScreen` (`290px` blurred backdrop scrim, `168px` hero cover, Play/Shuffle, `64px` TrackRows).
pub fn view_browse<'a>(app: &'a App) -> Element<'a, Message> {
    let cs = app.active_core_scheme();
    let tw = app.active_app_weights();
    let top_title = app.browse_stack.last().map(|r| r.title.as_str()).unwrap_or("");

    let mut page = column![
        row![
            icon_btn(icons::BACK, 38.0, 20.0, with_alpha(cs.surface_high, 0.80), cs.on_surface, 19.0, None, Message::PopBrowse),
            text(top_title).size(15.5).font(FONT_SANS_BOLD).color(cs.on_surface),
        ]
        .spacing(10)
        .align_y(Alignment::Center),
    ]
    .spacing(14)
    .padding(Padding { top: 54.0, right: 32.0, bottom: 104.0, left: 32.0 });

    if let Some(br) = &app.browse_data {
        let art_r = if br.is_artist { 84.0 } else { 20.0 };
        let cover = art_box(app, &br.thumb, 168.0, 168.0, art_r, cs);
        let sub = match (br.subtitle.is_empty(), br.second_subtitle.is_empty()) {
            (false, false) => format!("{} • {}", br.subtitle, br.second_subtitle),
            (false, true) => br.subtitle.clone(),
            (true, false) => br.second_subtitle.clone(),
            _ => String::new(),
        };

        let mut info = column![
            text(br.title.as_str()).size(31.0).font(FONT_SANS_BOLD).color(cs.on_surface),
        ]
        .spacing(6)
        .width(Length::Fill);

        if !sub.is_empty() {
            info = info.push(text(sub).size(13.5).font(FONT_SANS).color(cs.on_surface_variant));
        }
        if !br.songs.is_empty() {
            let songs = br.songs.clone();
            let mut shuf = songs.clone();
            if shuf.len() > 1 {
                let n = shuf.len();
                for i in 0..n {
                    let j = (i * 7 + 3) % n;
                    shuf.swap(i, j);
                }
            }
            info = info.push(Space::new().height(6)).push(
                row![
                    pill_btn("再生".into(), Some(icons::PLAY), true, false, cs, tw, Message::PlayQueue(songs, 0, br.title.clone())),
                    pill_btn("シャッフル".into(), Some(icons::SHUFFLE), false, true, cs, tw, Message::PlayQueue(shuf, 0, br.title.clone())),
                ]
                .spacing(10),
            );
        }

        page = page.push(
            row![cover, info]
                .spacing(22)
                .align_y(Alignment::Center)
                .padding(Padding::from([8, 0])),
        );

        for (i, s) in br.songs.iter().enumerate() {
            page = page.push(desktop_track_row(app, s, i, cs, tw, Message::PlayQueue(br.songs.clone(), i, br.title.clone())));
        }

        for sh in &br.shelves {
            if sh.items.is_empty() { continue; }
            let mut strip = row![].spacing(12);
            for it in sh.items.iter().take(20) {
                let msg = if let Some(s) = it.as_song() {
                    Message::PlaySong(s)
                } else {
                    Message::OpenBrowse(it.browse_id.clone(), it.params.clone(), it.display_title().to_string())
                };
                strip = strip.push(desktop_media_card(app, it, cs, tw, msg));
            }
            page = page.push(
                column![
                    text(sh.title.as_str()).size(18.5).font(FONT_SANS_BOLD).color(cs.on_surface),
                    scrollable(strip)
                        .direction(scrollable::Direction::Horizontal(scrollable::Scrollbar::hidden()))
                        .width(Length::Fill),
                ]
                .spacing(10),
            );
        }
    } else {
        page = page.push(text("読み込み中…").size(14).font(FONT_SANS).color(cs.on_surface_variant));
    }

    let fg = scrollable(page).height(Length::Fill);

    // 290px blurred artwork backdrop with vertical gradient scrim when blur ON
    if app.engine_state.prefs.blur {
        if let Some(br) = &app.browse_data {
            if let Some(h) = app.art_cache.get(&br.thumb) {
                let backdrop = stack![
                    image(h.clone()).width(Length::Fill).height(Length::Fixed(290.0)).content_fit(ContentFit::Cover).opacity(0.38_f32),
                    container(Space::new().width(Length::Fill).height(290))
                        .style(move |_| container::Style {
                            background: Some(Background::Gradient(iced::Gradient::Linear(
                                iced::gradient::Linear::new(std::f32::consts::PI)
                                    .add_stop(0.0, Color::TRANSPARENT)
                                    .add_stop(0.68, with_alpha(cs.surface, 0.85))
                                    .add_stop(1.0, cs.surface),
                            ))),
                            ..container::Style::default()
                        }),
                ];
                return stack![backdrop, fg].into();
            }
        }
    }
    fg.into()
}

/// Exact port of `DesktopSearchScreen` (`52px` zero-outline bar, live autocomplete, 3-col 58px mood cards, grouped shelves).
pub fn view_search<'a>(app: &'a App) -> Element<'a, Message> {
    let cs = app.active_core_scheme();
    let tw = app.active_app_weights();
    let ev = tw.everything > 0.5;
    let prefs = &app.engine_state.prefs;
    let blur = prefs.blur;

    let bar_r = if tw.graphite > 0.5 { 16.0 } else { 99.0 };
    let input = text_input("曲名・アーティスト・アルバムを検索 (Enter)", &app.search_query)
        .on_input(Message::SearchInput)
        .on_submit(Message::SubmitSearch)
        .size(15.0)
        .font(FONT_SANS)
        .padding(Padding::from([10, 4]))
        .style(move |_t, _st| text_input::Style {
            background: Background::Color(Color::TRANSPARENT),
            border: Border::default(),
            icon: cs.on_surface_variant,
            placeholder: with_alpha(cs.on_surface_variant, 0.68),
            value: cs.on_surface,
            selection: with_alpha(cs.primary, 0.32),
        });

    let mut bar_row = row![
        icon_svg(icons::SEARCH, 20.0, if app.search_query.is_empty() { cs.on_surface_variant } else { cs.primary }),
        input,
    ]
    .spacing(10)
    .align_y(Alignment::Center);

    if !app.search_query.is_empty() {
        bar_row = bar_row.push(icon_btn(icons::CLOSE, 32.0, 16.0, Color::TRANSPARENT, cs.on_surface_variant, 16.0, None, Message::SearchInput(String::new())));
    }
    bar_row = bar_row.push(pill_btn("検索".into(), None, true, false, cs, tw, Message::SubmitSearch));

    let search_bar = container(bar_row)
        .width(Length::Fill)
        .height(Length::Fixed(52.0))
        .padding(Padding { top: 0.0, right: 10.0, bottom: 0.0, left: 18.0 })
        .align_y(Alignment::Center)
        .style(move |_| container::Style {
            background: Some(Background::Color(cs.surface_high)),
            border: Border {
                color: if ev { with_alpha(cs.outline_variant, 0.72) } else { Color::TRANSPARENT },
                width: if ev { 1.0 } else { 0.0 },
                radius: bar_r.into(),
            },
            ..container::Style::default()
        });

    let mut top = column![search_bar].spacing(8).padding(Padding { top: 54.0, right: 32.0, bottom: 10.0, left: 32.0 });

    // Inline Autocomplete dropdown (capped at 7)
    if !app.search_suggestions.is_empty() && app.search_results.is_none() {
        let mut sug_col = column![].spacing(2).padding(Padding::from([6, 0]));
        for s in app.search_suggestions.iter().take(7) {
            let s_cl = s.clone();
            sug_col = sug_col.push(
                button(
                    row![
                        icon_svg(icons::SEARCH, 16.0, cs.on_surface_variant),
                        text(s.as_str()).size(13.5).font(FONT_SANS).color(cs.on_surface),
                    ]
                    .spacing(12)
                    .align_y(Alignment::Center),
                )
                .width(Length::Fill)
                .padding(Padding::from([9, 18]))
                .style(move |_t, st| button::Style {
                    background: if matches!(st, button::Status::Hovered) { Some(Background::Color(cs.surface_high)) } else { None },
                    text_color: cs.on_surface,
                    border: Border::default(),
                    shadow: Shadow::default(),
                    snap: true,
                })
                .on_press(Message::PickSuggestion(s_cl)),
            );
        }
        let drop_r = tw.card_radius().min(20.0);
        top = top.push(
            container(sug_col)
                .width(Length::Fill)
                .style(move |_| container::Style {
                    background: Some(Background::Color(cs.surface_container)),
                    border: Border { color: if ev { cs.outline_variant } else { Color::TRANSPARENT }, width: if ev { 1.0 } else { 0.0 }, radius: drop_r.into() },
                    ..container::Style::default()
                }),
        );
    }

    // Source Filter Chips (only when > 2 sources enabled)
    let mut filter_opts: Vec<(usize, &'static str)> = vec![(0, "すべて"), (1, "YouTube Music"), (2, "SoundCloud")];
    if prefs.local_media_enabled {
        filter_opts.push((3, "ローカル"));
    }
    if filter_opts.len() > 2 {
        let mut fr = row![].spacing(8);
        for (id, lbl) in filter_opts {
            fr = fr.push(filter_pill(lbl.into(), app.search_filter == id, cs, tw, blur, Message::SetSearchFilter(id)));
        }
        top = top.push(Space::new().height(4)).push(fr);
    }

    let mut body = column![].spacing(18).padding(Padding { top: 8.0, right: 32.0, bottom: 104.0, left: 32.0 });

    if let Some(res) = &app.search_results {
        let filter_ok = |s: &Song| match app.search_filter {
            1 => !s.is_local() && !s.is_soundcloud(),
            2 => s.is_soundcloud(),
            3 => s.is_local(),
            _ => true,
        };
        for sh in &res.shelves {
            if sh.items.is_empty() { continue; }
            if sh.is_song_list {
                let songs: Vec<Song> = sh.items.iter().filter_map(|i| i.as_song()).filter(filter_ok).collect();
                if songs.is_empty() { continue; }
                let mut sec = column![text(sh.title.as_str()).size(18.5).font(FONT_SANS_BOLD).color(cs.on_surface)].spacing(6);
                for (i, s) in songs.iter().take(16).enumerate() {
                    sec = sec.push(desktop_track_row(app, s, i, cs, tw, Message::PlayQueue(songs.clone(), i, sh.title.clone())));
                }
                body = body.push(sec);
            } else {
                let mut strip = row![].spacing(12);
                for it in sh.items.iter().take(18) {
                    let msg = if let Some(s) = it.as_song() {
                        Message::PlaySong(s)
                    } else {
                        Message::OpenBrowse(it.browse_id.clone(), it.params.clone(), it.display_title().to_string())
                    };
                    strip = strip.push(desktop_media_card(app, it, cs, tw, msg));
                }
                body = body.push(
                    column![
                        text(sh.title.as_str()).size(18.5).font(FONT_SANS_BOLD).color(cs.on_surface),
                        scrollable(strip).direction(scrollable::Direction::Horizontal(scrollable::Scrollbar::hidden())).width(Length::Fill),
                    ]
                    .spacing(10),
                );
            }
        }
    } else {
        // Empty Landing: Recent Searches + 3-column 58px Accent-Stripe Mood & Genre Cards!
        if !app.recent_searches.is_empty() {
            let mut rec_row = row![].spacing(8);
            for q in app.recent_searches.iter().take(10) {
                let q1 = q.clone();
                let q2 = q.clone();
                let r = tw.chip_radius();
                rec_row = rec_row.push(
                    container(
                        row![
                            button(
                                row![
                                    icon_svg(icons::HISTORY, 14.0, cs.primary),
                                    text(q.as_str()).size(13.0).font(FONT_SANS_BOLD).color(cs.on_surface),
                                ]
                                .spacing(6)
                                .align_y(Alignment::Center),
                            )
                            .padding(Padding { top: 6.0, right: 4.0, bottom: 6.0, left: 12.0 })
                            .style(move |_t, _| button::Style { background: None, text_color: cs.on_surface, border: Border::default(), shadow: Shadow::default(), snap: true })
                            .on_press(Message::PickSuggestion(q1)),
                            icon_btn(icons::CLOSE, 22.0, 12.0, Color::TRANSPARENT, cs.on_surface_variant, 11.0, None, Message::RemoveRecentSearch(q2)),
                        ]
                        .spacing(2)
                        .align_y(Alignment::Center),
                    )
                    .padding(Padding { top: 0.0, right: 6.0, bottom: 0.0, left: 0.0 })
                    .style(move |_| container::Style {
                        background: Some(Background::Color(cs.surface_high)),
                        border: Border { color: if ev { cs.outline_variant } else { Color::TRANSPARENT }, width: if ev { 1.0 } else { 0.0 }, radius: r.into() },
                        ..container::Style::default()
                    }),
                );
            }
            body = body.push(
                column![
                    row![
                        text("最近の検索").size(15.5).font(FONT_SANS_BOLD).color(cs.on_surface).width(Length::Fill),
                        button(text("すべて消去").size(12.0).font(FONT_SANS_BOLD).color(cs.primary))
                            .padding(Padding::from([4, 8]))
                            .style(move |_t, _| button::Style { background: None, text_color: cs.primary, border: Border::default(), shadow: Shadow::default(), snap: true })
                            .on_press(Message::ClearRecentSearches),
                    ]
                    .align_y(Alignment::Center),
                    scrollable(rec_row).direction(scrollable::Direction::Horizontal(scrollable::Scrollbar::hidden())).width(Length::Fill),
                ]
                .spacing(10),
            );
        }

        if let Some(home) = &app.home {
            if !home.chips.is_empty() {
                let palette = [
                    Color::from_rgb8(0x7C, 0x4D, 0xFF),
                    Color::from_rgb8(0x00, 0x91, 0xEA),
                    Color::from_rgb8(0xFF, 0x40, 0x81),
                    Color::from_rgb8(0x00, 0xBF, 0xA5),
                    Color::from_rgb8(0xFF, 0x91, 0x00),
                    Color::from_rgb8(0x69, 0xF0, 0xAE),
                ];
                let card_r = tw.card_radius().min(18.0);
                let mut mood_col = column![
                    text("ムードとジャンル").size(18.5).font(FONT_SANS_BOLD).color(cs.on_surface),
                ]
                .spacing(12);

                let chips: Vec<_> = home.chips.iter().take(15).collect();
                for chunk in chips.chunks(3) {
                    let mut r = row![].spacing(12).width(Length::Fill);
                    for (ci, ch) in chunk.iter().enumerate() {
                        let stripe_col = palette[(ci + chunk.len()) % palette.len()];
                        let msg = if !ch.browse_id.is_empty() {
                            Message::OpenBrowse(ch.browse_id.clone(), ch.params.clone(), ch.title.clone())
                        } else {
                            Message::PickSuggestion(ch.title.clone())
                        };
                        r = r.push(
                            button(
                                row![
                                    container(Space::new().width(5).height(58)).style(move |_| container::Style {
                                        background: Some(Background::Color(stripe_col)),
                                        ..container::Style::default()
                                    }),
                                    container(text(ch.title.as_str()).size(14.0).font(FONT_SANS_BOLD).color(cs.on_surface))
                                        .padding(Padding::from([0, 14]))
                                        .height(Length::Fixed(58.0))
                                        .align_y(Alignment::Center),
                                ]
                                .align_y(Alignment::Center),
                            )
                            .width(Length::Fill)
                            .height(Length::Fixed(58.0))
                            .padding(0)
                            .style(move |_t, st| button::Style {
                                background: Some(Background::Color(if matches!(st, button::Status::Hovered) { cs.surface_high } else { cs.surface_container })),
                                text_color: cs.on_surface,
                                border: Border { color: if ev { cs.outline_variant } else { Color::TRANSPARENT }, width: if ev { 1.0 } else { 0.0 }, radius: card_r.into() },
                                shadow: Shadow::default(),
                                snap: true,
                            })
                            .on_press(msg),
                        );
                    }
                    for _ in chunk.len()..3 {
                        r = r.push(Space::new().width(Length::Fill));
                    }
                    mood_col = mood_col.push(r);
                }
                body = body.push(mood_col);
            }
        }
    }

    column![top, scrollable(body).height(Length::Fill)]
        .height(Length::Fill)
        .into()
}

/// Exact port of `DesktopLibraryScreen` (`42px` frosted pill sub-tab rail, strict Local hiding, responsive grid, History + Setlists).
pub fn view_library<'a>(app: &'a App) -> Element<'a, Message> {
    let cs = app.active_core_scheme();
    let tw = app.active_app_weights();
    let ev = tw.everything > 0.5;
    let prefs = &app.engine_state.prefs;
    let blur = prefs.blur;

    let mut lib_tabs: Vec<(LibraryTab, &'static str)> = vec![
        (LibraryTab::YouTube, "YT Music"),
        (LibraryTab::SoundCloud, "SoundCloud"),
    ];
    if prefs.local_media_enabled {
        lib_tabs.push((LibraryTab::Local, "ローカル音楽"));
    }
    lib_tabs.push((LibraryTab::History, "再生履歴"));
    lib_tabs.push((LibraryTab::Setlists, "セットリスト"));

    let cur_tab = if app.library_tab == LibraryTab::Local && !prefs.local_media_enabled {
        LibraryTab::YouTube
    } else {
        app.library_tab
    };

    let rail_r = if tw.graphite > 0.5 { 14.0 } else { 99.0 };
    let thumb_r = if tw.graphite > 0.5 { 11.0 } else { 99.0 };
    let (sel_bg, sel_fg) = if ev {
        (cs.inverse_surface, cs.inverse_on_surface)
    } else if tw.graphite > 0.5 {
        (lerp_color(cs.surface_highest, cs.primary, 0.24), cs.primary)
    } else {
        (cs.secondary_container, cs.on_secondary_container)
    };

    let mut tab_row = row![].spacing(2).align_y(Alignment::Center);
    for (t, lbl) in &lib_tabs {
        let sel = *t == cur_tab;
        let fg = if sel { sel_fg } else { cs.on_surface_variant };
        tab_row = tab_row.push(
            button(
                container(text(*lbl).size(13.0).font(if ev { FONT_MONO } else if sel { FONT_SANS_BOLD } else { FONT_SANS }).color(fg))
                    .width(Length::Fill)
                    .height(Length::Fill)
                    .align_x(Alignment::Center)
                    .align_y(Alignment::Center),
            )
            .width(Length::Fixed(128.0))
            .height(Length::Fixed(34.0))
            .padding(0)
            .style(move |_t, st| {
                let bg = if sel {
                    sel_bg
                } else if matches!(st, button::Status::Hovered) {
                    with_alpha(cs.on_surface, 0.06)
                } else {
                    Color::TRANSPARENT
                };
                button::Style {
                    background: if bg.a > 0.005 { Some(Background::Color(bg)) } else { None },
                    text_color: fg,
                    border: Border { radius: thumb_r.into(), ..Border::default() },
                    shadow: Shadow::default(),
                    snap: true,
                }
            })
            .on_press(Message::SelectLibraryTab(*t)),
        );
    }

    let tab_rail = container(tab_row)
        .height(Length::Fixed(42.0))
        .padding(4)
        .align_y(Alignment::Center)
        .style(move |_| container::Style {
            background: Some(frosted_surface_bg(cs.surface_high, cs.dark, blur)),
            border: Border { color: if ev { cs.outline_variant } else { Color::TRANSPARENT }, width: if ev { 1.0 } else { 0.0 }, radius: rail_r.into() },
            ..container::Style::default()
        });

    let top = column![
        text("ライブラリ").size(31.0).font(FONT_SANS_BOLD).color(cs.on_surface),
        Space::new().height(14),
        tab_rail,
    ]
    .padding(Padding { top: 54.0, right: 32.0, bottom: 14.0, left: 32.0 });

    let mut body = column![].spacing(12).padding(Padding { top: 4.0, right: 32.0, bottom: 104.0, left: 32.0 });
    let avail_w = (app.win_size.width - 64.0).max(360.0);
    let card_cols = (((avail_w + 12.0) / 186.0).floor() as usize).clamp(2, 6);

    let sync_prompt = |title: &'static str, sub: &'static str| -> Element<'a, Message> {
        container(
            column![
                text(title).size(15.5).font(FONT_SANS_BOLD).color(cs.on_surface),
                text(sub).size(13.5).font(FONT_SANS).color(cs.on_surface_variant),
                Space::new().height(4),
                pill_btn("設定を開く".into(), Some(icons::SETTINGS), true, false, cs, tw, Message::SelectTab(DesktopTab::Settings)),
            ]
            .spacing(8),
        )
        .width(Length::Fill)
        .padding(24)
        .style(move |_| container::Style {
            background: Some(Background::Color(cs.surface_container)),
            border: Border { color: if ev { cs.outline_variant } else { Color::TRANSPARENT }, width: if ev { 1.0 } else { 0.0 }, radius: 28.0.into() },
            ..container::Style::default()
        })
        .into()
    };

    if let Some(lib) = &app.library {
        match cur_tab {
            LibraryTab::YouTube => {
                if !app.engine_state.auth.ytm_logged_in {
                    body = body.push(sync_prompt("YouTube Music に未ログインです", "設定のアカウントからログインするとプレイリストや高評価した曲が同期されます。"));
                } else {
                    body = body.push(pill_btn(
                        "高く評価した曲".into(),
                        Some(icons::FAV),
                        false,
                        true,
                        cs,
                        tw,
                        Message::OpenBrowse("FEmusic_liked_videos".into(), String::new(), "高く評価した曲".into()),
                    ));
                    for chunk in lib.ytm_playlists.chunks(card_cols) {
                        let mut r = row![].spacing(12);
                        for it in chunk {
                            r = r.push(desktop_media_card(app, it, cs, tw, Message::OpenBrowse(it.browse_id.clone(), it.params.clone(), it.display_title().to_string())));
                        }
                        body = body.push(r);
                    }
                    if !lib.ytm_liked.is_empty() {
                        body = body.push(text("高く評価した曲").size(18.5).font(FONT_SANS_BOLD).color(cs.on_surface));
                        for (i, s) in lib.ytm_liked.iter().take(40).enumerate() {
                            body = body.push(desktop_track_row(app, s, i, cs, tw, Message::PlayQueue(lib.ytm_liked.clone(), i, "高く評価した曲".into())));
                        }
                    }
                }
            }
            LibraryTab::SoundCloud => {
                if !app.engine_state.auth.sc_logged_in {
                    body = body.push(sync_prompt("SoundCloud に未ログインです", "設定のアカウントから SoundCloud トークンを設定すると「いいね」した曲が同期されます。"));
                } else if lib.sc_liked.is_empty() {
                    body = body.push(text("SoundCloud のいいねした曲はありません").size(14).font(FONT_SANS).color(cs.on_surface_variant));
                } else {
                    for (i, s) in lib.sc_liked.iter().enumerate() {
                        body = body.push(desktop_track_row(app, s, i, cs, tw, Message::PlayQueue(lib.sc_liked.clone(), i, "SoundCloud".into())));
                    }
                }
            }
            LibraryTab::Local => {
                body = body.push(
                    row![
                        pill_btn("ファイルを開く".into(), Some(icons::NOTE), true, false, cs, tw, Message::PickLocalFile),
                        pill_btn("フォルダを追加".into(), Some(icons::FOLDER), false, true, cs, tw, Message::PickLocalFolder),
                    ]
                    .spacing(10),
                );
                if lib.local_songs.is_empty() {
                    body = body.push(text("ローカル音楽がありません。フォルダを追加するかファイルを開いてください。").size(14).font(FONT_SANS).color(cs.on_surface_variant));
                } else {
                    for (i, s) in lib.local_songs.iter().enumerate() {
                        body = body.push(desktop_track_row(app, s, i, cs, tw, Message::PlayQueue(lib.local_songs.clone(), i, "ローカル音楽".into())));
                    }
                }
            }
            LibraryTab::History => {
                if lib.history.is_empty() {
                    body = body.push(text("再生履歴がありません").size(14).font(FONT_SANS).color(cs.on_surface_variant));
                } else {
                    for (i, s) in lib.history.iter().take(60).enumerate() {
                        body = body.push(desktop_track_row(app, s, i, cs, tw, Message::PlayQueue(lib.history.clone(), i, "再生履歴".into())));
                    }
                }
            }
            LibraryTab::Setlists => {
                body = body.push(
                    row![
                        container(
                            text_input("新しいセットリスト名…", &app.new_setlist_name)
                                .on_input(Message::NewSetlistNameInput)
                                .on_submit(Message::CreateSetlist)
                                .size(14.0)
                                .padding(Padding::from([9, 14]))
                                .style(move |_t, _| text_input::Style {
                                    background: Background::Color(cs.surface_high),
                                    border: Border { color: if ev { cs.outline_variant } else { Color::TRANSPARENT }, width: if ev { 1.0 } else { 0.0 }, radius: 12.0.into() },
                                    icon: cs.on_surface_variant,
                                    placeholder: with_alpha(cs.on_surface_variant, 0.65),
                                    value: cs.on_surface,
                                    selection: with_alpha(cs.primary, 0.32),
                                }),
                        )
                        .width(Length::Fixed(280.0)),
                        pill_btn("新規作成".into(), Some(icons::ADD), true, false, cs, tw, Message::CreateSetlist),
                    ]
                    .spacing(10)
                    .align_y(Alignment::Center),
                );
                if lib.setlists.is_empty() {
                    body = body.push(text("セットリストがありません").size(14).font(FONT_SANS).color(cs.on_surface_variant));
                } else {
                    for sl in &lib.setlists {
                        let sl_id = sl.id.clone();
                        let sl_songs = sl.songs.clone();
                        let sl_name = sl.name.clone();
                        let card_r = tw.card_radius().min(18.0);
                        body = body.push(
                            container(
                                row![
                                    container(icon_svg(icons::EQUALIZER, 24.0, cs.on_primary_container))
                                        .width(Length::Fixed(52.0))
                                        .height(Length::Fixed(52.0))
                                        .align_x(Alignment::Center)
                                        .align_y(Alignment::Center)
                                        .style(move |_| container::Style {
                                            background: Some(Background::Color(cs.primary_container)),
                                            border: Border { radius: 10.0.into(), ..Border::default() },
                                            ..container::Style::default()
                                        }),
                                    column![
                                        text(sl.name.as_str()).size(15.0).font(FONT_SANS_BOLD).color(cs.on_surface),
                                        text(format!("セットリスト • {} 曲", sl.count)).size(12.2).font(FONT_SANS).color(cs.on_surface_variant),
                                    ]
                                    .spacing(2)
                                    .width(Length::Fill),
                                    pill_btn("再生".into(), Some(icons::PLAY), true, false, cs, tw, Message::PlayQueue(sl_songs, 0, sl_name)),
                                    icon_btn(icons::DELETE, 34.0, 17.0, Color::TRANSPARENT, cs.on_surface_variant, 17.0, None, Message::DeleteSetlist(sl_id)),
                                ]
                                .spacing(14)
                                .align_y(Alignment::Center),
                            )
                            .width(Length::Fill)
                            .padding(Padding::from([10, 14]))
                            .style(move |_| container::Style {
                                background: Some(Background::Color(cs.surface_container)),
                                border: Border { color: if ev { cs.outline_variant } else { Color::TRANSPARENT }, width: if ev { 1.0 } else { 0.0 }, radius: card_r.into() },
                                ..container::Style::default()
                            }),
                        );
                    }
                }
            }
        }
    } else {
        body = body.push(text("ライブラリを読み込んでいます…").size(14).font(FONT_SANS).color(cs.on_surface_variant));
    }

    column![top, scrollable(body).height(Length::Fill)]
        .height(Length::Fill)
        .into()
}
