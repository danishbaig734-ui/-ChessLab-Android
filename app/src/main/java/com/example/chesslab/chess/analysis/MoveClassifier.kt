package com.example.chesslab.chess.analysis

import com.example.chesslab.chess.model.PieceColor
import com.example.chesslab.chess.model.PieceType
import com.example.chesslab.chess.model.Position
import com.example.chesslab.chess.model.Square
import java.util.Locale
import kotlin.math.abs
import kotlin.math.exp

/**
 * Classifies chess moves using a Lichess/Chess.com-style win-probability model and computes
 * per-move / per-side accuracy percentages. Pure and deterministic for unit testing.
 */
object MoveClassifier {

    // Win-probability logistic curve constant (standard Lichess centipawn -> win probability scale).
    const val WIN_PROB_MULTIPLIER = 0.00368208

    // Centipawn and mate score normalization bounds (kept strictly disjoint).
    const val CP_CLAMP = 50_000
    const val MATE_BASE_CP = 100_000
    const val MATE_STEP_CP = 100
    const val MATE_THRESHOLD_CP = 80_000

    // Brilliant: sound sacrifice with negligible WP loss, playable after, and not already crushing before.
    const val BRILLIANT_MAX_WP_LOSS = 0.02
    const val BRILLIANT_MIN_WP_AFTER = 0.45
    const val BRILLIANT_MAX_WP_BEFORE = 0.90

    // Great: best move with a decisive win-probability gap over MultiPV #2.
    const val GREAT_MIN_SECOND_GAP_WP = 0.15
    const val GREAT_MIN_WP_AFTER = 0.45
    const val GREAT_MAX_SECOND_WP_BEFORE = 0.85

    // Miss: missed forced mate or big winning advantage that dropped to a non-winning/drawish eval.
    const val MISS_MIN_WP_BEFORE = 0.72
    const val MISS_MAX_WP_AFTER = 0.65
    const val MISS_MIN_WP_AFTER = 0.30
    const val MISS_MIN_WP_LOSS = 0.12
    const val MISS_MATE_MAX_WP_AFTER = 0.75

    // Win-probability loss thresholds for standard quality tiers.
    const val BEST_MAX_WP_LOSS = 0.015
    const val EXCELLENT_MAX_WP_LOSS = 0.03
    const val GOOD_MAX_WP_LOSS = 0.06
    const val INACCURACY_MAX_WP_LOSS = 0.12
    const val MISTAKE_MAX_WP_LOSS = 0.22

    // Guard preventing +15 -> +5 or +10 -> +8 while still clearly winning from being flagged Blunder.
    const val STILL_WINNING_WP_AFTER = 0.82

    // Lichess accuracy curve constants (winPctDiff is in percentage points 0..100).
    const val ACCURACY_SCALE = 103.1668
    const val ACCURACY_DECAY = 0.04354
    const val ACCURACY_OFFSET = 3.1669

    /**
     * Converts a side-to-move [EngineScore] to centipawns from **White's** perspective.
     *
     * Mate scores map to `+/-(MATE_BASE_CP - moves * MATE_STEP_CP)` (strictly separated from
     * centipawn range `[-CP_CLAMP, CP_CLAMP]`), and `MateIn(0)` represents the side to move
     * already being checkmated (`-MATE_BASE_CP` before perspective flip).
     */
    fun toWhiteCentipawns(score: EngineScore?, sideToMove: PieceColor): Int? {
        if (score == null) return null
        val stmCp = when (score) {
            is EngineScore.Centipawns -> score.cp.coerceIn(-CP_CLAMP, CP_CLAMP)
            is EngineScore.MateIn -> when {
                score.moves > 0 -> MATE_BASE_CP - score.moves.coerceIn(1, 199) * MATE_STEP_CP
                score.moves < 0 -> -(MATE_BASE_CP - abs(score.moves).coerceIn(1, 199) * MATE_STEP_CP)
                else -> -MATE_BASE_CP
            }
        }
        return if (sideToMove == PieceColor.WHITE) stmCp else -stmCp
    }

    /**
     * Reconstructs a White-perspective [EngineScore] from normalized White centipawns produced by
     * [toWhiteCentipawns]. Mate sentinel values map back to [EngineScore.MateIn].
     */
    fun fromWhiteCentipawns(whiteCp: Int): EngineScore {
        return when {
            whiteCp >= MATE_THRESHOLD_CP -> {
                val moves = ((MATE_BASE_CP - whiteCp) / MATE_STEP_CP).coerceIn(0, 199)
                EngineScore.MateIn(moves)
            }
            whiteCp <= -MATE_THRESHOLD_CP -> {
                val moves = ((MATE_BASE_CP + whiteCp) / MATE_STEP_CP).coerceIn(0, 199)
                EngineScore.MateIn(-moves)
            }
            else -> EngineScore.Centipawns(whiteCp.coerceIn(-CP_CLAMP, CP_CLAMP))
        }
    }

    /**
     * Logistic win probability in `[0.0, 1.0]` from a mover-perspective centipawn score.
     */
    fun winProbability(moverCentipawns: Int): Double {
        val clamped = moverCentipawns.coerceIn(-MATE_BASE_CP, MATE_BASE_CP)
        return 1.0 / (1.0 + exp(-WIN_PROB_MULTIPLIER * clamped))
    }

    /**
     * Per-move accuracy in `[0.0, 100.0]` using percentage-point win-probability loss.
     */
    fun moveAccuracy(wpBefore: Double, wpAfter: Double): Double {
        val winPctDiff = ((wpBefore - wpAfter) * 100.0).coerceAtLeast(0.0)
        return (ACCURACY_SCALE * exp(-ACCURACY_DECAY * winPctDiff) - ACCURACY_OFFSET).coerceIn(0.0, 100.0)
    }

    /**
     * Plain arithmetic average of per-move accuracies for a side, or `null` when empty.
     */
    fun averageAccuracy(moveAccuracies: Collection<Double>): Double? {
        if (moveAccuracies.isEmpty()) return null
        return moveAccuracies.average().coerceIn(0.0, 100.0)
    }

    /**
     * Computes per-move accuracy for [mover] given White-perspective before/after centipawn scores.
     */
    fun computeMoveAccuracy(
        mover: PieceColor,
        whiteCpBefore: Int?,
        whiteCpAfter: Int?
    ): Double? {
        if (whiteCpBefore == null || whiteCpAfter == null) return null
        val moverBefore = if (mover == PieceColor.WHITE) whiteCpBefore else -whiteCpBefore
        val moverAfter = if (mover == PieceColor.WHITE) whiteCpAfter else -whiteCpAfter
        return moveAccuracy(winProbability(moverBefore), winProbability(moverAfter))
    }

    /**
     * Classifies [playedMoveUci] using before/after Stockfish scores (from White's perspective).
     *
     * Precedence (mutually exclusive):
     * `FORCED -> BOOK -> BRILLIANT -> GREAT -> MISS -> BEST -> EXCELLENT -> GOOD -> INACCURACY -> MISTAKE -> BLUNDER`.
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
        positionBefore: Position? = null,
        isBookMove: Boolean = positionBefore != null && OpeningBook.isBookMove(positionBefore, playedMoveUci),
        isMaterialSacrifice: Boolean = false
    ): MoveClassification {
        if (legalMovesCount <= 1) return MoveClassification.FORCED

        // 1. Book: fires ONLY when the move is present in the real OpeningBook dataset and does
        //    not deliver immediate checkmate or blunder directly into a forced mate (e.g. Fool's Mate).
        val allowsForcedMate = whiteCpBefore != null && whiteCpAfter != null &&
            if (mover == PieceColor.WHITE) {
                whiteCpBefore > -MATE_THRESHOLD_CP && whiteCpAfter <= -MATE_THRESHOLD_CP
            } else {
                whiteCpBefore < MATE_THRESHOLD_CP && whiteCpAfter >= MATE_THRESHOLD_CP
            }
        val deliversCheckmate = whiteCpAfter != null &&
            if (mover == PieceColor.WHITE) {
                whiteCpAfter >= MATE_BASE_CP
            } else {
                whiteCpAfter <= -MATE_BASE_CP
            }
        if (isBookMove && !allowsForcedMate && !deliversCheckmate) {
            return MoveClassification.BOOK
        }

        val isBestMove = bestMoveBeforeUci != null && bestMoveBeforeUci.equals(playedMoveUci, ignoreCase = true)
        if (whiteCpBefore == null || whiteCpAfter == null) {
            return if (isBestMove) MoveClassification.BEST else MoveClassification.GOOD
        }

        val moverBefore = if (mover == PieceColor.WHITE) whiteCpBefore else -whiteCpBefore
        val moverAfter = if (mover == PieceColor.WHITE) whiteCpAfter else -whiteCpAfter

        val wpBefore = winProbability(moverBefore)
        val wpAfter = winProbability(moverAfter)
        val wpLoss = (wpBefore - wpAfter).coerceAtLeast(0.0)

        // 2. Brilliant: sound sacrifice that preserves/improves a viable position and wasn't already crushing.
        if (isMaterialSacrifice &&
            (isBestMove || wpLoss <= BRILLIANT_MAX_WP_LOSS) &&
            wpAfter >= BRILLIANT_MIN_WP_AFTER &&
            wpBefore < BRILLIANT_MAX_WP_BEFORE
        ) {
            return MoveClassification.BRILLIANT
        }

        // 3. Great: best move uniquely stronger than MultiPV #2 when the game was still contested.
        val secondMoverBefore = secondBestWhiteCpBefore?.let {
            if (mover == PieceColor.WHITE) it else -it
        }
        val secondBestWpBefore = secondMoverBefore?.let { winProbability(it) }
        if (isBestMove &&
            secondBestWpBefore != null &&
            (wpBefore - secondBestWpBefore) >= GREAT_MIN_SECOND_GAP_WP &&
            wpAfter >= GREAT_MIN_WP_AFTER &&
            secondBestWpBefore < GREAT_MAX_SECOND_WP_BEFORE
        ) {
            return MoveClassification.GREAT
        }

        // 4. Miss: threw away a forced mate or clear winning edge into a drawish/non-winning range
        //    (without collapsing into a losing position, which stays Blunder).
        val hadForcedMateBefore = moverBefore >= MATE_THRESHOLD_CP
        val hasForcedMateAfter = moverAfter >= MATE_THRESHOLD_CP
        val missedForcedMate = hadForcedMateBefore && !hasForcedMateAfter &&
            wpAfter in MISS_MIN_WP_AFTER..MISS_MATE_MAX_WP_AFTER
        val missedBigAdvantage = !hadForcedMateBefore &&
            wpBefore >= MISS_MIN_WP_BEFORE &&
            wpAfter in MISS_MIN_WP_AFTER..MISS_MAX_WP_AFTER &&
            wpLoss >= MISS_MIN_WP_LOSS
        if (missedForcedMate || missedBigAdvantage) {
            return MoveClassification.MISS
        }

        // 5. Best / Excellent / Good / Inaccuracy / Mistake / Blunder.
        if (isBestMove || wpLoss <= BEST_MAX_WP_LOSS) {
            return MoveClassification.BEST
        }

        val rawTier = when {
            wpLoss <= EXCELLENT_MAX_WP_LOSS -> MoveClassification.EXCELLENT
            wpLoss <= GOOD_MAX_WP_LOSS -> MoveClassification.GOOD
            wpLoss <= INACCURACY_MAX_WP_LOSS -> MoveClassification.INACCURACY
            wpLoss <= MISTAKE_MAX_WP_LOSS -> MoveClassification.MISTAKE
            else -> MoveClassification.BLUNDER
        }

        // Never classify a move as BLUNDER if the mover remains overwhelmingly winning after the move
        // (e.g. +15 -> +5 or +10 -> +8).
        return if (rawTier == MoveClassification.BLUNDER && wpAfter >= STILL_WINNING_WP_AFTER) {
            MoveClassification.MISTAKE
        } else {
            rawTier
        }
    }

    /**
     * Lightweight material balance check (White minus Black, in centipawns) used to detect
     * potential sacrifices for the `BRILLIANT` classification.
     */
    fun materialBalanceWhiteCp(position: Position): Int {
        var score = 0
        for (sq in Square.ALL) {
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
                if (pawns > 0.0) String.format(Locale.US, "+%.1f", pawns) else String.format(Locale.US, "%.1f", pawns)
            }
            is EngineScore.MateIn -> when {
                score.moves == 0 -> "#"
                score.moves > 0 -> "M${score.moves}"
                else -> "-M${abs(score.moves)}"
            }
        }
    }
}
