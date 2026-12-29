import 'dart:async';
import 'dart:math' as math;
import 'dart:ui';

import 'package:flutter/gestures.dart';
import 'package:flutter/material.dart';
import 'package:flutter/physics.dart';
import 'package:flutter/services.dart';

import 'engine.dart';
import 'models.dart';
import 'motion_kit.dart';
import 'player.dart';
import 'screens.dart';
import 'settings.dart';

void main() {
  WidgetsFlutterBinding.ensureInitialized();
  runApp(const SonivaRootApp());
}

class SonivaRootApp extends StatefulWidget {
  final SonivaStore? injectedStore;
  const SonivaRootApp({super.key, this.injectedStore});

  @override
  State<SonivaRootApp> createState() => _SonivaRootAppState();
}

class _SonivaRootAppState extends State<SonivaRootApp> {
  late final SonivaStore _store = widget.injectedStore ?? SonivaStore();

  @override
  void initState() {
    super.initState();
    if (widget.injectedStore == null) {
      unawaited(_store.start());
    }
  }

  @override
  void dispose() {
    if (widget.injectedStore == null) {
      _store.dispose();
    }
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    return ListenableBuilder(
      listenable: _store,
      builder: (_, _) => MaterialApp(
        title: 'Soniva',
        debugShowCheckedModeBanner: false,
        scrollBehavior: const SonivaScrollBehavior(),
        theme: ThemeData(
          fontFamily: kFontSans,
          brightness:
              _store.state.coreScheme.dark ? Brightness.dark : Brightness.light,
          useMaterial3: true,
        ),
        builder: (context, child) {
          final mq = MediaQuery.of(context);
          return MediaQuery(
            data: mq.copyWith(
              textScaler: TextScaler.linear(_store.uiScale),
            ),
            child: child!,
          );
        },
        home: SonivaShell(store: _store),
      ),
    );
  }
}

class SonivaShell extends StatefulWidget {
  final SonivaStore store;
  const SonivaShell({super.key, required this.store});

  @override
  State<SonivaShell> createState() => _SonivaShellState();
}

class _SonivaShellState extends State<SonivaShell>
    with TickerProviderStateMixin {
  // Continuous PlayBar <-> Full Now Playing spring controller (`Motion.liquid`)
  late final AnimationController _expandCtrl = AnimationController.unbounded(
    vsync: this,
    value: 0.0,
  );
  bool _playerOpen = false;

  // Smooth Material color-scheme cross-fade morphing (`Motion.themeMorph`)
  late final AnimationController _schemeCtrl = AnimationController(
    vsync: this,
    duration: const Duration(milliseconds: 340),
    value: 1.0,
  );
  SonivaScheme _coreFrom = const SonivaScheme();
  SonivaScheme _coreTo = const SonivaScheme();
  SonivaScheme _playerFrom = const SonivaScheme();
  SonivaScheme _playerTo = const SonivaScheme();

  // Volume floating odometer chip state
  bool _volHover = false;
  bool _volChipVisible = false;
  Timer? _volHideTimer;

  // Notification chip vertical slide controller
  late final AnimationController _snackCtrl = AnimationController(
    vsync: this,
    duration: const Duration(milliseconds: 250),
  );
  bool _lastSnackVis = false;

  // Debounce between native WM_APPCOMMAND/XBUTTON and Flutter Listener side-button events
  int _lastSideNavMs = 0;

  @override
  void initState() {
    super.initState();
    _coreFrom = widget.store.state.coreScheme;
    _coreTo = widget.store.state.coreScheme;
    _playerFrom = widget.store.state.playerScheme;
    _playerTo = widget.store.state.playerScheme;
    widget.store.addListener(_onStoreChanged);
    WindowBridge.setNavigationHandler(
      onBack: _handleNavBack,
      onForward: _handleNavForward,
    );
  }

  void _onStoreChanged() {
    final nextCore = widget.store.state.coreScheme;
    final nextPlayer = widget.store.state.playerScheme;
    if (!_coreTo.approxEq(nextCore) || !_playerTo.approxEq(nextPlayer)) {
      _coreFrom = _activeCoreScheme;
      _playerFrom = _activePlayerScheme;
      _coreTo = nextCore;
      _playerTo = nextPlayer;
      _schemeCtrl.forward(from: 0.0);
    }
    if (widget.store.snackVisible != _lastSnackVis) {
      _lastSnackVis = widget.store.snackVisible;
      if (_lastSnackVis) {
        _snackCtrl.forward();
      } else {
        _snackCtrl.reverse();
      }
    }
  }

  void _handleNavBack() {
    final now = DateTime.now().millisecondsSinceEpoch;
    if (now - _lastSideNavMs < 120) return;
    _lastSideNavMs = now;
    if (_playerOpen) {
      _setPlayerExpanded(false);
      return;
    }
    widget.store.goBack();
  }

  void _handleNavForward() {
    final now = DateTime.now().millisecondsSinceEpoch;
    if (now - _lastSideNavMs < 120) return;
    _lastSideNavMs = now;
    if (_playerOpen) return;
    widget.store.goForward();
  }

  SonivaScheme get _activeCoreScheme => SonivaScheme.lerp(
      _coreFrom, _coreTo, SonivaMotion.sharpEnter.transform(_schemeCtrl.value));

  SonivaScheme get _activePlayerScheme => SonivaScheme.lerp(_playerFrom,
      _playerTo, SonivaMotion.sharpEnter.transform(_schemeCtrl.value));

  void _setPlayerExpanded(bool open) {
    _playerOpen = open;
    _expandCtrl.animateWith(SpringSimulation(
      SonivaMotion.playerExpand,
      _expandCtrl.value,
      open ? 1.0 : 0.0,
      _expandCtrl.velocity,
    ));
    if (open) {
      unawaited(widget.store.postAction({'cmd': 'ensure_lyrics'}));
    }
  }

  void _showVolChip({Duration hold = const Duration(milliseconds: 1200)}) {
    if (!_volChipVisible) setState(() => _volChipVisible = true);
    _volHideTimer?.cancel();
    _volHideTimer = Timer(hold, () {
      if (mounted && !_volHover) setState(() => _volChipVisible = false);
    });
  }

  KeyEventResult _onKey(FocusNode node, KeyEvent ev) {
    if (ev is! KeyDownEvent) return KeyEventResult.ignored;
    final primaryFocus = FocusManager.instance.primaryFocus;
    if (primaryFocus?.context?.widget is EditableText) {
      if (ev.logicalKey != LogicalKeyboardKey.escape) {
        return KeyEventResult.ignored;
      }
    }
    final ctrl = HardwareKeyboard.instance.isControlPressed;
    final alt = HardwareKeyboard.instance.isAltPressed;
    if (ev.logicalKey == LogicalKeyboardKey.escape) {
      if (_playerOpen) {
        _setPlayerExpanded(false);
        return KeyEventResult.handled;
      }
      if (widget.store.browse != null) {
        widget.store.closeBrowse();
        return KeyEventResult.handled;
      }
      if (widget.store.activeTab == DesktopTab.settings &&
          widget.store.settingsPage != null) {
        widget.store.openSettingsPage(null);
        return KeyEventResult.handled;
      }
    } else if (alt && ev.logicalKey == LogicalKeyboardKey.arrowLeft) {
      _handleNavBack();
      return KeyEventResult.handled;
    } else if (alt && ev.logicalKey == LogicalKeyboardKey.arrowRight) {
      _handleNavForward();
      return KeyEventResult.handled;
    } else if (ev.logicalKey == LogicalKeyboardKey.space) {
      widget.store.postAction({'cmd': 'toggle'});
      return KeyEventResult.handled;
    } else if (ev.logicalKey == LogicalKeyboardKey.arrowRight) {
      if (ctrl) {
        widget.store.postAction({'cmd': 'next'});
      } else {
        final step = widget.store.state.prefs.seekStepSec.clamp(1, 60) * 1000;
        widget.store.postAction(
            {'cmd': 'seek', 'ms': widget.store.tickNotifier.value.pos + step});
      }
      return KeyEventResult.handled;
    } else if (ev.logicalKey == LogicalKeyboardKey.arrowLeft) {
      if (ctrl) {
        widget.store.postAction({'cmd': 'prev'});
      } else {
        final step = widget.store.state.prefs.seekStepSec.clamp(1, 60) * 1000;
        widget.store.postAction({
          'cmd': 'seek',
          'ms': math.max(0, widget.store.tickNotifier.value.pos - step),
        });
      }
      return KeyEventResult.handled;
    } else if (ev.logicalKey == LogicalKeyboardKey.keyM) {
      widget.store.toggleMute();
      _showVolChip();
      return KeyEventResult.handled;
    }
    return KeyEventResult.ignored;
  }

  @override
  void dispose() {
    WindowBridge.setNavigationHandler(onBack: null, onForward: null);
    widget.store.removeListener(_onStoreChanged);
    _expandCtrl.dispose();
    _schemeCtrl.dispose();
    _snackCtrl.dispose();
    _volHideTimer?.cancel();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final store = widget.store;
    return Listener(
      behavior: HitTestBehavior.translucent,
      onPointerDown: (ev) {
        if ((ev.buttons & kBackMouseButton) != 0) {
          _handleNavBack();
        } else if ((ev.buttons & kForwardMouseButton) != 0) {
          _handleNavForward();
        }
      },
      child: Focus(
        autofocus: true,
        onKeyEvent: _onKey,
        child: AnimatedBuilder(
          animation:
              Listenable.merge([store, _schemeCtrl, _expandCtrl, _snackCtrl]),
          builder: (context, _) {
            final cs = _activeCoreScheme;
            final ps = _activePlayerScheme;
            final p = _expandCtrl.value.clamp(0.0, 1.0);

            final bool inBrowse = store.browse != null;
            final Widget activeScreen;
            final Object screenKey;
            if (inBrowse) {
              activeScreen = BrowseScreen(store: store, cs: cs);
              screenKey = 'browse_${store.browse!.title}';
            } else {
              screenKey = store.activeTab;
              activeScreen = switch (store.activeTab) {
                DesktopTab.home => HomeScreen(store: store, cs: cs),
                DesktopTab.search => SearchScreen(store: store, cs: cs),
                DesktopTab.library => LibraryScreen(store: store, cs: cs),
                DesktopTab.settings =>
                  SettingsScreen(store: store, cs: cs, ps: ps),
              };
            }

            return Scaffold(
              backgroundColor: cs.surface,
              body: Stack(
                fit: StackFit.expand,
                children: [
                  // 1) Main Content with Sharp Mobile-Adopted Transitions:
                  //    Tab switches -> crisp vertical lift + fade; Browse push/pop -> anchored page slide!
                  Padding(
                    padding: const EdgeInsets.only(top: 44),
                    child: AnimatedSwitcher(
                      duration: inBrowse
                          ? SonivaMotion.pageTransitionDur
                          : SonivaMotion.tabTransitionDur,
                      switchInCurve: Curves.linear,
                      switchOutCurve: Curves.linear,
                      layoutBuilder: (cur, prev) => Stack(
                        fit: StackFit.expand,
                        alignment: Alignment.topLeft,
                        children: [...prev, ?cur],
                      ),
                      transitionBuilder: (child, anim) => inBrowse
                          ? buildSonivaPageTransition(
                              child, anim, store.browseDirection >= 0)
                          : buildSonivaTabTransition(child, anim),
                      child: KeyedSubtree(
                        key: ValueKey(screenKey),
                        child: activeScreen,
                      ),
                    ),
                  ),

                  // 2) True Continuous Shared-Element Morph Now Playing Overlay!
                  MorphNowPlayingOverlay(
                    store: store,
                    ps: ps,
                    expandAnim: _expandCtrl,
                    onCollapse: () => _setPlayerExpanded(false),
                  ),

                  // 3) Always-Visible 64px Frosted Floating Bottom Dock
                  if (store.launchOverlay == null)
                    Align(
                      alignment: Alignment.bottomCenter,
                      child: Padding(
                        padding: const EdgeInsets.fromLTRB(
                            14, 0, 14, kDockBottomPad),
                        child: _buildBottomDock(store, cs, ps, p),
                      ),
                    ),

                  // 4) Setup Wizard / Update Complete Full-Screen Overlay (w/ Rotating MorphBlob!)
                  if (store.launchOverlay != null)
                    _buildLaunchOverlay(store, store.launchOverlay!, cs),

                  // 5) Update Available Modal
                  if (store.showUpdateDialog &&
                      store.state.update?.status == 'available')
                    _buildUpdateDialog(store, cs),

                  // 6) Pure Vertical-Slide Frosted Notification Chip
                  if (_snackCtrl.value > 0.01 && store.snackText.isNotEmpty)
                    _buildSnackChip(store, p > 0.5 ? ps : cs),

                  // 7) Seamless Transparent 44px Titlebar pinned on top!
                  Positioned(
                    top: 0,
                    left: 0,
                    right: 0,
                    height: 44,
                    child: _buildTitlebar(store, cs, ps, p),
                  ),
                ],
              ),
            );
          },
        ),
      ),
    );
  }

  Widget _buildTitlebar(
      SonivaStore store, SonivaScheme cs, SonivaScheme ps, double p) {
    final fgMain = Color.lerp(cs.onSurface, ps.onSurface, p)!;
    final fgMuted = Color.lerp(cs.onSurfaceVariant, ps.onSurfaceVariant, p)!;
    final badgeA = (1.0 - 1.4 * p).clamp(0.0, 1.0);
    final auth = store.state.auth;

    Widget syncChip(String lbl, Color bg, Color fg) => Container(
          padding: const EdgeInsets.symmetric(horizontal: 9, vertical: 3),
          decoration: BoxDecoration(
            color: bg.withValues(alpha: 0.84 * badgeA),
            borderRadius: BorderRadius.circular(99),
          ),
          child: Row(
            mainAxisSize: MainAxisSize.min,
            children: [
              Container(
                width: 6,
                height: 6,
                decoration: BoxDecoration(
                  color: fg.withValues(alpha: badgeA),
                  shape: BoxShape.circle,
                ),
              ),
              const SizedBox(width: 5),
              Text(
                lbl,
                style: TextStyle(
                  fontFamily: kFontSans,
                  fontSize: 11.5,
                  fontWeight: FontWeight.w600,
                  color: fg.withValues(alpha: badgeA),
                ),
              ),
            ],
          ),
        );

    return Padding(
      padding: const EdgeInsets.only(left: 18, right: 10),
      child: Row(
        children: [
          Expanded(
            child: GestureDetector(
              behavior: HitTestBehavior.translucent,
              onPanStart: (_) => WindowBridge.startDrag(),
              onDoubleTap: WindowBridge.toggleMaximize,
              child: Row(
                children: [
                  const SonivaLogo(size: 22),
                  const SizedBox(width: 9),
                  Text(
                    'Soniva',
                    style: TextStyle(
                      fontFamily: kFontSans,
                      fontSize: 14.5,
                      fontWeight: FontWeight.w600,
                      color: fgMain,
                    ),
                  ),
                  if (badgeA > 0.04) ...[
                    const SizedBox(width: 10),
                    if (auth.ytmLoggedIn) ...[
                      syncChip('YTM', cs.primaryContainer, cs.onPrimaryContainer),
                      const SizedBox(width: 6),
                    ],
                    if (auth.scLoggedIn) ...[
                      syncChip('SC', cs.tertiaryContainer, cs.onTertiaryContainer),
                      const SizedBox(width: 6),
                    ],
                    if (store.state.discord.active) ...[
                      syncChip('Discord', cs.secondaryContainer,
                          cs.onSecondaryContainer),
                      const SizedBox(width: 6),
                    ],
                    if (!store.connected && store.engineStatus.isNotEmpty)
                      Text(
                        store.engineStatus,
                        style: TextStyle(
                          fontFamily: kFontSans,
                          fontSize: 12,
                          color: fgMuted.withValues(alpha: 0.8),
                        ),
                      ),
                  ],
                ],
              ),
            ),
          ),
          _winBtn(Icons.remove_rounded, fgMuted, WindowBridge.minimize),
          const SizedBox(width: 4),
          _winBtn(Icons.crop_square_rounded, fgMuted,
              WindowBridge.toggleMaximize),
          const SizedBox(width: 4),
          _winBtn(Icons.close_rounded, fgMuted, store.shutdownAndClose),
        ],
      ),
    );
  }

  Widget _winBtn(IconData ic, Color fgMuted, VoidCallback onTap) {
    return M3IconBtn(
      icon: ic,
      size: 34,
      iconSize: 17,
      fg: fgMuted,
      bg: Colors.transparent,
      radius: 14,
      onTap: onTap,
    );
  }

  Widget _buildBottomDock(
      SonivaStore store, SonivaScheme coreS, SonivaScheme playerS, double p) {
    final cs = SonivaScheme.lerp(coreS, playerS, p);
    final blur = store.state.prefs.blur;
    final dm = computeDockMetrics(
      MediaQuery.sizeOf(context),
      store.state.prefs.desktopShowTabLabels,
    );
    final dockShadow = [
      BoxShadow(
        color: Colors.black.withValues(alpha: 0.26),
        blurRadius: 16,
        offset: const Offset(0, 6),
      ),
    ];

    // (1) Liquid-Stretch Floating Tab Bar
    final selTab = p > 0.55
        ? null
        : switch (store.activeTab) {
            DesktopTab.home => 0,
            DesktopTab.search => 1,
            DesktopTab.library => 2,
            DesktopTab.settings => null,
          };

    final tabPill = FrostedGlass(
      borderRadius: BorderRadius.circular(kDockHeight * 0.5),
      tint: cs.dockFill(),
      blur: blur,
      height: kDockHeight,
      boxShadow: dockShadow,
      child: LiquidTabBar(
        items: const [
          (
            label: 'ホーム',
            icon: Icons.home_outlined,
            selectedIcon: Icons.home_rounded,
          ),
          (
            label: '検索',
            icon: Icons.search_rounded,
            selectedIcon: Icons.search_rounded,
          ),
          (
            label: 'ライブラリ',
            icon: Icons.library_music_outlined,
            selectedIcon: Icons.library_music_rounded,
          ),
        ],
        selectedIndex: selTab,
        slotWidth: dm.tabSlotW,
        height: kDockHeight,
        pillHeight: 46,
        showLabels: dm.showLabels,
        pillColor: cs.secondaryContainer,
        activeFg: cs.onSecondaryContainer,
        inactiveFg: cs.onSurfaceVariant,
        onSelect: (i) {
          if (_playerOpen) _setPlayerExpanded(false);
          store.selectTab(DesktopTab.values[i]);
        },
      ),
    );

    // (2) Swipeable PlayBar — smoothly shrinks to a 1-icon (64x64) toggle button in the dock when expanded!
    //     Tapping that 1-icon PlayBar collapses Now Playing cleanly back into the full PlayBar!
    final barW = lerpDouble(dm.barW, kDockHeight, p)!;
    final partsAtRest = p < 0.004;
    final collapseBtnAlpha = ((p - 0.52) / 0.42).clamp(0.0, 1.0);
    final cur = store.state.current;
    final hasSong = cur != null;

    final Widget playBar = ValueListenableBuilder<TickFrame>(
      valueListenable: store.tickNotifier,
      builder: (_, tk, _) {
        final dur = math.max(1, store.state.dur);
        final prog = hasSong ? (tk.pos / dur).clamp(0.0, 1.0) : 0.0;
        final buf = hasSong ? tk.buf.clamp(0.0, 1.0) : 0.0;
        return FrostedGlass(
          borderRadius: BorderRadius.circular(kDockHeight * 0.5),
          tint: cs.dockFill(isPlaybar: true),
          blur: blur,
          width: barW,
          height: kDockHeight,
          boxShadow: dockShadow,
          child: Stack(
            fit: StackFit.expand,
            children: [
              // Full PlayBar content (visible at rest, smoothly hands off to shared-element morph!)
              if (p < 0.25)
                Opacity(
                  opacity: partsAtRest ? 1.0 : 0.0,
                  child: Column(
                    children: [
                      Expanded(
                        child: Padding(
                          padding: const EdgeInsets.symmetric(horizontal: 10),
                          child: Row(
                            children: [
                              Expanded(
                                child: GestureDetector(
                                  behavior: HitTestBehavior.opaque,
                                  onTap: () => _setPlayerExpanded(true),
                                  onHorizontalDragEnd: (d) {
                                    final vx = d.primaryVelocity ?? 0;
                                    if (vx < -220) {
                                      store.postAction({'cmd': 'next'});
                                    } else if (vx > 220) {
                                      store.postAction({'cmd': 'prev'});
                                    }
                                  },
                                  child: Row(
                                    children: [
                                      SonivaArt(
                                        url: cur != null
                                            ? store.artUrl(cur.th, size: 120)
                                            : '',
                                        headers: store.authHeaders,
                                        size: 44,
                                        radius: 22,
                                        cs: cs,
                                      ),
                                      const SizedBox(width: 10),
                                      Expanded(
                                        child: Column(
                                          mainAxisAlignment:
                                              MainAxisAlignment.center,
                                          crossAxisAlignment:
                                              CrossAxisAlignment.start,
                                          children: [
                                            Text(
                                              cur?.t ?? '再生中の曲はありません',
                                              maxLines: 1,
                                              overflow: TextOverflow.ellipsis,
                                              style: TextStyle(
                                                fontFamily: kFontSans,
                                                fontSize: 14,
                                                fontWeight: FontWeight.w600,
                                                color: cs.onSurface,
                                              ),
                                            ),
                                            Text(
                                              store.state.state == 'ERROR' &&
                                                      store.state.error
                                                          .isNotEmpty
                                                  ? store.state.error
                                                  : (cur?.displayArtist ??
                                                      'ホームや検索から曲を選んで再生'),
                                              maxLines: 1,
                                              overflow: TextOverflow.ellipsis,
                                              style: TextStyle(
                                                fontFamily: kFontSans,
                                                fontSize: 12,
                                                color:
                                                    store.state.state == 'ERROR'
                                                        ? cs.error
                                                        : cs.onSurfaceVariant,
                                              ),
                                            ),
                                          ],
                                        ),
                                      ),
                                    ],
                                  ),
                                ),
                              ),
                              M3IconBtn(
                                icon: Icons.skip_previous_rounded,
                                size: 32,
                                iconSize: 19,
                                fg: hasSong
                                    ? cs.onSurface
                                    : cs.onSurfaceVariant
                                        .withValues(alpha: 0.4),
                                onTap: () => store.postAction({'cmd': 'prev'}),
                              ),
                              M3IconBtn(
                                icon: tk.playing
                                    ? Icons.pause_rounded
                                    : Icons.play_arrow_rounded,
                                size: 40,
                                iconSize: 22,
                                bg: hasSong ? cs.primary : cs.surfaceHighest,
                                fg: hasSong
                                    ? cs.onPrimary
                                    : cs.onSurfaceVariant
                                        .withValues(alpha: 0.55),
                                radius: hasSong && tk.playing ? 13 : 20,
                                onTap: () =>
                                    store.postAction({'cmd': 'toggle'}),
                              ),
                              M3IconBtn(
                                icon: Icons.skip_next_rounded,
                                size: 32,
                                iconSize: 19,
                                fg: hasSong
                                    ? cs.onSurface
                                    : cs.onSurfaceVariant
                                        .withValues(alpha: 0.4),
                                onTap: () => store.postAction({'cmd': 'next'}),
                              ),
                            ],
                          ),
                        ),
                      ),
                      Padding(
                        padding: const EdgeInsets.fromLTRB(26, 0, 26, 3.5),
                        child: ClipRRect(
                          borderRadius: BorderRadius.circular(2),
                          child: SizedBox(
                            height: 3.0,
                            child: Stack(
                              fit: StackFit.expand,
                              children: [
                                ColoredBox(
                                    color:
                                        cs.onSurface.withValues(alpha: 0.14)),
                                FractionallySizedBox(
                                  alignment: Alignment.centerLeft,
                                  widthFactor: buf,
                                  child: ColoredBox(
                                      color:
                                          cs.primary.withValues(alpha: 0.30)),
                                ),
                                FractionallySizedBox(
                                  alignment: Alignment.centerLeft,
                                  widthFactor: prog,
                                  child: ColoredBox(color: cs.primary),
                                ),
                              ],
                            ),
                          ),
                        ),
                      ),
                    ],
                  ),
                ),

              // 1-Icon Dock Collapse Button when Now Playing is open (tap to return to PlayBar!)
              if (collapseBtnAlpha > 0.01)
                Opacity(
                  opacity: collapseBtnAlpha,
                  child: Tooltip(
                    message: '再生バーへ戻す',
                    child: SpringPress(
                      scaleTo: 0.88,
                      onTap: () => _setPlayerExpanded(false),
                      child: Center(
                        child: Container(
                          width: 48,
                          height: 48,
                          decoration: BoxDecoration(
                            color: cs.secondaryContainer,
                            shape: BoxShape.circle,
                          ),
                          child: Icon(
                            Icons.keyboard_arrow_down_rounded,
                            size: 27,
                            color: cs.onSecondaryContainer,
                          ),
                        ),
                      ),
                    ),
                  ),
                ),
            ],
          ),
        );
      },
    );

    // (3) Volume Pill + Floating 3D Cylindrical Odometer Chip ABOVE!
    final effVol = store.muted ? 0.0 : store.state.volume.clamp(0.0, 1.0);
    final isZero = store.muted || effVol < 0.005;

    final volWidget = Column(
      mainAxisSize: MainAxisSize.min,
      children: [
        AnimatedOpacity(
          duration: const Duration(milliseconds: 160),
          opacity: _volChipVisible || _volHover ? 1.0 : 0.0,
          child: AnimatedSlide(
            duration: const Duration(milliseconds: 200),
            curve: SonivaMotion.sharpEnter,
            offset: (_volChipVisible || _volHover)
                ? Offset.zero
                : const Offset(0, 0.25),
            child: IgnorePointer(
              child: Padding(
                padding: const EdgeInsets.only(bottom: 8),
                child: FrostedGlass(
                  borderRadius: BorderRadius.circular(99),
                  tint: cs.surfaceHighest,
                  blur: blur,
                  height: 33,
                  padding: const EdgeInsets.symmetric(horizontal: 12),
                  boxShadow: [
                    BoxShadow(
                      color: Colors.black.withValues(alpha: 0.24),
                      blurRadius: 10,
                      offset: const Offset(0, 3),
                    ),
                  ],
                  child: Row(
                    mainAxisSize: MainAxisSize.min,
                    children: [
                      Icon(
                        isZero
                            ? Icons.volume_off_rounded
                            : Icons.volume_up_rounded,
                        size: 15,
                        color: isZero ? cs.error : cs.primary,
                      ),
                      const SizedBox(width: 4),
                      OdometerText(
                        value: effVol * 100.0,
                        suffix: '%',
                        fontSize: 12.5,
                        color: isZero ? cs.error : cs.onSurface,
                      ),
                    ],
                  ),
                ),
              ),
            ),
          ),
        ),
        MouseRegion(
          onEnter: (_) => setState(() => _volHover = true),
          onExit: (_) => setState(() => _volHover = false),
          child: Listener(
            onPointerSignal: (ev) {
              if (ev is PointerScrollEvent && ev.scrollDelta.dy.abs() > 0.01) {
                final delta = ev.scrollDelta.dy < 0 ? 0.05 : -0.05;
                store.setVolume((effVol + delta).clamp(0.0, 1.0));
                _showVolChip();
              }
            },
            child: FrostedGlass(
              borderRadius: BorderRadius.circular(kDockHeight * 0.5),
              tint: cs.dockFill(),
              blur: blur,
              width: dm.volW,
              height: kDockHeight,
              padding: const EdgeInsets.only(left: 8, right: 14),
              boxShadow: dockShadow,
              child: Row(
                children: [
                  M3IconBtn(
                    icon: isZero
                        ? Icons.volume_off_rounded
                        : Icons.volume_up_rounded,
                    size: 36,
                    iconSize: 20,
                    fg: isZero ? cs.error : cs.onSurfaceVariant,
                    onTap: () {
                      store.toggleMute();
                      _showVolChip();
                    },
                  ),
                  Expanded(
                    child: SliderTheme(
                      data: SliderThemeData(
                        trackHeight: 5.5,
                        activeTrackColor: cs.primary,
                        inactiveTrackColor: cs.onSurface.withValues(alpha: 0.17),
                        thumbColor: cs.primary,
                        overlayShape: SliderComponentShape.noOverlay,
                        thumbShape: const RoundSliderThumbShape(
                            enabledThumbRadius: 7.0),
                      ),
                      child: Slider(
                        value: effVol,
                        onChanged: (v) {
                          store.setVolume(v);
                          _showVolChip();
                        },
                      ),
                    ),
                  ),
                ],
              ),
            ),
          ),
        ),
      ],
    );

    // (4) Rightmost Settings Circle Button
    final setActive = p <= 0.55 && store.activeTab == DesktopTab.settings;
    final setBtn = SpringPress(
      scaleTo: 0.90,
      onTap: () {
        if (_playerOpen) _setPlayerExpanded(false);
        store.selectTab(DesktopTab.settings);
      },
      child: FrostedGlass(
        borderRadius: BorderRadius.circular(kDockHeight * 0.5),
        tint: cs.dockFill(),
        blur: blur,
        width: dm.setW,
        height: kDockHeight,
        boxShadow: dockShadow,
        child: Center(
          child: AnimatedContainer(
            duration: const Duration(milliseconds: 200),
            width: 48,
            height: 48,
            decoration: BoxDecoration(
              color: setActive ? cs.secondaryContainer : Colors.transparent,
              shape: BoxShape.circle,
            ),
            child: Icon(
              Icons.settings_rounded,
              size: 24,
              color: setActive ? cs.onSecondaryContainer : cs.onSurfaceVariant,
            ),
          ),
        ),
      ),
    );

    return Row(
      mainAxisSize: MainAxisSize.min,
      crossAxisAlignment: CrossAxisAlignment.end,
      children: [
        tabPill,
        SizedBox(width: dm.gap),
        playBar,
        SizedBox(width: dm.gap),
        volWidget,
        SizedBox(width: dm.gap),
        setBtn,
      ],
    );
  }

  Widget _buildSnackChip(SonivaStore store, SonivaScheme cs) {
    final slide = SonivaMotion.sharpEnter.transform(_snackCtrl.value);
    final baseBot = store.launchOverlay != null ? 28.0 : 94.0;
    final dy = (1.0 - slide) * (baseBot + 72.0);
    final fill = Color.lerp(
        cs.surfaceHighest, cs.primaryContainer, cs.dark ? 0.28 : 0.34)!;

    return Align(
      alignment: Alignment.bottomCenter,
      child: Transform.translate(
        offset: Offset(0, dy),
        child: Padding(
          padding: EdgeInsets.only(bottom: baseBot),
          child: FrostedGlass(
            borderRadius: BorderRadius.circular(99),
            tint: fill,
            blur: store.state.prefs.blur,
            height: 44,
            padding: const EdgeInsets.symmetric(horizontal: 18),
            boxShadow: [
              BoxShadow(
                color: Colors.black.withValues(alpha: 0.28),
                blurRadius: 14,
                offset: const Offset(0, 4),
              ),
            ],
            child: Row(
              mainAxisSize: MainAxisSize.min,
              children: [
                Icon(Icons.check_rounded, size: 19, color: cs.primary),
                const SizedBox(width: 9),
                Text(
                  store.snackText,
                  style: TextStyle(
                    fontFamily: kFontSans,
                    fontSize: 14.5,
                    fontWeight: FontWeight.w600,
                    color: cs.onSurface,
                  ),
                ),
              ],
            ),
          ),
        ),
      ),
    );
  }

  Widget _buildLaunchOverlay(
      SonivaStore store, LaunchOverlay kind, SonivaScheme cs) {
    final ver = store.state.version;
    final prefs = store.state.prefs;

    final heroBlob = MorphBlob(
      colorA: cs.primaryContainer,
      colorB: cs.tertiaryContainer,
      size: 270,
      child: SonivaLogo(
        size: 112,
        framed: false,
        scallopColor: cs.primary,
        playColor: cs.onPrimary,
      ),
    );

    final cta = SpringPress(
      scaleTo: 0.94,
      onTap: () {
        store.launchOverlay = null;
        store.setPref('setup_done', true);
      },
      child: Container(
        width: 264,
        height: 64,
        decoration: BoxDecoration(
          color: cs.primary,
          borderRadius: BorderRadius.circular(32),
          boxShadow: [
            BoxShadow(
              color: cs.primary.withValues(alpha: 0.35),
              blurRadius: 20,
              offset: const Offset(0, 8),
            ),
          ],
        ),
        child: Row(
          mainAxisAlignment: MainAxisAlignment.center,
          children: [
            Icon(Icons.play_arrow_rounded, size: 25, color: cs.onPrimary),
            const SizedBox(width: 8),
            Text(
              kind == LaunchOverlay.updateComplete ? '音楽を聴く' : 'はじめる',
              style: TextStyle(
                fontFamily: kFontSans,
                fontSize: 17.5,
                fontWeight: FontWeight.w600,
                color: cs.onPrimary,
              ),
            ),
          ],
        ),
      ),
    );

    return ColoredBox(
      color: cs.surface,
      child: Padding(
        padding: const EdgeInsets.fromLTRB(48, 56, 48, 32),
        child: Row(
          children: [
            Expanded(flex: 46, child: Center(child: heroBlob)),
            const SizedBox(width: 24),
            Expanded(
              flex: 54,
              child: Column(
                mainAxisAlignment: MainAxisAlignment.center,
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  Container(
                    padding:
                        const EdgeInsets.symmetric(horizontal: 14, vertical: 6),
                    decoration: BoxDecoration(
                      color: cs.primaryContainer,
                      borderRadius: BorderRadius.circular(99),
                    ),
                    child: Text(
                      kind == LaunchOverlay.updateComplete
                          ? 'FORM ${prefs.lastAppVersion.isEmpty ? '旧版' : prefs.lastAppVersion}  →  FORM $ver'
                          : 'FORM $ver • Material 3 Expressive',
                      style: TextStyle(
                        fontFamily: kFontMono,
                        fontSize: 13,
                        color: cs.onPrimaryContainer,
                      ),
                    ),
                  ),
                  const SizedBox(height: 14),
                  Text(
                    kind == LaunchOverlay.updateComplete
                        ? '更新完了'
                        : 'Soniva へようこそ',
                    style: TextStyle(
                      fontFamily: kFontSans,
                      fontSize: 35,
                      fontWeight: FontWeight.w600,
                      color: cs.onSurface,
                    ),
                  ),
                  const SizedBox(height: 8),
                  Text(
                    kind == LaunchOverlay.updateComplete
                        ? 'さあ、音楽を楽しみましょう'
                        : 'YouTube Music・SoundCloud・ローカル音源を滑らかな Material 3 Expressive UI と高音質 DSEE / EQ で楽しめます。',
                    style: TextStyle(
                      fontFamily: kFontSans,
                      fontSize: 15.5,
                      color: cs.onSurfaceVariant,
                    ),
                  ),
                  if (kind == LaunchOverlay.initialSetup) ...[
                    const SizedBox(height: 18),
                    ConstrainedBox(
                      constraints: const BoxConstraints(maxWidth: 380),
                      child: M3ConnectedGroup(
                        labels: const ['ライト', 'ダーク', '自動'],
                        selected: switch (prefs.themeMode) { 1 => 0, 2 => 1, _ => 2 },
                        cs: cs,
                        onSelect: (i) => store.setPref(
                            'theme_mode', switch (i) { 0 => 1, 1 => 2, _ => 0 }),
                      ),
                    ),
                  ],
                  const SizedBox(height: 22),
                  cta,
                ],
              ),
            ),
          ],
        ),
      ),
    );
  }

  Widget _buildUpdateDialog(SonivaStore store, SonivaScheme cs) {
    final upd = store.state.update!;
    final nextVer = upd.tag.isNotEmpty ? upd.tag : upd.latest;
    return Stack(
      children: [
        GestureDetector(
          onTap: () {
            store.showUpdateDialog = false;
            setState(() {});
          },
          child: ColoredBox(color: Colors.black.withValues(alpha: 0.56)),
        ),
        Center(
          child: FrostedGlass(
            borderRadius: BorderRadius.circular(28),
            tint: cs.surfaceHigh,
            blur: store.state.prefs.blur,
            width: 510,
            padding: const EdgeInsets.all(24),
            boxShadow: [
              BoxShadow(
                color: Colors.black.withValues(alpha: 0.45),
                blurRadius: 28,
                offset: const Offset(0, 12),
              ),
            ],
            child: Column(
              mainAxisSize: MainAxisSize.min,
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Row(
                  children: [
                    Container(
                      width: 42,
                      height: 42,
                      decoration: BoxDecoration(
                        color: cs.primaryContainer,
                        shape: BoxShape.circle,
                      ),
                      child: Icon(Icons.auto_awesome_rounded,
                          color: cs.onPrimaryContainer),
                    ),
                    const SizedBox(width: 12),
                    Column(
                      crossAxisAlignment: CrossAxisAlignment.start,
                      children: [
                        Text(
                          '新しいアップデートが利用可能です',
                          style: TextStyle(
                            fontFamily: kFontSans,
                            fontSize: 17.5,
                            fontWeight: FontWeight.w600,
                            color: cs.onSurface,
                          ),
                        ),
                        Text(
                          'FORM ${store.state.version} → $nextVer',
                          style: TextStyle(
                            fontFamily: kFontMono,
                            fontSize: 12.5,
                            color: cs.primary,
                          ),
                        ),
                      ],
                    ),
                  ],
                ),
                const SizedBox(height: 14),
                Container(
                  width: double.infinity,
                  padding: const EdgeInsets.all(14),
                  decoration: BoxDecoration(
                    color: cs.surfaceContainer,
                    borderRadius: BorderRadius.circular(16),
                  ),
                  child: Text(
                    upd.notes.isEmpty
                        ? '最新の改善と不具合修正が含まれます。'
                        : upd.notes,
                    style: TextStyle(
                      fontFamily: kFontSans,
                      fontSize: 13.5,
                      color: cs.onSurfaceVariant,
                    ),
                  ),
                ),
                const SizedBox(height: 16),
                Row(
                  children: [
                    M3PillButton(
                      label: 'GitHub を開く',
                      icon: Icons.open_in_new_rounded,
                      cs: cs,
                      onTap: () => store
                          .postAction({'cmd': 'open_url', 'url': upd.htmlUrl}),
                    ),
                    const Spacer(),
                    M3PillButton(
                      label: 'あとで',
                      tonal: true,
                      cs: cs,
                      onTap: () {
                        store.showUpdateDialog = false;
                        setState(() {});
                      },
                    ),
                    const SizedBox(width: 8),
                    M3PillButton(
                      label: '更新する',
                      icon: Icons.download_rounded,
                      primary: true,
                      cs: cs,
                      onTap: () => store.postAction({
                        'cmd': 'open_url',
                        'url':
                            upd.assetUrl.isNotEmpty ? upd.assetUrl : upd.htmlUrl,
                      }),
                    ),
                  ],
                ),
              ],
            ),
          ),
        ),
      ],
    );
  }
}
