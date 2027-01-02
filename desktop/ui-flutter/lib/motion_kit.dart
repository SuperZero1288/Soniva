import 'dart:math' as math;
import 'dart:ui' as ui;
import 'dart:ui';

import 'package:flutter/foundation.dart';
import 'package:flutter/material.dart';
import 'package:flutter/physics.dart';
import 'package:flutter/rendering.dart';
import 'package:flutter/scheduler.dart';

import 'models.dart';

/// Fixed sparse architectural dot-matrix grid:
/// - Background (`invertForeground == false`): mobile `NothingDotField` (`Blur.kt:990`) 60px pitch.
/// - PC-exclusive Foreground (`invertForeground == true`): 1:1 reproduction of `https://jp.nothing.tech/`
///   (`p-8` / 32px viewport inset, responsive `--cell-size` architectural grid, `radial-gradient(circle, white 1px, transparent 1.5px)`,
///   `opacity: 0.32`, `mix-blend-mode: difference`) rendered via ONE single repeated `ImageShader` GPU draw call -> locked 120+ FPS!
const double kNothingDotStep = 60.0;
const double kNothingDotRadius = 1.05;
const double kNothingFgPad = 32.0;
const double kNothingFgOpacity = 0.32;

/// Responsive architectural cell pitch matching `https://jp.nothing.tech/` `--cell-size` (unit-tested):
/// At 566px layout width (`innerW = 502px`) -> 4 columns -> `125.5px`; at 1280px (`innerW = 1216px`) -> 10 columns -> `121.6px`.
double computeNothingGridPitch(double innerW) {
  final w = math.max(64.0, innerW);
  final cols = (w / 120.0).round().clamp(4, 12);
  return w / cols;
}

/// Pure premultiplied RGBA radial dot tile (`R <= A, G <= A, B <= A` invariant for `ui.decodeImageFromPixels`, unit-tested).
Uint8List generateNothingDotTileRgba(int dim, {double coreR = 2.0, double fadeR = 3.2}) {
  final rgba = Uint8List(dim * dim * 4);
  final c = dim * 0.5;
  final span = math.max(0.25, fadeR - coreR);
  for (int y = 0; y < dim; y++) {
    final dy = (y + 0.5) - c;
    for (int x = 0; x < dim; x++) {
      final dx = (x + 0.5) - c;
      final dist = math.sqrt(dx * dx + dy * dy);
      if (dist >= fadeR) continue;
      final f = dist <= coreR ? 1.0 : (1.0 - (dist - coreR) / span).clamp(0.0, 1.0);
      final a = (f * 255.0).round().clamp(0, 255);
      final off = (y * dim + x) * 4;
      rgba[off] = a;
      rgba[off + 1] = a;
      rgba[off + 2] = a;
      rgba[off + 3] = a;
    }
  }
  return rgba;
}

/// Pure premultiplied RGBA subtle film micro-grain (`Blur.kt:1121`, unit-tested so TV static can never recur!).
Uint8List generateNothingGrainRgba(int dim) {
  final rgba = Uint8List(dim * dim * 4);
  int st = 0x4E544847;
  double nextUnit() {
    st = (st * 1664525 + 1013904223) & 0xFFFFFFFF;
    return (st / 0x7FFFFFFF) - 1.0;
  }

  for (int i = 0; i < dim * dim; i++) {
    final v = ((nextUnit() + nextUnit() + nextUnit()) * 0.57735).clamp(-1.4, 1.4);
    final off = i * 4;
    if (v >= 0) {
      // Premultiplied white grain: RGB == A (NEVER 255 when A < 255, or Skia source-over produces blinding static!)
      final a = (v * 0.036 * 255).round().clamp(0, 11);
      rgba[off] = a;
      rgba[off + 1] = a;
      rgba[off + 2] = a;
      rgba[off + 3] = a;
    } else {
      final a = (-v * 0.044 * 255).round().clamp(0, 14);
      rgba[off] = 0;
      rgba[off + 1] = 0;
      rgba[off + 2] = 0;
      rgba[off + 3] = a;
    }
  }
  return rgba;
}

/// Preview-box / bounded dot-field painter:
/// Both background and foreground modes share the EXACT same sparse `jp.nothing.tech` density & inset placement!
/// Foreground inverted mode uses a single `saveLayer(BlendMode.difference)` (never N per-dot stalls!).
void paintNothingDotField(
  Canvas canvas,
  Size size, {
  required bool dark,
  required double strength,
  bool invertForeground = false,
  double step = kNothingDotStep,
  double radius = kNothingDotRadius,
  Rect? bounds,
}) {
  final a = strength.clamp(0.0, 1.0);
  if (a <= 0.01) return;
  final rect = bounds ?? (Offset.zero & size);
  if (rect.width <= 1.0 || rect.height <= 1.0) return;

  final pad = math.min(rect.width, rect.height) * 0.08;
  final innerW = math.max(16.0, rect.width - pad * 2);
  final cols =
      math.max(3, (innerW / math.max(18.0, step * 1.9)).round()).clamp(3, 6);
  final pitch = innerW / cols;
  final r = math.max(0.65, radius);

  if (invertForeground) {
    canvas.saveLayer(
      rect,
      Paint()
        ..blendMode = BlendMode.difference
        ..color = Colors.white.withValues(alpha: (kNothingFgOpacity + 0.04) * a),
    );
    final p = Paint()
      ..isAntiAlias = true
      ..color = Colors.white;
    for (double y = rect.top + pad; y <= rect.bottom - pad + 0.5; y += pitch) {
      for (double x = rect.left + pad; x <= rect.right - pad + 0.5; x += pitch) {
        canvas.drawCircle(Offset(x, y), r, p);
      }
    }
    canvas.restore();
    return;
  }

  final paint = Paint()
    ..isAntiAlias = true
    ..color = (dark ? Colors.white : Colors.black)
        .withValues(alpha: (dark ? 0.30 : 0.24) * a);
  for (double y = rect.top + pad; y <= rect.bottom - pad + 0.5; y += pitch) {
    for (double x = rect.left + pad; x <= rect.right - pad + 0.5; x += pitch) {
      canvas.drawCircle(Offset(x, y), r, paint);
    }
  }
}

class NothingDotFieldOverlay extends StatefulWidget {
  final bool dark;
  final double strength;
  final bool invertForeground;

  const NothingDotFieldOverlay({
    super.key,
    required this.dark,
    required this.strength,
    this.invertForeground = false,
  });

  @override
  State<NothingDotFieldOverlay> createState() => _NothingDotFieldOverlayState();
}

class _NothingDotFieldOverlayState extends State<NothingDotFieldOverlay> {
  static ui.Image? _dotTile;
  static bool _building = false;
  static final List<VoidCallback> _waiters = [];

  @override
  void initState() {
    super.initState();
    if (_dotTile == null) _ensureTile();
  }

  void _onReady() {
    if (mounted) setState(() {});
  }

  @override
  void dispose() {
    _waiters.remove(_onReady);
    super.dispose();
  }

  static void _ensureTile() {
    if (_building) return;
    _building = true;
    // Single 256x256 2x tile -> `radial-gradient(circle, white 1px, transparent 1.5px)` shared by BOTH BG & FG!
    final bytes = generateNothingDotTileRgba(256, coreR: 2.0, fadeR: 3.1);
    ui.decodeImageFromPixels(bytes, 256, 256, ui.PixelFormat.rgba8888, (img) {
      _dotTile = img;
      _building = false;
      for (final cb in List<VoidCallback>.of(_waiters)) {
        cb();
      }
      _waiters.clear();
    });
  }

  @override
  Widget build(BuildContext context) {
    if (widget.strength <= 0.01) return const SizedBox.shrink();
    final tile = _dotTile;
    if (tile == null) {
      if (!_waiters.contains(_onReady)) _waiters.add(_onReady);
      _ensureTile();
      return const SizedBox.shrink();
    }
    return IgnorePointer(
      child: RepaintBoundary(
        child: CustomPaint(
          painter: _NothingDotTilePainter(
            tile: tile,
            dark: widget.dark,
            strength: widget.strength,
            invertForeground: widget.invertForeground,
          ),
          size: Size.infinite,
        ),
      ),
    );
  }
}

class _NothingDotTilePainter extends CustomPainter {
  final ui.Image tile;
  final bool dark;
  final double strength;
  final bool invertForeground;

  const _NothingDotTilePainter({
    required this.tile,
    required this.dark,
    required this.strength,
    required this.invertForeground,
  });

  @override
  void paint(Canvas canvas, Size size) {
    final a = strength.clamp(0.0, 1.0);
    if (a <= 0.01 || size.width <= 4 || size.height <= 4) return;

    // Exact 1-draw-call `https://jp.nothing.tech/` density & placement shared identically by BOTH BG & FG modes!
    final pad = math.min(kNothingFgPad, math.min(size.width, size.height) * 0.12);
    final innerW = math.max(64.0, size.width - pad * 2.0);
    final cell = computeNothingGridPitch(innerW);
    final sc = cell / tile.width;
    final tx = pad - cell * 0.5;
    final ty = pad - cell * 0.5;
    final matrix = Float64List.fromList([
      sc, 0, 0, 0,
      0, sc, 0, 0,
      0, 0, 1, 0,
      tx, ty, 0, 1,
    ]);
    final clipRect = Rect.fromLTRB(
      math.max(0.0, pad - 2.0),
      math.max(0.0, pad - 2.0),
      math.min(size.width, size.width - pad + 2.0),
      math.min(size.height, size.height - pad + 2.0),
    );

    final paint = Paint()
      ..shader = ImageShader(tile, TileMode.repeated, TileMode.repeated, matrix)
      ..filterQuality = FilterQuality.low;
    if (invertForeground) {
      paint
        ..blendMode = BlendMode.difference
        ..color = Colors.white.withValues(alpha: kNothingFgOpacity * a);
    } else {
      paint.color = Colors.white.withValues(alpha: (dark ? 0.30 : 0.24) * a);
      if (!dark) {
        paint.colorFilter = const ColorFilter.mode(Colors.black, BlendMode.srcIn);
      }
    }
    canvas.drawRect(clipRect, paint);
  }

  @override
  bool shouldRepaint(covariant _NothingDotTilePainter old) =>
      !identical(old.tile, tile) ||
      old.dark != dark ||
      (old.strength - strength).abs() > 0.005 ||
      old.invertForeground != invertForeground;
}

/// Deterministic 1:1 physical-pixel subtle micro-grain tile matching mobile `NothingAtmosphere.generateGrainPixels` (`Blur.kt:1121`).
class NothingGrainOverlay extends StatefulWidget {
  final double opacity;
  const NothingGrainOverlay({super.key, required this.opacity});

  @override
  State<NothingGrainOverlay> createState() => _NothingGrainOverlayState();
}

class _NothingGrainOverlayState extends State<NothingGrainOverlay> {
  static ui.Image? _sharedTile;
  static bool _building = false;
  static final List<VoidCallback> _waiters = [];

  @override
  void initState() {
    super.initState();
    if (_sharedTile == null) _ensureTile();
  }

  void _onTileReady() {
    if (mounted) setState(() {});
  }

  @override
  void dispose() {
    _waiters.remove(_onTileReady);
    super.dispose();
  }

  void _ensureTile() {
    _waiters.add(_onTileReady);
    if (_building) return;
    _building = true;
    const dim = 128;
    final rgba = generateNothingGrainRgba(dim);
    ui.decodeImageFromPixels(rgba, dim, dim, ui.PixelFormat.rgba8888, (img) {
      _sharedTile = img;
      _building = false;
      for (final cb in List<VoidCallback>.of(_waiters)) {
        cb();
      }
      _waiters.clear();
    });
  }

  @override
  Widget build(BuildContext context) {
    final tile = _sharedTile;
    if (tile == null || widget.opacity <= 0.01) return const SizedBox.shrink();
    return IgnorePointer(
      child: RepaintBoundary(
        child: CustomPaint(
          painter: _NothingGrainPainter(tile, widget.opacity.clamp(0.0, 1.0)),
          size: Size.infinite,
        ),
      ),
    );
  }
}

class _NothingGrainPainter extends CustomPainter {
  final ui.Image tile;
  final double opacity;
  const _NothingGrainPainter(this.tile, this.opacity);

  @override
  void paint(Canvas canvas, Size size) {
    final shader = ImageShader(
      tile,
      TileMode.repeated,
      TileMode.repeated,
      Float64List.fromList(const [
        1, 0, 0, 0,
        0, 1, 0, 0,
        0, 0, 1, 0,
        0, 0, 0, 1,
      ]),
    );
    canvas.drawRect(
      Offset.zero & size,
      Paint()
        ..shader = shader
        ..filterQuality = FilterQuality.none
        ..color = Colors.white.withValues(alpha: opacity),
    );
  }

  @override
  bool shouldRepaint(covariant _NothingGrainPainter old) =>
      !identical(old.tile, tile) || (old.opacity - opacity).abs() > 0.01;
}

const String kFontSans = 'Geist';
const String kFontMono = 'Geist Mono';

/// Hidden Subeana ("全て歌詞の所為です。") lyrics typography font — exact TTF family name.
const String kFontSubeana = 'GenZenGothic Kai';

const Color kAmberWarn = Color(0xFFFFC145);

/// Desktop-sharpened Material 3 Expressive motion curves & springs (snappier than mobile!).
class SonivaMotion {
  static SpringDescription _from(double stiffness, double dampingRatio) =>
      SpringDescription.withDampingRatio(
        mass: 1.0,
        stiffness: stiffness,
        ratio: dampingRatio,
      );

  /// Steep, decisive desktop entry curve (sharper acceleration & crisp settle than M3 mobile).
  static const Curve sharpEnter = Cubic(0.04, 0.94, 0.12, 1.0);
  static const Curve sharpExit = Cubic(0.40, 0.0, 1.0, 1.0);
  static const Duration tabTransitionDur = Duration(milliseconds: 250);
  static const Duration pageTransitionDur = Duration(milliseconds: 260);
  static const Duration subTabTransitionDur = Duration(milliseconds: 240);

  /// Silky Apple/mobile Player expand/collapse spring (calmer critically damped luxury bloom!).
  static final SpringDescription playerExpand = _from(200, 0.99);
  /// Luxurious Apple Music-style critically-damped Mix crossfade transition glide (720ms, zero bounce).
  static final SpringDescription mixMorph =
      SpringDescription.withDurationAndBounce(
    duration: const Duration(milliseconds: 720),
    bounce: 0.0,
  );
  /// Exact SwiftUI-matched Apple list disclosure springs (560ms open / 480ms close, zero bounce).
  static final SpringDescription appleExpand =
      SpringDescription.withDurationAndBounce(
    duration: const Duration(milliseconds: 560),
    bounce: 0.0,
  );
  static final SpringDescription appleCollapse =
      SpringDescription.withDurationAndBounce(
    duration: const Duration(milliseconds: 480),
    bounce: 0.0,
  );
  static final SpringDescription pauseShrink = _from(165, 0.94);
  static final SpringDescription spatialFast = _from(370, 0.96);
  static final SpringDescription spatialDefault = _from(235, 0.96);
  static final SpringDescription spatialSlow = _from(155, 0.96);
  static final SpringDescription effectsFast = _from(980, 1.0);
  static final SpringDescription effectsDefault = _from(420, 1.0);
  static final SpringDescription effectsSlow = _from(210, 1.0);
  static final SpringDescription liquid = _from(185, 0.95);
  static final SpringDescription liquidSoft = _from(140, 0.96);
  static final SpringDescription themeMorph = _from(190, 0.97);
}

/// Exact 50/50 split-phase non-overlapping transition math (unit-tested):
/// Exit occupies [0.0 .. 0.5] and Enter occupies [0.5 .. 1.0] with EXACT mirror curves,
/// so Forward and Back are 100% left-right symmetric with ZERO overlap on any frame!
const double kNonOverlapSplit = 0.50;

double splitPhaseProgress(double animValue, bool isIncoming) {
  final v = animValue.clamp(0.0, 1.0);
  if (isIncoming) {
    if (v >= 1.0) return 1.0;
    return ((v - kNonOverlapSplit) / (1.0 - kNonOverlapSplit)).clamp(0.0, 1.0);
  }
  if (v >= 1.0) return 1.0;
  return ((v - (1.0 - kNonOverlapSplit)) / kNonOverlapSplit).clamp(0.0, 1.0);
}

/// Pure single-frame pose for Soniva's unified gentle mountain transition (unit-tested):
/// - ONE continuous smooth cosine/sine curve spans the entire `t ∈ [0..1]` motion (no split exit/enter curves!):
///   * Velocity `ds/dt = (π/2)·sin(πt)` forms ONE gentle mountain peaking at `t = 0.5` with exact C1 continuity!
///   * Blur (`maxBlur·sin(πt)`) and Scale (`lerp(1, minScale, sin(πt))`) rise and fall as ONE smooth mountain!
///   * Opacity (`|cos(πt)|^1.15`) eases softly to 0.0 strictly at the mountain peak `t = 0.5` (ZERO overlap!).
/// - Forward (`forward == true`) and Back (`forward == false`) are 100% mathematically symmetric!
class SonivaTransitionPose {
  final bool showingOutgoing;
  final double tx;
  final double scale;
  final double blurSigma;
  final double opacity;

  const SonivaTransitionPose({
    required this.showingOutgoing,
    required this.tx,
    required this.scale,
    required this.blurSigma,
    required this.opacity,
  });
}

SonivaTransitionPose computeSonivaTransitionPose(
  double t,
  bool forward, {
  double slidePx = 220.0,
  double maxBlur = 8.5,
  double minScale = 0.94,
  bool blurEnabled = true,
}) {
  final tc = t.clamp(0.0, 1.0);
  if (tc <= 0.0) {
    return const SonivaTransitionPose(
      showingOutgoing: true,
      tx: 0.0,
      scale: 1.0,
      blurSigma: 0.0,
      opacity: 1.0,
    );
  }
  if (tc >= 1.0) {
    return const SonivaTransitionPose(
      showingOutgoing: false,
      tx: 0.0,
      scale: 1.0,
      blurSigma: 0.0,
      opacity: 1.0,
    );
  }
  final dir = forward ? 1.0 : -1.0;
  final theta = math.pi * tc;
  // Unified gentle mountain envelope: 0 -> 1 (at t=0.5) -> 0
  final mountain = math.sin(theta).clamp(0.0, 1.0);
  // Plush C2 zero-velocity & zero-acceleration floating bell (`sin³(πt)`) so shrinking floats softly!
  final softBell = mountain * mountain;
  final scaleBell = softBell * mountain;
  // Single continuous S-progression 0 -> 1 whose derivative is the same gentle mountain sin(πt)
  final s = 0.5 * (1.0 - math.cos(theta));
  final cosAbs = math.cos(theta).abs();
  // When motion blur is OFF, play a complete smooth C1 fade-out all the way to 0.0 (`cos²`) with zero blur!
  final opacity = (blurEnabled
          ? math.pow(cosAbs, 1.15).toDouble()
          : (cosAbs * cosAbs))
      .clamp(0.0, 1.0);
  final blurSigma = blurEnabled ? (maxBlur * softBell) : 0.0;
  final scale = lerpDouble(1.0, minScale, scaleBell)!;

  if (tc < kNonOverlapSplit) {
    return SonivaTransitionPose(
      showingOutgoing: true,
      tx: -dir * slidePx * (2.0 * s),
      scale: scale,
      blurSigma: blurSigma,
      opacity: opacity,
    );
  }
  return SonivaTransitionPose(
    showingOutgoing: false,
    tx: dir * slidePx * (2.0 * (1.0 - s)),
    scale: scale,
    blurSigma: blurSigma,
    opacity: opacity,
  );
}

/// Universal strictly non-overlapping symmetric blur+slide+scale switcher.
/// - Supports `keepAliveKeys` so heavy tabs (like Home with 60+ artworks) stay pre-laid-out
///   in GPU-idle `Offstage` + `TickerMode(enabled: false)` -> ZERO cold-build hitch on return!
/// - Wraps every screen in `RepaintBoundary` so blur frames transform a cached GPU layer smoothly!
class SonivaTransitionSwitcher extends StatefulWidget {
  final Object pageKey;
  final bool forward;
  final Widget child;
  final Duration duration;
  final double slidePx;
  final double maxBlur;
  final double minScale;
  final bool clip;
  final double edgeFadePx;
  final double activeEdgeFadePx;
  final Set<Object> keepAliveKeys;

  const SonivaTransitionSwitcher({
    super.key,
    required this.pageKey,
    required this.forward,
    required this.child,
    this.duration = const Duration(milliseconds: 580),
    this.slidePx = 220.0,
    this.maxBlur = 8.5,
    this.minScale = 0.94,
    this.clip = true,
    this.edgeFadePx = 0.0,
    this.activeEdgeFadePx = 0.0,
    this.keepAliveKeys = const {},
  });

  @override
  State<SonivaTransitionSwitcher> createState() =>
      _SonivaTransitionSwitcherState();
}

class _SonivaTransitionSwitcherState extends State<SonivaTransitionSwitcher>
    with SingleTickerProviderStateMixin {
  late final AnimationController _ctrl = AnimationController(
    vsync: this,
    duration: widget.duration,
    value: 1.0,
  );
  final Map<Object, Widget> _cached = {};
  late Object _currentKey = widget.pageKey;
  Object? _outgoingKey;
  bool _forward = true;
  // Flips AT MOST twice per transition (t=0 -> outgoing, t=0.5 -> incoming): ZERO per-frame widget rebuilds!
  final ValueNotifier<bool> _showingOutN = ValueNotifier<bool>(false);

  void _syncPhase() {
    final showOut = _outgoingKey != null &&
        _cached.containsKey(_outgoingKey) &&
        _ctrl.value < kNonOverlapSplit;
    if (_showingOutN.value != showOut) {
      _showingOutN.value = showOut;
    }
  }

  @override
  void initState() {
    super.initState();
    _cached[widget.pageKey] = widget.child;
    _forward = widget.forward;
    _ctrl.addListener(_syncPhase);
    _ctrl.addStatusListener((s) {
      if (s == AnimationStatus.completed) {
        final hadOut = _outgoingKey != null;
        _outgoingKey = null;
        _showingOutN.value = false;
        final stale = _cached.keys
            .where((k) => k != _currentKey && !widget.keepAliveKeys.contains(k))
            .toList(growable: false);
        for (final k in stale) {
          _cached.remove(k);
        }
        if ((hadOut || stale.isNotEmpty) && mounted) setState(() {});
      }
    });
  }

  @override
  void didUpdateWidget(covariant SonivaTransitionSwitcher oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (widget.duration != oldWidget.duration) {
      _ctrl.duration = widget.duration;
    }
    final nextKey = widget.pageKey;
    if (nextKey != _currentKey) {
      if (!_ctrl.isAnimating || _ctrl.value >= kNonOverlapSplit) {
        final prevOut = _outgoingKey;
        _outgoingKey = _currentKey;
        // CRITICAL: Never evict `nextKey` (e.g. rapid A -> B -> A while t >= 0.5) or `_outgoingKey`!
        if (prevOut != null &&
            prevOut != _outgoingKey &&
            prevOut != nextKey &&
            !widget.keepAliveKeys.contains(prevOut)) {
          _cached.remove(prevOut);
        }
      } else if (_outgoingKey == nextKey) {
        // Rapidly bounced back to the still-exiting page during the first half of the transition:
        // hand off cleanly to `nextKey` entering from the opposite half so `_outgoingKey != _currentKey`.
        _outgoingKey = _currentKey;
      }
      _currentKey = nextKey;
      _forward = widget.forward;
      _cached[nextKey] = widget.child;
      _ctrl.value = 0.0;
      _syncPhase();
      _ctrl.forward(from: 0.0);
    } else {
      _cached[nextKey] = widget.child;
    }
  }

  @override
  void dispose() {
    _ctrl.removeListener(_syncPhase);
    _showingOutN.dispose();
    _ctrl.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    // Guarantee `_currentKey` is ALWAYS present in `_cached` so a blank frame is impossible.
    _cached.putIfAbsent(_currentKey, () => widget.child);
    final bool blurEnabled = MotionBlurConfig.enabledOf(context);
    final bool canShowOut =
        _outgoingKey != null && _cached.containsKey(_outgoingKey);

    // Hoist LayoutBuilder OUTSIDE animation so transitions trigger ZERO per-frame layout passes
    // and ZERO per-frame Dart widget rebuilds (pure GPU TransformLayer + OpacityLayer updates!).
    return LayoutBuilder(
      builder: (_, box) {
        final fit = box.hasBoundedWidth && box.hasBoundedHeight
            ? StackFit.expand
            : StackFit.loose;
        return ValueListenableBuilder<bool>(
          valueListenable: _showingOutN,
          builder: (_, showingOut, _) {
            final Object visibleKey =
                (showingOut && canShowOut) ? _outgoingKey! : _currentKey;
            final children = <Widget>[];
            for (final entry in _cached.entries) {
              final isVis = entry.key == visibleKey;
              children.add(
                Offstage(
                  key: ValueKey('slot_${entry.key}'),
                  offstage: !isVis,
                  child: TickerMode(
                    enabled: isVis,
                    child: _SonivaTransitionPoseLayer(
                      animation: _ctrl,
                      active: isVis,
                      hasOutgoing: canShowOut,
                      forward: _forward,
                      slidePx: widget.slidePx,
                      maxBlur: widget.maxBlur,
                      minScale: widget.minScale,
                      blurEnabled: blurEnabled,
                      clip: widget.clip,
                      edgeFadePx: widget.edgeFadePx,
                      activeEdgeFadePx: widget.activeEdgeFadePx,
                      child: RepaintBoundary(
                        key: ValueKey(entry.key),
                        child: entry.value,
                      ),
                    ),
                  ),
                ),
              );
            }
            return Stack(fit: fit, children: children);
          },
        );
      },
    );
  }
}

/// Pure RenderObject GPU-composited pose driver for `SonivaTransitionSwitcher`:
/// Updates hardware `TransformLayer` + `OpacityLayer` (+ optional `ImageFilterLayer` / `ShaderMaskLayer`)
/// straight from `_ctrl` on VSync with ZERO per-frame Dart widget rebuilds and ZERO `performLayout`!
class _SonivaTransitionPoseLayer extends SingleChildRenderObjectWidget {
  final Animation<double> animation;
  final bool active;
  final bool hasOutgoing;
  final bool forward;
  final double slidePx;
  final double maxBlur;
  final double minScale;
  final bool blurEnabled;
  final bool clip;
  final double edgeFadePx;
  final double activeEdgeFadePx;

  const _SonivaTransitionPoseLayer({
    required this.animation,
    required this.active,
    required this.hasOutgoing,
    required this.forward,
    required this.slidePx,
    required this.maxBlur,
    required this.minScale,
    required this.blurEnabled,
    required this.clip,
    required this.edgeFadePx,
    required this.activeEdgeFadePx,
    super.child,
  });

  @override
  RenderObject createRenderObject(BuildContext context) =>
      _RenderSonivaTransitionPose(
        animation: animation,
        active: active,
        hasOutgoing: hasOutgoing,
        forward: forward,
        slidePx: slidePx,
        maxBlur: maxBlur,
        minScale: minScale,
        blurEnabled: blurEnabled,
        clip: clip,
        edgeFadePx: edgeFadePx,
        activeEdgeFadePx: activeEdgeFadePx,
      );

  @override
  void updateRenderObject(
      BuildContext context, covariant _RenderSonivaTransitionPose renderObject) {
    renderObject
      ..animation = animation
      ..active = active
      ..hasOutgoing = hasOutgoing
      ..forward = forward
      ..slidePx = slidePx
      ..maxBlur = maxBlur
      ..minScale = minScale
      ..blurEnabled = blurEnabled
      ..clip = clip
      ..edgeFadePx = edgeFadePx
      ..activeEdgeFadePx = activeEdgeFadePx;
  }
}

class _RenderSonivaTransitionPose extends RenderProxyBox {
  _RenderSonivaTransitionPose({
    required Animation<double> animation,
    required bool active,
    required bool hasOutgoing,
    required bool forward,
    required double slidePx,
    required double maxBlur,
    required double minScale,
    required bool blurEnabled,
    required bool clip,
    required double edgeFadePx,
    required double activeEdgeFadePx,
  })  : _animation = animation,
        _active = active,
        _hasOutgoing = hasOutgoing,
        _forward = forward,
        _slidePx = slidePx,
        _maxBlur = maxBlur,
        _minScale = minScale,
        _blurEnabled = blurEnabled,
        _clip = clip,
        _edgeFadePx = edgeFadePx,
        _activeEdgeFadePx = activeEdgeFadePx;

  Animation<double> _animation;
  bool _active;
  bool _hasOutgoing;
  bool _forward;
  double _slidePx;
  double _maxBlur;
  double _minScale;
  bool _blurEnabled;
  bool _clip;
  double _edgeFadePx;
  double _activeEdgeFadePx;
  bool _lastNeedsComp = false;

  final LayerHandle<ShaderMaskLayer> _maskHandle =
      LayerHandle<ShaderMaskLayer>();
  final LayerHandle<ClipRectLayer> _clipHandle = LayerHandle<ClipRectLayer>();
  final LayerHandle<TransformLayer> _transformHandle =
      LayerHandle<TransformLayer>();
  final LayerHandle<OpacityLayer> _opacityHandle = LayerHandle<OpacityLayer>();
  final LayerHandle<ImageFilterLayer> _filterHandle =
      LayerHandle<ImageFilterLayer>();

  void _onTick() {
    if (!_active || !_hasOutgoing) return;
    final nowComp = _needsCompNow;
    if (nowComp != _lastNeedsComp) {
      _lastNeedsComp = nowComp;
      markNeedsCompositingBitsUpdate();
    }
    markNeedsPaint();
  }

  bool get _animating => _active && _hasOutgoing && _animation.value < 0.999;

  bool get _needsCompNow =>
      _animating || (_active && _edgeFadePx > 0.5);

  @override
  bool get alwaysNeedsCompositing => _needsCompNow;

  @override
  void attach(PipelineOwner owner) {
    super.attach(owner);
    _lastNeedsComp = _needsCompNow;
    _animation.addListener(_onTick);
  }

  @override
  void detach() {
    _animation.removeListener(_onTick);
    super.detach();
  }

  @override
  void dispose() {
    _maskHandle.layer = null;
    _clipHandle.layer = null;
    _transformHandle.layer = null;
    _opacityHandle.layer = null;
    _filterHandle.layer = null;
    super.dispose();
  }

  set animation(Animation<double> v) {
    if (identical(_animation, v)) return;
    if (attached) _animation.removeListener(_onTick);
    _animation = v;
    if (attached) _animation.addListener(_onTick);
    _syncCompAndPaint();
  }

  set active(bool v) {
    if (_active == v) return;
    _active = v;
    _syncCompAndPaint();
  }

  set hasOutgoing(bool v) {
    if (_hasOutgoing == v) return;
    _hasOutgoing = v;
    _syncCompAndPaint();
  }

  set forward(bool v) {
    if (_forward == v) return;
    _forward = v;
    if (_animating) markNeedsPaint();
  }

  set slidePx(double v) {
    if ((_slidePx - v).abs() < 0.01) return;
    _slidePx = v;
    if (_animating) markNeedsPaint();
  }

  set maxBlur(double v) {
    if ((_maxBlur - v).abs() < 0.01) return;
    _maxBlur = v;
    if (_animating) markNeedsPaint();
  }

  set minScale(double v) {
    if ((_minScale - v).abs() < 0.001) return;
    _minScale = v;
    if (_animating) markNeedsPaint();
  }

  set blurEnabled(bool v) {
    if (_blurEnabled == v) return;
    _blurEnabled = v;
    if (_animating) markNeedsPaint();
  }

  set clip(bool v) {
    if (_clip == v) return;
    _clip = v;
    if (_animating) markNeedsPaint();
  }

  set edgeFadePx(double v) {
    if ((_edgeFadePx - v).abs() < 0.1) return;
    _edgeFadePx = v;
    _syncCompAndPaint();
  }

  set activeEdgeFadePx(double v) {
    if ((_activeEdgeFadePx - v).abs() < 0.1) return;
    _activeEdgeFadePx = v;
    if (_animating) markNeedsPaint();
  }

  void _syncCompAndPaint() {
    final nowComp = _needsCompNow;
    if (nowComp != _lastNeedsComp) {
      _lastNeedsComp = nowComp;
      markNeedsCompositingBitsUpdate();
    }
    markNeedsPaint();
  }

  SonivaTransitionPose? _currentPose() {
    if (!_animating) return null;
    return computeSonivaTransitionPose(
      _animation.value,
      _forward,
      slidePx: _slidePx,
      maxBlur: _maxBlur,
      minScale: _minScale,
      blurEnabled: _blurEnabled,
    );
  }

  @override
  bool hitTest(BoxHitTestResult result, {required Offset position}) {
    final pose = _currentPose();
    if (pose != null && pose.showingOutgoing) return false;
    return super.hitTest(result, position: position);
  }

  void _clearAnimLayers() {
    _clipHandle.layer = null;
    _transformHandle.layer = null;
    _opacityHandle.layer = null;
    _filterHandle.layer = null;
  }

  @override
  void paint(PaintingContext context, Offset offset) {
    final c = child;
    if (c == null) return;
    final pose = _currentPose();

    final double activeP = pose == null
        ? 0.0
        : (pose.tx.abs() / math.max(1.0, _slidePx * 0.25)).clamp(0.0, 1.0);
    final double fadePx = _edgeFadePx +
        (math.max(_edgeFadePx, _activeEdgeFadePx) - _edgeFadePx) * activeP;
    final bool useMask = fadePx > 0.5 && size.width > 4.0 && size.height > 4.0;

    void paintContent(PaintingContext ctx, Offset off) {
      if (pose == null) {
        _clearAnimLayers();
        ctx.paintChild(c, off);
        return;
      }
      if (pose.opacity <= 0.003) {
        _clearAnimLayers();
        return;
      }

      void paintTransformed(PaintingContext tCtx, Offset tOff) {
        final double sc = pose.scale;
        final double cx = size.width * 0.5;
        final double cy = size.height * 0.5;
        final m = Matrix4(
          sc, 0.0, 0.0, 0.0,
          0.0, sc, 0.0, 0.0,
          0.0, 0.0, 1.0, 0.0,
          pose.tx + cx * (1.0 - sc), cy * (1.0 - sc), 0.0, 1.0,
        );
        final int alpha = (pose.opacity * 255.0).round().clamp(0, 255);
        final double sigma = _blurEnabled
            ? quantizeBlurSigma(pose.blurSigma * 0.72, maxSigma: 6.0)
            : 0.0;

        void paintInner(PaintingContext innerCtx, Offset innerOff) {
          if (sigma > 0.0) {
            final fl = (_filterHandle.layer ?? ImageFilterLayer())
              ..imageFilter = buildSmoothBlurFilter(
                sigma,
                tileMode: TileMode.decal,
              )
              ..offset = innerOff;
            _filterHandle.layer = fl;
            innerCtx.pushLayer(
              fl,
              (fCtx, fOff) => fCtx.paintChild(c, fOff),
              Offset.zero,
            );
          } else {
            _filterHandle.layer = null;
            innerCtx.paintChild(c, innerOff);
          }
        }

        _transformHandle.layer = tCtx.pushTransform(
          needsCompositing,
          tOff,
          m,
          (opCtx, opOff) {
            if (alpha < 254) {
              _opacityHandle.layer = opCtx.pushOpacity(
                opOff,
                alpha,
                paintInner,
                oldLayer: _opacityHandle.layer,
              );
            } else {
              _opacityHandle.layer = null;
              paintInner(opCtx, opOff);
            }
          },
          oldLayer: _transformHandle.layer,
        );
      }

      if (_clip) {
        _clipHandle.layer = ctx.pushClipRect(
          needsCompositing,
          off,
          Offset.zero & size,
          paintTransformed,
          oldLayer: _clipHandle.layer,
        );
      } else {
        _clipHandle.layer = null;
        paintTransformed(ctx, off);
      }
    }

    if (!useMask) {
      _maskHandle.layer = null;
      paintContent(context, offset);
      return;
    }

    final bounds = Offset.zero & size;
    final sStop = (fadePx / math.max(1.0, size.width)).clamp(0.0, 0.35);
    final eStop = 1.0 - sStop;
    final shader = LinearGradient(
      begin: Alignment.centerLeft,
      end: Alignment.centerRight,
      stops: [0.0, sStop, eStop, 1.0],
      colors: const [
        Colors.transparent,
        Colors.white,
        Colors.white,
        Colors.transparent,
      ],
    ).createShader(bounds);
    final maskLayer = (_maskHandle.layer ?? ShaderMaskLayer())
      ..shader = shader
      ..maskRect = offset & size
      ..blendMode = BlendMode.dstIn;
    _maskHandle.layer = maskLayer;
    context.pushLayer(maskLayer, paintContent, offset);
  }
}

/// Legacy helpers kept for test/caller compatibility.
Widget buildSonivaTabTransition(Widget child, Animation<double> anim) =>
    buildSonivaPageTransition(child, anim, true);

Widget buildSonivaPageTransition(
    Widget child, Animation<double> anim, bool forward) {
  return AnimatedBuilder(
    animation: anim,
    builder: (_, c) {
      final isIncoming = anim.status != AnimationStatus.reverse;
      final t = splitPhaseProgress(anim.value, isIncoming);
      if (t <= 0.001) {
        return IgnorePointer(child: Opacity(opacity: 0.0, child: c));
      }
      final dir = forward ? 1.0 : -1.0;
      if (!isIncoming) {
        final u = SonivaMotion.sharpExit.transform(1.0 - t);
        return IgnorePointer(
          child: Opacity(
            opacity: (1.0 - u).clamp(0.0, 1.0),
            child: Transform.translate(
              offset: Offset(-dir * 150.0 * u, 0),
              child: Transform.scale(scale: lerpDouble(1.0, 0.94, u)!, child: c),
            ),
          ),
        );
      }
      final u = SonivaMotion.sharpEnter.transform(t);
      return Opacity(
        opacity: u.clamp(0.0, 1.0),
        child: Transform.translate(
          offset: Offset(dir * 150.0 * (1.0 - u), 0),
          child: Transform.scale(scale: lerpDouble(0.94, 1.0, u)!, child: c),
        ),
      );
    },
    child: child,
  );
}

/// Global desktop scroll behavior enabling mouse click-drag inertial scrolling across every list & shelf.
class SonivaScrollBehavior extends MaterialScrollBehavior {
  const SonivaScrollBehavior();

  @override
  Set<PointerDeviceKind> get dragDevices => const {
        PointerDeviceKind.touch,
        PointerDeviceKind.mouse,
        PointerDeviceKind.trackpad,
        PointerDeviceKind.stylus,
      };

  @override
  ScrollPhysics getScrollPhysics(BuildContext context) =>
      const BouncingScrollPhysics(parent: AlwaysScrollableScrollPhysics());
}

/// Lightweight zero-allocation critically-damped velocity-predictive filter (unit-tested):
/// Estimates incoming target velocity from coarse/jittery OS events (resize, wheel, playhead, volume),
/// leads slightly ahead by `leadSec` (clamped safely), and glides C1-smoothly across every VSync frame!
class PredictiveFilter {
  double value;
  double velocity = 0.0;
  double target;
  double _estTargetVel = 0.0;
  int _lastUpdateUs = 0;
  final double omega;
  final double leadSec;
  final double maxLeadDelta;
  final double posEps;
  final double velEps;

  PredictiveFilter(
    double initial, {
    this.omega = 26.0,
    this.leadSec = 0.012,
    this.maxLeadDelta = 36.0,
    this.posEps = 0.15,
    this.velEps = 1.0,
  })  : value = initial,
        target = initial;

  /// Snap immediately without animation (initial layout, track jump, or reset).
  void snap(double v) {
    value = v;
    target = v;
    velocity = 0.0;
    _estTargetVel = 0.0;
    _lastUpdateUs = 0;
  }

  /// Feeds a new discrete measurement with timestamp `nowUs` (microseconds).
  /// Returns `true` if the filter needs ticking to glide smoothly to the predicted target.
  bool setTarget(double nextTarget, int nowUs) {
    final delta = nextTarget - target;
    if (_lastUpdateUs > 0 && nowUs > _lastUpdateUs) {
      final dt = ((nowUs - _lastUpdateUs) / 1e6).clamp(0.004, 0.25);
      final rawVel = delta / dt;
      // Exponentially smooth target velocity; zero out if direction reversed cleanly
      if (delta.abs() > 1e-6) {
        final sameDir = (_estTargetVel * rawVel) >= 0;
        _estTargetVel = sameDir ? (_estTargetVel * 0.45 + rawVel * 0.55) : rawVel * 0.35;
      } else {
        _estTargetVel *= 0.5;
      }
    } else {
      _estTargetVel = 0.0;
    }
    _lastUpdateUs = nowUs;
    target = nextTarget;
    return !isSettled;
  }

  bool get isSettled =>
      (value - target).abs() <= posEps &&
      velocity.abs() <= velEps &&
      _estTargetVel.abs() <= velEps * 2.0;

  /// Advances analytically by `dtSec` seconds. Returns `true` while still moving.
  bool step(double dtSec, {double? clampMin, double? clampMax}) {
    final dt = dtSec.clamp(0.001, 0.032);
    // Decay estimated velocity quickly once input pauses so we NEVER overshoot at rest!
    _estTargetVel *= math.exp(-24.0 * dt);
    if (_estTargetVel.abs() < velEps * 0.5) _estTargetVel = 0.0;

    final lead = (_estTargetVel * leadSec).clamp(-maxLeadDelta, maxLeadDelta);
    double aim = target + lead;
    if (clampMin != null && aim < clampMin) aim = clampMin;
    if (clampMax != null && aim > clampMax) aim = clampMax;

    final x = value - aim;
    final expTerm = math.exp(-omega * dt);
    final c2 = velocity + omega * x;
    final nextX = (x + c2 * dt) * expTerm;
    velocity = (velocity - c2 * omega * dt) * expTerm;
    value = aim + nextX;

    if (clampMin != null && value < clampMin) value = clampMin;
    if (clampMax != null && value > clampMax) value = clampMax;

    if ((value - target).abs() <= posEps &&
        velocity.abs() <= velEps &&
        _estTargetVel.abs() <= velEps) {
      value = target;
      velocity = 0.0;
      _estTargetVel = 0.0;
      return false;
    }
    return true;
  }
}

/// Custom `ScrollController` whose `ScrollPosition` hooks directly into `pointerScroll(delta)`
/// so mouse wheel ticks feed a 120-240Hz predictive exponential momentum ticker with ZERO Scrollable conflict!
class SmoothScrollController extends ScrollController {
  SmoothScrollController({super.initialScrollOffset, super.keepScrollOffset});

  @override
  ScrollPosition createScrollPosition(
    ScrollPhysics physics,
    ScrollContext context,
    ScrollPosition? oldPosition,
  ) {
    return _SmoothScrollPosition(
      physics: physics,
      context: context,
      initialPixels: initialScrollOffset,
      keepScrollOffset: keepScrollOffset,
      oldPosition: oldPosition,
    );
  }
}

class _SmoothScrollPosition extends ScrollPositionWithSingleContext {
  _SmoothScrollPosition({
    required super.physics,
    required super.context,
    super.initialPixels,
    super.keepScrollOffset,
    super.oldPosition,
  });

  static const double _omega = 16.0;
  Ticker? _ticker;
  double _target = 0.0;
  double _velocity = 0.0;
  bool _animating = false;
  Duration _lastTick = Duration.zero;
  int _lastWheelMs = 0;
  double _wheelLeadBoost = 1.0;

  void _stopWheel() {
    _animating = false;
    _velocity = 0.0;
    _wheelLeadBoost = 1.0;
    _ticker?.stop();
  }

  @override
  void beginActivity(ScrollActivity? newActivity) {
    // Yield immediately whenever user grabs drag-scroll or triggers programmatic animateTo.
    if (_animating && newActivity != null && newActivity is! IdleScrollActivity) {
      _stopWheel();
    }
    super.beginActivity(newActivity);
  }

  @override
  void pointerScroll(double delta) {
    if (delta.abs() < 0.01 || !hasPixels) return;
    final nowMs = DateTime.now().millisecondsSinceEpoch;
    final dtWheel = _lastWheelMs > 0 ? (nowMs - _lastWheelMs) : 999;
    _lastWheelMs = nowMs;

    // Velocity-predictive wheel acceleration: consecutive same-direction ticks glide naturally like macOS!
    final cur = pixels;
    final rem = _target - cur;
    final reversing =
        _animating && ((rem > 1.0 && delta < 0) || (rem < -1.0 && delta > 0));
    if (reversing) {
      _target = cur;
      _velocity *= 0.20;
      _wheelLeadBoost = 1.0;
    } else if (_animating && dtWheel < 140) {
      _wheelLeadBoost = (_wheelLeadBoost + 0.14).clamp(1.0, 1.55);
    } else {
      _wheelLeadBoost = 1.0;
    }
    final scaled = delta * 1.18 * _wheelLeadBoost;
    if (!_animating) {
      _target = cur;
      _velocity = 0.0;
    }
    _target = (_target + scaled).clamp(minScrollExtent, maxScrollExtent);
    if ((_target - cur).abs() < 0.15 && _velocity.abs() < 1.0) return;
    if (!_animating) {
      _animating = true;
      _lastTick = Duration.zero;
      _ticker ??= context.vsync.createTicker(_onTick);
      if (!_ticker!.isActive) _ticker!.start();
    }
  }

  void _onTick(Duration elapsed) {
    if (!_animating || !hasPixels) {
      _stopWheel();
      return;
    }
    final dt = _lastTick == Duration.zero
        ? (1.0 / 90.0)
        : ((elapsed - _lastTick).inMicroseconds / 1e6).clamp(0.001, 0.032);
    _lastTick = elapsed;

    _target = _target.clamp(minScrollExtent, maxScrollExtent);
    final cur = pixels;
    final x = cur - _target;
    if (x.abs() < 0.2 && _velocity.abs() < 4.0) {
      if (cur != _target) setPixels(_target);
      _stopWheel();
      return;
    }
    // Exact analytical critically-damped 2nd-order spring (C1 velocity continuity: zero wheel-notch hitch!).
    final expTerm = math.exp(-_omega * dt);
    final c2 = _velocity + _omega * x;
    final nextX = (x + c2 * dt) * expTerm;
    _velocity = (_velocity - c2 * _omega * dt) * expTerm;
    final next = (_target + nextX).clamp(minScrollExtent, maxScrollExtent);
    if ((next == minScrollExtent && _target <= minScrollExtent) ||
        (next == maxScrollExtent && _target >= maxScrollExtent)) {
      _velocity = 0.0;
    }
    setPixels(next);
  }

  @override
  void dispose() {
    _ticker?.dispose();
    _ticker = null;
    super.dispose();
  }
}

/// Silky 120-240 Hz mouse-wheel momentum wrapper with ZERO per-frame rebuilds + GPU edge fade masks!
class SmoothDesktopScroll extends StatefulWidget {
  final Widget child;
  final Axis axis;
  final EdgeInsetsGeometry? padding;
  final Color? fadeSurface;
  final double fadeStart;
  final double fadeEnd;
  final ScrollController? controller;

  const SmoothDesktopScroll({
    super.key,
    required this.child,
    this.axis = Axis.vertical,
    this.padding,
    this.fadeSurface,
    this.fadeStart = 22,
    this.fadeEnd = 48,
    this.controller,
  });

  @override
  State<SmoothDesktopScroll> createState() => _SmoothDesktopScrollState();
}

class _SmoothDesktopScrollState extends State<SmoothDesktopScroll> {
  late final ScrollController _ctrl =
      widget.controller ?? SmoothScrollController();
  late final ValueNotifier<(double, double)> _edgeAlpha = ValueNotifier(
    (0.0, widget.axis == Axis.vertical && widget.fadeEnd > 0 ? 1.0 : 0.0),
  );

  @override
  void initState() {
    super.initState();
    _ctrl.addListener(_syncFadeFlags);
    WidgetsBinding.instance.addPostFrameCallback((_) => _syncFadeFlags());
  }

  void _syncFadeFlags() {
    if (!mounted || !_ctrl.hasClients || widget.fadeSurface == null) return;
    final pos = _ctrl.position;
    final s = widget.fadeStart > 0 ? (pos.pixels / 28.0).clamp(0.0, 1.0) : 0.0;
    final e = widget.fadeEnd > 0
        ? ((pos.maxScrollExtent - pos.pixels) / 28.0).clamp(0.0, 1.0)
        : 0.0;
    final prev = _edgeAlpha.value;
    if ((s - prev.$1).abs() > 0.015 || (e - prev.$2).abs() > 0.015) {
      _edgeAlpha.value = (s, e);
    }
  }

  @override
  void dispose() {
    _ctrl.removeListener(_syncFadeFlags);
    _edgeAlpha.dispose();
    if (widget.controller == null) _ctrl.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    Widget view = SingleChildScrollView(
      controller: _ctrl,
      scrollDirection: widget.axis,
      padding: widget.padding,
      physics: const BouncingScrollPhysics(
        parent: AlwaysScrollableScrollPhysics(),
      ),
      child: widget.child,
    );

    if (widget.axis == Axis.vertical) {
      view = SizedBox.expand(child: view);
    }

    if (widget.fadeSurface != null) {
      // Zero-saveLayer-when-idle conditional alpha mask: keeps the RenderObject tree 100% invariant
      // (zero child State remount!) while completely skipping offscreen `saveLayer` when edges are opaque!
      view = NotificationListener<ScrollMetricsNotification>(
        onNotification: (_) {
          _syncFadeFlags();
          return false;
        },
        child: ValueListenableBuilder<(double, double)>(
          valueListenable: _edgeAlpha,
          child: view,
          builder: (_, pair, child) => _ConditionalEdgeFade(
            axis: widget.axis,
            fadeStartPx: widget.fadeStart,
            fadeEndPx: widget.fadeEnd,
            startAlpha: pair.$1,
            endAlpha: pair.$2,
            child: child,
          ),
        ),
      );
    }
    return view;
  }
}

/// Quantizes animated blur sigma to clean discrete steps (`step = 0.5`) so Skia does NOT recompile
/// or churn Gaussian kernel caches on every fractional micro-step during 60–144Hz animations (unit-tested).
double quantizeBlurSigma(
  double sigma, {
  double step = 0.5,
  double maxSigma = 24.0,
}) {
  if (!sigma.isFinite || sigma <= 0.20) return 0.0;
  final clamped = sigma.clamp(0.0, maxSigma);
  final q = (clamped / step).round() * step;
  return q <= 0.20 ? 0.0 : q.clamp(0.0, maxSigma);
}

/// App-wide toggle for transition & disclosure motion blur (placed directly below Material Blur in Settings).
/// - ON (default): Smooth GPU-composited quantized motion blur during UI animations.
/// - OFF: Zero motion blur (`blurSigma == 0.0`); every animation plays its fade-out cleanly to `0.0`!
class MotionBlurConfig extends InheritedWidget {
  final bool enabled;

  const MotionBlurConfig({
    super.key,
    required this.enabled,
    required super.child,
  });

  static bool enabledOf(BuildContext context) =>
      context.dependOnInheritedWidgetOfExactType<MotionBlurConfig>()?.enabled ??
      true;

  @override
  bool updateShouldNotify(covariant MotionBlurConfig oldWidget) =>
      oldWidget.enabled != enabled;
}

/// Hardware GPU-composited Opacity + optional quantized Motion Blur (`OpacityLayer` + `ImageFilterLayer`):
/// - Keeps descendant `RepaintBoundary` textures 100% GPU-cached across animation frames (ZERO CPU flatten/repaint!).
/// - Automatically honors `MotionBlurConfig.enabledOf(context)` (when OFF: pure zero-blur GPU `OpacityLayer`!).
/// - When idle (`opacity >= 0.995 && effSigma == 0.0`): drops all compositing layers for zero idle overhead!
class MotionBlurOpacity extends SingleChildRenderObjectWidget {
  final double opacity;
  final double blurSigma;

  const MotionBlurOpacity({
    super.key,
    required this.opacity,
    required this.blurSigma,
    super.child,
  });

  @override
  RenderObject createRenderObject(BuildContext context) =>
      _RenderMotionBlurOpacity(
        opacity: opacity,
        blurSigma: MotionBlurConfig.enabledOf(context) ? blurSigma : 0.0,
      );

  @override
  void updateRenderObject(BuildContext context, RenderObject renderObject) {
    final effSigma = MotionBlurConfig.enabledOf(context) ? blurSigma : 0.0;
    (renderObject as _RenderMotionBlurOpacity)
      ..opacity = opacity
      ..blurSigma = effSigma;
  }
}

class _RenderMotionBlurOpacity extends RenderProxyBox {
  _RenderMotionBlurOpacity({
    required double opacity,
    required double blurSigma,
  })  : _opacity = opacity.clamp(0.0, 1.0),
        _blurSigma = quantizeBlurSigma(blurSigma, maxSigma: 10.0);

  double _opacity;
  double _blurSigma;
  ImageFilter? _cachedFilter;
  double _cachedFilterSigma = -1.0;
  final LayerHandle<OpacityLayer> _opacityHandle = LayerHandle<OpacityLayer>();
  final LayerHandle<ImageFilterLayer> _filterHandle =
      LayerHandle<ImageFilterLayer>();

  bool get _needsFade => _opacity < 0.995;
  bool get _needsBlur => _blurSigma > 0.0;

  set opacity(double v) {
    final c = v.clamp(0.0, 1.0);
    if ((_opacity - c).abs() < 0.002) return;
    final wasComp = alwaysNeedsCompositing;
    _opacity = c;
    if (wasComp != alwaysNeedsCompositing) markNeedsCompositingBitsUpdate();
    markNeedsPaint();
  }

  set blurSigma(double v) {
    final q = quantizeBlurSigma(v, maxSigma: 10.0);
    if ((_blurSigma - q).abs() < 0.01) return;
    final wasComp = alwaysNeedsCompositing;
    _blurSigma = q;
    if (wasComp != alwaysNeedsCompositing) markNeedsCompositingBitsUpdate();
    markNeedsPaint();
  }

  @override
  bool get alwaysNeedsCompositing => _needsFade || _needsBlur;

  @override
  void dispose() {
    _opacityHandle.layer = null;
    _filterHandle.layer = null;
    super.dispose();
  }

  @override
  void paint(PaintingContext context, Offset offset) {
    final c = child;
    if (c == null) return;
    if (_opacity <= 0.003) {
      _opacityHandle.layer = null;
      _filterHandle.layer = null;
      return;
    }
    if (!_needsFade && !_needsBlur) {
      _opacityHandle.layer = null;
      _filterHandle.layer = null;
      context.paintChild(c, offset);
      return;
    }

    if (!_needsBlur) {
      _filterHandle.layer = null;
      final alpha = (_opacity * 255.0).round().clamp(0, 255);
      _opacityHandle.layer = context.pushOpacity(
        offset,
        alpha,
        super.paint,
        oldLayer: _opacityHandle.layer,
      );
      return;
    }

    if (_cachedFilter == null || (_cachedFilterSigma - _blurSigma).abs() > 0.01) {
      _cachedFilterSigma = _blurSigma;
      _cachedFilter = ImageFilter.blur(
        sigmaX: _blurSigma,
        sigmaY: _blurSigma,
        tileMode: TileMode.decal,
      );
    }
    final filterLayer = (_filterHandle.layer ?? ImageFilterLayer())
      ..imageFilter = _cachedFilter
      ..offset = offset;
    _filterHandle.layer = filterLayer;

    if (!_needsFade) {
      _opacityHandle.layer = null;
      context.pushLayer(filterLayer, (ctx, off) => ctx.paintChild(c, off), Offset.zero);
      return;
    }

    final alpha = (_opacity * 255.0).round().clamp(0, 255);
    _opacityHandle.layer = context.pushOpacity(
      Offset.zero,
      alpha,
      (ctx, _) => ctx.pushLayer(
        filterLayer,
        (innerCtx, innerOff) => innerCtx.paintChild(c, innerOff),
        Offset.zero,
      ),
      oldLayer: _opacityHandle.layer,
    );
  }
}

/// Tree-invariant `dstIn` edge-fade mask that skips offscreen `ShaderMaskLayer` completely
/// whenever both edges are opaque (`startAlpha <= 0.005 && endAlpha <= 0.005`), eliminating
/// redundant full-screen `saveLayer`s on non-scrolling or resting views!
class _ConditionalEdgeFade extends SingleChildRenderObjectWidget {
  final Axis axis;
  final double fadeStartPx;
  final double fadeEndPx;
  final double startAlpha;
  final double endAlpha;

  const _ConditionalEdgeFade({
    required this.axis,
    required this.fadeStartPx,
    required this.fadeEndPx,
    required this.startAlpha,
    required this.endAlpha,
    super.child,
  });

  @override
  RenderObject createRenderObject(BuildContext context) =>
      _RenderConditionalEdgeFade(
        axis: axis,
        fadeStartPx: fadeStartPx,
        fadeEndPx: fadeEndPx,
        startAlpha: startAlpha,
        endAlpha: endAlpha,
      );

  @override
  void updateRenderObject(
      BuildContext context, covariant _RenderConditionalEdgeFade renderObject) {
    renderObject
      ..axis = axis
      ..fadeStartPx = fadeStartPx
      ..fadeEndPx = fadeEndPx
      ..startAlpha = startAlpha
      ..endAlpha = endAlpha;
  }
}

class _RenderConditionalEdgeFade extends RenderProxyBox {
  _RenderConditionalEdgeFade({
    required Axis axis,
    required double fadeStartPx,
    required double fadeEndPx,
    required double startAlpha,
    required double endAlpha,
  })  : _axis = axis,
        _fadeStartPx = fadeStartPx,
        _fadeEndPx = fadeEndPx,
        _startAlpha = startAlpha,
        _endAlpha = endAlpha;

  Axis _axis;
  double _fadeStartPx;
  double _fadeEndPx;
  double _startAlpha;
  double _endAlpha;

  bool get _active =>
      (_startAlpha > 0.005 && _fadeStartPx > 0.5) ||
      (_endAlpha > 0.005 && _fadeEndPx > 0.5);

  set axis(Axis v) {
    if (_axis == v) return;
    _axis = v;
    markNeedsPaint();
  }

  set fadeStartPx(double v) {
    if ((_fadeStartPx - v).abs() < 0.25) return;
    _fadeStartPx = v;
    markNeedsPaint();
  }

  set fadeEndPx(double v) {
    if ((_fadeEndPx - v).abs() < 0.25) return;
    _fadeEndPx = v;
    markNeedsPaint();
  }

  set startAlpha(double v) {
    if ((_startAlpha - v).abs() < 0.01) return;
    final was = _active;
    _startAlpha = v;
    if (was != _active) {
      markNeedsCompositingBitsUpdate();
    }
    markNeedsPaint();
  }

  set endAlpha(double v) {
    if ((_endAlpha - v).abs() < 0.01) return;
    final was = _active;
    _endAlpha = v;
    if (was != _active) {
      markNeedsCompositingBitsUpdate();
    }
    markNeedsPaint();
  }

  @override
  bool get alwaysNeedsCompositing => _active;

  @override
  void paint(PaintingContext context, Offset offset) {
    final c = child;
    if (c == null) return;
    if (!_active || size.width <= 4.0 || size.height <= 4.0) {
      layer = null;
      context.paintChild(c, offset);
      return;
    }
    final bounds = Offset.zero & size;
    final extent = _axis == Axis.vertical ? bounds.height : bounds.width;
    final safeExt = math.max(1.0, extent);
    final sStop = (_fadeStartPx / safeExt).clamp(0.0, 0.35);
    final eStop = 1.0 - (_fadeEndPx / safeExt).clamp(0.0, 0.35);
    final startCol =
        Colors.white.withValues(alpha: (1.0 - _startAlpha).clamp(0.0, 1.0));
    final endCol =
        Colors.white.withValues(alpha: (1.0 - _endAlpha).clamp(0.0, 1.0));
    final shader = LinearGradient(
      begin: _axis == Axis.vertical ? Alignment.topCenter : Alignment.centerLeft,
      end: _axis == Axis.vertical
          ? Alignment.bottomCenter
          : Alignment.centerRight,
      stops: [0.0, sStop, eStop, 1.0],
      colors: [startCol, Colors.white, Colors.white, endCol],
    ).createShader(bounds);

    layer ??= ShaderMaskLayer();
    final maskLayer = layer! as ShaderMaskLayer
      ..shader = shader
      ..maskRect = offset & size
      ..blendMode = BlendMode.dstIn;
    context.pushLayer(maskLayer, super.paint, offset);
  }
}

/// Mobile Soniva's `Press.attach` liquid squish + jelly spring back on release!
class SpringPress extends StatefulWidget {
  final Widget child;
  final VoidCallback? onTap;
  final VoidCallback? onLongPress;
  final double scaleTo;
  final ValueChanged<bool>? onPressedChanged;

  const SpringPress({
    super.key,
    required this.child,
    this.onTap,
    this.onLongPress,
    this.scaleTo = 0.93,
    this.onPressedChanged,
  });

  @override
  State<SpringPress> createState() => _SpringPressState();
}

class _SpringPressState extends State<SpringPress>
    with SingleTickerProviderStateMixin {
  late final AnimationController _ctrl = AnimationController.unbounded(
    vsync: this,
    value: 1.0,
  );

  void _springTo(double target, SpringDescription desc) {
    _ctrl.animateWith(SpringSimulation(desc, _ctrl.value, target, _ctrl.velocity));
  }

  @override
  void dispose() {
    _ctrl.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    return MouseRegion(
      cursor: widget.onTap != null ? SystemMouseCursors.click : MouseCursor.defer,
      child: GestureDetector(
        behavior: HitTestBehavior.opaque,
        onTapDown: (_) {
          widget.onPressedChanged?.call(true);
          _springTo(widget.scaleTo, SonivaMotion.effectsFast);
        },
        onTapUp: (_) {
          widget.onPressedChanged?.call(false);
          _springTo(1.0, SonivaMotion.liquid);
        },
        onTapCancel: () {
          widget.onPressedChanged?.call(false);
          _springTo(1.0, SonivaMotion.liquid);
        },
        onTap: widget.onTap,
        onLongPress: widget.onLongPress,
        child: AnimatedBuilder(
          animation: _ctrl,
          builder: (_, child) => Transform.scale(scale: _ctrl.value, child: child),
          child: widget.child,
        ),
      ),
    );
  }
}

/// Exact mobile `Blur.kt` 1.35x saturation boost matrix interpolated smoothly from identity (`t=0`) to 1.35x (`t=1`).
List<double> _lerpFrostSatMatrix(double t) {
  final tc = t.clamp(0.0, 1.0);
  final s = 1.0 + 0.35 * tc;
  final inv = 1.0 - s;
  final r = 0.213 * inv;
  final g = 0.715 * inv;
  final b = 0.072 * inv;
  return [
    r + s, g, b, 0, 0,
    r, g + s, b, 0, 0,
    r, g, b + s, 0, 0,
    0, 0, 0, 1, 0,
  ];
}

/// Computes cascaded Gaussian blur pass parameters where EVERY pass stays strictly `<= 9.5`
/// (below Skia's coarse 8x/16x mipmap downsample threshold so Solid NEVER turns into pixel blocks!, unit-tested).
({int passes, double passX, double passY}) computeSmoothBlurPasses(
  double sigmaX,
  double sigmaY, {
  double maxPassSigma = 9.5,
  int maxPasses = 5,
}) {
  final sx = sigmaX.clamp(0.0, 64.0);
  final sy = sigmaY.clamp(0.0, 64.0);
  final peak = math.max(sx, sy);
  if (peak <= 0.05) return (passes: 0, passX: 0.0, passY: 0.0);
  // N cascaded Gaussians of sigma p equal one Gaussian of sigma p * sqrt(N) -> N = ceil((peak / maxPass)^2)
  final needed = ((peak / maxPassSigma) * (peak / maxPassSigma)).ceil();
  final n = needed.clamp(1, maxPasses);
  final invRoot = 1.0 / math.sqrt(n);
  return (
    passes: n,
    passX: (sx * invRoot).clamp(0.0, maxPassSigma),
    passY: (sy * invRoot).clamp(0.0, maxPassSigma),
  );
}

/// Builds a smooth, zero-block anisotropic Gaussian `ImageFilter` cascading low-sigma passes (`<= 9.5` each).
ImageFilter buildSmoothAnisotropicBlur(
  double sigmaX,
  double sigmaY, {
  bool boostSaturation = false,
}) {
  final plan = computeSmoothBlurPasses(sigmaX, sigmaY);
  if (plan.passes == 0) {
    return ImageFilter.blur(sigmaX: 0.0, sigmaY: 0.0, tileMode: TileMode.clamp);
  }
  ImageFilter chain = ImageFilter.blur(
    sigmaX: plan.passX,
    sigmaY: plan.passY,
    tileMode: TileMode.clamp,
  );
  if (boostSaturation) {
    chain = ImageFilter.compose(
      outer: const ColorFilter.matrix(<double>[
        1.18, -0.09, -0.09, 0, 0,
        -0.09, 1.18, -0.09, 0, 0,
        -0.09, -0.09, 1.18, 0, 0,
        0, 0, 0, 1, 0,
      ]),
      inner: chain,
    );
  }
  for (int i = 1; i < plan.passes; i++) {
    chain = ImageFilter.compose(
      outer: ImageFilter.blur(
        sigmaX: plan.passX,
        sigmaY: plan.passY,
        tileMode: TileMode.clamp,
      ),
      inner: chain,
    );
  }
  return chain;
}

final ImageFilter _kIdentityBlurFilter =
    ImageFilter.blur(sigmaX: 0.0, sigmaY: 0.0);
final Map<int, ImageFilter> _smoothBlurFilterCache = {};

/// Builds a fast, zero-mosaic Gaussian `ImageFilter` (cached by quantized parameters -> zero per-frame allocs!):
/// - Quantizes `sigma` to `0.5px` steps so animated blurs never thrash Skia's kernel cache!
/// - For `sigma <= 10.5` (strictly below Skia's coarse 8x/16x mipmap pixel-block threshold):
///   uses a SINGLE fast blur pass (halving GPU/CPU blur passes!).
/// - For `sigma > 10.5`: cascades 2 smooth low-sigma passes (`<= 9.5` each) -> creamy frost, ZERO blocks!
ImageFilter buildSmoothBlurFilter(
  double sigma, {
  bool boostSaturation = false,
  double saturationMix = 1.0,
  TileMode tileMode = TileMode.clamp,
}) {
  final qSigma = quantizeBlurSigma(sigma, step: 0.5, maxSigma: 48.0);
  if (qSigma <= 0.0) {
    return tileMode == TileMode.clamp
        ? _kIdentityBlurFilter
        : ImageFilter.blur(sigmaX: 0.0, sigmaY: 0.0, tileMode: tileMode);
  }
  final satStep = boostSaturation
      ? (saturationMix.clamp(0.0, 1.0) * 20.0).round()
      : 0;
  final cacheKey =
      ((qSigma * 2.0).round() << 10) | (satStep << 4) | tileMode.index;
  final cached = _smoothBlurFilterCache[cacheKey];
  if (cached != null) return cached;

  final satT = satStep / 20.0;
  final ImageFilter built;
  if (qSigma <= 10.5) {
    final single = ImageFilter.blur(
      sigmaX: qSigma,
      sigmaY: qSigma,
      tileMode: tileMode,
    );
    built = satT > 0.02
        ? ImageFilter.compose(
            outer: ColorFilter.matrix(_lerpFrostSatMatrix(satT)),
            inner: single,
          )
        : single;
  } else {
    // Effective sigma of two cascaded Gaussians is `pass * sqrt(2)` -> `pass = qSigma * 0.55` stays <= 9.5!
    final pass = quantizeBlurSigma(qSigma * 0.55, step: 0.5, maxSigma: 9.5);
    final first = ImageFilter.blur(
      sigmaX: pass,
      sigmaY: pass,
      tileMode: tileMode,
    );
    final mid = satT > 0.02
        ? ImageFilter.compose(
            outer: ColorFilter.matrix(_lerpFrostSatMatrix(satT)),
            inner: first,
          )
        : first;
    built = ImageFilter.compose(
      outer: ImageFilter.blur(
        sigmaX: pass,
        sigmaY: pass,
        tileMode: tileMode,
      ),
      inner: mid,
    );
  }
  if (_smoothBlurFilterCache.length > 96) {
    _smoothBlurFilterCache.clear();
  }
  _smoothBlurFilterCache[cacheKey] = built;
  return built;
}

/// Authentic mobile Material 3 Expressive creamy matte frosted blur (`Blur.kt` `GlassLayout`):
/// Smoothly animates GPU blur sigma, saturation boost, and frosted tint translucency when toggling
/// Material Blur ON/OFF, while keeping `BackdropFilter` invariant in the tree (zero child remount!).
class FrostedGlass extends StatefulWidget {
  final Widget child;
  final BorderRadius borderRadius;
  final Color tint;
  final bool blur;
  final double sigma;
  final bool grouped;
  final List<BoxShadow>? boxShadow;
  final EdgeInsetsGeometry? padding;
  final double? width;
  final double? height;

  const FrostedGlass({
    super.key,
    required this.child,
    required this.borderRadius,
    required this.tint,
    required this.blur,
    this.sigma = 24,
    this.grouped = true,
    this.boxShadow,
    this.padding,
    this.width,
    this.height,
  });

  @override
  State<FrostedGlass> createState() => _FrostedGlassState();
}

class _FrostedGlassState extends State<FrostedGlass>
    with SingleTickerProviderStateMixin {
  late final AnimationController _ctrl = AnimationController(
    vsync: this,
    duration: const Duration(milliseconds: 420),
    value: widget.blur ? 1.0 : 0.0,
  );

  @override
  void didUpdateWidget(covariant FrostedGlass oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (widget.blur != oldWidget.blur) {
      if (widget.blur) {
        _ctrl.forward();
      } else {
        _ctrl.reverse();
      }
    }
  }

  @override
  void dispose() {
    _ctrl.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    return AnimatedBuilder(
      animation: _ctrl,
      child: widget.child,
      builder: (_, child) {
        final t = Curves.easeInOutCubic.transform(_ctrl.value);
        final curSigma = widget.sigma * t;
        final topTint = Color.lerp(widget.tint, Colors.white, 0.05 * t)!
            .withValues(alpha: lerpDouble(1.0, 0.68, t)!);
        final botTint =
            widget.tint.withValues(alpha: lerpDouble(1.0, 0.64, t)!);

        final inner = Container(
          width: widget.width,
          height: widget.height,
          padding: widget.padding,
          decoration: BoxDecoration(
            gradient: LinearGradient(
              begin: Alignment.topCenter,
              end: Alignment.bottomCenter,
              colors: [topTint, botTint],
            ),
            borderRadius: widget.borderRadius,
          ),
          child: child,
        );

        // Keep BackdropFilter permanently in the tree via `enabled:` so toggling Material Blur
        // NEVER remounts descendant state; when blur is OFF (`qSigma == 0.0`), skip GPU ClipRRect mask!
        final qSigma = quantizeBlurSigma(curSigma, step: 0.5, maxSigma: 28.0);
        final filter = qSigma > 0.0
            ? buildSmoothBlurFilter(
                qSigma,
                boostSaturation: true,
                saturationMix: t,
              )
            : _kIdentityBlurFilter;
        final clipped = ClipRRect(
          borderRadius: widget.borderRadius,
          clipBehavior: qSigma > 0.0 ? Clip.antiAlias : Clip.none,
          child: widget.grouped
              ? BackdropFilter.grouped(
                  enabled: qSigma > 0.0,
                  filter: filter,
                  child: inner,
                )
              : BackdropFilter(
                  enabled: qSigma > 0.0,
                  filter: filter,
                  child: inner,
                ),
        );

        if (widget.boxShadow == null || widget.boxShadow!.isEmpty) {
          return clipped;
        }
        return DecoratedBox(
          decoration: BoxDecoration(
            borderRadius: widget.borderRadius,
            boxShadow: widget.boxShadow,
          ),
          child: clipped,
        );
      },
    );
  }
}

/// Mobile Soniva's `IconBtn` with spring squish & circle <-> squircle corner morph!
class M3IconBtn extends StatefulWidget {
  final IconData icon;
  final double size;
  final double iconSize;
  final Color bg;
  final Color fg;
  final double radius;
  final double? pressedRadius;
  final VoidCallback? onTap;
  final String? tooltip;

  const M3IconBtn({
    super.key,
    required this.icon,
    this.size = 40,
    this.iconSize = 20,
    this.bg = Colors.transparent,
    required this.fg,
    this.radius = 20,
    this.pressedRadius,
    this.onTap,
    this.tooltip,
  });

  @override
  State<M3IconBtn> createState() => _M3IconBtnState();
}

class _M3IconBtnState extends State<M3IconBtn> {
  bool _hovered = false;
  bool _pressed = false;

  @override
  Widget build(BuildContext context) {
    final effRad =
        _pressed ? (widget.pressedRadius ?? widget.radius * 0.62) : widget.radius;
    final fill = _hovered
        ? (widget.bg.a < 0.01
            ? widget.fg.withValues(alpha: 0.10)
            : Color.lerp(widget.bg, Colors.white, 0.10)!)
        : widget.bg;

    Widget btn = MouseRegion(
      onEnter: (_) => setState(() => _hovered = true),
      onExit: (_) => setState(() => _hovered = false),
      child: SpringPress(
        scaleTo: 0.89,
        onTap: widget.onTap,
        onPressedChanged: (p) => setState(() => _pressed = p),
        child: SizedBox(
          width: widget.size,
          height: widget.size,
          child: AnimatedContainer(
            duration: const Duration(milliseconds: 160),
            curve: Curves.easeOutCubic,
            decoration: BoxDecoration(
              color: fill,
              borderRadius: BorderRadius.circular(effRad),
            ),
            alignment: Alignment.center,
            child: Icon(widget.icon, size: widget.iconSize, color: widget.fg),
          ),
        ),
      ),
    );
    if (widget.tooltip != null) {
      btn = Tooltip(message: widget.tooltip!, child: btn);
    }
    return btn;
  }
}

/// Mobile Soniva's `M3Button` pill with shape morph on press!
class M3PillButton extends StatefulWidget {
  final String label;
  final IconData? icon;
  final bool primary;
  final bool tonal;
  final SonivaScheme cs;
  final VoidCallback? onTap;
  final EdgeInsetsGeometry padding;

  const M3PillButton({
    super.key,
    required this.label,
    this.icon,
    this.primary = false,
    this.tonal = false,
    required this.cs,
    this.onTap,
    this.padding = const EdgeInsets.symmetric(horizontal: 16, vertical: 10),
  });

  @override
  State<M3PillButton> createState() => _M3PillButtonState();
}

class _M3PillButtonState extends State<M3PillButton> {
  bool _hovered = false;
  bool _pressed = false;

  @override
  Widget build(BuildContext context) {
    final bg = widget.primary
        ? widget.cs.primary
        : widget.tonal
            ? widget.cs.secondaryContainer
            : widget.cs.surfaceHigh;
    final fg = widget.primary
        ? widget.cs.onPrimary
        : widget.tonal
            ? widget.cs.onSecondaryContainer
            : widget.cs.onSurface;
    final fill = _hovered
        ? Color.lerp(bg, widget.primary ? Colors.white : widget.cs.onSurface, 0.08)!
        : bg;

    final baseRad = widget.cs.buttonRadius;
    final pressRad = math.min(baseRad, 11.0);
    return MouseRegion(
      onEnter: (_) => setState(() => _hovered = true),
      onExit: (_) => setState(() => _hovered = false),
      child: SpringPress(
        scaleTo: 0.95,
        onTap: widget.onTap,
        onPressedChanged: (p) => setState(() => _pressed = p),
        child: AnimatedContainer(
          duration: const Duration(milliseconds: 160),
          curve: Curves.easeOutCubic,
          padding: widget.padding,
          decoration: BoxDecoration(
            color: fill,
            borderRadius: BorderRadius.circular(_pressed ? pressRad : baseRad),
          ),
          child: Row(
            mainAxisSize: MainAxisSize.min,
            children: [
              if (widget.icon != null) ...[
                Icon(widget.icon, size: 17, color: fg),
                if (widget.label.isNotEmpty) const SizedBox(width: 7),
              ],
              if (widget.label.isNotEmpty)
                Text(
                  widget.label,
                  style: TextStyle(
                    fontFamily: widget.cs.style.ev > 0.5 ? kFontMono : kFontSans,
                    fontSize: 13.5,
                    fontWeight: FontWeight.w600,
                    color: fg,
                  ),
                ),
            ],
          ),
        ),
      ),
    );
  }
}

/// Exact port of mobile `ConnectedGroup` (`Widgets2.kt`):
/// - Material: M3E connected pills with check icon & outer/inner corner morph
/// - Solid: Apple unified neutral rail (`#1F1F24`/`#E5E5EB`) + sliding `#636366`/`#FFFFFF` pill + 0.6px separators
/// - Graphite: Modern charcoal rail (`#1C1C1C`/`#E8E8E8`) + sliding subtle tonal pill + zero separators
/// - Everything: Full stadium rail (`#1C1C20`/`#E8E8ED`) + sliding inverted `inverseSurface` pill + `Geist Mono`
/// Zero outline borders across ALL 4 themes!
class M3ConnectedGroup extends StatefulWidget {
  final List<String> labels;
  final int selected;
  final SonivaScheme cs;
  final ValueChanged<int> onSelect;

  const M3ConnectedGroup({
    super.key,
    required this.labels,
    required this.selected,
    required this.cs,
    required this.onSelect,
  });

  @override
  State<M3ConnectedGroup> createState() => _M3ConnectedGroupState();
}

class _M3ConnectedGroupState extends State<M3ConnectedGroup>
    with SingleTickerProviderStateMixin {
  late final AnimationController _selCtrl = AnimationController.unbounded(
    vsync: this,
    value: widget.selected.clamp(0, math.max(0, widget.labels.length - 1)).toDouble(),
  );

  @override
  void didUpdateWidget(covariant M3ConnectedGroup oldWidget) {
    super.didUpdateWidget(oldWidget);
    final tgt = widget.selected
        .clamp(0, math.max(0, widget.labels.length - 1))
        .toDouble();
    if (widget.selected != oldWidget.selected) {
      _selCtrl.animateWith(SpringSimulation(
        SonivaMotion.spatialDefault,
        _selCtrl.value,
        tgt,
        _selCtrl.velocity,
      ));
    }
  }

  @override
  void dispose() {
    _selCtrl.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final last = widget.labels.length - 1;
    final st = widget.cs.style;
    final showCheck = st.mat > 0.5;
    final railVis = (st.sol + st.gr + st.ev).clamp(0.0, 1.0);
    return SizedBox(
      height: 44,
      child: Stack(
        fit: StackFit.expand,
        children: [
          if (railVis > 0.01)
            AnimatedBuilder(
              animation: _selCtrl,
              builder: (_, _) => CustomPaint(
                painter: _ConnectedRailPainter(
                  count: widget.labels.length,
                  selPos: _selCtrl.value,
                  cs: widget.cs,
                ),
              ),
            ),
          Row(
            children: [
              for (int i = 0; i < widget.labels.length; i++) ...[
                if (i > 0) SizedBox(width: lerpDouble(3.0, 2.0, railVis)!),
                Expanded(
                  child: _ConnectedPill(
                    label: widget.labels[i],
                    selected: i == widget.selected,
                    showCheck: showCheck,
                    isFirst: i == 0,
                    isLast: i == last,
                    cs: widget.cs,
                    onTap: () => widget.onSelect(i),
                  ),
                ),
              ],
            ],
          ),
        ],
      ),
    );
  }
}

class _ConnectedRailPainter extends CustomPainter {
  final int count;
  final double selPos;
  final SonivaScheme cs;

  const _ConnectedRailPainter({
    required this.count,
    required this.selPos,
    required this.cs,
  });

  @override
  void paint(Canvas canvas, Size size) {
    if (count <= 0 || size.width <= 4 || size.height <= 4) return;
    final st = cs.style;
    final solP = st.sol.clamp(0.0, 1.0);
    final grP = st.gr.clamp(0.0, 1.0);
    final evP = st.ev.clamp(0.0, 1.0);
    final railVis = (solP + grP + evP).clamp(0.0, 1.0);
    if (railVis <= 0.01) return;

    final evRatio = (evP / math.max(0.01, railVis)).clamp(0.0, 1.0);
    final grRatio = (grP / math.max(0.01, railVis)).clamp(0.0, 1.0);

    final baseRad = lerpDouble(11.0, 11.5, grRatio)!;
    final railRad = lerpDouble(baseRad, size.height * 0.5, evRatio)!;
    final solRail = cs.dark ? const Color(0xFF1F1F24) : const Color(0xFFE5E5EB);
    final grRail = cs.dark ? const Color(0xFF1C1C1C) : const Color(0xFFE8E8E8);
    final evRail = cs.dark ? const Color(0xFF1C1C20) : const Color(0xFFE8E8ED);
    final railCol = Color.lerp(
      Color.lerp(solRail, grRail, grRatio)!,
      evRail,
      evRatio,
    )!;
    canvas.drawRRect(
      RRect.fromRectAndRadius(Offset.zero & size, Radius.circular(railRad)),
      Paint()..color = railCol.withValues(alpha: railVis),
    );

    final slotW = size.width / count;
    final pos = selPos.clamp(0.0, (count - 1).toDouble());
    final hl = pos * slotW;
    final hr = hl + slotW;

    // Subtle 0.6px vertical separators ONLY in Solid (Graphite & Everything stay clean!)
    if (solP > 0.02) {
      const divW = 0.6;
      const divPad = 10.0;
      for (int i = 1; i < count; i++) {
        final sepX = i * slotW;
        final dist = math.min((sepX - hl).abs(), (sepX - hr).abs());
        final inside = sepX > hl + 2.0 && sepX < hr - 2.0;
        final edgeFade = inside ? 0.0 : (dist / 10.0).clamp(0.0, 1.0);
        final a = (cs.dark ? 0.30 : 0.24) * solP * edgeFade;
        if (a > 0.01) {
          canvas.drawRect(
            Rect.fromLTRB(
                sepX - divW * 0.5, divPad, sepX + divW * 0.5, size.height - divPad),
            Paint()..color = cs.outlineVariant.withValues(alpha: a),
          );
        }
      }
    }

    final inset = lerpDouble(2.6, 2.8, evRatio)!;
    final thumbRect =
        Rect.fromLTRB(hl + inset, inset, hr - inset, size.height - inset);
    if (thumbRect.width <= 4) return;
    final thumbRad = lerpDouble(
      lerpDouble(8.5, 9.0, grRatio)!,
      thumbRect.height * 0.5,
      evRatio,
    )!;

    final shVis = (solP + 0.75 * grP).clamp(0.0, 1.0);
    if (shVis > 0.02) {
      canvas.drawRRect(
        RRect.fromRectAndRadius(
            thumbRect.shift(const Offset(0, 1.2)), Radius.circular(thumbRad)),
        Paint()
          ..color =
              Colors.black.withValues(alpha: (cs.dark ? 0.32 : 0.12) * shVis),
      );
    }

    final solFill = cs.dark ? const Color(0xFF636366) : Colors.white;
    final grFill = cs.dark
        ? Color.lerp(const Color(0xFF2B2B2B), cs.primary, 0.12)!
        : Colors.white;
    final evFill = cs.inverseSurface;
    final fillCol = Color.lerp(
      Color.lerp(solFill, grFill, grRatio)!,
      evFill,
      evRatio,
    )!;
    canvas.drawRRect(
      RRect.fromRectAndRadius(thumbRect, Radius.circular(thumbRad)),
      Paint()..color = fillCol.withValues(alpha: railVis),
    );
  }

  @override
  bool shouldRepaint(covariant _ConnectedRailPainter old) =>
      old.count != count || old.selPos != selPos || old.cs != cs;
}

class _ConnectedPill extends StatefulWidget {
  final String label;
  final bool selected;
  final bool showCheck;
  final bool isFirst;
  final bool isLast;
  final SonivaScheme cs;
  final VoidCallback onTap;

  const _ConnectedPill({
    required this.label,
    required this.selected,
    required this.showCheck,
    required this.isFirst,
    required this.isLast,
    required this.cs,
    required this.onTap,
  });

  @override
  State<_ConnectedPill> createState() => _ConnectedPillState();
}

class _ConnectedPillState extends State<_ConnectedPill> {
  bool _pressed = false;
  bool _hovered = false;

  @override
  Widget build(BuildContext context) {
    final sel = widget.selected;
    final cs = widget.cs;
    final st = cs.style;
    final matVis = st.mat.clamp(0.0, 1.0);
    final cleanP = (st.sol + st.gr).clamp(0.0, 1.0);
    final evP = st.ev.clamp(0.0, 1.0);

    final leftR = sel
        ? 22.0
        : widget.isFirst
            ? (_pressed ? 12.0 : 22.0)
            : (_pressed ? 4.0 : 8.0);
    final rightR = sel
        ? 22.0
        : widget.isLast
            ? (_pressed ? 12.0 : 22.0)
            : (_pressed ? 4.0 : 8.0);

    final matBg = sel
        ? cs.primary
        : _hovered
            ? cs.surfaceHighest
            : cs.secondaryContainer.withValues(alpha: 0.72);
    final hoverTint = (!sel && _hovered && matVis < 0.5)
        ? cs.onSurface.withValues(alpha: 0.05)
        : Colors.transparent;
    final bg = matVis > 0.01 ? matBg.withValues(alpha: matBg.a * matVis) : hoverTint;

    final matFg = sel ? cs.onPrimary : cs.onSecondaryContainer;
    final cleanFg = sel ? cs.onSurface : cs.onSurfaceVariant;
    final evFg = sel ? cs.inverseOnSurface : cs.onSurfaceVariant;
    final fg = Color.lerp(
      Color.lerp(matFg, cleanFg, cleanP)!,
      evFg,
      evP,
    )!;

    return MouseRegion(
      onEnter: (_) => setState(() => _hovered = true),
      onExit: (_) => setState(() => _hovered = false),
      child: SpringPress(
        scaleTo: 0.96,
        onTap: widget.onTap,
        onPressedChanged: (p) => setState(() => _pressed = p),
        child: AnimatedContainer(
          duration: const Duration(milliseconds: 200),
          curve: Curves.easeOutCubic,
          alignment: Alignment.center,
          padding: const EdgeInsets.symmetric(horizontal: 6),
          decoration: BoxDecoration(
            color: bg,
            borderRadius: BorderRadius.horizontal(
              left: Radius.circular(matVis > 0.2 ? leftR : 9.0),
              right: Radius.circular(matVis > 0.2 ? rightR : 9.0),
            ),
          ),
          child: Row(
            mainAxisAlignment: MainAxisAlignment.center,
            mainAxisSize: MainAxisSize.min,
            children: [
              AnimatedSize(
                duration: const Duration(milliseconds: 180),
                curve: Curves.easeOutCubic,
                child: (sel && widget.showCheck)
                    ? Padding(
                        padding: const EdgeInsets.only(right: 5),
                        child: Icon(Icons.check_rounded, size: 15, color: fg),
                      )
                    : const SizedBox.shrink(),
              ),
              Flexible(
                child: Text(
                  widget.label,
                  maxLines: 1,
                  overflow: TextOverflow.ellipsis,
                  style: TextStyle(
                    fontFamily: evP > 0.5 ? kFontMono : kFontSans,
                    fontSize: evP > 0.5 ? 12.0 : 12.5,
                    fontWeight: (sel || matVis > 0.5)
                        ? FontWeight.w600
                        : FontWeight.w400,
                    color: fg,
                  ),
                ),
              ),
            ],
          ),
        ),
      ),
    );
  }
}

/// Exact mobile 4-theme Switch (`Widgets.kt:1110-1155`) — ZERO outline borders!
/// - Material: M3E tonal track + check icon
/// - Solid: Apple HIG track (`#39393D`/`#E5E5EA`) + crisp white thumb
/// - Graphite: Neutral charcoal track (`#282830`/`#DCDCE3`) + refined muted accent
/// - Everything: Pure monochrome off track + fixed signal-red (`#D71921`) ON track + white thumb!
class M3Switch extends StatelessWidget {
  final bool value;
  final SonivaScheme cs;
  final ValueChanged<bool> onChanged;

  const M3Switch({
    super.key,
    required this.value,
    required this.cs,
    required this.onChanged,
  });

  @override
  Widget build(BuildContext context) {
    final st = cs.style;
    final solOff = cs.dark ? const Color(0xFF39393D) : const Color(0xFFE5E5EA);
    final grOff = cs.dark ? const Color(0xFF282830) : const Color(0xFFDCDCE3);
    final evOff = cs.dark ? const Color(0xFF222222) : const Color(0xFFD8D8D8);
    final offTrack = Color.lerp(
      Color.lerp(
        Color.lerp(cs.surfaceHighest, solOff, st.sol)!,
        grOff,
        st.gr,
      )!,
      evOff,
      st.ev,
    )!;
    final onTrack = cs.signalAccent;

    final matThumb = value ? cs.onPrimary : cs.onSurfaceVariant;
    final grThumb =
        value ? cs.onPrimary : (cs.dark ? const Color(0xFFD4D4DC) : Colors.white);
    final evThumb = value
        ? Colors.white
        : (cs.dark ? const Color(0xFF6B6B6B) : Colors.white);
    final thumbCol = Color.lerp(
      Color.lerp(
        Color.lerp(matThumb, Colors.white, st.sol)!,
        grThumb,
        st.gr,
      )!,
      evThumb,
      st.ev,
    )!;

    final matD = value ? 24.0 : 18.0;
    final thumbD = matD * st.mat + 26.0 * st.sol + 23.6 * st.gr + 22.0 * st.ev;
    final shW = (st.sol + 0.6 * st.gr).clamp(0.0, 1.0);

    return SpringPress(
      scaleTo: 0.94,
      onTap: () => onChanged(!value),
      child: AnimatedContainer(
        duration: const Duration(milliseconds: 220),
        curve: Curves.easeOutCubic,
        width: 52,
        height: 32,
        padding: const EdgeInsets.symmetric(horizontal: 3),
        decoration: BoxDecoration(
          color: value ? onTrack : offTrack,
          borderRadius: BorderRadius.circular(16),
        ),
        child: AnimatedAlign(
          duration: const Duration(milliseconds: 240),
          curve: Curves.easeOutBack,
          alignment: value ? Alignment.centerRight : Alignment.centerLeft,
          child: AnimatedContainer(
            duration: const Duration(milliseconds: 200),
            width: thumbD,
            height: thumbD,
            decoration: BoxDecoration(
              color: thumbCol,
              shape: BoxShape.circle,
              boxShadow: shW > 0.02
                  ? [
                      BoxShadow(
                        color: Colors.black
                            .withValues(alpha: (cs.dark ? 0.30 : 0.16) * shW),
                        blurRadius: 3,
                        offset: const Offset(0, 1.2),
                      ),
                    ]
                  : const [],
            ),
            child: (value && st.mat > 0.5)
                ? Icon(Icons.check_rounded, size: 15, color: cs.primary)
                : null,
          ),
        ),
      ),
    );
  }
}

/// Pure Apple-style disclosure choreography pose (unit-tested):
/// Smoothly pairs continuous height reveal with delayed opacity bloom, gentle downward glide,
/// subtle top-anchored depth scale, and micro optical unblur (ZERO Frame-0 vanish on close!).
class CollapsiblePose {
  final double heightFactor;
  final double opacity;
  final double offsetY;
  final double scale;
  final double blurSigma;

  const CollapsiblePose({
    required this.heightFactor,
    required this.opacity,
    required this.offsetY,
    required this.scale,
    required this.blurSigma,
  });
}

CollapsiblePose computeCollapsiblePose(double pRaw, {bool blurEnabled = true}) {
  final p = pRaw.clamp(0.0, 1.0);
  double smooth(double e0, double e1, double x) {
    final t = ((x - e0) / (e1 - e0)).clamp(0.0, 1.0);
    return t * t * (3.0 - 2.0 * t);
  }

  return CollapsiblePose(
    heightFactor: p,
    // When motion blur is OFF, play fade-out smoothly ALL THE WAY down to `p == 0.0`!
    opacity: blurEnabled ? smooth(0.12, 0.84, p) : smooth(0.0, 0.96, p),
    offsetY: -16.0 * (1.0 - p),
    scale: lerpDouble(0.972, 1.0, p)!,
    blurSigma: blurEnabled ? (3.6 * (1.0 - smooth(0.0, 0.72, p))) : 0.0,
  );
}

/// Unified Apple-style spring list disclosure (`SonivaMotion.appleExpand` / `appleCollapse`):
/// Used across ALL accordions & expandable sections (Accounts, Search suggestions, DSEE, Waveform, Local, etc.).
/// Preserves velocity on mid-flight reversal and keeps content mounted while collapsing!
class CollapsibleSection extends StatefulWidget {
  final bool expanded;
  final Widget child;

  const CollapsibleSection({
    super.key,
    required this.expanded,
    required this.child,
  });

  @override
  State<CollapsibleSection> createState() => _CollapsibleSectionState();
}

class _CollapsibleSectionState extends State<CollapsibleSection>
    with SingleTickerProviderStateMixin {
  late final AnimationController _ctrl = AnimationController.unbounded(
    vsync: this,
    value: widget.expanded ? 1.0 : 0.0,
  );
  bool _settled = true;

  @override
  void didUpdateWidget(covariant CollapsibleSection oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (widget.expanded != oldWidget.expanded) {
      _settled = false;
      final cur = _ctrl.value.clamp(0.0, 1.05);
      final target = widget.expanded ? 1.0 : 0.0;
      final v0 = _ctrl.velocity.clamp(-6.0, 6.0);
      final desc =
          widget.expanded ? SonivaMotion.appleExpand : SonivaMotion.appleCollapse;
      _ctrl
          .animateWith(SpringSimulation(desc, cur, target, v0))
          .whenComplete(() {
        if (!mounted) return;
        final want = widget.expanded ? 1.0 : 0.0;
        if ((_ctrl.value - want).abs() < 0.02) {
          _ctrl.value = want;
          setState(() => _settled = true);
        }
      });
    }
  }

  @override
  void dispose() {
    _ctrl.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final blurEnabled = MotionBlurConfig.enabledOf(context);
    return AnimatedBuilder(
      animation: _ctrl,
      child: RepaintBoundary(child: widget.child),
      builder: (_, child) {
        final p = _ctrl.value;
        if (!widget.expanded && p <= 0.003) {
          return const SizedBox(width: double.infinity, height: 0);
        }
        final pose = (widget.expanded && _settled && p >= 0.997)
            ? const CollapsiblePose(
                heightFactor: 1.0,
                opacity: 1.0,
                offsetY: 0.0,
                scale: 1.0,
                blurSigma: 0.0,
              )
            : computeCollapsiblePose(p, blurEnabled: blurEnabled);
        // Keep wrapper depth 100% INVARIANT from p=0.004..1.0 using single-saveLayer `MotionBlurOpacity`!
        final Widget content = IgnorePointer(
          ignoring: !widget.expanded,
          child: Transform.translate(
            offset: Offset(0, pose.offsetY),
            child: Transform.scale(
              scale: pose.scale,
              alignment: Alignment.topCenter,
              child: MotionBlurOpacity(
                opacity: pose.opacity,
                blurSigma: pose.blurSigma,
                child: child!,
              ),
            ),
          ),
        );
        return ClipRect(
          child: Align(
            alignment: Alignment.topCenter,
            heightFactor: pose.heightFactor,
            child: content,
          ),
        );
      },
    );
  }
}

/// Synchronized Apple-spring disclosure chevron matching `CollapsibleSection` 1:1!
class CollapsibleChevron extends StatefulWidget {
  final bool expanded;
  final IconData icon;
  final double size;
  final Color color;
  final double expandedTurns;

  const CollapsibleChevron({
    super.key,
    required this.expanded,
    this.icon = Icons.expand_more_rounded,
    this.size = 24,
    required this.color,
    this.expandedTurns = 0.5,
  });

  @override
  State<CollapsibleChevron> createState() => _CollapsibleChevronState();
}

class _CollapsibleChevronState extends State<CollapsibleChevron>
    with SingleTickerProviderStateMixin {
  late final AnimationController _ctrl = AnimationController.unbounded(
    vsync: this,
    value: widget.expanded ? 1.0 : 0.0,
  );

  @override
  void didUpdateWidget(covariant CollapsibleChevron oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (widget.expanded != oldWidget.expanded) {
      final desc =
          widget.expanded ? SonivaMotion.appleExpand : SonivaMotion.appleCollapse;
      _ctrl.animateWith(SpringSimulation(
        desc,
        _ctrl.value.clamp(0.0, 1.05),
        widget.expanded ? 1.0 : 0.0,
        _ctrl.velocity.clamp(-6.0, 6.0),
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
    return AnimatedBuilder(
      animation: _ctrl,
      builder: (_, child) => Transform.rotate(
        angle: _ctrl.value * widget.expandedTurns * math.pi * 2.0,
        child: child,
      ),
      child: Icon(widget.icon, size: widget.size, color: widget.color),
    );
  }
}

/// Authentic Mobile `FloatingTabBar` (`Widgets.kt`) with asymmetric leading/trailing liquid stretch & squash!
class LiquidTabBar extends StatefulWidget {
  final List<({String label, IconData icon, IconData selectedIcon})> items;
  final int? selectedIndex;
  final double slotWidth;
  final double height;
  final double pillHeight;
  final bool showLabels;
  final double? labelReveal;
  final Color pillColor;
  final Color activeFg;
  final Color inactiveFg;
  final String fontFamily;
  final ValueChanged<int> onSelect;

  const LiquidTabBar({
    super.key,
    required this.items,
    required this.selectedIndex,
    required this.slotWidth,
    this.height = 58,
    this.pillHeight = 42,
    this.showLabels = true,
    this.labelReveal,
    required this.pillColor,
    required this.activeFg,
    required this.inactiveFg,
    this.fontFamily = kFontSans,
    required this.onSelect,
  });

  @override
  State<LiquidTabBar> createState() => _LiquidTabBarState();
}

class _LiquidTabBarState extends State<LiquidTabBar>
    with TickerProviderStateMixin {
  late final AnimationController _leftCtrl =
      AnimationController.unbounded(vsync: this);
  late final AnimationController _rightCtrl =
      AnimationController.unbounded(vsync: this);
  late final AnimationController _alphaCtrl = AnimationController(
    vsync: this,
    duration: const Duration(milliseconds: 180),
    value: 1,
  );
  late final AnimationController _labelCtrl = AnimationController.unbounded(
    vsync: this,
    value: widget.labelReveal ?? (widget.showLabels ? 1.0 : 0.0),
  );
  int? _prevSel;
  static const double _insetX = 8.0;

  @override
  void initState() {
    super.initState();
    final idx = widget.selectedIndex ?? 0;
    _prevSel = widget.selectedIndex;
    _leftCtrl.value = _insetX + idx * widget.slotWidth;
    _rightCtrl.value = _leftCtrl.value + widget.slotWidth;
    _alphaCtrl.value = widget.selectedIndex == null ? 0 : 1;
  }

  @override
  void didUpdateWidget(covariant LiquidTabBar oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (widget.labelReveal != null) {
      _labelCtrl.value = widget.labelReveal!.clamp(0.0, 1.0);
    } else if (widget.showLabels != oldWidget.showLabels) {
      _labelCtrl.animateWith(SpringSimulation(
        SonivaMotion.liquid,
        _labelCtrl.value.clamp(0.0, 1.0),
        widget.showLabels ? 1.0 : 0.0,
        _labelCtrl.velocity,
      ));
    }

    if (widget.selectedIndex == null) {
      _alphaCtrl.reverse();
      _prevSel = null;
      return;
    }
    final sel = widget.selectedIndex!;
    final tgtL = _insetX + sel * widget.slotWidth;
    final tgtR = tgtL + widget.slotWidth;
    _alphaCtrl.forward();
    if (_prevSel == null || oldWidget.slotWidth != widget.slotWidth) {
      _leftCtrl.value = tgtL;
      _rightCtrl.value = tgtR;
    } else if (_prevSel != sel) {
      final goingRight = sel > _prevSel!;
      // Exact mobile FloatingTabBar asymmetric springs: leading = spatialFast, trailing = liquidSoft!
      final leftSpec =
          goingRight ? SonivaMotion.liquidSoft : SonivaMotion.spatialFast;
      final rightSpec =
          goingRight ? SonivaMotion.spatialFast : SonivaMotion.liquidSoft;
      _leftCtrl.animateWith(
          SpringSimulation(leftSpec, _leftCtrl.value, tgtL, _leftCtrl.velocity));
      _rightCtrl.animateWith(SpringSimulation(
          rightSpec, _rightCtrl.value, tgtR, _rightCtrl.velocity));
    }
    _prevSel = sel;
  }

  @override
  void dispose() {
    _leftCtrl.dispose();
    _rightCtrl.dispose();
    _alphaCtrl.dispose();
    _labelCtrl.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final totalW = _insetX * 2 + widget.items.length * widget.slotWidth;
    return SizedBox(
      width: totalW,
      height: widget.height,
      child: Stack(
        children: [
          Positioned.fill(
            child: AnimatedBuilder(
              animation: Listenable.merge([_leftCtrl, _rightCtrl, _alphaCtrl]),
              builder: (_, _) => CustomPaint(
                painter: _LiquidPillPainter(
                  left: _leftCtrl.value,
                  right: _rightCtrl.value,
                  slotW: widget.slotWidth,
                  pillH: widget.pillHeight,
                  color: widget.pillColor.withValues(
                      alpha: widget.pillColor.a * _alphaCtrl.value),
                ),
              ),
            ),
          ),
          Padding(
            padding: const EdgeInsets.symmetric(horizontal: _insetX),
            child: AnimatedBuilder(
              animation: _labelCtrl,
              builder: (_, _) {
                final reveal = (widget.labelReveal ?? _labelCtrl.value)
                    .clamp(0.0, 1.0);
                return Row(
                  children: [
                    for (int i = 0; i < widget.items.length; i++)
                      _LiquidTabCell(
                        label: widget.items[i].label,
                        icon: widget.items[i].icon,
                        selectedIcon: widget.items[i].selectedIcon,
                        selected: widget.selectedIndex == i,
                        labelReveal: reveal,
                        width: widget.slotWidth,
                        height: widget.height,
                        activeFg: widget.activeFg,
                        inactiveFg: widget.inactiveFg,
                        fontFamily: widget.fontFamily,
                        onTap: () => widget.onSelect(i),
                      ),
                  ],
                );
              },
            ),
          ),
        ],
      ),
    );
  }
}

class _LiquidPillPainter extends CustomPainter {
  final double left;
  final double right;
  final double slotW;
  final double pillH;
  final Color color;

  const _LiquidPillPainter({
    required this.left,
    required this.right,
    required this.slotW,
    required this.pillH,
    required this.color,
  });

  @override
  void paint(Canvas canvas, Size size) {
    if (color.a <= 0.01) return;
    final x0 = math.min(left, right);
    final w = (right - left).abs().clamp(28.0, size.width);
    final stretch = (w - slotW).clamp(0.0, 220.0);
    final squash = 1.0 - (stretch / 180.0).clamp(0.0, 0.12);
    final h = pillH * squash;
    final y0 = (size.height - h) * 0.5;
    final r = RRect.fromRectAndRadius(
      Rect.fromLTWH(x0, y0, w, h),
      Radius.circular(h * 0.5),
    );
    canvas.drawRRect(r, Paint()..color = color);
  }

  @override
  bool shouldRepaint(covariant _LiquidPillPainter old) =>
      old.left != left || old.right != right || old.color != color;
}

class _LiquidTabCell extends StatelessWidget {
  final String label;
  final IconData icon;
  final IconData selectedIcon;
  final bool selected;
  final double labelReveal;
  final double width;
  final double height;
  final Color activeFg;
  final Color inactiveFg;
  final String fontFamily;
  final VoidCallback onTap;

  const _LiquidTabCell({
    required this.label,
    required this.icon,
    required this.selectedIcon,
    required this.selected,
    required this.labelReveal,
    required this.width,
    required this.height,
    required this.activeFg,
    required this.inactiveFg,
    this.fontFamily = kFontSans,
    required this.onTap,
  });

  @override
  Widget build(BuildContext context) {
    final fg = selected ? activeFg : inactiveFg;
    final r = labelReveal.clamp(0.0, 1.0);
    final blurOn = MotionBlurConfig.enabledOf(context);
    final textAlpha = (blurOn
            ? Curves.easeOutCubic.transform(r)
            : Curves.easeInOutCubic.transform(r))
        .clamp(0.0, 1.0);
    final blurSigma = blurOn ? (5.5 * (1.0 - r)) : 0.0;
    final textScale = lerpDouble(0.86, 1.0, r)!;
    return SpringPress(
      scaleTo: 0.90,
      onTap: onTap,
      child: SizedBox(
        width: width,
        height: height,
        child: ClipRect(
          child: Row(
            mainAxisAlignment: MainAxisAlignment.center,
            mainAxisSize: MainAxisSize.min,
            children: [
              TweenAnimationBuilder<double>(
                tween: Tween(begin: 1.0, end: selected ? 1.08 : 1.0),
                duration: const Duration(milliseconds: 220),
                curve: Curves.easeOutBack,
                builder: (_, sc, c) => Transform.scale(scale: sc, child: c),
                child: Icon(selected ? selectedIcon : icon, size: 21, color: fg),
              ),
              if (r > 0.005)
                Flexible(
                  child: Align(
                    alignment: Alignment.centerLeft,
                    widthFactor: r,
                    child: Transform.scale(
                      scale: textScale,
                      alignment: Alignment.centerLeft,
                      child: MotionBlurOpacity(
                        opacity: textAlpha,
                        blurSigma: blurSigma,
                        child: Padding(
                          padding: const EdgeInsets.fromLTRB(6, 5, 4, 5),
                          child: Text(
                            label,
                            softWrap: false,
                            maxLines: 1,
                            overflow: TextOverflow.fade,
                            style: TextStyle(
                              fontFamily: fontFamily,
                              fontSize: 12.5,
                              fontWeight: selected
                                  ? FontWeight.w600
                                  : FontWeight.w400,
                              color: fg,
                            ),
                          ),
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
  }
}

/// 3D Cylindrical Drum Odometer (`sampleOdometerColumns` unit-tested).
class OdometerCol {
  final String lower;
  final String upper;
  final double frac;
  const OdometerCol(this.lower, this.upper, this.frac);
}

List<OdometerCol> sampleOdometerColumns(double val) {
  final v = val < 0 ? 0.0 : val;
  final fl = v.floor();
  final frac = v - fl;
  final s0 = fl.toString();
  final s1 = (fl + 1).toString();
  final len = math.max(s0.length, s1.length);
  final p0 = s0.padLeft(len);
  final p1 = s1.padLeft(len);
  return List.generate(len, (i) {
    final c0 = p0[i];
    final c1 = p1[i];
    return OdometerCol(c0, c1, c0 == c1 ? 0.0 : frac);
  });
}

/// Exact mobile `PlayerView.refreshSourceChip` (`PlayerView.kt:3634`) icons distinguishing YTM vs YT vs SC vs Local!
IconData trackSourceIcon(TrackSourceKind kind) => switch (kind) {
      TrackSourceKind.soundCloud => Icons.cloud_outlined,
      TrackSourceKind.local => Icons.folder_outlined,
      TrackSourceKind.yt => Icons.play_arrow_rounded,
      TrackSourceKind.ytm => Icons.play_circle_outline_rounded,
    };

class OdometerText extends StatefulWidget {
  final double value;
  final String suffix;
  final double fontSize;
  final FontWeight fontWeight;
  final double? suffixFontSize;
  final FontWeight suffixFontWeight;
  final Color color;
  final Color? suffixColor;

  const OdometerText({
    super.key,
    required this.value,
    this.suffix = '',
    this.fontSize = 12,
    this.fontWeight = FontWeight.w500,
    this.suffixFontSize,
    this.suffixFontWeight = FontWeight.w600,
    required this.color,
    this.suffixColor,
  });

  @override
  State<OdometerText> createState() => _OdometerTextState();
}

/// Snaps odometer drum target to a finite non-negative integer so fractional BPMs (e.g. 128.4)
/// NEVER freeze halfway between two digits!
double sanitizeOdometerTarget(double raw) =>
    (!raw.isFinite || raw <= 0.0) ? 0.0 : raw.roundToDouble();

class _OdometerTextState extends State<OdometerText>
    with SingleTickerProviderStateMixin {
  late double _target = sanitizeOdometerTarget(widget.value);
  late final AnimationController _ctrl = AnimationController.unbounded(
    vsync: this,
    value: _target,
  );

  @override
  void didUpdateWidget(covariant OdometerText oldWidget) {
    super.didUpdateWidget(oldWidget);
    final nextTarget = sanitizeOdometerTarget(widget.value);
    if ((nextTarget - _target).abs() >= 0.5) {
      _target = nextTarget;
      final cur = _ctrl.value.isFinite ? _ctrl.value : 0.0;
      if ((nextTarget - cur).abs() > 80 || cur < 1.0) {
        _ctrl.stop();
        _ctrl.value = nextTarget;
      } else {
        final v0 = _ctrl.velocity.isFinite
            ? _ctrl.velocity.clamp(-240.0, 240.0)
            : 0.0;
        _ctrl
            .animateWith(SpringSimulation(
              SonivaMotion.liquidSoft,
              cur,
              nextTarget,
              v0,
            ))
            .whenComplete(() {
          if (mounted && (_ctrl.value - _target).abs() < 0.05) {
            _ctrl.value = _target;
          }
        });
      }
    }
  }

  @override
  void dispose() {
    _ctrl.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    return AnimatedBuilder(
      animation: _ctrl,
      builder: (_, _) {
        final curVal = _ctrl.value.isFinite ? _ctrl.value : _target;
        final cols = math.max(
          2,
          math.max(
            _target.round().toString().length,
            curVal.clamp(0.0, 9999.0).round().toString().length,
          ),
        );
        final effSuffixSz = widget.suffixFontSize ?? (widget.fontSize * 0.85);
        final w = cols * widget.fontSize * 0.64 +
            widget.suffix.length * effSuffixSz * 0.62 +
            6;
        return RepaintBoundary(
          child: SizedBox(
            width: w,
            height: widget.fontSize * 1.38,
            child: CustomPaint(
              painter: _OdometerPainter(
                value: curVal,
                suffix: widget.suffix,
                fontSize: widget.fontSize,
                fontWeight: widget.fontWeight,
                suffixFontSize: effSuffixSz,
                suffixFontWeight: widget.suffixFontWeight,
                color: widget.color,
                suffixColor:
                    widget.suffixColor ?? widget.color.withValues(alpha: 0.8),
              ),
            ),
          ),
        );
      },
    );
  }
}

class _OdometerPainter extends CustomPainter {
  final double value;
  final String suffix;
  final double fontSize;
  final FontWeight fontWeight;
  final double suffixFontSize;
  final FontWeight suffixFontWeight;
  final Color color;
  final Color suffixColor;

  const _OdometerPainter({
    required this.value,
    required this.suffix,
    required this.fontSize,
    required this.fontWeight,
    required this.suffixFontSize,
    required this.suffixFontWeight,
    required this.color,
    required this.suffixColor,
  });

  @override
  void paint(Canvas canvas, Size size) {
    canvas.clipRect(Offset.zero & size);
    final cols = sampleOdometerColumns(value);
    final charW = fontSize * 0.62;
    final cy = size.height * 0.5;
    final drumR = fontSize * 0.72;
    double x = 2;
    double mainBaselineOffset = 0.0;
    bool hasBaseline = false;

    void drawChar(String ch, double cx, double y, double alpha) {
      if (ch == ' ' || alpha <= 0.02) return;
      final tp = TextPainter(
        text: TextSpan(
          text: ch,
          style: TextStyle(
            fontFamily: kFontMono,
            fontSize: fontSize,
            fontWeight: fontWeight,
            color: color.withValues(alpha: (color.a * alpha).clamp(0.0, 1.0)),
          ),
        ),
        textDirection: TextDirection.ltr,
      )..layout();
      if (!hasBaseline) {
        mainBaselineOffset =
            tp.computeDistanceToActualBaseline(TextBaseline.alphabetic) -
                tp.height * 0.5;
        hasBaseline = true;
      }
      tp.paint(canvas, Offset(cx - tp.width * 0.5, y - tp.height * 0.5));
      tp.dispose();
    }

    for (final c in cols) {
      final u = c.frac.clamp(0.0, 1.0);
      final a0 = 1.0 - u * u * (3 - 2 * u);
      final dy0 = -math.sin(u * math.pi * 0.5) * drumR;
      drawChar(c.lower, x + charW * 0.5, cy + dy0, a0);
      if (u > 0.01) {
        final rem = 1.0 - u;
        final a1 = 1.0 - rem * rem * (3 - 2 * rem);
        final dy1 = math.sin(rem * math.pi * 0.5) * drumR;
        drawChar(c.upper, x + charW * 0.5, cy + dy1, a1);
      }
      x += charW;
    }

    if (suffix.isNotEmpty) {
      final tp = TextPainter(
        text: TextSpan(
          text: suffix,
          style: TextStyle(
            fontFamily: kFontSans,
            fontSize: suffixFontSize,
            fontWeight: suffixFontWeight,
            color: suffixColor,
          ),
        ),
        textDirection: TextDirection.ltr,
      )..layout();
      final sufTop = hasBaseline && suffixFontSize < fontSize * 0.72
          ? (cy +
              mainBaselineOffset -
              tp.computeDistanceToActualBaseline(TextBaseline.alphabetic))
          : (cy - tp.height * 0.5);
      tp.paint(canvas, Offset(x + 2, sufTop));
      tp.dispose();
    }
  }

  @override
  bool shouldRepaint(covariant _OdometerPainter old) =>
      old.value != value ||
      old.color != color ||
      old.suffix != suffix ||
      (old.fontSize - fontSize).abs() > 0.05 ||
      (old.suffixFontSize - suffixFontSize).abs() > 0.05 ||
      old.fontWeight != fontWeight;
}

/// Mobile Soniva's `WavySeek` (`Widgets.kt`): animated sine wave + 6px thumb gap + separated loudness waveform!
/// Supports continuous `expandP` (`0.0` = sleek 2.8px PlayBar progress hairline -> `1.0` = full interactive WavySeek)!
class WavySeekBar extends StatefulWidget {
  final double progress;
  final double buffered;
  final bool playing;
  final bool showWaveform;
  final int waveformPos;
  final List<double>? peaks;
  final SonivaScheme cs;
  final double expandP;
  final ValueChanged<double?> onDrag;
  final ValueChanged<double> onSeek;

  const WavySeekBar({
    super.key,
    required this.progress,
    required this.buffered,
    required this.playing,
    required this.showWaveform,
    required this.waveformPos,
    required this.peaks,
    required this.cs,
    this.expandP = 1.0,
    required this.onDrag,
    required this.onSeek,
  });

  @override
  State<WavySeekBar> createState() => _WavySeekBarState();
}

/// Exact mobile `SeekWaveformRenderer.targetBaselineFrac` (`Widgets.kt:605`, unit-tested):
/// `0 = UPPER (上側のみ -> 0.80)`, `1 = LOWER (下側のみ -> 0.20)`, `2 = BOTH (両方 -> 0.59)`.
double targetWaveformBaselineFrac(int pos) => switch (pos) {
      0 => 0.80,
      1 => 0.20,
      _ => 0.59,
    };

/// Shared exact port of mobile `SeekWaveformRenderer.draw` (`Widgets.kt:620-735`) across ALL 4 Control themes
/// (Material pill bars, Solid denser bars, Lean razor-sharp bars, Everything Nothing dot-matrix LED columns w/ red peaks!).
void drawMobileSeekWaveform({
  required Canvas canvas,
  required double left,
  required double right,
  required double top,
  required double bottom,
  required double cy,
  required double progress,
  required double buffered,
  required List<double> peaks,
  required double upWeight,
  required double downWeight,
  required double bothWeight,
  required double vis,
  required Color activeColor,
  required Color inactiveColor,
  required double unitPx,
  double dragFrac = 0.0,
  double matW = 1.0,
  double solidW = 0.0,
  double leanW = 0.0,
  double evW = 0.0,
}) {
  if (vis <= 0.01 || peaks.isEmpty) return;
  final w = right - left;
  if (w <= 4.0) return;

  final pitch =
      math.max(1.5, (5.2 * matW + 3.9 * solidW + 2.7 * leanW + 7.4 * evW) * unitPx);
  final count = (w / pitch).round().clamp(18, evW > 0.5 ? 52 : 128);
  final step = w / count;
  final fillRatio = 0.62 * matW + 0.64 * solidW + 0.58 * leanW + 0.64 * evW;
  final barW = math.max(1.0 * unitPx, step * fillRatio);
  final cornerR = barW * (0.50 * matW + 0.42 * solidW + 0.50 * evW);
  final gap = (2.1 * matW + 1.5 * solidW + 0.85 * leanW + 2.2 * evW) * unitPx;

  final upAvail = math.max(1.5 * unitPx, cy - top - gap - 0.8 * unitPx);
  final downAvail = math.max(1.5 * unitPx, bottom - cy - gap - 0.8 * unitPx);
  final minBarH = 1.6 * unitPx;

  final playedBase = Color.lerp(
    activeColor,
    Colors.white,
    (0.52 * solidW + 0.82 * leanW).clamp(0.0, 1.0),
  )!;
  final unplayedAlpha =
      (0.24 * matW + 0.26 * solidW + 0.40 * leanW + 0.26 * evW).clamp(0.15, 0.50);
  final unplayedBase = Color.lerp(
    inactiveColor.withValues(alpha: unplayedAlpha),
    Colors.white.withValues(alpha: unplayedAlpha),
    (solidW + leanW).clamp(0.0, 1.0),
  )!;
  final bufferedBase = Color.lerp(unplayedBase, playedBase, 0.28)!;
  final lowerAlphaScale = lerpDouble(
    1.0,
    0.56 * matW + 0.50 * solidW + 0.42 * leanW + 0.52 * evW,
    bothWeight.clamp(0.0, 1.0),
  )!;
  final pLen = peaks.length;
  final paint = Paint()..style = PaintingStyle.fill;
  final dotMode = evW > 0.5;
  final dotR = math.max(1.45 * unitPx, step * 0.32);
  final dotPitchY = math.max(3.1 * unitPx, dotR * 2.35);

  for (int i = 0; i < count; i++) {
    final f = (i + 0.5) / count;
    final fPos = f * (pLen - 1);
    final lo = fPos.floor().clamp(0, pLen - 1);
    final hi = math.min(lo + 1, pLen - 1);
    final frac = fPos - lo;
    final amp = (peaks[lo] + (peaks[hi] - peaks[lo]) * frac).clamp(0.06, 1.0);
    final dragBoost = dragFrac > 0.01
        ? (() {
            final dist = (f - progress).abs();
            return dist < 0.07
                ? 1.0 + 0.14 * dragFrac * (1.0 - dist / 0.07)
                : 1.0;
          })()
        : 1.0;
    final playedMix = ((progress - (f - 0.5 / count)) * count).clamp(0.0, 1.0);
    final Color colBase;
    if (playedMix >= 0.99) {
      colBase = playedBase;
    } else if (playedMix <= 0.01) {
      colBase = f <= buffered ? bufferedBase : unplayedBase;
    } else {
      colBase = Color.lerp(
          f <= buffered ? bufferedBase : unplayedBase, playedBase, playedMix)!;
    }
    final baseA = (colBase.a * vis).clamp(0.0, 1.0);

    final bxL = left + i * step + (step - barW) * 0.5;
    final bxC = bxL + barW * 0.5;
    if (upWeight > 0.01) {
      final bh = math.min(
        upAvail,
        math.max(minBarH, upAvail * amp * dragBoost) * upWeight * vis,
      );
      if (bh > 0.5) {
        if (dotMode) {
          final dots = math.max(1, (bh / dotPitchY).floor());
          final aUp = (baseA * upWeight).clamp(0.0, 1.0);
          for (int d = 0; d < dots; d++) {
            final isRedPeak = playedMix >= 0.5 && d == dots - 1 && amp > 0.76;
            paint.color = (isRedPeak ? kNothingRed : colBase).withValues(alpha: aUp);
            canvas.drawCircle(
                Offset(bxC, cy - gap - dotR - d * dotPitchY), dotR, paint);
          }
        } else {
          paint.color = colBase.withValues(alpha: (baseA * upWeight).clamp(0.0, 1.0));
          final r = Rect.fromLTWH(bxL, cy - gap - bh, barW, bh);
          if (cornerR > 0.4) {
            canvas.drawRRect(
                RRect.fromRectAndRadius(r, Radius.circular(cornerR)), paint);
          } else {
            canvas.drawRect(r, paint);
          }
        }
      }
    }
    if (downWeight > 0.01) {
      final bh = math.min(
        downAvail,
        math.max(minBarH, downAvail * amp * dragBoost) * downWeight * vis,
      );
      if (bh > 0.5) {
        final aDn = (baseA * downWeight * lowerAlphaScale).clamp(0.0, 1.0);
        if (dotMode) {
          final dots = math.max(1, (bh / dotPitchY).floor());
          paint.color = colBase.withValues(alpha: aDn);
          for (int d = 0; d < dots; d++) {
            canvas.drawCircle(
                Offset(bxC, cy + gap + dotR + d * dotPitchY), dotR, paint);
          }
        } else {
          paint.color = colBase.withValues(alpha: aDn);
          final r = Rect.fromLTWH(bxL, cy + gap, barW, bh);
          if (cornerR > 0.4) {
            canvas.drawRRect(
                RRect.fromRectAndRadius(r, Radius.circular(cornerR)), paint);
          } else {
            canvas.drawRect(r, paint);
          }
        }
      }
    }
  }
}

class _WavySeekBarState extends State<WavySeekBar>
    with TickerProviderStateMixin {
  late final AnimationController _waveCtrl = AnimationController(
    vsync: this,
    duration: const Duration(milliseconds: 1400),
  );
  late final AnimationController _ampCtrl = AnimationController(
    vsync: this,
    duration: const Duration(milliseconds: 300),
    value: widget.playing ? 1 : 0,
  );
  late final AnimationController _glideCtrl = AnimationController.unbounded(
    vsync: this,
    value: widget.progress,
  );
  late final AnimationController _waveOnCtrl = AnimationController.unbounded(
    vsync: this,
    value: widget.showWaveform ? 1.0 : 0.0,
  );
  late final AnimationController _waveUpCtrl = AnimationController.unbounded(
    vsync: this,
    value: widget.waveformPos != 1 ? 1.0 : 0.0,
  );
  late final AnimationController _waveDnCtrl = AnimationController.unbounded(
    vsync: this,
    value: widget.waveformPos != 0 ? 1.0 : 0.0,
  );
  late final AnimationController _waveBothCtrl = AnimationController.unbounded(
    vsync: this,
    value: widget.waveformPos == 2 ? 1.0 : 0.0,
  );
  late final AnimationController _waveCyCtrl = AnimationController.unbounded(
    vsync: this,
    value: widget.showWaveform
        ? targetWaveformBaselineFrac(widget.waveformPos)
        : 0.50,
  );
  late final AnimationController _dragBoostCtrl = AnimationController(
    vsync: this,
    duration: const Duration(milliseconds: 160),
    value: 0.0,
  );
  bool _dragging = false;
  bool _hovered = false;
  bool _gliding = false;
  double _dragFrac = 0;
  // Predictive playhead filter: glides smoothly at 120-240Hz between backend 50ms IPC position ticks!
  late final PredictiveFilter _playheadFilter = PredictiveFilter(
    widget.progress,
    omega: 22.0,
    leadSec: 0.018,
    maxLeadDelta: 0.012,
    posEps: 0.00015,
    velEps: 0.0004,
  );
  Ticker? _playheadTicker;
  Duration _lastPlayheadElapsed = Duration.zero;

  void _ensurePlayheadTick() {
    _playheadTicker ??= createTicker((elapsed) {
      if (!mounted || _dragging || _gliding) {
        _playheadTicker?.stop();
        _lastPlayheadElapsed = Duration.zero;
        return;
      }
      final dt = _lastPlayheadElapsed == Duration.zero
          ? (1.0 / 90.0)
          : ((elapsed - _lastPlayheadElapsed).inMicroseconds / 1e6)
              .clamp(0.001, 0.032);
      _lastPlayheadElapsed = elapsed;
      final active = _playheadFilter.step(dt, clampMin: 0.0, clampMax: 1.0);
      _glideCtrl.value = _playheadFilter.value;
      if (!active) {
        _playheadTicker?.stop();
        _lastPlayheadElapsed = Duration.zero;
      }
    });
    if (!_playheadTicker!.isActive) {
      _lastPlayheadElapsed = Duration.zero;
      _playheadTicker!.start();
    }
  }

  bool get _needsWaveTick =>
      widget.playing &&
      widget.expandP > 0.18 &&
      widget.cs.ctrlStyle.mat > 0.02 &&
      !(widget.showWaveform && (widget.peaks?.isNotEmpty ?? false));

  void _syncWaveTick() {
    if (_needsWaveTick) {
      if (!_waveCtrl.isAnimating) _waveCtrl.repeat();
      if (_ampCtrl.status != AnimationStatus.completed &&
          _ampCtrl.status != AnimationStatus.forward) {
        _ampCtrl.forward();
      }
    } else {
      if (widget.expandP <= 0.18 ||
          (widget.showWaveform && (widget.peaks?.isNotEmpty ?? false))) {
        if (_waveCtrl.isAnimating) _waveCtrl.stop();
        _ampCtrl.value = widget.playing ? 1.0 : 0.0;
      } else {
        _ampCtrl.reverse().whenComplete(() {
          if (mounted && !_needsWaveTick && _waveCtrl.isAnimating) {
            _waveCtrl.stop();
          }
        });
      }
    }
  }

  @override
  void initState() {
    super.initState();
    _syncWaveTick();
  }

  void _springTo(AnimationController c, double target) {
    c.animateWith(
        SpringSimulation(SonivaMotion.spatialDefault, c.value, target, c.velocity));
  }

  void _syncWaveSprings() {
    final pos = widget.waveformPos;
    _springTo(_waveOnCtrl, widget.showWaveform ? 1.0 : 0.0);
    _springTo(_waveUpCtrl, pos != 1 ? 1.0 : 0.0);
    _springTo(_waveDnCtrl, pos != 0 ? 1.0 : 0.0);
    _springTo(_waveBothCtrl, pos == 2 ? 1.0 : 0.0);
    _springTo(
      _waveCyCtrl,
      widget.showWaveform ? targetWaveformBaselineFrac(pos) : 0.50,
    );
  }

  @override
  void didUpdateWidget(covariant WavySeekBar oldWidget) {
    super.didUpdateWidget(oldWidget);
    final oldWaveVisible =
        oldWidget.playing && oldWidget.expandP > 0.18 && !(oldWidget.showWaveform && (oldWidget.peaks?.isNotEmpty ?? false));
    if (oldWaveVisible != _needsWaveTick || widget.playing != oldWidget.playing) {
      _syncWaveTick();
    }
    if (widget.showWaveform != oldWidget.showWaveform ||
        widget.waveformPos != oldWidget.waveformPos) {
      _syncWaveSprings();
    }
    if (!_dragging && !_gliding) {
      final diff = (widget.progress - _playheadFilter.value).abs();
      // While collapsed in the PlayBar (`expandP < 0.05`), skip 120Hz predictive ticker completely
      // and only step when progress moves >= ~0.4px (cuts resting background repaints from 144Hz -> ~2Hz!).
      if (widget.expandP < 0.05) {
        _playheadTicker?.stop();
        _lastPlayheadElapsed = Duration.zero;
        if (!widget.playing || diff >= 0.0012 || widget.progress <= 0.0005 || widget.progress >= 0.9995) {
          _playheadFilter.snap(widget.progress);
          _glideCtrl.value = widget.progress;
        }
      } else if (!widget.playing || diff > 0.035) {
        // Large jump (track switch or seek > 3.5%) snaps cleanly; normal expanded playback predictively glides!
        _playheadFilter.snap(widget.progress);
        _glideCtrl.value = widget.progress;
        _playheadTicker?.stop();
      } else if ((widget.progress - _playheadFilter.target).abs() > 0.00005) {
        final needs = _playheadFilter.setTarget(
          widget.progress,
          DateTime.now().microsecondsSinceEpoch,
        );
        if (needs) _ensurePlayheadTick();
      }
    }
  }

  @override
  void dispose() {
    _playheadTicker?.dispose();
    _waveCtrl.dispose();
    _ampCtrl.dispose();
    _glideCtrl.dispose();
    _waveOnCtrl.dispose();
    _waveUpCtrl.dispose();
    _waveDnCtrl.dispose();
    _waveBothCtrl.dispose();
    _waveCyCtrl.dispose();
    _dragBoostCtrl.dispose();
    super.dispose();
  }

  double _fracFor(Offset local, double width) =>
      ((local.dx - 8.0) / (width - 16.0).clamp(1.0, double.infinity))
          .clamp(0.0, 1.0);

  @override
  Widget build(BuildContext context) {
    final ep = widget.expandP.clamp(0.0, 1.0);
    final interactive = ep > 0.65;
    final fullH = widget.showWaveform && (widget.peaks?.isNotEmpty ?? false)
        ? 54.0
        : 38.0;
    final h = lerpDouble(4.0, fullH, ep)!;
    return IgnorePointer(
      ignoring: !interactive,
      child: LayoutBuilder(
        builder: (_, box) => MouseRegion(
          cursor: _dragging
              ? SystemMouseCursors.grabbing
              : SystemMouseCursors.click,
          onEnter: (_) => setState(() => _hovered = true),
          onExit: (_) => setState(() => _hovered = false),
          child: GestureDetector(
            behavior: HitTestBehavior.opaque,
            onTapDown: (d) {
              final f = _fracFor(d.localPosition, box.maxWidth);
              _gliding = true;
              _glideCtrl
                  .animateWith(SpringSimulation(
                      SonivaMotion.spatialFast, _glideCtrl.value, f, 0))
                  .whenComplete(() {
                _gliding = false;
              });
              widget.onSeek(f);
            },
            onHorizontalDragStart: (d) {
              _gliding = false;
              _glideCtrl.stop();
              _dragBoostCtrl.forward();
              setState(() {
                _dragging = true;
                _dragFrac = _fracFor(d.localPosition, box.maxWidth);
              });
              widget.onDrag(_dragFrac);
            },
            onHorizontalDragUpdate: (d) {
              setState(() => _dragFrac = _fracFor(d.localPosition, box.maxWidth));
              widget.onDrag(_dragFrac);
            },
            onHorizontalDragEnd: (_) {
              final f = _dragFrac;
              _glideCtrl.value = f;
              _dragBoostCtrl.reverse();
              setState(() => _dragging = false);
              widget.onDrag(null);
              widget.onSeek(f);
            },
            onHorizontalDragCancel: () {
              _dragBoostCtrl.reverse();
              setState(() => _dragging = false);
              widget.onDrag(null);
            },
            child: RepaintBoundary(
              child: SizedBox(
                height: h,
                width: double.infinity,
                child: AnimatedBuilder(
                  animation: Listenable.merge([
                    _waveCtrl,
                    _ampCtrl,
                    _glideCtrl,
                    _waveOnCtrl,
                    _waveUpCtrl,
                    _waveDnCtrl,
                    _waveBothCtrl,
                    _waveCyCtrl,
                    _dragBoostCtrl,
                  ]),
                  builder: (_, _) => CustomPaint(
                    painter: _WavySeekPainter(
                      progress: _dragging ? _dragFrac : _glideCtrl.value,
                      buffered: widget.buffered,
                      phase: _waveCtrl.value * math.pi * 2,
                      amp: _dragging ? 0.0 : _ampCtrl.value,
                      expandP: ep,
                      dragging: _dragging,
                      dragBoost: _dragBoostCtrl.value,
                      hovered: _hovered,
                      waveOn: _waveOnCtrl.value.clamp(0.0, 1.0),
                      waveUp: _waveUpCtrl.value.clamp(0.0, 1.0),
                      waveDown: _waveDnCtrl.value.clamp(0.0, 1.0),
                      waveBoth: _waveBothCtrl.value.clamp(0.0, 1.0),
                      waveCyFrac: _waveCyCtrl.value.clamp(0.18, 0.82),
                      peaks: widget.peaks,
                      cs: widget.cs,
                    ),
                  ),
                ),
              ),
            ),
          ),
        ),
      ),
    );
  }
}

class _WavySeekPainter extends CustomPainter {
  final double progress;
  final double buffered;
  final double phase;
  final double amp;
  final double expandP;
  final bool dragging;
  final double dragBoost;
  final bool hovered;
  final double waveOn;
  final double waveUp;
  final double waveDown;
  final double waveBoth;
  final double waveCyFrac;
  final List<double>? peaks;
  final SonivaScheme cs;

  const _WavySeekPainter({
    required this.progress,
    required this.buffered,
    required this.phase,
    required this.amp,
    required this.expandP,
    required this.dragging,
    required this.dragBoost,
    required this.hovered,
    required this.waveOn,
    required this.waveUp,
    required this.waveDown,
    required this.waveBoth,
    required this.waveCyFrac,
    required this.peaks,
    required this.cs,
  });

  @override
  void paint(Canvas canvas, Size size) {
    final ep = expandP.clamp(0.0, 1.0);
    final pad = 8.0 * ep;
    final left = pad;
    final right = math.max(left + 8, size.width - pad);
    final span = right - left;
    final p = progress.clamp(0.0, 1.0);
    final thumbX = left + span * p;

    final ct = cs.ctrlStyle;
    final matW = ct.mat.clamp(0.0, 1.0);
    final solW = ct.sol.clamp(0.0, 1.0);
    final leanW = ct.lean.clamp(0.0, 1.0);
    final evW = ct.ev.clamp(0.0, 1.0);
    final dg = dragBoost.clamp(0.0, 1.0);
    final fgInk = cs.dark ? Colors.white : cs.onSurface;

    final detailT = ((ep - 0.18) / 0.72).clamp(0.0, 1.0);
    final detailSmooth = detailT * detailT * (3.0 - 2.0 * detailT);
    final hasPeaks = peaks != null && peaks!.isNotEmpty;
    final waveVis = hasPeaks ? (waveOn * detailSmooth).clamp(0.0, 1.0) : 0.0;
    final cy = lerpDouble(size.height * 0.5, size.height * waveCyFrac, waveVis)!;

    final activeCol = Color.lerp(
      cs.primary,
      fgInk,
      (0.78 * solW + 0.88 * leanW + 0.94 * evW).clamp(0.0, 1.0),
    )!;
    final fullInactCol = Color.lerp(
      cs.secondaryContainer.withValues(alpha: cs.dark ? 0.88 : 0.78),
      fgInk.withValues(alpha: (0.24 * solW + 0.28 * leanW + 0.24 * evW).clamp(0.20, 0.34)),
      (solW + leanW + evW).clamp(0.0, 1.0),
    )!;

    // 0) Exact mobile 4-theme loudness waveform bars / Nothing dot-matrix columns around baseline `cy`!
    if (waveVis > 0.01) {
      drawMobileSeekWaveform(
        canvas: canvas,
        left: left,
        right: right,
        top: 2.0,
        bottom: size.height - 2.0,
        cy: cy,
        progress: p,
        buffered: buffered.clamp(0.0, 1.0),
        peaks: peaks!,
        upWeight: waveUp,
        downWeight: waveDown,
        bothWeight: waveBoth,
        vis: waveVis,
        activeColor: activeCol,
        inactiveColor: fullInactCol,
        unitPx: 1.0,
        dragFrac: dg,
        matW: matW,
        solidW: solW,
        leanW: leanW,
        evW: evW,
      );
    }

    // 1) Exact mobile 4-theme baseline track (`Widgets.kt:990-1035`)
    final matStroke = lerpDouble(4.0, 2.2, waveVis)!;
    final solStroke = lerpDouble(5.8 + 2.4 * dg, 2.2 + 1.0 * dg, waveVis)!;
    const leanStroke = 1.4;
    final evStroke = lerpDouble(2.4 + 0.8 * dg, 1.6, waveVis)!;
    final fullStroke =
        matStroke * matW + solStroke * solW + leanStroke * leanW + evStroke * evW;
    final strokeW = lerpDouble(2.6, fullStroke, ep)!;
    final cap = (leanW > 0.5 && ep > 0.5) ? StrokeCap.butt : StrokeCap.round;
    final gap = 6.0 * detailSmooth * matW * (1.0 - 0.55 * waveVis);
    final activeEnd = math.max(left, thumbX - gap);
    final inactiveStart = math.min(right, thumbX + gap);

    final trackColor = Color.lerp(
      cs.onSurface.withValues(alpha: 0.15),
      fullInactCol,
      ep,
    )!;
    final trackPaint = Paint()
      ..style = PaintingStyle.stroke
      ..strokeWidth = strokeW
      ..strokeCap = cap
      ..color = trackColor;

    if (inactiveStart < right) {
      canvas.drawLine(Offset(inactiveStart, cy), Offset(right, cy), trackPaint);
      final bufX = left + span * buffered.clamp(p, 1.0);
      if (bufX > inactiveStart + 1) {
        canvas.drawLine(
          Offset(inactiveStart, cy),
          Offset(bufX, cy),
          Paint()
            ..style = PaintingStyle.stroke
            ..strokeWidth = strokeW
            ..strokeCap = cap
            ..color = activeCol.withValues(alpha: 0.34),
        );
      }
    }

    if (activeEnd > left + 0.5) {
      final activePaint = Paint()
        ..style = PaintingStyle.stroke
        ..strokeWidth = strokeW
        ..strokeCap = cap
        ..strokeJoin = StrokeJoin.round
        ..color = activeCol;
      // Material wave smoothly flattens in Solid, Lean, Everything, or when waveform is ON!
      final waveAmp = 3.2 * amp * detailSmooth * matW * (1.0 - 0.85 * waveVis);
      if (waveAmp > 0.15) {
        final path = Path();
        final steps = ((activeEnd - left) / 2.2).ceil().clamp(6, 440);
        for (int i = 0; i <= steps; i++) {
          final t = i / steps;
          final x = left + (activeEnd - left) * t;
          final env = math
              .min((x - left) / 12.0, (activeEnd - x) / 12.0)
              .clamp(0.0, 1.0);
          final y = cy + math.sin((x / 34.0) * math.pi * 2 - phase) * waveAmp * env;
          if (i == 0) {
            path.moveTo(x, y);
          } else {
            path.lineTo(x, y);
          }
        }
        canvas.drawPath(path, activePaint);
      } else {
        canvas.drawLine(Offset(left, cy), Offset(activeEnd, cy), activePaint);
      }
    }

    if (detailSmooth > 0.02) {
      // 4a) Material vertical pill thumb + end-stop dot
      final matA = detailSmooth * matW;
      if (matA > 0.02) {
        if (waveVis < 0.95) {
          canvas.drawCircle(
            Offset(right, cy),
            2.2 * matA,
            Paint()..color = activeCol.withValues(alpha: matA * (1.0 - waveVis)),
          );
        }
        final tw = dragging ? 2.2 : lerpDouble(2.0, 4.0, detailSmooth)!;
        final stdTh = dragging ? 30.0 : hovered ? 28.0 : 26.0;
        final wfTh = math.max(stdTh, size.height - 6.0);
        final th = lerpDouble(3.0, lerpDouble(stdTh, wfTh, waveVis)!, matA)!;
        final thumbCy = lerpDouble(cy, size.height * 0.5, waveVis)!;
        canvas.drawRRect(
          RRect.fromRectAndRadius(
            Rect.fromCenter(center: Offset(thumbX, thumbCy), width: tw, height: th),
            Radius.circular(tw * 0.5),
          ),
          Paint()..color = activeCol.withValues(alpha: matA),
        );
      }

      // 4b) Solid subtle drag glow dot (Apple Music sleek capsule)
      final solA = detailSmooth * solW;
      if (solA > 0.02 && (dg > 0.02 || hovered)) {
        final r = lerpDouble(4.2, 7.0, dg)!;
        canvas.drawCircle(
          Offset(thumbX, cy),
          r,
          Paint()..color = activeCol.withValues(alpha: solA * (hovered ? 0.65 : dg)),
        );
      }

      // 4c) Lean tall razor-thin vertical crosshair playhead (`Widgets.kt:1070`)
      final leanA = detailSmooth * leanW;
      if (leanA > 0.02) {
        final lw = lerpDouble(1.4, 2.2, dg)!;
        final leanTop = lerpDouble(cy - 13.5, 1.5, waveVis)!.clamp(1.0, size.height);
        final leanBot =
            lerpDouble(cy + 13.5, size.height - 1.5, waveVis)!.clamp(1.0, size.height);
        final midY = (leanTop + leanBot) * 0.5;
        final halfH = ((leanBot - leanTop) * 0.5) * leanA;
        canvas.drawRect(
          Rect.fromLTRB(thumbX - lw * 0.5, midY - halfH, thumbX + lw * 0.5, midY + halfH),
          Paint()..color = activeCol.withValues(alpha: leanA),
        );
      }

      // 4d) Everything crisp circular signal-red playhead dot (`#D71921`)
      final evA = detailSmooth * evW;
      if (evA > 0.02) {
        final dotR = lerpDouble(hovered ? 5.6 : 4.8, 7.0, dg)! * evA;
        canvas.drawCircle(
          Offset(thumbX, cy),
          dotR,
          Paint()..color = kNothingRed.withValues(alpha: evA),
        );
      }
    }
  }

  @override
  bool shouldRepaint(covariant _WavySeekPainter old) =>
      (old.progress - progress).abs() > 0.0004 ||
      (old.buffered - buffered).abs() > 0.001 ||
      (old.phase - phase).abs() > 0.004 ||
      (old.amp - amp).abs() > 0.004 ||
      (old.expandP - expandP).abs() > 0.001 ||
      old.dragging != dragging ||
      (old.dragBoost - dragBoost).abs() > 0.004 ||
      old.hovered != hovered ||
      (old.waveOn - waveOn).abs() > 0.002 ||
      (old.waveUp - waveUp).abs() > 0.002 ||
      (old.waveDown - waveDown).abs() > 0.002 ||
      (old.waveBoth - waveBoth).abs() > 0.002 ||
      (old.waveCyFrac - waveCyFrac).abs() > 0.002 ||
      !identical(old.peaks, peaks) ||
      old.cs.primary != cs.primary ||
      old.cs.secondaryContainer != cs.secondaryContainer ||
      old.cs.onSurface != cs.onSurface ||
      !old.cs.ctrlStyle.approxEq(cs.ctrlStyle);
}

/// M3 Expressive smooth spring-gliding Volume Slider matching `WavySeekBar`'s feel:
/// - Spring-gliding fill & vertical pill thumb on click, wheel scroll, and mute/unmute!
/// - Crisp 5px thumb gap separating active & inactive track, plus hover & drag thumb morph!
class SonivaSmoothVolumeSlider extends StatefulWidget {
  final double value;
  final SonivaScheme cs;
  final bool muted;
  final ValueChanged<double> onChanged;
  final ValueChanged<double>? onChangeEnd;

  const SonivaSmoothVolumeSlider({
    super.key,
    required this.value,
    required this.cs,
    this.muted = false,
    required this.onChanged,
    this.onChangeEnd,
  });

  @override
  State<SonivaSmoothVolumeSlider> createState() =>
      _SonivaSmoothVolumeSliderState();
}

class _SonivaSmoothVolumeSliderState extends State<SonivaSmoothVolumeSlider>
    with TickerProviderStateMixin {
  late final AnimationController _valCtrl = AnimationController.unbounded(
    vsync: this,
    value: widget.value.clamp(0.0, 1.0),
  );
  late final AnimationController _dragCtrl = AnimationController(
    vsync: this,
    duration: const Duration(milliseconds: 160),
    value: 0.0,
  );
  bool _dragging = false;
  bool _hovered = false;
  double _target = 0.0;
  late final PredictiveFilter _volFilter = PredictiveFilter(
    widget.value.clamp(0.0, 1.0),
    omega: 28.0,
    leadSec: 0.012,
    maxLeadDelta: 0.035,
    posEps: 0.0008,
    velEps: 0.004,
  );
  Ticker? _volTicker;
  Duration _lastVolElapsed = Duration.zero;

  void _ensureVolTick() {
    _volTicker ??= createTicker((elapsed) {
      if (!mounted || _dragging) {
        _volTicker?.stop();
        _lastVolElapsed = Duration.zero;
        return;
      }
      final dt = _lastVolElapsed == Duration.zero
          ? (1.0 / 90.0)
          : ((elapsed - _lastVolElapsed).inMicroseconds / 1e6)
              .clamp(0.001, 0.032);
      _lastVolElapsed = elapsed;
      final active = _volFilter.step(dt, clampMin: 0.0, clampMax: 1.0);
      _valCtrl.value = _volFilter.value;
      if (!active) {
        _volTicker?.stop();
        _lastVolElapsed = Duration.zero;
      }
    });
    if (!_volTicker!.isActive) {
      _lastVolElapsed = Duration.zero;
      _volTicker!.start();
    }
  }

  @override
  void initState() {
    super.initState();
    _target = widget.value.clamp(0.0, 1.0);
    _volFilter.snap(_target);
  }

  @override
  void didUpdateWidget(covariant SonivaSmoothVolumeSlider oldWidget) {
    super.didUpdateWidget(oldWidget);
    final next = widget.value.clamp(0.0, 1.0);
    if (!_dragging && (next - _target).abs() > 0.002) {
      _target = next;
      if (_volFilter.setTarget(next, DateTime.now().microsecondsSinceEpoch)) {
        _ensureVolTick();
      }
    }
  }

  double _fracFor(Offset local, double width) =>
      ((local.dx - 6.0) / (width - 12.0).clamp(1.0, double.infinity))
          .clamp(0.0, 1.0);

  @override
  void dispose() {
    _volTicker?.dispose();
    _valCtrl.dispose();
    _dragCtrl.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    return LayoutBuilder(
      builder: (_, box) => MouseRegion(
        cursor:
            _dragging ? SystemMouseCursors.grabbing : SystemMouseCursors.click,
        onEnter: (_) => setState(() => _hovered = true),
        onExit: (_) => setState(() => _hovered = false),
        child: GestureDetector(
          behavior: HitTestBehavior.opaque,
          onTapDown: (d) {
            final f = _fracFor(d.localPosition, box.maxWidth);
            _target = f;
            _valCtrl.animateWith(SpringSimulation(
              SonivaMotion.spatialFast,
              _valCtrl.value.clamp(0.0, 1.0),
              f,
              _valCtrl.velocity.clamp(-8.0, 8.0),
            ));
            widget.onChanged(f);
            widget.onChangeEnd?.call(f);
          },
          onHorizontalDragStart: (d) {
            final f = _fracFor(d.localPosition, box.maxWidth);
            _dragging = true;
            _target = f;
            _valCtrl.stop();
            _valCtrl.value = f;
            _dragCtrl.forward();
            widget.onChanged(f);
          },
          onHorizontalDragUpdate: (d) {
            final f = _fracFor(d.localPosition, box.maxWidth);
            _target = f;
            _valCtrl.value = f;
            widget.onChanged(f);
          },
          onHorizontalDragEnd: (_) {
            _dragging = false;
            _dragCtrl.reverse();
            widget.onChangeEnd?.call(_target);
          },
          onHorizontalDragCancel: () {
            _dragging = false;
            _dragCtrl.reverse();
            widget.onChangeEnd?.call(_target);
          },
          child: SizedBox(
            height: 36,
            width: double.infinity,
            child: AnimatedBuilder(
              animation: Listenable.merge([_valCtrl, _dragCtrl]),
              builder: (_, _) => CustomPaint(
                painter: _SmoothVolumePainter(
                  value: _valCtrl.value.clamp(0.0, 1.0),
                  dragT: _dragCtrl.value,
                  hovered: _hovered,
                  muted: widget.muted,
                  cs: widget.cs,
                ),
              ),
            ),
          ),
        ),
      ),
    );
  }
}

class _SmoothVolumePainter extends CustomPainter {
  final double value;
  final double dragT;
  final bool hovered;
  final bool muted;
  final SonivaScheme cs;

  const _SmoothVolumePainter({
    required this.value,
    required this.dragT,
    required this.hovered,
    required this.muted,
    required this.cs,
  });

  @override
  void paint(Canvas canvas, Size size) {
    const pad = 6.0;
    final left = pad;
    final right = math.max(left + 8.0, size.width - pad);
    final cy = size.height * 0.5;
    final thumbX = left + (right - left) * value;
    const strokeW = 4.6;
    final gap = lerpDouble(5.0, 6.0, dragT)!;
    final activeCol = muted ? cs.error : cs.signalAccent;
    final trackCol = cs.onSurface.withValues(alpha: 0.17);

    final inactiveStart = math.min(right, thumbX + gap);
    if (inactiveStart < right) {
      canvas.drawLine(
        Offset(inactiveStart, cy),
        Offset(right, cy),
        Paint()
          ..style = PaintingStyle.stroke
          ..strokeWidth = strokeW
          ..strokeCap = StrokeCap.round
          ..color = trackCol,
      );
      canvas.drawCircle(
        Offset(right, cy),
        1.8,
        Paint()..color = activeCol.withValues(alpha: 0.72),
      );
    }

    final activeEnd = math.max(left, thumbX - gap);
    if (activeEnd > left + 0.5) {
      canvas.drawLine(
        Offset(left, cy),
        Offset(activeEnd, cy),
        Paint()
          ..style = PaintingStyle.stroke
          ..strokeWidth = strokeW
          ..strokeCap = StrokeCap.round
          ..color = activeCol,
      );
    }

    // M3E vertical pill thumb matching WavySeekBar (squishes sleekly thinner & taller when dragging!)
    final tw = lerpDouble(hovered ? 4.2 : 3.8, 2.4, dragT)!;
    final th = lerpDouble(hovered ? 21.0 : 18.5, 24.0, dragT)!;
    canvas.drawRRect(
      RRect.fromRectAndRadius(
        Rect.fromCenter(center: Offset(thumbX, cy), width: tw, height: th),
        Radius.circular(tw * 0.5),
      ),
      Paint()..color = activeCol,
    );
  }

  @override
  bool shouldRepaint(covariant _SmoothVolumePainter old) =>
      old.value != value ||
      old.dragT != dragT ||
      old.hovered != hovered ||
      old.muted != muted ||
      old.cs != cs;
}

/// Exact `:core` `SpectrumParams` preset tiers & layout arrangement helpers (unit-tested).
const List<int> kSpectrumDensityPresets = [28, 48, 76];
const List<int> kSpectrumGapPresets = [25, 50, 75];
const List<int> kSpectrumHeightPresets = [45, 75, 100];
const List<int> kSpectrumOpacityPresets = [30, 55, 85];
const List<int> kSpectrumSmoothPresets = [15, 45, 80];

int nearestSpectrumPresetIndex(int value, List<int> presets) {
  int best = 0;
  int bestDist = (value - presets[0]).abs();
  for (int i = 1; i < presets.length; i++) {
    final d = (value - presets[i]).abs();
    if (d < bestDist) {
      bestDist = d;
      best = i;
    }
  }
  return best;
}

/// Arranges bass->treble bands according to `:core` `SpectrumLayout`:
/// `0` = 低音→高音 (Linear), `1` = 中央音圧 (Center energy), `2` = 左右対称 (Mirror).
List<double> arrangeSpectrumBands(List<double> raw, int layout) {
  final n = raw.length;
  if (n <= 1 || layout == 0) return raw;
  final out = List<double>.filled(n, 0.0);
  if (layout == 1) {
    final mid = (n - 1) * 0.5;
    final maxD = math.max(1.0, mid);
    for (int i = 0; i < n; i++) {
      final d = ((i - mid).abs() / maxD).clamp(0.0, 1.0);
      final srcIdx = (d * (n - 1)).round().clamp(0, n - 1);
      out[i] = raw[srcIdx];
    }
    return out;
  }
  // layout == 2: Left-right symmetric mirror (edges = bass, center = treble)
  final half = math.max(1, n ~/ 2);
  for (int i = 0; i < n; i++) {
    final distFromEdge = i < half ? i : (n - 1 - i);
    final f = (distFromEdge / math.max(1, half - 1)).clamp(0.0, 1.0);
    final srcIdx = (f * (n - 1)).round().clamp(0, n - 1);
    out[i] = raw[srcIdx];
  }
  return out;
}

/// 144 Hz GPU Audio Spectrum with full mobile customization (gap, smoothness, 3-frame motion trails).
class AudioSpectrumView extends StatefulWidget {
  final ValueListenable<TickFrame> tick;
  final Color color;
  final bool motionBlur;
  final int opacityPct;
  final int gapPct;
  final int smoothPct;

  const AudioSpectrumView({
    super.key,
    required this.tick,
    required this.color,
    required this.motionBlur,
    required this.opacityPct,
    this.gapPct = 50,
    this.smoothPct = 20,
  });

  @override
  State<AudioSpectrumView> createState() => _AudioSpectrumViewState();
}

class _AudioSpectrumViewState extends State<AudioSpectrumView>
    with SingleTickerProviderStateMixin {
  late final Ticker _ticker;
  final ValueNotifier<int> _frameN = ValueNotifier<int>(0);
  // Zero-allocation 4-slot Float64List ring buffer (rotates references instead of List.of() at 120Hz!)
  Float64List _live = Float64List(48);
  Float64List _t1 = Float64List(48);
  Float64List _t2 = Float64List(48);
  Float64List _t3 = Float64List(48);
  Duration _last = Duration.zero;

  @override
  void initState() {
    super.initState();
    _ticker = createTicker(_step);
    widget.tick.addListener(_onTickWake);
    if (widget.tick.value.playing) _ticker.start();
  }

  @override
  void didUpdateWidget(covariant AudioSpectrumView oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (oldWidget.tick != widget.tick) {
      oldWidget.tick.removeListener(_onTickWake);
      widget.tick.addListener(_onTickWake);
    }
    _onTickWake();
  }

  void _onTickWake() {
    if (widget.tick.value.playing && !_ticker.isActive) {
      _last = Duration.zero;
      _ticker.start();
    }
  }

  static Float64List _resample(Float64List src, int nextLen) {
    if (src.isEmpty || nextLen <= 0) return Float64List(math.max(0, nextLen));
    if (src.length == nextLen) return src;
    final out = Float64List(nextLen);
    final maxOld = math.max(1, src.length - 1).toDouble();
    final maxNew = math.max(1, nextLen - 1).toDouble();
    for (int i = 0; i < nextLen; i++) {
      final pos = (i / maxNew) * maxOld;
      final lo = pos.floor().clamp(0, src.length - 1);
      final hi = math.min(src.length - 1, lo + 1);
      final f = pos - lo;
      out[i] = src[lo] + (src[hi] - src[lo]) * f;
    }
    return out;
  }

  void _step(Duration elapsed) {
    final dt = _last == Duration.zero
        ? 1 / 120
        : ((elapsed - _last).inMicroseconds / 1e6).clamp(0.001, 0.04);
    _last = elapsed;
    final tk = widget.tick.value;
    final target = tk.spec;
    final n = target.isNotEmpty ? target.length : _live.length;
    if (_live.length != n) {
      _live = _resample(_live, n);
      _t1 = _resample(_t1, n);
      _t2 = _resample(_t2, n);
      _t3 = _resample(_t3, n);
    }
    if (widget.motionBlur) {
      final recycled = _t3;
      _t3 = _t2;
      _t2 = _t1;
      _t1 = recycled;
      _t1.setAll(0, _live);
    }
    final sm = (widget.smoothPct / 100.0).clamp(0.0, 1.0);
    final omega = lerpDouble(34.0, 5.5, sm)!;
    final k = 1.0 - math.exp(-omega * dt);
    bool any = false;
    for (int i = 0; i < n; i++) {
      final tgt = (tk.playing && i < target.length) ? target[i] : 0.0;
      final next = _live[i] + (tgt - _live[i]) * k;
      _live[i] = next < 0.001 ? 0.0 : next;
      if (_live[i] > 0.002 || (widget.motionBlur && _t3[i] > 0.002)) any = true;
    }
    _frameN.value = (_frameN.value + 1) & 0x7FFFFFFF;
    // Sleep ticker completely once paused & trails have settled to 0!
    if (!tk.playing && !any && _ticker.isActive) {
      _ticker.stop();
      _last = Duration.zero;
    }
  }

  @override
  void dispose() {
    widget.tick.removeListener(_onTickWake);
    _ticker.dispose();
    _frameN.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    return RepaintBoundary(
      child: CustomPaint(
        painter: _SpectrumPainter(
          repaint: _frameN,
          getBuffers: () => (_live, _t1, _t2, _t3),
          color: widget.color,
          motionBlur: widget.motionBlur,
          opacity: (widget.opacityPct / 100.0).clamp(0.15, 1.0),
          barWidthRatio:
              (1.0 - widget.gapPct.clamp(10, 85) / 100.0).clamp(0.15, 0.90),
        ),
      ),
    );
  }
}

/// Solves exact Porter-Duff `SrcOver` per-pass alphas `(a3, a2, a1, a0)` for 4 stacked full-bar
/// motion-blur layers so their combined opacity equals `targetAlpha` (base = motionBlur OFF!) within `< 1e-4`!
typedef SpectrumPassAlphas = ({double a3, double a2, double a1, double a0});

SpectrumPassAlphas solveMotionBlurPassAlphas(double targetAlpha) {
  final target = targetAlpha.clamp(0.0, 0.985);
  if (target <= 0.001) return (a3: 0.0, a2: 0.0, a1: 0.0, a0: 0.0);
  const w3 = 0.18;
  const w2 = 0.30;
  const w1 = 0.46;
  const w0 = 1.00;
  double lo = 0.0;
  double hi = 1.0;
  for (int iter = 0; iter < 16; iter++) {
    final mid = (lo + hi) * 0.5;
    final combined = 1.0 -
        (1.0 - mid * w3) *
            (1.0 - mid * w2) *
            (1.0 - mid * w1) *
            (1.0 - mid * w0);
    if (combined < target) {
      lo = mid;
    } else {
      hi = mid;
    }
  }
  final k = (lo + hi) * 0.5;
  return (a3: k * w3, a2: k * w2, a1: k * w1, a0: k * w0);
}

class _SpectrumPainter extends CustomPainter {
  final (Float64List, Float64List, Float64List, Float64List) Function()
      getBuffers;
  final Color color;
  final bool motionBlur;
  final double opacity;
  final double barWidthRatio;

  const _SpectrumPainter({
    required Listenable repaint,
    required this.getBuffers,
    required this.color,
    required this.motionBlur,
    required this.opacity,
    required this.barWidthRatio,
  }) : super(repaint: repaint);

  @override
  void paint(Canvas canvas, Size size) {
    final (live, t1, t2, t3) = getBuffers();
    if (live.isEmpty || size.width < 20) return;
    final n = live.length;
    final step = size.width / n;
    final bw = math.max(1.8, step * barWidthRatio);
    final maxH = size.height * 0.94;
    final paint = Paint();
    // Base target opacity (motionBlur OFF) — motionBlur ON solves exact Porter-Duff stacked ratios to match!
    final baseAlpha = (0.64 * opacity).clamp(0.0, 0.96);
    final tipCol = Color.lerp(color, Colors.white, 0.22)!;

    void drawFullPass(Float64List vals, double a, {double widthScale = 1.0, bool useGrad = false}) {
      if (a <= 0.002) return;
      final ew = bw * widthScale;
      final r = Radius.circular(ew * 0.5);
      if (useGrad) {
        paint.shader = LinearGradient(
          begin: Alignment.topCenter,
          end: Alignment.bottomCenter,
          stops: const [0.0, 0.52, 1.0],
          colors: [
            tipCol.withValues(alpha: (a * 1.06).clamp(0.0, 1.0)),
            color.withValues(alpha: a.clamp(0.0, 1.0)),
            color.withValues(alpha: (a * 1.02).clamp(0.0, 1.0)),
          ],
        ).createShader(Rect.fromLTWH(0, size.height - maxH, size.width, maxH));
      } else {
        paint.shader = null;
        paint.color = tipCol.withValues(alpha: a.clamp(0.0, 1.0));
      }
      for (int i = 0; i < vals.length; i++) {
        final v = vals[i];
        if (v <= 0.001) continue;
        final bh = math.max(2.0, v.clamp(0.0, 1.0) * maxH);
        final cx = i * step + step * 0.5;
        canvas.drawRRect(
          RRect.fromRectAndCorners(
            Rect.fromLTWH(cx - ew * 0.5, size.height - bh, ew, bh),
            topLeft: r,
            topRight: r,
          ),
          paint,
        );
      }
      paint.shader = null;
    }

    if (motionBlur) {
      final p = solveMotionBlurPassAlphas(baseAlpha);
      drawFullPass(t3, p.a3, widthScale: 1.14);
      drawFullPass(t2, p.a2, widthScale: 1.08);
      drawFullPass(t1, p.a1, widthScale: 1.03);
      drawFullPass(live, p.a0, useGrad: true);
    } else {
      drawFullPass(live, baseAlpha, useGrad: true);
    }
  }

  @override
  bool shouldRepaint(covariant _SpectrumPainter old) =>
      old.color != color ||
      old.motionBlur != motionBlur ||
      old.opacity != opacity ||
      old.barWidthRatio != barWidthRatio;
}

/// Exact mobile `LoadingIndicator` (`Widgets.kt`): M3 Expressive 7-shape continuous rotating morph!
class M3LoadingIndicator extends StatefulWidget {
  final double size;
  final bool contained;
  final SonivaScheme cs;

  const M3LoadingIndicator({
    super.key,
    this.size = 52,
    this.contained = false,
    required this.cs,
  });

  @override
  State<M3LoadingIndicator> createState() => _M3LoadingIndicatorState();
}

class _M3LoadingIndicatorState extends State<M3LoadingIndicator>
    with SingleTickerProviderStateMixin {
  late final Ticker _ticker;
  final ValueNotifier<double> _tN = ValueNotifier<double>(0.0);
  Duration _last = Duration.zero;

  @override
  void initState() {
    super.initState();
    _ticker = createTicker((d) {
      final dt = _last == Duration.zero
          ? 0.016
          : ((d - _last).inMicroseconds / 1e6).clamp(0.001, 0.05);
      _last = d;
      _tN.value += dt;
    })
      ..start();
  }

  @override
  void dispose() {
    _ticker.dispose();
    _tN.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    return RepaintBoundary(
      child: SizedBox(
        width: widget.size,
        height: widget.size,
        child: CustomPaint(
          painter: _M3LoadingPainter(
            tN: _tN,
            contained: widget.contained,
            cs: widget.cs,
          ),
        ),
      ),
    );
  }
}

class _M3LoadingPainter extends CustomPainter {
  final ValueNotifier<double> tN;
  final bool contained;
  final SonivaScheme cs;

  const _M3LoadingPainter({
    required this.tN,
    required this.contained,
    required this.cs,
  }) : super(repaint: tN);

  static double _shapeR(int idx, double a) {
    switch (idx % 7) {
      case 0:
        return 1.0 + 0.07 * math.cos(10 * a); // soft burst
      case 1:
        return 1.0 + 0.10 * math.cos(9 * a); // cookie 9
      case 2:
        return 1.0 + 0.09 * math.cos(5 * a); // pentagon
      case 3:
        final c = math.cos(a);
        final s = math.sin(a) / 0.62;
        return 1.0 / math.sqrt(c * c + s * s); // pill
      case 4:
        return 1.0 + 0.05 * math.cos(8 * a); // sunny
      case 5:
        return 1.0 + 0.13 * math.cos(4 * a); // cookie 4
      default:
        final c = math.cos(a);
        final s = math.sin(a) / 0.78;
        return 1.0 / math.sqrt(c * c + s * s); // oval
    }
  }

  @override
  void paint(Canvas canvas, Size size) {
    final t = tN.value;
    final cx = size.width * 0.5;
    final cy = size.height * 0.5;
    final st = cs.style;
    final matP = st.mat.clamp(0.0, 1.0);
    final solP = st.sol.clamp(0.0, 1.0);
    final grP = st.gr.clamp(0.0, 1.0);
    final evP = st.ev.clamp(0.0, 1.0);

    if (contained) {
      canvas.drawCircle(
        Offset(cx, cy),
        size.shortestSide * 0.5,
        Paint()..color = cs.primaryContainer,
      );
    }

    // 1) Material: 7-shape M3E rotating morph
    if (matP > 0.01) {
      const period = 0.65;
      final idx = (t / period).floor();
      final raw = (t % period) / period;
      final e = 1.0 - (1.0 - raw) * (1.0 - raw) * (1.0 + 2.2 * raw);
      final rot = t * 2.2 + idx * 0.6 + e * 0.8;
      final baseR = size.shortestSide * (contained ? 0.30 : 0.40);

      final path = Path();
      const steps = 64;
      for (int i = 0; i <= steps; i++) {
        final ang = i * 2 * math.pi / steps;
        final ra = _shapeR(idx, ang);
        final rb = _shapeR(idx + 1, ang);
        final r = baseR * (ra * (1.0 - e) + rb * e);
        final x = cx + r * math.cos(ang + rot);
        final y = cy + r * math.sin(ang + rot);
        if (i == 0) {
          path.moveTo(x, y);
        } else {
          path.lineTo(x, y);
        }
      }
      path.close();
      final col = contained ? cs.onPrimaryContainer : cs.primary;
      canvas.drawPath(path, Paint()..color = col.withValues(alpha: col.a * matP));
    }

    // 2) Solid: Apple 12-spoke activity spinner
    if (solP > 0.01) {
      final rOut = size.shortestSide * (contained ? 0.34 : 0.42);
      final rIn = rOut * 0.50;
      const spokes = 12;
      final head = (t * 10.0) % spokes;
      final sp = Paint()
        ..strokeWidth = math.max(1.8, size.shortestSide * 0.055)
        ..strokeCap = StrokeCap.round;
      for (int i = 0; i < spokes; i++) {
        final ang = (i / spokes) * 2.0 * math.pi;
        final dist = ((head - i) % spokes + spokes) % spokes;
        final a = (1.0 - dist / spokes).clamp(0.18, 1.0) * solP;
        sp.color = cs.onSurface.withValues(alpha: a);
        canvas.drawLine(
          Offset(cx + rIn * math.cos(ang), cy + rIn * math.sin(ang)),
          Offset(cx + rOut * math.cos(ang), cy + rOut * math.sin(ang)),
          sp,
        );
      }
    }

    // 3) Graphite: Sleek minimal arc indicator
    if (grP > 0.01) {
      final rad = size.shortestSide * (contained ? 0.30 : 0.36);
      final arcRect = Rect.fromCircle(center: Offset(cx, cy), radius: rad);
      final stroke = math.max(2.0, size.shortestSide * 0.06);
      final arcPaint = Paint()
        ..style = PaintingStyle.stroke
        ..strokeWidth = stroke
        ..strokeCap = StrokeCap.round
        ..color = cs.onSurfaceVariant.withValues(alpha: 0.18 * grP);
      canvas.drawArc(arcRect, 0, math.pi * 2, false, arcPaint);
      arcPaint.color = cs.primary.withValues(alpha: grP);
      final startRad = (t * 4.5) % (math.pi * 2);
      final sweepRad = (1.32 + 2.35 * (0.5 + 0.5 * math.sin(t * 3.1)));
      canvas.drawArc(arcRect, startRad, sweepRad, false, arcPaint);
    }

    // 4) Everything: Authentic Nothing 8-dot circular Glyph ring with signal-red leading dot
    if (evP > 0.01) {
      final ringR = size.shortestSide * (contained ? 0.28 : 0.34);
      final dotR = math.max(1.6, size.shortestSide * 0.068);
      const n = 8;
      final head = (t * 6.5) % n;
      final dp = Paint();
      for (int i = 0; i < n; i++) {
        final ang = (i / n) * 2.0 * math.pi - math.pi * 0.5;
        final dist = ((head - i) % n + n) % n;
        final tail = (1.0 - dist / (n * 0.82)).clamp(0.16, 1.0);
        final isLead = dist < 0.85;
        final col = isLead ? kNothingRed : cs.primary;
        dp.color = col.withValues(alpha: tail * evP);
        canvas.drawCircle(
          Offset(cx + ringR * math.cos(ang), cy + ringR * math.sin(ang)),
          dotR * (isLead ? 1.15 : 1.0),
          dp,
        );
      }
    }
  }

  @override
  bool shouldRepaint(covariant _M3LoadingPainter old) =>
      old.contained != contained ||
      old.cs.primary != cs.primary ||
      old.cs.primaryContainer != cs.primaryContainer ||
      !old.cs.style.approxEq(cs.style);
}

/// Mobile Soniva & Windows Installer's rotating scalloped M3 Expressive `MorphBlob`.
class MorphBlob extends StatefulWidget {
  final Color colorA;
  final Color colorB;
  final Color? rimColor;
  final int lobes;
  final double size;
  final Widget? child;

  const MorphBlob({
    super.key,
    required this.colorA,
    required this.colorB,
    this.rimColor,
    this.lobes = 10,
    this.size = 220,
    this.child,
  });

  @override
  State<MorphBlob> createState() => _MorphBlobState();
}

class _MorphBlobState extends State<MorphBlob>
    with SingleTickerProviderStateMixin {
  late final Ticker _ticker;
  final ValueNotifier<double> _tN = ValueNotifier<double>(0.0);
  Duration _last = Duration.zero;

  @override
  void initState() {
    super.initState();
    _ticker = createTicker((d) {
      final dt = _last == Duration.zero
          ? 0.016
          : ((d - _last).inMicroseconds / 1e6).clamp(0.001, 0.05);
      _last = d;
      _tN.value += dt;
    })
      ..start();
  }

  @override
  void dispose() {
    _ticker.dispose();
    _tN.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    return RepaintBoundary(
      child: SizedBox(
        width: widget.size,
        height: widget.size,
        child: CustomPaint(
          painter: _MorphBlobPainter(
            _tN,
            widget.colorA,
            widget.colorB,
            widget.rimColor,
            widget.lobes,
          ),
          child: Center(child: widget.child),
        ),
      ),
    );
  }
}

class _MorphBlobPainter extends CustomPainter {
  final ValueNotifier<double> tN;
  final Color a;
  final Color b;
  final Color? rim;
  final int lobes;
  const _MorphBlobPainter(this.tN, this.a, this.b, this.rim, this.lobes)
      : super(repaint: tN);

  @override
  void paint(Canvas canvas, Size size) {
    final t = tN.value;
    final cx = size.width * 0.5;
    final cy = size.height * 0.5;
    final base = math.min(size.width, size.height) * 0.43;
    final rot = t * 0.24;
    final w2 = 0.082 * (0.85 + 0.15 * math.sin(t * 0.9));
    final path = Path();
    const steps = 64;
    for (int i = 0; i <= steps; i++) {
      final ang = i * 2 * math.pi / steps;
      final r = base *
          (1 +
              w2 * math.cos(lobes * ang + t * 0.5) +
              0.025 * math.sin(3 * ang - t * 1.1));
      final x = cx + r * math.cos(ang + rot);
      final y = cy + r * math.sin(ang + rot);
      if (i == 0) {
        path.moveTo(x, y);
      } else {
        path.lineTo(x, y);
      }
    }
    path.close();
    final paint = Paint()
      ..shader = LinearGradient(
        begin: Alignment.topLeft,
        end: Alignment.bottomRight,
        colors: [a, b],
      ).createShader(Offset.zero & size);
    canvas.drawPath(path, paint);
    if (rim != null) {
      canvas.drawPath(
        path,
        Paint()
          ..style = PaintingStyle.stroke
          ..strokeWidth = 1.2
          ..color = rim!,
      );
    }
  }

  @override
  bool shouldRepaint(covariant _MorphBlobPainter old) =>
      old.a != a || old.b != b || old.rim != rim || old.lobes != lobes;
}

/// Smoothly animates responsive multi-column card grids on window resize:
/// cards glide smoothly into their new `(col, row, width)` slots instead of snapping!
class AnimatedResponsiveGrid extends StatelessWidget {
  final double maxWidth;
  final int columns;
  final double itemHeight;
  final double spacing;
  final double runSpacing;
  final List<Widget> children;

  const AnimatedResponsiveGrid({
    super.key,
    required this.maxWidth,
    required this.columns,
    required this.itemHeight,
    this.spacing = 10.0,
    this.runSpacing = 10.0,
    required this.children,
  });

  @override
  Widget build(BuildContext context) {
    final cols = math.max(1, columns);
    final rows = children.isEmpty ? 0 : (children.length + cols - 1) ~/ cols;
    final tileW =
        math.max(40.0, (maxWidth - (cols - 1) * spacing) / cols);
    final totalH = rows == 0
        ? 0.0
        : rows * itemHeight + (rows - 1) * runSpacing;

    return AnimatedContainer(
      duration: const Duration(milliseconds: 340),
      curve: SonivaMotion.sharpEnter,
      width: maxWidth,
      height: totalH,
      child: Stack(
        clipBehavior: Clip.none,
        children: [
          for (int i = 0; i < children.length; i++)
            AnimatedPositioned(
              key: ValueKey('grid_slot_$i'),
              duration: const Duration(milliseconds: 360),
              curve: SonivaMotion.sharpEnter,
              left: (i % cols) * (tileW + spacing),
              top: (i ~/ cols) * (itemHeight + runSpacing),
              width: tileW,
              height: itemHeight,
              child: children[i],
            ),
        ],
      ),
    );
  }
}

/// Continuous spring-animated layout pair transitioning smoothly between
/// side-by-side (`sideBySide == true`) and stacked (`sideBySide == false`) on window resize!
class AnimatedSplitPair extends StatefulWidget {
  final double maxWidth;
  final bool sideBySide;
  final double leftFraction;
  final double gap;
  final double sideHeight;
  final double stackedTopHeight;
  final double stackedBottomHeight;
  final Widget first;
  final Widget second;

  const AnimatedSplitPair({
    super.key,
    required this.maxWidth,
    required this.sideBySide,
    this.leftFraction = 0.62,
    this.gap = 18.0,
    required this.sideHeight,
    required this.stackedTopHeight,
    required this.stackedBottomHeight,
    required this.first,
    required this.second,
  });

  @override
  State<AnimatedSplitPair> createState() => _AnimatedSplitPairState();
}

class _AnimatedSplitPairState extends State<AnimatedSplitPair>
    with SingleTickerProviderStateMixin {
  late final AnimationController _ctrl = AnimationController.unbounded(
    vsync: this,
    value: widget.sideBySide ? 1.0 : 0.0,
  );

  @override
  void didUpdateWidget(covariant AnimatedSplitPair oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (widget.sideBySide != oldWidget.sideBySide) {
      _ctrl.animateWith(SpringSimulation(
        SonivaMotion.liquid,
        _ctrl.value,
        widget.sideBySide ? 1.0 : 0.0,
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
    return AnimatedBuilder(
      animation: _ctrl,
      builder: (_, _) {
        final t = _ctrl.value.clamp(0.0, 1.0);
        final w = math.max(120.0, widget.maxWidth);
        final gap = widget.gap;
        final sideLeftW = (w - gap) * widget.leftFraction;
        final sideRightW = math.max(40.0, w - gap - sideLeftW);

        final r1Side = Rect.fromLTWH(0, 0, sideLeftW, widget.sideHeight);
        final r2Side =
            Rect.fromLTWH(sideLeftW + gap, 0, sideRightW, widget.sideHeight);

        final r1Stack = Rect.fromLTWH(0, 0, w, widget.stackedTopHeight);
        final r2Stack = Rect.fromLTWH(
          0,
          widget.stackedTopHeight + gap,
          w,
          widget.stackedBottomHeight,
        );

        final r1 = Rect.lerp(r1Stack, r1Side, t)!;
        final r2 = Rect.lerp(r2Stack, r2Side, t)!;
        final totalH = math.max(r1.bottom, r2.bottom);

        return SizedBox(
          width: w,
          height: totalH,
          child: Stack(
            clipBehavior: Clip.none,
            children: [
              Positioned.fromRect(rect: r1, child: widget.first),
              Positioned.fromRect(rect: r2, child: widget.second),
            ],
          ),
        );
      },
    );
  }
}

/// Exact mobile Soniva scalloped brand icon (`SonivaLogoPaths` 108x108 cubic Bezier geometry).
/// Set `framed: false` (with `scallopColor: cs.primary, playColor: cs.onPrimary`) for the frameless accent-linked About mark!
class SonivaLogo extends StatelessWidget {
  final double size;
  final bool darkBg;
  final bool framed;
  final Color? scallopColor;
  final Color? playColor;

  const SonivaLogo({
    super.key,
    this.size = 22,
    this.darkBg = true,
    this.framed = true,
    this.scallopColor,
    this.playColor,
  });

  @override
  Widget build(BuildContext context) {
    return SizedBox(
      width: size,
      height: size,
      child: CustomPaint(
        painter: _SonivaLogoPainter(
          darkBg: darkBg,
          framed: framed,
          scallopColor: scallopColor ?? const Color(0xFFD6D6DE),
          playColor: playColor ?? const Color(0xFF0F0F12),
        ),
      ),
    );
  }
}

class _SonivaLogoPainter extends CustomPainter {
  final bool darkBg;
  final bool framed;
  final Color scallopColor;
  final Color playColor;

  const _SonivaLogoPainter({
    required this.darkBg,
    required this.framed,
    required this.scallopColor,
    required this.playColor,
  });

  static Path _buildScallopPath() => Path()
    ..moveTo(54, 30)
    ..cubicTo(57.5, 30, 59, 33.5, 62, 35)
    ..cubicTo(65, 36.5, 69, 35, 71, 38)
    ..cubicTo(73, 41, 71, 44.5, 72, 48)
    ..cubicTo(73, 51.5, 77, 53.5, 77, 57)
    ..cubicTo(77, 60.5, 73, 62, 71.5, 65)
    ..cubicTo(70, 68, 71.5, 72, 68.5, 74)
    ..cubicTo(65.5, 76, 62, 73.5, 58.5, 74)
    ..cubicTo(55, 74.5, 53, 78, 49.5, 77.5)
    ..cubicTo(46, 77, 45, 72.5, 42, 70.5)
    ..cubicTo(39, 68.5, 35, 69, 33.5, 65.5)
    ..cubicTo(32, 62, 35.5, 59.5, 35.5, 56)
    ..cubicTo(35.5, 52.5, 31.5, 49.5, 33, 46)
    ..cubicTo(34.5, 42.5, 38.5, 42.5, 40.5, 39.5)
    ..cubicTo(42.5, 36.5, 42, 32.5, 45.5, 31)
    ..cubicTo(49, 29.5, 50.5, 30, 54, 30)
    ..close();

  static Path _buildPlayPath() => Path()
    ..moveTo(49, 44)
    ..lineTo(49, 66)
    ..cubicTo(49, 67.5, 50.5, 68.3, 52, 67.5)
    ..lineTo(66.5, 56.6)
    ..cubicTo(67.6, 55.8, 67.6, 54.2, 66.5, 53.4)
    ..lineTo(52, 42.5)
    ..cubicTo(50.5, 41.7, 49, 42.5, 49, 44)
    ..close();

  static final Path _scallop = _buildScallopPath();
  static final Path _play = _buildPlayPath();

  @override
  void paint(Canvas canvas, Size size) {
    final w = size.width;
    final h = size.height;
    final minDim = math.min(w, h);

    if (framed) {
      final s = minDim / 72.0;
      canvas.save();
      canvas.scale(s, s);
      final bgR = RRect.fromRectAndRadius(
        const Rect.fromLTWH(0.8, 0.8, 70.4, 70.4),
        const Radius.circular(16),
      );
      canvas.drawRRect(
          bgR, Paint()..color = darkBg ? const Color(0xFF0F0F12) : const Color(0xFF18181D));
      canvas.drawRRect(
        bgR,
        Paint()
          ..style = PaintingStyle.stroke
          ..strokeWidth = 1.6
          ..color = const Color(0xFF2C2C34),
      );
      canvas.restore();
    }

    // Exact mobile transform: center (54.5, 53.75), span 48 in 108x108 icon space!
    final scale = minDim * (framed ? 0.72 : 0.94) / 48.0;
    canvas.save();
    canvas.translate(w * 0.5, h * 0.5);
    canvas.scale(scale, scale);
    canvas.translate(-54.5, -53.75);
    canvas.drawPath(_scallop, Paint()..color = scallopColor);
    canvas.drawPath(_play, Paint()..color = playColor);
    canvas.restore();
  }

  @override
  bool shouldRepaint(covariant _SonivaLogoPainter old) =>
      old.darkBg != darkBg ||
      old.framed != framed ||
      old.scallopColor != scallopColor ||
      old.playColor != playColor;
}

/// Mobile Speed Dial trailing 5-pip random shuffle tile.
class SpeedDialDice extends StatelessWidget {
  final Color bg;
  final Color pip;
  final double size;
  const SpeedDialDice({
    super.key,
    required this.bg,
    required this.pip,
    required this.size,
  });

  @override
  Widget build(BuildContext context) {
    return SizedBox(
      width: size,
      height: size,
      child: CustomPaint(painter: _DicePainter(bg, pip)),
    );
  }
}

class _DicePainter extends CustomPainter {
  final Color bg;
  final Color pip;
  const _DicePainter(this.bg, this.pip);

  @override
  void paint(Canvas canvas, Size size) {
    canvas.drawRRect(
      RRect.fromRectAndRadius(Offset.zero & size, const Radius.circular(14)),
      Paint()..color = bg,
    );
    final r = math.max(3.6, size.shortestSide * 0.072);
    final p = Paint()..color = pip;
    for (final (fx, fy) in const [
      (0.28, 0.28),
      (0.72, 0.28),
      (0.50, 0.50),
      (0.28, 0.72),
      (0.72, 0.72),
    ]) {
      canvas.drawCircle(Offset(size.width * fx, size.height * fy), r, p);
    }
  }

  @override
  bool shouldRepaint(covariant _DicePainter old) => old.bg != bg || old.pip != pip;
}

/// Click-and-drag looping marquee for long song titles (`TitleScrollMath`).
class DraggableMarquee extends StatefulWidget {
  final String text;
  final TextStyle style;
  final bool enabled;

  const DraggableMarquee({
    super.key,
    required this.text,
    required this.style,
    this.enabled = true,
  });

  @override
  State<DraggableMarquee> createState() => _DraggableMarqueeState();
}

class _DraggableMarqueeState extends State<DraggableMarquee>
    with SingleTickerProviderStateMixin {
  late final Ticker _ticker;
  final ValueNotifier<double> _offN = ValueNotifier<double>(0.0);
  TextPainter? _tp;
  String _tpText = '';
  TextStyle? _tpStyle;
  double _textW = 0;
  double _viewW = 0;
  bool _dragging = false;
  DateTime _resumeAt = DateTime.now().add(const Duration(seconds: 2));
  Duration _last = Duration.zero;
  static const double _gap = 48.0;

  @override
  void initState() {
    super.initState();
    _ticker = createTicker(_step);
  }

  static const TextHeightBehavior _kDescenderSafeHeight = TextHeightBehavior(
    applyHeightToFirstAscent: true,
    applyHeightToLastDescent: true,
  );

  TextPainter _ensurePainter(TextScaler scaler) {
    if (_tp == null || _tpText != widget.text || _tpStyle != widget.style) {
      _tp?.dispose();
      _tpText = widget.text;
      _tpStyle = widget.style;
      _tp = TextPainter(
        text: TextSpan(text: widget.text, style: widget.style),
        maxLines: 1,
        textDirection: TextDirection.ltr,
        textScaler: scaler,
        textHeightBehavior: _kDescenderSafeHeight,
      )..layout();
      _textW = _tp!.width;
    }
    return _tp!;
  }

  void _syncTicker(bool needsScroll) {
    final want = widget.enabled && needsScroll;
    if (want && !_ticker.isActive) {
      _last = Duration.zero;
      _ticker.start();
    } else if (!want && _ticker.isActive) {
      _ticker.stop();
      _last = Duration.zero;
    }
  }

  @override
  void didUpdateWidget(covariant DraggableMarquee oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (oldWidget.text != widget.text) {
      _offN.value = 0;
      _resumeAt = DateTime.now().add(const Duration(milliseconds: 1600));
    }
    if (!widget.enabled && _ticker.isActive) {
      _ticker.stop();
      _offN.value = 0;
    }
  }

  void _step(Duration elapsed) {
    final dt = _last == Duration.zero
        ? 0.016
        : ((elapsed - _last).inMicroseconds / 1e6).clamp(0.001, 0.05);
    _last = elapsed;
    if (!widget.enabled || _dragging || _textW <= _viewW + 2) return;
    if (DateTime.now().isBefore(_resumeAt)) return;
    final loopSpan = _textW + _gap;
    _offN.value = (_offN.value + 34.0 * dt) % loopSpan;
  }

  @override
  void dispose() {
    _ticker.dispose();
    _offN.dispose();
    _tp?.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    if (!widget.enabled) {
      _syncTicker(false);
      return Text(
        widget.text,
        maxLines: 1,
        overflow: TextOverflow.ellipsis,
        textHeightBehavior: _kDescenderSafeHeight,
        style: widget.style,
      );
    }
    final scaler = MediaQuery.textScalerOf(context);
    final tp = _ensurePainter(scaler);
    return LayoutBuilder(
      builder: (_, box) {
        _viewW = box.maxWidth;
        final needsScroll = _textW > _viewW + 2;
        _syncTicker(needsScroll);
        if (!needsScroll) {
          return Text(
            widget.text,
            maxLines: 1,
            softWrap: false,
            overflow: TextOverflow.visible,
            textHeightBehavior: _kDescenderSafeHeight,
            style: widget.style,
          );
        }
        final loopSpan = _textW + _gap;
        return MouseRegion(
          cursor:
              _dragging ? SystemMouseCursors.grabbing : SystemMouseCursors.grab,
          child: GestureDetector(
            onHorizontalDragStart: (_) => setState(() => _dragging = true),
            onHorizontalDragUpdate: (d) {
              var v = (_offN.value - d.delta.dx) % loopSpan;
              if (v < 0) v += loopSpan;
              _offN.value = v;
            },
            onHorizontalDragEnd: (_) {
              setState(() {
                _dragging = false;
                _resumeAt =
                    DateTime.now().add(const Duration(milliseconds: 3500));
              });
            },
            child: RepaintBoundary(
              child: ClipRect(
                child: SizedBox(
                  width: _viewW,
                  // +4px vertical clearance preserves descenders (`g`, `y`, `p`, `j`, `q`) during horizontal marquee!
                  height: tp.height + 4.0,
                  child: CustomPaint(
                    painter: _MarqueePainter(
                      tp: tp,
                      offN: _offN,
                      loopSpan: loopSpan,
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

class _MarqueePainter extends CustomPainter {
  final TextPainter tp;
  final ValueNotifier<double> offN;
  final double loopSpan;
  const _MarqueePainter({
    required this.tp,
    required this.offN,
    required this.loopSpan,
  }) : super(repaint: offN);

  @override
  void paint(Canvas canvas, Size size) {
    final offset = offN.value;
    tp.paint(canvas, Offset(-offset, 1.0));
    tp.paint(canvas, Offset(loopSpan - offset, 1.0));
  }

  @override
  bool shouldRepaint(covariant _MarqueePainter old) =>
      !identical(old.tp, tp) || old.loopSpan != loopSpan;
}

/// Seasonal Home shelf visual style matching `:core` `SeasonStyle`.
class SeasonVisual {
  final String tag;
  final Color bgStart;
  final Color bgEnd;
  final Color accent;
  const SeasonVisual(this.tag, this.bgStart, this.bgEnd, this.accent);
}

SeasonVisual? detectSeasonVisual(String title, bool dark) {
  final low = title.toLowerCase();
  if (low.contains('winter') ||
      title.contains('冬') ||
      title.contains('クリスマス') ||
      title.contains('雪')) {
    return dark
        ? const SeasonVisual('WINTER', Color(0xFF132238), Color(0xFF1D3352), Color(0xFF90CAF9))
        : const SeasonVisual('WINTER', Color(0xFFE3F2FD), Color(0xFFD2E7FA), Color(0xFF1565C0));
  }
  if (low.contains('spring') ||
      title.contains('春') ||
      title.contains('桜') ||
      title.contains('卒業')) {
    return dark
        ? const SeasonVisual('SPRING', Color(0xFF2D1924), Color(0xFF422234), Color(0xFFF48FB1))
        : const SeasonVisual('SPRING', Color(0xFFFCE4EC), Color(0xFFF8D3E0), Color(0xFFAD1457));
  }
  if (low.contains('summer') ||
      title.contains('夏') ||
      title.contains('海') ||
      title.contains('花火')) {
    return dark
        ? const SeasonVisual('SUMMER', Color(0xFF0E2C36), Color(0xFF174552), Color(0xFF4DD0E1))
        : const SeasonVisual('SUMMER', Color(0xFFE0F7FA), Color(0xFFC8EEF5), Color(0xFF006978));
  }
  if (low.contains('autumn') ||
      low.contains('fall') ||
      title.contains('秋') ||
      title.contains('紅葉')) {
    return dark
        ? const SeasonVisual('AUTUMN', Color(0xFF2F1D14), Color(0xFF482B1B), Color(0xFFFFB74D))
        : const SeasonVisual('AUTUMN', Color(0xFFFFF3E0), Color(0xFFFCE2C2), Color(0xFFBF360C));
  }
  return null;
}

/// Cached network artwork helper with optional `lowResUrl` for zero-flash instant transitions
/// + crisp fade & subtle scale-in animation on first network arrival!
class SonivaArt extends StatelessWidget {
  final String url;
  final String lowResUrl;
  final Map<String, String> headers;
  final double size;
  final double radius;
  final SonivaScheme cs;
  final bool animateLoad;
  /// Locks `Image.network(cacheWidth: ...)` across animated size changes (PlayBar <-> Now Playing morph)
  /// so Flutter NEVER drops the decoded texture mid-morph and flashes the grey music-note placeholder!
  final int? fixedCachePx;

  const SonivaArt({
    super.key,
    required this.url,
    this.lowResUrl = '',
    required this.headers,
    required this.size,
    required this.radius,
    required this.cs,
    this.animateLoad = true,
    this.fixedCachePx,
  });

  @override
  Widget build(BuildContext context) {
    final fallback = Container(
      width: size,
      height: size,
      decoration: BoxDecoration(
        color: cs.surfaceHighest,
        borderRadius: BorderRadius.circular(radius),
      ),
      alignment: Alignment.center,
      child: Icon(
        Icons.music_note_rounded,
        size: (size * 0.40).clamp(16.0, 44.0),
        color: cs.onSurfaceVariant.withValues(alpha: 0.55),
      ),
    );

    if (url.isEmpty && lowResUrl.isEmpty) return fallback;
    final dpr = MediaQuery.devicePixelRatioOf(context);
    final cachePx = fixedCachePx ?? (size * dpr).round().clamp(48, 768);
    final lowCachePx = fixedCachePx != null
        ? (fixedCachePx! ~/ 4).clamp(64, 160)
        : (cachePx ~/ 2).clamp(32, 256);
    return ClipRRect(
      borderRadius: BorderRadius.circular(radius),
      child: SizedBox(
        width: size,
        height: size,
        child: Stack(
          fit: StackFit.expand,
          children: [
            fallback,
            if (lowResUrl.isNotEmpty && lowResUrl != url)
              Image.network(
                lowResUrl,
                headers: headers,
                width: size,
                height: size,
                cacheWidth: lowCachePx,
                fit: BoxFit.cover,
                gaplessPlayback: true,
                errorBuilder: (_, _, _) => const SizedBox.shrink(),
              ),
            if (url.isNotEmpty)
              Image.network(
                url,
                headers: headers,
                width: size,
                height: size,
                cacheWidth: cachePx,
                fit: BoxFit.cover,
                gaplessPlayback: true,
                frameBuilder: (_, child, frame, sync) {
                  if (sync || !animateLoad) return child;
                  final loaded = frame != null;
                  return AnimatedOpacity(
                    opacity: loaded ? 1.0 : 0.0,
                    duration: const Duration(milliseconds: 240),
                    curve: SonivaMotion.sharpEnter,
                    child: AnimatedScale(
                      scale: loaded ? 1.0 : 0.94,
                      duration: const Duration(milliseconds: 260),
                      curve: SonivaMotion.sharpEnter,
                      child: child,
                    ),
                  );
                },
                errorBuilder: (_, _, _) => const SizedBox.shrink(),
              ),
          ],
        ),
      ),
    );
  }
}

/// Smooth Apple-style insert/remove animated list column for dynamic lists (e.g. Local folders & songs):
/// newly added items glide open (size + opacity + scale + soft blur-clear) and removed items collapse
/// smoothly in place without jarring snaps.
class AnimatedItemColumn<T> extends StatefulWidget {
  final List<T> items;
  final String Function(T item) keyOf;
  final Widget Function(BuildContext context, T item, int index) itemBuilder;
  final Duration duration;

  const AnimatedItemColumn({
    super.key,
    required this.items,
    required this.keyOf,
    required this.itemBuilder,
    this.duration = const Duration(milliseconds: 300),
  });

  @override
  State<AnimatedItemColumn<T>> createState() => _AnimatedItemColumnState<T>();
}

class _AnimatedEntry<T> {
  final String id;
  T item;
  final AnimationController ctrl;
  bool removing;

  _AnimatedEntry({
    required this.id,
    required this.item,
    required this.ctrl,
    this.removing = false,
  });
}

class _AnimatedItemColumnState<T> extends State<AnimatedItemColumn<T>>
    with TickerProviderStateMixin {
  final List<_AnimatedEntry<T>> _entries = [];

  @override
  void initState() {
    super.initState();
    for (final it in widget.items) {
      _entries.add(_AnimatedEntry<T>(
        id: widget.keyOf(it),
        item: it,
        ctrl: AnimationController(
          vsync: this,
          duration: widget.duration,
          value: 1.0,
        ),
      ));
    }
  }

  @override
  void didUpdateWidget(covariant AnimatedItemColumn<T> oldWidget) {
    super.didUpdateWidget(oldWidget);
    final nextIds = <String>{for (final it in widget.items) widget.keyOf(it)};
    final byId = <String, _AnimatedEntry<T>>{
      for (final e in _entries) e.id: e,
    };

    // Animate out removed entries in place
    for (final e in _entries) {
      if (!nextIds.contains(e.id) && !e.removing) {
        e.removing = true;
        e.ctrl.reverse().whenComplete(() {
          if (!mounted) return;
          final idx = _entries.indexOf(e);
          if (idx >= 0 && e.removing) {
            setState(() {
              _entries.removeAt(idx);
              e.ctrl.dispose();
            });
          }
        });
      }
    }

    // Reorder/update active items and animate newly inserted entries in smoothly
    final activeOrdered = <_AnimatedEntry<T>>[];
    for (final it in widget.items) {
      final id = widget.keyOf(it);
      final existing = byId[id];
      if (existing != null) {
        existing.item = it;
        if (existing.removing) {
          existing.removing = false;
          existing.ctrl.forward();
        }
        activeOrdered.add(existing);
      } else {
        final ctrl = AnimationController(
          vsync: this,
          duration: widget.duration,
          value: 0.0,
        );
        ctrl.forward();
        activeOrdered.add(_AnimatedEntry<T>(id: id, item: it, ctrl: ctrl));
      }
    }

    // Keep exiting items interleaved near their previous slots while animating out
    final merged = <_AnimatedEntry<T>>[];
    final placed = <String>{};
    int aIdx = 0;
    for (final old in _entries) {
      if (old.removing) {
        merged.add(old);
      } else {
        while (aIdx < activeOrdered.length &&
            placed.contains(activeOrdered[aIdx].id)) {
          aIdx++;
        }
        if (aIdx < activeOrdered.length) {
          final next = activeOrdered[aIdx++];
          placed.add(next.id);
          merged.add(next);
        }
      }
    }
    while (aIdx < activeOrdered.length) {
      final next = activeOrdered[aIdx++];
      if (placed.add(next.id)) merged.add(next);
    }

    _entries
      ..clear()
      ..addAll(merged);
  }

  @override
  void dispose() {
    for (final e in _entries) {
      e.ctrl.dispose();
    }
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    int liveIdx = 0;
    return Column(
      crossAxisAlignment: CrossAxisAlignment.stretch,
      mainAxisSize: MainAxisSize.min,
      children: [
        for (final entry in _entries)
          Builder(
            key: ValueKey('anim_row_${entry.id}'),
            builder: (ctx) {
              final curIdx = entry.removing ? -1 : liveIdx++;
              final child = widget.itemBuilder(
                ctx,
                entry.item,
                curIdx < 0 ? 0 : curIdx,
              );
              return AnimatedBuilder(
                animation: entry.ctrl,
                child: RepaintBoundary(child: child),
                builder: (_, w) {
                  final raw = entry.ctrl.value.clamp(0.0, 1.0);
                  final blurOn = MotionBlurConfig.enabledOf(context);
                  final t = const Cubic(0.20, 0.90, 0.25, 1.0).transform(raw);
                  final alpha = blurOn
                      ? t.clamp(0.0, 1.0)
                      : Curves.easeInOutCubic.transform(raw).clamp(0.0, 1.0);
                  final sigma = blurOn ? (4.0 * (1.0 - t)) : 0.0;
                  return IgnorePointer(
                    ignoring: entry.removing || t < 0.25,
                    child: ClipRect(
                      child: Align(
                        alignment: Alignment.topCenter,
                        heightFactor: t.clamp(0.0, 1.0),
                        child: Transform.scale(
                          scale: lerpDouble(0.96, 1.0, t)!,
                          alignment: Alignment.topCenter,
                          child: MotionBlurOpacity(
                            opacity: alpha,
                            blurSigma: sigma,
                            child: w,
                          ),
                        ),
                      ),
                    ),
                  );
                },
              );
            },
          ),
      ],
    );
  }
}
