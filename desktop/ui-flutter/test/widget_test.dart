import 'package:flutter/gestures.dart';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:soniva_ui/engine.dart';
import 'package:soniva_ui/main.dart';
import 'package:soniva_ui/mix_studio.dart';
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

  test('JacketSwipePose matches mobile Material vs Lean/Everything swipe math', () {
    final mat = computeJacketDragPose(-96.0, 320.0, isMaterial: true);
    expect(mat.tx, closeTo(-81.6, 0.1));
    expect(mat.rotRad, lessThan(0));
    expect(mat.alpha, inInclusiveRange(0.55, 0.95));

    final offScreen = computeJacketDragPose(420.0, 320.0, isMaterial: true);
    expect(offScreen.alpha, 0.0);

    // Lean & Everything: crisp pure horizontal 0.92x slide (NO tilt, NO fade!)
    final arch = computeJacketDragPose(-96.0, 320.0, isMaterial: false);
    expect(arch.tx, closeTo(-88.32, 0.1));
    expect(arch.rotRad, 0.0);
    expect(arch.alpha, 1.0);
    expect(jacketSwipeIncomingStartTx(1, 320.0, isMaterial: true), closeTo(208.0, 0.1));
    expect(jacketSwipeIncomingStartTx(1, 320.0, isMaterial: false), closeTo(320.0, 0.1));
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

  test('pairHomeShelves drops 最近再生した動画, pairs 曲のミックス+カバーとリミックス(jacket), keeps もう一度聴く full-width, and alternates pairs', () {
    const song = MediaItem(kind: 'song', v: 'abc', t: 'Track 1');
    const card = MediaItem(kind: 'playlist', browseId: 'VL1', title: 'Trending');
    final rows = pairHomeShelves([
      const Shelf(title: '曲のミックス', isSongList: true, items: [song]),
      const Shelf(title: 'もう一度聴く', isSongList: true, items: [song]),
      const Shelf(title: '最近再生した動画', isSongList: true, items: [song]),
      const Shelf(title: 'カバーとリミックス', isSongList: true, items: [song]),
      const Shelf(title: 'おすすめ', isSongList: true, items: [song]),
      const Shelf(title: 'おすすめのプレイリスト', items: [card]),
      const Shelf(title: 'SoundCloud トレンド', isSongList: true, items: [song]),
      const Shelf(title: 'Artists to watch out for', items: [card]),
      const Shelf(title: 'Curated by SoundCloud', items: [card]),
    ]);
    expect(rows.length, 5);
    // 最近再生した動画 is completely removed
    expect(rows.any((r) => r.primaryShelf.title == '最近再生した動画' || r.secondaryShelf?.title == '最近再生した動画'), isFalse);
    // Row 0 (Wide-L | Narrow-R Jacket): 曲のミックス (2 cols, 64%) + カバーとリミックス (Jacket, 36%)
    expect(rows[0].isPaired, isTrue);
    expect(rows[0].primaryShelf.title, '曲のミックス');
    expect(rows[0].primaryMaxCols, 2);
    expect(rows[0].secondaryShelf!.title, 'カバーとリミックス');
    expect(rows[0].leftFraction, closeTo(0.64, 0.01));
    // Row 1 (Full-width 1 block): もう一度聴く
    expect(rows[1].isPaired, isFalse);
    expect(rows[1].primaryShelf.title, 'もう一度聴く');
    // Row 2 (Alternating Narrow-L Jacket | Wide-R List): おすすめのプレイリスト (36%) + おすすめ (2 cols, 64%)
    expect(rows[2].isPaired, isTrue);
    expect(rows[2].primaryShelf.title, 'おすすめのプレイリスト');
    expect(rows[2].secondaryShelf!.title, 'おすすめ');
    expect(rows[2].secondaryMaxCols, 2);
    expect(rows[2].leftFraction, closeTo(0.36, 0.01));
    // Row 3 (Alternating back to Wide-L | Narrow-R Jacket): SoundCloud トレンド (64%) + Artists (36%)
    expect(rows[3].isPaired, isTrue);
    expect(rows[3].primaryShelf.title, 'SoundCloud トレンド');
    expect(rows[3].primaryMaxCols, 2);
    expect(rows[3].secondaryShelf!.title, 'Artists to watch out for');
    expect(rows[3].leftFraction, closeTo(0.64, 0.01));
    // Trailing single carousel
    expect(rows[4].isPaired, isFalse);
    expect(rows[4].primaryShelf.title, 'Curated by SoundCloud');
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

    // Tap BPM chip via explicit key (independent of Layer 3.5 vs Dock tree order!)
    await tester.tap(find.byKey(const Key('player_bpm_chip')));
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
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 500));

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

  test('computeSonivaTransitionPose uses one unified gentle mountain curve with exact forward/back symmetry', () {
    // Unified single mountain bell: blur peaks cleanly at t=0.5, opacity hits 0 strictly at t=0.5 (zero overlap),
    // and velocity is gentler at the start/end than near the mountain peak!
    final start = computeSonivaTransitionPose(0.0, true);
    final early = computeSonivaTransitionPose(0.10, true);
    final peakPre = computeSonivaTransitionPose(0.499, true);
    final peakPost = computeSonivaTransitionPose(0.501, true);
    final end = computeSonivaTransitionPose(1.0, true);

    expect(start.blurSigma, closeTo(0.0, 0.001));
    expect(start.scale, closeTo(1.0, 0.001));
    expect(start.opacity, closeTo(1.0, 0.001));
    expect(peakPre.showingOutgoing, isTrue);
    expect(peakPost.showingOutgoing, isFalse);
    expect(peakPre.blurSigma, closeTo(8.5, 0.05));
    expect(peakPost.blurSigma, closeTo(8.5, 0.05));
    expect(peakPre.opacity, lessThan(0.02));
    expect(peakPost.opacity, lessThan(0.02));
    expect(end.opacity, closeTo(1.0, 0.001));
    expect(end.blurSigma, closeTo(0.0, 0.001));

    // Gentle mountain start: displacement in [0.0..0.10] is smaller than displacement near peak [0.40..0.50]
    final dStart = (early.tx - start.tx).abs();
    final p40 = computeSonivaTransitionPose(0.40, true);
    final dPeak = (peakPre.tx - p40.tx).abs();
    expect(dPeak, greaterThan(dStart * 2.0));

    // Airy C2 floating shrink: scale eases gently out of 1.0 at [0..0.10] instead of sharp linear impulse!
    final p20 = computeSonivaTransitionPose(0.20, true);
    final p30 = computeSonivaTransitionPose(0.30, true);
    final scaleDeltaStart = (start.scale - early.scale).abs();
    final scaleDeltaMid = (p20.scale - p30.scale).abs();
    expect(scaleDeltaStart, lessThan(0.005));
    expect(scaleDeltaMid, greaterThan(scaleDeltaStart * 4.0));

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

  test('homeCategoryBg defaults to Gray (2) and places Gray leftmost in UI order', () {
    expect(const PrefsData().homeCategoryBg, 2);
    expect(PrefsData.fromJson(const {}).homeCategoryBg, 2);
    expect(homeCategoryBgToUiIndex(2), 0); // グレー (leftmost)
    expect(homeCategoryBgToUiIndex(1), 1); // アクセント
    expect(homeCategoryBgToUiIndex(0), 2); // なし
    expect(uiIndexToHomeCategoryBg(0), 2);
    expect(uiIndexToHomeCategoryBg(1), 1);
    expect(uiIndexToHomeCategoryBg(2), 0);
  });

  test('splitFormVersionBadge splits FORM version & pure channel tag cleanly', () {
    final beta = splitFormVersionBadge('00.beta.6');
    expect(beta.base, 'FORM 00.beta.6');
    expect(beta.chip, 'beta');

    final betaOmit = splitFormVersionBadge('00.beta.6', omitPrefix: true);
    expect(betaOmit.base, '00.beta.6');
    expect(betaOmit.chip, 'beta');

    final betaPatch = splitFormVersionBadge('FORM-01.beta.1-2');
    expect(betaPatch.base, 'FORM 01.beta.1-2');
    expect(betaPatch.chip, 'beta');

    final rl = splitFormVersionBadge('01.rl.0');
    expect(rl.base, 'FORM 01.rl.0');
    expect(rl.chip, '');

    final legacy = splitFormVersionBadge('00.02.000-beta.2');
    expect(legacy.base, 'FORM 00.02.000-beta.2');
    expect(legacy.chip, 'beta');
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
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 500));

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

  testWidgets('Audio spectrum rises flush from window bottom edge (bottom == 0)',
      (tester) async {
    tester.view.physicalSize = const Size(1360, 840);
    tester.view.devicePixelRatio = 1.0;
    addTearDown(tester.view.reset);

    final store = SonivaStore()
      ..homeLoading = false
      ..state = const EngineState(
        current: Song(v: 'vid1', t: 'Track', artistText: 'Artist'),
        prefs: PrefsData(spectrumEnabled: true),
      );
    await tester.pumpWidget(SonivaRootApp(injectedStore: store));
    await tester.pump();
    await tester.tap(find.byKey(const Key('playbar_expand_area')));
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 700));

    final specSlot = tester.widget<Positioned>(
      find.byKey(const Key('now_playing_spectrum_slot')),
    );
    expect(specSlot.bottom, 0.0);
    expect(
      tester.getBottomLeft(find.byKey(const Key('now_playing_spectrum_slot'))).dy,
      closeTo(840.0, 0.5),
    );
    store.dispose();
  });

  testWidgets('Live appearance preview animates prefs even on shared mutable SonivaStore',
      (tester) async {
    tester.view.physicalSize = const Size(1360, 840);
    tester.view.devicePixelRatio = 1.0;
    addTearDown(tester.view.reset);

    final store = SonivaStore()
      ..homeLoading = false
      ..state = const EngineState(
        prefs: PrefsData(
          speedDialRows: 2,
          seekWaveform: false,
          spectrumEnabled: false,
          homeCategoryBg: 0,
          blur: true,
          desktopShowTabLabels: true,
        ),
      );
    store.selectTab(DesktopTab.settings);
    store.openSettingsPage(SettingsPage.appearance);
    await tester.pumpWidget(SonivaRootApp(injectedStore: store));
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 200));

    // Mutate prefs on the EXACT SAME SonivaStore instance (matching real HTTP/SSE updates!)
    store.state = const EngineState(
      prefs: PrefsData(
        speedDialRows: 4,
        seekWaveform: true,
        seekWaveformPos: 0,
        spectrumEnabled: true,
        homeCategoryBg: 1,
        blur: false,
        desktopShowTabLabels: false,
      ),
    );
    store.notifyListeners();
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 650));

    final paint = tester.widget<CustomPaint>(
      find.byKey(const Key('appearance_live_preview_paint')),
    );
    final dynamic painter = paint.painter;
    expect((painter.rowsP as double), greaterThan(3.6));
    expect((painter.waveOnP as double), greaterThan(0.85));
    expect((painter.specOnP as double), greaterThan(0.85));
    expect((painter.catAccentP as double), greaterThan(0.85));
    expect((painter.blurP as double), lessThan(0.15));
    expect((painter.tabLblP as double), lessThan(0.15));
    store.dispose();
  });

  test('nearestSpectrumPresetIndex and arrangeSpectrumBands match :core SpectrumParams', () {
    expect(nearestSpectrumPresetIndex(28, kSpectrumDensityPresets), 0);
    expect(nearestSpectrumPresetIndex(48, kSpectrumDensityPresets), 1);
    expect(nearestSpectrumPresetIndex(80, kSpectrumDensityPresets), 2);

    final raw = [1.0, 0.7, 0.4, 0.1];
    expect(arrangeSpectrumBands(raw, 0), raw);
    final center = arrangeSpectrumBands(raw, 1);
    expect(center[1], greaterThan(center[0])); // center stronger than edge
    expect(center[2], greaterThan(center[3]));
    final mirror = arrangeSpectrumBands(raw, 2);
    expect(mirror[0], mirror[3]); // left-right mirror symmetry
    expect(mirror[1], mirror[2]);
  });

  testWidgets('FrostedGlass toggles Material Blur smoothly without remounting child State',
      (tester) async {
    int initCount = 0;
    bool blurOn = false;
    late StateSetter setLocal;

    await tester.pumpWidget(MaterialApp(
      home: StatefulBuilder(builder: (_, setState) {
        setLocal = setState;
        return FrostedGlass(
          borderRadius: BorderRadius.circular(20),
          tint: const Color(0xFF22202A),
          blur: blurOn,
          width: 200,
          height: 60,
          child: _MountCounterWidget(onInit: () => initCount++),
        );
      }),
    ));
    expect(initCount, 1);

    setLocal(() => blurOn = true);
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 180));
    expect(initCount, 1); // Child State preserved mid-animation!
    await tester.pumpAndSettle();
    expect(initCount, 1);

    setLocal(() => blurOn = false);
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 180));
    await tester.pumpAndSettle();
    expect(initCount, 1);
  });

  testWidgets('LiquidTabBar glides showLabels smoothly through intermediate labelReveal without overflow',
      (tester) async {
    double reveal = 1.0;
    late StateSetter setLocal;
    await tester.pumpWidget(MaterialApp(
      home: Scaffold(
        body: StatefulBuilder(builder: (_, setState) {
          setLocal = setState;
          return LiquidTabBar(
            items: const [
              (label: 'ホーム', icon: Icons.home_outlined, selectedIcon: Icons.home_rounded),
              (label: '検索', icon: Icons.search_rounded, selectedIcon: Icons.search_rounded),
              (label: 'ライブラリ', icon: Icons.library_music_outlined, selectedIcon: Icons.library_music_rounded),
            ],
            selectedIndex: 0,
            slotWidth: 66.0 + 48.0 * reveal,
            height: 64,
            pillHeight: 46,
            showLabels: reveal >= 0.5,
            labelReveal: reveal,
            pillColor: Colors.purple,
            activeFg: Colors.white,
            inactiveFg: Colors.grey,
            onSelect: (_) {},
          );
        }),
      ),
    ));
    for (final step in const [0.8, 0.5, 0.25, 0.05, 0.0, 0.4, 1.0]) {
      setLocal(() => reveal = step);
      await tester.pump(const Duration(milliseconds: 16));
    }
    expect(find.text('ホーム'), findsOneWidget);
  });

  testWidgets('Audio Spectrum settings expose all mobile controls and switch presets <-> sliders',
      (tester) async {
    tester.view.physicalSize = const Size(1360, 840);
    tester.view.devicePixelRatio = 1.0;
    addTearDown(tester.view.reset);

    final store = SonivaStore()
      ..homeLoading = false
      ..state = const EngineState(
        prefs: PrefsData(spectrumEnabled: true, spectrumAdvanced: false),
      );
    store.selectTab(DesktopTab.settings);
    store.openSettingsPage(SettingsPage.appearance);
    await tester.pumpWidget(SonivaRootApp(injectedStore: store));
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 450));

    expect(find.text('周波数の並び'), findsOneWidget);
    expect(find.text('モーションブラー'), findsOneWidget);
    expect(find.text('高度なカスタム'), findsOneWidget);
    expect(find.text('設定をリセット'), findsOneWidget);
    expect(tester.getSize(find.byKey(const Key('spectrum_basic_presets'))).height, greaterThan(100));
    expect(tester.getSize(find.byKey(const Key('spectrum_advanced_sliders'))).height, 0.0);

    // Enable 高度なカスタム -> collapses preset buttons & expands 5 precision sliders!
    store.state = const EngineState(
      prefs: PrefsData(spectrumEnabled: true, spectrumAdvanced: true),
    );
    store.notifyListeners();
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 700));

    expect(tester.getSize(find.byKey(const Key('spectrum_basic_presets'))).height, 0.0);
    expect(tester.getSize(find.byKey(const Key('spectrum_advanced_sliders'))).height, greaterThan(150));
    store.dispose();
  });

  testWidgets('Synced lyrics accurately center active multi-line lyric inside viewport',
      (tester) async {
    tester.view.physicalSize = const Size(1360, 840);
    tester.view.devicePixelRatio = 1.0;
    addTearDown(tester.view.reset);

    // 28 wrapped long lines so a naive height guess would drift way off-screen!
    final lines = List.generate(
      28,
      (i) => LyricLine(
        s: i * 4000,
        e: (i + 1) * 4000,
        t: 'Line $i: これはとても長い同期歌詞のテスト文字列で複数行に折り返されます',
      ),
    );

    final store = SonivaStore()
      ..homeLoading = false
      ..state = EngineState(
        current: const Song(v: 'vid_lyr', t: 'Test Song', artistText: 'Tester'),
        dur: 120000,
        lyricsResolved: true,
        lyrics: LyricsInfo(synced: true, formatLabel: 'LRC', lines: lines),
      );
    store.tickNotifier.value = const TickFrame(pos: 73000, dur: 120000, playing: true);

    await tester.pumpWidget(SonivaRootApp(injectedStore: store));
    await tester.pump();
    await tester.tap(find.byKey(const Key('playbar_expand_area')));
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 700));

    // Open Lyrics tab (active line is index 18 -> 72000ms)
    await tester.tap(find.text('歌詞'));
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 250));
    await tester.pump(const Duration(milliseconds: 500));
    await tester.pump(const Duration(milliseconds: 50));

    final activeFinder = find.textContaining('Line 18:');
    expect(activeFinder, findsOneWidget);
    final activeCenterY = tester.getCenter(activeFinder).dy;
    final scrollRect = tester.getRect(find.byType(SingleChildScrollView).last);
    // Must be centered right inside the lyrics viewport (within 24px of vertical center!)
    expect((activeCenterY - scrollRect.center.dy).abs(), lessThan(24.0));

    // Advance playback to Line 24 (96500ms) -> smoothly centers Line 24 too!
    store.tickNotifier.value = const TickFrame(pos: 96500, dur: 120000, playing: true);
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 100));
    await tester.pump(const Duration(milliseconds: 650));

    final nextCenterY = tester.getCenter(find.textContaining('Line 24:')).dy;
    expect((nextCenterY - scrollRect.center.dy).abs(), lessThan(24.0));
    store.dispose();
  });

  test('targetWaveformBaselineFrac matches exact mobile SeekWaveformRenderer values', () {
    expect(targetWaveformBaselineFrac(0), closeTo(0.80, 0.001)); // 上側のみ
    expect(targetWaveformBaselineFrac(1), closeTo(0.20, 0.001)); // 下側のみ
    expect(targetWaveformBaselineFrac(2), closeTo(0.59, 0.001)); // 両方
  });

  testWidgets('WavySeekBar renders mobile waveform cleanly across Upper/Lower/Both positions',
      (tester) async {
    int pos = 2;
    late StateSetter setLocal;
    final cs = const EngineState().coreScheme;
    await tester.pumpWidget(MaterialApp(
      home: Scaffold(
        body: Center(
          child: SizedBox(
            width: 360,
            child: StatefulBuilder(builder: (_, setState) {
              setLocal = setState;
              return WavySeekBar(
                progress: 0.42,
                buffered: 0.85,
                playing: true,
                showWaveform: true,
                waveformPos: pos,
                peaks: List.generate(48, (i) => 0.2 + 0.7 * ((i % 7) / 6.0)),
                cs: cs,
                onDrag: (_) {},
                onSeek: (_) {},
              );
            }),
          ),
        ),
      ),
    ));
    for (final next in const [0, 1, 2]) {
      setLocal(() => pos = next);
      await tester.pump(const Duration(milliseconds: 60));
    }
    expect(find.byType(WavySeekBar), findsOneWidget);
  });

  test('AppThemeStyle maps mobile picker order (Material, Solid, Graphite, Everything) & red Everything signal', () {
    expect(AppThemeStyle.pickerLabels, ['Material', 'Solid', 'Graphite', 'Everything']);
    for (int idx = 0; idx < 4; idx++) {
      final id = AppThemeStyle.fromPickerIndex(idx);
      expect(AppThemeStyle.pickerIndex(id), idx);
    }
    expect(AppThemeStyle.fromPickerIndex(2), AppThemeStyle.graphite);
    expect(AppThemeStyle.fromPickerIndex(3), AppThemeStyle.everything);

    final evScheme = SonivaScheme.fromJson({
      'appTheme': AppThemeStyle.everything,
      'dark': true,
      'primary': 0xFFFFFFFF,
      'surface': 0xFF000000,
      'inverseSurface': 0xFFFFFFFF,
      'inverseOnSurface': 0xFF000000,
    });
    expect(evScheme.style.ev, 1.0);
    expect(evScheme.signalAccent, kNothingRed);
    expect(evScheme.tabPillFill, const Color(0xFFFFFFFF));
    expect(evScheme.tabActiveFg, const Color(0xFF000000));
  });

  test('computeSonivaTransitionPose uses wider horizontal travel while keeping 50/50 symmetry', () {
    final midOut = computeSonivaTransitionPose(0.25, true);
    final midIn = computeSonivaTransitionPose(0.75, true);
    expect(midOut.tx.abs(), greaterThan(55.0));
    expect(midIn.tx.abs(), greaterThan(55.0));
    expect(midOut.tx.abs(), closeTo(midIn.tx.abs(), 0.5));
  });

  test('computeJacketFadeMaskStops keeps resting jacket 100% opaque across all window sizes', () {
    for (final (sz, drawerP) in const [
      (Size(1360, 840), 0.0),
      (Size(1360, 840), 1.0),
      (Size(960, 680), 0.0),
      (Size(1920, 1080), 0.0),
      (Size(620, 920), 0.0),
    ]) {
      final st = computePlayerStageLayout(
        size: sz,
        drawerP: drawerP,
        showWaveform: false,
      );
      final stops = computeJacketFadeMaskStops(st.artRect, st.swipeZoneW, st.portrait);
      expect(stops.length, 4);
      if (st.portrait) {
        expect(stops[1] * st.swipeZoneW, lessThanOrEqualTo(st.artRect.left));
        expect(stops[2] * st.swipeZoneW, greaterThanOrEqualTo(st.artRect.right));
      } else {
        // Resting jacket right edge must sit strictly inside the opaque [0..s0] region with generous clearance!
        final fadeStartPx = stops[1] * st.swipeZoneW;
        expect(fadeStartPx, greaterThan(st.artRect.right + 14.0),
            reason: 'Mask encroached resting jacket on $sz (drawerP=$drawerP)');
        expect(st.swipeZoneW - fadeStartPx, greaterThanOrEqualTo(24.0));
      }
    }
  });

  testWidgets('Appearance exposes App, Jacket, Control themes & PC-exclusive Everything inverted dots',
      (tester) async {
    tester.view.physicalSize = const Size(1360, 840);
    tester.view.devicePixelRatio = 1.0;
    addTearDown(tester.view.reset);

    final store = SonivaStore()
      ..homeLoading = false
      ..state = const EngineState(
        prefs: PrefsData(appTheme: AppThemeStyle.graphite, dynPlayer: false),
      );
    store.selectTab(DesktopTab.settings);
    store.openSettingsPage(SettingsPage.appearance);
    await tester.pumpWidget(SonivaRootApp(injectedStore: store));
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 600));

    expect(find.text('アプリ全体のテーマ'), findsOneWidget);
    expect(find.text('デザインスタイル'), findsOneWidget);
    expect(find.byKey(const Key('app_theme_picker')), findsOneWidget);
    expect(find.byKey(const Key('player_art_theme_picker')), findsOneWidget);
    expect(find.byKey(const Key('player_ctrl_theme_picker')), findsOneWidget);
    expect(find.text('ジャケット表示'), findsOneWidget);
    expect(find.text('コントロール'), findsOneWidget);
    expect(find.text('Lean'), findsNWidgets(2));
    expect(tester.getSize(find.byKey(const Key('ev_fg_invert_dots_collapsible'))).height, 0.0);

    // Everything mode collapses accent controls, shows red notice, expands PC-exclusive dot toggle, and draws fixed BG dots
    store.state = EngineState(
      prefs: const PrefsData(
        appTheme: AppThemeStyle.everything,
        dynPlayer: false,
        desktopEvForegroundInvertDots: false,
      ),
      coreScheme: SonivaScheme.fromJson({
        'appTheme': AppThemeStyle.everything,
        'dark': true,
        'primary': 0xFFFFFFFF,
        'surface': 0xFF000000,
      }),
    );
    store.notifyListeners();
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 700));

    expect(tester.getSize(find.byKey(const Key('everything_accent_locked_notice'))).height, greaterThan(20.0));
    expect(tester.getSize(find.byKey(const Key('accent_controls_collapsible'))).height, 0.0);
    expect(tester.getSize(find.byKey(const Key('ev_fg_invert_dots_collapsible'))).height, greaterThan(20.0));
    expect(find.byKey(const Key('everything_bg_dots')), findsOneWidget);
    expect(find.byKey(const Key('everything_fg_invert_dots')), findsNothing);

    // Enabling PC-exclusive foreground inverted dots moves dot layer to foreground with BlendMode.difference!
    store.state = EngineState(
      prefs: const PrefsData(
        appTheme: AppThemeStyle.everything,
        dynPlayer: false,
        desktopEvForegroundInvertDots: true,
      ),
      coreScheme: SonivaScheme.fromJson({
        'appTheme': AppThemeStyle.everything,
        'dark': true,
        'primary': 0xFFFFFFFF,
        'surface': 0xFF000000,
      }),
    );
    store.notifyListeners();
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 120));

    expect(find.byKey(const Key('everything_bg_dots')), findsNothing);
    expect(find.byKey(const Key('everything_fg_invert_dots')), findsOneWidget);

    // Cycle all 4 Jacket & Control themes in Live Preview + Now Playing with zero layout/paint errors
    for (final t in const [
      PlayerThemeStyle.solid,
      PlayerThemeStyle.lean,
      PlayerThemeStyle.everything,
      PlayerThemeStyle.material,
    ]) {
      store.state = EngineState(
        current: const Song(v: 'vid_t', t: '2001 TG-Technology', artistText: 'レイニーポップ'),
        playing: true,
        dur: 237000,
        prefs: PrefsData(
          appTheme: AppThemeStyle.everything,
          playerArtTheme: t,
          playerCtrlTheme: t,
          seekWaveform: true,
          spectrumEnabled: true,
          desktopEvForegroundInvertDots: true,
        ),
        coreScheme: SonivaScheme.fromJson({
          'appTheme': AppThemeStyle.everything,
          'dark': true,
          'primary': 0xFFFFFFFF,
          'surface': 0xFF000000,
        }),
        playerScheme: SonivaScheme.fromJson({
          'artTheme': t,
          'ctrlTheme': t,
          'dark': true,
          'primary': t == PlayerThemeStyle.everything ? 0xFFFFFFFF : 0xFFD0BCFF,
          'surface': t == PlayerThemeStyle.everything ? 0xFF000000 : 0xFF141218,
        }),
      );
      store.notifyListeners();
      await tester.pump(const Duration(milliseconds: 160));
    }
    store.dispose();
  });

  test('Everything grain & dot RGBA tiles strictly satisfy Skia premultiplied invariant (zero TV static)', () {
    final grain = generateNothingGrainRgba(64);
    expect(grain.length, 64 * 64 * 4);
    int maxA = 0;
    for (int i = 0; i < grain.length; i += 4) {
      final r = grain[i];
      final g = grain[i + 1];
      final b = grain[i + 2];
      final a = grain[i + 3];
      expect(r, lessThanOrEqualTo(a), reason: 'Non-premultiplied R=$r > A=$a causes TV static');
      expect(g, lessThanOrEqualTo(a));
      expect(b, lessThanOrEqualTo(a));
      if (a > maxA) maxA = a;
    }
    expect(maxA, greaterThan(0));
    expect(maxA, lessThanOrEqualTo(14));

    final dot = generateNothingDotTileRgba(64, coreR: 2.0, fadeR: 3.1);
    int litPixels = 0;
    for (int i = 0; i < dot.length; i += 4) {
      final r = dot[i];
      final g = dot[i + 1];
      final b = dot[i + 2];
      final a = dot[i + 3];
      expect(r, lessThanOrEqualTo(a));
      expect(g, lessThanOrEqualTo(a));
      expect(b, lessThanOrEqualTo(a));
      if (a > 0) litPixels++;
    }
    expect(litPixels, greaterThan(8));
    expect(litPixels, lessThan(80));
    expect(computeNothingGridPitch(502.0), closeTo(125.5, 0.01)); // jp.nothing.tech 566px viewport parity
    expect(computeNothingGridPitch(1216.0), closeTo(121.6, 0.01));
  });

  test('computeStageStripPalette guarantees crisp high-contrast labels on all 4 themes', () {
    for (final ctrl in const [
      PlayerThemeStyle.material,
      PlayerThemeStyle.solid,
      PlayerThemeStyle.lean,
      PlayerThemeStyle.everything,
    ]) {
      final ps = SonivaScheme.fromJson({
        'ctrlTheme': ctrl,
        'dark': true,
        'surfaceHigh': 0xFF26242C,
        'onSurface': 0xFFE6E1E5,
        'onSurfaceVariant': 0xFFCAC4D0,
        'secondaryContainer': 0xFF4A4458,
        'onSecondaryContainer': 0xFFE8DEF8,
        'inverseSurface': 0xFFFFFFFF,
        'inverseOnSurface': 0xFF0A0A0A,
      });
      final pal = computeStageStripPalette(ps, true);
      expect(pal.inactiveFg.computeLuminance(), greaterThan(0.55));
      if (ctrl == PlayerThemeStyle.lean) {
        // Lean MUST NOT route white@14% through FrostedGlass (which turned it opaque light grey!)
        expect(pal.useFrostedGlass, isFalse);
        expect(pal.containerBg.computeLuminance(), lessThan(0.10));
      } else if (ctrl == PlayerThemeStyle.solid) {
        expect(pal.borderless, isTrue);
      } else if (ctrl == PlayerThemeStyle.everything) {
        expect(pal.useFrostedGlass, isFalse);
        expect(pal.containerBg.computeLuminance(), lessThan(0.05));
      }
    }
  });

  test('SolidBleed edge-stretch math and expandMorph schedule guarantee flicker-free handoff', () {
    // Mirrored axis map keeps seam continuous (srcEnd maps to dstStart when mirrored!)
    final bot = solidAxisMap(0.8, 1.0, 400.0, 800.0, true);
    expect(bot.scale * 1.0 + bot.translate, closeTo(400.0, 0.01));
    expect(bot.scale * 0.8 + bot.translate, closeTo(800.0, 0.01));
    expect(solidStripFrac(200, 400, 3.2, 0.12, 0.28), closeTo(0.15625, 0.001));

    // expandMorph keeps sharp Solid hidden (bleedBlurMix == 1.0) until p >= 0.88 -> ZERO double-image!
    final mid = computeSolidExpandMorph(0.55);
    expect(mid.bleedAlpha, greaterThan(0.65));
    expect(mid.bleedBlurMix, closeTo(1.0, 0.001));
    expect(mid.artHide, closeTo(0.0, 0.001));
    expect(mid.artEdgeFeatherPrimary, greaterThan(0.60));

    final end = computeSolidExpandMorph(1.0);
    expect(end.bleedAlpha, closeTo(1.0, 0.001));
    expect(end.bleedBlurMix, closeTo(0.0, 0.001));
    expect(end.artHide, closeTo(1.0, 0.001));

    // Cascaded anisotropic blur MUST keep every single pass <= 9.5px so Skia never pixelates into mosaic blocks!
    for (final (sx, sy) in const [(44.0, 30.0), (17.5, 12.0), (8.0, 8.0)]) {
      final plan = computeSmoothBlurPasses(sx, sy);
      expect(plan.passes, greaterThanOrEqualTo(1));
      expect(plan.passX, lessThanOrEqualTo(9.5));
      expect(plan.passY, lessThanOrEqualTo(9.5));
    }
  });

  testWidgets('Solid empty state renders clean rounded placeholder without fog feather when nothing is playing',
      (tester) async {
    tester.view.physicalSize = const Size(1280, 800);
    tester.view.devicePixelRatio = 1.0;
    addTearDown(tester.view.reset);

    final store = SonivaStore()
      ..homeLoading = false
      ..state = EngineState(
        current: null,
        prefs: const PrefsData(playerArtTheme: PlayerThemeStyle.solid),
        playerScheme: SonivaScheme.fromJson({
          'artTheme': PlayerThemeStyle.solid,
          'dark': true,
          'surface': 0xFF141218,
          'primary': 0xFFD0BCFF,
        }),
      );
    await tester.pumpWidget(SonivaRootApp(injectedStore: store));
    await tester.pump();
    await tester.tap(find.byKey(const Key('playbar_expand_area')));
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 700));
    expect(find.text('再生中の曲はありません'), findsOneWidget);
    expect(tester.takeException(), isNull);
    store.dispose();
  });

  testWidgets('Narrow/vertical window compacts dock to icon-only + 64px pills with hover push-aside and zero overflow',
      (tester) async {
    const narrowWin = Size(480, 860);
    final rest = computeDockMetrics(narrowWin, true);
    expect(rest.narrow, isTrue);
    expect(rest.showLabels, isFalse);
    expect(rest.barW, kDockHeight);
    expect(rest.volW, kDockHeight);
    expect(rest.setW, kDockHeight);
    expect(rest.tabRect.left, greaterThanOrEqualTo(14.0));
    expect(rest.setRect.right, lessThanOrEqualTo(narrowWin.width - 14.0));

    // Hover PlayBar -> expands rightward inside Right Zone while Volume + Settings stay stationary & blur-fade in place!
    final barHov = computeDockMetrics(narrowWin, true, barHoverP: 1.0);
    expect(barHov.tabRect, rest.tabRect); // Left Zone strictly untouched!
    expect(barHov.barW, greaterThan(200.0));
    expect(barHov.volRect.left, closeTo(rest.volRect.left, 0.01)); // NO shifting!
    expect(barHov.setRect.left, closeTo(rest.setRect.left, 0.01)); // NO shifting!
    expect(barHov.volPushVis, closeTo(0.0, 0.001));
    expect(barHov.setPushVis, closeTo(0.0, 0.001));
    expect(barHov.barPushVis, closeTo(1.0, 0.001));
    expect(barHov.playbarRect.left, lessThanOrEqualTo(rest.playbarRect.left + 0.1));
    expect(barHov.playbarRect.right, greaterThanOrEqualTo(rest.playbarRect.right - 0.1));

    // Hover Volume -> expands strictly inside Right Zone while PlayBar + Settings stay stationary & blur-fade in place!
    final volHov = computeDockMetrics(narrowWin, true, volHoverP: 1.0);
    expect(volHov.tabRect, rest.tabRect); // Left Zone strictly untouched!
    expect(volHov.volW, greaterThan(160.0));
    expect(volHov.volRect.left, greaterThanOrEqualTo(volHov.rightZoneRect.left - 0.1));
    expect(volHov.playbarRect.left, closeTo(rest.playbarRect.left, 0.01)); // NO shifting!
    expect(volHov.setRect.left, closeTo(rest.setRect.left, 0.01)); // NO shifting!
    expect(volHov.barPushVis, closeTo(0.0, 0.001));
    expect(volHov.setPushVis, closeTo(0.0, 0.001));
    expect(volHov.volPushVis, closeTo(1.0, 0.001));
    expect(volHov.volRect.left, lessThanOrEqualTo(rest.volRect.left + 0.1));
    expect(volHov.volRect.right, greaterThanOrEqualTo(rest.volRect.right - 0.1));

    // Render full vertical app window with labels pref ON -> zero Flutter RenderFlex overflow!
    tester.view.physicalSize = narrowWin;
    tester.view.devicePixelRatio = 1.0;
    addTearDown(tester.view.reset);

    final store = SonivaStore()
      ..homeLoading = false
      ..state = const EngineState(
        current: Song(v: 'v1', t: 'Narrow Track', artistText: 'Artist'),
        prefs: PrefsData(desktopShowTabLabels: true),
      );
    await tester.pumpWidget(SonivaRootApp(injectedStore: store));
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 500));
    expect(tester.takeException(), isNull);
    store.dispose();
  });

  test('TrackSourceKind distinguishes YTM, YT, SoundCloud, and Local with mobile icons', () {
    const ytm = Song(v: 'abc123', t: 'Music Track', vid: false);
    const yt = Song(v: 'abc123', t: 'Video Track', vid: true);
    const sc = Song(v: 'sc:999', t: 'SC Track');
    const loc = Song(v: 'local:1', t: 'Local Track');

    expect(ytm.sourceKind, TrackSourceKind.ytm);
    expect(ytm.resolvedPlayerChip, 'YTM');
    expect(trackSourceIcon(ytm.sourceKind), Icons.play_circle_outline_rounded);

    expect(yt.sourceKind, TrackSourceKind.yt);
    expect(yt.resolvedPlayerChip, 'YT');
    expect(trackSourceIcon(yt.sourceKind), Icons.play_arrow_rounded);

    expect(sc.sourceKind, TrackSourceKind.soundCloud);
    expect(sc.resolvedPlayerChip, 'SoundCloud');
    expect(sc.resolvedListChip, 'SC');
    expect(trackSourceIcon(sc.sourceKind), Icons.cloud_outlined);

    expect(loc.sourceKind, TrackSourceKind.local);
    expect(loc.resolvedPlayerChip, 'ローカル');
    expect(trackSourceIcon(loc.sourceKind), Icons.folder_outlined);
  });

  testWidgets('Portrait Solid header 3 buttons stay clickable and BPM popup never scrolls',
      (tester) async {
    tester.view.physicalSize = const Size(480, 860);
    tester.view.devicePixelRatio = 1.0;
    addTearDown(tester.view.reset);

    final store = SonivaStore()
      ..homeLoading = false
      ..state = EngineState(
        playing: true,
        current: const Song(v: 'v1', t: 'Portrait Song', artistText: 'Artist'),
        bpm: const BpmInfo(
          value: 150.0,
          isEst: true,
          rangeSummary: '148–152 BPM',
          key: 'C Major',
          camelot: '8B',
          sourceLabel: '端末内解析',
          caution: '端末内解析のため、実際の BPM と異なる場合があります。',
        ),
        prefs: const PrefsData(playerArtTheme: PlayerThemeStyle.solid),
        playerScheme: SonivaScheme.fromJson({
          'artTheme': PlayerThemeStyle.solid,
          'dark': true,
          'surface': 0xFF141218,
          'primary': 0xFFD0BCFF,
        }),
      );
    await tester.pumpWidget(SonivaRootApp(injectedStore: store));
    await tester.pump();
    await tester.tap(find.byKey(const Key('playbar_expand_area')));
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 700));

    // 1) Top-right Quick Settings button in Portrait Solid MUST receive tap (never blocked by jacket!)
    await tester.tap(find.byIcon(Icons.auto_awesome_rounded));
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 500));
    expect(find.text('DSEE 高域補完'), findsOneWidget);

    // Dismiss Quick popup via close button
    await tester.tap(find.byKey(const Key('chip_popup_close')));
    for (int i = 0; i < 8; i++) {
      await tester.pump(const Duration(milliseconds: 80));
    }
    expect(find.text('DSEE 高域補完'), findsNothing);

    // 2) BPM popup with full range/key/source/2-line caution MUST NEVER wrap in Scrollable!
    await tester.tap(find.byKey(const Key('player_bpm_chip')));
    for (int i = 0; i < 8; i++) {
      await tester.pump(const Duration(milliseconds: 80));
    }
    expect(find.text('解析ソース: 端末内解析'), findsOneWidget);
    expect(find.textContaining('端末内解析のため'), findsOneWidget);
    expect(
      find.ancestor(
        of: find.text('解析ソース: 端末内解析'),
        matching: find.byType(SingleChildScrollView),
      ),
      findsNothing,
    );
    expect(tester.takeException(), isNull);
    store.dispose();
  });

  test('solveMotionBlurPassAlphas matches exact base opacity across stacked 4-pass Porter-Duff blend', () {
    for (final target in const [0.15, 0.35, 0.64, 0.85, 0.95]) {
      final p = solveMotionBlurPassAlphas(target);
      expect(p.a3, lessThan(p.a2));
      expect(p.a2, lessThan(p.a1));
      expect(p.a1, lessThan(p.a0));
      final combined = 1.0 -
          (1.0 - p.a3) * (1.0 - p.a2) * (1.0 - p.a1) * (1.0 - p.a0);
      expect(combined, closeTo(target, 1e-4));
    }
  });

  test('Short portrait (460x560) & cramped landscape (640x560) never overflow stage or collide transport', () {
    // Image 1: minimum short portrait window
    final pSt = computePlayerStageLayout(
      size: const Size(460, 560),
      drawerP: 0.0,
      showWaveform: true,
    );
    expect(pSt.portrait, isTrue);
    expect(pSt.artRect.bottom, lessThanOrEqualTo(pSt.titleRect.top + 0.1));
    expect(pSt.transportRect.bottom, lessThanOrEqualTo(pSt.stageTop + pSt.stageH + 0.5));
    expect(pSt.shuffleRect.right, lessThanOrEqualTo(pSt.transportRect.left + 0.5));
    expect(pSt.transportRect.right, lessThanOrEqualTo(pSt.repeatRect.left + 0.5));

    // Image 2: narrow square-ish landscape window
    final lSt = computePlayerStageLayout(
      size: const Size(640, 560),
      drawerP: 0.0,
      showWaveform: true,
    );
    expect(lSt.portrait, isFalse);
    expect(lSt.transportRect.bottom, lessThanOrEqualTo(lSt.stageTop + lSt.stageH + 0.5));
    expect(lSt.shuffleRect.right, lessThan(lSt.transportRect.left));
    expect(lSt.transportRect.right, lessThan(lSt.repeatRect.left));

    // Always-small-tabs pref forces vertical compact dock even on wide 1360x840 windows!
    final compactWide = computeDockMetrics(
      const Size(1360, 840),
      true,
      alwaysCompact: true,
    );
    expect(compactWide.narrow, isTrue);
    expect(compactWide.showLabels, isFalse);
    expect(compactWide.barW, kDockHeight);
    expect(compactWide.volW, kDockHeight);
    expect(compactWide.setW, kDockHeight);
  });

  testWidgets('Volume chip blurs ungrouped above 3-tab strip, Search bar blocks shortcuts, Artists render & Now Playing artist jumps to Artist page',
      (tester) async {
    tester.view.physicalSize = const Size(1360, 840);
    tester.view.devicePixelRatio = 1.0;
    addTearDown(tester.view.reset);

    final store = SonivaStore()
      ..homeLoading = false
      ..activeTab = DesktopTab.search
      ..searchData = const SearchData(
        shelves: [
          Shelf(
            title: 'アーティスト',
            listStyle: true,
            items: [
              MediaItem(
                kind: 'artist',
                title: 'Kenshi Yonezu',
                subtitle: 'アーティスト • 700万人',
                browseId: 'UCUCeZaZeZ-AAgzCHixNgSQw',
              ),
            ],
          ),
        ],
      )
      ..state = EngineState(
        playing: true,
        volume: 0.5,
        current: const Song(
          v: 'v1',
          t: 'Kick Back',
          a: [RefItem(n: 'Kenshi Yonezu', i: 'UCUCeZaZeZ-AAgzCHixNgSQw')],
        ),
        prefs: const PrefsData(
          blur: true,
          spectrumEnabled: true,
          playerArtTheme: PlayerThemeStyle.solid,
        ),
        playerScheme: SonivaScheme.fromJson({
          'artTheme': PlayerThemeStyle.solid,
          'dark': true,
          'surface': 0xFF141218,
          'primary': 0xFFD0BCFF,
        }),
      );

    await tester.pumpWidget(SonivaRootApp(injectedStore: store));
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 500));

    // 1) Artist row MUST appear inside `listStyle: true` Search shelf!
    expect(find.byType(MediaRowTile), findsOneWidget);
    expect(
      find.descendant(
        of: find.byType(MediaRowTile),
        matching: find.text('Kenshi Yonezu'),
      ),
      findsOneWidget,
    );

    // 2) Focus Search bar -> typing `m` / `Space` MUST NOT trigger global mute/toggle shortcuts!
    await tester.tap(find.byType(TextField).first);
    await tester.pump();
    expect(isTextInputFocused(), isTrue);
    await tester.sendKeyEvent(LogicalKeyboardKey.keyM);
    await tester.sendKeyEvent(LogicalKeyboardKey.space);
    await tester.pump();
    expect(store.muted, isFalse);

    // 3) Volume chip uses standalone ungrouped FrostedGlass(blur: true)
    final volGlass = tester.widget<FrostedGlass>(
      find.byKey(const Key('dock_volume_chip')),
    );
    expect(volGlass.grouped, isFalse);
    expect(volGlass.blur, isTrue);

    // 4) Expand Now Playing -> unfocuses Search bar; tap Artist link -> collapses & opens Artist browse page!
    await tester.tap(find.byKey(const Key('playbar_expand_area')));
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 700));
    expect(isTextInputFocused(), isFalse);
    expect(find.byKey(const Key('now_playing_spectrum_slot')), findsOneWidget);

    await tester.tap(find.byKey(const Key('now_playing_artist_link')));
    await tester.pump();
    expect(store.browse, isNotNull);

    // 5) Appearance settings exposes "常に小さいタブを使用する" toggle!
    store.closeBrowse();
    store.selectTab(DesktopTab.settings);
    store.openSettingsPage(SettingsPage.appearance);
    for (int i = 0; i < 10; i++) {
      await tester.pump(const Duration(milliseconds: 100));
    }
    expect(find.text('常に小さいタブを使用する', skipOffstage: false), findsOneWidget);
    expect(tester.takeException(), isNull);
    store.dispose();
  });

  test('PredictiveFilter smoothly leads moving targets and settles identically with zero overshoot', () {
    final f = PredictiveFilter(100.0, omega: 30.0, leadSec: 0.012, maxLeadDelta: 24.0);
    // Feed steady rightward drag steps every 16ms (+20px per step)
    f.setTarget(120.0, 16000);
    f.step(0.016, clampMin: 0.0, clampMax: 200.0);
    final mid1 = f.value;
    expect(mid1, greaterThan(100.0));
    expect(mid1, lessThanOrEqualTo(144.0));

    f.setTarget(140.0, 32000);
    f.step(0.016, clampMin: 0.0, clampMax: 200.0);
    expect(f.value, greaterThan(mid1));

    // Stop dragging -> must settle cleanly onto exact 140.0!
    for (int i = 0; i < 40; i++) {
      if (!f.step(0.016, clampMin: 0.0, clampMax: 200.0)) break;
    }
    expect(f.value, closeTo(140.0, 0.2));
    expect(f.isSettled, isTrue);
  });

  testWidgets('Mouse wheel over dock Volume pill changes volume WITHOUT scrolling Home behind it',
      (tester) async {
    tester.view.physicalSize = const Size(1360, 840);
    tester.view.devicePixelRatio = 1.0;
    addTearDown(tester.view.reset);

    final store = SonivaStore()
      ..homeLoading = false
      ..home = HomeData(
        shelves: [
          for (int i = 0; i < 8; i++)
            Shelf(
              title: 'Shelf $i',
              listStyle: true,
              items: [
                for (int j = 0; j < 4; j++)
                  MediaItem(kind: 'song', v: 's_${i}_$j', t: 'Track $i-$j'),
              ],
            ),
        ],
      )
      ..state = const EngineState(volume: 0.50);

    await tester.pumpWidget(SonivaRootApp(injectedStore: store));
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 500));

    final homeScroll = tester.widget<SingleChildScrollView>(
      find.byType(SingleChildScrollView).first,
    );
    final ctrl = homeScroll.controller!;
    expect(ctrl.offset, closeTo(0.0, 0.1));

    // Scroll down over the dock Volume pill -> MUST lower volume and MUST NOT scroll Home!
    final volCenter = tester.getCenter(find.byKey(const Key('dock_volume_hover_region')));
    final pointer = TestPointer(1, PointerDeviceKind.mouse);
    tester.binding.handlePointerEvent(pointer.hover(volCenter));
    tester.binding.handlePointerEvent(pointer.scroll(const Offset(0, 120)));
    await tester.pump(const Duration(milliseconds: 250));

    expect(store.effectiveVolume, lessThan(0.50));
    expect(ctrl.offset, closeTo(0.0, 0.5));
    store.dispose();
  });

  testWidgets('Home output device button opens shared morph popup with pinned active card and zero header overlap',
      (tester) async {
    tester.view.physicalSize = const Size(1280, 820);
    tester.view.devicePixelRatio = 1.0;
    addTearDown(tester.view.resetPhysicalSize);
    addTearDown(tester.view.resetDevicePixelRatio);

    final store = SonivaStore()
      ..connected = true
      ..homeLoading = false
      ..state = const EngineState(
        outputName: 'JBL Quantum Stream Analog Stereo',
        outputBackend: 'PipeWire',
        outputs: [
          'JBL Quantum Stream Analog Stereo',
          'HDA NVidia Digital Stereo (LCD-MF225X)',
          'HD-Audio Generic ALC1220 Analog',
        ],
      );

    await tester.pumpWidget(SonivaRootApp(injectedStore: store));
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 500));

    final homeOutBtn = find.byKey(const Key('home_output_device_btn'));
    expect(homeOutBtn, findsOneWidget);

    await tester.tap(homeOutBtn);
    for (int i = 0; i < 10; i++) {
      await tester.pump(const Duration(milliseconds: 60));
    }

    expect(find.text('出力デバイス'), findsOneWidget);
    expect(find.text('出力デバイスを選択'), findsOneWidget);
    expect(find.text('PipeWire'), findsOneWidget);
    expect(find.byKey(const Key('output_popup_active_card')), findsOneWidget);
    expect(find.text('利用可能なデバイス'), findsOneWidget);

    // Header subtitle MUST sit cleanly above the pinned active-device card (zero overlap!)
    final subRect = tester.getRect(find.text('出力デバイスを選択'));
    final activeCardRect =
        tester.getRect(find.byKey(const Key('output_popup_active_card')));
    expect(subRect.bottom, lessThan(activeCardRect.top));

    // Close button dismisses cleanly back into Home button
    await tester.tap(find.byKey(const Key('chip_popup_close')));
    for (int i = 0; i < 10; i++) {
      await tester.pump(const Duration(milliseconds: 60));
    }
    expect(find.byKey(const Key('output_popup_active_card')), findsNothing);
    expect(tester.takeException(), isNull);
    store.dispose();
  });

  testWidgets('Now Playing 3-tab switcher applies soft horizontal edge fade mask without clipping pop',
      (tester) async {
    tester.view.physicalSize = const Size(1280, 820);
    tester.view.devicePixelRatio = 1.0;
    addTearDown(tester.view.resetPhysicalSize);
    addTearDown(tester.view.resetDevicePixelRatio);

    final store = SonivaStore()
      ..connected = true
      ..homeLoading = false
      ..state = const EngineState(
        current: Song(v: 'v1', t: 'Fade Song', a: [RefItem(n: 'Artist')]),
        playing: true,
        state: 'PLAYING',
        dur: 180000,
        queue: [Song(v: 'v1', t: 'Fade Song', a: [RefItem(n: 'Artist')])],
        queueIndex: 0,
      );

    await tester.pumpWidget(SonivaRootApp(injectedStore: store));
    await tester.pump();
    await tester.tap(find.byKey(const Key('playbar_expand_area')));
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 700));

    // Open Queue tab, then switch to Lyrics tab and verify horizontal edgeFadePx ShaderMask is active!
    await tester.tap(find.text('次に再生'));
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 400));

    final switcherFinder = find.byKey(const Key('player_subtab_switcher'));
    expect(switcherFinder, findsOneWidget);
    final sw = tester.widget<SonivaTransitionSwitcher>(switcherFinder);
    expect(sw.edgeFadePx, greaterThan(0.0));
    expect(sw.activeEdgeFadePx, greaterThan(sw.edgeFadePx));
    expect(
      find.descendant(of: switcherFinder, matching: find.byType(ShaderMask)),
      findsWidgets,
    );

    await tester.tap(find.text('歌詞'));
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 160));
    await tester.pump(const Duration(milliseconds: 400));
    expect(tester.takeException(), isNull);
    store.dispose();
  });

  test('parseReleaseNotesMarkdown strips details HTML, blocks javascript links, and parses headings/bullets/code', () {
    const raw = '''
Soniva Desktop（`FORM 00.01.000-beta.2`）です。

## 主な変更点

- **Linux 出力対応**: *PipeWire* と `pacat` に対応
1. [詳細を見る](https://github.com/SuperZero1288/Soniva-Desktop/releases)
- [unsafe](javascript:alert(1))

---

<details>
<summary>SHA-256</summary>
`deadbeef`
</details>
''';
    final res = parseReleaseNotesMarkdown(raw);
    expect(res.truncated, isFalse);
    expect(res.blocks.any((b) => b.code.contains('deadbeef')), isFalse);
    expect(
      res.blocks.any((b) => b.spans.any((s) => s.text.contains('SHA-256'))),
      isFalse,
    );
    expect(res.blocks[1].kind, MdBlockKind.heading);
    expect(res.blocks[2].kind, MdBlockKind.bullet);
    expect(res.blocks[2].spans.any((s) => s.bold && s.text == 'Linux 出力対応'), isTrue);
    expect(res.blocks[2].spans.any((s) => s.code && s.text == 'pacat'), isTrue);
    expect(res.blocks[3].kind, MdBlockKind.numbered);
    expect(
      res.blocks[3].spans.any((s) => s.linkUrl == 'https://github.com/SuperZero1288/Soniva-Desktop/releases'),
      isTrue,
    );
    // Unsafe javascript: scheme MUST NOT become a link
    expect(res.blocks[4].spans.every((s) => s.linkUrl == null), isTrue);
    expect(res.blocks[5].kind, MdBlockKind.divider);
  });

  testWidgets('Update dialog keeps buttons clickable inside short window, strips details HTML, and stays dismissed',
      (tester) async {
    tester.view.physicalSize = const Size(640, 560);
    tester.view.devicePixelRatio = 1.0;
    addTearDown(tester.view.resetPhysicalSize);
    addTearDown(tester.view.resetDevicePixelRatio);

    final longNotes = StringBuffer('## 主な変更点\n\n');
    for (int i = 0; i < 25; i++) {
      longNotes.writeln('- **変更項目 $i**: 長めのリリースノート行 `code_$i`');
    }
    longNotes.writeln('\n<details><summary>SHA-256</summary>\n`abc123`\n</details>');

    final store = SonivaStore()
      ..connected = true
      ..homeLoading = false
      ..showUpdateDialog = true
      ..state = EngineState(
        version: '00.01.000-beta.1',
        update: UpdateInfo(
          status: 'available',
          tag: 'FORM-00.01.000-beta.2',
          notes: longNotes.toString(),
          htmlUrl: 'https://github.com/SuperZero1288/Soniva-Desktop/releases/tag/FORM-00.01.000-beta.2',
          assetUrl: 'https://github.com/SuperZero1288/Soniva-Desktop/releases/download/FORM-00.01.000-beta.2/Soniva.exe',
          assetSizeBytes: 46 * 1024 * 1024,
        ),
      );

    await tester.pumpWidget(SonivaRootApp(injectedStore: store));
    for (int i = 0; i < 10; i++) {
      await tester.pump(const Duration(milliseconds: 60));
    }

    expect(find.text('アップデートがあります'), findsOneWidget);
    expect(find.textContaining('<details>'), findsNothing);

    // All 3 bottom action buttons MUST lie strictly inside the 560px viewport height!
    final dlRect = tester.getRect(find.byKey(const Key('update_btn_download')));
    final laterRect = tester.getRect(find.byKey(const Key('update_btn_later')));
    final ghRect = tester.getRect(find.byKey(const Key('update_btn_github')));
    expect(dlRect.bottom, lessThanOrEqualTo(560.0));
    expect(laterRect.bottom, lessThanOrEqualTo(560.0));
    expect(ghRect.bottom, lessThanOrEqualTo(560.0));

    // Tap "あとで" -> dialog smoothly closes and stays closed!
    await tester.tap(find.byKey(const Key('update_btn_later')));
    for (int i = 0; i < 12; i++) {
      await tester.pump(const Duration(milliseconds: 60));
    }
    expect(store.showUpdateDialog, isFalse);
    expect(find.byKey(const Key('soniva_update_dialog_card')), findsNothing);
    expect(tester.takeException(), isNull);
    store.dispose();
  });

  testWidgets('AccountLoginCards provides token-free browser login for both YouTube Music & SoundCloud',
      (tester) async {
    tester.view.physicalSize = const Size(1100, 800);
    tester.view.devicePixelRatio = 1.0;
    addTearDown(tester.view.resetPhysicalSize);
    addTearDown(tester.view.resetDevicePixelRatio);

    final store = SonivaStore()
      ..connected = true
      ..homeLoading = false
      ..activeTab = DesktopTab.settings
      ..state = const EngineState(
        auth: AuthInfo(
          ytmPendingCode: 'ABCD-EFGH',
          ytmPendingUrl: 'https://www.google.com/device?user_code=ABCD-EFGH',
          scPending: true,
          scStatus: '開いたログインウィンドウで SoundCloud にサインインしてください…',
        ),
      );

    await tester.pumpWidget(SonivaRootApp(injectedStore: store));
    await tester.pump();
    await tester.tap(find.text('アカウント連携'));
    for (int i = 0; i < 10; i++) {
      await tester.pump(const Duration(milliseconds: 60));
    }

    // Zero raw cookie or oauth_token paste fields!
    expect(find.textContaining('SAPISID'), findsNothing);
    expect(find.textContaining('oauth_token'), findsNothing);
    expect(find.byKey(const Key('ytm_device_code_card')), findsOneWidget);
    expect(find.text('ABCD-EFGH'), findsOneWidget);
    expect(find.byKey(const Key('ytm_copy_code_btn')), findsOneWidget);
    expect(find.byKey(const Key('sc_login_waiting_card')), findsOneWidget);
    expect(tester.takeException(), isNull);
    store.dispose();
  });

  test('Compact dock PlayBar hover clamps strictly to Settings right edge and Volume expands on Player screen', () {
    for (final win in const [Size(480, 860), Size(1280, 800)]) {
      final rest = computeDockMetrics(win, true, alwaysCompact: true);
      final barHov = computeDockMetrics(win, true, alwaysCompact: true, barHoverP: 1.0);
      // Expanded PlayBar must NEVER extend past the Settings icon right edge!
      expect(barHov.playbarRect.right, lessThanOrEqualTo(rest.setRect.right + 0.1));
      expect(barHov.playbarRect.right, closeTo(rest.setRect.right, 0.1));

      // On Player screen (expandP = 1.0) in compact/narrow dock, hovering Volume MUST expand across Right Zone!
      final playerVolHov = computeDockMetrics(
        win,
        true,
        alwaysCompact: true,
        volHoverP: 1.0,
        expandP: 1.0,
      );
      expect(playerVolHov.volW, closeTo(rest.setRect.right - rest.playbarRect.left, 0.1));
      expect(playerVolHov.volRect.left, closeTo(rest.playbarRect.left, 0.1));
      expect(playerVolHov.volRect.right, closeTo(rest.setRect.right, 0.1));
      expect(playerVolHov.barPushVis, closeTo(0.0, 0.001));
      expect(playerVolHov.setPushVis, closeTo(0.0, 0.001));
      expect(playerVolHov.volContentReveal, closeTo(1.0, 0.001));
    }

    // findActiveLyricIndex must return -1 before the first lyric starts (no premature intro highlight!)
    const lines = [
      LyricLine(s: 8000, e: 12000, t: 'First line'),
      LyricLine(s: 12000, e: 16000, t: 'Second line'),
    ];
    expect(findActiveLyricIndex(lines, 0), -1);
    expect(findActiveLyricIndex(lines, 7999), -1);
    expect(findActiveLyricIndex(lines, 8000), 0);
    expect(findActiveLyricIndex(lines, 12500), 1);
  });

  testWidgets('Library renders rich sections, login CTA, and Dock prioritizes tab hits over underlying widgets',
      (tester) async {
    tester.view.physicalSize = const Size(1280, 800);
    tester.view.devicePixelRatio = 1.0;
    addTearDown(tester.view.resetPhysicalSize);
    addTearDown(tester.view.resetDevicePixelRatio);

    final store = SonivaStore()
      ..connected = true
      ..homeLoading = false
      ..activeTab = DesktopTab.library
      ..state = const EngineState(
        auth: AuthInfo(ytmLoggedIn: true, ytmName: 'Tester'),
      )
      ..library = const LibraryData(
        ytmPlaylists: [
          MediaItem(kind: 'playlist', browseId: 'VLPL1', title: 'My Mix'),
        ],
        ytmArtists: [
          MediaItem(kind: 'artist', browseId: 'UC1', title: 'Camellia'),
        ],
        ytmAlbums: [
          MediaItem(kind: 'album', browseId: 'MPRE1', title: 'crystallized'),
        ],
        ytmLiked: [
          Song(v: 'v1', t: 'crystallized', artistText: 'Camellia'),
        ],
      );

    await tester.pumpWidget(SonivaRootApp(injectedStore: store));
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 300));

    expect(find.text('高く評価した曲'), findsOneWidget);
    expect(find.text('My Mix'), findsOneWidget);
    expect(find.text('Camellia'), findsWidgets);
    expect(find.byKey(const Key('dock_hit_shield')), findsOneWidget);

    // Library horizontal edge fade mask applies ONLY when homeCategoryBg == 0 (なし)!
    final switcherBgOn = tester.widget<SonivaTransitionSwitcher>(
      find.byKey(const Key('library_tab_switcher')),
    );
    expect(switcherBgOn.edgeFadePx, 0.0);

    store.state = const EngineState(
      auth: AuthInfo(ytmLoggedIn: true, ytmName: 'Tester'),
      prefs: PrefsData(homeCategoryBg: 0, localMediaEnabled: true),
    );
    store.notifyListeners();
    await tester.pump();
    final switcherBgOff = tester.widget<SonivaTransitionSwitcher>(
      find.byKey(const Key('library_tab_switcher')),
    );
    expect(switcherBgOff.edgeFadePx, greaterThan(0.0));
    expect(tester.takeException(), isNull);
    store.dispose();
  });

  testWidgets('AnimatedItemColumn smoothly animates local item additions and removals without snap',
      (tester) async {
    List<String> dirs = ['C:/Music/A'];
    late StateSetter setLocal;

    await tester.pumpWidget(MaterialApp(
      home: Scaffold(
        body: StatefulBuilder(builder: (_, setState) {
          setLocal = setState;
          return AnimatedItemColumn<String>(
            items: dirs,
            keyOf: (d) => d,
            itemBuilder: (_, d, _) => SizedBox(height: 40, child: Text(d)),
          );
        }),
      ),
    ));
    expect(find.text('C:/Music/A'), findsOneWidget);

    setLocal(() => dirs = ['C:/Music/A', 'C:/Music/B']);
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 120));
    expect(find.text('C:/Music/B'), findsOneWidget);
    await tester.pumpAndSettle();

    setLocal(() => dirs = ['C:/Music/A']);
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 120));
    // Still animating out mid-flight before disposal!
    expect(find.text('C:/Music/B'), findsOneWidget);
    await tester.pumpAndSettle();
    expect(find.text('C:/Music/B'), findsNothing);
    expect(tester.takeException(), isNull);
  });

  testWidgets('Home shows logged-in YTM and SC icons to the left of output device button',
      (tester) async {
    tester.view.physicalSize = const Size(1280, 820);
    tester.view.devicePixelRatio = 1.0;
    addTearDown(tester.view.resetPhysicalSize);
    addTearDown(tester.view.resetDevicePixelRatio);

    final store = SonivaStore()
      ..connected = true
      ..homeLoading = false
      ..state = const EngineState(
        auth: AuthInfo(ytmLoggedIn: false, scLoggedIn: false),
        prefs: PrefsData(blur: false),
      );
    await tester.pumpWidget(SonivaRootApp(injectedStore: store));
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 250));

    expect(find.byKey(const Key('home_output_device_btn')), findsOneWidget);
    expect(find.byKey(const Key('home_auth_ytm_icon')), findsNothing);
    expect(find.byKey(const Key('home_auth_sc_icon')), findsNothing);

    // YTM only -> 1 icon strictly left of output device button
    store.state = const EngineState(
      auth: AuthInfo(ytmLoggedIn: true, ytmName: 'Zero', scLoggedIn: false),
      prefs: PrefsData(blur: false),
    );
    store.notifyListeners();
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 200));

    expect(find.byKey(const Key('home_auth_ytm_icon')), findsOneWidget);
    expect(find.byKey(const Key('home_auth_sc_icon')), findsNothing);
    final devX = tester.getTopLeft(find.byKey(const Key('home_output_device_btn'))).dx;
    final ytmX = tester.getTopLeft(find.byKey(const Key('home_auth_ytm_icon'))).dx;
    expect(ytmX, lessThan(devX));

    // Both YTM & SC logged in -> both icons rendered to the left of output device button
    store.state = const EngineState(
      auth: AuthInfo(
        ytmLoggedIn: true,
        ytmName: 'Zero',
        scLoggedIn: true,
        scName: 'ZeroSC',
      ),
      prefs: PrefsData(blur: false),
    );
    store.notifyListeners();
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 200));

    expect(find.byKey(const Key('home_auth_ytm_icon')), findsOneWidget);
    expect(find.byKey(const Key('home_auth_sc_icon')), findsOneWidget);
    final scX = tester.getTopLeft(find.byKey(const Key('home_auth_sc_icon'))).dx;
    expect(scX, lessThan(devX));
    expect(tester.takeException(), isNull);
    store.dispose();
  });

  testWidgets('Discord settings expose YTM/SC listen button toggles and live preview button',
      (tester) async {
    tester.view.physicalSize = const Size(1280, 820);
    tester.view.devicePixelRatio = 1.0;
    addTearDown(tester.view.resetPhysicalSize);
    addTearDown(tester.view.resetDevicePixelRatio);

    final store = SonivaStore()
      ..connected = true
      ..homeLoading = false
      ..activeTab = DesktopTab.settings
      ..settingsPage = SettingsPage.discord
      ..state = const EngineState(
        current: Song(v: 'dkYHgxfQZBA', t: 'crystallized', artistText: 'かめりあ', d: 277),
        playing: true,
        prefs: PrefsData(
          blur: false,
          dcRpc: true,
          dcBtnYtm: true,
          dcBtnSc: false,
        ),
      );

    await tester.pumpWidget(SonivaRootApp(injectedStore: store));
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 300));

    expect(find.text('「YouTube Musicで聴く」ボタン'), findsOneWidget);
    expect(find.text('「SoundCloudで聴く」ボタン'), findsOneWidget);
    expect(find.byKey(const Key('discord_preview_listen_btn')), findsOneWidget);
    expect(find.text('YouTube Musicで聴く'), findsOneWidget);

    // Turning off YTM listen button removes preview button smoothly
    store.state = const EngineState(
      current: Song(v: 'dkYHgxfQZBA', t: 'crystallized', artistText: 'かめりあ', d: 277),
      playing: true,
      prefs: PrefsData(
        blur: false,
        dcRpc: true,
        dcBtnYtm: false,
        dcBtnSc: false,
      ),
    );
    store.notifyListeners();
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 650));
    expect(find.byKey(const Key('discord_preview_listen_btn')), findsNothing);
    expect(tester.takeException(), isNull);
    store.dispose();
  });

  test('Mix Studio DSP curves, beat snapping, and presets match :core Setlist math', () {
    // Volume curves (tRaw, curve)
    final (vOut0, vIn0) = mixVolumeGains(0.0, 0);
    expect(vOut0, closeTo(1.0, 0.001));
    expect(vIn0, closeTo(0.0, 0.001));
    final (vOutMid, vInMid) = mixVolumeGains(0.5, 1);
    expect(vOutMid, greaterThan(0.8));
    expect(vInMid, greaterThan(0.8));
    final (slamOutPre, slamInPre) = mixVolumeGains(0.0, 3);
    expect(slamOutPre, 1.0);
    expect(slamInPre, 0.0);
    final (slamOutPost, slamInPost) = mixVolumeGains(1.0, 3);
    expect(slamOutPost, 0.0);
    expect(slamInPost, 1.0);

    // Beat math: 120 BPM -> 4 bars = 16 beats = 8000ms
    expect(mixBarsToMs(4, 120.0), 8000);
    expect(mixSnapToBeatMs(2120, 120.0), 2000);

    // Presets
    const base = MixTransitionData();
    final slam = MixPresetIds.applyTo(MixPresetIds.slam, base, 128.0);
    expect(slam.curve, 3);
    expect(slam.bars, 1);
    expect(slam.durationMs, 300);
    final melt = MixPresetIds.applyTo(MixPresetIds.melt, base, 120.0);
    expect(melt.fxMode, 2);
    expect(melt.bars, 8);
    expect(melt.durationMs, 16000);
  });

  testWidgets('SetlistDetailScreen & MixStudioEditor render and switch presets without exceptions',
      (tester) async {
    tester.view.physicalSize = const Size(1280, 820);
    tester.view.devicePixelRatio = 1.0;
    addTearDown(tester.view.resetPhysicalSize);
    addTearDown(tester.view.resetDevicePixelRatio);

    final store = SonivaStore()
      ..connected = true
      ..homeLoading = false
      ..activeTab = DesktopTab.library
      ..state = const EngineState(prefs: PrefsData(blur: false));

    const sl = SetlistItem(
      id: 'sl1',
      name: 'Night Club Mix',
      songs: [
        Song(
          v: 'songA',
          t: 'Crystallized',
          artistText: 'かめりあ',
          d: 277,
          bpm: 175.0,
          keyName: 'Am',
          camelot: '8A',
          camelotColor: 0xFFFFB74D,
        ),
        Song(
          v: 'songB',
          t: 'Halcyon',
          artistText: 'xi',
          d: 240,
          bpm: 174.0,
          keyName: 'Am',
          camelot: '8A',
          camelotColor: 0xFFFFB74D,
        ),
      ],
      activeMixCount: 1,
      transitions: {
        0: MixTransitionData(preset: MixPresetIds.blend, bars: 8, curve: 2, eqMode: 3, enabled: true),
      },
      compat: {
        0: MixCompatInfo(level: 3, label: '同キー（完璧）'),
      },
    );
    store.activeSetlistDetail = sl;

    await tester.pumpWidget(SonivaRootApp(injectedStore: store));
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 300));

    expect(find.text('Night Club Mix'), findsWidgets);
    expect(find.text('175 bpm'), findsOneWidget);
    expect(find.text('8A'), findsNWidgets(2));
    expect(find.text('相性◎'), findsOneWidget);
    expect(find.byKey(const Key('mix_connector_0')), findsOneWidget);

    // Tap connector -> opens Spotify-style MixStudioEditor!
    await tester.tap(find.byKey(const Key('mix_connector_0')));
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 450));

    expect(find.byKey(const Key('mix_editor_save_btn')), findsOneWidget);
    expect(find.text('Mix ON'), findsOneWidget);
    expect(find.text('Auto'), findsOneWidget);
    expect(find.text('Blend'), findsOneWidget);
    expect(find.text('Slam'), findsOneWidget);

    // Switch to Rise preset
    await tester.tap(find.text('Rise'));
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 300));

    expect(tester.takeException(), isNull);
    store.dispose();
  });

  testWidgets('SongRowTile collapses 4 actions behind 1 button and expands inline smoothly',
      (tester) async {
    final store = SonivaStore()
      ..connected = true
      ..state = const EngineState(prefs: PrefsData(blur: false));
    const song = Song(v: 'dkYHgxfQZBA', t: 'crystallized', artistText: 'かめりあ', d: 277);

    await tester.pumpWidget(MaterialApp(
      home: Scaffold(
        body: SizedBox(
          width: 480,
          child: SongRowTile(
            store: store,
            song: song,
            queueSongs: const [song],
            index: 0,
            queueTitle: '曲のミックス',
            cs: const SonivaScheme(),
            compact: true,
          ),
        ),
      ),
    ));

    // Resting state: ONLY 1 trigger button, 4 action buttons collapsed!
    expect(find.byKey(const Key('song_row_actions_btn')), findsOneWidget);
    expect(find.byKey(const Key('song_act_next')), findsNothing);
    expect(find.byKey(const Key('song_act_playlist')), findsNothing);

    // Tap trigger -> smoothly expands all 4 inline actions (Next, Queue, Setlist, Playlist)!
    await tester.tap(find.byKey(const Key('song_row_actions_btn')));
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 350));

    expect(find.byKey(const Key('song_act_next')), findsOneWidget);
    expect(find.byKey(const Key('song_act_queue')), findsOneWidget);
    expect(find.byKey(const Key('song_act_setlist')), findsOneWidget);
    expect(find.byKey(const Key('song_act_playlist')), findsOneWidget);

    // Tapping Playlist opens AddToPlaylistModal and auto-collapses the row menu!
    await tester.tap(find.byKey(const Key('song_act_playlist')));
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 350));
    expect(store.pendingAddToPlaylistSong?.v, 'dkYHgxfQZBA');
    expect(tester.takeException(), isNull);
    store.dispose();
  });

  testWidgets('MorphingCreateBar starts as single Create button and morphs to 1-icon "+" + input field',
      (tester) async {
    String? createdName;
    await tester.pumpWidget(MaterialApp(
      home: Scaffold(
        body: Center(
          child: SizedBox(
            width: 380,
            child: MorphingCreateBar(
              cs: const SonivaScheme(),
              keyPrefix: 'test_sl',
              createLabel: '新しいセットリストを作成',
              hintText: 'セットリスト名を入力…',
              onCreate: (name) async {
                createdName = name;
              },
            ),
          ),
        ),
      ),
    ));

    // Initially ONLY the Create button exists (NO text input!)
    expect(find.byKey(const Key('test_sl_create_btn')), findsOneWidget);
    expect(find.text('新しいセットリストを作成'), findsOneWidget);
    expect(find.byKey(const Key('test_sl_create_input')), findsNothing);
    final initialBtnW = tester.getSize(find.byKey(const Key('test_sl_create_btn'))).width;
    expect(initialBtnW, greaterThan(200.0));

    // Tap Create -> morphs into 44px "+" icon button + reveals text input!
    await tester.tap(find.byKey(const Key('test_sl_create_btn')));
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 450));

    final morphedBtnW = tester.getSize(find.byKey(const Key('test_sl_create_btn'))).width;
    expect(morphedBtnW, closeTo(44.0, 2.0));
    expect(find.byKey(const Key('test_sl_create_input')), findsOneWidget);

    await tester.enterText(find.byKey(const Key('test_sl_create_input')), 'DJ Night');
    await tester.tap(find.byKey(const Key('test_sl_create_btn')));
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 450));

    expect(createdName, 'DJ Night');
    expect(tester.takeException(), isNull);
  });

  testWidgets('Mix Crossfade renders dual-jacket gradient PlayBar and dual-jacket Now Playing (Solid -> Material morph)',
      (tester) async {
    tester.view.physicalSize = const Size(1280, 820);
    tester.view.devicePixelRatio = 1.0;
    addTearDown(tester.view.resetPhysicalSize);
    addTearDown(tester.view.resetDevicePixelRatio);

    final stage = computeCrossfadeStage(
      stageCX: 300,
      stageTop: 80,
      stageBot: 520,
      stageW: 520,
    );
    expect(stage.leftCX, lessThan(stage.rightCX));
    expect(stage.dualSide, greaterThan(120));

    final (gL, gR) = buildMixPlayBarGradientColors(
      0xFF1565C0,
      0xFFC62828,
      dark: true,
      blur: true,
    );
    expect(gL.toARGB32(), isNot(equals(gR.toARGB32())));

    final store = SonivaStore()
      ..connected = true
      ..homeLoading = false
      ..state = const EngineState(
        current: Song(v: 'in1', t: 'Bismuth', artistText: 'Ludicin', d: 305),
        outgoingSong: Song(v: 'out1', t: 'crystallized', artistText: 'かめりあ', d: 277),
        isCrossfading: true,
        crossfadeProgress: 0.45,
        playing: true,
        dur: 305000,
        pos: 12000,
        bpm: BpmInfo(value: 174.0),
        outgoingBpm: BpmInfo(value: 175.0),
        outgoingSeed: 0xFF1565C0,
        currentSeed: 0xFFC62828,
        prefs: PrefsData(blur: false, playerArtTheme: 1), // Solid jacket theme!
      );

    await tester.pumpWidget(SonivaRootApp(injectedStore: store));
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 450));

    // 1) Resting PlayBar shows Left->Right gradient + Outgoing Left Jacket + Centered Controls!
    expect(find.byKey(const Key('mix_playbar_gradient')), findsOneWidget);
    expect(find.byKey(const Key('mix_out_jacket')), findsOneWidget);
    final barRect = tester.getRect(find.byKey(const Key('playbar_expand_area')));
    final outArtRect = tester.getRect(find.byKey(const Key('mix_out_jacket')));
    expect(outArtRect.left, closeTo(barRect.left + 10.0, 4.0));

    // 2) Tap left jacket side of Mix PlayBar (center holds transport controls!) -> expands to Now Playing!
    await tester.tapAt(Offset(barRect.left + 28.0, barRect.center.dy));
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 650));

    expect(find.byKey(const Key('mix_xf_out_bpm')), findsOneWidget);
    expect(find.byKey(const Key('mix_xf_in_bpm')), findsOneWidget);
    expect(find.byKey(const Key('mix_xf_out_meta')), findsOneWidget);
    expect(find.byKey(const Key('mix_xf_in_meta')), findsOneWidget);
    expect(find.byKey(const Key('mix_xf_badge')), findsOneWidget);
    expect(find.text('175 BPM'), findsOneWidget);
    expect(find.text('174 BPM'), findsOneWidget);
    expect(tester.takeException(), isNull);
    store.dispose();
  });

  testWidgets('Rapid Settings Back navigation mid-transition NEVER lands on a blank page',
      (tester) async {
    tester.view.physicalSize = const Size(1280, 820);
    tester.view.devicePixelRatio = 1.0;
    addTearDown(tester.view.resetPhysicalSize);
    addTearDown(tester.view.resetDevicePixelRatio);

    final store = SonivaStore()
      ..connected = true
      ..homeLoading = false
      ..activeTab = DesktopTab.settings
      ..state = const EngineState(prefs: PrefsData(blur: false));

    await tester.pumpWidget(SonivaRootApp(injectedStore: store));
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 500));
    expect(find.text('外観とテーマ'), findsOneWidget);

    // Hammer enter -> mid-transition Back (t ≈ 0.62, previously deleted 'settings_hub' from _cached!)
    for (int i = 0; i < 4; i++) {
      store.openSettingsPage(
          i.isEven ? SettingsPage.playback : SettingsPage.about);
      await tester.pump();
      await tester.pump(const Duration(milliseconds: 320)); // t > 0.50!
      store.openSettingsPage(null); // UI Back arrow
      await tester.pump();
      await tester.pump(const Duration(milliseconds: 320));
    }
    await tester.pumpAndSettle();

    // Settings Hub MUST remain visible and non-blank; Back history must NOT ping-pong into subpages!
    expect(store.settingsPage, isNull);
    expect(find.text('外観とテーマ'), findsOneWidget);
    expect(find.text('再生と動作'), findsOneWidget);
    expect(store.goBack(), isFalse);
    expect(tester.takeException(), isNull);
    store.dispose();
  });

  test('quantizeBlurSigma snaps fractional sigmas cleanly and Mix entry math flies from right edge', () {
    expect(quantizeBlurSigma(0.0), 0.0);
    expect(quantizeBlurSigma(0.15), 0.0);
    expect(quantizeBlurSigma(3.23), 3.0);
    expect(quantizeBlurSigma(3.30), 3.5);
    expect(quantizeBlurSigma(30.0, maxSigma: 10.5), 10.5);

    const origin = Rect.fromLTWH(200, 740, 420, 64);
    const leftR = Rect.fromLTWH(210, 750, 44, 44);
    const rightR = Rect.fromLTWH(566, 750, 44, 44);

    // Entering PlayBar crossfade: right jacket starts strictly off the right edge (> rightR.left)
    final barEnterEarly = computeMixPlayBarInArtRect(origin, leftR, rightR, 0.15, true);
    final barEnterDone = computeMixPlayBarInArtRect(origin, leftR, rightR, 1.0, true);
    expect(barEnterEarly.left, greaterThan(rightR.left));
    expect(barEnterDone.left, closeTo(rightR.left, 0.01));

    // Exiting PlayBar crossfade: incoming glides smoothly from rightR -> leftR
    final barExitMid = computeMixPlayBarInArtRect(origin, leftR, rightR, 0.5, false);
    expect(barExitMid.left, greaterThan(leftR.left));
    expect(barExitMid.left, lessThan(rightR.left));

    // Now Playing incoming fly-in starts strictly to the right of rightCX and lands cleanly at rightCX
    final flyEarly = computeMixNowPlayingInFlyX(
      rightCX: 420,
      stageRightEdge: 540,
      dualSide: 200,
      xfVis: 0.15,
      xfActiveNow: true,
    );
    final flyDone = computeMixNowPlayingInFlyX(
      rightCX: 420,
      stageRightEdge: 540,
      dualSide: 200,
      xfVis: 1.0,
      xfActiveNow: true,
    );
    expect(flyEarly, greaterThan(420.0));
    expect(flyDone, closeTo(420.0, 0.01));
  });

  testWidgets('Paused Mix crossfade preserves Mix PlayBar & dual-jacket Now Playing UI',
      (tester) async {
    tester.view.physicalSize = const Size(1280, 820);
    tester.view.devicePixelRatio = 1.0;
    addTearDown(tester.view.resetPhysicalSize);
    addTearDown(tester.view.resetDevicePixelRatio);

    final store = SonivaStore()
      ..connected = true
      ..homeLoading = false
      ..state = const EngineState(
        current: Song(v: 'in2', t: 'Bismuth', artistText: 'Ludicin', d: 305),
        outgoingSong: Song(v: 'out2', t: 'crystallized', artistText: 'かめりあ', d: 277),
        isCrossfading: true,
        crossfadeProgress: 0.52,
        playing: false, // PAUSED mid-crossfade!
        state: 'PAUSED',
        dur: 305000,
        pos: 15000,
        bpm: BpmInfo(value: 174.0),
        outgoingBpm: BpmInfo(value: 175.0),
        outgoingSeed: 0xFF1565C0,
        currentSeed: 0xFFC62828,
        prefs: PrefsData(blur: false),
      );

    await tester.pumpWidget(SonivaRootApp(injectedStore: store));
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 450));

    expect(find.byKey(const Key('mix_playbar_gradient')), findsOneWidget);
    expect(find.byKey(const Key('mix_out_jacket')), findsOneWidget);

    final barRect = tester.getRect(find.byKey(const Key('playbar_expand_area')));
    await tester.tapAt(Offset(barRect.left + 28.0, barRect.center.dy));
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 650));

    expect(find.byKey(const Key('mix_xf_badge')), findsOneWidget);
    expect(find.text('MIX 52%'), findsOneWidget);
    expect(tester.takeException(), isNull);
    store.dispose();
  });

  testWidgets('SongRowTile borderless circle-to-pill overlays duration & chip with zero reflow',
      (tester) async {
    final store = SonivaStore()
      ..connected = true
      ..state = const EngineState(prefs: PrefsData(blur: false, showSourceChip: true));
    const song = Song(v: 'dkYHgxfQZBA', t: 'crystallized', artistText: 'かめりあ', d: 277);

    // Pure 2-phase circle -> pill morph check
    final ph1 = computeSongActionsPillMorph(0.18);
    expect(ph1.circleAlpha, greaterThan(0.5));
    expect(ph1.pillWidth, closeTo(32.0, 0.1));
    final ph2 = computeSongActionsPillMorph(1.0);
    expect(ph2.pillWidth, closeTo(164.0, 0.1));
    expect(ph2.actionsAlpha, closeTo(1.0, 0.01));

    await tester.pumpWidget(MaterialApp(
      home: Scaffold(
        body: SizedBox(
          width: 480,
          child: SongRowTile(
            store: store,
            song: song,
            queueSongs: const [song],
            index: 0,
            queueTitle: '曲のミックス',
            cs: const SonivaScheme(),
            compact: true,
          ),
        ),
      ),
    ));

    final durBefore = tester.getRect(find.text('4:37'));
    await tester.tap(find.byKey(const Key('song_row_actions_btn')));
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 400));

    // Duration stays at the EXACT same position underneath (zero reflow!), while borderless pill overlays it!
    final durAfter = tester.getRect(find.text('4:37'));
    expect(durAfter.left, closeTo(durBefore.left, 0.1));
    final pillBox = tester.widget<DecoratedBox>(find.byKey(const Key('song_actions_pill')));
    final dec = pillBox.decoration as BoxDecoration;
    expect(dec.border, isNull); // Strictly ZERO outline!
    final pillRect = tester.getRect(find.byKey(const Key('song_actions_pill')));
    expect(pillRect.overlaps(durAfter), isTrue);
    expect(tester.takeException(), isNull);
    store.dispose();
  });

  testWidgets('MorphingCreateBar left-anchored mode never teleports on open or cancel',
      (tester) async {
    // Pure continuity check across p = 0 -> 1
    for (double p = 0.0; p <= 1.0; p += 0.05) {
      final g = computeMorphCreateBarLayout(
        availW: 800.0,
        p: p,
        fullWidthCollapsed: false,
      );
      expect(g.btnLeft, 0.0);
    }

    await tester.pumpWidget(MaterialApp(
      home: Scaffold(
        body: SizedBox(
          width: 800,
          child: MorphingCreateBar(
            cs: const SonivaScheme(),
            keyPrefix: 'lib_sl',
            createLabel: '新しいセットリストを作成',
            hintText: 'セットリスト名を入力…',
            fullWidthCollapsed: false,
            onCreate: (_) async {},
          ),
        ),
      ),
    ));

    final startLeft = tester.getRect(find.byKey(const Key('lib_sl_create_btn'))).left;
    await tester.tap(find.byKey(const Key('lib_sl_create_btn')));
    for (int i = 0; i < 8; i++) {
      await tester.pump(const Duration(milliseconds: 40));
      final curLeft = tester.getRect(find.byKey(const Key('lib_sl_create_btn'))).left;
      expect(curLeft, closeTo(startLeft, 0.5));
    }
    await tester.pumpAndSettle();
    expect(tester.getSize(find.byKey(const Key('lib_sl_create_btn'))).width,
        closeTo(44.0, 2.0));
    expect(find.byKey(const Key('lib_sl_create_input')), findsOneWidget);
    expect(tester.takeException(), isNull);
  });

  testWidgets('Close while playing shows confirmation modal and respects Settings toggle',
      (tester) async {
    tester.view.physicalSize = const Size(1280, 820);
    tester.view.devicePixelRatio = 1.0;
    addTearDown(tester.view.resetPhysicalSize);
    addTearDown(tester.view.resetDevicePixelRatio);

    final store = SonivaStore()
      ..connected = true
      ..homeLoading = false
      ..state = const EngineState(
        current: Song(v: 's1', t: 'crystallized', artistText: 'かめりあ', d: 277),
        playing: true,
        prefs: PrefsData(blur: false, desktopConfirmClosePlaying: true),
      );

    await tester.pumpWidget(SonivaRootApp(injectedStore: store));
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 500));

    expect(find.byKey(const Key('close_confirm_dialog')), findsNothing);
    store.requestAppClose();
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 450));

    expect(find.byKey(const Key('close_confirm_dialog')), findsOneWidget);
    expect(find.text('本当に閉じますか？'), findsOneWidget);

    await tester.tap(find.byKey(const Key('close_confirm_cancel')));
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 450));
    expect(store.showCloseConfirmDialog, isFalse);

    // When pref is disabled, `shouldConfirmClose` is false
    store.state = const EngineState(
      current: Song(v: 's1', t: 'crystallized', artistText: 'かめりあ', d: 277),
      playing: true,
      prefs: PrefsData(blur: false, desktopConfirmClosePlaying: false),
    );
    expect(store.shouldConfirmClose, isFalse);
    expect(tester.takeException(), isNull);
    store.dispose();
  });

  testWidgets('Motion blur toggle defaults ON below Material Blur, and OFF zeroes blur with complete fade-out',
      (tester) async {
    // 1) Pure pose verification when motion blur is OFF: zero blur & smooth full fade to 0.0!
    final poseOffMid = computeSonivaTransitionPose(0.35, true, blurEnabled: false);
    expect(poseOffMid.blurSigma, 0.0);
    expect(poseOffMid.opacity, greaterThan(0.0));
    expect(poseOffMid.opacity, lessThan(0.5));
    final poseOffPeak = computeSonivaTransitionPose(0.5, true, blurEnabled: false);
    expect(poseOffPeak.blurSigma, 0.0);
    expect(poseOffPeak.opacity, closeTo(0.0, 0.001));

    // CollapsibleSection OFF plays fade-out all the way past p = 0.08 (instead of cutting off at 0.12!)
    final colOffLow = computeCollapsiblePose(0.08, blurEnabled: false);
    expect(colOffLow.blurSigma, 0.0);
    expect(colOffLow.opacity, greaterThan(0.0));
    expect(computeCollapsiblePose(0.0, blurEnabled: false).opacity, 0.0);

    // 2) Mix Now Playing outgoing jacket starts at EXACT solo center (alpha 1.0) & glides smoothly left;
    //    on exit it glides further left while fading all the way to 0.0!
    final solo = Rect.fromCenter(center: const Offset(320, 320), width: 300, height: 300);
    final stage = computeCrossfadeStage(stageCX: 320, stageTop: 100, stageBot: 520, stageW: 520);
    final outStart = computeMixNowPlayingOutArtPose(
      singleFullTarget: solo,
      rawFullArtRad: 28.0,
      xfStage: stage,
      fullOutSide: 200.0,
      xfVis: 0.0,
      xfProg: 0.0,
      xfActiveNow: true,
    );
    expect(outStart.rect.center.dx, closeTo(solo.center.dx, 0.01));
    expect(outStart.rect.width, closeTo(solo.width, 0.01));
    expect(outStart.alpha, closeTo(1.0, 0.01));

    final outMid = computeMixNowPlayingOutArtPose(
      singleFullTarget: solo,
      rawFullArtRad: 28.0,
      xfStage: stage,
      fullOutSide: 200.0,
      xfVis: 0.4,
      xfProg: 0.2,
      xfActiveNow: true,
    );
    expect(outMid.rect.center.dx, lessThan(solo.center.dx));
    expect(outMid.rect.center.dx, greaterThan(stage.leftCX));

    final outExitEnd = computeMixNowPlayingOutArtPose(
      singleFullTarget: solo,
      rawFullArtRad: 28.0,
      xfStage: stage,
      fullOutSide: 200.0,
      xfVis: 0.0,
      xfProg: 1.0,
      xfActiveNow: false,
    );
    expect(outExitEnd.rect.center.dx, lessThan(stage.leftCX));
    expect(outExitEnd.alpha, closeTo(0.0, 0.001));

    // 3) Appearance settings places "アニメーションのぼかし" directly below "マテリアルブラー" (default ON)
    tester.view.physicalSize = const Size(1280, 820);
    tester.view.devicePixelRatio = 1.0;
    addTearDown(tester.view.resetPhysicalSize);
    addTearDown(tester.view.resetDevicePixelRatio);

    final store = SonivaStore()
      ..connected = true
      ..homeLoading = false
      ..activeTab = DesktopTab.settings
      ..settingsPage = SettingsPage.appearance
      ..state = const EngineState(prefs: PrefsData(blur: true));
    expect(store.state.prefs.desktopMotionBlur, isTrue);

    await tester.pumpWidget(SonivaRootApp(injectedStore: store));
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 500));

    final matBlurY = tester.getTopLeft(find.text('マテリアルブラー')).dy;
    final motBlurY = tester.getTopLeft(find.text('アニメーションのぼかし')).dy;
    expect(motBlurY, greaterThan(matBlurY));
    expect(motBlurY - matBlurY, lessThan(120.0));
    expect(tester.takeException(), isNull);
    store.dispose();
  });

  test('resolveEngineRuntimeSubdirs picks matching native arm64 vs x64 JRE on Universal macOS bundles', () {
    final intel = resolveEngineRuntimeSubdirs(isMacOS: true, macArch: 'x86_64');
    expect(intel.first, 'Resources/runtime-x64/bin');
    expect(intel.indexOf('Resources/runtime-x64/bin'),
        lessThan(intel.indexOf('Resources/runtime-arm64/bin')));

    final appleSilicon = resolveEngineRuntimeSubdirs(isMacOS: true, macArch: 'arm64');
    expect(appleSilicon.first, 'Resources/runtime-arm64/bin');
    expect(appleSilicon.indexOf('Resources/runtime-arm64/bin'),
        lessThan(appleSilicon.indexOf('Resources/runtime-x64/bin')));

    final win = resolveEngineRuntimeSubdirs(isMacOS: false);
    expect(win.first, 'runtime/bin');
  });

  testWidgets('DraggableMarquee preserves glyph descenders for both short and scrolling titles',
      (tester) async {
    const titleStyle = TextStyle(
      fontFamily: kFontSans,
      fontSize: 24,
      fontWeight: FontWeight.w600,
      height: 1.30,
    );
    await tester.pumpWidget(const MaterialApp(
      home: Scaffold(
        body: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            SizedBox(
              width: 320,
              child: DraggableMarquee(
                key: Key('short_descender_title'),
                text: 'Magic gyjpq',
                enabled: true,
                style: titleStyle,
              ),
            ),
            SizedBox(
              width: 140,
              child: DraggableMarquee(
                key: Key('long_descender_title'),
                text: 'Magic gyjpq Very Long Song Title For Marquee Clearance',
                enabled: true,
                style: titleStyle,
              ),
            ),
          ],
        ),
      ),
    ));
    await tester.pump();
    final shortSize = tester.getSize(find.byKey(const Key('short_descender_title')));
    final longSize = tester.getSize(find.byKey(const Key('long_descender_title')));
    expect(shortSize.height, greaterThanOrEqualTo(24 * 1.25));
    expect(longSize.height, greaterThan(shortSize.height));
    expect(tester.takeException(), isNull);
  });

  testWidgets('SonivaTransitionSwitcher drives GPU pose without per-frame child rebuilds',
      (tester) async {
    int pageABuilds = 0;
    int pageBBuilds = 0;
    Widget buildSwitcher(String key, bool motionBlur) => MaterialApp(
          home: MotionBlurConfig(
            enabled: motionBlur,
            child: Scaffold(
              body: SonivaTransitionSwitcher(
                pageKey: key,
                forward: true,
                duration: const Duration(milliseconds: 300),
                keepAliveKeys: const {'A'},
                child: key == 'A'
                    ? Builder(builder: (_) {
                        pageABuilds++;
                        return const Text('Page A');
                      })
                    : Builder(builder: (_) {
                        pageBBuilds++;
                        return const Text('Page B');
                      }),
              ),
            ),
          ),
        );

    await tester.pumpWidget(buildSwitcher('A', false));
    await tester.pump();
    final aInit = pageABuilds;

    await tester.pumpWidget(buildSwitcher('B', false));
    // Pump 18 frames across the full 300ms transition (t = 0 -> 1)
    for (int i = 0; i < 18; i++) {
      await tester.pump(const Duration(milliseconds: 20));
    }

    // Child pages must NOT rebuild on every VSync frame during the transition!
    expect(pageABuilds - aInit, lessThanOrEqualTo(4));
    expect(pageBBuilds, lessThanOrEqualTo(4));
    expect(find.text('Page B'), findsOneWidget);
    expect(tester.takeException(), isNull);
  });
}

class _MountCounterWidget extends StatefulWidget {
  final VoidCallback onInit;
  const _MountCounterWidget({required this.onInit});
  @override
  State<_MountCounterWidget> createState() => _MountCounterWidgetState();
}

class _MountCounterWidgetState extends State<_MountCounterWidget> {
  @override
  void initState() {
    super.initState();
    widget.onInit();
  }

  @override
  Widget build(BuildContext context) => const Text('ok');
}
