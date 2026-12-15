package com.phonedrop.app

import android.content.ActivityNotFoundException
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.widget.Toast
import androidx.core.content.FileProvider
import java.io.File
import java.io.IOException

data class ManagedFile(
    val uri: Uri,
    val name: String,
    val size: Long,
    val dateModifiedMs: Long,
    val relativePath: String,
    val folder: String,
    val category: String,
    val mimeType: String,
    val filePath: String? = null
)

object LocalFileRepo {

    fun listFiles(ctx: Context): List<ManagedFile> {
        val list = ArrayList<ManagedFile>()
        if (Build.VERSION.SDK_INT >= 29) {
            val cr = ctx.contentResolver
            val proj = arrayOf(
                MediaStore.MediaColumns._ID,
                MediaStore.MediaColumns.DISPLAY_NAME,
                MediaStore.MediaColumns.SIZE,
                MediaStore.MediaColumns.DATE_MODIFIED,
                MediaStore.MediaColumns.RELATIVE_PATH,
                MediaStore.MediaColumns.MIME_TYPE
            )
            val sel = "${MediaStore.MediaColumns.IS_PENDING}=0 AND (" +
                "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ? OR ${MediaStore.MediaColumns.RELATIVE_PATH}=?)"
            val args = arrayOf("Download/PhoneDrop/%", "Download/PhoneDrop/")
            try {
                cr.query(
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                    proj,
                    sel,
                    args,
                    "${MediaStore.MediaColumns.DATE_MODIFIED} DESC"
                )?.use { c ->
                    val idCol = c.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
                    val nameCol = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
                    val sizeCol = c.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE)
                    val dateCol = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_MODIFIED)
                    val relCol = c.getColumnIndexOrThrow(MediaStore.MediaColumns.RELATIVE_PATH)
                    val mimeCol = c.getColumnIndexOrThrow(MediaStore.MediaColumns.MIME_TYPE)

                    while (c.moveToNext()) {
                        val id = c.getLong(idCol)
                        val name = c.getString(nameCol) ?: continue
                        if (name.startsWith(".pending-")) continue
                        val size = c.getLong(sizeCol)
                        val dateSec = c.getLong(dateCol)
                        val rel = c.getString(relCol) ?: "Download/PhoneDrop/"
                        val rawMime = c.getString(mimeCol)
                        val mime = if (rawMime.isNullOrBlank() || rawMime == "application/octet-stream") {
                            FileCatalog.mimeTypeOf(name)
                        } else {
                            rawMime
                        }
                        val uri = ContentUris.withAppendedId(MediaStore.Downloads.EXTERNAL_CONTENT_URI, id)
                        val folder = extractTopFolder(rel)
                        val cat = FileCatalog.categoryOf(name)
                        list.add(
                            ManagedFile(
                                uri = uri,
                                name = name,
                                size = size,
                                dateModifiedMs = dateSec * 1000L,
                                relativePath = rel,
                                folder = folder,
                                category = cat,
                                mimeType = mime
                            )
                        )
                    }
                }
            } catch (_: Exception) {
            }
        } else {
            val root = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "PhoneDrop")
            if (root.exists() && root.isDirectory) {
                scanLegacyDir(ctx, root, root, list)
                list.sortByDescending { it.dateModifiedMs }
            }
        }
        return list
    }

    private fun scanLegacyDir(ctx: Context, root: File, dir: File, out: MutableList<ManagedFile>) {
        val children = dir.listFiles() ?: return
        for (f in children) {
            if (f.isDirectory) {
                scanLegacyDir(ctx, root, f, out)
            } else if (f.isFile) {
                val relUnderRoot = f.parentFile?.relativeToOrNull(root)?.path?.replace('\\', '/') ?: ""
                val relPath = if (relUnderRoot.isEmpty()) "Download/PhoneDrop/" else "Download/PhoneDrop/$relUnderRoot/"
                val folder = extractTopFolder(relPath)
                val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", f)
                out.add(
                    ManagedFile(
                        uri = uri,
                        name = f.name,
                        size = f.length(),
                        dateModifiedMs = f.lastModified(),
                        relativePath = relPath,
                        folder = folder,
                        category = FileCatalog.categoryOf(f.name),
                        mimeType = FileCatalog.mimeTypeOf(f.name),
                        filePath = f.absolutePath
                    )
                )
            }
        }
    }

    fun extractTopFolder(relativePath: String): String {
        val norm = relativePath.replace('\\', '/').trim('/')
        val prefix = "Download/PhoneDrop"
        if (!norm.startsWith(prefix, ignoreCase = true)) return ""
        val rest = norm.substring(prefix.length).trim('/')
        if (rest.isEmpty()) return ""
        return rest.substringBefore('/')
    }

    fun delete(ctx: Context, file: ManagedFile): Boolean {
        return try {
            val deleted = if (Build.VERSION.SDK_INT >= 29 && file.filePath == null) {
                ctx.contentResolver.delete(file.uri, null, null) > 0
            } else {
                val fp = file.filePath ?: return false
                File(fp).delete()
            }
            if (deleted) {
                FileMetaStore.removeUri(ctx, file.uri.toString())
            }
            deleted
        } catch (e: SecurityException) {
            throw IOException("系统限制了外部文件的删除权限，请在系统「文件管理」中删除", e)
        }
    }

    fun rename(ctx: Context, file: ManagedFile, rawNewName: String): Uri {
        var desired = Files.safeName(rawNewName)
        val oldExt = FileCatalog.extOf(file.name)
        if (oldExt.isNotEmpty() && FileCatalog.extOf(desired).isEmpty()) {
            desired = "$desired.$oldExt"
        }
        if (desired == file.name) return file.uri

        if (Build.VERSION.SDK_INT >= 29 && file.filePath == null) {
            val cr = ctx.contentResolver
            val existing = queryNamesInRel(ctx, file.relativePath)
            val finalName = FileCatalog.uniqueName(desired, existing)
            val cv = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, finalName)
                put(MediaStore.MediaColumns.MIME_TYPE, FileCatalog.mimeTypeOf(finalName))
            }
            try {
                val updated = cr.update(file.uri, cv, null, null)
                if (updated <= 0) throw IOException("重命名失败")
                return file.uri
            } catch (e: SecurityException) {
                throw IOException("系统限制了该文件的重命名权限", e)
            }
        } else {
            val fp = file.filePath ?: throw IOException("无效文件路径")
            val oldFile = File(fp)
            val parent = oldFile.parentFile ?: throw IOException("无效目录")
            val existing = (parent.list() ?: emptyArray()).toSet()
            val finalName = FileCatalog.uniqueName(desired, existing)
            val target = File(parent, finalName)
            if (!oldFile.renameTo(target)) throw IOException("重命名失败")
            val newUri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", target)
            FileMetaStore.migrateUri(ctx, file.uri.toString(), newUri.toString())
            android.media.MediaScannerConnection.scanFile(ctx, arrayOf(target.absolutePath), null, null)
            return newUri
        }
    }

    fun move(ctx: Context, file: ManagedFile, targetFolder: String): Uri {
        val cleanFolder = Files.safeName(targetFolder)
        val targetRel = "Download/PhoneDrop/$cleanFolder/"
        if (file.relativePath.equals(targetRel, ignoreCase = true)) return file.uri

        if (Build.VERSION.SDK_INT >= 29 && file.filePath == null) {
            val cr = ctx.contentResolver
            val existing = queryNamesInRel(ctx, targetRel)
            val finalName = FileCatalog.uniqueName(file.name, existing)
            // 优先尝试直接 update RELATIVE_PATH
            try {
                val cv = ContentValues().apply {
                    put(MediaStore.MediaColumns.RELATIVE_PATH, targetRel)
                    if (finalName != file.name) put(MediaStore.MediaColumns.DISPLAY_NAME, finalName)
                }
                val count = cr.update(file.uri, cv, null, null)
                if (count > 0) return file.uri
            } catch (_: IllegalArgumentException) {
            } catch (_: UnsupportedOperationException) {
            } catch (e: SecurityException) {
                throw IOException("系统限制了该文件的移动权限", e)
            }

            // 降级：流式复制到目标文件夹后删除原文件
            val newCv = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, finalName)
                put(MediaStore.MediaColumns.MIME_TYPE, file.mimeType)
                put(MediaStore.MediaColumns.RELATIVE_PATH, targetRel)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val newUri = cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, newCv)
                ?: throw IOException("无法创建目标文件")
            try {
                val ins = cr.openInputStream(file.uri) ?: throw IOException("无法读取源文件")
                val os = cr.openOutputStream(newUri) ?: throw IOException("无法写入目标文件")
                ins.use { i -> os.use { o -> i.copyTo(o, 64 * 1024) } }
                cr.update(newUri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
                FileMetaStore.migrateUri(ctx, file.uri.toString(), newUri.toString())
                try { cr.delete(file.uri, null, null) } catch (_: Exception) { }
                return newUri
            } catch (e: Exception) {
                try { cr.delete(newUri, null, null) } catch (_: Exception) { }
                throw e
            }
        } else {
            val fp = file.filePath ?: throw IOException("无效文件路径")
            val oldFile = File(fp)
            val targetDir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                "PhoneDrop/$cleanFolder"
            )
            targetDir.mkdirs()
            val existing = (targetDir.list() ?: emptyArray()).toSet()
            val finalName = FileCatalog.uniqueName(file.name, existing)
            val targetFile = File(targetDir, finalName)
            if (!oldFile.renameTo(targetFile)) {
                oldFile.copyTo(targetFile, overwrite = false)
                oldFile.delete()
            }
            val newUri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", targetFile)
            FileMetaStore.migrateUri(ctx, file.uri.toString(), newUri.toString())
            android.media.MediaScannerConnection.scanFile(ctx, arrayOf(targetFile.absolutePath), null, null)
            return newUri
        }
    }

    private fun queryNamesInRel(ctx: Context, relPath: String): Set<String> {
        val set = HashSet<String>()
        if (Build.VERSION.SDK_INT < 29) return set
        try {
            ctx.contentResolver.query(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                arrayOf(MediaStore.MediaColumns.DISPLAY_NAME),
                "${MediaStore.MediaColumns.RELATIVE_PATH}=?",
                arrayOf(relPath),
                null
            )?.use { c ->
                val idx = c.getColumnIndex(MediaStore.MediaColumns.DISPLAY_NAME)
                while (c.moveToNext()) {
                    if (idx >= 0) c.getString(idx)?.let { set.add(it) }
                }
            }
        } catch (_: Exception) { }
        return set
    }

    fun openFile(ctx: Context, file: ManagedFile) {
        TransferBadgeStore.clear(file.uri.toString(), file.name, file.size)
        openUri(ctx, file.uri, file.name, file.mimeType)
    }

    fun openUri(ctx: Context, uri: Uri, name: String, mimeHint: String? = null) {
        FileMetaStore.markSeen(ctx, uri.toString())
        TransferBadgeStore.clear(uri.toString(), name, null)
        FileEvents.notifyChanged()
        val mime = mimeHint?.takeIf { it.isNotBlank() && it != "application/octet-stream" }
            ?: FileCatalog.mimeTypeOf(name)
        val ext = FileCatalog.extOf(name)
        when {
            ext == "pdf" || mime == "application/pdf" -> {
                ctx.startActivity(Intent(ctx, DocumentViewerActivity::class.java).apply {
                    putExtra(DocumentViewerActivity.EXTRA_URI, uri.toString())
                    putExtra(DocumentViewerActivity.EXTRA_NAME, name)
                    putExtra(DocumentViewerActivity.EXTRA_KIND, DocKind.PDF.name)
                })
            }
            FileCatalog.categoryOf(name) == "图片" -> {
                ctx.startActivity(Intent(ctx, DocumentViewerActivity::class.java).apply {
                    putExtra(DocumentViewerActivity.EXTRA_URI, uri.toString())
                    putExtra(DocumentViewerActivity.EXTRA_NAME, name)
                    putExtra(DocumentViewerActivity.EXTRA_KIND, DocKind.IMAGE.name)
                })
            }
            else -> openExternal(ctx, uri, mime)
        }
    }

    fun openExternal(ctx: Context, uri: Uri, mime: String) {
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mime)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            ctx.startActivity(Intent.createChooser(intent, "选择打开方式"))
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(ctx, "未找到可打开此文件的应用，请安装 WPS Office 等应用", Toast.LENGTH_LONG).show()
        } catch (e: Exception) {
            Toast.makeText(ctx, "无法打开文件：${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    fun shareFiles(ctx: Context, files: List<ManagedFile>) {
        if (files.isEmpty()) return
        val intent = if (files.size == 1) {
            val f = files[0]
            Intent(Intent.ACTION_SEND).apply {
                type = f.mimeType
                putExtra(Intent.EXTRA_STREAM, f.uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        } else {
            val uris = ArrayList<Uri>(files.map { it.uri })
            Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                type = "*/*"
                putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        }
        try {
            ctx.startActivity(Intent.createChooser(intent, "分享文件"))
        } catch (e: Exception) {
            Toast.makeText(ctx, "无法分享：${e.message}", Toast.LENGTH_SHORT).show()
        }
    }
}
