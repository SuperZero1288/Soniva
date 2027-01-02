import 'dart:math' as math;

import 'package:flutter/gestures.dart';
import 'package:flutter/material.dart';
import 'package:flutter/physics.dart';

import 'engine.dart';
import 'models.dart';
import 'motion_kit.dart';
import 'settings.dart';

/// Formats FORM versions (`00.beta.6`, `01.beta.1-1`, `01.rl.0`, or legacy `00.02.000-beta.2`)
/// keeping the full version string in `base` (`FORM 00.beta.6` / `00.beta.6`) and a pure channel
/// tag in `chip` (`'beta'` for beta builds, `''` for `rl`/stable), matching `SonivaInstaller.cs`.
({String base, String chip}) splitFormVersionBadge(String raw,
    {bool omitPrefix = false}) {
  final clean = raw
      .trim()
      .replaceFirst(RegExp(r'^FORM[-\s]+', caseSensitive: false), '');
  String chip = '';
  final formMatch = RegExp(
    r'^[0-9]{2,}\.(beta|rl)\.(?:0|[1-9][0-9]*)(?:-[1-9][0-9]*)?$',
    caseSensitive: false,
  ).firstMatch(clean);
  if (formMatch != null) {
    final ch = formMatch.group(1)!.toLowerCase();
    chip = ch == 'beta' ? 'beta' : '';
  } else {
    final legacyMatch = RegExp(
      r'-(dev|alpha|beta|rc)(?:\.[0-9]+)?$',
      caseSensitive: false,
    ).firstMatch(clean);
    if (legacyMatch != null) {
      chip = legacyMatch.group(1)!.toLowerCase();
    }
  }
  final base = omitPrefix ? clean : 'FORM $clean';
  return (base: base, chip: chip);
}

/// Centered frosted-backdrop popup Setup Wizard & Update Complete overlay:
/// - Smooth 2-pass blurred backdrop over live Soniva window
/// - Welcome (`ようこそ`), Ready (`準備完了`), and Update Complete (`更新完了`) match
///   the Windows WPF installer (`SonivaInstaller.cs`) 1:1
/// - Middle steps port mobile `SetupActivity.kt` cleanly (minus Android-only permissions/launcher)
class SonivaSetupPopup extends StatefulWidget {
  final SonivaStore store;
  final LaunchOverlay kind;
  final SonivaScheme cs;
  final bool skippable;

  const SonivaSetupPopup({
    super.key,
    required this.store,
    required this.kind,
    required this.cs,
    this.skippable = false,
  });

  @override
  State<SonivaSetupPopup> createState() => _SonivaSetupPopupState();
}

class _SonivaSetupPopupState extends State<SonivaSetupPopup>
    with SingleTickerProviderStateMixin {
  static const int _kLastStep = 7; // 0=Welcome, 1..6=Steps, 7=Ready

  late final AnimationController _enterCtrl = AnimationController(
    vsync: this,
    duration: const Duration(milliseconds: 360),
  )..forward();

  late int _step = widget.kind == LaunchOverlay.updateComplete ? _kLastStep : 0;
  bool _forward = true;
  late final _dcNameCtrl =
      TextEditingController(text: widget.store.state.prefs.dcActName);

  @override
  void dispose() {
    _enterCtrl.dispose();
    _dcNameCtrl.dispose();
    super.dispose();
  }

  void _goTo(int next) {
    final target = next.clamp(0, _kLastStep);
    if (target == _step) return;
    setState(() {
      _forward = target > _step;
      _step = target;
    });
  }

  Future<void> _finish() async {
    await _enterCtrl.reverse();
    if (!mounted) return;
    widget.store.dismissLaunchOverlay(markSetupDone: true);
  }

  @override
  Widget build(BuildContext context) {
    final cs = widget.cs;
    final size = MediaQuery.sizeOf(context);
    final cardW = (size.width - 56).clamp(520.0, 820.0);
    final cardH = (size.height - 96).clamp(440.0, 560.0);
    final isUpdate = widget.kind == LaunchOverlay.updateComplete;
    final showStepper = !isUpdate && _step > 0 && _step < _kLastStep;

    return AnimatedBuilder(
      animation: _enterCtrl,
      builder: (_, child) {
        final t = Curves.easeOutCubic.transform(_enterCtrl.value);
        final blurSig = quantizeBlurSigma(10.5 * t, maxSigma: 10.5);
        return Stack(
          fit: StackFit.expand,
          children: [
            // Single-pass smooth blurred backdrop (<= 10.5 -> zero pixel blocks, 2x+ lighter CPU/GPU!)
            // (absorbs pointer events so background dock cannot be accidentally clicked!)
            GestureDetector(
              behavior: HitTestBehavior.opaque,
              onTap: () {},
              child: blurSig > 0.0
                  ? ClipRect(
                      child: BackdropFilter(
                        filter: buildSmoothBlurFilter(blurSig),
                        child: ColoredBox(
                          color: Colors.black.withValues(alpha: 0.44 * t),
                        ),
                      ),
                    )
                  : ColoredBox(color: Colors.black.withValues(alpha: 0.44 * t)),
            ),

            // Centered Rounded M3 Expressive Popup Card
            Center(
              child: Opacity(
                opacity: t.clamp(0.0, 1.0),
                child: Transform.scale(
                  scale: 0.92 + 0.08 * t,
                  child: child,
                ),
              ),
            ),
          ],
        );
      },
      child: Container(
        key: const Key('setup_popup_card'),
        width: cardW,
        height: cardH,
        decoration: BoxDecoration(
          color: cs.surface,
          borderRadius: BorderRadius.circular(cs.cardRadius),
          boxShadow: [
            BoxShadow(
              color: Colors.black.withValues(alpha: 0.52),
              blurRadius: 36,
              offset: const Offset(0, 14),
            ),
          ],
        ),
        child: ClipRRect(
          borderRadius: BorderRadius.circular(cs.cardRadius),
          child: Column(
            children: [
              // Unified Popup Top Header (Logo + StepIndicator + Optional Skip)
              Padding(
                padding: const EdgeInsets.fromLTRB(24, 16, 20, 6),
                child: Row(
                  children: [
                    const SonivaLogo(size: 22),
                    const SizedBox(width: 9),
                    Text(
                      'Soniva',
                      style: TextStyle(
                        fontFamily: kFontSans,
                        fontSize: 14,
                        fontWeight: FontWeight.w600,
                        color: cs.onSurface,
                      ),
                    ),
                    const SizedBox(width: 16),
                    AnimatedOpacity(
                      duration: const Duration(milliseconds: 220),
                      opacity: showStepper ? 1.0 : 0.0,
                      child: _StepDotIndicator(
                        count: 6,
                        active: (_step - 1).clamp(0, 5),
                        cs: cs,
                      ),
                    ),
                    const Spacer(),
                    if (widget.skippable && !isUpdate && _step < _kLastStep)
                      M3PillButton(
                        label: '完了へスキップ',
                        tonal: true,
                        cs: cs,
                        padding: const EdgeInsets.symmetric(
                            horizontal: 13, vertical: 6),
                        onTap: () => _goTo(_kLastStep),
                      ),
                  ],
                ),
              ),

              // Main Animated Step Stage (non-overlapping eased symmetric transition!)
              Expanded(
                child: SonivaTransitionSwitcher(
                  pageKey: isUpdate ? 'update_complete' : 'setup_step_$_step',
                  forward: _forward,
                  duration: const Duration(milliseconds: 460),
                  slidePx: 140.0,
                  maxBlur: 7.0,
                  child: isUpdate
                      ? _buildFinishHero(cs, isUpdate: true)
                      : _buildStepBody(_step, cs),
                ),
              ),

              // Bottom Back / Next Footer Bar (middle steps only)
              if (showStepper)
                Padding(
                  padding: const EdgeInsets.fromLTRB(24, 8, 24, 18),
                  child: Row(
                    children: [
                      M3PillButton(
                        label: '戻る',
                        icon: Icons.arrow_back_rounded,
                        tonal: true,
                        cs: cs,
                        onTap: () => _goTo(_step - 1),
                      ),
                      const Spacer(),
                      Text(
                        '$_step / 6',
                        style: TextStyle(
                          fontFamily: kFontMono,
                          fontSize: 12,
                          color: cs.onSurfaceVariant,
                        ),
                      ),
                      const SizedBox(width: 14),
                      M3PillButton(
                        label: _step == 6 ? '仕上げへ' : '次へ',
                        icon: Icons.arrow_forward_rounded,
                        primary: true,
                        cs: cs,
                        onTap: () => _goTo(_step + 1),
                      ),
                    ],
                  ),
                ),
            ],
          ),
        ),
      ),
    );
  }

  Widget _buildStepBody(int step, SonivaScheme cs) => switch (step) {
        0 => _buildWelcomeHero(cs),
        1 => _buildThemeColorStep(cs),
        2 => _buildPlayerThemeStep(cs),
        3 => _buildPlaybackStep(cs),
        4 => _buildServiceModeStep(cs),
        5 => _buildAccountStep(cs),
        6 => _buildDiscordStep(cs),
        _ => _buildFinishHero(cs, isUpdate: false),
      };

  // ==========================================================================
  // Step 0: Welcome Hero — 1:1 with SonivaInstaller.cs BuildWelcomeView()
  // ==========================================================================

  Widget _buildWelcomeHero(SonivaScheme cs) {
    final ver = widget.store.state.version;
    return Padding(
      padding: const EdgeInsets.fromLTRB(28, 6, 32, 24),
      child: Row(
        children: [
          // Left 47%: Monochrome rotating 10-lobe MorphBlob + Logo-only mark (no welcome text!)
          Expanded(
            flex: 47,
            child: Center(
              child: MorphBlob(
                colorA: cs.dark
                    ? const Color(0xFF28282E)
                    : cs.surfaceHigh,
                colorB: cs.dark
                    ? const Color(0xFF17171B)
                    : cs.surfaceContainer,
                rimColor: cs.outlineVariant.withValues(alpha: 0.45),
                lobes: 10,
                size: 274,
                child: SonivaLogo(
                  size: 106,
                  framed: false,
                  scallopColor: cs.dark
                      ? const Color(0xFFDCDCE6)
                      : cs.onSurface,
                  playColor: cs.dark
                      ? const Color(0xFF16161B)
                      : cs.surface,
                ),
              ),
            ),
          ),
          const SizedBox(width: 12),
          // Right 53%: Headline + subtitle + giant M3E "開始" pill CTA
          Expanded(
            flex: 53,
            child: Column(
              mainAxisAlignment: MainAxisAlignment.center,
              children: [
                Text(
                  'Soniva へようこそ',
                  textAlign: TextAlign.center,
                  style: TextStyle(
                    fontFamily: kFontSans,
                    fontSize: 25,
                    fontWeight: FontWeight.w700,
                    color: cs.onSurface,
                  ),
                ),
                const SizedBox(height: 10),
                Text(
                  'YouTube Music・SoundCloud・ローカル音楽を\n洗練されたデザインで。',
                  textAlign: TextAlign.center,
                  style: TextStyle(
                    fontFamily: kFontSans,
                    fontSize: 13.5,
                    height: 1.5,
                    color: cs.onSurfaceVariant,
                  ),
                ),
                const SizedBox(height: 24),
                _buildHeroPillCta(
                  label: '開始',
                  icon: Icons.play_arrow_rounded,
                  width: 218,
                  cs: cs,
                  onTap: () => _goTo(1),
                ),
                const SizedBox(height: 18),
                Text(
                  '${widget.store.state.os} • FORM $ver',
                  style: TextStyle(
                    fontFamily: kFontMono,
                    fontSize: 11.5,
                    color: cs.outline,
                  ),
                ),
              ],
            ),
          ),
        ],
      ),
    );
  }

  // ==========================================================================
  // Step 7 / Update Complete: 1:1 with SonivaInstaller.cs BuildFinishView()
  // ==========================================================================

  Widget _buildFinishHero(SonivaScheme cs, {required bool isUpdate}) {
    final store = widget.store;
    final prefs = store.state.prefs;
    final curVer = store.state.version;
    final prevVer = store.setupPrevVersion.isNotEmpty
        ? store.setupPrevVersion
        : curVer;

    final modeSummary = switch (prefs.serviceMode) {
      0 => 'モード切替',
      2 => prefs.singleService == 1 ? 'SoundCloud のみ' : 'YouTube Music のみ',
      _ => 'すべて混ぜる',
    };
    final summaryParts = <String>[
      modeSummary,
      if (prefs.serviceMode != 2 || prefs.singleService == 0) 'YouTube Music',
      if (prefs.serviceMode != 2 || prefs.singleService == 1) 'SoundCloud',
      if (prefs.localMediaEnabled) 'ローカル',
      if (prefs.dcRpc) 'Discord RPC',
    ];

    // Match installer screenshot warm gradient blob for Update Complete & soft accent-graphite for Ready
    final blobA = isUpdate
        ? Color.lerp(const Color(0xFF5D2F45), cs.primaryContainer, 0.25)!
        : Color.lerp(cs.primaryContainer, cs.surfaceHigh, 0.35)!;
    final blobB = isUpdate
        ? Color.lerp(const Color(0xFF4A2E2A), cs.tertiaryContainer, 0.25)!
        : Color.lerp(cs.tertiaryContainer, cs.surfaceContainer, 0.45)!;

    return Padding(
      padding: const EdgeInsets.fromLTRB(28, 6, 32, 24),
      child: Row(
        children: [
          // Left 47%: Rotating 10-lobe MorphBlob w/ centered "更新完了" or "準備完了"
          Expanded(
            flex: 47,
            child: Center(
              child: MorphBlob(
                colorA: blobA,
                colorB: blobB,
                lobes: 10,
                size: 274,
                child: Text(
                  isUpdate ? '更新完了' : '準備完了',
                  style: const TextStyle(
                    fontFamily: kFontSans,
                    fontSize: 30,
                    fontWeight: FontWeight.w700,
                    color: Colors.white,
                  ),
                ),
              ),
            ),
          ),
          const SizedBox(width: 12),
          // Right 53%: FORM Version Stadium Pill + "さあ、音楽を楽しみましょう" + "音楽を聴く" CTA
          Expanded(
            flex: 53,
            child: Column(
              mainAxisAlignment: MainAxisAlignment.center,
              children: [
                _buildVersionBadgePill(
                  fromVer: isUpdate ? prevVer : null,
                  toVer: curVer,
                  cs: cs,
                ),
                const SizedBox(height: 18),
                Text(
                  'さあ、音楽を楽しみましょう',
                  textAlign: TextAlign.center,
                  style: TextStyle(
                    fontFamily: kFontSans,
                    fontSize: 22.5,
                    fontWeight: FontWeight.w700,
                    color: cs.onSurface,
                  ),
                ),
                const SizedBox(height: 22),
                _buildHeroPillCta(
                  label: '音楽を聴く',
                  icon: Icons.play_arrow_rounded,
                  width: 236,
                  cs: cs,
                  onTap: _finish,
                ),
                const SizedBox(height: 18),
                Text(
                  summaryParts.join(' • '),
                  textAlign: TextAlign.center,
                  style: TextStyle(
                    fontFamily: kFontSans,
                    fontSize: 12,
                    color: cs.outline,
                  ),
                ),
              ],
            ),
          ),
        ],
      ),
    );
  }

  // ==========================================================================
  // Middle Steps 1..6 (Porting mobile SetupActivity.kt steps cleanly)
  // ==========================================================================

  Widget _buildStepSplit({
    required IconData icon,
    required String title,
    required String subtitle,
    required SonivaScheme cs,
    Widget? leftExtra,
    required Widget rightCard,
  }) {
    return Padding(
      padding: const EdgeInsets.fromLTRB(26, 8, 26, 8),
      child: Row(
        crossAxisAlignment: CrossAxisAlignment.stretch,
        children: [
          Expanded(
            flex: 41,
            child: Column(
              mainAxisAlignment: MainAxisAlignment.center,
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Row(
                  children: [
                    _ScallopIconBadge(
                      icon: icon,
                      bg: cs.primaryContainer,
                      fg: cs.onPrimaryContainer,
                    ),
                    const SizedBox(width: 12),
                    Expanded(
                      child: Text(
                        title,
                        style: TextStyle(
                          fontFamily: kFontSans,
                          fontSize: 20,
                          fontWeight: FontWeight.w700,
                          color: cs.onSurface,
                        ),
                      ),
                    ),
                  ],
                ),
                const SizedBox(height: 10),
                Text(
                  subtitle,
                  style: TextStyle(
                    fontFamily: kFontSans,
                    fontSize: 13,
                    height: 1.5,
                    color: cs.onSurfaceVariant,
                  ),
                ),
                if (leftExtra != null) ...[
                  const SizedBox(height: 14),
                  leftExtra,
                ],
              ],
            ),
          ),
          const SizedBox(width: 18),
          Expanded(
            flex: 59,
            child: Container(
              decoration: BoxDecoration(
                color: cs.surfaceContainer,
                borderRadius: BorderRadius.circular(24),
              ),
              child: ClipRRect(
                borderRadius: BorderRadius.circular(24),
                child: SmoothDesktopScroll(
                  fadeSurface: cs.surfaceContainer,
                  fadeStart: 12,
                  fadeEnd: 24,
                  padding: const EdgeInsets.all(18),
                  child: rightCard,
                ),
              ),
            ),
          ),
        ],
      ),
    );
  }

  Widget _buildThemeColorStep(SonivaScheme cs) {
    final store = widget.store;
    final prefs = store.state.prefs;
    final isEv = AppThemeStyle.isEverything(prefs.appTheme);
    return _buildStepSplit(
      icon: Icons.palette_rounded,
      title: 'テーマカラー',
      subtitle: '全体のデザインスタイル、ライト・ダークの切り替え、自動配色を選べます。',
      cs: cs,
      leftExtra: _buildMiniThemePreviewBox(cs, prefs),
      rightCard: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          _subLabel('デザインスタイル', cs),
          const SizedBox(height: 8),
          M3ConnectedGroup(
            labels: AppThemeStyle.pickerLabels,
            selected: AppThemeStyle.pickerIndex(prefs.appTheme),
            cs: cs,
            onSelect: (i) =>
                store.setPref('app_theme', AppThemeStyle.fromPickerIndex(i)),
          ),
          CollapsibleSection(
            expanded: isEv,
            child: Padding(
              padding: const EdgeInsets.only(top: 10),
              child: _toggleRow(
                'ドットを手前に表示（色反転）',
                'PC限定・Everything のドットを画面最前面に固定し背後の色を反転',
                prefs.desktopEvForegroundInvertDots,
                cs,
                (v) => store.setPref('desktop_ev_foreground_invert_dots', v),
              ),
            ),
          ),
          const SizedBox(height: 14),
          _subLabel('テーマモード', cs),
          const SizedBox(height: 8),
          M3ConnectedGroup(
            labels: const ['ライト', 'ダーク', '自動'],
            selected: switch (prefs.themeMode) { 1 => 0, 2 => 1, _ => 2 },
            cs: cs,
            onSelect: (i) => store.setPref(
                'theme_mode', switch (i) { 0 => 1, 1 => 2, _ => 0 }),
          ),
          CollapsibleSection(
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
                      height: 26,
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
                          fontSize: 12,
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
            expanded: !isEv,
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                const SizedBox(height: 14),
                _toggleRow(
                  'アートワークの色を使う',
                  'ジャケットの色でアプリ全体を自動配色',
                  prefs.dynPlayer,
                  cs,
                  (v) => store.setPref('dyn_player', v),
                ),
                CollapsibleSection(
                  expanded: !prefs.dynPlayer,
                  child: Padding(
                    padding: const EdgeInsets.only(top: 10, bottom: 4),
                    child: Column(
                      crossAxisAlignment: CrossAxisAlignment.start,
                      children: [
                        _subLabel('アクセントカラー', cs),
                        const SizedBox(height: 8),
                        Wrap(
                          spacing: 8,
                          runSpacing: 8,
                          children: [
                            for (final (_, argb) in kSeedPalette)
                              Builder(builder: (_) {
                                final sel = prefs.seed == argb;
                                return SpringPress(
                                  scaleTo: 0.86,
                                  onTap: () => store.setPref('seed', argb),
                                  child: AnimatedContainer(
                                    duration: const Duration(milliseconds: 260),
                                    width: 34,
                                    height: 34,
                                    padding: EdgeInsets.all(sel ? 2.5 : 0),
                                    decoration: BoxDecoration(
                                      shape: BoxShape.circle,
                                      border: Border.all(
                                        color: sel
                                            ? cs.onSurface
                                            : Colors.transparent,
                                        width: 2,
                                      ),
                                    ),
                                    child: DecoratedBox(
                                      decoration: BoxDecoration(
                                        color: Color(argb),
                                        shape: BoxShape.circle,
                                      ),
                                      child: sel
                                          ? const Icon(Icons.check_rounded,
                                              size: 16, color: Colors.white)
                                          : null,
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
          const SizedBox(height: 8),
          _toggleRow(
            'マテリアルブラー',
            'タブや再生バーにすりガラス透過ブラーを適用',
            prefs.blur,
            cs,
            (v) => store.setPref('blur', v),
          ),
        ],
      ),
    );
  }

  Widget _buildMiniThemePreviewBox(SonivaScheme cs, PrefsData prefs) {
    return Container(
      padding: const EdgeInsets.all(12),
      decoration: BoxDecoration(
        color: cs.surfaceContainer,
        borderRadius: BorderRadius.circular(18),
      ),
      child: Row(
        children: [
          Container(
            width: 44,
            height: 44,
            decoration: BoxDecoration(
              gradient: LinearGradient(
                colors: [cs.primary, cs.tertiary],
                begin: Alignment.topLeft,
                end: Alignment.bottomRight,
              ),
              borderRadius: BorderRadius.circular(12),
            ),
            child: Icon(Icons.music_note_rounded, color: cs.onPrimary, size: 22),
          ),
          const SizedBox(width: 10),
          Expanded(
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Text(
                  prefs.dynPlayer ? 'アートワーク配色' : 'シードカラー配色',
                  style: TextStyle(
                    fontFamily: kFontSans,
                    fontSize: 13,
                    fontWeight: FontWeight.w600,
                    color: cs.onSurface,
                  ),
                ),
                Text(
                  '${AppThemeStyle.label(prefs.appTheme)} • ${cs.dark ? 'ダーク' : 'ライト'} • ブラー${prefs.blur ? 'ON' : 'OFF'}',
                  style: TextStyle(
                    fontFamily: kFontSans,
                    fontSize: 11.5,
                    color: cs.onSurfaceVariant,
                  ),
                ),
              ],
            ),
          ),
        ],
      ),
    );
  }

  Widget _buildPlayerThemeStep(SonivaScheme cs) {
    final store = widget.store;
    final prefs = store.state.prefs;
    return _buildStepSplit(
      icon: Icons.graphic_eq_rounded,
      title: '再生画面とホーム',
      subtitle: '波形シークバーやオーディオスペクトラム、ホームの見た目を好みに合わせましょう。',
      cs: cs,
      rightCard: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          _subLabel('ジャケット表示', cs),
          const SizedBox(height: 6),
          M3ConnectedGroup(
            labels: PlayerThemeStyle.labels,
            selected: prefs.playerArtTheme.clamp(0, 3),
            cs: cs,
            onSelect: (i) => store.setPref('player_art_theme', i),
          ),
          const SizedBox(height: 12),
          _subLabel('コントロール', cs),
          const SizedBox(height: 6),
          M3ConnectedGroup(
            labels: PlayerThemeStyle.labels,
            selected: prefs.playerCtrlTheme.clamp(0, 3),
            cs: cs,
            onSelect: (i) => store.setPref('player_ctrl_theme', i),
          ),
          const SizedBox(height: 12),
          _toggleRow(
            'シークバーに音量波形を表示',
            '曲の音量変化に合わせた分離型波形を表示',
            prefs.seekWaveform,
            cs,
            (v) => store.setPref('seek_waveform', v),
          ),
          CollapsibleSection(
            expanded: prefs.seekWaveform,
            child: Padding(
              padding: const EdgeInsets.only(top: 6, bottom: 8),
              child: M3ConnectedGroup(
                labels: const ['上側のみ', '下側のみ', '両方'],
                selected: prefs.seekWaveformPos.clamp(0, 2),
                cs: cs,
                onSelect: (i) => store.setPref('seek_waveform_pos', i),
              ),
            ),
          ),
          buildSpectrumSettingsSection(store: store, cs: cs),
          const SizedBox(height: 12),
          _subLabel('カテゴリの背景', cs),
          const SizedBox(height: 6),
          M3ConnectedGroup(
            labels: const ['グレー', 'アクセント', 'なし'],
            selected: homeCategoryBgToUiIndex(prefs.homeCategoryBg),
            cs: cs,
            onSelect: (i) =>
                store.setPref('home_category_bg', uiIndexToHomeCategoryBg(i)),
          ),
          const SizedBox(height: 12),
          _subLabel('スピードダイヤル縦の列数', cs),
          const SizedBox(height: 6),
          M3ConnectedGroup(
            labels: const ['1列', '2列', '3列', '4列'],
            selected: (prefs.speedDialRows.clamp(1, 4) - 1),
            cs: cs,
            onSelect: (i) => store.setPref('speed_dial_rows', i + 1),
          ),
        ],
      ),
    );
  }

  Widget _buildPlaybackStep(SonivaScheme cs) {
    final store = widget.store;
    final prefs = store.state.prefs;
    return _buildStepSplit(
      icon: Icons.headphones_rounded,
      title: '再生と動作',
      subtitle: 'DSEE 高音質補完や音量の平均化、歌詞の表示スタイルを設定します。',
      cs: cs,
      rightCard: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          _toggleRow(
            'DSEE 高音質補完',
            '圧縮音源の失われた高音域をリアルタイム補完',
            prefs.dseeEnabled,
            cs,
            (v) => store.setPref('dsee_enabled', v),
          ),
          CollapsibleSection(
            expanded: prefs.dseeEnabled,
            child: Padding(
              padding: const EdgeInsets.only(top: 6, bottom: 8),
              child: M3ConnectedGroup(
                labels: const ['ナチュラル', 'クリア', 'ダイナミック'],
                selected: prefs.dseeMode.clamp(0, 2),
                cs: cs,
                onSelect: (i) => store.setPref('dsee_mode', i),
              ),
            ),
          ),
          _toggleRow(
            '音量の平均化',
            '曲ごとの音量差を自動で整えます',
            prefs.normalizeAudio,
            cs,
            (v) => store.setPref('normalize_audio', v),
          ),
          _toggleRow(
            'アウトロ後の空白をスキップ',
            '曲末の長い無音を自動で飛ばします',
            prefs.skipOutroSilence,
            cs,
            (v) => store.setPref('skip_outro_silence', v),
          ),
          const SizedBox(height: 8),
          _subLabel('ダブルタップのスキップ秒数', cs),
          const SizedBox(height: 6),
          M3ConnectedGroup(
            labels: const ['5秒', '10秒', '15秒'],
            selected: switch (prefs.seekStepSec) { 10 => 1, 15 => 2, _ => 0 },
            cs: cs,
            onSelect: (i) => store.setPref(
                'seek_step_sec', switch (i) { 1 => 10, 2 => 15, _ => 5 }),
          ),
          const SizedBox(height: 10),
          _toggleRow(
            '歌詞を中央揃えにする',
            '',
            prefs.lyricsCenterAlign,
            cs,
            (v) => store.setPref('lyrics_center_align', v),
          ),
          const SizedBox(height: 6),
          _subLabel('歌詞の文字サイズ', cs),
          const SizedBox(height: 6),
          M3ConnectedGroup(
            labels: const ['小', '標準', '大', '特大'],
            selected: prefs.lyricsFontSize.clamp(0, 3),
            cs: cs,
            onSelect: (i) => store.setPref('lyrics_font_size', i),
          ),
          const SizedBox(height: 8),
          _toggleRow(
            'タスクキルで再生を停止',
            'アプリ終了時に再生エンジンを即座に終了します',
            prefs.stopOnTaskKill,
            cs,
            (v) => store.setPref('stop_on_task_kill', v),
          ),
        ],
      ),
    );
  }

  Widget _buildServiceModeStep(SonivaScheme cs) {
    final store = widget.store;
    final prefs = store.state.prefs;

    Widget choiceCard(int mode, String title, String desc) {
      final sel = prefs.serviceMode == mode;
      return Padding(
        padding: const EdgeInsets.only(bottom: 8),
        child: SpringPress(
          scaleTo: 0.985,
          onTap: () => store.setPref('service_mode', mode),
          child: AnimatedContainer(
            duration: const Duration(milliseconds: 200),
            padding: const EdgeInsets.all(14),
            decoration: BoxDecoration(
              color: sel ? cs.primaryContainer : cs.surfaceHigh,
              borderRadius: BorderRadius.circular(18),
            ),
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
                          color: sel ? cs.onPrimaryContainer : cs.onSurface,
                        ),
                      ),
                      const SizedBox(height: 2),
                      Text(
                        desc,
                        style: TextStyle(
                          fontFamily: kFontSans,
                          fontSize: 12,
                          color: sel
                              ? cs.onPrimaryContainer.withValues(alpha: 0.8)
                              : cs.onSurfaceVariant,
                        ),
                      ),
                    ],
                  ),
                ),
                if (sel)
                  Icon(Icons.check_circle_rounded,
                      size: 20, color: cs.onPrimaryContainer),
              ],
            ),
          ),
        ),
      );
    }

    return _buildStepSplit(
      icon: Icons.library_music_rounded,
      title: '音楽サービスの使い方',
      subtitle: 'YouTube Music と SoundCloud をどう表示するか選べます。',
      cs: cs,
      rightCard: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          choiceCard(1, 'すべて混ぜる（おすすめ）', 'YouTube Music と SoundCloud をシームレスに統合'),
          choiceCard(0, 'モード切替', 'ホームや検索でサービスを切り替えて利用'),
          choiceCard(2, 'どちらかに絞る', '片方のサービスだけを表示'),
          CollapsibleSection(
            expanded: prefs.serviceMode == 2,
            child: Padding(
              padding: const EdgeInsets.only(top: 4, bottom: 10),
              child: M3ConnectedGroup(
                labels: const ['YouTube Music', 'SoundCloud'],
                selected: prefs.singleService.clamp(0, 1),
                cs: cs,
                onSelect: (i) => store.setPref('single_service', i),
              ),
            ),
          ),
          const SizedBox(height: 4),
          _toggleRow(
            'ローカルメディアを使用',
            'PC 内の FLAC / MP3 / WAV ファイルをライブラリに表示',
            prefs.localMediaEnabled,
            cs,
            (v) => store.setPref('local_media_enabled', v),
          ),
        ],
      ),
    );
  }

  Widget _buildAccountStep(SonivaScheme cs) {
    final store = widget.store;
    return _buildStepSplit(
      icon: Icons.account_circle_rounded,
      title: 'アカウント連携',
      subtitle: 'ブラウザからログインすると高音質ストリームやプレイリスト・高評価が同期されます。後から設定でも連携できます。',
      cs: cs,
      rightCard: AccountLoginCards(store: store, cs: cs, compact: true),
    );
  }

  Widget _buildDiscordStep(SonivaScheme cs) {
    final store = widget.store;
    final prefs = store.state.prefs;
    final actLabel = switch (prefs.dcActMode) {
      1 => 'サカナクション',
      2 => prefs.dcActName.isNotEmpty ? prefs.dcActName : 'Soniva',
      _ => 'Soniva・YTM',
    };
    return _buildStepSplit(
      icon: Icons.headset_mic_rounded,
      title: 'Discord 連携',
      subtitle: 'PC の Discord クライアントに、今聴いている曲の Rich Presence を自動表示できます。',
      cs: cs,
      leftExtra: Container(
        padding: const EdgeInsets.all(12),
        decoration: BoxDecoration(
          color: const Color(0xFF1E1F22),
          borderRadius: BorderRadius.circular(16),
          border: Border.all(color: const Color(0xFF2B2D31)),
        ),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Text(
              'Listening to $actLabel',
              style: const TextStyle(
                fontFamily: kFontSans,
                fontSize: 11,
                fontWeight: FontWeight.w600,
                color: Color(0xFFB5BAC1),
              ),
            ),
            const SizedBox(height: 6),
            const Text(
              '新宝島',
              style: TextStyle(
                fontFamily: kFontSans,
                fontSize: 13.5,
                fontWeight: FontWeight.w600,
                color: Color(0xFFF2F3F5),
              ),
            ),
            const Text(
              'サカナクション',
              style: TextStyle(
                fontFamily: kFontSans,
                fontSize: 11.5,
                color: Color(0xFFB5BAC1),
              ),
            ),
            CollapsibleSection(
              expanded: prefs.dcBtnYtm,
              child: Container(
                width: double.infinity,
                margin: const EdgeInsets.only(top: 8),
                padding:
                    const EdgeInsets.symmetric(horizontal: 10, vertical: 6),
                decoration: BoxDecoration(
                  color: const Color(0xFF4E5058),
                  borderRadius: BorderRadius.circular(7),
                ),
                alignment: Alignment.center,
                child: const Text(
                  'YouTube Musicで聴く',
                  style: TextStyle(
                    fontFamily: kFontSans,
                    fontSize: 11,
                    fontWeight: FontWeight.w600,
                    color: Color(0xFFF2F3F5),
                  ),
                ),
              ),
            ),
          ],
        ),
      ),
      rightCard: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          _toggleRow(
            'Discord 連携を有効にする',
            'ローカル Discord IPC 経由で Rich Presence を表示',
            prefs.dcRpc,
            cs,
            (v) => store.setPref('dc_rpc', v),
          ),
          CollapsibleSection(
            expanded: prefs.dcRpc,
            child: Padding(
              padding: const EdgeInsets.only(top: 10),
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  _subLabel('アクティビティ名', cs),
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
                      padding: const EdgeInsets.only(top: 8),
                      child: Row(
                        children: [
                          Expanded(
                            child: Container(
                              padding:
                                  const EdgeInsets.symmetric(horizontal: 12),
                              decoration: BoxDecoration(
                                color: cs.surfaceHigh,
                                borderRadius: BorderRadius.circular(14),
                              ),
                              child: TextField(
                                controller: _dcNameCtrl,
                                style: TextStyle(
                                    fontFamily: kFontSans,
                                    fontSize: 13.5,
                                    color: cs.onSurface),
                                decoration: InputDecoration(
                                  border: InputBorder.none,
                                  hintText: 'カスタムアクティビティ名…',
                                  hintStyle: TextStyle(
                                      fontFamily: kFontSans,
                                      color: cs.onSurfaceVariant),
                                ),
                              ),
                            ),
                          ),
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
                  _toggleRow(
                    '「YouTube Musicで聴く」ボタン',
                    'YTM 再生時にリンクボタンを表示',
                    prefs.dcBtnYtm,
                    cs,
                    (v) => store.setPref('dc_btn_ytm', v),
                  ),
                  _toggleRow(
                    '「SoundCloudで聴く」ボタン',
                    'SC 再生時にリンクボタンを表示',
                    prefs.dcBtnSc,
                    cs,
                    (v) => store.setPref('dc_btn_sc', v),
                  ),
                ],
              ),
            ),
          ),
        ],
      ),
    );
  }

  // ==========================================================================
  // Installer-Matched Shared Primitives
  // ==========================================================================

  Widget _buildHeroPillCta({
    required String label,
    required IconData icon,
    required double width,
    required SonivaScheme cs,
    required VoidCallback onTap,
  }) {
    return SpringPress(
      scaleTo: 0.94,
      onTap: onTap,
      child: Container(
        width: width,
        height: 66,
        decoration: BoxDecoration(
          color: cs.primary,
          borderRadius: BorderRadius.circular(33),
          boxShadow: [
            BoxShadow(
              color: cs.primary.withValues(alpha: 0.34),
              blurRadius: 18,
              offset: const Offset(0, 7),
            ),
          ],
        ),
        child: Row(
          mainAxisAlignment: MainAxisAlignment.center,
          children: [
            Icon(icon, size: 24, color: cs.onPrimary),
            const SizedBox(width: 8),
            Text(
              label,
              style: TextStyle(
                fontFamily: kFontSans,
                fontSize: 18,
                fontWeight: FontWeight.w700,
                color: cs.onPrimary,
              ),
            ),
          ],
        ),
      ),
    );
  }

  Widget _buildVersionBadgePill({
    String? fromVer,
    required String toVer,
    required SonivaScheme cs,
  }) {
    final nextB = splitFormVersionBadge(toVer, omitPrefix: fromVer != null);
    final prevB = fromVer != null ? splitFormVersionBadge(fromVer) : null;

    Widget chip(String txt, bool muted) => Container(
          margin: const EdgeInsets.only(left: 6),
          padding: const EdgeInsets.symmetric(horizontal: 8, vertical: 2),
          decoration: BoxDecoration(
            color: muted ? cs.surfaceHighest : cs.primaryContainer,
            borderRadius: BorderRadius.circular(99),
          ),
          child: Text(
            txt,
            style: TextStyle(
              fontFamily: kFontMono,
              fontSize: 9.5,
              fontWeight: FontWeight.w700,
              color: muted ? cs.onSurfaceVariant : cs.onPrimaryContainer,
            ),
          ),
        );

    return Container(
      height: 36,
      padding: const EdgeInsets.symmetric(horizontal: 14),
      decoration: BoxDecoration(
        color: cs.surfaceHigh,
        borderRadius: BorderRadius.circular(18),
        border: Border.all(color: cs.outlineVariant.withValues(alpha: 0.4)),
      ),
      child: FittedBox(
        fit: BoxFit.scaleDown,
        child: Row(
          mainAxisSize: MainAxisSize.min,
          children: [
            if (prevB != null) ...[
              Text(
                prevB.base,
                style: TextStyle(
                  fontFamily: kFontMono,
                  fontSize: 12,
                  fontWeight: FontWeight.w500,
                  color: cs.onSurfaceVariant,
                ),
              ),
              if (prevB.chip.isNotEmpty) chip(prevB.chip, true),
              Padding(
                padding: const EdgeInsets.symmetric(horizontal: 8),
                child: Text(
                  '→',
                  style: TextStyle(
                    fontFamily: kFontSans,
                    fontSize: 13,
                    fontWeight: FontWeight.w600,
                    color: cs.outline,
                  ),
                ),
              ),
            ],
            Text(
              nextB.base,
              style: TextStyle(
                fontFamily: kFontMono,
                fontSize: 12,
                fontWeight: FontWeight.w700,
                color: cs.primary,
              ),
            ),
            if (nextB.chip.isNotEmpty) chip(nextB.chip, false),
          ],
        ),
      ),
    );
  }

  Widget _subLabel(String text, SonivaScheme cs) => Text(
        text,
        style: TextStyle(
          fontFamily: kFontSans,
          fontSize: 12.5,
          fontWeight: FontWeight.w600,
          color: cs.onSurfaceVariant,
        ),
      );

  Widget _toggleRow(
    String title,
    String subtitle,
    bool val,
    SonivaScheme cs,
    ValueChanged<bool> onChanged,
  ) {
    return Padding(
      padding: const EdgeInsets.symmetric(vertical: 4),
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
                    fontSize: 14,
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
          const SizedBox(width: 10),
          M3Switch(value: val, cs: cs, onChanged: onChanged),
        ],
      ),
    );
  }
}

class _StepDotIndicator extends StatelessWidget {
  final int count;
  final int active;
  final SonivaScheme cs;

  const _StepDotIndicator({
    required this.count,
    required this.active,
    required this.cs,
  });

  @override
  Widget build(BuildContext context) {
    return Row(
      mainAxisSize: MainAxisSize.min,
      children: [
        for (int i = 0; i < count; i++)
          AnimatedContainer(
            duration: const Duration(milliseconds: 300),
            curve: SonivaMotion.sharpEnter,
            margin: const EdgeInsets.only(right: 6),
            width: i == active ? 26 : 8,
            height: 8,
            decoration: BoxDecoration(
              color: i == active
                  ? cs.primary
                  : cs.onSurfaceVariant.withValues(alpha: 0.34),
              borderRadius: BorderRadius.circular(4),
            ),
          ),
      ],
    );
  }
}

class _ScallopIconBadge extends StatelessWidget {
  final IconData icon;
  final Color bg;
  final Color fg;

  const _ScallopIconBadge({
    required this.icon,
    required this.bg,
    required this.fg,
  });

  @override
  Widget build(BuildContext context) {
    return SizedBox(
      width: 44,
      height: 44,
      child: CustomPaint(
        painter: _ScallopPainter(bg),
        child: Center(child: Icon(icon, size: 21, color: fg)),
      ),
    );
  }
}

class _ScallopPainter extends CustomPainter {
  final Color bg;
  const _ScallopPainter(this.bg);

  @override
  void paint(Canvas canvas, Size size) {
    final cx = size.width * 0.5;
    final cy = size.height * 0.5;
    final baseR = size.shortestSide * 0.45;
    final path = Path();
    const steps = 72;
    for (int i = 0; i <= steps; i++) {
      final a = i * 2 * math.pi / steps;
      final r = baseR * (1.0 + 0.095 * math.cos(8 * a));
      final pt = Offset(cx + r * math.cos(a), cy + r * math.sin(a));
      if (i == 0) {
        path.moveTo(pt.dx, pt.dy);
      } else {
        path.lineTo(pt.dx, pt.dy);
      }
    }
    path.close();
    canvas.drawPath(path, Paint()..color = bg);
  }

  @override
  bool shouldRepaint(covariant _ScallopPainter old) => old.bg != bg;
}

// ============================================================================
// Lightweight Release Notes Markdown Parser (Mobile `ReleaseNotesMarkdown` parity)
// ============================================================================

class MdSpan {
  final String text;
  final bool bold;
  final bool italic;
  final bool code;
  final String? linkUrl;

  const MdSpan(
    this.text, {
    this.bold = false,
    this.italic = false,
    this.code = false,
    this.linkUrl,
  });
}

enum MdBlockKind { heading, paragraph, bullet, numbered, codeBlock, divider }

class MdBlock {
  final MdBlockKind kind;
  final int level;
  final int indent;
  final String number;
  final String code;
  final List<MdSpan> spans;

  const MdBlock(
    this.kind, {
    this.level = 0,
    this.indent = 0,
    this.number = '',
    this.code = '',
    this.spans = const [],
  });
}

({List<MdBlock> blocks, bool truncated}) parseReleaseNotesMarkdown(
  String raw, {
  int maxBlocks = 48,
}) {
  if (raw.trim().isEmpty) return (blocks: const [], truncated: false);
  final cleaned = raw
      .replaceAll('\r\n', '\n')
      .replaceAll('\r', '\n')
      .replaceAll(
          RegExp(r'<details\b[^>]*>[\s\S]*?</details>', caseSensitive: false),
          '')
      .replaceAll(RegExp(r'<br\s*/?>', caseSensitive: false), '\n')
      .replaceAll(RegExp(r'</?[a-zA-Z][^>]*>'), '')
      .trim();
  if (cleaned.isEmpty) return (blocks: const [], truncated: false);

  final headingRe = RegExp(r'^(#{1,3})\s+(.+?)\s*#*$');
  final dividerRe = RegExp(r'^\s*(?:-{3,}|\*{3,}|_{3,})\s*$');
  final bulletRe = RegExp(r'^(\s*)[-*•]\s+(.+)$');
  final numRe = RegExp(r'^(\s*)([0-9]{1,3})\.\s+(.+)$');

  final blocks = <MdBlock>[];
  bool truncated = false;
  final para = <String>[];
  bool inFence = false;
  final codeLines = <String>[];

  bool push(MdBlock b) {
    if (blocks.length >= maxBlocks) {
      truncated = true;
      return false;
    }
    blocks.add(b);
    return true;
  }

  bool flushPara() {
    if (para.isEmpty) return true;
    final t = para.join('\n').trim();
    para.clear();
    if (t.isEmpty) return true;
    return push(MdBlock(MdBlockKind.paragraph, spans: _parseMdInline(t)));
  }

  for (final line in cleaned.split('\n')) {
    final tr = line.trim();
    if (tr.startsWith('```')) {
      if (!flushPara()) break;
      if (inFence) {
        inFence = false;
        final c = codeLines.join('\n').trim();
        codeLines.clear();
        if (c.isNotEmpty && !push(MdBlock(MdBlockKind.codeBlock, code: c))) {
          break;
        }
      } else {
        inFence = true;
        codeLines.clear();
      }
      continue;
    }
    if (inFence) {
      codeLines.add(line);
      continue;
    }
    if (tr.isEmpty) {
      if (!flushPara()) break;
      continue;
    }
    if (dividerRe.hasMatch(tr)) {
      if (!flushPara()) break;
      if (!push(const MdBlock(MdBlockKind.divider))) break;
      continue;
    }
    final hm = headingRe.firstMatch(tr);
    if (hm != null) {
      if (!flushPara()) break;
      if (!push(MdBlock(
        MdBlockKind.heading,
        level: hm.group(1)!.length,
        spans: _parseMdInline(hm.group(2)!.trim()),
      ))) {
        break;
      }
      continue;
    }
    final bm = bulletRe.firstMatch(line);
    if (bm != null) {
      if (!flushPara()) break;
      final ind = bm.group(1)!.length >= 2 ? 1 : 0;
      if (!push(MdBlock(
        MdBlockKind.bullet,
        indent: ind,
        spans: _parseMdInline(bm.group(2)!.trim()),
      ))) {
        break;
      }
      continue;
    }
    final nm = numRe.firstMatch(line);
    if (nm != null) {
      if (!flushPara()) break;
      final ind = nm.group(1)!.length >= 2 ? 1 : 0;
      if (!push(MdBlock(
        MdBlockKind.numbered,
        indent: ind,
        number: nm.group(2)!,
        spans: _parseMdInline(nm.group(3)!.trim()),
      ))) {
        break;
      }
      continue;
    }
    para.add(tr);
  }
  if (!truncated) {
    if (inFence && codeLines.isNotEmpty) {
      final c = codeLines.join('\n').trim();
      if (c.isNotEmpty) push(MdBlock(MdBlockKind.codeBlock, code: c));
    } else {
      flushPara();
    }
  }
  return (blocks: blocks, truncated: truncated);
}

List<MdSpan> _parseMdInline(String text,
    {bool bold = false, bool italic = false}) {
  final out = <MdSpan>[];
  final plain = StringBuffer();
  void flush() {
    if (plain.isNotEmpty) {
      out.add(MdSpan(plain.toString(), bold: bold, italic: italic));
      plain.clear();
    }
  }

  int i = 0;
  final n = text.length;
  while (i < n) {
    final ch = text[i];
    if (ch == '`') {
      final end = text.indexOf('`', i + 1);
      if (end > i + 1) {
        flush();
        out.add(MdSpan(text.substring(i + 1, end),
            bold: bold, italic: italic, code: true));
        i = end + 1;
        continue;
      }
    }
    if (ch == '[') {
      final closeB = text.indexOf(']', i + 1);
      if (closeB > i + 1 && closeB + 1 < n && text[closeB + 1] == '(') {
        final closeP = text.indexOf(')', closeB + 2);
        if (closeP > closeB + 2) {
          final lbl = text.substring(i + 1, closeB);
          final url = text.substring(closeB + 2, closeP).trim();
          if (url.startsWith('https://') || url.startsWith('http://')) {
            flush();
            out.add(
                MdSpan(lbl, bold: bold, italic: italic, linkUrl: url));
            i = closeP + 1;
            continue;
          }
        }
      }
    }
    if (!bold &&
        i + 1 < n &&
        ((ch == '*' && text[i + 1] == '*') ||
            (ch == '_' && text[i + 1] == '_'))) {
      final mark = text.substring(i, i + 2);
      final end = text.indexOf(mark, i + 2);
      if (end > i + 2) {
        flush();
        out.addAll(_parseMdInline(text.substring(i + 2, end),
            bold: true, italic: italic));
        i = end + 2;
        continue;
      }
    }
    if (!italic &&
        ch == '*' &&
        i + 1 < n &&
        text[i + 1] != '*' &&
        text[i + 1] != ' ') {
      final end = text.indexOf('*', i + 1);
      if (end > i + 1 && text[end - 1] != ' ') {
        flush();
        out.addAll(_parseMdInline(text.substring(i + 1, end),
            bold: bold, italic: true));
        i = end + 1;
        continue;
      }
    }
    plain.write(ch);
    i++;
  }
  flush();
  return out;
}

/// Spring-animated, Markdown-formatted, strictly viewport-bounded Update Available Modal:
/// - Centered bold header with FORM channel version pill (matching mobile `FORM 00.03.000-beta.1`!)
/// - Smooth inertial scrollable Markdown release notes (`<details>` stripped, bold/code/links rendered!)
/// - Pinned bottom action bar (`GitHub` / `あとで` / `更新する`) guaranteed visible & clickable at any window size!
class SonivaUpdateDialog extends StatefulWidget {
  final SonivaStore store;
  final SonivaScheme cs;

  const SonivaUpdateDialog({
    super.key,
    required this.store,
    required this.cs,
  });

  @override
  State<SonivaUpdateDialog> createState() => _SonivaUpdateDialogState();
}

class _SonivaUpdateDialogState extends State<SonivaUpdateDialog>
    with SingleTickerProviderStateMixin {
  static final SpringDescription _closeSpring =
      SpringDescription.withDampingRatio(mass: 1.0, stiffness: 420, ratio: 1.0);
  late final AnimationController _ctrl =
      AnimationController.unbounded(vsync: this, value: 0.0);
  bool _closing = false;

  @override
  void initState() {
    super.initState();
    _ctrl.animateWith(SpringSimulation(SonivaMotion.liquid, 0.0, 1.0, 0.0));
  }

  @override
  void dispose() {
    _ctrl.dispose();
    super.dispose();
  }

  void _dismiss() {
    if (_closing) return;
    _closing = true;
    _ctrl
        .animateWith(
            SpringSimulation(_closeSpring, _ctrl.value, 0.0, _ctrl.velocity))
        .whenComplete(() {
      if (mounted) widget.store.dismissUpdateDialog();
    });
  }

  @override
  Widget build(BuildContext context) {
    final store = widget.store;
    final cs = widget.cs;
    final upd = store.state.update!;
    final curBadge = splitFormVersionBadge(store.state.version);
    final rawNext = upd.tag.isNotEmpty ? upd.tag : upd.latest;
    final nextBadge = splitFormVersionBadge(
        rawNext.replaceFirst(RegExp(r'^FORM-', caseSensitive: false), 'FORM '));
    final parsed = parseReleaseNotesMarkdown(upd.notes);
    final sizeMb = upd.assetSizeBytes > 0
        ? '${(upd.assetSizeBytes / (1024 * 1024)).toStringAsFixed(1)} MB'
        : '';

    final win = MediaQuery.sizeOf(context);
    final double cardW = math.min(520.0, win.width - 48.0);
    final double maxCardH = math.min(590.0, win.height - 72.0);
    final double maxNotesH = math.max(110.0, maxCardH - 258.0);
    final double estNotesH = parsed.blocks.isEmpty
        ? 72.0
        : (parsed.blocks.length * 36.0 + 44.0).clamp(110.0, maxNotesH);

    Widget verChip(String txt, {required bool primary}) {
      return Container(
        margin: const EdgeInsets.only(left: 6),
        padding: const EdgeInsets.symmetric(horizontal: 7, vertical: 2),
        decoration: BoxDecoration(
          color: primary
              ? cs.onPrimaryContainer.withValues(alpha: 0.16)
              : cs.onSurfaceVariant.withValues(alpha: 0.14),
          borderRadius: BorderRadius.circular(99),
        ),
        child: Text(
          txt,
          style: TextStyle(
            fontFamily: kFontMono,
            fontSize: 9.5,
            fontWeight: FontWeight.w700,
            color: primary ? cs.onPrimaryContainer : cs.onSurfaceVariant,
          ),
        ),
      );
    }

    return AnimatedBuilder(
      animation: _ctrl,
      builder: (_, child) {
        final t = _ctrl.value.clamp(0.0, 1.05);
        final tc = t.clamp(0.0, 1.0);
        final blurSigma =
            store.state.prefs.blur ? quantizeBlurSigma(10.0 * tc, maxSigma: 10.0) : 0.0;
        return Stack(
          fit: StackFit.expand,
          children: [
            GestureDetector(
              behavior: HitTestBehavior.opaque,
              onTap: _dismiss,
              child: blurSigma > 0.0
                  ? ClipRect(
                      child: BackdropFilter(
                        filter: buildSmoothBlurFilter(blurSigma),
                        child: ColoredBox(
                          color: Colors.black.withValues(alpha: 0.52 * tc),
                        ),
                      ),
                    )
                  : ColoredBox(
                      color: Colors.black.withValues(alpha: 0.54 * tc),
                    ),
            ),
            Center(
              child: Opacity(
                opacity: tc,
                child: Transform.translate(
                  offset: Offset(0, (1.0 - t) * 18.0),
                  child: Transform.scale(
                    scale: 0.93 + 0.07 * t,
                    child: child,
                  ),
                ),
              ),
            ),
          ],
        );
      },
      child: ConstrainedBox(
        constraints: BoxConstraints(maxWidth: cardW, maxHeight: maxCardH),
        child: FrostedGlass(
          key: const Key('soniva_update_dialog_card'),
          borderRadius: BorderRadius.circular(28),
          tint: cs.surfaceHigh,
          blur: store.state.prefs.blur,
          width: cardW,
          padding: const EdgeInsets.fromLTRB(24, 22, 24, 20),
          boxShadow: [
            BoxShadow(
              color: Colors.black.withValues(alpha: 0.44),
              blurRadius: 32,
              offset: const Offset(0, 14),
            ),
          ],
          child: Column(
            mainAxisSize: MainAxisSize.min,
            crossAxisAlignment: CrossAxisAlignment.stretch,
            children: [
              // 1) Pinned Centered Header
              Center(
                child: _ScallopIconBadge(
                  icon: Icons.system_update_alt_rounded,
                  bg: cs.primaryContainer,
                  fg: cs.onPrimaryContainer,
                ),
              ),
              const SizedBox(height: 12),
              Text(
                'アップデートがあります',
                textAlign: TextAlign.center,
                style: TextStyle(
                  fontFamily: kFontSans,
                  fontSize: 20,
                  fontWeight: FontWeight.w700,
                  color: cs.onSurface,
                ),
              ),
              const SizedBox(height: 10),
              Center(
                child: Container(
                  padding:
                      const EdgeInsets.symmetric(horizontal: 14, vertical: 6),
                  decoration: BoxDecoration(
                    color: cs.primaryContainer,
                    borderRadius: BorderRadius.circular(99),
                  ),
                  child: Row(
                    mainAxisSize: MainAxisSize.min,
                    children: [
                      Text(
                        nextBadge.base,
                        style: TextStyle(
                          fontFamily: kFontMono,
                          fontSize: 12.5,
                          fontWeight: FontWeight.w700,
                          color: cs.onPrimaryContainer,
                        ),
                      ),
                      if (nextBadge.chip.isNotEmpty)
                        verChip(nextBadge.chip, primary: true),
                    ],
                  ),
                ),
              ),
              const SizedBox(height: 6),
              Wrap(
                alignment: WrapAlignment.center,
                crossAxisAlignment: WrapCrossAlignment.center,
                spacing: 4,
                runSpacing: 4,
                children: [
                  Text(
                    '現在: ${curBadge.base}',
                    style: TextStyle(
                      fontFamily: kFontMono,
                      fontSize: 11.5,
                      color: cs.onSurfaceVariant,
                    ),
                  ),
                  if (curBadge.chip.isNotEmpty)
                    verChip(curBadge.chip, primary: false),
                  if (sizeMb.isNotEmpty)
                    Text(
                      '• $sizeMb',
                      style: TextStyle(
                        fontFamily: kFontMono,
                        fontSize: 11.5,
                        color: cs.onSurfaceVariant,
                      ),
                    ),
                ],
              ),
              const SizedBox(height: 14),

              // 2) Scrollable Markdown Release Notes (Flexible guarantees ZERO overflow & clickable buttons at any uiScale!)
              Flexible(
                child: ConstrainedBox(
                  constraints: BoxConstraints(maxHeight: estNotesH),
                  child: Container(
                    decoration: BoxDecoration(
                      color: cs.surfaceContainer.withValues(alpha: 0.88),
                      borderRadius: BorderRadius.circular(18),
                    ),
                    clipBehavior: Clip.antiAlias,
                    child: SmoothDesktopScroll(
                      fadeSurface: Colors.white,
                      fadeStart: 14,
                      fadeEnd: 20,
                      padding: const EdgeInsets.fromLTRB(16, 14, 16, 16),
                      child: parsed.blocks.isEmpty
                          ? Text(
                              '最新の改善と不具合修正が含まれます。',
                              style: TextStyle(
                                fontFamily: kFontSans,
                                fontSize: 13.5,
                                color: cs.onSurfaceVariant,
                              ),
                            )
                          : _MarkdownNotesView(
                              blocks: parsed.blocks,
                              truncated: parsed.truncated,
                              htmlUrl: upd.htmlUrl,
                              cs: cs,
                              onOpenUrl: (u) => store
                                  .postAction({'cmd': 'open_url', 'url': u}),
                            ),
                    ),
                  ),
                ),
              ),
              const SizedBox(height: 16),

              // 3) Pinned Bottom Action Bar (always visible & clickable!)
              Row(
                children: [
                  M3PillButton(
                    key: const Key('update_btn_github'),
                    label: 'GitHub',
                    icon: Icons.open_in_new_rounded,
                    cs: cs,
                    padding: const EdgeInsets.symmetric(
                        horizontal: 14, vertical: 10),
                    onTap: () => store
                        .postAction({'cmd': 'open_url', 'url': upd.htmlUrl}),
                  ),
                  const Spacer(),
                  M3PillButton(
                    key: const Key('update_btn_later'),
                    label: 'あとで',
                    tonal: true,
                    cs: cs,
                    padding: const EdgeInsets.symmetric(
                        horizontal: 16, vertical: 10),
                    onTap: _dismiss,
                  ),
                  const SizedBox(width: 8),
                  M3PillButton(
                    key: const Key('update_btn_download'),
                    label: '更新する',
                    icon: Icons.download_rounded,
                    primary: true,
                    cs: cs,
                    padding: const EdgeInsets.symmetric(
                        horizontal: 18, vertical: 10),
                    onTap: () {
                      final url = upd.assetUrl.isNotEmpty
                          ? upd.assetUrl
                          : upd.htmlUrl;
                      store.postAction({'cmd': 'open_url', 'url': url});
                    },
                  ),
                ],
              ),
            ],
          ),
        ),
      ),
    );
  }
}

class _MarkdownNotesView extends StatefulWidget {
  final List<MdBlock> blocks;
  final bool truncated;
  final String htmlUrl;
  final SonivaScheme cs;
  final ValueChanged<String> onOpenUrl;

  const _MarkdownNotesView({
    required this.blocks,
    required this.truncated,
    required this.htmlUrl,
    required this.cs,
    required this.onOpenUrl,
  });

  @override
  State<_MarkdownNotesView> createState() => _MarkdownNotesViewState();
}

class _MarkdownNotesViewState extends State<_MarkdownNotesView> {
  final List<TapGestureRecognizer> _recognizers = [];

  @override
  void dispose() {
    for (final r in _recognizers) {
      r.dispose();
    }
    super.dispose();
  }

  TapGestureRecognizer _linkTap(String url) {
    final rec = TapGestureRecognizer()..onTap = () => widget.onOpenUrl(url);
    _recognizers.add(rec);
    return rec;
  }

  TextSpan _buildSpan(
      List<MdSpan> spans, TextStyle baseStyle, Color linkCol, Color codeBg) {
    return TextSpan(
      style: baseStyle,
      children: [
        for (final sp in spans)
          if (sp.code)
            TextSpan(
              text: ' ${sp.text} ',
              style: baseStyle.copyWith(
                fontFamily: kFontMono,
                fontSize: (baseStyle.fontSize ?? 13) * 0.90,
                color: widget.cs.onSurface,
                backgroundColor: codeBg,
                fontWeight: sp.bold ? FontWeight.w700 : FontWeight.w500,
              ),
            )
          else if (sp.linkUrl != null)
            TextSpan(
              text: sp.text,
              style: baseStyle.copyWith(
                color: linkCol,
                decoration: TextDecoration.underline,
                decorationColor: linkCol,
                fontWeight: sp.bold ? FontWeight.w600 : baseStyle.fontWeight,
              ),
              recognizer: _linkTap(sp.linkUrl!),
            )
          else
            TextSpan(
              text: sp.text,
              style: baseStyle.copyWith(
                fontWeight: sp.bold ? FontWeight.w600 : baseStyle.fontWeight,
                fontStyle: sp.italic ? FontStyle.italic : baseStyle.fontStyle,
                color: sp.bold ? widget.cs.onSurface : baseStyle.color,
              ),
            ),
      ],
    );
  }

  @override
  Widget build(BuildContext context) {
    for (final r in _recognizers) {
      r.dispose();
    }
    _recognizers.clear();

    final cs = widget.cs;
    final headingCol = cs.style.ev > 0.5 ? cs.onSurface : cs.primary;
    final codeBg = cs.onSurfaceVariant.withValues(alpha: cs.dark ? 0.22 : 0.12);
    final bodyStyle = TextStyle(
      fontFamily: kFontSans,
      fontSize: 13,
      height: 1.5,
      color: cs.onSurfaceVariant,
    );

    return Column(
      crossAxisAlignment: CrossAxisAlignment.stretch,
      children: [
        for (int idx = 0; idx < widget.blocks.length; idx++) ...[
          if (idx > 0)
            SizedBox(
              height: switch (widget.blocks[idx].kind) {
                MdBlockKind.heading => 14,
                MdBlockKind.divider => 10,
                MdBlockKind.paragraph || MdBlockKind.codeBlock => 8,
                MdBlockKind.bullet || MdBlockKind.numbered => 6,
              },
            ),
          switch (widget.blocks[idx].kind) {
            MdBlockKind.heading => RichText(
                text: _buildSpan(
                  widget.blocks[idx].spans,
                  TextStyle(
                    fontFamily: kFontSans,
                    fontSize: widget.blocks[idx].level <= 2 ? 14.5 : 13.5,
                    fontWeight: FontWeight.w700,
                    height: 1.35,
                    color: headingCol,
                  ),
                  headingCol,
                  codeBg,
                ),
              ),
            MdBlockKind.paragraph => RichText(
                text: _buildSpan(
                    widget.blocks[idx].spans, bodyStyle, headingCol, codeBg),
              ),
            MdBlockKind.bullet => Padding(
                padding: EdgeInsets.only(left: widget.blocks[idx].indent * 14.0),
                child: Row(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Padding(
                      padding: const EdgeInsets.only(right: 8, top: 1),
                      child: Text(
                        widget.blocks[idx].indent > 0 ? '◦' : '•',
                        style: TextStyle(
                          fontFamily: kFontSans,
                          fontSize: 13,
                          fontWeight: FontWeight.w700,
                          color: headingCol,
                        ),
                      ),
                    ),
                    Expanded(
                      child: RichText(
                        text: _buildSpan(widget.blocks[idx].spans, bodyStyle,
                            headingCol, codeBg),
                      ),
                    ),
                  ],
                ),
              ),
            MdBlockKind.numbered => Padding(
                padding: EdgeInsets.only(left: widget.blocks[idx].indent * 14.0),
                child: Row(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Padding(
                      padding: const EdgeInsets.only(right: 6),
                      child: Text(
                        '${widget.blocks[idx].number}.',
                        style: TextStyle(
                          fontFamily: kFontMono,
                          fontSize: 12.5,
                          fontWeight: FontWeight.w700,
                          color: headingCol,
                        ),
                      ),
                    ),
                    Expanded(
                      child: RichText(
                        text: _buildSpan(widget.blocks[idx].spans, bodyStyle,
                            headingCol, codeBg),
                      ),
                    ),
                  ],
                ),
              ),
            MdBlockKind.codeBlock => Container(
                padding:
                    const EdgeInsets.symmetric(horizontal: 12, vertical: 9),
                decoration: BoxDecoration(
                  color: codeBg,
                  borderRadius: BorderRadius.circular(12),
                ),
                child: Text(
                  widget.blocks[idx].code,
                  style: TextStyle(
                    fontFamily: kFontMono,
                    fontSize: 12,
                    height: 1.4,
                    color: cs.onSurface,
                  ),
                ),
              ),
            MdBlockKind.divider => Divider(
                height: 1,
                color: cs.outlineVariant.withValues(alpha: 0.35),
              ),
          },
        ],
        if (widget.truncated && widget.htmlUrl.isNotEmpty) ...[
          const SizedBox(height: 10),
          GestureDetector(
            onTap: () => widget.onOpenUrl(widget.htmlUrl),
            child: Text(
              '続きは GitHub で見る',
              style: TextStyle(
                fontFamily: kFontSans,
                fontSize: 12.5,
                fontWeight: FontWeight.w600,
                color: headingCol,
              ),
            ),
          ),
        ],
      ],
    );
  }
}
