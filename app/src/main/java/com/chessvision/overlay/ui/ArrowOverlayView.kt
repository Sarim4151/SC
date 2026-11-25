package com.chessvision.overlay.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.view.View
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin

/**
 * v4.0 Pro Overlay Canvas:
 * - GREEN arrow = #1 Best Move
 * - BLUE arrow = #2 Backup Move
 * - ORANGE-RED dashed arrow = Opponent's Predicted Best Reply
 * - Sleek vertical Win-Probability Evaluation Bar along the left edge of the board!
 */
class ArrowOverlayView(context: Context) : View(context) {

    private var boardRect: Rect? = null
    private var bestMoveUci: String? = null
    private var altMoveUci: String? = null
    private var oppReplyUci: String? = null
    private var cpWhite: Int = 0
    private var playingWhite: Boolean = true
    private var showExtras: Boolean = true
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
        color = Color.argb(225, 16, 185, 129); style = Paint.Style.STROKE; strokeWidth = 14f; strokeCap = Paint.Cap.ROUND
    }
    private val arrowHeadPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(245, 16, 185, 129); style = Paint.Style.FILL
    }
    private val altLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(145, 56, 189, 248); style = Paint.Style.STROKE; strokeWidth = 9f; strokeCap = Paint.Cap.ROUND
    }
    private val altHeadPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(175, 56, 189, 248); style = Paint.Style.FILL
    }
    private val oppLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(185, 249, 115, 22); style = Paint.Style.STROKE; strokeWidth = 9f
        strokeCap = Paint.Cap.ROUND; pathEffect = DashPathEffect(floatArrayOf(18f, 12f), 0f)
    }
    private val oppHeadPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(210, 249, 115, 22); style = Paint.Style.FILL
    }
    private val barDarkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(215, 15, 23, 42); style = Paint.Style.FILL
    }
    private val barLightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(235, 241, 245, 249); style = Paint.Style.FILL
    }
    private val barBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(180, 16, 185, 129); style = Paint.Style.STROKE; strokeWidth = 2f
    }

    fun setHiddenForCapture(hidden: Boolean) {
        hiddenForCleanCapture = hidden
        postInvalidate()
    }

    fun updateOverlay(
        rect: Rect?,
        moveUci: String?,
        isWhite: Boolean,
        altUci: String? = null,
        oppUci: String? = null,
        evalCpWhite: Int = 0,
        extras: Boolean = true
    ) {
        boardRect = rect; bestMoveUci = moveUci; altMoveUci = altUci; oppReplyUci = oppUci
        cpWhite = evalCpWhite; playingWhite = isWhite; showExtras = extras; hiddenForCleanCapture = false
        postInvalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (hiddenForCleanCapture) return
        val rect = boardRect ?: return

        if (showExtras) {
            drawEvalBar(canvas, rect)
            altMoveUci?.let { alt -> if (alt != bestMoveUci) drawMoveArrow(canvas, rect, alt, styleType = 1) }
            oppReplyUci?.let { opp -> if (opp != bestMoveUci) drawMoveArrow(canvas, rect, opp, styleType = 2) }
        }
        bestMoveUci?.let { best -> drawMoveArrow(canvas, rect, best, styleType = 0) }
    }

    private fun drawEvalBar(canvas: Canvas, rect: Rect) {
        val barW = 12f
        val barLeft = (rect.left - barW - 4f).coerceAtLeast(2f)
        val barRect = RectF(barLeft, rect.top.toFloat(), barLeft + barW, rect.bottom.toFloat())
        // Sigmoid win probability for White: 0.05..0.95
        val whiteWinProb = (1.0 / (1.0 + exp(-cpWhite / 400.0))).toFloat().coerceIn(0.05f, 0.95f)
        val bottomFillFraction = if (playingWhite) whiteWinProb else (1f - whiteWinProb)
        val splitY = barRect.bottom - barRect.height() * bottomFillFraction

        val topPaint = if (playingWhite) barDarkPaint else barLightPaint
        val bottomPaint = if (playingWhite) barLightPaint else barDarkPaint
        canvas.drawRect(barRect.left, barRect.top, barRect.right, splitY, topPaint)
        canvas.drawRect(barRect.left, splitY, barRect.right, barRect.bottom, bottomPaint)
        canvas.drawRect(barRect, barBorderPaint)
    }

    // styleType: 0 = primary green, 1 = alt blue, 2 = opp orange-red dashed
    private fun drawMoveArrow(canvas: Canvas, rect: Rect, uci: String, styleType: Int) {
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

        if (styleType == 0) {
            canvas.drawRect(fromRect, fromBorderPaint)
            canvas.drawRect(toRect, toBorderPaint)
        }

        val sx = fromRect.centerX(); val sy = fromRect.centerY()
        val ex = toRect.centerX(); val ey = toRect.centerY()
        val angle = atan2((ey - sy).toDouble(), (ex - sx).toDouble())
        val headLen = (sqW * if (styleType == 0) 0.40f else 0.30f).coerceIn(18f, 44f)

        val lineP = when (styleType) { 0 -> arrowLinePaint; 1 -> altLinePaint; else -> oppLinePaint }
        val headP = when (styleType) { 0 -> arrowHeadPaint; 1 -> altHeadPaint; else -> oppHeadPaint }
        lineP.strokeWidth = (sqW * if (styleType == 0) 0.14f else 0.09f).coerceIn(7f, 18f)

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
