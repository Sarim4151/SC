package com.chessvision.overlay.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs

/**
 * Interactive 8x8 alignment frame allowing 1-tap board locking on ANY chess app or theme.
 * Drag inside to move; drag the bottom-right corner handle to resize.
 */
class CalibrationOverlayView(
    context: Context,
    initialRect: Rect,
    private val onConfirm: (Rect) -> Unit
) : View(context) {

    private val frame = Rect(initialRect)
    private var draggingMove = false
    private var draggingResize = false
    private var lastX = 0f
    private var lastY = 0f

    private val dimPaint = Paint().apply { color = Color.argb(95, 0, 0, 0) }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#10B981")
        style = Paint.Style.STROKE
        strokeWidth = 6f
    }
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(140, 16, 185, 129)
        style = Paint.Style.STROKE
        strokeWidth = 2f
    }
    private val handlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#3B82F6")
        style = Paint.Style.FILL
    }
    private val btnPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#10B981")
        style = Paint.Style.FILL
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 40f
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }

    private val confirmBtn = Rect()

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), dimPaint)
        canvas.drawRect(frame, borderPaint)

        val sqW = frame.width() / 8f
        val sqH = frame.height() / 8f
        for (i in 1..7) {
            canvas.drawLine(frame.left + i * sqW, frame.top.toFloat(), frame.left + i * sqW, frame.bottom.toFloat(), gridPaint)
            canvas.drawLine(frame.left.toFloat(), frame.top + i * sqH, frame.right.toFloat(), frame.top + i * sqH, gridPaint)
        }

        // Bottom-right resize handle
        canvas.drawCircle(frame.right.toFloat(), frame.bottom.toFloat(), 28f, handlePaint)

        // Confirm button below or above frame
        val btnW = 420
        val btnH = 110
        val btnLeft = (width - btnW) / 2
        val btnTop = if (frame.bottom + btnH + 40 < height) frame.bottom + 36 else (frame.top - btnH - 36).coerceAtLeast(40)
        confirmBtn.set(btnLeft, btnTop, btnLeft + btnW, btnTop + btnH)
        canvas.drawRoundRect(
            confirmBtn.left.toFloat(), confirmBtn.top.toFloat(),
            confirmBtn.right.toFloat(), confirmBtn.bottom.toFloat(),
            24f, 24f, btnPaint
        )
        canvas.drawText("LOCK 8x8 BOARD", confirmBtn.centerX().toFloat(), confirmBtn.centerY() + 14f, textPaint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val x = event.x
        val y = event.y
        when (event.action) {
            MotionEvent.ACTION_DOWN -> {
                if (confirmBtn.contains(x.toInt(), y.toInt())) {
                    onConfirm(Rect(frame))
                    return true
                }
                if (abs(x - frame.right) < 60 && abs(y - frame.bottom) < 60) {
                    draggingResize = true
                } else if (frame.contains(x.toInt(), y.toInt())) {
                    draggingMove = true
                }
                lastX = x
                lastY = y
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = (x - lastX).toInt()
                val dy = (y - lastY).toInt()
                if (draggingMove) {
                    frame.offset(dx, dy)
                } else if (draggingResize) {
                    val newSize = (frame.width() + dx).coerceIn(240, width)
                    frame.right = (frame.left + newSize).coerceAtMost(width)
                    frame.bottom = (frame.top + newSize).coerceAtMost(height)
                }
                lastX = x
                lastY = y
                invalidate()
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                draggingMove = false
                draggingResize = false
                return true
            }
        }
        return super.onTouchEvent(event)
    }
}
