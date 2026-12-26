package com.example.chesslab.chess.analysis

import com.example.chesslab.chess.model.Piece
import com.example.chesslab.chess.model.PieceColor
import com.example.chesslab.chess.model.PieceType
import com.example.chesslab.chess.model.Position
import com.example.chesslab.chess.model.Square
import com.example.chesslab.chess.rules.ChessRules
import com.example.chesslab.chess.rules.FenCodec
import java.util.Locale
import kotlin.math.abs
import kotlin.math.exp

/**
 * Classifies chess moves using an expected-points (`ep`) model from the mover's perspective,
 * with explicit forced-mate handling, sequential `MISS` detection, concrete `BLUNDER` guards,
 * and MultiPV gap detection. Pure and deterministic for unit testing.
 */
object MoveClassifier {

    // Win-probability / expected-points logistic curve constant:
    // ep = 1 / (1 + exp(-WIN_PROB_MULTIPLIER * cp)) from the mover's POV.
    const val WIN_PROB_MULTIPLIER = 0.00368208

    // Centipawn and mate score normalization bounds (kept strictly disjoint).
    const val CP_CLAMP = 50_000
    const val MATE_BASE_CP = 100_000
    const val MATE_STEP_CP = 100
    const val MATE_THRESHOLD_CP = 80_000

    // Single canonical piece-value table (centipawns) reused across SEE, material balance, and game phases.
    const val PIECE_VALUE_PAWN = 100
    const val PIECE_VALUE_KNIGHT = 320
    const val PIECE_VALUE_BISHOP = 320
    const val PIECE_VALUE_ROOK = 500
    const val PIECE_VALUE_QUEEN = 900
    const val PIECE_VALUE_KING = 20_000

    // 3. Brilliant (!!): sound non-pawn sacrifice keeping viable position with a safe alternative.
    const val BRILLIANT_WP_LOSS = 0.02
    const val BRILLIANT_MIN_WP_AFTER = 0.45
    const val BRILLIANT_MAX_WP_BEFORE = 0.90
    const val BRILLIANT_MIN_ALT_WP = 0.45
    const val BRILLIANT_SAC_MIN_CP = 200
    const val BRILLIANT_SAC_MIN_PIECE = 300

    // 4. Great (!): PV1 / near-PV1 move that uniquely swings/saves result class over MultiPV #2.
    const val GREAT_WP_LOSS = 0.01
    const val GREAT_WP_GAP = 0.15
    const val GREAT_RESULT_CLASS_THRESHOLD = 0.55
    const val GREAT_MAX_WP_BEFORE = 0.90

    private const val GREAT_DEFENDING_THRESHOLD = 1.0 - GREAT_RESULT_CLASS_THRESHOLD

    // 5. Miss (checked BEFORE Blunder and BEFORE Mistake):
    //    missed forced mate or winning edge >= 0.70 thrown to draw/loss (<= 0.50) or lost mate.
    const val MISS_MIN_EP_BEFORE = 0.70
    const val MISS_MIN_WP_LOSS = 0.10
    const val MISS_DRAW_LOSS_MAX_EP_AFTER = 0.50
    const val MISS_STILL_WINNING_MIN_EP_AFTER = 0.70
    const val MISS_UNKNOWN_PREV_MIN_EP_AFTER = 0.30
    const val MISS_PV_GAP_WP = 0.15

    // 6-8. Single canonical expected-points loss threshold set (mover POV).
    const val BEST_WP_LOSS = 0.005
    const val EXCELLENT_WP_LOSS = 0.02
    const val GOOD_WP_LOSS = 0.05
    const val INACCURACY_WP_LOSS = 0.10
    const val MISTAKE_WP_LOSS = 0.20
    const val BEST_TIE_CP_TOLERANCE = 1

    // 9. Blunder: wpLoss > 0.20 AND at least one concrete blunder condition.
    const val BLUNDER_MATERIAL_LOSS_CP = 200
    const val BLUNDER_CRITICAL_PAWN_LOSS_CP = 100
    const val BLUNDER_CRITICAL_PAWN_MIN_EP_BEFORE = 0.45
    const val BLUNDER_CRITICAL_PAWN_MAX_EP_AFTER = 0.35
    const val ENDGAME_MAX_NON_KING_PAWN_CP = 2600
    const val BLUNDER_WINNING_EP_BEFORE = 0.70
    const val BLUNDER_DRAW_LOSS_MAX_EP_AFTER = 0.50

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
     * Expected points (`ep`) in `[0.0, 1.0]` from a mover-perspective centipawn score.
     * Forced mate sentinels map cleanly to `1.0` (mover mates) and `0.0` (mover gets mated).
     */
    fun expectedPoints(moverCentipawns: Int): Double {
        return when {
            moverCentipawns >= MATE_THRESHOLD_CP -> 1.0
            moverCentipawns <= -MATE_THRESHOLD_CP -> 0.0
            else -> {
                val clamped = moverCentipawns.coerceIn(-CP_CLAMP, CP_CLAMP)
                1.0 / (1.0 + exp(-WIN_PROB_MULTIPLIER * clamped))
            }
        }
    }

    /**
     * Backward-compatible alias for [expectedPoints].
     */
    fun winProbability(moverCentipawns: Int): Double = expectedPoints(moverCentipawns)

    /**
     * Converts a White-perspective [EngineScore] (with optional normalized White cp fallback)
     * into mover-perspective expected points `[0.0, 1.0]`:
     * - mover mates in N -> `1.0`
     * - mover gets mated -> `0.0`
     */
    fun expectedPointsForMover(
        scoreWhitePov: EngineScore?,
        whiteCpFallback: Int?,
        mover: PieceColor,
        isBeforePosition: Boolean = false
    ): Double? {
        if (scoreWhitePov != null) {
            return when (scoreWhitePov) {
                is EngineScore.Centipawns -> {
                    val moverCp = if (mover == PieceColor.WHITE) scoreWhitePov.cp else -scoreWhitePov.cp
                    expectedPoints(moverCp.coerceIn(-CP_CLAMP, CP_CLAMP))
                }
                is EngineScore.MateIn -> when {
                    scoreWhitePov.moves == 0 -> if (isBeforePosition) 0.0 else 1.0
                    scoreWhitePov.moves > 0 -> if (mover == PieceColor.WHITE) 1.0 else 0.0
                    else -> if (mover == PieceColor.BLACK) 1.0 else 0.0
                }
            }
        }
        if (whiteCpFallback == null) return null
        val moverCp = if (mover == PieceColor.WHITE) whiteCpFallback else -whiteCpFallback
        return expectedPoints(moverCp)
    }

    /**
     * Per-move accuracy in `[0.0, 100.0]` using percentage-point expected-points loss.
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
        return moveAccuracy(expectedPoints(moverBefore), expectedPoints(moverAfter))
    }

    /**
     * Normalizes a UCI move string to canonical form for reliable equality comparison:
     * - trimmed & lowercased (preserving promotion suffix like `e7e8q`);
     * - king-and-rook castling encodings (`e1h1`/`e1a1`, `e8h8`/`e8a8`) mapped to standard
     *   king destination UCI (`e1g1`/`e1c1`, `e8g8`/`e8c8`) when [positionBefore] is absent
     *   or the moving piece is a king.
     */
    fun normalizeUci(uci: String?, positionBefore: Position? = null): String? {
        val normalized = uci?.trim()?.lowercase(Locale.US)?.takeIf { it.isNotEmpty() } ?: return null
        val isKingMove = if (positionBefore != null && normalized.length >= 4) {
            val fromSq = Square.parse(normalized.substring(0, 2))
            val piece = fromSq?.let { positionBefore.pieceAt(it) }
            piece == null || piece.type == PieceType.KING
        } else {
            true
        }
        if (!isKingMove) return normalized
        return when (normalized) {
            "e1h1" -> "e1g1"
            "e1a1" -> "e1c1"
            "e8h8" -> "e8g8"
            "e8a8" -> "e8c8"
            else -> normalized
        }
    }

    /**
     * Classifies [playedMoveUci] using before/after Stockfish evaluations (all normalized to
     * White's perspective externally and converted to [mover] POV internally).
     *
     * First-match precedence:
     * `FORCED -> BOOK -> BRILLIANT -> GREAT -> MISS -> BLUNDER -> MISTAKE -> INACCURACY -> BEST -> EXCELLENT -> GOOD`.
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
        isBookMove: Boolean = positionBefore != null && OpeningBook.isBookMove(positionBefore, playedMoveUci, plyNumber),
        isMaterialSacrifice: Boolean = false,
        thirdBestWhiteCpBefore: Int? = null,
        scoreBeforeWhitePov: EngineScore? = null,
        scoreAfterWhitePov: EngineScore? = null,
        previousOpponentClassification: MoveClassification? = null,
        netMaterialLossCp: Int? = null,
        secondBestMoveBeforeUci: String? = null,
        thirdBestMoveBeforeUci: String? = null,
        previousMoveToSquare: Square? = null,
        previousMoveWasCapture: Boolean = false
    ): MoveClassification {
        // 1. FORCED: only one legal move.
        if (legalMovesCount <= 1) return MoveClassification.FORCED

        val hadForcedMateBefore = hasMoverForcedMate(
            scoreWhitePov = scoreBeforeWhitePov,
            whiteCpFallback = whiteCpBefore,
            mover = mover,
            isBeforePosition = true
        )
        val hasForcedMateAfter = hasMoverForcedMate(
            scoreWhitePov = scoreAfterWhitePov,
            whiteCpFallback = whiteCpAfter,
            mover = mover,
            isBeforePosition = false
        )
        val lostForcedMate = hadForcedMateBefore && !hasForcedMateAfter

        val hadOpponentMateBefore = isOpponentForcedMate(
            scoreWhitePov = scoreBeforeWhitePov,
            whiteCpFallback = whiteCpBefore,
            mover = mover
        )
        val hasOpponentMateAfter = isOpponentForcedMate(
            scoreWhitePov = scoreAfterWhitePov,
            whiteCpFallback = whiteCpAfter,
            mover = mover
        )
        val allowsForcedMate = !hadOpponentMateBefore && hasOpponentMateAfter

        val deliversCheckmate = scoreAfterWhitePov == EngineScore.MateIn(0) || (
            scoreAfterWhitePov == null && whiteCpAfter != null &&
                if (mover == PieceColor.WHITE) whiteCpAfter >= MATE_BASE_CP else whiteCpAfter <= -MATE_BASE_CP
            )

        // 2. BOOK: popularity-filtered frequency book (never overrides checkmate or allowing mate).
        if (isBookMove && !allowsForcedMate && !deliversCheckmate) {
            return MoveClassification.BOOK
        }

        val normalizedPlayed = normalizeUci(playedMoveUci, positionBefore)
        val normalizedPv1 = normalizeUci(bestMoveBeforeUci, positionBefore)
        val normalizedPv2 = normalizeUci(secondBestMoveBeforeUci, positionBefore)
        val normalizedPv3 = normalizeUci(thirdBestMoveBeforeUci, positionBefore)

        val isPv1Move = normalizedPlayed != null && normalizedPv1 != null && normalizedPlayed == normalizedPv1
        val moverCpBefore = whiteCpBefore?.let { if (mover == PieceColor.WHITE) it else -it }
        val moverSecondCpBefore = secondBestWhiteCpBefore?.let { if (mover == PieceColor.WHITE) it else -it }
        val moverThirdCpBefore = thirdBestWhiteCpBefore?.let { if (mover == PieceColor.WHITE) it else -it }
        val isPv2Tie = normalizedPlayed != null && normalizedPv2 != null && normalizedPlayed == normalizedPv2 &&
            moverCpBefore != null && moverSecondCpBefore != null &&
            abs(moverCpBefore - moverSecondCpBefore) <= BEST_TIE_CP_TOLERANCE
        val isPv3Tie = normalizedPlayed != null && normalizedPv3 != null && normalizedPlayed == normalizedPv3 &&
            moverCpBefore != null && moverThirdCpBefore != null &&
            abs(moverCpBefore - moverThirdCpBefore) <= BEST_TIE_CP_TOLERANCE
        val isBestMove = isPv1Move || isPv2Tie || isPv3Tie

        val epBefore = expectedPointsForMover(
            scoreWhitePov = scoreBeforeWhitePov,
            whiteCpFallback = whiteCpBefore,
            mover = mover,
            isBeforePosition = true
        )
        val epAfter = expectedPointsForMover(
            scoreWhitePov = scoreAfterWhitePov,
            whiteCpFallback = whiteCpAfter,
            mover = mover,
            isBeforePosition = false
        )
        if (epBefore == null || epAfter == null) {
            return if (isBestMove) MoveClassification.BEST else MoveClassification.GOOD
        }

        val wpLoss = (epBefore - epAfter).coerceAtLeast(0.0)

        val isMateIn1Before = hadForcedMateBefore &&
            scoreBeforeWhitePov is EngineScore.MateIn &&
            abs(scoreBeforeWhitePov.moves) == 1
        val isMateOrCheckmate = deliversCheckmate || isMateIn1Before

        val playedToSquare = normalizedPlayed
            ?.takeIf { it.length >= 4 }
            ?.let { Square.parse(it.substring(2, 4)) }
        val playedFromSquare = normalizedPlayed
            ?.takeIf { it.length >= 4 }
            ?.let { Square.parse(it.substring(0, 2)) }

        val isRecapture = previousMoveWasCapture &&
            previousMoveToSquare != null &&
            playedToSquare != null &&
            playedToSquare == previousMoveToSquare

        val seeGain = if (positionBefore != null && normalizedPlayed != null) {
            seeMoveNetGain(positionBefore, normalizedPlayed)
        } else {
            null
        }
        val movedPieceBeforeValue = if (positionBefore != null && playedFromSquare != null) {
            positionBefore.pieceAt(playedFromSquare)?.let { pieceValueCp(it.type) } ?: 0
        } else {
            0
        }
        val capturedPieceValue = if (positionBefore != null && playedFromSquare != null && playedToSquare != null) {
            val moverPiece = positionBefore.pieceAt(playedFromSquare)
            if (moverPiece?.type == PieceType.PAWN && playedToSquare == positionBefore.enPassantSquare) {
                PIECE_VALUE_PAWN
            } else {
                positionBefore.pieceAt(playedToSquare)?.let { pieceValueCp(it.type) } ?: 0
            }
        } else {
            0
        }
        val isHangingPieceCapture = positionBefore != null &&
            capturedPieceValue >= BRILLIANT_SAC_MIN_PIECE &&
            (seeGain ?: 0) >= BRILLIANT_SAC_MIN_PIECE

        val activeSeeSacrifice = positionBefore != null &&
            movedPieceBeforeValue >= BRILLIANT_SAC_MIN_PIECE &&
            (seeGain ?: 0) <= -BRILLIANT_SAC_MIN_CP

        val passiveOrProvidedSacrifice =
            isMaterialSacrifice && (netMaterialLossCp == null || netMaterialLossCp >= BRILLIANT_SAC_MIN_CP)

        val isSoundSacrifice = !isRecapture &&
            !isHangingPieceCapture &&
            !isMateOrCheckmate &&
            (activeSeeSacrifice || passiveOrProvidedSacrifice)

        val secondBestEp = secondBestWhiteCpBefore?.let {
            expectedPoints(if (mover == PieceColor.WHITE) it else -it)
        }
        val thirdBestEp = thirdBestWhiteCpBefore?.let {
            expectedPoints(if (mover == PieceColor.WHITE) it else -it)
        }

        // 3. BRILLIANT (!!): sound sacrifice + best/near-best + viable after + not already won + safe alternative.
        val hasSafeAlternative = secondBestEp == null || secondBestEp >= BRILLIANT_MIN_ALT_WP
        if (isSoundSacrifice &&
            (isBestMove || wpLoss <= BRILLIANT_WP_LOSS) &&
            epAfter >= BRILLIANT_MIN_WP_AFTER &&
            epBefore < BRILLIANT_MAX_WP_BEFORE &&
            hasSafeAlternative
        ) {
            return MoveClassification.BRILLIANT
        }

        // 4. GREAT (!): PV1 (or within GREAT_WP_LOSS) with >= GREAT_WP_GAP over PV2 that changes/saves result class.
        val wpGap = if (secondBestEp != null) epBefore - secondBestEp else 0.0
        val turnsOrKeepsWin = secondBestEp != null &&
            epBefore >= GREAT_RESULT_CLASS_THRESHOLD &&
            secondBestEp < GREAT_RESULT_CLASS_THRESHOLD
        val savesDefendingPosition = secondBestEp != null &&
            epBefore >= GREAT_DEFENDING_THRESHOLD &&
            epAfter >= GREAT_DEFENDING_THRESHOLD &&
            secondBestEp < GREAT_DEFENDING_THRESHOLD
        val notAlreadyTrivial = secondBestEp != null && (
            epBefore < GREAT_MAX_WP_BEFORE ||
                secondBestEp < GREAT_RESULT_CLASS_THRESHOLD
            )
        if (!isRecapture &&
            !isHangingPieceCapture &&
            !isMateOrCheckmate &&
            secondBestEp != null &&
            (isPv1Move || wpLoss <= GREAT_WP_LOSS) &&
            epAfter >= GREAT_DEFENDING_THRESHOLD &&
            wpGap >= GREAT_WP_GAP &&
            (turnsOrKeepsWin || savesDefendingPosition) &&
            notAlreadyTrivial
        ) {
            return MoveClassification.GREAT
        }

        // 5. MISS (checked BEFORE Blunder and BEFORE Mistake):
        val opponentBlundered = previousOpponentClassification == MoveClassification.MISTAKE ||
            previousOpponentClassification == MoveClassification.BLUNDER
        val winningOpportunityExists = opponentBlundered || (
            previousOpponentClassification == null &&
                !allowsForcedMate &&
                (netMaterialLossCp ?: 0) < BLUNDER_MATERIAL_LOSS_CP &&
                (epAfter >= MISS_UNKNOWN_PREV_MIN_EP_AFTER ||
                    (secondBestEp != null && (epBefore - secondBestEp) >= MISS_PV_GAP_WP) ||
                    (thirdBestEp != null && (epBefore - thirdBestEp) >= MISS_PV_GAP_WP))
            )
        val threwAwayAdvantage = lostForcedMate ||
            (epAfter <= MISS_DRAW_LOSS_MAX_EP_AFTER && wpLoss >= MISS_MIN_WP_LOSS)

        if (!isBestMove &&
            !allowsForcedMate &&
            !deliversCheckmate &&
            (hadForcedMateBefore || epBefore >= MISS_MIN_EP_BEFORE) &&
            threwAwayAdvantage &&
            winningOpportunityExists
        ) {
            return MoveClassification.MISS
        }

        // 6. BLUNDER: wpLoss > MISTAKE_WP_LOSS (0.20) AND >= 1 concrete blunder condition.
        if (!isBestMove && wpLoss > MISTAKE_WP_LOSS) {
            val hasMaterialLossBlunder = (netMaterialLossCp ?: 0) >= BLUNDER_MATERIAL_LOSS_CP
            val isEndgame = positionBefore != null &&
                nonPawnMaterialTotalCp(positionBefore) <= ENDGAME_MAX_NON_KING_PAWN_CP
            val hasCriticalPawnBlunder = (netMaterialLossCp ?: 0) >= BLUNDER_CRITICAL_PAWN_LOSS_CP &&
                (isEndgame ||
                    (epBefore >= BLUNDER_CRITICAL_PAWN_MIN_EP_BEFORE &&
                        epAfter <= BLUNDER_CRITICAL_PAWN_MAX_EP_AFTER))
            val threwWinningToDrawOrLoss = epBefore >= BLUNDER_WINNING_EP_BEFORE &&
                epAfter <= BLUNDER_DRAW_LOSS_MAX_EP_AFTER
            val hasConcreteBlunder = hasMaterialLossBlunder ||
                hasCriticalPawnBlunder ||
                allowsForcedMate ||
                threwWinningToDrawOrLoss
            if (hasConcreteBlunder) {
                return MoveClassification.BLUNDER
            }
            // Quiet positional drop > 0.20 without concrete blunder condition caps at MISTAKE.
            return MoveClassification.MISTAKE
        }

        // 7. MISTAKE: wpLoss > INACCURACY_WP_LOSS (0.10) up to 0.20.
        if (!isBestMove && wpLoss > INACCURACY_WP_LOSS) {
            return MoveClassification.MISTAKE
        }

        // 8. INACCURACY: wpLoss > GOOD_WP_LOSS (0.05) up to 0.10 (or missed mate while still winning).
        if (!isBestMove &&
            (wpLoss > GOOD_WP_LOSS ||
                (lostForcedMate &&
                    epAfter >= MISS_STILL_WINNING_MIN_EP_AFTER &&
                    !allowsForcedMate &&
                    (netMaterialLossCp ?: 0) < BLUNDER_MATERIAL_LOSS_CP))
        ) {
            return MoveClassification.INACCURACY
        }

        // 9. BEST: played PV1 (normalized), tied PV2/PV3 within 1 cp, or wpLoss <= BEST_WP_LOSS when PV1 unknown.
        if (isBestMove || (normalizedPv1 == null && wpLoss <= BEST_WP_LOSS)) {
            return MoveClassification.BEST
        }

        // 10. EXCELLENT: not Best and wpLoss <= EXCELLENT_WP_LOSS (0.02).
        if (wpLoss <= EXCELLENT_WP_LOSS) {
            return MoveClassification.EXCELLENT
        }

        // 11. GOOD: wpLoss <= GOOD_WP_LOSS (0.05).
        return MoveClassification.GOOD
    }

    private fun hasMoverForcedMate(
        scoreWhitePov: EngineScore?,
        whiteCpFallback: Int?,
        mover: PieceColor,
        isBeforePosition: Boolean
    ): Boolean {
        if (scoreWhitePov != null) {
            return when (scoreWhitePov) {
                is EngineScore.Centipawns -> false
                is EngineScore.MateIn -> when {
                    scoreWhitePov.moves == 0 -> !isBeforePosition
                    scoreWhitePov.moves > 0 -> mover == PieceColor.WHITE
                    else -> mover == PieceColor.BLACK
                }
            }
        }
        if (whiteCpFallback == null) return false
        val moverCp = if (mover == PieceColor.WHITE) whiteCpFallback else -whiteCpFallback
        return moverCp >= MATE_THRESHOLD_CP
    }

    private fun isOpponentForcedMate(
        scoreWhitePov: EngineScore?,
        whiteCpFallback: Int?,
        mover: PieceColor
    ): Boolean {
        if (scoreWhitePov != null) {
            return when (scoreWhitePov) {
                is EngineScore.Centipawns -> false
                is EngineScore.MateIn -> when {
                    scoreWhitePov.moves == 0 -> false
                    scoreWhitePov.moves > 0 -> mover == PieceColor.BLACK
                    else -> mover == PieceColor.WHITE
                }
            }
        }
        if (whiteCpFallback == null) return false
        val moverCp = if (mover == PieceColor.WHITE) whiteCpFallback else -whiteCpFallback
        return moverCp <= -MATE_THRESHOLD_CP
    }

    /**
     * Converts a Principal Variation UCI move list starting from [position] into readable SAN moves.
     */
    fun toSanMoves(position: Position, uciMoves: List<String>, maxPlies: Int = 6): List<String> {
        if (uciMoves.isEmpty() || maxPlies <= 0) return emptyList()
        val result = mutableListOf<String>()
        var current = position
        for (uci in uciMoves.take(maxPlies)) {
            val matched = ChessRules.legalMoves(current).firstOrNull {
                it.uci.equals(uci, ignoreCase = true)
            } ?: break
            val applied = ChessRules.applyMove(current, matched).getOrNull() ?: break
            result.add(applied.san)
            current = applied.position
        }
        return result
    }

    /**
     * Formats a [PrincipalVariation] starting at [position] as a numbered chess line, e.g.
     * `12. Nf3 Nc6 13. Bb5` or `12... e5 13. Nf3`.
     */
    fun formatPvLine(position: Position, pv: PrincipalVariation, maxPlies: Int = 6): String {
        val sanList = if (pv.sanMoves.isNotEmpty()) {
            pv.sanMoves.take(maxPlies)
        } else {
            toSanMoves(position, pv.uciMoves, maxPlies)
        }
        if (sanList.isEmpty()) {
            return pv.uciMoves.take(maxPlies).joinToString(" ")
        }
        val sb = StringBuilder()
        var moveNumber = position.fullMoveNumber
        var side = position.sideToMove
        sanList.forEachIndexed { idx, san ->
            if (idx > 0) sb.append(' ')
            if (side == PieceColor.WHITE) {
                sb.append(moveNumber).append(". ").append(san)
                side = PieceColor.BLACK
            } else {
                if (idx == 0) {
                    sb.append(moveNumber).append("... ")
                }
                sb.append(san)
                side = PieceColor.WHITE
                moveNumber++
            }
        }
        return sb.toString()
    }

    /**
     * Canonical centipawn piece value using the single shared piece-value table.
     */
    fun pieceValueCp(type: PieceType): Int = when (type) {
        PieceType.PAWN -> PIECE_VALUE_PAWN
        PieceType.KNIGHT -> PIECE_VALUE_KNIGHT
        PieceType.BISHOP -> PIECE_VALUE_BISHOP
        PieceType.ROOK -> PIECE_VALUE_ROOK
        PieceType.QUEEN -> PIECE_VALUE_QUEEN
        PieceType.KING -> PIECE_VALUE_KING
    }

    /**
     * Static Exchange Evaluation (SEE) on [targetSquare] starting from [fenAfterMove].
     *
     * Simulates least-valuable-attacker-first captures on [targetSquare] alternating sides and
     * returns the net material gain in centipawns for the side that just moved into [fenAfterMove]
     * (negative when the piece on [targetSquare] is lost or sacrificed for less).
     */
    fun see(fenAfterMove: String, targetSquare: Square): Int {
        val posAfter = FenCodec.decode(fenAfterMove).getOrNull() ?: return 0
        return see(posAfter, targetSquare, initialCapturedValue = 0)
    }

    /**
     * Static Exchange Evaluation (SEE) on [targetSquare] starting from [positionAfterMove],
     * optionally seeding [initialCapturedValue] for the move that just landed on [targetSquare].
     */
    fun see(
        positionAfterMove: Position,
        targetSquare: Square,
        initialCapturedValue: Int = 0
    ): Int {
        val pieceOnTarget = positionAfterMove.pieceAt(targetSquare) ?: return initialCapturedValue
        val board = arrayOfNulls<Piece>(64)
        for (i in 0 until 64) {
            board[i] = positionAfterMove.squares[i]
        }
        val targetIdx = targetSquare.index
        val gain = IntArray(32)
        gain[0] = initialCapturedValue

        var currentTargetValue = pieceValueCp(pieceOnTarget.type)
        var currentSide = positionAfterMove.sideToMove
        var depth = 0

        while (depth < 31) {
            val attackerIdx = findLeastValuableAttackerIndex(board, targetIdx, currentSide)
            if (attackerIdx < 0) break
            val attackerPiece = board[attackerIdx] ?: break

            depth++
            gain[depth] = currentTargetValue - gain[depth - 1]
            board[attackerIdx] = null
            board[targetIdx] = attackerPiece

            currentTargetValue = pieceValueCp(attackerPiece.type)
            currentSide = currentSide.opposite
        }

        while (depth > 0) {
            gain[depth - 1] = -maxOf(-gain[depth - 1], gain[depth])
            depth--
        }
        return gain[0]
    }

    /**
     * Returns the mover's net material gain on the destination square of [playedMoveUci] from
     * [positionBefore], accounting for the initial capture (including en passant and promotion)
     * plus optimal alternating SEE exchanges on that square.
     */
    fun seeMoveNetGain(positionBefore: Position, playedMoveUci: String): Int {
        val normalized = normalizeUci(playedMoveUci, positionBefore) ?: return 0
        if (normalized.length < 4) return 0
        val fromSq = Square.parse(normalized.substring(0, 2)) ?: return 0
        val toSq = Square.parse(normalized.substring(2, 4)) ?: return 0
        val promo = if (normalized.length >= 5) PieceType.fromFenChar(normalized[4]) else null
        val legalMove = ChessRules.findLegalMove(positionBefore, fromSq, toSq, promo) ?: return 0

        val capturedValue = when {
            legalMove.isEnPassant -> PIECE_VALUE_PAWN
            else -> positionBefore.pieceAt(toSq)?.let { pieceValueCp(it.type) } ?: 0
        }
        val promotionBonus = if (legalMove.promotion != null) {
            pieceValueCp(legalMove.promotion) - PIECE_VALUE_PAWN
        } else {
            0
        }
        val applied = ChessRules.applyMove(positionBefore, legalMove).getOrNull() ?: return 0
        return see(
            positionAfterMove = applied.position,
            targetSquare = toSq,
            initialCapturedValue = capturedValue + promotionBonus
        )
    }

    /**
     * Determines whether [playedMoveUci] is a sound non-pawn sacrifice candidate (either directly
     * via SEE on its destination square, or passively when the opponent's PV1 reply wins a
     * minor/major piece `>= BRILLIANT_SAC_MIN_PIECE` with net loss `>= BRILLIANT_SAC_MIN_CP`).
     */
    fun isSoundSacrificeCandidate(
        positionBefore: Position,
        positionAfter: Position,
        playedMoveUci: String,
        afterPv1Moves: List<String>,
        netMaterialLossCp: Int,
        previousMoveToSquare: Square? = null,
        previousMoveWasCapture: Boolean = false
    ): Boolean {
        val normalized = normalizeUci(playedMoveUci, positionBefore) ?: return false
        if (normalized.length < 4) return false
        val fromSq = Square.parse(normalized.substring(0, 2)) ?: return false
        val toSq = Square.parse(normalized.substring(2, 4)) ?: return false

        if (previousMoveWasCapture && previousMoveToSquare != null && previousMoveToSquare == toSq) {
            return false
        }

        val movedPiece = positionBefore.pieceAt(fromSq) ?: return false
        val movedValue = pieceValueCp(movedPiece.type)
        val capturedValue = if (movedPiece.type == PieceType.PAWN && toSq == positionBefore.enPassantSquare) {
            PIECE_VALUE_PAWN
        } else {
            positionBefore.pieceAt(toSq)?.let { pieceValueCp(it.type) } ?: 0
        }

        val moveSeeGain = seeMoveNetGain(positionBefore, normalized)
        if (capturedValue >= BRILLIANT_SAC_MIN_PIECE && moveSeeGain >= BRILLIANT_SAC_MIN_PIECE) {
            return false
        }

        if (movedValue >= BRILLIANT_SAC_MIN_PIECE && moveSeeGain <= -BRILLIANT_SAC_MIN_CP) {
            return true
        }

        // Passive sacrifice: mover leaves another minor/major piece hanging cleanly to PV1 reply.
        val replyUci = afterPv1Moves.firstOrNull() ?: return false
        val replyNorm = normalizeUci(replyUci, positionAfter) ?: return false
        if (replyNorm.length < 4) return false
        val replyTo = Square.parse(replyNorm.substring(2, 4)) ?: return false
        val capturedByReply = positionAfter.pieceAt(replyTo) ?: return false
        if (capturedByReply.color == positionAfter.sideToMove) return false
        val capturedByReplyValue = pieceValueCp(capturedByReply.type)
        if (capturedByReplyValue < BRILLIANT_SAC_MIN_PIECE) return false

        val replySeeGain = seeMoveNetGain(positionAfter, replyNorm)
        return replySeeGain >= BRILLIANT_SAC_MIN_CP && netMaterialLossCp >= BRILLIANT_SAC_MIN_CP
    }

    private fun findLeastValuableAttackerIndex(
        board: Array<Piece?>,
        targetIdx: Int,
        side: PieceColor
    ): Int {
        val targetFile = targetIdx and 7
        val targetRank = targetIdx ushr 3

        // 1. Pawns
        val pawnRank = if (side == PieceColor.WHITE) targetRank - 1 else targetRank + 1
        if (pawnRank in 0..7) {
            val pawn = Piece.of(PieceType.PAWN, side)
            for (df in intArrayOf(-1, 1)) {
                val f = targetFile + df
                if (f in 0..7) {
                    val idx = (pawnRank shl 3) or f
                    if (board[idx] == pawn && isLegalCaptureOnBoard(board, side, idx, targetIdx)) {
                        return idx
                    }
                }
            }
        }

        // 2. Knights
        val knight = Piece.of(PieceType.KNIGHT, side)
        for (i in KNIGHT_OFFSETS.indices step 2) {
            val f = targetFile + KNIGHT_OFFSETS[i]
            val r = targetRank + KNIGHT_OFFSETS[i + 1]
            if (f in 0..7 && r in 0..7) {
                val idx = (r shl 3) or f
                if (board[idx] == knight && isLegalCaptureOnBoard(board, side, idx, targetIdx)) {
                    return idx
                }
            }
        }

        // 3. Bishops (diagonal rays)
        val bishop = Piece.of(PieceType.BISHOP, side)
        findRayAttacker(board, targetFile, targetRank, targetIdx, side, bishop, DIAGONAL_DIRS)?.let {
            return it
        }

        // 4. Rooks (orthogonal rays)
        val rook = Piece.of(PieceType.ROOK, side)
        findRayAttacker(board, targetFile, targetRank, targetIdx, side, rook, ORTHOGONAL_DIRS)?.let {
            return it
        }

        // 5. Queens (diagonal + orthogonal rays)
        val queen = Piece.of(PieceType.QUEEN, side)
        findRayAttacker(board, targetFile, targetRank, targetIdx, side, queen, ALL_RAY_DIRS)?.let {
            return it
        }

        // 6. King
        val king = Piece.of(PieceType.KING, side)
        for (i in ALL_RAY_DIRS.indices step 2) {
            val f = targetFile + ALL_RAY_DIRS[i]
            val r = targetRank + ALL_RAY_DIRS[i + 1]
            if (f in 0..7 && r in 0..7) {
                val idx = (r shl 3) or f
                if (board[idx] == king && isLegalCaptureOnBoard(board, side, idx, targetIdx)) {
                    return idx
                }
            }
        }

        return -1
    }

    private fun findRayAttacker(
        board: Array<Piece?>,
        targetFile: Int,
        targetRank: Int,
        targetIdx: Int,
        side: PieceColor,
        piece: Piece,
        dirs: IntArray
    ): Int? {
        for (i in dirs.indices step 2) {
            val df = dirs[i]
            val dr = dirs[i + 1]
            var f = targetFile + df
            var r = targetRank + dr
            while (f in 0..7 && r in 0..7) {
                val idx = (r shl 3) or f
                val occupant = board[idx]
                if (occupant != null) {
                    if (occupant == piece && isLegalCaptureOnBoard(board, side, idx, targetIdx)) {
                        return idx
                    }
                    break
                }
                f += df
                r += dr
            }
        }
        return null
    }

    private fun isLegalCaptureOnBoard(
        board: Array<Piece?>,
        side: PieceColor,
        fromIdx: Int,
        targetIdx: Int
    ): Boolean {
        val moving = board[fromIdx] ?: return false
        val prevTarget = board[targetIdx]
        board[fromIdx] = null
        board[targetIdx] = moving

        val kingPiece = Piece.of(PieceType.KING, side)
        var kingIdx = if (moving.type == PieceType.KING) targetIdx else -1
        if (kingIdx < 0) {
            for (i in 0 until 64) {
                if (board[i] == kingPiece) {
                    kingIdx = i
                    break
                }
            }
        }
        val inCheck = kingIdx >= 0 && isSquareAttackedOnBoard(board, kingIdx, side.opposite)

        board[fromIdx] = moving
        board[targetIdx] = prevTarget
        return !inCheck
    }

    private fun isSquareAttackedOnBoard(
        board: Array<Piece?>,
        sqIdx: Int,
        byColor: PieceColor
    ): Boolean {
        val file = sqIdx and 7
        val rank = sqIdx ushr 3

        val attackerPawn = Piece.of(PieceType.PAWN, byColor)
        val pawnRank = if (byColor == PieceColor.WHITE) rank - 1 else rank + 1
        if (pawnRank in 0..7) {
            if (file - 1 >= 0 && board[(pawnRank shl 3) or (file - 1)] == attackerPawn) return true
            if (file + 1 <= 7 && board[(pawnRank shl 3) or (file + 1)] == attackerPawn) return true
        }

        val attackerKnight = Piece.of(PieceType.KNIGHT, byColor)
        for (i in KNIGHT_OFFSETS.indices step 2) {
            val f = file + KNIGHT_OFFSETS[i]
            val r = rank + KNIGHT_OFFSETS[i + 1]
            if (f in 0..7 && r in 0..7 && board[(r shl 3) or f] == attackerKnight) return true
        }

        val attackerKing = Piece.of(PieceType.KING, byColor)
        for (i in ALL_RAY_DIRS.indices step 2) {
            val f = file + ALL_RAY_DIRS[i]
            val r = rank + ALL_RAY_DIRS[i + 1]
            if (f in 0..7 && r in 0..7 && board[(r shl 3) or f] == attackerKing) return true
        }

        val attackerBishop = Piece.of(PieceType.BISHOP, byColor)
        val attackerQueen = Piece.of(PieceType.QUEEN, byColor)
        for (i in DIAGONAL_DIRS.indices step 2) {
            val df = DIAGONAL_DIRS[i]
            val dr = DIAGONAL_DIRS[i + 1]
            var f = file + df
            var r = rank + dr
            while (f in 0..7 && r in 0..7) {
                val occupant = board[(r shl 3) or f]
                if (occupant != null) {
                    if (occupant == attackerBishop || occupant == attackerQueen) return true
                    break
                }
                f += df
                r += dr
            }
        }

        val attackerRook = Piece.of(PieceType.ROOK, byColor)
        for (i in ORTHOGONAL_DIRS.indices step 2) {
            val df = ORTHOGONAL_DIRS[i]
            val dr = ORTHOGONAL_DIRS[i + 1]
            var f = file + df
            var r = rank + dr
            while (f in 0..7 && r in 0..7) {
                val occupant = board[(r shl 3) or f]
                if (occupant != null) {
                    if (occupant == attackerRook || occupant == attackerQueen) return true
                    break
                }
                f += df
                r += dr
            }
        }

        return false
    }

    private val KNIGHT_OFFSETS = intArrayOf(
        -2, -1, -2, 1, -1, -2, -1, 2,
        1, -2, 1, 2, 2, -1, 2, 1
    )
    private val DIAGONAL_DIRS = intArrayOf(-1, -1, -1, 1, 1, -1, 1, 1)
    private val ORTHOGONAL_DIRS = intArrayOf(-1, 0, 1, 0, 0, -1, 0, 1)
    private val ALL_RAY_DIRS = intArrayOf(
        -1, -1, -1, 1, 1, -1, 1, 1,
        -1, 0, 1, 0, 0, -1, 0, 1
    )

    /**
     * Lightweight material balance check (White minus Black, in centipawns) used to detect
     * sacrifices and concrete material blunders.
     */
    fun materialBalanceWhiteCp(position: Position): Int {
        var score = 0
        for (sq in Square.ALL) {
            val piece = position.pieceAt(sq) ?: continue
            if (piece.type == PieceType.KING) continue
            val value = pieceValueCp(piece.type)
            score += if (piece.color == PieceColor.WHITE) value else -value
        }
        return score
    }

    /**
     * Total non-pawn, non-king material on the board (White + Black, in centipawns)
     * used to identify endgame positions where a single pawn loss can be a concrete blunder.
     */
    fun nonPawnMaterialTotalCp(position: Position): Int {
        var total = 0
        for (sq in Square.ALL) {
            val piece = position.pieceAt(sq) ?: continue
            if (piece.type != PieceType.PAWN && piece.type != PieceType.KING) {
                total += pieceValueCp(piece.type)
            }
        }
        return total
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

