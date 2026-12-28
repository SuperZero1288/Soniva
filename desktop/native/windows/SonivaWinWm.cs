using System;
using System.Runtime.InteropServices;
using System.Threading;

// Tiny Win32 helper toggling whether tiling Window Managers (GlazeWM / Komorebi / FancyZones)
// manage Soniva's ComposeWindow HWND, both before initial show and live while running.
internal static class SonivaWinWm {
    private const int GWL_EXSTYLE = -20;
    private const int WS_EX_DLGMODALFRAME = 0x00000001;
    private const int WS_EX_TOOLWINDOW = 0x00000080;
    private const int WS_EX_APPWINDOW = 0x00040000;

    private const int SW_HIDE = 0;
    private const int SW_SHOW = 5;
    private const int SW_RESTORE = 9;
    private const int SPI_GETWORKAREA = 0x0030;

    private const uint SWP_NOSIZE = 0x0001;
    private const uint SWP_NOMOVE = 0x0002;
    private const uint SWP_NOZORDER = 0x0004;
    private const uint SWP_NOACTIVATE = 0x0010;
    private const uint SWP_FRAMECHANGED = 0x0020;

    [StructLayout(LayoutKind.Sequential)]
    private struct RECT { public int Left, Top, Right, Bottom; }

    [DllImport("user32.dll")] private static extern bool IsWindow(IntPtr hWnd);
    [DllImport("user32.dll")] private static extern bool IsWindowVisible(IntPtr hWnd);
    [DllImport("user32.dll")] private static extern bool IsZoomed(IntPtr hWnd);
    [DllImport("user32.dll")] private static extern bool ShowWindow(IntPtr hWnd, int nCmdShow);
    [DllImport("user32.dll", SetLastError = true)] private static extern int GetWindowLong(IntPtr hWnd, int nIndex);
    [DllImport("user32.dll", SetLastError = true)] private static extern int SetWindowLong(IntPtr hWnd, int nIndex, int dwNewLong);
    [DllImport("user32.dll", SetLastError = true)] private static extern bool SetWindowPos(IntPtr hWnd, IntPtr hWndInsertAfter, int X, int Y, int cx, int cy, uint uFlags);
    [DllImport("user32.dll")] private static extern bool SystemParametersInfo(int uiAction, int uiParam, out RECT pvParam, int fWinIni);
    [DllImport("user32.dll")] private static extern uint GetDpiForWindow(IntPtr hwnd);
    [DllImport("user32.dll")] private static extern bool SetProcessDPIAware();

    public static int Main(string[] args) {
        // Usage: soniva-win-wm.exe <hwndDecimal> <managed:0|1> [logicalW] [logicalH]
        if (args.Length < 2) return 2;
        try { SetProcessDPIAware(); } catch { }
        long rawHwnd;
        if (!long.TryParse(args[0], out rawHwnd) || rawHwnd == 0) return 2;
        IntPtr hwnd = new IntPtr(rawHwnd);
        if (!IsWindow(hwnd)) return 1;

        bool managed = args[1] == "1" || string.Equals(args[1], "true", StringComparison.OrdinalIgnoreCase);
        int logW = 1240, logH = 780;
        if (args.Length >= 4) {
            int.TryParse(args[2], out logW);
            int.TryParse(args[3], out logH);
        }

        bool wasVisible = IsWindowVisible(hwnd);
        if (wasVisible) {
            // Hide briefly so EVENT_OBJECT_HIDE makes GlazeWM / Komorebi drop or re-evaluate the window cleanly.
            ShowWindow(hwnd, SW_HIDE);
            Thread.Sleep(25);
        }

        int ex = GetWindowLong(hwnd, GWL_EXSTYLE);
        int nextEx = managed
            ? ((ex & ~WS_EX_TOOLWINDOW) | WS_EX_APPWINDOW)
            : ((ex & ~WS_EX_DLGMODALFRAME) | WS_EX_TOOLWINDOW | WS_EX_APPWINDOW);
        SetWindowLong(hwnd, GWL_EXSTYLE, nextEx);

        if (!managed) {
            if (IsZoomed(hwnd)) ShowWindow(hwnd, SW_RESTORE);
            double scale = 1.0;
            try {
                uint dpi = GetDpiForWindow(hwnd);
                if (dpi >= 72) scale = dpi / 96.0;
            } catch { }
            int pw = Math.Max(640, (int)Math.Round(logW * scale));
            int ph = Math.Max(480, (int)Math.Round(logH * scale));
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

        if (wasVisible) {
            ShowWindow(hwnd, SW_SHOW);
        }
        return 0;
    }
}
