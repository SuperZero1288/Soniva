using System;
using System.Diagnostics;
using System.IO;
using System.Runtime.InteropServices;
using System.Threading;

// Persistent Win32 HWND guardian & native window-animator for Soniva Desktop (ported from D:\MverseXR):
//  1) Creates and holds a live hidden 0x0 STATIC WS_POPUP owner HWND attached via GWLP_HWNDPARENT (-8)
//     when wmManaged == false, plus MverseXR's exact compute_wm_exempt_styles bitmask:
//     all Windows tiling WMs (GlazeWM / komorebi / FancyZones) skip owned non-thickframe popups 100%,
//     while WS_EX_APPWINDOW (with WS_EX_TOOLWINDOW cleared) keeps Soniva's Taskbar & Alt+Tab icon visible!
//  2) Periodically re-locks GWL_STYLE / GWL_EXSTYLE / GWLP_HWNDPARENT if AWT mutates styles during setBounds.
//  3) Executes smooth 60-120fps native Win32 DWM/Layered Minimize, Restore, Maximize/Unmaximize, and Close animations.
internal static class SonivaWinWm {
    private const int GWL_STYLE = -16;
    private const int GWL_EXSTYLE = -20;
    private const int GWLP_HWNDPARENT = -8;
    private const uint GW_OWNER = 4;

    private const int WS_CAPTION = 0x00C00000;
    private const int WS_BORDER = 0x00800000;
    private const int WS_DLGFRAME = 0x00400000;
    private const int WS_THICKFRAME = 0x00040000;
    private const int WS_MAXIMIZEBOX = 0x00010000;
    private const int WS_MINIMIZEBOX = 0x00020000;
    private const int WS_SYSMENU = 0x00080000;
    private const int WS_CLIPCHILDREN = 0x02000000;
    private const int WS_CLIPSIBLINGS = 0x04000000;
    private const int WS_POPUP = unchecked((int)0x80000000);

    private const int WS_EX_DLGMODALFRAME = 0x00000001;
    private const int WS_EX_TOOLWINDOW = 0x00000080;
    private const int WS_EX_WINDOWEDGE = 0x00000100;
    private const int WS_EX_CLIENTEDGE = 0x00000200;
    private const int WS_EX_APPWINDOW = 0x00040000;
    private const int WS_EX_LAYERED = 0x00080000;

    private const uint LWA_ALPHA = 0x00000002;

    private const int SW_MINIMIZE = 6;
    private const int SW_RESTORE = 9;
    private const int SPI_GETWORKAREA = 0x0030;

    private const uint SWP_NOSIZE = 0x0001;
    private const uint SWP_NOMOVE = 0x0002;
    private const uint SWP_NOZORDER = 0x0004;
    private const uint SWP_NOACTIVATE = 0x0010;
    private const uint SWP_FRAMECHANGED = 0x0020;

    private const int DWMWA_USE_IMMERSIVE_DARK_MODE = 20;
    private const int DWMWA_WINDOW_CORNER_PREFERENCE = 33;
    private const int DWMWA_BORDER_COLOR = 34;
    private const int DWMWCP_DONOTROUND = 1;
    private const int DWMWCP_ROUND = 2;
    private const int DWMWA_COLOR_NONE = unchecked((int)0xFFFFFFFE);

    [StructLayout(LayoutKind.Sequential)]
    private struct RECT { public int Left, Top, Right, Bottom; }

    [DllImport("user32.dll")] private static extern bool IsWindow(IntPtr hWnd);
    [DllImport("user32.dll")] private static extern bool IsZoomed(IntPtr hWnd);
    [DllImport("user32.dll")] private static extern bool IsIconic(IntPtr hWnd);
    [DllImport("user32.dll")] private static extern bool ShowWindow(IntPtr hWnd, int nCmdShow);
    [DllImport("user32.dll")] private static extern bool GetWindowRect(IntPtr hWnd, out RECT lpRect);
    [DllImport("user32.dll")] private static extern IntPtr GetWindow(IntPtr hWnd, uint uCmd);
    [DllImport("user32.dll", SetLastError = true)] private static extern int GetWindowLong(IntPtr hWnd, int nIndex);
    [DllImport("user32.dll", SetLastError = true)] private static extern int SetWindowLong(IntPtr hWnd, int nIndex, int dwNewLong);
    [DllImport("user32.dll", EntryPoint = "SetWindowLongPtrW", SetLastError = true)]
    private static extern IntPtr SetWindowLongPtr(IntPtr hWnd, int nIndex, IntPtr dwNewLong);
    [DllImport("user32.dll", CharSet = CharSet.Unicode, SetLastError = true)]
    private static extern IntPtr CreateWindowExW(
        int dwExStyle, string lpClassName, string lpWindowName, int dwStyle,
        int x, int y, int nWidth, int nHeight,
        IntPtr hWndParent, IntPtr hMenu, IntPtr hInstance, IntPtr lpParam);
    [DllImport("user32.dll")] private static extern bool DestroyWindow(IntPtr hWnd);
    [DllImport("kernel32.dll", CharSet = CharSet.Unicode)] private static extern IntPtr GetModuleHandleW(string lpModuleName);
    [DllImport("user32.dll", SetLastError = true)]
    private static extern bool SetWindowPos(IntPtr hWnd, IntPtr hWndInsertAfter, int X, int Y, int cx, int cy, uint uFlags);
    [DllImport("user32.dll", SetLastError = true)]
    private static extern bool SetLayeredWindowAttributes(IntPtr hwnd, uint crKey, byte bAlpha, uint dwFlags);
    [DllImport("user32.dll")] private static extern bool SystemParametersInfo(int uiAction, int uiParam, out RECT pvParam, int fWinIni);
    [DllImport("user32.dll")] private static extern uint GetDpiForWindow(IntPtr hwnd);
    [DllImport("user32.dll")] private static extern bool SetProcessDPIAware();
    [DllImport("dwmapi.dll")] private static extern int DwmSetWindowAttribute(IntPtr hwnd, int attr, ref int attrValue, int attrSize);

    private static readonly object StateLock = new object();
    private static volatile bool ManagedMode = false;
    private static volatile bool CustomMaximized = false;
    private static volatile bool Animating = false;
    private static IntPtr TargetHwnd = IntPtr.Zero;
    private static IntPtr OwnerHwnd = IntPtr.Zero;
    private static int TargetLogW = 1360;
    private static int TargetLogH = 840;
    private static RECT PreMinimizeRect;
    private static bool HasPreMinimizeRect = false;

    private static float SteepOut(float t) {
        float x = Math.Max(0f, Math.Min(1f, t));
        float inv = 1f - x;
        return 1f - inv * inv * inv * inv;
    }

    private static int ComputeExemptStyle(int style) {
        int clear = WS_CAPTION | WS_THICKFRAME | WS_MAXIMIZEBOX | WS_BORDER | WS_DLGFRAME;
        int add = WS_POPUP | WS_MINIMIZEBOX | WS_SYSMENU | WS_CLIPCHILDREN | WS_CLIPSIBLINGS;
        return (style & ~clear) | add;
    }

    private static int ComputeManagedStyle(int style) {
        int clear = WS_CAPTION;
        int add = WS_POPUP | WS_THICKFRAME | WS_MAXIMIZEBOX | WS_MINIMIZEBOX | WS_SYSMENU | WS_CLIPCHILDREN | WS_CLIPSIBLINGS;
        return (style & ~clear) | add;
    }

    private static int ComputeExStyle(int ex, bool keepLayered) {
        int clear = WS_EX_TOOLWINDOW | WS_EX_WINDOWEDGE | WS_EX_CLIENTEDGE | WS_EX_DLGMODALFRAME;
        if (!keepLayered) clear |= WS_EX_LAYERED;
        return (ex & ~clear) | WS_EX_APPWINDOW;
    }

    private static void EnsureOwnerWindow() {
        if (OwnerHwnd != IntPtr.Zero && IsWindow(OwnerHwnd)) return;
        OwnerHwnd = CreateWindowExW(
            WS_EX_TOOLWINDOW,
            "STATIC",
            "",
            WS_POPUP,
            0, 0, 0, 0,
            IntPtr.Zero,
            IntPtr.Zero,
            GetModuleHandleW(null),
            IntPtr.Zero
        );
    }

    private static void ApplyStylesAndDwm(bool recenter) {
        IntPtr hwnd = TargetHwnd;
        if (hwnd == IntPtr.Zero || !IsWindow(hwnd) || Animating) return;

        bool changed = false;
        if (!ManagedMode) {
            EnsureOwnerWindow();
            IntPtr curOwner = GetWindow(hwnd, GW_OWNER);
            if (OwnerHwnd != IntPtr.Zero && curOwner != OwnerHwnd) {
                SetWindowLongPtr(hwnd, GWLP_HWNDPARENT, OwnerHwnd);
                changed = true;
            }
        } else {
            IntPtr curOwner = GetWindow(hwnd, GW_OWNER);
            if (curOwner != IntPtr.Zero) {
                SetWindowLongPtr(hwnd, GWLP_HWNDPARENT, IntPtr.Zero);
                changed = true;
            }
        }

        int ex = GetWindowLong(hwnd, GWL_EXSTYLE);
        int nextEx = ComputeExStyle(ex, false);
        if (nextEx != ex) {
            SetWindowLong(hwnd, GWL_EXSTYLE, nextEx);
            changed = true;
        }

        int style = GetWindowLong(hwnd, GWL_STYLE);
        int nextStyle = ManagedMode ? ComputeManagedStyle(style) : ComputeExemptStyle(style);
        if (nextStyle != style) {
            SetWindowLong(hwnd, GWL_STYLE, nextStyle);
            changed = true;
        }

        try {
            int dark = 1;
            DwmSetWindowAttribute(hwnd, DWMWA_USE_IMMERSIVE_DARK_MODE, ref dark, sizeof(int));
            int corner = CustomMaximized ? DWMWCP_DONOTROUND : DWMWCP_ROUND;
            DwmSetWindowAttribute(hwnd, DWMWA_WINDOW_CORNER_PREFERENCE, ref corner, sizeof(int));
            int border = DWMWA_COLOR_NONE;
            DwmSetWindowAttribute(hwnd, DWMWA_BORDER_COLOR, ref border, sizeof(int));
        } catch { }

        if (!ManagedMode && !CustomMaximized && (recenter || IsZoomed(hwnd))) {
            if (IsZoomed(hwnd)) ShowWindow(hwnd, SW_RESTORE);
            double scale = 1.0;
            try {
                uint dpi = GetDpiForWindow(hwnd);
                if (dpi >= 72) scale = dpi / 96.0;
            } catch { }
            int pw = Math.Max(640, (int)Math.Round(TargetLogW * scale));
            int ph = Math.Max(520, (int)Math.Round(TargetLogH * scale));
            RECT wa;
            if (SystemParametersInfo(SPI_GETWORKAREA, 0, out wa, 0)) {
                int waw = Math.Max(pw, wa.Right - wa.Left);
                int wah = Math.Max(ph, wa.Bottom - wa.Top);
                int cx = wa.Left + (waw - pw) / 2;
                int cy = wa.Top + (wah - ph) / 2;
                SetWindowPos(hwnd, IntPtr.Zero, cx, cy, pw, ph, SWP_NOZORDER | SWP_NOACTIVATE | SWP_FRAMECHANGED);
            } else {
                SetWindowPos(hwnd, IntPtr.Zero, 0, 0, pw, ph, SWP_NOMOVE | SWP_NOZORDER | SWP_NOACTIVATE | SWP_FRAMECHANGED);
            }
        } else if (changed) {
            SetWindowPos(hwnd, IntPtr.Zero, 0, 0, 0, 0, SWP_NOMOVE | SWP_NOSIZE | SWP_NOZORDER | SWP_NOACTIVATE | SWP_FRAMECHANGED);
        }
    }

    private static void SetLayeredAlpha(IntPtr hwnd, byte alpha) {
        int ex = GetWindowLong(hwnd, GWL_EXSTYLE);
        if ((ex & WS_EX_LAYERED) == 0) {
            SetWindowLong(hwnd, GWL_EXSTYLE, ex | WS_EX_LAYERED);
        }
        SetLayeredWindowAttributes(hwnd, 0, alpha, LWA_ALPHA);
    }

    private static void ClearLayered(IntPtr hwnd) {
        int ex = GetWindowLong(hwnd, GWL_EXSTYLE);
        if ((ex & WS_EX_LAYERED) != 0) {
            SetWindowLong(hwnd, GWL_EXSTYLE, ex & ~WS_EX_LAYERED);
            SetWindowPos(hwnd, IntPtr.Zero, 0, 0, 0, 0, SWP_NOMOVE | SWP_NOSIZE | SWP_NOZORDER | SWP_NOACTIVATE | SWP_FRAMECHANGED);
        }
    }

    private static void AnimateMinimize() {
        IntPtr hwnd = TargetHwnd;
        if (hwnd == IntPtr.Zero || !IsWindow(hwnd) || IsIconic(hwnd)) return;
        RECT start;
        if (!GetWindowRect(hwnd, out start)) return;
        PreMinimizeRect = start;
        HasPreMinimizeRect = true;
        Animating = true;
        try {
            int sw = start.Right - start.Left;
            int sh = start.Bottom - start.Top;
            int endW = (int)Math.Round(sw * 0.92);
            int endH = (int)Math.Round(sh * 0.92);
            int endX = start.Left + (sw - endW) / 2;
            int endY = start.Top + (sh - endH) / 2 + 28;
            Stopwatch clock = Stopwatch.StartNew();
            const double durMs = 130.0;
            while (true) {
                float t = (float)(clock.Elapsed.TotalMilliseconds / durMs);
                if (t >= 1f) break;
                float e = SteepOut(t);
                int cx = (int)Math.Round(start.Left + (endX - start.Left) * e);
                int cy = (int)Math.Round(start.Top + (endY - start.Top) * e);
                int cw = (int)Math.Round(sw + (endW - sw) * e);
                int ch = (int)Math.Round(sh + (endH - sh) * e);
                byte alpha = (byte)Math.Max(0, Math.Min(255, (int)Math.Round(255f * (1f - e))));
                SetLayeredAlpha(hwnd, alpha);
                SetWindowPos(hwnd, IntPtr.Zero, cx, cy, cw, ch, SWP_NOZORDER | SWP_NOACTIVATE);
                Thread.Sleep(7);
            }
            ShowWindow(hwnd, SW_MINIMIZE);
            // Restore original non-shrunk bounds while minimized so taskbar restore lands cleanly
            SetWindowPos(hwnd, IntPtr.Zero, start.Left, start.Top, sw, sh, SWP_NOZORDER | SWP_NOACTIVATE);
            ClearLayered(hwnd);
        } finally {
            Animating = false;
        }
    }

    private static void AnimateRestoreFromMinimized() {
        IntPtr hwnd = TargetHwnd;
        if (hwnd == IntPtr.Zero || !IsWindow(hwnd) || !HasPreMinimizeRect) return;
        RECT dst = PreMinimizeRect;
        int dw = dst.Right - dst.Left;
        int dh = dst.Bottom - dst.Top;
        if (dw <= 100 || dh <= 100) return;
        Animating = true;
        try {
            int startW = (int)Math.Round(dw * 0.94);
            int startH = (int)Math.Round(dh * 0.94);
            int startX = dst.Left + (dw - startW) / 2;
            int startY = dst.Top + (dh - startH) / 2 + 18;
            Stopwatch clock = Stopwatch.StartNew();
            const double durMs = 135.0;
            while (true) {
                float t = (float)(clock.Elapsed.TotalMilliseconds / durMs);
                if (t >= 1f) break;
                float e = SteepOut(t);
                int cx = (int)Math.Round(startX + (dst.Left - startX) * e);
                int cy = (int)Math.Round(startY + (dst.Top - startY) * e);
                int cw = (int)Math.Round(startW + (dw - startW) * e);
                int ch = (int)Math.Round(startH + (dh - startH) * e);
                byte alpha = (byte)Math.Max(0, Math.Min(255, (int)Math.Round(255f * e)));
                SetLayeredAlpha(hwnd, alpha);
                SetWindowPos(hwnd, IntPtr.Zero, cx, cy, cw, ch, SWP_NOZORDER | SWP_NOACTIVATE);
                Thread.Sleep(7);
            }
            SetWindowPos(hwnd, IntPtr.Zero, dst.Left, dst.Top, dw, dh, SWP_NOZORDER | SWP_NOACTIVATE);
            ClearLayered(hwnd);
        } finally {
            Animating = false;
        }
    }

    private static void AnimateClose() {
        IntPtr hwnd = TargetHwnd;
        if (hwnd == IntPtr.Zero || !IsWindow(hwnd)) return;
        RECT start;
        if (!GetWindowRect(hwnd, out start)) return;
        Animating = true;
        try {
            int sw = start.Right - start.Left;
            int sh = start.Bottom - start.Top;
            int endW = (int)Math.Round(sw * 0.945);
            int endH = (int)Math.Round(sh * 0.945);
            int endX = start.Left + (sw - endW) / 2;
            int endY = start.Top + (sh - endH) / 2 + 8;
            Stopwatch clock = Stopwatch.StartNew();
            const double durMs = 120.0;
            while (true) {
                float t = (float)(clock.Elapsed.TotalMilliseconds / durMs);
                if (t >= 1f) break;
                float e = SteepOut(t);
                int cx = (int)Math.Round(start.Left + (endX - start.Left) * e);
                int cy = (int)Math.Round(start.Top + (endY - start.Top) * e);
                int cw = (int)Math.Round(sw + (endW - sw) * e);
                int ch = (int)Math.Round(sh + (endH - sh) * e);
                byte alpha = (byte)Math.Max(0, Math.Min(255, (int)Math.Round(255f * (1f - e))));
                SetLayeredAlpha(hwnd, alpha);
                SetWindowPos(hwnd, IntPtr.Zero, cx, cy, cw, ch, SWP_NOZORDER | SWP_NOACTIVATE);
                Thread.Sleep(7);
            }
            SetLayeredAlpha(hwnd, 0);
        } finally {
            Animating = false;
        }
    }

    private static void AnimateBounds(int dstX, int dstY, int dstW, int dstH, bool maximized) {
        IntPtr hwnd = TargetHwnd;
        if (hwnd == IntPtr.Zero || !IsWindow(hwnd)) return;
        RECT start;
        if (!GetWindowRect(hwnd, out start)) return;
        CustomMaximized = maximized;
        Animating = true;
        try {
            try {
                int corner = maximized ? DWMWCP_DONOTROUND : DWMWCP_ROUND;
                DwmSetWindowAttribute(hwnd, DWMWA_WINDOW_CORNER_PREFERENCE, ref corner, sizeof(int));
            } catch { }
            int sx = start.Left, sy = start.Top;
            int sw = start.Right - start.Left;
            int sh = start.Bottom - start.Top;
            Stopwatch clock = Stopwatch.StartNew();
            const double durMs = 145.0;
            while (true) {
                float t = (float)(clock.Elapsed.TotalMilliseconds / durMs);
                if (t >= 1f) break;
                float e = SteepOut(t);
                int cx = (int)Math.Round(sx + (dstX - sx) * e);
                int cy = (int)Math.Round(sy + (dstY - sy) * e);
                int cw = Math.Max(320, (int)Math.Round(sw + (dstW - sw) * e));
                int ch = Math.Max(320, (int)Math.Round(sh + (dstH - sh) * e));
                SetWindowPos(hwnd, IntPtr.Zero, cx, cy, cw, ch, SWP_NOZORDER | SWP_NOACTIVATE);
                Thread.Sleep(7);
            }
            SetWindowPos(hwnd, IntPtr.Zero, dstX, dstY, dstW, dstH, SWP_NOZORDER | SWP_NOACTIVATE | SWP_FRAMECHANGED);
        } finally {
            Animating = false;
        }
    }

    public static int Main(string[] args) {
        try { SetProcessDPIAware(); } catch { }
        if (args.Length < 2) return 2;

        // Daemon mode: soniva-win-wm.exe --daemon <parentPid> <hwnd> <managed:0|1> <logW> <logH>
        if (args[0] == "--daemon") {
            if (args.Length < 4) return 2;
            int parentPid;
            long rawHwnd;
            if (!int.TryParse(args[1], out parentPid) || !long.TryParse(args[2], out rawHwnd) || rawHwnd == 0) return 2;
            TargetHwnd = new IntPtr(rawHwnd);
            if (!IsWindow(TargetHwnd)) return 1;
            ManagedMode = args[3] == "1";
            if (args.Length >= 6) {
                int.TryParse(args[4], out TargetLogW);
                int.TryParse(args[5], out TargetLogH);
            }

            Process parentProc = null;
            try { parentProc = Process.GetProcessById(parentPid); } catch { return 0; }

            lock (StateLock) {
                ApplyStylesAndDwm(recenter: !ManagedMode);
            }

            // Stdin command processor thread
            Thread cmdThread = new Thread(() => {
                try {
                    string line;
                    while ((line = Console.ReadLine()) != null) {
                        string[] parts = line.Trim().Split(' ');
                        if (parts.Length == 0) continue;
                        string cmd = parts[0].ToUpperInvariant();
                        lock (StateLock) {
                            if (cmd == "MODE" && parts.Length >= 4) {
                                ManagedMode = parts[1] == "1";
                                CustomMaximized = parts[2] == "1";
                                bool rec = parts[3] == "1";
                                if (parts.Length >= 6) {
                                    int.TryParse(parts[4], out TargetLogW);
                                    int.TryParse(parts[5], out TargetLogH);
                                }
                                ApplyStylesAndDwm(rec);
                            } else if (cmd == "MINIMIZE") {
                                AnimateMinimize();
                            } else if (cmd == "BOUNDS" && parts.Length >= 6) {
                                int bx, by, bw, bh;
                                if (int.TryParse(parts[1], out bx) && int.TryParse(parts[2], out by) &&
                                    int.TryParse(parts[3], out bw) && int.TryParse(parts[4], out bh)) {
                                    AnimateBounds(bx, by, bw, bh, parts[5] == "1");
                                }
                            } else if (cmd == "CLOSE") {
                                AnimateClose();
                                Console.WriteLine("CLOSED");
                                Console.Out.Flush();
                                return;
                            } else if (cmd == "QUIT") {
                                return;
                            }
                        }
                    }
                } catch { }
            });
            cmdThread.IsBackground = true;
            cmdThread.Start();

            bool wasIconic = IsIconic(TargetHwnd);
            while (true) {
                Thread.Sleep(120);
                if (!IsWindow(TargetHwnd)) break;
                try { if (parentProc.HasExited) break; } catch { break; }

                lock (StateLock) {
                    bool iconic = IsIconic(TargetHwnd);
                    if (wasIconic && !iconic) {
                        wasIconic = false;
                        AnimateRestoreFromMinimized();
                    } else {
                        wasIconic = iconic;
                    }
                    if (!iconic && !Animating) {
                        ApplyStylesAndDwm(recenter: false);
                    }
                }
            }

            if (OwnerHwnd != IntPtr.Zero && IsWindow(OwnerHwnd)) {
                try { DestroyWindow(OwnerHwnd); } catch { }
            }
            return 0;
        }

        // Legacy one-shot fallback
        long oneShotHwnd;
        if (!long.TryParse(args[0], out oneShotHwnd) || oneShotHwnd == 0) return 2;
        TargetHwnd = new IntPtr(oneShotHwnd);
        if (!IsWindow(TargetHwnd)) return 1;
        ManagedMode = args[1] == "1" || string.Equals(args[1], "true", StringComparison.OrdinalIgnoreCase);
        if (args.Length >= 4) {
            int.TryParse(args[2], out TargetLogW);
            int.TryParse(args[3], out TargetLogH);
        }
        CustomMaximized = args.Length >= 5 && args[4] == "1";
        bool recenterOneShot = args.Length >= 6 && args[5] == "1";
        ApplyStylesAndDwm(recenterOneShot);
        return 0;
    }
}
