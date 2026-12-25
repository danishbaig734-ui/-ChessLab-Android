package com.example.chesslab.chess.analysis

import com.example.chesslab.chess.model.PieceColor
import com.example.chesslab.chess.model.PieceType
import com.example.chesslab.chess.model.Position
import kotlin.math.abs

/**
 * Classifies a chess move from Stockfish evaluations (before and after the move) plus
 * basic tactical/position metadata. Pure and deterministic for unit testing.
 */
object MoveClassifier {

    /**
     * Converts a side-to-move [EngineScore] to centipawns from **White's** perspective.
     */
    fun toWhiteCentipawns(score: EngineScore?, sideToMove: PieceColor): Int? {
        if (score == null) return null
        val stmCp = when (score) {
            is EngineScore.Centipawns -> score.cp.coerceIn(-30_000, 30_000)
            is EngineScore.MateIn -> {
                val sign = if (score.moves >= 0) 1 else -1
                val dist = abs(score.moves).coerceIn(0, 100)
                sign * (29_000 - dist * 100)
            }
        }
        return if (sideToMove == PieceColor.WHITE) stmCp else -stmCp
    }

    /**
     * Classifies [playedMoveUci] using before/after Stockfish scores (from White's perspective).
     *
     * @param mover side that made the move
     * @param playedMoveUci UCI coordinate move string (e.g., `e2e4`)
     * @param bestMoveBeforeUci Stockfish's #1 move before the move was played
     * @param whiteCpBefore evaluation from White's perspective before the move
     * @param whiteCpAfter evaluation from White's perspective after the move
     * @param secondBestWhiteCpBefore optional MultiPV #2 evaluation before the move
     * @param legalMovesCount number of legal moves before the move was played
     * @param plyNumber 1-based ply number in the game
     * @param isBookHeuristic true if within standard opening book depth with negligible loss
     * @param isMaterialSacrifice true if the move offered material without immediate equal recapture
     */
    fun classify(
        mover: PieceColor,
        playedMoveUci: String,
        bestMoveBeforeUci: String?,
        whiteCpBefore: Int?,
        whiteCpAfter: Int?,
        secondBestWhiteCpBefore: Int? = null,
        legalMovesCount: Int = 2,
        plyNumber: Int = 99,
        isBookHeuristic: Boolean = false,
        isMaterialSacrifice: Boolean = false
    ): MoveClassification {
        if (legalMovesCount <= 1) return MoveClassification.FORCED

        if (whiteCpBefore == null || whiteCpAfter == null) {
            return if (bestMoveBeforeUci != null && bestMoveBeforeUci.equals(playedMoveUci, ignoreCase = true)) {
                MoveClassification.BEST
            } else {
                MoveClassification.CORRECT
            }
        }

        val moverBefore = if (mover == PieceColor.WHITE) whiteCpBefore else -whiteCpBefore
        val moverAfter = if (mover == PieceColor.WHITE) whiteCpAfter else -whiteCpAfter
        val cpLoss = (moverBefore - moverAfter).coerceAtLeast(0)
        val isBestMove = bestMoveBeforeUci != null && bestMoveBeforeUci.equals(playedMoveUci, ignoreCase = true)

        // Book move heuristic for opening moves with near-zero evaluation loss.
        if (isBookHeuristic && plyNumber <= 12 && cpLoss <= 25 && abs(moverAfter) <= 150) {
            return MoveClassification.BOOK
        }

        // Winning checkmate conversion or decisive forced win.
        if (moverAfter >= 20_000 && (isBestMove || cpLoss <= 25)) {
            return MoveClassification.WINNER
        }

        // Brilliant: sound best/near-best material sacrifice that maintains or improves advantage.
        if (isMaterialSacrifice && (isBestMove || cpLoss <= 20) && moverAfter >= -50) {
            return MoveClassification.BRILLIANT
        }

        // Great find: uniquely strong best move far ahead of the runner-up.
        val secondMoverBefore = secondBestWhiteCpBefore?.let {
            if (mover == PieceColor.WHITE) it else -it
        }
        val gapOverSecond = if (secondMoverBefore != null) moverBefore - secondMoverBefore else 0
        if (isBestMove && gapOverSecond >= 160 && moverAfter >= -30) {
            return MoveClassification.GREAT
        }

        // Missed a huge tactical win or mate that was available before the move.
        if (moverBefore >= 250 && moverAfter <= 70 && cpLoss >= 200) {
            return MoveClassification.MISS
        }

        if (isBestMove || cpLoss <= 15) {
            return if (abs(moverAfter) <= 20 && plyNumber > 16) {
                MoveClassification.EQUAL
            } else {
                MoveClassification.BEST
            }
        }

        return when {
            cpLoss <= 45 -> MoveClassification.EXCELLENT
            cpLoss <= 95 -> MoveClassification.GOOD
            cpLoss <= 185 -> MoveClassification.INACCURACY
            cpLoss <= 340 -> MoveClassification.MISTAKE
            else -> MoveClassification.BLUNDER
        }
    }

    /**
     * Lightweight material balance check (White minus Black, in centipawns) used to detect
     * potential sacrifices for the `BRILLIANT` classification.
     */
    fun materialBalanceWhiteCp(position: Position): Int {
        var score = 0
        for (sq in com.example.chesslab.chess.model.Square.ALL) {
            val piece = position.pieceAt(sq) ?: continue
            val value = when (piece.type) {
                PieceType.PAWN -> 100
                PieceType.KNIGHT -> 320
                PieceType.BISHOP -> 330
                PieceType.ROOK -> 500
                PieceType.QUEEN -> 900
                PieceType.KING -> 0
            }
            score += if (piece.color == PieceColor.WHITE) value else -value
        }
        return score
    }

    /**
     * Formats an [EngineScore] (always normalized to White's perspective) for compact display.
     */
    fun formatWhiteScore(score: EngineScore?): String? {
        return when (score) {
            null -> null
            is EngineScore.Centipawns -> {
                val pawns = score.cp / 100.0
                if (pawns > 0.0) String.format("+%.1f", pawns) else String.format("%.1f", pawns)
            }
            is EngineScore.MateIn -> {
                if (score.moves >= 0) "M${abs(score.moves)}" else "-M${abs(score.moves)}"
            }
        }
    }
}
