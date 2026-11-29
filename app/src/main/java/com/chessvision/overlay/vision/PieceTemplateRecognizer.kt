package com.chessvision.overlay.vision

import android.content.Context
import android.graphics.Rect
import android.media.Image
import android.util.Base64
import com.chessvision.overlay.engine.ChessGameState
import com.chessvision.overlay.engine.ChessMove
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

data class SquarePatch(
    val mask: FloatArray, val edges: FloatArray, val coverage: Float,
    val edgeEnergy: Float, val interiorLuma: Float,
    val fgR: Float, val fgG: Float, val fgB: Float
)

data class BoardSnapshot(val squares: Array<SquarePatch>)

class PieceTemplateRecognizer {

    private val pieceChars = charArrayOf('.', 'P', 'N', 'B', 'R', 'Q', 'K', 'p', 'n', 'b', 'r', 'q', 'k')
    private val templateMask = Array<FloatArray?>(13) { null }
    private val templateEdges = Array<FloatArray?>(13) { null }
    private var emptyCoverageThresh = 0.13f
    private var emptyEdgeThresh = 14f
    private var whiteLuma = 235f
    private var blackLuma = 85f
    private var whiteR = 235f; private var whiteG = 235f; private var whiteB = 235f
    private var blackR = 75f; private var blackG = 75f; private var blackB = 85f

    private val lumaScratch = FloatArray(GRID * GRID)
    private val rawFgScratch = BooleanArray(GRID * GRID)
    private val rScratch = FloatArray(GRID * GRID)
    private val gScratch = FloatArray(GRID * GRID)
    private val bScratch = FloatArray(GRID * GRID)
    private val borderR = FloatArray(8)
    private val borderG = FloatArray(8)
    private val borderB = FloatArray(8)
    private val interiorLumaBuf = FloatArray(GRID * GRID)
    private val sortBuf8 = FloatArray(8)
    private val sortBufInt = FloatArray(GRID * GRID)

    @Volatile var isTrained = false
        private set

    fun charToClass(ch: Char): Int = pieceChars.indexOf(ch).coerceAtLeast(0)

    fun extractSnapshot(image: Image, rect: Rect, playingWhite: Boolean): BoardSnapshot? {
        return try {
            val plane = image.planes[0]; val buf = plane.buffer
            val pixelStride = plane.pixelStride; val rowStride = plane.rowStride
            val imgW = image.width; val imgH = image.height; val limit = buf.limit()
            val sqW = rect.width() / 8f; val sqH = rect.height() / 8f

            val borderPts = arrayOf(
                0.08f to 0.18f, 0.08f to 0.50f, 0.08f to 0.82f,
                0.92f to 0.18f, 0.92f to 0.50f, 0.92f to 0.82f,
                0.50f to 0.06f, 0.50f to 0.94f
            )

            val patches = Array(64) { idx ->
                val br = idx / 8; val bc = idx % 8
                val sr = if (playingWhite) br else 7 - br; val sc = if (playingWhite) bc else 7 - bc

                for (bi in 0 until 8) {
                    val bpx = (rect.left + (sc + borderPts[bi].first) * sqW).toInt().coerceIn(0, imgW - 1)
                    val bpy = (rect.top + (sr + borderPts[bi].second) * sqH).toInt().coerceIn(0, imgH - 1)
                    val off = bpy * rowStride + bpx * pixelStride
                    if (off + 2 < limit) {
                        borderR[bi] = (buf.get(off).toInt() and 0xFF).toFloat()
                        borderG[bi] = (buf.get(off + 1).toInt() and 0xFF).toFloat()
                        borderB[bi] = (buf.get(off + 2).toInt() and 0xFF).toFloat()
                    } else { borderR[bi] = 0f; borderG[bi] = 0f; borderB[bi] = 0f }
                }
                val bgR = median8(borderR); val bgG = median8(borderG); val bgB = median8(borderB)
                val isYellowBg = bgR > 185f && bgG > 175f && bgB < 145f

                for (gy in 0 until GRID) {
                    val py = (rect.top + (sr + 0.10f + (gy / (GRID - 1f)) * 0.80f) * sqH).toInt().coerceIn(0, imgH - 1)
                    val rowOff = py * rowStride
                    for (gx in 0 until GRID) {
                        val px = (rect.left + (sc + 0.10f + (gx / (GRID - 1f)) * 0.80f) * sqW).toInt().coerceIn(0, imgW - 1)
                        val off = rowOff + px * pixelStride
                        val r: Float; val g: Float; val b: Float
                        if (off + 2 < limit) {
                            r = (buf.get(off).toInt() and 0xFF).toFloat()
                            g = (buf.get(off + 1).toInt() and 0xFF).toFloat()
                            b = (buf.get(off + 2).toInt() and 0xFF).toFloat()
                        } else { r = 0f; g = 0f; b = 0f }
                        val k = gy * GRID + gx
                        rScratch[k] = r; gScratch[k] = g; bScratch[k] = b
                        lumaScratch[k] = 0.299f * r + 0.587f * g + 0.114f * b
                        val maxDiff = max(abs(r - bgR), max(abs(g - bgG), abs(b - bgB)))
                        val yellowPx = isYellowBg && r > 185f && g > 175f && b < 150f
                        rawFgScratch[k] = maxDiff > 27f && !yellowPx
                    }
                }

                val mask = FloatArray(GRID * GRID)
                var fgCount = 0
                var intCount = 0
                var intR = 0f; var intG = 0f; var intB = 0f

                for (gy in 0 until GRID) {
                    val rowBase = gy * GRID
                    var left = -1; var right = -1
                    for (gx in 0 until GRID) {
                        if (rawFgScratch[rowBase + gx]) {
                            if (left == -1) left = gx
                            right = gx
                        }
                    }
                    if (gy in 1 until GRID - 1 && left != -1 && right > left) {
                        for (gx in left..right) {
                            mask[rowBase + gx] = 1f; fgCount++
                        }
                        if (right - left >= 2) {
                            for (gx in (left + 1) until right) {
                                val k = rowBase + gx
                                val r = rScratch[k]; val g = gScratch[k]; val b = bScratch[k]
                                if (isYellowBg && r > 185f && g > 175f && b < 150f) continue
                                val md = max(abs(r - bgR), max(abs(g - bgG), abs(b - bgB)))
                                if (md < 12f && lumaScratch[k] < 240f) continue
                                interiorLumaBuf[intCount++] = lumaScratch[k]
                                intR += r; intG += g; intB += b
                            }
                        }
                    } else {
                        for (gx in 0 until GRID) {
                            if (rawFgScratch[rowBase + gx]) { mask[rowBase + gx] = 1f; fgCount++ }
                        }
                    }
                }

                val coverage = fgCount.toFloat() / (GRID * GRID)
                val interiorLuma: Float
                val fgR: Float; val fgG: Float; val fgB: Float
                if (intCount >= 4) {
                    interiorLuma = percentile60Slice(interiorLumaBuf, intCount)
                    fgR = intR / intCount; fgG = intG / intCount; fgB = intB / intCount
                } else {
                    interiorLuma = 0.299f * bgR + 0.587f * bgG + 0.114f * bgB
                    fgR = bgR; fgG = bgG; fgB = bgB
                }

                val edges = FloatArray(INNER * INNER); var eSum = 0f
                for (y in 1 until GRID - 1) for (x in 1 until GRID - 1) {
                    val mag = abs(lumaScratch[y * GRID + (x + 1)] - lumaScratch[y * GRID + (x - 1)]) +
                              abs(lumaScratch[(y + 1) * GRID + x] - lumaScratch[(y - 1) * GRID + x])
                    edges[(y - 1) * INNER + (x - 1)] = mag; eSum += mag
                }
                SquarePatch(mask, edges, coverage, eSum / (INNER * INNER), interiorLuma, fgR, fgG, fgB)
            }
            BoardSnapshot(patches)
        } catch (_: Exception) { null }
    }

    fun looksLikeStartingPosition(snap: BoardSnapshot): Boolean {
        var occupiedOuter = 0
        var emptyMiddle = 0
        for (sq in 0 until 64) {
            val row = sq / 8
            val p = snap.squares[sq]
            val occupied = p.coverage >= 0.11f && p.edgeEnergy >= 11f
            if (row == 0 || row == 1 || row == 6 || row == 7) {
                if (occupied) occupiedOuter++
            } else {
                if (!occupied) emptyMiddle++
            }
        }
        return occupiedOuter >= 26 && emptyMiddle >= 26
    }

    /**
     * On a starting board, checks whether the bottom 2 rows (user's side) are brighter (White)
     * or darker (Black) than the top 2 rows (opponent's side). Returns null if ambiguous.
     */
    fun detectBottomIsWhite(snap: BoardSnapshot, extractedAsWhite: Boolean): Boolean? {
        if (!looksLikeStartingPosition(snap)) return null
        // When extractedAsWhite=true, rows 6..7 in snap are screen-bottom and rows 0..1 are screen-top.
        // When extractedAsWhite=false, rows 0..1 in snap are screen-bottom and rows 6..7 are screen-top.
        var bottomSum = 0f; var bottomCnt = 0
        var topSum = 0f; var topCnt = 0
        for (sq in 0 until 64) {
            val row = sq / 8
            val isBottom = if (extractedAsWhite) (row == 6 || row == 7) else (row == 0 || row == 1)
            val isTop = if (extractedAsWhite) (row == 0 || row == 1) else (row == 6 || row == 7)
            if (isBottom) { bottomSum += snap.squares[sq].interiorLuma; bottomCnt++ }
            else if (isTop) { topSum += snap.squares[sq].interiorLuma; topCnt++ }
        }
        if (bottomCnt == 0 || topCnt == 0) return null
        val diff = (bottomSum / bottomCnt) - (topSum / topCnt)
        return when {
            diff > 35f -> true
            diff < -35f -> false
            else -> null
        }
    }

    fun learnFromStartingPosition(snap: BoardSnapshot, context: Context? = null): Boolean {
        if (!looksLikeStartingPosition(snap)) return false
        val startState = ChessGameState()
        val maskSums = Array(13) { FloatArray(GRID * GRID) }; val edgeSums = Array(13) { FloatArray(INNER * INNER) }
        val counts = IntArray(13); var maxEmptyCov = 0f; var minPieceCov = 1f
        var maxEmptyEdge = 0f; var minPieceEdge = Float.MAX_VALUE
        var wL = 0f; var wR = 0f; var wG = 0f; var wB = 0f; var wCnt = 0
        var bL = 0f; var bR = 0f; var bG = 0f; var bB = 0f; var bCnt = 0
        for (sq in 0 until 64) {
            val cls = charToClass(startState.board[sq]); val patch = snap.squares[sq]; counts[cls]++
            for (i in 0 until GRID * GRID) maskSums[cls][i] += patch.mask[i]
            for (i in 0 until INNER * INNER) edgeSums[cls][i] += patch.edges[i]
            if (cls == 0) {
                if (patch.coverage > maxEmptyCov) maxEmptyCov = patch.coverage
                if (patch.edgeEnergy > maxEmptyEdge) maxEmptyEdge = patch.edgeEnergy
            } else {
                if (patch.coverage < minPieceCov) minPieceCov = patch.coverage
                if (patch.edgeEnergy < minPieceEdge) minPieceEdge = patch.edgeEnergy
                if (cls in 1..6) { wL += patch.interiorLuma; wR += patch.fgR; wG += patch.fgG; wB += patch.fgB; wCnt++ }
                else { bL += patch.interiorLuma; bR += patch.fgR; bG += patch.fgG; bB += patch.fgB; bCnt++ }
            }
        }
        for (cls in 1..12) {
            val c = counts[cls].coerceAtLeast(1)
            templateMask[cls] = FloatArray(GRID * GRID) { i -> maskSums[cls][i] / c }
            templateEdges[cls] = FloatArray(INNER * INNER) { i -> edgeSums[cls][i] / c }
        }
        if (wCnt > 0) { whiteLuma = wL / wCnt; whiteR = wR / wCnt; whiteG = wG / wCnt; whiteB = wB / wCnt }
        if (bCnt > 0) { blackLuma = bL / bCnt; blackR = bR / bCnt; blackG = bG / bCnt; blackB = bB / bCnt }
        emptyCoverageThresh = (maxEmptyCov * 0.55f + minPieceCov * 0.45f).coerceIn(0.11f, 0.25f)
        emptyEdgeThresh = (maxEmptyEdge * 0.55f + minPieceEdge * 0.45f).coerceIn(10f, 28f)
        isTrained = true
        if (context != null) saveTemplates(context)
        return true
    }

    fun saveTemplates(context: Context) {
        try {
            val bb = ByteBuffer.allocate((10 + 12 * (GRID * GRID + INNER * INNER)) * 4)
            bb.putFloat(emptyCoverageThresh); bb.putFloat(emptyEdgeThresh)
            bb.putFloat(whiteLuma); bb.putFloat(blackLuma)
            bb.putFloat(whiteR); bb.putFloat(whiteG); bb.putFloat(whiteB)
            bb.putFloat(blackR); bb.putFloat(blackG); bb.putFloat(blackB)
            for (cls in 1..12) {
                for (v in (templateMask[cls] ?: FloatArray(GRID * GRID))) bb.putFloat(v)
                for (v in (templateEdges[cls] ?: FloatArray(INNER * INNER))) bb.putFloat(v)
            }
            context.getSharedPreferences(THEME_PREFS, Context.MODE_PRIVATE).edit()
                .putString("templates_v7", Base64.encodeToString(bb.array(), Base64.NO_WRAP)).apply()
        } catch (_: Exception) {}
    }

    fun loadTemplates(context: Context): Boolean {
        return try {
            val encoded = context.getSharedPreferences(THEME_PREFS, Context.MODE_PRIVATE).getString("templates_v7", null) ?: return false
            val bb = ByteBuffer.wrap(Base64.decode(encoded, Base64.NO_WRAP))
            emptyCoverageThresh = bb.float; emptyEdgeThresh = bb.float
            whiteLuma = bb.float; blackLuma = bb.float
            whiteR = bb.float; whiteG = bb.float; whiteB = bb.float
            blackR = bb.float; blackG = bb.float; blackB = bb.float
            for (cls in 1..12) {
                templateMask[cls] = FloatArray(GRID * GRID) { bb.float }
                templateEdges[cls] = FloatArray(INNER * INNER) { bb.float }
            }
            isTrained = true; true
        } catch (_: Exception) { false }
    }

    private fun isSquareEmpty(patch: SquarePatch): Boolean =
        patch.coverage < emptyCoverageThresh || patch.edgeEnergy < emptyEdgeThresh * 0.72f

    private fun isPatchWhitePiece(patch: SquarePatch): Boolean {
        val lumaGap = abs(whiteLuma - blackLuma)
        if (lumaGap >= 45f) {
            return abs(patch.interiorLuma - whiteLuma) <= abs(patch.interiorLuma - blackLuma)
        }
        val dw = colorDist(patch.fgR, patch.fgG, patch.fgB, whiteR, whiteG, whiteB)
        val db = colorDist(patch.fgR, patch.fgG, patch.fgB, blackR, blackG, blackB)
        return dw <= db
    }

    fun isSquareOwnedBy(snap: BoardSnapshot, sq: Int, isWhite: Boolean): Boolean {
        if (!isTrained || sq !in 0..63) return true
        val patch = snap.squares[sq]; if (isSquareEmpty(patch)) return false
        return isPatchWhitePiece(patch) == isWhite
    }

    fun scoreAllSquares(snap: BoardSnapshot): Array<FloatArray> {
        return Array(64) { sq ->
            val patch = snap.squares[sq]; val scores = FloatArray(13)
            if (isSquareEmpty(patch)) {
                scores[0] = 1.6f; for (c in 1..12) scores[c] = -1.8f
            } else {
                scores[0] = -1.8f
                val isWhitePiece = isPatchWhitePiece(patch)
                for (cls in 1..12) {
                    if ((cls in 1..6) != isWhitePiece) { scores[cls] = -2.5f; continue }
                    val mTmpl = templateMask[cls] ?: continue; val eTmpl = templateEdges[cls] ?: continue
                    scores[cls] = zncc(patch.mask, mTmpl) * 0.58f + zncc(patch.edges, eTmpl) * 0.42f + 0.35f
                }
            }
            scores
        }
    }

    fun recognizeFullBoard(snap: BoardSnapshot, nextWhiteToMove: Boolean = true): CharArray {
        val scores = scoreAllSquares(snap)
        val board = CharArray(64) { sq ->
            var best = 0
            for (c in 1..12) if (scores[sq][c] > scores[sq][best]) best = c
            pieceChars[best]
        }
        for (c in 0..7) {
            for (sq in intArrayOf(c, 56 + c)) {
                if (board[sq] == 'P' || board[sq] == 'p') {
                    val range = if (board[sq] == 'P') 2..5 else 8..11
                    var bestAlt = range.first
                    for (cls in range) if (scores[sq][cls] > scores[sq][bestAlt]) bestAlt = cls
                    board[sq] = pieceChars[bestAlt]
                }
            }
        }
        enforceSingleKing(board, scores, 6, true)
        enforceSingleKing(board, scores, 12, false)
        val test = ChessGameState()
        test.setFromRecognizedBoard(board, nextWhiteToMove)
        if (!test.isLegalForStockfish()) {
            val attackerRange = if (nextWhiteToMove) 1..5 else 7..11
            repeat(4) {
                test.setFromRecognizedBoard(board, nextWhiteToMove)
                if (test.isLegalForStockfish()) return board
                var repaired = false
                for (sq in 0 until 64) {
                    val cls = charToClass(board[sq])
                    if (cls !in attackerRange) continue
                    val orig = board[sq]
                    val alts = attackerRange.filter { it != cls }.sortedByDescending { scores[sq][it] }
                    for (alt in alts) {
                        val row = sq / 8
                        if ((pieceChars[alt] == 'P' || pieceChars[alt] == 'p') && (row == 0 || row == 7)) continue
                        board[sq] = pieceChars[alt]
                        test.setFromRecognizedBoard(board, nextWhiteToMove)
                        if (test.isLegalForStockfish()) return board
                    }
                    // If opponent king is still in check, downgrade sliders (Q/R/B) to Knight if it stops checking
                    if (orig.uppercaseChar() in charArrayOf('Q', 'R', 'B')) {
                        val knightChar = if (nextWhiteToMove) 'N' else 'n'
                        board[sq] = knightChar
                        test.setFromRecognizedBoard(board, nextWhiteToMove)
                        if (test.isLegalForStockfish()) return board
                        repaired = true
                        break
                    }
                    board[sq] = orig
                }
                if (!repaired) return board
            }
        }
        return board
    }

    private fun enforceSingleKing(board: CharArray, scores: Array<FloatArray>, kingClass: Int, isWhite: Boolean) {
        val kingChar = if (isWhite) 'K' else 'k'; val range = if (isWhite) 1..6 else 7..12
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
                var bestAlt = range.first; for (c in range) if (c != kingClass && scores[sq][c] > scores[sq][bestAlt]) bestAlt = c
                board[sq] = pieceChars[bestAlt]
            }
        }
    }

    fun occupancyColorMismatches(board: CharArray, snap: BoardSnapshot): Int {
        var mis = 0
        for (sq in 0 until 64) {
            val p = board[sq]
            val patch = snap.squares[sq]
            val emptyVis = isSquareEmpty(patch)
            if (p == '.') {
                if (!emptyVis) mis++
            } else {
                if (emptyVis) mis++
                else if ((p in 'A'..'Z') != isPatchWhitePiece(patch)) mis++
            }
        }
        return mis
    }

    fun resolveManualScan(snap: BoardSnapshot, currentState: ChessGameState, playingWhite: Boolean): BoardUpdateResult {
        if (!isTrained) return BoardUpdateResult.NoChange
        val scores = scoreAllSquares(snap)
        val curMis = occupancyColorMismatches(currentState.board, snap)
        if (curMis == 0 && currentState.isLegalForStockfish()) {
            return if (currentState.whiteToMove == playingWhite) BoardUpdateResult.NoChange else BoardUpdateResult.OpponentTurn
        }

        val legal1 = currentState.generateLegalMoves()
        var best1Move: ChessMove? = null; var best1Score = Float.NEGATIVE_INFINITY; var best1Mis = 99
        for (m in legal1) {
            val next = currentState.copy(); next.applyMove(m)
            val mis = occupancyColorMismatches(next.board, snap)
            val s = scoreBoard(next.board, scores) - mis * 8.0f
            if (mis < best1Mis || (mis == best1Mis && s > best1Score)) {
                best1Mis = mis; best1Score = s; best1Move = m
            }
        }

        // Exact 2-ply search: first prioritize moves whose origin square actually vacated (100% mathematically guaranteed
        // for any legal 2-ply sequence including captures/recaptures/any piece played), then fall back to all legal1.
        val moverIsWhite = currentState.whiteToMove
        val vacatedFirst = legal1.filter { m ->
            val fromSq = m.fromRow * 8 + m.fromCol
            !isSquareOwnedBy(snap, fromSq, moverIsWhite)
        }
        val m1Candidates = if (vacatedFirst.isNotEmpty()) vacatedFirst else legal1

        var best2Moves: List<ChessMove>? = null; var best2Score = Float.NEGATIVE_INFINITY; var best2Mis = 99
        for (m1 in m1Candidates) {
            val s1 = currentState.copy(); s1.applyMove(m1)
            for (m2 in s1.generateLegalMoves()) {
                val s2 = s1.copy(); s2.applyMove(m2)
                val mis = occupancyColorMismatches(s2.board, snap)
                if (mis > best2Mis + 1) continue
                val sc = scoreBoard(s2.board, scores) - mis * 8.0f
                if (mis < best2Mis || (mis == best2Mis && sc > best2Score)) {
                    best2Mis = mis; best2Score = sc; best2Moves = listOf(m1, m2)
                }
            }
        }

        // If 2-ply search on vacatedFirst didn't find a near-perfect match (mis <= 1), check remaining legal1 moves too
        if (best2Mis > 1 && vacatedFirst.isNotEmpty() && vacatedFirst.size < legal1.size) {
            val vacatedSet = vacatedFirst.toHashSet()
            for (m1 in legal1) {
                if (m1 in vacatedSet) continue
                val s1 = currentState.copy(); s1.applyMove(m1)
                for (m2 in s1.generateLegalMoves()) {
                    val s2 = s1.copy(); s2.applyMove(m2)
                    val mis = occupancyColorMismatches(s2.board, snap)
                    if (mis > best2Mis) continue
                    val sc = scoreBoard(s2.board, scores) - mis * 8.0f
                    if (mis < best2Mis || (mis == best2Mis && sc > best2Score)) {
                        best2Mis = mis; best2Score = sc; best2Moves = listOf(m1, m2)
                    }
                }
            }
        }

        // 1. Prefer 2-ply legal sequence whenever it lands on our turn with <= 2 mismatches and beats 1-ply
        if (best2Moves != null && best2Mis <= 2 && (best2Mis < best1Mis || (best2Mis == best1Mis && best2Score >= best1Score - 0.25f))) {
            val t = currentState.copy(); for (m in best2Moves) t.applyMove(m)
            if (t.whiteToMove == playingWhite && t.isLegalForStockfish()) return BoardUpdateResult.Moves(best2Moves)
        }

        // 2. Check 1-ply legal move:
        //    - If it lands on our turn (opponent just moved), apply and analyze!
        //    - If it lands on opponent's turn with exact match (user tapped Scan right after their own move),
        //      apply it to stay in sync and return OpponentTurnWithMove!
        if (best1Move != null && best1Mis <= 2) {
            val t = currentState.copy(); t.applyMove(best1Move)
            if (t.isLegalForStockfish()) {
                if (t.whiteToMove == playingWhite) return BoardUpdateResult.Moves(listOf(best1Move))
                if (best1Mis == 0) return BoardUpdateResult.SyncOpponentTurn(best1Move)
            }
        }

        // 3. Fallback: full board resync (e.g. skipped turns or mid-game jump)
        val directBoard = recognizeFullBoard(snap, playingWhite)
        val checkState = ChessGameState()
        checkState.setFromRecognizedBoard(directBoard, playingWhite)
        if (checkState.isLegalForStockfish()) {
            return BoardUpdateResult.FullResync(directBoard, playingWhite)
        }
        return BoardUpdateResult.NoChange
    }

    private fun median8(a: FloatArray): Float {
        a.copyInto(sortBuf8); sortBuf8.sort(); return (sortBuf8[3] + sortBuf8[4]) * 0.5f
    }

    private fun percentile60Slice(a: FloatArray, len: Int): Float {
        a.copyInto(sortBufInt, 0, 0, len); sortBufInt.sort(0, len)
        return sortBufInt[((len * 60) / 100).coerceIn(0, len - 1)]
    }

    private fun colorDist(r1: Float, g1: Float, b1: Float, r2: Float, g2: Float, b2: Float) =
        abs(r1 - r2) + abs(g1 - g2) + abs(b1 - b2)

    private fun scoreBoard(board: CharArray, scores: Array<FloatArray>): Float {
        var s = 0f; for (sq in 0 until 64) s += scores[sq][charToClass(board[sq])]; return s
    }

    private fun zncc(a: FloatArray, b: FloatArray): Float {
        val n = a.size; var mA = 0f; var mB = 0f; for (i in 0 until n) { mA += a[i]; mB += b[i] }; mA /= n; mB /= n
        var num = 0f; var dA = 0f; var dB = 0f
        for (i in 0 until n) { val da = a[i] - mA; val db = b[i] - mB; num += da * db; dA += da * da; dB += db * db }
        val denom = sqrt((dA * dB).toDouble()).toFloat()
        return if (denom > 1e-4f) num / denom else 0f
    }

    companion object { private const val GRID = 20; private const val INNER = 18; private const val THEME_PREFS = "chessvision_theme_cache" }
}

sealed class BoardUpdateResult {
    object NoChange : BoardUpdateResult()
    object OpponentTurn : BoardUpdateResult()
    data class SyncOpponentTurn(val move: ChessMove) : BoardUpdateResult()
    data class Moves(val moves: List<ChessMove>) : BoardUpdateResult()
    data class FullResync(val board: CharArray, val nextWhiteToMove: Boolean) : BoardUpdateResult()
}
