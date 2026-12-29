//! Platform window helpers:
//! - Windows: In-process Win32 tiling-WM exemption (D:\MverseXR pattern — zero helper exe, zero minimize deadlock!)
//!   plus native smooth rounded corners (DWMWA_WINDOW_CORNER_PREFERENCE).
//! - Linux (Arch + Hyprland + NVIDIA): Cleanly lets Hyprland/Wayland compositor own tiling & rounding via
//!   `application_id = "app.soniva.desktop"` without fighting the compositor.
//! - macOS: Clean native frameless window handling.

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
    use std::sync::atomic::{AtomicIsize, Ordering};

    type HWND = isize;
    type BOOL = i32;
    type UINT = u32;
    type DWORD = u32;
    #[allow(non_camel_case_types)]
    type LONG_PTR = isize;

    const GWL_STYLE: i32 = -16;
    const GWL_EXSTYLE: i32 = -20;
    const GWLP_HWNDPARENT: i32 = -8;
    const SWP_NOSIZE: UINT = 0x0001;
    const SWP_NOMOVE: UINT = 0x0002;
    const SWP_NOZORDER: UINT = 0x0004;
    const SWP_NOACTIVATE: UINT = 0x0010;
    const SWP_FRAMECHANGED: UINT = 0x0020;
    const DWMWA_WINDOW_CORNER_PREFERENCE: DWORD = 33;
    const DWMWCP_ROUND: u32 = 2;
    const DWMWCP_DONOTROUND: u32 = 1;

    #[link(name = "user32")]
    unsafe extern "system" {
        fn GetWindowLongPtrW(hwnd: HWND, index: i32) -> LONG_PTR;
        fn SetWindowLongPtrW(hwnd: HWND, index: i32, new_long: LONG_PTR) -> LONG_PTR;
        fn SetWindowPos(
            hwnd: HWND,
            insert_after: HWND,
            x: i32,
            y: i32,
            cx: i32,
            cy: i32,
            flags: UINT,
        ) -> BOOL;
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

    fn get_or_create_owner_hwnd() -> HWND {
        let cur = OWNER_HWND.load(Ordering::Relaxed);
        if cur != 0 {
            return cur;
        }
        // Static class "STATIC" lives on our own UI thread -> zero cross-process deadlock on Minimize!
        let cls: Vec<u16> = "STATIC\0".encode_utf16().collect();
        let title: Vec<u16> = "__SonivaWmOwner\0".encode_utf16().collect();
        let h = unsafe {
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
                0,
                std::ptr::null(),
            )
        };
        if h != 0 {
            OWNER_HWND.store(h, Ordering::Relaxed);
        }
        h
    }

    pub fn apply(raw_hwnd: u64, wm_managed: bool, maximized: bool) {
        if raw_hwnd == 0 {
            return;
        }
        let hwnd = raw_hwnd as HWND;
        unsafe {
            let cur_style = GetWindowLongPtrW(hwnd, GWL_STYLE) as u32;
            let cur_ex = GetWindowLongPtrW(hwnd, GWL_EXSTYLE) as u32;
            if !wm_managed {
                let (next_st, next_ex) = compute_wm_exempt_styles(cur_style, cur_ex);
                SetWindowLongPtrW(hwnd, GWL_STYLE, next_st as LONG_PTR);
                SetWindowLongPtrW(hwnd, GWL_EXSTYLE, next_ex as LONG_PTR);
                let owner = get_or_create_owner_hwnd();
                if owner != 0 {
                    SetWindowLongPtrW(hwnd, GWLP_HWNDPARENT, owner);
                }
            } else {
                SetWindowLongPtrW(hwnd, GWLP_HWNDPARENT, 0);
                let next_st = (cur_style & !WS_CAPTION) | WS_THICKFRAME | WS_MINIMIZEBOX | WS_MAXIMIZEBOX | WS_SYSMENU;
                SetWindowLongPtrW(hwnd, GWL_STYLE, next_st as LONG_PTR);
            }
            let pref: u32 = if maximized { DWMWCP_DONOTROUND } else { DWMWCP_ROUND };
            let _ = DwmSetWindowAttribute(
                hwnd,
                DWMWA_WINDOW_CORNER_PREFERENCE,
                (&pref as *const u32) as *const c_void,
                std::mem::size_of::<u32>() as DWORD,
            );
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

pub fn apply_window_wm_mode(raw_id: u64, wm_managed: bool, maximized: bool) {
    #[cfg(target_os = "windows")]
    win_impl::apply(raw_id, wm_managed, maximized);

    #[cfg(not(target_os = "windows"))]
    {
        let _ = (raw_id, wm_managed, maximized);
    }
}
