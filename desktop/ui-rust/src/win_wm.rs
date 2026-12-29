//! Platform window helpers:
//! - Windows:
//!   * Launch hidden (`visible: false`), attach in-process hidden `STATIC` owner + WM-exempt styles +
//!     DWM Win11 rounded corners + `WndProc` subclass BEFORE first `ShowWindow(SW_SHOW)` so tiling
//!     window managers (GlazeWM / Komorebi / Workspacer / PowerToys) never grab or fullscreen Soniva!
//!   * Taskbar-safe Minimize: temporarily clears `GWLP_HWNDPARENT` right before `SW_MINIMIZE` so
//!     Windows keeps Soniva visible in the Taskbar & Alt-Tab (never disappears into owned-popup limbo!),
//!     then re-attaches the hidden owner on `WM_SIZE` (`SIZE_RESTORED`) so it stays WM-exempt.
//!   * `WM_NCHITTEST` border resize without `WS_THICKFRAME`, `WM_STYLECHANGING` lock, `WM_GETMINMAXINFO`
//!     work-area bounds, and custom work-area Maximize/Restore.
//! - Linux (Arch + Hyprland + NVIDIA): Native Wayland `application_id = "app.soniva.desktop"`,
//!   lets Hyprland own tiling & rounding without fighting the compositor.
//! - macOS: Native frameless window handling.

/// Pure bitmask helper mirroring DesktopWinWmStyleMath (unit-tested on all platforms).
pub const WS_CAPTION: u32 = 0x00C0_0000;
pub const WS_BORDER: u32 = 0x0080_0000;
pub const WS_DLGFRAME: u32 = 0x0040_0000;
pub const WS_THICKFRAME: u32 = 0x0004_0000;
pub const WS_MAXIMIZEBOX: u32 = 0x0001_0000;
pub const WS_MINIMIZEBOX: u32 = 0x0002_0000;
pub const WS_SYSMENU: u32 = 0x0008_0000;
pub const WS_CLIPCHILDREN: u32 = 0x0200_0000;
pub const WS_CLIPSIBLINGS: u32 = 0x0400_0000;
pub const WS_POPUP: u32 = 0x8000_0000;

pub const WS_EX_DLGMODALFRAME: u32 = 0x0000_0001;
pub const WS_EX_TOOLWINDOW: u32 = 0x0000_0080;
pub const WS_EX_WINDOWEDGE: u32 = 0x0000_0100;
pub const WS_EX_CLIENTEDGE: u32 = 0x0000_0200;
pub const WS_EX_APPWINDOW: u32 = 0x0004_0000;

pub fn compute_wm_exempt_styles(style: u32, ex_style: u32) -> (u32, u32) {
    let clear_style = WS_CAPTION | WS_THICKFRAME | WS_MAXIMIZEBOX | WS_BORDER | WS_DLGFRAME;
    let add_style = WS_POPUP | WS_MINIMIZEBOX | WS_SYSMENU | WS_CLIPCHILDREN | WS_CLIPSIBLINGS;
    let clear_ex = WS_EX_TOOLWINDOW | WS_EX_WINDOWEDGE | WS_EX_CLIENTEDGE | WS_EX_DLGMODALFRAME;
    ((style & !clear_style) | add_style, (ex_style & !clear_ex) | WS_EX_APPWINDOW)
}

#[allow(dead_code)]
pub fn is_hyprland() -> bool {
    std::env::var_os("HYPRLAND_INSTANCE_SIGNATURE").is_some()
}

#[allow(dead_code)]
pub fn is_wayland() -> bool {
    std::env::var_os("WAYLAND_DISPLAY").is_some()
}

#[cfg(target_os = "windows")]
mod win_impl {
    use super::*;
    use std::ffi::c_void;
    use std::sync::Mutex;
    use std::sync::atomic::{AtomicBool, AtomicIsize, Ordering};

    type HWND = isize;
    type HMONITOR = isize;
    type BOOL = i32;
    type UINT = u32;
    type DWORD = u32;
    #[allow(non_camel_case_types)]
    type LONG_PTR = isize;
    #[allow(non_camel_case_types)]
    type WPARAM = usize;
    #[allow(non_camel_case_types)]
    type LPARAM = isize;
    #[allow(non_camel_case_types)]
    type LRESULT = isize;

    const GWL_STYLE: i32 = -16;
    const GWL_EXSTYLE: i32 = -20;
    const GWLP_WNDPROC: i32 = -4;
    const GWLP_HWNDPARENT: i32 = -8;

    const SW_HIDE: i32 = 0;
    const SW_SHOW: i32 = 5;
    const SW_MINIMIZE: i32 = 6;
    const SW_RESTORE: i32 = 9;

    const SWP_NOSIZE: UINT = 0x0001;
    const SWP_NOMOVE: UINT = 0x0002;
    const SWP_NOZORDER: UINT = 0x0004;
    const SWP_NOACTIVATE: UINT = 0x0010;
    const SWP_FRAMECHANGED: UINT = 0x0020;

    const WM_SIZE: UINT = 0x0005;
    const WM_ACTIVATE: UINT = 0x0006;
    const WM_GETMINMAXINFO: UINT = 0x0024;
    const WM_STYLECHANGING: UINT = 0x007C;
    const WM_NCHITTEST: UINT = 0x0084;
    const WM_SYSCOMMAND: UINT = 0x0112;

    const SIZE_RESTORED: usize = 0;
    const SIZE_MINIMIZED: usize = 1;
    const SC_MINIMIZE: usize = 0xF020;
    const SC_MAXIMIZE: usize = 0xF030;

    const HTLEFT: LRESULT = 10;
    const HTRIGHT: LRESULT = 11;
    const HTTOP: LRESULT = 12;
    const HTTOPLEFT: LRESULT = 13;
    const HTTOPRIGHT: LRESULT = 14;
    const HTBOTTOM: LRESULT = 15;
    const HTBOTTOMLEFT: LRESULT = 16;
    const HTBOTTOMRIGHT: LRESULT = 17;

    const MONITOR_DEFAULTTONEAREST: DWORD = 2;
    const SPI_GETWORKAREA: UINT = 0x0030;

    const DWMWA_USE_IMMERSIVE_DARK_MODE: DWORD = 20;
    const DWMWA_WINDOW_CORNER_PREFERENCE: DWORD = 33;
    const DWMWA_BORDER_COLOR: DWORD = 34;
    const DWMWCP_DONOTROUND: u32 = 1;
    const DWMWCP_ROUND: u32 = 2;
    const DWMWA_COLOR_NONE: u32 = 0xFFFF_FFFE;

    #[repr(C)]
    #[derive(Clone, Copy, Default)]
    struct POINT {
        x: i32,
        y: i32,
    }

    #[repr(C)]
    #[derive(Clone, Copy, Default)]
    struct RECT {
        left: i32,
        top: i32,
        right: i32,
        bottom: i32,
    }

    #[repr(C)]
    struct MINMAXINFO {
        pt_reserved: POINT,
        pt_max_size: POINT,
        pt_max_position: POINT,
        pt_min_track_size: POINT,
        pt_max_track_size: POINT,
    }

    #[repr(C)]
    struct STYLESTRUCT {
        style_old: u32,
        style_new: u32,
    }

    #[repr(C)]
    struct MONITORINFO {
        cb_size: DWORD,
        rc_monitor: RECT,
        rc_work: RECT,
        dw_flags: DWORD,
    }

    #[link(name = "user32")]
    unsafe extern "system" {
        fn GetWindowLongPtrW(hwnd: HWND, index: i32) -> LONG_PTR;
        fn SetWindowLongPtrW(hwnd: HWND, index: i32, new_long: LONG_PTR) -> LONG_PTR;
        fn CallWindowProcW(prev: LONG_PTR, hwnd: HWND, msg: UINT, wp: WPARAM, lp: LPARAM) -> LRESULT;
        fn DefWindowProcW(hwnd: HWND, msg: UINT, wp: WPARAM, lp: LPARAM) -> LRESULT;
        fn SetWindowPos(
            hwnd: HWND,
            insert_after: HWND,
            x: i32,
            y: i32,
            cx: i32,
            cy: i32,
            flags: UINT,
        ) -> BOOL;
        fn ShowWindow(hwnd: HWND, cmd: i32) -> BOOL;
        fn SetForegroundWindow(hwnd: HWND) -> BOOL;
        fn IsIconic(hwnd: HWND) -> BOOL;
        fn IsZoomed(hwnd: HWND) -> BOOL;
        fn GetWindowRect(hwnd: HWND, rect: *mut RECT) -> BOOL;
        fn GetDpiForWindow(hwnd: HWND) -> UINT;
        fn MonitorFromWindow(hwnd: HWND, flags: DWORD) -> HMONITOR;
        fn GetMonitorInfoW(hmon: HMONITOR, lpmi: *mut MONITORINFO) -> BOOL;
        fn SystemParametersInfoW(action: UINT, param: UINT, pv_param: *mut c_void, win_ini: UINT) -> BOOL;
        fn CreateWindowExW(
            ex_style: DWORD,
            class_name: *const u16,
            window_name: *const u16,
            style: DWORD,
            x: i32,
            y: i32,
            width: i32,
            height: i32,
            parent: HWND,
            menu: isize,
            instance: isize,
            param: *const c_void,
        ) -> HWND;
    }

    #[link(name = "kernel32")]
    unsafe extern "system" {
        fn GetModuleHandleW(module_name: *const u16) -> isize;
    }

    #[link(name = "dwmapi")]
    unsafe extern "system" {
        fn DwmSetWindowAttribute(
            hwnd: HWND,
            attribute: DWORD,
            pv_attribute: *const c_void,
            cb_attribute: DWORD,
        ) -> i32;
    }

    static OWNER_HWND: AtomicIsize = AtomicIsize::new(0);
    static MAIN_HWND: AtomicIsize = AtomicIsize::new(0);
    static ORIG_WNDPROC: AtomicIsize = AtomicIsize::new(0);
    static WM_MANAGED: AtomicBool = AtomicBool::new(false);
    static CUSTOM_MAXIMIZED: AtomicBool = AtomicBool::new(false);
    static DETACHED_FOR_MINIMIZE: AtomicBool = AtomicBool::new(false);
    static SHOWN_ONCE: AtomicBool = AtomicBool::new(false);
    static SAVED_RESTORE_RECT: Mutex<Option<RECT>> = Mutex::new(None);

    fn get_or_create_owner_hwnd() -> HWND {
        let cur = OWNER_HWND.load(Ordering::Relaxed);
        if cur != 0 {
            return cur;
        }
        let cls: Vec<u16> = "STATIC\0".encode_utf16().collect();
        let title: Vec<u16> = "__SonivaWmOwner\0".encode_utf16().collect();
        let h = unsafe {
            let hinst = GetModuleHandleW(std::ptr::null());
            CreateWindowExW(
                WS_EX_TOOLWINDOW,
                cls.as_ptr(),
                title.as_ptr(),
                WS_POPUP,
                0,
                0,
                0,
                0,
                0,
                0,
                hinst,
                std::ptr::null(),
            )
        };
        if h != 0 {
            OWNER_HWND.store(h, Ordering::Relaxed);
        }
        h
    }

    unsafe fn apply_dwm(hwnd: HWND, rounded: bool) {
        let dark: u32 = 1;
        let pref: u32 = if rounded { DWMWCP_ROUND } else { DWMWCP_DONOTROUND };
        let no_border: u32 = DWMWA_COLOR_NONE;
        unsafe {
            let _ = DwmSetWindowAttribute(
                hwnd,
                DWMWA_USE_IMMERSIVE_DARK_MODE,
                (&dark as *const u32) as *const c_void,
                4,
            );
            let _ = DwmSetWindowAttribute(
                hwnd,
                DWMWA_WINDOW_CORNER_PREFERENCE,
                (&pref as *const u32) as *const c_void,
                4,
            );
            let _ = DwmSetWindowAttribute(
                hwnd,
                DWMWA_BORDER_COLOR,
                (&no_border as *const u32) as *const c_void,
                4,
            );
        }
    }

    unsafe fn monitor_work_area(hwnd: HWND) -> RECT {
        let mut mi = MONITORINFO {
            cb_size: std::mem::size_of::<MONITORINFO>() as DWORD,
            rc_monitor: RECT::default(),
            rc_work: RECT::default(),
            dw_flags: 0,
        };
        let hmon = unsafe { MonitorFromWindow(hwnd, MONITOR_DEFAULTTONEAREST) };
        if hmon != 0 && unsafe { GetMonitorInfoW(hmon, &mut mi) } != 0 {
            return mi.rc_work;
        }
        let mut wa = RECT::default();
        if unsafe { SystemParametersInfoW(SPI_GETWORKAREA, 0, (&mut wa as *mut RECT) as *mut c_void, 0) } != 0 {
            return wa;
        }
        RECT { left: 0, top: 0, right: 1920, bottom: 1040 }
    }

    unsafe fn dpi_scale(hwnd: HWND) -> f32 {
        let d = unsafe { GetDpiForWindow(hwnd) };
        if d >= 72 { d as f32 / 96.0 } else { 1.0 }
    }

    unsafe extern "system" fn soniva_wnd_proc(
        hwnd: HWND,
        msg: UINT,
        wp: WPARAM,
        lp: LPARAM,
    ) -> LRESULT {
        let managed = WM_MANAGED.load(Ordering::Relaxed);
        let custom_max = CUSTOM_MAXIMIZED.load(Ordering::Relaxed);

        match msg {
            WM_STYLECHANGING if !managed => {
                let which = wp as i32;
                if lp != 0 && (which == GWL_STYLE || which == GWL_EXSTYLE) {
                    let ss = unsafe { &mut *(lp as *mut STYLESTRUCT) };
                    if which == GWL_STYLE {
                        let (locked, _) = compute_wm_exempt_styles(ss.style_new, 0);
                        ss.style_new = locked;
                    } else {
                        let (_, locked_ex) = compute_wm_exempt_styles(0, ss.style_new);
                        ss.style_new = locked_ex;
                    }
                }
            }
            WM_GETMINMAXINFO if lp != 0 => {
                let scale = unsafe { dpi_scale(hwnd) };
                let wa = unsafe { monitor_work_area(hwnd) };
                let mmi = unsafe { &mut *(lp as *mut MINMAXINFO) };
                mmi.pt_min_track_size.x = (460.0 * scale).round() as i32;
                mmi.pt_min_track_size.y = (560.0 * scale).round() as i32;
                mmi.pt_max_position.x = wa.left;
                mmi.pt_max_position.y = wa.top;
                mmi.pt_max_size.x = (wa.right - wa.left).max(640);
                mmi.pt_max_size.y = (wa.bottom - wa.top).max(520);
                return 0;
            }
            WM_NCHITTEST if !managed && !custom_max => {
                let x = (lp as i32) as i16 as i32;
                let y = ((lp >> 16) as i32) as i16 as i32;
                let mut r = RECT::default();
                if unsafe { GetWindowRect(hwnd, &mut r) } != 0 {
                    let scale = unsafe { dpi_scale(hwnd) };
                    let b = (7.0 * scale).round().max(6.0) as i32;
                    let corner = (13.0 * scale).round().max(11.0) as i32;
                    let btn_guard = (132.0 * scale).round() as i32;

                    let on_l = x >= r.left && x < r.left + b;
                    let on_r = x <= r.right && x > r.right - b;
                    let on_t = y >= r.top && y < r.top + b;
                    let on_b = y <= r.bottom && y > r.bottom - b;

                    if x < r.left + corner && y < r.top + corner {
                        return HTTOPLEFT;
                    }
                    if x < r.left + corner && y > r.bottom - corner {
                        return HTBOTTOMLEFT;
                    }
                    if x > r.right - corner && y > r.bottom - corner {
                        return HTBOTTOMRIGHT;
                    }
                    if on_r && on_t {
                        return HTTOPRIGHT;
                    }
                    if on_l {
                        return HTLEFT;
                    }
                    if on_r {
                        return HTRIGHT;
                    }
                    if on_b {
                        return HTBOTTOM;
                    }
                    if on_t && x < r.right - btn_guard {
                        return HTTOP;
                    }
                }
            }
            WM_SYSCOMMAND if !managed => {
                let cmd = wp & 0xFFF0;
                if cmd == SC_MINIMIZE {
                    // Detach hidden owner right before OS minimize so Taskbar button stays intact!
                    DETACHED_FOR_MINIMIZE.store(true, Ordering::SeqCst);
                    unsafe {
                        SetWindowLongPtrW(hwnd, GWLP_HWNDPARENT, 0);
                    }
                } else if cmd == SC_MAXIMIZE {
                    // Block unsolicited tiling-WM maximize commands cleanly
                    return 0;
                }
            }
            WM_SIZE => {
                if !managed && wp == SIZE_RESTORED && DETACHED_FOR_MINIMIZE.swap(false, Ordering::SeqCst) {
                    let owner = get_or_create_owner_hwnd();
                    if owner != 0 {
                        unsafe {
                            SetWindowLongPtrW(hwnd, GWLP_HWNDPARENT, owner);
                            let cur_st = GetWindowLongPtrW(hwnd, GWL_STYLE) as u32;
                            let cur_ex = GetWindowLongPtrW(hwnd, GWL_EXSTYLE) as u32;
                            let (nst, nex) = compute_wm_exempt_styles(cur_st, cur_ex);
                            SetWindowLongPtrW(hwnd, GWL_STYLE, nst as LONG_PTR);
                            SetWindowLongPtrW(hwnd, GWL_EXSTYLE, nex as LONG_PTR);
                            apply_dwm(hwnd, !CUSTOM_MAXIMIZED.load(Ordering::Relaxed));
                            let _ = SetWindowPos(
                                hwnd,
                                0,
                                0,
                                0,
                                0,
                                0,
                                SWP_NOMOVE | SWP_NOSIZE | SWP_NOZORDER | SWP_NOACTIVATE | SWP_FRAMECHANGED,
                            );
                        }
                    }
                } else if wp == SIZE_MINIMIZED && !managed {
                    // Ensure owner stays detached while minimized
                    DETACHED_FOR_MINIMIZE.store(true, Ordering::SeqCst);
                }
            }
            WM_ACTIVATE if !managed && (wp & 0xFFFF) != 0 => {
                if unsafe { IsIconic(hwnd) } == 0 && DETACHED_FOR_MINIMIZE.swap(false, Ordering::SeqCst) {
                    let owner = get_or_create_owner_hwnd();
                    if owner != 0 {
                        unsafe {
                            SetWindowLongPtrW(hwnd, GWLP_HWNDPARENT, owner);
                        }
                    }
                }
            }
            _ => {}
        }

        let prev = ORIG_WNDPROC.load(Ordering::Relaxed);
        if prev != 0 {
            unsafe { CallWindowProcW(prev, hwnd, msg, wp, lp) }
        } else {
            unsafe { DefWindowProcW(hwnd, msg, wp, lp) }
        }
    }

    unsafe fn install_subclass(hwnd: HWND) {
        if MAIN_HWND.load(Ordering::Relaxed) == hwnd && ORIG_WNDPROC.load(Ordering::Relaxed) != 0 {
            return;
        }
        MAIN_HWND.store(hwnd, Ordering::Relaxed);
        let prev = unsafe { SetWindowLongPtrW(hwnd, GWLP_WNDPROC, soniva_wnd_proc as *const () as LONG_PTR) };
        if prev != 0 && prev != soniva_wnd_proc as *const () as LONG_PTR {
            ORIG_WNDPROC.store(prev, Ordering::Relaxed);
        }
    }

    pub fn init_and_show(raw_hwnd: u64, wm_managed: bool, log_w: i32, log_h: i32) {
        if raw_hwnd == 0 {
            return;
        }
        let hwnd = raw_hwnd as HWND;
        WM_MANAGED.store(wm_managed, Ordering::SeqCst);
        unsafe {
            install_subclass(hwnd);
            let cur_style = GetWindowLongPtrW(hwnd, GWL_STYLE) as u32;
            let cur_ex = GetWindowLongPtrW(hwnd, GWL_EXSTYLE) as u32;
            if !wm_managed {
                let owner = get_or_create_owner_hwnd();
                if owner != 0 {
                    SetWindowLongPtrW(hwnd, GWLP_HWNDPARENT, owner);
                }
                let (next_st, next_ex) = compute_wm_exempt_styles(cur_style, cur_ex);
                SetWindowLongPtrW(hwnd, GWL_STYLE, next_st as LONG_PTR);
                SetWindowLongPtrW(hwnd, GWL_EXSTYLE, next_ex as LONG_PTR);
            } else {
                SetWindowLongPtrW(hwnd, GWLP_HWNDPARENT, 0);
                let next_st = (cur_style & !WS_CAPTION) | WS_THICKFRAME | WS_MINIMIZEBOX | WS_MAXIMIZEBOX | WS_SYSMENU;
                let next_ex = (cur_ex & !WS_EX_TOOLWINDOW) | WS_EX_APPWINDOW;
                SetWindowLongPtrW(hwnd, GWL_STYLE, next_st as LONG_PTR);
                SetWindowLongPtrW(hwnd, GWL_EXSTYLE, next_ex as LONG_PTR);
            }
            apply_dwm(hwnd, true);

            if !SHOWN_ONCE.swap(true, Ordering::SeqCst) {
                let scale = dpi_scale(hwnd);
                let wa = monitor_work_area(hwnd);
                let pw = ((log_w as f32) * scale).round().clamp(640.0, (wa.right - wa.left) as f32) as i32;
                let ph = ((log_h as f32) * scale).round().clamp(540.0, (wa.bottom - wa.top) as f32) as i32;
                let cx = wa.left + ((wa.right - wa.left - pw).max(0)) / 2;
                let cy = wa.top + ((wa.bottom - wa.top - ph).max(0)) / 2;
                let _ = SetWindowPos(hwnd, 0, cx, cy, pw, ph, SWP_NOZORDER | SWP_FRAMECHANGED);
                let _ = ShowWindow(hwnd, SW_SHOW);
                let _ = SetForegroundWindow(hwnd);
            } else {
                let _ = SetWindowPos(
                    hwnd,
                    0,
                    0,
                    0,
                    0,
                    0,
                    SWP_NOMOVE | SWP_NOSIZE | SWP_NOZORDER | SWP_NOACTIVATE | SWP_FRAMECHANGED,
                );
            }
        }
    }

    pub fn apply(raw_hwnd: u64, wm_managed: bool, maximized: bool) {
        if raw_hwnd == 0 {
            return;
        }
        let hwnd = raw_hwnd as HWND;
        let prev_managed = WM_MANAGED.swap(wm_managed, Ordering::SeqCst);
        CUSTOM_MAXIMIZED.store(maximized, Ordering::SeqCst);
        unsafe {
            install_subclass(hwnd);
            // When switching WM mode live on an already-shown window, briefly hide/re-show so Shell & WMs re-evaluate owner & WS_EX_APPWINDOW cleanly!
            let mode_changed = SHOWN_ONCE.load(Ordering::Relaxed) && prev_managed != wm_managed;
            if mode_changed {
                let _ = ShowWindow(hwnd, SW_HIDE);
            }
            let cur_style = GetWindowLongPtrW(hwnd, GWL_STYLE) as u32;
            let cur_ex = GetWindowLongPtrW(hwnd, GWL_EXSTYLE) as u32;
            if !wm_managed {
                if IsZoomed(hwnd) != 0 {
                    let _ = ShowWindow(hwnd, SW_RESTORE);
                }
                let owner = get_or_create_owner_hwnd();
                if owner != 0 && !DETACHED_FOR_MINIMIZE.load(Ordering::Relaxed) {
                    SetWindowLongPtrW(hwnd, GWLP_HWNDPARENT, owner);
                }
                let (next_st, next_ex) = compute_wm_exempt_styles(cur_style, cur_ex);
                SetWindowLongPtrW(hwnd, GWL_STYLE, next_st as LONG_PTR);
                SetWindowLongPtrW(hwnd, GWL_EXSTYLE, next_ex as LONG_PTR);
            } else {
                SetWindowLongPtrW(hwnd, GWLP_HWNDPARENT, 0);
                let next_st = (cur_style & !WS_CAPTION) | WS_THICKFRAME | WS_MINIMIZEBOX | WS_MAXIMIZEBOX | WS_SYSMENU;
                let next_ex = (cur_ex & !WS_EX_TOOLWINDOW) | WS_EX_APPWINDOW;
                SetWindowLongPtrW(hwnd, GWL_STYLE, next_st as LONG_PTR);
                SetWindowLongPtrW(hwnd, GWL_EXSTYLE, next_ex as LONG_PTR);
            }
            apply_dwm(hwnd, !maximized);
            let _ = SetWindowPos(
                hwnd,
                0,
                0,
                0,
                0,
                0,
                SWP_NOMOVE | SWP_NOSIZE | SWP_NOZORDER | SWP_NOACTIVATE | SWP_FRAMECHANGED,
            );
            if mode_changed {
                let _ = ShowWindow(hwnd, SW_SHOW);
                let _ = SetForegroundWindow(hwnd);
            }
        }
    }

    pub fn minimize(raw_hwnd: u64) {
        if raw_hwnd == 0 {
            return;
        }
        let hwnd = raw_hwnd as HWND;
        DETACHED_FOR_MINIMIZE.store(true, Ordering::SeqCst);
        unsafe {
            // Detach hidden owner before minimizing so Windows keeps the Taskbar icon & Alt-Tab entry!
            SetWindowLongPtrW(hwnd, GWLP_HWNDPARENT, 0);
            let cur_ex = GetWindowLongPtrW(hwnd, GWL_EXSTYLE) as u32;
            let next_ex = (cur_ex & !WS_EX_TOOLWINDOW) | WS_EX_APPWINDOW;
            SetWindowLongPtrW(hwnd, GWL_EXSTYLE, next_ex as LONG_PTR);
            let _ = ShowWindow(hwnd, SW_MINIMIZE);
        }
    }

    /// Custom work-area maximize/restore when WM-exempt (never triggers tiling WM or overlaps Taskbar).
    pub fn toggle_maximize(raw_hwnd: u64, want_maximized: bool) {
        if raw_hwnd == 0 {
            return;
        }
        let hwnd = raw_hwnd as HWND;
        CUSTOM_MAXIMIZED.store(want_maximized, Ordering::SeqCst);
        unsafe {
            if want_maximized {
                let mut r = RECT::default();
                if GetWindowRect(hwnd, &mut r) != 0 {
                    *SAVED_RESTORE_RECT.lock().unwrap() = Some(r);
                }
                let wa = monitor_work_area(hwnd);
                apply_dwm(hwnd, false);
                let _ = SetWindowPos(
                    hwnd,
                    0,
                    wa.left,
                    wa.top,
                    (wa.right - wa.left).max(640),
                    (wa.bottom - wa.top).max(520),
                    SWP_NOZORDER | SWP_FRAMECHANGED,
                );
            } else {
                apply_dwm(hwnd, true);
                let saved = SAVED_RESTORE_RECT.lock().unwrap().take();
                if let Some(r) = saved {
                    let _ = SetWindowPos(
                        hwnd,
                        0,
                        r.left,
                        r.top,
                        (r.right - r.left).max(640),
                        (r.bottom - r.top).max(520),
                        SWP_NOZORDER | SWP_FRAMECHANGED,
                    );
                } else {
                    let scale = dpi_scale(hwnd);
                    let wa = monitor_work_area(hwnd);
                    let pw = (1360.0 * scale).round() as i32;
                    let ph = (840.0 * scale).round() as i32;
                    let cx = wa.left + ((wa.right - wa.left - pw).max(0)) / 2;
                    let cy = wa.top + ((wa.bottom - wa.top - ph).max(0)) / 2;
                    let _ = SetWindowPos(hwnd, 0, cx, cy, pw, ph, SWP_NOZORDER | SWP_FRAMECHANGED);
                }
            }
        }
    }
}

pub fn init_and_show_window(raw_id: u64, wm_managed: bool, log_w: i32, log_h: i32) {
    #[cfg(target_os = "windows")]
    win_impl::init_and_show(raw_id, wm_managed, log_w, log_h);

    #[cfg(not(target_os = "windows"))]
    {
        let _ = (raw_id, wm_managed, log_w, log_h);
    }
}

pub fn apply_window_wm_mode(raw_id: u64, wm_managed: bool, maximized: bool) {
    #[cfg(target_os = "windows")]
    win_impl::apply(raw_id, wm_managed, maximized);

    #[cfg(not(target_os = "windows"))]
    {
        let _ = (raw_id, wm_managed, maximized);
    }
}

pub fn minimize_window(raw_id: u64) -> bool {
    #[cfg(target_os = "windows")]
    {
        if raw_id != 0 {
            win_impl::minimize(raw_id);
            return true;
        }
        false
    }
    #[cfg(not(target_os = "windows"))]
    {
        let _ = raw_id;
        false
    }
}

pub fn toggle_custom_maximize(raw_id: u64, wm_managed: bool, want_maximized: bool) -> bool {
    #[cfg(target_os = "windows")]
    {
        if raw_id != 0 && !wm_managed {
            win_impl::toggle_maximize(raw_id, want_maximized);
            return true;
        }
        false
    }
    #[cfg(not(target_os = "windows"))]
    {
        let _ = (raw_id, wm_managed, want_maximized);
        false
    }
}
