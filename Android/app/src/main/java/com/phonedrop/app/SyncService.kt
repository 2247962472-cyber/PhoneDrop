package com.phonedrop.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import java.util.UUID
import java.util.concurrent.Executors

class SyncService : Service() {
    companion object {
        const val ACTION_UPLOAD = "com.phonedrop.app.UPLOAD"
        const val ACTION_SEND_TEXT = "com.phonedrop.app.SEND_TEXT"
        const val ACTION_STOP = "com.phonedrop.app.STOP"
        const val ACTION_RECONNECT = "com.phonedrop.app.RECONNECT"
        const val EXTRA_TEXT = "text"
        const val EXTRA_REL_PATHS = "rel_paths"
        const val CHANNEL = "sync"
        const val NOTIF_ID = 1
        const val NOTIF_TEXT_ID = 2
        @Volatile var running = false

        fun start(ctx: Context) {
            ctx.startForegroundService(Intent(ctx, SyncService::class.java))
        }

        fun reconnect(ctx: Context) {
            ctx.startForegroundService(Intent(ctx, SyncService::class.java).setAction(ACTION_RECONNECT))
        }

        fun stop(ctx: Context) {
            ctx.stopService(Intent(ctx, SyncService::class.java))
        }

        fun sendText(ctx: Context, text: String) {
            if (text.isBlank()) return
            val i = Intent(ctx, SyncService::class.java)
                .setAction(ACTION_SEND_TEXT)
                .putExtra(EXTRA_TEXT, text)
            ctx.startForegroundService(i)
        }

        fun upload(ctx: Context, uris: List<Uri>, relPaths: List<String>? = null) {
            if (uris.isEmpty()) return
            val i = Intent(ctx, SyncService::class.java).setAction(ACTION_UPLOAD)
            val clip = android.content.ClipData.newRawUri("files", uris[0])
            for (u in uris.drop(1)) clip.addItem(android.content.ClipData.Item(u))
            i.clipData = clip
            if (relPaths != null && relPaths.size == uris.size) {
                i.putStringArrayListExtra(EXTRA_REL_PATHS, ArrayList(relPaths))
            }
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            ctx.startForegroundService(i)
        }
    }

    @Volatile private var alive = false
    @Volatile private var reconnectRequested = false
    @Volatile private var isForeground = false
    private var pollThread: Thread? = null
    private val uploader = Executors.newSingleThreadExecutor()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        History.init(this)
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "PhoneDrop 连接", NotificationManager.IMPORTANCE_LOW))
    }

    private fun notif(text: String): Notification {
        val pi = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val stop = PendingIntent.getService(this, 1, Intent(this, SyncService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_upload_done)
            .setContentTitle("PhoneDrop 互传")
            .setContentText(text)
            .setContentIntent(pi)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(0, "停止", stop)
            .build()
    }

    private fun updateNotif(text: String) {
        if (isForeground) {
            getSystemService(NotificationManager::class.java).notify(NOTIF_ID, notif(text))
        } else {
            goForeground(text)
        }
    }

    private fun hideForegroundNotif() {
        if (isForeground) {
            isForeground = false
            try {
                ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            } catch (_: Exception) {
            }
        }
        try {
            getSystemService(NotificationManager::class.java).cancel(NOTIF_ID)
        } catch (_: Exception) {
        }
    }

    private fun goForeground(text: String) {
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTIF_ID, notif(text), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            } else {
                startForeground(NOTIF_ID, notif(text))
            }
            isForeground = true
        } catch (_: Exception) {
            // Android 12+ 在纯后台重连成功时可能不允许直接切回前台，保持静默后台运行即可
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // 必须尽快 startForeground（startForegroundService 的约束）
        goForeground(if (Conn.connected) "已连接 ${Conn.pcName ?: ""}" else "正在连接电脑…")
        if (intent?.action == ACTION_STOP) {
            Conn.set(false, null, message = "已停止")
            stopSelf()
            return START_NOT_STICKY
        }
        running = true
        if (Store.load(this) == null) { stopSelf(); return START_NOT_STICKY }
        if (intent?.action == ACTION_RECONNECT) {
            reconnectRequested = true
            if (alive) pollThread?.interrupt()
        }
        if (!alive) {
            alive = true
            pollThread = Thread({ pollLoop() }, "pd-poll").also { it.start() }
        }
        if (intent?.action == ACTION_UPLOAD) {
            val clip = intent.clipData
            val uris = ArrayList<Uri>()
            if (clip != null) for (i in 0 until clip.itemCount) clip.getItemAt(i).uri?.let { uris.add(it) }
            intent.data?.let { if (uris.isEmpty()) uris.add(it) }
            val rels = intent.getStringArrayListExtra(EXTRA_REL_PATHS)
            for (idx in uris.indices) {
                val rel = if (rels != null && idx < rels.size) rels[idx] else ""
                enqueueUpload(uris[idx], rel)
            }
        } else if (intent?.action == ACTION_SEND_TEXT) {
            val text = intent.getStringExtra(EXTRA_TEXT)
            if (!text.isNullOrBlank()) enqueueText(text)
        }
        return START_STICKY
    }

    private fun enqueueText(text: String) {
        val id = UUID.randomUUID().toString()
        val bytesLen = text.toByteArray(Charsets.UTF_8).size.toLong()
        History.add(
            HistoryItem(
                id = id,
                up = true,
                name = "[文本] " + textPreview(text),
                size = bytesLen,
                time = System.currentTimeMillis(),
                status = "running",
                progress = 50,
                isText = true,
                text = text
            )
        )
        uploader.execute { doSendText(id, text) }
    }

    private fun doSendText(id: String, text: String) {
        val p = Store.load(this)
        if (p == null) { fail(id, "未配对"); return }
        try {
            var ip = resolveIp(p)
            if (ip == null) { Conn.set(false, null, message = NO_IP_HINT); fail(id, NO_IP_HINT); return }
            var attempt = 0
            while (true) {
                try {
                    Api.sendText(p, ip!!, text)
                    History.update(id, true) { h -> h.status = "done"; h.progress = 100; h.error = null }
                    return
                } catch (e: UnauthorizedException) {
                    throw e
                } catch (e: java.io.IOException) {
                    if (attempt++ >= 1) throw e
                    Conn.set(false, null)
                    ip = resolveIp(p)
                    if (ip == null) { Conn.set(false, null, message = NO_IP_HINT); fail(id, NO_IP_HINT); return }
                }
            }
        } catch (e: UnauthorizedException) {
            fail(id, "配对已失效，请重新配对")
        } catch (e: Exception) {
            fail(id, "发送失败：${e.message ?: e.javaClass.simpleName}")
        }
    }

    private fun enqueueUpload(uri: Uri, rel: String) {
        val info = Files.info(contentResolver, uri)
        val id = UUID.randomUUID().toString()
        History.add(HistoryItem(id, true, info.name, info.size, System.currentTimeMillis(), "running", 0, uri.toString()))
        uploader.execute { doUpload(id, uri, info, rel) }
    }

    private fun resolveIp(p: Pairing): String? {
        Conn.ip?.let { return it }
        val r = Api.resolve(p) ?: return null
        Conn.set(true, r.first, r.second)
        return r.first
    }

    private fun doUpload(id: String, uri: Uri, info: Files.Info, rel: String) {
        val p = Store.load(this)
        if (p == null) { fail(id, "未配对"); return }
        try {
            var ip = resolveIp(p)
            if (ip == null) { Conn.set(false, null, message = NO_IP_HINT); fail(id, NO_IP_HINT); return }
            var attempt = 0
            while (true) {
                try {
                    val ins = contentResolver.openInputStream(uri) ?: throw java.io.IOException("无法读取文件")
                    var lastPct = -1
                    ins.use {
                        Api.upload(p, ip!!, info.name, rel, info.mtime, info.size, it) { sent ->
                            val pct = if (info.size > 0) (sent * 100 / info.size).toInt().coerceAtMost(100) else 0
                            if (pct != lastPct) { lastPct = pct; History.update(id) { h -> h.progress = pct } }
                        }
                    }
                    History.update(id, true) { h -> h.status = "done"; h.progress = 100; h.error = null }
                    TransferBadgeStore.markSent(uri.toString(), info.name, info.size, id)
                    FileEvents.notifyChanged()
                    return
                } catch (e: UnauthorizedException) { throw e
                } catch (e: java.io.IOException) {
                    // 连接类错误：换 IP 重试一次
                    if (attempt++ >= 1) throw e
                    Conn.set(false, null)
                    ip = resolveIp(p)
                    if (ip == null) { Conn.set(false, null, message = NO_IP_HINT); fail(id, NO_IP_HINT); return }
                }
            }
        } catch (e: UnauthorizedException) {
            fail(id, "配对已失效，请重新配对")
        } catch (e: SecurityException) {
            fail(id, "没有读取该文件的权限，请重新选择文件")
        } catch (e: Exception) {
            fail(id, "上传失败：${e.message ?: e.javaClass.simpleName}")
        }
    }

    private fun fail(id: String, msg: String) {
        History.update(id, true) { h -> h.status = "failed"; h.error = msg }
    }

    private fun pollLoop() {
        var backoff = 1000L
        var lastText = ""
        fun showConnected(text: String) {
            if (text != lastText || !isForeground) {
                lastText = text
                updateNotif(text)
            }
        }
        fun clearNotif() {
            lastText = ""
            hideForegroundNotif()
        }
        while (alive) {
            val p = Store.load(this)
            if (p == null) { stopSelf(); return }
            try {
                var ip = Conn.ip
                if (ip == null) {
                    val r = Api.resolve(p)
                    if (r == null) {
                        Conn.set(false, null, message = NO_IP_HINT)
                        clearNotif()
                        sleepBackoff(backoff); backoff = (backoff * 2).coerceAtMost(30000)
                        continue
                    }
                    ip = r.first
                    Conn.set(true, ip, r.second)
                }
                showConnected("已连接 ${Conn.pcName ?: p.name}（$ip）")
                val items = Api.outbox(p, ip, 25)
                Conn.set(true, ip, message = "")
                backoff = 1000
                for (it in items) {
                    if (!alive) break
                    receive(p, ip, it)
                }
            } catch (e: UnauthorizedException) {
                Conn.set(false, null, message = "配对已失效（token 错误），请重新配对")
                clearNotif()
                sleepBackoff(30000)
            } catch (e: InterruptedException) {
                if (!alive) return
                if (reconnectRequested) {
                    reconnectRequested = false
                    backoff = 1000L
                    continue
                }
                return
            } catch (e: Exception) {
                // 网络不可达：清除当前 IP，摘掉状态栏通知，后台静默重连
                Conn.set(false, null, message = "连接中断，正在重连…")
                clearNotif()
                sleepBackoff(backoff); backoff = (backoff * 2).coerceAtMost(30000)
            }
        }
    }

    private fun sleepBackoff(ms: Long) {
        try { Thread.sleep(ms) } catch (e: InterruptedException) { alive = false }
    }

    private fun receive(p: Pairing, ip: String, item: Api.OutItem) {
        if (item.kind == "text") {
            Api.ack(p, ip, item.id)
            val txt = item.text
            val preview = textPreview(txt)
            History.add(
                HistoryItem(
                    id = UUID.randomUUID().toString(),
                    up = false,
                    name = "[文本] $preview",
                    size = txt.toByteArray(Charsets.UTF_8).size.toLong(),
                    time = System.currentTimeMillis(),
                    status = "done",
                    progress = 100,
                    isText = true,
                    text = txt
                )
            )
            notifyReceivedText(preview)
            return
        }
        val name = Files.safeName(item.name)
        val id = UUID.randomUUID().toString()
        History.add(HistoryItem(id, false, name, item.size, System.currentTimeMillis(), "running"))
        var sink: Files.Sink? = null
        try {
            val s = Files.openDownloadSink(this, name, item.rel)
            sink = s
            var last = -1
            val total = Api.download(p, ip, item.id, s.out) { got ->
                val pct = if (item.size > 0) (got * 100 / item.size).toInt().coerceAtMost(100) else 0
                if (pct != last) { last = pct; History.update(id) { h -> h.progress = pct } }
            }
            if (item.size >= 0 && total != item.size) throw java.io.IOException("文件不完整")
            s.finish()
            sink = null
            Api.ack(p, ip, item.id) // 保存成功后再确认
            TransferBadgeStore.markReceived(s.savedUri.toString(), s.savedName, total, id)
            History.update(id, true) { h ->
                h.status = "done"
                h.progress = 100
                h.size = total
                h.name = s.savedName
                h.uri = s.savedUri.toString()
            }
            FileEvents.notifyChanged()
        } catch (e: Exception) {
            try { sink?.abort?.invoke() } catch (x: Exception) { }
            History.update(id, true) { h -> h.status = "failed"; h.error = "接收失败：${e.message ?: e.javaClass.simpleName}" }
            throw e // 交给外层做退避/重连；未 ack 的文件会在下次轮询再次出现
        }
    }

    private fun notifyReceivedText(preview: String) {
        try {
            val pi = PendingIntent.getActivity(
                this, 2, Intent(this, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            val n = NotificationCompat.Builder(this, CHANNEL)
                .setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentTitle("收到来自电脑的文本")
                .setContentText(preview)
                .setContentIntent(pi)
                .setAutoCancel(true)
                .build()
            getSystemService(NotificationManager::class.java).notify(NOTIF_TEXT_ID, n)
        } catch (_: Exception) { }
    }

    override fun onDestroy() {
        alive = false
        running = false
        pollThread?.interrupt()
        uploader.shutdown()
        Conn.set(false, null)
        super.onDestroy()
    }
}



