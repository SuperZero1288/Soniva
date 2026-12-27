using System;
using System.Diagnostics;
using System.Drawing;
using System.Drawing.Drawing2D;
using System.IO;
using System.IO.Compression;
using System.Reflection;
using System.Text;
using System.Threading;
using System.Threading.Tasks;
using System.Windows.Forms;
using Microsoft.Win32;

// Completely custom Windows .exe Installer / Updater / Downgrader / Uninstaller for Soniva Desktop.
// Zero MSI, zero Inno Setup, zero external NuGet packages — compiles natively with Windows built-in csc.exe (.NET 4.x).
// Supports:
//  - Per-user install to %LOCALAPPDATA%\Programs\Soniva (zero UAC prompt)
//  - Overwrite update AND downgrade (FORM 1.0 version comparison, NEVER blocks downgrade!)
//  - Clean Uninstall (with optional user data removal checkbox; %APPDATA%\Soniva preserved by default)
//  - Silent CLI mode for in-app GitHubUpdater: /silent /relaunch /uninstall /purge-data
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
            if (preA.Length == 0) return 1;  // release > prerelease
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

    internal static class InstallerCore {
        public const string AppName = "Soniva";
        public const string Publisher = "SuperZero1288";
        public const string PayloadResource = "SonivaPayload.zip";
        public const string VersionResource = "SonivaVersion.txt";
        public const string UninstallRegPath = @"Software\Microsoft\Windows\CurrentVersion\Uninstall\Soniva";

        public static string InstallDir {
            get { return Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "Programs", AppName); }
        }
        public static string UserDataDir {
            get { return Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.ApplicationData), AppName); }
        }
        public static string UserCacheDir {
            get { return Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), AppName, "Cache"); }
        }
        public static string StartMenuLink {
            get { return Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.Programs), AppName + ".lnk"); }
        }
        public static string DesktopLink {
            get { return Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.DesktopDirectory), AppName + ".lnk"); }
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
                string vf = Path.Combine(InstallDir, "version.txt");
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

        public static void InstallOrReplace(bool createDesktopShortcut, bool relaunch, Action<int, string> progress) {
            string ver = PayloadVersion();
            progress(5, "準備しています…");
            StopRunningSoniva(m => progress(12, m));

            string dir = InstallDir;
            string parent = Path.GetDirectoryName(dir);
            if (!Directory.Exists(parent)) Directory.CreateDirectory(parent);

            string stageDir = Path.Combine(parent, AppName + ".staging_" + Guid.NewGuid().ToString("N").Substring(0, 8));
            string backupDir = Path.Combine(parent, AppName + ".backup_" + Guid.NewGuid().ToString("N").Substring(0, 8));

            try {
                progress(18, "ファイルを展開しています…");
                using (var resStream = Assembly.GetExecutingAssembly().GetManifestResourceStream(PayloadResource)) {
                    if (resStream == null) throw new InvalidOperationException("インストーラーにアプリ本体が同梱されていません。");
                    using (var zip = new ZipArchive(resStream, ZipArchiveMode.Read)) {
                        int total = Math.Max(1, zip.Entries.Count);
                        int done = 0;
                        string stageRoot = Path.GetFullPath(stageDir);
                        if (!stageRoot.EndsWith(Path.DirectorySeparatorChar.ToString())) stageRoot += Path.DirectorySeparatorChar;
                        foreach (var entry in zip.Entries) {
                            string rel = entry.FullName.Replace('/', Path.DirectorySeparatorChar);
                            if (rel.StartsWith(AppName + Path.DirectorySeparatorChar, StringComparison.OrdinalIgnoreCase)) {
                                rel = rel.Substring(AppName.Length + 1);
                            }
                            if (string.IsNullOrEmpty(rel)) { done++; continue; }
                            string dest = Path.GetFullPath(Path.Combine(stageDir, rel));
                            // Guard against zip-slip path traversal
                            if (!dest.StartsWith(stageRoot, StringComparison.OrdinalIgnoreCase)) continue;
                            if (entry.FullName.EndsWith("/")) {
                                Directory.CreateDirectory(dest);
                            } else {
                                Directory.CreateDirectory(Path.GetDirectoryName(dest));
                                entry.ExtractToFile(dest, true);
                            }
                            done++;
                            if (done % 12 == 0 || done == total) {
                                progress(18 + (done * 60) / total, "展開中 (" + done + "/" + total + ")…");
                            }
                        }
                    }
                }

                // Write FORM version & self-copy as Uninstall.exe inside install folder
                File.WriteAllText(Path.Combine(stageDir, "version.txt"), ver, Encoding.UTF8);
                string selfExe = Assembly.GetExecutingAssembly().Location;
                string uninstallExe = Path.Combine(stageDir, "Uninstall.exe");
                File.Copy(selfExe, uninstallExe, true);

                // Atomic directory swap (preserves %APPDATA%\Soniva user data 100%)
                progress(82, "インストール先を更新しています…");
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

                string mainExe = Path.Combine(dir, "Soniva.exe");
                progress(90, "ショートカットとシステム登録を作成しています…");
                CreateShortcut(StartMenuLink, mainExe, dir, "Soniva Desktop Music Client");
                if (createDesktopShortcut) CreateShortcut(DesktopLink, mainExe, dir, "Soniva Desktop Music Client");
                RegisterUninstallKey(dir, mainExe, Path.Combine(dir, "Uninstall.exe"), ver);

                progress(100, "完了しました (FORM " + ver + ")");
                if (relaunch && File.Exists(mainExe)) {
                    Process.Start(new ProcessStartInfo(mainExe) { WorkingDirectory = dir, UseShellExecute = true });
                }
            } finally {
                if (Directory.Exists(stageDir)) { try { Directory.Delete(stageDir, true); } catch { } }
            }
        }

        public static void Uninstall(bool purgeUserData, Action<int, string> progress) {
            progress(10, "起動中の Soniva を終了しています…");
            StopRunningSoniva(m => progress(20, m));

            progress(40, "ショートカットと登録情報を削除しています…");
            TryDeleteFile(StartMenuLink);
            TryDeleteFile(DesktopLink);
            try { Registry.CurrentUser.DeleteSubKeyTree(UninstallRegPath, false); } catch { }

            if (purgeUserData) {
                progress(65, "ユーザーデータ (%APPDATA%\\Soniva) を削除しています…");
                TryDeleteDir(UserDataDir);
                TryDeleteDir(UserCacheDir);
            }

            progress(85, "アプリ本体を削除しています…");
            string dir = InstallDir;
            string selfExe = Path.GetFullPath(Assembly.GetExecutingAssembly().Location);
            bool runningInsideInstallDir = Directory.Exists(dir) &&
                selfExe.StartsWith(Path.GetFullPath(dir), StringComparison.OrdinalIgnoreCase);

            if (Directory.Exists(dir)) {
                if (!runningInsideInstallDir) {
                    TryDeleteDir(dir);
                } else {
                    // Remove all sibling files now, then schedule deferred self-delete of Uninstall.exe + dir after exit
                    foreach (var f in Directory.GetFiles(dir, "*", SearchOption.AllDirectories)) {
                        if (string.Equals(Path.GetFullPath(f), selfExe, StringComparison.OrdinalIgnoreCase)) continue;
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
                foreach (var f in Directory.GetFiles(installDir, "*", SearchOption.AllDirectories)) {
                    totalBytes += new FileInfo(f).Length;
                }
            } catch { }
            using (var k = Registry.CurrentUser.CreateSubKey(UninstallRegPath)) {
                k.SetValue("DisplayName", "Soniva Desktop");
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

    internal sealed class InstallerForm : Form {
        private readonly bool uninstallMode;
        private readonly string payloadVer = InstallerCore.PayloadVersion();
        private readonly string installedVer = InstallerCore.InstalledVersion();
        private readonly Label statusLbl;
        private readonly ProgressBar bar;
        private readonly CheckBox optCheck;
        private readonly Button primaryBtn;
        private readonly Button secondaryBtn;
        private readonly Button cancelBtn;

        public InstallerForm(bool forceUninstall) {
            uninstallMode = forceUninstall || !InstallerCore.HasPayload();
            Text = "Soniva セットアップ";
            ClientSize = new Size(490, 320);
            FormBorderStyle = FormBorderStyle.FixedDialog;
            MaximizeBox = false;
            StartPosition = FormStartPosition.CenterScreen;
            BackColor = Color.FromArgb(20, 20, 24);
            ForeColor = Color.FromArgb(242, 242, 246);
            Font = new Font("Yu Gothic UI", 9.5f);

            var title = new Label {
                Text = "Soniva Desktop",
                Font = new Font("Yu Gothic UI", 18f, FontStyle.Bold),
                ForeColor = Color.White,
                Location = new Point(26, 22),
                AutoSize = true,
            };
            string modeDesc;
            string primaryText;
            if (uninstallMode) {
                modeDesc = installedVer != null
                    ? "インストール済みバージョン: FORM " + installedVer + "\nSoniva をこの PC からアンインストールします。"
                    : "Soniva をこの PC からアンインストールします。";
                primaryText = "アンインストール";
            } else if (installedVer == null) {
                modeDesc = "バージョン FORM " + payloadVer + " をインストールします。\nインストール先: " + InstallerCore.InstallDir;
                primaryText = "インストール";
            } else {
                int cmp = FormVersion.Compare(payloadVer, installedVer);
                if (cmp > 0) {
                    modeDesc = "アップデート: FORM " + installedVer + " → FORM " + payloadVer + "\n設定やアカウント・セットリストはそのまま保持されます。";
                    primaryText = "アップデート";
                } else if (cmp < 0) {
                    modeDesc = "ダウングレード: FORM " + installedVer + " → FORM " + payloadVer + "\n設定やアカウント・セットリストを保持したままバージョンを戻します。";
                    primaryText = "ダウングレード";
                } else {
                    modeDesc = "同じバージョン (FORM " + payloadVer + ") が既にインストールされています。\n上書き再インストールまたはアンインストールを選択できます。";
                    primaryText = "上書き再インストール";
                }
            }

            var desc = new Label {
                Text = modeDesc,
                ForeColor = Color.FromArgb(186, 186, 198),
                Location = new Point(28, 66),
                Size = new Size(434, 52),
            };

            optCheck = new CheckBox {
                Text = uninstallMode
                    ? "設定・アカウント・セットリスト等のユーザーデータも削除する"
                    : "デスクトップにショートカットを作成する",
                Checked = !uninstallMode,
                ForeColor = Color.FromArgb(220, 220, 230),
                Location = new Point(28, 130),
                AutoSize = true,
            };

            bar = new ProgressBar {
                Location = new Point(28, 174),
                Size = new Size(434, 18),
                Minimum = 0,
                Maximum = 100,
                Style = ProgressBarStyle.Continuous,
            };

            statusLbl = new Label {
                Text = "準備完了",
                ForeColor = Color.FromArgb(156, 156, 172),
                Location = new Point(28, 200),
                Size = new Size(434, 36),
            };

            primaryBtn = MakeButton(primaryText, Color.FromArgb(103, 80, 164), Color.White, new Point(312, 256), 150);
            primaryBtn.Click += (s, e) => RunAction(uninstallMode);

            secondaryBtn = MakeButton("アンインストール", Color.FromArgb(46, 46, 54), Color.FromArgb(235, 130, 130), new Point(28, 256), 140);
            secondaryBtn.Visible = !uninstallMode && installedVer != null;
            secondaryBtn.Click += (s, e) => {
                var r = MessageBox.Show(this, "Soniva をアンインストールしますか？\n(ユーザーデータは保持されます)", "確認", MessageBoxButtons.YesNo, MessageBoxIcon.Question);
                if (r == DialogResult.Yes) RunAction(true);
            };

            cancelBtn = MakeButton("閉じる", Color.FromArgb(46, 46, 54), Color.White, new Point(214, 256), 88);
            cancelBtn.Click += (s, e) => Close();

            Controls.AddRange(new Control[] { title, desc, optCheck, bar, statusLbl, primaryBtn, secondaryBtn, cancelBtn });
        }

        private static Button MakeButton(string text, Color bg, Color fg, Point loc, int w) {
            var b = new Button {
                Text = text,
                BackColor = bg,
                ForeColor = fg,
                FlatStyle = FlatStyle.Flat,
                Location = loc,
                Size = new Size(w, 36),
                Cursor = Cursors.Hand,
            };
            b.FlatAppearance.BorderSize = 0;
            return b;
        }

        private async void RunAction(bool doUninstall) {
            primaryBtn.Enabled = false;
            secondaryBtn.Enabled = false;
            cancelBtn.Enabled = false;
            optCheck.Enabled = false;
            bool checkedOpt = optCheck.Checked;
            try {
                await Task.Run(() => {
                    Action<int, string> cb = (pct, msg) => BeginInvoke(new Action(() => {
                        bar.Value = Math.Max(0, Math.Min(100, pct));
                        statusLbl.Text = msg;
                    }));
                    if (doUninstall) InstallerCore.Uninstall(checkedOpt, cb);
                    else InstallerCore.InstallOrReplace(checkedOpt, relaunch: true, progress: cb);
                });
                cancelBtn.Text = "完了";
                cancelBtn.Enabled = true;
            } catch (Exception ex) {
                statusLbl.Text = "エラー: " + ex.Message;
                MessageBox.Show(this, ex.ToString(), "セットアップエラー", MessageBoxButtons.OK, MessageBoxIcon.Error);
                primaryBtn.Enabled = true;
                cancelBtn.Enabled = true;
            }
        }
    }

    internal static class Program {
        [STAThread]
        public static int Main(string[] args) {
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
            Application.EnableVisualStyles();
            Application.SetCompatibleTextRenderingDefault(false);
            Application.Run(new InstallerForm(uninstall));
            return 0;
        }
    }
}
