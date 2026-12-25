package com.example.chesslab.chess.analysis.stockfish

import com.example.chesslab.chess.analysis.AnalysisOptions
import com.example.chesslab.chess.analysis.ChessEngineAnalyzer
import com.example.chesslab.chess.analysis.EngineScore
import com.example.chesslab.chess.analysis.MoveClassification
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

/**
 * Coordinates [StockfishStorageManager] and [StockfishUciEngine] behind the app's
 * [ChessEngineAnalyzer] contract.
 *
 * - Call [ensureReady] repeatedly from anywhere; it checks persistent storage first and downloads
 *   at most once per install.
 * - Handles Android process death transparently: if the engine subprocess died, the next call
 *   relaunches directly from the persisted file path without touching the network.
 */
class StockfishEngineManager(
    val storageManager: StockfishStorageManager,
    val uciEngine: StockfishUciEngine = StockfishUciEngine(),
    initialEngineConfig: StockfishEngineConfig = StockfishEngineConfig()
) : ChessEngineAnalyzer {

    @Volatile
    var engineConfig: StockfishEngineConfig = initialEngineConfig
        private set

    private val _state = MutableStateFlow<StockfishState>(StockfishState.Idle)
    val state: StateFlow<StockfishState> = _state.asStateFlow()

    @Volatile
    private var cachedAssets: StockfishAssets? = null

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
     * 1. Checks persistent app-private storage (skips download if already valid).
     * 2. Downloads once if missing/corrupt.
     * 3. Starts (or restarts after process death) the Stockfish UCI subprocess.
     */
    suspend fun ensureReady(forceRedownload: Boolean = false): Result<StockfishAssets> {
        val assetsResult = storageManager.ensureEngineReady(forceRedownload = forceRedownload)
        val assets = assetsResult.getOrElse { ex ->
            val err = (ex as? StockfishException)?.error
                ?: StockfishError.IoFailure(ex.message ?: "Engine setup failed.", ex)
            _state.value = StockfishState.Error(
                error = err,
                retryable = err !is StockfishError.UnsupportedAbi && err !is StockfishError.DiskFull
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
                    retryable = err !is StockfishError.ExecutionBlocked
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

    override suspend fun start() {
        ensureReady(forceRedownload = false)
    }

    override fun analyzePosition(position: Position, options: AnalysisOptions): Flow<PositionAnalysis> = flow {
        val assets = ensureReady().getOrElse { throw it }
        val runConfig = engineConfig.copy(
            depth = options.depth,
            moveTimeMs = options.moveTimeMs,
            multiPv = options.multiPv
        )
        _state.value = StockfishState.Analyzing(assets, depth = 0)
        val result = uciEngine.analyzePosition(
            fen = position.toFen(),
            config = runConfig,
            onInfo = { info ->
                _state.value = StockfishState.Analyzing(assets, depth = info.depth)
            }
        ).getOrElse { ex ->
            val err = (ex as? StockfishException)?.error ?: StockfishError.ProcessDied(ex.message ?: "Analysis failed", ex)
            _state.value = StockfishState.Error(err, retryable = true)
            throw StockfishException(err)
        }

        _state.value = StockfishState.Ready(assets)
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
                fen = position.toFen(),
                depth = result.maxDepth,
                nodes = result.nodes,
                bestMoveUci = result.bestMove,
                principalVariations = pvs
            )
        )
    }

    /**
     * Evaluates a move by comparing Stockfish's evaluation before and after the move, returning
     * both the [MoveClassification] and normalized White-perspective score.
     */
    suspend fun evaluateMove(
        positionBefore: Position,
        positionAfter: Position,
        playedMoveUci: String,
        mover: PieceColor,
        legalMovesBeforeCount: Int,
        plyNumber: Int,
        isBookHeuristic: Boolean
    ): Result<Pair<MoveClassification, EngineScore?>> {
        val assets = ensureReady().getOrElse { return Result.failure(it) }
        _state.value = StockfishState.Analyzing(assets, depth = 0)

        val beforeRes = uciEngine.analyzePosition(
            fen = positionBefore.toFen(),
            config = engineConfig,
            onInfo = { _state.value = StockfishState.Analyzing(assets, depth = it.depth) }
        ).getOrElse { ex ->
            val err = (ex as? StockfishException)?.error ?: StockfishError.ProcessDied(ex.message ?: "Analysis failed", ex)
            _state.value = StockfishState.Error(err, retryable = true)
            return Result.failure(StockfishException(err))
        }

        val afterRes = uciEngine.analyzePosition(
            fen = positionAfter.toFen(),
            config = engineConfig.copy(multiPv = 1),
            onInfo = { _state.value = StockfishState.Analyzing(assets, depth = it.depth) }
        ).getOrElse { ex ->
            val err = (ex as? StockfishException)?.error ?: StockfishError.ProcessDied(ex.message ?: "Analysis failed", ex)
            _state.value = StockfishState.Error(err, retryable = true)
            return Result.failure(StockfishException(err))
        }

        _state.value = StockfishState.Ready(assets)

        val beforePv1 = beforeRes.infosByMultiPv[1]
        val beforePv2 = beforeRes.infosByMultiPv[2]
        val afterPv1 = afterRes.infosByMultiPv[1]

        val whiteCpBefore = MoveClassifier.toWhiteCentipawns(beforePv1?.score, positionBefore.sideToMove)
        val secondWhiteCpBefore = MoveClassifier.toWhiteCentipawns(beforePv2?.score, positionBefore.sideToMove)
        val whiteCpAfter = MoveClassifier.toWhiteCentipawns(afterPv1?.score, positionAfter.sideToMove)

        val whiteScoreAfter = normalizeToWhite(afterPv1?.score, positionAfter.sideToMove)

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
            isBookHeuristic = isBookHeuristic,
            isMaterialSacrifice = isSacrifice
        )
        return Result.success(classification to whiteScoreAfter)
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
