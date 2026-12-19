package com.phonedrop.app

import android.content.Context
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.ViewConfiguration
import android.widget.FrameLayout
import androidx.recyclerview.widget.RecyclerView
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** 包裹 PDF RecyclerView 的轻量双指缩放 + 双击放大容器，支持放大后无缝上下翻页。 */
class ZoomLayout @JvmOverloads constructor(
    ctx: Context,
    attrs: AttributeSet? = null
) : FrameLayout(ctx, attrs) {

    private var scale = 1f
    private var transX = 0f
    private var transY = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var downX = 0f
    private var downY = 0f
    private var dragging = false
    private val touchSlop = ViewConfiguration.get(ctx).scaledTouchSlop
    private val minScale = 1f
    private val maxScale = 4f

    private val scaleDetector = ScaleGestureDetector(ctx, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(detector: ScaleGestureDetector): Boolean {
            val prev = scale
            scale = (scale * detector.scaleFactor).coerceIn(minScale, maxScale)
            if (scale != prev) {
                val factor = scale / prev
                val dx = detector.focusX - width / 2f
                val dy = detector.focusY - height / 2f
                transX = (transX - dx) * factor + dx
                transY = (transY - dy) * factor + dy
                clampTranslation()
                applyTransform()
            }
            return true
        }
    })

    private val gestureDetector = GestureDetector(ctx, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDoubleTap(e: MotionEvent): Boolean {
            if (scale > 1.05f) {
                scale = 1f
                transX = 0f
                transY = 0f
            } else {
                scale = 2.5f
                val dx = e.x - width / 2f
                val dy = e.y - height / 2f
                transX = -dx * 1.5f
                transY = -dy * 1.5f
                clampTranslation()
            }
            applyTransform()
            return true
        }

        override fun onFling(
            e1: MotionEvent?,
            e2: MotionEvent,
            velocityX: Float,
            velocityY: Float
        ): Boolean {
            if (scale <= 1.02f) return false
            val rv = childRecyclerView() ?: return false
            val maxY = maxTransY()
            val atTopBound = velocityY > 0f && transY >= maxY - 2f
            val atBottomBound = velocityY < 0f && transY <= -maxY + 2f
            if (atTopBound || atBottomBound || abs(velocityY) > abs(velocityX)) {
                rv.fling(0, (-velocityY / scale).roundToInt())
                return true
            }
            return false
        }
    })

    private fun childRecyclerView(): RecyclerView? =
        if (childCount > 0) getChildAt(0) as? RecyclerView else null

    private fun maxTransX(): Float = if (scale <= 1f) 0f else width * (scale - 1f) / 2f

    private fun maxTransY(): Float = if (scale <= 1f) 0f else height * (scale - 1f) / 2f

    private fun clampTranslation() {
        if (scale <= 1f) {
            transX = 0f
            transY = 0f
            return
        }
        val maxX = maxTransX()
        val maxY = maxTransY()
        transX = max(-maxX, min(maxX, transX))
        transY = max(-maxY, min(maxY, transY))
    }

    private fun applyTransform() {
        val child = if (childCount > 0) getChildAt(0) else return
        child.scaleX = scale
        child.scaleY = scale
        child.translationX = transX
        child.translationY = transY
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        scaleDetector.onTouchEvent(ev)
        gestureDetector.onTouchEvent(ev)

        if (ev.pointerCount > 1 || scaleDetector.isInProgress) {
            dragging = false
            return true
        }

        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = ev.x
                downY = ev.y
                lastX = ev.x
                lastY = ev.y
                dragging = false
            }
            MotionEvent.ACTION_MOVE -> {
                if (scale > 1.02f) {
                    val moveDist = max(abs(ev.x - downX), abs(ev.y - downY))
                    if (moveDist > touchSlop) {
                        lastX = ev.x
                        lastY = ev.y
                        dragging = true
                        return true
                    }
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                dragging = false
            }
        }
        return super.onInterceptTouchEvent(ev)
    }

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        scaleDetector.onTouchEvent(ev)
        gestureDetector.onTouchEvent(ev)

        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                lastX = ev.x
                lastY = ev.y
                dragging = true
            }
            MotionEvent.ACTION_POINTER_UP -> {
                // 多指抬起一根手指时重置基准坐标，防止跳变
                val upIndex = ev.actionIndex
                val remainIndex = if (upIndex == 0 && ev.pointerCount > 1) 1 else 0
                if (remainIndex < ev.pointerCount) {
                    lastX = ev.getX(remainIndex)
                    lastY = ev.getY(remainIndex)
                }
            }
            MotionEvent.ACTION_MOVE -> {
                if (dragging && !scaleDetector.isInProgress && scale > 1.02f && ev.pointerCount == 1) {
                    val dx = ev.x - lastX
                    val dy = ev.y - lastY

                    val maxX = maxTransX()
                    transX = (transX + dx).coerceIn(-maxX, maxX)

                    val maxY = maxTransY()
                    val newTransY = (transY + dy).coerceIn(-maxY, maxY)
                    val consumedY = newTransY - transY
                    val leftDy = dy - consumedY
                    transY = newTransY

                    applyTransform()

                    if (abs(leftDy) >= 0.5f) {
                        val scrollDy = (-leftDy / scale).roundToInt()
                        if (scrollDy != 0) {
                            childRecyclerView()?.scrollBy(0, scrollDy)
                        }
                    }
                }
                lastX = ev.x
                lastY = ev.y
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                dragging = false
            }
        }
        return true
    }

    fun getZoomState(): Triple<Float, Float, Float> = Triple(scale, transX, transY)

    fun setZoomState(targetScale: Float, targetTransX: Float, targetTransY: Float) {
        scale = targetScale.coerceIn(minScale, maxScale)
        transX = targetTransX
        transY = targetTransY
        dragging = false
        clampTranslation()
        applyTransform()
    }

    fun resetZoom() {
        scale = 1f
        transX = 0f
        transY = 0f
        dragging = false
        applyTransform()
    }
}
