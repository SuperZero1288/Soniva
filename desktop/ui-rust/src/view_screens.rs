//! Home (Moods, 64-slot Speed Dial + Dice, Multi-Column Song Mixes, Shelves, Browse drill-down),
//! Search (zero-outline native IME bar + live suggestions), Library (YTM / SoundCloud / Local gated by pref / Setlists),
//! and Settings (Mobile categories + Dual Live Preview + PC 10-Band Graphic EQ Studio + Inline Dropdown Accounts + About/Links/SUPERNOVA).

use crate::model::{MediaItem, Song, fmt_time_ms};
use crate::render_fx::{
    DualPreviewCanvas, GraphicEqCanvas, dual_preview_widget, eq_widget,
};
use crate::theme::{
    FONT_MONO, FONT_SANS, FONT_SANS_BOLD, UiScheme, argb_to_color, icons, lerp_color,
    with_alpha,
};
use crate::view_chrome::{icon_btn, icon_svg, pill_btn};
use crate::{App, LibraryTab, Message, SettingsCat};
use iced::widget::{
    Space, button, column, container, image, mouse_area, row, scrollable, svg, text,
    text_input,
};
use iced::{Alignment, Background, Border, Color, ContentFit, Element, Length, Padding, Shadow};

const SEED_PALETTE: [i32; 10] = [
    0xFF6750A4_u32 as i32,
    0xFF007AFF_u32 as i32,
    0xFFFA2D48_u32 as i32,
    0xFF3F51B5_u32 as i32,
    0xFF00639B_u32 as i32,
    0xFF006A60_u32 as i32,
    0xFF386A20_u32 as i32,
    0xFF8C5000_u32 as i32,
    0xFFC2185B_u32 as i32,
    0xFF5F6368_u32 as i32,
];

fn thumb_box<'a>(app: &'a App, url: &str, sz: f32, rad: f32, cs: UiScheme) -> Element<'a, Message> {
    if let Some(h) = app.art_cache.get(url) {
        container(image(h.clone()).width(sz).height(sz).content_fit(ContentFit::Cover))
            .width(Length::Fixed(sz))
            .height(Length::Fixed(sz))
            .clip(true)
            .style(move |_| container::Style {
                border: Border { radius: rad.into(), ..Border::default() },
                ..container::Style::default()
            })
            .into()
    } else {
        container(icon_svg(icons::NOTE, sz * 0.36, with_alpha(cs.on_surface_variant, 0.55)))
            .width(Length::Fixed(sz))
            .height(Length::Fixed(sz))
            .align_x(Alignment::Center)
            .align_y(Alignment::Center)
            .style(move |_| container::Style {
                background: Some(Background::Color(cs.surface_highest)),
                border: Border { radius: rad.into(), ..Border::default() },
                ..container::Style::default()
            })
            .into()
    }
}

fn song_row<'a>(app: &'a App, song: &Song, queue: Vec<Song>, idx: usize, title: String, cs: UiScheme) -> Element<'a, Message> {
    let is_cur = app.engine_state.current.as_ref().map(|c| c.v == song.v).unwrap_or(false);
    let bg = if is_cur { with_alpha(cs.primary_container, 0.62) } else { Color::TRANSPARENT };
    let fg = if is_cur { cs.on_primary_container } else { cs.on_surface };
    button(
        row![
            thumb_box(app, &song.th, 46.0, 10.0, cs),
            column![
                text(song.t.clone()).size(14).font(if is_cur { FONT_SANS_BOLD } else { FONT_SANS }).color(fg).wrapping(text::Wrapping::None),
                text(song.display_artist()).size(12).font(FONT_SANS).color(cs.on_surface_variant).wrapping(text::Wrapping::None),
            ]
            .spacing(2)
            .width(Length::Fill)
            .clip(true),
            if app.engine_state.prefs.show_source_chip && !song.source_chip.is_empty() {
                Element::from(
                    container(text(song.source_chip.clone()).size(10.5).font(FONT_MONO).color(cs.on_surface_variant))
                        .padding(Padding::from([2, 7]))
                        .style(move |_| container::Style {
                            background: Some(Background::Color(cs.surface_high)),
                            border: Border { radius: 99.0.into(), ..Border::default() },
                            ..container::Style::default()
                        }),
                )
            } else {
                Space::new().width(0).into()
            },
            text(if song.d > 0 { fmt_time_ms(song.d as i64 * 1000) } else { String::new() })
                .size(11.5)
                .font(FONT_MONO)
                .color(cs.on_surface_variant),
        ]
        .spacing(12)
        .align_y(Alignment::Center),
    )
    .width(Length::Fill)
    .padding(Padding::from([7, 10]))
    .style(move |_t, status| button::Style {
        background: Some(Background::Color(if matches!(status, button::Status::Hovered) {
            if is_cur { lerp_color(bg, Color::WHITE, 0.05) } else { with_alpha(cs.surface_high, 0.72) }
        } else { bg })),
        text_color: fg,
        border: Border { radius: 13.0.into(), ..Border::default() },
        shadow: Shadow::default(),
        snap: true,
    })
    .on_press(Message::PlayQueue(queue, idx, title))
    .into()
}

fn media_card<'a>(app: &'a App, item: &MediaItem, shelf_songs: Vec<Song>, shelf_title: String, cs: UiScheme) -> Element<'a, Message> {
    let rad = app.active_app_weights().card_radius().min(18.0);
    let msg = if let Some(s) = item.as_song() {
        let idx = shelf_songs.iter().position(|x| x.v == s.v).unwrap_or(0);
        if shelf_songs.len() <= 1 && !s.is_local() {
            Message::PlayRadio(s, shelf_title)
        } else {
            Message::PlayQueue(shelf_songs, idx, shelf_title)
        }
    } else {
        Message::OpenBrowse {
            id: item.browse_id.clone(),
            params: item.params.clone(),
            title: item.display_title().to_string(),
            thumb: item.display_thumb().to_string(),
        }
    };
    button(
        column![
            thumb_box(app, item.display_thumb(), 148.0, rad, cs),
            text(item.display_title().to_string()).size(13).font(FONT_SANS_BOLD).color(cs.on_surface).wrapping(text::Wrapping::None),
            text(item.display_subtitle().to_string()).size(11.5).font(FONT_SANS).color(cs.on_surface_variant).wrapping(text::Wrapping::None),
        ]
        .spacing(5)
        .width(Length::Fixed(148.0))
        .clip(true),
    )
    .padding(8)
    .style(move |_t, status| button::Style {
        background: Some(Background::Color(if matches!(status, button::Status::Hovered) {
            with_alpha(cs.surface_high, 0.72)
        } else {
            Color::TRANSPARENT
        })),
        text_color: cs.on_surface,
        border: Border { radius: (rad + 4.0).into(), ..Border::default() },
        shadow: Shadow::default(),
        snap: true,
    })
    .on_press(msg)
    .into()
}

// ============================================================================
// 1) HOME SCREEN
// ============================================================================

pub fn view_home<'a>(app: &'a App) -> Element<'a, Message> {
    let cs = app.active_core_scheme();
    let tw = app.active_app_weights();
    let p = &app.engine_state.prefs;
    let greeting = if app.engine_state.auth.ytm_logged_in && !app.engine_state.auth.ytm_name.is_empty() {
        app.engine_state.auth.ytm_name.clone()
    } else {
        "Soniva".into()
    };

    let mut page = column![
        row![
            column![
                text("こんにちは").size(13).font(FONT_SANS).color(cs.on_surface_variant),
                text(greeting).size(30).font(tw.head_font()).color(cs.on_surface),
            ].spacing(2).width(Length::Fill),
            icon_btn(icons::REFRESH, 40.0, 20.0, with_alpha(cs.surface_high, 0.6), cs.on_surface, 20.0, None, Message::RefreshHome),
        ].align_y(Alignment::Center),
    ]
    .spacing(18)
    .padding(Padding { top: 52.0, right: 32.0, bottom: 108.0, left: 32.0 });

    // Mood chips row
    if !app.home_data.chips.is_empty() {
        let mut mood_row = row![].spacing(8);
        for chip in &app.home_data.chips {
            let sel = app.active_mood.as_deref() == Some(chip.params.as_str()) && !chip.params.is_empty();
            mood_row = mood_row.push(pill_btn(
                chip.title.clone(),
                None,
                if sel { cs.primary } else { cs.surface_high },
                if sel { cs.on_primary } else { cs.on_surface },
                99.0,
                if tw.everything > 0.5 { Some(cs.outline_variant) } else { None },
                Message::SelectMood(if sel { None } else { Some(chip.params.clone()) }),
            ));
        }
        page = page.push(scrollable(mood_row).direction(scrollable::Direction::Horizontal(scrollable::Scrollbar::hidden())));
    }

    // Speed Dial (up to 63 tracks + Dice random tile, 1..4 vertical rows expanding naturally!)
    if !app.home_data.speed_dial.is_empty() {
        let rows_n = p.speed_dial_rows.clamp(1, 4) as usize;
        let mask = p.speed_dial_mask;
        let yt_on = (mask & 1) != 0;
        let sc_on = (mask & 2) != 0;
        let sd_header = row![
            text("スピードダイヤル").size(20).font(tw.head_font()).color(if tw.material > 0.5 { cs.primary } else { cs.on_surface }).width(Length::Fill),
            pill_btn(
                "YT(M)".into(), None,
                if yt_on { cs.primary } else { cs.surface_high },
                if yt_on { cs.on_primary } else { cs.on_surface_variant },
                99.0, None, Message::SetPrefInt("speed_dial_mask", if yt_on { (mask & !1).max(2) } else { mask | 1 }),
            ),
            pill_btn(
                "SC".into(), None,
                if sc_on { cs.primary } else { cs.surface_high },
                if sc_on { cs.on_primary } else { cs.on_surface_variant },
                99.0, None, Message::SetPrefInt("speed_dial_mask", if sc_on { (mask & !2).max(1) } else { mask | 2 }),
            ),
        ]
        .spacing(6)
        .align_y(Alignment::Center);

        let all_sd = app.home_data.speed_dial.clone();
        let total_slots = all_sd.len() + 1; // +1 for Dice tile
        let cols_n = (total_slots + rows_n - 1) / rows_n;
        let tile_sz = 112.0;
        let mut grid_cols = row![].spacing(10);
        for c in 0..cols_n {
            let mut col_stack = column![].spacing(10);
            for r in 0..rows_n {
                let idx = c * rows_n + r;
                if idx < all_sd.len() {
                    let s = &all_sd[idx];
                    let is_cur = app.engine_state.current.as_ref().map(|x| x.v == s.v).unwrap_or(false);
                    let q = all_sd.clone();
                    col_stack = col_stack.push(
                        button(
                            column![
                                thumb_box(app, &s.th, tile_sz, 12.0, cs),
                                text(s.t.clone()).size(11.5).font(FONT_SANS_BOLD).color(if is_cur { cs.primary } else { cs.on_surface }).wrapping(text::Wrapping::None),
                            ]
                            .spacing(4)
                            .width(Length::Fixed(tile_sz))
                            .clip(true),
                        )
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
                } else if idx == all_sd.len() {
                    // Dice random play tile
                    col_stack = col_stack.push(
                        button(
                            container(
                                column![
                                    icon_svg(icons::SHUFFLE, 28.0, cs.on_primary_container),
                                    text("ランダム").size(11.5).font(FONT_SANS_BOLD).color(cs.on_primary_container),
                                ]
                                .spacing(6)
                                .align_x(Alignment::Center),
                            )
                            .width(Length::Fixed(tile_sz))
                            .height(Length::Fixed(tile_sz))
                            .align_x(Alignment::Center)
                            .align_y(Alignment::Center)
                            .style(move |_| container::Style {
                                background: Some(Background::Color(cs.primary_container)),
                                border: Border { radius: 12.0.into(), ..Border::default() },
                                ..container::Style::default()
                            }),
                        )
                        .padding(0)
                        .style(move |_t, _| button::Style {
                            background: None,
                            text_color: cs.on_primary_container,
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

        let cat_bg = match p.home_category_bg {
            1 => Some(with_alpha(cs.primary_container, 0.24)),
            2 => Some(with_alpha(cs.surface_container, 0.85)),
            _ => None,
        };
        let sd_section = container(
            column![
                sd_header,
                scrollable(grid_cols).direction(scrollable::Direction::Horizontal(scrollable::Scrollbar::hidden())),
            ]
            .spacing(12),
        )
        .padding(if cat_bg.is_some() { 16 } else { 0 })
        .style(move |_| container::Style {
            background: cat_bg.map(Background::Color),
            border: Border { radius: tw.card_radius().into(), ..Border::default() },
            ..container::Style::default()
        });
        page = page.push(sd_section);
    } else if app.home_loading {
        page = page.push(text("ホームを読み込み中…").size(15).color(cs.on_surface_variant));
    }

    // Home Shelves (Multi-column Song Mixes + Horizontal Media Carousels!)
    let mix_cols = if app.win_size.width >= 1320.0 { 3 } else if app.win_size.width >= 900.0 { 2 } else { 1 };
    for sh in &app.home_data.shelves {
        if sh.items.is_empty() {
            continue;
        }
        let sh_songs: Vec<Song> = sh.items.iter().filter_map(|i| i.as_song()).collect();
        let mut sec = column![
            text(sh.title.clone()).size(19).font(tw.head_font()).color(cs.on_surface),
        ]
        .spacing(10);

        if (sh.is_song_list || sh.list_style) && !sh_songs.is_empty() {
            // Multi-column responsive Song Mix grid!
            let per_col = (sh_songs.len().min(12) + mix_cols - 1) / mix_cols;
            let mut cols_row = row![].spacing(14);
            for c in 0..mix_cols {
                let mut cc = column![].spacing(4).width(Length::Fill);
                for r in 0..per_col {
                    let idx = c * per_col + r;
                    if idx < sh_songs.len().min(12) {
                        cc = cc.push(song_row(app, &sh_songs[idx], sh_songs.clone(), idx, sh.title.clone(), cs));
                    }
                }
                cols_row = cols_row.push(cc);
            }
            sec = sec.push(cols_row);
        } else {
            let mut hrow = row![].spacing(12);
            for it in sh.items.iter().take(18) {
                hrow = hrow.push(media_card(app, it, sh_songs.clone(), sh.title.clone(), cs));
            }
            sec = sec.push(scrollable(hrow).direction(scrollable::Direction::Horizontal(scrollable::Scrollbar::hidden())));
        }
        page = page.push(sec);
    }

    scrollable(page).height(Length::Fill).into()
}

// ============================================================================
// 2) BROWSE DRILL-DOWN SCREEN (Album / Playlist / Artist)
// ============================================================================

pub fn view_browse<'a>(app: &'a App) -> Element<'a, Message> {
    let cs = app.active_core_scheme();
    let tw = app.active_app_weights();
    let top_route = app.browse_stack.last();
    let title = app
        .browse_data
        .as_ref()
        .map(|b| b.title.clone())
        .filter(|s| !s.is_empty())
        .or_else(|| top_route.map(|r| r.title.clone()))
        .unwrap_or_else(|| "読み込み中…".into());

    let mut page = column![
        row![
            icon_btn(icons::BACK, 40.0, 22.0, cs.surface_high, cs.on_surface, 20.0, None, Message::PopBrowse),
            text(title.clone()).size(24).font(tw.head_font()).color(cs.on_surface).width(Length::Fill),
        ].spacing(12).align_y(Alignment::Center),
    ]
    .spacing(16)
    .padding(Padding { top: 52.0, right: 32.0, bottom: 108.0, left: 32.0 });

    if let Some(bd) = app.browse_data.as_ref() {
        let thumb_url = if !bd.thumb.is_empty() { bd.thumb.as_str() } else { top_route.map(|r| r.thumb.as_str()).unwrap_or("") };
        let hero = row![
            thumb_box(app, thumb_url, 156.0, 18.0, cs),
            column![
                text(bd.title.clone()).size(26).font(tw.head_font()).color(cs.on_surface),
                text(bd.subtitle.clone()).size(14).color(cs.on_surface_variant),
                if !bd.second_subtitle.is_empty() {
                    Element::from(text(bd.second_subtitle.clone()).size(12.5).color(cs.on_surface_variant))
                } else { Space::new().height(0).into() },
                Space::new().height(8),
                if !bd.songs.is_empty() {
                    pill_btn("すべて再生".into(), Some(icons::PLAY), cs.primary, cs.on_primary, 99.0, None, Message::PlayQueue(bd.songs.clone(), 0, bd.title.clone()))
                } else { Space::new().height(0).into() },
            ].spacing(6),
        ]
        .spacing(20)
        .align_y(Alignment::Center);
        page = page.push(hero);

        if !bd.songs.is_empty() {
            let mut list = column![].spacing(4);
            for (idx, s) in bd.songs.iter().enumerate() {
                list = list.push(song_row(app, s, bd.songs.clone(), idx, bd.title.clone(), cs));
            }
            page = page.push(list);
        }
        for sh in &bd.shelves {
            if sh.items.is_empty() { continue; }
            let sh_songs: Vec<Song> = sh.items.iter().filter_map(|i| i.as_song()).collect();
            let mut hrow = row![].spacing(12);
            for it in sh.items.iter().take(16) {
                hrow = hrow.push(media_card(app, it, sh_songs.clone(), sh.title.clone(), cs));
            }
            page = page.push(
                column![
                    text(sh.title.clone()).size(18).font(tw.head_font()).color(cs.on_surface),
                    scrollable(hrow).direction(scrollable::Direction::Horizontal(scrollable::Scrollbar::hidden())),
                ].spacing(8),
            );
        }
    } else {
        page = page.push(text("ページを読み込み中…").size(15).color(cs.on_surface_variant));
    }

    scrollable(page).height(Length::Fill).into()
}

// ============================================================================
// 3) SEARCH SCREEN (Zero Focus Outline Native IME Input + Live Suggestions)
// ============================================================================

pub fn view_search<'a>(app: &'a App) -> Element<'a, Message> {
    let cs = app.active_core_scheme();
    let tw = app.active_app_weights();

    let input = text_input("曲名・アーティスト・アルバムを検索 (Enter)", &app.search_query)
        .on_input(Message::SearchInput)
        .on_submit(Message::SearchSubmit)
        .padding(14)
        .size(15)
        .font(FONT_SANS)
        .style(move |_t, _s| text_input::Style {
            background: Background::Color(cs.surface_high),
            border: Border {
                color: if tw.everything > 0.5 { cs.outline } else { Color::TRANSPARENT },
                width: if tw.everything > 0.5 { 1.0 } else { 0.0 },
                radius: (if tw.graphite > 0.5 { 14.0 } else { 99.0 }).into(),
            },
            icon: cs.on_surface_variant,
            placeholder: with_alpha(cs.on_surface_variant, 0.65),
            value: cs.on_surface,
            selection: with_alpha(cs.primary, 0.35),
        });

    let mut page = column![
        row![
            input,
            pill_btn("検索".into(), Some(icons::SEARCH), cs.primary, cs.on_primary, 99.0, None, Message::SearchSubmit),
        ].spacing(10).align_y(Alignment::Center),
    ]
    .spacing(16)
    .padding(Padding { top: 52.0, right: 32.0, bottom: 108.0, left: 32.0 });

    // Live suggestions
    if !app.search_suggestions.is_empty() && app.search_data.shelves.is_empty() {
        let mut s_col = column![].spacing(4);
        for sug in app.search_suggestions.iter().take(6) {
            let s_val = sug.clone();
            s_col = s_col.push(
                button(
                    row![
                        icon_svg(icons::SEARCH, 16.0, cs.on_surface_variant),
                        text(sug.clone()).size(14).color(cs.on_surface),
                    ].spacing(10).align_y(Alignment::Center),
                )
                .width(Length::Fill)
                .padding(Padding::from([9, 14]))
                .style(move |_t, status| button::Style {
                    background: Some(Background::Color(if matches!(status, button::Status::Hovered) {
                        cs.surface_high
                    } else { Color::TRANSPARENT })),
                    text_color: cs.on_surface,
                    border: Border { radius: 12.0.into(), ..Border::default() },
                    shadow: Shadow::default(),
                    snap: true,
                })
                .on_press(Message::SearchPickSuggestion(s_val)),
            );
        }
        page = page.push(s_col);
    }

    if app.search_loading {
        page = page.push(text("検索中…").size(14.5).color(cs.on_surface_variant));
    }

    for sh in &app.search_data.shelves {
        if sh.items.is_empty() { continue; }
        let sh_songs: Vec<Song> = sh.items.iter().filter_map(|i| i.as_song()).collect();
        let mut sec = column![text(sh.title.clone()).size(18).font(tw.head_font()).color(cs.on_surface)].spacing(8);
        if (sh.is_song_list || sh.list_style) && !sh_songs.is_empty() {
            for (idx, s) in sh_songs.iter().take(15).enumerate() {
                sec = sec.push(song_row(app, s, sh_songs.clone(), idx, sh.title.clone(), cs));
            }
        } else {
            let mut hrow = row![].spacing(12);
            for it in sh.items.iter().take(14) {
                hrow = hrow.push(media_card(app, it, sh_songs.clone(), sh.title.clone(), cs));
            }
            sec = sec.push(scrollable(hrow).direction(scrollable::Direction::Horizontal(scrollable::Scrollbar::hidden())));
        }
        page = page.push(sec);
    }

    scrollable(page).height(Length::Fill).into()
}

// ============================================================================
// 4) LIBRARY SCREEN (Local Media strictly hidden when `local_media_enabled == false`!)
// ============================================================================

pub fn view_library<'a>(app: &'a App) -> Element<'a, Message> {
    let cs = app.active_core_scheme();
    let tw = app.active_app_weights();
    let local_on = app.engine_state.prefs.local_media_enabled;

    let mut tabs = vec![
        (LibraryTab::Ytm, "YouTube Music"),
        (LibraryTab::SoundCloud, "SoundCloud"),
        (LibraryTab::Setlists, "セットリスト"),
        (LibraryTab::History, "履歴"),
    ];
    if local_on {
        tabs.push((LibraryTab::Local, "ローカル音楽"));
    }

    let mut tab_row = row![].spacing(8);
    for (t, label) in tabs {
        let sel = app.library_tab == t;
        tab_row = tab_row.push(pill_btn(
            label.into(), None,
            if sel { cs.primary } else { cs.surface_high },
            if sel { cs.on_primary } else { cs.on_surface },
            99.0, None, Message::SelectLibraryTab(t),
        ));
    }

    let mut page = column![
        row![
            text("ライブラリ").size(28).font(tw.head_font()).color(cs.on_surface).width(Length::Fill),
            icon_btn(icons::REFRESH, 38.0, 19.0, cs.surface_high, cs.on_surface, 19.0, None, Message::RefreshLibrary),
        ].align_y(Alignment::Center),
        tab_row,
    ]
    .spacing(16)
    .padding(Padding { top: 52.0, right: 32.0, bottom: 108.0, left: 32.0 });

    match app.library_tab {
        LibraryTab::Ytm => {
            if !app.engine_state.auth.ytm_logged_in {
                page = page.push(
                    column![
                        text("YouTube Music にログインするとプレイリストと高評価曲が同期されます。").size(14).color(cs.on_surface_variant),
                        pill_btn("アカウント設定を開く".into(), Some(icons::ACCOUNT), cs.primary, cs.on_primary, 99.0, None, Message::OpenSettingsCategory(SettingsCat::Accounts)),
                    ].spacing(10),
                );
            } else {
                if !app.library_data.ytm_playlists.is_empty() {
                    let mut hrow = row![].spacing(12);
                    for it in &app.library_data.ytm_playlists {
                        hrow = hrow.push(media_card(app, it, Vec::new(), "プレイリスト".into(), cs));
                    }
                    page = page.push(column![
                        text("プレイリスト").size(17).font(tw.head_font()).color(cs.on_surface),
                        scrollable(hrow).direction(scrollable::Direction::Horizontal(scrollable::Scrollbar::hidden())),
                    ].spacing(8));
                }
                if !app.library_data.ytm_liked.is_empty() {
                    let mut list = column![text("高く評価した曲").size(17).font(tw.head_font()).color(cs.on_surface)].spacing(4);
                    for (idx, s) in app.library_data.ytm_liked.iter().take(60).enumerate() {
                        list = list.push(song_row(app, s, app.library_data.ytm_liked.clone(), idx, "高く評価した曲".into(), cs));
                    }
                    page = page.push(list);
                }
            }
        }
        LibraryTab::SoundCloud => {
            if app.library_data.sc_liked.is_empty() {
                page = page.push(text("SoundCloud の高評価トラックがありません（設定 → アカウント同期から連携できます）。").size(14).color(cs.on_surface_variant));
            } else {
                let mut list = column![].spacing(4);
                for (idx, s) in app.library_data.sc_liked.iter().enumerate() {
                    list = list.push(song_row(app, s, app.library_data.sc_liked.clone(), idx, "SoundCloud いいね".into(), cs));
                }
                page = page.push(list);
            }
        }
        LibraryTab::Setlists => {
            if app.library_data.setlists.is_empty() {
                page = page.push(text("保存されたセットリストはまだありません。").size(14).color(cs.on_surface_variant));
            } else {
                for sl in &app.library_data.setlists {
                    page = page.push(
                        container(
                            row![
                                column![
                                    text(sl.name.clone()).size(15.5).font(FONT_SANS_BOLD).color(cs.on_surface),
                                    text(format!("{} 曲", sl.count)).size(12.5).color(cs.on_surface_variant),
                                ].width(Length::Fill),
                                pill_btn("再生".into(), Some(icons::PLAY), cs.primary, cs.on_primary, 99.0, None, Message::PlaySetlist(sl.id.clone())),
                            ].align_y(Alignment::Center),
                        )
                        .padding(14)
                        .style(move |_| container::Style {
                            background: Some(Background::Color(cs.surface_container)),
                            border: Border { radius: 16.0.into(), ..Border::default() },
                            ..container::Style::default()
                        }),
                    );
                }
            }
        }
        LibraryTab::History => {
            let mut list = column![].spacing(4);
            for (idx, s) in app.library_data.history.iter().enumerate() {
                list = list.push(song_row(app, s, app.library_data.history.clone(), idx, "再生履歴".into(), cs));
            }
            page = page.push(list);
        }
        LibraryTab::Local => {
            if local_on {
                page = page.push(
                    row![
                        pill_btn("フォルダを追加".into(), Some(icons::FOLDER), cs.primary, cs.on_primary, 99.0, None, Message::PickLocalFolder),
                        pill_btn("音声ファイルを開く".into(), Some(icons::NOTE), cs.secondary_container, cs.on_secondary_container, 99.0, None, Message::PickLocalFile),
                    ].spacing(10),
                );
                let mut list = column![].spacing(4);
                for (idx, s) in app.library_data.local_songs.iter().enumerate() {
                    list = list.push(song_row(app, s, app.library_data.local_songs.clone(), idx, "ローカル音楽".into(), cs));
                }
                page = page.push(list);
            }
        }
    }

    scrollable(page).height(Length::Fill).into()
}

// ============================================================================
// 5) SETTINGS SCREEN (All Mobile Categories + Dual Preview + Graphic EQ + Accounts + About/SUPERNOVA)
// ============================================================================

fn setting_card<'a>(title: &str, cs: UiScheme, body: Element<'a, Message>) -> Element<'a, Message> {
    container(
        column![
            text(title.to_string()).size(14.5).font(FONT_SANS_BOLD).color(cs.primary),
            body,
        ]
        .spacing(12),
    )
    .width(Length::Fill)
    .padding(18)
    .style(move |_| container::Style {
        background: Some(Background::Color(cs.surface_container)),
        border: Border { radius: 20.0.into(), ..Border::default() },
        ..container::Style::default()
    })
    .into()
}

fn toggle_row<'a>(title: &str, desc: &str, checked: bool, cs: UiScheme, msg: Message) -> Element<'a, Message> {
    row![
        column![
            text(title.to_string()).size(14).font(FONT_SANS_BOLD).color(cs.on_surface),
            text(desc.to_string()).size(12).color(cs.on_surface_variant),
        ].spacing(2).width(Length::Fill),
        pill_btn(
            if checked { "オン".into() } else { "オフ".into() },
            if checked { Some(icons::CHECK) } else { None },
            if checked { cs.primary } else { cs.surface_high },
            if checked { cs.on_primary } else { cs.on_surface_variant },
            99.0, None, msg,
        ),
    ]
    .spacing(12)
    .align_y(Alignment::Center)
    .into()
}

fn seg_row<'a>(opts: &[(i32, &str)], active: i32, cs: UiScheme, pref_key: &'static str) -> Element<'a, Message> {
    let mut r = row![].spacing(6);
    for &(id, lbl) in opts {
        let sel = active == id;
        r = r.push(pill_btn(
            lbl.into(),
            if sel { Some(icons::CHECK) } else { None },
            if sel { cs.primary } else { cs.surface_high },
            if sel { cs.on_primary } else { cs.on_surface },
            99.0, None, Message::SetPrefInt(pref_key, id),
        ));
    }
    r.into()
}

pub fn view_settings<'a>(app: &'a App) -> Element<'a, Message> {
    let cs = app.active_core_scheme();
    let tw = app.active_app_weights();
    let p = &app.engine_state.prefs;

    let cats = [
        (SettingsCat::Appearance, "外観とテーマ", icons::PALETTE),
        (SettingsCat::Accounts, "アカウント同期", icons::ACCOUNT),
        (SettingsCat::Playback, "再生と音質", icons::SPARKLE),
        (SettingsCat::Equalizer, "イコライザー", icons::EQUALIZER),
        (SettingsCat::Library, "ライブラリとキャッシュ", icons::FOLDER),
        (SettingsCat::Discord, "Discord RPC", icons::DISCORD),
        (SettingsCat::About, "Soniva について", icons::INFO),
    ];

    let mut sidebar = column![
        text("設定").size(26).font(tw.head_font()).color(cs.on_surface),
        Space::new().height(6),
    ]
    .spacing(5)
    .width(Length::Fixed(224.0));

    for (cat, label, ic) in cats {
        let sel = app.settings_cat == cat;
        sidebar = sidebar.push(
            button(
                row![
                    icon_svg(ic, 18.0, if sel { cs.on_primary_container } else { cs.on_surface_variant }),
                    text(label).size(13.5).font(if sel { FONT_SANS_BOLD } else { FONT_SANS }).color(if sel { cs.on_primary_container } else { cs.on_surface }),
                ].spacing(10).align_y(Alignment::Center),
            )
            .width(Length::Fill)
            .padding(Padding::from([11, 14]))
            .style(move |_t, status| button::Style {
                background: Some(Background::Color(if sel {
                    cs.primary_container
                } else if matches!(status, button::Status::Hovered) {
                    with_alpha(cs.surface_high, 0.72)
                } else { Color::TRANSPARENT })),
                text_color: if sel { cs.on_primary_container } else { cs.on_surface },
                border: Border { radius: 14.0.into(), ..Border::default() },
                shadow: Shadow::default(),
                snap: true,
            })
            .on_press(Message::OpenSettingsCategory(cat)),
        );
    }

    let detail: Element<'a, Message> = match app.settings_cat {
        SettingsCat::Appearance => {
            let preview_card = container(
                column![
                    row![
                        text("ライブプレビュー（ホーム ＆ 再生画面）").size(13.5).font(FONT_SANS_BOLD).color(cs.on_surface_variant).width(Length::Fill),
                        pill_btn(
                            if app.preview_landscape { "横".into() } else { "縦".into() },
                            Some(icons::ROTATE),
                            cs.surface_high, cs.on_surface, 99.0, None, Message::TogglePreviewOrientation,
                        ),
                    ].align_y(Alignment::Center),
                    dual_preview_widget(
                        DualPreviewCanvas {
                            core_scheme: cs,
                            player_scheme: app.active_player_scheme(),
                            tw,
                            pw: app.active_player_weights(),
                            prefs: p,
                            track_title: app.engine_state.current.as_ref().map(|s| s.t.clone()).unwrap_or_else(|| "新宝島".into()),
                            track_artist: app.engine_state.current.as_ref().map(|s| s.display_artist()).unwrap_or_else(|| "サカナクション".into()),
                            bpm_label: app.live_bpm_val.map(|v| format!("{} BPM", v.round() as i32)).unwrap_or_else(|| "128 BPM".into()),
                            land_p: app.preview_land_spring.value,
                            anim_time: app.anim_time,
                            spec: &app.spec_live,
                        },
                        300.0,
                    ),
                ].spacing(10),
            )
            .padding(16)
            .style(move |_| container::Style {
                background: Some(Background::Color(cs.surface_container)),
                border: Border { radius: 22.0.into(), ..Border::default() },
                ..container::Style::default()
            });

            let mut swatch_row = row![].spacing(8);
            for &col_i in &SEED_PALETTE {
                let c = argb_to_color(col_i);
                let sel = p.seed == col_i;
                swatch_row = swatch_row.push(
                    button(Space::new().width(28).height(28))
                        .padding(0)
                        .style(move |_t, _| button::Style {
                            background: Some(Background::Color(c)),
                            text_color: Color::WHITE,
                            border: Border {
                                color: if sel { cs.on_surface } else { Color::TRANSPARENT },
                                width: if sel { 2.5 } else { 0.0 },
                                radius: 99.0.into(),
                            },
                            shadow: Shadow::default(),
                            snap: true,
                        })
                        .on_press(Message::SetPrefInt("seed", col_i)),
                );
            }

            column![
                preview_card,
                setting_card("アプリ全体のテーマ", cs, column![
                    seg_row(&[(0, "Material"), (1, "Solid"), (3, "Graphite"), (2, "Everything")], p.app_theme, cs, "app_theme"),
                    seg_row(&[(0, "システム"), (1, "ライト"), (2, "ダーク")], p.theme_mode, cs, "theme_mode"),
                    toggle_row("ジャケットから配色（ダイナミック）", "再生中ジャケットの色でアプリ全体を自動配色", p.dyn_player, cs, Message::SetPrefBool("dyn_player", !p.dyn_player)),
                    swatch_row,
                    toggle_row("マテリアル透過エフェクト", "タブバー・再生バー・チップを透過ガラス質感にする", p.blur, cs, Message::SetPrefBool("blur", !p.blur)),
                    toggle_row("タブのテキストを表示", "オフにすると下部タブバーをアイコンのみのコンパクト表示にします", p.desktop_show_tab_labels, cs, Message::SetPrefBool("desktop_show_tab_labels", !p.desktop_show_tab_labels)),
                    toggle_row("ウィンドウマネージャーの影響を受ける", "Windows でオフ（推奨）時は起動時の強制フルサイズ化を防ぎます（Hyprland では自動協調）", p.desktop_wm_managed, cs, Message::SetPrefBool("desktop_wm_managed", !p.desktop_wm_managed)),
                ].spacing(12).into()),
                setting_card("再生画面のテーマ（ジャケット ＆ コントロール個別）", cs, column![
                    text("ジャケット表示 ＆ 背景").size(12.5).color(cs.on_surface_variant),
                    seg_row(&[(0, "Material"), (1, "Solid"), (2, "Lean"), (3, "Everything")], p.player_art_theme, cs, "player_art_theme"),
                    text("コントロール ＆ シークバー").size(12.5).color(cs.on_surface_variant),
                    seg_row(&[(0, "Material"), (1, "Solid"), (2, "Lean"), (3, "Everything")], p.player_ctrl_theme, cs, "player_ctrl_theme"),
                    toggle_row("シークバーに音量波形を表示", "モバイル準拠の上下分離・リフレクション付き波形を表示", p.seek_waveform, cs, Message::SetPrefBool("seek_waveform", !p.seek_waveform)),
                    seg_row(&[(0, "上下"), (1, "上のみ"), (2, "下のみ")], p.seek_waveform_pos, cs, "seek_waveform_pos"),
                    toggle_row("オーディオスペクトラム", "再生画面の背景に 144 Hz リアルタイム周波数スペクトラムを表示", p.spectrum_enabled, cs, Message::SetPrefBool("spectrum_enabled", !p.spectrum_enabled)),
                    toggle_row("スペクトラム残像（モーションブラー）", "3 フレーム残像トレイルを描画", p.spectrum_motion_blur, cs, Message::SetPrefBool("spectrum_motion_blur", !p.spectrum_motion_blur)),
                ].spacing(10).into()),
                setting_card("ホーム画面", cs, column![
                    text("スピードダイヤル縦の列数").size(12.5).color(cs.on_surface_variant),
                    seg_row(&[(1, "1列"), (2, "2列"), (3, "3列"), (4, "4列")], p.speed_dial_rows, cs, "speed_dial_rows"),
                    text("カテゴリの背景").size(12.5).color(cs.on_surface_variant),
                    seg_row(&[(0, "なし"), (1, "アクセント"), (2, "グレー")], p.home_category_bg, cs, "home_category_bg"),
                ].spacing(10).into()),
            ].spacing(16).into()
        }

        SettingsCat::Accounts => {
            let auth = &app.engine_state.auth;
            let mut ytm_col = column![
                row![
                    column![
                        text(if auth.ytm_logged_in { format!("ログイン中: {}", auth.ytm_name) } else { "YouTube Music（未ログイン）".into() })
                            .size(14.5).font(FONT_SANS_BOLD).color(cs.on_surface),
                        text(if auth.ytm_logged_in { auth.ytm_handle.clone() } else { "ブラウザ認証でログインしてライブラリ・高評価を同期".into() })
                            .size(12).color(cs.on_surface_variant),
                    ].width(Length::Fill),
                    pill_btn(
                        if app.accounts_expanded { "閉じる".into() } else { "管理 / 追加".into() },
                        Some(icons::DOWN), cs.secondary_container, cs.on_secondary_container, 99.0, None, Message::ToggleAccountsDropdown,
                    ),
                ].align_y(Alignment::Center),
            ].spacing(10);

            // Inline expanding dropdown list (no popup, per user preference!)
            if app.accounts_expanded {
                if !auth.ytm_pending_code.is_empty() {
                    ytm_col = ytm_col.push(
                        container(
                            column![
                                text("ブラウザで以下のコードを入力して承認してください:").size(12.5).color(cs.on_surface_variant),
                                text(auth.ytm_pending_code.clone()).size(24).font(FONT_MONO).color(cs.primary),
                                row![
                                    pill_btn("ブラウザを開く".into(), Some(icons::OPEN_IN_NEW), cs.primary, cs.on_primary, 99.0, None, Message::OpenUrl(auth.ytm_pending_url.clone())),
                                    pill_btn("キャンセル".into(), None, cs.surface_high, cs.on_surface, 99.0, None, Message::AuthYtmCancel),
                                ].spacing(8),
                            ].spacing(8),
                        ).padding(12).style(move |_| container::Style {
                            background: Some(Background::Color(cs.surface_high)),
                            border: Border { radius: 14.0.into(), ..Border::default() },
                            ..container::Style::default()
                        }),
                    );
                } else {
                    ytm_col = ytm_col.push(
                        row![
                            pill_btn("Google / YTM でログイン".into(), Some(icons::ACCOUNT), cs.primary, cs.on_primary, 99.0, None, Message::AuthYtmStart),
                            if auth.ytm_logged_in {
                                pill_btn("ログアウト".into(), None, cs.surface_high, cs.error, 99.0, None, Message::AuthYtmLogout)
                            } else { Space::new().width(0).into() },
                        ].spacing(8),
                    );
                }
                for acc in &auth.ytm_accounts {
                    ytm_col = ytm_col.push(
                        button(
                            row![
                                text(acc.name.clone()).size(13.5).font(FONT_SANS_BOLD).color(cs.on_surface).width(Length::Fill),
                                text(acc.handle.clone()).size(12).color(cs.on_surface_variant),
                            ].align_y(Alignment::Center),
                        )
                        .width(Length::Fill)
                        .padding(Padding::from([9, 12]))
                        .style(move |_t, _| button::Style {
                            background: Some(Background::Color(cs.surface_high)),
                            text_color: cs.on_surface,
                            border: Border { radius: 12.0.into(), ..Border::default() },
                            shadow: Shadow::default(),
                            snap: true,
                        })
                        .on_press(Message::AuthYtmSwitch(acc.id.clone())),
                    );
                }
            }

            let sc_col = column![
                text(if auth.sc_logged_in { format!("SoundCloud ログイン中: {}", auth.sc_name) } else { "SoundCloud（未ログイン）".into() })
                    .size(14.5).font(FONT_SANS_BOLD).color(cs.on_surface),
                row![
                    text_input("SoundCloud OAuth トークンを入力", &app.sc_token_input)
                        .on_input(Message::ScTokenInput)
                        .padding(10)
                        .size(13.5),
                    pill_btn("接続".into(), Some(icons::CHECK), cs.primary, cs.on_primary, 99.0, None, Message::AuthScSubmit),
                    if auth.sc_logged_in {
                        pill_btn("解除".into(), None, cs.surface_high, cs.error, 99.0, None, Message::AuthScLogout)
                    } else { Space::new().width(0).into() },
                ].spacing(8).align_y(Alignment::Center),
            ].spacing(10);

            column![
                setting_card("YouTube Music", cs, ytm_col.into()),
                setting_card("SoundCloud", cs, sc_col.into()),
            ].spacing(16).into()
        }

        SettingsCat::Playback => column![
            setting_card("DSEE 高音質補完（32-bit Float + 32-tap Kaiser Sinc 常時高音質）", cs, column![
                toggle_row("DSEE を有効にする", "圧縮音源の失われた高域倍音と空気感をリアルタイム復元", p.dsee_enabled, cs, Message::SetPrefBool("dsee_enabled", !p.dsee_enabled)),
                seg_row(&[(0, "ナチュラル"), (1, "クリア"), (2, "ダイナミック")], p.dsee_mode, cs, "dsee_mode"),
            ].spacing(12).into()),
            setting_card("再生とサービス統合", cs, column![
                toggle_row("音量の自動ノーマライズ", "曲ごとのラウドネス差を自動補正", p.normalize_audio, cs, Message::SetPrefBool("normalize_audio", !p.normalize_audio)),
                toggle_row("アウトロ無音スキップ", "曲末の長い無音を自動検知して次曲へ", p.skip_outro_silence, cs, Message::SetPrefBool("skip_outro_silence", !p.skip_outro_silence)),
                toggle_row("ソースバッジを表示", "YTM / YT / SC / ローカルの識別チップを表示", p.show_source_chip, cs, Message::SetPrefBool("show_source_chip", !p.show_source_chip)),
                text("サービス統合モード").size(12.5).color(cs.on_surface_variant),
                seg_row(&[(1, "すべて混ぜる"), (0, "切替モード"), (2, "単体サービス")], p.service_mode, cs, "service_mode"),
            ].spacing(12).into()),
        ].spacing(16).into(),

        SettingsCat::Equalizer => {
            let mut preset_wrap = row![].spacing(6);
            for pr in app.engine_state.eq_builtins.iter().take(6) {
                let sel = p.eq_enabled && p.eq_preset == pr.id;
                preset_wrap = preset_wrap.push(pill_btn(
                    pr.name.clone(), None,
                    if sel { argb_to_color(pr.color) } else { cs.surface_high },
                    if sel { Color::WHITE } else { cs.on_surface },
                    14.0, None, Message::SelectEqPreset(pr.id),
                ));
            }
            let mut preset_wrap2 = row![].spacing(6);
            for pr in app.engine_state.eq_builtins.iter().skip(6) {
                let sel = p.eq_enabled && p.eq_preset == pr.id;
                preset_wrap2 = preset_wrap2.push(pill_btn(
                    pr.name.clone(), None,
                    if sel { argb_to_color(pr.color) } else { cs.surface_high },
                    if sel { Color::WHITE } else { cs.on_surface },
                    14.0, None, Message::SelectEqPreset(pr.id),
                ));
            }
            let mut custom_row = row![].spacing(6);
            for ce in &app.engine_state.eq_customs {
                let sel = p.eq_enabled && p.eq_preset == ce.id;
                custom_row = custom_row.push(
                    row![
                        pill_btn(
                            ce.name.clone(), None,
                            if sel { argb_to_color(ce.color) } else { cs.surface_high },
                            if sel { Color::WHITE } else { cs.on_surface },
                            14.0, None, Message::SelectEqPreset(ce.id),
                        ),
                        icon_btn(icons::DELETE, 30.0, 15.0, cs.surface_high, cs.error, 15.0, None, Message::DeleteCustomEq(ce.id)),
                    ].spacing(3).align_y(Alignment::Center),
                );
            }

            column![
                setting_card("PC 10バンド・グラフィックイコライザー（ドラッグ／曲線描き対応）", cs, column![
                    row![
                        toggle_row("イコライザー有効", "31 Hz 〜 16 kHz の 10 バンドをリアルタイム補正", p.eq_enabled, cs, Message::SetPrefBool("eq_enabled", !p.eq_enabled)),
                    ],
                    row![
                        pill_btn(
                            if p.eq_curve_mode { "操作モード: 曲線描き".into() } else { "操作モード: 1本ずつ".into() },
                            None, cs.secondary_container, cs.on_secondary_container, 99.0, None,
                            Message::SetPrefBool("eq_curve_mode", !p.eq_curve_mode),
                        ),
                        pill_btn("フラットに戻す".into(), None, cs.surface_high, cs.on_surface, 99.0, None, Message::ResetEqFlat),
                    ].spacing(8),
                    eq_widget(
                        GraphicEqCanvas {
                            bands: app.eq_bands,
                            enabled: p.eq_enabled,
                            curve_mode: p.eq_curve_mode,
                            accent: cs.primary,
                            scheme: cs,
                            on_change: Box::new(Message::SetEqBand),
                        },
                        240.0,
                    ),
                    text("内蔵プリセット").size(12.5).color(cs.on_surface_variant),
                    scrollable(preset_wrap).direction(scrollable::Direction::Horizontal(scrollable::Scrollbar::hidden())),
                    scrollable(preset_wrap2).direction(scrollable::Direction::Horizontal(scrollable::Scrollbar::hidden())),
                    text("カスタムプリセット作成").size(12.5).color(cs.on_surface_variant),
                    row![
                        text_input("新しいカスタム名（例: ヘッドホン用）", &app.custom_eq_name)
                            .on_input(Message::CustomEqNameInput)
                            .padding(10)
                            .size(13.5),
                        pill_btn("現在のカーブを保存".into(), Some(icons::CHECK), cs.primary, cs.on_primary, 99.0, None, Message::CreateCustomEq),
                    ].spacing(8).align_y(Alignment::Center),
                    scrollable(custom_row).direction(scrollable::Direction::Horizontal(scrollable::Scrollbar::hidden())),
                ].spacing(12).into()),
            ].spacing(16).into()
        }

        SettingsCat::Library => {
            let mut dirs = column![].spacing(6);
            for d in &app.engine_state.watched_dirs {
                dirs = dirs.push(
                    row![
                        icon_svg(icons::FOLDER, 16.0, cs.primary),
                        text(d.clone()).size(13).font(FONT_MONO).color(cs.on_surface).width(Length::Fill),
                        icon_btn(icons::DELETE, 30.0, 15.0, cs.surface_high, cs.error, 15.0, None, Message::RemoveLocalFolder(d.clone())),
                    ].spacing(8).align_y(Alignment::Center),
                );
            }
            column![
                setting_card("ローカル音楽メディア", cs, column![
                    toggle_row("ローカルメディアを表示", "オフのときはライブラリや検索からローカル音楽を完全に非表示にします", p.local_media_enabled, cs, Message::SetPrefBool("local_media_enabled", !p.local_media_enabled)),
                    row![
                        pill_btn("フォルダを追加".into(), Some(icons::FOLDER), cs.primary, cs.on_primary, 99.0, None, Message::PickLocalFolder),
                        pill_btn("単体ファイルを開く".into(), Some(icons::NOTE), cs.secondary_container, cs.on_secondary_container, 99.0, None, Message::PickLocalFile),
                    ].spacing(8),
                    dirs,
                ].spacing(12).into()),
                setting_card("キャッシュ管理", cs, column![
                    pill_btn("アートワークキャッシュを消去".into(), Some(icons::DELETE), cs.surface_high, cs.error, 99.0, None, Message::ClearCache),
                ].spacing(10).into()),
            ].spacing(16).into()
        }

        SettingsCat::Discord => column![
            setting_card("Discord Rich Presence（PC ローカル IPC・トークン不要）", cs, column![
                row![
                    text(format!("接続状態: {}", app.engine_state.discord.status)).size(13.5).font(FONT_SANS_BOLD)
                        .color(if app.engine_state.discord.active { Color::from_rgb8(87, 242, 135) } else { cs.on_surface_variant })
                        .width(Length::Fill),
                    pill_btn("再接続".into(), Some(icons::REFRESH), cs.secondary_container, cs.on_secondary_container, 99.0, None, Message::DiscordReconnect),
                ].align_y(Alignment::Center),
                toggle_row("Rich Presence を有効にする", "ローカル起動中の Discord へ再生中の楽曲を自動表示", p.dc_rpc, cs, Message::SetPrefBool("dc_rpc", !p.dc_rpc)),
                toggle_row("ジャケット画像を表示", "再生中のアートワークを Discord 上に表示", p.dc_show_art, cs, Message::SetPrefBool("dc_show_art", !p.dc_show_art)),
                toggle_row("アーティスト名を表示", "作曲者／アーティスト名を表示", p.dc_show_artist, cs, Message::SetPrefBool("dc_show_artist", !p.dc_show_artist)),
                toggle_row("再生時間バーを表示", "経過時間・残り時間バーを同期", p.dc_show_ts, cs, Message::SetPrefBool("dc_show_ts", !p.dc_show_ts)),
            ].spacing(12).into()),
        ].spacing(16).into(),

        SettingsCat::About => {
            let hero_logo = mouse_area(
                container(svg(icons::brand_handle()).width(76).height(76))
                    .padding(10),
            )
            .on_press(Message::StartSupernova)
            .on_release(Message::ReleaseSupernovaHold);

            let upd_txt = app.engine_state.update.as_ref().map(|u| match u.status.as_str() {
                "available" => format!("新しいバージョン {} が利用可能です！", u.tag),
                "up_to_date" => format!("最新バージョンです（{}）", u.latest),
                _ => format!("確認エラー: {}", u.error),
            }).unwrap_or_else(|| "GitHub Releases から最新版を確認できます".into());

            column![
                container(
                    column![
                        hero_logo,
                        text("Soniva Desktop").size(24).font(tw.head_font()).color(cs.on_surface),
                        text(format!("FORM {} • Rust + iced (wgpu)", app.engine_state.version)).size(12.5).font(FONT_MONO).color(cs.primary),
                        text("アイコンを長押しすると…").size(11.5).color(with_alpha(cs.on_surface_variant, 0.7)),
                    ].spacing(6).align_x(Alignment::Center),
                )
                .width(Length::Fill)
                .padding(24)
                .align_x(Alignment::Center)
                .style(move |_| container::Style {
                    background: Some(Background::Color(cs.surface_container)),
                    border: Border { radius: 22.0.into(), ..Border::default() },
                    ..container::Style::default()
                }),
                setting_card("アップデートとリンク", cs, column![
                    text(upd_txt).size(13).color(cs.on_surface_variant),
                    row![
                        pill_btn("アップデートを確認".into(), Some(icons::REFRESH), cs.primary, cs.on_primary, 99.0, None, Message::CheckUpdate),
                        pill_btn("GitHub リポジトリ".into(), Some(icons::OPEN_IN_NEW), cs.surface_high, cs.on_surface, 99.0, None, Message::OpenUrl("https://github.com/SuperZero1288/Soniva".into())),
                        pill_btn("リリース一覧".into(), Some(icons::OPEN_IN_NEW), cs.surface_high, cs.on_surface, 99.0, None, Message::OpenUrl("https://github.com/SuperZero1288/Soniva/releases".into())),
                    ].spacing(8),
                    pill_btn("初期設定ウィザードを開く".into(), Some(icons::SPARKLE), cs.secondary_container, cs.on_secondary_container, 99.0, None, Message::ReopenSetupWizard),
                ].spacing(12).into()),
            ].spacing(16).into()
        }
    };

    row![
        container(sidebar).padding(Padding { top: 52.0, right: 12.0, bottom: 96.0, left: 24.0 }),
        scrollable(
            container(detail)
                .width(Length::Fill)
                .padding(Padding { top: 52.0, right: 32.0, bottom: 108.0, left: 12.0 }),
        )
        .width(Length::Fill)
        .height(Length::Fill),
    ]
    .height(Length::Fill)
    .into()
}
