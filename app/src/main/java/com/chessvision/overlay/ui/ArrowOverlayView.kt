package com.chessvision.overlay.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.view.View
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

class ArrowOverlayView(context: Context) : View(context) {

    private var boardRect: Rect? = null
    private var bestMoveUci: String? = null
    private var playingWhite: Boolean = true
    private var hiddenForCleanCapture: Boolean = false

    val hasVisibleArrow: Boolean get() = bestMoveUci != null && !hiddenForCleanCapture

    private val fromRect = RectF()
    private val toRect = RectF()
    private val arrowPath = Path()

    private val toFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(38, 16, 185, 129)
        style = Paint.Style.FILL
    }
    private val fromBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(215, 16, 185, 129)
        style = Paint.Style.STROKE
        strokeWidth = 5.5f
    }
    private val toBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(245, 52, 211, 153)
        style = Paint.Style.STROKE
        strokeWidth = 7f
    }
    private val shadowLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(130, 6, 46, 36)
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val arrowLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(235, 16, 185, 129)
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val shadowHeadPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(130, 6, 46, 36)
        style = Paint.Style.STROKE
        strokeWidth = 4f
        strokeJoin = Paint.Join.ROUND
    }
    private val arrowHeadPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(248, 52, 211, 153)
        style = Paint.Style.FILL
    }

    fun setHiddenForCapture(hidden: Boolean) { hiddenForCleanCapture = hidden; postInvalidate() }

    fun updateOverlay(rect: Rect?, moveUci: String?, isWhite: Boolean) {
        boardRect = rect; bestMoveUci = moveUci; playingWhite = isWhite; hiddenForCleanCapture = false; postInvalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (hiddenForCleanCapture) return
        val rect = boardRect ?: return; val uci = bestMoveUci ?: return
        if (uci.length < 4) return
        val fc = uci[0] - 'a'; val fr = '8' - uci[1]; val tc = uci[2] - 'a'; val tr = '8' - uci[3]
        if (fc !in 0..7 || fr !in 0..7 || tc !in 0..7 || tr !in 0..7) return

        val sfc = if (playingWhite) fc else 7 - fc; val sfr = if (playingWhite) fr else 7 - fr
        val stc = if (playingWhite) tc else 7 - tc; val str = if (playingWhite) tr else 7 - tr
        val sqW = rect.width() / 8f; val sqH = rect.height() / 8f
        val pad = (sqW * 0.05f).coerceIn(3f, 6f)
        val corner = (sqW * 0.12f).coerceIn(6f, 12f)

        fromRect.set(rect.left + sfc * sqW + pad, rect.top + sfr * sqH + pad, rect.left + (sfc + 1) * sqW - pad, rect.top + (sfr + 1) * sqH - pad)
        toRect.set(rect.left + stc * sqW + pad, rect.top + str * sqH + pad, rect.left + (stc + 1) * sqW - pad, rect.top + (str + 1) * sqH - pad)

        canvas.drawRoundRect(toRect, corner, corner, toFillPaint)
        canvas.drawRoundRect(fromRect, corner, corner, fromBorderPaint)
        canvas.drawRoundRect(toRect, corner, corner, toBorderPaint)

        val sx = fromRect.centerX(); val sy = fromRect.centerY()
        val ex = toRect.centerX(); val ey = toRect.centerY()
        val angle = atan2((ey - sy).toDouble(), (ex - sx).toDouble())
        val headLen = (sqW * 0.40f).coerceIn(22f, 44f)
        val shaftW = (sqW * 0.13f).coerceIn(8f, 16f)
        val lineEndX = ex - (headLen * 0.68 * cos(angle)).toFloat()
        val lineEndY = ey - (headLen * 0.68 * sin(angle)).toFloat()

        shadowLinePaint.strokeWidth = shaftW + 5f
        arrowLinePaint.strokeWidth = shaftW
        canvas.drawLine(sx, sy, lineEndX, lineEndY, shadowLinePaint)
        canvas.drawLine(sx, sy, lineEndX, lineEndY, arrowLinePaint)

        arrowPath.reset()
        arrowPath.moveTo(ex, ey)
        arrowPath.lineTo(ex - (headLen * cos(angle - Math.PI / 6.2)).toFloat(), ey - (headLen * sin(angle - Math.PI / 6.2)).toFloat())
        arrowPath.lineTo(ex - (headLen * cos(angle + Math.PI / 6.2)).toFloat(), ey - (headLen * sin(angle + Math.PI / 6.2)).toFloat())
        arrowPath.close()
        canvas.drawPath(arrowPath, shadowHeadPaint)
        canvas.drawPath(arrowPath, arrowHeadPaint)
    }
}
