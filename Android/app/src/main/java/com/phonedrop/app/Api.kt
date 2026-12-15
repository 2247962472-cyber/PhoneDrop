package com.phonedrop.app

import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.Callable
import java.util.concurrent.Executors

class UnauthorizedException : IOException("token 无效（401），请重新配对")

object Api {
    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")
    val deviceName: String get() = Build.MODEL ?: "Android"

    private fun open(p: Pairing, ip: String, path: String, method: String = "GET", auth: Boolean = true,
                     connectTimeout: Int = 3000, readTimeout: Int = 15000): HttpURLConnection {
        val host = if (ip.contains(":")) "[$ip]" else ip
        val c = URL("http://$host:${p.port}$path").openConnection() as HttpURLConnection
        c.requestMethod = method
        c.connectTimeout = connectTimeout
        c.readTimeout = readTimeout
        c.useCaches = false
        if (auth) {
            c.setRequestProperty("X-PD-Token", p.token)
            c.setRequestProperty("X-PD-Device", enc(deviceName))
        }
        return c
    }

    private fun check(c: HttpURLConnection) {
        val code = c.responseCode
        if (code == 401) throw UnauthorizedException()
        if (code !in 200..299) throw IOException("HTTP $code")
    }

    private fun readText(c: HttpURLConnection): String =
        c.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }

    /** 成功返回 PC 名，失败返回 null */
    fun ping(p: Pairing, ip: String): String? = try {
        val c = open(p, ip, "/api/ping", auth = false, connectTimeout = 2000, readTimeout = 2000)
        try {
            if (c.responseCode == 200) {
                val o = JSONObject(readText(c))
                if (o.optString("app") == "PhoneDrop") o.optString("name", p.name) else null
            } else null
        } finally { c.disconnect() }
    } catch (e: Exception) { null }

    /** 并发 ping 所有 ip，返回第一个成功的 (ip, 名称)；优先 preferred 不做保证，仅取最先返回者 */
    fun resolve(p: Pairing): Pair<String, String>? {
        val pool = Executors.newFixedThreadPool(p.ips.size.coerceIn(1, 8))
        try {
            val cs = java.util.concurrent.ExecutorCompletionService<Pair<String, String>?>(pool)
            for (ip in p.ips) cs.submit(Callable { ping(p, ip)?.let { n -> ip to n } })
            repeat(p.ips.size) {
                val r = try { cs.take().get() } catch (e: Exception) { null }
                if (r != null) return r
            }
            return null
        } finally { pool.shutdownNow() }
    }

    fun auth(p: Pairing, ip: String) {
        val c = open(p, ip, "/api/auth")
        try { check(c); readText(c) } finally { c.disconnect() }
    }

    class OutItem(
        val id: String,
        val name: String,
        val rel: String,
        val size: Long,
        val kind: String = "file",
        val text: String = ""
    )

    fun outbox(p: Pairing, ip: String, wait: Int): List<OutItem> {
        val c = open(p, ip, "/api/outbox?wait=$wait", readTimeout = (wait + 15) * 1000)
        try {
            check(c)
            val arr = JSONArray(readText(c))
            return (0 until arr.length()).map {
                val o = arr.getJSONObject(it)
                OutItem(
                    o.getString("id"),
                    o.optString("name", "file"),
                    o.optString("rel", ""),
                    o.optLong("size", -1),
                    o.optString("kind", "file"),
                    o.optString("text", "")
                )
            }
        } finally { c.disconnect() }
    }

    fun ack(p: Pairing, ip: String, id: String) {
        val c = open(p, ip, "/api/outbox/${enc(id)}/ack", "POST")
        try {
            c.doOutput = true
            c.setFixedLengthStreamingMode(0)
            c.outputStream.close()
            check(c); readText(c)
        } finally { c.disconnect() }
    }

    /** 流式下载 outbox 项，写入 sink；返回写入字节数 */
    fun download(p: Pairing, ip: String, id: String, sink: OutputStream, onProgress: (Long) -> Unit): Long {
        val c = open(p, ip, "/api/outbox/${enc(id)}", readTimeout = 30000)
        try {
            check(c)
            var total = 0L
            val buf = ByteArray(64 * 1024)
            c.inputStream.use { ins ->
                while (true) {
                    val n = ins.read(buf)
                    if (n < 0) break
                    sink.write(buf, 0, n); total += n; onProgress(total)
                }
            }
            sink.flush()
            return total
        } finally { c.disconnect() }
    }

    fun sendText(p: Pairing, ip: String, text: String) {
        val bytes = JSONObject().put("text", text).toString().toByteArray(Charsets.UTF_8)
        val c = open(p, ip, "/api/text", "POST", readTimeout = 15000)
        try {
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            c.setFixedLengthStreamingMode(bytes.size)
            c.outputStream.use { it.write(bytes) }
            check(c)
            readText(c)
        } finally { c.disconnect() }
    }

    /** 流式上传；size<0 时用分块模式 */
    fun upload(p: Pairing, ip: String, name: String, rel: String, mtime: Long?, size: Long,
               input: InputStream, onProgress: (Long) -> Unit): String {
        val q = StringBuilder("/api/upload?name=${enc(name)}&rel=${enc(rel)}")
        if (mtime != null && mtime > 0) q.append("&mtime=$mtime")
        val c = open(p, ip, q.toString(), "POST", readTimeout = 120000)
        try {
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/octet-stream")
            if (size >= 0) c.setFixedLengthStreamingMode(size) else c.setChunkedStreamingMode(64 * 1024)
            var sent = 0L
            val buf = ByteArray(64 * 1024)
            c.outputStream.use { out ->
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n); sent += n; onProgress(sent)
                }
            }
            check(c)
            return JSONObject(readText(c)).optString("savedAs", name)
        } finally { c.disconnect() }
    }
}

object Files {
    class Info(val name: String, val size: Long, val mtime: Long?)

    fun info(cr: ContentResolver, uri: Uri): Info {
        var name: String? = null
        var size = -1L
        var mtime: Long? = null
        if (uri.scheme == "content") {
            try {
                cr.query(uri, null, null, null, null)?.use { c ->
                    if (c.moveToFirst()) {
                        val ni = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (ni >= 0 && !c.isNull(ni)) name = c.getString(ni)
                        val si = c.getColumnIndex(OpenableColumns.SIZE)
                        if (si >= 0 && !c.isNull(si)) size = c.getLong(si)
                        val mi = c.getColumnIndex("last_modified")
                        if (mi >= 0 && !c.isNull(mi)) mtime = c.getLong(mi)
                    }
                }
            } catch (e: Exception) { }
        } else if (uri.scheme == "file") {
            val f = File(uri.path ?: "")
            name = f.name; size = f.length(); mtime = f.lastModified()
        }
        if (name.isNullOrBlank()) name = uri.lastPathSegment?.substringAfterLast('/') ?: "file"
        if (size < 0) {
            // 退而求其次：用 AssetFileDescriptor 获取长度
            try { cr.openAssetFileDescriptor(uri, "r")?.use { if (it.length >= 0) size = it.length } } catch (e: Exception) { }
        }
        return Info(safeName(name!!), size, mtime)
    }

    fun safeName(n: String): String {
        val s = n.replace(Regex("[\\\\/:*?\"<>|\u0000-\u001f]"), "_").trim().trim('.')
        return s.ifEmpty { "file" }
    }

    fun safeRel(rel: String): String =
        rel.replace('\\', '/').split('/').filter { it.isNotBlank() && it != "." && it != ".." }
            .joinToString("/") { safeName(it) }

    fun formatSize(b: Long): String = when {
        b < 0 -> "未知大小"
        b < 1024 -> "$b B"
        b < 1024 * 1024 -> String.format("%.1f KB", b / 1024.0)
        b < 1024L * 1024 * 1024 -> String.format("%.1f MB", b / 1024.0 / 1024)
        else -> String.format("%.2f GB", b / 1024.0 / 1024 / 1024)
    }

    /** 打开下载目标 Download/PhoneDrop/<分类或rel>/name；返回写入流、保存URI与完成回调 */
    class Sink(val out: OutputStream, val savedUri: Uri, val savedName: String, val finish: () -> Unit, val abort: () -> Unit)

    fun openDownloadSink(ctx: Context, name: String, rel: String): Sink {
        val subdir = FileCatalog.computeSubdir(name, rel)
        val dir = "PhoneDrop/$subdir"
        if (Build.VERSION.SDK_INT >= 29) {
            val cr = ctx.contentResolver
            val relPath = Environment.DIRECTORY_DOWNLOADS + "/" + dir + "/"
            val existing = HashSet<String>()
            try {
                cr.query(
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                    arrayOf(MediaStore.MediaColumns.DISPLAY_NAME),
                    "${MediaStore.MediaColumns.RELATIVE_PATH}=?",
                    arrayOf(relPath),
                    null
                )?.use { c ->
                    val idx = c.getColumnIndex(MediaStore.MediaColumns.DISPLAY_NAME)
                    while (c.moveToNext()) {
                        if (idx >= 0) c.getString(idx)?.let { existing.add(it) }
                    }
                }
            } catch (_: Exception) { }
            val finalName = FileCatalog.uniqueName(name, existing)
            val mime = FileCatalog.mimeTypeOf(finalName)
            val v = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, finalName)
                put(MediaStore.MediaColumns.MIME_TYPE, mime)
                put(MediaStore.MediaColumns.RELATIVE_PATH, relPath)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v) ?: throw IOException("无法创建下载文件")
            val os = cr.openOutputStream(uri) ?: throw IOException("无法写入下载文件")
            return Sink(os, uri, finalName, {
                os.close()
                cr.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            }, {
                try { os.close() } catch (_: Exception) { }
                try { cr.delete(uri, null, null) } catch (_: Exception) { }
            })
        } else {
            val d = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), dir)
            d.mkdirs()
            val existing = (d.list() ?: emptyArray()).toSet()
            val finalName = FileCatalog.uniqueName(name, existing)
            val f = File(d, finalName)
            val os = FileOutputStream(f)
            val uri = androidx.core.content.FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", f)
            return Sink(os, uri, finalName, {
                os.close()
                android.media.MediaScannerConnection.scanFile(ctx, arrayOf(f.absolutePath), null, null)
            }, { try { os.close() } catch (_: Exception) { }; f.delete() })
        }
    }
}
