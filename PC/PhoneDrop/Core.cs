using System.IO;
using System.Net.NetworkInformation;
using System.Net.Sockets;
using System.Text;
using System.Text.Json;

namespace PhoneDrop;

public sealed class AppConfig
{
    public string Token { get; set; } = "";
    public int Port { get; set; } = 53318;
    public string ReceiveRoot { get; set; } = @"E:\PhoneDrop\Received";
    /// <summary>Flat | Type | Date | Month | TypeAndMonth | Device</summary>
    public string OrganizeMode { get; set; } = "Date";
    public bool AutoStart { get; set; }
    public bool AutoKeepHotspot { get; set; }
    public string? AdbPath { get; set; }
    public bool FirewallPrompted { get; set; }

    public static string DataDir { get; set; } = Path.Combine(AppContext.BaseDirectory, "data");
    public static string FilePath => Path.Combine(DataDir, "config.json");

    public static AppConfig Load()
    {
        Directory.CreateDirectory(DataDir);
        AppConfig? c = null;
        try { if (File.Exists(FilePath)) c = JsonSerializer.Deserialize<AppConfig>(File.ReadAllText(FilePath)); } catch { }
        c ??= new AppConfig();
        if (string.IsNullOrWhiteSpace(c.Token))
            c.Token = Convert.ToHexString(System.Security.Cryptography.RandomNumberGenerator.GetBytes(16)).ToLowerInvariant();
        c.Save();
        return c;
    }

    public void Save()
    {
        try
        {
            Directory.CreateDirectory(DataDir);
            File.WriteAllText(FilePath, JsonSerializer.Serialize(this, new JsonSerializerOptions { WriteIndented = true }));
        }
        catch { }
    }
}

public sealed class HistoryRecord
{
    public string Id { get; set; } = Guid.NewGuid().ToString("N");
    public DateTime Time { get; set; } = DateTime.Now;
    public string Direction { get; set; } = "收到"; // 收到 / 发送
    public string Kind { get; set; } = "file"; // file / text
    public string Name { get; set; } = "";
    public string TextContent { get; set; } = "";
    public long Size { get; set; }
    public string Path { get; set; } = "";
    public string Device { get; set; } = "";
    public string Status { get; set; } = "完成";

    public string SizeText => Kind == "text" ? $"{TextContent.Length} 字" : Fmt.Bytes(Size);
    public string TimeText => Time.ToString("MM-dd HH:mm:ss");
}

public static class Fmt
{
    public static string Bytes(long b)
    {
        string[] u = { "B", "KB", "MB", "GB", "TB" };
        double v = b; int i = 0;
        while (Math.Abs(v) >= 1024 && i < u.Length - 1) { v /= 1024; i++; }
        return i == 0 ? $"{b} B" : $"{v:0.##} {u[i]}";
    }

    public static string TextPreview(string text)
    {
        var s = text.Replace("\r\n", " ").Replace('\r', ' ').Replace('\n', ' ').Replace('\t', ' ').Trim();
        return s.Length > 40 ? s[..40] + "…" : s;
    }
}

public sealed class HistoryStore
{
    private readonly string _file = System.IO.Path.Combine(AppConfig.DataDir, "history.json");
    private readonly object _l = new();
    public List<HistoryRecord> Items { get; private set; } = new();

    public HistoryStore()
    {
        try { if (File.Exists(_file)) Items = JsonSerializer.Deserialize<List<HistoryRecord>>(File.ReadAllText(_file)) ?? new(); } catch { }
    }

    public void Add(HistoryRecord r)
    {
        lock (_l)
        {
            Items.Add(r);
            if (Items.Count > 5000) Items.RemoveRange(0, Items.Count - 5000);
            try { File.WriteAllText(_file, JsonSerializer.Serialize(Items)); } catch { }
        }
    }
}

/// <summary>Decides where a received file goes and keeps names safe.</summary>
public sealed class FileOrganizer
{
    private readonly AppConfig _cfg;
    public FileOrganizer(AppConfig cfg) => _cfg = cfg;

    private static readonly Dictionary<string, string> Cat = BuildCat();
    private static Dictionary<string, string> BuildCat()
    {
        var d = new Dictionary<string, string>(StringComparer.OrdinalIgnoreCase);
        void A(string c, string exts) { foreach (var e in exts.Split(' ')) d["." + e] = c; }
        A("图片", "jpg jpeg png gif bmp webp heic heif tif tiff svg raw dng ico");
        A("视频", "mp4 mkv avi mov wmv flv webm m4v 3gp ts rmvb");
        A("音频", "mp3 wav flac aac m4a ogg wma opus amr");
        A("文档", "pdf doc docx xls xlsx ppt pptx txt md csv rtf odt wps et dps epub");
        A("压缩包", "zip rar 7z tar gz bz2 xz");
        A("安装包", "exe msi apk apks xapk aab dmg iso");
        A("代码", "py java kt cs cpp c h js html css json xml sql sh bat ps1 ipynb v sv");
        return d;
    }

    public static string CategoryOf(string name) =>
        Cat.TryGetValue(System.IO.Path.GetExtension(name), out var c) ? c : "其他";

    public static string SafeName(string? name)
    {
        name = (name ?? "").Replace('/', '_').Replace('\\', '_');
        foreach (var ch in System.IO.Path.GetInvalidFileNameChars()) name = name.Replace(ch, '_');
        name = name.Trim().TrimEnd('.', ' ');
        if (name.Length == 0 || name == "." || name == "..") name = "file";
        var stem = System.IO.Path.GetFileNameWithoutExtension(name).ToUpperInvariant();
        string[] reserved = { "CON", "PRN", "AUX", "NUL", "COM1", "COM2", "COM3", "COM4", "LPT1", "LPT2", "LPT3" };
        if (Array.IndexOf(reserved, stem) >= 0) name = "_" + name;
        if (name.Length > 150)
        {
            var ext = System.IO.Path.GetExtension(name);
            name = name[..(150 - Math.Min(ext.Length, 20))] + (ext.Length > 20 ? ext[..20] : ext);
        }
        return name;
    }

    public static string SafeRel(string? rel)
    {
        if (string.IsNullOrWhiteSpace(rel)) return "";
        var parts = rel.Replace('\\', '/').Split('/', StringSplitOptions.RemoveEmptyEntries)
            .Where(p => p != "." && p != "..").Select(p => SafeName(p));
        return string.Join(System.IO.Path.DirectorySeparatorChar, parts);
    }

    /// <summary>Returns a unique final path (parent dir created). A ".pdpart" temp path is reserved too.</summary>
    public string Allocate(string? name, string? rel, string device, DateTime when)
    {
        var fname = SafeName(name);
        var relDir = SafeRel(rel);
        var root = System.IO.Path.GetFullPath(_cfg.ReceiveRoot);
        string dir;
        if (relDir.Length > 0)
            dir = System.IO.Path.Combine(root, "文件夹", relDir); // keep folder structure intact
        else
            dir = _cfg.OrganizeMode switch
            {
                "Flat" => root,
                "Type" => System.IO.Path.Combine(root, CategoryOf(fname)),
                "Date" => System.IO.Path.Combine(root, when.ToString("yyyy-MM-dd")),
                "Month" => System.IO.Path.Combine(root, when.ToString("yyyy-MM")),
                "Device" => System.IO.Path.Combine(root, SafeName(device)),
                _ => System.IO.Path.Combine(root, CategoryOf(fname), when.ToString("yyyy-MM")),
            };
        dir = System.IO.Path.GetFullPath(dir);
        if (!dir.StartsWith(root, StringComparison.OrdinalIgnoreCase)) dir = root; // path traversal guard
        Directory.CreateDirectory(dir);
        var stem = System.IO.Path.GetFileNameWithoutExtension(fname);
        var ext = System.IO.Path.GetExtension(fname);
        var path = System.IO.Path.Combine(dir, fname);
        for (int i = 1; File.Exists(path) || File.Exists(path + ".pdpart"); i++)
            path = System.IO.Path.Combine(dir, $"{stem} ({i}){ext}");
        return path;
    }
}

public sealed class OutItem
{
    public string id { get; set; } = Guid.NewGuid().ToString("N");
    public string kind { get; set; } = "file";
    public string name { get; set; } = "";
    public string rel { get; set; } = "";
    public long size { get; set; }
    public string text { get; set; } = "";
    [System.Text.Json.Serialization.JsonIgnore] public string FullPath { get; set; } = "";
}

public sealed class OutboxService
{
    private readonly List<OutItem> _items = new();
    private TaskCompletionSource _tcs = new(TaskCreationOptions.RunContinuationsAsynchronously);
    private readonly object _l = new();
    public event Action? Changed;

    public int Count { get { lock (_l) return _items.Count; } }

    public OutItem Add(string fullPath, string rel = "")
    {
        var fi = new FileInfo(fullPath);
        var it = new OutItem { kind = "file", name = fi.Name, rel = rel, size = fi.Length, FullPath = fullPath };
        TaskCompletionSource old;
        lock (_l) { _items.Add(it); old = _tcs; _tcs = new(TaskCreationOptions.RunContinuationsAsynchronously); }
        old.TrySetResult();
        Changed?.Invoke();
        return it;
    }

    public OutItem AddText(string text)
    {
        var it = new OutItem
        {
            kind = "text",
            name = Fmt.TextPreview(text),
            text = text,
            size = Encoding.UTF8.GetByteCount(text)
        };
        TaskCompletionSource old;
        lock (_l) { _items.Add(it); old = _tcs; _tcs = new(TaskCreationOptions.RunContinuationsAsynchronously); }
        old.TrySetResult();
        Changed?.Invoke();
        return it;
    }

    public OutItem? Get(string id) { lock (_l) return _items.FirstOrDefault(i => i.id == id); }

    public OutItem? Remove(string id)
    {
        OutItem? it;
        lock (_l) { it = _items.FirstOrDefault(i => i.id == id); if (it != null) _items.Remove(it); }
        if (it != null) Changed?.Invoke();
        return it;
    }

    public async Task<List<OutItem>> WaitAsync(int waitSec, CancellationToken ct)
    {
        var end = DateTime.UtcNow.AddSeconds(Math.Clamp(waitSec, 0, 30));
        while (true)
        {
            Task t;
            lock (_l)
            {
                if (_items.Count > 0) return _items.ToList();
                t = _tcs.Task;
            }
            var remain = end - DateTime.UtcNow;
            if (remain <= TimeSpan.Zero || ct.IsCancellationRequested) return new();
            try { await Task.WhenAny(t, Task.Delay(remain, ct)); } catch (OperationCanceledException) { return new(); }
        }
    }
}

public static class NetInfo
{
    public sealed record Addr(string Ip, string Nic);

    public static List<Addr> LocalAddresses()
    {
        var res = new List<Addr>();
        foreach (var ni in NetworkInterface.GetAllNetworkInterfaces())
        {
            if (ni.OperationalStatus != OperationalStatus.Up) continue;
            if (ni.NetworkInterfaceType is NetworkInterfaceType.Loopback or NetworkInterfaceType.Tunnel) continue;
            var desc = ni.Name + " " + ni.Description;
            if (desc.Contains("vEthernet", StringComparison.OrdinalIgnoreCase) ||
                desc.Contains("VMware", StringComparison.OrdinalIgnoreCase) ||
                desc.Contains("VirtualBox", StringComparison.OrdinalIgnoreCase) ||
                desc.Contains("Bluetooth", StringComparison.OrdinalIgnoreCase) ||
                desc.Contains("WSL", StringComparison.OrdinalIgnoreCase)) continue;
            foreach (var ua in ni.GetIPProperties().UnicastAddresses)
            {
                if (ua.Address.AddressFamily != AddressFamily.InterNetwork) continue;
                var s = ua.Address.ToString();
                if (s.StartsWith("169.254.")) continue;
                res.Add(new Addr(s, ni.Name));
            }
        }
        return res;
    }

    public static string PairUri(AppConfig cfg)
    {
        var ips = LocalAddresses().Select(a => a.Ip).Append("127.0.0.1");
        return $"phonedrop://pair?name={Uri.EscapeDataString(Environment.MachineName)}&port={cfg.Port}&token={cfg.Token}&ips={string.Join(",", ips)}";
    }
}
