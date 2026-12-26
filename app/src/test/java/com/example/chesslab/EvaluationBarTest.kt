package com.example.chesslab

import android.app.Application
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.example.chesslab.audio.ChessSoundController
import com.example.chesslab.audio.SoundEvent
import com.example.chesslab.chess.analysis.EngineScore
import com.example.chesslab.chess.analysis.EvalBarMapper
import com.example.chesslab.chess.analysis.EvalState
import com.example.chesslab.chess.analysis.stockfish.EngineProcessHandle
import com.example.chesslab.chess.analysis.stockfish.EngineProcessLauncher
import com.example.chesslab.chess.analysis.stockfish.StockfishEngineManager
import com.example.chesslab.chess.analysis.stockfish.StockfishError
import com.example.chesslab.chess.analysis.stockfish.StockfishException
import com.example.chesslab.chess.analysis.stockfish.StockfishStorageManager
import com.example.chesslab.chess.analysis.stockfish.StockfishUciEngine
import com.example.chesslab.chess.model.DrawReason
import com.example.chesslab.chess.model.GameStatus
import com.example.chesslab.chess.model.PieceColor
import com.example.chesslab.chess.model.Square
import com.example.chesslab.data.UserSettings
import com.example.chesslab.ui.components.EvaluationBar
import com.example.chesslab.ui.state.ChessLabViewModel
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
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

private class SilentSoundController : ChessSoundController {
    override fun play(event: SoundEvent, settings: UserSettings, isNavigation: Boolean, forcePreview: Boolean) = Unit
    override fun playMoveThenTerminal(
        moveEvent: SoundEvent,
        terminalEvent: SoundEvent,
        settings: UserSettings,
        isNavigation: Boolean
    ) = Unit
    override fun setAppInBackground(inBackground: Boolean) = Unit
    override fun stopAll() = Unit
    override fun release() = Unit
}

private class EvalFakeEngineProcess(
    private val responder: (String) -> List<String>
) : EngineProcessHandle {
    private val outputQueue = LinkedBlockingQueue<String>()
    @Volatile
    override var isAlive: Boolean = true

    override fun writeLine(line: String) {
        if (!isAlive) throw StockfishException(StockfishError.ProcessDied("Dead"))
        responder(line).forEach { outputQueue.offer(it) }
        if (line == "quit") isAlive = false
    }

    override fun readLine(timeoutMs: Long): String? =
        outputQueue.poll(timeoutMs.coerceAtMost(50L), TimeUnit.MILLISECONDS)

    override fun terminateGracefully(timeoutMs: Long) { isAlive = false }
    override fun destroyForcibly() { isAlive = false }
}

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class EvaluationBarTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val testDispatcher = StandardTestDispatcher()
    private lateinit var tempDir: File

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        tempDir = File.createTempFile("eval_bar_test_", "").apply {
            delete()
            mkdirs()
        }
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        tempDir.deleteRecursively()
    }

    private fun fakeElfBytes(size: Int = 70 * 1024): ByteArray {
        val data = ByteArray(size) { 0x42 }
        data[0] = 0x7F
        data[1] = 'E'.code.toByte()
        data[2] = 'L'.code.toByte()
        data[3] = 'F'.code.toByte()
        return data
    }

    @Test
    fun winProbabilityAndFormatting_knownPositionsAndClamping() {
        // Start / 0.0 -> 50/50
        assertEquals(0.5f, EvalBarMapper.whiteWinProbability(EvalState.Cp(0)), 0.0001f)
        assertEquals("0.0", EvalBarMapper.formatLabel(EvalState.Cp(0)))

        // +1.0 pawn for White -> 1 / (1 + exp(-0.368208)) ≈ 0.591
        val plusOneWp = EvalBarMapper.whiteWinProbability(EvalState.Cp(100))
        assertEquals(0.5910f, plusOneWp, 0.002f)

        // +0.35 and -1.2 formatting
        assertEquals("+0.35", EvalBarMapper.formatLabel(EvalState.Cp(35)))
        assertEquals("-1.2", EvalBarMapper.formatLabel(EvalState.Cp(-120)))

        // Extreme centipawns clamped to [-10000, 10000] and [0.02, 0.98]
        val extremeHigh = EvalBarMapper.from(GameStatus.Active, EngineScore.Centipawns(25_000)) as EvalState.Cp
        assertEquals(10_000, extremeHigh.valueWhitePov)
        assertEquals(0.98f, EvalBarMapper.whiteWinProbability(extremeHigh), 0.0001f)

        val extremeLow = EvalBarMapper.from(GameStatus.Active, EngineScore.Centipawns(-25_000)) as EvalState.Cp
        assertEquals(-10_000, extremeLow.valueWhitePov)
        assertEquals(0.02f, EvalBarMapper.whiteWinProbability(extremeLow), 0.0001f)

        // Mate-in-1 for White -> 1.0 + M1; Mate-in-2 for Black -> 0.0 + M-2
        val mateWhite = EvalBarMapper.from(GameStatus.Active, EngineScore.MateIn(1))
        assertEquals(EvalState.Mate(1), mateWhite)
        assertEquals(1.0f, EvalBarMapper.whiteWinProbability(mateWhite), 0.0001f)
        assertEquals("M1", EvalBarMapper.formatLabel(mateWhite))

        val mateBlack = EvalBarMapper.from(GameStatus.Active, EngineScore.MateIn(-2))
        assertEquals(EvalState.Mate(-2), mateBlack)
        assertEquals(0.0f, EvalBarMapper.whiteWinProbability(mateBlack), 0.0001f)
        assertEquals("M-2", EvalBarMapper.formatLabel(mateBlack))

        // Stalemate & Draw -> 0.5 + ½-½ (overrides any cached score)
        val stalemate = EvalBarMapper.from(GameStatus.Stalemate, EngineScore.Centipawns(900))
        assertEquals(EvalState.Draw, stalemate)
        assertEquals(0.5f, EvalBarMapper.whiteWinProbability(stalemate), 0.0001f)
        assertEquals("½-½", EvalBarMapper.formatLabel(stalemate))

        val drawRule = EvalBarMapper.from(GameStatus.Draw(DrawReason.FIFTY_MOVE_RULE), null)
        assertEquals(EvalState.Draw, drawRule)
        assertEquals("½-½", EvalBarMapper.formatLabel(drawRule))

        // Terminal checkmate -> full bar for winner + 1-0 / 0-1
        val whiteMateWin = EvalBarMapper.from(GameStatus.Checkmate(PieceColor.WHITE), null)
        assertEquals(EvalState.Terminal(PieceColor.WHITE), whiteMateWin)
        assertEquals(1.0f, EvalBarMapper.whiteWinProbability(whiteMateWin), 0.0001f)
        assertEquals("1-0", EvalBarMapper.formatLabel(whiteMateWin))

        val blackMateWin = EvalBarMapper.from(GameStatus.Checkmate(PieceColor.BLACK), null)
        assertEquals(EvalState.Terminal(PieceColor.BLACK), blackMateWin)
        assertEquals(0.0f, EvalBarMapper.whiteWinProbability(blackMateWin), 0.0001f)
        assertEquals("0-1", EvalBarMapper.formatLabel(blackMateWin))

        // Unanalyzed -> 0.5 + —
        val unanalyzed = EvalBarMapper.from(GameStatus.Active, null)
        assertEquals(EvalState.Unanalyzed, unanalyzed)
        assertEquals(0.5f, EvalBarMapper.whiteWinProbability(unanalyzed), 0.0001f)
        assertEquals("—", EvalBarMapper.formatLabel(unanalyzed))

        // Side-to-move POV -> White POV conversion
        assertEquals(
            EngineScore.Centipawns(140),
            EvalBarMapper.toWhitePov(EngineScore.Centipawns(-140), PieceColor.BLACK)
        )
        assertEquals(
            EngineScore.MateIn(3),
            EvalBarMapper.toWhitePov(EngineScore.MateIn(-3), PieceColor.BLACK)
        )
    }

    @Test
    fun viewModel_readsFromCacheOnlyAndHandlesTerminalAndUnanalyzedPlies() = runTest(testDispatcher) {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val nativeLibDir = File(tempDir, "eval_lib").apply { mkdirs() }
        File(nativeLibDir, "libstockfish.so").writeBytes(fakeElfBytes())

        var goCommandCount = 0
        val storage = StockfishStorageManager(
            context = app,
            nativeLibDirProvider = { nativeLibDir.absolutePath },
            supportedAbisProvider = { listOf("arm64-v8a") },
            ioDispatcher = testDispatcher
        )
        val manager = StockfishEngineManager(
            storageManager = storage,
            uciEngine = StockfishUciEngine(
                launcher = EngineProcessLauncher { _, _ ->
                    EvalFakeEngineProcess { cmd ->
                        when {
                            cmd == "uci" -> listOf("uciok")
                            cmd == "isready" -> listOf("readyok")
                            cmd.startsWith("go ") -> {
                                goCommandCount++
                                // Always return +35cp from side-to-move POV; Black-to-move normalizes to -35cp
                                listOf(
                                    "info depth 12 multipv 1 score cp 35 nodes 500 pv e2e4",
                                    "bestmove e2e4"
                                )
                            }
                            else -> emptyList()
                        }
                    }
                },
                ioDispatcher = testDispatcher
            )
        )

        val vm = ChessLabViewModel(app).apply {
            parseDispatcher = testDispatcher
            analysisDispatcher = testDispatcher
            autoAnalyzeMainlineOnImport = false
            autoAnalyzeVariations = false
            soundController = SilentSoundController()
            attachStockfishManager(manager)
        }

        // Default setting is enabled
        assertTrue(vm.uiState.value.settings.showEvaluationBar)
        assertEquals(EvalState.Unanalyzed, vm.uiState.value.evalState)

        // Import Fool's Mate: 1. f3 e5 2. g4 Qh4#
        vm.importPgnText("1. f3 e5 2. g4 Qh4# 0-1")
        advanceUntilIdle()

        // Before analysis: ply 0 is unanalyzed
        assertEquals(EvalState.Unanalyzed, vm.uiState.value.evalState)

        // Navigate to terminal checkmate (ply 4): deterministic Terminal(BLACK) without engine!
        vm.goToLastMove()
        advanceUntilIdle()
        assertEquals(0, goCommandCount)
        assertEquals(EvalState.Terminal(PieceColor.BLACK), vm.uiState.value.evalState)

        // Analyze only ply 1 (1. f3)
        vm.goToMainlinePly(1)
        advanceUntilIdle()
        assertEquals(0, goCommandCount)
        vm.analyzeLastMove()
        advanceUntilIdle()
        val searchesAfterSingleMove = goCommandCount
        assertTrue(searchesAfterSingleMove > 0)

        // 1. f3 -> Black to move with score cp 35 -> White POV -35cp
        assertEquals(EvalState.Cp(-35), vm.uiState.value.evalState)

        // Navigate to ply 0 (cached from scoreBefore of ply 1): no new search
        vm.goToFirstMove()
        advanceUntilIdle()
        assertEquals(searchesAfterSingleMove, goCommandCount)
        assertEquals(EvalState.Cp(35), vm.uiState.value.evalState)

        // Navigate to ply 2 (unanalyzed): shows Unanalyzed and does NOT trigger extra search
        vm.goToMainlinePly(2)
        advanceUntilIdle()
        assertEquals(searchesAfterSingleMove, goCommandCount)
        assertEquals(EvalState.Unanalyzed, vm.uiState.value.evalState)

        // Flipping board keeps White POV evalState unchanged
        vm.goToMainlinePly(1)
        advanceUntilIdle()
        val beforeFlip = vm.uiState.value.evalState
        vm.flipBoard()
        advanceUntilIdle()
        assertTrue(vm.uiState.value.settings.boardFlipped)
        assertEquals(beforeFlip, vm.uiState.value.evalState)

        // Exploration branch move to unanalyzed position resets to Unanalyzed
        vm.goToFirstMove()
        vm.onSquareTapped(Square.parse("d2")!!)
        vm.onSquareTapped(Square.parse("d4")!!)
        advanceUntilIdle()
        assertEquals(EvalState.Unanalyzed, vm.uiState.value.evalState)
        assertEquals(searchesAfterSingleMove, goCommandCount)

        // Toggle evaluation bar setting
        vm.toggleEvaluationBar()
        advanceUntilIdle()
        assertFalse(vm.uiState.value.settings.showEvaluationBar)
    }

    @Test
    fun evaluationBarComposable_displaysCorrectLabelsAcrossStatesAndFlips() {
        var currentState: EvalState = EvalState.Unanalyzed
        var flipped = false
        val stateHolder = androidx.compose.runtime.mutableStateOf(currentState)
        val flippedHolder = androidx.compose.runtime.mutableStateOf(flipped)

        composeRule.setContent {
            EvaluationBar(
                evalState = stateHolder.value,
                flipped = flippedHolder.value,
                reducedMotion = true,
                borderColor = Color.Gray,
                modifier = Modifier
                    .width(30.dp)
                    .height(320.dp)
            )
        }

        composeRule.onNodeWithTag("evaluation_bar").assertIsDisplayed()
        composeRule.onNodeWithTag("evaluation_bar_label").assertTextEquals("—")

        composeRule.runOnUiThread { stateHolder.value = EvalState.Cp(35) }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("evaluation_bar_label").assertTextEquals("+0.35")

        // Flipping keeps White POV label
        composeRule.runOnUiThread { flippedHolder.value = true }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("evaluation_bar_label").assertTextEquals("+0.35")

        composeRule.runOnUiThread { stateHolder.value = EvalState.Mate(1) }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("evaluation_bar_label").assertTextEquals("M1")

        composeRule.runOnUiThread { stateHolder.value = EvalState.Draw }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("evaluation_bar_label").assertTextEquals("½-½")

        composeRule.runOnUiThread { stateHolder.value = EvalState.Terminal(PieceColor.WHITE) }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("evaluation_bar_label").assertTextEquals("1-0")
    }
}
