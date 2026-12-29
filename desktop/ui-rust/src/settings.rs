//! Mobile-Replicated Material 3 Expressive Settings UI:
//! - Settings Hub (`None`): ZERO left sidebar! Header `"設定"` + Unified Account Hero Card +
//!   2×2 Category Tiles (`外観とテーマ`, `再生と動作`, `イコライザー`, `Discord 連携`) + `Soniva について`.
//! - Directional `MotionBox` horizontal push/pop into clean Material 3 Expressive sub-pages,
//!   all wrapped in our 240 Hz `SmoothScroll::vertical`.

use crate::chrome::{icon_btn, icon_svg, m3_segmented, pill_btn};
use crate::material::{
    FONT_MONO, FONT_SANS_BOLD, GraphicEqCanvas, MaterialDualPreview, MaterialScheme,
    argb_to_color, dual_preview_widget, eq_mini_curve_widget, eq_widget, icons, lerp_color,
    switch_widget, with_alpha,
};
use crate::model::Song;
use crate::motion::{MotionBox, SmoothScroll};
use crate::{App, Message, SettingsPage};
use iced::widget::{Space, button, column, container, row, text, text_input};
use iced::{Alignment, Background, Border, Color, Element, Gradient, Length, Padding, gradient};
use std::f32::consts::PI;

pub const SEED_PALETTE: &[(&str, i32)] = &[
    ("パープル", 0xFF6750A4_u32 as i32),
    ("インディゴ", 0xFF3F51B5_u32 as i32),
    ("ブルー", 0xFF1976D2_u32 as i32),
    ("シアン", 0xFF00838F_u32 as i32),
    ("ティール", 0xFF00796B_u32 as i32),
    ("グリーン", 0xFF2E7D32_u32 as i32),
    ("アンバー", 0xFFEF6C00_u32 as i32),
    ("コーラル", 0xFFD84315_u32 as i32),
    ("ローズ", 0xFFC2185B_u32 as i32),
    ("モノクロ", 0xFF52525B_u32 as i32),
];

pub const EQ_BAND_LABELS: [&str; 10] = [
    "31Hz", "62Hz", "125Hz", "250Hz", "500Hz", "1kHz", "2kHz", "4kHz", "8kHz", "16kHz",
];

pub const EQ_CUSTOM_COLORS: &[u32] = &[
    0xFF6750A4, 0xFF1E88E5, 0xFF00897B, 0xFFEF6C00, 0xFFE91E63, 0xFFE53935, 0xFFFBC02D, 0xFF78909C,
];

pub fn view_settings<'a>(app: &'a App) -> Element<'a, Message> {
    let cs = app.active_core_scheme();
    let content: Element<'a, Message> = match app.settings_page {
        None => view_hub(app, cs),
        Some(page) => view_subpage(app, page, cs),
    };

    MotionBox::new(
        SmoothScroll::vertical(
            container(content)
                .width(Length::Fill)
                .padding(Padding { top: 8.0, right: 28.0, bottom: 20.0, left: 28.0 }),
        )
        .fade(cs.surface, 24.0, 58.0)
        .bar_color(with_alpha(cs.on_surface, 0.24)),
    )
    .offset(app.settings_slide_spring.value, 0.0)
    .into()
}

// ============================================================================
// Mobile-Replicated Settings Hub (Unified Account Hero + 2x2 Tiles + About)
// ============================================================================

fn view_hub<'a>(app: &'a App, cs: MaterialScheme) -> Element<'a, Message> {
    let auth = &app.engine_state.auth;
    let prefs = &app.engine_state.prefs;

    let acc_title = if auth.ytm_logged_in && !auth.ytm_name.is_empty() {
        auth.ytm_name.clone()
    } else if auth.sc_logged_in && !auth.sc_name.is_empty() {
        auth.sc_name.clone()
    } else {
        "アカウント連携".into()
    };
    let mut acc_parts = Vec::new();
    if auth.ytm_logged_in {
        acc_parts.push(if auth.ytm_handle.is_empty() { "YouTube Music 接続済".into() } else { format!("YTM {}", auth.ytm_handle) });
    }
    if auth.sc_logged_in {
        acc_parts.push(format!("SoundCloud: {}", auth.sc_name));
    }
    let acc_sub = if acc_parts.is_empty() {
        "YouTube Music・SoundCloud にサインインして同期".into()
    } else {
        acc_parts.join("  •  ")
    };

    let account_hero = button(
        row![
            container(icon_svg(icons::ACCOUNT, 28.0, cs.on_primary_container))
                .width(Length::Fixed(56.0))
                .height(Length::Fixed(56.0))
                .align_x(Alignment::Center)
                .align_y(Alignment::Center)
                .style(move |_| container::Style {
                    background: Some(Background::Color(cs.primary_container)),
                    border: Border { radius: 28.0.into(), ..Border::default() },
                    ..container::Style::default()
                }),
            column![
                text(acc_title).size(18.0).font(FONT_SANS_BOLD).color(cs.on_surface),
                text(acc_sub).size(13.0).color(cs.on_surface_variant),
            ]
            .spacing(3)
            .width(Length::Fill),
            icon_svg(icons::CHEVRON_RIGHT, 22.0, cs.on_surface_variant),
        ]
        .spacing(16)
        .align_y(Alignment::Center),
    )
    .width(Length::Fill)
    .padding(20)
    .style(move |_t, st| button::Style {
        background: Some(Background::Color(if matches!(st, button::Status::Hovered) {
            cs.surface_high
        } else {
            cs.surface_container
        })),
        text_color: cs.on_surface,
        border: Border { radius: 28.0.into(), ..Border::default() },
        ..button::Style::default()
    })
    .on_press(Message::OpenSettingsPage(Some(SettingsPage::Accounts)));

    let mode_lbl = match prefs.theme_mode { 1 => "ライト", 2 => "ダーク", _ => "自動" };
    let eq_lbl = if !prefs.eq_enabled {
        "オフ".into()
    } else {
        app.engine_state
            .eq_builtins
            .iter()
            .chain(app.engine_state.eq_customs.iter())
            .find(|e| e.id == prefs.eq_preset)
            .map(|e| e.name.clone())
            .unwrap_or_else(|| "カスタム".into())
    };
    let dc_lbl = if !prefs.dc_rpc {
        "オフ".into()
    } else if app.engine_state.discord.active {
        "Discord に接続済み".into()
    } else if !app.engine_state.discord.status.is_empty() {
        app.engine_state.discord.status.clone()
    } else {
        "待機中".into()
    };

    let tile = |title: &'static str, sub: String, ic: &str, bg_badge: Color, fg_badge: Color, page: SettingsPage| -> Element<'a, Message> {
        button(
            column![
                container(icon_svg(ic, 22.0, fg_badge))
                    .width(Length::Fixed(46.0))
                    .height(Length::Fixed(46.0))
                    .align_x(Alignment::Center)
                    .align_y(Alignment::Center)
                    .style(move |_| container::Style {
                        background: Some(Background::Color(bg_badge)),
                        border: Border { radius: 16.0.into(), ..Border::default() },
                        ..container::Style::default()
                    }),
                Space::new().height(12),
                text(title).size(16.5).font(FONT_SANS_BOLD).color(cs.on_surface),
                text(sub).size(12.5).color(cs.on_surface_variant),
            ]
            .spacing(3)
            .width(Length::Fill),
        )
        .width(Length::Fill)
        .padding(20)
        .style(move |_t, st| button::Style {
            background: Some(Background::Color(if matches!(st, button::Status::Hovered) {
                cs.surface_high
            } else {
                cs.surface_container
            })),
            text_color: cs.on_surface,
            border: Border { radius: 26.0.into(), ..Border::default() },
            ..button::Style::default()
        })
        .on_press(Message::OpenSettingsPage(Some(page)))
        .into()
    };

    let row1 = row![
        tile(
            "外観とテーマ",
            format!("Material 3 Expressive • {mode_lbl}"),
            icons::PALETTE,
            cs.primary_container,
            cs.on_primary_container,
            SettingsPage::Appearance,
        ),
        tile(
            "再生と動作",
            if prefs.dsee_enabled { "DSEE オン • 高音質" } else { "高音質 • 歌詞・ローカル" }.into(),
            icons::HEADPHONES,
            cs.secondary_container,
            cs.on_secondary_container,
            SettingsPage::Playback,
        ),
    ]
    .spacing(12);

    let row2 = row![
        tile(
            "イコライザー",
            format!("10バンド • {eq_lbl}"),
            icons::EQUALIZER,
            cs.tertiary_container,
            cs.on_tertiary_container,
            SettingsPage::Equalizer,
        ),
        tile(
            "Discord 連携",
            dc_lbl,
            icons::DISCORD,
            cs.primary_container,
            cs.on_primary_container,
            SettingsPage::Discord,
        ),
    ]
    .spacing(12);

    let upd_avail = app.engine_state.update.as_ref().map(|u| u.status == "available").unwrap_or(false);
    let about_card = button(
        row![
            container(icon_svg(icons::INFO, 22.0, cs.on_secondary_container))
                .width(Length::Fixed(46.0))
                .height(Length::Fixed(46.0))
                .align_x(Alignment::Center)
                .align_y(Alignment::Center)
                .style(move |_| container::Style {
                    background: Some(Background::Color(cs.secondary_container)),
                    border: Border { radius: 16.0.into(), ..Border::default() },
                    ..container::Style::default()
                }),
            column![
                text("Soniva について").size(16.0).font(FONT_SANS_BOLD).color(cs.on_surface),
                text(format!("FORM {} • 更新確認・リンク・初期設定", app.engine_state.version)).size(12.5).color(cs.on_surface_variant),
            ]
            .spacing(2)
            .width(Length::Fill),
            if upd_avail {
                container(text("更新あり").size(11.0).font(FONT_SANS_BOLD).color(cs.on_primary))
                    .padding(Padding::from([4, 10]))
                    .style(move |_| container::Style {
                        background: Some(Background::Color(cs.primary)),
                        border: Border { radius: 99.0.into(), ..Border::default() },
                        ..container::Style::default()
                    })
                    .into()
            } else {
                Element::from(Space::new().width(0))
            },
            icon_svg(icons::CHEVRON_RIGHT, 20.0, cs.on_surface_variant),
        ]
        .spacing(14)
        .align_y(Alignment::Center),
    )
    .width(Length::Fill)
    .padding(18)
    .style(move |_t, st| button::Style {
        background: Some(Background::Color(if matches!(st, button::Status::Hovered) {
            cs.surface_high
        } else {
            cs.surface_container
        })),
        text_color: cs.on_surface,
        border: Border { radius: 26.0.into(), ..Border::default() },
        ..button::Style::default()
    })
    .on_press(Message::OpenSettingsPage(Some(SettingsPage::About)));

    container(
        column![
            text("設定").size(28.0).font(FONT_SANS_BOLD).color(cs.on_surface),
            account_hero,
            row1,
            row2,
            about_card,
            Space::new().height(92),
        ]
        .spacing(14)
        .max_width(820.0)
        .width(Length::Fill),
    )
    .width(Length::Fill)
    .align_x(Alignment::Center)
    .into()
}

fn view_subpage<'a>(app: &'a App, page: SettingsPage, cs: MaterialScheme) -> Element<'a, Message> {
    let title = match page {
        SettingsPage::Appearance => "外観とテーマ",
        SettingsPage::Accounts => "アカウント連携",
        SettingsPage::Playback => "再生と動作",
        SettingsPage::Equalizer => "イコライザー",
        SettingsPage::Discord => "Discord 連携",
        SettingsPage::About => "Soniva について",
    };

    let head = row![
        icon_btn(icons::BACK, 40.0, 20.0, cs.surface_high, cs.on_surface, 20.0, Message::OpenSettingsPage(None)),
        text(title).size(24.0).font(FONT_SANS_BOLD).color(cs.on_surface),
    ]
    .spacing(12)
    .align_y(Alignment::Center);

    let body: Element<'a, Message> = match page {
        SettingsPage::Appearance => view_appearance(app, cs),
        SettingsPage::Accounts => view_accounts(app, cs),
        SettingsPage::Playback => view_playback(app, cs),
        SettingsPage::Equalizer => view_equalizer(app, cs),
        SettingsPage::Discord => view_discord(app, cs),
        SettingsPage::About => view_about(app, cs),
    };

    column![head, body, Space::new().height(92)]
        .spacing(18)
        .width(Length::Fill)
        .into()
}

// ============================================================================
// 1) Appearance (Live Material Dual Preview + Clean Material 3 Expressive Controls)
// ============================================================================

fn view_appearance<'a>(app: &'a App, cs: MaterialScheme) -> Element<'a, Message> {
    let ps = app.active_player_scheme();
    let prefs = &app.engine_state.prefs;
    let cur_title = app.engine_state.current.as_ref().map(|s| s.t.clone()).unwrap_or_else(|| "新宝島".into());
    let cur_artist = app.engine_state.current.as_ref().map(Song::display_artist).unwrap_or_else(|| "サカナクション".into());

    let preview_card = section_card(
        column![
            row![
                text("ライブプレビュー").size(15.0).font(FONT_SANS_BOLD).color(cs.on_surface),
                Space::new().width(Length::Fill),
                pill_btn(
                    if app.preview_landscape { "横表示" } else { "縦表示" }.into(),
                    Some(icons::ROTATE),
                    false,
                    true,
                    cs,
                    Message::TogglePreviewOrientation,
                ),
            ]
            .align_y(Alignment::Center),
            dual_preview_widget(
                MaterialDualPreview {
                    cs,
                    ps,
                    prefs,
                    title: cur_title,
                    artist: cur_artist,
                    land_p: app.preview_land_spring.value,
                    anim_time: app.anim_time,
                    spec: &app.spec_live,
                },
                340.0,
            ),
        ]
        .spacing(12),
        cs,
    );

    // Seed Color Swatches
    let mut swatches = row![].spacing(8).align_y(Alignment::Center);
    for &(_name, argb) in SEED_PALETTE {
        let sel = prefs.seed == argb;
        let col = argb_to_color(argb);
        swatches = swatches.push(
            button(
                container(if sel { icon_svg(icons::CHECK, 16.0, Color::WHITE) } else { Space::new().width(16).into() })
                    .width(Length::Fill)
                    .height(Length::Fill)
                    .align_x(Alignment::Center)
                    .align_y(Alignment::Center),
            )
            .width(Length::Fixed(34.0))
            .height(Length::Fixed(34.0))
            .padding(0)
            .style(move |_t, _s| button::Style {
                background: Some(Background::Color(col)),
                border: Border {
                    radius: 17.0.into(),
                    width: if sel { 2.5 } else { 0.0 },
                    color: cs.on_surface,
                },
                ..button::Style::default()
            })
            .on_press(Message::SetPrefInt("seed", argb)),
        );
    }

    let right_controls = column![
        section_card(
            column![
                text("カラー＆ライト・ダーク").size(15.5).font(FONT_SANS_BOLD).color(cs.on_surface),
                m3_segmented(
                    &["ライト", "ダーク", "自動"],
                    match prefs.theme_mode { 1 => 0, 2 => 1, _ => 2 },
                    cs,
                    |i| Message::SetPrefInt("theme_mode", match i { 0 => 1, 1 => 2, _ => 0 }),
                ),
                switch_row("ジャケットの色で自動配色", "再生中のアートワークから Material パレットを動的生成", prefs.dyn_player, cs, Message::SetPrefBool("dyn_player", !prefs.dyn_player)),
                text("アクセントシード").size(13.0).font(FONT_SANS_BOLD).color(cs.on_surface_variant),
                swatches,
            ]
            .spacing(12),
            cs,
        ),
        section_card(
            column![
                text("デスクトップ表示・ウィンドウ").size(15.5).font(FONT_SANS_BOLD).color(cs.on_surface),
                text("UI 表示スケール").size(13.0).font(FONT_SANS_BOLD).color(cs.on_surface_variant),
                m3_segmented(&["100%", "116%", "128%"], prefs.desktop_ui_scale_idx.clamp(0, 2) as usize, cs, |i| {
                    Message::SetPrefInt("desktop_ui_scale_idx", i as i32)
                }),
                switch_row("タブのテキストを表示", "オフにすると下部タブバーをアイコンのみのコンパクト表示にします", prefs.desktop_show_tab_labels, cs, Message::SetPrefBool("desktop_show_tab_labels", !prefs.desktop_show_tab_labels)),
                switch_row("ウィンドウマネージャーの影響を受ける", "オフ（推奨）時は Windows タイリング WM の強制フルサイズ化を防ぎます", prefs.desktop_wm_managed, cs, Message::SetPrefBool("desktop_wm_managed", !prefs.desktop_wm_managed)),
                switch_row("マテリアルブラー", "タブバーやチップにすりガラス風の透過グラデーションを適用", prefs.blur, cs, Message::SetPrefBool("blur", !prefs.blur)),
            ]
            .spacing(12),
            cs,
        ),
        section_card(
            column![
                text("再生画面・ホーム").size(15.5).font(FONT_SANS_BOLD).color(cs.on_surface),
                switch_row("シークバーに音量波形を表示", "曲の音量変化に合わせた分離型波形シークバーを表示", prefs.seek_waveform, cs, Message::SetPrefBool("seek_waveform", !prefs.seek_waveform)),
                if prefs.seek_waveform {
                    m3_segmented(&["中央", "下寄せ", "上寄せ"], prefs.seek_waveform_pos.clamp(0, 2) as usize, cs, |i| {
                        Message::SetPrefInt("seek_waveform_pos", i as i32)
                    })
                } else {
                    Space::new().height(0).into()
                },
                switch_row("オーディオスペクトラム", "再生画面の背景に 144Hz リアルタイム周波数バーを表示", prefs.spectrum_enabled, cs, Message::SetPrefBool("spectrum_enabled", !prefs.spectrum_enabled)),
                text("スピードダイヤル縦の列数").size(13.0).font(FONT_SANS_BOLD).color(cs.on_surface_variant),
                m3_segmented(&["1列", "2列", "3列", "4列"], (prefs.speed_dial_rows.clamp(1, 4) - 1) as usize, cs, |i| {
                    Message::SetPrefInt("speed_dial_rows", i as i32 + 1)
                }),
                text("ホームカテゴリの背景").size(13.0).font(FONT_SANS_BOLD).color(cs.on_surface_variant),
                m3_segmented(&["なし", "アクセント", "グレー"], prefs.home_category_bg.clamp(0, 2) as usize, cs, |i| {
                    Message::SetPrefInt("home_category_bg", i as i32)
                }),
            ]
            .spacing(12),
            cs,
        ),
    ]
    .spacing(14);

    if app.win_size.width >= 940.0 {
        row![
            container(preview_card).width(Length::FillPortion(44)),
            container(right_controls).width(Length::FillPortion(56)),
        ]
        .spacing(18)
        .align_y(Alignment::Start)
        .into()
    } else {
        column![preview_card, right_controls].spacing(14).into()
    }
}

// ============================================================================
// 2) Accounts (100% Inline Accordions — Zero Popups!)
// ============================================================================

fn view_accounts<'a>(app: &'a App, cs: MaterialScheme) -> Element<'a, Message> {
    let auth = &app.engine_state.auth;

    let mut ytm_col = column![
        row![
            text("YouTube Music").size(17.0).font(FONT_SANS_BOLD).color(cs.on_surface),
            Space::new().width(Length::Fill),
            if auth.ytm_logged_in {
                pill_btn("サインアウト".into(), None, false, false, cs, Message::LogoutYtm)
            } else {
                Element::from(Space::new().width(0))
            },
        ]
        .align_y(Alignment::Center),
        text(if auth.ytm_logged_in {
            format!("ログイン中: {} {}", auth.ytm_name, auth.ytm_handle)
        } else {
            "未ログイン（ログインすると高音質ストリームとライブラリ同期が使えます）".into()
        })
        .size(13.0)
        .color(cs.on_surface_variant),
    ]
    .spacing(10);

    // Inline Accordion 1: Saved Accounts
    if !auth.ytm_accounts.is_empty() {
        ytm_col = ytm_col.push(accordion_header(
            format!("保存済みアカウント ({})", auth.ytm_accounts.len()),
            app.acc_saved_open,
            cs,
            Message::ToggleAccSection(0),
        ));
        if app.acc_saved_open {
            for acc in &auth.ytm_accounts {
                ytm_col = ytm_col.push(
                    container(
                        row![
                            column![
                                text(acc.name.as_str()).size(14.0).font(FONT_SANS_BOLD).color(cs.on_surface),
                                text(acc.handle.as_str()).size(12.0).color(cs.on_surface_variant),
                            ]
                            .spacing(2)
                            .width(Length::Fill),
                            pill_btn("切替".into(), None, false, true, cs, Message::SwitchYtmAccount(acc.id.clone())),
                            icon_btn(icons::DELETE, 32.0, 16.0, Color::TRANSPARENT, cs.error, 16.0, Message::RemoveYtmAccount(acc.id.clone())),
                        ]
                        .spacing(8)
                        .align_y(Alignment::Center),
                    )
                    .padding(12)
                    .style(move |_| container::Style {
                        background: Some(Background::Color(cs.surface_high)),
                        border: Border { radius: 16.0.into(), ..Border::default() },
                        ..container::Style::default()
                    }),
                );
            }
        }
    }

    // Inline Accordion 2: Google Device Browser Login
    ytm_col = ytm_col.push(accordion_header("ブラウザで Google ログイン".into(), app.acc_google_open, cs, Message::ToggleAccSection(1)));
    if app.acc_google_open {
        if !auth.ytm_pending_code.is_empty() {
            ytm_col = ytm_col.push(
                container(
                    column![
                        text("ブラウザに下のコードを入力して認証を完了してください:").size(13.0).color(cs.on_surface_variant),
                        text(auth.ytm_pending_code.as_str()).size(26.0).font(FONT_MONO).color(cs.primary),
                        row![
                            pill_btn("認証ページを開く".into(), Some(icons::OPEN_IN_NEW), true, false, cs, Message::OpenExternalUrl(auth.ytm_pending_url.clone())),
                            pill_btn("キャンセル".into(), None, false, false, cs, Message::CancelYtmLogin),
                        ]
                        .spacing(8),
                    ]
                    .spacing(8),
                )
                .padding(14)
                .width(Length::Fill)
                .style(move |_| container::Style {
                    background: Some(Background::Color(cs.surface_high)),
                    border: Border { radius: 18.0.into(), ..Border::default() },
                    ..container::Style::default()
                }),
            );
        } else {
            ytm_col = ytm_col.push(pill_btn("Google ログインを開始".into(), Some(icons::ACCOUNT), true, false, cs, Message::StartYtmLogin));
        }
        if !auth.ytm_error.is_empty() {
            ytm_col = ytm_col.push(text(auth.ytm_error.as_str()).size(12.5).color(cs.error));
        }
    }

    // Inline Accordion 3: YTM Cookie Paste
    ytm_col = ytm_col.push(accordion_header("Cookie で直接ログイン".into(), app.acc_cookie_open, cs, Message::ToggleAccSection(2)));
    if app.acc_cookie_open {
        let cookie_in = text_input("SAPISID=...; __Secure-3PAPISID=... を貼り付け", &app.ytm_cookie_input)
            .on_input(Message::YtmCookieChanged)
            .size(13.0)
            .padding(Padding::from([10, 14]))
            .style(move |_t, _s| text_input::Style {
                background: Background::Color(cs.surface_high),
                border: Border { radius: 16.0.into(), ..Border::default() },
                icon: cs.on_surface_variant,
                placeholder: cs.on_surface_variant,
                value: cs.on_surface,
                selection: with_alpha(cs.primary, 0.35),
            });
        ytm_col = ytm_col.push(row![
            cookie_in,
            pill_btn("適用".into(), Some(icons::CHECK), true, false, cs, Message::SubmitYtmCookie),
        ].spacing(8).align_y(Alignment::Center));
    }

    // SoundCloud Section (Inline Accordion)
    let mut sc_col = column![
        row![
            text("SoundCloud").size(17.0).font(FONT_SANS_BOLD).color(cs.on_surface),
            Space::new().width(Length::Fill),
            if auth.sc_logged_in {
                pill_btn("連携解除".into(), None, false, false, cs, Message::LogoutSc)
            } else {
                Element::from(Space::new().width(0))
            },
        ]
        .align_y(Alignment::Center),
        text(if auth.sc_logged_in {
            format!("連携中: {}", auth.sc_name)
        } else {
            "OAuth トークンを貼り付けると SoundCloud のいいねを同期できます".into()
        })
        .size(13.0)
        .color(cs.on_surface_variant),
        accordion_header("OAuth トークンで連携".into(), app.acc_sc_open, cs, Message::ToggleAccSection(3)),
    ]
    .spacing(10);

    if app.acc_sc_open {
        let sc_in = text_input("oauth_token を貼り付け…", &app.sc_token_input)
            .on_input(Message::ScTokenChanged)
            .size(13.0)
            .padding(Padding::from([10, 14]))
            .style(move |_t, _s| text_input::Style {
                background: Background::Color(cs.surface_high),
                border: Border { radius: 16.0.into(), ..Border::default() },
                icon: cs.on_surface_variant,
                placeholder: cs.on_surface_variant,
                value: cs.on_surface,
                selection: with_alpha(cs.primary, 0.35),
            });
        sc_col = sc_col.push(row![
            sc_in,
            pill_btn("連携する".into(), Some(icons::CLOUD), true, false, cs, Message::SubmitScToken),
        ].spacing(8).align_y(Alignment::Center));
    }

    container(
        column![section_card(ytm_col, cs), section_card(sc_col, cs)]
            .spacing(14)
            .max_width(820.0)
            .width(Length::Fill),
    )
    .width(Length::Fill)
    .align_x(Alignment::Center)
    .into()
}

// ============================================================================
// 3) Playback, Sources, Local Folders, DSEE & Lyrics Settings
// ============================================================================

fn view_playback<'a>(app: &'a App, cs: MaterialScheme) -> Element<'a, Message> {
    let prefs = &app.engine_state.prefs;

    let mut local_card = column![
        text("ローカル音楽").size(16.0).font(FONT_SANS_BOLD).color(cs.on_surface),
        switch_row("ローカル音楽を有効にする", "オフにするとライブラリのローカルタブも非表示になります", prefs.local_media_enabled, cs, Message::SetPrefBool("local_media_enabled", !prefs.local_media_enabled)),
    ]
    .spacing(10);

    if prefs.local_media_enabled {
        local_card = local_card.push(row![
            pill_btn("フォルダを追加".into(), Some(icons::FOLDER), true, false, cs, Message::PickLocalFolder),
            pill_btn("音声ファイルを開く".into(), Some(icons::NOTE), false, true, cs, Message::PickLocalAudioFile),
        ].spacing(8));
        for dir in &app.engine_state.watched_dirs {
            local_card = local_card.push(
                container(
                    row![
                        icon_svg(icons::FOLDER, 16.0, cs.primary),
                        text(dir.as_str()).size(12.5).font(FONT_MONO).color(cs.on_surface).width(Length::Fill),
                        icon_btn(icons::DELETE, 30.0, 15.0, Color::TRANSPARENT, cs.error, 15.0, Message::RemoveLocalFolder(dir.clone())),
                    ]
                    .spacing(10)
                    .align_y(Alignment::Center),
                )
                .padding(Padding::from([8, 12]))
                .style(move |_| container::Style {
                    background: Some(Background::Color(cs.surface_high)),
                    border: Border { radius: 14.0.into(), ..Border::default() },
                    ..container::Style::default()
                }),
            );
        }
    }

    container(
        column![
            section_card(
                column![
                    text("ソース＆サービス").size(16.0).font(FONT_SANS_BOLD).color(cs.on_surface),
                    m3_segmented(&["単一サービス", "すべて混ぜる"], prefs.service_mode.clamp(0, 1) as usize, cs, |i| {
                        Message::SetPrefInt("service_mode", i as i32)
                    }),
                    if prefs.service_mode == 0 {
                        m3_segmented(&["YouTube Music", "SoundCloud"], prefs.single_service.clamp(0, 1) as usize, cs, |i| {
                            Message::SetPrefInt("single_service", i as i32)
                        })
                    } else {
                        Space::new().height(0).into()
                    },
                    switch_row("曲にソースバッジを表示", "YTM / SC / LOCAL チップをトラック行に表示", prefs.show_source_chip, cs, Message::SetPrefBool("show_source_chip", !prefs.show_source_chip)),
                ]
                .spacing(12),
                cs,
            ),
            section_card(local_card, cs),
            section_card(
                column![
                    text("高音質オーディオ・DSP").size(16.0).font(FONT_SANS_BOLD).color(cs.on_surface),
                    switch_row("DSEE 高域補完", "圧縮音源の失われた高音域をリアルタイム補完します", prefs.dsee_enabled, cs, Message::SetPrefBool("dsee_enabled", !prefs.dsee_enabled)),
                    if prefs.dsee_enabled {
                        m3_segmented(&["標準", "Extreme", "AI"], prefs.dsee_mode.clamp(0, 2) as usize, cs, |i| {
                            Message::SetPrefInt("dsee_mode", i as i32)
                        })
                    } else {
                        Space::new().height(0).into()
                    },
                    switch_row("音量ノーマライズ", "曲ごとの音量差を自動で抑えます", prefs.normalize_audio, cs, Message::SetPrefBool("normalize_audio", !prefs.normalize_audio)),
                    switch_row("アウトロの無音をスキップ", "曲末の長い無音区間を自動スキップ", prefs.skip_outro_silence, cs, Message::SetPrefBool("skip_outro_silence", !prefs.skip_outro_silence)),
                    text("シーク移動ステップ").size(13.0).font(FONT_SANS_BOLD).color(cs.on_surface_variant),
                    m3_segmented(&["5秒", "10秒", "15秒"], match prefs.seek_step_sec { 10 => 1, 15 => 2, _ => 0 }, cs, |i| {
                        Message::SetPrefInt("seek_step_sec", match i { 1 => 10, 2 => 15, _ => 5 })
                    }),
                    switch_row("アプリ終了時に再生を停止", "ウィンドウを閉じた時にオーディオエンジンを即座に終了", prefs.stop_on_task_kill, cs, Message::SetPrefBool("stop_on_task_kill", !prefs.stop_on_task_kill)),
                ]
                .spacing(12),
                cs,
            ),
            section_card(
                column![
                    text("歌詞表示").size(16.0).font(FONT_SANS_BOLD).color(cs.on_surface),
                    switch_row("歌詞を中央揃えにする", "同期歌詞・テキスト歌詞を中央揃えで表示", prefs.lyrics_center_align, cs, Message::SetPrefBool("lyrics_center_align", !prefs.lyrics_center_align)),
                    text("歌詞の文字サイズ").size(13.0).font(FONT_SANS_BOLD).color(cs.on_surface_variant),
                    m3_segmented(&["小", "中", "大", "特大"], prefs.lyrics_font_size.clamp(0, 3) as usize, cs, |i| {
                        Message::SetPrefInt("lyrics_font_size", i as i32)
                    }),
                ]
                .spacing(12),
                cs,
            ),
        ]
        .spacing(14)
        .max_width(820.0)
        .width(Length::Fill),
    )
    .width(Length::Fill)
    .align_x(Alignment::Center)
    .into()
}

// ============================================================================
// 4) 10-Band PC Graphic Equalizer Studio
// ============================================================================

fn view_equalizer<'a>(app: &'a App, cs: MaterialScheme) -> Element<'a, Message> {
    let prefs = &app.engine_state.prefs;

    let mut band_readouts = row![].spacing(4).width(Length::Fill);
    for (i, &lbl) in EQ_BAND_LABELS.iter().enumerate() {
        let db = app.eq_bands[i];
        band_readouts = band_readouts.push(
            column![
                text(format!("{:+.1}", db)).size(10.5).font(FONT_MONO).color(if db.abs() > 0.1 { cs.primary } else { cs.on_surface_variant }),
                text(lbl).size(10.5).font(FONT_MONO).color(cs.on_surface_variant),
            ]
            .spacing(2)
            .width(Length::Fill)
            .align_x(Alignment::Center),
        );
    }

    let studio_card = section_card(
        column![
            row![
                switch_row("10バンド イコライザー", "ドラッグで周波数カーブをリアルタイム調整", prefs.eq_enabled, cs, Message::SetPrefBool("eq_enabled", !prefs.eq_enabled)),
            ],
            row![
                pill_btn(
                    if prefs.eq_curve_mode { "フリーハンドカーブ: ON" } else { "バンド個別ドラッグ" }.into(),
                    Some(icons::EQUALIZER),
                    false,
                    prefs.eq_curve_mode,
                    cs,
                    Message::SetPrefBool("eq_curve_mode", !prefs.eq_curve_mode),
                ),
                Space::new().width(Length::Fill),
                pill_btn("フラットに戻す".into(), Some(icons::REFRESH), false, false, cs, Message::ResetEqFlat),
            ]
            .spacing(8),
            eq_widget(
                GraphicEqCanvas {
                    bands: app.eq_bands,
                    cs,
                    accent: cs.primary,
                    enabled: prefs.eq_enabled,
                    curve_mode: prefs.eq_curve_mode,
                    on_change: Box::new(Message::EqBandChanged),
                },
                260.0,
            ),
            band_readouts,
        ]
        .spacing(12),
        cs,
    );

    // Inline Save Custom Preset Bar
    let mut color_dots = row![].spacing(6).align_y(Alignment::Center);
    for (ci, &hex) in EQ_CUSTOM_COLORS.iter().enumerate() {
        let sel = app.eq_new_color_idx == ci;
        let col = Color::from_rgb8(((hex >> 16) & 0xFF) as u8, ((hex >> 8) & 0xFF) as u8, (hex & 0xFF) as u8);
        color_dots = color_dots.push(
            button(Space::new().width(24).height(24))
                .padding(0)
                .style(move |_t, _s| button::Style {
                    background: Some(Background::Color(col)),
                    border: Border { radius: 12.0.into(), width: if sel { 2.5 } else { 0.0 }, color: cs.on_surface },
                    ..button::Style::default()
                })
                .on_press(Message::SetEqNewColorIdx(ci)),
        );
    }

    let save_custom_card = section_card(
        column![
            text("現在のカーブをカスタムプリセットとして保存").size(15.0).font(FONT_SANS_BOLD).color(cs.on_surface),
            row![
                text_input("プリセット名（例: 低音ブースト）", &app.eq_new_name)
                    .on_input(Message::EqNewNameChanged)
                    .on_submit(Message::CreateCustomEq)
                    .size(13.5)
                    .padding(Padding::from([10, 14]))
                    .style(move |_t, _s| text_input::Style {
                        background: Background::Color(cs.surface_high),
                        border: Border { radius: 18.0.into(), ..Border::default() },
                        icon: cs.on_surface_variant,
                        placeholder: cs.on_surface_variant,
                        value: cs.on_surface,
                        selection: with_alpha(cs.primary, 0.35),
                    }),
                pill_btn("保存".into(), Some(icons::ADD), true, false, cs, Message::CreateCustomEq),
            ]
            .spacing(10)
            .align_y(Alignment::Center),
            color_dots,
        ]
        .spacing(10),
        cs,
    );

    // Preset Grid (Builtins + Customs)
    let all_presets: Vec<(bool, &crate::model::EqPresetInfo)> = app
        .engine_state
        .eq_customs
        .iter()
        .map(|p| (true, p))
        .chain(app.engine_state.eq_builtins.iter().map(|p| (false, p)))
        .collect();

    let cols = if app.win_size.width >= 940.0 { 3usize } else { 2usize };
    let mut preset_grid = column![].spacing(10);
    for chunk in all_presets.chunks(cols) {
        let mut r = row![].spacing(10);
        for &(is_custom, preset) in chunk {
            let active = prefs.eq_enabled && prefs.eq_preset == preset.id;
            let p_col = if preset.color != 0 { argb_to_color(preset.color) } else { cs.primary };
            let card = container(
                column![
                    row![
                        text(preset.name.as_str()).size(14.0).font(FONT_SANS_BOLD).color(if active { cs.on_primary_container } else { cs.on_surface }),
                        Space::new().width(Length::Fill),
                        if is_custom {
                            icon_btn(icons::DELETE, 28.0, 14.0, Color::TRANSPARENT, cs.error, 14.0, Message::DeleteCustomEq(preset.id))
                        } else {
                            Space::new().width(0).into()
                        },
                    ]
                    .align_y(Alignment::Center),
                    eq_mini_curve_widget(preset.bands.clone(), p_col, with_alpha(cs.on_surface, 0.14)),
                ]
                .spacing(6),
            )
            .width(Length::Fill)
            .padding(14)
            .style(move |_| container::Style {
                background: Some(Background::Color(if active { cs.primary_container } else { cs.surface_container })),
                border: Border { radius: 22.0.into(), ..Border::default() },
                ..container::Style::default()
            });
            r = r.push(
                button(card)
                    .width(Length::Fill)
                    .padding(0)
                    .style(|_t, _s| button::Style { background: None, ..button::Style::default() })
                    .on_press(Message::SelectEqPreset(preset.id, preset.bands.clone())),
            );
        }
        for _ in chunk.len()..cols {
            r = r.push(Space::new().width(Length::Fill));
        }
        preset_grid = preset_grid.push(r);
    }

    container(
        column![studio_card, save_custom_card, text("プリセット").size(16.5).font(FONT_SANS_BOLD).color(cs.on_surface), preset_grid]
            .spacing(14)
            .max_width(980.0)
            .width(Length::Fill),
    )
    .width(Length::Fill)
    .align_x(Alignment::Center)
    .into()
}

// ============================================================================
// 5) Discord Rich Presence (Live #1E1F22 Preview Card + IPC Controls)
// ============================================================================

fn view_discord<'a>(app: &'a App, cs: MaterialScheme) -> Element<'a, Message> {
    let prefs = &app.engine_state.prefs;
    let cur = app.engine_state.current.as_ref();
    let dc_bg = Color::from_rgb8(0x1E, 0x1F, 0x22);
    let dc_card = Color::from_rgb8(0x2B, 0x2D, 0x31);
    let dc_fg = Color::from_rgb8(0xF2, 0xF3, 0xF5);
    let dc_sub = Color::from_rgb8(0xB5, 0xBA, 0xC1);

    let act_header = match prefs.dc_act_mode {
        1 => cur.map(|s| s.t.as_str()).unwrap_or("Soniva"),
        2 => "アーティスト名",
        3 if !prefs.dc_act_name.is_empty() => prefs.dc_act_name.as_str(),
        _ => "Soniva",
    };

    let preview = container(
        column![
            text(format!("Listening to {act_header}")).size(11.5).font(FONT_SANS_BOLD).color(dc_sub),
            row![
                if prefs.dc_show_art {
                    cur.map(|s| crate::screens::art_thumb(app, &s.th, 64.0, 12.0, cs))
                        .unwrap_or_else(|| crate::screens::art_thumb(app, "", 64.0, 12.0, cs))
                } else {
                    Space::new().width(0).into()
                },
                column![
                    if prefs.dc_show_title {
                        text(cur.map(|s| s.t.as_str()).unwrap_or("新宝島")).size(14.5).font(FONT_SANS_BOLD).color(dc_fg)
                    } else {
                        text("Soniva Desktop").size(14.5).font(FONT_SANS_BOLD).color(dc_fg)
                    },
                    if prefs.dc_show_artist {
                        text(cur.map(Song::display_artist).unwrap_or_else(|| "サカナクション".into())).size(12.5).color(dc_sub)
                    } else {
                        text("").size(1.0)
                    },
                    if prefs.dc_show_ts {
                        text("01:24 / 05:05").size(11.5).font(FONT_MONO).color(dc_sub)
                    } else {
                        text("").size(1.0)
                    },
                ]
                .spacing(3),
            ]
            .spacing(14)
            .align_y(Alignment::Center),
        ]
        .spacing(10),
    )
    .width(Length::Fill)
    .padding(18)
    .style(move |_| container::Style {
        background: Some(Background::Color(dc_bg)),
        border: Border { radius: 22.0.into(), width: 1.0, color: dc_card },
        ..container::Style::default()
    });

    container(
        column![
            preview,
            section_card(
                column![
                    row![
                        column![
                            text("ローカル Discord IPC ステータス").size(15.0).font(FONT_SANS_BOLD).color(cs.on_surface),
                            text(if app.engine_state.discord.status.is_empty() { "待機中" } else { app.engine_state.discord.status.as_str() }).size(12.5).color(cs.on_surface_variant),
                        ].spacing(2).width(Length::Fill),
                        pill_btn("再接続".into(), Some(icons::REFRESH), false, true, cs, Message::ReconnectDiscord),
                    ].align_y(Alignment::Center),
                    switch_row("Discord Rich Presence を有効にする", "ローカル Discord クライアントに再生中の曲を表示", prefs.dc_rpc, cs, Message::SetPrefBool("dc_rpc", !prefs.dc_rpc)),
                    text("アクティビティ見出し").size(13.0).font(FONT_SANS_BOLD).color(cs.on_surface_variant),
                    m3_segmented(&["Soniva", "曲名", "アーティスト", "カスタム"], prefs.dc_act_mode.clamp(0, 3) as usize, cs, |i| {
                        Message::SetPrefInt("dc_act_mode", i as i32)
                    }),
                    if prefs.dc_act_mode == 3 {
                        text_input("カスタム表示名…", &app.dc_custom_name)
                            .on_input(Message::DiscordCustomNameChanged)
                            .on_submit(Message::ApplyDiscordCustomName)
                            .size(13.5)
                            .padding(Padding::from([10, 14]))
                            .style(move |_t, _s| text_input::Style {
                                background: Background::Color(cs.surface_high),
                                border: Border { radius: 16.0.into(), ..Border::default() },
                                icon: cs.on_surface_variant,
                                placeholder: cs.on_surface_variant,
                                value: cs.on_surface,
                                selection: with_alpha(cs.primary, 0.35),
                            })
                            .into()
                    } else {
                        Element::from(Space::new().height(0))
                    },
                    switch_row("ジャケット画像を表示", "", prefs.dc_show_art, cs, Message::SetPrefBool("dc_show_art", !prefs.dc_show_art)),
                    switch_row("曲名を表示", "", prefs.dc_show_title, cs, Message::SetPrefBool("dc_show_title", !prefs.dc_show_title)),
                    switch_row("アーティスト名を表示", "", prefs.dc_show_artist, cs, Message::SetPrefBool("dc_show_artist", !prefs.dc_show_artist)),
                    switch_row("アルバム名を表示", "", prefs.dc_show_album, cs, Message::SetPrefBool("dc_show_album", !prefs.dc_show_album)),
                    switch_row("再生時間の進捗を表示", "", prefs.dc_show_ts, cs, Message::SetPrefBool("dc_show_ts", !prefs.dc_show_ts)),
                ]
                .spacing(12),
                cs,
            ),
        ]
        .spacing(14)
        .max_width(820.0)
        .width(Length::Fill),
    )
    .width(Length::Fill)
    .align_x(Alignment::Center)
    .into()
}

// ============================================================================
// 6) About Soniva (Hero Card + Update/Cache Bento + Author Links + Setup Wizard)
// ============================================================================

fn view_about<'a>(app: &'a App, cs: MaterialScheme) -> Element<'a, Message> {
    let prefs = &app.engine_state.prefs;
    let hero_grad = gradient::Linear::new(PI * 0.75)
        .add_stop(0.0, lerp_color(cs.surface_container, cs.primary_container, 0.45))
        .add_stop(1.0, cs.surface_container);

    let hero = container(
        row![
            iced::widget::svg(icons::brand_handle()).width(Length::Fixed(84.0)).height(Length::Fixed(84.0)),
            column![
                text("Soniva Desktop").size(26.0).font(FONT_SANS_BOLD).color(cs.on_surface),
                container(text(format!("FORM {} • {}", app.engine_state.version, app.engine_state.os)).size(12.0).font(FONT_MONO).color(cs.on_primary_container))
                    .padding(Padding::from([4, 12]))
                    .style(move |_| container::Style {
                        background: Some(Background::Color(cs.primary_container)),
                        border: Border { radius: 99.0.into(), ..Border::default() },
                        ..container::Style::default()
                    }),
                text("Material 3 Expressive Native GPU UI + Headless Audio Engine").size(12.5).color(cs.on_surface_variant),
            ]
            .spacing(6),
        ]
        .spacing(20)
        .align_y(Alignment::Center),
    )
    .width(Length::Fill)
    .padding(24)
    .style(move |_| container::Style {
        background: Some(Background::Gradient(Gradient::Linear(hero_grad))),
        border: Border { radius: 28.0.into(), ..Border::default() },
        ..container::Style::default()
    });

    let upd_status = app
        .engine_state
        .update
        .as_ref()
        .map(|u| match u.status.as_str() {
            "available" => format!("最新版 {} が利用可能", if u.tag.is_empty() { &u.latest } else { &u.tag }),
            "up_to_date" => "最新バージョンです".into(),
            "error" => format!("確認エラー: {}", u.error),
            _ => "GitHub Releases を確認".into(),
        })
        .unwrap_or_else(|| "GitHub Releases で更新を確認".into());

    let bento = row![
        section_card(
            column![
                text("アップデート").size(15.5).font(FONT_SANS_BOLD).color(cs.on_surface),
                text(upd_status).size(12.5).color(cs.on_surface_variant),
                pill_btn("今すぐ確認".into(), Some(icons::REFRESH), true, false, cs, Message::CheckUpdates),
            ]
            .spacing(10),
            cs,
        ),
        section_card(
            column![
                text("キャッシュ管理").size(15.5).font(FONT_SANS_BOLD).color(cs.on_surface),
                text("アートワークとパレットキャッシュを削除").size(12.5).color(cs.on_surface_variant),
                pill_btn("キャッシュを削除".into(), Some(icons::DELETE), false, true, cs, Message::ClearCache),
            ]
            .spacing(10),
            cs,
        ),
    ]
    .spacing(12);

    let link_row = |label: &'static str, url: &'static str| -> Element<'a, Message> {
        button(
            row![
                column![
                    text(label).size(14.5).font(FONT_SANS_BOLD).color(cs.on_surface),
                    text(url).size(12.0).font(FONT_MONO).color(cs.on_surface_variant),
                ]
                .spacing(2)
                .width(Length::Fill),
                icon_svg(icons::OPEN_IN_NEW, 18.0, cs.primary),
            ]
            .align_y(Alignment::Center),
        )
        .width(Length::Fill)
        .padding(Padding::from([12, 14]))
        .style(move |_t, st| button::Style {
            background: Some(Background::Color(if matches!(st, button::Status::Hovered) {
                cs.surface_high
            } else {
                Color::TRANSPARENT
            })),
            border: Border { radius: 16.0.into(), ..Border::default() },
            ..button::Style::default()
        })
        .on_press(Message::OpenExternalUrl(url.into()))
        .into()
    };

    let wizard_btn = button(
        row![
            container(icon_svg(icons::SPARKLE, 20.0, cs.on_primary_container))
                .width(Length::Fixed(42.0))
                .height(Length::Fixed(42.0))
                .align_x(Alignment::Center)
                .align_y(Alignment::Center)
                .style(move |_| container::Style {
                    background: Some(Background::Color(cs.primary_container)),
                    border: Border { radius: 14.0.into(), ..Border::default() },
                    ..container::Style::default()
                }),
            column![
                text("初期設定ウィザードを開く").size(15.0).font(FONT_SANS_BOLD).color(cs.on_surface),
                text("テーマや初期設定をもう一度やり直します").size(12.5).color(cs.on_surface_variant),
            ]
            .spacing(2)
            .width(Length::Fill),
            icon_svg(icons::CHEVRON_RIGHT, 20.0, cs.on_surface_variant),
        ]
        .spacing(12)
        .align_y(Alignment::Center),
    )
    .width(Length::Fill)
    .padding(16)
    .style(move |_t, st| button::Style {
        background: Some(Background::Color(if matches!(st, button::Status::Hovered) {
            cs.surface_high
        } else {
            cs.surface_container
        })),
        border: Border { radius: 24.0.into(), ..Border::default() },
        ..button::Style::default()
    })
    .on_press(Message::OpenInitialSetup);

    container(
        column![
            hero,
            bento,
            section_card(
                switch_row("起動時にアップデートを自動確認", "新しいリリースがあれば通知チップでお知らせします", prefs.auto_update_check, cs, Message::SetPrefBool("auto_update_check", !prefs.auto_update_check)),
                cs,
            ),
            section_card(
                column![
                    text("リンク").size(15.5).font(FONT_SANS_BOLD).color(cs.on_surface),
                    link_row("作者ホームページ (ZErrrrrO)", "https://zerrrrro.vercel.app/g/"),
                    link_row("Soniva GitHub リポジトリ", "https://github.com/SuperZero1288/Soniva"),
                    link_row("GitHub プロフィール (@SuperZero1288)", "https://github.com/SuperZero1288"),
                ]
                .spacing(4),
                cs,
            ),
            wizard_btn,
        ]
        .spacing(14)
        .max_width(820.0)
        .width(Length::Fill),
    )
    .width(Length::Fill)
    .align_x(Alignment::Center)
    .into()
}

// ============================================================================
// Shared Settings Helpers
// ============================================================================

fn section_card<'a>(inner: impl Into<Element<'a, Message>>, cs: MaterialScheme) -> Element<'a, Message> {
    container(inner)
        .width(Length::Fill)
        .padding(20)
        .style(move |_| container::Style {
            background: Some(Background::Color(cs.surface_container)),
            border: Border { radius: 26.0.into(), ..Border::default() },
            ..container::Style::default()
        })
        .into()
}

fn switch_row<'a>(
    title: &'static str,
    subtitle: &'static str,
    checked: bool,
    cs: MaterialScheme,
    msg: Message,
) -> Element<'a, Message> {
    let mut left = column![text(title).size(14.5).font(FONT_SANS_BOLD).color(cs.on_surface)].spacing(2);
    if !subtitle.is_empty() {
        left = left.push(text(subtitle).size(12.0).color(cs.on_surface_variant));
    }
    button(
        row![left.width(Length::Fill), switch_widget(checked, cs)]
            .spacing(12)
            .align_y(Alignment::Center),
    )
    .width(Length::Fill)
    .padding(Padding::from([4, 2]))
    .style(|_t, _s| button::Style { background: None, ..button::Style::default() })
    .on_press(msg)
    .into()
}

fn accordion_header<'a>(
    title: String,
    open: bool,
    cs: MaterialScheme,
    msg: Message,
) -> Element<'a, Message> {
    button(
        row![
            text(title).size(14.0).font(FONT_SANS_BOLD).color(cs.on_surface),
            Space::new().width(Length::Fill),
            icon_svg(if open { icons::DOWN } else { icons::CHEVRON_RIGHT }, 18.0, cs.on_surface_variant),
        ]
        .align_y(Alignment::Center),
    )
    .width(Length::Fill)
    .padding(Padding::from([11, 14]))
    .style(move |_t, st| button::Style {
        background: Some(Background::Color(if matches!(st, button::Status::Hovered) {
            cs.surface_highest
        } else {
            cs.surface_high
        })),
        border: Border { radius: 16.0.into(), ..Border::default() },
        ..button::Style::default()
    })
    .on_press(msg)
    .into()
}
