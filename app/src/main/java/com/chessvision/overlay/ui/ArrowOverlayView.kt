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

/**
 * Draws the #1 best move in green and (when online Multi-PV is available) the #2 backup move in blue.
 */
class ArrowOverlayView(context: Context) : View(context) {

    private var boardRect: Rect? = null
    private var bestMoveUci: String? = null
    private var altMoveUci: String? = null
    private var playingWhite: Boolean = true
    private var hiddenForCleanCapture: Boolean = false

    private val fromBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(220, 16, 185, 129); style = Paint.Style.STROKE; strokeWidth = 7f
    }
    private val toBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(245, 52, 211, 153); style = Paint.Style.STROKE; strokeWidth = 9f
    }
    private val arrowLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(220, 16, 185, 129); style = Paint.Style.STROKE; strokeWidth = 14f; strokeCap = Paint.Cap.ROUND
    }
    private val arrowHeadPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(240, 16, 185, 129); style = Paint.Style.FILL
    }
    private val altLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(150, 56, 189, 248); style = Paint.Style.STROKE; strokeWidth = 10f; strokeCap = Paint.Cap.ROUND
    }
    private val altHeadPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(175, 56, 189, 248); style = Paint.Style.FILL
    }

    fun setHiddenForCapture(hidden: Boolean) {
        hiddenForCleanCapture = hidden
        postInvalidate()
    }

    fun updateOverlay(rect: Rect?, moveUci: String?, isWhite: Boolean, altUci: String? = null) {
        boardRect = rect; bestMoveUci = moveUci; altMoveUci = altUci; playingWhite = isWhite; hiddenForCleanCapture = false
        postInvalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (hiddenForCleanCapture) return
        val rect = boardRect ?: return

        altMoveUci?.let { alt ->
            if (alt != bestMoveUci) drawMoveArrow(canvas, rect, alt, primary = false)
        }
        bestMoveUci?.let { best ->
            drawMoveArrow(canvas, rect, best, primary = true)
        }
    }

    private fun drawMoveArrow(canvas: Canvas, rect: Rect, uci: String, primary: Boolean) {
        if (uci.length < 4) return
        val fc = uci[0] - 'a'; val fr = '8' - uci[1]
        val tc = uci[2] - 'a'; val tr = '8' - uci[3]
        if (fc !in 0..7 || fr !in 0..7 || tc !in 0..7 || tr !in 0..7) return

        val sfc = if (playingWhite) fc else 7 - fc
        val sfr = if (playingWhite) fr else 7 - fr
        val stc = if (playingWhite) tc else 7 - tc
        val str = if (playingWhite) tr else 7 - tr

        val sqW = rect.width() / 8f; val sqH = rect.height() / 8f; val pad = 4f
        val fromRect = RectF(rect.left + sfc * sqW + pad, rect.top + sfr * sqH + pad, rect.left + (sfc + 1) * sqW - pad, rect.top + (sfr + 1) * sqH - pad)
        val toRect = RectF(rect.left + stc * sqW + pad, rect.top + str * sqH + pad, rect.left + (stc + 1) * sqW - pad, rect.top + (str + 1) * sqH - pad)

        if (primary) {
            canvas.drawRect(fromRect, fromBorderPaint)
            canvas.drawRect(toRect, toBorderPaint)
        }

        val sx = fromRect.centerX(); val sy = fromRect.centerY()
        val ex = toRect.centerX(); val ey = toRect.centerY()
        val angle = atan2((ey - sy).toDouble(), (ex - sx).toDouble())
        val headLen = (sqW * if (primary) 0.40f else 0.32f).coerceIn(18f, 44f)

        val lineP = if (primary) arrowLinePaint else altLinePaint
        val headP = if (primary) arrowHeadPaint else altHeadPaint
        lineP.strokeWidth = (sqW * if (primary) 0.14f else 0.10f).coerceIn(7f, 18f)

        canvas.drawLine(sx, sy, ex - (headLen * 0.65 * cos(angle)).toFloat(), ey - (headLen * 0.65 * sin(angle)).toFloat(), lineP)
        val path = Path().apply {
            moveTo(ex, ey)
            lineTo(ex - (headLen * cos(angle - Math.PI / 6)).toFloat(), ey - (headLen * sin(angle - Math.PI / 6)).toFloat())
            lineTo(ex - (headLen * cos(angle + Math.PI / 6)).toFloat(), ey - (headLen * sin(angle + Math.PI / 6)).toFloat())
            close()
        }
        canvas.drawPath(path, headP)
    }
}
