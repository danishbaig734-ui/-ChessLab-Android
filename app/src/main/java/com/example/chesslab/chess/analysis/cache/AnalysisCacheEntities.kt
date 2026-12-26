package com.example.chesslab.chess.analysis.cache

import androidx.compose.runtime.Immutable
import androidx.room.Entity
import androidx.room.Index
import com.example.chesslab.chess.analysis.EngineScore
import com.example.chesslab.chess.analysis.MoveClassification
import com.example.chesslab.chess.analysis.PrincipalVariation

@Entity(
    tableName = "position_evaluations",
    primaryKeys = ["normalizedPos", "depth", "multiPv", "skillLevel", "moveTimeMs"],
    indices = [Index(value = ["lastAccessAt"])]
)
data class PositionEvalEntity(
    val normalizedPos: String,
    val depth: Int,
    val multiPv: Int,
    val skillLevel: Int,
    val moveTimeMs: Long,
    val whiteCp: Int?,
    val mateInWhitePov: Int?,
    val scoreKind: String,
    val scoreValue: Int,
    val bestMoveUci: String?,
    val multiPvJson: String,
    val createdAt: Long,
    val lastAccessAt: Long
)

@Entity(
    tableName = "move_classifications",
    primaryKeys = ["parentNormalizedPos", "moveUci", "depth", "multiPv", "skillLevel", "moveTimeMs"],
    indices = [Index(value = ["lastAccessAt"])]
)
data class MoveClassificationEntity(
    val parentNormalizedPos: String,
    val moveUci: String,
    val depth: Int,
    val multiPv: Int,
    val skillLevel: Int,
    val moveTimeMs: Long,
    val label: String,
    val wpBefore: Double,
    val wpAfter: Double,
    val accuracy: Double?,
    val whiteCpBefore: Int?,
    val whiteCpAfter: Int?,
    val scoreAfterKind: String?,
    val scoreAfterValue: Int,
    val bestMoveBeforeUci: String?,
    val createdAt: Long,
    val lastAccessAt: Long
)

data class CachedPositionEval(
    val normalizedPos: String,
    val depth: Int,
    val multiPv: Int,
    val skillLevel: Int,
    val moveTimeMs: Long?,
    val scoreWhitePov: EngineScore,
    val clampedWhiteCp: Int?,
    val mateInWhitePov: Int?,
    val bestMoveUci: String?,
    val principalVariations: List<PrincipalVariation>,
    val timestamp: Long
)

data class CachedMoveClassification(
    val parentNormalizedPos: String,
    val moveUci: String,
    val depth: Int,
    val multiPv: Int,
    val skillLevel: Int,
    val moveTimeMs: Long?,
    val classification: MoveClassification,
    val wpBefore: Double,
    val wpAfter: Double,
    val accuracy: Double?,
    val whiteCpBefore: Int?,
    val whiteCpAfter: Int?,
    val scoreAfterWhitePov: EngineScore?,
    val bestMoveBeforeUci: String?,
    val timestamp: Long
)

@Immutable
data class AnalysisCacheStats(
    val positionCount: Int = 0,
    val classificationCount: Int = 0,
    val sizeBytes: Long = 0L
) {
    val isEmpty: Boolean get() = positionCount == 0 && classificationCount == 0
}

@Immutable
sealed interface MoveFeedbackState {
    data object Unanalyzed : MoveFeedbackState
    data object Analyzing : MoveFeedbackState
    data class Cached(
        val classification: MoveClassification,
        val score: EngineScore?,
        val accuracy: Double? = null
    ) : MoveFeedbackState
}

@Immutable
sealed interface MainlineAnalysisState {
    data object Idle : MainlineAnalysisState
    data class Running(val completed: Int, val total: Int) : MainlineAnalysisState
    data class Cancelled(val completed: Int, val total: Int) : MainlineAnalysisState
    data class Completed(val total: Int) : MainlineAnalysisState
}
