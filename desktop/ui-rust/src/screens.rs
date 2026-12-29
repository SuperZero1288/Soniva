//! Material 3 Expressive Main Screens:
//! - Home (Greeting, Mood Chips, Dynamic 1-4 Row Speed Dial w/ 5-Pip Dice, Swipe-Paginated Song Mixes,
//!   Seasonal / Category-BG Horizontal Carousels)
//! - Browse (290px Blurred Backdrop Hero + Track Rows + Shelves)
//! - Search (52px Pill Search Bar + Live Autocomplete + Recent Chips + 3-Col Mood Cards + Results)
//! - Library (`LiquidTabPill` Sub-Tabs + Directional `MotionBox` Slide + Local Media Gating + Setlists)
//! Every vertical page and horizontal shelf uses our custom 240 Hz `SmoothScroll` GPU widget!

use crate::chrome::{filter_pill, icon_btn, icon_svg, pill_btn};
use crate::material::{
    FONT_MONO, FONT_SANS, FONT_SANS_BOLD, MaterialScheme, detect_season_visual, dice_widget,
    frosted_bg, icons, lerp_color, with_alpha,
};
use crate::model::{MediaItem, Shelf, Song, fmt_time_ms};
use crate::motion::{LiquidTabPill, MotionBox, SmoothScroll, SwipeDeck};
use crate::{App, LibraryTab, Message};
use iced::widget::{
    Space, button, column, container, image, row, stack, text, text_input,
};
use iced::{
    Alignment, Background, Border, Color, ContentFit, Element, Gradient, Length, Padding, Shadow,
    gradient,
};
use std::f32::consts::PI;

pub const SEARCH_MOODS: &[(&str, &str, u32)] = &[
    ("リラックス", "chill relax", 0xFF4DB6AC),
    ("ワークアウト", "workout gym energy", 0xFFE57373),
    ("フォーカス", "focus study lo-fi", 0xFF7986CB),
    ("通勤・ドライブ", "drive night city pop", 0xFFFFB74D),
    ("J-POP ヒッツ", "j-pop top hits", 0xFFF06292),
    ("エレクトロニック", "electronic edm synth", 0xFF64B5F6),
    ("アニメ・ゲーム", "anime game ost", 0xFFBA68C8),
    ("インディーズ", "indie rock alternative", 0xFF81C784),
    ("睡眠・アンビエント", "sleep ambient piano", 0xFF90A4AE),
];

// ============================================================================
// Shared Material 3 Expressive Artwork, Cards & Track Rows
// ============================================================================

pub fn art_thumb<'a>(
    app: &'a App,
    url: &str,
    size: f32,
    radius: f32,
    cs: MaterialScheme,
) -> Element<'a, Message> {
    if !url.is_empty() {
        if let Some(h) = app.art_cache.get(url) {
            return container(
                image(h.clone())
                    .width(Length::Fixed(size))
                    .height(Length::Fixed(size))
                    .content_fit(ContentFit::Cover),
            )
            .width(Length::Fixed(size))
            .height(Length::Fixed(size))
            .clip(true)
            .style(move |_| container::Style {
                border: Border { radius: radius.into(), ..Border::default() },
                ..container::Style::default()
            })
            .into();
        }
    }
    container(icon_svg(icons::NOTE, (size * 0.38).clamp(16.0, 38.0), with_alpha(cs.on_surface_variant, 0.55)))
        .width(Length::Fixed(size))
        .height(Length::Fixed(size))
        .align_x(Alignment::Center)
        .align_y(Alignment::Center)
        .style(move |_| container::Style {
            background: Some(Background::Color(cs.surface_highest)),
            border: Border { radius: radius.into(), ..Border::default() },
            ..container::Style::default()
        })
        .into()
}

pub fn source_badge<'a>(song: &Song, cs: MaterialScheme) -> Option<Element<'a, Message>> {
    let label = if !song.source_chip.is_empty() {
        song.source_chip.clone()
    } else if song.is_local() {
        "LOCAL".to_string()
    } else if song.is_soundcloud() {
        "SC".to_string()
    } else {
        "YTM".to_string()
    };
    let (bg, fg) = if song.is_soundcloud() {
        (cs.tertiary_container, cs.on_tertiary_container)
    } else if song.is_local() {
        (cs.secondary_container, cs.on_secondary_container)
    } else {
        (cs.primary_container, cs.on_primary_container)
    };
    Some(
        container(text(label).size(10.0).font(FONT_SANS_BOLD).color(fg))
            .padding(Padding::from([2, 7]))
            .style(move |_| container::Style {
                background: Some(Background::Color(with_alpha(bg, 0.85))),
                border: Border { radius: 99.0.into(), ..Border::default() },
                ..container::Style::default()
            })
            .into(),
    )
}

pub fn song_row<'a>(
    app: &'a App,
    song: &Song,
    queue_songs: Vec<Song>,
    index: usize,
    queue_title: String,
    cs: MaterialScheme,
    compact: bool,
) -> Element<'a, Message> {
    let is_cur = app.engine_state.current.as_ref().map(|c| c.v == song.v).unwrap_or(false);
    let show_chip = app.engine_state.prefs.show_source_chip;
    let art_sz = if compact { 44.0 } else { 48.0 };

    let mut meta = row![
        art_thumb(app, &song.th, art_sz, 12.0, cs),
        column![
            text(song.t.clone())
                .size(if compact { 13.5 } else { 14.5 })
                .font(FONT_SANS_BOLD)
                .color(if is_cur { cs.primary } else { cs.on_surface })
                .wrapping(text::Wrapping::None),
            text(song.display_artist())
                .size(if compact { 11.5 } else { 12.5 })
                .font(FONT_SANS)
                .color(cs.on_surface_variant)
                .wrapping(text::Wrapping::None),
        ]
        .spacing(2)
        .width(Length::Fill)
        .clip(true),
    ]
    .spacing(12)
    .align_y(Alignment::Center)
    .width(Length::Fill);

    if show_chip {
        if let Some(b) = source_badge(song, cs) {
            meta = meta.push(b);
        }
    }
    if song.d > 0 {
        meta = meta.push(
            text(fmt_time_ms(song.d as i64 * 1000))
                .size(12.0)
                .font(FONT_MONO)
                .color(cs.on_surface_variant),
        );
    }

    let play_btn = button(meta)
        .width(Length::Fill)
        .padding(Padding::from([if compact { 6 } else { 8 }, 10]))
        .style(move |_t, st| {
            let bg = if is_cur {
                with_alpha(cs.primary_container, if cs.dark { 0.45 } else { 0.55 })
            } else {
                match st {
                    button::Status::Hovered => with_alpha(cs.on_surface, 0.06),
                    button::Status::Pressed => with_alpha(cs.on_surface, 0.11),
                    _ => Color::TRANSPARENT,
                }
            };
            button::Style {
                background: if bg.a > 0.004 { Some(Background::Color(bg)) } else { None },
                text_color: cs.on_surface,
                border: Border { radius: 16.0.into(), ..Border::default() },
                shadow: Shadow::default(),
                snap: true,
            }
        })
        .on_press(Message::PlayQueue(queue_songs, index, queue_title));

    row![
        play_btn,
        icon_btn(
            icons::PLAY_NEXT,
            32.0,
            16.0,
            Color::TRANSPARENT,
            cs.on_surface_variant,
            16.0,
            Message::QueuePlayNext(song.clone()),
        ),
        icon_btn(
            icons::PLAYLIST_ADD,
            32.0,
            16.0,
            Color::TRANSPARENT,
            cs.on_surface_variant,
            16.0,
            Message::QueueAddEnd(song.clone()),
        ),
    ]
    .spacing(2)
    .align_y(Alignment::Center)
    .width(Length::Fill)
    .into()
}

pub fn media_card<'a>(
    app: &'a App,
    item: &'a MediaItem,
    shelf_songs: Vec<Song>,
    shelf_title: String,
    cs: MaterialScheme,
) -> Element<'a, Message> {
    let is_artist = item.kind == "artist";
    let card_w = 172.0_f32;
    let rad = if is_artist { card_w * 0.5 } else { 20.0 };

    let press_msg = if let Some(song) = item.as_song() {
        let idx = shelf_songs.iter().position(|s| s.v == song.v).unwrap_or(0);
        if !shelf_songs.is_empty() {
            Message::PlayQueue(shelf_songs, idx, shelf_title)
        } else {
            Message::PlayRadio(song)
        }
    } else if !item.browse_id.is_empty() {
        Message::OpenBrowse(item.browse_id.clone(), item.params.clone())
    } else {
        Message::Noop
    };

    let content = column![
        art_thumb(app, item.display_thumb(), card_w, rad, cs),
        Space::new().height(8),
        text(item.display_title())
            .size(14.0)
            .font(FONT_SANS_BOLD)
            .color(cs.on_surface)
            .wrapping(text::Wrapping::None),
        text(item.display_subtitle())
            .size(12.0)
            .font(FONT_SANS)
            .color(cs.on_surface_variant)
            .wrapping(text::Wrapping::None),
    ]
    .width(Length::Fixed(card_w))
    .align_x(if is_artist { Alignment::Center } else { Alignment::Start })
    .clip(true);

    button(content)
        .padding(8)
        .style(move |_t, st| {
            let bg = match st {
                button::Status::Hovered => with_alpha(cs.on_surface, 0.06),
                button::Status::Pressed => with_alpha(cs.on_surface, 0.12),
                _ => Color::TRANSPARENT,
            };
            button::Style {
                background: if bg.a > 0.004 { Some(Background::Color(bg)) } else { None },
                text_color: cs.on_surface,
                border: Border { radius: 24.0.into(), ..Border::default() },
                shadow: Shadow::default(),
                snap: true,
            }
        })
        .on_press(press_msg)
        .into()
}

// ============================================================================
// 1) Home Screen
// ============================================================================

pub fn view_home<'a>(app: &'a App) -> Element<'a, Message> {
    let cs = app.active_core_scheme();
    let prefs = &app.engine_state.prefs;
    let blur = prefs.blur;

    let greeting = if app.engine_state.auth.ytm_logged_in && !app.engine_state.auth.ytm_name.is_empty() {
        format!("おかえりなさい、{}", app.engine_state.auth.ytm_name)
    } else {
        "こんにちは".to_string()
    };

    let header = row![
        column![
            text(greeting).size(13.0).color(cs.on_surface_variant),
            text("Soniva").size(30.0).font(FONT_SANS_BOLD).color(cs.on_surface),
        ]
        .spacing(2),
        Space::new().width(Length::Fill),
        icon_btn(
            icons::REFRESH,
            40.0,
            20.0,
            cs.surface_high,
            cs.on_surface,
            20.0,
            Message::RefreshHome,
        ),
    ]
    .align_y(Alignment::Center)
    .width(Length::Fill);

    let mut page = column![header].spacing(18).width(Length::Fill);

    // Horizontal Mood Chips (Inertial SmoothScroll::horizontal)
    if !app.home.chips.is_empty() {
        let mut chip_row = row![].spacing(8).align_y(Alignment::Center);
        for c in &app.home.chips {
            let active = app.active_mood.as_deref() == Some(c.params.as_str());
            let next_mood = if active { None } else { Some(c.params.clone()) };
            chip_row = chip_row.push(filter_pill(
                c.title.clone(),
                active,
                cs,
                blur,
                Message::SelectMood(next_mood),
            ));
        }
        page = page.push(
            SmoothScroll::horizontal(container(chip_row).padding(Padding::from([2, 4])))
                .fade(cs.surface, 16.0, 22.0),
        );
    }

    // Loading state
    if app.home_loading && app.home.speed_dial.is_empty() && app.home.shelves.is_empty() {
        page = page.push(
            container(
                column![
                    icon_svg(icons::DOUBLE_NOTE, 38.0, cs.primary),
                    text("ホームを読み込み中…").size(15.0).font(FONT_SANS_BOLD).color(cs.on_surface_variant),
                ]
                .spacing(10)
                .align_x(Alignment::Center),
            )
            .width(Length::Fill)
            .padding(Padding::from([64, 0]))
            .align_x(Alignment::Center),
        );
    }

    // Speed Dial — Dynamic 1-4 Rows + Smooth Horizontal Inertial Scroll + 5-Pip Random Dice
    if !app.home.speed_dial.is_empty() {
        let rows_cnt = prefs.speed_dial_rows.clamp(1, 4) as usize;
        let tile_sz = match rows_cnt {
            1 => 154.0,
            2 => 126.0,
            3 => 108.0,
            _ => 96.0,
        };
        let mask = prefs.speed_dial_mask;
        let card_bg = match prefs.home_category_bg {
            1 => lerp_color(cs.surface_container, cs.primary_container, if cs.dark { 0.22 } else { 0.26 }),
            2 => cs.surface_low,
            _ => cs.surface_container,
        };

        let mut filter_bar = row![
            text("スピードダイヤル").size(18.0).font(FONT_SANS_BOLD).color(cs.on_surface),
            Space::new().width(Length::Fill),
        ]
        .spacing(6)
        .align_y(Alignment::Center);

        filter_bar = filter_bar.push(filter_pill(
            "YT(M)".into(),
            (mask & 1) != 0,
            cs,
            blur,
            Message::ToggleSpeedDialBit(1),
        ));
        filter_bar = filter_bar.push(filter_pill(
            "SC".into(),
            (mask & 2) != 0,
            cs,
            blur,
            Message::ToggleSpeedDialBit(2),
        ));
        if prefs.local_media_enabled {
            filter_bar = filter_bar.push(filter_pill(
                "ローカル".into(),
                (mask & 4) != 0,
                cs,
                blur,
                Message::ToggleSpeedDialBit(4),
            ));
        }

        let total_slots = app.home.speed_dial.len() + 1; // +1 for trailing 5-pip dice
        let col_count = total_slots.div_ceil(rows_cnt);
        let mut grid_cols = row![].spacing(10).align_y(Alignment::Start);

        for c in 0..col_count {
            let mut col_stack = column![].spacing(10);
            for r in 0..rows_cnt {
                let idx = c * rows_cnt + r;
                if let Some(song) = app.home.speed_dial.get(idx) {
                    let scrim = gradient::Linear::new(PI)
                        .add_stop(0.35, Color::TRANSPARENT)
                        .add_stop(1.0, Color::from_rgba(0.0, 0.0, 0.0, 0.78));
                    let tile = stack![
                        art_thumb(app, &song.th, tile_sz, 14.0, cs),
                        container(
                            text(song.t.as_str())
                                .size(if rows_cnt >= 4 { 11.5 } else { 12.5 })
                                .font(FONT_SANS_BOLD)
                                .color(Color::WHITE)
                                .wrapping(text::Wrapping::None),
                        )
                        .width(Length::Fixed(tile_sz))
                        .height(Length::Fixed(tile_sz))
                        .padding(Padding { top: 0.0, right: 8.0, bottom: 7.0, left: 8.0 })
                        .align_y(Alignment::End)
                        .clip(true)
                        .style(move |_| container::Style {
                            background: Some(Background::Gradient(Gradient::Linear(scrim))),
                            border: Border { radius: 14.0.into(), ..Border::default() },
                            ..container::Style::default()
                        }),
                    ];
                    col_stack = col_stack.push(
                        button(tile)
                            .width(Length::Fixed(tile_sz))
                            .height(Length::Fixed(tile_sz))
                            .padding(0)
                            .style(|_t, _s| button::Style {
                                background: None,
                                border: Border { radius: 14.0.into(), ..Border::default() },
                                ..button::Style::default()
                            })
                            .on_press(Message::PlayQueue(
                                app.home.speed_dial.clone(),
                                idx,
                                "スピードダイヤル".into(),
                            )),
                    );
                } else if idx == app.home.speed_dial.len() {
                    // Trailing 5-pip Random Shuffle Dice tile
                    col_stack = col_stack.push(
                        button(dice_widget(cs.primary_container, cs.on_primary_container, tile_sz))
                            .width(Length::Fixed(tile_sz))
                            .height(Length::Fixed(tile_sz))
                            .padding(0)
                            .style(|_t, _s| button::Style {
                                background: None,
                                border: Border { radius: 14.0.into(), ..Border::default() },
                                ..button::Style::default()
                            })
                            .on_press(Message::PlaySpeedDialRandom),
                    );
                } else {
                    col_stack = col_stack.push(Space::new().width(tile_sz).height(tile_sz));
                }
            }
            grid_cols = grid_cols.push(col_stack);
        }

        let sd_card = container(
            column![
                filter_bar,
                SmoothScroll::horizontal(container(grid_cols).padding(Padding::from([4, 2])))
                    .fade(card_bg, 14.0, 22.0),
            ]
            .spacing(14),
        )
        .width(Length::Fill)
        .padding(20)
        .style(move |_| container::Style {
            background: Some(Background::Color(card_bg)),
            border: Border { radius: 28.0.into(), ..Border::default() },
            ..container::Style::default()
        });
        page = page.push(sd_card);
    }

    // Home Shelves
    for (s_idx, sh) in app.home.shelves.iter().enumerate() {
        if sh.items.is_empty() {
            continue;
        }
        page = page.push(view_home_shelf(app, s_idx, sh, cs));
    }

    // Bottom clearance for always-visible 58px Floating Bottom Dock
    page = page.push(Space::new().height(92));

    SmoothScroll::vertical(
        container(page)
            .width(Length::Fill)
            .padding(Padding { top: 8.0, right: 28.0, bottom: 20.0, left: 28.0 }),
    )
    .fade(cs.surface, 24.0, 58.0)
    .bar_color(with_alpha(cs.on_surface, 0.24))
    .into()
}

fn view_home_shelf<'a>(
    app: &'a App,
    s_idx: usize,
    sh: &'a Shelf,
    cs: MaterialScheme,
) -> Element<'a, Message> {
    let season = detect_season_visual(&sh.title, cs.dark);
    let bg_mode = app.engine_state.prefs.home_category_bg;
    let shelf_bg = if let Some(sv) = &season {
        sv.bg_start
    } else {
        match bg_mode {
            1 => lerp_color(cs.surface_container, cs.primary_container, if cs.dark { 0.20 } else { 0.24 }),
            2 => cs.surface_low,
            _ => cs.surface,
        }
    };
    let use_box = season.is_some() || bg_mode != 0;

    let mut head_left = column![].spacing(2);
    if !sh.strapline.is_empty() {
        head_left = head_left.push(
            text(sh.strapline.as_str())
                .size(11.5)
                .font(FONT_SANS_BOLD)
                .color(season.as_ref().map(|s| s.accent).unwrap_or(cs.primary)),
        );
    }
    let mut title_row = row![
        text(sh.title.as_str()).size(20.0).font(FONT_SANS_BOLD).color(cs.on_surface),
    ]
    .spacing(10)
    .align_y(Alignment::Center);

    if let Some(sv) = &season {
        let acc = sv.accent;
        title_row = title_row.push(
            container(text(sv.tag).size(10.0).font(FONT_MONO).color(acc))
                .padding(Padding::from([3, 9]))
                .style(move |_| container::Style {
                    background: Some(Background::Color(with_alpha(acc, 0.16))),
                    border: Border { radius: 99.0.into(), ..Border::default() },
                    ..container::Style::default()
                }),
        );
    }
    head_left = head_left.push(title_row);

    let shelf_songs: Vec<Song> = sh.items.iter().filter_map(MediaItem::as_song).collect();

    let body: Element<'a, Message> = if (sh.is_song_list || sh.list_style) && !shelf_songs.is_empty() {
        // Responsive 1-3 Column Paginated Song Mixes + SwipeDeck Page Gesture + Pill Dots!
        let cols = if app.win_size.width >= 1080.0 {
            3usize
        } else if app.win_size.width >= 720.0 {
            2usize
        } else {
            1usize
        };
        let rows_per_col = 4usize;
        let per_page = cols * rows_per_col;
        let total_pages = shelf_songs.len().div_ceil(per_page).max(1);
        let cur_page = app.mix_pages.get(&s_idx).copied().unwrap_or(0).min(total_pages - 1);
        let start = cur_page * per_page;
        let end = (start + per_page).min(shelf_songs.len());

        let mut grid = row![].spacing(12).width(Length::Fill);
        for c in 0..cols {
            let mut col_v = column![].spacing(4).width(Length::Fill);
            for r in 0..rows_per_col {
                let idx = start + c * rows_per_col + r;
                if idx < end {
                    col_v = col_v.push(song_row(
                        app,
                        &shelf_songs[idx],
                        shelf_songs.clone(),
                        idx,
                        sh.title.clone(),
                        cs,
                        true,
                    ));
                }
            }
            grid = grid.push(col_v);
        }

        let swipeable_grid: Element<'a, Message> = if total_pages > 1 {
            SwipeDeck::new(grid, 0.0, 56.0, move |dir| {
                let next = if dir > 0 {
                    (cur_page + 1) % total_pages
                } else {
                    (cur_page + total_pages - 1) % total_pages
                };
                Message::SetMixPage(s_idx, next)
            })
            .into()
        } else {
            grid.into()
        };

        let mut head = row![head_left, Space::new().width(Length::Fill)].align_y(Alignment::Center);
        if total_pages > 1 {
            head = head.push(
                row![
                    icon_btn(
                        icons::BACK,
                        34.0,
                        17.0,
                        cs.surface_high,
                        cs.on_surface,
                        17.0,
                        Message::SetMixPage(s_idx, (cur_page + total_pages - 1) % total_pages),
                    ),
                    icon_btn(
                        icons::CHEVRON_RIGHT,
                        34.0,
                        18.0,
                        cs.surface_high,
                        cs.on_surface,
                        17.0,
                        Message::SetMixPage(s_idx, (cur_page + 1) % total_pages),
                    ),
                ]
                .spacing(6),
            );
        }

        let mut dots = row![].spacing(6).align_y(Alignment::Center);
        if total_pages > 1 {
            for p_i in 0..total_pages {
                let active = p_i == cur_page;
                dots = dots.push(
                    button(Space::new().width(if active { 22.0 } else { 7.0 }).height(7.0))
                        .padding(0)
                        .style(move |_t, _s| button::Style {
                            background: Some(Background::Color(if active {
                                cs.primary
                            } else {
                                with_alpha(cs.on_surface_variant, 0.34)
                            })),
                            border: Border { radius: 4.0.into(), ..Border::default() },
                            ..button::Style::default()
                        })
                        .on_press(Message::SetMixPage(s_idx, p_i)),
                );
            }
        }

        let mut block = column![head, swipeable_grid].spacing(12).width(Length::Fill);
        if total_pages > 1 {
            block = block.push(container(dots).width(Length::Fill).align_x(Alignment::Center));
        }
        block.into()
    } else {
        // Horizontal Material Carousel with Inertial Mouse Swipe
        let mut cards = row![].spacing(8).align_y(Alignment::Start);
        for item in &sh.items {
            cards = cards.push(media_card(app, item, shelf_songs.clone(), sh.title.clone(), cs));
        }
        column![
            head_left,
            SmoothScroll::horizontal(container(cards).padding(Padding::from([2, 2])))
                .fade(shelf_bg, 16.0, 24.0),
        ]
        .spacing(12)
        .width(Length::Fill)
        .into()
    };

    if use_box {
        let grad_bg = season.map(|sv| {
            Background::Gradient(Gradient::Linear(
                gradient::Linear::new(PI * 0.75).add_stop(0.0, sv.bg_start).add_stop(1.0, sv.bg_end),
            ))
        });
        container(body)
            .width(Length::Fill)
            .padding(20)
            .style(move |_| container::Style {
                background: Some(grad_bg.unwrap_or(Background::Color(shelf_bg))),
                border: Border { radius: 28.0.into(), ..Border::default() },
                ..container::Style::default()
            })
            .into()
    } else {
        body
    }
}

// ============================================================================
// 2) Browse Screen (Album / Playlist / Artist Detail w/ 290px Blurred Hero)
// ============================================================================

pub fn view_browse<'a>(app: &'a App) -> Element<'a, Message> {
    let cs = app.active_core_scheme();
    let Some(b) = app.browse.as_ref() else {
        return container(
            column![
                icon_btn(icons::BACK, 40.0, 20.0, cs.surface_high, cs.on_surface, 20.0, Message::CloseBrowse),
                Space::new().height(24),
                text("読み込み中…").size(16).color(cs.on_surface_variant),
            ]
            .padding(28),
        )
        .width(Length::Fill)
        .height(Length::Fill)
        .into();
    };

    let bg_img: Element<'a, Message> = if let Some(h) = app.art_blurred_cache.get(&b.thumb).or_else(|| app.art_cache.get(&b.thumb)) {
        image(h.clone()).width(Length::Fill).height(Length::Fixed(290.0)).content_fit(ContentFit::Cover).into()
    } else {
        container(Space::new().width(Length::Fill).height(290))
            .style(move |_| container::Style {
                background: Some(Background::Color(lerp_color(cs.surface, cs.primary_container, 0.28))),
                ..container::Style::default()
            })
            .into()
    };

    let scrim = gradient::Linear::new(PI)
        .add_stop(0.0, with_alpha(cs.surface, 0.28))
        .add_stop(0.65, with_alpha(cs.surface, 0.78))
        .add_stop(1.0, cs.surface);

    let mut action_row = row![].spacing(10).align_y(Alignment::Center);
    if !b.songs.is_empty() {
        action_row = action_row.push(pill_btn(
            "再生".into(),
            Some(icons::PLAY),
            true,
            false,
            cs,
            Message::PlayQueue(b.songs.clone(), 0, b.title.clone()),
        ));
        action_row = action_row.push(pill_btn(
            "シャッフル".into(),
            Some(icons::SHUFFLE),
            false,
            true,
            cs,
            Message::PlayQueueShuffled(b.songs.clone(), b.title.clone()),
        ));
    }

    let hero_fg = column![
        icon_btn(icons::BACK, 40.0, 20.0, with_alpha(cs.surface_high, 0.85), cs.on_surface, 20.0, Message::CloseBrowse),
        Space::new().height(16),
        row![
            art_thumb(app, &b.thumb, 168.0, if b.is_artist { 84.0 } else { 24.0 }, cs),
            column![
                text(b.title.as_str()).size(28.0).font(FONT_SANS_BOLD).color(cs.on_surface),
                if !b.subtitle.is_empty() {
                    text(b.subtitle.as_str()).size(14.0).color(cs.on_surface_variant)
                } else {
                    text("").size(1.0)
                },
                if !b.second_subtitle.is_empty() {
                    text(b.second_subtitle.as_str()).size(12.5).color(cs.on_surface_variant)
                } else {
                    text("").size(1.0)
                },
                Space::new().height(8),
                action_row,
            ]
            .spacing(5)
            .width(Length::Fill),
        ]
        .spacing(22)
        .align_y(Alignment::End),
    ]
    .padding(Padding { top: 12.0, right: 28.0, bottom: 20.0, left: 28.0 });

    let hero = stack![
        bg_img,
        container(Space::new().width(Length::Fill).height(290)).style(move |_| container::Style {
            background: Some(Background::Gradient(Gradient::Linear(scrim))),
            ..container::Style::default()
        }),
        hero_fg,
    ];

    let mut content = column![hero].spacing(16).width(Length::Fill);
    let mut body_col = column![].spacing(10).width(Length::Fill);

    if !b.description.is_empty() {
        body_col = body_col.push(
            container(text(b.description.as_str()).size(13.0).color(cs.on_surface_variant))
                .width(Length::Fill)
                .padding(16)
                .style(move |_| container::Style {
                    background: Some(Background::Color(cs.surface_container)),
                    border: Border { radius: 20.0.into(), ..Border::default() },
                    ..container::Style::default()
                }),
        );
    }

    for (idx, s) in b.songs.iter().enumerate() {
        body_col = body_col.push(song_row(app, s, b.songs.clone(), idx, b.title.clone(), cs, false));
    }

    for sh in &b.shelves {
        if sh.items.is_empty() {
            continue;
        }
        let s_songs: Vec<Song> = sh.items.iter().filter_map(MediaItem::as_song).collect();
        let mut cards = row![].spacing(8);
        for item in &sh.items {
            cards = cards.push(media_card(app, item, s_songs.clone(), sh.title.clone(), cs));
        }
        body_col = body_col.push(Space::new().height(8));
        body_col = body_col.push(text(sh.title.as_str()).size(19.0).font(FONT_SANS_BOLD).color(cs.on_surface));
        body_col = body_col.push(SmoothScroll::horizontal(cards).fade(cs.surface, 16.0, 24.0));
    }

    body_col = body_col.push(Space::new().height(92));
    content = content.push(
        container(body_col).padding(Padding { top: 0.0, right: 28.0, bottom: 20.0, left: 28.0 }),
    );

    SmoothScroll::vertical(content)
        .fade(cs.surface, 20.0, 58.0)
        .bar_color(with_alpha(cs.on_surface, 0.24))
        .into()
}

// ============================================================================
// 3) Search Screen (52px Pill Bar + Autocomplete + 3-Col Mood Cards + Results)
// ============================================================================

pub fn view_search<'a>(app: &'a App) -> Element<'a, Message> {
    let cs = app.active_core_scheme();
    let prefs = &app.engine_state.prefs;
    let blur = prefs.blur;

    let input = text_input("曲・アーティスト・アルバムを検索…", &app.search_query)
        .on_input(Message::SearchInputChanged)
        .on_submit(Message::SubmitSearch(app.search_query.clone()))
        .size(15.0)
        .font(FONT_SANS)
        .padding(Padding::from([12, 6]))
        .style(move |_t, _s| text_input::Style {
            background: Background::Color(Color::TRANSPARENT),
            border: Border::default(),
            icon: cs.on_surface_variant,
            placeholder: cs.on_surface_variant,
            value: cs.on_surface,
            selection: with_alpha(cs.primary, 0.35),
        });

    let mut bar_row = row![
        icon_svg(icons::SEARCH, 21.0, cs.primary),
        input,
    ]
    .spacing(10)
    .align_y(Alignment::Center);

    if !app.search_query.is_empty() {
        bar_row = bar_row.push(icon_btn(
            icons::CLOSE,
            34.0,
            18.0,
            Color::TRANSPARENT,
            cs.on_surface_variant,
            17.0,
            Message::ClearSearch,
        ));
    }

    let search_bar = container(bar_row)
        .width(Length::Fill)
        .height(Length::Fixed(52.0))
        .padding(Padding::from([0, 18]))
        .align_y(Alignment::Center)
        .style(move |_| container::Style {
            background: Some(frosted_bg(cs.surface_high, cs.dark, blur)),
            border: Border { radius: 26.0.into(), ..Border::default() },
            ..container::Style::default()
        });

    let mut page = column![
        text("検索").size(28.0).font(FONT_SANS_BOLD).color(cs.on_surface),
        search_bar,
    ]
    .spacing(14)
    .width(Length::Fill);

    // Live Autocomplete Dropdown
    if !app.search_suggestions.is_empty() && app.search_submitted_query != app.search_query {
        let mut sug_col = column![].spacing(2);
        for sug in app.search_suggestions.iter().take(6) {
            let s_clone = sug.clone();
            sug_col = sug_col.push(
                button(
                    row![
                        icon_svg(icons::SEARCH, 16.0, cs.on_surface_variant),
                        text(sug.as_str()).size(14.0).color(cs.on_surface),
                    ]
                    .spacing(10)
                    .align_y(Alignment::Center),
                )
                .width(Length::Fill)
                .padding(Padding::from([9, 14]))
                .style(move |_t, st| button::Style {
                    background: if matches!(st, button::Status::Hovered) {
                        Some(Background::Color(with_alpha(cs.on_surface, 0.07)))
                    } else {
                        None
                    },
                    text_color: cs.on_surface,
                    border: Border { radius: 14.0.into(), ..Border::default() },
                    ..button::Style::default()
                })
                .on_press(Message::SubmitSearch(s_clone)),
            );
        }
        page = page.push(
            container(sug_col)
                .width(Length::Fill)
                .padding(8)
                .style(move |_| container::Style {
                    background: Some(Background::Color(cs.surface_container)),
                    border: Border { radius: 22.0.into(), ..Border::default() },
                    ..container::Style::default()
                }),
        );
    }

    // Source Filter Pills
    let mut filter_row = row![
        filter_pill("すべて".into(), app.search_filter == 0, cs, blur, Message::SetSearchFilter(0)),
        filter_pill("YT Music".into(), app.search_filter == 1, cs, blur, Message::SetSearchFilter(1)),
        filter_pill("SoundCloud".into(), app.search_filter == 2, cs, blur, Message::SetSearchFilter(2)),
    ]
    .spacing(8);
    if prefs.local_media_enabled {
        filter_row = filter_row.push(filter_pill(
            "ローカル".into(),
            app.search_filter == 3,
            cs,
            blur,
            Message::SetSearchFilter(3),
        ));
    }
    page = page.push(filter_row);

    let has_results = !app.search_data.shelves.is_empty() || !app.search_data.items.is_empty();
    if app.search_loading {
        page = page.push(
            container(text("検索中…").size(14.5).color(cs.on_surface_variant))
                .width(Length::Fill)
                .padding(Padding::from([44, 0]))
                .align_x(Alignment::Center),
        );
    } else if !has_results {
        // Recent Searches
        if !app.recent_searches.is_empty() {
            let mut rec_row = row![].spacing(8);
            for r in &app.recent_searches {
                rec_row = rec_row.push(filter_pill(
                    r.clone(),
                    false,
                    cs,
                    blur,
                    Message::SubmitSearch(r.clone()),
                ));
            }
            page = page.push(
                column![
                    row![
                        text("最近の検索").size(16.0).font(FONT_SANS_BOLD).color(cs.on_surface),
                        Space::new().width(Length::Fill),
                        pill_btn("クリア".into(), None, false, false, cs, Message::ClearRecentSearches),
                    ]
                    .align_y(Alignment::Center),
                    SmoothScroll::horizontal(rec_row).fade(cs.surface, 12.0, 18.0),
                ]
                .spacing(10),
            );
        }

        // 3-Column Material Mood & Genre Cards (Mobile Search Parity)
        page = page.push(text("ムードとジャンル").size(18.0).font(FONT_SANS_BOLD).color(cs.on_surface));
        let cols = if app.win_size.width >= 960.0 { 3usize } else if app.win_size.width >= 640.0 { 2usize } else { 1usize };
        let mut mood_grid = column![].spacing(10).width(Length::Fill);
        for chunk in SEARCH_MOODS.chunks(cols) {
            let mut r = row![].spacing(10).width(Length::Fill);
            for &(label, query, hex) in chunk {
                let stripe = Color::from_rgb8(((hex >> 16) & 0xFF) as u8, ((hex >> 8) & 0xFF) as u8, (hex & 0xFF) as u8);
                let q_str = query.to_string();
                let card = row![
                    container(Space::new().width(6).height(Length::Fill)).style(move |_| container::Style {
                        background: Some(Background::Color(stripe)),
                        border: Border { radius: 4.0.into(), ..Border::default() },
                        ..container::Style::default()
                    }),
                    text(label).size(15.0).font(FONT_SANS_BOLD).color(cs.on_surface),
                ]
                .spacing(14)
                .align_y(Alignment::Center)
                .height(Length::Fixed(58.0));

                r = r.push(
                    button(card)
                        .width(Length::Fill)
                        .padding(Padding::from([0, 12]))
                        .style(move |_t, st| button::Style {
                            background: Some(Background::Color(if matches!(st, button::Status::Hovered) {
                                cs.surface_high
                            } else {
                                cs.surface_container
                            })),
                            text_color: cs.on_surface,
                            border: Border { radius: 18.0.into(), ..Border::default() },
                            ..button::Style::default()
                        })
                        .on_press(Message::SubmitSearch(q_str)),
                );
            }
            for _ in chunk.len()..cols {
                r = r.push(Space::new().width(Length::Fill));
            }
            mood_grid = mood_grid.push(r);
        }
        page = page.push(mood_grid);
    } else {
        // Grouped Search Shelves filtered by source
        let match_song = |s: &Song| -> bool {
            match app.search_filter {
                1 => !s.is_soundcloud() && !s.is_local(),
                2 => s.is_soundcloud(),
                3 => s.is_local(),
                _ => true,
            }
        };

        for sh in &app.search_data.shelves {
            let filtered_items: Vec<&MediaItem> = sh
                .items
                .iter()
                .filter(|it| match it.as_song() {
                    Some(s) => match_song(&s),
                    None => app.search_filter == 0 || app.search_filter == 1,
                })
                .collect();
            if filtered_items.is_empty() {
                continue;
            }
            page = page.push(text(sh.title.as_str()).size(18.0).font(FONT_SANS_BOLD).color(cs.on_surface));
            let s_songs: Vec<Song> = filtered_items.iter().filter_map(|it| it.as_song()).collect();
            if sh.is_song_list || sh.list_style {
                let mut list = column![].spacing(4);
                for (i, s) in s_songs.iter().enumerate() {
                    list = list.push(song_row(app, s, s_songs.clone(), i, sh.title.clone(), cs, false));
                }
                page = page.push(list);
            } else {
                let mut cards = row![].spacing(8);
                for it in filtered_items {
                    cards = cards.push(media_card(app, it, s_songs.clone(), sh.title.clone(), cs));
                }
                page = page.push(SmoothScroll::horizontal(cards).fade(cs.surface, 16.0, 24.0));
            }
        }

        if !app.search_data.items.is_empty() {
            let direct_songs: Vec<Song> = app
                .search_data
                .items
                .iter()
                .filter_map(MediaItem::as_song)
                .filter(match_song)
                .collect();
            if !direct_songs.is_empty() {
                page = page.push(text("検索結果").size(18.0).font(FONT_SANS_BOLD).color(cs.on_surface));
                let mut list = column![].spacing(4);
                for (i, s) in direct_songs.iter().enumerate() {
                    list = list.push(song_row(app, s, direct_songs.clone(), i, "検索結果".into(), cs, false));
                }
                page = page.push(list);
            }
        }
    }

    page = page.push(Space::new().height(92));

    SmoothScroll::vertical(
        container(page)
            .width(Length::Fill)
            .padding(Padding { top: 8.0, right: 28.0, bottom: 20.0, left: 28.0 }),
    )
    .fade(cs.surface, 24.0, 58.0)
    .bar_color(with_alpha(cs.on_surface, 0.24))
    .into()
}

// ============================================================================
// 4) Library Screen (`LiquidTabPill` Sub-Tabs + Directional Slide + Local Gating)
// ============================================================================

pub fn view_library<'a>(app: &'a App) -> Element<'a, Message> {
    let cs = app.active_core_scheme();
    let local_on = app.engine_state.prefs.local_media_enabled;

    let mut subtabs: Vec<(LibraryTab, &'static str)> = vec![
        (LibraryTab::Ytm, "YT Music"),
        (LibraryTab::SoundCloud, "SoundCloud"),
    ];
    if local_on {
        subtabs.push((LibraryTab::Local, "ローカル音楽"));
    }
    subtabs.push((LibraryTab::History, "再生履歴"));
    subtabs.push((LibraryTab::Setlists, "セットリスト"));

    let active_tab = if !local_on && app.library_tab == LibraryTab::Local {
        LibraryTab::Ytm
    } else {
        app.library_tab
    };
    let sel_idx = subtabs.iter().position(|(t, _)| *t == active_tab).unwrap_or(0);
    let slot_w = 114.0_f32;

    let mut rail_row = row![].spacing(0).align_y(Alignment::Center);
    for (idx, (t, lbl)) in subtabs.iter().enumerate() {
        let active = idx == sel_idx;
        let fg = if active { cs.on_secondary_container } else { cs.on_surface_variant };
        rail_row = rail_row.push(
            button(
                container(text(*lbl).size(13.0).font(if active { FONT_SANS_BOLD } else { FONT_SANS }).color(fg))
                    .width(Length::Fill)
                    .height(Length::Fill)
                    .align_x(Alignment::Center)
                    .align_y(Alignment::Center),
            )
            .width(Length::Fixed(slot_w))
            .height(Length::Fixed(38.0))
            .padding(0)
            .style(|_t, _s| button::Style { background: None, ..button::Style::default() })
            .on_press(Message::SelectLibraryTab(*t)),
        );
    }

    let subtab_pill = container(LiquidTabPill::new(
        container(rail_row).height(Length::Fixed(48.0)).padding(Padding::from([0, 6])).align_y(Alignment::Center),
        Some(sel_idx),
        slot_w,
        6.0,
        36.0,
        cs.secondary_container,
        18.0,
    ))
    .height(Length::Fixed(48.0))
    .style(move |_| container::Style {
        background: Some(Background::Color(cs.surface_container)),
        border: Border { radius: 24.0.into(), ..Border::default() },
        ..container::Style::default()
    });

    let header = column![
        row![
            text("ライブラリ").size(28.0).font(FONT_SANS_BOLD).color(cs.on_surface),
            Space::new().width(Length::Fill),
            icon_btn(icons::REFRESH, 40.0, 20.0, cs.surface_high, cs.on_surface, 20.0, Message::RefreshLibrary),
        ]
        .align_y(Alignment::Center),
        SmoothScroll::horizontal(subtab_pill).fade(cs.surface, 12.0, 16.0),
    ]
    .spacing(12);

    let mut body = column![].spacing(14).width(Length::Fill);
    match active_tab {
        LibraryTab::Ytm => {
            if !app.engine_state.auth.ytm_logged_in {
                body = body.push(empty_hint(
                    icons::ACCOUNT,
                    "YouTube Music にログインすると、プレイリストや高評価した曲が表示されます。",
                    cs,
                ));
            } else {
                if !app.library.ytm_playlists.is_empty() {
                    body = body.push(text("プレイリスト").size(18.0).font(FONT_SANS_BOLD).color(cs.on_surface));
                    let mut cards = row![].spacing(8);
                    for pl in &app.library.ytm_playlists {
                        cards = cards.push(media_card(app, pl, Vec::new(), pl.display_title().into(), cs));
                    }
                    body = body.push(SmoothScroll::horizontal(cards).fade(cs.surface, 16.0, 22.0));
                }
                if !app.library.ytm_liked.is_empty() {
                    body = body.push(row![
                        text("高く評価した音楽").size(18.0).font(FONT_SANS_BOLD).color(cs.on_surface),
                        Space::new().width(Length::Fill),
                        pill_btn("すべて再生".into(), Some(icons::PLAY), true, false, cs, Message::PlayQueue(app.library.ytm_liked.clone(), 0, "高く評価した音楽".into())),
                    ].align_y(Alignment::Center));
                    for (i, s) in app.library.ytm_liked.iter().enumerate() {
                        body = body.push(song_row(app, s, app.library.ytm_liked.clone(), i, "高く評価した音楽".into(), cs, false));
                    }
                }
                if app.library.ytm_playlists.is_empty() && app.library.ytm_liked.is_empty() {
                    body = body.push(empty_hint(icons::LIBRARY, "ライブラリが空か、読み込み中です。", cs));
                }
            }
        }
        LibraryTab::SoundCloud => {
            if !app.engine_state.auth.sc_logged_in {
                body = body.push(empty_hint(
                    icons::CLOUD,
                    "SoundCloud に連携すると、いいねしたトラックがここに同期されます。",
                    cs,
                ));
            } else if app.library.sc_liked.is_empty() {
                body = body.push(empty_hint(icons::CLOUD, "SoundCloud のいいねトラックがありません。", cs));
            } else {
                body = body.push(row![
                    text("SoundCloud いいね").size(18.0).font(FONT_SANS_BOLD).color(cs.on_surface),
                    Space::new().width(Length::Fill),
                    pill_btn("すべて再生".into(), Some(icons::PLAY), true, false, cs, Message::PlayQueue(app.library.sc_liked.clone(), 0, "SoundCloud".into())),
                ].align_y(Alignment::Center));
                for (i, s) in app.library.sc_liked.iter().enumerate() {
                    body = body.push(song_row(app, s, app.library.sc_liked.clone(), i, "SoundCloud".into(), cs, false));
                }
            }
        }
        LibraryTab::Local => {
            body = body.push(row![
                pill_btn("フォルダを追加".into(), Some(icons::FOLDER), true, false, cs, Message::PickLocalFolder),
                pill_btn("音声ファイルを開く".into(), Some(icons::NOTE), false, true, cs, Message::PickLocalAudioFile),
            ].spacing(10));
            if app.library.local_songs.is_empty() {
                body = body.push(empty_hint(icons::FOLDER, "監視フォルダを追加すると、FLAC / MP3 / WAV / OGG が表示されます。", cs));
            } else {
                for (i, s) in app.library.local_songs.iter().enumerate() {
                    body = body.push(song_row(app, s, app.library.local_songs.clone(), i, "ローカル音楽".into(), cs, false));
                }
            }
        }
        LibraryTab::History => {
            if app.library.history.is_empty() {
                body = body.push(empty_hint(icons::HISTORY, "まだ再生履歴がありません。", cs));
            } else {
                for (i, s) in app.library.history.iter().enumerate() {
                    body = body.push(song_row(app, s, app.library.history.clone(), i, "再生履歴".into(), cs, false));
                }
            }
        }
        LibraryTab::Setlists => {
            let new_input = text_input("新しいセットリスト名…", &app.new_setlist_name)
                .on_input(Message::NewSetlistNameChanged)
                .on_submit(Message::CreateSetlist)
                .size(14.0)
                .padding(Padding::from([10, 14]))
                .style(move |_t, _s| text_input::Style {
                    background: Background::Color(cs.surface_high),
                    border: Border { radius: 22.0.into(), ..Border::default() },
                    icon: cs.on_surface_variant,
                    placeholder: cs.on_surface_variant,
                    value: cs.on_surface,
                    selection: with_alpha(cs.primary, 0.35),
                });
            body = body.push(row![
                new_input,
                pill_btn("作成".into(), Some(icons::ADD), true, false, cs, Message::CreateSetlist),
            ].spacing(10).align_y(Alignment::Center));

            if app.library.setlists.is_empty() {
                body = body.push(empty_hint(icons::QUEUE, "セットリストはまだありません。", cs));
            } else {
                for sl in &app.library.setlists {
                    let card = container(
                        row![
                            container(icon_svg(icons::QUEUE, 22.0, cs.on_primary_container))
                                .width(Length::Fixed(48.0))
                                .height(Length::Fixed(48.0))
                                .align_x(Alignment::Center)
                                .align_y(Alignment::Center)
                                .style(move |_| container::Style {
                                    background: Some(Background::Color(cs.primary_container)),
                                    border: Border { radius: 14.0.into(), ..Border::default() },
                                    ..container::Style::default()
                                }),
                            column![
                                text(sl.name.as_str()).size(15.5).font(FONT_SANS_BOLD).color(cs.on_surface),
                                text(format!("{} 曲", sl.count)).size(12.5).color(cs.on_surface_variant),
                            ]
                            .spacing(2)
                            .width(Length::Fill),
                            pill_btn("再生".into(), Some(icons::PLAY), true, false, cs, Message::PlaySetlist(sl.id.clone())),
                            icon_btn(icons::DELETE, 36.0, 18.0, Color::TRANSPARENT, cs.error, 18.0, Message::DeleteSetlist(sl.id.clone())),
                        ]
                        .spacing(12)
                        .align_y(Alignment::Center),
                    )
                    .width(Length::Fill)
                    .padding(14)
                    .style(move |_| container::Style {
                        background: Some(Background::Color(cs.surface_container)),
                        border: Border { radius: 22.0.into(), ..Border::default() },
                        ..container::Style::default()
                    });
                    body = body.push(card);
                }
            }
        }
    }

    body = body.push(Space::new().height(92));

    let page = column![
        header,
        MotionBox::new(body).offset(app.lib_slide_spring.value, 0.0).size(Length::Fill, Length::Shrink),
    ]
    .spacing(16)
    .width(Length::Fill);

    SmoothScroll::vertical(
        container(page)
            .width(Length::Fill)
            .padding(Padding { top: 8.0, right: 28.0, bottom: 20.0, left: 28.0 }),
    )
    .fade(cs.surface, 24.0, 58.0)
    .bar_color(with_alpha(cs.on_surface, 0.24))
    .into()
}

fn empty_hint<'a>(ic: &str, msg: &'static str, cs: MaterialScheme) -> Element<'a, Message> {
    container(
        column![
            icon_svg(ic, 34.0, with_alpha(cs.on_surface_variant, 0.7)),
            text(msg).size(14.0).color(cs.on_surface_variant),
        ]
        .spacing(10)
        .align_x(Alignment::Center),
    )
    .width(Length::Fill)
    .padding(Padding::from([48, 24]))
    .align_x(Alignment::Center)
    .style(move |_| container::Style {
        background: Some(Background::Color(cs.surface_container)),
        border: Border { radius: 24.0.into(), ..Border::default() },
        ..container::Style::default()
    })
    .into()
}
