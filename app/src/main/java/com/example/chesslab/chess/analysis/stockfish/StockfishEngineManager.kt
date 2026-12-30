package com.example.chesslab.chess.analysis.stockfish

import com.example.chesslab.chess.analysis.AnalysisOptions
import com.example.chesslab.chess.analysis.ChessEngineAnalyzer
import com.example.chesslab.chess.analysis.EngineScore
import com.example.chesslab.chess.analysis.MoveClassification
import com.example.chesslab.chess.analysis.MoveClassifier
import com.example.chesslab.chess.analysis.PositionAnalysis
import com.example.chesslab.chess.analysis.PrincipalVariation
import com.example.chesslab.chess.analysis.cache.AnalysisCache
import com.example.chesslab.chess.analysis.cache.CachedMoveClassification
import com.example.chesslab.chess.analysis.cache.CachedPositionEval
import com.example.chesslab.chess.model.PieceColor
import com.example.chesslab.chess.model.Position
import com.example.chesslab.chess.model.Square
import com.example.chesslab.chess.rules.ChessRules
import com.example.chesslab.chess.rules.FenCodec
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.isActive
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
    initialEngineConfig: StockfishEngineConfig = StockfishEngineConfig(),
    @Volatile var analysisCache: AnalysisCache? = null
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
            multiPv = options.multiPv.coerceAtLeast(3)
        )
        val fen = position.toFen()
        val normKey = FenCodec.toNormalizedPositionKey(position)
        val result = analyzeFenCached(normKey, fen, runConfig, assets).getOrElse { throw it }

        val pvs = toWhitePrincipalVariations(result, position.sideToMove, position)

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
     * Cache-only position lookup (never launches or queries Stockfish).
     */
    suspend fun getCachedPositionEval(
        position: Position,
        config: StockfishEngineConfig = engineConfig
    ): CachedPositionEval? {
        val evalConfig = config.copy(multiPv = config.clampedMultiPv.coerceAtLeast(3))
        return enrichWithSan(position, analysisCache?.getPositionEval(position, evalConfig, minMultiPv = evalConfig.clampedMultiPv))
    }

    suspend fun getCachedPositionEvalAnyDepth(
        position: Position,
        config: StockfishEngineConfig = engineConfig
    ): CachedPositionEval? {
        val evalConfig = config.copy(multiPv = config.clampedMultiPv.coerceAtLeast(3))
        return enrichWithSan(position, analysisCache?.getPositionEvalAnyDepth(position, evalConfig, minMultiPv = evalConfig.clampedMultiPv))
    }

    /**
     * Cache-only move classification lookup (never launches or queries Stockfish).
     */
    suspend fun getCachedMoveClassification(
        parentPosition: Position,
        moveUci: String,
        config: StockfishEngineConfig = engineConfig
    ): CachedMoveClassification? {
        val evalConfig = config.copy(multiPv = config.clampedMultiPv.coerceAtLeast(3))
        return analysisCache?.getMoveClassification(parentPosition, moveUci, evalConfig, minMultiPv = evalConfig.clampedMultiPv)
    }

    suspend fun getCachedMoveClassificationAnyDepth(
        parentPosition: Position,
        moveUci: String,
        config: StockfishEngineConfig = engineConfig
    ): CachedMoveClassification? {
        val evalConfig = config.copy(multiPv = config.clampedMultiPv.coerceAtLeast(3))
        return analysisCache?.getMoveClassificationAnyDepth(parentPosition, moveUci, evalConfig, minMultiPv = evalConfig.clampedMultiPv)
    }

    /**
     * Evaluates a move by comparing Stockfish's evaluation before and after the move, returning
     * the [MoveClassificationResult] (classification, White-perspective score, move accuracy,
     * and MultiPV 3 lines before/after).
     *
     * Checks persistent [analysisCache] first so already-evaluated transpositions and cached plies
     * return immediately with zero UCI searches. Otherwise uses MultiPV >= 3 via the single
     * long-lived UCI process and persists both position evaluations and move classification.
     */
    suspend fun evaluateMove(
        positionBefore: Position,
        positionAfter: Position,
        playedMoveUci: String,
        mover: PieceColor,
        legalMovesBeforeCount: Int,
        plyNumber: Int,
        bypassCache: Boolean = false,
        previousOpponentClassification: MoveClassification? = null,
        previousMoveToSquare: Square? = null,
        previousMoveWasCapture: Boolean = false
    ): Result<MoveClassificationResult> {
        val evalConfig = engineConfig.copy(multiPv = engineConfig.clampedMultiPv.coerceAtLeast(3))
        val cache = analysisCache

        val legalMovesAfter = ChessRules.legalMoves(positionAfter)
        val isTerminalAfter = legalMovesAfter.isEmpty()

        // Fast-path: check persistent disk cache before touching Stockfish at all.
        val cachedBefore = if (!bypassCache) {
            enrichWithSan(positionBefore, cache?.getPositionEval(positionBefore, evalConfig, minMultiPv = evalConfig.clampedMultiPv))
        } else null
        val cachedAfter = if (!bypassCache && !isTerminalAfter) {
            enrichWithSan(positionAfter, cache?.getPositionEval(positionAfter, evalConfig, minMultiPv = evalConfig.clampedMultiPv))
        } else null
        val cachedClass = if (!bypassCache) {
            cache?.getMoveClassification(
                parentPosition = positionBefore,
                moveUci = playedMoveUci,
                config = evalConfig,
                minMultiPv = evalConfig.clampedMultiPv
            )
        } else null
        if (cachedClass != null && (isTerminalAfter || cachedAfter != null)) {
            val scoreAfter = if (isTerminalAfter) {
                if (ChessRules.isInCheck(positionAfter, positionAfter.sideToMove)) {
                    EngineScore.MateIn(0)
                } else {
                    EngineScore.Centipawns(0)
                }
            } else {
                cachedAfter?.scoreWhitePov ?: cachedClass.scoreAfterWhitePov
            }
            val scoreBefore = cachedBefore?.scoreWhitePov
                ?: cachedClass.whiteCpBefore?.let { MoveClassifier.fromWhiteCentipawns(it) }
            val pvsBefore = cachedBefore?.principalVariations ?: emptyList()
            val pvsAfter = if (isTerminalAfter) emptyList() else cachedAfter?.principalVariations ?: emptyList()

            val effectiveClassification = if (previousOpponentClassification != null && cachedBefore != null) {
                val whiteCpBeforeCached = MoveClassifier.toWhiteCentipawns(scoreBefore, PieceColor.WHITE)
                val secondWhiteCpCached = MoveClassifier.toWhiteCentipawns(
                    pvsBefore.firstOrNull { it.rank == 2 }?.score,
                    PieceColor.WHITE
                )
                val thirdWhiteCpCached = MoveClassifier.toWhiteCentipawns(
                    pvsBefore.firstOrNull { it.rank == 3 }?.score,
                    PieceColor.WHITE
                )
                val whiteCpAfterCached = if (isTerminalAfter) {
                    if (ChessRules.isInCheck(positionAfter, positionAfter.sideToMove)) {
                        if (mover == PieceColor.WHITE) MoveClassifier.MATE_BASE_CP else -MoveClassifier.MATE_BASE_CP
                    } else 0
                } else {
                    MoveClassifier.toWhiteCentipawns(scoreAfter, PieceColor.WHITE)
                }
                val afterPv1Moves = pvsAfter.firstOrNull { it.rank == 1 }?.uciMoves ?: emptyList()
                val matLoss = computeNetMaterialLossAfterBestReply(positionBefore, positionAfter, mover, afterPv1Moves)
                val isSacCached = MoveClassifier.isSoundSacrificeCandidate(
                    positionBefore = positionBefore,
                    positionAfter = positionAfter,
                    playedMoveUci = playedMoveUci,
                    afterPv1Moves = afterPv1Moves,
                    netMaterialLossCp = matLoss,
                    previousMoveToSquare = previousMoveToSquare,
                    previousMoveWasCapture = previousMoveWasCapture
                )

                val pv1MoveCached = pvsBefore.firstOrNull { it.rank == 1 }?.uciMoves?.firstOrNull()
                    ?: cachedBefore.bestMoveUci
                    ?: cachedClass.bestMoveBeforeUci
                val pv2MoveCached = pvsBefore.firstOrNull { it.rank == 2 }?.uciMoves?.firstOrNull()
                val pv3MoveCached = pvsBefore.firstOrNull { it.rank == 3 }?.uciMoves?.firstOrNull()

                MoveClassifier.classify(
                    mover = mover,
                    playedMoveUci = playedMoveUci,
                    bestMoveBeforeUci = pv1MoveCached,
                    whiteCpBefore = whiteCpBeforeCached,
                    whiteCpAfter = whiteCpAfterCached,
                    secondBestWhiteCpBefore = secondWhiteCpCached,
                    legalMovesCount = legalMovesBeforeCount,
                    plyNumber = plyNumber,
                    positionBefore = positionBefore,
                    isMaterialSacrifice = isSacCached,
                    thirdBestWhiteCpBefore = thirdWhiteCpCached,
                    scoreBeforeWhitePov = scoreBefore,
                    scoreAfterWhitePov = scoreAfter,
                    previousOpponentClassification = previousOpponentClassification,
                    netMaterialLossCp = matLoss,
                    secondBestMoveBeforeUci = pv2MoveCached,
                    thirdBestMoveBeforeUci = pv3MoveCached,
                    previousMoveToSquare = previousMoveToSquare,
                    previousMoveWasCapture = previousMoveWasCapture
                )
            } else {
                cachedClass.classification
            }

            val bestMoveBeforeResolved = pvsBefore.firstOrNull { it.rank == 1 }?.uciMoves?.firstOrNull()
                ?: cachedBefore?.bestMoveUci
                ?: cachedClass.bestMoveBeforeUci
            val bestMoveAfterResolved = if (isTerminalAfter) null else {
                pvsAfter.firstOrNull { it.rank == 1 }?.uciMoves?.firstOrNull()
                    ?: cachedAfter?.bestMoveUci
            }
            return Result.success(
                MoveClassificationResult(
                    classification = effectiveClassification,
                    scoreAfter = scoreAfter,
                    accuracy = cachedClass.accuracy,
                    scoreBefore = scoreBefore,
                    principalVariationsBefore = pvsBefore,
                    principalVariationsAfter = pvsAfter,
                    bestMoveBeforeUci = bestMoveBeforeResolved,
                    bestMoveAfterUci = bestMoveAfterResolved
                )
            )
        }

        // At least one side needs engine evaluation (unless after is terminal and before was cached).
        val needEngineForBefore = cachedBefore == null
        val needEngineForAfter = !isTerminalAfter && cachedAfter == null
        val assets = if (needEngineForBefore || needEngineForAfter) {
            ensureReady().getOrElse { return Result.failure(it) }
        } else {
            cachedAssets
        }

        val beforeResolved = if (cachedBefore != null) {
            val pv1Move = cachedBefore.principalVariations.firstOrNull { it.rank == 1 }?.uciMoves?.firstOrNull()
                ?: cachedBefore.bestMoveUci
            ResolvedEval(
                scoreWhitePov = cachedBefore.scoreWhitePov,
                secondBestScoreWhitePov = cachedBefore.principalVariations.firstOrNull { it.rank == 2 }?.score,
                thirdBestScoreWhitePov = cachedBefore.principalVariations.firstOrNull { it.rank == 3 }?.score,
                bestMoveUci = pv1Move,
                effectiveDepth = cachedBefore.depth,
                principalVariations = cachedBefore.principalVariations
            )
        } else {
            val beforeRes = analyzeFenCached(FenCodec.toNormalizedPositionKey(positionBefore), positionBefore.toFen(), evalConfig, assets!!).getOrElse {
                return Result.failure(it)
            }
            val pv1 = beforeRes.infosByMultiPv[1]
            val pv2 = beforeRes.infosByMultiPv[2]
            val pv3 = beforeRes.infosByMultiPv[3]
            val pv1Move = pv1?.pv?.firstOrNull() ?: beforeRes.bestMove
            val whiteScoreBefore = normalizeToWhite(pv1?.score, positionBefore.sideToMove)
            val whitePvs = toWhitePrincipalVariations(beforeRes, positionBefore.sideToMove, positionBefore)
            val effDepth = computeEffectiveDepth(evalConfig, beforeRes.maxDepth)
            if (cache != null && whiteScoreBefore != null && beforeRes.maxDepth > 0 && kotlinx.coroutines.currentCoroutineContext().isActive) {
                cache.putPositionEval(
                    position = positionBefore,
                    config = evalConfig,
                    effectiveDepth = effDepth,
                    multiPv = evalConfig.clampedMultiPv,
                    scoreWhitePov = whiteScoreBefore,
                    bestMoveUci = pv1Move,
                    principalVariations = whitePvs
                )
            }
            ResolvedEval(
                scoreWhitePov = whiteScoreBefore,
                secondBestScoreWhitePov = normalizeToWhite(pv2?.score, positionBefore.sideToMove),
                thirdBestScoreWhitePov = normalizeToWhite(pv3?.score, positionBefore.sideToMove),
                bestMoveUci = pv1Move,
                effectiveDepth = effDepth,
                principalVariations = whitePvs
            )
        }

        val whiteCpBefore = MoveClassifier.toWhiteCentipawns(beforeResolved.scoreWhitePov, PieceColor.WHITE)
        val secondWhiteCpBefore = MoveClassifier.toWhiteCentipawns(beforeResolved.secondBestScoreWhitePov, PieceColor.WHITE)
        val thirdWhiteCpBefore = MoveClassifier.toWhiteCentipawns(beforeResolved.thirdBestScoreWhitePov, PieceColor.WHITE)

        val whiteCpAfter: Int?
        val whiteScoreAfter: EngineScore?
        val afterDepth: Int
        val afterPvs: List<PrincipalVariation>
        val afterBestMoveUci: String?
        if (isTerminalAfter) {
            val isCheckmate = ChessRules.isInCheck(positionAfter, positionAfter.sideToMove)
            if (isCheckmate) {
                whiteCpAfter = if (mover == PieceColor.WHITE) MoveClassifier.MATE_BASE_CP else -MoveClassifier.MATE_BASE_CP
                whiteScoreAfter = EngineScore.MateIn(0)
            } else {
                whiteCpAfter = 0
                whiteScoreAfter = EngineScore.Centipawns(0)
            }
            afterDepth = beforeResolved.effectiveDepth
            afterPvs = emptyList()
            afterBestMoveUci = null
        } else if (cachedAfter != null) {
            whiteScoreAfter = cachedAfter.scoreWhitePov
            whiteCpAfter = MoveClassifier.toWhiteCentipawns(whiteScoreAfter, PieceColor.WHITE)
            afterDepth = cachedAfter.depth
            afterPvs = cachedAfter.principalVariations
            afterBestMoveUci = cachedAfter.principalVariations.firstOrNull { it.rank == 1 }?.uciMoves?.firstOrNull()
                ?: cachedAfter.bestMoveUci
        } else {
            val afterRes = analyzeFenCached(FenCodec.toNormalizedPositionKey(positionAfter), positionAfter.toFen(), evalConfig, assets!!).getOrElse {
                return Result.failure(it)
            }
            val afterPv1 = afterRes.infosByMultiPv[1]
            val afterPv1Move = afterPv1?.pv?.firstOrNull() ?: afterRes.bestMove
            whiteScoreAfter = normalizeToWhite(afterPv1?.score, positionAfter.sideToMove)
            whiteCpAfter = MoveClassifier.toWhiteCentipawns(whiteScoreAfter, PieceColor.WHITE)
            val whitePvsAfter = toWhitePrincipalVariations(afterRes, positionAfter.sideToMove, positionAfter)
            afterDepth = computeEffectiveDepth(evalConfig, afterRes.maxDepth)
            afterPvs = whitePvsAfter
            afterBestMoveUci = afterPv1Move
            if (cache != null && whiteScoreAfter != null && afterRes.maxDepth > 0 && kotlinx.coroutines.currentCoroutineContext().isActive) {
                cache.putPositionEval(
                    position = positionAfter,
                    config = evalConfig,
                    effectiveDepth = afterDepth,
                    multiPv = evalConfig.clampedMultiPv,
                    scoreWhitePov = whiteScoreAfter,
                    bestMoveUci = afterPv1Move,
                    principalVariations = whitePvsAfter
                )
            }
        }

        val afterPv1Moves = afterPvs.firstOrNull { it.rank == 1 }?.uciMoves ?: emptyList()
        val netMaterialLossCp = if (isTerminalAfter) 0 else {
            computeNetMaterialLossAfterBestReply(positionBefore, positionAfter, mover, afterPv1Moves)
        }
        val isSacrifice = if (isTerminalAfter) false else {
            MoveClassifier.isSoundSacrificeCandidate(
                positionBefore = positionBefore,
                positionAfter = positionAfter,
                playedMoveUci = playedMoveUci,
                afterPv1Moves = afterPv1Moves,
                netMaterialLossCp = netMaterialLossCp,
                previousMoveToSquare = previousMoveToSquare,
                previousMoveWasCapture = previousMoveWasCapture
            )
        }

        val pv2MoveBefore = beforeResolved.principalVariations.firstOrNull { it.rank == 2 }?.uciMoves?.firstOrNull()
        val pv3MoveBefore = beforeResolved.principalVariations.firstOrNull { it.rank == 3 }?.uciMoves?.firstOrNull()

        val classification = MoveClassifier.classify(
            mover = mover,
            playedMoveUci = playedMoveUci,
            bestMoveBeforeUci = beforeResolved.bestMoveUci,
            whiteCpBefore = whiteCpBefore,
            whiteCpAfter = whiteCpAfter,
            secondBestWhiteCpBefore = secondWhiteCpBefore,
            legalMovesCount = legalMovesBeforeCount,
            plyNumber = plyNumber,
            positionBefore = positionBefore,
            isMaterialSacrifice = isSacrifice,
            thirdBestWhiteCpBefore = thirdWhiteCpBefore,
            scoreBeforeWhitePov = beforeResolved.scoreWhitePov,
            scoreAfterWhitePov = whiteScoreAfter,
            previousOpponentClassification = previousOpponentClassification,
            netMaterialLossCp = netMaterialLossCp,
            secondBestMoveBeforeUci = pv2MoveBefore,
            thirdBestMoveBeforeUci = pv3MoveBefore,
            previousMoveToSquare = previousMoveToSquare,
            previousMoveWasCapture = previousMoveWasCapture
        )
        val moveAccuracy = MoveClassifier.computeMoveAccuracy(mover, whiteCpBefore, whiteCpAfter)

        if (cache != null && whiteCpBefore != null && whiteCpAfter != null && kotlinx.coroutines.currentCoroutineContext().isActive) {
            val moverBefore = if (mover == PieceColor.WHITE) whiteCpBefore else -whiteCpBefore
            val moverAfter = if (mover == PieceColor.WHITE) whiteCpAfter else -whiteCpAfter
            cache.putMoveClassification(
                parentPosition = positionBefore,
                moveUci = playedMoveUci,
                config = evalConfig,
                effectiveDepth = minOf(beforeResolved.effectiveDepth, afterDepth),
                multiPv = evalConfig.clampedMultiPv,
                classification = classification,
                wpBefore = MoveClassifier.expectedPoints(moverBefore),
                wpAfter = MoveClassifier.expectedPoints(moverAfter),
                accuracy = moveAccuracy,
                whiteCpBefore = whiteCpBefore,
                whiteCpAfter = whiteCpAfter,
                scoreAfterWhitePov = whiteScoreAfter,
                bestMoveBeforeUci = beforeResolved.bestMoveUci
            )
        }

        return Result.success(
            MoveClassificationResult(
                classification = classification,
                scoreAfter = whiteScoreAfter,
                accuracy = moveAccuracy,
                scoreBefore = beforeResolved.scoreWhitePov,
                principalVariationsBefore = beforeResolved.principalVariations,
                principalVariationsAfter = afterPvs,
                bestMoveBeforeUci = beforeResolved.bestMoveUci,
                bestMoveAfterUci = afterBestMoveUci
            )
        )
    }

    private data class ResolvedEval(
        val scoreWhitePov: EngineScore?,
        val secondBestScoreWhitePov: EngineScore?,
        val thirdBestScoreWhitePov: EngineScore?,
        val bestMoveUci: String?,
        val effectiveDepth: Int,
        val principalVariations: List<PrincipalVariation>
    )

    private fun computeEffectiveDepth(config: StockfishEngineConfig, reportedMaxDepth: Int): Int {
        return if (config.clampedMoveTimeMs == null) {
            maxOf(config.clampedDepth, reportedMaxDepth)
        } else {
            reportedMaxDepth
        }
    }

    private fun enrichWithSan(position: Position, eval: CachedPositionEval?): CachedPositionEval? {
        if (eval == null || eval.principalVariations.isEmpty()) return eval
        val enriched = eval.principalVariations.map { pv ->
            if (pv.sanMoves.isEmpty() && pv.uciMoves.isNotEmpty()) {
                pv.copy(sanMoves = MoveClassifier.toSanMoves(position, pv.uciMoves))
            } else {
                pv
            }
        }
        return eval.copy(principalVariations = enriched)
    }

    private fun toWhitePrincipalVariations(
        result: UciResult,
        sideToMove: PieceColor,
        position: Position? = null
    ): List<PrincipalVariation> {
        return result.infosByMultiPv.values
            .sortedBy { it.multiPv }
            .mapNotNull { info ->
                val score = normalizeToWhite(info.score, sideToMove) ?: return@mapNotNull null
                val san = if (position != null) MoveClassifier.toSanMoves(position, info.pv) else emptyList()
                PrincipalVariation(
                    rank = info.multiPv,
                    score = score,
                    uciMoves = info.pv,
                    sanMoves = san
                )
            }
    }

    private fun computeNetMaterialLossAfterBestReply(
        positionBefore: Position,
        positionAfter: Position,
        mover: PieceColor,
        afterPv1Moves: List<String>
    ): Int {
        val matBefore = MoveClassifier.materialBalanceWhiteCp(positionBefore)
        val moverMatBefore = if (mover == PieceColor.WHITE) matBefore else -matBefore

        var evalPos = positionAfter
        val replyUci = afterPv1Moves.firstOrNull()
        if (replyUci != null) {
            val replyMove = ChessRules.legalMoves(evalPos).firstOrNull {
                it.uci.equals(replyUci, ignoreCase = true)
            }
            if (replyMove != null) {
                evalPos = ChessRules.applyMove(evalPos, replyMove).getOrNull()?.position ?: evalPos
                if (replyMove.isCapture) {
                    val targetSq = replyMove.to
                    for (plyIdx in 1..2) {
                        val nextUci = afterPv1Moves.getOrNull(plyIdx) ?: break
                        val nextMove = ChessRules.legalMoves(evalPos).firstOrNull {
                            it.uci.equals(nextUci, ignoreCase = true) && it.isCapture && it.to == targetSq
                        } ?: break
                        evalPos = ChessRules.applyMove(evalPos, nextMove).getOrNull()?.position ?: break
                    }
                }
            }
        }

        val matAfterReply = MoveClassifier.materialBalanceWhiteCp(evalPos)
        val moverMatAfterReply = if (mover == PieceColor.WHITE) matAfterReply else -matAfterReply
        return (moverMatBefore - moverMatAfterReply).coerceAtLeast(0)
    }

    private suspend fun analyzeFenCached(
        normalizedKey: String,
        fen: String,
        config: StockfishEngineConfig,
        assets: StockfishAssets
    ): Result<UciResult> {
        val key = PositionCacheKey(
            fen = normalizedKey,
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
