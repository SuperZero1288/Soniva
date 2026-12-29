using System;
using System.Runtime.InteropServices;

// Fast one-shot (~5ms) Win32 HWND configurator for Soniva Desktop (ported from D:\MverseXR):
//  - Attaches an IN-PROCESS hidden AWT owner HWND (found by unique title & verified to share the
//    exact same Win32 thread/process as TargetHwnd!) via GWLP_HWNDPARENT when wmManaged == false.
//  - Because the owner HWND lives on Soniva's own AWT-Windows message-pump thread, Minimize/Restore/
//    Alt+Tab/Focus NEVER hit Win32 cross-process AttachThreadInput/SendMessage deadlocks!
//  - Never enables WS_EX_LAYERED on Skiko's Direct3D 12 flip-model swapchain (prevents D3D stalls).
//  - Sets MverseXR's exact WM-exemption bitmasks + Win11 hardware DWM rounded corners & borderless frame.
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

    private const int SW_RESTORE = 9;
    private const int SPI_GETWORKAREA = 0x0030;

    private const uint SWP_NOSIZE = 0x0001;
    private const uint SWP_NOMOVE = 0x0002;
    private const uint SWP_NOZORDER = 0x0004;
    private const uint SWP_NOACTIVATE = 0x0010;
    private const uint SWP_FRAMECHANGED = 0x0020;
    private const uint SWP_ASYNCWINDOWPOS = 0x4000;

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
    [DllImport("user32.dll")] private static extern bool ShowWindowAsync(IntPtr hWnd, int nCmdShow);
    [DllImport("user32.dll")] private static extern IntPtr GetWindow(IntPtr hWnd, uint uCmd);
    [DllImport("user32.dll", CharSet = CharSet.Unicode)] private static extern IntPtr FindWindowW(string lpClassName, string lpWindowName);
    [DllImport("user32.dll")] private static extern uint GetWindowThreadProcessId(IntPtr hWnd, out uint lpdwProcessId);
    [DllImport("user32.dll", SetLastError = true)] private static extern int GetWindowLong(IntPtr hWnd, int nIndex);
    [DllImport("user32.dll", SetLastError = true)] private static extern int SetWindowLong(IntPtr hWnd, int nIndex, int dwNewLong);
    [DllImport("user32.dll", EntryPoint = "SetWindowLongPtrW", SetLastError = true)]
    private static extern IntPtr SetWindowLongPtr(IntPtr hWnd, int nIndex, IntPtr dwNewLong);
    [DllImport("user32.dll", SetLastError = true)]
    private static extern bool SetWindowPos(IntPtr hWnd, IntPtr hWndInsertAfter, int X, int Y, int cx, int cy, uint uFlags);
    [DllImport("user32.dll")] private static extern bool SystemParametersInfo(int uiAction, int uiParam, out RECT pvParam, int fWinIni);
    [DllImport("user32.dll")] private static extern uint GetDpiForWindow(IntPtr hwnd);
    [DllImport("user32.dll")] private static extern bool SetProcessDPIAware();
    [DllImport("dwmapi.dll")] private static extern int DwmSetWindowAttribute(IntPtr hwnd, int attr, ref int attrValue, int attrSize);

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

    private static int ComputeExStyle(int ex) {
        int clear = WS_EX_TOOLWINDOW | WS_EX_WINDOWEDGE | WS_EX_CLIENTEDGE | WS_EX_DLGMODALFRAME;
        return (ex & ~clear) | WS_EX_APPWINDOW;
    }

    // Usage: soniva-win-wm.exe <hwnd> <managed:0|1> <logW> <logH> <maximized:0|1> <recenter:0|1> [ownerTitle]
    public static int Main(string[] args) {
        try { SetProcessDPIAware(); } catch { }
        if (args.Length < 2) return 2;

        long rawHwnd;
        if (!long.TryParse(args[0], out rawHwnd) || rawHwnd == 0) return 2;
        IntPtr hwnd = new IntPtr(rawHwnd);
        if (!IsWindow(hwnd)) return 1;

        bool managed = args[1] == "1" || string.Equals(args[1], "true", StringComparison.OrdinalIgnoreCase);
        int logW = 1360, logH = 840;
        if (args.Length >= 4) {
            int.TryParse(args[2], out logW);
            int.TryParse(args[3], out logH);
        }
        bool customMaximized = args.Length >= 5 && args[4] == "1";
        bool recenter = args.Length >= 6 && args[5] == "1";
        string ownerTitle = args.Length >= 7 ? args[6] : "";

        bool changed = false;

        // Attach ONLY an in-process owner HWND sharing the exact same Win32 thread (zero deadlock on Minimize!)
        if (!managed && !string.IsNullOrEmpty(ownerTitle)) {
            IntPtr owner = FindWindowW(null, ownerTitle);
            if (owner != IntPtr.Zero && owner != hwnd && IsWindow(owner)) {
                uint targetPid, ownerPid;
                uint targetTid = GetWindowThreadProcessId(hwnd, out targetPid);
                uint ownerTid = GetWindowThreadProcessId(owner, out ownerPid);
                if (targetPid == ownerPid && targetTid == ownerTid) {
                    IntPtr curOwner = GetWindow(hwnd, GW_OWNER);
                    if (curOwner != owner) {
                        SetWindowLongPtr(hwnd, GWLP_HWNDPARENT, owner);
                        changed = true;
                    }
                }
            }
        } else if (managed) {
            IntPtr curOwner = GetWindow(hwnd, GW_OWNER);
            if (curOwner != IntPtr.Zero) {
                SetWindowLongPtr(hwnd, GWLP_HWNDPARENT, IntPtr.Zero);
                changed = true;
            }
        }

        int ex = GetWindowLong(hwnd, GWL_EXSTYLE);
        int nextEx = ComputeExStyle(ex);
        if (nextEx != ex) {
            SetWindowLong(hwnd, GWL_EXSTYLE, nextEx);
            changed = true;
        }

        int style = GetWindowLong(hwnd, GWL_STYLE);
        int nextStyle = managed ? ComputeManagedStyle(style) : ComputeExemptStyle(style);
        if (nextStyle != style) {
            SetWindowLong(hwnd, GWL_STYLE, nextStyle);
            changed = true;
        }

        try {
            int dark = 1;
            DwmSetWindowAttribute(hwnd, DWMWA_USE_IMMERSIVE_DARK_MODE, ref dark, sizeof(int));
            int corner = customMaximized ? DWMWCP_DONOTROUND : DWMWCP_ROUND;
            DwmSetWindowAttribute(hwnd, DWMWA_WINDOW_CORNER_PREFERENCE, ref corner, sizeof(int));
            int border = DWMWA_COLOR_NONE;
            DwmSetWindowAttribute(hwnd, DWMWA_BORDER_COLOR, ref border, sizeof(int));
        } catch { }

        if (!managed && !customMaximized && (recenter || IsZoomed(hwnd))) {
            if (IsZoomed(hwnd)) ShowWindowAsync(hwnd, SW_RESTORE);
            double scale = 1.0;
            try {
                uint dpi = GetDpiForWindow(hwnd);
                if (dpi >= 72) scale = dpi / 96.0;
            } catch { }
            int pw = Math.Max(640, (int)Math.Round(logW * scale));
            int ph = Math.Max(520, (int)Math.Round(logH * scale));
            RECT wa;
            if (SystemParametersInfo(SPI_GETWORKAREA, 0, out wa, 0)) {
                int waw = Math.Max(pw, wa.Right - wa.Left);
                int wah = Math.Max(ph, wa.Bottom - wa.Top);
                int cx = wa.Left + (waw - pw) / 2;
                int cy = wa.Top + (wah - ph) / 2;
                SetWindowPos(hwnd, IntPtr.Zero, cx, cy, pw, ph, SWP_NOZORDER | SWP_NOACTIVATE | SWP_FRAMECHANGED | SWP_ASYNCWINDOWPOS);
            } else {
                SetWindowPos(hwnd, IntPtr.Zero, 0, 0, 0, 0, SWP_NOMOVE | SWP_NOSIZE | SWP_NOZORDER | SWP_NOACTIVATE | SWP_FRAMECHANGED | SWP_ASYNCWINDOWPOS);
            }
        } else if (changed) {
            SetWindowPos(hwnd, IntPtr.Zero, 0, 0, 0, 0, SWP_NOMOVE | SWP_NOSIZE | SWP_NOZORDER | SWP_NOACTIVATE | SWP_FRAMECHANGED | SWP_ASYNCWINDOWPOS);
        }

        return 0;
    }
}
