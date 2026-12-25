package com.example.chesslab.ui.state

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.chesslab.chess.model.ChessGame
import com.example.chesslab.chess.model.ExplorationBranch
import com.example.chesslab.chess.model.GameMove
import com.example.chesslab.chess.model.PgnError
import com.example.chesslab.chess.model.PgnImportResult
import com.example.chesslab.chess.model.PieceType
import com.example.chesslab.chess.model.Position
import com.example.chesslab.chess.model.Square
import com.example.chesslab.chess.pgn.PgnExporter
import com.example.chesslab.chess.pgn.PgnParser
import com.example.chesslab.chess.rules.ChessRules
import com.example.chesslab.data.AppPreferences
import com.example.chesslab.data.BoardPaletteId
import com.example.chesslab.data.SavedSession
import com.example.chesslab.data.UserSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class ChessLabViewModel(application: Application) : AndroidViewModel(application) {

    internal var parseDispatcher: kotlinx.coroutines.CoroutineDispatcher = Dispatchers.Default

    private val preferences = AppPreferences(application.applicationContext)
    private val _uiState = MutableStateFlow(ChessLabUiState())
    val uiState: StateFlow<ChessLabUiState> = _uiState.asStateFlow()

    private var sessionLoaded = false
    private var fullSourcePgn: String = ""

    init {
        viewModelScope.launch {
            preferences.settingsFlow.collect { loadedSettings ->
                _uiState.update { it.copy(settings = loadedSettings) }
            }
        }
        viewModelScope.launch {
            restoreSessionIfAvailable()
        }
    }

    private suspend fun restoreSessionIfAvailable() {
        if (sessionLoaded) return
        sessionLoaded = true
        val saved = runCatching { preferences.loadSession() }.getOrNull() ?: return
        if (saved.rawPgn.isNotBlank()) {
            val result = withContext(Dispatchers.Default) {
                PgnParser.parse(saved.rawPgn)
            }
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
                    branchOffset = branch?.moves?.size ?: 0
                )
                return
            }
        }

        // Restore free exploration on starting board even without an imported game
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
                    branchOffset = branch.moves.size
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
                    fullSourcePgn = rawText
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
                        warnings = firstGame.warnings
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

    fun importPgnFromUri(context: Context, uri: Uri) {
        _uiState.update { it.copy(isImporting = true, importErrors = emptyList()) }
        viewModelScope.launch {
            val textResult = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openInputStream(uri)?.use { stream ->
                        stream.bufferedReader(Charsets.UTF_8).readText()
                    } ?: throw IllegalStateException("Empty file stream")
                }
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

    fun selectGame(index: Int) {
        val state = _uiState.value
        val game = state.games.getOrNull(index) ?: return
        applyLoadedGameState(
            games = state.games,
            selectedIndex = index,
            targetPly = 0,
            branch = null,
            isExploring = false,
            branchOffset = 0,
            warnings = game.warnings
        )
        _uiState.update { it.copy(showMultiGameSheet = false) }
        persistSession()
    }

    fun onSquareTapped(square: Square) {
        val state = _uiState.value
        if (state.pendingPromotion != null) return

        val selected = state.selectedSquare
        val piece = state.currentPosition.pieceAt(square)

        // If a piece is already selected and tapped square is a legal destination -> move!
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

            // Re-tapping same square deselects
            if (selected == square) {
                clearSelection()
                return
            }
        }

        // Selecting a piece of the active color shows legal destinations
        if (piece != null && piece.color == state.currentPosition.sideToMove) {
            val movesFrom = ChessRules.legalMovesFrom(state.currentPosition, square)
            val targets = LinkedHashMap<Square, com.example.chesslab.chess.model.Move>()
            for (m in movesFrom) {
                // Keep first promotion choice in map as marker; dialog asks for exact piece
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
            // If user tapped an opponent piece / empty square while another piece was selected, give subtle illegal feedback
            if (selected != null) {
                _uiState.update {
                    it.copy(
                        selectedSquare = null,
                        legalTargetsForSelected = emptyMap(),
                        illegalMoveFeedbackTick = it.illegalMoveFeedbackTick + 1
                    )
                }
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
            return
        }

        // If on mainline and the played move matches the exact next original game move, just advance along mainline!
        if (!state.isExploring) {
            val nextMainlineMove = state.game.moveAtPly(state.currentPly + 1)
            if (nextMainlineMove != null && nextMainlineMove.move == move) {
                goToMainlinePly(state.currentPly + 1)
                return
            }
        }

        // If inside an exploration branch and playing the exact next move in the branch, advance along it!
        val existingBranch = state.explorationBranch
        if (state.isExploring && existingBranch != null) {
            val nextBranchMove = existingBranch.moves.getOrNull(state.branchOffset)
            if (nextBranchMove != null && nextBranchMove.move == move) {
                goToBranchOffset(state.branchOffset + 1)
                return
            }
        }

        // Otherwise create or extend the separate exploration branch without mutating the original game!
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

        _uiState.update {
            it.copy(
                isExploring = true,
                explorationBranch = updatedBranch,
                branchOffset = updatedBranch.moves.size,
                currentPosition = applied.position,
                currentStatus = applied.status,
                lastMove = applied.move,
                selectedSquare = null,
                legalTargetsForSelected = emptyMap()
            )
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
                // Stepping back from the first branch move returns smoothly to the mainline fork position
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

    fun goToMainlinePly(ply: Int, keepBranch: Boolean = true) {
        val state = _uiState.value
        val clamped = ply.coerceIn(0, state.game.moves.size)
        val pos = state.game.positionAtPly(clamped)
        val repCounts = buildRepetitionCounts(state.game.initialPosition, state.game.moves.take(clamped))
        val status = ChessRules.evaluateStatus(pos, repCounts)
        val lastMove = state.game.moveAtPly(clamped)?.move
        _uiState.update {
            it.copy(
                currentPly = clamped,
                isExploring = false,
                explorationBranch = if (keepBranch) it.explorationBranch else null,
                branchOffset = 0,
                currentPosition = pos,
                currentStatus = status,
                lastMove = lastMove,
                selectedSquare = null,
                legalTargetsForSelected = emptyMap()
            )
        }
        persistSession()
    }

    fun goToBranchOffset(offset: Int) {
        val state = _uiState.value
        val branch = state.explorationBranch ?: return
        val clamped = offset.coerceIn(0, branch.moves.size)
        if (clamped == 0) {
            goToMainlinePly(branch.branchFromPly, keepBranch = true)
            return
        }
        val move = branch.moves[clamped - 1]
        val repCounts = buildRepetitionCounts(
            state.game.initialPosition,
            state.game.moves.take(branch.branchFromPly) + branch.moves.take(clamped)
        )
        val status = ChessRules.evaluateStatus(move.resultingPosition, repCounts)
        _uiState.update {
            it.copy(
                isExploring = true,
                branchOffset = clamped,
                currentPosition = move.resultingPosition,
                currentStatus = status,
                lastMove = move.move,
                selectedSquare = null,
                legalTargetsForSelected = emptyMap()
            )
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
        val destPly = state.explorationBranch?.branchFromPly ?: state.currentPly
        goToMainlinePly(destPly, keepBranch = false)
        showMessage("Exploration branch cleared")
    }

    fun resetBoard() {
        val state = _uiState.value
        goToMainlinePly(0, keepBranch = false)
    }

    fun clearGame() {
        fullSourcePgn = ""
        _uiState.update {
            ChessLabUiState(settings = it.settings)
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
            _uiState.update {
                it.copy(
                    explorationBranch = updated,
                    branchOffset = offset,
                    currentPosition = move.resultingPosition,
                    currentStatus = status,
                    lastMove = move.move,
                    selectedSquare = null,
                    legalTargetsForSelected = emptyMap()
                )
            }
            persistSession()
        }
    }

    fun flipBoard() {
        _uiState.update { it.copy(settings = it.settings.copy(boardFlipped = !it.settings.boardFlipped)) }
        viewModelScope.launch {
            preferences.updateSettings { it.copy(boardFlipped = _uiState.value.settings.boardFlipped) }
        }
    }

    fun toggleDarkTheme() {
        _uiState.update { it.copy(settings = it.settings.copy(darkTheme = !it.settings.darkTheme)) }
        viewModelScope.launch {
            preferences.updateSettings { it.copy(darkTheme = _uiState.value.settings.darkTheme) }
        }
    }

    fun setBoardPalette(palette: BoardPaletteId) {
        _uiState.update { it.copy(settings = it.settings.copy(boardPalette = palette)) }
        viewModelScope.launch {
            preferences.updateSettings { it.copy(boardPalette = palette) }
        }
    }

    fun toggleCoordinates() {
        _uiState.update { it.copy(settings = it.settings.copy(showCoordinates = !it.settings.showCoordinates)) }
        viewModelScope.launch {
            preferences.updateSettings { it.copy(showCoordinates = _uiState.value.settings.showCoordinates) }
        }
    }

    fun toggleLegalMoves() {
        _uiState.update { it.copy(settings = it.settings.copy(showLegalMoves = !it.settings.showLegalMoves)) }
        viewModelScope.launch {
            preferences.updateSettings { it.copy(showLegalMoves = _uiState.value.settings.showLegalMoves) }
        }
    }

    fun toggleGameInfo() {
        _uiState.update { it.copy(settings = it.settings.copy(showGameInfo = !it.settings.showGameInfo)) }
        viewModelScope.launch {
            preferences.updateSettings { it.copy(showGameInfo = _uiState.value.settings.showGameInfo) }
        }
    }

    fun buildOriginalPgnExport(): String {
        val state = _uiState.value
        return PgnExporter.exportOriginal(state.game)
    }

    fun buildVariationPgnExport(): String? {
        val state = _uiState.value
        val branch = state.explorationBranch ?: return null
        if (branch.moves.isEmpty()) return null
        return PgnExporter.exportVariation(state.game, branch)
    }

    fun savePgnToUri(context: Context, uri: Uri, content: String) {
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openOutputStream(uri)?.use { out ->
                        out.write(content.toByteArray(Charsets.UTF_8))
                        out.flush()
                    } ?: throw IllegalStateException("Could not open output file")
                }
            }
            if (result.isSuccess) {
                showMessage("PGN saved successfully")
            } else {
                showMessage("Could not save PGN file: ${result.exceptionOrNull()?.message ?: "Error"}")
            }
        }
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
        warnings: List<com.example.chesslab.chess.model.PgnWarning> = emptyList()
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

        _uiState.update {
            it.copy(
                games = games,
                selectedGameIndex = selectedIndex,
                game = game,
                currentPly = targetPly,
                isExploring = effectiveExploring,
                explorationBranch = branch,
                branchOffset = branchOffset,
                currentPosition = pos,
                currentStatus = status,
                lastMove = lastMove,
                selectedSquare = null,
                legalTargetsForSelected = emptyMap(),
                pendingPromotion = null,
                warnings = warnings,
                isImporting = false,
                showImportSheet = if (closeImport) false else it.showImportSheet,
                showMultiGameSheet = if (showMultiPicker) true else it.showMultiGameSheet
            )
        }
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
        val initKey = initialPosition.repetitionKey()
        counts[initKey] = 1
        for (m in moves) {
            val k = m.resultingPosition.repetitionKey()
            counts[k] = (counts[k] ?: 0) + 1
        }
        return counts
    }
}
