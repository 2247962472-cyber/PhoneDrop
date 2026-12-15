package com.phonedrop.app

import android.Manifest
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.DocumentsContract
import android.text.format.DateFormat
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.bottomnavigation.BottomNavigationView
import java.util.Date

class MainActivity : AppCompatActivity() {
    private lateinit var tabTransfer: View
    private lateinit var tabFiles: View
    private lateinit var bottomNav: BottomNavigationView
    private lateinit var tvStatus: TextView
    private lateinit var tvDetail: TextView
    private lateinit var tvEmpty: TextView
    private lateinit var barOpenDocs: View
    private lateinit var tvOpenDocsInfo: TextView
    private lateinit var filesCtrl: FilesTabController

    private val adapter = HistAdapter()
    private val refreshTransfer: () -> Unit = { render() }
    private val refreshFiles: () -> Unit = { filesCtrl.reload() }
    private var notifDenied = false
    private var askedNotif = false

    private val pickVisualMedia = registerForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia(100)
    ) { uris ->
        if (uris.isNullOrEmpty()) return@registerForActivityResult
        for (u in uris) try {
            contentResolver.takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (_: Exception) { }
        SyncService.upload(this, uris)
        Toast.makeText(this, "已开始上传 ${uris.size} 个媒体文件", Toast.LENGTH_SHORT).show()
    }

    private val pickFiles = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNullOrEmpty()) return@registerForActivityResult
        for (u in uris) try {
            contentResolver.takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (_: Exception) { }
        SyncService.upload(this, uris)
        Toast.makeText(this, "已开始上传 ${uris.size} 个文件", Toast.LENGTH_SHORT).show()
    }

    private val pickFolder = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { treeUri ->
        if (treeUri == null) return@registerForActivityResult
        try {
            contentResolver.takePersistableUriPermission(treeUri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (_: Exception) { }
        Toast.makeText(this, "正在扫描文件夹…", Toast.LENGTH_SHORT).show()
        Thread {
            val collected = collectTreeFiles(treeUri)
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (collected.isEmpty()) {
                    Toast.makeText(this, "该文件夹内没有可上传的文件", Toast.LENGTH_SHORT).show()
                } else {
                    SyncService.upload(this, collected.map { it.first }, collected.map { it.second })
                    Toast.makeText(this, "已添加 ${collected.size} 个文件到上传队列", Toast.LENGTH_SHORT).show()
                }
            }
        }.start()
    }

    private val notifPerm = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        notifDenied = !granted
        render()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        History.init(this)

        if (Store.load(this) == null) {
            startActivity(Intent(this, PairActivity::class.java))
            finish()
            return
        }

        setContentView(R.layout.activity_main)
        UiInsets.configureSystemBars(this, lightBars = true)
        UiInsets.applyTopInsets(findViewById(R.id.tabContainer))

        tabTransfer = findViewById(R.id.tabTransfer)
        tabFiles = findViewById(R.id.tabFiles)
        bottomNav = findViewById(R.id.bottomNav)

        tvStatus = findViewById(R.id.tvStatus)
        tvDetail = findViewById(R.id.tvDetail)
        tvEmpty = findViewById(R.id.tvEmpty)

        findViewById<RecyclerView>(R.id.list).apply {
            layoutManager = LinearLayoutManager(this@MainActivity)
            adapter = this@MainActivity.adapter
        }

        findViewById<Button>(R.id.btnSend).setOnClickListener {
            if (Store.load(this) == null) {
                startActivity(Intent(this, PairActivity::class.java))
                return@setOnClickListener
            }
            showSendChooser()
        }
        findViewById<Button>(R.id.btnSendText).setOnClickListener {
            if (Store.load(this) == null) {
                startActivity(Intent(this, PairActivity::class.java))
                return@setOnClickListener
            }
            showSendTextDialog()
        }
        findViewById<Button>(R.id.btnReconnect).setOnClickListener {
            if (Store.load(this) == null) {
                startActivity(Intent(this, PairActivity::class.java))
                return@setOnClickListener
            }
            tvStatus.text = "○ 正在重新连接…"
            SyncService.reconnect(this)
        }
        findViewById<Button>(R.id.btnRepair).setOnClickListener {
            startActivity(Intent(this, PairActivity::class.java).putExtra("repair", true))
        }

        adapter.onRetry = { item ->
            if (item.isText && !item.text.isNullOrEmpty()) {
                val txt = item.text!!
                History.remove(item.id)
                SyncService.sendText(this, txt)
            } else {
                val u = item.uri
                if (u != null) {
                    History.remove(item.id)
                    SyncService.upload(this, listOf(Uri.parse(u)))
                }
            }
        }
        adapter.onItemClick = { item ->
            when {
                item.isText && !item.text.isNullOrEmpty() -> showTextDetailDialog(item.text!!)
                !item.isText && item.status == "done" -> openHistoryFileItem(item)
            }
        }

        filesCtrl = FilesTabController(this, tabFiles)
        barOpenDocs = findViewById(R.id.barOpenDocs)
        tvOpenDocsInfo = findViewById(R.id.tvOpenDocsInfo)
        val openDocsAction = View.OnClickListener {
            if (OpenDocsManager.count() > 0) {
                startActivity(Intent(this, DocumentViewerActivity::class.java))
            }
        }
        barOpenDocs.setOnClickListener(openDocsAction)
        findViewById<View>(R.id.btnResumeDocs).setOnClickListener(openDocsAction)
        findViewById<View>(R.id.btnCloseAllDocs).setOnClickListener {
            OpenDocsManager.closeAll()
            updateOpenDocsBar()
        }

        bottomNav.setOnItemSelectedListener { item ->
            when (item.itemId) {
                R.id.nav_transfer -> {
                    tabTransfer.visibility = View.VISIBLE
                    tabFiles.visibility = View.GONE
                    true
                }
                R.id.nav_files -> {
                    tabTransfer.visibility = View.GONE
                    tabFiles.visibility = View.VISIBLE
                    filesCtrl.reload()
                    true
                }
                else -> false
            }
        }
    }

    private fun showSendChooser() {
        val view = layoutInflater.inflate(R.layout.dialog_send_chooser, null)
        val dialog = AlertDialog.Builder(this)
            .setTitle("选择发送方式")
            .setView(view)
            .setNegativeButton("取消", null)
            .create()

        view.findViewById<View>(R.id.optPickMedia).setOnClickListener {
            dialog.dismiss()
            pickVisualMedia.launch(
                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)
            )
        }
        view.findViewById<View>(R.id.optPickFiles).setOnClickListener {
            dialog.dismiss()
            Toast.makeText(this, "提示：长按任意文件即可勾选多选，选好后点「选择」", Toast.LENGTH_LONG).show()
            pickFiles.launch(arrayOf("*/*"))
        }
        view.findViewById<View>(R.id.optPickFolder).setOnClickListener {
            dialog.dismiss()
            pickFolder.launch(null)
        }
        dialog.show()
    }

    private fun showSendTextDialog() {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 24, 48, 8)
        }
        val et = EditText(this).apply {
            hint = "输入要发给电脑的文本或链接…"
            minLines = 4
            maxLines = 8
            gravity = Gravity.TOP or Gravity.START
            inputType = android.text.InputType.TYPE_CLASS_TEXT or
                android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
        }
        val btnPaste = Button(this, null, android.R.attr.borderlessButtonStyle).apply {
            text = "粘贴剪贴板"
            setOnClickListener {
                val cm = getSystemService(ClipboardManager::class.java)
                val clip = cm?.primaryClip
                val pasted = if (clip != null && clip.itemCount > 0) clip.getItemAt(0).coerceToText(this@MainActivity)?.toString() else null
                if (!pasted.isNullOrEmpty()) {
                    et.setText(pasted)
                    et.setSelection(pasted.length)
                } else {
                    Toast.makeText(this@MainActivity, "剪贴板为空", Toast.LENGTH_SHORT).show()
                }
            }
        }
        container.addView(et)
        container.addView(btnPaste)

        AlertDialog.Builder(this)
            .setTitle("发送文本到电脑")
            .setView(container)
            .setPositiveButton("发送") { _, _ ->
                val txt = et.text.toString()
                if (txt.isBlank()) {
                    Toast.makeText(this, "内容不能为空", Toast.LENGTH_SHORT).show()
                } else {
                    SyncService.sendText(this, txt)
                    Toast.makeText(this, "正在发送文本…", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showTextDetailDialog(fullText: String) {
        val sv = ScrollView(this).apply { setPadding(48, 28, 48, 12) }
        val tv = TextView(this).apply {
            text = fullText
            textSize = 15f
            setTextIsSelectable(true)
        }
        sv.addView(tv)

        val b = AlertDialog.Builder(this)
            .setTitle("文本内容")
            .setView(sv)
            .setPositiveButton("复制全部") { _, _ ->
                val cm = getSystemService(ClipboardManager::class.java)
                cm?.setPrimaryClip(ClipData.newPlainText("PhoneDrop", fullText))
                Toast.makeText(this, "已复制到剪贴板", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("关闭", null)

        val urlMatch = Regex("https?://\\S+").find(fullText)
        if (urlMatch != null) {
            b.setNeutralButton("打开链接") { _, _ ->
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(urlMatch.value)))
                } catch (_: Exception) {
                    Toast.makeText(this, "无法打开链接", Toast.LENGTH_SHORT).show()
                }
            }
        }
        b.show()
    }

    private fun collectTreeFiles(treeUri: Uri): List<Pair<Uri, String>> {
        val out = ArrayList<Pair<Uri, String>>()
        val rootDocId = DocumentsContract.getTreeDocumentId(treeUri) ?: return out
        var rootName = ""
        try {
            val rootUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, rootDocId)
            contentResolver.query(
                rootUri,
                arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME),
                null, null, null
            )?.use { c ->
                if (c.moveToFirst()) rootName = Files.safeName(c.getString(0) ?: "")
            }
        } catch (_: Exception) { }

        fun walk(docId: String, relPrefix: String) {
            if (out.size >= 500) return
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, docId)
            val proj = arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE
            )
            try {
                contentResolver.query(childrenUri, proj, null, null, null)?.use { c ->
                    while (c.moveToNext() && out.size < 500) {
                        val cid = c.getString(0) ?: continue
                        val cname = Files.safeName(c.getString(1) ?: "file")
                        val mime = c.getString(2) ?: ""
                        if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                            val nextRel = if (relPrefix.isEmpty()) cname else "$relPrefix/$cname"
                            walk(cid, nextRel)
                        } else {
                            val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, cid)
                            out.add(docUri to relPrefix)
                        }
                    }
                }
            } catch (_: Exception) { }
        }

        walk(rootDocId, rootName)
        return out
    }

    private fun openHistoryFileItem(item: HistoryItem) {
        TransferBadgeStore.clear(item.uri, item.name, item.size, item.id)
        adapter.notifyDataSetChanged()
        FileEvents.notifyChanged()

        val u = item.uri
        if (!u.isNullOrEmpty()) {
            try {
                LocalFileRepo.openUri(this, Uri.parse(u), item.name)
                return
            } catch (_: Exception) { }
        }
        Thread {
            val found = LocalFileRepo.listFiles(this).firstOrNull { it.name == item.name }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (found != null) LocalFileRepo.openFile(this, found)
                else Toast.makeText(this, "文件可能已被移动或删除，请到「文件」页查看", Toast.LENGTH_SHORT).show()
            }
        }.start()
    }

    override fun onStart() {
        super.onStart()
        if (Store.load(this) == null) return

        try {
            SyncService.start(this)
        } catch (e: Exception) {
            Toast.makeText(this, "无法启动后台服务：${e.message}", Toast.LENGTH_LONG).show()
        }

        if (!askedNotif && Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            askedNotif = true
            notifPerm.launch(Manifest.permission.POST_NOTIFICATIONS)
        }

        History.addListener(refreshTransfer)
        Conn.addListener(refreshTransfer)
        FileEvents.addListener(refreshFiles)
        render()
        filesCtrl.reload()
        updateOpenDocsBar()
    }

    override fun onResume() {
        super.onResume()
        if (::barOpenDocs.isInitialized) updateOpenDocsBar()
        adapter.notifyDataSetChanged()
    }

    private fun updateOpenDocsBar() {
        val count = OpenDocsManager.count()
        val active = OpenDocsManager.activeDoc()
        if (count > 0 && active != null) {
            barOpenDocs.visibility = View.VISIBLE
            tvOpenDocsInfo.text = "已打开 ${count} 个文档 · ${active.name}"
        } else {
            barOpenDocs.visibility = View.GONE
        }
    }

    override fun onStop() {
        History.removeListener(refreshTransfer)
        Conn.removeListener(refreshTransfer)
        FileEvents.removeListener(refreshFiles)
        super.onStop()
    }

    override fun onDestroy() {
        if (isFinishing && !isChangingConfigurations) {
            TransferBadgeStore.clearAll()
        }
        if (::filesCtrl.isInitialized) filesCtrl.shutdown()
        super.onDestroy()
    }

    private fun render() {
        val p = Store.load(this)
        if (p == null) {
            tvStatus.text = "未配对"
            tvDetail.text = "请先配对电脑"
        } else if (Conn.connected) {
            tvStatus.text = "● 已连接：${Conn.pcName ?: p.name}"
            tvDetail.text = "使用 IP：${Conn.ip}:${p.port}" +
                if (notifDenied) "\n（未授予通知权限，后台状态通知不可见，但服务仍会运行）" else ""
        } else {
            tvStatus.text = "○ 未连接：${p.name}"
            tvDetail.text = Conn.message.ifEmpty { "正在连接…" } +
                if (notifDenied) "\n（未授予通知权限）" else ""
        }
        val list = History.snapshot()
        adapter.submit(list)
        tvEmpty.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
    }

    class HistAdapter : RecyclerView.Adapter<HistAdapter.VH>() {
        private var data: List<HistoryItem> = emptyList()
        var onRetry: ((HistoryItem) -> Unit)? = null
        var onItemClick: ((HistoryItem) -> Unit)? = null

        fun submit(l: List<HistoryItem>) { data = l; notifyDataSetChanged() }

        class VH(v: View) : RecyclerView.ViewHolder(v) {
            val name: TextView = v.findViewById(R.id.tvName)
            val info: TextView = v.findViewById(R.id.tvInfo)
            val badge: TextView = v.findViewById(R.id.tvTransferBadge)
            val bar: ProgressBar = v.findViewById(R.id.bar)
            val retry: Button = v.findViewById(R.id.btnRetry)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            VH(LayoutInflater.from(parent.context).inflate(R.layout.item_history, parent, false))

        override fun getItemCount() = data.size

        override fun onBindViewHolder(h: VH, position: Int) {
            val it = data[position]
            h.name.text = (if (it.up) "↑ " else "↓ ") + it.name
            val st = when (it.status) {
                "done" -> "完成"
                "failed" -> "失败" + (it.error?.let { e -> "：$e" } ?: "")
                else -> "进行中 ${it.progress}%"
            }
            val t = DateFormat.format("MM-dd HH:mm", Date(it.time))
            val sizeDesc = if (it.isText) "${it.text?.length ?: 0} 字" else Files.formatSize(it.size)
            h.info.text = "${if (it.up) "手机→电脑" else "电脑→手机"} · $sizeDesc · $t · $st"
            h.bar.visibility = if (it.status == "running") View.VISIBLE else View.GONE
            h.bar.progress = it.progress
            val transferBadge = if (!it.isText && it.status == "done") TransferBadgeStore.getByHistoryId(it.id) else null
            if (transferBadge != null) {
                h.badge.visibility = View.VISIBLE
                val (label, bgColor) = when (transferBadge) {
                    TransferBadge.RECEIVED -> "新收" to android.graphics.Color.parseColor("#2E7D32")
                    TransferBadge.SENT -> "新送" to android.graphics.Color.parseColor("#1565C0")
                }
                h.badge.text = label
                h.badge.background = android.graphics.drawable.GradientDrawable().apply {
                    cornerRadius = 12f
                    setColor(bgColor)
                }
            } else {
                h.badge.visibility = View.GONE
            }
            val canRetry = it.status == "failed" && it.up && (it.uri != null || (it.isText && !it.text.isNullOrEmpty()))
            h.retry.visibility = if (canRetry) View.VISIBLE else View.GONE
            h.retry.setOnClickListener { _ -> onRetry?.invoke(it) }
            h.itemView.setOnClickListener { _ -> onItemClick?.invoke(it) }
        }
    }
}
