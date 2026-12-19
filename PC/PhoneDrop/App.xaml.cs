using System.IO;
using System.IO.Pipes;
using System.Text;
using System.Text.Json;
using System.Threading;
using System.Windows;

namespace PhoneDrop;

public partial class App : Application
{
    private const string PipeName = "PhoneDrop.SingleInstance.Pipe";
    private Mutex? _mutex;
    public static AppConfig Config = null!;
    public static PhoneDropServer Server = null!;
    public static OutboxService Outbox = null!;
    public static HistoryStore History = null!;
    public static string HotspotStatus { get; private set; } = "";
    public static event Action? HotspotStatusChanged;
    private static readonly SemaphoreSlim _hotspotLock = new(1, 1);
    private CancellationTokenSource? _hotspotCts;
    private CancellationTokenSource? _pipeCts;
    private MainWindow? _win;

    protected override async void OnStartup(StartupEventArgs e)
    {
        base.OnStartup(e);
        var paths = ExtractExternalPaths(e.Args);
        _mutex = new Mutex(true, "PhoneDrop.SingleInstance.E", out bool first);
        if (!first)
        {
            if (!ForwardToRunningInstance(paths))
            {
                var msg = paths.Count > 0
                    ? "后台运行的 PhoneDrop 可能是旧版本或未响应。\n请先退出右下角托盘里的 PhoneDrop 后再试。"
                    : "PhoneDrop 已在运行（看看右下角托盘图标）。";
                MessageBox.Show(msg, "PhoneDrop");
            }
            Shutdown(); return;
        }
        Config = AppConfig.Load();
        Config.AutoStart = SysTools.GetAutoStart();
        History = new HistoryStore();
        Outbox = new OutboxService();
        Server = new PhoneDropServer(Config, new FileOrganizer(Config), History, Outbox);
        try { await Server.StartAsync(); }
        catch (Exception ex)
        {
            MessageBox.Show($"无法监听端口 {Config.Port}：{ex.Message}\n可能被其他程序占用。", "PhoneDrop");
            Shutdown(); return;
        }
        _win = new MainWindow();
        MainWindow = _win;
        bool minimized = e.Args.Contains("--minimized");
        if (!minimized) _win.Show();
        _win.InitTray();
        if (paths.Count > 0) _win.QueueFromExternal(paths);

        _pipeCts = new CancellationTokenSource();
        _ = ListenPipeAsync(_pipeCts.Token);

        _hotspotCts = new CancellationTokenSource();
        _ = RunHotspotLoopAsync(_hotspotCts.Token);
    }

    private static List<string> ExtractExternalPaths(string[] args)
    {
        var list = new List<string>();
        foreach (var raw in args)
        {
            if (string.IsNullOrWhiteSpace(raw)) continue;
            var a = raw.Trim('"', ' ');
            if (a.Length == 0 || a.StartsWith("--")) continue;
            if (File.Exists(a) || Directory.Exists(a)) list.Add(a);
        }
        return list;
    }

    private static bool ForwardToRunningInstance(List<string> paths)
    {
        var payload = paths.Count > 0
            ? JsonSerializer.Serialize(paths)
            : "SHOW";
        var bytes = Encoding.UTF8.GetBytes(payload);
        for (int attempt = 0; attempt < 3; attempt++)
        {
            try
            {
                using var client = new NamedPipeClientStream(".", PipeName, PipeDirection.Out);
                client.Connect(1200);
                client.Write(bytes, 0, bytes.Length);
                client.Flush();
                return true;
            }
            catch
            {
                if (attempt < 2) Thread.Sleep(150);
            }
        }
        return false;
    }

    private async Task ListenPipeAsync(CancellationToken ct)
    {
        while (!ct.IsCancellationRequested)
        {
            try
            {
                using var server = new NamedPipeServerStream(
                    PipeName,
                    PipeDirection.In,
                    NamedPipeServerStream.MaxAllowedServerInstances,
                    PipeTransmissionMode.Byte,
                    PipeOptions.Asynchronous);
                await server.WaitForConnectionAsync(ct);
                using var ms = new MemoryStream();
                await server.CopyToAsync(ms, ct);
                var msg = Encoding.UTF8.GetString(ms.ToArray()).Trim();
                if (msg == "SHOW")
                {
                    Dispatcher.Invoke(() => _win?.ShowFromExternal());
                }
                else if (msg.StartsWith("["))
                {
                    var paths = JsonSerializer.Deserialize<List<string>>(msg);
                    if (paths != null && paths.Count > 0)
                        Dispatcher.Invoke(() => _win?.QueueFromExternal(paths));
                }
            }
            catch (OperationCanceledException) { break; }
            catch { await Task.Delay(200, ct); }
        }
    }

    private static async Task RunHotspotLoopAsync(CancellationToken ct)
    {
        while (!ct.IsCancellationRequested)
        {
            await CheckHotspotOnceAsync();
            try { await Task.Delay(TimeSpan.FromSeconds(25), ct); }
            catch (OperationCanceledException) { break; }
        }
    }

    public static async Task CheckHotspotOnceAsync()
    {
        if (!await _hotspotLock.WaitAsync(0)) return;
        try
        {
            var (_, msg) = Config.AutoKeepHotspot
                ? await SysTools.EnsureHotspotOnAsync()
                : SysTools.GetHotspotStatus();
            if (msg != HotspotStatus)
            {
                HotspotStatus = msg;
                HotspotStatusChanged?.Invoke();
            }
        }
        finally { _hotspotLock.Release(); }
    }

    protected override async void OnExit(ExitEventArgs e)
    {
        _pipeCts?.Cancel();
        _hotspotCts?.Cancel();
        try { if (Server != null) await Server.DisposeAsync(); } catch { }
        _mutex?.Dispose();
        base.OnExit(e);
    }
}
