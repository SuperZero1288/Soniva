import 'dart:math' as math;

import 'package:flutter/material.dart';
import 'package:flutter/physics.dart';

import 'engine.dart';
import 'models.dart';
import 'motion_kit.dart';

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

/// Mobile-replicated Settings Hub (zero sidebar) pushing cleanly into Material 3 Expressive sub-pages!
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

class _SettingsScreenState extends State<SettingsScreen>
    with SingleTickerProviderStateMixin {
  bool _previewLandscape = true;
  late final AnimationController _landCtrl = AnimationController.unbounded(
    vsync: this,
    value: 1.0,
  );

  // Accounts inline accordions
  bool _savedOpen = true;
  bool _googleOpen = true;
  bool _cookieOpen = false;
  bool _scOpen = false;
  final _cookieCtrl = TextEditingController();
  final _scTokCtrl = TextEditingController();
  final _eqNameCtrl = TextEditingController();
  late final _dcNameCtrl =
      TextEditingController(text: widget.store.state.prefs.dcActName);

  final GlobalKey _aboutLogoKey = GlobalKey();

  void _togglePreview() {
    setState(() => _previewLandscape = !_previewLandscape);
    _landCtrl.animateWith(SpringSimulation(
      SonivaMotion.liquid,
      _landCtrl.value,
      _previewLandscape ? 1.0 : 0.0,
      _landCtrl.velocity,
    ));
  }

  @override
  void dispose() {
    _landCtrl.dispose();
    _cookieCtrl.dispose();
    _scTokCtrl.dispose();
    _eqNameCtrl.dispose();
    _dcNameCtrl.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final store = widget.store;
    final cs = widget.cs;
    final page = store.settingsPage;

    return SmoothDesktopScroll(
      fadeSurface: cs.surface,
      fadeStart: 22,
      fadeEnd: 60,
      padding: const EdgeInsets.fromLTRB(28, 10, 28, 108),
      child: AnimatedSwitcher(
        duration: const Duration(milliseconds: 280),
        switchInCurve: Curves.easeOutCubic,
        switchOutCurve: Curves.easeInCubic,
        transitionBuilder: (child, anim) => FadeTransition(
          opacity: anim,
          child: SlideTransition(
            position: Tween<Offset>(
              begin: Offset(0.08 * store.settingsDirection, 0),
              end: Offset.zero,
            ).animate(anim),
            child: child,
          ),
        ),
        child: KeyedSubtree(
          key: ValueKey(page),
          child: page == null
              ? _buildHub(store, cs)
              : _buildSubpage(page, store, cs),
        ),
      ),
    );
  }

  // ==========================================================================
  // Hub (Unified Account Hero + 2x2 Category Tiles + Soniva について)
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
        constraints: const BoxConstraints(maxWidth: 820),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Text(
              '設定',
              style: TextStyle(
                fontFamily: kFontSans,
                fontSize: 28,
                fontWeight: FontWeight.w600,
                color: cs.onSurface,
              ),
            ),
            const SizedBox(height: 16),

            // Account Hero Card
            SpringPress(
              scaleTo: 0.98,
              onTap: () => store.openSettingsPage(SettingsPage.accounts),
              child: Container(
                padding: const EdgeInsets.all(20),
                decoration: BoxDecoration(
                  color: cs.surfaceContainer,
                  borderRadius: BorderRadius.circular(28),
                ),
                child: Row(
                  children: [
                    Container(
                      width: 56,
                      height: 56,
                      decoration: BoxDecoration(
                        color: cs.primaryContainer,
                        shape: BoxShape.circle,
                      ),
                      child: Icon(Icons.account_circle_rounded,
                          size: 30, color: cs.onPrimaryContainer),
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
                              fontSize: 18,
                              fontWeight: FontWeight.w600,
                              color: cs.onSurface,
                            ),
                          ),
                          const SizedBox(height: 3),
                          Text(
                            accSub,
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
                        size: 24, color: cs.onSurfaceVariant),
                  ],
                ),
              ),
            ),
            const SizedBox(height: 14),

            // 2x2 Category Tiles
            Row(
              children: [
                Expanded(
                  child: _hubTile(
                    '外観とテーマ',
                    'Material 3 Expressive • $modeLbl',
                    Icons.palette_rounded,
                    cs.primaryContainer,
                    cs.onPrimaryContainer,
                    cs,
                    () => store.openSettingsPage(SettingsPage.appearance),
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
              scaleTo: 0.98,
              onTap: () => store.openSettingsPage(SettingsPage.about),
              child: Container(
                padding: const EdgeInsets.all(18),
                decoration: BoxDecoration(
                  color: cs.surfaceContainer,
                  borderRadius: BorderRadius.circular(26),
                ),
                child: Row(
                  children: [
                    Container(
                      width: 46,
                      height: 46,
                      decoration: BoxDecoration(
                        color: cs.secondaryContainer,
                        borderRadius: BorderRadius.circular(16),
                      ),
                      child: Icon(Icons.info_outline_rounded,
                          size: 24, color: cs.onSecondaryContainer),
                    ),
                    const SizedBox(width: 14),
                    Expanded(
                      child: Column(
                        crossAxisAlignment: CrossAxisAlignment.start,
                        children: [
                          Text(
                            'Soniva について',
                            style: TextStyle(
                              fontFamily: kFontSans,
                              fontSize: 16,
                              fontWeight: FontWeight.w600,
                              color: cs.onSurface,
                            ),
                          ),
                          Text(
                            'FORM ${store.state.version} • 更新確認・リンク・初期設定',
                            style: TextStyle(
                              fontFamily: kFontSans,
                              fontSize: 12.5,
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
                            fontSize: 11,
                            fontWeight: FontWeight.w600,
                            color: cs.onPrimary,
                          ),
                        ),
                      ),
                    Icon(Icons.chevron_right_rounded,
                        size: 22, color: cs.onSurfaceVariant),
                  ],
                ),
              ),
            ),
          ],
        ),
      ),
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
          borderRadius: BorderRadius.circular(26),
        ),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Container(
              width: 46,
              height: 46,
              decoration: BoxDecoration(
                color: badgeBg,
                borderRadius: BorderRadius.circular(16),
              ),
              child: Icon(ic, size: 23, color: badgeFg),
            ),
            const SizedBox(height: 14),
            Text(
              title,
              style: TextStyle(
                fontFamily: kFontSans,
                fontSize: 16.5,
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
                fontSize: 12.5,
                color: cs.onSurfaceVariant,
              ),
            ),
          ],
        ),
      ),
    );
  }

  // ==========================================================================
  // Sub-page Wrapper
  // ==========================================================================

  Widget _buildSubpage(SettingsPage page, SonivaStore store, SonivaScheme cs) {
    final title = switch (page) {
      SettingsPage.appearance => '外観とテーマ',
      SettingsPage.accounts => 'アカウント連携',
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
              bg: cs.surfaceHigh,
              fg: cs.onSurface,
              onTap: () => store.openSettingsPage(null),
            ),
            const SizedBox(width: 12),
            Text(
              title,
              style: TextStyle(
                fontFamily: kFontSans,
                fontSize: 24,
                fontWeight: FontWeight.w600,
                color: cs.onSurface,
              ),
            ),
          ],
        ),
        const SizedBox(height: 18),
        switch (page) {
          SettingsPage.appearance => _buildAppearance(store, cs),
          SettingsPage.accounts => _buildAccounts(store, cs),
          SettingsPage.playback => _buildPlayback(store, cs),
          SettingsPage.equalizer => _buildEqualizer(store, cs),
          SettingsPage.discord => _buildDiscord(store, cs),
          SettingsPage.about => _buildAbout(store, cs),
        },
      ],
    );
  }

  // ==========================================================================
  // 1) Appearance (Live Dual Preview + Material 3 Expressive Controls)
  // ==========================================================================

  Widget _buildAppearance(SonivaStore store, SonivaScheme cs) {
    final prefs = store.state.prefs;
    final previewCard = _sectionCard(
      cs,
      Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Row(
            children: [
              Text(
                'ライブプレビュー',
                style: TextStyle(
                  fontFamily: kFontSans,
                  fontSize: 15,
                  fontWeight: FontWeight.w600,
                  color: cs.onSurface,
                ),
              ),
              const Spacer(),
              M3PillButton(
                label: _previewLandscape ? '横表示' : '縦表示',
                icon: Icons.screen_rotation_rounded,
                tonal: true,
                cs: cs,
                padding:
                    const EdgeInsets.symmetric(horizontal: 12, vertical: 7),
                onTap: _togglePreview,
              ),
            ],
          ),
          const SizedBox(height: 14),
          SizedBox(
            height: 360,
            width: double.infinity,
            child: AnimatedBuilder(
              animation: Listenable.merge([_landCtrl, store.tickNotifier]),
              builder: (_, _) => CustomPaint(
                painter: _DualPreviewPainter(
                  cs: cs,
                  ps: widget.ps,
                  prefs: prefs,
                  title: store.state.current?.t ?? '新宝島',
                  artist: store.state.current?.displayArtist ?? 'サカナクション',
                  landP: _landCtrl.value.clamp(0.0, 1.0),
                  spec: store.tickNotifier.value.spec,
                ),
              ),
            ),
          ),
        ],
      ),
    );

    final controls = Column(
      children: [
        _sectionCard(
          cs,
          Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              _sectionTitle('カラー＆ライト・ダーク', cs),
              const SizedBox(height: 10),
              M3ConnectedGroup(
                labels: const ['ライト', 'ダーク', '自動'],
                selected: switch (prefs.themeMode) { 1 => 0, 2 => 1, _ => 2 },
                cs: cs,
                onSelect: (i) =>
                    store.setPref('theme_mode', switch (i) { 0 => 1, 1 => 2, _ => 0 }),
              ),
              const SizedBox(height: 12),
              _switchRow(
                'ジャケットの色で自動配色',
                '再生中のアートワークから Material パレットを動的生成',
                prefs.dynPlayer,
                cs,
                (v) => store.setPref('dyn_player', v),
              ),
              const SizedBox(height: 10),
              Text(
                'アクセントシード',
                style: TextStyle(
                  fontFamily: kFontSans,
                  fontSize: 13,
                  fontWeight: FontWeight.w600,
                  color: cs.onSurfaceVariant,
                ),
              ),
              const SizedBox(height: 8),
              Wrap(
                spacing: 8,
                runSpacing: 8,
                children: [
                  for (final (_, argb) in kSeedPalette)
                    SpringPress(
                      scaleTo: 0.88,
                      onTap: () => store.setPref('seed', argb),
                      child: AnimatedContainer(
                        duration: const Duration(milliseconds: 200),
                        width: 34,
                        height: 34,
                        decoration: BoxDecoration(
                          color: Color(argb),
                          shape: BoxShape.circle,
                          border: prefs.seed == argb
                              ? Border.all(color: cs.onSurface, width: 2.5)
                              : null,
                        ),
                        child: prefs.seed == argb
                            ? const Icon(Icons.check_rounded,
                                size: 17, color: Colors.white)
                            : null,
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
              _sectionTitle('デスクトップ表示・ウィンドウ', cs),
              const SizedBox(height: 10),
              M3ConnectedGroup(
                labels: const ['100%', '112%', '124%'],
                selected: prefs.desktopUiScaleIdx.clamp(0, 2),
                cs: cs,
                onSelect: (i) => store.setPref('desktop_ui_scale_idx', i),
              ),
              const SizedBox(height: 10),
              _switchRow(
                'タブのテキストを表示',
                'オフにすると下部タブバーをアイコンのみのコンパクト表示にします',
                prefs.desktopShowTabLabels,
                cs,
                (v) => store.setPref('desktop_show_tab_labels', v),
              ),
              _switchRow(
                'ウィンドウマネージャーの影響を受ける',
                'オフ（推奨）時は Windows タイリング WM の強制フルサイズ化を防ぎます',
                prefs.desktopWmManaged,
                cs,
                (v) => store.setPref('desktop_wm_managed', v),
              ),
              _switchRow(
                'マテリアルブラー',
                'タブバーやチップに本物の GPU すりガラス透過ブラーを適用',
                prefs.blur,
                cs,
                (v) => store.setPref('blur', v),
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
              _sectionTitle('再生画面・ホーム', cs),
              const SizedBox(height: 8),
              _switchRow(
                'シークバーに音量波形を表示',
                '曲の音量変化に合わせた分離型波形シークバーを表示',
                prefs.seekWaveform,
                cs,
                (v) => store.setPref('seek_waveform', v),
              ),
              CollapsibleSection(
                expanded: prefs.seekWaveform,
                child: Padding(
                  padding: const EdgeInsets.only(top: 6, bottom: 8),
                  child: M3ConnectedGroup(
                    labels: const ['中央', '下寄せ', '上寄せ'],
                    selected: prefs.seekWaveformPos.clamp(0, 2),
                    cs: cs,
                    onSelect: (i) => store.setPref('seek_waveform_pos', i),
                  ),
                ),
              ),
              _switchRow(
                'オーディオスペクトラム',
                '再生画面の背景に 144Hz リアルタイム周波数バーを表示',
                prefs.spectrumEnabled,
                cs,
                (v) => store.setPref('spectrum_enabled', v),
              ),
              const SizedBox(height: 10),
              Text(
                'スピードダイヤル縦の列数',
                style: TextStyle(
                  fontFamily: kFontSans,
                  fontSize: 13,
                  fontWeight: FontWeight.w600,
                  color: cs.onSurfaceVariant,
                ),
              ),
              const SizedBox(height: 6),
              M3ConnectedGroup(
                labels: const ['1列', '2列', '3列', '4列'],
                selected: (prefs.speedDialRows.clamp(1, 4) - 1),
                cs: cs,
                onSelect: (i) => store.setPref('speed_dial_rows', i + 1),
              ),
              const SizedBox(height: 12),
              Text(
                'ホームカテゴリの背景',
                style: TextStyle(
                  fontFamily: kFontSans,
                  fontSize: 13,
                  fontWeight: FontWeight.w600,
                  color: cs.onSurfaceVariant,
                ),
              ),
              const SizedBox(height: 6),
              M3ConnectedGroup(
                labels: const ['なし', 'アクセント', 'グレー'],
                selected: prefs.homeCategoryBg.clamp(0, 2),
                cs: cs,
                onSelect: (i) => store.setPref('home_category_bg', i),
              ),
            ],
          ),
        ),
      ],
    );

    return LayoutBuilder(builder: (_, box) {
      if (box.maxWidth >= 900) {
        return Row(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Expanded(flex: 44, child: previewCard),
            const SizedBox(width: 18),
            Expanded(flex: 56, child: controls),
          ],
        );
      }
      return Column(children: [previewCard, const SizedBox(height: 14), controls]);
    });
  }

  // ==========================================================================
  // 2) Accounts (100% Inline Collapsible Accordions)
  // ==========================================================================

  Widget _buildAccounts(SonivaStore store, SonivaScheme cs) {
    final auth = store.state.auth;
    return Center(
      child: ConstrainedBox(
        constraints: const BoxConstraints(maxWidth: 820),
        child: Column(
          children: [
            _sectionCard(
              cs,
              Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  Row(
                    children: [
                      _sectionTitle('YouTube Music', cs),
                      const Spacer(),
                      if (auth.ytmLoggedIn)
                        M3PillButton(
                          label: 'サインアウト',
                          cs: cs,
                          onTap: () => store.postAction(
                              {'cmd': 'auth_ytm_logout'},
                              snackOk: 'サインアウトしました'),
                        ),
                    ],
                  ),
                  const SizedBox(height: 6),
                  Text(
                    auth.ytmLoggedIn
                        ? 'ログイン中: ${auth.ytmName} ${auth.ytmHandle}'
                        : '未ログイン（ログインすると高音質ストリームとライブラリ同期が使えます）',
                    style: TextStyle(
                      fontFamily: kFontSans,
                      fontSize: 13,
                      color: cs.onSurfaceVariant,
                    ),
                  ),
                  const SizedBox(height: 12),
                  if (auth.ytmAccounts.isNotEmpty) ...[
                    _accordionBtn(
                      '保存済みアカウント (${auth.ytmAccounts.length})',
                      _savedOpen,
                      cs,
                      () => setState(() => _savedOpen = !_savedOpen),
                    ),
                    CollapsibleSection(
                      expanded: _savedOpen,
                      child: Padding(
                        padding: const EdgeInsets.only(top: 8, bottom: 8),
                        child: Column(
                          children: [
                            for (final acc in auth.ytmAccounts)
                              Container(
                                margin: const EdgeInsets.only(bottom: 6),
                                padding: const EdgeInsets.all(12),
                                decoration: BoxDecoration(
                                  color: cs.surfaceHigh,
                                  borderRadius: BorderRadius.circular(16),
                                ),
                                child: Row(
                                  children: [
                                    Expanded(
                                      child: Column(
                                        crossAxisAlignment:
                                            CrossAxisAlignment.start,
                                        children: [
                                          Text(acc.name,
                                              style: TextStyle(
                                                  fontFamily: kFontSans,
                                                  fontSize: 14,
                                                  fontWeight: FontWeight.w600,
                                                  color: cs.onSurface)),
                                          Text(acc.handle,
                                              style: TextStyle(
                                                  fontFamily: kFontSans,
                                                  fontSize: 12,
                                                  color: cs.onSurfaceVariant)),
                                        ],
                                      ),
                                    ),
                                    M3PillButton(
                                      label: '切替',
                                      tonal: true,
                                      cs: cs,
                                      onTap: () => store.postAction(
                                          {'cmd': 'auth_ytm_switch', 'id': acc.id},
                                          snackOk: 'アカウントを切り替えました'),
                                    ),
                                    const SizedBox(width: 6),
                                    M3IconBtn(
                                      icon: Icons.delete_outline_rounded,
                                      size: 32,
                                      fg: cs.error,
                                      onTap: () => store.postAction(
                                          {'cmd': 'auth_ytm_remove', 'id': acc.id},
                                          snackOk: 'アカウントを削除しました'),
                                    ),
                                  ],
                                ),
                              ),
                          ],
                        ),
                      ),
                    ),
                  ],
                  _accordionBtn(
                    'ブラウザで Google ログイン',
                    _googleOpen,
                    cs,
                    () => setState(() => _googleOpen = !_googleOpen),
                  ),
                  CollapsibleSection(
                    expanded: _googleOpen,
                    child: Padding(
                      padding: const EdgeInsets.only(top: 10, bottom: 10),
                      child: Column(
                        crossAxisAlignment: CrossAxisAlignment.start,
                        children: [
                          if (auth.ytmPendingCode.isNotEmpty)
                            Container(
                              width: double.infinity,
                              padding: const EdgeInsets.all(14),
                              decoration: BoxDecoration(
                                color: cs.surfaceHigh,
                                borderRadius: BorderRadius.circular(18),
                              ),
                              child: Column(
                                crossAxisAlignment: CrossAxisAlignment.start,
                                children: [
                                  Text(
                                    'ブラウザに下のコードを入力して認証を完了してください:',
                                    style: TextStyle(
                                      fontFamily: kFontSans,
                                      fontSize: 13,
                                      color: cs.onSurfaceVariant,
                                    ),
                                  ),
                                  const SizedBox(height: 6),
                                  SelectableText(
                                    auth.ytmPendingCode,
                                    style: TextStyle(
                                      fontFamily: kFontMono,
                                      fontSize: 28,
                                      fontWeight: FontWeight.w600,
                                      color: cs.primary,
                                    ),
                                  ),
                                  const SizedBox(height: 10),
                                  Row(
                                    children: [
                                      M3PillButton(
                                        label: '認証ページを開く',
                                        icon: Icons.open_in_new_rounded,
                                        primary: true,
                                        cs: cs,
                                        onTap: () => store.postAction({
                                          'cmd': 'open_url',
                                          'url': auth.ytmPendingUrl,
                                        }),
                                      ),
                                      const SizedBox(width: 8),
                                      M3PillButton(
                                        label: 'キャンセル',
                                        cs: cs,
                                        onTap: () => store
                                            .postAction({'cmd': 'auth_ytm_cancel'}),
                                      ),
                                    ],
                                  ),
                                ],
                              ),
                            )
                          else
                            M3PillButton(
                              label: 'Google ログインを開始',
                              icon: Icons.login_rounded,
                              primary: true,
                              cs: cs,
                              onTap: () =>
                                  store.postAction({'cmd': 'auth_ytm_start'}),
                            ),
                          if (auth.ytmError.isNotEmpty) ...[
                            const SizedBox(height: 6),
                            Text(auth.ytmError,
                                style: TextStyle(
                                    fontFamily: kFontSans,
                                    fontSize: 12.5,
                                    color: cs.error)),
                          ],
                        ],
                      ),
                    ),
                  ),
                  _accordionBtn(
                    'Cookie で直接ログイン',
                    _cookieOpen,
                    cs,
                    () => setState(() => _cookieOpen = !_cookieOpen),
                  ),
                  CollapsibleSection(
                    expanded: _cookieOpen,
                    child: Padding(
                      padding: const EdgeInsets.only(top: 10),
                      child: Row(
                        children: [
                          Expanded(
                            child: _textBox(
                                _cookieCtrl, 'SAPISID=... を貼り付け', cs),
                          ),
                          const SizedBox(width: 8),
                          M3PillButton(
                            label: '適用',
                            icon: Icons.check_rounded,
                            primary: true,
                            cs: cs,
                            onTap: () async {
                              final ck = _cookieCtrl.text.trim();
                              if (ck.isEmpty) return;
                              _cookieCtrl.clear();
                              await store.postAction(
                                {'cmd': 'auth_ytm_cookie', 'cookie': ck},
                                snackOk: 'YouTube Music にログインしました',
                              );
                            },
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
                  Row(
                    children: [
                      _sectionTitle('SoundCloud', cs),
                      const Spacer(),
                      if (auth.scLoggedIn)
                        M3PillButton(
                          label: '連携解除',
                          cs: cs,
                          onTap: () => store.postAction(
                              {'cmd': 'auth_sc_logout'},
                              snackOk: 'SoundCloud 連携を解除しました'),
                        ),
                    ],
                  ),
                  const SizedBox(height: 6),
                  Text(
                    auth.scLoggedIn
                        ? '連携中: ${auth.scName}'
                        : 'OAuth トークンを貼り付けると SoundCloud のいいねを同期できます',
                    style: TextStyle(
                      fontFamily: kFontSans,
                      fontSize: 13,
                      color: cs.onSurfaceVariant,
                    ),
                  ),
                  const SizedBox(height: 10),
                  _accordionBtn(
                    'OAuth トークンで連携',
                    _scOpen,
                    cs,
                    () => setState(() => _scOpen = !_scOpen),
                  ),
                  CollapsibleSection(
                    expanded: _scOpen,
                    child: Padding(
                      padding: const EdgeInsets.only(top: 10),
                      child: Row(
                        children: [
                          Expanded(
                            child: _textBox(_scTokCtrl, 'oauth_token を貼り付け…', cs),
                          ),
                          const SizedBox(width: 8),
                          M3PillButton(
                            label: '連携する',
                            icon: Icons.cloud_done_rounded,
                            primary: true,
                            cs: cs,
                            onTap: () async {
                              final tok = _scTokCtrl.text.trim();
                              if (tok.isEmpty) return;
                              _scTokCtrl.clear();
                              await store.postAction(
                                {'cmd': 'auth_sc_token', 'token': tok},
                                snackOk: 'SoundCloud と連携しました',
                              );
                            },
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
    );
  }

  // ==========================================================================
  // 3) Playback, Local Folders, DSEE & Lyrics
  // ==========================================================================

  Widget _buildPlayback(SonivaStore store, SonivaScheme cs) {
    final prefs = store.state.prefs;
    return Center(
      child: ConstrainedBox(
        constraints: const BoxConstraints(maxWidth: 820),
        child: Column(
          children: [
            _sectionCard(
              cs,
              Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  _sectionTitle('ソース＆サービス', cs),
                  const SizedBox(height: 10),
                  M3ConnectedGroup(
                    labels: const ['単一サービス', 'すべて混ぜる'],
                    selected: prefs.serviceMode.clamp(0, 1),
                    cs: cs,
                    onSelect: (i) => store.setPref('service_mode', i),
                  ),
                  CollapsibleSection(
                    expanded: prefs.serviceMode == 0,
                    child: Padding(
                      padding: const EdgeInsets.only(top: 8),
                      child: M3ConnectedGroup(
                        labels: const ['YouTube Music', 'SoundCloud'],
                        selected: prefs.singleService.clamp(0, 1),
                        cs: cs,
                        onSelect: (i) => store.setPref('single_service', i),
                      ),
                    ),
                  ),
                  const SizedBox(height: 10),
                  _switchRow(
                    '曲にソースバッジを表示',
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
                  _sectionTitle('ローカル音楽', cs),
                  const SizedBox(height: 8),
                  _switchRow(
                    'ローカル音楽を有効にする',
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
                                  }
                                },
                              ),
                            ],
                          ),
                          const SizedBox(height: 10),
                          for (final d in store.state.watchedDirs)
                            Container(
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
                                      size: 17, color: cs.primary),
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
                                    size: 30,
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
                  _sectionTitle('高音質オーディオ・DSP', cs),
                  const SizedBox(height: 8),
                  _switchRow(
                    'DSEE 高域補完',
                    '圧縮音源の失われた高音域をリアルタイム補完します',
                    prefs.dseeEnabled,
                    cs,
                    (v) => store.setPref('dsee_enabled', v),
                  ),
                  CollapsibleSection(
                    expanded: prefs.dseeEnabled,
                    child: Padding(
                      padding: const EdgeInsets.only(top: 6, bottom: 8),
                      child: M3ConnectedGroup(
                        labels: const ['標準', 'Extreme', 'AI'],
                        selected: prefs.dseeMode.clamp(0, 2),
                        cs: cs,
                        onSelect: (i) => store.setPref('dsee_mode', i),
                      ),
                    ),
                  ),
                  _switchRow(
                    '音量ノーマライズ',
                    '曲ごとの音量差を自動で抑えます',
                    prefs.normalizeAudio,
                    cs,
                    (v) => store.setPref('normalize_audio', v),
                  ),
                  _switchRow(
                    'アウトロの無音をスキップ',
                    '曲末の長い無音区間を自動スキップ',
                    prefs.skipOutroSilence,
                    cs,
                    (v) => store.setPref('skip_outro_silence', v),
                  ),
                  const SizedBox(height: 8),
                  Text('シーク移動ステップ',
                      style: TextStyle(
                          fontFamily: kFontSans,
                          fontSize: 13,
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
                    'アプリ終了時に再生を停止',
                    'ウィンドウを閉じた時にオーディオエンジンを即座に終了',
                    prefs.stopOnTaskKill,
                    cs,
                    (v) => store.setPref('stop_on_task_kill', v),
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
                  _sectionTitle('歌詞表示', cs),
                  const SizedBox(height: 8),
                  _switchRow(
                    '歌詞を中央揃えにする',
                    '同期歌詞・テキスト歌詞を中央揃えで表示',
                    prefs.lyricsCenterAlign,
                    cs,
                    (v) => store.setPref('lyrics_center_align', v),
                  ),
                  const SizedBox(height: 8),
                  M3ConnectedGroup(
                    labels: const ['小', '中', '大', '特大'],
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
  // 4) 10-Band PC Graphic Equalizer Studio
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
                    '10バンド イコライザー',
                    'ドラッグで周波数カーブをリアルタイム調整',
                    prefs.eqEnabled,
                    cs,
                    (v) => store.setPref('eq_enabled', v),
                  ),
                  const SizedBox(height: 10),
                  Row(
                    children: [
                      M3PillButton(
                        label: prefs.eqCurveMode
                            ? 'フリーハンドカーブ: ON'
                            : 'バンド個別ドラッグ',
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
                                  fontSize: 10.5,
                                  color: store.eqBands[i].abs() > 0.1
                                      ? cs.primary
                                      : cs.onSurfaceVariant,
                                ),
                              ),
                              Text(
                                kEqBandLabels[i],
                                style: TextStyle(
                                  fontFamily: kFontMono,
                                  fontSize: 10.5,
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
                              width: 26,
                              height: 26,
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
                fontSize: 16.5,
                fontWeight: FontWeight.w600,
                color: cs.onSurface,
              ),
            ),
            const SizedBox(height: 10),
            LayoutBuilder(builder: (_, box) {
              final cols = box.maxWidth >= 780 ? 3 : 2;
              final cardW = (box.maxWidth - (cols - 1) * 10) / cols;
              return Wrap(
                spacing: 10,
                runSpacing: 10,
                children: [
                  for (final (isCustom, preset) in allPresets)
                    SizedBox(
                      width: cardW,
                      child: Builder(builder: (_) {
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
                                          fontSize: 14,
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
                    ),
                ],
              );
            }),
          ],
        ),
      ),
    );
  }

  // ==========================================================================
  // 5) Discord Rich Presence (#1E1F22 Live Preview Card)
  // ==========================================================================

  Widget _buildDiscord(SonivaStore store, SonivaScheme cs) {
    final prefs = store.state.prefs;
    final cur = store.state.current;
    final actHeader = switch (prefs.dcActMode) {
      1 => cur?.t ?? 'Soniva',
      2 => cur?.displayArtist ?? 'アーティスト名',
      3 => prefs.dcActName.isNotEmpty ? prefs.dcActName : 'Soniva',
      _ => 'Soniva',
    };

    return Center(
      child: ConstrainedBox(
        constraints: const BoxConstraints(maxWidth: 820),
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
                      fontSize: 11.5,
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
                          size: 64,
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
                                fontSize: 14.5,
                                fontWeight: FontWeight.w600,
                                color: Color(0xFFF2F3F5),
                              ),
                            ),
                            if (prefs.dcShowArtist)
                              Text(
                                cur?.displayArtist ?? 'サカナクション',
                                style: const TextStyle(
                                  fontFamily: kFontSans,
                                  fontSize: 12.5,
                                  color: Color(0xFFB5BAC1),
                                ),
                              ),
                            if (prefs.dcShowTs)
                              const Text(
                                '01:24 / 05:05',
                                style: TextStyle(
                                  fontFamily: kFontMono,
                                  fontSize: 11.5,
                                  color: Color(0xFFB5BAC1),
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
                                fontSize: 12.5,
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
                    'Discord Rich Presence を有効にする',
                    'ローカル Discord クライアントに再生中の曲を表示',
                    prefs.dcRpc,
                    cs,
                    (v) => store.setPref('dc_rpc', v),
                  ),
                  const SizedBox(height: 8),
                  M3ConnectedGroup(
                    labels: const ['Soniva', '曲名', 'アーティスト', 'カスタム'],
                    selected: prefs.dcActMode.clamp(0, 3),
                    cs: cs,
                    onSelect: (i) => store.setPref('dc_act_mode', i),
                  ),
                  CollapsibleSection(
                    expanded: prefs.dcActMode == 3,
                    child: Padding(
                      padding: const EdgeInsets.only(top: 10),
                      child: Row(
                        children: [
                          Expanded(
                              child: _textBox(_dcNameCtrl, 'カスタム表示名…', cs)),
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
                  const SizedBox(height: 8),
                  _switchRow('ジャケット画像を表示', '', prefs.dcShowArt, cs,
                      (v) => store.setPref('dc_show_art', v)),
                  _switchRow('曲名を表示', '', prefs.dcShowTitle, cs,
                      (v) => store.setPref('dc_show_title', v)),
                  _switchRow('アーティスト名を表示', '', prefs.dcShowArtist, cs,
                      (v) => store.setPref('dc_show_artist', v)),
                  _switchRow('アルバム名を表示', '', prefs.dcShowAlbum, cs,
                      (v) => store.setPref('dc_show_album', v)),
                  _switchRow('再生時間の進捗を表示', '', prefs.dcShowTs, cs,
                      (v) => store.setPref('dc_show_ts', v)),
                ],
              ),
            ),
          ],
        ),
      ),
    );
  }

  // ==========================================================================
  // 6) About Soniva (Hero w/ SUPERNOVA Logo Trigger + Links + Setup Wizard)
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

    void triggerSupernova() {
      Offset origin = const Offset(360, 220);
      final box =
          _aboutLogoKey.currentContext?.findRenderObject() as RenderBox?;
      if (box != null) {
        origin = box.localToGlobal(box.size.center(Offset.zero));
      }
      store.launchSupernova(origin);
    }

    return Center(
      child: ConstrainedBox(
        constraints: const BoxConstraints(maxWidth: 820),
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
                  // Press & hold logo right here -> launches mobile's authentic 3D SUPERNOVA Easter Egg!
                  MouseRegion(
                    cursor: SystemMouseCursors.click,
                    child: Listener(
                      onPointerDown: (_) => triggerSupernova(),
                      child: KeyedSubtree(
                        key: _aboutLogoKey,
                        child: const SonivaLogo(size: 86),
                      ),
                    ),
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
                            fontSize: 26,
                            fontWeight: FontWeight.w600,
                            color: cs.onSurface,
                          ),
                        ),
                        const SizedBox(height: 6),
                        Container(
                          padding: const EdgeInsets.symmetric(
                              horizontal: 12, vertical: 4),
                          decoration: BoxDecoration(
                            color: cs.primaryContainer,
                            borderRadius: BorderRadius.circular(99),
                          ),
                          child: Text(
                            'FORM ${store.state.version} • ${store.state.os}',
                            style: TextStyle(
                              fontFamily: kFontMono,
                              fontSize: 12,
                              color: cs.onPrimaryContainer,
                            ),
                          ),
                        ),
                        const SizedBox(height: 6),
                        Text(
                          'Flutter GPU Material 3 Expressive UI + Headless Audio Engine',
                          style: TextStyle(
                            fontFamily: kFontSans,
                            fontSize: 12.5,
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
                                fontSize: 12.5,
                                color: cs.onSurfaceVariant)),
                        const SizedBox(height: 10),
                        M3PillButton(
                          label: '今すぐ確認',
                          icon: Icons.refresh_rounded,
                          primary: true,
                          cs: cs,
                          onTap: () => store.postAction(
                              {'cmd': 'check_update'},
                              snackOk: 'アップデートを確認しました'),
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
                                fontSize: 12.5,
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
                '起動時にアップデートを自動確認',
                '新しいリリースがあればお知らせします',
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
                  const SizedBox(height: 6),
                  _linkRow(
                      '作者ホームページ (ZErrrrrO)', 'https://zerrrrro.vercel.app/g/',
                      cs, store),
                  _linkRow('Soniva GitHub リポジトリ',
                      'https://github.com/SuperZero1288/Soniva', cs, store),
                  _linkRow('GitHub プロフィール (@SuperZero1288)',
                      'https://github.com/SuperZero1288', cs, store),
                ],
              ),
            ),
            const SizedBox(height: 14),
            SpringPress(
              scaleTo: 0.98,
              onTap: () {
                store.launchOverlay = LaunchOverlay.initialSetup;
                store.showSnack('初期設定ウィザードを開きました');
              },
              child: Container(
                padding: const EdgeInsets.all(16),
                decoration: BoxDecoration(
                  color: cs.surfaceContainer,
                  borderRadius: BorderRadius.circular(24),
                ),
                child: Row(
                  children: [
                    Container(
                      width: 42,
                      height: 42,
                      decoration: BoxDecoration(
                        color: cs.primaryContainer,
                        borderRadius: BorderRadius.circular(14),
                      ),
                      child: Icon(Icons.auto_awesome_rounded,
                          size: 21, color: cs.onPrimaryContainer),
                    ),
                    const SizedBox(width: 12),
                    Expanded(
                      child: Column(
                        crossAxisAlignment: CrossAxisAlignment.start,
                        children: [
                          Text(
                            '初期設定ウィザードを開く',
                            style: TextStyle(
                              fontFamily: kFontSans,
                              fontSize: 15,
                              fontWeight: FontWeight.w600,
                              color: cs.onSurface,
                            ),
                          ),
                          Text(
                            'テーマや初期設定をもう一度やり直します',
                            style: TextStyle(
                              fontFamily: kFontSans,
                              fontSize: 12.5,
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
          borderRadius: BorderRadius.circular(26),
        ),
        child: child,
      );

  Widget _sectionTitle(String text, SonivaScheme cs) => Text(
        text,
        style: TextStyle(
          fontFamily: kFontSans,
          fontSize: 15.5,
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
                    fontSize: 14.5,
                    fontWeight: FontWeight.w600,
                    color: cs.onSurface,
                  ),
                ),
                if (subtitle.isNotEmpty)
                  Text(
                    subtitle,
                    style: TextStyle(
                      fontFamily: kFontSans,
                      fontSize: 12,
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

  Widget _accordionBtn(
      String title, bool open, SonivaScheme cs, VoidCallback onTap) {
    return Padding(
      padding: const EdgeInsets.only(top: 6),
      child: SpringPress(
        scaleTo: 0.99,
        onTap: onTap,
        child: Container(
          padding: const EdgeInsets.symmetric(horizontal: 14, vertical: 11),
          decoration: BoxDecoration(
            color: cs.surfaceHigh,
            borderRadius: BorderRadius.circular(16),
          ),
          child: Row(
            children: [
              Expanded(
                child: Text(
                  title,
                  style: TextStyle(
                    fontFamily: kFontSans,
                    fontSize: 14,
                    fontWeight: FontWeight.w600,
                    color: cs.onSurface,
                  ),
                ),
              ),
              AnimatedRotation(
                duration: const Duration(milliseconds: 220),
                turns: open ? 0.25 : 0.0,
                child: Icon(Icons.chevron_right_rounded,
                    size: 20, color: cs.onSurfaceVariant),
              ),
            ],
          ),
        ),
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
          style: TextStyle(fontFamily: kFontSans, fontSize: 13.5, color: cs.onSurface),
          decoration: InputDecoration(
            border: InputBorder.none,
            hintText: hint,
            hintStyle: TextStyle(fontFamily: kFontSans, color: cs.onSurfaceVariant),
          ),
        ),
      );

  Widget _linkRow(String label, String url, SonivaScheme cs, SonivaStore store) =>
      SpringPress(
        scaleTo: 0.99,
        onTap: () => store.postAction({'cmd': 'open_url', 'url': url}),
        child: Padding(
          padding: const EdgeInsets.symmetric(horizontal: 6, vertical: 10),
          child: Row(
            children: [
              Expanded(
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Text(label,
                        style: TextStyle(
                            fontFamily: kFontSans,
                            fontSize: 14.5,
                            fontWeight: FontWeight.w600,
                            color: cs.onSurface)),
                    Text(url,
                        style: TextStyle(
                            fontFamily: kFontMono,
                            fontSize: 12,
                            color: cs.onSurfaceVariant)),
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
// Live Material 3 Expressive Dual Preview Painter (`横 <-> 縦` Smooth Morph)
// ============================================================================

class _DualPreviewPainter extends CustomPainter {
  final SonivaScheme cs;
  final SonivaScheme ps;
  final PrefsData prefs;
  final String title;
  final String artist;
  final double landP;
  final List<double> spec;

  const _DualPreviewPainter({
    required this.cs,
    required this.ps,
    required this.prefs,
    required this.title,
    required this.artist,
    required this.landP,
    required this.spec,
  });

  @override
  void paint(Canvas canvas, Size size) {
    final w = size.width;
    final h = size.height;
    if (w < 60 || h < 60) return;
    final lp = landP.clamp(0.0, 1.0);
    const gap = 12.0;

    final pw = math.min((w - gap) * 0.5, h * 0.54);
    final ph = math.min(pw / 0.54, h);
    final px0 = (w - (pw * 2 + gap)) * 0.5;
    final py0 = (h - ph) * 0.5;

    final lh = math.min((h - gap) * 0.5, w / 1.66);
    final lw = math.min(lh * 1.66, w);
    final lx0 = (w - lw) * 0.5;
    final ly0 = (h - (lh * 2 + gap)) * 0.5;

    var hr = Rect.lerp(
        Rect.fromLTWH(px0, py0, pw, ph), Rect.fromLTWH(lx0, ly0, lw, lh), lp)!;
    var pr = Rect.lerp(Rect.fromLTWH(px0 + pw + gap, py0, pw, ph),
        Rect.fromLTWH(lx0, ly0 + lh + gap, lw, lh), lp)!;

    // Anti-overlap separation during mid-morph
    final ov = hr.intersect(pr);
    if (!ov.isEmpty && ov.width > 0 && ov.height > 0) {
      final sep = math.min(ov.width, ov.height) * 0.52;
      hr = hr.shift(Offset(-sep * 0.6, -sep * 0.6));
      pr = pr.shift(Offset(sep * 0.6, sep * 0.6));
    }

    final u = math.max(0.45, (hr.width / 190) * (1 - lp) + (hr.height / 160) * lp);

    // Mini Home
    canvas.save();
    canvas.clipRRect(RRect.fromRectAndRadius(hr, Radius.circular(14 * u)));
    canvas.drawRect(hr, Paint()..color = cs.surface);
    _drawText(canvas, 'ホーム', Offset(hr.left + 10 * u, hr.top + 9 * u), 9.5 * u,
        cs.onSurface, bold: true);

    final rows = prefs.speedDialRows.clamp(1, 4);
    final dockH = 16 * u;
    final sdTop = hr.top + 25 * u;
    final sdH = math.max(20.0, hr.height - dockH - 40 * u);
    final tile = ((sdH - (rows - 1) * 3 * u) / rows).clamp(9 * u, 24 * u);
    final cols = ((hr.width - 10 * u) / (tile + 3 * u)).ceil() + 1;
    final pal = [
      cs.primaryContainer,
      cs.secondaryContainer,
      cs.tertiaryContainer,
      cs.surfaceHighest,
    ];
    for (int r = 0; r < rows; r++) {
      for (int c = 0; c < cols; c++) {
        final tx = hr.left + 10 * u + c * (tile + 3 * u);
        if (tx >= hr.right - 2) continue;
        canvas.drawRRect(
          RRect.fromRectAndRadius(
            Rect.fromLTWH(tx, sdTop + r * (tile + 3 * u), tile, tile),
            Radius.circular(5 * u),
          ),
          Paint()..color = pal[(r * 5 + c) % pal.length],
        );
      }
    }
    final dockY = hr.bottom - dockH - 6 * u;
    canvas.drawRRect(
      RRect.fromRectAndRadius(
        Rect.fromLTWH(hr.left + 8 * u, dockY, hr.width - 16 * u, dockH),
        Radius.circular(dockH * 0.5),
      ),
      Paint()..color = cs.dockFill(),
    );
    canvas.drawRRect(
      RRect.fromRectAndRadius(
        Rect.fromLTWH(
            hr.left + 11 * u, dockY + 3 * u, hr.width * 0.28, dockH - 6 * u),
        Radius.circular(dockH * 0.4),
      ),
      Paint()..color = cs.secondaryContainer,
    );
    canvas.restore();

    // Mini Now Playing
    canvas.save();
    canvas.clipRRect(RRect.fromRectAndRadius(pr, Radius.circular(14 * u)));
    canvas.drawRect(
        pr, Paint()..color = Color.lerp(ps.surface, ps.primaryContainer, 0.26)!);
    if (prefs.spectrumEnabled) {
      const n = 24;
      final sw = pr.width / n;
      for (int i = 0; i < n; i++) {
        final v = spec.isNotEmpty
            ? spec[(i * spec.length ~/ n).clamp(0, spec.length - 1)]
            : 0.25 + 0.45 * (math.sin(i * 0.5) * 0.5 + 0.5);
        final bh = math.max(2.0, v * pr.height * 0.34);
        canvas.drawRRect(
          RRect.fromRectAndRadius(
            Rect.fromLTWH(pr.left + i * sw + 1, pr.bottom - bh,
                math.max(1.5, sw - 2), bh),
            const Radius.circular(2),
          ),
          Paint()..color = ps.primary.withValues(alpha: 0.38),
        );
      }
    }
    final artS = math.min(
        pr.width * (0.60 * (1 - lp) + 0.38 * lp),
        pr.height * (0.42 * (1 - lp) + 0.66 * lp));
    final artX = pr.left + pr.width * (0.50 * (1 - lp) + 0.26 * lp) - artS * 0.5;
    final artY = pr.top + pr.height * (0.31 * (1 - lp) + 0.50 * lp) - artS * 0.5;
    canvas.drawRRect(
      RRect.fromRectAndRadius(
          Rect.fromLTWH(artX, artY, artS, artS), Radius.circular(11 * u)),
      Paint()..color = Color.lerp(ps.primary, ps.tertiary, 0.35)!,
    );
    final ctrlL = pr.left + 10 * u + (pr.width * 0.50 - 10 * u) * lp;
    final ctrlW = math.max(28.0, pr.right - 10 * u - ctrlL);
    final ty = pr.top + pr.height * (0.58 * (1 - lp) + 0.28 * lp);
    _drawText(canvas, title, Offset(ctrlL, ty), 9 * u, ps.onSurface, bold: true);
    _drawText(canvas, artist, Offset(ctrlL, ty + 11 * u), 6.5 * u,
        ps.onSurfaceVariant);
    final sy = ty + 25 * u;
    canvas.drawRRect(
      RRect.fromRectAndRadius(Rect.fromLTWH(ctrlL, sy - 1.5 * u, ctrlW, 3 * u),
          Radius.circular(1.5 * u)),
      Paint()..color = ps.onSurface.withValues(alpha: 0.20),
    );
    canvas.drawRRect(
      RRect.fromRectAndRadius(
          Rect.fromLTWH(ctrlL, sy - 1.5 * u, ctrlW * 0.45, 3 * u),
          Radius.circular(1.5 * u)),
      Paint()..color = ps.primary,
    );
    final cy = sy + 18 * u;
    final cx = ctrlL + ctrlW * 0.5;
    canvas.drawRRect(
      RRect.fromRectAndRadius(
          Rect.fromCenter(center: Offset(cx, cy), width: 20 * u, height: 20 * u),
          Radius.circular(7 * u)),
      Paint()..color = ps.primary,
    );
    canvas.drawCircle(
        Offset(cx - 21 * u, cy), 4 * u, Paint()..color = ps.secondaryContainer);
    canvas.drawCircle(
        Offset(cx + 21 * u, cy), 4 * u, Paint()..color = ps.secondaryContainer);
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
    )..layout(maxWidth: 160);
    tp.paint(c, pos);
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
  bool shouldRepaint(covariant _GraphicEqPainter old) => true;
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
      old.color != color || old.bands != bands;
}
