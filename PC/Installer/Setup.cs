using System;
using System.Diagnostics;
using System.Drawing;
using System.IO;
using System.IO.Compression;
using System.Reflection;
using System.Text;
using System.Threading.Tasks;
using System.Windows.Forms;
using Microsoft.Win32;

namespace PhoneDropInstaller
{
    internal static class Program
    {
        [STAThread]
        static void Main()
        {
            Application.EnableVisualStyles();
            Application.SetCompatibleTextRenderingDefault(false);
            Application.Run(new SetupForm());
        }
    }

    internal sealed class SetupForm : Form
    {
        private readonly TextBox _tbPath;
        private readonly Button _btnBrowse;
        private readonly CheckBox _chkDesktop;
        private readonly CheckBox _chkAutoStart;
        private readonly CheckBox _chkLaunch;
        private readonly ProgressBar _progress;
        private readonly Label _lblStatus;
        private readonly Button _btnInstall;
        private readonly Button _btnCancel;

        public SetupForm()
        {
            Text = "PhoneDrop 安装程序";
            ClientSize = new Size(480, 320);
            FormBorderStyle = FormBorderStyle.FixedDialog;
            MaximizeBox = false;
            StartPosition = FormStartPosition.CenterScreen;
            Font = new Font("Microsoft YaHei UI", 9.5f);
            BackColor = Color.White;

            try { Icon = Icon.ExtractAssociatedIcon(Application.ExecutablePath); } catch { }

            var lblTitle = new Label
            {
                Text = "安装 PhoneDrop 电脑端",
                Font = new Font("Microsoft YaHei UI", 14f, FontStyle.Bold),
                ForeColor = Color.FromArgb(21, 101, 192),
                Location = new Point(24, 18),
                AutoSize = true
            };

            var lblSub = new Label
            {
                Text = "跨设备文件与文本互传套件（PC 端安装向导）",
                ForeColor = Color.FromArgb(90, 98, 110),
                Location = new Point(24, 52),
                AutoSize = true
            };

            var lblDir = new Label
            {
                Text = "安装目录：",
                Location = new Point(24, 90),
                AutoSize = true
            };

            _tbPath = new TextBox
            {
                Text = GetDefaultInstallDir(),
                Location = new Point(24, 114),
                Size = new Size(346, 26)
            };

            _btnBrowse = new Button
            {
                Text = "浏览…",
                Location = new Point(378, 112),
                Size = new Size(78, 28)
            };
            _btnBrowse.Click += (s, e) =>
            {
                using (var dlg = new FolderBrowserDialog())
                {
                    dlg.Description = "选择 PhoneDrop 安装目录";
                    dlg.SelectedPath = _tbPath.Text;
                    if (dlg.ShowDialog(this) == DialogResult.OK)
                    {
                        var p = dlg.SelectedPath;
                        if (!p.TrimEnd('\\').EndsWith("PhoneDrop", StringComparison.OrdinalIgnoreCase))
                            p = Path.Combine(p, "PhoneDrop");
                        _tbPath.Text = p;
                    }
                }
            };

            _chkDesktop = new CheckBox
            {
                Text = "创建桌面快捷方式",
                Checked = true,
                Location = new Point(24, 156),
                AutoSize = true
            };

            _chkAutoStart = new CheckBox
            {
                Text = "开机自动静默启动",
                Checked = true,
                Location = new Point(200, 156),
                AutoSize = true
            };

            _chkLaunch = new CheckBox
            {
                Text = "安装完成后立即启动 PhoneDrop",
                Checked = true,
                Location = new Point(24, 186),
                AutoSize = true
            };

            _progress = new ProgressBar
            {
                Location = new Point(24, 224),
                Size = new Size(432, 18),
                Style = ProgressBarStyle.Continuous
            };

            _lblStatus = new Label
            {
                Text = "准备就绪，点击「立即安装」开始。",
                ForeColor = Color.FromArgb(90, 98, 110),
                Location = new Point(24, 248),
                Size = new Size(432, 20)
            };

            _btnInstall = new Button
            {
                Text = "立即安装",
                BackColor = Color.FromArgb(21, 101, 192),
                ForeColor = Color.White,
                FlatStyle = FlatStyle.Flat,
                Location = new Point(268, 276),
                Size = new Size(100, 32)
            };
            _btnInstall.FlatAppearance.BorderSize = 0;
            _btnInstall.Click += async (s, e) => await RunInstallAsync();

            _btnCancel = new Button
            {
                Text = "取消",
                Location = new Point(376, 276),
                Size = new Size(80, 32)
            };
            _btnCancel.Click += (s, e) => Close();

            Controls.AddRange(new Control[]
            {
                lblTitle, lblSub, lblDir, _tbPath, _btnBrowse,
                _chkDesktop, _chkAutoStart, _chkLaunch,
                _progress, _lblStatus, _btnInstall, _btnCancel
            });
        }

        private static bool HasDotNet9Runtime()
        {
            try
            {
                var baseDir = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.ProgramFiles), "dotnet", "shared");
                var desktop = Path.Combine(baseDir, "Microsoft.WindowsDesktop.App");
                var aspnet = Path.Combine(baseDir, "Microsoft.AspNetCore.App");
                bool hasDesktop = Directory.Exists(desktop) && Directory.GetDirectories(desktop, "9.*").Length > 0;
                bool hasAspNet = Directory.Exists(aspnet) && Directory.GetDirectories(aspnet, "9.*").Length > 0;
                return hasDesktop && hasAspNet;
            }
            catch { return true; }
        }

        private static string GetDefaultInstallDir()
        {
            if (Directory.Exists(@"E:\")) return @"E:\PhoneDrop";
            if (Directory.Exists(@"D:\")) return @"D:\PhoneDrop";
            return Path.Combine(
                Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData),
                "Programs", "PhoneDrop");
        }

        private void SetUiBusy(bool busy)
        {
            _tbPath.Enabled = !busy;
            _btnBrowse.Enabled = !busy;
            _chkDesktop.Enabled = !busy;
            _chkAutoStart.Enabled = !busy;
            _chkLaunch.Enabled = !busy;
            _btnInstall.Enabled = !busy;
            _btnCancel.Enabled = !busy;
        }

        private async Task RunInstallAsync()
        {
            var targetDir = _tbPath.Text.Trim();
            if (string.IsNullOrEmpty(targetDir))
            {
                MessageBox.Show(this, "请先选择有效的安装目录。", "提示", MessageBoxButtons.OK, MessageBoxIcon.Warning);
                return;
            }

            SetUiBusy(true);
            _progress.Style = ProgressBarStyle.Marquee;
            _lblStatus.Text = "正在停止旧版进程并准备目录…";

            var createDesktop = _chkDesktop.Checked;
            var autoStart = _chkAutoStart.Checked;
            var launchAfter = _chkLaunch.Checked;

            try
            {
                await Task.Run(() =>
                {
                    StopRunningPhoneDrop(targetDir);
                    Directory.CreateDirectory(targetDir);

                    Invoke(new Action(() => _lblStatus.Text = "正在解压程序文件，请稍候…"));
                    ExtractPayload(targetDir);

                    Invoke(new Action(() => _lblStatus.Text = "正在创建快捷方式与系统配置…"));
                    var exePath = Path.Combine(targetDir, "PhoneDrop.exe");
                    if (createDesktop)
                    {
                        var desktopLnk = Path.Combine(
                            Environment.GetFolderPath(Environment.SpecialFolder.DesktopDirectory),
                            "PhoneDrop.lnk");
                        CreateShortcut(desktopLnk, exePath, targetDir, "PhoneDrop 跨设备文件与文本互传");
                    }

                    var startMenuDir = Path.Combine(
                        Environment.GetFolderPath(Environment.SpecialFolder.Programs),
                        "PhoneDrop");
                    Directory.CreateDirectory(startMenuDir);
                    CreateShortcut(
                        Path.Combine(startMenuDir, "PhoneDrop.lnk"),
                        exePath,
                        targetDir,
                        "PhoneDrop 跨设备文件与文本互传");

                    if (autoStart)
                    {
                        using (var k = Registry.CurrentUser.OpenSubKey(@"Software\Microsoft\Windows\CurrentVersion\Run", true))
                        {
                            if (k != null) k.SetValue("PhoneDrop", "\"" + exePath + "\" --minimized");
                        }
                    }

                    RegisterContextMenu(exePath, targetDir);
                    CreateUninstaller(targetDir, exePath);
                });

                _progress.Style = ProgressBarStyle.Continuous;
                _progress.Value = 100;
                _lblStatus.Text = "安装完成！";

                var exe = Path.Combine(targetDir, "PhoneDrop.exe");
                var missingRuntime = !HasDotNet9Runtime();
                if (launchAfter && File.Exists(exe) && !missingRuntime)
                {
                    Process.Start(new ProcessStartInfo(exe) { WorkingDirectory = targetDir, UseShellExecute = true });
                }

                if (missingRuntime)
                {
                    var msg = "PhoneDrop 已安装到：\n" + targetDir + "\n\n" +
                              "检测到当前电脑尚未安装 .NET 9 Desktop / ASP.NET Core 运行时，\n" +
                              "请先安装 .NET 9.0 运行时后再启动 PhoneDrop。是否立即打开官方下载页面？";
                    if (MessageBox.Show(this, msg, "安装完成（需安装 .NET 9 运行时）", MessageBoxButtons.YesNo, MessageBoxIcon.Information) == DialogResult.Yes)
                    {
                        Process.Start(new ProcessStartInfo("https://dotnet.microsoft.com/zh-cn/download/dotnet/9.0") { UseShellExecute = true });
                    }
                }
                else
                {
                    MessageBox.Show(this, "PhoneDrop 已成功安装到：\n" + targetDir, "安装完成", MessageBoxButtons.OK, MessageBoxIcon.Information);
                }
                Close();
            }
            catch (Exception ex)
            {
                _progress.Style = ProgressBarStyle.Continuous;
                _progress.Value = 0;
                _lblStatus.Text = "安装失败：" + ex.Message;
                SetUiBusy(false);
                MessageBox.Show(this, "安装过程中出错：\n" + ex.Message, "安装失败", MessageBoxButtons.OK, MessageBoxIcon.Error);
            }
        }

        private static void StopRunningPhoneDrop(string targetDir)
        {
            foreach (var p in Process.GetProcessesByName("PhoneDrop"))
            {
                try
                {
                    var mod = p.MainModule;
                    var fn = mod != null ? mod.FileName : null;
                    if (string.IsNullOrEmpty(fn) || fn.StartsWith(targetDir, StringComparison.OrdinalIgnoreCase))
                    {
                        p.Kill();
                        p.WaitForExit(3000);
                    }
                }
                catch { }
            }
        }

        private static void ExtractPayload(string targetDir)
        {
            var asm = Assembly.GetExecutingAssembly();
            using (var s = asm.GetManifestResourceStream("PhoneDropPayload.zip"))
            {
                if (s == null) throw new InvalidOperationException("安装包内嵌数据损坏。");
                using (var archive = new ZipArchive(s, ZipArchiveMode.Read))
                {
                    var fullTargetRoot = Path.GetFullPath(targetDir).TrimEnd(Path.DirectorySeparatorChar) + Path.DirectorySeparatorChar;
                    foreach (var entry in archive.Entries)
                    {
                        if (string.IsNullOrEmpty(entry.Name)) continue;
                        var destPath = Path.GetFullPath(Path.Combine(targetDir, entry.FullName));
                        if (!destPath.StartsWith(fullTargetRoot, StringComparison.OrdinalIgnoreCase))
                            continue;
                        // 保留已有用户配置
                        if (entry.FullName.Replace('\\', '/').Equals("data/config.json", StringComparison.OrdinalIgnoreCase)
                            && File.Exists(destPath))
                            continue;
                        Directory.CreateDirectory(Path.GetDirectoryName(destPath));
                        entry.ExtractToFile(destPath, true);
                    }
                }
            }
        }

        private static void CreateShortcut(string shortcutPath, string targetExe, string workingDir, string description)
        {
            var shellType = Type.GetTypeFromProgID("WScript.Shell");
            if (shellType == null) return;
            dynamic shell = Activator.CreateInstance(shellType);
            dynamic lnk = shell.CreateShortcut(shortcutPath);
            lnk.TargetPath = targetExe;
            lnk.WorkingDirectory = workingDir;
            lnk.Description = description;
            lnk.IconLocation = targetExe + ",0";
            lnk.Save();
        }

        private static void RegisterContextMenu(string exePath, string targetDir)
        {
            var cmd = "\"" + exePath + "\" \"%1\"";
            string[] roots = new string[]
            {
                @"Software\Classes\*\shell\PhoneDrop",
                @"Software\Classes\Directory\shell\PhoneDrop"
            };
            foreach (var sub in roots)
            {
                using (var k = Registry.CurrentUser.CreateSubKey(sub))
                {
                    if (k != null)
                    {
                        k.SetValue("", "用 PhoneDrop 发送到手机");
                        k.SetValue("Icon", exePath);
                    }
                }
                using (var ck = Registry.CurrentUser.CreateSubKey(sub + @"\command"))
                {
                    if (ck != null) ck.SetValue("", cmd);
                }
            }

            var sendToLnk = Path.Combine(
                Environment.GetFolderPath(Environment.SpecialFolder.SendTo),
                "PhoneDrop (发送到手机).lnk");
            CreateShortcut(sendToLnk, exePath, targetDir, "用 PhoneDrop 发送到手机");
        }

        private static void CreateUninstaller(string targetDir, string exePath)
        {
            var uninstallBat = Path.Combine(targetDir, "Uninstall.bat");
            var desktopLnk = Path.Combine(
                Environment.GetFolderPath(Environment.SpecialFolder.DesktopDirectory),
                "PhoneDrop.lnk");
            var sendToLnk = Path.Combine(
                Environment.GetFolderPath(Environment.SpecialFolder.SendTo),
                "PhoneDrop (发送到手机).lnk");
            var startMenuDir = Path.Combine(
                Environment.GetFolderPath(Environment.SpecialFolder.Programs),
                "PhoneDrop");

            var bat = new StringBuilder();
            bat.AppendLine("@echo off");
            bat.AppendLine("chcp 65001 >nul");
            bat.AppendLine("taskkill /F /IM PhoneDrop.exe >nul 2>&1");
            bat.AppendLine("reg delete \"HKCU\\Software\\Microsoft\\Windows\\CurrentVersion\\Run\" /v PhoneDrop /f >nul 2>&1");
            bat.AppendLine("reg delete \"HKCU\\Software\\Classes\\*\\shell\\PhoneDrop\" /f >nul 2>&1");
            bat.AppendLine("reg delete \"HKCU\\Software\\Classes\\Directory\\shell\\PhoneDrop\" /f >nul 2>&1");
            bat.AppendLine("reg delete \"HKCU\\Software\\Microsoft\\Windows\\CurrentVersion\\Uninstall\\PhoneDrop\" /f >nul 2>&1");
            bat.AppendLine("del /F /Q \"" + desktopLnk + "\" >nul 2>&1");
            bat.AppendLine("del /F /Q \"" + sendToLnk + "\" >nul 2>&1");
            bat.AppendLine("rmdir /S /Q \"" + startMenuDir + "\" >nul 2>&1");
            bat.AppendLine("start /b \"\" cmd /c \"timeout /t 1 /nobreak >nul & rmdir /S /Q \\\"" + targetDir + "\\\"\"");
            bat.AppendLine("echo PhoneDrop 已卸载。");
            File.WriteAllText(uninstallBat, bat.ToString(), new UTF8Encoding(false));

            using (var k = Registry.CurrentUser.CreateSubKey(@"Software\Microsoft\Windows\CurrentVersion\Uninstall\PhoneDrop"))
            {
                if (k != null)
                {
                    k.SetValue("DisplayName", "PhoneDrop");
                    k.SetValue("DisplayVersion", "1.0.0");
                    k.SetValue("Publisher", "PhoneDrop");
                    k.SetValue("InstallLocation", targetDir);
                    k.SetValue("DisplayIcon", exePath);
                    k.SetValue("UninstallString", "cmd.exe /c \"\"" + uninstallBat + "\"\"");
                    k.SetValue("NoModify", 1, RegistryValueKind.DWord);
                    k.SetValue("NoRepair", 1, RegistryValueKind.DWord);
                }
            }
        }
    }
}
