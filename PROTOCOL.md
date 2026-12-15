# PhoneDrop 协议 v1（手机始终是客户端，PC 是 HTTP 服务器）

PC 监听 `0.0.0.0:53318`（HTTP，明文，靠配对 token 鉴权，仅限局域网/USB）。
手机只主动连接 PC；PC→手机的文件放进 PC 的 outbox，由手机长轮询拉取（因此手机无需开放端口，也不受防火墙影响）。

## 配对（二维码内容）
`phonedrop://pair?name=<PC名,urlenc>&port=53318&token=<32位hex>&ips=<ip1,ip2,...>`
- `ips` 为 PC 全部 IPv4（逗号分隔），最后一项固定追加 `127.0.0.1`（USB `adb reverse` 通道）。
- 手机依次对每个 ip 请求 `GET /api/ping`（超时 2s，可并发），取第一个成功的；之后保存 (name, port, token, ips)，下次启动/断线自动重连，重连时遍历所有 ips。
- 也支持手动输入：`ip:port:token`。

## 鉴权
除 `/api/ping` 外，所有请求需带请求头 `X-PD-Token: <token>`，以及 `X-PD-Device: <手机名,urlenc>`。缺失/错误返回 401。

## 接口
- `GET /api/ping` → `{"app":"PhoneDrop","name":"<PC名>","version":1}`（无需鉴权）
- `GET /api/auth` → 200 `{"ok":true}`（校验 token）
- `POST /api/upload?name=<urlenc 文件名>&rel=<urlenc 相对子目录,可空>&mtime=<epoch毫秒,可空>`
  body = 原始字节流（`application/octet-stream`，必须流式，禁止整文件读入内存）。
  → 200 `{"ok":true,"id":"<id>","savedAs":"<PC上最终文件名>"}`
- `POST /api/text`
  body = `{"text":"<非空文本>"}`（`application/json; charset=utf-8`）。文本为空白时返回 400。
  → 200 `{"ok":true,"id":"<id>"}`
- `GET /api/outbox?wait=<秒,0-30>` → 长轮询。有待发送项则立即返回，否则最多等 wait 秒。
  → `[{"id":"..","kind":"file|text","name":"..","rel":"..","size":123,"text":".."}]`（可为空数组；`kind` 缺省为 `"file"`；当 `kind=="text"` 时，手机直接读取 `text` 并调用 `/api/outbox/{id}/ack`，无需请求 `/api/outbox/{id}`）
- `GET /api/outbox/{id}` → 文件字节流（`Content-Length` 正确；支持 `Range`）
- `POST /api/outbox/{id}/ack` → 手机下载完成后确认，PC 将其移出 outbox 并记入历史。200 `{"ok":true}`

## 手机端行为要求
- 前台服务保持长轮询（`wait=25`），网络不可达时指数退避 1s→30s 重连并轮换 ips。
- 收到 PC 文件 → 保存到 `Download/PhoneDrop/`（MediaStore，Android 10+ 无需存储权限），保存成功后再 ack。
- 分享菜单接收 `ACTION_SEND` / `ACTION_SEND_MULTIPLE`（任意类型）→ 上传到 PC；App 内也有「选择文件」多选上传。
- 上传时显示进度，失败可重试；历史列表（方向/文件名/大小/时间/状态）持久化到本地。
