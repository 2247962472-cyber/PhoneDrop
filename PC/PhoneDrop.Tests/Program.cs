using System.IO;
using System.Net;
using System.Net.Http;
using PhoneDrop;

int fail = 0;
void Check(string n, bool ok) { Console.WriteLine((ok ? "PASS " : "FAIL ") + n); if (!ok) fail++; }

var tmp = @"E:\Projects\PhoneDrop\_testrun";
if (Directory.Exists(tmp)) Directory.Delete(tmp, true);
Directory.CreateDirectory(tmp);
AppConfig.DataDir = Path.Combine(tmp, "data");
var cfg = AppConfig.Load();
cfg.Port = 53399; cfg.ReceiveRoot = Path.Combine(tmp, "recv");
var outbox = new OutboxService();
var hist = new HistoryStore();
var srv = new PhoneDropServer(cfg, new FileOrganizer(cfg), hist, outbox);
await srv.StartAsync();
using var http = new HttpClient { BaseAddress = new Uri("http://127.0.0.1:53399"), Timeout = TimeSpan.FromSeconds(60) };

// ping (no auth)
var r = await http.GetAsync("/api/ping");
Check("ping 200", r.StatusCode == HttpStatusCode.OK && (await r.Content.ReadAsStringAsync()).Contains("PhoneDrop"));
// auth
Check("no token -> 401", (await http.GetAsync("/api/auth")).StatusCode == HttpStatusCode.Unauthorized);
http.DefaultRequestHeaders.Add("X-PD-Token", cfg.Token);
http.DefaultRequestHeaders.Add("X-PD-Device", Uri.EscapeDataString("测试手机"));
Check("token -> 200", (await http.GetAsync("/api/auth")).IsSuccessStatusCode);
Check("device tracked", srv.Devices.ContainsKey("测试手机"));

// upload 20MB, organized by date (yyyy-MM-dd)
var data = new byte[20 * 1024 * 1024]; new Random(1).NextBytes(data);
var up = await http.PostAsync("/api/upload?name=" + Uri.EscapeDataString("照片 1.jpg"), new ByteArrayContent(data));
var body = await up.Content.ReadAsStringAsync();
Check("upload ok", up.IsSuccessStatusCode && body.Contains("\"ok\":true"));
var expect = Path.Combine(cfg.ReceiveRoot, DateTime.Now.ToString("yyyy-MM-dd"), "照片 1.jpg");
Check("organized path", File.Exists(expect) && new FileInfo(expect).Length == data.Length);
Check("content identical", File.Exists(expect) && File.ReadAllBytes(expect).AsSpan().SequenceEqual(data));
// duplicate name
await http.PostAsync("/api/upload?name=" + Uri.EscapeDataString("照片 1.jpg"), new ByteArrayContent(new byte[10]));
Check("duplicate renamed", File.Exists(Path.Combine(Path.GetDirectoryName(expect)!, "照片 1 (1).jpg")));
// traversal
await http.PostAsync("/api/upload?name=" + Uri.EscapeDataString("..\\..\\evil.txt") + "&rel=" + Uri.EscapeDataString("..\\..\\x"), new ByteArrayContent(new byte[5]));
Check("no traversal", !File.Exists(Path.Combine(tmp, "evil.txt")) && !File.Exists(Path.Combine(tmp, "x", "evil.txt")));
// folder upload keeps structure
await http.PostAsync("/api/upload?name=a.txt&rel=" + Uri.EscapeDataString("项目/子目录"), new ByteArrayContent(new byte[3]));
Check("folder structure", File.Exists(Path.Combine(cfg.ReceiveRoot, "文件夹", "项目", "子目录", "a.txt")));
Check("no leftover .pdpart", !Directory.EnumerateFiles(cfg.ReceiveRoot, "*.pdpart", SearchOption.AllDirectories).Any());

// outbox: long-poll returns empty after wait, then wakes on add
var sw = System.Diagnostics.Stopwatch.StartNew();
var empty = await http.GetStringAsync("/api/outbox?wait=1");
Check("empty long-poll ~1s", empty == "[]" && sw.Elapsed.TotalSeconds >= 0.8);
var src = Path.Combine(tmp, "send.bin"); var sdata = new byte[3_000_000]; new Random(2).NextBytes(sdata); File.WriteAllBytes(src, sdata);
var poll = http.GetStringAsync("/api/outbox?wait=10");
await Task.Delay(400); sw.Restart(); outbox.Add(src);
var json = await poll;
Check("long-poll wakes fast", sw.Elapsed.TotalSeconds < 2 && json.Contains("send.bin"));
var id = System.Text.RegularExpressions.Regex.Match(json, "\"id\":\"(\\w+)\"").Groups[1].Value;
var dl = await http.GetByteArrayAsync("/api/outbox/" + id);
Check("download identical", dl.AsSpan().SequenceEqual(sdata));
var rq = new HttpRequestMessage(HttpMethod.Get, "/api/outbox/" + id); rq.Headers.Range = new System.Net.Http.Headers.RangeHeaderValue(100, 199);
var rr = await http.SendAsync(rq);
Check("range 206", rr.StatusCode == HttpStatusCode.PartialContent && (await rr.Content.ReadAsByteArrayAsync()).Length == 100);
await http.PostAsync($"/api/outbox/{id}/ack", null);
Check("ack removes", outbox.Count == 0);

// text: phone -> PC
var txtRes = await http.PostAsync("/api/text", new StringContent("{\"text\":\"测试文本\\nhttps://example.com\"}", System.Text.Encoding.UTF8, "application/json"));
Check("text upload 200", txtRes.IsSuccessStatusCode);
Check("text stored in history", hist.Items.Any(h => h.Kind == "text" && h.Direction == "收到" && h.TextContent == "测试文本\nhttps://example.com"));
var emptyTxtRes = await http.PostAsync("/api/text", new StringContent("{\"text\":\"   \"}", System.Text.Encoding.UTF8, "application/json"));
Check("empty text -> 400", emptyTxtRes.StatusCode == HttpStatusCode.BadRequest);

// text: PC -> phone via outbox
var txtPoll = http.GetStringAsync("/api/outbox?wait=5");
await Task.Delay(250);
outbox.AddText("hello 手机");
var txtJson = await txtPoll;
Check("outbox text kind", txtJson.Contains("\"kind\":\"text\"") && txtJson.Contains("hello"));
var tid = System.Text.RegularExpressions.Regex.Match(txtJson, "\"id\":\"(\\w+)\"").Groups[1].Value;
await http.PostAsync($"/api/outbox/{tid}/ack", null);
Check("text ack removes & logs", outbox.Count == 0 && hist.Items.Any(h => h.Kind == "text" && h.Direction == "发送" && h.TextContent == "hello 手机"));

await srv.DisposeAsync();
Directory.Delete(tmp, true);
Console.WriteLine(fail == 0 ? "ALL PASSED" : $"{fail} FAILED");
return fail;
