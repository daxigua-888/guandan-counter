package com.guandan.counter

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout

/**
 * 可拖动 + 右下角缩放的识别区域框。坐标相对父 FrameLayout（即屏幕坐标）。
 */
class RoiFrame @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private val density = context.resources.displayMetrics.density
    private val border = Paint().apply {
        color = Color.YELLOW; style = Paint.Style.STROKE; strokeWidth = density * 2
    }
    private val handle = Paint().apply { color = Color.YELLOW; style = Paint.Style.FILL }
    private val HANDLE = (30 * density).toInt()
    private var mode = 0   // 0=移动 1=缩放
    private var dx = 0f
    private var dy = 0f

    fun applyRect(r: Rect) {
        val p = FrameLayout.LayoutParams(r.width(), r.height()).apply {
            leftMargin = r.left
            topMargin = r.top
        }
        layoutParams = p
    }

    fun getRect(): Rect {
        val p = layoutParams as FrameLayout.LayoutParams
        return Rect(p.leftMargin, p.topMargin, p.leftMargin + p.width, p.topMargin + p.height)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        val p = layoutParams as FrameLayout.LayoutParams
        when (e.action) {
            MotionEvent.ACTION_DOWN -> {
                mode = if (e.x >= width - HANDLE && e.y >= height - HANDLE) 1 else 0
                dx = e.x; dy = e.y
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val mx = e.x - dx
                val my = e.y - dy
                if (mode == 1) {
                    p.width = (width + mx).toInt().coerceAtLeast((60 * density).toInt())
                    p.height = (height + my).toInt().coerceAtLeast((40 * density).toInt())
                } else {
                    p.leftMargin = (p.leftMargin + mx).toInt().coerceAtLeast(0)
                    p.topMargin = (p.topMargin + my).toInt().coerceAtLeast(0)
                }
                layoutParams = p
                dx = e.x; dy = e.y
                return true
            }
        }
        return super.onTouchEvent(e)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), border)
        canvas.drawRect(
            (width - HANDLE).toFloat(), (height - HANDLE).toFloat(),
            width.toFloat(), height.toFloat(), handle
        )
    }
}
