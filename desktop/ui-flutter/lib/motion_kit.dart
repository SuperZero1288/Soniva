import 'dart:math' as math;
import 'dart:ui';

import 'package:flutter/foundation.dart';
import 'package:flutter/gestures.dart';
import 'package:flutter/material.dart';
import 'package:flutter/physics.dart';
import 'package:flutter/scheduler.dart';

import 'models.dart';

const String kFontSans = 'Geist';
const String kFontMono = 'Geist Mono';

/// Hidden Subeana ("全て歌詞の所為です。") lyrics typography font — exact TTF family name.
const String kFontSubeana = 'GenZenGothic Kai';

const Color kAmberWarn = Color(0xFFFFC145);

/// Mobile Soniva's exact Material 3 Expressive spring physics (`SpringsCore.kt`).
class SonivaMotion {
  static SpringDescription _from(double stiffness, double dampingRatio) =>
      SpringDescription.withDampingRatio(
        mass: 1.0,
        stiffness: stiffness,
        ratio: dampingRatio,
      );

  static final SpringDescription spatialFast = _from(300, 0.90);
  static final SpringDescription spatialDefault = _from(170, 0.92);
  static final SpringDescription spatialSlow = _from(105, 0.95);
  static final SpringDescription effectsFast = _from(900, 1.0);
  static final SpringDescription effectsDefault = _from(380, 1.0);
  static final SpringDescription effectsSlow = _from(170, 1.0);
  static final SpringDescription liquid = _from(140, 0.88);
  static final SpringDescription liquidSoft = _from(100, 0.92);
  static final SpringDescription themeMorph = _from(145, 0.96);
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

/// Silky 120–240 Hz mouse-wheel momentum wrapper (`exp(-15.5 * dt)` + instant direction reversal)
/// combined with native click-drag fling inertia and GPU edge fade masks!
/// Horizontal instances NEVER steal vertical wheel gestures.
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

class _SmoothDesktopScrollState extends State<SmoothDesktopScroll>
    with SingleTickerProviderStateMixin {
  late final ScrollController _ctrl = widget.controller ?? ScrollController();
  late final Ticker _ticker;
  double _target = 0;
  bool _animatingWheel = false;
  Duration _lastTick = Duration.zero;
  double _offset = 0;
  double _maxExtent = 0;

  @override
  void initState() {
    super.initState();
    _ticker = createTicker(_onTick);
    _ctrl.addListener(_onScrollChanged);
  }

  void _onScrollChanged() {
    if (!_ctrl.hasClients) return;
    final pos = _ctrl.position;
    if ((_offset - pos.pixels).abs() > 0.5 ||
        (_maxExtent - pos.maxScrollExtent).abs() > 0.5) {
      setState(() {
        _offset = pos.pixels;
        _maxExtent = pos.maxScrollExtent;
      });
    }
  }

  void _onTick(Duration elapsed) {
    if (!_ctrl.hasClients || !_animatingWheel) {
      _ticker.stop();
      return;
    }
    final dt = _lastTick == Duration.zero
        ? 1 / 120
        : ((elapsed - _lastTick).inMicroseconds / 1e6).clamp(0.001, 0.04);
    _lastTick = elapsed;

    final cur = _ctrl.offset;
    final maxE = _ctrl.position.maxScrollExtent;
    _target = _target.clamp(0.0, maxE);
    final diff = _target - cur;
    if (diff.abs() < 0.35) {
      _ctrl.jumpTo(_target);
      _animatingWheel = false;
      _ticker.stop();
      return;
    }
    final follow = 1.0 - math.exp(-15.5 * dt);
    _ctrl.jumpTo((cur + diff * follow).clamp(0.0, maxE));
  }

  void _onPointerSignal(PointerSignalEvent event) {
    if (event is! PointerScrollEvent || !_ctrl.hasClients) return;
    final pos = _ctrl.position;
    if (pos.maxScrollExtent <= 0.5) return;

    final dx = event.scrollDelta.dx;
    final dy = event.scrollDelta.dy;
    final double delta;
    if (widget.axis == Axis.vertical) {
      if (dy.abs() <= 0.01) return;
      delta = dy * 1.12;
    } else {
      // Horizontal shelf NEVER hijacks vertical mouse wheel!
      if (dx.abs() <= dy.abs() || dx.abs() <= 0.01) return;
      delta = dx * 1.12;
    }

    GestureBinding.instance.pointerSignalResolver.register(event, (_) {
      if (!_ctrl.hasClients) return;
      final cur = _ctrl.offset;
      if (!_animatingWheel) {
        _target = cur;
      } else {
        final rem = _target - cur;
        if ((rem > 1 && delta < 0) || (rem < -1 && delta > 0)) {
          _target = cur;
        }
      }
      _target = (_target + delta).clamp(0.0, _ctrl.position.maxScrollExtent);
      _animatingWheel = true;
      _lastTick = Duration.zero;
      if (!_ticker.isActive) _ticker.start();
    });
  }

  @override
  void dispose() {
    _ticker.dispose();
    _ctrl.removeListener(_onScrollChanged);
    if (widget.controller == null) _ctrl.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    Widget view = Listener(
      onPointerSignal: _onPointerSignal,
      onPointerDown: (_) {
        if (_animatingWheel) {
          _animatingWheel = false;
          _ticker.stop();
        }
      },
      child: SingleChildScrollView(
        controller: _ctrl,
        scrollDirection: widget.axis,
        padding: widget.padding,
        physics: const BouncingScrollPhysics(
          parent: AlwaysScrollableScrollPhysics(),
        ),
        child: widget.child,
      ),
    );

    if (widget.fadeSurface != null) {
      final surf = widget.fadeSurface!;
      final clear = surf.withValues(alpha: 0);
      final showStart = _offset > 2.0 && widget.fadeStart > 0;
      final showEnd = (_maxExtent - _offset) > 2.0 && widget.fadeEnd > 0;
      view = Stack(
        children: [
          view,
          if (showStart && widget.axis == Axis.vertical)
            Positioned(
              top: 0,
              left: 0,
              right: 0,
              height: widget.fadeStart,
              child: IgnorePointer(
                child: DecoratedBox(
                  decoration: BoxDecoration(
                    gradient: LinearGradient(
                      begin: Alignment.topCenter,
                      end: Alignment.bottomCenter,
                      colors: [surf, clear],
                    ),
                  ),
                ),
              ),
            ),
          if (showEnd && widget.axis == Axis.vertical)
            Positioned(
              bottom: 0,
              left: 0,
              right: 0,
              height: widget.fadeEnd,
              child: IgnorePointer(
                child: DecoratedBox(
                  decoration: BoxDecoration(
                    gradient: LinearGradient(
                      begin: Alignment.topCenter,
                      end: Alignment.bottomCenter,
                      colors: [clear, surf.withValues(alpha: 0.92)],
                    ),
                  ),
                ),
              ),
            ),
          if (showStart && widget.axis == Axis.horizontal)
            Positioned(
              top: 0,
              bottom: 0,
              left: 0,
              width: widget.fadeStart,
              child: IgnorePointer(
                child: DecoratedBox(
                  decoration: BoxDecoration(
                    gradient: LinearGradient(
                      begin: Alignment.centerLeft,
                      end: Alignment.centerRight,
                      colors: [surf, clear],
                    ),
                  ),
                ),
              ),
            ),
          if (showEnd && widget.axis == Axis.horizontal)
            Positioned(
              top: 0,
              bottom: 0,
              right: 0,
              width: widget.fadeEnd,
              child: IgnorePointer(
                child: DecoratedBox(
                  decoration: BoxDecoration(
                    gradient: LinearGradient(
                      begin: Alignment.centerLeft,
                      end: Alignment.centerRight,
                      colors: [clear, surf],
                    ),
                  ),
                ),
              ),
            ),
        ],
      );
    }
    return view;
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

/// Real GPU frosted glass surface (`BackdropFilter` when `blur == true`).
class FrostedGlass extends StatelessWidget {
  final Widget child;
  final BorderRadius borderRadius;
  final Color tint;
  final bool blur;
  final double sigma;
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
    this.sigma = 20,
    this.boxShadow,
    this.padding,
    this.width,
    this.height,
  });

  @override
  Widget build(BuildContext context) {
    final inner = Container(
      width: width,
      height: height,
      padding: padding,
      decoration: BoxDecoration(
        color: blur ? tint.withValues(alpha: 0.72) : tint,
        borderRadius: borderRadius,
        border: blur
            ? Border.all(
                color: Colors.white.withValues(alpha: 0.08),
                width: 0.8,
              )
            : null,
      ),
      child: child,
    );

    final clipped = ClipRRect(
      borderRadius: borderRadius,
      child: blur
          ? BackdropFilter(
              filter: ImageFilter.blur(sigmaX: sigma, sigmaY: sigma),
              child: inner,
            )
          : inner,
    );

    if (boxShadow == null || boxShadow!.isEmpty) return clipped;
    return DecoratedBox(
      decoration: BoxDecoration(
        borderRadius: borderRadius,
        boxShadow: boxShadow,
      ),
      child: clipped,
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
        child: AnimatedContainer(
          duration: const Duration(milliseconds: 160),
          curve: Curves.easeOutCubic,
          width: widget.size,
          height: widget.size,
          decoration: BoxDecoration(
            color: fill,
            borderRadius: BorderRadius.circular(effRad),
          ),
          alignment: Alignment.center,
          child: Icon(widget.icon, size: widget.iconSize, color: widget.fg),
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
            borderRadius: BorderRadius.circular(_pressed ? 12 : 99),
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
                    fontFamily: kFontSans,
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

/// Mobile Soniva's `ConnectedGroup` (`Widgets2.kt`): M3E connected pills with animated inner/outer corners!
class M3ConnectedGroup extends StatelessWidget {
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
  Widget build(BuildContext context) {
    final last = labels.length - 1;
    return SizedBox(
      height: 44,
      child: Row(
        children: [
          for (int i = 0; i < labels.length; i++) ...[
            if (i > 0) const SizedBox(width: 3),
            Expanded(
              child: _ConnectedPill(
                label: labels[i],
                selected: i == selected,
                isFirst: i == 0,
                isLast: i == last,
                cs: cs,
                onTap: () => onSelect(i),
              ),
            ),
          ],
        ],
      ),
    );
  }
}

class _ConnectedPill extends StatefulWidget {
  final String label;
  final bool selected;
  final bool isFirst;
  final bool isLast;
  final SonivaScheme cs;
  final VoidCallback onTap;

  const _ConnectedPill({
    required this.label,
    required this.selected,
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
    final bg = sel
        ? widget.cs.primary
        : _hovered
            ? widget.cs.surfaceHighest
            : widget.cs.secondaryContainer.withValues(alpha: 0.72);
    final fg = sel ? widget.cs.onPrimary : widget.cs.onSecondaryContainer;

    return MouseRegion(
      onEnter: (_) => setState(() => _hovered = true),
      onExit: (_) => setState(() => _hovered = false),
      child: SpringPress(
        scaleTo: 0.96,
        onTap: widget.onTap,
        onPressedChanged: (p) => setState(() => _pressed = p),
        child: AnimatedContainer(
          duration: const Duration(milliseconds: 220),
          curve: Curves.easeOutCubic,
          alignment: Alignment.center,
          padding: const EdgeInsets.symmetric(horizontal: 6),
          decoration: BoxDecoration(
            color: bg,
            borderRadius: BorderRadius.horizontal(
              left: Radius.circular(leftR),
              right: Radius.circular(rightR),
            ),
          ),
          child: Row(
            mainAxisAlignment: MainAxisAlignment.center,
            mainAxisSize: MainAxisSize.min,
            children: [
              AnimatedSize(
                duration: const Duration(milliseconds: 180),
                curve: Curves.easeOutCubic,
                child: sel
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
                    fontFamily: kFontSans,
                    fontSize: 12.5,
                    fontWeight: FontWeight.w600,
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

/// Material 3 Expressive Switch with spring thumb travel & diameter morph (`16px <-> 24px`).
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
    return SpringPress(
      scaleTo: 0.94,
      onTap: () => onChanged(!value),
      child: AnimatedContainer(
        duration: const Duration(milliseconds: 220),
        curve: Curves.easeOutCubic,
        width: 52,
        height: 32,
        padding: const EdgeInsets.symmetric(horizontal: 4),
        decoration: BoxDecoration(
          color: value ? cs.primary : cs.surfaceHighest,
          borderRadius: BorderRadius.circular(16),
          border: value ? null : Border.all(color: cs.outline, width: 2),
        ),
        child: AnimatedAlign(
          duration: const Duration(milliseconds: 240),
          curve: Curves.easeOutBack,
          alignment: value ? Alignment.centerRight : Alignment.centerLeft,
          child: AnimatedContainer(
            duration: const Duration(milliseconds: 200),
            width: value ? 24 : 16,
            height: value ? 24 : 16,
            decoration: BoxDecoration(
              color: value ? cs.onPrimary : cs.outline,
              shape: BoxShape.circle,
            ),
            child: value
                ? Icon(Icons.check_rounded, size: 15, color: cs.primary)
                : null,
          ),
        ),
      ),
    );
  }
}

/// Mobile Soniva's `Collapsible` (`Kit.kt`): spring height + fade + subtle upward glide!
class CollapsibleSection extends StatelessWidget {
  final bool expanded;
  final Widget child;

  const CollapsibleSection({
    super.key,
    required this.expanded,
    required this.child,
  });

  @override
  Widget build(BuildContext context) {
    return AnimatedSize(
      duration: const Duration(milliseconds: 280),
      curve: Curves.easeOutCubic,
      alignment: Alignment.topCenter,
      child: expanded
          ? TweenAnimationBuilder<double>(
              tween: Tween(begin: 0, end: 1),
              duration: const Duration(milliseconds: 240),
              curve: Curves.easeOutCubic,
              builder: (_, v, c) => Opacity(
                opacity: v,
                child: Transform.translate(
                  offset: Offset(0, -(1 - v) * 8),
                  child: c,
                ),
              ),
              child: child,
            )
          : const SizedBox(width: double.infinity, height: 0),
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
  final Color pillColor;
  final Color activeFg;
  final Color inactiveFg;
  final ValueChanged<int> onSelect;

  const LiquidTabBar({
    super.key,
    required this.items,
    required this.selectedIndex,
    required this.slotWidth,
    this.height = 58,
    this.pillHeight = 42,
    this.showLabels = true,
    required this.pillColor,
    required this.activeFg,
    required this.inactiveFg,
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
            child: Row(
              children: [
                for (int i = 0; i < widget.items.length; i++)
                  _LiquidTabCell(
                    label: widget.items[i].label,
                    icon: widget.items[i].icon,
                    selectedIcon: widget.items[i].selectedIcon,
                    selected: widget.selectedIndex == i,
                    showLabel: widget.showLabels,
                    width: widget.slotWidth,
                    height: widget.height,
                    activeFg: widget.activeFg,
                    inactiveFg: widget.inactiveFg,
                    onTap: () => widget.onSelect(i),
                  ),
              ],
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
  final bool showLabel;
  final double width;
  final double height;
  final Color activeFg;
  final Color inactiveFg;
  final VoidCallback onTap;

  const _LiquidTabCell({
    required this.label,
    required this.icon,
    required this.selectedIcon,
    required this.selected,
    required this.showLabel,
    required this.width,
    required this.height,
    required this.activeFg,
    required this.inactiveFg,
    required this.onTap,
  });

  @override
  Widget build(BuildContext context) {
    final fg = selected ? activeFg : inactiveFg;
    return SpringPress(
      scaleTo: 0.90,
      onTap: onTap,
      child: SizedBox(
        width: width,
        height: height,
        child: Row(
          mainAxisAlignment: MainAxisAlignment.center,
          children: [
            TweenAnimationBuilder<double>(
              tween: Tween(begin: 1.0, end: selected ? 1.08 : 1.0),
              duration: const Duration(milliseconds: 220),
              curve: Curves.easeOutBack,
              builder: (_, sc, c) => Transform.scale(scale: sc, child: c),
              child: Icon(selected ? selectedIcon : icon, size: 21, color: fg),
            ),
            if (showLabel) ...[
              const SizedBox(width: 6),
              Text(
                label,
                style: TextStyle(
                  fontFamily: kFontSans,
                  fontSize: 12.5,
                  fontWeight: selected ? FontWeight.w600 : FontWeight.w400,
                  color: fg,
                ),
              ),
            ],
          ],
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

class OdometerText extends StatefulWidget {
  final double value;
  final String suffix;
  final double fontSize;
  final Color color;
  final Color? suffixColor;

  const OdometerText({
    super.key,
    required this.value,
    this.suffix = '',
    this.fontSize = 12,
    required this.color,
    this.suffixColor,
  });

  @override
  State<OdometerText> createState() => _OdometerTextState();
}

class _OdometerTextState extends State<OdometerText>
    with SingleTickerProviderStateMixin {
  late final AnimationController _ctrl = AnimationController.unbounded(
    vsync: this,
    value: widget.value,
  );

  @override
  void didUpdateWidget(covariant OdometerText oldWidget) {
    super.didUpdateWidget(oldWidget);
    if ((oldWidget.value - widget.value).abs() > 0.02) {
      if ((widget.value - _ctrl.value).abs() > 80 || _ctrl.value < 1) {
        _ctrl.value = widget.value;
      } else {
        _ctrl.animateWith(SpringSimulation(
            SonivaMotion.liquidSoft, _ctrl.value, widget.value, _ctrl.velocity));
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
    final cols = math.max(2, widget.value.round().toString().length);
    final w = cols * widget.fontSize * 0.64 +
        widget.suffix.length * widget.fontSize * 0.56 +
        6;
    return SizedBox(
      width: w,
      height: widget.fontSize * 1.45,
      child: AnimatedBuilder(
        animation: _ctrl,
        builder: (_, __) => CustomPaint(
          painter: _OdometerPainter(
            value: _ctrl.value,
            suffix: widget.suffix,
            fontSize: widget.fontSize,
            color: widget.color,
            suffixColor: widget.suffixColor ?? widget.color.withValues(alpha: 0.8),
          ),
        ),
      ),
    );
  }
}

class _OdometerPainter extends CustomPainter {
  final double value;
  final String suffix;
  final double fontSize;
  final Color color;
  final Color suffixColor;

  const _OdometerPainter({
    required this.value,
    required this.suffix,
    required this.fontSize,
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

    void drawChar(String ch, double cx, double y, double alpha) {
      if (ch == ' ' || alpha <= 0.02) return;
      final tp = TextPainter(
        text: TextSpan(
          text: ch,
          style: TextStyle(
            fontFamily: kFontMono,
            fontSize: fontSize,
            color: color.withValues(alpha: (color.a * alpha).clamp(0.0, 1.0)),
          ),
        ),
        textDirection: TextDirection.ltr,
      )..layout();
      tp.paint(canvas, Offset(cx - tp.width * 0.5, y - tp.height * 0.5));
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
            fontFamily: kFontMono,
            fontSize: fontSize * 0.85,
            color: suffixColor,
          ),
        ),
        textDirection: TextDirection.ltr,
      )..layout();
      tp.paint(canvas, Offset(x + 2, cy - tp.height * 0.5));
    }
  }

  @override
  bool shouldRepaint(covariant _OdometerPainter old) =>
      old.value != value || old.color != color || old.suffix != suffix;
}

/// Mobile Soniva's `WavySeek` (`Widgets.kt`): animated sine wave + 6px thumb gap + separated loudness waveform!
class WavySeekBar extends StatefulWidget {
  final double progress;
  final double buffered;
  final bool playing;
  final bool showWaveform;
  final int waveformPos;
  final List<double>? peaks;
  final SonivaScheme cs;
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
    required this.onDrag,
    required this.onSeek,
  });

  @override
  State<WavySeekBar> createState() => _WavySeekBarState();
}

class _WavySeekBarState extends State<WavySeekBar>
    with TickerProviderStateMixin {
  late final AnimationController _waveCtrl = AnimationController(
    vsync: this,
    duration: const Duration(milliseconds: 1400),
  );
  late final AnimationController _ampCtrl = AnimationController(
    vsync: this,
    duration: const Duration(milliseconds: 340),
    value: widget.playing ? 1 : 0,
  );
  bool _dragging = false;
  bool _hovered = false;
  double _dragFrac = 0;

  @override
  void initState() {
    super.initState();
    if (widget.playing) _waveCtrl.repeat();
  }

  @override
  void didUpdateWidget(covariant WavySeekBar oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (widget.playing != oldWidget.playing) {
      if (widget.playing) {
        _waveCtrl.repeat();
        _ampCtrl.forward();
      } else {
        _ampCtrl.reverse().whenComplete(() {
          if (mounted && !widget.playing) _waveCtrl.stop();
        });
      }
    }
  }

  @override
  void dispose() {
    _waveCtrl.dispose();
    _ampCtrl.dispose();
    super.dispose();
  }

  double _fracFor(Offset local, double width) =>
      ((local.dx - 8.0) / (width - 16.0).clamp(1.0, double.infinity))
          .clamp(0.0, 1.0);

  @override
  Widget build(BuildContext context) {
    final h = widget.showWaveform && (widget.peaks?.isNotEmpty ?? false)
        ? 52.0
        : 36.0;
    return LayoutBuilder(
      builder: (_, box) => MouseRegion(
        cursor: _dragging ? SystemMouseCursors.grabbing : SystemMouseCursors.click,
        onEnter: (_) => setState(() => _hovered = true),
        onExit: (_) => setState(() => _hovered = false),
        child: GestureDetector(
          behavior: HitTestBehavior.opaque,
          onTapDown: (d) {
            final f = _fracFor(d.localPosition, box.maxWidth);
            widget.onSeek(f);
          },
          onHorizontalDragStart: (d) {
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
            setState(() => _dragging = false);
            widget.onDrag(null);
            widget.onSeek(f);
          },
          onHorizontalDragCancel: () {
            setState(() => _dragging = false);
            widget.onDrag(null);
          },
          child: SizedBox(
            height: h,
            width: double.infinity,
            child: AnimatedBuilder(
              animation: Listenable.merge([_waveCtrl, _ampCtrl]),
              builder: (_, _) => CustomPaint(
                painter: _WavySeekPainter(
                  progress: _dragging ? _dragFrac : widget.progress,
                  buffered: widget.buffered,
                  phase: _waveCtrl.value * math.pi * 2,
                  amp: _dragging ? 0.0 : _ampCtrl.value,
                  dragging: _dragging,
                  hovered: _hovered,
                  showWaveform: widget.showWaveform,
                  waveformPos: widget.waveformPos,
                  peaks: widget.peaks,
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

class _WavySeekPainter extends CustomPainter {
  final double progress;
  final double buffered;
  final double phase;
  final double amp;
  final bool dragging;
  final bool hovered;
  final bool showWaveform;
  final int waveformPos;
  final List<double>? peaks;
  final SonivaScheme cs;

  const _WavySeekPainter({
    required this.progress,
    required this.buffered,
    required this.phase,
    required this.amp,
    required this.dragging,
    required this.hovered,
    required this.showWaveform,
    required this.waveformPos,
    required this.peaks,
    required this.cs,
  });

  @override
  void paint(Canvas canvas, Size size) {
    const pad = 8.0;
    final left = pad;
    final right = math.max(left + 8, size.width - pad);
    final span = right - left;
    final p = progress.clamp(0.0, 1.0);
    final thumbX = left + span * p;

    if (showWaveform && peaks != null && peaks!.isNotEmpty) {
      _paintWaveform(canvas, size, left, right, p);
      final tw = dragging ? 2.4 : 3.8;
      final th = dragging ? size.height * 0.74 : size.height * 0.56;
      canvas.drawRRect(
        RRect.fromRectAndRadius(
          Rect.fromCenter(
            center: Offset(thumbX, size.height * 0.5),
            width: tw,
            height: th,
          ),
          Radius.circular(tw * 0.5),
        ),
        Paint()..color = cs.primary,
      );
      return;
    }

    final cy = size.height * 0.5;
    const gap = 6.0;
    final activeEnd = math.max(left, thumbX - gap);
    final inactiveStart = math.min(right, thumbX + gap);

    final trackPaint = Paint()
      ..style = PaintingStyle.stroke
      ..strokeWidth = 4.0
      ..strokeCap = StrokeCap.round
      ..color = cs.onSurface.withValues(alpha: cs.dark ? 0.18 : 0.14);

    if (inactiveStart < right) {
      canvas.drawLine(Offset(inactiveStart, cy), Offset(right, cy), trackPaint);
      final bufX = left + span * buffered.clamp(p, 1.0);
      if (bufX > inactiveStart + 1) {
        canvas.drawLine(
          Offset(inactiveStart, cy),
          Offset(bufX, cy),
          trackPaint..color = cs.primary.withValues(alpha: 0.30),
        );
      }
    }

    if (activeEnd > left + 1) {
      final activePaint = Paint()
        ..style = PaintingStyle.stroke
        ..strokeWidth = 4.0
        ..strokeCap = StrokeCap.round
        ..color = cs.primary;
      final waveAmp = 3.0 * amp;
      if (waveAmp > 0.1) {
        final path = Path();
        final steps = ((activeEnd - left) / 2.5).ceil().clamp(4, 400);
        for (int i = 0; i <= steps; i++) {
          final t = i / steps;
          final x = left + (activeEnd - left) * t;
          final env = math
              .min((x - left) / 14.0, (activeEnd - x) / 14.0)
              .clamp(0.0, 1.0);
          final y = cy + math.sin((x / 36.0) * math.pi * 2 - phase) * waveAmp * env;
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

    // End stop dot
    canvas.drawCircle(
      Offset(right, cy),
      2.0,
      Paint()..color = cs.primary.withValues(alpha: 0.55),
    );

    // M3E vertical pill thumb
    final tw = dragging ? 2.4 : 4.0;
    final th = dragging ? 28.0 : hovered ? 26.0 : 22.0;
    canvas.drawRRect(
      RRect.fromRectAndRadius(
        Rect.fromCenter(center: Offset(thumbX, cy), width: tw, height: th),
        Radius.circular(tw * 0.5),
      ),
      Paint()..color = cs.primary,
    );
  }

  void _paintWaveform(
      Canvas canvas, Size size, double left, double right, double p) {
    final w = math.max(16.0, right - left);
    final cyFrac = switch (waveformPos) { 1 => 0.80, 2 => 0.20, _ => 0.59 };
    final cy = 2.0 + (size.height - 4.0) * cyFrac;
    const gap = 2.1;
    const step = 5.0;
    final count = (w / step).floor().clamp(16, 180);
    final bw = (step * 0.60).clamp(2.0, 3.6);
    final r = Radius.circular(bw * 0.5);
    final upAvail = math.max(2.0, cy - 3.0 - gap);
    final dnAvail = math.max(2.0, size.height - 3.0 - cy - gap);

    canvas.drawLine(
      Offset(left, cy),
      Offset(right, cy),
      Paint()
        ..strokeWidth = 1.6
        ..color = cs.onSurface.withValues(alpha: 0.16),
    );

    final unplayed = cs.onSurface.withValues(alpha: 0.24);
    final bufCol = Color.lerp(unplayed, cs.primary, 0.28)!;
    final paint = Paint();

    for (int i = 0; i < count; i++) {
      final f = (i + 0.5) / count;
      final x = left + f * w - bw * 0.5;
      final pi = (f * peaks!.length).floor().clamp(0, peaks!.length - 1);
      final a = peaks![pi].clamp(0.06, 1.0);
      final col = f <= p ? cs.primary : f <= buffered ? bufCol : unplayed;

      if (waveformPos != 2) {
        final bh = math.max(2.0, a * upAvail);
        paint.color = col;
        canvas.drawRRect(
            RRect.fromRectAndRadius(Rect.fromLTWH(x, cy - gap - bh, bw, bh), r),
            paint);
      }
      if (waveformPos != 1) {
        final sc = waveformPos == 0 ? 0.56 : 1.0;
        final bh = math.max(2.0, a * dnAvail * sc);
        paint.color = waveformPos == 0 ? col.withValues(alpha: col.a * 0.55) : col;
        canvas.drawRRect(
            RRect.fromRectAndRadius(Rect.fromLTWH(x, cy + gap, bw, bh), r),
            paint);
      }
    }
  }

  @override
  bool shouldRepaint(covariant _WavySeekPainter old) => true;
}

/// 144 Hz GPU Audio Spectrum with 3-frame motion trails.
class AudioSpectrumView extends StatefulWidget {
  final ValueListenable<TickFrame> tick;
  final Color color;
  final bool motionBlur;
  final int opacityPct;

  const AudioSpectrumView({
    super.key,
    required this.tick,
    required this.color,
    required this.motionBlur,
    required this.opacityPct,
  });

  @override
  State<AudioSpectrumView> createState() => _AudioSpectrumViewState();
}

class _AudioSpectrumViewState extends State<AudioSpectrumView>
    with SingleTickerProviderStateMixin {
  late final Ticker _ticker;
  List<double> _live = List.filled(36, 0);
  List<double> _t1 = List.filled(36, 0);
  List<double> _t2 = List.filled(36, 0);
  List<double> _t3 = List.filled(36, 0);
  Duration _last = Duration.zero;

  @override
  void initState() {
    super.initState();
    _ticker = createTicker(_step)..start();
  }

  void _step(Duration elapsed) {
    final dt = _last == Duration.zero
        ? 1 / 120
        : ((elapsed - _last).inMicroseconds / 1e6).clamp(0.001, 0.04);
    _last = elapsed;
    final tk = widget.tick.value;
    final target = tk.spec;
    if (target.isEmpty) return;
    if (_live.length != target.length) {
      _live = List.filled(target.length, 0);
      _t1 = List.filled(target.length, 0);
      _t2 = List.filled(target.length, 0);
      _t3 = List.filled(target.length, 0);
    }
    _t3 = List.of(_t2);
    _t2 = List.of(_t1);
    _t1 = List.of(_live);
    final k = 1.0 - math.exp(-22.0 * dt);
    bool any = false;
    for (int i = 0; i < _live.length; i++) {
      final tgt = tk.playing ? target[i] : 0.0;
      _live[i] += (tgt - _live[i]) * k;
      if (_live[i] > 0.003) any = true;
    }
    if (any || tk.playing) setState(() {});
  }

  @override
  void dispose() {
    _ticker.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    return CustomPaint(
      painter: _SpectrumPainter(
        live: _live,
        t1: _t1,
        t2: _t2,
        t3: _t3,
        color: widget.color,
        motionBlur: widget.motionBlur,
        opacity: (widget.opacityPct / 100.0).clamp(0.15, 1.0),
      ),
    );
  }
}

class _SpectrumPainter extends CustomPainter {
  final List<double> live, t1, t2, t3;
  final Color color;
  final bool motionBlur;
  final double opacity;

  const _SpectrumPainter({
    required this.live,
    required this.t1,
    required this.t2,
    required this.t3,
    required this.color,
    required this.motionBlur,
    required this.opacity,
  });

  @override
  void paint(Canvas canvas, Size size) {
    if (live.isEmpty || size.width < 20) return;
    final n = live.length;
    final step = size.width / n;
    final bw = math.max(2.0, step * 0.66);
    final r = Radius.circular(bw * 0.5);
    final maxH = size.height * 0.92;
    final paint = Paint();

    void pass(List<double> vals, double a) {
      paint.color = color.withValues(alpha: (a * opacity).clamp(0.0, 1.0));
      for (int i = 0; i < vals.length; i++) {
        final bh = math.max(2.0, vals[i].clamp(0.0, 1.0) * maxH);
        final x = i * step + (step - bw) * 0.5;
        canvas.drawRRect(
          RRect.fromRectAndRadius(
            Rect.fromLTWH(x, size.height - bh, bw, bh),
            r,
          ),
          paint,
        );
      }
    }

    if (motionBlur) {
      pass(t3, 0.14);
      pass(t2, 0.24);
      pass(t1, 0.36);
    }
    pass(live, 0.56);
  }

  @override
  bool shouldRepaint(covariant _SpectrumPainter old) => true;
}

/// Mobile Soniva's rotating 9-lobe M3 Expressive `MorphBlob` (`Widgets2.kt`).
class MorphBlob extends StatefulWidget {
  final Color colorA;
  final Color colorB;
  final double size;
  final Widget? child;

  const MorphBlob({
    super.key,
    required this.colorA,
    required this.colorB,
    this.size = 220,
    this.child,
  });

  @override
  State<MorphBlob> createState() => _MorphBlobState();
}

class _MorphBlobState extends State<MorphBlob>
    with SingleTickerProviderStateMixin {
  late final Ticker _ticker;
  double _t = 0;
  Duration _last = Duration.zero;

  @override
  void initState() {
    super.initState();
    _ticker = createTicker((d) {
      final dt = _last == Duration.zero
          ? 0.016
          : ((d - _last).inMicroseconds / 1e6).clamp(0.001, 0.05);
      _last = d;
      setState(() => _t += dt);
    })
      ..start();
  }

  @override
  void dispose() {
    _ticker.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    return SizedBox(
      width: widget.size,
      height: widget.size,
      child: CustomPaint(
        painter: _MorphBlobPainter(_t, widget.colorA, widget.colorB),
        child: Center(child: widget.child),
      ),
    );
  }
}

class _MorphBlobPainter extends CustomPainter {
  final double t;
  final Color a;
  final Color b;
  const _MorphBlobPainter(this.t, this.a, this.b);

  @override
  void paint(Canvas canvas, Size size) {
    final cx = size.width * 0.5;
    final cy = size.height * 0.5;
    final base = math.min(size.width, size.height) * 0.43;
    final rot = t * 0.24;
    final w2 = 0.085 * (0.85 + 0.15 * math.sin(t * 0.9));
    final path = Path();
    const steps = 96;
    for (int i = 0; i <= steps; i++) {
      final ang = i * 2 * math.pi / steps;
      final r = base *
          (1 + w2 * math.cos(9 * ang + t * 0.5) + 0.025 * math.sin(3 * ang - t * 1.1));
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
  }

  @override
  bool shouldRepaint(covariant _MorphBlobPainter old) =>
      old.t != t || old.a != a || old.b != b;
}

/// Exact monochrome Soniva scalloped brand icon (ported from mobile `SonivaLogoPaths`).
class SonivaLogo extends StatelessWidget {
  final double size;
  final bool darkBg;
  const SonivaLogo({super.key, this.size = 22, this.darkBg = true});

  @override
  Widget build(BuildContext context) {
    return SizedBox(
      width: size,
      height: size,
      child: CustomPaint(painter: _SonivaLogoPainter(darkBg: darkBg)),
    );
  }
}

class _SonivaLogoPainter extends CustomPainter {
  final bool darkBg;
  const _SonivaLogoPainter({required this.darkBg});

  @override
  void paint(Canvas canvas, Size size) {
    final s = size.width / 72.0;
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

    // 10-lobe scalloped outer badge centered at (36, 36)
    final scallop = Path();
    const steps = 80;
    for (int i = 0; i <= steps; i++) {
      final a = i * 2 * math.pi / steps;
      final r = 21.5 * (1.0 + 0.095 * math.cos(10 * a));
      final x = 36 + r * math.cos(a);
      final y = 36 + r * math.sin(a);
      if (i == 0) {
        scallop.moveTo(x, y);
      } else {
        scallop.lineTo(x, y);
      }
    }
    scallop.close();
    canvas.drawPath(scallop, Paint()..color = const Color(0xFFD6D6DE));

    final play = Path()
      ..moveTo(30.2, 26.2)
      ..lineTo(30.2, 45.8)
      ..quadraticBezierTo(30.2, 47.4, 31.8, 46.5)
      ..lineTo(46.2, 37.2)
      ..quadraticBezierTo(47.4, 36.0, 46.2, 34.8)
      ..lineTo(31.8, 25.5)
      ..quadraticBezierTo(30.2, 24.6, 30.2, 26.2)
      ..close();
    canvas.drawPath(play, Paint()..color = const Color(0xFF0F0F12));
    canvas.restore();
  }

  @override
  bool shouldRepaint(covariant _SonivaLogoPainter old) => old.darkBg != darkBg;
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

  const DraggableMarquee({super.key, required this.text, required this.style});

  @override
  State<DraggableMarquee> createState() => _DraggableMarqueeState();
}

class _DraggableMarqueeState extends State<DraggableMarquee>
    with SingleTickerProviderStateMixin {
  late final Ticker _ticker;
  double _offset = 0;
  double _textW = 0;
  double _viewW = 0;
  bool _dragging = false;
  DateTime _resumeAt = DateTime.now().add(const Duration(seconds: 2));
  Duration _last = Duration.zero;
  static const double _gap = 48.0;

  @override
  void initState() {
    super.initState();
    _ticker = createTicker(_step)..start();
  }

  @override
  void didUpdateWidget(covariant DraggableMarquee oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (oldWidget.text != widget.text) {
      _offset = 0;
      _resumeAt = DateTime.now().add(const Duration(milliseconds: 1600));
    }
  }

  void _step(Duration elapsed) {
    final dt = _last == Duration.zero
        ? 0.016
        : ((elapsed - _last).inMicroseconds / 1e6).clamp(0.001, 0.05);
    _last = elapsed;
    if (_dragging || _textW <= _viewW + 2) return;
    if (DateTime.now().isBefore(_resumeAt)) return;
    final loopSpan = _textW + _gap;
    setState(() {
      _offset = (_offset + 34.0 * dt) % loopSpan;
    });
  }

  @override
  void dispose() {
    _ticker.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    return LayoutBuilder(
      builder: (_, box) {
        _viewW = box.maxWidth;
        final tp = TextPainter(
          text: TextSpan(text: widget.text, style: widget.style),
          maxLines: 1,
          textDirection: TextDirection.ltr,
        )..layout();
        _textW = tp.width;
        final needsScroll = _textW > _viewW + 2;
        if (!needsScroll) {
          return Text(widget.text,
              maxLines: 1, overflow: TextOverflow.clip, style: widget.style);
        }
        final loopSpan = _textW + _gap;
        return MouseRegion(
          cursor:
              _dragging ? SystemMouseCursors.grabbing : SystemMouseCursors.grab,
          child: GestureDetector(
            onHorizontalDragStart: (_) => setState(() => _dragging = true),
            onHorizontalDragUpdate: (d) {
              setState(() {
                var v = (_offset - d.delta.dx) % loopSpan;
                if (v < 0) v += loopSpan;
                _offset = v;
              });
            },
            onHorizontalDragEnd: (_) {
              setState(() {
                _dragging = false;
                _resumeAt =
                    DateTime.now().add(const Duration(milliseconds: 3500));
              });
            },
            child: ClipRect(
              child: SizedBox(
                width: _viewW,
                height: tp.height,
                child: CustomPaint(
                  painter: _MarqueePainter(
                    tp: tp,
                    offset: _offset,
                    loopSpan: loopSpan,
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
  final double offset;
  final double loopSpan;
  const _MarqueePainter({
    required this.tp,
    required this.offset,
    required this.loopSpan,
  });

  @override
  void paint(Canvas canvas, Size size) {
    tp.paint(canvas, Offset(-offset, 0));
    tp.paint(canvas, Offset(loopSpan - offset, 0));
  }

  @override
  bool shouldRepaint(covariant _MarqueePainter old) =>
      old.offset != offset || old.loopSpan != loopSpan;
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

/// Cached network artwork helper with smooth fade-in and Material placeholder.
class SonivaArt extends StatelessWidget {
  final String url;
  final Map<String, String> headers;
  final double size;
  final double radius;
  final SonivaScheme cs;

  const SonivaArt({
    super.key,
    required this.url,
    required this.headers,
    required this.size,
    required this.radius,
    required this.cs,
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

    if (url.isEmpty) return fallback;
    return ClipRRect(
      borderRadius: BorderRadius.circular(radius),
      child: Image.network(
        url,
        headers: headers,
        width: size,
        height: size,
        fit: BoxFit.cover,
        gaplessPlayback: true,
        frameBuilder: (_, child, frame, sync) {
          if (sync || frame != null) {
            return AnimatedOpacity(
              opacity: 1,
              duration: const Duration(milliseconds: 220),
              child: child,
            );
          }
          return fallback;
        },
        errorBuilder: (_, _, _) => fallback,
      ),
    );
  }
}
