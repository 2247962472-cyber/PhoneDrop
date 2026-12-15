package com.phonedrop.app

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.util.LruCache
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.min
import kotlin.math.roundToInt

class PdfViewerActivity : AppCompatActivity() {
    companion object {
        const val EXTRA_URI = "uri"
        const val EXTRA_NAME = "name"
    }

    private var pfd: ParcelFileDescriptor? = null
    private var renderer: PdfRenderer? = null
    private val renderExec = Executors.newSingleThreadExecutor()
    private lateinit var cache: LruCache<Int, Bitmap>
    private lateinit var list: RecyclerView
    private lateinit var tvPage: TextView
    private var uriStr = ""
    private var pageCount = 0
    private var currentPage = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_pdf_viewer)
        UiInsets.configureSystemBars(this, lightBars = false)
        UiInsets.applyTopInsets(findViewById(R.id.topBar))
        UiInsets.applyBottomInsets(findViewById(R.id.zoomContainer))

        uriStr = intent.getStringExtra(EXTRA_URI) ?: ""
        val name = intent.getStringExtra(EXTRA_NAME) ?: "PDF 文档"
        if (uriStr.isEmpty()) {
            finish()
            return
        }
        val uri = Uri.parse(uriStr)

        findViewById<Button>(R.id.btnBack).setOnClickListener { finish() }
        findViewById<TextView>(R.id.tvTitle).text = name
        tvPage = findViewById(R.id.tvPage)
        list = findViewById(R.id.pdfList)

        findViewById<Button>(R.id.btnExternal).setOnClickListener {
            LocalFileRepo.openExternal(this, uri, "application/pdf")
        }

        val maxMemKb = (Runtime.getRuntime().maxMemory() / 1024L).toInt()
        val cacheKb = min(32 * 1024, maxMemKb / 6)
        cache = object : LruCache<Int, Bitmap>(cacheKb) {
            override fun sizeOf(key: Int, value: Bitmap): Int = value.byteCount / 1024
        }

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
            finish()
            return
        }

        if (pageCount <= 0) {
            Toast.makeText(this, "PDF 没有可显示页面", Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        val lm = LinearLayoutManager(this)
        list.layoutManager = lm
        list.adapter = PageAdapter()

        val savedPage = FileMetaStore.getPdfPage(this, uriStr).coerceIn(0, pageCount - 1)
        currentPage = savedPage
        updatePageLabel(savedPage)
        if (savedPage > 0) {
            list.scrollToPosition(savedPage)
        }

        list.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) {
                val first = lm.findFirstVisibleItemPosition()
                if (first >= 0 && first != currentPage) {
                    currentPage = first
                    updatePageLabel(first)
                }
            }
        })
    }

    private fun updatePageLabel(index: Int) {
        tvPage.text = "${index + 1} / $pageCount"
    }

    override fun onPause() {
        if (uriStr.isNotEmpty() && pageCount > 0) {
            FileMetaStore.savePdfPage(this, uriStr, currentPage)
        }
        super.onPause()
    }

    override fun onDestroy() {
        renderExec.shutdownNow()
        try { renderExec.awaitTermination(300, TimeUnit.MILLISECONDS) } catch (_: Exception) { }
        try { renderer?.close() } catch (_: Exception) { }
        try { pfd?.close() } catch (_: Exception) { }
        renderer = null
        pfd = null
        super.onDestroy()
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
                holder.iv.setImageBitmap(cached)
                return
            }
            holder.iv.setImageBitmap(null)
            holder.iv.minimumHeight = (resources.displayMetrics.widthPixels * 1.35f).roundToInt()

            renderExec.execute {
                if (isFinishing || isDestroyed) return@execute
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
                    if (!isFinishing && !isDestroyed && holder.boundPos == position) {
                        holder.iv.minimumHeight = 0
                        holder.iv.setImageBitmap(result)
                    }
                }
            }
        }
    }
}
