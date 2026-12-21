package com.example.burninmask

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.MotionEvent
import android.view.View

/**
 * 单条遮挡条 View。
 * 编辑模式：拖动主体移动，拖动四角手柄缩放。
 * 普通模式：不拦截触摸，只负责绘制。
 */
class MaskView(
    context: Context,
    val bar: MaskBar,
    editing: Boolean,
    private val onChanged: (MaskBar) -> Unit
) : View(context) {

    var editing: Boolean = editing
        set(value) {
            field = value
            invalidate()
        }

    // 纯色矩形填充无需抗锯齿，去掉标志减少绘制开销
    private val fillPaint = Paint()
    private val handlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FFFFEB3B")
        style = Paint.Style.FILL
    }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FFFFEB3B")
        style = Paint.Style.STROKE
        strokeWidth = 4f
    }

    private var mode = MODE_NONE
    private var lastRawX = 0f
    private var lastRawY = 0f
    private var handleSize = 0f
    private var minSize = 0

    init {
        fillPaint.color = bar.color
        val density = resources.displayMetrics.density
        handleSize = 36f * density
        minSize = (32 * density).toInt()
    }

    fun updateStyle(color: Int) {
        fillPaint.color = color
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), fillPaint)
        if (editing) {
            canvas.drawRect(2f, 2f, width - 2f, height - 2f, borderPaint)
            val hs = handleSize
            canvas.drawRect(0f, 0f, hs, hs, handlePaint)
            canvas.drawRect(width - hs, 0f, width.toFloat(), hs, handlePaint)
            canvas.drawRect(0f, height - hs, hs, height.toFloat(), handlePaint)
            canvas.drawRect(width - hs, height - hs, width.toFloat(), height.toFloat(), handlePaint)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!editing) return false
        val x = event.x
        val y = event.y
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                mode = hitTest(x, y)
                lastRawX = event.rawX
                lastRawY = event.rawY
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                // 用屏幕绝对坐标算位移：View 自身会随 layoutParams 移动，
                // 若用相对坐标会导致位移被抵消而拖不动。
                val dx = (event.rawX - lastRawX).toInt()
                val dy = (event.rawY - lastRawY).toInt()
                if (dx != 0 || dy != 0) {
                    when (mode) {
                        MODE_MOVE -> {
                            bar.x += dx
                            bar.y += dy
                        }
                        MODE_TL -> {
                            bar.x += dx
                            bar.y += dy
                            bar.w -= dx
                            bar.h -= dy
                        }
                        MODE_TR -> {
                            bar.y += dy
                            bar.w += dx
                            bar.h -= dy
                        }
                        MODE_BL -> {
                            bar.x += dx
                            bar.w -= dx
                            bar.h += dy
                        }
                        MODE_BR -> {
                            bar.w += dx
                            bar.h += dy
                        }
                    }
                    normalize()
                    onChanged(bar)
                }
                lastRawX = event.rawX
                lastRawY = event.rawY
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                mode = MODE_NONE
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun hitTest(x: Float, y: Float): Int {
        val hs = handleSize
        if (x <= hs && y <= hs) return MODE_TL
        if (x >= width - hs && y <= hs) return MODE_TR
        if (x <= hs && y >= height - hs) return MODE_BL
        if (x >= width - hs && y >= height - hs) return MODE_BR
        return MODE_MOVE
    }

    private fun normalize() {
        if (bar.w < minSize) bar.w = minSize
        if (bar.h < minSize) bar.h = minSize
    }

    companion object {
        const val MODE_NONE = 0
        const val MODE_MOVE = 1
        const val MODE_TL = 2
        const val MODE_TR = 3
        const val MODE_BL = 4
        const val MODE_BR = 5
    }
}
