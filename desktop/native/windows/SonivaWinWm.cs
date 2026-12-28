using System;
using System.Runtime.InteropServices;

// Fast Win32 HWND configurator for Soniva Desktop:
//  1) ALWAYS clears WS_EX_TOOLWINDOW and sets WS_EX_APPWINDOW so Soniva ALWAYS appears on the Windows Taskbar & Alt+Tab!
//  2) When wmManaged == false (default), removes WS_THICKFRAME & WS_MAXIMIZEBOX from GWL_STYLE so tiling WMs
//     (GlazeWM / Komorebi / FancyZones) treat Soniva as floating/non-tileable without hiding its taskbar button!
//     (Compose provides smooth 8-edge custom mouse resize handles even without WS_THICKFRAME.)
//  3) Applies native Windows 11 hardware DWM rounded corners (DWMWCP_ROUND) + dark frame so Compose Window can run
//     with transparent=false on a true Direct3D 12 flip swapchain (zero WS_EX_LAYERED CPU readback stutter!).
internal static class SonivaWinWm {
    private const int GWL_STYLE = -16;
    private const int GWL_EXSTYLE = -20;

    private const int WS_CAPTION = 0x00C00000;
    private const int WS_THICKFRAME = 0x00040000;
    private const int WS_MAXIMIZEBOX = 0x00010000;
    private const int WS_MINIMIZEBOX = 0x00020000;
    private const int WS_SYSMENU = 0x00080000;
    private const int WS_POPUP = unchecked((int)0x80000000);

    private const int WS_EX_DLGMODALFRAME = 0x00000001;
    private const int WS_EX_TOOLWINDOW = 0x00000080;
    private const int WS_EX_APPWINDOW = 0x00040000;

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
    [DllImport("user32.dll")] private static extern bool ShowWindow(IntPtr hWnd, int nCmdShow);
    [DllImport("user32.dll", SetLastError = true)] private static extern int GetWindowLong(IntPtr hWnd, int nIndex);
    [DllImport("user32.dll", SetLastError = true)] private static extern int SetWindowLong(IntPtr hWnd, int nIndex, int dwNewLong);
    [DllImport("user32.dll", SetLastError = true)] private static extern bool SetWindowPos(IntPtr hWnd, IntPtr hWndInsertAfter, int X, int Y, int cx, int cy, uint uFlags);
    [DllImport("user32.dll")] private static extern bool SystemParametersInfo(int uiAction, int uiParam, out RECT pvParam, int fWinIni);
    [DllImport("user32.dll")] private static extern uint GetDpiForWindow(IntPtr hwnd);
    [DllImport("user32.dll")] private static extern bool SetProcessDPIAware();
    [DllImport("dwmapi.dll")] private static extern int DwmSetWindowAttribute(IntPtr hwnd, int attr, ref int attrValue, int attrSize);

    public static int Main(string[] args) {
        // Usage: soniva-win-wm.exe <hwndDecimal> <managed:0|1> [logicalW] [logicalH] [maximized:0|1] [recenter:0|1]
        if (args.Length < 2) return 2;
        try { SetProcessDPIAware(); } catch { }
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
        bool maximized = args.Length >= 5 && args[4] == "1";
        bool recenter = args.Length >= 6 && args[5] == "1";

        // 1) ALWAYS ensure WS_EX_APPWINDOW is set and WS_EX_TOOLWINDOW is CLEARED so the Windows Taskbar button is visible!
        int ex = GetWindowLong(hwnd, GWL_EXSTYLE);
        int nextEx = (ex & ~(WS_EX_TOOLWINDOW | WS_EX_DLGMODALFRAME)) | WS_EX_APPWINDOW;
        if (nextEx != ex) {
            SetWindowLong(hwnd, GWL_EXSTYLE, nextEx);
        }

        // 2) Toggle tiling-WM eligibility via WS_THICKFRAME / WS_MAXIMIZEBOX without losing taskbar icon!
        int style = GetWindowLong(hwnd, GWL_STYLE);
        int nextStyle = managed
            ? ((style & ~WS_CAPTION) | WS_POPUP | WS_THICKFRAME | WS_MAXIMIZEBOX | WS_MINIMIZEBOX | WS_SYSMENU)
            : ((style & ~(WS_CAPTION | WS_THICKFRAME | WS_MAXIMIZEBOX)) | WS_POPUP | WS_MINIMIZEBOX | WS_SYSMENU);
        if (nextStyle != style) {
            SetWindowLong(hwnd, GWL_STYLE, nextStyle);
        }

        // 3) Apply hardware DWM rounded corners (Win11+) & dark window attribute so transparent=false renders smoothly!
        try {
            int dark = 1;
            DwmSetWindowAttribute(hwnd, DWMWA_USE_IMMERSIVE_DARK_MODE, ref dark, sizeof(int));
            int corner = maximized ? DWMWCP_DONOTROUND : DWMWCP_ROUND;
            DwmSetWindowAttribute(hwnd, DWMWA_WINDOW_CORNER_PREFERENCE, ref corner, sizeof(int));
            int border = maximized ? DWMWA_COLOR_NONE : 0x002A2A2E; // COLORREF 0x00BBGGRR
            DwmSetWindowAttribute(hwnd, DWMWA_BORDER_COLOR, ref border, sizeof(int));
        } catch { }

        if (!managed && recenter && !maximized) {
            if (IsZoomed(hwnd)) ShowWindow(hwnd, SW_RESTORE);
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
                SetWindowPos(hwnd, IntPtr.Zero, cx, cy, pw, ph, SWP_NOZORDER | SWP_NOACTIVATE | SWP_FRAMECHANGED);
            } else {
                SetWindowPos(hwnd, IntPtr.Zero, 0, 0, pw, ph, SWP_NOMOVE | SWP_NOZORDER | SWP_NOACTIVATE | SWP_FRAMECHANGED);
            }
        } else {
            SetWindowPos(hwnd, IntPtr.Zero, 0, 0, 0, 0, SWP_NOMOVE | SWP_NOSIZE | SWP_NOZORDER | SWP_NOACTIVATE | SWP_FRAMECHANGED);
        }
        return 0;
    }
}
