import 'dart:async';
import 'dart:math' as math;

import 'package:flutter/gestures.dart';
import 'package:flutter/material.dart';
import 'package:flutter/physics.dart';
import 'package:flutter/services.dart';

import 'engine.dart';
import 'models.dart';
import 'motion_kit.dart';
import 'screens.dart';

// ============================================================================
// Pure Mix Studio DSP / Curve / Preset Math (bit-exact mirror of :core Setlist.kt)
// ============================================================================

const Color kMixColVol = Color(0xFF5CA9F8); // Volume (Blue)
const Color kMixColEq = Color(0xFFF0C649); // EQ (Yellow)
const Color kMixColFx = Color(0xFFCE8BE6); // Effects (Purple)
const Color kMixColGood = Color(0xFF1ED760); // Harmonic / Active Sync (Green)

class MixPresetIds {
  static const int auto = 0;
  static const int fade = 1;
  static const int rise = 2;
  static const int blend = 3;
  static const int slam = 4;
  static const int wave = 5;
  static const int melt = 6;

  static const List<int> ordered = [auto, fade, rise, blend, wave, melt, slam];

  static String label(int p) => switch (p) {
        fade => 'Fade',
        rise => 'Rise',
        blend => 'Blend',
        wave => 'Wave',
        melt => 'Melt',
        slam => 'Slam',
        _ => 'Auto',
      };

  static MixTransitionData applyTo(
    int preset,
    MixTransitionData base,
    double? bpm,
  ) =>
      switch (preset) {
        fade => base.copyWith(
            preset: fade,
            curve: 0,
            eqMode: 3,
            fxMode: 0,
            bars: 4,
            durationMs: mixBarsToMs(4, bpm, fallbackMs: 6000),
            enabled: true,
          ),
        rise => base.copyWith(
            preset: rise,
            curve: 1,
            eqMode: 1,
            fxMode: 1,
            bars: 4,
            durationMs: mixBarsToMs(4, bpm, fallbackMs: 7000),
            enabled: true,
          ),
        blend => base.copyWith(
            preset: blend,
            curve: 2,
            eqMode: 3,
            fxMode: 0,
            bars: 8,
            durationMs: mixBarsToMs(8, bpm, fallbackMs: 10000),
            enabled: true,
          ),
        wave => base.copyWith(
            preset: wave,
            curve: 1,
            eqMode: 2,
            fxMode: 1,
            bars: 8,
            durationMs: mixBarsToMs(8, bpm, fallbackMs: 11000),
            enabled: true,
          ),
        melt => base.copyWith(
            preset: melt,
            curve: 2,
            eqMode: 2,
            fxMode: 2,
            bars: 8,
            durationMs: mixBarsToMs(8, bpm, fallbackMs: 11000),
            enabled: true,
          ),
        slam => base.copyWith(
            preset: slam,
            curve: 3,
            eqMode: 4,
            fxMode: 0,
            bars: 1,
            durationMs: 300,
            enabled: true,
          ),
        _ => base.copyWith(
            preset: auto,
            curve: 1,
            eqMode: 1,
            fxMode: 0,
            bars: 4,
            durationMs: mixBarsToMs(4, bpm, fallbackMs: 6500),
            tempoMode: 2,
            outSpeed: 1.0,
            inSpeed: 1.0,
            enabled: true,
          ),
      };
}

String mixVolumeLabel(int curve) => switch (curve) {
      1 => 'Overlap',
      2 => 'Smooth',
      3 => 'Slam',
      _ => 'Crossfade',
    };

String mixEqLabel(int mode) => switch (mode) {
      1 => 'End bass swap',
      2 => 'Center bass swap',
      3 => 'Smooth EQ',
      4 => 'Start bass swap',
      _ => 'Off',
    };

String mixFxLabel(int mode) => switch (mode) {
      1 => 'Low pass',
      2 => 'High pass',
      3 => 'Echo fade',
      _ => 'Off',
    };

String mixFmtSpeed(double s) {
  final q = ((s.clamp(0.50, 2.00) * 20.0) + 0.5).floor() / 20.0;
  final tenths = q * 10.0;
  if ((tenths - tenths.round()).abs() < 0.02) {
    return '${q.toStringAsFixed(1)}x';
  }
  return '${q.toStringAsFixed(2)}x';
}

String mixTempoShortLabel(int mode, double outSpd, double inSpd) =>
    switch (mode) {
      0 => 'Off',
      1 => '自然 ±12%',
      2 => '遠BPM自動',
      3 => '1:1 BPM',
      _ => (outSpd - inSpd).abs() < 0.02
          ? mixFmtSpeed(outSpd)
          : '${mixFmtSpeed(outSpd)}→${mixFmtSpeed(inSpd)}',
    };

int mixBarsToMs(int bars, double? bpm, {int fallbackMs = 6000}) {
  final b = bars.clamp(1, 12);
  if (bpm == null || !bpm.isFinite || bpm < 40.0 || bpm > 320.0) {
    if (b <= 1) return 2000;
    if (b == 2) return 4000;
    if (b <= 4) return fallbackMs;
    if (b <= 8) return 12000;
    return 18000;
  }
  return (b * 4.0 * 60000.0 / bpm).round().clamp(1000, 24000);
}

int mixSnapToBeatMs(int ms, double? bpm) {
  if (bpm == null || !bpm.isFinite || bpm < 40.0 || bpm > 320.0) {
    return math.max(0, ms);
  }
  final beatMs = 60000.0 / bpm;
  final beats = (math.max(0, ms) / beatMs).round();
  return math.max(0, (beats * beatMs).round());
}

int mixEffectiveDurationMs(MixTransitionData tr) => switch (tr.curve) {
      3 => 300,
      2 => tr.durationMs.clamp(4000, 24000),
      _ => tr.durationMs.clamp(500, 24000),
    };

int mixComputeTriggerMs(MixTransitionData tr, int trackEndMs) {
  final fadeMs = mixEffectiveDurationMs(tr);
  if (trackEndMs <= 1500) return 0;
  final hi = math.max(500, trackEndMs - 400);
  if (tr.outStartMs >= 0) return tr.outStartMs.clamp(500, hi);
  return math.max(500, trackEndMs - fadeMs);
}

(double, double) mixVolumeGains(double tRaw, int curve) {
  final t = tRaw.clamp(0.0, 1.0);
  return switch (curve) {
    1 => (
        t < 0.84 ? 1.0 : (1.0 - (t - 0.84) / 0.16).clamp(0.0, 1.0),
        t < 0.14 ? (t / 0.14).clamp(0.0, 1.0) : 1.0,
      ),
    2 => () {
        final u = t * t * (3.0 - 2.0 * t);
        return (
          math.cos(u * math.pi * 0.5).clamp(0.0, 1.0),
          math.sin(u * math.pi * 0.5).clamp(0.0, 1.0),
        );
      }(),
    3 => (1.0 - t, t),
    _ => (
        math.cos(t * math.pi * 0.5).clamp(0.0, 1.0),
        math.sin(t * math.pi * 0.5).clamp(0.0, 1.0),
      ),
  };
}

(double, double) mixEqLevels(double tRaw, int mode) {
  final t = tRaw.clamp(0.0, 1.0);
  return switch (mode) {
    1 => (
        t < 0.80 ? 1.0 : (1.0 - (t - 0.80) / 0.12).clamp(0.08, 1.0),
        t < 0.78 ? 0.08 : ((t - 0.78) / 0.12).clamp(0.08, 1.0),
      ),
    2 => (
        t < 0.45 ? 1.0 : (1.0 - (t - 0.45) / 0.12).clamp(0.08, 1.0),
        t < 0.45 ? 0.08 : ((t - 0.45) / 0.12).clamp(0.08, 1.0),
      ),
    4 => (
        t < 0.12 ? 1.0 : (1.0 - (t - 0.12) / 0.12).clamp(0.08, 1.0),
        t < 0.10 ? 0.08 : ((t - 0.10) / 0.12).clamp(0.08, 1.0),
      ),
    3 => (
        (1.0 - t * 0.86).clamp(0.14, 1.0),
        (0.14 + t * 0.86).clamp(0.14, 1.0),
      ),
    _ => (1.0, 1.0),
  };
}

(double, double) mixFxLevels(double tRaw, int mode) {
  final t = tRaw.clamp(0.0, 1.0);
  return switch (mode) {
    1 => (
        (1.0 - t * t * 0.86).clamp(0.14, 1.0),
        (t < 0.55 ? (0.10 + 0.90 * (t / 0.55) * (t / 0.55)) : 1.0)
            .clamp(0.10, 1.0),
      ),
    2 => (
        (1.0 - math.sin(t * math.pi * 0.5) * 0.86).clamp(0.14, 1.0),
        (0.12 + t * t * 0.88).clamp(0.12, 1.0),
      ),
    3 => (
        (1.0 - t * 0.65).clamp(0.35, 1.0),
        (0.25 + t * 0.75).clamp(0.25, 1.0),
      ),
    _ => (1.0, 1.0),
  };
}

String _fmtTenths(int ms) {
  final c = math.max(0, ms);
  final sec = c ~/ 1000;
  final tenths = (c % 1000) ~/ 100;
  final base = '${sec ~/ 60}:${(sec % 60).toString().padLeft(2, '0')}';
  return tenths == 0 ? base : '$base.$tenths';
}

// ============================================================================
// 1) Setlist Detail Screen (Mobile SetlistScreen + PC wide bento hero & Add drawer)
// ============================================================================

class SetlistDetailScreen extends StatefulWidget {
  final SonivaStore store;
  final SonivaScheme cs;

  const SetlistDetailScreen({
    super.key,
    required this.store,
    required this.cs,
  });

  @override
  State<SetlistDetailScreen> createState() => _SetlistDetailScreenState();
}

class _SetlistDetailScreenState extends State<SetlistDetailScreen> {
  bool _addDrawerOpen = false;
  bool _renameOpen = false;
  final TextEditingController _renameCtrl = TextEditingController();
  final TextEditingController _searchCtrl = TextEditingController();
  List<Song> _searchResults = const [];
  bool _searching = false;
  Timer? _searchDebounce;

  @override
  void dispose() {
    _searchDebounce?.cancel();
    _renameCtrl.dispose();
    _searchCtrl.dispose();
    super.dispose();
  }

  void _runAddSearch(String q) {
    _searchDebounce?.cancel();
    final trimmed = q.trim();
    if (trimmed.isEmpty) {
      setState(() {
        _searchResults = const [];
        _searching = false;
      });
      return;
    }
    setState(() => _searching = true);
    _searchDebounce = Timer(const Duration(milliseconds: 240), () async {
      try {
        final j = await widget.store
            .getJson('/api/search?q=${Uri.encodeQueryComponent(trimmed)}');
        if (!mounted) return;
        final sd = SearchData.fromJson(j);
        final songs = <Song>[];
        final seen = <String>{};
        void addSong(Song s) {
          if (s.v.isNotEmpty && seen.add(s.v)) songs.add(s);
        }
        for (final sh in sd.shelves) {
          for (final it in sh.items) {
            final s = it.asSong;
            if (s != null) addSong(s);
          }
        }
        for (final it in sd.items) {
          final s = it.asSong;
          if (s != null) addSong(s);
        }
        setState(() {
          _searchResults = songs.take(18).toList();
          _searching = false;
        });
      } catch (_) {
        if (mounted) setState(() => _searching = false);
      }
    });
  }

  @override
  Widget build(BuildContext context) {
    final store = widget.store;
    final cs = widget.cs;
    final sl = store.activeSetlistDetail;
    if (sl == null) return const SizedBox.shrink();

    final heroThumb = sl.songs
        .map((s) => s.th)
        .firstWhere((t) => t.isNotEmpty, orElse: () => '');
    final bgFill = cs.homeCategoryFill(
      store.state.prefs.homeCategoryBg,
      fallbackToContainer: true,
    );
    final activeMixCount =
        sl.transitions.values.where((tr) => tr.enabled).length;
    final sub = 'セットリスト • ${sl.songs.length}曲'
        '${activeMixCount > 0 ? ' • Mix $activeMixCount箇所' : ''}';

    final quickAddPool = <Song>[
      ...store.library.history.take(8),
      ...store.library.ytmLiked.take(8),
      ...store.library.scLiked.take(6),
    ];
    final seenQuick = <String>{};
    final quickCandidates = [
      for (final s in quickAddPool)
        if (s.v.isNotEmpty && seenQuick.add(s.v)) s,
    ];

    return SmoothDesktopScroll(
      key: const Key('setlist_detail_screen'),
      fadeSurface: cs.surface,
      fadeStart: 18,
      fadeEnd: 60,
      padding: const EdgeInsets.fromLTRB(26, 10, 26, 114),
      child: Center(
        child: ConstrainedBox(
          constraints: const BoxConstraints(maxWidth: 980),
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.stretch,
            children: [
              // Top bar
              Row(
                children: [
                  M3IconBtn(
                    key: const Key('setlist_back_btn'),
                    icon: Icons.arrow_back_rounded,
                    size: 40,
                    iconSize: 21,
                    bg: cs.surfaceHigh,
                    fg: cs.onSurface,
                    tooltip: '戻る',
                    onTap: store.closeSetlist,
                  ),
                  const SizedBox(width: 12),
                  Expanded(
                    child: Text(
                      sl.name,
                      maxLines: 1,
                      overflow: TextOverflow.ellipsis,
                      style: TextStyle(
                        fontFamily: kFontSans,
                        fontSize: 22,
                        fontWeight: FontWeight.w600,
                        color: cs.onSurface,
                      ),
                    ),
                  ),
                  M3IconBtn(
                    icon: Icons.edit_rounded,
                    size: 38,
                    iconSize: 19,
                    bg: cs.surfaceHigh,
                    fg: cs.onSurfaceVariant,
                    tooltip: '名前を変更',
                    onTap: () {
                      _renameCtrl.text = sl.name;
                      setState(() => _renameOpen = !_renameOpen);
                    },
                  ),
                  const SizedBox(width: 6),
                  M3IconBtn(
                    icon: Icons.delete_outline_rounded,
                    size: 38,
                    iconSize: 19,
                    bg: cs.surfaceHigh,
                    fg: cs.error,
                    tooltip: 'セットリストを削除',
                    onTap: () async {
                      await store.postAction(
                        {'cmd': 'setlist_delete', 'id': sl.id},
                        snackOk: 'セットリストを削除しました',
                      );
                      store.closeSetlist();
                      unawaited(store.refreshLibrary());
                    },
                  ),
                ],
              ),

              // Inline rename drawer
              CollapsibleSection(
                expanded: _renameOpen,
                child: Container(
                  margin: const EdgeInsets.only(top: 10),
                  padding: const EdgeInsets.all(12),
                  decoration: BoxDecoration(
                    color: bgFill,
                    borderRadius: BorderRadius.circular(18),
                  ),
                  child: Row(
                    children: [
                      Expanded(
                        child: Container(
                          padding: const EdgeInsets.symmetric(horizontal: 14),
                          decoration: BoxDecoration(
                            color: cs.surfaceHigh,
                            borderRadius: BorderRadius.circular(14),
                          ),
                          child: TextField(
                            controller: _renameCtrl,
                            onSubmitted: (_) => _commitRename(sl.id),
                            style: TextStyle(
                              fontFamily: kFontSans,
                              fontSize: 14,
                              color: cs.onSurface,
                            ),
                            decoration: const InputDecoration(
                              border: InputBorder.none,
                              hintText: 'セットリスト名…',
                            ),
                          ),
                        ),
                      ),
                      const SizedBox(width: 8),
                      M3PillButton(
                        label: '変更',
                        primary: true,
                        cs: cs,
                        onTap: () => _commitRename(sl.id),
                      ),
                    ],
                  ),
                ),
              ),
              const SizedBox(height: 16),

              // Wide Bento Hero Card
              Container(
                padding: const EdgeInsets.all(20),
                decoration: BoxDecoration(
                  color: bgFill,
                  borderRadius: BorderRadius.circular(cs.cardRadius),
                ),
                child: Row(
                  crossAxisAlignment: CrossAxisAlignment.center,
                  children: [
                    if (heroThumb.isNotEmpty)
                      SonivaArt(
                        url: store.artUrl(heroThumb, size: 320),
                        headers: store.authHeaders,
                        size: 132,
                        radius: 20,
                        cs: cs,
                      )
                    else
                      Container(
                        width: 132,
                        height: 132,
                        decoration: BoxDecoration(
                          gradient: LinearGradient(
                            begin: Alignment.topLeft,
                            end: Alignment.bottomRight,
                            colors: [cs.primaryContainer, cs.tertiaryContainer],
                          ),
                          borderRadius: BorderRadius.circular(20),
                        ),
                        alignment: Alignment.center,
                        child: Icon(Icons.equalizer_rounded,
                            size: 48, color: cs.onPrimaryContainer),
                      ),
                    const SizedBox(width: 22),
                    Expanded(
                      child: Column(
                        crossAxisAlignment: CrossAxisAlignment.start,
                        children: [
                          Text(
                            sl.name,
                            maxLines: 2,
                            overflow: TextOverflow.ellipsis,
                            style: TextStyle(
                              fontFamily: kFontSans,
                              fontSize: 28,
                              fontWeight: FontWeight.w700,
                              color: cs.onSurface,
                            ),
                          ),
                          const SizedBox(height: 4),
                          Text(
                            sub,
                            style: TextStyle(
                              fontFamily:
                                  cs.style.ev > 0.5 ? kFontMono : kFontSans,
                              fontSize: 13.5,
                              color: cs.onSurfaceVariant,
                            ),
                          ),
                          const SizedBox(height: 16),
                          Wrap(
                            spacing: 8,
                            runSpacing: 8,
                            children: [
                              M3PillButton(
                                key: const Key('setlist_play_mix_btn'),
                                label: 'Mix 再生',
                                icon: Icons.play_arrow_rounded,
                                primary: true,
                                cs: cs,
                                onTap: () {
                                  if (sl.songs.isEmpty) {
                                    store.showSnack('先に曲を追加してください');
                                  } else {
                                    store.postAction({
                                      'cmd': 'play_setlist',
                                      'id': sl.id,
                                      'index': 0,
                                    });
                                  }
                                },
                              ),
                              M3PillButton(
                                key: const Key('setlist_add_song_toggle_btn'),
                                label: _addDrawerOpen ? '追加を閉じる' : '曲を追加',
                                icon: _addDrawerOpen
                                    ? Icons.close_rounded
                                    : Icons.add_rounded,
                                tonal: true,
                                cs: cs,
                                onTap: () => setState(
                                    () => _addDrawerOpen = !_addDrawerOpen),
                              ),
                              if (sl.songs.length >= 2) ...[
                                M3PillButton(
                                  key: const Key('setlist_auto_mix_btn'),
                                  label: 'Auto Mix 全曲適用',
                                  icon: Icons.auto_awesome_rounded,
                                  tonal: activeMixCount < sl.songs.length - 1,
                                  cs: cs,
                                  onTap: () => store.autoMixSetlistAll(sl.id),
                                ),
                                M3PillButton(
                                  key: const Key('setlist_sort_mix_btn'),
                                  label: 'BPM・キー順',
                                  icon: Icons.swap_vert_rounded,
                                  cs: cs,
                                  onTap: () => store.sortSetlistForMix(sl.id),
                                ),
                              ],
                            ],
                          ),
                        ],
                      ),
                    ),
                  ],
                ),
              ),

              // Smooth Collapsible Add-Song Drawer (Live Search + Quick Add from History/Liked)
              CollapsibleSection(
                expanded: _addDrawerOpen,
                child: Container(
                  margin: const EdgeInsets.only(top: 12),
                  padding: const EdgeInsets.all(16),
                  decoration: BoxDecoration(
                    color: bgFill,
                    borderRadius: BorderRadius.circular(cs.cardRadius),
                  ),
                  child: Column(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      Row(
                        children: [
                          Icon(Icons.search_rounded,
                              size: 18, color: cs.primary),
                          const SizedBox(width: 8),
                          Text(
                            'セットリストに曲を追加',
                            style: TextStyle(
                              fontFamily: kFontSans,
                              fontSize: 15,
                              fontWeight: FontWeight.w600,
                              color: cs.onSurface,
                            ),
                          ),
                        ],
                      ),
                      const SizedBox(height: 10),
                      Container(
                        padding: const EdgeInsets.symmetric(horizontal: 14),
                        decoration: BoxDecoration(
                          color: cs.surfaceHigh,
                          borderRadius: BorderRadius.circular(18),
                        ),
                        child: Row(
                          children: [
                            Expanded(
                              child: TextField(
                                controller: _searchCtrl,
                                onChanged: _runAddSearch,
                                style: TextStyle(
                                  fontFamily: kFontSans,
                                  fontSize: 14,
                                  color: cs.onSurface,
                                ),
                                decoration: InputDecoration(
                                  border: InputBorder.none,
                                  hintText: '曲名・アーティスト名で検索…',
                                  hintStyle: TextStyle(
                                    fontFamily: kFontSans,
                                    color: cs.onSurfaceVariant,
                                  ),
                                ),
                              ),
                            ),
                            if (_searching)
                              M3LoadingIndicator(cs: cs, size: 20)
                            else if (_searchCtrl.text.isNotEmpty)
                              M3IconBtn(
                                icon: Icons.close_rounded,
                                size: 30,
                                iconSize: 16,
                                fg: cs.onSurfaceVariant,
                                onTap: () {
                                  _searchCtrl.clear();
                                  _runAddSearch('');
                                },
                              ),
                          ],
                        ),
                      ),
                      const SizedBox(height: 10),
                      if (_searchResults.isNotEmpty)
                        _buildAddSongList(sl.id, _searchResults, cs)
                      else if (quickCandidates.isNotEmpty) ...[
                        Text(
                          '最近の履歴・高評価から追加',
                          style: TextStyle(
                            fontFamily: kFontSans,
                            fontSize: 12,
                            fontWeight: FontWeight.w600,
                            color: cs.onSurfaceVariant,
                          ),
                        ),
                        const SizedBox(height: 6),
                        _buildAddSongList(
                            sl.id, quickCandidates.take(8).toList(), cs),
                      ],
                    ],
                  ),
                ),
              ),
              const SizedBox(height: 16),

              // Track List + Mix Connector Bars
              if (sl.songs.isEmpty)
                Container(
                  padding:
                      const EdgeInsets.symmetric(vertical: 46, horizontal: 28),
                  decoration: BoxDecoration(
                    color: bgFill,
                    borderRadius: BorderRadius.circular(cs.cardRadius),
                  ),
                  child: Column(
                    children: [
                      Icon(Icons.equalizer_rounded,
                          size: 42, color: cs.primary),
                      const SizedBox(height: 12),
                      Text(
                        'セットリストが空です',
                        style: TextStyle(
                          fontFamily: kFontSans,
                          fontSize: 17,
                          fontWeight: FontWeight.w600,
                          color: cs.onSurface,
                        ),
                      ),
                      const SizedBox(height: 6),
                      Text(
                        '「曲を追加」から YouTube Music や SoundCloud の曲を入れて、曲間の Mix を自由に作り込めます。',
                        textAlign: TextAlign.center,
                        style: TextStyle(
                          fontFamily: kFontSans,
                          fontSize: 13.5,
                          color: cs.onSurfaceVariant,
                        ),
                      ),
                    ],
                  ),
                )
              else
                Container(
                  padding: const EdgeInsets.all(14),
                  decoration: BoxDecoration(
                    color: bgFill,
                    borderRadius: BorderRadius.circular(cs.cardRadius),
                  ),
                  child: Column(
                    crossAxisAlignment: CrossAxisAlignment.stretch,
                    children: [
                      AnimatedItemColumn<int>(
                        key: ValueKey('sl_tracks_${sl.id}'),
                        items: [for (int i = 0; i < sl.songs.length; i++) i],
                        keyOf: (i) =>
                            '${sl.songs[i].v}_${sl.songs.take(i).where((s) => s.v == sl.songs[i].v).length}',
                        itemBuilder: (_, i, _) => Column(
                          crossAxisAlignment: CrossAxisAlignment.stretch,
                          children: [
                            _buildTrackRow(sl, sl.songs[i], i, cs),
                            if (i < sl.songs.length - 1)
                              _buildTransitionConnector(
                                  sl, i, sl.songs[i], sl.songs[i + 1], cs),
                          ],
                        ),
                      ),
                      const SizedBox(height: 10),
                      Padding(
                        padding: const EdgeInsets.symmetric(horizontal: 6),
                        child: Text(
                          '曲と曲の間のバーをクリックすると、波形ドラッグ・ホイール微調整・小節数・Volume / EQ / Effects / Speed をリアルタイムプレビュー付きで編集できます。',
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
            ],
          ),
        ),
      ),
    );
  }

  Future<void> _commitRename(String id) async {
    final t = _renameCtrl.text.trim();
    if (t.isEmpty) return;
    setState(() => _renameOpen = false);
    await widget.store.renameSetlist(id, t);
  }

  Widget _buildAddSongList(String setlistId, List<Song> songs, SonivaScheme cs) {
    return ConstrainedBox(
      constraints: const BoxConstraints(maxHeight: 280),
      child: SmoothDesktopScroll(
        fadeSurface: cs.surfaceContainer,
        child: Column(
          children: [
            for (final sg in songs)
              Padding(
                padding: const EdgeInsets.only(bottom: 4),
                child: Row(
                  children: [
                    SonivaArt(
                      url: widget.store.artUrl(sg.th, size: 120),
                      headers: widget.store.authHeaders,
                      size: 40,
                      radius: 10,
                      cs: cs,
                    ),
                    const SizedBox(width: 10),
                    Expanded(
                      child: Column(
                        crossAxisAlignment: CrossAxisAlignment.start,
                        children: [
                          Text(
                            sg.t,
                            maxLines: 1,
                            overflow: TextOverflow.ellipsis,
                            style: TextStyle(
                              fontFamily: kFontSans,
                              fontSize: 13.5,
                              fontWeight: FontWeight.w600,
                              color: cs.onSurface,
                            ),
                          ),
                          Text(
                            sg.displayArtist,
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
                    const SizedBox(width: 8),
                    M3PillButton(
                      label: '追加',
                      icon: Icons.add_rounded,
                      tonal: true,
                      cs: cs,
                      padding: const EdgeInsets.symmetric(
                          horizontal: 11, vertical: 6),
                      onTap: () => widget.store.addSongToSetlist(setlistId, sg),
                    ),
                  ],
                ),
              ),
          ],
        ),
      ),
    );
  }

  Widget _buildTrackRow(
    SetlistItem sl,
    Song song,
    int idx,
    SonivaScheme cs,
  ) {
    final playing = widget.store.state.current?.v == song.v &&
        widget.store.state.activeSetlistId == sl.id;
    return SpringPress(
      scaleTo: 0.99,
      onTap: () => widget.store.postAction({
        'cmd': 'play_setlist',
        'id': sl.id,
        'index': idx,
      }),
      child: AnimatedContainer(
        duration: const Duration(milliseconds: 180),
        padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 9),
        decoration: BoxDecoration(
          color: playing
              ? cs.primaryContainer.withValues(alpha: cs.dark ? 0.36 : 0.48)
              : Colors.transparent,
          borderRadius: BorderRadius.circular(14),
        ),
        child: Row(
          children: [
            SizedBox(
              width: 24,
              child: Text(
                '${idx + 1}',
                textAlign: TextAlign.center,
                style: TextStyle(
                  fontFamily: kFontMono,
                  fontSize: 13,
                  fontWeight: FontWeight.w600,
                  color: playing ? cs.primary : cs.onSurfaceVariant,
                ),
              ),
            ),
            const SizedBox(width: 10),
            SonivaArt(
              url: widget.store.artUrl(song.th, size: 160),
              headers: widget.store.authHeaders,
              size: 46,
              radius: 11,
              cs: cs,
            ),
            const SizedBox(width: 12),
            Expanded(
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  Text(
                    song.t,
                    maxLines: 1,
                    overflow: TextOverflow.ellipsis,
                    style: TextStyle(
                      fontFamily: kFontSans,
                      fontSize: 14.5,
                      fontWeight: FontWeight.w600,
                      color: playing ? cs.primary : cs.onSurface,
                    ),
                  ),
                  const SizedBox(height: 2),
                  Text(
                    song.displayArtist.isNotEmpty
                        ? song.displayArtist
                        : (song.isSoundCloud ? 'SoundCloud' : 'YouTube Music'),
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
            // Spotify Mix DJ Metadata column: BPM + color-coded Camelot Key badge + duration
            Column(
              crossAxisAlignment: CrossAxisAlignment.end,
              children: [
                if (song.bpm != null && song.bpm! > 0)
                  Text(
                    '${song.bpm!.round()} bpm',
                    style: TextStyle(
                      fontFamily: kFontMono,
                      fontSize: 12,
                      fontWeight: FontWeight.w700,
                      color: cs.onSurface,
                    ),
                  ),
                const SizedBox(height: 2),
                Row(
                  mainAxisSize: MainAxisSize.min,
                  children: [
                    if (song.camelot.isNotEmpty) ...[
                      Container(
                        padding: const EdgeInsets.symmetric(
                            horizontal: 6, vertical: 1.5),
                        decoration: BoxDecoration(
                          color: Color(song.camelotColor != 0
                              ? song.camelotColor
                              : 0xFFE4A36C),
                          borderRadius: BorderRadius.circular(5),
                        ),
                        child: Text(
                          song.camelot,
                          style: const TextStyle(
                            fontFamily: kFontMono,
                            fontSize: 10.5,
                            fontWeight: FontWeight.w700,
                            color: Color(0xFF121212),
                          ),
                        ),
                      ),
                      const SizedBox(width: 6),
                    ],
                    if (song.d > 0)
                      Text(
                        fmtTimeMs(song.d * 1000),
                        style: TextStyle(
                          fontFamily: kFontMono,
                          fontSize: 12,
                          color: cs.onSurfaceVariant,
                        ),
                      ),
                  ],
                ),
              ],
            ),
            const SizedBox(width: 8),
            if (idx > 0)
              M3IconBtn(
                icon: Icons.keyboard_arrow_up_rounded,
                size: 30,
                iconSize: 18,
                fg: cs.onSurfaceVariant,
                tooltip: '上へ移動',
                onTap: () =>
                    widget.store.moveSongInSetlist(sl.id, idx, idx - 1),
              ),
            if (idx < sl.songs.length - 1)
              M3IconBtn(
                icon: Icons.keyboard_arrow_down_rounded,
                size: 30,
                iconSize: 18,
                fg: cs.onSurfaceVariant,
                tooltip: '下へ移動',
                onTap: () =>
                    widget.store.moveSongInSetlist(sl.id, idx, idx + 1),
              ),
            M3IconBtn(
              icon: Icons.close_rounded,
              size: 30,
              iconSize: 16,
              fg: cs.error,
              tooltip: 'セットリストから削除',
              onTap: () => widget.store.removeSongFromSetlist(sl.id, idx),
            ),
          ],
        ),
      ),
    );
  }

  Widget _buildTransitionConnector(
    SetlistItem sl,
    int idx,
    Song songA,
    Song songB,
    SonivaScheme cs,
  ) {
    final tr = sl.transitions[idx];
    final active = tr != null && tr.enabled;
    final compat = sl.compat[idx];

    String label;
    if (active) {
      final barStr = tr.curve == 3
          ? 'Slam'
          : (tr.bars == 1 ? '1 bar' : '${tr.bars} bars');
      final outStr = tr.outStartMs >= 0 ? fmtTimeMs(tr.outStartMs) : '末尾';
      final inStr = fmtTimeMs(tr.inStartMs);
      final spdTag = (tr.tempoMode == 4 || tr.tempoMode == 3)
          ? ' • ${mixTempoShortLabel(tr.tempoMode, tr.outSpeed, tr.inSpeed)}'
          : '';
      if (tr.preset == MixPresetIds.auto &&
          tr.outStartMs < 0 &&
          tr.inStartMs == 0) {
        label = 'Auto • $barStr$spdTag';
      } else {
        label =
            '${MixPresetIds.label(tr.preset)} • $barStr$spdTag ($outStr → $inStr)';
      }
    } else {
      label = 'Mix を設定';
    }

    final matchTag = switch (compat?.level) {
      final l when l != null && l >= 2 => '相性◎',
      1 => 'エネルギーUP',
      _ => null,
    };

    return Padding(
      padding: const EdgeInsets.symmetric(horizontal: 20, vertical: 3),
      child: SpringPress(
        scaleTo: 0.985,
        onTap: () => widget.store.openMixEditor(idx),
        child: AnimatedContainer(
          key: Key('mix_connector_$idx'),
          duration: const Duration(milliseconds: 260),
          curve: SonivaMotion.sharpEnter,
          padding: const EdgeInsets.symmetric(horizontal: 14, vertical: 7.5),
          decoration: BoxDecoration(
            color: active
                ? cs.primaryContainer.withValues(alpha: cs.dark ? 0.40 : 0.50)
                : cs.surfaceHigh.withValues(alpha: 0.72),
            borderRadius: BorderRadius.circular(99),
          ),
          child: Row(
            children: [
              AnimatedSwitcher(
                duration: const Duration(milliseconds: 220),
                transitionBuilder: (child, anim) => ScaleTransition(
                  scale: anim,
                  child: FadeTransition(opacity: anim, child: child),
                ),
                child: Icon(
                  active ? Icons.graphic_eq_rounded : Icons.tune_rounded,
                  key: ValueKey(active),
                  size: 16,
                  color: active ? cs.primary : cs.onSurfaceVariant,
                ),
              ),
              const SizedBox(width: 8),
              Expanded(
                child: AnimatedSwitcher(
                  duration: const Duration(milliseconds: 220),
                  layoutBuilder: (cur, prev) => Stack(
                    alignment: Alignment.centerLeft,
                    children: [...prev, if (cur != null) cur],
                  ),
                  child: Text(
                    label,
                    key: ValueKey(label),
                    maxLines: 1,
                    overflow: TextOverflow.ellipsis,
                    style: TextStyle(
                      fontFamily: kFontSans,
                      fontSize: 12.5,
                      fontWeight: active ? FontWeight.w600 : FontWeight.w500,
                      color: active ? cs.onSurface : cs.onSurfaceVariant,
                    ),
                  ),
                ),
              ),
              if (matchTag != null) ...[
                Container(
                  padding:
                      const EdgeInsets.symmetric(horizontal: 8, vertical: 2),
                  decoration: BoxDecoration(
                    color: kMixColGood.withValues(alpha: 0.16),
                    borderRadius: BorderRadius.circular(99),
                  ),
                  child: Text(
                    matchTag,
                    style: const TextStyle(
                      fontFamily: kFontSans,
                      fontSize: 11,
                      fontWeight: FontWeight.w600,
                      color: kMixColGood,
                    ),
                  ),
                ),
                const SizedBox(width: 8),
              ],
              Icon(Icons.chevron_right_rounded,
                  size: 18, color: cs.onSurfaceVariant),
            ],
          ),
        ),
      ),
    );
  }
}

// ============================================================================
// 2) Spotify-Style Desktop Mix Studio Editor (PC Mouse + Wheel + 60fps Curves)
// ============================================================================

class MixStudioEditor extends StatefulWidget {
  final SonivaStore store;
  final SonivaScheme cs;
  final SetlistItem setlist;
  final int pairIdx;

  const MixStudioEditor({
    super.key,
    required this.store,
    required this.cs,
    required this.setlist,
    required this.pairIdx,
  });

  @override
  State<MixStudioEditor> createState() => _MixStudioEditorState();
}

class _MixStudioEditorState extends State<MixStudioEditor>
    with TickerProviderStateMixin {
  static const int _samples = 32;

  late MixTransitionData _draft;
  int _openParamCol = -1; // -1 none, 0 Volume, 1 EQ, 2 Effects, 3 Speed
  bool _barsOpen = false;
  bool _nudgeOpen = false;
  DateTime? _snapHintUntil;

  // Spring morph state for the 3 color-coded automation curves & overlap width
  late List<double> _prevVolA, _curVolA, _prevVolB, _curVolB;
  late List<double> _prevEqA, _curEqA, _prevEqB, _curEqB;
  late List<double> _prevFxA, _curFxA, _prevFxB, _curFxB;
  double _prevEqAlpha = 1.0, _curEqAlpha = 1.0;
  double _prevFxAlpha = 0.0, _curFxAlpha = 0.0;

  late final AnimationController _morphCtrl =
      AnimationController.unbounded(vsync: this, value: 1.0);
  late final AnimationController _overlapCtrl =
      AnimationController.unbounded(vsync: this, value: 0.62);
  late final AnimationController _caretCtrl =
      AnimationController.unbounded(vsync: this, value: 0.5);

  Song get _songA => widget.setlist.songs[widget.pairIdx];
  Song get _songB => widget.setlist.songs[widget.pairIdx + 1];
  int get _durA => (_songA.d * 1000) >= 10000 ? _songA.d * 1000 : 180000;
  int get _durB => (_songB.d * 1000) >= 10000 ? _songB.d * 1000 : 180000;
  double? get _bpmA => _songA.bpm;
  double? get _bpmB => _songB.bpm;

  @override
  void initState() {
    super.initState();
    _draft = widget.setlist.transitions[widget.pairIdx] ??
        MixPresetIds.applyTo(
            MixPresetIds.rise, const MixTransitionData(), _bpmB ?? _bpmA);
    _prevVolA = List.filled(_samples + 1, 0.0);
    _curVolA = List.filled(_samples + 1, 0.0);
    _prevVolB = List.filled(_samples + 1, 0.0);
    _curVolB = List.filled(_samples + 1, 0.0);
    _prevEqA = List.filled(_samples + 1, 0.0);
    _curEqA = List.filled(_samples + 1, 0.0);
    _prevEqB = List.filled(_samples + 1, 0.0);
    _curEqB = List.filled(_samples + 1, 0.0);
    _prevFxA = List.filled(_samples + 1, 0.0);
    _curFxA = List.filled(_samples + 1, 0.0);
    _prevFxB = List.filled(_samples + 1, 0.0);
    _curFxB = List.filled(_samples + 1, 0.0);
    _sampleCurves(_draft, intoPrev: true);
    _sampleCurves(_draft, intoPrev: false);
    _overlapCtrl.value = _targetOverlap(_draft);
    _caretCtrl.value = _presetFraction(_draft.preset);
  }

  @override
  void dispose() {
    _morphCtrl.dispose();
    _overlapCtrl.dispose();
    _caretCtrl.dispose();
    super.dispose();
  }

  double _targetOverlap(MixTransitionData tr) {
    if (!tr.enabled || tr.curve == 3) return 0.28;
    if (tr.bars <= 1) return 0.36;
    if (tr.bars == 2) return 0.48;
    if (tr.bars <= 4) return 0.62;
    if (tr.bars <= 8) return 0.72;
    return 0.80;
  }

  double _presetFraction(int preset) {
    final idx = MixPresetIds.ordered.indexOf(preset);
    if (idx < 0) return 0.5;
    return (idx + 0.5) / MixPresetIds.ordered.length;
  }

  void _sampleCurves(MixTransitionData tr, {required bool intoPrev}) {
    final vA = intoPrev ? _prevVolA : _curVolA;
    final vB = intoPrev ? _prevVolB : _curVolB;
    final eA = intoPrev ? _prevEqA : _curEqA;
    final eB = intoPrev ? _prevEqB : _curEqB;
    final fA = intoPrev ? _prevFxA : _curFxA;
    final fB = intoPrev ? _prevFxB : _curFxB;
    for (int i = 0; i <= _samples; i++) {
      final u = i / _samples;
      final (va, vb) = mixVolumeGains(u, tr.curve);
      final (ea, eb) = mixEqLevels(u, tr.eqMode);
      final (fa, fb) = mixFxLevels(u, tr.fxMode);
      vA[i] = va;
      vB[i] = vb;
      eA[i] = ea;
      eB[i] = eb;
      fA[i] = fa;
      fB[i] = fb;
    }
    final eqA = tr.eqMode != 0 ? 1.0 : 0.0;
    final fxA = tr.fxMode != 0 ? 1.0 : 0.0;
    if (intoPrev) {
      _prevEqAlpha = eqA;
      _prevFxAlpha = fxA;
    } else {
      _curEqAlpha = eqA;
      _curFxAlpha = fxA;
    }
  }

  void _updateDraft(MixTransitionData next, {bool animateCurves = false}) {
    if (animateCurves) {
      final m = _morphCtrl.value.clamp(0.0, 1.0);
      for (int i = 0; i <= _samples; i++) {
        _prevVolA[i] = _prevVolA[i] + (_curVolA[i] - _prevVolA[i]) * m;
        _prevVolB[i] = _prevVolB[i] + (_curVolB[i] - _prevVolB[i]) * m;
        _prevEqA[i] = _prevEqA[i] + (_curEqA[i] - _prevEqA[i]) * m;
        _prevEqB[i] = _prevEqB[i] + (_curEqB[i] - _prevEqB[i]) * m;
        _prevFxA[i] = _prevFxA[i] + (_curFxA[i] - _prevFxA[i]) * m;
        _prevFxB[i] = _prevFxB[i] + (_curFxB[i] - _prevFxB[i]) * m;
      }
      _prevEqAlpha = _prevEqAlpha + (_curEqAlpha - _prevEqAlpha) * m;
      _prevFxAlpha = _prevFxAlpha + (_curFxAlpha - _prevFxAlpha) * m;
      _sampleCurves(next, intoPrev: false);
      _morphCtrl.value = 0.0;
      _morphCtrl.animateWith(
          SpringSimulation(SonivaMotion.spatialDefault, 0.0, 1.0, 0.0));
      _overlapCtrl.animateWith(SpringSimulation(
        SonivaMotion.spatialDefault,
        _overlapCtrl.value,
        _targetOverlap(next),
        _overlapCtrl.velocity,
      ));
      _caretCtrl.animateWith(SpringSimulation(
        SonivaMotion.spatialFast,
        _caretCtrl.value,
        _presetFraction(next.preset),
        _caretCtrl.velocity,
      ));
    } else {
      _sampleCurves(next, intoPrev: true);
      _sampleCurves(next, intoPrev: false);
      _overlapCtrl.value = _targetOverlap(next);
    }
    setState(() => _draft = next);
  }

  int _beatMs(double? bpm) =>
      (bpm != null && bpm >= 40 && bpm <= 320) ? (60000.0 / bpm).round() : 500;

  void _nudgeOut(int deltaMs) {
    final cur = mixComputeTriggerMs(_draft, _durA);
    final next =
        (cur + deltaMs).clamp(500, math.max(1000, _durA - 1000)).toInt();
    _updateDraft(_draft.copyWith(outStartMs: next, enabled: true));
  }

  void _nudgeIn(int deltaMs) {
    final next =
        (_draft.inStartMs + deltaMs).clamp(0, math.max(0, _durB - 4000)).toInt();
    _updateDraft(_draft.copyWith(inStartMs: next, enabled: true));
  }

  Future<void> _saveAndExit() async {
    await widget.store.saveSetlistTransition(
      widget.setlist.id,
      widget.pairIdx,
      _draft,
    );
    widget.store.closeMixEditor();
  }

  void _togglePreview() {
    final isPrev = widget.store.state.activeSetlistId == '__preview__' &&
        (widget.store.state.playing || widget.store.state.state == 'LOADING');
    if (isPrev) {
      widget.store.postAction({'cmd': 'toggle'});
    } else {
      widget.store.previewSetlistTransition(_songA, _songB, _draft);
    }
  }

  @override
  Widget build(BuildContext context) {
    final cs = widget.cs;
    final store = widget.store;
    final compat = widget.setlist.compat[widget.pairIdx];
    final effOutMs = mixComputeTriggerMs(_draft, _durA);
    final barLabel = _draft.curve == 3
        ? 'Slam'
        : (_draft.bars == 1 ? '1 bar' : '${_draft.bars} bars');
    final bpmDiff = (_bpmA != null && _bpmB != null)
        ? (_bpmA! - _bpmB!).abs().round()
        : null;
    final matchMsg = _draft.tempoMode == 4
        ? '速度 ${mixTempoShortLabel(_draft.tempoMode, _draft.outSpeed, _draft.inSpeed)}'
        : (compat != null && compat.level >= 2)
            ? compat.label
            : (bpmDiff != null && bpmDiff <= 2)
                ? 'BPM 一致'
                : (compat?.label ?? '');

    final stageBg = cs.dark
        ? Color.lerp(const Color(0xFF1A1A1D), cs.surfaceContainer, 0.45)!
        : cs.surfaceContainer;
    final cardBg = cs.dark
        ? Color.lerp(const Color(0xFF151518), cs.surfaceLow, 0.5)!
        : cs.surfaceHigh;

    return SmoothDesktopScroll(
      key: const Key('mix_studio_editor'),
      fadeSurface: cs.surface,
      fadeStart: 12,
      fadeEnd: 40,
      padding: const EdgeInsets.fromLTRB(26, 8, 26, 108),
      child: Center(
        child: ConstrainedBox(
          constraints: const BoxConstraints(maxWidth: 1020),
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.stretch,
            children: [
              // 1) Compact Studio Top Bar
              Row(
                children: [
                  M3IconBtn(
                    key: const Key('mix_editor_close_btn'),
                    icon: Icons.arrow_back_rounded,
                    size: 40,
                    iconSize: 20,
                    bg: cs.surfaceHigh,
                    fg: cs.onSurface,
                    tooltip: '戻る',
                    onTap: store.closeMixEditor,
                  ),
                  const SizedBox(width: 12),
                  Expanded(
                    child: Column(
                      crossAxisAlignment: CrossAxisAlignment.start,
                      children: [
                        Row(
                          children: [
                            Flexible(
                              child: Text(
                                _songA.t,
                                maxLines: 1,
                                overflow: TextOverflow.ellipsis,
                                style: TextStyle(
                                  fontFamily: kFontSans,
                                  fontSize: 16.5,
                                  fontWeight: FontWeight.w700,
                                  color: cs.onSurface,
                                ),
                              ),
                            ),
                            if (_songA.camelot.isNotEmpty) ...[
                              const SizedBox(width: 8),
                              _camelotBadge(
                                  _songA.camelot, _songA.camelotColor),
                            ],
                          ],
                        ),
                        const SizedBox(height: 2),
                        Row(
                          children: [
                            Text(
                              '曲A • ${_bpmA != null ? '${_bpmA!.round()} bpm' : '-- bpm'}',
                              style: TextStyle(
                                fontFamily: kFontMono,
                                fontSize: 12,
                                color: cs.onSurfaceVariant,
                              ),
                            ),
                            if (matchMsg.isNotEmpty) ...[
                              const SizedBox(width: 8),
                              Container(
                                padding: const EdgeInsets.symmetric(
                                    horizontal: 8, vertical: 2),
                                decoration: BoxDecoration(
                                  color: kMixColGood.withValues(alpha: 0.16),
                                  borderRadius: BorderRadius.circular(99),
                                ),
                                child: Text(
                                  matchMsg,
                                  style: const TextStyle(
                                    fontFamily: kFontSans,
                                    fontSize: 11,
                                    fontWeight: FontWeight.w600,
                                    color: kMixColGood,
                                  ),
                                ),
                              ),
                            ],
                          ],
                        ),
                      ],
                    ),
                  ),
                  M3IconBtn(
                    icon: Icons.refresh_rounded,
                    size: 38,
                    iconSize: 19,
                    bg: cs.surfaceHigh,
                    fg: cs.onSurfaceVariant,
                    tooltip: 'Auto にリセット',
                    onTap: () {
                      final reset = MixPresetIds.applyTo(
                        MixPresetIds.auto,
                        const MixTransitionData(outStartMs: -1, inStartMs: 0),
                        _bpmB ?? _bpmA,
                      );
                      _updateDraft(reset, animateCurves: true);
                      store.showSnack('Auto にリセットしました');
                    },
                  ),
                  const SizedBox(width: 8),
                  SpringPress(
                    scaleTo: 0.94,
                    onTap: () => _updateDraft(
                      _draft.copyWith(enabled: !_draft.enabled),
                      animateCurves: true,
                    ),
                    child: AnimatedContainer(
                      duration: const Duration(milliseconds: 200),
                      padding: const EdgeInsets.symmetric(
                          horizontal: 12, vertical: 8),
                      decoration: BoxDecoration(
                        color: _draft.enabled
                            ? kMixColGood.withValues(alpha: 0.18)
                            : cs.surfaceHigh,
                        borderRadius: BorderRadius.circular(99),
                      ),
                      child: Text(
                        _draft.enabled ? 'Mix ON' : 'OFF',
                        style: TextStyle(
                          fontFamily: kFontMono,
                          fontSize: 12,
                          fontWeight: FontWeight.w700,
                          color: _draft.enabled
                              ? kMixColGood
                              : cs.onSurfaceVariant,
                        ),
                      ),
                    ),
                  ),
                  const SizedBox(width: 8),
                  M3PillButton(
                    key: const Key('mix_editor_save_btn'),
                    label: '保存',
                    icon: Icons.check_rounded,
                    primary: true,
                    cs: cs,
                    onTap: _saveAndExit,
                  ),
                ],
              ),
              const SizedBox(height: 12),

              // 2) Dual-Track Overview Minimap (Click/Drag Track A or Track B)
              _MixOverviewMinimap(
                durA: _durA,
                durB: _durB,
                draft: _draft,
                bpmA: _bpmA,
                bpmB: _bpmB,
                cs: cs,
                onChanged: (next) => _updateDraft(next, animateCurves: false),
              ),
              const SizedBox(height: 10),

              // 3) Interactive Zoomed Dual-Waveform + 3-Curve Stage + Floating Bars Pill
              SizedBox(
                height: 296,
                child: Stack(
                  children: [
                    Positioned.fill(
                      bottom: 18,
                      child: ValueListenableBuilder<TickFrame>(
                        valueListenable: store.tickNotifier,
                        builder: (_, tick, _) => AnimatedBuilder(
                          animation:
                              Listenable.merge([_morphCtrl, _overlapCtrl]),
                          builder: (_, _) {
                            final isPrev =
                                store.state.activeSetlistId == '__preview__';
                            final isPrevPlaying =
                                isPrev && (tick.playing || store.state.state == 'LOADING');
                            return _MixWaveStage(
                              songA: _songA,
                              songB: _songB,
                              durA: _durA,
                              durB: _durB,
                              bpmA: _bpmA,
                              bpmB: _bpmB,
                              draft: _draft,
                              stageBg: stageBg,
                              cs: cs,
                              morphT: _morphCtrl.value.clamp(0.0, 1.0),
                              overlapFrac: _overlapCtrl.value.clamp(0.24, 0.82),
                              prevVolA: _prevVolA,
                              curVolA: _curVolA,
                              prevVolB: _prevVolB,
                              curVolB: _curVolB,
                              prevEqA: _prevEqA,
                              curEqA: _curEqA,
                              prevEqB: _prevEqB,
                              curEqB: _curEqB,
                              prevFxA: _prevFxA,
                              curFxA: _curFxA,
                              prevFxB: _prevFxB,
                              curFxB: _curFxB,
                              prevEqAlpha: _prevEqAlpha,
                              curEqAlpha: _curEqAlpha,
                              prevFxAlpha: _prevFxAlpha,
                              curFxAlpha: _curFxAlpha,
                              isPreviewActive: isPrev,
                              isPreviewPlaying: isPrevPlaying,
                              currentVideoId: store.state.current?.v ?? '',
                              tickPosMs: tick.pos,
                              tickCrossfading: tick.crossfading ||
                                  store.state.isCrossfading,
                              tickCrossfadeProgress: tick.crossfading
                                  ? tick.crossfadeProgress
                                  : store.state.crossfadeProgress,
                              showSnapHint: _snapHintUntil != null &&
                                  DateTime.now().isBefore(_snapHintUntil!),
                              onTogglePlay: _togglePreview,
                              onScrubChanged: (next, snapped) {
                                if (snapped) {
                                  _snapHintUntil = DateTime.now()
                                      .add(const Duration(milliseconds: 950));
                                }
                                _updateDraft(next, animateCurves: false);
                              },
                              onWheelNudge: (lane, deltaMs) {
                                if (lane == 1) {
                                  _nudgeOut(deltaMs);
                                } else {
                                  _nudgeIn(deltaMs);
                                }
                              },
                            );
                          },
                        ),
                      ),
                    ),
                    // Floating "4 bars v" Pill
                    Align(
                      alignment: Alignment.bottomCenter,
                      child: SpringPress(
                        scaleTo: 0.94,
                        onTap: () => setState(() {
                          _barsOpen = !_barsOpen;
                          if (_barsOpen) _openParamCol = -1;
                        }),
                        child: Container(
                          key: const Key('mix_bars_pill'),
                          padding: const EdgeInsets.symmetric(
                              horizontal: 16, vertical: 7),
                          decoration: BoxDecoration(
                            color: cs.surfaceHigh,
                            borderRadius: BorderRadius.circular(99),
                            border: Border.all(
                              color: cs.outlineVariant.withValues(alpha: 0.5),
                            ),
                          ),
                          child: Row(
                            mainAxisSize: MainAxisSize.min,
                            children: [
                              Text(
                                barLabel,
                                style: TextStyle(
                                  fontFamily: kFontMono,
                                  fontSize: 12.5,
                                  fontWeight: FontWeight.w700,
                                  color: cs.onSurface,
                                ),
                              ),
                              const SizedBox(width: 4),
                              Icon(
                                _barsOpen
                                    ? Icons.keyboard_arrow_up_rounded
                                    : Icons.keyboard_arrow_down_rounded,
                                size: 16,
                                color: cs.onSurfaceVariant,
                              ),
                            ],
                          ),
                        ),
                      ),
                    ),
                  ],
                ),
              ),

              // Bar Length Selector Drawer (1 / 2 / 4 / 8 / 12 bars)
              CollapsibleSection(
                expanded: _barsOpen,
                child: Padding(
                  padding: const EdgeInsets.only(top: 10, bottom: 4),
                  child: Row(
                    mainAxisAlignment: MainAxisAlignment.center,
                    children: [
                      for (final b in const [1, 2, 4, 8, 12]) ...[
                        FilterPill(
                          label: b == 1 ? '1 bar' : '$b bars',
                          selected: _draft.bars == b && _draft.curve != 3,
                          cs: cs,
                          blur: store.state.prefs.blur,
                          onTap: () {
                            final next = _draft.copyWith(
                              bars: b,
                              durationMs: mixBarsToMs(b, _bpmB ?? _bpmA,
                                  fallbackMs: _draft.durationMs),
                              curve: _draft.curve == 3 ? 1 : _draft.curve,
                              enabled: true,
                            );
                            setState(() => _barsOpen = false);
                            _updateDraft(next, animateCurves: true);
                          },
                        ),
                        if (b != 12) const SizedBox(width: 8),
                      ],
                    ],
                  ),
                ),
              ),
              const SizedBox(height: 10),

              // 4) Track B Info Strip + Toggleable Pro Micro-Alignment Drawer
              Row(
                children: [
                  SonivaArt(
                    url: store.artUrl(_songB.th, size: 120),
                    headers: store.authHeaders,
                    size: 46,
                    radius: 11,
                    cs: cs,
                  ),
                  const SizedBox(width: 12),
                  Expanded(
                    child: Column(
                      crossAxisAlignment: CrossAxisAlignment.start,
                      children: [
                        Text(
                          _songB.t,
                          maxLines: 1,
                          overflow: TextOverflow.ellipsis,
                          style: TextStyle(
                            fontFamily: kFontSans,
                            fontSize: 15.5,
                            fontWeight: FontWeight.w700,
                            color: cs.onSurface,
                          ),
                        ),
                        Text(
                          _songB.displayArtist.isNotEmpty
                              ? _songB.displayArtist
                              : 'Unknown Artist',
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
                  SpringPress(
                    scaleTo: 0.96,
                    onTap: () => setState(() => _nudgeOpen = !_nudgeOpen),
                    child: Container(
                      key: const Key('mix_timing_toggle_btn'),
                      padding: const EdgeInsets.symmetric(
                          horizontal: 12, vertical: 7),
                      decoration: BoxDecoration(
                        color: cs.surfaceHigh.withValues(alpha: 0.72),
                        borderRadius: BorderRadius.circular(14),
                      ),
                      child: Column(
                        crossAxisAlignment: CrossAxisAlignment.end,
                        children: [
                          Text(
                            _bpmB != null
                                ? '${_bpmB!.round()} bpm'
                                : (_bpmA != null
                                    ? '${_bpmA!.round()} bpm'
                                    : '-- bpm'),
                            style: TextStyle(
                              fontFamily: kFontMono,
                              fontSize: 13,
                              fontWeight: FontWeight.w700,
                              color: cs.onSurface,
                            ),
                          ),
                          const SizedBox(height: 2),
                          Row(
                            mainAxisSize: MainAxisSize.min,
                            children: [
                              if (_songB.camelot.isNotEmpty) ...[
                                _camelotBadge(
                                    _songB.camelot, _songB.camelotColor),
                                const SizedBox(width: 6),
                              ],
                              Text(
                                '${fmtTimeMs(effOutMs)} → ${fmtTimeMs(_draft.inStartMs)}',
                                style: TextStyle(
                                  fontFamily: kFontMono,
                                  fontSize: 12,
                                  color: cs.onSurfaceVariant,
                                ),
                              ),
                              const SizedBox(width: 4),
                              Icon(
                                _nudgeOpen
                                    ? Icons.expand_less_rounded
                                    : Icons.tune_rounded,
                                size: 15,
                                color: cs.onSurfaceVariant,
                              ),
                            ],
                          ),
                        ],
                      ),
                    ),
                  ),
                ],
              ),

              // Pro Beat-Grid & +/-10ms Micro-Alignment Drawer
              CollapsibleSection(
                expanded: _nudgeOpen,
                child: Container(
                  margin: const EdgeInsets.only(top: 10),
                  padding: const EdgeInsets.all(14),
                  decoration: BoxDecoration(
                    color: cardBg,
                    borderRadius: BorderRadius.circular(16),
                  ),
                  child: Column(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      Wrap(
                        spacing: 8,
                        runSpacing: 8,
                        children: [
                          FilterPill(
                            label: _draft.beatSnap ? 'ビート吸着 ON' : 'ビート吸着 OFF',
                            selected: _draft.beatSnap,
                            cs: cs,
                            blur: store.state.prefs.blur,
                            onTap: () => _updateDraft(
                                _draft.copyWith(beatSnap: !_draft.beatSnap)),
                          ),
                          FilterPill(
                            label:
                                '速度: ${mixTempoShortLabel(_draft.tempoMode, _draft.outSpeed, _draft.inSpeed)}',
                            selected: _draft.tempoMode != 0,
                            cs: cs,
                            blur: store.state.prefs.blur,
                            onTap: () {
                              final nextMode = switch (_draft.tempoMode) {
                                0 => 2,
                                2 => 3,
                                3 => 1,
                                _ => 0,
                              };
                              _updateDraft(
                                  _draft.copyWith(tempoMode: nextMode));
                            },
                          ),
                        ],
                      ),
                      const SizedBox(height: 10),
                      _nudgeRow(
                        'Out',
                        kMixColVol,
                        cs,
                        onMinusBeat: () => _nudgeOut(-_beatMs(_bpmA)),
                        onMinus10: () => _nudgeOut(-10),
                        onPlus10: () => _nudgeOut(10),
                        onPlusBeat: () => _nudgeOut(_beatMs(_bpmA)),
                        resetLabel: '末尾自動',
                        onReset: () =>
                            _updateDraft(_draft.copyWith(outStartMs: -1)),
                      ),
                      const SizedBox(height: 8),
                      _nudgeRow(
                        'In',
                        kMixColFx,
                        cs,
                        onMinusBeat: () => _nudgeIn(-_beatMs(_bpmB)),
                        onMinus10: () => _nudgeIn(-10),
                        onPlus10: () => _nudgeIn(10),
                        onPlusBeat: () => _nudgeIn(_beatMs(_bpmB)),
                        resetLabel: '0:00',
                        onReset: () =>
                            _updateDraft(_draft.copyWith(inStartMs: 0)),
                      ),
                    ],
                  ),
                ),
              ),
              const SizedBox(height: 12),

              // 5) 4-Column Parameter Box (Volume | EQ | Effects | Speed) + Spring-Gliding Bottom Caret
              AnimatedBuilder(
                animation: _caretCtrl,
                builder: (_, child) => CustomPaint(
                  painter: _CaretFramePainter(
                    fillColor: cardBg,
                    caretFrac: _caretCtrl.value.clamp(0.05, 0.95),
                  ),
                  child: child,
                ),
                child: Padding(
                  padding: const EdgeInsets.fromLTRB(8, 12, 8, 19),
                  child: Row(
                    children: [
                      Expanded(
                        child: _paramCol('Volume', kMixColVol,
                            mixVolumeLabel(_draft.curve), 0, cs),
                      ),
                      Expanded(
                        child: _paramCol('EQ', kMixColEq,
                            mixEqLabel(_draft.eqMode), 1, cs),
                      ),
                      Expanded(
                        child: _paramCol('Effects', kMixColFx,
                            mixFxLabel(_draft.fxMode), 2, cs),
                      ),
                      Expanded(
                        child: _paramCol(
                          'Speed',
                          kMixColGood,
                          mixTempoShortLabel(_draft.tempoMode,
                              _draft.outSpeed, _draft.inSpeed),
                          3,
                          cs,
                        ),
                      ),
                    ],
                  ),
                ),
              ),

              // Inline Option Picker Drawer for Volume / EQ / Effects / Speed
              CollapsibleSection(
                expanded: _openParamCol >= 0,
                child: Padding(
                  padding: const EdgeInsets.only(top: 8, bottom: 4),
                  child: _buildParamPicker(cs),
                ),
              ),
              const SizedBox(height: 8),

              // 6) Bottom 7 Spotify-Style Preset Cards (Auto, Fade, Rise, Blend, Wave, Melt, Slam)
              Row(
                children: [
                  for (int i = 0; i < MixPresetIds.ordered.length; i++) ...[
                    if (i > 0) const SizedBox(width: 8),
                    Expanded(
                      child: _buildPresetCard(MixPresetIds.ordered[i], cs),
                    ),
                  ],
                ],
              ),
            ],
          ),
        ),
      ),
    );
  }

  Widget _camelotBadge(String code, int colorVal) => Container(
        padding: const EdgeInsets.symmetric(horizontal: 6, vertical: 1.5),
        decoration: BoxDecoration(
          color: Color(colorVal != 0 ? colorVal : 0xFFE4A36C),
          borderRadius: BorderRadius.circular(5),
        ),
        child: Text(
          code,
          style: const TextStyle(
            fontFamily: kFontMono,
            fontSize: 10.5,
            fontWeight: FontWeight.w700,
            color: Color(0xFF121212),
          ),
        ),
      );

  Widget _nudgeRow(
    String label,
    Color accent,
    SonivaScheme cs, {
    required VoidCallback onMinusBeat,
    required VoidCallback onMinus10,
    required VoidCallback onPlus10,
    required VoidCallback onPlusBeat,
    required String resetLabel,
    required VoidCallback onReset,
  }) {
    Widget chip(String txt, VoidCallback onTap) => SpringPress(
          scaleTo: 0.93,
          onTap: onTap,
          child: Container(
            padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 5),
            decoration: BoxDecoration(
              color: cs.surfaceHigh,
              borderRadius: BorderRadius.circular(99),
            ),
            child: Text(
              txt,
              style: TextStyle(
                fontFamily: kFontMono,
                fontSize: 11.5,
                fontWeight: FontWeight.w600,
                color: cs.onSurface,
              ),
            ),
          ),
        );
    return Wrap(
      spacing: 6,
      runSpacing: 6,
      crossAxisAlignment: WrapCrossAlignment.center,
      children: [
        SizedBox(
          width: 34,
          child: Text(
            label,
            style: TextStyle(
              fontFamily: kFontMono,
              fontSize: 12,
              fontWeight: FontWeight.w700,
              color: accent,
            ),
          ),
        ),
        chip('-1拍', onMinusBeat),
        chip('-10ms', onMinus10),
        chip('+10ms', onPlus10),
        chip('+1拍', onPlusBeat),
        chip(resetLabel, onReset),
      ],
    );
  }

  Widget _paramCol(
    String title,
    Color accent,
    String value,
    int colIdx,
    SonivaScheme cs,
  ) {
    final active = _openParamCol == colIdx;
    return SpringPress(
      scaleTo: 0.95,
      onTap: () => setState(() {
        _barsOpen = false;
        _openParamCol = active ? -1 : colIdx;
      }),
      child: Container(
        key: Key('mix_param_col_$colIdx'),
        padding: const EdgeInsets.symmetric(horizontal: 6, vertical: 6),
        decoration: BoxDecoration(
          color: active ? accent.withValues(alpha: 0.12) : Colors.transparent,
          borderRadius: BorderRadius.circular(12),
        ),
        child: Column(
          children: [
            Text(
              title,
              style: TextStyle(
                fontFamily: kFontSans,
                fontSize: 12,
                fontWeight: FontWeight.w700,
                color: accent,
              ),
            ),
            const SizedBox(height: 4),
            Row(
              mainAxisAlignment: MainAxisAlignment.center,
              children: [
                Flexible(
                  child: Text(
                    value,
                    maxLines: 1,
                    overflow: TextOverflow.ellipsis,
                    style: TextStyle(
                      fontFamily: kFontSans,
                      fontSize: 13.5,
                      fontWeight: FontWeight.w600,
                      color: cs.onSurface,
                    ),
                  ),
                ),
                const SizedBox(width: 2),
                Icon(
                  active
                      ? Icons.keyboard_arrow_up_rounded
                      : Icons.keyboard_arrow_down_rounded,
                  size: 15,
                  color: cs.onSurfaceVariant,
                ),
              ],
            ),
          ],
        ),
      ),
    );
  }

  Widget _buildParamPicker(SonivaScheme cs) {
    if (_openParamCol == 3) return _buildSpeedPicker(cs);
    final accent = switch (_openParamCol) {
      0 => kMixColVol,
      1 => kMixColEq,
      _ => kMixColFx,
    };
    final opts = switch (_openParamCol) {
      0 => const [(1, 'Overlap'), (0, 'Crossfade'), (2, 'Smooth'), (3, 'Slam')],
      1 => const [
          (1, 'End bass swap'),
          (2, 'Center bass swap'),
          (4, 'Start bass swap'),
          (3, 'Smooth EQ'),
          (0, 'Off'),
        ],
      _ => const [(1, 'Low pass'), (2, 'High pass'), (3, 'Echo fade'), (0, 'Off')],
    };
    final cur = switch (_openParamCol) {
      0 => _draft.curve,
      1 => _draft.eqMode,
      _ => _draft.fxMode,
    };
    return Wrap(
      alignment: WrapAlignment.center,
      spacing: 8,
      runSpacing: 8,
      children: [
        for (final (code, lbl) in opts)
          SpringPress(
            scaleTo: 0.94,
            onTap: () {
              final next = switch (_openParamCol) {
                0 => _draft.copyWith(curve: code, enabled: true),
                1 => _draft.copyWith(eqMode: code, enabled: true),
                _ => _draft.copyWith(fxMode: code, enabled: true),
              };
              setState(() => _openParamCol = -1);
              _updateDraft(next, animateCurves: true);
            },
            child: AnimatedContainer(
              duration: const Duration(milliseconds: 180),
              padding: const EdgeInsets.symmetric(horizontal: 14, vertical: 8),
              decoration: BoxDecoration(
                color: code == cur ? accent : cs.surfaceHigh,
                borderRadius: BorderRadius.circular(99),
              ),
              child: Text(
                lbl,
                style: TextStyle(
                  fontFamily: kFontSans,
                  fontSize: 12.5,
                  fontWeight: FontWeight.w700,
                  color: code == cur ? const Color(0xFF121212) : cs.onSurface,
                ),
              ),
            ),
          ),
      ],
    );
  }

  Widget _buildSpeedPicker(SonivaScheme cs) {
    final presets = const [
      ('遠BPM自動', 2, 1.0, 1.0),
      ('1:1 BPM同期', 3, 1.0, 1.0),
      ('自然 ±12%', 1, 1.0, 1.0),
      ('0.5x', 4, 0.50, 0.50),
      ('曲A→0.5x', 4, 0.50, 1.00),
      ('0.75x', 4, 0.75, 0.75),
      ('1.25x', 4, 1.25, 1.25),
      ('1.5x', 4, 1.50, 1.50),
      ('2.0x', 4, 2.00, 2.00),
      ('Off', 0, 1.0, 1.0),
    ];

    void adjustCustom(double dOut, double dIn) {
      final nOut = (((_draft.outSpeed + dOut).clamp(0.50, 2.00) * 20).round() /
          20.0);
      final nIn =
          (((_draft.inSpeed + dIn).clamp(0.50, 2.00) * 20).round() / 20.0);
      _updateDraft(_draft.copyWith(
        tempoMode: 4,
        outSpeed: nOut,
        inSpeed: nIn,
        enabled: true,
      ));
    }

    Widget stepBtn(String lbl, VoidCallback onTap) => SpringPress(
          scaleTo: 0.92,
          onTap: onTap,
          child: Container(
            padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 4),
            decoration: BoxDecoration(
              color: cs.surfaceHigh,
              borderRadius: BorderRadius.circular(99),
            ),
            child: Text(
              lbl,
              style: TextStyle(
                fontFamily: kFontMono,
                fontSize: 13,
                fontWeight: FontWeight.w700,
                color: cs.onSurface,
              ),
            ),
          ),
        );

    return Column(
      children: [
        Wrap(
          alignment: WrapAlignment.center,
          spacing: 7,
          runSpacing: 7,
          children: [
            for (final (lbl, mode, os, ins) in presets)
              SpringPress(
                scaleTo: 0.94,
                onTap: () => _updateDraft(_draft.copyWith(
                  tempoMode: mode,
                  outSpeed: mode == 4 ? os : _draft.outSpeed,
                  inSpeed: mode == 4 ? ins : _draft.inSpeed,
                  enabled: true,
                )),
                child: AnimatedContainer(
                  duration: const Duration(milliseconds: 180),
                  padding:
                      const EdgeInsets.symmetric(horizontal: 12, vertical: 7),
                  decoration: BoxDecoration(
                    color: (_draft.tempoMode == mode &&
                            (mode != 4 ||
                                ((_draft.outSpeed - os).abs() < 0.02 &&
                                    (_draft.inSpeed - ins).abs() < 0.02)))
                        ? kMixColGood
                        : cs.surfaceHigh,
                    borderRadius: BorderRadius.circular(99),
                  ),
                  child: Text(
                    lbl,
                    style: TextStyle(
                      fontFamily: kFontSans,
                      fontSize: 12,
                      fontWeight: FontWeight.w700,
                      color: (_draft.tempoMode == mode &&
                              (mode != 4 ||
                                  ((_draft.outSpeed - os).abs() < 0.02 &&
                                      (_draft.inSpeed - ins).abs() < 0.02)))
                          ? const Color(0xFF121212)
                          : cs.onSurface,
                    ),
                  ),
                ),
              ),
          ],
        ),
        const SizedBox(height: 10),
        Wrap(
          alignment: WrapAlignment.center,
          spacing: 8,
          runSpacing: 6,
          crossAxisAlignment: WrapCrossAlignment.center,
          children: [
            const Text('曲A終端',
                style: TextStyle(
                    fontFamily: kFontSans,
                    fontSize: 11.5,
                    fontWeight: FontWeight.w700,
                    color: kMixColVol)),
            stepBtn('−', () => adjustCustom(-0.05, 0)),
            Text(mixFmtSpeed(_draft.outSpeed),
                style: TextStyle(
                    fontFamily: kFontMono,
                    fontSize: 12.5,
                    fontWeight: FontWeight.w700,
                    color: cs.onSurface)),
            stepBtn('＋', () => adjustCustom(0.05, 0)),
            const SizedBox(width: 10),
            const Text('曲B開始',
                style: TextStyle(
                    fontFamily: kFontSans,
                    fontSize: 11.5,
                    fontWeight: FontWeight.w700,
                    color: kMixColFx)),
            stepBtn('−', () => adjustCustom(0, -0.05)),
            Text('${mixFmtSpeed(_draft.inSpeed)}→1x',
                style: TextStyle(
                    fontFamily: kFontMono,
                    fontSize: 12.5,
                    fontWeight: FontWeight.w700,
                    color: cs.onSurface)),
            stepBtn('＋', () => adjustCustom(0, 0.05)),
          ],
        ),
      ],
    );
  }

  Widget _buildPresetCard(int preset, SonivaScheme cs) {
    final sel = _draft.preset == preset;
    return SpringPress(
      scaleTo: 0.94,
      onTap: () {
        final next = MixPresetIds.applyTo(preset, _draft, _bpmB ?? _bpmA);
        _updateDraft(next, animateCurves: true);
      },
      child: AnimatedContainer(
        key: Key('mix_preset_$preset'),
        duration: const Duration(milliseconds: 220),
        curve: SonivaMotion.sharpEnter,
        height: 46,
        decoration: BoxDecoration(
          color: sel ? cs.inverseSurface : cs.surfaceHigh,
          borderRadius: BorderRadius.circular(14),
        ),
        alignment: Alignment.center,
        child: Row(
          mainAxisAlignment: MainAxisAlignment.center,
          mainAxisSize: MainAxisSize.min,
          children: [
            if (preset == MixPresetIds.auto) ...[
              Icon(
                Icons.auto_awesome_rounded,
                size: 15,
                color: sel ? cs.inverseOnSurface : cs.onSurface,
              ),
              const SizedBox(width: 4),
            ],
            Text(
              MixPresetIds.label(preset),
              style: TextStyle(
                fontFamily: kFontSans,
                fontSize: 13.5,
                fontWeight: FontWeight.w700,
                color: sel ? cs.inverseOnSurface : cs.onSurface,
              ),
            ),
          ],
        ),
      ),
    );
  }
}

// ============================================================================
// Dual-Track Overview Minimap (Click/Drag to Jump Drops & Choruses)
// ============================================================================

class _MixOverviewMinimap extends StatefulWidget {
  final int durA;
  final int durB;
  final MixTransitionData draft;
  final double? bpmA;
  final double? bpmB;
  final SonivaScheme cs;
  final ValueChanged<MixTransitionData> onChanged;

  const _MixOverviewMinimap({
    required this.durA,
    required this.durB,
    required this.draft,
    required this.bpmA,
    required this.bpmB,
    required this.cs,
    required this.onChanged,
  });

  @override
  State<_MixOverviewMinimap> createState() => _MixOverviewMinimapState();
}

class _MixOverviewMinimapState extends State<_MixOverviewMinimap> {
  int _dragRow = 0;

  void _scrub(double x, double w, {required bool snap}) {
    const labelW = 20.0;
    final barW = math.max(1.0, w - labelW);
    final frac = ((x - labelW) / barW).clamp(0.0, 1.0);
    if (_dragRow == 1) {
      var target = (frac * widget.durA)
          .round()
          .clamp(500, math.max(1000, widget.durA - 1000))
          .toInt();
      if (snap && widget.draft.beatSnap) {
        target = mixSnapToBeatMs(target, widget.bpmA)
            .clamp(500, math.max(1000, widget.durA - 1000))
            .toInt();
      }
      widget.onChanged(widget.draft.copyWith(outStartMs: target, enabled: true));
    } else if (_dragRow == 2) {
      var target = (frac * widget.durB)
          .round()
          .clamp(0, math.max(0, widget.durB - 4000))
          .toInt();
      if (snap && widget.draft.beatSnap) {
        target = mixSnapToBeatMs(target, widget.bpmB)
            .clamp(0, math.max(0, widget.durB - 4000))
            .toInt();
      }
      widget.onChanged(widget.draft.copyWith(inStartMs: target, enabled: true));
    }
  }

  @override
  Widget build(BuildContext context) {
    return LayoutBuilder(builder: (_, box) {
      final w = box.maxWidth;
      return MouseRegion(
        cursor: SystemMouseCursors.grab,
        child: GestureDetector(
          behavior: HitTestBehavior.opaque,
          onPanDown: (d) {
            _dragRow = d.localPosition.dy < 19 ? 1 : 2;
            _scrub(d.localPosition.dx, w, snap: false);
          },
          onPanUpdate: (d) => _scrub(d.localPosition.dx, w, snap: false),
          onPanEnd: (_) => _dragRow = 0,
          onTapUp: (d) {
            _dragRow = d.localPosition.dy < 19 ? 1 : 2;
            _scrub(d.localPosition.dx, w, snap: true);
            _dragRow = 0;
          },
          child: SizedBox(
            height: 38,
            child: CustomPaint(
              painter: _OverviewPainter(
                durA: widget.durA,
                durB: widget.durB,
                draft: widget.draft,
                cs: widget.cs,
              ),
            ),
          ),
        ),
      );
    });
  }
}

class _OverviewPainter extends CustomPainter {
  final int durA;
  final int durB;
  final MixTransitionData draft;
  final SonivaScheme cs;

  const _OverviewPainter({
    required this.durA,
    required this.durB,
    required this.draft,
    required this.cs,
  });

  @override
  void paint(Canvas canvas, Size size) {
    const labelW = 20.0;
    final barW = math.max(40.0, size.width - labelW);
    const rowH = 10.0;
    const topA = 4.0;
    final topB = size.height - rowH - 4.0;
    final fadeMs = mixEffectiveDurationMs(draft);

    final trackBg = Paint()..color = cs.surfaceHigh;
    final playedP = Paint()..color = cs.onSurface.withValues(alpha: 0.28);
    final winAP = Paint()..color = kMixColVol;
    final winBP = Paint()..color = kMixColFx;

    void drawLabel(String txt, double y) {
      final tp = TextPainter(
        text: TextSpan(
          text: txt,
          style: TextStyle(
            fontFamily: kFontMono,
            fontSize: 10.5,
            fontWeight: FontWeight.w700,
            color: cs.onSurfaceVariant,
          ),
        ),
        textDirection: TextDirection.ltr,
      )..layout();
      tp.paint(canvas, Offset(2, y - 1));
    }

    // Track A
    final effOut = mixComputeTriggerMs(draft, durA);
    final outFrac = (effOut / math.max(1, durA)).clamp(0.0, 1.0);
    final winWA = ((fadeMs / math.max(1, durA)) * barW).clamp(12.0, barW * 0.4);
    final winLA = (labelW + outFrac * barW).clamp(labelW, labelW + barW - winWA);
    drawLabel('A', topA);
    canvas.drawRRect(
        RRect.fromRectAndRadius(
            Rect.fromLTWH(labelW, topA, barW, rowH), const Radius.circular(5)),
        trackBg);
    canvas.drawRRect(
        RRect.fromRectAndRadius(
            Rect.fromLTWH(labelW, topA, (winLA + winWA - labelW), rowH),
            const Radius.circular(5)),
        playedP);
    canvas.drawRRect(
        RRect.fromRectAndRadius(
            Rect.fromLTWH(winLA, topA, winWA, rowH), const Radius.circular(5)),
        winAP);

    // Track B
    final inFrac = (draft.inStartMs / math.max(1, durB)).clamp(0.0, 1.0);
    final winWB = ((fadeMs / math.max(1, durB)) * barW).clamp(12.0, barW * 0.4);
    final winLB = (labelW + inFrac * barW).clamp(labelW, labelW + barW - winWB);
    drawLabel('B', topB);
    canvas.drawRRect(
        RRect.fromRectAndRadius(
            Rect.fromLTWH(labelW, topB, barW, rowH), const Radius.circular(5)),
        trackBg);
    canvas.drawRRect(
        RRect.fromRectAndRadius(
            Rect.fromLTWH(winLB, topB, labelW + barW - winLB, rowH),
            const Radius.circular(5)),
        playedP);
    canvas.drawRRect(
        RRect.fromRectAndRadius(
            Rect.fromLTWH(winLB, topB, winWB, rowH), const Radius.circular(5)),
        winBP);
  }

  @override
  bool shouldRepaint(covariant _OverviewPainter old) =>
      old.draft != draft || old.durA != durA || old.durB != durB;
}

// ============================================================================
// Interactive Dual-Waveform + Beatgrid + 3-Curve Stage (Drag + Wheel + Playhead)
// ============================================================================

class _MixWaveStage extends StatefulWidget {
  final Song songA;
  final Song songB;
  final int durA;
  final int durB;
  final double? bpmA;
  final double? bpmB;
  final MixTransitionData draft;
  final Color stageBg;
  final SonivaScheme cs;
  final double morphT;
  final double overlapFrac;
  final List<double> prevVolA, curVolA, prevVolB, curVolB;
  final List<double> prevEqA, curEqA, prevEqB, curEqB;
  final List<double> prevFxA, curFxA, prevFxB, curFxB;
  final double prevEqAlpha, curEqAlpha, prevFxAlpha, curFxAlpha;
  final bool isPreviewActive;
  final bool isPreviewPlaying;
  final String currentVideoId;
  final int tickPosMs;
  final bool tickCrossfading;
  final double tickCrossfadeProgress;
  final bool showSnapHint;
  final VoidCallback onTogglePlay;
  final void Function(MixTransitionData next, bool snapped) onScrubChanged;
  final void Function(int lane, int deltaMs) onWheelNudge;

  const _MixWaveStage({
    required this.songA,
    required this.songB,
    required this.durA,
    required this.durB,
    required this.bpmA,
    required this.bpmB,
    required this.draft,
    required this.stageBg,
    required this.cs,
    required this.morphT,
    required this.overlapFrac,
    required this.prevVolA,
    required this.curVolA,
    required this.prevVolB,
    required this.curVolB,
    required this.prevEqA,
    required this.curEqA,
    required this.prevEqB,
    required this.curEqB,
    required this.prevFxA,
    required this.curFxA,
    required this.prevFxB,
    required this.curFxB,
    required this.prevEqAlpha,
    required this.curEqAlpha,
    required this.prevFxAlpha,
    required this.curFxAlpha,
    required this.isPreviewActive,
    required this.isPreviewPlaying,
    required this.currentVideoId,
    required this.tickPosMs,
    required this.tickCrossfading,
    required this.tickCrossfadeProgress,
    required this.showSnapHint,
    required this.onTogglePlay,
    required this.onScrubChanged,
    required this.onWheelNudge,
  });

  @override
  State<_MixWaveStage> createState() => _MixWaveStageState();
}

class _MixWaveStageState extends State<_MixWaveStage> {
  int _dragLane = 0; // 1 = Track A Out, 2 = Track B In
  double _startDx = 0;
  int _startOutMs = 0;
  int _startInMs = 0;

  @override
  Widget build(BuildContext context) {
    return LayoutBuilder(builder: (_, box) {
      final w = math.max(1.0, box.maxWidth);
      final h = math.max(1.0, box.maxHeight);
      final cx = w * 0.5;
      final cy = h * 0.5;

      return Listener(
        onPointerSignal: (sig) {
          if (sig is PointerScrollEvent) {
            final lane = sig.localPosition.dy < cy ? 1 : 2;
            final shift = HardwareKeyboard.instance.isShiftPressed;
            final dir = sig.scrollDelta.dy > 0 ? 1 : -1;
            final bpm = lane == 1 ? widget.bpmA : widget.bpmB;
            final beat = (bpm != null && bpm >= 40 && bpm <= 320)
                ? (60000.0 / bpm).round()
                : 500;
            widget.onWheelNudge(lane, dir * (shift ? 10 : beat));
          }
        },
        child: MouseRegion(
          cursor: _dragLane != 0
              ? SystemMouseCursors.grabbing
              : SystemMouseCursors.grab,
          child: GestureDetector(
            behavior: HitTestBehavior.opaque,
            onHorizontalDragStart: (d) {
              _dragLane = d.localPosition.dy < cy ? 1 : 2;
              _startDx = d.localPosition.dx;
              _startOutMs = mixComputeTriggerMs(widget.draft, widget.durA);
              _startInMs = widget.draft.inStartMs;
              setState(() {});
            },
            onHorizontalDragUpdate: (d) {
              if (_dragLane == 0) return;
              final dx = d.localPosition.dx - _startDx;
              final overlapW = math.max(60.0, w * widget.overlapFrac);
              final fadeMs = math.max(1500, mixEffectiveDurationMs(widget.draft));
              final deltaMs = (-dx / overlapW * fadeMs).round();
              if (_dragLane == 1) {
                final nextOut = (_startOutMs + deltaMs)
                    .clamp(500, math.max(1000, widget.durA - 1000))
                    .toInt();
                widget.onScrubChanged(
                  widget.draft.copyWith(outStartMs: nextOut, enabled: true),
                  false,
                );
              } else {
                final nextIn = (_startInMs + deltaMs)
                    .clamp(0, math.max(0, widget.durB - 4000))
                    .toInt();
                widget.onScrubChanged(
                  widget.draft.copyWith(inStartMs: nextIn, enabled: true),
                  false,
                );
              }
            },
            onHorizontalDragEnd: (_) {
              if (_dragLane != 0 && widget.draft.beatSnap) {
                if (_dragLane == 1 && widget.bpmA != null) {
                  final snapped = mixSnapToBeatMs(
                          mixComputeTriggerMs(widget.draft, widget.durA),
                          widget.bpmA)
                      .clamp(500, math.max(1000, widget.durA - 1000))
                      .toInt();
                  widget.onScrubChanged(
                      widget.draft.copyWith(outStartMs: snapped), true);
                } else if (_dragLane == 2 && widget.bpmB != null) {
                  final snapped =
                      mixSnapToBeatMs(widget.draft.inStartMs, widget.bpmB)
                          .clamp(0, math.max(0, widget.durB - 4000))
                          .toInt();
                  widget.onScrubChanged(
                      widget.draft.copyWith(inStartMs: snapped), true);
                }
              }
              setState(() => _dragLane = 0);
            },
            child: Stack(
              fit: StackFit.expand,
              children: [
                CustomPaint(
                  painter: _WaveStagePainter(
                    widget: widget,
                    dragLane: _dragLane,
                  ),
                ),
                // Center floating Play / Pause Preview Button
                Positioned(
                  left: cx - 25,
                  top: cy - 25,
                  child: Tooltip(
                    message: widget.isPreviewPlaying
                        ? 'プレビューを一時停止'
                        : 'つなぎをリアルタイム試聴',
                    child: SpringPress(
                      scaleTo: 0.90,
                      onTap: widget.onTogglePlay,
                      child: Container(
                        key: const Key('mix_preview_play_btn'),
                        width: 50,
                        height: 50,
                        decoration: BoxDecoration(
                          color: widget.cs.inverseSurface,
                          shape: BoxShape.circle,
                          boxShadow: [
                            BoxShadow(
                              color: Colors.black.withValues(alpha: 0.36),
                              blurRadius: 14,
                              offset: const Offset(0, 4),
                            ),
                          ],
                        ),
                        alignment: Alignment.center,
                        child: Icon(
                          widget.isPreviewPlaying
                              ? Icons.pause_rounded
                              : Icons.play_arrow_rounded,
                          size: 26,
                          color: widget.cs.inverseOnSurface,
                        ),
                      ),
                    ),
                  ),
                ),
              ],
            ),
          ),
        ),
      );
    });
  }
}

class _WaveStagePainter extends CustomPainter {
  final _MixWaveStage widget;
  final int dragLane;

  const _WaveStagePainter({required this.widget, required this.dragLane});

  double _waveAmp(int seed, double timeSec, double? bpm) {
    if (timeSec < 0) return 0.04;
    final beatFreq = (bpm ?? 128.0) / 60.0;
    final beatPhase = (timeSec * beatFreq) % 1.0;
    final kick = beatPhase < 0.16 ? 1.0 - beatPhase / 0.16 : 0.0;
    final idx = (timeSec * 14.0).floor();
    int h = ((idx * 374761393) ^ (seed * 668265263)) & 0xFFFFFFFF;
    h = ((h ^ (h >> 13)) * 1274126177) & 0xFFFFFFFF;
    final r = ((h >> 16) & 0xFF) / 255.0;
    final phrase = 0.62 + 0.38 * math.sin(timeSec * 0.37 + (seed & 15)).abs();
    return (0.14 + 0.54 * r * phrase + 0.36 * kick).clamp(0.10, 1.0);
  }

  @override
  void paint(Canvas canvas, Size size) {
    final w = size.width;
    final h = size.height;
    if (w <= 0 || h <= 0) return;

    final tr = widget.draft;
    final cs = widget.cs;
    const boxTop = 4.0;
    final boxBot = h - 4.0;
    final boxH = math.max(120.0, boxBot - boxTop);
    final overlapW = w * widget.overlapFrac;
    final zL = (w - overlapW) * 0.5;
    final zR = zL + overlapW;
    final midY = boxTop + boxH * 0.5;

    // 1) Center rounded overlap studio card
    canvas.drawRRect(
      RRect.fromRectAndRadius(
          Rect.fromLTRB(zL, boxTop, zR, boxBot), const Radius.circular(20)),
      Paint()..color = widget.stageBg,
    );

    // 2) Musical beat-grid lines
    final totalBeats = (tr.bars * 4).clamp(4, 48);
    final stepBeat = totalBeats > 32 ? 2 : 1;
    final gridP = Paint()..strokeWidth = 1.0;
    for (int b = stepBeat; b < totalBeats; b += stepBeat) {
      final gx = zL + overlapW * (b / totalBeats);
      final isBar = b % 4 == 0;
      gridP.color = cs.onSurface.withValues(alpha: isBar ? 0.16 : 0.06);
      canvas.drawLine(Offset(gx, boxTop + 10), Offset(gx, boxBot - 10), gridP);
    }

    // 3) Dense mirrored waveforms for Track A (top) & Track B (bottom)
    final laneATop = boxTop + 20.0;
    final laneABot = midY - 12.0;
    final laneBTop = midY + 12.0;
    final laneBBot = boxBot - 20.0;
    final cyA = (laneATop + laneABot) * 0.5;
    final cyB = (laneBTop + laneBBot) * 0.5;
    final halfHA = (laneABot - laneATop) * 0.5;
    final halfHB = (laneBBot - laneBTop) * 0.5;

    final effOutMs = mixComputeTriggerMs(tr, widget.durA);
    final fadeMs = math.max(500, mixEffectiveDurationMs(tr));
    final msPerPx = fadeMs / math.max(1.0, overlapW);
    const barStep = 3.8;
    const barW = 2.2;
    final nBars = math.max(32, (w / barStep).floor());
    final enabledA = tr.enabled ? 1.0 : 0.30;
    final seedA = widget.songA.v.hashCode;
    final seedB = widget.songB.v.hashCode;

    final waveActiveP = Paint();
    final waveMutedP = Paint()..color = cs.onSurface.withValues(alpha: 0.16);

    for (int i = 0; i < nBars; i++) {
      final x = (i + 0.5) * barStep;
      final tA = (effOutMs + (x - zL) * msPerPx) / 1000.0;
      final tB = (tr.inStartMs + (x - zL) * msPerPx) / 1000.0;

      final ampA = _waveAmp(seedA, tA, widget.bpmA);
      final activeA = x <= zR;
      final hA = halfHA *
          (0.14 + 0.86 * ampA) *
          (tA > widget.durA / 1000.0 ? 0.25 : 1.0);
      waveActiveP.color =
          cs.onSurface.withValues(alpha: 0.78 * (0.55 + 0.45 * enabledA));
      canvas.drawRRect(
        RRect.fromRectAndRadius(
            Rect.fromLTRB(x - barW * 0.5, cyA - hA, x + barW * 0.5, cyA + hA),
            const Radius.circular(barW)),
        activeA ? waveActiveP : waveMutedP,
      );

      final ampB = _waveAmp(seedB, tB, widget.bpmB);
      final activeB = x >= zL;
      final hB = halfHB * (0.14 + 0.86 * ampB) * (tB < 0 ? 0.20 : 1.0);
      canvas.drawRRect(
        RRect.fromRectAndRadius(
            Rect.fromLTRB(x - barW * 0.5, cyB - hB, x + barW * 0.5, cyB + hB),
            const Radius.circular(barW)),
        activeB ? waveActiveP : waveMutedP,
      );
    }

    // 4) Three color-coded spring-morphed automation curves inside overlap window
    if (enabledA > 0.1) {
      final m = widget.morphT;
      final eqVis =
          (widget.prevEqAlpha + (widget.curEqAlpha - widget.prevEqAlpha) * m) *
              enabledA;
      final fxVis =
          (widget.prevFxAlpha + (widget.curFxAlpha - widget.prevFxAlpha) * m) *
              enabledA;

      void drawCurve(
        double topY,
        double botY,
        List<double> prevArr,
        List<double> curArr,
        Color col,
        double alpha,
        double offsetY,
      ) {
        final spanY = math.max(1.0, botY - topY);
        final path = Path();
        for (int i = 0; i < curArr.length; i++) {
          final u = i / (curArr.length - 1);
          final x = zL + u * overlapW;
          final v = (prevArr[i] + (curArr[i] - prevArr[i]) * m).clamp(0.0, 1.0);
          final y = (botY - v * spanY + offsetY).clamp(topY - 5.0, botY + 5.0);
          if (i == 0) {
            path.moveTo(x, y);
          } else {
            path.lineTo(x, y);
          }
        }
        canvas.drawPath(
          path,
          Paint()
            ..style = PaintingStyle.stroke
            ..strokeWidth = 2.0
            ..strokeCap = StrokeCap.round
            ..strokeJoin = StrokeJoin.round
            ..color = col.withValues(alpha: (0.94 * alpha).clamp(0.0, 1.0)),
        );
      }

      if (fxVis > 0.02) {
        drawCurve(laneATop, laneABot, widget.prevFxA, widget.curFxA, kMixColFx,
            fxVis, 4.0);
        drawCurve(laneBTop, laneBBot, widget.prevFxB, widget.curFxB, kMixColFx,
            fxVis, -4.0);
      }
      if (eqVis > 0.02) {
        drawCurve(laneATop, laneABot, widget.prevEqA, widget.curEqA, kMixColEq,
            eqVis, 1.5);
        drawCurve(laneBTop, laneBBot, widget.prevEqB, widget.curEqB, kMixColEq,
            eqVis, -1.5);
      }
      drawCurve(laneATop - 4, laneABot, widget.prevVolA, widget.curVolA,
          kMixColVol, enabledA, 0.0);
      drawCurve(laneBTop, laneBBot + 4, widget.prevVolB, widget.curVolB,
          kMixColVol, enabledA, 0.0);
    }

    // 5) Live sweeping preview playhead
    if (widget.isPreviewActive) {
      final pxPerMs = overlapW / math.max(300.0, fadeMs.toDouble());
      double? headX;
      if (widget.tickCrossfading) {
        headX = zL + widget.tickCrossfadeProgress.clamp(0.0, 1.0) * overlapW;
      } else if (widget.currentVideoId == widget.songA.v) {
        headX = (zL + (widget.tickPosMs - effOutMs) * pxPerMs).clamp(0.0, w);
      } else if (widget.currentVideoId == widget.songB.v) {
        headX = (zL + (widget.tickPosMs - tr.inStartMs) * pxPerMs).clamp(0.0, w);
      }
      if (headX != null) {
        canvas.drawLine(
          Offset(headX, boxTop + 6),
          Offset(headX, boxBot - 6),
          Paint()
            ..color = cs.onSurface.withValues(alpha: 0.25)
            ..strokeWidth = 6.0,
        );
        canvas.drawLine(
          Offset(headX, boxTop + 6),
          Offset(headX, boxBot - 6),
          Paint()
            ..color = cs.onSurface.withValues(alpha: 0.92)
            ..strokeWidth = 2.0,
        );
      }
    }

    // 6) Hint or Live Drag / Snap Pill
    void drawPill(String txt, double y) {
      final tp = TextPainter(
        text: TextSpan(
          text: txt,
          style: TextStyle(
            fontFamily: kFontMono,
            fontSize: 11.5,
            fontWeight: FontWeight.w700,
            color: cs.onSurface,
          ),
        ),
        textDirection: TextDirection.ltr,
      )..layout();
      final pw = tp.width + 22;
      const ph = 24.0;
      canvas.drawRRect(
        RRect.fromRectAndRadius(
            Rect.fromLTWH(w * 0.5 - pw * 0.5, y, pw, ph),
            const Radius.circular(12)),
        Paint()..color = cs.surfaceContainer.withValues(alpha: 0.92),
      );
      tp.paint(canvas, Offset(w * 0.5 - tp.width * 0.5, y + (ph - tp.height) * 0.5));
    }

    if (dragLane != 0) {
      final snapTag = tr.beatSnap ? ' • ビート吸着' : '';
      final txt = dragLane == 1
          ? '曲A Out  ${_fmtTenths(effOutMs)}$snapTag'
          : '曲B In  ${_fmtTenths(tr.inStartMs)}$snapTag';
      drawPill(txt, dragLane == 1 ? boxTop + 8 : boxBot - 32);
    } else if (widget.showSnapHint) {
      drawPill('ビートグリッドに吸着 ✓', boxTop + 8);
    } else {
      void drawHint(String txt, Offset pos, {bool alignRight = false}) {
        final tp = TextPainter(
          text: TextSpan(
            text: txt,
            style: TextStyle(
              fontFamily: kFontSans,
              fontSize: 10.5,
              color: cs.onSurfaceVariant.withValues(alpha: 0.55),
            ),
          ),
          textDirection: TextDirection.ltr,
        )..layout();
        tp.paint(
            canvas, alignRight ? Offset(pos.dx - tp.width, pos.dy) : pos);
      }

      drawHint('← ドラッグ／ホイールで曲A Out 調整', Offset(12, boxTop + 6));
      drawHint('ドラッグ／ホイールで曲B In 調整 →', Offset(w - 12, boxBot - 18),
          alignRight: true);
    }
  }

  @override
  bool shouldRepaint(covariant _WaveStagePainter old) => true;
}

class _CaretFramePainter extends CustomPainter {
  final Color fillColor;
  final double caretFrac;

  const _CaretFramePainter({required this.fillColor, required this.caretFrac});

  @override
  void paint(Canvas canvas, Size size) {
    final w = size.width;
    final h = size.height;
    if (w <= 0 || h <= 0) return;
    const caretH = 8.0;
    const caretHalf = 8.5;
    const rad = 16.0;
    final bot = h - caretH;
    final cx = (w * caretFrac).clamp(rad + caretHalf + 6, w - rad - caretHalf - 6);

    final path = Path()
      ..moveTo(rad, 0)
      ..lineTo(w - rad, 0)
      ..quadraticBezierTo(w, 0, w, rad)
      ..lineTo(w, bot - rad)
      ..quadraticBezierTo(w, bot, w - rad, bot)
      ..lineTo(cx + caretHalf, bot)
      ..lineTo(cx, bot + caretH)
      ..lineTo(cx - caretHalf, bot)
      ..lineTo(rad, bot)
      ..quadraticBezierTo(0, bot, 0, bot - rad)
      ..lineTo(0, rad)
      ..quadraticBezierTo(0, 0, rad, 0)
      ..close();
    canvas.drawPath(path, Paint()..color = fillColor);
  }

  @override
  bool shouldRepaint(covariant _CaretFramePainter old) =>
      old.fillColor != fillColor || (old.caretFrac - caretFrac).abs() > 0.001;
}

// ============================================================================
// 3) Morphing Create Bar: Single "作成" Button -> 1-Icon "+" Button + Input Field
// ============================================================================

/// Computes jump-free left-anchored (`fullWidthCollapsed == false`) or right-anchored
/// (`fullWidthCollapsed == true`) geometry for `MorphingCreateBar` (unit-tested).
({
  double btnLeft,
  double btnW,
  double inputLeft,
  double inputW,
}) computeMorphCreateBarLayout({
  required double availW,
  required double p,
  required bool fullWidthCollapsed,
  double iconBtnW = 44.0,
  double gap = 8.0,
}) {
  final v = p.clamp(0.0, 1.0);
  final collapsedW = fullWidthCollapsed ? availW : math.min(availW, 240.0);
  final btnW = (collapsedW + (iconBtnW - collapsedW) * v).clamp(iconBtnW, availW);
  final maxInputW = math.max(0.0, availW - btnW - gap * v);
  if (!fullWidthCollapsed) {
    // Keep the button strictly anchored at x = 0 so opening/canceling NEVER teleports across the bar!
    final targetExpandedInputW = math.max(0.0, availW - iconBtnW - gap);
    final inputW =
        (targetExpandedInputW * Curves.easeOutCubic.transform(v)).clamp(0.0, maxInputW);
    return (
      btnLeft: 0.0,
      btnW: btnW,
      inputLeft: btnW + gap * v,
      inputW: inputW,
    );
  }
  return (
    btnLeft: math.max(0.0, availW - btnW),
    btnW: btnW,
    inputLeft: 0.0,
    inputW: maxInputW,
  );
}

/// Starts strictly as a single Create pill button; tapping morphs the button smoothly
/// into a single 44x44 `+` icon button while unfolding the rounded text input beside it.
class MorphingCreateBar extends StatefulWidget {
  final SonivaScheme cs;
  final String createLabel;
  final String hintText;
  final String keyPrefix;
  final Future<void> Function(String title) onCreate;
  final bool fullWidthCollapsed;

  const MorphingCreateBar({
    super.key,
    required this.cs,
    required this.createLabel,
    required this.hintText,
    required this.keyPrefix,
    required this.onCreate,
    this.fullWidthCollapsed = true,
  });

  @override
  State<MorphingCreateBar> createState() => _MorphingCreateBarState();
}

class _MorphingCreateBarState extends State<MorphingCreateBar>
    with SingleTickerProviderStateMixin {
  late final AnimationController _ctrl = AnimationController.unbounded(
    vsync: this,
    value: 0.0,
  );
  final TextEditingController _textCtrl = TextEditingController();
  final FocusNode _focusNode = FocusNode();
  bool _expanded = false;
  bool _busy = false;

  @override
  void dispose() {
    _ctrl.dispose();
    _textCtrl.dispose();
    _focusNode.dispose();
    super.dispose();
  }

  void _setExpanded(bool open) {
    if (_expanded == open) return;
    setState(() => _expanded = open);
    _ctrl.animateWith(SpringSimulation(
      SonivaMotion.spatialDefault,
      _ctrl.value,
      open ? 1.0 : 0.0,
      _ctrl.velocity,
    ));
    if (open) {
      WidgetsBinding.instance.addPostFrameCallback((_) {
        if (mounted && _expanded) _focusNode.requestFocus();
      });
    } else {
      _focusNode.unfocus();
      _textCtrl.clear();
    }
  }

  Future<void> _submit() async {
    if (_busy) return;
    final name = _textCtrl.text.trim();
    if (name.isEmpty) {
      _focusNode.requestFocus();
      return;
    }
    setState(() => _busy = true);
    try {
      await widget.onCreate(name);
      if (mounted) _setExpanded(false);
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  @override
  Widget build(BuildContext context) {
    final cs = widget.cs;
    final ev = cs.style.ev > 0.5;
    final btnBg = ev ? kNothingRed : cs.primary;
    final btnFg = ev ? Colors.white : cs.onPrimary;
    const h = 44.0;
    const iconBtnW = 44.0;
    const gap = 8.0;

    return LayoutBuilder(builder: (_, box) {
      final availW = box.maxWidth.isFinite ? box.maxWidth : 380.0;

      return AnimatedBuilder(
        animation: _ctrl,
        builder: (_, _) {
          final p = _ctrl.value.clamp(0.0, 1.0);
          final geom = computeMorphCreateBarLayout(
            availW: availW,
            p: p,
            fullWidthCollapsed: widget.fullWidthCollapsed,
            iconBtnW: iconBtnW,
            gap: gap,
          );
          final btnW = geom.btnW;
          final inputW = geom.inputW;
          final labelAlpha = (1.0 - (p / 0.42)).clamp(0.0, 1.0);
          final blurOn = MotionBlurConfig.enabledOf(context);
          final inputReveal = blurOn
              ? ((p - 0.14) / 0.78).clamp(0.0, 1.0)
              : Curves.easeInOutCubic.transform(p).clamp(0.0, 1.0);
          final inputSigma = blurOn ? (3.5 * (1.0 - inputReveal)) : 0.0;

          final Widget btnWidget = SpringPress(
            scaleTo: 0.93,
            onTap: () {
              if (!_expanded) {
                _setExpanded(true);
              } else {
                unawaited(_submit());
              }
            },
            child: Container(
              key: Key('${widget.keyPrefix}_create_btn'),
              width: btnW,
              height: h,
              decoration: BoxDecoration(
                color: btnBg,
                borderRadius: BorderRadius.circular(22),
              ),
              alignment: Alignment.center,
              child: _busy
                  ? SizedBox(
                      width: 18,
                      height: 18,
                      child: CircularProgressIndicator(
                        strokeWidth: 2,
                        color: btnFg,
                      ),
                    )
                  : ClipRect(
                      child: Row(
                        mainAxisSize: MainAxisSize.min,
                        mainAxisAlignment: MainAxisAlignment.center,
                        children: [
                          Icon(Icons.add_rounded, size: 20, color: btnFg),
                          if (labelAlpha > 0.02 && btnW > 78) ...[
                            SizedBox(width: 7 * labelAlpha),
                            Flexible(
                              child: Opacity(
                                opacity: labelAlpha,
                                child: Text(
                                  widget.createLabel,
                                  maxLines: 1,
                                  overflow: TextOverflow.clip,
                                  softWrap: false,
                                  style: TextStyle(
                                    fontFamily: kFontSans,
                                    fontSize: 13.5,
                                    fontWeight: FontWeight.w600,
                                    color: btnFg,
                                  ),
                                ),
                              ),
                            ),
                          ],
                        ],
                      ),
                    ),
            ),
          );

          final Widget inputWidget = ClipRect(
            child: MotionBlurOpacity(
              opacity: inputReveal,
              blurSigma: inputSigma,
              child: Container(
                padding: const EdgeInsets.only(left: 14, right: 6),
                decoration: BoxDecoration(
                  color: cs.surfaceHigh,
                  borderRadius: BorderRadius.circular(22),
                ),
                alignment: Alignment.center,
                child: Row(
                  children: [
                    Expanded(
                      child: Focus(
                        onKeyEvent: (_, evKey) {
                          if (evKey is KeyDownEvent &&
                              evKey.logicalKey == LogicalKeyboardKey.escape) {
                            _setExpanded(false);
                            return KeyEventResult.handled;
                          }
                          return KeyEventResult.ignored;
                        },
                        child: TextField(
                          key: Key('${widget.keyPrefix}_create_input'),
                          controller: _textCtrl,
                          focusNode: _focusNode,
                          enabled: _expanded && !_busy,
                          onSubmitted: (_) => _submit(),
                          style: TextStyle(
                            fontFamily: kFontSans,
                            fontSize: 13.5,
                            color: cs.onSurface,
                          ),
                          decoration: InputDecoration(
                            isDense: true,
                            border: InputBorder.none,
                            hintText: widget.hintText,
                            hintStyle: TextStyle(
                              fontFamily: kFontSans,
                              fontSize: 13.5,
                              color: cs.onSurfaceVariant,
                            ),
                          ),
                        ),
                      ),
                    ),
                    M3IconBtn(
                      icon: Icons.close_rounded,
                      size: 30,
                      iconSize: 16,
                      fg: cs.onSurfaceVariant,
                      tooltip: 'キャンセル',
                      onTap: () => _setExpanded(false),
                    ),
                  ],
                ),
              ),
            ),
          );

          return SizedBox(
            height: h,
            width: availW,
            child: Stack(
              children: [
                if (p > 0.01 && inputW > 2.0)
                  Positioned(
                    left: geom.inputLeft,
                    top: 0,
                    width: inputW,
                    height: h,
                    child: inputWidget,
                  ),
                Positioned(
                  left: geom.btnLeft,
                  top: 0,
                  width: btnW,
                  height: h,
                  child: btnWidget,
                ),
              ],
            ),
          );
        },
      );
    });
  }
}

// ============================================================================
// 4) Spring-Animated Blurred Modal Host (Enter + Exit Blur/Scale Motion)
// ============================================================================

class SpringBlurredModal extends StatefulWidget {
  final bool open;
  final VoidCallback onDismiss;
  final SonivaScheme cs;
  final WidgetBuilder builder;

  const SpringBlurredModal({
    super.key,
    required this.open,
    required this.onDismiss,
    required this.cs,
    required this.builder,
  });

  @override
  State<SpringBlurredModal> createState() => _SpringBlurredModalState();
}

typedef _SpringModalShell = SpringBlurredModal;

class _SpringBlurredModalState extends State<SpringBlurredModal>
    with SingleTickerProviderStateMixin {
  late final AnimationController _ctrl = AnimationController.unbounded(
    vsync: this,
    value: widget.open ? 1.0 : 0.0,
  );
  bool _mounted = false;

  @override
  void initState() {
    super.initState();
    _mounted = widget.open;
    if (widget.open) {
      _ctrl.value = 0.0;
      _ctrl.animateWith(
          SpringSimulation(SonivaMotion.spatialDefault, 0.0, 1.0, 0.0));
    }
    _ctrl.addListener(() {
      if (!widget.open && _ctrl.value <= 0.008 && _mounted) {
        setState(() => _mounted = false);
      }
    });
  }

  @override
  void didUpdateWidget(covariant SpringBlurredModal oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (widget.open && !oldWidget.open) {
      setState(() => _mounted = true);
      _ctrl.animateWith(SpringSimulation(
        SonivaMotion.spatialDefault,
        _ctrl.value.clamp(0.0, 1.0),
        1.0,
        _ctrl.velocity,
      ));
    } else if (!widget.open && oldWidget.open) {
      _ctrl.animateWith(SpringSimulation(
        SonivaMotion.spatialFast,
        _ctrl.value.clamp(0.0, 1.0),
        0.0,
        _ctrl.velocity,
      ));
    }
  }

  @override
  void dispose() {
    _ctrl.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    if (!_mounted && !widget.open) return const SizedBox.shrink();
    return AnimatedBuilder(
      animation: _ctrl,
      builder: (ctx, _) {
        final p = _ctrl.value.clamp(0.0, 1.0);
        if (p <= 0.004 && !widget.open) return const SizedBox.shrink();
        final sigma = quantizeBlurSigma(10.5 * p, maxSigma: 10.5);
        final blurOn = MotionBlurConfig.enabledOf(context);
        final cardOpacity = blurOn
            ? (p / 0.72).clamp(0.0, 1.0)
            : Curves.easeInOutCubic.transform(p).clamp(0.0, 1.0);
        final cardScale = 0.90 + 0.10 * p;
        final cardDy = 18.0 * (1.0 - p);

        return IgnorePointer(
          ignoring: !widget.open,
          child: GestureDetector(
            behavior: HitTestBehavior.opaque,
            onTap: widget.onDismiss,
            child: Stack(
              fit: StackFit.expand,
              children: [
                if (sigma > 0.0)
                  ClipRect(
                    child: BackdropFilter(
                      filter: buildSmoothBlurFilter(sigma),
                      child: ColoredBox(
                        color: Colors.black.withValues(alpha: 0.44 * p),
                      ),
                    ),
                  )
                else
                  ColoredBox(
                    color: Colors.black.withValues(alpha: 0.44 * p),
                  ),
                Center(
                  child: Transform.translate(
                    offset: Offset(0, cardDy),
                    child: Transform.scale(
                      scale: cardScale,
                      child: Opacity(
                        opacity: cardOpacity,
                        child: RepaintBoundary(
                          child: GestureDetector(
                            onTap: () {},
                            child: widget.builder(ctx),
                          ),
                        ),
                      ),
                    ),
                  ),
                ),
              ],
            ),
          ),
        );
      },
    );
  }
}

// ============================================================================
// 5) Quick "セットリストに追加" Spring-Animated Blurred Modal
// ============================================================================

class AddToSetlistModalHost extends StatefulWidget {
  final SonivaStore store;
  final SonivaScheme cs;
  final Song? song;

  const AddToSetlistModalHost({
    super.key,
    required this.store,
    required this.cs,
    required this.song,
  });

  @override
  State<AddToSetlistModalHost> createState() => _AddToSetlistModalHostState();
}

class _AddToSetlistModalHostState extends State<AddToSetlistModalHost> {
  Song? _lastSong;

  @override
  void initState() {
    super.initState();
    _lastSong = widget.song;
  }

  @override
  void didUpdateWidget(covariant AddToSetlistModalHost oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (widget.song != null) _lastSong = widget.song;
  }

  @override
  Widget build(BuildContext context) {
    final shown = widget.song ?? _lastSong;
    return _SpringModalShell(
      open: widget.song != null,
      onDismiss: widget.store.closeAddToSetlistModal,
      cs: widget.cs,
      builder: (_) => shown == null
          ? const SizedBox.shrink()
          : AddToSetlistModal(
              store: widget.store,
              cs: widget.cs,
              song: shown,
            ),
    );
  }
}

class AddToSetlistModal extends StatelessWidget {
  final SonivaStore store;
  final SonivaScheme cs;
  final Song song;

  const AddToSetlistModal({
    super.key,
    required this.store,
    required this.cs,
    required this.song,
  });

  @override
  Widget build(BuildContext context) {
    final setlists = store.library.setlists;
    return Container(
      key: const Key('add_to_setlist_modal'),
      width: 430,
      constraints: const BoxConstraints(maxHeight: 520),
      padding: const EdgeInsets.all(20),
      decoration: BoxDecoration(
        color: cs.surface,
        borderRadius: BorderRadius.circular(26),
        boxShadow: [
          BoxShadow(
            color: Colors.black.withValues(alpha: 0.48),
            blurRadius: 34,
            offset: const Offset(0, 14),
          ),
        ],
      ),
      child: Column(
        mainAxisSize: MainAxisSize.min,
        crossAxisAlignment: CrossAxisAlignment.stretch,
        children: [
          Row(
            children: [
              Container(
                width: 34,
                height: 34,
                decoration: BoxDecoration(
                  color: cs.primaryContainer,
                  borderRadius: BorderRadius.circular(11),
                ),
                alignment: Alignment.center,
                child: Icon(Icons.equalizer_rounded,
                    size: 18, color: cs.onPrimaryContainer),
              ),
              const SizedBox(width: 10),
              Expanded(
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Text(
                      'セットリスト (Mix) に追加',
                      style: TextStyle(
                        fontFamily: kFontSans,
                        fontSize: 16,
                        fontWeight: FontWeight.w700,
                        color: cs.onSurface,
                      ),
                    ),
                    Text(
                      '${song.t} — ${song.displayArtist}',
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
              M3IconBtn(
                icon: Icons.close_rounded,
                size: 32,
                iconSize: 18,
                fg: cs.onSurfaceVariant,
                onTap: store.closeAddToSetlistModal,
              ),
            ],
          ),
          const SizedBox(height: 14),
          MorphingCreateBar(
            cs: cs,
            keyPrefix: 'modal_setlist',
            createLabel: '新しいセットリストを作成',
            hintText: 'セットリスト名を入力…',
            onCreate: (name) async {
              final created = await store.createSetlist(name);
              if (created != null) {
                await store.addSongToSetlist(created.id, song);
                store.closeAddToSetlistModal();
              }
            },
          ),
          if (setlists.isNotEmpty) ...[
            const SizedBox(height: 14),
            Flexible(
              child: SmoothDesktopScroll(
                fadeSurface: cs.surface,
                child: AnimatedItemColumn<SetlistItem>(
                  items: setlists,
                  keyOf: (sl) => sl.id,
                  itemBuilder: (_, sl, _) => Padding(
                    padding: const EdgeInsets.only(bottom: 6),
                    child: SpringPress(
                      scaleTo: 0.985,
                      onTap: () async {
                        await store.addSongToSetlist(sl.id, song);
                        store.closeAddToSetlistModal();
                      },
                      child: Container(
                        padding: const EdgeInsets.symmetric(
                            horizontal: 12, vertical: 10),
                        decoration: BoxDecoration(
                          color: cs.surfaceContainer,
                          borderRadius: BorderRadius.circular(15),
                        ),
                        child: Row(
                          children: [
                            if (sl.songs.isNotEmpty &&
                                sl.songs.first.th.isNotEmpty)
                              SonivaArt(
                                url: store.artUrl(sl.songs.first.th, size: 96),
                                headers: store.authHeaders,
                                size: 36,
                                radius: 9,
                                cs: cs,
                              )
                            else
                              Container(
                                width: 36,
                                height: 36,
                                decoration: BoxDecoration(
                                  color: cs.primaryContainer,
                                  borderRadius: BorderRadius.circular(9),
                                ),
                                child: Icon(Icons.queue_music_rounded,
                                    size: 18, color: cs.onPrimaryContainer),
                              ),
                            const SizedBox(width: 10),
                            Expanded(
                              child: Column(
                                crossAxisAlignment: CrossAxisAlignment.start,
                                children: [
                                  Text(
                                    sl.name,
                                    maxLines: 1,
                                    overflow: TextOverflow.ellipsis,
                                    style: TextStyle(
                                      fontFamily: kFontSans,
                                      fontSize: 14,
                                      fontWeight: FontWeight.w600,
                                      color: cs.onSurface,
                                    ),
                                  ),
                                  if (sl.activeMixCount > 0)
                                    Text(
                                      'Mix ${sl.activeMixCount}箇所',
                                      style: TextStyle(
                                        fontFamily: kFontMono,
                                        fontSize: 11,
                                        color: cs.primary,
                                      ),
                                    ),
                                ],
                              ),
                            ),
                            Text(
                              '${sl.count}曲',
                              style: TextStyle(
                                fontFamily: kFontMono,
                                fontSize: 12,
                                color: cs.onSurfaceVariant,
                              ),
                            ),
                          ],
                        ),
                      ),
                    ),
                  ),
                ),
              ),
            ),
          ],
        ],
      ),
    );
  }
}

// ============================================================================
// 6) Quick "プレイリストに追加" Spring-Animated Blurred Modal
// ============================================================================

class AddToPlaylistModalHost extends StatefulWidget {
  final SonivaStore store;
  final SonivaScheme cs;
  final Song? song;

  const AddToPlaylistModalHost({
    super.key,
    required this.store,
    required this.cs,
    required this.song,
  });

  @override
  State<AddToPlaylistModalHost> createState() => _AddToPlaylistModalHostState();
}

class _AddToPlaylistModalHostState extends State<AddToPlaylistModalHost> {
  Song? _lastSong;

  @override
  void initState() {
    super.initState();
    _lastSong = widget.song;
  }

  @override
  void didUpdateWidget(covariant AddToPlaylistModalHost oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (widget.song != null) _lastSong = widget.song;
  }

  @override
  Widget build(BuildContext context) {
    final shown = widget.song ?? _lastSong;
    return _SpringModalShell(
      open: widget.song != null,
      onDismiss: widget.store.closeAddToPlaylistModal,
      cs: widget.cs,
      builder: (_) => shown == null
          ? const SizedBox.shrink()
          : AddToPlaylistModal(
              store: widget.store,
              cs: widget.cs,
              song: shown,
            ),
    );
  }
}

class AddToPlaylistModal extends StatelessWidget {
  final SonivaStore store;
  final SonivaScheme cs;
  final Song song;

  const AddToPlaylistModal({
    super.key,
    required this.store,
    required this.cs,
    required this.song,
  });

  @override
  Widget build(BuildContext context) {
    final loggedIn = store.state.auth.ytmLoggedIn;
    final canAddYtm = !song.isLocal && !song.isSoundCloud;
    final pls = store.editablePlaylists;

    return Container(
      key: const Key('add_to_playlist_modal'),
      width: 430,
      constraints: const BoxConstraints(maxHeight: 520),
      padding: const EdgeInsets.all(20),
      decoration: BoxDecoration(
        color: cs.surface,
        borderRadius: BorderRadius.circular(26),
        boxShadow: [
          BoxShadow(
            color: Colors.black.withValues(alpha: 0.48),
            blurRadius: 34,
            offset: const Offset(0, 14),
          ),
        ],
      ),
      child: Column(
        mainAxisSize: MainAxisSize.min,
        crossAxisAlignment: CrossAxisAlignment.stretch,
        children: [
          Row(
            children: [
              Container(
                width: 34,
                height: 34,
                decoration: BoxDecoration(
                  color: cs.secondaryContainer,
                  borderRadius: BorderRadius.circular(11),
                ),
                alignment: Alignment.center,
                child: Icon(Icons.library_add_rounded,
                    size: 18, color: cs.onSecondaryContainer),
              ),
              const SizedBox(width: 10),
              Expanded(
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Text(
                      'プレイリストに追加',
                      style: TextStyle(
                        fontFamily: kFontSans,
                        fontSize: 16,
                        fontWeight: FontWeight.w700,
                        color: cs.onSurface,
                      ),
                    ),
                    Text(
                      '${song.t} — ${song.displayArtist}',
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
              M3IconBtn(
                icon: Icons.close_rounded,
                size: 32,
                iconSize: 18,
                fg: cs.onSurfaceVariant,
                onTap: store.closeAddToPlaylistModal,
              ),
            ],
          ),
          const SizedBox(height: 14),
          if (!canAddYtm)
            Container(
              padding: const EdgeInsets.all(14),
              decoration: BoxDecoration(
                color: cs.surfaceContainer,
                borderRadius: BorderRadius.circular(16),
              ),
              child: Text(
                'YouTube Music の曲のみプレイリストに追加できます。SoundCloud / ローカル曲はセットリスト (Mix) をご利用ください。',
                style: TextStyle(
                  fontFamily: kFontSans,
                  fontSize: 13,
                  color: cs.onSurfaceVariant,
                ),
              ),
            )
          else if (!loggedIn)
            Column(
              crossAxisAlignment: CrossAxisAlignment.stretch,
              children: [
                Text(
                  'YouTube Music にログインすると、自分のプレイリストへ曲を追加できます。',
                  style: TextStyle(
                    fontFamily: kFontSans,
                    fontSize: 13,
                    color: cs.onSurfaceVariant,
                  ),
                ),
                const SizedBox(height: 12),
                M3PillButton(
                  label: 'Google でログイン',
                  icon: Icons.login_rounded,
                  primary: true,
                  cs: cs,
                  onTap: () {
                    store.closeAddToPlaylistModal();
                    store.openSettingsAccounts();
                  },
                ),
              ],
            )
          else ...[
            MorphingCreateBar(
              cs: cs,
              keyPrefix: 'modal_playlist',
              createLabel: '新しいプレイリストを作成',
              hintText: 'プレイリスト名を入力…',
              onCreate: (name) async {
                final ok = await store.createPlaylistAndAdd(name, song);
                if (ok) store.closeAddToPlaylistModal();
              },
            ),
            const SizedBox(height: 14),
            if (store.editablePlaylistsLoading && pls.isEmpty)
              Padding(
                padding: const EdgeInsets.symmetric(vertical: 28),
                child: Center(
                    child: M3LoadingIndicator(size: 36, contained: true, cs: cs)),
              )
            else if (pls.isEmpty)
              Padding(
                padding: const EdgeInsets.symmetric(vertical: 18),
                child: Text(
                  '編集可能なプレイリストが見つかりませんでした。上から新規作成できます。',
                  textAlign: TextAlign.center,
                  style: TextStyle(
                    fontFamily: kFontSans,
                    fontSize: 13,
                    color: cs.onSurfaceVariant,
                  ),
                ),
              )
            else
              Flexible(
                child: SmoothDesktopScroll(
                  fadeSurface: cs.surface,
                  child: Column(
                    children: [
                      for (final pl in pls)
                        Padding(
                          padding: const EdgeInsets.only(bottom: 6),
                          child: SpringPress(
                            scaleTo: 0.985,
                            onTap: () async {
                              final ok = await store.addSongToPlaylist(
                                  pl.browseId, song);
                              if (ok) store.closeAddToPlaylistModal();
                            },
                            child: Container(
                              padding: const EdgeInsets.symmetric(
                                  horizontal: 12, vertical: 10),
                              decoration: BoxDecoration(
                                color: cs.surfaceContainer,
                                borderRadius: BorderRadius.circular(15),
                              ),
                              child: Row(
                                children: [
                                  SonivaArt(
                                    url: store.artUrl(pl.displayThumb, size: 96),
                                    headers: store.authHeaders,
                                    size: 36,
                                    radius: 9,
                                    cs: cs,
                                  ),
                                  const SizedBox(width: 10),
                                  Expanded(
                                    child: Column(
                                      crossAxisAlignment:
                                          CrossAxisAlignment.start,
                                      children: [
                                        Text(
                                          pl.displayTitle,
                                          maxLines: 1,
                                          overflow: TextOverflow.ellipsis,
                                          style: TextStyle(
                                            fontFamily: kFontSans,
                                            fontSize: 14,
                                            fontWeight: FontWeight.w600,
                                            color: cs.onSurface,
                                          ),
                                        ),
                                        if (pl.displaySubtitle.isNotEmpty)
                                          Text(
                                            pl.displaySubtitle,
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
                                  Icon(Icons.add_rounded,
                                      size: 18, color: cs.primary),
                                ],
                              ),
                            ),
                          ),
                        ),
                    ],
                  ),
                ),
              ),
          ],
        ],
      ),
    );
  }
}
