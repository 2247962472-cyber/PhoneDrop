package com.phonedrop.app

import android.content.Context
import android.webkit.MimeTypeMap
import org.json.JSONArray
import java.security.MessageDigest

object FileCatalog {
    val DEFAULT_CATEGORIES = listOf("PPT", "PDF", "Word", "Excel", "图片", "视频", "音频", "压缩包", "其他")

    private val EXT_TO_CAT = mapOf(
        "ppt" to "PPT", "pptx" to "PPT", "pps" to "PPT", "ppsx" to "PPT", "dps" to "PPT",
        "pdf" to "PDF",
        "doc" to "Word", "docx" to "Word", "wps" to "Word", "rtf" to "Word", "odt" to "Word", "txt" to "Word", "md" to "Word",
        "xls" to "Excel", "xlsx" to "Excel", "csv" to "Excel", "et" to "Excel", "ods" to "Excel",
        "jpg" to "图片", "jpeg" to "图片", "png" to "图片", "gif" to "图片", "webp" to "图片",
        "bmp" to "图片", "heic" to "图片", "heif" to "图片", "svg" to "图片", "tif" to "图片", "tiff" to "图片",
        "mp4" to "视频", "mkv" to "视频", "avi" to "视频", "mov" to "视频", "webm" to "视频",
        "m4v" to "视频", "3gp" to "视频", "flv" to "视频", "ts" to "视频",
        "mp3" to "音频", "wav" to "音频", "flac" to "音频", "aac" to "音频", "m4a" to "音频",
        "ogg" to "音频", "opus" to "音频", "wma" to "音频", "amr" to "音频",
        "zip" to "压缩包", "rar" to "压缩包", "7z" to "压缩包", "tar" to "压缩包",
        "gz" to "压缩包", "bz2" to "压缩包", "xz" to "压缩包"
    )

    private val MIME_MAP = mapOf(
        "pdf" to "application/pdf",
        "ppt" to "application/vnd.ms-powerpoint",
        "pptx" to "application/vnd.openxmlformats-officedocument.presentationml.presentation",
        "pps" to "application/vnd.ms-powerpoint",
        "ppsx" to "application/vnd.openxmlformats-officedocument.presentationml.slideshow",
        "doc" to "application/msword",
        "docx" to "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
        "xls" to "application/vnd.ms-excel",
        "xlsx" to "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
        "wps" to "application/vnd.ms-works",
        "et" to "application/vnd.ms-excel",
        "dps" to "application/vnd.ms-powerpoint",
        "csv" to "text/csv",
        "txt" to "text/plain",
        "md" to "text/markdown",
        "zip" to "application/zip",
        "rar" to "application/vnd.rar",
        "7z" to "application/x-7z-compressed",
        "apk" to "application/vnd.android.package-archive"
    )

    fun extOf(fileName: String): String {
        val dot = fileName.lastIndexOf('.')
        if (dot < 0 || dot == fileName.length - 1) return ""
        return fileName.substring(dot + 1).lowercase()
    }

    fun categoryOf(fileName: String): String = EXT_TO_CAT[extOf(fileName)] ?: "其他"

    fun computeSubdir(fileName: String, rel: String): String {
        val cleaned = Files.safeRel(rel)
        return if (cleaned.isNotEmpty()) cleaned else categoryOf(fileName)
    }

    fun uniqueName(desired: String, existingNames: Set<String>): String {
        val lowerSet = existingNames.map { it.lowercase() }.toHashSet()
        if (!lowerSet.contains(desired.lowercase())) return desired
        val dot = desired.lastIndexOf('.')
        val base = if (dot > 0) desired.substring(0, dot) else desired
        val ext = if (dot > 0) desired.substring(dot) else ""
        var i = 1
        while (true) {
            val cand = "$base ($i)$ext"
            if (!lowerSet.contains(cand.lowercase())) return cand
            i++
        }
    }

    fun mimeTypeOf(fileName: String): String {
        val ext = extOf(fileName)
        if (ext.isEmpty()) return "application/octet-stream"
        return MIME_MAP[ext]
            ?: MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
            ?: "application/octet-stream"
    }
}

object FileMetaStore {
    private const val PREF = "pd_files"
    private const val KEY_FAVS = "favorites"
    private const val KEY_FOLDERS = "custom_folders"
    private const val KEY_FOLDERS_ORDERED = "custom_folders_ordered"
    private const val KEY_UNSEEN = "unseen"

    private fun sp(c: Context) = c.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    @Synchronized
    fun isFavorite(c: Context, uriStr: String): Boolean =
        sp(c).getStringSet(KEY_FAVS, emptySet())?.contains(uriStr) == true

    @Synchronized
    fun toggleFavorite(c: Context, uriStr: String): Boolean {
        val set = sp(c).getStringSet(KEY_FAVS, emptySet())?.toMutableSet() ?: mutableSetOf()
        val nowFav = if (set.contains(uriStr)) { set.remove(uriStr); false } else { set.add(uriStr); true }
        sp(c).edit().putStringSet(KEY_FAVS, set).apply()
        return nowFav
    }

    @Synchronized
    fun setFavorite(c: Context, uriStr: String, fav: Boolean) {
        val set = sp(c).getStringSet(KEY_FAVS, emptySet())?.toMutableSet() ?: mutableSetOf()
        if (fav) set.add(uriStr) else set.remove(uriStr)
        sp(c).edit().putStringSet(KEY_FAVS, set).apply()
    }

    @Synchronized
    fun getCustomFolders(c: Context): List<String> {
        val s = sp(c)
        val raw = s.getString(KEY_FOLDERS_ORDERED, null)
        if (raw != null) {
            return parseFolderList(raw)
        }
        val legacy = (s.getStringSet(KEY_FOLDERS, emptySet()) ?: emptySet()).sorted()
        if (legacy.isNotEmpty()) {
            saveCustomFolders(c, legacy)
        }
        return legacy
    }

    private fun parseFolderList(raw: String): List<String> {
        val list = ArrayList<String>()
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val name = arr.optString(i, "").trim()
                if (name.isNotEmpty() && name !in list) list.add(name)
            }
        } catch (_: Exception) {
        }
        return list
    }

    private fun saveCustomFolders(c: Context, list: List<String>) {
        val arr = JSONArray()
        list.forEach { arr.put(it) }
        sp(c).edit().putString(KEY_FOLDERS_ORDERED, arr.toString()).apply()
    }

    @Synchronized
    fun addCustomFolder(c: Context, folderName: String): String {
        val clean = Files.safeName(folderName)
        if (clean.isEmpty() || clean == "全部" || clean == "收藏" || clean in FileCatalog.DEFAULT_CATEGORIES) {
            return clean
        }
        val list = getCustomFolders(c).toMutableList()
        if (!list.contains(clean)) {
            list.add(0, clean)
            saveCustomFolders(c, list)
        }
        return clean
    }

    @Synchronized
    fun syncDiscoveredFolders(c: Context, discovered: Collection<String>) {
        if (discovered.isEmpty()) return
        val list = getCustomFolders(c).toMutableList()
        var changed = false
        for (name in discovered.sorted()) {
            if (name.isNotEmpty() && name != "全部" && name != "收藏" && name !in FileCatalog.DEFAULT_CATEGORIES && !list.contains(name)) {
                list.add(name)
                changed = true
            }
        }
        if (changed) saveCustomFolders(c, list)
    }

    @Synchronized
    fun pinCustomFolder(c: Context, folderName: String): Boolean {
        val list = getCustomFolders(c).toMutableList()
        val idx = list.indexOf(folderName)
        if (idx <= 0) return false
        list.removeAt(idx)
        list.add(0, folderName)
        saveCustomFolders(c, list)
        return true
    }

    @Synchronized
    fun moveCustomFolder(c: Context, folderName: String, delta: Int): Boolean {
        val list = getCustomFolders(c).toMutableList()
        val idx = list.indexOf(folderName)
        if (idx < 0) return false
        val target = idx + delta
        if (target !in list.indices) return false
        list.removeAt(idx)
        list.add(target, folderName)
        saveCustomFolders(c, list)
        return true
    }

    @Synchronized
    fun renameCustomFolder(c: Context, oldName: String, newName: String): Boolean {
        val cleanNew = Files.safeName(newName)
        if (cleanNew.isEmpty() || cleanNew == oldName || cleanNew == "全部" || cleanNew == "收藏" || cleanNew in FileCatalog.DEFAULT_CATEGORIES) {
            return false
        }
        val list = getCustomFolders(c).toMutableList()
        if (cleanNew in list) return false
        val idx = list.indexOf(oldName)
        if (idx >= 0) {
            list[idx] = cleanNew
        } else {
            list.add(0, cleanNew)
        }
        saveCustomFolders(c, list)
        val set = sp(c).getStringSet(KEY_FOLDERS, emptySet())?.toMutableSet()
        if (set != null && set.remove(oldName)) {
            set.add(cleanNew)
            sp(c).edit().putStringSet(KEY_FOLDERS, set).apply()
        }
        return true
    }

    @Synchronized
    fun removeCustomFolder(c: Context, folderName: String) {
        val list = getCustomFolders(c).toMutableList()
        if (list.remove(folderName)) {
            saveCustomFolders(c, list)
        }
        val set = sp(c).getStringSet(KEY_FOLDERS, emptySet())?.toMutableSet()
        if (set != null && set.remove(folderName)) {
            sp(c).edit().putStringSet(KEY_FOLDERS, set).apply()
        }
    }

    @Synchronized
    fun markUnseen(c: Context, uriStr: String) {
        val set = sp(c).getStringSet(KEY_UNSEEN, emptySet())?.toMutableSet() ?: mutableSetOf()
        set.add(uriStr)
        sp(c).edit().putStringSet(KEY_UNSEEN, set).apply()
    }

    @Synchronized
    fun markSeen(c: Context, uriStr: String) {
        val set = sp(c).getStringSet(KEY_UNSEEN, emptySet())?.toMutableSet() ?: return
        if (set.remove(uriStr)) sp(c).edit().putStringSet(KEY_UNSEEN, set).apply()
    }

    @Synchronized
    fun isUnseen(c: Context, uriStr: String): Boolean =
        sp(c).getStringSet(KEY_UNSEEN, emptySet())?.contains(uriStr) == true

    @Synchronized
    fun migrateUri(c: Context, oldUriStr: String, newUriStr: String) {
        if (oldUriStr == newUriStr) return
        val s = sp(c)
        val favs = s.getStringSet(KEY_FAVS, emptySet())?.toMutableSet() ?: mutableSetOf()
        val unseen = s.getStringSet(KEY_UNSEEN, emptySet())?.toMutableSet() ?: mutableSetOf()
        val ed = s.edit()
        if (favs.remove(oldUriStr)) { favs.add(newUriStr); ed.putStringSet(KEY_FAVS, favs) }
        if (unseen.remove(oldUriStr)) { unseen.add(newUriStr); ed.putStringSet(KEY_UNSEEN, unseen) }
        val oldKey = pdfPageKey(oldUriStr)
        val page = s.getInt(oldKey, -1)
        if (page >= 0) {
            ed.remove(oldKey)
            ed.putInt(pdfPageKey(newUriStr), page)
        }
        ed.apply()
    }

    @Synchronized
    fun removeUri(c: Context, uriStr: String) {
        val s = sp(c)
        val favs = s.getStringSet(KEY_FAVS, emptySet())?.toMutableSet() ?: mutableSetOf()
        val unseen = s.getStringSet(KEY_UNSEEN, emptySet())?.toMutableSet() ?: mutableSetOf()
        val ed = s.edit()
        if (favs.remove(uriStr)) ed.putStringSet(KEY_FAVS, favs)
        if (unseen.remove(uriStr)) ed.putStringSet(KEY_UNSEEN, unseen)
        ed.remove(pdfPageKey(uriStr))
        ed.apply()
    }

    private fun pdfPageKey(uriStr: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(uriStr.toByteArray())
        val hex = digest.take(8).joinToString("") { "%02x".format(it) }
        return "pdf_page_$hex"
    }

    fun getPdfPage(c: Context, uriStr: String): Int =
        sp(c).getInt(pdfPageKey(uriStr), 0).coerceAtLeast(0)

    fun savePdfPage(c: Context, uriStr: String, page: Int) {
        sp(c).edit().putInt(pdfPageKey(uriStr), page.coerceAtLeast(0)).apply()
    }
}

enum class TransferBadge {
    SENT,
    RECEIVED
}

/**
 * 会话级（仅内存）文件传输角标记录：区分「新送」和「新收」，点击查看后清除，关闭应用后自然清空。
 */
object TransferBadgeStore {
    private data class HistoryEntry(val badge: TransferBadge, val uriStr: String?, val name: String, val size: Long)

    private val byHistoryId = HashMap<String, HistoryEntry>()
    private val byUri = HashMap<String, TransferBadge>()
    private val byNameSize = HashMap<String, TransferBadge>()
    private val byName = HashMap<String, TransferBadge>()

    private fun nameSizeKey(name: String, size: Long): String = "$name\u0000$size"

    @Synchronized
    fun markSent(uriStr: String?, name: String, size: Long, historyId: String? = null) {
        mark(TransferBadge.SENT, uriStr, name, size, historyId)
    }

    @Synchronized
    fun markReceived(uriStr: String?, name: String, size: Long, historyId: String? = null) {
        mark(TransferBadge.RECEIVED, uriStr, name, size, historyId)
    }

    private fun mark(badge: TransferBadge, uriStr: String?, name: String, size: Long, historyId: String?) {
        if (!historyId.isNullOrEmpty()) byHistoryId[historyId] = HistoryEntry(badge, uriStr, name, size)
        if (!uriStr.isNullOrEmpty()) byUri[uriStr] = badge
        if (name.isNotEmpty()) {
            if (size >= 0L) byNameSize[nameSizeKey(name, size)] = badge
            byName[name] = badge
        }
    }

    @Synchronized
    fun get(uriStr: String, name: String, size: Long): TransferBadge? =
        byUri[uriStr] ?: byNameSize[nameSizeKey(name, size)] ?: byName[name]

    @Synchronized
    fun getByHistoryId(historyId: String): TransferBadge? = byHistoryId[historyId]?.badge

    @Synchronized
    fun clear(uriStr: String?, name: String? = null, size: Long? = null, historyId: String? = null) {
        if (!historyId.isNullOrEmpty()) byHistoryId.remove(historyId)
        if (!uriStr.isNullOrEmpty()) {
            byUri.remove(uriStr)
            byHistoryId.entries.removeAll { it.value.uriStr == uriStr }
        }
        if (!name.isNullOrEmpty()) {
            if (size != null && size >= 0L) {
                byNameSize.remove(nameSizeKey(name, size))
                byHistoryId.entries.removeAll { it.value.name == name && it.value.size == size }
            } else {
                val prefix = "$name\u0000"
                byNameSize.keys.removeAll { it.startsWith(prefix) }
                byHistoryId.entries.removeAll { it.value.name == name }
            }
            byName.remove(name)
        }
    }

    @Synchronized
    fun clearAll() {
        byHistoryId.clear()
        byUri.clear()
        byNameSize.clear()
        byName.clear()
    }
}
