package com.davidlevi.photoarchive

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Matrix
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.widget.ImageView
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * A photo that can be pinched, dragged and double-tapped. While it is zoomed in, the pager around it
 * gets the finger only when the photo is already at its edge.
 * [onZoom] is called when zooming in starts (to load a sharper picture).
 */
@SuppressLint("ViewConstructor", "ClickableViewAccessibility", "AppCompatCustomView")
class ZoomImage(ctx: Context, private val onTap: () -> Unit, private val onZoom: () -> Unit) : ImageView(ctx) {
    private val m = Matrix()
    private var zoom = 1f
    /** How far the picture's center is from the view's center. */
    private var tx = 0f
    private var ty = 0f
    private var anim: ValueAnimator? = null

    private val pinch = ScaleGestureDetector(ctx, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(d: ScaleGestureDetector): Boolean {
            zoomTo(zoom * d.scaleFactor, d.focusX, d.focusY)
            return true
        }
    }).apply { isQuickScaleEnabled = false }

    private val gestures = GestureDetector(ctx, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent): Boolean {
            if (zoomed()) hold(true)
            return true
        }

        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, distanceX: Float, distanceY: Float): Boolean {
            if (!zoomed() || pinch.isInProgress || e2.pointerCount > 1) return false
            val before = tx
            tx -= distanceX
            ty -= distanceY
            place()
            if (abs(tx - before) < 0.5f && abs(distanceX) > abs(distanceY)) hold(false)
            return true
        }

        override fun onDoubleTap(e: MotionEvent): Boolean {
            val x = e.x
            val y = e.y
            anim?.cancel()
            anim = ValueAnimator.ofFloat(zoom, if (zoomed()) 1f else 2.5f).apply {
                duration = 200
                addUpdateListener { zoomTo(it.animatedValue as Float, x, y) }
                start()
            }
            return true
        }

        override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
            onTap()
            return true
        }
    })

    init {
        scaleType = ScaleType.MATRIX
    }

    private fun zoomed() = zoom > 1.01f

    /** True: the pager must not take the finger. Reset by the system at every new touch. */
    private fun hold(on: Boolean) {
        parent?.requestDisallowInterceptTouchEvent(on)
    }

    fun reset() {
        anim?.cancel()
        zoom = 1f
        tx = 0f
        ty = 0f
        place()
    }

    /** Call after changing the picture: the zoom stays, so a sharper copy can replace the first one. */
    fun place() {
        val d = drawable ?: return
        val dw = d.intrinsicWidth.toFloat()
        val dh = d.intrinsicHeight.toFloat()
        if (dw <= 0 || dh <= 0 || width == 0 || height == 0) return
        val s = min(width / dw, height / dh) * zoom
        val maxX = max(0f, (dw * s - width) / 2)
        val maxY = max(0f, (dh * s - height) / 2)
        tx = tx.coerceIn(-maxX, maxX)
        ty = ty.coerceIn(-maxY, maxY)
        m.setScale(s, s)
        m.postTranslate((width - dw * s) / 2 + tx, (height - dh * s) / 2 + ty)
        imageMatrix = m
    }

    private fun zoomTo(value: Float, x: Float, y: Float) {
        val z = value.coerceIn(1f, 8f)
        if (z > zoom && !zoomed()) onZoom()
        val px = x - width / 2f
        val py = y - height / 2f
        tx = px - (px - tx) * (z / zoom)
        ty = py - (py - ty) * (z / zoom)
        zoom = z
        place()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        place()
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (e.pointerCount > 1) hold(true)
        pinch.onTouchEvent(e)
        gestures.onTouchEvent(e)
        return true
    }
}
