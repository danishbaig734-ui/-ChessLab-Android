package com.example.chesslab.chess.analysis

import androidx.compose.runtime.Immutable
import com.example.chesslab.chess.model.ChessGame
import com.example.chesslab.chess.model.PieceColor
import com.example.chesslab.chess.model.PieceType
import com.example.chesslab.chess.model.Position
import com.example.chesslab.chess.model.Square
import kotlin.math.roundToInt

@Immutable
data class EvalGraphPoint(
    val ply: Int,
    val wpWhite: Float,
    val classification: MoveClassification?
)

@Immutable
data class PhaseAccuracy(
    val label: String,
    val whiteAccuracy: Double?,
    val blackAccuracy: Double?
)

@Immutable
data class GameReviewSummary(
    val openingName: String?,
    val whiteName: String,
    val blackName: String,
    val result: String,
    val whiteAccuracy: Double?,
    val blackAccuracy: Double?,
    val whiteAcpl: Int?,
    val blackAcpl: Int?,
    val countsByClassification: Map<MoveClassification, Pair<Int, Int>>,
    val graphPoints: List<EvalGraphPoint>,
    val phases: List<PhaseAccuracy>,
    val analyzedPlies: Int,
    val totalPlies: Int
) {
    fun whiteCount(cls: MoveClassification): Int = countsByClassification[cls]?.first ?: 0
    fun blackCount(cls: MoveClassification): Int = countsByClassification[cls]?.second ?: 0
}

object GameReviewSummaryBuilder {

    // Display order mirroring familiar game review breakdowns using ChessLab's real MoveClassification tiers.
    val PRIMARY_ORDER: List<MoveClassification> = listOf(
        MoveClassification.BRILLIANT,
        MoveClassification.GREAT,
        MoveClassification.BEST,
        MoveClassification.EXCELLENT,
        MoveClassification.GOOD,
        MoveClassification.BOOK,
        MoveClassification.INACCURACY,
        MoveClassification.MISTAKE,
        MoveClassification.MISS,
        MoveClassification.BLUNDER
    )

    private const val ACPL_CLAMP_CP = 1000
    private const val ENDGAME_NON_PAWN_MATERIAL_THRESHOLD = 2600 // ~R+B+N total across both sides

    fun build(
        game: ChessGame,
        moveClassifications: Map<Int, MoveClassification>,
        moveEvaluationScores: Map<Int, EngineScore>,
        moveAccuracies: Map<Int, Double>,
        detectedOpening: OpeningInfo?
    ): GameReviewSummary {
        val whiteCounts = mutableMapOf<MoveClassification, Int>()
        val blackCounts = mutableMapOf<MoveClassification, Int>()
        val whiteAccList = mutableListOf<Double>()
        val blackAccList = mutableListOf<Double>()
        val whiteCpLosses = mutableListOf<Int>()
        val blackCpLosses = mutableListOf<Int>()

        val openingWhiteAcc = mutableListOf<Double>()
        val openingBlackAcc = mutableListOf<Double>()
        val midWhiteAcc = mutableListOf<Double>()
        val midBlackAcc = mutableListOf<Double>()
        val endWhiteAcc = mutableListOf<Double>()
        val endBlackAcc = mutableListOf<Double>()

        val moves = game.moves
        // Detect phase boundaries from actual game state (book/opening, middlegame, simplified endgame)
        val lastBookPly = moves.lastOrNull { moveClassifications[it.ply] == MoveClassification.BOOK }?.ply ?: 0
        val openingEndPly = maxOf(lastBookPly, minOf(moves.size, 16))
        val endgameStartPly = moves.firstOrNull { nonPawnMaterialTotal(it.resultingPosition) <= ENDGAME_NON_PAWN_MATERIAL_THRESHOLD }?.ply
            ?: (moves.size + 1)

        for (gm in moves) {
            val ply = gm.ply
            val cls = moveClassifications[ply]
            if (cls != null) {
                if (gm.side == PieceColor.WHITE) {
                    whiteCounts[cls] = (whiteCounts[cls] ?: 0) + 1
                } else {
                    blackCounts[cls] = (blackCounts[cls] ?: 0) + 1
                }
            }

            val acc = moveAccuracies[ply]
            if (acc != null) {
                if (gm.side == PieceColor.WHITE) {
                    whiteAccList.add(acc)
                    when {
                        ply >= endgameStartPly && moves.size >= 24 -> endWhiteAcc.add(acc)
                        ply <= openingEndPly -> openingWhiteAcc.add(acc)
                        else -> midWhiteAcc.add(acc)
                    }
                } else {
                    blackAccList.add(acc)
                    when {
                        ply >= endgameStartPly && moves.size >= 24 -> endBlackAcc.add(acc)
                        ply <= openingEndPly -> openingBlackAcc.add(acc)
                        else -> midBlackAcc.add(acc)
                    }
                }
            }

            val cpBefore = clampedWhiteCpForAcpl(moveEvaluationScores[ply - 1])
            val cpAfter = clampedWhiteCpForAcpl(moveEvaluationScores[ply])
            if (cpBefore != null && cpAfter != null) {
                val loss = if (gm.side == PieceColor.WHITE) {
                    (cpBefore - cpAfter).coerceAtLeast(0)
                } else {
                    (cpAfter - cpBefore).coerceAtLeast(0)
                }
                if (gm.side == PieceColor.WHITE) whiteCpLosses.add(loss) else blackCpLosses.add(loss)
            }
        }

        val countsMap = LinkedHashMap<MoveClassification, Pair<Int, Int>>()
        for (cls in MoveClassification.entries) {
            countsMap[cls] = (whiteCounts[cls] ?: 0) to (blackCounts[cls] ?: 0)
        }

        // Build eval graph points from start position through final ply
        val graphPoints = buildList(moves.size + 1) {
            val startEval = moveEvaluationScores[0]
            add(
                EvalGraphPoint(
                    ply = 0,
                    wpWhite = startEval?.let {
                        EvalBarMapper.whiteWinProbability(
                            EvalBarMapper.from(
                                com.example.chesslab.chess.model.GameStatus.Active,
                                startEval
                            )
                        )
                    } ?: 0.5f,
                    classification = null
                )
            )
            for (gm in moves) {
                val evalState = EvalBarMapper.from(gm.statusAfter, moveEvaluationScores[gm.ply])
                add(
                    EvalGraphPoint(
                        ply = gm.ply,
                        wpWhite = EvalBarMapper.whiteWinProbability(evalState),
                        classification = moveClassifications[gm.ply]
                    )
                )
            }
        }

        val phases = listOf(
            PhaseAccuracy(
                label = "Opening",
                whiteAccuracy = MoveClassifier.averageAccuracy(openingWhiteAcc),
                blackAccuracy = MoveClassifier.averageAccuracy(openingBlackAcc)
            ),
            PhaseAccuracy(
                label = "Middlegame",
                whiteAccuracy = MoveClassifier.averageAccuracy(midWhiteAcc),
                blackAccuracy = MoveClassifier.averageAccuracy(midBlackAcc)
            ),
            PhaseAccuracy(
                label = "Endgame",
                whiteAccuracy = MoveClassifier.averageAccuracy(endWhiteAcc),
                blackAccuracy = MoveClassifier.averageAccuracy(endBlackAcc)
            )
        )

        val openingLabel = detectedOpening?.name
            ?: game.headers.opening?.takeIf { it.isNotBlank() }

        return GameReviewSummary(
            openingName = openingLabel,
            whiteName = game.headers.white.ifBlank { "White" },
            blackName = game.headers.black.ifBlank { "Black" },
            result = game.resultToken.ifBlank { "*" },
            whiteAccuracy = MoveClassifier.averageAccuracy(whiteAccList),
            blackAccuracy = MoveClassifier.averageAccuracy(blackAccList),
            whiteAcpl = if (whiteCpLosses.isEmpty()) null else whiteCpLosses.average().roundToInt(),
            blackAcpl = if (blackCpLosses.isEmpty()) null else blackCpLosses.average().roundToInt(),
            countsByClassification = countsMap,
            graphPoints = graphPoints,
            phases = phases,
            analyzedPlies = moveClassifications.size.coerceAtMost(moves.size),
            totalPlies = moves.size
        )
    }

    private fun clampedWhiteCpForAcpl(score: EngineScore?): Int? = when (score) {
        null -> null
        is EngineScore.Centipawns -> score.cp.coerceIn(-ACPL_CLAMP_CP, ACPL_CLAMP_CP)
        is EngineScore.MateIn -> when {
            score.moves > 0 -> ACPL_CLAMP_CP
            score.moves < 0 -> -ACPL_CLAMP_CP
            else -> null
        }
    }

    private fun nonPawnMaterialTotal(position: Position): Int {
        var total = 0
        for (sq in Square.ALL) {
            val piece = position.pieceAt(sq) ?: continue
            total += when (piece.type) {
                PieceType.KNIGHT -> 320
                PieceType.BISHOP -> 330
                PieceType.ROOK -> 500
                PieceType.QUEEN -> 900
                else -> 0
            }
        }
        return total
    }
}
