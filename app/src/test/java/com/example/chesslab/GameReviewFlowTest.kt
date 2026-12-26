package com.example.chesslab

import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.example.chesslab.chess.analysis.EngineScore
import com.example.chesslab.chess.analysis.GameReviewSummaryBuilder
import com.example.chesslab.chess.analysis.MoveClassification
import com.example.chesslab.chess.analysis.OpeningInfo
import com.example.chesslab.chess.model.PgnImportResult
import com.example.chesslab.chess.pgn.PgnParser
import com.example.chesslab.data.SavedGameRecord
import com.example.chesslab.data.SavedGamesStore
import com.example.chesslab.ui.components.ImportAnalysisDialog
import com.example.chesslab.ui.screens.GameReviewSummaryScreen
import com.example.chesslab.ui.screens.HomeGamesScreen
import com.example.chesslab.ui.state.ImportFlowState
import com.example.ui.theme.ChessLabTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import kotlin.io.path.createTempDirectory

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class GameReviewFlowTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val samplePgn = """
        [Event "Club Match"]
        [Date "2026.12.20"]
        [White "Alice"]
        [Black "Bob"]
        [Result "1-0"]

        1. e4 e5 2. Nf3 Nc6 3. Bb5 a6 1-0
    """.trimIndent()

    @Test
    fun savedGamesStore_persistsMergesDedupesAndDeletes() = runBlocking {
        val tempDir = createTempDirectory("chesslab_saved_games").toFile()
        try {
            val file = File(tempDir, "games/saved_games.json")
            var now = 1000L
            val store = SavedGamesStore(file = file, clock = { now })

            val id = SavedGamesStore.computeId(samplePgn, 0)
            val idWithWhitespace = SavedGamesStore.computeId("  $samplePgn \n ", 0)
            assertEquals(id, idWithWhitespace)

            store.upsert(
                SavedGameRecord(
                    id = id,
                    rawPgn = samplePgn,
                    white = "Alice",
                    black = "Bob",
                    result = "1-0",
                    moveCount = 3,
                    totalPlies = 6,
                    analyzedPlies = 2
                )
            )
            now = 2000L
            // Upsert again with accuracy and more analyzed plies — should merge, not duplicate
            store.upsert(
                SavedGameRecord(
                    id = id,
                    rawPgn = samplePgn,
                    white = "Alice",
                    black = "Bob",
                    result = "1-0",
                    openingName = "Ruy Lopez",
                    moveCount = 3,
                    totalPlies = 6,
                    analyzedPlies = 6,
                    whiteAccuracy = 88.4,
                    blackAccuracy = 72.1,
                    whiteAcpl = 24,
                    blackAcpl = 58
                )
            )

            // Re-open store from disk to verify persistence across restarts
            val reloaded = SavedGamesStore(file = file).loadAll()
            assertEquals(1, reloaded.size)
            val rec = reloaded.first()
            assertTrue(rec.isFullyAnalyzed)
            assertEquals("Ruy Lopez", rec.openingName)
            assertEquals(88.4, rec.whiteAccuracy ?: 0.0, 0.001)
            assertEquals(72.1, rec.blackAccuracy ?: 0.0, 0.001)

            // Delete removes record from disk
            SavedGamesStore(file = file).delete(id)
            assertTrue(SavedGamesStore(file = file).loadAll().isEmpty())
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun gameReviewSummaryBuilder_computesAccuracyAcplCountsGraphAndPhases() {
        val parsed = PgnParser.parse(samplePgn)
        assertTrue(parsed is PgnImportResult.Success)
        val game = (parsed as PgnImportResult.Success).games.first()

        val classifications = mapOf(
            1 to MoveClassification.BOOK,
            2 to MoveClassification.BOOK,
            3 to MoveClassification.EXCELLENT,
            4 to MoveClassification.INACCURACY,
            5 to MoveClassification.BEST,
            6 to MoveClassification.BLUNDER
        )
        val evals = mapOf(
            0 to EngineScore.Centipawns(20),
            1 to EngineScore.Centipawns(30),
            2 to EngineScore.Centipawns(25),
            3 to EngineScore.Centipawns(40),
            4 to EngineScore.Centipawns(110),
            5 to EngineScore.Centipawns(120),
            6 to EngineScore.Centipawns(420)
        )
        val accuracies = mapOf(
            1 to 100.0,
            2 to 100.0,
            3 to 94.0,
            4 to 68.0,
            5 to 98.0,
            6 to 22.0
        )

        val summary = GameReviewSummaryBuilder.build(
            game = game,
            moveClassifications = classifications,
            moveEvaluationScores = evals,
            moveAccuracies = accuracies,
            detectedOpening = OpeningInfo(eco = "C60", name = "Ruy Lopez", pgn = "1. e4 e5 2. Nf3 Nc6 3. Bb5")
        )

        assertEquals("Ruy Lopez", summary.openingName)
        assertEquals("Alice", summary.whiteName)
        assertEquals("Bob", summary.blackName)
        assertEquals(6, summary.analyzedPlies)
        assertEquals(6, summary.totalPlies)
        assertEquals(7, summary.graphPoints.size)
        assertEquals(1, summary.whiteCount(MoveClassification.BOOK))
        assertEquals(1, summary.blackCount(MoveClassification.BOOK))
        assertEquals(1, summary.whiteCount(MoveClassification.BEST))
        assertEquals(1, summary.blackCount(MoveClassification.BLUNDER))
        assertNotNull(summary.whiteAccuracy)
        assertNotNull(summary.blackAccuracy)
        assertEquals(0, summary.whiteAcpl)
        // Black losses: ply 2 (25-30 => 0), ply 4 (110-40 => 70), ply 6 (420-120 => 300) => avg = 123
        assertEquals(123, summary.blackAcpl)
        assertEquals(listOf("Opening", "Middlegame", "Endgame"), summary.phases.map { it.label })
    }

    @Test
    fun homeGamesScreen_emptyAndSavedGameActionsWork() {
        var importClicked = false
        var openedId: String? = null
        var deletedId: String? = null
        val savedList = mutableStateOf<List<SavedGameRecord>>(emptyList())

        val record = SavedGameRecord(
            id = "game_abc",
            rawPgn = samplePgn,
            white = "Alice",
            black = "Bob",
            result = "1-0",
            openingName = "Ruy Lopez",
            moveCount = 3,
            totalPlies = 6,
            analyzedPlies = 6,
            whiteAccuracy = 91.2,
            blackAccuracy = 74.5
        )

        composeRule.setContent {
            ChessLabTheme {
                HomeGamesScreen(
                    savedGames = savedList.value,
                    snackbarHostState = remember { SnackbarHostState() },
                    onImportGameClick = { importClicked = true },
                    onOpenSavedGame = { openedId = it.id },
                    onDeleteSavedGame = { deletedId = it },
                    onOpenSettings = {}
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithTag("home_empty_state").assertIsDisplayed()
        composeRule.onNodeWithTag("home_import_game_button").assertIsDisplayed().performClick()
        assertTrue(importClicked)

        composeRule.runOnIdle { savedList.value = listOf(record) }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("saved_games_list").assertIsDisplayed()
        composeRule.onNodeWithText("Alice vs Bob").assertIsDisplayed()
        composeRule.onNodeWithText("analysis completed").assertIsDisplayed()
        composeRule.onNodeWithTag("saved_game_card_game_abc").performClick()
        assertEquals("game_abc", openedId)

        composeRule.onNodeWithTag("delete_game_button_game_abc").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("confirm_delete_game_button").assertIsDisplayed().performClick()
        assertEquals("game_abc", deletedId)
    }

    @Test
    fun importAnalysisDialog_swapsFromInputToProgressPopup() {
        val flowState = mutableStateOf<ImportFlowState>(ImportFlowState.InputPgn)

        composeRule.setContent {
            ChessLabTheme {
                ImportAnalysisDialog(
                    flowState = flowState.value,
                    draftText = samplePgn,
                    errors = emptyList(),
                    isValidating = false,
                    onDraftChange = {},
                    onOpenFileClick = {},
                    onStartAnalysis = {
                        flowState.value = ImportFlowState.Analyzing(
                            completed = 3,
                            total = 10,
                            matchup = "Alice vs Bob"
                        )
                    },
                    onCancelAnalysis = {},
                    onProceedWithoutEngine = {},
                    onDismiss = {}
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithTag("start_analysis_button").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("analyzing_popup").assertIsDisplayed()
        composeRule.onNodeWithTag("stockfish_analysis_progress_bar").assertIsDisplayed()
        composeRule.onNodeWithTag("stockfish_analysis_progress_text")
            .assertTextContains("3/10", substring = true)
    }

    @Test
    fun gameReviewSummaryScreen_rendersBreakdownAndStartsReview() {
        val parsed = PgnParser.parse(samplePgn) as PgnImportResult.Success
        val game = parsed.games.first()
        val summary = GameReviewSummaryBuilder.build(
            game = game,
            moveClassifications = mapOf(
                1 to MoveClassification.BOOK,
                2 to MoveClassification.BOOK,
                3 to MoveClassification.EXCELLENT,
                4 to MoveClassification.BLUNDER
            ),
            moveEvaluationScores = mapOf(
                0 to EngineScore.Centipawns(15),
                1 to EngineScore.Centipawns(25),
                2 to EngineScore.Centipawns(20),
                3 to EngineScore.Centipawns(30),
                4 to EngineScore.Centipawns(350)
            ),
            moveAccuracies = mapOf(1 to 100.0, 2 to 100.0, 3 to 92.0, 4 to 25.0),
            detectedOpening = OpeningInfo("C60", "Ruy Lopez", "1. e4 e5 2. Nf3 Nc6 3. Bb5")
        )
        var startReviewClicked = false

        composeRule.setContent {
            ChessLabTheme {
                GameReviewSummaryScreen(
                    summary = summary,
                    snackbarHostState = remember { SnackbarHostState() },
                    onBack = {},
                    onStartReview = { startReviewClicked = true },
                    onJumpToPly = {},
                    onOpenSettings = {}
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithTag("summary_callout_card").assertIsDisplayed()
        composeRule.onNodeWithTag("summary_eval_graph").assertIsDisplayed()
        composeRule.onNodeWithTag("summary_white_accuracy").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("summary_black_accuracy").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("summary_row_book").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("start_review_button").assertIsDisplayed().performClick()
        assertTrue(startReviewClicked)
    }

    @Test
    fun homeGamesScreen_showsLiveProgressBarWhileAnalyzing() {
        val record = SavedGameRecord(
            id = "game_live",
            rawPgn = samplePgn,
            white = "Alice",
            black = "Bob",
            result = "1-0",
            openingName = "Ruy Lopez",
            moveCount = 3,
            totalPlies = 6,
            analyzedPlies = 1
        )

        composeRule.setContent {
            ChessLabTheme {
                HomeGamesScreen(
                    savedGames = listOf(record),
                    snackbarHostState = remember { SnackbarHostState() },
                    onImportGameClick = {},
                    onOpenSavedGame = {},
                    onDeleteSavedGame = {},
                    onOpenSettings = {},
                    activeAnalysisGameId = "game_live",
                    activeAnalysisProgress = 4 to 6,
                    isAnalyzingGame = true
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithTag("saved_game_progress_text_game_live", useUnmergedTree = true)
            .assertIsDisplayed()
            .assertTextContains("4/6", substring = true)
        composeRule.onNodeWithTag("saved_game_progress_bar_game_live", useUnmergedTree = true)
            .assertIsDisplayed()
    }

    @Test
    fun gameReviewSummaryScreen_showsReanalyzeButtonWhenDepthChanges() {
        val parsed = PgnParser.parse(samplePgn) as PgnImportResult.Success
        val game = parsed.games.first()
        val summary = GameReviewSummaryBuilder.build(
            game = game,
            moveClassifications = mapOf(1 to MoveClassification.BOOK),
            moveEvaluationScores = mapOf(0 to EngineScore.Centipawns(15), 1 to EngineScore.Centipawns(25)),
            moveAccuracies = mapOf(1 to 100.0),
            detectedOpening = OpeningInfo("C60", "Ruy Lopez", "1. e4 e5 2. Nf3 Nc6 3. Bb5")
        )
        var restarted = false

        composeRule.setContent {
            ChessLabTheme {
                GameReviewSummaryScreen(
                    summary = summary,
                    snackbarHostState = remember { SnackbarHostState() },
                    onBack = {},
                    onStartReview = {},
                    onJumpToPly = {},
                    onOpenSettings = {},
                    analyzedDepth = 10,
                    currentEngineDepth = 16,
                    onRestartAnalysis = { restarted = true }
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithText("Cached at depth 10 · engine depth 16").assertIsDisplayed()
        composeRule.onNodeWithTag("summary_restart_analysis_button")
            .assertIsDisplayed()
            .assertTextContains("Re-analyze (D16)", substring = true)
            .performClick()
        assertTrue(restarted)
    }
}
