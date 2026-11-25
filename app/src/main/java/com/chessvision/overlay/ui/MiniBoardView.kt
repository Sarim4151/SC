package com.chessvision.overlay.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import com.chessvision.overlay.engine.ChessGameState
import com.chessvision.overlay.engine.ChessMove
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

/**
 * Compact interactive 8x8 floating chessboard for Manual Mode.
 * Works on ANY app (including FLAG_SECURE screens) with 100% accuracy.
 */
class MiniBoardView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private var boardChars = CharArray(64) { '.' }
    private var playingWhite = true
    private var bestMoveUci: String? = null
    private var selectedSq: Int = -1
    private var legalFromSelected: List<ChessMove> = emptyList()
    private var currentStateRef: ChessGameState? = null
    var onMovePlayed: ((ChessMove) -> Unit)? = null

    private val lightSqPaint = Paint().apply { color = Color.parseColor("#E2E8F0") }
    private val darkSqPaint = Paint().apply { color = Color.parseColor("#475569") }
    private val selectPaint = Paint().apply { color = Color.argb(145, 250, 204, 21) }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(170, 16, 185, 129) }

    private val whitePiecePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textAlign = Paint.Align.CENTER
        setShadowLayer(3f, 0f, 1f, Color.BLACK)
    }
    private val blackPiecePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#0F172A")
        textAlign = Paint.Align.CENTER
        setShadowLayer(2f, 0f, 0f, Color.WHITE)
    }
    private val arrowLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(215, 16, 185, 129)
        style = Paint.Style.STROKE
        strokeWidth = 7f
        strokeCap = Paint.Cap.ROUND
    }
    private val arrowHeadPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(235, 16, 185, 129)
        style = Paint.Style.FILL
    }

    fun updateBoard(state: ChessGameState, isWhiteBottom: Boolean, recommendedUci: String?) {
        currentStateRef = state
        state.board.copyInto(boardChars)
        playingWhite = isWhiteBottom
        bestMoveUci = recommendedUci
        selectedSq = -1
        legalFromSelected = emptyList()
        postInvalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val sqW = width / 8f
        val sqH = height / 8f
        if (sqW <= 0f || sqH <= 0f) return

        val textSize = sqH * 0.74f
        whitePiecePaint.textSize = textSize
        blackPiecePaint.textSize = textSize
        val textOffset = (whitePiecePaint.descent() + whitePiecePaint.ascent()) / 2f

        for (sr in 0 until 8) {
            for (sc in 0 until 8) {
                val br = if (playingWhite) sr else 7 - sr
                val bc = if (playingWhite) sc else 7 - sc
                val sqIdx = br * 8 + bc
                val left = sc * sqW
                val top = sr * sqH

                val isLight = (br + bc) % 2 == 0
                canvas.drawRect(left, top, left + sqW, top + sqH, if (isLight) lightSqPaint else darkSqPaint)

                if (sqIdx == selectedSq) {
                    canvas.drawRect(left, top, left + sqW, top + sqH, selectPaint)
                }

                val p = boardChars[sqIdx]
                if (p != '.') {
                    val sym = pieceSymbol(p)
                    val paint = if (p in 'A'..'Z') whitePiecePaint else blackPiecePaint
                    canvas.drawText(sym, left + sqW / 2f, top + sqH / 2f - textOffset, paint)
                }
            }
        }

        // Draw legal destination dots
        for (m in legalFromSelected) {
            val sr = if (playingWhite) m.toRow else 7 - m.toRow
            val sc = if (playingWhite) m.toCol else 7 - m.toCol
            canvas.drawCircle(sc * sqW + sqW / 2f, sr * sqH + sqH / 2f, sqW * 0.18f, dotPaint)
        }

        // Draw best move arrow on mini-board
        val uci = bestMoveUci
        if (uci != null && uci.length >= 4) {
            val fc = uci[0] - 'a'; val fr = '8' - uci[1]
            val tc = uci[2] - 'a'; val tr = '8' - uci[3]
            if (fc in 0..7 && fr in 0..7 && tc in 0..7 && tr in 0..7) {
                val sfc = if (playingWhite) fc else 7 - fc
                val sfr = if (playingWhite) fr else 7 - fr
                val stc = if (playingWhite) tc else 7 - tc
                val str = if (playingWhite) tr else 7 - tr
                val sx = sfc * sqW + sqW / 2f; val sy = sfr * sqH + sqH / 2f
                val ex = stc * sqW + sqW / 2f; val ey = str * sqH + sqH / 2f
                val angle = atan2((ey - sy).toDouble(), (ex - sx).toDouble())
                val headLen = (sqW * 0.36f).coerceIn(10f, 22f)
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
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.action != MotionEvent.ACTION_DOWN) return true
        val state = currentStateRef ?: return true
        val sc = (event.x / (width / 8f)).toInt().coerceIn(0, 7)
        val sr = (event.y / (height / 8f)).toInt().coerceIn(0, 7)
        val br = if (playingWhite) sr else 7 - sr
        val bc = if (playingWhite) sc else 7 - sc
        val sqIdx = br * 8 + bc

        // Check if user tapped a legal destination for the currently selected piece
        val matched = legalFromSelected.firstOrNull { it.toRow == br && it.toCol == bc }
        if (matched != null) {
            selectedSq = -1
            legalFromSelected = emptyList()
            onMovePlayed?.invoke(matched)
            return true
        }

        // Otherwise select a piece belonging to the side whose turn it is
        val allLegal = state.generateLegalMoves()
        val fromHere = allLegal.filter { it.fromRow == br && it.fromCol == bc }
        if (fromHere.isNotEmpty()) {
            selectedSq = sqIdx
            legalFromSelected = fromHere
        } else {
            selectedSq = -1
            legalFromSelected = emptyList()
        }
        invalidate()
        return true
    }

    private fun pieceSymbol(p: Char): String = when (p) {
        'K' -> "\u2654"; 'Q' -> "\u2655"; 'R' -> "\u2656"; 'B' -> "\u2657"; 'N' -> "\u2658"; 'P' -> "\u2659"
        'k' -> "\u265A"; 'q' -> "\u265B"; 'r' -> "\u265C"; 'b' -> "\u265D"; 'n' -> "\u265E"; 'p' -> "\u265F"
        else -> ""
    }
}
