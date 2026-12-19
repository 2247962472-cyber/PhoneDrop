package com.phonedrop.app

import android.app.AlertDialog
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.util.LruCache
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

class DocumentViewerActivity : AppCompatActivity() {
    companion object {
        const val EXTRA_URI = "uri"
        const val EXTRA_NAME = "name"
        const val EXTRA_KIND = "kind"
    }

    private lateinit var tvTitle: TextView
    private lateinit var tvPage: TextView
    private lateinit var btnShare: Button
    private lateinit var btnExternal: Button
    private lateinit var tabScroll: HorizontalScrollView
    private lateinit var tabContainer: LinearLayout
    private lateinit var zoomContainer: ZoomLayout
    private lateinit var pdfList: RecyclerView
    private lateinit var ivZoom: ZoomImageView

    private var pfd: ParcelFileDescriptor? = null
    private var renderer: PdfRenderer? = null
    private var renderExec: ExecutorService = Executors.newSingleThreadExecutor()
    private val imgExec: ExecutorService = Executors.newSingleThreadExecutor()
    private lateinit var cache: LruCache<Int, Bitmap>
    private lateinit var lm: LinearLayoutManager

    private var renderedDocUri: String? = null
    private var pageCount = 0
    private var currentPage = 0
    private var currentOffset = 0
    private var isSwitchingDoc = false
    private var loadToken = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_document_viewer)
        UiInsets.configureSystemBars(this, lightBars = false)
        UiInsets.applyTopInsets(findViewById(R.id.topBar))
        UiInsets.applyBottomInsets(findViewById(R.id.contentHost))

        tvTitle = findViewById(R.id.tvTitle)
        tvPage = findViewById(R.id.tvPage)
        btnShare = findViewById(R.id.btnShare)
        btnExternal = findViewById(R.id.btnExternal)
        tabScroll = findViewById(R.id.tabScroll)
        tabContainer = findViewById(R.id.tabContainer)
        zoomContainer = findViewById(R.id.zoomContainer)
        pdfList = findViewById(R.id.pdfList)
        ivZoom = findViewById(R.id.ivZoom)

        val maxMemKb = (Runtime.getRuntime().maxMemory() / 1024L).toInt()
        val cacheKb = min(32 * 1024, maxMemKb / 6)
        cache = object : LruCache<Int, Bitmap>(cacheKb) {
            override fun sizeOf(key: Int, value: Bitmap): Int = value.byteCount / 1024
        }

        lm = LinearLayoutManager(this)
        pdfList.layoutManager = lm
        pdfList.adapter = PageAdapter()
        pdfList.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) {
                if (isSwitchingDoc || pageCount <= 0) return
                val first = lm.findFirstVisibleItemPosition()
                if (first < 0) return
                val offset = lm.findViewByPosition(first)?.top ?: 0
                currentOffset = offset
                val pageChanged = first != currentPage
                if (pageChanged) {
                    currentPage = first
                    updatePageLabel(first)
                }
                OpenDocsManager.activeDoc()?.let {
                    if (it.uriStr == renderedDocUri) {
                        it.pdfPage = first
                        it.pdfScrollOffset = offset
                        it.hasPdfPos = true
                    }
                }
            }
        })

        findViewById<Button>(R.id.btnBack).setOnClickListener { finish() }
        findViewById<Button>(R.id.btnAddDoc).setOnClickListener { showQuickOpenDialog() }

        handleIntent(intent)
        if (OpenDocsManager.activeDoc() == null) {
            finish()
            return
        }
        renderActiveDocument()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
        if (OpenDocsManager.activeDoc() == null) {
            finish()
            return
        }
        renderActiveDocument()
    }

    private fun handleIntent(intent: Intent?) {
        val uriStr = intent?.getStringExtra(EXTRA_URI) ?: return
        if (uriStr.isEmpty()) return
        val name = intent.getStringExtra(EXTRA_NAME) ?: "文档"
        val kindStr = intent.getStringExtra(EXTRA_KIND)
        val kind = if (kindStr == DocKind.IMAGE.name) DocKind.IMAGE else DocKind.PDF
        OpenDocsManager.openOrActivate(uriStr, name, kind)
    }

    private fun saveCurrentDocState() {
        val prevUri = renderedDocUri ?: return
        val prevDoc = OpenDocsManager.all().firstOrNull { it.uriStr == prevUri } ?: return
        if (prevDoc.kind == DocKind.PDF) {
            if (pageCount > 0) {
                val first = lm.findFirstVisibleItemPosition()
                if (first >= 0 && !isSwitchingDoc) {
                    currentPage = first
                    currentOffset = lm.findViewByPosition(first)?.top ?: 0
                }
                prevDoc.pdfPage = currentPage
                prevDoc.pdfScrollOffset = currentOffset
                prevDoc.hasPdfPos = true
                FileMetaStore.savePdfPage(this, prevUri, currentPage)
            }
            val (s, tx, ty) = zoomContainer.getZoomState()
            prevDoc.zoomScale = s
            prevDoc.zoomTransX = tx
            prevDoc.zoomTransY = ty
        } else {
            val (s, tx, ty) = ivZoom.getZoomState()
            prevDoc.imgScale = s
            prevDoc.imgTx = tx
            prevDoc.imgTy = ty
            prevDoc.hasImgZoom = true
        }
    }

    private fun closePdfResources() {
        renderExec.shutdownNow()
        try { renderExec.awaitTermination(200, TimeUnit.MILLISECONDS) } catch (_: Exception) { }
        renderExec = Executors.newSingleThreadExecutor()
        try { renderer?.close() } catch (_: Exception) { }
        try { pfd?.close() } catch (_: Exception) { }
        renderer = null
        pfd = null
        pageCount = 0
        currentPage = 0
        currentOffset = 0
        cache.evictAll()
    }

    private fun renderActiveDocument() {
        saveCurrentDocState()
        val doc = OpenDocsManager.activeDoc()
        if (doc == null) {
            finish()
            return
        }

        rebuildTabs()
        tvTitle.text = doc.name
        val uri = Uri.parse(doc.uriStr)

        btnExternal.setOnClickListener {
            val mime = if (doc.kind == DocKind.PDF) "application/pdf" else FileCatalog.mimeTypeOf(doc.name)
            LocalFileRepo.openExternal(this, uri, mime)
        }
        btnShare.setOnClickListener {
            val mime = if (doc.kind == DocKind.PDF) "application/pdf" else FileCatalog.mimeTypeOf(doc.name)
            val i = Intent(Intent.ACTION_SEND).apply {
                type = mime
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            try { startActivity(Intent.createChooser(i, "分享文件")) } catch (_: Exception) { }
        }

        if (renderedDocUri == doc.uriStr) return
        isSwitchingDoc = true
        pdfList.stopScroll()
        renderedDocUri = doc.uriStr
        loadToken++
        val token = loadToken

        closePdfResources()

        if (doc.kind == DocKind.PDF) {
            zoomContainer.visibility = View.VISIBLE
            ivZoom.visibility = View.GONE
            ivZoom.setImageBitmap(null)
            tvPage.visibility = View.VISIBLE
            btnShare.visibility = View.GONE
            loadPdf(doc, uri)
            val targetScale = doc.zoomScale
            val targetTx = doc.zoomTransX
            val targetTy = doc.zoomTransY
            zoomContainer.setZoomState(targetScale, targetTx, targetTy)
            zoomContainer.post {
                if (!isFinishing && !isDestroyed && renderedDocUri == doc.uriStr) {
                    zoomContainer.setZoomState(targetScale, targetTx, targetTy)
                }
            }
        } else {
            zoomContainer.resetZoom()
            zoomContainer.visibility = View.GONE
            ivZoom.visibility = View.VISIBLE
            ivZoom.setImageBitmap(null)
            tvPage.visibility = View.GONE
            btnShare.visibility = View.VISIBLE
            pdfList.adapter?.notifyDataSetChanged()
            isSwitchingDoc = false
            val restoreZoom = if (doc.hasImgZoom) Triple(doc.imgScale, doc.imgTx, doc.imgTy) else null
            imgExec.execute {
                val bmp = decodeBitmap(uri)
                runOnUiThread {
                    if (isFinishing || isDestroyed || token != loadToken) return@runOnUiThread
                    if (bmp != null) {
                        if (restoreZoom != null) {
                            ivZoom.setZoomState(restoreZoom.first, restoreZoom.second, restoreZoom.third)
                        }
                        ivZoom.setImageBitmap(bmp)
                    } else {
                        Toast.makeText(this, "无法解码图片：${doc.name}", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
    }

    private fun loadPdf(doc: OpenDoc, uri: Uri) {
        try {
            val fd = contentResolver.openFileDescriptor(uri, "r")
                ?: throw IllegalStateException("无法打开文件")
            pfd = fd
            val r = PdfRenderer(fd)
            renderer = r
            pageCount = r.pageCount
        } catch (e: Exception) {
            Toast.makeText(this, "无法读取 PDF：${e.message}", Toast.LENGTH_LONG).show()
            LocalFileRepo.openExternal(this, uri, "application/pdf")
            val idx = OpenDocsManager.activeIdx()
            renderedDocUri = null
            isSwitchingDoc = false
            if (idx >= 0) OpenDocsManager.close(idx)
            if (OpenDocsManager.activeDoc() == null) finish() else renderActiveDocument()
            return
        }

        if (pageCount <= 0) {
            Toast.makeText(this, "PDF 没有可显示页面", Toast.LENGTH_SHORT).show()
            val idx = OpenDocsManager.activeIdx()
            renderedDocUri = null
            isSwitchingDoc = false
            if (idx >= 0) OpenDocsManager.close(idx)
            if (OpenDocsManager.activeDoc() == null) finish() else renderActiveDocument()
            return
        }

        val savedPage = (if (doc.hasPdfPos) doc.pdfPage else FileMetaStore.getPdfPage(this, doc.uriStr))
            .coerceIn(0, pageCount - 1)
        val savedOffset = if (doc.hasPdfPos && savedPage == doc.pdfPage) doc.pdfScrollOffset else 0
        currentPage = savedPage
        currentOffset = savedOffset
        doc.pdfPage = savedPage
        doc.pdfScrollOffset = savedOffset
        doc.hasPdfPos = true
        updatePageLabel(savedPage)

        pdfList.stopScroll()
        pdfList.adapter?.notifyDataSetChanged()
        lm.scrollToPositionWithOffset(savedPage, savedOffset)
        pdfList.post {
            if (!isFinishing && !isDestroyed && renderedDocUri == doc.uriStr) {
                pdfList.stopScroll()
                lm.scrollToPositionWithOffset(savedPage, savedOffset)
                isSwitchingDoc = false
            }
        }
    }

    private fun rebuildTabs() {
        tabContainer.removeAllViews()
        val docs = OpenDocsManager.all()
        val activeIdx = OpenDocsManager.activeIdx()
        var activeTabView: View? = null

        val inflater = LayoutInflater.from(this)
        docs.forEachIndexed { index, doc ->
            val tabView = inflater.inflate(R.layout.item_doc_tab, tabContainer, false)
            val isActive = index == activeIdx
            tabView.setBackgroundResource(
                if (isActive) R.drawable.bg_doc_tab_active else R.drawable.bg_doc_tab_inactive
            )
            val tvKind = tabView.findViewById<TextView>(R.id.tvTabKind)
            val tvName = tabView.findViewById<TextView>(R.id.tvTabName)
            val btnClose = tabView.findViewById<TextView>(R.id.btnTabClose)

            if (doc.kind == DocKind.PDF) {
                tvKind.text = "PDF"
                tvKind.setTextColor(Color.parseColor("#FF8A65"))
            } else {
                tvKind.text = "图"
                tvKind.setTextColor(Color.parseColor("#4FC3F7"))
            }
            tvName.text = doc.name
            tvName.setTextColor(Color.parseColor(if (isActive) "#FFFFFF" else "#BDBDBD"))

            tabView.setOnClickListener {
                if (index != OpenDocsManager.activeIdx()) {
                    OpenDocsManager.select(index)
                    renderActiveDocument()
                }
            }

            btnClose.setOnClickListener {
                if (index == OpenDocsManager.activeIdx()) {
                    saveCurrentDocState()
                    renderedDocUri = null
                }
                val next = OpenDocsManager.close(index)
                if (next == null) {
                    finish()
                } else {
                    renderActiveDocument()
                }
            }

            tabContainer.addView(tabView)
            if (isActive) activeTabView = tabView
        }

        activeTabView?.let { target ->
            tabScroll.post {
                val x = (target.left - tabScroll.width / 2 + target.width / 2).coerceAtLeast(0)
                tabScroll.smoothScrollTo(x, 0)
            }
        }
    }

    private fun showQuickOpenDialog() {
        Toast.makeText(this, "正在加载本地文档列表…", Toast.LENGTH_SHORT).show()
        Thread {
            val all = LocalFileRepo.listFiles(this)
            val viewable = all.filter { f ->
                val ext = FileCatalog.extOf(f.name)
                ext == "pdf" || f.mimeType == "application/pdf" || FileCatalog.categoryOf(f.name) == "图片"
            }.sortedByDescending { it.dateModifiedMs }

            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (viewable.isEmpty()) {
                    Toast.makeText(this, "暂无可在应用内打开的 PDF 或图片文件", Toast.LENGTH_SHORT).show()
                    return@runOnUiThread
                }
                val openUris = OpenDocsManager.all().map { it.uriStr }.toSet()
                val labels = viewable.map { f ->
                    val tag = if (openUris.contains(f.uri.toString())) "[已打开] " else ""
                    val folder = f.folder.takeIf { it.isNotBlank() } ?: f.category
                    val sz = android.text.format.Formatter.formatShortFileSize(this, f.size)
                    "$tag${f.name}\n$folder · $sz"
                }.toTypedArray()

                AlertDialog.Builder(this)
                    .setTitle("打开或切换文档")
                    .setItems(labels) { _, which ->
                        val picked = viewable[which]
                        val ext = FileCatalog.extOf(picked.name)
                        val kind = if (ext == "pdf" || picked.mimeType == "application/pdf") DocKind.PDF else DocKind.IMAGE
                        FileMetaStore.markSeen(this, picked.uri.toString())
                        TransferBadgeStore.clear(picked.uri.toString(), picked.name, picked.size)
                        FileEvents.notifyChanged()
                        OpenDocsManager.openOrActivate(picked.uri.toString(), picked.name, kind)
                        renderActiveDocument()
                    }
                    .setNegativeButton("取消", null)
                    .show()
            }
        }.start()
    }

    private fun updatePageLabel(index: Int) {
        tvPage.text = "${index + 1} / $pageCount"
    }

    override fun onPause() {
        saveCurrentDocState()
        super.onPause()
    }

    override fun onDestroy() {
        renderExec.shutdownNow()
        imgExec.shutdownNow()
        try { renderExec.awaitTermination(300, TimeUnit.MILLISECONDS) } catch (_: Exception) { }
        try { renderer?.close() } catch (_: Exception) { }
        try { pfd?.close() } catch (_: Exception) { }
        renderer = null
        pfd = null
        super.onDestroy()
    }

    private fun decodeBitmap(uri: Uri): Bitmap? = try {
        if (Build.VERSION.SDK_INT >= 28) {
            val src = ImageDecoder.createSource(contentResolver, uri)
            ImageDecoder.decodeBitmap(src) { decoder, info, _ ->
                val maxDim = max(info.size.width, info.size.height)
                if (maxDim > 2048) {
                    val ratio = 2048f / maxDim
                    decoder.setTargetSize(
                        (info.size.width * ratio).toInt().coerceAtLeast(1),
                        (info.size.height * ratio).toInt().coerceAtLeast(1)
                    )
                }
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }
        } else {
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
            var sample = 1
            while (opts.outWidth / sample > 2048 || opts.outHeight / sample > 2048) sample *= 2
            val decOpts = BitmapFactory.Options().apply { inSampleSize = sample }
            contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, decOpts) }
        }
    } catch (_: Exception) {
        null
    }

    private inner class PageAdapter : RecyclerView.Adapter<PageAdapter.VH>() {
        inner class VH(v: View) : RecyclerView.ViewHolder(v) {
            val iv: ImageView = v.findViewById(R.id.ivPage)
            val num: TextView = v.findViewById(R.id.tvPageNum)
            var boundPos = -1
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
            VH(LayoutInflater.from(parent.context).inflate(R.layout.item_pdf_page, parent, false))

        override fun getItemCount(): Int = pageCount

        override fun onBindViewHolder(holder: VH, position: Int) {
            holder.boundPos = position
            holder.num.text = "${position + 1}"
            val cached = cache.get(position)
            if (cached != null && !cached.isRecycled) {
                holder.iv.minimumHeight = 0
                holder.iv.setImageBitmap(cached)
                return
            }
            holder.iv.setImageBitmap(null)
            holder.iv.minimumHeight = (resources.displayMetrics.widthPixels * 1.35f).roundToInt()

            val expectedUri = renderedDocUri
            renderExec.execute {
                if (isFinishing || isDestroyed || renderedDocUri != expectedUri) return@execute
                val r = renderer ?: return@execute
                var bmp: Bitmap? = cache.get(position)
                if (bmp == null || bmp.isRecycled) {
                    var page: PdfRenderer.Page? = null
                    try {
                        page = r.openPage(position)
                        val targetW = min(1600, (resources.displayMetrics.widthPixels - 32).coerceAtLeast(600))
                        val targetH = ((targetW.toFloat() / page.width) * page.height).roundToInt().coerceAtLeast(100)
                        val rendered = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)
                        Canvas(rendered).drawColor(Color.WHITE)
                        page.render(rendered, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        cache.put(position, rendered)
                        bmp = rendered
                    } catch (_: Exception) {
                    } finally {
                        try { page?.close() } catch (_: Exception) { }
                    }
                }
                val result = bmp ?: return@execute
                runOnUiThread {
                    if (!isFinishing && !isDestroyed && renderedDocUri == expectedUri && holder.boundPos == position) {
                        holder.iv.minimumHeight = 0
                        holder.iv.setImageBitmap(result)
                    }
                }
            }
        }
    }
}
