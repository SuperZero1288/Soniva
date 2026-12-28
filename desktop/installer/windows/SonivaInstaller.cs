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
using System.Windows.Controls;
using System.Windows.Input;
using System.Windows.Interop;
using System.Windows.Media;
using System.Windows.Media.Animation;
using System.Windows.Media.Effects;
using System.Windows.Shapes;
using Microsoft.Win32;
using IOPath = System.IO.Path;

// Completely custom GPU-accelerated WPF Windows Installer / Updater / Downgrader / Uninstaller for Soniva Desktop.
// Zero MSI, zero Inno Setup, zero external packages — compiles natively with Windows built-in csc.exe (.NET 4.x WPF).
// Guarantees:
//  - Strictly fixed 740x490 window immune to tiling window managers (GlazeWM / Komorebi / FancyZones / Win-Snap)
//    via WS_POPUP (no WS_THICKFRAME/WS_MAXIMIZEBOX) + WM_GETMINMAXINFO + WM_WINDOWPOSCHANGING + WM_SYSCOMMAND lock
//  - 100% custom top titlebar & minimize/close chrome + Windows 11 native DWM rounded corners & dark border
//  - Smooth 60fps GPU animations, spring hover/press buttons, animated progress & stage transitions
//  - Full install, overwrite update, downgrade (never blocked), uninstall (keep/purge data), and /silent /relaunch CLI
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
        public const int WS_CLIPCHILDREN = 0x02000000;
        public const int WS_EX_DLGMODALFRAME = 0x00000001;

        public const int WM_GETMINMAXINFO = 0x0024;
        public const int WM_WINDOWPOSCHANGING = 0x0046;
        public const int WM_SYSCOMMAND = 0x0112;
        public const int SC_SIZE = 0xF000;
        public const int SC_MAXIMIZE = 0xF030;
        public const uint SWP_NOSIZE = 0x0001;
        public const uint SWP_NOMOVE = 0x0002;
        public const uint SWP_NOZORDER = 0x0004;
        public const uint SWP_FRAMECHANGED = 0x0020;

        public const int DWMWA_USE_IMMERSIVE_DARK_MODE = 20;
        public const int DWMWA_WINDOW_CORNER_PREFERENCE = 33;
        public const int DWMWA_BORDER_COLOR = 34;
        public const int DWMWCP_ROUND = 2;

        [StructLayout(LayoutKind.Sequential)]
        public struct POINT { public int X; public int Y; }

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

        [DllImport("user32.dll", SetLastError = true)]
        public static extern int GetWindowLong(IntPtr hWnd, int nIndex);

        [DllImport("user32.dll", SetLastError = true)]
        public static extern int SetWindowLong(IntPtr hWnd, int nIndex, int dwNewLong);

        [DllImport("user32.dll", SetLastError = true)]
        public static extern bool SetWindowPos(IntPtr hWnd, IntPtr hWndInsertAfter, int X, int Y, int cx, int cy, uint uFlags);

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
                    if (resStream == null) throw new InvalidOperationException("インストーラーにアプリ本体が同梱されていません。");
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
                                progress(20 + (done * 60) / total, "パッケージを展開中 (" + done + " / " + total + ")…");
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
                progress(93, "ショートカットとシステム情報を登録中…");
                CreateShortcut(StartMenuLink, mainExe, dir, "Soniva Desktop Music Client");
                if (createDesktopShortcut) CreateShortcut(DesktopLink, mainExe, dir, "Soniva Desktop Music Client");
                RegisterUninstallKey(dir, mainExe, IOPath.Combine(dir, "Uninstall.exe"), ver);

                progress(100, "セットアップが完了しました");
                if (relaunch) LaunchInstalledApp();
            } finally {
                if (Directory.Exists(stageDir)) { try { Directory.Delete(stageDir, true); } catch { } }
            }
        }

        public static void Uninstall(bool purgeUserData, Action<int, string> progress) {
            progress(12, "起動中の Soniva を終了しています…");
            StopRunningSoniva(m => progress(24, m));

            progress(45, "ショートカットとシステム登録を削除しています…");
            TryDeleteFile(StartMenuLink);
            TryDeleteFile(DesktopLink);
            try { Registry.CurrentUser.DeleteSubKeyTree(UninstallRegPath, false); } catch { }

            if (purgeUserData) {
                progress(68, "ユーザーデータを削除しています…");
                TryDeleteDir(UserDataDir);
                TryDeleteDir(UserCacheDir);
            }

            progress(86, "アプリケーション本体を削除しています…");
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
            progress(100, "アンインストールが完了しました");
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

    internal sealed class SetupWindow : Window {
        private const double FIXED_W = 740.0;
        private const double FIXED_H = 490.0;

        // Exact Soniva scallop & play SVG paths (108x108 icon space)
        private const string SCALLOP_SVG =
            "M54,30 C57.5,30 59,33.5 62,35 C65,36.5 69,35 71,38 C73,41 71,44.5 72,48 C73,51.5 77,53.5 77,57 C77,60.5 73,62 71.5,65 C70,68 71.5,72 68.5,74 C65.5,76 62,73.5 58.5,74 C55,74.5 53,78 49.5,77.5 C46,77 45,72.5 42,70.5 C39,68.5 35,69 33.5,65.5 C32,62 35.5,59.5 35.5,56 C35.5,52.5 31.5,49.5 33,46 C34.5,42.5 38.5,42.5 40.5,39.5 C42.5,36.5 42,32.5 45.5,31 C49,29.5 50.5,30 54,30 Z";
        private const string PLAY_SVG =
            "M49,44 L49,66 C49,67.5 50.5,68.3 52,67.5 L66.5,56.6 C67.6,55.8 67.6,54.2 66.5,53.4 L52,42.5 C50.5,41.7 49,42.5 49,44 Z";
        private const string TRASH_SVG =
            "M6,19 C6,20.1 6.9,21 8,21 L16,21 C17.1,21 18,20.1 18,19 L18,9 C18,7.9 17.1,7 16,7 L8,7 C6.9,7 6,7.9 6,9 L6,19 Z M18,4 L15.5,4 L14.8,3.3 C14.6,3.1 14.3,3 14.1,3 L9.9,3 C9.7,3 9.4,3.1 9.2,3.3 L8.5,4 L6,4 C5.45,4 5,4.45 5,5 C5,5.55 5.45,6 6,6 L18,6 C18.55,6 19,5.55 19,5 C19,4.45 18.55,4 18,4 Z";
        private const string REFRESH_SVG =
            "M17.65,6.35 C16.2,4.9 14.21,4 12,4 C7.58,4 4.01,7.58 4.01,12 C4.01,16.42 7.58,20 12,20 C15.73,20 18.84,17.45 19.73,14 L17.65,14 C16.83,16.33 14.61,18 12,18 C8.69,18 6,15.31 6,12 C6,8.69 8.69,6 12,6 C13.66,6 15.14,6.69 16.22,7.78 L13,11 L20,11 L20,4 L17.65,6.35 Z";
        private const string DOWNLOAD_SVG =
            "M19,9 L15,9 L15,3 L9,3 L9,9 L5,9 L12,16 L19,9 Z M5,18 L5,20 L19,20 L19,18 L5,18 Z";
        private const string CHECK_SVG =
            "M9,16.17 L5.53,12.7 C5.14,12.31 4.51,12.31 4.12,12.7 C3.73,13.09 3.73,13.72 4.12,14.11 L8.3,18.29 C8.69,18.68 9.32,18.68 9.71,18.29 L20.29,7.71 C20.68,7.32 20.68,6.69 20.29,6.3 C19.9,5.91 19.27,5.91 18.88,6.3 L9,16.17 Z";

        private static readonly Brush BG_CANVAS = Solid(12, 12, 14);
        private static readonly Brush BG_CARD = Solid(20, 20, 24);
        private static readonly Brush BG_ICON_TILE = Solid(26, 26, 31);
        private static readonly Brush BG_BTN_SEC = Solid(30, 30, 36);
        private static readonly Brush BG_BTN_SEC_HOVER = Solid(40, 40, 48);
        private static readonly Brush BG_BTN_PRI = Solid(245, 245, 248);
        private static readonly Brush BG_BTN_PRI_HOVER = Solid(255, 255, 255);
        private static readonly Brush BORDER_SUBTLE = Solid(36, 36, 44);
        private static readonly Brush TXT_PRIMARY = Solid(246, 246, 250);
        private static readonly Brush TXT_SECONDARY = Solid(146, 146, 160);
        private static readonly Brush TXT_MUTED = Solid(116, 116, 130);
        private static readonly Brush ACCENT_VIOLET = Solid(156, 134, 248);
        private static readonly Brush ACCENT_DANGER = Solid(242, 108, 118);

        private static readonly FontFamily UI_FONT = new FontFamily("Segoe UI Variable, Yu Gothic UI, Meiryo UI, Segoe UI");
        private static readonly FontFamily MONO_FONT = new FontFamily("Cascadia Mono, Consolas, Segoe UI");

        private readonly bool startUninstall;
        private readonly string payloadVer = InstallerCore.PayloadVersion();
        private readonly string installedVer = InstallerCore.InstalledVersion();
        private bool createDesktopShortcut = true;
        private bool purgeUserData = false;
        private bool busy = false;

        private readonly Grid stageHost = new Grid();
        private readonly Border auraGlow;
        private readonly Border iconTile;
        private int physFixedW = (int)FIXED_W;
        private int physFixedH = (int)FIXED_H;

        public SetupWindow(bool forceUninstall) {
            startUninstall = forceUninstall || !InstallerCore.HasPayload();
            Title = "Soniva Setup";
            Width = FIXED_W;
            Height = FIXED_H;
            MinWidth = FIXED_W;
            MaxWidth = FIXED_W;
            MinHeight = FIXED_H;
            MaxHeight = FIXED_H;
            WindowStyle = WindowStyle.None;
            ResizeMode = ResizeMode.NoResize;
            WindowStartupLocation = WindowStartupLocation.CenterScreen;
            Background = BG_CANVAS;
            FontFamily = UI_FONT;
            TextOptions.SetTextFormattingMode(this, TextFormattingMode.Ideal);
            TextOptions.SetTextRenderingMode(this, TextRenderingMode.ClearType);

            var outer = new Border {
                Background = BG_CANVAS,
                BorderBrush = BORDER_SUBTLE,
                BorderThickness = new Thickness(1),
            };
            var root = new Grid();
            root.RowDefinitions.Add(new RowDefinition { Height = new GridLength(48) });
            root.RowDefinitions.Add(new RowDefinition { Height = new GridLength(1, GridUnitType.Star) });

            // Subtle top-center radial Material aura breathing gently behind the icon
            auraGlow = new Border {
                Width = 420,
                Height = 260,
                VerticalAlignment = VerticalAlignment.Top,
                HorizontalAlignment = HorizontalAlignment.Center,
                Margin = new Thickness(0, 12, 0, 0),
                IsHitTestVisible = false,
                Opacity = 0.14,
                Background = new RadialGradientBrush(
                    Color.FromArgb(140, 134, 108, 255),
                    Color.FromArgb(0, 12, 12, 14)
                ),
            };
            Grid.SetRowSpan(auraGlow, 2);
            root.Children.Add(auraGlow);

            // Custom frameless top chrome (draggable, custom minimize & close buttons)
            var titleBar = BuildTitleBar();
            Grid.SetRow(titleBar, 0);
            root.Children.Add(titleBar);

            // Center vertical stack: Floating Squircle Icon + animated stage container
            var centerWrap = new StackPanel {
                VerticalAlignment = VerticalAlignment.Center,
                HorizontalAlignment = HorizontalAlignment.Center,
                Margin = new Thickness(0, -14, 0, 0),
            };
            iconTile = BuildHeroIconTile();
            centerWrap.Children.Add(iconTile);
            stageHost.Margin = new Thickness(0, 18, 0, 0);
            centerWrap.Children.Add(stageHost);

            Grid.SetRow(centerWrap, 1);
            root.Children.Add(centerWrap);

            outer.Child = root;
            Content = outer;

            Loaded += (s, e) => {
                StartAmbientPulse();
                ShowView(startUninstall ? BuildUninstallConfirmView(allowBack: false) : BuildMainView(), animate: true);
            };
        }

        protected override void OnSourceInitialized(EventArgs e) {
            base.OnSourceInitialized(e);
            var helper = new WindowInteropHelper(this);
            IntPtr hwnd = helper.Handle;

            // Lock native Win32 style strictly to non-resizable popup so tiling WMs (GlazeWM / Komorebi / FancyZones) ignore resizing
            int style = NativeWin32.GetWindowLong(hwnd, NativeWin32.GWL_STYLE);
            style = (style & ~(NativeWin32.WS_CAPTION | NativeWin32.WS_THICKFRAME | NativeWin32.WS_MAXIMIZEBOX))
                | NativeWin32.WS_POPUP | NativeWin32.WS_MINIMIZEBOX | NativeWin32.WS_SYSMENU | NativeWin32.WS_CLIPCHILDREN;
            NativeWin32.SetWindowLong(hwnd, NativeWin32.GWL_STYLE, style);

            int ex = NativeWin32.GetWindowLong(hwnd, NativeWin32.GWL_EXSTYLE);
            NativeWin32.SetWindowLong(hwnd, NativeWin32.GWL_EXSTYLE, ex | NativeWin32.WS_EX_DLGMODALFRAME);

            // Windows 11 native DWM rounded corners + dark mode + crisp obsidian border
            int dark = 1;
            NativeWin32.DwmSetWindowAttribute(hwnd, NativeWin32.DWMWA_USE_IMMERSIVE_DARK_MODE, ref dark, sizeof(int));
            int corner = NativeWin32.DWMWCP_ROUND;
            NativeWin32.DwmSetWindowAttribute(hwnd, NativeWin32.DWMWA_WINDOW_CORNER_PREFERENCE, ref corner, sizeof(int));
            int borderBgr = 0x002C2424; // subtle dark slate hairline
            NativeWin32.DwmSetWindowAttribute(hwnd, NativeWin32.DWMWA_BORDER_COLOR, ref borderBgr, sizeof(int));

            var dpi = VisualTreeHelper.GetDpi(this);
            physFixedW = (int)Math.Round(FIXED_W * dpi.DpiScaleX);
            physFixedH = (int)Math.Round(FIXED_H * dpi.DpiScaleY);
            NativeWin32.SetWindowPos(hwnd, IntPtr.Zero, 0, 0, physFixedW, physFixedH,
                NativeWin32.SWP_NOMOVE | NativeWin32.SWP_NOZORDER | NativeWin32.SWP_FRAMECHANGED);

            var src = HwndSource.FromHwnd(hwnd);
            if (src != null) src.AddHook(WndProcHook);
        }

        private IntPtr WndProcHook(IntPtr hwnd, int msg, IntPtr wParam, IntPtr lParam, ref bool handled) {
            if (msg == NativeWin32.WM_GETMINMAXINFO) {
                var dpi = VisualTreeHelper.GetDpi(this);
                physFixedW = (int)Math.Round(FIXED_W * dpi.DpiScaleX);
                physFixedH = (int)Math.Round(FIXED_H * dpi.DpiScaleY);
                var mmi = (NativeWin32.MINMAXINFO)Marshal.PtrToStructure(lParam, typeof(NativeWin32.MINMAXINFO));
                mmi.ptMinTrackSize.X = physFixedW;
                mmi.ptMinTrackSize.Y = physFixedH;
                mmi.ptMaxTrackSize.X = physFixedW;
                mmi.ptMaxTrackSize.Y = physFixedH;
                mmi.ptMaxSize.X = physFixedW;
                mmi.ptMaxSize.Y = physFixedH;
                Marshal.StructureToPtr(mmi, lParam, true);
                handled = true;
                return IntPtr.Zero;
            }
            if (msg == NativeWin32.WM_WINDOWPOSCHANGING) {
                var wp = (NativeWin32.WINDOWPOS)Marshal.PtrToStructure(lParam, typeof(NativeWin32.WINDOWPOS));
                if ((wp.flags & NativeWin32.SWP_NOSIZE) == 0 && (wp.cx != physFixedW || wp.cy != physFixedH)) {
                    wp.cx = physFixedW;
                    wp.cy = physFixedH;
                    Marshal.StructureToPtr(wp, lParam, true);
                }
                return IntPtr.Zero;
            }
            if (msg == NativeWin32.WM_SYSCOMMAND) {
                int cmd = wParam.ToInt32() & 0xFFF0;
                if (cmd == NativeWin32.SC_SIZE || cmd == NativeWin32.SC_MAXIMIZE) {
                    handled = true;
                    return IntPtr.Zero;
                }
            }
            return IntPtr.Zero;
        }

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
                Margin = new Thickness(18, 0, 0, 0),
                IsHitTestVisible = false,
            };
            left.Children.Add(BuildSonivaLogoCanvas(20, TXT_PRIMARY, BG_CANVAS));
            left.Children.Add(new TextBlock {
                Text = "Soniva",
                Foreground = TXT_PRIMARY,
                FontSize = 13.5,
                FontWeight = FontWeights.Bold,
                VerticalAlignment = VerticalAlignment.Center,
                Margin = new Thickness(8, 0, 10, 0),
            });
            left.Children.Add(new TextBlock {
                Text = "Setup · FORM " + payloadVer,
                Foreground = TXT_MUTED,
                FontSize = 12,
                VerticalAlignment = VerticalAlignment.Center,
            });

            var right = new StackPanel {
                Orientation = Orientation.Horizontal,
                HorizontalAlignment = HorizontalAlignment.Right,
                VerticalAlignment = VerticalAlignment.Center,
                Margin = new Thickness(0, 0, 10, 0),
            };
            right.Children.Add(MakeChromeButton("—", isClose: false, onClick: () => WindowState = WindowState.Minimized));
            right.Children.Add(MakeChromeButton("✕", isClose: true, onClick: () => { if (!busy) Close(); }));

            bar.Children.Add(left);
            bar.Children.Add(right);
            return bar;
        }

        private UIElement MakeChromeButton(string glyph, bool isClose, Action onClick) {
            var bg = new SolidColorBrush(Colors.Transparent);
            var fg = new SolidColorBrush(Color.FromRgb(164, 164, 178));
            var b = new Border {
                Width = 36,
                Height = 30,
                CornerRadius = new CornerRadius(8),
                Background = bg,
                Cursor = Cursors.Hand,
                Margin = new Thickness(2, 0, 0, 0),
                Child = new TextBlock {
                    Text = glyph,
                    Foreground = fg,
                    FontSize = isClose ? 12.5 : 11,
                    HorizontalAlignment = HorizontalAlignment.Center,
                    VerticalAlignment = VerticalAlignment.Center,
                },
            };
            b.MouseEnter += (s, e) => {
                AnimateColor(bg, isClose ? Color.FromRgb(58, 28, 34) : Color.FromRgb(30, 30, 36), 140);
                AnimateColor(fg, isClose ? Color.FromRgb(255, 130, 138) : Colors.White, 140);
            };
            b.MouseLeave += (s, e) => {
                AnimateColor(bg, Colors.Transparent, 180);
                AnimateColor(fg, Color.FromRgb(164, 164, 178), 180);
            };
            b.MouseLeftButtonDown += (s, e) => { e.Handled = true; };
            b.MouseLeftButtonUp += (s, e) => { e.Handled = true; onClick(); };
            return b;
        }

        private Border BuildHeroIconTile() {
            var tile = new Border {
                Width = 72,
                Height = 72,
                CornerRadius = new CornerRadius(20),
                Background = BG_ICON_TILE,
                BorderBrush = BORDER_SUBTLE,
                BorderThickness = new Thickness(1),
                HorizontalAlignment = HorizontalAlignment.Center,
                RenderTransformOrigin = new Point(0.5, 0.5),
                RenderTransform = new ScaleTransform(1.0, 1.0),
                Child = BuildSonivaLogoCanvas(42, TXT_PRIMARY, BG_ICON_TILE),
            };
            return tile;
        }

        private static Viewbox BuildSonivaLogoCanvas(double size, Brush scallopFill, Brush playFill) {
            var c = new Canvas { Width = 56, Height = 56 };
            var g1 = Geometry.Parse(SCALLOP_SVG);
            var g2 = Geometry.Parse(PLAY_SVG);
            var p1 = new System.Windows.Shapes.Path { Data = g1, Fill = scallopFill, RenderTransform = new TranslateTransform(-26, -26) };
            var p2 = new System.Windows.Shapes.Path { Data = g2, Fill = playFill, RenderTransform = new TranslateTransform(-26, -26) };
            c.Children.Add(p1);
            c.Children.Add(p2);
            return new Viewbox { Width = size, Height = size, Child = c };
        }

        private static Viewbox BuildSvgIcon(string data, double size, Brush fill) {
            var p = new System.Windows.Shapes.Path { Data = Geometry.Parse(data), Fill = fill };
            var c = new Canvas { Width = 24, Height = 24 };
            c.Children.Add(p);
            return new Viewbox { Width = size, Height = size, Child = c, VerticalAlignment = VerticalAlignment.Center };
        }

        private UIElement BuildMainView() {
            var stack = new StackPanel { HorizontalAlignment = HorizontalAlignment.Center };
            bool installed = installedVer != null;
            int cmp = installed ? FormVersion.Compare(payloadVer, installedVer) : 1;

            string eyebrow = installed
                ? "Soniva FORM " + payloadVer + " · 管理・アップデート"
                : "Soniva FORM " + payloadVer + " · セットアップ";
            string headline;
            string sub;
            string primaryLabel;
            string primaryIcon;

            if (!installed) {
                headline = "Soniva をインストール";
                sub = "ユーザー領域にクリーンインストールします。\n管理者権限（UAC）なしで素早くセットアップできます。";
                primaryLabel = "インストール";
                primaryIcon = DOWNLOAD_SVG;
            } else if (cmp > 0) {
                headline = "新しいバージョンへ更新できます";
                sub = "設定やアカウント・セットリストを保持したまま最新バージョンへ更新、\nまたはクリーンにアンインストールできます。";
                primaryLabel = "アップデート";
                primaryIcon = REFRESH_SVG;
            } else if (cmp < 0) {
                headline = "旧バージョンへダウングレードします";
                sub = "設定やアカウント・セットリストを保持したまま指定バージョンへ戻す、\nまたはクリーンにアンインストールできます。";
                primaryLabel = "ダウングレード";
                primaryIcon = DOWNLOAD_SVG;
            } else {
                headline = "Soniva はインストール済みです";
                sub = "設定やアカウント・セットリストを保持したまま最新バージョンへ更新、\nまたはクリーンにアンインストールできます。";
                primaryLabel = "上書き更新・修復";
                primaryIcon = REFRESH_SVG;
            }

            stack.Children.Add(new TextBlock {
                Text = eyebrow,
                Foreground = TXT_MUTED,
                FontSize = 12,
                HorizontalAlignment = HorizontalAlignment.Center,
            });
            stack.Children.Add(new TextBlock {
                Text = headline,
                Foreground = TXT_PRIMARY,
                FontSize = 25,
                FontWeight = FontWeights.Bold,
                HorizontalAlignment = HorizontalAlignment.Center,
                Margin = new Thickness(0, 8, 0, 10),
            });
            stack.Children.Add(new TextBlock {
                Text = sub,
                Foreground = TXT_SECONDARY,
                FontSize = 13,
                LineHeight = 20,
                TextAlignment = TextAlignment.Center,
                HorizontalAlignment = HorizontalAlignment.Center,
                Margin = new Thickness(0, 0, 0, 22),
            });

            // 2-Column Rounded Version Comparison Card (MverseXR style)
            var card = new Border {
                Width = 516,
                CornerRadius = new CornerRadius(16),
                Background = BG_CARD,
                BorderBrush = BORDER_SUBTLE,
                BorderThickness = new Thickness(1),
                Padding = new Thickness(24, 18, 24, 18),
                HorizontalAlignment = HorizontalAlignment.Center,
            };
            var cols = new Grid();
            cols.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
            cols.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1) });
            cols.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });

            var leftCol = new StackPanel();
            leftCol.Children.Add(new TextBlock { Text = "現在のバージョン", Foreground = TXT_MUTED, FontSize = 11.5 });
            leftCol.Children.Add(new TextBlock {
                Text = installed ? "FORM " + installedVer : "未インストール",
                Foreground = installed ? TXT_PRIMARY : TXT_SECONDARY,
                FontFamily = MONO_FONT,
                FontSize = 14,
                FontWeight = FontWeights.SemiBold,
                Margin = new Thickness(0, 5, 0, 0),
            });
            Grid.SetColumn(leftCol, 0);

            var divider = new Border { Background = BORDER_SUBTLE, Margin = new Thickness(0, 2, 0, 2) };
            Grid.SetColumn(divider, 1);

            var rightCol = new StackPanel { Margin = new Thickness(22, 0, 0, 0) };
            rightCol.Children.Add(new TextBlock { Text = "パッケージバージョン", Foreground = TXT_MUTED, FontSize = 11.5 });
            var pkgBrush = cmp > 0 && installed ? Solid(142, 232, 174) : (cmp < 0 ? Solid(250, 200, 110) : TXT_PRIMARY);
            rightCol.Children.Add(new TextBlock {
                Text = "FORM " + payloadVer,
                Foreground = pkgBrush,
                FontFamily = MONO_FONT,
                FontSize = 14,
                FontWeight = FontWeights.SemiBold,
                Margin = new Thickness(0, 5, 0, 0),
            });
            Grid.SetColumn(rightCol, 2);

            cols.Children.Add(leftCol);
            cols.Children.Add(divider);
            cols.Children.Add(rightCol);
            card.Child = cols;
            stack.Children.Add(card);

            // Action Buttons Row (Secondary dark pill + Primary crisp white pill)
            var btnRow = new StackPanel {
                Orientation = Orientation.Horizontal,
                HorizontalAlignment = HorizontalAlignment.Center,
                Margin = new Thickness(0, 24, 0, 0),
            };
            if (installed) {
                var unBtn = MakeActionPill("アンインストール", TRASH_SVG, isPrimary: false, dangerTint: false, width: 170, onClick: () => {
                    ShowView(BuildUninstallConfirmView(allowBack: true), animate: true);
                });
                unBtn.Margin = new Thickness(0, 0, 12, 0);
                btnRow.Children.Add(unBtn);
            }
            var priBtn = MakeActionPill(primaryLabel, primaryIcon, isPrimary: true, dangerTint: false, width: installed ? 216 : 240, onClick: () => {
                RunInstallFlow();
            });
            btnRow.Children.Add(priBtn);
            stack.Children.Add(btnRow);

            // Subtle interactive pill toggle for desktop shortcut
            var scLabel = new TextBlock {
                Text = (createDesktopShortcut ? "✓ " : "○ ") + "デスクトップショートカットを作成",
                Foreground = TXT_MUTED,
                FontSize = 11.5,
                Cursor = Cursors.Hand,
                HorizontalAlignment = HorizontalAlignment.Center,
                Margin = new Thickness(0, 16, 0, 0),
            };
            scLabel.MouseLeftButtonUp += (s, e) => {
                createDesktopShortcut = !createDesktopShortcut;
                scLabel.Text = (createDesktopShortcut ? "✓ " : "○ ") + "デスクトップショートカットを作成";
            };
            stack.Children.Add(scLabel);
            return stack;
        }

        private UIElement BuildUninstallConfirmView(bool allowBack) {
            var stack = new StackPanel { HorizontalAlignment = HorizontalAlignment.Center };
            stack.Children.Add(new TextBlock {
                Text = "Soniva · アンインストール",
                Foreground = TXT_MUTED,
                FontSize = 12,
                HorizontalAlignment = HorizontalAlignment.Center,
            });
            stack.Children.Add(new TextBlock {
                Text = "Soniva をアンインストールしますか？",
                Foreground = TXT_PRIMARY,
                FontSize = 23,
                FontWeight = FontWeights.Bold,
                HorizontalAlignment = HorizontalAlignment.Center,
                Margin = new Thickness(0, 8, 0, 10),
            });
            stack.Children.Add(new TextBlock {
                Text = "アプリ本体とショートカットを削除します。\nユーザーデータの扱いを選択してください。",
                Foreground = TXT_SECONDARY,
                FontSize = 13,
                LineHeight = 20,
                TextAlignment = TextAlignment.Center,
                HorizontalAlignment = HorizontalAlignment.Center,
                Margin = new Thickness(0, 0, 0, 20),
            });

            // Data retention selector card
            var optRow = new StackPanel { Orientation = Orientation.Horizontal, HorizontalAlignment = HorizontalAlignment.Center };
            Border keepCard = null, purgeCard = null;
            Action refreshCards = () => {
                keepCard.BorderBrush = !purgeUserData ? ACCENT_VIOLET : BORDER_SUBTLE;
                keepCard.Background = !purgeUserData ? Solid(28, 26, 38) : BG_CARD;
                purgeCard.BorderBrush = purgeUserData ? ACCENT_DANGER : BORDER_SUBTLE;
                purgeCard.Background = purgeUserData ? Solid(38, 22, 26) : BG_CARD;
            };
            keepCard = MakeChoiceCard("ユーザーデータを保持 (推奨)", "設定・ログイン・セットリストを残す", () => { purgeUserData = false; refreshCards(); });
            keepCard.Margin = new Thickness(0, 0, 12, 0);
            purgeCard = MakeChoiceCard("すべて完全に削除", "%APPDATA%\\Soniva とキャッシュも消去", () => { purgeUserData = true; refreshCards(); });
            refreshCards();
            optRow.Children.Add(keepCard);
            optRow.Children.Add(purgeCard);
            stack.Children.Add(optRow);

            var btnRow = new StackPanel {
                Orientation = Orientation.Horizontal,
                HorizontalAlignment = HorizontalAlignment.Center,
                Margin = new Thickness(0, 24, 0, 0),
            };
            if (allowBack) {
                var backBtn = MakeActionPill("戻る", null, isPrimary: false, dangerTint: false, width: 120, onClick: () => {
                    ShowView(BuildMainView(), animate: true);
                });
                backBtn.Margin = new Thickness(0, 0, 12, 0);
                btnRow.Children.Add(backBtn);
            }
            var execBtn = MakeActionPill("アンインストールを実行", TRASH_SVG, isPrimary: true, dangerTint: true, width: 230, onClick: () => {
                RunUninstallFlow();
            });
            btnRow.Children.Add(execBtn);
            stack.Children.Add(btnRow);
            return stack;
        }

        private Border MakeChoiceCard(string title, string sub, Action onSelect) {
            var b = new Border {
                Width = 248,
                CornerRadius = new CornerRadius(14),
                Background = BG_CARD,
                BorderBrush = BORDER_SUBTLE,
                BorderThickness = new Thickness(1.2),
                Padding = new Thickness(16, 14, 16, 14),
                Cursor = Cursors.Hand,
            };
            var sp = new StackPanel();
            sp.Children.Add(new TextBlock { Text = title, Foreground = TXT_PRIMARY, FontSize = 13, FontWeight = FontWeights.SemiBold });
            sp.Children.Add(new TextBlock { Text = sub, Foreground = TXT_MUTED, FontSize = 11.5, Margin = new Thickness(0, 4, 0, 0) });
            b.Child = sp;
            b.MouseLeftButtonUp += (s, e) => onSelect();
            return b;
        }

        private void RunInstallFlow() {
            busy = true;
            TextBlock statusTxt, pctTxt;
            Border fillBar;
            ShowView(BuildProgressView("インストール中", out statusTxt, out pctTxt, out fillBar), animate: true);

            Task.Run(() => {
                try {
                    InstallerCore.InstallOrReplace(createDesktopShortcut, relaunch: false, progress: (pct, msg) => {
                        Dispatcher.BeginInvoke(new Action(() => UpdateProgress(fillBar, statusTxt, pctTxt, pct, msg)));
                    });
                    Dispatcher.BeginInvoke(new Action(() => {
                        busy = false;
                        ShowView(BuildDoneView(uninstalled: false), animate: true);
                    }));
                } catch (Exception ex) {
                    Dispatcher.BeginInvoke(new Action(() => {
                        busy = false;
                        ShowView(BuildErrorView(ex.Message), animate: true);
                    }));
                }
            });
        }

        private void RunUninstallFlow() {
            busy = true;
            TextBlock statusTxt, pctTxt;
            Border fillBar;
            ShowView(BuildProgressView("アンインストール中", out statusTxt, out pctTxt, out fillBar), animate: true);

            Task.Run(() => {
                try {
                    InstallerCore.Uninstall(purgeUserData, progress: (pct, msg) => {
                        Dispatcher.BeginInvoke(new Action(() => UpdateProgress(fillBar, statusTxt, pctTxt, pct, msg)));
                    });
                    Dispatcher.BeginInvoke(new Action(() => {
                        busy = false;
                        ShowView(BuildDoneView(uninstalled: true), animate: true);
                    }));
                } catch (Exception ex) {
                    Dispatcher.BeginInvoke(new Action(() => {
                        busy = false;
                        ShowView(BuildErrorView(ex.Message), animate: true);
                    }));
                }
            });
        }

        private UIElement BuildProgressView(string title, out TextBlock statusTxt, out TextBlock pctTxt, out Border fillBar) {
            var stack = new StackPanel { HorizontalAlignment = HorizontalAlignment.Center, Width = 480 };
            stack.Children.Add(new TextBlock {
                Text = title,
                Foreground = TXT_PRIMARY,
                FontSize = 23,
                FontWeight = FontWeights.Bold,
                HorizontalAlignment = HorizontalAlignment.Center,
                Margin = new Thickness(0, 6, 0, 8),
            });
            statusTxt = new TextBlock {
                Text = "準備しています…",
                Foreground = TXT_SECONDARY,
                FontSize = 13,
                HorizontalAlignment = HorizontalAlignment.Center,
                Margin = new Thickness(0, 0, 0, 26),
            };
            stack.Children.Add(statusTxt);

            var track = new Border {
                Height = 8,
                CornerRadius = new CornerRadius(4),
                Background = Solid(30, 30, 38),
                ClipToBounds = true,
            };
            fillBar = new Border {
                Height = 8,
                Width = 12,
                HorizontalAlignment = HorizontalAlignment.Left,
                CornerRadius = new CornerRadius(4),
                Background = new LinearGradientBrush(Color.FromRgb(148, 122, 255), Color.FromRgb(235, 232, 255), 0),
            };
            track.Child = fillBar;
            stack.Children.Add(track);

            pctTxt = new TextBlock {
                Text = "0%",
                Foreground = TXT_MUTED,
                FontFamily = MONO_FONT,
                FontSize = 12,
                HorizontalAlignment = HorizontalAlignment.Right,
                Margin = new Thickness(0, 10, 0, 0),
            };
            stack.Children.Add(pctTxt);
            return stack;
        }

        private static void UpdateProgress(Border fillBar, TextBlock statusTxt, TextBlock pctTxt, int pct, string msg) {
            int clamped = Math.Max(0, Math.Min(100, pct));
            statusTxt.Text = msg;
            pctTxt.Text = clamped + "%";
            double targetW = Math.Max(12.0, 480.0 * clamped / 100.0);
            var anim = new DoubleAnimation(targetW, TimeSpan.FromMilliseconds(260)) {
                EasingFunction = new CubicEase { EasingMode = EasingMode.EaseOut },
            };
            fillBar.BeginAnimation(FrameworkElement.WidthProperty, anim);
        }

        private UIElement BuildDoneView(bool uninstalled) {
            var stack = new StackPanel { HorizontalAlignment = HorizontalAlignment.Center };
            var badge = new Border {
                Width = 44, Height = 44, CornerRadius = new CornerRadius(22),
                Background = Solid(28, 46, 36), BorderBrush = Solid(62, 146, 98), BorderThickness = new Thickness(1),
                HorizontalAlignment = HorizontalAlignment.Center,
                Child = BuildSvgIcon(CHECK_SVG, 22, Solid(130, 235, 170)),
            };
            stack.Children.Add(badge);
            stack.Children.Add(new TextBlock {
                Text = uninstalled ? "アンインストールが完了しました" : "セットアップが完了しました",
                Foreground = TXT_PRIMARY,
                FontSize = 23,
                FontWeight = FontWeights.Bold,
                HorizontalAlignment = HorizontalAlignment.Center,
                Margin = new Thickness(0, 14, 0, 8),
            });
            stack.Children.Add(new TextBlock {
                Text = uninstalled
                    ? "Soniva はこの PC から正常に削除されました。"
                    : "Soniva FORM " + payloadVer + " の準備が整いました。",
                Foreground = TXT_SECONDARY,
                FontSize = 13,
                HorizontalAlignment = HorizontalAlignment.Center,
                Margin = new Thickness(0, 0, 0, 26),
            });

            var row = new StackPanel { Orientation = Orientation.Horizontal, HorizontalAlignment = HorizontalAlignment.Center };
            if (!uninstalled) {
                var closeBtn = MakeActionPill("閉じる", null, isPrimary: false, dangerTint: false, width: 120, onClick: () => Close());
                closeBtn.Margin = new Thickness(0, 0, 12, 0);
                row.Children.Add(closeBtn);
                row.Children.Add(MakeActionPill("Soniva を起動", PLAY_SVG, isPrimary: true, dangerTint: false, width: 196, onClick: () => {
                    InstallerCore.LaunchInstalledApp();
                    Close();
                }));
            } else {
                row.Children.Add(MakeActionPill("閉じる", null, isPrimary: true, dangerTint: false, width: 160, onClick: () => Close()));
            }
            stack.Children.Add(row);
            return stack;
        }

        private UIElement BuildErrorView(string message) {
            var stack = new StackPanel { HorizontalAlignment = HorizontalAlignment.Center, Width = 480 };
            stack.Children.Add(new TextBlock {
                Text = "エラーが発生しました",
                Foreground = ACCENT_DANGER,
                FontSize = 22,
                FontWeight = FontWeights.Bold,
                HorizontalAlignment = HorizontalAlignment.Center,
            });
            stack.Children.Add(new TextBlock {
                Text = message,
                Foreground = TXT_SECONDARY,
                FontSize = 13,
                TextWrapping = TextWrapping.Wrap,
                TextAlignment = TextAlignment.Center,
                Margin = new Thickness(0, 12, 0, 24),
            });
            stack.Children.Add(MakeActionPill("閉じる", null, isPrimary: false, dangerTint: false, width: 150, onClick: () => Close()));
            return stack;
        }

        private Border MakeActionPill(string label, string iconSvg, bool isPrimary, bool dangerTint, double width, Action onClick) {
            Color baseBg = isPrimary
                ? (dangerTint ? Color.FromRgb(235, 86, 98) : Color.FromRgb(245, 245, 248))
                : Color.FromRgb(30, 30, 36);
            Color hoverBg = isPrimary
                ? (dangerTint ? Color.FromRgb(248, 102, 114) : Color.FromRgb(255, 255, 255))
                : Color.FromRgb(42, 42, 50);
            Brush fg = isPrimary ? (dangerTint ? Brushes.White : Solid(14, 14, 18)) : TXT_PRIMARY;

            var bgBrush = new SolidColorBrush(baseBg);
            var scale = new ScaleTransform(1.0, 1.0);
            var btn = new Border {
                Width = width,
                Height = 44,
                CornerRadius = new CornerRadius(14),
                Background = bgBrush,
                BorderBrush = isPrimary ? Brushes.Transparent : BORDER_SUBTLE,
                BorderThickness = new Thickness(isPrimary ? 0 : 1),
                Cursor = Cursors.Hand,
                RenderTransformOrigin = new Point(0.5, 0.5),
                RenderTransform = scale,
            };
            var content = new StackPanel {
                Orientation = Orientation.Horizontal,
                HorizontalAlignment = HorizontalAlignment.Center,
                VerticalAlignment = VerticalAlignment.Center,
            };
            if (!string.IsNullOrEmpty(iconSvg)) {
                var ic = BuildSvgIcon(iconSvg, 16, fg);
                ic.Margin = new Thickness(0, 0, 8, 0);
                content.Children.Add(ic);
            }
            content.Children.Add(new TextBlock {
                Text = label,
                Foreground = fg,
                FontSize = 13.5,
                FontWeight = FontWeights.SemiBold,
                VerticalAlignment = VerticalAlignment.Center,
            });
            btn.Child = content;

            btn.MouseEnter += (s, e) => {
                AnimateColor(bgBrush, hoverBg, 150);
                AnimateScale(scale, 1.022, 160);
            };
            btn.MouseLeave += (s, e) => {
                AnimateColor(bgBrush, baseBg, 200);
                AnimateScale(scale, 1.0, 200);
            };
            btn.MouseLeftButtonDown += (s, e) => AnimateScale(scale, 0.968, 90);
            btn.MouseLeftButtonUp += (s, e) => {
                AnimateScale(scale, 1.022, 140);
                onClick();
            };
            return btn;
        }

        private void ShowView(UIElement next, bool animate) {
            stageHost.Children.Clear();
            stageHost.Children.Add(next);
            if (!animate) return;
            var tt = new TranslateTransform(0, 14);
            next.RenderTransform = tt;
            next.Opacity = 0;
            var ease = new QuinticEase { EasingMode = EasingMode.EaseOut };
            next.BeginAnimation(UIElement.OpacityProperty, new DoubleAnimation(0, 1, TimeSpan.FromMilliseconds(320)) { EasingFunction = ease });
            tt.BeginAnimation(TranslateTransform.YProperty, new DoubleAnimation(14, 0, TimeSpan.FromMilliseconds(360)) { EasingFunction = ease });
        }

        private void StartAmbientPulse() {
            var pulse = new DoubleAnimation(0.11, 0.22, TimeSpan.FromSeconds(3.8)) {
                AutoReverse = true,
                RepeatBehavior = RepeatBehavior.Forever,
                EasingFunction = new SineEase { EasingMode = EasingMode.EaseInOut },
            };
            auraGlow.BeginAnimation(UIElement.OpacityProperty, pulse);
        }

        private static void AnimateColor(SolidColorBrush brush, Color target, int ms) {
            brush.BeginAnimation(SolidColorBrush.ColorProperty, new ColorAnimation(target, TimeSpan.FromMilliseconds(ms)) {
                EasingFunction = new CubicEase { EasingMode = EasingMode.EaseOut },
            });
        }

        private static void AnimateScale(ScaleTransform st, double target, int ms) {
            var a = new DoubleAnimation(target, TimeSpan.FromMilliseconds(ms)) {
                EasingFunction = new CubicEase { EasingMode = EasingMode.EaseOut },
            };
            st.BeginAnimation(ScaleTransform.ScaleXProperty, a);
            st.BeginAnimation(ScaleTransform.ScaleYProperty, a);
        }

        private static SolidColorBrush Solid(byte r, byte g, byte b) {
            var br = new SolidColorBrush(Color.FromRgb(r, g, b));
            br.Freeze();
            return br;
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
