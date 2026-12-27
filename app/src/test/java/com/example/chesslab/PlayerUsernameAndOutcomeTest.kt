package com.example.chesslab

import android.app.Application
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.remember
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.core.app.ApplicationProvider
import com.example.chesslab.chess.model.GameStatus
import com.example.chesslab.chess.model.GameTermination
import com.example.chesslab.chess.model.PgnHeaders
import com.example.chesslab.chess.model.PgnImportResult
import com.example.chesslab.chess.model.PieceColor
import com.example.chesslab.chess.model.TerminationResolver
import com.example.chesslab.chess.model.UserPerspective
import com.example.chesslab.chess.pgn.PgnParser
import com.example.chesslab.chess.analysis.GameReviewSummaryBuilder
import com.example.chesslab.data.AppPreferences
import com.example.chesslab.data.GameOutcome
import com.example.chesslab.data.GameOutcomeResolver
import com.example.chesslab.data.ResolvedWinner
import com.example.chesslab.data.SavedGameRecord
import com.example.chesslab.data.SavedGamesStore
import com.example.chesslab.data.UserSettings
import com.example.chesslab.ui.components.EndGameOverlay
import com.example.chesslab.ui.components.UsernamePromptDialog
import com.example.chesslab.ui.screens.GameReviewSummaryScreen
import com.example.chesslab.ui.screens.HomeGamesScreen
import com.example.chesslab.ui.state.ChessLabViewModel
import com.example.ui.theme.ChessLabTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class PlayerUsernameAndOutcomeTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun exactUsernameDetection_matchesExactCaseAndTrimOnly() {
        assertEquals(
            PieceColor.WHITE,
            GameOutcomeResolver.detectUserSide("Hikaru", "Opponent", "Hikaru")
        )
        assertEquals(
            PieceColor.BLACK,
            GameOutcomeResolver.detectUserSide("Opponent", "Hikaru", " Hikaru ")
        )
        assertNull(GameOutcomeResolver.detectUserSide("Opponent", "hikaru", "Hikaru"))
        assertNull(GameOutcomeResolver.detectUserSide("Opponent", "Other", "Hikaru"))
        assertNull(GameOutcomeResolver.detectUserSide("Hikaru", "Opponent", ""))
    }

    @Test
    fun seriesScores_resolveFromJustPreviousCachedGameBetweenSamePlayers() {
        val game1 = SavedGameRecord(
            id = "g1",
            rawPgn = "",
            white = "Alice",
            black = "Bob",
            result = "1-0",
            date = "2026.01.01",
            savedAtMs = 100L
        )
        val game2WhiteAgain = SavedGameRecord(
            id = "g2",
            rawPgn = "",
            white = "Alice",
            black = "Bob",
            result = "2-0",
            date = "2026.01.02",
            savedAtMs = 200L
        )
        val game2BlackTied = SavedGameRecord(
            id = "g2b",
            rawPgn = "",
            white = "Alice",
            black = "Bob",
            result = "1-1",
            date = "2026.01.02",
            savedAtMs = 250L
        )
        val game3BlackPoint = SavedGameRecord(
            id = "g3",
            rawPgn = "",
            white = "Alice",
            black = "Bob",
            result = "2-1",
            date = "2026.01.03",
            savedAtMs = 300L
        )
        val history = listOf(game1, game2WhiteAgain, game3BlackPoint)

        // 1-0 -> 2-0 means White won again
        assertEquals(
            ResolvedWinner.WHITE,
            GameOutcomeResolver.resolveWinner(game2WhiteAgain, history)
        )
        assertEquals(
            GameOutcome.WON,
            GameOutcomeResolver.resolveOutcome(game2WhiteAgain, history, "Alice")
        )
        assertEquals(
            GameOutcome.LOST,
            GameOutcomeResolver.resolveOutcome(game2WhiteAgain, history, "Bob")
        )

        // 1-0 -> 1-1 means Black won
        assertEquals(
            ResolvedWinner.BLACK,
            GameOutcomeResolver.resolveWinner(game2BlackTied, listOf(game1, game2BlackTied))
        )
        assertEquals(
            GameOutcome.WON,
            GameOutcomeResolver.resolveOutcome(game2BlackTied, listOf(game1, game2BlackTied), "Bob")
        )

        // 2-0 (just previous) -> 2-1 means Black won
        assertEquals(
            ResolvedWinner.BLACK,
            GameOutcomeResolver.resolveWinner(game3BlackPoint, history)
        )
        assertEquals(
            GameOutcome.WON,
            GameOutcomeResolver.resolveOutcome(game3BlackPoint, history, "Bob")
        )

        // No prior cached game available -> UNKNOWN + prompts user
        assertEquals(
            ResolvedWinner.UNKNOWN,
            GameOutcomeResolver.resolveWinner(game2WhiteAgain, listOf(game2WhiteAgain))
        )
        assertTrue(
            GameOutcomeResolver.needsManualOutcomePrompt(game2WhiteAgain, listOf(game2WhiteAgain))
        )
    }

    @Test
    fun pgnParserAndTerminationResolver_acceptSeriesResultsLike2_0And1_1() {
        val pgn20 = """
            [Event "Match"]
            [White "Alice"]
            [Black "Bob"]
            [Result "2-0"]

            1. e4 e5 2. Nf3 Nc6 2-0
        """.trimIndent()
        val parsed = PgnParser.parse(pgn20)
        assertTrue(parsed is PgnImportResult.Success)
        val game = (parsed as PgnImportResult.Success).games.single()
        assertEquals("2-0", game.resultToken)

        val term = TerminationResolver.resolve(
            status = GameStatus.Active,
            headers = PgnHeaders(mapOf("Result" to "2-0")),
            resultToken = game.resultToken,
            isExploration = false,
            isFinalMainlinePosition = true
        )
        assertTrue(term is GameTermination.RecordedResult)
        assertEquals("2-0", term?.resultText)
    }

    @Test
    fun viewModel_autoRotatesForBlackAndSavesManualWonLostOutcome() {
        val dispatcher = StandardTestDispatcher()
        Dispatchers.setMain(dispatcher)
        try {
            runTest(dispatcher) {
                val app = ApplicationProvider.getApplicationContext<Application>()
                val tempPrefsFile = File.createTempFile("prefs_test_", ".preferences_pb").apply { deleteOnExit() }
                tempPrefsFile.delete()
                val testDataStore = PreferenceDataStoreFactory.create(
                    scope = backgroundScope,
                    produceFile = { tempPrefsFile }
                )
                val prefs = AppPreferences(app, testDataStore)
                val tempFile = File.createTempFile("saved_games_test_", ".json").apply { deleteOnExit() }
                tempFile.delete()
                val vm = ChessLabViewModel(app, prefs).apply {
                    parseDispatcher = dispatcher
                    analysisDispatcher = dispatcher
                    autoAnalyzeMainlineOnImport = false
                    savedGamesStore = SavedGamesStore(tempFile, ioDispatcher = dispatcher)
                }
                advanceUntilIdle()

                vm.savePlayerUsername("Hikaru")
                advanceUntilIdle()
                assertEquals("Hikaru", vm.uiState.value.settings.playerUsername)
                assertTrue(vm.uiState.value.settings.hasPromptedForUsername)
                assertFalse(vm.uiState.value.shouldShowUsernameDialog)

                // Import game where Hikaru is Black and result is unresolved "2-0"
                val pgnBlackSeries = """
                    [Event "Series"]
                    [White "Magnus"]
                    [Black "Hikaru"]
                    [Result "2-0"]

                    1. e4 e5 2. Qh5 Nc6 2-0
                """.trimIndent()
                vm.importPgnText(pgnBlackSeries)
                advanceUntilIdle()

                assertTrue("Board should auto-rotate when user plays Black", vm.uiState.value.settings.boardFlipped)
                assertEquals(UserPerspective.BLACK, vm.uiState.value.settings.userPerspective)
                assertTrue(vm.uiState.value.currentNeedsManualOutcomePrompt)

                // Confirm user won
                vm.setCurrentGameManualOutcome(userWon = true)
                advanceUntilIdle()

                assertFalse(vm.uiState.value.currentNeedsManualOutcomePrompt)
                assertEquals(GameOutcome.WON, vm.uiState.value.currentGameOutcome)
                val stored = vm.uiState.value.savedGames.first()
                assertEquals(GameOutcomeResolver.MANUAL_BLACK, stored.manualOutcome)

                // Now import game where Hikaru is White -> board should orient to White (not flipped)
                val pgnWhite = """
                    [Event "Casual"]
                    [White "Hikaru"]
                    [Black "Magnus"]
                    [Result "1-0"]

                    1. d4 d5 1-0
                """.trimIndent()
                vm.importPgnText(pgnWhite)
                advanceUntilIdle()

                assertFalse("Board should orient to White when user plays White", vm.uiState.value.settings.boardFlipped)
                assertEquals(UserPerspective.WHITE, vm.uiState.value.settings.userPerspective)
                assertFalse(vm.uiState.value.currentNeedsManualOutcomePrompt)
                assertEquals(GameOutcome.WON, vm.uiState.value.currentGameOutcome)
            }
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun homeGamesScreen_rendersGreenWonRedLostGreyStalemateBadges() {
        val wonGame = SavedGameRecord(
            id = "won1",
            rawPgn = "",
            white = "Danish",
            black = "OppA",
            result = "1-0"
        )
        val lostGame = SavedGameRecord(
            id = "lost1",
            rawPgn = "",
            white = "Danish",
            black = "OppB",
            result = "0-1"
        )
        val stalemateGame = SavedGameRecord(
            id = "stale1",
            rawPgn = "",
            white = "Danish",
            black = "OppC",
            result = "1/2-1/2",
            boardOutcome = GameOutcomeResolver.BOARD_STALEMATE
        )

        composeRule.setContent {
            ChessLabTheme(darkTheme = true) {
                val snack = remember { SnackbarHostState() }
                HomeGamesScreen(
                    savedGames = listOf(wonGame, lostGame, stalemateGame),
                    snackbarHostState = snack,
                    onImportGameClick = {},
                    onOpenSavedGame = {},
                    onDeleteSavedGame = {},
                    onOpenSettings = {},
                    playerUsername = "Danish"
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithTag("saved_game_card_won1").assertIsDisplayed()
        composeRule.onNodeWithTag("saved_game_outcome_won1_won", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("Won").assertIsDisplayed()
        composeRule.onNodeWithTag("saved_games_list")
            .performScrollToNode(hasTestTag("saved_game_card_lost1"))
        composeRule.onNodeWithTag("saved_game_outcome_lost1_lost", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("Lost").assertIsDisplayed()
        composeRule.onNodeWithTag("saved_games_list")
            .performScrollToNode(hasTestTag("saved_game_card_stale1"))
        composeRule.onNodeWithTag("saved_game_outcome_stale1_stalemate", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("Stalemate").assertIsDisplayed()
    }

    @Test
    fun usernameDialogAndOutcomePrompts_invokeCallbacksCleanly() {
        var savedName: String? = null
        var manualAnswer: Boolean? = null
        val summary = GameReviewSummaryBuilder.build(
            game = com.example.chesslab.chess.model.ChessGame.empty(),
            moveClassifications = emptyMap(),
            moveEvaluationScores = emptyMap(),
            moveAccuracies = emptyMap(),
            detectedOpening = null
        )

        composeRule.setContent {
            ChessLabTheme {
                val snack = remember { SnackbarHostState() }
                GameReviewSummaryScreen(
                    summary = summary,
                    snackbarHostState = snack,
                    onBack = {},
                    onStartReview = {},
                    onJumpToPly = {},
                    onOpenSettings = {},
                    needsOutcomePrompt = true,
                    resultToken = "2-0",
                    onSelectManualOutcome = { manualAnswer = it }
                )
                EndGameOverlay(
                    visible = true,
                    termination = GameTermination.RecordedResult("2-0"),
                    whiteName = "Alice",
                    blackName = "Bob",
                    perspective = UserPerspective.BLACK,
                    reducedMotion = true,
                    resolvedOutcome = GameOutcome.UNKNOWN,
                    needsOutcomePrompt = true,
                    onSelectManualOutcome = { manualAnswer = it },
                    onReviewGame = {},
                    onRestartExploration = {},
                    onReturnToHistory = {}
                )
                UsernamePromptDialog(
                    initialUsername = "",
                    onSave = { savedName = it },
                    onSkip = {}
                )
            }
        }

        composeRule.onNodeWithTag("username_input").performTextInput("ExactUser123")
        composeRule.onNodeWithTag("username_save_button").performClick()
        assertEquals("ExactUser123", savedName)

        composeRule.onNodeWithTag("end_game_won_button").performClick()
        assertEquals(true, manualAnswer)

        composeRule.onNodeWithTag("end_game_lost_button").performClick()
        assertEquals(false, manualAnswer)
    }
}
