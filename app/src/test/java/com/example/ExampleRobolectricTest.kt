package com.example

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.chesslab.chess.model.Square
import com.example.chesslab.ui.state.ChessLabViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ExampleRobolectricTest {

    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun appName_isChessLab() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertEquals("ChessLab", context.getString(R.string.app_name))
    }

    @Test
    fun viewModel_importNavigateAndExploreAlternativeBranch() = runTest(testDispatcher) {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val vm = ChessLabViewModel(app).apply {
            parseDispatcher = testDispatcher
        }

        val pgn = """
            [Site "Chess.com"]
            [White "Alice"]
            [Black "Bob"]
            [Result "1-0"]

            1. e4 e5 2. Nf3 Nc6 3. Bb5 a6 1-0
        """.trimIndent()

        vm.importPgnText(pgn)
        advanceUntilIdle()

        assertTrue(vm.uiState.value.hasImportedGame)
        assertEquals(0, vm.uiState.value.currentPly)

        // Navigate forward to ply 2 (after 1. e4 e5)
        vm.goToNextMove()
        vm.goToNextMove()
        assertEquals(2, vm.uiState.value.currentPly)
        assertFalse(vm.uiState.value.isExploring)

        // Play an alternative move instead of 2. Nf3 -> 2. Bc4
        vm.onSquareTapped(Square.parse("f1")!!)
        vm.onSquareTapped(Square.parse("c4")!!)
        advanceUntilIdle()

        assertTrue(vm.uiState.value.isExploring)
        assertEquals("Bc4", vm.uiState.value.explorationBranch?.moves?.first()?.san)
        // Original mainline must remain untouched
        assertEquals("Nf3", vm.uiState.value.game.moves[2].san)

        // Return to original mainline
        vm.returnToMainline()
        assertFalse(vm.uiState.value.isExploring)
        assertEquals(2, vm.uiState.value.currentPly)

        // Flip board
        val wasFlipped = vm.uiState.value.settings.boardFlipped
        vm.flipBoard()
        advanceUntilIdle()
        assertEquals(!wasFlipped, vm.uiState.value.settings.boardFlipped)
    }

    @Test
    fun viewModel_rejectsIllegalMoveTapAndLeavesPositionUnchanged() = runTest(testDispatcher) {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val vm = ChessLabViewModel(app)
        val initialFen = vm.uiState.value.currentPosition.toFen()
        val initialTick = vm.uiState.value.illegalMoveFeedbackTick

        // Try illegal pawn jump from e2 to e5
        vm.onSquareTapped(Square.parse("e2")!!)
        vm.onSquareTapped(Square.parse("e5")!!)
        advanceUntilIdle()

        assertEquals(initialFen, vm.uiState.value.currentPosition.toFen())
        assertTrue(vm.uiState.value.illegalMoveFeedbackTick > initialTick)
    }

    @Test
    fun pieceDrawables_all12VectorDrawablesExistAndLoadCleanly() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val expected = mapOf(
            com.example.chesslab.chess.model.PieceColor.WHITE to mapOf(
                com.example.chesslab.chess.model.PieceType.KING to "piece_white_king",
                com.example.chesslab.chess.model.PieceType.QUEEN to "piece_white_queen",
                com.example.chesslab.chess.model.PieceType.ROOK to "piece_white_rook",
                com.example.chesslab.chess.model.PieceType.BISHOP to "piece_white_bishop",
                com.example.chesslab.chess.model.PieceType.KNIGHT to "piece_white_knight",
                com.example.chesslab.chess.model.PieceType.PAWN to "piece_white_pawn"
            ),
            com.example.chesslab.chess.model.PieceColor.BLACK to mapOf(
                com.example.chesslab.chess.model.PieceType.KING to "piece_black_king",
                com.example.chesslab.chess.model.PieceType.QUEEN to "piece_black_queen",
                com.example.chesslab.chess.model.PieceType.ROOK to "piece_black_rook",
                com.example.chesslab.chess.model.PieceType.BISHOP to "piece_black_bishop",
                com.example.chesslab.chess.model.PieceType.KNIGHT to "piece_black_knight",
                com.example.chesslab.chess.model.PieceType.PAWN to "piece_black_pawn"
            )
        )
        for ((color, typeMap) in expected) {
            for ((type, expectedName) in typeMap) {
                val resId = com.example.chesslab.ui.components.pieceDrawableRes(type, color)
                assertEquals(expectedName, context.resources.getResourceEntryName(resId))
                val drawable = androidx.core.content.ContextCompat.getDrawable(context, resId)
                assertTrue("Expected non-null drawable for $expectedName", drawable != null)
                assertTrue(
                    "Expected VectorDrawable for $expectedName, got ${drawable?.javaClass?.simpleName}",
                    drawable is android.graphics.drawable.VectorDrawable
                )
            }
        }
    }
}
