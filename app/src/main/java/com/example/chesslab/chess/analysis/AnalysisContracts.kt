package com.example.chesslab.chess.analysis

import com.example.chesslab.chess.model.GameMove
import com.example.chesslab.chess.model.Position
import kotlinx.coroutines.flow.Flow

/**
 * Future-proof contracts for Version 2 (Native Stockfish) and Version 3 (AI Chess Coach).
 * Intentionally contains NO engine or LLM implementation in Version 1.
 */
sealed interface EngineScore {
    data class Centipawns(val cp: Int) : EngineScore
    data class MateIn(val moves: Int) : EngineScore
}

data class PrincipalVariation(
    val rank: Int,
    val score: EngineScore,
    val uciMoves: List<String>,
    val sanMoves: List<String> = emptyList()
)

enum class MoveClassification {
    BRILLIANT,
    GREAT,
    BEST,
    EXCELLENT,
    GOOD,
    BOOK,
    INACCURACY,
    MISTAKE,
    BLUNDER,
    FORCED,
    MISS,
    WINNER,
    EQUAL,
    TRICKY,
    CORRECT
}

data class AnalysisOptions(
    val depth: Int = 18,
    val moveTimeMs: Long? = null,
    val multiPv: Int = 3
)

data class PositionAnalysis(
    val fen: String,
    val depth: Int,
    val nodes: Long,
    val bestMoveUci: String?,
    val principalVariations: List<PrincipalVariation>
)

interface ChessEngineAnalyzer {
    suspend fun start()
    fun analyzePosition(position: Position, options: AnalysisOptions): Flow<PositionAnalysis>
    suspend fun stop()
}

data class CoachingPositionContext(
    val fen: String,
    val lastMove: GameMove?,
    val analysis: PositionAnalysis,
    val moveClassification: MoveClassification?,
    val moveHistorySan: List<String>
)

interface ChessCoachService {
    suspend fun explainPosition(context: CoachingPositionContext, question: String?): String
}
