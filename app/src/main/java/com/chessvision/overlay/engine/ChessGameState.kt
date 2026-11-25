package com.chessvision.overlay.engine

import kotlin.math.abs

data class ChessMove(
    val fromRow: Int,
    val fromCol: Int,
    val toRow: Int,
    val toCol: Int,
    val promotion: Char? = null,
    val isEnPassant: Boolean = false,
    val isCastleKingSide: Boolean = false,
    val isCastleQueenSide: Boolean = false
) {
    fun toUci(): String {
        val fFile = 'a' + fromCol
        val fRank = '8' - fromRow
        val tFile = 'a' + toCol
        val tRank = '8' - toRow
        return "$fFile$fRank$tFile$tRank${promotion ?: ""}"
    }

    fun affectedSquares(): Set<Int> {
        val set = mutableSetOf(fromRow * 8 + fromCol, toRow * 8 + toCol)
        if (isEnPassant) {
            set.add(fromRow * 8 + toCol)
        }
        if (isCastleKingSide) {
            set.add(fromRow * 8 + 7)
            set.add(fromRow * 8 + 5)
        }
        if (isCastleQueenSide) {
            set.add(fromRow * 8 + 0)
            set.add(fromRow * 8 + 3)
        }
        return set
    }
}

/**
 * Full-rules Kotlin chess state tracker for FEN generation and fast move-delta validation.
 * Board indexing: row 0 = rank 8 (Black back rank), row 7 = rank 1 (White back rank).
 * col 0 = file 'a', col 7 = file 'h'.
 */
class ChessGameState {

    val board = CharArray(64) { '.' }
    var whiteToMove: Boolean = true
        private set
    private var castleWK = true
    private var castleWQ = true
    private var castleBK = true
    private var castleBQ = true
    private var epSquare: Int = -1
    private var halfMoveClock = 0
    private var fullMoveNumber = 1

    init {
        reset()
    }

    fun reset() {
        loadFromFen("rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1")
    }

    fun loadFromFen(fen: String) {
        val parts = fen.trim().split(" ")
        val rows = parts[0].split("/")
        board.fill('.')
        for (r in 0 until 8) {
            var c = 0
            for (ch in rows[r]) {
                if (ch.isDigit()) {
                    c += ch - '0'
                } else {
                    if (c in 0..7) board[r * 8 + c] = ch
                    c++
                }
            }
        }
        whiteToMove = parts.getOrNull(1) != "b"
        val castling = parts.getOrNull(2) ?: "-"
        castleWK = 'K' in castling
        castleWQ = 'Q' in castling
        castleBK = 'k' in castling
        castleBQ = 'q' in castling
        val ep = parts.getOrNull(3) ?: "-"
        epSquare = if (ep.length == 2 && ep != "-") {
            val col = ep[0] - 'a'
            val row = '8' - ep[1]
            row * 8 + col
        } else {
            -1
        }
        halfMoveClock = parts.getOrNull(4)?.toIntOrNull() ?: 0
        fullMoveNumber = parts.getOrNull(5)?.toIntOrNull() ?: 1
    }

    fun toFen(): String {
        val sb = StringBuilder()
        for (r in 0 until 8) {
            var empty = 0
            for (c in 0 until 8) {
                val p = board[r * 8 + c]
                if (p == '.') {
                    empty++
                } else {
                    if (empty > 0) {
                        sb.append(empty)
                        empty = 0
                    }
                    sb.append(p)
                }
            }
            if (empty > 0) sb.append(empty)
            if (r < 7) sb.append('/')
        }
        sb.append(if (whiteToMove) " w " else " b ")
        val castling = buildString {
            if (castleWK) append('K')
            if (castleWQ) append('Q')
            if (castleBK) append('k')
            if (castleBQ) append('q')
        }.ifEmpty { "-" }
        sb.append(castling).append(' ')
        if (epSquare in 0..63) {
            val r = epSquare / 8
            val c = epSquare % 8
            sb.append('a' + c).append('8' - r)
        } else {
            sb.append('-')
        }
        sb.append(' ').append(halfMoveClock).append(' ').append(fullMoveNumber)
        return sb.toString()
    }

    fun setFromGrid(pieces: CharArray, nextWhiteToMove: Boolean) {
        if (pieces.size != 64) return
        pieces.copyInto(board)
        whiteToMove = nextWhiteToMove
        castleWK = board[7 * 8 + 4] == 'K' && board[7 * 8 + 7] == 'R'
        castleWQ = board[7 * 8 + 4] == 'K' && board[7 * 8 + 0] == 'R'
        castleBK = board[0 * 8 + 4] == 'k' && board[0 * 8 + 7] == 'r'
        castleBQ = board[0 * 8 + 4] == 'k' && board[0 * 8 + 0] == 'r'
        epSquare = -1
    }

    fun generateLegalMoves(): List<ChessMove> {
        val pseudo = generatePseudoLegalMoves(whiteToMove)
        return pseudo.filter { move ->
            val copy = cloneState()
            copy.applyMoveUnchecked(move)
            !copy.isKingInCheck(!copy.whiteToMove)
        }
    }

    fun applyMove(move: ChessMove) {
        applyMoveUnchecked(move)
    }

    private fun applyMoveUnchecked(move: ChessMove) {
        val fromIdx = move.fromRow * 8 + move.fromCol
        val toIdx = move.toRow * 8 + move.toCol
        val piece = board[fromIdx]
        val captured = board[toIdx]

        board[fromIdx] = '.'
        board[toIdx] = if (move.promotion != null) {
            if (whiteToMove) move.promotion.uppercaseChar() else move.promotion.lowercaseChar()
        } else {
            piece
        }

        if (move.isEnPassant) {
            board[move.fromRow * 8 + move.toCol] = '.'
        }
        if (move.isCastleKingSide) {
            board[move.fromRow * 8 + 7] = '.'
            board[move.fromRow * 8 + 5] = if (whiteToMove) 'R' else 'r'
        }
        if (move.isCastleQueenSide) {
            board[move.fromRow * 8 + 0] = '.'
            board[move.fromRow * 8 + 3] = if (whiteToMove) 'R' else 'r'
        }

        // Update castling rights
        if (piece == 'K') { castleWK = false; castleWQ = false }
        if (piece == 'k') { castleBK = false; castleBQ = false }
        if (fromIdx == 7 * 8 + 7 || toIdx == 7 * 8 + 7) castleWK = false
        if (fromIdx == 7 * 8 + 0 || toIdx == 7 * 8 + 0) castleWQ = false
        if (fromIdx == 0 * 8 + 7 || toIdx == 0 * 8 + 7) castleBK = false
        if (fromIdx == 0 * 8 + 0 || toIdx == 0 * 8 + 0) castleBQ = false

        // Update en passant square
        epSquare = if ((piece == 'P' || piece == 'p') && abs(move.toRow - move.fromRow) == 2) {
            ((move.fromRow + move.toRow) / 2) * 8 + move.fromCol
        } else {
            -1
        }

        if (piece == 'P' || piece == 'p' || captured != '.') {
            halfMoveClock = 0
        } else {
            halfMoveClock++
        }
        if (!whiteToMove) fullMoveNumber++
        whiteToMove = !whiteToMove
    }

    private fun cloneState(): ChessGameState {
        val c = ChessGameState()
        board.copyInto(c.board)
        c.whiteToMove = whiteToMove
        c.castleWK = castleWK
        c.castleWQ = castleWQ
        c.castleBK = castleBK
        c.castleBQ = castleBQ
        c.epSquare = epSquare
        c.halfMoveClock = halfMoveClock
        c.fullMoveNumber = fullMoveNumber
        return c
    }

    private fun isWhitePiece(p: Char) = p in 'A'..'Z'
    private fun isBlackPiece(p: Char) = p in 'a'..'z'
    private fun isOwnPiece(p: Char, white: Boolean) = if (white) isWhitePiece(p) else isBlackPiece(p)
    private fun isEnemyPiece(p: Char, white: Boolean) = if (white) isBlackPiece(p) else isWhitePiece(p)

    private fun isKingInCheck(whiteKing: Boolean): Boolean {
        val kingChar = if (whiteKing) 'K' else 'k'
        val idx = board.indexOf(kingChar)
        if (idx == -1) return true
        return isSquareAttacked(idx / 8, idx % 8, !whiteKing)
    }

    private fun isSquareAttacked(row: Int, col: Int, byWhite: Boolean): Boolean {
        // Pawn attacks
        val pawnRow = if (byWhite) row + 1 else row - 1
        val pawnChar = if (byWhite) 'P' else 'p'
        if (pawnRow in 0..7) {
            if (col - 1 >= 0 && board[pawnRow * 8 + col - 1] == pawnChar) return true
            if (col + 1 <= 7 && board[pawnRow * 8 + col + 1] == pawnChar) return true
        }
        // Knight attacks
        val knightChar = if (byWhite) 'N' else 'n'
        val kOffsets = arrayOf(-2 to -1, -2 to 1, -1 to -2, -1 to 2, 1 to -2, 1 to 2, 2 to -1, 2 to 1)
        for ((dr, dc) in kOffsets) {
            val nr = row + dr; val nc = col + dc
            if (nr in 0..7 && nc in 0..7 && board[nr * 8 + nc] == knightChar) return true
        }
        // King attacks
        val kingChar = if (byWhite) 'K' else 'k'
        for (dr in -1..1) for (dc in -1..1) {
            if (dr == 0 && dc == 0) continue
            val nr = row + dr; val nc = col + dc
            if (nr in 0..7 && nc in 0..7 && board[nr * 8 + nc] == kingChar) return true
        }
        // Rook / Queen orthogonal
        val rookChar = if (byWhite) 'R' else 'r'
        val queenChar = if (byWhite) 'Q' else 'q'
        val ortho = arrayOf(-1 to 0, 1 to 0, 0 to -1, 0 to 1)
        for ((dr, dc) in ortho) {
            var nr = row + dr; var nc = col + dc
            while (nr in 0..7 && nc in 0..7) {
                val p = board[nr * 8 + nc]
                if (p != '.') {
                    if (p == rookChar || p == queenChar) return true
                    break
                }
                nr += dr; nc += dc
            }
        }
        // Bishop / Queen diagonal
        val bishopChar = if (byWhite) 'B' else 'b'
        val diag = arrayOf(-1 to -1, -1 to 1, 1 to -1, 1 to 1)
        for ((dr, dc) in diag) {
            var nr = row + dr; var nc = col + dc
            while (nr in 0..7 && nc in 0..7) {
                val p = board[nr * 8 + nc]
                if (p != '.') {
                    if (p == bishopChar || p == queenChar) return true
                    break
                }
                nr += dr; nc += dc
            }
        }
        return false
    }

    private fun generatePseudoLegalMoves(white: Boolean): List<ChessMove> {
        val moves = mutableListOf<ChessMove>()
        for (r in 0 until 8) {
            for (c in 0 until 8) {
                val p = board[r * 8 + c]
                if (!isOwnPiece(p, white)) continue
                when (p.uppercaseChar()) {
                    'P' -> genPawnMoves(r, c, white, moves)
                    'N' -> genKnightMoves(r, c, white, moves)
                    'B' -> genSliderMoves(r, c, white, arrayOf(-1 to -1, -1 to 1, 1 to -1, 1 to 1), moves)
                    'R' -> genSliderMoves(r, c, white, arrayOf(-1 to 0, 1 to 0, 0 to -1, 0 to 1), moves)
                    'Q' -> genSliderMoves(
                        r, c, white,
                        arrayOf(-1 to -1, -1 to 1, 1 to -1, 1 to 1, -1 to 0, 1 to 0, 0 to -1, 0 to 1),
                        moves
                    )
                    'K' -> genKingMoves(r, c, white, moves)
                }
            }
        }
        return moves
    }

    private fun genPawnMoves(r: Int, c: Int, white: Boolean, out: MutableList<ChessMove>) {
        val dir = if (white) -1 else 1
        val startRow = if (white) 6 else 1
        val promoRow = if (white) 0 else 7
        val nr = r + dir
        if (nr !in 0..7) return

        // Single push
        if (board[nr * 8 + c] == '.') {
            if (nr == promoRow) {
                out.add(ChessMove(r, c, nr, c, promotion = 'q'))
            } else {
                out.add(ChessMove(r, c, nr, c))
                // Double push
                val nr2 = r + dir * 2
                if (r == startRow && board[nr2 * 8 + c] == '.') {
                    out.add(ChessMove(r, c, nr2, c))
                }
            }
        }
        // Captures
        for (dc in intArrayOf(-1, 1)) {
            val nc = c + dc
            if (nc !in 0..7) continue
            val targetIdx = nr * 8 + nc
            if (isEnemyPiece(board[targetIdx], white)) {
                if (nr == promoRow) {
                    out.add(ChessMove(r, c, nr, nc, promotion = 'q'))
                } else {
                    out.add(ChessMove(r, c, nr, nc))
                }
            } else if (targetIdx == epSquare) {
                out.add(ChessMove(r, c, nr, nc, isEnPassant = true))
            }
        }
    }

    private fun genKnightMoves(r: Int, c: Int, white: Boolean, out: MutableList<ChessMove>) {
        val offsets = arrayOf(-2 to -1, -2 to 1, -1 to -2, -1 to 2, 1 to -2, 1 to 2, 2 to -1, 2 to 1)
        for ((dr, dc) in offsets) {
            val nr = r + dr; val nc = c + dc
            if (nr in 0..7 && nc in 0..7 && !isOwnPiece(board[nr * 8 + nc], white)) {
                out.add(ChessMove(r, c, nr, nc))
            }
        }
    }

    private fun genSliderMoves(
        r: Int, c: Int, white: Boolean,
        dirs: Array<Pair<Int, Int>>,
        out: MutableList<ChessMove>
    ) {
        for ((dr, dc) in dirs) {
            var nr = r + dr; var nc = c + dc
            while (nr in 0..7 && nc in 0..7) {
                val p = board[nr * 8 + nc]
                if (p == '.') {
                    out.add(ChessMove(r, c, nr, nc))
                } else {
                    if (isEnemyPiece(p, white)) out.add(ChessMove(r, c, nr, nc))
                    break
                }
                nr += dr; nc += dc
            }
        }
    }

    private fun genKingMoves(r: Int, c: Int, white: Boolean, out: MutableList<ChessMove>) {
        for (dr in -1..1) for (dc in -1..1) {
            if (dr == 0 && dc == 0) continue
            val nr = r + dr; val nc = c + dc
            if (nr in 0..7 && nc in 0..7 && !isOwnPiece(board[nr * 8 + nc], white)) {
                out.add(ChessMove(r, c, nr, nc))
            }
        }
        // Castling
        val homeRow = if (white) 7 else 0
        if (r == homeRow && c == 4 && !isSquareAttacked(homeRow, 4, !white)) {
            val canKS = if (white) castleWK else castleBK
            if (canKS && board[homeRow * 8 + 5] == '.' && board[homeRow * 8 + 6] == '.' &&
                !isSquareAttacked(homeRow, 5, !white) && !isSquareAttacked(homeRow, 6, !white)
            ) {
                out.add(ChessMove(homeRow, 4, homeRow, 6, isCastleKingSide = true))
            }
            val canQS = if (white) castleWQ else castleBQ
            if (canQS && board[homeRow * 8 + 1] == '.' && board[homeRow * 8 + 2] == '.' &&
                board[homeRow * 8 + 3] == '.' &&
                !isSquareAttacked(homeRow, 3, !white) && !isSquareAttacked(homeRow, 2, !white)
            ) {
                out.add(ChessMove(homeRow, 4, homeRow, 2, isCastleQueenSide = true))
            }
        }
    }
}
