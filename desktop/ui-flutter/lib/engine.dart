import 'dart:async';
import 'dart:convert';
import 'dart:io';

import 'package:flutter/foundation.dart';
import 'package:flutter/services.dart';

import 'models.dart';

/// Native Windows / Linux / macOS chrome, WM-exemption, mouse nav & file dialog bridge.
class WindowBridge {
  static const _ch = MethodChannel('soniva/window');
  static VoidCallback? _onNavBack;
  static VoidCallback? _onNavForward;
  static VoidCallback? _onCloseRequested;
  static bool _handlerInstalled = false;

  static void setNavigationHandler({
    VoidCallback? onBack,
    VoidCallback? onForward,
    VoidCallback? onCloseRequested,
  }) {
    _onNavBack = onBack;
    _onNavForward = onForward;
    _onCloseRequested = onCloseRequested;
    if (!_handlerInstalled) {
      _handlerInstalled = true;
      _ch.setMethodCallHandler((call) async {
        if (call.method == 'navBack') {
          _onNavBack?.call();
        } else if (call.method == 'navForward') {
          _onNavForward?.call();
        } else if (call.method == 'closeRequested') {
          _onCloseRequested?.call();
        }
      });
    }
  }

  static Future<void> setConfirmClose(bool confirm) async {
    try {
      await _ch.invokeMethod('setConfirmClose', confirm);
    } catch (_) {}
  }

  static Future<void> startDrag() async {
    try {
      await _ch.invokeMethod('startDrag');
    } catch (_) {}
  }

  static Future<void> minimize() async {
    try {
      await _ch.invokeMethod('minimize');
    } catch (_) {}
  }

  static Future<void> toggleMaximize() async {
    try {
      await _ch.invokeMethod('toggleMaximize');
    } catch (_) {}
  }

  static Future<void> close() async {
    try {
      await _ch.invokeMethod('close');
    } catch (_) {}
  }

  static Future<void> setWmManaged(bool managed) async {
    try {
      await _ch.invokeMethod('setWmManaged', managed);
    } catch (_) {}
  }

  static Future<void> setDark(bool dark) async {
    try {
      await _ch.invokeMethod('setDark', dark);
    } catch (_) {}
  }

  static Future<void> setTitle(String title) async {
    try {
      await _ch.invokeMethod('setTitle', title);
    } catch (_) {}
  }

  static Future<String?> pickFolder({String title = 'フォルダを選択'}) async {
    try {
      return await _ch.invokeMethod<String>('pickFolder', {'title': title});
    } catch (_) {
      return null;
    }
  }

  static Future<String?> pickFile({
    String title = 'ファイルを選択',
    List<String> extensions = const [],
  }) async {
    try {
      return await _ch.invokeMethod<String>(
        'pickFile',
        {'title': title, 'extensions': extensions},
      );
    } catch (_) {
      return null;
    }
  }
}

/// Ordered runtime `bin/` search subdirectories prioritizing matching native macOS CPU architecture
/// (`arm64` Apple Silicon vs `x86_64` Intel Mac) so Universal `.app` bundles NEVER hit `Bad CPU type` (unit-tested).
List<String> resolveEngineRuntimeSubdirs({
  required bool isMacOS,
  String macArch = '',
}) {
  if (!isMacOS) {
    return const [
      'runtime/bin',
      'Resources/runtime/bin',
      'lib/soniva/runtime/bin',
      'jre/bin',
    ];
  }
  final a = macArch.trim().toLowerCase();
  final bool isIntel = a.contains('x86_64') || a.contains('amd64') || a == 'x64';
  if (isIntel) {
    return const [
      'Resources/runtime-x64/bin',
      'runtime-x64/bin',
      'Resources/runtime/bin',
      'runtime/bin',
      'Resources/runtime-arm64/bin',
      'jre/bin',
    ];
  }
  return const [
    'Resources/runtime-arm64/bin',
    'runtime-arm64/bin',
    'Resources/runtime/bin',
    'runtime/bin',
    'Resources/runtime-x64/bin',
    'jre/bin',
  ];
}

enum DesktopTab { home, search, library, settings }

enum LibraryTab { ytm, soundCloud, local, history, setlists }

enum PlayerSubTab { queue, lyrics, related }

enum SettingsPage { appearance, playback, equalizer, discord, about }

enum LaunchOverlay { initialSetup, updateComplete }

class _NavSnapshot {
  final DesktopTab tab;
  final SettingsPage? settingsPage;
  final BrowseData? browse;
  const _NavSnapshot(this.tab, this.settingsPage, this.browse);

  bool sameAs(_NavSnapshot o) =>
      tab == o.tab &&
      settingsPage == o.settingsPage &&
      browse?.title == o.browse?.title &&
      (browse == null) == (o.browse == null);
}

/// Central application store connected to the headless JVM audio/API engine over local HTTP + SSE.
class SonivaStore extends ChangeNotifier {
  SonivaStore() {
    tickNotifier = ValueNotifier<TickFrame>(const TickFrame());
  }

  late final ValueNotifier<TickFrame> tickNotifier;

  Process? _engineProc;
  HttpClient? _http;
  HttpClient? _sseHttp;
  int port = 0;
  String token = '';
  bool connected = false;
  bool _disposed = false;
  String engineStatus = 'エンジン起動中…';

  EngineState state = const EngineState();
  DesktopTab activeTab = DesktopTab.home;
  int tabDirection = 1;
  LibraryTab libraryTab = LibraryTab.ytm;
  int libraryDirection = 1;
  SettingsPage? settingsPage;
  int settingsDirection = 1;
  bool settingsAccountsExpanded = false;
  int browseDirection = 1;
  final List<_NavSnapshot> _backStack = [];
  final List<_NavSnapshot> _forwardStack = [];
  LaunchOverlay? launchOverlay;
  bool setupSkippable = false;
  String setupPrevVersion = '';
  bool showUpdateDialog = false;
  bool showCloseConfirmDialog = false;
  String _dismissedUpdateTag = '';
  bool _setupChecked = false;
  bool? _lastWmManaged;
  bool? _lastDark;
  bool? _lastConfirmClose;
  String _lastTitle = '';
  double? _optimisticUiScale;
  double? _optimisticVol;
  Timer? _uiScaleDebounce;
  Timer? _volThrottle;
  double? _pendingVol;
  Timer? _eqThrottle;
  String? _pendingEqCsv;
  Timer? _suggestDebounce;
  String _lastStateRaw = '';
  int _homeReqGen = 0;
  int _libReqGen = 0;

  void _notify() {
    if (!_disposed) notifyListeners();
  }

  HomeData home = const HomeData();
  bool homeLoading = true;
  String? activeMood;
  final Map<int, int> mixPages = {};

  BrowseData? browse;
  bool browseLoading = false;
  SetlistItem? activeSetlistDetail;
  int? mixEditorPairIdx;
  Song? pendingAddToSetlistSong;
  Song? pendingAddToPlaylistSong;
  List<MediaItem> editablePlaylists = const [];
  bool editablePlaylistsLoading = false;
  Timer? _setlistBpmRefreshDebounce;

  String searchQuery = '';
  String searchSubmittedQuery = '';
  List<String> searchSuggestions = const [];
  int searchFilter = 0;
  SearchData searchData = const SearchData();
  bool searchLoading = false;
  final List<String> recentSearches = [];

  LibraryData library = const LibraryData();
  bool libraryLoading = false;

  List<Shelf> relatedShelves = const [];
  String relatedForId = '';
  bool relatedLoading = false;

  bool muted = false;
  double preMuteVol = 1.0;

  List<double> eqBands = List<double>.filled(10, 0.0);
  int eqNewColorIdx = 0;

  // Notification pill
  String snackText = '';
  bool snackVisible = false;
  Timer? _snackTimer;

  Map<String, String> get authHeaders =>
      token.isEmpty ? const {} : {'X-Soniva-Token': token};

  String artUrl(String rawUrl, {int size = 320, bool seed = false}) {
    if (rawUrl.isEmpty || port == 0) return '';
    final q = Uri.encodeQueryComponent(rawUrl);
    return 'http://127.0.0.1:$port/api/art?url=$q&size=$size${seed ? '&seed=1' : ''}';
  }

  double get uiScale =>
      (_optimisticUiScale ?? state.prefs.desktopUiScale).clamp(0.85, 1.40);

  double get effectiveVolume =>
      muted ? 0.0 : (_optimisticVol ?? state.volume).clamp(0.0, 1.0);

  void setUiScale(double value, {bool commitNow = false}) {
    final clamped = value.clamp(0.85, 1.40);
    _optimisticUiScale = clamped;
    notifyListeners();
    _uiScaleDebounce?.cancel();
    if (commitNow) {
      unawaited(setPref('desktop_ui_scale', clamped));
    } else {
      _uiScaleDebounce = Timer(const Duration(milliseconds: 60), () {
        unawaited(setPref('desktop_ui_scale', clamped));
      });
    }
  }

  void openSetupWizard({bool skippable = false}) {
    setupSkippable = skippable;
    setupPrevVersion = state.prefs.lastAppVersion;
    launchOverlay = LaunchOverlay.initialSetup;
    notifyListeners();
  }

  void dismissUpdateDialog() {
    final tag = state.update?.tag ?? '';
    if (tag.isNotEmpty) _dismissedUpdateTag = tag;
    showUpdateDialog = false;
    notifyListeners();
  }

  Future<void> checkUpdateNow() async {
    _dismissedUpdateTag = '';
    await postAction({'cmd': 'check_update'}, snackOk: 'アップデートを確認しました');
    if (state.update?.status == 'available' && !showUpdateDialog) {
      showUpdateDialog = true;
      notifyListeners();
    }
  }

  void dismissLaunchOverlay({bool markSetupDone = true}) {
    launchOverlay = null;
    setupSkippable = false;
    notifyListeners();
    if (markSetupDone) {
      unawaited(setPref('setup_done', true));
    }
  }

  Future<void> start() async {
    _http = HttpClient()..idleTimeout = const Duration(seconds: 20);
    _sseHttp = HttpClient()..idleTimeout = const Duration(hours: 2);
    try {
      await _spawnAndConnect();
      unawaited(_runSseLoop());
    } catch (e) {
      engineStatus = 'エンジン起動失敗: $e';
      notifyListeners();
    }
  }

  Future<void> _spawnAndConnect() async {
    final envPort = int.tryParse(Platform.environment['SONIVA_ENGINE_PORT'] ?? '');
    final envTok = Platform.environment['SONIVA_ENGINE_TOKEN'];
    if (envPort != null && envTok != null && envTok.isNotEmpty) {
      port = envPort;
      token = envTok;
      connected = true;
      engineStatus = '';
      _notify();
      unawaited(refreshHome());
      unawaited(refreshLibrary());
      return;
    }

    final runtime = await _locateEngineRuntime();
    if (runtime == null) {
      throw StateError('Soniva headless engine JARs not found (run :desktop:prepareEngineLibs)');
    }
    final (javaCandidates, classpath) = runtime;
    // Ultra-lean JVM flags: C1-only JIT (-XX:TieredStopAtLevel=1) cuts ~30MB C2 compiler RAM + faster boot;
    // SerialGC with aggressive heap shrinking returns freed RAM to OS after continuous playback!
    final jvmArgs = <String>[
      '-Djava.awt.headless=true',
      '-Xms8m',
      '-Xmx96m',
      '-Xss256k',
      '-XX:+UseSerialGC',
      '-XX:TieredStopAtLevel=1',
      '-XX:ReservedCodeCacheSize=16m',
      '-XX:MaxMetaspaceSize=48m',
      '-XX:CompressedClassSpaceSize=16m',
      '-XX:MinHeapFreeRatio=10',
      '-XX:MaxHeapFreeRatio=25',
      '-cp',
      classpath,
      'app.soniva.desktop.EngineMainKt',
      '--port',
      '0',
    ];
    Process? proc;
    Object? lastLaunchErr;
    for (final javaBin in javaCandidates) {
      try {
        proc = await Process.start(
          javaBin,
          jvmArgs,
          mode: ProcessStartMode.normal,
        );
        break;
      } catch (e) {
        lastLaunchErr = e;
      }
    }
    if (proc == null) {
      throw lastLaunchErr ?? StateError('Java runtime could not be launched');
    }
    _engineProc = proc;

    final readyComp = Completer<(int, String)>();
    proc.stdout
        .transform(const Utf8Decoder(allowMalformed: true))
        .transform(const LineSplitter())
        .listen(
      (line) {
        if (!readyComp.isCompleted && line.startsWith('SONIVA_ENGINE_READY ')) {
          try {
            final j = jsonDecode(line.substring('SONIVA_ENGINE_READY '.length))
                as Map<String, dynamic>;
            readyComp.complete(
              ((j['port'] as num).toInt(), (j['token'] ?? '').toString()),
            );
          } catch (e) {
            readyComp.completeError(e);
          }
        }
      },
      onError: (_) {},
      onDone: () {
        if (!readyComp.isCompleted) {
          readyComp.completeError('Soniva Engine exited before ready handshake');
        }
      },
    );
    proc.stderr
        .transform(const Utf8Decoder(allowMalformed: true))
        .listen((_) {}, onError: (_) {});

    final (p, t) = await readyComp.future.timeout(const Duration(seconds: 15));
    if (_disposed) return;
    port = p;
    token = t;
    connected = true;
    engineStatus = '';
    _notify();
    unawaited(refreshHome());
    unawaited(refreshLibrary());
  }

  Future<(List<String>, String)?> _locateEngineRuntime() async {
    final exeDir = File(Platform.resolvedExecutable).parent;
    final sep = Platform.isWindows ? ';' : ':';
    final javaName = Platform.isWindows ? 'java.exe' : 'java';

    Directory? jarDir;
    final envDir = Platform.environment['SONIVA_ENGINE_DIR'];
    if (envDir != null && await _hasJars(Directory(envDir))) {
      jarDir = Directory(envDir);
    }

    final roots = <Directory>[
      exeDir,
      exeDir.parent,
      exeDir.parent.parent,
      exeDir.parent.parent.parent,
      exeDir.parent.parent.parent.parent,
      exeDir.parent.parent.parent.parent.parent,
      Directory.current,
      Directory('/usr/lib/soniva'),
      Directory('/usr/local/lib/soniva'),
    ];

    const subs = [
      'engine',
      'lib/soniva/engine',
      'Resources/engine',
      'build/engine-libs',
      'desktop/build/engine-libs',
    ];

    if (jarDir == null) {
      for (final root in roots) {
        for (final sub in subs) {
          final cand = Directory('${root.path}${Platform.pathSeparator}$sub');
          if (await _hasJars(cand)) {
            jarDir = cand;
            break;
          }
        }
        if (jarDir != null) break;
      }
    }
    if (jarDir == null) return null;

    final jars = <String>[];
    await for (final entity in jarDir.list()) {
      if (entity is File && entity.path.toLowerCase().endsWith('.jar')) {
        jars.add(entity.path);
      }
    }
    if (jars.isEmpty) return null;

    String macArch = '';
    if (Platform.isMacOS) {
      try {
        final r = Process.runSync('uname', const ['-m']);
        if (r.exitCode == 0) macArch = r.stdout.toString().trim();
      } catch (_) {}
    }

    final javaCandidates = <String>[];
    final seenJava = <String>{};
    void addJava(String p) {
      if (p.isNotEmpty && seenJava.add(p)) javaCandidates.add(p);
    }

    final envJava = Platform.environment['SONIVA_JAVA_BIN'];
    if (envJava != null && await File(envJava).exists()) {
      addJava(envJava);
    }
    final rtSubs = resolveEngineRuntimeSubdirs(
      isMacOS: Platform.isMacOS,
      macArch: macArch,
    );
    // Prioritize matching architecture subdirectory across all roots first before trying fallbacks!
    for (final sub in rtSubs) {
      for (final root in roots) {
        final cand = File(
            '${root.path}${Platform.pathSeparator}$sub${Platform.pathSeparator}$javaName');
        if (await cand.exists()) addJava(cand.path);
      }
    }
    final jh = Platform.environment['JAVA_HOME'];
    if (jh != null) {
      final cand =
          File('$jh${Platform.pathSeparator}bin${Platform.pathSeparator}$javaName');
      if (await cand.exists()) addJava(cand.path);
    }
    addJava(javaName);
    return (javaCandidates, jars.join(sep));
  }

  Future<bool> _hasJars(Directory dir) async {
    if (!await dir.exists()) return false;
    try {
      await for (final entity in dir.list()) {
        if (entity is File && entity.path.toLowerCase().endsWith('.jar')) {
          return true;
        }
      }
      return false;
    } catch (_) {
      return false;
    }
  }

  Future<void> _runSseLoop() async {
    int backoffMs = 250;
    while (!_disposed) {
      bool gotEvent = false;
      try {
        final req =
            await _sseHttp!.getUrl(Uri.parse('http://127.0.0.1:$port/api/stream'));
        req.headers.set('X-Soniva-Token', token);
        req.headers.set('Accept', 'text/event-stream');
        final resp = await req.close();
        if (resp.statusCode == 200) {
          String evName = '';
          final dataBuf = StringBuffer();
          await for (final line in resp
              .transform(const Utf8Decoder(allowMalformed: true))
              .transform(const LineSplitter())) {
            if (_disposed) break;
            if (line.startsWith('event:')) {
              evName = line.substring(6).trim();
            } else if (line.startsWith('data:')) {
              if (dataBuf.isNotEmpty) dataBuf.write('\n');
              dataBuf.write(line.substring(5).trim());
            } else if (line.isEmpty && dataBuf.isNotEmpty) {
              final payload = dataBuf.toString();
              dataBuf.clear();
              gotEvent = true;
              backoffMs = 250;
              _handleSseEvent(evName, payload);
              evName = '';
            }
          }
        } else {
          await resp.drain<void>();
        }
      } catch (_) {}
      if (_disposed) break;
      await Future<void>.delayed(Duration(milliseconds: backoffMs));
      if (!gotEvent) {
        backoffMs = (backoffMs * 2).clamp(250, 2000);
      }
    }
  }

  void _handleSseEvent(String name, String data) {
    if (_disposed) return;
    try {
      if (name == 'state') {
        if (data == _lastStateRaw) return;
        _lastStateRaw = data;
        _applyStateJson(jsonDecode(data) as Map<String, dynamic>);
      } else if (name == 'tick') {
        tickNotifier.value =
            TickFrame.fromJson(jsonDecode(data) as Map<String, dynamic>);
      }
    } catch (_) {}
  }

  void _applyStateJson(Map<String, dynamic> j) {
    if (_disposed) return;
    final prevEqRaw = state.prefs.eqCustomBands;
    final prevEqId = state.prefs.eqPreset;
    final prevSongId = state.current?.v;
    final prevYtmIn = state.auth.ytmLoggedIn;
    final prevYtmName = state.auth.ytmName;
    final prevYtmHandle = state.auth.ytmHandle;
    final prevScIn = state.auth.scLoggedIn;
    final prevScName = state.auth.scName;
    final prevScPending = state.auth.scPending;
    final wasChecked = _setupChecked;
    state = EngineState.fromJson(j);
    if (_pendingVol == null) _optimisticVol = null;

    // Sync initial overlay, restored master volume & window attributes cleanly
    if (!_setupChecked && state.version.isNotEmpty) {
      _setupChecked = true;
      muted = state.volume <= 0.001;
      if (state.volume > 0.01) preMuteVol = state.volume;
      setupPrevVersion = state.prefs.lastAppVersion;
      if (!state.prefs.setupDone) {
        setupSkippable = false;
        launchOverlay = LaunchOverlay.initialSetup;
      } else if (state.prefs.lastAppVersion.isNotEmpty &&
          state.prefs.lastAppVersion != state.version) {
        setupSkippable = false;
        launchOverlay = LaunchOverlay.updateComplete;
      }
      _syncEqBands();
      if (state.prefs.autoUpdateCheck && state.update == null) {
        unawaited(postAction({'cmd': 'check_update'}));
      }
    } else if (prevEqRaw != state.prefs.eqCustomBands ||
        prevEqId != state.prefs.eqPreset) {
      _syncEqBands();
    }
    if (_optimisticUiScale != null &&
        _uiScaleDebounce?.isActive != true &&
        (state.prefs.desktopUiScale - _optimisticUiScale!).abs() < 0.006) {
      _optimisticUiScale = null;
    }

    if (wasChecked) {
      final ytmSignedIn = (!prevYtmIn && state.auth.ytmLoggedIn) ||
          (state.auth.ytmLoggedIn &&
              (prevYtmName != state.auth.ytmName ||
                  prevYtmHandle != state.auth.ytmHandle));
      final ytmSignedOut = prevYtmIn && !state.auth.ytmLoggedIn;
      final scSignedIn = (!prevScIn && state.auth.scLoggedIn) ||
          (state.auth.scLoggedIn && prevScName != state.auth.scName);
      final scSignedOut = prevScIn && !state.auth.scLoggedIn;
      if (ytmSignedIn) {
        showSnack('YouTube Music にログインしました');
      } else if (scSignedIn) {
        showSnack('SoundCloud にログインしました');
      } else if (prevScPending &&
          !state.auth.scPending &&
          !scSignedIn &&
          state.auth.scError.isEmpty) {
        showSnack('ログインをキャンセルしました');
      }
      if (ytmSignedIn || ytmSignedOut || scSignedIn || scSignedOut) {
        unawaited(refreshHome());
        unawaited(refreshLibrary());
      }
    }

    final updTag = state.update?.tag ?? '';
    if (state.update?.status == 'available' &&
        !showUpdateDialog &&
        launchOverlay == null &&
        (updTag.isEmpty || updTag != _dismissedUpdateTag)) {
      showUpdateDialog = true;
    }

    if (_lastWmManaged != state.prefs.desktopWmManaged) {
      _lastWmManaged = state.prefs.desktopWmManaged;
      unawaited(WindowBridge.setWmManaged(state.prefs.desktopWmManaged));
    }
    if (_lastDark != state.coreScheme.dark) {
      _lastDark = state.coreScheme.dark;
      unawaited(WindowBridge.setDark(state.coreScheme.dark));
    }
    final wantConfirmClose = shouldConfirmClose;
    if (_lastConfirmClose != wantConfirmClose) {
      _lastConfirmClose = wantConfirmClose;
      unawaited(WindowBridge.setConfirmClose(wantConfirmClose));
    }
    final nextTitle =
        state.current != null ? '${state.current!.t} — Soniva' : 'Soniva';
    if (_lastTitle != nextTitle) {
      _lastTitle = nextTitle;
      unawaited(WindowBridge.setTitle(nextTitle));
    }

    // Trigger adaptive seed extraction when song changes
    final songChanged = state.current?.v != prevSongId;
    if (songChanged && state.current != null && state.current!.th.isNotEmpty) {
      unawaited(_prefetchSeed(state.current!.th));
    }

    if (!state.prefs.localMediaEnabled && libraryTab == LibraryTab.local) {
      libraryTab = LibraryTab.ytm;
    }

    // Reset liveBpm on track switch so the previous song's BPM never freezes in the chip!
    tickNotifier.value = TickFrame(
      pos: state.pos,
      dur: state.dur,
      buf: state.buf,
      playing: state.playing,
      crossfading: state.isCrossfading,
      crossfadeProgress: state.crossfadeProgress,
      liveBpm: songChanged
          ? state.bpm?.value
          : (state.bpm?.value ?? tickNotifier.value.liveBpm),
      liveBpmEst: songChanged
          ? (state.bpm?.isEst ?? false)
          : (state.bpm?.isEst ?? tickNotifier.value.liveBpmEst),
      spec: tickNotifier.value.spec,
    );
    if (activeSetlistDetail != null) {
      _setlistBpmRefreshDebounce?.cancel();
      _setlistBpmRefreshDebounce =
          Timer(const Duration(milliseconds: 500), () {
        if (!_disposed && activeSetlistDetail != null) {
          unawaited(refreshActiveSetlist());
        }
      });
    }
    notifyListeners();
  }

  Future<void> _prefetchSeed(String url) async {
    try {
      final req = await _http!.getUrl(Uri.parse(artUrl(url, size: 320, seed: true)));
      req.headers.set('X-Soniva-Token', token);
      final resp = await req.close();
      await resp.drain<void>();
    } catch (_) {}
  }

  void _syncEqBands() {
    final parsed = parseEqBandsCsv(state.prefs.eqCustomBands);
    if (parsed != null) {
      eqBands = parsed;
      return;
    }
    final all = [...state.eqBuiltins, ...state.eqCustoms];
    for (final p in all) {
      if (p.id == state.prefs.eqPreset && p.bands.length >= 10) {
        eqBands = List<double>.from(p.bands.take(10));
        return;
      }
    }
  }

  Future<Map<String, dynamic>> getJson(String path) async {
    if (port == 0) return const {};
    final req = await _http!.getUrl(Uri.parse('http://127.0.0.1:$port$path'));
    req.headers.set('X-Soniva-Token', token);
    final resp = await req.close();
    final body = await resp.transform(utf8.decoder).join();
    return jsonDecode(body) as Map<String, dynamic>;
  }

  Future<Map<String, dynamic>> postAction(
    Map<String, dynamic> payload, {
    String? snackOk,
  }) async {
    if (port == 0) return const {};
    try {
      final req =
          await _http!.postUrl(Uri.parse('http://127.0.0.1:$port/api/action'));
      req.headers.set('X-Soniva-Token', token);
      req.headers.contentType = ContentType.json;
      req.write(jsonEncode(payload));
      final resp = await req.close();
      final body = await resp.transform(utf8.decoder).join();
      final decoded = jsonDecode(body) as Map<String, dynamic>;
      if (_disposed) return decoded;
      if (decoded['state'] is Map<String, dynamic>) {
        final stObj = decoded['state'] as Map<String, dynamic>;
        _lastStateRaw = jsonEncode(stObj);
        _applyStateJson(stObj);
      }
      if (decoded['ok'] == false && decoded['error'] != null) {
        showSnack(decoded['error'].toString());
      } else if (snackOk != null) {
        showSnack(snackOk);
      }
      return decoded;
    } catch (e) {
      showSnack('通信エラー: $e');
      return const {'ok': false};
    }
  }

  void showSnack(String msg) {
    if (msg.isEmpty) return;
    snackText = msg;
    snackVisible = true;
    notifyListeners();
    _snackTimer?.cancel();
    _snackTimer = Timer(const Duration(milliseconds: 2400), () {
      snackVisible = false;
      notifyListeners();
    });
  }

  // Navigation helpers with Back/Forward mouse side-button history
  _NavSnapshot get _curSnapshot => _NavSnapshot(activeTab, settingsPage, browse);

  void _pushHistory() {
    final snap = _curSnapshot;
    if (_backStack.isEmpty || !_backStack.last.sameAs(snap)) {
      _backStack.add(snap);
      if (_backStack.length > 32) _backStack.removeAt(0);
    }
    _forwardStack.clear();
  }

  bool get canGoBack =>
      pendingAddToSetlistSong != null ||
      pendingAddToPlaylistSong != null ||
      _backStack.isNotEmpty ||
      mixEditorPairIdx != null ||
      activeSetlistDetail != null ||
      browse != null ||
      (activeTab == DesktopTab.settings && settingsPage != null);

  bool get canGoForward => _forwardStack.isNotEmpty;

  bool goBack() {
    if (pendingAddToSetlistSong != null) {
      closeAddToSetlistModal();
      return true;
    }
    if (pendingAddToPlaylistSong != null) {
      closeAddToPlaylistModal();
      return true;
    }
    if (mixEditorPairIdx != null) {
      closeMixEditor();
      return true;
    }
    if (activeSetlistDetail != null) {
      closeSetlist();
      return true;
    }
    final cur = _curSnapshot;
    while (_backStack.isNotEmpty) {
      final prev = _backStack.removeLast();
      if (prev.sameAs(cur)) continue;
      _forwardStack.add(cur);
      _applySnapshot(prev, isForward: false);
      return true;
    }
    if (browse != null) {
      browseDirection = -1;
      browse = null;
      notifyListeners();
      return true;
    }
    if (activeTab == DesktopTab.settings && settingsPage != null) {
      settingsDirection = -1;
      settingsPage = null;
      notifyListeners();
      return true;
    }
    return false;
  }

  bool goForward() {
    if (_forwardStack.isEmpty) return false;
    _backStack.add(_curSnapshot);
    final next = _forwardStack.removeLast();
    _applySnapshot(next, isForward: true);
    return true;
  }

  void _applySnapshot(_NavSnapshot snap, {required bool isForward}) {
    final dir = isForward ? 1 : -1;
    tabDirection = snap.tab.index >= activeTab.index ? 1 : -1;
    settingsDirection = dir;
    browseDirection = dir;
    activeTab = snap.tab;
    settingsPage = snap.settingsPage;
    browse = snap.browse;
    notifyListeners();
    if (activeTab == DesktopTab.library && browse == null) {
      unawaited(refreshLibrary());
    }
  }

  void selectTab(DesktopTab tab) {
    if (activeTab == tab) {
      if (mixEditorPairIdx != null) {
        closeMixEditor();
      } else if (activeSetlistDetail != null) {
        closeSetlist();
      } else if (browse != null) {
        closeBrowse();
      } else if (tab == DesktopTab.settings && settingsPage != null) {
        openSettingsPage(null);
      }
      return;
    }
    _pushHistory();
    tabDirection = tab.index > activeTab.index ? 1 : -1;
    activeTab = tab;
    browse = null;
    activeSetlistDetail = null;
    mixEditorPairIdx = null;
    notifyListeners();
    if (tab == DesktopTab.library) unawaited(refreshLibrary());
  }

  // Setlist & Spotify-style Mix Studio helpers
  void openSetlist(SetlistItem sl) {
    browseDirection = 1;
    activeSetlistDetail = sl;
    mixEditorPairIdx = null;
    notifyListeners();
    unawaited(refreshActiveSetlist());
  }

  Future<void> refreshActiveSetlist() async {
    final cur = activeSetlistDetail;
    if (cur == null || port == 0) return;
    try {
      final j = await getJson(
          '/api/setlist?id=${Uri.encodeQueryComponent(cur.id)}');
      if (_disposed || activeSetlistDetail?.id != cur.id) return;
      if (j['id'] != null) {
        activeSetlistDetail = SetlistItem.fromJson(j);
        notifyListeners();
      }
    } catch (_) {}
  }

  void openMixEditor(int pairIdx) {
    final sl = activeSetlistDetail;
    if (sl == null || pairIdx < 0 || pairIdx >= sl.songs.length - 1) return;
    browseDirection = 1;
    mixEditorPairIdx = pairIdx;
    notifyListeners();
  }

  void closeMixEditor() {
    if (mixEditorPairIdx == null) return;
    browseDirection = -1;
    mixEditorPairIdx = null;
    notifyListeners();
  }

  void closeSetlist() {
    if (activeSetlistDetail == null && mixEditorPairIdx == null) return;
    browseDirection = -1;
    mixEditorPairIdx = null;
    activeSetlistDetail = null;
    notifyListeners();
  }

  void openAddToSetlistModal(Song song) {
    pendingAddToPlaylistSong = null;
    pendingAddToSetlistSong = song;
    notifyListeners();
    if (library.setlists.isEmpty) unawaited(refreshLibrary());
  }

  void closeAddToSetlistModal() {
    if (pendingAddToSetlistSong == null) return;
    pendingAddToSetlistSong = null;
    notifyListeners();
  }

  void openAddToPlaylistModal(Song song) {
    pendingAddToSetlistSong = null;
    pendingAddToPlaylistSong = song;
    notifyListeners();
    unawaited(refreshEditablePlaylists());
  }

  void closeAddToPlaylistModal() {
    if (pendingAddToPlaylistSong == null) return;
    pendingAddToPlaylistSong = null;
    notifyListeners();
  }

  Future<void> refreshEditablePlaylists() async {
    if (!state.auth.ytmLoggedIn || port == 0) {
      editablePlaylists = library.ytmPlaylists;
      editablePlaylistsLoading = false;
      notifyListeners();
      return;
    }
    editablePlaylistsLoading = true;
    notifyListeners();
    try {
      final j = await getJson('/api/playlists/editable');
      if (_disposed) return;
      final list = (j['playlists'] as List?)
              ?.whereType<Map<String, dynamic>>()
              .map(MediaItem.fromJson)
              .toList() ??
          const <MediaItem>[];
      editablePlaylists = list.isNotEmpty ? list : library.ytmPlaylists;
    } catch (_) {
      if (_disposed) return;
      editablePlaylists = library.ytmPlaylists;
    }
    editablePlaylistsLoading = false;
    notifyListeners();
  }

  Future<bool> addSongToPlaylist(String playlistId, Song song) async {
    final res = await postAction(
      {
        'cmd': 'playlist_add_song',
        'playlistId': playlistId,
        'song': song.toJson(),
      },
      snackOk: 'プレイリストに追加しました',
    );
    return res['ok'] != false;
  }

  Future<bool> createPlaylistAndAdd(String title, Song song) async {
    final t = title.trim();
    if (t.isEmpty) return false;
    final res = await postAction(
      {
        'cmd': 'playlist_create',
        'title': t,
        'song': song.toJson(),
      },
      snackOk: 'プレイリスト「$t」を作成して追加しました',
    );
    if (res['ok'] != false) {
      unawaited(refreshEditablePlaylists());
      unawaited(refreshLibrary());
      return true;
    }
    return false;
  }

  Future<SetlistItem?> createSetlist(String title) async {
    final t = title.trim();
    if (t.isEmpty) return null;
    final res = await postAction(
      {'cmd': 'setlist_create', 'title': t},
      snackOk: 'セットリストを作成しました',
    );
    _applySetlistFromResp(res);
    final slObj = res['setlist'];
    if (slObj is Map<String, dynamic>) {
      return SetlistItem.fromJson(slObj);
    }
    return null;
  }

  Future<void> deleteSetlist(String id) async {
    final res = await postAction(
      {'cmd': 'setlist_delete', 'id': id},
      snackOk: 'セットリストを削除しました',
    );
    if (res['ok'] != false) {
      if (activeSetlistDetail?.id == id) {
        activeSetlistDetail = null;
        mixEditorPairIdx = null;
      }
      final nextList = library.setlists.where((e) => e.id != id).toList();
      library = LibraryData(
        ytmPlaylists: library.ytmPlaylists,
        ytmAlbums: library.ytmAlbums,
        ytmArtists: library.ytmArtists,
        ytmLiked: library.ytmLiked,
        scPlaylists: library.scPlaylists,
        scLiked: library.scLiked,
        localSongs: library.localSongs,
        history: library.history,
        setlists: nextList,
      );
      notifyListeners();
    }
  }

  void _applySetlistFromResp(Map<String, dynamic> res) {
    final slObj = res['setlist'];
    if (slObj is Map<String, dynamic>) {
      final updated = SetlistItem.fromJson(slObj);
      if (activeSetlistDetail?.id == updated.id) {
        activeSetlistDetail = updated;
      }
      final nextList = library.setlists.map((e) => e.id == updated.id ? updated : e).toList();
      if (!nextList.any((e) => e.id == updated.id)) nextList.insert(0, updated);
      library = LibraryData(
        ytmPlaylists: library.ytmPlaylists,
        ytmAlbums: library.ytmAlbums,
        ytmArtists: library.ytmArtists,
        ytmLiked: library.ytmLiked,
        scPlaylists: library.scPlaylists,
        scLiked: library.scLiked,
        localSongs: library.localSongs,
        history: library.history,
        setlists: nextList,
      );
      notifyListeners();
    }
  }

  Future<void> renameSetlist(String id, String title) async {
    final res = await postAction(
      {'cmd': 'setlist_rename', 'id': id, 'title': title},
      snackOk: 'セットリスト名を変更しました',
    );
    _applySetlistFromResp(res);
  }

  Future<void> addSongToSetlist(String id, Song song) async {
    final res = await postAction(
      {'cmd': 'setlist_add_song', 'id': id, 'song': song.toJson()},
      snackOk: 'セットリストに追加しました',
    );
    _applySetlistFromResp(res);
  }

  Future<void> removeSongFromSetlist(String id, int index) async {
    final res = await postAction(
      {'cmd': 'setlist_remove_song', 'id': id, 'index': index},
      snackOk: '曲をセットリストから削除しました',
    );
    _applySetlistFromResp(res);
  }

  Future<void> moveSongInSetlist(String id, int from, int to) async {
    final res = await postAction(
      {'cmd': 'setlist_move_song', 'id': id, 'from': from, 'to': to},
    );
    _applySetlistFromResp(res);
  }

  Future<void> autoMixSetlistAll(String id) async {
    final res = await postAction(
      {'cmd': 'setlist_auto_mix_all', 'id': id},
      snackOk: '全曲に Auto Mix を適用しました',
    );
    _applySetlistFromResp(res);
  }

  Future<void> sortSetlistForMix(String id) async {
    final res = await postAction(
      {'cmd': 'setlist_sort_for_mix', 'id': id},
      snackOk: 'BPM とキー相性順に並び替えました',
    );
    _applySetlistFromResp(res);
  }

  Future<void> saveSetlistTransition(
      String id, int pairIdx, MixTransitionData tr) async {
    final res = await postAction(
      {
        'cmd': 'setlist_set_transition',
        'id': id,
        'pairIdx': pairIdx,
        'transition': tr.toJson(),
      },
      snackOk: 'Mix 設定を保存しました',
    );
    _applySetlistFromResp(res);
  }

  Future<void> previewSetlistTransition(
      Song songA, Song songB, MixTransitionData tr) async {
    await postAction(
      {
        'cmd': 'setlist_preview_mix',
        'songA': songA.toJson(),
        'songB': songB.toJson(),
        'transition': tr.toJson(),
      },
      snackOk: 'つなぎをプレビュー再生中…',
    );
  }

  void selectLibraryTab(LibraryTab tab) {
    if (libraryTab == tab) return;
    libraryDirection = tab.index > libraryTab.index ? 1 : -1;
    libraryTab = tab;
    notifyListeners();
  }

  void openSettingsPage(SettingsPage? page) {
    if (settingsPage == page) return;
    if (page == null) {
      closeSettingsPage();
      return;
    }
    _pushHistory();
    settingsDirection = 1;
    settingsPage = page;
    notifyListeners();
  }

  /// Returns cleanly from a Settings sub-page to the Settings Hub without creating
  /// ping-pong entries on `_backStack`.
  void closeSettingsPage() {
    if (settingsPage == null) return;
    if (_backStack.isNotEmpty &&
        _backStack.last.tab == DesktopTab.settings &&
        _backStack.last.settingsPage == null &&
        _backStack.last.browse == null) {
      goBack();
      return;
    }
    _forwardStack.add(_curSnapshot);
    settingsDirection = -1;
    settingsPage = null;
    notifyListeners();
  }

  void openEqFromPlayer() {
    _pushHistory();
    activeTab = DesktopTab.settings;
    browse = null;
    settingsDirection = 1;
    settingsPage = SettingsPage.equalizer;
    notifyListeners();
  }

  void openSettingsAccounts() {
    _pushHistory();
    activeTab = DesktopTab.settings;
    browse = null;
    settingsDirection = -1;
    settingsPage = null;
    settingsAccountsExpanded = true;
    notifyListeners();
  }

  void toggleSettingsAccountsExpanded() {
    settingsAccountsExpanded = !settingsAccountsExpanded;
    notifyListeners();
  }

  // Content loaders
  Future<void> refreshHome({String? mood}) async {
    if (mood != null || activeMood == null) {
      // keep activeMood unless explicitly changed via selectMood
    }
    final gen = ++_homeReqGen;
    homeLoading = true;
    notifyListeners();
    try {
      final path = activeMood != null && activeMood!.isNotEmpty
          ? '/api/home?mood=${Uri.encodeQueryComponent(activeMood!)}'
          : '/api/home';
      final data = HomeData.fromJson(await getJson(path));
      if (_disposed || gen != _homeReqGen) return;
      home = data;
    } catch (e) {
      if (_disposed || gen != _homeReqGen) return;
      showSnack('ホーム取得エラー: $e');
    }
    if (_disposed || gen != _homeReqGen) return;
    homeLoading = false;
    notifyListeners();
  }

  Future<void> selectMood(String? params) async {
    activeMood = params;
    await refreshHome();
  }

  void setMixPage(int shelfIdx, int page) {
    mixPages[shelfIdx] = page;
    notifyListeners();
  }

  Future<void> openBrowse(String id, {String params = ''}) async {
    _pushHistory();
    browseDirection = 1;
    browseLoading = true;
    browse = const BrowseData(title: '読み込み中…');
    notifyListeners();
    try {
      var p = '/api/browse?id=${Uri.encodeQueryComponent(id)}';
      if (params.isNotEmpty) {
        p += '&params=${Uri.encodeQueryComponent(params)}';
      }
      browse = BrowseData.fromJson(await getJson(p));
    } catch (e) {
      browse = null;
      showSnack('詳細取得エラー: $e');
    }
    browseLoading = false;
    notifyListeners();
  }

  void closeBrowse() {
    if (browse == null) return;
    _pushHistory();
    browseDirection = -1;
    browse = null;
    notifyListeners();
  }

  /// Opens the artist page for [song]: uses direct channel `browseId` when present,
  /// otherwise resolves the matching artist via search (falling back to search results).
  Future<void> openArtistFromSong(Song song) async {
    final direct = song.primaryArtistRef;
    if (direct != null) {
      await openBrowse(direct.i);
      return;
    }
    final name = song.displayArtist.trim();
    if (name.isEmpty) return;
    if (!song.isLocal) {
      try {
        final q = name.split(RegExp(r'[、,&/]')).first.trim();
        if (q.isNotEmpty) {
          final sd = SearchData.fromJson(
              await getJson('/api/search?q=${Uri.encodeQueryComponent(q)}'));
          for (final sh in sd.shelves) {
            for (final it in sh.items) {
              if (it.kind == 'artist' && it.browseId.isNotEmpty) {
                await openBrowse(it.browseId, params: it.params);
                return;
              }
            }
          }
          for (final it in sd.items) {
            if (it.kind == 'artist' && it.browseId.isNotEmpty) {
              await openBrowse(it.browseId, params: it.params);
              return;
            }
          }
        }
      } catch (_) {}
    }
    selectTab(DesktopTab.search);
    await submitSearch(name);
  }

  Future<void> updateSearchInput(String q) async {
    searchQuery = q;
    _suggestDebounce?.cancel();
    if (q.trim().isEmpty) {
      searchSuggestions = const [];
      _notify();
      return;
    }
    _notify();
    _suggestDebounce = Timer(const Duration(milliseconds: 140), () async {
      if (_disposed || searchQuery != q) return;
      try {
        final j = await getJson('/api/suggest?q=${Uri.encodeQueryComponent(q)}');
        if (!_disposed && searchQuery == q) {
          searchSuggestions = (j['suggestions'] as List?)
                  ?.map((e) => e.toString())
                  .toList() ??
              const [];
          _notify();
        }
      } catch (_) {}
    });
  }

  Future<void> submitSearch(String raw) async {
    final q = raw.trim();
    if (q.isEmpty) return;
    searchQuery = q;
    searchSubmittedQuery = q;
    searchSuggestions = const [];
    recentSearches.remove(q);
    recentSearches.insert(0, q);
    if (recentSearches.length > 10) recentSearches.removeLast();
    searchLoading = true;
    notifyListeners();
    try {
      searchData = SearchData.fromJson(
        await getJson('/api/search?q=${Uri.encodeQueryComponent(q)}'),
      );
    } catch (e) {
      showSnack('検索エラー: $e');
    }
    searchLoading = false;
    notifyListeners();
  }

  void clearSearch() {
    searchQuery = '';
    searchSubmittedQuery = '';
    searchSuggestions = const [];
    searchData = const SearchData();
    notifyListeners();
  }

  void setSearchFilter(int f) {
    searchFilter = f;
    notifyListeners();
  }

  void clearRecentSearches() {
    recentSearches.clear();
    notifyListeners();
  }

  Future<void> refreshLibrary() async {
    final gen = ++_libReqGen;
    libraryLoading = true;
    _notify();
    try {
      final data = LibraryData.fromJson(await getJson('/api/library'));
      if (_disposed || gen != _libReqGen) return;
      library = data;
    } catch (e) {
      if (_disposed || gen != _libReqGen) return;
      showSnack('ライブラリ取得エラー: $e');
    }
    if (_disposed || gen != _libReqGen) return;
    libraryLoading = false;
    _notify();
  }

  Future<void> loadRelatedForCurrent() async {
    final id = state.relatedId.isNotEmpty
        ? state.relatedId
        : (state.current?.v ?? '');
    if (id.isEmpty || id == relatedForId) return;
    relatedForId = id;
    relatedLoading = true;
    notifyListeners();
    try {
      final j = await getJson('/api/related?id=${Uri.encodeQueryComponent(id)}');
      if (relatedForId == id) {
        relatedShelves = (j['shelves'] as List?)
                ?.whereType<Map<String, dynamic>>()
                .map(Shelf.fromJson)
                .toList() ??
            const [];
      }
    } catch (_) {}
    relatedLoading = false;
    notifyListeners();
  }

  // Playback & Prefs shortcuts
  Future<void> playQueue(List<Song> songs, int index, String title) =>
      postAction({
        'cmd': 'play_queue',
        'songs': songs.map((s) => s.toJson()).toList(),
        'index': index,
        'title': title,
      });

  Future<void> playQueueShuffled(List<Song> songs, String title) async {
    if (songs.isEmpty) return;
    await playQueue(songs, 0, title);
    if (!state.shuffle) await postAction({'cmd': 'shuffle'});
  }

  Future<void> setVolume(double v) async {
    final nv = v.clamp(0.0, 1.0);
    muted = nv <= 0.001;
    if (nv > 0.01) preMuteVol = nv;
    _optimisticVol = nv;
    _pendingVol = nv;
    _notify();
    if (_volThrottle == null || !_volThrottle!.isActive) {
      _volThrottle = Timer(const Duration(milliseconds: 32), () {
        final target = _pendingVol;
        _pendingVol = null;
        if (target != null && !_disposed) {
          unawaited(postAction({'cmd': 'volume', 'value': target}));
        }
      });
    }
  }

  Future<void> toggleMute() async {
    if (muted) {
      muted = false;
      await setVolume(preMuteVol.clamp(0.1, 1.0));
    } else {
      if (state.volume > 0.01) preMuteVol = state.volume;
      muted = true;
      notifyListeners();
      await postAction({'cmd': 'volume', 'value': 0.0});
    }
  }

  Future<void> setPref(String key, Object value) async {
    if (key == 'desktop_wm_managed' && value is bool) {
      _lastWmManaged = value;
      unawaited(WindowBridge.setWmManaged(value));
    } else if (key == 'desktop_confirm_close_playing' && value is bool) {
      final want = state.playing && value;
      _lastConfirmClose = want;
      unawaited(WindowBridge.setConfirmClose(want));
    }
    await postAction({
      'cmd': 'set_prefs',
      'prefs': {key: value},
    });
    if (key == 'local_media_enabled' ||
        key == 'speed_dial_mask' ||
        key == 'service_mode' ||
        key == 'single_service') {
      unawaited(refreshHome());
      unawaited(refreshLibrary());
    }
  }

  void setEqBand(int band, double db) {
    if (band < 0 || band >= 10) return;
    eqBands[band] = db.clamp(-12.0, 12.0);
    _notify();
    _pendingEqCsv = formatEqBandsCsv(eqBands);
    if (_eqThrottle == null || !_eqThrottle!.isActive) {
      _eqThrottle = Timer(const Duration(milliseconds: 40), () {
        final csv = _pendingEqCsv;
        _pendingEqCsv = null;
        if (csv == null || _disposed) return;
        if (state.prefs.eqPreset <= -100) {
          unawaited(postAction({
            'cmd': 'eq_update_custom',
            'id': state.prefs.eqPreset,
            'bands': csv,
          }));
        } else {
          unawaited(postAction({
            'cmd': 'set_prefs',
            'prefs': {
              'eq_enabled': true,
              'eq_preset': -1,
              'eq_custom_bands': csv,
            },
          }));
        }
      });
    }
  }

  bool get shouldConfirmClose =>
      state.playing && state.prefs.desktopConfirmClosePlaying;

  void requestAppClose() {
    if (shouldConfirmClose) {
      if (!showCloseConfirmDialog) {
        showCloseConfirmDialog = true;
        notifyListeners();
      }
      return;
    }
    unawaited(shutdownAndClose());
  }

  void dismissCloseConfirm() {
    if (!showCloseConfirmDialog) return;
    showCloseConfirmDialog = false;
    notifyListeners();
  }

  Future<void> confirmAndClose() async {
    showCloseConfirmDialog = false;
    notifyListeners();
    await shutdownAndClose();
  }

  Future<void> shutdownAndClose() async {
    try {
      await postAction({'cmd': 'shutdown'}).timeout(const Duration(milliseconds: 500));
    } catch (_) {}
    try {
      _engineProc?.kill();
    } catch (_) {}
    await WindowBridge.close();
  }

  @override
  void dispose() {
    _disposed = true;
    _snackTimer?.cancel();
    _uiScaleDebounce?.cancel();
    _volThrottle?.cancel();
    _eqThrottle?.cancel();
    _suggestDebounce?.cancel();
    _setlistBpmRefreshDebounce?.cancel();
    tickNotifier.dispose();
    _http?.close(force: true);
    _sseHttp?.close(force: true);
    try {
      _engineProc?.kill();
    } catch (_) {}
    super.dispose();
  }
}
