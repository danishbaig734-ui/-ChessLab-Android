package com.example.chesslab

import androidx.compose.foundation.layout.size
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import com.example.chesslab.chess.analysis.MoveClassification
import com.example.chesslab.chess.model.GameStatus
import com.example.chesslab.chess.model.Move
import com.example.chesslab.chess.model.Position
import com.example.chesslab.chess.model.Square
import com.example.chesslab.chess.rules.ChessRules
import com.example.chesslab.ui.components.ChessBoard
import com.example.ui.theme.ChessLabTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class BoardClassificationBadgeTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun badgeShownOnLastMoveDestination_andHiddenWhenNull() {
        val e4Move = ChessRules.findLegalMove(Position.STARTING, Square.parse("e2")!!, Square.parse("e4")!!)!!
        val posAfter = ChessRules.applyMove(Position.STARTING, e4Move).getOrThrow().position
        val classificationState = mutableStateOf<MoveClassification?>(MoveClassification.BOOK)

        composeRule.setContent {
            ChessLabTheme {
                ChessBoard(
                    position = posAfter,
                    status = GameStatus.Active,
                    lastMove = e4Move,
                    moveAnimKey = 1,
                    selectedSquare = null,
                    legalTargets = emptyMap(),
                    flipped = false,
                    showCoordinates = true,
                    showLegalMoves = true,
                    isExploring = false,
                    reducedMotion = true,
                    illegalMoveTick = 0,
                    onSquareTapped = {},
                    onPieceDragged = { _, _ -> },
                    lastMoveClassification = classificationState.value,
                    modifier = Modifier.size(320.dp)
                )
            }
        }

        val badgeNode = composeRule.onNodeWithTag("board_classification_badge")
        badgeNode.assertIsDisplayed()
        val desc = badgeNode.fetchSemanticsNode().config[SemanticsProperties.ContentDescription].first()
        assertEquals("Book on e4", desc)

        // Clearing classification hides the badge
        composeRule.runOnIdle { classificationState.value = null }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("board_classification_badge").assertDoesNotExist()
    }

    @Test
    fun badgeFollowsFlip_andStaysWithinBoardBoundsOnEdgeSquare() {
        val edgeMove = Move(from = Square.parse("h7")!!, to = Square.parse("h8")!!)
        val flippedState = mutableStateOf(false)
        val moveState = mutableStateOf(
            ChessRules.findLegalMove(Position.STARTING, Square.parse("e2")!!, Square.parse("e4")!!)!!
        )

        composeRule.setContent {
            ChessLabTheme {
                ChessBoard(
                    position = Position.STARTING,
                    status = GameStatus.Active,
                    lastMove = moveState.value,
                    moveAnimKey = 1,
                    selectedSquare = null,
                    legalTargets = emptyMap(),
                    flipped = flippedState.value,
                    showCoordinates = true,
                    showLegalMoves = true,
                    isExploring = false,
                    reducedMotion = true,
                    illegalMoveTick = 0,
                    onSquareTapped = {},
                    onPieceDragged = { _, _ -> },
                    lastMoveClassification = MoveClassification.BRILLIANT,
                    modifier = Modifier.size(320.dp)
                )
            }
        }

        val boardBounds = composeRule.onNodeWithTag("chessboard").getUnclippedBoundsInRoot()
        val unflippedBadgeBounds = composeRule.onNodeWithTag("board_classification_badge").getUnclippedBoundsInRoot()

        // Flip board: e4 moves from right-of-center to left-of-center
        composeRule.runOnIdle { flippedState.value = true }
        composeRule.waitForIdle()
        val flippedBadgeBounds = composeRule.onNodeWithTag("board_classification_badge").getUnclippedBoundsInRoot()
        assertTrue(
            "Expected flipped e4 badge to sit to the left of unflipped e4 badge",
            flippedBadgeBounds.left < unflippedBadgeBounds.left
        )

        // Edge square h8 unflipped sits in the top-right corner and must not clip outside the board
        composeRule.runOnIdle {
            flippedState.value = false
            moveState.value = edgeMove
        }
        composeRule.waitForIdle()
        val h8BadgeBounds = composeRule.onNodeWithTag("board_classification_badge").getUnclippedBoundsInRoot()
        assertTrue("Badge left should be inside board", h8BadgeBounds.left >= boardBounds.left)
        assertTrue("Badge top should be inside board", h8BadgeBounds.top >= boardBounds.top)
        assertTrue("Badge right should be inside board", h8BadgeBounds.right <= boardBounds.right)
        assertTrue("Badge bottom should be inside board", h8BadgeBounds.bottom <= boardBounds.bottom)
    }
}
