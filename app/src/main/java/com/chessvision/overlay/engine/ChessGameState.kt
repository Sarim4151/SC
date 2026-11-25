package com.chessvision.overlay.engine

import kotlin.math.abs

data class ChessMove(
    val fromRow: Int, val fromCol: Int, val toRow: Int, val toCol: Int,
    val promotion: Char? = null, val isEnPassant: Boolean = false,
    val isCastleKingSide: Boolean = false, val isCastleQueenSide: Boolean = false
) {
    fun toUci(): String = "${'a' + fromCol}${'8' - fromRow}${'a' + toCol}${'8' - toRow}${promotion ?: ""}"
    fun affectedSquares(): Set<Int> {
        val set = mutableSetOf(fromRow * 8 + fromCol, toRow * 8 + toCol)
        if (isEnPassant) set.add(fromRow * 8 + toCol)
        if (isCastleKingSide) { set.add(fromRow * 8 + 7); set.add(fromRow * 8 + 5) }
        if (isCastleQueenSide) { set.add(fromRow * 8 + 0); set.add(fromRow * 8 + 3) }
        return set
    }
}

class ChessGameState {
    val board = CharArray(64) { '.' }
    var whiteToMove: Boolean = true
        private set
    private var castleWK = true; private var castleWQ = true
    private var castleBK = true; private var castleBQ = true
    private var epSquare: Int = -1; private var halfMoveClock = 0; private var fullMoveNumber = 1

    init { reset() }
    fun reset() { loadFromFen("rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1") }

    fun copy(): ChessGameState {
        val c = ChessGameState(); board.copyInto(c.board)
        c.whiteToMove = whiteToMove; c.castleWK = castleWK; c.castleWQ = castleWQ
        c.castleBK = castleBK; c.castleBQ = castleBQ; c.epSquare = epSquare
        c.halfMoveClock = halfMoveClock; c.fullMoveNumber = fullMoveNumber
        return c
    }

    fun applyUciMove(uci: String): Boolean {
        if (uci.length < 4) return false
        val fc = uci[0] - 'a'; val fr = '8' - uci[1]
        val tc = uci[2] - 'a'; val tr = '8' - uci[3]
        val promo = uci.getOrNull(4)?.lowercaseChar()
        val match = generateLegalMoves().firstOrNull { m ->
            m.fromRow == fr && m.fromCol == fc && m.toRow == tr && m.toCol == tc &&
                (promo == null || m.promotion == promo)
        } ?: return false
        applyMove(match)
        return true
    }

    fun formatUciReadable(uci: String): String {
        if (uci.length < 4) return uci
        val fc = uci[0] - 'a'; val fr = '8' - uci[1]
        val tc = uci[2] - 'a'; val tr = '8' - uci[3]
        if (fc !in 0..7 || fr !in 0..7 || tc !in 0..7 || tr !in 0..7) return uci
        val piece = board[fr * 8 + fc].uppercaseChar()
        val dest = uci.substring(2, 4)
        val isCapture = board[tr * 8 + tc] != '.'
        if (piece == 'K' && abs(tc - fc) == 2) return if (tc > fc) "O-O" else "O-O-O"
        val promo = if (uci.length >= 5) "=${uci[4].uppercaseChar()}" else ""
        return when (piece) {
            'P' -> if (isCapture || fc != tc) "${uci[0]}x$dest$promo" else "$dest$promo"
            'N', 'B', 'R', 'Q', 'K' -> "$piece${if (isCapture) "x" else ""}$dest"
            else -> uci
        }
    }

    fun isCurrentKingInCheck(): Boolean = isKingInCheck(whiteToMove)

    fun isLegalForStockfish(): Boolean {
        if (board.count { it == 'K' } != 1 || board.count { it == 'k' } != 1) return false
        for (c in 0..7) {
            if (board[c] == 'P' || board[c] == 'p' || board[56 + c] == 'P' || board[56 + c] == 'p') return false
        }
        if (isKingInCheck(!whiteToMove)) return false
        return generateLegalMoves().isNotEmpty()
    }

    fun setFromRecognizedBoard(recognized: CharArray, nextWhiteToMove: Boolean) {
        if (recognized.size != 64) return
        if (recognized.count { it == 'K' } != 1 || recognized.count { it == 'k' } != 1) return
        recognized.copyInto(board)
        whiteToMove = nextWhiteToMove
        castleWK = board[7 * 8 + 4] == 'K' && board[7 * 8 + 7] == 'R'
        castleWQ = board[7 * 8 + 4] == 'K' && board[7 * 8 + 0] == 'R'
        castleBK = board[0 * 8 + 4] == 'k' && board[0 * 8 + 7] == 'r'
        castleBQ = board[0 * 8 + 4] == 'k' && board[0 * 8 + 0] == 'r'
        epSquare = -1
    }

    fun loadFromFen(fen: String) {
        val parts = fen.trim().split(" "); val rows = parts[0].split("/")
        board.fill('.')
        for (r in 0 until 8) {
            var c = 0
            for (ch in rows[r]) {
                if (ch.isDigit()) c += ch - '0' else { if (c in 0..7) board[r * 8 + c] = ch; c++ }
            }
        }
        whiteToMove = parts.getOrNull(1) != "b"
        val castling = parts.getOrNull(2) ?: "-"
        castleWK = 'K' in castling; castleWQ = 'Q' in castling; castleBK = 'k' in castling; castleBQ = 'q' in castling
        val ep = parts.getOrNull(3) ?: "-"
        epSquare = if (ep.length == 2 && ep != "-") ('8' - ep[1]) * 8 + (ep[0] - 'a') else -1
        halfMoveClock = parts.getOrNull(4)?.toIntOrNull() ?: 0
        fullMoveNumber = parts.getOrNull(5)?.toIntOrNull() ?: 1
    }

    fun toFen(): String {
        val sb = StringBuilder()
        for (r in 0 until 8) {
            var empty = 0
            for (c in 0 until 8) {
                val p = board[r * 8 + c]
                if (p == '.') empty++ else { if (empty > 0) { sb.append(empty); empty = 0 }; sb.append(p) }
            }
            if (empty > 0) sb.append(empty)
            if (r < 7) sb.append('/')
        }
        sb.append(if (whiteToMove) " w " else " b ")
        val castling = buildString {
            if (castleWK) append('K'); if (castleWQ) append('Q')
            if (castleBK) append('k'); if (castleBQ) append('q')
        }.ifEmpty { "-" }
        sb.append(castling).append(' ')
        if (epSquare in 0..63) sb.append('a' + (epSquare % 8)).append('8' - (epSquare / 8)) else sb.append('-')
        sb.append(' ').append(halfMoveClock).append(' ').append(fullMoveNumber)
        return sb.toString()
    }

    fun generateLegalMoves(): List<ChessMove> {
        return generatePseudoLegalMoves(whiteToMove).filter { move ->
            val cloned = copy(); cloned.applyMoveUnchecked(move); !cloned.isKingInCheck(!cloned.whiteToMove)
        }
    }

    fun applyMove(move: ChessMove) { applyMoveUnchecked(move) }

    private fun applyMoveUnchecked(move: ChessMove) {
        val fromIdx = move.fromRow * 8 + move.fromCol; val toIdx = move.toRow * 8 + move.toCol
        val piece = board[fromIdx]; val captured = board[toIdx]
        board[fromIdx] = '.'
        board[toIdx] = if (move.promotion != null) { if (whiteToMove) move.promotion.uppercaseChar() else move.promotion.lowercaseChar() } else piece
        if (move.isEnPassant) board[move.fromRow * 8 + move.toCol] = '.'
        if (move.isCastleKingSide) { board[move.fromRow * 8 + 7] = '.'; board[move.fromRow * 8 + 5] = if (whiteToMove) 'R' else 'r' }
        if (move.isCastleQueenSide) { board[move.fromRow * 8 + 0] = '.'; board[move.fromRow * 8 + 3] = if (whiteToMove) 'R' else 'r' }
        if (piece == 'K') { castleWK = false; castleWQ = false }
        if (piece == 'k') { castleBK = false; castleBQ = false }
        if (fromIdx == 7 * 8 + 7 || toIdx == 7 * 8 + 7) castleWK = false
        if (fromIdx == 7 * 8 + 0 || toIdx == 7 * 8 + 0) castleWQ = false
        if (fromIdx == 0 * 8 + 7 || toIdx == 0 * 8 + 7) castleBK = false
        if (fromIdx == 0 * 8 + 0 || toIdx == 0 * 8 + 0) castleBQ = false
        epSquare = if ((piece == 'P' || piece == 'p') && abs(move.toRow - move.fromRow) == 2) ((move.fromRow + move.toRow) / 2) * 8 + move.fromCol else -1
        if (piece == 'P' || piece == 'p' || captured != '.') halfMoveClock = 0 else halfMoveClock++
        if (!whiteToMove) fullMoveNumber++
        whiteToMove = !whiteToMove
    }

    private fun isWhitePiece(p: Char) = p in 'A'..'Z'
    private fun isBlackPiece(p: Char) = p in 'a'..'z'
    private fun isOwnPiece(p: Char, white: Boolean) = if (white) isWhitePiece(p) else isBlackPiece(p)
    private fun isEnemyPiece(p: Char, white: Boolean) = if (white) isBlackPiece(p) else isWhitePiece(p)

    private fun isKingInCheck(whiteKing: Boolean): Boolean {
        val idx = board.indexOf(if (whiteKing) 'K' else 'k')
        return if (idx == -1) true else isSquareAttacked(idx / 8, idx % 8, !whiteKing)
    }

    private fun isSquareAttacked(row: Int, col: Int, byWhite: Boolean): Boolean {
        val pawnRow = if (byWhite) row + 1 else row - 1; val pawnChar = if (byWhite) 'P' else 'p'
        if (pawnRow in 0..7) {
            if (col - 1 >= 0 && board[pawnRow * 8 + col - 1] == pawnChar) return true
            if (col + 1 <= 7 && board[pawnRow * 8 + col + 1] == pawnChar) return true
        }
        val knightChar = if (byWhite) 'N' else 'n'
        for ((dr, dc) in arrayOf(-2 to -1, -2 to 1, -1 to -2, -1 to 2, 1 to -2, 1 to 2, 2 to -1, 2 to 1)) {
            val nr = row + dr; val nc = col + dc
            if (nr in 0..7 && nc in 0..7 && board[nr * 8 + nc] == knightChar) return true
        }
        val kingChar = if (byWhite) 'K' else 'k'
        for (dr in -1..1) for (dc in -1..1) {
            if (dr == 0 && dc == 0) continue
            val nr = row + dr; val nc = col + dc
            if (nr in 0..7 && nc in 0..7 && board[nr * 8 + nc] == kingChar) return true
        }
        val rookChar = if (byWhite) 'R' else 'r'; val queenChar = if (byWhite) 'Q' else 'q'
        for ((dr, dc) in arrayOf(-1 to 0, 1 to 0, 0 to -1, 0 to 1)) {
            var nr = row + dr; var nc = col + dc
            while (nr in 0..7 && nc in 0..7) {
                val p = board[nr * 8 + nc]
                if (p != '.') { if (p == rookChar || p == queenChar) return true; break }
                nr += dr; nc += dc
            }
        }
        val bishopChar = if (byWhite) 'B' else 'b'
        for ((dr, dc) in arrayOf(-1 to -1, -1 to 1, 1 to -1, 1 to 1)) {
            var nr = row + dr; var nc = col + dc
            while (nr in 0..7 && nc in 0..7) {
                val p = board[nr * 8 + nc]
                if (p != '.') { if (p == bishopChar || p == queenChar) return true; break }
                nr += dr; nc += dc
            }
        }
        return false
    }

    private fun generatePseudoLegalMoves(white: Boolean): List<ChessMove> {
        val moves = mutableListOf<ChessMove>()
        for (r in 0 until 8) for (c in 0 until 8) {
            val p = board[r * 8 + c]
            if (!isOwnPiece(p, white)) continue
            when (p.uppercaseChar()) {
                'P' -> genPawnMoves(r, c, white, moves)
                'N' -> genKnightMoves(r, c, white, moves)
                'B' -> genSliderMoves(r, c, white, arrayOf(-1 to -1, -1 to 1, 1 to -1, 1 to 1), moves)
                'R' -> genSliderMoves(r, c, white, arrayOf(-1 to 0, 1 to 0, 0 to -1, 0 to 1), moves)
                'Q' -> genSliderMoves(r, c, white, arrayOf(-1 to -1, -1 to 1, 1 to -1, 1 to 1, -1 to 0, 1 to 0, 0 to -1, 0 to 1), moves)
                'K' -> genKingMoves(r, c, white, moves)
            }
        }
        return moves
    }

    private fun genPawnMoves(r: Int, c: Int, white: Boolean, out: MutableList<ChessMove>) {
        val dir = if (white) -1 else 1; val startRow = if (white) 6 else 1; val promoRow = if (white) 0 else 7
        val nr = r + dir; if (nr !in 0..7) return
        if (board[nr * 8 + c] == '.') {
            if (nr == promoRow) out.add(ChessMove(r, c, nr, c, promotion = 'q'))
            else {
                out.add(ChessMove(r, c, nr, c))
                val nr2 = r + dir * 2
                if (r == startRow && board[nr2 * 8 + c] == '.') out.add(ChessMove(r, c, nr2, c))
            }
        }
        for (dc in intArrayOf(-1, 1)) {
            val nc = c + dc; if (nc !in 0..7) continue
            val targetIdx = nr * 8 + nc
            if (isEnemyPiece(board[targetIdx], white)) {
                if (nr == promoRow) out.add(ChessMove(r, c, nr, nc, promotion = 'q')) else out.add(ChessMove(r, c, nr, nc))
            } else if (targetIdx == epSquare) out.add(ChessMove(r, c, nr, nc, isEnPassant = true))
        }
    }

    private fun genKnightMoves(r: Int, c: Int, white: Boolean, out: MutableList<ChessMove>) {
        for ((dr, dc) in arrayOf(-2 to -1, -2 to 1, -1 to -2, -1 to 2, 1 to -2, 1 to 2, 2 to -1, 2 to 1)) {
            val nr = r + dr; val nc = c + dc
            if (nr in 0..7 && nc in 0..7 && !isOwnPiece(board[nr * 8 + nc], white)) out.add(ChessMove(r, c, nr, nc))
        }
    }

    private fun genSliderMoves(r: Int, c: Int, white: Boolean, dirs: Array<Pair<Int, Int>>, out: MutableList<ChessMove>) {
        for ((dr, dc) in dirs) {
            var nr = r + dr; var nc = c + dc
            while (nr in 0..7 && nc in 0..7) {
                val p = board[nr * 8 + nc]
                if (p == '.') out.add(ChessMove(r, c, nr, nc))
                else { if (isEnemyPiece(p, white)) out.add(ChessMove(r, c, nr, nc)); break }
                nr += dr; nc += dc
            }
        }
    }

    private fun genKingMoves(r: Int, c: Int, white: Boolean, out: MutableList<ChessMove>) {
        for (dr in -1..1) for (dc in -1..1) {
            if (dr == 0 && dc == 0) continue
            val nr = r + dr; val nc = c + dc
            if (nr in 0..7 && nc in 0..7 && !isOwnPiece(board[nr * 8 + nc], white)) out.add(ChessMove(r, c, nr, nc))
        }
        val homeRow = if (white) 7 else 0
        if (r == homeRow && c == 4 && !isSquareAttacked(homeRow, 4, !white)) {
            if ((if (white) castleWK else castleBK) && board[homeRow * 8 + 5] == '.' && board[homeRow * 8 + 6] == '.' &&
                !isSquareAttacked(homeRow, 5, !white) && !isSquareAttacked(homeRow, 6, !white)
            ) out.add(ChessMove(homeRow, 4, homeRow, 6, isCastleKingSide = true))
            if ((if (white) castleWQ else castleBQ) && board[homeRow * 8 + 1] == '.' && board[homeRow * 8 + 2] == '.' &&
                board[homeRow * 8 + 3] == '.' && !isSquareAttacked(homeRow, 3, !white) && !isSquareAttacked(homeRow, 2, !white)
            ) out.add(ChessMove(homeRow, 4, homeRow, 2, isCastleQueenSide = true))
        }
    }
}
