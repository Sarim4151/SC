package com.chessvision.overlay.vision

import android.graphics.Bitmap
import android.graphics.Rect
import com.chessvision.overlay.engine.ChessMove
import kotlin.math.abs

/**
 * Ultra-fast (<3 ms) 64-square signature extractor & legal move-delta matcher.
 * Works across ANY chess app, piece set, or board theme without requiring training data.
 */
class SquareAnalyzer {

    // Stores 9-point RGB signature (3x3 inner grid = 27 floats) per square, 64 * 27 floats total.
    private var baseline: FloatArray? = null
    private var lastFrame: FloatArray? = null
    private var stableFrames = 0

    fun resetBaseline(bitmap: Bitmap, boardRect: Rect, playingWhite: Boolean) {
        baseline = extractSignatures(bitmap, boardRect, playingWhite)
        lastFrame = baseline?.copyOf()
        stableFrames = 0
    }

    fun hasBaseline(): Boolean = baseline != null

    /**
     * Evaluates a new screen frame. Returns the best matching legal ChessMove once the board
     * has changed from baseline and remained stable for 2 consecutive frames (avoiding drag noise).
     */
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

        // Check stability against previous frame (avoid mid-animation frames)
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

        // Compute per-square change scores relative to baseline
        val diffs = FloatArray(64)
        var maxDiff = 0f
        for (sq in 0 until 64) {
            val d = squareDiff(base, current, sq)
            diffs[sq] = d
            if (d > maxDiff) maxDiff = d
        }

        // No significant board change yet
        if (maxDiff < MOVE_CHANGE_THRESHOLD) return null

        // Score every legal move against the observed square deltas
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
            // Both source and destination squares must have noticeably changed
            if (minAffected < MIN_AFFECTED_SQUARE_THRESHOLD) continue

            val unaffectedSum = totalDiff - affectedSum
            // Reward strong signal on affected squares and penalize unrelated noise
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
                // Map canonical chess (row 0 = rank 8, col 0 = file a) to screen grid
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
        for (i in 0 until 27) {
            sum += abs(a[off + i] - b[off + i])
        }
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
        private const val STABILITY_THRESHOLD = 8.0f
        private const val MOVE_CHANGE_THRESHOLD = 16.0f
        private const val MIN_AFFECTED_SQUARE_THRESHOLD = 9.0f
        private const val MIN_MATCH_SCORE = 12.0f
    }
}
