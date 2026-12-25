package com.example.chesslab.chess.analysis.stockfish

import com.example.chesslab.chess.analysis.EngineScore

/**
 * Configurable download locations and verification rules for Stockfish binaries.
 *
 * URLs are intentionally configurable per Android ABI (`arm64-v8a`, `armeabi-v7a`, `x86_64`)
 * so you can point at your hosted raw ELF binary or `.tar`/`.tar.gz` archive (e.g., from
 * official Stockfish GitHub releases). Recent Stockfish releases embed NNUE weights directly;
 * set [nnueUrl] only if your build requires an external `.nnue` file.
 */
data class StockfishDownloadConfig(
    val binaryUrlsByAbi: Map<String, String> = DEFAULT_BINARY_URLS,
    val sha256ByAbi: Map<String, String> = emptyMap(),
    val nnueUrl: String? = null,
    val nnueSha256: String? = null,
    val connectTimeoutMs: Long = 15_000L,
    val readTimeoutMs: Long = 30_000L,
    val minBinaryBytes: Long = 64L * 1024L,
    val minNnueBytes: Long = 64L * 1024L,
    val requiredFreeMarginBytes: Long = 32L * 1024L * 1024L,
    val maxRetries: Int = 2,
    val allowCleartextHttp: Boolean = false
) {
    companion object {
        val SUPPORTED_ABIS: List<String> = listOf("arm64-v8a", "armeabi-v7a", "x86_64")

        /**
         * Default empty map so the app never hits a guessed/broken URL out of the box.
         * Populate with your release binary URLs or enter a custom URL in Settings -> Engine.
         */
        val DEFAULT_BINARY_URLS: Map<String, String> = emptyMap()
    }
}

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
 * Verified local paths returned once Stockfish is permanently installed in app-private storage.
 */
data class StockfishAssets(
    val enginePath: String,
    val nnuePath: String?,
    val abi: String,
    val sizeBytes: Long
)

/**
 * Structured, user-friendly failure modes for download, verification, storage, and execution.
 */
sealed class StockfishError(val message: String, val cause: Throwable? = null) {
    class NoNetwork(message: String = "No internet connection available to download Stockfish.", cause: Throwable? = null) :
        StockfishError(message, cause)

    class Timeout(message: String = "Download timed out. Check your connection and retry.", cause: Throwable? = null) :
        StockfishError(message, cause)

    class HttpError(val code: Int, message: String = "Server returned HTTP $code while downloading Stockfish.") :
        StockfishError(message)

    class DiskFull(
        val availableBytes: Long,
        val requiredBytes: Long,
        message: String = "Not enough storage space to install Stockfish.",
        cause: Throwable? = null
    ) : StockfishError(message, cause)

    class CorruptFile(message: String = "Downloaded engine file was incomplete or corrupt.", cause: Throwable? = null) :
        StockfishError(message, cause)

    class UnsupportedAbi(
        val deviceAbis: List<String>,
        message: String = "No Stockfish binary is configured for this device ABI (${deviceAbis.joinToString()})."
    ) : StockfishError(message)

    class UrlNotConfigured(
        val abi: String,
        message: String = "No download URL is configured for ABI '$abi'. Set a Stockfish URL in Engine Settings."
    ) : StockfishError(message)

    class ArchiveExtractionFailed(message: String, cause: Throwable? = null) :
        StockfishError(message, cause)

    class ExecutionBlocked(
        message: String = "Android blocked executing Stockfish from app data storage (W^X / noexec policy on Android 10+).",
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
    data class Downloading(
        val progress: Float?,
        val bytesDownloaded: Long,
        val totalBytes: Long,
        val label: String
    ) : StockfishState

    data class Verifying(val label: String = "Verifying engine binary…") : StockfishState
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
