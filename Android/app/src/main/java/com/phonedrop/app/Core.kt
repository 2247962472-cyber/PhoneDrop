package com.phonedrop.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URLDecoder

const val NO_IP_HINT = "无法连接电脑：校园网/公共Wi-Fi通常开启了设备隔离。请让电脑开启「移动热点」并让手机连上，或用数据线连接电脑（USB调试）后点击电脑端『USB连接』"

data class Pairing(val name: String, val port: Int, val token: String, val ips: List<String>)

object PairParser {
    /** phonedrop://pair?name=..&port=53318&token=..&ips=a,b,127.0.0.1 */
    fun parseUri(text: String): Pairing? {
        val s = text.trim()
        val prefix = "phonedrop://pair?"
        if (!s.startsWith(prefix, ignoreCase = true)) return null
        val map = HashMap<String, String>()
        for (kv in s.substring(prefix.length).split("&")) {
            val i = kv.indexOf('=')
            if (i <= 0) continue
            map[kv.substring(0, i)] = try { URLDecoder.decode(kv.substring(i + 1), "UTF-8") } catch (e: Exception) { kv.substring(i + 1) }
        }
        val token = map["token"]?.takeIf { it.isNotEmpty() } ?: return null
        val port = map["port"]?.toIntOrNull() ?: 53318
        val ips = (map["ips"] ?: "").split(",").map { it.trim() }.filter { it.isNotEmpty() }
        if (ips.isEmpty()) return null
        return Pairing(map["name"]?.ifEmpty { null } ?: "电脑", port, token, ips)
    }

    /** ip:port:token */
    fun parseManual(text: String): Pairing? {
        val parts = text.trim().split(":")
        if (parts.size != 3) return null
        val port = parts[1].trim().toIntOrNull() ?: return null
        val ip = parts[0].trim()
        val token = parts[2].trim()
        if (ip.isEmpty() || token.isEmpty() || port !in 1..65535) return null
        val ips = if (ip == "127.0.0.1") listOf(ip) else listOf(ip, "127.0.0.1")
        return Pairing("电脑", port, token, ips)
    }

    fun parse(text: String): Pairing? = parseUri(text) ?: parseManual(text)
}

object Store {
    private fun sp(c: Context) = c.getSharedPreferences("pd", Context.MODE_PRIVATE)

    fun save(c: Context, p: Pairing) {
        sp(c).edit().putString("name", p.name).putInt("port", p.port)
            .putString("token", p.token).putString("ips", p.ips.joinToString(",")).commit()
    }

    fun load(c: Context): Pairing? {
        val s = sp(c)
        val token = s.getString("token", null) ?: return null
        val ips = (s.getString("ips", "") ?: "").split(",").filter { it.isNotEmpty() }
        if (ips.isEmpty()) return null
        return Pairing(s.getString("name", "电脑") ?: "电脑", s.getInt("port", 53318), token, ips)
    }

    fun clear(c: Context) = sp(c).edit().clear().commit()
}

data class HistoryItem(
    val id: String,
    val up: Boolean,            // true = 手机→电脑
    var name: String,
    var size: Long,
    val time: Long,
    var status: String,         // running / done / failed
    var progress: Int = 0,
    var uri: String? = null,    // 上传源或已保存文件，用于重试/打开
    var error: String? = null,
    val isText: Boolean = false,
    var text: String? = null,
)

fun textPreview(text: String): String {
    val s = text.replace("\r\n", " ").replace('\r', ' ').replace('\n', ' ').replace('\t', ' ').trim()
    return if (s.length > 40) s.substring(0, 40) + "…" else s
}

object History {
    private val items = ArrayList<HistoryItem>()
    private var file: File? = null
    private val listeners = java.util.concurrent.CopyOnWriteArrayList<() -> Unit>()
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    private var lastSave = 0L

    @Synchronized
    fun init(c: Context) {
        if (file != null) return
        val f = File(c.filesDir, "history.json")
        file = f
        try {
            if (f.exists()) {
                val arr = JSONArray(f.readText())
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    var st = o.optString("status")
                    if (st == "running") st = "failed" // 进程被杀时遗留
                    items.add(HistoryItem(o.getString("id"), o.getBoolean("up"), o.getString("name"),
                        o.optLong("size"), o.optLong("time"), st, o.optInt("progress"),
                        if (o.has("uri")) o.getString("uri") else null,
                        if (o.has("error")) o.getString("error") else null,
                        o.optBoolean("isText", false),
                        if (o.has("text")) o.getString("text") else null))
                }
            }
        } catch (e: Exception) { /* 损坏则忽略 */ }
    }

    fun addListener(l: () -> Unit) { listeners.add(l) }
    fun removeListener(l: () -> Unit) { listeners.remove(l) }

    @Synchronized fun snapshot(): List<HistoryItem> = items.map { it.copy() }

    @Synchronized fun add(item: HistoryItem) {
        items.add(0, item)
        while (items.size > 300) items.removeAt(items.size - 1)
        saveLocked(); notifyChanged()
    }

    @Synchronized fun update(id: String, force: Boolean = false, block: (HistoryItem) -> Unit) {
        val it = items.firstOrNull { x -> x.id == id } ?: return
        block(it)
        val now = System.currentTimeMillis()
        if (force || now - lastSave > 1000) saveLocked()
        notifyChanged()
    }

    @Synchronized fun remove(id: String) { items.removeAll { it.id == id }; saveLocked(); notifyChanged() }

    private fun saveLocked() {
        lastSave = System.currentTimeMillis()
        val f = file ?: return
        try {
            val arr = JSONArray()
            for (it in items) arr.put(JSONObject().apply {
                put("id", it.id); put("up", it.up); put("name", it.name); put("size", it.size)
                put("time", it.time); put("status", it.status); put("progress", it.progress)
                it.uri?.let { u -> put("uri", u) }; it.error?.let { e -> put("error", e) }
                if (it.isText) put("isText", true)
                it.text?.let { t -> put("text", t) }
            })
            val tmp = File(f.parentFile, "history.json.tmp")
            tmp.writeText(arr.toString())
            tmp.renameTo(f)
        } catch (e: Exception) { }
    }

    private fun notifyChanged() { main.post { listeners.forEach { it() } } }
}

/** 连接状态（进程内共享） */
object Conn {
    @Volatile var connected = false
    @Volatile var ip: String? = null
    @Volatile var pcName: String? = null
    @Volatile var message: String = ""
    private val listeners = java.util.concurrent.CopyOnWriteArrayList<() -> Unit>()
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    fun addListener(l: () -> Unit) { listeners.add(l) }
    fun removeListener(l: () -> Unit) { listeners.remove(l) }
    fun set(connected: Boolean, ip: String?, name: String? = this.pcName, message: String = "") {
        this.connected = connected; this.ip = ip; if (name != null) this.pcName = name; this.message = message
        main.post { listeners.forEach { it() } }
    }
}

/** 文件列表变更通知（进程内共享） */
object FileEvents {
    private val listeners = java.util.concurrent.CopyOnWriteArrayList<() -> Unit>()
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    fun addListener(l: () -> Unit) { listeners.add(l) }
    fun removeListener(l: () -> Unit) { listeners.remove(l) }
    fun notifyChanged() { main.post { listeners.forEach { it() } } }
}
