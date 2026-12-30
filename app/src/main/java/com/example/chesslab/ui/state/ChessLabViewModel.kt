package com.example.chesslab.ui.state

import android.app.Application
import android.content.Intent
import android.net.Uri
import com.example.R
import java.io.File
import java.io.RandomAccessFile
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.chesslab.audio.ChessSoundController
import com.example.chesslab.audio.ChessSoundPlayer
import com.example.chesslab.audio.SoundEvent
import com.example.chesslab.audio.SoundEventResolver
import com.example.chesslab.chess.analysis.EngineScore
import com.example.chesslab.chess.analysis.MoveClassification
import com.example.chesslab.chess.analysis.MoveClassifier
import com.example.chesslab.chess.analysis.OpeningBook
import com.example.chesslab.chess.analysis.OpeningInfo
import com.example.chesslab.chess.analysis.cache.AnalysisCache
import com.example.chesslab.chess.analysis.cache.MainlineAnalysisState
import com.example.chesslab.chess.analysis.cache.MoveFeedbackState
import com.example.chesslab.chess.analysis.stockfish.StockfishEngineConfig
import com.example.chesslab.chess.analysis.stockfish.StockfishEngineManager
import com.example.chesslab.chess.analysis.stockfish.StockfishState
import com.example.chesslab.chess.analysis.stockfish.StockfishStorageManager
import com.example.chesslab.chess.model.ChessGame
import com.example.chesslab.chess.model.ExplorationBranch
import com.example.chesslab.chess.model.GameMove
import com.example.chesslab.chess.model.GameStatus
import com.example.chesslab.chess.model.PgnError
import com.example.chesslab.chess.model.PgnImportResult
import com.example.chesslab.chess.model.PieceColor
import com.example.chesslab.chess.model.PieceType
import com.example.chesslab.chess.model.Position
import com.example.chesslab.chess.model.Square
import com.example.chesslab.chess.model.TerminationResolver
import com.example.chesslab.chess.model.UserPerspective
import com.example.chesslab.chess.pgn.PgnExporter
import com.example.chesslab.chess.pgn.PgnParser
import com.example.chesslab.chess.rules.ChessRules
import com.example.chesslab.chess.rules.FenCodec
import com.example.chesslab.data.AppPreferences
import com.example.chesslab.data.BoardPaletteId
import com.example.chesslab.data.GameOutcomeResolver
import com.example.chesslab.data.IntentPgnExtractor
import com.example.chesslab.data.IntentPgnResult
import com.example.chesslab.data.SavedGameRecord
import com.example.chesslab.data.SavedGamesStore
import com.example.chesslab.data.SavedSession
import com.example.chesslab.data.chesscom.ChessComApiClient
import com.example.chesslab.data.chesscom.ChessComArchiveMonth
import com.example.chesslab.data.chesscom.ChessComRemoteGame
import com.example.chesslab.data.chesscom.ChessComResult
import com.example.chesslab.notifications.AnalysisNotificationHelper
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.atomic.AtomicInteger

class ChessLabViewModel @JvmOverloads constructor(
    application: Application,
    private val preferences: AppPreferences = AppPreferences(application.applicationContext)
) : AndroidViewModel(application) {

    internal var parseDispatcher: CoroutineDispatcher = Dispatchers.IO
    internal var soundController: ChessSoundController = ChessSoundPlayer(application.applicationContext)
    internal var analysisCache: AnalysisCache = AnalysisCache.getInstance(application.applicationContext)
    internal var analysisDispatcher: CoroutineDispatcher = Dispatchers.IO
        set(value) {
            field = value
            analysisCache.ioDispatcher = value
        }
    internal var stockfishManager: StockfishEngineManager = StockfishEngineManager(
        storageManager = StockfishStorageManager(application.applicationContext),
        analysisCache = analysisCache
    )
    internal var autoAnalyzeMainlineOnImport: Boolean = true
    internal var autoAnalyzeVariations: Boolean = true

    internal var savedGamesStore: SavedGamesStore = SavedGamesStore.getInstance(application.applicationContext)
    internal var chessComApiClient: ChessComApiClient = ChessComApiClient()
    private val _uiState = MutableStateFlow(ChessLabUiState())
    val uiState: StateFlow<ChessLabUiState> = _uiState.asStateFlow()

    private var sessionLoaded = false
    private var openSummaryOnAnalysisComplete = false
    private var restoreJob: Job? = null
    private var analysisJob: Job? = null
    private var variationAnalysisJob: Job? = null
    private var configApplyJob: Job? = null
    private var stockfishStateJob: Job? = null
    private var cacheStatsJob: Job? = null
    private var chessComLoadJob: Job? = null
    private var variationRequestToken: Long = 0L
    @Volatile
    private var variationActiveInEngine: Boolean = false
    private val activeVariationRequests = AtomicInteger(0)
    private var fullSourcePgn: String = ""

    // Track which terminal positions have already shown their end-game experience in this review session
    private val seenTerminalKeys = mutableSetOf<String>()
    // Prevent replaying the illegal sound repeatedly for the exact same illegal attempt on the same position
    private var lastIllegalAttemptKey: String? = null

    private var pendingSettingsWrites = 0

    init {
        attachAnalysisCache(analysisCache)
        attachStockfishManager(stockfishManager)
        viewModelScope.launch {
            preferences.settingsFlow.collect { loadedSettings ->
                if (pendingSettingsWrites == 0) {
                    _uiState.update { it.copy(settings = loadedSettings, settingsLoaded = true) }
                }
            }
        }
        viewModelScope.launch {
            OpeningBook.initialize(application.applicationContext, parseDispatcher)
            refreshDetectedOpening()
        }
        viewModelScope.launch {
            val loaded = runCatching { savedGamesStore.loadAll() }.getOrDefault(emptyList())
            if (loaded.isNotEmpty()) {
                _uiState.update { it.copy(savedGames = loaded) }
            }
        }
        restoreJob = viewModelScope.launch {
            restoreSessionIfAvailable()
        }
    }

    internal fun attachAnalysisCache(cache: AnalysisCache) {
        analysisCache = cache
        stockfishManager.analysisCache = cache
        cacheStatsJob?.cancel()
        cacheStatsJob = viewModelScope.launch {
            cache.stats.collect { stats ->
                _uiState.update { it.copy(analysisCacheStats = stats) }
            }
        }
        viewModelScope.launch(analysisDispatcher) {
            runCatching { cache.refreshStats() }
        }
    }

    internal fun attachStockfishManager(manager: StockfishEngineManager) {
        stockfishManager = manager
        manager.analysisCache = analysisCache
        val deviceAbi = manager.storageManager.resolveDeviceAbi()
        _uiState.update {
            it.copy(
                stockfishDeviceAbi = deviceAbi,
                stockfishConfig = manager.engineConfig
            )
        }
        // Local-only startup check: resolves bundled libstockfish.so from nativeLibraryDir.
        manager.checkLocalAvailability()
        stockfishStateJob?.cancel()
        stockfishStateJob = viewModelScope.launch {
            manager.state.collect { sfState ->
                _uiState.update { it.copy(stockfishState = sfState) }
            }
        }
    }

    override fun onCleared() {
        super.onCleared()
        analysisJob?.cancel()
        variationAnalysisJob?.cancel()
        configApplyJob?.cancel()
        chessComLoadJob?.cancel()
        stockfishManager.uciEngine.stop()
        val manager = stockfishManager
        kotlinx.coroutines.CoroutineScope(Dispatchers.IO).launch {
            manager.quit()
        }
        soundController.release()
    }

    fun setAppInBackground(inBackground: Boolean) {
        soundController.setAppInBackground(inBackground)
        // Keep active Stockfish analysis and its progress popup running when the user switches
        // to another app while ChessLab remains alive in the background. Audio is still
        // stopped/suppressed via soundController above. Analysis only stops when the user
        // cancels explicitly or when onCleared() destroys the ViewModel.
    }

    private suspend fun restoreSessionIfAvailable() {
        if (sessionLoaded) return
        sessionLoaded = true
        val initialSettings = runCatching { preferences.settingsFlow.first() }.getOrNull()
        if (initialSettings != null && pendingSettingsWrites == 0) {
            _uiState.update { it.copy(settings = initialSettings, settingsLoaded = true) }
        }
        val saved = runCatching { preferences.loadSession() }.getOrNull() ?: return
        if (!kotlinx.coroutines.currentCoroutineContext().isActive) return
        if (saved.rawPgn.isNotBlank()) {
            val result = withContext(parseDispatcher) {
                PgnParser.parse(saved.rawPgn)
            }
            if (!kotlinx.coroutines.currentCoroutineContext().isActive) return
            if (result is PgnImportResult.Success && result.games.isNotEmpty()) {
                fullSourcePgn = saved.rawPgn
                val index = saved.selectedGameIndex.coerceIn(0, result.games.lastIndex)
                val game = result.games[index]
                val branch = rebuildExplorationBranch(
                    game = game,
                    branchFromPly = saved.explorationBranchFromPly.coerceIn(0, game.moves.size),
                    uciMoves = saved.explorationMovesUci
                )
                applyLoadedGameState(
                    games = result.games,
                    selectedIndex = index,
                    targetPly = saved.currentPly.coerceIn(0, game.moves.size),
                    branch = branch,
                    isExploring = saved.isExploring && branch != null,
                    branchOffset = branch?.moves?.size ?: 0,
                    suppressTerminalAutoShow = true
                )
                startMainlineHydrationAndAnalysis(
                    autoStartEngine = autoAnalyzeMainlineOnImport,
                    showEngineError = false
                )
                persistSavedGameSnapshot()
                if (saved.isExploring && branch != null && branch.moves.isNotEmpty()) {
                    triggerVariationAnalysis(branch, branch.moves.size, triggerEngineOnMiss = true)
                }
                return
            }
        }

        if (saved.explorationMovesUci.isNotEmpty()) {
            val emptyGame = ChessGame.empty()
            val branch = rebuildExplorationBranch(emptyGame, 0, saved.explorationMovesUci)
            if (branch != null) {
                applyLoadedGameState(
                    games = emptyList(),
                    selectedIndex = 0,
                    targetPly = 0,
                    branch = branch,
                    isExploring = true,
                    branchOffset = branch.moves.size,
                    suppressTerminalAutoShow = true
                )
                triggerVariationAnalysis(branch, branch.moves.size, triggerEngineOnMiss = true)
            }
        }
    }

    private fun rebuildExplorationBranch(
        game: ChessGame,
        branchFromPly: Int,
        uciMoves: List<String>
    ): ExplorationBranch? {
        if (uciMoves.isEmpty()) return null
        var pos = game.positionAtPly(branchFromPly)
        val repCounts = buildRepetitionCounts(game.initialPosition, game.moves.take(branchFromPly)).toMutableMap()
        val builtMoves = mutableListOf<GameMove>()
        for (uci in uciMoves) {
            if (uci.length < 4) break
            val from = Square.parse(uci.substring(0, 2)) ?: break
            val to = Square.parse(uci.substring(2, 4)) ?: break
            val promo = if (uci.length >= 5) PieceType.fromFenChar(uci[4]) else null
            val legalMove = ChessRules.findLegalMove(pos, from, to, promo) ?: break
            val applied = ChessRules.applyMove(pos, legalMove, repCounts).getOrNull() ?: break
            val key = applied.position.repetitionKey()
            repCounts[key] = (repCounts[key] ?: 0) + 1
            builtMoves.add(
                GameMove(
                    ply = branchFromPly + builtMoves.size + 1,
                    fullMoveNumber = pos.fullMoveNumber,
                    side = pos.sideToMove,
                    move = applied.move,
                    san = applied.san,
                    resultingPosition = applied.position,
                    statusAfter = applied.status,
                    isExploration = true
                )
            )
            pos = applied.position
        }
        return if (builtMoves.isEmpty()) null else ExplorationBranch(
            branchFromPly = branchFromPly,
            basePosition = game.positionAtPly(branchFromPly),
            moves = builtMoves
        )
    }

    fun openImportDialog() {
        _uiState.update {
            it.copy(
                importFlowState = ImportFlowState.InputPgn,
                showImportSheet = false,
                importErrors = emptyList()
            )
        }
    }

    fun closeImportDialog() {
        openSummaryOnAnalysisComplete = false
        _uiState.update {
            it.copy(
                importFlowState = ImportFlowState.Idle,
                showImportSheet = false,
                isImporting = false,
                importErrors = emptyList()
            )
        }
    }

    fun openImportSheet() {
        openImportDialog()
    }

    fun closeImportSheet() {
        closeImportDialog()
    }

    fun updateImportDraft(text: String) {
        _uiState.update { it.copy(importDraftText = text, importErrors = emptyList()) }
    }

    /**
     * Extracts PGN text or file content from a share/open-with intent off the main thread and
     * prefills the import popup without auto-loading, auto-analyzing, or clearing the current game.
     */
    fun handleIncomingPgnIntent(intent: Intent?) {
        if (!IntentPgnExtractor.isShareOrViewIntent(intent)) return
        val appContext = getApplication<Application>().applicationContext
        viewModelScope.launch {
            val result = IntentPgnExtractor.extract(
                context = appContext,
                intent = intent,
                ioDispatcher = parseDispatcher
            )
            when (result) {
                is IntentPgnResult.Success -> {
                    _uiState.update {
                        it.copy(
                            activeHomeTab = HomeTab.LIBRARY,
                            importDraftText = result.pgn,
                            importFlowState = ImportFlowState.InputPgn,
                            showImportSheet = false,
                            importErrors = emptyList(),
                            isImporting = false,
                            snackbarMessage = appContext.getString(R.string.msg_pgn_received)
                        )
                    }
                }

                is IntentPgnResult.Error -> {
                    _uiState.update {
                        it.copy(snackbarMessage = result.message)
                    }
                }

                IntentPgnResult.Empty -> {
                    _uiState.update {
                        it.copy(snackbarMessage = appContext.getString(R.string.msg_pgn_share_empty))
                    }
                }
            }
        }
    }

    fun openHome() {
        cancelPendingVariationAnalysis()
        if (_uiState.value.hasImportedGame) {
            persistSavedGameSnapshot()
        }
        _uiState.update { it.copy(currentDestination = AppDestination.HOME) }
    }

    fun openGameSummary() {
        cancelPendingVariationAnalysis()
        if (_uiState.value.hasImportedGame) {
            persistSavedGameSnapshot()
            _uiState.update { it.copy(currentDestination = AppDestination.GAME_SUMMARY) }
        } else {
            _uiState.update { it.copy(currentDestination = AppDestination.HOME) }
        }
    }

    fun startBoardReview(targetPly: Int = 0) {
        if (!_uiState.value.hasImportedGame) return
        val clamped = targetPly.coerceIn(0, _uiState.value.game.moves.size)
        val alreadyAtTarget = !_uiState.value.isExploring && _uiState.value.currentPly == clamped
        _uiState.update { it.copy(currentDestination = AppDestination.BOARD_REVIEW) }
        goToMainlinePly(clamped, keepBranch = false)
        if (alreadyAtTarget && clamped > 0 && _uiState.value.moveClassifications[clamped] == MoveClassification.BRILLIANT) {
            soundController.play(SoundEvent.BRILLIANT, _uiState.value.settings, isNavigation = true)
        }
    }

    fun cancelImportAnalysis() {
        openSummaryOnAnalysisComplete = false
        stopGameAnalysis()
        _uiState.update {
            it.copy(
                importFlowState = ImportFlowState.Idle,
                isImporting = false
            )
        }
    }

    fun proceedToSummaryAfterAnalysisError() {
        openSummaryOnAnalysisComplete = false
        _uiState.update {
            it.copy(
                importFlowState = ImportFlowState.Idle,
                currentDestination = if (it.hasImportedGame) AppDestination.GAME_SUMMARY else AppDestination.HOME
            )
        }
    }

    fun deleteSavedGame(id: String) {
        viewModelScope.launch {
            val updated = runCatching { savedGamesStore.delete(id) }.getOrNull() ?: return@launch
            _uiState.update { it.copy(savedGames = updated) }
        }
    }

    fun openSavedGame(record: SavedGameRecord) {
        viewModelScope.launch {
            val result = withContext(parseDispatcher) {
                PgnParser.parse(record.rawPgn)
            }
            if (result !is PgnImportResult.Success || result.games.isEmpty()) {
                showMessage("Could not open saved game.")
                return@launch
            }
            sessionLoaded = true
            restoreJob?.cancel()
            restoreJob = null
            ChessRules.clearCaches()
            fullSourcePgn = record.rawPgn
            seenTerminalKeys.clear()
            analysisJob?.cancel()
            cancelPendingVariationAnalysis()
            val idx = record.selectedGameIndex.coerceIn(0, result.games.lastIndex)
            val game = result.games[idx]
            _uiState.update {
                it.copy(
                    moveClassifications = emptyMap(),
                    moveBestMoves = emptyMap(),
                    moveEvaluationScores = emptyMap(),
                    fenEvaluationScores = emptyMap(),
                    fenPrincipalVariations = emptyMap(),
                    fenBestMoves = emptyMap(),
                    moveAccuracies = emptyMap(),
                    variationFeedbacks = emptyMap(),
                    variationBestMoves = emptyMap(),
                    lastMoveClassification = null,
                    lastEvaluationScore = null,
                    currentMoveFeedback = MoveFeedbackState.Unanalyzed,
                    isAnalyzingGame = false,
                    analysisProgress = null,
                    mainlineAnalysisState = MainlineAnalysisState.Idle,
                    analyzedDepth = null,
                    lastAnalysisFailed = false,
                    currentDestination = AppDestination.GAME_SUMMARY
                )
            }
            applyLoadedGameState(
                games = result.games,
                selectedIndex = idx,
                targetPly = 0,
                branch = null,
                isExploring = false,
                branchOffset = 0,
                warnings = game.warnings,
                suppressTerminalAutoShow = true
            )
            persistSession()
            // Hydrate strictly from persistent cache (no blocking dialog).
            startMainlineHydrationAndAnalysis(
                autoStartEngine = autoAnalyzeMainlineOnImport,
                showEngineError = false
            )
        }
    }

    fun selectHomeTab(tab: HomeTab) {
        _uiState.update { it.copy(activeHomeTab = tab) }
        if (tab == HomeTab.CHESS_COM) {
            loadChessComInitialIfNeeded()
        }
    }

    fun submitChessComUsername(rawUsername: String) {
        val clean = rawUsername.trim()
        if (clean.isEmpty()) {
            _uiState.update {
                it.copy(
                    chessComState = it.chessComState.copy(
                        errorMessage = "Please enter a Chess.com username."
                    )
                )
            }
            return
        }
        savePlayerUsername(clean)
        refreshChessComGames(usernameOverride = clean)
    }

    fun refreshChessComGames(usernameOverride: String? = null) {
        val rawUsername = usernameOverride ?: _uiState.value.settings.playerUsername
        val normalized = ChessComApiClient.normalizeUsername(rawUsername)
        chessComLoadJob?.cancel()
        if (normalized.isEmpty()) {
            _uiState.update { it.copy(chessComState = ChessComTabUiState()) }
            return
        }
        chessComLoadJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    chessComState = ChessComTabUiState(
                        loadedForUsername = normalized,
                        isLoadingArchives = true
                    )
                )
            }
            when (val archivesResult = chessComApiClient.fetchArchives(normalized)) {
                is ChessComResult.Error -> {
                    _uiState.update {
                        it.copy(
                            chessComState = it.chessComState.copy(
                                isLoadingArchives = false,
                                hasLoadedArchives = false,
                                errorMessage = archivesResult.message
                            )
                        )
                    }
                }

                is ChessComResult.Success -> {
                    val archives = archivesResult.data
                    if (archives.isEmpty()) {
                        _uiState.update {
                            it.copy(
                                chessComState = it.chessComState.copy(
                                    isLoadingArchives = false,
                                    hasLoadedArchives = true,
                                    archives = emptyList(),
                                    loadedMonthKeys = emptyList(),
                                    gamesByMonth = emptyMap(),
                                    selectedMonthKey = null,
                                    errorMessage = null,
                                    monthErrorMessage = null
                                )
                            )
                        }
                        return@launch
                    }
                    val latest = archives.first()
                    _uiState.update {
                        it.copy(
                            chessComState = it.chessComState.copy(
                                isLoadingArchives = false,
                                hasLoadedArchives = true,
                                archives = archives,
                                isLoadingMonth = true,
                                loadingMonthKey = latest.key,
                                errorMessage = null,
                                monthErrorMessage = null
                            )
                        )
                    }
                    fetchAndStoreChessComMonth(normalized, latest, selectSpecificMonth = false)
                }
            }
        }
    }

    fun selectChessComMonth(monthKey: String?) {
        val current = _uiState.value.chessComState
        if (monthKey == null) {
            _uiState.update {
                it.copy(
                    chessComState = it.chessComState.copy(
                        selectedMonthKey = null,
                        monthErrorMessage = null
                    )
                )
            }
            return
        }
        val archive = current.archives.firstOrNull { it.key == monthKey } ?: return
        if (monthKey in current.gamesByMonth) {
            _uiState.update {
                it.copy(
                    chessComState = it.chessComState.copy(
                        selectedMonthKey = monthKey,
                        monthErrorMessage = null
                    )
                )
            }
            return
        }
        val normalized = current.loadedForUsername.ifBlank {
            ChessComApiClient.normalizeUsername(_uiState.value.settings.playerUsername)
        }
        if (normalized.isEmpty()) return

        chessComLoadJob?.cancel()
        chessComLoadJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    chessComState = it.chessComState.copy(
                        selectedMonthKey = monthKey,
                        isLoadingMonth = true,
                        loadingMonthKey = monthKey,
                        monthErrorMessage = null
                    )
                )
            }
            fetchAndStoreChessComMonth(normalized, archive, selectSpecificMonth = true)
        }
    }

    fun loadOlderChessComMonth() {
        val current = _uiState.value.chessComState
        if (current.isLoadingArchives || current.isLoadingMonth) return
        val nextArchive = current.nextUnloadedArchive ?: return
        val normalized = current.loadedForUsername.ifBlank {
            ChessComApiClient.normalizeUsername(_uiState.value.settings.playerUsername)
        }
        if (normalized.isEmpty()) return

        chessComLoadJob?.cancel()
        chessComLoadJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    chessComState = it.chessComState.copy(
                        selectedMonthKey = null,
                        isLoadingMonth = true,
                        loadingMonthKey = nextArchive.key,
                        monthErrorMessage = null
                    )
                )
            }
            fetchAndStoreChessComMonth(normalized, nextArchive, selectSpecificMonth = false)
        }
    }

    fun retryChessComError() {
        val current = _uiState.value.chessComState
        if (!current.hasLoadedArchives || current.errorMessage != null) {
            refreshChessComGames()
            return
        }
        val targetArchive = current.selectedMonthKey?.let { key ->
            current.archives.firstOrNull { it.key == key }
        } ?: current.nextUnloadedArchive
            ?: current.archives.firstOrNull()
        if (targetArchive == null) {
            refreshChessComGames()
            return
        }
        val normalized = current.loadedForUsername.ifBlank {
            ChessComApiClient.normalizeUsername(_uiState.value.settings.playerUsername)
        }
        if (normalized.isEmpty()) return

        chessComLoadJob?.cancel()
        chessComLoadJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    chessComState = it.chessComState.copy(
                        isLoadingMonth = true,
                        loadingMonthKey = targetArchive.key,
                        monthErrorMessage = null
                    )
                )
            }
            fetchAndStoreChessComMonth(
                normalizedUsername = normalized,
                archive = targetArchive,
                selectSpecificMonth = current.selectedMonthKey != null
            )
        }
    }

    fun saveChessComGameToLibrary(remoteGame: ChessComRemoteGame) {
        viewModelScope.launch {
            val parseResult = withContext(parseDispatcher) {
                PgnParser.parse(remoteGame.pgn)
            }
            if (parseResult !is PgnImportResult.Success || parseResult.games.isEmpty()) {
                showMessage("Could not parse PGN for this game.")
                return@launch
            }
            val parsedGame = parseResult.games.first()
            val alreadyInLibrary = SavedGamesStore.findMatchingRecord(
                savedGames = _uiState.value.savedGames,
                chessComUrl = remoteGame.url,
                rawPgn = remoteGame.pgn,
                selectedGameIndex = 0
            ) != null
            val record = buildSavedGameRecordFromChessCom(remoteGame, parsedGame)
            val updated = withContext(analysisDispatcher) {
                runCatching { savedGamesStore.upsert(record) }.getOrNull()
            }
            if (updated != null) {
                val appContext = getApplication<Application>().applicationContext
                val msg = if (alreadyInLibrary) {
                    appContext.getString(R.string.msg_updated_in_library)
                } else {
                    appContext.getString(R.string.msg_saved_to_library)
                }
                _uiState.update { it.copy(savedGames = updated, snackbarMessage = msg) }
            }
        }
    }

    fun openChessComGame(remoteGame: ChessComRemoteGame) {
        viewModelScope.launch {
            val parseResult = withContext(parseDispatcher) {
                PgnParser.parse(remoteGame.pgn)
            }
            if (parseResult !is PgnImportResult.Success || parseResult.games.isEmpty()) {
                showMessage("Could not open this game.")
                return@launch
            }
            val parsedGame = parseResult.games.first()
            val record = buildSavedGameRecordFromChessCom(remoteGame, parsedGame)
            val updatedList = withContext(analysisDispatcher) {
                runCatching { savedGamesStore.upsert(record) }.getOrNull()
            }
            val resolvedRecord = updatedList?.let { list ->
                SavedGamesStore.findMatchingRecord(
                    savedGames = list,
                    chessComUrl = remoteGame.url,
                    rawPgn = remoteGame.pgn,
                    selectedGameIndex = 0
                )
            } ?: record

            sessionLoaded = true
            restoreJob?.cancel()
            restoreJob = null
            ChessRules.clearCaches()
            fullSourcePgn = remoteGame.pgn
            seenTerminalKeys.clear()
            analysisJob?.cancel()
            cancelPendingVariationAnalysis()

            _uiState.update {
                it.copy(
                    savedGames = updatedList ?: it.savedGames,
                    moveClassifications = emptyMap(),
                    moveBestMoves = emptyMap(),
                    moveEvaluationScores = emptyMap(),
                    fenEvaluationScores = emptyMap(),
                    fenPrincipalVariations = emptyMap(),
                    fenBestMoves = emptyMap(),
                    moveAccuracies = emptyMap(),
                    variationFeedbacks = emptyMap(),
                    variationBestMoves = emptyMap(),
                    lastMoveClassification = null,
                    lastEvaluationScore = null,
                    currentMoveFeedback = MoveFeedbackState.Unanalyzed,
                    isAnalyzingGame = false,
                    analysisProgress = null,
                    mainlineAnalysisState = MainlineAnalysisState.Idle,
                    analyzedDepth = null,
                    lastAnalysisFailed = false,
                    currentDestination = AppDestination.GAME_SUMMARY
                )
            }
            applyLoadedGameState(
                games = parseResult.games,
                selectedIndex = 0,
                targetPly = 0,
                branch = null,
                isExploring = false,
                branchOffset = 0,
                warnings = parsedGame.warnings,
                suppressTerminalAutoShow = true,
                savedGameIdOverride = resolvedRecord.id
            )
            persistSession()
            // Hydrate existing cache hits only; never auto-start Stockfish when opening from Chess.com.
            startMainlineHydrationAndAnalysis(
                autoStartEngine = false,
                showEngineError = false
            )
        }
    }

    private fun loadChessComInitialIfNeeded() {
        val rawUsername = _uiState.value.settings.playerUsername
        val normalized = ChessComApiClient.normalizeUsername(rawUsername)
        if (normalized.isEmpty()) return
        val current = _uiState.value.chessComState
        if (current.loadedForUsername == normalized &&
            (current.isLoadingArchives || current.isLoadingMonth ||
                (current.hasLoadedArchives && current.errorMessage == null))
        ) {
            return
        }
        refreshChessComGames(usernameOverride = rawUsername)
    }

    private suspend fun fetchAndStoreChessComMonth(
        normalizedUsername: String,
        archive: ChessComArchiveMonth,
        selectSpecificMonth: Boolean
    ) {
        when (val monthResult = chessComApiClient.fetchMonthGames(normalizedUsername, archive.year, archive.month)) {
            is ChessComResult.Error -> {
                _uiState.update {
                    it.copy(
                        chessComState = it.chessComState.copy(
                            isLoadingMonth = false,
                            loadingMonthKey = null,
                            monthErrorMessage = monthResult.message
                        )
                    )
                }
            }

            is ChessComResult.Success -> {
                _uiState.update { state ->
                    val prev = state.chessComState
                    val updatedMap = prev.gamesByMonth + (archive.key to monthResult.data)
                    val updatedKeys = (prev.loadedMonthKeys + archive.key).distinct()
                        .sortedDescending()
                    state.copy(
                        chessComState = prev.copy(
                            isLoadingMonth = false,
                            loadingMonthKey = null,
                            loadedMonthKeys = updatedKeys,
                            gamesByMonth = updatedMap,
                            selectedMonthKey = if (selectSpecificMonth) archive.key else prev.selectedMonthKey,
                            monthErrorMessage = null
                        )
                    )
                }
            }
        }
    }

    private fun buildSavedGameRecordFromChessCom(
        remoteGame: ChessComRemoteGame,
        parsedGame: ChessGame
    ): SavedGameRecord {
        val existing = SavedGamesStore.findMatchingRecord(
            savedGames = _uiState.value.savedGames,
            chessComUrl = remoteGame.url,
            rawPgn = remoteGame.pgn,
            selectedGameIndex = 0
        )
        val recordId = existing?.id
            ?: remoteGame.pgnHashId.ifBlank { SavedGamesStore.computeId(remoteGame.pgn, 0) }
        val finalStatus = parsedGame.moves.lastOrNull()?.statusAfter
            ?: ChessRules.evaluateStatus(parsedGame.initialPosition)
        val opening = computeMainlineOpening(parsedGame)
        val formattedDate = parsedGame.headers.date?.takeIf { it.isNotBlank() && !it.contains('?') }
            ?: if (remoteGame.datePlayedMs > 0L) {
                SimpleDateFormat("yyyy.MM.dd", Locale.US).apply {
                    timeZone = TimeZone.getDefault()
                }.format(Date(remoteGame.datePlayedMs))
            } else ""

        return SavedGameRecord(
            id = recordId,
            rawPgn = remoteGame.pgn,
            selectedGameIndex = 0,
            white = parsedGame.headers.white.ifBlank { remoteGame.whiteUsername },
            black = parsedGame.headers.black.ifBlank { remoteGame.blackUsername },
            result = parsedGame.resultToken.ifBlank { remoteGame.resultToken },
            date = formattedDate,
            event = parsedGame.headers.event ?: "Live Chess",
            openingName = opening?.name ?: existing?.openingName,
            moveCount = (parsedGame.moves.size + 1) / 2,
            totalPlies = parsedGame.moves.size,
            analyzedPlies = existing?.analyzedPlies ?: 0,
            whiteAccuracy = existing?.whiteAccuracy,
            blackAccuracy = existing?.blackAccuracy,
            whiteAcpl = existing?.whiteAcpl,
            blackAcpl = existing?.blackAcpl,
            savedAtMs = existing?.savedAtMs ?: 0L,
            lastReviewedAtMs = System.currentTimeMillis(),
            boardOutcome = GameOutcomeResolver.encodeBoardOutcome(finalStatus),
            manualOutcome = existing?.manualOutcome,
            source = SavedGameRecord.SOURCE_CHESSCOM,
            chessComUrl = remoteGame.url.takeIf { it.isNotBlank() } ?: existing?.chessComUrl,
            playerColor = remoteGame.playerColor ?: existing?.playerColor,
            datePlayedMs = remoteGame.datePlayedMs.takeIf { it > 0L } ?: existing?.datePlayedMs
        )
    }

    fun startImportAndAnalyze(rawText: String) {
        if (rawText.isBlank()) {
            _uiState.update {
                it.copy(importErrors = listOf(PgnError(0, "Please paste PGN text or choose a file.")))
            }
            return
        }
        openSummaryOnAnalysisComplete = true
        _uiState.update {
            it.copy(
                isImporting = true,
                importErrors = emptyList(),
                importFlowState = ImportFlowState.InputPgn
            )
        }
        viewModelScope.launch {
            val result = withContext(parseDispatcher) {
                PgnParser.parse(rawText)
            }
            when (result) {
                is PgnImportResult.Success -> {
                    sessionLoaded = true
                    restoreJob?.cancel()
                    restoreJob = null
                    ChessRules.clearCaches()
                    fullSourcePgn = rawText
                    seenTerminalKeys.clear()
                    analysisJob?.cancel()
                    cancelPendingVariationAnalysis()
                    val firstGame = result.games.first()
                    val matchup = "${firstGame.headers.white} vs ${firstGame.headers.black}"
                    _uiState.update {
                        it.copy(
                            moveClassifications = emptyMap(),
                            moveBestMoves = emptyMap(),
                            moveEvaluationScores = emptyMap(),
                            fenEvaluationScores = emptyMap(),
                            fenPrincipalVariations = emptyMap(),
                            fenBestMoves = emptyMap(),
                            moveAccuracies = emptyMap(),
                            variationFeedbacks = emptyMap(),
                            variationBestMoves = emptyMap(),
                            lastMoveClassification = null,
                            lastEvaluationScore = null,
                            currentMoveFeedback = MoveFeedbackState.Unanalyzed,
                            isAnalyzingGame = false,
                            analysisProgress = null,
                            mainlineAnalysisState = MainlineAnalysisState.Idle,
                            analyzedDepth = null,
                            lastAnalysisFailed = false,
                            importFlowState = if (result.games.size > 1 || firstGame.moves.isEmpty()) {
                                ImportFlowState.Idle
                            } else {
                                ImportFlowState.Analyzing(0, firstGame.moves.size, matchup)
                            }
                        )
                    }
                    applyLoadedGameState(
                        games = result.games,
                        selectedIndex = 0,
                        targetPly = 0,
                        branch = null,
                        isExploring = false,
                        branchOffset = 0,
                        closeImport = true,
                        showMultiPicker = result.games.size > 1,
                        warnings = firstGame.warnings,
                        suppressTerminalAutoShow = true
                    )
                    persistSession()
                    persistSavedGameSnapshot()
                    if (result.games.size > 1) {
                        showMessage("Loaded ${result.games.size} games — pick one to analyze")
                        return@launch
                    }
                    if (firstGame.moves.isEmpty()) {
                        openSummaryOnAnalysisComplete = false
                        _uiState.update { it.copy(currentDestination = AppDestination.GAME_SUMMARY) }
                        return@launch
                    }
                    startMainlineHydrationAndAnalysis(
                        autoStartEngine = true,
                        showEngineError = false,
                        driveImportPopup = true
                    )
                }
                is PgnImportResult.Failure -> {
                    openSummaryOnAnalysisComplete = false
                    _uiState.update {
                        it.copy(
                            isImporting = false,
                            importErrors = result.errors,
                            importFlowState = ImportFlowState.InputPgn
                        )
                    }
                }
            }
        }
    }

    fun openSettingsSheet() {
        _uiState.update { it.copy(showSettingsSheet = true) }
    }

    fun closeSettingsSheet() {
        _uiState.update { it.copy(showSettingsSheet = false) }
    }

    fun openMultiGameSheet() {
        if (_uiState.value.hasMultipleGames) {
            _uiState.update { it.copy(showMultiGameSheet = true) }
        }
    }

    fun closeMultiGameSheet() {
        _uiState.update { it.copy(showMultiGameSheet = false) }
    }

    fun dismissEndGameOverlay() {
        _uiState.update { it.copy(showEndGameOverlay = false) }
    }

    fun reopenEndGameOverlay() {
        if (_uiState.value.currentTermination != null) {
            _uiState.update { it.copy(showEndGameOverlay = true) }
        }
    }

    fun restartFromEndGameOverlay() {
        val state = _uiState.value
        _uiState.update { it.copy(showEndGameOverlay = false) }
        if (state.isExploring && state.explorationBranch != null) {
            clearBranchSeenKeys()
            resetExplorationBranch()
        } else {
            seenTerminalKeys.remove("mainline_${state.game.id}")
            goToMainlinePly(0, keepBranch = false)
        }
    }

    fun clearSnackbar() {
        _uiState.update { it.copy(snackbarMessage = null) }
    }

    fun showMessage(message: String) {
        _uiState.update { it.copy(snackbarMessage = message) }
    }

    fun importPgnText(rawText: String, onSuccessNavigate: (() -> Unit)? = null) {
        if (rawText.isBlank()) {
            _uiState.update {
                it.copy(importErrors = listOf(PgnError(0, "Please paste PGN text or choose a file.")))
            }
            return
        }
        _uiState.update { it.copy(isImporting = true, importErrors = emptyList()) }

        viewModelScope.launch {
            val result = withContext(parseDispatcher) {
                PgnParser.parse(rawText)
            }
            when (result) {
                is PgnImportResult.Success -> {
                    sessionLoaded = true
                    restoreJob?.cancel()
                    restoreJob = null
                    ChessRules.clearCaches()
                    fullSourcePgn = rawText
                    seenTerminalKeys.clear()
                    analysisJob?.cancel()
                    cancelPendingVariationAnalysis()
                    _uiState.update {
                        it.copy(
                            moveClassifications = emptyMap(),
                            moveBestMoves = emptyMap(),
                            moveEvaluationScores = emptyMap(),
                            fenEvaluationScores = emptyMap(),
                            fenPrincipalVariations = emptyMap(),
                            fenBestMoves = emptyMap(),
                            moveAccuracies = emptyMap(),
                            variationFeedbacks = emptyMap(),
                            variationBestMoves = emptyMap(),
                            lastMoveClassification = null,
                            lastEvaluationScore = null,
                            currentMoveFeedback = MoveFeedbackState.Unanalyzed,
                            isAnalyzingGame = false,
                            analysisProgress = null,
                            mainlineAnalysisState = MainlineAnalysisState.Idle,
                            analyzedDepth = null,
                            lastAnalysisFailed = false
                        )
                    }
                    val firstGame = result.games.first()
                    applyLoadedGameState(
                        games = result.games,
                        selectedIndex = 0,
                        targetPly = 0,
                        branch = null,
                        isExploring = false,
                        branchOffset = 0,
                        closeImport = true,
                        showMultiPicker = result.games.size > 1,
                        warnings = firstGame.warnings,
                        suppressTerminalAutoShow = true
                    )
                    persistSession()
                    persistSavedGameSnapshot()
                    val msg = if (result.games.size > 1) {
                        "Loaded ${result.games.size} games — pick one to analyze"
                    } else {
                        "Loaded ${firstGame.headers.white} vs ${firstGame.headers.black} (${firstGame.moves.size} plies)"
                    }
                    showMessage(msg)
                    startMainlineHydrationAndAnalysis(
                        autoStartEngine = autoAnalyzeMainlineOnImport,
                        showEngineError = false
                    )
                    onSuccessNavigate?.invoke()
                }
                is PgnImportResult.Failure -> {
                    _uiState.update {
                        it.copy(
                            isImporting = false,
                            importErrors = result.errors
                        )
                    }
                }
            }
        }
    }

    fun importPgnFromUri(uri: Uri, startDialogAnalysis: Boolean = false) {
        _uiState.update { it.copy(isImporting = true, importErrors = emptyList()) }
        val appContext = getApplication<Application>().applicationContext
        viewModelScope.launch(Dispatchers.IO) {
            val textResult = runCatching {
                readPgnUriText(appContext, uri)
            }
            textResult.fold(
                onSuccess = { text ->
                    _uiState.update { it.copy(importDraftText = text, isImporting = false) }
                    if (startDialogAnalysis) {
                        startImportAndAnalyze(text)
                    } else {
                        importPgnText(text)
                    }
                },
                onFailure = { ex ->
                    _uiState.update {
                        it.copy(
                            isImporting = false,
                            importErrors = listOf(
                                PgnError(0, "Could not read selected file: ${ex.message ?: "Unknown error"}")
                            )
                        )
                    }
                }
            )
        }
    }

    private fun readPgnUriText(context: android.content.Context, uri: Uri): String {
        // Prefer RandomAccessFile.readFully for direct file:// paths; SAF content:// uses buffered byte stream.
        if (uri.scheme == "file") {
            val path = uri.path
            if (!path.isNullOrBlank()) {
                val file = File(path)
                if (file.isFile && file.canRead()) {
                    RandomAccessFile(file, "r").use { raf ->
                        val bytes = ByteArray(raf.length().toInt())
                        raf.readFully(bytes)
                        return String(bytes, Charsets.UTF_8)
                    }
                }
            }
        }
        return context.contentResolver.openInputStream(uri)?.use { stream ->
            String(stream.readBytes(), Charsets.UTF_8)
        } ?: throw IllegalStateException("Empty file stream")
    }

    fun selectGame(index: Int) {
        val state = _uiState.value
        val game = state.games.getOrNull(index) ?: return
        seenTerminalKeys.remove("mainline_${game.id}")
        clearBranchSeenKeys()
        analysisJob?.cancel()
        cancelPendingVariationAnalysis()
        _uiState.update {
            it.copy(
                moveClassifications = emptyMap(),
                moveBestMoves = emptyMap(),
                moveEvaluationScores = emptyMap(),
                fenEvaluationScores = emptyMap(),
                fenPrincipalVariations = emptyMap(),
                fenBestMoves = emptyMap(),
                moveAccuracies = emptyMap(),
                variationFeedbacks = emptyMap(),
                variationBestMoves = emptyMap(),
                lastMoveClassification = null,
                lastEvaluationScore = null,
                currentMoveFeedback = MoveFeedbackState.Unanalyzed,
                isAnalyzingGame = false,
                analysisProgress = null,
                mainlineAnalysisState = MainlineAnalysisState.Idle,
                analyzedDepth = null,
                lastAnalysisFailed = false
            )
        }
        applyLoadedGameState(
            games = state.games,
            selectedIndex = index,
            targetPly = 0,
            branch = null,
            isExploring = false,
            branchOffset = 0,
            warnings = game.warnings,
            suppressTerminalAutoShow = true
        )
        val drivePopup = openSummaryOnAnalysisComplete
        _uiState.update {
            it.copy(
                showMultiGameSheet = false,
                importFlowState = if (drivePopup && game.moves.isNotEmpty()) {
                    ImportFlowState.Analyzing(
                        0,
                        game.moves.size,
                        "${game.headers.white} vs ${game.headers.black}"
                    )
                } else {
                    it.importFlowState
                }
            )
        }
        persistSession()
        persistSavedGameSnapshot()
        if (drivePopup && game.moves.isEmpty()) {
            openSummaryOnAnalysisComplete = false
            _uiState.update {
                it.copy(
                    importFlowState = ImportFlowState.Idle,
                    currentDestination = AppDestination.GAME_SUMMARY
                )
            }
            return
        }
        startMainlineHydrationAndAnalysis(
            autoStartEngine = if (drivePopup) true else autoAnalyzeMainlineOnImport,
            showEngineError = false,
            driveImportPopup = drivePopup
        )
    }

    fun onSquareTapped(square: Square) {
        val state = _uiState.value
        if (state.pendingPromotion != null) return

        val selected = state.selectedSquare
        val piece = state.currentPosition.pieceAt(square)

        if (selected != null) {
            val legalMove = state.legalTargetsForSelected[square]
            if (legalMove != null) {
                if (ChessRules.requiresPromotion(state.currentPosition, selected, square)) {
                    _uiState.update {
                        it.copy(
                            pendingPromotion = PendingPromotion(
                                from = selected,
                                to = square,
                                color = state.currentPosition.sideToMove
                            )
                        )
                    }
                } else {
                    playLegalMove(selected, square, null)
                }
                return
            }

            if (selected == square) {
                clearSelection()
                return
            }
        }

        if (piece != null && piece.color == state.currentPosition.sideToMove) {
            val movesFrom = ChessRules.legalMovesFrom(state.currentPosition, square)
            val targets = LinkedHashMap<Square, com.example.chesslab.chess.model.Move>()
            for (m in movesFrom) {
                if (!targets.containsKey(m.to)) {
                    targets[m.to] = m
                }
            }
            _uiState.update {
                it.copy(
                    selectedSquare = square,
                    legalTargetsForSelected = targets
                )
            }
        } else {
            if (selected != null) {
                _uiState.update {
                    it.copy(
                        selectedSquare = null,
                        legalTargetsForSelected = emptyMap(),
                        illegalMoveFeedbackTick = it.illegalMoveFeedbackTick + 1
                    )
                }
                playIllegalOnce(state.moveAnimKey, selected, square, state.settings)
            } else {
                clearSelection()
            }
        }
    }

    fun onPieceDragged(from: Square, to: Square) {
        val state = _uiState.value
        if (from == to) return
        val piece = state.currentPosition.pieceAt(from) ?: return
        if (piece.color != state.currentPosition.sideToMove) return

        val legalMove = ChessRules.findLegalMove(state.currentPosition, from, to)
        if (legalMove == null) {
            _uiState.update {
                it.copy(
                    selectedSquare = null,
                    legalTargetsForSelected = emptyMap(),
                    illegalMoveFeedbackTick = it.illegalMoveFeedbackTick + 1
                )
            }
            playIllegalOnce(state.moveAnimKey, from, to, state.settings)
            return
        }

        if (ChessRules.requiresPromotion(state.currentPosition, from, to)) {
            _uiState.update {
                it.copy(
                    selectedSquare = from,
                    pendingPromotion = PendingPromotion(from, to, state.currentPosition.sideToMove)
                )
            }
        } else {
            playLegalMove(from, to, null)
        }
    }

    fun confirmPromotion(pieceType: PieceType) {
        val pending = _uiState.value.pendingPromotion ?: return
        _uiState.update { it.copy(pendingPromotion = null) }
        playLegalMove(pending.from, pending.to, pieceType)
    }

    fun cancelPromotion() {
        _uiState.update {
            it.copy(
                pendingPromotion = null,
                selectedSquare = null,
                legalTargetsForSelected = emptyMap()
            )
        }
    }

    private fun playLegalMove(from: Square, to: Square, promotion: PieceType?) {
        val state = _uiState.value
        val currentPos = state.currentPosition
        val move = ChessRules.findLegalMove(currentPos, from, to, promotion) ?: run {
            _uiState.update { it.copy(illegalMoveFeedbackTick = it.illegalMoveFeedbackTick + 1) }
            playIllegalOnce(state.moveAnimKey, from, to, state.settings)
            return
        }

        // Playing the exact next original game move advances mainline (with sound because user played it manually!)
        if (!state.isExploring) {
            val nextMainlineMove = state.game.moveAtPly(state.currentPly + 1)
            if (nextMainlineMove != null && nextMainlineMove.move == move) {
                goToMainlinePly(state.currentPly + 1, isManualMove = true)
                return
            }
        }

        // Playing the exact next branch move advances branch (with sound!)
        val existingBranch = state.explorationBranch
        if (state.isExploring && existingBranch != null) {
            val nextBranchMove = existingBranch.moves.getOrNull(state.branchOffset)
            if (nextBranchMove != null && nextBranchMove.move == move) {
                goToBranchOffset(state.branchOffset + 1, isManualMove = true)
                return
            }
        }

        val branchFromPly: Int
        val basePos: Position
        val priorBranchMoves: List<GameMove>

        if (state.isExploring && existingBranch != null && state.branchOffset > 0) {
            branchFromPly = existingBranch.branchFromPly
            basePos = existingBranch.basePosition
            priorBranchMoves = existingBranch.moves.take(state.branchOffset)
        } else {
            branchFromPly = state.currentPly
            basePos = state.game.positionAtPly(state.currentPly)
            priorBranchMoves = emptyList()
        }

        val repCounts = buildRepetitionCounts(
            state.game.initialPosition,
            state.game.moves.take(branchFromPly) + priorBranchMoves
        )
        val applied = ChessRules.applyMove(currentPos, move, repCounts).getOrNull() ?: return

        val newMove = GameMove(
            ply = branchFromPly + priorBranchMoves.size + 1,
            fullMoveNumber = currentPos.fullMoveNumber,
            side = currentPos.sideToMove,
            move = applied.move,
            san = applied.san,
            resultingPosition = applied.position,
            statusAfter = applied.status,
            isExploration = true
        )

        val updatedBranch = ExplorationBranch(
            branchFromPly = branchFromPly,
            basePosition = basePos,
            moves = priorBranchMoves + newMove
        )

        val termination = TerminationResolver.resolve(
            status = applied.status,
            headers = state.game.headers,
            resultToken = state.game.resultToken,
            isExploration = true,
            isFinalMainlinePosition = false
        )

        val terminalKey = if (termination != null) {
            "branch_${branchFromPly}_${updatedBranch.moves.joinToString("-") { it.move.uci }}"
        } else null
        val isFirstTimeTerminal = terminalKey != null && seenTerminalKeys.add(terminalKey)

        _uiState.update {
            val normKey = FenCodec.toNormalizedPositionKey(applied.position)
            val varKey = variationKey(currentPos, applied.move.uci)
            val cachedEval = it.fenEvaluationScores[normKey]
            val existingFeedback = it.variationFeedbacks[varKey]
            val nextClass = (existingFeedback as? MoveFeedbackState.Cached)?.classification
            val nextScore = (existingFeedback as? MoveFeedbackState.Cached)?.score ?: cachedEval
            val next = it.copy(
                isExploring = true,
                explorationBranch = updatedBranch,
                branchOffset = updatedBranch.moves.size,
                currentPosition = applied.position,
                currentStatus = applied.status,
                currentTermination = termination,
                showEndGameOverlay = isFirstTimeTerminal,
                lastMove = applied.move,
                moveAnimKey = it.moveAnimKey + 1,
                selectedSquare = null,
                legalTargetsForSelected = emptyMap(),
                lastMoveClassification = nextClass,
                lastEvaluationScore = nextScore,
                currentMoveFeedback = existingFeedback ?: MoveFeedbackState.Unanalyzed
            )
            next.copy(detectedOpening = computeDetectedOpening(next))
        }

        lastIllegalAttemptKey = null
        if (termination != null && isFirstTimeTerminal) {
            val moveEvent = SoundEventResolver.moveSoundForSide(newMove.side, state.settings)
            val termEvent = SoundEventResolver.forTermination(termination, state.settings.userPerspective)
                ?: SoundEventResolver.forMove(newMove, state.settings)
            soundController.playMoveThenTerminal(moveEvent, termEvent, state.settings, isNavigation = false)
        } else {
            soundController.play(SoundEventResolver.forMove(newMove, state.settings), state.settings, isNavigation = false)
        }
        triggerVariationAnalysis(updatedBranch, updatedBranch.moves.size, triggerEngineOnMiss = true)
        persistSession()
    }

    fun goToFirstMove() {
        val state = _uiState.value
        if (state.isExploring) {
            returnToMainline(targetPly = 0)
        } else {
            goToMainlinePly(0)
        }
    }

    fun goToPreviousMove() {
        val state = _uiState.value
        val branch = state.explorationBranch
        if (state.isExploring && branch != null) {
            if (state.branchOffset > 1) {
                goToBranchOffset(state.branchOffset - 1)
            } else {
                goToMainlinePly(branch.branchFromPly, keepBranch = true)
            }
        } else if (state.currentPly > 0) {
            goToMainlinePly(state.currentPly - 1, keepBranch = true)
        }
    }

    fun goToNextMove() {
        val state = _uiState.value
        val branch = state.explorationBranch
        if (state.isExploring && branch != null) {
            if (state.branchOffset < branch.moves.size) {
                goToBranchOffset(state.branchOffset + 1)
            }
        } else if (state.currentPly < state.game.moves.size) {
            goToMainlinePly(state.currentPly + 1, keepBranch = true)
        }
    }

    fun goToLastMove() {
        val state = _uiState.value
        val branch = state.explorationBranch
        if (state.isExploring && branch != null) {
            goToBranchOffset(branch.moves.size)
        } else {
            goToMainlinePly(state.game.moves.size, keepBranch = true)
        }
    }

    fun goToMainlinePly(ply: Int, keepBranch: Boolean = true, isManualMove: Boolean = false) {
        val state = _uiState.value
        val clamped = ply.coerceIn(0, state.game.moves.size)
        // Skip recomputing when target mainline position is already active and branch state is unchanged.
        if (!isManualMove &&
            !state.isExploring &&
            clamped == state.currentPly &&
            (keepBranch || state.explorationBranch == null)
        ) {
            return
        }
        val pos = state.game.positionAtPly(clamped)
        val moveAt = state.game.moveAtPly(clamped)
        val status = moveAt?.statusAfter ?: if (clamped == 0) {
            ChessRules.evaluateStatus(pos)
        } else {
            val repCounts = buildRepetitionCounts(state.game.initialPosition, state.game.moves.take(clamped))
            ChessRules.evaluateStatus(pos, repCounts)
        }
        val isFinalMainline = state.game.moves.isNotEmpty() && clamped == state.game.moves.size

        val termination = TerminationResolver.resolve(
            status = status,
            headers = state.game.headers,
            resultToken = state.game.resultToken,
            isExploration = false,
            isFinalMainlinePosition = isFinalMainline
        )

        val terminalKey = if (termination != null && state.hasImportedGame) {
            "mainline_${state.game.id}_$clamped"
        } else null
        val isFirstTimeTerminal = terminalKey != null && seenTerminalKeys.add(terminalKey)

        _uiState.update {
            it.copy(
                currentPly = clamped,
                isExploring = false,
                explorationBranch = if (keepBranch) it.explorationBranch else null,
                branchOffset = 0,
                currentPosition = pos,
                currentStatus = status,
                currentTermination = termination,
                showEndGameOverlay = isFirstTimeTerminal,
                lastMove = moveAt?.move,
                moveAnimKey = it.moveAnimKey + 1,
                selectedSquare = null,
                legalTargetsForSelected = emptyMap()
            )
        }

        // Play audio strictly respecting historical navigation vs manual move rules
        lastIllegalAttemptKey = null
        val isBrilliantMove = clamped > 0 && state.moveClassifications[clamped] == MoveClassification.BRILLIANT
        if (isManualMove && moveAt != null) {
            if (termination != null && isFirstTimeTerminal) {
                val moveEvent = if (isBrilliantMove) SoundEvent.BRILLIANT else SoundEventResolver.moveSoundForSide(moveAt.side, state.settings)
                val termEvent = SoundEventResolver.forTermination(termination, state.settings.userPerspective)
                    ?: SoundEventResolver.forMove(moveAt, state.settings)
                soundController.playMoveThenTerminal(moveEvent, termEvent, state.settings, isNavigation = false)
            } else {
                val event = if (isBrilliantMove) SoundEvent.BRILLIANT else SoundEventResolver.forMove(moveAt, state.settings)
                soundController.play(event, state.settings, isNavigation = false)
            }
        } else if (moveAt != null) {
            if (isFirstTimeTerminal && termination != null) {
                val moveEvent = if (isBrilliantMove) SoundEvent.BRILLIANT else SoundEventResolver.moveSoundForSide(moveAt.side, state.settings)
                val termEvent = SoundEventResolver.forTermination(termination, state.settings.userPerspective)
                if (termEvent != null) {
                    soundController.playMoveThenTerminal(moveEvent, termEvent, state.settings, isNavigation = false)
                } else {
                    val navEvent = if (isBrilliantMove) SoundEvent.BRILLIANT else SoundEventResolver.forMove(moveAt, state.settings)
                    soundController.play(navEvent, state.settings, isNavigation = true)
                }
            } else if (clamped != state.currentPly || state.isExploring) {
                val navEvent = if (isBrilliantMove) SoundEvent.BRILLIANT else SoundEventResolver.forMove(moveAt, state.settings)
                soundController.play(navEvent, state.settings, isNavigation = true)
            }
        }
        cancelPendingVariationAnalysis()
        val cachedClass = if (clamped > 0) _uiState.value.moveClassifications[clamped] else null
        val normKey = FenCodec.toNormalizedPositionKey(pos)
        val cachedEval = _uiState.value.moveEvaluationScores[clamped]
            ?: _uiState.value.fenEvaluationScores[normKey]
        val accuracy = if (clamped > 0) _uiState.value.moveAccuracies[clamped] else null
        val feedback = if (clamped > 0 && cachedClass != null) {
            MoveFeedbackState.Cached(
                classification = cachedClass,
                score = cachedEval,
                accuracy = accuracy
            )
        } else {
            MoveFeedbackState.Unanalyzed
        }
        _uiState.update {
            it.copy(
                lastMoveClassification = cachedClass,
                lastEvaluationScore = cachedEval,
                currentMoveFeedback = feedback,
                detectedOpening = computeDetectedOpening(it)
            )
        }
        // Mainline navigation reads from cache only — zero engine queries triggered here.
        persistSession()
    }

    fun goToBranchOffset(offset: Int, isManualMove: Boolean = false) {
        val state = _uiState.value
        val branch = state.explorationBranch ?: return
        val clamped = offset.coerceIn(0, branch.moves.size)
        if (clamped == 0) {
            goToMainlinePly(branch.branchFromPly, keepBranch = true)
            return
        }
        if (!isManualMove && state.isExploring && clamped == state.branchOffset) {
            return
        }
        val move = branch.moves[clamped - 1]
        val parentPos = branch.positionAtOffset(clamped - 1)
        val varKey = variationKey(parentPos, move.move.uci)
        val status = move.statusAfter
        val termination = TerminationResolver.resolve(
            status = status,
            headers = state.game.headers,
            resultToken = state.game.resultToken,
            isExploration = true,
            isFinalMainlinePosition = false
        )

        val terminalKey = if (termination != null) {
            "branch_${branch.branchFromPly}_${branch.moves.take(clamped).joinToString("-") { it.move.uci }}"
        } else null
        val isFirstTimeTerminal = terminalKey != null && seenTerminalKeys.add(terminalKey)

        _uiState.update {
            val normKey = FenCodec.toNormalizedPositionKey(move.resultingPosition)
            val cachedEval = it.fenEvaluationScores[normKey]
            val existingFeedback = it.variationFeedbacks[varKey]
            val nextClass = (existingFeedback as? MoveFeedbackState.Cached)?.classification
            val nextScore = (existingFeedback as? MoveFeedbackState.Cached)?.score ?: cachedEval
            val next = it.copy(
                isExploring = true,
                branchOffset = clamped,
                currentPosition = move.resultingPosition,
                currentStatus = status,
                currentTermination = termination,
                showEndGameOverlay = isFirstTimeTerminal,
                lastMove = move.move,
                moveAnimKey = it.moveAnimKey + 1,
                selectedSquare = null,
                legalTargetsForSelected = emptyMap(),
                lastMoveClassification = nextClass,
                lastEvaluationScore = nextScore,
                currentMoveFeedback = existingFeedback ?: MoveFeedbackState.Unanalyzed
            )
            next.copy(detectedOpening = computeDetectedOpening(next))
        }

        lastIllegalAttemptKey = null
        val isBrilliantBranchMove = _uiState.value.lastMoveClassification == MoveClassification.BRILLIANT
        if (isManualMove) {
            if (termination != null && isFirstTimeTerminal) {
                val moveEvent = if (isBrilliantBranchMove) SoundEvent.BRILLIANT else SoundEventResolver.moveSoundForSide(move.side, state.settings)
                val termEvent = SoundEventResolver.forTermination(termination, state.settings.userPerspective)
                    ?: SoundEventResolver.forMove(move, state.settings)
                soundController.playMoveThenTerminal(moveEvent, termEvent, state.settings, isNavigation = false)
            } else {
                val event = if (isBrilliantBranchMove) SoundEvent.BRILLIANT else SoundEventResolver.forMove(move, state.settings)
                soundController.play(event, state.settings, isNavigation = false)
            }
        } else if (isFirstTimeTerminal && termination != null) {
            val moveEvent = if (isBrilliantBranchMove) SoundEvent.BRILLIANT else SoundEventResolver.moveSoundForSide(move.side, state.settings)
            val termEvent = SoundEventResolver.forTermination(termination, state.settings.userPerspective)
            if (termEvent != null) {
                soundController.playMoveThenTerminal(moveEvent, termEvent, state.settings, isNavigation = false)
            }
        } else {
            val navEvent = if (isBrilliantBranchMove) SoundEvent.BRILLIANT else SoundEventResolver.forMove(move, state.settings)
            soundController.play(navEvent, state.settings, isNavigation = true)
        }
        triggerVariationAnalysis(branch, clamped, triggerEngineOnMiss = true)
        persistSession()
    }

    fun returnToMainline(targetPly: Int? = null) {
        val state = _uiState.value
        val destPly = targetPly ?: state.explorationBranch?.branchFromPly ?: state.currentPly
        goToMainlinePly(destPly, keepBranch = true)
    }

    fun resetExplorationBranch() {
        val state = _uiState.value
        clearBranchSeenKeys()
        val destPly = state.explorationBranch?.branchFromPly ?: state.currentPly
        goToMainlinePly(destPly, keepBranch = false)
        showMessage("Exploration branch cleared")
    }

    fun resetBoard() {
        seenTerminalKeys.clear()
        goToMainlinePly(0, keepBranch = false)
    }

    fun clearGame() {
        sessionLoaded = true
        restoreJob?.cancel()
        restoreJob = null
        analysisJob?.cancel()
        cancelPendingVariationAnalysis()
        ChessRules.clearCaches()
        fullSourcePgn = ""
        seenTerminalKeys.clear()
        _uiState.update {
            ChessLabUiState(
                settings = it.settings,
                settingsLoaded = it.settingsLoaded,
                savedGames = it.savedGames,
                stockfishState = it.stockfishState,
                stockfishConfig = it.stockfishConfig,
                stockfishDeviceAbi = it.stockfishDeviceAbi,
                stockfishAutoAnalyze = it.stockfishAutoAnalyze,
                analysisCacheStats = it.analysisCacheStats
            )
        }
        viewModelScope.launch {
            preferences.clearSession()
        }
        showMessage("Game cleared — fresh board ready")
    }

    fun undoLastExplorationMove() {
        val state = _uiState.value
        val branch = state.explorationBranch ?: return
        if (!state.isExploring || branch.moves.isEmpty()) return
        val newMoves = branch.moves.dropLast(1)
        if (newMoves.isEmpty()) {
            clearBranchSeenKeys()
            goToMainlinePly(branch.branchFromPly, keepBranch = false)
        } else {
            val updated = branch.copy(moves = newMoves)
            val offset = state.branchOffset.coerceIn(1, newMoves.size)
            val move = newMoves[offset - 1]
            val parentPos = updated.positionAtOffset(offset - 1)
            val varKey = variationKey(parentPos, move.move.uci)
            val repCounts = buildRepetitionCounts(
                state.game.initialPosition,
                state.game.moves.take(updated.branchFromPly) + newMoves.take(offset)
            )
            val status = ChessRules.evaluateStatus(move.resultingPosition, repCounts)
            val termination = TerminationResolver.resolve(
                status = status,
                headers = state.game.headers,
                resultToken = state.game.resultToken,
                isExploration = true,
                isFinalMainlinePosition = false
            )
            _uiState.update {
                val normKey = FenCodec.toNormalizedPositionKey(move.resultingPosition)
                val cachedEval = it.fenEvaluationScores[normKey]
                val existingFeedback = it.variationFeedbacks[varKey]
                val nextClass = (existingFeedback as? MoveFeedbackState.Cached)?.classification
                val nextScore = (existingFeedback as? MoveFeedbackState.Cached)?.score ?: cachedEval
                val next = it.copy(
                    explorationBranch = updated,
                    branchOffset = offset,
                    currentPosition = move.resultingPosition,
                    currentStatus = status,
                    currentTermination = termination,
                    showEndGameOverlay = false,
                    lastMove = move.move,
                    moveAnimKey = it.moveAnimKey + 1,
                    selectedSquare = null,
                    legalTargetsForSelected = emptyMap(),
                    lastMoveClassification = nextClass,
                    lastEvaluationScore = nextScore,
                    currentMoveFeedback = existingFeedback ?: MoveFeedbackState.Unanalyzed
                )
                next.copy(detectedOpening = computeDetectedOpening(next))
            }
            triggerVariationAnalysis(updated, offset, triggerEngineOnMiss = true)
            persistSession()
        }
    }

    // --- Board, theme, sound & display settings ---

    fun flipBoard() = updateSetting { it.copy(boardFlipped = !it.boardFlipped) }
    fun toggleDarkTheme() = updateSetting { it.copy(darkTheme = !it.darkTheme) }
    fun setBoardPalette(palette: BoardPaletteId) = updateSetting { it.copy(boardPalette = palette) }
    fun toggleCoordinates() = updateSetting { it.copy(showCoordinates = !it.showCoordinates) }
    fun toggleLegalMoves() = updateSetting { it.copy(showLegalMoves = !it.showLegalMoves) }
    fun toggleGameInfo() = updateSetting { it.copy(showGameInfo = !it.showGameInfo) }
    fun toggleEvaluationBar() = updateSetting { it.copy(showEvaluationBar = !it.showEvaluationBar) }
    fun toggleBestMoveArrows() = updateSetting { it.copy(showBestMoveArrows = !it.showBestMoveArrows) }
    fun toggleReducedMotion() = updateSetting { it.copy(reducedMotion = !it.reducedMotion) }
    fun setUserPerspective(p: UserPerspective) = updateSetting { it.copy(userPerspective = p) }

    fun openUsernameDialog() {
        _uiState.update { it.copy(showUsernameDialog = true) }
    }

    fun dismissUsernameDialog() {
        _uiState.update { it.copy(showUsernameDialog = false) }
        updateSetting { it.copy(hasPromptedForUsername = true) }
    }

    fun savePlayerUsername(username: String) {
        val clean = username.trim()
        val prevNormalized = _uiState.value.chessComState.loadedForUsername
        val nextNormalized = ChessComApiClient.normalizeUsername(clean)
        _uiState.update { it.copy(showUsernameDialog = false) }
        updateSetting {
            it.copy(
                playerUsername = clean,
                hasPromptedForUsername = true
            )
        }
        val state = _uiState.value
        if (state.hasImportedGame) {
            applyAutoOrientationForGame(state.game, usernameOverride = clean)
        }
        if (nextNormalized != prevNormalized) {
            chessComLoadJob?.cancel()
            _uiState.update { it.copy(chessComState = ChessComTabUiState()) }
            if (nextNormalized.isNotEmpty() && state.activeHomeTab == HomeTab.CHESS_COM) {
                refreshChessComGames(usernameOverride = clean)
            }
        }
    }

    fun setCurrentGameManualOutcome(userWon: Boolean) {
        val state = _uiState.value
        val record = state.activeSavedGameRecord ?: return
        val id = record.id.ifBlank {
            val raw = fullSourcePgn.ifBlank { PgnExporter.exportOriginal(state.game) }
            SavedGamesStore.computeId(raw, state.selectedGameIndex)
        }
        val userSide = GameOutcomeResolver.detectUserSide(
            white = state.game.headers.white,
            black = state.game.headers.black,
            username = state.settings.playerUsername
        )
        val outcomeToken = GameOutcomeResolver.manualOutcomeValue(userWon, userSide)
        val enrichedRecord = record.copy(id = id, manualOutcome = outcomeToken)

        _uiState.update { current ->
            val list = current.savedGames.toMutableList()
            val idx = list.indexOfFirst { it.id == id }
            if (idx >= 0) {
                list[idx] = list[idx].copy(manualOutcome = outcomeToken)
            } else if (enrichedRecord.rawPgn.isNotBlank()) {
                list.add(0, enrichedRecord)
            }
            current.copy(savedGames = list, currentSavedGameId = id)
        }

        viewModelScope.launch(analysisDispatcher) {
            val upserted = runCatching { savedGamesStore.upsert(enrichedRecord) }.getOrNull()
            val updated = runCatching { savedGamesStore.updateManualOutcome(id, outcomeToken) }.getOrNull()
                ?: upserted
                ?: return@launch
            _uiState.update { it.copy(savedGames = updated) }
        }
    }

    private fun applyAutoOrientationForGame(
        game: ChessGame,
        usernameOverride: String? = null
    ) {
        val currentSettings = _uiState.value.settings
        val username = usernameOverride ?: currentSettings.playerUsername
        val userSide = GameOutcomeResolver.detectUserSide(
            white = game.headers.white,
            black = game.headers.black,
            username = username
        ) ?: when (_uiState.value.activeSavedGameRecord?.playerColor) {
            "WHITE" -> PieceColor.WHITE
            "BLACK" -> PieceColor.BLACK
            else -> null
        } ?: return
        val shouldFlip = userSide == PieceColor.BLACK
        val targetPerspective = if (userSide == PieceColor.BLACK) {
            UserPerspective.BLACK
        } else {
            UserPerspective.WHITE
        }
        if (currentSettings.boardFlipped != shouldFlip ||
            currentSettings.userPerspective != targetPerspective
        ) {
            updateSetting {
                it.copy(
                    boardFlipped = shouldFlip,
                    userPerspective = targetPerspective
                )
            }
        }
    }

    fun toggleSoundMaster() = updateSetting { it.copy(soundMasterEnabled = !it.soundMasterEnabled) }
    fun toggleSoundMove() = updateSetting { it.copy(soundMoveEnabled = !it.soundMoveEnabled) }
    fun toggleSoundCapture() = updateSetting { it.copy(soundCaptureEnabled = !it.soundCaptureEnabled) }
    fun toggleSoundCheckMate() = updateSetting { it.copy(soundCheckMateEnabled = !it.soundCheckMateEnabled) }
    fun toggleSoundGameEnd() = updateSetting { it.copy(soundGameEndEnabled = !it.soundGameEndEnabled) }
    fun toggleSoundNavigation() = updateSetting { it.copy(soundNavigationEnabled = !it.soundNavigationEnabled) }
    fun setSoundVolume(volume: Float) = updateSetting { it.copy(soundVolume = volume.coerceIn(0f, 1f)) }

    fun previewSound(event: SoundEvent) {
        soundController.play(event, _uiState.value.settings, isNavigation = false, forcePreview = true)
    }

    // --- Stockfish engine controls ---

    fun ensureEngineReady() {
        viewModelScope.launch {
            val result = stockfishManager.ensureReady()
            result.fold(
                onSuccess = { assets ->
                    showMessage("Stockfish ready (${assets.abi})")
                },
                onFailure = { ex ->
                    showMessage(ex.message ?: "Stockfish binary not bundled")
                }
            )
        }
    }

    fun toggleStockfishAutoAnalyze() {
        val next = !_uiState.value.stockfishAutoAnalyze
        _uiState.update { it.copy(stockfishAutoAnalyze = next) }
        if (next && _uiState.value.lastAppliedMove != null) {
            analyzeLastMove()
        }
    }

    fun setStockfishSkillLevel(level: Int) {
        updateStockfishConfig { it.copy(skillLevel = level.coerceIn(0, 20)) }
    }

    fun setStockfishDepth(depth: Int) {
        updateStockfishConfig { it.copy(depth = depth.coerceIn(4, 20), moveTimeMs = null) }
    }

    fun setStockfishMoveTimeMs(moveTimeMs: Long?) {
        updateStockfishConfig { it.copy(moveTimeMs = moveTimeMs?.coerceIn(100L, 5_000L)) }
    }

    private fun updateStockfishConfig(transform: (StockfishEngineConfig) -> StockfishEngineConfig) {
        val currentConfig = _uiState.value.stockfishConfig
        val next = transform(currentConfig)
        if (next == currentConfig) return
        analysisJob?.cancel()
        cancelPendingVariationAnalysis()
        stockfishManager.uciEngine.stop()
        // Keep previously cached evaluations, classifications, and accuracies visible on screen
        // when the engine depth changes. Users can explicitly restart analysis at the new depth
        // via the Re-analyze button, or automatic upgrade fills in shallower plies in place.
        _uiState.update {
            it.copy(
                stockfishConfig = next,
                isAnalyzingGame = false,
                analysisProgress = null,
                mainlineAnalysisState = if (it.moveClassifications.isNotEmpty() && it.game.moves.isNotEmpty()) {
                    MainlineAnalysisState.Completed(it.moveClassifications.size.coerceAtMost(it.game.moves.size))
                } else {
                    MainlineAnalysisState.Idle
                }
            )
        }
        configApplyJob?.cancel()
        configApplyJob = viewModelScope.launch(analysisDispatcher) {
            delay(120)
            stockfishManager.updateEngineConfig(next)
            val snapshot = _uiState.value
            if (snapshot.game.moves.isNotEmpty()) {
                startMainlineHydrationAndAnalysis(
                    autoStartEngine = autoAnalyzeMainlineOnImport,
                    showEngineError = false
                )
            }
            val branch = snapshot.explorationBranch
            if (snapshot.isExploring && branch != null && snapshot.branchOffset > 0) {
                triggerVariationAnalysis(branch, snapshot.branchOffset, triggerEngineOnMiss = true)
            }
        }
    }

    /**
     * Evaluates the most recently played move via Stockfish (or cache hit), updating classifications,
     * evaluation scores, move accuracy, and triggering `SoundEvent.BRILLIANT` when found.
     */
    fun analyzeLastMove() {
        val state = _uiState.value
        val lastMove = state.lastAppliedMove ?: run {
            showMessage("Make or select a move first to analyze.")
            return
        }

        val posBefore = if (state.isExploring && state.explorationBranch != null) {
            val prevOffset = (state.branchOffset - 1).coerceAtLeast(0)
            state.explorationBranch.positionAtOffset(prevOffset)
        } else {
            state.game.positionAtPly((state.currentPly - 1).coerceAtLeast(0))
        }
        val posAfter = state.currentPosition
        val legalBeforeCount = ChessRules.legalMoves(posBefore).size
        val isMainlineMove = !state.isExploring
        val movePly = lastMove.ply
        val moveUci = lastMove.move.uci
        val mover = lastMove.side
        val varKey = variationKey(posBefore, moveUci)

        if (!isMainlineMove) {
            val branch = state.explorationBranch
            if (branch != null) {
                triggerVariationAnalysis(branch, state.branchOffset, triggerEngineOnMiss = true, forceEngineIfAvailable = true)
                return
            }
        }

        analysisJob?.cancel()
        analysisJob = viewModelScope.launch(analysisDispatcher) {
            OpeningBook.initialize(getApplication<Application>().applicationContext, parseDispatcher)
            refreshDetectedOpening()
            val prevOppClass = if (isMainlineMove && movePly > 1) {
                state.moveClassifications[movePly - 1]
            } else null
            val prevMainMove = if (isMainlineMove && movePly > 1) {
                state.game.moveAtPly(movePly - 1)?.move
            } else null
            val evalResult = stockfishManager.evaluateMove(
                positionBefore = posBefore,
                positionAfter = posAfter,
                playedMoveUci = moveUci,
                mover = mover,
                legalMovesBeforeCount = legalBeforeCount,
                plyNumber = movePly,
                previousOpponentClassification = prevOppClass,
                previousMoveToSquare = prevMainMove?.to,
                previousMoveWasCapture = prevMainMove?.isCapture == true
            )
            evalResult.fold(
                onSuccess = { res ->
                    val beforeNorm = FenCodec.toNormalizedPositionKey(posBefore)
                    val afterNorm = FenCodec.toNormalizedPositionKey(posAfter)
                    val feedback = MoveFeedbackState.Cached(
                        classification = res.classification,
                        score = res.scoreAfter,
                        accuracy = res.accuracy
                    )
                    _uiState.update { current ->
                        val updatedClassMap = if (isMainlineMove) {
                            current.moveClassifications + (movePly to res.classification)
                        } else {
                            current.moveClassifications
                        }
                        val resolvedBestBefore = res.bestMoveBeforeUci
                            ?: res.principalVariationsBefore.firstOrNull { it.rank == 1 }?.uciMoves?.firstOrNull()
                        val updatedBestMoves = if (isMainlineMove && !resolvedBestBefore.isNullOrBlank()) {
                            current.moveBestMoves + (movePly to resolvedBestBefore)
                        } else {
                            current.moveBestMoves
                        }
                        var updatedEvalMap = current.moveEvaluationScores
                        if (isMainlineMove) {
                            if (movePly == 1 && res.scoreBefore != null && !updatedEvalMap.containsKey(0)) {
                                updatedEvalMap = updatedEvalMap + (0 to res.scoreBefore)
                            }
                            if (res.scoreAfter != null) {
                                updatedEvalMap = updatedEvalMap + (movePly to res.scoreAfter)
                            }
                        }
                        var updatedFenMap = current.fenEvaluationScores
                        if (res.scoreBefore != null) {
                            updatedFenMap = updatedFenMap + (beforeNorm to res.scoreBefore)
                        }
                        if (res.scoreAfter != null) {
                            updatedFenMap = updatedFenMap + (afterNorm to res.scoreAfter)
                        }
                        var updatedFenPvs = current.fenPrincipalVariations
                        if (res.principalVariationsBefore.isNotEmpty()) {
                            updatedFenPvs = updatedFenPvs + (beforeNorm to res.principalVariationsBefore)
                        }
                        if (res.principalVariationsAfter.isNotEmpty()) {
                            updatedFenPvs = updatedFenPvs + (afterNorm to res.principalVariationsAfter)
                        }
                        val resolvedBestAfter = res.bestMoveAfterUci
                            ?: res.principalVariationsAfter.firstOrNull { it.rank == 1 }?.uciMoves?.firstOrNull()
                        var updatedFenBestMoves = current.fenBestMoves
                        if (!resolvedBestBefore.isNullOrBlank()) {
                            updatedFenBestMoves = updatedFenBestMoves + (beforeNorm to resolvedBestBefore)
                        }
                        if (!resolvedBestAfter.isNullOrBlank()) {
                            updatedFenBestMoves = updatedFenBestMoves + (afterNorm to resolvedBestAfter)
                        }
                        val updatedAccMap = if (isMainlineMove && res.accuracy != null) {
                            current.moveAccuracies + (movePly to res.accuracy)
                        } else {
                            current.moveAccuracies
                        }
                        val updatedVarFeedbacks = if (!isMainlineMove) {
                            current.variationFeedbacks + (varKey to feedback)
                        } else {
                            current.variationFeedbacks
                        }
                        val updatedVarBestMoves = if (!isMainlineMove && !resolvedBestBefore.isNullOrBlank()) {
                            current.variationBestMoves + (varKey to resolvedBestBefore)
                        } else {
                            current.variationBestMoves
                        }
                        val currentNorm = FenCodec.toNormalizedPositionKey(current.currentPosition)
                        val viewingAfter = currentNorm == afterNorm
                        val viewingBefore = currentNorm == beforeNorm
                        current.copy(
                            moveClassifications = updatedClassMap,
                            moveBestMoves = updatedBestMoves,
                            moveEvaluationScores = updatedEvalMap,
                            fenEvaluationScores = updatedFenMap,
                            fenPrincipalVariations = updatedFenPvs,
                            fenBestMoves = updatedFenBestMoves,
                            moveAccuracies = updatedAccMap,
                            variationFeedbacks = updatedVarFeedbacks,
                            variationBestMoves = updatedVarBestMoves,
                            lastMoveClassification = if (viewingAfter) res.classification else current.lastMoveClassification,
                            lastEvaluationScore = when {
                                viewingAfter -> res.scoreAfter
                                viewingBefore -> res.scoreBefore ?: current.lastEvaluationScore
                                else -> current.lastEvaluationScore
                            },
                            currentMoveFeedback = if (viewingAfter) feedback else current.currentMoveFeedback
                        )
                    }
                    if (res.classification == MoveClassification.BRILLIANT) {
                        soundController.play(
                            SoundEvent.BRILLIANT,
                            _uiState.value.settings,
                            isNavigation = false
                        )
                    }
                },
                onFailure = { ex ->
                    showMessage(ex.message ?: "Stockfish analysis failed.")
                }
            )
        }
    }

    /**
     * Reviews/resumes the entire mainline game sequentially in the background, reading from
     * persistent [AnalysisCache] first and querying Stockfish only for uncached plies.
     */
    fun analyzeGame() {
        val game = _uiState.value.game
        if (game.moves.isEmpty()) {
            showMessage("Import or make moves first to review the game.")
            return
        }
        startMainlineHydrationAndAnalysis(autoStartEngine = true, showEngineError = true)
    }

    /**
     * Explicitly restarts analysis of the current game at the current engine depth while keeping
     * previously cached results visible underneath until each ply's refreshed result arrives.
     */
    fun restartGameAnalysis(openPopup: Boolean = false) {
        val game = _uiState.value.game
        if (game.moves.isEmpty()) {
            showMessage("Import or make moves first to analyze the game.")
            return
        }
        val matchup = "${game.headers.white} vs ${game.headers.black}"
        if (openPopup) {
            openSummaryOnAnalysisComplete = true
            _uiState.update {
                it.copy(importFlowState = ImportFlowState.Analyzing(0, game.moves.size, matchup))
            }
        }
        startMainlineHydrationAndAnalysis(
            autoStartEngine = true,
            showEngineError = true,
            driveImportPopup = openPopup,
            forceReanalyze = true
        )
    }

    fun stopGameAnalysis() {
        val state = _uiState.value
        val total = state.game.moves.size
        val done = (state.analysisProgress?.first ?: state.moveClassifications.size).coerceIn(0, total)
        analysisJob?.cancel()
        stockfishManager.uciEngine.stop()
        AnalysisNotificationHelper.cancel(getApplication<Application>().applicationContext)
        _uiState.update {
            it.copy(
                isAnalyzingGame = false,
                analysisProgress = null,
                mainlineAnalysisState = if (total > 0 && done < total) {
                    MainlineAnalysisState.Cancelled(done, total)
                } else if (total > 0 && done >= total) {
                    MainlineAnalysisState.Completed(total)
                } else {
                    MainlineAnalysisState.Idle
                }
            )
        }
        persistSavedGameSnapshot()
    }

    fun clearAnalysisCache() {
        stopGameAnalysis()
        cancelPendingVariationAnalysis()
        viewModelScope.launch(analysisDispatcher) {
            stockfishManager.clearPositionCache()
            analysisCache.clearAll()
            _uiState.update {
                it.copy(
                    moveClassifications = emptyMap(),
                    moveBestMoves = emptyMap(),
                    moveEvaluationScores = emptyMap(),
                    fenEvaluationScores = emptyMap(),
                    fenPrincipalVariations = emptyMap(),
                    fenBestMoves = emptyMap(),
                    moveAccuracies = emptyMap(),
                    variationFeedbacks = emptyMap(),
                    variationBestMoves = emptyMap(),
                    lastMoveClassification = null,
                    lastEvaluationScore = null,
                    currentMoveFeedback = MoveFeedbackState.Unanalyzed,
                    mainlineAnalysisState = MainlineAnalysisState.Idle,
                    isAnalyzingGame = false,
                    analysisProgress = null,
                    analyzedDepth = null,
                    lastAnalysisFailed = false
                )
            }
            showMessage("Analysis cache cleared")
        }
    }

    private fun startMainlineHydrationAndAnalysis(
        autoStartEngine: Boolean,
        showEngineError: Boolean,
        driveImportPopup: Boolean = false,
        forceReanalyze: Boolean = false
    ) {
        val gameSnapshot = _uiState.value.game
        val moves = gameSnapshot.moves
        val matchup = "${gameSnapshot.headers.white} vs ${gameSnapshot.headers.black}"
        analysisJob?.cancel()

        if (moves.isEmpty()) {
            _uiState.update {
                it.copy(
                    isAnalyzingGame = false,
                    analysisProgress = null,
                    mainlineAnalysisState = MainlineAnalysisState.Idle
                )
            }
            return
        }

        val gameId = gameSnapshot.id
        val total = moves.size

        analysisJob = viewModelScope.launch(analysisDispatcher) {
            val evalConfig = _uiState.value.stockfishConfig.let {
                it.copy(multiPv = it.clampedMultiPv.coerceAtLeast(3))
            }

            // Phase 1: Hydrate strictly from persistent AnalysisCache (zero Stockfish calls).
            // Exact-or-deeper hits go into `exactCachePlies`. If an exact entry is missing, fall
            // back to any previously cached depth so the user never loses existing analysis when
            // changing engine depth.
            val hydratedClassMap = LinkedHashMap<Int, MoveClassification>()
            val hydratedBestMoves = LinkedHashMap<Int, String>()
            val hydratedMoveScores = LinkedHashMap<Int, EngineScore>()
            val hydratedFenScores = LinkedHashMap<String, EngineScore>()
            val hydratedFenPvs = LinkedHashMap<String, List<com.example.chesslab.chess.analysis.PrincipalVariation>>()
            val hydratedFenBestMoves = LinkedHashMap<String, String>()
            val hydratedAccMap = LinkedHashMap<Int, Double>()
            val exactCachePlies = HashSet<Int>()
            val hydratedDepths = mutableListOf<Int>()

            val initNorm = FenCodec.toNormalizedPositionKey(gameSnapshot.initialPosition)
            val cached0 = stockfishManager.getCachedPositionEval(gameSnapshot.initialPosition, evalConfig)
                ?: stockfishManager.getCachedPositionEvalAnyDepth(gameSnapshot.initialPosition, evalConfig)
            if (cached0 != null) {
                hydratedMoveScores[0] = cached0.scoreWhitePov
                hydratedFenScores[initNorm] = cached0.scoreWhitePov
                if (cached0.principalVariations.isNotEmpty()) {
                    hydratedFenPvs[initNorm] = cached0.principalVariations
                }
                val best0 = cached0.principalVariations.firstOrNull { it.rank == 1 }?.uciMoves?.firstOrNull()
                    ?: cached0.bestMoveUci
                if (!best0.isNullOrBlank()) {
                    hydratedFenBestMoves[initNorm] = best0
                }
            }

            var prevDisplayPosEval = cached0
            var posBefore = gameSnapshot.initialPosition
            for (gm in moves) {
                if (!isActive) return@launch
                val ply = gm.ply
                val afterPos = gm.resultingPosition
                val afterNorm = FenCodec.toNormalizedPositionKey(afterPos)
                val isTerminalAfter = ChessRules.legalMoves(afterPos).isEmpty()

                val exactPosEval = if (!isTerminalAfter) {
                    stockfishManager.getCachedPositionEval(afterPos, evalConfig)
                } else null
                val displayPosEval = exactPosEval ?: if (!isTerminalAfter) {
                    stockfishManager.getCachedPositionEvalAnyDepth(afterPos, evalConfig)
                } else null

                if (displayPosEval != null) {
                    hydratedMoveScores[ply] = displayPosEval.scoreWhitePov
                    hydratedFenScores[afterNorm] = displayPosEval.scoreWhitePov
                    if (displayPosEval.principalVariations.isNotEmpty()) {
                        hydratedFenPvs[afterNorm] = displayPosEval.principalVariations
                    }
                    val bestAfter = displayPosEval.principalVariations.firstOrNull { it.rank == 1 }?.uciMoves?.firstOrNull()
                        ?: displayPosEval.bestMoveUci
                    if (!bestAfter.isNullOrBlank()) {
                        hydratedFenBestMoves[afterNorm] = bestAfter
                    }
                } else if (isTerminalAfter) {
                    val terminalScore = if (ChessRules.isInCheck(afterPos, afterPos.sideToMove)) {
                        EngineScore.MateIn(0)
                    } else {
                        EngineScore.Centipawns(0)
                    }
                    hydratedMoveScores[ply] = terminalScore
                    hydratedFenScores[afterNorm] = terminalScore
                }

                val exactClass = stockfishManager.getCachedMoveClassification(posBefore, gm.move.uci, evalConfig)
                val displayClass = exactClass ?: stockfishManager.getCachedMoveClassificationAnyDepth(posBefore, gm.move.uci, evalConfig)

                if (exactClass != null && (isTerminalAfter || exactPosEval != null)) {
                    exactCachePlies.add(ply)
                    exactPosEval?.depth?.let { hydratedDepths.add(it) }
                        ?: hydratedDepths.add(exactClass.depth)
                } else if (displayClass != null && (isTerminalAfter || displayPosEval != null)) {
                    displayPosEval?.depth?.let { hydratedDepths.add(it) }
                        ?: hydratedDepths.add(displayClass.depth)
                }

                if (displayClass != null && (isTerminalAfter || displayPosEval != null)) {
                    hydratedClassMap[ply] = displayClass.classification
                    displayClass.accuracy?.let { hydratedAccMap[ply] = it }
                    val bestBefore = prevDisplayPosEval?.principalVariations?.firstOrNull { it.rank == 1 }?.uciMoves?.firstOrNull()
                        ?: prevDisplayPosEval?.bestMoveUci
                        ?: displayClass.bestMoveBeforeUci
                    if (!bestBefore.isNullOrBlank()) {
                        hydratedBestMoves[ply] = bestBefore
                        val beforeNorm = FenCodec.toNormalizedPositionKey(posBefore)
                        if (!hydratedFenBestMoves.containsKey(beforeNorm)) {
                            hydratedFenBestMoves[beforeNorm] = bestBefore
                        }
                    }
                    if (ply == 1 && !hydratedMoveScores.containsKey(0) && displayClass.whiteCpBefore != null) {
                        val beforeScore = MoveClassifier.fromWhiteCentipawns(displayClass.whiteCpBefore)
                        hydratedMoveScores[0] = beforeScore
                        hydratedFenScores[initNorm] = beforeScore
                    }
                    if (!hydratedMoveScores.containsKey(ply) && displayClass.scoreAfterWhitePov != null) {
                        hydratedMoveScores[ply] = displayClass.scoreAfterWhitePov
                        hydratedFenScores[afterNorm] = displayClass.scoreAfterWhitePov
                    }
                }
                prevDisplayPosEval = displayPosEval
                posBefore = afterPos
            }

            val hydratedMinDepth = hydratedDepths.filter { it > 0 }.minOrNull()

            // Apply hydrated mainline cache immediately so UI/bar/review update without waiting.
            if (!forceReanalyze) {
                _uiState.update { current ->
                    if (current.game.id != gameId) return@update current
                    val mergedClass = current.moveClassifications + hydratedClassMap
                    val mergedBestMoves = current.moveBestMoves + hydratedBestMoves
                    val mergedMoveEval = current.moveEvaluationScores + hydratedMoveScores
                    val mergedFenEval = current.fenEvaluationScores + hydratedFenScores
                    val mergedFenPvs = current.fenPrincipalVariations + hydratedFenPvs
                    val mergedFenBestMoves = current.fenBestMoves + hydratedFenBestMoves
                    val mergedAcc = current.moveAccuracies + hydratedAccMap
                    val nextDepth = hydratedMinDepth ?: current.analyzedDepth

                    if (current.isExploring) {
                        current.copy(
                            moveClassifications = mergedClass,
                            moveBestMoves = mergedBestMoves,
                            moveEvaluationScores = mergedMoveEval,
                            fenEvaluationScores = mergedFenEval,
                            fenPrincipalVariations = mergedFenPvs,
                            fenBestMoves = mergedFenBestMoves,
                            moveAccuracies = mergedAcc,
                            analyzedDepth = nextDepth
                        )
                    } else {
                        val activePly = current.currentPly
                        val activeNorm = FenCodec.toNormalizedPositionKey(current.currentPosition)
                        val activeClass = if (activePly > 0) mergedClass[activePly] else null
                        val activeEval = mergedMoveEval[activePly] ?: mergedFenEval[activeNorm]
                        val activeAcc = if (activePly > 0) mergedAcc[activePly] else null
                        val feedback = if (activePly > 0 && activeClass != null) {
                            MoveFeedbackState.Cached(activeClass, activeEval, activeAcc)
                        } else {
                            MoveFeedbackState.Unanalyzed
                        }
                        current.copy(
                            moveClassifications = mergedClass,
                            moveBestMoves = mergedBestMoves,
                            moveEvaluationScores = mergedMoveEval,
                            fenEvaluationScores = mergedFenEval,
                            fenPrincipalVariations = mergedFenPvs,
                            fenBestMoves = mergedFenBestMoves,
                            moveAccuracies = mergedAcc,
                            lastMoveClassification = activeClass,
                            lastEvaluationScore = activeEval,
                            currentMoveFeedback = feedback,
                            analyzedDepth = nextDepth
                        )
                    }
                }
            }

            val exactDoneCount = if (forceReanalyze) 0 else exactCachePlies.size.coerceAtMost(total)
            if (!forceReanalyze && exactDoneCount >= total) {
                _uiState.update {
                    if (it.game.id != gameId) it else it.copy(
                        isAnalyzingGame = false,
                        analysisProgress = null,
                        lastAnalysisFailed = false,
                        mainlineAnalysisState = MainlineAnalysisState.Completed(total),
                        importFlowState = if (driveImportPopup) ImportFlowState.Idle else it.importFlowState,
                        currentDestination = if (driveImportPopup && openSummaryOnAnalysisComplete) {
                            AppDestination.GAME_SUMMARY
                        } else {
                            it.currentDestination
                        }
                    )
                }
                if (driveImportPopup) openSummaryOnAnalysisComplete = false
                persistSavedGameSnapshot()
                return@launch
            }

            val engineAvailable = stockfishManager.uciEngine.isRunning ||
                stockfishManager.storageManager.findInstalledAssets() != null
            if (!autoStartEngine || (!showEngineError && !engineAvailable)) {
                val popupError = driveImportPopup && !engineAvailable
                val displayedDone = _uiState.value.moveClassifications.size.coerceAtMost(total)
                _uiState.update {
                    if (it.game.id != gameId) it else it.copy(
                        isAnalyzingGame = false,
                        analysisProgress = null,
                        lastAnalysisFailed = popupError || (displayedDone < total && !engineAvailable && showEngineError),
                        mainlineAnalysisState = when {
                            displayedDone >= total -> MainlineAnalysisState.Completed(total)
                            displayedDone > 0 -> MainlineAnalysisState.Cancelled(displayedDone, total)
                            else -> MainlineAnalysisState.Idle
                        },
                        importFlowState = if (popupError) {
                            ImportFlowState.AnalysisUnavailable(
                                message = "Stockfish engine is not bundled on this build. You can still inspect the game summary and review moves on the board.",
                                matchup = matchup
                            )
                        } else {
                            it.importFlowState
                        }
                    )
                }
                if (popupError) openSummaryOnAnalysisComplete = false
                persistSavedGameSnapshot()
                return@launch
            }

            val completedPlies = if (forceReanalyze) {
                HashSet()
            } else {
                HashSet(exactCachePlies)
            }
            var completedSoFar = completedPlies.size.coerceAtMost(total)
            var finishedCleanly = false
            var failedMessage: String? = null
            val freshDepth = if (evalConfig.moveTimeMs == null) evalConfig.clampedDepth else null

            var lastNotificationMs = 0L
            val appContext = getApplication<Application>().applicationContext
            AnalysisNotificationHelper.showProgress(
                context = appContext,
                matchup = matchup,
                completed = completedSoFar,
                total = total
            )
            lastNotificationMs = System.currentTimeMillis()

            _uiState.update {
                val nextSaved = updateSavedGameProgressInMemory(
                    list = it.savedGames,
                    targetId = it.currentSavedGameId,
                    analyzedPlies = completedSoFar,
                    totalPlies = total
                )
                it.copy(
                    isAnalyzingGame = true,
                    analysisProgress = completedSoFar to total,
                    lastAnalysisFailed = false,
                    mainlineAnalysisState = MainlineAnalysisState.Running(completedSoFar, total),
                    savedGames = nextSaved,
                    importFlowState = if (driveImportPopup) {
                        ImportFlowState.Analyzing(completedSoFar, total, matchup)
                    } else {
                        it.importFlowState
                    }
                )
            }

            try {
                OpeningBook.initialize(getApplication<Application>().applicationContext, parseDispatcher)
                refreshDetectedOpening()
                val readyResult = stockfishManager.ensureReady()
                if (readyResult.isFailure) {
                    failedMessage = readyResult.exceptionOrNull()?.message ?: "Stockfish engine is not ready."
                    if (showEngineError) {
                        showMessage(failedMessage)
                    }
                    return@launch
                }

                var iterPosBefore = gameSnapshot.initialPosition
                var pliesSincePersist = 0
                var previousMoveClassification: MoveClassification? = null
                var previousMainlineMove: GameMove? = null
                for (gameMove in moves) {
                    while (activeVariationRequests.get() > 0 && isActive) {
                        delay(25)
                    }
                    if (!isActive || _uiState.value.game.id != gameId) break
                    val ply = gameMove.ply
                    val alreadyDoneExact = !forceReanalyze && exactCachePlies.contains(ply)

                    if (!alreadyDoneExact) {
                        val legalBeforeCount = ChessRules.legalMoves(iterPosBefore).size
                        val evalResult = stockfishManager.evaluateMove(
                            positionBefore = iterPosBefore,
                            positionAfter = gameMove.resultingPosition,
                            playedMoveUci = gameMove.move.uci,
                            mover = gameMove.side,
                            legalMovesBeforeCount = legalBeforeCount,
                            plyNumber = ply,
                            bypassCache = forceReanalyze,
                            previousOpponentClassification = previousMoveClassification,
                            previousMoveToSquare = previousMainlineMove?.move?.to,
                            previousMoveWasCapture = previousMainlineMove?.move?.isCapture == true
                        )
                        if (!isActive || _uiState.value.game.id != gameId) break
                        evalResult.fold(
                            onSuccess = { res ->
                                previousMoveClassification = res.classification
                                val beforeNorm = FenCodec.toNormalizedPositionKey(iterPosBefore)
                                val afterNorm = FenCodec.toNormalizedPositionKey(gameMove.resultingPosition)
                                completedPlies.add(ply)
                                completedSoFar = completedPlies.size.coerceAtMost(total)
                                pliesSincePersist++
                                _uiState.update { current ->
                                    if (current.game.id != gameId) return@update current
                                    val nextClass = current.moveClassifications + (ply to res.classification)
                                    val bestBefore = res.bestMoveBeforeUci
                                        ?: res.principalVariationsBefore.firstOrNull { it.rank == 1 }?.uciMoves?.firstOrNull()
                                    val nextBestMoves = if (!bestBefore.isNullOrBlank()) {
                                        current.moveBestMoves + (ply to bestBefore)
                                    } else {
                                        current.moveBestMoves
                                    }
                                    var nextEval = current.moveEvaluationScores
                                    if (res.scoreBefore != null && !nextEval.containsKey(ply - 1)) {
                                        nextEval = nextEval + ((ply - 1) to res.scoreBefore)
                                    }
                                    if (res.scoreAfter != null) {
                                        nextEval = nextEval + (ply to res.scoreAfter)
                                    }
                                    var nextFenMap = current.fenEvaluationScores
                                    if (res.scoreBefore != null) {
                                        nextFenMap = nextFenMap + (beforeNorm to res.scoreBefore)
                                    }
                                    if (res.scoreAfter != null) {
                                        nextFenMap = nextFenMap + (afterNorm to res.scoreAfter)
                                    }
                                    var nextFenPvs = current.fenPrincipalVariations
                                    if (res.principalVariationsBefore.isNotEmpty()) {
                                        nextFenPvs = nextFenPvs + (beforeNorm to res.principalVariationsBefore)
                                    }
                                    if (res.principalVariationsAfter.isNotEmpty()) {
                                        nextFenPvs = nextFenPvs + (afterNorm to res.principalVariationsAfter)
                                    }
                                    val bestAfter = res.bestMoveAfterUci
                                        ?: res.principalVariationsAfter.firstOrNull { it.rank == 1 }?.uciMoves?.firstOrNull()
                                    var nextFenBestMoves = current.fenBestMoves
                                    if (!bestBefore.isNullOrBlank()) {
                                        nextFenBestMoves = nextFenBestMoves + (beforeNorm to bestBefore)
                                    }
                                    if (!bestAfter.isNullOrBlank()) {
                                        nextFenBestMoves = nextFenBestMoves + (afterNorm to bestAfter)
                                    }
                                    val nextAcc = if (res.accuracy != null) {
                                        current.moveAccuracies + (ply to res.accuracy)
                                    } else {
                                        current.moveAccuracies
                                    }
                                    val isViewingPly = !current.isExploring && current.currentPly == ply
                                    val isViewingPlyZero = !current.isExploring && current.currentPly == 0 && ply == 1
                                    val updatedFeedback = if (isViewingPly) {
                                        MoveFeedbackState.Cached(res.classification, res.scoreAfter, res.accuracy)
                                    } else {
                                        current.currentMoveFeedback
                                    }
                                    val nextSaved = updateSavedGameProgressInMemory(
                                        list = current.savedGames,
                                        targetId = current.currentSavedGameId,
                                        analyzedPlies = maxOf(completedSoFar, nextClass.size.coerceAtMost(total)),
                                        totalPlies = total
                                    )
                                    current.copy(
                                        moveClassifications = nextClass,
                                        moveBestMoves = nextBestMoves,
                                        moveEvaluationScores = nextEval,
                                        fenEvaluationScores = nextFenMap,
                                        fenPrincipalVariations = nextFenPvs,
                                        fenBestMoves = nextFenBestMoves,
                                        moveAccuracies = nextAcc,
                                        lastMoveClassification = if (isViewingPly) res.classification else current.lastMoveClassification,
                                        lastEvaluationScore = when {
                                            isViewingPly -> res.scoreAfter
                                            isViewingPlyZero -> res.scoreBefore ?: current.lastEvaluationScore
                                            else -> current.lastEvaluationScore
                                        },
                                        currentMoveFeedback = updatedFeedback,
                                        analysisProgress = completedSoFar to total,
                                        mainlineAnalysisState = MainlineAnalysisState.Running(completedSoFar, total),
                                        savedGames = nextSaved,
                                        importFlowState = if (driveImportPopup && current.importFlowState is ImportFlowState.Analyzing) {
                                            ImportFlowState.Analyzing(completedSoFar, total, matchup)
                                        } else {
                                            current.importFlowState
                                        }
                                    )
                                }
                                val latestState = _uiState.value
                                if (res.classification == MoveClassification.BRILLIANT &&
                                    latestState.game.id == gameId &&
                                    !latestState.isExploring &&
                                    latestState.currentPly == ply &&
                                    latestState.currentDestination == AppDestination.BOARD_REVIEW
                                ) {
                                    soundController.play(
                                        SoundEvent.BRILLIANT,
                                        latestState.settings,
                                        isNavigation = false
                                    )
                                }
                                val nowMs = System.currentTimeMillis()
                                if (completedSoFar >= total || nowMs - lastNotificationMs >= 300L) {
                                    lastNotificationMs = nowMs
                                    AnalysisNotificationHelper.showProgress(
                                        context = appContext,
                                        matchup = matchup,
                                        completed = completedSoFar,
                                        total = total
                                    )
                                }
                                if (pliesSincePersist >= 4) {
                                    pliesSincePersist = 0
                                    persistSavedGameSnapshot()
                                }
                            },
                            onFailure = { ex ->
                                failedMessage = ex.message ?: "Game review failed."
                                if (showEngineError) {
                                    showMessage(failedMessage)
                                }
                                return@launch
                            }
                        )
                    } else {
                        previousMoveClassification = hydratedClassMap[ply] ?: _uiState.value.moveClassifications[ply]
                        completedPlies.add(ply)
                        completedSoFar = completedPlies.size.coerceAtMost(total)
                        _uiState.update {
                            if (it.game.id != gameId) it else it.copy(
                                analysisProgress = completedSoFar to total,
                                mainlineAnalysisState = MainlineAnalysisState.Running(completedSoFar, total),
                                importFlowState = if (driveImportPopup && it.importFlowState is ImportFlowState.Analyzing) {
                                    ImportFlowState.Analyzing(completedSoFar, total, matchup)
                                } else {
                                    it.importFlowState
                                }
                            )
                        }
                    }
                    iterPosBefore = gameMove.resultingPosition
                    previousMainlineMove = gameMove
                }
                if (isActive && _uiState.value.game.id == gameId) {
                    finishedCleanly = true
                }
            } finally {
                val finalDone = completedPlies.size.coerceAtMost(total)
                val uiDone = _uiState.value.moveClassifications.size.coerceAtMost(total)
                val didCompleteAll = finishedCleanly || finalDone >= total || uiDone >= total
                val didFail = !didCompleteAll && failedMessage != null
                val didCompletePopup = driveImportPopup && (finishedCleanly || finalDone >= total)
                val didFailPopup = driveImportPopup && !didCompletePopup && failedMessage != null
                if (didCompleteAll) {
                    AnalysisNotificationHelper.showCompleted(appContext, matchup, total)
                } else if (didFail) {
                    AnalysisNotificationHelper.showFailed(appContext, matchup, failedMessage)
                } else {
                    AnalysisNotificationHelper.cancel(appContext)
                }
                _uiState.update { current ->
                    if (current.game.id != gameId) {
                        current.copy(isAnalyzingGame = false, analysisProgress = null)
                    } else {
                        current.copy(
                            isAnalyzingGame = false,
                            analysisProgress = null,
                            lastAnalysisFailed = didFail,
                            analyzedDepth = if (finishedCleanly && freshDepth != null) freshDepth else current.analyzedDepth,
                            mainlineAnalysisState = when {
                                finishedCleanly || finalDone >= total -> MainlineAnalysisState.Completed(total)
                                uiDone >= total -> MainlineAnalysisState.Completed(total)
                                else -> MainlineAnalysisState.Cancelled(maxOf(finalDone, uiDone), total)
                            },
                            importFlowState = when {
                                didCompletePopup -> ImportFlowState.Idle
                                didFailPopup -> ImportFlowState.AnalysisUnavailable(
                                    message = failedMessage ?: "Stockfish analysis failed.",
                                    matchup = matchup
                                )
                                driveImportPopup && current.importFlowState is ImportFlowState.Analyzing -> ImportFlowState.Idle
                                else -> current.importFlowState
                            },
                            currentDestination = if (didCompletePopup && openSummaryOnAnalysisComplete) {
                                AppDestination.GAME_SUMMARY
                            } else {
                                current.currentDestination
                            }
                        )
                    }
                }
                if (didCompletePopup || didFailPopup) {
                    openSummaryOnAnalysisComplete = false
                }
                persistSavedGameSnapshot()
            }
        }
    }

    private fun cancelPendingVariationAnalysis() {
        variationRequestToken++
        variationAnalysisJob?.cancel()
        variationAnalysisJob = null
        if (variationActiveInEngine) {
            variationActiveInEngine = false
            stockfishManager.uciEngine.stop()
        }
        _uiState.update { current ->
            val cleaned = current.variationFeedbacks.filterValues { it !is MoveFeedbackState.Analyzing }
            val nextFeedback = if (current.currentMoveFeedback is MoveFeedbackState.Analyzing) {
                MoveFeedbackState.Unanalyzed
            } else {
                current.currentMoveFeedback
            }
            if (cleaned.size == current.variationFeedbacks.size && nextFeedback == current.currentMoveFeedback) {
                current
            } else {
                current.copy(
                    variationFeedbacks = cleaned,
                    currentMoveFeedback = nextFeedback
                )
            }
        }
    }

    private fun triggerVariationAnalysis(
        branch: ExplorationBranch,
        offset: Int,
        triggerEngineOnMiss: Boolean,
        forceEngineIfAvailable: Boolean = false
    ) {
        if (offset <= 0 || offset > branch.moves.size) return
        val move = branch.moves[offset - 1]
        val posBefore = branch.positionAtOffset(offset - 1)
        val posAfter = move.resultingPosition
        val beforeNorm = FenCodec.toNormalizedPositionKey(posBefore)
        val afterNorm = FenCodec.toNormalizedPositionKey(posAfter)
        val varKey = variationKey(posBefore, move.move.uci)

        cancelPendingVariationAnalysis()
        val token = variationRequestToken

        val memFeedback = _uiState.value.variationFeedbacks[varKey]
        if (memFeedback is MoveFeedbackState.Cached) {
            _uiState.update { current ->
                if (!current.isExploring) return@update current
                val currentNorm = FenCodec.toNormalizedPositionKey(current.currentPosition)
                if (currentNorm != afterNorm) return@update current
                current.copy(
                    lastMoveClassification = memFeedback.classification,
                    lastEvaluationScore = memFeedback.score ?: current.fenEvaluationScores[afterNorm],
                    currentMoveFeedback = memFeedback
                )
            }
            return
        }

        variationAnalysisJob = viewModelScope.launch(analysisDispatcher) {
            val evalConfig = _uiState.value.stockfishConfig.let {
                it.copy(multiPv = it.clampedMultiPv.coerceAtLeast(3))
            }
            val isTerminalAfter = ChessRules.legalMoves(posAfter).isEmpty()
            val prevOppClass = if (offset > 1) {
                val prevMove = branch.moves[offset - 2]
                val prevParent = branch.positionAtOffset(offset - 2)
                val prevFeedback = _uiState.value.variationFeedbacks[variationKey(prevParent, prevMove.move.uci)]
                (prevFeedback as? MoveFeedbackState.Cached)?.classification
            } else if (branch.branchFromPly > 0) {
                _uiState.value.moveClassifications[branch.branchFromPly]
            } else null

            // 1. Check persistent AnalysisCache first (zero engine queries on hit).
            val cachedClass = stockfishManager.getCachedMoveClassification(posBefore, move.move.uci, evalConfig)
            val cachedAfter = if (!isTerminalAfter) {
                stockfishManager.getCachedPositionEval(posAfter, evalConfig)
            } else null

            if (cachedClass != null && (isTerminalAfter || cachedAfter != null)) {
                val cachedBefore = stockfishManager.getCachedPositionEval(posBefore, evalConfig)
                val cachedBestBefore = cachedBefore?.principalVariations?.firstOrNull { it.rank == 1 }?.uciMoves?.firstOrNull()
                    ?: cachedBefore?.bestMoveUci
                    ?: cachedClass.bestMoveBeforeUci
                val cachedBestAfter = if (isTerminalAfter) null else {
                    cachedAfter?.principalVariations?.firstOrNull { it.rank == 1 }?.uciMoves?.firstOrNull()
                        ?: cachedAfter?.bestMoveUci
                }
                val scoreAfter = if (isTerminalAfter) {
                    if (ChessRules.isInCheck(posAfter, posAfter.sideToMove)) EngineScore.MateIn(0)
                    else EngineScore.Centipawns(0)
                } else {
                    cachedAfter?.scoreWhitePov ?: cachedClass.scoreAfterWhitePov
                }
                val feedback = MoveFeedbackState.Cached(
                    classification = cachedClass.classification,
                    score = scoreAfter,
                    accuracy = cachedClass.accuracy
                )
                if (token != variationRequestToken || !isActive) return@launch
                applyVariationFeedbackResult(
                    token = token,
                    varKey = varKey,
                    beforeNorm = beforeNorm,
                    afterNorm = afterNorm,
                    feedback = feedback,
                    scoreBefore = cachedBefore?.scoreWhitePov,
                    scoreAfter = scoreAfter,
                    pvsBefore = cachedBefore?.principalVariations ?: emptyList(),
                    pvsAfter = cachedAfter?.principalVariations ?: emptyList(),
                    bestMoveBeforeUci = cachedBestBefore,
                    bestMoveAfterUci = cachedBestAfter
                )
                return@launch
            }

            // 2. Cache miss -> check if engine can run on demand.
            val shouldRunEngine = triggerEngineOnMiss &&
                (forceEngineIfAvailable || autoAnalyzeVariations) &&
                (stockfishManager.uciEngine.isRunning || stockfishManager.storageManager.findInstalledAssets() != null)
            if (!shouldRunEngine) {
                if (forceEngineIfAvailable) {
                    showMessage("Stockfish binary not bundled")
                }
                return@launch
            }

            // Mark only this variation move as Analyzing...
            _uiState.update { current ->
                if (token != variationRequestToken) return@update current
                val activeVarKey = activeVariationKey(current)
                current.copy(
                    variationFeedbacks = current.variationFeedbacks + (varKey to MoveFeedbackState.Analyzing),
                    lastMoveClassification = if (activeVarKey == varKey) null else current.lastMoveClassification,
                    currentMoveFeedback = if (activeVarKey == varKey) MoveFeedbackState.Analyzing else current.currentMoveFeedback
                )
            }

            activeVariationRequests.incrementAndGet()
            variationActiveInEngine = true
            try {
                OpeningBook.initialize(getApplication<Application>().applicationContext, parseDispatcher)
                refreshDetectedOpening()
                val legalBeforeCount = ChessRules.legalMoves(posBefore).size
                val prevVarMove = if (offset > 1) {
                    branch.moves[offset - 2].move
                } else if (branch.branchFromPly > 0) {
                    _uiState.value.game.moveAtPly(branch.branchFromPly)?.move
                } else null
                val evalResult = stockfishManager.evaluateMove(
                    positionBefore = posBefore,
                    positionAfter = posAfter,
                    playedMoveUci = move.move.uci,
                    mover = move.side,
                    legalMovesBeforeCount = legalBeforeCount,
                    plyNumber = move.ply,
                    previousOpponentClassification = prevOppClass,
                    previousMoveToSquare = prevVarMove?.to,
                    previousMoveWasCapture = prevVarMove?.isCapture == true
                )
                if (token != variationRequestToken || !isActive) return@launch
                evalResult.fold(
                    onSuccess = { res ->
                        val feedback = MoveFeedbackState.Cached(
                            classification = res.classification,
                            score = res.scoreAfter,
                            accuracy = res.accuracy
                        )
                        applyVariationFeedbackResult(
                            token = token,
                            varKey = varKey,
                            beforeNorm = beforeNorm,
                            afterNorm = afterNorm,
                            feedback = feedback,
                            scoreBefore = res.scoreBefore,
                            scoreAfter = res.scoreAfter,
                            pvsBefore = res.principalVariationsBefore,
                            pvsAfter = res.principalVariationsAfter,
                            bestMoveBeforeUci = res.bestMoveBeforeUci
                                ?: res.principalVariationsBefore.firstOrNull { it.rank == 1 }?.uciMoves?.firstOrNull(),
                            bestMoveAfterUci = res.bestMoveAfterUci
                                ?: res.principalVariationsAfter.firstOrNull { it.rank == 1 }?.uciMoves?.firstOrNull()
                        )
                        if (res.classification == MoveClassification.BRILLIANT &&
                            activeVariationKey(_uiState.value) == varKey
                        ) {
                            soundController.play(
                                SoundEvent.BRILLIANT,
                                _uiState.value.settings,
                                isNavigation = false
                            )
                        }
                    },
                    onFailure = { ex ->
                        if (token != variationRequestToken || !isActive) return@fold
                        _uiState.update { current ->
                            val cleaned = current.variationFeedbacks.toMutableMap().apply { remove(varKey) }
                            val activeVarKey = activeVariationKey(current)
                            current.copy(
                                variationFeedbacks = cleaned,
                                currentMoveFeedback = if (activeVarKey == varKey) MoveFeedbackState.Unanalyzed else current.currentMoveFeedback
                            )
                        }
                        if (forceEngineIfAvailable) {
                            showMessage(ex.message ?: "Stockfish analysis failed.")
                        }
                    }
                )
            } finally {
                variationActiveInEngine = false
                activeVariationRequests.decrementAndGet()
            }
        }
    }

    private fun applyVariationFeedbackResult(
        token: Long,
        varKey: String,
        beforeNorm: String,
        afterNorm: String,
        feedback: MoveFeedbackState.Cached,
        scoreBefore: EngineScore?,
        scoreAfter: EngineScore?,
        pvsBefore: List<com.example.chesslab.chess.analysis.PrincipalVariation> = emptyList(),
        pvsAfter: List<com.example.chesslab.chess.analysis.PrincipalVariation> = emptyList(),
        bestMoveBeforeUci: String? = null,
        bestMoveAfterUci: String? = null
    ) {
        _uiState.update { current ->
            if (token != variationRequestToken) return@update current
            var nextFenMap = current.fenEvaluationScores
            if (scoreBefore != null) nextFenMap = nextFenMap + (beforeNorm to scoreBefore)
            if (scoreAfter != null) nextFenMap = nextFenMap + (afterNorm to scoreAfter)
            var nextFenPvs = current.fenPrincipalVariations
            if (pvsBefore.isNotEmpty()) nextFenPvs = nextFenPvs + (beforeNorm to pvsBefore)
            if (pvsAfter.isNotEmpty()) nextFenPvs = nextFenPvs + (afterNorm to pvsAfter)
            var nextFenBestMoves = current.fenBestMoves
            if (!bestMoveBeforeUci.isNullOrBlank()) nextFenBestMoves = nextFenBestMoves + (beforeNorm to bestMoveBeforeUci)
            if (!bestMoveAfterUci.isNullOrBlank()) nextFenBestMoves = nextFenBestMoves + (afterNorm to bestMoveAfterUci)
            val nextVarFeedbacks = current.variationFeedbacks + (varKey to feedback)
            val nextVarBestMoves = if (!bestMoveBeforeUci.isNullOrBlank()) {
                current.variationBestMoves + (varKey to bestMoveBeforeUci)
            } else {
                current.variationBestMoves
            }
            val isViewingThisVariation = activeVariationKey(current) == varKey
            current.copy(
                fenEvaluationScores = nextFenMap,
                fenPrincipalVariations = nextFenPvs,
                fenBestMoves = nextFenBestMoves,
                variationFeedbacks = nextVarFeedbacks,
                variationBestMoves = nextVarBestMoves,
                lastMoveClassification = if (isViewingThisVariation) feedback.classification else current.lastMoveClassification,
                lastEvaluationScore = if (isViewingThisVariation) scoreAfter else current.lastEvaluationScore,
                currentMoveFeedback = if (isViewingThisVariation) feedback else current.currentMoveFeedback
            )
        }
    }

    private fun activeVariationKey(state: ChessLabUiState): String? {
        if (!state.isExploring) return null
        val branch = state.explorationBranch ?: return null
        val offset = state.branchOffset
        if (offset <= 0 || offset > branch.moves.size) return null
        val move = branch.moves[offset - 1]
        val parentPos = branch.positionAtOffset(offset - 1)
        return variationKey(parentPos, move.move.uci)
    }

    private fun variationKey(parentPosition: Position, moveUci: String): String {
        return "${FenCodec.toNormalizedPositionKey(parentPosition)}|${moveUci.lowercase(Locale.US)}"
    }

    private fun updateSetting(transform: (com.example.chesslab.data.UserSettings) -> com.example.chesslab.data.UserSettings) {
        val next = transform(_uiState.value.settings)
        _uiState.update { it.copy(settings = next) }
        pendingSettingsWrites++
        viewModelScope.launch {
            try {
                preferences.updateSettings(transform)
            } finally {
                pendingSettingsWrites = (pendingSettingsWrites - 1).coerceAtLeast(0)
            }
        }
    }

    fun buildOriginalPgnExport(): String = PgnExporter.exportOriginal(_uiState.value.game)

    fun buildVariationPgnExport(): String? {
        val state = _uiState.value
        val branch = state.explorationBranch ?: return null
        if (branch.moves.isEmpty()) return null
        return PgnExporter.exportVariation(state.game, branch)
    }

    fun savePgnToUri(uri: Uri, content: String) {
        val appContext = getApplication<Application>().applicationContext
        viewModelScope.launch(Dispatchers.IO) {
            val result = runCatching {
                appContext.contentResolver.openOutputStream(uri)?.use { out ->
                    out.write(content.toByteArray(Charsets.UTF_8))
                    out.flush()
                } ?: throw IllegalStateException("Could not open output file")
            }
            if (result.isSuccess) {
                showMessage("PGN saved successfully")
            } else {
                showMessage("Could not save PGN file: ${result.exceptionOrNull()?.message ?: "Error"}")
            }
        }
    }

    private fun playIllegalOnce(
        animKey: Int,
        from: Square,
        to: Square,
        settings: com.example.chesslab.data.UserSettings
    ) {
        val attemptKey = "${animKey}_${from.algebraic}_${to.algebraic}"
        if (lastIllegalAttemptKey == attemptKey) return
        lastIllegalAttemptKey = attemptKey
        soundController.play(SoundEvent.ILLEGAL, settings, isNavigation = false)
    }

    private fun clearBranchSeenKeys() {
        seenTerminalKeys.removeAll { it.startsWith("branch_") }
    }

    private fun clearSelection() {
        _uiState.update {
            it.copy(selectedSquare = null, legalTargetsForSelected = emptyMap())
        }
    }

    private fun applyLoadedGameState(
        games: List<ChessGame>,
        selectedIndex: Int,
        targetPly: Int,
        branch: ExplorationBranch?,
        isExploring: Boolean,
        branchOffset: Int,
        closeImport: Boolean = false,
        showMultiPicker: Boolean = false,
        warnings: List<com.example.chesslab.chess.model.PgnWarning> = emptyList(),
        suppressTerminalAutoShow: Boolean = false,
        savedGameIdOverride: String? = null
    ) {
        val game = games.getOrElse(selectedIndex) { ChessGame.empty() }
        val effectiveExploring = isExploring && branch != null && branchOffset > 0
        val pos = if (effectiveExploring && branch != null) {
            branch.positionAtOffset(branchOffset)
        } else {
            game.positionAtPly(targetPly)
        }
        val repHistory = if (effectiveExploring && branch != null) {
            game.moves.take(branch.branchFromPly) + branch.moves.take(branchOffset)
        } else {
            game.moves.take(targetPly)
        }
        val status = ChessRules.evaluateStatus(pos, buildRepetitionCounts(game.initialPosition, repHistory))
        val lastMove = if (effectiveExploring && branch != null) {
            branch.moves.getOrNull(branchOffset - 1)?.move
        } else {
            game.moveAtPly(targetPly)?.move
        }
        val isFinalMainline = !effectiveExploring && game.moves.isNotEmpty() && targetPly == game.moves.size
        val termination = TerminationResolver.resolve(
            status = status,
            headers = game.headers,
            resultToken = game.resultToken,
            isExploration = effectiveExploring,
            isFinalMainlinePosition = isFinalMainline
        )
        if (suppressTerminalAutoShow && termination != null) {
            if (effectiveExploring && branch != null) {
                seenTerminalKeys.add("branch_${branch.branchFromPly}_${branch.moves.take(branchOffset).joinToString("-") { it.move.uci }}")
            } else {
                seenTerminalKeys.add("mainline_${game.id}_$targetPly")
            }
        }

        _uiState.update {
            val normKey = FenCodec.toNormalizedPositionKey(pos)
            val varFeedback = if (effectiveExploring && branch != null && branchOffset > 0) {
                val mv = branch.moves[branchOffset - 1]
                it.variationFeedbacks[variationKey(branch.positionAtOffset(branchOffset - 1), mv.move.uci)]
            } else null
            val cachedClass = if (!effectiveExploring && targetPly > 0) {
                it.moveClassifications[targetPly]
            } else {
                (varFeedback as? MoveFeedbackState.Cached)?.classification
            }
            val cachedEval = if (effectiveExploring) {
                (varFeedback as? MoveFeedbackState.Cached)?.score ?: it.fenEvaluationScores[normKey]
            } else {
                it.moveEvaluationScores[targetPly] ?: it.fenEvaluationScores[normKey]
            }
            val feedback = when {
                varFeedback != null -> varFeedback
                !effectiveExploring && targetPly > 0 && cachedClass != null ->
                    MoveFeedbackState.Cached(cachedClass, cachedEval, it.moveAccuracies[targetPly])
                else -> MoveFeedbackState.Unanalyzed
            }
            val next = it.copy(
                games = games,
                selectedGameIndex = selectedIndex,
                game = game,
                currentPly = targetPly,
                isExploring = effectiveExploring,
                explorationBranch = branch,
                branchOffset = branchOffset,
                currentPosition = pos,
                currentStatus = status,
                currentTermination = termination,
                showEndGameOverlay = false,
                lastMove = lastMove,
                moveAnimKey = it.moveAnimKey + 1,
                selectedSquare = null,
                legalTargetsForSelected = emptyMap(),
                pendingPromotion = null,
                warnings = warnings,
                isImporting = false,
                showImportSheet = if (closeImport) false else it.showImportSheet,
                showMultiGameSheet = if (showMultiPicker) true else it.showMultiGameSheet,
                lastMoveClassification = cachedClass,
                lastEvaluationScore = cachedEval,
                currentMoveFeedback = feedback,
                currentSavedGameId = savedGameIdOverride ?: computeActiveSavedGameId(game, selectedIndex)
            )
            next.copy(
                detectedOpening = computeDetectedOpening(next),
                mainlineOpening = computeMainlineOpening(next.game)
            )
        }
        if (games.getOrNull(selectedIndex) != null) {
            applyAutoOrientationForGame(game)
        }
    }

    private fun computeActiveSavedGameId(game: ChessGame, selectedIndex: Int): String? {
        val raw = fullSourcePgn.ifBlank { game.rawPgn }
        if (raw.isBlank()) return null
        return SavedGamesStore.computeId(raw, selectedIndex)
    }

    private fun updateSavedGameProgressInMemory(
        list: List<SavedGameRecord>,
        targetId: String?,
        analyzedPlies: Int,
        totalPlies: Int
    ): List<SavedGameRecord> {
        if (targetId == null || list.isEmpty()) return list
        val idx = list.indexOfFirst { it.id == targetId }
        if (idx < 0) return list
        val prev = list[idx]
        val next = prev.copy(
            analyzedPlies = maxOf(prev.analyzedPlies, analyzedPlies),
            totalPlies = maxOf(prev.totalPlies, totalPlies)
        )
        if (next == prev) return list
        return list.toMutableList().apply { set(idx, next) }
    }

    private fun refreshDetectedOpening() {
        _uiState.update { current ->
            val detected = computeDetectedOpening(current)
            val mainline = computeMainlineOpening(current.game)
            if (detected == current.detectedOpening && mainline == current.mainlineOpening) {
                current
            } else {
                current.copy(detectedOpening = detected, mainlineOpening = mainline)
            }
        }
    }

    private fun computeMainlineOpening(game: ChessGame): OpeningInfo? {
        if (!OpeningBook.isLoaded || game.isCustomStartPosition) return null
        var latest: OpeningInfo? = null
        for (move in game.moves) {
            OpeningBook.lookup(move.resultingPosition)?.let { latest = it }
        }
        return latest
    }

    private fun computeDetectedOpening(state: ChessLabUiState): OpeningInfo? {
        if (!OpeningBook.isLoaded || state.game.isCustomStartPosition) return null
        val activeMoves: List<GameMove> = if (state.isExploring && state.explorationBranch != null) {
            state.game.moves.take(state.explorationBranch.branchFromPly) +
                state.explorationBranch.moves.take(state.branchOffset)
        } else if (state.currentPly > 0) {
            state.game.moves.take(state.currentPly)
        } else {
            state.game.moves
        }
        var latest: OpeningInfo? = null
        for (move in activeMoves) {
            OpeningBook.lookup(move.resultingPosition)?.let { latest = it }
        }
        return latest
    }

    private fun persistSession() {
        val state = _uiState.value
        val branch = state.explorationBranch
        val session = SavedSession(
            rawPgn = if (state.hasImportedGame) {
                fullSourcePgn.ifBlank { PgnExporter.exportOriginal(state.game) }
            } else "",
            selectedGameIndex = state.selectedGameIndex,
            currentPly = state.currentPly,
            isExploring = state.isExploring,
            explorationBranchFromPly = branch?.branchFromPly ?: 0,
            explorationMovesUci = branch?.moves?.map { it.move.uci } ?: emptyList()
        )
        viewModelScope.launch {
            runCatching { preferences.saveSession(session) }
        }
    }

    private fun persistSavedGameSnapshot() {
        val state = _uiState.value
        if (!state.hasImportedGame) return
        val raw = fullSourcePgn.ifBlank { PgnExporter.exportOriginal(state.game) }
        if (raw.isBlank()) return
        val summary = state.reviewSummary
        val finalStatus = state.game.moves.lastOrNull()?.statusAfter
            ?: ChessRules.evaluateStatus(state.game.initialPosition)
        val boardOutcome = GameOutcomeResolver.encodeBoardOutcome(finalStatus)
        val existingById = state.currentSavedGameId?.let { id ->
            state.savedGames.firstOrNull { it.id == id }
        }
        val computedId = SavedGamesStore.computeId(raw, state.selectedGameIndex)
        val record = SavedGameRecord(
            id = existingById?.id ?: computedId,
            rawPgn = raw,
            selectedGameIndex = state.selectedGameIndex,
            white = state.game.headers.white.ifBlank { "White" },
            black = state.game.headers.black.ifBlank { "Black" },
            result = state.game.resultToken.ifBlank { "*" },
            date = state.game.headers.date ?: "",
            event = state.game.headers.event ?: "",
            openingName = summary.openingName,
            moveCount = (state.game.moves.size + 1) / 2,
            totalPlies = state.game.moves.size,
            analyzedPlies = summary.analyzedPlies,
            whiteAccuracy = summary.whiteAccuracy,
            blackAccuracy = summary.blackAccuracy,
            whiteAcpl = summary.whiteAcpl,
            blackAcpl = summary.blackAcpl,
            lastReviewedAtMs = System.currentTimeMillis(),
            boardOutcome = boardOutcome,
            source = existingById?.source,
            chessComUrl = existingById?.chessComUrl,
            playerColor = existingById?.playerColor,
            datePlayedMs = existingById?.datePlayedMs
        )
        viewModelScope.launch(analysisDispatcher) {
            val updated = runCatching { savedGamesStore.upsert(record) }.getOrNull() ?: return@launch
            _uiState.update { it.copy(savedGames = updated) }
        }
    }

    private fun buildRepetitionCounts(
        initialPosition: Position,
        moves: List<GameMove>
    ): Map<String, Int> {
        val counts = mutableMapOf<String, Int>()
        counts[initialPosition.repetitionKey()] = 1
        for (m in moves) {
            val k = m.resultingPosition.repetitionKey()
            counts[k] = (counts[k] ?: 0) + 1
        }
        return counts
    }
}
