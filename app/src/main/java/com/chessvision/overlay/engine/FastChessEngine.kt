package com.chessvision.overlay.engine

/**
 * Pure-Kotlin iterative-deepening Alpha-Beta chess engine with Piece-Square Tables & MVV-LVA.
 * Serves as an instant, zero-dependency fallback if native Stockfish cannot run on a device.
 */
object FastChessEngine {

    private val pawnPst = intArrayOf(
        0, 0, 0, 0, 0, 0, 0, 0,
        50, 50, 50, 50, 50, 50, 50, 50,
        10, 10, 20, 30, 30, 20, 10, 10,
        5, 5, 10, 25, 25, 10, 5, 5,
        0, 0, 0, 20, 20, 0, 0, 0,
        5, -5, -10, 0, 0, -10, -5, 5,
        5, 10, 10, -20, -20, 10, 10, 5,
        0, 0, 0, 0, 0, 0, 0, 0
    )

    private val knightPst = intArrayOf(
        -50, -40, -30, -30, -30, -30, -40, -50,
        -40, -20, 0, 0, 0, 0, -20, -40,
        -30, 0, 10, 15, 15, 10, 0, -30,
        -30, 5, 15, 20, 20, 15, 5, -30,
        -30, 0, 15, 20, 20, 15, 0, -30,
        -30, 5, 10, 15, 15, 10, 5, -30,
        -40, -20, 0, 5, 5, 0, -20, -40,
        -50, -40, -30, -30, -30, -30, -40, -50
    )

    private val bishopPst = intArrayOf(
        -20, -10, -10, -10, -10, -10, -10, -20,
        -10, 0, 0, 0, 0, 0, 0, -10,
        -10, 0, 5, 10, 10, 5, 0, -10,
        -10, 5, 5, 10, 10, 5, 5, -10,
        -10, 0, 10, 10, 10, 10, 0, -10,
        -10, 10, 10, 10, 10, 10, 10, -10,
        -10, 5, 0, 0, 0, 0, 5, -10,
        -20, -10, -10, -10, -10, -10, -10, -20
    )

    fun findBestMove(state: ChessGameState, timeLimitMs: Long = 160L): EngineResult? {
        val legal = state.generateLegalMoves()
        if (legal.isEmpty()) return null

        val deadline = System.currentTimeMillis() + timeLimitMs.coerceIn(60L, 600L)
        var bestMove = legal[0]
        var bestScore = 0

        for (depth in 1..4) {
            if (System.currentTimeMillis() >= deadline && depth > 1) break
            var currentBest = bestMove
            var currentScore = Int.MIN_VALUE / 2
            var alpha = -100000
            val beta = 100000

            val ordered = orderMoves(state, legal, bestMove)
            var completed = true
            for (m in ordered) {
                if (System.currentTimeMillis() >= deadline && depth > 1) {
                    completed = false
                    break
                }
                val next = state.copy()
                next.applyMove(m)
                val score = -negamax(next, depth - 1, -beta, -alpha, deadline)
                if (score > currentScore) {
                    currentScore = score
                    currentBest = m
                }
                if (score > alpha) alpha = score
            }
            if (completed || depth == 1) {
                bestMove = currentBest
                bestScore = currentScore
            }
        }

        val pawns = bestScore / 100.0
        val evalText = if (pawns >= 0) String.format("+%.1f", pawns) else String.format("%.1f", pawns)
        return EngineResult(bestMove.toUci(), evalText, "AI")
    }

    private fun negamax(
        state: ChessGameState,
        depth: Int,
        alphaIn: Int,
        beta: Int,
        deadline: Long
    ): Int {
        if (depth == 0 || System.currentTimeMillis() >= deadline) {
            return evaluate(state)
        }
        val moves = state.generateLegalMoves()
        if (moves.isEmpty()) {
            return if (state.isCurrentKingInCheck()) -90000 - depth else 0
        }

        var alpha = alphaIn
        var best = Int.MIN_VALUE / 2
        val ordered = orderMoves(state, moves, null)
        for (m in ordered) {
            val next = state.copy()
            next.applyMove(m)
            val score = -negamax(next, depth - 1, -beta, -alpha, deadline)
            if (score > best) best = score
            if (score > alpha) alpha = score
            if (alpha >= beta) break
        }
        return best
    }

    private fun orderMoves(
        state: ChessGameState,
        moves: List<ChessMove>,
        pvMove: ChessMove?
    ): List<ChessMove> {
        return moves.sortedByDescending { m ->
            var s = 0
            if (pvMove != null && m == pvMove) s += 10000
            val victim = state.board[m.toRow * 8 + m.toCol]
            if (victim != '.') {
                s += 10 * pieceValue(victim) - pieceValue(state.board[m.fromRow * 8 + m.fromCol])
            }
            if (m.promotion != null) s += 800
            s
        }
    }

    private fun evaluate(state: ChessGameState): Int {
        var score = 0
        val b = state.board
        for (idx in 0 until 64) {
            val p = b[idx]
            if (p == '.') continue
            val isWhite = p in 'A'..'Z'
            val pstIdx = if (isWhite) idx else (7 - idx / 8) * 8 + (idx % 8)
            val base = pieceValue(p) + when (p.uppercaseChar()) {
                'P' -> pawnPst[pstIdx]
                'N' -> knightPst[pstIdx]
                'B' -> bishopPst[pstIdx]
                else -> 0
            }
            score += if (isWhite) base else -base
        }
        return if (state.whiteToMove) score else -score
    }

    private fun pieceValue(p: Char): Int = when (p.uppercaseChar()) {
        'P' -> 100
        'N' -> 320
        'B' -> 330
        'R' -> 500
        'Q' -> 900
        'K' -> 20000
        else -> 0
    }
}
