import 'dart:async';
import 'dart:math' as math;
import 'dart:ui';

import 'package:flutter/material.dart';
import 'package:flutter/physics.dart';
import 'package:flutter/services.dart';

import 'engine.dart';
import 'models.dart';
import 'motion_kit.dart';
import 'screens.dart';

enum _PlayerPopup { output, bpm, quick, playlist }

const double kDockHeight = 64.0;
const double kDockBottomPad = 14.0;

/// Pure helper matching mobile `JacketSwipeMath` while tapering fully to 0.0 off-screen (unit-tested).
class JacketSwipePose {
  final double tx;
  final double rotRad;
  final double alpha;
  const JacketSwipePose(this.tx, this.rotRad, this.alpha);
}

JacketSwipePose computeJacketDragPose(double dx, double width) {
  final w = math.max(1.0, width);
  final alpha = (1.0 - dx.abs() / (w * 1.15)).clamp(0.0, 1.0);
  return JacketSwipePose(
    dx * 0.85,
    (dx / 48.0) * (math.pi / 180.0),
    alpha,
  );
}

/// Pure helper matching mobile's unauthenticated Like protection (unit-tested).
bool canLikeSong(Song? song, AuthInfo auth) {
  if (song == null || song.isLocal) return false;
  return song.isSoundCloud ? auth.scLoggedIn : auth.ytmLoggedIn;
}

/// Shared dock layout metrics so PlayBar and Now Playing morph share exact pixel coordinates.
class DockMetrics {
  final bool compact;
  final bool ultra;
  final bool showLabels;
  final double gap;
  final double tabSlotW;
  final double tabW;
  final double barW;
  final double volW;
  final double setW;
  final Rect playbarRect;

  const DockMetrics({
    required this.compact,
    required this.ultra,
    required this.showLabels,
    required this.gap,
    required this.tabSlotW,
    required this.tabW,
    required this.barW,
    required this.volW,
    required this.setW,
    required this.playbarRect,
  });
}

DockMetrics computeDockMetrics(Size win, bool showLabelsPref) {
  final compact = win.width < 920;
  final ultra = win.width < 660;
  final showLabels = showLabelsPref && !compact;
  final gap = ultra ? 6.0 : 8.0;
  final tabSlotW = showLabels ? 114.0 : 66.0;
  final tabW = tabSlotW * 3.0 + 16.0;
  final barW = ultra ? 214.0 : compact ? 276.0 : 368.0;
  final volW = ultra ? 128.0 : 164.0;
  const setW = kDockHeight;
  final totalW = tabW + gap + barW + gap + volW + gap + setW;
  final startX = math.max(10.0, (win.width - totalW) * 0.5);
  final playbarRect = Rect.fromLTWH(
    startX + tabW + gap,
    math.max(0.0, win.height - kDockBottomPad - kDockHeight),
    barW,
    kDockHeight,
  );
  return DockMetrics(
    compact: compact,
    ultra: ultra,
    showLabels: showLabels,
    gap: gap,
    tabSlotW: tabSlotW,
    tabW: tabW,
    barW: barW,
    volW: volW,
    setW: setW,
    playbarRect: playbarRect,
  );
}

Rect computePlaybarOriginRect(Size win, bool showLabelsPref) =>
    computeDockMetrics(win, showLabelsPref).playbarRect;

/// GPU-cached blurred artwork backdrop so the 38px Gaussian blur is NEVER recomputed during morph frames!
class _CachedBlurredBackdrop extends StatelessWidget {
  final String artUrl;
  final Map<String, String> headers;
  final Color baseBg;
  final bool dark;

  const _CachedBlurredBackdrop({
    required this.artUrl,
    required this.headers,
    required this.baseBg,
    required this.dark,
  });

  @override
  Widget build(BuildContext context) {
    return RepaintBoundary(
      child: Stack(
        fit: StackFit.expand,
        children: [
          ColoredBox(color: baseBg),
          if (artUrl.isNotEmpty)
            ImageFiltered(
              imageFilter: ImageFilter.blur(sigmaX: 38, sigmaY: 38),
              child: Image.network(
                artUrl,
                headers: headers,
                fit: BoxFit.cover,
                gaplessPlayback: true,
                errorBuilder: (_, _, _) => const SizedBox.shrink(),
              ),
            ),
          DecoratedBox(
            decoration: BoxDecoration(
              gradient: LinearGradient(
                begin: Alignment.topCenter,
                end: Alignment.bottomCenter,
                stops: const [0.0, 0.55, 1.0],
                colors: [
                  baseBg.withValues(alpha: dark ? 0.40 : 0.52),
                  baseBg.withValues(alpha: dark ? 0.74 : 0.80),
                  baseBg.withValues(alpha: 0.94),
                ],
              ),
            ),
          ),
        ],
      ),
    );
  }
}

/// Unified Apple-Smooth Shared-Element Morphing Full Now Playing Shell:
/// - Cached GPU backdrop (`RepaintBoundary`) -> locked 120–240Hz morph with zero per-frame blur recompute!
/// - Reuses exact PlayBar elements flying seamlessly into Full Now Playing (with smoothstep scale & transport arc).
/// - Landscape 3-tabs (`次に再生 / 歌詞 / 関連`): smoothly glides Controls UNDER the Jacket on the left (`drawerP: 0..1`)
///   while frameless content blooms into the right half (exact mobile landscape parity!).
/// - Physical spring pause/scrub shrink + jacket long-press shrink (`0.92x`) + always-on asymmetric fade mask!
class MorphNowPlayingOverlay extends StatefulWidget {
  final SonivaStore store;
  final SonivaScheme ps;
  final Animation<double> expandAnim;
  final VoidCallback onCollapse;

  const MorphNowPlayingOverlay({
    super.key,
    required this.store,
    required this.ps,
    required this.expandAnim,
    required this.onCollapse,
  });

  @override
  State<MorphNowPlayingOverlay> createState() => _MorphNowPlayingOverlayState();
}

class _MorphNowPlayingOverlayState extends State<MorphNowPlayingOverlay>
    with TickerProviderStateMixin {
  PlayerSubTab? _subTab;
  int _subDir = 1;
  _PlayerPopup? _popup;
  double? _scrubFrac;

  // Continuous drawer spring (`0 = closed`, `1 = Queue/Lyrics/Related open w/ controls under jacket!`)
  late final AnimationController _drawerCtrl =
      AnimationController.unbounded(vsync: this, value: 0.0);

  // True physical velocity-preserving spring for Pause & Seekbar-scrub shrink (`0 -> 1`)
  late final AnimationController _pauseDimCtrl =
      AnimationController.unbounded(vsync: this, value: 0.0);
  bool _pauseDimTarget = false;

  // Double-tap jacket seek visual indicator
  String _seekHint = '';
  int _seekHintSide = 0;
  Timer? _seekHintTimer;

  // Auto-scroll controller for synced lyrics
  final SmoothScrollController _lyricsScroll = SmoothScrollController();
  int _lastActiveLyricIdx = -1;

  @override
  void initState() {
    super.initState();
    _syncPauseDim(immediate: true);
  }

  @override
  void didUpdateWidget(covariant MorphNowPlayingOverlay oldWidget) {
    super.didUpdateWidget(oldWidget);
    _syncPauseDim();
  }

  void _syncPauseDim({bool immediate = false}) {
    final want =
        (!widget.store.state.playing && widget.store.state.current != null) ||
            _scrubFrac != null;
    if (immediate) {
      _pauseDimTarget = want;
      _pauseDimCtrl.value = want ? 1.0 : 0.0;
      return;
    }
    if (want != _pauseDimTarget) {
      _pauseDimTarget = want;
      _pauseDimCtrl.animateWith(SpringSimulation(
        SonivaMotion.pauseShrink,
        _pauseDimCtrl.value,
        want ? 1.0 : 0.0,
        _pauseDimCtrl.velocity,
      ));
    }
  }

  void _toggleSubTab(PlayerSubTab tab) {
    final closing = _subTab == tab;
    setState(() {
      if (closing) {
        _subTab = null;
      } else {
        _subDir = _subTab == null ? 1 : (tab.index > _subTab!.index ? 1 : -1);
        _subTab = tab;
      }
    });
    _drawerCtrl.animateWith(SpringSimulation(
      closing ? SonivaMotion.spatialDefault : SonivaMotion.liquid,
      _drawerCtrl.value,
      closing ? 0.0 : 1.0,
      _drawerCtrl.velocity,
    ));
    if (!closing) {
      if (tab == PlayerSubTab.lyrics) {
        unawaited(widget.store.postAction({'cmd': 'ensure_lyrics'}));
      } else if (tab == PlayerSubTab.related) {
        unawaited(widget.store.loadRelatedForCurrent());
      }
    }
  }

  void _triggerDoubleTapSeek(int dir) {
    final stepSec = widget.store.state.prefs.seekStepSec.clamp(1, 60);
    final tk = widget.store.tickNotifier.value;
    final dur = widget.store.state.dur;
    final nextMs = (tk.pos + dir * stepSec * 1000)
        .clamp(0, dur > 0 ? dur : 1 << 30);
    unawaited(widget.store.postAction({'cmd': 'seek', 'ms': nextMs}));
    setState(() {
      _seekHintSide = dir;
      _seekHint = dir > 0 ? '+$stepSec秒' : '-$stepSec秒';
    });
    _seekHintTimer?.cancel();
    _seekHintTimer = Timer(const Duration(milliseconds: 680), () {
      if (mounted) setState(() => _seekHintSide = 0);
    });
  }

  void _shareCurrentSong() {
    final cur = widget.store.state.current;
    if (cur == null) return;
    final String shareStr;
    if (cur.isLocal) {
      shareStr = '${cur.t} — ${cur.displayArtist}';
    } else if (cur.isSoundCloud) {
      shareStr = cur.extra.startsWith('http')
          ? cur.extra
          : '${cur.t} — ${cur.displayArtist} (SoundCloud)';
    } else {
      shareStr = 'https://music.youtube.com/watch?v=${cur.v}';
    }
    Clipboard.setData(ClipboardData(text: shareStr));
    widget.store.showSnack('共有リンクをコピーしました');
  }

  @override
  void dispose() {
    _drawerCtrl.dispose();
    _pauseDimCtrl.dispose();
    _seekHintTimer?.cancel();
    _lyricsScroll.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final ps = widget.ps;
    final prefs = widget.store.state.prefs;
    final baseBg =
        Color.lerp(ps.surface, ps.primaryContainer, ps.dark ? 0.16 : 0.14)!;
    final cur = widget.store.state.current;
    final artUrl = cur != null ? widget.store.artUrl(cur.th, size: 512) : '';

    // Pre-build GPU-cached blurred backdrop OUTSIDE the per-frame AnimatedBuilder!
    final cachedBackdrop = _CachedBlurredBackdrop(
      artUrl: artUrl,
      headers: widget.store.authHeaders,
      baseBg: baseBg,
      dark: ps.dark,
    );

    return AnimatedBuilder(
      animation: Listenable.merge([widget.expandAnim, _drawerCtrl, _pauseDimCtrl]),
      child: cachedBackdrop,
      builder: (context, backdropChild) {
        final p = widget.expandAnim.value.clamp(0.0, 1.0);
        if (p <= 0.002) return const SizedBox.shrink();

        final size = MediaQuery.sizeOf(context);
        final origin = computePlaybarOriginRect(
          size,
          prefs.desktopShowTabLabels,
        );
        final full = Offset.zero & size;
        final rect = Rect.lerp(origin, full, p)!;
        final radius = (kDockHeight * 0.5) * (1.0 - p);

        final portrait = size.height > size.width;
        final d = _drawerCtrl.value.clamp(0.0, 1.0);
        final pauseDim = _pauseDimCtrl.value.clamp(0.0, 1.0);
        final chromeAlpha = ((p - 0.28) / 0.50).clamp(0.0, 1.0);
        final morphingParts = p > 0.004 && p < 0.988;

        // Exact stage layout coordinates
        const padH = 32.0;
        const padTop = 46.0;
        const padBot = 92.0;
        const headerH = 54.0;
        const stripH = 56.0;
        final stageTop = padTop + headerH;
        final stageW = math.max(240.0, size.width - padH * 2);
        final stageH =
            math.max(260.0, size.height - padTop - padBot - headerH - stripH);

        // Compute exact anchor rects for closed (`d == 0`) AND open (`d == 1`)!
        final Rect fullArtRect;
        final Rect fullCtrlRect;
        final Rect fullTitleRect;
        final Rect fullSeekRect;
        final Rect fullTransportRect;

        if (portrait) {
          final closedArtSz =
              math.min(stageW - 24.0, math.max(200.0, stageH - 308.0))
                  .clamp(200.0, 420.0);
          final upperH = math.max(closedArtSz, stageH - 302.0);
          final closedArt = Rect.fromCenter(
            center: Offset(size.width * 0.5, stageTop + upperH * 0.5),
            width: closedArtSz,
            height: closedArtSz,
          );
          final openArt = Rect.fromLTWH(padH, stageTop + 2, 54, 54);
          fullArtRect = Rect.lerp(closedArt, openArt, d)!;

          final ctrlW = math.min(500.0, stageW);
          final ctrlL = (size.width - ctrlW) * 0.5;
          final ctrlTop = stageTop + upperH + 10.0;
          fullCtrlRect = Rect.fromLTWH(ctrlL, ctrlTop, ctrlW, 286);
          fullTitleRect = Rect.fromLTWH(ctrlL, ctrlTop, ctrlW - 134, 60);
          fullSeekRect = Rect.fromLTWH(ctrlL, ctrlTop + 108, ctrlW, 38);
          fullTransportRect = Rect.fromCenter(
            center: Offset(ctrlL + ctrlW * 0.5, ctrlTop + 216),
            width: 236,
            height: 82,
          );
        } else {
          // Landscape: 2-stage mobile parity!
          // d=0: Left 50% big Jacket, Right 50% Controls
          // d=1: Left column = compact Jacket on TOP + Controls directly UNDERNEATH; Right column = frameless Queue/Lyrics/Related!
          const gutter = 40.0;
          final closedColW = (stageW - gutter) * 0.5;
          final openLeftW = (stageW - gutter) * 0.43;
          final closedArtSz =
              math.min(closedColW * 0.88, stageH * 0.90).clamp(240.0, 540.0);
          final openArtSz =
              math.min(openLeftW * 0.62, math.max(144.0, stageH - 278.0))
                  .clamp(140.0, 268.0);

          final lArtRect = Rect.fromCenter(
            center: Offset(padH + closedColW * 0.5, stageTop + stageH * 0.5),
            width: closedArtSz,
            height: closedArtSz,
          );
          final openContentH = openArtSz + 14.0 + 252.0;
          final openTopY = stageTop + math.max(0.0, (stageH - openContentH) * 0.5);
          final loArtRect = Rect.fromCenter(
            center: Offset(padH + openLeftW * 0.5, openTopY + openArtSz * 0.5),
            width: openArtSz,
            height: openArtSz,
          );
          fullArtRect = Rect.lerp(lArtRect, loArtRect, d)!;

          final closedCtrlW = math.min(540.0, closedColW);
          final closedCtrlL =
              padH + closedColW + gutter + (closedColW - closedCtrlW) * 0.5;
          final closedCtrlTop = stageTop + (stageH - 282.0) * 0.5;
          final lCtrlRect =
              Rect.fromLTWH(closedCtrlL, closedCtrlTop, closedCtrlW, 282);

          final openCtrlW = math.min(430.0, openLeftW);
          final openCtrlL = padH + (openLeftW - openCtrlW) * 0.5;
          final openCtrlTop = loArtRect.bottom + 14.0;
          final loCtrlRect =
              Rect.fromLTWH(openCtrlL, openCtrlTop, openCtrlW, 252);

          fullCtrlRect = Rect.lerp(lCtrlRect, loCtrlRect, d)!;
          fullTitleRect = Rect.fromLTWH(
              fullCtrlRect.left, fullCtrlRect.top, fullCtrlRect.width - 134, 62);
          fullSeekRect = Rect.fromLTWH(
              fullCtrlRect.left, fullCtrlRect.top + 108, fullCtrlRect.width, 38);
          fullTransportRect = Rect.fromCenter(
            center: Offset(
                fullCtrlRect.left + fullCtrlRect.width * 0.5,
                fullCtrlRect.top + 220),
            width: 240,
            height: 82,
          );
        }

        // Exact PlayBar origin part rects for seamless continuous morph (`0 -> 1`)!
        final miniArtRect =
            Rect.fromLTWH(origin.left + 10, origin.top + 10, 44, 44);
        final miniTransportRect =
            Rect.fromLTWH(origin.right - 122, origin.top + 11, 112, 42);
        final miniTitleRect = Rect.fromLTWH(
          origin.left + 64,
          origin.top + 12,
          math.max(40.0, origin.width - 190.0),
          38,
        );
        final miniSeekRect = Rect.fromLTWH(
          origin.left + 26,
          origin.bottom - 5.5,
          math.max(40.0, origin.width - 52.0),
          3.0,
        );

        // Mobile `PlayerView.kt` graceful curve decomposition: smoothstep scale + gentle arc on transport!
        final liftP = 1.0 - (1.0 - p) * (1.0 - p);
        final scaleP = p * p * (3.0 - 2.0 * p);
        final arcY = math.sin(p * math.pi) * (portrait ? 18.0 : 10.0);

        final morphArtW = lerpDouble(miniArtRect.width, fullArtRect.width, scaleP)!;
        final morphArtCX = lerpDouble(miniArtRect.center.dx, fullArtRect.center.dx, p)!;
        final morphArtCY = lerpDouble(miniArtRect.center.dy, fullArtRect.center.dy, liftP)!;
        final morphArtRect = Rect.fromCenter(
          center: Offset(morphArtCX, morphArtCY),
          width: morphArtW,
          height: morphArtW,
        );
        final morphArtRad = lerpDouble(22.0, portrait && d > 0.5 ? 14.0 : 28.0, p)!;
        final morphTitleRect = Rect.lerp(miniTitleRect, fullTitleRect, p)!;
        final morphSeekRect = Rect.lerp(miniSeekRect, fullSeekRect, p)!;
        final morphTransportRect =
            Rect.lerp(miniTransportRect, fullTransportRect, p)!.shift(Offset(0, arcY));

        final showLiveStage = !morphingParts;

        return Stack(
          children: [
            Positioned.fromRect(
              rect: rect,
              child: ClipRRect(
                borderRadius: BorderRadius.circular(radius),
                child: IgnorePointer(
                  ignoring: p < 0.35,
                  child: Stack(
                    fit: StackFit.expand,
                    children: [
                      // 1) Cached full-window blurred backdrop (ZERO blur recompute per frame!)
                      Positioned(
                        left: -rect.left,
                        top: -rect.top,
                        width: size.width,
                        height: size.height,
                        child: backdropChild!,
                      ),

                      // 2) Smooth spring-driven pause/scrub dark veil
                      if (pauseDim > 0.005)
                        ColoredBox(
                          color: Colors.black.withValues(alpha: 0.16 * pauseDim * p),
                        ),

                      // 3) 144Hz GPU Audio Spectrum (softly fades out when drawer opens)
                      if (prefs.spectrumEnabled && p > 0.45 && d < 0.75)
                        Positioned(
                          left: 0,
                          right: 0,
                          bottom: 76,
                          height: (size.height *
                                  (prefs.spectrumHeight / 100.0) *
                                  0.48)
                              .clamp(96.0, 360.0),
                          child: IgnorePointer(
                            child: Opacity(
                              opacity: chromeAlpha * (1.0 - d * 1.4).clamp(0.0, 1.0),
                              child: AudioSpectrumView(
                                tick: widget.store.tickNotifier,
                                color: ps.primary,
                                motionBlur: prefs.spectrumMotionBlur,
                                opacityPct: prefs.spectrumOpacity,
                              ),
                            ),
                          ),
                        ),

                      // 4) Foreground Interactive Stage (full-window coords inside clipped shell)
                      Positioned(
                        left: -rect.left,
                        top: -rect.top,
                        width: size.width,
                        height: size.height,
                        child: Opacity(
                          opacity: chromeAlpha,
                          child: Stack(
                            children: [
                              // Top Header (in Portrait drawer mode, fades cleanly out so compact top track header takes over!)
                              Positioned(
                                left: padH,
                                right: padH,
                                top: padTop,
                                height: 42,
                                child: Opacity(
                                  opacity: portrait
                                      ? (1.0 - d * 2.2).clamp(0.0, 1.0)
                                      : 1.0,
                                  child: IgnorePointer(
                                    ignoring: portrait && d > 0.35,
                                    child: _buildTopHeader(ps, prefs),
                                  ),
                                ),
                              ),

                              // Main Stage (Continuous 2-stage Landscape & Portrait choreography!)
                              if (!portrait)
                                ..._buildLandscapeContinuousStage(
                                  size: size,
                                  padH: padH,
                                  stageTop: stageTop,
                                  stageW: stageW,
                                  stageH: stageH,
                                  artRect: fullArtRect,
                                  ctrlRect: fullCtrlRect,
                                  d: d,
                                  pauseDim: pauseDim,
                                  ps: ps,
                                  showLiveStage: showLiveStage,
                                )
                              else
                                ..._buildPortraitContinuousStage(
                                  size: size,
                                  padH: padH,
                                  stageTop: stageTop,
                                  stageW: stageW,
                                  stageH: stageH,
                                  artRect: fullArtRect,
                                  ctrlRect: fullCtrlRect,
                                  d: d,
                                  pauseDim: pauseDim,
                                  ps: ps,
                                  showLiveStage: showLiveStage,
                                ),

                              // Bottom 3-Tab Liquid Pill Strip
                              Positioned(
                                left: padH,
                                right: padH,
                                bottom: padBot,
                                height: 48,
                                child: Center(
                                  child: _buildStageStrip(ps, prefs.blur),
                                ),
                              ),
                            ],
                          ),
                        ),
                      ),

                      // 5) Floating Material Popups (Output / BPM / Setlist Add / Quick Sheet)
                      if (_popup != null && p > 0.85)
                        _buildPopupOverlay(_popup!, ps, prefs),
                    ],
                  ),
                ),
              ),
            ),

            // Shared-element flying parts while morphing (`0.004 < p < 0.988`)!
            if (morphingParts)
              _buildFlyingSharedParts(
                p: p,
                ps: ps,
                cur: cur,
                artUrl: artUrl,
                artRect: morphArtRect,
                artRad: morphArtRad,
                titleRect: morphTitleRect,
                seekRect: morphSeekRect,
                transportRect: morphTransportRect,
                showControlsMorph: !portrait || d < 0.2,
              ),
          ],
        );
      },
    );
  }

  /// Continuous Landscape Stage (`d: 0 -> 1`):
  /// - Jacket glides smoothly inside the left column (ALWAYS-ON right-side fade mask, NO left fade mask, strictly separated from right half!).
  /// - Controls glide smoothly from right half -> directly UNDERNEATH the Jacket in the left column!
  /// - Frameless Queue / Lyrics / Related blooms cleanly into the right column with zero overlap!
  List<Widget> _buildLandscapeContinuousStage({
    required Size size,
    required double padH,
    required double stageTop,
    required double stageW,
    required double stageH,
    required Rect artRect,
    required Rect ctrlRect,
    required double d,
    required double pauseDim,
    required SonivaScheme ps,
    required bool showLiveStage,
  }) {
    const gutter = 40.0;
    final closedColW = (stageW - gutter) * 0.5;
    final openLeftW = (stageW - gutter) * 0.43;
    final curLeftZoneW = padH + lerpDouble(closedColW, openLeftW, d)! + 14.0;
    final rightPanelLeft = padH + openLeftW + gutter;
    final rightPanelW = math.max(200.0, size.width - padH - rightPanelLeft);

    // Non-overlapping entry for right-hand Queue / Lyrics / Related (waits until controls glide leftward!)
    final stageRaw = ((d - 0.28) / 0.72).clamp(0.0, 1.0);
    final stageEase = SonivaMotion.sharpEnter.transform(stageRaw);

    return [
      // 1) Jacket Swipe Stage spanning x = [0 .. curLeftZoneW] so left edge is 100% open & unmasked,
      //    and right-side fade mask dissolves smoothly well before the right column!
      Positioned(
        left: 0,
        top: artRect.top - 16,
        width: curLeftZoneW,
        height: artRect.height + 32,
        child: Opacity(
          opacity: showLiveStage ? 1.0 : 0.0,
          child: _buildInteractiveJacket(
            artSize: artRect.width,
            artCenterXInZone: artRect.center.dx,
            portrait: false,
            ps: ps,
            pauseDim: pauseDim,
          ),
        ),
      ),

      // 2) Controls gliding continuously from Right column -> directly UNDER Jacket in Left column!
      Positioned.fromRect(
        rect: ctrlRect,
        child: Center(
          child: _buildControls(
            ps,
            compact: d > 0.45,
            compactFactor: d,
            showSharedParts: showLiveStage,
          ),
        ),
      ),

      // 3) Frameless Right-Half Stage (Queue / Lyrics / Related) when `d > 0.02`
      if (d > 0.02 && _subTab != null)
        Positioned(
          left: rightPanelLeft,
          top: stageTop,
          width: rightPanelW,
          height: stageH,
          child: Opacity(
            opacity: stageEase,
            child: Transform.translate(
              offset: Offset(0, (1.0 - stageEase) * 24.0),
              child: Transform.scale(
                scale: 0.96 + 0.04 * stageEase,
                child: _buildAnimatedSubTabSwitcher(_subTab!, ps),
              ),
            ),
          ),
        ),
    ];
  }

  /// Continuous Portrait Stage (`d: 0 -> 1`):
  /// - Jacket glides smoothly from large center -> 54px top-left header (tapping closes drawer).
  /// - Title/Artist + Play/Pause sit cleanly at top; frameless Queue/Lyrics/Related blooms into middle!
  /// - Both left & right edges of the jacket swipe zone carry an ALWAYS-ON soft edge fade mask!
  List<Widget> _buildPortraitContinuousStage({
    required Size size,
    required double padH,
    required double stageTop,
    required double stageW,
    required double stageH,
    required Rect artRect,
    required Rect ctrlRect,
    required double d,
    required double pauseDim,
    required SonivaScheme ps,
    required bool showLiveStage,
  }) {
    final cur = widget.store.state.current;
    final ctrlOut = (1.0 - d * 2.4).clamp(0.0, 1.0);
    final stageRaw = ((d - 0.30) / 0.70).clamp(0.0, 1.0);
    final stageEase = SonivaMotion.sharpEnter.transform(stageRaw);

    return [
      // 1) Portrait Jacket (when d < 0.35: interactive swipe deck w/ BOTH L/R always-on fade masks;
      //    as d -> 1: glides smoothly to 54px top-left header!)
      if (d < 0.5)
        Positioned(
          left: 0,
          top: artRect.top - 14,
          width: size.width,
          height: artRect.height + 28,
          child: Opacity(
            opacity: showLiveStage ? (1.0 - (d / 0.5)).clamp(0.0, 1.0) : 0.0,
            child: _buildInteractiveJacket(
              artSize: artRect.width,
              artCenterXInZone: artRect.center.dx,
              portrait: true,
              ps: ps,
              pauseDim: pauseDim,
            ),
          ),
        ),

      // 2) Full Portrait Controls (cleanly fade out BEFORE inline stage fades in -> zero overlap!)
      if (ctrlOut > 0.01)
        Positioned.fromRect(
          rect: ctrlRect,
          child: IgnorePointer(
            ignoring: d > 0.25,
            child: Opacity(
              opacity: ctrlOut,
              child: Transform.translate(
                offset: Offset(0, -d * 18.0),
                child: _buildControls(
                  ps,
                  compact: false,
                  compactFactor: 0.0,
                  showSharedParts: showLiveStage,
                ),
              ),
            ),
          ),
        ),

      // 3) Compact Top Header + Frameless Inline Stage when drawer open (`d > 0.28`)
      if (stageEase > 0.01 && _subTab != null) ...[
        Positioned(
          left: padH,
          right: padH,
          top: stageTop,
          height: 60,
          child: Opacity(
            opacity: stageEase,
            child: Row(
              children: [
                Expanded(
                  child: GestureDetector(
                    behavior: HitTestBehavior.opaque,
                    onTap: () => _toggleSubTab(_subTab!),
                    child: Row(
                      children: [
                        SonivaArt(
                          url: cur != null
                              ? widget.store.artUrl(cur.th, size: 160)
                              : '',
                          headers: widget.store.authHeaders,
                          size: 54,
                          radius: 14,
                          cs: ps,
                        ),
                        const SizedBox(width: 14),
                        Expanded(
                          child: Column(
                            mainAxisAlignment: MainAxisAlignment.center,
                            crossAxisAlignment: CrossAxisAlignment.start,
                            children: [
                              Text(
                                cur?.t ?? '再生中の曲はありません',
                                maxLines: 1,
                                overflow: TextOverflow.ellipsis,
                                style: TextStyle(
                                  fontFamily: kFontSans,
                                  fontSize: 16,
                                  fontWeight: FontWeight.w600,
                                  color: ps.onSurface,
                                ),
                              ),
                              Text(
                                cur?.displayArtist ?? '',
                                maxLines: 1,
                                overflow: TextOverflow.ellipsis,
                                style: TextStyle(
                                  fontFamily: kFontSans,
                                  fontSize: 13,
                                  color: ps.onSurfaceVariant,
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
                  icon: widget.store.state.playing
                      ? Icons.pause_rounded
                      : Icons.play_arrow_rounded,
                  size: 44,
                  iconSize: 24,
                  bg: ps.primary,
                  fg: ps.onPrimary,
                  radius: widget.store.state.playing ? 15 : 22,
                  onTap: () => widget.store.postAction({'cmd': 'toggle'}),
                ),
              ],
            ),
          ),
        ),
        Positioned(
          left: padH,
          right: padH,
          top: stageTop + 72,
          height: math.max(120.0, stageH - 72),
          child: Opacity(
            opacity: stageEase,
            child: Transform.translate(
              offset: Offset(0, (1.0 - stageEase) * 22.0),
              child: _buildAnimatedSubTabSwitcher(_subTab!, ps),
            ),
          ),
        ),
      ],
    ];
  }

  /// Non-overlapping directional switcher between `次に再生 / 歌詞 / 関連`!
  Widget _buildAnimatedSubTabSwitcher(PlayerSubTab sub, SonivaScheme ps) {
    return AnimatedSwitcher(
      duration: SonivaMotion.subTabTransitionDur,
      switchInCurve: Curves.linear,
      switchOutCurve: Curves.linear,
      layoutBuilder: (cur, prev) => Stack(
        fit: StackFit.expand,
        alignment: Alignment.topLeft,
        children: [...prev, ?cur],
      ),
      transitionBuilder: (child, anim) =>
          buildSonivaPageTransition(child, anim, _subDir >= 0),
      child: KeyedSubtree(
        key: ValueKey(sub),
        child: switch (sub) {
          PlayerSubTab.queue => _buildQueuePanel(ps),
          PlayerSubTab.lyrics => _buildLyricsPanel(ps),
          PlayerSubTab.related => _buildRelatedPanel(ps),
        },
      ),
    );
  }

  /// Renders exact PlayBar shared elements flying seamlessly into Full Now Playing coordinates!
  Widget _buildFlyingSharedParts({
    required double p,
    required SonivaScheme ps,
    required Song? cur,
    required String artUrl,
    required Rect artRect,
    required double artRad,
    required Rect titleRect,
    required Rect seekRect,
    required Rect transportRect,
    required bool showControlsMorph,
  }) {
    final tk = widget.store.tickNotifier.value;
    final dur = math.max(1, widget.store.state.dur);
    final prog = cur != null ? (tk.pos / dur).clamp(0.0, 1.0) : 0.0;
    final titleSz = lerpDouble(14.0, 26.0, p)!;
    final artistSz = lerpDouble(12.0, 15.5, p)!;
    final sideBtnSz = lerpDouble(32.0, 54.0, p)!;
    final sideIconSz = lerpDouble(19.0, 28.0, p)!;
    final playSz = lerpDouble(40.0, 78.0, p)!;
    final playIconSz = lerpDouble(22.0, 36.0, p)!;
    final playRad = tk.playing ? playSz * 0.34 : playSz * 0.50;
    final hasSong = cur != null;

    return IgnorePointer(
      child: Stack(
        children: [
          Positioned.fromRect(
            rect: artRect,
            child: DecoratedBox(
              decoration: BoxDecoration(
                borderRadius: BorderRadius.circular(artRad),
                boxShadow: [
                  BoxShadow(
                    color: Colors.black.withValues(alpha: 0.34 * p),
                    blurRadius: 30 * p,
                    offset: Offset(0, 12 * p),
                  ),
                ],
              ),
              child: SonivaArt(
                url: artUrl,
                headers: widget.store.authHeaders,
                size: artRect.width,
                radius: artRad,
                cs: ps,
              ),
            ),
          ),
          if (showControlsMorph) ...[
            Positioned.fromRect(
              rect: titleRect,
              child: ClipRect(
                child: Column(
                  mainAxisAlignment: MainAxisAlignment.center,
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Text(
                      cur?.t ?? '再生中の曲はありません',
                      maxLines: 1,
                      overflow: TextOverflow.ellipsis,
                      style: TextStyle(
                        fontFamily: kFontSans,
                        fontSize: titleSz,
                        fontWeight: FontWeight.w600,
                        color: ps.onSurface,
                        height: 1.15,
                      ),
                    ),
                    SizedBox(height: lerpDouble(1.0, 3.0, p)!),
                    Text(
                      cur?.displayArtist ?? 'ホームや検索から曲を選んで再生',
                      maxLines: 1,
                      overflow: TextOverflow.ellipsis,
                      style: TextStyle(
                        fontFamily: kFontSans,
                        fontSize: artistSz,
                        color: ps.onSurfaceVariant,
                        height: 1.15,
                      ),
                    ),
                  ],
                ),
              ),
            ),
            Positioned.fromRect(
              rect: seekRect,
              child: CustomPaint(
                painter: _MorphSeekPainter(progress: prog, t: p, cs: ps),
              ),
            ),
            Positioned.fromRect(
              rect: transportRect,
              child: Row(
                mainAxisAlignment: MainAxisAlignment.spaceBetween,
                crossAxisAlignment: CrossAxisAlignment.center,
                children: [
                  Container(
                    width: sideBtnSz,
                    height: sideBtnSz,
                    decoration: BoxDecoration(
                      color: ps.onSurface.withValues(alpha: 0.08 * p),
                      borderRadius: BorderRadius.circular(sideBtnSz * 0.5),
                    ),
                    alignment: Alignment.center,
                    child: Icon(
                      Icons.skip_previous_rounded,
                      size: sideIconSz,
                      color: hasSong
                          ? ps.onSurface
                          : ps.onSurfaceVariant.withValues(alpha: 0.45),
                    ),
                  ),
                  Container(
                    width: playSz,
                    height: playSz,
                    decoration: BoxDecoration(
                      color: hasSong ? ps.primary : ps.surfaceHighest,
                      borderRadius: BorderRadius.circular(playRad),
                    ),
                    alignment: Alignment.center,
                    child: Icon(
                      tk.playing
                          ? Icons.pause_rounded
                          : Icons.play_arrow_rounded,
                      size: playIconSz,
                      color: hasSong ? ps.onPrimary : ps.onSurfaceVariant,
                    ),
                  ),
                  Container(
                    width: sideBtnSz,
                    height: sideBtnSz,
                    decoration: BoxDecoration(
                      color: ps.onSurface.withValues(alpha: 0.08 * p),
                      borderRadius: BorderRadius.circular(sideBtnSz * 0.5),
                    ),
                    alignment: Alignment.center,
                    child: Icon(
                      Icons.skip_next_rounded,
                      size: sideIconSz,
                      color: hasSong
                          ? ps.onSurface
                          : ps.onSurfaceVariant.withValues(alpha: 0.45),
                    ),
                  ),
                ],
              ),
            ),
          ],
        ],
      ),
    );
  }

  Widget _buildTopHeader(SonivaScheme ps, PrefsData prefs) {
    final sub = widget.store.state.queueTitle.isNotEmpty
        ? widget.store.state.queueTitle
        : '再生キュー';
    return Row(
      children: [
        M3IconBtn(
          icon: Icons.keyboard_arrow_down_rounded,
          size: 42,
          iconSize: 28,
          bg: ps.onSurface.withValues(alpha: 0.09),
          fg: ps.onSurface,
          onTap: widget.onCollapse,
        ),
        const Spacer(),
        Column(
          mainAxisAlignment: MainAxisAlignment.center,
          children: [
            Text(
              '再生中',
              style: TextStyle(
                fontFamily: kFontSans,
                fontSize: 11.5,
                fontWeight: FontWeight.w600,
                color: ps.onSurfaceVariant,
              ),
            ),
            Text(
              sub,
              style: TextStyle(
                fontFamily: kFontSans,
                fontSize: 14,
                fontWeight: FontWeight.w600,
                color: ps.onSurface,
              ),
            ),
          ],
        ),
        const Spacer(),
        Row(
          children: [
            M3IconBtn(
              icon: Icons.equalizer_rounded,
              size: 40,
              iconSize: 20,
              bg: prefs.eqEnabled
                  ? ps.primaryContainer
                  : ps.onSurface.withValues(alpha: 0.09),
              fg: prefs.eqEnabled ? ps.onPrimaryContainer : ps.onSurface,
              tooltip: 'イコライザー',
              onTap: () {
                widget.onCollapse();
                widget.store.openEqFromPlayer();
              },
            ),
            const SizedBox(width: 7),
            M3IconBtn(
              icon: Icons.speaker_rounded,
              size: 40,
              iconSize: 20,
              bg: _popup == _PlayerPopup.output
                  ? ps.primaryContainer
                  : ps.onSurface.withValues(alpha: 0.09),
              fg: _popup == _PlayerPopup.output
                  ? ps.onPrimaryContainer
                  : ps.onSurface,
              tooltip: '出力デバイス',
              onTap: () => setState(() => _popup =
                  _popup == _PlayerPopup.output ? null : _PlayerPopup.output),
            ),
            const SizedBox(width: 7),
            M3IconBtn(
              icon: Icons.auto_awesome_rounded,
              size: 40,
              iconSize: 20,
              bg: _popup == _PlayerPopup.quick
                  ? ps.primaryContainer
                  : ps.onSurface.withValues(alpha: 0.09),
              fg: _popup == _PlayerPopup.quick
                  ? ps.onPrimaryContainer
                  : ps.onSurface,
              tooltip: 'クイック設定',
              onTap: () => setState(() => _popup =
                  _popup == _PlayerPopup.quick ? null : _PlayerPopup.quick),
            ),
          ],
        ),
      ],
    );
  }

  Widget _buildInteractiveJacket({
    required double artSize,
    required double artCenterXInZone,
    required bool portrait,
    required SonivaScheme ps,
    required double pauseDim,
  }) {
    final cur = widget.store.state.current;
    final artUrl = cur != null ? widget.store.artUrl(cur.th, size: 512) : '';
    final scale = 1.0 - 0.075 * pauseDim;

    return _JacketSwipeDeck(
      size: artSize,
      artCenterX: artCenterXInZone,
      portrait: portrait,
      scale: scale,
      onSwipeCommit: (dir) =>
          widget.store.postAction({'cmd': dir > 0 ? 'next' : 'prev'}),
      onDoubleTapSide: _triggerDoubleTapSeek,
      child: Stack(
        fit: StackFit.expand,
        children: [
          DecoratedBox(
            decoration: BoxDecoration(
              borderRadius: BorderRadius.circular(28),
              boxShadow: [
                BoxShadow(
                  color: Colors.black
                      .withValues(alpha: 0.36 * (1.0 - 0.32 * pauseDim)),
                  blurRadius: 34 - 10 * pauseDim,
                  offset: Offset(0, 14 - 4 * pauseDim),
                ),
              ],
            ),
            child: SonivaArt(
              url: artUrl,
              headers: widget.store.authHeaders,
              size: artSize,
              radius: 28,
              cs: ps,
            ),
          ),
          if (widget.store.state.state == 'LOADING')
            Center(
              child: M3LoadingIndicator(
                size: 52,
                contained: true,
                cs: ps,
              ),
            ),
          if (_seekHintSide != 0)
            Align(
              alignment: _seekHintSide < 0
                  ? Alignment.centerLeft
                  : Alignment.centerRight,
              child: Padding(
                padding: const EdgeInsets.symmetric(horizontal: 20),
                child: FrostedGlass(
                  borderRadius: BorderRadius.circular(99),
                  tint: Colors.black,
                  blur: true,
                  padding:
                      const EdgeInsets.symmetric(horizontal: 14, vertical: 8),
                  child: Row(
                    mainAxisSize: MainAxisSize.min,
                    children: [
                      Icon(
                        _seekHintSide < 0
                            ? Icons.fast_rewind_rounded
                            : Icons.fast_forward_rounded,
                        color: Colors.white,
                        size: 18,
                      ),
                      const SizedBox(width: 6),
                      Text(
                        _seekHint,
                        style: const TextStyle(
                          fontFamily: kFontMono,
                          fontSize: 13.5,
                          fontWeight: FontWeight.w600,
                          color: Colors.white,
                        ),
                      ),
                    ],
                  ),
                ),
              ),
            ),
        ],
      ),
    );
  }

  Widget _buildControls(
    SonivaScheme ps, {
    required bool compact,
    required double compactFactor,
    required bool showSharedParts,
  }) {
    final cur = widget.store.state.current;
    final prefs = widget.store.state.prefs;
    final auth = widget.store.state.auth;
    final allowLike = canLikeSong(cur, auth);
    final isLiked =
        cur != null && widget.store.state.likedIds.contains(cur.v);
    final outName = widget.store.state.outputName.isNotEmpty
        ? widget.store.state.outputName
        : 'システム出力';

    return ValueListenableBuilder<TickFrame>(
      valueListenable: widget.store.tickNotifier,
      builder: (_, tk, _) {
        final dur = math.max(1, widget.store.state.dur);
        final pos = _scrubFrac != null
            ? (_scrubFrac! * dur).round()
            : tk.pos;
        final prog = (pos / dur).clamp(0.0, 1.0);
        final bpmVal = tk.liveBpm ?? widget.store.state.bpm?.value ?? 0.0;
        final bpmEst =
            tk.liveBpmEst || (widget.store.state.bpm?.isEst ?? false);

        final playSz = lerpDouble(78.0, 62.0, compactFactor)!;
        final skipSz = lerpDouble(54.0, 44.0, compactFactor)!;
        final actSz = lerpDouble(40.0, 34.0, compactFactor)!;
        final playing = tk.playing;
        final repOne = widget.store.state.repeat == 'ONE';
        final repOn = widget.store.state.repeat != 'OFF' &&
            widget.store.state.repeat.isNotEmpty;

        return Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          mainAxisSize: MainAxisSize.min,
          children: [
            // Title (Draggable Marquee!) + Artist + Exact Mobile 3-Button Row (Like / Playlist / Share!)
            Row(
              children: [
                Expanded(
                  child: Opacity(
                    opacity: showSharedParts ? 1.0 : 0.0,
                    child: Column(
                      crossAxisAlignment: CrossAxisAlignment.start,
                      children: [
                        DraggableMarquee(
                          text: cur?.t ?? '再生中の曲はありません',
                          style: TextStyle(
                            fontFamily: kFontSans,
                            fontSize: lerpDouble(26.0, 20.0, compactFactor)!,
                            fontWeight: FontWeight.w600,
                            color: ps.onSurface,
                          ),
                        ),
                        const SizedBox(height: 3),
                        Text(
                          cur?.displayArtist ?? '曲を選んで再生',
                          maxLines: 1,
                          overflow: TextOverflow.ellipsis,
                          style: TextStyle(
                            fontFamily: kFontSans,
                            fontSize: lerpDouble(15.5, 13.0, compactFactor)!,
                            color: ps.onSurfaceVariant,
                          ),
                        ),
                      ],
                    ),
                  ),
                ),
                const SizedBox(width: 8),
                // Exact Mobile 3 Action Buttons: Heart (Like — disabled when logged out!), Playlist Add, Share!
                Opacity(
                  opacity: allowLike ? 1.0 : 0.34,
                  child: M3IconBtn(
                    icon: isLiked
                        ? Icons.favorite_rounded
                        : Icons.favorite_border_rounded,
                    size: actSz,
                    iconSize: lerpDouble(21.0, 18.0, compactFactor)!,
                    bg: Colors.transparent,
                    fg: isLiked ? ps.primary : ps.onSurface,
                    tooltip: allowLike ? '高評価' : 'ログインすると高評価できます',
                    onTap: !allowLike
                        ? null
                        : () => widget.store.postAction(
                              {
                                'cmd': 'like',
                                'song': cur!.toJson(),
                                'liked': !isLiked,
                              },
                              snackOk:
                                  !isLiked ? '高評価に追加しました' : '高評価を解除しました',
                            ),
                  ),
                ),
                M3IconBtn(
                  icon: Icons.playlist_add_rounded,
                  size: actSz,
                  iconSize: lerpDouble(22.0, 19.0, compactFactor)!,
                  bg: Colors.transparent,
                  fg: cur != null
                      ? ps.onSurface
                      : ps.onSurfaceVariant.withValues(alpha: 0.4),
                  tooltip: 'セットリスト・キューに追加',
                  onTap: cur == null
                      ? null
                      : () => setState(() => _popup = _PlayerPopup.playlist),
                ),
                M3IconBtn(
                  icon: Icons.share_rounded,
                  size: actSz,
                  iconSize: lerpDouble(20.0, 17.0, compactFactor)!,
                  bg: Colors.transparent,
                  fg: cur != null
                      ? ps.onSurface
                      : ps.onSurfaceVariant.withValues(alpha: 0.4),
                  tooltip: 'リンクを共有',
                  onTap: cur == null ? null : _shareCurrentSong,
                ),
              ],
            ),
            SizedBox(height: lerpDouble(11.0, 6.0, compactFactor)!),

            // Status Chips (Output + Source + Live 3D BPM Odometer — compactly hides in Landscape drawer if tight)
            if (!compact) ...[
              Row(
                children: [
                  SpringPress(
                    scaleTo: 0.94,
                    onTap: () => setState(() => _popup = _PlayerPopup.output),
                    child: Container(
                      padding: const EdgeInsets.symmetric(
                          horizontal: 12, vertical: 6),
                      decoration: BoxDecoration(
                        color: ps.secondaryContainer.withValues(alpha: 0.85),
                        borderRadius: BorderRadius.circular(99),
                      ),
                      child: Row(
                        mainAxisSize: MainAxisSize.min,
                        children: [
                          Icon(Icons.speaker_rounded,
                              size: 15, color: ps.onSecondaryContainer),
                          const SizedBox(width: 6),
                          ConstrainedBox(
                            constraints: const BoxConstraints(maxWidth: 164),
                            child: Text(
                              outName,
                              maxLines: 1,
                              overflow: TextOverflow.ellipsis,
                              style: TextStyle(
                                fontFamily: kFontSans,
                                fontSize: 12,
                                fontWeight: FontWeight.w600,
                                color: ps.onSecondaryContainer,
                              ),
                            ),
                          ),
                        ],
                      ),
                    ),
                  ),
                  if (cur != null) ...[
                    const SizedBox(width: 8),
                    Container(
                      padding: const EdgeInsets.symmetric(
                          horizontal: 11, vertical: 6),
                      decoration: BoxDecoration(
                        color: ps.onSurface.withValues(alpha: 0.10),
                        borderRadius: BorderRadius.circular(99),
                      ),
                      child: Text(
                        cur.playerChip.isNotEmpty
                            ? cur.playerChip
                            : cur.isLocal
                                ? 'LOCAL'
                                : cur.isSoundCloud
                                    ? 'SoundCloud'
                                    : 'YouTube Music',
                        style: TextStyle(
                          fontFamily: kFontSans,
                          fontSize: 12,
                          fontWeight: FontWeight.w600,
                          color: ps.onSurfaceVariant,
                        ),
                      ),
                    ),
                  ],
                  const Spacer(),
                  if (bpmVal >= 25)
                    SpringPress(
                      scaleTo: 0.94,
                      onTap: () => setState(() => _popup = _PlayerPopup.bpm),
                      child: Container(
                        padding: const EdgeInsets.symmetric(
                            horizontal: 12, vertical: 5),
                        decoration: BoxDecoration(
                          color: ps.surfaceHigh.withValues(alpha: 0.85),
                          borderRadius: BorderRadius.circular(99),
                        ),
                        child: Row(
                          mainAxisSize: MainAxisSize.min,
                          children: [
                            Icon(Icons.music_note_rounded,
                                size: 15,
                                color: bpmEst ? kAmberWarn : ps.primary),
                            const SizedBox(width: 4),
                            OdometerText(
                              value: bpmVal,
                              suffix: bpmEst ? ' BPM~' : ' BPM',
                              fontSize: 12.5,
                              color: ps.onSurface,
                              suffixColor: ps.onSurfaceVariant,
                            ),
                          ],
                        ),
                      ),
                    ),
                ],
              ),
              const SizedBox(height: 10),
            ],

            // Mobile-Exact Wavy Seekbar + Separated Waveform (smoothly triggers physical pauseDim spring on drag!)
            Opacity(
              opacity: showSharedParts ? 1.0 : 0.0,
              child: WavySeekBar(
                progress: prog,
                buffered: tk.buf,
                playing: playing,
                showWaveform: prefs.seekWaveform,
                waveformPos: prefs.seekWaveformPos,
                peaks: widget.store.state.waveform,
                cs: ps,
                onDrag: (f) {
                  setState(() => _scrubFrac = f);
                  _syncPauseDim();
                },
                onSeek: (f) {
                  final ms = (f * dur).round();
                  widget.store.postAction({'cmd': 'seek', 'ms': ms});
                },
              ),
            ),
            Row(
              children: [
                Text(
                  fmtTimeMs(pos),
                  style: TextStyle(
                    fontFamily: kFontMono,
                    fontSize: 12,
                    color: ps.onSurfaceVariant,
                  ),
                ),
                const Spacer(),
                Text(
                  fmtTimeMs(widget.store.state.dur),
                  style: TextStyle(
                    fontFamily: kFontMono,
                    fontSize: 12,
                    color: ps.onSurfaceVariant,
                  ),
                ),
              ],
            ),
            SizedBox(height: lerpDouble(12.0, 6.0, compactFactor)!),

            // Material Transport Controls
            Row(
              children: [
                M3IconBtn(
                  icon: Icons.shuffle_rounded,
                  size: lerpDouble(44.0, 36.0, compactFactor)!,
                  iconSize: lerpDouble(22.0, 19.0, compactFactor)!,
                  bg: widget.store.state.shuffle
                      ? ps.secondaryContainer
                      : Colors.transparent,
                  fg: widget.store.state.shuffle
                      ? ps.onSecondaryContainer
                      : ps.onSurfaceVariant,
                  onTap: () => widget.store.postAction({'cmd': 'shuffle'}),
                ),
                const Spacer(),
                Opacity(
                  opacity: showSharedParts ? 1.0 : 0.0,
                  child: Row(
                    mainAxisSize: MainAxisSize.min,
                    children: [
                      M3IconBtn(
                        icon: Icons.skip_previous_rounded,
                        size: skipSz,
                        iconSize: lerpDouble(28.0, 23.0, compactFactor)!,
                        bg: ps.onSurface.withValues(alpha: 0.09),
                        fg: ps.onSurface,
                        radius: skipSz * 0.5,
                        onTap: () => widget.store.postAction({'cmd': 'prev'}),
                      ),
                      SizedBox(width: lerpDouble(16.0, 12.0, compactFactor)!),
                      M3IconBtn(
                        icon: playing
                            ? Icons.pause_rounded
                            : Icons.play_arrow_rounded,
                        size: playSz,
                        iconSize: lerpDouble(36.0, 29.0, compactFactor)!,
                        bg: ps.primary,
                        fg: ps.onPrimary,
                        radius: playing ? playSz * 0.34 : playSz * 0.50,
                        pressedRadius: playSz * 0.24,
                        onTap: () => widget.store.postAction({'cmd': 'toggle'}),
                      ),
                      SizedBox(width: lerpDouble(16.0, 12.0, compactFactor)!),
                      M3IconBtn(
                        icon: Icons.skip_next_rounded,
                        size: skipSz,
                        iconSize: lerpDouble(28.0, 23.0, compactFactor)!,
                        bg: ps.onSurface.withValues(alpha: 0.09),
                        fg: ps.onSurface,
                        radius: skipSz * 0.5,
                        onTap: () => widget.store.postAction({'cmd': 'next'}),
                      ),
                    ],
                  ),
                ),
                const Spacer(),
                M3IconBtn(
                  icon: repOne ? Icons.repeat_one_rounded : Icons.repeat_rounded,
                  size: lerpDouble(44.0, 36.0, compactFactor)!,
                  iconSize: lerpDouble(22.0, 19.0, compactFactor)!,
                  bg: repOn ? ps.secondaryContainer : Colors.transparent,
                  fg: repOn ? ps.onSecondaryContainer : ps.onSurfaceVariant,
                  onTap: () => widget.store.postAction({'cmd': 'repeat'}),
                ),
              ],
            ),

            if (widget.store.state.state == 'ERROR' &&
                widget.store.state.error.isNotEmpty) ...[
              const SizedBox(height: 8),
              Container(
                padding:
                    const EdgeInsets.symmetric(horizontal: 12, vertical: 6),
                decoration: BoxDecoration(
                  color: ps.error.withValues(alpha: 0.14),
                  borderRadius: BorderRadius.circular(12),
                ),
                child: Text(
                  widget.store.state.error,
                  style: TextStyle(
                    fontFamily: kFontSans,
                    fontSize: 12.5,
                    color: ps.error,
                  ),
                ),
              ),
            ],
          ],
        );
      },
    );
  }

  Widget _buildStageStrip(SonivaScheme ps, bool blur) {
    final sel = _subTab?.index;
    return FrostedGlass(
      borderRadius: BorderRadius.circular(24),
      tint: ps.surfaceHigh,
      blur: blur,
      height: 48,
      child: LiquidTabBar(
        items: const [
          (
            label: '次に再生',
            icon: Icons.queue_music_rounded,
            selectedIcon: Icons.queue_music_rounded,
          ),
          (
            label: '歌詞',
            icon: Icons.lyrics_outlined,
            selectedIcon: Icons.lyrics_rounded,
          ),
          (
            label: '関連',
            icon: Icons.explore_outlined,
            selectedIcon: Icons.explore_rounded,
          ),
        ],
        selectedIndex: sel,
        slotWidth: 118,
        height: 48,
        pillHeight: 36,
        pillColor: ps.secondaryContainer,
        activeFg: ps.onSecondaryContainer,
        inactiveFg: ps.onSurfaceVariant,
        onSelect: (i) => _toggleSubTab(PlayerSubTab.values[i]),
      ),
    );
  }

  Widget _fadeMaskVertical(Widget child) => ShaderMask(
        blendMode: BlendMode.dstIn,
        shaderCallback: (bounds) => const LinearGradient(
          begin: Alignment.topCenter,
          end: Alignment.bottomCenter,
          stops: [0.0, 0.05, 0.92, 1.0],
          colors: [
            Colors.transparent,
            Colors.white,
            Colors.white,
            Colors.transparent
          ],
        ).createShader(bounds),
        child: child,
      );

  Widget _buildQueuePanel(SonivaScheme ps) {
    final q = widget.store.state.queue;
    final curIdx = widget.store.state.queueIndex;
    return Column(
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        Padding(
          padding: const EdgeInsets.only(bottom: 10),
          child: Text(
            '次に再生 (${q.length} 曲)',
            style: TextStyle(
              fontFamily: kFontSans,
              fontSize: 18,
              fontWeight: FontWeight.w600,
              color: ps.onSurface,
            ),
          ),
        ),
        Expanded(
          child: q.isEmpty
              ? Center(
                  child: Text('再生キューは空です',
                      style: TextStyle(
                          fontFamily: kFontSans,
                          fontSize: 15,
                          color: ps.onSurfaceVariant)),
                )
              : _fadeMaskVertical(
                  SmoothDesktopScroll(
                    padding: const EdgeInsets.symmetric(vertical: 10),
                    child: Column(
                      children: [
                        for (int i = 0; i < q.length; i++)
                          _QueueRow(
                            store: widget.store,
                            song: q[i],
                            index: i,
                            active: i == curIdx,
                            ps: ps,
                          ),
                      ],
                    ),
                  ),
                ),
        ),
      ],
    );
  }

  Widget _buildLyricsPanel(SonivaScheme ps) {
    final prefs = widget.store.state.prefs;
    final center = prefs.lyricsCenterAlign;
    final lyr = widget.store.state.lyrics;
    final isSubeana = lyr?.subeanaStyle == true;

    final syncedSz = switch (prefs.lyricsFontSize) {
      0 => 28.0,
      1 => 34.0,
      2 => 40.0,
      _ => 46.0,
    };
    final plainSz = switch (prefs.lyricsFontSize) {
      0 => 22.0,
      1 => 26.0,
      2 => 30.0,
      _ => 34.0,
    };

    final lyricFont = isSubeana ? kFontSubeana : kFontSans;
    final syncedWeight = isSubeana ? FontWeight.w400 : FontWeight.w600;

    return Column(
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        Row(
          children: [
            Text(
              '歌詞',
              style: TextStyle(
                fontFamily: kFontSans,
                fontSize: 18,
                fontWeight: FontWeight.w600,
                color: ps.onSurface,
              ),
            ),
            const SizedBox(width: 10),
            if (isSubeana)
              Container(
                padding:
                    const EdgeInsets.symmetric(horizontal: 10, vertical: 3),
                decoration: BoxDecoration(
                  color: ps.onSurface.withValues(alpha: 0.14),
                  borderRadius: BorderRadius.circular(99),
                ),
                child: Text(
                  '全て歌詞の所為です。',
                  style: TextStyle(
                    fontFamily: kFontSubeana,
                    fontSize: 12.5,
                    fontWeight: FontWeight.w400,
                    color: ps.onSurface,
                  ),
                ),
              )
            else if (lyr != null && lyr.formatLabel.isNotEmpty)
              Container(
                padding: const EdgeInsets.symmetric(horizontal: 9, vertical: 3),
                decoration: BoxDecoration(
                  color: ps.secondaryContainer.withValues(alpha: 0.85),
                  borderRadius: BorderRadius.circular(99),
                ),
                child: Text(
                  lyr.formatLabel,
                  style: TextStyle(
                    fontFamily: kFontMono,
                    fontSize: 11.5,
                    color: ps.onSecondaryContainer,
                  ),
                ),
              ),
            const Spacer(),
            M3IconBtn(
              icon: Icons.folder_open_rounded,
              size: 36,
              iconSize: 18,
              bg: ps.onSurface.withValues(alpha: 0.09),
              fg: ps.onSurface,
              tooltip: 'ローカル .lrc / .txt を読み込む',
              onTap: () async {
                final vid = widget.store.state.current?.v;
                if (vid == null) return;
                final f = await WindowBridge.pickFile(
                  title: '歌詞ファイル (.lrc / .txt)',
                  extensions: const ['lrc', 'txt'],
                );
                if (f != null && f.isNotEmpty) {
                  await widget.store.postAction(
                    {'cmd': 'import_lrc', 'videoId': vid, 'path': f},
                    snackOk: 'ローカル歌詞を読み込みました',
                  );
                }
              },
            ),
            const SizedBox(width: 6),
            M3IconBtn(
              icon: Icons.refresh_rounded,
              size: 36,
              iconSize: 18,
              bg: ps.onSurface.withValues(alpha: 0.09),
              fg: ps.onSurface,
              tooltip: '歌詞を再取得',
              onTap: () => widget.store
                  .postAction({'cmd': 'reload_lyrics'}, snackOk: '歌詞を再取得しています'),
            ),
            if (widget.store.state.hasLocalLyrics) ...[
              const SizedBox(width: 6),
              M3IconBtn(
                icon: Icons.delete_outline_rounded,
                size: 36,
                iconSize: 18,
                bg: ps.error.withValues(alpha: 0.16),
                fg: ps.error,
                tooltip: 'ローカル歌詞を削除',
                onTap: () {
                  final vid = widget.store.state.current?.v;
                  if (vid != null) {
                    widget.store.postAction(
                      {'cmd': 'delete_lrc', 'videoId': vid},
                      snackOk: 'ローカル歌詞を削除しました',
                    );
                  }
                },
              ),
            ],
          ],
        ),
        const SizedBox(height: 8),
        Expanded(
          child: lyr == null
              ? Center(
                  child: !widget.store.state.lyricsResolved
                      ? M3LoadingIndicator(size: 48, contained: true, cs: ps)
                      : Column(
                          mainAxisSize: MainAxisSize.min,
                          children: [
                            Text(
                              '歌詞が見つかりませんでした',
                              style: TextStyle(
                                fontFamily: kFontSans,
                                fontSize: 16,
                                fontWeight: FontWeight.w600,
                                color: ps.onSurfaceVariant,
                              ),
                            ),
                            const SizedBox(height: 12),
                            M3PillButton(
                              label: 'ローカル .lrc / .txt を読み込む',
                              icon: Icons.folder_open_rounded,
                              tonal: true,
                              cs: ps,
                              onTap: () async {
                                final vid = widget.store.state.current?.v;
                                if (vid == null) return;
                                final f = await WindowBridge.pickFile(
                                  title: '歌詞ファイル (.lrc / .txt)',
                                  extensions: const ['lrc', 'txt'],
                                );
                                if (f != null && f.isNotEmpty) {
                                  await widget.store.postAction(
                                    {'cmd': 'import_lrc', 'videoId': vid, 'path': f},
                                    snackOk: 'ローカル歌詞を読み込みました',
                                  );
                                }
                              },
                            ),
                          ],
                        ),
                )
              : lyr.synced && lyr.lines.isNotEmpty
                  ? ValueListenableBuilder<TickFrame>(
                      valueListenable: widget.store.tickNotifier,
                      builder: (_, tk, _) {
                        int activeIdx = 0;
                        for (int i = lyr.lines.length - 1; i >= 0; i--) {
                          if (tk.pos >= lyr.lines[i].s) {
                            activeIdx = i;
                            break;
                          }
                        }
                        if (activeIdx != _lastActiveLyricIdx &&
                            _lyricsScroll.hasClients) {
                          _lastActiveLyricIdx = activeIdx;
                          final estY = (activeIdx * (syncedSz * 1.95) - 110)
                              .clamp(0.0, _lyricsScroll.position.maxScrollExtent);
                          _lyricsScroll.animateTo(
                            estY,
                            duration: const Duration(milliseconds: 360),
                            curve: SonivaMotion.sharpEnter,
                          );
                        }
                        return _fadeMaskVertical(
                          SmoothDesktopScroll(
                            controller: _lyricsScroll,
                            padding: const EdgeInsets.symmetric(
                                vertical: 34, horizontal: 6),
                            child: Column(
                              crossAxisAlignment: center
                                  ? CrossAxisAlignment.center
                                  : CrossAxisAlignment.start,
                              children: [
                                for (int i = 0; i < lyr.lines.length; i++)
                                  SpringPress(
                                    scaleTo: 0.985,
                                    onTap: () => widget.store.postAction(
                                        {'cmd': 'seek', 'ms': lyr.lines[i].s}),
                                    child: Padding(
                                      padding:
                                          const EdgeInsets.symmetric(vertical: 10),
                                      child: SizedBox(
                                        width: double.infinity,
                                        child: AnimatedDefaultTextStyle(
                                          duration:
                                              const Duration(milliseconds: 240),
                                          curve: SonivaMotion.sharpEnter,
                                          textAlign: center
                                              ? TextAlign.center
                                              : TextAlign.left,
                                          style: TextStyle(
                                            fontFamily: lyricFont,
                                            fontSize: i == activeIdx
                                                ? syncedSz
                                                : math.max(21.0, syncedSz * 0.84),
                                            fontWeight: syncedWeight,
                                            height: 1.32,
                                            color: i == activeIdx
                                                ? ps.onSurface
                                                : ps.onSurface.withValues(
                                                    alpha: i < activeIdx
                                                        ? 0.34
                                                        : 0.48),
                                          ),
                                          child: Text(
                                            lyr.lines[i].t.trim().isEmpty
                                                ? '♪'
                                                : lyr.lines[i].t,
                                          ),
                                        ),
                                      ),
                                    ),
                                  ),
                                if (lyr.footer.isNotEmpty) ...[
                                  const SizedBox(height: 16),
                                  Text(
                                    lyr.footer,
                                    style: TextStyle(
                                      fontFamily: lyricFont,
                                      fontSize: 12.5,
                                      color: ps.onSurfaceVariant,
                                    ),
                                  ),
                                ],
                              ],
                            ),
                          ),
                        );
                      },
                    )
                  : _fadeMaskVertical(
                      SmoothDesktopScroll(
                        padding: const EdgeInsets.symmetric(
                            vertical: 20, horizontal: 6),
                        child: SizedBox(
                          width: double.infinity,
                          child: Column(
                            crossAxisAlignment: center
                                ? CrossAxisAlignment.center
                                : CrossAxisAlignment.start,
                            children: [
                              Text(
                                lyr.plainText,
                                textAlign:
                                    center ? TextAlign.center : TextAlign.left,
                                style: TextStyle(
                                  fontFamily: lyricFont,
                                  fontSize: plainSz,
                                  fontWeight: FontWeight.w400,
                                  height: 1.5,
                                  color: ps.onSurface,
                                ),
                              ),
                              if (lyr.footer.isNotEmpty) ...[
                                const SizedBox(height: 16),
                                Text(
                                  lyr.footer,
                                  style: TextStyle(
                                    fontFamily: lyricFont,
                                    fontSize: 12.5,
                                    color: ps.onSurfaceVariant,
                                  ),
                                ),
                              ],
                            ],
                          ),
                        ),
                      ),
                    ),
        ),
      ],
    );
  }

  Widget _buildRelatedPanel(SonivaScheme ps) {
    if (widget.store.relatedLoading) {
      return Center(
        child: M3LoadingIndicator(size: 48, contained: true, cs: ps),
      );
    }
    if (widget.store.relatedShelves.isEmpty) {
      return Center(
        child: Text('関連コンテンツはありません',
            style: TextStyle(
                fontFamily: kFontSans,
                fontSize: 15,
                color: ps.onSurfaceVariant)),
      );
    }
    return _fadeMaskVertical(
      SmoothDesktopScroll(
        padding: const EdgeInsets.symmetric(vertical: 12),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            for (final sh in widget.store.relatedShelves)
              if (sh.items.isNotEmpty) ...[
                Text(
                  sh.title,
                  style: TextStyle(
                    fontFamily: kFontSans,
                    fontSize: 18,
                    fontWeight: FontWeight.w600,
                    color: ps.onSurface,
                  ),
                ),
                const SizedBox(height: 8),
                Builder(builder: (_) {
                  final sSongs = sh.items
                      .map((e) => e.asSong)
                      .whereType<Song>()
                      .toList();
                  if (sh.isSongList || sh.listStyle) {
                    return Column(
                      children: [
                        for (int i = 0; i < sSongs.length; i++)
                          Padding(
                            padding: const EdgeInsets.only(bottom: 4),
                            child: SongRowTile(
                              store: widget.store,
                              song: sSongs[i],
                              queueSongs: sSongs,
                              index: i,
                              queueTitle: sh.title,
                              cs: ps,
                              compact: true,
                            ),
                          ),
                      ],
                    );
                  }
                  return SmoothDesktopScroll(
                    axis: Axis.horizontal,
                    child: Row(
                      children: [
                        for (final it in sh.items) ...[
                          MediaCardTile(
                            store: widget.store,
                            item: it,
                            shelfSongs: sSongs,
                            shelfTitle: sh.title,
                            cs: ps,
                          ),
                          const SizedBox(width: 6),
                        ],
                      ],
                    ),
                  );
                }),
                const SizedBox(height: 18),
              ],
          ],
        ),
      ),
    );
  }

  Widget _buildPopupOverlay(
      _PlayerPopup pop, SonivaScheme ps, PrefsData prefs) {
    Widget body;
    switch (pop) {
      case _PlayerPopup.output:
        final devs = ['', ...widget.store.state.outputs];
        body = Column(
          mainAxisSize: MainAxisSize.min,
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            _popupHeader(Icons.speaker_rounded, '出力デバイス', ps),
            const SizedBox(height: 10),
            for (final dev in devs) ...[
              Builder(builder: (_) {
                final active = (dev.isEmpty &&
                        widget.store.state.outputName.isEmpty) ||
                    (dev.isNotEmpty && dev == widget.store.state.outputName);
                return Padding(
                  padding: const EdgeInsets.only(bottom: 6),
                  child: SpringPress(
                    scaleTo: 0.98,
                    onTap: () {
                      setState(() => _popup = null);
                      widget.store.postAction(
                        {'cmd': 'set_output', 'name': dev},
                        snackOk: '出力デバイスを切り替えました',
                      );
                    },
                    child: Container(
                      width: double.infinity,
                      padding: const EdgeInsets.symmetric(
                          horizontal: 14, vertical: 10),
                      decoration: BoxDecoration(
                        color:
                            active ? ps.primaryContainer : ps.surfaceContainer,
                        borderRadius: BorderRadius.circular(14),
                      ),
                      child: Row(
                        children: [
                          Expanded(
                            child: Text(
                              dev.isEmpty ? 'システム既定のオーディオ出力' : dev,
                              style: TextStyle(
                                fontFamily: kFontSans,
                                fontSize: 14,
                                fontWeight: active
                                    ? FontWeight.w600
                                    : FontWeight.w400,
                                color: active
                                    ? ps.onPrimaryContainer
                                    : ps.onSurface,
                              ),
                            ),
                          ),
                          if (active)
                            Icon(Icons.check_rounded,
                                size: 18, color: ps.onPrimaryContainer),
                        ],
                      ),
                    ),
                  ),
                );
              }),
            ],
          ],
        );

      case _PlayerPopup.bpm:
        final b = widget.store.state.bpm;
        final curBpm = widget.store.tickNotifier.value.liveBpm ?? b?.value ?? 0;
        body = Column(
          mainAxisSize: MainAxisSize.min,
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            _popupHeader(Icons.music_note_rounded, 'BPM・テンポ詳細', ps),
            const SizedBox(height: 12),
            Center(
              child: OdometerText(
                value: curBpm,
                suffix: ' BPM',
                fontSize: 34,
                color: ps.primary,
                suffixColor: ps.onSurfaceVariant,
              ),
            ),
            const SizedBox(height: 12),
            if (b != null) ...[
              if (b.rangeSummary.isNotEmpty)
                Text('推移レンジ: ${b.rangeSummary}',
                    style: TextStyle(
                        fontFamily: kFontSans,
                        fontSize: 13.5,
                        color: ps.onSurface)),
              if (b.key.isNotEmpty)
                Text(
                  'キー: ${b.key}${b.camelot.isNotEmpty ? ' (${b.camelot})' : ''}',
                  style: TextStyle(
                      fontFamily: kFontSans,
                      fontSize: 13.5,
                      color: ps.onSurface),
                ),
              if (b.sourceLabel.isNotEmpty)
                Text('解析ソース: ${b.sourceLabel}',
                    style: TextStyle(
                        fontFamily: kFontSans,
                        fontSize: 12.5,
                        color: ps.onSurfaceVariant)),
              if (b.caution.isNotEmpty)
                Padding(
                  padding: const EdgeInsets.only(top: 6),
                  child: Text(b.caution,
                      style: const TextStyle(
                          fontFamily: kFontSans,
                          fontSize: 12.5,
                          color: kAmberWarn)),
                ),
            ],
          ],
        );

      case _PlayerPopup.playlist:
        final cur = widget.store.state.current;
        final setlists = widget.store.library.setlists;
        body = Column(
          mainAxisSize: MainAxisSize.min,
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            _popupHeader(Icons.playlist_add_rounded, '追加先を選択', ps),
            const SizedBox(height: 10),
            if (cur != null) ...[
              _playlistActionRow(
                Icons.queue_play_next_rounded,
                '次に再生',
                ps,
                () {
                  setState(() => _popup = null);
                  widget.store.postAction(
                    {'cmd': 'queue_next', 'song': cur.toJson()},
                    snackOk: '次に再生へ追加しました',
                  );
                },
              ),
              _playlistActionRow(
                Icons.playlist_add_rounded,
                'キューの末尾に追加',
                ps,
                () {
                  setState(() => _popup = null);
                  widget.store.postAction(
                    {'cmd': 'queue_add', 'song': cur.toJson()},
                    snackOk: 'キューの末尾に追加しました',
                  );
                },
              ),
              if (setlists.isNotEmpty) ...[
                Padding(
                  padding: const EdgeInsets.only(top: 8, bottom: 6),
                  child: Text(
                    'セットリスト',
                    style: TextStyle(
                      fontFamily: kFontSans,
                      fontSize: 12.5,
                      fontWeight: FontWeight.w600,
                      color: ps.onSurfaceVariant,
                    ),
                  ),
                ),
                for (final sl in setlists)
                  _playlistActionRow(
                    Icons.queue_music_rounded,
                    '${sl.name} (${sl.count}曲)',
                    ps,
                    () {
                      setState(() => _popup = null);
                      widget.store.postAction(
                        {
                          'cmd': 'setlist_add_song',
                          'id': sl.id,
                          'song': cur.toJson(),
                        },
                        snackOk: '「${sl.name}」に追加しました',
                      );
                    },
                  ),
              ],
            ],
          ],
        );

      case _PlayerPopup.quick:
        body = Column(
          mainAxisSize: MainAxisSize.min,
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            _popupHeader(Icons.auto_awesome_rounded, '音質・表示クイック設定', ps),
            const SizedBox(height: 10),
            _quickSwitch('DSEE 高域補完', prefs.dseeEnabled, ps,
                (v) => widget.store.setPref('dsee_enabled', v)),
            const SizedBox(height: 8),
            M3ConnectedGroup(
              labels: const ['標準', 'Extreme', 'AI'],
              selected: prefs.dseeMode.clamp(0, 2),
              cs: ps,
              onSelect: (i) => widget.store.setPref('dsee_mode', i),
            ),
            const SizedBox(height: 10),
            _quickSwitch('シークバー音量波形', prefs.seekWaveform, ps,
                (v) => widget.store.setPref('seek_waveform', v)),
            _quickSwitch('オーディオスペクトラム', prefs.spectrumEnabled, ps,
                (v) => widget.store.setPref('spectrum_enabled', v)),
            _quickSwitch('歌詞を中央揃え', prefs.lyricsCenterAlign, ps,
                (v) => widget.store.setPref('lyrics_center_align', v)),
            const SizedBox(height: 8),
            M3ConnectedGroup(
              labels: const ['小', '中', '大', '特大'],
              selected: prefs.lyricsFontSize.clamp(0, 3),
              cs: ps,
              onSelect: (i) => widget.store.setPref('lyrics_font_size', i),
            ),
          ],
        );
    }

    return Stack(
      children: [
        GestureDetector(
          onTap: () => setState(() => _popup = null),
          child: ColoredBox(color: Colors.black.withValues(alpha: 0.45)),
        ),
        Center(
          child: TweenAnimationBuilder<double>(
            tween: Tween(begin: 0.90, end: 1.0),
            duration: const Duration(milliseconds: 200),
            curve: SonivaMotion.sharpEnter,
            builder: (_, sc, child) => Transform.scale(scale: sc, child: child),
            child: FrostedGlass(
              borderRadius: BorderRadius.circular(28),
              tint: ps.surfaceHigh,
              blur: prefs.blur,
              width: 430,
              padding: const EdgeInsets.all(22),
              boxShadow: [
                BoxShadow(
                  color: Colors.black.withValues(alpha: 0.45),
                  blurRadius: 28,
                  offset: const Offset(0, 12),
                ),
              ],
              child: body,
            ),
          ),
        ),
      ],
    );
  }

  Widget _playlistActionRow(
      IconData ic, String label, SonivaScheme ps, VoidCallback onTap) {
    return Padding(
      padding: const EdgeInsets.only(bottom: 6),
      child: SpringPress(
        scaleTo: 0.98,
        onTap: onTap,
        child: Container(
          width: double.infinity,
          padding: const EdgeInsets.symmetric(horizontal: 14, vertical: 11),
          decoration: BoxDecoration(
            color: ps.surfaceContainer,
            borderRadius: BorderRadius.circular(14),
          ),
          child: Row(
            children: [
              Icon(ic, size: 19, color: ps.primary),
              const SizedBox(width: 11),
              Expanded(
                child: Text(
                  label,
                  maxLines: 1,
                  overflow: TextOverflow.ellipsis,
                  style: TextStyle(
                    fontFamily: kFontSans,
                    fontSize: 14,
                    fontWeight: FontWeight.w600,
                    color: ps.onSurface,
                  ),
                ),
              ),
            ],
          ),
        ),
      ),
    );
  }

  Widget _popupHeader(IconData ic, String title, SonivaScheme ps) {
    return Row(
      children: [
        Icon(ic, size: 21, color: ps.primary),
        const SizedBox(width: 10),
        Expanded(
          child: Text(
            title,
            style: TextStyle(
              fontFamily: kFontSans,
              fontSize: 17.5,
              fontWeight: FontWeight.w600,
              color: ps.onSurface,
            ),
          ),
        ),
        M3IconBtn(
          icon: Icons.close_rounded,
          size: 34,
          iconSize: 19,
          fg: ps.onSurfaceVariant,
          onTap: () => setState(() => _popup = null),
        ),
      ],
    );
  }

  Widget _quickSwitch(
      String label, bool val, SonivaScheme ps, ValueChanged<bool> onChanged) {
    return Padding(
      padding: const EdgeInsets.symmetric(vertical: 4),
      child: Row(
        children: [
          Expanded(
            child: Text(
              label,
              style: TextStyle(
                fontFamily: kFontSans,
                fontSize: 14.5,
                fontWeight: FontWeight.w600,
                color: ps.onSurface,
              ),
            ),
          ),
          M3Switch(value: val, cs: ps, onChanged: onChanged),
        ],
      ),
    );
  }
}

class _MorphSeekPainter extends CustomPainter {
  final double progress;
  final double t;
  final SonivaScheme cs;

  const _MorphSeekPainter({
    required this.progress,
    required this.t,
    required this.cs,
  });

  @override
  void paint(Canvas canvas, Size size) {
    final pad = 8.0 * t;
    final left = pad;
    final right = math.max(left + 4, size.width - pad);
    final cy = size.height * 0.5;
    final strokeW = lerpDouble(2.6, 4.2, t)!;
    final thumbX = left + (right - left) * progress.clamp(0.0, 1.0);
    final gap = 6.0 * t;

    final trackPaint = Paint()
      ..style = PaintingStyle.stroke
      ..strokeWidth = strokeW
      ..strokeCap = StrokeCap.round
      ..color = Color.lerp(
        cs.onSurface.withValues(alpha: 0.16),
        cs.secondaryContainer.withValues(alpha: cs.dark ? 0.88 : 0.78),
        t,
      )!;
    if (thumbX + gap < right) {
      canvas.drawLine(Offset(thumbX + gap, cy), Offset(right, cy), trackPaint);
    }
    if (thumbX - gap > left) {
      canvas.drawLine(
        Offset(left, cy),
        Offset(thumbX - gap, cy),
        Paint()
          ..style = PaintingStyle.stroke
          ..strokeWidth = strokeW
          ..strokeCap = StrokeCap.round
          ..color = cs.primary,
      );
    }
    if (t > 0.15) {
      final th = lerpDouble(4.0, 26.0, t)!;
      final tw = lerpDouble(2.0, 4.0, t)!;
      canvas.drawRRect(
        RRect.fromRectAndRadius(
          Rect.fromCenter(center: Offset(thumbX, cy), width: tw, height: th),
          Radius.circular(tw * 0.5),
        ),
        Paint()..color = cs.primary.withValues(alpha: t.clamp(0.0, 1.0)),
      );
    }
  }

  @override
  bool shouldRepaint(covariant _MorphSeekPainter old) =>
      old.progress != progress || old.t != t || old.cs != cs;
}

class _QueueRow extends StatelessWidget {
  final SonivaStore store;
  final Song song;
  final int index;
  final bool active;
  final SonivaScheme ps;

  const _QueueRow({
    required this.store,
    required this.song,
    required this.index,
    required this.active,
    required this.ps,
  });

  @override
  Widget build(BuildContext context) {
    return Padding(
      padding: const EdgeInsets.only(bottom: 5),
      child: Row(
        children: [
          Expanded(
            child: SpringPress(
              scaleTo: 0.985,
              onTap: () =>
                  store.postAction({'cmd': 'queue_jump', 'index': index}),
              child: Container(
                padding:
                    const EdgeInsets.symmetric(horizontal: 10, vertical: 8),
                decoration: BoxDecoration(
                  color: active
                      ? ps.primaryContainer.withValues(alpha: 0.56)
                      : Colors.transparent,
                  borderRadius: BorderRadius.circular(16),
                ),
                child: Row(
                  children: [
                    SonivaArt(
                      url: store.artUrl(song.th, size: 140),
                      headers: store.authHeaders,
                      size: 48,
                      radius: 12,
                      cs: ps,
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
                              fontSize: 15,
                              fontWeight: FontWeight.w600,
                              color: active ? ps.primary : ps.onSurface,
                            ),
                          ),
                          Text(
                            song.displayArtist,
                            maxLines: 1,
                            overflow: TextOverflow.ellipsis,
                            style: TextStyle(
                              fontFamily: kFontSans,
                              fontSize: 12.5,
                              color: ps.onSurfaceVariant,
                            ),
                          ),
                        ],
                      ),
                    ),
                    if (song.d > 0)
                      Text(
                        fmtTimeMs(song.d * 1000),
                        style: TextStyle(
                          fontFamily: kFontMono,
                          fontSize: 12,
                          color: ps.onSurfaceVariant,
                        ),
                      ),
                  ],
                ),
              ),
            ),
          ),
          M3IconBtn(
            icon: Icons.close_rounded,
            size: 32,
            iconSize: 17,
            fg: ps.onSurfaceVariant,
            onTap: () =>
                store.postAction({'cmd': 'queue_remove', 'index': index}),
          ),
        ],
      ),
    );
  }
}

/// Mobile-parity Jacket Swipe Deck:
/// - ALWAYS-ON asymmetric fade mask: Landscape = right edge ONLY (placed far right, ZERO left fade!);
///   Portrait = BOTH left and right edges, cleanly separated outside the resting jacket!
/// - Press / Long-press spring shrink (`0.92x`, exact mobile `JacketSwipeMath.downScale`)!
/// - Full off-screen swipe commit + incoming glide from opposite side!
class _JacketSwipeDeck extends StatefulWidget {
  final double size;
  final double artCenterX;
  final bool portrait;
  final double scale;
  final Widget child;
  final ValueChanged<int> onSwipeCommit;
  final ValueChanged<int> onDoubleTapSide;

  const _JacketSwipeDeck({
    required this.size,
    required this.artCenterX,
    required this.portrait,
    required this.scale,
    required this.child,
    required this.onSwipeCommit,
    required this.onDoubleTapSide,
  });

  @override
  State<_JacketSwipeDeck> createState() => _JacketSwipeDeckState();
}

class _JacketSwipeDeckState extends State<_JacketSwipeDeck>
    with TickerProviderStateMixin {
  late final AnimationController _txCtrl =
      AnimationController.unbounded(vsync: this, value: 0.0);
  late final AnimationController _pressCtrl =
      AnimationController.unbounded(vsync: this, value: 1.0);
  bool _dragging = false;
  int _pendingDir = 0;

  void _setPressed(bool down) {
    _pressCtrl.animateWith(SpringSimulation(
      down ? SonivaMotion.spatialFast : SonivaMotion.liquid,
      _pressCtrl.value,
      down ? 0.92 : 1.0,
      _pressCtrl.velocity,
    ));
  }

  void _onDragEnd(DragEndDetails d, double stageW) {
    _dragging = false;
    _setPressed(false);
    final dx = _txCtrl.value;
    final vx = d.primaryVelocity ?? 0;
    final thresh = (widget.size * 0.24).clamp(64.0, 120.0);
    final dir = (dx <= -thresh || vx < -440)
        ? 1
        : (dx >= thresh || vx > 440)
            ? -1
            : 0;
    if (dir != 0) {
      _pendingDir = dir;
      final exitSpan = math.max(stageW, widget.size) * 1.45 + 80.0;
      final outTarget = dir > 0 ? -exitSpan : exitSpan;
      _txCtrl
          .animateWith(
              SpringSimulation(SonivaMotion.spatialFast, dx, outTarget, vx))
          .whenComplete(() {
        if (!mounted || _pendingDir == 0) return;
        final dCommit = _pendingDir;
        _pendingDir = 0;
        widget.onSwipeCommit(dCommit);
        _txCtrl.value =
            dCommit > 0 ? widget.size * 0.85 : -widget.size * 0.85;
        _txCtrl.animateWith(
            SpringSimulation(SonivaMotion.spatialDefault, _txCtrl.value, 0, 0));
      });
    } else {
      _txCtrl.animateWith(
          SpringSimulation(SonivaMotion.liquid, dx, 0, vx));
    }
  }

  @override
  void dispose() {
    _txCtrl.dispose();
    _pressCtrl.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    return LayoutBuilder(
      builder: (_, box) {
        final stageW = math.max(widget.size + 40.0, box.maxWidth);
        final leftOffset = (widget.artCenterX - widget.size * 0.5)
            .clamp(0.0, math.max(0.0, stageW - widget.size))
            .toDouble();

        return ClipRect(
          // ALWAYS-ON edge fade mask: Landscape = right-only (far right, ZERO left fade!); Portrait = both L & R!
          child: ShaderMask(
            blendMode: BlendMode.dstIn,
            shaderCallback: (bounds) => LinearGradient(
              begin: Alignment.centerLeft,
              end: Alignment.centerRight,
              stops: widget.portrait
                  ? const [0.0, 0.06, 0.94, 1.0]
                  : const [0.0, 0.84, 0.96, 1.0],
              colors: widget.portrait
                  ? const [
                      Colors.transparent,
                      Colors.white,
                      Colors.white,
                      Colors.transparent,
                    ]
                  : const [
                      Colors.white,
                      Colors.white,
                      Color(0x45FFFFFF),
                      Colors.transparent,
                    ],
            ).createShader(bounds),
            child: Listener(
              behavior: HitTestBehavior.translucent,
              onPointerDown: (_) => _setPressed(true),
              onPointerUp: (_) {
                if (!_dragging) _setPressed(false);
              },
              onPointerCancel: (_) {
                if (!_dragging) _setPressed(false);
              },
              child: MouseRegion(
                cursor: _dragging
                    ? SystemMouseCursors.grabbing
                    : SystemMouseCursors.grab,
                child: GestureDetector(
                  behavior: HitTestBehavior.translucent,
                  onDoubleTapDown: (d) {
                    final rel = (d.localPosition.dx - leftOffset) / widget.size;
                    if (rel < 0.38) {
                      widget.onDoubleTapSide(-1);
                    } else if (rel > 0.62) {
                      widget.onDoubleTapSide(1);
                    }
                  },
                  onHorizontalDragStart: (_) {
                    _dragging = true;
                    _pendingDir = 0;
                    _txCtrl.stop();
                    _setPressed(true);
                  },
                  onHorizontalDragUpdate: (d) {
                    _txCtrl.value += d.delta.dx;
                  },
                  onHorizontalDragEnd: (d) => _onDragEnd(d, stageW),
                  onHorizontalDragCancel: () {
                    _dragging = false;
                    _setPressed(false);
                    _txCtrl.animateWith(SpringSimulation(
                        SonivaMotion.liquid, _txCtrl.value, 0, 0));
                  },
                  child: AnimatedBuilder(
                    animation: Listenable.merge([_txCtrl, _pressCtrl]),
                    builder: (_, child) {
                      final pose =
                          computeJacketDragPose(_txCtrl.value, widget.size);
                      final effScale =
                          widget.scale * _pressCtrl.value.clamp(0.84, 1.05);
                      return Stack(
                        children: [
                          Positioned(
                            left: leftOffset,
                            top: (box.maxHeight - widget.size) * 0.5,
                            width: widget.size,
                            height: widget.size,
                            child: Transform.translate(
                              offset: Offset(pose.tx, 0),
                              child: Transform.rotate(
                                angle: pose.rotRad,
                                child: Transform.scale(
                                  scale: effScale,
                                  child: Opacity(opacity: pose.alpha, child: child),
                                ),
                              ),
                            ),
                          ),
                        ],
                      );
                    },
                    child: SizedBox(
                      width: widget.size,
                      height: widget.size,
                      child: widget.child,
                    ),
                  ),
                ),
              ),
            ),
          ),
        );
      },
    );
  }
}
