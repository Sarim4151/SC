package com.chessvision.overlay.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs

class CalibrationOverlayView(context: Context, initialRect: Rect, private val onConfirm: (Rect) -> Unit) : View(context) {
    private val frame = Rect(initialRect); private var draggingMove = false; private var draggingResize = false
    private var lastX = 0f; private var lastY = 0f
    private val dimPaint = Paint().apply { color = Color.argb(115, 5, 10, 20) }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#10B981"); style = Paint.Style.STROKE; strokeWidth = 5f }
    private val cornerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#34D399"); style = Paint.Style.STROKE; strokeWidth = 9f; strokeCap = Paint.Cap.ROUND }
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(110, 52, 211, 153); style = Paint.Style.STROKE; strokeWidth = 1.8f }
    private val handlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#3B82F6"); style = Paint.Style.FILL }
    private val handleRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; style = Paint.Style.STROKE; strokeWidth = 4f }
    private val btnPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#10B981"); style = Paint.Style.FILL }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#042F2E"); textSize = 38f; textAlign = Paint.Align.CENTER; isFakeBoldText = true }
    private val hintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#E2E8F0"); textSize = 30f; textAlign = Paint.Align.CENTER }
    private val confirmBtn = Rect()

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), dimPaint)
        canvas.drawRect(frame, borderPaint)
        val sqW = frame.width() / 8f; val sqH = frame.height() / 8f
        for (i in 1..7) {
            canvas.drawLine(frame.left + i * sqW, frame.top.toFloat(), frame.left + i * sqW, frame.bottom.toFloat(), gridPaint)
            canvas.drawLine(frame.left.toFloat(), frame.top + i * sqH, frame.right.toFloat(), frame.top + i * sqH, gridPaint)
        }
        // Crisp corner L-brackets
        val cl = 34f
        val l = frame.left.toFloat(); val t = frame.top.toFloat(); val r = frame.right.toFloat(); val b = frame.bottom.toFloat()
        canvas.drawLine(l, t, l + cl, t, cornerPaint); canvas.drawLine(l, t, l, t + cl, cornerPaint)
        canvas.drawLine(r, t, r - cl, t, cornerPaint); canvas.drawLine(r, t, r, t + cl, cornerPaint)
        canvas.drawLine(l, b, l + cl, b, cornerPaint); canvas.drawLine(l, b, l, b - cl, cornerPaint)

        canvas.drawCircle(r, b, 34f, handlePaint)
        canvas.drawCircle(r, b, 34f, handleRingPaint)

        val btnW = 460; val btnH = 108; val btnLeft = (width - btnW) / 2
        val btnTop = if (frame.bottom + btnH + 90 < height) frame.bottom + 42 else (frame.top - btnH - 42).coerceAtLeast(90)
        confirmBtn.set(btnLeft, btnTop, btnLeft + btnW, btnTop + btnH)
        canvas.drawRoundRect(confirmBtn.left.toFloat(), confirmBtn.top.toFloat(), confirmBtn.right.toFloat(), confirmBtn.bottom.toFloat(), 28f, 28f, btnPaint)
        canvas.drawText("LOCK 8×8 BOARD", confirmBtn.centerX().toFloat(), confirmBtn.centerY() + 13f, textPaint)
        val hintY = if (btnTop > frame.bottom) confirmBtn.bottom + 44f else (confirmBtn.top - 22f).coerceAtLeast(52f)
        canvas.drawText("Drag grid to align • Drag blue dot to resize", width / 2f, hintY, hintPaint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val x = event.x; val y = event.y
        when (event.action) {
            MotionEvent.ACTION_DOWN -> {
                if (confirmBtn.contains(x.toInt(), y.toInt())) { onConfirm(Rect(frame)); return true }
                if (abs(x - frame.right) < 76 && abs(y - frame.bottom) < 76) draggingResize = true
                else if (frame.contains(x.toInt(), y.toInt())) draggingMove = true
                lastX = x; lastY = y; return true
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = (x - lastX).toInt(); val dy = (y - lastY).toInt()
                if (draggingMove) frame.offset(dx, dy)
                else if (draggingResize) {
                    val newSize = (frame.width() + dx).coerceIn(240, width)
                    frame.right = (frame.left + newSize).coerceAtMost(width)
                    frame.bottom = (frame.top + newSize).coerceAtMost(height)
                }
                lastX = x; lastY = y; invalidate(); return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { draggingMove = false; draggingResize = false; return true }
        }
        return super.onTouchEvent(event)
    }
}
