using System.Collections.Concurrent;
using System.IO;
using System.Security.Cryptography;
using System.Text;
using Microsoft.AspNetCore.Builder;
using Microsoft.AspNetCore.Hosting;
using Microsoft.AspNetCore.Http;
using Microsoft.AspNetCore.Routing;
using Microsoft.Extensions.DependencyInjection;
using Microsoft.Extensions.Hosting;
using Microsoft.Extensions.Logging;
using Microsoft.AspNetCore.Server.Kestrel.Core;

namespace PhoneDrop;

public sealed class PhoneDropServer : IAsyncDisposable
{
    private readonly AppConfig _cfg;
    private readonly FileOrganizer _org;
    private readonly HistoryStore _hist;
    public OutboxService Outbox { get; }
    private WebApplication? _app;

    public ConcurrentDictionary<string, DateTime> Devices { get; } = new();
    public event Action<HistoryRecord>? HistoryAdded;
    public event Action<string, long, long>? UploadProgress; // name, done, total (total may be -1)

    public PhoneDropServer(AppConfig cfg, FileOrganizer org, HistoryStore hist, OutboxService outbox)
    {
        _cfg = cfg; _org = org; _hist = hist; Outbox = outbox;
    }

    public async Task StartAsync()
    {
        var b = WebApplication.CreateSlimBuilder(new WebApplicationOptions { ContentRootPath = AppContext.BaseDirectory });
        b.Logging.ClearProviders();
        b.WebHost.ConfigureKestrel(o =>
        {
            o.ListenAnyIP(_cfg.Port);
            o.Limits.MaxRequestBodySize = null;
            o.Limits.MinRequestBodyDataRate = null;
            o.Limits.KeepAliveTimeout = TimeSpan.FromMinutes(2);
            o.Limits.RequestHeadersTimeout = TimeSpan.FromSeconds(30);
        });
        var app = b.Build();

        app.Use(async (ctx, next) =>
        {
            if (ctx.Request.Path.StartsWithSegments("/api/ping")) { await next(); return; }
            var tok = ctx.Request.Headers["X-PD-Token"].ToString();
            var ok = tok.Length == _cfg.Token.Length &&
                     CryptographicOperations.FixedTimeEquals(Encoding.UTF8.GetBytes(tok), Encoding.UTF8.GetBytes(_cfg.Token));
            if (!ok) { ctx.Response.StatusCode = 401; return; }
            Devices[DeviceOf(ctx)] = DateTime.Now;
            await next();
        });

        app.MapGet("/api/ping", () => Results.Json(new { app = "PhoneDrop", name = Environment.MachineName, version = 1 }));
        app.MapGet("/api/auth", () => Results.Json(new { ok = true }));

        app.MapPost("/api/upload", async (HttpContext ctx) =>
        {
            var q = ctx.Request.Query;
            var name = q["name"].ToString();
            var rel = q["rel"].ToString();
            var dev = DeviceOf(ctx);
            DateTime? mtime = long.TryParse(q["mtime"], out var ms) && ms > 0
                ? DateTimeOffset.FromUnixTimeMilliseconds(ms).LocalDateTime : null;
            var final = _org.Allocate(name, rel, dev, mtime ?? DateTime.Now);
            var tmp = final + ".pdpart";
            long total = ctx.Request.ContentLength ?? -1, done = 0;
            try
            {
                await using (var fs = new FileStream(tmp, FileMode.CreateNew, FileAccess.Write, FileShare.None, 1 << 16, FileOptions.Asynchronous))
                {
                    var buf = new byte[1 << 17];
                    int n; long lastRep = 0;
                    while ((n = await ctx.Request.Body.ReadAsync(buf, ctx.RequestAborted)) > 0)
                    {
                        await fs.WriteAsync(buf.AsMemory(0, n), ctx.RequestAborted);
                        done += n;
                        if (done - lastRep >= 1 << 20) { lastRep = done; UploadProgress?.Invoke(Path.GetFileName(final), done, total); }
                    }
                }
                if (total >= 0 && done != total) throw new IOException("incomplete upload");
                File.Move(tmp, final);
                if (mtime is { } mt) try { File.SetLastWriteTime(final, mt); } catch { }
            }
            catch
            {
                try { File.Delete(tmp); } catch { }
                HistoryAdded?.Invoke(Log(new HistoryRecord { Direction = "收到", Name = Path.GetFileName(final), Size = done, Device = dev, Status = "失败" }));
                throw;
            }
            UploadProgress?.Invoke(Path.GetFileName(final), done, done);
            var rec = Log(new HistoryRecord { Direction = "收到", Name = Path.GetFileName(final), Size = done, Path = final, Device = dev });
            HistoryAdded?.Invoke(rec);
            return Results.Json(new { ok = true, id = rec.Id, savedAs = Path.GetFileName(final) });
        });

        app.MapPost("/api/text", async (HttpContext ctx) =>
        {
            string? text = null;
            try
            {
                using var doc = await System.Text.Json.JsonDocument.ParseAsync(ctx.Request.Body, cancellationToken: ctx.RequestAborted);
                if (doc.RootElement.TryGetProperty("text", out var prop) && prop.ValueKind == System.Text.Json.JsonValueKind.String)
                    text = prop.GetString();
            }
            catch
            {
                return Results.BadRequest(new { ok = false, error = "invalid json" });
            }
            if (string.IsNullOrWhiteSpace(text))
                return Results.BadRequest(new { ok = false, error = "empty" });

            var dev = DeviceOf(ctx);
            var rec = Log(new HistoryRecord
            {
                Direction = "收到",
                Kind = "text",
                Name = "[文本] " + Fmt.TextPreview(text),
                TextContent = text,
                Size = Encoding.UTF8.GetByteCount(text),
                Device = dev
            });
            HistoryAdded?.Invoke(rec);
            return Results.Json(new { ok = true, id = rec.Id });
        });

        app.MapGet("/api/outbox", async (HttpContext ctx) =>
        {
            int.TryParse(ctx.Request.Query["wait"], out var w);
            var items = await Outbox.WaitAsync(w, ctx.RequestAborted);
            return Results.Json(items);
        });

        app.MapGet("/api/outbox/{id}", (string id) =>
        {
            var it = Outbox.Get(id);
            if (it == null || !File.Exists(it.FullPath)) return Results.NotFound();
            var fs = new FileStream(it.FullPath, FileMode.Open, FileAccess.Read, FileShare.ReadWrite | FileShare.Delete, 1 << 16, FileOptions.Asynchronous | FileOptions.SequentialScan);
            return Results.File(fs, "application/octet-stream", enableRangeProcessing: true);
        });

        app.MapPost("/api/outbox/{id}/ack", (HttpContext ctx, string id) =>
        {
            var it = Outbox.Remove(id);
            if (it != null)
            {
                var rec = it.kind == "text"
                    ? new HistoryRecord { Direction = "发送", Kind = "text", Name = "[文本] " + Fmt.TextPreview(it.text), TextContent = it.text, Size = it.size, Device = DeviceOf(ctx) }
                    : new HistoryRecord { Direction = "发送", Kind = "file", Name = it.name, Size = it.size, Path = it.FullPath, Device = DeviceOf(ctx) };
                Log(rec);
                HistoryAdded?.Invoke(rec);
            }
            return Results.Json(new { ok = true });
        });

        _app = app;
        await app.StartAsync();
    }

    private HistoryRecord Log(HistoryRecord r) { _hist.Add(r); return r; }

    private static string DeviceOf(HttpContext ctx)
    {
        var d = ctx.Request.Headers["X-PD-Device"].ToString();
        if (string.IsNullOrWhiteSpace(d)) return "手机";
        try { d = Uri.UnescapeDataString(d); } catch { }
        return FileOrganizer.SafeName(d);
    }

    public async ValueTask DisposeAsync()
    {
        if (_app != null) { try { await _app.StopAsync(TimeSpan.FromSeconds(2)); } catch { } await _app.DisposeAsync(); }
    }
}
