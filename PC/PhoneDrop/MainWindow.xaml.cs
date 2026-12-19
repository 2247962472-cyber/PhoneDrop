using System.Collections.ObjectModel;
using System.ComponentModel;
using System.Diagnostics;
using System.IO;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Media.Imaging;
using System.Windows.Threading;
using QRCoder;
using Forms = System.Windows.Forms;

namespace PhoneDrop;

public partial class MainWindow : Window
{
    private readonly ObservableCollection<HistoryRecord> _items = new();
    private Forms.NotifyIcon? _tray;
    private readonly DispatcherTimer _timer = new() { Interval = TimeSpan.FromSeconds(2) };
    private bool _quit, _loading = true;

    public MainWindow()
    {
        InitializeComponent();
        var cfg = App.Config;
        foreach (var h in App.History.Items.TakeLast(500).Reverse()) _items.Add(h);
        HistList.ItemsSource = _items;
        foreach (ComboBoxItem i in ModeBox.Items) if ((string)i.Tag == cfg.OrganizeMode) ModeBox.SelectedItem = i;
        if (ModeBox.SelectedItem == null) ModeBox.SelectedIndex = 0;
        AutoStartBox.IsChecked = cfg.AutoStart;
        AutoHotspotBox.IsChecked = cfg.AutoKeepHotspot;
        HotspotStatusText.Text = App.HotspotStatus;
        RootText.Text = "保存位置：" + cfg.ReceiveRoot;
        _loading = false;

        App.HotspotStatusChanged += () => Dispatcher.BeginInvoke(() => HotspotStatusText.Text = App.HotspotStatus);

        App.Server.HistoryAdded += r => Dispatcher.BeginInvoke(() =>
        {
            _items.Insert(0, r);
            if (r.Status == "完成" && _tray != null && !IsVisible)
            {
                var tip = r.Kind == "text" ? $"收到文本：{Fmt.TextPreview(r.TextContent)}" : $"{r.Direction}：{r.Name}";
                _tray.ShowBalloonTip(2000, "PhoneDrop", tip, Forms.ToolTipIcon.None);
            }
        });
        App.Outbox.Changed += () => Dispatcher.BeginInvoke(RefreshStatus);
        App.Server.UploadProgress += (n, d, t) => Dispatcher.BeginInvoke(() =>
            OutboxText.Text = t > 0 && d < t ? $"正在接收 {n}  {Fmt.Bytes(d)} / {Fmt.Bytes(t)}" : OutboxText.Text);

        RefreshQr();
        RefreshStatus();
        _timer.Tick += (_, _) => RefreshStatus();
        _timer.Start();
        Loaded += async (_, _) => await CheckFirewallAsync(first: true);
    }

    // ---------- tray ----------
    public void InitTray()
    {
        _tray = new Forms.NotifyIcon
        {
            Icon = System.Drawing.Icon.ExtractAssociatedIcon(Environment.ProcessPath!),
            Text = "PhoneDrop 手机互传",
            Visible = true
        };
        var menu = new Forms.ContextMenuStrip();
        menu.Items.Add("打开主窗口", null, (_, _) => ShowMain());
        menu.Items.Add("打开接收目录", null, (_, _) => OpenRoot_Click(null!, null!));
        menu.Items.Add("退出", null, (_, _) => { _quit = true; _tray!.Visible = false; _tray.Dispose(); Application.Current.Shutdown(); });
        _tray.ContextMenuStrip = menu;
        _tray.DoubleClick += (_, _) => ShowMain();
    }

    public void ShowFromExternal() { ShowMain(); }

    public void QueueFromExternal(IEnumerable<string> paths)
    {
        int n = QueuePaths(paths);
        if (n > 0)
        {
            var online = App.Server.Devices.Any(d => (DateTime.Now - d.Value).TotalSeconds < 45);
            var tip = $"已加入发送队列：{n} 个文件" + (online ? "" : "（手机上线后自动接收）");
            try { _tray?.ShowBalloonTip(2500, "PhoneDrop", tip, Forms.ToolTipIcon.Info); } catch { }
        }
    }

    private void ShowMain() { Show(); WindowState = WindowState.Normal; Activate(); }

    protected override void OnClosing(CancelEventArgs e)
    {
        if (!_quit) { e.Cancel = true; Hide(); }
        base.OnClosing(e);
    }

    // ---------- status ----------
    private void RefreshQr()
    {
        try
        {
            using var gen = new QRCodeGenerator();
            var data = gen.CreateQrCode(NetInfo.PairUri(App.Config), QRCodeGenerator.ECCLevel.M);
            var png = new PngByteQRCode(data).GetGraphic(8);
            var bi = new BitmapImage();
            using var ms = new MemoryStream(png);
            bi.BeginInit(); bi.CacheOption = BitmapCacheOption.OnLoad; bi.StreamSource = ms; bi.EndInit(); bi.Freeze();
            QrImage.Source = bi;
        }
        catch { }
    }

    private string _lastIps = "";
    private void RefreshStatus()
    {
        var now = DateTime.Now;
        var live = App.Server.Devices.Where(d => (now - d.Value).TotalSeconds < 45).Select(d => d.Key).ToList();
        StatusText.Text = live.Count > 0 ? "● 已连接：" + string.Join("、", live) : "○ 等待手机连接…";
        StatusText.Foreground = live.Count > 0 ? System.Windows.Media.Brushes.SeaGreen : System.Windows.Media.Brushes.Gray;
        var ips = NetInfo.LocalAddresses();
        var s = string.Join("\n", ips.Select(a => $"{a.Ip}  ({a.Nic})")) + $"\n端口 {App.Config.Port}";
        if (s != _lastIps) { _lastIps = s; IpText.Text = "本机地址：\n" + s; RefreshQr(); }
        int pending = App.Outbox.Count;
        if (pending > 0) OutboxText.Text = $"待发送给手机：{pending} 个文件（手机在线时自动接收）";
        else if (OutboxText.Text.StartsWith("待发送")) OutboxText.Text = "发送队列已清空。";
        if (live.Count == 0)
            HintText.Text = "· 同一 Wi-Fi：打开手机 App 扫码即可。\n· 若提示连不上：校园网/公共 Wi-Fi 会隔离设备，请用「USB 连接」，或开「电脑热点」让手机连电脑。";
        else HintText.Text = "连接正常。";
    }

    private async Task CheckFirewallAsync(bool first)
    {
        bool ok = await Task.Run(() => SysTools.FirewallRuleOk(App.Config.Port));
        FwText.Text = ok ? "" : "⚠ 防火墙尚未放行本程序端口，手机可能连不上。";
        FwBtn.Visibility = ok ? Visibility.Collapsed : Visibility.Visible;
        if (!ok && first && !App.Config.FirewallPrompted)
        {
            App.Config.FirewallPrompted = true; App.Config.Save();
            if (MessageBox.Show(this, "为了让手机能连到本机，需要在 Windows 防火墙放行 TCP 端口 " + App.Config.Port +
                "（仅本程序使用）。\n接下来会弹出管理员确认，是否继续？", "PhoneDrop", MessageBoxButton.YesNo) == MessageBoxResult.Yes)
                FwBtn_Click(null!, null!);
        }
    }

    private async void FwBtn_Click(object sender, RoutedEventArgs e)
    {
        bool ok = await Task.Run(() => SysTools.AddFirewallRule(App.Config.Port));
        FwText.Text = ok ? "" : "⚠ 放行失败（可能取消了管理员确认）。";
        FwBtn.Visibility = ok ? Visibility.Collapsed : Visibility.Visible;
    }

    // ---------- connect helpers ----------
    private async void Usb_Click(object sender, RoutedEventArgs e)
    {
        var (ok, msg) = await Task.Run(() => SysTools.UsbReverse(App.Config));
        MessageBox.Show(this, msg, ok ? "USB 连接" : "USB 连接失败");
    }

    private void Hotspot_Click(object sender, RoutedEventArgs e)
    {
        try { Process.Start(new ProcessStartInfo("ms-settings:network-mobilehotspot") { UseShellExecute = true }); } catch { }
        MessageBox.Show(this, "在打开的设置里打开「移动热点」，手机连上这个热点，再重新扫码即可（电脑本身的上网不受影响，手机流量不会被消耗）。", "电脑热点");
    }

    // ---------- send ----------
    private void SendFiles_Click(object sender, RoutedEventArgs e)
    {
        var dlg = new Microsoft.Win32.OpenFileDialog { Multiselect = true, Title = "选择要发到手机的文件" };
        if (dlg.ShowDialog(this) == true) QueuePaths(dlg.FileNames);
    }

    private void SendText_Click(object sender, RoutedEventArgs e) => SendTextNow();

    private void TextSendBox_KeyDown(object sender, System.Windows.Input.KeyEventArgs e)
    {
        if (e.Key == System.Windows.Input.Key.Enter)
        {
            SendTextNow();
            e.Handled = true;
        }
    }

    private void SendTextNow()
    {
        var txt = TextSendBox.Text?.Trim();
        if (string.IsNullOrEmpty(txt)) return;
        App.Outbox.AddText(txt);
        TextSendBox.Clear();
        bool online = App.Server.Devices.Any(d => (DateTime.Now - d.Value).TotalSeconds < 45);
        OutboxText.Text = "已加入文本发送队列。" + (online ? "" : "（手机上线后自动接收）");
    }

    private void SendFolder_Click(object sender, RoutedEventArgs e)
    {
        using var dlg = new Forms.FolderBrowserDialog { Description = "选择要发到手机的文件夹" };
        if (dlg.ShowDialog() == Forms.DialogResult.OK) QueuePaths(new[] { dlg.SelectedPath });
    }

    private void Window_Drop(object sender, DragEventArgs e)
    {
        if (e.Data.GetData(DataFormats.FileDrop) is string[] paths) QueuePaths(paths);
    }

    private int QueuePaths(IEnumerable<string> paths)
    {
        int n = 0;
        foreach (var p in paths)
        {
            if (File.Exists(p)) { App.Outbox.Add(p); n++; }
            else if (Directory.Exists(p))
            {
                var root = p.TrimEnd('\\', '/');
                var top = Path.GetFileName(root);
                foreach (var f in Directory.EnumerateFiles(root, "*", SearchOption.AllDirectories))
                {
                    var relDir = Path.GetRelativePath(root, Path.GetDirectoryName(f)!);
                    var rel = relDir == "." ? top : top + "/" + relDir.Replace('\\', '/');
                    App.Outbox.Add(f, rel); n++;
                }
            }
        }
        if (n > 0) OutboxText.Text = $"已加入发送队列：{n} 个文件。" + (App.Server.Devices.Any(d => (DateTime.Now - d.Value).TotalSeconds < 45) ? "" : "（手机上线后自动接收）");
        return n;
    }

    // ---------- settings ----------
    private void ModeBox_Changed(object sender, SelectionChangedEventArgs e)
    {
        if (_loading || ModeBox.SelectedItem is not ComboBoxItem i) return;
        App.Config.OrganizeMode = (string)i.Tag; App.Config.Save();
    }

    private void ChangeRoot_Click(object sender, RoutedEventArgs e)
    {
        using var dlg = new Forms.FolderBrowserDialog { Description = "选择接收文件的保存位置（建议放在 E 盘等非系统盘）", SelectedPath = App.Config.ReceiveRoot };
        if (dlg.ShowDialog() != Forms.DialogResult.OK) return;
        App.Config.ReceiveRoot = dlg.SelectedPath; App.Config.Save();
        RootText.Text = "保存位置：" + App.Config.ReceiveRoot;
    }

    private void AutoStart_Click(object sender, RoutedEventArgs e)
    {
        bool on = AutoStartBox.IsChecked == true;
        SysTools.SetAutoStart(on); App.Config.AutoStart = on; App.Config.Save();
    }

    private async void AutoHotspot_Click(object sender, RoutedEventArgs e)
    {
        bool on = AutoHotspotBox.IsChecked == true;
        App.Config.AutoKeepHotspot = on;
        App.Config.Save();
        await App.CheckHotspotOnceAsync();
    }

    private void OpenRoot_Click(object sender, RoutedEventArgs e)
    {
        try { Directory.CreateDirectory(App.Config.ReceiveRoot); Process.Start("explorer.exe", App.Config.ReceiveRoot); } catch { }
    }

    // ---------- history ----------
    private HistoryRecord? Sel => HistList.SelectedItem as HistoryRecord;
    private void Hist_DoubleClick(object s, System.Windows.Input.MouseButtonEventArgs e)
    {
        if (Sel is { Kind: "text" } r)
        {
            try { Clipboard.SetText(r.TextContent); OutboxText.Text = "已复制文本到剪贴板。"; } catch { }
            return;
        }
        HistOpen_Click(s, e);
    }
    private void HistOpen_Click(object s, RoutedEventArgs e)
    {
        if (Sel is { } r && r.Kind != "text" && File.Exists(r.Path)) try { Process.Start(new ProcessStartInfo(r.Path) { UseShellExecute = true }); } catch { }
    }
    private void HistShow_Click(object s, RoutedEventArgs e)
    {
        if (Sel is { } r && r.Kind != "text" && File.Exists(r.Path)) try { Process.Start("explorer.exe", $"/select,\"{r.Path}\""); } catch { }
    }
    private static readonly HashSet<string> ImageExts = new(StringComparer.OrdinalIgnoreCase)
    {
        ".jpg", ".jpeg", ".png", ".bmp", ".gif", ".tif", ".tiff", ".webp", ".ico"
    };

    private static BitmapSource? LoadImageForClipboard(string path)
    {
        try
        {
            using var fs = File.OpenRead(path);
            var decoder = BitmapDecoder.Create(fs, BitmapCreateOptions.None, BitmapCacheOption.OnLoad);
            if (decoder.Frames.Count == 0) return null;
            BitmapSource frame = decoder.Frames[0];
            if (frame.Metadata is BitmapMetadata meta && meta.ContainsQuery("/app1/ifd/{ushort=274}"))
            {
                var orient = meta.GetQuery("/app1/ifd/{ushort=274}");
                double angle = orient switch
                {
                    (ushort)3 => 180,
                    (ushort)6 => 90,
                    (ushort)8 => 270,
                    _ => 0
                };
                if (angle != 0)
                {
                    var tb = new TransformedBitmap(frame, new System.Windows.Media.RotateTransform(angle));
                    tb.Freeze();
                    return tb;
                }
            }
            if (frame.CanFreeze) frame.Freeze();
            return frame;
        }
        catch { return null; }
    }

    private void HistCopyText_Click(object s, RoutedEventArgs e)
    {
        if (Sel is not { } r) return;
        if (r.Kind == "text")
        {
            if (!string.IsNullOrEmpty(r.TextContent))
                try { Clipboard.SetText(r.TextContent); OutboxText.Text = "已复制文本到剪贴板。"; } catch { }
            return;
        }
        if (string.IsNullOrEmpty(r.Path) || !File.Exists(r.Path))
        {
            OutboxText.Text = "文件不存在或已被移动。";
            return;
        }
        try
        {
            var ext = Path.GetExtension(r.Path);
            if (ImageExts.Contains(ext))
            {
                var bmp = LoadImageForClipboard(r.Path);
                if (bmp != null)
                {
                    Clipboard.SetImage(bmp);
                    OutboxText.Text = "已复制图片到剪贴板。";
                    return;
                }
            }
            var files = new System.Collections.Specialized.StringCollection { r.Path };
            Clipboard.SetFileDropList(files);
            OutboxText.Text = "已复制文件到剪贴板。";
        }
        catch { }
    }
}
