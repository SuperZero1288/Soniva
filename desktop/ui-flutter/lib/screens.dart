import 'dart:math' as math;
import 'dart:ui';

import 'package:flutter/material.dart';

import 'engine.dart';
import 'models.dart';
import 'motion_kit.dart';

const List<(String, String, int)> kSearchMoods = [
  ('リラックス', 'chill relax', 0xFF4DB6AC),
  ('ワークアウト', 'workout gym energy', 0xFFE57373),
  ('フォーカス', 'focus study lo-fi', 0xFF7986CB),
  ('通勤・ドライブ', 'drive night city pop', 0xFFFFB74D),
  ('J-POP ヒッツ', 'j-pop top hits', 0xFFF06292),
  ('エレクトロニック', 'electronic edm synth', 0xFF64B5F6),
  ('アニメ・ゲーム', 'anime game ost', 0xFFBA68C8),
  ('インディーズ', 'indie rock alternative', 0xFF81C784),
  ('睡眠・アンビエント', 'sleep ambient piano', 0xFF90A4AE),
];

// ============================================================================
// Shared Material 3 Expressive Filter Pill, Song Row & Media Card
// ============================================================================

class FilterPill extends StatefulWidget {
  final String label;
  final bool selected;
  final SonivaScheme cs;
  final bool blur;
  final VoidCallback onTap;

  const FilterPill({
    super.key,
    required this.label,
    required this.selected,
    required this.cs,
    required this.blur,
    required this.onTap,
  });

  @override
  State<FilterPill> createState() => _FilterPillState();
}

class _FilterPillState extends State<FilterPill> {
  bool _hovered = false;

  @override
  Widget build(BuildContext context) {
    final cs = widget.cs;
    final evP = cs.style.ev;
    final selBg = Color.lerp(cs.secondaryContainer, cs.inverseSurface, evP)!;
    final selFg = Color.lerp(cs.onSecondaryContainer, cs.inverseOnSurface, evP)!;
    final bg = widget.selected
        ? selBg
        : _hovered
            ? cs.surfaceHighest
            : cs.surfaceHigh;
    final fg = widget.selected ? selFg : cs.onSurfaceVariant;
    return MouseRegion(
      onEnter: (_) => setState(() => _hovered = true),
      onExit: (_) => setState(() => _hovered = false),
      child: SpringPress(
        scaleTo: 0.94,
        onTap: widget.onTap,
        child: AnimatedContainer(
          duration: const Duration(milliseconds: 180),
          curve: Curves.easeOutCubic,
          padding: const EdgeInsets.symmetric(horizontal: 14, vertical: 7),
          decoration: BoxDecoration(
            color: bg,
            borderRadius: BorderRadius.circular(cs.pillRadius),
          ),
          child: Text(
            widget.label,
            style: TextStyle(
              fontFamily: evP > 0.5 ? kFontMono : kFontSans,
              fontSize: evP > 0.5 ? 12.5 : 13,
              fontWeight: widget.selected ? FontWeight.w600 : FontWeight.w400,
              color: fg,
            ),
          ),
        ),
      ),
    );
  }
}

Widget sourceBadge(Song song, SonivaScheme cs) {
  final kind = song.sourceKind;
  final lbl = song.resolvedListChip;
  final (bg, fg) = switch (kind) {
    TrackSourceKind.soundCloud => (cs.tertiaryContainer, cs.onTertiaryContainer),
    TrackSourceKind.local => (cs.secondaryContainer, cs.onSecondaryContainer),
    TrackSourceKind.yt || TrackSourceKind.ytm =>
      (cs.primaryContainer, cs.onPrimaryContainer),
  };
  return Container(
    padding: const EdgeInsets.symmetric(horizontal: 6.5, vertical: 2),
    decoration: BoxDecoration(
      color: bg.withValues(alpha: 0.85),
      borderRadius: BorderRadius.circular(99),
    ),
    child: Row(
      mainAxisSize: MainAxisSize.min,
      children: [
        Icon(trackSourceIcon(kind), size: 11, color: fg),
        const SizedBox(width: 3),
        Text(
          lbl,
          style: TextStyle(
            fontFamily: cs.style.ev > 0.5 ? kFontMono : kFontSans,
            fontSize: 10,
            fontWeight: FontWeight.w600,
            color: fg,
          ),
        ),
      ],
    ),
  );
}

class SongRowTile extends StatefulWidget {
  final SonivaStore store;
  final Song song;
  final List<Song> queueSongs;
  final int index;
  final String queueTitle;
  final SonivaScheme cs;
  final bool compact;

  const SongRowTile({
    super.key,
    required this.store,
    required this.song,
    required this.queueSongs,
    required this.index,
    required this.queueTitle,
    required this.cs,
    this.compact = false,
  });

  @override
  State<SongRowTile> createState() => _SongRowTileState();
}

class _SongRowTileState extends State<SongRowTile> {
  bool _hovered = false;

  @override
  Widget build(BuildContext context) {
    final cs = widget.cs;
    final evP = cs.style.ev;
    final isCur = widget.store.state.current?.v == widget.song.v;
    final artSz = widget.compact ? 48.0 : 52.0;
    final curBg = Color.lerp(
      cs.primaryContainer.withValues(alpha: cs.dark ? 0.45 : 0.55),
      cs.surfaceHigh,
      evP,
    )!;
    final bg = isCur
        ? curBg
        : _hovered
            ? cs.onSurface.withValues(alpha: 0.06)
            : Colors.transparent;

    return MouseRegion(
      onEnter: (_) => setState(() => _hovered = true),
      onExit: (_) => setState(() => _hovered = false),
      child: Row(
        children: [
          Expanded(
            child: SpringPress(
              scaleTo: 0.985,
              onTap: () => widget.store.playQueue(
                widget.queueSongs,
                widget.index,
                widget.queueTitle,
              ),
              child: AnimatedContainer(
                duration: const Duration(milliseconds: 160),
                padding: EdgeInsets.symmetric(
                  horizontal: 10,
                  vertical: widget.compact ? 7 : 9,
                ),
                decoration: BoxDecoration(
                  color: bg,
                  borderRadius: BorderRadius.circular(
                      (cs.cardRadius * 0.62).clamp(10.0, 16.0)),
                ),
                child: Row(
                  children: [
                    SonivaArt(
                      url: widget.store.artUrl(widget.song.th, size: 160),
                      headers: widget.store.authHeaders,
                      size: artSz,
                      radius: evP > 0.5 ? 8 : 12,
                      cs: cs,
                    ),
                    const SizedBox(width: 12),
                    Expanded(
                      child: Column(
                        crossAxisAlignment: CrossAxisAlignment.start,
                        mainAxisSize: MainAxisSize.min,
                        children: [
                          Row(
                            children: [
                              if (isCur && evP > 0.5) ...[
                                Container(
                                  width: 6,
                                  height: 6,
                                  margin: const EdgeInsets.only(right: 7),
                                  decoration: const BoxDecoration(
                                    color: kNothingRed,
                                    shape: BoxShape.circle,
                                  ),
                                ),
                              ],
                              Expanded(
                                child: Text(
                                  widget.song.t,
                                  maxLines: 1,
                                  overflow: TextOverflow.ellipsis,
                                  style: TextStyle(
                                    fontFamily: kFontSans,
                                    fontSize: widget.compact ? 14 : 15,
                                    fontWeight: FontWeight.w600,
                                    color: isCur ? cs.primary : cs.onSurface,
                                  ),
                                ),
                              ),
                            ],
                          ),
                          const SizedBox(height: 2),
                          Text(
                            widget.song.displayArtist,
                            maxLines: 1,
                            overflow: TextOverflow.ellipsis,
                            style: TextStyle(
                              fontFamily: kFontSans,
                              fontSize: widget.compact ? 12 : 13,
                              color: cs.onSurfaceVariant,
                            ),
                          ),
                        ],
                      ),
                    ),
                    if (widget.store.state.prefs.showSourceChip) ...[
                      const SizedBox(width: 8),
                      sourceBadge(widget.song, cs),
                    ],
                    if (widget.song.d > 0) ...[
                      const SizedBox(width: 10),
                      Text(
                        fmtTimeMs(widget.song.d * 1000),
                        style: TextStyle(
                          fontFamily: kFontMono,
                          fontSize: 12,
                          color: cs.onSurfaceVariant,
                        ),
                      ),
                    ],
                  ],
                ),
              ),
            ),
          ),
          AnimatedOpacity(
            duration: const Duration(milliseconds: 140),
            opacity: _hovered || isCur ? 1.0 : 0.45,
            child: Row(
              mainAxisSize: MainAxisSize.min,
              children: [
                M3IconBtn(
                  icon: Icons.queue_play_next_rounded,
                  size: 32,
                  iconSize: 17,
                  fg: cs.onSurfaceVariant,
                  tooltip: '次に再生',
                  onTap: () => widget.store.postAction(
                    {'cmd': 'queue_next', 'song': widget.song.toJson()},
                    snackOk: '次に再生へ追加しました',
                  ),
                ),
                M3IconBtn(
                  icon: Icons.playlist_add_rounded,
                  size: 32,
                  iconSize: 17,
                  fg: cs.onSurfaceVariant,
                  tooltip: 'キューに追加',
                  onTap: () => widget.store.postAction(
                    {'cmd': 'queue_add', 'song': widget.song.toJson()},
                    snackOk: 'キューの末尾に追加しました',
                  ),
                ),
              ],
            ),
          ),
        ],
      ),
    );
  }
}

/// Interactive vertical row for non-song search/browse items (Artist with circular avatar, Album, Playlist).
class MediaRowTile extends StatefulWidget {
  final SonivaStore store;
  final MediaItem item;
  final SonivaScheme cs;

  const MediaRowTile({
    super.key,
    required this.store,
    required this.item,
    required this.cs,
  });

  @override
  State<MediaRowTile> createState() => _MediaRowTileState();
}

class _MediaRowTileState extends State<MediaRowTile> {
  bool _hovered = false;

  @override
  Widget build(BuildContext context) {
    final isArtist = widget.item.kind == 'artist';
    final cs = widget.cs;
    final sub = widget.item.displaySubtitle.isNotEmpty
        ? widget.item.displaySubtitle
        : (isArtist
            ? 'アーティスト'
            : widget.item.kind == 'album'
                ? 'アルバム'
                : 'プレイリスト');

    return MouseRegion(
      cursor: widget.item.browseId.isNotEmpty
          ? SystemMouseCursors.click
          : SystemMouseCursors.basic,
      onEnter: (_) => setState(() => _hovered = true),
      onExit: (_) => setState(() => _hovered = false),
      child: SpringPress(
        scaleTo: 0.985,
        onTap: widget.item.browseId.isNotEmpty
            ? () => widget.store
                .openBrowse(widget.item.browseId, params: widget.item.params)
            : null,
        child: AnimatedContainer(
          duration: const Duration(milliseconds: 160),
          curve: Curves.easeOutCubic,
          padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 8),
          decoration: BoxDecoration(
            color: _hovered
                ? cs.onSurface.withValues(alpha: 0.06)
                : Colors.transparent,
            borderRadius: BorderRadius.circular(18),
          ),
          child: Row(
            children: [
              SonivaArt(
                url: widget.store.artUrl(widget.item.displayThumb, size: 140),
                headers: widget.store.authHeaders,
                size: 52,
                radius: isArtist ? 26 : 12,
                cs: cs,
              ),
              const SizedBox(width: 12),
              Expanded(
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Text(
                      widget.item.displayTitle,
                      maxLines: 1,
                      overflow: TextOverflow.ellipsis,
                      style: TextStyle(
                        fontFamily: kFontSans,
                        fontSize: 15,
                        fontWeight: FontWeight.w600,
                        color: cs.onSurface,
                      ),
                    ),
                    const SizedBox(height: 2),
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
              if (widget.item.browseId.isNotEmpty)
                Icon(
                  Icons.chevron_right_rounded,
                  size: 20,
                  color: cs.onSurfaceVariant.withValues(alpha: 0.72),
                ),
            ],
          ),
        ),
      ),
    );
  }
}

class MediaCardTile extends StatefulWidget {
  final SonivaStore store;
  final MediaItem item;
  final List<Song> shelfSongs;
  final String shelfTitle;
  final SonivaScheme cs;

  const MediaCardTile({
    super.key,
    required this.store,
    required this.item,
    required this.shelfSongs,
    required this.shelfTitle,
    required this.cs,
  });

  @override
  State<MediaCardTile> createState() => _MediaCardTileState();
}

class _MediaCardTileState extends State<MediaCardTile> {
  bool _hovered = false;

  @override
  Widget build(BuildContext context) {
    final isArtist = widget.item.kind == 'artist';
    const cardW = 186.0;
    final cs = widget.cs;

    void onTap() {
      final song = widget.item.asSong;
      if (song != null) {
        final idx = widget.shelfSongs.indexWhere((s) => s.v == song.v);
        if (idx >= 0) {
          widget.store.playQueue(widget.shelfSongs, idx, widget.shelfTitle);
        } else {
          widget.store.postAction(
              {'cmd': 'play_radio', 'song': song.toJson(), 'title': song.t});
        }
      } else if (widget.item.browseId.isNotEmpty) {
        widget.store
            .openBrowse(widget.item.browseId, params: widget.item.params);
      }
    }

    return MouseRegion(
      onEnter: (_) => setState(() => _hovered = true),
      onExit: (_) => setState(() => _hovered = false),
      child: SpringPress(
        scaleTo: 0.95,
        onTap: onTap,
        child: AnimatedContainer(
          duration: const Duration(milliseconds: 180),
          curve: Curves.easeOutCubic,
          padding: const EdgeInsets.all(8),
          decoration: BoxDecoration(
            color:
                _hovered ? cs.onSurface.withValues(alpha: 0.06) : Colors.transparent,
            borderRadius: BorderRadius.circular(24),
          ),
          child: SizedBox(
            width: cardW,
            child: Column(
              crossAxisAlignment:
                  isArtist ? CrossAxisAlignment.center : CrossAxisAlignment.start,
              mainAxisSize: MainAxisSize.min,
              children: [
                AnimatedScale(
                  duration: const Duration(milliseconds: 220),
                  curve: Curves.easeOutCubic,
                  scale: _hovered ? 1.025 : 1.0,
                  child: SonivaArt(
                    url: widget.store.artUrl(widget.item.displayThumb, size: 260),
                    headers: widget.store.authHeaders,
                    size: cardW,
                    radius: isArtist ? cardW * 0.5 : 20,
                    cs: cs,
                  ),
                ),
                const SizedBox(height: 9),
                Text(
                  widget.item.displayTitle,
                  maxLines: 1,
                  overflow: TextOverflow.ellipsis,
                  style: TextStyle(
                    fontFamily: kFontSans,
                    fontSize: 14,
                    fontWeight: FontWeight.w600,
                    color: cs.onSurface,
                  ),
                ),
                if (widget.item.displaySubtitle.isNotEmpty) ...[
                  const SizedBox(height: 2),
                  Text(
                    widget.item.displaySubtitle,
                    maxLines: 1,
                    overflow: TextOverflow.ellipsis,
                    style: TextStyle(
                      fontFamily: kFontSans,
                      fontSize: 12,
                      color: cs.onSurfaceVariant,
                    ),
                  ),
                ],
              ],
            ),
          ),
        ),
      ),
    );
  }
}

/// Pure shelf-row pairing helper (unit-tested):
/// Pairs an adjacent Song Mix / Trending Tracks list shelf (`flex: 62`, larger) side-by-side
/// with a Carousel / Trending Playlists shelf (`flex: 38`), for BOTH YouTube Music and SoundCloud!
class HomeShelfRow {
  final int primaryIdx;
  final Shelf primaryShelf;
  final int? secondaryIdx;
  final Shelf? secondaryShelf;

  const HomeShelfRow({
    required this.primaryIdx,
    required this.primaryShelf,
    this.secondaryIdx,
    this.secondaryShelf,
  });

  bool get isPaired => secondaryIdx != null && secondaryShelf != null;
}

bool _isSongListShelf(Shelf s) =>
    (s.isSongList || s.listStyle) && s.items.any((e) => e.asSong != null);

List<HomeShelfRow> pairHomeShelves(List<Shelf> shelves) {
  final nonEmpty = <(int, Shelf)>[
    for (int i = 0; i < shelves.length; i++)
      if (shelves[i].items.isNotEmpty) (i, shelves[i]),
  ];
  final out = <HomeShelfRow>[];
  int i = 0;
  while (i < nonEmpty.length) {
    final (idxA, shA) = nonEmpty[i];
    if (i + 1 < nonEmpty.length) {
      final (idxB, shB) = nonEmpty[i + 1];
      final aIsMix = _isSongListShelf(shA);
      final bIsMix = _isSongListShelf(shB);
      if (aIsMix != bIsMix) {
        // Always place the Song Mix / Track List shelf on the larger left slot (62%)
        // and the Carousel / Trending shelf right next to it (38%)!
        out.add(HomeShelfRow(
          primaryIdx: aIsMix ? idxA : idxB,
          primaryShelf: aIsMix ? shA : shB,
          secondaryIdx: aIsMix ? idxB : idxA,
          secondaryShelf: aIsMix ? shB : shA,
        ));
        i += 2;
        continue;
      }
    }
    out.add(HomeShelfRow(primaryIdx: idxA, primaryShelf: shA));
    i += 1;
  }
  return out;
}

// ============================================================================
// 1) Home Screen
// ============================================================================

class HomeScreen extends StatelessWidget {
  final SonivaStore store;
  final SonivaScheme cs;
  final GlobalKey? outputBtnKey;
  final bool outputBtnHidden;
  final VoidCallback? onOpenOutput;

  const HomeScreen({
    super.key,
    required this.store,
    required this.cs,
    this.outputBtnKey,
    this.outputBtnHidden = false,
    this.onOpenOutput,
  });

  @override
  Widget build(BuildContext context) {
    final prefs = store.state.prefs;
    final auth = store.state.auth;
    final greeting = auth.ytmLoggedIn && auth.ytmName.isNotEmpty
        ? 'おかえりなさい、${auth.ytmName}'
        : 'こんにちは';
    final rows = pairHomeShelves(store.home.shelves);

    return SmoothDesktopScroll(
      fadeSurface: cs.surface,
      fadeStart: 22,
      fadeEnd: 64,
      padding: const EdgeInsets.fromLTRB(28, 12, 28, 114),
      child: LayoutBuilder(
        builder: (_, box) {
          final wide = box.maxWidth >= 1020;
          return Column(
            crossAxisAlignment: CrossAxisAlignment.stretch,
            children: [
              Row(
                children: [
                  Column(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      Text(
                        greeting,
                        style: TextStyle(
                          fontFamily: kFontSans,
                          fontSize: 13.5,
                          color: cs.onSurfaceVariant,
                        ),
                      ),
                      const SizedBox(height: 2),
                      Text(
                        'Soniva',
                        style: TextStyle(
                          fontFamily: kFontSans,
                          fontSize: 32,
                          fontWeight: FontWeight.w600,
                          color: cs.onSurface,
                        ),
                      ),
                    ],
                  ),
                  const Spacer(),
                  if (onOpenOutput != null) ...[
                    Opacity(
                      opacity: outputBtnHidden ? 0.0 : 1.0,
                      child: KeyedSubtree(
                        key: outputBtnKey,
                        child: M3IconBtn(
                          key: const Key('home_output_device_btn'),
                          icon: Icons.speaker_rounded,
                          size: 42,
                          iconSize: 20,
                          bg: store.state.outputName.isNotEmpty
                              ? cs.primaryContainer
                              : cs.surfaceHigh,
                          fg: store.state.outputName.isNotEmpty
                              ? cs.onPrimaryContainer
                              : cs.onSurface,
                          tooltip: store.state.outputName.isNotEmpty
                              ? '出力デバイス: ${store.state.outputName}'
                              : '出力デバイス',
                          onTap: onOpenOutput,
                        ),
                      ),
                    ),
                    const SizedBox(width: 8),
                  ],
                  M3IconBtn(
                    icon: Icons.refresh_rounded,
                    size: 42,
                    iconSize: 21,
                    bg: cs.surfaceHigh,
                    fg: cs.onSurface,
                    tooltip: 'ホームを更新',
                    onTap: () => store.refreshHome(),
                  ),
                ],
              ),
              const SizedBox(height: 16),

              // Mood Chips
              if (store.home.chips.isNotEmpty) ...[
                SizedBox(
                  width: double.infinity,
                  child: SmoothDesktopScroll(
                    axis: Axis.horizontal,
                    fadeSurface: cs.surface,
                    fadeStart: 16,
                    fadeEnd: 22,
                    child: Row(
                      children: [
                        for (final c in store.home.chips) ...[
                          FilterPill(
                            label: c.title,
                            selected: store.activeMood == c.params,
                            cs: cs,
                            blur: prefs.blur,
                            onTap: () => store.selectMood(
                              store.activeMood == c.params ? null : c.params,
                            ),
                          ),
                          const SizedBox(width: 8),
                        ],
                      ],
                    ),
                  ),
                ),
                const SizedBox(height: 18),
              ],

              if (store.homeLoading &&
                  store.home.speedDial.isEmpty &&
                  store.home.shelves.isEmpty)
                SizedBox(
                  height: math.max(
                    260.0,
                    MediaQuery.sizeOf(context).height - 290.0,
                  ),
                  child: Center(
                    child: M3LoadingIndicator(
                      size: 56,
                      contained: true,
                      cs: cs,
                    ),
                  ),
                ),

              // Speed Dial Card (1–4 dynamic rows expanding smoothly + 5-pip Dice)
              if (store.home.speedDial.isNotEmpty) ...[
                _SpeedDialCard(store: store, cs: cs),
                const SizedBox(height: 22),
              ],

              // Shelves (edge-to-edge backgrounds + Mix/Trending side-by-side paired bento w/ smooth resize morph!)
              for (final row in rows) ...[
                if (row.isPaired)
                  AnimatedSplitPair(
                    maxWidth: box.maxWidth,
                    sideBySide: wide,
                    leftFraction: 0.62,
                    gap: 18.0,
                    sideHeight: 404.0,
                    stackedTopHeight: 404.0,
                    stackedBottomHeight: 332.0,
                    first: _HomeShelfSection(
                      store: store,
                      shelfIdx: row.primaryIdx,
                      shelf: row.primaryShelf,
                      cs: cs,
                      fixedBoxHeight: 404.0,
                    ),
                    second: _HomeShelfSection(
                      store: store,
                      shelfIdx: row.secondaryIdx!,
                      shelf: row.secondaryShelf!,
                      cs: cs,
                      fixedBoxHeight: wide ? 404.0 : 332.0,
                    ),
                  )
                else
                  _HomeShelfSection(
                    store: store,
                    shelfIdx: row.primaryIdx,
                    shelf: row.primaryShelf,
                    cs: cs,
                  ),
                const SizedBox(height: 22),
              ],
            ],
          );
        },
      ),
    );
  }
}

class _SpeedDialCard extends StatelessWidget {
  final SonivaStore store;
  final SonivaScheme cs;

  const _SpeedDialCard({required this.store, required this.cs});

  @override
  Widget build(BuildContext context) {
    final prefs = store.state.prefs;
    final rowsCnt = prefs.speedDialRows.clamp(1, 4);
    final tileSz = switch (rowsCnt) { 1 => 154.0, 2 => 126.0, 3 => 108.0, _ => 96.0 };
    final mask = prefs.speedDialMask;
    final cardBg =
        cs.homeCategoryFill(prefs.homeCategoryBg, fallbackToContainer: true);

    void toggleBit(int bit) {
      final next = mask ^ bit;
      store.setPref('speed_dial_mask', next == 0 ? bit : next);
    }

    final sd = store.home.speedDial;
    final totalSlots = sd.length + 1;
    final colCount = (totalSlots + rowsCnt - 1) ~/ rowsCnt;

    return AnimatedContainer(
      duration: const Duration(milliseconds: 260),
      curve: SonivaMotion.sharpEnter,
      width: double.infinity,
      padding: const EdgeInsets.all(20),
      decoration: BoxDecoration(
        color: cardBg,
        borderRadius: BorderRadius.circular(cs.cardRadius),
      ),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Row(
            children: [
              Text(
                'スピードダイヤル',
                style: TextStyle(
                  fontFamily: kFontSans,
                  fontSize: 18,
                  fontWeight: FontWeight.w600,
                  color: cs.onSurface,
                ),
              ),
              const Spacer(),
              FilterPill(
                label: 'YT(M)',
                selected: (mask & 1) != 0,
                cs: cs,
                blur: prefs.blur,
                onTap: () => toggleBit(1),
              ),
              const SizedBox(width: 6),
              FilterPill(
                label: 'SC',
                selected: (mask & 2) != 0,
                cs: cs,
                blur: prefs.blur,
                onTap: () => toggleBit(2),
              ),
              if (prefs.localMediaEnabled) ...[
                const SizedBox(width: 6),
                FilterPill(
                  label: 'ローカル',
                  selected: (mask & 4) != 0,
                  cs: cs,
                  blur: prefs.blur,
                  onTap: () => toggleBit(4),
                ),
              ],
            ],
          ),
          const SizedBox(height: 14),
          SmoothDesktopScroll(
            axis: Axis.horizontal,
            fadeSurface: cardBg,
            fadeStart: 14,
            fadeEnd: 22,
            child: Row(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                for (int c = 0; c < colCount; c++) ...[
                  if (c > 0) const SizedBox(width: 10),
                  Column(
                    children: [
                      for (int r = 0; r < rowsCnt; r++) ...[
                        if (r > 0) const SizedBox(height: 10),
                        _buildSlot(c * rowsCnt + r, sd, tileSz, rowsCnt),
                      ],
                    ],
                  ),
                ],
              ],
            ),
          ),
        ],
      ),
    );
  }

  Widget _buildSlot(int idx, List<Song> sd, double tileSz, int rowsCnt) {
    if (idx < sd.length) {
      final song = sd[idx];
      return SpringPress(
        scaleTo: 0.93,
        onTap: () => store.playQueue(sd, idx, 'スピードダイヤル'),
        child: SizedBox(
          width: tileSz,
          height: tileSz,
          child: Stack(
            fit: StackFit.expand,
            children: [
              SonivaArt(
                url: store.artUrl(song.th, size: 220),
                headers: store.authHeaders,
                size: tileSz,
                radius: 14,
                cs: cs,
              ),
              DecoratedBox(
                decoration: BoxDecoration(
                  borderRadius: BorderRadius.circular(14),
                  gradient: const LinearGradient(
                    begin: Alignment.topCenter,
                    end: Alignment.bottomCenter,
                    stops: [0.38, 1.0],
                    colors: [Colors.transparent, Color(0xC8000000)],
                  ),
                ),
              ),
              Align(
                alignment: Alignment.bottomLeft,
                child: Padding(
                  padding: const EdgeInsets.fromLTRB(8, 0, 8, 7),
                  child: Text(
                    song.t,
                    maxLines: 1,
                    overflow: TextOverflow.ellipsis,
                    style: TextStyle(
                      fontFamily: kFontSans,
                      fontSize: rowsCnt >= 4 ? 11.5 : 12.5,
                      fontWeight: FontWeight.w600,
                      color: Colors.white,
                    ),
                  ),
                ),
              ),
            ],
          ),
        ),
      );
    }
    if (idx == sd.length) {
      return SpringPress(
        scaleTo: 0.90,
        onTap: () {
          if (sd.isEmpty) return;
          final rIdx = math.Random().nextInt(sd.length);
          store.playQueue(sd, rIdx, 'スピードダイヤル');
        },
        child: SpeedDialDice(
          bg: cs.primaryContainer,
          pip: cs.onPrimaryContainer,
          size: tileSz,
        ),
      );
    }
    return SizedBox(width: tileSz, height: tileSz);
  }
}

class _HomeShelfSection extends StatelessWidget {
  final SonivaStore store;
  final int shelfIdx;
  final Shelf shelf;
  final SonivaScheme cs;
  final double? fixedBoxHeight;

  const _HomeShelfSection({
    required this.store,
    required this.shelfIdx,
    required this.shelf,
    required this.cs,
    this.fixedBoxHeight,
  });

  @override
  Widget build(BuildContext context) {
    final season = detectSeasonVisual(shelf.title, cs.dark);
    final bgMode = store.state.prefs.homeCategoryBg;
    final shelfBg = season != null ? season.bgStart : cs.homeCategoryFill(bgMode);
    final useBox = season != null || bgMode != 0;
    final shelfSongs = shelf.items
        .map((e) => e.asSong)
        .whereType<Song>()
        .toList();

    Widget titleBlock = Column(
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        if (shelf.strapline.isNotEmpty)
          Text(
            shelf.strapline,
            style: TextStyle(
              fontFamily: kFontSans,
              fontSize: 11.5,
              fontWeight: FontWeight.w600,
              color: season?.accent ?? cs.primary,
            ),
          ),
        Row(
          mainAxisSize: MainAxisSize.min,
          children: [
            Flexible(
              child: Text(
                shelf.title,
                maxLines: 1,
                overflow: TextOverflow.ellipsis,
                style: TextStyle(
                  fontFamily: kFontSans,
                  fontSize: 20,
                  fontWeight: FontWeight.w600,
                  color: cs.onSurface,
                ),
              ),
            ),
            if (season != null) ...[
              const SizedBox(width: 10),
              Container(
                padding: const EdgeInsets.symmetric(horizontal: 9, vertical: 3),
                decoration: BoxDecoration(
                  color: season.accent.withValues(alpha: 0.16),
                  borderRadius: BorderRadius.circular(99),
                ),
                child: Text(
                  season.tag,
                  style: TextStyle(
                    fontFamily: kFontMono,
                    fontSize: 10,
                    color: season.accent,
                  ),
                ),
              ),
            ],
          ],
        ),
      ],
    );

    Widget body;
    if ((shelf.isSongList || shelf.listStyle) && shelfSongs.isNotEmpty) {
      body = _MixHorizontalPager(
        store: store,
        shelfIdx: shelfIdx,
        shelfTitle: shelf.title,
        songs: shelfSongs,
        titleBlock: titleBlock,
        cs: cs,
      );
    } else {
      final carousel = SizedBox(
        width: double.infinity,
        child: SmoothDesktopScroll(
          axis: Axis.horizontal,
          fadeSurface: shelfBg,
          fadeStart: 16,
          fadeEnd: 24,
          child: Row(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              for (final it in shelf.items) ...[
                MediaCardTile(
                  store: store,
                  item: it,
                  shelfSongs: shelfSongs,
                  shelfTitle: shelf.title,
                  cs: cs,
                ),
                const SizedBox(width: 6),
              ],
            ],
          ),
        ),
      );

      body = Column(
        crossAxisAlignment: CrossAxisAlignment.stretch,
        children: [
          titleBlock,
          const SizedBox(height: 12),
          if (fixedBoxHeight != null)
            Expanded(child: Align(alignment: Alignment.centerLeft, child: carousel))
          else
            carousel,
        ],
      );
    }

    if (!useBox) {
      return SizedBox(
        width: double.infinity,
        height: fixedBoxHeight,
        child: body,
      );
    }
    return Container(
      width: double.infinity,
      height: fixedBoxHeight,
      padding: const EdgeInsets.all(20),
      decoration: BoxDecoration(
        color: season == null ? shelfBg : null,
        gradient: season != null
            ? LinearGradient(
                begin: Alignment.topLeft,
                end: Alignment.bottomRight,
                colors: [season.bgStart, season.bgEnd],
              )
            : null,
        borderRadius: BorderRadius.circular(cs.cardRadius),
      ),
      child: body,
    );
  }
}

/// True full-slide horizontal `PageView` pager for Song Mix / SoundCloud Trends lists:
/// ZERO fade-out — pages slide physically edge-to-edge all the way off screen!
class _MixHorizontalPager extends StatefulWidget {
  final SonivaStore store;
  final int shelfIdx;
  final String shelfTitle;
  final List<Song> songs;
  final Widget titleBlock;
  final SonivaScheme cs;

  const _MixHorizontalPager({
    required this.store,
    required this.shelfIdx,
    required this.shelfTitle,
    required this.songs,
    required this.titleBlock,
    required this.cs,
  });

  @override
  State<_MixHorizontalPager> createState() => _MixHorizontalPagerState();
}

class _MixHorizontalPagerState extends State<_MixHorizontalPager> {
  late final PageController _pageCtrl = PageController(
    initialPage: widget.store.mixPages[widget.shelfIdx] ?? 0,
  );
  int _curPage = 0;

  @override
  void initState() {
    super.initState();
    _curPage = widget.store.mixPages[widget.shelfIdx] ?? 0;
  }

  @override
  void dispose() {
    _pageCtrl.dispose();
    super.dispose();
  }

  void _goToPage(int target, int totalPages) {
    final next = target.clamp(0, totalPages - 1);
    if (_pageCtrl.hasClients) {
      _pageCtrl.animateToPage(
        next,
        duration: const Duration(milliseconds: 340),
        curve: SonivaMotion.sharpEnter,
      );
    }
    setState(() => _curPage = next);
    widget.store.setMixPage(widget.shelfIdx, next);
  }

  @override
  Widget build(BuildContext context) {
    final cs = widget.cs;
    return LayoutBuilder(builder: (_, box) {
      final cols = box.maxWidth >= 980 ? 3 : box.maxWidth >= 580 ? 2 : 1;
      const rowsPerCol = 4;
      final perPage = cols * rowsPerCol;
      final totalPages =
          math.max(1, (widget.songs.length + perPage - 1) ~/ perPage);
      final activePage = _curPage.clamp(0, totalPages - 1);

      return Column(
        crossAxisAlignment: CrossAxisAlignment.stretch,
        children: [
          Row(
            children: [
              Expanded(child: widget.titleBlock),
              if (totalPages > 1) ...[
                M3IconBtn(
                  icon: Icons.chevron_left_rounded,
                  size: 34,
                  iconSize: 20,
                  bg: cs.surfaceHigh,
                  fg: activePage > 0
                      ? cs.onSurface
                      : cs.onSurfaceVariant.withValues(alpha: 0.4),
                  onTap: () => _goToPage(
                    (activePage - 1 + totalPages) % totalPages,
                    totalPages,
                  ),
                ),
                const SizedBox(width: 6),
                M3IconBtn(
                  icon: Icons.chevron_right_rounded,
                  size: 34,
                  iconSize: 20,
                  bg: cs.surfaceHigh,
                  fg: activePage < totalPages - 1
                      ? cs.onSurface
                      : cs.onSurfaceVariant.withValues(alpha: 0.4),
                  onTap: () => _goToPage(
                    (activePage + 1) % totalPages,
                    totalPages,
                  ),
                ),
              ],
            ],
          ),
          const SizedBox(height: 12),
          SizedBox(
            height: 280,
            child: PageView.builder(
              controller: _pageCtrl,
              itemCount: totalPages,
              physics: const BouncingScrollPhysics(),
              onPageChanged: (p) {
                setState(() => _curPage = p);
                widget.store.setMixPage(widget.shelfIdx, p);
              },
              itemBuilder: (_, pageIdx) {
                final start = pageIdx * perPage;
                final end = math.min(start + perPage, widget.songs.length);
                return Row(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    for (int c = 0; c < cols; c++) ...[
                      if (c > 0) const SizedBox(width: 12),
                      Expanded(
                        child: Column(
                          children: [
                            for (int r = 0; r < rowsPerCol; r++)
                              if (start + c * rowsPerCol + r < end)
                                Padding(
                                  padding: const EdgeInsets.only(bottom: 4),
                                  child: SongRowTile(
                                    store: widget.store,
                                    song: widget.songs[start + c * rowsPerCol + r],
                                    queueSongs: widget.songs,
                                    index: start + c * rowsPerCol + r,
                                    queueTitle: widget.shelfTitle,
                                    cs: cs,
                                    compact: true,
                                  ),
                                ),
                          ],
                        ),
                      ),
                    ],
                  ],
                );
              },
            ),
          ),
          if (totalPages > 1) ...[
            const SizedBox(height: 8),
            Row(
              mainAxisAlignment: MainAxisAlignment.center,
              children: [
                for (int p = 0; p < totalPages; p++)
                  GestureDetector(
                    onTap: () => _goToPage(p, totalPages),
                    child: AnimatedContainer(
                      duration: const Duration(milliseconds: 240),
                      curve: SonivaMotion.sharpEnter,
                      margin: const EdgeInsets.symmetric(horizontal: 3),
                      width: p == activePage ? 22 : 7,
                      height: 7,
                      decoration: BoxDecoration(
                        color: p == activePage
                            ? cs.primary
                            : cs.onSurfaceVariant.withValues(alpha: 0.34),
                        borderRadius: BorderRadius.circular(4),
                      ),
                    ),
                  ),
              ],
            ),
          ],
        ],
      );
    });
  }
}

// ============================================================================
// 2) Browse Screen (Blurred 290px Hero + Songs + Related Shelves)
// ============================================================================

class BrowseScreen extends StatelessWidget {
  final SonivaStore store;
  final SonivaScheme cs;

  const BrowseScreen({super.key, required this.store, required this.cs});

  @override
  Widget build(BuildContext context) {
    final b = store.browse;
    if (b == null) return const SizedBox.shrink();

    final heroUrl = store.artUrl(b.thumb, size: 420);

    return SmoothDesktopScroll(
      fadeSurface: cs.surface,
      fadeStart: 18,
      fadeEnd: 60,
      padding: const EdgeInsets.only(bottom: 108),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          SizedBox(
            height: 290,
            width: double.infinity,
            child: Stack(
              fit: StackFit.expand,
              children: [
                if (heroUrl.isNotEmpty)
                  RepaintBoundary(
                    child: ClipRect(
                      child: ImageFiltered(
                        imageFilter: ImageFilter.blur(sigmaX: 14, sigmaY: 14),
                        child: Image.network(
                          heroUrl,
                          headers: store.authHeaders,
                          cacheWidth: 160,
                          filterQuality: FilterQuality.medium,
                          fit: BoxFit.cover,
                          errorBuilder: (_, _, _) => const SizedBox.shrink(),
                        ),
                      ),
                    ),
                  )
                else
                  ColoredBox(
                    color: Color.lerp(cs.surface, cs.primaryContainer, 0.28)!,
                  ),
                DecoratedBox(
                  decoration: BoxDecoration(
                    gradient: LinearGradient(
                      begin: Alignment.topCenter,
                      end: Alignment.bottomCenter,
                      stops: const [0.0, 0.65, 1.0],
                      colors: [
                        cs.surface.withValues(alpha: 0.28),
                        cs.surface.withValues(alpha: 0.78),
                        cs.surface,
                      ],
                    ),
                  ),
                ),
                Padding(
                  padding: const EdgeInsets.fromLTRB(28, 12, 28, 20),
                  child: Column(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      M3IconBtn(
                        icon: Icons.arrow_back_rounded,
                        bg: cs.surfaceHigh.withValues(alpha: 0.85),
                        fg: cs.onSurface,
                        onTap: store.closeBrowse,
                      ),
                      const Spacer(),
                      Row(
                        crossAxisAlignment: CrossAxisAlignment.end,
                        children: [
                          SonivaArt(
                            url: heroUrl,
                            headers: store.authHeaders,
                            size: 168,
                            radius: b.isArtist ? 84 : 24,
                            cs: cs,
                          ),
                          const SizedBox(width: 22),
                          Expanded(
                            child: Column(
                              crossAxisAlignment: CrossAxisAlignment.start,
                              children: [
                                Text(
                                  b.title,
                                  maxLines: 2,
                                  overflow: TextOverflow.ellipsis,
                                  style: TextStyle(
                                    fontFamily: kFontSans,
                                    fontSize: 28,
                                    fontWeight: FontWeight.w600,
                                    color: cs.onSurface,
                                  ),
                                ),
                                if (b.subtitle.isNotEmpty) ...[
                                  const SizedBox(height: 4),
                                  Text(
                                    b.subtitle,
                                    style: TextStyle(
                                      fontFamily: kFontSans,
                                      fontSize: 14,
                                      color: cs.onSurfaceVariant,
                                    ),
                                  ),
                                ],
                                if (b.secondSubtitle.isNotEmpty) ...[
                                  const SizedBox(height: 2),
                                  Text(
                                    b.secondSubtitle,
                                    style: TextStyle(
                                      fontFamily: kFontSans,
                                      fontSize: 12.5,
                                      color: cs.onSurfaceVariant,
                                    ),
                                  ),
                                ],
                                if (b.songs.isNotEmpty) ...[
                                  const SizedBox(height: 12),
                                  Row(
                                    children: [
                                      M3PillButton(
                                        label: '再生',
                                        icon: Icons.play_arrow_rounded,
                                        primary: true,
                                        cs: cs,
                                        onTap: () => store.playQueue(
                                            b.songs, 0, b.title),
                                      ),
                                      const SizedBox(width: 10),
                                      M3PillButton(
                                        label: 'シャッフル',
                                        icon: Icons.shuffle_rounded,
                                        tonal: true,
                                        cs: cs,
                                        onTap: () => store.playQueueShuffled(
                                            b.songs, b.title),
                                      ),
                                    ],
                                  ),
                                ],
                              ],
                            ),
                          ),
                        ],
                      ),
                    ],
                  ),
                ),
              ],
            ),
          ),
          Padding(
            padding: const EdgeInsets.symmetric(horizontal: 28),
            child: store.browseLoading && b.songs.isEmpty && b.shelves.isEmpty
                ? SizedBox(
                    height: 220,
                    child: Center(
                      child: M3LoadingIndicator(
                        size: 52,
                        contained: true,
                        cs: cs,
                      ),
                    ),
                  )
                : Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                if (b.description.isNotEmpty) ...[
                  Container(
                    width: double.infinity,
                    padding: const EdgeInsets.all(16),
                    decoration: BoxDecoration(
                      color: cs.surfaceContainer,
                      borderRadius: BorderRadius.circular(20),
                    ),
                    child: Text(
                      b.description,
                      style: TextStyle(
                        fontFamily: kFontSans,
                        fontSize: 13,
                        color: cs.onSurfaceVariant,
                      ),
                    ),
                  ),
                  const SizedBox(height: 14),
                ],
                for (int i = 0; i < b.songs.length; i++)
                  Padding(
                    padding: const EdgeInsets.only(bottom: 4),
                    child: SongRowTile(
                      store: store,
                      song: b.songs[i],
                      queueSongs: b.songs,
                      index: i,
                      queueTitle: b.title,
                      cs: cs,
                    ),
                  ),
                for (final sh in b.shelves)
                  if (sh.items.isNotEmpty) ...[
                    const SizedBox(height: 18),
                    Text(
                      sh.title,
                      style: TextStyle(
                        fontFamily: kFontSans,
                        fontSize: 19,
                        fontWeight: FontWeight.w600,
                        color: cs.onSurface,
                      ),
                    ),
                    const SizedBox(height: 10),
                    if (sh.isSongList || sh.listStyle)
                      for (final it in sh.items)
                        Padding(
                          padding: const EdgeInsets.only(bottom: 4),
                          child: it.asSong != null
                              ? SongRowTile(
                                  store: store,
                                  song: it.asSong!,
                                  queueSongs: sh.items
                                      .map((e) => e.asSong)
                                      .whereType<Song>()
                                      .toList(),
                                  index: sh.items
                                      .map((e) => e.asSong)
                                      .whereType<Song>()
                                      .toList()
                                      .indexWhere((s) => s.v == it.asSong!.v)
                                      .clamp(0, 9999),
                                  queueTitle: sh.title,
                                  cs: cs,
                                )
                              : MediaRowTile(store: store, item: it, cs: cs),
                        )
                    else
                      SmoothDesktopScroll(
                        axis: Axis.horizontal,
                        fadeSurface: cs.surface,
                        child: Row(
                          children: [
                            for (final it in sh.items) ...[
                              MediaCardTile(
                                store: store,
                                item: it,
                                shelfSongs: sh.items
                                    .map((e) => e.asSong)
                                    .whereType<Song>()
                                    .toList(),
                                shelfTitle: sh.title,
                                cs: cs,
                              ),
                              const SizedBox(width: 6),
                            ],
                          ],
                        ),
                      ),
                  ],
              ],
            ),
          ),
        ],
      ),
    );
  }
}

// ============================================================================
// 3) Search Screen
// ============================================================================

class SearchScreen extends StatefulWidget {
  final SonivaStore store;
  final SonivaScheme cs;

  const SearchScreen({super.key, required this.store, required this.cs});

  @override
  State<SearchScreen> createState() => _SearchScreenState();
}

class _SearchScreenState extends State<SearchScreen> {
  late final TextEditingController _ctrl =
      TextEditingController(text: widget.store.searchQuery);

  @override
  void didUpdateWidget(covariant SearchScreen oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (_ctrl.text != widget.store.searchQuery) {
      _ctrl.value = TextEditingValue(
        text: widget.store.searchQuery,
        selection: TextSelection.collapsed(offset: widget.store.searchQuery.length),
      );
    }
  }

  @override
  void dispose() {
    _ctrl.dispose();
    super.dispose();
  }

  bool _matchSong(Song s) => switch (widget.store.searchFilter) {
        1 => !s.isSoundCloud && !s.isLocal,
        2 => s.isSoundCloud,
        3 => s.isLocal,
        _ => true,
      };

  @override
  Widget build(BuildContext context) {
    final store = widget.store;
    final cs = widget.cs;
    final prefs = store.state.prefs;
    final hasResults =
        store.searchData.shelves.isNotEmpty || store.searchData.items.isNotEmpty;

    return SmoothDesktopScroll(
      fadeSurface: cs.surface,
      fadeStart: 22,
      fadeEnd: 60,
      padding: const EdgeInsets.fromLTRB(28, 10, 28, 108),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Text(
            '検索',
            style: TextStyle(
              fontFamily: kFontSans,
              fontSize: 28,
              fontWeight: FontWeight.w600,
              color: cs.onSurface,
            ),
          ),
          const SizedBox(height: 14),
          FrostedGlass(
            borderRadius: BorderRadius.circular(cs.searchRadius),
            tint: cs.surfaceHigh,
            blur: prefs.blur,
            height: 52,
            padding: const EdgeInsets.symmetric(horizontal: 18),
            child: Row(
              children: [
                Icon(Icons.search_rounded, size: 22, color: cs.signalAccent),
                const SizedBox(width: 10),
                Expanded(
                  child: TextField(
                    controller: _ctrl,
                    onChanged: store.updateSearchInput,
                    onSubmitted: store.submitSearch,
                    style: TextStyle(
                      fontFamily: kFontSans,
                      fontSize: 15,
                      color: cs.onSurface,
                    ),
                    decoration: InputDecoration(
                      border: InputBorder.none,
                      hintText: '曲・アーティスト・アルバムを検索…',
                      hintStyle: TextStyle(
                        fontFamily: kFontSans,
                        color: cs.onSurfaceVariant,
                      ),
                    ),
                  ),
                ),
                if (store.searchQuery.isNotEmpty)
                  M3IconBtn(
                    icon: Icons.close_rounded,
                    size: 34,
                    iconSize: 18,
                    fg: cs.onSurfaceVariant,
                    onTap: store.clearSearch,
                  ),
              ],
            ),
          ),
          const SizedBox(height: 10),

          // Live Autocomplete Dropdown
          CollapsibleSection(
            expanded: store.searchSuggestions.isNotEmpty &&
                store.searchSubmittedQuery != store.searchQuery,
            child: Container(
              margin: const EdgeInsets.only(bottom: 12),
              padding: const EdgeInsets.all(8),
              decoration: BoxDecoration(
                color: cs.surfaceContainer,
                borderRadius: BorderRadius.circular(22),
              ),
              child: Column(
                children: [
                  for (final sug in store.searchSuggestions.take(6))
                    SpringPress(
                      scaleTo: 0.99,
                      onTap: () => store.submitSearch(sug),
                      child: Padding(
                        padding: const EdgeInsets.symmetric(
                            horizontal: 12, vertical: 9),
                        child: Row(
                          children: [
                            Icon(Icons.search_rounded,
                                size: 17, color: cs.onSurfaceVariant),
                            const SizedBox(width: 10),
                            Expanded(
                              child: Text(
                                sug,
                                style: TextStyle(
                                  fontFamily: kFontSans,
                                  fontSize: 14,
                                  color: cs.onSurface,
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
          ),

          // Source Filter Pills
          Row(
            children: [
              FilterPill(
                label: 'すべて',
                selected: store.searchFilter == 0,
                cs: cs,
                blur: prefs.blur,
                onTap: () => store.setSearchFilter(0),
              ),
              const SizedBox(width: 8),
              FilterPill(
                label: 'YT Music',
                selected: store.searchFilter == 1,
                cs: cs,
                blur: prefs.blur,
                onTap: () => store.setSearchFilter(1),
              ),
              const SizedBox(width: 8),
              FilterPill(
                label: 'SoundCloud',
                selected: store.searchFilter == 2,
                cs: cs,
                blur: prefs.blur,
                onTap: () => store.setSearchFilter(2),
              ),
              if (prefs.localMediaEnabled) ...[
                const SizedBox(width: 8),
                FilterPill(
                  label: 'ローカル',
                  selected: store.searchFilter == 3,
                  cs: cs,
                  blur: prefs.blur,
                  onTap: () => store.setSearchFilter(3),
                ),
              ],
            ],
          ),
          const SizedBox(height: 18),

          if (store.searchLoading)
            SizedBox(
              height: 220,
              child: Center(
                child: M3LoadingIndicator(
                  size: 52,
                  contained: true,
                  cs: cs,
                ),
              ),
            )
          else if (!hasResults) ...[
            if (store.recentSearches.isNotEmpty) ...[
              Row(
                children: [
                  Text(
                    '最近の検索',
                    style: TextStyle(
                      fontFamily: kFontSans,
                      fontSize: 16,
                      fontWeight: FontWeight.w600,
                      color: cs.onSurface,
                    ),
                  ),
                  const Spacer(),
                  M3PillButton(
                    label: 'クリア',
                    cs: cs,
                    padding:
                        const EdgeInsets.symmetric(horizontal: 12, vertical: 6),
                    onTap: store.clearRecentSearches,
                  ),
                ],
              ),
              const SizedBox(height: 10),
              SmoothDesktopScroll(
                axis: Axis.horizontal,
                fadeSurface: cs.surface,
                child: Row(
                  children: [
                    for (final r in store.recentSearches) ...[
                      FilterPill(
                        label: r,
                        selected: false,
                        cs: cs,
                        blur: prefs.blur,
                        onTap: () => store.submitSearch(r),
                      ),
                      const SizedBox(width: 8),
                    ],
                  ],
                ),
              ),
              const SizedBox(height: 22),
            ],
            Text(
              'ムードとジャンル',
              style: TextStyle(
                fontFamily: kFontSans,
                fontSize: 18,
                fontWeight: FontWeight.w600,
                color: cs.onSurface,
              ),
            ),
            const SizedBox(height: 12),
            LayoutBuilder(builder: (_, box) {
              final cols = box.maxWidth >= 880 ? 3 : box.maxWidth >= 560 ? 2 : 1;
              return AnimatedResponsiveGrid(
                maxWidth: box.maxWidth,
                columns: cols,
                itemHeight: 60,
                spacing: 10,
                runSpacing: 10,
                children: [
                  for (final (label, query, hex) in kSearchMoods)
                    SpringPress(
                      scaleTo: 0.96,
                      onTap: () => store.submitSearch(query),
                      child: Container(
                        padding: const EdgeInsets.symmetric(horizontal: 12),
                        decoration: BoxDecoration(
                          color: cs.surfaceContainer,
                          borderRadius: BorderRadius.circular(18),
                        ),
                        child: Row(
                          children: [
                            Container(
                              width: 6,
                              height: 34,
                              decoration: BoxDecoration(
                                color: Color(hex),
                                borderRadius: BorderRadius.circular(4),
                              ),
                            ),
                            const SizedBox(width: 14),
                            Expanded(
                              child: Text(
                                label,
                                style: TextStyle(
                                  fontFamily: kFontSans,
                                  fontSize: 15,
                                  fontWeight: FontWeight.w600,
                                  color: cs.onSurface,
                                ),
                              ),
                            ),
                          ],
                        ),
                      ),
                    ),
                ],
              );
            }),
          ] else ...[
            for (final sh in store.searchData.shelves) ...[
              Builder(builder: (_) {
                final filtered = sh.items.where((it) {
                  final s = it.asSong;
                  return s != null
                      ? _matchSong(s)
                      : (store.searchFilter == 0 || store.searchFilter == 1);
                }).toList();
                if (filtered.isEmpty) return const SizedBox.shrink();
                final sSongs =
                    filtered.map((e) => e.asSong).whereType<Song>().toList();
                return Padding(
                  padding: const EdgeInsets.only(bottom: 20),
                  child: Column(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      Text(
                        sh.title,
                        style: TextStyle(
                          fontFamily: kFontSans,
                          fontSize: 18,
                          fontWeight: FontWeight.w600,
                          color: cs.onSurface,
                        ),
                      ),
                      const SizedBox(height: 10),
                      if (sh.isSongList || sh.listStyle)
                        for (final it in filtered)
                          Padding(
                            padding: const EdgeInsets.only(bottom: 4),
                            child: it.asSong != null
                                ? SongRowTile(
                                    store: store,
                                    song: it.asSong!,
                                    queueSongs: sSongs,
                                    index: sSongs
                                        .indexWhere((s) => s.v == it.asSong!.v)
                                        .clamp(0, math.max(0, sSongs.length - 1)),
                                    queueTitle: sh.title,
                                    cs: cs,
                                  )
                                : MediaRowTile(store: store, item: it, cs: cs),
                          )
                      else
                        SmoothDesktopScroll(
                          axis: Axis.horizontal,
                          fadeSurface: cs.surface,
                          child: Row(
                            children: [
                              for (final it in filtered) ...[
                                MediaCardTile(
                                  store: store,
                                  item: it,
                                  shelfSongs: sSongs,
                                  shelfTitle: sh.title,
                                  cs: cs,
                                ),
                                const SizedBox(width: 6),
                              ],
                            ],
                          ),
                        ),
                    ],
                  ),
                );
              }),
            ],
            if (store.searchData.shelves.isEmpty)
              Builder(builder: (_) {
                final directItems = store.searchData.items.where((it) {
                  final s = it.asSong;
                  return s != null
                      ? _matchSong(s)
                      : (store.searchFilter == 0 || store.searchFilter == 1);
                }).toList();
                if (directItems.isEmpty) return const SizedBox.shrink();
                final directSongs =
                    directItems.map((e) => e.asSong).whereType<Song>().toList();
                return Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Text(
                      '検索結果',
                      style: TextStyle(
                        fontFamily: kFontSans,
                        fontSize: 18,
                        fontWeight: FontWeight.w600,
                        color: cs.onSurface,
                      ),
                    ),
                    const SizedBox(height: 10),
                    for (final it in directItems)
                      Padding(
                        padding: const EdgeInsets.only(bottom: 4),
                        child: it.asSong != null
                            ? SongRowTile(
                                store: store,
                                song: it.asSong!,
                                queueSongs: directSongs,
                                index: directSongs
                                    .indexWhere((s) => s.v == it.asSong!.v)
                                    .clamp(0, math.max(0, directSongs.length - 1)),
                                queueTitle: '検索結果',
                                cs: cs,
                              )
                            : MediaRowTile(store: store, item: it, cs: cs),
                      ),
                  ],
                );
              }),
          ],
        ],
      ),
    );
  }
}

// ============================================================================
// 4) Library Screen (`LiquidTabBar` Sub-Tabs + Directional Slide + Local Gating)
// ============================================================================

class LibraryScreen extends StatefulWidget {
  final SonivaStore store;
  final SonivaScheme cs;

  const LibraryScreen({super.key, required this.store, required this.cs});

  @override
  State<LibraryScreen> createState() => _LibraryScreenState();
}

class _LibraryScreenState extends State<LibraryScreen> {
  final TextEditingController _setlistCtrl = TextEditingController();

  @override
  void dispose() {
    _setlistCtrl.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final store = widget.store;
    final cs = widget.cs;
    final auth = store.state.auth;
    final localOn = store.state.prefs.localMediaEnabled;
    final avatarRaw = auth.ytmLoggedIn && auth.ytmPhoto.isNotEmpty
        ? auth.ytmPhoto
        : (auth.scLoggedIn && auth.scAvatar.isNotEmpty ? auth.scAvatar : '');
    final accountSubtitle = auth.ytmLoggedIn && auth.ytmName.isNotEmpty
        ? auth.ytmName
        : (auth.scLoggedIn && auth.scName.isNotEmpty
            ? auth.scName
            : 'アカウント未連携');

    final tabs = <(LibraryTab, String, IconData)>[
      (LibraryTab.ytm, 'YT Music', Icons.play_circle_outline_rounded),
      (LibraryTab.soundCloud, 'SoundCloud', Icons.cloud_outlined),
      if (localOn) (LibraryTab.local, 'ローカル音楽', Icons.folder_outlined),
      (LibraryTab.history, '再生履歴', Icons.history_rounded),
      (LibraryTab.setlists, 'セットリスト', Icons.queue_music_rounded),
    ];

    final active = (!localOn && store.libraryTab == LibraryTab.local)
        ? LibraryTab.ytm
        : store.libraryTab;
    final selIdx =
        tabs.indexWhere((t) => t.$1 == active).clamp(0, tabs.length - 1);

    return SmoothDesktopScroll(
      fadeSurface: cs.surface,
      fadeStart: 22,
      fadeEnd: 60,
      padding: const EdgeInsets.fromLTRB(28, 12, 28, 114),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Row(
            children: [
              SpringPress(
                scaleTo: 0.92,
                onTap: store.openSettingsAccounts,
                child: avatarRaw.isNotEmpty
                    ? SonivaArt(
                        url: store.artUrl(avatarRaw, size: 120),
                        headers: store.authHeaders,
                        size: 42,
                        radius: 21,
                        cs: cs,
                      )
                    : Container(
                        width: 42,
                        height: 42,
                        decoration: BoxDecoration(
                          color: cs.primaryContainer,
                          shape: BoxShape.circle,
                        ),
                        child: Icon(
                          Icons.person_rounded,
                          size: 22,
                          color: cs.onPrimaryContainer,
                        ),
                      ),
              ),
              const SizedBox(width: 14),
              Expanded(
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Text(
                      accountSubtitle,
                      maxLines: 1,
                      overflow: TextOverflow.ellipsis,
                      style: TextStyle(
                        fontFamily: kFontSans,
                        fontSize: 12.5,
                        color: cs.onSurfaceVariant,
                      ),
                    ),
                    Text(
                      'ライブラリ',
                      style: TextStyle(
                        fontFamily: kFontSans,
                        fontSize: 30,
                        fontWeight: FontWeight.w600,
                        color: cs.onSurface,
                        height: 1.15,
                      ),
                    ),
                  ],
                ),
              ),
              M3IconBtn(
                icon: Icons.refresh_rounded,
                size: 42,
                iconSize: 21,
                bg: cs.surfaceHigh,
                fg: cs.onSurface,
                tooltip: 'ライブラリを更新',
                onTap: store.refreshLibrary,
              ),
            ],
          ),
          const SizedBox(height: 16),
          SmoothDesktopScroll(
            axis: Axis.horizontal,
            fadeSurface: cs.surface,
            fadeStart: 14,
            fadeEnd: 22,
            child: Container(
              decoration: BoxDecoration(
                color: cs.surfaceContainer,
                borderRadius: BorderRadius.circular(24),
              ),
              child: LiquidTabBar(
                items: [
                  for (final t in tabs)
                    (label: t.$2, icon: t.$3, selectedIcon: t.$3),
                ],
                selectedIndex: selIdx,
                slotWidth: 128,
                height: 48,
                pillHeight: 36,
                pillColor: cs.tabPillFill,
                activeFg: cs.tabActiveFg,
                inactiveFg: cs.onSurfaceVariant,
                fontFamily: cs.style.ev > 0.5 ? kFontMono : kFontSans,
                onSelect: (i) => store.selectLibraryTab(tabs[i].$1),
              ),
            ),
          ),
          const SizedBox(height: 20),
          SonivaTransitionSwitcher(
            key: const Key('library_tab_switcher'),
            pageKey: active,
            forward: store.libraryDirection >= 0,
            duration: const Duration(milliseconds: 420),
            slidePx: 140.0,
            maxBlur: 8.5,
            edgeFadePx: store.state.prefs.homeCategoryBg == 0 ? 18.0 : 0.0,
            child: _buildTabBody(active, store, cs),
          ),
        ],
      ),
    );
  }

  Widget _sectionBox({
    required SonivaStore store,
    required SonivaScheme cs,
    required String title,
    String? subtitle,
    Widget? trailing,
    required Widget child,
  }) {
    final bgMode = store.state.prefs.homeCategoryBg;
    final fill = cs.homeCategoryFill(bgMode, fallbackToContainer: true);
    return AnimatedContainer(
      duration: const Duration(milliseconds: 240),
      curve: SonivaMotion.sharpEnter,
      width: double.infinity,
      padding: const EdgeInsets.all(20),
      decoration: BoxDecoration(
        color: fill,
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
                      title,
                      style: TextStyle(
                        fontFamily: kFontSans,
                        fontSize: 18.5,
                        fontWeight: FontWeight.w600,
                        color: cs.onSurface,
                      ),
                    ),
                    if (subtitle != null && subtitle.isNotEmpty) ...[
                      const SizedBox(height: 2),
                      Text(
                        subtitle,
                        style: TextStyle(
                          fontFamily: cs.style.ev > 0.5 ? kFontMono : kFontSans,
                          fontSize: 12,
                          color: cs.onSurfaceVariant,
                        ),
                      ),
                    ],
                  ],
                ),
              ),
              if (trailing != null) trailing,
            ],
          ),
          const SizedBox(height: 14),
          child,
        ],
      ),
    );
  }

  Widget _likedHeroCard(SonivaStore store, SonivaScheme cs, List<Song> liked) {
    final ev = cs.style.ev > 0.5;
    final gr = cs.style.gr > 0.5;
    final rad = (cs.cardRadius * 0.85).clamp(14.0, 24.0);
    final badgeDecoration = BoxDecoration(
      borderRadius: BorderRadius.circular(ev ? 12 : 16),
      color: gr ? cs.primary : (ev ? kNothingRed : null),
      gradient: (gr || ev)
          ? null
          : LinearGradient(
              begin: Alignment.topLeft,
              end: Alignment.bottomRight,
              colors: [cs.primary, cs.tertiary],
            ),
    );
    final bgFill = cs.homeCategoryFill(
      store.state.prefs.homeCategoryBg,
      fallbackToContainer: true,
    );

    return SpringPress(
      scaleTo: 0.985,
      onTap: () => store.openBrowse('VLLM'),
      child: AnimatedContainer(
        duration: const Duration(milliseconds: 220),
        padding: const EdgeInsets.all(16),
        decoration: BoxDecoration(
          color: bgFill,
          borderRadius: BorderRadius.circular(rad),
        ),
        child: Row(
          children: [
            Container(
              width: 58,
              height: 58,
              decoration: badgeDecoration,
              child: Icon(
                Icons.favorite_rounded,
                size: 28,
                color: ev ? Colors.white : cs.onPrimary,
              ),
            ),
            const SizedBox(width: 14),
            Expanded(
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  Text(
                    '高く評価した曲',
                    maxLines: 1,
                    overflow: TextOverflow.ellipsis,
                    style: TextStyle(
                      fontFamily: kFontSans,
                      fontSize: 16.5,
                      fontWeight: FontWeight.w600,
                      color: cs.onSurface,
                    ),
                  ),
                  const SizedBox(height: 2),
                  Text(
                    liked.isNotEmpty
                        ? '自動プレイリスト • ${liked.length} 曲'
                        : '自動プレイリスト',
                    maxLines: 1,
                    overflow: TextOverflow.ellipsis,
                    style: TextStyle(
                      fontFamily: ev ? kFontMono : kFontSans,
                      fontSize: 12.5,
                      color: cs.onSurfaceVariant,
                    ),
                  ),
                ],
              ),
            ),
            if (liked.isNotEmpty) ...[
              const SizedBox(width: 8),
              M3IconBtn(
                icon: Icons.shuffle_rounded,
                size: 40,
                iconSize: 20,
                bg: cs.surfaceHigh,
                fg: cs.onSurface,
                tooltip: 'シャッフル再生',
                onTap: () => store.playQueueShuffled(liked, '高く評価した音楽'),
              ),
              const SizedBox(width: 8),
              M3IconBtn(
                icon: Icons.play_arrow_rounded,
                size: 42,
                iconSize: 24,
                bg: ev ? kNothingRed : cs.primary,
                fg: ev ? Colors.white : cs.onPrimary,
                tooltip: 'すべて再生',
                onTap: () => store.playQueue(liked, 0, '高く評価した音楽'),
              ),
            ] else
              Icon(
                Icons.chevron_right_rounded,
                color: cs.onSurfaceVariant,
              ),
          ],
        ),
      ),
    );
  }

  Widget _quickJumpCard({
    required IconData icon,
    required String title,
    required String subtitle,
    required SonivaStore store,
    required SonivaScheme cs,
    required VoidCallback onTap,
  }) {
    final bgFill = cs.homeCategoryFill(
      store.state.prefs.homeCategoryBg,
      fallbackToContainer: true,
    );
    final rad = (cs.cardRadius * 0.85).clamp(14.0, 24.0);
    return SpringPress(
      scaleTo: 0.985,
      onTap: onTap,
      child: Container(
        padding: const EdgeInsets.all(16),
        decoration: BoxDecoration(
          color: bgFill,
          borderRadius: BorderRadius.circular(rad),
        ),
        child: Row(
          children: [
            Container(
              width: 58,
              height: 58,
              decoration: BoxDecoration(
                color: cs.secondaryContainer,
                borderRadius: BorderRadius.circular(cs.style.ev > 0.5 ? 12 : 16),
              ),
              child: Icon(icon, size: 26, color: cs.onSecondaryContainer),
            ),
            const SizedBox(width: 14),
            Expanded(
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  Text(
                    title,
                    maxLines: 1,
                    overflow: TextOverflow.ellipsis,
                    style: TextStyle(
                      fontFamily: kFontSans,
                      fontSize: 16.5,
                      fontWeight: FontWeight.w600,
                      color: cs.onSurface,
                    ),
                  ),
                  const SizedBox(height: 2),
                  Text(
                    subtitle,
                    maxLines: 1,
                    overflow: TextOverflow.ellipsis,
                    style: TextStyle(
                      fontFamily: cs.style.ev > 0.5 ? kFontMono : kFontSans,
                      fontSize: 12.5,
                      color: cs.onSurfaceVariant,
                    ),
                  ),
                ],
              ),
            ),
            Icon(Icons.chevron_right_rounded, color: cs.onSurfaceVariant),
          ],
        ),
      ),
    );
  }

  Widget _horizontalShelf(
    SonivaStore store,
    SonivaScheme cs,
    List<MediaItem> items, {
    required String title,
    String? subtitle,
  }) {
    final bgFill = cs.homeCategoryFill(
      store.state.prefs.homeCategoryBg,
      fallbackToContainer: true,
    );
    return _sectionBox(
      store: store,
      cs: cs,
      title: title,
      subtitle: subtitle,
      child: SizedBox(
        width: double.infinity,
        child: SmoothDesktopScroll(
          axis: Axis.horizontal,
          fadeSurface: bgFill,
          fadeStart: 14,
          fadeEnd: 22,
          child: Row(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              for (final item in items) ...[
                MediaCardTile(
                  store: store,
                  item: item,
                  shelfSongs: const [],
                  shelfTitle: item.displayTitle,
                  cs: cs,
                ),
                const SizedBox(width: 8),
              ],
            ],
          ),
        ),
      ),
    );
  }

  Widget _loadingState(SonivaScheme cs) => SizedBox(
        height: 260,
        child: Center(
          child: M3LoadingIndicator(size: 52, contained: true, cs: cs),
        ),
      );

  Widget _buildTabBody(LibraryTab tab, SonivaStore store, SonivaScheme cs) {
    final lib = store.library;
    switch (tab) {
      case LibraryTab.ytm:
        if (!store.state.auth.ytmLoggedIn) {
          return Column(
            crossAxisAlignment: CrossAxisAlignment.stretch,
            children: [
              _emptyHint(
                Icons.play_circle_outline_rounded,
                'YouTube Music を連携',
                'Google アカウントでログインすると、プレイリスト・高評価した曲・アーティストがすぐに同期されます。',
                cs,
                actionLabel: 'Google でログイン',
                actionIcon: Icons.login_rounded,
                onAction: store.openSettingsAccounts,
              ),
              if (lib.history.isNotEmpty || lib.setlists.isNotEmpty) ...[
                const SizedBox(height: 18),
                LayoutBuilder(builder: (_, box) {
                  final wide = box.maxWidth >= 680;
                  final cards = <Widget>[
                    if (lib.history.isNotEmpty)
                      _quickJumpCard(
                        icon: Icons.history_rounded,
                        title: '最近再生した曲',
                        subtitle: '${lib.history.length} 曲の履歴',
                        store: store,
                        cs: cs,
                        onTap: () => store.selectLibraryTab(LibraryTab.history),
                      ),
                    if (lib.setlists.isNotEmpty)
                      _quickJumpCard(
                        icon: Icons.queue_music_rounded,
                        title: 'セットリスト',
                        subtitle: '${lib.setlists.length} 件の Mix',
                        store: store,
                        cs: cs,
                        onTap: () => store.selectLibraryTab(LibraryTab.setlists),
                      ),
                  ];
                  if (wide && cards.length > 1) {
                    return Row(
                      children: [
                        Expanded(child: cards[0]),
                        const SizedBox(width: 14),
                        Expanded(child: cards[1]),
                      ],
                    );
                  }
                  return Column(
                    children: [
                      for (int i = 0; i < cards.length; i++) ...[
                        if (i > 0) const SizedBox(height: 12),
                        cards[i],
                      ],
                    ],
                  );
                }),
              ],
            ],
          );
        }

        final hasAnyYtm = lib.ytmPlaylists.isNotEmpty ||
            lib.ytmLiked.isNotEmpty ||
            lib.ytmArtists.isNotEmpty ||
            lib.ytmAlbums.isNotEmpty;
        if (store.libraryLoading && !hasAnyYtm) {
          return _loadingState(cs);
        }

        return Column(
          crossAxisAlignment: CrossAxisAlignment.stretch,
          children: [
            // Hero Quick Cards: Liked Songs + Setlists
            LayoutBuilder(builder: (_, box) {
              final wide = box.maxWidth >= 720;
              final likedHero = _likedHeroCard(store, cs, lib.ytmLiked);
              final setlistJump = _quickJumpCard(
                icon: Icons.queue_music_rounded,
                title: 'セットリスト',
                subtitle: lib.setlists.isEmpty
                    ? '曲間を繋いだ Mix を作成'
                    : '${lib.setlists.length} 件のセットリスト',
                store: store,
                cs: cs,
                onTap: () => store.selectLibraryTab(LibraryTab.setlists),
              );
              if (wide) {
                return Row(
                  children: [
                    Expanded(flex: 3, child: likedHero),
                    const SizedBox(width: 14),
                    Expanded(flex: 2, child: setlistJump),
                  ],
                );
              }
              return Column(
                children: [
                  likedHero,
                  const SizedBox(height: 12),
                  setlistJump,
                ],
              );
            }),
            const SizedBox(height: 20),

            if (lib.ytmPlaylists.isNotEmpty) ...[
              _horizontalShelf(
                store,
                cs,
                lib.ytmPlaylists,
                title: 'プレイリスト',
                subtitle: '${lib.ytmPlaylists.length} 件のプレイリスト',
              ),
              const SizedBox(height: 20),
            ],

            if (lib.ytmArtists.isNotEmpty) ...[
              _horizontalShelf(
                store,
                cs,
                lib.ytmArtists,
                title: 'アーティスト',
                subtitle: '${lib.ytmArtists.length} 組',
              ),
              const SizedBox(height: 20),
            ],

            if (lib.ytmAlbums.isNotEmpty) ...[
              _horizontalShelf(
                store,
                cs,
                lib.ytmAlbums,
                title: 'アルバム',
                subtitle: '${lib.ytmAlbums.length} 作品',
              ),
              const SizedBox(height: 20),
            ],

            if (lib.ytmLiked.isNotEmpty)
              _sectionBox(
                store: store,
                cs: cs,
                title: '高く評価した音楽',
                subtitle: '${lib.ytmLiked.length} 曲',
                trailing: Row(
                  mainAxisSize: MainAxisSize.min,
                  children: [
                    M3PillButton(
                      label: 'シャッフル',
                      icon: Icons.shuffle_rounded,
                      tonal: true,
                      cs: cs,
                      onTap: () =>
                          store.playQueueShuffled(lib.ytmLiked, '高く評価した音楽'),
                    ),
                    const SizedBox(width: 8),
                    M3PillButton(
                      label: 'すべて再生',
                      icon: Icons.play_arrow_rounded,
                      primary: true,
                      cs: cs,
                      onTap: () =>
                          store.playQueue(lib.ytmLiked, 0, '高く評価した音楽'),
                    ),
                  ],
                ),
                child: Column(
                  children: [
                    for (int i = 0; i < lib.ytmLiked.length; i++)
                      Padding(
                        padding: const EdgeInsets.only(bottom: 4),
                        child: SongRowTile(
                          store: store,
                          song: lib.ytmLiked[i],
                          queueSongs: lib.ytmLiked,
                          index: i,
                          queueTitle: '高く評価した音楽',
                          cs: cs,
                        ),
                      ),
                  ],
                ),
              ),

            if (!hasAnyYtm)
              _emptyHint(
                Icons.library_music_outlined,
                'ライブラリに項目がありません',
                'YouTube Music でプレイリストを作成したり曲を高評価するとここに表示されます。',
                cs,
                actionLabel: '再読み込み',
                actionIcon: Icons.refresh_rounded,
                onAction: store.refreshLibrary,
              ),
          ],
        );

      case LibraryTab.soundCloud:
        if (!store.state.auth.scLoggedIn) {
          return _emptyHint(
            Icons.cloud_outlined,
            'SoundCloud を連携',
            'SoundCloud にログインすると、いいねしたトラックやプレイリストが同期されます。',
            cs,
            actionLabel: 'SoundCloud でログイン',
            actionIcon: Icons.login_rounded,
            onAction: store.openSettingsAccounts,
          );
        }
        final hasSc = lib.scPlaylists.isNotEmpty || lib.scLiked.isNotEmpty;
        if (store.libraryLoading && !hasSc) return _loadingState(cs);
        if (!hasSc) {
          return _emptyHint(
            Icons.cloud_outlined,
            'SoundCloud の項目がありません',
            '再生画面の♡ボタンからトラックにいいねすると、ここに表示されます。',
            cs,
            actionLabel: '再読み込み',
            actionIcon: Icons.refresh_rounded,
            onAction: store.refreshLibrary,
          );
        }
        return Column(
          crossAxisAlignment: CrossAxisAlignment.stretch,
          children: [
            if (lib.scPlaylists.isNotEmpty) ...[
              _horizontalShelf(
                store,
                cs,
                lib.scPlaylists,
                title: 'SoundCloud プレイリスト',
                subtitle: '${lib.scPlaylists.length} 件',
              ),
              const SizedBox(height: 20),
            ],
            if (lib.scLiked.isNotEmpty)
              _sectionBox(
                store: store,
                cs: cs,
                title: 'SoundCloud いいね',
                subtitle: '${lib.scLiked.length} 曲',
                trailing: Row(
                  mainAxisSize: MainAxisSize.min,
                  children: [
                    M3PillButton(
                      label: 'シャッフル',
                      icon: Icons.shuffle_rounded,
                      tonal: true,
                      cs: cs,
                      onTap: () =>
                          store.playQueueShuffled(lib.scLiked, 'SoundCloud いいね'),
                    ),
                    const SizedBox(width: 8),
                    M3PillButton(
                      label: 'すべて再生',
                      icon: Icons.play_arrow_rounded,
                      primary: true,
                      cs: cs,
                      onTap: () =>
                          store.playQueue(lib.scLiked, 0, 'SoundCloud いいね'),
                    ),
                  ],
                ),
                child: Column(
                  children: [
                    for (int i = 0; i < lib.scLiked.length; i++)
                      Padding(
                        padding: const EdgeInsets.only(bottom: 4),
                        child: SongRowTile(
                          store: store,
                          song: lib.scLiked[i],
                          queueSongs: lib.scLiked,
                          index: i,
                          queueTitle: 'SoundCloud いいね',
                          cs: cs,
                        ),
                      ),
                  ],
                ),
              ),
          ],
        );

      case LibraryTab.local:
        final dirs = store.state.watchedDirs;
        return Column(
          crossAxisAlignment: CrossAxisAlignment.stretch,
          children: [
            Wrap(
              spacing: 10,
              runSpacing: 8,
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
                M3PillButton(
                  label: '音声ファイルを開く',
                  icon: Icons.audio_file_rounded,
                  tonal: true,
                  cs: cs,
                  onTap: () async {
                    final f = await WindowBridge.pickFile(
                      title: '音声ファイルを開く',
                      extensions: const [
                        'flac',
                        'mp3',
                        'wav',
                        'ogg',
                        'm4a',
                        'opus'
                      ],
                    );
                    if (f != null && f.isNotEmpty) {
                      await store.postAction({'cmd': 'local_open_file', 'path': f});
                      await store.refreshLibrary();
                    }
                  },
                ),
                if (lib.localSongs.length > 1)
                  M3PillButton(
                    label: 'シャッフル (${lib.localSongs.length}曲)',
                    icon: Icons.shuffle_rounded,
                    tonal: true,
                    cs: cs,
                    onTap: () =>
                        store.playQueueShuffled(lib.localSongs, 'ローカル音楽'),
                  ),
              ],
            ),
            CollapsibleSection(
              expanded: dirs.isNotEmpty,
              child: Padding(
                padding: const EdgeInsets.only(top: 12),
                child: AnimatedItemColumn<String>(
                  key: const Key('library_local_dirs_list'),
                  items: dirs,
                  keyOf: (d) => d,
                  itemBuilder: (_, d, _) => Container(
                    margin: const EdgeInsets.only(bottom: 6),
                    padding: const EdgeInsets.fromLTRB(12, 7, 8, 7),
                    decoration: BoxDecoration(
                      color: cs.surfaceHigh,
                      borderRadius: BorderRadius.circular(14),
                    ),
                    child: Row(
                      children: [
                        Icon(Icons.folder_rounded, size: 17, color: cs.primary),
                        const SizedBox(width: 9),
                        Expanded(
                          child: Text(
                            d,
                            maxLines: 1,
                            overflow: TextOverflow.ellipsis,
                            style: TextStyle(
                              fontFamily: kFontMono,
                              fontSize: 12,
                              color: cs.onSurface,
                            ),
                          ),
                        ),
                        const SizedBox(width: 6),
                        M3IconBtn(
                          icon: Icons.close_rounded,
                          size: 28,
                          iconSize: 15,
                          fg: cs.error,
                          tooltip: '監視フォルダを削除',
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
              ),
            ),
            const SizedBox(height: 16),
            if (store.libraryLoading && lib.localSongs.isEmpty)
              _loadingState(cs)
            else if (lib.localSongs.isEmpty)
              _emptyHint(
                Icons.folder_outlined,
                'ローカル音楽が見つかりません',
                '監視フォルダを追加すると FLAC / MP3 / WAV / OGG / M4A が一覧表示されます。',
                cs,
              )
            else
              _sectionBox(
                store: store,
                cs: cs,
                title: 'ローカル楽曲',
                subtitle: '${lib.localSongs.length} 曲',
                child: AnimatedItemColumn<Song>(
                  key: const Key('library_local_songs_list'),
                  items: lib.localSongs,
                  keyOf: (s) => s.v,
                  itemBuilder: (_, song, idx) => Padding(
                    padding: const EdgeInsets.only(bottom: 4),
                    child: SongRowTile(
                      store: store,
                      song: song,
                      queueSongs: lib.localSongs,
                      index: idx,
                      queueTitle: 'ローカル音楽',
                      cs: cs,
                    ),
                  ),
                ),
              ),
          ],
        );

      case LibraryTab.history:
        if (store.libraryLoading && lib.history.isEmpty) {
          return _loadingState(cs);
        }
        if (lib.history.isEmpty) {
          return _emptyHint(
            Icons.history_rounded,
            'まだ再生履歴がありません',
            'ホームや検索から曲を再生すると、最近聴いた曲がここに並びます。',
            cs,
          );
        }
        return _sectionBox(
          store: store,
          cs: cs,
          title: '再生履歴',
          subtitle: '最近再生した ${lib.history.length} 曲',
          trailing: Row(
            mainAxisSize: MainAxisSize.min,
            children: [
              M3PillButton(
                label: 'シャッフル',
                icon: Icons.shuffle_rounded,
                tonal: true,
                cs: cs,
                onTap: () => store.playQueueShuffled(lib.history, '再生履歴'),
              ),
              const SizedBox(width: 8),
              M3PillButton(
                label: 'すべて再生',
                icon: Icons.play_arrow_rounded,
                primary: true,
                cs: cs,
                onTap: () => store.playQueue(lib.history, 0, '再生履歴'),
              ),
            ],
          ),
          child: Column(
            children: [
              for (int i = 0; i < lib.history.length; i++)
                Padding(
                  padding: const EdgeInsets.only(bottom: 4),
                  child: SongRowTile(
                    store: store,
                    song: lib.history[i],
                    queueSongs: lib.history,
                    index: i,
                    queueTitle: '再生履歴',
                    cs: cs,
                  ),
                ),
            ],
          ),
        );

      case LibraryTab.setlists:
        final bgFill = cs.homeCategoryFill(
          store.state.prefs.homeCategoryBg,
          fallbackToContainer: true,
        );
        return Column(
          crossAxisAlignment: CrossAxisAlignment.stretch,
          children: [
            Row(
              children: [
                Expanded(
                  child: Container(
                    padding: const EdgeInsets.symmetric(horizontal: 16),
                    decoration: BoxDecoration(
                      color: cs.surfaceHigh,
                      borderRadius: BorderRadius.circular(24),
                    ),
                    child: TextField(
                      controller: _setlistCtrl,
                      onSubmitted: (_) => _createSetlist(),
                      style: TextStyle(
                        fontFamily: kFontSans,
                        fontSize: 14,
                        color: cs.onSurface,
                      ),
                      decoration: InputDecoration(
                        border: InputBorder.none,
                        hintText: '新しいセットリスト名…',
                        hintStyle: TextStyle(
                          fontFamily: kFontSans,
                          color: cs.onSurfaceVariant,
                        ),
                      ),
                    ),
                  ),
                ),
                const SizedBox(width: 10),
                M3PillButton(
                  label: '作成',
                  icon: Icons.add_rounded,
                  primary: true,
                  cs: cs,
                  onTap: _createSetlist,
                ),
              ],
            ),
            const SizedBox(height: 16),
            if (lib.setlists.isEmpty)
              _emptyHint(
                Icons.queue_music_rounded,
                'セットリストはまだありません',
                'お気に入りの曲を並べて、曲間を自由に繋ぐオリジナルセットリストを作成できます。',
                cs,
              )
            else
              for (final sl in lib.setlists)
                Padding(
                  padding: const EdgeInsets.only(bottom: 10),
                  child: SpringPress(
                    scaleTo: 0.985,
                    onTap: sl.songs.isNotEmpty
                        ? () => store.postAction(
                            {'cmd': 'play_setlist', 'id': sl.id, 'index': 0})
                        : null,
                    child: Container(
                      padding: const EdgeInsets.all(14),
                      decoration: BoxDecoration(
                        color: bgFill,
                        borderRadius: BorderRadius.circular(
                            (cs.cardRadius * 0.85).clamp(14.0, 22.0)),
                      ),
                      child: Row(
                        children: [
                          if (sl.songs.isNotEmpty && sl.songs.first.th.isNotEmpty)
                            SonivaArt(
                              url: store.artUrl(sl.songs.first.th, size: 160),
                              headers: store.authHeaders,
                              size: 52,
                              radius: 14,
                              cs: cs,
                            )
                          else
                            Container(
                              width: 52,
                              height: 52,
                              decoration: BoxDecoration(
                                color: cs.primaryContainer,
                                borderRadius: BorderRadius.circular(14),
                              ),
                              child: Icon(Icons.queue_music_rounded,
                                  color: cs.onPrimaryContainer),
                            ),
                          const SizedBox(width: 14),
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
                                    fontSize: 15.5,
                                    fontWeight: FontWeight.w600,
                                    color: cs.onSurface,
                                  ),
                                ),
                                const SizedBox(height: 2),
                                Text(
                                  'セットリスト • ${sl.count} 曲',
                                  style: TextStyle(
                                    fontFamily: cs.style.ev > 0.5
                                        ? kFontMono
                                        : kFontSans,
                                    fontSize: 12.5,
                                    color: cs.onSurfaceVariant,
                                  ),
                                ),
                              ],
                            ),
                          ),
                          M3PillButton(
                            label: '再生',
                            icon: Icons.play_arrow_rounded,
                            primary: true,
                            cs: cs,
                            onTap: () => store.postAction({
                              'cmd': 'play_setlist',
                              'id': sl.id,
                              'index': 0
                            }),
                          ),
                          const SizedBox(width: 6),
                          M3IconBtn(
                            icon: Icons.delete_outline_rounded,
                            size: 38,
                            fg: cs.error,
                            tooltip: '削除',
                            onTap: () async {
                              await store.postAction(
                                {'cmd': 'setlist_delete', 'id': sl.id},
                                snackOk: 'セットリストを削除しました',
                              );
                              await store.refreshLibrary();
                            },
                          ),
                        ],
                      ),
                    ),
                  ),
                ),
          ],
        );
    }
  }

  Future<void> _createSetlist() async {
    final t = _setlistCtrl.text.trim();
    if (t.isEmpty) return;
    _setlistCtrl.clear();
    await widget.store.postAction(
      {'cmd': 'setlist_create', 'title': t},
      snackOk: 'セットリストを作成しました',
    );
    await widget.store.refreshLibrary();
  }

  Widget _emptyHint(
    IconData ic,
    String title,
    String msg,
    SonivaScheme cs, {
    String? actionLabel,
    IconData? actionIcon,
    VoidCallback? onAction,
  }) {
    final bgFill = cs.homeCategoryFill(
      widget.store.state.prefs.homeCategoryBg,
      fallbackToContainer: true,
    );
    return Container(
      width: double.infinity,
      padding: const EdgeInsets.symmetric(vertical: 42, horizontal: 28),
      decoration: BoxDecoration(
        color: bgFill,
        borderRadius: BorderRadius.circular(cs.cardRadius),
      ),
      child: Column(
        children: [
          Container(
            width: 58,
            height: 58,
            decoration: BoxDecoration(
              color: cs.primaryContainer.withValues(alpha: 0.75),
              shape: BoxShape.circle,
            ),
            child: Icon(ic, size: 28, color: cs.onPrimaryContainer),
          ),
          const SizedBox(height: 14),
          Text(
            title,
            textAlign: TextAlign.center,
            style: TextStyle(
              fontFamily: kFontSans,
              fontSize: 17,
              fontWeight: FontWeight.w600,
              color: cs.onSurface,
            ),
          ),
          const SizedBox(height: 6),
          ConstrainedBox(
            constraints: const BoxConstraints(maxWidth: 440),
            child: Text(
              msg,
              textAlign: TextAlign.center,
              style: TextStyle(
                fontFamily: kFontSans,
                fontSize: 13.5,
                color: cs.onSurfaceVariant,
                height: 1.45,
              ),
            ),
          ),
          if (actionLabel != null && onAction != null) ...[
            const SizedBox(height: 18),
            M3PillButton(
              label: actionLabel,
              icon: actionIcon,
              primary: true,
              cs: cs,
              onTap: onAction,
            ),
          ],
        ],
      ),
    );
  }
}
