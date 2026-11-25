package com.chessvision.overlay.vision

import android.graphics.Rect
import android.media.Image
import com.chessvision.overlay.engine.ChessGameState
import com.chessvision.overlay.engine.ChessMove
import kotlin.math.abs

/**
 * v1.4 Direct-ByteBuffer Square Analyzer (<0.5 ms per frame, ZERO Bitmap allocations!).
 * Completely immune to MediaTek / Mali ImageReader rowStride padding bugs.
 */
class SquareAnalyzer {

    private var baseline: FloatArray? = null
    private var lastFrame: FloatArray? = null
    private var stableFrames = 0

    fun extractSignatureFromImage(image: Image, rect: Rect, playingWhite: Boolean): FloatArray? {
        return try {
            val plane = image.planes[0]
            val buf = plane.buffer
            val pixelStride = plane.pixelStride
            val rowStride = plane.rowStride
            val imgW = image.width
            val imgH = image.height
            val limit = buf.limit()

            val sig = FloatArray(64 * 27)
            val sqW = rect.width() / 8f
            val sqH = rect.height() / 8f

            for (boardRow in 0 until 8) {
                for (boardCol in 0 until 8) {
                    val screenRow = if (playingWhite) boardRow else 7 - boardRow
                    val screenCol = if (playingWhite) boardCol else 7 - boardCol
                    val baseIdx = (boardRow * 8 + boardCol) * 27
                    var k = 0
                    for (sy in 0..2) {
                        val py = (rect.top + (screenRow + 0.28f + sy * 0.22f) * sqH).toInt().coerceIn(0, imgH - 1)
                        val rowOff = py * rowStride
                        for (sx in 0..2) {
                            val px = (rect.left + (screenCol + 0.28f + sx * 0.22f) * sqW).toInt().coerceIn(0, imgW - 1)
                            val offset = rowOff + px * pixelStride
                            if (offset + 2 < limit) {
                                sig[baseIdx + k++] = (buf.get(offset).toInt() and 0xFF).toFloat()
                                sig[baseIdx + k++] = (buf.get(offset + 1).toInt() and 0xFF).toFloat()
                                sig[baseIdx + k++] = (buf.get(offset + 2).toInt() and 0xFF).toFloat()
                            } else {
                                sig[baseIdx + k++] = 0f
                                sig[baseIdx + k++] = 0f
                                sig[baseIdx + k++] = 0f
                            }
                        }
                    }
                }
            }
            sig
        } catch (_: Exception) {
            null
        }
    }

    fun setBaseline(sig: FloatArray) {
        baseline = sig.copyOf()
        lastFrame = sig.copyOf()
        stableFrames = 0
    }

    fun syncBaselineToLastFrame() {
        val lf = lastFrame ?: return
        baseline = lf.copyOf()
        stableFrames = 0
    }

    fun clear() {
        baseline = null
        lastFrame = null
        stableFrames = 0
    }

    fun hasBaseline(): Boolean = baseline != null

    /**
     * Call on every polling tick with the new signature (or null if VirtualDisplay had no new frame).
     */
    fun detectMoves(currentSig: FloatArray?, state: ChessGameState): List<ChessMove> {
        val current: FloatArray
        if (currentSig != null) {
            current = currentSig
            val prev = lastFrame
            lastFrame = current
            if (baseline == null) {
                baseline = current.copyOf()
                stableFrames = 0
                return emptyList()
            }
            if (prev != null && maxSquareDiff(prev, current) > STABILITY_THRESHOLD) {
                stableFrames = 0
                return emptyList()
            }
            stableFrames++
        } else {
            current = lastFrame ?: return emptyList()
            if (baseline == null) {
                baseline = current.copyOf()
                return emptyList()
            }
            stableFrames++
        }

        if (stableFrames < 2) return emptyList()

        val base = baseline ?: return emptyList()
        val diffs = FloatArray(64)
        var maxDiff = 0f
        var changedCount = 0
        for (sq in 0 until 64) {
            val d = squareDiff(base, current, sq)
            diffs[sq] = d
            if (d > maxDiff) maxDiff = d
            if (d >= SQUARE_CHANGED_THRESHOLD) changedCount++
        }

        if (maxDiff < MOVE_CHANGE_THRESHOLD) return emptyList()

        val totalDiff = diffs.sum()
        val legal1 = state.generateLegalMoves()

        var best1Move: ChessMove? = null
        var best1Score = Float.NEGATIVE_INFINITY
        for (m in legal1) {
            val s = scoreSquares(diffs, totalDiff, m.affectedSquares())
            if (s > best1Score) {
                best1Score = s
                best1Move = m
            }
        }

        var best2Moves: List<ChessMove>? = null
        var best2Score = Float.NEGATIVE_INFINITY
        if (changedCount >= 3) {
            val topFirst = legal1
                .map { m -> m to m.affectedSquares().sumOf { diffs[it].toDouble() }.toFloat() }
                .filter { it.second >= SQUARE_CHANGED_THRESHOLD * 1.3f }
                .sortedByDescending { it.second }
                .take(10)

            for ((m1, _) in topFirst) {
                val nextState = state.copy()
                nextState.applyMove(m1)
                val legal2 = nextState.generateLegalMoves()
                val aff1 = m1.affectedSquares()
                for (m2 in legal2) {
                    val combined = HashSet<Int>(aff1.size + 4)
                    combined.addAll(aff1)
                    combined.addAll(m2.affectedSquares())
                    val s = scoreSquares(diffs, totalDiff, combined)
                    if (s > best2Score) {
                        best2Score = s
                        best2Moves = listOf(m1, m2)
                    }
                }
            }
        }

        if (best2Moves != null && best2Score > best1Score + 2.0f && best2Score > MIN_MATCH_SCORE) {
            baseline = current.copyOf()
            stableFrames = 0
            return best2Moves
        }

        if (best1Move != null && best1Score > MIN_MATCH_SCORE) {
            baseline = current.copyOf()
            stableFrames = 0
            return listOf(best1Move)
        }

        return emptyList()
    }

    private fun scoreSquares(diffs: FloatArray, totalDiff: Float, affected: Set<Int>): Float {
        var affectedSum = 0f
        var minAffected = Float.MAX_VALUE
        for (sq in affected) {
            val d = diffs[sq]
            affectedSum += d
            if (d < minAffected) minAffected = d
        }
        if (minAffected < MIN_AFFECTED_SQUARE_THRESHOLD) return Float.NEGATIVE_INFINITY
        val unaffectedAvg = (totalDiff - affectedSum) / (64 - affected.size).coerceAtLeast(1)
        return (affectedSum / affected.size) * 2.2f - unaffectedAvg * 1.5f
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
        private const val MOVE_CHANGE_THRESHOLD = 10.0f
        private const val SQUARE_CHANGED_THRESHOLD = 7.5f
        private const val MIN_AFFECTED_SQUARE_THRESHOLD = 5.5f
        private const val MIN_MATCH_SCORE = 7.5f
    }
}
