import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:soniva_ui/engine.dart';
import 'package:soniva_ui/main.dart';
import 'package:soniva_ui/models.dart';
import 'package:soniva_ui/motion_kit.dart';
import 'package:soniva_ui/player.dart';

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

  test('JacketSwipePose matches mobile JacketSwipeMath tilt and fade', () {
    final pose = computeJacketDragPose(-96.0, 320.0);
    expect(pose.tx, closeTo(-81.6, 0.1));
    expect(pose.rotRad, lessThan(0));
    expect(pose.alpha, inInclusiveRange(0.55, 0.95));
  });

  test('EQ CSV parser clamps to [-12, +12] and roundtrips', () {
    final parsed = parseEqBandsCsv('15, 6.5, 0, -2, -15, 1, 2, 3, 4, 5')!;
    expect(parsed[0], 12.0);
    expect(parsed[4], -12.0);
    expect(parseEqBandsCsv(formatEqBandsCsv(parsed)), parsed);
  });

  test('PlayBar origin rect sits inside bottom dock', () {
    final r = computePlaybarOriginRect(const Size(1360, 840), true);
    expect(r.height, 58.0);
    expect(r.bottom, closeTo(826.0, 0.5));
    expect(r.width, 332.0);
  });

  testWidgets('SonivaRootApp mounts Home, Settings Hub, and WM toggle cleanly',
      (tester) async {
    tester.view.physicalSize = const Size(1360, 840);
    tester.view.devicePixelRatio = 1.0;
    addTearDown(tester.view.reset);

    final store = SonivaStore()..homeLoading = false;
    await tester.pumpWidget(SonivaRootApp(injectedStore: store));
    await tester.pump(const Duration(milliseconds: 50));

    expect(find.text('Soniva'), findsWidgets);
    expect(find.text('ホーム'), findsOneWidget);

    store.selectTab(DesktopTab.settings);
    await tester.pumpAndSettle();
    expect(find.text('設定'), findsOneWidget);
    expect(find.text('外観とテーマ'), findsOneWidget);

    store.openSettingsPage(SettingsPage.appearance);
    await tester.pumpAndSettle();
    expect(find.text('ウィンドウマネージャーの影響を受ける'), findsOneWidget);
    store.dispose();
  });
}
