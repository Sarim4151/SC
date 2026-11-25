package com.chessvision.overlay.vision

import android.content.Context
import android.graphics.Rect
import android.media.Image
import android.util.Base64
import com.chessvision.overlay.engine.ChessGameState
import com.chessvision.overlay.engine.ChessMove
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.sqrt

data class SquarePatch(
    val mask: FloatArray,
    val edges: FloatArray,
    val coverage: Float,
    val fgR: Float,
    val fgG: Float,
    val fgB: Float,
    val thumb: FloatArray
)

data class BoardSnapshot(val squares: Array<SquarePatch>)

/**
 * v4.0 Pro Recognizer:
 * - Reusable scratch buffers (zero GC stutter during live capture)
 * - Persistent SharedPreferences template save/load (remembers your piece theme across restarts!)
 * - Background-subtracted foreground mask + Hard White/Black color lock + Single-King guarantee
 */
class PieceTemplateRecognizer {

    private val pieceChars = charArrayOf('.', 'P', 'N', 'B', 'R', 'Q', 'K', 'p', 'n', 'b', 'r', 'q', 'k')
    private val templateMask = Array<FloatArray?>(13) { null }
    private val templateEdges = Array<FloatArray?>(13) { null }
    private var emptyCoverageThresh = 0.10f

    private var whiteR = 220f; private var whiteG = 220f; private var whiteB = 220f
    private var blackR = 50f; private var blackG = 50f; private var blackB = 70f

    // Reusable scratch arrays for capture thread (reduces GC pressure)
    private val lumaScratch = FloatArray(GRID * GRID)
    private val cornerScratch = FloatArray(12)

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

            fun readRgb(px: Int, py: Int, out: FloatArray, idx: Int) {
                val off = py * rowStride + px * pixelStride
                if (off + 2 < limit) {
                    out[idx] = (buf.get(off).toInt() and 0xFF).toFloat()
                    out[idx + 1] = (buf.get(off + 1).toInt() and 0xFF).toFloat()
                    out[idx + 2] = (buf.get(off + 2).toInt() and 0xFF).toFloat()
                } else {
                    out[idx] = 0f; out[idx + 1] = 0f; out[idx + 2] = 0f
                }
            }

            val patches = Array(64) { idx ->
                val boardRow = idx / 8
                val boardCol = idx % 8
                val screenRow = if (playingWhite) boardRow else 7 - boardRow
                val screenCol = if (playingWhite) boardCol else 7 - boardCol

                val cCoords = arrayOf(0.06f to 0.06f, 0.94f to 0.06f, 0.06f to 0.94f, 0.94f to 0.94f)
                var bgR = 0f; var bgG = 0f; var bgB = 0f
                for (ci in 0..3) {
                    val cpx = (rect.left + (screenCol + cCoords[ci].first) * sqW).toInt().coerceIn(0, imgW - 1)
                    val cpy = (rect.top + (screenRow + cCoords[ci].second) * sqH).toInt().coerceIn(0, imgH - 1)
                    readRgb(cpx, cpy, cornerScratch, ci * 3)
                    bgR += cornerScratch[ci * 3]
                    bgG += cornerScratch[ci * 3 + 1]
                    bgB += cornerScratch[ci * 3 + 2]
                }
                bgR /= 4f; bgG /= 4f; bgB /= 4f

                val mask = FloatArray(GRID * GRID)
                var fgCount = 0
                var sumR = 0f; var sumG = 0f; var sumB = 0f

                for (gy in 0 until GRID) {
                    val fy = 0.14f + (gy / (GRID - 1f)) * 0.72f
                    val py = (rect.top + (screenRow + fy) * sqH).toInt().coerceIn(0, imgH - 1)
                    val rowOff = py * rowStride
                    for (gx in 0 until GRID) {
                        val fx = 0.14f + (gx / (GRID - 1f)) * 0.72f
                        val px = (rect.left + (screenCol + fx) * sqW).toInt().coerceIn(0, imgW - 1)
                        val off = rowOff + px * pixelStride
                        val r: Float; val g: Float; val b: Float
                        if (off + 2 < limit) {
                            r = (buf.get(off).toInt() and 0xFF).toFloat()
                            g = (buf.get(off + 1).toInt() and 0xFF).toFloat()
                            b = (buf.get(off + 2).toInt() and 0xFF).toFloat()
                        } else { r = 0f; g = 0f; b = 0f }

                        val k = gy * GRID + gx
                        lumaScratch[k] = 0.299f * r + 0.587f * g + 0.114f * b

                        val bgDist = (abs(r - bgR) + abs(g - bgG) + abs(b - bgB)) / 3f
                        if (bgDist > 26f) {
                            mask[k] = 1f
                            fgCount++
                            sumR += r; sumG += g; sumB += b
                        } else {
                            mask[k] = 0f
                        }
                    }
                }

                val coverage = fgCount.toFloat() / (GRID * GRID)
                val fgR = if (fgCount > 0) sumR / fgCount else bgR
                val fgG = if (fgCount > 0) sumG / fgCount else bgG
                val fgB = if (fgCount > 0) sumB / fgCount else bgB

                val edges = FloatArray(INNER * INNER)
                for (y in 1 until GRID - 1) {
                    for (x in 1 until GRID - 1) {
                        edges[(y - 1) * INNER + (x - 1)] =
                            abs(lumaScratch[y * GRID + (x + 1)] - lumaScratch[y * GRID + (x - 1)]) +
                            abs(lumaScratch[(y + 1) * GRID + x] - lumaScratch[(y - 1) * GRID + x])
                    }
                }

                val thumb = FloatArray(9); var tk = 0
                for (ty in intArrayOf(4, 8, 11)) for (tx in intArrayOf(4, 8, 11)) thumb[tk++] = lumaScratch[ty * GRID + tx]

                SquarePatch(mask, edges, coverage, fgR, fgG, fgB, thumb)
            }
            BoardSnapshot(patches)
        } catch (_: Exception) { null }
    }

    fun looksLikeStartingBoard(snap: BoardSnapshot): Boolean {
        var occupiedBack = 0
        var emptyMiddle = 0
        for (sq in 0 until 64) {
            val r = sq / 8
            val cov = snap.squares[sq].coverage
            if (r <= 1 || r >= 6) {
                if (cov > 0.14f) occupiedBack++
            } else {
                if (cov < 0.12f) emptyMiddle++
            }
        }
        return occupiedBack >= 28 && emptyMiddle >= 28
    }

    fun hasBoardChangedVisually(snap: BoardSnapshot, expectedBoard: CharArray): Boolean {
        if (!isTrained) return false
        var mismatches = 0
        for (sq in 0 until 64) {
            val expected = expectedBoard[sq]
            val patch = snap.squares[sq]
            val obsEmpty = patch.coverage < emptyCoverageThresh
            if (expected == '.') {
                if (!obsEmpty) mismatches++
            } else {
                if (obsEmpty) mismatches++
                else {
                    val expWhite = expected in 'A'..'Z'
                    val obsWhite = colorDist(patch.fgR, patch.fgG, patch.fgB, whiteR, whiteG, whiteB) <=
                                   colorDist(patch.fgR, patch.fgG, patch.fgB, blackR, blackG, blackB)
                    if (expWhite != obsWhite) mismatches++
                }
            }
            if (mismatches >= 2) return true
        }
        return false
    }

    fun learnFromStartingPosition(snap: BoardSnapshot, context: Context? = null) {
        val startState = ChessGameState()
        val maskSums = Array(13) { FloatArray(GRID * GRID) }
        val edgeSums = Array(13) { FloatArray(INNER * INNER) }
        val counts = IntArray(13)

        var maxEmptyCov = 0f; var minPieceCov = 1f
        var wR = 0f; var wG = 0f; var wB = 0f; var wCnt = 0
        var bR = 0f; var bG = 0f; var bB = 0f; var bCnt = 0

        for (sq in 0 until 64) {
            val cls = charToClass(startState.board[sq])
            val patch = snap.squares[sq]
            counts[cls]++
            for (i in 0 until GRID * GRID) maskSums[cls][i] += patch.mask[i]
            for (i in 0 until INNER * INNER) edgeSums[cls][i] += patch.edges[i]

            if (cls == 0) {
                if (patch.coverage > maxEmptyCov) maxEmptyCov = patch.coverage
            } else {
                if (patch.coverage < minPieceCov) minPieceCov = patch.coverage
                if (cls in 1..6) { wR += patch.fgR; wG += patch.fgG; wB += patch.fgB; wCnt++ }
                else { bR += patch.fgR; bG += patch.fgG; bB += patch.fgB; bCnt++ }
            }
        }

        for (cls in 1..12) {
            val c = counts[cls].coerceAtLeast(1)
            templateMask[cls] = FloatArray(GRID * GRID) { i -> maskSums[cls][i] / c }
            templateEdges[cls] = FloatArray(INNER * INNER) { i -> edgeSums[cls][i] / c }
        }

        if (wCnt > 0) { whiteR = wR / wCnt; whiteG = wG / wCnt; whiteB = wB / wCnt }
        if (bCnt > 0) { blackR = bR / bCnt; blackG = bG / bCnt; blackB = bB / bCnt }

        emptyCoverageThresh = if (minPieceCov > maxEmptyCov + 0.04f) {
            maxEmptyCov * 0.6f + minPieceCov * 0.4f
        } else {
            ((maxEmptyCov + minPieceCov) * 0.5f).coerceIn(0.08f, 0.20f)
        }
        isTrained = true
        if (context != null) saveTemplates(context)
    }

    fun saveTemplates(context: Context) {
        try {
            val totalFloats = 7 + 12 * (GRID * GRID + INNER * INNER)
            val bb = ByteBuffer.allocate(totalFloats * 4)
            bb.putFloat(emptyCoverageThresh)
            bb.putFloat(whiteR); bb.putFloat(whiteG); bb.putFloat(whiteB)
            bb.putFloat(blackR); bb.putFloat(blackG); bb.putFloat(blackB)
            for (cls in 1..12) {
                val m = templateMask[cls] ?: FloatArray(GRID * GRID)
                val e = templateEdges[cls] ?: FloatArray(INNER * INNER)
                for (v in m) bb.putFloat(v)
                for (v in e) bb.putFloat(v)
            }
            val encoded = Base64.encodeToString(bb.array(), Base64.NO_WRAP)
            context.getSharedPreferences(THEME_PREFS, Context.MODE_PRIVATE).edit()
                .putString("templates_v4", encoded)
                .apply()
        } catch (_: Exception) {}
    }

    fun loadTemplates(context: Context): Boolean {
        return try {
            val encoded = context.getSharedPreferences(THEME_PREFS, Context.MODE_PRIVATE)
                .getString("templates_v4", null) ?: return false
            val bytes = Base64.decode(encoded, Base64.NO_WRAP)
            val bb = ByteBuffer.wrap(bytes)
            emptyCoverageThresh = bb.float
            whiteR = bb.float; whiteG = bb.float; whiteB = bb.float
            blackR = bb.float; blackG = bb.float; blackB = bb.float
            for (cls in 1..12) {
                templateMask[cls] = FloatArray(GRID * GRID) { bb.float }
                templateEdges[cls] = FloatArray(INNER * INNER) { bb.float }
            }
            isTrained = true
            true
        } catch (_: Exception) {
            false
        }
    }

    fun isSquareOwnedBy(snap: BoardSnapshot, sq: Int, isWhite: Boolean): Boolean {
        if (!isTrained || sq !in 0..63) return true
        val patch = snap.squares[sq]
        if (patch.coverage < emptyCoverageThresh) return false
        val distW = colorDist(patch.fgR, patch.fgG, patch.fgB, whiteR, whiteG, whiteB)
        val distB = colorDist(patch.fgR, patch.fgG, patch.fgB, blackR, blackG, blackB)
        return if (isWhite) distW < distB else distB < distW
    }

    fun scoreAllSquares(snap: BoardSnapshot): Array<FloatArray> {
        return Array(64) { sq ->
            val patch = snap.squares[sq]
            val scores = FloatArray(13)
            if (patch.coverage < emptyCoverageThresh) {
                scores[0] = 1.4f
                for (c in 1..12) scores[c] = -1.5f
            } else {
                scores[0] = -1.5f
                val isWhitePiece = colorDist(patch.fgR, patch.fgG, patch.fgB, whiteR, whiteG, whiteB) <=
                                   colorDist(patch.fgR, patch.fgG, patch.fgB, blackR, blackG, blackB)
                for (cls in 1..12) {
                    if ((cls in 1..6) != isWhitePiece) {
                        scores[cls] = -2.0f
                        continue
                    }
                    val mTmpl = templateMask[cls] ?: continue
                    val eTmpl = templateEdges[cls] ?: continue
                    scores[cls] = zncc(patch.mask, mTmpl) * 0.55f + zncc(patch.edges, eTmpl) * 0.45f + 0.35f
                }
            }
            scores
        }
    }

    fun recognizeFullBoard(snap: BoardSnapshot): CharArray {
        val scores = scoreAllSquares(snap)
        val board = CharArray(64) { sq ->
            var best = 0
            for (c in 1..12) if (scores[sq][c] > scores[sq][best]) best = c
            pieceChars[best]
        }
        enforceSingleKing(board, scores, kingClass = 6, isWhite = true)
        enforceSingleKing(board, scores, kingClass = 12, isWhite = false)
        return board
    }

    private fun enforceSingleKing(board: CharArray, scores: Array<FloatArray>, kingClass: Int, isWhite: Boolean) {
        val kingChar = if (isWhite) 'K' else 'k'
        val range = if (isWhite) 1..6 else 7..12
        val currentKings = (0 until 64).filter { board[it] == kingChar }
        if (currentKings.size == 1) return

        if (currentKings.isEmpty()) {
            var bestSq = -1; var bestS = Float.NEGATIVE_INFINITY
            for (sq in 0 until 64) {
                val isOwn = if (isWhite) board[sq] in 'A'..'Z' else board[sq] in 'a'..'z'
                if (isOwn && scores[sq][kingClass] > bestS) { bestS = scores[sq][kingClass]; bestSq = sq }
            }
            if (bestSq != -1) board[bestSq] = kingChar
        } else {
            val keepSq = currentKings.maxByOrNull { scores[it][kingClass] } ?: return
            for (sq in currentKings) {
                if (sq == keepSq) continue
                var bestAlt = range.first
                for (c in range) if (c != kingClass && scores[sq][c] > scores[sq][bestAlt]) bestAlt = c
                board[sq] = pieceChars[bestAlt]
            }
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
        for ((m1, _) in scored1.sortedByDescending { it.second }.take(14)) {
            val s1 = currentState.copy(); s1.applyMove(m1)
            for (m2 in s1.generateLegalMoves()) {
                val s2 = s1.copy(); s2.applyMove(m2)
                val sc = scoreBoard(s2.board, scores)
                if (sc > best2Score) { best2Score = sc; best2Moves = listOf(m1, m2) }
            }
        }

        if (best2Moves != null && best2Score > currentScore + 1.4f && best2Score > best1Score + 0.8f) {
            return BoardUpdateResult.Moves(best2Moves)
        }
        if (best1Move != null && best1Score > currentScore + 1.0f) {
            return BoardUpdateResult.Moves(listOf(best1Move))
        }

        val directBoard = recognizeFullBoard(snap)
        val directScore = scoreBoard(directBoard, scores)
        val diffSquares = (0 until 64).count { directBoard[it] != currentState.board[it] }
        if (diffSquares >= 2 && directScore > currentScore + 3.0f &&
            directBoard.count { it == 'K' } == 1 && directBoard.count { it == 'k' } == 1
        ) {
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

    private fun colorDist(r1: Float, g1: Float, b1: Float, r2: Float, g2: Float, b2: Float): Float {
        return abs(r1 - r2) + abs(g1 - g2) + abs(b1 - b2)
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

    companion object {
        private const val GRID = 16
        private const val INNER = 14
        private const val THEME_PREFS = "chessvision_theme_cache"
    }
}

sealed class BoardUpdateResult {
    object NoChange : BoardUpdateResult()
    data class Moves(val moves: List<ChessMove>) : BoardUpdateResult()
    data class FullResync(val board: CharArray, val nextWhiteToMove: Boolean) : BoardUpdateResult()
}
