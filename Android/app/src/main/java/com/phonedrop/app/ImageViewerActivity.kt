package com.phonedrop.app

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.PointF
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.AppCompatImageView
import kotlin.math.max
import kotlin.math.min

class ZoomImageView @JvmOverloads constructor(
    ctx: Context,
    attrs: AttributeSet? = null
) : AppCompatImageView(ctx, attrs) {

    private val matrixValues = Matrix()
    private var curScale = 1f
    private var baseScale = 1f
    private val lastPoint = PointF()
    private var dragging = false
    private var pendingZoom: Triple<Float, Float, Float>? = null

    init {
        scaleType = ScaleType.MATRIX
    }

    private val scaleDetector = ScaleGestureDetector(ctx, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(detector: ScaleGestureDetector): Boolean {
            val target = (curScale * detector.scaleFactor).coerceIn(1f, 5f)
            val factor = target / curScale
            if (factor != 1f) {
                curScale = target
                matrixValues.postScale(factor, factor, detector.focusX, detector.focusY)
                fixBounds()
                imageMatrix = matrixValues
            }
            return true
        }
    })

    private val gestureDetector = GestureDetector(ctx, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDoubleTap(e: MotionEvent): Boolean {
            if (curScale > 1.05f) {
                resetFit()
            } else {
                val factor = 2.5f / curScale
                curScale = 2.5f
                matrixValues.postScale(factor, factor, e.x, e.y)
                fixBounds()
                imageMatrix = matrixValues
            }
            return true
        }
    })

    override fun setImageBitmap(bm: Bitmap?) {
        super.setImageBitmap(bm)
        if (bm == null) {
            pendingZoom = null
            return
        }
        post { applyPendingOrResetFit() }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        applyPendingOrResetFit()
    }

    fun getZoomState(): Triple<Float, Float, Float> {
        val vals = FloatArray(9)
        matrixValues.getValues(vals)
        return Triple(curScale, vals[Matrix.MTRANS_X], vals[Matrix.MTRANS_Y])
    }

    fun setZoomState(targetScale: Float, targetTx: Float, targetTy: Float) {
        val state = Triple(targetScale.coerceIn(1f, 5f), targetTx, targetTy)
        pendingZoom = state
        applyPendingOrResetFit()
    }

    private fun applyPendingOrResetFit() {
        val d = drawable ?: return
        if (width <= 0 || height <= 0 || d.intrinsicWidth <= 0 || d.intrinsicHeight <= 0) return
        val sx = width.toFloat() / d.intrinsicWidth
        val sy = height.toFloat() / d.intrinsicHeight
        baseScale = min(sx, sy)
        val pending = pendingZoom
        if (pending != null) {
            pendingZoom = null
            val targetScale = pending.first.coerceIn(1f, 5f)
            if (targetScale <= 1.01f) {
                resetFit()
                return
            }
            curScale = targetScale
            val totalScale = baseScale * curScale
            matrixValues.reset()
            matrixValues.postScale(totalScale, totalScale)
            matrixValues.postTranslate(pending.second, pending.third)
            fixBounds()
            imageMatrix = matrixValues
        } else {
            resetFit()
        }
    }

    private fun resetFit() {
        val d = drawable ?: return
        if (width <= 0 || height <= 0 || d.intrinsicWidth <= 0 || d.intrinsicHeight <= 0) return
        val sx = width.toFloat() / d.intrinsicWidth
        val sy = height.toFloat() / d.intrinsicHeight
        baseScale = min(sx, sy)
        curScale = 1f
        val dx = (width - d.intrinsicWidth * baseScale) / 2f
        val dy = (height - d.intrinsicHeight * baseScale) / 2f
        matrixValues.reset()
        matrixValues.postScale(baseScale, baseScale)
        matrixValues.postTranslate(dx, dy)
        imageMatrix = matrixValues
    }

    private fun fixBounds() {
        val d = drawable ?: return
        val vals = FloatArray(9)
        matrixValues.getValues(vals)
        val totalScale = vals[Matrix.MSCALE_X]
        val contentW = d.intrinsicWidth * totalScale
        val contentH = d.intrinsicHeight * totalScale
        var tx = vals[Matrix.MTRANS_X]
        var ty = vals[Matrix.MTRANS_Y]
        tx = if (contentW <= width) (width - contentW) / 2f else max(width - contentW, min(0f, tx))
        ty = if (contentH <= height) (height - contentH) / 2f else max(height - contentH, min(0f, ty))
        vals[Matrix.MTRANS_X] = tx
        vals[Matrix.MTRANS_Y] = ty
        matrixValues.setValues(vals)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        scaleDetector.onTouchEvent(event)
        gestureDetector.onTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                lastPoint.set(event.x, event.y)
                dragging = true
            }
            MotionEvent.ACTION_MOVE -> {
                if (dragging && !scaleDetector.isInProgress && curScale > 1.02f && event.pointerCount == 1) {
                    matrixValues.postTranslate(event.x - lastPoint.x, event.y - lastPoint.y)
                    fixBounds()
                    imageMatrix = matrixValues
                }
                lastPoint.set(event.x, event.y)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> dragging = false
        }
        return true
    }
}

class ImageViewerActivity : AppCompatActivity() {
    companion object {
        const val EXTRA_URI = "uri"
        const val EXTRA_NAME = "name"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_image_viewer)
        UiInsets.configureSystemBars(this, lightBars = false)
        UiInsets.applyTopInsets(findViewById(R.id.topBar))
        UiInsets.applyBottomInsets(findViewById(R.id.ivZoom))
        val uriStr = intent.getStringExtra(EXTRA_URI) ?: ""
        val name = intent.getStringExtra(EXTRA_NAME) ?: "图片"
        if (uriStr.isEmpty()) { finish(); return }
        val uri = Uri.parse(uriStr)

        findViewById<Button>(R.id.btnBack).setOnClickListener { finish() }
        findViewById<TextView>(R.id.tvTitle).text = name
        findViewById<Button>(R.id.btnShare).setOnClickListener {
            val i = Intent(Intent.ACTION_SEND).apply {
                type = FileCatalog.mimeTypeOf(name)
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            try { startActivity(Intent.createChooser(i, "分享图片")) } catch (_: Exception) { }
        }
        findViewById<Button>(R.id.btnExternal).setOnClickListener {
            LocalFileRepo.openExternal(this, uri, FileCatalog.mimeTypeOf(name))
        }

        val iv = findViewById<ZoomImageView>(R.id.ivZoom)
        Thread {
            val bmp = decodeBitmap(uri)
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (bmp != null) iv.setImageBitmap(bmp)
                else Toast.makeText(this, "无法解码图片", Toast.LENGTH_SHORT).show()
            }
        }.start()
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
}
