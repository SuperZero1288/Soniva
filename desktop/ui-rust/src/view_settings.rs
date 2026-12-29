//! Pixel-exact Rust/iced port of `SonivaDesktopSettings.kt` & `SonivaAppearancePreview.kt`:
//! - Mobile-ported Settings Hub + Push Navigation Stack (ZERO left sidebar!)
//! - Wide (`>=920px`): 46% UnifiedAccountHubCard | 54% 2x2 Category Tiles + About tile
//! - Appearance & Theme (`>=940px`): 44% pinned Dual Live Preview (`横/縦` + `PreviewFocus` camera zoom + `全体表示`) | 56% scrollable controls
//! - PC 10-Band Equalizer Studio (`980px` rack + 3-col mini-curve preset cards)
//! - Inline expanding Accounts accordions, Playback/Audio/Lyrics, Discord `#1E1F22` preview, About Hero + Links + Setup Wizard + SUPERNOVA hold!

use crate::render_fx::{
    DualPreviewCanvas, GraphicEqCanvas, PreviewFocus, dual_preview_widget, eq_mini_curve_widget,
    eq_widget, m3_switch_widget,
};
use crate::theme::{
    AppThemeWeights, FONT_MONO, FONT_SANS, FONT_SANS_BOLD, UiScheme, argb_to_color, icons,
    lerp_color, with_alpha,
};
use crate::view_chrome::{icon_btn, icon_svg, m3_connected_group, pill_btn};
use crate::{App, Message, SettingsCat};
use iced::widget::{
    Space, button, column, container, mouse_area, row, scrollable, stack, svg, text, text_input,
};
use iced::{Alignment, Background, Border, Color, Element, Length, Padding, Shadow};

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

const EQ_COLORS: [Color; 8] = [
    Color::from_rgb(0.54, 0.38, 0.96),
    Color::from_rgb(0.16, 0.56, 0.98),
    Color::from_rgb(0.12, 0.74, 0.54),
    Color::from_rgb(0.96, 0.52, 0.16),
    Color::from_rgb(0.94, 0.28, 0.56),
    Color::from_rgb(0.90, 0.22, 0.26),
    Color::from_rgb(0.95, 0.76, 0.16),
    Color::from_rgb(0.56, 0.68, 0.76),
];

const EQ_FREQ_LABELS: [&str; 10] = [
    "32", "64", "125", "250", "500", "1k", "2k", "4k", "8k", "16k",
];

/// Exact port of `M3SettingsGroup` (section caption + themed card container, Graphite zero border, Everything 1px border).
fn settings_group<'a>(
    title: &'static str,
    inner: Element<'a, Message>,
    cs: UiScheme,
    tw: AppThemeWeights,
) -> Element<'a, Message> {
    let ev = tw.everything > 0.5;
    let r = tw.card_radius();
    column![
        container(
            text(title)
                .size(13.5)
                .font(if ev { FONT_MONO } else { FONT_SANS_BOLD })
                .color(if ev { cs.on_surface } else { cs.primary }),
        )
        .padding(Padding { top: 0.0, right: 0.0, bottom: 8.0, left: 14.0 }),
        container(inner)
            .width(Length::Fill)
            .padding(Padding::from([8, 0]))
            .style(move |_| container::Style {
                background: Some(Background::Color(cs.surface_container)),
                border: Border {
                    color: if ev { cs.outline_variant } else { Color::TRANSPARENT },
                    width: if ev { 1.0 } else { 0.0 },
                    radius: r.into(),
                },
                ..container::Style::default()
            }),
    ]
    .width(Length::Fill)
    .into()
}

/// Exact port of `M3SwitchRow` (`pad h=18, v=12`, `16px` gap, `22px` icon, `M3SwitchCanvas`).
fn switch_row<'a>(
    icon: &str,
    title: &'static str,
    sub: &'static str,
    checked: bool,
    cs: UiScheme,
    tw: AppThemeWeights,
    msg: Message,
) -> Element<'a, Message> {
    button(
        row![
            icon_svg(icon, 22.0, if checked { cs.primary } else { cs.on_surface_variant }),
            column![
                text(title).size(15.0).font(FONT_SANS_BOLD).color(cs.on_surface),
                text(sub).size(12.2).font(FONT_SANS).color(cs.on_surface_variant),
            ]
            .spacing(2)
            .width(Length::Fill),
            m3_switch_widget(checked, cs, tw),
        ]
        .spacing(16)
        .align_y(Alignment::Center),
    )
    .width(Length::Fill)
    .padding(Padding::from([12, 18]))
    .style(move |_t, st| button::Style {
        background: if matches!(st, button::Status::Hovered) {
            Some(Background::Color(with_alpha(cs.on_surface, 0.04)))
        } else {
            None
        },
        text_color: cs.on_surface,
        border: Border::default(),
        shadow: Shadow::default(),
        snap: true,
    })
    .on_press(msg)
    .into()
}

/// Exact port of `M3ClickRow` (`pad h=18, v=13`, `16px` gap, chevron right).
fn click_row<'a>(
    icon: &str,
    title: String,
    sub: String,
    cs: UiScheme,
    msg: Message,
) -> Element<'a, Message> {
    button(
        row![
            icon_svg(icon, 22.0, cs.on_surface_variant),
            column![
                text(title).size(15.0).font(FONT_SANS_BOLD).color(cs.on_surface),
                text(sub).size(12.2).font(FONT_SANS).color(cs.on_surface_variant),
            ]
            .spacing(2)
            .width(Length::Fill),
            icon_svg(icons::CHEVRON_RIGHT, 20.0, cs.on_surface_variant),
        ]
        .spacing(16)
        .align_y(Alignment::Center),
    )
    .width(Length::Fill)
    .padding(Padding::from([13, 18]))
    .style(move |_t, st| button::Style {
        background: if matches!(st, button::Status::Hovered) {
            Some(Background::Color(with_alpha(cs.on_surface, 0.05)))
        } else {
            None
        },
        text_color: cs.on_surface,
        border: Border::default(),
        shadow: Shadow::default(),
        snap: true,
    })
    .on_press(msg)
    .into()
}

/// Exact port of `M3SegmentBlock` (`pad h=18, v=8`, caption + `8px` + `M3ConnectedGroup`).
fn segment_block<'a>(
    caption: &'static str,
    options: &[&'a str],
    selected: usize,
    cs: UiScheme,
    tw: AppThemeWeights,
    on_select: impl Fn(usize) -> Message,
) -> Element<'a, Message> {
    column![
        text(caption).size(13.5).font(FONT_SANS_BOLD).color(cs.on_surface_variant),
        m3_connected_group(options, selected, cs, tw, on_select),
    ]
    .spacing(8)
    .padding(Padding::from([8, 18]))
    .into()
}

/// Entry point: Mobile-ported Settings Hub (`None`) OR pushed Sub-Page (`Some(cat)`), ZERO left sidebar!
pub fn view_settings<'a>(app: &'a App) -> Element<'a, Message> {
    match app.settings_cat {
        None => view_settings_hub(app),
        Some(SettingsCat::Appearance) => view_appearance_split(app),
        Some(SettingsCat::Accounts) => sub_page_scaffold(app, "アカウント", 720.0, view_accounts_body(app)),
        Some(SettingsCat::Playback) => sub_page_scaffold(app, "再生と動作", 720.0, view_playback_body(app)),
        Some(SettingsCat::Equalizer) => sub_page_scaffold(app, "イコライザー", 980.0, view_eq_studio_body(app)),
        Some(SettingsCat::Discord) => sub_page_scaffold(app, "Discord 連携", 720.0, view_discord_body(app)),
        Some(SettingsCat::About) => sub_page_scaffold(app, "Soniva について", 860.0, view_about_body(app)),
    }
}

fn sub_page_scaffold<'a>(
    app: &'a App,
    title: &'static str,
    max_w: f32,
    body: Element<'a, Message>,
) -> Element<'a, Message> {
    let cs = app.active_core_scheme();
    let content = column![
        row![
            icon_btn(icons::BACK, 38.0, 20.0, cs.surface_high, cs.on_surface, 19.0, None, Message::PopSettingsCat),
            text(title).size(26.0).font(FONT_SANS_BOLD).color(cs.on_surface),
        ]
        .spacing(12)
        .align_y(Alignment::Center),
        body,
    ]
    .spacing(18)
    .max_width(max_w)
    .width(Length::Fill);

    scrollable(
        container(content)
            .width(Length::Fill)
            .align_x(Alignment::Center)
            .padding(Padding { top: 54.0, right: 32.0, bottom: 112.0, left: 32.0 }),
    )
    .height(Length::Fill)
    .into()
}

/// Exact port of `SettingsHubPage` (`>=920px`: 46% UnifiedAccountHubCard | 54% 2×2 Category Tiles + About).
fn view_settings_hub<'a>(app: &'a App) -> Element<'a, Message> {
    let cs = app.active_core_scheme();
    let tw = app.active_app_weights();
    let ev = tw.everything > 0.5;
    let card_r = tw.card_radius();
    let auth = &app.engine_state.auth;
    let prefs = &app.engine_state.prefs;

    // UnifiedAccountHubCard
    let ytm_sub = if auth.ytm_logged_in {
        format!("{} ({})", auth.ytm_name, auth.ytm_handle)
    } else {
        "未ログイン".into()
    };
    let sc_sub = if auth.sc_logged_in { auth.sc_name.clone() } else { "未ログイン".into() };
    let account_card = container(
        column![
            row![
                container(icon_svg(icons::ACCOUNT, 24.0, cs.on_primary_container))
                    .width(Length::Fixed(46.0))
                    .height(Length::Fixed(46.0))
                    .align_x(Alignment::Center)
                    .align_y(Alignment::Center)
                    .style(move |_| container::Style {
                        background: Some(Background::Color(cs.primary_container)),
                        border: Border { radius: 14.0.into(), ..Border::default() },
                        ..container::Style::default()
                    }),
                column![
                    text("アカウント").size(18.0).font(FONT_SANS_BOLD).color(cs.on_surface),
                    text("YouTube Music・SoundCloud 同期").size(12.2).font(FONT_SANS).color(cs.on_surface_variant),
                ]
                .spacing(2)
                .width(Length::Fill),
                icon_svg(icons::CHEVRON_RIGHT, 20.0, cs.on_surface_variant),
            ]
            .spacing(12)
            .align_y(Alignment::Center),
            Space::new().height(6),
            container(
                column![
                    row![
                        text("YouTube Music").size(13.0).font(FONT_SANS_BOLD).color(cs.on_surface).width(Length::Fill),
                        text(ytm_sub).size(12.2).font(FONT_SANS).color(if auth.ytm_logged_in { cs.primary } else { cs.on_surface_variant }),
                    ],
                    row![
                        text("SoundCloud").size(13.0).font(FONT_SANS_BOLD).color(cs.on_surface).width(Length::Fill),
                        text(sc_sub).size(12.2).font(FONT_SANS).color(if auth.sc_logged_in { cs.primary } else { cs.on_surface_variant }),
                    ],
                ]
                .spacing(8),
            )
            .width(Length::Fill)
            .padding(14)
            .style(move |_| container::Style {
                background: Some(Background::Color(cs.surface_low)),
                border: Border { radius: 14.0.into(), ..Border::default() },
                ..container::Style::default()
            }),
            Space::new().height(4),
            pill_btn("アカウントを管理・追加".into(), Some(icons::ACCOUNT), false, true, cs, tw, Message::SelectSettingsCat(SettingsCat::Accounts)),
        ]
        .spacing(10),
    )
    .width(Length::Fill)
    .padding(20)
    .style(move |_| container::Style {
        background: Some(Background::Color(cs.surface_container)),
        border: Border { color: if ev { cs.outline_variant } else { Color::TRANSPARENT }, width: if ev { 1.0 } else { 0.0 }, radius: card_r.into() },
        ..container::Style::default()
    });

    // Category Bento Tile (`114px` tall, `44px` rounded icon badge, top-right chevron)
    let cat_tile = |ic: &'static str, title: &'static str, sub: String, badge_bg: Color, badge_fg: Color, cat: SettingsCat| -> Element<'a, Message> {
        button(
            column![
                row![
                    container(icon_svg(ic, 22.0, badge_fg))
                        .width(Length::Fixed(44.0))
                        .height(Length::Fixed(44.0))
                        .align_x(Alignment::Center)
                        .align_y(Alignment::Center)
                        .style(move |_| container::Style {
                            background: Some(Background::Color(badge_bg)),
                            border: Border { radius: 12.0.into(), ..Border::default() },
                            ..container::Style::default()
                        }),
                    Space::new().width(Length::Fill),
                    icon_svg(icons::CHEVRON_RIGHT, 18.0, cs.on_surface_variant),
                ]
                .align_y(Alignment::Center),
                Space::new().height(Length::Fill),
                text(title).size(15.5).font(FONT_SANS_BOLD).color(cs.on_surface),
                text(sub).size(12.0).font(FONT_SANS).color(cs.on_surface_variant).wrapping(text::Wrapping::None),
            ]
            .spacing(2)
            .height(Length::Fill),
        )
        .width(Length::Fill)
        .height(Length::Fixed(116.0))
        .padding(16)
        .style(move |_t, st| button::Style {
            background: Some(Background::Color(if matches!(st, button::Status::Hovered) { cs.surface_high } else { cs.surface_container })),
            text_color: cs.on_surface,
            border: Border { color: if ev { cs.outline_variant } else { Color::TRANSPARENT }, width: if ev { 1.0 } else { 0.0 }, radius: card_r.into() },
            shadow: Shadow::default(),
            snap: true,
        })
        .on_press(Message::SelectSettingsCat(cat))
        .into()
    };

    let theme_lbl = match prefs.app_theme { 1 => "Solid", 2 => "Everything", 3 => "Graphite", _ => "Material" };
    let eq_lbl = if prefs.eq_enabled { "オン • 10バンド" } else { "オフ • 10バンド" };
    let dc_lbl = if app.engine_state.discord.active { "接続済み" } else if prefs.dc_rpc { "待機中" } else { "オフ" };
    let pb_lbl = if prefs.dsee_enabled { "DSEE オン • 高音質" } else { "DSEE オフ • 高音質" };

    let about_tile = button(
        row![
            svg(icons::brand_handle()).width(Length::Fixed(44.0)).height(Length::Fixed(44.0)),
            column![
                text("Soniva について").size(15.5).font(FONT_SANS_BOLD).color(cs.on_surface),
                text(format!("FORM {} • 更新・リンク・初期設定", app.engine_state.version)).size(12.2).font(FONT_SANS).color(cs.on_surface_variant),
            ]
            .spacing(2)
            .width(Length::Fill),
            icon_svg(icons::CHEVRON_RIGHT, 20.0, cs.on_surface_variant),
        ]
        .spacing(14)
        .align_y(Alignment::Center),
    )
    .width(Length::Fill)
    .height(Length::Fixed(96.0))
    .padding(Padding::from([16, 18]))
    .style(move |_t, st| button::Style {
        background: Some(Background::Color(if matches!(st, button::Status::Hovered) { cs.surface_high } else { cs.surface_container })),
        text_color: cs.on_surface,
        border: Border { color: if ev { cs.outline_variant } else { Color::TRANSPARENT }, width: if ev { 1.0 } else { 0.0 }, radius: card_r.into() },
        shadow: Shadow::default(),
        snap: true,
    })
    .on_press(Message::SelectSettingsCat(SettingsCat::About));

    let grid = column![
        row![
            cat_tile(icons::DISCORD, "Discord 連携", dc_lbl.into(), cs.secondary_container, cs.on_secondary_container, SettingsCat::Discord),
            cat_tile(icons::PALETTE, "外観とテーマ", format!("{theme_lbl} • プレビュー"), cs.primary_container, cs.on_primary_container, SettingsCat::Appearance),
        ]
        .spacing(12),
        row![
            cat_tile(icons::NOTE, "再生と動作", pb_lbl.into(), cs.tertiary_container, cs.on_tertiary_container, SettingsCat::Playback),
            cat_tile(icons::EQUALIZER, "イコライザー", eq_lbl.into(), cs.primary_container, cs.on_primary_container, SettingsCat::Equalizer),
        ]
        .spacing(12),
        about_tile,
    ]
    .spacing(12);

    let wide = app.win_size.width >= 920.0;
    let body: Element<'a, Message> = if wide {
        row![
            container(account_card).width(Length::FillPortion(46)),
            container(grid).width(Length::FillPortion(54)),
        ]
        .spacing(16)
        .align_y(Alignment::Start)
        .into()
    } else {
        column![account_card, grid].spacing(14).into()
    };

    let page = column![
        text("設定").size(31.0).font(FONT_SANS_BOLD).color(cs.on_surface),
        body,
    ]
    .spacing(18)
    .max_width(if wide { 1040.0 } else { 720.0 })
    .width(Length::Fill);

    scrollable(
        container(page)
            .width(Length::Fill)
            .align_x(Alignment::Center)
            .padding(Padding { top: 54.0, right: 32.0, bottom: 112.0, left: 32.0 }),
    )
    .height(Length::Fill)
    .into()
}

/// Exact port of `AppearanceSplitScaffold` (`>=940px`: Left 44% pinned Dual Live Preview | Right 56% scrollable controls).
fn view_appearance_split<'a>(app: &'a App) -> Element<'a, Message> {
    let cs = app.active_core_scheme();
    let ps = app.active_player_scheme();
    let tw = app.active_app_weights();
    let pw = app.active_player_weights();
    let ev = tw.everything > 0.5;
    let card_r = tw.card_radius();
    let prefs = &app.engine_state.prefs;

    let preview_canvas = dual_preview_widget(
        DualPreviewCanvas {
            core_scheme: cs,
            player_scheme: ps,
            tw,
            pw,
            prefs,
            track_title: app.engine_state.current.as_ref().map(|s| s.t.clone()).unwrap_or_else(|| "新宝島".into()),
            track_artist: app.engine_state.current.as_ref().map(|s| s.display_artist()).unwrap_or_else(|| "サカナクション".into()),
            bpm_label: format!("{} BPM", app.live_bpm_val.unwrap_or(158.0).round() as i32),
            land_p: app.preview_land_spring.value,
            focus: app.preview_focus,
            focus_p: app.preview_focus_spring.value,
            anim_time: app.anim_time,
            spec: &app.spec_live,
        },
        if app.win_size.width >= 940.0 { (app.win_size.height - 230.0).clamp(260.0, 620.0) } else { 220.0 },
    );

    let mut overlay_btns = row![].spacing(6).align_y(Alignment::Center);
    if app.preview_focus != PreviewFocus::Full {
        overlay_btns = overlay_btns.push(pill_btn(
            "全体表示".into(),
            Some(icons::FULLSCREEN),
            false,
            true,
            cs,
            tw,
            Message::SetPreviewFocus(PreviewFocus::Full),
        ));
    }
    overlay_btns = overlay_btns.push(pill_btn(
        if app.preview_landscape { "横".into() } else { "縦".into() },
        Some(icons::ROTATE),
        false,
        false,
        cs,
        tw,
        Message::TogglePreviewOrientation,
    ));

    let preview_card = container(
        stack![
            container(preview_canvas).width(Length::Fill).height(Length::Fill).padding(12),
            container(overlay_btns)
                .width(Length::Fill)
                .height(Length::Fill)
                .align_x(Alignment::End)
                .align_y(Alignment::End)
                .padding(10),
        ],
    )
    .width(Length::Fill)
    .style(move |_| container::Style {
        background: Some(Background::Color(lerp_color(cs.surface_low, cs.surface_container, 0.5))),
        border: Border { color: if ev { cs.outline_variant } else { Color::TRANSPARENT }, width: if ev { 1.0 } else { 0.0 }, radius: card_r.into() },
        ..container::Style::default()
    });

    // Right column: all 6 Appearance control groups
    let cur_app_t = match prefs.app_theme { 1 => 1, 3 => 2, 2 => 3, _ => 0 };
    let cur_scale = prefs.desktop_ui_scale_idx.clamp(0, 2) as usize;
    let cur_mode = match prefs.theme_mode { 1 => 0, 2 => 1, _ => 2 };

    let mut app_grp = column![
        segment_block("デザインスタイル", &["Material", "Solid", "Graphite", "Everything"], cur_app_t, cs, tw, |i| {
            let v = match i { 1 => 1, 2 => 3, 3 => 2, _ => 0 };
            Message::SetPrefInt("app_theme", v)
        }),
        segment_block("UI スケール", &["100%", "116% (標準)", "128%"], cur_scale, cs, tw, |i| {
            Message::SetPrefInt("desktop_ui_scale_idx", i as i32)
        }),
        switch_row(icons::HOME, "タブのテキストを表示", "オフにすると下部タブバーをアイコンのみのコンパクト表示にします", prefs.desktop_show_tab_labels, cs, tw, Message::SetPrefBool("desktop_show_tab_labels", !prefs.desktop_show_tab_labels)),
    ];
    #[cfg(target_os = "windows")]
    {
        app_grp = app_grp.push(switch_row(
            icons::FULLSCREEN,
            "ウィンドウマネージャーの影響を受ける",
            "オフ（推奨）時は起動時の強制フルサイズ化やタイル配置を防ぎます",
            prefs.desktop_wm_managed,
            cs,
            tw,
            Message::SetPrefBool("desktop_wm_managed", !prefs.desktop_wm_managed),
        ));
    }

    let mut player_grp = column![
        segment_block("ジャケット表示", &["Material", "Solid", "Lean", "Everything"], prefs.player_art_theme.clamp(0, 3) as usize, cs, tw, |i| {
            Message::SetPrefIntAndFocus("player_art_theme", i as i32, PreviewFocus::Artwork)
        }),
        segment_block("コントロール", &["Material", "Solid", "Lean", "Everything"], prefs.player_ctrl_theme.clamp(0, 3) as usize, cs, tw, |i| {
            Message::SetPrefIntAndFocus("player_ctrl_theme", i as i32, PreviewFocus::Controls)
        }),
        switch_row(icons::EQUALIZER, "シークバーに音量波形を表示", "どのテーマでも曲の音量に合わせた分離波形を表示", prefs.seek_waveform, cs, tw, Message::SetPrefBoolAndFocus("seek_waveform", !prefs.seek_waveform, PreviewFocus::Controls)),
    ];
    if prefs.seek_waveform {
        player_grp = player_grp.push(segment_block("波形の配置", &["両方", "上側のみ", "下側のみ"], prefs.seek_waveform_pos.clamp(0, 2) as usize, cs, tw, |i| {
            Message::SetPrefIntAndFocus("seek_waveform_pos", i as i32, PreviewFocus::Controls)
        }));
    }
    player_grp = player_grp.push(switch_row(
        icons::SPARKLE,
        "オーディオスペクトラム",
        "再生画面の背景に音の周波数に合わせて動くバーを表示",
        prefs.spectrum_enabled,
        cs,
        tw,
        Message::SetPrefBoolAndFocus("spectrum_enabled", !prefs.spectrum_enabled, PreviewFocus::Spectrum),
    ));
    if prefs.spectrum_enabled {
        player_grp = player_grp
            .push(segment_block("スペクトラム配置", &["低音→高音", "中央音圧", "左右対称"], prefs.spectrum_layout.clamp(0, 2) as usize, cs, tw, |i| {
                Message::SetPrefIntAndFocus("spectrum_layout", i as i32, PreviewFocus::Spectrum)
            }))
            .push(switch_row(icons::SPARKLE, "モーションブラー残像", "3フレーム残像でスペクトラムを滑らかに描画", prefs.spectrum_motion_blur, cs, tw, Message::SetPrefBool("spectrum_motion_blur", !prefs.spectrum_motion_blur)));
    }

    let home_grp = column![
        segment_block("カテゴリの背景", &["なし", "アクセント", "グレー"], prefs.home_category_bg.clamp(0, 2) as usize, cs, tw, |i| {
            Message::SetPrefIntAndFocus("home_category_bg", i as i32, PreviewFocus::SpeedDial)
        }),
    ];

    let sd_grp = column![
        segment_block("縦の列数", &["1列", "2列", "3列", "4列"], (prefs.speed_dial_rows - 1).clamp(0, 3) as usize, cs, tw, |i| {
            Message::SetPrefIntAndFocus("speed_dial_rows", (i + 1) as i32, PreviewFocus::SpeedDial)
        }),
    ];

    let mut swatches = row![].spacing(8).padding(Padding::from([8, 18]));
    for &seed in &SEED_PALETTE {
        let sel = prefs.seed == seed;
        let col = argb_to_color(seed);
        let r = if sel { 12.0 } else { 18.0 };
        swatches = swatches.push(
            button(
                container(if sel { icon_svg(icons::CHECK, 16.0, Color::WHITE) } else { Space::new().width(0).height(0).into() })
                    .width(Length::Fill)
                    .height(Length::Fill)
                    .align_x(Alignment::Center)
                    .align_y(Alignment::Center),
            )
            .width(Length::Fixed(34.0))
            .height(Length::Fixed(34.0))
            .padding(0)
            .style(move |_t, _| button::Style {
                background: Some(Background::Color(col)),
                text_color: Color::WHITE,
                border: Border { color: if sel { Color::WHITE } else { Color::TRANSPARENT }, width: if sel { 2.0 } else { 0.0 }, radius: r.into() },
                shadow: Shadow::default(),
                snap: true,
            })
            .on_press(Message::SetPrefInt("seed", seed)),
        );
    }

    let color_grp = column![
        segment_block("カラーモード", &["ライト", "ダーク", "自動"], cur_mode, cs, tw, |i| {
            let v = match i { 0 => 1, 1 => 2, _ => 0 };
            Message::SetPrefInt("theme_mode", v)
        }),
        switch_row(icons::PALETTE, "ジャケットの色を適用", "再生中アートワークの色でアプリ全体を自動配色", prefs.dyn_player, cs, tw, Message::SetPrefBool("dyn_player", !prefs.dyn_player)),
        swatches,
    ];

    let fx_grp = column![
        switch_row(icons::SPARKLE, "マテリアルブラー", "タブや再生バー・通知チップなどにすりガラス透過を適用", prefs.blur, cs, tw, Message::SetPrefBool("blur", !prefs.blur)),
    ];

    let controls_scroll = scrollable(
        column![
            settings_group("アプリ全体のテーマ", app_grp.into(), cs, tw),
            settings_group("再生画面のテーマ", player_grp.into(), cs, tw),
            settings_group("ホーム画面", home_grp.into(), cs, tw),
            settings_group("スピードダイヤル", sd_grp.into(), cs, tw),
            settings_group("カラーとテーマ", color_grp.into(), cs, tw),
            settings_group("エフェクト", fx_grp.into(), cs, tw),
        ]
        .spacing(16)
        .padding(Padding { top: 0.0, right: 4.0, bottom: 112.0, left: 0.0 }),
    )
    .height(Length::Fill);

    let header = row![
        icon_btn(icons::BACK, 38.0, 20.0, cs.surface_high, cs.on_surface, 19.0, None, Message::PopSettingsCat),
        text("外観とテーマ").size(24.0).font(FONT_SANS_BOLD).color(cs.on_surface),
    ]
    .spacing(12)
    .align_y(Alignment::Center);

    if app.win_size.width >= 940.0 {
        row![
            column![header, preview_card]
                .spacing(14)
                .width(Length::FillPortion(44))
                .height(Length::Fill)
                .padding(Padding { top: 54.0, right: 0.0, bottom: 102.0, left: 28.0 }),
            container(controls_scroll)
                .width(Length::FillPortion(56))
                .height(Length::Fill)
                .padding(Padding { top: 54.0, right: 32.0, bottom: 0.0, left: 22.0 }),
        ]
        .height(Length::Fill)
        .into()
    } else {
        column![
            column![header, preview_card]
                .spacing(10)
                .padding(Padding { top: 54.0, right: 24.0, bottom: 12.0, left: 24.0 }),
            container(controls_scroll)
                .width(Length::Fill)
                .height(Length::Fill)
                .padding(Padding { top: 0.0, right: 24.0, bottom: 0.0, left: 24.0 }),
        ]
        .height(Length::Fill)
        .into()
    }
}

/// Exact port of `AccountsSettingsPage` — 100% inline expanding accordions, ZERO popups!
fn view_accounts_body<'a>(app: &'a App) -> Element<'a, Message> {
    let cs = app.active_core_scheme();
    let tw = app.active_app_weights();
    let ev = tw.everything > 0.5;
    let auth = &app.engine_state.auth;

    let mut saved_col = column![].spacing(6).padding(Padding::from([6, 16]));
    if auth.ytm_accounts.is_empty() {
        saved_col = saved_col.push(text("保存済みアカウントはありません").size(13.5).color(cs.on_surface_variant));
    } else {
        for acc in &auth.ytm_accounts {
            let active = auth.ytm_logged_in && acc.name == auth.ytm_name && acc.handle == auth.ytm_handle;
            let acc_id = acc.id.clone();
            let acc_del = acc.id.clone();
            saved_col = saved_col.push(
                container(
                    row![
                        container(icon_svg(icons::ACCOUNT, 20.0, if active { cs.on_primary_container } else { cs.on_surface_variant }))
                            .width(Length::Fixed(40.0))
                            .height(Length::Fixed(40.0))
                            .align_x(Alignment::Center)
                            .align_y(Alignment::Center)
                            .style(move |_| container::Style {
                                background: Some(Background::Color(if active { cs.primary_container } else { cs.surface_high })),
                                border: Border { radius: 20.0.into(), ..Border::default() },
                                ..container::Style::default()
                            }),
                        column![
                            text(if active { format!("{} • 使用中", acc.name) } else { acc.name.clone() }).size(14.5).font(FONT_SANS_BOLD).color(cs.on_surface),
                            text(acc.handle.as_str()).size(12.0).color(cs.on_surface_variant),
                        ]
                        .width(Length::Fill),
                        if !active {
                            pill_btn("切替".into(), None, false, true, cs, tw, Message::SwitchYtmAccount(acc_id))
                        } else {
                            icon_svg(icons::CHECK, 18.0, cs.primary)
                        },
                        icon_btn(icons::DELETE, 34.0, 17.0, Color::TRANSPARENT, cs.error, 17.0, None, Message::RemoveYtmAccount(acc_del)),
                    ]
                    .spacing(12)
                    .align_y(Alignment::Center),
                )
                .padding(Padding::from([8, 10]))
                .style(move |_| container::Style {
                    background: Some(Background::Color(if active { with_alpha(cs.primary_container, 0.28) } else { Color::TRANSPARENT })),
                    border: Border { radius: 14.0.into(), ..Border::default() },
                    ..container::Style::default()
                }),
            );
        }
    }
    if auth.sc_logged_in {
        saved_col = saved_col.push(
            row![
                text(format!("SoundCloud: {}", auth.sc_name)).size(14.0).font(FONT_SANS_BOLD).color(cs.on_surface).width(Length::Fill),
                pill_btn("ログアウト".into(), None, false, false, cs, tw, Message::LogoutSoundCloud),
            ]
            .padding(Padding::from([6, 10]))
            .align_y(Alignment::Center),
        );
    }

    let mut add_col = column![
        click_row(
            if app.accounts_dropdown_open { icons::DOWN } else { icons::ADD },
            "アカウントを追加".into(),
            "Google デバイス認証・YTM Cookie・SoundCloud トークン".into(),
            cs,
            Message::ToggleAccountsDropdown,
        ),
    ];

    if app.accounts_dropdown_open {
        let mut inner = column![
            row![
                pill_btn("Google デバイスログインを開始".into(), Some(icons::ACCOUNT), true, false, cs, tw, Message::StartGoogleDeviceLogin),
                if !auth.ytm_pending_code.is_empty() {
                    pill_btn("ブラウザで認証コードを入力".into(), Some(icons::OPEN_IN_NEW), false, true, cs, tw, Message::OpenExternalUrl(auth.ytm_pending_url.clone()))
                } else {
                    Space::new().width(0).into()
                },
            ]
            .spacing(10),
        ]
        .spacing(12)
        .padding(Padding::from([8, 18]));

        if !auth.ytm_pending_code.is_empty() {
            inner = inner.push(
                container(
                    row![
                        text("認証コード:").size(13.0).color(cs.on_surface_variant),
                        text(auth.ytm_pending_code.as_str()).size(22.0).font(FONT_MONO).color(cs.primary),
                    ]
                    .spacing(12)
                    .align_y(Alignment::Center),
                )
                .padding(14)
                .style(move |_| container::Style {
                    background: Some(Background::Color(cs.surface_low)),
                    border: Border { radius: 12.0.into(), ..Border::default() },
                    ..container::Style::default()
                }),
            );
        }

        let input_st = move |_t: &iced::Theme, _s: text_input::Status| text_input::Style {
            background: Background::Color(cs.surface_low),
            border: Border { color: if ev { cs.outline_variant } else { Color::TRANSPARENT }, width: if ev { 1.0 } else { 0.0 }, radius: 12.0.into() },
            icon: cs.on_surface_variant,
            placeholder: with_alpha(cs.on_surface_variant, 0.6),
            value: cs.on_surface,
            selection: with_alpha(cs.primary, 0.3),
        };

        inner = inner
            .push(text("YouTube Music Cookie ログイン").size(13.0).font(FONT_SANS_BOLD).color(cs.on_surface_variant))
            .push(
                row![
                    text_input("Cookie ヘッダーを貼り付け…", &app.ytm_cookie_input)
                        .on_input(Message::YtmCookieInput)
                        .size(13.5)
                        .padding(Padding::from([9, 12]))
                        .style(input_st),
                    pill_btn("ログイン".into(), None, true, false, cs, tw, Message::SubmitYtmCookie),
                ]
                .spacing(8),
            )
            .push(text("SoundCloud oauth_token ログイン").size(13.0).font(FONT_SANS_BOLD).color(cs.on_surface_variant))
            .push(
                row![
                    text_input("oauth_token を貼り付け…", &app.sc_token_input)
                        .on_input(Message::ScTokenInput)
                        .size(13.5)
                        .padding(Padding::from([9, 12]))
                        .style(input_st),
                    pill_btn("保存".into(), None, true, false, cs, tw, Message::SubmitScToken),
                ]
                .spacing(8),
            );
        add_col = add_col.push(inner);
    }

    column![
        settings_group("接続済みアカウント", saved_col.into(), cs, tw),
        settings_group("ログイン・アカウント追加", add_col.into(), cs, tw),
    ]
    .spacing(16)
    .into()
}

/// Exact port of `PlaybackSettingsPage` (Services, Audio/DSEE, Lyrics, Stream info).
fn view_playback_body<'a>(app: &'a App) -> Element<'a, Message> {
    let cs = app.active_core_scheme();
    let tw = app.active_app_weights();
    let p = &app.engine_state.prefs;

    let svc_grp = column![
        segment_block("サービス動作モード", &["切替", "すべて混ぜる", "単一"], p.service_mode.clamp(0, 2) as usize, cs, tw, |i| {
            Message::SetPrefInt("service_mode", i as i32)
        }),
        switch_row(icons::INFO, "ソースチップを表示", "曲の横に YTM / SC / ローカル バッジを表示", p.show_source_chip, cs, tw, Message::SetPrefBool("show_source_chip", !p.show_source_chip)),
        switch_row(icons::FOLDER, "ローカル音楽を有効にする", "オフにするとライブラリと検索からローカル項目を非表示にします", p.local_media_enabled, cs, tw, Message::SetPrefBool("local_media_enabled", !p.local_media_enabled)),
        click_row(icons::FOLDER, "ローカル音楽フォルダを追加".into(), format!("現在 {} 曲を認識", app.library.as_ref().map(|l| l.local_songs.len()).unwrap_or(0)), cs, Message::PickLocalFolder),
    ];

    let audio_grp = column![
        switch_row(icons::SPARKLE, "DSEE 高域補完エンジン", "圧縮音源の失われた高域倍音をリアルタイム補完", p.dsee_enabled, cs, tw, Message::SetPrefBool("dsee_enabled", !p.dsee_enabled)),
        segment_block("DSEE モード", &["ナチュラル", "クリア", "ダイナミック"], p.dsee_mode.clamp(0, 2) as usize, cs, tw, |i| {
            Message::SetPrefInt("dsee_mode", i as i32)
        }),
        click_row(icons::EQUALIZER, "10バンド イコライザーを開く".into(), if p.eq_enabled { "有効".into() } else { "無効".into() }, cs, Message::SelectSettingsCat(SettingsCat::Equalizer)),
        switch_row(icons::VOLUME_UP, "ラウドネスノーマライズ", "曲ごとの音量差を自動で均一化", p.normalize_audio, cs, tw, Message::SetPrefBool("normalize_audio", !p.normalize_audio)),
        switch_row(icons::NEXT, "曲末の無音をスキップ", "アウトロの長い無音を自動スキップして次の曲へ", p.skip_outro_silence, cs, tw, Message::SetPrefBool("skip_outro_silence", !p.skip_outro_silence)),
        segment_block("早送り・巻き戻し秒数", &["5秒", "10秒", "15秒", "30秒"], match p.seek_step_sec { 10 => 1, 15 => 2, 30 => 3, _ => 0 }, cs, tw, |i| {
            let v = match i { 1 => 10, 2 => 15, 3 => 30, _ => 5 };
            Message::SetPrefInt("seek_step_sec", v)
        }),
        switch_row(icons::CLOSE, "ウィンドウを閉じた時に再生停止", "終了時にヘッドレスオーディオを即座に停止", p.stop_on_task_kill, cs, tw, Message::SetPrefBool("stop_on_task_kill", !p.stop_on_task_kill)),
    ];

    let lyr_grp = column![
        switch_row(icons::LYRICS, "歌詞を中央揃えで表示", "オフ時は左揃えで表示します", p.lyrics_center_align, cs, tw, Message::SetPrefBool("lyrics_center_align", !p.lyrics_center_align)),
        segment_block("歌詞の文字サイズ", &["小 (26px)", "標準 (32px)", "大 (38px)", "特大 (44px)"], p.lyrics_font_size.clamp(0, 3) as usize, cs, tw, |i| {
            Message::SetPrefInt("lyrics_font_size", i as i32)
        }),
        click_row(icons::FOLDER, "ローカル .lrc / .txt 歌詞を読み込む".into(), "現在の曲に外部歌詞ファイルを割り当て".into(), cs, Message::PickLrcFile),
    ];

    let stream_grp = container(
        row![
            icon_svg(icons::SPARKLE, 20.0, cs.primary),
            column![
                text("PC 版ストリーム音質: 最高品質 32-bit float 固定").size(14.0).font(FONT_SANS_BOLD).color(cs.on_surface),
                text("PC 環境では常に最高ビットレート・高音質デコードパイプラインを使用します。").size(12.2).color(cs.on_surface_variant),
            ].spacing(2),
        ]
        .spacing(14)
        .align_y(Alignment::Center),
    )
    .padding(Padding::from([12, 18]));

    column![
        settings_group("音楽サービス", svc_grp.into(), cs, tw),
        settings_group("オーディオと再生", audio_grp.into(), cs, tw),
        settings_group("歌詞", lyr_grp.into(), cs, tw),
        settings_group("ストリームと品質", stream_grp.into(), cs, tw),
    ]
    .spacing(16)
    .into()
}

/// Exact port of `EqualizerSettingsPage` — PC Dedicated 980px 10-Band Studio Rack + 3-Col Preset Cards (ZERO modals!).
fn view_eq_studio_body<'a>(app: &'a App) -> Element<'a, Message> {
    let cs = app.active_core_scheme();
    let tw = app.active_app_weights();
    let ev = tw.everything > 0.5;
    let p = &app.engine_state.prefs;
    let card_r = tw.card_radius();

    let accent = EQ_COLORS[app.eq_color_idx % EQ_COLORS.len()];
    let eq_canvas = eq_widget(
        GraphicEqCanvas {
            bands: app.eq_bands,
            scheme: cs,
            accent,
            enabled: p.eq_enabled,
            curve_mode: p.eq_curve_mode,
            on_change: Box::new(Message::EqBandChanged),
        },
        256.0,
    );

    let mut swatches = row![].spacing(6).align_y(Alignment::Center);
    for (idx, &col) in EQ_COLORS.iter().enumerate() {
        let sel = app.eq_color_idx == idx;
        let sz = if sel { 24.0 } else { 19.0 };
        swatches = swatches.push(
            button(Space::new().width(Length::Fill).height(Length::Fill))
                .width(Length::Fixed(sz))
                .height(Length::Fixed(sz))
                .padding(0)
                .style(move |_t, _| button::Style {
                    background: Some(Background::Color(col)),
                    border: Border { color: if sel { Color::WHITE } else { Color::TRANSPARENT }, width: if sel { 2.0 } else { 0.0 }, radius: (sz * 0.5).into() },
                    text_color: Color::WHITE,
                    shadow: Shadow::default(),
                    snap: true,
                })
                .on_press(Message::EqColorPick(idx)),
        );
    }

    let mut readouts = row![].spacing(4).padding(Padding { top: 4.0, right: 10.0, bottom: 0.0, left: 32.0 });
    for i in 0..10 {
        let db = app.eq_bands[i];
        readouts = readouts.push(
            button(
                column![
                    text(format!("{db:+.1}")).size(11.0).font(FONT_MONO).color(if db.abs() > 0.1 { accent } else { cs.on_surface_variant }),
                    text(EQ_FREQ_LABELS[i]).size(10.0).font(FONT_MONO).color(cs.on_surface_variant),
                ]
                .align_x(Alignment::Center)
                .width(Length::Fill),
            )
            .width(Length::Fill)
            .padding(Padding::from([4, 2]))
            .style(move |_t, st| button::Style {
                background: if matches!(st, button::Status::Hovered) { Some(Background::Color(cs.surface_high)) } else { None },
                text_color: cs.on_surface,
                border: Border { radius: 8.0.into(), ..Border::default() },
                shadow: Shadow::default(),
                snap: true,
            })
            .on_press(Message::EqBandChanged(i, 0.0)),
        );
    }

    let rack = container(
        column![
            row![
                button(m3_switch_widget(p.eq_enabled, cs, tw))
                    .padding(0)
                    .style(move |_t, _| button::Style { background: None, text_color: cs.on_surface, border: Border::default(), shadow: Shadow::default(), snap: true })
                    .on_press(Message::SetPrefBool("eq_enabled", !p.eq_enabled)),
                container(
                    text_input("カスタム EQ 名…", &app.eq_custom_name)
                        .on_input(Message::EqCustomNameInput)
                        .size(15.0)
                        .font(FONT_SANS_BOLD)
                        .padding(Padding::from([7, 12]))
                        .style(move |_t, _| text_input::Style {
                            background: Background::Color(cs.surface_low),
                            border: Border { radius: 10.0.into(), ..Border::default() },
                            icon: cs.on_surface_variant,
                            placeholder: with_alpha(cs.on_surface_variant, 0.6),
                            value: cs.on_surface,
                            selection: with_alpha(accent, 0.3),
                        }),
                )
                .width(Length::Fixed(240.0)),
                Space::new().width(Length::Fill),
                pill_btn("新規保存".into(), Some(icons::ADD), true, false, cs, tw, Message::SaveCustomEq),
                pill_btn("0dB フラット".into(), Some(icons::REFRESH), false, false, cs, tw, Message::EqResetFlat),
            ]
            .spacing(10)
            .align_y(Alignment::Center),
            row![
                swatches,
                Space::new().width(Length::Fill),
                text("バンド値クリックで 0dB リセット").size(11.5).color(cs.on_surface_variant),
                container(m3_connected_group(&["1本ずつ", "曲線描き"], if p.eq_curve_mode { 1 } else { 0 }, cs, tw, |i| {
                    Message::SetPrefBool("eq_curve_mode", i == 1)
                }))
                .width(Length::Fixed(204.0)),
            ]
            .spacing(12)
            .align_y(Alignment::Center),
            container(eq_canvas)
                .width(Length::Fill)
                .padding(8)
                .style(move |_| container::Style {
                    background: Some(Background::Color(cs.surface_low)),
                    border: Border { radius: 16.0.into(), ..Border::default() },
                    ..container::Style::default()
                }),
            readouts,
        ]
        .spacing(12),
    )
    .width(Length::Fill)
    .padding(20)
    .style(move |_| container::Style {
        background: Some(Background::Color(cs.surface_container)),
        border: Border {
            color: if p.eq_enabled { with_alpha(accent, 0.48) } else if ev { cs.outline_variant } else { Color::TRANSPARENT },
            width: if p.eq_enabled || ev { 1.0 } else { 0.0 },
            radius: card_r.into(),
        },
        ..container::Style::default()
    });

    let mut out = column![rack].spacing(18);

    // 3-column Custom Presets Grid
    if !app.engine_state.eq_customs.is_empty() {
        let mut c_grid = column![].spacing(10);
        for chunk in app.engine_state.eq_customs.chunks(3) {
            let mut r = row![].spacing(10).width(Length::Fill);
            for pr in chunk {
                let col = EQ_COLORS[(pr.color_idx as usize) % EQ_COLORS.len()];
                let sel = p.eq_preset == pr.id;
                let id_pick = pr.id;
                let id_del = pr.id;
                r = r.push(
                    button(
                        column![
                            eq_mini_curve_widget(pr.bands.clone(), col, with_alpha(cs.on_surface, 0.14)),
                            row![
                                text(pr.name.as_str()).size(13.5).font(FONT_SANS_BOLD).color(cs.on_surface).width(Length::Fill),
                                icon_btn(icons::DELETE, 26.0, 14.0, Color::TRANSPARENT, cs.error, 13.0, None, Message::DeleteCustomEq(id_del)),
                            ].align_y(Alignment::Center),
                        ]
                        .spacing(8),
                    )
                    .width(Length::Fill)
                    .padding(12)
                    .style(move |_t, st| button::Style {
                        background: Some(Background::Color(if sel { with_alpha(col, 0.18) } else if matches!(st, button::Status::Hovered) { cs.surface_high } else { cs.surface_container })),
                        text_color: cs.on_surface,
                        border: Border { color: if sel { col } else if ev { cs.outline_variant } else { Color::TRANSPARENT }, width: if sel || ev { 1.2 } else { 0.0 }, radius: 16.0.into() },
                        shadow: Shadow::default(),
                        snap: true,
                    })
                    .on_press(Message::SelectEqPreset(id_pick)),
                );
            }
            for _ in chunk.len()..3 {
                r = r.push(Space::new().width(Length::Fill));
            }
            c_grid = c_grid.push(r);
        }
        out = out.push(text("マイカスタム").size(14.5).font(FONT_SANS_BOLD).color(cs.primary)).push(c_grid);
    }

    // 3-column Built-in Presets Grid (12 presets with mini curves!)
    let mut b_grid = column![].spacing(10);
    for chunk in app.engine_state.eq_builtins.chunks(3) {
        let mut r = row![].spacing(10).width(Length::Fill);
        for pr in chunk {
            let col = if pr.color != 0 { argb_to_color(pr.color) } else { cs.primary };
            let sel = p.eq_preset == pr.id;
            let id_pick = pr.id;
            r = r.push(
                button(
                    column![
                        eq_mini_curve_widget(pr.bands.clone(), col, with_alpha(cs.on_surface, 0.14)),
                        row![
                            text(pr.name.as_str()).size(13.5).font(FONT_SANS_BOLD).color(cs.on_surface).width(Length::Fill),
                            if sel { icon_svg(icons::CHECK, 16.0, col) } else { Space::new().width(16).into() },
                        ].align_y(Alignment::Center),
                    ]
                    .spacing(8),
                )
                .width(Length::Fill)
                .padding(12)
                .style(move |_t, st| button::Style {
                    background: Some(Background::Color(if sel { with_alpha(col, 0.18) } else if matches!(st, button::Status::Hovered) { cs.surface_high } else { cs.surface_container })),
                    text_color: cs.on_surface,
                    border: Border { color: if sel { col } else if ev { cs.outline_variant } else { Color::TRANSPARENT }, width: if sel || ev { 1.2 } else { 0.0 }, radius: 16.0.into() },
                    shadow: Shadow::default(),
                    snap: true,
                })
                .on_press(Message::SelectEqPreset(id_pick)),
            );
        }
        for _ in chunk.len()..3 {
            r = r.push(Space::new().width(Length::Fill));
        }
        b_grid = b_grid.push(r);
    }
    out = out.push(text("標準プリセット").size(14.5).font(FONT_SANS_BOLD).color(cs.primary)).push(b_grid);
    out.into()
}

/// Exact port of `DiscordSettingsPage` — Live `#1E1F22` Discord Rich Presence Card Preview + IPC status + toggles!
fn view_discord_body<'a>(app: &'a App) -> Element<'a, Message> {
    let cs = app.active_core_scheme();
    let tw = app.active_app_weights();
    let p = &app.engine_state.prefs;
    let dc = &app.engine_state.discord;
    let song = app.engine_state.current.as_ref();

    let dc_card = container(
        column![
            row![
                text("SONIVA を再生中").size(11.0).font(FONT_SANS_BOLD).color(Color::from_rgb8(0xB5, 0xBA, 0xC1)).width(Length::Fill),
                container(text(if dc.active { "IPC 接続中" } else { "未接続" }).size(10.5).font(FONT_MONO).color(if dc.active { Color::from_rgb8(0x57, 0xF2, 0x87) } else { Color::from_rgb8(0xB5, 0xBA, 0xC1) }))
                    .padding(Padding::from([2, 8]))
                    .style(|_| container::Style {
                        background: Some(Background::Color(Color::from_rgba(1.0, 1.0, 1.0, 0.08))),
                        border: Border { radius: 99.0.into(), ..Border::default() },
                        ..container::Style::default()
                    }),
            ],
            row![
                container(icon_svg(icons::DOUBLE_NOTE, 26.0, Color::WHITE))
                    .width(Length::Fixed(64.0))
                    .height(Length::Fixed(64.0))
                    .align_x(Alignment::Center)
                    .align_y(Alignment::Center)
                    .style(move |_| container::Style {
                        background: Some(Background::Color(Color::from_rgb8(0x2B, 0x2D, 0x31))),
                        border: Border { radius: 10.0.into(), ..Border::default() },
                        ..container::Style::default()
                    }),
                column![
                    text(if p.dc_show_title { song.map(|s| s.t.as_str()).unwrap_or("新宝島") } else { "Soniva Desktop" }).size(14.5).font(FONT_SANS_BOLD).color(Color::WHITE),
                    text(if p.dc_show_artist { song.map(|s| s.display_artist()).unwrap_or_else(|| "サカナクション".into()) } else { "音楽を再生中".into() }).size(12.5).color(Color::from_rgb8(0xDB, 0xDE, 0xE1)),
                    text(if p.dc_show_ts { "01:42 / 05:05" } else { "" }).size(11.5).font(FONT_MONO).color(Color::from_rgb8(0x94, 0x9B, 0xA4)),
                ]
                .spacing(3),
            ]
            .spacing(14)
            .align_y(Alignment::Center),
        ]
        .spacing(12),
    )
    .width(Length::Fill)
    .padding(18)
    .style(|_| container::Style {
        background: Some(Background::Color(Color::from_rgb8(0x1E, 0x1F, 0x22))),
        border: Border { color: Color::from_rgba(1.0, 1.0, 1.0, 0.08), width: 1.0, radius: 16.0.into() },
        ..container::Style::default()
    });

    let grp = column![
        switch_row(icons::DISCORD, "Discord Rich Presence", "ローカル Discord IPC 経由で再生中の曲をリアルタイム表示", p.dc_rpc, cs, tw, Message::SetPrefBool("dc_rpc", !p.dc_rpc)),
        switch_row(icons::NOTE, "曲名を表示", "アクティビティに曲名を表示", p.dc_show_title, cs, tw, Message::SetPrefBool("dc_show_title", !p.dc_show_title)),
        switch_row(icons::ACCOUNT, "アーティストを表示", "アクティビティにアーティスト名を表示", p.dc_show_artist, cs, tw, Message::SetPrefBool("dc_show_artist", !p.dc_show_artist)),
        switch_row(icons::PALETTE, "ジャケット画像を表示", "Large Image としてアートワークを送信", p.dc_show_art, cs, tw, Message::SetPrefBool("dc_show_art", !p.dc_show_art)),
        switch_row(icons::HISTORY, "再生経過時間を表示", "残り時間・プログレスバーを Discord に表示", p.dc_show_ts, cs, tw, Message::SetPrefBool("dc_show_ts", !p.dc_show_ts)),
    ];

    column![
        dc_card,
        settings_group("表示項目と接続", grp.into(), cs, tw),
    ]
    .spacing(16)
    .into()
}

/// Exact port of `AboutSonivaPage` — 88px Logo Hero (hold -> SUPERNOVA!), Bento Check Update / Cache, Links & Setup Wizard at bottom!
fn view_about_body<'a>(app: &'a App) -> Element<'a, Message> {
    let cs = app.active_core_scheme();
    let tw = app.active_app_weights();
    let ev = tw.everything > 0.5;
    let card_r = tw.card_radius();
    let p = &app.engine_state.prefs;

    // 88px Hero Logo — press & hold triggers SUPERNOVA Easter Egg (hides seamlessly when supernova active!)
    let logo_el: Element<'a, Message> = if app.supernova.active {
        Space::new().width(88).height(88).into()
    } else {
        mouse_area(
            container(svg(icons::brand_handle()).width(Length::Fixed(86.0)).height(Length::Fixed(86.0)))
                .width(Length::Fixed(88.0))
                .height(Length::Fixed(88.0))
                .align_x(Alignment::Center)
                .align_y(Alignment::Center),
        )
        .on_press(Message::StartSupernova)
        .into()
    };

    let hero = container(
        column![
            logo_el,
            text("Soniva").size(28.0).font(FONT_SANS_BOLD).color(cs.on_surface),
            container(
                text(format!("FORM {}", app.engine_state.version)).size(12.5).font(FONT_MONO).color(cs.on_primary_container),
            )
            .padding(Padding::from([5, 14]))
            .style(move |_| container::Style {
                background: Some(Background::Color(cs.primary_container)),
                border: Border { radius: 99.0.into(), ..Border::default() },
                ..container::Style::default()
            }),
            Space::new().height(6),
            row![
                column![
                    text("Rust + iced").size(14.0).font(FONT_SANS_BOLD).color(cs.on_surface),
                    text("wgpu / tiny-skia").size(11.5).color(cs.on_surface_variant),
                ].align_x(Alignment::Center).width(Length::Fill),
                column![
                    text("32-bit Float").size(14.0).font(FONT_SANS_BOLD).color(cs.on_surface),
                    text("DSEE + 10-Band EQ").size(11.5).color(cs.on_surface_variant),
                ].align_x(Alignment::Center).width(Length::Fill),
                column![
                    text("Win / Arch / Mac").size(14.0).font(FONT_SANS_BOLD).color(cs.on_surface),
                    text("Wayland / DX12 / Metal").size(11.5).color(cs.on_surface_variant),
                ].align_x(Alignment::Center).width(Length::Fill),
            ]
            .width(Length::Fill),
        ]
        .spacing(10)
        .align_x(Alignment::Center),
    )
    .width(Length::Fill)
    .padding(Padding::from([32, 24]))
    .style(move |_| container::Style {
        background: Some(Background::Gradient(iced::Gradient::Linear(
            iced::gradient::Linear::new(std::f32::consts::PI)
                .add_stop(0.0, lerp_color(cs.surface_container, cs.primary_container, 0.22))
                .add_stop(1.0, cs.surface_container),
        ))),
        border: Border { color: if ev { cs.outline_variant } else { Color::TRANSPARENT }, width: if ev { 1.0 } else { 0.0 }, radius: card_r.into() },
        ..container::Style::default()
    });

    // 2-Column Bento Tiles (`更新を確認` + `キャッシュをクリア`)
    let bento = row![
        button(
            column![
                icon_svg(icons::REFRESH, 22.0, cs.primary),
                Space::new().height(8),
                text("更新を確認").size(15.0).font(FONT_SANS_BOLD).color(cs.on_surface),
                text(app.engine_state.update.as_ref().map(|u| u.status.as_str()).unwrap_or("GitHub Releases")).size(12.0).color(cs.on_surface_variant),
            ]
        )
        .width(Length::Fill)
        .padding(20)
        .style(move |_t, st| button::Style {
            background: Some(Background::Color(if matches!(st, button::Status::Hovered) { cs.surface_high } else { cs.surface_container })),
            text_color: cs.on_surface,
            border: Border { color: if ev { cs.outline_variant } else { Color::TRANSPARENT }, width: if ev { 1.0 } else { 0.0 }, radius: card_r.into() },
            shadow: Shadow::default(),
            snap: true,
        })
        .on_press(Message::CheckUpdate),
        button(
            column![
                icon_svg(icons::DELETE, 22.0, cs.primary),
                Space::new().height(8),
                text("キャッシュをクリア").size(15.0).font(FONT_SANS_BOLD).color(cs.on_surface),
                text("アートワーク・一時キャッシュを削除").size(12.0).color(cs.on_surface_variant),
            ]
        )
        .width(Length::Fill)
        .padding(20)
        .style(move |_t, st| button::Style {
            background: Some(Background::Color(if matches!(st, button::Status::Hovered) { cs.surface_high } else { cs.surface_container })),
            text_color: cs.on_surface,
            border: Border { color: if ev { cs.outline_variant } else { Color::TRANSPARENT }, width: if ev { 1.0 } else { 0.0 }, radius: card_r.into() },
            shadow: Shadow::default(),
            snap: true,
        })
        .on_press(Message::ClearCache),
    ]
    .spacing(12);

    let upd_grp = column![
        switch_row(icons::SPARKLE, "起動時に自動アップデート確認", "GitHub Releases の最新 FORM バージョンを確認", p.auto_update_check, cs, tw, Message::SetPrefBool("auto_update_check", !p.auto_update_check)),
    ];

    // Mobile-parity Author Links + Setup Wizard at the very bottom!
    let links_grp = column![
        click_row(icons::OPEN_IN_NEW, "作者のウェブサイト".into(), "https://zerrrrro.vercel.app/g/".into(), cs, Message::OpenExternalUrl("https://zerrrrro.vercel.app/g/".into())),
        click_row(icons::OPEN_IN_NEW, "作者のGithub".into(), "https://github.com/SuperZero1288".into(), cs, Message::OpenExternalUrl("https://github.com/SuperZero1288".into())),
    ];

    let wizard_grp = column![
        click_row(icons::REFRESH, "初期設定ウィザードを開く".into(), "テーマや初期構成を最初から見直す".into(), cs, Message::OpenSetupWizard),
    ];

    column![
        hero,
        bento,
        settings_group("自動アップデート", upd_grp.into(), cs, tw),
        settings_group("リンク", links_grp.into(), cs, tw),
        settings_group("セットアップ", wizard_grp.into(), cs, tw),
    ]
    .spacing(16)
    .into()
}
