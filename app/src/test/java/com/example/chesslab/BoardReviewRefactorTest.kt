package com.example.chesslab

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import com.example.chesslab.chess.analysis.EngineScore
import com.example.chesslab.chess.analysis.MoveClassification
import com.example.chesslab.chess.analysis.OpeningInfo
import com.example.chesslab.chess.analysis.cache.MoveFeedbackState
import com.example.chesslab.chess.model.ChessGame
import com.example.chesslab.chess.model.GameStatus
import com.example.chesslab.chess.model.PgnHeaders
import com.example.chesslab.chess.model.PieceColor
import com.example.chesslab.notifications.AnalysisNotificationHelper
import com.example.chesslab.ui.components.GameInfoCard
import com.example.chesslab.ui.components.TurnStatusBar
import com.example.ui.theme.ChessLabTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BoardReviewRefactorTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun gameInfoCard_showsPlayerNamesAndOmitsOpeningSiteAndAccuracyPills() {
        val game = ChessGame.empty().copy(
            headers = PgnHeaders(
                mapOf(
                    "White" to "ModinDonTCare",
                    "Black" to "CANYON_CHESS",
                    "WhiteElo" to "670",
                    "BlackElo" to "632",
                    "Site" to "Chess.com",
                    "Date" to "2026.12.26",
                    "TimeControl" to "600",
                    "Result" to "1-0",
                    "Opening" to "Italian Game"
                )
            ),
            resultToken = "1-0"
        )

        composeRule.setContent {
            ChessLabTheme(darkTheme = true) {
                GameInfoCard(
                    game = game,
                    gameCount = 1,
                    selectedGameIndex = 0,
                    expanded = true,
                    onToggleExpanded = {},
                    onSwitchGameClick = {},
                    whiteAccuracy = 81.8,
                    blackAccuracy = 70.2,
                    detectedOpening = OpeningInfo("C57", "Italian Game: Two Knights Defense", "1. e4 e5 2. Nf3 Nc6 3. Bc4 Nf6")
                )
            }
        }

        composeRule.onNodeWithText("ModinDonTCare").assertIsDisplayed()
        composeRule.onNodeWithText("CANYON_CHESS").assertIsDisplayed()
        composeRule.onNodeWithText("670").assertIsDisplayed()
        composeRule.onNodeWithText("632").assertIsDisplayed()
        composeRule.onNodeWithText("1-0").assertIsDisplayed()
        composeRule.onNodeWithText("26 Dec 2026").assertIsDisplayed()
        composeRule.onNodeWithText("10 min").assertIsDisplayed()

        composeRule.onNodeWithText("Chess.com", substring = true).assertDoesNotExist()
        composeRule.onNodeWithText("C57", substring = true).assertDoesNotExist()
        composeRule.onNodeWithText("Italian Game", substring = true).assertDoesNotExist()
        composeRule.onNodeWithText("W Acc", substring = true).assertDoesNotExist()
        composeRule.onNodeWithText("B Acc", substring = true).assertDoesNotExist()
    }

    @Test
    fun turnStatusBar_boardReviewMode_showsOnlyActivePlayerMoveLabel() {
        val side = androidx.compose.runtime.mutableStateOf(PieceColor.WHITE)

        composeRule.setContent {
            ChessLabTheme(darkTheme = true) {
                TurnStatusBar(
                    sideToMove = side.value,
                    fullMoveNumber = 1,
                    status = GameStatus.Active,
                    isExploring = false,
                    classification = MoveClassification.BEST,
                    evaluationScore = EngineScore.Centipawns(40),
                    moveFeedback = MoveFeedbackState.Cached(
                        MoveClassification.BEST,
                        EngineScore.Centipawns(40),
                        95.0
                    ),
                    showMoveFeedback = true,
                    whiteName = "ModinDonTCare",
                    blackName = "CANYON_CHESS",
                    showMoveMeta = false
                )
            }
        }

        composeRule.onNodeWithTag("turn_side_dot").assertIsDisplayed()
        composeRule.onNodeWithTag("turn_player_label").assertTextEquals("ModinDonTCare's move")
        composeRule.onNodeWithText("White to move").assertDoesNotExist()
        composeRule.onNodeWithText("Move 1").assertDoesNotExist()
        composeRule.onNodeWithText("+0.4", substring = true).assertDoesNotExist()

        composeRule.runOnIdle { side.value = PieceColor.BLACK }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("turn_player_label").assertTextEquals("CANYON_CHESS's move")
        composeRule.onNodeWithText("Black to move").assertDoesNotExist()
    }

    @Test
    fun analysisNotificationHelper_gracefullyHandlesCallsWithoutRuntimeCrash() {
        val context = ApplicationProvider.getApplicationContext<android.app.Application>()
        AnalysisNotificationHelper.showProgress(context, "ModinDonTCare vs CANYON", 5, 33)
        AnalysisNotificationHelper.showCompleted(context, "ModinDonTCare vs CANYON", 33)
        AnalysisNotificationHelper.showFailed(context, "ModinDonTCare vs CANYON", "Engine error")
        AnalysisNotificationHelper.cancel(context)
    }
}
