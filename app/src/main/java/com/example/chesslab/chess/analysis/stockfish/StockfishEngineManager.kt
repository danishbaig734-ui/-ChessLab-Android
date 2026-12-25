package com.example.chesslab.chess.analysis.stockfish

import com.example.chesslab.chess.analysis.AnalysisOptions
import com.example.chesslab.chess.analysis.ChessEngineAnalyzer
import com.example.chesslab.chess.analysis.EngineScore
import com.example.chesslab.chess.analysis.MoveClassifier
import com.example.chesslab.chess.analysis.PositionAnalysis
import com.example.chesslab.chess.analysis.PrincipalVariation
import com.example.chesslab.chess.model.PieceColor
import com.example.chesslab.chess.model.PieceType
import com.example.chesslab.chess.model.Position
import com.example.chesslab.chess.model.Square
import com.example.chesslab.chess.rules.ChessRules
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Coordinates [StockfishStorageManager] and [StockfishUciEngine] behind the app's
 * [ChessEngineAnalyzer] contract.
 *
 * - Maintains a single long-lived UCI subprocess across analyses and restarts transparently if killed.
 * - Caches UCI evaluations by FEN + search parameters so identical/transposed positions and
 *   consecutive mainline plies are never evaluated twice.
 */
class StockfishEngineManager(
    val storageManager: StockfishStorageManager,
    val uciEngine: StockfishUciEngine = StockfishUciEngine(),
    initialEngineConfig: StockfishEngineConfig = StockfishEngineConfig()
) : ChessEngineAnalyzer {

    private data class PositionCacheKey(
        val fen: String,
        val depth: Int,
        val moveTimeMs: Long?,
        val multiPv: Int,
        val skillLevel: Int
    )

    companion object {
        private const val MAX_CACHE_ENTRIES = 512
    }

    @Volatile
    var engineConfig: StockfishEngineConfig = initialEngineConfig
        private set

    private val _state = MutableStateFlow<StockfishState>(StockfishState.Idle)
    val state: StateFlow<StockfishState> = _state.asStateFlow()

    @Volatile
    private var cachedAssets: StockfishAssets? = null

    private val cacheMutex = Mutex()
    private val positionCache = object : LinkedHashMap<PositionCacheKey, UciResult>(MAX_CACHE_ENTRIES, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<PositionCacheKey, UciResult>?): Boolean {
            return size > MAX_CACHE_ENTRIES
        }
    }

    /**
     * Checks local storage immediately (zero network) and reflects existing readiness in [state].
     */
    fun checkLocalAvailability(): StockfishAssets? {
        val existing = storageManager.findInstalledAssets()
        if (existing != null) {
            cachedAssets = existing
            _state.value = StockfishState.Ready(existing)
        }
        return existing
    }

    /**
     * Safe, idempotent "ensure engine is ready" entrypoint:
     * 1. Verifies `libstockfish.so` exists inside `applicationInfo.nativeLibraryDir`.
     * 2. Starts (or restarts after process death) the Stockfish UCI subprocess.
     */
    suspend fun ensureReady(): Result<StockfishAssets> {
        val assetsResult = storageManager.ensureEngineReady()
        val assets = assetsResult.getOrElse { ex ->
            val err = (ex as? StockfishException)?.error
                ?: StockfishError.IoFailure(ex.message ?: "Failed to prepare Stockfish.", ex)
            _state.value = StockfishState.Error(
                error = err,
                retryable = err !is StockfishError.BinaryNotBundled && err !is StockfishError.UnsupportedAbi
            )
            return Result.failure(StockfishException(err))
        }
        cachedAssets = assets

        if (!uciEngine.isRunning) {
            val startResult = uciEngine.start(
                enginePath = assets.enginePath,
                nnuePath = assets.nnuePath,
                config = engineConfig
            )
            startResult.getOrElse { ex ->
                val err = (ex as? StockfishException)?.error
                    ?: StockfishError.ProcessDied(ex.message ?: "Failed to start Stockfish.", ex)
                _state.value = StockfishState.Error(
                    error = err,
                    retryable = err !is StockfishError.ExecutionBlocked && err !is StockfishError.BinaryNotBundled
                )
                return Result.failure(StockfishException(err))
            }
        }

        _state.value = StockfishState.Ready(assets)
        return Result.success(assets)
    }

    suspend fun updateEngineConfig(newConfig: StockfishEngineConfig) {
        engineConfig = newConfig
        if (uciEngine.isRunning) {
            uciEngine.configure(newConfig)
        }
    }

    suspend fun clearPositionCache() {
        cacheMutex.withLock {
            positionCache.clear()
        }
    }

    override suspend fun start() {
        ensureReady()
    }

    override fun analyzePosition(position: Position, options: AnalysisOptions): Flow<PositionAnalysis> = flow {
        val assets = ensureReady().getOrElse { throw it }
        val runConfig = engineConfig.copy(
            depth = options.depth,
            moveTimeMs = options.moveTimeMs,
            multiPv = options.multiPv.coerceAtLeast(2)
        )
        val fen = position.toFen()
        val result = analyzeFenCached(fen, runConfig, assets).getOrElse { throw it }

        val pvs = result.infosByMultiPv.values
            .sortedBy { it.multiPv }
            .mapNotNull { info ->
                val score = info.score ?: return@mapNotNull null
                PrincipalVariation(
                    rank = info.multiPv,
                    score = score,
                    uciMoves = info.pv
                )
            }

        emit(
            PositionAnalysis(
                fen = fen,
                depth = result.maxDepth,
                nodes = result.nodes,
                bestMoveUci = result.bestMove,
                principalVariations = pvs
            )
        )
    }

    /**
     * Evaluates a move by comparing Stockfish's evaluation before and after the move, returning
     * the [MoveClassificationResult] (classification, White-perspective score, and move accuracy).
     *
     * Uses MultiPV >= 2 on both positions so that consecutive mainline plies reuse `positionAfter`
     * directly from the FEN cache as the next move's `positionBefore`.
     */
    suspend fun evaluateMove(
        positionBefore: Position,
        positionAfter: Position,
        playedMoveUci: String,
        mover: PieceColor,
        legalMovesBeforeCount: Int,
        plyNumber: Int
    ): Result<MoveClassificationResult> {
        val assets = ensureReady().getOrElse { return Result.failure(it) }
        val evalConfig = engineConfig.copy(multiPv = engineConfig.clampedMultiPv.coerceAtLeast(2))

        val beforeRes = analyzeFenCached(positionBefore.toFen(), evalConfig, assets).getOrElse {
            return Result.failure(it)
        }

        val beforePv1 = beforeRes.infosByMultiPv[1]
        val beforePv2 = beforeRes.infosByMultiPv[2]
        val whiteCpBefore = MoveClassifier.toWhiteCentipawns(beforePv1?.score, positionBefore.sideToMove)
        val secondWhiteCpBefore = MoveClassifier.toWhiteCentipawns(beforePv2?.score, positionBefore.sideToMove)
        val whiteScoreBefore = normalizeToWhite(beforePv1?.score, positionBefore.sideToMove)

        val legalMovesAfter = ChessRules.legalMoves(positionAfter)
        val whiteCpAfter: Int?
        val whiteScoreAfter: EngineScore?
        if (legalMovesAfter.isEmpty()) {
            // Terminal position (checkmate or stalemate): evaluate directly without querying UCI.
            val isCheckmate = ChessRules.isInCheck(positionAfter, positionAfter.sideToMove)
            if (isCheckmate) {
                whiteCpAfter = if (mover == PieceColor.WHITE) MoveClassifier.MATE_BASE_CP else -MoveClassifier.MATE_BASE_CP
                whiteScoreAfter = EngineScore.MateIn(0)
            } else {
                whiteCpAfter = 0
                whiteScoreAfter = EngineScore.Centipawns(0)
            }
        } else {
            val afterRes = analyzeFenCached(positionAfter.toFen(), evalConfig, assets).getOrElse {
                return Result.failure(it)
            }
            val afterPv1 = afterRes.infosByMultiPv[1]
            whiteCpAfter = MoveClassifier.toWhiteCentipawns(afterPv1?.score, positionAfter.sideToMove)
            whiteScoreAfter = normalizeToWhite(afterPv1?.score, positionAfter.sideToMove)
        }

        val matBefore = MoveClassifier.materialBalanceWhiteCp(positionBefore)
        val matAfter = MoveClassifier.materialBalanceWhiteCp(positionAfter)
        val moverMatDelta = if (mover == PieceColor.WHITE) matAfter - matBefore else matBefore - matAfter
        val isSacrifice = moverMatDelta <= -250 || isMovedPieceOfferedAsSacrifice(positionBefore, positionAfter, playedMoveUci)

        val classification = MoveClassifier.classify(
            mover = mover,
            playedMoveUci = playedMoveUci,
            bestMoveBeforeUci = beforeRes.bestMove,
            whiteCpBefore = whiteCpBefore,
            whiteCpAfter = whiteCpAfter,
            secondBestWhiteCpBefore = secondWhiteCpBefore,
            legalMovesCount = legalMovesBeforeCount,
            plyNumber = plyNumber,
            positionBefore = positionBefore,
            isMaterialSacrifice = isSacrifice
        )
        val moveAccuracy = MoveClassifier.computeMoveAccuracy(mover, whiteCpBefore, whiteCpAfter)
        return Result.success(
            MoveClassificationResult(
                classification = classification,
                scoreAfter = whiteScoreAfter,
                accuracy = moveAccuracy,
                scoreBefore = whiteScoreBefore
            )
        )
    }

    private suspend fun analyzeFenCached(
        fen: String,
        config: StockfishEngineConfig,
        assets: StockfishAssets
    ): Result<UciResult> {
        val key = PositionCacheKey(
            fen = fen,
            depth = config.clampedDepth,
            moveTimeMs = config.clampedMoveTimeMs,
            multiPv = config.clampedMultiPv,
            skillLevel = config.clampedSkillLevel
        )
        val cached = cacheMutex.withLock { positionCache[key] }
        if (cached != null) {
            return Result.success(cached)
        }

        _state.value = StockfishState.Analyzing(assets, depth = 0)
        val result = uciEngine.analyzePosition(
            fen = fen,
            config = config,
            onInfo = { _state.value = StockfishState.Analyzing(assets, depth = it.depth) }
        ).getOrElse { ex ->
            val err = (ex as? StockfishException)?.error ?: StockfishError.ProcessDied(ex.message ?: "Analysis failed", ex)
            _state.value = StockfishState.Error(err, retryable = true)
            return Result.failure(StockfishException(err))
        }
        _state.value = StockfishState.Ready(assets)

        if (result.infosByMultiPv.isNotEmpty()) {
            cacheMutex.withLock { positionCache[key] = result }
        }
        return Result.success(result)
    }

    private fun isMovedPieceOfferedAsSacrifice(
        positionBefore: Position,
        positionAfter: Position,
        playedMoveUci: String
    ): Boolean {
        if (playedMoveUci.length < 4) return false
        val toSq = Square.parse(playedMoveUci.substring(2, 4)) ?: return false
        val movedPiece = positionAfter.pieceAt(toSq) ?: return false
        val movedValue = pieceValueCp(movedPiece.type)
        if (movedValue < 300) return false
        val capturedValue = positionBefore.pieceAt(toSq)?.let { pieceValueCp(it.type) } ?: 0
        if (movedValue <= capturedValue + 100) return false
        return ChessRules.legalMoves(positionAfter).any { it.isCapture && it.to == toSq }
    }

    private fun pieceValueCp(type: PieceType): Int = when (type) {
        PieceType.PAWN -> 100
        PieceType.KNIGHT -> 320
        PieceType.BISHOP -> 330
        PieceType.ROOK -> 500
        PieceType.QUEEN -> 900
        PieceType.KING -> 0
    }

    private fun normalizeToWhite(score: EngineScore?, sideToMove: PieceColor): EngineScore? {
        if (score == null) return null
        if (sideToMove == PieceColor.WHITE) return score
        return when (score) {
            is EngineScore.Centipawns -> EngineScore.Centipawns(-score.cp)
            is EngineScore.MateIn -> EngineScore.MateIn(-score.moves)
        }
    }

    override suspend fun stop() {
        uciEngine.stop()
        val assets = cachedAssets
        if (assets != null && _state.value is StockfishState.Analyzing) {
            _state.value = StockfishState.Ready(assets)
        }
    }

    suspend fun quit() {
        uciEngine.quit()
        val assets = cachedAssets
        if (assets != null) {
            _state.value = StockfishState.Ready(assets)
        } else {
            _state.value = StockfishState.Idle
        }
    }
}
