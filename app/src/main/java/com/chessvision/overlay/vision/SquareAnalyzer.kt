package com.chessvision.overlay.vision

import android.graphics.Bitmap
import android.graphics.Rect
import com.chessvision.overlay.engine.ChessMove
import kotlin.math.abs

/**
 * Ultra-fast (<3 ms) 64-square signature extractor & legal move-delta matcher.
 * Tuned for both bright and dark/low-contrast chess themes.
 */
class SquareAnalyzer {

    private var baseline: FloatArray? = null
    private var lastFrame: FloatArray? = null
    private var stableFrames = 0

    fun resetBaseline(bitmap: Bitmap, boardRect: Rect, playingWhite: Boolean) {
        baseline = extractSignatures(bitmap, boardRect, playingWhite)
        lastFrame = baseline?.copyOf()
        stableFrames = 0
    }

    fun hasBaseline(): Boolean = baseline != null

    fun detectMove(
        bitmap: Bitmap,
        boardRect: Rect,
        playingWhite: Boolean,
        legalMoves: List<ChessMove>
    ): ChessMove? {
        val current = extractSignatures(bitmap, boardRect, playingWhite)
        val base = baseline
        if (base == null) {
            baseline = current
            lastFrame = current.copyOf()
            return null
        }

        val prev = lastFrame
        lastFrame = current
        if (prev != null) {
            val frameMotion = maxSquareDiff(prev, current)
            if (frameMotion > STABILITY_THRESHOLD) {
                stableFrames = 0
                return null
            }
        }
        stableFrames++
        if (stableFrames < 2) return null

        val diffs = FloatArray(64)
        var maxDiff = 0f
        for (sq in 0 until 64) {
            val d = squareDiff(base, current, sq)
            diffs[sq] = d
            if (d > maxDiff) maxDiff = d
        }

        if (maxDiff < MOVE_CHANGE_THRESHOLD) return null

        var bestMove: ChessMove? = null
        var bestScore = Float.NEGATIVE_INFINITY
        val totalDiff = diffs.sum()

        for (move in legalMoves) {
            val affected = move.affectedSquares()
            var affectedSum = 0f
            var minAffected = Float.MAX_VALUE
            for (sq in affected) {
                val d = diffs[sq]
                affectedSum += d
                if (d < minAffected) minAffected = d
            }
            if (minAffected < MIN_AFFECTED_SQUARE_THRESHOLD) continue

            val unaffectedSum = totalDiff - affectedSum
            val score = (affectedSum / affected.size) * 2.2f - (unaffectedSum / (64 - affected.size))
            if (score > bestScore) {
                bestScore = score
                bestMove = move
            }
        }

        if (bestMove != null && bestScore > MIN_MATCH_SCORE) {
            baseline = current.copyOf()
            stableFrames = 0
            return bestMove
        }
        return null
    }

    private fun extractSignatures(bitmap: Bitmap, rect: Rect, playingWhite: Boolean): FloatArray {
        val sig = FloatArray(64 * 27)
        val sqW = rect.width() / 8f
        val sqH = rect.height() / 8f
        val bw = bitmap.width
        val bh = bitmap.height

        for (boardRow in 0 until 8) {
            for (boardCol in 0 until 8) {
                val screenRow = if (playingWhite) boardRow else 7 - boardRow
                val screenCol = if (playingWhite) boardCol else 7 - boardCol

                val baseIdx = (boardRow * 8 + boardCol) * 27
                var k = 0
                for (sy in 0..2) {
                    val fy = 0.25f + sy * 0.25f
                    val py = (rect.top + (screenRow + fy) * sqH).toInt().coerceIn(0, bh - 1)
                    for (sx in 0..2) {
                        val fx = 0.25f + sx * 0.25f
                        val px = (rect.left + (screenCol + fx) * sqW).toInt().coerceIn(0, bw - 1)
                        val c = bitmap.getPixel(px, py)
                        sig[baseIdx + k++] = ((c shr 16) and 0xFF).toFloat()
                        sig[baseIdx + k++] = ((c shr 8) and 0xFF).toFloat()
                        sig[baseIdx + k++] = (c and 0xFF).toFloat()
                    }
                }
            }
        }
        return sig
    }

    private fun squareDiff(a: FloatArray, b: FloatArray, sq: Int): Float {
        val off = sq * 27
        var sum = 0f
        for (i in 0 until 27) sum += abs(a[off + i] - b[off + i])
        return sum / 27f
    }

    private fun maxSquareDiff(a: FloatArray, b: FloatArray): Float {
        var maxD = 0f
        for (sq in 0 until 64) {
            val d = squareDiff(a, b, sq)
            if (d > maxD) maxD = d
        }
        return maxD
    }

    companion object {
        private const val STABILITY_THRESHOLD = 9.0f
        private const val MOVE_CHANGE_THRESHOLD = 11.0f
        private const val MIN_AFFECTED_SQUARE_THRESHOLD = 6.0f
        private const val MIN_MATCH_SCORE = 8.0f
    }
}
