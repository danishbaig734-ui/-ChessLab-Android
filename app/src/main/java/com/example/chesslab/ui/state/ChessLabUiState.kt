package com.example.chesslab.ui.state

import com.example.chesslab.chess.analysis.EngineScore
import com.example.chesslab.chess.analysis.EvalBarMapper
import com.example.chesslab.chess.analysis.EvalState
import com.example.chesslab.chess.analysis.GameReviewSummary
import com.example.chesslab.chess.analysis.GameReviewSummaryBuilder
import com.example.chesslab.chess.analysis.MoveClassification
import com.example.chesslab.chess.analysis.MoveClassifier
import com.example.chesslab.chess.analysis.OpeningInfo
import com.example.chesslab.chess.analysis.PrincipalVariation
import com.example.chesslab.chess.analysis.cache.AnalysisCacheStats
import com.example.chesslab.chess.analysis.cache.MainlineAnalysisState
import com.example.chesslab.chess.analysis.cache.MoveFeedbackState
import com.example.chesslab.chess.analysis.stockfish.StockfishEngineConfig
import com.example.chesslab.chess.analysis.stockfish.StockfishState
import com.example.chesslab.chess.model.ChessGame
import com.example.chesslab.chess.model.ExplorationBranch
import com.example.chesslab.chess.model.GameMove
import com.example.chesslab.chess.model.GameStatus
import com.example.chesslab.chess.model.GameTermination
import com.example.chesslab.chess.model.Move
import com.example.chesslab.chess.model.PgnError
import com.example.chesslab.chess.model.PgnWarning
import com.example.chesslab.chess.model.PieceColor
import com.example.chesslab.chess.model.Position
import com.example.chesslab.chess.model.Square
import com.example.chesslab.chess.rules.ChessRules
import com.example.chesslab.chess.rules.FenCodec
import com.example.chesslab.data.GameOutcome
import com.example.chesslab.data.GameOutcomeResolver
import com.example.chesslab.data.SavedGameRecord
import com.example.chesslab.data.UserSettings
import com.example.chesslab.data.chesscom.ChessComArchiveMonth
import com.example.chesslab.data.chesscom.ChessComRemoteGame
import com.example.chesslab.ui.components.BestMoveArrow
import com.example.chesslab.ui.components.BestMoveArrowResolver
import java.util.Locale

enum class AppDestination {
    HOME,
    GAME_SUMMARY,
    BOARD_REVIEW
}

enum class HomeTab {
    CHESS_COM,
    LIBRARY
}

data class ChessComTabUiState(
    val loadedForUsername: String = "",
    val hasLoadedArchives: Boolean = false,
    val isLoadingArchives: Boolean = false,
    val isLoadingMonth: Boolean = false,
    val loadingMonthKey: String? = null,
    val archives: List<ChessComArchiveMonth> = emptyList(),
    val loadedMonthKeys: List<String> = emptyList(),
    val gamesByMonth: Map<String, List<ChessComRemoteGame>> = emptyMap(),
    val selectedMonthKey: String? = null,
    val errorMessage: String? = null,
    val monthErrorMessage: String? = null
) {
    val displayedGames: List<ChessComRemoteGame>
        get() {
            val targetKeys = if (selectedMonthKey != null) {
                listOf(selectedMonthKey)
            } else {
                loadedMonthKeys
            }
            return targetKeys
                .flatMap { gamesByMonth[it].orEmpty() }
                .sortedByDescending { it.endTimeSec }
        }

    val nextUnloadedArchive: ChessComArchiveMonth?
        get() = archives.firstOrNull { it.key !in gamesByMonth }

    val hasMoreArchives: Boolean
        get() = nextUnloadedArchive != null
}

sealed interface ImportFlowState {
    data object Idle : ImportFlowState
    data object InputPgn : ImportFlowState
    data class Analyzing(
        val completed: Int,
        val total: Int,
        val matchup: String
    ) : ImportFlowState
    data class AnalysisUnavailable(
        val message: String,
        val matchup: String
    ) : ImportFlowState
}

data class PendingPromotion(
    val from: Square,
    val to: Square,
    val color: PieceColor
)

data class ChessLabUiState(
    val currentDestination: AppDestination = AppDestination.HOME,
    val activeHomeTab: HomeTab = HomeTab.LIBRARY,
    val chessComState: ChessComTabUiState = ChessComTabUiState(),
    val savedGames: List<SavedGameRecord> = emptyList(),
    val importFlowState: ImportFlowState = ImportFlowState.Idle,
    val games: List<ChessGame> = emptyList(),
    val selectedGameIndex: Int = 0,
    val game: ChessGame = ChessGame.empty(),
    val currentPly: Int = 0,
    val isExploring: Boolean = false,
    val explorationBranch: ExplorationBranch? = null,
    val branchOffset: Int = 0,
    val currentPosition: Position = Position.STARTING,
    val currentStatus: GameStatus = GameStatus.Active,
    val currentTermination: GameTermination? = null,
    val showEndGameOverlay: Boolean = false,
    val lastMove: Move? = null,
    val moveAnimKey: Int = 0,
    val selectedSquare: Square? = null,
    val legalTargetsForSelected: Map<Square, Move> = emptyMap(),
    val pendingPromotion: PendingPromotion? = null,
    val illegalMoveFeedbackTick: Int = 0,
    val warnings: List<PgnWarning> = emptyList(),
    val importErrors: List<PgnError> = emptyList(),
    val isImporting: Boolean = false,
    val showImportSheet: Boolean = false,
    val showSettingsSheet: Boolean = false,
    val showMultiGameSheet: Boolean = false,
    val importDraftText: String = "",
    val settings: UserSettings = UserSettings(),
    val snackbarMessage: String? = null,
    val stockfishState: StockfishState = StockfishState.Idle,
    val stockfishConfig: StockfishEngineConfig = StockfishEngineConfig(),
    val stockfishDeviceAbi: String? = null,
    val stockfishAutoAnalyze: Boolean = false,
    val moveClassifications: Map<Int, MoveClassification> = emptyMap(),
    val moveBestMoves: Map<Int, String> = emptyMap(),
    val moveEvaluationScores: Map<Int, EngineScore> = emptyMap(),
    val fenEvaluationScores: Map<String, EngineScore> = emptyMap(),
    val fenPrincipalVariations: Map<String, List<PrincipalVariation>> = emptyMap(),
    val fenBestMoves: Map<String, String> = emptyMap(),
    val moveAccuracies: Map<Int, Double> = emptyMap(),
    val variationFeedbacks: Map<String, MoveFeedbackState> = emptyMap(),
    val variationBestMoves: Map<String, String> = emptyMap(),
    val lastMoveClassification: MoveClassification? = null,
    val lastEvaluationScore: EngineScore? = null,
    val currentMoveFeedback: MoveFeedbackState = MoveFeedbackState.Unanalyzed,
    val detectedOpening: OpeningInfo? = null,
    val mainlineOpening: OpeningInfo? = null,
    val isAnalyzingGame: Boolean = false,
    val analysisProgress: Pair<Int, Int>? = null,
    val mainlineAnalysisState: MainlineAnalysisState = MainlineAnalysisState.Idle,
    val analysisCacheStats: AnalysisCacheStats = AnalysisCacheStats(),
    val currentSavedGameId: String? = null,
    val analyzedDepth: Int? = null,
    val lastAnalysisFailed: Boolean = false,
    val settingsLoaded: Boolean = false,
    val showUsernameDialog: Boolean = false
) {
    val shouldShowUsernameDialog: Boolean
        get() = showUsernameDialog ||
            (settingsLoaded && !settings.hasPromptedForUsername && settings.playerUsername.isBlank())

    val activeSavedGameRecord: SavedGameRecord?
        get() {
            if (!hasImportedGame) return null
            val id = currentSavedGameId
            val existing = if (id != null) savedGames.firstOrNull { it.id == id } else null
            if (existing != null) return existing
            val finalStatus = game.moves.lastOrNull()?.statusAfter
                ?: ChessRules.evaluateStatus(game.initialPosition)
            return SavedGameRecord(
                id = id ?: "",
                rawPgn = game.rawPgn,
                selectedGameIndex = selectedGameIndex,
                white = game.headers.white.ifBlank { "White" },
                black = game.headers.black.ifBlank { "Black" },
                result = game.resultToken.ifBlank { "*" },
                date = game.headers.date ?: "",
                event = game.headers.event ?: "",
                openingName = (mainlineOpening ?: detectedOpening)?.name,
                moveCount = (game.moves.size + 1) / 2,
                totalPlies = game.moves.size,
                analyzedPlies = moveClassifications.size,
                boardOutcome = GameOutcomeResolver.encodeBoardOutcome(finalStatus)
            )
        }

    val currentGameOutcome: GameOutcome
        get() {
            val rec = activeSavedGameRecord ?: return GameOutcome.UNKNOWN
            return GameOutcomeResolver.resolveOutcome(rec, savedGames, settings.playerUsername)
        }

    val currentNeedsManualOutcomePrompt: Boolean
        get() {
            if (isExploring || !hasImportedGame) return false
            val rec = activeSavedGameRecord ?: return false
            return GameOutcomeResolver.needsManualOutcomePrompt(rec, savedGames)
        }

    val hasImportedGame: Boolean
        get() = game.rawPgn.isNotBlank() || game.moves.isNotEmpty() || game.isCustomStartPosition

    val needsReanalyzeForDepth: Boolean
        get() = moveClassifications.isNotEmpty() &&
            analyzedDepth != null &&
            stockfishConfig.moveTimeMs == null &&
            analyzedDepth < stockfishConfig.clampedDepth

    val hasMultipleGames: Boolean
        get() = games.size > 1

    val hasExplorationBranch: Boolean
        get() = explorationBranch != null && explorationBranch.moves.isNotEmpty()

    val canGoBack: Boolean
        get() = if (isExploring && explorationBranch != null) {
            branchOffset > 0 || explorationBranch.branchFromPly > 0
        } else {
            currentPly > 0
        }

    val canGoForward: Boolean
        get() = if (isExploring && explorationBranch != null) {
            branchOffset < explorationBranch.moves.size
        } else {
            currentPly < game.moves.size
        }

    val displayedMoveNumber: Int
        get() = currentPosition.fullMoveNumber

    val lastAppliedMove: GameMove?
        get() = if (isExploring && explorationBranch != null && branchOffset > 0) {
            explorationBranch.moves.getOrNull(branchOffset - 1)
        } else {
            game.moveAtPly(currentPly)
        }

    val whiteAccuracy: Double?
        get() = MoveClassifier.averageAccuracy(
            game.moves.filter { it.side == PieceColor.WHITE }.mapNotNull { moveAccuracies[it.ply] }
        )

    val blackAccuracy: Double?
        get() = MoveClassifier.averageAccuracy(
            game.moves.filter { it.side == PieceColor.BLACK }.mapNotNull { moveAccuracies[it.ply] }
        )

    val currentPrincipalVariations: List<PrincipalVariation>
        get() = fenPrincipalVariations[FenCodec.toNormalizedPositionKey(currentPosition)] ?: emptyList()

    val currentBestMoveArrow: BestMoveArrow?
        get() {
            if (!settings.showBestMoveArrows) return null
            if (currentStatus !is GameStatus.Active && currentStatus !is GameStatus.Check) return null
            if (ChessRules.legalMoves(currentPosition).isEmpty()) return null

            val currentNorm = FenCodec.toNormalizedPositionKey(currentPosition)
            val bestMoveUci: String? = if (isExploring && explorationBranch != null) {
                val branch = explorationBranch
                val offset = branchOffset.coerceIn(0, branch.moves.size)
                val branchPosNorm = FenCodec.toNormalizedPositionKey(branch.positionAtOffset(offset))
                val childMove = if (branchPosNorm == currentNorm) branch.moves.getOrNull(offset) else null
                val childBest = if (childMove != null) {
                    val childVarKey = "${currentNorm}|${childMove.move.uci.lowercase(Locale.US)}"
                    variationBestMoves[childVarKey]?.takeIf { it.isNotBlank() }
                } else null
                childBest
                    ?: fenBestMoves[currentNorm]?.takeIf { it.isNotBlank() }
                    ?: fenPrincipalVariations[currentNorm]?.firstOrNull { it.rank == 1 }?.uciMoves?.firstOrNull()?.takeIf { it.isNotBlank() }
            } else {
                val childPly = currentPly + 1
                val childMove = game.moveAtPly(childPly)
                val childBeforeNorm = if (childMove != null) {
                    FenCodec.toNormalizedPositionKey(game.positionAtPly(currentPly))
                } else null
                val childBest = if (childMove != null && childBeforeNorm == currentNorm) {
                    moveBestMoves[childPly]?.takeIf { it.isNotBlank() }
                } else null
                childBest
                    ?: fenBestMoves[currentNorm]?.takeIf { it.isNotBlank() }
                    ?: fenPrincipalVariations[currentNorm]?.firstOrNull { it.rank == 1 }?.uciMoves?.firstOrNull()?.takeIf { it.isNotBlank() }
            }

            val plyKey = if (isExploring) "b$branchOffset" else "m$currentPly"
            return BestMoveArrowResolver.resolve(
                showBestMoveArrows = settings.showBestMoveArrows,
                currentStatus = currentStatus,
                bestMoveUci = bestMoveUci,
                currentPosition = currentPosition,
                positionKey = "$plyKey|$currentNorm"
            )
        }

    val evalState: EvalState
        get() {
            val normKey = FenCodec.toNormalizedPositionKey(currentPosition)
            val cachedScore = if (isExploring) {
                fenEvaluationScores[normKey] ?: lastEvaluationScore
            } else {
                moveEvaluationScores[currentPly]
                    ?: fenEvaluationScores[normKey]
                    ?: lastEvaluationScore
            }
            return EvalBarMapper.from(currentStatus, cachedScore)
        }

    val reviewSummary: GameReviewSummary
        get() = GameReviewSummaryBuilder.build(
            game = game,
            moveClassifications = moveClassifications,
            moveEvaluationScores = moveEvaluationScores,
            moveAccuracies = moveAccuracies,
            detectedOpening = mainlineOpening ?: detectedOpening
        )
}
