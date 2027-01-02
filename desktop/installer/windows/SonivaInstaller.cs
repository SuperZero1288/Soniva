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

// Custom Material 3 Expressive WPF installer / updater / downgrader / uninstaller for Soniva Desktop,
// modeled directly after Mobile's initial setup wizard (app/src/main/java/app/soniva/SetupActivity.kt):
//  - Welcome screen: 10-lobe color-cycling MorphBlob with multilingual cycling greetings ("こんにちは" / "Hello" / ...)
//    on the left + "Soniva へようこそ" + giant shape-morphing M3E "開始" pill CTA on the right.
//  - Progress / Uninstall screens: top-left dot-to-pill StepIndicator + 8-lobe ScallopedBadge + 2-column M3E split.
//  - Finish screen: 10-lobe color-cycling MorphBlob ("準備完了" / "更新完了") on the left + UpdateNotice version
//    pill + "さあ、音楽を楽しみましょう" + giant M3E "音楽を聴く" pill CTA on the right.
//  - Fixed 760x500 frameless rounded card (+24px shadow margin) immune to tiling window managers
//    (WS_EX_TOOLWINDOW | WS_EX_APPWINDOW + WndProcHook + async EnforceSize).
namespace SonivaInstaller {
    internal static class FormVersion {
        public struct Badge {
            public string BaseText;
            public string ChipText;
        }

        private struct Parsed {
            public int Major;
            public int Revision;
            public int Maturity; // 0=dev, 1=alpha, 2=beta, 3=rc, 4=rl/stable
            public int Patch;
            public string ChannelTag; // "beta", "alpha", "dev", "rc", or ""
        }

        public static Badge SplitBadge(string raw, bool omitFormPrefix) {
            string v = StripPrefix(raw);
            if (v.Length == 0) v = "00.beta.6";
            Parsed p = Parse(v);
            return new Badge {
                BaseText = omitFormPrefix ? v : ("FORM " + v),
                ChipText = p.ChannelTag,
            };
        }

        public static int Compare(string a, string b) {
            Parsed pa = Parse(a);
            Parsed pb = Parse(b);
            if (pa.Major != pb.Major) return pa.Major.CompareTo(pb.Major);
            if (pa.Revision != pb.Revision) return pa.Revision.CompareTo(pb.Revision);
            if (pa.Maturity != pb.Maturity) return pa.Maturity.CompareTo(pb.Maturity);
            return pa.Patch.CompareTo(pb.Patch);
        }

        private static string StripPrefix(string v) {
            if (string.IsNullOrWhiteSpace(v)) return "";
            v = v.Trim();
            if (v.StartsWith("FORM-", StringComparison.OrdinalIgnoreCase) ||
                v.StartsWith("FORM ", StringComparison.OrdinalIgnoreCase)) {
                v = v.Substring(5).Trim();
            } else if (v.StartsWith("v", StringComparison.OrdinalIgnoreCase)) {
                v = v.Substring(1).Trim();
            }
            return v;
        }

        private static int ChannelMaturity(string ch) {
            switch (ch.ToLowerInvariant()) {
                case "dev": return 0;
                case "alpha": return 1;
                case "beta": return 2;
                case "rc": return 3;
                default: return 4; // rl / stable
            }
        }

        private static Parsed Parse(string raw) {
            string s = StripPrefix(raw);
            if (s.Length == 0) return new Parsed { Major = 0, Revision = 0, Maturity = 4, Patch = 0, ChannelTag = "" };

            // 1) FORM MAJOR.CHANNEL.REVISION[-PATCH] (e.g. 00.beta.6, 01.beta.1-2, 01.rl.0)
            int dash = s.IndexOf('-');
            string left = dash >= 0 ? s.Substring(0, dash) : s;
            string right = dash >= 0 ? s.Substring(dash + 1) : "";
            string[] dotParts = left.Split('.');
            if (dotParts.Length == 3 &&
                (string.Equals(dotParts[1], "beta", StringComparison.OrdinalIgnoreCase) ||
                 string.Equals(dotParts[1], "rl", StringComparison.OrdinalIgnoreCase))) {
                int maj = 0, rev = 0, patch = 0;
                int.TryParse(dotParts[0], out maj);
                int.TryParse(dotParts[2], out rev);
                if (right.Length > 0) int.TryParse(right, out patch);
                string ch = dotParts[1].ToLowerInvariant();
                return new Parsed {
                    Major = maj,
                    Revision = rev,
                    Maturity = ChannelMaturity(ch),
                    Patch = patch,
                    ChannelTag = ch == "beta" ? "beta" : "",
                };
            }

            // 2) Legacy FORM 1.0 / SemVer compatibility (e.g. 00.02.000-beta.2)
            int lMaj = 0, lRev = 0, lPatch = 0;
            if (dotParts.Length >= 1) int.TryParse(dotParts[0], out lMaj);
            if (dotParts.Length >= 2) int.TryParse(dotParts[1], out lRev);
            string chTag = "";
            int mat = 4;
            if (right.Length > 0) {
                string[] preParts = right.Split('.');
                chTag = preParts[0].ToLowerInvariant();
                mat = ChannelMaturity(chTag);
                if (preParts.Length >= 2) int.TryParse(preParts[1], out lPatch);
            }
            return new Parsed {
                Major = lMaj,
                Revision = lRev,
                Maturity = mat,
                Patch = lPatch,
                ChannelTag = chTag,
            };
        }
    }

    internal static class NativeWin32 {
        public const int GWL_STYLE = -16;
        public const int GWL_EXSTYLE = -20;
        public const int GWLP_HWNDPARENT = -8;
        public const int WS_CAPTION = 0x00C00000;
        public const int WS_BORDER = 0x00800000;
        public const int WS_DLGFRAME = 0x00400000;
        public const int WS_THICKFRAME = 0x00040000;
        public const int WS_MAXIMIZEBOX = 0x00010000;
        public const int WS_MINIMIZEBOX = 0x00020000;
        public const int WS_SYSMENU = 0x00080000;
        public const int WS_CLIPCHILDREN = 0x02000000;
        public const int WS_CLIPSIBLINGS = 0x04000000;
        public const int WS_POPUP = unchecked((int)0x80000000);
        public const int WS_EX_DLGMODALFRAME = 0x00000001;
        public const int WS_EX_TOOLWINDOW = 0x00000080;
        public const int WS_EX_WINDOWEDGE = 0x00000100;
        public const int WS_EX_CLIENTEDGE = 0x00000200;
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

        [DllImport("user32.dll", EntryPoint = "SetWindowLongPtrW", SetLastError = true)]
        public static extern IntPtr SetWindowLongPtr(IntPtr hWnd, int nIndex, IntPtr dwNewLong);

        [DllImport("user32.dll", CharSet = CharSet.Unicode, SetLastError = true)]
        public static extern IntPtr CreateWindowExW(
            int dwExStyle, string lpClassName, string lpWindowName, int dwStyle,
            int x, int y, int nWidth, int nHeight,
            IntPtr hWndParent, IntPtr hMenu, IntPtr hInstance, IntPtr lpParam);

        [DllImport("user32.dll")]
        public static extern bool DestroyWindow(IntPtr hWnd);

        [DllImport("kernel32.dll", CharSet = CharSet.Unicode)]
        public static extern IntPtr GetModuleHandleW(string lpModuleName);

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
        private static readonly byte[] TrailerMagicZip = Encoding.ASCII.GetBytes("SNVAPAY2");
        private static readonly byte[] TrailerMagicCab = Encoding.ASCII.GetBytes("SNVAPAY3");
        private static string _deferredDeleteDir;

        private static bool MagicEquals(byte[] actual, byte[] expected) {
            if (actual == null || actual.Length != expected.Length) return false;
            for (int i = 0; i < expected.Length; i++) if (actual[i] != expected[i]) return false;
            return true;
        }

        private static bool TryReadTrailer(FileStream fs, out long off, out long len, out bool isCab) {
            off = 0; len = 0; isCab = false;
            if (fs.Length <= 32) return false;
            fs.Seek(-24, SeekOrigin.End);
            var br = new BinaryReader(fs, Encoding.ASCII, true);
            long o = br.ReadInt64();
            long l = br.ReadInt64();
            byte[] magic = br.ReadBytes(8);
            bool cab = MagicEquals(magic, TrailerMagicCab);
            bool zip = !cab && MagicEquals(magic, TrailerMagicZip);
            if ((cab || zip) && o >= 0 && l > 64 && o + l + 24 <= fs.Length) {
                off = o; len = l; isCab = cab;
                return true;
            }
            return false;
        }

        private sealed class SliceReadStream : Stream {
            private readonly Stream inner;
            private readonly long baseOffset;
            private readonly long sliceLen;
            private long pos;

            public SliceReadStream(Stream backing, long offset, long length) {
                inner = backing;
                baseOffset = offset;
                sliceLen = length;
                inner.Seek(baseOffset, SeekOrigin.Begin);
            }

            public override bool CanRead { get { return true; } }
            public override bool CanSeek { get { return true; } }
            public override bool CanWrite { get { return false; } }
            public override long Length { get { return sliceLen; } }
            public override long Position {
                get { return pos; }
                set { Seek(value, SeekOrigin.Begin); }
            }

            public override int Read(byte[] buffer, int offset, int count) {
                long rem = sliceLen - pos;
                if (rem <= 0) return 0;
                if (count > rem) count = (int)rem;
                inner.Seek(baseOffset + pos, SeekOrigin.Begin);
                int n = inner.Read(buffer, offset, count);
                if (n > 0) pos += n;
                return n;
            }

            public override long Seek(long offset, SeekOrigin origin) {
                long next = origin == SeekOrigin.Begin ? offset
                    : origin == SeekOrigin.Current ? (pos + offset)
                    : (sliceLen + offset);
                pos = Math.Max(0, Math.Min(sliceLen, next));
                inner.Seek(baseOffset + pos, SeekOrigin.Begin);
                return pos;
            }

            public override void Flush() { }
            public override void SetLength(long value) { throw new NotSupportedException(); }
            public override void Write(byte[] buffer, int offset, int count) { throw new NotSupportedException(); }
            protected override void Dispose(bool disposing) {
                if (disposing) inner.Dispose();
                base.Dispose(disposing);
            }
        }

        private static Stream OpenPayloadStreamOrNull(out bool isCab) {
            isCab = false;
            try {
                string selfExe = Assembly.GetExecutingAssembly().Location;
                if (!string.IsNullOrEmpty(selfExe) && File.Exists(selfExe)) {
                    var fs = new FileStream(selfExe, FileMode.Open, FileAccess.Read, FileShare.Read);
                    long payOff, payLen;
                    bool cab;
                    if (TryReadTrailer(fs, out payOff, out payLen, out cab)) {
                        isCab = cab;
                        return new SliceReadStream(fs, payOff, payLen);
                    }
                    fs.Dispose();
                }
            } catch { }
            return Assembly.GetExecutingAssembly().GetManifestResourceStream(PayloadResource);
        }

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
                if (s == null) return "00.beta.6";
                using (var r = new StreamReader(s, Encoding.UTF8)) return r.ReadToEnd().Trim();
            }
        }

        public static bool HasPayload() {
            bool isCab;
            using (var s = OpenPayloadStreamOrNull(out isCab)) {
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
            string installPrefix = IOPath.GetFullPath(InstallDir);
            if (!installPrefix.EndsWith(IOPath.DirectorySeparatorChar.ToString()))
                installPrefix += IOPath.DirectorySeparatorChar;

            // 1) Ask Soniva UI windows to close cleanly first (which stops the headless JVM engine gracefully)
            foreach (var p in Process.GetProcessesByName("Soniva")) {
                if (p.Id == myPid) continue;
                try {
                    p.CloseMainWindow();
                    if (!p.WaitForExit(3000)) p.Kill();
                    p.WaitForExit(2000);
                } catch { }
                finally { try { p.Dispose(); } catch { } }
            }

            // 2) Ensure bundled JVM engine / decoders running from InstallDir release all file locks before swap!
            string[] childNames = new[] { "java", "javaw", "soniva-win-dec", "ffmpeg" };
            foreach (var procName in childNames) {
                foreach (var p in Process.GetProcessesByName(procName)) {
                    if (p.Id == myPid) continue;
                    try {
                        string exePath = null;
                        try { exePath = p.MainModule != null ? p.MainModule.FileName : null; } catch { }
                        if (exePath != null && exePath.StartsWith(installPrefix, StringComparison.OrdinalIgnoreCase)) {
                            if (!p.WaitForExit(1200)) {
                                p.Kill();
                                p.WaitForExit(2000);
                            }
                        }
                    } catch { }
                    finally { try { p.Dispose(); } catch { } }
                }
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
            progress(6, "セットアップを準備しています…");
            StopRunningSoniva(m => progress(14, m));

            string dir = InstallDir;
            string parent = IOPath.GetDirectoryName(dir);
            if (!Directory.Exists(parent)) Directory.CreateDirectory(parent);

            string stageDir = IOPath.Combine(parent, AppName + ".staging_" + Guid.NewGuid().ToString("N").Substring(0, 8));
            string backupDir = IOPath.Combine(parent, AppName + ".backup_" + Guid.NewGuid().ToString("N").Substring(0, 8));

            string tempCab = null;
            string tempZip = null;
            try {
                progress(18, "パッケージを展開しています…");
                bool isCab;
                using (var resStream = OpenPayloadStreamOrNull(out isCab)) {
                    if (resStream == null) throw new InvalidOperationException("インストーラーにアプリ本体が含まれていません。");
                    Stream zipStreamToRead = resStream;
                    if (isCab) {
                        string tmpRoot = IOPath.Combine(IOPath.GetTempPath(), "soniva_setup_" + Guid.NewGuid().ToString("N").Substring(0, 8));
                        Directory.CreateDirectory(tmpRoot);
                        tempCab = IOPath.Combine(tmpRoot, "payload.cab");
                        tempZip = IOPath.Combine(tmpRoot, "payload.zip");
                        using (var cfs = File.Create(tempCab)) {
                            resStream.CopyTo(cfs, 262144);
                        }
                        progress(24, "高圧縮パッケージを解凍しています…");
                        string expandExe = IOPath.Combine(Environment.GetFolderPath(Environment.SpecialFolder.System), "expand.exe");
                        var psi = new ProcessStartInfo(expandExe, "\"" + tempCab + "\" \"" + tempZip + "\"") {
                            CreateNoWindow = true,
                            UseShellExecute = false,
                            WindowStyle = ProcessWindowStyle.Hidden,
                        };
                        using (var ep = Process.Start(psi)) {
                            if (ep == null || !ep.WaitForExit(120000) || ep.ExitCode != 0 || !File.Exists(tempZip)) {
                                throw new InvalidOperationException("圧縮パッケージの展開に失敗しました (expand exit=" + (ep != null ? ep.ExitCode.ToString() : "null") + ")。");
                            }
                        }
                        zipStreamToRead = File.OpenRead(tempZip);
                    }
                    try {
                        using (var zip = new ZipArchive(zipStreamToRead, ZipArchiveMode.Read)) {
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
                                if (string.IsNullOrEmpty(entry.Name) || entry.FullName.EndsWith("/") || entry.FullName.EndsWith("\\")) {
                                    Directory.CreateDirectory(dest);
                                } else {
                                    Directory.CreateDirectory(IOPath.GetDirectoryName(dest));
                                    entry.ExtractToFile(dest, true);
                                }
                                done++;
                                if (done % 10 == 0 || done == total) {
                                    progress(26 + (done * 54) / total, "パッケージを展開しています (" + done + " / " + total + ")…");
                                }
                            }
                        }
                    } finally {
                        if (!ReferenceEquals(zipStreamToRead, resStream)) zipStreamToRead.Dispose();
                    }
                }

                File.WriteAllText(IOPath.Combine(stageDir, "version.txt"), ver, Encoding.UTF8);
                // Copy ONLY the lightweight ~50 KB WPF stub (without the 90 MB payload trailer) as Uninstall.exe!
                string selfExe = Assembly.GetExecutingAssembly().Location;
                string uninstDest = IOPath.Combine(stageDir, "Uninstall.exe");
                WriteCleanUninstallerStub(selfExe, uninstDest);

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
                if (tempCab != null) {
                    string tmpParent = IOPath.GetDirectoryName(tempCab);
                    if (Directory.Exists(tmpParent)) { try { Directory.Delete(tmpParent, true); } catch { } }
                }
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
                    // Defer self-directory removal until Uninstall.exe ACTUALLY exits (after user clicks Finish!)
                    if (_deferredDeleteDir == null) {
                        _deferredDeleteDir = dir;
                        AppDomain.CurrentDomain.ProcessExit += (s, e) => {
                            try {
                                if (!string.IsNullOrEmpty(_deferredDeleteDir) && Directory.Exists(_deferredDeleteDir)) {
                                    var psi = new ProcessStartInfo("cmd.exe", "/c ping 127.0.0.1 -n 2 > nul & rmdir /s /q \"" + _deferredDeleteDir + "\"") {
                                        WindowStyle = ProcessWindowStyle.Hidden,
                                        CreateNoWindow = true,
                                    };
                                    Process.Start(psi);
                                }
                            } catch { }
                        };
                    }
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

        private static void WriteCleanUninstallerStub(string selfExe, string destExe) {
            try {
                using (var fs = new FileStream(selfExe, FileMode.Open, FileAccess.Read, FileShare.Read)) {
                    long payOff, payLen;
                    bool isCab;
                    if (TryReadTrailer(fs, out payOff, out payLen, out isCab) && payOff > 1024) {
                        fs.Seek(0, SeekOrigin.Begin);
                        using (var outFs = File.Create(destExe)) {
                            byte[] buf = new byte[65536];
                            long rem = payOff;
                            while (rem > 0) {
                                int n = fs.Read(buf, 0, (int)Math.Min(buf.Length, rem));
                                if (n <= 0) break;
                                outFs.Write(buf, 0, n);
                                rem -= n;
                            }
                        }
                        return;
                    }
                }
            } catch { }
            File.Copy(selfExe, destExe, true);
        }

        private static void TryDeleteFile(string p) { try { if (File.Exists(p)) File.Delete(p); } catch { } }
        private static void TryDeleteDir(string p) { try { if (Directory.Exists(p)) Directory.Delete(p, true); } catch { } }
    }

    // Graphite Dark Monochrome Surfaces (#0A0A0A / #161616 / #1F1F1F) + Soniva Purple Accent (#C8B7F2 / #6750A4)!
    internal static class M3 {
        public static readonly Color Surface = Hex(0x0A0A0B);
        public static readonly Color SurfaceContainerLow = Hex(0x101012);
        public static readonly Color SurfaceContainer = Hex(0x161618);
        public static readonly Color SurfaceContainerHigh = Hex(0x1F1F22);
        public static readonly Color SurfaceContainerHighest = Hex(0x2A2A2E);
        public static readonly Color OnSurface = Hex(0xF2F2F4);
        public static readonly Color OnSurfaceVariant = Hex(0x9898A0);
        public static readonly Color Outline = Hex(0x56565E);
        public static readonly Color OutlineVariant = Hex(0x2D2D32);
        public static readonly Color Primary = Hex(0xC9B8F0);
        public static readonly Color OnPrimary = Hex(0x1B1133);
        public static readonly Color PrimaryContainer = Hex(0x28213B);
        public static readonly Color OnPrimaryContainer = Hex(0xE8DFFF);
        public static readonly Color Secondary = Hex(0x9A9AA2);
        public static readonly Color SecondaryContainer = Hex(0x232327);
        public static readonly Color OnSecondaryContainer = Hex(0xF0F0F3);
        public static readonly Color Tertiary = Hex(0xB8AECE);
        public static readonly Color TertiaryContainer = Hex(0x282334);
        public static readonly Color HeroText = Hex(0xF2F2F5);
        public static readonly Color Error = Hex(0xE57373);
        public static readonly Color OnError = Hex(0xFFFFFF);
        public static readonly Color ErrorContainer = Hex(0x361B1D);
        public static readonly Color OnErrorContainer = Hex(0xF9DEDC);
        public static readonly Color BrandBackground = Hex(0x0F0F12);
        public static readonly Color BrandRim = Hex(0x2C2C34);
        public static readonly Color BrandCookie = Hex(0xD2D2DA);

        public static Color Hex(int rgb) { return Color.FromRgb((byte)(rgb >> 16), (byte)(rgb >> 8), (byte)rgb); }
        public static Color Alpha(Color c, byte a) { return Color.FromArgb(a, c.R, c.G, c.B); }
        public static SolidColorBrush Br(Color c) { var b = new SolidColorBrush(c); b.Freeze(); return b; }

        public static Color FromHsl(double hDeg, double s, double l) {
            double h = ((hDeg % 360.0) + 360.0) % 360.0 / 360.0;
            double q = l < 0.5 ? l * (1.0 + s) : l + s - l * s;
            double p = 2.0 * l - q;
            byte r = (byte)Math.Round(Hue2Rgb(p, q, h + 1.0 / 3.0) * 255.0);
            byte g = (byte)Math.Round(Hue2Rgb(p, q, h) * 255.0);
            byte b = (byte)Math.Round(Hue2Rgb(p, q, h - 1.0 / 3.0) * 255.0);
            return Color.FromRgb(r, g, b);
        }

        private static double Hue2Rgb(double p, double q, double t) {
            if (t < 0.0) t += 1.0;
            if (t > 1.0) t -= 1.0;
            if (t < 1.0 / 6.0) return p + (q - p) * 6.0 * t;
            if (t < 1.0 / 2.0) return q;
            if (t < 2.0 / 3.0) return p + (q - p) * (2.0 / 3.0 - t) * 6.0;
            return p;
        }

        public static Color Blend(Color a, Color b, double t) {
            if (t <= 0) return a;
            if (t >= 1) return b;
            return Color.FromArgb(
                (byte)Math.Round(a.A + (b.A - a.A) * t),
                (byte)Math.Round(a.R + (b.R - a.R) * t),
                (byte)Math.Round(a.G + (b.G - a.G) * t),
                (byte)Math.Round(a.B + (b.B - a.B) * t));
        }

        public static readonly KeySpline EmphDecel = Frozen(new KeySpline(0.05, 0.7, 0.1, 1.0));
        public static readonly KeySpline EmphAccel = Frozen(new KeySpline(0.3, 0.0, 0.8, 0.15));
        public static readonly KeySpline Standard = Frozen(new KeySpline(0.2, 0.0, 0.0, 1.0));
        private static KeySpline Frozen(KeySpline k) { k.Freeze(); return k; }
    }

    // Exact port of Mobile MorphBlob (Widgets2.kt:234-282) used on SetupActivity Welcome & Finish screens:
    // 10-lobe scalloped M3 Expressive blob slowly rotating, breathing, and cycling gradient hues at 60fps.
    internal sealed class MorphBlobControl : FrameworkElement {
        private static readonly Pen RimPen = CreateFrozenPen();
        private static Pen CreateFrozenPen() {
            var p = new Pen(M3.Br(Color.FromArgb(140, 74, 74, 84)), 1.2);
            p.Freeze();
            return p;
        }
        private readonly Stopwatch clock = Stopwatch.StartNew();
        private readonly int lobes;
        private readonly double wobble;
        private bool attached;

        public MorphBlobControl(int lobeCount = 10, double wobbleAmp = 0.08) {
            lobes = lobeCount;
            wobble = wobbleAmp;
            IsHitTestVisible = false;
            Loaded += (s, e) => Attach();
            Unloaded += (s, e) => Detach();
        }

        private void Attach() {
            if (attached) return;
            attached = true;
            CompositionTarget.Rendering += OnFrame;
        }

        private void Detach() {
            if (!attached) return;
            attached = false;
            CompositionTarget.Rendering -= OnFrame;
        }

        private void OnFrame(object sender, EventArgs e) {
            if (!IsVisible) return;
            var wnd = Window.GetWindow(this);
            if (wnd != null && wnd.WindowState == WindowState.Minimized) return;
            InvalidateVisual();
        }

        protected override void OnRender(DrawingContext dc) {
            double w = ActualWidth, h = ActualHeight;
            if (w <= 4 || h <= 4) return;
            double t = clock.Elapsed.TotalSeconds;

            // Monochrome rotating Graphite metallic gradient blob (no rainbow color cycle!)
            byte l1 = (byte)(36 + Math.Round(5.0 * Math.Sin(t * 0.8)));
            byte l2 = (byte)(21 + Math.Round(4.0 * Math.Cos(t * 0.7)));
            Color c1 = Color.FromRgb(l1, l1, (byte)(l1 + 3));
            Color c2 = Color.FromRgb(l2, l2, (byte)(l2 + 2));
            var grad = new LinearGradientBrush(c1, c2, new Point(0, 0), new Point(1, 1));
            grad.Freeze();

            double cx = w * 0.5, cy = h * 0.5;
            double baseR = Math.Min(w, h) * 0.43;
            double rot = t * 0.24;
            double w2 = wobble * (0.85 + 0.15 * Math.Sin(t * 0.9));

            const int steps = 72;
            var geom = new StreamGeometry();
            using (var ctx = geom.Open()) {
                for (int i = 0; i <= steps; i++) {
                    double a = i * 2.0 * Math.PI / steps;
                    double r = baseR * (1.0 + w2 * Math.Cos(lobes * a + t * 0.5) + 0.025 * Math.Sin(3.0 * a - t * 1.1));
                    Point pt = new Point(cx + r * Math.Cos(a + rot), cy + r * Math.Sin(a + rot));
                    if (i == 0) ctx.BeginFigure(pt, true, true);
                    else ctx.LineTo(pt, true, true);
                }
            }
            geom.Freeze();
            dc.DrawGeometry(grad, RimPen, geom);
        }
    }

    // Exact port of Mobile ScallopedBadge (Widgets2.kt:285-315) used on SetupActivity step headers.
    internal sealed class ScallopedBadgeControl : Grid {
        public ScallopedBadgeControl(string iconData, double size, double iconSize, int lobes, Color bg, Color fg) {
            Width = size;
            Height = size;
            Children.Add(new ScallopShape(size, lobes, M3.Br(bg)));
            var canvas = new Canvas { Width = 24, Height = 24 };
            canvas.Children.Add(new WPath { Data = Geometry.Parse(iconData), Fill = M3.Br(fg) });
            Children.Add(new Viewbox {
                Width = iconSize,
                Height = iconSize,
                Child = canvas,
                HorizontalAlignment = HorizontalAlignment.Center,
                VerticalAlignment = VerticalAlignment.Center,
            });
        }

        private sealed class ScallopShape : FrameworkElement {
            private readonly double sz;
            private readonly int lobes;
            private readonly Brush brush;
            private readonly StreamGeometry geom;

            public ScallopShape(double size, int lobeCount, Brush fill) {
                sz = size; lobes = lobeCount; brush = fill;
                Width = size; Height = size;
                double cx = size * 0.5, cy = size * 0.5, baseR = size * 0.45;
                geom = new StreamGeometry();
                using (var ctx = geom.Open()) {
                    const int steps = 80;
                    for (int i = 0; i <= steps; i++) {
                        double a = i * 2.0 * Math.PI / steps;
                        double r = baseR * (1.0 + 0.095 * Math.Cos(lobes * a));
                        Point pt = new Point(cx + r * Math.Cos(a), cy + r * Math.Sin(a));
                        if (i == 0) ctx.BeginFigure(pt, true, true);
                        else ctx.LineTo(pt, true, true);
                    }
                }
                geom.Freeze();
            }

            protected override void OnRender(DrawingContext dc) {
                dc.DrawGeometry(brush, null, geom);
            }
        }
    }

    // Exact port of Mobile StepIndicator (Widgets2.kt:318-350): dot-to-pill stepper (● ▬▬▬ ●).
    internal sealed class StepIndicatorControl : FrameworkElement {
        public static readonly DependencyProperty PositionProperty = DependencyProperty.Register(
            "Position", typeof(double), typeof(StepIndicatorControl),
            new FrameworkPropertyMetadata(0.0, FrameworkPropertyMetadataOptions.AffectsRender));

        private readonly int count;

        public StepIndicatorControl(int stepCount) {
            count = Math.Max(1, stepCount);
            Height = 12;
            Width = 28 + (count - 1) * (8 + 7);
        }

        public void SetStep(int index, bool animate) {
            double target = Math.Max(0, Math.Min(count - 1, index));
            if (animate) {
                var anim = new DoubleAnimationUsingKeyFrames();
                anim.KeyFrames.Add(new SplineDoubleKeyFrame(target, KeyTime.FromTimeSpan(TimeSpan.FromMilliseconds(360)), M3.EmphDecel));
                BeginAnimation(PositionProperty, anim);
            } else {
                BeginAnimation(PositionProperty, null);
                SetValue(PositionProperty, target);
            }
        }

        protected override void OnRender(DrawingContext dc) {
            const double dot = 8.0, pill = 28.0, gap = 7.0;
            double cy = ActualHeight * 0.5;
            double cur = (double)GetValue(PositionProperty);
            Color inactive = M3.Alpha(M3.OnSurfaceVariant, 0x5C);
            double x = 0;
            for (int i = 0; i < count; i++) {
                double weight = Math.Max(0.0, Math.Min(1.0, 1.0 - Math.Abs(cur - i)));
                double w = dot + (pill - dot) * weight;
                Brush br = new SolidColorBrush(M3.Blend(inactive, M3.Primary, weight));
                dc.DrawRoundedRectangle(br, null, new Rect(x, cy - dot * 0.5, w, dot), dot * 0.5, dot * 0.5);
                x += w + gap;
            }
        }
    }

    // M3 linear progress indicator with rounded segments, 4px gap, stop dot, and indeterminate sweep.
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
        private const double CARD_W = 760.0;
        private const double CARD_H = 500.0;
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
        private const string ICON_WARNING =
            "M1 21h22L12 2 1 21zm12-3h-2v-2h2v2zm0-4h-2v-4h2v4z";

        private static readonly string[] GREETINGS = new[] {
            "こんにちは", "Hello", "Bonjour", "Hola", "안녕하세요", "你好", "Ciao", "Hallo"
        };

        private static readonly FontFamily UI_FONT = new FontFamily("Segoe UI Variable Display, Segoe UI Variable Text, Yu Gothic UI, Meiryo UI, Segoe UI");
        private static readonly FontFamily MONO_FONT = new FontFamily("Cascadia Mono, Consolas");

        private enum BtnKind { Filled, Tonal, Text, Danger }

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
        private readonly StepIndicatorControl stepper = new StepIndicatorControl(3);
        private readonly TranslateTransform stepperShift = new TranslateTransform(0, -10);
        private DispatcherTimer greetingTimer;
        private FrameworkElement closeButton;

        private IntPtr hwnd = IntPtr.Zero;
        private IntPtr ownerHwnd = IntPtr.Zero;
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
                    Color = Colors.Black, BlurRadius = 28, ShadowDepth = 6, Direction = 270, Opacity = 0.48,
                    RenderingBias = RenderingBias.Quality,
                },
            };
            var card = new Border { CornerRadius = new CornerRadius(RADIUS), Background = M3.Br(M3.Surface) };
            var content = new Grid { Clip = new RectangleGeometry(new Rect(0, 0, CARD_W, CARD_H), RADIUS, RADIUS) };
            RenderOptions.SetClearTypeHint(content, ClearTypeHint.Enabled);
            content.RowDefinitions.Add(new RowDefinition { Height = new GridLength(44) });
            content.RowDefinitions.Add(new RowDefinition { Height = new GridLength(1, GridUnitType.Star) });

            // Unified frameless top bar (zero divider seam between top chrome and SetupActivity stage below!)
            var titleBar = BuildTitleBar();
            Grid.SetRow(titleBar, 0);
            content.Children.Add(titleBar);

            Grid.SetRow(stageHost, 1);
            content.Children.Add(stageHost);
            card.Child = content;

            var root = new Grid {
                Width = CARD_W,
                Height = CARD_H,
                Margin = new Thickness(SHADOW_PAD),
                HorizontalAlignment = HorizontalAlignment.Left,
                VerticalAlignment = VerticalAlignment.Top,
                RenderTransformOrigin = new Point(0.5, 0.5),
            };
            root.Children.Add(shadow);
            root.Children.Add(card);
            Content = root;

            Loaded += (s, e) => {
                if (startUninstall) ShowView(BuildUninstallView(false), dir: 0, showStepper: true, stepIndex: 1);
                else ShowView(BuildWelcomeView(), dir: 0, showStepper: false, stepIndex: 0);
            };
            StateChanged += (s, e) => { if (WindowState == WindowState.Maximized) WindowState = WindowState.Normal; };
            Closing += (s, e) => {
                if (busy) { e.Cancel = true; return; }
                StopGreetingTimer();
                if (ownerHwnd != IntPtr.Zero) {
                    try { NativeWin32.DestroyWindow(ownerHwnd); } catch { }
                    ownerHwnd = IntPtr.Zero;
                }
            };
        }

        private void LoadWindowIcon() {
            try {
                using (var s = Assembly.GetExecutingAssembly().GetManifestResourceStream("SonivaIcon.ico")) {
                    if (s != null) Icon = BitmapFrame.Create(s, BitmapCreateOptions.None, BitmapCacheOption.OnLoad);
                }
            } catch { }
        }

        // ---------------------------------------------------------------- fixed-size tiling-WM immunity lock

        protected override void OnSourceInitialized(EventArgs e) {
            base.OnSourceInitialized(e);
            hwnd = new WindowInteropHelper(this).Handle;

            // Attach hidden 0x0 STATIC WS_POPUP owner HWND (ported from D:\MverseXR):
            // GlazeWM / komorebi / FancyZones skip owned popups 100%, while WS_EX_APPWINDOW keeps the Taskbar icon!
            ownerHwnd = NativeWin32.CreateWindowExW(
                NativeWin32.WS_EX_TOOLWINDOW,
                "STATIC",
                "",
                NativeWin32.WS_POPUP,
                0, 0, 0, 0,
                IntPtr.Zero,
                IntPtr.Zero,
                NativeWin32.GetModuleHandleW(null),
                IntPtr.Zero
            );
            if (ownerHwnd != IntPtr.Zero) {
                NativeWin32.SetWindowLongPtr(hwnd, NativeWin32.GWLP_HWNDPARENT, ownerHwnd);
            }

            int style = NativeWin32.GetWindowLong(hwnd, NativeWin32.GWL_STYLE);
            NativeWin32.SetWindowLong(hwnd, NativeWin32.GWL_STYLE, LockStyle(style));
            int ex = NativeWin32.GetWindowLong(hwnd, NativeWin32.GWL_EXSTYLE);
            NativeWin32.SetWindowLong(hwnd, NativeWin32.GWL_EXSTYLE, LockExStyle(ex));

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
            return (style & ~(NativeWin32.WS_CAPTION | NativeWin32.WS_THICKFRAME | NativeWin32.WS_MAXIMIZEBOX | NativeWin32.WS_BORDER | NativeWin32.WS_DLGFRAME))
                | NativeWin32.WS_POPUP | NativeWin32.WS_MINIMIZEBOX | NativeWin32.WS_SYSMENU | NativeWin32.WS_CLIPCHILDREN | NativeWin32.WS_CLIPSIBLINGS;
        }

        private static int LockExStyle(int ex) {
            return (ex & ~(NativeWin32.WS_EX_DLGMODALFRAME | NativeWin32.WS_EX_TOOLWINDOW | NativeWin32.WS_EX_WINDOWEDGE | NativeWin32.WS_EX_CLIENTEDGE))
                | NativeWin32.WS_EX_APPWINDOW;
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

        // ---------------------------------------------------------------- unified borderless top chrome & stepper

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
                Margin = new Thickness(24, 6, 0, 0),
                IsHitTestVisible = false,
            };
            left.Children.Add(BuildAppIcon(20));
            left.Children.Add(Label("Soniva", 13.5, M3.OnSurface, FontWeights.Bold, new Thickness(9, 0, 16, 0)));

            stepper.Opacity = 0;
            stepper.RenderTransform = stepperShift;
            stepper.VerticalAlignment = VerticalAlignment.Center;
            left.Children.Add(stepper);

            var right = new StackPanel {
                Orientation = Orientation.Horizontal,
                HorizontalAlignment = HorizontalAlignment.Right,
                VerticalAlignment = VerticalAlignment.Center,
                Margin = new Thickness(0, 6, 12, 0),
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
            var host = new Grid { Width = 38, Height = 30, Margin = new Thickness(4, 0, 0, 0) };
            host.Children.Add(new Border { CornerRadius = new CornerRadius(15), Background = bg });
            var layer = new Border {
                CornerRadius = new CornerRadius(15),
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
            Wire(host, layer, null, null, null, 15, 15, onClick, hover => {
                if (!isClose) {
                    AnimateColor(fg, hover ? M3.OnSurface : M3.OnSurfaceVariant, 150);
                    return;
                }
                AnimateColor(bg, hover ? M3.ErrorContainer : M3.Alpha(M3.ErrorContainer, 0), 150);
                AnimateColor(fg, hover ? M3.OnErrorContainer : M3.OnSurfaceVariant, 150);
            });
            return host;
        }

        // Mathematically centered monochrome Soniva Icon / Logo renderer (fixes top-left Viewbox rounding shift!).
        private sealed class SonivaLogoElement : FrameworkElement {
            private static readonly Geometry CookieGeom = FrozenGeom(COOKIE_SVG);
            private static readonly Geometry PlayGeom = FrozenGeom(PLAY_SVG);
            private static readonly double CenterX = CookieGeom.Bounds.Left + CookieGeom.Bounds.Width * 0.5;
            private static readonly double CenterY = CookieGeom.Bounds.Top + CookieGeom.Bounds.Height * 0.5;

            private readonly bool logoOnly;

            public SonivaLogoElement(double size, bool logoMarkOnly) {
                Width = size;
                Height = size;
                logoOnly = logoMarkOnly;
                UseLayoutRounding = false;
                SnapsToDevicePixels = false;
                VerticalAlignment = VerticalAlignment.Center;
                HorizontalAlignment = HorizontalAlignment.Center;
                IsHitTestVisible = false;
            }

            private static Geometry FrozenGeom(string svg) {
                var g = Geometry.Parse(svg);
                g.Freeze();
                return g;
            }

            protected override void OnRender(DrawingContext dc) {
                double w = ActualWidth > 0 ? ActualWidth : Width;
                double h = ActualHeight > 0 ? ActualHeight : Height;
                if (w <= 1 || h <= 1) return;
                double sz = Math.Min(w, h);

                if (!logoOnly) {
                    double rad = sz * 0.24;
                    var rimPen = new Pen(M3.Br(M3.BrandRim), Math.Max(0.8, sz * 0.04));
                    dc.DrawRoundedRectangle(M3.Br(M3.BrandBackground), rimPen, new Rect(0, 0, sz, sz), rad, rad);
                }

                double span = logoOnly ? 50.0 : 72.0;
                double sc = sz / span;
                var tg = new TransformGroup();
                tg.Children.Add(new TranslateTransform(-CenterX, -CenterY));
                tg.Children.Add(new ScaleTransform(sc, sc));
                tg.Children.Add(new TranslateTransform(w * 0.5, h * 0.5));
                dc.PushTransform(tg);

                var fg = logoOnly
                    ? new LinearGradientBrush(Color.FromRgb(230, 230, 238), Color.FromRgb(176, 176, 186), 50.0)
                    : (Brush)M3.Br(M3.BrandCookie);
                var cut = logoOnly ? M3.Br(Color.FromRgb(22, 22, 26)) : M3.Br(M3.BrandBackground);
                dc.DrawGeometry(fg, null, CookieGeom);
                dc.DrawGeometry(cut, null, PlayGeom);
                dc.Pop();
            }
        }

        private static FrameworkElement BuildAppIcon(double size) {
            return new SonivaLogoElement(size, false);
        }

        // ---------------------------------------------------------------- FIRST SCREEN: SetupActivity.welcome()

        private FrameworkElement BuildWelcomeView() {
            StopGreetingTimer();
            bool installed = installedVer != null;
            int cmp = installed ? FormVersion.Compare(payloadVer, installedVer) : 1;

            var split = new Grid { Margin = new Thickness(28, 4, 28, 22) };
            split.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(0.47, GridUnitType.Star) });
            split.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(0.53, GridUnitType.Star) });

            // LEFT 47%: Monochrome rotating MorphBlob + centered Monochrome Soniva Logo-Only Mark (no welcome text!)
            var hero = BuildMorphHeroStage();
            Grid.SetColumn(hero, 0);
            split.Children.Add(hero);

            // RIGHT 53%: Mobile SetupActivity.welcome() right column ("Soniva へようこそ" + giant M3E "開始" pill + version info)
            var right = new StackPanel {
                VerticalAlignment = VerticalAlignment.Center,
                HorizontalAlignment = HorizontalAlignment.Center,
            };
            var rightShift = new TranslateTransform(0, 24);
            right.RenderTransform = rightShift;
            right.Opacity = 0;

            string headline, ctaLabel, ctaIcon, busyTitle, footerText;
            if (!installed) {
                headline = "Soniva へようこそ";
                ctaLabel = "開始";
                ctaIcon = ICON_PLAY;
                busyTitle = "Soniva をセットアップしています";
                footerText = "Windows • FORM " + payloadVer;
            } else if (cmp > 0) {
                headline = "新しい Soniva へようこそ";
                ctaLabel = "アップデートを開始";
                ctaIcon = ICON_PLAY;
                busyTitle = "新しいバージョンへ更新しています";
                footerText = "設定・アカウント・セットリストを保持して更新";
            } else if (cmp < 0) {
                headline = "以前のバージョンへ戻す";
                ctaLabel = "ダウングレードを開始";
                ctaIcon = ICON_HISTORY;
                busyTitle = "以前のバージョンへ戻しています";
                footerText = "設定・アカウントを保持してダウングレード";
            } else {
                headline = "Soniva へようこそ";
                ctaLabel = "上書き更新・修復";
                ctaIcon = ICON_REFRESH;
                busyTitle = "Soniva を更新・修復しています";
                footerText = "インストール済み • 設定とアカウントを保持";
            }

            var hl = Label(headline, 24, M3.OnSurface, FontWeights.Bold, new Thickness(0, 0, 0, installed ? 12 : 8));
            hl.HorizontalAlignment = HorizontalAlignment.Center;
            hl.TextAlignment = TextAlignment.Center;
            right.Children.Add(hl);

            if (installed) {
                var pill = BuildUpdateVersionPill(installedVer, payloadVer, cmp);
                pill.Margin = new Thickness(0, 0, 0, 20);
                right.Children.Add(pill);
            } else {
                var sub = Label("YouTube Music・SoundCloud・ローカル音楽を\n洗練された Graphite デザインで。", 13.5, M3.OnSurfaceVariant, FontWeights.Normal, new Thickness(0, 0, 0, 22));
                sub.LineHeight = 20;
                sub.TextAlignment = TextAlignment.Center;
                sub.HorizontalAlignment = HorizontalAlignment.Center;
                right.Children.Add(sub);
            }

            // Giant M3 Expressive BtnSize.L Pill CTA (height 72px, corner shape-morphs 36->18 on press!)
            var startBtn = MakeExpressiveHeroButton(ctaLabel, ctaIcon, installed ? 258 : 216, 72, () => {
                StopGreetingTimer();
                RunInstallFlow(busyTitle, installed);
            });
            right.Children.Add(startBtn);

            if (installed) {
                var unBtn = MakeButton("アンインストール…", ICON_TRASH, BtnKind.Text, 172, 36, () => {
                    StopGreetingTimer();
                    ShowView(BuildUninstallView(true), dir: 1, showStepper: true, stepIndex: 1);
                });
                unBtn.Margin = new Thickness(0, 10, 0, 0);
                right.Children.Add(unBtn);
            }

            var sw = MakeShortcutSwitch();
            sw.Margin = new Thickness(0, installed ? 10 : 18, 0, 0);
            right.Children.Add(sw);

            var foot = Label(footerText, 12, M3.Outline, FontWeights.Medium, new Thickness(0, 14, 0, 0));
            foot.HorizontalAlignment = HorizontalAlignment.Center;
            right.Children.Add(foot);

            Grid.SetColumn(right, 1);
            split.Children.Add(right);

            right.BeginAnimation(UIElement.OpacityProperty, Spline(1, 380, M3.EmphDecel, 160));
            rightShift.BeginAnimation(TranslateTransform.YProperty, Spline(0, 420, M3.EmphDecel, 160));
            return split;
        }

        // ---------------------------------------------------------------- MIDDLE SCREEN: SetupActivity.scaffold() Progress & Uninstall

        private FrameworkElement BuildProgressView(
            string title,
            out TextBlock status,
            out TextBlock pct,
            out M3LinearProgress bar,
            out Border[] stepDots) {

            var split = new Grid { Margin = new Thickness(30, 12, 30, 24) };
            split.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(0.43, GridUnitType.Star) });
            split.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(0.57, GridUnitType.Star) });

            // Left 43%: ScallopedBadge + Headline + live status (matching SetupActivity.scaffold landscape left pane!)
            var left = new StackPanel { VerticalAlignment = VerticalAlignment.Center, Margin = new Thickness(0, 0, 18, 0) };
            var headRow = new StackPanel { Orientation = Orientation.Horizontal, VerticalAlignment = VerticalAlignment.Center, Margin = new Thickness(0, 0, 0, 12) };
            headRow.Children.Add(new ScallopedBadgeControl(ICON_DOWNLOAD, 48, 22, 8, M3.PrimaryContainer, M3.OnPrimaryContainer));
            var hl = Label(title, 21, M3.OnSurface, FontWeights.Bold, new Thickness(12, 0, 0, 0));
            hl.MaxWidth = 220;
            hl.TextWrapping = TextWrapping.Wrap;
            headRow.Children.Add(hl);
            left.Children.Add(headRow);

            status = Label("セットアップを準備しています…", 13.5, M3.OnSurfaceVariant, FontWeights.Normal, new Thickness(2, 0, 0, 16));
            status.TextWrapping = TextWrapping.Wrap;
            status.LineHeight = 20;
            left.Children.Add(status);

            var verTag = new Border {
                Height = 28,
                CornerRadius = new CornerRadius(14),
                Background = M3.Br(M3.SurfaceContainerHigh),
                Padding = new Thickness(12, 0, 12, 0),
                HorizontalAlignment = HorizontalAlignment.Left,
                Child = Label("FORM " + payloadVer, 12, M3.Primary, FontWeights.SemiBold, new Thickness(0)),
            };
            left.Children.Add(verTag);
            Grid.SetColumn(left, 0);
            split.Children.Add(left);

            // Right 57%: M3 Expressive surfaceContainer card with progress bar + staggered step rows!
            var rightCard = new Border {
                CornerRadius = new CornerRadius(24),
                Background = M3.Br(M3.SurfaceContainer),
                Padding = new Thickness(24, 22, 24, 22),
                VerticalAlignment = VerticalAlignment.Center,
            };
            var rightStack = new StackPanel();

            var topProgRow = new Grid { Margin = new Thickness(0, 0, 0, 10) };
            topProgRow.Children.Add(Label("進行状況", 13, M3.OnSurfaceVariant, FontWeights.SemiBold, new Thickness(0)));
            pct = Label("", 13, M3.Primary, FontWeights.Bold, new Thickness(0));
            pct.FontFamily = MONO_FONT;
            pct.HorizontalAlignment = HorizontalAlignment.Right;
            topProgRow.Children.Add(pct);
            rightStack.Children.Add(topProgRow);

            bar = new M3LinearProgress { Height = 6, Margin = new Thickness(0, 0, 0, 22) };
            bar.SetIndeterminate(true);
            rightStack.Children.Add(bar);

            string[] stages = new[] {
                "アプリ本体とランタイムを展開",
                "メディアデコーダー・WM制御を構成",
                "ショートカットとシステム登録",
            };
            stepDots = new Border[stages.Length];
            for (int i = 0; i < stages.Length; i++) {
                var row = new StackPanel {
                    Orientation = Orientation.Horizontal,
                    VerticalAlignment = VerticalAlignment.Center,
                    Margin = new Thickness(0, i == 0 ? 0 : 12, 0, 0),
                    Opacity = 0,
                };
                var rowShift = new TranslateTransform(0, 14 + i * 5);
                row.RenderTransform = rowShift;

                var dot = new Border {
                    Width = 24,
                    Height = 24,
                    CornerRadius = new CornerRadius(12),
                    Background = M3.Br(M3.SurfaceContainerHighest),
                    Margin = new Thickness(0, 0, 12, 0),
                    Child = SvgIcon(ICON_CHECK, 14, M3.Br(M3.OnPrimary)),
                };
                dot.Child.Opacity = 0;
                stepDots[i] = dot;
                row.Children.Add(dot);
                row.Children.Add(Label(stages[i], 13.5, M3.OnSurface, FontWeights.Medium, new Thickness(0)));
                rightStack.Children.Add(row);

                int delay = 60 + i * 45;
                row.BeginAnimation(UIElement.OpacityProperty, Spline(1, 300, M3.EmphDecel, delay));
                rowShift.BeginAnimation(TranslateTransform.YProperty, Spline(0, 340, M3.EmphDecel, delay));
            }

            rightCard.Child = rightStack;
            Grid.SetColumn(rightCard, 1);
            split.Children.Add(rightCard);
            return split;
        }

        private FrameworkElement BuildUninstallView(bool allowBack) {
            var split = new Grid { Margin = new Thickness(30, 10, 30, 20) };
            split.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(0.42, GridUnitType.Star) });
            split.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(0.58, GridUnitType.Star) });

            var left = new StackPanel { VerticalAlignment = VerticalAlignment.Center, Margin = new Thickness(0, 0, 16, 0) };
            var headRow = new StackPanel { Orientation = Orientation.Horizontal, VerticalAlignment = VerticalAlignment.Center, Margin = new Thickness(0, 0, 0, 12) };
            headRow.Children.Add(new ScallopedBadgeControl(ICON_TRASH, 48, 22, 8, M3.ErrorContainer, M3.OnErrorContainer));
            var hl = Label("アンインストール", 22, M3.OnSurface, FontWeights.Bold, new Thickness(12, 0, 0, 0));
            headRow.Children.Add(hl);
            left.Children.Add(headRow);

            var desc = Label("アプリ本体とショートカットを削除します。\n設定やアカウントのデータを残すかどうかを選択してください。", 13.5, M3.OnSurfaceVariant, FontWeights.Normal, new Thickness(2, 0, 0, 0));
            desc.LineHeight = 20;
            desc.TextWrapping = TextWrapping.Wrap;
            left.Children.Add(desc);
            Grid.SetColumn(left, 0);
            split.Children.Add(left);

            var right = new StackPanel { VerticalAlignment = VerticalAlignment.Center };
            ChoiceCard keep = null, purge = null;
            Action refresh = () => {
                keep.SetSelected(!purgeUserData);
                purge.SetSelected(purgeUserData);
            };
            keep = MakeChoiceCard("データを残す（おすすめ）", "設定・アカウント・セットリストを保持します", () => { purgeUserData = false; refresh(); });
            purge = MakeChoiceCard("すべてのデータを削除", "設定とキャッシュも完全に消去します", () => { purgeUserData = true; refresh(); });
            keep.Root.Margin = new Thickness(0, 0, 0, 10);
            right.Children.Add(keep.Root);
            right.Children.Add(purge.Root);
            refresh();

            var btnRow = new StackPanel {
                Orientation = Orientation.Horizontal,
                HorizontalAlignment = HorizontalAlignment.Right,
                Margin = new Thickness(0, 20, 0, 0),
            };
            if (allowBack) {
                var back = MakeButton("戻る", ICON_BACK, BtnKind.Tonal, 112, 46, () => ShowView(BuildWelcomeView(), dir: -1, showStepper: false, stepIndex: 0));
                back.Margin = new Thickness(0, 0, 10, 0);
                btnRow.Children.Add(back);
            }
            btnRow.Children.Add(MakeButton("アンインストール", ICON_TRASH, BtnKind.Danger, 198, 46, RunUninstallFlow));
            right.Children.Add(btnRow);

            Grid.SetColumn(right, 1);
            split.Children.Add(right);
            return split;
        }

        // ---------------------------------------------------------------- FINAL SCREEN: SetupActivity.finishPage()

        private FrameworkElement BuildFinishView(bool wasUpdate, bool isUninstall) {
            StopGreetingTimer();
            var split = new Grid { Margin = new Thickness(28, 4, 28, 22) };
            split.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(0.47, GridUnitType.Star) });
            split.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(0.53, GridUnitType.Star) });

            // LEFT 47%: Monochrome rotating MorphBlob + centered Monochrome Soniva Logo-Only Mark!
            var hero = BuildMorphHeroStage();
            Grid.SetColumn(hero, 0);
            split.Children.Add(hero);

            // RIGHT 53%: UpdateNotice version pill (if update) + "さあ、音楽を楽しみましょう" + giant "音楽を聴く" BtnSize.L pill!
            var right = new StackPanel {
                VerticalAlignment = VerticalAlignment.Center,
                HorizontalAlignment = HorizontalAlignment.Center,
            };
            var rightShift = new TranslateTransform(0, 24);
            right.RenderTransform = rightShift;
            right.Opacity = 0;

            if (!isUninstall && wasUpdate && installedVer != null) {
                int cmp = FormVersion.Compare(payloadVer, installedVer);
                var pill = BuildUpdateVersionPill(installedVer, payloadVer, cmp);
                pill.Margin = new Thickness(0, 0, 0, 16);
                right.Children.Add(pill);
            }

            string headline = isUninstall
                ? (purgeUserData ? "すべてのデータを削除しました" : "アンインストールが完了しました")
                : "さあ、音楽を楽しみましょう";
            var hl = Label(headline, 23, M3.OnSurface, FontWeights.Bold, new Thickness(0, 0, 0, isUninstall ? 10 : 22));
            hl.HorizontalAlignment = HorizontalAlignment.Center;
            hl.TextAlignment = TextAlignment.Center;
            right.Children.Add(hl);

            if (isUninstall && !purgeUserData) {
                var note = Label("設定とアカウント情報は保持されています。", 13, M3.OnSurfaceVariant, FontWeights.Normal, new Thickness(0, 0, 0, 20));
                note.HorizontalAlignment = HorizontalAlignment.Center;
                right.Children.Add(note);
            }

            if (!isUninstall) {
                // Exact SetupActivity.finishPage() CTA: M3Button("音楽を聴く", BtnStyle.FILLED, BtnSize.L, Ic.PLAY)
                var listenBtn = MakeExpressiveHeroButton("音楽を聴く", ICON_PLAY, 236, 72, () => {
                    InstallerCore.LaunchInstalledApp();
                    Close();
                });
                right.Children.Add(listenBtn);

                var closeOnly = MakeButton("あとで起動（閉じる）", null, BtnKind.Text, 176, 34, Close);
                closeOnly.Margin = new Thickness(0, 10, 0, 0);
                right.Children.Add(closeOnly);

                var summary = Label("すべて混ぜる • YouTube Music • SoundCloud • Discord RPC", 12, M3.Outline, FontWeights.Medium, new Thickness(0, 14, 0, 0));
                summary.HorizontalAlignment = HorizontalAlignment.Center;
                right.Children.Add(summary);
            } else {
                var doneBtn = MakeExpressiveHeroButton("完了", ICON_CHECK, 196, 68, Close);
                right.Children.Add(doneBtn);
            }

            Grid.SetColumn(right, 1);
            split.Children.Add(right);

            right.BeginAnimation(UIElement.OpacityProperty, Spline(1, 380, M3.EmphDecel, 160));
            rightShift.BeginAnimation(TranslateTransform.YProperty, Spline(0, 420, M3.EmphDecel, 160));
            return split;
        }

        private FrameworkElement BuildErrorView(string message) {
            var split = new Grid { Margin = new Thickness(34, 14, 34, 24) };
            var stack = new StackPanel { VerticalAlignment = VerticalAlignment.Center, HorizontalAlignment = HorizontalAlignment.Center };
            stack.Children.Add(new ScallopedBadgeControl(ICON_WARNING, 56, 26, 8, M3.ErrorContainer, M3.OnErrorContainer));
            var hl = Label("処理を完了できませんでした", 22, M3.OnSurface, FontWeights.Bold, new Thickness(0, 14, 0, 8));
            hl.HorizontalAlignment = HorizontalAlignment.Center;
            stack.Children.Add(hl);

            var msg = Label(message, 13, M3.OnSurfaceVariant, FontWeights.Normal, new Thickness(0, 0, 0, 22));
            msg.MaxWidth = 520;
            msg.MaxHeight = 72;
            msg.TextWrapping = TextWrapping.Wrap;
            msg.TextTrimming = TextTrimming.CharacterEllipsis;
            msg.TextAlignment = TextAlignment.Center;
            msg.HorizontalAlignment = HorizontalAlignment.Center;
            msg.ToolTip = message;
            stack.Children.Add(msg);
            stack.Children.Add(MakeButton("閉じる", null, BtnKind.Tonal, 152, 46, Close));
            split.Children.Add(stack);
            return split;
        }

        // Builds the left 47% Monochrome MorphBlob + centered Monochrome Soniva Logo-Only Mark shared by Welcome & Finish!
        private static FrameworkElement BuildMorphHeroStage() {
            var host = new Grid {
                Width = 306,
                Height = 306,
                HorizontalAlignment = HorizontalAlignment.Center,
                VerticalAlignment = VerticalAlignment.Center,
            };

            var blobScale = new ScaleTransform(0.5, 0.5);
            var blob = new MorphBlobControl(10, 0.08) {
                Width = 306,
                Height = 306,
                Opacity = 0,
                RenderTransformOrigin = new Point(0.5, 0.5),
                RenderTransform = blobScale,
            };
            host.Children.Add(blob);

            var logoScale = new ScaleTransform(0.72, 0.72);
            var logo = new SonivaLogoElement(114, true) {
                Opacity = 0,
                RenderTransformOrigin = new Point(0.5, 0.5),
                RenderTransform = logoScale,
            };
            host.Children.Add(logo);

            blob.BeginAnimation(UIElement.OpacityProperty, Spline(1, 420, M3.EmphDecel, 20));
            var bloom = new DoubleAnimation(0.5, 1.0, TimeSpan.FromMilliseconds(500)) {
                EasingFunction = new BackEase { Amplitude = 0.28, EasingMode = EasingMode.EaseOut },
            };
            blobScale.BeginAnimation(ScaleTransform.ScaleXProperty, bloom);
            blobScale.BeginAnimation(ScaleTransform.ScaleYProperty, bloom);

            logo.BeginAnimation(UIElement.OpacityProperty, Spline(1, 420, M3.EmphDecel, 90));
            var logoBloom = new DoubleAnimation(0.72, 1.0, TimeSpan.FromMilliseconds(480)) {
                BeginTime = TimeSpan.FromMilliseconds(90),
                EasingFunction = new BackEase { Amplitude = 0.24, EasingMode = EasingMode.EaseOut },
            };
            logoScale.BeginAnimation(ScaleTransform.ScaleXProperty, logoBloom);
            logoScale.BeginAnimation(ScaleTransform.ScaleYProperty, logoBloom);
            return host;
        }

        // Builds SetupActivity.finishPage()'s UpdateNotice stadium capsule pill ([ FORM 00.01.000 [BETA 1] → 00.01.000 [BETA 1] ])
        private static FrameworkElement BuildUpdateVersionPill(string fromVer, string toVer, int cmp) {
            FormVersion.Badge prevB = FormVersion.SplitBadge(fromVer, false);
            FormVersion.Badge nextB = FormVersion.SplitBadge(toVer, true);

            var row = new StackPanel { Orientation = Orientation.Horizontal, VerticalAlignment = VerticalAlignment.Center };
            var prevTxt = Label(prevB.BaseText, 12.5, M3.OnSurfaceVariant, FontWeights.Medium, new Thickness(0));
            prevTxt.FontFamily = MONO_FONT;
            row.Children.Add(prevTxt);
            if (!string.IsNullOrEmpty(prevB.ChipText)) {
                row.Children.Add(MakeChannelChip(prevB.ChipText, true));
            }
            row.Children.Add(Label("→", 13, M3.Outline, FontWeights.SemiBold, new Thickness(8, 0, 8, 0)));

            Color nextCol = cmp < 0 ? M3.Tertiary : M3.Primary;
            var nextTxt = Label(nextB.BaseText, 12.5, nextCol, FontWeights.Bold, new Thickness(0));
            nextTxt.FontFamily = MONO_FONT;
            row.Children.Add(nextTxt);
            if (!string.IsNullOrEmpty(nextB.ChipText)) {
                row.Children.Add(MakeChannelChip(nextB.ChipText, false));
            }

            // Exact Height * 0.5 CornerRadius guarantees true circular stadium capsule ends in WPF (never a stretched oval!)
            return new Border {
                Height = 36,
                CornerRadius = new CornerRadius(18),
                Background = M3.Br(M3.SurfaceContainerHigh),
                BorderBrush = M3.Br(M3.Alpha(M3.OutlineVariant, 0x66)),
                BorderThickness = new Thickness(1),
                Padding = new Thickness(15, 0, 15, 0),
                HorizontalAlignment = HorizontalAlignment.Center,
                Child = row,
            };
        }

        private static FrameworkElement MakeChannelChip(string label, bool muted) {
            Color bg = muted ? M3.SurfaceContainerHighest : M3.PrimaryContainer;
            Color fg = muted ? M3.OnSurfaceVariant : M3.OnPrimaryContainer;
            return new Border {
                Height = 20,
                CornerRadius = new CornerRadius(10),
                Background = M3.Br(bg),
                Padding = new Thickness(8, 0, 8, 0),
                Margin = new Thickness(6, 0, 0, 0),
                VerticalAlignment = VerticalAlignment.Center,
                Child = Label(label, 9.5, fg, FontWeights.Bold, new Thickness(0)),
            };
        }

        private void StopGreetingTimer() {
            if (greetingTimer != null) {
                greetingTimer.Stop();
                greetingTimer = null;
            }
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

        private void RunInstallFlow(string busyTitle, bool wasUpdate) {
            SetBusy(true);
            TextBlock statusTxt, pctTxt;
            M3LinearProgress bar;
            Border[] stepDots;
            ShowView(BuildProgressView(busyTitle, out statusTxt, out pctTxt, out bar, out stepDots), dir: 1, showStepper: true, stepIndex: 1);
            bool shortcut = createDesktopShortcut;
            Task.Run(() => {
                try {
                    InstallerCore.InstallOrReplace(shortcut, relaunch: false, progress: (p, m) =>
                        Dispatcher.BeginInvoke(new Action(() => UpdateProgress(bar, statusTxt, pctTxt, stepDots, p, m))));
                    Dispatcher.BeginInvoke(new Action(() => {
                        stepper.SetStep(2, true);
                        After(520, () => {
                            SetBusy(false);
                            ShowView(BuildFinishView(wasUpdate, isUninstall: false), dir: 1, showStepper: false, stepIndex: 2);
                        });
                    }));
                } catch (Exception ex) {
                    Dispatcher.BeginInvoke(new Action(() => ShowError(ex.Message)));
                }
            });
        }

        private void RunUninstallFlow() {
            SetBusy(true);
            TextBlock statusTxt, pctTxt;
            M3LinearProgress bar;
            Border[] stepDots;
            ShowView(BuildProgressView("Soniva を削除しています", out statusTxt, out pctTxt, out bar, out stepDots), dir: 1, showStepper: true, stepIndex: 1);
            bool purge = purgeUserData;
            Task.Run(() => {
                try {
                    InstallerCore.Uninstall(purge, (p, m) =>
                        Dispatcher.BeginInvoke(new Action(() => UpdateProgress(bar, statusTxt, pctTxt, stepDots, p, m))));
                    Dispatcher.BeginInvoke(new Action(() => {
                        stepper.SetStep(2, true);
                        After(520, () => {
                            SetBusy(false);
                            ShowView(BuildFinishView(wasUpdate: false, isUninstall: true), dir: 1, showStepper: false, stepIndex: 2);
                        });
                    }));
                } catch (Exception ex) {
                    Dispatcher.BeginInvoke(new Action(() => ShowError(ex.Message)));
                }
            });
        }

        private void ShowError(string message) {
            SetBusy(false);
            ShowView(BuildErrorView(message), dir: 1, showStepper: false, stepIndex: 2);
        }

        private static void UpdateProgress(M3LinearProgress bar, TextBlock status, TextBlock pctTxt, Border[] dots, int pct, string msg) {
            int c = Math.Max(0, Math.Min(100, pct));
            status.Text = msg;
            if (bar.Indeterminate && c >= 20) bar.SetIndeterminate(false);
            bar.BeginAnimation(M3LinearProgress.ValueProperty, Spline(c / 100.0, 420, M3.EmphDecel, 0));
            pctTxt.Text = bar.Indeterminate ? "" : c + "%";

            int[] thresholds = new[] { 22, 82, 95 };
            for (int i = 0; i < dots.Length && i < thresholds.Length; i++) {
                if (c >= thresholds[i] && dots[i].Child.Opacity < 0.5) {
                    dots[i].Background = M3.Br(M3.Primary);
                    Fade(dots[i].Child, 1.0, 220);
                }
            }
        }

        private void After(int ms, Action a) {
            var t = new DispatcherTimer(DispatcherPriority.Normal, Dispatcher) { Interval = TimeSpan.FromMilliseconds(ms) };
            t.Tick += (s, e) => { t.Stop(); a(); };
            t.Start();
        }

        // ---------------------------------------------------------------- M3 Expressive components

        // Mobile SetupActivity BtnSize.L Hero Button ("開始" / "音楽を聴く"):
        // 72px stadium pill that morphs its corner radius (36px -> 18px) & squishes to 0.95 on press!
        private FrameworkElement MakeExpressiveHeroButton(string label, string icon, double width, double height, Action onClick) {
            var scale = new ScaleTransform(1, 1);
            var host = new Grid {
                Width = width,
                Height = height,
                RenderTransformOrigin = new Point(0.5, 0.5),
                RenderTransform = scale,
            };
            double restR = height * 0.5;
            double pressR = 18.0;

            var ring = new Border {
                CornerRadius = new CornerRadius(restR + 5),
                Margin = new Thickness(-5),
                BorderThickness = new Thickness(3),
                BorderBrush = M3.Br(M3.Secondary),
                Opacity = 0,
                IsHitTestVisible = false,
            };
            var bgShape = new Rectangle {
                RadiusX = restR,
                RadiusY = restR,
                Fill = M3.Br(M3.Primary),
            };
            var stateLayer = new Rectangle {
                RadiusX = restR,
                RadiusY = restR,
                Fill = M3.Br(M3.OnPrimary),
                Opacity = 0,
            };
            var content = new StackPanel {
                Orientation = Orientation.Horizontal,
                HorizontalAlignment = HorizontalAlignment.Center,
                VerticalAlignment = VerticalAlignment.Center,
                IsHitTestVisible = false,
            };
            if (icon != null) {
                var ic = SvgIcon(icon, 24, M3.Br(M3.OnPrimary));
                ic.Margin = new Thickness(0, 0, 10, 0);
                content.Children.Add(ic);
            }
            content.Children.Add(Label(label, 19, M3.OnPrimary, FontWeights.Bold, new Thickness(0, 0, 2, 1)));

            host.Children.Add(ring);
            host.Children.Add(bgShape);
            host.Children.Add(stateLayer);
            host.Children.Add(content);
            AutomationProperties.SetName(host, label);
            Wire(host, stateLayer, scale, ring, new[] { bgShape, stateLayer }, restR, pressR, onClick, null);
            return host;
        }

        private FrameworkElement MakeButton(string label, string icon, BtnKind kind, double width, double height, Action onClick) {
            Color bg = kind == BtnKind.Filled ? M3.Primary
                : kind == BtnKind.Danger ? M3.Error
                : kind == BtnKind.Tonal ? M3.SecondaryContainer
                : M3.Alpha(M3.Primary, 0);
            Color fg = kind == BtnKind.Filled ? M3.OnPrimary
                : kind == BtnKind.Danger ? M3.OnError
                : kind == BtnKind.Tonal ? M3.OnSecondaryContainer
                : M3.Primary;

            double restR = height * 0.5;
            double pressR = Math.Max(10, height * 0.26);
            var scale = new ScaleTransform(1, 1);
            var host = new Grid {
                Width = width,
                Height = height,
                RenderTransformOrigin = new Point(0.5, 0.5),
                RenderTransform = scale,
            };
            var ring = new Border {
                CornerRadius = new CornerRadius(restR + 4),
                Margin = new Thickness(-4),
                BorderThickness = new Thickness(2.5),
                BorderBrush = M3.Br(M3.Secondary),
                Opacity = 0,
                IsHitTestVisible = false,
            };
            var bgShape = new Rectangle { RadiusX = restR, RadiusY = restR, Fill = M3.Br(bg) };
            var layer = new Rectangle { RadiusX = restR, RadiusY = restR, Fill = M3.Br(fg), Opacity = 0 };
            var content = new StackPanel {
                Orientation = Orientation.Horizontal,
                HorizontalAlignment = HorizontalAlignment.Center,
                VerticalAlignment = VerticalAlignment.Center,
                IsHitTestVisible = false,
            };
            if (icon != null) {
                var ic = SvgIcon(icon, 17, M3.Br(fg));
                ic.Margin = new Thickness(0, 0, 8, 0);
                content.Children.Add(ic);
            }
            content.Children.Add(Label(label, kind == BtnKind.Text ? 13 : 14, fg, FontWeights.SemiBold, new Thickness(0, 0, 0, 1)));
            host.Children.Add(ring);
            host.Children.Add(bgShape);
            host.Children.Add(layer);
            host.Children.Add(content);
            AutomationProperties.SetName(host, label);
            Wire(host, layer, scale, ring, new[] { bgShape, layer }, restR, pressR, onClick, null);
            return host;
        }

        private ChoiceCard MakeChoiceCard(string title, string sub, Action onSelect) {
            var bodyBg = new SolidColorBrush(M3.SurfaceContainer);
            var titleFg = new SolidColorBrush(M3.OnSurface);
            var subFg = new SolidColorBrush(M3.OnSurfaceVariant);
            var checkCircleBg = new SolidColorBrush(M3.SecondaryContainer);
            var checkOpacity = new SolidColorBrush(M3.OnPrimary);

            var host = new Grid();
            var ring = new Border {
                CornerRadius = new CornerRadius(24),
                Margin = new Thickness(-4),
                BorderThickness = new Thickness(2.5),
                BorderBrush = M3.Br(M3.Secondary),
                Opacity = 0,
                IsHitTestVisible = false,
            };
            var body = new Border {
                CornerRadius = new CornerRadius(20),
                Background = bodyBg,
                Padding = new Thickness(16, 14, 16, 14),
            };
            var layer = new Border { CornerRadius = new CornerRadius(20), Background = M3.Br(M3.OnSurface), Opacity = 0 };

            var inner = new Grid { IsHitTestVisible = false };
            inner.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
            inner.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });

            var badge = new Border {
                Width = 36,
                Height = 36,
                CornerRadius = new CornerRadius(18),
                Background = checkCircleBg,
                VerticalAlignment = VerticalAlignment.Center,
                Margin = new Thickness(0, 0, 14, 0),
                Child = SvgIcon(ICON_CHECK, 18, checkOpacity),
            };
            var texts = new StackPanel { VerticalAlignment = VerticalAlignment.Center };
            texts.Children.Add(new TextBlock { Text = title, FontSize = 14, FontWeight = FontWeights.SemiBold, Foreground = titleFg });
            texts.Children.Add(new TextBlock { Text = sub, FontSize = 12, Foreground = subFg, Margin = new Thickness(0, 2, 0, 0) });
            Grid.SetColumn(texts, 1);
            inner.Children.Add(badge);
            inner.Children.Add(texts);
            body.Child = inner;

            var scale = new ScaleTransform(1, 1);
            host.RenderTransformOrigin = new Point(0.5, 0.5);
            host.RenderTransform = scale;
            host.Children.Add(ring);
            host.Children.Add(body);
            host.Children.Add(layer);
            AutomationProperties.SetName(host, title);
            Wire(host, layer, scale, ring, null, 20, 20, onSelect, null);

            return new ChoiceCard {
                Root = host,
                SetSelected = on => {
                    AnimateColor(bodyBg, on ? M3.PrimaryContainer : M3.SurfaceContainer, 220);
                    AnimateColor(titleFg, on ? M3.OnPrimaryContainer : M3.OnSurface, 220);
                    AnimateColor(subFg, on ? M3.OnPrimaryContainer : M3.OnSurfaceVariant, 220);
                    AnimateColor(checkCircleBg, on ? M3.Primary : M3.SecondaryContainer, 220);
                    Fade(badge.Child, on ? 1.0 : 0.0, 180);
                },
            };
        }

        private FrameworkElement MakeShortcutSwitch() {
            const string text = "デスクトップにショートカットを作成";
            var row = new Grid {
                HorizontalAlignment = HorizontalAlignment.Center,
                Background = Brushes.Transparent,
            };
            row.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
            row.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
            row.Children.Add(Label(text, 12.5, M3.OnSurfaceVariant, FontWeights.Normal, new Thickness(0, 0, 12, 1)));

            var trackBg = new SolidColorBrush(M3.SurfaceContainerHighest);
            var trackBorder = new SolidColorBrush(M3.Outline);
            var thumbFill = new SolidColorBrush(M3.Outline);
            var haloFill = new SolidColorBrush(M3.OnSurface);
            var move = new TranslateTransform(-9, 0);

            var sw = new Grid { Width = 48, Height = 28 };
            Grid.SetColumn(sw, 1);
            var ring = new Border {
                CornerRadius = new CornerRadius(18),
                Margin = new Thickness(-4),
                BorderThickness = new Thickness(2.5),
                BorderBrush = M3.Br(M3.Secondary),
                Opacity = 0,
                IsHitTestVisible = false,
            };
            var track = new Border { CornerRadius = new CornerRadius(14), BorderThickness = new Thickness(2), Background = trackBg, BorderBrush = trackBorder };
            var halo = new Ellipse {
                Width = 36, Height = 36, Margin = new Thickness(0, -4, 0, -4), Fill = haloFill, Opacity = 0,
                HorizontalAlignment = HorizontalAlignment.Center, VerticalAlignment = VerticalAlignment.Center,
                RenderTransform = move, IsHitTestVisible = false,
            };
            var thumb = new Ellipse {
                Width = 14, Height = 14, Fill = thumbFill,
                HorizontalAlignment = HorizontalAlignment.Center, VerticalAlignment = VerticalAlignment.Center,
                RenderTransform = move,
            };
            var check = SvgIcon(ICON_CHECK, 14, M3.Br(M3.OnPrimaryContainer));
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
                thumb.BeginAnimation(FrameworkElement.WidthProperty, Spline(on ? 21 : 14, ms, M3.EmphDecel, 0));
                thumb.BeginAnimation(FrameworkElement.HeightProperty, Spline(on ? 21 : 14, ms, M3.EmphDecel, 0));
                move.BeginAnimation(TranslateTransform.XProperty, Spline(on ? 9 : -9, ms, M3.EmphDecel, 0));
                check.BeginAnimation(UIElement.OpacityProperty, Spline(on ? 1 : 0, ms, M3.Standard, 0));
            };
            apply(0);
            AutomationProperties.SetName(row, text);
            Wire(row, halo, null, ring, null, 14, 14, () => { createDesktopShortcut = !createDesktopShortcut; apply(280); }, null);
            return row;
        }

        private static void Wire(
            FrameworkElement host,
            UIElement layer,
            ScaleTransform scale,
            UIElement ring,
            Rectangle[] morphShapes,
            double restRadius,
            double pressRadius,
            Action onClick,
            Action<bool> onHover) {

            host.Focusable = true;
            host.FocusVisualStyle = null;
            host.Cursor = Cursors.Hand;
            bool pressed = false;
            Action<double, int> morphCorner = (r, ms) => {
                if (morphShapes == null) return;
                foreach (var sh in morphShapes) {
                    sh.BeginAnimation(Rectangle.RadiusXProperty, Spline(r, ms, M3.EmphDecel, 0));
                    sh.BeginAnimation(Rectangle.RadiusYProperty, Spline(r, ms, M3.EmphDecel, 0));
                }
            };
            Action release = () => {
                morphCorner(restRadius, 300);
                if (scale == null) return;
                var spring = new DoubleAnimation(1.0, TimeSpan.FromMilliseconds(360)) {
                    EasingFunction = new BackEase { Amplitude = 0.85, EasingMode = EasingMode.EaseOut },
                };
                scale.BeginAnimation(ScaleTransform.ScaleXProperty, spring);
                scale.BeginAnimation(ScaleTransform.ScaleYProperty, spring);
            };
            host.MouseEnter += (s, e) => {
                Fade(layer, pressed ? 0.12 : 0.08, 140);
                if (onHover != null) onHover(true);
            };
            host.MouseLeave += (s, e) => {
                if (!pressed) Fade(layer, 0, 180);
                if (onHover != null) onHover(false);
            };
            host.MouseLeftButtonDown += (s, e) => {
                e.Handled = true;
                pressed = true;
                host.CaptureMouse();
                Fade(layer, 0.12, 80);
                morphCorner(pressRadius, 140);
                if (scale != null) {
                    var down = Spline(0.95, 130, M3.Standard, 0);
                    scale.BeginAnimation(ScaleTransform.ScaleXProperty, down);
                    scale.BeginAnimation(ScaleTransform.ScaleYProperty, down);
                }
            };
            host.LostMouseCapture += (s, e) => {
                if (!pressed) return;
                pressed = false;
                Fade(layer, 0, 180);
                release();
            };
            host.MouseLeftButtonUp += (s, e) => {
                if (!pressed) return;
                e.Handled = true;
                pressed = false;
                Point p = e.GetPosition(host);
                bool inside = p.X >= 0 && p.Y >= 0 && p.X <= host.ActualWidth && p.Y <= host.ActualHeight;
                host.ReleaseMouseCapture();
                Fade(layer, inside ? 0.08 : 0, 180);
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
                host.GotKeyboardFocus += (s, e) => { if (InputManager.Current.MostRecentInputDevice is KeyboardDevice) Fade(ring, 1, 140); };
                host.LostKeyboardFocus += (s, e) => Fade(ring, 0, 140);
            }
        }

        // ---------------------------------------------------------------- SetupActivity.show(i, dir) horizontal page transition

        private void ShowView(FrameworkElement next, int dir, bool showStepper, int stepIndex) {
            var old = currentView;
            currentView = next;

            // Top-left StepIndicator transition (hidden on Welcome & Finish, visible on middle steps — exact SetupActivity behavior!)
            if (showStepper) {
                stepper.SetStep(stepIndex, animate: dir != 0);
                stepper.BeginAnimation(UIElement.OpacityProperty, Spline(1, 280, M3.EmphDecel, 0));
                stepperShift.BeginAnimation(TranslateTransform.YProperty, Spline(0, 320, M3.EmphDecel, 0));
            } else {
                stepper.BeginAnimation(UIElement.OpacityProperty, Spline(0, 200, M3.EmphAccel, 0));
                stepperShift.BeginAnimation(TranslateTransform.YProperty, Spline(-10, 220, M3.EmphAccel, 0));
            }

            if (old != null) {
                old.IsHitTestVisible = false;
                var fade = Spline(0, 190, M3.EmphAccel, 0);
                fade.Completed += (s, e) => stageHost.Children.Remove(old);
                old.BeginAnimation(UIElement.OpacityProperty, fade);
                var ot = old.RenderTransform as TranslateTransform;
                if (ot != null && dir != 0) {
                    ot.BeginAnimation(TranslateTransform.XProperty, Spline(-64.0 * dir, 240, M3.EmphAccel, 0));
                }
            }

            var tr = new TranslateTransform(dir * 64.0, 0);
            next.RenderTransform = tr;
            next.Opacity = dir == 0 ? 1.0 : 0.0;
            stageHost.Children.Add(next);

            if (dir != 0) {
                next.BeginAnimation(UIElement.OpacityProperty, Spline(1, 320, M3.EmphDecel, 40));
                tr.BeginAnimation(TranslateTransform.XProperty, Spline(0, 380, M3.EmphDecel, 40));
            }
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
