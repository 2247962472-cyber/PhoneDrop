package com.phonedrop.app

import android.app.AlertDialog
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.text.format.DateFormat
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import java.util.Date
import java.util.concurrent.Executors

class FilesTabController(
    private val activity: AppCompatActivity,
    private val rootView: View
) {
    enum class SortMode(val label: String) {
        TIME_DESC("时间↓"),
        NAME_ASC("名称"),
        SIZE_DESC("大小↓")
    }

    private val etSearch: EditText = rootView.findViewById(R.id.etSearch)
    private val btnSort: Button = rootView.findViewById(R.id.btnSort)
    private val btnNewFolder: Button = rootView.findViewById(R.id.btnNewFolder)
    private val barMultiSelect: LinearLayout = rootView.findViewById(R.id.barMultiSelect)
    private val tvSelectCount: TextView = rootView.findViewById(R.id.tvSelectCount)
    private val chipGroup: ChipGroup = rootView.findViewById(R.id.chipGroup)
    private val listFiles: RecyclerView = rootView.findViewById(R.id.listFiles)
    private val tvEmpty: TextView = rootView.findViewById(R.id.tvFilesEmpty)

    private val exec = Executors.newSingleThreadExecutor()
    private val adapter = FileAdapter()

    private var allFiles: List<ManagedFile> = emptyList()
    private var visibleFiles: List<ManagedFile> = emptyList()
    private var currentChip: String = "全部"
    private var sortMode: SortMode = SortMode.TIME_DESC
    private var multiSelectMode = false
    private val selectedUris = HashSet<String>()

    init {
        listFiles.layoutManager = LinearLayoutManager(activity)
        listFiles.adapter = adapter

        etSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) { applyFilter() }
        })

        btnSort.setOnClickListener {
            sortMode = when (sortMode) {
                SortMode.TIME_DESC -> SortMode.NAME_ASC
                SortMode.NAME_ASC -> SortMode.SIZE_DESC
                SortMode.SIZE_DESC -> SortMode.TIME_DESC
            }
            btnSort.text = sortMode.label
            applyFilter()
        }

        btnNewFolder.setOnClickListener { showManageFoldersDialog() }

        rootView.findViewById<Button>(R.id.btnCancelSelect).setOnClickListener { exitMultiSelect() }
        rootView.findViewById<Button>(R.id.btnSelectAll).setOnClickListener {
            if (selectedUris.size == visibleFiles.size) {
                selectedUris.clear()
            } else {
                selectedUris.clear()
                visibleFiles.forEach { selectedUris.add(it.uri.toString()) }
            }
            updateMultiBar()
            adapter.notifyDataSetChanged()
        }
        rootView.findViewById<Button>(R.id.btnBatchShare).setOnClickListener {
            val targets = selectedFiles()
            if (targets.isNotEmpty()) {
                LocalFileRepo.shareFiles(activity, targets)
                exitMultiSelect()
            }
        }
        rootView.findViewById<Button>(R.id.btnBatchSendPc).setOnClickListener {
            val targets = selectedFiles()
            if (targets.isNotEmpty()) {
                if (Store.load(activity) == null) {
                    Toast.makeText(activity, "请先配对电脑", Toast.LENGTH_SHORT).show()
                } else {
                    SyncService.upload(activity, targets.map { it.uri })
                    Toast.makeText(activity, "已开始发送 ${targets.size} 个文件到电脑", Toast.LENGTH_SHORT).show()
                }
                exitMultiSelect()
            }
        }
        rootView.findViewById<Button>(R.id.btnBatchMove).setOnClickListener {
            val targets = selectedFiles()
            if (targets.isNotEmpty()) showMoveDialog(targets)
        }
        rootView.findViewById<Button>(R.id.btnBatchDelete).setOnClickListener {
            val targets = selectedFiles()
            if (targets.isNotEmpty()) confirmDelete(targets)
        }
    }

    fun reload() {
        exec.execute {
            val loaded = LocalFileRepo.listFiles(activity)
            activity.runOnUiThread {
                if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                allFiles = loaded
                rebuildChips()
                applyFilter()
            }
        }
    }

    fun shutdown() {
        exec.shutdownNow()
    }

    private fun selectedFiles(): List<ManagedFile> =
        allFiles.filter { selectedUris.contains(it.uri.toString()) }

    private fun rebuildChips() {
        val discovered = allFiles
            .map { it.folder }
            .filter { it.isNotEmpty() && it != "全部" && it != "收藏" && it !in FileCatalog.DEFAULT_CATEGORIES }
        FileMetaStore.syncDiscoveredFolders(activity, discovered)

        val customFolders = FileMetaStore.getCustomFolders(activity)
        val customSet = customFolders.toHashSet()
        val chips = listOf("全部", "收藏") + customFolders + FileCatalog.DEFAULT_CATEGORIES
        if (currentChip !in chips) currentChip = "全部"

        chipGroup.setOnCheckedStateChangeListener(null)
        chipGroup.removeAllViews()
        var checkedId = View.NO_ID
        for (name in chips) {
            val chip = Chip(activity).apply {
                id = View.generateViewId()
                text = name
                isCheckable = true
                isClickable = true
                if (name in customSet) {
                    setOnLongClickListener {
                        showCustomFolderOptions(name)
                        true
                    }
                }
                if (name == currentChip) checkedId = id
            }
            chipGroup.addView(chip)
        }
        if (checkedId != View.NO_ID) {
            chipGroup.check(checkedId)
        }
        chipGroup.setOnCheckedStateChangeListener { group, checkedIds ->
            val cid = checkedIds.firstOrNull() ?: return@setOnCheckedStateChangeListener
            val c = group.findViewById<Chip>(cid) ?: return@setOnCheckedStateChangeListener
            currentChip = c.text.toString()
            applyFilter()
        }
    }

    private fun applyFilter() {
        val q = etSearch.text.toString().trim().lowercase()
        val filtered = allFiles.filter { f ->
            val matchChip = when (currentChip) {
                "全部" -> true
                "收藏" -> FileMetaStore.isFavorite(activity, f.uri.toString())
                in FileCatalog.DEFAULT_CATEGORIES -> f.category == currentChip || f.folder == currentChip
                else -> f.folder == currentChip
            }
            val matchSearch = q.isEmpty() || f.name.lowercase().contains(q)
            matchChip && matchSearch
        }

        visibleFiles = when (sortMode) {
            SortMode.TIME_DESC -> filtered.sortedByDescending { it.dateModifiedMs }
            SortMode.NAME_ASC -> filtered.sortedBy { it.name.lowercase() }
            SortMode.SIZE_DESC -> filtered.sortedByDescending { it.size }
        }
        adapter.notifyDataSetChanged()
        tvEmpty.visibility = if (visibleFiles.isEmpty()) View.VISIBLE else View.GONE
        tvEmpty.text = when {
            allFiles.isEmpty() -> "暂无接收文件\n电脑发送 PPT、PDF、图片等文件后，会自动分类保存在这里"
            q.isNotEmpty() -> "没有匹配「$q」的文件"
            else -> "「$currentChip」下暂无文件"
        }
    }

    private fun enterMultiSelect(first: ManagedFile) {
        multiSelectMode = true
        selectedUris.clear()
        selectedUris.add(first.uri.toString())
        barMultiSelect.visibility = View.VISIBLE
        updateMultiBar()
        adapter.notifyDataSetChanged()
    }

    private fun exitMultiSelect() {
        multiSelectMode = false
        selectedUris.clear()
        barMultiSelect.visibility = View.GONE
        adapter.notifyDataSetChanged()
    }

    private fun updateMultiBar() {
        tvSelectCount.text = "已选 ${selectedUris.size} 项"
    }

    private fun dp(v: Int): Int =
        (v * activity.resources.displayMetrics.density).toInt()

    private fun showManageFoldersDialog() {
        val scroll = ScrollView(activity)
        val listContainer = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(8))
        }
        scroll.addView(listContainer)

        lateinit var renderRows: () -> Unit
        renderRows = {
            listContainer.removeAllViews()
            val folders = FileMetaStore.getCustomFolders(activity)
            if (folders.isEmpty()) {
                val emptyTv = TextView(activity).apply {
                    text = "暂无自定义文件夹\n点击左下角「新建文件夹」即可创建"
                    gravity = Gravity.CENTER
                    setTextColor(Color.parseColor("#667085"))
                    setPadding(dp(8), dp(24), dp(8), dp(24))
                }
                listContainer.addView(emptyTv)
            } else {
                for ((idx, name) in folders.withIndex()) {
                    val count = allFiles.count { it.folder == name }
                    val row = LinearLayout(activity).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding(dp(4), dp(6), dp(4), dp(6))
                    }
                    val tvName = TextView(activity).apply {
                        text = if (count > 0) "$name ($count)" else name
                        textSize = 15f
                        setTextColor(Color.parseColor("#1A1A1A"))
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    }
                    fun makeActionBtn(label: String, enabled: Boolean, colorHex: String = "#1565C0", onClick: () -> Unit): Button {
                        return Button(activity, null, android.R.attr.borderlessButtonStyle).apply {
                            text = label
                            textSize = 13f
                            minWidth = 0
                            minimumWidth = 0
                            setPadding(dp(8), dp(4), dp(8), dp(4))
                            isEnabled = enabled
                            setTextColor(Color.parseColor(if (enabled) colorHex else "#BDBDBD"))
                            setOnClickListener { onClick() }
                        }
                    }

                    val btnUp = makeActionBtn("↑", idx > 0) {
                        if (FileMetaStore.moveCustomFolder(activity, name, -1)) {
                            rebuildChips()
                            renderRows()
                        }
                    }
                    val btnDown = makeActionBtn("↓", idx < folders.lastIndex) {
                        if (FileMetaStore.moveCustomFolder(activity, name, 1)) {
                            rebuildChips()
                            renderRows()
                        }
                    }
                    val btnRename = makeActionBtn("改名", true) {
                        showRenameFolderDialog(name) {
                            renderRows()
                        }
                    }
                    val btnDel = makeActionBtn("删", true, "#C62828") {
                        if (count > 0) {
                            Toast.makeText(activity, "「$name」中仍有 $count 个文件，请先移走或删除文件", Toast.LENGTH_SHORT).show()
                        } else {
                            FileMetaStore.removeCustomFolder(activity, name)
                            if (currentChip == name) currentChip = "全部"
                            rebuildChips()
                            applyFilter()
                            renderRows()
                        }
                    }

                    row.addView(tvName)
                    row.addView(btnUp)
                    row.addView(btnDown)
                    row.addView(btnRename)
                    row.addView(btnDel)
                    listContainer.addView(row)
                }
            }
        }
        renderRows()

        val dialog = AlertDialog.Builder(activity)
            .setTitle("文件夹管理")
            .setView(scroll)
            .setNeutralButton("新建文件夹", null)
            .setPositiveButton("完成", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                showNewFolderDialog {
                    renderRows()
                }
            }
        }
        dialog.show()
    }

    private fun showNewFolderDialog(onCreated: (() -> Unit)? = null) {
        val et = EditText(activity).apply {
            hint = "例如：高数课件、毕业设计"
            setSingleLine()
        }
        AlertDialog.Builder(activity)
            .setTitle("新建文件夹")
            .setView(et)
            .setPositiveButton("创建") { _, _ ->
                val raw = et.text.toString().trim()
                if (raw.isEmpty()) return@setPositiveButton
                val created = FileMetaStore.addCustomFolder(activity, raw)
                if (created.isEmpty()) return@setPositiveButton
                currentChip = created
                rebuildChips()
                applyFilter()
                onCreated?.invoke()
                Toast.makeText(activity, "已创建「$created」", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showRenameFolderDialog(oldName: String, onRenamed: (() -> Unit)? = null) {
        val et = EditText(activity).apply {
            setText(oldName)
            setSingleLine()
            setSelection(0, oldName.length)
        }
        AlertDialog.Builder(activity)
            .setTitle("重命名文件夹")
            .setView(et)
            .setPositiveButton("确定") { _, _ ->
                val raw = et.text.toString().trim()
                val cleanNew = Files.safeName(raw)
                if (cleanNew.isEmpty() || cleanNew == oldName) return@setPositiveButton
                if (cleanNew == "全部" || cleanNew == "收藏" || cleanNew in FileCatalog.DEFAULT_CATEGORIES) {
                    Toast.makeText(activity, "不能与系统分类「$cleanNew」重名", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                if (cleanNew in FileMetaStore.getCustomFolders(activity)) {
                    Toast.makeText(activity, "已存在名为「$cleanNew」的文件夹", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                val targets = allFiles.filter { it.folder == oldName }
                exec.execute {
                    var errMsg: String? = null
                    for (f in targets) {
                        try {
                            LocalFileRepo.move(activity, f, cleanNew)
                        } catch (e: Exception) {
                            errMsg = e.message
                        }
                    }
                    activity.runOnUiThread {
                        if (errMsg == null) {
                            FileMetaStore.renameCustomFolder(activity, oldName, cleanNew)
                            allFiles = allFiles.map { if (it.folder == oldName) it.copy(folder = cleanNew) else it }
                            if (currentChip == oldName) currentChip = cleanNew
                            Toast.makeText(activity, "已重命名为「$cleanNew」", Toast.LENGTH_SHORT).show()
                            reload()
                            onRenamed?.invoke()
                        } else {
                            Toast.makeText(activity, "部分文件迁移失败：$errMsg", Toast.LENGTH_LONG).show()
                            reload()
                            onRenamed?.invoke()
                        }
                    }
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showCustomFolderOptions(folderName: String) {
        val customFolders = FileMetaStore.getCustomFolders(activity)
        val idx = customFolders.indexOf(folderName)
        if (idx < 0) return

        val actions = ArrayList<Pair<String, () -> Unit>>()
        actions.add("重命名文件夹" to { showRenameFolderDialog(folderName) })
        if (idx > 0) {
            actions.add("置顶到最前" to {
                if (FileMetaStore.pinCustomFolder(activity, folderName)) {
                    rebuildChips()
                }
            })
            actions.add("向前移动" to {
                if (FileMetaStore.moveCustomFolder(activity, folderName, -1)) {
                    rebuildChips()
                }
            })
        }
        if (idx < customFolders.lastIndex) {
            actions.add("向后移动" to {
                if (FileMetaStore.moveCustomFolder(activity, folderName, 1)) {
                    rebuildChips()
                }
            })
        }
        val hasFiles = allFiles.any { it.folder == folderName }
        actions.add("移除文件夹标签" to {
            if (hasFiles) {
                Toast.makeText(activity, "「$folderName」中仍有文件，请先移走或删除文件", Toast.LENGTH_SHORT).show()
            } else {
                FileMetaStore.removeCustomFolder(activity, folderName)
                if (currentChip == folderName) currentChip = "全部"
                rebuildChips()
                applyFilter()
                Toast.makeText(activity, "已移除「$folderName」", Toast.LENGTH_SHORT).show()
            }
        })

        val labels = actions.map { it.first }.toTypedArray()
        AlertDialog.Builder(activity)
            .setTitle("文件夹「$folderName」")
            .setItems(labels) { _, which -> actions[which].second() }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showRenameDialog(file: ManagedFile) {
        val et = EditText(activity).apply {
            setText(file.name)
            setSingleLine()
            setSelection(0, file.name.lastIndexOf('.').takeIf { it > 0 } ?: file.name.length)
        }
        AlertDialog.Builder(activity)
            .setTitle("重命名")
            .setView(et)
            .setPositiveButton("确定") { _, _ ->
                val raw = et.text.toString().trim()
                if (raw.isEmpty()) return@setPositiveButton
                exec.execute {
                    try {
                        LocalFileRepo.rename(activity, file, raw)
                        activity.runOnUiThread {
                            Toast.makeText(activity, "已重命名", Toast.LENGTH_SHORT).show()
                            reload()
                        }
                    } catch (e: Exception) {
                        activity.runOnUiThread {
                            Toast.makeText(activity, "重命名失败：${e.message}", Toast.LENGTH_LONG).show()
                        }
                    }
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showMoveDialog(targets: List<ManagedFile>) {
        val folders = LinkedHashSet<String>().apply {
            addAll(FileMetaStore.getCustomFolders(activity))
            addAll(FileCatalog.DEFAULT_CATEGORIES)
            allFiles.forEach { if (it.folder.isNotEmpty()) add(it.folder) }
        }.toList()
        val arr = folders.toTypedArray()
        AlertDialog.Builder(activity)
            .setTitle("移动到文件夹")
            .setItems(arr) { _, which ->
                val dest = arr[which]
                exec.execute {
                    var ok = 0
                    var errMsg: String? = null
                    for (f in targets) {
                        try {
                            LocalFileRepo.move(activity, f, dest)
                            ok++
                        } catch (e: Exception) {
                            errMsg = e.message
                        }
                    }
                    activity.runOnUiThread {
                        if (multiSelectMode) exitMultiSelect()
                        if (ok > 0) Toast.makeText(activity, "已移动 $ok 个文件到「$dest」", Toast.LENGTH_SHORT).show()
                        if (errMsg != null) Toast.makeText(activity, "部分移动失败：$errMsg", Toast.LENGTH_LONG).show()
                        reload()
                    }
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun confirmDelete(targets: List<ManagedFile>) {
        val msg = if (targets.size == 1) "确定删除「${targets[0].name}」？" else "确定删除选中的 ${targets.size} 个文件？"
        AlertDialog.Builder(activity)
            .setTitle("删除文件")
            .setMessage(msg)
            .setPositiveButton("删除") { _, _ ->
                exec.execute {
                    var ok = 0
                    var errMsg: String? = null
                    for (f in targets) {
                        try {
                            if (LocalFileRepo.delete(activity, f)) ok++
                        } catch (e: Exception) {
                            errMsg = e.message
                        }
                    }
                    activity.runOnUiThread {
                        if (multiSelectMode) exitMultiSelect()
                        if (ok > 0) Toast.makeText(activity, "已删除 $ok 个文件", Toast.LENGTH_SHORT).show()
                        if (errMsg != null) Toast.makeText(activity, errMsg, Toast.LENGTH_LONG).show()
                        reload()
                    }
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showItemMenu(anchor: View, file: ManagedFile) {
        val pop = PopupMenu(activity, anchor)
        val m = pop.menu
        m.add(0, 1, 0, "打开")
        m.add(0, 2, 1, "用其他应用打开")
        val isFav = FileMetaStore.isFavorite(activity, file.uri.toString())
        m.add(0, 3, 2, if (isFav) "取消收藏" else "收藏")
        m.add(0, 4, 3, "重命名")
        m.add(0, 5, 4, "移动到…")
        m.add(0, 6, 5, "分享")
        m.add(0, 8, 6, "发到电脑")
        m.add(0, 7, 7, "删除")
        pop.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                1 -> {
                    LocalFileRepo.openFile(activity, file)
                    adapter.notifyDataSetChanged()
                }
                2 -> LocalFileRepo.openExternal(activity, file.uri, file.mimeType)
                3 -> {
                    FileMetaStore.toggleFavorite(activity, file.uri.toString())
                    applyFilter()
                }
                4 -> showRenameDialog(file)
                5 -> showMoveDialog(listOf(file))
                6 -> LocalFileRepo.shareFiles(activity, listOf(file))
                7 -> confirmDelete(listOf(file))
                8 -> {
                    if (Store.load(activity) == null) {
                        Toast.makeText(activity, "请先配对电脑", Toast.LENGTH_SHORT).show()
                    } else {
                        SyncService.upload(activity, listOf(file.uri))
                        Toast.makeText(activity, "已开始发送到电脑", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            true
        }
        pop.show()
    }

    private fun badgeInfo(cat: String): Pair<String, Int> = when (cat) {
        "PPT" -> "PPT" to Color.parseColor("#D84315")
        "PDF" -> "PDF" to Color.parseColor("#C62828")
        "Word" -> "DOC" to Color.parseColor("#1565C0")
        "Excel" -> "XLS" to Color.parseColor("#2E7D32")
        "图片" -> "IMG" to Color.parseColor("#00838F")
        "视频" -> "VID" to Color.parseColor("#6A1B9A")
        "音频" -> "AUD" to Color.parseColor("#EF6C00")
        "压缩包" -> "ZIP" to Color.parseColor("#5D4037")
        else -> "FILE" to Color.parseColor("#546E7A")
    }

    private inner class FileAdapter : RecyclerView.Adapter<FileAdapter.VH>() {
        inner class VH(v: View) : RecyclerView.ViewHolder(v) {
            val cb: CheckBox = v.findViewById(R.id.cbSelect)
            val badge: TextView = v.findViewById(R.id.tvBadge)
            val name: TextView = v.findViewById(R.id.tvFileName)
            val tvNew: TextView = v.findViewById(R.id.tvNew)
            val star: TextView = v.findViewById(R.id.tvStar)
            val meta: TextView = v.findViewById(R.id.tvFileMeta)
            val more: Button = v.findViewById(R.id.btnMore)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
            VH(LayoutInflater.from(parent.context).inflate(R.layout.item_file, parent, false))

        override fun getItemCount(): Int = visibleFiles.size

        override fun onBindViewHolder(h: VH, position: Int) {
            val f = visibleFiles[position]
            val uriStr = f.uri.toString()

            val (bText, bColor) = badgeInfo(f.category)
            h.badge.text = bText
            h.badge.background = GradientDrawable().apply {
                cornerRadius = 12f
                setColor(bColor)
            }

            h.name.text = f.name
            val transferBadge = TransferBadgeStore.get(uriStr, f.name, f.size)
            if (transferBadge != null) {
                h.tvNew.visibility = View.VISIBLE
                val (label, bgColor) = when (transferBadge) {
                    TransferBadge.RECEIVED -> "新收" to Color.parseColor("#2E7D32")
                    TransferBadge.SENT -> "新送" to Color.parseColor("#1565C0")
                }
                h.tvNew.text = label
                h.tvNew.background = GradientDrawable().apply {
                    cornerRadius = 12f
                    setColor(bgColor)
                }
            } else {
                h.tvNew.visibility = View.GONE
            }
            h.star.visibility = if (FileMetaStore.isFavorite(activity, uriStr)) View.VISIBLE else View.GONE

            val loc = f.folder.ifEmpty { f.category }
            val dateStr = DateFormat.format("MM-dd HH:mm", Date(f.dateModifiedMs))
            h.meta.text = "$loc · ${Files.formatSize(f.size)} · $dateStr"

            h.cb.visibility = if (multiSelectMode) View.VISIBLE else View.GONE
            h.cb.isChecked = selectedUris.contains(uriStr)
            h.more.visibility = if (multiSelectMode) View.GONE else View.VISIBLE

            h.more.setOnClickListener { showItemMenu(it, f) }
            h.itemView.setOnClickListener {
                if (multiSelectMode) {
                    if (!selectedUris.add(uriStr)) selectedUris.remove(uriStr)
                    updateMultiBar()
                    notifyItemChanged(position)
                } else {
                    LocalFileRepo.openFile(activity, f)
                    notifyItemChanged(position)
                }
            }
            h.itemView.setOnLongClickListener {
                if (!multiSelectMode) {
                    enterMultiSelect(f)
                }
                true
            }
        }
    }
}
