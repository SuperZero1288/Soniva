//! Native 120–240 Hz GPU Motion Engine for Soniva Desktop (Material 3 Expressive):
//! - `Spring`: Critically-damped 2nd-order physics (zero rubbery overshoot)
//! - `SmoothScroll`: Custom vertical/horizontal inertial scroll widget (smooth wheel momentum +
//!   click-drag fling inertia + edge fade masks; horizontal never steals vertical wheel!)
//! - `MotionBox`: GPU `Transformation` translate/scale/clip wrapper for tab & page transitions
//! - `LiquidTabPill`: Asymmetric leading/trailing spring liquid-stretch tab indicator widget
//! - `MorphShell`: Continuous geometric PlayBar <-> Full Now Playing expanding sheet widget
//! - `SwipeDeck`: Live velocity-tracked mouse-drag swipe gesture widget (2-phase jacket & PlayBar swipe)

use iced::advanced::layout::{self, Layout};
use iced::advanced::renderer::{self, Quad};
use iced::advanced::widget::{self, Tree, Widget};
use iced::advanced::{Clipboard, Renderer as _, Shell, overlay};
use iced::{
    Background, Border, Color, Element, Event, Gradient, Length, Point, Rectangle, Renderer, Shadow,
    Size, Theme, Transformation, Vector, gradient, mouse, window,
};
use std::time::Instant;

// ============================================================================
// 1) Critically-Damped Spring Integrator (Desktop M3 Expressive Curves)
// ============================================================================

#[derive(Debug, Clone, Copy)]
pub struct Spring {
    pub value: f32,
    pub target: f32,
    pub velocity: f32,
    pub stiffness: f32,
    pub damping_ratio: f32,
}

impl Spring {
    pub fn new(initial: f32, stiffness: f32, damping_ratio: f32) -> Self {
        Self { value: initial, target: initial, velocity: 0.0, stiffness, damping_ratio }
    }

    pub fn spatial_fast(initial: f32) -> Self { Self::new(initial, 540.0, 0.98) }
    pub fn spatial_default(initial: f32) -> Self { Self::new(initial, 340.0, 0.97) }
    pub fn liquid(initial: f32) -> Self { Self::new(initial, 290.0, 0.96) }
    pub fn liquid_soft(initial: f32) -> Self { Self::new(initial, 210.0, 0.98) }
    pub fn theme_morph(initial: f32) -> Self { Self::new(initial, 175.0, 0.98) }

    pub fn snap(&mut self, v: f32) {
        self.value = v;
        self.target = v;
        self.velocity = 0.0;
    }

    pub fn set_target(&mut self, t: f32) {
        self.target = t;
    }

    pub fn is_active(&self) -> bool {
        (self.value - self.target).abs() > 0.001 || self.velocity.abs() > 0.004
    }

    pub fn step(&mut self, dt_sec: f32) -> bool {
        if !self.is_active() {
            self.value = self.target;
            self.velocity = 0.0;
            return false;
        }
        let dt = dt_sec.clamp(0.0005, 0.05);
        let substeps = if dt > 0.012 { 3 } else { 1 };
        let h = dt / substeps as f32;
        let omega = self.stiffness.sqrt();
        let c = 2.0 * self.damping_ratio * omega;
        for _ in 0..substeps {
            let x = self.value - self.target;
            let acc = -self.stiffness * x - c * self.velocity;
            self.velocity += acc * h;
            self.value += self.velocity * h;
        }
        if !self.is_active() {
            self.value = self.target;
            self.velocity = 0.0;
            false
        } else {
            true
        }
    }
}

// ============================================================================
// 2) SmoothScroll — 240 Hz Momentum Wheel + Inertial Mouse-Drag Swipe + Edge Fades
// ============================================================================

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ScrollAxis {
    Vertical,
    Horizontal,
}

#[derive(Debug)]
struct ScrollState {
    offset: f32,
    target: f32,
    velocity: f32,
    // Mouse drag + fling inertia tracking
    pointer_down: bool,
    dragging: bool,
    press_pos: Point,
    last_pos: Point,
    last_move_at: Option<Instant>,
    last_frame_at: Option<Instant>,
    // Track hovered state for subtle scrollbar thumb
    hovered: bool,
}

impl Default for ScrollState {
    fn default() -> Self {
        Self {
            offset: 0.0,
            target: 0.0,
            velocity: 0.0,
            pointer_down: false,
            dragging: false,
            press_pos: Point::ORIGIN,
            last_pos: Point::ORIGIN,
            last_move_at: None,
            last_frame_at: None,
            hovered: false,
        }
    }
}

pub struct SmoothScroll<'a, Message> {
    content: Element<'a, Message>,
    axis: ScrollAxis,
    width: Length,
    height: Length,
    fade_start: f32,
    fade_end: f32,
    fade_color: Option<Color>,
    show_bar: bool,
    bar_color: Color,
}

impl<'a, Message> SmoothScroll<'a, Message> {
    pub fn vertical(content: impl Into<Element<'a, Message>>) -> Self {
        Self {
            content: content.into(),
            axis: ScrollAxis::Vertical,
            width: Length::Fill,
            height: Length::Fill,
            fade_start: 26.0,
            fade_end: 54.0,
            fade_color: None,
            show_bar: true,
            bar_color: Color::from_rgba(1.0, 1.0, 1.0, 0.24),
        }
    }

    pub fn horizontal(content: impl Into<Element<'a, Message>>) -> Self {
        Self {
            content: content.into(),
            axis: ScrollAxis::Horizontal,
            width: Length::Fill,
            height: Length::Shrink,
            fade_start: 20.0,
            fade_end: 24.0,
            fade_color: None,
            show_bar: false,
            bar_color: Color::TRANSPARENT,
        }
    }

    pub fn height(mut self, h: impl Into<Length>) -> Self {
        self.height = h.into();
        self
    }

    pub fn fade(mut self, surface: Color, start: f32, end: f32) -> Self {
        self.fade_color = Some(surface);
        self.fade_start = start;
        self.fade_end = end;
        self
    }

    pub fn bar_color(mut self, c: Color) -> Self {
        self.bar_color = c;
        self
    }
}

impl<'a, Message: 'a> Widget<Message, Theme, Renderer> for SmoothScroll<'a, Message> {
    fn tag(&self) -> widget::tree::Tag {
        widget::tree::Tag::of::<ScrollState>()
    }

    fn state(&self) -> widget::tree::State {
        widget::tree::State::new(ScrollState::default())
    }

    fn children(&self) -> Vec<Tree> {
        vec![Tree::new(&self.content)]
    }

    fn diff(&self, tree: &mut Tree) {
        tree.diff_children(std::slice::from_ref(&self.content));
    }

    fn size(&self) -> Size<Length> {
        Size::new(self.width, self.height)
    }

    fn layout(&mut self, tree: &mut Tree, renderer: &Renderer, limits: &layout::Limits) -> layout::Node {
        let limits = limits.width(self.width).height(self.height);
        let child_limits = match self.axis {
            ScrollAxis::Vertical => layout::Limits::new(
                Size::new(limits.min().width, 0.0),
                Size::new(limits.max().width, f32::INFINITY),
            ),
            ScrollAxis::Horizontal => layout::Limits::new(
                Size::new(0.0, limits.min().height),
                Size::new(f32::INFINITY, limits.max().height),
            ),
        };
        let child_node = self.content.as_widget_mut().layout(&mut tree.children[0], renderer, &child_limits);
        let child_sz = child_node.size();
        let own_sz = match self.axis {
            ScrollAxis::Vertical => limits.resolve(self.width, self.height, child_sz),
            ScrollAxis::Horizontal => limits.resolve(
                self.width,
                self.height,
                Size::new(child_sz.width.min(limits.max().width), child_sz.height),
            ),
        };
        layout::Node::with_children(own_sz, vec![child_node])
    }

    fn update(
        &mut self,
        tree: &mut Tree,
        event: &Event,
        layout: Layout<'_>,
        cursor: mouse::Cursor,
        renderer: &Renderer,
        clipboard: &mut dyn Clipboard,
        shell: &mut Shell<'_, Message>,
        viewport: &Rectangle,
    ) {
        let bounds = layout.bounds();
        let child_layout = layout.children().next().unwrap();
        let child_bounds = child_layout.bounds();
        let max_scroll = match self.axis {
            ScrollAxis::Vertical => (child_bounds.height - bounds.height).max(0.0),
            ScrollAxis::Horizontal => (child_bounds.width - bounds.width).max(0.0),
        };
        let st = tree.state.downcast_mut::<ScrollState>();
        let over = cursor.is_over(bounds);
        st.hovered = over;

        // Clamp bounds smoothly if window resized
        if st.target > max_scroll {
            st.target = max_scroll;
        }
        if st.offset > max_scroll && !st.dragging {
            st.offset = max_scroll;
        }

        // Handle 120–240 Hz animation step on RedrawRequested
        if let Event::Window(window::Event::RedrawRequested(now)) = event {
            let dt = st
                .last_frame_at
                .map(|p| now.duration_since(p).as_secs_f32().clamp(0.001, 0.04))
                .unwrap_or(1.0 / 120.0);
            st.last_frame_at = Some(*now);

            let mut active = false;
            if !st.dragging {
                // Fling inertia coasting (`exp(-4.6 * dt)`)
                if st.velocity.abs() > 12.0 {
                    st.offset += st.velocity * dt;
                    st.velocity *= (-4.6 * dt).exp();
                    if st.offset < 0.0 {
                        st.offset = 0.0;
                        st.velocity = 0.0;
                    } else if st.offset > max_scroll {
                        st.offset = max_scroll;
                        st.velocity = 0.0;
                    }
                    st.target = st.offset;
                    active = st.velocity.abs() > 12.0;
                } else {
                    st.velocity = 0.0;
                    // Smooth wheel easing (`exp(-15.5 * dt)` — macOS / Java parity)
                    let diff = st.target - st.offset;
                    if diff.abs() > 0.30 {
                        let follow = 1.0 - (-15.5 * dt).exp();
                        st.offset += diff * follow;
                        active = (st.target - st.offset).abs() > 0.30;
                    } else {
                        st.offset = st.target;
                    }
                }
            }
            if active {
                shell.request_redraw();
            } else {
                st.last_frame_at = None;
            }
        }

        // Mouse wheel (Horizontal strips NEVER hijack vertical wheel!)
        if let Event::Mouse(mouse::Event::WheelScrolled { delta }) = event {
            if over && max_scroll > 0.5 && !shell.is_event_captured() {
                let (dx, dy) = match *delta {
                    mouse::ScrollDelta::Lines { x, y } => (x * 86.0, y * 86.0),
                    mouse::ScrollDelta::Pixels { x, y } => (x, y),
                };
                let step = match self.axis {
                    ScrollAxis::Vertical => {
                        if dy.abs() > 0.01 { Some(-dy) } else { None }
                    }
                    ScrollAxis::Horizontal => {
                        // Only capture genuinely horizontal wheel/trackpad gestures
                        if dx.abs() > dy.abs() && dx.abs() > 0.01 { Some(-dx) } else { None }
                    }
                };
                if let Some(delta_px) = step {
                    // Instant direction reversal just like macOS/Java SmoothScrollMath
                    let cur_rem = st.target - st.offset;
                    if (cur_rem > 1.0 && delta_px < 0.0) || (cur_rem < -1.0 && delta_px > 0.0) {
                        st.target = st.offset;
                    }
                    st.velocity = 0.0;
                    st.target = (st.target + delta_px).clamp(0.0, max_scroll);
                    st.last_frame_at = Some(Instant::now());
                    shell.capture_event();
                    shell.request_redraw();
                    return;
                }
            }
        }

        // Mouse click-drag with fling inertia (both vertical and horizontal!)
        match event {
            Event::Mouse(mouse::Event::ButtonPressed(mouse::Button::Left)) => {
                if over && max_scroll > 0.5 && !shell.is_event_captured() {
                    if let Some(pos) = cursor.position() {
                        st.pointer_down = true;
                        st.dragging = false;
                        st.press_pos = pos;
                        st.last_pos = pos;
                        st.last_move_at = Some(Instant::now());
                        st.velocity = 0.0;
                        st.target = st.offset;
                    }
                }
            }
            Event::Mouse(mouse::Event::CursorMoved { position }) => {
                if st.pointer_down {
                    let dx_total = position.x - st.press_pos.x;
                    let dy_total = position.y - st.press_pos.y;
                    if !st.dragging {
                        let primary = match self.axis {
                            ScrollAxis::Vertical => dy_total.abs(),
                            ScrollAxis::Horizontal => dx_total.abs(),
                        };
                        let cross = match self.axis {
                            ScrollAxis::Vertical => dx_total.abs(),
                            ScrollAxis::Horizontal => dy_total.abs(),
                        };
                        if primary > 7.0 && primary >= cross * 1.15 {
                            st.dragging = true;
                            st.last_pos = *position;
                            st.last_move_at = Some(Instant::now());
                            shell.capture_event();
                            shell.request_redraw();
                            return;
                        }
                    } else {
                        let now = Instant::now();
                        let dt = st
                            .last_move_at
                            .map(|p| now.duration_since(p).as_secs_f32().clamp(0.002, 0.06))
                            .unwrap_or(0.016);
                        let delta = match self.axis {
                            ScrollAxis::Vertical => st.last_pos.y - position.y,
                            ScrollAxis::Horizontal => st.last_pos.x - position.x,
                        };
                        st.offset = (st.offset + delta).clamp(0.0, max_scroll);
                        st.target = st.offset;
                        let inst_v = (delta / dt).clamp(-4200.0, 4200.0);
                        st.velocity = st.velocity * 0.45 + inst_v * 0.55;
                        st.last_pos = *position;
                        st.last_move_at = Some(now);
                        shell.capture_event();
                        shell.request_redraw();
                        return;
                    }
                }
            }
            Event::Mouse(mouse::Event::ButtonReleased(mouse::Button::Left)) => {
                if st.pointer_down {
                    let was_dragging = st.dragging;
                    st.pointer_down = false;
                    st.dragging = false;
                    if was_dragging {
                        // Reset any child button pressed state without triggering clicks!
                        self.content.as_widget_mut().update(
                            &mut tree.children[0],
                            event,
                            child_layout,
                            mouse::Cursor::Unavailable,
                            renderer,
                            clipboard,
                            shell,
                            viewport,
                        );
                        // Drop stale velocity if user paused finger before release
                        if let Some(lm) = st.last_move_at {
                            if lm.elapsed().as_millis() > 80 {
                                st.velocity = 0.0;
                            }
                        }
                        if st.velocity.abs() < 110.0 {
                            st.velocity = 0.0;
                        }
                        st.last_frame_at = Some(Instant::now());
                        shell.capture_event();
                        shell.request_redraw();
                        return;
                    }
                }
            }
            _ => {}
        }

        // Translate cursor into scrolled child coordinates for pixel-accurate clicks/hovers!
        let translation = match self.axis {
            ScrollAxis::Vertical => Vector::new(0.0, st.offset),
            ScrollAxis::Horizontal => Vector::new(st.offset, 0.0),
        };
        let child_cursor = if over {
            cursor.position().map(|p| p + translation).map(mouse::Cursor::Available).unwrap_or(mouse::Cursor::Unavailable)
        } else {
            mouse::Cursor::Unavailable
        };
        let child_viewport = Rectangle {
            x: bounds.x + translation.x,
            y: bounds.y + translation.y,
            width: bounds.width,
            height: bounds.height,
        };
        let clipped_vp = viewport
            .intersection(&bounds)
            .map(|r| Rectangle { x: r.x + translation.x, y: r.y + translation.y, width: r.width, height: r.height })
            .unwrap_or(child_viewport);

        self.content.as_widget_mut().update(
            &mut tree.children[0],
            event,
            child_layout,
            child_cursor,
            renderer,
            clipboard,
            shell,
            &clipped_vp,
        );
    }

    fn mouse_interaction(
        &self,
        tree: &Tree,
        layout: Layout<'_>,
        cursor: mouse::Cursor,
        viewport: &Rectangle,
        renderer: &Renderer,
    ) -> mouse::Interaction {
        let st = tree.state.downcast_ref::<ScrollState>();
        if st.dragging {
            return mouse::Interaction::Grabbing;
        }
        let bounds = layout.bounds();
        if !cursor.is_over(bounds) {
            return mouse::Interaction::None;
        }
        let translation = match self.axis {
            ScrollAxis::Vertical => Vector::new(0.0, st.offset),
            ScrollAxis::Horizontal => Vector::new(st.offset, 0.0),
        };
        let child_cursor = cursor
            .position()
            .map(|p| p + translation)
            .map(mouse::Cursor::Available)
            .unwrap_or(mouse::Cursor::Unavailable);
        let child_vp = Rectangle {
            x: bounds.x + translation.x,
            y: bounds.y + translation.y,
            width: bounds.width,
            height: bounds.height,
        };
        let _ = viewport;
        self.content.as_widget().mouse_interaction(
            &tree.children[0],
            layout.children().next().unwrap(),
            child_cursor,
            &child_vp,
            renderer,
        )
    }

    fn draw(
        &self,
        tree: &Tree,
        renderer: &mut Renderer,
        theme: &Theme,
        style: &renderer::Style,
        layout: Layout<'_>,
        cursor: mouse::Cursor,
        viewport: &Rectangle,
    ) {
        let bounds = layout.bounds();
        let Some(visible_bounds) = bounds.intersection(viewport) else {
            return;
        };
        let st = tree.state.downcast_ref::<ScrollState>();
        let child_layout = layout.children().next().unwrap();
        let child_bounds = child_layout.bounds();
        let max_scroll = match self.axis {
            ScrollAxis::Vertical => (child_bounds.height - bounds.height).max(0.0),
            ScrollAxis::Horizontal => (child_bounds.width - bounds.width).max(0.0),
        };
        let translation = match self.axis {
            ScrollAxis::Vertical => Vector::new(0.0, st.offset),
            ScrollAxis::Horizontal => Vector::new(st.offset, 0.0),
        };
        let child_cursor = if cursor.is_over(bounds) && !st.dragging {
            cursor.position().map(|p| p + translation).map(mouse::Cursor::Available).unwrap_or(mouse::Cursor::Unavailable)
        } else {
            mouse::Cursor::Unavailable
        };
        let child_vp = Rectangle {
            x: visible_bounds.x + translation.x,
            y: visible_bounds.y + translation.y,
            width: visible_bounds.width,
            height: visible_bounds.height,
        };

        renderer.with_layer(visible_bounds, |renderer| {
            renderer.with_translation(Vector::new(-translation.x, -translation.y), |renderer| {
                self.content.as_widget().draw(
                    &tree.children[0],
                    renderer,
                    theme,
                    style,
                    child_layout,
                    child_cursor,
                    &child_vp,
                );
            });

            // Smooth GPU edge fade masks (zero FBO overhead!)
            if let Some(surf) = self.fade_color {
                let clear = Color { a: 0.0, ..surf };
                match self.axis {
                    ScrollAxis::Vertical => {
                        if st.offset > 2.0 && self.fade_start > 0.0 {
                            let a = ((st.offset - 2.0) / 28.0).clamp(0.0, 1.0);
                            let g = gradient::Linear::new(std::f32::consts::PI)
                                .add_stop(0.0, Color { a, ..surf })
                                .add_stop(1.0, clear);
                            renderer.fill_quad(
                                Quad { bounds: Rectangle { x: bounds.x, y: bounds.y, width: bounds.width, height: self.fade_start }, ..Quad::default() },
                                Background::Gradient(Gradient::Linear(g)),
                            );
                        }
                        if max_scroll - st.offset > 2.0 && self.fade_end > 0.0 {
                            let g = gradient::Linear::new(std::f32::consts::PI)
                                .add_stop(0.0, clear)
                                .add_stop(1.0, Color { a: 0.92, ..surf });
                            renderer.fill_quad(
                                Quad {
                                    bounds: Rectangle { x: bounds.x, y: bounds.y + bounds.height - self.fade_end, width: bounds.width, height: self.fade_end },
                                    ..Quad::default()
                                },
                                Background::Gradient(Gradient::Linear(g)),
                            );
                        }
                    }
                    ScrollAxis::Horizontal => {
                        if st.offset > 2.0 && self.fade_start > 0.0 {
                            let a = ((st.offset - 2.0) / 24.0).clamp(0.0, 1.0);
                            let g = gradient::Linear::new(std::f32::consts::FRAC_PI_2)
                                .add_stop(0.0, Color { a, ..surf })
                                .add_stop(1.0, clear);
                            renderer.fill_quad(
                                Quad { bounds: Rectangle { x: bounds.x, y: bounds.y, width: self.fade_start, height: bounds.height }, ..Quad::default() },
                                Background::Gradient(Gradient::Linear(g)),
                            );
                        }
                        if max_scroll - st.offset > 2.0 && self.fade_end > 0.0 {
                            let a = ((max_scroll - st.offset - 2.0) / 24.0).clamp(0.0, 1.0);
                            let g = gradient::Linear::new(std::f32::consts::FRAC_PI_2)
                                .add_stop(0.0, clear)
                                .add_stop(1.0, Color { a, ..surf });
                            renderer.fill_quad(
                                Quad {
                                    bounds: Rectangle { x: bounds.x + bounds.width - self.fade_end, y: bounds.y, width: self.fade_end, height: bounds.height },
                                    ..Quad::default()
                                },
                                Background::Gradient(Gradient::Linear(g)),
                            );
                        }
                    }
                }
            }

            // Minimal macOS-style floating vertical scrollbar (only visible while hovering or moving)
            if self.show_bar && self.axis == ScrollAxis::Vertical && max_scroll > 4.0 && (st.hovered || st.velocity.abs() > 8.0 || (st.target - st.offset).abs() > 1.0) {
                let track_h = (bounds.height - 96.0).max(40.0);
                let ratio = (bounds.height / child_bounds.height.max(1.0)).clamp(0.08, 1.0);
                let thumb_h = (track_h * ratio).max(32.0);
                let frac = (st.offset / max_scroll).clamp(0.0, 1.0);
                let y = bounds.y + 46.0 + (track_h - thumb_h) * frac;
                renderer.fill_quad(
                    Quad {
                        bounds: Rectangle { x: bounds.x + bounds.width - 7.0, y, width: 4.0, height: thumb_h },
                        border: Border { radius: 2.0.into(), ..Border::default() },
                        ..Quad::default()
                    },
                    Background::Color(self.bar_color),
                );
            }
        });
    }

    fn overlay<'b>(
        &'b mut self,
        tree: &'b mut Tree,
        layout: Layout<'b>,
        renderer: &Renderer,
        viewport: &Rectangle,
        translation: Vector,
    ) -> Option<overlay::Element<'b, Message, Theme, Renderer>> {
        let st = tree.state.downcast_ref::<ScrollState>();
        let off = match self.axis {
            ScrollAxis::Vertical => Vector::new(0.0, -st.offset),
            ScrollAxis::Horizontal => Vector::new(-st.offset, 0.0),
        };
        self.content.as_widget_mut().overlay(
            &mut tree.children[0],
            layout.children().next().unwrap(),
            renderer,
            viewport,
            translation + off,
        )
    }
}

impl<'a, Message: 'a> From<SmoothScroll<'a, Message>> for Element<'a, Message> {
    fn from(w: SmoothScroll<'a, Message>) -> Self {
        Element::new(w)
    }
}

// ============================================================================
// 3) MotionBox — GPU Translate / Scale / Clip Wrapper (Tab Slides & Snack Slide)
// ============================================================================

pub struct MotionBox<'a, Message> {
    content: Element<'a, Message>,
    offset: Vector,
    scale: f32,
    clip: bool,
    width: Length,
    height: Length,
}

impl<'a, Message> MotionBox<'a, Message> {
    pub fn new(content: impl Into<Element<'a, Message>>) -> Self {
        Self {
            content: content.into(),
            offset: Vector::ZERO,
            scale: 1.0,
            clip: false,
            width: Length::Fill,
            height: Length::Fill,
        }
    }

    pub fn offset(mut self, dx: f32, dy: f32) -> Self {
        self.offset = Vector::new(dx, dy);
        self
    }

    pub fn scale(mut self, s: f32) -> Self {
        self.scale = s.clamp(0.05, 4.0);
        self
    }

    pub fn clip(mut self, clip: bool) -> Self {
        self.clip = clip;
        self
    }

    pub fn size(mut self, w: Length, h: Length) -> Self {
        self.width = w;
        self.height = h;
        self
    }
}

impl<'a, Message: 'a> Widget<Message, Theme, Renderer> for MotionBox<'a, Message> {
    fn children(&self) -> Vec<Tree> {
        vec![Tree::new(&self.content)]
    }

    fn diff(&self, tree: &mut Tree) {
        tree.diff_children(std::slice::from_ref(&self.content));
    }

    fn size(&self) -> Size<Length> {
        Size::new(self.width, self.height)
    }

    fn layout(&mut self, tree: &mut Tree, renderer: &Renderer, limits: &layout::Limits) -> layout::Node {
        let limits = limits.width(self.width).height(self.height);
        let child = self.content.as_widget_mut().layout(&mut tree.children[0], renderer, &limits);
        let sz = limits.resolve(self.width, self.height, child.size());
        layout::Node::with_children(sz, vec![child])
    }

    fn update(
        &mut self,
        tree: &mut Tree,
        event: &Event,
        layout: Layout<'_>,
        cursor: mouse::Cursor,
        renderer: &Renderer,
        clipboard: &mut dyn Clipboard,
        shell: &mut Shell<'_, Message>,
        viewport: &Rectangle,
    ) {
        let adj_cursor = cursor
            .position()
            .map(|p| Point::new(p.x - self.offset.x, p.y - self.offset.y))
            .map(mouse::Cursor::Available)
            .unwrap_or(mouse::Cursor::Unavailable);
        self.content.as_widget_mut().update(
            &mut tree.children[0],
            event,
            layout.children().next().unwrap(),
            adj_cursor,
            renderer,
            clipboard,
            shell,
            viewport,
        );
    }

    fn mouse_interaction(
        &self,
        tree: &Tree,
        layout: Layout<'_>,
        cursor: mouse::Cursor,
        viewport: &Rectangle,
        renderer: &Renderer,
    ) -> mouse::Interaction {
        let adj_cursor = cursor
            .position()
            .map(|p| Point::new(p.x - self.offset.x, p.y - self.offset.y))
            .map(mouse::Cursor::Available)
            .unwrap_or(mouse::Cursor::Unavailable);
        self.content.as_widget().mouse_interaction(
            &tree.children[0],
            layout.children().next().unwrap(),
            adj_cursor,
            viewport,
            renderer,
        )
    }

    fn draw(
        &self,
        tree: &Tree,
        renderer: &mut Renderer,
        theme: &Theme,
        style: &renderer::Style,
        layout: Layout<'_>,
        cursor: mouse::Cursor,
        viewport: &Rectangle,
    ) {
        let bounds = layout.bounds();
        let child_layout = layout.children().next().unwrap();
        let adj_cursor = cursor
            .position()
            .map(|p| Point::new(p.x - self.offset.x, p.y - self.offset.y))
            .map(mouse::Cursor::Available)
            .unwrap_or(mouse::Cursor::Unavailable);

        let cx = bounds.x + bounds.width * 0.5;
        let cy = bounds.y + bounds.height * 0.5;
        let xform = if (self.scale - 1.0).abs() > 0.001 {
            Transformation::translate(cx + self.offset.x, cy + self.offset.y)
                * Transformation::scale(self.scale)
                * Transformation::translate(-cx, -cy)
        } else {
            Transformation::translate(self.offset.x, self.offset.y)
        };

        let draw_child = |renderer: &mut Renderer| {
            renderer.with_transformation(xform, |renderer| {
                self.content.as_widget().draw(
                    &tree.children[0],
                    renderer,
                    theme,
                    style,
                    child_layout,
                    adj_cursor,
                    viewport,
                );
            });
        };

        if self.clip {
            if let Some(vis) = bounds.intersection(viewport) {
                renderer.with_layer(vis, draw_child);
            }
        } else {
            draw_child(renderer);
        }
    }
}

impl<'a, Message: 'a> From<MotionBox<'a, Message>> for Element<'a, Message> {
    fn from(w: MotionBox<'a, Message>) -> Self {
        Element::new(w)
    }
}

// ============================================================================
// 4) LiquidTabPill — True Asymmetric Liquid-Stretch Floating Tab Indicator!
// ============================================================================

#[derive(Debug)]
struct LiquidPillState {
    initialized: bool,
    last_selected: Option<usize>,
    left: Spring,
    right: Spring,
    alpha: Spring,
    last_frame: Option<Instant>,
}

impl Default for LiquidPillState {
    fn default() -> Self {
        Self {
            initialized: false,
            last_selected: None,
            left: Spring::spatial_fast(0.0),
            right: Spring::spatial_fast(0.0),
            alpha: Spring::spatial_fast(1.0),
            last_frame: None,
        }
    }
}

/// Renders an animated GPU liquid-stretch pill behind a horizontal row of equal-width tab buttons.
pub struct LiquidTabPill<'a, Message> {
    content: Element<'a, Message>,
    selected: Option<usize>,
    slot_width: f32,
    inset_x: f32,
    pill_height: f32,
    pill_color: Color,
    pill_radius: f32,
}

impl<'a, Message> LiquidTabPill<'a, Message> {
    pub fn new(
        content: impl Into<Element<'a, Message>>,
        selected: Option<usize>,
        slot_width: f32,
        inset_x: f32,
        pill_height: f32,
        pill_color: Color,
        pill_radius: f32,
    ) -> Self {
        Self {
            content: content.into(),
            selected,
            slot_width,
            inset_x,
            pill_height,
            pill_color,
            pill_radius,
        }
    }
}

impl<'a, Message: 'a> Widget<Message, Theme, Renderer> for LiquidTabPill<'a, Message> {
    fn tag(&self) -> widget::tree::Tag {
        widget::tree::Tag::of::<LiquidPillState>()
    }

    fn state(&self) -> widget::tree::State {
        widget::tree::State::new(LiquidPillState::default())
    }

    fn children(&self) -> Vec<Tree> {
        vec![Tree::new(&self.content)]
    }

    fn diff(&self, tree: &mut Tree) {
        let st = tree.state.downcast_mut::<LiquidPillState>();
        if let Some(sel) = self.selected {
            let tgt_l = self.inset_x + sel as f32 * self.slot_width;
            let tgt_r = tgt_l + self.slot_width;
            if !st.initialized {
                st.initialized = true;
                st.left.snap(tgt_l);
                st.right.snap(tgt_r);
                st.alpha.snap(1.0);
            } else if st.last_selected != Some(sel) {
                let moving_right = st.last_selected.map(|o| sel >= o).unwrap_or(true);
                // Asymmetric liquid stretch: leading edge races ahead (`540`), trailing edge catches up (`210`)!
                if moving_right {
                    st.right.stiffness = 540.0;
                    st.right.damping_ratio = 0.96;
                    st.left.stiffness = 210.0;
                    st.left.damping_ratio = 0.98;
                } else {
                    st.left.stiffness = 540.0;
                    st.left.damping_ratio = 0.96;
                    st.right.stiffness = 210.0;
                    st.right.damping_ratio = 0.98;
                }
                st.left.set_target(tgt_l);
                st.right.set_target(tgt_r);
                st.alpha.set_target(1.0);
            } else {
                // Slot width resized cleanly (e.g., compact toggle)
                st.left.set_target(tgt_l);
                st.right.set_target(tgt_r);
                st.alpha.set_target(1.0);
            }
            st.last_selected = Some(sel);
        } else {
            st.alpha.set_target(0.0);
        }
        tree.diff_children(std::slice::from_ref(&self.content));
    }

    fn size(&self) -> Size<Length> {
        self.content.as_widget().size()
    }

    fn layout(&mut self, tree: &mut Tree, renderer: &Renderer, limits: &layout::Limits) -> layout::Node {
        let child = self.content.as_widget_mut().layout(&mut tree.children[0], renderer, limits);
        layout::Node::with_children(child.size(), vec![child])
    }

    fn update(
        &mut self,
        tree: &mut Tree,
        event: &Event,
        layout: Layout<'_>,
        cursor: mouse::Cursor,
        renderer: &Renderer,
        clipboard: &mut dyn Clipboard,
        shell: &mut Shell<'_, Message>,
        viewport: &Rectangle,
    ) {
        let st = tree.state.downcast_mut::<LiquidPillState>();
        let moving = st.left.is_active() || st.right.is_active() || st.alpha.is_active();
        if let Event::Window(window::Event::RedrawRequested(now)) = event {
            if moving {
                let dt = st
                    .last_frame
                    .map(|p| now.duration_since(p).as_secs_f32().clamp(0.001, 0.04))
                    .unwrap_or(1.0 / 120.0);
                st.last_frame = Some(*now);
                let a = st.left.step(dt);
                let b = st.right.step(dt);
                let c = st.alpha.step(dt);
                if a || b || c {
                    shell.request_redraw();
                } else {
                    st.last_frame = None;
                }
            } else {
                st.last_frame = None;
            }
        } else if moving {
            shell.request_redraw();
        }

        self.content.as_widget_mut().update(
            &mut tree.children[0],
            event,
            layout.children().next().unwrap(),
            cursor,
            renderer,
            clipboard,
            shell,
            viewport,
        );
    }

    fn mouse_interaction(
        &self,
        tree: &Tree,
        layout: Layout<'_>,
        cursor: mouse::Cursor,
        viewport: &Rectangle,
        renderer: &Renderer,
    ) -> mouse::Interaction {
        self.content.as_widget().mouse_interaction(
            &tree.children[0],
            layout.children().next().unwrap(),
            cursor,
            viewport,
            renderer,
        )
    }

    fn draw(
        &self,
        tree: &Tree,
        renderer: &mut Renderer,
        theme: &Theme,
        style: &renderer::Style,
        layout: Layout<'_>,
        cursor: mouse::Cursor,
        viewport: &Rectangle,
    ) {
        let bounds = layout.bounds();
        let st = tree.state.downcast_ref::<LiquidPillState>();
        let a = st.alpha.value.clamp(0.0, 1.0);
        if a > 0.01 && st.initialized {
            let x0 = st.left.value.min(st.right.value);
            let w = (st.right.value - st.left.value).abs().max(28.0);
            // Subtle liquid squash while stretching across tabs!
            let squash = 1.0 - ((w - self.slot_width).max(0.0) / 240.0).clamp(0.0, 0.12);
            let ph = self.pill_height * squash;
            let py = bounds.y + (bounds.height - ph) * 0.5;
            renderer.fill_quad(
                Quad {
                    bounds: Rectangle { x: bounds.x + x0, y: py, width: w, height: ph },
                    border: Border { radius: self.pill_radius.into(), ..Border::default() },
                    ..Quad::default()
                },
                Background::Color(Color { a: self.pill_color.a * a, ..self.pill_color }),
            );
        }

        self.content.as_widget().draw(
            &tree.children[0],
            renderer,
            theme,
            style,
            layout.children().next().unwrap(),
            cursor,
            viewport,
        );
    }
}

impl<'a, Message: 'a> From<LiquidTabPill<'a, Message>> for Element<'a, Message> {
    fn from(w: LiquidTabPill<'a, Message>) -> Self {
        Element::new(w)
    }
}

// ============================================================================
// 5) MorphShell — Continuous Geometric PlayBar <-> Full Now Playing Expansion!
// ============================================================================

pub struct MorphShell<'a, Message> {
    content: Element<'a, Message>,
    expand_p: f32,
    origin_rect: Rectangle,
    origin_radius: f32,
    bg_color: Color,
}

impl<'a, Message> MorphShell<'a, Message> {
    pub fn new(
        content: impl Into<Element<'a, Message>>,
        expand_p: f32,
        origin_rect: Rectangle,
        origin_radius: f32,
        bg_color: Color,
    ) -> Self {
        Self {
            content: content.into(),
            expand_p: expand_p.clamp(0.0, 1.0),
            origin_rect,
            origin_radius,
            bg_color,
        }
    }

    fn current_rect(&self, bounds: Rectangle) -> Rectangle {
        let p = self.expand_p;
        Rectangle {
            x: self.origin_rect.x + (bounds.x - self.origin_rect.x) * p,
            y: self.origin_rect.y + (bounds.y - self.origin_rect.y) * p,
            width: self.origin_rect.width + (bounds.width - self.origin_rect.width) * p,
            height: self.origin_rect.height + (bounds.height - self.origin_rect.height) * p,
        }
    }
}

impl<'a, Message: 'a> Widget<Message, Theme, Renderer> for MorphShell<'a, Message> {
    fn children(&self) -> Vec<Tree> {
        vec![Tree::new(&self.content)]
    }

    fn diff(&self, tree: &mut Tree) {
        tree.diff_children(std::slice::from_ref(&self.content));
    }

    fn size(&self) -> Size<Length> {
        Size::new(Length::Fill, Length::Fill)
    }

    fn layout(&mut self, tree: &mut Tree, renderer: &Renderer, limits: &layout::Limits) -> layout::Node {
        let child = self.content.as_widget_mut().layout(&mut tree.children[0], renderer, limits);
        layout::Node::with_children(limits.max(), vec![child])
    }

    fn update(
        &mut self,
        tree: &mut Tree,
        event: &Event,
        layout: Layout<'_>,
        cursor: mouse::Cursor,
        renderer: &Renderer,
        clipboard: &mut dyn Clipboard,
        shell: &mut Shell<'_, Message>,
        viewport: &Rectangle,
    ) {
        if self.expand_p < 0.35 {
            return;
        }
        let cur_rect = self.current_rect(layout.bounds());
        self.content.as_widget_mut().update(
            &mut tree.children[0],
            event,
            layout.children().next().unwrap(),
            cursor,
            renderer,
            clipboard,
            shell,
            &cur_rect.intersection(viewport).unwrap_or(cur_rect),
        );
    }

    fn mouse_interaction(
        &self,
        tree: &Tree,
        layout: Layout<'_>,
        cursor: mouse::Cursor,
        viewport: &Rectangle,
        renderer: &Renderer,
    ) -> mouse::Interaction {
        if self.expand_p < 0.35 {
            return mouse::Interaction::None;
        }
        self.content.as_widget().mouse_interaction(
            &tree.children[0],
            layout.children().next().unwrap(),
            cursor,
            viewport,
            renderer,
        )
    }

    fn draw(
        &self,
        tree: &Tree,
        renderer: &mut Renderer,
        theme: &Theme,
        style: &renderer::Style,
        layout: Layout<'_>,
        cursor: mouse::Cursor,
        viewport: &Rectangle,
    ) {
        if self.expand_p <= 0.002 {
            return;
        }
        let bounds = layout.bounds();
        let cur_rect = self.current_rect(bounds);
        let cur_rad = self.origin_radius * (1.0 - self.expand_p);

        // Morphing rounded Material container blooming directly out of PlayBar's dock seat!
        renderer.fill_quad(
            Quad {
                bounds: cur_rect,
                border: Border { radius: cur_rad.into(), ..Border::default() },
                shadow: Shadow {
                    color: Color::from_rgba(0.0, 0.0, 0.0, 0.32 * (1.0 - self.expand_p * 0.5)),
                    offset: Vector::new(0.0, 6.0 * (1.0 - self.expand_p)),
                    blur_radius: 18.0 * (1.0 - self.expand_p * 0.6),
                },
                ..Quad::default()
            },
            Background::Color(self.bg_color),
        );

        let Some(clip) = cur_rect.intersection(viewport) else {
            return;
        };
        let dy = (1.0 - self.expand_p) * 32.0;
        let scale = 0.90 + 0.10 * self.expand_p;
        let cx = cur_rect.x + cur_rect.width * 0.5;
        let cy = cur_rect.y + cur_rect.height * 0.5;
        let xform = Transformation::translate(cx, cy + dy)
            * Transformation::scale(scale)
            * Transformation::translate(-cx, -cy);

        renderer.with_layer(clip, |renderer| {
            renderer.with_transformation(xform, |renderer| {
                self.content.as_widget().draw(
                    &tree.children[0],
                    renderer,
                    theme,
                    style,
                    layout.children().next().unwrap(),
                    cursor,
                    &clip,
                );
            });
        });
    }
}

impl<'a, Message: 'a> From<MorphShell<'a, Message>> for Element<'a, Message> {
    fn from(w: MorphShell<'a, Message>) -> Self {
        Element::new(w)
    }
}

// ============================================================================
// 6) SwipeDeck — Velocity-Tracked Mouse Swipe Gesture (Jacket & PlayBar Skip!)
// ============================================================================

#[derive(Debug, Default)]
struct SwipeState {
    down: bool,
    dragging: bool,
    start_x: f32,
    start_y: f32,
    last_x: f32,
    dx: f32,
    vx: f32,
    last_at: Option<Instant>,
}

pub fn decide_swipe_dir(dx: f32, vx: f32, commit_threshold: f32) -> i32 {
    if dx <= -commit_threshold || vx < -460.0 {
        1
    } else if dx >= commit_threshold || vx > 460.0 {
        -1
    } else {
        0
    }
}

pub struct SwipeDeck<'a, Message> {
    content: Element<'a, Message>,
    external_dx: f32,
    commit_threshold: f32,
    on_drag_state: Option<Box<dyn Fn(bool) -> Message + 'a>>,
    on_commit: Box<dyn Fn(i32) -> Message + 'a>,
    on_tap: Option<Message>,
}

impl<'a, Message> SwipeDeck<'a, Message> {
    pub fn new(
        content: impl Into<Element<'a, Message>>,
        external_dx: f32,
        commit_threshold: f32,
        on_commit: impl Fn(i32) -> Message + 'a,
    ) -> Self {
        Self {
            content: content.into(),
            external_dx,
            commit_threshold,
            on_drag_state: None,
            on_commit: Box::new(on_commit),
            on_tap: None,
        }
    }

    pub fn on_drag_state(mut self, f: impl Fn(bool) -> Message + 'a) -> Self {
        self.on_drag_state = Some(Box::new(f));
        self
    }

    pub fn on_tap(mut self, msg: Message) -> Self {
        self.on_tap = Some(msg);
        self
    }
}

impl<'a, Message: Clone + 'a> Widget<Message, Theme, Renderer> for SwipeDeck<'a, Message> {
    fn tag(&self) -> widget::tree::Tag {
        widget::tree::Tag::of::<SwipeState>()
    }

    fn state(&self) -> widget::tree::State {
        widget::tree::State::new(SwipeState::default())
    }

    fn children(&self) -> Vec<Tree> {
        vec![Tree::new(&self.content)]
    }

    fn diff(&self, tree: &mut Tree) {
        tree.diff_children(std::slice::from_ref(&self.content));
    }

    fn size(&self) -> Size<Length> {
        self.content.as_widget().size()
    }

    fn layout(&mut self, tree: &mut Tree, renderer: &Renderer, limits: &layout::Limits) -> layout::Node {
        let child = self.content.as_widget_mut().layout(&mut tree.children[0], renderer, limits);
        layout::Node::with_children(child.size(), vec![child])
    }

    fn update(
        &mut self,
        tree: &mut Tree,
        event: &Event,
        layout: Layout<'_>,
        cursor: mouse::Cursor,
        renderer: &Renderer,
        clipboard: &mut dyn Clipboard,
        shell: &mut Shell<'_, Message>,
        viewport: &Rectangle,
    ) {
        let bounds = layout.bounds();
        let st = tree.state.downcast_mut::<SwipeState>();
        match event {
            Event::Mouse(mouse::Event::ButtonPressed(mouse::Button::Left)) => {
                if cursor.is_over(bounds) && !shell.is_event_captured() {
                    if let Some(pos) = cursor.position() {
                        st.down = true;
                        st.dragging = false;
                        st.start_x = pos.x;
                        st.start_y = pos.y;
                        st.last_x = pos.x;
                        st.dx = 0.0;
                        st.vx = 0.0;
                        st.last_at = Some(Instant::now());
                        if let Some(cb) = &self.on_drag_state {
                            shell.publish(cb(true));
                        }
                        // Only capture immediately if on_tap owns clicks; otherwise let inner child buttons receive presses!
                        if self.on_tap.is_some() {
                            shell.capture_event();
                            return;
                        }
                    }
                }
            }
            Event::Mouse(mouse::Event::CursorMoved { position }) => {
                if st.down {
                    let raw_dx = position.x - st.start_x;
                    let raw_dy = position.y - st.start_y;
                    if !st.dragging && raw_dx.abs() > 8.0 && raw_dx.abs() >= raw_dy.abs() * 1.15 {
                        st.dragging = true;
                    }
                    if st.dragging {
                        let now = Instant::now();
                        let dt = st
                            .last_at
                            .map(|p| now.duration_since(p).as_secs_f32().clamp(0.002, 0.05))
                            .unwrap_or(0.016);
                        let step_x = position.x - st.last_x;
                        st.vx = st.vx * 0.4 + (step_x / dt).clamp(-3500.0, 3500.0) * 0.6;
                        st.dx = raw_dx * 0.88;
                        st.last_x = position.x;
                        st.last_at = Some(now);
                        shell.capture_event();
                        shell.request_redraw();
                        return;
                    }
                }
            }
            Event::Mouse(mouse::Event::ButtonReleased(mouse::Button::Left)) => {
                if st.down {
                    let was_drag = st.dragging;
                    let dx = st.dx;
                    let vx = st.vx;
                    st.down = false;
                    st.dragging = false;
                    st.dx = 0.0;
                    st.vx = 0.0;
                    if let Some(cb) = &self.on_drag_state {
                        shell.publish(cb(false));
                    }
                    if was_drag {
                        // Reset any child pressed state cleanly without firing clicks
                        self.content.as_widget_mut().update(
                            &mut tree.children[0],
                            event,
                            layout.children().next().unwrap(),
                            mouse::Cursor::Unavailable,
                            renderer,
                            clipboard,
                            shell,
                            viewport,
                        );
                        let dir = decide_swipe_dir(dx, vx, self.commit_threshold);
                        if dir != 0 {
                            shell.publish((self.on_commit)(dir));
                        }
                        shell.capture_event();
                        shell.request_redraw();
                        return;
                    } else if let Some(tap) = &self.on_tap {
                        shell.publish(tap.clone());
                        shell.capture_event();
                        return;
                    }
                }
            }
            _ => {}
        }

        self.content.as_widget_mut().update(
            &mut tree.children[0],
            event,
            layout.children().next().unwrap(),
            cursor,
            renderer,
            clipboard,
            shell,
            viewport,
        );
    }

    fn mouse_interaction(
        &self,
        tree: &Tree,
        layout: Layout<'_>,
        cursor: mouse::Cursor,
        viewport: &Rectangle,
        renderer: &Renderer,
    ) -> mouse::Interaction {
        let st = tree.state.downcast_ref::<SwipeState>();
        if st.dragging {
            return mouse::Interaction::Grabbing;
        }
        if cursor.is_over(layout.bounds()) {
            return mouse::Interaction::Grab;
        }
        self.content.as_widget().mouse_interaction(
            &tree.children[0],
            layout.children().next().unwrap(),
            cursor,
            viewport,
            renderer,
        )
    }

    fn draw(
        &self,
        tree: &Tree,
        renderer: &mut Renderer,
        theme: &Theme,
        style: &renderer::Style,
        layout: Layout<'_>,
        cursor: mouse::Cursor,
        viewport: &Rectangle,
    ) {
        let st = tree.state.downcast_ref::<SwipeState>();
        let total_dx = st.dx + self.external_dx;
        let bounds = layout.bounds();
        let drag_scale = if st.dragging {
            (1.0 - (st.dx.abs() / bounds.width.max(200.0)) * 0.08).clamp(0.88, 1.0)
        } else {
            1.0
        };
        let cx = bounds.x + bounds.width * 0.5;
        let cy = bounds.y + bounds.height * 0.5;
        let xform = Transformation::translate(cx + total_dx, cy)
            * Transformation::scale(drag_scale)
            * Transformation::translate(-cx, -cy);
        renderer.with_transformation(xform, |renderer| {
            self.content.as_widget().draw(
                &tree.children[0],
                renderer,
                theme,
                style,
                layout.children().next().unwrap(),
                cursor,
                viewport,
            );
        });
    }
}

impl<'a, Message: Clone + 'a> From<SwipeDeck<'a, Message>> for Element<'a, Message> {
    fn from(w: SwipeDeck<'a, Message>) -> Self {
        Element::new(w)
    }
}
