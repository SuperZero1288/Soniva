import 'package:flutter/gestures.dart';
import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:soniva_ui/engine.dart';
import 'package:soniva_ui/main.dart';
import 'package:soniva_ui/models.dart';
import 'package:soniva_ui/motion_kit.dart';
import 'package:soniva_ui/player.dart';
import 'package:soniva_ui/screens.dart';
import 'package:soniva_ui/settings.dart';
import 'package:soniva_ui/setup_popup.dart';

void main() {
  test('PrefsData defaults desktopWmManaged to false (WM-exempt on Windows)', () {
    final p = PrefsData.fromJson(const {});
    expect(p.desktopWmManaged, isFalse);
    expect(p.appTheme, 0);
    expect(p.blur, isTrue);
  });

  test('LyricsInfo deserializes hidden subeanaStyle flag cleanly', () {
    final info = LyricsInfo.fromJson({
      'synced': true,
      'formatLabel': 'LRC',
      'subeanaStyle': true,
      'lines': [
        {'s': 0, 'e': 2000, 't': '全て歌詞の所為です。'},
      ],
    });
    expect(info.subeanaStyle, isTrue);
    expect(info.synced, isTrue);
    expect(info.lines.single.t, '全て歌詞の所為です。');
  });

  test('Odometer columns roll carry digits smoothly', () {
    final cols = sampleOdometerColumns(99.5);
    expect(cols.length, 3);
    expect(cols[0].lower, ' ');
    expect(cols[0].upper, '1');
    expect(cols[0].frac, closeTo(0.5, 0.01));
    expect(cols[2].lower, '9');
    expect(cols[2].upper, '0');
  });

  test('JacketSwipePose tilts while dragging and fades completely to 0 off-screen', () {
    final pose = computeJacketDragPose(-96.0, 320.0);
    expect(pose.tx, closeTo(-81.6, 0.1));
    expect(pose.rotRad, lessThan(0));
    expect(pose.alpha, inInclusiveRange(0.55, 0.95));

    final offScreen = computeJacketDragPose(420.0, 320.0);
    expect(offScreen.alpha, 0.0);
  });

  test('EQ CSV parser clamps to [-12, +12] and roundtrips', () {
    final parsed = parseEqBandsCsv('15, 6.5, 0, -2, -15, 1, 2, 3, 4, 5')!;
    expect(parsed[0], 12.0);
    expect(parsed[4], -12.0);
    expect(parseEqBandsCsv(formatEqBandsCsv(parsed)), parsed);
  });

  test('PlayBar origin rect matches 64px bottom dock metrics', () {
    final r = computePlaybarOriginRect(const Size(1360, 840), true);
    expect(r.height, kDockHeight);
    expect(r.bottom, closeTo(840.0 - kDockBottomPad, 0.5));
    expect(r.width, 368.0);
  });

  test('pairHomeShelves pairs Mix (larger primary) beside Trending for both YTM & SoundCloud', () {
    const song = MediaItem(kind: 'song', v: 'abc', t: 'Track 1');
    const card = MediaItem(kind: 'playlist', browseId: 'VL1', title: 'Trending');
    final rows = pairHomeShelves([
      const Shelf(title: '急上昇のコミュニティ再生リスト', items: [card]),
      const Shelf(title: '曲のミックス', isSongList: true, items: [song]),
      const Shelf(title: 'SoundCloud トレンド', isSongList: true, items: [song]),
      const Shelf(title: 'Artists to watch out for', items: [card]),
      const Shelf(title: 'Curated by SoundCloud', items: [card]),
    ]);
    expect(rows.length, 3);
    expect(rows[0].isPaired, isTrue);
    expect(rows[0].primaryShelf.title, '曲のミックス');
    expect(rows[0].secondaryShelf!.title, '急上昇のコミュニティ再生リスト');
    expect(rows[1].isPaired, isTrue);
    expect(rows[1].primaryShelf.title, 'SoundCloud トレンド');
    expect(rows[1].secondaryShelf!.title, 'Artists to watch out for');
    expect(rows[2].isPaired, isFalse);
    expect(rows[2].primaryShelf.title, 'Curated by SoundCloud');
  });

  test('computePreviewCamera zooms cleanly onto Home and Player focuses', () {
    const avail = Size(500, 620);
    const homeR = Rect.fromLTWH(20, 40, 460, 260);
    const playerR = Rect.fromLTWH(20, 320, 460, 260);

    final full = computePreviewCamera(PreviewFocus.full, homeR, playerR, avail, true);
    expect(full.zoom, 1.0);
    expect(full.panX, 0.0);

    final sd = computePreviewCamera(PreviewFocus.speedDial, homeR, playerR, avail, true);
    expect(sd.zoom, greaterThan(1.0));
    expect(sd.panY, greaterThan(0.0)); // Home is upper half -> pans down toward center

    final ctrl = computePreviewCamera(PreviewFocus.controls, homeR, playerR, avail, true);
    expect(ctrl.zoom, greaterThan(1.0));
    expect(ctrl.panY, lessThan(0.0)); // Player is lower half -> pans up toward center
  });

  test('SonivaStore navigation history supports Back and Forward mouse side buttons', () {
    final store = SonivaStore();
    expect(store.activeTab, DesktopTab.home);
    store.selectTab(DesktopTab.settings);
    store.openSettingsPage(SettingsPage.about);
    expect(store.settingsPage, SettingsPage.about);

    expect(store.goBack(), isTrue);
    expect(store.activeTab, DesktopTab.settings);
    expect(store.settingsPage, isNull);

    expect(store.goBack(), isTrue);
    expect(store.activeTab, DesktopTab.home);

    expect(store.goForward(), isTrue);
    expect(store.activeTab, DesktopTab.settings);
    expect(store.goForward(), isTrue);
    expect(store.settingsPage, SettingsPage.about);
    store.dispose();
  });

  testWidgets('SonivaRootApp renders Settings Hub inline accounts, WM toggle, and cleaned About links',
      (tester) async {
    tester.view.physicalSize = const Size(1360, 840);
    tester.view.devicePixelRatio = 1.0;
    addTearDown(tester.view.reset);

    final store = SonivaStore()..homeLoading = false;
    await tester.pumpWidget(SonivaRootApp(injectedStore: store));
    await tester.pump(const Duration(milliseconds: 50));

    expect(find.text('Soniva'), findsWidgets);
    expect(find.text('ホーム'), findsOneWidget);

    // Navigate to Settings Hub and expand Account accordion inline (no page push!)
    store.selectTab(DesktopTab.settings);
    await tester.pumpAndSettle();
    expect(find.text('設定'), findsOneWidget);
    await tester.tap(find.text('アカウント連携'));
    await tester.pumpAndSettle();
    expect(store.settingsPage, isNull);
    expect(find.text('Google ログインを開始'), findsOneWidget);

    // Appearance split page shows live preview & WM toggle
    store.openSettingsPage(SettingsPage.appearance);
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 350));
    expect(find.text('ウィンドウマネージャーの影響を受ける'), findsOneWidget);
    expect(find.text('ライブプレビュー'), findsOneWidget);

    // About page has cleaned links with no repo link or parentheses
    store.openSettingsPage(SettingsPage.about);
    await tester.pumpAndSettle();
    expect(find.text('作者のウェブサイト'), findsOneWidget);
    expect(find.text('作者のGithub'), findsOneWidget);
    expect(find.textContaining('Soniva GitHub'), findsNothing);
    expect(find.textContaining('(ZErrrrrO)'), findsNothing);
    store.dispose();
  });

  testWidgets('Home loading pins header at top and shows mobile M3LoadingIndicator',
      (tester) async {
    tester.view.physicalSize = const Size(1360, 840);
    tester.view.devicePixelRatio = 1.0;
    addTearDown(tester.view.reset);

    final store = SonivaStore()..homeLoading = true;
    await tester.pumpWidget(SonivaRootApp(injectedStore: store));
    await tester.pump(const Duration(milliseconds: 80));

    expect(find.byType(M3LoadingIndicator), findsOneWidget);
    final headerY = tester.getTopLeft(find.text('こんにちは')).dy;
    expect(headerY, lessThan(100.0));
    store.dispose();
  });

  test('splitPhaseProgress guarantees zero outgoing/incoming overlap on every frame', () {
    for (int i = 0; i <= 100; i++) {
      final u = i / 100.0;
      final outP = splitPhaseProgress(1.0 - u, false);
      final inP = splitPhaseProgress(u, true);
      expect(outP * inP, 0.0, reason: 'Overlap detected at u=$u');
    }
    expect(splitPhaseProgress(1.0, false), 1.0);
    expect(splitPhaseProgress(0.0, true), 0.0);
    expect(splitPhaseProgress(1.0, true), 1.0);
  });

  test('canLikeSong blocks unauthenticated and local likes matching mobile', () {
    const ytmSong = Song(v: 'dQw4w9WgXcQ', t: 'YTM Track');
    const scSong = Song(v: 'sc:12345', t: 'SC Track');
    const localSong = Song(v: 'local:/music/a.flac', t: 'Local Track');

    expect(canLikeSong(ytmSong, const AuthInfo()), isFalse);
    expect(canLikeSong(ytmSong, const AuthInfo(ytmLoggedIn: true)), isTrue);
    expect(canLikeSong(scSong, const AuthInfo(ytmLoggedIn: true)), isFalse);
    expect(canLikeSong(scSong, const AuthInfo(scLoggedIn: true)), isTrue);
    expect(
      canLikeSong(localSong, const AuthInfo(ytmLoggedIn: true, scLoggedIn: true)),
      isFalse,
    );
  });

  testWidgets('PlayBar expands to Now Playing with 3 action buttons and 1-icon dock collapse pill',
      (tester) async {
    tester.view.physicalSize = const Size(1360, 840);
    tester.view.devicePixelRatio = 1.0;
    addTearDown(tester.view.reset);

    final store = SonivaStore()
      ..homeLoading = false
      ..state = const EngineState(
        current: Song(v: 'vid1', t: 'Break The Silence', artistText: 'かめりあ'),
        dur: 240000,
      );
    await tester.pumpWidget(SonivaRootApp(injectedStore: store));
    await tester.pump(const Duration(milliseconds: 50));

    // Tap PlayBar to expand into Now Playing (single-instance morph!)
    await tester.tap(find.byKey(const Key('playbar_expand_area')));
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 700));

    // 1-icon dock return button (without hover tooltip clutter!) + all 3 mobile action buttons
    expect(find.byKey(const Key('dock_collapse_player')), findsOneWidget);
    expect(find.bySemanticsLabel('再生バーへ戻す'), findsOneWidget);
    expect(find.byTooltip('再生バーへ戻す'), findsNothing);
    expect(find.byTooltip('ログインすると高評価できます'), findsOneWidget);
    expect(find.byTooltip('セットリスト・キューに追加'), findsOneWidget);
    expect(find.byTooltip('リンクを共有'), findsOneWidget);

    // Tapping 1-icon dock return pill collapses smoothly back to PlayBar
    await tester.tap(find.byKey(const Key('dock_collapse_player')));
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 700));
    expect(find.byKey(const Key('dock_collapse_player')), findsNothing);
    store.dispose();
  });

  test('computeSonivaTransitionPose enforces zero overlap and exact 50/50 left-right symmetry', () {
    // Exact time-mirror symmetry across kNonOverlapSplit == 0.50:
    // pose(0.5 - d) exit and pose(0.5 + d) enter share identical opacity, scale, blurSigma & |tx|!
    for (final d in [0.10, 0.25, 0.40]) {
      final fOut = computeSonivaTransitionPose(0.5 - d, true);
      final fIn = computeSonivaTransitionPose(0.5 + d, true);
      final bOut = computeSonivaTransitionPose(0.5 - d, false);
      final bIn = computeSonivaTransitionPose(0.5 + d, false);

      expect(fOut.showingOutgoing, isTrue);
      expect(fIn.showingOutgoing, isFalse);
      expect(fOut.tx, lessThan(0));
      expect(fIn.tx, greaterThan(0));

      // Forward exit == exact mirror of Forward enter around midpoint 0.5!
      expect(fOut.opacity, closeTo(fIn.opacity, 0.015));
      expect(fOut.scale, closeTo(fIn.scale, 0.005));
      expect(fOut.blurSigma, closeTo(fIn.blurSigma, 0.15));
      expect(fOut.tx.abs(), closeTo(fIn.tx.abs(), 0.8));

      // Forward and Back are exact left-right mirrors (zero asymmetry!)
      expect(bOut.tx, closeTo(-fOut.tx, 1e-6));
      expect(bIn.tx, closeTo(-fIn.tx, 1e-6));
      expect(bOut.opacity, closeTo(fOut.opacity, 1e-6));
      expect(bIn.opacity, closeTo(fIn.opacity, 1e-6));
    }

    // Rest state has zero blur, zero offset, unit scale, full opacity
    final rest = computeSonivaTransitionPose(1.0, true);
    expect(rest.showingOutgoing, isFalse);
    expect(rest.tx, 0.0);
    expect(rest.scale, 1.0);
    expect(rest.blurSigma, 0.0);
    expect(rest.opacity, 1.0);
  });

  test('sanitizeOdometerTarget snaps fractional BPM to clean integer preventing half-digit freeze', () {
    expect(sanitizeOdometerTarget(128.45), 128.0);
    expect(sanitizeOdometerTarget(158.6), 159.0);
    expect(sanitizeOdometerTarget(double.nan), 0.0);
    expect(sanitizeOdometerTarget(-12.0), 0.0);
  });

  test('computePlayerStageLayout interpolates continuously without jumps across drawer open/close', () {
    PlayerStageLayout? prev;
    for (int i = 0; i <= 20; i++) {
      final cur = computePlayerStageLayout(
        size: const Size(1360, 840),
        drawerP: i / 20.0,
        showWaveform: false,
      );
      if (prev != null) {
        expect((cur.seekRect.top - prev.seekRect.top).abs(), lessThan(22.0));
        expect((cur.artRect.center.dx - prev.artRect.center.dx).abs(), lessThan(18.0));
      }
      // Landscape keeps Output/Source/BPM chips visible even when Lyrics/Queue/Related are open!
      expect(cur.chipsVis, 1.0);
      prev = cur;
    }
  });

  test('computeChipPopupMorphFrame morphs smoothly from pill chip anchor to XL card', () {
    const anchor = Rect.fromLTWH(980, 420, 108, 32);
    const target = Rect.fromLTWH(500, 260, 360, 248);

    final f0 = computeChipPopupMorphFrame(0.0, anchor, target);
    expect(f0.cardRect, anchor);
    expect(f0.radius, closeTo(16.0, 0.01));
    expect(f0.bodyAlpha, 0.0);
    expect(f0.closeAlpha, 0.0);

    final fMid = computeChipPopupMorphFrame(0.5, anchor, target);
    expect(fMid.cardRect.width, greaterThan(anchor.width));
    expect(fMid.cardRect.width, lessThan(target.width));
    expect(fMid.bodyAlpha, inInclusiveRange(0.4, 0.6));

    final f1 = computeChipPopupMorphFrame(1.0, anchor, target);
    expect(f1.cardRect, target);
    expect(f1.radius, 28.0);
    expect(f1.bodyAlpha, 1.0);
    expect(f1.closeAlpha, 1.0);
  });

  testWidgets('BPM and Output chips stay visible with Lyrics open and morph cleanly into popups',
      (tester) async {
    tester.view.physicalSize = const Size(1360, 840);
    tester.view.devicePixelRatio = 1.0;
    addTearDown(tester.view.reset);

    final store = SonivaStore()
      ..homeLoading = false
      ..state = const EngineState(
        current: Song(v: 'vid1', t: 'Freedom Dive', artistText: 'xi'),
        dur: 240000,
        bpm: BpmInfo(value: 222.2, rangeSummary: '222 BPM', sourceLabel: 'osu!'),
        outputs: ['Headphones'],
      );
    await tester.pumpWidget(SonivaRootApp(injectedStore: store));
    await tester.pump(const Duration(milliseconds: 50));

    // Expand Now Playing
    await tester.tap(find.byKey(const Key('playbar_expand_area')));
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 700));

    // Open Lyrics 3-tab and verify Output & BPM chips remain visible!
    await tester.tap(find.text('歌詞'));
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 600));
    expect(find.text('システム出力'), findsOneWidget);

    // Tap Output chip -> morphs cleanly through mid-frames with ZERO overflow!
    await tester.tap(find.text('システム出力'));
    for (int i = 0; i < 6; i++) {
      await tester.pump(const Duration(milliseconds: 80));
    }
    expect(find.text('出力デバイスを選択'), findsOneWidget);
    expect(find.text('Headphones'), findsOneWidget);

    // Dismiss via popup Close icon -> morphs smoothly back into chip
    await tester.tap(find.byKey(const Key('chip_popup_close')));
    for (int i = 0; i < 8; i++) {
      await tester.pump(const Duration(milliseconds: 80));
    }
    expect(find.text('出力デバイスを選択'), findsNothing);

    // Tap BPM chip (first OdometerText is the Now Playing BPM chip; last is the hidden dock volume chip!)
    await tester.tap(find.byType(OdometerText).first);
    for (int i = 0; i < 6; i++) {
      await tester.pump(const Duration(milliseconds: 80));
    }
    expect(find.textContaining('222 BPM'), findsOneWidget);
    store.dispose();
  });

  test('computeCollapsiblePose produces smooth Apple-style disclosure ramp without jumps', () {
    final closed = computeCollapsiblePose(0.0);
    expect(closed.heightFactor, 0.0);
    expect(closed.opacity, 0.0);
    expect(closed.offsetY, lessThan(0));
    expect(closed.scale, lessThan(1.0));
    expect(closed.blurSigma, greaterThan(0));

    final mid = computeCollapsiblePose(0.5);
    expect(mid.heightFactor, 0.5);
    expect(mid.opacity, inInclusiveRange(0.4, 0.65));
    expect(mid.offsetY, closeTo(-8.0, 0.1));
    expect(mid.scale, inInclusiveRange(0.98, 0.995));

    final open = computeCollapsiblePose(1.0);
    expect(open.heightFactor, 1.0);
    expect(open.opacity, 1.0);
    expect(open.offsetY, 0.0);
    expect(open.scale, 1.0);
    expect(open.blurSigma, 0.0);
  });

  testWidgets('Settings Account accordion expands smoothly through intermediate heights without remount snap',
      (tester) async {
    tester.view.physicalSize = const Size(1360, 840);
    tester.view.devicePixelRatio = 1.0;
    addTearDown(tester.view.reset);

    final store = SonivaStore()..homeLoading = false;
    store.selectTab(DesktopTab.settings);
    await tester.pumpWidget(SonivaRootApp(injectedStore: store));
    await tester.pumpAndSettle();

    final closedH = tester.getSize(find.byType(CollapsibleSection).first).height;
    expect(closedH, 0.0);

    await tester.tap(find.text('アカウント連携'));
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 120));
    final midH = tester.getSize(find.byType(CollapsibleSection).first).height;

    await tester.pumpAndSettle();
    final fullH = tester.getSize(find.byType(CollapsibleSection).first).height;

    expect(fullH, greaterThan(150.0));
    // Must animate smoothly through intermediate height (NOT teleport 0 -> fullH on frame 1!)
    expect(midH, greaterThan(10.0));
    expect(midH, lessThan(fullH * 0.85));
    store.dispose();
  });

  test('computeSonivaTransitionPose has strong non-linear ease and exact forward/back symmetry', () {
    // Non-linear ease check: enter starts much faster than its final settle slope!
    final enterStart = computeSonivaTransitionPose(0.55, true);
    final enterEnd = computeSonivaTransitionPose(0.95, true);
    final earlyGain = enterStart.opacity;
    final lateGain = 1.0 - enterEnd.opacity;
    expect(earlyGain, greaterThan(lateGain * 2.5));

    // Exact mathematical reflection symmetry across forward & back at mirrored times
    for (final delta in const [0.05, 0.15, 0.25, 0.35, 0.45]) {
      final fExit = computeSonivaTransitionPose(0.5 - delta, true);
      final bEnter = computeSonivaTransitionPose(0.5 + delta, false);
      expect(fExit.showingOutgoing, isTrue);
      expect(bEnter.showingOutgoing, isFalse);
      expect(fExit.opacity, closeTo(bEnter.opacity, 0.005));
      expect(fExit.blurSigma, closeTo(bEnter.blurSigma, 0.05));
      expect(fExit.scale, closeTo(bEnter.scale, 0.005));
      expect(fExit.tx, closeTo(bEnter.tx, 0.2));
    }
  });

  test('homeCategoryBg UI order maps Accent(0->1), Gray(1->2), None(2->0)', () {
    expect(homeCategoryBgToUiIndex(1), 0); // アクセント
    expect(homeCategoryBgToUiIndex(2), 1); // グレー
    expect(homeCategoryBgToUiIndex(0), 2); // なし
    expect(uiIndexToHomeCategoryBg(0), 1);
    expect(uiIndexToHomeCategoryBg(1), 2);
    expect(uiIndexToHomeCategoryBg(2), 0);
  });

  test('splitFormVersionBadge splits FORM version & channel badge cleanly', () {
    final full = splitFormVersionBadge('00.01.000-beta.1');
    expect(full.base, 'FORM 00.01.000');
    expect(full.chip, 'BETA 1');

    final right = splitFormVersionBadge('00.01.000-beta.1', omitPrefix: true);
    expect(right.base, '00.01.000');
    expect(right.chip, 'BETA 1');
  });

  test('PrefsData resolves continuous desktopUiScale and falls back from legacy index', () {
    expect(PrefsData.fromJson({'desktop_ui_scale': 1.32}).desktopUiScale, closeTo(1.32, 0.001));
    expect(PrefsData.fromJson({'desktop_ui_scale': 2.5}).desktopUiScale, closeTo(1.40, 0.001));
    expect(PrefsData.fromJson({'desktop_ui_scale_idx': 0}).desktopUiScale, closeTo(1.04, 0.001));
    expect(PrefsData.fromJson({'desktop_ui_scale_idx': 2}).desktopUiScale, closeTo(1.26, 0.001));
  });

  test('PlayerStageLayout.lerp smoothly interpolates Landscape and Portrait', () {
    const sz = Size(900, 900);
    final land = computePlayerStageLayout(size: sz, drawerP: 0, showWaveform: false, forcePortrait: false);
    final port = computePlayerStageLayout(size: sz, drawerP: 0, showWaveform: false, forcePortrait: true);
    final mid = PlayerStageLayout.lerp(land, port, 0.5);
    expect(mid.artRect.center.dx, closeTo((land.artRect.center.dx + port.artRect.center.dx) * 0.5, 0.5));
    expect(mid.artRect.center.dy, closeTo((land.artRect.center.dy + port.artRect.center.dy) * 0.5, 0.5));
  });

  testWidgets('Accent swatches collapse when dynPlayer is true and expand when false',
      (tester) async {
    tester.view.physicalSize = const Size(1360, 840);
    tester.view.devicePixelRatio = 1.0;
    addTearDown(tester.view.reset);

    final store = SonivaStore()
      ..homeLoading = false
      ..state = const EngineState(prefs: PrefsData(dynPlayer: true));
    store.selectTab(DesktopTab.settings);
    store.openSettingsPage(SettingsPage.appearance);
    await tester.pumpWidget(SonivaRootApp(injectedStore: store));
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 600));

    final accentCollapsible = find.byKey(const Key('accent_color_collapsible'));
    expect(accentCollapsible, findsOneWidget);
    expect(tester.getSize(accentCollapsible).height, 0.0);

    // Disable dynPlayer -> accent color swatches smoothly expand!
    store.state = const EngineState(prefs: PrefsData(dynPlayer: false));
    store.notifyListeners();
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 700));
    expect(tester.getSize(accentCollapsible).height, greaterThan(60.0));
    store.dispose();
  });

  testWidgets('Volume numeric chip appears ONLY while cursor hovers dock volume bar',
      (tester) async {
    tester.view.physicalSize = const Size(1360, 840);
    tester.view.devicePixelRatio = 1.0;
    addTearDown(tester.view.reset);

    final store = SonivaStore()
      ..homeLoading = false
      ..state = const EngineState(volume: 0.65);
    await tester.pumpWidget(SonivaRootApp(injectedStore: store));
    await tester.pumpAndSettle();

    AnimatedOpacity volOpacity() => tester.widget<AnimatedOpacity>(
          find.ancestor(
            of: find.byType(OdometerText),
            matching: find.byType(AnimatedOpacity),
          ).first,
        );

    // Resting (not hovered) -> hidden!
    expect(volOpacity().opacity, 0.0);

    // Even changing volume programmatically without hovering stays hidden!
    await store.setVolume(0.45);
    await tester.pump(const Duration(milliseconds: 200));
    expect(volOpacity().opacity, 0.0);

    // Hovering over volume bar reveals numeric chip!
    final gesture = await tester.createGesture(kind: PointerDeviceKind.mouse);
    await gesture.addPointer(location: Offset.zero);
    addTearDown(gesture.removePointer);
    await gesture.moveTo(tester.getCenter(find.byKey(const Key('dock_volume_hover_region'))));
    await tester.pumpAndSettle();
    expect(volOpacity().opacity, 1.0);

    // Moving cursor away hides it again!
    await gesture.moveTo(const Offset(10, 10));
    await tester.pumpAndSettle();
    expect(volOpacity().opacity, 0.0);
    store.dispose();
  });

  testWidgets('Blurred popup Setup Wizard & Update Complete render installer-matched screens',
      (tester) async {
    tester.view.physicalSize = const Size(1360, 840);
    tester.view.devicePixelRatio = 1.0;
    addTearDown(tester.view.reset);

    final store = SonivaStore()
      ..homeLoading = false
      ..setupPrevVersion = '00.01.000-beta.1'
      ..launchOverlay = LaunchOverlay.initialSetup;
    await tester.pumpWidget(SonivaRootApp(injectedStore: store));
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 450));

    expect(find.byKey(const Key('setup_popup_card')), findsOneWidget);
    expect(find.text('Soniva へようこそ'), findsOneWidget);
    expect(find.text('開始'), findsOneWidget);

    // Advance into Step 1 (テーマカラー)
    await tester.tap(find.text('開始'));
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 450));
    expect(find.text('テーマカラー'), findsOneWidget);

    // Verify Update Complete hero matches installer ("更新完了" + "さあ、音楽を楽しみましょう" + "音楽を聴く")
    store.launchOverlay = LaunchOverlay.updateComplete;
    store.notifyListeners();
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 450));
    expect(find.text('更新完了'), findsOneWidget);
    expect(find.text('さあ、音楽を楽しみましょう'), findsOneWidget);
    expect(find.text('音楽を聴く'), findsOneWidget);
    store.dispose();
  });
}
