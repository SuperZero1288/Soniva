import 'dart:ui';

/// Nothing OS / Everything fixed signal-red accent (`core/Colors.kt: Scheme.NOTHING_RED`).
const Color kNothingRed = Color(0xFFD71921);
const Color kNothingRedFgDark = Color(0xFFFF4438);
const Color kNothingRedFgLight = Color(0xFFC2141C);

/// Global App Theme IDs matching `:core` `AppTheme` (`Policies.kt`) & mobile picker order.
class AppThemeStyle {
  static const int material = 0;
  static const int solid = 1;
  static const int everything = 2;
  static const int graphite = 3;

  static const List<String> pickerLabels = [
    'Material',
    'Solid',
    'Graphite',
    'Everything',
  ];

  static const List<int> pickerOrder = [material, solid, graphite, everything];

  static int pickerIndex(int id) => switch (id) {
        solid => 1,
        graphite => 2,
        everything => 3,
        _ => 0,
      };

  static int fromPickerIndex(int index) =>
      pickerOrder[index.clamp(0, pickerOrder.length - 1)];

  static bool isEverything(int id) => id == everything;

  static String label(int id) => switch (id) {
        solid => 'Solid',
        graphite => 'Graphite',
        everything => 'Everything',
        _ => 'Material',
      };
}

/// Smooth simplex weights `(mat, sol, gr, ev)` interpolated alongside `SonivaScheme`
/// so all widgets morph seamlessly across Material / Solid / Graphite / Everything (mobile `Theme.kt` parity).
class AppThemeWeights {
  final double mat;
  final double sol;
  final double gr;
  final double ev;

  const AppThemeWeights({
    this.mat = 1.0,
    this.sol = 0.0,
    this.gr = 0.0,
    this.ev = 0.0,
  });

  factory AppThemeWeights.forTheme(int id) => switch (id) {
        AppThemeStyle.solid => const AppThemeWeights(mat: 0, sol: 1, gr: 0, ev: 0),
        AppThemeStyle.graphite => const AppThemeWeights(mat: 0, sol: 0, gr: 1, ev: 0),
        AppThemeStyle.everything => const AppThemeWeights(mat: 0, sol: 0, gr: 0, ev: 1),
        _ => const AppThemeWeights(mat: 1, sol: 0, gr: 0, ev: 0),
      };

  static AppThemeWeights lerp(AppThemeWeights a, AppThemeWeights b, double t) {
    final tc = t.clamp(0.0, 1.0);
    return AppThemeWeights(
      mat: lerpDouble(a.mat, b.mat, tc)!,
      sol: lerpDouble(a.sol, b.sol, tc)!,
      gr: lerpDouble(a.gr, b.gr, tc)!,
      ev: lerpDouble(a.ev, b.ev, tc)!,
    );
  }

  bool approxEq(AppThemeWeights o) =>
      (mat - o.mat).abs() < 0.005 &&
      (sol - o.sol).abs() < 0.005 &&
      (gr - o.gr).abs() < 0.005 &&
      (ev - o.ev).abs() < 0.005;
}

/// Now Playing modular Jacket & Controls Theme IDs matching `:core` `PlayerTheme` (`Policies.kt`).
class PlayerThemeStyle {
  static const int material = 0;
  static const int solid = 1;
  static const int lean = 2;
  static const int everything = 3;

  static const List<String> labels = [
    'Material',
    'Solid',
    'Lean',
    'Everything',
  ];

  static String label(int id) => switch (id) {
        solid => 'Solid',
        lean => 'Lean',
        everything => 'Everything',
        _ => 'Material',
      };
}

/// Smooth simplex weights `(mat, sol, lean, ev)` for Now Playing Jacket & Controls themes.
class PlayerThemeWeights {
  final double mat;
  final double sol;
  final double lean;
  final double ev;

  const PlayerThemeWeights({
    this.mat = 1.0,
    this.sol = 0.0,
    this.lean = 0.0,
    this.ev = 0.0,
  });

  factory PlayerThemeWeights.forTheme(int id) => switch (id) {
        PlayerThemeStyle.solid =>
          const PlayerThemeWeights(mat: 0, sol: 1, lean: 0, ev: 0),
        PlayerThemeStyle.lean =>
          const PlayerThemeWeights(mat: 0, sol: 0, lean: 1, ev: 0),
        PlayerThemeStyle.everything =>
          const PlayerThemeWeights(mat: 0, sol: 0, lean: 0, ev: 1),
        _ => const PlayerThemeWeights(mat: 1, sol: 0, lean: 0, ev: 0),
      };

  static PlayerThemeWeights lerp(
      PlayerThemeWeights a, PlayerThemeWeights b, double t) {
    final tc = t.clamp(0.0, 1.0);
    return PlayerThemeWeights(
      mat: lerpDouble(a.mat, b.mat, tc)!,
      sol: lerpDouble(a.sol, b.sol, tc)!,
      lean: lerpDouble(a.lean, b.lean, tc)!,
      ev: lerpDouble(a.ev, b.ev, tc)!,
    );
  }

  bool approxEq(PlayerThemeWeights o) =>
      (mat - o.mat).abs() < 0.005 &&
      (sol - o.sol).abs() < 0.005 &&
      (lean - o.lean).abs() < 0.005 &&
      (ev - o.ev).abs() < 0.005;
}

Color argbColor(int argb) => Color(argb & 0xFFFFFFFF);

String fmtTimeMs(int ms) {
  final sec = (ms < 0 ? 0 : ms) ~/ 1000;
  final h = sec ~/ 3600;
  final m = (sec % 3600) ~/ 60;
  final s = sec % 60;
  final ss = s.toString().padLeft(2, '0');
  if (h > 0) return '$h:${m.toString().padLeft(2, '0')}:$ss';
  return '$m:$ss';
}

List<double>? parseEqBandsCsv(String raw) {
  final parts = raw.split(',').map((s) => double.tryParse(s.trim())).toList();
  if (parts.length == 10 && parts.every((v) => v != null)) {
    return parts.map((v) => v!.clamp(-12.0, 12.0)).toList();
  }
  return null;
}

String formatEqBandsCsv(List<double> bands) =>
    bands.take(10).map((b) => b.clamp(-12.0, 12.0).toStringAsFixed(1)).join(',');

class RefItem {
  final String n;
  final String i;
  const RefItem({this.n = '', this.i = ''});
  factory RefItem.fromJson(Map<String, dynamic> j) =>
      RefItem(n: (j['n'] ?? '').toString(), i: (j['i'] ?? '').toString());
  Map<String, dynamic> toJson() => {'n': n, 'i': i};
}

class Song {
  final String v;
  final String t;
  final int d;
  final String th;
  final List<RefItem> a;
  final RefItem? al;
  final bool e;
  final bool vid;
  final String artistText;
  final String sourceChip;
  final String playerChip;
  final String extra;
  final double? bpm;
  final String keyName;
  final String camelot;
  final int camelotColor;

  const Song({
    this.v = '',
    this.t = '',
    this.d = 0,
    this.th = '',
    this.a = const [],
    this.al,
    this.e = false,
    this.vid = false,
    this.artistText = '',
    this.sourceChip = '',
    this.playerChip = '',
    this.extra = '',
    this.bpm,
    this.keyName = '',
    this.camelot = '',
    this.camelotColor = 0,
  });

  factory Song.fromJson(Map<String, dynamic> j) => Song(
        v: (j['v'] ?? '').toString(),
        t: (j['t'] ?? '').toString(),
        d: (j['d'] as num?)?.toInt() ?? 0,
        th: (j['th'] ?? '').toString(),
        a: (j['a'] as List?)
                ?.whereType<Map<String, dynamic>>()
                .map(RefItem.fromJson)
                .toList() ??
            const [],
        al: j['al'] is Map<String, dynamic>
            ? RefItem.fromJson(j['al'] as Map<String, dynamic>)
            : null,
        e: j['e'] == true,
        vid: j['vid'] == true,
        artistText: (j['artistText'] ?? '').toString(),
        sourceChip: (j['sourceChip'] ?? '').toString(),
        playerChip: (j['playerChip'] ?? '').toString(),
        extra: (j['extra'] ?? '').toString(),
        bpm: (j['bpm'] as num?)?.toDouble(),
        keyName: (j['key'] ?? '').toString(),
        camelot: (j['camelot'] ?? '').toString(),
        camelotColor: (j['camelotColor'] as num?)?.toInt() ?? 0,
      );

  Map<String, dynamic> toJson() => {
        'v': v,
        't': t,
        'd': d,
        'th': th,
        'a': a.map((x) => x.toJson()).toList(),
        if (al != null) 'al': al!.toJson(),
        'e': e,
        'vid': vid,
        'artistText': artistText,
        'sourceChip': sourceChip,
        'playerChip': playerChip,
        'extra': extra,
      };

  String get displayArtist {
    if (artistText.isNotEmpty) return artistText;
    if (a.isNotEmpty) return a.map((r) => r.n).join('、');
    return extra;
  }

  RefItem? get primaryArtistRef {
    for (final r in a) {
      if (r.i.isNotEmpty) return r;
    }
    return null;
  }

  bool get isLocal => v.startsWith('local:');
  bool get isSoundCloud => v.startsWith('sc:');

  TrackSourceKind get sourceKind {
    if (isLocal) return TrackSourceKind.local;
    if (isSoundCloud) return TrackSourceKind.soundCloud;
    if (vid || playerChip == 'YT' || sourceChip == 'YT') {
      return TrackSourceKind.yt;
    }
    return TrackSourceKind.ytm;
  }

  String get resolvedPlayerChip => switch (sourceKind) {
        TrackSourceKind.local => 'ローカル',
        TrackSourceKind.soundCloud => 'SoundCloud',
        TrackSourceKind.yt => 'YT',
        TrackSourceKind.ytm => 'YTM',
      };

  String get resolvedListChip => switch (sourceKind) {
        TrackSourceKind.local => 'ローカル',
        TrackSourceKind.soundCloud => 'SC',
        TrackSourceKind.yt => 'YT',
        TrackSourceKind.ytm => 'YTM',
      };
}

/// Source classification matching `:core` `TrackSource.Kind` (`Models.kt:58`, unit-tested).
enum TrackSourceKind { ytm, yt, soundCloud, local }

class MediaItem {
  final String kind;
  final String v;
  final String t;
  final int d;
  final String th;
  final List<RefItem> a;
  final RefItem? al;
  final bool e;
  final bool vid;
  final String artistText;
  final String sourceChip;
  final String playerChip;
  final String extra;
  final String browseId;
  final String params;
  final String title;
  final String subtitle;
  final String thumb;

  const MediaItem({
    this.kind = '',
    this.v = '',
    this.t = '',
    this.d = 0,
    this.th = '',
    this.a = const [],
    this.al,
    this.e = false,
    this.vid = false,
    this.artistText = '',
    this.sourceChip = '',
    this.playerChip = '',
    this.extra = '',
    this.browseId = '',
    this.params = '',
    this.title = '',
    this.subtitle = '',
    this.thumb = '',
  });

  factory MediaItem.fromJson(Map<String, dynamic> j) => MediaItem(
        kind: (j['kind'] ?? '').toString(),
        v: (j['v'] ?? '').toString(),
        t: (j['t'] ?? '').toString(),
        d: (j['d'] as num?)?.toInt() ?? 0,
        th: (j['th'] ?? '').toString(),
        a: (j['a'] as List?)
                ?.whereType<Map<String, dynamic>>()
                .map(RefItem.fromJson)
                .toList() ??
            const [],
        al: j['al'] is Map<String, dynamic>
            ? RefItem.fromJson(j['al'] as Map<String, dynamic>)
            : null,
        e: j['e'] == true,
        vid: j['vid'] == true,
        artistText: (j['artistText'] ?? '').toString(),
        sourceChip: (j['sourceChip'] ?? '').toString(),
        playerChip: (j['playerChip'] ?? '').toString(),
        extra: (j['extra'] ?? '').toString(),
        browseId: (j['browseId'] ?? '').toString(),
        params: (j['params'] ?? '').toString(),
        title: (j['title'] ?? '').toString(),
        subtitle: (j['subtitle'] ?? '').toString(),
        thumb: (j['thumb'] ?? '').toString(),
      );

  Song? get asSong => (kind == 'song' || v.isNotEmpty)
      ? Song(
          v: v,
          t: t.isNotEmpty ? t : title,
          d: d,
          th: th.isNotEmpty ? th : thumb,
          a: a,
          al: al,
          e: e,
          vid: vid,
          artistText: artistText,
          sourceChip: sourceChip,
          playerChip: playerChip,
          extra: extra,
        )
      : null;

  String get displayTitle => t.isNotEmpty ? t : title;
  String get displaySubtitle => artistText.isNotEmpty ? artistText : subtitle;
  String get displayThumb => th.isNotEmpty ? th : thumb;
}

class Shelf {
  final String title;
  final String strapline;
  final bool isSongList;
  final bool listStyle;
  final List<MediaItem> items;

  const Shelf({
    this.title = '',
    this.strapline = '',
    this.isSongList = false,
    this.listStyle = false,
    this.items = const [],
  });

  factory Shelf.fromJson(Map<String, dynamic> j) => Shelf(
        title: (j['title'] ?? '').toString(),
        strapline: (j['strapline'] ?? '').toString(),
        isSongList: j['isSongList'] == true,
        listStyle: j['listStyle'] == true,
        items: (j['items'] as List?)
                ?.whereType<Map<String, dynamic>>()
                .map(MediaItem.fromJson)
                .toList() ??
            const [],
      );
}

class MoodChip {
  final String title;
  final String params;
  final String browseId;
  const MoodChip({this.title = '', this.params = '', this.browseId = ''});
  factory MoodChip.fromJson(Map<String, dynamic> j) => MoodChip(
        title: (j['title'] ?? '').toString(),
        params: (j['params'] ?? '').toString(),
        browseId: (j['browseId'] ?? '').toString(),
      );
}

class HomeData {
  final List<MoodChip> chips;
  final List<Song> speedDial;
  final List<Shelf> shelves;
  const HomeData({
    this.chips = const [],
    this.speedDial = const [],
    this.shelves = const [],
  });
  factory HomeData.fromJson(Map<String, dynamic> j) => HomeData(
        chips: (j['chips'] as List?)
                ?.whereType<Map<String, dynamic>>()
                .map(MoodChip.fromJson)
                .toList() ??
            const [],
        speedDial: (j['speedDial'] as List?)
                ?.whereType<Map<String, dynamic>>()
                .map(Song.fromJson)
                .toList() ??
            const [],
        shelves: (j['shelves'] as List?)
                ?.whereType<Map<String, dynamic>>()
                .map(Shelf.fromJson)
                .toList() ??
            const [],
      );
}

class SearchData {
  final List<Shelf> shelves;
  final List<MediaItem> items;
  const SearchData({this.shelves = const [], this.items = const []});
  factory SearchData.fromJson(Map<String, dynamic> j) => SearchData(
        shelves: (j['shelves'] as List?)
                ?.whereType<Map<String, dynamic>>()
                .map(Shelf.fromJson)
                .toList() ??
            const [],
        items: (j['items'] as List?)
                ?.whereType<Map<String, dynamic>>()
                .map(MediaItem.fromJson)
                .toList() ??
            const [],
      );
}

class BrowseData {
  final String title;
  final String subtitle;
  final String secondSubtitle;
  final String description;
  final String thumb;
  final bool isArtist;
  final bool isAlbum;
  final List<Song> songs;
  final List<Shelf> shelves;

  const BrowseData({
    this.title = '',
    this.subtitle = '',
    this.secondSubtitle = '',
    this.description = '',
    this.thumb = '',
    this.isArtist = false,
    this.isAlbum = false,
    this.songs = const [],
    this.shelves = const [],
  });

  factory BrowseData.fromJson(Map<String, dynamic> j) => BrowseData(
        title: (j['title'] ?? '').toString(),
        subtitle: (j['subtitle'] ?? '').toString(),
        secondSubtitle: (j['secondSubtitle'] ?? '').toString(),
        description: (j['description'] ?? '').toString(),
        thumb: (j['thumb'] ?? '').toString(),
        isArtist: j['isArtist'] == true,
        isAlbum: j['isAlbum'] == true,
        songs: (j['songs'] as List?)
                ?.whereType<Map<String, dynamic>>()
                .map(Song.fromJson)
                .toList() ??
            const [],
        shelves: (j['shelves'] as List?)
                ?.whereType<Map<String, dynamic>>()
                .map(Shelf.fromJson)
                .toList() ??
            const [],
      );
}

class MixTransitionData {
  final int outStartMs;
  final int inStartMs;
  final int durationMs;
  final int curve; // 0=Fade, 1=Rise(Overlap), 2=Blend(Smooth), 3=Cut(Slam)
  final bool enabled;
  final int preset; // 0=Auto, 1=Fade, 2=Rise, 3=Blend, 4=Slam, 5=Wave, 6=Melt
  final int eqMode; // 0=Off, 1=End bass, 2=Center bass, 3=Smooth, 4=Start bass
  final int fxMode; // 0=Off, 1=Low pass, 2=High pass, 3=Echo fade
  final int bars;
  final bool beatSnap;
  final int tempoMode; // 0=Off, 1=AUTO_NEAR, 2=AUTO_WIDE, 3=DIRECT_BPM, 4=CUSTOM
  final double outSpeed;
  final double inSpeed;

  const MixTransitionData({
    this.outStartMs = -1,
    this.inStartMs = 0,
    this.durationMs = 6000,
    this.curve = 1,
    this.enabled = true,
    this.preset = 0,
    this.eqMode = 1,
    this.fxMode = 0,
    this.bars = 4,
    this.beatSnap = true,
    this.tempoMode = 2,
    this.outSpeed = 1.0,
    this.inSpeed = 1.0,
  });

  MixTransitionData copyWith({
    int? outStartMs,
    int? inStartMs,
    int? durationMs,
    int? curve,
    bool? enabled,
    int? preset,
    int? eqMode,
    int? fxMode,
    int? bars,
    bool? beatSnap,
    int? tempoMode,
    double? outSpeed,
    double? inSpeed,
  }) =>
      MixTransitionData(
        outStartMs: outStartMs ?? this.outStartMs,
        inStartMs: inStartMs ?? this.inStartMs,
        durationMs: durationMs ?? this.durationMs,
        curve: curve ?? this.curve,
        enabled: enabled ?? this.enabled,
        preset: preset ?? this.preset,
        eqMode: eqMode ?? this.eqMode,
        fxMode: fxMode ?? this.fxMode,
        bars: bars ?? this.bars,
        beatSnap: beatSnap ?? this.beatSnap,
        tempoMode: tempoMode ?? this.tempoMode,
        outSpeed: outSpeed ?? this.outSpeed,
        inSpeed: inSpeed ?? this.inSpeed,
      );

  factory MixTransitionData.fromJson(Map<String, dynamic> j) =>
      MixTransitionData(
        outStartMs: (j['out'] as num?)?.toInt() ?? -1,
        inStartMs: ((j['in'] as num?)?.toInt() ?? 0).clamp(0, 1 << 30),
        durationMs: ((j['dur'] as num?)?.toInt() ?? 6000).clamp(300, 24000),
        curve: ((j['curve'] as num?)?.toInt() ?? 1).clamp(0, 3),
        enabled: j['on'] != false,
        preset: ((j['pre'] as num?)?.toInt() ?? 0).clamp(0, 6),
        eqMode: ((j['eq'] as num?)?.toInt() ?? 0).clamp(0, 4),
        fxMode: ((j['fx'] as num?)?.toInt() ?? 0).clamp(0, 3),
        bars: ((j['bars'] as num?)?.toInt() ?? 4).clamp(1, 12),
        beatSnap: j['snap'] != false,
        tempoMode: ((j['tmode'] as num?)?.toInt() ?? (j['bpm'] == false ? 0 : 2))
            .clamp(0, 4),
        outSpeed: ((j['ospd'] as num?)?.toDouble() ?? 1.0).clamp(0.5, 2.0),
        inSpeed: ((j['ispd'] as num?)?.toDouble() ?? 1.0).clamp(0.5, 2.0),
      );

  Map<String, dynamic> toJson() => {
        'out': outStartMs,
        'in': inStartMs,
        'dur': durationMs,
        'curve': curve,
        'bpm': tempoMode != 0,
        'on': enabled,
        'pre': preset,
        'eq': eqMode,
        'fx': fxMode,
        'bars': bars,
        'snap': beatSnap,
        'tmode': tempoMode,
        'ospd': outSpeed,
        'ispd': inSpeed,
      };
}

class MixCompatInfo {
  final int level;
  final String label;
  const MixCompatInfo({this.level = 0, this.label = ''});
  factory MixCompatInfo.fromJson(Map<String, dynamic> j) => MixCompatInfo(
        level: (j['level'] as num?)?.toInt() ?? 0,
        label: (j['label'] ?? '').toString(),
      );
}

class SetlistItem {
  final String id;
  final String name;
  final int count;
  final int activeMixCount;
  final List<Song> songs;
  final Map<int, MixTransitionData> transitions;
  final Map<int, MixCompatInfo> compat;

  const SetlistItem({
    this.id = '',
    this.name = '',
    this.count = 0,
    this.activeMixCount = 0,
    this.songs = const [],
    this.transitions = const {},
    this.compat = const {},
  });

  factory SetlistItem.fromJson(Map<String, dynamic> j) {
    final trMap = <int, MixTransitionData>{};
    final rawTr = j['transitions'];
    if (rawTr is Map) {
      rawTr.forEach((k, v) {
        final idx = int.tryParse(k.toString());
        if (idx != null && v is Map<String, dynamic>) {
          trMap[idx] = MixTransitionData.fromJson(v);
        }
      });
    }
    final cmpMap = <int, MixCompatInfo>{};
    final rawCmp = j['compat'];
    if (rawCmp is Map) {
      rawCmp.forEach((k, v) {
        final idx = int.tryParse(k.toString());
        if (idx != null && v is Map<String, dynamic>) {
          cmpMap[idx] = MixCompatInfo.fromJson(v);
        }
      });
    }
    final sList = (j['songs'] as List?)
            ?.whereType<Map<String, dynamic>>()
            .map(Song.fromJson)
            .toList() ??
        const [];
    return SetlistItem(
      id: (j['id'] ?? '').toString(),
      name: (j['name'] ?? '').toString(),
      count: (j['count'] as num?)?.toInt() ?? sList.length,
      activeMixCount: (j['activeMixCount'] as num?)?.toInt() ??
          trMap.values.where((t) => t.enabled).length,
      songs: sList,
      transitions: trMap,
      compat: cmpMap,
    );
  }
}

class LibraryData {
  final List<MediaItem> ytmPlaylists;
  final List<MediaItem> ytmAlbums;
  final List<MediaItem> ytmArtists;
  final List<Song> ytmLiked;
  final List<MediaItem> scPlaylists;
  final List<Song> scLiked;
  final List<Song> localSongs;
  final List<Song> history;
  final List<SetlistItem> setlists;

  const LibraryData({
    this.ytmPlaylists = const [],
    this.ytmAlbums = const [],
    this.ytmArtists = const [],
    this.ytmLiked = const [],
    this.scPlaylists = const [],
    this.scLiked = const [],
    this.localSongs = const [],
    this.history = const [],
    this.setlists = const [],
  });

  factory LibraryData.fromJson(Map<String, dynamic> j) => LibraryData(
        ytmPlaylists: (j['ytmPlaylists'] as List?)
                ?.whereType<Map<String, dynamic>>()
                .map(MediaItem.fromJson)
                .toList() ??
            const [],
        ytmAlbums: (j['ytmAlbums'] as List?)
                ?.whereType<Map<String, dynamic>>()
                .map(MediaItem.fromJson)
                .toList() ??
            const [],
        ytmArtists: (j['ytmArtists'] as List?)
                ?.whereType<Map<String, dynamic>>()
                .map(MediaItem.fromJson)
                .toList() ??
            const [],
        ytmLiked: (j['ytmLiked'] as List?)
                ?.whereType<Map<String, dynamic>>()
                .map(Song.fromJson)
                .toList() ??
            const [],
        scPlaylists: (j['scPlaylists'] as List?)
                ?.whereType<Map<String, dynamic>>()
                .map(MediaItem.fromJson)
                .toList() ??
            const [],
        scLiked: (j['scLiked'] as List?)
                ?.whereType<Map<String, dynamic>>()
                .map(Song.fromJson)
                .toList() ??
            const [],
        localSongs: (j['localSongs'] as List?)
                ?.whereType<Map<String, dynamic>>()
                .map(Song.fromJson)
                .toList() ??
            const [],
        history: (j['history'] as List?)
                ?.whereType<Map<String, dynamic>>()
                .map(Song.fromJson)
                .toList() ??
            const [],
        setlists: (j['setlists'] as List?)
                ?.whereType<Map<String, dynamic>>()
                .map(SetlistItem.fromJson)
                .toList() ??
            const [],
      );
}

class BpmInfo {
  final double value;
  final bool isEst;
  final bool isLiveAudio;
  final bool hasTimeline;
  final String rangeSummary;
  final String key;
  final String camelot;
  final String sourceLabel;
  final String caution;

  const BpmInfo({
    this.value = 0,
    this.isEst = false,
    this.isLiveAudio = false,
    this.hasTimeline = false,
    this.rangeSummary = '',
    this.key = '',
    this.camelot = '',
    this.sourceLabel = '',
    this.caution = '',
  });

  factory BpmInfo.fromJson(Map<String, dynamic> j) => BpmInfo(
        value: (j['value'] as num?)?.toDouble() ?? 0,
        isEst: j['isEst'] == true,
        isLiveAudio: j['isLiveAudio'] == true,
        hasTimeline: j['hasTimeline'] == true,
        rangeSummary: (j['rangeSummary'] ?? '').toString(),
        key: (j['key'] ?? '').toString(),
        camelot: (j['camelot'] ?? '').toString(),
        sourceLabel: (j['sourceLabel'] ?? '').toString(),
        caution: (j['caution'] ?? '').toString(),
      );
}

class LyricLine {
  final int s;
  final int e;
  final String t;
  const LyricLine({this.s = 0, this.e = 0, this.t = ''});
  factory LyricLine.fromJson(Map<String, dynamic> j) => LyricLine(
        s: (j['s'] as num?)?.toInt() ?? 0,
        e: (j['e'] as num?)?.toInt() ?? 0,
        t: (j['t'] ?? '').toString(),
      );
}

class LyricsInfo {
  final bool synced;
  final String formatLabel;
  final String plainText;
  final String footer;
  final bool subeanaStyle;
  final List<LyricLine> lines;

  const LyricsInfo({
    this.synced = false,
    this.formatLabel = '',
    this.plainText = '',
    this.footer = '',
    this.subeanaStyle = false,
    this.lines = const [],
  });

  factory LyricsInfo.fromJson(Map<String, dynamic> j) => LyricsInfo(
        synced: j['synced'] == true,
        formatLabel: (j['formatLabel'] ?? '').toString(),
        plainText: (j['plainText'] ?? '').toString(),
        footer: (j['footer'] ?? '').toString(),
        subeanaStyle: j['subeanaStyle'] == true,
        lines: (j['lines'] as List?)
                ?.whereType<Map<String, dynamic>>()
                .map(LyricLine.fromJson)
                .toList() ??
            const [],
      );
}

class EqPresetInfo {
  final int id;
  final String name;
  final int color;
  final int colorIdx;
  final List<double> bands;
  const EqPresetInfo({
    this.id = 0,
    this.name = '',
    this.color = 0,
    this.colorIdx = 0,
    this.bands = const [],
  });
  factory EqPresetInfo.fromJson(Map<String, dynamic> j) => EqPresetInfo(
        id: (j['id'] as num?)?.toInt() ?? 0,
        name: (j['name'] ?? '').toString(),
        color: (j['color'] as num?)?.toInt() ?? 0,
        colorIdx: (j['colorIdx'] as num?)?.toInt() ?? 0,
        bands: (j['bands'] as List?)
                ?.map((e) => (e as num).toDouble())
                .toList() ??
            const [],
      );
}

class SavedYtmAccount {
  final String id;
  final String name;
  final String handle;
  final String photo;
  const SavedYtmAccount({
    this.id = '',
    this.name = '',
    this.handle = '',
    this.photo = '',
  });
  factory SavedYtmAccount.fromJson(Map<String, dynamic> j) => SavedYtmAccount(
        id: (j['id'] ?? '').toString(),
        name: (j['name'] ?? '').toString(),
        handle: (j['handle'] ?? '').toString(),
        photo: (j['photo'] ?? '').toString(),
      );
}

class AuthInfo {
  final bool ytmLoggedIn;
  final String ytmName;
  final String ytmHandle;
  final String ytmPhoto;
  final bool ytmStarting;
  final String ytmPendingCode;
  final String ytmPendingUrl;
  final String ytmError;
  final List<SavedYtmAccount> ytmAccounts;
  final bool scLoggedIn;
  final String scName;
  final String scAvatar;
  final bool scPending;
  final String scStatus;
  final String scError;

  const AuthInfo({
    this.ytmLoggedIn = false,
    this.ytmName = '',
    this.ytmHandle = '',
    this.ytmPhoto = '',
    this.ytmStarting = false,
    this.ytmPendingCode = '',
    this.ytmPendingUrl = '',
    this.ytmError = '',
    this.ytmAccounts = const [],
    this.scLoggedIn = false,
    this.scName = '',
    this.scAvatar = '',
    this.scPending = false,
    this.scStatus = '',
    this.scError = '',
  });

  factory AuthInfo.fromJson(Map<String, dynamic> j) => AuthInfo(
        ytmLoggedIn: j['ytmLoggedIn'] == true,
        ytmName: (j['ytmName'] ?? '').toString(),
        ytmHandle: (j['ytmHandle'] ?? '').toString(),
        ytmPhoto: (j['ytmPhoto'] ?? '').toString(),
        ytmStarting: j['ytmStarting'] == true,
        ytmPendingCode: (j['ytmPendingCode'] ?? '').toString(),
        ytmPendingUrl: (j['ytmPendingUrl'] ?? '').toString(),
        ytmError: (j['ytmError'] ?? '').toString(),
        ytmAccounts: (j['ytmAccounts'] as List?)
                ?.whereType<Map<String, dynamic>>()
                .map(SavedYtmAccount.fromJson)
                .toList() ??
            const [],
        scLoggedIn: j['scLoggedIn'] == true,
        scName: (j['scName'] ?? '').toString(),
        scAvatar: (j['scAvatar'] ?? '').toString(),
        scPending: j['scPending'] == true,
        scStatus: (j['scStatus'] ?? '').toString(),
        scError: (j['scError'] ?? '').toString(),
      );
}

class DiscordInfo {
  final String status;
  final bool active;
  const DiscordInfo({this.status = '', this.active = false});
  factory DiscordInfo.fromJson(Map<String, dynamic> j) => DiscordInfo(
        status: (j['status'] ?? '').toString(),
        active: j['active'] == true,
      );
}

class UpdateInfo {
  final String status;
  final String tag;
  final String name;
  final String notes;
  final String htmlUrl;
  final String assetUrl;
  final String assetName;
  final int assetSizeBytes;
  final String latest;
  final String error;

  const UpdateInfo({
    this.status = '',
    this.tag = '',
    this.name = '',
    this.notes = '',
    this.htmlUrl = '',
    this.assetUrl = '',
    this.assetName = '',
    this.assetSizeBytes = 0,
    this.latest = '',
    this.error = '',
  });

  factory UpdateInfo.fromJson(Map<String, dynamic> j) => UpdateInfo(
        status: (j['status'] ?? '').toString(),
        tag: (j['tag'] ?? '').toString(),
        name: (j['name'] ?? '').toString(),
        notes: (j['notes'] ?? '').toString(),
        htmlUrl: (j['htmlUrl'] ?? '').toString(),
        assetUrl: (j['assetUrl'] ?? '').toString(),
        assetName: (j['assetName'] ?? '').toString(),
        assetSizeBytes: (j['assetSizeBytes'] as num?)?.toInt() ?? 0,
        latest: (j['latest'] ?? '').toString(),
        error: (j['error'] ?? '').toString(),
      );
}

class PrefsData {
  final int appTheme;
  final int playerArtTheme;
  final int playerCtrlTheme;
  final int themeMode;
  final int seed;
  final bool dynPlayer;
  final bool blur;
  final bool seekWaveform;
  final int seekWaveformPos;
  final bool spectrumEnabled;
  final int spectrumLayout;
  final bool spectrumMotionBlur;
  final int spectrumDensity;
  final int spectrumGap;
  final int spectrumHeight;
  final int spectrumOpacity;
  final int spectrumSmoothPct;
  final bool spectrumAdvanced;
  final int homeCategoryBg;
  final int speedDialRows;
  final int speedDialMask;
  final bool dseeEnabled;
  final int dseeMode;
  final bool eqEnabled;
  final int eqPreset;
  final String eqCustomBands;
  final bool eqCurveMode;
  final bool normalizeAudio;
  final bool skipOutroSilence;
  final int seekStepSec;
  final bool localMediaEnabled;
  final int serviceMode;
  final int singleService;
  final bool showSourceChip;
  final bool lyricsCenterAlign;
  final int lyricsFontSize;
  final bool dcRpc;
  final int dcActMode;
  final String dcActName;
  final bool dcShowArt;
  final bool dcShowTitle;
  final bool dcShowArtist;
  final bool dcShowAlbum;
  final bool dcShowTs;
  final bool dcBtnYtm;
  final bool dcBtnSc;
  final bool autoUpdateCheck;
  final bool stopOnTaskKill;
  final bool setupDone;
  final String lastAppVersion;
  final bool desktopShowTabLabels;
  final bool desktopAlwaysCompactDock;
  final bool desktopWmManaged;
  final int desktopUiScaleIdx;
  final double desktopUiScale;
  final bool desktopEvForegroundInvertDots;
  final bool desktopConfirmClosePlaying;
  final bool desktopMotionBlur;

  const PrefsData({
    this.appTheme = 0,
    this.playerArtTheme = 0,
    this.playerCtrlTheme = 0,
    this.themeMode = 2,
    this.seed = 0xFF6750A4,
    this.dynPlayer = true,
    this.blur = true,
    this.seekWaveform = false,
    this.seekWaveformPos = 2,
    this.spectrumEnabled = false,
    this.spectrumLayout = 0,
    this.spectrumMotionBlur = false,
    this.spectrumDensity = 48,
    this.spectrumGap = 50,
    this.spectrumHeight = 82,
    this.spectrumOpacity = 55,
    this.spectrumSmoothPct = 20,
    this.spectrumAdvanced = false,
    this.homeCategoryBg = 2,
    this.speedDialRows = 2,
    this.speedDialMask = 7,
    this.dseeEnabled = false,
    this.dseeMode = 0,
    this.eqEnabled = false,
    this.eqPreset = 0,
    this.eqCustomBands = '',
    this.eqCurveMode = false,
    this.normalizeAudio = true,
    this.skipOutroSilence = true,
    this.seekStepSec = 5,
    this.localMediaEnabled = false,
    this.serviceMode = 1,
    this.singleService = 0,
    this.showSourceChip = true,
    this.lyricsCenterAlign = false,
    this.lyricsFontSize = 1,
    this.dcRpc = true,
    this.dcActMode = 0,
    this.dcActName = '',
    this.dcShowArt = true,
    this.dcShowTitle = true,
    this.dcShowArtist = true,
    this.dcShowAlbum = true,
    this.dcShowTs = true,
    this.dcBtnYtm = true,
    this.dcBtnSc = true,
    this.autoUpdateCheck = true,
    this.stopOnTaskKill = true,
    this.setupDone = false,
    this.lastAppVersion = '',
    this.desktopShowTabLabels = true,
    this.desktopAlwaysCompactDock = false,
    this.desktopWmManaged = false,
    this.desktopUiScaleIdx = 1,
    this.desktopUiScale = 1.15,
    this.desktopEvForegroundInvertDots = false,
    this.desktopConfirmClosePlaying = true,
    this.desktopMotionBlur = true,
  });

  static double _resolveUiScale(Map<String, dynamic> j) {
    final raw = (j['desktop_ui_scale'] as num?)?.toDouble();
    if (raw != null && raw.isFinite) return raw.clamp(0.85, 1.40);
    return switch ((j['desktop_ui_scale_idx'] as num?)?.toInt() ?? 1) {
      0 => 1.04,
      2 => 1.26,
      _ => 1.15,
    };
  }

  factory PrefsData.fromJson(Map<String, dynamic> j) => PrefsData(
        appTheme: (j['app_theme'] as num?)?.toInt() ?? 0,
        playerArtTheme:
            ((j['player_art_theme'] as num?)?.toInt() ?? 0).clamp(0, 3),
        playerCtrlTheme:
            ((j['player_ctrl_theme'] as num?)?.toInt() ?? 0).clamp(0, 3),
        themeMode: (j['theme_mode'] as num?)?.toInt() ?? 2,
        seed: (j['seed'] as num?)?.toInt() ?? 0xFF6750A4,
        dynPlayer: j['dyn_player'] != false,
        blur: j['blur'] != false,
        seekWaveform: j['seek_waveform'] == true,
        seekWaveformPos: (j['seek_waveform_pos'] as num?)?.toInt() ?? 2,
        spectrumEnabled: j['spectrum_enabled'] == true,
        spectrumLayout: (j['spectrum_layout'] as num?)?.toInt() ?? 0,
        spectrumMotionBlur: j['spectrum_motion_blur'] == true,
        spectrumDensity: ((j['spectrum_density'] as num?)?.toInt() ?? 48).clamp(16, 96),
        spectrumGap: ((j['spectrum_gap'] as num?)?.toInt() ?? 50).clamp(10, 85),
        spectrumHeight: ((j['spectrum_height'] as num?)?.toInt() ?? 82).clamp(25, 100),
        spectrumOpacity: ((j['spectrum_opacity'] as num?)?.toInt() ?? 55).clamp(15, 100),
        spectrumSmoothPct: ((j['spectrum_smooth_pct'] as num?)?.toInt() ?? 20).clamp(0, 100),
        spectrumAdvanced: j['spectrum_advanced'] == true,
        homeCategoryBg: (j['home_category_bg'] as num?)?.toInt() ?? 2,
        speedDialRows: (j['speed_dial_rows'] as num?)?.toInt() ?? 2,
        speedDialMask: (j['speed_dial_mask'] as num?)?.toInt() ?? 7,
        dseeEnabled: j['dsee_enabled'] == true,
        dseeMode: (j['dsee_mode'] as num?)?.toInt() ?? 0,
        eqEnabled: j['eq_enabled'] == true,
        eqPreset: (j['eq_preset'] as num?)?.toInt() ?? 0,
        eqCustomBands: (j['eq_custom_bands'] ?? '').toString(),
        eqCurveMode: j['eq_curve_mode'] == true,
        normalizeAudio: j['normalize_audio'] != false,
        skipOutroSilence: j['skip_outro_silence'] != false,
        seekStepSec: (j['seek_step_sec'] as num?)?.toInt() ?? 5,
        localMediaEnabled: j['local_media_enabled'] == true,
        serviceMode: (j['service_mode'] as num?)?.toInt() ?? 1,
        singleService: (j['single_service'] as num?)?.toInt() ?? 0,
        showSourceChip: j['show_source_chip'] != false,
        lyricsCenterAlign: j['lyrics_center_align'] == true,
        lyricsFontSize: (j['lyrics_font_size'] as num?)?.toInt() ?? 1,
        dcRpc: j['dc_rpc'] != false,
        dcActMode: (j['dc_act_mode'] as num?)?.toInt() ?? 0,
        dcActName: (j['dc_act_name'] ?? '').toString(),
        dcShowArt: j['dc_show_art'] != false,
        dcShowTitle: j['dc_show_title'] != false,
        dcShowArtist: j['dc_show_artist'] != false,
        dcShowAlbum: j['dc_show_album'] != false,
        dcShowTs: j['dc_show_ts'] != false,
        dcBtnYtm: j['dc_btn_ytm'] != false,
        dcBtnSc: j['dc_btn_sc'] != false,
        autoUpdateCheck: j['auto_update_check'] != false,
        stopOnTaskKill: j['stop_on_task_kill'] != false,
        setupDone: j['setup_done'] == true,
        lastAppVersion: (j['last_app_version'] ?? '').toString(),
        desktopShowTabLabels: j['desktop_show_tab_labels'] != false,
        desktopAlwaysCompactDock: j['desktop_always_compact_dock'] == true,
        desktopWmManaged: j['desktop_wm_managed'] == true,
        desktopUiScaleIdx: (j['desktop_ui_scale_idx'] as num?)?.toInt() ?? 1,
        desktopUiScale: _resolveUiScale(j),
        desktopEvForegroundInvertDots:
            j['desktop_ev_foreground_invert_dots'] == true,
        desktopConfirmClosePlaying:
            j['desktop_confirm_close_playing'] != false,
        desktopMotionBlur: j['desktop_motion_blur'] != false,
      );
}

class SonivaScheme {
  final bool dark;
  final Color primary;
  final Color onPrimary;
  final Color primaryContainer;
  final Color onPrimaryContainer;
  final Color secondary;
  final Color secondaryContainer;
  final Color onSecondaryContainer;
  final Color tertiary;
  final Color tertiaryContainer;
  final Color onTertiaryContainer;
  final Color surface;
  final Color surfaceLowest;
  final Color surfaceLow;
  final Color surfaceContainer;
  final Color surfaceHigh;
  final Color surfaceHighest;
  final Color onSurface;
  final Color onSurfaceVariant;
  final Color outline;
  final Color outlineVariant;
  final Color inverseSurface;
  final Color inverseOnSurface;
  final Color error;
  final Color onError;
  final AppThemeWeights style;
  final PlayerThemeWeights artStyle;
  final PlayerThemeWeights ctrlStyle;

  const SonivaScheme({
    this.dark = true,
    this.primary = const Color(0xFFD0BCFF),
    this.onPrimary = const Color(0xFF381E72),
    this.primaryContainer = const Color(0xFF4F378B),
    this.onPrimaryContainer = const Color(0xFFEADDFF),
    this.secondary = const Color(0xFFCCC2DC),
    this.secondaryContainer = const Color(0xFF4A4458),
    this.onSecondaryContainer = const Color(0xFFE8DEF8),
    this.tertiary = const Color(0xFFEFB8C8),
    this.tertiaryContainer = const Color(0xFF633B48),
    this.onTertiaryContainer = const Color(0xFFFFD8E4),
    this.surface = const Color(0xFF141218),
    this.surfaceLowest = const Color(0xFF0F0D13),
    this.surfaceLow = const Color(0xFF1D1B20),
    this.surfaceContainer = const Color(0xFF211F26),
    this.surfaceHigh = const Color(0xFF2B2930),
    this.surfaceHighest = const Color(0xFF36343B),
    this.onSurface = const Color(0xFFE6E0E9),
    this.onSurfaceVariant = const Color(0xFFCAC4D0),
    this.outline = const Color(0xFF938F99),
    this.outlineVariant = const Color(0xFF49454F),
    this.inverseSurface = const Color(0xFFE6E0E9),
    this.inverseOnSurface = const Color(0xFF313033),
    this.error = const Color(0xFFF2B8B5),
    this.onError = const Color(0xFF601410),
    this.style = const AppThemeWeights(),
    this.artStyle = const PlayerThemeWeights(),
    this.ctrlStyle = const PlayerThemeWeights(),
  });

  factory SonivaScheme.fromJson(Map<String, dynamic> j) => SonivaScheme(
        dark: j['dark'] != false,
        primary: argbColor((j['primary'] as num?)?.toInt() ?? 0xFFD0BCFF),
        onPrimary: argbColor((j['onPrimary'] as num?)?.toInt() ?? 0xFF381E72),
        primaryContainer:
            argbColor((j['primaryContainer'] as num?)?.toInt() ?? 0xFF4F378B),
        onPrimaryContainer: argbColor(
            (j['onPrimaryContainer'] as num?)?.toInt() ?? 0xFFEADDFF),
        secondary: argbColor((j['secondary'] as num?)?.toInt() ?? 0xFFCCC2DC),
        secondaryContainer: argbColor(
            (j['secondaryContainer'] as num?)?.toInt() ?? 0xFF4A4458),
        onSecondaryContainer: argbColor(
            (j['onSecondaryContainer'] as num?)?.toInt() ?? 0xFFE8DEF8),
        tertiary: argbColor((j['tertiary'] as num?)?.toInt() ?? 0xFFEFB8C8),
        tertiaryContainer: argbColor(
            (j['tertiaryContainer'] as num?)?.toInt() ?? 0xFF633B48),
        onTertiaryContainer: argbColor(
            (j['onTertiaryContainer'] as num?)?.toInt() ?? 0xFFFFD8E4),
        surface: argbColor((j['surface'] as num?)?.toInt() ?? 0xFF141218),
        surfaceLowest: argbColor(
            (j['surfaceContainerLowest'] as num?)?.toInt() ?? 0xFF0F0D13),
        surfaceLow: argbColor(
            (j['surfaceContainerLow'] as num?)?.toInt() ?? 0xFF1D1B20),
        surfaceContainer: argbColor(
            (j['surfaceContainer'] as num?)?.toInt() ?? 0xFF211F26),
        surfaceHigh: argbColor(
            (j['surfaceContainerHigh'] as num?)?.toInt() ?? 0xFF2B2930),
        surfaceHighest: argbColor(
            (j['surfaceContainerHighest'] as num?)?.toInt() ?? 0xFF36343B),
        onSurface: argbColor((j['onSurface'] as num?)?.toInt() ?? 0xFFE6E0E9),
        onSurfaceVariant:
            argbColor((j['onSurfaceVariant'] as num?)?.toInt() ?? 0xFFCAC4D0),
        outline: argbColor((j['outline'] as num?)?.toInt() ?? 0xFF938F99),
        outlineVariant:
            argbColor((j['outlineVariant'] as num?)?.toInt() ?? 0xFF49454F),
        inverseSurface: argbColor(
            (j['inverseSurface'] as num?)?.toInt() ?? 0xFFE6E0E9),
        inverseOnSurface: argbColor(
            (j['inverseOnSurface'] as num?)?.toInt() ?? 0xFF313033),
        error: argbColor((j['error'] as num?)?.toInt() ?? 0xFFF2B8B5),
        onError: argbColor((j['onError'] as num?)?.toInt() ?? 0xFF601410),
        style: AppThemeWeights.forTheme((j['appTheme'] as num?)?.toInt() ?? 0),
        artStyle:
            PlayerThemeWeights.forTheme((j['artTheme'] as num?)?.toInt() ?? 0),
        ctrlStyle:
            PlayerThemeWeights.forTheme((j['ctrlTheme'] as num?)?.toInt() ?? 0),
      );

  static SonivaScheme lerp(SonivaScheme a, SonivaScheme b, double t) {
    final tc = t.clamp(0.0, 1.0);
    return SonivaScheme(
      dark: tc >= 0.5 ? b.dark : a.dark,
      primary: Color.lerp(a.primary, b.primary, tc)!,
      onPrimary: Color.lerp(a.onPrimary, b.onPrimary, tc)!,
      primaryContainer: Color.lerp(a.primaryContainer, b.primaryContainer, tc)!,
      onPrimaryContainer:
          Color.lerp(a.onPrimaryContainer, b.onPrimaryContainer, tc)!,
      secondary: Color.lerp(a.secondary, b.secondary, tc)!,
      secondaryContainer:
          Color.lerp(a.secondaryContainer, b.secondaryContainer, tc)!,
      onSecondaryContainer:
          Color.lerp(a.onSecondaryContainer, b.onSecondaryContainer, tc)!,
      tertiary: Color.lerp(a.tertiary, b.tertiary, tc)!,
      tertiaryContainer:
          Color.lerp(a.tertiaryContainer, b.tertiaryContainer, tc)!,
      onTertiaryContainer:
          Color.lerp(a.onTertiaryContainer, b.onTertiaryContainer, tc)!,
      surface: Color.lerp(a.surface, b.surface, tc)!,
      surfaceLowest: Color.lerp(a.surfaceLowest, b.surfaceLowest, tc)!,
      surfaceLow: Color.lerp(a.surfaceLow, b.surfaceLow, tc)!,
      surfaceContainer: Color.lerp(a.surfaceContainer, b.surfaceContainer, tc)!,
      surfaceHigh: Color.lerp(a.surfaceHigh, b.surfaceHigh, tc)!,
      surfaceHighest: Color.lerp(a.surfaceHighest, b.surfaceHighest, tc)!,
      onSurface: Color.lerp(a.onSurface, b.onSurface, tc)!,
      onSurfaceVariant: Color.lerp(a.onSurfaceVariant, b.onSurfaceVariant, tc)!,
      outline: Color.lerp(a.outline, b.outline, tc)!,
      outlineVariant: Color.lerp(a.outlineVariant, b.outlineVariant, tc)!,
      inverseSurface: Color.lerp(a.inverseSurface, b.inverseSurface, tc)!,
      inverseOnSurface: Color.lerp(a.inverseOnSurface, b.inverseOnSurface, tc)!,
      error: Color.lerp(a.error, b.error, tc)!,
      onError: Color.lerp(a.onError, b.onError, tc)!,
      style: AppThemeWeights.lerp(a.style, b.style, tc),
      artStyle: PlayerThemeWeights.lerp(a.artStyle, b.artStyle, tc),
      ctrlStyle: PlayerThemeWeights.lerp(a.ctrlStyle, b.ctrlStyle, tc),
    );
  }

  /// Everything's fixed signal-red accent (`#D71921`) blended smoothly with `primary`.
  Color get signalAccent => Color.lerp(primary, kNothingRed, style.ev)!;

  /// Theme-adapted card radius (`Material 26 / Solid 18 / Graphite 16 / Everything 14`).
  double get cardRadius =>
      26.0 * style.mat + 18.0 * style.sol + 16.0 * style.gr + 14.0 * style.ev;

  /// Theme-adapted inner control/button radius (`Material 99 / Solid 13 / Graphite 11 / Everything 9`).
  double get buttonRadius =>
      99.0 * style.mat + 13.0 * style.sol + 11.0 * style.gr + 9.0 * style.ev;

  /// Theme-adapted chip/filter pill radius (`Material 99 / Solid 99 / Graphite 10 / Everything 8`).
  double get pillRadius =>
      99.0 * style.mat + 99.0 * style.sol + 10.0 * style.gr + 8.0 * style.ev;

  /// Theme-adapted search bar radius (`Material 26 / Solid 13 / Graphite 13 / Everything 10`).
  double get searchRadius =>
      26.0 * style.mat + 13.0 * style.sol + 13.0 * style.gr + 10.0 * style.ev;

  /// Exact mobile `NavBar` 4-theme floating dock capsule fill.
  Color dockFill({bool isPlaybar = false}) {
    final matCol = Color.lerp(
      surfaceHigh,
      isPlaybar ? primaryContainer : surfaceContainer,
      isPlaybar ? (dark ? 0.30 : 0.18) : 0.28,
    )!;
    final solCol = Color.lerp(surfaceLow, surfaceHigh, dark ? 0.45 : 0.55)!;
    final grCol = dark ? const Color(0xFF151515) : const Color(0xFFF0F0F0);
    final evCol = dark ? const Color(0xFF141417) : const Color(0xFFF0F0F4);
    final c1 = Color.lerp(matCol, solCol, style.sol)!;
    final c2 = Color.lerp(c1, grCol, style.gr)!;
    return Color.lerp(c2, evCol, style.ev)!;
  }

  /// Exact mobile `NavBar` 4-theme floating active tab pill fill.
  Color get tabPillFill {
    final matCol = secondaryContainer;
    final solCol = Color.lerp(
      dark ? const Color(0xFF34343A) : const Color(0xFFE6E6EC),
      primary,
      dark ? 0.28 : 0.20,
    )!;
    final grCol = Color.lerp(
      dark ? const Color(0xFF252525) : const Color(0xFFE6E6E6),
      primary,
      dark ? 0.22 : 0.14,
    )!;
    final evCol = inverseSurface;
    final c1 = Color.lerp(matCol, solCol, style.sol)!;
    final c2 = Color.lerp(c1, grCol, style.gr)!;
    return Color.lerp(c2, evCol, style.ev)!;
  }

  /// Active tab foreground matching `tabPillFill` across all 4 themes.
  Color get tabActiveFg {
    final cleanFg = primary;
    final c1 = Color.lerp(onSecondaryContainer, cleanFg, (style.sol + style.gr).clamp(0.0, 1.0))!;
    return Color.lerp(c1, inverseOnSurface, style.ev)!;
  }

  /// Exact mobile `HomeCategoryBg.cardFillColor` blended across all 4 themes.
  Color homeCategoryFill(int bgMode, {bool fallbackToContainer = false}) {
    if (bgMode == 2) {
      return dark ? const Color(0xFF1A1B1F) : const Color(0xFFEDEEF2);
    }
    if (bgMode == 1) {
      final matSolCol = Color.lerp(
        surfaceContainer,
        primaryContainer,
        dark ? 0.38 : 0.42,
      )!;
      final grCol = Color.lerp(
        surfaceContainer,
        primary,
        dark ? 0.14 : 0.09,
      )!;
      final evCol = dark ? const Color(0xFF1A1A1E) : const Color(0xFFEFEFF2);
      final c1 = Color.lerp(matSolCol, grCol, style.gr)!;
      return Color.lerp(c1, evCol, style.ev)!;
    }
    return fallbackToContainer ? surfaceContainer : surface;
  }

  bool approxEq(SonivaScheme o) =>
      dark == o.dark &&
      style.approxEq(o.style) &&
      artStyle.approxEq(o.artStyle) &&
      ctrlStyle.approxEq(o.ctrlStyle) &&
      primary.toARGB32() == o.primary.toARGB32() &&
      surface.toARGB32() == o.surface.toARGB32() &&
      primaryContainer.toARGB32() == o.primaryContainer.toARGB32();
}

class EngineState {
  final String version;
  final String os;
  final Song? current;
  final String activeSetlistId;
  final bool isCrossfading;
  final double crossfadeProgress;
  final bool isTempoMatched;
  final Song? outgoingSong;
  final BpmInfo? outgoingBpm;
  final int outgoingSeed;
  final int currentSeed;
  final String state;
  final bool playing;
  final int pos;
  final int dur;
  final double buf;
  final bool shuffle;
  final String repeat;
  final String queueTitle;
  final int queueIndex;
  final List<Song> queue;
  final List<String> likedIds;
  final String relatedId;
  final String error;
  final double volume;
  final String outputName;
  final String outputBackend;
  final List<String> outputs;
  final bool hasLocalLyrics;
  final BpmInfo? bpm;
  final bool lyricsResolved;
  final LyricsInfo? lyrics;
  final List<double>? waveform;
  final PrefsData prefs;
  final List<EqPresetInfo> eqBuiltins;
  final List<EqPresetInfo> eqCustoms;
  final AuthInfo auth;
  final DiscordInfo discord;
  final List<String> watchedDirs;
  final SonivaScheme coreScheme;
  final SonivaScheme playerScheme;
  final UpdateInfo? update;

  const EngineState({
    this.version = '00.02.000-beta.2',
    this.os = 'Desktop',
    this.current,
    this.activeSetlistId = '',
    this.isCrossfading = false,
    this.crossfadeProgress = 0.0,
    this.isTempoMatched = false,
    this.outgoingSong,
    this.outgoingBpm,
    this.outgoingSeed = 0xFF6750A4,
    this.currentSeed = 0xFF6750A4,
    this.state = 'IDLE',
    this.playing = false,
    this.pos = 0,
    this.dur = 0,
    this.buf = 0,
    this.shuffle = false,
    this.repeat = 'OFF',
    this.queueTitle = '',
    this.queueIndex = -1,
    this.queue = const [],
    this.likedIds = const [],
    this.relatedId = '',
    this.error = '',
    this.volume = 1.0,
    this.outputName = '',
    this.outputBackend = '',
    this.outputs = const [],
    this.hasLocalLyrics = false,
    this.bpm,
    this.lyricsResolved = false,
    this.lyrics,
    this.waveform,
    this.prefs = const PrefsData(),
    this.eqBuiltins = const [],
    this.eqCustoms = const [],
    this.auth = const AuthInfo(),
    this.discord = const DiscordInfo(),
    this.watchedDirs = const [],
    this.coreScheme = const SonivaScheme(),
    this.playerScheme = const SonivaScheme(),
    this.update,
  });

  factory EngineState.fromJson(Map<String, dynamic> j) => EngineState(
        version: (j['version'] ?? '00.02.000-beta.2').toString(),
        os: (j['os'] ?? 'Desktop').toString(),
        current: j['current'] is Map<String, dynamic>
            ? Song.fromJson(j['current'] as Map<String, dynamic>)
            : null,
        activeSetlistId: (j['activeSetlistId'] ?? '').toString(),
        isCrossfading: j['isCrossfading'] == true,
        crossfadeProgress:
            (j['crossfadeProgress'] as num?)?.toDouble() ?? 0.0,
        isTempoMatched: j['isTempoMatched'] == true,
        outgoingSong: j['outgoingSong'] is Map<String, dynamic>
            ? Song.fromJson(j['outgoingSong'] as Map<String, dynamic>)
            : null,
        outgoingBpm: j['outgoingBpm'] is Map<String, dynamic>
            ? BpmInfo.fromJson(j['outgoingBpm'] as Map<String, dynamic>)
            : null,
        outgoingSeed: (j['outgoingSeed'] as num?)?.toInt() ?? 0xFF6750A4,
        currentSeed: (j['currentSeed'] as num?)?.toInt() ?? 0xFF6750A4,
        state: (j['state'] ?? 'IDLE').toString(),
        playing: j['playing'] == true,
        pos: (j['pos'] as num?)?.toInt() ?? 0,
        dur: (j['dur'] as num?)?.toInt() ?? 0,
        buf: (j['buf'] as num?)?.toDouble() ?? 0,
        shuffle: j['shuffle'] == true,
        repeat: (j['repeat'] ?? 'OFF').toString(),
        queueTitle: (j['queueTitle'] ?? '').toString(),
        queueIndex: (j['queueIndex'] as num?)?.toInt() ?? -1,
        queue: (j['queue'] as List?)
                ?.whereType<Map<String, dynamic>>()
                .map(Song.fromJson)
                .toList() ??
            const [],
        likedIds: (j['likedIds'] as List?)?.map((e) => e.toString()).toList() ??
            const [],
        relatedId: (j['relatedId'] ?? '').toString(),
        error: (j['error'] ?? '').toString(),
        volume: (j['volume'] as num?)?.toDouble() ?? 1.0,
        outputName: (j['outputName'] ?? '').toString(),
        outputBackend: (j['outputBackend'] ?? '').toString(),
        outputs: (j['outputs'] as List?)?.map((e) => e.toString()).toList() ??
            const [],
        hasLocalLyrics: j['hasLocalLyrics'] == true,
        bpm: j['bpm'] is Map<String, dynamic>
            ? BpmInfo.fromJson(j['bpm'] as Map<String, dynamic>)
            : null,
        lyricsResolved: j['lyricsResolved'] == true,
        lyrics: j['lyrics'] is Map<String, dynamic>
            ? LyricsInfo.fromJson(j['lyrics'] as Map<String, dynamic>)
            : null,
        waveform: (j['waveform'] as List?)
            ?.map((e) => (e as num).toDouble())
            .toList(),
        prefs: j['prefs'] is Map<String, dynamic>
            ? PrefsData.fromJson(j['prefs'] as Map<String, dynamic>)
            : const PrefsData(),
        eqBuiltins: (j['eqBuiltins'] as List?)
                ?.whereType<Map<String, dynamic>>()
                .map(EqPresetInfo.fromJson)
                .toList() ??
            const [],
        eqCustoms: (j['eqCustoms'] as List?)
                ?.whereType<Map<String, dynamic>>()
                .map(EqPresetInfo.fromJson)
                .toList() ??
            const [],
        auth: j['auth'] is Map<String, dynamic>
            ? AuthInfo.fromJson(j['auth'] as Map<String, dynamic>)
            : const AuthInfo(),
        discord: j['discord'] is Map<String, dynamic>
            ? DiscordInfo.fromJson(j['discord'] as Map<String, dynamic>)
            : const DiscordInfo(),
        watchedDirs:
            (j['watchedDirs'] as List?)?.map((e) => e.toString()).toList() ??
                const [],
        coreScheme: j['coreScheme'] is Map<String, dynamic>
            ? SonivaScheme.fromJson(j['coreScheme'] as Map<String, dynamic>)
            : const SonivaScheme(),
        playerScheme: j['playerScheme'] is Map<String, dynamic>
            ? SonivaScheme.fromJson(j['playerScheme'] as Map<String, dynamic>)
            : const SonivaScheme(),
        update: j['update'] is Map<String, dynamic>
            ? UpdateInfo.fromJson(j['update'] as Map<String, dynamic>)
            : null,
      );
}

class TickFrame {
  final int pos;
  final int dur;
  final double buf;
  final bool playing;
  final bool crossfading;
  final double crossfadeProgress;
  final double? liveBpm;
  final bool liveBpmEst;
  final List<double> spec;

  const TickFrame({
    this.pos = 0,
    this.dur = 0,
    this.buf = 0,
    this.playing = false,
    this.crossfading = false,
    this.crossfadeProgress = 0.0,
    this.liveBpm,
    this.liveBpmEst = false,
    this.spec = const [],
  });

  factory TickFrame.fromJson(Map<String, dynamic> j) => TickFrame(
        pos: (j['pos'] as num?)?.toInt() ?? 0,
        dur: (j['dur'] as num?)?.toInt() ?? 0,
        buf: (j['buf'] as num?)?.toDouble() ?? 0,
        playing: j['playing'] == true,
        crossfading: j['crossfading'] == true,
        crossfadeProgress:
            (j['crossfadeProgress'] as num?)?.toDouble() ?? 0.0,
        liveBpm: (j['liveBpm'] as num?)?.toDouble(),
        liveBpmEst: j['liveBpmEst'] == true,
        spec: (j['spec'] as List?)?.map((e) => (e as num).toDouble()).toList() ??
            const [],
      );
}
