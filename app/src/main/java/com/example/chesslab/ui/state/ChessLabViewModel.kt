package com.example.chesslab.ui.state

import android.app.Application
import android.net.Uri
import java.io.File
import java.io.RandomAccessFile
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.chesslab.audio.ChessSoundController
import com.example.chesslab.audio.ChessSoundPlayer
import com.example.chesslab.audio.SoundEvent
import com.example.chesslab.audio.SoundEventResolver
import com.example.chesslab.chess.analysis.MoveClassification
import com.example.chesslab.chess.analysis.MoveClassifier
import com.example.chesslab.chess.analysis.OpeningBook
import com.example.chesslab.chess.analysis.OpeningInfo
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
import com.example.chesslab.chess.model.PieceType
import com.example.chesslab.chess.model.Position
import com.example.chesslab.chess.model.Square
import com.example.chesslab.chess.model.TerminationResolver
import com.example.chesslab.chess.model.UserPerspective
import com.example.chesslab.chess.pgn.PgnExporter
import com.example.chesslab.chess.pgn.PgnParser
import com.example.chesslab.chess.rules.ChessRules
import com.example.chesslab.data.AppPreferences
import com.example.chesslab.data.BoardPaletteId
import com.example.chesslab.data.SavedSession
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class ChessLabViewModel(application: Application) : AndroidViewModel(application) {

    internal var parseDispatcher: CoroutineDispatcher = Dispatchers.IO
    internal var soundController: ChessSoundController = ChessSoundPlayer(application.applicationContext)
    internal var stockfishManager: StockfishEngineManager = StockfishEngineManager(
        storageManager = StockfishStorageManager(application.applicationContext)
    )

    private val preferences = AppPreferences(application.applicationContext)
    private val _uiState = MutableStateFlow(ChessLabUiState())
    val uiState: StateFlow<ChessLabUiState> = _uiState.asStateFlow()

    private var sessionLoaded = false
    private var restoreJob: Job? = null
    private var analysisJob: Job? = null
    private var stockfishStateJob: Job? = null
    private var fullSourcePgn: String = ""

    // Track which terminal positions have already shown their end-game experience in this review session
    private val seenTerminalKeys = mutableSetOf<String>()
    // Prevent replaying the illegal sound repeatedly for the exact same illegal attempt on the same position
    private var lastIllegalAttemptKey: String? = null

    init {
        attachStockfishManager(stockfishManager)
        viewModelScope.launch {
            preferences.settingsFlow.collect { loadedSettings ->
                _uiState.update { it.copy(settings = loadedSettings) }
            }
        }
        viewModelScope.launch {
            OpeningBook.initialize(application.applicationContext, parseDispatcher)
            refreshDetectedOpening()
        }
        restoreJob = viewModelScope.launch {
            restoreSessionIfAvailable()
        }
    }

    internal fun attachStockfishManager(manager: StockfishEngineManager) {
        stockfishManager = manager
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
        stockfishManager.uciEngine.stop()
        val manager = stockfishManager
        kotlinx.coroutines.CoroutineScope(Dispatchers.IO).launch {
            manager.quit()
        }
        soundController.release()
    }

    fun setAppInBackground(inBackground: Boolean) {
        soundController.setAppInBackground(inBackground)
        if (inBackground) {
            analysisJob?.cancel()
            stockfishManager.uciEngine.stop()
        }
    }

    private suspend fun restoreSessionIfAvailable() {
        if (sessionLoaded) return
        sessionLoaded = true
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

    fun openImportSheet() {
        _uiState.update { it.copy(showImportSheet = true, importErrors = emptyList()) }
    }

    fun closeImportSheet() {
        _uiState.update { it.copy(showImportSheet = false) }
    }

    fun updateImportDraft(text: String) {
        _uiState.update { it.copy(importDraftText = text, importErrors = emptyList()) }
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
                    _uiState.update {
                        it.copy(
                            moveClassifications = emptyMap(),
                            moveEvaluationScores = emptyMap(),
                            fenEvaluationScores = emptyMap(),
                            moveAccuracies = emptyMap(),
                            lastMoveClassification = null,
                            lastEvaluationScore = null,
                            isAnalyzingGame = false,
                            analysisProgress = null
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
                    val msg = if (result.games.size > 1) {
                        "Loaded ${result.games.size} games — pick one to analyze"
                    } else {
                        "Loaded ${firstGame.headers.white} vs ${firstGame.headers.black} (${firstGame.moves.size} plies)"
                    }
                    showMessage(msg)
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

    fun importPgnFromUri(uri: Uri) {
        _uiState.update { it.copy(isImporting = true, importErrors = emptyList()) }
        val appContext = getApplication<Application>().applicationContext
        viewModelScope.launch(Dispatchers.IO) {
            val textResult = runCatching {
                readPgnUriText(appContext, uri)
            }
            textResult.fold(
                onSuccess = { text ->
                    _uiState.update { it.copy(importDraftText = text) }
                    importPgnText(text)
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
        _uiState.update {
            it.copy(
                moveClassifications = emptyMap(),
                moveEvaluationScores = emptyMap(),
                fenEvaluationScores = emptyMap(),
                moveAccuracies = emptyMap(),
                lastMoveClassification = null,
                lastEvaluationScore = null,
                isAnalyzingGame = false,
                analysisProgress = null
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
        _uiState.update { it.copy(showMultiGameSheet = false) }
        persistSession()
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
            val cachedEval = it.fenEvaluationScores[applied.position.toFen()]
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
                lastMoveClassification = null,
                lastEvaluationScore = cachedEval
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
        if (_uiState.value.stockfishAutoAnalyze) {
            analyzeLastMove()
        }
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
        if (isManualMove && moveAt != null) {
            if (termination != null && isFirstTimeTerminal) {
                val moveEvent = SoundEventResolver.moveSoundForSide(moveAt.side, state.settings)
                val termEvent = SoundEventResolver.forTermination(termination, state.settings.userPerspective)
                    ?: SoundEventResolver.forMove(moveAt, state.settings)
                soundController.playMoveThenTerminal(moveEvent, termEvent, state.settings, isNavigation = false)
            } else {
                soundController.play(SoundEventResolver.forMove(moveAt, state.settings), state.settings, isNavigation = false)
            }
        } else if (moveAt != null) {
            if (isFirstTimeTerminal && termination != null) {
                val moveEvent = SoundEventResolver.moveSoundForSide(moveAt.side, state.settings)
                val termEvent = SoundEventResolver.forTermination(termination, state.settings.userPerspective)
                if (termEvent != null) {
                    soundController.playMoveThenTerminal(moveEvent, termEvent, state.settings, isNavigation = false)
                }
            } else if (clamped != state.currentPly || state.isExploring) {
                val navEvent = SoundEventResolver.forMove(moveAt, state.settings)
                soundController.play(navEvent, state.settings, isNavigation = true)
            }
        }
        val cachedClass = if (clamped > 0) _uiState.value.moveClassifications[clamped] else null
        val cachedEval = _uiState.value.moveEvaluationScores[clamped]
            ?: _uiState.value.fenEvaluationScores[pos.toFen()]
        _uiState.update {
            it.copy(
                lastMoveClassification = cachedClass,
                lastEvaluationScore = cachedEval,
                detectedOpening = computeDetectedOpening(it)
            )
        }
        if (_uiState.value.stockfishAutoAnalyze && !_uiState.value.isAnalyzingGame && moveAt != null && cachedClass == null) {
            analyzeLastMove()
        }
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
            val cachedEval = it.fenEvaluationScores[move.resultingPosition.toFen()]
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
                lastMoveClassification = null,
                lastEvaluationScore = cachedEval
            )
            next.copy(detectedOpening = computeDetectedOpening(next))
        }

        lastIllegalAttemptKey = null
        if (isManualMove) {
            if (termination != null && isFirstTimeTerminal) {
                val moveEvent = SoundEventResolver.moveSoundForSide(move.side, state.settings)
                val termEvent = SoundEventResolver.forTermination(termination, state.settings.userPerspective)
                    ?: SoundEventResolver.forMove(move, state.settings)
                soundController.playMoveThenTerminal(moveEvent, termEvent, state.settings, isNavigation = false)
            } else {
                soundController.play(SoundEventResolver.forMove(move, state.settings), state.settings, isNavigation = false)
            }
        } else if (isFirstTimeTerminal && termination != null) {
            val moveEvent = SoundEventResolver.moveSoundForSide(move.side, state.settings)
            val termEvent = SoundEventResolver.forTermination(termination, state.settings.userPerspective)
            if (termEvent != null) {
                soundController.playMoveThenTerminal(moveEvent, termEvent, state.settings, isNavigation = false)
            }
        } else {
            soundController.play(SoundEventResolver.forMove(move, state.settings), state.settings, isNavigation = true)
        }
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
        ChessRules.clearCaches()
        fullSourcePgn = ""
        seenTerminalKeys.clear()
        _uiState.update {
            ChessLabUiState(
                settings = it.settings,
                stockfishState = it.stockfishState,
                stockfishConfig = it.stockfishConfig,
                stockfishDeviceAbi = it.stockfishDeviceAbi,
                stockfishAutoAnalyze = it.stockfishAutoAnalyze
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
                val cachedEval = it.fenEvaluationScores[move.resultingPosition.toFen()]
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
                    lastMoveClassification = null,
                    lastEvaluationScore = cachedEval
                )
                next.copy(detectedOpening = computeDetectedOpening(next))
            }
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
    fun toggleReducedMotion() = updateSetting { it.copy(reducedMotion = !it.reducedMotion) }
    fun setUserPerspective(p: UserPerspective) = updateSetting { it.copy(userPerspective = p) }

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
        val next = transform(_uiState.value.stockfishConfig)
        _uiState.update { it.copy(stockfishConfig = next) }
        viewModelScope.launch {
            stockfishManager.updateEngineConfig(next)
        }
    }

    /**
     * Evaluates the most recently played move via Stockfish, updating cached classifications,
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

        analysisJob?.cancel()
        analysisJob = viewModelScope.launch {
            OpeningBook.initialize(getApplication<Application>().applicationContext, parseDispatcher)
            val evalResult = stockfishManager.evaluateMove(
                positionBefore = posBefore,
                positionAfter = posAfter,
                playedMoveUci = moveUci,
                mover = mover,
                legalMovesBeforeCount = legalBeforeCount,
                plyNumber = movePly
            )
            evalResult.fold(
                onSuccess = { res ->
                    val beforeFen = posBefore.toFen()
                    val afterFen = posAfter.toFen()
                    _uiState.update { current ->
                        val updatedClassMap = if (isMainlineMove) {
                            current.moveClassifications + (movePly to res.classification)
                        } else {
                            current.moveClassifications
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
                            updatedFenMap = updatedFenMap + (beforeFen to res.scoreBefore)
                        }
                        if (res.scoreAfter != null) {
                            updatedFenMap = updatedFenMap + (afterFen to res.scoreAfter)
                        }
                        val updatedAccMap = if (isMainlineMove && res.accuracy != null) {
                            current.moveAccuracies + (movePly to res.accuracy)
                        } else {
                            current.moveAccuracies
                        }
                        val currentFen = current.currentPosition.toFen()
                        val viewingAfter = currentFen == afterFen
                        val viewingBefore = currentFen == beforeFen
                        current.copy(
                            moveClassifications = updatedClassMap,
                            moveEvaluationScores = updatedEvalMap,
                            fenEvaluationScores = updatedFenMap,
                            moveAccuracies = updatedAccMap,
                            lastMoveClassification = if (viewingAfter) res.classification else current.lastMoveClassification,
                            lastEvaluationScore = when {
                                viewingAfter -> res.scoreAfter
                                viewingBefore -> res.scoreBefore ?: current.lastEvaluationScore
                                else -> current.lastEvaluationScore
                            }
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
     * Reviews the entire mainline game sequentially in the background, caching FEN evaluations
     * and computing per-move classifications and White/Black game accuracies.
     */
    fun analyzeGame() {
        val state = _uiState.value
        val game = state.game
        if (game.moves.isEmpty()) {
            showMessage("Import or make moves first to review the game.")
            return
        }

        analysisJob?.cancel()
        analysisJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isAnalyzingGame = true,
                    analysisProgress = 0 to game.moves.size
                )
            }
            try {
                OpeningBook.initialize(getApplication<Application>().applicationContext, parseDispatcher)
                val readyResult = stockfishManager.ensureReady()
                if (readyResult.isFailure) {
                    showMessage(readyResult.exceptionOrNull()?.message ?: "Stockfish engine is not ready.")
                    return@launch
                }
                val total = game.moves.size
                var posBefore = game.initialPosition
                for ((index, gameMove) in game.moves.withIndex()) {
                    if (!kotlinx.coroutines.currentCoroutineContext().isActive) break
                    val ply = gameMove.ply
                    val snapshot = _uiState.value
                    if (!snapshot.moveClassifications.containsKey(ply) ||
                        !snapshot.moveAccuracies.containsKey(ply)
                    ) {
                        val legalBeforeCount = ChessRules.legalMoves(posBefore).size
                        val evalResult = stockfishManager.evaluateMove(
                            positionBefore = posBefore,
                            positionAfter = gameMove.resultingPosition,
                            playedMoveUci = gameMove.move.uci,
                            mover = gameMove.side,
                            legalMovesBeforeCount = legalBeforeCount,
                            plyNumber = ply
                        )
                        evalResult.fold(
                            onSuccess = { res ->
                                val beforeFen = posBefore.toFen()
                                val afterFen = gameMove.resultingPosition.toFen()
                                _uiState.update { current ->
                                    val nextClass = current.moveClassifications + (ply to res.classification)
                                    var nextEval = current.moveEvaluationScores
                                    if (ply == 1 && res.scoreBefore != null && !nextEval.containsKey(0)) {
                                        nextEval = nextEval + (0 to res.scoreBefore)
                                    }
                                    if (res.scoreAfter != null) {
                                        nextEval = nextEval + (ply to res.scoreAfter)
                                    }
                                    var nextFenMap = current.fenEvaluationScores
                                    if (res.scoreBefore != null) {
                                        nextFenMap = nextFenMap + (beforeFen to res.scoreBefore)
                                    }
                                    if (res.scoreAfter != null) {
                                        nextFenMap = nextFenMap + (afterFen to res.scoreAfter)
                                    }
                                    val nextAcc = if (res.accuracy != null) {
                                        current.moveAccuracies + (ply to res.accuracy)
                                    } else {
                                        current.moveAccuracies
                                    }
                                    val isViewingPly = !current.isExploring && current.currentPly == ply
                                    val isViewingPlyZero = !current.isExploring && current.currentPly == 0 && ply == 1
                                    current.copy(
                                        moveClassifications = nextClass,
                                        moveEvaluationScores = nextEval,
                                        fenEvaluationScores = nextFenMap,
                                        moveAccuracies = nextAcc,
                                        lastMoveClassification = if (isViewingPly) res.classification else current.lastMoveClassification,
                                        lastEvaluationScore = when {
                                            isViewingPly -> res.scoreAfter
                                            isViewingPlyZero -> res.scoreBefore ?: current.lastEvaluationScore
                                            else -> current.lastEvaluationScore
                                        },
                                        analysisProgress = (index + 1) to total
                                    )
                                }
                            },
                            onFailure = { ex ->
                                showMessage(ex.message ?: "Game review failed.")
                                return@launch
                            }
                        )
                    } else {
                        _uiState.update { it.copy(analysisProgress = (index + 1) to total) }
                    }
                    posBefore = gameMove.resultingPosition
                }
            } finally {
                _uiState.update {
                    it.copy(
                        isAnalyzingGame = false,
                        analysisProgress = null
                    )
                }
            }
        }
    }

    fun stopGameAnalysis() {
        analysisJob?.cancel()
        stockfishManager.uciEngine.stop()
        _uiState.update {
            it.copy(
                isAnalyzingGame = false,
                analysisProgress = null
            )
        }
    }

    private fun updateSetting(transform: (com.example.chesslab.data.UserSettings) -> com.example.chesslab.data.UserSettings) {
        val next = transform(_uiState.value.settings)
        _uiState.update { it.copy(settings = next) }
        viewModelScope.launch {
            preferences.updateSettings { next }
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
        suppressTerminalAutoShow: Boolean = false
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
            val cachedClass = if (!effectiveExploring && targetPly > 0) it.moveClassifications[targetPly] else null
            val cachedEval = if (effectiveExploring) {
                it.fenEvaluationScores[pos.toFen()]
            } else {
                it.moveEvaluationScores[targetPly] ?: it.fenEvaluationScores[pos.toFen()]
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
                lastEvaluationScore = cachedEval
            )
            next.copy(detectedOpening = computeDetectedOpening(next))
        }
    }

    private fun refreshDetectedOpening() {
        _uiState.update { current ->
            val detected = computeDetectedOpening(current)
            if (detected == current.detectedOpening) current else current.copy(detectedOpening = detected)
        }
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
