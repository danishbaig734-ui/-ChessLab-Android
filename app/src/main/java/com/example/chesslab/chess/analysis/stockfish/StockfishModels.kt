package com.example.chesslab.chess.analysis.stockfish

import com.example.chesslab.chess.analysis.EngineScore
import com.example.chesslab.chess.analysis.MoveClassification

/**
 * Runtime UCI search parameters for Stockfish.
 */
data class StockfishEngineConfig(
    val skillLevel: Int = 20,
    val depth: Int = 12,
    val moveTimeMs: Long? = null,
    val multiPv: Int = 3,
    val threads: Int = 1,
    val hashMb: Int = 32
) {
    val clampedSkillLevel: Int get() = skillLevel.coerceIn(0, 20)
    val clampedDepth: Int get() = depth.coerceIn(1, 30)
    val clampedMoveTimeMs: Long? get() = moveTimeMs?.coerceIn(50L, 60_000L)
    val clampedMultiPv: Int get() = multiPv.coerceIn(1, 5)
    val clampedThreads: Int get() = threads.coerceIn(1, 4)
    val clampedHashMb: Int get() = hashMb.coerceIn(8, 256)
}

/**
 * Verified local paths returned for the bundled Stockfish native library.
 */
data class StockfishAssets(
    val enginePath: String,
    val nnuePath: String? = null,
    val abi: String,
    val sizeBytes: Long
)

/**
 * Structured, user-friendly failure modes for bundled binary resolution and UCI execution.
 */
sealed class StockfishError(val message: String, val cause: Throwable? = null) {
    class BinaryNotBundled(
        message: String = "Stockfish binary not bundled",
        cause: Throwable? = null
    ) : StockfishError(message, cause)

    class UnsupportedAbi(
        val deviceAbis: List<String>,
        message: String = "No Stockfish binary is bundled for this device ABI (${deviceAbis.joinToString()})."
    ) : StockfishError(message)

    class ExecutionBlocked(
        message: String = "Android blocked executing Stockfish from nativeLibraryDir.",
        cause: Throwable? = null
    ) : StockfishError(message, cause)

    class ProcessDied(message: String = "Stockfish engine process exited unexpectedly.", cause: Throwable? = null) :
        StockfishError(message, cause)

    class InvalidState(message: String) : StockfishError(message)

    class IoFailure(message: String, cause: Throwable? = null) : StockfishError(message, cause)
}

class StockfishException(val error: StockfishError) : Exception(error.message, error.cause)

/**
 * High-level lifecycle state exposed to the ViewModel and UI.
 */
sealed interface StockfishState {
    data object Idle : StockfishState
    data object Checking : StockfishState
    data class Verifying(val label: String = "Verifying bundled engine…") : StockfishState
    data class Ready(val assets: StockfishAssets) : StockfishState
    data class Analyzing(val assets: StockfishAssets, val depth: Int = 0) : StockfishState
    data class Error(val error: StockfishError, val retryable: Boolean = true) : StockfishState
}

/**
 * Parsed UCI `info` line emitted while searching.
 */
data class UciInfo(
    val depth: Int = 0,
    val selDepth: Int = 0,
    val multiPv: Int = 1,
    val score: EngineScore? = null,
    val isLowerBound: Boolean = false,
    val isUpperBound: Boolean = false,
    val nodes: Long = 0L,
    val nps: Long = 0L,
    val timeMs: Long = 0L,
    val pv: List<String> = emptyList()
)

/**
 * Completed UCI `go` search result.
 */
data class UciResult(
    val bestMove: String?,
    val ponderMove: String?,
    val infosByMultiPv: Map<Int, UciInfo>,
    val maxDepth: Int,
    val nodes: Long
)

/**
 * Result of classifying a single move from before/after Stockfish evaluations.
 */
data class MoveEvaluationSummary(
    val beforeScoreWhiteCp: Int?,
    val afterScoreWhiteCp: Int?,
    val scoreAfter: EngineScore?,
    val bestMoveUci: String?,
    val centipawnLoss: Int?
)

/**
 * Result of classifying a single move from before/after Stockfish evaluations.
 */
data class MoveClassificationResult(
    val classification: MoveClassification,
    val scoreAfter: EngineScore?,
    val accuracy: Double?,
    val scoreBefore: EngineScore? = null,
    val principalVariationsBefore: List<com.example.chesslab.chess.analysis.PrincipalVariation> = emptyList(),
    val principalVariationsAfter: List<com.example.chesslab.chess.analysis.PrincipalVariation> = emptyList(),
    val bestMoveBeforeUci: String? = null,
    val bestMoveAfterUci: String? = null
)

