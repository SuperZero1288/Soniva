import 'dart:async';
import 'dart:math' as math;
import 'dart:typed_data';
import 'dart:ui' as ui;
import 'dart:ui';

import 'package:flutter/foundation.dart';
import 'package:flutter/material.dart';
import 'package:flutter/physics.dart';
import 'package:flutter/scheduler.dart';
import 'package:flutter/services.dart';

import 'engine.dart';
import 'models.dart';
import 'motion_kit.dart';
import 'setup_popup.dart';

const List<(String, int)> kSeedPalette = [
  ('パープル', 0xFF6750A4),
  ('インディゴ', 0xFF3F51B5),
  ('ブルー', 0xFF1976D2),
  ('シアン', 0xFF00838F),
  ('ティール', 0xFF00796B),
  ('グリーン', 0xFF2E7D32),
  ('アンバー', 0xFFEF6C00),
  ('コーラル', 0xFFD84315),
  ('ローズ', 0xFFC2185B),
  ('モノクロ', 0xFF52525B),
];

const List<String> kEqBandLabels = [
  '31Hz', '62Hz', '125Hz', '250Hz', '500Hz', '1kHz', '2kHz', '4kHz', '8kHz', '16kHz',
];

const List<int> kEqCustomColors = [
  0xFF6750A4, 0xFF1E88E5, 0xFF00897B, 0xFFEF6C00,
  0xFFE91E63, 0xFFE53935, 0xFFFBC02D, 0xFF78909C,
];

/// Home Category Background UI order: left = グレー (2), middle = アクセント (1), right = なし (0) (unit-tested).
const List<int> kHomeCategoryBgOrder = [2, 1, 0];

int homeCategoryBgToUiIndex(int prefVal) => switch (prefVal) {
      2 => 0,
      1 => 1,
      _ => 2,
    };

int uiIndexToHomeCategoryBg(int uiIdx) =>
    kHomeCategoryBgOrder[uiIdx.clamp(0, 2)];

/// Ported directly from mobile `PlayerThemePreviewView.kt` (`PreviewFocus` & `PreviewCameraMath`)
/// plus desktop-specific `palette` & `uiScale` focuses so EVERY Appearance setting focuses cleanly!
enum PreviewFocus {
  full,
  palette,
  uiScale,
  artwork,
  controls,
  speedDial,
  spectrum,
  tabBar,
}

class PreviewCameraTransform {
  final double zoom;
  final double panX;
  final double panY;
  const PreviewCameraTransform(this.zoom, this.panX, this.panY);
}

/// Pure dual-preview camera framing calculator matching mobile `PreviewCameraMath.targetDual` (unit-tested).
PreviewCameraTransform computePreviewCamera(
  PreviewFocus focus,
  Rect homeR,
  Rect playerR,
  Size avail,
  bool landscape,
) {
  if (focus == PreviewFocus.full || avail.width <= 1 || avail.height <= 1) {
    return const PreviewCameraTransform(1.0, 0.0, 0.0);
  }
  final isHome = focus == PreviewFocus.speedDial ||
      focus == PreviewFocus.tabBar ||
      focus == PreviewFocus.uiScale;
  final target = isHome ? homeR : playerR;
  if (target.width <= 1 || target.height <= 1) {
    return const PreviewCameraTransform(1.0, 0.0, 0.0);
  }

  final fitW = (avail.width * 0.90) / target.width;
  final fitH = (avail.height * 0.88) / target.height;
  final baseFit = math.min(fitW, fitH);
  final double wantZoom;
  if (landscape) {
    wantZoom = switch (focus) {
      PreviewFocus.palette => (baseFit * 1.06).clamp(1.0, 1.95),
      PreviewFocus.uiScale => (baseFit * 1.14).clamp(1.0, 2.10),
      PreviewFocus.tabBar => (baseFit * 1.26).clamp(1.0, 2.35),
      PreviewFocus.speedDial => (baseFit * 1.12).clamp(1.0, 2.10),
      PreviewFocus.controls => (baseFit * 1.28).clamp(1.0, 2.35),
      PreviewFocus.spectrum => (baseFit * 1.14).clamp(1.0, 2.12),
      PreviewFocus.artwork => (baseFit * 1.24).clamp(1.0, 2.30),
      PreviewFocus.full => 1.0,
    };
  } else {
    wantZoom = switch (focus) {
      PreviewFocus.palette => math.min(1.42, fitW).clamp(1.0, 1.95),
      PreviewFocus.uiScale => math.min(1.54, fitW).clamp(1.0, 2.05),
      PreviewFocus.tabBar => math.min(1.68, fitW).clamp(1.0, 2.15),
      PreviewFocus.speedDial => math.min(1.50, fitW).clamp(1.0, 2.05),
      PreviewFocus.controls => math.min(1.58, fitW).clamp(1.0, 2.10),
      PreviewFocus.spectrum => math.min(1.46, fitW).clamp(1.0, 2.00),
      PreviewFocus.artwork => math.min(1.50, fitW).clamp(1.0, 2.05),
      PreviewFocus.full => 1.0,
    };
  }

  final anchorFx = landscape
      ? switch (focus) {
          PreviewFocus.artwork => 0.27,
          PreviewFocus.controls => 0.72,
          PreviewFocus.spectrum => 0.56,
          PreviewFocus.uiScale => 0.44,
          _ => 0.50,
        }
      : 0.50;
  final anchorFy = switch (focus) {
    PreviewFocus.palette => 0.50,
    PreviewFocus.uiScale => 0.34,
    PreviewFocus.tabBar => 0.87,
    PreviewFocus.speedDial => 0.48,
    PreviewFocus.artwork => landscape ? 0.50 : 0.34,
    PreviewFocus.controls => landscape ? 0.54 : 0.72,
    PreviewFocus.spectrum => 0.66,
    PreviewFocus.full => 0.50,
  };

  final anchorPt = Offset(
    target.left + target.width * anchorFx,
    target.top + target.height * anchorFy,
  );
  final center = Offset(avail.width * 0.5, avail.height * 0.5);
  final panX = (center.dx - anchorPt.dx) * wantZoom;
  final panY = (center.dy - anchorPt.dy) * wantZoom;
  return PreviewCameraTransform(wantZoom, panX, panY);
}

/// Mobile-replicated Settings Hub (zero sidebar, inline collapsible Accounts!) pushing cleanly into M3E sub-pages!
class SettingsScreen extends StatefulWidget {
  final SonivaStore store;
  final SonivaScheme cs;
  final SonivaScheme ps;

  const SettingsScreen({
    super.key,
    required this.store,
    required this.cs,
    required this.ps,
  });

  @override
  State<SettingsScreen> createState() => _SettingsScreenState();
}

class _SettingsScreenState extends State<SettingsScreen> {
  // Appearance live preview state
  bool _previewLandscape = true;
  PreviewFocus _previewFocus = PreviewFocus.full;

  final _eqNameCtrl = TextEditingController();
  late final _dcNameCtrl =
      TextEditingController(text: widget.store.state.prefs.dcActName);

  @override
  void dispose() {
    _eqNameCtrl.dispose();
    _dcNameCtrl.dispose();
    super.dispose();
  }

  void _setFocus(PreviewFocus f) {
    if (_previewFocus != f) setState(() => _previewFocus = f);
  }

  @override
  Widget build(BuildContext context) {
    final store = widget.store;
    final cs = widget.cs;
    final page = store.settingsPage;

    return SonivaTransitionSwitcher(
      pageKey: page ?? 'settings_hub',
      forward: store.settingsDirection >= 0,
      duration: const Duration(milliseconds: 580),
      child: page == null
          ? _buildScrollWrapper(cs, _buildHub(store, cs))
          : page == SettingsPage.appearance
              ? _buildAppearancePage(store, cs)
              : _buildScrollWrapper(cs, _buildSubpage(page, store, cs)),
    );
  }

  Widget _buildScrollWrapper(SonivaScheme cs, Widget child) =>
      SmoothDesktopScroll(
        fadeSurface: cs.surface,
        fadeStart: 22,
        fadeEnd: 64,
        padding: const EdgeInsets.fromLTRB(28, 12, 28, 114),
        child: child,
      );

  // ==========================================================================
  // Hub (Inline Collapsible Account Card + 2x2 Category Tiles + Soniva について)
  // ==========================================================================

  Widget _buildHub(SonivaStore store, SonivaScheme cs) {
    final auth = store.state.auth;
    final prefs = store.state.prefs;

    final accTitle = auth.ytmLoggedIn && auth.ytmName.isNotEmpty
        ? auth.ytmName
        : auth.scLoggedIn && auth.scName.isNotEmpty
            ? auth.scName
            : 'アカウント連携';
    final parts = <String>[
      if (auth.ytmLoggedIn)
        auth.ytmHandle.isEmpty ? 'YouTube Music 接続済' : 'YTM ${auth.ytmHandle}',
      if (auth.scLoggedIn) 'SoundCloud: ${auth.scName}',
    ];
    final accSub = parts.isEmpty
        ? 'YouTube Music・SoundCloud にサインインして同期'
        : parts.join('  •  ');

    final modeLbl = switch (prefs.themeMode) { 1 => 'ライト', 2 => 'ダーク', _ => '自動' };
    final allEq = [...store.state.eqBuiltins, ...store.state.eqCustoms];
    final eqLbl = !prefs.eqEnabled
        ? 'オフ'
        : allEq
            .where((e) => e.id == prefs.eqPreset)
            .map((e) => e.name)
            .firstOrNull ??
            'カスタム';
    final dcLbl = !prefs.dcRpc
        ? 'オフ'
        : store.state.discord.active
            ? 'Discord に接続済み'
            : store.state.discord.status.isNotEmpty
                ? store.state.discord.status
                : '待機中';
    final updAvail = store.state.update?.status == 'available';

    return Center(
      child: ConstrainedBox(
        constraints: const BoxConstraints(maxWidth: 860),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Text(
              '設定',
              style: TextStyle(
                fontFamily: kFontSans,
                fontSize: 30,
                fontWeight: FontWeight.w600,
                color: cs.onSurface,
              ),
            ),
            const SizedBox(height: 16),

            // Inline Collapsible Account Hero Card (matches mobile SettingsScreen unifiedAccountCard!)
            Container(
              width: double.infinity,
              decoration: BoxDecoration(
                color: cs.surfaceContainer,
                borderRadius: BorderRadius.circular(cs.cardRadius),
              ),
              child: Column(
                children: [
                  SpringPress(
                    scaleTo: 0.99,
                    onTap: store.toggleSettingsAccountsExpanded,
                    child: Padding(
                      padding: const EdgeInsets.all(20),
                      child: Row(
                        children: [
                          Container(
                            width: 58,
                            height: 58,
                            decoration: BoxDecoration(
                              color: cs.primaryContainer,
                              shape: BoxShape.circle,
                            ),
                            child: Icon(Icons.account_circle_rounded,
                                size: 32, color: cs.onPrimaryContainer),
                          ),
                          const SizedBox(width: 16),
                          Expanded(
                            child: Column(
                              crossAxisAlignment: CrossAxisAlignment.start,
                              children: [
                                Text(
                                  accTitle,
                                  style: TextStyle(
                                    fontFamily: kFontSans,
                                    fontSize: 18.5,
                                    fontWeight: FontWeight.w600,
                                    color: cs.onSurface,
                                  ),
                                ),
                                const SizedBox(height: 3),
                                Text(
                                  accSub,
                                  style: TextStyle(
                                    fontFamily: kFontSans,
                                    fontSize: 13.5,
                                    color: cs.onSurfaceVariant,
                                  ),
                                ),
                              ],
                            ),
                          ),
                          CollapsibleChevron(
                            expanded: store.settingsAccountsExpanded,
                            icon: Icons.expand_more_rounded,
                            size: 26,
                            color: cs.onSurfaceVariant,
                            expandedTurns: 0.5,
                          ),
                        ],
                      ),
                    ),
                  ),
                  CollapsibleSection(
                    expanded: store.settingsAccountsExpanded,
                    child: Padding(
                      padding: const EdgeInsets.fromLTRB(20, 0, 20, 20),
                      child: _buildInlineAccountsBody(store, cs),
                    ),
                  ),
                ],
              ),
            ),
            const SizedBox(height: 14),

            // 2x2 Category Tiles
            Row(
              children: [
                Expanded(
                  child: _hubTile(
                    '外観とテーマ',
                    '${AppThemeStyle.label(prefs.appTheme)} • $modeLbl',
                    Icons.palette_rounded,
                    cs.primaryContainer,
                    cs.onPrimaryContainer,
                    cs,
                    () {
                      _previewFocus = PreviewFocus.full;
                      store.openSettingsPage(SettingsPage.appearance);
                    },
                  ),
                ),
                const SizedBox(width: 12),
                Expanded(
                  child: _hubTile(
                    '再生と動作',
                    prefs.dseeEnabled ? 'DSEE オン • 高音質' : '高音質 • 歌詞・ローカル',
                    Icons.headphones_rounded,
                    cs.secondaryContainer,
                    cs.onSecondaryContainer,
                    cs,
                    () => store.openSettingsPage(SettingsPage.playback),
                  ),
                ),
              ],
            ),
            const SizedBox(height: 12),
            Row(
              children: [
                Expanded(
                  child: _hubTile(
                    'イコライザー',
                    '10バンド • $eqLbl',
                    Icons.equalizer_rounded,
                    cs.tertiaryContainer,
                    cs.onTertiaryContainer,
                    cs,
                    () => store.openSettingsPage(SettingsPage.equalizer),
                  ),
                ),
                const SizedBox(width: 12),
                Expanded(
                  child: _hubTile(
                    'Discord 連携',
                    dcLbl,
                    Icons.headset_mic_rounded,
                    cs.primaryContainer,
                    cs.onPrimaryContainer,
                    cs,
                    () => store.openSettingsPage(SettingsPage.discord),
                  ),
                ),
              ],
            ),
            const SizedBox(height: 14),

            // About Soniva Full-Width Card
            SpringPress(
              scaleTo: 0.985,
              onTap: () => store.openSettingsPage(SettingsPage.about),
              child: Container(
                padding: const EdgeInsets.all(18),
                decoration: BoxDecoration(
                  color: cs.surfaceContainer,
                  borderRadius: BorderRadius.circular(cs.cardRadius),
                ),
                child: Row(
                  children: [
                    Container(
                      width: 48,
                      height: 48,
                      decoration: BoxDecoration(
                        color: cs.secondaryContainer,
                        borderRadius: BorderRadius.circular(16),
                      ),
                      child: Icon(Icons.info_outline_rounded,
                          size: 25, color: cs.onSecondaryContainer),
                    ),
                    const SizedBox(width: 14),
                    Expanded(
                      child: Column(
                        crossAxisAlignment: CrossAxisAlignment.start,
                        children: [
                          Row(
                            mainAxisSize: MainAxisSize.min,
                            children: [
                              Text(
                                'Soniva について',
                                style: TextStyle(
                                  fontFamily: kFontSans,
                                  fontSize: 16.5,
                                  fontWeight: FontWeight.w600,
                                  color: cs.onSurface,
                                ),
                              ),
                              if (splitFormVersionBadge(store.state.version).chip.isNotEmpty)
                                Container(
                                  key: const Key('settings_hub_channel_chip'),
                                  margin: const EdgeInsets.only(left: 8),
                                  padding: const EdgeInsets.symmetric(
                                      horizontal: 8, vertical: 2),
                                  decoration: BoxDecoration(
                                    color: cs.tertiaryContainer,
                                    borderRadius: BorderRadius.circular(99),
                                  ),
                                  child: Text(
                                    splitFormVersionBadge(store.state.version).chip,
                                    style: TextStyle(
                                      fontFamily: kFontMono,
                                      fontSize: 10.5,
                                      fontWeight: FontWeight.w600,
                                      color: cs.onTertiaryContainer,
                                    ),
                                  ),
                                ),
                            ],
                          ),
                          Text(
                            '${splitFormVersionBadge(store.state.version).base} • 更新確認・リンク・初期設定',
                            style: TextStyle(
                              fontFamily: kFontSans,
                              fontSize: 13,
                              color: cs.onSurfaceVariant,
                            ),
                          ),
                        ],
                      ),
                    ),
                    if (updAvail)
                      Container(
                        margin: const EdgeInsets.only(right: 10),
                        padding: const EdgeInsets.symmetric(
                            horizontal: 10, vertical: 4),
                        decoration: BoxDecoration(
                          color: cs.primary,
                          borderRadius: BorderRadius.circular(99),
                        ),
                        child: Text(
                          '更新あり',
                          style: TextStyle(
                            fontFamily: kFontSans,
                            fontSize: 11.5,
                            fontWeight: FontWeight.w600,
                            color: cs.onPrimary,
                          ),
                        ),
                      ),
                    Icon(Icons.chevron_right_rounded,
                        size: 24, color: cs.onSurfaceVariant),
                  ],
                ),
              ),
            ),
          ],
        ),
      ),
    );
  }

  /// Inline YouTube Music + SoundCloud account management expanded directly inside the Settings Hub card!
  Widget _buildInlineAccountsBody(SonivaStore store, SonivaScheme cs) {
    return Column(
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        Divider(height: 1, color: cs.outlineVariant.withValues(alpha: 0.4)),
        const SizedBox(height: 16),
        AccountLoginCards(store: store, cs: cs),
      ],
    );
  }

  Widget _hubTile(
    String title,
    String sub,
    IconData ic,
    Color badgeBg,
    Color badgeFg,
    SonivaScheme cs,
    VoidCallback onTap,
  ) {
    return SpringPress(
      scaleTo: 0.96,
      onTap: onTap,
      child: Container(
        padding: const EdgeInsets.all(20),
        decoration: BoxDecoration(
          color: cs.surfaceContainer,
          borderRadius: BorderRadius.circular(cs.cardRadius),
        ),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Container(
              width: 48,
              height: 48,
              decoration: BoxDecoration(
                color: badgeBg,
                borderRadius: BorderRadius.circular(16),
              ),
              child: Icon(ic, size: 24, color: badgeFg),
            ),
            const SizedBox(height: 14),
            Text(
              title,
              style: TextStyle(
                fontFamily: kFontSans,
                fontSize: 17,
                fontWeight: FontWeight.w600,
                color: cs.onSurface,
              ),
            ),
            const SizedBox(height: 3),
            Text(
              sub,
              maxLines: 1,
              overflow: TextOverflow.ellipsis,
              style: TextStyle(
                fontFamily: kFontSans,
                fontSize: 13,
                color: cs.onSurfaceVariant,
              ),
            ),
          ],
        ),
      ),
    );
  }

  // ==========================================================================
  // 1) Full-Height Appearance Split Page (Pinned Full-Height Live Preview + Focus!)
  // ==========================================================================

  Widget _buildAppearancePage(SonivaStore store, SonivaScheme cs) {
    final header = Row(
      children: [
        M3IconBtn(
          icon: Icons.arrow_back_rounded,
          size: 42,
          iconSize: 22,
          bg: cs.surfaceHigh,
          fg: cs.onSurface,
          onTap: () => store.openSettingsPage(null),
        ),
        const SizedBox(width: 12),
        Text(
          '外観とテーマ',
          style: TextStyle(
            fontFamily: kFontSans,
            fontSize: 25,
            fontWeight: FontWeight.w600,
            color: cs.onSurface,
          ),
        ),
      ],
    );

    final previewCard = _LiveAppearancePreviewCard(
      store: store,
      cs: cs,
      ps: widget.ps,
      landscape: _previewLandscape,
      focus: _previewFocus,
      onToggleLandscape: () =>
          setState(() => _previewLandscape = !_previewLandscape),
      onFocusChanged: _setFocus,
    );

    final controls = _buildAppearanceControls(store, cs);

    return Padding(
      padding: const EdgeInsets.fromLTRB(28, 12, 28, 92),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          header,
          const SizedBox(height: 16),
          Expanded(
            child: _AnimatedAppearanceSplit(
              previewCard: previewCard,
              controlsCard: SmoothDesktopScroll(
                fadeSurface: cs.surface,
                fadeStart: 14,
                fadeEnd: 32,
                padding: const EdgeInsets.only(bottom: 24),
                child: controls,
              ),
            ),
          ),
        ],
      ),
    );
  }

  Widget _buildAppearanceControls(SonivaStore store, SonivaScheme cs) {
    final prefs = store.state.prefs;
    final isEv = AppThemeStyle.isEverything(prefs.appTheme);
    final uiScale = store.uiScale;
    final scaleNorm = ((uiScale - 0.85) / (1.40 - 0.85)).clamp(0.0, 1.0);
    final scalePct = (uiScale * 100.0).round();

    return Column(
      children: [
        _sectionCard(
          cs,
          Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              _sectionTitle('アプリ全体のテーマ', cs),
              const SizedBox(height: 10),
              Text(
                'デザインスタイル',
                style: TextStyle(
                  fontFamily: kFontSans,
                  fontSize: 13.5,
                  fontWeight: FontWeight.w600,
                  color: cs.onSurfaceVariant,
                ),
              ),
              const SizedBox(height: 6),
              M3ConnectedGroup(
                key: const Key('app_theme_picker'),
                labels: AppThemeStyle.pickerLabels,
                selected: AppThemeStyle.pickerIndex(prefs.appTheme),
                cs: cs,
                onSelect: (i) {
                  _setFocus(PreviewFocus.full);
                  store.setPref('app_theme', AppThemeStyle.fromPickerIndex(i));
                },
              ),
              // PC-exclusive Everything foreground inverted dot-matrix toggle
              CollapsibleSection(
                key: const Key('ev_fg_invert_dots_collapsible'),
                expanded: isEv,
                child: Padding(
                  padding: const EdgeInsets.only(top: 10),
                  child: _switchRow(
                    'ドットを手前に表示（色反転）',
                    'PC限定・Everything のドットを画面最前面に固定し、背後の色の反転色で描画',
                    prefs.desktopEvForegroundInvertDots,
                    cs,
                    (v) {
                      _setFocus(PreviewFocus.full);
                      store.setPref('desktop_ev_foreground_invert_dots', v);
                    },
                  ),
                ),
              ),
            ],
          ),
        ),
        const SizedBox(height: 14),
        _sectionCard(
          cs,
          Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              _sectionTitle('カラーとテーマ', cs),
              const SizedBox(height: 10),
              Text(
                'テーマモード',
                style: TextStyle(
                  fontFamily: kFontSans,
                  fontSize: 13.5,
                  fontWeight: FontWeight.w600,
                  color: cs.onSurfaceVariant,
                ),
              ),
              const SizedBox(height: 6),
              M3ConnectedGroup(
                labels: const ['ライト', 'ダーク', '自動'],
                selected: switch (prefs.themeMode) { 1 => 0, 2 => 1, _ => 2 },
                cs: cs,
                onSelect: (i) {
                  _setFocus(PreviewFocus.palette);
                  store.setPref(
                      'theme_mode', switch (i) { 0 => 1, 1 => 2, _ => 0 });
                },
              ),
              // Exact mobile Everything red-bar accent-disabled notice (`SettingsScreen.kt:1517-1520`)
              CollapsibleSection(
                key: const Key('everything_accent_locked_notice'),
                expanded: isEv,
                child: Padding(
                  padding: const EdgeInsets.only(top: 12),
                  child: Container(
                    width: double.infinity,
                    padding: const EdgeInsets.fromLTRB(10, 8, 12, 8),
                    decoration: BoxDecoration(
                      color: kNothingRed.withValues(alpha: 0.09),
                      borderRadius: BorderRadius.circular(8),
                    ),
                    child: Row(
                      children: [
                        Container(
                          width: 3,
                          height: 28,
                          decoration: BoxDecoration(
                            color: kNothingRed,
                            borderRadius: BorderRadius.circular(2),
                          ),
                        ),
                        const SizedBox(width: 10),
                        Expanded(
                          child: Text(
                            'Everything テーマではアクセントカラーは無効です（モノクロ基準・最小限のシグナルレッド）',
                            style: TextStyle(
                              fontFamily: kFontSans,
                              fontSize: 12.5,
                              color: cs.onSurfaceVariant,
                            ),
                          ),
                        ),
                      ],
                    ),
                  ),
                ),
              ),
              CollapsibleSection(
                key: const Key('accent_controls_collapsible'),
                expanded: !isEv,
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    const SizedBox(height: 12),
                    _switchRow(
                      'アートワークの色を使う',
                      'ジャケットの色でアプリ全体を自動配色',
                      prefs.dynPlayer,
                      cs,
                      (v) {
                        _setFocus(PreviewFocus.palette);
                        store.setPref('dyn_player', v);
                      },
                    ),
                    // Hide accent color swatches automatically whenever artwork dynamic color is ON!
                    CollapsibleSection(
                      key: const Key('accent_color_collapsible'),
                      expanded: !prefs.dynPlayer,
                      child: Padding(
                        padding: const EdgeInsets.only(top: 10),
                        child: Column(
                          crossAxisAlignment: CrossAxisAlignment.start,
                          children: [
                            Text(
                              'アクセントカラー',
                              style: TextStyle(
                                fontFamily: kFontSans,
                                fontSize: 13.5,
                                fontWeight: FontWeight.w600,
                                color: cs.onSurfaceVariant,
                              ),
                            ),
                            const SizedBox(height: 8),
                            Wrap(
                              spacing: 9,
                              runSpacing: 9,
                              children: [
                                for (final (_, argb) in kSeedPalette)
                                  Builder(builder: (_) {
                                    final sel = prefs.seed == argb;
                                    final swatch = Color(argb);
                                    return SpringPress(
                                      scaleTo: 0.86,
                                      onTap: () {
                                        _setFocus(PreviewFocus.palette);
                                        store.setPref('seed', argb);
                                      },
                                      child: AnimatedContainer(
                                        duration:
                                            const Duration(milliseconds: 340),
                                        curve: Curves.easeOutCubic,
                                        width: 38,
                                        height: 38,
                                        padding: EdgeInsets.all(sel ? 3 : 0),
                                        decoration: BoxDecoration(
                                          shape: BoxShape.circle,
                                          border: Border.all(
                                            color: sel
                                                ? cs.onSurface
                                                : Colors.transparent,
                                            width: sel ? 2.2 : 0.1,
                                          ),
                                          boxShadow: sel
                                              ? [
                                                  BoxShadow(
                                                    color: swatch.withValues(
                                                        alpha: 0.45),
                                                    blurRadius: 12,
                                                    spreadRadius: 1,
                                                  ),
                                                ]
                                              : const [],
                                        ),
                                        child: DecoratedBox(
                                          decoration: BoxDecoration(
                                            color: swatch,
                                            shape: BoxShape.circle,
                                          ),
                                          child: Center(
                                            child: AnimatedScale(
                                              scale: sel ? 1.0 : 0.0,
                                              duration: const Duration(
                                                  milliseconds: 260),
                                              curve: Curves.easeOutBack,
                                              child: AnimatedOpacity(
                                                opacity: sel ? 1.0 : 0.0,
                                                duration: const Duration(
                                                    milliseconds: 180),
                                                child: const Icon(
                                                  Icons.check_rounded,
                                                  size: 18,
                                                  color: Colors.white,
                                                ),
                                              ),
                                            ),
                                          ),
                                        ),
                                      ),
                                    );
                                  }),
                              ],
                            ),
                          ],
                        ),
                      ),
                    ),
                  ],
                ),
              ),
            ],
          ),
        ),
        const SizedBox(height: 14),
        _sectionCard(
          cs,
          Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              _sectionTitle('デスクトップ表示', cs),
              const SizedBox(height: 10),
              Row(
                children: [
                  Text(
                    'UI スケール',
                    style: TextStyle(
                      fontFamily: kFontSans,
                      fontSize: 14.5,
                      fontWeight: FontWeight.w600,
                      color: cs.onSurface,
                    ),
                  ),
                  const SizedBox(width: 8),
                  Container(
                    padding:
                        const EdgeInsets.symmetric(horizontal: 9, vertical: 2),
                    decoration: BoxDecoration(
                      color: cs.secondaryContainer,
                      borderRadius: BorderRadius.circular(99),
                    ),
                    child: Text(
                      '$scalePct%',
                      style: TextStyle(
                        fontFamily: kFontMono,
                        fontSize: 12,
                        fontWeight: FontWeight.w700,
                        color: cs.onSecondaryContainer,
                      ),
                    ),
                  ),
                  const Spacer(),
                  if ((uiScale - 1.15).abs() > 0.015)
                    M3PillButton(
                      label: '標準 (115%)',
                      tonal: true,
                      cs: cs,
                      padding: const EdgeInsets.symmetric(
                          horizontal: 10, vertical: 4),
                      onTap: () {
                        _setFocus(PreviewFocus.uiScale);
                        store.setUiScale(1.15, commitNow: true);
                      },
                    ),
                ],
              ),
              const SizedBox(height: 4),
              Row(
                children: [
                  Text('85%',
                      style: TextStyle(
                          fontFamily: kFontMono,
                          fontSize: 11,
                          color: cs.onSurfaceVariant)),
                  const SizedBox(width: 8),
                  Expanded(
                    child: SonivaSmoothVolumeSlider(
                      key: const Key('ui_scale_slider'),
                      value: scaleNorm,
                      cs: cs,
                      onChanged: (norm) {
                        _setFocus(PreviewFocus.uiScale);
                        store.setUiScale(0.85 + norm * (1.40 - 0.85));
                      },
                      onChangeEnd: (norm) {
                        store.setUiScale(0.85 + norm * (1.40 - 0.85),
                            commitNow: true);
                      },
                    ),
                  ),
                  const SizedBox(width: 8),
                  Text('140%',
                      style: TextStyle(
                          fontFamily: kFontMono,
                          fontSize: 11,
                          color: cs.onSurfaceVariant)),
                ],
              ),
              const SizedBox(height: 8),
              _switchRow(
                'タブのテキストを表示',
                'オフにすると下部タブバーをアイコンのみのコンパクト表示にします',
                prefs.desktopShowTabLabels,
                cs,
                (v) {
                  _setFocus(PreviewFocus.tabBar);
                  store.setPref('desktop_show_tab_labels', v);
                },
              ),
              _switchRow(
                '常に小さいタブを使用する',
                'オンにするとウィンドウ幅に関わらず常に縦画面用のコンパクトなタブバーになります',
                prefs.desktopAlwaysCompactDock,
                cs,
                (v) {
                  _setFocus(PreviewFocus.tabBar);
                  store.setPref('desktop_always_compact_dock', v);
                },
              ),
              _switchRow(
                'ウィンドウマネージャーの影響を受ける',
                'オフ（推奨）時は Windows タイリング WM の強制フルサイズ化を防ぎます',
                prefs.desktopWmManaged,
                cs,
                (v) => store.setPref('desktop_wm_managed', v),
              ),
            ],
          ),
        ),
        const SizedBox(height: 14),
        _sectionCard(
          cs,
          Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              _sectionTitle('エフェクト', cs),
              const SizedBox(height: 6),
              _switchRow(
                'マテリアルブラー',
                'タブバーやチップに本物の GPU すりガラス透過ブラーを適用',
                prefs.blur,
                cs,
                (v) {
                  _setFocus(PreviewFocus.tabBar);
                  store.setPref('blur', v);
                },
              ),
              _switchRow(
                'アニメーションのぼかし',
                '画面遷移や開閉アニメーションにぼかし効果を適用（オフで軽量化・フェードのみ）',
                prefs.desktopMotionBlur,
                cs,
                (v) {
                  _setFocus(PreviewFocus.tabBar);
                  store.setPref('desktop_motion_blur', v);
                },
              ),
            ],
          ),
        ),
        const SizedBox(height: 14),
        _sectionCard(
          cs,
          Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              _sectionTitle('再生画面のテーマ', cs),
              const SizedBox(height: 10),
              Text(
                'ジャケット表示',
                style: TextStyle(
                  fontFamily: kFontSans,
                  fontSize: 13.5,
                  fontWeight: FontWeight.w600,
                  color: cs.onSurfaceVariant,
                ),
              ),
              const SizedBox(height: 6),
              M3ConnectedGroup(
                key: const Key('player_art_theme_picker'),
                labels: PlayerThemeStyle.labels,
                selected: prefs.playerArtTheme.clamp(0, 3),
                cs: cs,
                onSelect: (i) {
                  _setFocus(PreviewFocus.artwork);
                  store.setPref('player_art_theme', i);
                },
              ),
              const SizedBox(height: 12),
              Text(
                'コントロール',
                style: TextStyle(
                  fontFamily: kFontSans,
                  fontSize: 13.5,
                  fontWeight: FontWeight.w600,
                  color: cs.onSurfaceVariant,
                ),
              ),
              const SizedBox(height: 6),
              M3ConnectedGroup(
                key: const Key('player_ctrl_theme_picker'),
                labels: PlayerThemeStyle.labels,
                selected: prefs.playerCtrlTheme.clamp(0, 3),
                cs: cs,
                onSelect: (i) {
                  _setFocus(PreviewFocus.controls);
                  store.setPref('player_ctrl_theme', i);
                },
              ),
              const SizedBox(height: 12),
              _switchRow(
                'シークバーに音量波形を表示',
                '曲の音量変化に合わせた分離型波形シークバーを表示',
                prefs.seekWaveform,
                cs,
                (v) {
                  _setFocus(PreviewFocus.controls);
                  store.setPref('seek_waveform', v);
                },
              ),
              CollapsibleSection(
                expanded: prefs.seekWaveform,
                child: Padding(
                  padding: const EdgeInsets.only(top: 6, bottom: 8),
                  child: Column(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      Text(
                        '波形の表示位置',
                        style: TextStyle(
                          fontFamily: kFontSans,
                          fontSize: 13,
                          fontWeight: FontWeight.w600,
                          color: cs.onSurfaceVariant,
                        ),
                      ),
                      const SizedBox(height: 6),
                      M3ConnectedGroup(
                        labels: const ['上側のみ', '下側のみ', '両方'],
                        selected: prefs.seekWaveformPos.clamp(0, 2),
                        cs: cs,
                        onSelect: (i) {
                          _setFocus(PreviewFocus.controls);
                          store.setPref('seek_waveform_pos', i);
                        },
                      ),
                    ],
                  ),
                ),
              ),
              buildSpectrumSettingsSection(
                store: store,
                cs: cs,
                onFocusSpectrum: () => _setFocus(PreviewFocus.spectrum),
              ),
            ],
          ),
        ),
        const SizedBox(height: 14),
        _sectionCard(
          cs,
          Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              _sectionTitle('ホーム画面', cs),
              const SizedBox(height: 10),
              Text(
                'カテゴリの背景',
                style: TextStyle(
                  fontFamily: kFontSans,
                  fontSize: 13.5,
                  fontWeight: FontWeight.w600,
                  color: cs.onSurfaceVariant,
                ),
              ),
              const SizedBox(height: 6),
              M3ConnectedGroup(
                labels: const ['グレー', 'アクセント', 'なし'],
                selected: homeCategoryBgToUiIndex(prefs.homeCategoryBg),
                cs: cs,
                onSelect: (i) {
                  _setFocus(PreviewFocus.speedDial);
                  store.setPref(
                      'home_category_bg', uiIndexToHomeCategoryBg(i));
                },
              ),
              const SizedBox(height: 14),
              Text(
                'スピードダイヤル縦の列数',
                style: TextStyle(
                  fontFamily: kFontSans,
                  fontSize: 13.5,
                  fontWeight: FontWeight.w600,
                  color: cs.onSurfaceVariant,
                ),
              ),
              const SizedBox(height: 6),
              M3ConnectedGroup(
                labels: const ['1列', '2列', '3列', '4列'],
                selected: (prefs.speedDialRows.clamp(1, 4) - 1),
                cs: cs,
                onSelect: (i) {
                  _setFocus(PreviewFocus.speedDial);
                  store.setPref('speed_dial_rows', i + 1);
                },
              ),
            ],
          ),
        ),
      ],
    );
  }

  // ==========================================================================
  // Sub-page Wrapper (Playback / Equalizer / Discord / About)
  // ==========================================================================

  Widget _buildSubpage(SettingsPage page, SonivaStore store, SonivaScheme cs) {
    final title = switch (page) {
      SettingsPage.appearance => '外観とテーマ',
      SettingsPage.playback => '再生と動作',
      SettingsPage.equalizer => 'イコライザー',
      SettingsPage.discord => 'Discord 連携',
      SettingsPage.about => 'Soniva について',
    };

    return Column(
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        Row(
          children: [
            M3IconBtn(
              icon: Icons.arrow_back_rounded,
              size: 42,
              iconSize: 22,
              bg: cs.surfaceHigh,
              fg: cs.onSurface,
              onTap: () => store.openSettingsPage(null),
            ),
            const SizedBox(width: 12),
            Text(
              title,
              style: TextStyle(
                fontFamily: kFontSans,
                fontSize: 25,
                fontWeight: FontWeight.w600,
                color: cs.onSurface,
              ),
            ),
          ],
        ),
        const SizedBox(height: 18),
        switch (page) {
          SettingsPage.appearance => _buildAppearanceControls(store, cs),
          SettingsPage.playback => _buildPlayback(store, cs),
          SettingsPage.equalizer => _buildEqualizer(store, cs),
          SettingsPage.discord => _buildDiscord(store, cs),
          SettingsPage.about => _buildAbout(store, cs),
        },
      ],
    );
  }

  // ==========================================================================
  // 2) Playback, Local Folders, DSEE & Lyrics
  // ==========================================================================

  Widget _buildPlayback(SonivaStore store, SonivaScheme cs) {
    final prefs = store.state.prefs;
    return Center(
      child: ConstrainedBox(
        constraints: const BoxConstraints(maxWidth: 840),
        child: Column(
          children: [
            _sectionCard(
              cs,
              Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  _sectionTitle('音楽サービス', cs),
                  const SizedBox(height: 10),
                  Text('表示モード',
                      style: TextStyle(
                          fontFamily: kFontSans,
                          fontSize: 13.5,
                          fontWeight: FontWeight.w600,
                          color: cs.onSurfaceVariant)),
                  const SizedBox(height: 6),
                  M3ConnectedGroup(
                    labels: const ['モード切替', 'すべて混ぜる', '絞る'],
                    selected: prefs.serviceMode.clamp(0, 2),
                    cs: cs,
                    onSelect: (i) => store.setPref('service_mode', i),
                  ),
                  CollapsibleSection(
                    expanded: prefs.serviceMode == 2,
                    child: Padding(
                      padding: const EdgeInsets.only(top: 8),
                      child: Column(
                        crossAxisAlignment: CrossAxisAlignment.start,
                        children: [
                          Text('使用するサービス',
                              style: TextStyle(
                                  fontFamily: kFontSans,
                                  fontSize: 13,
                                  fontWeight: FontWeight.w600,
                                  color: cs.onSurfaceVariant)),
                          const SizedBox(height: 6),
                          M3ConnectedGroup(
                            labels: const ['YouTube Music', 'SoundCloud'],
                            selected: prefs.singleService.clamp(0, 1),
                            cs: cs,
                            onSelect: (i) => store.setPref('single_service', i),
                          ),
                        ],
                      ),
                    ),
                  ),
                  const SizedBox(height: 10),
                  _switchRow(
                    'サービスのチップを表示',
                    'YTM / SC / LOCAL チップをトラック行に表示',
                    prefs.showSourceChip,
                    cs,
                    (v) => store.setPref('show_source_chip', v),
                  ),
                ],
              ),
            ),
            const SizedBox(height: 14),
            _sectionCard(
              cs,
              Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  _sectionTitle('ローカルメディア', cs),
                  const SizedBox(height: 8),
                  _switchRow(
                    'ローカルメディアを使用',
                    'オフにするとライブラリのローカルタブも非表示になります',
                    prefs.localMediaEnabled,
                    cs,
                    (v) => store.setPref('local_media_enabled', v),
                  ),
                  CollapsibleSection(
                    expanded: prefs.localMediaEnabled,
                    child: Padding(
                      padding: const EdgeInsets.only(top: 10),
                      child: Column(
                        crossAxisAlignment: CrossAxisAlignment.start,
                        children: [
                          Row(
                            children: [
                              M3PillButton(
                                label: 'フォルダを追加',
                                icon: Icons.folder_open_rounded,
                                primary: true,
                                cs: cs,
                                onTap: () async {
                                  final dir = await WindowBridge.pickFolder();
                                  if (dir != null && dir.isNotEmpty) {
                                    await store.postAction(
                                      {'cmd': 'local_add_dir', 'path': dir},
                                      snackOk: '監視フォルダを追加しました',
                                    );
                                    await store.refreshLibrary();
                                  }
                                },
                              ),
                              const SizedBox(width: 8),
                              M3PillButton(
                                label: '音声ファイルを開く',
                                icon: Icons.audio_file_rounded,
                                tonal: true,
                                cs: cs,
                                onTap: () async {
                                  final f = await WindowBridge.pickFile(
                                    title: '音声ファイルを開く',
                                    extensions: const [
                                      'flac', 'mp3', 'wav', 'ogg', 'm4a', 'opus'
                                    ],
                                  );
                                  if (f != null && f.isNotEmpty) {
                                    await store.postAction(
                                        {'cmd': 'local_open_file', 'path': f});
                                    await store.refreshLibrary();
                                  }
                                },
                              ),
                            ],
                          ),
                          const SizedBox(height: 10),
                          AnimatedItemColumn<String>(
                            key: const Key('settings_local_dirs_list'),
                            items: store.state.watchedDirs,
                            keyOf: (d) => d,
                            itemBuilder: (_, d, _) => Container(
                              margin: const EdgeInsets.only(bottom: 6),
                              padding: const EdgeInsets.symmetric(
                                  horizontal: 12, vertical: 8),
                              decoration: BoxDecoration(
                                color: cs.surfaceHigh,
                                borderRadius: BorderRadius.circular(14),
                              ),
                              child: Row(
                                children: [
                                  Icon(Icons.folder_rounded,
                                      size: 18, color: cs.primary),
                                  const SizedBox(width: 10),
                                  Expanded(
                                    child: Text(
                                      d,
                                      style: TextStyle(
                                        fontFamily: kFontMono,
                                        fontSize: 12.5,
                                        color: cs.onSurface,
                                      ),
                                    ),
                                  ),
                                  M3IconBtn(
                                    icon: Icons.delete_outline_rounded,
                                    size: 32,
                                    fg: cs.error,
                                    onTap: () async {
                                      await store.postAction(
                                        {'cmd': 'local_remove_dir', 'path': d},
                                        snackOk: '監視フォルダを削除しました',
                                      );
                                      await store.refreshLibrary();
                                    },
                                  ),
                                ],
                              ),
                            ),
                          ),
                        ],
                      ),
                    ),
                  ),
                ],
              ),
            ),
            const SizedBox(height: 14),
            _sectionCard(
              cs,
              Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  _sectionTitle('オーディオと再生', cs),
                  const SizedBox(height: 8),
                  _switchRow(
                    'DSEE 高音質補完',
                    '圧縮音源の失われた高音域をリアルタイム補完します',
                    prefs.dseeEnabled,
                    cs,
                    (v) => store.setPref('dsee_enabled', v),
                  ),
                  CollapsibleSection(
                    expanded: prefs.dseeEnabled,
                    child: Padding(
                      padding: const EdgeInsets.only(top: 6, bottom: 8),
                      child: Column(
                        crossAxisAlignment: CrossAxisAlignment.start,
                        children: [
                          Text('高音質補完モード',
                              style: TextStyle(
                                  fontFamily: kFontSans,
                                  fontSize: 13,
                                  fontWeight: FontWeight.w600,
                                  color: cs.onSurfaceVariant)),
                          const SizedBox(height: 6),
                          M3ConnectedGroup(
                            labels: const ['ナチュラル', 'クリア', 'ダイナミック'],
                            selected: prefs.dseeMode.clamp(0, 2),
                            cs: cs,
                            onSelect: (i) => store.setPref('dsee_mode', i),
                          ),
                        ],
                      ),
                    ),
                  ),
                  _switchRow(
                    '音量の平均化',
                    '曲ごとの音量差を自動で抑えます',
                    prefs.normalizeAudio,
                    cs,
                    (v) => store.setPref('normalize_audio', v),
                  ),
                  _switchRow(
                    'アウトロ後の空白をスキップ',
                    '曲末の長い無音区間を自動スキップ',
                    prefs.skipOutroSilence,
                    cs,
                    (v) => store.setPref('skip_outro_silence', v),
                  ),
                  const SizedBox(height: 8),
                  Text('ダブルタップのスキップ秒数',
                      style: TextStyle(
                          fontFamily: kFontSans,
                          fontSize: 13.5,
                          fontWeight: FontWeight.w600,
                          color: cs.onSurfaceVariant)),
                  const SizedBox(height: 6),
                  M3ConnectedGroup(
                    labels: const ['5秒', '10秒', '15秒'],
                    selected: switch (prefs.seekStepSec) { 10 => 1, 15 => 2, _ => 0 },
                    cs: cs,
                    onSelect: (i) => store.setPref(
                        'seek_step_sec', switch (i) { 1 => 10, 2 => 15, _ => 5 }),
                  ),
                  const SizedBox(height: 8),
                  _switchRow(
                    'タスクキルで再生を停止',
                    'ウィンドウを閉じた時にオーディオエンジンを即座に終了',
                    prefs.stopOnTaskKill,
                    cs,
                    (v) => store.setPref('stop_on_task_kill', v),
                  ),
                  _switchRow(
                    '再生中に閉じるとき確認する',
                    '音楽の再生中にアプリを閉じようとした時、確認ポップアップを表示',
                    prefs.desktopConfirmClosePlaying,
                    cs,
                    (v) => store.setPref('desktop_confirm_close_playing', v),
                  ),
                ],
              ),
            ),
            const SizedBox(height: 14),
            _sectionCard(
              cs,
              Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  _sectionTitle('歌詞', cs),
                  const SizedBox(height: 8),
                  _switchRow(
                    '歌詞を中央揃えにする',
                    '同期歌詞・テキスト歌詞を中央揃えで表示',
                    prefs.lyricsCenterAlign,
                    cs,
                    (v) => store.setPref('lyrics_center_align', v),
                  ),
                  const SizedBox(height: 8),
                  Text('歌詞の文字サイズ',
                      style: TextStyle(
                          fontFamily: kFontSans,
                          fontSize: 13.5,
                          fontWeight: FontWeight.w600,
                          color: cs.onSurfaceVariant)),
                  const SizedBox(height: 6),
                  M3ConnectedGroup(
                    labels: const ['小', '標準', '大', '特大'],
                    selected: prefs.lyricsFontSize.clamp(0, 3),
                    cs: cs,
                    onSelect: (i) => store.setPref('lyrics_font_size', i),
                  ),
                ],
              ),
            ),
          ],
        ),
      ),
    );
  }

  // ==========================================================================
  // 3) 10-Band PC Graphic Equalizer Studio
  // ==========================================================================

  Widget _buildEqualizer(SonivaStore store, SonivaScheme cs) {
    final prefs = store.state.prefs;
    final allPresets = [
      ...store.state.eqCustoms.map((p) => (true, p)),
      ...store.state.eqBuiltins.map((p) => (false, p)),
    ];

    return Center(
      child: ConstrainedBox(
        constraints: const BoxConstraints(maxWidth: 980),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            _sectionCard(
              cs,
              Column(
                children: [
                  _switchRow(
                    'イコライザーを使用',
                    'ドラッグで 10 バンド周波数カーブをリアルタイム調整',
                    prefs.eqEnabled,
                    cs,
                    (v) => store.setPref('eq_enabled', v),
                  ),
                  const SizedBox(height: 10),
                  Row(
                    children: [
                      M3PillButton(
                        label: prefs.eqCurveMode ? '曲線描き' : '1本ずつ',
                        icon: Icons.show_chart_rounded,
                        tonal: prefs.eqCurveMode,
                        cs: cs,
                        onTap: () =>
                            store.setPref('eq_curve_mode', !prefs.eqCurveMode),
                      ),
                      const Spacer(),
                      M3PillButton(
                        label: 'フラットに戻す',
                        icon: Icons.refresh_rounded,
                        cs: cs,
                        onTap: () {
                          store.eqBands = List.filled(10, 0.0);
                          store.postAction(
                            {
                              'cmd': 'set_prefs',
                              'prefs': {
                                'eq_preset': 0,
                                'eq_custom_bands': formatEqBandsCsv(store.eqBands),
                              },
                            },
                            snackOk: 'イコライザーをフラットに戻しました',
                          );
                        },
                      ),
                    ],
                  ),
                  const SizedBox(height: 14),
                  _GraphicEqEditor(
                    bands: store.eqBands,
                    cs: cs,
                    enabled: prefs.eqEnabled,
                    curveMode: prefs.eqCurveMode,
                    onChange: store.setEqBand,
                  ),
                  const SizedBox(height: 8),
                  Row(
                    children: [
                      for (int i = 0; i < 10; i++)
                        Expanded(
                          child: Column(
                            children: [
                              Text(
                                '${store.eqBands[i] >= 0 ? '+' : ''}${store.eqBands[i].toStringAsFixed(1)}',
                                style: TextStyle(
                                  fontFamily: kFontMono,
                                  fontSize: 11,
                                  color: store.eqBands[i].abs() > 0.1
                                      ? cs.primary
                                      : cs.onSurfaceVariant,
                                ),
                              ),
                              Text(
                                kEqBandLabels[i],
                                style: TextStyle(
                                  fontFamily: kFontMono,
                                  fontSize: 11,
                                  color: cs.onSurfaceVariant,
                                ),
                              ),
                            ],
                          ),
                        ),
                    ],
                  ),
                ],
              ),
            ),
            const SizedBox(height: 14),
            _sectionCard(
              cs,
              Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  _sectionTitle('現在のカーブをカスタムプリセットとして保存', cs),
                  const SizedBox(height: 10),
                  Row(
                    children: [
                      Expanded(
                        child: _textBox(
                            _eqNameCtrl, 'プリセット名（例: 低音ブースト）', cs),
                      ),
                      const SizedBox(width: 10),
                      M3PillButton(
                        label: '保存',
                        icon: Icons.add_rounded,
                        primary: true,
                        cs: cs,
                        onTap: () async {
                          final name = _eqNameCtrl.text.trim().isEmpty
                              ? 'カスタムプリセット'
                              : _eqNameCtrl.text.trim();
                          _eqNameCtrl.clear();
                          await store.postAction(
                            {
                              'cmd': 'eq_create_custom',
                              'name': name,
                              'colorIdx': store.eqNewColorIdx,
                              'bands': formatEqBandsCsv(store.eqBands),
                            },
                            snackOk: 'カスタムプリセットを保存しました',
                          );
                        },
                      ),
                    ],
                  ),
                  const SizedBox(height: 10),
                  Row(
                    children: [
                      for (int ci = 0; ci < kEqCustomColors.length; ci++)
                        Padding(
                          padding: const EdgeInsets.only(right: 8),
                          child: SpringPress(
                            scaleTo: 0.88,
                            onTap: () => setState(() => store.eqNewColorIdx = ci),
                            child: Container(
                              width: 28,
                              height: 28,
                              decoration: BoxDecoration(
                                color: Color(kEqCustomColors[ci]),
                                shape: BoxShape.circle,
                                border: store.eqNewColorIdx == ci
                                    ? Border.all(color: cs.onSurface, width: 2.5)
                                    : null,
                              ),
                            ),
                          ),
                        ),
                    ],
                  ),
                ],
              ),
            ),
            const SizedBox(height: 16),
            Text(
              'プリセット',
              style: TextStyle(
                fontFamily: kFontSans,
                fontSize: 17,
                fontWeight: FontWeight.w600,
                color: cs.onSurface,
              ),
            ),
            const SizedBox(height: 10),
            LayoutBuilder(builder: (_, box) {
              final cols = box.maxWidth >= 780 ? 3 : 2;
              return AnimatedResponsiveGrid(
                maxWidth: box.maxWidth,
                columns: cols,
                itemHeight: 108,
                spacing: 10,
                runSpacing: 10,
                children: [
                  for (final (isCustom, preset) in allPresets)
                    Builder(builder: (_) {
                      final active =
                          prefs.eqEnabled && prefs.eqPreset == preset.id;
                      final col = preset.color != 0
                          ? argbColor(preset.color)
                          : cs.primary;
                      return SpringPress(
                        scaleTo: 0.96,
                        onTap: () {
                          store.eqBands = List.generate(
                              10,
                              (i) => i < preset.bands.length
                                  ? preset.bands[i]
                                  : 0.0);
                          store.postAction({
                            'cmd': 'set_prefs',
                            'prefs': {
                              'eq_enabled': true,
                              'eq_preset': preset.id,
                              'eq_custom_bands': formatEqBandsCsv(store.eqBands),
                            },
                          });
                        },
                        child: AnimatedContainer(
                          duration: const Duration(milliseconds: 200),
                          padding: const EdgeInsets.all(14),
                          decoration: BoxDecoration(
                            color: active
                                ? cs.primaryContainer
                                : cs.surfaceContainer,
                            borderRadius: BorderRadius.circular(22),
                          ),
                          child: Column(
                            children: [
                              Row(
                                children: [
                                  Expanded(
                                    child: Text(
                                      preset.name,
                                      maxLines: 1,
                                      overflow: TextOverflow.ellipsis,
                                      style: TextStyle(
                                        fontFamily: kFontSans,
                                        fontSize: 14.5,
                                        fontWeight: FontWeight.w600,
                                        color: active
                                            ? cs.onPrimaryContainer
                                            : cs.onSurface,
                                      ),
                                    ),
                                  ),
                                  if (isCustom)
                                    M3IconBtn(
                                      icon: Icons.delete_outline_rounded,
                                      size: 28,
                                      iconSize: 15,
                                      fg: cs.error,
                                      onTap: () => store.postAction(
                                        {
                                          'cmd': 'eq_delete_custom',
                                          'id': preset.id,
                                        },
                                        snackOk: 'プリセットを削除しました',
                                      ),
                                    ),
                                ],
                              ),
                              const SizedBox(height: 6),
                              SizedBox(
                                height: 44,
                                width: double.infinity,
                                child: CustomPaint(
                                  painter: _EqMiniCurvePainter(
                                    bands: preset.bands,
                                    color: col,
                                    zero: cs.onSurface.withValues(alpha: 0.14),
                                  ),
                                ),
                              ),
                            ],
                          ),
                        ),
                      );
                    }),
                ],
              );
            }),
          ],
        ),
      ),
    );
  }

  // ==========================================================================
  // 4) Discord Rich Presence (#1E1F22 Live Preview Card)
  // ==========================================================================

  Widget _buildDiscord(SonivaStore store, SonivaScheme cs) {
    final prefs = store.state.prefs;
    final cur = store.state.current;
    final actHeader = switch (prefs.dcActMode) {
      1 => cur?.displayArtist ?? 'サカナクション',
      2 => prefs.dcActName.isNotEmpty ? prefs.dcActName : 'Soniva',
      _ => cur?.isSoundCloud == true ? 'Soniva・SC' : 'Soniva・YTM',
    };

    final bool previewSc = cur?.isSoundCloud == true;
    final String? previewBtnLabel = previewSc
        ? (prefs.dcBtnSc ? 'SoundCloudで聴く' : null)
        : (cur?.isLocal == true
            ? null
            : (prefs.dcBtnYtm ? 'YouTube Musicで聴く' : null));

    return Center(
      child: ConstrainedBox(
        constraints: const BoxConstraints(maxWidth: 840),
        child: Column(
          children: [
            Container(
              width: double.infinity,
              padding: const EdgeInsets.all(18),
              decoration: BoxDecoration(
                color: const Color(0xFF1E1F22),
                borderRadius: BorderRadius.circular(22),
                border: Border.all(color: const Color(0xFF2B2D31)),
              ),
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  Text(
                    'Listening to $actHeader',
                    style: const TextStyle(
                      fontFamily: kFontSans,
                      fontSize: 12,
                      fontWeight: FontWeight.w600,
                      color: Color(0xFFB5BAC1),
                    ),
                  ),
                  const SizedBox(height: 10),
                  Row(
                    children: [
                      if (prefs.dcShowArt) ...[
                        SonivaArt(
                          url: cur != null
                              ? store.artUrl(cur.th, size: 160)
                              : '',
                          headers: store.authHeaders,
                          size: 66,
                          radius: 12,
                          cs: cs,
                        ),
                        const SizedBox(width: 14),
                      ],
                      Expanded(
                        child: Column(
                          crossAxisAlignment: CrossAxisAlignment.start,
                          children: [
                            Text(
                              prefs.dcShowTitle
                                  ? (cur?.t ?? '新宝島')
                                  : 'Soniva Desktop',
                              style: const TextStyle(
                                fontFamily: kFontSans,
                                fontSize: 15,
                                fontWeight: FontWeight.w600,
                                color: Color(0xFFF2F3F5),
                              ),
                            ),
                            if (prefs.dcShowArtist)
                              Text(
                                cur?.displayArtist ?? 'サカナクション',
                                style: const TextStyle(
                                  fontFamily: kFontSans,
                                  fontSize: 13,
                                  color: Color(0xFFB5BAC1),
                                ),
                              ),
                            if (prefs.dcShowTs)
                              const Text(
                                '01:24 / 05:05',
                                style: TextStyle(
                                  fontFamily: kFontMono,
                                  fontSize: 12,
                                  color: Color(0xFFB5BAC1),
                                ),
                              ),
                          ],
                        ),
                      ),
                    ],
                  ),
                  CollapsibleSection(
                    expanded: previewBtnLabel != null,
                    child: Container(
                      key: const Key('discord_preview_listen_btn'),
                      width: double.infinity,
                      margin: const EdgeInsets.only(top: 12),
                      padding: const EdgeInsets.symmetric(
                          horizontal: 14, vertical: 8),
                      decoration: BoxDecoration(
                        color: const Color(0xFF4E5058),
                        borderRadius: BorderRadius.circular(8),
                      ),
                      alignment: Alignment.center,
                      child: Text(
                        previewBtnLabel ?? 'YouTube Musicで聴く',
                        style: const TextStyle(
                          fontFamily: kFontSans,
                          fontSize: 12.5,
                          fontWeight: FontWeight.w600,
                          color: Color(0xFFF2F3F5),
                        ),
                      ),
                    ),
                  ),
                ],
              ),
            ),
            const SizedBox(height: 14),
            _sectionCard(
              cs,
              Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  Row(
                    children: [
                      Expanded(
                        child: Column(
                          crossAxisAlignment: CrossAxisAlignment.start,
                          children: [
                            _sectionTitle('ローカル Discord IPC ステータス', cs),
                            Text(
                              store.state.discord.status.isEmpty
                                  ? '待機中'
                                  : store.state.discord.status,
                              style: TextStyle(
                                fontFamily: kFontSans,
                                fontSize: 13,
                                color: cs.onSurfaceVariant,
                              ),
                            ),
                          ],
                        ),
                      ),
                      M3PillButton(
                        label: '再接続',
                        icon: Icons.refresh_rounded,
                        tonal: true,
                        cs: cs,
                        onTap: () => store.postAction(
                            {'cmd': 'discord_reconnect'},
                            snackOk: 'Discord へ再接続しています'),
                      ),
                    ],
                  ),
                  const SizedBox(height: 10),
                  _switchRow(
                    'Discord 連携を有効にする',
                    'ローカル Discord クライアントに再生中の曲を表示',
                    prefs.dcRpc,
                    cs,
                    (v) => store.setPref('dc_rpc', v),
                  ),
                  const SizedBox(height: 10),
                  Text('アクティビティ名',
                      style: TextStyle(
                          fontFamily: kFontSans,
                          fontSize: 13.5,
                          fontWeight: FontWeight.w600,
                          color: cs.onSurfaceVariant)),
                  const SizedBox(height: 6),
                  M3ConnectedGroup(
                    labels: const ['Soniva・YTM/SC', '作曲者・曲名', 'カスタム'],
                    selected: prefs.dcActMode.clamp(0, 2),
                    cs: cs,
                    onSelect: (i) => store.setPref('dc_act_mode', i),
                  ),
                  CollapsibleSection(
                    expanded: prefs.dcActMode == 2,
                    child: Padding(
                      padding: const EdgeInsets.only(top: 10),
                      child: Row(
                        children: [
                          Expanded(
                              child: _textBox(_dcNameCtrl, 'カスタムアクティビティ名…', cs)),
                          const SizedBox(width: 8),
                          M3PillButton(
                            label: '適用',
                            primary: true,
                            cs: cs,
                            onTap: () => store.setPref(
                                'dc_act_name', _dcNameCtrl.text.trim()),
                          ),
                        ],
                      ),
                    ),
                  ),
                  const SizedBox(height: 12),
                  Text('表示項目のカスタマイズ',
                      style: TextStyle(
                          fontFamily: kFontSans,
                          fontSize: 13.5,
                          fontWeight: FontWeight.w600,
                          color: cs.onSurfaceVariant)),
                  const SizedBox(height: 4),
                  _switchRow('ジャケット画像', '', prefs.dcShowArt, cs,
                      (v) => store.setPref('dc_show_art', v)),
                  _switchRow('曲名', '', prefs.dcShowTitle, cs,
                      (v) => store.setPref('dc_show_title', v)),
                  _switchRow('アーティスト名', '', prefs.dcShowArtist, cs,
                      (v) => store.setPref('dc_show_artist', v)),
                  _switchRow('アルバム名', '', prefs.dcShowAlbum, cs,
                      (v) => store.setPref('dc_show_album', v)),
                  _switchRow('再生バー・経過時間', '', prefs.dcShowTs, cs,
                      (v) => store.setPref('dc_show_ts', v)),
                  const SizedBox(height: 12),
                  Text('ボタン設定',
                      style: TextStyle(
                          fontFamily: kFontSans,
                          fontSize: 13.5,
                          fontWeight: FontWeight.w600,
                          color: cs.onSurfaceVariant)),
                  const SizedBox(height: 4),
                  _switchRow(
                    '「YouTube Musicで聴く」ボタン',
                    'YouTube Music の曲再生時にサービスで開くボタンを表示',
                    prefs.dcBtnYtm,
                    cs,
                    (v) => store.setPref('dc_btn_ytm', v),
                  ),
                  _switchRow(
                    '「SoundCloudで聴く」ボタン',
                    'SoundCloud の曲再生時にサービスで開くボタンを表示',
                    prefs.dcBtnSc,
                    cs,
                    (v) => store.setPref('dc_btn_sc', v),
                  ),
                ],
              ),
            ),
          ],
        ),
      ),
    );
  }

  // ==========================================================================
  // 5) About Soniva (Frameless Accent-Linked Logo + Mobile Links w/ Icons)
  // ==========================================================================

  Widget _buildAbout(SonivaStore store, SonivaScheme cs) {
    final prefs = store.state.prefs;
    final upd = store.state.update;
    final updStatus = switch (upd?.status) {
      'available' => '最新版 ${upd!.tag.isNotEmpty ? upd.tag : upd.latest} が利用可能',
      'up_to_date' => '最新バージョンです',
      'error' => '確認エラー: ${upd!.error}',
      _ => 'GitHub Releases で更新を確認',
    };

    return Center(
      child: ConstrainedBox(
        constraints: const BoxConstraints(maxWidth: 840),
        child: Column(
          children: [
            Container(
              width: double.infinity,
              padding: const EdgeInsets.all(24),
              decoration: BoxDecoration(
                gradient: LinearGradient(
                  begin: Alignment.topLeft,
                  end: Alignment.bottomRight,
                  colors: [
                    Color.lerp(cs.surfaceContainer, cs.primaryContainer, 0.45)!,
                    cs.surfaceContainer,
                  ],
                ),
                borderRadius: BorderRadius.circular(28),
              ),
              child: Row(
                children: [
                  // Frameless Soniva logo linked directly to active accent color (matches mobile About!)
                  SonivaLogo(
                    size: 92,
                    framed: false,
                    scallopColor: cs.primary,
                    playColor: cs.onPrimary,
                  ),
                  const SizedBox(width: 20),
                  Expanded(
                    child: Column(
                      crossAxisAlignment: CrossAxisAlignment.start,
                      children: [
                        Text(
                          'Soniva Desktop',
                          style: TextStyle(
                            fontFamily: kFontSans,
                            fontSize: 27,
                            fontWeight: FontWeight.w600,
                            color: cs.onSurface,
                          ),
                        ),
                        const SizedBox(height: 6),
                        Builder(builder: (_) {
                          final verBadge =
                              splitFormVersionBadge(store.state.version);
                          return Wrap(
                            spacing: 8,
                            runSpacing: 6,
                            crossAxisAlignment: WrapCrossAlignment.center,
                            children: [
                              Container(
                                padding: const EdgeInsets.symmetric(
                                    horizontal: 12, vertical: 4),
                                decoration: BoxDecoration(
                                  color: cs.primaryContainer,
                                  borderRadius: BorderRadius.circular(99),
                                ),
                                child: Text(
                                  '${verBadge.base} • ${store.state.os}',
                                  style: TextStyle(
                                    fontFamily: kFontMono,
                                    fontSize: 12.5,
                                    color: cs.onPrimaryContainer,
                                  ),
                                ),
                              ),
                              if (verBadge.chip.isNotEmpty)
                                Container(
                                  key: const Key('settings_about_channel_chip'),
                                  padding: const EdgeInsets.symmetric(
                                      horizontal: 10, vertical: 4),
                                  decoration: BoxDecoration(
                                    color: cs.tertiaryContainer,
                                    borderRadius: BorderRadius.circular(99),
                                  ),
                                  child: Text(
                                    verBadge.chip,
                                    style: TextStyle(
                                      fontFamily: kFontMono,
                                      fontSize: 11.5,
                                      fontWeight: FontWeight.w600,
                                      color: cs.onTertiaryContainer,
                                    ),
                                  ),
                                ),
                            ],
                          );
                        }),
                        const SizedBox(height: 6),
                        Text(
                          'Flutter GPU Material 3 Expressive UI + Headless Audio Engine',
                          style: TextStyle(
                            fontFamily: kFontSans,
                            fontSize: 13,
                            color: cs.onSurfaceVariant,
                          ),
                        ),
                      ],
                    ),
                  ),
                ],
              ),
            ),
            const SizedBox(height: 14),
            Row(
              children: [
                Expanded(
                  child: _sectionCard(
                    cs,
                    Column(
                      crossAxisAlignment: CrossAxisAlignment.start,
                      children: [
                        _sectionTitle('アップデート', cs),
                        const SizedBox(height: 4),
                        Text(updStatus,
                            style: TextStyle(
                                fontFamily: kFontSans,
                                fontSize: 13,
                                color: cs.onSurfaceVariant)),
                        const SizedBox(height: 10),
                        M3PillButton(
                          label: '今すぐ確認',
                          icon: Icons.refresh_rounded,
                          primary: true,
                          cs: cs,
                          onTap: () => store.checkUpdateNow(),
                        ),
                      ],
                    ),
                  ),
                ),
                const SizedBox(width: 12),
                Expanded(
                  child: _sectionCard(
                    cs,
                    Column(
                      crossAxisAlignment: CrossAxisAlignment.start,
                      children: [
                        _sectionTitle('キャッシュ管理', cs),
                        const SizedBox(height: 4),
                        Text('アートワークとパレットキャッシュを削除',
                            style: TextStyle(
                                fontFamily: kFontSans,
                                fontSize: 13,
                                color: cs.onSurfaceVariant)),
                        const SizedBox(height: 10),
                        M3PillButton(
                          label: 'キャッシュを削除',
                          icon: Icons.delete_outline_rounded,
                          tonal: true,
                          cs: cs,
                          onTap: () {
                            PaintingBinding.instance.imageCache.clear();
                            store.postAction({'cmd': 'clear_cache'},
                                snackOk: 'キャッシュを削除しました');
                          },
                        ),
                      ],
                    ),
                  ),
                ),
              ],
            ),
            const SizedBox(height: 14),
            _sectionCard(
              cs,
              _switchRow(
                '更新を自動確認',
                '起動時に GitHub の新しいリリースを自動で確認',
                prefs.autoUpdateCheck,
                cs,
                (v) => store.setPref('auto_update_check', v),
              ),
            ),
            const SizedBox(height: 14),
            _sectionCard(
              cs,
              Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  _sectionTitle('リンク', cs),
                  const SizedBox(height: 8),
                  _linkRow(
                    Icons.language_rounded,
                    '作者のウェブサイト',
                    'zerrrrro.vercel.app/g/',
                    'https://zerrrrro.vercel.app/g/',
                    cs,
                    store,
                  ),
                  Divider(
                    height: 1,
                    indent: 56,
                    color: cs.outlineVariant.withValues(alpha: 0.35),
                  ),
                  _linkRow(
                    Icons.code_rounded,
                    '作者のGithub',
                    'github.com/SuperZero1288',
                    'https://github.com/SuperZero1288',
                    cs,
                    store,
                  ),
                ],
              ),
            ),
            const SizedBox(height: 14),
            SpringPress(
              scaleTo: 0.985,
              onTap: () => store.openSetupWizard(skippable: true),
              child: Container(
                padding: const EdgeInsets.all(16),
                decoration: BoxDecoration(
                  color: cs.surfaceContainer,
                  borderRadius: BorderRadius.circular(24),
                ),
                child: Row(
                  children: [
                    Container(
                      width: 44,
                      height: 44,
                      decoration: BoxDecoration(
                        color: cs.primaryContainer,
                        borderRadius: BorderRadius.circular(14),
                      ),
                      child: Icon(Icons.refresh_rounded,
                          size: 22, color: cs.onPrimaryContainer),
                    ),
                    const SizedBox(width: 12),
                    Expanded(
                      child: Column(
                        crossAxisAlignment: CrossAxisAlignment.start,
                        children: [
                          Text(
                            '初期設定をやり直す',
                            style: TextStyle(
                              fontFamily: kFontSans,
                              fontSize: 15.5,
                              fontWeight: FontWeight.w600,
                              color: cs.onSurface,
                            ),
                          ),
                          Text(
                            '完了画面へのスキップも利用できます',
                            style: TextStyle(
                              fontFamily: kFontSans,
                              fontSize: 13,
                              color: cs.onSurfaceVariant,
                            ),
                          ),
                        ],
                      ),
                    ),
                    Icon(Icons.chevron_right_rounded,
                        color: cs.onSurfaceVariant),
                  ],
                ),
              ),
            ),
          ],
        ),
      ),
    );
  }

  // ==========================================================================
  // Shared Settings Helpers
  // ==========================================================================

  Widget _sectionCard(SonivaScheme cs, Widget child) => Container(
        width: double.infinity,
        padding: const EdgeInsets.all(20),
        decoration: BoxDecoration(
          color: cs.surfaceContainer,
          borderRadius: BorderRadius.circular(cs.cardRadius),
        ),
        child: child,
      );

  Widget _sectionTitle(String text, SonivaScheme cs) => Text(
        text,
        style: TextStyle(
          fontFamily: kFontSans,
          fontSize: 16,
          fontWeight: FontWeight.w600,
          color: cs.onSurface,
        ),
      );

  Widget _switchRow(
    String title,
    String subtitle,
    bool val,
    SonivaScheme cs,
    ValueChanged<bool> onChanged,
  ) {
    return Padding(
      padding: const EdgeInsets.symmetric(vertical: 5),
      child: Row(
        children: [
          Expanded(
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Text(
                  title,
                  style: TextStyle(
                    fontFamily: kFontSans,
                    fontSize: 15,
                    fontWeight: FontWeight.w600,
                    color: cs.onSurface,
                  ),
                ),
                if (subtitle.isNotEmpty)
                  Text(
                    subtitle,
                    style: TextStyle(
                      fontFamily: kFontSans,
                      fontSize: 12.5,
                      color: cs.onSurfaceVariant,
                    ),
                  ),
              ],
            ),
          ),
          const SizedBox(width: 12),
          M3Switch(value: val, cs: cs, onChanged: onChanged),
        ],
      ),
    );
  }


  Widget _textBox(TextEditingController c, String hint, SonivaScheme cs) =>
      Container(
        padding: const EdgeInsets.symmetric(horizontal: 14),
        decoration: BoxDecoration(
          color: cs.surfaceHigh,
          borderRadius: BorderRadius.circular(16),
        ),
        child: TextField(
          controller: c,
          style: TextStyle(
              fontFamily: kFontSans, fontSize: 14, color: cs.onSurface),
          decoration: InputDecoration(
            border: InputBorder.none,
            hintText: hint,
            hintStyle: TextStyle(
                fontFamily: kFontSans, color: cs.onSurfaceVariant),
          ),
        ),
      );

  Widget _linkRow(
    IconData icon,
    String label,
    String displayUrl,
    String url,
    SonivaScheme cs,
    SonivaStore store,
  ) =>
      SpringPress(
        scaleTo: 0.99,
        onTap: () => store.postAction({'cmd': 'open_url', 'url': url}),
        child: Padding(
          padding: const EdgeInsets.symmetric(horizontal: 4, vertical: 11),
          child: Row(
            children: [
              Container(
                width: 40,
                height: 40,
                decoration: BoxDecoration(
                  color: cs.secondaryContainer,
                  borderRadius: BorderRadius.circular(13),
                ),
                alignment: Alignment.center,
                child: Icon(icon, size: 20, color: cs.onSecondaryContainer),
              ),
              const SizedBox(width: 14),
              Expanded(
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Text(
                      label,
                      style: TextStyle(
                        fontFamily: kFontSans,
                        fontSize: 15,
                        fontWeight: FontWeight.w600,
                        color: cs.onSurface,
                      ),
                    ),
                    Text(
                      displayUrl,
                      style: TextStyle(
                        fontFamily: kFontMono,
                        fontSize: 12,
                        color: cs.onSurfaceVariant,
                      ),
                    ),
                  ],
                ),
              ),
              Icon(Icons.open_in_new_rounded, size: 18, color: cs.primary),
            ],
          ),
        ),
      );
}

// ============================================================================
// Smooth Spring-Animated Appearance Split (`>= 900px` Side-by-Side <-> Stacked!)
// ============================================================================

class _AnimatedAppearanceSplit extends StatefulWidget {
  final Widget previewCard;
  final Widget controlsCard;

  const _AnimatedAppearanceSplit({
    required this.previewCard,
    required this.controlsCard,
  });

  @override
  State<_AnimatedAppearanceSplit> createState() =>
      _AnimatedAppearanceSplitState();
}

class _AnimatedAppearanceSplitState extends State<_AnimatedAppearanceSplit>
    with SingleTickerProviderStateMixin {
  late final AnimationController _splitCtrl =
      AnimationController.unbounded(vsync: this, value: 1.0);
  bool? _lastWide;

  @override
  void dispose() {
    _splitCtrl.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    return LayoutBuilder(builder: (_, box) {
      final wide = box.maxWidth >= 900.0;
      if (_lastWide == null) {
        _lastWide = wide;
        _splitCtrl.value = wide ? 1.0 : 0.0;
      } else if (_lastWide != wide) {
        _lastWide = wide;
        _splitCtrl.animateWith(SpringSimulation(
          SonivaMotion.liquid,
          _splitCtrl.value,
          wide ? 1.0 : 0.0,
          _splitCtrl.velocity,
        ));
      }

      return AnimatedBuilder(
        animation: _splitCtrl,
        builder: (_, _) {
          final t = _splitCtrl.value.clamp(0.0, 1.0);
          final w = math.max(240.0, box.maxWidth);
          final h = math.max(320.0, box.maxHeight);
          const gap = 18.0;

          final sideLeftW = (w - gap) * 0.47;
          final sideRightW = math.max(120.0, w - gap - sideLeftW);
          final sidePrev = Rect.fromLTWH(0, 0, sideLeftW, h);
          final sideCtrl = Rect.fromLTWH(sideLeftW + gap, 0, sideRightW, h);

          final stackPrevH = (h * 0.46).clamp(240.0, 390.0);
          final stackCtrlH = math.max(140.0, h - stackPrevH - gap);
          final stackPrev = Rect.fromLTWH(0, 0, w, stackPrevH);
          final stackCtrl = Rect.fromLTWH(0, stackPrevH + gap, w, stackCtrlH);

          final prevRect = Rect.lerp(stackPrev, sidePrev, t)!;
          final ctrlRect = Rect.lerp(stackCtrl, sideCtrl, t)!;

          return Stack(
            clipBehavior: Clip.none,
            children: [
              Positioned.fromRect(rect: prevRect, child: widget.previewCard),
              Positioned.fromRect(rect: ctrlRect, child: widget.controlsCard),
            ],
          );
        },
      );
    });
  }
}

// ============================================================================
// Redesigned Authentic Desktop Soniva Live Dual Preview Card:
// - Mini Desktop Home Window (Titlebar, Mood chips, Speed Dial 1..4 + Dice,
//   Paired Mix + Trending cards reflecting homeCategoryBg, 4-Pill Desktop Dock)
// - Mini Desktop Now Playing Window (Titlebar, Landscape/Portrait split,
//   Artwork, Action circles, Output/YTM/BPM chips, WavySeek <-> WaveformPos 0/1/2,
//   Live 32-bar Spectrum, Compact Collapse Dock)
// - EVERY Appearance setting animates live & triggers focused camera framing!
// ============================================================================

class _LiveAppearancePreviewCard extends StatefulWidget {
  final SonivaStore store;
  final SonivaScheme cs;
  final SonivaScheme ps;
  final bool landscape;
  final PreviewFocus focus;
  final VoidCallback onToggleLandscape;
  final ValueChanged<PreviewFocus> onFocusChanged;

  const _LiveAppearancePreviewCard({
    required this.store,
    required this.cs,
    required this.ps,
    required this.landscape,
    required this.focus,
    required this.onToggleLandscape,
    required this.onFocusChanged,
  });

  @override
  State<_LiveAppearancePreviewCard> createState() =>
      _LiveAppearancePreviewCardState();
}

class _LiveAppearancePreviewCardState extends State<_LiveAppearancePreviewCard>
    with TickerProviderStateMixin {
  late final AnimationController _landCtrl = AnimationController.unbounded(
      vsync: this, value: widget.landscape ? 1.0 : 0.0);
  late final AnimationController _rowsCtrl = AnimationController.unbounded(
      vsync: this,
      value: widget.store.state.prefs.speedDialRows.clamp(1, 4).toDouble());
  late final AnimationController _waveOnCtrl = AnimationController.unbounded(
      vsync: this, value: widget.store.state.prefs.seekWaveform ? 1.0 : 0.0);
  late final AnimationController _wavePosCtrl = AnimationController.unbounded(
      vsync: this,
      value: widget.store.state.prefs.seekWaveformPos.clamp(0, 2).toDouble());
  late final AnimationController _specOnCtrl = AnimationController.unbounded(
      vsync: this,
      value: widget.store.state.prefs.spectrumEnabled ? 1.0 : 0.0);
  late final AnimationController _tabLblCtrl = AnimationController.unbounded(
      vsync: this,
      value: (widget.store.state.prefs.desktopShowTabLabels &&
              !widget.store.state.prefs.desktopAlwaysCompactDock)
          ? 1.0
          : 0.0);
  late final AnimationController _compactDockCtrl = AnimationController.unbounded(
      vsync: this,
      value: widget.store.state.prefs.desktopAlwaysCompactDock ? 1.0 : 0.0);
  late final AnimationController _blurCtrl = AnimationController.unbounded(
      vsync: this, value: widget.store.state.prefs.blur ? 1.0 : 0.0);
  late final AnimationController _uiScaleCtrl = AnimationController.unbounded(
      vsync: this, value: widget.store.uiScale);
  late final AnimationController _dynArtCtrl = AnimationController.unbounded(
      vsync: this, value: widget.store.state.prefs.dynPlayer ? 1.0 : 0.0);
  late final AnimationController _catBgAccentCtrl =
      AnimationController.unbounded(
          vsync: this,
          value: widget.store.state.prefs.homeCategoryBg == 1 ? 1.0 : 0.0);
  late final AnimationController _catBgGrayCtrl =
      AnimationController.unbounded(
          vsync: this,
          value: widget.store.state.prefs.homeCategoryBg == 2 ? 1.0 : 0.0);
  late final AnimationController _zoomCtrl =
      AnimationController.unbounded(vsync: this, value: 1.0);
  late final AnimationController _panXCtrl =
      AnimationController.unbounded(vsync: this, value: 0.0);
  late final AnimationController _panYCtrl =
      AnimationController.unbounded(vsync: this, value: 0.0);
  late final AnimationController _homeFocusCtrl =
      AnimationController.unbounded(vsync: this, value: 0.0);
  late final AnimationController _playerFocusCtrl =
      AnimationController.unbounded(vsync: this, value: 0.0);

  // Mobile `PlayerThemePreviewView` modular Jacket & Control theme morph springs + one-shot selection FX!
  late final AnimationController _solArtCtrl = AnimationController.unbounded(
      vsync: this,
      value: widget.store.state.prefs.playerArtTheme == PlayerThemeStyle.solid
          ? 1.0
          : 0.0);
  late final AnimationController _leanArtCtrl = AnimationController.unbounded(
      vsync: this,
      value: widget.store.state.prefs.playerArtTheme == PlayerThemeStyle.lean
          ? 1.0
          : 0.0);
  late final AnimationController _evArtCtrl = AnimationController.unbounded(
      vsync: this,
      value:
          widget.store.state.prefs.playerArtTheme == PlayerThemeStyle.everything
              ? 1.0
              : 0.0);
  late final AnimationController _solCtrlCtrl = AnimationController.unbounded(
      vsync: this,
      value: widget.store.state.prefs.playerCtrlTheme == PlayerThemeStyle.solid
          ? 1.0
          : 0.0);
  late final AnimationController _leanCtrlCtrl = AnimationController.unbounded(
      vsync: this,
      value: widget.store.state.prefs.playerCtrlTheme == PlayerThemeStyle.lean
          ? 1.0
          : 0.0);
  late final AnimationController _evCtrlCtrl = AnimationController.unbounded(
      vsync: this,
      value: widget.store.state.prefs.playerCtrlTheme ==
              PlayerThemeStyle.everything
          ? 1.0
          : 0.0);
  late final AnimationController _artFxCtrl =
      AnimationController.unbounded(vsync: this, value: 1.0);
  late final AnimationController _ctrlFxCtrl =
      AnimationController.unbounded(vsync: this, value: 1.0);
  late int _artFxTarget = widget.store.state.prefs.playerArtTheme;
  late int _ctrlFxTarget = widget.store.state.prefs.playerCtrlTheme;

  static final SpringDescription _solidArtSpring =
      SpringDescription.withDampingRatio(mass: 1.0, stiffness: 140, ratio: 0.96);
  static final SpringDescription _leanArtSpring =
      SpringDescription.withDampingRatio(mass: 1.0, stiffness: 210, ratio: 0.94);
  static final SpringDescription _evArtSpring =
      SpringDescription.withDampingRatio(mass: 1.0, stiffness: 185, ratio: 0.95);

  late final Ticker _ticker;
  double _animTime = 0.0;
  Duration _lastTick = Duration.zero;
  Size _lastSize = Size.zero;
  late PrefsData _lastPrefs;
  late double _lastUiScale;

  // Persistent-tile Speed Dial row morph (mobile HomePreviewGridMath parity!)
  late final AnimationController _sdMorphCtrl =
      AnimationController.unbounded(vsync: this, value: 1.0);
  late int _sdFromRows;
  late int _sdToRows;

  // Zero-allocation Float64List ring buffers for live preview Audio Spectrum
  Float64List _specLive = Float64List(48);
  Float64List _specT1 = Float64List(48);
  Float64List _specT2 = Float64List(48);
  Float64List _specT3 = Float64List(48);
  final ValueNotifier<int> _frameN = ValueNotifier<int>(0);

  // Cloned ImageInfo ownership + pre-baked blurred backdrop image (ZERO live saveLayer blur/frame & zero UAF!)
  String _loadedArtUrl = '';
  ImageInfo? _artInfo;
  ui.Image? _artBlurred;
  ImageStream? _artStream;
  ImageStreamListener? _artListener;
  final Map<String, ImageInfo> _sdInfos = {};
  final Map<String, (ImageStream, ImageStreamListener)> _sdStreams = {};

  // Organic tapered mobile WaveformMath.fallbackEnvelope-style preview waveform
  static const List<double> _sampleWave = [
    0.16, 0.28, 0.44, 0.56, 0.72, 0.64, 0.84, 0.92, 0.76, 0.88, 0.96, 0.80,
    0.66, 0.78, 0.94, 0.86, 0.72, 0.58, 0.68, 0.82, 0.90, 0.74, 0.62, 0.76,
    0.88, 0.95, 0.82, 0.68, 0.78, 0.86, 0.72, 0.60, 0.74, 0.88, 0.92, 0.78,
    0.66, 0.80, 0.86, 0.70, 0.58, 0.64, 0.52, 0.42, 0.30, 0.20,
  ];

  bool _needsPreviewTicker() {
    final p = widget.store.state.prefs;
    // Animate when Audio Spectrum is visible OR Material wavy seekbar is visible
    final matCtrlW =
        (1.0 - _solCtrlCtrl.value - _leanCtrlCtrl.value - _evCtrlCtrl.value)
            .clamp(0.0, 1.0);
    return p.spectrumEnabled ||
        _specOnCtrl.value > 0.01 ||
        ((!p.seekWaveform || _waveOnCtrl.value < 0.99) && matCtrlW > 0.02);
  }

  void _syncPreviewTicker() {
    final want = _needsPreviewTicker();
    if (want && !_ticker.isActive) {
      _lastTick = Duration.zero;
      _ticker.start();
    } else if (!want && _ticker.isActive) {
      _ticker.stop();
      _lastTick = Duration.zero;
    }
  }

  Future<void> _bakeBlurredArt(ui.Image src, String urlAtStart) async {
    try {
      const dim = 96;
      final rec = ui.PictureRecorder();
      final c = Canvas(rec, const Rect.fromLTWH(0, 0, 96, 96));
      final paint = Paint()
        ..filterQuality = FilterQuality.medium
        ..imageFilter = ImageFilter.blur(sigmaX: 10, sigmaY: 10);
      final srcR = Rect.fromLTWH(0, 0, src.width.toDouble(), src.height.toDouble());
      c.drawImageRect(src, srcR, const Rect.fromLTWH(0, 0, 96, 96), paint);
      final pic = rec.endRecording();
      final img = await pic.toImage(dim, dim);
      pic.dispose();
      if (!mounted || _loadedArtUrl != urlAtStart) {
        img.dispose();
        return;
      }
      _artBlurred?.dispose();
      _artBlurred = img;
      _frameN.value = (_frameN.value + 1) & 0x7FFFFFFF;
    } catch (_) {}
  }

  @override
  void initState() {
    super.initState();
    // Eagerly capture initial prefs & scale so the VERY FIRST setting change diffs cleanly!
    _lastPrefs = widget.store.state.prefs;
    _lastUiScale = widget.store.uiScale;
    _sdFromRows = _lastPrefs.speedDialRows.clamp(1, 4);
    _sdToRows = _sdFromRows;
    widget.store.addListener(_syncPrefsFromStore);
    _syncArtworkStreams();
    _ticker = createTicker((elapsed) {
      final dt = _lastTick == Duration.zero
          ? 0.016
          : ((elapsed - _lastTick).inMicroseconds / 1e6).clamp(0.001, 0.04);
      _lastTick = elapsed;
      _animTime += dt;
      if (widget.store.state.prefs.spectrumEnabled || _specOnCtrl.value > 0.01) {
        _stepPreviewSpectrum(dt);
      }
      _frameN.value = (_frameN.value + 1) & 0x7FFFFFFF;
      _syncPreviewTicker();
    });
    _syncPreviewTicker();
  }

  void _stepPreviewSpectrum(double dt) {
    final p = widget.store.state.prefs;
    final count = p.spectrumDensity.clamp(16, 96);
    if (_specLive.length != count) {
      Float64List resize(Float64List src) {
        final out = Float64List(count);
        if (src.isEmpty) return out;
        for (int i = 0; i < count; i++) {
          final idx =
              ((i / math.max(1, count - 1)) * (src.length - 1)).round();
          out[i] = src[idx.clamp(0, src.length - 1)];
        }
        return out;
      }

      _specLive = resize(_specLive);
      _specT1 = resize(_specT1);
      _specT2 = resize(_specT2);
      _specT3 = resize(_specT3);
    }
    if (p.spectrumMotionBlur) {
      final recycled = _specT3;
      _specT3 = _specT2;
      _specT2 = _specT1;
      _specT1 = recycled;
      _specT1.setAll(0, _specLive);
    }

    final tk = widget.store.tickNotifier.value;
    final sm = (p.spectrumSmoothPct / 100.0).clamp(0.0, 1.0);
    final omega = lerpDouble(34.0, 5.5, sm)!;
    final k = 1.0 - math.exp(-omega * dt);

    if (tk.playing && tk.spec.isNotEmpty) {
      for (int i = 0; i < count; i++) {
        final idx =
            ((i / math.max(1, count - 1)) * (tk.spec.length - 1)).round();
        final tgt = tk.spec[idx.clamp(0, tk.spec.length - 1)].clamp(0.0, 1.0);
        _specLive[i] += (tgt - _specLive[i]) * k;
      }
    } else {
      final raw = List.generate(count, (i) {
        final f = i / math.max(1, count - 1);
        final bassWeight = 1.0 - 0.32 * f;
        final v = (0.24 +
                0.38 * math.sin(f * 11.0 + _animTime * 3.6).abs() +
                0.24 * math.cos(f * 19.0 - _animTime * 2.3).abs() +
                0.14 * math.sin(f * 5.0 + _animTime * 1.4).abs()) *
            bassWeight;
        return v.clamp(0.06, 0.96);
      });
      final target = arrangeSpectrumBands(raw, p.spectrumLayout);
      for (int i = 0; i < count; i++) {
        _specLive[i] += (target[i] - _specLive[i]) * k;
      }
    }
  }

  void _syncArtworkStreams() {
    final cur = widget.store.state.current;
    final nextArt = cur != null ? widget.store.artUrl(cur.th, size: 256) : '';
    if (nextArt != _loadedArtUrl) {
      if (_artStream != null && _artListener != null) {
        _artStream!.removeListener(_artListener!);
      }
      _artStream = null;
      _artListener = null;
      _loadedArtUrl = nextArt;
      if (nextArt.isEmpty) {
        _artInfo?.dispose();
        _artInfo = null;
        _artBlurred?.dispose();
        _artBlurred = null;
      } else {
        final provider = ResizeImage(
          NetworkImage(nextArt, headers: widget.store.authHeaders),
          width: 256,
        );
        final stream = provider.resolve(const ImageConfiguration());
        late final ImageStreamListener listener;
        listener = ImageStreamListener(
          (info, _) {
            if (!mounted || _loadedArtUrl != nextArt) return;
            final cloned = info.clone();
            _artInfo?.dispose();
            _artInfo = cloned;
            _frameN.value = (_frameN.value + 1) & 0x7FFFFFFF;
            unawaited(_bakeBlurredArt(cloned.image, nextArt));
          },
          onError: (_, _) {},
        );
        _artStream = stream;
        _artListener = listener;
        stream.addListener(listener);
      }
    }

    // Load up to 6 real Speed Dial thumbnails and prune stale entries to prevent memory leaks!
    final activeUrls = <String>{};
    for (final song in widget.store.home.speedDial.take(6)) {
      final url = widget.store.artUrl(song.th, size: 128);
      if (url.isEmpty) continue;
      activeUrls.add(url);
      if (_sdStreams.containsKey(url)) continue;
      final provider = ResizeImage(
        NetworkImage(url, headers: widget.store.authHeaders),
        width: 128,
      );
      final stream = provider.resolve(const ImageConfiguration());
      late final ImageStreamListener listener;
      listener = ImageStreamListener(
        (info, _) {
          if (!mounted || !_sdStreams.containsKey(url)) return;
          final cloned = info.clone();
          _sdInfos[url]?.dispose();
          _sdInfos[url] = cloned;
          _frameN.value = (_frameN.value + 1) & 0x7FFFFFFF;
        },
        onError: (_, _) {},
      );
      _sdStreams[url] = (stream, listener);
      stream.addListener(listener);
    }
    for (final stale in _sdStreams.keys.where((k) => !activeUrls.contains(k)).toList()) {
      final pair = _sdStreams.remove(stale);
      pair?.$1.removeListener(pair.$2);
      _sdInfos.remove(stale)?.dispose();
    }
  }

  void _syncPrefsFromStore() {
    if (!mounted) return;
    final p = widget.store.state.prefs;
    final op = _lastPrefs;
    final scale = widget.store.uiScale;

    _syncArtworkStreams();

    if (p.speedDialRows != op.speedDialRows) {
      _sdFromRows = _sdToRows;
      _sdToRows = p.speedDialRows.clamp(1, 4);
      _sdMorphCtrl.value = 0.0;
      _spring(_sdMorphCtrl, 1.0, SonivaMotion.liquid);
      _spring(_rowsCtrl, p.speedDialRows.clamp(1, 4).toDouble(),
          SonivaMotion.liquid);
    }
    if (p.seekWaveform != op.seekWaveform) {
      _spring(_waveOnCtrl, p.seekWaveform ? 1.0 : 0.0,
          SonivaMotion.spatialDefault);
    }
    if (p.seekWaveformPos != op.seekWaveformPos) {
      _spring(_wavePosCtrl, p.seekWaveformPos.clamp(0, 2).toDouble(),
          SonivaMotion.spatialDefault);
    }
    if (p.spectrumEnabled != op.spectrumEnabled) {
      _spring(_specOnCtrl, p.spectrumEnabled ? 1.0 : 0.0,
          SonivaMotion.spatialDefault);
    }
    if (p.desktopShowTabLabels != op.desktopShowTabLabels ||
        p.desktopAlwaysCompactDock != op.desktopAlwaysCompactDock) {
      final showLbl = p.desktopShowTabLabels && !p.desktopAlwaysCompactDock;
      _spring(_tabLblCtrl, showLbl ? 1.0 : 0.0, SonivaMotion.spatialDefault);
    }
    if (p.desktopAlwaysCompactDock != op.desktopAlwaysCompactDock) {
      _spring(
          _compactDockCtrl, p.desktopAlwaysCompactDock ? 1.0 : 0.0, SonivaMotion.liquid);
    }
    if (p.blur != op.blur) {
      _spring(_blurCtrl, p.blur ? 1.0 : 0.0, SonivaMotion.spatialDefault);
    }
    if (p.dynPlayer != op.dynPlayer) {
      _spring(_dynArtCtrl, p.dynPlayer ? 1.0 : 0.0, SonivaMotion.themeMorph);
    }
    if ((scale - _lastUiScale).abs() > 0.003) {
      _lastUiScale = scale;
      _spring(_uiScaleCtrl, scale, SonivaMotion.spatialDefault);
    }
    if (p.homeCategoryBg != op.homeCategoryBg) {
      _spring(_catBgAccentCtrl, p.homeCategoryBg == 1 ? 1.0 : 0.0,
          SonivaMotion.spatialDefault);
      _spring(_catBgGrayCtrl, p.homeCategoryBg == 2 ? 1.0 : 0.0,
          SonivaMotion.spatialDefault);
    }
    if (p.playerArtTheme != op.playerArtTheme) {
      final spec = switch (p.playerArtTheme) {
        PlayerThemeStyle.solid => _solidArtSpring,
        PlayerThemeStyle.lean => _leanArtSpring,
        PlayerThemeStyle.everything => _evArtSpring,
        _ => SonivaMotion.liquid,
      };
      _spring(_solArtCtrl,
          p.playerArtTheme == PlayerThemeStyle.solid ? 1.0 : 0.0, spec);
      _spring(_leanArtCtrl,
          p.playerArtTheme == PlayerThemeStyle.lean ? 1.0 : 0.0, spec);
      _spring(_evArtCtrl,
          p.playerArtTheme == PlayerThemeStyle.everything ? 1.0 : 0.0, spec);
      _artFxTarget = p.playerArtTheme;
      _artFxCtrl.value = 0.0;
      _artFxCtrl.animateWith(
          SpringSimulation(SonivaMotion.effectsSlow, 0.0, 1.0, 0.0));
    }
    if (p.playerCtrlTheme != op.playerCtrlTheme) {
      _spring(
          _solCtrlCtrl,
          p.playerCtrlTheme == PlayerThemeStyle.solid ? 1.0 : 0.0,
          SonivaMotion.liquid);
      _spring(
          _leanCtrlCtrl,
          p.playerCtrlTheme == PlayerThemeStyle.lean ? 1.0 : 0.0,
          SonivaMotion.liquid);
      _spring(
          _evCtrlCtrl,
          p.playerCtrlTheme == PlayerThemeStyle.everything ? 1.0 : 0.0,
          SonivaMotion.liquid);
      _ctrlFxTarget = p.playerCtrlTheme;
      _ctrlFxCtrl.value = 0.0;
      _ctrlFxCtrl.animateWith(
          SpringSimulation(SonivaMotion.effectsSlow, 0.0, 1.0, 0.0));
    }
    _lastPrefs = p;
    _syncPreviewTicker();
    _frameN.value = (_frameN.value + 1) & 0x7FFFFFFF;
  }

  void _spring(AnimationController c, double target, SpringDescription desc) {
    c.animateWith(SpringSimulation(desc, c.value, target, c.velocity));
  }

  void _updateCamera(Size size) {
    if (size.width <= 1 || size.height <= 1) return;
    final (homeR, playerR) =
        _computeDualRects(size, widget.landscape ? 1.0 : 0.0);
    final cam = computePreviewCamera(
      widget.focus,
      homeR,
      playerR,
      size,
      widget.landscape,
    );
    _spring(_zoomCtrl, cam.zoom, SonivaMotion.liquid);
    _spring(_panXCtrl, cam.panX, SonivaMotion.liquid);
    _spring(_panYCtrl, cam.panY, SonivaMotion.liquid);
    final isHome = widget.focus == PreviewFocus.speedDial ||
        widget.focus == PreviewFocus.tabBar ||
        widget.focus == PreviewFocus.uiScale;
    final isPlayer = widget.focus == PreviewFocus.artwork ||
        widget.focus == PreviewFocus.controls ||
        widget.focus == PreviewFocus.spectrum ||
        widget.focus == PreviewFocus.palette;
    _spring(_homeFocusCtrl, isHome ? 1.0 : 0.0, SonivaMotion.spatialDefault);
    _spring(
        _playerFocusCtrl, isPlayer ? 1.0 : 0.0, SonivaMotion.spatialDefault);
  }

  @override
  void didUpdateWidget(covariant _LiveAppearancePreviewCard oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (oldWidget.store != widget.store) {
      oldWidget.store.removeListener(_syncPrefsFromStore);
      widget.store.addListener(_syncPrefsFromStore);
    }
    if (widget.landscape != oldWidget.landscape) {
      _spring(_landCtrl, widget.landscape ? 1.0 : 0.0, SonivaMotion.liquid);
      _updateCamera(_lastSize);
    }
    if (widget.focus != oldWidget.focus) {
      _updateCamera(_lastSize);
    }
    _syncPrefsFromStore();
  }

  @override
  void dispose() {
    widget.store.removeListener(_syncPrefsFromStore);
    if (_artStream != null && _artListener != null) {
      _artStream!.removeListener(_artListener!);
    }
    _artInfo?.dispose();
    _artBlurred?.dispose();
    for (final entry in _sdStreams.values) {
      entry.$1.removeListener(entry.$2);
    }
    _sdStreams.clear();
    for (final info in _sdInfos.values) {
      info.dispose();
    }
    _sdInfos.clear();
    _ticker.dispose();
    _frameN.dispose();
    _landCtrl.dispose();
    _rowsCtrl.dispose();
    _sdMorphCtrl.dispose();
    _waveOnCtrl.dispose();
    _wavePosCtrl.dispose();
    _specOnCtrl.dispose();
    _tabLblCtrl.dispose();
    _compactDockCtrl.dispose();
    _blurCtrl.dispose();
    _uiScaleCtrl.dispose();
    _dynArtCtrl.dispose();
    _catBgAccentCtrl.dispose();
    _catBgGrayCtrl.dispose();
    _zoomCtrl.dispose();
    _panXCtrl.dispose();
    _panYCtrl.dispose();
    _homeFocusCtrl.dispose();
    _playerFocusCtrl.dispose();
    _solArtCtrl.dispose();
    _leanArtCtrl.dispose();
    _evArtCtrl.dispose();
    _solCtrlCtrl.dispose();
    _leanCtrlCtrl.dispose();
    _evCtrlCtrl.dispose();
    _artFxCtrl.dispose();
    _ctrlFxCtrl.dispose();
    super.dispose();
  }

  static (Rect, Rect) _computeDualRects(Size size, double lp) {
    final w = size.width;
    final h = size.height;
    const gap = 14.0;
    final pw = math.min((w - gap) * 0.47, h * 0.50);
    final ph = math.min(pw / 0.56, h * 0.92);
    final px0 = (w - (pw * 2 + gap)) * 0.5;
    final py0 = (h - ph) * 0.5;

    final lh = math.min((h - gap) * 0.47, w / 1.62);
    final lw = math.min(lh * 1.62, w * 0.94);
    final lx0 = (w - lw) * 0.5;
    final ly0 = (h - (lh * 2 + gap)) * 0.5;

    var hr = Rect.lerp(
        Rect.fromLTWH(px0, py0, pw, ph), Rect.fromLTWH(lx0, ly0, lw, lh), lp)!;
    var pr = Rect.lerp(Rect.fromLTWH(px0 + pw + gap, py0, pw, ph),
        Rect.fromLTWH(lx0, ly0 + lh + gap, lw, lh), lp)!;

    final ov = hr.intersect(pr);
    if (!ov.isEmpty && ov.width > 0 && ov.height > 0) {
      final sep = math.min(ov.width, ov.height) * 0.52;
      hr = hr.shift(Offset(-sep * 0.6, -sep * 0.6));
      pr = pr.shift(Offset(sep * 0.6, sep * 0.6));
    }
    return (hr, pr);
  }

  /// Derives a live preview scheme so toggling "アートワークの色を使う" ALWAYS previews a distinct
  /// dynamic artwork accent even when no song is currently playing (while Everything stays strictly monochrome!).
  SonivaScheme _previewEffectiveScheme(SonivaScheme base, double dynP) {
    if (widget.store.state.current != null ||
        dynP <= 0.005 ||
        base.style.ev > 0.5) {
      return base;
    }
    final effDyn = dynP * (1.0 - base.style.ev).clamp(0.0, 1.0);
    // Sample artwork ("新宝島") signature cyan-teal dynamic palette
    final artAccent =
        base.dark ? const Color(0xFF7ADBF0) : const Color(0xFF00677D);
    final artCont =
        base.dark ? const Color(0xFF004E5F) : const Color(0xFFB5EBFA);
    final artOnCont =
        base.dark ? const Color(0xFFB5EBFA) : const Color(0xFF001F27);
    final artTert =
        base.dark ? const Color(0xFFFFB2BE) : const Color(0xFF9C3E57);
    return SonivaScheme(
      dark: base.dark,
      primary: Color.lerp(base.primary, artAccent, effDyn)!,
      onPrimary: base.onPrimary,
      primaryContainer: Color.lerp(base.primaryContainer, artCont, effDyn)!,
      onPrimaryContainer: Color.lerp(base.onPrimaryContainer, artOnCont, effDyn)!,
      secondary: base.secondary,
      secondaryContainer: Color.lerp(base.secondaryContainer, artCont, effDyn * 0.55)!,
      onSecondaryContainer: base.onSecondaryContainer,
      tertiary: Color.lerp(base.tertiary, artTert, effDyn)!,
      tertiaryContainer: base.tertiaryContainer,
      onTertiaryContainer: base.onTertiaryContainer,
      surface: base.surface,
      surfaceLowest: base.surfaceLowest,
      surfaceLow: base.surfaceLow,
      surfaceContainer: base.surfaceContainer,
      surfaceHigh: base.surfaceHigh,
      surfaceHighest: base.surfaceHighest,
      onSurface: base.onSurface,
      onSurfaceVariant: base.onSurfaceVariant,
      outline: base.outline,
      outlineVariant: base.outlineVariant,
      inverseSurface: base.inverseSurface,
      inverseOnSurface: base.inverseOnSurface,
      error: base.error,
      onError: base.onError,
      style: base.style,
      artStyle: base.artStyle,
      ctrlStyle: base.ctrlStyle,
    );
  }

  @override
  Widget build(BuildContext context) {
    final cs = widget.cs;
    final prefs = widget.store.state.prefs;
    final focused = widget.focus != PreviewFocus.full;
    final focusLabel = switch (widget.focus) {
      PreviewFocus.palette => 'カラーとテーマ',
      PreviewFocus.uiScale => 'UI スケール (${(widget.store.uiScale * 100).round()}%)',
      PreviewFocus.speedDial => 'ホーム・スピードダイヤル',
      PreviewFocus.tabBar => '下部ドック・ブラー',
      PreviewFocus.controls => 'シークバー・波形',
      PreviewFocus.spectrum => 'オーディオスペクトラム',
      PreviewFocus.artwork => 'ジャケット表示',
      PreviewFocus.full => 'ライブプレビュー',
    };

    return Container(
      width: double.infinity,
      padding: const EdgeInsets.all(18),
      decoration: BoxDecoration(
        color: cs.surfaceContainer,
        borderRadius: BorderRadius.circular(cs.cardRadius),
      ),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Row(
            children: [
              Expanded(
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Text(
                      focusLabel,
                      maxLines: 1,
                      overflow: TextOverflow.ellipsis,
                      style: TextStyle(
                        fontFamily: kFontSans,
                        fontSize: 15.5,
                        fontWeight: FontWeight.w600,
                        color: cs.onSurface,
                      ),
                    ),
                    Text(
                      '${AppThemeStyle.label(prefs.appTheme)} • ${cs.dark ? 'ダーク' : 'ライト'}',
                      style: TextStyle(
                        fontFamily: kFontSans,
                        fontSize: 11.5,
                        color: cs.onSurfaceVariant,
                      ),
                    ),
                  ],
                ),
              ),
              AnimatedOpacity(
                duration: const Duration(milliseconds: 180),
                opacity: focused ? 1.0 : 0.0,
                child: IgnorePointer(
                  ignoring: !focused,
                  child: Padding(
                    padding: const EdgeInsets.only(right: 8),
                    child: M3PillButton(
                      label: '全体表示',
                      icon: Icons.fullscreen_exit_rounded,
                      primary: true,
                      cs: cs,
                      padding: const EdgeInsets.symmetric(
                          horizontal: 12, vertical: 7),
                      onTap: () => widget.onFocusChanged(PreviewFocus.full),
                    ),
                  ),
                ),
              ),
              M3PillButton(
                label: widget.landscape ? '横表示' : '縦表示',
                icon: Icons.screen_rotation_rounded,
                tonal: true,
                cs: cs,
                padding:
                    const EdgeInsets.symmetric(horizontal: 12, vertical: 7),
                onTap: widget.onToggleLandscape,
              ),
            ],
          ),
          const SizedBox(height: 12),
          Expanded(
            child: LayoutBuilder(
              builder: (_, box) {
                final sz = Size(box.maxWidth, box.maxHeight);
                if (sz != _lastSize) {
                  _lastSize = sz;
                  WidgetsBinding.instance.addPostFrameCallback((_) {
                    if (mounted) _updateCamera(sz);
                  });
                }
                return ClipRRect(
                  borderRadius: BorderRadius.circular(20),
                  child: ColoredBox(
                    color: cs.surfaceLowest,
                    child: GestureDetector(
                      behavior: HitTestBehavior.opaque,
                      onTapUp: (d) {
                        if (widget.focus != PreviewFocus.full) {
                          widget.onFocusChanged(PreviewFocus.full);
                          return;
                        }
                        final (hr, pr) = _computeDualRects(
                            sz, _landCtrl.value.clamp(0.0, 1.0));
                        if (hr.contains(d.localPosition)) {
                          widget.onFocusChanged(PreviewFocus.speedDial);
                        } else if (pr.contains(d.localPosition)) {
                          widget.onFocusChanged(PreviewFocus.controls);
                        }
                      },
                      child: AnimatedBuilder(
                        animation: Listenable.merge([
                          _landCtrl,
                          _rowsCtrl,
                          _sdMorphCtrl,
                          _waveOnCtrl,
                          _wavePosCtrl,
                          _specOnCtrl,
                          _tabLblCtrl,
                          _compactDockCtrl,
                          _blurCtrl,
                          _uiScaleCtrl,
                          _dynArtCtrl,
                          _catBgAccentCtrl,
                          _catBgGrayCtrl,
                          _zoomCtrl,
                          _panXCtrl,
                          _panYCtrl,
                          _homeFocusCtrl,
                          _playerFocusCtrl,
                          _solArtCtrl,
                          _leanArtCtrl,
                          _evArtCtrl,
                          _solCtrlCtrl,
                          _leanCtrlCtrl,
                          _evCtrlCtrl,
                          _artFxCtrl,
                          _ctrlFxCtrl,
                          _frameN,
                        ]),
                        builder: (_, _) {
                          final dynP = _dynArtCtrl.value.clamp(0.0, 1.0);
                          final effCs = _previewEffectiveScheme(cs, dynP);
                          final effPs = _previewEffectiveScheme(widget.ps, dynP);
                          final realWf = widget.store.state.waveform;
                          final sdThumbImgs = [
                            for (final s in widget.store.home.speedDial.take(6))
                              _sdInfos[widget.store.artUrl(s.th, size: 128)]
                                  ?.image,
                          ];
                          return RepaintBoundary(
                            child: CustomPaint(
                              key: const Key('appearance_live_preview_paint'),
                              size: sz,
                              painter: _DualPreviewPainter(
                                cs: effCs,
                                ps: effPs,
                                prefs: prefs,
                                title: widget.store.state.current?.t ?? '新宝島',
                                artist:
                                    widget.store.state.current?.displayArtist ??
                                        'サカナクション',
                                artImage: _artInfo?.image,
                                artBlurred: _artBlurred,
                                sdThumbImages: sdThumbImgs,
                                landP: _landCtrl.value.clamp(0.0, 1.0),
                                rowsP: _rowsCtrl.value.clamp(1.0, 4.0),
                                sdFromRows: _sdFromRows,
                                sdToRows: _sdToRows,
                                sdMorphP: _sdMorphCtrl.value.clamp(0.0, 1.0),
                                waveOnP: _waveOnCtrl.value.clamp(0.0, 1.0),
                                wavePosP: _wavePosCtrl.value.clamp(0.0, 2.0),
                                specOnP: _specOnCtrl.value.clamp(0.0, 1.0),
                                tabLblP: _tabLblCtrl.value.clamp(0.0, 1.0),
                                compactDockP: _compactDockCtrl.value.clamp(0.0, 1.0),
                                blurP: _blurCtrl.value.clamp(0.0, 1.0),
                                uiScaleP: _uiScaleCtrl.value.clamp(0.85, 1.40),
                                catAccentP: _catBgAccentCtrl.value.clamp(0.0, 1.0),
                                catGrayP: _catBgGrayCtrl.value.clamp(0.0, 1.0),
                                solArtP: _solArtCtrl.value.clamp(0.0, 1.0),
                                leanArtP: _leanArtCtrl.value.clamp(0.0, 1.0),
                                evArtP: _evArtCtrl.value.clamp(0.0, 1.0),
                                solCtrlP: _solCtrlCtrl.value.clamp(0.0, 1.0),
                                leanCtrlP: _leanCtrlCtrl.value.clamp(0.0, 1.0),
                                evCtrlP: _evCtrlCtrl.value.clamp(0.0, 1.0),
                                artFxP: _artFxCtrl.value.clamp(0.0, 1.0),
                                artFxTarget: _artFxTarget,
                                ctrlFxP: _ctrlFxCtrl.value.clamp(0.0, 1.0),
                                ctrlFxTarget: _ctrlFxTarget,
                                zoom: _zoomCtrl.value.clamp(0.85, 2.6),
                                panX: _panXCtrl.value,
                                panY: _panYCtrl.value,
                                homeDim: _playerFocusCtrl.value.clamp(0.0, 1.0),
                                playerDim: _homeFocusCtrl.value.clamp(0.0, 1.0),
                                timeSec: _animTime,
                                specLive: _specLive,
                                specT1: _specT1,
                                specT2: _specT2,
                                specT3: _specT3,
                                sampleWave: (realWf != null && realWf.isNotEmpty)
                                    ? realWf
                                    : _sampleWave,
                              ),
                            ),
                          );
                        },
                      ),
                    ),
                  ),
                );
              },
            ),
          ),
        ],
      ),
    );
  }
}

class _DualPreviewPainter extends CustomPainter {
  final SonivaScheme cs;
  final SonivaScheme ps;
  final PrefsData prefs;
  final String title;
  final String artist;
  final ui.Image? artImage;
  final ui.Image? artBlurred;
  final List<ui.Image?> sdThumbImages;
  final double landP;
  final double rowsP;
  final int sdFromRows;
  final int sdToRows;
  final double sdMorphP;
  final double waveOnP;
  final double wavePosP;
  final double specOnP;
  final double tabLblP;
  final double compactDockP;
  final double blurP;
  final double uiScaleP;
  final double catAccentP;
  final double catGrayP;
  final double solArtP;
  final double leanArtP;
  final double evArtP;
  final double solCtrlP;
  final double leanCtrlP;
  final double evCtrlP;
  final double artFxP;
  final int artFxTarget;
  final double ctrlFxP;
  final int ctrlFxTarget;
  final double zoom;
  final double panX;
  final double panY;
  final double homeDim;
  final double playerDim;
  final double timeSec;
  final List<double> specLive;
  final List<double> specT1;
  final List<double> specT2;
  final List<double> specT3;
  final List<double> sampleWave;

  const _DualPreviewPainter({
    required this.cs,
    required this.ps,
    required this.prefs,
    required this.title,
    required this.artist,
    required this.artImage,
    required this.artBlurred,
    required this.sdThumbImages,
    required this.landP,
    required this.rowsP,
    required this.sdFromRows,
    required this.sdToRows,
    required this.sdMorphP,
    required this.waveOnP,
    required this.wavePosP,
    required this.specOnP,
    required this.tabLblP,
    required this.compactDockP,
    required this.blurP,
    required this.uiScaleP,
    required this.catAccentP,
    required this.catGrayP,
    required this.solArtP,
    required this.leanArtP,
    required this.evArtP,
    required this.solCtrlP,
    required this.leanCtrlP,
    required this.evCtrlP,
    required this.artFxP,
    required this.artFxTarget,
    required this.ctrlFxP,
    required this.ctrlFxTarget,
    required this.zoom,
    required this.panX,
    required this.panY,
    required this.homeDim,
    required this.playerDim,
    required this.timeSec,
    required this.specLive,
    required this.specT1,
    required this.specT2,
    required this.specT3,
    required this.sampleWave,
  });

  static void _drawImageCover(
      Canvas canvas, ui.Image img, Rect dst, Radius radius, double alpha) {
    final iw = img.width.toDouble();
    final ih = img.height.toDouble();
    if (iw <= 0 || ih <= 0) return;
    final srcAspect = iw / ih;
    final dstAspect = dst.width / math.max(1.0, dst.height);
    Rect src;
    if (srcAspect > dstAspect) {
      final sw = ih * dstAspect;
      src = Rect.fromLTWH((iw - sw) * 0.5, 0, sw, ih);
    } else {
      final sh = iw / dstAspect;
      src = Rect.fromLTWH(0, (ih - sh) * 0.5, iw, sh);
    }
    canvas.save();
    canvas.clipRRect(RRect.fromRectAndRadius(dst, radius));
    canvas.drawImageRect(
      img,
      src,
      dst,
      Paint()
        ..filterQuality = FilterQuality.medium
        ..color = Colors.white.withValues(alpha: alpha.clamp(0.0, 1.0)),
    );
    canvas.restore();
  }

  /// Mirrored edge-stretched Solid watercolor bleed helper for live Appearance preview (`SolidBleed` parity).
  static void _drawPreviewEdgeStretched(
      Canvas canvas, ui.Image img, Rect pr, Rect art, double alpha) {
    final a = alpha.clamp(0.0, 1.0);
    if (a <= 0.01 || img.width <= 0 || img.height <= 0) return;
    final bw = img.width.toDouble();
    final bh = img.height.toDouble();
    final sq = math.min(bw, bh);
    final sL = (bw - sq) * 0.5;
    final sT = (bh - sq) * 0.5;
    final sR = sL + sq;
    final sB = sT + sq;
    final side = math.max(1.0, art.width);

    void mapStrip(double x0, double y0, double x1, double y1,
        Rect dst, bool flipX, bool flipY) {
      if (dst.width <= 0.5 || dst.height <= 0.5) return;
      final sx = math.max(1e-4, x1 - x0);
      final sy = math.max(1e-4, y1 - y0);
      final scX = flipX ? -dst.width / sx : dst.width / sx;
      final tx = flipX ? dst.right - x0 * scX : dst.left - x0 * scX;
      final scY = flipY ? -dst.height / sy : dst.height / sy;
      final ty = flipY ? dst.bottom - y0 * scY : dst.top - y0 * scY;
      final m = Float64List.fromList([
        scX, 0, 0, 0,
        0, scY, 0, 0,
        0, 0, 1, 0,
        tx, ty, 0, 1,
      ]);
      canvas.drawRect(
        dst,
        Paint()
          ..shader = ImageShader(img, TileMode.clamp, TileMode.clamp, m)
          ..filterQuality = FilterQuality.low
          ..color = Colors.white.withValues(alpha: a),
      );
    }

    final lf = (((art.left - pr.left) / side) / 2.8).clamp(0.06, 0.16);
    final rf = (((pr.right - art.right) / side) / 3.6).clamp(0.10, 0.22);
    final tf = (((art.top - pr.top) / side) / 2.8).clamp(0.06, 0.16);
    final bf = (((pr.bottom - art.bottom) / side) / 3.6).clamp(0.10, 0.22);
    final xSegs = <(double, double, double, double, bool)>[
      if (art.left > pr.left + 0.5) (sL, sL + sq * lf, pr.left, art.left, true),
      (sL, sR, art.left, art.right, false),
      if (pr.right > art.right + 0.5) (sR - sq * rf, sR, art.right, pr.right, true),
    ];
    final ySegs = <(double, double, double, double, bool)>[
      if (art.top > pr.top + 0.5) (sT, sT + sq * tf, pr.top, art.top, true),
      (sT, sB, art.top, art.bottom, false),
      if (pr.bottom > art.bottom + 0.5) (sB - sq * bf, sB, art.bottom, pr.bottom, true),
    ];
    for (final ys in ySegs) {
      for (final xs in xSegs) {
        mapStrip(xs.$1, ys.$1, xs.$2, ys.$2,
            Rect.fromLTRB(xs.$3, ys.$3, xs.$4, ys.$4), xs.$5, ys.$5);
      }
    }
  }

  @override
  void paint(Canvas canvas, Size size) {
    final w = size.width;
    final h = size.height;
    if (w < 60 || h < 60) return;

    final (hr, pr) =
        _LiveAppearancePreviewCardState._computeDualRects(size, landP);
    final u = math.max(
        0.52, (hr.width / 205.0) * (1.0 - landP) + (hr.height / 172.0) * landP);

    canvas.save();
    canvas.translate(w * 0.5 + panX, h * 0.5 + panY);
    canvas.scale(zoom, zoom);
    canvas.translate(-w * 0.5, -h * 0.5);

    _paintDesktopHomeWindow(canvas, hr, u);
    _paintDesktopPlayerWindow(canvas, pr, u);

    canvas.restore();
  }

  /// Mini frameless Desktop Soniva titlebar (`[● Soniva   − □ ×]`).
  void _paintWindowChrome(Canvas canvas, Rect r, double u, Color fg, Color muted) {
    final cy = r.top + 8.5 * u;
    canvas.drawCircle(
      Offset(r.left + 10 * u, cy),
      3.1 * u,
      Paint()..color = fg.withValues(alpha: 0.85),
    );
    _drawText(canvas, 'Soniva', Offset(r.left + 16 * u, cy - 3.6 * u),
        5.8 * u, fg.withValues(alpha: 0.9),
        bold: true);
    final cp = Paint()
      ..color = muted.withValues(alpha: 0.6)
      ..strokeWidth = 0.8 * u
      ..strokeCap = StrokeCap.round;
    canvas.drawLine(Offset(r.right - 26 * u, cy),
        Offset(r.right - 22 * u, cy), cp);
    canvas.drawRect(
      Rect.fromCenter(
          center: Offset(r.right - 16.5 * u, cy),
          width: 3.6 * u,
          height: 3.6 * u),
      Paint()
        ..style = PaintingStyle.stroke
        ..strokeWidth = 0.8 * u
        ..color = muted.withValues(alpha: 0.6),
    );
    canvas.drawLine(Offset(r.right - 11.2 * u, cy - 1.8 * u),
        Offset(r.right - 7.6 * u, cy + 1.8 * u), cp);
    canvas.drawLine(Offset(r.right - 7.6 * u, cy - 1.8 * u),
        Offset(r.right - 11.2 * u, cy + 1.8 * u), cp);
  }

  /// Authentic 4-pill Floating Desktop Dock (`[TabBar] [PlayBar/Collapse] [Volume] [Settings]`).
  void _paintDesktopDock(
    Canvas canvas,
    Rect frame,
    double u,
    SonivaScheme s, {
    required bool playerMode,
  }) {
    final scaleF = uiScaleP / 1.15;
    final dockH = (16.5 * u * lerpDouble(1.0, scaleF, 0.35)!).clamp(11.0, 26.0);
    final dockY = frame.bottom - dockH - 6.0 * u;
    final gap = 3.2 * u;
    // Synchronize tab bar width & labels identically across BOTH Home and Now Playing previews!
    final cd = compactDockP.clamp(0.0, 1.0);
    final effLblP = (tabLblP * (1.0 - cd)).clamp(0.0, 1.0);
    final tabW = lerpDouble(34.0, 66.0, effLblP)! * u;
    final widePlayW = math.min(frame.width * 0.30, 74.0 * u);
    final playW = playerMode ? dockH : lerpDouble(widePlayW, dockH, cd)!;
    final volW = lerpDouble(30.0 * u, dockH, cd)!;
    final setW = dockH;
    final totalW = tabW + gap + playW + gap + volW + gap + setW;
    final fit = totalW > frame.width - 14 * u
        ? (frame.width - 14 * u) / totalW
        : 1.0;

    final tw = tabW * fit;
    final pw = playW * fit;
    final vw = volW * fit;
    final sw = setW * fit;
    final gp = gap * fit;
    final sx = frame.center.dx - (tw + gp + pw + gp + vw + gp + sw) * 0.5;

    final fillCol = s.dockFill().withValues(alpha: lerpDouble(0.97, 0.64, blurP)!);
    final playFill = s
        .dockFill(isPlaybar: true)
        .withValues(alpha: lerpDouble(0.97, 0.66, blurP)!);

    void drawGlassPill(Rect r, Color col) {
      final rr = RRect.fromRectAndRadius(r, Radius.circular(r.height * 0.5));
      if (blurP > 0.04) {
        // Simulated soft frosted halo under the glass pill so Blur ON vs OFF is unmistakable!
        canvas.drawRRect(
          rr,
          Paint()
            ..color = s.surface.withValues(alpha: 0.32 * blurP)
            ..maskFilter = MaskFilter.blur(BlurStyle.normal, 4.5 * u * blurP),
        );
      }
      canvas.drawRRect(rr, Paint()..color = col);
      if (blurP > 0.04) {
        canvas.drawRRect(
          rr,
          Paint()
            ..shader = LinearGradient(
              begin: Alignment.topCenter,
              end: Alignment.bottomCenter,
              colors: [
                Colors.white.withValues(alpha: 0.14 * blurP),
                Colors.transparent,
              ],
            ).createShader(r),
        );
      }
    }

    // 1) Tab Bar Pill (synchronized across BOTH Home & Now Playing windows!)
    final tabR = Rect.fromLTWH(sx, dockY, tw, dockH);
    drawGlassPill(tabR, fillCol);
    final slotW = (tw - 4 * u) / 3.0;
    if (!playerMode) {
      canvas.drawRRect(
        RRect.fromRectAndRadius(
          Rect.fromLTWH(tabR.left + 2 * u, tabR.top + 2 * u, slotW, dockH - 4 * u),
          Radius.circular((dockH - 4 * u) * 0.5),
        ),
        Paint()..color = s.tabPillFill,
      );
    }
    const tabNames = ['ホーム', '検索', '一覧'];
    for (int i = 0; i < 3; i++) {
      final cx = tabR.left + 2 * u + slotW * (i + 0.5);
      final cy = tabR.center.dy;
      final fg = (!playerMode && i == 0) ? s.tabActiveFg : s.onSurfaceVariant;
      final lblVis = tabLblP.clamp(0.0, 1.0);
      final showLbl = lblVis > 0.04 && slotW > 11 * u;
      final iconX = lerpDouble(cx, cx - slotW * 0.24, lblVis)!;
      canvas.drawCircle(Offset(iconX, cy), 2.1 * u, Paint()..color = fg);
      if (showLbl) {
        final blurSig = 2.6 * u * (1.0 - lblVis);
        if (blurSig > 0.08) {
          canvas.saveLayer(
            Rect.fromLTWH(
                iconX - 2 * u, tabR.top - 4 * u, slotW + 4 * u, dockH + 8 * u),
            Paint()
              ..imageFilter = ImageFilter.blur(sigmaX: blurSig, sigmaY: blurSig),
          );
        }
        _drawText(
          canvas,
          tabNames[i],
          Offset(iconX + 3.4 * u, cy - 2.6 * u),
          4.1 * u * (uiScaleP / 1.15).clamp(0.85, 1.15),
          fg.withValues(alpha: Curves.easeOutCubic.transform(lblVis)),
          bold: !playerMode && i == 0,
        );
        if (blurSig > 0.08) canvas.restore();
      }
    }

    // 2) PlayBar Pill (or 1-Icon Collapse Circle in Now Playing!)
    final playR = Rect.fromLTWH(tabR.right + gp, dockY, pw, dockH);
    drawGlassPill(playR, playFill);
    if (playerMode) {
      canvas.drawCircle(playR.center, dockH * 0.34,
          Paint()..color = s.secondaryContainer);
      final p = Path()
        ..moveTo(playR.center.dx - 2.5 * u, playR.center.dy - 1 * u)
        ..lineTo(playR.center.dx, playR.center.dy + 1.6 * u)
        ..lineTo(playR.center.dx + 2.5 * u, playR.center.dy - 1 * u);
      canvas.drawPath(
        p,
        Paint()
          ..style = PaintingStyle.stroke
          ..strokeWidth = 1.2 * u
          ..strokeCap = StrokeCap.round
          ..color = s.onSecondaryContainer,
      );
    } else {
      final artD = dockH - 4.4 * u;
      final cx = lerpDouble(playR.left + 2.2 * u + artD * 0.5, playR.center.dx, cd)!;
      canvas.drawCircle(
        Offset(cx, playR.center.dy),
        artD * 0.5,
        Paint()..color = s.primary,
      );
      final wideVis = (1.0 - cd * 1.4).clamp(0.0, 1.0);
      if (wideVis > 0.02 && pw > dockH + 8 * u) {
        canvas.drawRRect(
          RRect.fromRectAndRadius(
            Rect.fromLTWH(playR.left + artD + 5 * u, playR.top + 4 * u,
                math.max(6.0, pw - artD - 20 * u), 3.2 * u),
            Radius.circular(1.6 * u),
          ),
          Paint()..color = s.onSurface.withValues(alpha: 0.78 * wideVis),
        );
        canvas.drawRRect(
          RRect.fromRectAndRadius(
            Rect.fromLTWH(playR.left + artD + 5 * u, playR.top + 9 * u,
                math.max(4.0, (pw - artD - 20 * u) * 0.6), 2.2 * u),
            Radius.circular(1.1 * u),
          ),
          Paint()..color = s.onSurfaceVariant.withValues(alpha: 0.52 * wideVis),
        );
        canvas.drawCircle(
          Offset(playR.right - 7 * u, playR.center.dy),
          4.2 * u,
          Paint()..color = s.primary.withValues(alpha: wideVis),
        );
      }
    }

    // 3) Volume Pill (morphs smoothly to 1-icon circle when compactDockP -> 1!)
    final volR = Rect.fromLTWH(playR.right + gp, dockY, vw, dockH);
    drawGlassPill(volR, fillCol);
    if (cd > 0.55) {
      canvas.drawCircle(
        volR.center,
        2.5 * u,
        Paint()
          ..color = s.onSurface
              .withValues(alpha: ((cd - 0.55) / 0.45).clamp(0.0, 1.0)),
      );
    } else {
      final vl = volR.left + 5 * u;
      final vr = volR.right - 5 * u;
      final vx = lerpDouble(vl, vr, 0.72)!;
      canvas.drawLine(
        Offset(vl, volR.center.dy),
        Offset(vr, volR.center.dy),
        Paint()
          ..strokeWidth = 2.0 * u
          ..strokeCap = StrokeCap.round
          ..color = s.onSurface.withValues(alpha: 0.18),
      );
      canvas.drawLine(
        Offset(vl, volR.center.dy),
        Offset(vx, volR.center.dy),
        Paint()
          ..strokeWidth = 2.0 * u
          ..strokeCap = StrokeCap.round
          ..color = s.signalAccent,
      );
      canvas.drawRRect(
        RRect.fromRectAndRadius(
          Rect.fromCenter(
              center: Offset(vx, volR.center.dy), width: 1.8 * u, height: 7 * u),
          Radius.circular(1.0 * u),
        ),
        Paint()..color = s.signalAccent,
      );
    }

    // 4) Settings Circle
    final setR = Rect.fromLTWH(volR.right + gp, dockY, sw, dockH);
    drawGlassPill(setR, fillCol);
    canvas.drawCircle(
      setR.center,
      2.6 * u,
      Paint()
        ..style = PaintingStyle.stroke
        ..strokeWidth = 1.3 * u
        ..color = s.onSurfaceVariant,
    );
  }

  void _paintDesktopHomeWindow(Canvas canvas, Rect hr, double u) {
    canvas.save();
    final frameR = RRect.fromRectAndRadius(hr, Radius.circular(14 * u));
    canvas.clipRRect(frameR);
    canvas.drawRect(hr, Paint()..color = cs.surface);

    // Everything background fixed dot-matrix (mobile NothingCanvasFrame parity!)
    final fgInvert = prefs.desktopEvForegroundInvertDots;
    if (!fgInvert && cs.style.ev > 0.01) {
      paintNothingDotField(
        canvas,
        hr.size,
        dark: cs.dark,
        strength: cs.style.ev,
        invertForeground: false,
        step: math.max(10.0, 14.0 * u),
        radius: math.max(0.55, 0.55 * u),
        bounds: hr,
      );
    }

    _paintWindowChrome(canvas, hr, u, cs.onSurface, cs.onSurfaceVariant);

    final scaleF = uiScaleP / 1.15;
    final padH = 10 * u;
    final hdrY = hr.top + 17 * u;

    // Greeting + Soniva Title (scaled live by UI Scale slider!)
    _drawText(canvas, 'こんにちは', Offset(hr.left + padH, hdrY),
        5.0 * u * scaleF, cs.onSurfaceVariant);
    _drawText(canvas, 'Soniva', Offset(hr.left + padH, hdrY + 6.5 * u * scaleF),
        10.5 * u * scaleF, cs.onSurface,
        bold: true);

    // Mood chips row
    final chipY = hdrY + 21 * u * scaleF;
    const moods = ['リラックス', 'フォーカス', 'ワークアウト', 'エナジー'];
    final chipRad = (cs.pillRadius.clamp(6.0, 14.0) * 0.42 * u).clamp(2.2 * u, 5.0 * u);
    final selChipBg = Color.lerp(cs.secondaryContainer, cs.inverseSurface, cs.style.ev)!;
    final selChipFg = Color.lerp(cs.onSecondaryContainer, cs.inverseOnSurface, cs.style.ev)!;
    double cx = hr.left + padH;
    for (int i = 0; i < moods.length; i++) {
      final cw = (20 + moods[i].length * 3.8) * u * lerpDouble(1.0, scaleF, 0.4)!;
      if (cx + cw > hr.right - padH) break;
      final cr = Rect.fromLTWH(cx, chipY, cw, 9.5 * u);
      canvas.drawRRect(
        RRect.fromRectAndRadius(cr, Radius.circular(chipRad)),
        Paint()..color = i == 0 ? selChipBg : cs.surfaceHigh,
      );
      _drawText(
        canvas,
        moods[i],
        Offset(cx + 4 * u, chipY + 2 * u),
        4.4 * u * lerpDouble(1.0, scaleF, 0.4)!,
        i == 0 ? selChipFg : cs.onSurfaceVariant,
      );
      cx += cw + 3.5 * u;
    }

    // Category card color smoothly interpolated across all 4 global themes & homeCategoryBg
    final accentCardBg = cs.homeCategoryFill(1);
    final grayCardBg = cs.homeCategoryFill(2);
    final sdCardBg = Color.lerp(
      Color.lerp(cs.surfaceContainer, accentCardBg, catAccentP)!,
      grayCardBg,
      catGrayP,
    )!;
    final cardRad = (cs.cardRadius * 0.35 * u).clamp(4.5 * u, 9.5 * u);

    // Speed Dial Bento Card
    final sdTop = chipY + 13 * u;
    final availBelow = math.max(46.0, hr.bottom - sdTop - 8 * u);
    final sdH = (availBelow * lerpDouble(0.50, 0.66, (rowsP - 1.0) / 3.0)!)
        .clamp(34.0, availBelow * 0.72);
    final sdBox = Rect.fromLTWH(hr.left + padH, sdTop, hr.width - padH * 2, sdH);
    canvas.drawRRect(
      RRect.fromRectAndRadius(sdBox, Radius.circular(cardRad)),
      Paint()..color = sdCardBg,
    );
    _drawText(canvas, 'スピードダイヤル', Offset(sdBox.left + 6 * u, sdBox.top + 4 * u),
        5.5 * u * lerpDouble(1.0, scaleF, 0.4)!, cs.onSurface,
        bold: true);

    // Mobile HomePreviewGridMath persistent-tile Speed Dial morph (zero row-snap pop!)
    final gridTop = sdBox.top + 13 * u;
    final gridH = math.max(12.0, sdBox.bottom - gridTop - 5 * u);
    final gap = 2.8 * u;
    Map<int, (Rect, bool)> computeSlots(int rCnt) {
      final tSz = ((gridH - (rCnt - 1.0) * gap) / rCnt).clamp(7.0 * u, 26.0 * u);
      final cCnt = ((sdBox.width - 12 * u) / (tSz + gap)).floor().clamp(3, 9);
      final map = <int, (Rect, bool)>{};
      int id = 0;
      for (int c = 0; c < cCnt; c++) {
        for (int r = 0; r < rCnt; r++) {
          final tr = Rect.fromLTWH(
            sdBox.left + 6 * u + c * (tSz + gap),
            gridTop + r * (tSz + gap),
            tSz,
            tSz,
          );
          final isDice = c == cCnt - 1 && r == rCnt - 1;
          map[isDice ? -1 : id++] = (tr, isDice);
        }
      }
      return map;
    }

    final fromSlots = computeSlots(sdFromRows.clamp(1, 4));
    final toSlots = computeSlots(sdToRows.clamp(1, 4));
    final mt = sdMorphP.clamp(0.0, 1.0);
    const tileColors = [
      Color(0xFF2B7A8C), Color(0xFFB85D78), Color(0xFF5A6AC2),
      Color(0xFFC98A3C), Color(0xFF3E8E6E), Color(0xFF8C52B5),
    ];

    void paintSdTile(int id, Rect tr, bool isDice, double alpha) {
      if (alpha <= 0.01) return;
      final rad = Radius.circular(3.5 * u);
      if (isDice) {
        canvas.drawRRect(
          RRect.fromRectAndRadius(tr, rad),
          Paint()..color = cs.primaryContainer.withValues(alpha: alpha),
        );
        final pr = math.max(0.9, tr.width * 0.085);
        final pipP =
            Paint()..color = cs.onPrimaryContainer.withValues(alpha: alpha);
        for (final (fx, fy) in const [
          (0.28, 0.28), (0.72, 0.28), (0.50, 0.50), (0.28, 0.72), (0.72, 0.72),
        ]) {
          canvas.drawCircle(
              Offset(tr.left + tr.width * fx, tr.top + tr.height * fy), pr, pipP);
        }
      } else {
        final ui.Image? realThumb = (id == 0 && artImage != null)
            ? artImage
            : (id < sdThumbImages.length ? sdThumbImages[id] : null);
        if (realThumb != null) {
          _drawImageCover(canvas, realThumb, tr, rad, alpha);
        } else {
          final col = Color.lerp(
                  tileColors[id % tileColors.length], cs.primary, 0.22)!
              .withValues(alpha: alpha);
          canvas.drawRRect(
              RRect.fromRectAndRadius(tr, rad), Paint()..color = col);
        }
      }
    }

    canvas.save();
    canvas.clipRRect(RRect.fromRectAndRadius(sdBox, Radius.circular(9 * u)));
    if (mt < 0.995) {
      final exitA = (1.0 - mt * 1.45).clamp(0.0, 1.0);
      if (exitA > 0.01) {
        for (final e in fromSlots.entries) {
          if (!toSlots.containsKey(e.key)) {
            final s = lerpDouble(1.0, 0.85, mt)!;
            final r = Rect.fromCenter(
              center: e.value.$1.center,
              width: e.value.$1.width * s,
              height: e.value.$1.height * s,
            );
            paintSdTile(e.key, r, e.value.$2, exitA);
          }
        }
      }
    }
    final enterA = ((mt - 0.12) / 0.88).clamp(0.0, 1.0);
    for (final e in toSlots.entries) {
      final prev = fromSlots[e.key];
      if (prev != null) {
        final r = Rect.lerp(prev.$1, e.value.$1, mt)!;
        paintSdTile(e.key, r, e.value.$2, 1.0);
      } else if (enterA > 0.01) {
        final s = lerpDouble(0.85, 1.0, mt)!;
        final r = Rect.fromCenter(
          center: e.value.$1.center,
          width: e.value.$1.width * s,
          height: e.value.$1.height * s,
        );
        paintSdTile(e.key, r, e.value.$2, enterA);
      }
    }
    canvas.restore();

    // Paired Mix (62%) + Trending (38%) Bento Shelves BELOW Speed Dial
    // (intentionally extending under the floating dock so Material Blur shows vivid glass!)
    final mixTop = sdBox.bottom + 5.5 * u;
    final mixH = math.max(24.0, hr.bottom - mixTop - 4 * u);
    final mixBoxVis = (catAccentP + catGrayP).clamp(0.0, 1.0);
    final mixBg = Color.lerp(
      accentCardBg,
      grayCardBg,
      (catGrayP / math.max(0.01, mixBoxVis)).clamp(0.0, 1.0),
    )!;
    final fullW = hr.width - padH * 2;
    final leftW = fullW * 0.60;
    final rightW = fullW - leftW - 5 * u;
    final mixR = Rect.fromLTWH(hr.left + padH, mixTop, leftW, mixH);
    final trendR = Rect.fromLTWH(mixR.right + 5 * u, mixTop, rightW, mixH);

    if (mixBoxVis > 0.01) {
      final p = Paint()..color = mixBg.withValues(alpha: mixBg.a * mixBoxVis);
      canvas.drawRRect(
          RRect.fromRectAndRadius(mixR, Radius.circular(cardRad)), p);
      canvas.drawRRect(
          RRect.fromRectAndRadius(trendR, Radius.circular(cardRad)), p);
    }
    _drawText(canvas, '曲のミックス', Offset(mixR.left + 6 * u, mixR.top + 4 * u),
        5.2 * u, cs.onSurface,
        bold: true);
    for (int i = 0; i < 3; i++) {
      final ry = mixR.top + 13 * u + i * 9.5 * u;
      if (ry + 6 * u > hr.bottom) break;
      canvas.drawRRect(
        RRect.fromRectAndRadius(
            Rect.fromLTWH(mixR.left + 6 * u, ry, 7 * u, 7 * u),
            Radius.circular(2.2 * u)),
        Paint()..color = tileColors[(i + 2) % tileColors.length],
      );
      final titleBarX = mixR.left + 16 * u;
      if (i == 0 && cs.style.ev > 0.5) {
        canvas.drawCircle(
          Offset(titleBarX + 1.4 * u, ry + 2.7 * u),
          1.4 * u,
          Paint()..color = kNothingRed,
        );
      }
      final xOff = (i == 0 && cs.style.ev > 0.5) ? 4.5 * u : 0.0;
      canvas.drawRRect(
        RRect.fromRectAndRadius(
            Rect.fromLTWH(titleBarX + xOff, ry + 1.5 * u,
                math.max(4.0, leftW * 0.52 - xOff), 2.5 * u),
            Radius.circular(1.2 * u)),
        Paint()..color = cs.onSurface.withValues(alpha: 0.65),
      );
      canvas.drawRRect(
        RRect.fromRectAndRadius(
            Rect.fromLTWH(titleBarX, ry + 5 * u, leftW * 0.34, 1.8 * u),
            Radius.circular(1 * u)),
        Paint()..color = cs.onSurfaceVariant.withValues(alpha: 0.45),
      );
    }
    _drawText(canvas, '急上昇', Offset(trendR.left + 6 * u, trendR.top + 4 * u),
        5.2 * u, cs.onSurface,
        bold: true);
    final cardSz = math.min(rightW - 12 * u, 22 * u);
    if (cardSz > 8) {
      canvas.drawRRect(
        RRect.fromRectAndRadius(
            Rect.fromLTWH(trendR.left + 6 * u, trendR.top + 13 * u, cardSz, cardSz),
            Radius.circular(4 * u)),
        Paint()
          ..shader = LinearGradient(
            colors: [cs.primary, cs.tertiary],
            begin: Alignment.topLeft,
            end: Alignment.bottomRight,
          ).createShader(Rect.fromLTWH(
              trendR.left + 6 * u, trendR.top + 13 * u, cardSz, cardSz)),
      );
    }

    // Authentic 4-Pill Desktop Floating Dock on top of Home content!
    _paintDesktopDock(canvas, hr, u, cs, playerMode: false);

    // PC-exclusive Foreground Color-Inverted Everything Dots right inside preview!
    if (fgInvert && cs.style.ev > 0.01) {
      paintNothingDotField(
        canvas,
        hr.size,
        dark: cs.dark,
        strength: cs.style.ev,
        invertForeground: true,
        step: math.max(10.0, 14.0 * u),
        radius: math.max(0.55, 0.62 * u),
        bounds: hr,
      );
    }

    if (homeDim > 0.01) {
      canvas.drawRect(
          hr, Paint()..color = Colors.black.withValues(alpha: 0.42 * homeDim));
    }
    canvas.restore();
  }

  void _paintDesktopPlayerWindow(Canvas canvas, Rect pr, double u) {
    canvas.save();
    final frameR = RRect.fromRectAndRadius(pr, Radius.circular(14 * u));
    canvas.clipRRect(frameR);

    final solArtW = solArtP.clamp(0.0, 1.0);
    final leanArtW = leanArtP.clamp(0.0, 1.0);
    final evArtW = evArtP.clamp(0.0, 1.0);
    final matArtW = (1.0 - solArtW - leanArtW - evArtW).clamp(0.0, 1.0);
    final solCtrlW = solCtrlP.clamp(0.0, 1.0);
    final leanCtrlW = leanCtrlP.clamp(0.0, 1.0);
    final evCtrlW = evCtrlP.clamp(0.0, 1.0);
    final matCtrlW = (1.0 - solCtrlW - leanCtrlW - evCtrlW).clamp(0.0, 1.0);
    final fgInk = ps.dark ? Colors.white : ps.onSurface;
    final fgInvert = prefs.desktopEvForegroundInvertDots;

    // 1) Atmospheric base backdrop (Material / Lean / Solid / Everything)
    final baseBg =
        Color.lerp(ps.surface, ps.primaryContainer, ps.dark ? 0.16 : 0.14)!;
    canvas.drawRect(pr, Paint()..color = baseBg);
    final bgImg = artBlurred ?? artImage;
    if (bgImg != null) {
      _drawImageCover(canvas, bgImg, pr, Radius.zero, 1.0);
    } else {
      canvas.drawRect(
        pr,
        Paint()
          ..shader = LinearGradient(
            begin: Alignment.topLeft,
            end: Alignment.bottomRight,
            colors: [
              Color.lerp(ps.surface, ps.primaryContainer, ps.dark ? 0.44 : 0.36)!,
              Color.lerp(ps.surface, ps.tertiaryContainer, ps.dark ? 0.24 : 0.18)!,
              ps.surface,
            ],
          ).createShader(pr),
      );
    }

    // 1b) Solid full-bleed mirrored edge-stretched optical bleed (`SolidBleed` parity!)
    if (solArtW > 0.01) {
      final sideP = math.min(pr.width, pr.height * 0.62);
      final sideL = math.min(pr.height, pr.width * 0.52);
      final portArt = Rect.fromCenter(
        center: Offset(pr.left + pr.width * 0.5, pr.top + math.max(sideP * 0.5, pr.height * 0.31)),
        width: sideP,
        height: sideP,
      );
      final landArt = Rect.fromCenter(
        center: Offset(pr.left + pr.width * 0.27, pr.top + pr.height * 0.50),
        width: sideL,
        height: sideL,
      );
      final solArtR = Rect.lerp(portArt, landArt, landP)!;

      // Mirror-stretch blurred edge strips outward into controls & margins
      final stretchSrc = artBlurred ?? artImage;
      if (stretchSrc != null) {
        _drawPreviewEdgeStretched(canvas, stretchSrc, pr, solArtR, solArtW);
      }

      final sharpA = ((solArtW - 0.72) / 0.26).clamp(0.0, 1.0);
      if (sharpA > 0.01) {
        canvas.saveLayer(pr, Paint());
        if (artImage != null) {
          _drawImageCover(canvas, artImage!, solArtR, Radius.zero, sharpA);
        } else {
          canvas.drawRect(
            solArtR,
            Paint()
              ..shader = LinearGradient(
                begin: Alignment.topLeft,
                end: Alignment.bottomRight,
                colors: [
                  ps.primary.withValues(alpha: sharpA),
                  Color.lerp(ps.primary, ps.tertiary, 0.52)!
                      .withValues(alpha: sharpA),
                ],
              ).createShader(solArtR),
          );
        }
        canvas.drawRect(
          solArtR,
          Paint()
            ..blendMode = BlendMode.dstIn
            ..shader = LinearGradient(
              begin: landP < 0.5 ? Alignment.topCenter : Alignment.centerLeft,
              end: landP < 0.5 ? Alignment.bottomCenter : Alignment.centerRight,
              stops: const [0.0, 0.16, 0.56, 0.74, 0.88, 1.0],
              colors: const [
                Color(0x28FFFFFF),
                Colors.white,
                Colors.white,
                Color(0xB8FFFFFF),
                Color(0x42FFFFFF),
                Colors.transparent,
              ],
            ).createShader(solArtR),
        );
        canvas.drawRect(
          solArtR,
          Paint()
            ..blendMode = BlendMode.dstIn
            ..shader = LinearGradient(
              begin: landP < 0.5 ? Alignment.centerLeft : Alignment.topCenter,
              end: landP < 0.5 ? Alignment.centerRight : Alignment.bottomCenter,
              stops: const [0.0, 0.16, 0.84, 1.0],
              colors: const [
                Colors.transparent,
                Colors.white,
                Colors.white,
                Colors.transparent,
              ],
            ).createShader(solArtR),
        );
        canvas.restore();
      }
    }

    // 1c) Non-Everything readability scrim (lighter in Solid so stretched pigment shines through!)
    final nonEv = (1.0 - evArtW).clamp(0.0, 1.0);
    if (nonEv > 0.01) {
      canvas.drawRect(
        pr,
        Paint()
          ..shader = LinearGradient(
            begin: landP < 0.5 ? Alignment.topCenter : Alignment.centerLeft,
            end: landP < 0.5 ? Alignment.bottomCenter : Alignment.centerRight,
            stops: const [0.0, 0.54, 1.0],
            colors: [
              baseBg.withValues(
                  alpha: lerpDouble(ps.dark ? 0.40 : 0.52, 0.04, solArtW)! * nonEv),
              baseBg.withValues(
                  alpha: lerpDouble(ps.dark ? 0.74 : 0.80, 0.22, solArtW)! * nonEv),
              baseBg.withValues(
                  alpha: lerpDouble(0.90, 0.48, solArtW)! * nonEv),
            ],
          ).createShader(pr),
      );
    }

    // 1d) Everything frosted moody atmosphere + sparse fixed dots
    if (evArtW > 0.01) {
      final veilBase = ps.dark ? Colors.black : const Color(0xFFF4F4F6);
      canvas.drawRect(
        pr,
        Paint()
          ..shader = LinearGradient(
            begin: Alignment.topCenter,
            end: Alignment.bottomCenter,
            stops: const [0.0, 0.42, 1.0],
            colors: [
              veilBase.withValues(alpha: (ps.dark ? 0.70 : 0.74) * evArtW),
              veilBase.withValues(alpha: (ps.dark ? 0.56 : 0.62) * evArtW),
              veilBase.withValues(alpha: (ps.dark ? 0.84 : 0.82) * evArtW),
            ],
          ).createShader(pr),
      );
      if (!fgInvert) {
        paintNothingDotField(
          canvas,
          pr.size,
          dark: ps.dark,
          strength: evArtW,
          invertForeground: false,
          step: math.max(9.0, 13.5 * u),
          radius: math.max(0.55, 0.55 * u),
          bounds: pr,
        );
      }
    }

    _paintWindowChrome(canvas, pr, u, ps.onSurface, ps.onSurfaceVariant);

    // 2) Live animated Audio Spectrum (tinted w/ Nothing Red in Everything mode!)
    if (specOnP > 0.01 && specLive.isNotEmpty) {
      final n = specLive.length;
      final sw = pr.width / n;
      final bwRatio = (1.0 - prefs.spectrumGap.clamp(10, 85) / 100.0)
          .clamp(0.15, 0.90);
      final bw = math.max(1.2, sw * bwRatio);
      final hScale = (prefs.spectrumHeight.clamp(25, 100) / 100.0);
      final maxH = pr.height * 0.56 * hScale * specOnP;
      final opScale = (prefs.spectrumOpacity.clamp(15, 100) / 100.0) * specOnP;
      final rad = Radius.circular(bw * 0.5);
      final spCol = Color.lerp(
        ps.primary,
        kNothingRed,
        0.35 * math.max(evArtW, evCtrlW),
      )!;
      final spPaint = Paint();

      void drawBars(List<double> vals, double layerAlpha) {
        spPaint.color =
            spCol.withValues(alpha: (layerAlpha * opScale).clamp(0.0, 1.0));
        for (int i = 0; i < vals.length; i++) {
          final bh = math.max(1.5, vals[i].clamp(0.0, 1.0) * maxH);
          final x = pr.left + i * sw + (sw - bw) * 0.5;
          canvas.drawRRect(
            RRect.fromRectAndCorners(
              Rect.fromLTWH(x, pr.bottom - bh, bw, bh),
              topLeft: rad,
              topRight: rad,
            ),
            spPaint,
          );
        }
      }

      if (prefs.spectrumMotionBlur) {
        drawBars(specT3, 0.14);
        drawBars(specT2, 0.24);
        drawBars(specT1, 0.36);
      }
      drawBars(specLive, 0.58);
    }

    // 3) Jacket morphing seamlessly across Material (rounded) <-> Solid (full-bleed expand) <-> Lean (0px sharp square) <-> Everything (hardware plinth + L-brackets + red LED + 5-dot bar)!
    final stageTop = pr.top + 16 * u;
    final stageH = pr.height - 40 * u;
    final matSide = math.min(
      pr.width * (0.56 * (1 - landP) + 0.39 * landP),
      stageH * (0.44 * (1 - landP) + 0.78 * landP),
    );
    final solSide = lerpDouble(pr.width, math.min(pr.height, pr.width * 0.54), landP)!;
    final artS = (matSide * matArtW +
            solSide * solArtW +
            (matSide * 0.94) * leanArtW +
            (matSide * 0.86) * evArtW)
        .clamp(18.0, pr.width);
    final matCX = pr.left + pr.width * (0.50 * (1 - landP) + 0.25 * landP);
    final matCY = stageTop + stageH * (0.26 * (1 - landP) + 0.48 * landP);
    final solCX = pr.left + pr.width * (0.50 * (1 - landP) + 0.26 * landP);
    final solCY = pr.top + pr.height * (0.31 * (1 - landP) + 0.50 * landP);
    final sqCX = lerpDouble(matCX, solCX, solArtW)!;
    final sqCY = lerpDouble(matCY, solCY, solArtW)!;
    final artRect = Rect.fromCenter(
        center: Offset(sqCX, sqCY), width: artS, height: artS);
    final sqRad = 10.0 * u * matArtW + 6.5 * u * evArtW;
    final sqAlpha = (1.0 - ((solArtW - 0.80) / 0.18).clamp(0.0, 1.0));

    if (sqAlpha > 0.01) {
      // Celebratory Material selection glow pulse (`PlayerThemePreviewView.kt:2415`)
      if (artFxTarget == PlayerThemeStyle.material && artFxP < 0.98) {
        final ringA = math.sin(artFxP * math.pi) * 0.38;
        final ringR = math.max(1.0, artS * lerpDouble(0.52, 0.86, artFxP)!);
        canvas.drawCircle(
          artRect.center,
          ringR,
          Paint()
            ..shader = RadialGradient(
              colors: [ps.primary.withValues(alpha: ringA), Colors.transparent],
              stops: const [0.45, 1.0],
            ).createShader(Rect.fromCircle(center: artRect.center, radius: ringR)),
        );
      }

      // Everything hardware plinth + 4 precision corner brackets + 2 micro-dots + Signal Red live LED + 5-dot Glyph bar!
      if (evArtW > 0.02) {
        final fxPulse = (artFxTarget == PlayerThemeStyle.everything && artFxP < 0.98)
            ? math.sin(artFxP * math.pi)
            : 0.0;
        final plPad = 6.2 * u;
        final pbPad = 7.0 * u;
        final plR = Rect.fromLTRB(
          artRect.left - plPad,
          artRect.top - plPad,
          artRect.right + plPad,
          artRect.bottom + pbPad,
        );
        canvas.drawRRect(
          RRect.fromRectAndRadius(plR, Radius.circular(8.0 * u)),
          Paint()
            ..color = (ps.dark ? const Color(0xFF0E0E0E) : Colors.white)
                .withValues(alpha: 0.98 * evArtW),
        );
        final bk = 3.6 * u;
        final bo = 2.2 * u;
        final bL = plR.left - bo;
        final bT = plR.top - bo;
        final bR = plR.right + bo;
        final bB = plR.bottom + bo;
        final tkCol = Color.lerp(
          ps.dark ? const Color(0xFF4A4A4A) : const Color(0xFF9A9A9A),
          fgInk,
          fxPulse * 0.85,
        )!;
        final tkP = Paint()
          ..style = PaintingStyle.stroke
          ..strokeCap = StrokeCap.square
          ..strokeWidth = 0.85 * u
          ..color = tkCol.withValues(alpha: lerpDouble(0.70, 1.0, fxPulse)! * evArtW);
        canvas.drawLine(Offset(bL, bT + bk), Offset(bL, bT), tkP);
        canvas.drawLine(Offset(bL, bT), Offset(bL + bk, bT), tkP);
        canvas.drawLine(Offset(bR - bk, bT), Offset(bR, bT), tkP);
        canvas.drawLine(Offset(bR, bT), Offset(bR, bT + bk), tkP);
        canvas.drawLine(Offset(bL, bB - bk), Offset(bL, bB), tkP);
        canvas.drawLine(Offset(bL, bB), Offset(bL + bk, bB), tkP);
        canvas.drawLine(Offset(bR - bk, bB), Offset(bR, bB), tkP);
        canvas.drawLine(Offset(bR, bB), Offset(bR, bB - bk), tkP);

        final dotP = Paint()
          ..color = (ps.dark ? const Color(0xFF5A5A5A) : const Color(0xFF9A9A9A))
              .withValues(alpha: evArtW);
        canvas.drawCircle(
            Offset(plR.left + 4.4 * u, plR.top + 4.8 * u), 0.72 * u, dotP);
        canvas.drawCircle(
            Offset(plR.left + 6.6 * u, plR.top + 4.8 * u), 0.72 * u, dotP);
        canvas.drawCircle(
          Offset(plR.right - 5.0 * u, plR.top + 5.0 * u),
          1.75 * u,
          Paint()..color = kNothingRed.withValues(alpha: evArtW),
        );
        final botY = plR.bottom - pbPad * 0.45;
        final lit = (0.86 + fxPulse * 0.35).clamp(0.0, 1.0);
        for (int di = -2; di <= 2; di++) {
          final sc = di.abs() == 2 ? 0.45 : (di.abs() == 1 ? 0.72 : 1.0);
          canvas.drawCircle(
            Offset(artRect.center.dx + di * 3.4 * u, botY),
            0.70 * u,
            Paint()..color = fgInk.withValues(alpha: lit * sc * evArtW),
          );
        }
      }

      if (matArtW > 0.05) {
        canvas.drawRRect(
          RRect.fromRectAndRadius(
              artRect.shift(Offset(0, 3 * u)), Radius.circular(sqRad)),
          Paint()
            ..color = Colors.black.withValues(alpha: 0.30 * matArtW * sqAlpha)
            ..maskFilter = MaskFilter.blur(BlurStyle.normal, 7 * u),
        );
      }
      if (artImage != null) {
        _drawImageCover(canvas, artImage!, artRect, Radius.circular(sqRad), sqAlpha);
      } else {
        canvas.drawRRect(
          RRect.fromRectAndRadius(artRect, Radius.circular(sqRad)),
          Paint()
            ..shader = LinearGradient(
              begin: Alignment.topLeft,
              end: Alignment.bottomRight,
              colors: [
                ps.primary.withValues(alpha: sqAlpha),
                Color.lerp(ps.primary, ps.tertiary, 0.52)!
                    .withValues(alpha: sqAlpha),
              ],
            ).createShader(artRect),
        );
        canvas.drawCircle(
          artRect.center,
          artS * 0.26,
          Paint()..color = Colors.white.withValues(alpha: 0.18 * sqAlpha),
        );
        canvas.drawCircle(
          artRect.center,
          artS * 0.10,
          Paint()..color = ps.onPrimary.withValues(alpha: 0.75 * sqAlpha),
        );
      }

      // Celebratory Lean sharp hairline square flash (`PlayerThemePreviewView.kt:2487`)
      if (artFxTarget == PlayerThemeStyle.lean && artFxP < 0.98) {
        canvas.drawRect(
          artRect,
          Paint()
            ..style = PaintingStyle.stroke
            ..strokeWidth = 1.15 * u
            ..color = fgInk.withValues(alpha: math.sin(artFxP * math.pi) * 0.72),
        );
      }
    }

    // 4) Controls block (Right half in Landscape, stacked under jacket in Portrait)
    final ctrlL = pr.left + 14 * u + (pr.width * 0.49 - 14 * u) * landP;
    final ctrlW = math.max(36.0, pr.right - 14 * u - ctrlL);
    final ty = stageTop + stageH * (0.54 * (1 - landP) + 0.14 * landP);
    final scaleF = (uiScaleP / 1.15).clamp(0.85, 1.22);

    _drawText(canvas, title, Offset(ctrlL, ty), 9.2 * u * scaleF, ps.onSurface,
        bold: leanCtrlW < 0.5);
    _drawText(canvas, artist, Offset(ctrlL, ty + 11.5 * u * scaleF),
        6.6 * u * scaleF, ps.onSurfaceVariant);

    for (int i = 0; i < 3; i++) {
      canvas.drawCircle(
        Offset(ctrlL + ctrlW - (2 - i) * 9.5 * u - 4 * u, ty + 7 * u),
        3.8 * u,
        Paint()..color = fgInk.withValues(alpha: 0.13),
      );
    }

    // Output / Source / BPM chips row (adapts to Everything matte dark/light pills!)
    final chipY = ty + 22 * u * scaleF;
    double cx = ctrlL;
    final evChipBg = ps.dark ? const Color(0xFF0E0E0E) : Colors.white;
    for (final (lbl, accent) in const [('スピーカー', false), ('YTM', false), ('128 BPM', true)]) {
      final cw = (12 + lbl.length * 3.4) * u;
      if (cx + cw > ctrlL + ctrlW) break;
      final bg = Color.lerp(
        accent
            ? Color.lerp(ps.primaryContainer.withValues(alpha: 0.9),
                fgInk.withValues(alpha: 0.13), (solCtrlW + leanCtrlW).clamp(0.0, 1.0))!
            : fgInk.withValues(alpha: 0.11),
        evChipBg,
        evCtrlW,
      )!;
      canvas.drawRRect(
        RRect.fromRectAndRadius(
            Rect.fromLTWH(cx, chipY, cw, 9 * u), Radius.circular(4.5 * u)),
        Paint()..color = bg,
      );
      _drawText(
        canvas,
        lbl,
        Offset(cx + 4 * u, chipY + 1.8 * u),
        4.3 * u,
        (accent && matCtrlW > 0.5) ? ps.onPrimaryContainer : ps.onSurface,
        bold: accent,
      );
      cx += cw + 3.5 * u;
    }

    // 5) 4-Theme Seekbar + Optional Theme-Adapted Loudness Waveform (Material / Solid / Lean / Everything!)
    final seekBoxH = lerpDouble(16.0, 26.0, waveOnP)! * u;
    final seekTop = chipY + 11 * u;
    final seekBot = seekTop + seekBoxH;
    final wUpper = (1.0 - wavePosP).clamp(0.0, 1.0);
    final wLower = (1.0 - (wavePosP - 1.0).abs()).clamp(0.0, 1.0);
    final wBoth = (wavePosP - 1.0).clamp(0.0, 1.0);
    final upWeight = (wUpper + wBoth).clamp(0.0, 1.0);
    final dnWeight = (wLower + wBoth).clamp(0.0, 1.0);
    final cyFrac =
        (wUpper * 0.80 + wLower * 0.20 + wBoth * 0.59).clamp(0.20, 0.80);
    final sy = lerpDouble(
      seekTop + seekBoxH * 0.5,
      seekTop + seekBoxH * cyFrac,
      waveOnP,
    )!;
    const prog = 0.42;
    final thumbX = ctrlL + ctrlW * prog;
    final wfUnit = math.max(0.42, 0.52 * u);
    final activeCol = Color.lerp(
      ps.primary,
      fgInk,
      (0.75 * solCtrlW + 0.86 * leanCtrlW + 0.94 * evCtrlW).clamp(0.0, 1.0),
    )!;
    final inactCol = fgInk.withValues(alpha: 0.24);

    if (waveOnP > 0.01) {
      drawMobileSeekWaveform(
        canvas: canvas,
        left: ctrlL,
        right: ctrlL + ctrlW,
        top: seekTop + 1.0 * u,
        bottom: seekBot - 1.0 * u,
        cy: sy,
        progress: prog,
        buffered: 0.92,
        peaks: sampleWave,
        upWeight: upWeight,
        downWeight: dnWeight,
        bothWeight: wBoth,
        vis: waveOnP,
        activeColor: activeCol,
        inactiveColor: inactCol,
        unitPx: wfUnit,
        matW: matCtrlW,
        solidW: solCtrlW,
        leanW: leanCtrlW,
        evW: evCtrlW,
      );
    }

    // 5a) Solid capsule seekbar + celebratory glossy sheen sweep (`PlayerThemePreviewView.kt:2593`)
    if (solCtrlW > 0.01) {
      final barH = lerpDouble(4.2 * u, 1.8 * u, waveOnP)!;
      final barR = barH * 0.5;
      canvas.drawRRect(
        RRect.fromRectAndRadius(
            Rect.fromLTRB(ctrlL, sy - barR, ctrlL + ctrlW, sy + barR),
            Radius.circular(barR)),
        Paint()..color = inactCol.withValues(alpha: inactCol.a * solCtrlW),
      );
      canvas.drawRRect(
        RRect.fromRectAndRadius(
            Rect.fromLTRB(ctrlL, sy - barR, thumbX, sy + barR),
            Radius.circular(barR)),
        Paint()..color = activeCol.withValues(alpha: solCtrlW),
      );
      if (ctrlFxTarget == PlayerThemeStyle.solid && ctrlFxP < 0.98) {
        final sheenX = lerpDouble(ctrlL - 12 * u, ctrlL + ctrlW + 12 * u, ctrlFxP)!;
        final sheenA = math.sin(ctrlFxP * math.pi) * 0.78;
        canvas.drawRRect(
          RRect.fromRectAndRadius(
              Rect.fromLTRB(ctrlL, sy - barR, ctrlL + ctrlW, sy + barR),
              Radius.circular(barR)),
          Paint()
            ..shader = LinearGradient(
              colors: [
                Colors.transparent,
                Colors.white.withValues(alpha: sheenA),
                Colors.transparent,
              ],
            ).createShader(
                Rect.fromLTRB(sheenX - 16 * u, sy - barR, sheenX + 16 * u, sy + barR)),
        );
      }
    }

    // 5b) Material wavy seekbar + vertical pill thumb + wave pulse FX
    if (matCtrlW > 0.01) {
      final baseStroke = lerpDouble(2.4, 1.3, waveOnP)! * u;
      final thumbGap = 3.2 * u * (1.0 - 0.55 * waveOnP);
      final inactiveStart = math.min(ctrlL + ctrlW, thumbX + thumbGap);
      if (inactiveStart < ctrlL + ctrlW) {
        canvas.drawLine(
          Offset(inactiveStart, sy),
          Offset(ctrlL + ctrlW, sy),
          Paint()
            ..strokeWidth = baseStroke
            ..strokeCap = StrokeCap.round
            ..color = ps.secondaryContainer.withValues(alpha: 0.85 * matCtrlW),
        );
      }
      final actEnd = math.max(ctrlL, thumbX - thumbGap);
      if (actEnd > ctrlL + 0.5) {
        final pulse = (ctrlFxTarget == PlayerThemeStyle.material && ctrlFxP < 0.98)
            ? 1.0 + math.sin(ctrlFxP * math.pi) * 0.85
            : 1.0;
        final waveAmp = 2.0 * u * matCtrlW * (1.0 - 0.85 * waveOnP) * pulse;
        if (waveAmp > 0.12) {
          final wavePath = Path();
          const steps = 28;
          for (int i = 0; i <= steps; i++) {
            final f = i / steps;
            final x = ctrlL + (actEnd - ctrlL) * f;
            final env = math.min(f * 5, (1 - f) * 5).clamp(0.0, 1.0);
            final y = sy + math.sin(f * math.pi * 6 - timeSec * 4.2) * waveAmp * env;
            if (i == 0) {
              wavePath.moveTo(x, y);
            } else {
              wavePath.lineTo(x, y);
            }
          }
          canvas.drawPath(
            wavePath,
            Paint()
              ..style = PaintingStyle.stroke
              ..strokeWidth = baseStroke
              ..strokeCap = StrokeCap.round
              ..color = activeCol.withValues(alpha: matCtrlW),
          );
        } else {
          canvas.drawLine(
            Offset(ctrlL, sy),
            Offset(actEnd, sy),
            Paint()
              ..style = PaintingStyle.stroke
              ..strokeWidth = baseStroke
              ..strokeCap = StrokeCap.round
              ..color = activeCol.withValues(alpha: matCtrlW),
          );
        }
      }
      final thumbCy = lerpDouble(sy, seekTop + seekBoxH * 0.5, waveOnP)!;
      canvas.drawRRect(
        RRect.fromRectAndRadius(
          Rect.fromCenter(
              center: Offset(thumbX, thumbCy),
              width: 2.2 * u,
              height: lerpDouble(12.0 * u, seekBoxH - 2.0 * u, waveOnP)!),
          Radius.circular(1.2 * u),
        ),
        Paint()..color = activeCol.withValues(alpha: matCtrlW),
      );
    }

    // 5c) Lean razor-thin hairline baseline + tall vertical crosshair playhead
    if (leanCtrlW > 0.01) {
      final lw = 1.05 * u;
      canvas.drawLine(
        Offset(thumbX, sy),
        Offset(ctrlL + ctrlW, sy),
        Paint()
          ..strokeWidth = lw
          ..color = inactCol.withValues(alpha: inactCol.a * leanCtrlW),
      );
      canvas.drawLine(
        Offset(ctrlL, sy),
        Offset(thumbX, sy),
        Paint()
          ..strokeWidth = lw
          ..color = activeCol.withValues(alpha: leanCtrlW),
      );
      final curTop = lerpDouble(sy - 7.8 * u, seekTop, waveOnP)!;
      final curBot = lerpDouble(sy + 7.8 * u, seekBot, waveOnP)!;
      canvas.drawRect(
        Rect.fromLTRB(thumbX - lw * 0.5, curTop, thumbX + lw * 0.5, curBot),
        Paint()..color = fgInk.withValues(alpha: 0.96 * leanCtrlW),
      );
    }

    // 5d) Everything crisp track + crimson red playhead dot (w/ selection pulse FX!)
    if (evCtrlW > 0.01) {
      canvas.drawLine(
        Offset(thumbX, sy),
        Offset(ctrlL + ctrlW, sy),
        Paint()
          ..strokeWidth = 1.6 * u
          ..strokeCap = StrokeCap.round
          ..color = fgInk.withValues(alpha: 0.24 * evCtrlW),
      );
      canvas.drawLine(
        Offset(ctrlL, sy),
        Offset(thumbX, sy),
        Paint()
          ..strokeWidth = 1.6 * u
          ..strokeCap = StrokeCap.round
          ..color = fgInk.withValues(alpha: 0.96 * evCtrlW),
      );
      final dotPulse = (ctrlFxTarget == PlayerThemeStyle.everything && ctrlFxP < 0.98)
          ? 1.0 + math.sin(ctrlFxP * math.pi) * 0.55
          : 1.0;
      canvas.drawCircle(
        Offset(thumbX, sy),
        3.0 * u * evCtrlW * dotPulse,
        Paint()..color = kNothingRed.withValues(alpha: evCtrlW),
      );
    }

    // 6) 4-Theme Transport Controls (Material tonal / Solid borderless / Lean thin rings / Everything Red Play + White Skips!)
    final cy = seekBot + 16 * u;
    final cxMid = ctrlL + ctrlW * 0.5;
    final borderlessOrRing = (solCtrlW + leanCtrlW).clamp(0.0, 1.0);
    final pillBounce = (ctrlFxTarget == PlayerThemeStyle.material ||
            ctrlFxTarget == PlayerThemeStyle.everything)
        ? (1.0 + (ctrlFxP < 0.98 ? math.sin(ctrlFxP * math.pi) * 0.10 : 0.0))
        : 1.0;
    final playR = 11.2 * u * pillBounce;
    final skipR = 7.2 * u * lerpDouble(1.0, pillBounce, 0.8)!;
    final skipOff = 22.0 * u;

    final fillCircleW = (matCtrlW + evCtrlW).clamp(0.0, 1.0);
    if (fillCircleW > 0.01) {
      final evShare = (evCtrlW / math.max(0.01, fillCircleW)).clamp(0.0, 1.0);
      final playFill = Color.lerp(ps.primary, kNothingRed, evShare)!;
      final skipFill = Color.lerp(
        ps.secondaryContainer,
        ps.dark ? const Color(0xFFEDEDED) : Colors.white,
        evShare,
      )!;
      final playRad = lerpDouble(7.5 * u, playR, evShare)!;
      canvas.drawRRect(
        RRect.fromRectAndRadius(
          Rect.fromCenter(center: Offset(cxMid, cy), width: playR * 2, height: playR * 2),
          Radius.circular(playRad),
        ),
        Paint()..color = playFill.withValues(alpha: fillCircleW),
      );
      canvas.drawCircle(Offset(cxMid - skipOff, cy), skipR,
          Paint()..color = skipFill.withValues(alpha: fillCircleW));
      canvas.drawCircle(Offset(cxMid + skipOff, cy), skipR,
          Paint()..color = skipFill.withValues(alpha: fillCircleW));
    }

    if (leanCtrlW > 0.01) {
      final ringScale = (ctrlFxTarget == PlayerThemeStyle.lean && ctrlFxP < 0.98)
          ? lerpDouble(0.84, 1.0, ctrlFxP)!
          : 1.0;
      final rp = Paint()
        ..style = PaintingStyle.stroke
        ..strokeWidth = 1.1 * u
        ..color = fgInk.withValues(alpha: 0.88 * leanCtrlW);
      canvas.drawCircle(Offset(cxMid, cy), playR * ringScale, rp);
      canvas.drawCircle(Offset(cxMid - skipOff, cy), skipR * ringScale, rp);
      canvas.drawCircle(Offset(cxMid + skipOff, cy), skipR * ringScale, rp);
    }

    // Crisp pause bars & skip chevrons on top of Play/Prev/Next
    final glyphPulse = (ctrlFxTarget == PlayerThemeStyle.solid && ctrlFxP < 0.98)
        ? 1.0 + math.sin(ctrlFxP * math.pi) * 0.12
        : 1.0;
    final playGlyphCol = Color.lerp(
      Color.lerp(ps.onPrimary, fgInk, borderlessOrRing)!,
      Colors.white,
      evCtrlW,
    )!;
    final skipGlyphCol = Color.lerp(
      Color.lerp(ps.onSecondaryContainer, fgInk, borderlessOrRing)!,
      const Color(0xFF0D0E10),
      evCtrlW,
    )!;
    final barH = (7.2 * matCtrlW + 10.5 * solCtrlW + 6.8 * leanCtrlW + 8.0 * evCtrlW) *
        u *
        glyphPulse;
    final barW = math.max(1.4, 2.2 * u);
    final pgP = Paint()..color = playGlyphCol;
    canvas.drawRRect(
      RRect.fromRectAndRadius(
          Rect.fromCenter(center: Offset(cxMid - 2.3 * u, cy), width: barW, height: barH),
          Radius.circular(barW * 0.5)),
      pgP,
    );
    canvas.drawRRect(
      RRect.fromRectAndRadius(
          Rect.fromCenter(center: Offset(cxMid + 2.3 * u, cy), width: barW, height: barH),
          Radius.circular(barW * 0.5)),
      pgP,
    );
    final sDotR = (2.2 * matCtrlW + 3.0 * solCtrlW + 2.1 * leanCtrlW + 2.3 * evCtrlW) *
        u *
        glyphPulse;
    canvas.drawCircle(Offset(cxMid - skipOff, cy), sDotR, Paint()..color = skipGlyphCol);
    canvas.drawCircle(Offset(cxMid + skipOff, cy), sDotR, Paint()..color = skipGlyphCol);

    // Compact Now Playing Floating Dock (w/ collapse circle!)
    _paintDesktopDock(canvas, pr, u, ps, playerMode: true);

    // PC-exclusive Foreground Color-Inverted Everything Dots inside Player preview!
    if (fgInvert && math.max(cs.style.ev, evArtW) > 0.01) {
      paintNothingDotField(
        canvas,
        pr.size,
        dark: ps.dark,
        strength: math.max(cs.style.ev, evArtW),
        invertForeground: true,
        step: math.max(9.0, 13.5 * u),
        radius: math.max(0.55, 0.62 * u),
        bounds: pr,
      );
    }

    if (playerDim > 0.01) {
      canvas.drawRect(
          pr, Paint()..color = Colors.black.withValues(alpha: 0.42 * playerDim));
    }
    canvas.restore();
  }

  void _drawText(Canvas c, String s, Offset pos, double sz, Color col,
      {bool bold = false}) {
    final tp = TextPainter(
      text: TextSpan(
        text: s,
        style: TextStyle(
          fontFamily: kFontSans,
          fontSize: sz,
          fontWeight: bold ? FontWeight.w600 : FontWeight.w400,
          color: col,
        ),
      ),
      maxLines: 1,
      textDirection: TextDirection.ltr,
    )..layout(maxWidth: 180);
    tp.paint(c, pos);
    tp.dispose();
  }

  @override
  bool shouldRepaint(covariant _DualPreviewPainter old) => true;
}

// ============================================================================
// Interactive 10-Band PC Graphic Equalizer Canvas
// ============================================================================

class _GraphicEqEditor extends StatefulWidget {
  final List<double> bands;
  final SonivaScheme cs;
  final bool enabled;
  final bool curveMode;
  final void Function(int band, double db) onChange;

  const _GraphicEqEditor({
    required this.bands,
    required this.cs,
    required this.enabled,
    required this.curveMode,
    required this.onChange,
  });

  @override
  State<_GraphicEqEditor> createState() => _GraphicEqEditorState();
}

class _GraphicEqEditorState extends State<_GraphicEqEditor> {
  int? _dragBand;

  void _handlePoint(Offset local, Size sz, bool isStart) {
    const padL = 38.0;
    const padR = 16.0;
    const padV = 18.0;
    final fx = ((local.dx - padL) / math.max(1.0, sz.width - padL - padR))
        .clamp(0.0, 1.0);
    final band = (fx * 9.0).round().clamp(0, 9);
    if (isStart) _dragBand = band;
    final targetBand = widget.curveMode ? band : (_dragBand ?? band);

    final fy =
        ((local.dy - padV) / math.max(1.0, sz.height - padV * 2)).clamp(0.0, 1.0);
    final raw = (0.5 - fy) * 24.0;
    final snapped = raw.abs() < 0.38 ? 0.0 : (raw * 2.0).round() * 0.5;
    widget.onChange(targetBand, snapped);
  }

  @override
  Widget build(BuildContext context) {
    return LayoutBuilder(builder: (_, box) {
      final sz = Size(box.maxWidth, 260);
      return MouseRegion(
        cursor: _dragBand != null
            ? SystemMouseCursors.grabbing
            : SystemMouseCursors.click,
        child: GestureDetector(
          behavior: HitTestBehavior.opaque,
          onPanDown: (d) => _handlePoint(d.localPosition, sz, true),
          onPanUpdate: (d) => _handlePoint(d.localPosition, sz, false),
          onPanEnd: (_) => setState(() => _dragBand = null),
          onPanCancel: () => setState(() => _dragBand = null),
          child: SizedBox(
            width: sz.width,
            height: sz.height,
            child: CustomPaint(
              painter: _GraphicEqPainter(
                bands: widget.bands,
                cs: widget.cs,
                enabled: widget.enabled,
              ),
            ),
          ),
        ),
      );
    });
  }
}

class _GraphicEqPainter extends CustomPainter {
  final List<double> bands;
  final SonivaScheme cs;
  final bool enabled;
  const _GraphicEqPainter({
    required this.bands,
    required this.cs,
    required this.enabled,
  });

  @override
  void paint(Canvas canvas, Size size) {
    const padL = 38.0;
    const padR = 16.0;
    const padV = 18.0;
    final w = math.max(40.0, size.width - padL - padR);
    final h = math.max(40.0, size.height - padV * 2);
    final midY = padV + h * 0.5;
    final col =
        enabled ? cs.primary : cs.onSurfaceVariant.withValues(alpha: 0.5);

    for (final (lbl, f) in const [
      ('+12', 0.0), ('+6', 0.25), ('0dB', 0.5), ('-6', 0.75), ('-12', 1.0)
    ]) {
      final y = padV + h * f;
      canvas.drawLine(
        Offset(padL, y),
        Offset(padL + w, y),
        Paint()
          ..strokeWidth = f == 0.5 ? 1.4 : 0.8
          ..color = cs.onSurface.withValues(alpha: f == 0.5 ? 0.22 : 0.08),
      );
      final tp = TextPainter(
        text: TextSpan(
            text: lbl,
            style: TextStyle(
                fontFamily: kFontMono,
                fontSize: 10,
                color: cs.onSurfaceVariant)),
        textDirection: TextDirection.ltr,
      )..layout();
      tp.paint(canvas, Offset(padL - tp.width - 6, y - tp.height * 0.5));
      tp.dispose();
    }

    final pts = <Offset>[];
    final railPaint = Paint()
      ..strokeWidth = 3.5
      ..strokeCap = StrokeCap.round
      ..color = cs.onSurface.withValues(alpha: 0.10);
    final activeRail = Paint()
      ..strokeWidth = 3.5
      ..strokeCap = StrokeCap.round
      ..color = col.withValues(alpha: 0.75);

    for (int i = 0; i < 10; i++) {
      final x = padL + (i / 9.0) * w;
      final db = (i < bands.length ? bands[i] : 0.0).clamp(-12.0, 12.0);
      final y = midY - (db / 12.0) * (h * 0.5);
      canvas.drawLine(Offset(x, padV), Offset(x, padV + h), railPaint);
      canvas.drawLine(Offset(x, midY), Offset(x, y), activeRail);
      pts.add(Offset(x, y));
    }

    final curve = Path()..moveTo(pts[0].dx, pts[0].dy);
    final fill = Path()
      ..moveTo(pts[0].dx, midY)
      ..lineTo(pts[0].dx, pts[0].dy);
    for (int i = 0; i < 9; i++) {
      final mx = (pts[i].dx + pts[i + 1].dx) * 0.5;
      curve.cubicTo(mx, pts[i].dy, mx, pts[i + 1].dy, pts[i + 1].dx, pts[i + 1].dy);
      fill.cubicTo(mx, pts[i].dy, mx, pts[i + 1].dy, pts[i + 1].dx, pts[i + 1].dy);
    }
    fill
      ..lineTo(pts[9].dx, midY)
      ..close();

    canvas.drawPath(fill, Paint()..color = col.withValues(alpha: 0.14));
    canvas.drawPath(
      curve,
      Paint()
        ..style = PaintingStyle.stroke
        ..strokeWidth = 2.5
        ..strokeCap = StrokeCap.round
        ..color = col,
    );
    for (final pt in pts) {
      canvas.drawCircle(pt, 7.5, Paint()..color = col.withValues(alpha: 0.22));
      canvas.drawRRect(
        RRect.fromRectAndRadius(
            Rect.fromCenter(center: pt, width: 18, height: 9),
            const Radius.circular(4.5)),
        Paint()..color = col,
      );
    }
  }

  @override
  bool shouldRepaint(covariant _GraphicEqPainter old) =>
      old.enabled != enabled ||
      old.cs.primary != cs.primary ||
      old.cs.onSurface != cs.onSurface ||
      !listEquals(old.bands, bands);
}

class _EqMiniCurvePainter extends CustomPainter {
  final List<double> bands;
  final Color color;
  final Color zero;
  const _EqMiniCurvePainter({
    required this.bands,
    required this.color,
    required this.zero,
  });

  @override
  void paint(Canvas canvas, Size size) {
    final mid = size.height * 0.5;
    canvas.drawLine(
        Offset(0, mid), Offset(size.width, mid), Paint()..color = zero);
    if (bands.length < 2) return;
    final pts = <Offset>[
      for (int i = 0; i < bands.length; i++)
        Offset(
          (i / (bands.length - 1)) * size.width,
          mid - (bands[i].clamp(-12.0, 12.0) / 12.0) * (size.height * 0.40),
        ),
    ];
    final p = Path()..moveTo(pts[0].dx, pts[0].dy);
    for (int i = 0; i < pts.length - 1; i++) {
      final mx = (pts[i].dx + pts[i + 1].dx) * 0.5;
      p.cubicTo(mx, pts[i].dy, mx, pts[i + 1].dy, pts[i + 1].dx, pts[i + 1].dy);
    }
    canvas.drawPath(
      p,
      Paint()
        ..style = PaintingStyle.stroke
        ..strokeWidth = 2.0
        ..strokeCap = StrokeCap.round
        ..color = color,
    );
  }

  @override
  bool shouldRepaint(covariant _EqMiniCurvePainter old) =>
      old.color != color || old.zero != zero || !listEquals(old.bands, bands);
}

/// Shared Mobile-Ported Audio Spectrum Customization Section (`SettingsScreen.buildSpectrumSettingsSection`):
/// Used by BOTH Settings ("外観とテーマ") and Initial Setup Wizard ("再生画面とホーム").
Widget buildSpectrumSettingsSection({
  required SonivaStore store,
  required SonivaScheme cs,
  VoidCallback? onFocusSpectrum,
}) {
  final prefs = store.state.prefs;

  void fireFocus() => onFocusSpectrum?.call();

  Widget subHdr(String text) => Padding(
        padding: const EdgeInsets.only(top: 10, bottom: 6),
        child: Text(
          text,
          style: TextStyle(
            fontFamily: kFontSans,
            fontSize: 13,
            fontWeight: FontWeight.w600,
            color: cs.onSurfaceVariant,
          ),
        ),
      );

  Widget toggle(String title, String sub, bool val, ValueChanged<bool> onCh) =>
      Padding(
        padding: const EdgeInsets.symmetric(vertical: 5),
        child: Row(
          children: [
            Expanded(
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  Text(
                    title,
                    style: TextStyle(
                      fontFamily: kFontSans,
                      fontSize: 14.5,
                      fontWeight: FontWeight.w600,
                      color: cs.onSurface,
                    ),
                  ),
                  if (sub.isNotEmpty)
                    Text(
                      sub,
                      style: TextStyle(
                        fontFamily: kFontSans,
                        fontSize: 12,
                        color: cs.onSurfaceVariant,
                      ),
                    ),
                ],
              ),
            ),
            const SizedBox(width: 10),
            M3Switch(value: val, cs: cs, onChanged: onCh),
          ],
        ),
      );

  Widget sliderRow({
    required String title,
    required int val,
    required int minVal,
    required int maxVal,
    required int step,
    required String suffix,
    required String prefKey,
  }) {
    final norm = ((val - minVal) / (maxVal - minVal)).clamp(0.0, 1.0);
    int snap(double n) {
      final raw = minVal + n * (maxVal - minVal);
      return ((raw / step).round() * step).clamp(minVal, maxVal);
    }

    return Padding(
      padding: const EdgeInsets.only(top: 8, bottom: 2),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Row(
            children: [
              Text(
                title,
                style: TextStyle(
                  fontFamily: kFontSans,
                  fontSize: 13,
                  fontWeight: FontWeight.w600,
                  color: cs.onSurfaceVariant,
                ),
              ),
              const Spacer(),
              Text(
                '$val$suffix',
                style: TextStyle(
                  fontFamily: kFontMono,
                  fontSize: 12,
                  fontWeight: FontWeight.w600,
                  color: cs.onSurface,
                ),
              ),
            ],
          ),
          SonivaSmoothVolumeSlider(
            value: norm,
            cs: cs,
            onChanged: (n) {
              fireFocus();
              final next = snap(n);
              if (next != val) store.setPref(prefKey, next);
            },
          ),
        ],
      ),
    );
  }

  return Column(
    crossAxisAlignment: CrossAxisAlignment.start,
    children: [
      toggle(
        'オーディオスペクトラム',
        '再生画面の背景に音の周波数に合わせて動くバーを表示',
        prefs.spectrumEnabled,
        (v) {
          fireFocus();
          store.setPref('spectrum_enabled', v);
        },
      ),
      CollapsibleSection(
        key: const Key('spectrum_details_collapsible'),
        expanded: prefs.spectrumEnabled,
        child: Padding(
          padding: const EdgeInsets.only(top: 4),
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              subHdr('周波数の並び'),
              M3ConnectedGroup(
                labels: const ['低音→高音', '中央音圧', '左右対称'],
                selected: prefs.spectrumLayout.clamp(0, 2),
                cs: cs,
                onSelect: (i) {
                  fireFocus();
                  store.setPref('spectrum_layout', i);
                },
              ),
              const SizedBox(height: 6),
              toggle(
                'モーションブラー',
                'バーの動きになめらかな残像を加える',
                prefs.spectrumMotionBlur,
                (v) {
                  fireFocus();
                  store.setPref('spectrum_motion_blur', v);
                },
              ),
              toggle(
                '高度なカスタム',
                'スライダーで密度・間隔・高さ・透明度・なめらかさを細かく調整',
                prefs.spectrumAdvanced,
                (v) {
                  fireFocus();
                  store.setPref('spectrum_advanced', v);
                },
              ),
              // 1) Button preset mode (when "高度なカスタム" is OFF)
              CollapsibleSection(
                key: const Key('spectrum_basic_presets'),
                expanded: !prefs.spectrumAdvanced,
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    subHdr('バーの密度'),
                    M3ConnectedGroup(
                      labels: const ['少なめ', '標準', '多め'],
                      selected: nearestSpectrumPresetIndex(
                          prefs.spectrumDensity, kSpectrumDensityPresets),
                      cs: cs,
                      onSelect: (i) {
                        fireFocus();
                        store.setPref(
                            'spectrum_density', kSpectrumDensityPresets[i]);
                      },
                    ),
                    subHdr('バー同士の間隔'),
                    M3ConnectedGroup(
                      labels: const ['狭い', '標準', '広い'],
                      selected: nearestSpectrumPresetIndex(
                          prefs.spectrumGap, kSpectrumGapPresets),
                      cs: cs,
                      onSelect: (i) {
                        fireFocus();
                        store.setPref('spectrum_gap', kSpectrumGapPresets[i]);
                      },
                    ),
                    subHdr('バーの高さ'),
                    M3ConnectedGroup(
                      labels: const ['低め', '標準', '高め'],
                      selected: nearestSpectrumPresetIndex(
                          prefs.spectrumHeight, kSpectrumHeightPresets),
                      cs: cs,
                      onSelect: (i) {
                        fireFocus();
                        store.setPref(
                            'spectrum_height', kSpectrumHeightPresets[i]);
                      },
                    ),
                    subHdr('バーの透明度'),
                    M3ConnectedGroup(
                      labels: const ['うすめ', '標準', '濃いめ'],
                      selected: nearestSpectrumPresetIndex(
                          prefs.spectrumOpacity, kSpectrumOpacityPresets),
                      cs: cs,
                      onSelect: (i) {
                        fireFocus();
                        store.setPref(
                            'spectrum_opacity', kSpectrumOpacityPresets[i]);
                      },
                    ),
                    subHdr('動きのなめらかさ'),
                    M3ConnectedGroup(
                      labels: const ['キビキビ', '標準', 'なめらか'],
                      selected: nearestSpectrumPresetIndex(
                          prefs.spectrumSmoothPct, kSpectrumSmoothPresets),
                      cs: cs,
                      onSelect: (i) {
                        fireFocus();
                        store.setPref(
                            'spectrum_smooth_pct', kSpectrumSmoothPresets[i]);
                      },
                    ),
                  ],
                ),
              ),
              // 2) Precision slider mode (when "高度なカスタム" is ON)
              CollapsibleSection(
                key: const Key('spectrum_advanced_sliders'),
                expanded: prefs.spectrumAdvanced,
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    sliderRow(
                      title: 'バーの密度',
                      val: prefs.spectrumDensity,
                      minVal: 16,
                      maxVal: 96,
                      step: 2,
                      suffix: '本',
                      prefKey: 'spectrum_density',
                    ),
                    sliderRow(
                      title: 'バー同士の間隔',
                      val: prefs.spectrumGap,
                      minVal: 10,
                      maxVal: 85,
                      step: 5,
                      suffix: '%',
                      prefKey: 'spectrum_gap',
                    ),
                    sliderRow(
                      title: 'バーの高さ',
                      val: prefs.spectrumHeight,
                      minVal: 25,
                      maxVal: 100,
                      step: 5,
                      suffix: '%',
                      prefKey: 'spectrum_height',
                    ),
                    sliderRow(
                      title: 'バーの透明度',
                      val: prefs.spectrumOpacity,
                      minVal: 15,
                      maxVal: 100,
                      step: 5,
                      suffix: '%',
                      prefKey: 'spectrum_opacity',
                    ),
                    sliderRow(
                      title: '動きのなめらかさ',
                      val: prefs.spectrumSmoothPct,
                      minVal: 0,
                      maxVal: 100,
                      step: 5,
                      suffix: '%',
                      prefKey: 'spectrum_smooth_pct',
                    ),
                  ],
                ),
              ),
              const SizedBox(height: 12),
              SizedBox(
                width: double.infinity,
                child: M3PillButton(
                  label: '設定をリセット',
                  icon: Icons.refresh_rounded,
                  tonal: true,
                  cs: cs,
                  onTap: () {
                    fireFocus();
                    store.postAction(
                      {
                        'cmd': 'set_prefs',
                        'prefs': {
                          'spectrum_layout': 0,
                          'spectrum_motion_blur': false,
                          'spectrum_density': 48,
                          'spectrum_gap': 50,
                          'spectrum_height': 82,
                          'spectrum_opacity': 55,
                          'spectrum_smooth_pct': 20,
                        },
                      },
                      snackOk: 'オーディオスペクトラム設定をリセットしました',
                    );
                  },
                ),
              ),
            ],
          ),
        ),
      ),
    ],
  );
}

/// Shared, zero-token-paste interactive YouTube Music (Google OAuth Device Flow) +
/// SoundCloud (dedicated browser login window) account cards used in both Settings Hub & Setup Wizard.
class AccountLoginCards extends StatefulWidget {
  final SonivaStore store;
  final SonivaScheme cs;
  final bool compact;

  const AccountLoginCards({
    super.key,
    required this.store,
    required this.cs,
    this.compact = false,
  });

  @override
  State<AccountLoginCards> createState() => _AccountLoginCardsState();
}

class _AccountLoginCardsState extends State<AccountLoginCards> {
  bool _codeCopied = false;
  bool _savedExpanded = false;

  void _copyCode(String code) {
    Clipboard.setData(ClipboardData(text: code));
    widget.store.showSnack('認証コードをコピーしました');
    setState(() => _codeCopied = true);
    Future<void>.delayed(const Duration(seconds: 2), () {
      if (mounted) setState(() => _codeCopied = false);
    });
  }

  Widget _statusPill(String label, Color bg, Color fg) {
    return AnimatedContainer(
      duration: const Duration(milliseconds: 220),
      curve: Curves.easeOutCubic,
      padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 4),
      decoration: BoxDecoration(
        color: bg,
        borderRadius: BorderRadius.circular(99),
      ),
      child: Text(
        label,
        style: TextStyle(
          fontFamily: kFontSans,
          fontSize: 11,
          fontWeight: FontWeight.w600,
          color: fg,
        ),
      ),
    );
  }

  Widget _animatedBody(String stateKey, Widget child) {
    return AnimatedSize(
      duration: const Duration(milliseconds: 300),
      curve: const Cubic(0.20, 0.90, 0.25, 1.0),
      alignment: Alignment.topCenter,
      child: AnimatedSwitcher(
        duration: const Duration(milliseconds: 260),
        switchInCurve: Curves.easeOutCubic,
        switchOutCurve: Curves.easeInCubic,
        layoutBuilder: (cur, prev) => Stack(
          alignment: Alignment.topLeft,
          children: [
            ...prev,
            if (cur != null) cur,
          ],
        ),
        transitionBuilder: (w, anim) => FadeTransition(
          opacity: anim,
          child: ScaleTransition(
            scale: Tween<double>(begin: 0.97, end: 1.0).animate(anim),
            alignment: Alignment.topCenter,
            child: w,
          ),
        ),
        child: KeyedSubtree(key: ValueKey(stateKey), child: child),
      ),
    );
  }

  Widget _errorBanner(String err, SonivaScheme cs, {VoidCallback? onDismiss}) {
    return CollapsibleSection(
      expanded: err.isNotEmpty,
      child: Padding(
        padding: const EdgeInsets.only(top: 10),
        child: Container(
          width: double.infinity,
          padding: const EdgeInsets.fromLTRB(12, 8, 6, 8),
          decoration: BoxDecoration(
            color: cs.error.withValues(alpha: 0.12),
            borderRadius: BorderRadius.circular(12),
          ),
          child: Row(
            crossAxisAlignment: CrossAxisAlignment.center,
            children: [
              Icon(Icons.error_outline_rounded, size: 16, color: cs.error),
              const SizedBox(width: 8),
              Expanded(
                child: Text(
                  err,
                  style: TextStyle(
                    fontFamily: kFontSans,
                    fontSize: 12,
                    height: 1.35,
                    color: cs.error,
                  ),
                ),
              ),
              if (onDismiss != null)
                M3IconBtn(
                  key: const Key('auth_error_dismiss_btn'),
                  icon: Icons.close_rounded,
                  size: 26,
                  iconSize: 15,
                  fg: cs.error,
                  tooltip: '閉じる',
                  onTap: onDismiss,
                ),
            ],
          ),
        ),
      ),
    );
  }

  Widget _avatarCircle(
      SonivaStore store, String rawUrl, IconData fallback, Color bg, Color fg) {
    if (rawUrl.isNotEmpty) {
      final url = store.artUrl(rawUrl, size: 120);
      if (url.isNotEmpty) {
        return ClipOval(
          child: SonivaArt(
            url: url,
            headers: store.authHeaders,
            size: 38,
            radius: 19,
            cs: widget.cs,
            animateLoad: false,
            fixedCachePx: 120,
          ),
        );
      }
    }
    return Container(
      width: 38,
      height: 38,
      decoration: BoxDecoration(color: bg, shape: BoxShape.circle),
      child: Icon(fallback, size: 20, color: fg),
    );
  }

  Widget _buildYtmCard(SonivaStore store, SonivaScheme cs) {
    final auth = store.state.auth;
    final bool pendingCode = auth.ytmPendingCode.isNotEmpty;
    final bool starting = auth.ytmStarting && !pendingCode;

    final (pillText, pillBg, pillFg) = pendingCode || starting
        ? ('認証中', cs.secondaryContainer, cs.onSecondaryContainer)
        : auth.ytmLoggedIn
            ? ('接続済み', cs.primaryContainer, cs.onPrimaryContainer)
            : ('未接続', cs.surfaceContainer, cs.onSurfaceVariant);

    final String phaseKey = pendingCode
        ? 'ytm_code_${auth.ytmPendingCode}'
        : starting
            ? 'ytm_starting'
            : auth.ytmLoggedIn
                ? 'ytm_in_${auth.ytmName}_${auth.ytmAccounts.length}'
                : 'ytm_out';

    Widget phaseBody;
    if (starting) {
      phaseBody = Container(
        width: double.infinity,
        padding: const EdgeInsets.symmetric(horizontal: 14, vertical: 18),
        decoration: BoxDecoration(
          color: cs.surfaceContainer,
          borderRadius: BorderRadius.circular(16),
        ),
        child: Column(
          children: [
            M3LoadingIndicator(cs: cs, size: 30),
            const SizedBox(height: 10),
            Text(
              'Google 認証コードを準備しています…',
              style: TextStyle(
                fontFamily: kFontSans,
                fontSize: 13,
                color: cs.onSurfaceVariant,
              ),
            ),
            const SizedBox(height: 12),
            M3PillButton(
              label: 'キャンセル',
              cs: cs,
              padding: const EdgeInsets.symmetric(horizontal: 14, vertical: 8),
              onTap: () => store.postAction({'cmd': 'auth_ytm_cancel'}),
            ),
          ],
        ),
      );
    } else if (pendingCode) {
      phaseBody = Container(
        key: const Key('ytm_device_code_card'),
        width: double.infinity,
        padding: const EdgeInsets.all(14),
        decoration: BoxDecoration(
          color: cs.surfaceContainer,
          borderRadius: BorderRadius.circular(16),
        ),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.stretch,
          children: [
            Text(
              'ブラウザで開いた Google 認証画面に下のコードを入力し、アクセスを許可してください。',
              style: TextStyle(
                fontFamily: kFontSans,
                fontSize: 12.5,
                height: 1.4,
                color: cs.onSurfaceVariant,
              ),
            ),
            const SizedBox(height: 10),
            Container(
              padding: const EdgeInsets.symmetric(horizontal: 14, vertical: 12),
              decoration: BoxDecoration(
                color: cs.surfaceHigh,
                borderRadius: BorderRadius.circular(14),
              ),
              child: Row(
                children: [
                  Expanded(
                    child: SelectableText(
                      auth.ytmPendingCode,
                      style: TextStyle(
                        fontFamily: kFontMono,
                        fontSize: 22,
                        letterSpacing: 1.8,
                        fontWeight: FontWeight.w700,
                        color: cs.primary,
                      ),
                    ),
                  ),
                  M3IconBtn(
                    key: const Key('ytm_copy_code_btn'),
                    icon: _codeCopied
                        ? Icons.check_rounded
                        : Icons.copy_rounded,
                    size: 36,
                    iconSize: 18,
                    bg: _codeCopied
                        ? cs.primaryContainer
                        : cs.surfaceContainer,
                    fg: _codeCopied ? cs.onPrimaryContainer : cs.onSurface,
                    tooltip: 'コードをコピー',
                    onTap: () => _copyCode(auth.ytmPendingCode),
                  ),
                ],
              ),
            ),
            const SizedBox(height: 10),
            Row(
              children: [
                M3LoadingIndicator(cs: cs, size: 18),
                const SizedBox(width: 8),
                Expanded(
                  child: Text(
                    'ブラウザでの認証完了を待機中…',
                    style: TextStyle(
                      fontFamily: kFontSans,
                      fontSize: 12,
                      color: cs.onSurfaceVariant,
                    ),
                  ),
                ),
              ],
            ),
            const SizedBox(height: 12),
            Wrap(
              spacing: 8,
              runSpacing: 8,
              children: [
                M3PillButton(
                  label: '認証ページを開く',
                  icon: Icons.open_in_new_rounded,
                  primary: true,
                  cs: cs,
                  padding:
                      const EdgeInsets.symmetric(horizontal: 14, vertical: 9),
                  onTap: () => store.postAction({
                    'cmd': 'open_url',
                    'url': auth.ytmPendingUrl,
                  }),
                ),
                M3PillButton(
                  label: 'キャンセル',
                  cs: cs,
                  padding:
                      const EdgeInsets.symmetric(horizontal: 14, vertical: 9),
                  onTap: () => store.postAction({'cmd': 'auth_ytm_cancel'}),
                ),
              ],
            ),
          ],
        ),
      );
    } else if (auth.ytmLoggedIn) {
      phaseBody = Column(
        crossAxisAlignment: CrossAxisAlignment.stretch,
        children: [
          Container(
            padding: const EdgeInsets.all(12),
            decoration: BoxDecoration(
              color: cs.surfaceContainer,
              borderRadius: BorderRadius.circular(15),
            ),
            child: Row(
              children: [
                _avatarCircle(
                  store,
                  auth.ytmPhoto,
                  Icons.person_rounded,
                  cs.primaryContainer,
                  cs.onPrimaryContainer,
                ),
                const SizedBox(width: 11),
                Expanded(
                  child: Column(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      Text(
                        auth.ytmName.isNotEmpty
                            ? auth.ytmName
                            : 'YouTube Music',
                        maxLines: 1,
                        overflow: TextOverflow.ellipsis,
                        style: TextStyle(
                          fontFamily: kFontSans,
                          fontSize: 14,
                          fontWeight: FontWeight.w600,
                          color: cs.onSurface,
                        ),
                      ),
                      if (auth.ytmHandle.isNotEmpty)
                        Text(
                          auth.ytmHandle,
                          maxLines: 1,
                          overflow: TextOverflow.ellipsis,
                          style: TextStyle(
                            fontFamily: kFontSans,
                            fontSize: 12,
                            color: cs.onSurfaceVariant,
                          ),
                        ),
                    ],
                  ),
                ),
              ],
            ),
          ),
          const SizedBox(height: 10),
          Wrap(
            spacing: 8,
            runSpacing: 8,
            children: [
              M3PillButton(
                label: 'アカウントを追加',
                icon: Icons.person_add_alt_1_rounded,
                tonal: true,
                cs: cs,
                padding:
                    const EdgeInsets.symmetric(horizontal: 13, vertical: 8),
                onTap: () => store.postAction({'cmd': 'auth_ytm_start'}),
              ),
              M3PillButton(
                label: 'サインアウト',
                icon: Icons.logout_rounded,
                cs: cs,
                padding:
                    const EdgeInsets.symmetric(horizontal: 13, vertical: 8),
                onTap: () => store.postAction(
                  {'cmd': 'auth_ytm_logout'},
                  snackOk: 'サインアウトしました',
                ),
              ),
            ],
          ),
          if (auth.ytmAccounts.length > 1) ...[
            const SizedBox(height: 10),
            SpringPress(
              scaleTo: 0.99,
              onTap: () => setState(() => _savedExpanded = !_savedExpanded),
              child: Container(
                padding:
                    const EdgeInsets.symmetric(horizontal: 12, vertical: 9),
                decoration: BoxDecoration(
                  color: cs.surfaceContainer,
                  borderRadius: BorderRadius.circular(13),
                ),
                child: Row(
                  children: [
                    Text(
                      '保存済みアカウント (${auth.ytmAccounts.length})',
                      style: TextStyle(
                        fontFamily: kFontSans,
                        fontSize: 12.5,
                        fontWeight: FontWeight.w600,
                        color: cs.onSurfaceVariant,
                      ),
                    ),
                    const Spacer(),
                    CollapsibleChevron(
                      expanded: _savedExpanded,
                      icon: Icons.expand_more_rounded,
                      size: 18,
                      color: cs.onSurfaceVariant,
                      expandedTurns: 0.5,
                    ),
                  ],
                ),
              ),
            ),
            CollapsibleSection(
              expanded: _savedExpanded,
              child: Padding(
                padding: const EdgeInsets.only(top: 8),
                child: Column(
                  children: [
                    for (final acc in auth.ytmAccounts)
                      Container(
                        margin: const EdgeInsets.only(bottom: 6),
                        padding: const EdgeInsets.symmetric(
                            horizontal: 11, vertical: 9),
                        decoration: BoxDecoration(
                          color: cs.surfaceContainer,
                          borderRadius: BorderRadius.circular(13),
                        ),
                        child: Row(
                          children: [
                            Expanded(
                              child: Column(
                                crossAxisAlignment: CrossAxisAlignment.start,
                                children: [
                                  Text(
                                    acc.name,
                                    maxLines: 1,
                                    overflow: TextOverflow.ellipsis,
                                    style: TextStyle(
                                      fontFamily: kFontSans,
                                      fontSize: 13,
                                      fontWeight: FontWeight.w600,
                                      color: cs.onSurface,
                                    ),
                                  ),
                                  if (acc.handle.isNotEmpty)
                                    Text(
                                      acc.handle,
                                      maxLines: 1,
                                      overflow: TextOverflow.ellipsis,
                                      style: TextStyle(
                                        fontFamily: kFontSans,
                                        fontSize: 11.5,
                                        color: cs.onSurfaceVariant,
                                      ),
                                    ),
                                ],
                              ),
                            ),
                            M3PillButton(
                              label: '切替',
                              tonal: true,
                              cs: cs,
                              padding: const EdgeInsets.symmetric(
                                  horizontal: 11, vertical: 6),
                              onTap: () => store.postAction(
                                {'cmd': 'auth_ytm_switch', 'id': acc.id},
                                snackOk: 'アカウントを切り替えました',
                              ),
                            ),
                            const SizedBox(width: 4),
                            M3IconBtn(
                              icon: Icons.delete_outline_rounded,
                              size: 30,
                              iconSize: 17,
                              fg: cs.error,
                              onTap: () => store.postAction(
                                {'cmd': 'auth_ytm_remove', 'id': acc.id},
                                snackOk: 'アカウントを削除しました',
                              ),
                            ),
                          ],
                        ),
                      ),
                  ],
                ),
              ),
            ),
          ],
        ],
      );
    } else {
      phaseBody = Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Text(
            'ブラウザで Google アカウントにサインインすると、高音質ストリーム・プレイリスト・高評価を同期できます。',
            style: TextStyle(
              fontFamily: kFontSans,
              fontSize: 12.5,
              height: 1.45,
              color: cs.onSurfaceVariant,
            ),
          ),
          const SizedBox(height: 14),
          M3PillButton(
            key: const Key('ytm_google_login_btn'),
            label: 'Google ログインを開始',
            icon: Icons.login_rounded,
            primary: true,
            cs: cs,
            padding: const EdgeInsets.symmetric(horizontal: 16, vertical: 10),
            onTap: () => store.postAction({'cmd': 'auth_ytm_start'}),
          ),
        ],
      );
    }

    return Container(
      padding: const EdgeInsets.all(16),
      decoration: BoxDecoration(
        color: cs.surfaceHigh,
        borderRadius: BorderRadius.circular(20),
      ),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Row(
            children: [
              Container(
                width: 36,
                height: 36,
                decoration: BoxDecoration(
                  color: cs.primaryContainer,
                  borderRadius: BorderRadius.circular(12),
                ),
                child: Icon(Icons.play_arrow_rounded,
                    size: 22, color: cs.onPrimaryContainer),
              ),
              const SizedBox(width: 10),
              Expanded(
                child: Text(
                  'YouTube Music',
                  style: TextStyle(
                    fontFamily: kFontSans,
                    fontSize: 15.5,
                    fontWeight: FontWeight.w600,
                    color: cs.onSurface,
                  ),
                ),
              ),
              _statusPill(pillText, pillBg, pillFg),
            ],
          ),
          const SizedBox(height: 12),
          _animatedBody(phaseKey, phaseBody),
          _errorBanner(
            auth.ytmError,
            cs,
            onDismiss: () => store.postAction(
              {'cmd': 'auth_clear_error', 'service': 'ytm'},
            ),
          ),
        ],
      ),
    );
  }

  Widget _buildScCard(SonivaStore store, SonivaScheme cs) {
    final auth = store.state.auth;
    final (pillText, pillBg, pillFg) = auth.scPending
        ? ('ログイン中', cs.secondaryContainer, cs.onSecondaryContainer)
        : auth.scLoggedIn
            ? ('接続済み', cs.tertiaryContainer, cs.onTertiaryContainer)
            : ('未接続', cs.surfaceContainer, cs.onSurfaceVariant);

    final String phaseKey = auth.scPending
        ? 'sc_pending'
        : auth.scLoggedIn
            ? 'sc_in_${auth.scName}'
            : 'sc_out';

    Widget phaseBody;
    if (auth.scPending) {
      phaseBody = Container(
        key: const Key('sc_login_waiting_card'),
        width: double.infinity,
        padding: const EdgeInsets.symmetric(horizontal: 14, vertical: 16),
        decoration: BoxDecoration(
          color: cs.surfaceContainer,
          borderRadius: BorderRadius.circular(16),
        ),
        child: Column(
          children: [
            M3LoadingIndicator(cs: cs, size: 30),
            const SizedBox(height: 10),
            Text(
              auth.scStatus.isNotEmpty
                  ? auth.scStatus
                  : '開いたログインウィンドウで SoundCloud にサインインしてください…',
              textAlign: TextAlign.center,
              style: TextStyle(
                fontFamily: kFontSans,
                fontSize: 12.5,
                height: 1.4,
                color: cs.onSurfaceVariant,
              ),
            ),
            const SizedBox(height: 12),
            M3PillButton(
              label: 'キャンセル',
              cs: cs,
              padding: const EdgeInsets.symmetric(horizontal: 14, vertical: 8),
              onTap: () => store.postAction({'cmd': 'auth_sc_cancel'}),
            ),
          ],
        ),
      );
    } else if (auth.scLoggedIn) {
      phaseBody = Column(
        crossAxisAlignment: CrossAxisAlignment.stretch,
        children: [
          Container(
            padding: const EdgeInsets.all(12),
            decoration: BoxDecoration(
              color: cs.surfaceContainer,
              borderRadius: BorderRadius.circular(15),
            ),
            child: Row(
              children: [
                _avatarCircle(
                  store,
                  auth.scAvatar,
                  Icons.cloud_done_rounded,
                  cs.tertiaryContainer,
                  cs.onTertiaryContainer,
                ),
                const SizedBox(width: 11),
                Expanded(
                  child: Column(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      Text(
                        auth.scName.isNotEmpty ? auth.scName : 'SoundCloud',
                        maxLines: 1,
                        overflow: TextOverflow.ellipsis,
                        style: TextStyle(
                          fontFamily: kFontSans,
                          fontSize: 14,
                          fontWeight: FontWeight.w600,
                          color: cs.onSurface,
                        ),
                      ),
                      Text(
                        'いいね・ライブラリを同期中',
                        style: TextStyle(
                          fontFamily: kFontSans,
                          fontSize: 12,
                          color: cs.onSurfaceVariant,
                        ),
                      ),
                    ],
                  ),
                ),
              ],
            ),
          ),
          const SizedBox(height: 10),
          Wrap(
            spacing: 8,
            runSpacing: 8,
            children: [
              M3PillButton(
                label: 'アカウントを切替',
                icon: Icons.switch_account_rounded,
                tonal: true,
                cs: cs,
                padding:
                    const EdgeInsets.symmetric(horizontal: 13, vertical: 8),
                onTap: () => store.postAction({'cmd': 'auth_sc_start'}),
              ),
              M3PillButton(
                label: '連携解除',
                icon: Icons.logout_rounded,
                cs: cs,
                padding:
                    const EdgeInsets.symmetric(horizontal: 13, vertical: 8),
                onTap: () => store.postAction(
                  {'cmd': 'auth_sc_logout'},
                  snackOk: 'SoundCloud 連携を解除しました',
                ),
              ),
            ],
          ),
        ],
      );
    } else {
      phaseBody = Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Text(
            '専用のログインウィンドウから SoundCloud にサインインすると、トークン入力なしでいいね・ライブラリを同期できます。',
            style: TextStyle(
              fontFamily: kFontSans,
              fontSize: 12.5,
              height: 1.45,
              color: cs.onSurfaceVariant,
            ),
          ),
          const SizedBox(height: 14),
          M3PillButton(
            key: const Key('sc_browser_login_btn'),
            label: 'SoundCloud でログイン',
            icon: Icons.login_rounded,
            primary: true,
            cs: cs,
            padding: const EdgeInsets.symmetric(horizontal: 16, vertical: 10),
            onTap: () => store.postAction({'cmd': 'auth_sc_start'}),
          ),
        ],
      );
    }

    return Container(
      padding: const EdgeInsets.all(16),
      decoration: BoxDecoration(
        color: cs.surfaceHigh,
        borderRadius: BorderRadius.circular(20),
      ),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Row(
            children: [
              Container(
                width: 36,
                height: 36,
                decoration: BoxDecoration(
                  color: cs.tertiaryContainer,
                  borderRadius: BorderRadius.circular(12),
                ),
                child: Icon(Icons.cloud_rounded,
                    size: 20, color: cs.onTertiaryContainer),
              ),
              const SizedBox(width: 10),
              Expanded(
                child: Text(
                  'SoundCloud',
                  style: TextStyle(
                    fontFamily: kFontSans,
                    fontSize: 15.5,
                    fontWeight: FontWeight.w600,
                    color: cs.onSurface,
                  ),
                ),
              ),
              _statusPill(pillText, pillBg, pillFg),
            ],
          ),
          const SizedBox(height: 12),
          _animatedBody(phaseKey, phaseBody),
          _errorBanner(
            auth.scError,
            cs,
            onDismiss: () => store.postAction(
              {'cmd': 'auth_clear_error', 'service': 'sc'},
            ),
          ),
        ],
      ),
    );
  }

  @override
  Widget build(BuildContext context) {
    final store = widget.store;
    final cs = widget.cs;
    if (widget.compact) {
      return Column(
        crossAxisAlignment: CrossAxisAlignment.stretch,
        children: [
          _buildYtmCard(store, cs),
          const SizedBox(height: 12),
          _buildScCard(store, cs),
        ],
      );
    }
    return LayoutBuilder(
      builder: (_, box) {
        if (box.maxWidth >= 620) {
          return Row(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              Expanded(child: _buildYtmCard(store, cs)),
              const SizedBox(width: 12),
              Expanded(child: _buildScCard(store, cs)),
            ],
          );
        }
        return Column(
          crossAxisAlignment: CrossAxisAlignment.stretch,
          children: [
            _buildYtmCard(store, cs),
            const SizedBox(height: 12),
            _buildScCard(store, cs),
          ],
        );
      },
    );
  }
}
