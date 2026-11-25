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
 * Clean single-arrow overlay: draws ONLY ONE crisp green arrow for the #1 best Stockfish move.
 */
class ArrowOverlayView(context: Context) : View(context) {

    private var boardRect: Rect? = null
    private var bestMoveUci: String? = null
    private var playingWhite: Boolean = true
    private var hiddenForCleanCapture: Boolean = false

    val hasVisibleArrow: Boolean
        get() = bestMoveUci != null && !hiddenForCleanCapture

    private val fromBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(225, 16, 185, 129); style = Paint.Style.STROKE; strokeWidth = 7f
    }
    private val toBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(245, 52, 211, 153); style = Paint.Style.STROKE; strokeWidth = 9f
    }
    private val arrowLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(230, 16, 185, 129); style = Paint.Style.STROKE; strokeWidth = 14f; strokeCap = Paint.Cap.ROUND
    }
    private val arrowHeadPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(245, 16, 185, 129); style = Paint.Style.FILL
    }

    fun setHiddenForCapture(hidden: Boolean) {
        hiddenForCleanCapture = hidden
        postInvalidate()
    }

    fun updateOverlay(rect: Rect?, moveUci: String?, isWhite: Boolean) {
        boardRect = rect; bestMoveUci = moveUci; playingWhite = isWhite; hiddenForCleanCapture = false
        postInvalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (hiddenForCleanCapture) return
        val rect = boardRect ?: return
        val uci = bestMoveUci ?: return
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

        canvas.drawRect(fromRect, fromBorderPaint)
        canvas.drawRect(toRect, toBorderPaint)

        val sx = fromRect.centerX(); val sy = fromRect.centerY()
        val ex = toRect.centerX(); val ey = toRect.centerY()
        val angle = atan2((ey - sy).toDouble(), (ex - sx).toDouble())
        val headLen = (sqW * 0.40f).coerceIn(22f, 44f)

        arrowLinePaint.strokeWidth = (sqW * 0.14f).coerceIn(9f, 18f)
        canvas.drawLine(sx, sy, ex - (headLen * 0.65 * cos(angle)).toFloat(), ey - (headLen * 0.65 * sin(angle)).toFloat(), arrowLinePaint)

        val path = Path().apply {
            moveTo(ex, ey)
            lineTo(ex - (headLen * cos(angle - Math.PI / 6)).toFloat(), ey - (headLen * sin(angle - Math.PI / 6)).toFloat())
            lineTo(ex - (headLen * cos(angle + Math.PI / 6)).toFloat(), ey - (headLen * sin(angle + Math.PI / 6)).toFloat())
            close()
        }
        canvas.drawPath(path, arrowHeadPaint)
    }
}
