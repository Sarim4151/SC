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
 * Full-screen click-through transparent Canvas that renders the recommended move arrow,
 * source/target square highlights, and subtle board lock indicator.
 */
class ArrowOverlayView(context: Context) : View(context) {

    private var boardRect: Rect? = null
    private var bestMoveUci: String? = null
    private var playingWhite: Boolean = true
    private var showBoardOutline: Boolean = false

    private val squareHighlightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(85, 16, 185, 129)
        style = Paint.Style.FILL
    }

    private val targetHighlightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(115, 52, 211, 153)
        style = Paint.Style.FILL
    }

    private val arrowLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(230, 16, 185, 129)
        style = Paint.Style.STROKE
        strokeWidth = 18f
        strokeCap = Paint.Cap.ROUND
    }

    private val arrowHeadPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(245, 16, 185, 129)
        style = Paint.Style.FILL
    }

    private val outlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(120, 16, 185, 129)
        style = Paint.Style.STROKE
        strokeWidth = 3f
    }

    fun updateOverlay(rect: Rect?, moveUci: String?, isWhite: Boolean, outline: Boolean = false) {
        boardRect = rect
        bestMoveUci = moveUci
        playingWhite = isWhite
        showBoardOutline = outline
        postInvalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val rect = boardRect ?: return

        if (showBoardOutline) {
            canvas.drawRect(rect, outlinePaint)
        }

        val uci = bestMoveUci ?: return
        if (uci.length < 4) return

        val fromCol = uci[0] - 'a'
        val fromRow = '8' - uci[1]
        val toCol = uci[2] - 'a'
        val toRow = '8' - uci[3]
        if (fromCol !in 0..7 || fromRow !in 0..7 || toCol !in 0..7 || toRow !in 0..7) return

        val sFromCol = if (playingWhite) fromCol else 7 - fromCol
        val sFromRow = if (playingWhite) fromRow else 7 - fromRow
        val sToCol = if (playingWhite) toCol else 7 - toCol
        val sToRow = if (playingWhite) toRow else 7 - toRow

        val sqW = rect.width() / 8f
        val sqH = rect.height() / 8f

        val fromRect = RectF(
            rect.left + sFromCol * sqW,
            rect.top + sFromRow * sqH,
            rect.left + (sFromCol + 1) * sqW,
            rect.top + (sFromRow + 1) * sqH
        )
        val toRect = RectF(
            rect.left + sToCol * sqW,
            rect.top + sToRow * sqH,
            rect.left + (sToCol + 1) * sqW,
            rect.top + (sToRow + 1) * sqH
        )

        canvas.drawRect(fromRect, squareHighlightPaint)
        canvas.drawRect(toRect, targetHighlightPaint)

        val startX = fromRect.centerX()
        val startY = fromRect.centerY()
        val endX = toRect.centerX()
        val endY = toRect.centerY()

        val angle = atan2((endY - startY).toDouble(), (endX - startX).toDouble())
        val headLen = (sqW * 0.42f).coerceIn(24f, 48f)
        val lineEndX = endX - (headLen * 0.65 * cos(angle)).toFloat()
        val lineEndY = endY - (headLen * 0.65 * sin(angle)).toFloat()

        arrowLinePaint.strokeWidth = (sqW * 0.18f).coerceIn(10f, 22f)
        canvas.drawLine(startX, startY, lineEndX, lineEndY, arrowLinePaint)

        val p1x = endX - (headLen * cos(angle - Math.PI / 6)).toFloat()
        val p1y = endY - (headLen * sin(angle - Math.PI / 6)).toFloat()
        val p2x = endX - (headLen * cos(angle + Math.PI / 6)).toFloat()
        val p2y = endY - (headLen * sin(angle + Math.PI / 6)).toFloat()

        val path = Path().apply {
            moveTo(endX, endY)
            lineTo(p1x, p1y)
            lineTo(p2x, p2y)
            close()
        }
        canvas.drawPath(path, arrowHeadPaint)
    }
}
