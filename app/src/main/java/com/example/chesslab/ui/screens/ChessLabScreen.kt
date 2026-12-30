package com.example.chesslab.ui.screens

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.core.content.ContextCompat
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.chesslab.chess.analysis.cache.MainlineAnalysisState
import com.example.chesslab.ui.components.ChessBoard
import com.example.chesslab.ui.components.EndGameOverlay
import com.example.chesslab.ui.components.EngineLinesPanel
import com.example.chesslab.ui.components.EvaluationBar
import com.example.chesslab.ui.components.GameInfoCard
import com.example.chesslab.ui.components.ImportAnalysisDialog
import com.example.chesslab.ui.components.MoveHistoryPanel
import com.example.chesslab.ui.components.MultiGamePickerSheet
import com.example.chesslab.ui.components.NavigationControlsBar
import com.example.chesslab.ui.components.PromotionDialog
import com.example.chesslab.ui.components.SettingsSheet
import com.example.chesslab.ui.components.TurnStatusBar
import com.example.chesslab.ui.components.UsernamePromptDialog
import com.example.chesslab.ui.state.AppDestination
import com.example.chesslab.ui.state.ChessLabUiState
import com.example.chesslab.ui.state.ChessLabViewModel
import com.example.chesslab.ui.state.ImportFlowState
import com.example.ui.theme.LocalChessLabExtras

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChessLabScreen(
    viewModel: ChessLabViewModel
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }
    val lifecycleOwner = LocalLifecycleOwner.current

    var pendingExportContent by remember { mutableStateOf<String?>(null) }
    var notificationPermissionRequested by remember { mutableStateOf(false) }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { /* If denied, notifications gracefully stay muted */ }

    LaunchedEffect(state.isAnalyzingGame) {
        if (state.isAnalyzingGame &&
            !notificationPermissionRequested &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermissionRequested = true
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    // Pause and suppress audio whenever app goes to background
    DisposableEffect(lifecycleOwner, viewModel) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_STOP, Lifecycle.Event.ON_PAUSE -> viewModel.setAppInBackground(true)
                Lifecycle.Event.ON_START, Lifecycle.Event.ON_RESUME -> viewModel.setAppInBackground(false)
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            viewModel.setAppInBackground(true)
        }
    }

    // Zero-permission native Android SAF document picker for .pgn and .txt files
    val openPgnLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            viewModel.importPgnFromUri(uri, startDialogAnalysis = true)
        }
    }

    // Zero-permission native Android SAF save dialog for exporting .pgn files
    val exportPgnLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/x-chess-pgn")
    ) { uri ->
        val content = pendingExportContent
        pendingExportContent = null
        if (uri != null && content != null) {
            viewModel.savePgnToUri(uri, content)
        }
    }

    LaunchedEffect(state.snackbarMessage) {
        val msg = state.snackbarMessage
        if (msg != null) {
            snackbarHostState.showSnackbar(msg)
            viewModel.clearSnackbar()
        }
    }

    when (state.currentDestination) {
        AppDestination.HOME -> {
            HomeGamesScreen(
                savedGames = state.savedGames,
                snackbarHostState = snackbarHostState,
                onImportGameClick = viewModel::openImportDialog,
                onOpenSavedGame = viewModel::openSavedGame,
                onDeleteSavedGame = viewModel::deleteSavedGame,
                onOpenSettings = viewModel::openSettingsSheet,
                playerUsername = state.settings.playerUsername,
                onEditUsernameClick = viewModel::openUsernameDialog,
                activeAnalysisGameId = state.currentSavedGameId,
                activeAnalysisProgress = state.analysisProgress,
                isAnalyzingGame = state.isAnalyzingGame,
                selectedTab = state.activeHomeTab,
                onSelectTab = viewModel::selectHomeTab,
                chessComState = state.chessComState,
                onSubmitChessComUsername = viewModel::submitChessComUsername,
                onRefreshChessCom = { viewModel.refreshChessComGames() },
                onSelectChessComMonth = viewModel::selectChessComMonth,
                onLoadOlderChessComMonth = viewModel::loadOlderChessComMonth,
                onRetryChessCom = viewModel::retryChessComError,
                onOpenChessComGame = viewModel::openChessComGame,
                onSaveChessComGame = viewModel::saveChessComGameToLibrary
            )
        }

        AppDestination.GAME_SUMMARY -> {
            GameReviewSummaryScreen(
                summary = state.reviewSummary,
                snackbarHostState = snackbarHostState,
                onBack = viewModel::openHome,
                onStartReview = { viewModel.startBoardReview(targetPly = 0) },
                onJumpToPly = { ply -> viewModel.startBoardReview(targetPly = ply) },
                onOpenSettings = viewModel::openSettingsSheet,
                analyzedDepth = state.analyzedDepth,
                currentEngineDepth = if (state.stockfishConfig.moveTimeMs == null) state.stockfishConfig.clampedDepth else null,
                isAnalyzingGame = state.isAnalyzingGame,
                analysisProgress = state.analysisProgress,
                onRestartAnalysis = { viewModel.restartGameAnalysis(openPopup = true) },
                needsOutcomePrompt = state.currentNeedsManualOutcomePrompt,
                resultToken = state.game.resultToken.ifBlank { "*" },
                onSelectManualOutcome = viewModel::setCurrentGameManualOutcome
            )
        }

        AppDestination.BOARD_REVIEW -> {
            BackHandler(onBack = viewModel::openGameSummary)
            Scaffold(
                containerColor = MaterialTheme.colorScheme.background,
                contentWindowInsets = WindowInsets.safeDrawing,
                snackbarHost = { SnackbarHost(snackbarHostState) },
                topBar = {
                    TopAppBar(
                        colors = TopAppBarDefaults.topAppBarColors(
                            containerColor = MaterialTheme.colorScheme.background,
                            titleContentColor = MaterialTheme.colorScheme.onBackground
                        ),
                        navigationIcon = {
                            IconButton(
                                onClick = viewModel::openGameSummary,
                                modifier = Modifier.testTag("board_back_button")
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                                    contentDescription = "Back to game summary"
                                )
                            }
                        },
                        title = {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(10.dp)
                                        .background(
                                            color = MaterialTheme.colorScheme.primary,
                                            shape = RoundedCornerShape(3.dp)
                                        )
                                )
                                Text(
                                    text = stringResource(R.string.app_name),
                                    style = MaterialTheme.typography.titleLarge,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        },
                        actions = {
                            RedoAnalysisIconButton(
                                analysisState = state.mainlineAnalysisState,
                                isAnalyzing = state.isAnalyzingGame,
                                lastAnalysisFailed = state.lastAnalysisFailed,
                                hasMoves = state.game.moves.isNotEmpty(),
                                onRedo = { viewModel.restartGameAnalysis(openPopup = false) },
                                onStop = viewModel::stopGameAnalysis
                            )

                            IconButton(
                                onClick = viewModel::openSettingsSheet,
                                modifier = Modifier.testTag("top_settings_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Settings,
                                    contentDescription = stringResource(R.string.action_settings),
                                    tint = MaterialTheme.colorScheme.onBackground
                                )
                            }
                        }
                    )
                }
            ) { innerPadding ->
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                ) {
                    BoxWithConstraints(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 12.dp)
                    ) {
                        val isWideLayout = maxWidth >= 680.dp

                        if (isWideLayout) {
                            WideAnalysisLayout(
                                state = state,
                                viewModel = viewModel
                            )
                        } else {
                            CompactPhoneLayout(
                                state = state,
                                viewModel = viewModel
                            )
                        }
                    }

                    EndGameOverlay(
                        visible = state.showEndGameOverlay,
                        termination = state.currentTermination,
                        whiteName = state.game.headers.white,
                        blackName = state.game.headers.black,
                        perspective = state.settings.userPerspective,
                        reducedMotion = state.settings.reducedMotion,
                        resolvedOutcome = state.currentGameOutcome,
                        needsOutcomePrompt = state.currentNeedsManualOutcomePrompt,
                        onSelectManualOutcome = viewModel::setCurrentGameManualOutcome,
                        onReviewGame = viewModel::dismissEndGameOverlay,
                        onRestartExploration = viewModel::restartFromEndGameOverlay,
                        onReturnToHistory = viewModel::dismissEndGameOverlay
                    )
                }
            }
        }
    }

    // Pawn promotion dialog
    state.pendingPromotion?.let { pending ->
        PromotionDialog(
            color = pending.color,
            onSelectPiece = viewModel::confirmPromotion,
            onDismiss = viewModel::cancelPromotion
        )
    }

    // Two-step Import Game -> Loading Stockfish Analysis popup dialog
    ImportAnalysisDialog(
        flowState = state.importFlowState,
        draftText = state.importDraftText,
        errors = state.importErrors,
        isValidating = state.isImporting,
        onDraftChange = viewModel::updateImportDraft,
        onOpenFileClick = {
            openPgnLauncher.launch(
                arrayOf("text/plain", "application/x-chess-pgn", "application/octet-stream", "*/*")
            )
        },
        onStartAnalysis = { viewModel.startImportAndAnalyze(state.importDraftText) },
        onCancelAnalysis = viewModel::cancelImportAnalysis,
        onProceedWithoutEngine = viewModel::proceedToSummaryAfterAnalysisError,
        onDismiss = viewModel::closeImportDialog
    )

    // Multi-game picker sheet
    if (state.showMultiGameSheet) {
        MultiGamePickerSheet(
            games = state.games,
            selectedIndex = state.selectedGameIndex,
            onSelectGame = viewModel::selectGame,
            onDismiss = viewModel::closeMultiGameSheet
        )
    }

    // Settings & export sheet
    if (state.showSettingsSheet) {
        SettingsSheet(
            settings = state.settings,
            hasExplorationBranch = state.hasExplorationBranch,
            hasImportedGame = state.hasImportedGame,
            onToggleDarkTheme = viewModel::toggleDarkTheme,
            onSelectPalette = viewModel::setBoardPalette,
            onToggleCoordinates = viewModel::toggleCoordinates,
            onToggleLegalMoves = viewModel::toggleLegalMoves,
            onToggleGameInfo = viewModel::toggleGameInfo,
            onToggleEvaluationBar = viewModel::toggleEvaluationBar,
            onToggleBestMoveArrows = viewModel::toggleBestMoveArrows,
            onToggleReducedMotion = viewModel::toggleReducedMotion,
            onSelectPerspective = viewModel::setUserPerspective,
            onToggleSoundMaster = viewModel::toggleSoundMaster,
            onToggleSoundMove = viewModel::toggleSoundMove,
            onToggleSoundCapture = viewModel::toggleSoundCapture,
            onToggleSoundCheckMate = viewModel::toggleSoundCheckMate,
            onToggleSoundGameEnd = viewModel::toggleSoundGameEnd,
            onToggleSoundNavigation = viewModel::toggleSoundNavigation,
            onSoundVolumeChange = viewModel::setSoundVolume,
            onPreviewSound = viewModel::previewSound,
            onCopyPgn = {
                val pgn = if (state.isExploring && state.hasExplorationBranch) {
                    viewModel.buildVariationPgnExport() ?: viewModel.buildOriginalPgnExport()
                } else {
                    viewModel.buildOriginalPgnExport()
                }
                copyToClipboard(context, pgn)
                viewModel.closeSettingsSheet()
                viewModel.showMessage(
                    if (state.isExploring && state.hasExplorationBranch) {
                        context.getString(R.string.msg_variation_copied)
                    } else {
                        context.getString(R.string.msg_pgn_copied)
                    }
                )
            },
            onExportOriginal = {
                val pgn = viewModel.buildOriginalPgnExport()
                val fileName = buildExportFileName(state.game.headers.white, state.game.headers.black, false)
                pendingExportContent = pgn
                viewModel.closeSettingsSheet()
                exportPgnLauncher.launch(fileName)
            },
            onExportVariation = {
                val pgn = viewModel.buildVariationPgnExport()
                if (pgn == null) {
                    viewModel.showMessage(context.getString(R.string.msg_no_variation))
                } else {
                    val fileName = buildExportFileName(state.game.headers.white, state.game.headers.black, true)
                    pendingExportContent = pgn
                    viewModel.closeSettingsSheet()
                    exportPgnLauncher.launch(fileName)
                }
            },
            onResetBoard = {
                viewModel.resetBoard()
                viewModel.closeSettingsSheet()
            },
            onClearGame = {
                viewModel.clearGame()
                viewModel.closeSettingsSheet()
            },
            stockfishState = state.stockfishState,
            stockfishConfig = state.stockfishConfig,
            stockfishDeviceAbi = state.stockfishDeviceAbi,
            stockfishAutoAnalyze = state.stockfishAutoAnalyze,
            onPrepareStockfish = viewModel::ensureEngineReady,
            onToggleStockfishAutoAnalyze = viewModel::toggleStockfishAutoAnalyze,
            onStockfishSkillChange = viewModel::setStockfishSkillLevel,
            onStockfishDepthChange = viewModel::setStockfishDepth,
            onStockfishMoveTimeChange = viewModel::setStockfishMoveTimeMs,
            onAnalyzeCurrentMove = {
                viewModel.analyzeLastMove()
                viewModel.closeSettingsSheet()
            },
            hasGameMoves = state.game.moves.isNotEmpty(),
            isAnalyzingGame = state.isAnalyzingGame,
            analysisProgress = state.analysisProgress,
            mainlineAnalysisState = state.mainlineAnalysisState,
            analysisCacheStats = state.analysisCacheStats,
            whiteAccuracy = state.whiteAccuracy,
            blackAccuracy = state.blackAccuracy,
            onAnalyzeGame = {
                viewModel.analyzeGame()
                viewModel.closeSettingsSheet()
            },
            onStopGameAnalysis = viewModel::stopGameAnalysis,
            onClearAnalysisCache = viewModel::clearAnalysisCache,
            onEditUsername = {
                viewModel.closeSettingsSheet()
                viewModel.openUsernameDialog()
            },
            onDismiss = viewModel::closeSettingsSheet
        )
    }

    // Username entry popup (Chess.com / Lichess exact username)
    if (state.shouldShowUsernameDialog) {
        UsernamePromptDialog(
            initialUsername = state.settings.playerUsername,
            onSave = viewModel::savePlayerUsername,
            onSkip = viewModel::dismissUsernameDialog
        )
    }
}

@Composable
private fun CompactPhoneLayout(
    state: ChessLabUiState,
    viewModel: ChessLabViewModel
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(bottom = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (state.hasImportedGame) {
            GameInfoCard(
                game = state.game,
                gameCount = state.games.size,
                selectedGameIndex = state.selectedGameIndex,
                expanded = state.settings.showGameInfo,
                onToggleExpanded = viewModel::toggleGameInfo,
                onSwitchGameClick = viewModel::openMultiGameSheet,
                whiteAccuracy = state.whiteAccuracy,
                blackAccuracy = state.blackAccuracy,
                detectedOpening = state.detectedOpening,
                modifier = Modifier.widthIn(max = 560.dp)
            )
        }

        AnimatedVisibility(visible = state.warnings.isNotEmpty()) {
            WarningStrip(
                message = state.warnings.firstOrNull()?.message.orEmpty(),
                modifier = Modifier.widthIn(max = 560.dp)
            )
        }

        TurnStatusBar(
            sideToMove = state.currentPosition.sideToMove,
            fullMoveNumber = state.displayedMoveNumber,
            status = state.currentStatus,
            isExploring = state.isExploring,
            hasTermination = state.currentTermination != null,
            classification = state.lastMoveClassification,
            evaluationScore = state.lastEvaluationScore,
            moveFeedback = state.currentMoveFeedback,
            showMoveFeedback = state.lastAppliedMove != null,
            whiteName = state.game.headers.white,
            blackName = state.game.headers.black,
            showMoveMeta = false,
            onShowResultClick = viewModel::reopenEndGameOverlay,
            modifier = Modifier.widthIn(max = 560.dp)
        )

        BoardWithEvalBar(
            state = state,
            viewModel = viewModel,
            maxBoardWidth = 560.dp,
            constrainToHeight = false,
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 560.dp)
        )

        NavigationControlsBar(
            canGoBack = state.canGoBack,
            canGoForward = state.canGoForward,
            onFirst = viewModel::goToFirstMove,
            onPrevious = viewModel::goToPreviousMove,
            onNext = viewModel::goToNextMove,
            onLast = viewModel::goToLastMove,
            onFlip = viewModel::flipBoard,
            modifier = Modifier.widthIn(max = 560.dp)
        )

        MoveHistoryPanel(
            mainlineMoves = state.game.moves,
            currentPly = state.currentPly,
            explorationBranch = state.explorationBranch,
            isExploring = state.isExploring,
            branchOffset = state.branchOffset,
            onSelectMainlinePly = { ply -> viewModel.goToMainlinePly(ply, keepBranch = true) },
            onSelectBranchOffset = viewModel::goToBranchOffset,
            onReturnToMainline = { viewModel.returnToMainline() },
            onUndoExploration = viewModel::undoLastExplorationMove,
            onResetBranch = viewModel::resetExplorationBranch,
            compactHorizontal = true,
            moveClassifications = state.moveClassifications,
            variationFeedbacks = state.variationFeedbacks,
            detectedOpening = state.detectedOpening,
            modifier = Modifier.widthIn(max = 560.dp)
        )

        EngineLinesPanel(
            position = state.currentPosition,
            principalVariations = state.currentPrincipalVariations,
            modifier = Modifier.widthIn(max = 560.dp)
        )
    }
}

@Composable
private fun WideAnalysisLayout(
    state: ChessLabUiState,
    viewModel: ChessLabViewModel
) {
    Row(
        modifier = Modifier
            .fillMaxSize()
            .padding(bottom = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.Top
    ) {
        // Left: Dominant square chessboard + vertical evaluation bar
        BoardWithEvalBar(
            state = state,
            viewModel = viewModel,
            maxBoardWidth = 620.dp,
            constrainToHeight = true,
            modifier = Modifier
                .weight(1.15f)
                .fillMaxHeight()
        )

        // Right: Game info, status, vertical move history, and navigation controls
        Column(
            modifier = Modifier
                .weight(0.95f)
                .fillMaxHeight(),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (state.hasImportedGame) {
                GameInfoCard(
                    game = state.game,
                    gameCount = state.games.size,
                    selectedGameIndex = state.selectedGameIndex,
                    expanded = state.settings.showGameInfo,
                    onToggleExpanded = viewModel::toggleGameInfo,
                    onSwitchGameClick = viewModel::openMultiGameSheet,
                    whiteAccuracy = state.whiteAccuracy,
                    blackAccuracy = state.blackAccuracy,
                    detectedOpening = state.detectedOpening
                )
            }

            AnimatedVisibility(visible = state.warnings.isNotEmpty()) {
                WarningStrip(message = state.warnings.firstOrNull()?.message.orEmpty())
            }

            TurnStatusBar(
                sideToMove = state.currentPosition.sideToMove,
                fullMoveNumber = state.displayedMoveNumber,
                status = state.currentStatus,
                isExploring = state.isExploring,
                hasTermination = state.currentTermination != null,
                classification = state.lastMoveClassification,
                evaluationScore = state.lastEvaluationScore,
                moveFeedback = state.currentMoveFeedback,
                showMoveFeedback = state.lastAppliedMove != null,
                whiteName = state.game.headers.white,
                blackName = state.game.headers.black,
                showMoveMeta = false,
                onShowResultClick = viewModel::reopenEndGameOverlay
            )

            MoveHistoryPanel(
                mainlineMoves = state.game.moves,
                currentPly = state.currentPly,
                explorationBranch = state.explorationBranch,
                isExploring = state.isExploring,
                branchOffset = state.branchOffset,
                onSelectMainlinePly = { ply -> viewModel.goToMainlinePly(ply, keepBranch = true) },
                onSelectBranchOffset = viewModel::goToBranchOffset,
                onReturnToMainline = { viewModel.returnToMainline() },
                onUndoExploration = viewModel::undoLastExplorationMove,
                onResetBranch = viewModel::resetExplorationBranch,
                compactHorizontal = false,
                moveClassifications = state.moveClassifications,
                variationFeedbacks = state.variationFeedbacks,
                detectedOpening = state.detectedOpening,
                modifier = Modifier.weight(1f)
            )

            EngineLinesPanel(
                position = state.currentPosition,
                principalVariations = state.currentPrincipalVariations
            )

            NavigationControlsBar(
                canGoBack = state.canGoBack,
                canGoForward = state.canGoForward,
                onFirst = viewModel::goToFirstMove,
                onPrevious = viewModel::goToPreviousMove,
                onNext = viewModel::goToNextMove,
                onLast = viewModel::goToLastMove,
                onFlip = viewModel::flipBoard
            )
        }
    }
}

@Composable
private fun BoardWithEvalBar(
    state: ChessLabUiState,
    viewModel: ChessLabViewModel,
    maxBoardWidth: Dp,
    constrainToHeight: Boolean,
    modifier: Modifier = Modifier
) {
    val showEvalBar = state.settings.showEvaluationBar
    val latestStateRef = rememberUpdatedState(state)
    val bestMoveArrowState = remember {
        derivedStateOf { latestStateRef.value.currentBestMoveArrow }
    }
    val evalState = remember(
        state.currentStatus,
        state.isExploring,
        state.currentPly,
        state.currentPosition,
        state.moveEvaluationScores,
        state.fenEvaluationScores,
        state.lastEvaluationScore
    ) {
        state.evalState
    }
    val barBorderColor = LocalChessLabExtras.current.boardColors.borderColor

    BoxWithConstraints(
        modifier = modifier,
        contentAlignment = Alignment.TopCenter
    ) {
        val barWidth = 30.dp
        val gap = 8.dp
        val clampedW = minOf(maxWidth, maxBoardWidth)
        val availForBoardW = if (showEvalBar) {
            (clampedW - barWidth - gap).coerceAtLeast(120.dp)
        } else {
            clampedW.coerceAtLeast(120.dp)
        }
        val boardSizeDp = if (constrainToHeight && maxHeight != Dp.Infinity) {
            minOf(availForBoardW, maxHeight).coerceAtLeast(120.dp)
        } else {
            availForBoardW
        }

        Row(
            horizontalArrangement = Arrangement.spacedBy(gap),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (showEvalBar) {
                EvaluationBar(
                    evalState = evalState,
                    flipped = state.settings.boardFlipped,
                    reducedMotion = state.settings.reducedMotion,
                    borderColor = barBorderColor,
                    modifier = Modifier
                        .width(barWidth)
                        .height(boardSizeDp)
                )
            }

            ChessBoard(
                position = state.currentPosition,
                status = state.currentStatus,
                lastMove = state.lastMove,
                moveAnimKey = state.moveAnimKey,
                selectedSquare = state.selectedSquare,
                legalTargets = state.legalTargetsForSelected,
                flipped = state.settings.boardFlipped,
                showCoordinates = state.settings.showCoordinates,
                showLegalMoves = state.settings.showLegalMoves,
                isExploring = state.isExploring,
                reducedMotion = state.settings.reducedMotion,
                illegalMoveTick = state.illegalMoveFeedbackTick,
                onSquareTapped = viewModel::onSquareTapped,
                onPieceDragged = viewModel::onPieceDragged,
                lastMoveClassification = state.lastMoveClassification,
                bestMoveArrowState = bestMoveArrowState,
                modifier = Modifier.size(boardSizeDp)
            )
        }
    }
}

@Composable
private fun RedoAnalysisIconButton(
    analysisState: MainlineAnalysisState,
    isAnalyzing: Boolean,
    lastAnalysisFailed: Boolean,
    hasMoves: Boolean,
    onRedo: () -> Unit,
    onStop: () -> Unit,
    modifier: Modifier = Modifier
) {
    val isRunning = isAnalyzing || analysisState is MainlineAnalysisState.Running
    val isSuccess = !isRunning && !lastAnalysisFailed && analysisState is MainlineAnalysisState.Completed
    val isFailure = !isRunning && (lastAnalysisFailed || analysisState is MainlineAnalysisState.Cancelled)

    val containerColor = when {
        isSuccess -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.85f)
        isFailure -> MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.85f)
        else -> MaterialTheme.colorScheme.surfaceContainerHigh
    }
    val borderColor = when {
        isSuccess -> MaterialTheme.colorScheme.primary.copy(alpha = 0.6f)
        isFailure -> MaterialTheme.colorScheme.error.copy(alpha = 0.65f)
        else -> LocalChessLabExtras.current.hairlineBorder
    }
    val iconTint = when {
        isSuccess -> MaterialTheme.colorScheme.primary
        isFailure -> MaterialTheme.colorScheme.error
        isRunning -> MaterialTheme.colorScheme.primary
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val contentDescription = when {
        isRunning -> stringResource(R.string.action_stop_analysis)
        isSuccess -> stringResource(R.string.action_redo_analysis_success)
        isFailure -> stringResource(R.string.action_redo_analysis_failed)
        else -> stringResource(R.string.action_redo_analysis)
    }

    IconButton(
        onClick = { if (isRunning) onStop() else onRedo() },
        enabled = isRunning || hasMoves,
        modifier = modifier.testTag("redo_analysis_button")
    ) {
        Surface(
            shape = CircleShape,
            color = containerColor,
            border = BorderStroke(1.dp, borderColor),
            modifier = Modifier.size(34.dp)
        ) {
            Box(contentAlignment = Alignment.Center) {
                if (isRunning) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = iconTint
                    )
                } else {
                    Icon(
                        imageVector = Icons.Outlined.Refresh,
                        contentDescription = contentDescription,
                        tint = iconTint,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun WarningStrip(
    message: String,
    modifier: Modifier = Modifier
) {
    val extras = LocalChessLabExtras.current
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .testTag("pgn_warning_banner"),
        shape = RoundedCornerShape(10.dp),
        color = extras.branchContainer.copy(alpha = 0.65f),
        border = BorderStroke(1.dp, extras.branchAccent.copy(alpha = 0.45f))
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = Icons.Outlined.Info,
                contentDescription = null,
                tint = extras.branchAccent,
                modifier = Modifier.size(16.dp)
            )
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface
            )
        }
    }
}

private fun copyToClipboard(context: Context, text: String) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    clipboard.setPrimaryClip(ClipData.newPlainText("ChessLab PGN", text))
}

private fun buildExportFileName(white: String, black: String, isVariation: Boolean): String {
    val cleanW = white.replace(Regex("[^A-Za-z0-9_-]"), "_").take(16).ifBlank { "White" }
    val cleanB = black.replace(Regex("[^A-Za-z0-9_-]"), "_").take(16).ifBlank { "Black" }
    val suffix = if (isVariation) "_variation" else ""
    return "${cleanW}_vs_${cleanB}${suffix}.pgn"
}
