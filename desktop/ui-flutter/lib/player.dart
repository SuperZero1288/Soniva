import 'dart:async';
import 'dart:math' as math;
import 'dart:ui';

import 'package:flutter/material.dart';
import 'package:flutter/physics.dart';

import 'engine.dart';
import 'models.dart';
import 'motion_kit.dart';
import 'screens.dart';

enum _PlayerPopup { output, bpm, quick }

/// Pure helper matching mobile `JacketSwipeMath` (unit-tested).
class JacketSwipePose {
  final double tx;
  final double rotRad;
  final double alpha;
  const JacketSwipePose(this.tx, this.rotRad, this.alpha);
}

JacketSwipePose computeJacketDragPose(double dx, double width) {
  final w = math.max(1.0, width);
  return JacketSwipePose(
    dx * 0.85,
    (dx / 48.0) * (math.pi / 180.0),
    1.0 - math.min(0.45, dx.abs() / (w * 1.1)),
  );
}

/// Computes exact PlayBar bounding box inside the bottom dock so the shared-element morph blooms directly out of it!
Rect computePlaybarOriginRect(Size win, bool showLabelsPref) {
  final compact = win.width < 880;
  final ultra = win.width < 640;
  final showLabels = showLabelsPref && !compact;
  final gap = ultra ? 6.0 : 8.0;
  final tabW = (showLabels ? 104.0 : 62.0) * 3.0 + 16.0;
  final barW = ultra ? 192.0 : compact ? 246.0 : 332.0;
  final volW = ultra ? 118.0 : 146.0;
  const setW = 58.0;
  final totalW = tabW + gap + barW + gap + volW + gap + setW;
  final startX = math.max(10.0, (win.width - totalW) * 0.5);
  return Rect.fromLTWH(
    startX + tabW + gap,
    math.max(0.0, win.height - 14.0 - 58.0),
    barW,
    58.0,
  );
}

/// Unified Continuous Shared-Element Morphing Full Now Playing Shell:
/// Morphs continuously from `originRect` (PlayBar) -> full window (`0..1`),
/// flying the SAME artwork smoothly from the bottom dock into the 50/50 Landscape or Portrait stage!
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

  // Pause & scrub shrink spring (`0 = playing full size`, `1 = paused/scrubbing shrunk to 0.925`)
  late final AnimationController _pauseDimCtrl = AnimationController(
    vsync: this,
    duration: const Duration(milliseconds: 280),
  );

  // Double-tap jacket seek visual indicator
  String _seekHint = '';
  int _seekHintSide = 0;
  Timer? _seekHintTimer;

  // Auto-scroll controller for synced lyrics
  final ScrollController _lyricsScroll = ScrollController();
  int _lastActiveLyricIdx = -1;

  @override
  void didUpdateWidget(covariant MorphNowPlayingOverlay oldWidget) {
    super.didUpdateWidget(oldWidget);
    _syncPauseDim();
  }

  void _syncPauseDim() {
    final want =
        (!widget.store.state.playing && widget.store.state.current != null) ||
            _scrubFrac != null;
    if (want && _pauseDimCtrl.status != AnimationStatus.forward && _pauseDimCtrl.value < 1) {
      _pauseDimCtrl.forward();
    } else if (!want && _pauseDimCtrl.status != AnimationStatus.reverse && _pauseDimCtrl.value > 0) {
      _pauseDimCtrl.reverse();
    }
  }

  void _toggleSubTab(PlayerSubTab tab) {
    setState(() {
      if (_subTab == tab) {
        _subTab = null;
      } else {
        _subDir = _subTab == null ? 1 : (tab.index > _subTab!.index ? 1 : -1);
        _subTab = tab;
      }
    });
    if (_subTab == PlayerSubTab.lyrics) {
      unawaited(widget.store.postAction({'cmd': 'ensure_lyrics'}));
    } else if (_subTab == PlayerSubTab.related) {
      unawaited(widget.store.loadRelatedForCurrent());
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

  @override
  void dispose() {
    _pauseDimCtrl.dispose();
    _seekHintTimer?.cancel();
    _lyricsScroll.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    return AnimatedBuilder(
      animation: Listenable.merge([widget.expandAnim, _pauseDimCtrl]),
      builder: (context, _) {
        final p = widget.expandAnim.value.clamp(0.0, 1.0);
        if (p <= 0.002) return const SizedBox.shrink();

        final size = MediaQuery.sizeOf(context);
        final origin = computePlaybarOriginRect(
          size,
          widget.store.state.prefs.desktopShowTabLabels,
        );
        final full = Offset.zero & size;
        final rect = Rect.lerp(origin, full, p)!;
        final radius = 29.0 * (1.0 - p);

        final ps = widget.ps;
        final prefs = widget.store.state.prefs;
        final baseBg = Color.lerp(
            ps.surface, ps.primaryContainer, ps.dark ? 0.16 : 0.14)!;
        final cur = widget.store.state.current;
        final artUrl =
            cur != null ? widget.store.artUrl(cur.th, size: 512) : '';
        final portrait = size.height > size.width;
        final contentAlpha = ((p - 0.25) / 0.55).clamp(0.0, 1.0);
        final pauseDim = _pauseDimCtrl.value;

        // Compute shared-element artwork hero rect when morphing (`0 < p < 0.99`)
        final miniArtRect = Rect.fromLTWH(
          origin.left + 9,
          origin.top + 9,
          40,
          40,
        );
        final availH = math.max(240.0, size.height - 220.0);
        final double fullArtSize;
        final Offset fullArtCenter;
        if (portrait) {
          fullArtSize =
              math.min(size.width - 72.0, math.max(170.0, size.height - 430.0))
                  .clamp(170.0, 360.0);
          fullArtCenter = Offset(size.width * 0.5, 110 + fullArtSize * 0.5);
        } else if (_subTab == null) {
          fullArtSize = math.min(size.width * 0.42, availH * 0.88).clamp(210.0, 460.0);
          fullArtCenter = Offset(size.width * 0.25, 44 + (size.height - 150) * 0.5);
        } else {
          fullArtSize = math.min(size.width * 0.24, availH * 0.46).clamp(156.0, 260.0);
          fullArtCenter = Offset(size.width * 0.22, 120 + fullArtSize * 0.5);
        }
        final fullArtRect = Rect.fromCenter(
          center: fullArtCenter,
          width: fullArtSize,
          height: fullArtSize,
        );
        final morphArtRect = Rect.lerp(miniArtRect, fullArtRect, p)!;
        final morphArtRad = lerpDouble(20.0, 28.0, p)!;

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
                      // 1) Base tinted Material surface
                      ColoredBox(color: baseBg),

                      // 2) Full-bleed blurred artwork backdrop
                      if (artUrl.isNotEmpty)
                        Opacity(
                          opacity: p,
                          child: ImageFiltered(
                            imageFilter:
                                ImageFilter.blur(sigmaX: 38, sigmaY: 38),
                            child: Image.network(
                              artUrl,
                              headers: widget.store.authHeaders,
                              fit: BoxFit.cover,
                              gaplessPlayback: true,
                              errorBuilder: (_, _, _) =>
                                  const SizedBox.shrink(),
                            ),
                          ),
                        ),

                      // 3) 3-stop Material vertical legibility scrim
                      DecoratedBox(
                        decoration: BoxDecoration(
                          gradient: LinearGradient(
                            begin: Alignment.topCenter,
                            end: Alignment.bottomCenter,
                            stops: const [0.0, 0.55, 1.0],
                            colors: [
                              baseBg.withValues(alpha: ps.dark ? 0.42 : 0.54),
                              baseBg.withValues(alpha: ps.dark ? 0.76 : 0.82),
                              baseBg.withValues(alpha: 0.94),
                            ],
                          ),
                        ),
                      ),

                      // 4) Subtle dark veil when paused or scrubbing
                      if (pauseDim > 0.01)
                        ColoredBox(
                          color: Colors.black.withValues(alpha: 0.16 * pauseDim),
                        ),

                      // 5) 144Hz GPU Audio Spectrum
                      if (prefs.spectrumEnabled && p > 0.45)
                        Positioned(
                          left: 0,
                          right: 0,
                          bottom: 70,
                          height: (size.height *
                                  (prefs.spectrumHeight / 100.0) *
                                  0.48)
                              .clamp(90.0, 340.0),
                          child: IgnorePointer(
                            child: Opacity(
                              opacity: contentAlpha,
                              child: AudioSpectrumView(
                                tick: widget.store.tickNotifier,
                                color: ps.primary,
                                motionBlur: prefs.spectrumMotionBlur,
                                opacityPct: prefs.spectrumOpacity,
                              ),
                            ),
                          ),
                        ),

                      // 6) Foreground Now Playing Content
                      Opacity(
                        opacity: contentAlpha,
                        child: Padding(
                          padding: const EdgeInsets.fromLTRB(28, 44, 28, 84),
                          child: Column(
                            children: [
                              _buildTopHeader(ps, prefs),
                              const SizedBox(height: 12),
                              Expanded(
                                child: portrait
                                    ? _buildPortraitStage(
                                        size, ps, pauseDim, p >= 0.96)
                                    : _buildLandscapeStage(
                                        size, ps, pauseDim, p >= 0.96),
                              ),
                              const SizedBox(height: 10),
                              _buildStageStrip(ps, prefs.blur),
                            ],
                          ),
                        ),
                      ),

                      // 7) Floating Material Popups (Output / BPM Odometer / Quick Sheet)
                      if (_popup != null && p > 0.85)
                        _buildPopupOverlay(_popup!, ps, prefs),
                    ],
                  ),
                ),
              ),
            ),

            // Shared-element flying Jacket while morphing (`0.005 < p < 0.96`)!
            if (p > 0.005 && p < 0.96 && !(portrait && _subTab != null))
              Positioned.fromRect(
                rect: morphArtRect,
                child: IgnorePointer(
                  child: DecoratedBox(
                    decoration: BoxDecoration(
                      borderRadius: BorderRadius.circular(morphArtRad),
                      boxShadow: [
                        BoxShadow(
                          color: Colors.black.withValues(alpha: 0.34 * p),
                          blurRadius: 28 * p,
                          offset: Offset(0, 12 * p),
                        ),
                      ],
                    ),
                    child: SonivaArt(
                      url: artUrl,
                      headers: widget.store.authHeaders,
                      size: morphArtRect.width,
                      radius: morphArtRad,
                      cs: ps,
                    ),
                  ),
                ),
              ),
          ],
        );
      },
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
          size: 40,
          iconSize: 26,
          bg: ps.onSurface.withValues(alpha: 0.08),
          fg: ps.onSurface,
          onTap: widget.onCollapse,
        ),
        const Spacer(),
        Column(
          children: [
            Text(
              '再生中',
              style: TextStyle(
                fontFamily: kFontSans,
                fontSize: 11,
                fontWeight: FontWeight.w600,
                color: ps.onSurfaceVariant,
              ),
            ),
            Text(
              sub,
              style: TextStyle(
                fontFamily: kFontSans,
                fontSize: 13.5,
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
              size: 38,
              iconSize: 19,
              bg: prefs.eqEnabled
                  ? ps.primaryContainer
                  : ps.onSurface.withValues(alpha: 0.08),
              fg: prefs.eqEnabled ? ps.onPrimaryContainer : ps.onSurface,
              tooltip: 'イコライザー',
              onTap: () {
                widget.onCollapse();
                widget.store.openEqFromPlayer();
              },
            ),
            const SizedBox(width: 6),
            M3IconBtn(
              icon: Icons.speaker_rounded,
              size: 38,
              iconSize: 19,
              bg: _popup == _PlayerPopup.output
                  ? ps.primaryContainer
                  : ps.onSurface.withValues(alpha: 0.08),
              fg: _popup == _PlayerPopup.output
                  ? ps.onPrimaryContainer
                  : ps.onSurface,
              tooltip: '出力デバイス',
              onTap: () => setState(() => _popup =
                  _popup == _PlayerPopup.output ? null : _PlayerPopup.output),
            ),
            const SizedBox(width: 6),
            M3IconBtn(
              icon: Icons.auto_awesome_rounded,
              size: 38,
              iconSize: 19,
              bg: _popup == _PlayerPopup.quick
                  ? ps.primaryContainer
                  : ps.onSurface.withValues(alpha: 0.08),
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

  Widget _buildLandscapeStage(
      Size size, SonivaScheme ps, double pauseDim, bool showLiveArt) {
    final availH = math.max(240.0, size.height - 220.0);
    if (_subTab == null) {
      final artSz =
          math.min(size.width * 0.42, availH * 0.88).clamp(210.0, 460.0);
      return Row(
        children: [
          Expanded(
            child: Center(
              child: Opacity(
                opacity: showLiveArt ? 1.0 : 0.0,
                child: _buildInteractiveJacket(artSz, ps, pauseDim),
              ),
            ),
          ),
          const SizedBox(width: 24),
          Expanded(
            child: Center(
              child: ConstrainedBox(
                constraints: const BoxConstraints(maxWidth: 520),
                child: _buildControls(ps, compact: false),
              ),
            ),
          ),
        ],
      );
    }

    final artSz =
        math.min(size.width * 0.24, availH * 0.46).clamp(156.0, 260.0);
    return Row(
      children: [
        Expanded(
          flex: 44,
          child: Center(
            child: ConstrainedBox(
              constraints: const BoxConstraints(maxWidth: 420),
              child: Column(
                mainAxisSize: MainAxisSize.min,
                children: [
                  Opacity(
                    opacity: showLiveArt ? 1.0 : 0.0,
                    child: _buildInteractiveJacket(artSz, ps, pauseDim),
                  ),
                  const SizedBox(height: 16),
                  _buildControls(ps, compact: true),
                ],
              ),
            ),
          ),
        ),
        const SizedBox(width: 20),
        Expanded(
          flex: 56,
          child: _buildSubTabPanel(_subTab!, ps),
        ),
      ],
    );
  }

  Widget _buildPortraitStage(
      Size size, SonivaScheme ps, double pauseDim, bool showLiveArt) {
    if (_subTab != null) {
      final cur = widget.store.state.current;
      return Column(
        children: [
          Container(
            height: 64,
            padding: const EdgeInsets.symmetric(horizontal: 10),
            decoration: BoxDecoration(
              color: ps.surfaceHigh.withValues(alpha: 0.72),
              borderRadius: BorderRadius.circular(18),
            ),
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
                          size: 50,
                          radius: 12,
                          cs: ps,
                        ),
                        const SizedBox(width: 12),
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
                                  fontSize: 14.5,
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
                                  fontSize: 12,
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
                  size: 40,
                  iconSize: 22,
                  bg: ps.primary,
                  fg: ps.onPrimary,
                  radius: widget.store.state.playing ? 14 : 20,
                  onTap: () => widget.store.postAction({'cmd': 'toggle'}),
                ),
              ],
            ),
          ),
          const SizedBox(height: 12),
          Expanded(child: _buildSubTabPanel(_subTab!, ps)),
        ],
      );
    }

    final artSz =
        math.min(size.width - 72.0, math.max(170.0, size.height - 430.0))
            .clamp(170.0, 360.0);
    return Column(
      children: [
        Expanded(
          child: Center(
            child: Opacity(
              opacity: showLiveArt ? 1.0 : 0.0,
              child: _buildInteractiveJacket(artSz, ps, pauseDim),
            ),
          ),
        ),
        const SizedBox(height: 14),
        ConstrainedBox(
          constraints: const BoxConstraints(maxWidth: 480),
          child: _buildControls(ps, compact: false),
        ),
      ],
    );
  }

  Widget _buildInteractiveJacket(
      double size, SonivaScheme ps, double pauseDim) {
    final cur = widget.store.state.current;
    final artUrl = cur != null ? widget.store.artUrl(cur.th, size: 512) : '';
    final scale = 1.0 - 0.075 * pauseDim;

    return _JacketSwipeDeck(
      size: size,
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
                      .withValues(alpha: 0.36 * (1.0 - 0.3 * pauseDim)),
                  blurRadius: 32,
                  offset: const Offset(0, 14),
                ),
              ],
            ),
            child: SonivaArt(
              url: artUrl,
              headers: widget.store.authHeaders,
              size: size,
              radius: 28,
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
                          fontSize: 13,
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

  Widget _buildControls(SonivaScheme ps, {required bool compact}) {
    final cur = widget.store.state.current;
    final prefs = widget.store.state.prefs;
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

        final playSz = compact ? 60.0 : 74.0;
        final playing = tk.playing;
        final repOne = widget.store.state.repeat == 'ONE';
        final repOn = widget.store.state.repeat != 'OFF' &&
            widget.store.state.repeat.isNotEmpty;

        return Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          mainAxisSize: MainAxisSize.min,
          children: [
            // Title (Draggable Marquee!) + Artist + Like Button
            Row(
              children: [
                Expanded(
                  child: Column(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      DraggableMarquee(
                        text: cur?.t ?? '再生中の曲はありません',
                        style: TextStyle(
                          fontFamily: kFontSans,
                          fontSize: compact ? 20 : 26,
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
                          fontSize: compact ? 13.5 : 15.5,
                          color: ps.onSurfaceVariant,
                        ),
                      ),
                    ],
                  ),
                ),
                const SizedBox(width: 12),
                M3IconBtn(
                  icon: isLiked
                      ? Icons.favorite_rounded
                      : Icons.favorite_border_rounded,
                  size: 44,
                  iconSize: 23,
                  bg: isLiked
                      ? ps.primaryContainer.withValues(alpha: 0.72)
                      : ps.onSurface.withValues(alpha: 0.08),
                  fg: isLiked ? ps.primary : ps.onSurface,
                  onTap: cur == null
                      ? null
                      : () => widget.store.postAction(
                            {
                              'cmd': 'like',
                              'song': cur.toJson(),
                              'liked': !isLiked,
                            },
                            snackOk:
                                !isLiked ? '高評価に追加しました' : '高評価を解除しました',
                          ),
                ),
              ],
            ),
            const SizedBox(height: 10),

            // Status Chips (Output + Source + Live 3D BPM Odometer!)
            Row(
              children: [
                SpringPress(
                  scaleTo: 0.94,
                  onTap: () => setState(() => _popup = _PlayerPopup.output),
                  child: Container(
                    padding:
                        const EdgeInsets.symmetric(horizontal: 11, vertical: 5),
                    decoration: BoxDecoration(
                      color: ps.secondaryContainer.withValues(alpha: 0.85),
                      borderRadius: BorderRadius.circular(99),
                    ),
                    child: Row(
                      mainAxisSize: MainAxisSize.min,
                      children: [
                        Icon(Icons.speaker_rounded,
                            size: 14, color: ps.onSecondaryContainer),
                        const SizedBox(width: 5),
                        ConstrainedBox(
                          constraints: const BoxConstraints(maxWidth: 160),
                          child: Text(
                            outName,
                            maxLines: 1,
                            overflow: TextOverflow.ellipsis,
                            style: TextStyle(
                              fontFamily: kFontSans,
                              fontSize: 11.5,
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
                  const SizedBox(width: 7),
                  Container(
                    padding:
                        const EdgeInsets.symmetric(horizontal: 10, vertical: 5),
                    decoration: BoxDecoration(
                      color: ps.onSurface.withValues(alpha: 0.09),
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
                        fontSize: 11.5,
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
                          horizontal: 11, vertical: 4),
                      decoration: BoxDecoration(
                        color: ps.surfaceHigh.withValues(alpha: 0.85),
                        borderRadius: BorderRadius.circular(99),
                      ),
                      child: Row(
                        mainAxisSize: MainAxisSize.min,
                        children: [
                          Icon(Icons.music_note_rounded,
                              size: 14,
                              color: bpmEst ? kAmberWarn : ps.primary),
                          const SizedBox(width: 4),
                          OdometerText(
                            value: bpmVal,
                            suffix: bpmEst ? ' BPM~' : ' BPM',
                            fontSize: 12,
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

            // Material 3 Expressive Wavy Seekbar + Separated Waveform
            WavySeekBar(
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
            const SizedBox(height: 12),

            // Material Transport Controls (Squircle-Morphing Play Button!)
            Row(
              children: [
                M3IconBtn(
                  icon: Icons.shuffle_rounded,
                  size: 42,
                  iconSize: 21,
                  bg: widget.store.state.shuffle
                      ? ps.secondaryContainer
                      : Colors.transparent,
                  fg: widget.store.state.shuffle
                      ? ps.onSecondaryContainer
                      : ps.onSurfaceVariant,
                  onTap: () => widget.store.postAction({'cmd': 'shuffle'}),
                ),
                const Spacer(),
                M3IconBtn(
                  icon: Icons.skip_previous_rounded,
                  size: compact ? 46 : 54,
                  iconSize: 28,
                  bg: ps.onSurface.withValues(alpha: 0.08),
                  fg: ps.onSurface,
                  radius: 27,
                  onTap: () => widget.store.postAction({'cmd': 'prev'}),
                ),
                SizedBox(width: compact ? 12 : 16),
                M3IconBtn(
                  icon: playing
                      ? Icons.pause_rounded
                      : Icons.play_arrow_rounded,
                  size: playSz,
                  iconSize: compact ? 30 : 36,
                  bg: ps.primary,
                  fg: ps.onPrimary,
                  radius: playing ? playSz * 0.34 : playSz * 0.50,
                  pressedRadius: playSz * 0.24,
                  onTap: () => widget.store.postAction({'cmd': 'toggle'}),
                ),
                SizedBox(width: compact ? 12 : 16),
                M3IconBtn(
                  icon: Icons.skip_next_rounded,
                  size: compact ? 46 : 54,
                  iconSize: 28,
                  bg: ps.onSurface.withValues(alpha: 0.08),
                  fg: ps.onSurface,
                  radius: 27,
                  onTap: () => widget.store.postAction({'cmd': 'next'}),
                ),
                const Spacer(),
                M3IconBtn(
                  icon: repOne ? Icons.repeat_one_rounded : Icons.repeat_rounded,
                  size: 42,
                  iconSize: 21,
                  bg: repOn ? ps.secondaryContainer : Colors.transparent,
                  fg: repOn ? ps.onSecondaryContainer : ps.onSurfaceVariant,
                  onTap: () => widget.store.postAction({'cmd': 'repeat'}),
                ),
              ],
            ),

            if (widget.store.state.state == 'ERROR' &&
                widget.store.state.error.isNotEmpty) ...[
              const SizedBox(height: 10),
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
      borderRadius: BorderRadius.circular(21),
      tint: ps.surfaceHigh,
      blur: blur,
      height: 44,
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
        slotWidth: 106,
        height: 44,
        pillHeight: 34,
        pillColor: ps.secondaryContainer,
        activeFg: ps.onSecondaryContainer,
        inactiveFg: ps.onSurfaceVariant,
        onSelect: (i) => _toggleSubTab(PlayerSubTab.values[i]),
      ),
    );
  }

  Widget _buildSubTabPanel(PlayerSubTab sub, SonivaScheme ps) {
    final panelBg = ps.surfaceContainer.withValues(alpha: ps.dark ? 0.72 : 0.84);
    return FrostedGlass(
      borderRadius: BorderRadius.circular(28),
      tint: panelBg,
      blur: widget.store.state.prefs.blur,
      padding: const EdgeInsets.all(16),
      child: AnimatedSwitcher(
        duration: const Duration(milliseconds: 260),
        switchInCurve: Curves.easeOutCubic,
        switchOutCurve: Curves.easeInCubic,
        transitionBuilder: (child, anim) => FadeTransition(
          opacity: anim,
          child: SlideTransition(
            position: Tween<Offset>(
              begin: Offset(0.08 * _subDir, 0),
              end: Offset.zero,
            ).animate(anim),
            child: child,
          ),
        ),
        child: KeyedSubtree(
          key: ValueKey(sub),
          child: switch (sub) {
            PlayerSubTab.queue => _buildQueuePanel(ps),
            PlayerSubTab.lyrics => _buildLyricsPanel(ps),
            PlayerSubTab.related => _buildRelatedPanel(ps),
          },
        ),
      ),
    );
  }

  Widget _buildQueuePanel(SonivaScheme ps) {
    final q = widget.store.state.queue;
    final curIdx = widget.store.state.queueIndex;
    return Column(
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        Text(
          '再生キュー (${q.length} 曲)',
          style: TextStyle(
            fontFamily: kFontSans,
            fontSize: 16,
            fontWeight: FontWeight.w600,
            color: ps.onSurface,
          ),
        ),
        const SizedBox(height: 10),
        Expanded(
          child: q.isEmpty
              ? Center(
                  child: Text('再生キューは空です',
                      style: TextStyle(
                          fontFamily: kFontSans, color: ps.onSurfaceVariant)),
                )
              : SmoothDesktopScroll(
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
      ],
    );
  }

  /// Lyrics Panel with Hidden Subeana Font Easter Egg (`lyrics.subeanaStyle == true` -> `GenZenGothic Kai` upright!)
  Widget _buildLyricsPanel(SonivaScheme ps) {
    final prefs = widget.store.state.prefs;
    final center = prefs.lyricsCenterAlign;
    final lyr = widget.store.state.lyrics;
    final isSubeana = lyr?.subeanaStyle == true;

    final syncedSz = switch (prefs.lyricsFontSize) {
      0 => 26.0,
      1 => 32.0,
      2 => 38.0,
      _ => 44.0,
    };
    final plainSz = switch (prefs.lyricsFontSize) {
      0 => 20.0,
      1 => 24.0,
      2 => 28.0,
      _ => 32.0,
    };

    // Exact Subeana font: `GenZenGothic Kai`, FontWeight.w400 (NEVER bold — kana/kanji ratio baked in TTF!)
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
                fontSize: 16,
                fontWeight: FontWeight.w600,
                color: ps.onSurface,
              ),
            ),
            const SizedBox(width: 8),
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
                    fontSize: 12,
                    fontWeight: FontWeight.w400,
                    color: ps.onSurface,
                  ),
                ),
              )
            else if (lyr != null && lyr.formatLabel.isNotEmpty)
              Container(
                padding: const EdgeInsets.symmetric(horizontal: 8, vertical: 2),
                decoration: BoxDecoration(
                  color: ps.secondaryContainer,
                  borderRadius: BorderRadius.circular(99),
                ),
                child: Text(
                  lyr.formatLabel,
                  style: TextStyle(
                    fontFamily: kFontMono,
                    fontSize: 11,
                    color: ps.onSecondaryContainer,
                  ),
                ),
              ),
            const Spacer(),
            M3IconBtn(
              icon: Icons.folder_open_rounded,
              size: 32,
              iconSize: 16,
              bg: ps.onSurface.withValues(alpha: 0.08),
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
              size: 32,
              iconSize: 16,
              bg: ps.onSurface.withValues(alpha: 0.08),
              fg: ps.onSurface,
              tooltip: '歌詞を再取得',
              onTap: () => widget.store
                  .postAction({'cmd': 'reload_lyrics'}, snackOk: '歌詞を再取得しています'),
            ),
            if (widget.store.state.hasLocalLyrics) ...[
              const SizedBox(width: 6),
              M3IconBtn(
                icon: Icons.delete_outline_rounded,
                size: 32,
                iconSize: 16,
                bg: ps.error.withValues(alpha: 0.14),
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
        const SizedBox(height: 10),
        Expanded(
          child: lyr == null
              ? Center(
                  child: !widget.store.state.lyricsResolved
                      ? Text('歌詞を検索中…',
                          style: TextStyle(
                              fontFamily: kFontSans,
                              fontSize: 15,
                              color: ps.onSurfaceVariant))
                      : Column(
                          mainAxisSize: MainAxisSize.min,
                          children: [
                            Text(
                              '歌詞が見つかりませんでした',
                              style: TextStyle(
                                fontFamily: kFontSans,
                                fontSize: 15,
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
                            duration: const Duration(milliseconds: 420),
                            curve: Curves.easeOutCubic,
                          );
                        }
                        return SmoothDesktopScroll(
                          controller: _lyricsScroll,
                          padding: const EdgeInsets.symmetric(
                              vertical: 28, horizontal: 8),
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
                                        const EdgeInsets.symmetric(vertical: 9),
                                    child: SizedBox(
                                      width: double.infinity,
                                      child: AnimatedDefaultTextStyle(
                                        duration:
                                            const Duration(milliseconds: 260),
                                        curve: Curves.easeOutCubic,
                                        textAlign: center
                                            ? TextAlign.center
                                            : TextAlign.left,
                                        style: TextStyle(
                                          fontFamily: lyricFont,
                                          fontSize: i == activeIdx
                                              ? syncedSz
                                              : math.max(20.0, syncedSz * 0.84),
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
                                    fontSize: 12,
                                    color: ps.onSurfaceVariant,
                                  ),
                                ),
                              ],
                            ],
                          ),
                        );
                      },
                    )
                  : SmoothDesktopScroll(
                      padding: const EdgeInsets.symmetric(
                          vertical: 14, horizontal: 8),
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
                                  fontSize: 12,
                                  color: ps.onSurfaceVariant,
                                ),
                              ),
                            ],
                          ],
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
        child: Text('関連トラックを読み込み中…',
            style: TextStyle(fontFamily: kFontSans, color: ps.onSurfaceVariant)),
      );
    }
    if (widget.store.relatedShelves.isEmpty) {
      return Center(
        child: Text('関連コンテンツはありません',
            style: TextStyle(fontFamily: kFontSans, color: ps.onSurfaceVariant)),
      );
    }
    return SmoothDesktopScroll(
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          for (final sh in widget.store.relatedShelves)
            if (sh.items.isNotEmpty) ...[
              Text(
                sh.title,
                style: TextStyle(
                  fontFamily: kFontSans,
                  fontSize: 16,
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
              const SizedBox(height: 16),
            ],
        ],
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
                        color: active ? ps.primaryContainer : ps.surfaceContainer,
                        borderRadius: BorderRadius.circular(14),
                      ),
                      child: Row(
                        children: [
                          Expanded(
                            child: Text(
                              dev.isEmpty ? 'システム既定のオーディオ出力' : dev,
                              style: TextStyle(
                                fontFamily: kFontSans,
                                fontSize: 13.5,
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
                                size: 17, color: ps.onPrimaryContainer),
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
                fontSize: 32,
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
                        fontSize: 13,
                        color: ps.onSurface)),
              if (b.key.isNotEmpty)
                Text(
                  'キー: ${b.key}${b.camelot.isNotEmpty ? ' (${b.camelot})' : ''}',
                  style: TextStyle(
                      fontFamily: kFontSans, fontSize: 13, color: ps.onSurface),
                ),
              if (b.sourceLabel.isNotEmpty)
                Text('解析ソース: ${b.sourceLabel}',
                    style: TextStyle(
                        fontFamily: kFontSans,
                        fontSize: 12,
                        color: ps.onSurfaceVariant)),
              if (b.caution.isNotEmpty)
                Padding(
                  padding: const EdgeInsets.only(top: 6),
                  child: Text(b.caution,
                      style: const TextStyle(
                          fontFamily: kFontSans,
                          fontSize: 12,
                          color: kAmberWarn)),
                ),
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
            duration: const Duration(milliseconds: 220),
            curve: Curves.easeOutBack,
            builder: (_, sc, child) => Transform.scale(scale: sc, child: child),
            child: FrostedGlass(
              borderRadius: BorderRadius.circular(28),
              tint: ps.surfaceHigh,
              blur: prefs.blur,
              width: 420,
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

  Widget _popupHeader(IconData ic, String title, SonivaScheme ps) {
    return Row(
      children: [
        Icon(ic, size: 20, color: ps.primary),
        const SizedBox(width: 10),
        Expanded(
          child: Text(
            title,
            style: TextStyle(
              fontFamily: kFontSans,
              fontSize: 17,
              fontWeight: FontWeight.w600,
              color: ps.onSurface,
            ),
          ),
        ),
        M3IconBtn(
          icon: Icons.close_rounded,
          size: 32,
          iconSize: 18,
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
                fontSize: 14,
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
      padding: const EdgeInsets.only(bottom: 4),
      child: Row(
        children: [
          Expanded(
            child: SpringPress(
              scaleTo: 0.985,
              onTap: () =>
                  store.postAction({'cmd': 'queue_jump', 'index': index}),
              child: Container(
                padding:
                    const EdgeInsets.symmetric(horizontal: 10, vertical: 7),
                decoration: BoxDecoration(
                  color: active
                      ? ps.primaryContainer.withValues(alpha: 0.56)
                      : Colors.transparent,
                  borderRadius: BorderRadius.circular(14),
                ),
                child: Row(
                  children: [
                    SonivaArt(
                      url: store.artUrl(song.th, size: 140),
                      headers: store.authHeaders,
                      size: 44,
                      radius: 10,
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
                              fontSize: 14,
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
                              fontSize: 12,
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
                          fontSize: 11.5,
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
            size: 30,
            iconSize: 16,
            fg: ps.onSurfaceVariant,
            onTap: () =>
                store.postAction({'cmd': 'queue_remove', 'index': index}),
          ),
        ],
      ),
    );
  }
}

/// Mobile-parity 2-phase velocity-tracked Jacket Swipe Deck + Double-Tap Edge Seek!
class _JacketSwipeDeck extends StatefulWidget {
  final double size;
  final double scale;
  final Widget child;
  final ValueChanged<int> onSwipeCommit;
  final ValueChanged<int> onDoubleTapSide;

  const _JacketSwipeDeck({
    required this.size,
    required this.scale,
    required this.child,
    required this.onSwipeCommit,
    required this.onDoubleTapSide,
  });

  @override
  State<_JacketSwipeDeck> createState() => _JacketSwipeDeckState();
}

class _JacketSwipeDeckState extends State<_JacketSwipeDeck>
    with SingleTickerProviderStateMixin {
  late final AnimationController _txCtrl =
      AnimationController.unbounded(vsync: this, value: 0);
  bool _dragging = false;
  int _pendingDir = 0;

  void _onDragEnd(DragEndDetails d) {
    _dragging = false;
    final dx = _txCtrl.value;
    final vx = d.primaryVelocity ?? 0;
    final thresh = (widget.size * 0.25).clamp(64.0, 120.0);
    final dir = (dx <= -thresh || vx < -460)
        ? 1
        : (dx >= thresh || vx > 460)
            ? -1
            : 0;
    if (dir != 0) {
      _pendingDir = dir;
      final outTarget = dir > 0 ? -widget.size * 1.45 : widget.size * 1.45;
      _txCtrl
          .animateWith(
              SpringSimulation(SonivaMotion.spatialFast, dx, outTarget, vx))
          .whenComplete(() {
        if (!mounted || _pendingDir == 0) return;
        final dCommit = _pendingDir;
        _pendingDir = 0;
        widget.onSwipeCommit(dCommit);
        // Phase 2: Incoming jacket flies in cleanly from opposite side!
        _txCtrl.value = dCommit > 0 ? widget.size * 0.65 : -widget.size * 0.65;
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
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    return MouseRegion(
      cursor: _dragging ? SystemMouseCursors.grabbing : SystemMouseCursors.grab,
      child: GestureDetector(
        onDoubleTapDown: (d) {
          final rel = d.localPosition.dx / widget.size;
          if (rel < 0.35) {
            widget.onDoubleTapSide(-1);
          } else if (rel > 0.65) {
            widget.onDoubleTapSide(1);
          }
        },
        onHorizontalDragStart: (_) {
          _dragging = true;
          _pendingDir = 0;
          _txCtrl.stop();
        },
        onHorizontalDragUpdate: (d) {
          _txCtrl.value += d.delta.dx;
        },
        onHorizontalDragEnd: _onDragEnd,
        onHorizontalDragCancel: () {
          _dragging = false;
          _txCtrl.animateWith(
              SpringSimulation(SonivaMotion.liquid, _txCtrl.value, 0, 0));
        },
        child: AnimatedBuilder(
          animation: _txCtrl,
          builder: (_, child) {
            final pose = computeJacketDragPose(_txCtrl.value, widget.size);
            final dragScale = _dragging ? 0.94 : 1.0;
            return Transform.translate(
              offset: Offset(pose.tx, 0),
              child: Transform.rotate(
                angle: pose.rotRad,
                child: Transform.scale(
                  scale: widget.scale * dragScale,
                  child: Opacity(opacity: pose.alpha, child: child),
                ),
              ),
            );
          },
          child: SizedBox(
            width: widget.size,
            height: widget.size,
            child: widget.child,
          ),
        ),
      ),
    );
  }
}
