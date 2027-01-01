import 'dart:async';
import 'dart:math' as math;
import 'dart:ui' as ui;
import 'dart:ui';

import 'package:flutter/foundation.dart';
import 'package:flutter/material.dart';
import 'package:flutter/physics.dart';
import 'package:flutter/rendering.dart';
import 'package:flutter/scheduler.dart';
import 'package:flutter/services.dart';

import 'engine.dart';
import 'models.dart';
import 'motion_kit.dart';
import 'screens.dart';

enum _PlayerPopup { output, bpm, quick, playlist }

const double kDockHeight = 64.0;
const double kDockBottomPad = 14.0;

double _smoothstep(double edge0, double edge1, double x) {
  final t = ((x - edge0) / (edge1 - edge0)).clamp(0.0, 1.0);
  return t * t * (3.0 - 2.0 * t);
}

// ============================================================================
// Pure Mobile `SolidBleed` Optical Edge-Stretch & Expand Morph Math (unit-tested)
// ============================================================================

/// Pure edge-strip fraction matching mobile `SolidBleed.stripFrac` (`Blur.kt:462`).
double solidStripFrac(
  double marginPx,
  double coverSide,
  double stretch,
  double minFrac,
  double maxFrac,
) {
  if (marginPx <= 0.5 || coverSide <= 1.0 || stretch <= 0.1) return minFrac;
  return ((marginPx / coverSide) / stretch).clamp(minFrac, maxFrac).toDouble();
}

/// Pure 1D affine map `[srcStart..srcEnd] -> [dstStart..dstEnd]` (mirrored for C0 edge continuity, `Blur.kt:468`).
({double scale, double translate}) solidAxisMap(
  double srcStart,
  double srcEnd,
  double dstStart,
  double dstEnd,
  bool mirrored,
) {
  final sSpan = math.max(1e-4, srcEnd - srcStart);
  final dSpan = dstEnd - dstStart;
  if (!mirrored) {
    final sc = dSpan / sSpan;
    return (scale: sc, translate: dstStart - srcStart * sc);
  }
  final sc = -dSpan / sSpan;
  return (scale: sc, translate: dstEnd - srcStart * sc);
}

/// Coordinated Solid PlayBar <-> Now Playing morph schedule (`Blur.kt:502-514`):
/// - Expanding jacket softens all 4 edges early (`p=0.14..0.68`) as stretched watercolor bleed blooms (`0.14..0.72`).
/// - Sharp Solid composite stays ambient-only (`bleedBlurMix=1`) until `p=0.88`, then hands off cleanly at `0.88..0.99` -> ZERO flicker or double-image!
class SolidExpandMorph {
  final double artEdgeFeatherPrimary;
  final double artEdgeFeatherSecondary;
  final double artSecondarySpan;
  final double bleedAlpha;
  final double bleedBlurMix;
  final double artHide;

  const SolidExpandMorph({
    required this.artEdgeFeatherPrimary,
    required this.artEdgeFeatherSecondary,
    required this.artSecondarySpan,
    required this.bleedAlpha,
    required this.bleedBlurMix,
    required this.artHide,
  });
}

SolidExpandMorph computeSolidExpandMorph(double expandP) {
  final p = expandP.clamp(0.0, 1.0);
  final f = _smoothstep(0.14, 0.68, p);
  final settle = _smoothstep(0.76, 0.98, p);
  return SolidExpandMorph(
    artEdgeFeatherPrimary: f,
    artEdgeFeatherSecondary: f,
    // Deep organic perpendicular melt (22% -> 18%) matching Tier-3 watercolor encroachment!
    artSecondarySpan: 0.22 - 0.04 * settle,
    bleedAlpha: _smoothstep(0.14, 0.72, p),
    bleedBlurMix: 1.0 - _smoothstep(0.88, 0.98, p),
    artHide: _smoothstep(0.90, 0.99, p),
  );
}

/// Shared 1:1 Solid artwork target box (unit-tested):
/// Keeps generous, balanced jacket size across Landscape & Portrait so resizing across `width == height`
/// NEVER shrinks the jacket unexpectedly, while Layer 3 renders it strictly 1:1 square on every frame!
Rect computeSolidArtRect(Size size, bool portrait) {
  final wf = math.max(1.0, size.width);
  final hf = math.max(1.0, size.height);
  if (portrait) {
    final side = math.min(wf, hf * 0.60);
    final artL =
        ((wf - side) * 0.5).clamp(0.0, math.max(0.0, wf - side)).toDouble();
    final cy = hf * 0.31;
    final artT =
        (cy - side * 0.5).clamp(0.0, math.max(0.0, hf - side)).toDouble();
    return Rect.fromLTWH(artL, artT, side, side);
  }
  final side = math.min(hf * 0.88, wf * 0.54);
  final cx = wf * 0.27;
  final cy = hf * 0.50;
  final artL =
      (cx - side * 0.5).clamp(0.0, math.max(0.0, wf - side)).toDouble();
  final artT =
      (cy - side * 0.5).clamp(0.0, math.max(0.0, hf - side)).toDouble();
  return Rect.fromLTWH(artL, artT, side, side);
}

/// Pure 2-pass separable edge-stretch helper (`pass1`: horizontal full-width stretch,
/// `pass2`: vertical full-height stretch of `pass1`), guaranteeing 100% C0 continuity across
/// ALL 4 edges AND ALL 4 corner quadrants (zero rectangular box cuts anywhere on canvas!).
void _paintMappedRect(
  Canvas canvas,
  ui.Image img,
  double sL,
  double sT,
  double sR,
  double sB,
  double dL,
  double dT,
  double dR,
  double dB,
  bool flipX,
  bool flipY, {
  double alpha = 1.0,
}) {
  if (dR - dL <= 0.5 || dB - dT <= 0.5) return;
  final mx = solidAxisMap(sL, sR, dL, dR, flipX);
  final my = solidAxisMap(sT, sB, dT, dB, flipY);
  final matrix = Float64List.fromList([
    mx.scale, 0, 0, 0,
    0, my.scale, 0, 0,
    0, 0, 1, 0,
    mx.translate, my.translate, 0, 1,
  ]);
  canvas.drawRect(
    Rect.fromLTRB(dL, dT, dR, dB),
    Paint()
      ..shader = ImageShader(img, TileMode.clamp, TileMode.clamp, matrix)
      ..filterQuality = FilterQuality.medium
      ..color = Colors.white.withValues(alpha: alpha.clamp(0.0, 1.0)),
  );
}

/// Single-pass 9-patch separable stretch (center + 4 edges + ALL 4 corners) with ZERO cut seams!
/// Crops 3% inward from source borders so built-in white/grey JPEG pillar borders never stretch into stripes!
void paintSolidEdgeStretched(
  Canvas canvas,
  ui.Image img,
  double wf,
  double hf,
  Rect art, {
  double alpha = 1.0,
}) {
  if (img.width <= 0 || img.height <= 0 || wf <= 1 || hf <= 1) return;
  final bw = img.width.toDouble();
  final bh = img.height.toDouble();
  final rawSq = math.min(bw, bh);
  final crop = rawSq * 0.035;
  final sq = math.max(1.0, rawSq - crop * 2.0);
  final sL = (bw - sq) * 0.5;
  final sT = (bh - sq) * 0.5;
  final sR = sL + sq;
  final sB = sT + sq;
  final side = math.max(1.0, art.width);

  final lf = solidStripFrac(art.left, side, 2.8, 0.06, 0.16);
  final rf = solidStripFrac(wf - art.right, side, 3.6, 0.10, 0.22);
  final tf = solidStripFrac(art.top, side, 2.8, 0.06, 0.16);
  final bf = solidStripFrac(hf - art.bottom, side, 3.6, 0.10, 0.22);

  final xSegs = <(double, double, double, double, bool)>[
    if (art.left > 0.5) (sL, sL + sq * lf, 0.0, art.left, true),
    (sL, sR, art.left, art.right, false),
    if (wf - art.right > 0.5) (sR - sq * rf, sR, art.right, wf, true),
  ];
  final ySegs = <(double, double, double, double, bool)>[
    if (art.top > 0.5) (sT, sT + sq * tf, 0.0, art.top, true),
    (sT, sB, art.top, art.bottom, false),
    if (hf - art.bottom > 0.5) (sB - sq * bf, sB, art.bottom, hf, true),
  ];

  // Exact separable 3x3 tensor product: every edge AND every corner quadrant shares identical UV along every boundary!
  for (final ys in ySegs) {
    for (final xs in xSegs) {
      _paintMappedRect(
        canvas,
        img,
        xs.$1,
        ys.$1,
        xs.$2,
        ys.$2,
        xs.$3,
        ys.$3,
        xs.$4,
        ys.$4,
        xs.$5,
        ys.$5,
        alpha: alpha,
      );
    }
  }
}

/// Pure dual-jacket Mix crossfade stage geometry mirroring mobile `CrossfadeStageMath` (unit-tested).
class CrossfadeStageLayout {
  final double dualSide;
  final double leftCX;
  final double rightCX;
  final double artCY;
  final double topChipBottom;
  final double labelTop;

  const CrossfadeStageLayout({
    required this.dualSide,
    required this.leftCX,
    required this.rightCX,
    required this.artCY,
    required this.topChipBottom,
    required this.labelTop,
  });
}

CrossfadeStageLayout computeCrossfadeStage({
  required double stageCX,
  required double stageTop,
  required double stageBot,
  required double stageW,
  double dualGap = 16.0,
  double topChipReserve = 36.0,
  double labelReserve = 48.0,
  double minSide = 74.0,
  double maxSide = 252.0,
}) {
  final stageH = math.max(minSide + topChipReserve + labelReserve, stageBot - stageTop);
  final availW = math.max(minSide, (stageW - dualGap) * 0.5);
  final availH = math.max(minSide, stageH - topChipReserve - labelReserve);
  final dualSide = math.min(availW, availH).clamp(minSide, maxSide).toDouble();
  final totalH = topChipReserve + dualSide + labelReserve;
  final blockTop = stageTop + math.max(0.0, (stageH - totalH) * 0.5);
  final dualArtTop = blockTop + topChipReserve;
  return CrossfadeStageLayout(
    dualSide: dualSide,
    leftCX: stageCX - dualGap * 0.5 - dualSide * 0.5,
    rightCX: stageCX + dualGap * 0.5 + dualSide * 0.5,
    artCY: dualArtTop + dualSide * 0.5,
    topChipBottom: dualArtTop - 8.0,
    labelTop: dualArtTop + dualSide + 10.0,
  );
}

/// Harmonizes outgoing (left) & incoming (right) jacket dominant colors for the Mix PlayBar gradient (unit-tested).
(Color left, Color right) buildMixPlayBarGradientColors(
  int outSeed,
  int inSeed, {
  required bool dark,
  required bool blur,
}) {
  Color tune(int argb) {
    final hsl = HSLColor.fromColor(Color(argb | 0xFF000000));
    final sat = hsl.saturation.clamp(0.32, 0.78);
    final light = dark
        ? hsl.lightness.clamp(0.18, 0.34)
        : hsl.lightness.clamp(0.76, 0.88);
    final base = HSLColor.fromAHSL(1.0, hsl.hue, sat, light).toColor();
    return base.withValues(alpha: blur ? 0.76 : 0.94);
  }

  return (tune(outSeed), tune(inSeed));
}

/// Computes the PlayBar incoming jacket rect during Mix crossfade (unit-tested):
/// - Entering/active (`xfActiveNow == true`): enters strictly FROM THE RIGHT EDGE (`origin.right + 12 -> rightRect.left`).
/// - Exiting (`xfActiveNow == false`): glides smoothly from `rightRect` -> `leftRect` to take the solo resting spot.
Rect computeMixPlayBarInArtRect(
  Rect origin,
  Rect leftRect,
  Rect rightRect,
  double xfBarVis,
  bool xfActiveNow,
) {
  final v = xfBarVis.clamp(0.0, 1.0);
  if (v <= 0.001) return leftRect;
  if (xfActiveNow) {
    final offRight = Rect.fromLTWH(
      origin.right + 12.0,
      rightRect.top,
      rightRect.width,
      rightRect.height,
    );
    return Rect.lerp(offRight, rightRect, Curves.easeOutCubic.transform(v))!;
  }
  return Rect.lerp(leftRect, rightRect, Curves.easeInOutCubic.transform(v))!;
}

/// Computes the Now Playing incoming jacket/meta center-X fly-in position from the right edge (unit-tested):
/// Uses Apple-style `easeOutQuart` deceleration driven by `xfVis` (not expand `p`) so expanding
/// PlayBar mid-crossfade still glides directly right->right while live transitions fly in gracefully!
double computeMixNowPlayingInFlyX({
  required double rightCX,
  required double stageRightEdge,
  required double dualSide,
  required double xfVis,
  required bool xfActiveNow,
}) {
  final v = xfVis.clamp(0.0, 1.0);
  if (!xfActiveNow || v >= 0.999) return rightCX;
  final startX = math.max(rightCX + 180.0, stageRightEdge + dualSide * 0.44);
  return lerpDouble(startX, rightCX, Curves.easeOutQuart.transform(v))!;
}

/// Computes the Now Playing outgoing (original) jacket's Apple-style glide from solo center -> left dual slot
/// on entry (`xfActiveNow == true`), and smooth leftward fade-out exit (`xfActiveNow == false`) (unit-tested).
({
  Rect rect,
  double radius,
  double alpha,
}) computeMixNowPlayingOutArtPose({
  required Rect singleFullTarget,
  required double rawFullArtRad,
  required CrossfadeStageLayout xfStage,
  required double fullOutSide,
  required double xfVis,
  required double xfProg,
  required bool xfActiveNow,
}) {
  final v = xfVis.clamp(0.0, 1.0);
  final dualLeftRect = Rect.fromCenter(
    center: Offset(xfStage.leftCX, xfStage.artCY),
    width: fullOutSide,
    height: fullOutSide,
  );
  if (xfActiveNow) {
    // Frame 0 (`v == 0`): starts at EXACT solo jacket rect & opacity 1.0 -> glides smoothly left!
    final ease = Curves.easeOutQuart.transform(v);
    final rect = Rect.lerp(singleFullTarget, dualLeftRect, ease)!;
    final radius = lerpDouble(rawFullArtRad, 22.0, ease)!;
    final dimTarget = lerpDouble(1.0, 0.58, xfProg.clamp(0.0, 1.0))!;
    final alpha = lerpDouble(1.0, dimTarget, ease)!.clamp(0.0, 1.0);
    return (rect: rect, radius: radius, alpha: alpha);
  }
  // Exiting crossfade: outgoing jacket glides gracefully further left while fading all the way to 0.0!
  final exitEase = Curves.easeInOutCubic.transform(v);
  final exitRect = Rect.fromCenter(
    center: Offset(xfStage.leftCX - 120.0 * (1.0 - exitEase), xfStage.artCY),
    width: fullOutSide * lerpDouble(0.90, 1.0, exitEase)!,
    height: fullOutSide * lerpDouble(0.90, 1.0, exitEase)!,
  );
  return (
    rect: exitRect,
    radius: 22.0,
    alpha: (0.58 * exitEase).clamp(0.0, 1.0),
  );
}

/// High-contrast 3-tab (`次に再生 / 歌詞 / 関連`) strip palette across all 4 Controls themes (unit-tested).
class StageStripPalette {
  final Color containerBg;
  final Color activePill;
  final Color activeFg;
  final Color inactiveFg;
  final bool useFrostedGlass;
  final bool useSoftBackdropBlur;
  final bool borderless;

  const StageStripPalette({
    required this.containerBg,
    required this.activePill,
    required this.activeFg,
    required this.inactiveFg,
    required this.useFrostedGlass,
    required this.useSoftBackdropBlur,
    required this.borderless,
  });
}

StageStripPalette computeStageStripPalette(SonivaScheme ps, bool blur) {
  final ct = ps.ctrlStyle;
  final fgInk = ps.dark ? Colors.white : ps.onSurface;
  final isSolid = ct.sol > 0.5;
  final isLean = ct.lean > 0.5;
  final isEv = ct.ev > 0.5;

  // NEVER pass translucent white (`fgInk@14%`) into `FrostedGlass` (which forces alpha -> 0.68 solid grey!).
  final leanBg = (ps.dark ? const Color(0xFF141418) : const Color(0xFFF3F3F7))
      .withValues(alpha: blur ? 0.46 : 0.76);
  final evBg = ps.dark ? const Color(0xFF0E0E0E) : Colors.white;
  final containerBg = isSolid
      ? Colors.transparent
      : Color.lerp(
          Color.lerp(ps.surfaceHigh, leanBg, ct.lean)!,
          evBg,
          ct.ev,
        )!;
  final activePill = Color.lerp(
    Color.lerp(
      ps.secondaryContainer,
      fgInk.withValues(alpha: 0.22),
      (ct.sol + ct.lean).clamp(0.0, 1.0),
    )!,
    ps.inverseSurface,
    ct.ev,
  )!;
  final activeFg = Color.lerp(
    Color.lerp(
      ps.onSecondaryContainer,
      fgInk,
      (ct.sol + ct.lean).clamp(0.0, 1.0),
    )!,
    ps.inverseOnSurface,
    ct.ev,
  )!;
  final inactiveFg = Color.lerp(
    ps.onSurface.withValues(alpha: 0.80),
    fgInk.withValues(alpha: 0.90),
    (ct.sol + ct.lean + ct.ev).clamp(0.0, 1.0),
  )!;

  return StageStripPalette(
    containerBg: containerBg,
    activePill: activePill,
    activeFg: activeFg,
    inactiveFg: inactiveFg,
    useFrostedGlass: !isSolid && !isLean && !isEv,
    useSoftBackdropBlur: isLean && blur,
    borderless: isSolid,
  );
}

/// Shared theme-aware colors for Output/BPM chips AND `ChipMorphPopup` so open/close has ZERO color flash!
class PlayerChipPalette {
  final Color outputFill;
  final Color outputFg;
  final Color bpmFill;
  final Color popupBg;
  final bool useBlur;

  const PlayerChipPalette({
    required this.outputFill,
    required this.outputFg,
    required this.bpmFill,
    required this.popupBg,
    required this.useBlur,
  });
}

PlayerChipPalette computePlayerChipPalette(SonivaScheme ps, bool blurPref) {
  final ct = ps.ctrlStyle;
  final evCtrl = ct.ev;
  final fgInk = ps.dark ? Colors.white : ps.onSurface;
  final outputFill = Color.lerp(
    Color.lerp(
      ps.secondaryContainer.withValues(alpha: 0.85),
      fgInk.withValues(alpha: 0.13),
      (ct.sol + ct.lean).clamp(0.0, 1.0),
    )!,
    ps.dark ? const Color(0xFF0E0E0E) : Colors.white,
    evCtrl,
  )!;
  final outputFg = Color.lerp(
    ps.onSecondaryContainer,
    ps.onSurface,
    (ct.sol + ct.lean + evCtrl).clamp(0.0, 1.0),
  )!;
  final bpmFill = Color.lerp(
    Color.lerp(
      ps.surfaceHigh.withValues(alpha: 0.85),
      fgInk.withValues(alpha: 0.13),
      (ct.sol + ct.lean).clamp(0.0, 1.0),
    )!,
    ps.dark ? const Color(0xFF0E0E0E) : Colors.white,
    evCtrl,
  )!;
  final popupBg = Color.lerp(
    ps.surfaceHigh,
    ps.dark ? const Color(0xFF101012) : Colors.white,
    evCtrl,
  )!;
  return PlayerChipPalette(
    outputFill: outputFill,
    outputFg: outputFg,
    bpmFill: bpmFill,
    popupBg: popupBg,
    useBlur: blurPref && evCtrl < 0.5,
  );
}

/// Exact mobile `JacketSwipeMath` port (`PlayerView.kt:162-186`, unit-tested):
/// - Material (`isMaterial == true`): expressive shrink (`0.92`/`0.88`), tilt (`dx/48 deg`), fade, and `0.85x` slide.
/// - Lean / Everything (`isMaterial == false`): crisp architectural `0.92x` horizontal slide only (`rot=0, alpha=1, scale=1`).
class JacketSwipePose {
  final double tx;
  final double rotRad;
  final double alpha;
  const JacketSwipePose(this.tx, this.rotRad, this.alpha);
}

JacketSwipePose computeJacketDragPose(
  double dx,
  double width, {
  bool isMaterial = true,
}) {
  final w = math.max(1.0, width);
  if (!isMaterial) {
    return JacketSwipePose(dx * 0.92, 0.0, 1.0);
  }
  final norm = dx.abs() / (w * 1.15);
  final alpha = (1.0 - norm).clamp(0.0, 1.0);
  return JacketSwipePose(
    dx * 0.85,
    (dx / 48.0) * (math.pi / 180.0),
    alpha,
  );
}

double jacketSwipeIncomingStartTx(int dir, double width, {required bool isMaterial}) {
  final w = math.max(1.0, width);
  return isMaterial ? dir * w * 0.65 : dir * w;
}

/// Pure helper matching mobile's unauthenticated Like protection (unit-tested).
bool canLikeSong(Song? song, AuthInfo auth) {
  if (song == null || song.isLocal) return false;
  return song.isSoundCloud ? auth.scLoggedIn : auth.ytmLoggedIn;
}

/// Pure active synced-lyric line resolver matching mobile `LrcParser.activeIndex` (unit-tested):
/// returns -1 before the first lyric starts so line 0 never highlights prematurely during the intro.
int findActiveLyricIndex(List<LyricLine> lines, int posMs) {
  if (lines.isEmpty || posMs < lines.first.s) return -1;
  int idx = 0;
  for (int i = lines.length - 1; i >= 0; i--) {
    if (posMs >= lines[i].s) {
      idx = i;
      break;
    }
  }
  return idx;
}

/// Shared dock layout metrics so PlayBar, Bottom Dock, Right-Zone hover push-aside, and Now Playing morph
/// all share 100% pixel-identical coordinates with ZERO overflow and ZERO interference with the Left Tab Zone!
class DockMetrics {
  final bool compact;
  final bool narrow;
  final bool showLabels;
  final double showLabelsP;
  final double narrowP;
  final double barContentReveal;
  final double volContentReveal;
  final double gap;
  final double tabSlotW;
  final double tabW;
  final double barW;
  final double volW;
  final double setW;
  final Rect tabRect;
  final Rect rightZoneRect;
  final Rect playbarRect;
  final Rect volRect;
  final Rect setRect;
  /// Push-aside visibility `[0..1]` for Right-Zone items (driven by identical blur+fade+scale curve as Tab label hide!).
  final double barPushVis;
  final double volPushVis;
  final double setPushVis;

  const DockMetrics({
    required this.compact,
    required this.narrow,
    required this.showLabels,
    required this.showLabelsP,
    required this.narrowP,
    required this.barContentReveal,
    required this.volContentReveal,
    required this.gap,
    required this.tabSlotW,
    required this.tabW,
    required this.barW,
    required this.volW,
    required this.setW,
    required this.tabRect,
    required this.rightZoneRect,
    required this.playbarRect,
    required this.volRect,
    required this.setRect,
    required this.barPushVis,
    required this.volPushVis,
    required this.setPushVis,
  });

  bool get ultra => narrow;
}

DockMetrics computeDockMetrics(
  Size win,
  bool showLabelsPref, {
  bool alwaysCompact = false,
  double barHoverP = 0.0,
  double volHoverP = 0.0,
  double expandP = 0.0,
}) {
  final compact = alwaysCompact || win.width < 920;
  final narrow = alwaysCompact || win.width < 770;
  final showLabels = showLabelsPref && !compact && !narrow;
  return _buildDockMetrics(
    win: win,
    showLabelsP: showLabels ? 1.0 : 0.0,
    compactP: compact ? 1.0 : 0.0,
    narrowP: narrow ? 1.0 : 0.0,
    barHoverP: narrow ? barHoverP : 0.0,
    volHoverP: narrow ? volHoverP : 0.0,
    expandP: expandP,
  );
}

DockMetrics _buildDockMetrics({
  required Size win,
  required double showLabelsP,
  required double compactP,
  required double narrowP,
  double barHoverP = 0.0,
  double volHoverP = 0.0,
  double expandP = 0.0,
}) {
  final sp = showLabelsP.clamp(0.0, 1.0);
  final cp = compactP.clamp(0.0, 1.0);
  final np = narrowP.clamp(0.0, 1.0);
  final bh = barHoverP.clamp(0.0, 1.0);
  final vh = volHoverP.clamp(0.0, 1.0);
  final ep = expandP.clamp(0.0, 1.0);

  final gap = lerpDouble(8.0, 6.0, np)!;
  final zoneGap = lerpDouble(8.0, 10.0, np)!;
  const setW = kDockHeight;
  const margin = 14.0;
  final availW = math.max(260.0, win.width - margin * 2.0);
  // In ultra-narrow portrait windows (< 420px), scale narrow icon slot gently so Left + Right zones NEVER overflow!
  final narrowSlotCap =
      ((availW - setW * 3.0 - gap * 2.0 - zoneGap - 16.0) / 3.0).clamp(40.0, 56.0);
  final baseSlotW = lerpDouble(66.0, 114.0, sp)!;
  final tabSlotW = lerpDouble(baseSlotW, narrowSlotCap, np)!;
  final tabW = tabSlotW * 3.0 + 16.0;

  // Resting Right Zone width in narrow mode = PlayBar(64) + gap + Vol(64) + gap + Set(64) = 204px!
  // Both hovered PlayBar and hovered Volume stay STRICTLY inside [rightZoneLeft .. rightZoneLeft + narrowRightRestW]
  // so PlayBar NEVER sticks out past the right edge of the Settings icon!
  final narrowRightRestW = kDockHeight * 3.0 + gap * 2.0;
  final restNarrowTotal = tabW + zoneGap + narrowRightRestW;
  final restNarrowStartX = math.max(margin, (win.width - restNarrowTotal) * 0.5);

  final normalBarW = lerpDouble(368.0, 276.0, cp)!;
  final expNarrowBarW = narrowRightRestW;
  final narrowBarW = lerpDouble(kDockHeight, expNarrowBarW, bh * (1.0 - ep))!;
  final barWAtRest = lerpDouble(normalBarW, narrowBarW, np)!;
  final barW = lerpDouble(barWAtRest, kDockHeight, ep)!;

  final expNarrowVolW = narrowRightRestW;
  final narrowVolW = lerpDouble(kDockHeight, expNarrowVolW, vh)!;
  final volW = lerpDouble(164.0, narrowVolW, np)!;

  final topY = math.max(0.0, win.height - kDockBottomPad - kDockHeight);

  // Normal/Wide centered coordinates (when not in narrow hover)
  final wideTotalW = tabW + zoneGap + barW + gap + volW + gap + setW;
  final wideStartX = math.max(margin, (win.width - wideTotalW) * 0.5);

  // Left Zone (`tabRect`) is 100% FIXED during narrow hover — ZERO movement, ZERO interference!
  final double tabX = lerpDouble(wideStartX, restNarrowStartX, np)!;
  final double rightZoneLeft = tabX + tabW + zoneGap;
  final double rightZoneW = math.max(narrowRightRestW, (win.width - margin) - rightZoneLeft);

  double barX = rightZoneLeft;
  double volX = barX + barW + gap;
  double setX = volX + volW + gap;

  double barPushVis = 1.0;
  double volPushVis = 1.0;
  double setPushVis = 1.0;

  // Strictly Right-Zone-only hover expansion in narrow mode (`Left Zone` NEVER moves,
  // and hidden Right-Zone neighbors stay stationary and simply blur+fade out in place -> ZERO sliding shift!):
  // - PlayBar hover is active only outside Now Playing (`1 - ep`).
  // - Volume hover stays active on BOTH normal tabs AND Now Playing (`ep = 1.0`)!
  final effBarH = (bh * np * (1.0 - ep)).clamp(0.0, 1.0);
  final effVolH = (vh * np).clamp(0.0, 1.0);
  if (effBarH > 0.005 || effVolH > 0.005) {
    final restBarX = rightZoneLeft;
    final restVolX = restBarX + kDockHeight + gap;
    final restSetX = restVolX + kDockHeight + gap;

    if (effBarH >= effVolH) {
      // Hovering PlayBar: expands rightward up to Settings right edge while Volume & Settings blur-fade in place!
      barX = restBarX;
      volX = lerpDouble(volX, restVolX, np)!;
      setX = lerpDouble(setX, restSetX, np)!;
      final fade = (1.0 - effBarH).clamp(0.0, 1.0);
      volPushVis = fade;
      setPushVis = fade;
    } else {
      // Hovering Volume (on normal tabs OR Player screen): expands across Right Zone while PlayBar/Collapse & Settings blur-fade in place!
      final targetVolX = rightZoneLeft +
          ((narrowRightRestW - expNarrowVolW) * 0.5).clamp(0.0, kDockHeight + gap);
      barX = lerpDouble(barX, restBarX, np)!;
      volX = lerpDouble(volX, lerpDouble(restVolX, targetVolX, vh)!, np)!;
      setX = lerpDouble(setX, restSetX, np)!;
      final fade = (1.0 - effVolH).clamp(0.0, 1.0);
      barPushVis = fade;
      setPushVis = fade;
    }
  }

  final tabRect = Rect.fromLTWH(tabX, topY, tabW, kDockHeight);
  final rightZoneRect = Rect.fromLTWH(rightZoneLeft, topY, rightZoneW, kDockHeight);
  final playbarRect = Rect.fromLTWH(barX, topY, barW, kDockHeight);
  final volRect = Rect.fromLTWH(volX, topY, volW, kDockHeight);
  final setRect = Rect.fromLTWH(setX, topY, setW, kDockHeight);

  final barReveal = lerpDouble(1.0, bh * (1.0 - ep), np)!.clamp(0.0, 1.0);
  final volReveal = lerpDouble(1.0, vh, np)!.clamp(0.0, 1.0);

  return DockMetrics(
    compact: cp >= 0.5,
    narrow: np >= 0.5,
    showLabels: sp >= 0.5,
    showLabelsP: sp,
    narrowP: np,
    barContentReveal: barReveal,
    volContentReveal: volReveal,
    gap: gap,
    tabSlotW: tabSlotW,
    tabW: tabW,
    barW: barW,
    volW: volW,
    setW: setW,
    tabRect: tabRect,
    rightZoneRect: rightZoneRect,
    playbarRect: playbarRect,
    volRect: volRect,
    setRect: setRect,
    barPushVis: barPushVis,
    volPushVis: volPushVis,
    setPushVis: setPushVis,
  );
}

Rect computePlaybarOriginRect(Size win, bool showLabelsPref) =>
    computeDockMetrics(win, showLabelsPref).playbarRect;

/// Deterministic continuous stage geometry shared by BOTH single-instance morphing parts
/// and full-only chrome so alignment is pixel-exact across `p ∈ [0..1]` and `d ∈ [0..1]` (unit-tested).
class PlayerStageLayout {
  final bool portrait;
  final double padH;
  final double padTop;
  final double padBot;
  final double stageTop;
  final double stageW;
  final double stageH;
  final double swipeZoneW;
  final double chipsVis;
  final double fullCtrlExtrasAlpha;
  final double actBtnSz;
  final double skipBtnSz;
  final double playBtnSz;
  final double skipGap;
  final double shufBtnSz;
  final Rect artRect;
  final Rect titleRect;
  final Rect actionsRect;
  final Rect chipsRect;
  final Rect seekRect;
  final Rect timeRect;
  final Rect transportRect;
  final Rect shuffleRect;
  final Rect repeatRect;
  final Rect errorRect;
  final Rect subTabPanelRect;

  const PlayerStageLayout({
    required this.portrait,
    required this.padH,
    required this.padTop,
    required this.padBot,
    required this.stageTop,
    required this.stageW,
    required this.stageH,
    required this.swipeZoneW,
    required this.chipsVis,
    required this.fullCtrlExtrasAlpha,
    required this.actBtnSz,
    required this.skipBtnSz,
    required this.playBtnSz,
    required this.skipGap,
    required this.shufBtnSz,
    required this.artRect,
    required this.titleRect,
    required this.actionsRect,
    required this.chipsRect,
    required this.seekRect,
    required this.timeRect,
    required this.transportRect,
    required this.shuffleRect,
    required this.repeatRect,
    required this.errorRect,
    required this.subTabPanelRect,
  });

  static PlayerStageLayout lerp(
      PlayerStageLayout a, PlayerStageLayout b, double t) {
    final tc = t.clamp(0.0, 1.0);
    if (tc <= 0.0005) return a;
    if (tc >= 0.9995) return b;
    return PlayerStageLayout(
      portrait: tc >= 0.5 ? b.portrait : a.portrait,
      padH: lerpDouble(a.padH, b.padH, tc)!,
      padTop: lerpDouble(a.padTop, b.padTop, tc)!,
      padBot: lerpDouble(a.padBot, b.padBot, tc)!,
      stageTop: lerpDouble(a.stageTop, b.stageTop, tc)!,
      stageW: lerpDouble(a.stageW, b.stageW, tc)!,
      stageH: lerpDouble(a.stageH, b.stageH, tc)!,
      swipeZoneW: lerpDouble(a.swipeZoneW, b.swipeZoneW, tc)!,
      chipsVis: lerpDouble(a.chipsVis, b.chipsVis, tc)!,
      fullCtrlExtrasAlpha:
          lerpDouble(a.fullCtrlExtrasAlpha, b.fullCtrlExtrasAlpha, tc)!,
      actBtnSz: lerpDouble(a.actBtnSz, b.actBtnSz, tc)!,
      skipBtnSz: lerpDouble(a.skipBtnSz, b.skipBtnSz, tc)!,
      playBtnSz: lerpDouble(a.playBtnSz, b.playBtnSz, tc)!,
      skipGap: lerpDouble(a.skipGap, b.skipGap, tc)!,
      shufBtnSz: lerpDouble(a.shufBtnSz, b.shufBtnSz, tc)!,
      artRect: Rect.lerp(a.artRect, b.artRect, tc)!,
      titleRect: Rect.lerp(a.titleRect, b.titleRect, tc)!,
      actionsRect: Rect.lerp(a.actionsRect, b.actionsRect, tc)!,
      chipsRect: Rect.lerp(a.chipsRect, b.chipsRect, tc)!,
      seekRect: Rect.lerp(a.seekRect, b.seekRect, tc)!,
      timeRect: Rect.lerp(a.timeRect, b.timeRect, tc)!,
      transportRect: Rect.lerp(a.transportRect, b.transportRect, tc)!,
      shuffleRect: Rect.lerp(a.shuffleRect, b.shuffleRect, tc)!,
      repeatRect: Rect.lerp(a.repeatRect, b.repeatRect, tc)!,
      errorRect: Rect.lerp(a.errorRect, b.errorRect, tc)!,
      subTabPanelRect: Rect.lerp(a.subTabPanelRect, b.subTabPanelRect, tc)!,
    );
  }
}

PlayerStageLayout computePlayerStageLayout({
  required Size size,
  required double drawerP,
  required bool showWaveform,
  bool? forcePortrait,
}) {
  final d = drawerP.clamp(0.0, 1.0);
  final portrait = forcePortrait ?? (size.height > size.width);
  final padH = size.width < 680 ? 22.0 : 32.0;
  const padTop = 46.0;
  const padBot = 92.0;
  final headerH = size.height < 640 ? 48.0 : 54.0;
  final stripH = size.height < 640 ? 50.0 : 56.0;
  final stageTop = padTop + headerH;
  final stageW = math.max(220.0, size.width - padH * 2);
  final stageH =
      math.max(200.0, size.height - padTop - padBot - headerH - stripH);

  if (portrait) {
    // Dynamically fit BOTH art AND controls strictly inside `[stageTop .. stageTop + stageH]`
    // so short vertical windows (e.g. 460x560) NEVER collide with the 3-tab strip or bottom dock!
    final vScale = ((stageH - 220.0) / 340.0).clamp(0.0, 1.0);
    final ctrlW = math.min(500.0, stageW);
    final ctrlL = (size.width - ctrlW) * 0.5;

    final titleH = lerpDouble(50.0, 66.0, vScale)!;
    final chipH = lerpDouble(28.0, 34.0, vScale)!;
    final effSeekH = showWaveform
        ? lerpDouble(34.0, 54.0, vScale)!
        : lerpDouble(28.0, 38.0, vScale)!;
    final gap1 = lerpDouble(4.0, 8.0, vScale)!;
    final gap2 = lerpDouble(4.0, 10.0, vScale)!;
    final transGap = lerpDouble(5.0, 12.0, vScale)!;
    final actBtnSz = lerpDouble(34.0, 40.0, vScale)!;

    double closedSkip = lerpDouble(40.0, 54.0, vScale)!;
    double closedPlay = lerpDouble(52.0, 78.0, vScale)!;
    double closedGap = lerpDouble(10.0, 16.0, vScale)!;
    double shufSz = lerpDouble(34.0, 44.0, vScale)!;
    final needRowW = closedSkip * 2 + closedPlay + closedGap * 2 + shufSz * 2 + 12.0;
    if (needRowW > ctrlW) {
      final hFit = (ctrlW / needRowW).clamp(0.66, 1.0);
      closedSkip *= hFit;
      closedPlay *= hFit;
      closedGap *= hFit;
      shufSz *= hFit;
    }

    final totalCtrlH =
        titleH + gap1 + chipH + gap2 + effSeekH + 2.0 + 18.0 + transGap + closedPlay;
    final availArtH = math.max(76.0, stageH - totalCtrlH - 10.0);
    final closedArtSz = math.min(stageW - 16.0, availArtH).clamp(76.0, 440.0);
    final upperH = math.max(closedArtSz, stageH - totalCtrlH - 10.0);
    final closedArt = Rect.fromCenter(
      center: Offset(size.width * 0.5, stageTop + upperH * 0.5),
      width: closedArtSz,
      height: closedArtSz,
    );
    final openArt = Rect.fromLTWH(padH, stageTop + 3.0, 54.0, 54.0);
    final artRect = Rect.lerp(closedArt, openArt, d)!;

    final ctrlTop = math.min(
      stageTop + upperH + 8.0,
      stageTop + math.max(0.0, stageH - totalCtrlH),
    );

    final actGroupW = actBtnSz * 3.0 + 8.0;
    final closedTitle =
        Rect.fromLTWH(ctrlL, ctrlTop, math.max(80.0, ctrlW - actGroupW), titleH);
    final openTitle = Rect.fromLTWH(
        padH + 68.0, stageTop + 3.0, math.max(80.0, stageW - 126.0), 54.0);
    final titleRect = Rect.lerp(closedTitle, openTitle, d)!;

    final actionsRect = Rect.fromLTWH(
      ctrlL + ctrlW - actBtnSz * 3.0,
      closedTitle.center.dy - actBtnSz * 0.5,
      actBtnSz * 3.0,
      actBtnSz,
    );
    final chipsRect =
        Rect.fromLTWH(ctrlL, closedTitle.bottom + gap1, ctrlW, chipH);
    final seekRect =
        Rect.fromLTWH(ctrlL, chipsRect.bottom + gap2, ctrlW, effSeekH);
    final timeRect = Rect.fromLTWH(ctrlL, seekRect.bottom + 2.0, ctrlW, 18.0);

    final closedTransW = closedSkip * 2 + closedPlay + closedGap * 2;
    final closedTrans = Rect.fromLTWH(
      ctrlL + (ctrlW - closedTransW) * 0.5,
      timeRect.bottom + transGap,
      closedTransW,
      closedPlay,
    );
    final openPlayRect =
        Rect.fromLTWH(size.width - padH - 44.0, stageTop + 8.0, 44.0, 44.0);
    final transportRect = Rect.lerp(closedTrans, openPlayRect, d)!;

    final shuffleRect = Rect.fromLTWH(
        ctrlL, closedTrans.center.dy - shufSz * 0.5, shufSz, shufSz);
    final repeatRect = Rect.fromLTWH(ctrlL + ctrlW - shufSz,
        closedTrans.center.dy - shufSz * 0.5, shufSz, shufSz);
    final errorRect =
        Rect.fromLTWH(ctrlL, closedTrans.bottom + 8.0, ctrlW, 32.0);
    final subTabPanelRect = Rect.fromLTWH(
        padH, stageTop + 72.0, stageW, math.max(120.0, stageH - 72.0));

    final extrasOut = 1.0 - _smoothstep(0.0, 0.36, d);
    return PlayerStageLayout(
      portrait: true,
      padH: padH,
      padTop: padTop,
      padBot: padBot,
      stageTop: stageTop,
      stageW: stageW,
      stageH: stageH,
      swipeZoneW: size.width,
      chipsVis: extrasOut,
      fullCtrlExtrasAlpha: extrasOut,
      actBtnSz: actBtnSz,
      skipBtnSz: lerpDouble(closedSkip, 0.0, d)!,
      playBtnSz: lerpDouble(closedPlay, 44.0, d)!,
      skipGap: lerpDouble(closedGap, 0.0, d)!,
      shufBtnSz: shufSz,
      artRect: artRect,
      titleRect: titleRect,
      actionsRect: actionsRect,
      chipsRect: chipsRect,
      seekRect: seekRect,
      timeRect: timeRect,
      transportRect: transportRect,
      shuffleRect: shuffleRect,
      repeatRect: repeatRect,
      errorRect: errorRect,
      subTabPanelRect: subTabPanelRect,
    );
  }

  // Landscape: continuous 2-stage mobile parity with full vertical & horizontal responsive fit
  // so narrow square/short landscape windows (e.g. 640x560) NEVER collide Shuffle/Prev or overflow!
  final gutter = size.width < 760 ? 22.0 : 40.0;
  final closedColW = (stageW - gutter) * 0.5;
  final openLeftW = (stageW - gutter) * 0.43;
  final rightPanelLeft = padH + openLeftW + gutter;
  final rightPanelW = math.max(180.0, size.width - padH - rightPanelLeft);

  final vScale = ((stageH - 210.0) / 170.0).clamp(0.0, 1.0);
  final seekH = showWaveform
      ? lerpDouble(38.0, 54.0, vScale)!
      : lerpDouble(30.0, 38.0, vScale)!;
  final closedArtSz =
      math.min(closedColW * 0.88, stageH * 0.90).clamp(160.0, 540.0);
  final openArtSz =
      math.min(openLeftW * 0.60, math.max(100.0, stageH - 270.0))
          .clamp(100.0, 240.0);

  // Keep Output / Source / BPM chips visible in Landscape even when Lyrics/Queue/Related are open.
  const chipsVis = 1.0;
  final closedCtrlW = math.min(540.0, closedColW);
  final openCtrlW = math.min(436.0, openLeftW);
  final ctrlW = lerpDouble(closedCtrlW, openCtrlW, d)!;

  final chipH = lerpDouble(lerpDouble(28.0, 34.0, vScale)!, 28.0, d)!;
  final chipGap = lerpDouble(lerpDouble(6.0, 10.0, vScale)!, 6.0, d)!;
  final titleH = lerpDouble(lerpDouble(52.0, 68.0, vScale)!, 52.0, d)!;
  final titleToChipGap = lerpDouble(lerpDouble(5.0, 8.0, vScale)!, 5.0, d)!;
  final transGap = lerpDouble(lerpDouble(6.0, 12.0, vScale)!, 6.0, d)!;

  double actBtnSz = lerpDouble(lerpDouble(34.0, 40.0, vScale)!, 32.0, d)!;
  double skipBtnSz = lerpDouble(lerpDouble(44.0, 54.0, vScale)!, 42.0, d)!;
  double playBtnSz = lerpDouble(lerpDouble(58.0, 78.0, vScale)!, 56.0, d)!;
  double skipGap = lerpDouble(lerpDouble(10.0, 16.0, vScale)!, 10.0, d)!;
  double shufBtnSz = lerpDouble(lerpDouble(36.0, 44.0, vScale)!, 34.0, d)!;

  // Guarantee Shuffle/Prev/Play/Next/Repeat NEVER collide horizontally on narrow Landscape windows!
  final needRowW = skipBtnSz * 2.0 + playBtnSz + skipGap * 2.0 + shufBtnSz * 2.0 + 16.0;
  if (needRowW > ctrlW) {
    final rowFit = (ctrlW / needRowW).clamp(0.58, 1.0);
    skipBtnSz *= rowFit;
    playBtnSz *= rowFit;
    skipGap *= rowFit;
    shufBtnSz *= rowFit;
  }
  if (actBtnSz * 3.0 + 88.0 > ctrlW) {
    actBtnSz = ((ctrlW - 88.0) / 3.0).clamp(26.0, actBtnSz);
  }

  final curCtrlH =
      titleH + titleToChipGap + chipH + chipGap + seekH + 2.0 + 18.0 + transGap + playBtnSz;

  final lArtRect = Rect.fromCenter(
    center: Offset(padH + closedColW * 0.5, stageTop + stageH * 0.5),
    width: closedArtSz,
    height: closedArtSz,
  );
  final openStackH = openArtSz + 10.0 + curCtrlH;
  final openTopY = stageTop + math.max(0.0, (stageH - openStackH) * 0.5);
  final loArtRect = Rect.fromCenter(
    center: Offset(padH + openLeftW * 0.5, openTopY + openArtSz * 0.5),
    width: openArtSz,
    height: openArtSz,
  );
  final artRect = Rect.lerp(lArtRect, loArtRect, d)!;

  final closedCtrlL =
      padH + closedColW + gutter + (closedColW - closedCtrlW) * 0.5;
  final closedCtrlTop = stageTop + math.max(0.0, (stageH - curCtrlH) * 0.5);

  // Extend the Landscape swipe fade-mask runway well to the RIGHT of the resting jacket
  // so the resting artwork is 100% opaque while right-swipes dissolve smoothly across a wide feather!
  final closedZoneW =
      math.min(size.width, math.max(lArtRect.right + 136.0, closedCtrlL + 56.0));
  final openZoneW =
      math.min(size.width, math.max(loArtRect.right + 120.0, rightPanelLeft + 32.0));
  final curLeftZoneW = lerpDouble(closedZoneW, openZoneW, d)!;

  final openCtrlL = padH + (openLeftW - openCtrlW) * 0.5;
  final openCtrlTop = math.min(
    loArtRect.bottom + 10.0,
    stageTop + math.max(0.0, stageH - curCtrlH),
  );

  final ctrlL = lerpDouble(closedCtrlL, openCtrlL, d)!;
  final ctrlTop = lerpDouble(closedCtrlTop, openCtrlTop, d)!;

  final actGroupW = actBtnSz * 3.0 + 8.0;
  final titleRect =
      Rect.fromLTWH(ctrlL, ctrlTop, math.max(80.0, ctrlW - actGroupW), titleH);
  final actionsRect = Rect.fromLTWH(
    ctrlL + ctrlW - actBtnSz * 3.0,
    titleRect.center.dy - actBtnSz * 0.5,
    actBtnSz * 3.0,
    actBtnSz,
  );
  final chipsRect =
      Rect.fromLTWH(ctrlL, titleRect.bottom + titleToChipGap, ctrlW, chipH);
  final seekTop = chipsRect.bottom + chipGap;
  final seekRect = Rect.fromLTWH(ctrlL, seekTop, ctrlW, seekH);
  final timeRect = Rect.fromLTWH(ctrlL, seekRect.bottom + 2.0, ctrlW, 18.0);
  final transW = skipBtnSz * 2.0 + playBtnSz + skipGap * 2.0;
  final transportRect = Rect.fromLTWH(
    ctrlL + (ctrlW - transW) * 0.5,
    timeRect.bottom + transGap,
    transW,
    playBtnSz,
  );
  final shuffleRect = Rect.fromLTWH(
    ctrlL,
    transportRect.center.dy - shufBtnSz * 0.5,
    shufBtnSz,
    shufBtnSz,
  );
  final repeatRect = Rect.fromLTWH(
    ctrlL + ctrlW - shufBtnSz,
    transportRect.center.dy - shufBtnSz * 0.5,
    shufBtnSz,
    shufBtnSz,
  );
  final errorRect =
      Rect.fromLTWH(ctrlL, transportRect.bottom + 8.0, ctrlW, 32.0);
  final subTabPanelRect =
      Rect.fromLTWH(rightPanelLeft, stageTop, rightPanelW, stageH);

  return PlayerStageLayout(
    portrait: false,
    padH: padH,
    padTop: padTop,
    padBot: padBot,
    stageTop: stageTop,
    stageW: stageW,
    stageH: stageH,
    swipeZoneW: curLeftZoneW,
    chipsVis: chipsVis,
    fullCtrlExtrasAlpha: 1.0,
    actBtnSz: actBtnSz,
    skipBtnSz: skipBtnSz,
    playBtnSz: playBtnSz,
    skipGap: skipGap,
    shufBtnSz: shufBtnSz,
    artRect: artRect,
    titleRect: titleRect,
    actionsRect: actionsRect,
    chipsRect: chipsRect,
    seekRect: seekRect,
    timeRect: timeRect,
    transportRect: transportRect,
    shuffleRect: shuffleRect,
    repeatRect: repeatRect,
    errorRect: errorRect,
    subTabPanelRect: subTabPanelRect,
  );
}

/// Exact mobile `ChipMorphPopup.applyMorphFrame` geometry (unit-tested):
/// Container Transform expanding seamlessly from the tapped chip (`anchorRect`) to `targetRect`,
/// with critically-damped close & outside-only dim scrim cutout!
class ChipPopupMorphFrame {
  final Rect cardRect;
  final double radius;
  final double scrimAlpha;
  final double shadowAlpha;
  final double bodyAlpha;
  final double bodyScale;
  final double bodyOffsetY;
  final double closeAlpha;

  const ChipPopupMorphFrame({
    required this.cardRect,
    required this.radius,
    required this.scrimAlpha,
    required this.shadowAlpha,
    required this.bodyAlpha,
    required this.bodyScale,
    required this.bodyOffsetY,
    required this.closeAlpha,
  });
}

ChipPopupMorphFrame computeChipPopupMorphFrame(
    double tRaw, Rect anchorRect, Rect targetRect) {
  final t = tRaw.clamp(0.0, 1.06);
  final tc = t.clamp(0.0, 1.0);
  final cardRect = Rect.fromLTRB(
    lerpDouble(anchorRect.left, targetRect.left, t)!,
    lerpDouble(anchorRect.top, targetRect.top, t)!,
    lerpDouble(anchorRect.right, targetRect.right, t)!,
    lerpDouble(anchorRect.bottom, targetRect.bottom, t)!,
  );
  final startRad = anchorRect.height * 0.5;
  final radius = lerpDouble(startRad, 28.0, tc)!;
  final bodyAlpha = ((tc - 0.18) / 0.62).clamp(0.0, 1.0);
  final bodyScale = lerpDouble(0.86, 1.0, tc)!;
  final bodyOffsetY = 10.0 * (1.0 - tc);
  final closeAlpha = ((tc - 0.35) / 0.55).clamp(0.0, 1.0);
  return ChipPopupMorphFrame(
    cardRect: cardRect,
    radius: radius,
    scrimAlpha: tc,
    shadowAlpha: tc,
    bodyAlpha: bodyAlpha,
    bodyScale: bodyScale,
    bodyOffsetY: bodyOffsetY,
    closeAlpha: closeAlpha,
  );
}

/// Persistent 2-entry GPU cache of off-screen composed `(blurOut, sharpOut)` SolidBleed images
/// so PlayBar <-> Now Playing morph NEVER flashes, flickers, or recomposes per frame!
class _SolidBleedPair {
  final ui.Image blurOut;
  final ui.Image sharpOut;
  const _SolidBleedPair(this.blurOut, this.sharpOut);
  void dispose() {
    blurOut.dispose();
    sharpOut.dispose();
  }
}

class _SolidBleedCache {
  static final Map<String, _SolidBleedPair> _cache = {};
  static final List<String> _order = [];
  static final Set<String> _inFlight = {};
  static final Map<String, Timer> _debounce = {};
  static final List<VoidCallback> _listeners = [];

  static int _arBucket(Size size) =>
      ((size.width / math.max(1.0, size.height)).clamp(0.42, 2.4) * 6).round();

  static String keyFor(String url, bool portrait, Size size) =>
      '$url|${portrait ? 'P' : 'L'}|${_arBucket(size)}';

  /// Returns exact match if cached, otherwise nearest cached aspect ratio for `(url, portrait)`
  /// (or opposite orientation if still loading) so window resize NEVER drops to a blocky fallback!
  static _SolidBleedPair? getBest(String url, bool portrait, Size size) {
    if (url.isEmpty) return null;
    final exact = _cache[keyFor(url, portrait, size)];
    if (exact != null) return exact;
    final wantPrefix = '$url|${portrait ? 'P' : 'L'}|';
    final targetBucket = _arBucket(size);
    _SolidBleedPair? bestSame;
    int bestDist = 1 << 30;
    _SolidBleedPair? bestAny;
    for (final entry in _cache.entries) {
      if (!entry.key.startsWith('$url|')) continue;
      bestAny ??= entry.value;
      if (entry.key.startsWith(wantPrefix)) {
        final b = int.tryParse(entry.key.substring(wantPrefix.length)) ?? targetBucket;
        final d = (b - targetBucket).abs();
        if (d < bestDist) {
          bestDist = d;
          bestSame = entry.value;
        }
      }
    }
    return bestSame ?? bestAny;
  }

  static void addListener(VoidCallback cb) {
    if (!_listeners.contains(cb)) _listeners.add(cb);
  }

  static void removeListener(VoidCallback cb) => _listeners.remove(cb);

  static void _notify() {
    for (final cb in List<VoidCallback>.of(_listeners)) {
      cb();
    }
  }

  static void clearIfNotEmpty() {
    if (_cache.isEmpty && _debounce.isEmpty) return;
    for (final t in _debounce.values) {
      t.cancel();
    }
    _debounce.clear();
    final oldPairs = List<_SolidBleedPair>.of(_cache.values);
    _cache.clear();
    _order.clear();
    _inFlight.clear();
    WidgetsBinding.instance.addPostFrameCallback((_) {
      for (final p in oldPairs) {
        p.dispose();
      }
    });
  }

  /// Resolves `url` and composes `(blurOut, sharpOut)` off-screen via cascaded zero-block Gaussian passes.
  /// Debounces rapid resize drags (`180ms`) when a cached pair is already on-screen -> ZERO GPU flushes mid-drag!
  static void ensure(
    String url,
    Map<String, String> headers,
    bool portrait,
    Size size, {
    bool immediate = false,
  }) {
    if (url.isEmpty || size.width < 60 || size.height < 60) return;
    final key = keyFor(url, portrait, size);
    if (_cache.containsKey(key) || _inFlight.contains(key)) return;

    // Debounce rapid resize drags whenever ANY cached pair for `url` already exists; new songs bake at 0ms!
    final hasAnyForUrl = !immediate && _cache.keys.any((k) => k.startsWith('$url|'));
    final slotKey = '$url|${portrait ? 'P' : 'L'}';
    _debounce[slotKey]?.cancel();
    void start() {
      _debounce.remove(slotKey);
      if (_cache.containsKey(key) || _inFlight.contains(key)) return;
      _inFlight.add(key);
      // Decode at exact SolidBleed canvas width (480px) -> saves ~44% transient decode RAM!
      final stream = ResizeImage(NetworkImage(url, headers: headers), width: 480)
          .resolve(const ImageConfiguration());
      late final ImageStreamListener listener;
      listener = ImageStreamListener(
        (ImageInfo info, bool _) {
          stream.removeListener(listener);
          unawaited(_composeFromSource(key, info.image, portrait, size));
        },
        onError: (_, _) {
          stream.removeListener(listener);
          _inFlight.remove(key);
        },
      );
      stream.addListener(listener);
    }

    if (hasAnyForUrl) {
      _debounce[slotKey] = Timer(const Duration(milliseconds: 180), start);
    } else {
      start();
    }
  }

  /// Cascaded zero-mosaic anisotropic Gaussian blur (every individual pass <= 9.5px so Skia NEVER blockifies!).
  static Future<ui.Image> _blurFullCanvas(
    ui.Image src,
    int cw,
    int ch,
    double sigmaX,
    double sigmaY, {
    bool boostSat = false,
  }) async {
    final rec = ui.PictureRecorder();
    final c = Canvas(rec);
    final bounds = Rect.fromLTWH(0, 0, cw.toDouble(), ch.toDouble());
    final paint = Paint()
      ..filterQuality = FilterQuality.medium
      ..imageFilter = buildSmoothAnisotropicBlur(
        sigmaX,
        sigmaY,
        boostSaturation: boostSat,
      );
    c.drawImageRect(
      src,
      Rect.fromLTWH(0, 0, src.width.toDouble(), src.height.toDouble()),
      bounds,
      paint,
    );
    final pic = rec.endRecording();
    final out = await pic.toImage(cw, ch);
    pic.dispose();
    return out;
  }

  /// Smooth 2-step downsampled blur for ultra-creamy deep aura (zero Skia coarse-mipmap mosaic blocks!).
  static Future<ui.Image> _blurDeepCream(
    ui.Image src,
    int cw,
    int ch,
    bool landscape,
  ) async {
    final dw = (cw * 0.5).round().clamp(96, 240);
    final dh = (ch * 0.5).round().clamp(96, 240);
    ui.Image? half;
    try {
      half = await _blurFullCanvas(
        src,
        dw,
        dh,
        landscape ? 16.0 : 12.0,
        landscape ? 12.0 : 16.0,
        boostSat: true,
      );
      return await _blurFullCanvas(
        half,
        cw,
        ch,
        landscape ? 14.0 : 10.5,
        landscape ? 10.5 : 14.0,
        boostSat: false,
      );
    } finally {
      half?.dispose();
    }
  }

  /// Applies a true 2D separable C1 smoothstep mask (BOTH X and Y simultaneously) so soft/sharp layers
  /// dissolve smoothly in EVERY direction including corners — NEVER leaking sharp stripes vertically or horizontally!
  static void _draw2DMaskedLayer(
    Canvas c,
    double wf,
    double hf,
    Rect maskBox, {
    required List<double> xStops,
    required List<Color> xColors,
    required List<double> yStops,
    required List<Color> yColors,
    required void Function(Canvas) drawContent,
  }) {
    final bounds = Rect.fromLTWH(0, 0, wf, hf);
    c.saveLayer(bounds, Paint());
    drawContent(c);
    c.drawRect(
      bounds,
      Paint()
        ..blendMode = BlendMode.dstIn
        ..shader = LinearGradient(
          begin: Alignment.centerLeft,
          end: Alignment.centerRight,
          stops: xStops,
          colors: xColors,
        ).createShader(maskBox),
    );
    c.drawRect(
      bounds,
      Paint()
        ..blendMode = BlendMode.dstIn
        ..shader = LinearGradient(
          begin: Alignment.topCenter,
          end: Alignment.bottomCenter,
          stops: yStops,
          colors: yColors,
        ).createShader(maskBox),
    );
    c.restore();
  }

  static Future<void> _composeFromSource(
    String key,
    ui.Image src,
    bool portrait,
    Size winSize,
  ) async {
    ui.Image? stretched;
    ui.Image? midBlur;
    ui.Image? softBlur;
    try {
      final landscape = !portrait;
      final aspect = (winSize.width / math.max(1.0, winSize.height)).clamp(0.42, 2.4);
      final int cw;
      final int ch;
      if (aspect >= 1.0) {
        cw = 480;
        ch = (480 / aspect).round().clamp(160, 480);
      } else {
        ch = 480;
        cw = (480 * aspect).round().clamp(160, 480);
      }
      final wf = cw.toDouble();
      final hf = ch.toDouble();
      final art = computeSolidArtRect(Size(wf, hf), portrait);

      // STEP 1: Stretch FIRST across the entire 3x3 separable tensor grid (center + 4 edges + ALL 4 corners!)
      //         so there is 0.0px seam anywhere on [0..wf, 0..hf]!
      final stRec = ui.PictureRecorder();
      final stCanvas = Canvas(stRec);
      paintSolidEdgeStretched(stCanvas, src, wf, hf, art);
      final stPic = stRec.endRecording();
      stretched = await stPic.toImage(cw, ch);
      stPic.dispose();

      // STEP 2: Cascaded zero-mosaic anisotropic Gaussian blurs -> ZERO Skia mipmap blocks!
      final blurOut = await _blurDeepCream(stretched, cw, ch, landscape);
      midBlur = await _blurFullCanvas(
        stretched,
        cw,
        ch,
        landscape ? 17.5 : 12.0,
        landscape ? 12.0 : 17.5,
        boostSat: true,
      );
      // Sigma 11.5 (cascaded zero-mosaic) dissolves any mirror-fold cusp at `art.left`/`art.right` cleanly!
      softBlur = await _blurFullCanvas(stretched, cw, ch, 11.5, 11.5);

      // STEP 3: Compose `sharpOut` from pure 2D-masked progressive focus tiers:
      //   blurOut (velvet aura) -> midBlur (directional pigment glow) -> softBlur (2D soft halo) -> live crisp 1:1 src!
      final sRec = ui.PictureRecorder();
      final sc = Canvas(sRec);
      sc.drawImage(blurOut, Offset.zero, Paint());

      // Tier 1: Mid directional pigment wash hugging the jacket & flowing organically across controls
      final midBox = landscape
          ? Rect.fromLTRB(
              0.0,
              math.max(0.0, art.top - art.height * 0.45),
              math.min(wf, art.right + (wf - art.right) * 0.85),
              math.min(hf, art.bottom + art.height * 0.45),
            )
          : Rect.fromLTRB(
              0.0,
              0.0,
              wf,
              math.min(hf, art.bottom + (hf - art.bottom) * 0.85),
            );
      _draw2DMaskedLayer(
        sc,
        wf,
        hf,
        midBox,
        xStops: landscape
            ? const [0.0, 0.14, 0.52, 0.78, 1.0]
            : const [0.0, 0.08, 0.92, 1.0],
        xColors: landscape
            ? const [
                Color(0xB8FFFFFF),
                Colors.white,
                Colors.white,
                Color(0x66FFFFFF),
                Colors.transparent,
              ]
            : const [
                Color(0xCCFFFFFF),
                Colors.white,
                Colors.white,
                Color(0xCCFFFFFF),
              ],
        yStops: landscape
            ? const [0.0, 0.18, 0.82, 1.0]
            : const [0.0, 0.14, 0.54, 0.80, 1.0],
        yColors: landscape
            ? const [
                Colors.transparent,
                Colors.white,
                Colors.white,
                Colors.transparent,
              ]
            : const [
                Color(0xB8FFFFFF),
                Colors.white,
                Colors.white,
                Color(0x66FFFFFF),
                Colors.transparent,
              ],
        drawContent: (c) => c.drawImage(midBlur!, Offset.zero, Paint()),
      );

      // Tier 2: Soft halo tightly around all 4 sides of `art` (2D smoothstep mask -> ZERO sharp edge leaks!)
      final softBox = Rect.fromLTRB(
        math.max(0.0, art.left - art.width * 0.16),
        math.max(0.0, art.top - art.height * 0.16),
        math.min(wf, art.right + art.width * (landscape ? 0.30 : 0.16)),
        math.min(hf, art.bottom + art.height * (landscape ? 0.16 : 0.30)),
      );
      _draw2DMaskedLayer(
        sc,
        wf,
        hf,
        softBox,
        xStops: landscape
            ? const [0.0, 0.20, 0.56, 0.80, 1.0]
            : const [0.0, 0.16, 0.84, 1.0],
        xColors: landscape
            ? const [
                Colors.transparent,
                Colors.white,
                Colors.white,
                Color(0x6BFFFFFF),
                Colors.transparent,
              ]
            : const [
                Colors.transparent,
                Colors.white,
                Colors.white,
                Colors.transparent,
              ],
        yStops: landscape
            ? const [0.0, 0.18, 0.82, 1.0]
            : const [0.0, 0.20, 0.56, 0.80, 1.0],
        yColors: landscape
            ? const [
                Colors.transparent,
                Colors.white,
                Colors.white,
                Colors.transparent,
              ]
            : const [
                Colors.transparent,
                Colors.white,
                Colors.white,
                Color(0x6BFFFFFF),
                Colors.transparent,
              ],
        drawContent: (c) => c.drawImage(softBlur!, Offset.zero, Paint()),
      );

      // NOTE: Crisp 1:1 artwork is intentionally rendered LIVE in Layer 3 (`singleJacket`) with 4-side feather
      // over this pure stretched watercolor `sharpOut` (blurOut + midBlur + softBlur) ->
      // ZERO aspect-ratio squish on window resize, ZERO expand/collapse handoff flicker, & exact mobile Solid blur-dissolve swipe!
      final sPic = sRec.endRecording();
      final sharpOut = await sPic.toImage(cw, ch);
      sPic.dispose();

      final prev = _cache.remove(key);
      _order.remove(key);
      _cache[key] = _SolidBleedPair(blurOut, sharpOut);
      _order.add(key);
      if (prev != null) {
        WidgetsBinding.instance.addPostFrameCallback((_) => prev.dispose());
      }
      // Keep strictly 2 cached SolidBleed pairs (current + next) to minimize GPU texture RAM!
      while (_order.length > 2) {
        final evict = _order.removeAt(0);
        final old = _cache.remove(evict);
        if (old != null) {
          WidgetsBinding.instance.addPostFrameCallback((_) => old.dispose());
        }
      }
      _notify();
    } catch (_) {
      // Ignore network/decode cancellation cleanly; fallback blurred backdrop remains visible.
    } finally {
      stretched?.dispose();
      midBlur?.dispose();
      softBlur?.dispose();
      _inFlight.remove(key);
    }
  }
}

class _SolidBleedCanvas extends CustomPainter {
  final _SolidBleedPair? prevPair;
  final _SolidBleedPair curPair;
  final double crossfadeP;
  final _SolidBleedPair? altOrientPair;
  final double altOrientMix;
  final double bleedAlpha;
  final double sharpMix;

  const _SolidBleedCanvas({
    this.prevPair,
    required this.curPair,
    this.crossfadeP = 1.0,
    this.altOrientPair,
    this.altOrientMix = 0.0,
    required this.bleedAlpha,
    required this.sharpMix,
  });

  void _paintPair(Canvas canvas, Size size, _SolidBleedPair pair, double a) {
    final effA = a.clamp(0.0, 1.0);
    if (effA <= 0.005) return;
    final dst = Offset.zero & size;
    final bSrc = Rect.fromLTWH(
        0, 0, pair.blurOut.width.toDouble(), pair.blurOut.height.toDouble());
    canvas.drawImageRect(
      pair.blurOut,
      bSrc,
      dst,
      Paint()
        ..filterQuality = FilterQuality.high
        ..color = Colors.white.withValues(alpha: effA),
    );
    final sm = (sharpMix * effA).clamp(0.0, 1.0);
    if (sm > 0.005) {
      final sSrc = Rect.fromLTWH(
          0, 0, pair.sharpOut.width.toDouble(), pair.sharpOut.height.toDouble());
      canvas.drawImageRect(
        pair.sharpOut,
        sSrc,
        dst,
        Paint()
          ..filterQuality = FilterQuality.high
          ..color = Colors.white.withValues(alpha: sm),
      );
    }
  }

  @override
  void paint(Canvas canvas, Size size) {
    final a = bleedAlpha.clamp(0.0, 1.0);
    if (a <= 0.005 || size.width <= 1 || size.height <= 1) return;
    final cf = crossfadeP.clamp(0.0, 1.0);
    final altM = (altOrientPair != null ? altOrientMix : 0.0).clamp(0.0, 1.0);

    // Base primary pair (smoothly cross-fading from previous resize pair -> ZERO snap on resize!)
    final mainWeight = (1.0 - altM) * a;
    if (prevPair != null && cf < 0.995) {
      _paintPair(canvas, size, prevPair!, mainWeight * (1.0 - cf));
    }
    _paintPair(canvas, size, curPair, mainWeight * (prevPair != null ? cf : 1.0));

    // Continuous Portrait <-> Landscape orientation cross-fade via `portP`!
    if (altOrientPair != null && altM > 0.005) {
      _paintPair(canvas, size, altOrientPair!, altM * a);
    }
  }

  @override
  bool shouldRepaint(covariant _SolidBleedCanvas old) =>
      !identical(old.curPair, curPair) ||
      !identical(old.prevPair, prevPair) ||
      !identical(old.altOrientPair, altOrientPair) ||
      (old.crossfadeP - crossfadeP).abs() > 0.005 ||
      (old.altOrientMix - altOrientMix).abs() > 0.005 ||
      (old.bleedAlpha - bleedAlpha).abs() > 0.003 ||
      (old.sharpMix - sharpMix).abs() > 0.003;
}

/// GPU-cached blurred artwork backdrop with silky 650ms cross-fade + authentic 4-theme Jacket backdrops:
/// - Material / Lean: creamy 2-pass blurred atmospheric gradient
/// - Solid (`SolidBleed`): zero-block cascaded watercolor bleed + continuous resize/orientation cross-fade!
/// - Everything (`NothingAtmosphere` + `NothingDotField`): deep moody graded frosted wash + premultiplied micro-grain + sparse dot field!
class _CachedBlurredBackdrop extends StatefulWidget {
  final String artUrl;
  final String artFullUrl;
  final Map<String, String> headers;
  final Color baseBg;
  final bool dark;
  final PlayerThemeWeights artStyle;
  final bool portrait;
  final double portP;
  final Size stageSize;
  final double expandP;
  final double drawerP;
  final double solidDragMix;
  final bool fgInvertDots;
  final double xfFullVis;

  const _CachedBlurredBackdrop({
    required this.artUrl,
    required this.artFullUrl,
    required this.headers,
    required this.baseBg,
    required this.dark,
    required this.artStyle,
    required this.portrait,
    required this.portP,
    required this.stageSize,
    required this.expandP,
    required this.drawerP,
    required this.solidDragMix,
    required this.fgInvertDots,
    this.xfFullVis = 0.0,
  });

  @override
  State<_CachedBlurredBackdrop> createState() => _CachedBlurredBackdropState();
}

class _CachedBlurredBackdropState extends State<_CachedBlurredBackdrop>
    with TickerProviderStateMixin {
  late final AnimationController _fadeCtrl = AnimationController(
    vsync: this,
    duration: const Duration(milliseconds: 650),
    value: 1.0,
  );
  // Smooth 260ms cross-fade whenever SolidBleed finishes re-baking for a new resize aspect ratio!
  late final AnimationController _solidPairFadeCtrl = AnimationController(
    vsync: this,
    duration: const Duration(milliseconds: 260),
    value: 1.0,
  );
  late String _curUrl = widget.artUrl;
  late String _curFullUrl = widget.artFullUrl;
  String _prevUrl = '';
  bool _awaitingFrame = false;
  _SolidBleedPair? _shownSolidPair;
  _SolidBleedPair? _prevSolidPair;
  String _shownSolidUrl = '';
  bool _solidPairIsSongChange = false;

  void _syncSolidPair() {
    final fullUrl = _curFullUrl.isNotEmpty ? _curFullUrl : _curUrl;
    if (fullUrl.isEmpty || widget.artStyle.sol <= 0.01) return;
    final next = _SolidBleedCache.getBest(fullUrl, widget.portrait, widget.stageSize);
    if (next != null && !identical(next, _shownSolidPair)) {
      final isSongChange = _shownSolidUrl.isNotEmpty && _shownSolidUrl != fullUrl;
      _prevSolidPair = _shownSolidPair;
      _shownSolidPair = next;
      _shownSolidUrl = fullUrl;
      _solidPairIsSongChange = isSongChange;
      _solidPairFadeCtrl.duration = Duration(milliseconds: isSongChange ? 620 : 260);
      if (_prevSolidPair != null) {
        _solidPairFadeCtrl.forward(from: 0.0);
      } else {
        _solidPairFadeCtrl.value = 1.0;
      }
    }
  }

  void _onSolidCacheUpdate() {
    if (!mounted) return;
    _syncSolidPair();
    setState(() {});
  }

  @override
  void initState() {
    super.initState();
    _SolidBleedCache.addListener(_onSolidCacheUpdate);
    _fadeCtrl.addStatusListener((s) {
      if (s == AnimationStatus.completed && _prevUrl.isNotEmpty) {
        setState(() => _prevUrl = '');
      }
    });
    _solidPairFadeCtrl.addStatusListener((s) {
      if (s == AnimationStatus.completed && _prevSolidPair != null) {
        setState(() => _prevSolidPair = null);
      }
    });
    _maybeEnsureSolid();
    _syncSolidPair();
  }

  void _maybeEnsureSolid({bool immediate = false}) {
    if (widget.artStyle.sol > 0.01) {
      final url = _curFullUrl.isNotEmpty ? _curFullUrl : _curUrl;
      _SolidBleedCache.ensure(
        url,
        widget.headers,
        widget.portrait,
        widget.stageSize,
        immediate: immediate,
      );
    }
  }

  @override
  void didUpdateWidget(covariant _CachedBlurredBackdrop oldWidget) {
    super.didUpdateWidget(oldWidget);
    bool songChanged = false;
    if (widget.artUrl != _curUrl) {
      songChanged = true;
      if (_curUrl.isNotEmpty) {
        _prevUrl = _curUrl;
      }
      _curUrl = widget.artUrl;
      _curFullUrl = widget.artFullUrl;
      if (_curUrl.isEmpty) {
        _awaitingFrame = false;
        _shownSolidPair = null;
        _prevSolidPair = null;
        _shownSolidUrl = '';
        _fadeCtrl.forward(from: 0.0);
      } else {
        _awaitingFrame = true;
        _fadeCtrl.stop();
        _fadeCtrl.value = 0.0;
      }
    } else if (widget.artFullUrl != _curFullUrl) {
      songChanged = true;
      _curFullUrl = widget.artFullUrl;
    }
    _maybeEnsureSolid(immediate: songChanged);
    _syncSolidPair();
  }

  void _onNewArtFrameReady() {
    if (!_awaitingFrame || !mounted) return;
    _awaitingFrame = false;
    _fadeCtrl.forward(from: 0.0);
  }

  @override
  void dispose() {
    _SolidBleedCache.removeListener(_onSolidCacheUpdate);
    _fadeCtrl.dispose();
    _solidPairFadeCtrl.dispose();
    super.dispose();
  }

  Widget _blurredLayer(String url, {required bool isCurrent, bool boostSat = false}) {
    if (url.isEmpty) return const SizedBox.shrink();
    // Blur strictly at tiny 160x160 resolution (25k px instead of 2–5M viewport px = >200x less GPU work!)
    // then GPU-upscale smoothly via FittedBox(cover) -> ZERO Frame-1 expand hitch & ZERO re-blur on resize!
    return FittedBox(
      key: ValueKey('backdrop_${url}_$boostSat'),
      fit: BoxFit.cover,
      clipBehavior: Clip.hardEdge,
      child: SizedBox(
        width: 160,
        height: 160,
        child: RepaintBoundary(
          child: ImageFiltered(
            imageFilter: buildSmoothBlurFilter(
              boostSat ? 5.5 : 4.5,
              boostSaturation: boostSat,
            ),
            child: Image.network(
              url,
              headers: widget.headers,
              width: 160,
              height: 160,
              cacheWidth: 160,
              fit: BoxFit.cover,
              filterQuality: FilterQuality.medium,
              gaplessPlayback: true,
              frameBuilder: (ctx, child, frame, wasSyncLoaded) {
                if (isCurrent && (wasSyncLoaded || frame != null) && _awaitingFrame) {
                  WidgetsBinding.instance.addPostFrameCallback((_) => _onNewArtFrameReady());
                }
                return child;
              },
              errorBuilder: (_, _, _) {
                if (isCurrent && _awaitingFrame) {
                  WidgetsBinding.instance.addPostFrameCallback((_) => _onNewArtFrameReady());
                }
                return const SizedBox.shrink();
              },
            ),
          ),
        ),
      ),
    );
  }

  /// Authentic zero-block `SolidBleed` optical watercolor bleed coordinated with `expandMorph(p)`
  /// + continuous Portrait <-> Landscape (`portP`) & resize cross-fade -> ZERO blocks, ZERO snap, ZERO flicker!
  Widget _buildSolidFullBleedLayer(double solW) {
    final fullUrl = _curFullUrl.isNotEmpty ? _curFullUrl : _curUrl;
    if (fullUrl.isEmpty || solW <= 0.01) return const SizedBox.shrink();
    final sm = computeSolidExpandMorph(widget.expandP);
    final drawerKeepBlur = _smoothstep(0.05, 0.50, widget.drawerP);
    final dragKeepBlur = widget.solidDragMix.clamp(0.0, 1.0);
    final sharpMix =
        ((1.0 - sm.bleedBlurMix) * (1.0 - drawerKeepBlur) * (1.0 - dragKeepBlur))
            .clamp(0.0, 1.0);
    final bleedA = (solW * sm.bleedAlpha).clamp(0.0, 1.0);
    if (bleedA <= 0.005) return const SizedBox.shrink();

    final cached = _shownSolidPair ??
        _SolidBleedCache.getBest(fullUrl, widget.portrait, widget.stageSize);
    final altOrient = (widget.portP > 0.01 && widget.portP < 0.99)
        ? _SolidBleedCache.getBest(fullUrl, !widget.portrait, widget.stageSize)
        : null;
    final altMix = widget.portrait ? (1.0 - widget.portP) : widget.portP;

    return Stack(
      fit: StackFit.expand,
      children: [
        if (cached != null)
          RepaintBoundary(
            child: AnimatedBuilder(
              animation: _solidPairFadeCtrl,
              builder: (_, _) => CustomPaint(
                painter: _SolidBleedCanvas(
                  prevPair: _prevSolidPair,
                  curPair: cached,
                  crossfadeP: (_solidPairIsSongChange
                          ? Curves.easeInOutCubic
                          : Curves.easeOutCubic)
                      .transform(_solidPairFadeCtrl.value),
                  altOrientPair: identical(altOrient, cached) ? null : altOrient,
                  altOrientMix: altMix,
                  bleedAlpha: bleedA,
                  sharpMix: sharpMix,
                ),
                size: Size.infinite,
              ),
            ),
          )
        else
          Opacity(
            opacity: bleedA,
            child: Transform.scale(
              scale: 1.16,
              child: _blurredLayer(_curUrl, isCurrent: false, boostSat: true),
            ),
          ),

        // Smooth adaptive readability veil blending continuously between Landscape & Portrait via `portP`
        Opacity(
          opacity: bleedA,
          child: DecoratedBox(
            decoration: BoxDecoration(
              gradient: LinearGradient(
                begin: Alignment.lerp(
                    Alignment.centerLeft, Alignment.topCenter, widget.portP)!,
                end: Alignment.lerp(
                    Alignment.centerRight, Alignment.bottomCenter, widget.portP)!,
                stops: const [0.0, 0.36, 0.62, 1.0],
                colors: [
                  Colors.transparent,
                  Colors.transparent,
                  widget.baseBg.withValues(alpha: 0.22),
                  widget.baseBg.withValues(alpha: 0.48),
                ],
              ),
            ),
          ),
        ),
      ],
    );
  }

  /// Authentic Everything (Nothing OS) frosted atmosphere + 1px physical grain + fixed dot-matrix!
  Widget _buildEverythingAtmosphere(double evW) {
    if (evW <= 0.01) return const SizedBox.shrink();
    final veilBase = widget.dark ? Colors.black : const Color(0xFFF4F4F6);
    return Opacity(
      opacity: evW.clamp(0.0, 1.0),
      child: Stack(
        fit: StackFit.expand,
        children: [
          // Moody dark/light graded veil over the blurred artwork (`NothingAtmosphere.draw`)
          DecoratedBox(
            decoration: BoxDecoration(
              gradient: LinearGradient(
                begin: Alignment.topCenter,
                end: Alignment.bottomCenter,
                stops: const [0.0, 0.34, 0.70, 1.0],
                colors: widget.dark
                    ? [
                        veilBase.withValues(alpha: 0.72),
                        veilBase.withValues(alpha: 0.56),
                        veilBase.withValues(alpha: 0.62),
                        veilBase.withValues(alpha: 0.86),
                      ]
                    : [
                        veilBase.withValues(alpha: 0.76),
                        veilBase.withValues(alpha: 0.62),
                        veilBase.withValues(alpha: 0.68),
                        veilBase.withValues(alpha: 0.84),
                      ],
              ),
            ),
          ),
          // Subtle 1:1 physical-pixel micro-grain ("若干粒子化")
          NothingGrainOverlay(opacity: evW),
          // Fixed sparse 60px dot-matrix on background (unless PC foreground inverted dots are active!)
          if (!widget.fgInvertDots)
            NothingDotFieldOverlay(
              dark: widget.dark,
              strength: evW,
              invertForeground: false,
            ),
        ],
      ),
    );
  }

  @override
  Widget build(BuildContext context) {
    // In Solid theme, morph cleanly back to blurred Material backdrop while dual-jacket Mix crossfade is active!
    final solW = (widget.artStyle.sol * (1.0 - widget.xfFullVis)).clamp(0.0, 1.0);
    final evW = widget.artStyle.ev.clamp(0.0, 1.0);
    final stdScrimW = (1.0 - solW - evW).clamp(0.0, 1.0);

    return Stack(
      fit: StackFit.expand,
      children: [
        ColoredBox(color: widget.baseBg),
        if (_prevUrl.isNotEmpty) _blurredLayer(_prevUrl, isCurrent: false),
        if (_curUrl.isNotEmpty)
          AnimatedBuilder(
            animation: _fadeCtrl,
            child: _blurredLayer(_curUrl, isCurrent: true),
            builder: (_, child) => Opacity(
              opacity: Curves.easeInOutCubic.transform(_fadeCtrl.value),
              child: child,
            ),
          ),
        if (stdScrimW > 0.01)
          DecoratedBox(
            decoration: BoxDecoration(
              gradient: LinearGradient(
                begin: Alignment.topCenter,
                end: Alignment.bottomCenter,
                stops: const [0.0, 0.55, 1.0],
                colors: [
                  widget.baseBg.withValues(alpha: (widget.dark ? 0.40 : 0.52) * stdScrimW),
                  widget.baseBg.withValues(alpha: (widget.dark ? 0.74 : 0.80) * stdScrimW),
                  widget.baseBg.withValues(alpha: 0.94 * stdScrimW),
                ],
              ),
            ),
          ),
        if (solW > 0.01) _buildSolidFullBleedLayer(solW),
        if (evW > 0.01) _buildEverythingAtmosphere(evW),
      ],
    );
  }
}

/// Unified TRUE SINGLE-INSTANCE Morphing PlayBar <-> Now Playing Architecture:
/// - ZERO duplicate widgets, ZERO `morphingParts` swap, ZERO start/end snap, ZERO grey artwork flash!
/// - Permanently mounted: ONE Jacket, ONE Title+Artist, ONE `WavySeekBar(expandP: p)`, ONE Prev/Play/Next trio
///   sit directly inside the PlayBar glass pill at `p = 0` and glide continuously into Full Now Playing at `p = 1`!
/// - PlayBar swipe & Prev/Next buttons animate tracks with zero-overlap directional blur+slide+scale!
/// - 3-tabs (`次に再生 / 歌詞 / 関連`) use universal `SonivaTransitionSwitcher` (zero overlap + blur-slide)!
class MorphNowPlayingOverlay extends StatefulWidget {
  final SonivaStore store;
  final SonivaScheme cs;
  final SonivaScheme ps;
  final Animation<double> expandAnim;
  final VoidCallback onExpand;
  final VoidCallback onCollapse;
  final bool showDock;
  final Widget Function(
    BuildContext context,
    double expandP,
    SonivaScheme dockScheme,
    DockMetrics dm,
    Widget playBarShell,
  ) dockBuilder;
  final Widget Function(
    BuildContext context,
    double expandP,
    SonivaScheme dockScheme,
    DockMetrics dm,
  )? dockOverlayBuilder;
  final ValueChanged<GlobalKey?>? onPopupAnchorChanged;

  const MorphNowPlayingOverlay({
    super.key,
    required this.store,
    required this.cs,
    required this.ps,
    required this.expandAnim,
    required this.onExpand,
    required this.onCollapse,
    required this.showDock,
    required this.dockBuilder,
    this.dockOverlayBuilder,
    this.onPopupAnchorChanged,
  });

  @override
  State<MorphNowPlayingOverlay> createState() => MorphNowPlayingOverlayState();
}

class MorphNowPlayingOverlayState extends State<MorphNowPlayingOverlay>
    with TickerProviderStateMixin, WidgetsBindingObserver {
  PlayerSubTab? _subTab;
  int _subDir = 1;
  _PlayerPopup? _popup;
  bool _popupOpen = false;
  bool _popupExternalAnchor = false;
  Rect? _popupAnchorRect;
  GlobalKey? _popupAnchorKey;
  double? _scrubFrac;

  // Live anchor keys for mobile-parity Chip -> Popup shared-element Container Transform!
  final GlobalKey _outputChipKey = GlobalKey();
  final GlobalKey _bpmChipKey = GlobalKey();
  final GlobalKey _headerOutputBtnKey = GlobalKey();
  final GlobalKey _headerQuickBtnKey = GlobalKey();
  final GlobalKey _playlistBtnKey = GlobalKey();
  final GlobalKey _dockLayerKey = GlobalKey();

  // Exact mobile ChipMorphPopup spring (`Motion.liquid` open, critically-damped `250/1.0` close!)
  static final SpringDescription _popupCloseSpring =
      SpringDescription.withDampingRatio(mass: 1.0, stiffness: 250, ratio: 1.0);
  late final AnimationController _popupCtrl =
      AnimationController.unbounded(vsync: this, value: 0.0);

  // Continuous drawer spring (`0 = closed`, `1 = Queue/Lyrics/Related open w/ controls under jacket!`)
  late final AnimationController _drawerCtrl =
      AnimationController.unbounded(vsync: this, value: 0.0);

  // True physical velocity-preserving spring for Pause & Seekbar-scrub shrink (`0 -> 1`)
  late final AnimationController _pauseDimCtrl =
      AnimationController.unbounded(vsync: this, value: 0.0);
  bool _pauseDimTarget = false;

  // Smooth non-overlapping track-skip transition (unified mountain curve!)
  late final AnimationController _trackCtrl = AnimationController(
    vsync: this,
    duration: const Duration(milliseconds: 420),
    value: 1.0,
  );
  // Smooth spring morph when window resize flips Now Playing between Landscape & Portrait!
  late final AnimationController _portraitCtrl =
      AnimationController.unbounded(vsync: this, value: 0.0);
  bool? _lastPortraitTarget;

  // Smooth spring morph when window resize crosses Bottom Dock compact/narrow/label breakpoints
  // & hover push-aside springs in narrow/vertical mode!
  late final AnimationController _dockLblCtrl =
      AnimationController.unbounded(vsync: this, value: 1.0);
  late final AnimationController _dockCompactCtrl =
      AnimationController.unbounded(vsync: this, value: 0.0);
  late final AnimationController _dockNarrowCtrl =
      AnimationController.unbounded(vsync: this, value: 0.0);
  late final AnimationController _dockBarHoverCtrl =
      AnimationController.unbounded(vsync: this, value: 0.0);
  late final AnimationController _dockVolHoverCtrl =
      AnimationController.unbounded(vsync: this, value: 0.0);
  late final AnimationController _solidDragCtrl =
      AnimationController.unbounded(vsync: this, value: 0.0);
  // Spring controller for Setlist Mix dual-jacket crossfade (`0 = normal single`, `1 = dual Mix UI`)!
  late final AnimationController _xfCtrl =
      AnimationController.unbounded(vsync: this, value: 0.0);
  bool _xfTarget = false;
  Song? _xfOutSong;
  BpmInfo? _xfOutBpm;
  int _xfOutSeed = 0xFF6750A4;
  int _xfInSeed = 0xFF6750A4;
  bool? _lastDockLbl;
  bool? _lastDockCompact;
  bool? _lastDockNarrow;
  bool _dockBarHovered = false;
  bool _dockVolHovered = false;
  DockMetrics? _lastDm;
  String _lastSongId = '';
  Song? _displaySong;
  Song? _outgoingSong;
  int _trackSkipDir = 1;
  bool _skipJacketTrackAnim = false;

  // Double-tap jacket seek visual indicator
  String _seekHint = '';
  int _seekHintSide = 0;
  Timer? _seekHintTimer;

  void _onSolidCacheUpdated() {
    if (mounted) setState(() {});
  }

  void _setDockHover({required bool bar, required bool vol}) {
    if (bar == _dockBarHovered && vol == _dockVolHovered) return;
    if (bar != _dockBarHovered) {
      _dockBarHovered = bar;
      _dockBarHoverCtrl.animateWith(SpringSimulation(
        SonivaMotion.liquid,
        _dockBarHoverCtrl.value,
        bar ? 1.0 : 0.0,
        _dockBarHoverCtrl.velocity,
      ));
    }
    if (vol != _dockVolHovered) {
      _dockVolHovered = vol;
      _dockVolHoverCtrl.animateWith(SpringSimulation(
        SonivaMotion.liquid,
        _dockVolHoverCtrl.value,
        vol ? 1.0 : 0.0,
        _dockVolHoverCtrl.velocity,
      ));
    }
  }

  void _onDockPointerHover(Offset pos) {
    final dm = _lastDm;
    if (dm == null || !dm.narrow) {
      _setDockHover(bar: false, vol: false);
      return;
    }
    // Strictly isolate hover detection to the Right Zone so hovering Left Tabs NEVER triggers hidden pushed pills!
    if (pos.dx < dm.rightZoneRect.left - 2.0) {
      _setDockHover(bar: false, vol: false);
      return;
    }
    // On Now Playing (`expandAnim >= 0.20`), PlayBar is the collapse circle button, while Volume hover stays active!
    final allowBar = widget.expandAnim.value < 0.20;
    final inBar = allowBar && dm.barPushVis > 0.35 && dm.playbarRect.inflate(6.0).contains(pos);
    final inVol = dm.volPushVis > 0.35 && dm.volRect.inflate(6.0).contains(pos);
    if (inBar && !inVol) {
      _setDockHover(bar: true, vol: false);
    } else if (inVol && !inBar) {
      _setDockHover(bar: false, vol: true);
    } else if (!inBar && !inVol) {
      _setDockHover(bar: false, vol: false);
    }
  }

  bool _metricsResyncQueued = false;

  // Predictive velocity-lead 2D size filter: eliminates discrete Win32 resize stutter at 0% idle CPU!
  final PredictiveFilter _predW =
      PredictiveFilter(0.0, omega: 30.0, leadSec: 0.012, maxLeadDelta: 28.0);
  final PredictiveFilter _predH =
      PredictiveFilter(0.0, omega: 30.0, leadSec: 0.012, maxLeadDelta: 28.0);
  bool _predSizeInit = false;
  final ValueNotifier<int> _predSizeFrameN = ValueNotifier<int>(0);
  Ticker? _predSizeTicker;
  Duration _lastPredSizeElapsed = Duration.zero;
  Size _rawLayoutSize = Size.zero;

  void _feedPredictiveSize(Size target) {
    if (target.width <= 0 || target.height <= 0) return;
    _rawLayoutSize = target;
    if (!_predSizeInit) {
      _predSizeInit = true;
      _predW.snap(target.width);
      _predH.snap(target.height);
      return;
    }
    final dw = (target.width - _predW.target).abs();
    final dh = (target.height - _predH.target).abs();
    if (dw < 0.25 && dh < 0.25) return;
    // Huge instant jump (e.g. Maximize/Restore > 320px) snaps swiftly without lag;
    // live edge-drag steps feed predictive velocity-lead interpolation!
    if (dw > 320.0 || dh > 320.0) {
      _predW.snap(target.width);
      _predH.snap(target.height);
      _predSizeTicker?.stop();
      return;
    }
    final nowUs = DateTime.now().microsecondsSinceEpoch;
    final nw = _predW.setTarget(target.width, nowUs);
    final nh = _predH.setTarget(target.height, nowUs);
    if (nw || nh) {
      _predSizeTicker ??= createTicker((elapsed) {
        if (!mounted) {
          _predSizeTicker?.stop();
          return;
        }
        final dt = _lastPredSizeElapsed == Duration.zero
            ? (1.0 / 90.0)
            : ((elapsed - _lastPredSizeElapsed).inMicroseconds / 1e6)
                .clamp(0.001, 0.032);
        _lastPredSizeElapsed = elapsed;
        final aw = _predW.step(dt, clampMin: 320.0, clampMax: _rawLayoutSize.width);
        final ah = _predH.step(dt, clampMin: 320.0, clampMax: _rawLayoutSize.height);
        _predSizeFrameN.value = (_predSizeFrameN.value + 1) & 0x7FFFFFFF;
        if (!aw && !ah) {
          _predSizeTicker?.stop();
          _lastPredSizeElapsed = Duration.zero;
        }
      });
      if (!_predSizeTicker!.isActive) {
        _lastPredSizeElapsed = Duration.zero;
        _predSizeTicker!.start();
      }
    }
  }

  void _syncResponsiveTargets(Size size, PrefsData prefs, double expandP) {
    if (size.width <= 0 || size.height <= 0) return;
    final wantPortrait = size.height > size.width;
    final wantCompact = prefs.desktopAlwaysCompactDock || size.width < 920;
    final wantNarrow = prefs.desktopAlwaysCompactDock || size.width < 770;
    final wantLbl = prefs.desktopShowTabLabels && !wantCompact && !wantNarrow;

    void driveSpring(
      AnimationController ctrl,
      bool? prev,
      bool next,
      void Function(bool) setPrev, {
      SpringDescription? spec,
    }) {
      final target = next ? 1.0 : 0.0;
      if (prev == null) {
        setPrev(next);
        ctrl.value = target;
      } else if (prev != next || (!ctrl.isAnimating && (ctrl.value - target).abs() > 0.01)) {
        setPrev(next);
        ctrl.animateWith(SpringSimulation(
          spec ?? SonivaMotion.liquid,
          ctrl.value,
          target,
          ctrl.velocity,
        ));
      }
    }

    driveSpring(_portraitCtrl, _lastPortraitTarget, wantPortrait,
        (v) => _lastPortraitTarget = v);
    driveSpring(_dockLblCtrl, _lastDockLbl, wantLbl, (v) => _lastDockLbl = v,
        spec: SonivaMotion.liquidSoft);
    driveSpring(_dockCompactCtrl, _lastDockCompact, wantCompact,
        (v) => _lastDockCompact = v);
    driveSpring(_dockNarrowCtrl, _lastDockNarrow, wantNarrow,
        (v) => _lastDockNarrow = v);

    if (!wantNarrow && (_dockBarHovered || _dockVolHovered)) {
      WidgetsBinding.instance.addPostFrameCallback((_) {
        if (mounted) _setDockHover(bar: false, vol: false);
      });
    } else if (expandP >= 0.20 && _dockBarHovered) {
      WidgetsBinding.instance.addPostFrameCallback((_) {
        if (mounted) _setDockHover(bar: false, vol: _dockVolHovered);
      });
    }
  }

  void _scheduleMetricsResync() {
    if (_metricsResyncQueued || !mounted) return;
    _metricsResyncQueued = true;
    WidgetsBinding.instance.addPostFrameCallback((_) {
      _metricsResyncQueued = false;
      if (!mounted) return;
      final sz = MediaQuery.maybeSizeOf(context);
      if (sz != null && sz.width > 0 && sz.height > 0) {
        _setDockHover(bar: false, vol: false);
        _syncResponsiveTargets(sz, widget.store.state.prefs, widget.expandAnim.value);
        setState(() {});
      }
    });
  }

  @override
  void didChangeMetrics() {
    super.didChangeMetrics();
    // Event-driven zero-polling trigger on EVERY OS resize, maximize, restore, snap, or DPI change!
    _scheduleMetricsResync();
  }

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    _SolidBleedCache.addListener(_onSolidCacheUpdated);
    final cur = widget.store.state.current;
    _displaySong = cur;
    _lastSongId = cur?.v ?? '';
    _trackCtrl.addStatusListener((s) {
      if (s == AnimationStatus.completed && _outgoingSong != null) {
        setState(() {
          _outgoingSong = null;
          _skipJacketTrackAnim = false;
        });
      }
    });
    _syncPauseDim(immediate: true);
    _syncCrossfade(immediate: true);
  }

  void _syncCrossfade({bool immediate = false}) {
    final st = widget.store.state;
    final active = st.isCrossfading && st.outgoingSong != null && st.current != null;
    if (active) {
      _xfOutSong = st.outgoingSong;
      _xfOutBpm = st.outgoingBpm;
      _xfOutSeed = st.outgoingSeed;
      _xfInSeed = st.currentSeed;
      // Suppress competing single-track skip animation while dual-jacket Mix crossfade owns the transition!
      if (_outgoingSong != null || _trackCtrl.value < 1.0) {
        _outgoingSong = null;
        _trackCtrl.value = 1.0;
      }
    } else if (_xfCtrl.value <= 0.005) {
      _xfOutSong = null;
      _xfOutBpm = null;
    }
    if (immediate) {
      _xfTarget = active;
      _xfCtrl.value = active ? 1.0 : 0.0;
      return;
    }
    if (active != _xfTarget) {
      _xfTarget = active;
      // Luxurious 720ms Apple critically-damped glide for Mix crossfade enter & exit!
      _xfCtrl.animateWith(SpringSimulation(
        SonivaMotion.mixMorph,
        _xfCtrl.value,
        active ? 1.0 : 0.0,
        _xfCtrl.velocity,
      ));
    }
  }

  @override
  void didUpdateWidget(covariant MorphNowPlayingOverlay oldWidget) {
    super.didUpdateWidget(oldWidget);
    _syncPauseDim();
    _syncCrossfade();
    final sz = MediaQuery.maybeSizeOf(context);
    if (sz != null) {
      _syncResponsiveTargets(sz, widget.store.state.prefs, widget.expandAnim.value);
    }
    final cur = widget.store.state.current;
    final nextId = cur?.v ?? '';
    final inMixXf = widget.store.state.isCrossfading && widget.store.state.outgoingSong != null;
    if (nextId != _lastSongId) {
      if (!inMixXf && _lastSongId.isNotEmpty && _displaySong != null && cur != null) {
        _outgoingSong = _displaySong;
        _displaySong = cur;
        _lastSongId = nextId;
        _trackCtrl.forward(from: 0.0);
      } else {
        _displaySong = cur;
        _outgoingSong = null;
        _lastSongId = nextId;
      }
    } else {
      _displaySong = cur;
    }
  }

  void _triggerTrackSkip(int dir, {bool fromJacketSwipe = false}) {
    _trackSkipDir = dir >= 0 ? 1 : -1;
    _skipJacketTrackAnim = fromJacketSwipe;
    widget.store.postAction({'cmd': dir >= 0 ? 'next' : 'prev'});
  }

  String _lastPrewarmKey = '';

  void _prewarmAdjacentQueueArt(Size size, bool portrait) {
    final st = widget.store.state;
    final q = st.queue;
    if (q.isEmpty || st.queueIndex < 0) return;
    final key = '${st.queueIndex}|${q.length}|${widget.ps.artStyle.sol > 0.5}|$portrait';
    if (key == _lastPrewarmKey) return;
    _lastPrewarmKey = key;
    // Prewarm ONLY the next song (`+1`) to halve image RAM while keeping forward skip instant!
    final idx = st.queueIndex + 1;
    if (idx >= 0 && idx < q.length) {
      final s = q[idx];
      if (s.th.isNotEmpty) {
        final u120 = widget.store.artUrl(s.th, size: 120);
        final u512 = widget.store.artUrl(s.th, size: 512);
        final u640 = widget.store.artUrl(s.th, size: 640);
        if (mounted && u120.isNotEmpty) {
          precacheImage(
            ResizeImage(NetworkImage(u120, headers: widget.store.authHeaders), width: 160),
            context,
          ).catchError((_) {});
        }
        if (mounted && u512.isNotEmpty) {
          precacheImage(
            ResizeImage(NetworkImage(u512, headers: widget.store.authHeaders), width: 512),
            context,
          ).catchError((_) {});
        }
        if (widget.ps.artStyle.sol > 0.01 && u640.isNotEmpty) {
          _SolidBleedCache.ensure(u640, widget.store.authHeaders, portrait, size, immediate: true);
        }
      }
    }
  }

  void _syncPauseDim({bool immediate = false}) {
    // Do NOT shrink the jacket during transient `LOADING` buffering between skipped tracks!
    final isLoading = widget.store.state.state == 'LOADING';
    final want = (!widget.store.state.playing &&
            !isLoading &&
            widget.store.state.current != null) ||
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

  Rect? _measureAnchorKey(GlobalKey? key) {
    final ctx = key?.currentContext;
    if (ctx == null) return null;
    final box = ctx.findRenderObject();
    if (box is! RenderBox || !box.hasSize) return null;
    final overlayBox = context.findRenderObject();
    final offset = overlayBox is RenderBox
        ? box.localToGlobal(Offset.zero, ancestor: overlayBox)
        : box.localToGlobal(Offset.zero);
    return offset & box.size;
  }

  bool get hasOpenPopup => _popupOpen || _popup != null;

  void openOutputPopupFrom(GlobalKey anchorKey) {
    _popupExternalAnchor = true;
    _openPopup(_PlayerPopup.output, anchorKey, external: true);
  }

  void dismissOpenPopup() => _dismissPopup();

  void _openPopup(_PlayerPopup pop, GlobalKey? anchorKey,
      {bool external = false}) {
    if (_popupOpen && _popup == pop && _popupAnchorKey == anchorKey) {
      _dismissPopup();
      return;
    }
    if (pop == _PlayerPopup.output) {
      unawaited(widget.store.postAction({'cmd': 'refresh_outputs'}));
    }
    final measured = _measureAnchorKey(anchorKey);
    setState(() {
      _popup = pop;
      _popupOpen = true;
      _popupExternalAnchor = external;
      _popupAnchorKey = anchorKey;
      _popupAnchorRect = measured;
    });
    widget.onPopupAnchorChanged?.call(anchorKey);
    _popupCtrl.stop();
    _popupCtrl.value = 0.0;
    _popupCtrl.animateWith(SpringSimulation(SonivaMotion.liquid, 0.0, 1.0, 0.0));
  }

  void _dismissPopup({bool immediate = false}) {
    if (!_popupOpen && _popup == null) return;
    _popupOpen = false;
    if (immediate) {
      _popupCtrl.stop();
      _popupCtrl.value = 0.0;
      setState(() {
        _popup = null;
        _popupExternalAnchor = false;
        _popupAnchorKey = null;
        _popupAnchorRect = null;
      });
      widget.onPopupAnchorChanged?.call(null);
      return;
    }
    // Re-measure live anchor rect before closing so changes (device name / BPM width) land at 0.0px shift!
    final live = _measureAnchorKey(_popupAnchorKey);
    if (live != null) _popupAnchorRect = live;
    setState(() {});
    _popupCtrl
        .animateWith(SpringSimulation(
            _popupCloseSpring, _popupCtrl.value, 0.0, _popupCtrl.velocity))
        .whenComplete(() {
      if (mounted && !_popupOpen) {
        setState(() {
          _popup = null;
          _popupExternalAnchor = false;
          _popupAnchorKey = null;
          _popupAnchorRect = null;
        });
        widget.onPopupAnchorChanged?.call(null);
      }
    });
  }

  @override
  void dispose() {
    WidgetsBinding.instance.removeObserver(this);
    _SolidBleedCache.removeListener(_onSolidCacheUpdated);
    _predSizeTicker?.dispose();
    _predSizeFrameN.dispose();
    _drawerCtrl.dispose();
    _pauseDimCtrl.dispose();
    _trackCtrl.dispose();
    _portraitCtrl.dispose();
    _dockLblCtrl.dispose();
    _dockCompactCtrl.dispose();
    _dockNarrowCtrl.dispose();
    _dockBarHoverCtrl.dispose();
    _dockVolHoverCtrl.dispose();
    _solidDragCtrl.dispose();
    _xfCtrl.dispose();
    _popupCtrl.dispose();
    _seekHintTimer?.cancel();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final ps = widget.ps;
    final cs = widget.cs;
    final prefs = widget.store.state.prefs;
    final baseBg =
        Color.lerp(ps.surface, ps.primaryContainer, ps.dark ? 0.16 : 0.14)!;
    final cur = widget.store.state.current;
    final backdropArtUrl =
        cur != null ? widget.store.artUrl(cur.th, size: 512) : '';
    final backdropFullUrl =
        cur != null ? widget.store.artUrl(cur.th, size: 640) : '';
    final mediaSize = MediaQuery.sizeOf(context);
    if (ps.artStyle.sol > 0.01 && backdropFullUrl.isNotEmpty) {
      // NEVER pass `immediate: true` inside `build()` during resize!
      // Debounced 180ms ensures ZERO GPU `toImage()` pipeline stalls during live resize drags!
      _SolidBleedCache.ensure(
        backdropFullUrl,
        widget.store.authHeaders,
        mediaSize.height > mediaSize.width,
        mediaSize,
        immediate: false,
      );
    } else if (ps.artStyle.sol <= 0.01) {
      // Free Solid offscreen GPU textures immediately whenever using Material / Lean / Everything!
      _SolidBleedCache.clearIfNotEmpty();
    }
    _prewarmAdjacentQueueArt(mediaSize, mediaSize.height > mediaSize.width);
    final wantTrackDurMs = (ps.artStyle.sol > 0.5 && widget.expandAnim.value > 0.5) ? 620 : 420;
    if (_trackCtrl.duration?.inMilliseconds != wantTrackDurMs) {
      _trackCtrl.duration = Duration(milliseconds: wantTrackDurMs);
    }

    return MouseRegion(
      opaque: false,
      onExit: (_) => _setDockHover(bar: false, vol: false),
      child: Listener(
        behavior: HitTestBehavior.translucent,
        onPointerHover: (ev) => _onDockPointerHover(ev.localPosition),
        child: LayoutBuilder(
          builder: (context, constraints) {
            final layoutSize = constraints.hasBoundedWidth &&
                    constraints.hasBoundedHeight &&
                    constraints.maxWidth > 0 &&
                    constraints.maxHeight > 0
                ? constraints.biggest
                : MediaQuery.sizeOf(context);
            _feedPredictiveSize(layoutSize);
            return AnimatedBuilder(
              // `_popupCtrl` & `_pauseDimCtrl` are isolated to their own tiny subtrees so popup & pause/resume
              // animations NEVER rebuild Dock, Backdrop, Chrome, SeekBar, or Transport!
              animation: Listenable.merge([
                widget.expandAnim,
                _drawerCtrl,
                _trackCtrl,
                _portraitCtrl,
                _dockLblCtrl,
                _dockCompactCtrl,
                _dockNarrowCtrl,
                _dockBarHoverCtrl,
                _dockVolHoverCtrl,
                _solidDragCtrl,
                _xfCtrl,
                _predSizeFrameN,
              ]),
              builder: (context, _) {
                final p = widget.expandAnim.value.clamp(0.0, 1.0);
                final d = _drawerCtrl.value.clamp(0.0, 1.0);
                final solidDragMix = _solidDragCtrl.value.clamp(0.0, 1.0);
                final dockScheme = SonivaScheme.lerp(cs, ps, p);

                // Backdrop fills true `layoutSize` (zero black edge gap); stage & dock glide via predictive size!
                final size = _predSizeInit
                    ? Size(
                        _predW.value.clamp(320.0, layoutSize.width),
                        _predH.value.clamp(320.0, layoutSize.height),
                      )
                    : layoutSize;
                final wantPortrait = layoutSize.height > layoutSize.width;
                _syncResponsiveTargets(layoutSize, prefs, p);
                final portP = _portraitCtrl.value.clamp(0.0, 1.0);
                final double xfVis = _xfCtrl.value.clamp(0.0, 1.0);
                final double xfFullVis = (xfVis *
                        _smoothstep(0.50, 0.94, p) *
                        (1.0 - _smoothstep(0.0, 0.35, d)))
                    .clamp(0.0, 1.0);

                final cachedBackdrop = _CachedBlurredBackdrop(
                  artUrl: backdropArtUrl,
                  artFullUrl: backdropFullUrl,
                  headers: widget.store.authHeaders,
                  baseBg: baseBg,
                  dark: ps.dark,
                  artStyle: ps.artStyle,
                  portrait: wantPortrait,
                  portP: portP,
                  stageSize: layoutSize,
                  expandP: p,
                  drawerP: d,
                  solidDragMix: solidDragMix,
                  fgInvertDots: prefs.desktopEvForegroundInvertDots,
                  xfFullVis: xfFullVis,
                );

                final dm = _buildDockMetrics(
                  win: size,
                  showLabelsP: _dockLblCtrl.value,
                  compactP: _dockCompactCtrl.value,
                  narrowP: _dockNarrowCtrl.value,
                  barHoverP: _dockBarHoverCtrl.value,
                  volHoverP: _dockVolHoverCtrl.value,
                  expandP: p,
                );
            _lastDm = dm;
            final origin = dm.playbarRect;
            final full = Offset.zero & layoutSize;
            // Smooth full-window backdrop bloom (ZERO jarring rectangular box cutout cutting through rising jacket!)
            final backdropAlpha = _smoothstep(0.04, 0.56, p);
            final chromeAlpha = _smoothstep(0.28, 0.88, p);
            final chromeRiseY = (1.0 - _smoothstep(0.18, 0.90, p)) * 18.0;

            final showWf = prefs.seekWaveform &&
                (widget.store.state.waveform?.isNotEmpty ?? false);
            final PlayerStageLayout st;
            if (portP <= 0.001) {
              st = computePlayerStageLayout(
                size: size,
                drawerP: d,
                showWaveform: showWf,
                forcePortrait: false,
              );
            } else if (portP >= 0.999) {
              st = computePlayerStageLayout(
                size: size,
                drawerP: d,
                showWaveform: showWf,
                forcePortrait: true,
              );
            } else {
              final landSt = computePlayerStageLayout(
                size: size,
                drawerP: d,
                showWaveform: showWf,
                forcePortrait: false,
              );
              final portSt = computePlayerStageLayout(
                size: size,
                drawerP: d,
                showWaveform: showWf,
                forcePortrait: true,
              );
              st = PlayerStageLayout.lerp(landSt, portSt, portP);
            }

            // Exact PlayBar resting coordinates at p = 0!
            // During a Mix crossfade (`xfBarVis > 0`), PlayBar morphs cleanly into Dual-Jacket Mix UI:
            //   Left edge = Outgoing jacket | Center = Transport controls | Right edge = Incoming jacket
            //   Synced SeekBar spans between the two jackets, over a Left->Right jacket color gradient!
            final bool xfActiveNow = widget.store.state.isCrossfading;
            final double xfBarVis = (xfVis *
                    (1.0 - _smoothstep(0.0, 0.25, p)) *
                    dm.barContentReveal *
                    (_xfOutSong != null ? 1.0 : 0.0))
                .clamp(0.0, 1.0);
            final double barPadH = lerpDouble(10.0, 9.0, dm.narrowP)!;
            final miniArtLeftRect =
                Rect.fromLTWH(origin.left + barPadH, origin.top + 10, 44, 44);
            final miniArtRightRect = Rect.fromLTWH(
                origin.right - barPadH - 44.0, origin.top + 10, 44, 44);
            final miniArtRect = computeMixPlayBarInArtRect(
              origin,
              miniArtLeftRect,
              miniArtRightRect,
              xfBarVis,
              xfActiveNow,
            );

            final miniTransW = lerpDouble(112.0, 82.0, dm.narrowP)!;
            final miniTransPadR = lerpDouble(8.0, 6.0, dm.narrowP)!;
            final normalMiniTransportRect = Rect.fromLTWH(
                origin.right - miniTransW - miniTransPadR,
                origin.top + 10,
                miniTransW,
                42);
            final mixMiniTransW =
                math.min(miniTransW, math.max(76.0, origin.width - 118.0));
            final mixMiniTransportRect = Rect.fromLTWH(
              origin.center.dx - mixMiniTransW * 0.5,
              origin.top + 7,
              mixMiniTransW,
              40,
            );
            final miniTransportRect =
                Rect.lerp(normalMiniTransportRect, mixMiniTransportRect, xfBarVis)!;
            final miniTitleLeft =
                origin.left + lerpDouble(64.0, 57.0, dm.narrowP)!;
            final miniTitleRect = Rect.fromLTWH(
              miniTitleLeft,
              origin.top + 8,
              math.max(36.0, normalMiniTransportRect.left - miniTitleLeft - 4.0),
              44,
            );
            final normalMiniSeekRect = Rect.fromLTWH(
              origin.left + 26,
              origin.bottom - 6.0,
              math.max(40.0, origin.width - 52.0),
              4.0,
            );
            final mixMiniSeekRect = Rect.fromLTWH(
              origin.left + 60,
              origin.bottom - 7.0,
              math.max(40.0, origin.width - 120.0),
              4.0,
            );
            final miniSeekRect =
                Rect.lerp(normalMiniSeekRect, mixMiniSeekRect, xfBarVis)!;

            // Graceful mobile curve decomposition: smoothstep scale + gentle vertical lift & transport arc!
            final liftP = 1.0 - (1.0 - p) * (1.0 - p);
            final scaleP = p * p * (3.0 - 2.0 * p);
            final arcY = math.sin(p * math.pi) * (st.portrait ? 16.0 : 9.0);

            // Mobile-parity Dual-Jacket Crossfade stage geometry (Landscape left hero OR Portrait full width!)
            final double ctrlLeftX =
                math.max(st.artRect.right + 16.0, st.titleRect.left);
            final double xfStageW = st.portrait
                ? math.max(180.0, size.width - st.padH * 2.0)
                : math.max(
                    st.artRect.width * 1.18,
                    math.min(size.width * 0.48, ctrlLeftX - st.padH - 16.0),
                  );
            final double xfStageCX = st.portrait
                ? size.width * 0.5
                : (st.padH + xfStageW * 0.5)
                    .clamp(st.padH + 100.0, math.max(st.padH + 100.0, ctrlLeftX - 100.0))
                    .toDouble();
            final xfStage = computeCrossfadeStage(
              stageCX: xfStageCX,
              stageTop: math.max(st.padTop + 46.0, st.artRect.top - 16.0),
              stageBot: st.artRect.bottom + 24.0,
              stageW: xfStageW,
              dualGap: st.portrait ? 14.0 : 18.0,
              topChipReserve: 36.0,
              labelReserve: 48.0,
              minSide: 76.0,
              maxSide: st.portrait ? 200.0 : 236.0,
            );

            final artSt = ps.artStyle;
            final hasCurSong = cur != null;
            final drawerKeepBlur = _smoothstep(0.05, 0.50, d);
            // Solid theme morphs cleanly into Material rounded cards during Mix crossfade (`1 - xfFullVis`)!
            final solidBlend = hasCurSong
                ? (artSt.sol * (1.0 - drawerKeepBlur) * (1.0 - xfFullVis))
                    .clamp(0.0, 1.0)
                : 0.0;
            // Interpolate Solid target box continuously across Portrait <-> Landscape via `portP`!
            final solidTargetRect = Rect.lerp(
              computeSolidArtRect(size, false),
              computeSolidArtRect(size, true),
              portP,
            )!;
            final baseArtTarget = Rect.lerp(st.artRect, solidTargetRect, solidBlend)!;
            final rawFullArtRad = hasCurSong
                ? (28.0 * artSt.mat + 0.0 * artSt.sol + 0.0 * artSt.lean + 14.0 * artSt.ev)
                : 28.0;
            final fullArtRad = lerpDouble(rawFullArtRad, 22.0, xfFullVis)!;
            final themeArtScale = hasCurSong
                ? lerpDouble(
                    (1.0 * artSt.mat + 1.0 * artSt.sol + 0.95 * artSt.lean + 0.89 * artSt.ev),
                    1.0,
                    xfFullVis,
                  )!
                : 1.0;
            final double xfProg = widget.store.tickNotifier.value.crossfading
                ? widget.store.tickNotifier.value.crossfadeProgress
                : widget.store.state.crossfadeProgress;
            final double xfInSide = xfStage.dualSide * lerpDouble(0.94, 1.03, xfProg)!;
            final double xfStageMaskRight = math.min(
              size.width,
              xfStage.rightCX + xfStage.dualSide * 0.5 + 24.0,
            );
            final double xfInCenterX = computeMixNowPlayingInFlyX(
              rightCX: xfStage.rightCX,
              stageRightEdge: xfStageMaskRight,
              dualSide: xfStage.dualSide,
              xfVis: xfVis,
              xfActiveNow: xfActiveNow,
            );
            final double xfInFlyDx =
                xfActiveNow ? (xfInCenterX - xfStage.rightCX) : 0.0;
            final Rect xfInTargetRect = Rect.fromCenter(
              center: Offset(xfInCenterX, xfStage.artCY),
              width: xfInSide,
              height: xfInSide,
            );
            final double singleTargetW = lerpDouble(
                st.artRect.width * themeArtScale, solidTargetRect.width, solidBlend)!;
            final Rect singleFullTarget = Rect.fromCenter(
              center: baseArtTarget.center,
              width: singleTargetW,
              height: singleTargetW,
            );
            // Stable solo resting rect (independent of `xfFullVis`) so outgoing jacket glides cleanly from
            // the EXACT solo position even when transitioning out of Solid theme!
            final double soloSolidBlend = hasCurSong
                ? (artSt.sol * (1.0 - drawerKeepBlur)).clamp(0.0, 1.0)
                : 0.0;
            final Rect soloBaseRect =
                Rect.lerp(st.artRect, solidTargetRect, soloSolidBlend)!;
            final double soloThemeScale = hasCurSong
                ? (1.0 * artSt.mat + 1.0 * artSt.sol + 0.95 * artSt.lean + 0.89 * artSt.ev)
                : 1.0;
            final double soloW = lerpDouble(
                st.artRect.width * soloThemeScale, solidTargetRect.width, soloSolidBlend)!;
            final Rect soloRestingArtRect = Rect.fromCenter(
              center: soloBaseRect.center,
              width: soloW,
              height: soloW,
            );
            // At frame 0 of crossfade on Now Playing (`xfActiveNow && p > 0.5`), place incoming jacket
            // strictly at its off-right fly-in start so it NEVER flashes at center for 1 frame!
            final Rect effFullArtTarget = (xfActiveNow && (p > 0.50 || xfFullVis > 0.001))
                ? xfInTargetRect
                : Rect.lerp(singleFullTarget, xfInTargetRect, xfFullVis)!;
            final morphArtW =
                lerpDouble(miniArtRect.width, effFullArtTarget.width, scaleP)!;
            final morphArtRect = Rect.fromCenter(
              center: Offset(
                lerpDouble(miniArtRect.center.dx, effFullArtTarget.center.dx, p)!,
                lerpDouble(miniArtRect.center.dy, effFullArtTarget.center.dy, liftP)!,
              ),
              width: morphArtW,
              height: morphArtW,
            );
            final morphArtRad = lerpDouble(
              22.0,
              st.portrait ? lerpDouble(fullArtRad, 14.0, d)! : fullArtRad,
              p,
            )!;
            final morphTitleRect = Rect.lerp(miniTitleRect, st.titleRect, p)!;
            final morphSeekRect = Rect.lerp(miniSeekRect, st.seekRect, p)!;
            final morphTransportRect =
                Rect.lerp(miniTransportRect, st.transportRect, p)!
                    .shift(Offset(0, arcY));

            // Zero-overlap directional blur+slide pose for track skip (PlayBar swipe & Prev/Next!)
            final bool motionBlurOn = MotionBlurConfig.enabledOf(context);
            final bool trackAnimating =
                _outgoingSong != null && _trackCtrl.value < 0.999;
            final trackPose = trackAnimating
                ? computeSonivaTransitionPose(
                    _trackCtrl.value,
                    _trackSkipDir >= 0,
                    slidePx: lerpDouble(24.0, 48.0, p)!,
                    maxBlur: lerpDouble(5.5, 8.0, p)!,
                    minScale: 0.93,
                    blurEnabled: motionBlurOn,
                  )
                : null;
            final shownSong =
                (trackPose != null && trackPose.showingOutgoing) ? _outgoingSong : cur;
            final shownArt512 =
                shownSong != null ? widget.store.artUrl(shownSong.th, size: 512) : '';
            final shownArt120 =
                shownSong != null ? widget.store.artUrl(shownSong.th, size: 120) : '';

            // Shrinking PlayBar Glass Shell inside Dock (NO Tooltip popup; smooth chevron fade-in!)
            final barW = dm.barW;
            final collapseBtnAlpha = _smoothstep(0.46, 0.92, p);
            final dockShadow = [
              BoxShadow(
                color: Colors.black.withValues(alpha: 0.26),
                blurRadius: 16,
                offset: const Offset(0, 6),
              ),
            ];

            final (mixGradL, mixGradR) = buildMixPlayBarGradientColors(
              _xfOutSeed,
              _xfInSeed,
              dark: dockScheme.dark,
              blur: prefs.blur,
            );

            final Widget playBarShell = FrostedGlass(
              borderRadius: BorderRadius.circular(kDockHeight * 0.5),
              tint: dockScheme.dockFill(isPlaybar: true),
              blur: prefs.blur,
              width: barW,
              height: kDockHeight,
              boxShadow: dockShadow,
              child: Stack(
                fit: StackFit.expand,
                children: [
                  // Mix Dual-Jacket Left->Right Jacket Color Gradient Overlay!
                  if (xfBarVis > 0.01)
                    IgnorePointer(
                      child: Opacity(
                        opacity: xfBarVis,
                        child: DecoratedBox(
                          key: const Key('mix_playbar_gradient'),
                          decoration: BoxDecoration(
                            gradient: LinearGradient(
                              begin: Alignment.centerLeft,
                              end: Alignment.centerRight,
                              colors: [mixGradL, mixGradR],
                            ),
                          ),
                        ),
                      ),
                    ),

                  // PlayBar tap-to-expand + horizontal swipe-to-skip hit target (active when resting!)
                  if (p < 0.20)
                    Padding(
                      padding: EdgeInsets.only(
                        right: xfBarVis > 0.45
                            ? 0.0
                            : lerpDouble(
                                0.0,
                                lerpDouble(118.0, 88.0, dm.narrowP)!,
                                dm.barContentReveal,
                              )!,
                      ),
                      child: MouseRegion(
                        cursor: SystemMouseCursors.click,
                        child: GestureDetector(
                          key: const Key('playbar_expand_area'),
                          behavior: HitTestBehavior.opaque,
                          onTap: widget.onExpand,
                          onHorizontalDragEnd: (det) {
                            final vx = det.primaryVelocity ?? 0;
                            if (vx < -200) {
                              _triggerTrackSkip(1);
                            } else if (vx > 200) {
                              _triggerTrackSkip(-1);
                            }
                          },
                          child: const SizedBox.expand(),
                        ),
                      ),
                    ),

                  // 1-Icon Dock Collapse Pill when expanded (NO Tooltip hover box!)
                  if (collapseBtnAlpha > 0.01)
                    Opacity(
                      opacity: collapseBtnAlpha,
                      child: Transform.scale(
                        scale: lerpDouble(0.76, 1.0, collapseBtnAlpha)!,
                        child: Semantics(
                          button: true,
                          label: '再生バーへ戻す',
                          child: SpringPress(
                            key: const Key('dock_collapse_player'),
                            scaleTo: 0.88,
                            onTap: widget.onCollapse,
                            child: Center(
                              child: Container(
                                width: 48,
                                height: 48,
                                decoration: BoxDecoration(
                                  color: dockScheme.secondaryContainer,
                                  shape: BoxShape.circle,
                                ),
                                child: Icon(
                                  Icons.keyboard_arrow_down_rounded,
                                  size: 27,
                                  color: dockScheme.onSecondaryContainer,
                                ),
                              ),
                            ),
                          ),
                        ),
                      ),
                    ),
                ],
              ),
            );

            final bool portraitDrawerActive = st.portrait && d > 0.45;
            final double jacketMaskStrength =
                _smoothstep(0.72, 0.98, p) *
                    (st.portrait ? (1.0 - _smoothstep(0.15, 0.45, d)) : 1.0);
            final double jacketSwipeZoneW =
                lerpDouble(size.width, st.swipeZoneW, _smoothstep(0.55, 0.95, p))!;
            final double subTabReveal = _smoothstep(0.30, 0.96, d);
            final bool solidSharpReady = backdropFullUrl.isNotEmpty &&
                _SolidBleedCache.getBest(backdropFullUrl, wantPortrait, size) != null;

            final bool solidSpectrumFront = ps.artStyle.sol > 0.5;
            final Widget? audioSpectrumSlot =
                (prefs.spectrumEnabled && p > 0.35 && d < 0.78)
                    ? Positioned(
                        key: const Key('now_playing_spectrum_slot'),
                        left: 0,
                        right: 0,
                        bottom: 0,
                        height: (size.height *
                                (prefs.spectrumHeight / 100.0) *
                                0.56)
                            .clamp(130.0, 420.0),
                        child: IgnorePointer(
                          child: Opacity(
                            opacity: chromeAlpha *
                                (1.0 - _smoothstep(0.0, 0.72, d)),
                            child: AudioSpectrumView(
                              tick: widget.store.tickNotifier,
                              color: Color.lerp(
                                Color.lerp(
                                  ps.primary,
                                  ps.dark ? Colors.white : ps.onSurface,
                                  0.42 * ps.artStyle.sol,
                                )!,
                                kNothingRed,
                                0.35 *
                                    math.max(ps.artStyle.ev, ps.ctrlStyle.ev),
                              )!,
                              motionBlur: prefs.spectrumMotionBlur,
                              opacityPct: prefs.spectrumOpacity,
                              gapPct: prefs.spectrumGap,
                              smoothPct: prefs.spectrumSmoothPct,
                            ),
                          ),
                        ),
                      )
                    : null;

            final bool dockAboveStage = p > 0.40;
            final Widget dockLayerWidget = Positioned(
              key: _dockLayerKey,
              left: 0,
              right: 0,
              bottom: 0,
              height: kDockHeight + kDockBottomPad + 48.0,
              child: widget.dockBuilder(
                  context, p, dockScheme, dm, playBarShell),
            );

            return Stack(
              fit: StackFit.expand,
              children: [
                // ================================================================
                // LAYER 1: Full-Window Seamless Blooming Backdrop (+ non-Solid Spectrum behind jacket!)
                // ================================================================
                if (p > 0.001)
                  Positioned.fromRect(
                    rect: full,
                    child: IgnorePointer(
                      ignoring: p <= 0.40,
                      child: Stack(
                        fit: StackFit.expand,
                        children: [
                          // 1a) Seamless full-window smooth blurred / SolidBleed / NothingAtmosphere backdrop (GPU-cached!)
                          Opacity(
                            opacity: backdropAlpha,
                            child: RepaintBoundary(child: cachedBackdrop),
                          ),

                          // 1b) Isolated spring pause/scrub dark veil (ZERO stage/dock rebuilds on play/pause!)
                          AnimatedBuilder(
                            animation: _pauseDimCtrl,
                            builder: (_, _) {
                              final pd = _pauseDimCtrl.value.clamp(0.0, 1.0);
                              if (pd <= 0.005) return const SizedBox.shrink();
                              return ColoredBox(
                                color: Colors.black
                                    .withValues(alpha: 0.16 * pd * backdropAlpha),
                              );
                            },
                          ),

                          // 1c) Non-Solid (Material/Lean/Everything): Audio Spectrum behind jacket!
                          if (!solidSpectrumFront && audioSpectrumSlot != null)
                            audioSpectrumSlot,
                        ],
                      ),
                    ),
                  ),

                // ================================================================
                // LAYER 2 (p <= 0.40): Always-Visible Bottom Dock beneath morphing PlayBar parts
                // ================================================================
                if (widget.showDock && !dockAboveStage) dockLayerWidget,

                // ================================================================
                // LAYER 3: TRUE SINGLE-INSTANCE SHARED PARTS (ZERO DUPLICATES!)
                //   1) ONE Jacket   2) ONE Title+Artist   3) ONE WavySeekBar   4) ONE Transport Trio
                // ================================================================
                if (widget.showDock)
                  ..._buildSingleInstanceSharedParts(
                    size: size,
                    p: p,
                    d: d,
                    solidDragMix: solidDragMix,
                    solidSharpReady: solidSharpReady,
                    dm: dm,
                    st: st,
                    cs: dockScheme,
                    ps: ps,
                    prefs: prefs,
                    shownSong: shownSong,
                    shownArt512: shownArt512,
                    shownArt120: shownArt120,
                    morphArtRect: morphArtRect,
                    morphArtRad: morphArtRad,
                    morphTitleRect: morphTitleRect,
                    morphSeekRect: morphSeekRect,
                    morphTransportRect: morphTransportRect,
                    jacketMaskStrength: jacketMaskStrength,
                    jacketSwipeZoneW: jacketSwipeZoneW,
                    portraitDrawerActive: portraitDrawerActive,
                    trackPose: trackPose,
                    xfVis: xfVis,
                    xfFullVis: xfFullVis,
                    xfBarVis: xfBarVis,
                    xfStage: xfStage,
                    xfInFlyDx: xfInFlyDx,
                    xfStageMaskRight: xfStageMaskRight,
                    singleFullTarget: soloRestingArtRect,
                    rawFullArtRad: rawFullArtRad,
                    miniArtLeftRect: miniArtLeftRect,
                    playbarOrigin: origin,
                  ),

                // LAYER 3.2: Solid Jacket ONLY — Audio Spectrum rises cleanly IN FRONT OF Solid jacket!
                if (p > 0.001 && solidSpectrumFront && audioSpectrumSlot != null)
                  audioSpectrumSlot,

                // ================================================================
                // LAYER 3.5: Full-Only Interactive Chrome grouped into ONE RepaintBoundary!
                //            Expand/collapse translates & fades ONE cached GPU texture instead of 12+ loose widgets!
                // ================================================================
                if (p > 0.001)
                  Positioned.fromRect(
                    rect: full,
                    child: IgnorePointer(
                      ignoring: p <= 0.40,
                      child: Opacity(
                        opacity: chromeAlpha,
                        child: Transform.translate(
                          offset: Offset(0, chromeRiseY),
                          child: RepaintBoundary(
                            child: Stack(
                              children: [
                                // Top Header (`v`, title, EQ / Output / DSEE)
                                Positioned(
                                  left: st.padH,
                                  right: st.padH,
                                  top: st.padTop,
                                  height: 42,
                                  child: Opacity(
                                    opacity: st.portrait
                                        ? (1.0 - _smoothstep(0.0, 0.38, d))
                                        : 1.0,
                                    child: IgnorePointer(
                                      ignoring: st.portrait && d > 0.32,
                                      child: _buildTopHeader(ps, prefs),
                                    ),
                                  ),
                                ),

                                // Full-only Control Extras (Actions, Chips, Timestamps, Shuffle/Repeat, Error)
                                ..._buildFullOnlyControlExtras(
                                  st: st,
                                  ps: ps,
                                  xfFullVis: xfFullVis,
                                ),

                                // Frameless 3-Tab Panel (Queue / Lyrics / Related) with soft horizontal bleed fade mask
                                if (subTabReveal > 0.01 && _subTab != null)
                                  Positioned.fromRect(
                                    rect: Rect.fromLTRB(
                                      st.subTabPanelRect.left -
                                          math.min(20.0, st.padH),
                                      st.subTabPanelRect.top,
                                      st.subTabPanelRect.right +
                                          math.min(20.0, st.padH),
                                      st.subTabPanelRect.bottom,
                                    ),
                                    child: Opacity(
                                      opacity: subTabReveal,
                                      child: Transform.translate(
                                        offset: Offset(
                                            0, (1.0 - subTabReveal) * 22.0),
                                        child: Transform.scale(
                                          scale: 0.96 + 0.04 * subTabReveal,
                                          child: RepaintBoundary(
                                            child: _buildAnimatedSubTabSwitcher(
                                              _subTab!,
                                              ps,
                                              edgeBleed: math.min(20.0, st.padH),
                                            ),
                                          ),
                                        ),
                                      ),
                                    ),
                                  ),

                                // Bottom 3-Tab Liquid Pill Strip
                                Positioned(
                                  left: st.padH,
                                  right: st.padH,
                                  bottom: st.padBot,
                                  height: 48,
                                  child: Center(
                                    child: _buildStageStrip(ps, prefs.blur),
                                  ),
                                ),
                              ],
                            ),
                          ),
                        ),
                      ),
                    ),
                  ),

                // ================================================================
                // LAYER 3.7 (p > 0.40): Bottom Dock ALWAYS above Player Stage & Chrome
                //                       so Tabs / Collapse / Volume / Settings ALWAYS win hit-testing!
                // ================================================================
                if (widget.showDock && dockAboveStage) dockLayerWidget,

                // ================================================================
                // LAYER 3.8: Floating Dock Overlays (Volume % Frosted Pill ABOVE 3-Tab Strip
                //            so standalone BackdropFilter blurs `"関連"` & stage cleanly!)
                // ================================================================
                if (widget.showDock && widget.dockOverlayBuilder != null)
                  Positioned(
                    left: 0,
                    right: 0,
                    bottom: 0,
                    height: kDockHeight + kDockBottomPad + 48.0,
                    child: IgnorePointer(
                      child: widget.dockOverlayBuilder!(
                          context, p, dockScheme, dm),
                    ),
                  ),

                // ================================================================
                // LAYER 4: Isolated ChipMorphPopup AnimatedBuilder (ZERO rebuilds of Dock/Stage!)
                // ================================================================
                if (_popup != null)
                  AnimatedBuilder(
                    animation: _popupCtrl,
                    builder: (_, _) {
                      if (!(_popupOpen || _popupCtrl.value > 0.002) ||
                          !(p > 0.65 || _popupExternalAnchor)) {
                        return const SizedBox.shrink();
                      }
                      return _buildChipMorphPopupOverlay(
                        _popup!,
                        size,
                        _popupExternalAnchor ? widget.cs : ps,
                        prefs,
                      );
                    },
                  ),
              ],
            );
          },
        );
          },
        ),
      ),
    );
  }

  /// Renders the 4 TRUE SINGLE-INSTANCE shared parts seamlessly from PlayBar (`p=0`) to Now Playing (`p=1`).
  List<Widget> _buildSingleInstanceSharedParts({
    required Size size,
    required double p,
    required double d,
    required double solidDragMix,
    required bool solidSharpReady,
    required DockMetrics dm,
    required PlayerStageLayout st,
    required SonivaScheme cs,
    required SonivaScheme ps,
    required PrefsData prefs,
    required Song? shownSong,
    required String shownArt512,
    required String shownArt120,
    required Rect morphArtRect,
    required double morphArtRad,
    required Rect morphTitleRect,
    required Rect morphSeekRect,
    required Rect morphTransportRect,
    required double jacketMaskStrength,
    required double jacketSwipeZoneW,
    required bool portraitDrawerActive,
    required SonivaTransitionPose? trackPose,
    required double xfVis,
    required double xfFullVis,
    required double xfBarVis,
    required CrossfadeStageLayout xfStage,
    required double xfInFlyDx,
    required double xfStageMaskRight,
    required Rect singleFullTarget,
    required double rawFullArtRad,
    required Rect miniArtLeftRect,
    required Rect playbarOrigin,
  }) {
    final cur = widget.store.state.current;
    final hasSong = cur != null;
    // In narrow collapsed dock (`barW == 64`), fade Title/Seek/Transport out cleanly BEFORE the jacket
    // reaches the 64px circle on collapse (prevents overlap collision!) and reveal smoothly on hover!
    final double narrowCollapsed =
        (dm.narrowP * (1.0 - dm.barContentReveal)).clamp(0.0, 1.0);
    final double expandReveal = lerpDouble(
      _smoothstep(0.0, 0.24, p),
      _smoothstep(0.32, 0.78, p),
      narrowCollapsed,
    )!;
    final double barItemVis = lerpDouble(
            _smoothstep(0.32, 0.92, dm.barContentReveal),
            1.0,
            expandReveal)!
        .clamp(0.0, 1.0);

    Widget wrapTrackPose(Widget child, {required bool apply}) {
      if (!apply || trackPose == null) return child;
      return Transform.translate(
        offset: Offset(trackPose.tx, 0),
        child: Transform.scale(
          scale: trackPose.scale,
          child: MotionBlurOpacity(
            opacity: trackPose.opacity,
            blurSigma: quantizeBlurSigma(trackPose.blurSigma * 0.78, maxSigma: 6.0),
            child: child,
          ),
        ),
      );
    }

    // 1) SINGLE JACKET (never unmounts; morphs smoothly across Material / Solid / Lean / Everything!)
    final artSt = ps.artStyle;
    final evHaloVis =
        (artSt.ev * _smoothstep(0.45, 0.92, p) * (st.portrait ? (1.0 - _smoothstep(0.10, 0.45, d)) : 1.0))
            .clamp(0.0, 1.0);
    // Layer 3 ALWAYS renders the live 1:1 feathered Solid jacket directly over the cached stretched watercolor aura ->
    // ZERO resize squish, ZERO expand/collapse handoff flicker, and seamless mobile Solid blur-dissolve track skip!
    final sm = computeSolidExpandMorph(p);
    final drawerKeepBlur = _smoothstep(0.05, 0.50, d);
    final double solidRestFade = 1.0;
    final shadowVis = hasSong
        ? lerpDouble((artSt.mat + 0.35 * artSt.lean).clamp(0.0, 1.0), 1.0, xfFullVis)!
        : 0.75;

    // NEVER fog-feather the empty grey placeholder, AND morph Solid into crisp Material card during Mix crossfade!
    final solidFeatherStr = hasSong
        ? (artSt.sol * sm.artEdgeFeatherPrimary * (1.0 - drawerKeepBlur) * (1.0 - xfFullVis))
            .clamp(0.0, 1.0)
        : 0.0;

    final bool solidCrossDissolve =
        hasSong && artSt.sol > 0.5 && p > 0.5 && _outgoingSong != null && _trackCtrl.value < 0.999 && !_skipJacketTrackAnim;
    final String outArt512 =
        _outgoingSong != null ? widget.store.artUrl(_outgoingSong!.th, size: 512) : '';
    final String outArt120 =
        _outgoingSong != null ? widget.store.artUrl(_outgoingSong!.th, size: 120) : '';
    final String curArt512 = cur != null ? widget.store.artUrl(cur.th, size: 512) : '';
    final String curArt120 = cur != null ? widget.store.artUrl(cur.th, size: 120) : '';

    Widget buildArtImage(String u512, String u120) {
      Widget img = SonivaArt(
        url: u512,
        lowResUrl: u120,
        headers: widget.store.authHeaders,
        size: morphArtRect.width,
        radius: morphArtRad,
        cs: cs,
        animateLoad: false,
        fixedCachePx: 512,
      );
      // Match `paintSolidEdgeStretched` 3.5% inward crop (`1 / 0.93 = 1.0753x`) pixel-for-pixel so Layer 3
      // aligns seamlessly with the stretched watercolor halo & eliminates built-in CD-single JPEG side borders!
      if (solidFeatherStr > 0.02) {
        img = ClipRect(
          child: Transform.scale(
            scale: lerpDouble(1.0, 1.0753, solidFeatherStr)!,
            child: img,
          ),
        );
      }
      return img;
    }

    Widget artInner;
    if (solidCrossDissolve) {
      // Synchronized 620ms Solid watercolor dissolve: outgoing & incoming melt seamlessly in-place
      // in lockstep with the Solid background cross-fade (ZERO sideways slide or abrupt pop!)
      final ct = Curves.easeInOutCubic.transform(_trackCtrl.value.clamp(0.0, 1.0));
      final bloomSigma = quantizeBlurSigma(6.0 * math.sin(math.pi * ct), maxSigma: 6.0);
      artInner = MotionBlurOpacity(
        opacity: 1.0,
        blurSigma: bloomSigma,
        child: Stack(
          fit: StackFit.expand,
          children: [
            Opacity(
              opacity: (1.0 - ct).clamp(0.0, 1.0),
              child: buildArtImage(outArt512, outArt120),
            ),
            Opacity(
              opacity: ct.clamp(0.0, 1.0),
              child: buildArtImage(curArt512, curArt120),
            ),
          ],
        ),
      );
    } else {
      artInner = buildArtImage(shownArt512, shownArt120);
    }

    Widget artCard = (p > 0.02 && shadowVis > 0.02)
        ? AnimatedBuilder(
            animation: _pauseDimCtrl,
            child: artInner,
            builder: (_, child) {
              final pd = _pauseDimCtrl.value.clamp(0.0, 1.0);
              return DecoratedBox(
                decoration: BoxDecoration(
                  borderRadius: BorderRadius.circular(morphArtRad),
                  boxShadow: [
                    BoxShadow(
                      color: Colors.black.withValues(
                          alpha: 0.36 * p * shadowVis * (1.0 - 0.32 * pd)),
                      blurRadius: (34.0 - 10.0 * pd) * p,
                      offset: Offset(0, (14.0 - 4.0 * pd) * p),
                    ),
                  ],
                ),
                child: child,
              );
            },
          )
        : artInner;

    // True C1 zero-derivative S-curve 4-side feather with a 4px inner clip moat BEFORE `ShaderMask`:
    // In Skia, anti-aliased `dstIn` at a fractional `maskRect` leaves `(1-c)*dst` (1px outline at rest,
    // thick frame when `ImageFiltered` blurs outside `maskRect`!). Clipping child 4px strictly inside
    // `maskRect`'s `0.00` transparent band guarantees `dst == 0` at every boundary -> ZERO frame ever!
    if (solidFeatherStr > 0.02 && solidRestFade > 0.01) {
      final solidInset =
          lerpDouble(0.0, 4.0, _smoothstep(0.02, 0.30, solidFeatherStr))!;
      artCard = ClipRect(
        clipper: _InsetRectClipper(solidInset),
        child: artCard,
      );
      Color maskCol(double targetAlpha) => Color.lerp(
            Colors.white,
            Colors.white.withValues(alpha: targetAlpha),
            solidFeatherStr,
          )!;
      final a00 = maskCol(0.0);
      final a04 = maskCol(0.04);
      final a09 = maskCol(0.09);
      final a16 = maskCol(0.16);
      final a40 = maskCol(0.40);
      final a50 = maskCol(0.50);
      final a80 = maskCol(0.80);
      final a84 = maskCol(0.84);
      final secSpan = sm.artSecondarySpan.clamp(0.12, 0.26);
      artCard = ShaderMask(
        blendMode: BlendMode.dstIn,
        shaderCallback: (b) => LinearGradient(
          begin: st.portrait ? Alignment.topCenter : Alignment.centerLeft,
          end: st.portrait ? Alignment.bottomCenter : Alignment.centerRight,
          stops: const [
            0.0,
            0.03,
            0.07,
            0.13,
            0.20,
            0.26,
            0.54,
            0.65,
            0.76,
            0.86,
            0.92,
            0.96,
            1.0,
          ],
          colors: [
            a00,
            a00,
            a09,
            a40,
            a80,
            Colors.white,
            Colors.white,
            a84,
            a50,
            a16,
            a04,
            a00,
            a00,
          ],
        ).createShader(b),
        child: ShaderMask(
          blendMode: BlendMode.dstIn,
          shaderCallback: (b) => LinearGradient(
            begin: st.portrait ? Alignment.centerLeft : Alignment.topCenter,
            end: st.portrait ? Alignment.centerRight : Alignment.bottomCenter,
            stops: [
              0.0,
              0.03,
              0.07,
              secSpan * 0.62,
              secSpan,
              1.0 - secSpan,
              1.0 - secSpan * 0.62,
              0.93,
              0.97,
              1.0,
            ],
            colors: [
              a00,
              a00,
              a09,
              a50,
              Colors.white,
              Colors.white,
              a50,
              a09,
              a00,
              a00,
            ],
          ).createShader(b),
          child: artCard,
        ),
      );
    }

    final Widget jacketVisual = Stack(
      clipBehavior: Clip.none,
      fit: StackFit.expand,
      children: [
        // Everything (Nothing OS) matte hardware plinth + 4 corner L-brackets + red live LED + 5-dot Glyph bar!
        if (evHaloVis > 0.01)
          Positioned(
            left: -20,
            right: -20,
            top: -20,
            bottom: -22,
            child: IgnorePointer(
              child: CustomPaint(
                painter: _NothingArtHaloPainter(
                  strength: evHaloVis,
                  playing: widget.store.state.playing,
                  dark: ps.dark,
                ),
              ),
            ),
          ),
        Opacity(
          opacity: (hasSong ? solidRestFade : 1.0).clamp(0.0, 1.0),
          child: artCard,
        ),
        if (widget.store.state.state == 'LOADING' && p > 0.55)
          Center(
            child: Opacity(
              opacity: _smoothstep(0.55, 0.90, p),
              child: M3LoadingIndicator(size: 52, contained: true, cs: ps),
            ),
          ),
        if (_seekHintSide != 0 && p > 0.65)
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
    );

    // When Volume hovers in narrow mode, PlayBar stays stationary and simply blurs+fades in place!
    final double jacketPushVis =
        lerpDouble(dm.barPushVis, 1.0, _smoothstep(0.0, 0.20, p))!.clamp(0.0, 1.0);
    // In Solid mode, track skip uses smooth in-place cross-dissolve inside `artCard` (NEVER sideways slide!)
    Widget singleJacketChild = wrapTrackPose(
      jacketVisual,
      apply: !_skipJacketTrackAnim && !(artSt.sol > 0.5 && p > 0.5),
    );
    final bool motionBlurOn = prefs.desktopMotionBlur;
    if (jacketPushVis < 0.995) {
      final pushAlpha = (motionBlurOn
              ? Curves.easeOutCubic.transform(jacketPushVis)
              : Curves.easeInOutCubic.transform(jacketPushVis))
          .clamp(0.0, 1.0);
      final pushSigma = motionBlurOn ? (5.0 * (1.0 - jacketPushVis)) : 0.0;
      singleJacketChild = MotionBlurOpacity(
        opacity: pushAlpha,
        blurSigma: pushSigma,
        child: RepaintBoundary(child: singleJacketChild),
      );
    }

    final bool xfActiveNow = widget.store.state.isCrossfading;
    // Fade incoming jacket smoothly during right-edge crossfade entry (both PlayBar & Now Playing!)
    if (xfActiveNow && xfVis < 0.995 && (p > 0.45 || xfBarVis > 0.005 || xfFullVis > 0.005)) {
      final enterA = Curves.easeOutCubic
          .transform(((xfVis - 0.04) / 0.68).clamp(0.0, 1.0));
      singleJacketChild = Opacity(opacity: enterA, child: singleJacketChild);
    }

    final bool solidSwipeMode = hasSong && artSt.sol > 0.5 && d < 0.15 && xfFullVis < 0.15;
    final bool materialSwipeMode = artSt.mat > 0.5 || xfFullVis >= 0.15;
    // CRITICAL: Never clip the Solid feathered jacket at `st.swipeZoneW` (that caused the hard vertical edge line!)
    final double effJacketZoneW = (solidSwipeMode || xfFullVis > 0.02)
        ? size.width
        : math.max(jacketSwipeZoneW, morphArtRect.right + 48.0).clamp(1.0, size.width);

    Widget applyRightFlyFadeMask(Widget child, {Key? key}) {
      return ShaderMask(
        key: key,
        blendMode: BlendMode.dstIn,
        shaderCallback: (bounds) {
          final w = math.max(1.0, bounds.width);
          final edgeStop = (xfStageMaskRight / w).clamp(0.15, 1.0);
          final fadeStart = ((xfStageMaskRight - 84.0) / w).clamp(0.0, edgeStop);
          return LinearGradient(
            begin: Alignment.centerLeft,
            end: Alignment.centerRight,
            stops: [0.0, fadeStart, edgeStop, 1.0],
            colors: const [
              Colors.white,
              Colors.white,
              Colors.transparent,
              Colors.transparent,
            ],
          ).createShader(bounds);
        },
        child: child,
      );
    }

    Widget singleJacketDeck = RepaintBoundary(
      child: AnimatedBuilder(
        animation: _pauseDimCtrl,
        child: singleJacketChild,
        builder: (_, child) {
          final pd = _pauseDimCtrl.value.clamp(0.0, 1.0);
          final jPauseScale = lerpDouble(1.0, 1.0 - 0.075 * pd, p)!;
          return _JacketSwipeDeck(
            artRect: morphArtRect,
            portrait: st.portrait,
            scale: jPauseScale,
            maskStrength: solidSwipeMode ? 0.0 : jacketMaskStrength,
            interactive: p > 0.65 && !portraitDrawerActive,
            isMaterialSwipe: materialSwipeMode,
            isSolidSwipe: solidSwipeMode,
            onTapOverride: portraitDrawerActive && _subTab != null
                ? () => _toggleSubTab(_subTab!)
                : null,
            onDragActiveChanged: (active) {
              _solidDragCtrl.animateWith(SpringSimulation(
                SonivaMotion.spatialFast,
                _solidDragCtrl.value,
                active ? 1.0 : 0.0,
                _solidDragCtrl.velocity,
              ));
            },
            onSwipeCommit: (dir) => _triggerTrackSkip(dir, fromJacketSwipe: true),
            onDoubleTapSide: _triggerDoubleTapSeek,
            child: child!,
          );
        },
      ),
    );

    // When entering Mix crossfade on Now Playing, apply horizontal right-edge fade mask as the jacket flies in!
    if (xfActiveNow && xfFullVis > 0.005 && xfInFlyDx > 0.5 && p > 0.45) {
      singleJacketDeck = applyRightFlyFadeMask(
        singleJacketDeck,
        key: const Key('mix_in_jacket_fade_mask'),
      );
    } else if (xfActiveNow && p < 0.08 && xfBarVis > 0.005 && xfVis < 0.995) {
      // Clip right-entering PlayBar jacket cleanly to the PlayBar pill capsule so it glides in from the right edge!
      singleJacketDeck = ClipPath(
        clipper: _RRectClipper(RRect.fromRectAndRadius(
          playbarOrigin,
          const Radius.circular(kDockHeight * 0.5),
        )),
        child: singleJacketDeck,
      );
    }

    final Widget singleJacket = Positioned(
      left: 0,
      top: 0,
      width: effJacketZoneW,
      height: size.height,
      child: singleJacketDeck,
    );

    // 2) SINGLE TITLE + ARTIST (smoothly scales with compact height; generous line height prevents descender clipping!)
    final baseTitleCap = (st.titleRect.height * 0.39).clamp(16.0, 26.0);
    final fullTitleSz = st.portrait
        ? lerpDouble(baseTitleCap, 16.0, d)!
        : lerpDouble(baseTitleCap, 20.0, d)!;
    final fullArtistSz =
        lerpDouble((st.titleRect.height * 0.235).clamp(12.5, 15.5), 13.0, d)!;
    final titleSz = lerpDouble(14.0, fullTitleSz, p)!;
    final artistSz = lerpDouble(12.0, fullArtistSz, p)!;
    final showErr = p < 0.25 &&
        widget.store.state.state == 'ERROR' &&
        widget.store.state.error.isNotEmpty;
    final artistLine = showErr
        ? widget.store.state.error
        : (shownSong?.displayArtist ??
            (p < 0.5 ? 'ホームや検索から曲を選んで再生' : '曲を選んで再生'));

    final Widget titleCol = wrapTrackPose(
      Column(
        mainAxisAlignment: MainAxisAlignment.center,
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Flexible(
            child: DraggableMarquee(
              text: shownSong?.t ?? '再生中の曲はありません',
              enabled: p > 0.85 && !portraitDrawerActive,
              style: TextStyle(
                fontFamily: kFontSans,
                fontSize: titleSz,
                fontWeight: FontWeight.w600,
                color: cs.onSurface,
                height: 1.30,
              ),
            ),
          ),
          SizedBox(height: lerpDouble(0.0, 1.5, p)!),
          Flexible(
            child: _ClickableArtistText(
              key: const Key('now_playing_artist_link'),
              text: artistLine,
              enabled: p > 0.65 &&
                  !portraitDrawerActive &&
                  !showErr &&
                  shownSong != null &&
                  shownSong.displayArtist.isNotEmpty,
              style: TextStyle(
                fontFamily: kFontSans,
                fontSize: artistSz,
                color: showErr ? cs.error : cs.onSurfaceVariant,
                height: 1.28,
              ),
              hoverColor: cs.onSurface,
              onTap: shownSong != null
                  ? () {
                      widget.onCollapse();
                      unawaited(widget.store.openArtistFromSong(shownSong));
                    }
                  : null,
            ),
          ),
        ],
      ),
      apply: true,
    );
    Widget titleBody = trackPose != null ? ClipRect(child: titleCol) : titleCol;

    if (portraitDrawerActive && _subTab != null) {
      titleBody = GestureDetector(
        behavior: HitTestBehavior.opaque,
        onTap: () => _toggleSubTab(_subTab!),
        child: titleBody,
      );
    } else if (p < 0.25) {
      titleBody = IgnorePointer(child: titleBody);
    }

    final double titleXfFade =
        (1.0 - math.max(xfBarVis, _smoothstep(0.08, 0.55, xfFullVis)))
            .clamp(0.0, 1.0);
    final Widget singleTitle = Positioned.fromRect(
      rect: morphTitleRect,
      child: IgnorePointer(
        ignoring: barItemVis * titleXfFade < 0.35,
        child: Opacity(opacity: barItemVis * titleXfFade, child: titleBody),
      ),
    );

    // 1b) DUAL-JACKET MIX CROSSFADE OVERLAY (Outgoing Left Jacket + Dual BPM Chips + Dual Titles + MIX Badge!)
    final List<Widget> mixCrossfadeWidgets = [];
    final outXfSong = _xfOutSong;
    if ((xfVis > 0.005 || xfActiveNow) && outXfSong != null) {
      final outArt512 = widget.store.artUrl(outXfSong.th, size: 512);
      final outArt120 = widget.store.artUrl(outXfSong.th, size: 120);
      final liftP = 1.0 - (1.0 - p) * (1.0 - p);
      final scaleP = p * p * (3.0 - 2.0 * p);
      final xfActiveNow = widget.store.state.isCrossfading;

      mixCrossfadeWidgets.add(
        Positioned.fill(
          child: ValueListenableBuilder<TickFrame>(
          valueListenable: widget.store.tickNotifier,
          builder: (_, tk, _) {
            final xfProg = tk.crossfading
                ? tk.crossfadeProgress
                : widget.store.state.crossfadeProgress;
            final double fullOutSide =
                xfStage.dualSide * lerpDouble(1.0, 0.93, xfProg)!;
            final outFullPose = computeMixNowPlayingOutArtPose(
              singleFullTarget: singleFullTarget,
              rawFullArtRad: rawFullArtRad,
              xfStage: xfStage,
              fullOutSide: fullOutSide,
              xfVis: xfVis,
              xfProg: xfProg,
              xfActiveNow: xfActiveNow,
            );
            final double outSide =
                lerpDouble(miniArtLeftRect.width, outFullPose.rect.width, scaleP)!;
            final double outCX =
                lerpDouble(miniArtLeftRect.center.dx, outFullPose.rect.center.dx, p)!;
            final double outCY =
                lerpDouble(miniArtLeftRect.center.dy, outFullPose.rect.center.dy, liftP)!;
            final double outRad = lerpDouble(22.0, outFullPose.radius, p)!;
            final double outDrawerFade =
                (1.0 - _smoothstep(0.0, 0.35, d)).clamp(0.0, 1.0);
            final double outAlphaFull = outFullPose.alpha * outDrawerFade;
            final double outAlphaBar =
                xfBarVis * lerpDouble(1.0, 0.72, xfProg)!;
            final double outAlpha =
                lerpDouble(outAlphaBar, outAlphaFull, _smoothstep(0.10, 0.65, p))!
                    .clamp(0.0, 1.0);
            // Sync outgoing BPM + Title/Artist glide horizontally with the outgoing jacket!
            final double outGlideDx = outFullPose.rect.center.dx - xfStage.leftCX;
            final double outMetaAlpha = (xfActiveNow
                    ? Curves.easeOutCubic.transform(xfFullVis)
                    : Curves.easeInOutCubic.transform(xfFullVis))
                .clamp(0.0, 1.0);
            final double inMetaAlpha = (xfActiveNow
                    ? Curves.easeOutCubic.transform(
                        ((xfFullVis - 0.06) / 0.94).clamp(0.0, 1.0))
                    : Curves.easeInOutCubic.transform(xfFullVis))
                .clamp(0.0, 1.0);

            final double curBpmVal =
                tk.liveBpm ?? widget.store.state.bpm?.value ?? 0.0;
            final bool curBpmEst =
                tk.liveBpmEst || (widget.store.state.bpm?.isEst ?? false);
            final double outBpmVal = _xfOutBpm?.value ?? 0.0;
            final bool outBpmEst = _xfOutBpm?.isEst ?? false;

            final chipPal =
                computePlayerChipPalette(ps, widget.store.state.prefs.blur);
            Widget bpmPill(Key key, double val, bool est, double alpha) {
              if (alpha <= 0.01) return const SizedBox.shrink();
              final hasB = val >= 25.0;
              return Opacity(
                opacity: alpha.clamp(0.0, 1.0),
                child: Container(
                  key: key,
                  padding:
                      const EdgeInsets.symmetric(horizontal: 10, vertical: 4),
                  decoration: BoxDecoration(
                    color: chipPal.bpmFill,
                    borderRadius: BorderRadius.circular(99),
                  ),
                  child: Row(
                    mainAxisSize: MainAxisSize.min,
                    children: [
                      Icon(
                        est
                            ? Icons.warning_amber_rounded
                            : Icons.music_note_rounded,
                        size: 13.5,
                        color: est ? kAmberWarn : ps.primary,
                      ),
                      const SizedBox(width: 4),
                      Flexible(
                        child: Text(
                          hasB
                              ? '${val.round()}${est ? ' BPM~' : ' BPM'}'
                              : '-- BPM',
                          maxLines: 1,
                          overflow: TextOverflow.ellipsis,
                          style: TextStyle(
                            fontFamily: kFontMono,
                            fontSize: 11.5,
                            fontWeight: FontWeight.w600,
                            color: ps.onSurface,
                          ),
                        ),
                      ),
                    ],
                  ),
                ),
              );
            }

            Widget trackMeta(Key key, Song sg, double alpha) {
              if (alpha <= 0.01) return const SizedBox.shrink();
              return Opacity(
                opacity: alpha.clamp(0.0, 1.0),
                child: Column(
                  key: key,
                  crossAxisAlignment: CrossAxisAlignment.start,
                  mainAxisSize: MainAxisSize.min,
                  children: [
                    Text(
                      sg.t,
                      maxLines: 1,
                      overflow: TextOverflow.ellipsis,
                      textHeightBehavior: const TextHeightBehavior(
                        applyHeightToFirstAscent: true,
                        applyHeightToLastDescent: true,
                      ),
                      style: TextStyle(
                        fontFamily: kFontSans,
                        fontSize: 14,
                        fontWeight: FontWeight.w700,
                        color: ps.onSurface,
                        height: 1.30,
                      ),
                    ),
                    const SizedBox(height: 1.5),
                    Text(
                      sg.displayArtist,
                      maxLines: 1,
                      overflow: TextOverflow.ellipsis,
                      textHeightBehavior: const TextHeightBehavior(
                        applyHeightToFirstAscent: true,
                        applyHeightToLastDescent: true,
                      ),
                      style: TextStyle(
                        fontFamily: kFontSans,
                        fontSize: 12,
                        color: ps.onSurfaceVariant,
                        height: 1.28,
                      ),
                    ),
                  ],
                ),
              );
            }

            return Stack(
              fit: StackFit.expand,
              children: [
                // Outgoing Left Jacket (morphs seamlessly from PlayBar Left -> Now Playing Left!)
                if (outAlpha > 0.01)
                  Positioned(
                    left: outCX - outSide * 0.5,
                    top: outCY - outSide * 0.5,
                    width: outSide,
                    height: outSide,
                    child: IgnorePointer(
                      child: Opacity(
                        opacity: outAlpha,
                        child: DecoratedBox(
                          key: const Key('mix_out_jacket'),
                          decoration: BoxDecoration(
                            borderRadius: BorderRadius.circular(outRad),
                            boxShadow: p > 0.20
                                ? [
                                    BoxShadow(
                                      color: Colors.black
                                          .withValues(alpha: 0.34 * p),
                                      blurRadius: 28.0 * p,
                                      offset: Offset(0, 12.0 * p),
                                    ),
                                  ]
                                : const [],
                          ),
                          child: SonivaArt(
                            url: outArt512,
                            lowResUrl: outArt120,
                            headers: widget.store.authHeaders,
                            size: outSide,
                            radius: outRad,
                            cs: ps,
                            animateLoad: false,
                            fixedCachePx: 512,
                          ),
                        ),
                      ),
                    ),
                  ),

                // Full Now Playing Grouped Dual-Track BPM Chips + Dual Titles/Artists + Live MIX Badge!
                if (xfFullVis > 0.02 && cur != null) ...[
                  // GROUP 1: Outgoing BPM + Title/Artist glide together with the left-moving original jacket!
                  Positioned.fill(
                    child: IgnorePointer(
                      child: Transform.translate(
                        offset: Offset(outGlideDx, 0),
                        child: RepaintBoundary(
                          key: const Key('mix_out_meta_group'),
                          child: Stack(
                            clipBehavior: Clip.none,
                            children: [
                              Positioned(
                                left: xfStage.leftCX - xfStage.dualSide * 0.5,
                                top: xfStage.topChipBottom - 26.0,
                                width: xfStage.dualSide,
                                child: Align(
                                  alignment: Alignment.centerLeft,
                                  child: bpmPill(
                                    const Key('mix_xf_out_bpm'),
                                    outBpmVal,
                                    outBpmEst,
                                    outMetaAlpha * lerpDouble(1.0, 0.65, xfProg)!,
                                  ),
                                ),
                              ),
                              Positioned(
                                left: xfStage.leftCX - xfStage.dualSide * 0.5,
                                top: xfStage.labelTop,
                                width: xfStage.dualSide,
                                child: trackMeta(
                                  const Key('mix_xf_out_meta'),
                                  outXfSong,
                                  outMetaAlpha * lerpDouble(1.0, 0.62, xfProg)!,
                                ),
                              ),
                            ],
                          ),
                        ),
                      ),
                    ),
                  ),
                  // GROUP 2: Incoming BPM + Title/Artist grouped in ONE RepaintBoundary, flying in from the right!
                  Positioned.fill(
                    child: IgnorePointer(
                      child: () {
                        final Widget inMetaGroup = Transform.translate(
                          offset: Offset(xfInFlyDx, 0),
                          child: RepaintBoundary(
                            key: const Key('mix_in_meta_group'),
                            child: Stack(
                              clipBehavior: Clip.none,
                              children: [
                                Positioned(
                                  left: xfStage.rightCX - xfStage.dualSide * 0.5,
                                  top: xfStage.topChipBottom - 26.0,
                                  width: xfStage.dualSide,
                                  child: Align(
                                    alignment: Alignment.centerRight,
                                    child: bpmPill(
                                      const Key('mix_xf_in_bpm'),
                                      curBpmVal,
                                      curBpmEst,
                                      inMetaAlpha * lerpDouble(0.75, 1.0, xfProg)!,
                                    ),
                                  ),
                                ),
                                Positioned(
                                  left: xfStage.rightCX - xfStage.dualSide * 0.5,
                                  top: xfStage.labelTop,
                                  width: xfStage.dualSide,
                                  child: trackMeta(
                                    const Key('mix_xf_in_meta'),
                                    cur,
                                    inMetaAlpha * lerpDouble(0.78, 1.0, xfProg)!,
                                  ),
                                ),
                              ],
                            ),
                          ),
                        );
                        return (xfActiveNow && xfInFlyDx > 0.5)
                            ? applyRightFlyFadeMask(
                                inMetaGroup,
                                key: const Key('mix_in_meta_fade_mask'),
                              )
                            : inMetaGroup;
                      }(),
                    ),
                  ),
                  // Center live MIX indicator pill above the dual-jacket pair
                  Positioned(
                    left: (xfStage.leftCX + xfStage.rightCX) * 0.5 - 75.0,
                    top: math.max(st.padTop + 44.0, xfStage.topChipBottom - 54.0),
                    width: 150.0,
                    child: IgnorePointer(
                      child: Center(
                        child: Transform.scale(
                          scale: lerpDouble(0.88, 1.0, Curves.easeOutCubic.transform(xfFullVis))!,
                          child: Opacity(
                            opacity: Curves.easeInOutCubic.transform(xfFullVis),
                            child: Container(
                            key: const Key('mix_xf_badge'),
                            padding: const EdgeInsets.symmetric(
                                horizontal: 10, vertical: 4),
                            decoration: BoxDecoration(
                              color: ps.primaryContainer
                                  .withValues(alpha: ps.dark ? 0.72 : 0.85),
                              borderRadius: BorderRadius.circular(99),
                            ),
                            child: Row(
                              mainAxisSize: MainAxisSize.min,
                              children: [
                                Icon(Icons.graphic_eq_rounded,
                                    size: 13, color: ps.onPrimaryContainer),
                                const SizedBox(width: 4),
                                Flexible(
                                  child: Text(
                                    'MIX ${(xfProg * 100).round()}%',
                                    maxLines: 1,
                                    overflow: TextOverflow.ellipsis,
                                    style: TextStyle(
                                      fontFamily: kFontMono,
                                      fontSize: 10.5,
                                      fontWeight: FontWeight.w700,
                                      color: ps.onPrimaryContainer,
                                    ),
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
            );
          },
        ),
      ),
    );
    }

    // 3) SINGLE WAVY SEEKBAR + 4) SINGLE TRANSPORT TRIO (live 60Hz tick listener!)
    final seekAlpha =
        (st.portrait ? (1.0 - _smoothstep(0.0, 0.36, d)) : 1.0) * barItemVis;
    final skipVis = st.portrait ? (1.0 - _smoothstep(0.0, 0.36, d)) : 1.0;

    final fullSkipSz = st.portrait ? 54.0 : st.skipBtnSz;
    final miniSkipSz = lerpDouble(32.0, 24.0, dm.narrowP)!;
    final miniSkipIconSz = lerpDouble(19.0, 16.0, dm.narrowP)!;
    final miniPlaySz = lerpDouble(40.0, 34.0, dm.narrowP)!;
    final miniPlayIconSz = lerpDouble(22.0, 19.0, dm.narrowP)!;
    final skipSz = lerpDouble(miniSkipSz, fullSkipSz, p)!;
    final skipIconSz = lerpDouble(
      miniSkipIconSz,
      st.portrait ? 28.0 : lerpDouble(28.0, 23.0, d)!,
      p,
    )!;
    final playSz = lerpDouble(miniPlaySz, st.playBtnSz, p)!;
    final playIconSz = lerpDouble(
      miniPlayIconSz,
      st.portrait
          ? lerpDouble(36.0, 24.0, d)!
          : lerpDouble(36.0, 29.0, d)!,
      p,
    )!;

    final bool statePlaying = widget.store.state.playing;
    final double playRad =
        hasSong && statePlaying ? playSz * 0.34 : playSz * 0.50;

    // 3) ONE WavySeekBar (isolated 60Hz tick listener) + 4) ONE Transport Trio (rebuilds ONLY when playing flips!)
    final Widget singleSeekAndTransport = Stack(
      children: [
        if (seekAlpha > 0.01)
          Positioned.fromRect(
            rect: morphSeekRect,
            child: Opacity(
              opacity: seekAlpha,
              child: ValueListenableBuilder<TickFrame>(
                valueListenable: widget.store.tickNotifier,
                builder: (_, tk, _) {
                  final dur = math.max(1, widget.store.state.dur);
                  final pos = _scrubFrac != null
                      ? (_scrubFrac! * dur).round()
                      : tk.pos;
                  final prog = hasSong ? (pos / dur).clamp(0.0, 1.0) : 0.0;
                  return WavySeekBar(
                    progress: prog,
                    buffered: hasSong ? tk.buf.clamp(0.0, 1.0) : 0.0,
                    playing: tk.playing,
                    showWaveform: prefs.seekWaveform,
                    waveformPos: prefs.seekWaveformPos,
                    peaks: widget.store.state.waveform,
                    cs: cs,
                    expandP: p,
                    onDrag: (f) {
                      setState(() => _scrubFrac = f);
                      _syncPauseDim();
                    },
                    onSeek: (f) {
                      final ms = (f * dur).round();
                      widget.store.postAction({'cmd': 'seek', 'ms': ms});
                    },
                  );
                },
              ),
            ),
          ),

        // 4) ONE Prev / Play / Next Transport Trio! (4 Control Themes: Material / Solid / Lean / Everything!)
        Positioned.fromRect(
          rect: morphTransportRect,
          child: IgnorePointer(
            ignoring: barItemVis < 0.35,
            child: Opacity(
              opacity: barItemVis,
              child: Builder(builder: (_) {
            final ct = ps.ctrlStyle;
            final fgInk = cs.dark ? Colors.white : cs.onSurface;
            final effMat = ct.mat * p + (1.0 - p);
            final effSol = ct.sol * p;
            final effLean = ct.lean * p;
            final effEv = ct.ev * p;

            final playIconBoost =
                1.0 * effMat + 1.28 * effSol + 0.90 * effLean + 1.06 * effEv;
            final skipIconBoost =
                1.0 * effMat + 1.22 * effSol + 0.92 * effLean + 0.96 * effEv;

            final playFillW = (effMat + effEv).clamp(0.0, 1.0);
            final playBg = !hasSong
                ? cs.surfaceHighest.withValues(alpha: playFillW)
                : Color.lerp(
                    cs.primary,
                    kNothingRed,
                    (effEv / math.max(0.01, playFillW)).clamp(0.0, 1.0),
                  )!
                    .withValues(alpha: playFillW);
            final playFg = !hasSong
                ? cs.onSurfaceVariant.withValues(alpha: 0.55)
                : Color.lerp(
                    Color.lerp(
                      cs.onPrimary,
                      fgInk,
                      (effSol + effLean).clamp(0.0, 1.0),
                    )!,
                    Colors.white,
                    effEv,
                  )!;

            final skipBg = Color.lerp(
              cs.onSurface.withValues(alpha: 0.09 * effMat * p),
              (cs.dark ? const Color(0xFFEDEDED) : Colors.white)
                  .withValues(alpha: effEv),
              effEv,
            )!;
            final skipFg = !hasSong
                ? cs.onSurfaceVariant.withValues(alpha: 0.42)
                : Color.lerp(
                    Color.lerp(cs.onSurface, fgInk, (effSol + effLean).clamp(0.0, 1.0))!,
                    const Color(0xFF0D0E10),
                    effEv,
                  )!;

            final leanRingCol = effLean > 0.02
                ? fgInk.withValues(alpha: 0.88 * effLean)
                : null;
            final effPlayRad = lerpDouble(playRad, playSz * 0.5, (effSol + effLean + effEv).clamp(0.0, 1.0))!;

            Widget ringWrap(Widget child, double sz) {
              if (leanRingCol == null) return child;
              return Container(
                width: sz,
                height: sz,
                decoration: BoxDecoration(
                  shape: BoxShape.circle,
                  border: Border.all(color: leanRingCol, width: 1.5),
                ),
                alignment: Alignment.center,
                child: child,
              );
            }

            return Row(
              mainAxisAlignment: skipVis > 0.05
                  ? MainAxisAlignment.spaceBetween
                  : MainAxisAlignment.center,
              crossAxisAlignment: CrossAxisAlignment.center,
              children: [
                if (skipVis > 0.05)
                  Opacity(
                    opacity: skipVis,
                    child: ringWrap(
                      M3IconBtn(
                        icon: Icons.skip_previous_rounded,
                        size: skipSz * skipVis,
                        iconSize: skipIconSz * skipIconBoost * skipVis,
                        bg: skipBg,
                        fg: skipFg,
                        radius: skipSz * 0.5,
                        onTap: () => _triggerTrackSkip(-1),
                      ),
                      skipSz * skipVis,
                    ),
                  ),
                ringWrap(
                  M3IconBtn(
                    icon: statePlaying
                        ? Icons.pause_rounded
                        : Icons.play_arrow_rounded,
                    size: playSz,
                    iconSize: playIconSz * playIconBoost,
                    bg: playBg,
                    fg: playFg,
                    radius: effPlayRad,
                    pressedRadius: effPlayRad * 0.72,
                    onTap: () => widget.store.postAction({'cmd': 'toggle'}),
                  ),
                  playSz,
                ),
                if (skipVis > 0.05)
                  Opacity(
                    opacity: skipVis,
                    child: ringWrap(
                      M3IconBtn(
                        icon: Icons.skip_next_rounded,
                        size: skipSz * skipVis,
                        iconSize: skipIconSz * skipIconBoost * skipVis,
                        bg: skipBg,
                        fg: skipFg,
                        radius: skipSz * 0.5,
                        onTap: () => _triggerTrackSkip(1),
                      ),
                      skipSz * skipVis,
                    ),
                  ),
              ],
            );
          }),
            ),
          ),
        ),
      ],
    );

    return [singleJacket, ...mixCrossfadeWidgets, singleTitle, singleSeekAndTransport];
  }

  /// Full-only extras positioned using the EXACT same `PlayerStageLayout` coordinates!
  List<Widget> _buildFullOnlyControlExtras({
    required PlayerStageLayout st,
    required SonivaScheme ps,
    double xfFullVis = 0.0,
  }) {
    final cur = widget.store.state.current;
    final auth = widget.store.state.auth;
    final allowLike = canLikeSong(cur, auth);
    final isLiked = cur != null && widget.store.state.likedIds.contains(cur.v);
    final outName = widget.store.state.outputName.isNotEmpty
        ? widget.store.state.outputName
        : 'システム出力';
    final repOne = widget.store.state.repeat == 'ONE';
    final repOn = widget.store.state.repeat != 'OFF' &&
        widget.store.state.repeat.isNotEmpty;

    final extrasVis = st.fullCtrlExtrasAlpha;
    if (extrasVis <= 0.01) return const [];

    return [
      // Exact Mobile 3 Action Buttons (Heart / Playlist Add / Share)
      Positioned.fromRect(
        rect: st.actionsRect,
        child: IgnorePointer(
          ignoring: extrasVis < 0.25,
          child: Opacity(
            opacity: extrasVis,
            child: Row(
              mainAxisAlignment: MainAxisAlignment.end,
              children: [
                Opacity(
                  opacity: allowLike ? 1.0 : 0.34,
                  child: M3IconBtn(
                    icon: isLiked
                        ? Icons.favorite_rounded
                        : Icons.favorite_border_rounded,
                    size: st.actBtnSz,
                    iconSize: st.actBtnSz * 0.52,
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
                              snackOk: !isLiked
                                  ? '高評価に追加しました'
                                  : '高評価を解除しました',
                            ),
                  ),
                ),
                Opacity(
                  opacity: (_popup != null &&
                          (_popupOpen || _popupCtrl.value > 0.002) &&
                          _popupAnchorKey == _playlistBtnKey)
                      ? 0.0
                      : 1.0,
                  child: KeyedSubtree(
                    key: _playlistBtnKey,
                    child: M3IconBtn(
                      icon: Icons.playlist_add_rounded,
                      size: st.actBtnSz,
                      iconSize: st.actBtnSz * 0.55,
                      bg: Colors.transparent,
                      fg: cur != null
                          ? ps.onSurface
                          : ps.onSurfaceVariant.withValues(alpha: 0.4),
                      tooltip: 'セットリスト・キューに追加',
                      onTap: cur == null
                          ? null
                          : () => _openPopup(_PlayerPopup.playlist, _playlistBtnKey),
                    ),
                  ),
                ),
                M3IconBtn(
                  icon: Icons.share_rounded,
                  size: st.actBtnSz,
                  iconSize: st.actBtnSz * 0.50,
                  bg: Colors.transparent,
                  fg: cur != null
                      ? ps.onSurface
                      : ps.onSurfaceVariant.withValues(alpha: 0.4),
                  tooltip: 'リンクを共有',
                  onTap: cur == null ? null : _shareCurrentSong,
                ),
              ],
            ),
          ),
        ),
      ),

      // Status Chips Row (smooth continuous fade via `st.chipsVis`; BPM isolated so 20Hz ticks NEVER repaint chrome!)
      if (st.chipsVis > 0.01)
        Positioned.fromRect(
          rect: st.chipsRect,
          child: IgnorePointer(
            ignoring: st.chipsVis < 0.35,
            child: Opacity(
              opacity: st.chipsVis,
              child: Transform.scale(
                scale: lerpDouble(0.94, 1.0, st.chipsVis)!,
                alignment: Alignment.centerLeft,
                child: Builder(
                  builder: (_) {
                    final popupActive =
                        _popup != null && (_popupOpen || _popupCtrl.value > 0.002);
                    final hideOutputChip = popupActive &&
                        _popup == _PlayerPopup.output &&
                        _popupAnchorKey == _outputChipKey;
                    final hideBpmChip = popupActive &&
                        _popup == _PlayerPopup.bpm &&
                        _popupAnchorKey == _bpmChipKey;
                    final chipPal = computePlayerChipPalette(
                        ps, widget.store.state.prefs.blur);
                    final evCtrl = ps.ctrlStyle.ev;
                    final chipFill = chipPal.outputFill;
                    final chipFg = chipPal.outputFg;

                    return Row(
                      children: [
                        Opacity(
                          opacity: hideOutputChip ? 0.0 : 1.0,
                          child: SpringPress(
                            key: _outputChipKey,
                            scaleTo: 0.94,
                            onTap: () =>
                                _openPopup(_PlayerPopup.output, _outputChipKey),
                            child: Container(
                              padding: const EdgeInsets.symmetric(
                                  horizontal: 11, vertical: 5),
                              decoration: BoxDecoration(
                                color: chipFill,
                                borderRadius: BorderRadius.circular(99),
                              ),
                              child: Row(
                                mainAxisSize: MainAxisSize.min,
                                children: [
                                  Icon(Icons.speaker_rounded,
                                      size: 15, color: chipFg),
                                  const SizedBox(width: 6),
                                  ConstrainedBox(
                                    constraints: BoxConstraints(
                                        maxWidth:
                                            math.max(92.0, st.chipsRect.width * 0.36)),
                                    child: Text(
                                      outName,
                                      maxLines: 1,
                                      overflow: TextOverflow.ellipsis,
                                      style: TextStyle(
                                        fontFamily: evCtrl > 0.5 ? kFontMono : kFontSans,
                                        fontSize: 12,
                                        fontWeight: FontWeight.w600,
                                        color: chipFg,
                                      ),
                                    ),
                                  ),
                                ],
                              ),
                            ),
                          ),
                        ),
                        if (cur != null &&
                            widget.store.state.prefs.showSourceChip &&
                            st.chipsRect.width >= 310) ...[
                          const SizedBox(width: 7),
                          Builder(builder: (_) {
                            final kind = cur.sourceKind;
                            final srcIconCol = evCtrl > 0.5
                                ? ps.onSurface
                                : switch (kind) {
                                    TrackSourceKind.soundCloud => ps.tertiary,
                                    TrackSourceKind.local => ps.secondary,
                                    TrackSourceKind.yt || TrackSourceKind.ytm =>
                                      ps.primary,
                                  };
                            return Container(
                              key: const Key('player_source_chip'),
                              padding: const EdgeInsets.symmetric(
                                  horizontal: 10, vertical: 5),
                              decoration: BoxDecoration(
                                color: Color.lerp(
                                  ps.onSurface.withValues(alpha: 0.11),
                                  ps.dark ? const Color(0xFF0E0E0E) : Colors.white,
                                  evCtrl,
                                ),
                                borderRadius: BorderRadius.circular(99),
                              ),
                              child: Row(
                                mainAxisSize: MainAxisSize.min,
                                children: [
                                  Icon(
                                    trackSourceIcon(kind),
                                    size: 14,
                                    color: srcIconCol,
                                  ),
                                  const SizedBox(width: 5),
                                  Text(
                                    cur.resolvedPlayerChip,
                                    style: TextStyle(
                                      fontFamily:
                                          evCtrl > 0.5 ? kFontMono : kFontSans,
                                      fontSize: 11.5,
                                      fontWeight: FontWeight.w600,
                                      color: ps.onSurface,
                                    ),
                                  ),
                                ],
                              ),
                            );
                          }),
                        ],
                        const Spacer(),
                        // Isolated RepaintBoundary BPM chip: rebuilds ONLY when live BPM changes (0Hz at rest!)
                        Opacity(
                          opacity: hideBpmChip
                              ? 0.0
                              : (1.0 - _smoothstep(0.10, 0.55, xfFullVis))
                                  .clamp(0.0, 1.0),
                          child: _LiveBpmChip(
                            chipKey: _bpmChipKey,
                            tick: widget.store.tickNotifier,
                            fallbackBpm: widget.store.state.bpm?.value ?? 0.0,
                            fallbackEst: widget.store.state.bpm?.isEst ?? false,
                            hideChip: hideBpmChip,
                            ps: ps,
                            chipPal: chipPal,
                            onTap: () => _openPopup(_PlayerPopup.bpm, _bpmChipKey),
                          ),
                        ),
                      ],
                    );
                  },
                ),
              ),
            ),
          ),
        ),

      // Timestamps Row (isolated RepaintBoundary: updates ONLY when whole second changes — 1Hz instead of 20Hz!)
      Positioned.fromRect(
        rect: st.timeRect,
        child: IgnorePointer(
          child: Opacity(
            opacity: extrasVis,
            child: _LiveTimeRow(
              tick: widget.store.tickNotifier,
              durMs: widget.store.state.dur,
              scrubFrac: _scrubFrac,
              color: ps.onSurfaceVariant,
            ),
          ),
        ),
      ),

      // Shuffle Button (matte circular hardware pill in Everything!)
      Positioned.fromRect(
        rect: st.shuffleRect,
        child: IgnorePointer(
          ignoring: extrasVis < 0.25,
          child: Opacity(
            opacity: extrasVis,
            child: M3IconBtn(
              icon: Icons.shuffle_rounded,
              size: st.shufBtnSz,
              iconSize: st.shufBtnSz * 0.50,
              bg: widget.store.state.shuffle
                  ? Color.lerp(ps.secondaryContainer, kNothingRed, ps.ctrlStyle.ev)!
                  : (ps.dark ? const Color(0xFF141416) : const Color(0xFFEAEAEF))
                      .withValues(alpha: 0.92 * ps.ctrlStyle.ev),
              fg: widget.store.state.shuffle
                  ? Color.lerp(ps.onSecondaryContainer, Colors.white, ps.ctrlStyle.ev)!
                  : ps.onSurfaceVariant,
              onTap: () => widget.store.postAction({'cmd': 'shuffle'}),
            ),
          ),
        ),
      ),

      // Repeat Button
      Positioned.fromRect(
        rect: st.repeatRect,
        child: IgnorePointer(
          ignoring: extrasVis < 0.25,
          child: Opacity(
            opacity: extrasVis,
            child: M3IconBtn(
              icon: repOne ? Icons.repeat_one_rounded : Icons.repeat_rounded,
              size: st.shufBtnSz,
              iconSize: st.shufBtnSz * 0.50,
              bg: repOn
                  ? Color.lerp(ps.secondaryContainer, kNothingRed, ps.ctrlStyle.ev)!
                  : (ps.dark ? const Color(0xFF141416) : const Color(0xFFEAEAEF))
                      .withValues(alpha: 0.92 * ps.ctrlStyle.ev),
              fg: repOn
                  ? Color.lerp(ps.onSecondaryContainer, Colors.white, ps.ctrlStyle.ev)!
                  : ps.onSurfaceVariant,
              onTap: () => widget.store.postAction({'cmd': 'repeat'}),
            ),
          ),
        ),
      ),

      // Error Banner (if playback failed)
      if (widget.store.state.state == 'ERROR' &&
          widget.store.state.error.isNotEmpty)
        Positioned.fromRect(
          rect: st.errorRect,
          child: Opacity(
            opacity: extrasVis,
            child: Container(
              padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 6),
              decoration: BoxDecoration(
                color: ps.error.withValues(alpha: 0.14),
                borderRadius: BorderRadius.circular(12),
              ),
              child: Text(
                widget.store.state.error,
                maxLines: 1,
                overflow: TextOverflow.ellipsis,
                style: TextStyle(
                  fontFamily: kFontSans,
                  fontSize: 12.5,
                  color: ps.error,
                ),
              ),
            ),
          ),
        ),
    ];
  }

  /// Universal strictly non-overlapping unified-mountain switcher between `次に再生 / 歌詞 / 関連`!
  Widget _buildAnimatedSubTabSwitcher(PlayerSubTab sub, SonivaScheme ps,
      {double edgeBleed = 20.0}) {
    return SonivaTransitionSwitcher(
      key: const Key('player_subtab_switcher'),
      pageKey: sub,
      forward: _subDir >= 0,
      duration: const Duration(milliseconds: 460),
      slidePx: 140.0,
      maxBlur: 8.5,
      edgeFadePx: edgeBleed,
      activeEdgeFadePx: edgeBleed + 36.0,
      child: Padding(
        padding: EdgeInsets.symmetric(horizontal: edgeBleed),
        child: switch (sub) {
          PlayerSubTab.queue => _buildQueuePanel(ps),
          PlayerSubTab.lyrics => _buildLyricsPanel(ps),
          PlayerSubTab.related => _buildRelatedPanel(ps),
        },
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
        Expanded(
          child: IgnorePointer(
            child: Padding(
              padding: const EdgeInsets.symmetric(horizontal: 8),
              child: Column(
                mainAxisAlignment: MainAxisAlignment.center,
                children: [
                  Text(
                    '再生中',
                    maxLines: 1,
                    overflow: TextOverflow.ellipsis,
                    style: TextStyle(
                      fontFamily: kFontSans,
                      fontSize: 11.5,
                      fontWeight: FontWeight.w600,
                      color: ps.onSurfaceVariant,
                    ),
                  ),
                  Text(
                    sub,
                    maxLines: 1,
                    overflow: TextOverflow.ellipsis,
                    style: TextStyle(
                      fontFamily: kFontSans,
                      fontSize: 14,
                      fontWeight: FontWeight.w600,
                      color: ps.onSurface,
                    ),
                  ),
                ],
              ),
            ),
          ),
        ),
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
            Opacity(
              opacity: (_popup != null &&
                      (_popupOpen || _popupCtrl.value > 0.002) &&
                      _popupAnchorKey == _headerOutputBtnKey)
                  ? 0.0
                  : 1.0,
              child: KeyedSubtree(
                key: _headerOutputBtnKey,
                child: M3IconBtn(
                  icon: Icons.speaker_rounded,
                  size: 40,
                  iconSize: 20,
                  bg: ps.onSurface.withValues(alpha: 0.09),
                  fg: ps.onSurface,
                  tooltip: '出力デバイス',
                  onTap: () =>
                      _openPopup(_PlayerPopup.output, _headerOutputBtnKey),
                ),
              ),
            ),
            const SizedBox(width: 7),
            Opacity(
              opacity: (_popup != null &&
                      (_popupOpen || _popupCtrl.value > 0.002) &&
                      _popupAnchorKey == _headerQuickBtnKey)
                  ? 0.0
                  : 1.0,
              child: KeyedSubtree(
                key: _headerQuickBtnKey,
                child: M3IconBtn(
                  icon: Icons.auto_awesome_rounded,
                  size: 40,
                  iconSize: 20,
                  bg: ps.onSurface.withValues(alpha: 0.09),
                  fg: ps.onSurface,
                  tooltip: 'クイック設定',
                  onTap: () => _openPopup(_PlayerPopup.quick, _headerQuickBtnKey),
                ),
              ),
            ),
          ],
        ),
      ],
    );
  }

  Widget _buildStageStrip(SonivaScheme ps, bool blur) {
    final sel = _subTab?.index;
    final ct = ps.ctrlStyle;
    final pal = computeStageStripPalette(ps, blur);

    final bar = LiquidTabBar(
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
      pillColor: pal.activePill,
      activeFg: pal.activeFg,
      inactiveFg: pal.inactiveFg,
      fontFamily: ct.ev > 0.5 ? kFontMono : kFontSans,
      onSelect: (i) => _toggleSubTab(PlayerSubTab.values[i]),
    );

    if (pal.borderless) {
      // Solid: clean borderless floating tabs matching mobile Solid screenshot!
      return SizedBox(height: 48, child: bar);
    }
    if (pal.useFrostedGlass) {
      return FrostedGlass(
        borderRadius: BorderRadius.circular(24),
        tint: pal.containerBg,
        blur: blur,
        height: 48,
        child: bar,
      );
    }
    // Lean (translucent dark/light glass with controlled alpha!) & Everything (matte opaque capsule)
    final capsule = Container(
      height: 48,
      decoration: BoxDecoration(
        color: pal.containerBg,
        borderRadius: BorderRadius.circular(24),
      ),
      child: bar,
    );
    if (pal.useSoftBackdropBlur) {
      return ClipRRect(
        borderRadius: BorderRadius.circular(24),
        child: BackdropFilter(
          filter: buildSmoothBlurFilter(14.0),
          child: capsule,
        ),
      );
    }
    return capsule;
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
                                    {
                                      'cmd': 'import_lrc',
                                      'videoId': vid,
                                      'path': f
                                    },
                                    snackOk: 'ローカル歌詞を読み込みました',
                                  );
                                }
                              },
                            ),
                          ],
                        ),
                )
              : lyr.synced && lyr.lines.isNotEmpty
                  ? _fadeMaskVertical(
                      _SyncedLyricsView(
                        key: ValueKey(
                            'synced_lyr_${widget.store.state.current?.v ?? ''}_${lyr.lines.length}'),
                        lines: lyr.lines,
                        footer: lyr.footer,
                        tick: widget.store.tickNotifier,
                        center: center,
                        fontFamily: lyricFont,
                        fontSize: syncedSz,
                        fontWeight: syncedWeight,
                        ps: ps,
                        onSeekLine: (ms) =>
                            widget.store.postAction({'cmd': 'seek', 'ms': ms}),
                      ),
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

  /// Mobile-ported `ChipMorphPopup` shared-element M3E Container Transform:
  /// - Outside-only dim scrim cutout (preserves luminous frosted translucency on the card!)
  /// - Morphs container rect + pill->XL radius + background tint from the exact tapped chip!
  /// - Shared Icon & Shared Label/BPM-Odometer glide continuously from chip size/pos -> popup hero/header!
  /// - Critically-damped close spring (`250/1.0`) folds seamlessly back into the exact live chip!
  Widget _buildChipMorphPopupOverlay(
      _PlayerPopup pop, Size win, SonivaScheme ps, PrefsData prefs) {
    final t = _popupCtrl.value.clamp(0.0, 1.06);
    final tc = t.clamp(0.0, 1.0);
    final isBpm = pop == _PlayerPopup.bpm;
    final isOutput = pop == _PlayerPopup.output;
    final centeredHero = isBpm;

    final outName = widget.store.state.outputName.isNotEmpty
        ? widget.store.state.outputName
        : 'システム出力';
    final b = widget.store.state.bpm;

    final double cardW = math.min(win.width - 48.0, centeredHero ? 360.0 : 444.0);
    double bpmCardH() {
      double h = 156.0;
      if (b != null) {
        if (b.rangeSummary.isNotEmpty) h += 40.0;
        if (b.key.isNotEmpty) h += 36.0;
        if (b.sourceLabel.isNotEmpty) h += 28.0;
        if (b.caution.isNotEmpty) h += 76.0;
      } else {
        h += 32.0;
      }
      return h.clamp(176.0, math.min(400.0, win.height - 96.0));
    }

    final double estCardH = switch (pop) {
      _PlayerPopup.bpm => bpmCardH(),
      _PlayerPopup.output =>
        (214.0 + (widget.store.state.outputs.length + 1) * 56.0)
            .clamp(276.0, math.min(520.0, win.height - 112.0)),
      _PlayerPopup.playlist =>
        (168.0 + widget.store.library.setlists.length * 48.0)
            .clamp(190.0, math.min(460.0, win.height - 140.0)),
      _PlayerPopup.quick => 360.0,
    };
    final targetRect = Rect.fromCenter(
      center: Offset(win.width * 0.5, win.height * 0.46),
      width: cardW,
      height: estCardH,
    );
    final liveAnchor = _measureAnchorKey(_popupAnchorKey);
    final anchorRect = liveAnchor ??
        _popupAnchorRect ??
        Rect.fromCenter(center: targetRect.center, width: 112, height: 32);
    final frame = computeChipPopupMorphFrame(t, anchorRect, targetRect);

    final chipPal = computePlayerChipPalette(ps, prefs.blur);
    final bool isIconBtnAnchor = _popupExternalAnchor ||
        _popupAnchorKey == _headerOutputBtnKey ||
        _popupAnchorKey == _headerQuickBtnKey ||
        _popupAnchorKey == _playlistBtnKey;
    final Color startBg = _popupExternalAnchor
        ? (widget.store.state.outputName.isNotEmpty
            ? ps.primaryContainer
            : ps.surfaceHigh)
        : switch (_popupAnchorKey) {
            final k when k == _outputChipKey => chipPal.outputFill,
            final k when k == _bpmChipKey => chipPal.bpmFill,
            final k when k == _playlistBtnKey => Colors.transparent,
            final k when k == _headerOutputBtnKey || k == _headerQuickBtnKey =>
              ps.onSurface.withValues(alpha: 0.09),
            _ => chipPal.popupBg,
          };
    final Color endBg = chipPal.popupBg;
    final double blurRamp = chipPal.useBlur ? _smoothstep(0.06, 0.45, tc) : 0.0;
    final Color cardSurfaceCol = Color.lerp(
      startBg,
      endBg.withValues(alpha: chipPal.useBlur ? 0.76 : 0.96),
      _smoothstep(0.0, 0.55, tc),
    )!;

    // Build shared icon + shared header/hero morph + body content
    Widget bodyContent;
    switch (pop) {
      case _PlayerPopup.output:
        final activeName = widget.store.state.outputName;
        final backend = widget.store.state.outputBackend;
        final devs = ['', ...widget.store.state.outputs];
        bodyContent = Column(
          crossAxisAlignment: CrossAxisAlignment.stretch,
          children: [
            // Pinned top active-device card (never scrolls away!)
            Row(
              children: [
                Text(
                  '選択中',
                  style: TextStyle(
                    fontFamily: kFontSans,
                    fontSize: 11.5,
                    fontWeight: FontWeight.w600,
                    letterSpacing: 0.2,
                    color: ps.onSurfaceVariant,
                  ),
                ),
                const Spacer(),
                if (backend.isNotEmpty)
                  Container(
                    padding:
                        const EdgeInsets.symmetric(horizontal: 8, vertical: 2),
                    decoration: BoxDecoration(
                      color: ps.primaryContainer.withValues(alpha: 0.45),
                      borderRadius: BorderRadius.circular(99),
                    ),
                    child: Text(
                      backend,
                      style: TextStyle(
                        fontFamily: kFontMono,
                        fontSize: 10.5,
                        fontWeight: FontWeight.w600,
                        color: ps.primary,
                      ),
                    ),
                  ),
              ],
            ),
            const SizedBox(height: 6),
            Container(
              key: const Key('output_popup_active_card'),
              padding: const EdgeInsets.symmetric(horizontal: 14, vertical: 11),
              decoration: BoxDecoration(
                color: ps.primaryContainer,
                borderRadius: BorderRadius.circular(16),
              ),
              child: Row(
                children: [
                  Container(
                    width: 30,
                    height: 30,
                    decoration: BoxDecoration(
                      color: ps.onPrimaryContainer.withValues(alpha: 0.14),
                      shape: BoxShape.circle,
                    ),
                    child: Icon(
                      _outputDeviceIcon(activeName),
                      size: 17,
                      color: ps.onPrimaryContainer,
                    ),
                  ),
                  const SizedBox(width: 11),
                  Expanded(
                    child: Text(
                      activeName.isEmpty
                          ? 'システム既定のオーディオ出力'
                          : activeName,
                      maxLines: 1,
                      overflow: TextOverflow.ellipsis,
                      style: TextStyle(
                        fontFamily: kFontSans,
                        fontSize: 14,
                        fontWeight: FontWeight.w600,
                        color: ps.onPrimaryContainer,
                      ),
                    ),
                  ),
                  const SizedBox(width: 8),
                  Icon(
                    Icons.check_circle_rounded,
                    size: 19,
                    color: ps.onPrimaryContainer,
                  ),
                ],
              ),
            ),
            const SizedBox(height: 14),
            Row(
              children: [
                Text(
                  '利用可能なデバイス',
                  style: TextStyle(
                    fontFamily: kFontSans,
                    fontSize: 11.5,
                    fontWeight: FontWeight.w600,
                    letterSpacing: 0.2,
                    color: ps.onSurfaceVariant,
                  ),
                ),
                const Spacer(),
                Text(
                  '${devs.length} 件',
                  style: TextStyle(
                    fontFamily: kFontMono,
                    fontSize: 11,
                    color: ps.onSurfaceVariant.withValues(alpha: 0.78),
                  ),
                ),
              ],
            ),
            const SizedBox(height: 8),
            Expanded(
              child: SmoothDesktopScroll(
                fadeSurface: Colors.white,
                fadeStart: 14,
                fadeEnd: 20,
                padding: const EdgeInsets.only(top: 2, bottom: 6),
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.stretch,
                  children: [
                    for (int i = 0; i < devs.length; i++) ...[
                      _OutputDeviceRow(
                        label: devs[i].isEmpty
                            ? 'システム既定のオーディオ出力'
                            : devs[i],
                        subtitle: devs[i].isEmpty ? 'OS の既定出力に自動追従' : null,
                        icon: _outputDeviceIcon(devs[i]),
                        active: (devs[i].isEmpty && activeName.isEmpty) ||
                            (devs[i].isNotEmpty && devs[i] == activeName),
                        ps: ps,
                        onTap: () {
                          _dismissPopup();
                          widget.store.postAction(
                            {'cmd': 'set_output', 'name': devs[i]},
                            snackOk: '出力デバイスを切り替えました',
                          );
                        },
                      ),
                      if (i + 1 < devs.length) const SizedBox(height: 8),
                    ],
                  ],
                ),
              ),
            ),
          ],
        );

      case _PlayerPopup.bpm:
        bodyContent = SizedBox(
          width: double.infinity,
          child: Column(
            mainAxisSize: MainAxisSize.min,
            crossAxisAlignment: CrossAxisAlignment.center,
            children: [
              if (b != null) ...[
                if (b.rangeSummary.isNotEmpty)
                  Padding(
                    padding: const EdgeInsets.only(bottom: 10),
                    child: Container(
                      padding: const EdgeInsets.symmetric(
                          horizontal: 12, vertical: 4),
                      decoration: BoxDecoration(
                        color: ps.primaryContainer.withValues(alpha: 0.58),
                        borderRadius: BorderRadius.circular(99),
                      ),
                      child: Text(
                        'BPM変化: ${b.rangeSummary}',
                        style: TextStyle(
                          fontFamily: kFontSans,
                          fontSize: 12,
                          fontWeight: FontWeight.w600,
                          color: ps.onPrimaryContainer,
                        ),
                      ),
                    ),
                  ),
                if (b.key.isNotEmpty)
                  Padding(
                    padding: const EdgeInsets.only(bottom: 10),
                    child: Row(
                      mainAxisSize: MainAxisSize.min,
                      children: [
                        if (b.camelot.isNotEmpty) ...[
                          Container(
                            padding: const EdgeInsets.symmetric(
                                horizontal: 7, vertical: 2),
                            decoration: BoxDecoration(
                              color: ps.primary,
                              borderRadius: BorderRadius.circular(6),
                            ),
                            child: Text(
                              b.camelot,
                              style: TextStyle(
                                fontFamily: kFontMono,
                                fontSize: 11.5,
                                fontWeight: FontWeight.w700,
                                color: ps.onPrimary,
                              ),
                            ),
                          ),
                          const SizedBox(width: 7),
                        ],
                        Text(
                          b.key,
                          style: TextStyle(
                            fontFamily: kFontSans,
                            fontSize: 13,
                            fontWeight: FontWeight.w600,
                            color: ps.onSurfaceVariant,
                          ),
                        ),
                      ],
                    ),
                  ),
                if (b.sourceLabel.isNotEmpty)
                  Text(
                    '解析ソース: ${b.sourceLabel}',
                    textAlign: TextAlign.center,
                    style: TextStyle(
                      fontFamily: kFontSans,
                      fontSize: 12.5,
                      color: ps.onSurfaceVariant,
                    ),
                  ),
                if (b.caution.isNotEmpty)
                  Padding(
                    padding: const EdgeInsets.only(top: 10),
                    child: Container(
                      padding: const EdgeInsets.symmetric(
                          horizontal: 11, vertical: 7),
                      decoration: BoxDecoration(
                        color: kAmberWarn.withValues(alpha: 0.14),
                        borderRadius: BorderRadius.circular(12),
                      ),
                      child: Row(
                        mainAxisSize: MainAxisSize.min,
                        children: [
                          const Icon(Icons.warning_amber_rounded,
                              size: 14, color: kAmberWarn),
                          const SizedBox(width: 6),
                          Flexible(
                            child: Text(
                              b.caution,
                              textAlign: TextAlign.center,
                              style: const TextStyle(
                                fontFamily: kFontSans,
                                fontSize: 11.5,
                                color: kAmberWarn,
                              ),
                            ),
                          ),
                        ],
                      ),
                    ),
                  ),
              ] else
                Text(
                  'リアルタイム音声解析でテンポを計測中',
                  textAlign: TextAlign.center,
                  style: TextStyle(
                    fontFamily: kFontSans,
                    fontSize: 12.5,
                    color: ps.onSurfaceVariant,
                  ),
                ),
            ],
          ),
        );

      case _PlayerPopup.playlist:
        final cur = widget.store.state.current;
        final setlists = widget.store.library.setlists;
        bodyContent = Column(
          mainAxisSize: MainAxisSize.min,
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            if (cur != null) ...[
              _playlistActionRow(
                Icons.queue_play_next_rounded,
                '次に再生',
                ps,
                () {
                  _dismissPopup();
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
                  _dismissPopup();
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
                      _dismissPopup();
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
        bodyContent = Column(
          mainAxisSize: MainAxisSize.min,
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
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

    // Shared icon & shared title / BPM odometer coordinates inside `frame.cardRect`!
    final double startIconSz = isIconBtnAnchor ? 20.0 : 15.0;
    final double iconSz = lerpDouble(startIconSz, centeredHero ? 22.0 : 21.0, tc)!;
    final double startIconLeft =
        isIconBtnAnchor ? (anchorRect.width - startIconSz) * 0.5 : 11.0;
    final double startIconTop = (anchorRect.height - startIconSz) * 0.5;
    final double titleFade =
        isIconBtnAnchor ? _smoothstep(0.22, 0.74, tc) : 1.0;
    final double bodyTop = isOutput ? 76.0 : (centeredHero ? 124.0 : 66.0);
    final evCtrl = ps.ctrlStyle.ev;

    final Widget cardInner = Stack(
      fit: StackFit.expand,
      children: [
        // 2a) Extra Body Content laid out at final `targetRect` size & clipped cleanly by card RRect
        if (frame.bodyAlpha > 0.01)
          Positioned(
            left: (frame.cardRect.width - targetRect.width) * 0.5,
            top: (frame.cardRect.height - targetRect.height) * 0.5,
            width: targetRect.width,
            height: targetRect.height,
            child: IgnorePointer(
              ignoring: frame.bodyAlpha < 0.35,
              child: Opacity(
                opacity: frame.bodyAlpha,
                child: Transform.translate(
                  offset: Offset(0, frame.bodyOffsetY),
                  child: Transform.scale(
                    scale: frame.bodyScale,
                    alignment: Alignment.topCenter,
                    child: Padding(
                      padding: EdgeInsets.fromLTRB(20, bodyTop, 20, 18),
                      child: (isBpm || isOutput)
                          ? bodyContent
                          : SmoothDesktopScroll(
                              fadeSurface: Colors.white,
                              fadeStart: 12,
                              fadeEnd: 18,
                              child: bodyContent,
                            ),
                    ),
                  ),
                ),
              ),
            ),
          ),

        // 2b) Shared Header / Hero (0.0px shift from exact chip OR centered circular button!)
        if (isBpm)
          ValueListenableBuilder<TickFrame>(
            valueListenable: widget.store.tickNotifier,
            builder: (_, tk, _) {
              final curBpm = tk.liveBpm ?? b?.value ?? 0;
              final bpmEst = tk.liveBpmEst || (b?.isEst ?? false);
              final bpmIcon = bpmEst
                  ? Icons.warning_amber_rounded
                  : Icons.music_note_rounded;
              final iconCol = bpmEst
                  ? Color.lerp(
                      kAmberWarn,
                      ps.dark ? kNothingRedFgDark : kNothingRedFgLight,
                      evCtrl,
                    )!
                  : Color.lerp(ps.primary, ps.onSurface, evCtrl)!;
              final numSz = lerpDouble(12.5, 54.0, tc)!;
              final sufSz = lerpDouble(11.5, 17.5, tc)!;
              final iconLeft = lerpDouble(
                  11.0, (frame.cardRect.width - iconSz) * 0.5, tc)!;
              final iconTop = lerpDouble(startIconTop, 18.0, tc)!;
              final odoTop = lerpDouble(
                  (anchorRect.height - 17.0) * 0.5, 42.0, tc)!;
              final odoPadL = lerpDouble(30.0, 0.0, tc)!;
              return Stack(
                clipBehavior: Clip.none,
                children: [
                  Positioned(
                    left: iconLeft,
                    top: iconTop,
                    child: Icon(bpmIcon, size: iconSz, color: iconCol),
                  ),
                  Positioned(
                    left: odoPadL,
                    right: 0,
                    top: odoTop,
                    child: Align(
                      alignment: Alignment.lerp(
                          Alignment.centerLeft, Alignment.center, tc)!,
                      child: OdometerText(
                        value: curBpm,
                        suffix: bpmEst ? ' BPM~' : ' BPM',
                        fontSize: numSz,
                        fontWeight:
                            tc > 0.35 ? FontWeight.w700 : FontWeight.w600,
                        suffixFontSize: sufSz,
                        suffixFontWeight: FontWeight.w600,
                        color: Color.lerp(ps.onSurface, ps.primary, tc)!,
                        suffixColor: ps.onSurfaceVariant,
                      ),
                    ),
                  ),
                ],
              );
            },
          )
        else ...[
          // Shared Icon gliding cleanly from exact button center (10,10) OR chip left (11,y) -> popup header (20,20)!
          Positioned(
            left: lerpDouble(startIconLeft, 20.0, tc)!,
            top: lerpDouble(startIconTop, 20.0, tc)!,
            child: Icon(
              switch (pop) {
                _PlayerPopup.output => Icons.speaker_rounded,
                _PlayerPopup.playlist => Icons.playlist_add_rounded,
                _PlayerPopup.quick => Icons.auto_awesome_rounded,
                _PlayerPopup.bpm => Icons.music_note_rounded,
              },
              size: iconSz,
              color: Color.lerp(
                isIconBtnAnchor ? ps.onSurface : chipPal.outputFg,
                ps.primary,
                tc,
              )!,
            ),
          ),
          // Header title: fades out cleanly before collapsing into icon buttons, or morphs directly from Output chip!
          if (titleFade > 0.01)
            Positioned(
              left: lerpDouble(startIconLeft + startIconSz + 6.0, 51.0, tc)!,
              top: lerpDouble((anchorRect.height - 16.0) * 0.5, 17.0, tc)!,
              width: math.max(96.0, targetRect.width - (isOutput ? 136.0 : 96.0)),
              child: Opacity(
                opacity: titleFade,
                child: Column(
                  mainAxisSize: MainAxisSize.min,
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Text(
                      switch (pop) {
                        _PlayerPopup.output =>
                          isIconBtnAnchor || tc > 0.55 ? '出力デバイス' : outName,
                        _PlayerPopup.playlist => '追加先を選択',
                        _PlayerPopup.quick => '音質・表示クイック設定',
                        _PlayerPopup.bpm => 'BPM・テンポ詳細',
                      },
                      maxLines: 1,
                      overflow: TextOverflow.ellipsis,
                      style: TextStyle(
                        fontFamily: evCtrl > 0.5 ? kFontMono : kFontSans,
                        fontSize: lerpDouble(12.0, 17.5, tc)!,
                        height: 1.30,
                        fontWeight: FontWeight.w600,
                        color: Color.lerp(
                          isIconBtnAnchor ? ps.onSurface : chipPal.outputFg,
                          ps.onSurface,
                          tc,
                        )!,
                      ),
                    ),
                    if (isOutput && tc > 0.25) ...[
                      const SizedBox(height: 2),
                      Opacity(
                        opacity: ((tc - 0.25) / 0.55).clamp(0.0, 1.0),
                        child: Text(
                          '出力デバイスを選択',
                          maxLines: 1,
                          overflow: TextOverflow.ellipsis,
                          style: TextStyle(
                            fontFamily: kFontSans,
                            fontSize: 12,
                            height: 1.25,
                            color: ps.onSurfaceVariant,
                          ),
                        ),
                      ),
                    ],
                  ],
                ),
              ),
            ),
        ],

        // 2c) Top-right header actions (refresh outputs + close button)
        if (frame.closeAlpha > 0.01)
          Positioned(
            right: 14,
            top: 14,
            child: IgnorePointer(
              ignoring: frame.closeAlpha < 0.35,
              child: Opacity(
                opacity: frame.closeAlpha,
                child: Row(
                  mainAxisSize: MainAxisSize.min,
                  children: [
                    if (isOutput) ...[
                      M3IconBtn(
                        key: const Key('output_popup_refresh'),
                        icon: Icons.refresh_rounded,
                        size: 34,
                        iconSize: 18,
                        fg: ps.onSurfaceVariant,
                        tooltip: 'デバイス一覧を更新',
                        onTap: () => widget.store.postAction(
                          {'cmd': 'refresh_outputs'},
                          snackOk: 'デバイス一覧を更新しました',
                        ),
                      ),
                      const SizedBox(width: 4),
                    ],
                    M3IconBtn(
                      key: const Key('chip_popup_close'),
                      icon: Icons.close_rounded,
                      size: 34,
                      iconSize: 19,
                      fg: ps.onSurfaceVariant,
                      onTap: _dismissPopup,
                    ),
                  ],
                ),
              ),
            ),
          ),
      ],
    );

    return Stack(
      fit: StackFit.expand,
      children: [
        // 1) Mobile OutsideScrimView: dim scrim ONLY outside the morphing rounded card!
        GestureDetector(
          behavior: HitTestBehavior.opaque,
          onTap: _dismissPopup,
          child: CustomPaint(
            painter: _OutsideCutoutScrimPainter(
              cutoutRect: frame.cardRect,
              cutoutRadius: frame.radius,
              opacity: 0.52 * frame.scrimAlpha,
            ),
          ),
        ),

        // 2) Seamless Morph Card: matches exact button/chip fill at tc=0 and ramps frosted glass smoothly!
        Positioned.fromRect(
          rect: frame.cardRect,
          child: DecoratedBox(
            decoration: BoxDecoration(
              borderRadius: BorderRadius.circular(frame.radius),
              boxShadow: frame.shadowAlpha > 0.01
                  ? [
                      BoxShadow(
                        color: Colors.black
                            .withValues(alpha: 0.42 * frame.shadowAlpha),
                        blurRadius: 28 * frame.shadowAlpha,
                        offset: Offset(0, 12 * frame.shadowAlpha),
                      ),
                    ]
                  : const [],
            ),
            child: ClipRRect(
              borderRadius: BorderRadius.circular(frame.radius),
              child: quantizeBlurSigma(10.5 * blurRamp, maxSigma: 10.5) > 0.0
                  ? BackdropFilter(
                      filter: buildSmoothBlurFilter(
                          quantizeBlurSigma(10.5 * blurRamp, maxSigma: 10.5)),
                      child: ColoredBox(color: cardSurfaceCol, child: cardInner),
                    )
                  : ColoredBox(color: cardSurfaceCol, child: cardInner),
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

/// Mobile `OutsideScrimView` parity: dims ONLY outside the rounded popup card cutout
/// so frosted glass stays genuinely semi-transparent without double-darkening!
/// Isolated RepaintBoundary BPM chip that rebuilds ONLY when live BPM changes (0Hz at rest vs 20Hz!).
class _LiveBpmChip extends StatefulWidget {
  final GlobalKey chipKey;
  final ValueListenable<TickFrame> tick;
  final double fallbackBpm;
  final bool fallbackEst;
  final bool hideChip;
  final SonivaScheme ps;
  final PlayerChipPalette chipPal;
  final VoidCallback onTap;

  const _LiveBpmChip({
    required this.chipKey,
    required this.tick,
    required this.fallbackBpm,
    required this.fallbackEst,
    required this.hideChip,
    required this.ps,
    required this.chipPal,
    required this.onTap,
  });

  @override
  State<_LiveBpmChip> createState() => _LiveBpmChipState();
}

class _LiveBpmChipState extends State<_LiveBpmChip> {
  late double _bpmVal = widget.tick.value.liveBpm ?? widget.fallbackBpm;
  late bool _bpmEst = widget.tick.value.liveBpmEst || widget.fallbackEst;

  void _onTick() {
    final tk = widget.tick.value;
    final nextVal = tk.liveBpm ?? widget.fallbackBpm;
    final nextEst = tk.liveBpmEst || widget.fallbackEst;
    if ((nextVal - _bpmVal).abs() >= 0.25 || nextEst != _bpmEst) {
      setState(() {
        _bpmVal = nextVal;
        _bpmEst = nextEst;
      });
    }
  }

  @override
  void initState() {
    super.initState();
    widget.tick.addListener(_onTick);
  }

  @override
  void didUpdateWidget(covariant _LiveBpmChip oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (!identical(oldWidget.tick, widget.tick)) {
      oldWidget.tick.removeListener(_onTick);
      widget.tick.addListener(_onTick);
    }
    final tk = widget.tick.value;
    _bpmVal = tk.liveBpm ?? widget.fallbackBpm;
    _bpmEst = tk.liveBpmEst || widget.fallbackEst;
  }

  @override
  void dispose() {
    widget.tick.removeListener(_onTick);
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final hasBpm = _bpmVal >= 25.0;
    final evCtrl = widget.ps.ctrlStyle.ev;
    final bpmIconCol = _bpmEst
        ? Color.lerp(
            kAmberWarn,
            widget.ps.dark ? kNothingRedFgDark : kNothingRedFgLight,
            evCtrl,
          )!
        : Color.lerp(widget.ps.primary, widget.ps.onSurface, evCtrl)!;

    return RepaintBoundary(
      child: AnimatedOpacity(
        duration: const Duration(milliseconds: 240),
        curve: Curves.easeOutCubic,
        opacity: hasBpm ? 1.0 : 0.0,
        child: AnimatedScale(
          duration: const Duration(milliseconds: 240),
          curve: Curves.easeOutCubic,
          scale: hasBpm ? 1.0 : 0.88,
          child: IgnorePointer(
            ignoring: !hasBpm || widget.hideChip,
            child: SpringPress(
              key: widget.chipKey,
              scaleTo: 0.94,
              onTap: widget.onTap,
              child: Container(
                key: const Key('player_bpm_chip'),
                padding:
                    const EdgeInsets.symmetric(horizontal: 11, vertical: 5),
                decoration: BoxDecoration(
                  color: widget.chipPal.bpmFill,
                  borderRadius: BorderRadius.circular(99),
                ),
                child: Row(
                  mainAxisSize: MainAxisSize.min,
                  children: [
                    Icon(
                      _bpmEst
                          ? Icons.warning_amber_rounded
                          : Icons.music_note_rounded,
                      size: 15,
                      color: bpmIconCol,
                    ),
                    const SizedBox(width: 4),
                    OdometerText(
                      value: hasBpm ? _bpmVal : 0,
                      suffix: _bpmEst ? ' BPM~' : ' BPM',
                      fontSize: 12.5,
                      color: widget.ps.onSurface,
                      suffixColor: widget.ps.onSurfaceVariant,
                    ),
                  ],
                ),
              ),
            ),
          ),
        ),
      ),
    );
  }
}

/// Isolated RepaintBoundary timestamps row: rebuilds ONLY when displayed whole-second changes (1Hz vs 20Hz!).
class _LiveTimeRow extends StatefulWidget {
  final ValueListenable<TickFrame> tick;
  final int durMs;
  final double? scrubFrac;
  final Color color;

  const _LiveTimeRow({
    required this.tick,
    required this.durMs,
    required this.scrubFrac,
    required this.color,
  });

  @override
  State<_LiveTimeRow> createState() => _LiveTimeRowState();
}

class _LiveTimeRowState extends State<_LiveTimeRow> {
  late int _posSec = _calcPosMs() ~/ 1000;

  int _calcPosMs() {
    final dur = math.max(1, widget.durMs);
    return widget.scrubFrac != null
        ? (widget.scrubFrac! * dur).round()
        : widget.tick.value.pos;
  }

  void _onTick() {
    if (widget.scrubFrac != null) return;
    final nextSec = _calcPosMs() ~/ 1000;
    if (nextSec != _posSec) {
      setState(() => _posSec = nextSec);
    }
  }

  @override
  void initState() {
    super.initState();
    widget.tick.addListener(_onTick);
  }

  @override
  void didUpdateWidget(covariant _LiveTimeRow oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (!identical(oldWidget.tick, widget.tick)) {
      oldWidget.tick.removeListener(_onTick);
      widget.tick.addListener(_onTick);
    }
    _posSec = _calcPosMs() ~/ 1000;
  }

  @override
  void dispose() {
    widget.tick.removeListener(_onTick);
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final style = TextStyle(
      fontFamily: kFontMono,
      fontSize: 12,
      color: widget.color,
    );
    return RepaintBoundary(
      child: Row(
        children: [
          Text(fmtTimeMs(_posSec * 1000), style: style),
          const Spacer(),
          Text(fmtTimeMs(widget.durMs), style: style),
        ],
      ),
    );
  }
}

class _ClickableArtistText extends StatefulWidget {
  final String text;
  final bool enabled;
  final TextStyle style;
  final Color hoverColor;
  final VoidCallback? onTap;

  const _ClickableArtistText({
    super.key,
    required this.text,
    required this.enabled,
    required this.style,
    required this.hoverColor,
    this.onTap,
  });

  @override
  State<_ClickableArtistText> createState() => _ClickableArtistTextState();
}

class _ClickableArtistTextState extends State<_ClickableArtistText> {
  bool _hovered = false;

  @override
  Widget build(BuildContext context) {
    final activeHover = widget.enabled && _hovered;
    final txt = Text(
      widget.text,
      maxLines: 1,
      overflow: TextOverflow.ellipsis,
      textHeightBehavior: const TextHeightBehavior(
        applyHeightToFirstAscent: true,
        applyHeightToLastDescent: true,
      ),
      style: activeHover
          ? widget.style.copyWith(
              color: widget.hoverColor,
              decoration: TextDecoration.underline,
              decorationColor: widget.hoverColor.withValues(alpha: 0.72),
            )
          : widget.style,
    );
    if (!widget.enabled || widget.onTap == null) return txt;
    return MouseRegion(
      cursor: SystemMouseCursors.click,
      onEnter: (_) => setState(() => _hovered = true),
      onExit: (_) => setState(() => _hovered = false),
      child: GestureDetector(
        behavior: HitTestBehavior.opaque,
        onTap: widget.onTap,
        child: txt,
      ),
    );
  }
}

class _InsetRectClipper extends CustomClipper<Rect> {
  final double inset;
  const _InsetRectClipper(this.inset);

  @override
  Rect getClip(Size size) {
    final m = inset.clamp(0.0, math.min(size.width, size.height) * 0.25);
    return Rect.fromLTRB(m, m, size.width - m, size.height - m);
  }

  @override
  bool shouldReclip(covariant _InsetRectClipper old) =>
      (old.inset - inset).abs() > 0.05;
}

class _RRectClipper extends CustomClipper<Path> {
  final RRect rrect;
  const _RRectClipper(this.rrect);

  @override
  Path getClip(Size size) => Path()..addRRect(rrect);

  @override
  bool shouldReclip(covariant _RRectClipper old) => old.rrect != rrect;
}

class _OutsideCutoutScrimPainter extends CustomPainter {
  final Rect cutoutRect;
  final double cutoutRadius;
  final double opacity;

  const _OutsideCutoutScrimPainter({
    required this.cutoutRect,
    required this.cutoutRadius,
    required this.opacity,
  });

  @override
  void paint(Canvas canvas, Size size) {
    if (opacity <= 0.004) return;
    final path = Path()
      ..fillType = PathFillType.evenOdd
      ..addRect(Offset.zero & size)
      ..addRRect(RRect.fromRectAndRadius(
          cutoutRect, Radius.circular(cutoutRadius)));
    canvas.drawPath(
      path,
      Paint()..color = Colors.black.withValues(alpha: opacity.clamp(0.0, 1.0)),
    );
  }

  @override
  bool shouldRepaint(covariant _OutsideCutoutScrimPainter old) =>
      old.cutoutRect != cutoutRect ||
      old.cutoutRadius != cutoutRadius ||
      old.opacity != opacity;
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

/// Unified Single-Instance Jacket Swipe Deck:
/// - Always wraps the SINGLE `SonivaArt` from PlayBar (`interactive: false`, `maskStrength: 0`)
///   all the way to Full Now Playing (`interactive: true`, `maskStrength: 1`) -> ZERO swap snap!
/// - ALWAYS-ON asymmetric fade mask when expanded: Landscape = far-right ONLY (ZERO left fade!);
///   Portrait = BOTH left and right edges, strictly outside resting jacket!
/// - Press / Long-press spring shrink (`0.92x`) + full off-screen swipe commit + opposite-side entrance!
class _JacketSwipeDeck extends StatefulWidget {
  final Rect artRect;
  final bool portrait;
  final double scale;
  final double maskStrength;
  final bool interactive;
  final bool isMaterialSwipe;
  final bool isSolidSwipe;
  final VoidCallback? onTapOverride;
  final ValueChanged<bool>? onDragActiveChanged;
  final Widget child;
  final ValueChanged<int> onSwipeCommit;
  final ValueChanged<int> onDoubleTapSide;

  const _JacketSwipeDeck({
    required this.artRect,
    required this.portrait,
    required this.scale,
    required this.maskStrength,
    required this.interactive,
    this.isMaterialSwipe = true,
    this.isSolidSwipe = false,
    this.onTapOverride,
    this.onDragActiveChanged,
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
  // Exact mobile `solidSkipBlurSpring` for Solid blur-dissolve track skip (no sideways card slide!)
  late final AnimationController _solidBlurCtrl =
      AnimationController.unbounded(vsync: this, value: 0.0);
  bool _dragging = false;
  int _pendingDir = 0;

  @override
  void didUpdateWidget(covariant _JacketSwipeDeck oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (!widget.interactive && oldWidget.interactive) {
      _dragging = false;
      _pendingDir = 0;
      if (_pressCtrl.value != 1.0) _setPressed(false);
      if (_txCtrl.value.abs() > 0.5) {
        _txCtrl.animateWith(
            SpringSimulation(SonivaMotion.spatialFast, _txCtrl.value, 0, 0));
      }
      if (_solidBlurCtrl.value > 0.01) {
        _solidBlurCtrl.animateWith(
            SpringSimulation(SonivaMotion.effectsDefault, _solidBlurCtrl.value, 0, 0));
      }
    }
  }

  void _setPressed(bool down, {double? targetOverride}) {
    final target = targetOverride ??
        (down ? (widget.isMaterialSwipe ? 0.92 : 1.0) : 1.0);
    _pressCtrl.animateWith(SpringSimulation(
      down ? SonivaMotion.spatialFast : SonivaMotion.liquid,
      _pressCtrl.value,
      target,
      _pressCtrl.velocity,
    ));
  }

  void _onDragEnd(DragEndDetails d, double stageW) {
    _dragging = false;
    final dx = _txCtrl.value;
    final vx = d.primaryVelocity ?? 0;
    final artW = widget.artRect.width;
    final thresh = (artW * 0.24).clamp(64.0, 120.0);
    final dir = (dx <= -thresh || vx < -440)
        ? 1
        : (dx >= thresh || vx > 440)
            ? -1
            : 0;

    // 1) Solid jacket: exact mobile blur-dissolve track skip (NO sideways card slide!)
    if (widget.isSolidSwipe) {
      _txCtrl.value = 0.0;
      if (dir != 0) {
        _pendingDir = dir;
        _solidBlurCtrl
            .animateWith(SpringSimulation(
                SonivaMotion.effectsFast, _solidBlurCtrl.value, 1.0, 0))
            .whenComplete(() {
          if (!mounted || _pendingDir == 0) return;
          final dCommit = _pendingDir;
          _pendingDir = 0;
          widget.onSwipeCommit(dCommit);
          _solidBlurCtrl
              .animateWith(SpringSimulation(
                  SonivaMotion.effectsSlow, _solidBlurCtrl.value, 0.0, 0))
              .whenComplete(() => widget.onDragActiveChanged?.call(false));
        });
      } else {
        _solidBlurCtrl
            .animateWith(SpringSimulation(
                SonivaMotion.effectsDefault, _solidBlurCtrl.value, 0.0, 0))
            .whenComplete(() {
          if (!_dragging) widget.onDragActiveChanged?.call(false);
        });
      }
      return;
    }

    // 2) Material / Lean / Everything: exact mobile `JacketSwipeMath` fling + incoming spring!
    if (dir != 0) {
      _pendingDir = dir;
      if (widget.isMaterialSwipe) {
        _setPressed(true, targetOverride: 0.88);
      } else {
        _pressCtrl.value = 1.0;
      }
      final exitSpan = math.max(stageW, artW) * 1.35 + 60.0;
      final outTarget = dir > 0 ? -exitSpan : exitSpan;
      _txCtrl
          .animateWith(
              SpringSimulation(SonivaMotion.spatialFast, dx, outTarget, vx))
          .whenComplete(() {
        if (!mounted || _pendingDir == 0) return;
        final dCommit = _pendingDir;
        _pendingDir = 0;
        widget.onSwipeCommit(dCommit);
        _txCtrl.value = jacketSwipeIncomingStartTx(
          dCommit,
          artW,
          isMaterial: widget.isMaterialSwipe,
        );
        if (widget.isMaterialSwipe) {
          _pressCtrl.value = 0.90;
          _setPressed(false);
        }
        _txCtrl
            .animateWith(SpringSimulation(
              widget.isMaterialSwipe
                  ? SonivaMotion.liquid
                  : SonivaMotion.spatialDefault,
              _txCtrl.value,
              0,
              0,
            ))
            .whenComplete(() => widget.onDragActiveChanged?.call(false));
      });
    } else {
      _setPressed(false);
      _txCtrl
          .animateWith(SpringSimulation(SonivaMotion.liquid, dx, 0, vx))
          .whenComplete(() {
        if (!_dragging) widget.onDragActiveChanged?.call(false);
      });
    }
  }

  @override
  void dispose() {
    _txCtrl.dispose();
    _pressCtrl.dispose();
    _solidBlurCtrl.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    return LayoutBuilder(
      builder: (_, box) {
        final stageW = math.max(widget.artRect.width + 40.0, box.maxWidth);
        final artRect = widget.artRect;

        Widget artBox = AnimatedBuilder(
          animation: Listenable.merge([_txCtrl, _pressCtrl, _solidBlurCtrl]),
          builder: (_, child) {
            final effScale =
                widget.scale * _pressCtrl.value.clamp(0.84, 1.05);
            if (widget.isSolidSwipe) {
              final bp = _solidBlurCtrl.value.clamp(0.0, 1.0);
              final blurOn = MotionBlurConfig.enabledOf(context);
              final sigma = blurOn ? quantizeBlurSigma(9.5 * bp, maxSigma: 9.5) : 0.0;
              final alpha = blurOn
                  ? (1.0 - bp * 0.92).clamp(0.0, 1.0)
                  : (1.0 - Curves.easeInOutCubic.transform(bp)).clamp(0.0, 1.0);
              return Transform.scale(
                scale: effScale,
                child: MotionBlurOpacity(
                  opacity: alpha,
                  blurSigma: sigma,
                  child: child,
                ),
              );
            }
            final pose = computeJacketDragPose(
              _txCtrl.value,
              artRect.width,
              isMaterial: widget.isMaterialSwipe,
            );
            return Transform.translate(
              offset: Offset(pose.tx, 0),
              child: Transform.rotate(
                angle: pose.rotRad,
                child: Transform.scale(
                  scale: effScale,
                  child: Opacity(opacity: pose.alpha, child: child),
                ),
              ),
            );
          },
          child: SizedBox(
            width: artRect.width,
            height: artRect.height,
            child: widget.child,
          ),
        );

        if (widget.interactive) {
          artBox = Listener(
            behavior: HitTestBehavior.opaque,
            onPointerDown: (_) {
              if (!widget.isSolidSwipe) _setPressed(true);
            },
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
                behavior: HitTestBehavior.opaque,
                onDoubleTapDown: (d) {
                  final rel = d.localPosition.dx / math.max(1.0, artRect.width);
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
                  if (!widget.isSolidSwipe) _setPressed(true);
                  widget.onDragActiveChanged?.call(true);
                },
                onHorizontalDragUpdate: (d) {
                  _txCtrl.value += d.delta.dx;
                  if (widget.isSolidSwipe) {
                    _solidBlurCtrl.value =
                        (_txCtrl.value.abs() / math.max(80.0, artRect.width * 0.45))
                            .clamp(0.0, 0.92);
                  }
                },
                onHorizontalDragEnd: (d) => _onDragEnd(d, stageW),
                onHorizontalDragCancel: () {
                  _dragging = false;
                  _setPressed(false);
                  if (widget.isSolidSwipe) {
                    _txCtrl.value = 0.0;
                    _solidBlurCtrl
                        .animateWith(SpringSimulation(
                            SonivaMotion.effectsDefault, _solidBlurCtrl.value, 0, 0))
                        .whenComplete(() => widget.onDragActiveChanged?.call(false));
                  } else {
                    _txCtrl
                        .animateWith(
                            SpringSimulation(SonivaMotion.liquid, _txCtrl.value, 0, 0))
                        .whenComplete(() => widget.onDragActiveChanged?.call(false));
                  }
                },
                child: artBox,
              ),
            ),
          );
        } else if (widget.onTapOverride != null) {
          artBox = MouseRegion(
            cursor: SystemMouseCursors.click,
            child: GestureDetector(
              behavior: HitTestBehavior.opaque,
              onTap: widget.onTapOverride,
              child: artBox,
            ),
          );
        } else {
          artBox = IgnorePointer(child: artBox);
        }

        final Widget positioned = Stack(
          clipBehavior: Clip.none,
          children: [
            Positioned.fromRect(rect: artRect, child: artBox),
          ],
        );

        final m = widget.maskStrength.clamp(0.0, 1.0);
        if (m <= 0.01) return positioned;

        final edgeCol = Color.lerp(Colors.white, Colors.transparent, m)!;
        final midRightCol =
            Color.lerp(Colors.white, const Color(0x45FFFFFF), m)!;

        return RepaintBoundary(
          child: ClipRect(
            child: ShaderMask(
              blendMode: BlendMode.dstIn,
              shaderCallback: (bounds) => LinearGradient(
                begin: Alignment.centerLeft,
                end: Alignment.centerRight,
                stops: computeJacketFadeMaskStops(
                  artRect,
                  bounds.width,
                  widget.portrait,
                ),
                colors: widget.portrait
                    ? [edgeCol, Colors.white, Colors.white, edgeCol]
                    : [Colors.white, Colors.white, midRightCol, edgeCol],
              ).createShader(bounds),
              child: positioned,
            ),
          ),
        );
      },
    );
  }
}

/// Pure horizontal `ShaderMask` stops for Now Playing jacket swipe fade (unit-tested):
/// Guarantees the resting jacket stays 100% opaque (`alpha == 1.0`) with generous right clearance,
/// while right-swipes glide smoothly through a wide feather shifted well to the right of `artRect.right`.
List<double> computeJacketFadeMaskStops(
  Rect artRect,
  double zoneW,
  bool portrait,
) {
  final w = math.max(1.0, zoneW);
  if (portrait) {
    final leftPx = math.min(math.max(0.0, artRect.left - 12.0), w * 0.05);
    final rightPx = math.max(math.min(w, artRect.right + 12.0), w * 0.95);
    final s1 = (leftPx / w).clamp(0.0, 0.12).toDouble();
    final s2 = (rightPx / w).clamp(math.max(s1 + 0.02, 0.88), 1.0).toDouble();
    return [0.0, s1, s2, 1.0];
  }
  // Landscape: strictly keep [0 .. fadeStart] fully opaque past `artRect.right + 28px`,
  // and feather cleanly across the outer right band [fadeStart .. zoneW].
  final desiredStart = math.max(artRect.right + 28.0, w - 110.0);
  final minStart = math.min(artRect.right + 14.0, w - 18.0);
  final fadeStartPx =
      desiredStart.clamp(minStart, math.max(minStart, w - 24.0)).toDouble();
  final s0 = (fadeStartPx / w).clamp(0.0, 0.96).toDouble();
  final s1 = (s0 + (1.0 - s0) * 0.65).clamp(s0, 0.99).toDouble();
  return [0.0, s0, s1, 1.0];
}

/// Exact port of mobile `NothingArtHaloView` (`PlayerView.kt:3040-3100`):
/// Opaque matte hardware plinth (`#0E0E0E` dark / `#FFFFFF` light), 4 precision L-brackets,
/// top-left 2 micro-dots, top-right Signal Red live LED dot (`#D71921`), and bottom 5-dot Glyph bar!
class _NothingArtHaloPainter extends CustomPainter {
  final double strength;
  final bool playing;
  final bool dark;

  const _NothingArtHaloPainter({
    required this.strength,
    required this.playing,
    required this.dark,
  });

  @override
  void paint(Canvas canvas, Size size) {
    final s = strength.clamp(0.0, 1.0);
    if (s <= 0.01 || size.width <= 32 || size.height <= 32) return;
    final w = size.width;
    final h = size.height;

    // 1) Matte hardware plinth covering background dot field cleanly (zero outline border)
    const pl = 6.0;
    const pt = 6.0;
    final pr = w - 6.0;
    final pb = h - 5.0;
    final plinthR = math.min(18.0, math.min(pr - pl, pb - pt) * 0.22);
    canvas.drawRRect(
      RRect.fromRectAndRadius(
        Rect.fromLTRB(pl, pt, pr, pb),
        Radius.circular(plinthR),
      ),
      Paint()
        ..color = (dark ? const Color(0xFF0E0E0E) : Colors.white)
            .withValues(alpha: 0.98 * s),
    );

    // 2) Four precision corner registration brackets (L-ticks) outside the plinth
    const tk = 7.0;
    const o = 1.5;
    final tickPaint = Paint()
      ..style = PaintingStyle.stroke
      ..strokeCap = StrokeCap.square
      ..strokeWidth = 1.15
      ..color = (dark ? const Color(0xFF4A4A4A) : const Color(0xFF9A9A9A))
          .withValues(alpha: 0.72 * s);
    canvas.drawLine(const Offset(o, o + tk), const Offset(o, o), tickPaint);
    canvas.drawLine(const Offset(o, o), const Offset(o + tk, o), tickPaint);
    canvas.drawLine(Offset(w - o - tk, o), Offset(w - o, o), tickPaint);
    canvas.drawLine(Offset(w - o, o), Offset(w - o, o + tk), tickPaint);
    canvas.drawLine(Offset(o, h - o - tk), Offset(o, h - o), tickPaint);
    canvas.drawLine(Offset(o, h - o), Offset(o + tk, h - o), tickPaint);
    canvas.drawLine(Offset(w - o - tk, h - o), Offset(w - o, h - o), tickPaint);
    canvas.drawLine(Offset(w - o, h - o), Offset(w - o, h - o - tk), tickPaint);

    // 3) Top-left 2 micro-index dots & top-right Signal Red live LED dot (#D71921)
    final dotPaint = Paint();
    dotPaint.color = (dark ? const Color(0xFF5A5A5A) : const Color(0xFF9A9A9A))
        .withValues(alpha: s);
    canvas.drawCircle(const Offset(pl + 10.0, pt + 10.5), 1.4, dotPaint);
    canvas.drawCircle(const Offset(pl + 14.8, pt + 10.5), 1.4, dotPaint);

    final ledCol = playing
        ? kNothingRed
        : (dark ? const Color(0xFF333333) : const Color(0xFFCFCFCF));
    dotPaint.color = ledCol.withValues(alpha: s);
    canvas.drawCircle(Offset(pr - 11.0, pt + 11.0), 3.6, dotPaint);

    // 4) Bottom bezel 5-dot Glyph Matrix indicator strip
    final botY = pb - 7.0;
    const pitch = 6.8;
    final baseLit = playing ? 0.86 : 0.28;
    final glyphCol = dark ? Colors.white : const Color(0xFF1C1C1C);
    for (int i = -2; i <= 2; i++) {
      final scale = i.abs() == 2 ? 0.45 : (i.abs() == 1 ? 0.72 : 1.0);
      dotPaint.color = glyphCol.withValues(alpha: baseLit * scale * s);
      canvas.drawCircle(Offset(w * 0.5 + i * pitch, botY), 1.3, dotPaint);
    }
  }

  @override
  bool shouldRepaint(covariant _NothingArtHaloPainter old) =>
      (old.strength - strength).abs() > 0.005 ||
      old.playing != playing ||
      old.dark != dark;
}

/// Exact viewport-centered, Apple-Music-smooth Synced Lyrics View:
/// - Measures each line's real laid-out `RenderBox` via `RenderAbstractViewport.getOffsetToReveal(..., 0.50)`
///   so wrapped / large-font lines ALWAYS land in the exact vertical center of the viewport (never off-screen!).
/// - Uses constant `fontSize` + smooth GPU `Transform.scale` + opacity + subtle distance blur so text NEVER
///   re-wraps or jitters during line focus transitions!
class _SyncedLyricsView extends StatefulWidget {
  final List<LyricLine> lines;
  final String footer;
  final ValueListenable<TickFrame> tick;
  final bool center;
  final String fontFamily;
  final double fontSize;
  final FontWeight fontWeight;
  final SonivaScheme ps;
  final ValueChanged<int> onSeekLine;

  const _SyncedLyricsView({
    super.key,
    required this.lines,
    required this.footer,
    required this.tick,
    required this.center,
    required this.fontFamily,
    required this.fontSize,
    required this.fontWeight,
    required this.ps,
    required this.onSeekLine,
  });

  @override
  State<_SyncedLyricsView> createState() => _SyncedLyricsViewState();
}

class _SyncedLyricsViewState extends State<_SyncedLyricsView> {
  final SmoothScrollController _scroll = SmoothScrollController();
  late List<GlobalKey> _lineKeys =
      List.generate(widget.lines.length, (_) => GlobalKey());
  int _activeIdx = -1;
  bool _hasCenteredOnce = false;
  DateTime _manualPauseUntil = DateTime.fromMillisecondsSinceEpoch(0);
  double _lastViewportH = 0.0;
  bool _programmaticScrolling = false;

  @override
  void initState() {
    super.initState();
    _activeIdx = findActiveLyricIndex(widget.lines, widget.tick.value.pos);
    widget.tick.addListener(_onTick);
    WidgetsBinding.instance.addPostFrameCallback((_) {
      if (mounted) _centerOnLine(_activeIdx, animate: false);
    });
  }

  @override
  void didUpdateWidget(covariant _SyncedLyricsView oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (oldWidget.tick != widget.tick) {
      oldWidget.tick.removeListener(_onTick);
      widget.tick.addListener(_onTick);
    }
    if (oldWidget.lines.length != widget.lines.length) {
      _lineKeys = List.generate(widget.lines.length, (_) => GlobalKey());
      _hasCenteredOnce = false;
      _activeIdx = findActiveLyricIndex(widget.lines, widget.tick.value.pos);
      WidgetsBinding.instance.addPostFrameCallback((_) {
        if (mounted) _centerOnLine(_activeIdx, animate: false);
      });
    } else if (oldWidget.fontSize != widget.fontSize ||
        oldWidget.center != widget.center) {
      WidgetsBinding.instance.addPostFrameCallback((_) {
        if (mounted) _centerOnLine(_activeIdx, animate: true);
      });
    }
  }

  void _onTick() {
    if (!mounted) return;
    final next = findActiveLyricIndex(widget.lines, widget.tick.value.pos);
    if (next != _activeIdx) {
      setState(() => _activeIdx = next);
      if (DateTime.now().isAfter(_manualPauseUntil)) {
        WidgetsBinding.instance.addPostFrameCallback((_) {
          if (mounted) _centerOnLine(next, animate: _hasCenteredOnce);
        });
      }
    }
  }

  void _centerOnLine(int index, {required bool animate}) {
    if (index < 0 || index >= _lineKeys.length || !_scroll.hasClients) return;
    final ctx = _lineKeys[index].currentContext;
    if (ctx == null) return;
    final ro = ctx.findRenderObject();
    if (ro == null || !ro.attached) return;
    final viewport = RenderAbstractViewport.maybeOf(ro);
    if (viewport == null) return;

    final pos = _scroll.position;
    final revealed = viewport.getOffsetToReveal(ro, 0.50);
    final target = revealed.offset.clamp(pos.minScrollExtent, pos.maxScrollExtent);
    _hasCenteredOnce = true;

    if ((pos.pixels - target).abs() < 0.8) return;
    if (!animate) {
      _programmaticScrolling = true;
      _scroll.jumpTo(target);
      _programmaticScrolling = false;
      return;
    }
    _programmaticScrolling = true;
    _scroll
        .animateTo(
          target,
          duration: const Duration(milliseconds: 560),
          curve: const Cubic(0.16, 1.0, 0.30, 1.0),
        )
        .whenComplete(() => _programmaticScrolling = false);
  }

  @override
  void dispose() {
    widget.tick.removeListener(_onTick);
    _scroll.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    return LayoutBuilder(builder: (_, box) {
      final vh = math.max(180.0, box.maxHeight);
      if ((vh - _lastViewportH).abs() > 8.0) {
        _lastViewportH = vh;
        WidgetsBinding.instance.addPostFrameCallback((_) {
          if (mounted && DateTime.now().isAfter(_manualPauseUntil)) {
            _centerOnLine(_activeIdx, animate: _hasCenteredOnce);
          }
        });
      }
      final edgePad = (vh * 0.44).clamp(64.0, 280.0);

      return NotificationListener<UserScrollNotification>(
        onNotification: (n) {
          if (!_programmaticScrolling &&
              n.direction != ScrollDirection.idle) {
            _manualPauseUntil =
                DateTime.now().add(const Duration(milliseconds: 3500));
          }
          return false;
        },
        child: SmoothDesktopScroll(
          controller: _scroll,
          padding: EdgeInsets.symmetric(vertical: edgePad, horizontal: 8),
          child: Column(
            crossAxisAlignment: widget.center
                ? CrossAxisAlignment.center
                : CrossAxisAlignment.start,
            children: [
              for (int i = 0; i < widget.lines.length; i++)
                _SyncedLyricLineRow(
                  key: _lineKeys[i],
                  text: widget.lines[i].t.trim().isEmpty
                      ? '♪'
                      : widget.lines[i].t,
                  active: i == _activeIdx,
                  passed: i < _activeIdx,
                  distance: (i - _activeIdx).abs(),
                  center: widget.center,
                  fontFamily: widget.fontFamily,
                  fontSize: widget.fontSize,
                  fontWeight: widget.fontWeight,
                  color: widget.ps.onSurface,
                  onTap: () {
                    _manualPauseUntil = DateTime.fromMillisecondsSinceEpoch(0);
                    setState(() => _activeIdx = i);
                    widget.onSeekLine(widget.lines[i].s);
                    WidgetsBinding.instance.addPostFrameCallback((_) {
                      if (mounted) _centerOnLine(i, animate: true);
                    });
                  },
                ),
              if (widget.footer.isNotEmpty) ...[
                const SizedBox(height: 22),
                Text(
                  widget.footer,
                  style: TextStyle(
                    fontFamily: widget.fontFamily,
                    fontSize: 12.5,
                    color: widget.ps.onSurfaceVariant,
                  ),
                ),
              ],
            ],
          ),
        ),
      );
    });
  }
}

/// GPU-accelerated single lyric line with smooth spring scale, opacity, and subtle depth blur
/// (constant `fontSize` guarantees ZERO text re-wrapping or layout jitter during focus transitions!).
class _SyncedLyricLineRow extends StatelessWidget {
  final String text;
  final bool active;
  final bool passed;
  final int distance;
  final bool center;
  final String fontFamily;
  final double fontSize;
  final FontWeight fontWeight;
  final Color color;
  final VoidCallback onTap;

  const _SyncedLyricLineRow({
    super.key,
    required this.text,
    required this.active,
    required this.passed,
    required this.distance,
    required this.center,
    required this.fontFamily,
    required this.fontSize,
    required this.fontWeight,
    required this.color,
    required this.onTap,
  });

  @override
  Widget build(BuildContext context) {
    final targetScale = active ? 1.0 : 0.87;
    final targetAlpha = active
        ? 1.0
        : passed
            ? (distance <= 1 ? 0.36 : 0.24)
            : (distance <= 1 ? 0.52 : 0.34);
    final bool motionBlurOn = MotionBlurConfig.enabledOf(context);
    final targetBlur = (!motionBlurOn || active)
        ? 0.0
        : (distance == 1 ? 0.55 : (distance == 2 ? 1.25 : 2.0));
    // Only engage GPU blur on lines near the viewport (distance <= 4) when motion blur is ON!
    final bool blurNear = motionBlurOn && distance <= 4;

    return RepaintBoundary(
      child: SpringPress(
        scaleTo: 0.975,
        onTap: onTap,
        child: Padding(
          padding: const EdgeInsets.symmetric(vertical: 11),
          child: SizedBox(
            width: double.infinity,
            child: TweenAnimationBuilder<double>(
              tween: Tween(begin: targetScale, end: targetScale),
              duration: const Duration(milliseconds: 440),
              curve: const Cubic(0.16, 1.0, 0.30, 1.0),
              builder: (_, sc, child) => Transform.scale(
                scale: sc,
                alignment: center ? Alignment.center : Alignment.centerLeft,
                child: child,
              ),
              child: TweenAnimationBuilder<double>(
                tween: Tween(begin: targetBlur, end: targetBlur),
                duration: const Duration(milliseconds: 440),
                curve: Curves.easeOutCubic,
                builder: (_, sigma, child) => ImageFiltered(
                  enabled: blurNear && sigma > 0.12,
                  imageFilter: ImageFilter.blur(
                    sigmaX: sigma,
                    sigmaY: sigma,
                    tileMode: TileMode.decal,
                  ),
                  child: child,
                ),
                child: AnimatedOpacity(
                  duration: const Duration(milliseconds: 380),
                  curve: Curves.easeOutCubic,
                  opacity: targetAlpha,
                  child: Text(
                    text,
                    textAlign: center ? TextAlign.center : TextAlign.left,
                    style: TextStyle(
                      fontFamily: fontFamily,
                      fontSize: fontSize,
                      fontWeight: fontWeight,
                      height: 1.32,
                      color: color,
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

IconData _outputDeviceIcon(String deviceName) {
  final low = deviceName.toLowerCase();
  if (low.isEmpty) return Icons.settings_input_component_rounded;
  if (low.contains('bluetooth') ||
      low.contains('bluez') ||
      low.contains('airpods') ||
      low.contains('buds') ||
      low.contains('wh-1000') ||
      low.contains('wf-1000')) {
    return Icons.bluetooth_audio_rounded;
  }
  if (low.contains('headphone') ||
      low.contains('headset') ||
      low.contains('earphone') ||
      low.contains('ヘッドホン') ||
      low.contains('イヤホン')) {
    return Icons.headphones_rounded;
  }
  if (low.contains('hdmi') ||
      low.contains('displayport') ||
      low.contains('monitor') ||
      low.contains('nvidia') ||
      low.contains('lcd')) {
    return Icons.monitor_rounded;
  }
  if (low.contains('usb') || low.contains('dac')) {
    return Icons.usb_rounded;
  }
  return Icons.speaker_rounded;
}

class _OutputDeviceRow extends StatefulWidget {
  final String label;
  final String? subtitle;
  final IconData icon;
  final bool active;
  final SonivaScheme ps;
  final VoidCallback onTap;

  const _OutputDeviceRow({
    required this.label,
    this.subtitle,
    required this.icon,
    required this.active,
    required this.ps,
    required this.onTap,
  });

  @override
  State<_OutputDeviceRow> createState() => _OutputDeviceRowState();
}

class _OutputDeviceRowState extends State<_OutputDeviceRow> {
  bool _hover = false;

  @override
  Widget build(BuildContext context) {
    final ps = widget.ps;
    final active = widget.active;
    final bg = active
        ? ps.primaryContainer.withValues(alpha: _hover ? 0.80 : 0.68)
        : _hover
            ? ps.surfaceHigh
            : ps.surfaceContainer.withValues(alpha: 0.88);
    final fg = active ? ps.onPrimaryContainer : ps.onSurface;
    final subFg = active
        ? ps.onPrimaryContainer.withValues(alpha: 0.78)
        : ps.onSurfaceVariant;

    return MouseRegion(
      cursor: SystemMouseCursors.click,
      onEnter: (_) => setState(() => _hover = true),
      onExit: (_) => setState(() => _hover = false),
      child: SpringPress(
        scaleTo: 0.985,
        onTap: widget.onTap,
        child: AnimatedContainer(
          duration: const Duration(milliseconds: 160),
          curve: Curves.easeOutCubic,
          width: double.infinity,
          padding: const EdgeInsets.symmetric(horizontal: 13, vertical: 11),
          decoration: BoxDecoration(
            color: bg,
            borderRadius: BorderRadius.circular(14),
          ),
          child: Row(
            children: [
              Container(
                width: 30,
                height: 30,
                decoration: BoxDecoration(
                  color: active
                      ? ps.onPrimaryContainer.withValues(alpha: 0.14)
                      : ps.onSurface.withValues(alpha: 0.07),
                  shape: BoxShape.circle,
                ),
                child: Icon(widget.icon, size: 16, color: fg),
              ),
              const SizedBox(width: 11),
              Expanded(
                child: Column(
                  mainAxisSize: MainAxisSize.min,
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Text(
                      widget.label,
                      maxLines: 2,
                      overflow: TextOverflow.ellipsis,
                      style: TextStyle(
                        fontFamily: kFontSans,
                        fontSize: 13.5,
                        height: 1.28,
                        fontWeight: active ? FontWeight.w600 : FontWeight.w400,
                        color: fg,
                      ),
                    ),
                    if (widget.subtitle != null) ...[
                      const SizedBox(height: 2),
                      Text(
                        widget.subtitle!,
                        maxLines: 1,
                        overflow: TextOverflow.ellipsis,
                        style: TextStyle(
                          fontFamily: kFontSans,
                          fontSize: 11.5,
                          color: subFg,
                        ),
                      ),
                    ],
                  ],
                ),
              ),
              if (active) ...[
                const SizedBox(width: 8),
                Icon(Icons.check_rounded, size: 18, color: fg),
              ],
            ],
          ),
        ),
      ),
    );
  }
}
