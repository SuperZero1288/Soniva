import 'dart:math' as math;
import 'dart:ui' as ui;

import 'package:flutter/material.dart';
import 'package:flutter/scheduler.dart';
import 'package:flutter/services.dart';

import 'models.dart';

/// Authentic 120–240 Hz GPU port of Mobile Soniva's 3D SUPERNOVA Easter Egg
/// (`SupernovaMath.kt` + `SupernovaArt.kt`):
/// 1) Hold logo on About -> progressive tremor + screen dim + logo glides to center +
///    orbital fragments launch from left edge with real 2D orbital inertia & spin!
///    (Releasing early smoothly returns everything without breaking state!)
/// 2) Charge >= 1.0 -> radial WHITE/PEACH/CORAL/SPACE wave -> true 3D perspective camera
///    (mouse steer 2-axis yaw/pitch), 144 volumetric 3D stars, deep-Z WINE flower & clover,
///    opposing GOLD/RED/PINK/CORAL accretion disk streams, INK horizon core, arched wordmark!
/// 3) Hold singularity -> core compression -> 8-ray RED/PEACH SUPERNOVA blast -> CRT fold-to-dot
///    with PINK/CORAL phosphor trails -> BIG BANG clover/squircle bloom -> fragments fly home!

double _snRamp(double start, double end, double value) {
  final t = ((value - start) / (end - start)).clamp(0.0, 1.0);
  return t * t * (3.0 - 2.0 * t);
}

double _snEase(double start, double end, double progress,
    [double x1 = 0.42, double x2 = 0.26]) {
  final x = ((progress - start) / (end - start)).clamp(0.0, 1.0);
  if (x == 0 || x == 1) return x;
  double t = x;
  for (int i = 0; i < 6; i++) {
    final s = 1.0 - t;
    final err = 3 * s * s * t * x1 + 3 * s * t * t * x2 + t * t * t - x;
    final der = 3 * (s * s * x1 + 2 * s * t * (x2 - x1) + t * t * (1 - x2));
    if (der.abs() > 0.0001) t = (t - err / der).clamp(0.0, 1.0);
  }
  return t * t * (3.0 - 2.0 * t);
}

double _snArrival(double seconds) {
  if (seconds <= 0) return 0;
  if (seconds >= 1.25) return 1;
  final phase = 10.0 * seconds;
  return 1.0 - math.exp(-7.8 * seconds) * (math.cos(phase) + 0.78 * math.sin(phase));
}

class _OrbitBody {
  final int id;
  final double spawnNormY;
  final double w;
  final double h;
  final double detachCharge;
  final double dir;
  final double boost;
  final double launchSpin;
  final double launchVx;
  final double launchVy;
  final Color color;

  bool detached = false;
  bool absorbed = false;
  double x = 0, y = 0, vx = 0, vy = 0, rot = 0, spin = 0, scale = 1, alpha = 1;
  double relX = 0, relY = 0, relVx = 0, relVy = 0, relRot = 0, relScale = 1, relAlpha = 1;
  bool capturedRelease = false;

  _OrbitBody({
    required this.id,
    required this.spawnNormY,
    required this.w,
    required this.h,
    required this.detachCharge,
    required this.dir,
    required this.boost,
    required this.launchSpin,
    required this.launchVx,
    required this.launchVy,
    required this.color,
  });
}

class _HomeFrag {
  final double targetX, targetY, dx, dy, spin, delay, peak, land, flightSize;
  final Color color;
  _HomeFrag(this.targetX, this.targetY, int i, this.color)
      : dx = math.cos(i * math.pi * (3 - math.sqrt(5)) + ((i * 37) % 100) * 0.0054) *
            (0.28 + ((i * 53) % 100) * 0.0020),
        dy = math.sin(i * math.pi * (3 - math.sqrt(5)) + ((i * 37) % 100) * 0.0054) *
            (0.28 + ((i * 53) % 100) * 0.0020),
        spin = 66.0 * (i.isEven ? 1 : -1),
        delay = 0.14 + ((i * 29) % 100) * 0.0011,
        peak = 0.14 + ((i * 29) % 100) * 0.0011 + 0.23,
        land = 0.72 + ((i * 41) % 100) * 0.0024,
        flightSize = 0.48 + ((i * 19) % 100) * 0.0028;
}

class SupernovaOverlay extends StatefulWidget {
  final Offset logoOrigin;
  final SonivaScheme cs;
  final void Function({required bool goHome}) onComplete;

  const SupernovaOverlay({
    super.key,
    required this.logoOrigin,
    required this.cs,
    required this.onComplete,
  });

  @override
  State<SupernovaOverlay> createState() => _SupernovaOverlayState();
}

class _SupernovaOverlayState extends State<SupernovaOverlay>
    with SingleTickerProviderStateMixin {
  static const double _holdSec = 4.6;
  static const double _coreHoldSec = 2.35;
  static const double _ignition = 0.21;
  static const double _bang = 1.62;
  static const double _homeEnd = _bang + 2.05;

  late final Ticker _ticker;
  Duration _last = Duration.zero;
  ui.Image? _wordmark;

  double _charge = 0;
  bool _returning = false;
  double _releasedAt = 0;
  double _releaseTime = 0;
  double _age = 0;
  double _elapsed = 0;
  double _tilt = 0, _targetTilt = 0, _tiltSpeed = 0;
  double _tiltY = 0, _targetTiltY = 0, _tiltYSpeed = 0;
  bool _pressingCore = false;
  double _compression = 0;
  double _travel = 0;
  double _novaAge = -1;
  bool _done = false;

  late final List<_OrbitBody> _bodies;
  late final List<_HomeFrag> _frags;

  // Precomputed 144 3D starfield coordinates
  static const int _starCount = 144;
  final List<double> _starDirX =
      List.generate(_starCount, (i) => math.cos(2.399963 * i));
  final List<double> _starDirY =
      List.generate(_starCount, (i) => math.sin(2.399963 * i));
  final List<double> _starRadial =
      List.generate(_starCount, (i) => 168.0 + ((i * 0.618034) % 1.0) * 540.0);
  final List<double> _starPhase =
      List.generate(_starCount, (i) => (i * 0.17713) % 1.0);

  @override
  void initState() {
    super.initState();
    final rng = math.Random(1337);
    final pal = [
      widget.cs.primaryContainer,
      widget.cs.secondaryContainer,
      widget.cs.tertiaryContainer,
      widget.cs.primary,
      const Color(0xFFFF80B1),
      const Color(0xFFAE0639),
    ];
    _bodies = List.generate(22, (i) {
      final prog = i / 21.0;
      final dir = rng.nextDouble() < 0.42 ? -1.0 : 1.0;
      final w = 52.0 + rng.nextDouble() * 48.0;
      return _OrbitBody(
        id: i,
        spawnNormY: 0.10 + 0.78 * ((i + 0.5) / 22.0),
        w: w,
        h: w,
        detachCharge: 0.215 + prog * (0.37 - 0.215),
        dir: dir,
        boost: 0.85 + rng.nextDouble() * 0.65,
        launchSpin: (i.isEven ? 1 : -1) * (285 + rng.nextDouble() * 420),
        launchVx: 130 + rng.nextDouble() * 165,
        launchVy: (rng.nextDouble() - 0.5) * 140 - 30,
        color: pal[i % pal.length],
      );
    });
    _frags = List.generate(18, (i) {
      final c = i % 6;
      final r = i ~/ 6;
      return _HomeFrag(
        0.16 + c * 0.135,
        0.24 + r * 0.20,
        i,
        pal[i % pal.length],
      );
    });

    _loadWordmark();
    _ticker = createTicker(_step)..start();
  }

  Future<void> _loadWordmark() async {
    try {
      final data = await rootBundle.load('assets/images/supernova_wordmark.png');
      final codec = await ui.instantiateImageCodec(data.buffer.asUint8List());
      final frame = await codec.getNextFrame();
      if (mounted) setState(() => _wordmark = frame.image);
    } catch (_) {}
  }

  bool get _born => _charge >= 1.0;
  bool get _exploding => _novaAge >= 0.0;

  void _step(Duration elapsed) {
    if (_done) return;
    final dt = _last == Duration.zero
        ? 1 / 120
        : ((elapsed - _last).inMicroseconds / 1e6).clamp(0.001, 0.04);
    _last = elapsed;
    _elapsed += dt;

    if (_born) {
      _age += dt;
      _tiltSpeed += ((_targetTilt - _tilt) * 175 - 19 * _tiltSpeed) * dt;
      _tilt += _tiltSpeed * dt;
      _tiltYSpeed += ((_targetTiltY - _tiltY) * 175 - 19 * _tiltYSpeed) * dt;
      _tiltY += _tiltYSpeed * dt;
      if (_exploding) {
        _novaAge += dt;
        if (_novaAge >= _homeEnd) {
          _done = true;
          _ticker.stop();
          widget.onComplete(goHome: true);
          return;
        }
      } else {
        final rate = _pressingCore ? 1.0 / _coreHoldSec : -2.1;
        _compression = (_compression + rate * dt).clamp(0.0, 1.0);
        if (_compression >= 1.0) {
          _novaAge = 0.0;
          _pressingCore = false;
        }
      }
      _travel += dt * _compression * _compression * (1.0 - _snRamp(0, _ignition, _novaAge));
    } else if (_returning) {
      _releaseTime += dt;
      final t = (_releaseTime / (0.24 + 1.48 * _releasedAt)).clamp(0.0, 1.0);
      final carry = math.max(0.0, math.min(0.999 - _releasedAt, _releasedAt * 0.22));
      _charge = _releasedAt * (1.0 - _snRamp(0, 1, t)) + carry * t * (1 - t) * (1 - t);
      if (_charge <= 0.001) {
        _done = true;
        _ticker.stop();
        widget.onComplete(goHome: false);
        return;
      }
    } else {
      _charge = (_charge + dt / _holdSec).clamp(0.0, 1.0);
    }

    // Step orbiting Home bodies before singularity birth
    if (!_born) {
      final sz = MediaQuery.sizeOf(context);
      final fx = sz.width * 0.5;
      final fy = sz.height * 0.5;
      for (final b in _bodies) {
        final sx = -(b.w * 0.55 + 14);
        final sy = b.spawnNormY * sz.height;
        if (_returning) {
          if (!b.detached) continue;
          if (!b.capturedRelease) {
            b.capturedRelease = true;
            b.relX = b.x;
            b.relY = b.y;
            b.relVx = b.vx;
            b.relVy = b.vy;
            b.relRot = b.rot;
            b.relScale = b.scale;
            b.relAlpha = b.alpha;
          }
          final u = ((_releasedAt - _charge) /
                  math.max(0.01, _releasedAt - (b.detachCharge - 0.075)))
              .clamp(0.0, 1.0);
          final t = u * (2.0 - u);
          final drift = (1.0 - math.exp(-_releaseTime * 14.0)) * (1.0 - t) * 0.072;
          final curve = b.dir * t * (1.0 - t) * 0.66;
          b.x = b.relX + (sx - b.relX) * t + b.relVx * drift - (sy - b.relY) * curve;
          b.y = b.relY + (sy - b.relY) * t + b.relVy * drift + (sx - b.relX) * curve;
          b.rot = ((b.relRot % 360 + 540) % 360 - 180) * (1 - t);
          b.scale = b.relScale + (1 - b.relScale) * t;
          b.alpha = b.relAlpha * (1 - t);
          if (u >= 1.0) b.detached = false;
        } else {
          if (!b.detached) {
            if (_charge >= b.detachCharge) {
              b.detached = true;
              b.x = sx;
              b.y = sy;
              b.vx = b.launchVx;
              b.vy = b.launchVy;
              b.spin = b.launchSpin;
              b.scale = 1.0;
              b.alpha = 1.0;
            }
          } else if (!b.absorbed) {
            final prog = _snRamp(0.215, 1.0, _charge);
            final windup = prog * (0.32 + 0.68 * prog);
            final fall = _snRamp(0.805, 0.995, _charge);
            final omega = (4.5 + 10.4 * windup) * b.boost * b.dir;
            final speedLimit = 430.0 + 700.0 * windup;
            final targetSpin = b.launchSpin * (1 + 0.5 * windup) +
                (b.launchSpin >= 0 ? 1 : -1) * 320 * b.boost * windup;
            final damping = 7.0 + 17.0 * fall;
            final dx = b.x - fx;
            final dy = b.y - fy;
            final dist = math.max(0.1, math.sqrt(dx * dx + dy * dy));
            final drive = omega *
                math.min(1.0, speedLimit / math.max(1.0, dist * omega.abs()));
            final pull = drive * drive + 8.0 + 23.0 * windup + 430.0 * fall;
            b.vx += (-dx * pull - (b.vx + dy * drive) * damping) * dt;
            b.vy += (-dy * pull - (b.vy - dx * drive) * damping) * dt;
            b.x += b.vx * dt;
            b.y += b.vy * dt;
            b.spin += (targetSpin - b.spin) * math.min(1.0, 4.0 * dt);
            b.rot += b.spin * dt;
            final near = _snRamp(0, 65, dist);
            final targetSize = (0.48 + near * 0.40) * (1.0 - fall);
            b.scale += (targetSize - b.scale) * (1.0 - math.exp(-(9 + 16 * fall) * dt));
            b.alpha = 1.0 - _snRamp(0.985, 0.996, _charge);
            b.absorbed = b.alpha <= 0.001;
          }
        }
      }
    }

    setState(() {});
  }

  void _onPointerUp() {
    if (_exploding) return; // Block all input during Big Bang home return!
    _pressingCore = false;
    _targetTilt = 0;
    _targetTiltY = 0;
    if (!_born && !_returning) {
      _returning = true;
      _releasedAt = _charge;
    }
  }

  @override
  void dispose() {
    _ticker.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final size = MediaQuery.sizeOf(context);
    return Listener(
      behavior: HitTestBehavior.opaque,
      onPointerDown: (_) {
        if (_born && !_exploding) {
          _pressingCore = true;
          _targetTilt = 0;
          _targetTiltY = 0;
        }
      },
      onPointerMove: (e) {
        if (_born && !_exploding && !_pressingCore) {
          _targetTilt = (e.localPosition.dx / math.max(1, size.width)).clamp(0, 1) - 0.5;
          _targetTiltY = (e.localPosition.dy / math.max(1, size.height)).clamp(0, 1) - 0.5;
        }
      },
      onPointerHover: (e) {
        if (_born && !_exploding && !_pressingCore) {
          _targetTilt = (e.localPosition.dx / math.max(1, size.width)).clamp(0, 1) - 0.5;
          _targetTiltY = (e.localPosition.dy / math.max(1, size.height)).clamp(0, 1) - 0.5;
        }
      },
      onPointerUp: (_) => _onPointerUp(),
      onPointerCancel: (_) => _onPointerUp(),
      child: Stack(
        fit: StackFit.expand,
        children: [
          CustomPaint(
            painter: _SupernovaPainter(
              logoOrigin: widget.logoOrigin,
              charge: _charge,
              born: _born,
              age: _age,
              elapsed: _elapsed,
              tilt: _tilt,
              tiltY: _tiltY,
              compression: _compression,
              travel: _travel,
              novaAge: _novaAge,
              bodies: _bodies,
              frags: _frags,
              starDirX: _starDirX,
              starDirY: _starDirY,
              starRadial: _starRadial,
              starPhase: _starPhase,
              wordmark: _wordmark,
            ),
          ),
          if (_born && !_exploding && _age > 0.85)
            Align(
              alignment: Alignment.bottomCenter,
              child: Padding(
                padding: const EdgeInsets.only(bottom: 36),
                child: IgnorePointer(
                  child: Opacity(
                    opacity: _snRamp(0.85, 1.35, _age) * (1.0 - _compression),
                    child: const Text(
                      '長押しで超新星爆発を起こしてホームへ戻る',
                      style: TextStyle(
                        fontFamily: 'Geist',
                        fontSize: 13,
                        color: Color(0xCCFFDFEE),
                      ),
                    ),
                  ),
                ),
              ),
            ),
        ],
      ),
    );
  }
}

class _SupernovaPainter extends CustomPainter {
  static const Color kSpace = Color(0xFF120B19);
  static const Color kWine = Color(0xFF530D3A);
  static const Color kPeach = Color(0xFFFFDFEE);
  static const Color kCoral = Color(0xFFFF80B1);
  static const Color kGold = Color(0xFFFFB820);
  static const Color kRose = Color(0xFFAE0639);
  static const Color kRed = Color(0xFFFF2642);
  static const Color kPink = Color(0xFFFF007F);
  static const Color kStar = Color(0xFFB08AA4);
  static const Color kInk = Color(0xFF190312);

  static const double kCamDist = 1584.0;

  final Offset logoOrigin;
  final double charge;
  final bool born;
  final double age;
  final double elapsed;
  final double tilt;
  final double tiltY;
  final double compression;
  final double travel;
  final double novaAge;
  final List<_OrbitBody> bodies;
  final List<_HomeFrag> frags;
  final List<double> starDirX, starDirY, starRadial, starPhase;
  final ui.Image? wordmark;

  const _SupernovaPainter({
    required this.logoOrigin,
    required this.charge,
    required this.born,
    required this.age,
    required this.elapsed,
    required this.tilt,
    required this.tiltY,
    required this.compression,
    required this.travel,
    required this.novaAge,
    required this.bodies,
    required this.frags,
    required this.starDirX,
    required this.starDirY,
    required this.starRadial,
    required this.starPhase,
    required this.wordmark,
  });

  static Path _polarOutline(double Function(double) reach) {
    const count = 128;
    final radii = List<double>.filled(count, 0);
    double maxR = 0;
    for (int i = 0; i < count; i++) {
      final d = reach(2 * math.pi * i / count);
      radii[i] = d;
      if (d > maxR) maxR = d;
    }
    final p = Path();
    for (int i = 0; i < count; i++) {
      final r = radii[i] / maxR;
      final a = 2 * math.pi * i / count;
      final x = r * math.cos(a);
      final y = r * math.sin(a);
      if (i == 0) {
        p.moveTo(x, y);
      } else {
        p.lineTo(x, y);
      }
    }
    return p..close();
  }

  static final Path _seal = _polarOutline((a) => 1.0 + 0.12 * math.cos(8 * a));
  static final Path _clover = _polarOutline((a) => 1.0 + 0.24 * math.cos(4 * a));
  static final Path _tile = _polarOutline((a) =>
      math.pow(math.pow(math.cos(a).abs(), 4) + math.pow(math.sin(a).abs(), 4), -0.25)
          .toDouble());
  static final Path _stream = Path()
    ..moveTo(-237, 44)
    ..cubicTo(-141, 35, -183, -139, -22, -139)
    ..cubicTo(55, -139, 113, -93, 126, -23)
    ..cubicTo(77, -117, -43, -105, -88, -46)
    ..cubicTo(-133, 13, -148, 69, -236, 58)
    ..quadraticBezierTo(-247, 51, -237, 44)
    ..close();
  static final Path _filament = Path()
    ..moveTo(-179, 33)
    ..cubicTo(-134, 1, -136, -94, -44, -117);

  @override
  void paint(Canvas canvas, Size size) {
    final w = size.width;
    final h = size.height;
    final side = math.min(w, h);
    if (side <= 0) return;

    if (!born) {
      _paintChargePhase(canvas, size, side);
      return;
    }

    if (novaAge >= 0.78) {
      _paintFinale(canvas, size, side);
      return;
    }

    // Born Singularity 3D Stage!
    canvas.save();
    canvas.translate(w * 0.5, h * 0.5);
    final edge = math.sqrt(w * w + h * h) * 0.52;
    if (age < 0.94) {
      canvas.drawCircle(Offset.zero, edge, Paint()..color = Colors.white);
      _wave(canvas, edge, age, kPeach);
      _wave(canvas, edge, age - 0.09, kCoral);
      _wave(canvas, edge, age - 0.17, kSpace);
    } else {
      canvas.drawRect(Rect.fromCenter(center: Offset.zero, width: w + 4, height: h + 4),
          Paint()..color = kSpace);
    }

    final intake = _snRamp(0, 0.21, novaAge);
    if (intake < 1.0) {
      final sc = 1.0 - intake;
      canvas.scale(sc, sc);

      final yawDeg = (tilt.clamp(-0.6, 0.6) * 28.0 + 4.8 * math.sin(age * 0.44))
          .clamp(-22.0, 22.0);
      final pitchDeg =
          (-tiltY.clamp(-0.6, 0.6) * 24.0 + 3.6 * math.cos(age * 0.32))
              .clamp(-18.0, 18.0);
      final unit = side / 512.0 * (1.0 - 0.14 * compression);
      final open = _snArrival(age - 0.19);
      final spin = travel * 230.0 + intake * 132.0;

      canvas.save();
      canvas.scale(unit, unit);
      final maxExt = edge / math.max(0.01, unit);

      // 1) Far 3D stars
      _drawSky3D(canvas, yawDeg, pitchDeg, maxExt, foreground: false);

      if (open > 0) {
        final shake = 512.0 * compression * compression * 0.022;
        canvas.translate(
          shake * (0.7 * math.sin(age * 71) + 0.3 * math.sin(age * 103)),
          shake * (0.7 * math.cos(age * 79) + 0.3 * math.sin(age * 93)),
        );

        // 2) Deep 3D M3E backdrop planes
        final fade = _snRamp(0.22, 0.58, age) * open;
        if (fade > 0.01) {
          _withPlane3D(canvas, yawDeg, pitchDeg, 440, () {
            _sun(canvas, 345 * open, -18 - age * 1.4 - spin * 0.25, kWine,
                _seal, 0.24 * fade);
            canvas.drawCircle(
                Offset.zero,
                330 * open,
                Paint()
                  ..style = PaintingStyle.stroke
                  ..strokeWidth = 2.2
                  ..color = kStar.withValues(alpha: 0.14 * fade));
          });
          _withPlane3D(canvas, yawDeg, pitchDeg, 245, () {
            _sun(canvas, 244 * open, 22 + age * 2.2 + spin * 0.45, kWine,
                _clover, 0.36 * fade);
          });
        }

        // 3) Primary WINE 8-petal flower
        _withPlane3D(canvas, yawDeg, pitchDeg, 58, () {
          _sun(canvas, 157 * open, 38 * open + age * 4 + spin, kWine, _seal, 1);
        });

        // 4) Main Accretion Disk + INK Event Horizon Core + Wordmark
        final disk = _snArrival(age - 0.29);
        if (disk > 0) {
          _withPlane3D(canvas, yawDeg, pitchDeg, 0, () {
            canvas.save();
            canvas.scale(disk, disk);
            canvas.rotate((6 * tilt + 1.6 * math.sin(age * 0.85) - 12 * (1 - disk)) *
                math.pi /
                180);
            _drawDiskOuter(canvas, spin);
            canvas.restore();
          });
          canvas.drawCircle(
              Offset.zero, 96 * disk * _snArrival(age - 0.38), Paint()..color = kInk);

          final rev = _snRamp(0.46, 0.82, age) * (1 - _snRamp(0, 0.76, intake));
          if (wordmark != null && rev > 0.01) {
            _withPlane3D(canvas, yawDeg, pitchDeg, -40, () {
              final ext = 224.0 * (0.94 + 0.06 * rev);
              canvas.drawImageRect(
                wordmark!,
                Rect.fromLTWH(0, 0, wordmark!.width.toDouble(),
                    wordmark!.height.toDouble()),
                Rect.fromLTRB(-ext, -ext, ext, ext),
                Paint()
                  ..filterQuality = FilterQuality.high
                  ..color = Colors.white.withValues(alpha: rev),
              );
            });
          }
        }
      }

      // 5) Near foreground 3D stars
      _drawSky3D(canvas, yawDeg, pitchDeg, maxExt, foreground: true);
      canvas.restore();
    }
    canvas.restore();

    if (novaAge >= 0) _drawNova(canvas, w, h, side);
  }

  void _paintChargePhase(Canvas canvas, Size size, double side) {
    final dim = _snRamp(0.12, 0.37, charge);
    final whiteout = _snRamp(0.735, 0.865, charge);
    final tremor = (_snRamp(0, 0.11, charge) + 3.8 * _snRamp(0.17, 0.40, charge)) *
        (1.0 - _snRamp(0.54, 0.755, charge));
    final shakeAmp = tremor * 3.2;

    canvas.save();
    canvas.translate(
      shakeAmp * math.sin(elapsed * 64),
      shakeAmp * math.cos(elapsed * 58),
    );
    canvas.drawRect(Offset.zero & size,
        Paint()..color = Colors.black.withValues(alpha: dim * 0.76));

    // Orbiting UI / Jacket silhouettes
    final sil = _snRamp(0.755, 0.855, charge);
    for (final b in bodies) {
      if (!b.detached || b.absorbed || b.alpha <= 0.01) continue;
      canvas.save();
      canvas.translate(b.x, b.y);
      canvas.rotate(b.rot * math.pi / 180);
      canvas.scale(b.scale, b.scale);
      final col = Color.lerp(b.color, kInk, sil)!.withValues(alpha: b.alpha);
      canvas.drawRRect(
        RRect.fromRectAndRadius(
            Rect.fromCenter(center: Offset.zero, width: b.w, height: b.h),
            const Radius.circular(14)),
        Paint()..color = col,
      );
      canvas.restore();
    }

    // Whiteout flash veil before birth
    if (whiteout > 0.01) {
      canvas.drawRect(Offset.zero & size,
          Paint()..color = Colors.white.withValues(alpha: whiteout * 0.92));
    }

    // Soniva logo gliding cleanly from its exact About slot to screen center -> turning into core!
    final toC = _snRamp(0.08, 0.50, charge);
    final lx = ui.lerpDouble(logoOrigin.dx, size.width * 0.5, toC)!;
    final ly = ui.lerpDouble(logoOrigin.dy, size.height * 0.5, toC)!;
    final coreProg = _snRamp(0.54, 0.80, charge);
    if (coreProg > 0) {
      final rad = side * 0.075 * coreProg;
      canvas.save();
      canvas.translate(lx, ly);
      _sun(canvas, rad, 240 * coreProg, kCoral, _seal, 1);
      canvas.drawCircle(Offset.zero, rad * 0.70, Paint()..color = kInk);
      canvas.restore();
    } else {
      final r = 43.0 * (1.0 + 0.16 * toC);
      canvas.save();
      canvas.translate(lx, ly);
      canvas.rotate(charge * 2.4);
      _sun(canvas, r, 0, const Color(0xFFD6D6DE), _seal, 1);
      canvas.restore();
    }
    canvas.restore();
  }

  void _paintFinale(Canvas canvas, Size size, double side) {
    final w = size.width;
    final h = size.height;
    canvas.drawRect(Offset.zero & size, Paint()..color = Colors.black);
    canvas.save();
    canvas.translate(w * 0.5, h * 0.5);
    final pin = math.max(1.0, side * 0.0025);
    final radius = math.sqrt(w * w + h * h) * 0.52;

    if (novaAge < 1.43) {
      final rad = side * 0.021;
      final delay = 0.032 * (1.0 - _snEase(1.09, 1.29, novaAge, 0.34, 0.16));
      _fold(canvas, w, h, rad, novaAge - delay * 2, kPink);
      _fold(canvas, w, h, rad, novaAge - delay, kCoral);
      _fold(canvas, w, h, rad, novaAge, Colors.white);
    } else if (novaAge >= 1.62) {
      final t = ((novaAge - 1.62) / 2.05).clamp(0.0, 1.0);
      final bloom = _snEase(0, 0.52, t, 0.28, 0.21);
      final unfold = _snEase(0.06, 0.63, t, 0.30, 0.23);
      final settle = _snEase(0.14, 0.76, t, 0.32, 0.25);
      if (settle < 1) {
        if (unfold < 0.93) {
          _sun(canvas, pin + radius * 1.55 * bloom, -26 * (1 - bloom), kRed,
              _clover, 1);
        }
        if (unfold > 0) {
          _sun(canvas, radius * 1.32 * unfold, 23 * (1 - unfold), kCoral, _tile, 1);
        }
      }
      if (settle > 0) _sun(canvas, radius * 1.32 * settle, 0, kSpace, _tile, 1);
      canvas.drawCircle(
        Offset.zero,
        (pin + radius * bloom * 0.24) * (1 - _snRamp(0.10, 0.23, t)),
        Paint()..color = kPeach,
      );

      // Home fragments bursting out and flying into their Home slots!
      canvas.restore();
      for (final f in frags) {
        if (t < f.delay) continue;
        final out = ((t - f.delay) / (f.peak - f.delay)).clamp(0.0, 1.0);
        final r = out * (2 - out);
        final turn = _snRamp(f.delay, f.land, t);
        final att = _snEase(f.peak - 0.04, f.land, t, 0.34, 0.21);
        final arc = (turn - 0.36) * f.spin * 0.019;
        final px = 0.5 + (f.dx * math.cos(arc) - f.dy * math.sin(arc)) * r;
        final py = 0.5 + (f.dx * math.sin(arc) + f.dy * math.cos(arc)) * r;
        final tail = _snRamp(0.89, 1.0, att);
        final pull = att + (1 - tail) * tail * 0.28;
        final x = (px + (f.targetX - px) * pull) * w;
        final y = (py + (f.targetY - py) * pull) * h;
        final sc = f.flightSize * r + (1 - f.flightSize) * pull;
        final fadeOut = 1.0 - _snRamp(0.76, 1.0, t);
        canvas.save();
        canvas.translate(x, y);
        canvas.rotate(f.spin * r * (1 - pull) * math.pi / 180);
        canvas.scale(sc, sc);
        canvas.drawRRect(
          RRect.fromRectAndRadius(
              Rect.fromCenter(center: Offset.zero, width: 92, height: 92),
              const Radius.circular(14)),
          Paint()..color = f.color.withValues(alpha: fadeOut),
        );
        canvas.restore();
      }
      return;
    }
    canvas.restore();
  }

  void _fold(Canvas canvas, double w, double h, double rad, double t, Color col) {
    final vert = _snEase(0.84, 1.07, t, 0.32, 0.12);
    final horiz = _snEase(1.09, 1.29, t, 0.34, 0.16);
    final dotSc = (1 + 0.08 * _snRamp(1.29, 1.33, t)) *
        (1 - _snEase(1.33, 1.43, t, 0.42, 0.25));
    final pin = rad * dotSc;
    final x = pin + (0.5 * w - pin) * (1 - 0.24 * vert) * (1 - horiz);
    final y = pin + (0.5 * h - pin) * (1 - vert);
    final corner = math.min(x, y) * vert;
    canvas.drawRRect(
      RRect.fromRectAndRadius(
          Rect.fromLTRB(-x, -y, x, y), Radius.circular(corner)),
      Paint()..color = col,
    );
  }

  void _drawNova(Canvas canvas, double w, double h, double side) {
    canvas.save();
    canvas.translate(w * 0.5, h * 0.5);
    final t = (novaAge - 0.21) / (0.78 - 0.21);
    final radius = math.sqrt(w * w + h * h) * 0.52;
    final seed = side * 0.05 * _snRamp(0.06, 0.21, novaAge);
    final tc = t.clamp(0.0, 1.0);
    final core = seed + (radius - seed) * tc * (0.24 + 0.76 * tc);
    if (t > 0) {
      final open = _snEase(0, 0.62, t, 0.25, 0.18);
      final front = radius * (0.32 * open + 0.68 * t);
      final release = _snEase(0.10, 0.56, t);
      canvas.rotate((-18 + 30 * open) * math.pi / 180);
      if (release < 1) {
        final base = front * (1.19 + 0.35 * release);
        final tip = base + front * 0.4 * (1 - release);
        final thick = front * 0.18 * (1 - release);
        final rayPaint = Paint()
          ..strokeCap = StrokeCap.round
          ..strokeWidth = thick
          ..color = kRed;
        final dotPaint = Paint()..color = kPeach;
        for (int i = 0; i < 8; i++) {
          canvas.drawLine(Offset(base, 0), Offset(tip, 0), rayPaint);
          canvas.rotate(22.5 * math.pi / 180);
          canvas.drawCircle(
              Offset(front * (0.96 + 0.42 * release), 0), thick * 0.44, dotPaint);
          canvas.rotate(22.5 * math.pi / 180);
        }
      }
      _sun(canvas, front, 0, kRed, _seal, 1);
      final inner = front * 0.74 * _snEase(0.06, 0.39, t);
      if (inner > core) {
        canvas.drawCircle(Offset.zero, inner, Paint()..color = kCoral);
      }
    }
    canvas.drawCircle(Offset.zero, core, Paint()..color = Colors.white);
    canvas.restore();
  }

  void _withPlane3D(Canvas canvas, double yawDeg, double pitchDeg, double zPlane,
      VoidCallback draw) {
    final m = Matrix4.identity()
      ..setEntry(3, 2, 1.0 / kCamDist)
      ..rotateX(pitchDeg * math.pi / 180)
      ..rotateY(yawDeg * math.pi / 180)
      ..translateByDouble(0.0, 0.0, zPlane, 1.0);
    canvas.save();
    canvas.transform(m.storage);
    draw();
    canvas.restore();
  }

  void _drawSky3D(Canvas canvas, double yawDeg, double pitchDeg, double maxExt,
      {required bool foreground}) {
    final fade = _snRamp(0.23, 0.56, age);
    if (fade <= 0) return;
    final burst = _snEase(0.2, 1.22, age, 0.2, 0.0);
    const zFar = 980.0;
    const zSpan = 1240.0;
    final streak = (1 - burst) * 260 + compression * compression * 220;
    final cosY = math.cos(yawDeg * math.pi / 180);
    final sinY = math.sin(yawDeg * math.pi / 180);
    final cosP = math.cos(pitchDeg * math.pi / 180);
    final sinP = math.sin(pitchDeg * math.pi / 180);

    for (int i = 0; i < starDirX.length; i++) {
      final near = i % 4 == 0;
      final d = (starPhase[i] + age * (near ? 0.030 : 0.014) + travel * (near ? 3.4 : 1.78)) % 1.0;
      final wz = zFar - d * zSpan;
      final r3 = starRadial[i] * (0.55 + 0.45 * burst);
      final wx = starDirX[i] * r3;
      final wy = starDirY[i] * r3;

      final x1 = wx * cosY + wz * sinY;
      final z1 = -wx * sinY + wz * cosY;
      final y2 = wy * cosP + z1 * sinP;
      final z2 = -wy * sinP + z1 * cosP;
      final depth = kCamDist + z2;
      if (depth <= 140) continue;
      if ((z2 < 0) != foreground) continue;
      final sc = kCamDist / depth;
      final sx = x1 * sc;
      final sy = y2 * sc;
      if (sx.abs() > maxExt * 1.15 || sy.abs() > maxExt * 1.15) continue;
      if (foreground && math.sqrt(sx * sx + sy * sy) < 124) continue;

      final op = fade * _snRamp(0, 0.14, d) * (1 - _snRamp(0.88, 1, d)) * (foreground ? 0.92 : 1);
      if (op <= 0.01) continue;
      final sz = ((near ? 2.15 : 1.25) * sc).clamp(0.65, 4.6);
      final col = (near || z2 < 80 ? kPeach : kStar).withValues(alpha: op);

      if (streak > 1.5) {
        final pz = math.min(zFar + 240, wz + streak * (near ? 1.15 : 0.85));
        final px1 = wx * cosY + pz * sinY;
        final pz1 = -wx * sinY + pz * cosY;
        final py2 = wy * cosP + pz1 * sinP;
        final pz2 = -wy * sinP + pz1 * cosP;
        final pd = kCamDist + pz2;
        if (pd > 140) {
          final psc = kCamDist / pd;
          canvas.drawLine(
            Offset(px1 * psc, py2 * psc),
            Offset(sx, sy),
            Paint()
              ..strokeCap = StrokeCap.round
              ..strokeWidth = 1.85 * sz
              ..color = col,
          );
          continue;
        }
      }
      canvas.drawCircle(Offset(sx, sy), sz, Paint()..color = col);
    }
  }

  void _drawDiskOuter(Canvas canvas, double spin) {
    canvas.drawCircle(Offset.zero, 143, Paint()..color = kRose);
    final grad = const LinearGradient(
      begin: Alignment(-1, 0.35),
      end: Alignment(0.55, -0.55),
      stops: [0.0, 0.36, 0.72, 1.0],
      colors: [kGold, kRed, kPink, kCoral],
    ).createShader(const Rect.fromLTRB(-205, -106, 106, 65));
    for (int half = 0; half < 2; half++) {
      canvas.drawPath(_stream, Paint()..shader = grad);
      canvas.drawPath(
        _filament,
        Paint()
          ..style = PaintingStyle.stroke
          ..strokeCap = StrokeCap.round
          ..strokeWidth = 6
          ..color = half == 0 ? kGold : kPeach,
      );
      canvas.rotate(math.pi);
    }
    canvas.drawCircle(Offset.zero, 109, Paint()..color = kPink);
    canvas.drawCircle(Offset.zero, 103, Paint()..color = kPeach);
    final ang = (age * 42 + spin) * math.pi / 180;
    canvas.drawArc(
      const Rect.fromLTRB(-110, -110, 110, 110),
      ang,
      82 * math.pi / 180,
      false,
      Paint()
        ..style = PaintingStyle.stroke
        ..strokeCap = StrokeCap.round
        ..strokeWidth = 9
        ..color = kCoral,
    );
    canvas.drawArc(
      const Rect.fromLTRB(-110, -110, 110, 110),
      ang + 174 * math.pi / 180,
      44 * math.pi / 180,
      false,
      Paint()
        ..style = PaintingStyle.stroke
        ..strokeCap = StrokeCap.round
        ..strokeWidth = 9
        ..color = kPeach,
    );
  }

  void _wave(Canvas canvas, double radius, double t, Color col) {
    if (t > 0) {
      canvas.drawCircle(Offset.zero, radius * _snEase(0, 0.74, t, 0.32, 0.15),
          Paint()..color = col);
    }
  }

  void _sun(Canvas canvas, double radius, double angleDeg, Color col, Path path,
      double opacity) {
    if (radius <= 0 || opacity <= 0.005) return;
    canvas.save();
    canvas.rotate(angleDeg * math.pi / 180);
    canvas.scale(radius, radius);
    canvas.drawPath(path, Paint()..color = col.withValues(alpha: opacity));
    canvas.restore();
  }

  @override
  bool shouldRepaint(covariant _SupernovaPainter old) => true;
}
