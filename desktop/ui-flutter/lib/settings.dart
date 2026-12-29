import 'dart:math' as math;
import 'dart:ui';

import 'package:flutter/material.dart';
import 'package:flutter/physics.dart';
import 'package:flutter/scheduler.dart';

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

/// Ported directly from mobile `PlayerThemePreviewView.kt` (`PreviewFocus` & `PreviewCameraMath`).
enum PreviewFocus { full, artwork, controls, speedDial, spectrum, tabBar }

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
  final isHome =
      focus == PreviewFocus.speedDial || focus == PreviewFocus.tabBar;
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
      PreviewFocus.tabBar => (baseFit * 1.18).clamp(1.0, 2.25),
      PreviewFocus.speedDial => (baseFit * 1.08).clamp(1.0, 2.05),
      PreviewFocus.controls => (baseFit * 1.24).clamp(1.0, 2.30),
      PreviewFocus.spectrum => (baseFit * 1.12).clamp(1.0, 2.10),
      PreviewFocus.artwork => (baseFit * 1.24).clamp(1.0, 2.30),
      PreviewFocus.full => 1.0,
    };
  } else {
    wantZoom = switch (focus) {
      PreviewFocus.tabBar => math.min(1.62, fitW).clamp(1.0, 2.10),
      PreviewFocus.speedDial => math.min(1.48, fitW).clamp(1.0, 2.00),
      PreviewFocus.controls => math.min(1.52, fitW).clamp(1.0, 2.05),
      PreviewFocus.spectrum => math.min(1.44, fitW).clamp(1.0, 2.00),
      PreviewFocus.artwork => math.min(1.50, fitW).clamp(1.0, 2.05),
      PreviewFocus.full => 1.0,
    };
  }

  final anchorFx = landscape
      ? switch (focus) {
          PreviewFocus.artwork => 0.27,
          PreviewFocus.controls => 0.72,
          PreviewFocus.spectrum => 0.56,
          _ => 0.50,
        }
      : 0.50;
  final anchorFy = switch (focus) {
    PreviewFocus.tabBar => 0.86,
    PreviewFocus.speedDial => 0.44,
    PreviewFocus.artwork => landscape ? 0.50 : 0.34,
    PreviewFocus.controls => landscape ? 0.56 : 0.72,
    PreviewFocus.spectrum => 0.68,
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

  // Settings Hub inline collapsible account section (never pushes to another page!)
  bool _accountsExpanded = false;
  bool _savedOpen = true;
  bool _googleOpen = true;
  bool _cookieOpen = false;
  bool _scOpen = false;

  final _cookieCtrl = TextEditingController();
  final _scTokCtrl = TextEditingController();
  final _eqNameCtrl = TextEditingController();
  late final _dcNameCtrl =
      TextEditingController(text: widget.store.state.prefs.dcActName);

  @override
  void dispose() {
    _cookieCtrl.dispose();
    _scTokCtrl.dispose();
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
      duration: const Duration(milliseconds: 620),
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
                borderRadius: BorderRadius.circular(28),
              ),
              child: Column(
                children: [
                  SpringPress(
                    scaleTo: 0.99,
                    onTap: () =>
                        setState(() => _accountsExpanded = !_accountsExpanded),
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
                          AnimatedRotation(
                            duration: const Duration(milliseconds: 220),
                            curve: SonivaMotion.sharpEnter,
                            turns: _accountsExpanded ? 0.5 : 0.0,
                            child: Icon(Icons.expand_more_rounded,
                                size: 26, color: cs.onSurfaceVariant),
                          ),
                        ],
                      ),
                    ),
                  ),
                  CollapsibleSection(
                    expanded: _accountsExpanded,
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
                    'Material 3 Expressive • $modeLbl',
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
                  borderRadius: BorderRadius.circular(26),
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
                          Text(
                            'Soniva について',
                            style: TextStyle(
                              fontFamily: kFontSans,
                              fontSize: 16.5,
                              fontWeight: FontWeight.w600,
                              color: cs.onSurface,
                            ),
                          ),
                          Text(
                            'FORM ${store.state.version} • 更新確認・リンク・初期設定',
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
    final auth = store.state.auth;
    return Column(
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        Divider(height: 1, color: cs.outlineVariant.withValues(alpha: 0.4)),
        const SizedBox(height: 14),

        // YouTube Music section
        Row(
          children: [
            Icon(Icons.play_circle_rounded, size: 20, color: cs.primary),
            const SizedBox(width: 8),
            _sectionTitle('YouTube Music', cs),
            const Spacer(),
            if (auth.ytmLoggedIn)
              M3PillButton(
                label: 'サインアウト',
                cs: cs,
                padding: const EdgeInsets.symmetric(horizontal: 13, vertical: 7),
                onTap: () => store.postAction(
                    {'cmd': 'auth_ytm_logout'},
                    snackOk: 'サインアウトしました'),
              ),
          ],
        ),
        const SizedBox(height: 4),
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
        const SizedBox(height: 8),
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
              padding: const EdgeInsets.only(top: 8, bottom: 6),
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
                              crossAxisAlignment: CrossAxisAlignment.start,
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
                            padding: const EdgeInsets.symmetric(
                                horizontal: 13, vertical: 7),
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
            padding: const EdgeInsets.only(top: 10, bottom: 8),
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
                              onTap: () =>
                                  store.postAction({'cmd': 'auth_ytm_cancel'}),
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
                    onTap: () => store.postAction({'cmd': 'auth_ytm_start'}),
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
            padding: const EdgeInsets.only(top: 10, bottom: 8),
            child: Row(
              children: [
                Expanded(
                  child: _textBox(_cookieCtrl, 'SAPISID=... を貼り付け', cs),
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

        const SizedBox(height: 16),
        Divider(height: 1, color: cs.outlineVariant.withValues(alpha: 0.4)),
        const SizedBox(height: 14),

        // SoundCloud section
        Row(
          children: [
            Icon(Icons.cloud_rounded, size: 20, color: cs.tertiary),
            const SizedBox(width: 8),
            _sectionTitle('SoundCloud', cs),
            const Spacer(),
            if (auth.scLoggedIn)
              M3PillButton(
                label: '連携解除',
                cs: cs,
                padding: const EdgeInsets.symmetric(horizontal: 13, vertical: 7),
                onTap: () => store.postAction({'cmd': 'auth_sc_logout'},
                    snackOk: 'SoundCloud 連携を解除しました'),
              ),
          ],
        ),
        const SizedBox(height: 4),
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
        const SizedBox(height: 8),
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

    return LayoutBuilder(builder: (_, box) {
      if (box.maxWidth >= 900) {
        // Pinned full-height split layout: Preview stretches ALL the way down!
        return Padding(
          padding: const EdgeInsets.fromLTRB(28, 12, 28, 92),
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              header,
              const SizedBox(height: 16),
              Expanded(
                child: Row(
                  crossAxisAlignment: CrossAxisAlignment.stretch,
                  children: [
                    Expanded(flex: 47, child: previewCard),
                    const SizedBox(width: 18),
                    Expanded(
                      flex: 53,
                      child: SmoothDesktopScroll(
                        fadeSurface: cs.surface,
                        fadeStart: 14,
                        fadeEnd: 32,
                        padding: const EdgeInsets.only(bottom: 24),
                        child: controls,
                      ),
                    ),
                  ],
                ),
              ),
            ],
          ),
        );
      }

      // Narrow fallback: taller preview stacked above controls
      return _buildScrollWrapper(
        cs,
        Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            header,
            const SizedBox(height: 16),
            SizedBox(height: 440, child: previewCard),
            const SizedBox(height: 16),
            controls,
          ],
        ),
      );
    });
  }

  Widget _buildAppearanceControls(SonivaStore store, SonivaScheme cs) {
    final prefs = store.state.prefs;
    return Column(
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
                onSelect: (i) {
                  _setFocus(PreviewFocus.full);
                  store.setPref(
                      'theme_mode', switch (i) { 0 => 1, 1 => 2, _ => 0 });
                },
              ),
              const SizedBox(height: 12),
              _switchRow(
                'ジャケットの色で自動配色',
                '再生中のアートワークから Material パレットを動的生成',
                prefs.dynPlayer,
                cs,
                (v) {
                  _setFocus(PreviewFocus.full);
                  store.setPref('dyn_player', v);
                },
              ),
              const SizedBox(height: 10),
              Text(
                'アクセントシード',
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
                          _setFocus(PreviewFocus.full);
                          store.setPref('seed', argb);
                        },
                        child: AnimatedContainer(
                          duration: const Duration(milliseconds: 340),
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
                                      color: swatch.withValues(alpha: 0.45),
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
                                duration: const Duration(milliseconds: 260),
                                curve: Curves.easeOutBack,
                                child: AnimatedOpacity(
                                  opacity: sel ? 1.0 : 0.0,
                                  duration: const Duration(milliseconds: 180),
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
        const SizedBox(height: 14),
        _sectionCard(
          cs,
          Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              _sectionTitle('デスクトップ表示・ウィンドウ', cs),
              const SizedBox(height: 10),
              M3ConnectedGroup(
                labels: const ['標準', '大きめ', '特大'],
                selected: prefs.desktopUiScaleIdx.clamp(0, 2),
                cs: cs,
                onSelect: (i) {
                  _setFocus(PreviewFocus.full);
                  store.setPref('desktop_ui_scale_idx', i);
                },
              ),
              const SizedBox(height: 10),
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
                (v) {
                  _setFocus(PreviewFocus.tabBar);
                  store.setPref('blur', v);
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
              _sectionTitle('再生画面・ホーム', cs),
              const SizedBox(height: 8),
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
                  child: M3ConnectedGroup(
                    labels: const ['中央', '下寄せ', '上寄せ'],
                    selected: prefs.seekWaveformPos.clamp(0, 2),
                    cs: cs,
                    onSelect: (i) {
                      _setFocus(PreviewFocus.controls);
                      store.setPref('seek_waveform_pos', i);
                    },
                  ),
                ),
              ),
              _switchRow(
                'オーディオスペクトラム',
                '再生画面の背景に 144Hz リアルタイム周波数バーを表示',
                prefs.spectrumEnabled,
                cs,
                (v) {
                  _setFocus(PreviewFocus.spectrum);
                  store.setPref('spectrum_enabled', v);
                },
              ),
              const SizedBox(height: 10),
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
              const SizedBox(height: 12),
              Text(
                'ホームカテゴリの背景',
                style: TextStyle(
                  fontFamily: kFontSans,
                  fontSize: 13.5,
                  fontWeight: FontWeight.w600,
                  color: cs.onSurfaceVariant,
                ),
              ),
              const SizedBox(height: 6),
              M3ConnectedGroup(
                labels: const ['なし', 'アクセント', 'グレー'],
                selected: prefs.homeCategoryBg.clamp(0, 2),
                cs: cs,
                onSelect: (i) {
                  _setFocus(PreviewFocus.speedDial);
                  store.setPref('home_category_bg', i);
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
  // 4) Discord Rich Presence (#1E1F22 Live Preview Card)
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
                              fontSize: 12.5,
                              color: cs.onPrimaryContainer,
                            ),
                          ),
                        ),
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
                            '初期設定ウィザードを開く',
                            style: TextStyle(
                              fontFamily: kFontSans,
                              fontSize: 15.5,
                              fontWeight: FontWeight.w600,
                              color: cs.onSurface,
                            ),
                          ),
                          Text(
                            'テーマや初期設定をもう一度やり直します',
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
          borderRadius: BorderRadius.circular(26),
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
                    fontSize: 14.5,
                    fontWeight: FontWeight.w600,
                    color: cs.onSurface,
                  ),
                ),
              ),
              AnimatedRotation(
                duration: const Duration(milliseconds: 220),
                curve: SonivaMotion.sharpEnter,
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
// Live Real-Time Animated Dual Preview Card (`PlayerThemePreviewView` Port!)
// - Stretches full height
// - Smooth spring animations for ALL setting changes (rows, waveform, spectrum, tabs, blur, colors)
// - Mobile PreviewFocus zoom/pan camera + interactive tap + "全体表示" reset pill!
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
      value: widget.store.state.prefs.desktopShowTabLabels ? 1.0 : 0.0);
  late final AnimationController _blurCtrl = AnimationController.unbounded(
      vsync: this, value: widget.store.state.prefs.blur ? 1.0 : 0.0);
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

  late final Ticker _ticker;
  double _animTime = 0.0;
  Duration _lastTick = Duration.zero;
  Size _lastSize = Size.zero;

  static const List<double> _sampleWave = [
    0.26, 0.42, 0.58, 0.49, 0.72, 0.88, 0.64, 0.52, 0.76, 0.94, 0.82, 0.60,
    0.45, 0.68, 0.86, 0.92, 0.70, 0.55, 0.78, 0.84, 0.62, 0.48, 0.74, 0.89,
    0.76, 0.58, 0.42, 0.66, 0.82, 0.68, 0.50, 0.34,
  ];

  @override
  void initState() {
    super.initState();
    _ticker = createTicker((elapsed) {
      final dt = _lastTick == Duration.zero
          ? 0.016
          : ((elapsed - _lastTick).inMicroseconds / 1e6).clamp(0.001, 0.04);
      _lastTick = elapsed;
      if (mounted) setState(() => _animTime += dt);
    })
      ..start();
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
        widget.focus == PreviewFocus.tabBar;
    final isPlayer = widget.focus == PreviewFocus.artwork ||
        widget.focus == PreviewFocus.controls ||
        widget.focus == PreviewFocus.spectrum;
    _spring(_homeFocusCtrl, isHome ? 1.0 : 0.0, SonivaMotion.spatialDefault);
    _spring(
        _playerFocusCtrl, isPlayer ? 1.0 : 0.0, SonivaMotion.spatialDefault);
  }

  @override
  void didUpdateWidget(covariant _LiveAppearancePreviewCard oldWidget) {
    super.didUpdateWidget(oldWidget);
    final p = widget.store.state.prefs;
    final op = oldWidget.store.state.prefs;

    if (widget.landscape != oldWidget.landscape) {
      _spring(_landCtrl, widget.landscape ? 1.0 : 0.0, SonivaMotion.liquid);
      _updateCamera(_lastSize);
    }
    if (widget.focus != oldWidget.focus) {
      _updateCamera(_lastSize);
    }
    if (p.speedDialRows != op.speedDialRows) {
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
    if (p.desktopShowTabLabels != op.desktopShowTabLabels) {
      _spring(_tabLblCtrl, p.desktopShowTabLabels ? 1.0 : 0.0,
          SonivaMotion.spatialDefault);
    }
    if (p.blur != op.blur) {
      _spring(_blurCtrl, p.blur ? 1.0 : 0.0, SonivaMotion.spatialDefault);
    }
    if (p.homeCategoryBg != op.homeCategoryBg) {
      _spring(_catBgAccentCtrl, p.homeCategoryBg == 1 ? 1.0 : 0.0,
          SonivaMotion.spatialDefault);
      _spring(_catBgGrayCtrl, p.homeCategoryBg == 2 ? 1.0 : 0.0,
          SonivaMotion.spatialDefault);
    }
  }

  @override
  void dispose() {
    _ticker.dispose();
    _landCtrl.dispose();
    _rowsCtrl.dispose();
    _waveOnCtrl.dispose();
    _wavePosCtrl.dispose();
    _specOnCtrl.dispose();
    _tabLblCtrl.dispose();
    _blurCtrl.dispose();
    _catBgAccentCtrl.dispose();
    _catBgGrayCtrl.dispose();
    _zoomCtrl.dispose();
    _panXCtrl.dispose();
    _panYCtrl.dispose();
    _homeFocusCtrl.dispose();
    _playerFocusCtrl.dispose();
    super.dispose();
  }

  static (Rect, Rect) _computeDualRects(Size size, double lp) {
    final w = size.width;
    final h = size.height;
    const gap = 14.0;
    final pw = math.min((w - gap) * 0.48, h * 0.50);
    final ph = math.min(pw / 0.52, h * 0.94);
    final px0 = (w - (pw * 2 + gap)) * 0.5;
    final py0 = (h - ph) * 0.5;

    final lh = math.min((h - gap) * 0.48, w / 1.68);
    final lw = math.min(lh * 1.68, w * 0.96);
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

  @override
  Widget build(BuildContext context) {
    final cs = widget.cs;
    final prefs = widget.store.state.prefs;
    final focused = widget.focus != PreviewFocus.full;
    final focusLabel = switch (widget.focus) {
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
        borderRadius: BorderRadius.circular(28),
      ),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Row(
            children: [
              Text(
                focusLabel,
                style: TextStyle(
                  fontFamily: kFontSans,
                  fontSize: 15.5,
                  fontWeight: FontWeight.w600,
                  color: cs.onSurface,
                ),
              ),
              const Spacer(),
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
                          _waveOnCtrl,
                          _wavePosCtrl,
                          _specOnCtrl,
                          _tabLblCtrl,
                          _blurCtrl,
                          _catBgAccentCtrl,
                          _catBgGrayCtrl,
                          _zoomCtrl,
                          _panXCtrl,
                          _panYCtrl,
                          _homeFocusCtrl,
                          _playerFocusCtrl,
                          widget.store.tickNotifier,
                        ]),
                        builder: (_, _) => CustomPaint(
                          size: sz,
                          painter: _DualPreviewPainter(
                            cs: cs,
                            ps: widget.ps,
                            prefs: prefs,
                            title: widget.store.state.current?.t ?? '新宝島',
                            artist:
                                widget.store.state.current?.displayArtist ??
                                    'サカナクション',
                            landP: _landCtrl.value.clamp(0.0, 1.0),
                            rowsP: _rowsCtrl.value.clamp(1.0, 4.0),
                            waveOnP: _waveOnCtrl.value.clamp(0.0, 1.0),
                            wavePosP: _wavePosCtrl.value.clamp(0.0, 2.0),
                            specOnP: _specOnCtrl.value.clamp(0.0, 1.0),
                            tabLblP: _tabLblCtrl.value.clamp(0.0, 1.0),
                            blurP: _blurCtrl.value.clamp(0.0, 1.0),
                            catAccentP: _catBgAccentCtrl.value.clamp(0.0, 1.0),
                            catGrayP: _catBgGrayCtrl.value.clamp(0.0, 1.0),
                            zoom: _zoomCtrl.value.clamp(0.85, 2.6),
                            panX: _panXCtrl.value,
                            panY: _panYCtrl.value,
                            homeDim: _playerFocusCtrl.value.clamp(0.0, 1.0),
                            playerDim: _homeFocusCtrl.value.clamp(0.0, 1.0),
                            timeSec: _animTime,
                            spec: widget.store.tickNotifier.value.spec,
                            sampleWave: _sampleWave,
                          ),
                        ),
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
  final double landP;
  final double rowsP;
  final double waveOnP;
  final double wavePosP;
  final double specOnP;
  final double tabLblP;
  final double blurP;
  final double catAccentP;
  final double catGrayP;
  final double zoom;
  final double panX;
  final double panY;
  final double homeDim;
  final double playerDim;
  final double timeSec;
  final List<double> spec;
  final List<double> sampleWave;

  const _DualPreviewPainter({
    required this.cs,
    required this.ps,
    required this.prefs,
    required this.title,
    required this.artist,
    required this.landP,
    required this.rowsP,
    required this.waveOnP,
    required this.wavePosP,
    required this.specOnP,
    required this.tabLblP,
    required this.blurP,
    required this.catAccentP,
    required this.catGrayP,
    required this.zoom,
    required this.panX,
    required this.panY,
    required this.homeDim,
    required this.playerDim,
    required this.timeSec,
    required this.spec,
    required this.sampleWave,
  });

  @override
  void paint(Canvas canvas, Size size) {
    final w = size.width;
    final h = size.height;
    if (w < 60 || h < 60) return;

    final (hr, pr) =
        _LiveAppearancePreviewCardState._computeDualRects(size, landP);
    final u = math.max(
        0.52, (hr.width / 195.0) * (1.0 - landP) + (hr.height / 165.0) * landP);

    // Apply smooth focus camera transform around center
    canvas.save();
    canvas.translate(w * 0.5 + panX, h * 0.5 + panY);
    canvas.scale(zoom, zoom);
    canvas.translate(-w * 0.5, -h * 0.5);

    _paintHomePhone(canvas, hr, u);
    _paintPlayerPhone(canvas, pr, u);

    canvas.restore();
  }

  void _paintHomePhone(Canvas canvas, Rect hr, double u) {
    canvas.save();
    final frameR = RRect.fromRectAndRadius(hr, Radius.circular(15 * u));
    canvas.clipRRect(frameR);
    canvas.drawRect(hr, Paint()..color = cs.surface);

    // Header
    _drawText(canvas, 'ホーム', Offset(hr.left + 12 * u, hr.top + 10 * u),
        10.5 * u, cs.onSurface,
        bold: true);

    // Speed Dial container box smoothly blending homeCategoryBg (none / accent / gray)!
    final accentCardBg = Color.lerp(
        cs.surfaceContainer, cs.primaryContainer, cs.dark ? 0.25 : 0.28)!;
    final cardBg = Color.lerp(
      Color.lerp(cs.surfaceContainer, accentCardBg, catAccentP)!,
      cs.surfaceLow,
      catGrayP,
    )!;
    final dockH = 18 * u;
    final boxTop = hr.top + 26 * u;
    final boxH = math.max(36.0, hr.height - dockH - 42 * u);
    final sdBox = Rect.fromLTWH(
        hr.left + 8 * u, boxTop, hr.width - 16 * u, boxH * 0.72);
    canvas.drawRRect(
      RRect.fromRectAndRadius(sdBox, Radius.circular(10 * u)),
      Paint()..color = cardBg,
    );

    // Smoothly animated Speed Dial grid (`rowsP` continuous 1..4!)
    final rowsInt = rowsP.round().clamp(1, 4);
    final sdPad = 6 * u;
    final innerH = math.max(16.0, sdBox.height - sdPad * 2 - 11 * u);
    final gap = 3.2 * u;
    final tile =
        ((innerH - (rowsP - 1.0) * gap) / rowsP).clamp(8.5 * u, 28 * u);
    final cols = ((sdBox.width - sdPad) / (tile + gap)).ceil() + 1;
    final pal = [
      cs.primaryContainer,
      cs.secondaryContainer,
      cs.tertiaryContainer,
      cs.surfaceHighest,
    ];
    _drawText(canvas, 'スピードダイヤル', Offset(sdBox.left + sdPad, sdBox.top + 3 * u),
        6.5 * u, cs.onSurfaceVariant,
        bold: true);
    canvas.save();
    canvas.clipRRect(RRect.fromRectAndRadius(sdBox, Radius.circular(10 * u)));
    for (int r = 0; r < rowsInt; r++) {
      for (int c = 0; c < cols; c++) {
        final tx = sdBox.left + sdPad + c * (tile + gap);
        final ty = sdBox.top + 13 * u + r * (tile + gap);
        if (tx >= sdBox.right + 4) continue;
        canvas.drawRRect(
          RRect.fromRectAndRadius(
            Rect.fromLTWH(tx, ty, tile, tile),
            Radius.circular(4.5 * u),
          ),
          Paint()..color = pal[(r * 5 + c) % pal.length],
        );
      }
    }
    canvas.restore();

    // Secondary shelf bar below Speed Dial (reflecting homeCategoryBg!)
    final mixTop = sdBox.bottom + 5 * u;
    final mixH = math.max(12.0, hr.bottom - dockH - 12 * u - mixTop);
    if (mixH > 10) {
      final mixBoxVis = (catAccentP + catGrayP).clamp(0.0, 1.0);
      if (mixBoxVis > 0.01) {
        final mixAccent = Color.lerp(
            cs.surfaceContainer, cs.primaryContainer, cs.dark ? 0.22 : 0.25)!;
        final mixCol = Color.lerp(
          mixAccent,
          cs.surfaceLow,
          (catGrayP / math.max(0.01, mixBoxVis)).clamp(0.0, 1.0),
        )!;
        canvas.drawRRect(
          RRect.fromRectAndRadius(
            Rect.fromLTWH(hr.left + 8 * u, mixTop, hr.width - 16 * u, mixH),
            Radius.circular(9 * u),
          ),
          Paint()..color = mixCol.withValues(alpha: mixCol.a * mixBoxVis),
        );
      }
      canvas.drawRRect(
        RRect.fromRectAndRadius(
          Rect.fromLTWH(
              hr.left + 14 * u, mixTop + 5 * u, (hr.width - 28 * u) * 0.48, 4 * u),
          Radius.circular(2 * u),
        ),
        Paint()..color = cs.onSurfaceVariant.withValues(alpha: 0.35),
      );
    }

    // Bottom floating dock (animated width for tabLblP & sheen for blurP!)
    final dockY = hr.bottom - dockH - 6 * u;
    final dockW = (hr.width - 16 * u) * lerpDouble(0.76, 0.94, tabLblP)!;
    final dockX = hr.center.dx - dockW * 0.5;
    final dockRect = Rect.fromLTWH(dockX, dockY, dockW, dockH);
    final dockColor = cs.dockFill().withValues(alpha: lerpDouble(0.96, 0.72, blurP)!);
    canvas.drawRRect(
      RRect.fromRectAndRadius(dockRect, Radius.circular(dockH * 0.5)),
      Paint()..color = dockColor,
    );
    if (blurP > 0.05) {
      canvas.drawRRect(
        RRect.fromRectAndRadius(dockRect, Radius.circular(dockH * 0.5)),
        Paint()
          ..style = PaintingStyle.stroke
          ..strokeWidth = 0.9 * u
          ..color = Colors.white.withValues(alpha: 0.18 * blurP),
      );
    }
    final activePillW = dockW * lerpDouble(0.22, 0.32, tabLblP)!;
    canvas.drawRRect(
      RRect.fromRectAndRadius(
        Rect.fromLTWH(
            dockX + 3 * u, dockY + 3 * u, activePillW, dockH - 6 * u),
        Radius.circular(dockH * 0.42),
      ),
      Paint()..color = cs.secondaryContainer,
    );

    if (homeDim > 0.01) {
      canvas.drawRect(
          hr, Paint()..color = Colors.black.withValues(alpha: 0.42 * homeDim));
    }
    canvas.drawRRect(
      frameR,
      Paint()
        ..style = PaintingStyle.stroke
        ..strokeWidth = 1.0
        ..color = cs.outlineVariant.withValues(alpha: 0.35),
    );
    canvas.restore();
  }

  void _paintPlayerPhone(Canvas canvas, Rect pr, double u) {
    canvas.save();
    final frameR = RRect.fromRectAndRadius(pr, Radius.circular(15 * u));
    canvas.clipRRect(frameR);
    canvas.drawRect(
      pr,
      Paint()
        ..shader = LinearGradient(
          begin: Alignment.topCenter,
          end: Alignment.bottomCenter,
          colors: [
            Color.lerp(ps.surface, ps.primaryContainer, 0.36)!,
            Color.lerp(ps.surface, ps.primaryContainer, 0.16)!,
          ],
        ).createShader(pr),
    );

    // Live animated Audio Spectrum (`specOnP` smooth fade & rise!)
    if (specOnP > 0.01) {
      const n = 26;
      final sw = pr.width / n;
      for (int i = 0; i < n; i++) {
        final v = spec.isNotEmpty
            ? spec[(i * spec.length ~/ n).clamp(0, spec.length - 1)]
            : (0.28 +
                    0.34 * math.sin(i * 0.45 + timeSec * 3.4).abs() +
                    0.22 * math.cos(i * 0.85 - timeSec * 2.1).abs())
                .clamp(0.08, 0.95);
        final bh = math.max(2.0, v * pr.height * 0.40 * specOnP);
        canvas.drawRRect(
          RRect.fromRectAndRadius(
            Rect.fromLTWH(pr.left + i * sw + 0.8, pr.bottom - bh,
                math.max(1.5, sw - 1.6), bh),
            const Radius.circular(2),
          ),
          Paint()..color = ps.primary.withValues(alpha: 0.44 * specOnP),
        );
      }
    }

    // Jacket morphing continuously Portrait <-> Landscape
    final artS = math.min(
      pr.width * (0.62 * (1 - landP) + 0.40 * landP),
      pr.height * (0.44 * (1 - landP) + 0.72 * landP),
    );
    final artX =
        pr.left + pr.width * (0.50 * (1 - landP) + 0.25 * landP) - artS * 0.5;
    final artY =
        pr.top + pr.height * (0.31 * (1 - landP) + 0.50 * landP) - artS * 0.5;
    final artRect = Rect.fromLTWH(artX, artY, artS, artS);
    canvas.drawRRect(
      RRect.fromRectAndRadius(artRect, Radius.circular(11 * u)),
      Paint()
        ..shader = LinearGradient(
          begin: Alignment.topLeft,
          end: Alignment.bottomRight,
          colors: [ps.primary, Color.lerp(ps.primary, ps.tertiary, 0.45)!],
        ).createShader(artRect),
    );

    final ctrlL = pr.left + 12 * u + (pr.width * 0.50 - 12 * u) * landP;
    final ctrlW = math.max(32.0, pr.right - 12 * u - ctrlL);
    final ty = pr.top + pr.height * (0.58 * (1 - landP) + 0.25 * landP);
    _drawText(canvas, title, Offset(ctrlL, ty), 9.5 * u, ps.onSurface,
        bold: true);
    _drawText(canvas, artist, Offset(ctrlL, ty + 12 * u), 7 * u,
        ps.onSurfaceVariant);

    // Real-time animated Seekbar: smooth WavySeek <-> Separated Waveform morph!
    final sy = ty + 29 * u;
    const prog = 0.46;
    final thumbX = ctrlL + ctrlW * prog;
    if (waveOnP < 0.99) {
      final alpha = 1.0 - waveOnP;
      canvas.drawLine(
        Offset(thumbX + 3.5 * u, sy),
        Offset(ctrlL + ctrlW, sy),
        Paint()
          ..strokeWidth = 2.6 * u
          ..strokeCap = StrokeCap.round
          ..color = ps.secondaryContainer.withValues(alpha: 0.85 * alpha),
      );
      final wavePath = Path();
      final actEnd = math.max(ctrlL, thumbX - 3.5 * u);
      const steps = 28;
      for (int i = 0; i <= steps; i++) {
        final f = i / steps;
        final x = ctrlL + (actEnd - ctrlL) * f;
        final env = math.min(f * 5, (1 - f) * 5).clamp(0.0, 1.0);
        final y = sy + math.sin(f * math.pi * 6 - timeSec * 4.2) * 2.0 * u * env;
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
          ..strokeWidth = 2.6 * u
          ..strokeCap = StrokeCap.round
          ..color = ps.primary.withValues(alpha: alpha),
      );
    }
    if (waveOnP > 0.01) {
      final barHMax = 11.0 * u * waveOnP;
      final baseOffset = (wavePosP - 1.0) * -2.8 * u;
      final baseY = sy + baseOffset;
      final count = sampleWave.length;
      final step = ctrlW / count;
      final bw = math.max(1.2, step * 0.58);
      for (int i = 0; i < count; i++) {
        final f = (i + 0.5) / count;
        final x = ctrlL + f * ctrlW - bw * 0.5;
        final a = sampleWave[i];
        final col = (f <= prog ? ps.primary : ps.onSurface.withValues(alpha: 0.28))
            .withValues(alpha: waveOnP);
        final upF = (1.0 - (wavePosP - 1.0).clamp(0.0, 1.0)).clamp(0.0, 1.0);
        final dnF = (1.0 - (1.0 - wavePosP).clamp(0.0, 1.0)).clamp(0.0, 1.0);
        if (upF > 0.02) {
          final bh = math.max(1.5, a * barHMax * upF);
          canvas.drawRRect(
            RRect.fromRectAndRadius(
                Rect.fromLTWH(x, baseY - 1.2 * u - bh, bw, bh),
                Radius.circular(bw * 0.5)),
            Paint()..color = col,
          );
        }
        if (dnF > 0.02) {
          final bh = math.max(1.5, a * barHMax * 0.7 * dnF);
          canvas.drawRRect(
            RRect.fromRectAndRadius(
                Rect.fromLTWH(x, baseY + 1.2 * u, bw, bh),
                Radius.circular(bw * 0.5)),
            Paint()..color = col.withValues(alpha: col.a * 0.65),
          );
        }
      }
    }
    // Vertical pill thumb
    canvas.drawRRect(
      RRect.fromRectAndRadius(
        Rect.fromCenter(
            center: Offset(thumbX, sy),
            width: 2.5 * u,
            height: lerpDouble(13.0, 18.0, waveOnP)! * u),
        Radius.circular(1.3 * u),
      ),
      Paint()..color = ps.primary,
    );

    // Transport Controls
    final cy = sy + 22 * u;
    final cx = ctrlL + ctrlW * 0.5;
    canvas.drawRRect(
      RRect.fromRectAndRadius(
          Rect.fromCenter(center: Offset(cx, cy), width: 22 * u, height: 22 * u),
          Radius.circular(7.5 * u)),
      Paint()..color = ps.primary,
    );
    canvas.drawCircle(
        Offset(cx - 23 * u, cy), 4.5 * u, Paint()..color = ps.secondaryContainer);
    canvas.drawCircle(
        Offset(cx + 23 * u, cy), 4.5 * u, Paint()..color = ps.secondaryContainer);

    if (playerDim > 0.01) {
      canvas.drawRect(
          pr, Paint()..color = Colors.black.withValues(alpha: 0.42 * playerDim));
    }
    canvas.drawRRect(
      frameR,
      Paint()
        ..style = PaintingStyle.stroke
        ..strokeWidth = 1.0
        ..color = ps.outlineVariant.withValues(alpha: 0.35),
    );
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
