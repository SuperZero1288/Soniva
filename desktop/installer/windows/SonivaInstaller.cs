using System;
using System.Diagnostics;
using System.IO;
using System.IO.Compression;
using System.Reflection;
using System.Runtime.InteropServices;
using System.Text;
using System.Threading;
using System.Threading.Tasks;
using System.Windows;
using System.Windows.Automation;
using System.Windows.Controls;
using System.Windows.Input;
using System.Windows.Interop;
using System.Windows.Media;
using System.Windows.Media.Animation;
using System.Windows.Media.Effects;
using System.Windows.Media.Imaging;
using System.Windows.Shapes;
using System.Windows.Threading;
using Microsoft.Win32;
using IOPath = System.IO.Path;
using WPath = System.Windows.Shapes.Path;

// Custom Material 3 (dark) WPF installer / updater / downgrader / uninstaller for Soniva Desktop.
// No MSI / Inno / NuGet / XAML: compiled with the Windows built-in csc.exe (.NET Framework 4.x WPF).
//  - Fixed 740x490 rounded card (+24px transparent shadow margin) that tiling WMs cannot resize:
//    WS_POPUP without caption/thickframe/maximize, WS_EX_TOOLWINDOW|WS_EX_APPWINDOW (GlazeWM / komorebi /
//    FancyZones skip tool windows, taskbar button kept), min/max/poschanging/syscommand locks, and an
//    async size-restore fallback for WMs that bypass WM_WINDOWPOSCHANGING (SWP_NOSENDCHANGING).
//  - Install, overwrite update, downgrade (never blocked), uninstall (keep/purge data), /silent CLI.
namespace SonivaInstaller {
    internal static class FormVersion {
        public static int Compare(string a, string b) {
            int[] pa = ParseCore(a);
            int[] pb = ParseCore(b);
            for (int i = 0; i < 3; i++) {
                if (pa[i] != pb[i]) return pa[i].CompareTo(pb[i]);
            }
            string preA = PrePart(a);
            string preB = PrePart(b);
            if (preA.Length == 0 && preB.Length == 0) return 0;
            if (preA.Length == 0) return 1;
            if (preB.Length == 0) return -1;
            string[] ta = preA.Split('.');
            string[] tb = preB.Split('.');
            int n = Math.Min(ta.Length, tb.Length);
            for (int i = 0; i < n; i++) {
                int na, nb;
                bool isNumA = int.TryParse(ta[i], out na);
                bool isNumB = int.TryParse(tb[i], out nb);
                int c = (isNumA && isNumB) ? na.CompareTo(nb) : string.Compare(ta[i], tb[i], StringComparison.OrdinalIgnoreCase);
                if (c != 0) return c;
            }
            return ta.Length.CompareTo(tb.Length);
        }

        private static string StripPrefix(string v) {
            if (string.IsNullOrWhiteSpace(v)) return "0.0.0";
            v = v.Trim();
            if (v.StartsWith("FORM ", StringComparison.OrdinalIgnoreCase)) v = v.Substring(5).Trim();
            if (v.StartsWith("v", StringComparison.OrdinalIgnoreCase)) v = v.Substring(1).Trim();
            return v;
        }

        private static int[] ParseCore(string v) {
            string s = StripPrefix(v);
            int dash = s.IndexOf('-');
            if (dash >= 0) s = s.Substring(0, dash);
            string[] parts = s.Split('.');
            int[] r = new int[3];
            for (int i = 0; i < 3 && i < parts.Length; i++) {
                int val;
                if (int.TryParse(parts[i], out val)) r[i] = val;
            }
            return r;
        }

        private static string PrePart(string v) {
            string s = StripPrefix(v);
            int dash = s.IndexOf('-');
            return dash >= 0 ? s.Substring(dash + 1) : "";
        }
    }

    internal static class NativeWin32 {
        public const int GWL_STYLE = -16;
        public const int GWL_EXSTYLE = -20;
        public const int WS_CAPTION = 0x00C00000;
        public const int WS_THICKFRAME = 0x00040000;
        public const int WS_MAXIMIZEBOX = 0x00010000;
        public const int WS_MINIMIZEBOX = 0x00020000;
        public const int WS_SYSMENU = 0x00080000;
        public const int WS_POPUP = unchecked((int)0x80000000);
        public const int WS_EX_DLGMODALFRAME = 0x00000001;
        public const int WS_EX_TOOLWINDOW = 0x00000080;
        public const int WS_EX_APPWINDOW = 0x00040000;

        public const int WM_SIZE = 0x0005;
        public const int WM_GETMINMAXINFO = 0x0024;
        public const int WM_WINDOWPOSCHANGING = 0x0046;
        public const int WM_WINDOWPOSCHANGED = 0x0047;
        public const int WM_STYLECHANGING = 0x007C;
        public const int WM_NCLBUTTONDBLCLK = 0x00A3;
        public const int WM_SYSCOMMAND = 0x0112;
        public const int SC_SIZE = 0xF000;
        public const int SC_MAXIMIZE = 0xF030;
        public const int SIZE_MINIMIZED = 1;
        public const int SW_RESTORE = 9;
        public const uint SWP_NOSIZE = 0x0001;
        public const uint SWP_NOMOVE = 0x0002;
        public const uint SWP_NOZORDER = 0x0004;
        public const uint SWP_NOACTIVATE = 0x0010;
        public const uint SWP_FRAMECHANGED = 0x0020;

        public const int DWMWA_WINDOW_CORNER_PREFERENCE = 33;
        public const int DWMWA_BORDER_COLOR = 34;
        public const int DWMWCP_DONOTROUND = 1;
        public const int DWMWA_COLOR_NONE = unchecked((int)0xFFFFFFFE);

        [StructLayout(LayoutKind.Sequential)]
        public struct POINT { public int X; public int Y; }

        [StructLayout(LayoutKind.Sequential)]
        public struct RECT { public int Left; public int Top; public int Right; public int Bottom; }

        [StructLayout(LayoutKind.Sequential)]
        public struct MINMAXINFO {
            public POINT ptReserved;
            public POINT ptMaxSize;
            public POINT ptMaxPosition;
            public POINT ptMinTrackSize;
            public POINT ptMaxTrackSize;
        }

        [StructLayout(LayoutKind.Sequential)]
        public struct WINDOWPOS {
            public IntPtr hwnd;
            public IntPtr hwndInsertAfter;
            public int x;
            public int y;
            public int cx;
            public int cy;
            public uint flags;
        }

        [StructLayout(LayoutKind.Sequential)]
        public struct STYLESTRUCT { public int styleOld; public int styleNew; }

        [DllImport("user32.dll", SetLastError = true)]
        public static extern int GetWindowLong(IntPtr hWnd, int nIndex);

        [DllImport("user32.dll", SetLastError = true)]
        public static extern int SetWindowLong(IntPtr hWnd, int nIndex, int dwNewLong);

        [DllImport("user32.dll", SetLastError = true)]
        public static extern bool SetWindowPos(IntPtr hWnd, IntPtr hWndInsertAfter, int X, int Y, int cx, int cy, uint uFlags);

        [DllImport("user32.dll")]
        public static extern bool GetWindowRect(IntPtr hWnd, out RECT rect);

        [DllImport("user32.dll")]
        public static extern bool IsIconic(IntPtr hWnd);

        [DllImport("user32.dll")]
        public static extern bool IsZoomed(IntPtr hWnd);

        [DllImport("user32.dll")]
        public static extern bool ShowWindow(IntPtr hWnd, int nCmdShow);

        [DllImport("dwmapi.dll")]
        public static extern int DwmSetWindowAttribute(IntPtr hwnd, int attr, ref int attrValue, int attrSize);

        [DllImport("user32.dll")]
        public static extern bool SetProcessDPIAware();
    }

    internal static class InstallerCore {
        public const string AppName = "Soniva";
        public const string Publisher = "SuperZero1288";
        public const string PayloadResource = "SonivaPayload.zip";
        public const string VersionResource = "SonivaVersion.txt";
        public const string UninstallRegPath = @"Software\Microsoft\Windows\CurrentVersion\Uninstall\Soniva";

        public static string InstallDir {
            get { return IOPath.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "Programs", AppName); }
        }
        public static string UserDataDir {
            get { return IOPath.Combine(Environment.GetFolderPath(Environment.SpecialFolder.ApplicationData), AppName); }
        }
        public static string UserCacheDir {
            get { return IOPath.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), AppName, "Cache"); }
        }
        public static string StartMenuLink {
            get { return IOPath.Combine(Environment.GetFolderPath(Environment.SpecialFolder.Programs), AppName + ".lnk"); }
        }
        public static string DesktopLink {
            get { return IOPath.Combine(Environment.GetFolderPath(Environment.SpecialFolder.DesktopDirectory), AppName + ".lnk"); }
        }

        public static string PayloadVersion() {
            using (var s = Assembly.GetExecutingAssembly().GetManifestResourceStream(VersionResource)) {
                if (s == null) return "00.01.000-beta.1";
                using (var r = new StreamReader(s, Encoding.UTF8)) return r.ReadToEnd().Trim();
            }
        }

        public static bool HasPayload() {
            using (var s = Assembly.GetExecutingAssembly().GetManifestResourceStream(PayloadResource)) {
                return s != null && s.Length > 0;
            }
        }

        public static string InstalledVersion() {
            try {
                string vf = IOPath.Combine(InstallDir, "version.txt");
                if (File.Exists(vf)) return File.ReadAllText(vf, Encoding.UTF8).Trim();
                using (var k = Registry.CurrentUser.OpenSubKey(UninstallRegPath)) {
                    if (k != null) {
                        var v = k.GetValue("DisplayVersion") as string;
                        if (!string.IsNullOrWhiteSpace(v)) return v.Trim();
                    }
                }
            } catch { }
            return null;
        }

        public static void StopRunningSoniva(Action<string> report) {
            report("起動中の Soniva を終了しています…");
            int myPid = Process.GetCurrentProcess().Id;
            foreach (var p in Process.GetProcessesByName("Soniva")) {
                if (p.Id == myPid) continue;
                try {
                    p.CloseMainWindow();
                    if (!p.WaitForExit(3000)) p.Kill();
                    p.WaitForExit(2000);
                } catch { }
            }
            Thread.Sleep(250);
        }

        public static void LaunchInstalledApp() {
            string mainExe = IOPath.Combine(InstallDir, "Soniva.exe");
            if (File.Exists(mainExe)) {
                Process.Start(new ProcessStartInfo(mainExe) { WorkingDirectory = InstallDir, UseShellExecute = true });
            }
        }

        public static void InstallOrReplace(bool createDesktopShortcut, bool relaunch, Action<int, string> progress) {
            string ver = PayloadVersion();
            progress(6, "インストールを準備しています…");
            StopRunningSoniva(m => progress(14, m));

            string dir = InstallDir;
            string parent = IOPath.GetDirectoryName(dir);
            if (!Directory.Exists(parent)) Directory.CreateDirectory(parent);

            string stageDir = IOPath.Combine(parent, AppName + ".staging_" + Guid.NewGuid().ToString("N").Substring(0, 8));
            string backupDir = IOPath.Combine(parent, AppName + ".backup_" + Guid.NewGuid().ToString("N").Substring(0, 8));

            try {
                progress(20, "パッケージを展開しています…");
                using (var resStream = Assembly.GetExecutingAssembly().GetManifestResourceStream(PayloadResource)) {
                    if (resStream == null) throw new InvalidOperationException("インストーラーにアプリ本体が含まれていません。");
                    using (var zip = new ZipArchive(resStream, ZipArchiveMode.Read)) {
                        int total = Math.Max(1, zip.Entries.Count);
                        int done = 0;
                        string stageRoot = IOPath.GetFullPath(stageDir);
                        if (!stageRoot.EndsWith(IOPath.DirectorySeparatorChar.ToString())) stageRoot += IOPath.DirectorySeparatorChar;
                        foreach (var entry in zip.Entries) {
                            string rel = entry.FullName.Replace('/', IOPath.DirectorySeparatorChar);
                            if (rel.StartsWith(AppName + IOPath.DirectorySeparatorChar, StringComparison.OrdinalIgnoreCase)) {
                                rel = rel.Substring(AppName.Length + 1);
                            }
                            if (string.IsNullOrEmpty(rel)) { done++; continue; }
                            string dest = IOPath.GetFullPath(IOPath.Combine(stageDir, rel));
                            if (!dest.StartsWith(stageRoot, StringComparison.OrdinalIgnoreCase)) continue;
                            if (entry.FullName.EndsWith("/")) {
                                Directory.CreateDirectory(dest);
                            } else {
                                Directory.CreateDirectory(IOPath.GetDirectoryName(dest));
                                entry.ExtractToFile(dest, true);
                            }
                            done++;
                            if (done % 10 == 0 || done == total) {
                                progress(20 + (done * 60) / total, "パッケージを展開しています (" + done + " / " + total + ")…");
                            }
                        }
                    }
                }

                File.WriteAllText(IOPath.Combine(stageDir, "version.txt"), ver, Encoding.UTF8);
                string selfExe = Assembly.GetExecutingAssembly().Location;
                File.Copy(selfExe, IOPath.Combine(stageDir, "Uninstall.exe"), true);

                progress(84, "ファイルを配置しています…");
                bool hadOld = Directory.Exists(dir);
                if (hadOld) Directory.Move(dir, backupDir);
                try {
                    Directory.Move(stageDir, dir);
                } catch {
                    if (hadOld && Directory.Exists(backupDir) && !Directory.Exists(dir)) Directory.Move(backupDir, dir);
                    throw;
                }
                if (Directory.Exists(backupDir)) {
                    try { Directory.Delete(backupDir, true); } catch { }
                }

                string mainExe = IOPath.Combine(dir, "Soniva.exe");
                progress(93, "ショートカットとアプリ情報を登録しています…");
                CreateShortcut(StartMenuLink, mainExe, dir, "Soniva Desktop Music Client");
                if (createDesktopShortcut) CreateShortcut(DesktopLink, mainExe, dir, "Soniva Desktop Music Client");
                RegisterUninstallKey(dir, mainExe, IOPath.Combine(dir, "Uninstall.exe"), ver);

                progress(100, "完了しました");
                if (relaunch) LaunchInstalledApp();
            } finally {
                if (Directory.Exists(stageDir)) { try { Directory.Delete(stageDir, true); } catch { } }
            }
        }

        public static void Uninstall(bool purgeUserData, Action<int, string> progress) {
            progress(12, "起動中の Soniva を終了しています…");
            StopRunningSoniva(m => progress(24, m));

            progress(45, "ショートカットとアプリ情報を削除しています…");
            TryDeleteFile(StartMenuLink);
            TryDeleteFile(DesktopLink);
            try { Registry.CurrentUser.DeleteSubKeyTree(UninstallRegPath, false); } catch { }

            if (purgeUserData) {
                progress(68, "ユーザーデータを削除しています…");
                TryDeleteDir(UserDataDir);
                TryDeleteDir(UserCacheDir);
            }

            progress(86, "アプリ本体を削除しています…");
            string dir = InstallDir;
            string selfExe = IOPath.GetFullPath(Assembly.GetExecutingAssembly().Location);
            bool runningInside = Directory.Exists(dir) &&
                selfExe.StartsWith(IOPath.GetFullPath(dir), StringComparison.OrdinalIgnoreCase);

            if (Directory.Exists(dir)) {
                if (!runningInside) {
                    TryDeleteDir(dir);
                } else {
                    foreach (var f in Directory.GetFiles(dir, "*", SearchOption.AllDirectories)) {
                        if (string.Equals(IOPath.GetFullPath(f), selfExe, StringComparison.OrdinalIgnoreCase)) continue;
                        TryDeleteFile(f);
                    }
                    foreach (var sub in Directory.GetDirectories(dir)) TryDeleteDir(sub);
                    var psi = new ProcessStartInfo("cmd.exe", "/c ping 127.0.0.1 -n 3 > nul & rmdir /s /q \"" + dir + "\"") {
                        WindowStyle = ProcessWindowStyle.Hidden,
                        CreateNoWindow = true,
                    };
                    try { Process.Start(psi); } catch { }
                }
            }
            progress(100, "完了しました");
        }

        private static void RegisterUninstallKey(string installDir, string exePath, string uninstallExe, string version) {
            long totalBytes = 0;
            try {
                foreach (var f in Directory.GetFiles(installDir, "*", SearchOption.AllDirectories)) totalBytes += new FileInfo(f).Length;
            } catch { }
            using (var k = Registry.CurrentUser.CreateSubKey(UninstallRegPath)) {
                k.SetValue("DisplayName", "Soniva");
                k.SetValue("DisplayVersion", version);
                k.SetValue("Publisher", Publisher);
                k.SetValue("InstallLocation", installDir);
                k.SetValue("DisplayIcon", exePath);
                k.SetValue("UninstallString", "\"" + uninstallExe + "\" /uninstall");
                k.SetValue("QuietUninstallString", "\"" + uninstallExe + "\" /uninstall /silent");
                k.SetValue("EstimatedSize", (int)(totalBytes / 1024), RegistryValueKind.DWord);
                k.SetValue("NoModify", 1, RegistryValueKind.DWord);
                k.SetValue("NoRepair", 1, RegistryValueKind.DWord);
            }
        }

        private static void CreateShortcut(string lnkPath, string targetPath, string workDir, string desc) {
            try {
                Type shellType = Type.GetTypeFromProgID("WScript.Shell");
                if (shellType == null) return;
                dynamic shell = Activator.CreateInstance(shellType);
                dynamic sc = shell.CreateShortcut(lnkPath);
                sc.TargetPath = targetPath;
                sc.WorkingDirectory = workDir;
                sc.Description = desc;
                sc.IconLocation = targetPath + ",0";
                sc.Save();
            } catch { }
        }

        private static void TryDeleteFile(string p) { try { if (File.Exists(p)) File.Delete(p); } catch { } }
        private static void TryDeleteDir(string p) { try { if (Directory.Exists(p)) Directory.Delete(p, true); } catch { } }
    }

    // Material 3 baseline dark tokens (Soniva seed: primary #D0BCFF / onPrimary #381E72).
    internal static class M3 {
        public static readonly Color Surface = Hex(0x141218);
        public static readonly Color SurfaceContainerLow = Hex(0x1D1B20);
        public static readonly Color SurfaceContainer = Hex(0x211F26);
        public static readonly Color SurfaceContainerHigh = Hex(0x2B2930);
        public static readonly Color SurfaceContainerHighest = Hex(0x36343B);
        public static readonly Color OnSurface = Hex(0xE6E0E9);
        public static readonly Color OnSurfaceVariant = Hex(0xCAC4D0);
        public static readonly Color Outline = Hex(0x938F99);
        public static readonly Color OutlineVariant = Hex(0x49454F);
        public static readonly Color Primary = Hex(0xD0BCFF);
        public static readonly Color OnPrimary = Hex(0x381E72);
        public static readonly Color PrimaryContainer = Hex(0x4F378B);
        public static readonly Color OnPrimaryContainer = Hex(0xEADDFF);
        public static readonly Color Secondary = Hex(0xCCC2DC);
        public static readonly Color SecondaryContainer = Hex(0x4A4458);
        public static readonly Color OnSecondaryContainer = Hex(0xE8DEF8);
        public static readonly Color Tertiary = Hex(0xEFB8C8);
        public static readonly Color Error = Hex(0xF2B8B5);
        public static readonly Color OnError = Hex(0x601410);
        public static readonly Color ErrorContainer = Hex(0x8C1D18);
        public static readonly Color OnErrorContainer = Hex(0xF9DEDC);
        public static readonly Color BrandBackground = Hex(0x381E72);
        public static readonly Color BrandCookie = Hex(0xD0BCFF);

        public static Color Hex(int rgb) { return Color.FromRgb((byte)(rgb >> 16), (byte)(rgb >> 8), (byte)rgb); }
        public static Color Alpha(Color c, byte a) { return Color.FromArgb(a, c.R, c.G, c.B); }
        public static SolidColorBrush Br(Color c) { var b = new SolidColorBrush(c); b.Freeze(); return b; }

        // Emphasized decelerate / accelerate and standard easing curves from the M3 motion spec.
        public static readonly KeySpline EmphDecel = Frozen(new KeySpline(0.05, 0.7, 0.1, 1.0));
        public static readonly KeySpline EmphAccel = Frozen(new KeySpline(0.3, 0.0, 0.8, 0.15));
        public static readonly KeySpline Standard = Frozen(new KeySpline(0.2, 0.0, 0.0, 1.0));
        private static KeySpline Frozen(KeySpline k) { k.Freeze(); return k; }
    }

    // M3 linear progress indicator: rounded track, 4px gap, stop dot, plus an indeterminate sweep.
    internal sealed class M3LinearProgress : FrameworkElement {
        public static readonly DependencyProperty ValueProperty = DependencyProperty.Register(
            "Value", typeof(double), typeof(M3LinearProgress), new FrameworkPropertyMetadata(0.0, FrameworkPropertyMetadataOptions.AffectsRender));
        public static readonly DependencyProperty PhaseProperty = DependencyProperty.Register(
            "Phase", typeof(double), typeof(M3LinearProgress), new FrameworkPropertyMetadata(0.0, FrameworkPropertyMetadataOptions.AffectsRender));

        private readonly Brush track = M3.Br(M3.SecondaryContainer);
        private readonly Brush indicator = M3.Br(M3.Primary);
        private bool indeterminate;

        public bool Indeterminate { get { return indeterminate; } }

        public void SetIndeterminate(bool on) {
            indeterminate = on;
            if (on) {
                BeginAnimation(PhaseProperty, new DoubleAnimation(0, 1, TimeSpan.FromMilliseconds(1600)) {
                    RepeatBehavior = RepeatBehavior.Forever,
                    EasingFunction = new SineEase { EasingMode = EasingMode.EaseInOut },
                });
            } else {
                BeginAnimation(PhaseProperty, null);
            }
            InvalidateVisual();
        }

        protected override void OnRender(DrawingContext dc) {
            double w = ActualWidth, h = ActualHeight;
            if (w <= 0 || h <= 0) return;
            const double gap = 4;
            if (indeterminate) {
                double len = w * 0.36;
                double s = -len + (w + len) * (double)GetValue(PhaseProperty);
                double a = Math.Max(0, s), b = Math.Min(w, s + len);
                if (b - a > 0.5) {
                    Seg(dc, track, 0, a - gap, h);
                    Seg(dc, indicator, a, b, h);
                    Seg(dc, track, b + gap, w, h);
                } else {
                    Seg(dc, track, 0, w, h);
                }
                return;
            }
            double v = Math.Max(0, Math.Min(1, (double)GetValue(ValueProperty)));
            double iw = w * v;
            if (iw > 0.5) {
                Seg(dc, indicator, 0, iw, h);
                Seg(dc, track, iw + gap, w, h);
            } else {
                Seg(dc, track, 0, w, h);
            }
            if (w - iw > h + gap) dc.DrawEllipse(indicator, null, new Point(w - h / 2, h / 2), h / 2, h / 2);
        }

        private static void Seg(DrawingContext dc, Brush b, double x0, double x1, double h) {
            double ww = x1 - x0;
            if (ww <= 0.5) return;
            double r = Math.Min(h / 2, ww / 2);
            dc.DrawRoundedRectangle(b, null, new Rect(x0, 0, ww, h), r, r);
        }
    }

    internal sealed class SetupWindow : Window {
        private const double CARD_W = 740.0;
        private const double CARD_H = 490.0;
        private const double SHADOW_PAD = 24.0;
        private const double FULL_W = CARD_W + SHADOW_PAD * 2;
        private const double FULL_H = CARD_H + SHADOW_PAD * 2;
        private const double RADIUS = 28.0;

        // Mobile launcher icon (108x108 adaptive viewport; visible safe area 18..90).
        private const string COOKIE_SVG =
            "M54,30 C57.5,30 59,33.5 62,35 C65,36.5 69,35 71,38 C73,41 71,44.5 72,48 C73,51.5 77,53.5 77,57 C77,60.5 73,62 71.5,65 C70,68 71.5,72 68.5,74 C65.5,76 62,73.5 58.5,74 C55,74.5 53,78 49.5,77.5 C46,77 45,72.5 42,70.5 C39,68.5 35,69 33.5,65.5 C32,62 35.5,59.5 35.5,56 C35.5,52.5 31.5,49.5 33,46 C34.5,42.5 38.5,42.5 40.5,39.5 C42.5,36.5 42,32.5 45.5,31 C49,29.5 50.5,30 54,30 Z";
        private const string PLAY_SVG =
            "M49,44 L49,66 C49,67.5 50.5,68.3 52,67.5 L66.5,56.6 C67.6,55.8 67.6,54.2 66.5,53.4 L52,42.5 C50.5,41.7 49,42.5 49,44 Z";

        // Material Symbols (24x24)
        private const string ICON_TRASH =
            "M6,19 C6,20.1 6.9,21 8,21 L16,21 C17.1,21 18,20.1 18,19 L18,9 C18,7.9 17.1,7 16,7 L8,7 C6.9,7 6,7.9 6,9 L6,19 Z M18,4 L15.5,4 L14.8,3.3 C14.6,3.1 14.3,3 14.1,3 L9.9,3 C9.7,3 9.4,3.1 9.2,3.3 L8.5,4 L6,4 C5.45,4 5,4.45 5,5 C5,5.55 5.45,6 6,6 L18,6 C18.55,6 19,5.55 19,5 C19,4.45 18.55,4 18,4 Z";
        private const string ICON_REFRESH =
            "M17.65,6.35 C16.2,4.9 14.21,4 12,4 C7.58,4 4.01,7.58 4.01,12 C4.01,16.42 7.58,20 12,20 C15.73,20 18.84,17.45 19.73,14 L17.65,14 C16.83,16.33 14.61,18 12,18 C8.69,18 6,15.31 6,12 C6,8.69 8.69,6 12,6 C13.66,6 15.14,6.69 16.22,7.78 L13,11 L20,11 L20,4 L17.65,6.35 Z";
        private const string ICON_DOWNLOAD =
            "M12,15.6 L7.4,11 L8.8,9.6 L11,11.8 L11,4 L13,4 L13,11.8 L15.2,9.6 L16.6,11 Z M6,20 C5.45,20 5,19.55 5,19 L5,16 L7,16 L7,18 L17,18 L17,16 L19,16 L19,19 C19,19.55 18.55,20 18,20 Z";
        private const string ICON_HISTORY =
            "M13,3 C8.03,3 4,7.03 4,12 L1,12 L4.89,15.89 L4.96,16.03 L9,12 L6,12 C6,8.13 9.13,5 13,5 C16.87,5 20,8.13 20,12 C20,15.87 16.87,19 13,19 C11.07,19 9.32,18.21 8.06,16.94 L6.64,18.36 C8.27,19.99 10.51,21 13,21 C17.97,21 22,16.97 22,12 C22,7.03 17.97,3 13,3 Z M12,8 L12,13 L16.25,15.52 L17.02,14.24 L13.5,12.15 L13.5,8 Z";
        private const string ICON_PLAY =
            "M8,5.8 L8,18.2 C8,18.99 8.87,19.47 9.54,19.04 L19.2,12.84 C19.82,12.45 19.82,11.55 19.2,11.16 L9.54,4.96 C8.87,4.53 8,5.01 8,5.8 Z";
        private const string ICON_BACK =
            "M20,11 L7.83,11 L13.42,5.41 L12,4 L4,12 L12,20 L13.41,18.59 L7.83,13 L20,13 Z";
        private const string ICON_CHECK =
            "M9,16.17 L5.53,12.7 C5.14,12.31 4.51,12.31 4.12,12.7 C3.73,13.09 3.73,13.72 4.12,14.11 L8.3,18.29 C8.69,18.68 9.32,18.68 9.71,18.29 L20.29,7.71 C20.68,7.32 20.68,6.69 20.29,6.3 C19.9,5.91 19.27,5.91 18.88,6.3 L9,16.17 Z";

        private static readonly FontFamily UI_FONT = new FontFamily("Segoe UI Variable Display, Segoe UI Variable Text, Yu Gothic UI, Meiryo UI, Segoe UI");
        private static readonly FontFamily MONO_FONT = new FontFamily("Cascadia Mono, Consolas");

        private enum BtnKind { Filled, Tonal, Danger }

        private sealed class ChoiceCard {
            public FrameworkElement Root;
            public Action<bool> SetSelected;
        }

        private readonly bool startUninstall;
        private readonly string payloadVer = InstallerCore.PayloadVersion();
        private readonly string installedVer = InstallerCore.InstalledVersion();
        private bool createDesktopShortcut = true;
        private bool purgeUserData = false;
        private bool busy = false;

        private readonly Grid stageHost = new Grid();
        private FrameworkElement currentView;
        private readonly ScaleTransform heroScale = new ScaleTransform(1, 1);
        private Ellipse heroGlow;
        private Border badge;
        private readonly ScaleTransform badgeScale = new ScaleTransform(0, 0);
        private FrameworkElement closeButton;

        private IntPtr hwnd = IntPtr.Zero;
        private int physW = (int)FULL_W;
        private int physH = (int)FULL_H;
        private int lastGoodX = int.MinValue;
        private int lastGoodY = int.MinValue;
        private bool enforceQueued;
        private bool enforcing;

        public SetupWindow(bool forceUninstall) {
            startUninstall = forceUninstall || !InstallerCore.HasPayload();
            Title = "Soniva セットアップ";
            Width = FULL_W; MinWidth = FULL_W; MaxWidth = FULL_W;
            Height = FULL_H; MinHeight = FULL_H; MaxHeight = FULL_H;
            WindowStyle = WindowStyle.None;
            AllowsTransparency = true;
            Background = Brushes.Transparent;
            ResizeMode = ResizeMode.NoResize;
            WindowStartupLocation = WindowStartupLocation.CenterScreen;
            FontFamily = UI_FONT;
            UseLayoutRounding = true;
            SnapsToDevicePixels = true;
            TextOptions.SetTextFormattingMode(this, TextFormattingMode.Ideal);
            TextOptions.SetTextRenderingMode(this, TextRenderingMode.ClearType);
            LoadWindowIcon();

            var shadow = new Border {
                CornerRadius = new CornerRadius(RADIUS),
                Background = M3.Br(M3.Surface),
                Effect = new DropShadowEffect {
                    Color = Colors.Black, BlurRadius = 28, ShadowDepth = 6, Direction = 270, Opacity = 0.45,
                    RenderingBias = RenderingBias.Quality,
                },
            };
            var card = new Border { CornerRadius = new CornerRadius(RADIUS), Background = M3.Br(M3.Surface) };
            var content = new Grid { Clip = new RectangleGeometry(new Rect(0, 0, CARD_W, CARD_H), RADIUS, RADIUS) };
            RenderOptions.SetClearTypeHint(content, ClearTypeHint.Enabled);
            content.RowDefinitions.Add(new RowDefinition { Height = new GridLength(48) });
            content.RowDefinitions.Add(new RowDefinition { Height = new GridLength(1, GridUnitType.Star) });

            var titleBar = BuildTitleBar();
            Grid.SetRow(titleBar, 0);
            content.Children.Add(titleBar);

            var center = new StackPanel {
                VerticalAlignment = VerticalAlignment.Center,
                HorizontalAlignment = HorizontalAlignment.Center,
                Margin = new Thickness(0, 0, 0, 12),
            };
            center.Children.Add(BuildHero());
            stageHost.Margin = new Thickness(0, 20, 0, 0);
            stageHost.Width = CARD_W - 40;
            center.Children.Add(stageHost);
            Grid.SetRow(center, 1);
            content.Children.Add(center);
            card.Child = content;

            var hairline = new Border {
                CornerRadius = new CornerRadius(RADIUS),
                BorderThickness = new Thickness(1),
                BorderBrush = M3.Br(M3.OutlineVariant),
                IsHitTestVisible = false,
            };
            var root = new Grid {
                Width = CARD_W,
                Height = CARD_H,
                Margin = new Thickness(SHADOW_PAD),
                HorizontalAlignment = HorizontalAlignment.Left,
                VerticalAlignment = VerticalAlignment.Top,
            };
            root.Children.Add(shadow);
            root.Children.Add(card);
            root.Children.Add(hairline);
            Content = root;

            Loaded += (s, e) => {
                StartAmbient();
                ShowView(startUninstall ? BuildUninstallView(false) : BuildMainView());
            };
            StateChanged += (s, e) => { if (WindowState == WindowState.Maximized) WindowState = WindowState.Normal; };
            Closing += (s, e) => { if (busy) e.Cancel = true; };
        }

        private void LoadWindowIcon() {
            try {
                using (var s = Assembly.GetExecutingAssembly().GetManifestResourceStream("SonivaIcon.ico")) {
                    if (s != null) Icon = BitmapFrame.Create(s, BitmapCreateOptions.None, BitmapCacheOption.OnLoad);
                }
            } catch { }
        }

        // ---------------------------------------------------------------- fixed-size window lock

        protected override void OnSourceInitialized(EventArgs e) {
            base.OnSourceInitialized(e);
            hwnd = new WindowInteropHelper(this).Handle;

            int style = NativeWin32.GetWindowLong(hwnd, NativeWin32.GWL_STYLE);
            NativeWin32.SetWindowLong(hwnd, NativeWin32.GWL_STYLE, LockStyle(style));
            int ex = NativeWin32.GetWindowLong(hwnd, NativeWin32.GWL_EXSTYLE);
            NativeWin32.SetWindowLong(hwnd, NativeWin32.GWL_EXSTYLE, LockExStyle(ex));

            // The card draws its own rounded corners and shadow; keep DWM from rounding/bordering the HWND.
            int corner = NativeWin32.DWMWCP_DONOTROUND;
            NativeWin32.DwmSetWindowAttribute(hwnd, NativeWin32.DWMWA_WINDOW_CORNER_PREFERENCE, ref corner, sizeof(int));
            int noBorder = NativeWin32.DWMWA_COLOR_NONE;
            NativeWin32.DwmSetWindowAttribute(hwnd, NativeWin32.DWMWA_BORDER_COLOR, ref noBorder, sizeof(int));

            var src = HwndSource.FromHwnd(hwnd);
            if (src != null) {
                if (src.CompositionTarget != null) {
                    Matrix m = src.CompositionTarget.TransformToDevice;
                    physW = (int)Math.Round(FULL_W * m.M11);
                    physH = (int)Math.Round(FULL_H * m.M22);
                }
                src.AddHook(WndProcHook);
            }
            var wa = SystemParameters.WorkArea;
            double sx = physW / FULL_W;
            double sy = physH / FULL_H;
            lastGoodX = (int)Math.Round(wa.Left * sx + (wa.Width * sx - physW) * 0.5);
            lastGoodY = (int)Math.Round(wa.Top * sy + (wa.Height * sy - physH) * 0.5);
            NativeWin32.SetWindowPos(hwnd, IntPtr.Zero, lastGoodX, lastGoodY, physW, physH,
                NativeWin32.SWP_NOZORDER | NativeWin32.SWP_NOACTIVATE | NativeWin32.SWP_FRAMECHANGED);
        }

        private static int LockStyle(int style) {
            return (style & ~(NativeWin32.WS_CAPTION | NativeWin32.WS_THICKFRAME | NativeWin32.WS_MAXIMIZEBOX))
                | NativeWin32.WS_POPUP | NativeWin32.WS_MINIMIZEBOX | NativeWin32.WS_SYSMENU;
        }

        private static int LockExStyle(int ex) {
            return (ex & ~NativeWin32.WS_EX_DLGMODALFRAME) | NativeWin32.WS_EX_TOOLWINDOW | NativeWin32.WS_EX_APPWINDOW;
        }

        private IntPtr WndProcHook(IntPtr h, int msg, IntPtr wParam, IntPtr lParam, ref bool handled) {
            switch (msg) {
                case NativeWin32.WM_GETMINMAXINFO: {
                    var mmi = (NativeWin32.MINMAXINFO)Marshal.PtrToStructure(lParam, typeof(NativeWin32.MINMAXINFO));
                    mmi.ptMinTrackSize.X = physW; mmi.ptMinTrackSize.Y = physH;
                    mmi.ptMaxTrackSize.X = physW; mmi.ptMaxTrackSize.Y = physH;
                    mmi.ptMaxSize.X = physW; mmi.ptMaxSize.Y = physH;
                    Marshal.StructureToPtr(mmi, lParam, true);
                    handled = true;
                    return IntPtr.Zero;
                }
                case NativeWin32.WM_WINDOWPOSCHANGING: {
                    if (NativeWin32.IsIconic(h)) break;
                    var wp = (NativeWin32.WINDOWPOS)Marshal.PtrToStructure(lParam, typeof(NativeWin32.WINDOWPOS));
                    if ((wp.flags & NativeWin32.SWP_NOSIZE) == 0 && (wp.cx != physW || wp.cy != physH)) {
                        wp.cx = physW;
                        wp.cy = physH;
                        Marshal.StructureToPtr(wp, lParam, true);
                    }
                    break;
                }
                case NativeWin32.WM_WINDOWPOSCHANGED:
                    QueueEnforceSize();
                    break;
                case NativeWin32.WM_SIZE:
                    if ((int)wParam.ToInt64() != NativeWin32.SIZE_MINIMIZED) QueueEnforceSize();
                    break;
                case NativeWin32.WM_STYLECHANGING: {
                    int which = (int)wParam.ToInt64();
                    if (which != NativeWin32.GWL_STYLE && which != NativeWin32.GWL_EXSTYLE) break;
                    var ss = (NativeWin32.STYLESTRUCT)Marshal.PtrToStructure(lParam, typeof(NativeWin32.STYLESTRUCT));
                    int locked = which == NativeWin32.GWL_STYLE ? LockStyle(ss.styleNew) : LockExStyle(ss.styleNew);
                    if (locked != ss.styleNew) {
                        ss.styleNew = locked;
                        Marshal.StructureToPtr(ss, lParam, true);
                    }
                    break;
                }
                case NativeWin32.WM_NCLBUTTONDBLCLK:
                    handled = true;
                    return IntPtr.Zero;
                case NativeWin32.WM_SYSCOMMAND: {
                    int cmd = (int)wParam.ToInt64() & 0xFFF0;
                    if (cmd == NativeWin32.SC_SIZE || cmd == NativeWin32.SC_MAXIMIZE) {
                        handled = true;
                        return IntPtr.Zero;
                    }
                    break;
                }
            }
            return IntPtr.Zero;
        }

        // Fallback for WMs that resize with SWP_NOSENDCHANGING (no WM_WINDOWPOSCHANGING): snap back asynchronously.
        private void QueueEnforceSize() {
            if (enforcing || enforceQueued || hwnd == IntPtr.Zero) return;
            enforceQueued = true;
            Dispatcher.BeginInvoke(DispatcherPriority.Normal, new Action(EnforceSize));
        }

        private void EnforceSize() {
            enforceQueued = false;
            if (hwnd == IntPtr.Zero || NativeWin32.IsIconic(hwnd)) return;
            enforcing = true;
            try {
                if (NativeWin32.IsZoomed(hwnd)) NativeWin32.ShowWindow(hwnd, NativeWin32.SW_RESTORE);
                NativeWin32.RECT r;
                if (NativeWin32.GetWindowRect(hwnd, out r)) {
                    int cw = r.Right - r.Left;
                    int ch = r.Bottom - r.Top;
                    if (cw != physW || ch != physH) {
                        uint flags = NativeWin32.SWP_NOZORDER | NativeWin32.SWP_NOACTIVATE;
                        int tx = lastGoodX != int.MinValue ? lastGoodX : r.Left;
                        int ty = lastGoodY != int.MinValue ? lastGoodY : r.Top;
                        NativeWin32.SetWindowPos(hwnd, IntPtr.Zero, tx, ty, physW, physH, flags);
                    } else {
                        lastGoodX = r.Left;
                        lastGoodY = r.Top;
                    }
                }
            } finally {
                enforcing = false;
            }
        }

        // ---------------------------------------------------------------- chrome & hero

        private Grid BuildTitleBar() {
            var bar = new Grid { Background = Brushes.Transparent };
            bar.MouseLeftButtonDown += (s, e) => {
                if (e.ButtonState == MouseButtonState.Pressed) {
                    try { DragMove(); } catch { }
                }
            };

            var left = new StackPanel {
                Orientation = Orientation.Horizontal,
                VerticalAlignment = VerticalAlignment.Center,
                Margin = new Thickness(20, 4, 0, 0),
                IsHitTestVisible = false,
            };
            left.Children.Add(BuildAppIcon(20));
            left.Children.Add(Label("Soniva", 13.5, M3.OnSurface, FontWeights.SemiBold, new Thickness(10, 0, 8, 0)));
            left.Children.Add(Label("Setup · FORM " + payloadVer, 12, M3.OnSurfaceVariant, FontWeights.Normal, new Thickness(0)));

            var right = new StackPanel {
                Orientation = Orientation.Horizontal,
                HorizontalAlignment = HorizontalAlignment.Right,
                VerticalAlignment = VerticalAlignment.Center,
                Margin = new Thickness(0, 4, 12, 0),
            };
            right.Children.Add(MakeChromeButton("M3,8.5 L13,8.5", false, "最小化", () => WindowState = WindowState.Minimized));
            closeButton = MakeChromeButton("M4,4 L12,12 M12,4 L4,12", true, "閉じる", () => { if (!busy) Close(); });
            right.Children.Add(closeButton);

            bar.Children.Add(left);
            bar.Children.Add(right);
            return bar;
        }

        private FrameworkElement MakeChromeButton(string glyphData, bool isClose, string name, Action onClick) {
            var bg = new SolidColorBrush(M3.Alpha(M3.ErrorContainer, 0));
            var fg = new SolidColorBrush(M3.OnSurfaceVariant);
            var host = new Grid { Width = 40, Height = 32, Margin = new Thickness(4, 0, 0, 0) };
            host.Children.Add(new Border { CornerRadius = new CornerRadius(16), Background = bg });
            var layer = new Border {
                CornerRadius = new CornerRadius(16),
                Background = M3.Br(isClose ? M3.OnErrorContainer : M3.OnSurface),
                Opacity = 0,
            };
            host.Children.Add(layer);
            var canvas = new Canvas { Width = 16, Height = 16, HorizontalAlignment = HorizontalAlignment.Center, VerticalAlignment = VerticalAlignment.Center };
            canvas.Children.Add(new WPath {
                Data = Geometry.Parse(glyphData),
                Stroke = fg,
                StrokeThickness = isClose ? 1.3 : 1.1,
                StrokeStartLineCap = PenLineCap.Round,
                StrokeEndLineCap = PenLineCap.Round,
            });
            host.Children.Add(canvas);
            AutomationProperties.SetName(host, name);
            Wire(host, layer, null, null, onClick, hover => {
                if (!isClose) {
                    AnimateColor(fg, hover ? M3.OnSurface : M3.OnSurfaceVariant, 150);
                    return;
                }
                AnimateColor(bg, hover ? M3.ErrorContainer : M3.Alpha(M3.ErrorContainer, 0), 150);
                AnimateColor(fg, hover ? M3.OnErrorContainer : M3.OnSurfaceVariant, 150);
            });
            return host;
        }

        private static FrameworkElement BuildAppIcon(double size) {
            var canvas = new Canvas { Width = 72, Height = 72 };
            var shift = new TranslateTransform(-18, -18);
            canvas.Children.Add(new WPath { Data = Geometry.Parse(COOKIE_SVG), Fill = M3.Br(M3.BrandCookie), RenderTransform = shift });
            canvas.Children.Add(new WPath { Data = Geometry.Parse(PLAY_SVG), Fill = M3.Br(M3.BrandBackground), RenderTransform = shift });
            return new Border {
                Width = size,
                Height = size,
                CornerRadius = new CornerRadius(size * 0.22),
                Background = M3.Br(M3.BrandBackground),
                VerticalAlignment = VerticalAlignment.Center,
                Child = new Viewbox { Stretch = Stretch.Uniform, Child = canvas },
            };
        }

        private FrameworkElement BuildHero() {
            var host = new Grid { Width = 96, Height = 96, HorizontalAlignment = HorizontalAlignment.Center };
            var glow = new RadialGradientBrush();
            glow.GradientStops.Add(new GradientStop(M3.Alpha(M3.Primary, 0x52), 0.0));
            glow.GradientStops.Add(new GradientStop(M3.Alpha(M3.Primary, 0x1C), 0.45));
            glow.GradientStops.Add(new GradientStop(M3.Alpha(M3.Primary, 0x00), 1.0));
            glow.Freeze();
            heroGlow = new Ellipse { Width = 230, Height = 230, Margin = new Thickness(-67), Fill = glow, IsHitTestVisible = false };
            host.Children.Add(heroGlow);

            var tile = BuildAppIcon(96);
            tile.RenderTransformOrigin = new Point(0.5, 0.5);
            tile.RenderTransform = heroScale;
            host.Children.Add(tile);

            badge = new Border {
                Width = 40,
                Height = 40,
                CornerRadius = new CornerRadius(20),
                BorderThickness = new Thickness(3),
                BorderBrush = M3.Br(M3.Surface),
                HorizontalAlignment = HorizontalAlignment.Right,
                VerticalAlignment = VerticalAlignment.Bottom,
                Margin = new Thickness(0, 0, -12, -12),
                RenderTransformOrigin = new Point(0.5, 0.5),
                RenderTransform = badgeScale,
                Visibility = Visibility.Hidden,
            };
            host.Children.Add(badge);
            return host;
        }

        private void StartAmbient() {
            var breathe = new DoubleAnimation(1.0, 1.035, TimeSpan.FromSeconds(3.2)) {
                AutoReverse = true,
                RepeatBehavior = RepeatBehavior.Forever,
                EasingFunction = new SineEase { EasingMode = EasingMode.EaseInOut },
            };
            heroScale.BeginAnimation(ScaleTransform.ScaleXProperty, breathe);
            heroScale.BeginAnimation(ScaleTransform.ScaleYProperty, breathe);
            heroGlow.BeginAnimation(UIElement.OpacityProperty, new DoubleAnimation(0.7, 1.0, TimeSpan.FromSeconds(3.2)) {
                AutoReverse = true,
                RepeatBehavior = RepeatBehavior.Forever,
                EasingFunction = new SineEase { EasingMode = EasingMode.EaseInOut },
            });
        }

        // kind: 0 = none, 1 = success check (draws in), 2 = error
        private void SetBadge(int kind) {
            if (kind == 0) {
                badge.Visibility = Visibility.Hidden;
                return;
            }
            badge.Background = M3.Br(kind == 1 ? M3.PrimaryContainer : M3.ErrorContainer);
            var glyph = new WPath {
                Data = Geometry.Parse(kind == 1 ? "M7,12.5 L10.5,16 L17,9" : "M12,7 L12,12.6 M12,16.4 L12,16.5"),
                Stroke = M3.Br(kind == 1 ? M3.OnPrimaryContainer : M3.OnErrorContainer),
                StrokeThickness = 2.4,
                StrokeStartLineCap = PenLineCap.Round,
                StrokeEndLineCap = PenLineCap.Round,
                StrokeLineJoin = PenLineJoin.Round,
            };
            var canvas = new Canvas { Width = 24, Height = 24 };
            canvas.Children.Add(glyph);
            badge.Child = new Viewbox { Width = 24, Height = 24, Child = canvas };
            badge.Visibility = Visibility.Visible;
            var pop = new DoubleAnimation(0, 1, TimeSpan.FromMilliseconds(420)) {
                EasingFunction = new BackEase { Amplitude = 0.45, EasingMode = EasingMode.EaseOut },
                BeginTime = TimeSpan.FromMilliseconds(120),
            };
            badgeScale.BeginAnimation(ScaleTransform.ScaleXProperty, pop);
            badgeScale.BeginAnimation(ScaleTransform.ScaleYProperty, pop);
            if (kind == 1) {
                // Path length ≈ 14.5px = 6 stroke widths; dash 7 + gap 7 hides it fully at offset 7.
                glyph.StrokeDashArray = new DoubleCollection { 7, 7 };
                glyph.StrokeDashOffset = 7;
                glyph.BeginAnimation(Shape.StrokeDashOffsetProperty, Spline(0, 480, M3.EmphDecel, 300));
            }
        }

        // ---------------------------------------------------------------- views

        private FrameworkElement BuildMainView() {
            bool installed = installedVer != null;
            int cmp = installed ? FormVersion.Compare(payloadVer, installedVer) : 1;
            string eyebrow, headline, sub, primaryLabel, primaryIcon, busyTitle, doneTitle;
            if (!installed) {
                eyebrow = "新規インストール";
                headline = "Soniva をインストール";
                sub = "管理者権限なしで、ユーザーフォルダーにインストールします。\nインストール後すぐに使い始められます。";
                primaryLabel = "インストール";
                primaryIcon = ICON_DOWNLOAD;
                busyTitle = "インストールしています";
                doneTitle = "インストールが完了しました";
            } else if (cmp > 0) {
                eyebrow = "アップデート";
                headline = "新しいバージョンに更新できます";
                sub = "設定やアカウントを保持したまま更新するか、\nアンインストールできます。";
                primaryLabel = "アップデート";
                primaryIcon = ICON_REFRESH;
                busyTitle = "アップデートしています";
                doneTitle = "アップデートが完了しました";
            } else if (cmp < 0) {
                eyebrow = "ダウングレード";
                headline = "以前のバージョンに戻せます";
                sub = "設定やアカウントを保持したままダウングレードするか、\nアンインストールできます。";
                primaryLabel = "ダウングレード";
                primaryIcon = ICON_HISTORY;
                busyTitle = "ダウングレードしています";
                doneTitle = "ダウングレードが完了しました";
            } else {
                eyebrow = "インストール済み";
                headline = "Soniva はインストール済みです";
                sub = "設定やアカウントを保持したまま更新・修復するか、\nアンインストールできます。";
                primaryLabel = "上書き更新・修復";
                primaryIcon = ICON_REFRESH;
                busyTitle = "更新・修復しています";
                doneTitle = "更新・修復が完了しました";
            }

            var stack = ViewHeader(eyebrow, M3.Primary, headline, sub);

            var card = new Border {
                Width = 520,
                CornerRadius = new CornerRadius(20),
                Background = M3.Br(M3.SurfaceContainerHigh),
                Padding = new Thickness(24, 14, 24, 14),
                HorizontalAlignment = HorizontalAlignment.Center,
            };
            var cols = new Grid();
            cols.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
            cols.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1) });
            cols.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
            Color pkgColor = !installed || cmp == 0 ? M3.OnSurface : (cmp > 0 ? M3.Primary : M3.Tertiary);
            var leftCol = VersionColumn("現在のバージョン", installed ? "FORM " + installedVer : "未インストール", installed ? M3.OnSurface : M3.OnSurfaceVariant, installed);
            var rightCol = VersionColumn("パッケージバージョン", "FORM " + payloadVer, pkgColor, true);
            rightCol.Margin = new Thickness(24, 0, 0, 0);
            var divider = new Border { Background = M3.Br(M3.OutlineVariant), Margin = new Thickness(0, 2, 0, 2) };
            Grid.SetColumn(divider, 1);
            Grid.SetColumn(rightCol, 2);
            cols.Children.Add(leftCol);
            cols.Children.Add(divider);
            cols.Children.Add(rightCol);
            card.Child = cols;
            stack.Children.Add(card);

            var btnRow = new StackPanel {
                Orientation = Orientation.Horizontal,
                HorizontalAlignment = HorizontalAlignment.Center,
                Margin = new Thickness(0, 22, 0, 0),
            };
            if (installed) {
                var un = MakeButton("アンインストール", ICON_TRASH, BtnKind.Tonal, 176, () => ShowView(BuildUninstallView(true)));
                un.Margin = new Thickness(0, 0, 12, 0);
                btnRow.Children.Add(un);
            }
            btnRow.Children.Add(MakeButton(primaryLabel, primaryIcon, BtnKind.Filled, installed ? 220 : 240,
                () => RunInstallFlow(busyTitle, doneTitle)));
            stack.Children.Add(btnRow);
            stack.Children.Add(MakeShortcutSwitch());
            return stack;
        }

        private FrameworkElement BuildUninstallView(bool allowBack) {
            var stack = ViewHeader("アンインストール", M3.Error, "Soniva をアンインストールしますか？",
                "アプリ本体とショートカットを削除します。\nユーザーデータを残すかどうかを選んでください。");

            var row = new StackPanel { Orientation = Orientation.Horizontal, HorizontalAlignment = HorizontalAlignment.Center };
            ChoiceCard keep = null, purge = null;
            Action refresh = () => {
                keep.SetSelected(!purgeUserData);
                purge.SetSelected(purgeUserData);
            };
            keep = MakeChoiceCard("データを残す（推奨）", "設定・アカウント・セットリストを保持", () => { purgeUserData = false; refresh(); });
            purge = MakeChoiceCard("すべてのデータを削除", "設定とキャッシュも完全に消去", () => { purgeUserData = true; refresh(); });
            keep.Root.Margin = new Thickness(0, 0, 12, 0);
            row.Children.Add(keep.Root);
            row.Children.Add(purge.Root);
            stack.Children.Add(row);
            refresh();

            var btnRow = new StackPanel {
                Orientation = Orientation.Horizontal,
                HorizontalAlignment = HorizontalAlignment.Center,
                Margin = new Thickness(0, 24, 0, 0),
            };
            if (allowBack) {
                var back = MakeButton("戻る", ICON_BACK, BtnKind.Tonal, 132, () => ShowView(BuildMainView()));
                back.Margin = new Thickness(0, 0, 12, 0);
                btnRow.Children.Add(back);
            }
            btnRow.Children.Add(MakeButton("アンインストール", ICON_TRASH, BtnKind.Danger, 216, RunUninstallFlow));
            stack.Children.Add(btnRow);
            return stack;
        }

        private FrameworkElement BuildProgressView(string eyebrow, string title, out TextBlock status, out TextBlock pct, out M3LinearProgress bar) {
            var stack = ViewHeader(eyebrow, M3.Primary, title, null);
            status = Label("準備しています…", 14, M3.OnSurfaceVariant, FontWeights.Normal, new Thickness(0, 0, 0, 24));
            status.HorizontalAlignment = HorizontalAlignment.Center;
            stack.Children.Add(status);

            bar = new M3LinearProgress { Width = 460, Height = 4, HorizontalAlignment = HorizontalAlignment.Center };
            bar.SetIndeterminate(true);
            stack.Children.Add(bar);

            pct = Label("", 12, M3.OnSurfaceVariant, FontWeights.Normal, new Thickness(0, 10, 0, 0));
            pct.FontFamily = MONO_FONT;
            pct.Width = 460;
            pct.TextAlignment = TextAlignment.Right;
            pct.HorizontalAlignment = HorizontalAlignment.Center;
            stack.Children.Add(pct);
            return stack;
        }

        private FrameworkElement BuildDoneView(string title, string sub, bool offerLaunch) {
            var stack = ViewHeader("完了", M3.Primary, title, sub);
            var row = new StackPanel { Orientation = Orientation.Horizontal, HorizontalAlignment = HorizontalAlignment.Center, Margin = new Thickness(0, 4, 0, 0) };
            if (offerLaunch) {
                var close = MakeButton("閉じる", null, BtnKind.Tonal, 132, Close);
                close.Margin = new Thickness(0, 0, 12, 0);
                row.Children.Add(close);
                row.Children.Add(MakeButton("Soniva を起動", ICON_PLAY, BtnKind.Filled, 200, () => {
                    InstallerCore.LaunchInstalledApp();
                    Close();
                }));
            } else {
                row.Children.Add(MakeButton("閉じる", ICON_CHECK, BtnKind.Filled, 168, Close));
            }
            stack.Children.Add(row);
            return stack;
        }

        private FrameworkElement BuildErrorView(string message) {
            var stack = ViewHeader("エラー", M3.Error, "処理を完了できませんでした", null);
            var msg = Label(message, 13, M3.OnSurfaceVariant, FontWeights.Normal, new Thickness(0, 0, 0, 24));
            msg.MaxWidth = 500;
            msg.MaxHeight = 60;
            msg.TextWrapping = TextWrapping.Wrap;
            msg.TextTrimming = TextTrimming.CharacterEllipsis;
            msg.TextAlignment = TextAlignment.Center;
            msg.HorizontalAlignment = HorizontalAlignment.Center;
            msg.ToolTip = message;
            stack.Children.Add(msg);
            stack.Children.Add(MakeButton("閉じる", null, BtnKind.Tonal, 150, Close));
            return stack;
        }

        private StackPanel ViewHeader(string eyebrow, Color eyebrowColor, string headline, string sub) {
            var stack = new StackPanel { HorizontalAlignment = HorizontalAlignment.Center };
            var eb = Label(eyebrow, 12, eyebrowColor, FontWeights.SemiBold, new Thickness(0));
            eb.HorizontalAlignment = HorizontalAlignment.Center;
            stack.Children.Add(eb);
            var hl = Label(headline, 26, M3.OnSurface, FontWeights.Bold, new Thickness(0, 4, 0, 8));
            hl.HorizontalAlignment = HorizontalAlignment.Center;
            stack.Children.Add(hl);
            if (sub != null) {
                var sb = Label(sub, 14, M3.OnSurfaceVariant, FontWeights.Normal, new Thickness(0, 0, 0, 20));
                sb.LineHeight = 21;
                sb.TextAlignment = TextAlignment.Center;
                sb.HorizontalAlignment = HorizontalAlignment.Center;
                stack.Children.Add(sb);
            }
            return stack;
        }

        private static StackPanel VersionColumn(string label, string value, Color valueColor, bool mono) {
            var col = new StackPanel();
            col.Children.Add(Label(label, 12, M3.OnSurfaceVariant, FontWeights.Normal, new Thickness(0)));
            var v = Label(value, 15, valueColor, FontWeights.SemiBold, new Thickness(0, 4, 0, 0));
            if (mono) v.FontFamily = MONO_FONT;
            col.Children.Add(v);
            return col;
        }

        private static TextBlock Label(string text, double size, Color fg, FontWeight weight, Thickness margin) {
            return new TextBlock {
                Text = text,
                FontSize = size,
                Foreground = M3.Br(fg),
                FontWeight = weight,
                Margin = margin,
                VerticalAlignment = VerticalAlignment.Center,
            };
        }

        // ---------------------------------------------------------------- flows

        private void SetBusy(bool on) {
            busy = on;
            closeButton.IsEnabled = !on;
            closeButton.Opacity = on ? 0.38 : 1.0;
        }

        private void RunInstallFlow(string busyTitle, string doneTitle) {
            SetBusy(true);
            SetBadge(0);
            TextBlock statusTxt, pctTxt;
            M3LinearProgress bar;
            ShowView(BuildProgressView("FORM " + payloadVer, busyTitle, out statusTxt, out pctTxt, out bar));
            bool shortcut = createDesktopShortcut;
            Task.Run(() => {
                try {
                    InstallerCore.InstallOrReplace(shortcut, relaunch: false, progress: (p, m) =>
                        Dispatcher.BeginInvoke(new Action(() => UpdateProgress(bar, statusTxt, pctTxt, p, m))));
                    Dispatcher.BeginInvoke(new Action(() => After(550, () => {
                        SetBusy(false);
                        SetBadge(1);
                        ShowView(BuildDoneView(doneTitle, "Soniva FORM " + payloadVer + " を使う準備ができました。", true));
                    })));
                } catch (Exception ex) {
                    Dispatcher.BeginInvoke(new Action(() => ShowError(ex.Message)));
                }
            });
        }

        private void RunUninstallFlow() {
            SetBusy(true);
            SetBadge(0);
            TextBlock statusTxt, pctTxt;
            M3LinearProgress bar;
            ShowView(BuildProgressView("アンインストール", "アンインストールしています", out statusTxt, out pctTxt, out bar));
            bool purge = purgeUserData;
            Task.Run(() => {
                try {
                    InstallerCore.Uninstall(purge, (p, m) =>
                        Dispatcher.BeginInvoke(new Action(() => UpdateProgress(bar, statusTxt, pctTxt, p, m))));
                    Dispatcher.BeginInvoke(new Action(() => After(550, () => {
                        SetBusy(false);
                        SetBadge(1);
                        ShowView(BuildDoneView("アンインストールが完了しました", purge
                            ? "Soniva とすべてのデータをこの PC から削除しました。"
                            : "Soniva をこの PC から削除しました。\n設定やアカウントのデータは残っています。", false));
                    })));
                } catch (Exception ex) {
                    Dispatcher.BeginInvoke(new Action(() => ShowError(ex.Message)));
                }
            });
        }

        private void ShowError(string message) {
            SetBusy(false);
            SetBadge(2);
            ShowView(BuildErrorView(message));
        }

        private static void UpdateProgress(M3LinearProgress bar, TextBlock status, TextBlock pctTxt, int pct, string msg) {
            int c = Math.Max(0, Math.Min(100, pct));
            status.Text = msg;
            // Stay indeterminate while preparing / closing a running Soniva; switch once real work starts.
            if (bar.Indeterminate && c >= 20) bar.SetIndeterminate(false);
            bar.BeginAnimation(M3LinearProgress.ValueProperty, Spline(c / 100.0, 450, M3.EmphDecel, 0));
            pctTxt.Text = bar.Indeterminate ? "" : c + "%";
        }

        private void After(int ms, Action a) {
            var t = new DispatcherTimer(DispatcherPriority.Normal, Dispatcher) { Interval = TimeSpan.FromMilliseconds(ms) };
            t.Tick += (s, e) => { t.Stop(); a(); };
            t.Start();
        }

        // ---------------------------------------------------------------- M3 components

        private FrameworkElement MakeButton(string label, string icon, BtnKind kind, double width, Action onClick) {
            Color bg = kind == BtnKind.Filled ? M3.Primary : kind == BtnKind.Danger ? M3.Error : M3.SecondaryContainer;
            Color fg = kind == BtnKind.Filled ? M3.OnPrimary : kind == BtnKind.Danger ? M3.OnError : M3.OnSecondaryContainer;
            var scale = new ScaleTransform(1, 1);
            var host = new Grid {
                Width = width,
                Height = 48,
                RenderTransformOrigin = new Point(0.5, 0.5),
                RenderTransform = scale,
            };
            var ring = new Border {
                CornerRadius = new CornerRadius(29),
                Margin = new Thickness(-5),
                BorderThickness = new Thickness(3),
                BorderBrush = M3.Br(M3.Secondary),
                Opacity = 0,
                IsHitTestVisible = false,
            };
            host.Children.Add(ring);
            host.Children.Add(new Border { CornerRadius = new CornerRadius(24), Background = M3.Br(bg) });
            var layer = new Border { CornerRadius = new CornerRadius(24), Background = M3.Br(fg), Opacity = 0 };
            host.Children.Add(layer);
            var content = new StackPanel {
                Orientation = Orientation.Horizontal,
                HorizontalAlignment = HorizontalAlignment.Center,
                VerticalAlignment = VerticalAlignment.Center,
                IsHitTestVisible = false,
            };
            if (icon != null) {
                var ic = SvgIcon(icon, 18, M3.Br(fg));
                ic.Margin = new Thickness(0, 0, 8, 0);
                content.Children.Add(ic);
            }
            content.Children.Add(Label(label, 14, fg, FontWeights.SemiBold, new Thickness(0, 0, 0, 1)));
            host.Children.Add(content);
            AutomationProperties.SetName(host, label);
            Wire(host, layer, scale, ring, onClick, null);
            return host;
        }

        private ChoiceCard MakeChoiceCard(string title, string sub, Action onSelect) {
            var bodyBg = new SolidColorBrush(M3.SurfaceContainerLow);
            var bodyBorder = new SolidColorBrush(M3.OutlineVariant);
            var titleFg = new SolidColorBrush(M3.OnSurface);
            var subFg = new SolidColorBrush(M3.OnSurfaceVariant);
            var radioStroke = new SolidColorBrush(M3.OnSurfaceVariant);
            var dotScale = new ScaleTransform(0, 0);

            var host = new Grid { Width = 254 };
            var ring = new Border {
                CornerRadius = new CornerRadius(21),
                Margin = new Thickness(-5),
                BorderThickness = new Thickness(3),
                BorderBrush = M3.Br(M3.Secondary),
                Opacity = 0,
                IsHitTestVisible = false,
            };
            var body = new Border {
                CornerRadius = new CornerRadius(16),
                Background = bodyBg,
                BorderBrush = bodyBorder,
                BorderThickness = new Thickness(1),
            };
            var layer = new Border { CornerRadius = new CornerRadius(16), Background = M3.Br(M3.OnSurface), Opacity = 0 };

            var inner = new Grid { Margin = new Thickness(16, 14, 16, 14), IsHitTestVisible = false };
            inner.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
            inner.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
            var radio = new Grid { Width = 20, Height = 20, VerticalAlignment = VerticalAlignment.Top, Margin = new Thickness(0, 1, 12, 0) };
            radio.Children.Add(new Ellipse { Stroke = radioStroke, StrokeThickness = 2 });
            radio.Children.Add(new Ellipse {
                Width = 10, Height = 10, Fill = M3.Br(M3.Primary),
                RenderTransformOrigin = new Point(0.5, 0.5), RenderTransform = dotScale,
            });
            var texts = new StackPanel();
            texts.Children.Add(new TextBlock { Text = title, FontSize = 13.5, FontWeight = FontWeights.SemiBold, Foreground = titleFg });
            texts.Children.Add(new TextBlock { Text = sub, FontSize = 12, Foreground = subFg, Margin = new Thickness(0, 3, 0, 0) });
            Grid.SetColumn(texts, 1);
            inner.Children.Add(radio);
            inner.Children.Add(texts);

            host.Children.Add(ring);
            host.Children.Add(body);
            host.Children.Add(layer);
            host.Children.Add(inner);
            AutomationProperties.SetName(host, title);
            Wire(host, layer, null, ring, onSelect, null);

            return new ChoiceCard {
                Root = host,
                SetSelected = on => {
                    AnimateColor(bodyBg, on ? M3.PrimaryContainer : M3.SurfaceContainerLow, 220);
                    AnimateColor(bodyBorder, on ? M3.Primary : M3.OutlineVariant, 220);
                    AnimateColor(titleFg, on ? M3.OnPrimaryContainer : M3.OnSurface, 220);
                    AnimateColor(subFg, on ? M3.OnPrimaryContainer : M3.OnSurfaceVariant, 220);
                    AnimateColor(radioStroke, on ? M3.Primary : M3.OnSurfaceVariant, 220);
                    body.BorderThickness = new Thickness(on ? 2 : 1);
                    var dot = new DoubleAnimation(on ? 1 : 0, TimeSpan.FromMilliseconds(on ? 320 : 160)) {
                        EasingFunction = on ? (IEasingFunction)new BackEase { Amplitude = 0.5, EasingMode = EasingMode.EaseOut }
                                            : new CubicEase { EasingMode = EasingMode.EaseIn },
                    };
                    dotScale.BeginAnimation(ScaleTransform.ScaleXProperty, dot);
                    dotScale.BeginAnimation(ScaleTransform.ScaleYProperty, dot);
                },
            };
        }

        private FrameworkElement MakeShortcutSwitch() {
            const string text = "デスクトップにショートカットを作成";
            var row = new Grid {
                HorizontalAlignment = HorizontalAlignment.Center,
                Margin = new Thickness(0, 14, 0, 0),
                Background = Brushes.Transparent,
            };
            row.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
            row.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
            row.Children.Add(Label(text, 13, M3.OnSurfaceVariant, FontWeights.Normal, new Thickness(0, 0, 14, 1)));

            var trackBg = new SolidColorBrush(M3.SurfaceContainerHighest);
            var trackBorder = new SolidColorBrush(M3.Outline);
            var thumbFill = new SolidColorBrush(M3.Outline);
            var haloFill = new SolidColorBrush(M3.OnSurface);
            var move = new TranslateTransform(-10, 0);

            var sw = new Grid { Width = 52, Height = 32 };
            Grid.SetColumn(sw, 1);
            var ring = new Border {
                CornerRadius = new CornerRadius(21),
                Margin = new Thickness(-5),
                BorderThickness = new Thickness(3),
                BorderBrush = M3.Br(M3.Secondary),
                Opacity = 0,
                IsHitTestVisible = false,
            };
            var track = new Border { CornerRadius = new CornerRadius(16), BorderThickness = new Thickness(2), Background = trackBg, BorderBrush = trackBorder };
            var halo = new Ellipse {
                Width = 40, Height = 40, Margin = new Thickness(0, -4, 0, -4), Fill = haloFill, Opacity = 0,
                HorizontalAlignment = HorizontalAlignment.Center, VerticalAlignment = VerticalAlignment.Center,
                RenderTransform = move, IsHitTestVisible = false,
            };
            var thumb = new Ellipse {
                Width = 16, Height = 16, Fill = thumbFill,
                HorizontalAlignment = HorizontalAlignment.Center, VerticalAlignment = VerticalAlignment.Center,
                RenderTransform = move,
            };
            var check = SvgIcon(ICON_CHECK, 16, M3.Br(M3.OnPrimaryContainer));
            check.HorizontalAlignment = HorizontalAlignment.Center;
            check.RenderTransform = move;
            check.Opacity = 0;
            sw.Children.Add(ring);
            sw.Children.Add(track);
            sw.Children.Add(halo);
            sw.Children.Add(thumb);
            sw.Children.Add(check);
            row.Children.Add(sw);

            Action<int> apply = ms => {
                bool on = createDesktopShortcut;
                AnimateColor(trackBg, on ? M3.Primary : M3.SurfaceContainerHighest, ms);
                AnimateColor(trackBorder, on ? M3.Primary : M3.Outline, ms);
                AnimateColor(thumbFill, on ? M3.OnPrimary : M3.Outline, ms);
                AnimateColor(haloFill, on ? M3.Primary : M3.OnSurface, ms);
                thumb.BeginAnimation(FrameworkElement.WidthProperty, Spline(on ? 24 : 16, ms, M3.EmphDecel, 0));
                thumb.BeginAnimation(FrameworkElement.HeightProperty, Spline(on ? 24 : 16, ms, M3.EmphDecel, 0));
                move.BeginAnimation(TranslateTransform.XProperty, Spline(on ? 10 : -10, ms, M3.EmphDecel, 0));
                check.BeginAnimation(UIElement.OpacityProperty, Spline(on ? 1 : 0, ms, M3.Standard, 0));
            };
            apply(0);
            AutomationProperties.SetName(row, text);
            Wire(row, halo, null, ring, () => { createDesktopShortcut = !createDesktopShortcut; apply(300); }, null);
            return row;
        }

        // Hover 8% / press 12% state layer, press scale 0.96 with spring-back, keyboard Enter/Space, focus ring.
        private static void Wire(FrameworkElement host, UIElement layer, ScaleTransform scale, UIElement ring, Action onClick, Action<bool> onHover) {
            host.Focusable = true;
            host.FocusVisualStyle = null;
            host.Cursor = Cursors.Hand;
            bool pressed = false;
            Action release = () => {
                if (scale == null) return;
                var spring = new DoubleAnimation(1.0, TimeSpan.FromMilliseconds(360)) {
                    EasingFunction = new BackEase { Amplitude = 0.9, EasingMode = EasingMode.EaseOut },
                };
                scale.BeginAnimation(ScaleTransform.ScaleXProperty, spring);
                scale.BeginAnimation(ScaleTransform.ScaleYProperty, spring);
            };
            host.MouseEnter += (s, e) => {
                Fade(layer, pressed ? 0.12 : 0.08, 150);
                if (onHover != null) onHover(true);
            };
            host.MouseLeave += (s, e) => {
                if (!pressed) Fade(layer, 0, 200);
                if (onHover != null) onHover(false);
            };
            host.MouseLeftButtonDown += (s, e) => {
                e.Handled = true;
                pressed = true;
                host.CaptureMouse();
                Fade(layer, 0.12, 90);
                if (scale != null) {
                    var down = Spline(0.96, 140, M3.Standard, 0);
                    scale.BeginAnimation(ScaleTransform.ScaleXProperty, down);
                    scale.BeginAnimation(ScaleTransform.ScaleYProperty, down);
                }
            };
            host.LostMouseCapture += (s, e) => {
                if (!pressed) return;
                pressed = false;
                Fade(layer, 0, 200);
                release();
            };
            host.MouseLeftButtonUp += (s, e) => {
                if (!pressed) return;
                e.Handled = true;
                pressed = false;
                Point p = e.GetPosition(host);
                bool inside = p.X >= 0 && p.Y >= 0 && p.X <= host.ActualWidth && p.Y <= host.ActualHeight;
                host.ReleaseMouseCapture();
                Fade(layer, inside ? 0.08 : 0, 200);
                release();
                if (inside) onClick();
            };
            host.KeyDown += (s, e) => {
                if (e.Key == Key.Enter || e.Key == Key.Space) {
                    e.Handled = true;
                    onClick();
                }
            };
            if (ring != null) {
                host.GotKeyboardFocus += (s, e) => { if (InputManager.Current.MostRecentInputDevice is KeyboardDevice) Fade(ring, 1, 150); };
                host.LostKeyboardFocus += (s, e) => Fade(ring, 0, 150);
            }
        }

        // ---------------------------------------------------------------- motion

        // Enter: fade + 24px slide-up + scale 0.96→1 (emphasized decelerate, 400ms).
        // Exit: fade + slide up (emphasized accelerate, 200ms). Stage height glides to the new view.
        private void ShowView(FrameworkElement next) {
            var old = currentView;
            currentView = next;
            if (old != null) {
                old.IsHitTestVisible = false;
                var fade = Spline(0, 200, M3.EmphAccel, 0);
                fade.Completed += (s, e) => stageHost.Children.Remove(old);
                old.BeginAnimation(UIElement.OpacityProperty, fade);
                var og = old.RenderTransform as TransformGroup;
                if (og != null) og.Children[1].BeginAnimation(TranslateTransform.YProperty, Spline(-12, 200, M3.EmphAccel, 0));
            }

            var sc = new ScaleTransform(0.96, 0.96);
            var tr = new TranslateTransform(0, 24);
            var tg = new TransformGroup();
            tg.Children.Add(sc);
            tg.Children.Add(tr);
            next.VerticalAlignment = VerticalAlignment.Top;
            next.HorizontalAlignment = HorizontalAlignment.Center;
            next.RenderTransformOrigin = new Point(0.5, 0.5);
            next.RenderTransform = tg;
            next.Opacity = 0;
            stageHost.Children.Add(next);

            next.Measure(new Size(stageHost.Width, double.PositiveInfinity));
            double h = next.DesiredSize.Height;
            if (old == null) stageHost.Height = h;
            else stageHost.BeginAnimation(FrameworkElement.HeightProperty, Spline(h, 400, M3.EmphDecel, 0));

            int delay = old == null ? 60 : 110;
            next.BeginAnimation(UIElement.OpacityProperty, Spline(1, 320, M3.EmphDecel, delay));
            sc.BeginAnimation(ScaleTransform.ScaleXProperty, Spline(1, 400, M3.EmphDecel, delay));
            sc.BeginAnimation(ScaleTransform.ScaleYProperty, Spline(1, 400, M3.EmphDecel, delay));
            tr.BeginAnimation(TranslateTransform.YProperty, Spline(0, 400, M3.EmphDecel, delay));
        }

        private static DoubleAnimationUsingKeyFrames Spline(double to, int ms, KeySpline curve, int beginMs) {
            var a = new DoubleAnimationUsingKeyFrames { BeginTime = TimeSpan.FromMilliseconds(beginMs) };
            a.KeyFrames.Add(new SplineDoubleKeyFrame(to, KeyTime.FromTimeSpan(TimeSpan.FromMilliseconds(ms)), curve));
            return a;
        }

        private static void Fade(UIElement el, double to, int ms) {
            el.BeginAnimation(UIElement.OpacityProperty, new DoubleAnimation(to, TimeSpan.FromMilliseconds(ms)) {
                EasingFunction = new CubicEase { EasingMode = EasingMode.EaseOut },
            });
        }

        private static void AnimateColor(SolidColorBrush brush, Color target, int ms) {
            brush.BeginAnimation(SolidColorBrush.ColorProperty, new ColorAnimation(target, TimeSpan.FromMilliseconds(ms)) {
                EasingFunction = new CubicEase { EasingMode = EasingMode.EaseOut },
            });
        }

        private static Viewbox SvgIcon(string data, double size, Brush fill) {
            var c = new Canvas { Width = 24, Height = 24 };
            c.Children.Add(new WPath { Data = Geometry.Parse(data), Fill = fill });
            return new Viewbox { Width = size, Height = size, Child = c, VerticalAlignment = VerticalAlignment.Center };
        }
    }

    internal static class Program {
        [STAThread]
        public static int Main(string[] args) {
            try { NativeWin32.SetProcessDPIAware(); } catch { }
            bool silent = false, relaunch = false, uninstall = false, purge = false;
            foreach (var a in args) {
                var s = a.Trim().ToLowerInvariant();
                if (s == "/silent" || s == "--silent") silent = true;
                else if (s == "/relaunch" || s == "--relaunch") relaunch = true;
                else if (s == "/uninstall" || s == "--uninstall") uninstall = true;
                else if (s == "/purge-data" || s == "--purge-data") purge = true;
            }
            if (silent) {
                try {
                    if (uninstall) InstallerCore.Uninstall(purge, (p, m) => { });
                    else InstallerCore.InstallOrReplace(createDesktopShortcut: false, relaunch: relaunch, progress: (p, m) => { });
                    return 0;
                } catch (Exception ex) {
                    Console.Error.WriteLine(ex.Message);
                    return 1;
                }
            }
            var app = new Application();
            app.Run(new SetupWindow(uninstall));
            return 0;
        }
    }
}
