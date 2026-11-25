package com.chessvision.overlay.vision

import android.graphics.Rect
import android.media.Image
import com.chessvision.overlay.engine.ChessGameState
import com.chessvision.overlay.engine.ChessMove
import kotlin.math.abs
import kotlin.math.sqrt

data class SquarePatch(
    val edges: FloatArray,
    val edgeEnergy: Float,
    val fgR: Float,
    val fgG: Float,
    val fgB: Float,
    val thumb: FloatArray
)

data class BoardSnapshot(val squares: Array<SquarePatch>)

class PieceTemplateRecognizer {

    private val pieceChars = charArrayOf('.', 'P', 'N', 'B', 'R', 'Q', 'K', 'p', 'n', 'b', 'r', 'q', 'k')
    private val templateEdges = Array<FloatArray?>(13) { null }
    private val templateFgR = FloatArray(13)
    private val templateFgG = FloatArray(13)
    private val templateFgB = FloatArray(13)
    private var emptyEdgeThreshold = 14f

    @Volatile var isTrained = false
        private set

    fun charToClass(ch: Char): Int = pieceChars.indexOf(ch).coerceAtLeast(0)

    fun extractSnapshot(image: Image, rect: Rect, playingWhite: Boolean): BoardSnapshot? {
        return try {
            val plane = image.planes[0]
            val buf = plane.buffer
            val pixelStride = plane.pixelStride
            val rowStride = plane.rowStride
            val imgW = image.width
            val imgH = image.height
            val limit = buf.limit()

            val sqW = rect.width() / 8f
            val sqH = rect.height() / 8f
            val luma = FloatArray(GRID * GRID)
            val rArr = FloatArray(GRID * GRID)
            val gArr = FloatArray(GRID * GRID)
            val bArr = FloatArray(GRID * GRID)

            val patches = Array(64) { idx ->
                val boardRow = idx / 8
                val boardCol = idx % 8
                val screenRow = if (playingWhite) boardRow else 7 - boardRow
                val screenCol = if (playingWhite) boardCol else 7 - boardCol

                for (gy in 0 until GRID) {
                    val fy = 0.12f + (gy / (GRID - 1f)) * 0.76f
                    val py = (rect.top + (screenRow + fy) * sqH).toInt().coerceIn(0, imgH - 1)
                    val rowOff = py * rowStride
                    for (gx in 0 until GRID) {
                        val fx = 0.12f + (gx / (GRID - 1f)) * 0.76f
                        val px = (rect.left + (screenCol + fx) * sqW).toInt().coerceIn(0, imgW - 1)
                        val off = rowOff + px * pixelStride
                        val r: Float; val g: Float; val b: Float
                        if (off + 2 < limit) {
                            r = (buf.get(off).toInt() and 0xFF).toFloat()
                            g = (buf.get(off + 1).toInt() and 0xFF).toFloat()
                            b = (buf.get(off + 2).toInt() and 0xFF).toFloat()
                        } else { r = 0f; g = 0f; b = 0f }
                        val k = gy * GRID + gx
                        rArr[k] = r; gArr[k] = g; bArr[k] = b
                        luma[k] = 0.299f * r + 0.587f * g + 0.114f * b
                    }
                }

                val edges = FloatArray(INNER * INNER)
                var edgeSum = 0f; var maxE = 1f
                for (y in 1 until GRID - 1) {
                    for (x in 1 until GRID - 1) {
                        val mag = abs(luma[y * GRID + (x + 1)] - luma[y * GRID + (x - 1)]) +
                                  abs(luma[(y + 1) * GRID + x] - luma[(y - 1) * GRID + x])
                        edges[(y - 1) * INNER + (x - 1)] = mag
                        edgeSum += mag
                        if (mag > maxE) maxE = mag
                    }
                }
                val edgeEnergy = edgeSum / (INNER * INNER)
                val fgThresh = maxE * 0.35f
                var wSum = 0.001f; var fr = 0f; var fg = 0f; var fb = 0f
                for (y in 1 until GRID - 1) {
                    for (x in 1 until GRID - 1) {
                        val mag = edges[(y - 1) * INNER + (x - 1)]
                        if (mag >= fgThresh) {
                            val k = y * GRID + x
                            fr += rArr[k] * mag; fg += gArr[k] * mag; fb += bArr[k] * mag; wSum += mag
                        }
                    }
                }

                val thumb = FloatArray(9); var tk = 0
                for (ty in intArrayOf(4, 8, 11)) for (tx in intArrayOf(4, 8, 11)) thumb[tk++] = luma[ty * GRID + tx]
                SquarePatch(edges, edgeEnergy, fr / wSum, fg / wSum, fb / wSum, thumb)
            }
            BoardSnapshot(patches)
        } catch (_: Exception) { null }
    }

    fun learnFromStartingPosition(snap: BoardSnapshot) {
        val startState = ChessGameState()
        val sums = Array(13) { FloatArray(INNER * INNER) }
        val rSums = FloatArray(13); val gSums = FloatArray(13); val bSums = FloatArray(13)
        val counts = IntArray(13)
        var maxEmptyEnergy = 0f; var minPieceEnergy = Float.MAX_VALUE

        for (sq in 0 until 64) {
            val cls = charToClass(startState.board[sq])
            val patch = snap.squares[sq]
            counts[cls]++
            for (i in 0 until INNER * INNER) sums[cls][i] += patch.edges[i]
            rSums[cls] += patch.fgR; gSums[cls] += patch.fgG; bSums[cls] += patch.fgB
            if (cls == 0) { if (patch.edgeEnergy > maxEmptyEnergy) maxEmptyEnergy = patch.edgeEnergy }
            else { if (patch.edgeEnergy < minPieceEnergy) minPieceEnergy = patch.edgeEnergy }
        }

        for (cls in 1..12) {
            val c = counts[cls].coerceAtLeast(1)
            templateEdges[cls] = FloatArray(INNER * INNER) { i -> sums[cls][i] / c }
            templateFgR[cls] = rSums[cls] / c; templateFgG[cls] = gSums[cls] / c; templateFgB[cls] = bSums[cls] / c
        }
        emptyEdgeThreshold = if (minPieceEnergy > maxEmptyEnergy + 2f) maxEmptyEnergy * 0.65f + minPieceEnergy * 0.35f else (maxEmptyEnergy + minPieceEnergy) * 0.5f
        isTrained = true
    }

    fun scoreAllSquares(snap: BoardSnapshot): Array<FloatArray> {
        return Array(64) { sq ->
            val patch = snap.squares[sq]
            val scores = FloatArray(13)
            val isLikelyEmpty = patch.edgeEnergy < emptyEdgeThreshold
            val emptyMargin = (emptyEdgeThreshold - patch.edgeEnergy) / emptyEdgeThreshold.coerceAtLeast(5f)
            scores[0] = if (isLikelyEmpty) 0.95f + emptyMargin.coerceIn(0f, 0.3f) else -0.8f
            for (cls in 1..12) {
                val tmpl = templateEdges[cls] ?: continue
                val ncc = zncc(patch.edges, tmpl)
                val colorDist = (abs(patch.fgR - templateFgR[cls]) + abs(patch.fgG - templateFgG[cls]) + abs(patch.fgB - templateFgB[cls])) / (3f * 255f)
                scores[cls] = ncc * 0.85f - colorDist * 0.95f + if (isLikelyEmpty) -0.9f else 0.15f
            }
            scores
        }
    }

    fun recognizeFullBoard(snap: BoardSnapshot): CharArray {
        val scores = scoreAllSquares(snap)
        return CharArray(64) { sq ->
            var bestCls = 0
            for (c in 1..12) if (scores[sq][c] > scores[sq][bestCls]) bestCls = c
            pieceChars[bestCls]
        }
    }

    fun resolveBoardUpdate(snap: BoardSnapshot, currentState: ChessGameState, playingWhite: Boolean): BoardUpdateResult {
        if (!isTrained) return BoardUpdateResult.NoChange
        val scores = scoreAllSquares(snap)
        val currentScore = scoreBoard(currentState.board, scores)

        val legal1 = currentState.generateLegalMoves()
        var best1Move: ChessMove? = null; var best1Score = Float.NEGATIVE_INFINITY
        val scored1 = ArrayList<Pair<ChessMove, Float>>(legal1.size)

        for (m in legal1) {
            val next = currentState.copy(); next.applyMove(m)
            val s = scoreBoard(next.board, scores)
            scored1.add(m to s)
            if (s > best1Score) { best1Score = s; best1Move = m }
        }

        var best2Moves: List<ChessMove>? = null; var best2Score = Float.NEGATIVE_INFINITY
        for ((m1, _) in scored1.sortedByDescending { it.second }.take(12)) {
            val s1 = currentState.copy(); s1.applyMove(m1)
            for (m2 in s1.generateLegalMoves()) {
                val s2 = s1.copy(); s2.applyMove(m2)
                val sc = scoreBoard(s2.board, scores)
                if (sc > best2Score) { best2Score = sc; best2Moves = listOf(m1, m2) }
            }
        }

        if (best2Moves != null && best2Score > currentScore + 1.2f && best2Score > best1Score + 0.65f) return BoardUpdateResult.Moves(best2Moves)
        if (best1Move != null && best1Score > currentScore + 0.85f) return BoardUpdateResult.Moves(listOf(best1Move))

        val directBoard = recognizeFullBoard(snap)
        val directScore = scoreBoard(directBoard, scores)
        val diffSquares = (0 until 64).count { directBoard[it] != currentState.board[it] }
        if (diffSquares >= 2 && directScore > currentScore + 2.8f && directBoard.count { it == 'K' } == 1 && directBoard.count { it == 'k' } == 1) {
            return BoardUpdateResult.FullResync(directBoard, playingWhite)
        }
        return BoardUpdateResult.NoChange
    }

    fun maxMotion(a: BoardSnapshot, b: BoardSnapshot): Float {
        var maxD = 0f
        for (sq in 0 until 64) {
            var sum = 0f
            for (i in 0 until 9) sum += abs(a.squares[sq].thumb[i] - b.squares[sq].thumb[i])
            val d = sum / 9f; if (d > maxD) maxD = d
        }
        return maxD
    }

    private fun scoreBoard(board: CharArray, scores: Array<FloatArray>): Float {
        var sum = 0f; for (sq in 0 until 64) sum += scores[sq][charToClass(board[sq])]; return sum
    }

    private fun zncc(a: FloatArray, b: FloatArray): Float {
        val n = a.size; var mA = 0f; var mB = 0f
        for (i in 0 until n) { mA += a[i]; mB += b[i] }
        mA /= n; mB /= n
        var num = 0f; var dA = 0f; var dB = 0f
        for (i in 0 until n) { val da = a[i] - mA; val db = b[i] - mB; num += da * db; dA += da * da; dB += db * db }
        val denom = sqrt((dA * dB).toDouble()).toFloat()
        return if (denom > 1e-4f) num / denom else 0f
    }

    companion object { private const val GRID = 16; private const val INNER = 14 }
}

sealed class BoardUpdateResult {
    object NoChange : BoardUpdateResult()
    data class Moves(val moves: List<ChessMove>) : BoardUpdateResult()
    data class FullResync(val board: CharArray, val nextWhiteToMove: Boolean) : BoardUpdateResult()
}
