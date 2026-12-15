using System.Diagnostics;
using System.IO;
using Microsoft.Win32;
using Windows.Networking.Connectivity;
using Windows.Networking.NetworkOperators;

namespace PhoneDrop;

public static class SysTools
{
    private const string RuleName = "PhoneDrop";

    public static bool FirewallRuleOk(int port)
    {
        try
        {
            var psi = new ProcessStartInfo("netsh", $"advfirewall firewall show rule name={RuleName}")
            { UseShellExecute = false, CreateNoWindow = true, RedirectStandardOutput = true };
            using var p = Process.Start(psi)!;
            var o = p.StandardOutput.ReadToEnd(); p.WaitForExit(5000);
            return p.ExitCode == 0 && o.Contains(port.ToString());
        }
        catch { return false; }
    }

    /// <summary>Adds an inbound allow rule for all profiles (campus Wi-Fi is usually "Public"). Needs UAC.</summary>
    public static bool AddFirewallRule(int port)
    {
        try
        {
            var args = $"/c netsh advfirewall firewall delete rule name={RuleName} & " +
                       $"netsh advfirewall firewall add rule name={RuleName} dir=in action=allow protocol=TCP localport={port} profile=any";
            var psi = new ProcessStartInfo("cmd.exe", args) { Verb = "runas", UseShellExecute = true, WindowStyle = ProcessWindowStyle.Hidden };
            using var p = Process.Start(psi)!;
            p.WaitForExit(15000);
            return FirewallRuleOk(port);
        }
        catch { return false; } // user declined UAC
    }

    public static string? FindAdb(AppConfig cfg)
    {
        var cands = new List<string>();
        if (!string.IsNullOrWhiteSpace(cfg.AdbPath)) cands.Add(cfg.AdbPath!);
        cands.Add(@"E:\Android\sdk\platform-tools\adb.exe");
        var sdk = Environment.GetEnvironmentVariable("ANDROID_HOME") ?? Environment.GetEnvironmentVariable("ANDROID_SDK_ROOT");
        if (sdk != null) cands.Add(Path.Combine(sdk, "platform-tools", "adb.exe"));
        foreach (var dir in (Environment.GetEnvironmentVariable("PATH") ?? "").Split(';'))
            if (dir.Length > 0) cands.Add(Path.Combine(dir.Trim(), "adb.exe"));
        return cands.FirstOrDefault(File.Exists);
    }

    public static (bool ok, string msg) UsbReverse(AppConfig cfg)
    {
        var adb = FindAdb(cfg);
        if (adb == null) return (false, "没找到 adb.exe。请安装 Android platform-tools，或在 data\\config.json 里填写 AdbPath。");
        string Run(string a)
        {
            var psi = new ProcessStartInfo(adb, a) { UseShellExecute = false, CreateNoWindow = true, RedirectStandardOutput = true, RedirectStandardError = true };
            using var p = Process.Start(psi)!;
            var o = p.StandardOutput.ReadToEnd() + p.StandardError.ReadToEnd();
            p.WaitForExit(10000); return o.Trim();
        }
        var devs = Run("devices");
        var lines = devs.Split('\n').Skip(1).Select(s => s.Trim()).Where(s => s.Length > 0).ToList();
        if (lines.Count == 0) return (false, "没检测到手机。请用数据线连接，并在手机开发者选项里打开「USB 调试」，弹窗选「允许」。");
        if (lines.Any(l => l.EndsWith("unauthorized"))) return (false, "手机上有「允许 USB 调试吗？」弹窗，请点允许后再试。");
        var r = Run($"reverse tcp:{cfg.Port} tcp:{cfg.Port}");
        if (r.Length > 0 && !char.IsDigit(r[0]) && r.Contains("error", StringComparison.OrdinalIgnoreCase)) return (false, "adb reverse 失败：" + r);
        return (true, "USB 通道已建立。手机端 App 会通过 127.0.0.1 自动连上（App 里点「重新连接」）。");
    }

    public static bool GetAutoStart()
    {
        using var k = Registry.CurrentUser.OpenSubKey(@"Software\Microsoft\Windows\CurrentVersion\Run");
        return k?.GetValue("PhoneDrop") != null;
    }

    public static void SetAutoStart(bool on)
    {
        using var k = Registry.CurrentUser.OpenSubKey(@"Software\Microsoft\Windows\CurrentVersion\Run", true);
        if (k == null) return;
        if (on) k.SetValue("PhoneDrop", $"\"{Environment.ProcessPath}\" --minimized");
        else k.DeleteValue("PhoneDrop", false);
    }

    private static ConnectionProfile? FindShareableProfile()
    {
        try
        {
            return NetworkInformation.GetInternetConnectionProfile()
                ?? NetworkInformation.GetConnectionProfiles().FirstOrDefault(p =>
                {
                    try { return p.GetNetworkConnectivityLevel() != NetworkConnectivityLevel.None; }
                    catch { return false; }
                });
        }
        catch { return null; }
    }

    public static (bool isOn, string status) GetHotspotStatus()
    {
        try
        {
            var profile = FindShareableProfile();
            if (profile == null) return (false, "未检测到可用网络");
            var mgr = NetworkOperatorTetheringManager.CreateFromConnectionProfile(profile);
            return mgr.TetheringOperationalState switch
            {
                TetheringOperationalState.On => (true, "移动热点：已开启"),
                TetheringOperationalState.InTransition => (false, "移动热点：切换中…"),
                _ => (false, "移动热点：未开启")
            };
        }
        catch (Exception ex) { return (false, "移动热点不可用：" + ex.Message); }
    }

    public static async Task<(bool isOn, string status)> EnsureHotspotOnAsync()
    {
        try
        {
            var profile = FindShareableProfile();
            if (profile == null) return (false, "移动热点：等待网络连接…");
            var mgr = NetworkOperatorTetheringManager.CreateFromConnectionProfile(profile);
            if (mgr.TetheringOperationalState == TetheringOperationalState.On)
                return (true, "移动热点：已开启");
            if (mgr.TetheringOperationalState == TetheringOperationalState.InTransition)
                return (false, "移动热点：切换中…");

            var res = await mgr.StartTetheringAsync();
            if (res.Status == TetheringOperationStatus.Success)
                return (true, "移动热点：已自动开启");
            return (false, $"移动热点开启失败：{res.Status}");
        }
        catch (Exception ex) { return (false, "移动热点异常：" + ex.Message); }
    }
}
