import 'dart:async';
import 'dart:io';
import 'dart:math' as math;
import 'dart:ui';

import 'package:flutter/gestures.dart';
import 'package:flutter/material.dart';
import 'package:flutter/physics.dart';
import 'package:flutter/services.dart';

import 'engine.dart';
import 'mix_studio.dart';
import 'models.dart';
import 'motion_kit.dart';
import 'player.dart';
import 'screens.dart';
import 'settings.dart';
import 'setup_popup.dart';

void main() {
  WidgetsFlutterBinding.ensureInitialized();
  // Cap Flutter uncompressed RGBA image cache to 20 MB (down from 100 MB default) with zero visual degradation!
  PaintingBinding.instance.imageCache.maximumSize = 80;
  PaintingBinding.instance.imageCache.maximumSizeBytes = 20 << 20;
  runApp(const SonivaRootApp());
}

/// Reliably detects whether ANY text input (`TextField` / `EditableText`) holds keyboard focus:
/// `EditableText` wraps an inner `Focus` widget, so `primaryFocus.context.widget` is `Focus` — NOT `EditableText`!
bool isTextInputFocused([FocusNode? focus]) {
  final ctx = (focus ?? FocusManager.instance.primaryFocus)?.context;
  if (ctx == null) return false;
  if (ctx.widget is EditableText) return true;
  return ctx.findAncestorWidgetOfExactType<EditableText>() != null ||
      ctx.findAncestorStateOfType<EditableTextState>() != null;
}

class SonivaRootApp extends StatefulWidget {
  final SonivaStore? injectedStore;
  const SonivaRootApp({super.key, this.injectedStore});

  @override
  State<SonivaRootApp> createState() => _SonivaRootAppState();
}

class _SonivaRootAppState extends State<SonivaRootApp>
    with SingleTickerProviderStateMixin {
  late final SonivaStore _store = widget.injectedStore ?? SonivaStore();
  late final AnimationController _scaleCtrl = AnimationController.unbounded(
    vsync: this,
    value: _store.uiScale,
  );
  late final ValueNotifier<bool> _darkN =
      ValueNotifier<bool>(_store.state.coreScheme.dark);
  late double _lastScaleTarget = _store.uiScale;

  @override
  void initState() {
    super.initState();
    _store.addListener(_onScaleCheck);
    if (widget.injectedStore == null) {
      unawaited(_store.start());
    }
  }

  void _onScaleCheck() {
    final nextDark = _store.state.coreScheme.dark;
    if (_darkN.value != nextDark) _darkN.value = nextDark;
    final target = _store.uiScale;
    if ((target - _lastScaleTarget).abs() > 0.001) {
      _lastScaleTarget = target;
      _scaleCtrl.animateWith(SpringSimulation(
        SonivaMotion.spatialDefault,
        _scaleCtrl.value.clamp(0.85, 1.40),
        target,
        _scaleCtrl.velocity.clamp(-4.0, 4.0),
      ));
    }
  }

  @override
  void dispose() {
    _store.removeListener(_onScaleCheck);
    _scaleCtrl.dispose();
    _darkN.dispose();
    if (widget.injectedStore == null) {
      _store.dispose();
    }
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    // Only rebuild MaterialApp when light/dark Brightness actually flips (not on every store tick!)
    return ValueListenableBuilder<bool>(
      valueListenable: _darkN,
      builder: (_, isDark, _) => MaterialApp(
        title: 'Soniva',
        debugShowCheckedModeBanner: false,
        scrollBehavior: const SonivaScrollBehavior(),
        theme: ThemeData(
          fontFamily: kFontSans,
          brightness: isDark ? Brightness.dark : Brightness.light,
          useMaterial3: true,
        ),
        builder: (context, child) {
          final mq = MediaQuery.of(context);
          return AnimatedBuilder(
            animation: _scaleCtrl,
            child: child,
            builder: (_, c) => MediaQuery(
              data: mq.copyWith(
                textScaler: TextScaler.linear(_scaleCtrl.value.clamp(0.85, 1.40)),
              ),
              child: c!,
            ),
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

  // Smooth Material color-scheme cross-fade morphing (`560ms` liquid accent & theme flow!)
  late final AnimationController _schemeCtrl = AnimationController(
    vsync: this,
    duration: const Duration(milliseconds: 560),
    value: 1.0,
  );
  SonivaScheme _coreFrom = const SonivaScheme();
  SonivaScheme _coreTo = const SonivaScheme();
  SonivaScheme _playerFrom = const SonivaScheme();
  SonivaScheme _playerTo = const SonivaScheme();
  String _lastPrecachedArt = '';

  // Isolated ValueNotifier for volume floating odometer chip (never rebuilds root shell on hover!)
  final ValueNotifier<bool> _volHoverN = ValueNotifier<bool>(false);

  // Notification chip vertical slide controller
  late final AnimationController _snackCtrl = AnimationController(
    vsync: this,
    duration: const Duration(milliseconds: 250),
  );
  bool _lastSnackVis = false;

  // Debounce between native WM_APPCOMMAND/XBUTTON and Flutter Listener side-button events
  int _lastSideNavMs = 0;
  final GlobalKey<MorphNowPlayingOverlayState> _playerOverlayKey = GlobalKey();
  final GlobalKey _homeOutputBtnKey = GlobalKey();
  GlobalKey? _activePopupAnchor;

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
      onCloseRequested: widget.store.requestAppClose,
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
    // Pre-cache 512px artwork ahead of opening Now Playing -> ZERO grey flash on expand!
    final th = widget.store.state.current?.th ?? '';
    if (th.isNotEmpty && th != _lastPrecachedArt && mounted) {
      final url512 = widget.store.artUrl(th, size: 512);
      if (url512.isNotEmpty) {
        _lastPrecachedArt = th;
        unawaited(precacheImage(
          NetworkImage(url512, headers: widget.store.authHeaders),
          context,
        ).catchError((_) {}));
      }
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
    if (_playerOverlayKey.currentState?.hasOpenPopup == true) {
      _playerOverlayKey.currentState?.dismissOpenPopup();
      return;
    }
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
      _coreFrom, _coreTo, Curves.easeInOutCubic.transform(_schemeCtrl.value));

  SonivaScheme get _activePlayerScheme => SonivaScheme.lerp(_playerFrom,
      _playerTo, Curves.easeInOutCubic.transform(_schemeCtrl.value));

  void _setPlayerExpanded(bool open) {
    if (open) {
      _playerOverlayKey.currentState?.dismissOpenPopup();
      FocusManager.instance.primaryFocus?.unfocus();
    }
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

  KeyEventResult _onKey(FocusNode node, KeyEvent ev) {
    if (ev is! KeyDownEvent) return KeyEventResult.ignored;
    // Never hijack ANY key (Space, M, Arrows, IME Escape/Enter) while a text input is focused!
    if (isTextInputFocused(FocusManager.instance.primaryFocus)) {
      return KeyEventResult.ignored;
    }
    final ctrl = HardwareKeyboard.instance.isControlPressed ||
        HardwareKeyboard.instance.isMetaPressed;
    final alt = HardwareKeyboard.instance.isAltPressed;
    if (ev.logicalKey == LogicalKeyboardKey.escape) {
      if (widget.store.showCloseConfirmDialog) {
        widget.store.dismissCloseConfirm();
        return KeyEventResult.handled;
      }
      if (widget.store.pendingAddToSetlistSong != null) {
        widget.store.closeAddToSetlistModal();
        return KeyEventResult.handled;
      }
      if (widget.store.mixEditorPairIdx != null) {
        widget.store.closeMixEditor();
        return KeyEventResult.handled;
      }
      if (widget.store.activeSetlistDetail != null) {
        widget.store.closeSetlist();
        return KeyEventResult.handled;
      }
      if (widget.store.showUpdateDialog) {
        widget.store.dismissUpdateDialog();
        return KeyEventResult.handled;
      }
      if (_playerOverlayKey.currentState?.hasOpenPopup == true) {
        _playerOverlayKey.currentState?.dismissOpenPopup();
        return KeyEventResult.handled;
      }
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
      return KeyEventResult.handled;
    }
    return KeyEventResult.ignored;
  }

  @override
  void dispose() {
    WindowBridge.setNavigationHandler(
      onBack: null,
      onForward: null,
      onCloseRequested: null,
    );
    widget.store.removeListener(_onStoreChanged);
    _expandCtrl.dispose();
    _schemeCtrl.dispose();
    _snackCtrl.dispose();
    _volHoverN.dispose();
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
          // Isolate _expandCtrl & _snackCtrl into leaf builders so expand/collapse & toasts
          // NEVER rebuild Home/Search/Library/Settings screens on every animation frame!
          animation: Listenable.merge([store, _schemeCtrl]),
          builder: (context, _) {
            final cs = _activeCoreScheme;
            final ps = _activePlayerScheme;

            final bool inMixEditor = store.activeSetlistDetail != null &&
                store.mixEditorPairIdx != null &&
                store.mixEditorPairIdx! <
                    store.activeSetlistDetail!.songs.length - 1;
            final bool inSetlist =
                !inMixEditor && store.activeSetlistDetail != null;
            final bool inBrowse =
                !inMixEditor && !inSetlist && store.browse != null;
            final Widget activeScreen;
            final Object screenKey;
            if (inMixEditor) {
              activeScreen = MixStudioEditor(
                store: store,
                cs: cs,
                setlist: store.activeSetlistDetail!,
                pairIdx: store.mixEditorPairIdx!,
              );
              screenKey =
                  'mix_${store.activeSetlistDetail!.id}_${store.mixEditorPairIdx}';
            } else if (inSetlist) {
              activeScreen = SetlistDetailScreen(store: store, cs: cs);
              screenKey = 'setlist_${store.activeSetlistDetail!.id}';
            } else if (inBrowse) {
              activeScreen = BrowseScreen(store: store, cs: cs);
              screenKey = 'browse_${store.browse!.title}';
            } else {
              screenKey = store.activeTab;
              activeScreen = switch (store.activeTab) {
                DesktopTab.home => HomeScreen(
                  store: store,
                  cs: cs,
                  outputBtnKey: _homeOutputBtnKey,
                  outputBtnHidden: _activePopupAnchor == _homeOutputBtnKey,
                  onOpenOutput: () => _playerOverlayKey.currentState
                      ?.openOutputPopupFrom(_homeOutputBtnKey),
                ),
                DesktopTab.search => SearchScreen(store: store, cs: cs),
                DesktopTab.library => LibraryScreen(store: store, cs: cs),
                DesktopTab.settings =>
                  SettingsScreen(store: store, cs: cs, ps: ps),
              };
            }

            final mainContent = Padding(
              padding: const EdgeInsets.only(top: 44),
              child: SonivaTransitionSwitcher(
                pageKey: screenKey,
                forward: (inBrowse || inSetlist || inMixEditor)
                    ? store.browseDirection >= 0
                    : store.tabDirection >= 0,
                duration: const Duration(milliseconds: 580),
                // Keep ONLY Home alive offstage; Search/Library/Settings release render trees & preview textures on exit!
                keepAliveKeys: const {
                  DesktopTab.home,
                },
                child: activeScreen,
              ),
            );

            final bool fgInvertDots =
                store.state.prefs.desktopEvForegroundInvertDots;

            return MotionBlurConfig(
              enabled: store.state.prefs.desktopMotionBlur,
              child: Scaffold(
              backgroundColor: cs.surface,
              body: Stack(
                fit: StackFit.expand,
                children: [
                  // 0) Fixed sparse Everything dot-matrix on background canvas (mobile `NothingCanvasFrame` parity!)
                  if (!fgInvertDots && cs.style.ev > 0.01)
                    Positioned.fill(
                      child: NothingDotFieldOverlay(
                        key: const Key('everything_bg_dots'),
                        dark: cs.dark,
                        strength: cs.style.ev,
                        invertForeground: false,
                      ),
                    ),

                  // 1) Main Content: Offstage + TickerMode paused whenever Now Playing or Setup Popup
                  //    fully covers the screen -> ZERO wasted background tickers or overdraw!
                  AnimatedBuilder(
                    animation: _expandCtrl,
                    child: mainContent,
                    builder: (_, child) {
                      final fullyCovered = _expandCtrl.value >= 0.999;
                      final pauseTickers =
                          fullyCovered || store.launchOverlay != null;
                      return TickerMode(
                        enabled: !pauseTickers,
                        child: Offstage(
                          offstage: fullyCovered,
                          child: child,
                        ),
                      );
                    },
                  ),

                  // 2) Unified TRUE SINGLE-INSTANCE Morph Now Playing + Always-Visible Dock!
                  MorphNowPlayingOverlay(
                    key: _playerOverlayKey,
                    store: store,
                    cs: cs,
                    ps: ps,
                    expandAnim: _expandCtrl,
                    onExpand: () => _setPlayerExpanded(true),
                    onCollapse: () => _setPlayerExpanded(false),
                    onPopupAnchorChanged: (anchor) {
                      if (mounted && _activePopupAnchor != anchor) {
                        setState(() => _activePopupAnchor = anchor);
                      }
                    },
                    showDock: true,
                    dockBuilder: (ctx, expandP, dockScheme, dm, playBarShell) =>
                        _buildBottomDock(
                            store, dockScheme, expandP, dm, playBarShell),
                    dockOverlayBuilder: (ctx, expandP, dockScheme, dm) =>
                        _buildDockVolumeOverlay(store, dockScheme, dm),
                  ),

                  // 4) Blurred-Backdrop Popup Setup Wizard / Update Complete Overlay!
                  if (store.launchOverlay != null)
                    SonivaSetupPopup(
                      store: store,
                      kind: store.launchOverlay!,
                      cs: cs,
                      skippable: store.setupSkippable,
                    ),

                  // 5) Update Available Modal (Spring-animated, Markdown-formatted, pinned actions!)
                  if (store.showUpdateDialog &&
                      store.state.update?.status == 'available')
                    SonivaUpdateDialog(store: store, cs: cs),

                  // 5b) Quick Add-to-Setlist (Mix) & Add-to-Playlist Spring-Animated Blurred Modals
                  AddToSetlistModalHost(
                    store: store,
                    cs: cs,
                    song: store.pendingAddToSetlistSong,
                  ),
                  AddToPlaylistModalHost(
                    store: store,
                    cs: cs,
                    song: store.pendingAddToPlaylistSong,
                  ),

                  // 5c) Close-While-Playing Confirmation Modal (Spring-Blurred, Toggleable in Settings)
                  _CloseConfirmModalHost(
                    store: store,
                    cs: _expandCtrl.value > 0.5 ? ps : cs,
                  ),

                  // 6) Pure Vertical-Slide Frosted Notification Chip (isolated AnimatedBuilder!)
                  AnimatedBuilder(
                    animation: Listenable.merge([_snackCtrl, _expandCtrl]),
                    builder: (_, _) {
                      if (_snackCtrl.value <= 0.01 || store.snackText.isEmpty) {
                        return const SizedBox.shrink();
                      }
                      final p = _expandCtrl.value.clamp(0.0, 1.0);
                      return _buildSnackChip(store, p > 0.5 ? ps : cs);
                    },
                  ),

                  // 7) PC-Exclusive Foreground Inverted Everything Dots (`https://jp.nothing.tech/` 1-draw-call replica!)
                  //    Sits in front of all app content, Now Playing & Dock, right below the fixed 44px Titlebar!
                  if (fgInvertDots)
                    Positioned.fill(
                      child: AnimatedBuilder(
                        animation: _expandCtrl,
                        builder: (_, _) {
                          final p = _expandCtrl.value.clamp(0.0, 1.0);
                          final evStrength =
                              cs.style.ev * (1.0 - p) +
                                  math.max(cs.style.ev, ps.artStyle.ev) * p;
                          if (evStrength <= 0.01) {
                            return const SizedBox.shrink();
                          }
                          return NothingDotFieldOverlay(
                            key: const Key('everything_fg_invert_dots'),
                            dark: cs.dark,
                            strength: evStrength,
                            invertForeground: true,
                          );
                        },
                      ),
                    ),

                  // 8) Seamless Transparent 44px Titlebar pinned on top (isolated AnimatedBuilder!)
                  Positioned(
                    top: 0,
                    left: 0,
                    right: 0,
                    height: 44,
                    child: AnimatedBuilder(
                      animation: _expandCtrl,
                      builder: (_, _) => _buildTitlebar(
                          store, cs, ps, _expandCtrl.value.clamp(0.0, 1.0)),
                    ),
                  ),
                ],
              ),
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

    Widget syncChip(String lbl, Color bg, Color fg, {IconData? icon}) {
      final dotCol = Color.lerp(fg, kNothingRed, cs.style.ev)!;
      return Container(
          padding: const EdgeInsets.symmetric(horizontal: 9, vertical: 3),
          decoration: BoxDecoration(
            color: bg.withValues(alpha: 0.84 * badgeA),
            borderRadius: BorderRadius.circular(99),
          ),
          child: Row(
            mainAxisSize: MainAxisSize.min,
            children: [
              if (icon != null)
                Icon(icon, size: 12, color: dotCol.withValues(alpha: badgeA))
              else
                Container(
                  width: 6,
                  height: 6,
                  decoration: BoxDecoration(
                    color: dotCol.withValues(alpha: badgeA),
                    shape: BoxShape.circle,
                  ),
                ),
              const SizedBox(width: 4.5),
              Text(
                lbl,
                style: TextStyle(
                  fontFamily: cs.style.ev > 0.5 ? kFontMono : kFontSans,
                  fontSize: 11.5,
                  fontWeight: FontWeight.w600,
                  color: fg.withValues(alpha: badgeA),
                ),
              ),
            ],
          ),
        );
    }

    final isMac = Platform.isMacOS;
    return Padding(
      padding: EdgeInsets.only(left: isMac ? 78 : 18, right: 10),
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
                      syncChip(
                        'YTM',
                        cs.primaryContainer,
                        cs.onPrimaryContainer,
                        icon: trackSourceIcon(TrackSourceKind.ytm),
                      ),
                      const SizedBox(width: 6),
                    ],
                    if (auth.scLoggedIn) ...[
                      syncChip(
                        'SC',
                        cs.tertiaryContainer,
                        cs.onTertiaryContainer,
                        icon: trackSourceIcon(TrackSourceKind.soundCloud),
                      ),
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
          if (!isMac) ...[
            _winBtn(Icons.remove_rounded, fgMuted, WindowBridge.minimize),
            const SizedBox(width: 4),
            _winBtn(Icons.crop_square_rounded, fgMuted,
                WindowBridge.toggleMaximize),
            const SizedBox(width: 4),
            _winBtn(
              Icons.close_rounded,
              fgMuted,
              store.requestAppClose,
              key: const Key('titlebar_close_btn'),
            ),
          ],
        ],
      ),
    );
  }

  Widget _winBtn(IconData ic, Color fgMuted, VoidCallback onTap, {Key? key}) {
    return M3IconBtn(
      key: key,
      icon: ic,
      size: 34,
      iconSize: 17,
      fg: fgMuted,
      bg: Colors.transparent,
      radius: 14,
      onTap: onTap,
    );
  }

  Widget _buildBottomDock(SonivaStore store, SonivaScheme cs, double p,
      DockMetrics dm, Widget playBarShell) {
    final blur = store.state.prefs.blur;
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
        labelReveal: dm.showLabelsP,
        pillColor: cs.tabPillFill,
        activeFg: cs.tabActiveFg,
        inactiveFg: cs.onSurfaceVariant,
        fontFamily: cs.style.ev > 0.5 ? kFontMono : kFontSans,
        onSelect: (i) {
          if (_playerOpen) _setPlayerExpanded(false);
          store.selectTab(DesktopTab.values[i]);
        },
      ),
    );

    // (3) Volume Pill (collapses cleanly to 1-icon circle in narrow mode & expands on hover!)
    final effVol = store.effectiveVolume;
    final isZero = store.muted || effVol < 0.005;
    final volRev = dm.volContentReveal;
    final volPadL = lerpDouble(14.0, 8.0, volRev)!;
    final volPadR = lerpDouble(14.0, 14.0, volRev)!;

    // Claims exclusive pointer & PointerScrollEvent ownership on EVERY dock pill so hovering,
    // clicking, dragging, or scrolling on Tabs, PlayBar, Volume, or Settings NEVER leaks underneath!
    Widget absorbDockWheel(
      Widget child, {
      void Function(PointerScrollEvent)? onScroll,
    }) {
      return MouseRegion(
        opaque: true,
        child: Listener(
          behavior: HitTestBehavior.opaque,
          onPointerSignal: (ev) {
            if (ev is PointerScrollEvent) {
              GestureBinding.instance.pointerSignalResolver.register(ev, (e) {
                onScroll?.call(e as PointerScrollEvent);
              });
            }
          },
          child: child,
        ),
      );
    }

    final volPill = MouseRegion(
      key: const Key('dock_volume_hover_region'),
      onEnter: (_) => _volHoverN.value = true,
      onExit: (_) => _volHoverN.value = false,
      child: absorbDockWheel(
        onScroll: (ev) {
          if (ev.scrollDelta.dy.abs() > 0.01) {
            final delta = ev.scrollDelta.dy < 0 ? 0.05 : -0.05;
            store.setVolume((effVol + delta).clamp(0.0, 1.0));
          }
        },
        FrostedGlass(
          borderRadius: BorderRadius.circular(kDockHeight * 0.5),
          tint: cs.dockFill(),
          blur: blur,
          width: dm.volW,
          height: kDockHeight,
          padding: EdgeInsets.only(left: volPadL, right: volPadR),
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
                onTap: store.toggleMute,
              ),
              if (volRev > 0.20)
                Expanded(
                  child: ClipRect(
                    child: Opacity(
                      opacity: ((volRev - 0.20) / 0.80).clamp(0.0, 1.0),
                      child: SonivaSmoothVolumeSlider(
                        value: effVol,
                        cs: cs,
                        muted: isZero,
                        onChanged: store.setVolume,
                      ),
                    ),
                  ),
                ),
            ],
          ),
        ),
      ),
    );

    // (4) Rightmost Settings Circle Button (remains fixed 64x64 even in narrow mode!)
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
              color: setActive ? cs.tabPillFill : Colors.transparent,
              shape: BoxShape.circle,
            ),
            child: Icon(
              Icons.settings_rounded,
              size: 24,
              color: setActive ? cs.tabActiveFg : cs.onSurfaceVariant,
            ),
          ),
        ),
      ),
    );

    // Pure stationary blur + fade-out for Right-Zone neighbors during narrow hover (GPU-composited!).
    final motionBlurOn = store.state.prefs.desktopMotionBlur;
    Widget blurFadePush(Widget child, double vis) {
      final v = vis.clamp(0.0, 1.0);
      if (v >= 0.995) return child;
      final alpha = (motionBlurOn
              ? Curves.easeOutCubic.transform(v)
              : Curves.easeInOutCubic.transform(v))
          .clamp(0.0, 1.0);
      final sigma = motionBlurOn ? (5.0 * (1.0 - v)) : 0.0;
      return IgnorePointer(
        ignoring: v < 0.35,
        child: MotionBlurOpacity(
          opacity: alpha,
          blurSigma: sigma,
          child: RepaintBoundary(child: child),
        ),
      );
    }

    // Two cleanly separated zones:
    // - Left Zone (`dm.tabRect`): Home / Search / Library — NEVER touched!
    // - Right Zone (`dm.rightZoneRect`): PlayBar / Volume / Settings — active hovered pill renders on top
    //   while stationary neighbors simply blur+fade out in place!
    return LayoutBuilder(
      builder: (_, box) {
        final winW = box.maxWidth;
        final rzLeft = dm.narrowP > 0.05 ? dm.rightZoneRect.left : 0.0;
        final rzW = math.max(1.0, winW - rzLeft);

        final playItem = Positioned(
          left: dm.playbarRect.left - rzLeft,
          bottom: kDockBottomPad,
          width: dm.playbarRect.width,
          height: kDockHeight,
          child: absorbDockWheel(blurFadePush(playBarShell, dm.barPushVis)),
        );
        final volItem = Positioned(
          left: dm.volRect.left - rzLeft,
          bottom: kDockBottomPad,
          width: dm.volRect.width,
          height: kDockHeight,
          child: blurFadePush(volPill, dm.volPushVis),
        );
        final setItem = Positioned(
          left: dm.setRect.left - rzLeft,
          bottom: kDockBottomPad,
          width: dm.setRect.width,
          height: kDockHeight,
          child: absorbDockWheel(blurFadePush(setBtn, dm.setPushVis)),
        );
        // Keep expanding hovered pill cleanly on top in z-order over stationary fading neighbors
        final rightChildren = dm.volContentReveal > dm.barContentReveal
            ? [setItem, playItem, volItem]
            : [setItem, volItem, playItem];

        // Opaque dock-strip hit shield covering Tab..Settings (+ small inter-pill gaps & corners)
        // so background cards / song rows / Player controls NEVER steal clicks, hovers, or wheel events!
        final dockShieldLeft = dm.tabRect.left;
        final dockShieldRight = math.max(
          dm.setRect.right,
          math.max(dm.playbarRect.right, dm.volRect.right),
        );
        final dockShieldW = math.max(1.0, dockShieldRight - dockShieldLeft);

        return RepaintBoundary(
          child: BackdropGroup(
            child: Stack(
              clipBehavior: Clip.none,
              children: [
                Positioned(
                  key: const Key('dock_hit_shield'),
                  left: dockShieldLeft,
                  bottom: kDockBottomPad,
                  width: dockShieldW,
                  height: kDockHeight,
                  child: absorbDockWheel(
                    GestureDetector(
                      behavior: HitTestBehavior.opaque,
                      onTap: () {},
                      onDoubleTap: () {},
                      onLongPress: () {},
                      child: const SizedBox.expand(),
                    ),
                  ),
                ),

                // LEFT ZONE: Home / Search / Library (strictly untouched + wheel-isolated!)
                Positioned(
                  left: dm.tabRect.left,
                  bottom: kDockBottomPad,
                  width: dm.tabRect.width,
                  height: kDockHeight,
                  child: absorbDockWheel(tabPill),
                ),

                // RIGHT ZONE: PlayBar / Volume / Settings
                Positioned(
                  left: rzLeft,
                  bottom: 0,
                  width: rzW,
                  height: kDockHeight + kDockBottomPad + 48.0,
                  child: ClipRect(
                    clipBehavior: dm.narrowP > 0.05 ? Clip.hardEdge : Clip.none,
                    child: Stack(
                      clipBehavior: Clip.none,
                      children: rightChildren,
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

  /// Floating frosted 3D Odometer Volume % pill rendered on Layer 3.8 (ABOVE 3-tab strip)
  /// with standalone ungrouped `BackdropFilter` so real frosted blur applies over `"関連"` & stage!
  Widget _buildDockVolumeOverlay(
      SonivaStore store, SonivaScheme cs, DockMetrics dm) {
    final blur = store.state.prefs.blur;
    final effVol = store.effectiveVolume;
    final isZero = store.muted || effVol < 0.005;
    final volChip = ValueListenableBuilder<bool>(
      valueListenable: _volHoverN,
      builder: (_, volHover, _) => AnimatedOpacity(
        duration: const Duration(milliseconds: 160),
        opacity: volHover ? 1.0 : 0.0,
        child: AnimatedSlide(
          duration: const Duration(milliseconds: 200),
          curve: SonivaMotion.sharpEnter,
          offset: volHover ? Offset.zero : const Offset(0, 0.25),
          child: FrostedGlass(
            key: const Key('dock_volume_chip'),
            grouped: false,
            borderRadius: BorderRadius.circular(99),
            tint: cs.dockFill(),
            blur: blur,
            height: 34,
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
                  isZero ? Icons.volume_off_rounded : Icons.volume_up_rounded,
                  size: 15,
                  color: isZero ? cs.error : cs.signalAccent,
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
    );
    return LayoutBuilder(
      builder: (_, box) {
        final winW = box.maxWidth;
        const chipW = 90.0;
        final chipLeft = (dm.volRect.center.dx - chipW * 0.5)
            .clamp(8.0, math.max(8.0, winW - chipW - 8.0))
            .toDouble();
        return Stack(
          clipBehavior: Clip.none,
          children: [
            Positioned(
              left: chipLeft,
              bottom: kDockBottomPad + kDockHeight + 8.0,
              width: chipW,
              child: Center(child: volChip),
            ),
          ],
        );
      },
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
}

class _CloseConfirmModalHost extends StatelessWidget {
  final SonivaStore store;
  final SonivaScheme cs;

  const _CloseConfirmModalHost({
    required this.store,
    required this.cs,
  });

  @override
  Widget build(BuildContext context) {
    final cur = store.state.current;
    final ev = cs.style.ev > 0.5;
    final closeBg = ev ? kNothingRed : cs.error;
    final closeFg = ev ? Colors.white : cs.onError;

    return SpringBlurredModal(
      open: store.showCloseConfirmDialog,
      onDismiss: store.dismissCloseConfirm,
      cs: cs,
      builder: (_) => Container(
        key: const Key('close_confirm_dialog'),
        width: 420,
        padding: const EdgeInsets.all(24),
        decoration: BoxDecoration(
          color: cs.surface,
          borderRadius: BorderRadius.circular(cs.cardRadius),
          boxShadow: [
            BoxShadow(
              color: Colors.black.withValues(alpha: 0.44),
              blurRadius: 34,
              offset: const Offset(0, 14),
            ),
          ],
        ),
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
                    borderRadius: BorderRadius.circular(14),
                  ),
                  child: Icon(
                    Icons.music_note_rounded,
                    size: 22,
                    color: cs.onPrimaryContainer,
                  ),
                ),
                const SizedBox(width: 14),
                Expanded(
                  child: Column(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      Text(
                        '本当に閉じますか？',
                        style: TextStyle(
                          fontFamily: kFontSans,
                          fontSize: 18.5,
                          fontWeight: FontWeight.w700,
                          color: cs.onSurface,
                        ),
                      ),
                      const SizedBox(height: 2),
                      Text(
                        '現在音楽を再生中です',
                        style: TextStyle(
                          fontFamily: kFontSans,
                          fontSize: 12.5,
                          color: cs.onSurfaceVariant,
                        ),
                      ),
                    ],
                  ),
                ),
              ],
            ),
            if (cur != null) ...[
              const SizedBox(height: 16),
              Container(
                padding: const EdgeInsets.all(10),
                decoration: BoxDecoration(
                  color: cs.surfaceContainer,
                  borderRadius: BorderRadius.circular(
                    (cs.cardRadius * 0.62).clamp(10.0, 16.0),
                  ),
                ),
                child: Row(
                  children: [
                    SonivaArt(
                      url: store.artUrl(cur.th, size: 160),
                      headers: store.authHeaders,
                      size: 44,
                      radius: ev ? 8 : 10,
                      cs: cs,
                    ),
                    const SizedBox(width: 12),
                    Expanded(
                      child: Column(
                        crossAxisAlignment: CrossAxisAlignment.start,
                        children: [
                          Text(
                            cur.t,
                            maxLines: 1,
                            overflow: TextOverflow.ellipsis,
                            style: TextStyle(
                              fontFamily: kFontSans,
                              fontSize: 13.5,
                              fontWeight: FontWeight.w600,
                              color: cs.onSurface,
                            ),
                          ),
                          const SizedBox(height: 2),
                          Text(
                            cur.displayArtist,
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
                  ],
                ),
              ),
            ],
            const SizedBox(height: 12),
            Text(
              'この確認は「設定 ＞ 再生と動作」からオフにできます。',
              style: TextStyle(
                fontFamily: kFontSans,
                fontSize: 11.5,
                color: cs.onSurfaceVariant.withValues(alpha: 0.82),
              ),
            ),
            const SizedBox(height: 20),
            Row(
              mainAxisAlignment: MainAxisAlignment.end,
              children: [
                M3PillButton(
                  key: const Key('close_confirm_cancel'),
                  label: 'キャンセル',
                  cs: cs,
                  onTap: store.dismissCloseConfirm,
                ),
                const SizedBox(width: 10),
                SpringPress(
                  scaleTo: 0.94,
                  onTap: () => unawaited(store.confirmAndClose()),
                  child: Container(
                    key: const Key('close_confirm_accept'),
                    padding: const EdgeInsets.symmetric(
                      horizontal: 18,
                      vertical: 10,
                    ),
                    decoration: BoxDecoration(
                      color: closeBg,
                      borderRadius: BorderRadius.circular(cs.buttonRadius),
                    ),
                    child: Text(
                      '閉じる',
                      style: TextStyle(
                        fontFamily: ev ? kFontMono : kFontSans,
                        fontSize: 13.5,
                        fontWeight: FontWeight.w600,
                        color: closeFg,
                      ),
                    ),
                  ),
                ),
              ],
            ),
          ],
        ),
      ),
    );
  }
}
