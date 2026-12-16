package com.davidlevi.photoarchive

import android.annotation.SuppressLint
import android.graphics.Color
import android.graphics.Rect
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView

/**
 * A handle at the side of a long grid: appears while scrolling, and dragging it jumps through the
 * years with the date ([labelAt] a position) beside it. Lies over the grid; only the handle takes touches.
 */
@SuppressLint("ClickableViewAccessibility", "ViewConstructor")
class FastScroller(
    a: MainActivity,
    private val grid: RecyclerView,
    private val lm: GridLayoutManager,
    private val labelAt: (Int) -> String
) : FrameLayout(a) {
    private val handleH = a.dpi(56)
    private val handle = a.label("▲\n▼", 13f, Color.WHITE, bold = true).apply {
        gravity = Gravity.CENTER
        background = roundRect(a.pal.accentFill, a.dp(22f))
        visibility = View.GONE
        // So dragging at the screen's edge is not taken as the phone's "back" gesture.
        addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
            v.systemGestureExclusionRects = listOf(Rect(0, 0, v.width, v.height))
        }
    }
    private val bubble = a.label("", 17f, Color.WHITE, bold = true).apply {
        background = roundRect(a.pal.accentFill, a.dp(20f))
        setPadding(a.dpi(18), a.dpi(10), a.dpi(18), a.dpi(10))
        visibility = View.GONE
    }
    private var dragging = false
    private val hideHandle = Runnable { handle.visibility = View.GONE }

    private fun count() = grid.adapter?.itemCount ?: 0

    init {
        addView(handle, FrameLayout.LayoutParams(a.dpi(44), handleH, Gravity.TOP or Gravity.END).apply {
            marginEnd = a.dpi(2)
        })
        addView(bubble, FrameLayout.LayoutParams(WRAP, WRAP, Gravity.TOP or Gravity.END).apply {
            marginEnd = a.dpi(64)
        })
        grid.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) {
                if (dragging || dy == 0 || count() < 100) return
                val first = lm.findFirstVisibleItemPosition()
                val rest = count() - (lm.findLastVisibleItemPosition() - first + 1)
                if (first < 0 || rest <= 0) return
                moveTo(first.toFloat() / rest)
                handle.visibility = View.VISIBLE
                hideLater()
            }
        })
        handle.setOnTouchListener { _, e -> drag(e) }
    }

    private fun hideLater() {
        removeCallbacks(hideHandle)
        postDelayed(hideHandle, 1500)
    }

    private fun moveTo(f: Float) {
        val y = f.coerceIn(0f, 1f) * (height - handleH)
        handle.translationY = y
        bubble.translationY = y
    }

    private fun drag(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                if (e.actionMasked == MotionEvent.ACTION_DOWN) {
                    dragging = true
                    removeCallbacks(hideHandle)
                    grid.stopScroll()
                }
                if (count() == 0 || height <= handleH) return true
                val at = IntArray(2)
                getLocationOnScreen(at)
                val f = ((e.rawY - at[1] - handleH / 2f) / (height - handleH)).coerceIn(0f, 1f)
                val pos = (f * (count() - 1)).toInt()
                moveTo(f)
                lm.scrollToPositionWithOffset(pos, 0)
                bubble.text = labelAt(pos)
                bubble.visibility = View.VISIBLE
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                dragging = false
                bubble.visibility = View.GONE
                hideLater()
            }
        }
        return true
    }
}
