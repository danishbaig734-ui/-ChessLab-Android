package com.example.chesslab

import android.app.Application
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.core.app.ApplicationProvider
import com.example.chesslab.audio.ChessSoundController
import com.example.chesslab.audio.SoundEvent
import com.example.chesslab.chess.analysis.EngineScore
import com.example.chesslab.chess.analysis.MoveClassification
import com.example.chesslab.chess.analysis.MoveClassifier
import com.example.chesslab.chess.analysis.PrincipalVariation
import com.example.chesslab.chess.analysis.cache.AnalysisCache
import com.example.chesslab.chess.analysis.stockfish.EngineProcessHandle
import com.example.chesslab.chess.analysis.stockfish.EngineProcessLauncher
import com.example.chesslab.chess.analysis.stockfish.StockfishEngineManager
import com.example.chesslab.chess.analysis.stockfish.StockfishError
import com.example.chesslab.chess.analysis.stockfish.StockfishException
import com.example.chesslab.chess.analysis.stockfish.StockfishStorageManager
import com.example.chesslab.chess.analysis.stockfish.StockfishUciEngine
import com.example.chesslab.chess.model.PieceColor
import com.example.chesslab.chess.model.Position
import com.example.chesslab.chess.model.Square
import com.example.chesslab.chess.rules.ChessRules
import com.example.chesslab.chess.rules.FenCodec
import com.example.chesslab.data.UserSettings
import com.example.chesslab.ui.components.EngineLinesPanel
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
import org.junit.Assert.assertNotNull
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

private class RedesignTestSoundController : ChessSoundController {
    override fun play(event: SoundEvent, settings: UserSettings, isNavigation: Boolean, forcePreview: Boolean) = Unit
    override fun playMoveThenTerminal(moveEvent: SoundEvent, terminalEvent: SoundEvent, settings: UserSettings, isNavigation: Boolean) = Unit
    override fun setAppInBackground(inBackground: Boolean) = Unit
    override fun stopAll() = Unit
    override fun release() = Unit
}

private class RedesignFakeEngineProcess(
    private val responder: (String) -> List<String>
) : EngineProcessHandle {
    val commands = mutableListOf<String>()
    private val queue = LinkedBlockingQueue<String>()

    @Volatile
    override var isAlive: Boolean = true

    override fun writeLine(line: String) {
        if (!isAlive) throw StockfishException(StockfishError.ProcessDied("Dead"))
        commands.add(line)
        responder(line).forEach { queue.offer(it) }
        if (line == "quit") isAlive = false
    }

    override fun readLine(timeoutMs: Long): String? =
        queue.poll(timeoutMs.coerceAtMost(50L), TimeUnit.MILLISECONDS)

    override fun terminateGracefully(timeoutMs: Long) {
        isAlive = false
    }

    override fun destroyForcibly() {
        isAlive = false
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class MoveClassificationRedesignTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val testDispatcher = StandardTestDispatcher()
    private lateinit var tempDir: File

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        tempDir = File.createTempFile("cls_redesign_", "").apply {
            delete()
            mkdirs()
        }
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        tempDir.deleteRecursively()
    }

    private fun fakeElfBytes(): ByteArray {
        val data = ByteArray(70 * 1024) { 0x42 }
        data[0] = 0x7F
        data[1] = 'E'.code.toByte()
        data[2] = 'L'.code.toByte()
        data[3] = 'F'.code.toByte()
        return data
    }

    @Test
    fun scenario1_missedMateIn1ToEqual_whenOpponentBlunderedPreviously_isMiss() {
        val label = MoveClassifier.classify(
            mover = PieceColor.WHITE,
            playedMoveUci = "e2e4",
            bestMoveBeforeUci = "d1h5",
            whiteCpBefore = MoveClassifier.toWhiteCentipawns(EngineScore.MateIn(1), PieceColor.WHITE),
            whiteCpAfter = 0,
            scoreBeforeWhitePov = EngineScore.MateIn(1),
            scoreAfterWhitePov = EngineScore.Centipawns(0),
            previousOpponentClassification = MoveClassification.BLUNDER
        )
        assertEquals(MoveClassification.MISS, label)

        val labelAfterMistake = MoveClassifier.classify(
            mover = PieceColor.BLACK,
            playedMoveUci = "a7a6",
            bestMoveBeforeUci = "d8h4",
            whiteCpBefore = MoveClassifier.toWhiteCentipawns(EngineScore.MateIn(1), PieceColor.BLACK),
            whiteCpAfter = 0,
            scoreBeforeWhitePov = EngineScore.MateIn(-1),
            scoreAfterWhitePov = EngineScore.Centipawns(0),
            previousOpponentClassification = MoveClassification.MISTAKE
        )
        assertEquals(MoveClassification.MISS, labelAfterMistake)
    }

    @Test
    fun scenario2_missedMateIn1ToEqual_whenMoverWasAlreadyWinning_isBlunder() {
        val label = MoveClassifier.classify(
            mover = PieceColor.WHITE,
            playedMoveUci = "e2e4",
            bestMoveBeforeUci = "d1h5",
            whiteCpBefore = MoveClassifier.toWhiteCentipawns(EngineScore.MateIn(1), PieceColor.WHITE),
            whiteCpAfter = 0,
            scoreBeforeWhitePov = EngineScore.MateIn(1),
            scoreAfterWhitePov = EngineScore.Centipawns(0),
            previousOpponentClassification = MoveClassification.BEST
        )
        assertEquals(MoveClassification.BLUNDER, label)
    }

    @Test
    fun scenario3_missedMateIn1StillWinningPlus14OrMateStillThere_neverBlunder() {
        // Case 3a: missed MateIn(1), left +14.0 (mover was already winning) -> INACCURACY (never BLUNDER)
        val plus14OwnWin = MoveClassifier.classify(
            mover = PieceColor.WHITE,
            playedMoveUci = "a2a3",
            bestMoveBeforeUci = "d1h5",
            whiteCpBefore = MoveClassifier.toWhiteCentipawns(EngineScore.MateIn(1), PieceColor.WHITE),
            whiteCpAfter = 1400,
            scoreBeforeWhitePov = EngineScore.MateIn(1),
            scoreAfterWhitePov = EngineScore.Centipawns(1400),
            previousOpponentClassification = MoveClassification.BEST
        )
        assertEquals(MoveClassification.INACCURACY, plus14OwnWin)

        // Case 3b: missed MateIn(1), left +14.0 (after opponent blunder) -> MISS (never BLUNDER)
        val plus14OppBlunder = MoveClassifier.classify(
            mover = PieceColor.WHITE,
            playedMoveUci = "a2a3",
            bestMoveBeforeUci = "d1h5",
            whiteCpBefore = MoveClassifier.toWhiteCentipawns(EngineScore.MateIn(1), PieceColor.WHITE),
            whiteCpAfter = 1400,
            scoreBeforeWhitePov = EngineScore.MateIn(1),
            scoreAfterWhitePov = EngineScore.Centipawns(1400),
            previousOpponentClassification = MoveClassification.BLUNDER
        )
        assertEquals(MoveClassification.MISS, plus14OppBlunder)

        // Case 3c: MateIn(1) -> MateIn(3) non-PV1 (mate still forced!) -> EXCELLENT (BEST only if PV1)
        val mateStillThere = MoveClassifier.classify(
            mover = PieceColor.WHITE,
            playedMoveUci = "d1g4",
            bestMoveBeforeUci = "d1h5",
            whiteCpBefore = MoveClassifier.toWhiteCentipawns(EngineScore.MateIn(1), PieceColor.WHITE),
            whiteCpAfter = MoveClassifier.toWhiteCentipawns(EngineScore.MateIn(3), PieceColor.WHITE),
            scoreBeforeWhitePov = EngineScore.MateIn(1),
            scoreAfterWhitePov = EngineScore.MateIn(3),
            previousOpponentClassification = MoveClassification.BEST
        )
        assertEquals(MoveClassification.EXCELLENT, mateStillThere)
    }

    @Test
    fun scenario4_hangingQueenMaterialLoss_isBlunder() {
        val label = MoveClassifier.classify(
            mover = PieceColor.WHITE,
            playedMoveUci = "d1h5",
            bestMoveBeforeUci = "g1f3",
            whiteCpBefore = 40,
            whiteCpAfter = -850,
            scoreBeforeWhitePov = EngineScore.Centipawns(40),
            scoreAfterWhitePov = EngineScore.Centipawns(-850),
            previousOpponentClassification = MoveClassification.GOOD,
            netMaterialLossCp = 900
        )
        assertEquals(MoveClassification.BLUNDER, label)
    }

    @Test
    fun scenario5_allowingForcedMate_isBlunder() {
        val label = MoveClassifier.classify(
            mover = PieceColor.WHITE,
            playedMoveUci = "g2g4",
            bestMoveBeforeUci = "e2e4",
            whiteCpBefore = -80,
            whiteCpAfter = MoveClassifier.toWhiteCentipawns(EngineScore.MateIn(1), PieceColor.BLACK),
            scoreBeforeWhitePov = EngineScore.Centipawns(-80),
            scoreAfterWhitePov = EngineScore.MateIn(-1),
            previousOpponentClassification = MoveClassification.BEST,
            netMaterialLossCp = 0
        )
        assertEquals(MoveClassification.BLUNDER, label)
    }

    @Test
    fun scenario6_quietPositionalEvalDropWithNoMaterialLossOrMate_cappedAtMistake() {
        // ep(60) = 0.555, ep(-240) = 0.292 -> wpLoss = 0.263 > 0.20,
        // but epBefore < 0.70, netMaterialLossCp == 0, and no forced mate -> capped at MISTAKE!
        val label = MoveClassifier.classify(
            mover = PieceColor.WHITE,
            playedMoveUci = "a2a3",
            bestMoveBeforeUci = "d2d4",
            whiteCpBefore = 60,
            whiteCpAfter = -240,
            scoreBeforeWhitePov = EngineScore.Centipawns(60),
            scoreAfterWhitePov = EngineScore.Centipawns(-240),
            previousOpponentClassification = MoveClassification.BEST,
            netMaterialLossCp = 0
        )
        assertEquals(MoveClassification.MISTAKE, label)
    }

    @Test
    fun scenario7_multiPv3ParsedCachedPropagatedAndDisplayedInUi() = runTest(testDispatcher) {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val nativeLibDir = File(tempDir, "lib_pv3").apply { mkdirs() }
        File(nativeLibDir, "libstockfish.so").writeBytes(fakeElfBytes())
        val dbFile = File(tempDir, "pv3_cache.db")
        val cache = AnalysisCache.createForTesting(dbFile, app, ioDispatcher = testDispatcher)

        val commandsObserved = mutableListOf<String>()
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
                    var currentFen = ""
                    RedesignFakeEngineProcess { cmd ->
                        commandsObserved.add(cmd)
                        when {
                            cmd == "uci" -> listOf("uciok")
                            cmd == "isready" -> listOf("readyok")
                            cmd.startsWith("position fen ") -> {
                                currentFen = cmd.removePrefix("position fen ").trim()
                                emptyList()
                            }
                            cmd.startsWith("go ") -> {
                                val stmWhite = currentFen.split(" ").getOrNull(1) == "w"
                                if (stmWhite) {
                                    listOf(
                                        "info depth 12 multipv 1 score cp 35 nodes 1000 pv e2e4 e7e5 g1f3",
                                        "info depth 12 multipv 2 score cp 28 nodes 1000 pv d2d4 d7d5 c2c4",
                                        "info depth 12 multipv 3 score cp 18 nodes 1000 pv c2c4 e7e5 b1c3",
                                        "bestmove e2e4"
                                    )
                                } else {
                                    listOf(
                                        "info depth 12 multipv 1 score cp -30 nodes 1000 pv e7e5 g1f3 b1c3",
                                        "info depth 12 multipv 2 score cp -22 nodes 1000 pv c7c5 g1f3 d7d6",
                                        "info depth 12 multipv 3 score cp -10 nodes 1000 pv e7e6 d2d4 d7d5",
                                        "bestmove e7e5"
                                    )
                                }
                            }
                            else -> emptyList()
                        }
                    }
                },
                ioDispatcher = testDispatcher
            ),
            analysisCache = cache
        )

        val vm = ChessLabViewModel(app).apply {
            parseDispatcher = testDispatcher
            analysisDispatcher = testDispatcher
            soundController = RedesignTestSoundController()
            attachAnalysisCache(cache)
            attachStockfishManager(manager)
        }
        // Checkmate game at the end (Fool's mate) to also verify terminal checkmate move has non-null label!
        vm.importPgnText("1. f3 e5 2. g4 Qh4# 0-1")
        advanceUntilIdle()
        vm.analyzeGame()
        advanceUntilIdle()

        assertTrue(
            "Expected Stockfish to be configured with MultiPV 3, got $commandsObserved",
            commandsObserved.any { it == "setoption name MultiPV value 3" }
        )

        // All 4 plies including terminal Qh4# must have non-null classifications
        val state = vm.uiState.value
        assertEquals(4, state.moveClassifications.size)
        assertNotNull("Terminal checkmate move must produce a non-null label", state.moveClassifications[4])

        // Verify MultiPV 3 lines are stored on starting position (ply 0) and rendered in EngineLinesPanel
        vm.goToMainlinePly(0)
        advanceUntilIdle()
        val pvs = vm.uiState.value.currentPrincipalVariations
        assertEquals(3, pvs.size)
        assertEquals(listOf("e4", "e5", "Nf3"), pvs[0].sanMoves)
        assertEquals(listOf("d4", "d5", "c4"), pvs[1].sanMoves)
        assertEquals(listOf("c4", "e5", "Nc3"), pvs[2].sanMoves)

        composeRule.setContent {
            ChessLabTheme {
                EngineLinesPanel(
                    position = Position.STARTING,
                    principalVariations = pvs
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("engine_lines_panel").assertIsDisplayed()
        composeRule.onNodeWithTag("engine_pv_row_1").assertIsDisplayed()
        composeRule.onNodeWithTag("engine_pv_row_2").assertIsDisplayed()
        composeRule.onNodeWithTag("engine_pv_row_3").assertIsDisplayed()
        composeRule.onNodeWithTag("engine_pv_score_1").assertTextContains("+0.4", substring = true)
        composeRule.onNodeWithTag("engine_pv_moves_1").assertTextContains("1. e4 e5 2. Nf3", substring = true)
        composeRule.onNodeWithTag("engine_pv_moves_2").assertTextContains("1. d4 d5 2. c4", substring = true)
        composeRule.onNodeWithTag("engine_pv_moves_3").assertTextContains("1. c4 e5 2. Nc3", substring = true)

        cache.closeForTesting()
    }

    @Test
    fun scenario8_equalMiddlegame100CpDrop_classifiedByExpectedPointsNotRawCp() {
        // 0 cp -> -100 cp: ep(0)=0.50, ep(-100)=0.409 -> wpLoss=0.091 (0.05 < 0.091 <= 0.10) -> INACCURACY
        val hundredCpDrop = MoveClassifier.classify(
            mover = PieceColor.WHITE,
            playedMoveUci = "a2a3",
            bestMoveBeforeUci = "d2d4",
            whiteCpBefore = 0,
            whiteCpAfter = -100,
            previousOpponentClassification = MoveClassification.BEST
        )
        assertEquals(MoveClassification.INACCURACY, hundredCpDrop)

        // 0 cp -> -125 cp: ep(0)=0.50, ep(-125)=0.387 -> wpLoss=0.113 (0.10 < 0.113 <= 0.20) -> MISTAKE
        val largerDrop = MoveClassifier.classify(
            mover = PieceColor.WHITE,
            playedMoveUci = "a2a3",
            bestMoveBeforeUci = "d2d4",
            whiteCpBefore = 0,
            whiteCpAfter = -125,
            previousOpponentClassification = MoveClassification.BEST
        )
        assertEquals(MoveClassification.MISTAKE, largerDrop)
    }

    @Test
    fun scenario9_drawnEndgameCriticalPawnLoss_isBlunder() {
        // K+P endgame: 0 cp (wpBefore ~ 0.50) -> -300 cp (wpAfter ~ 0.25) with 100 cp pawn loss -> BLUNDER
        val endgamePos = FenCodec.decode("4k3/8/8/4p3/4P3/8/8/4K3 w - - 0 40").getOrThrow()
        val label = MoveClassifier.classify(
            mover = PieceColor.WHITE,
            playedMoveUci = "e1d1",
            bestMoveBeforeUci = "e1e2",
            whiteCpBefore = 0,
            whiteCpAfter = -300,
            positionBefore = endgamePos,
            scoreBeforeWhitePov = EngineScore.Centipawns(0),
            scoreAfterWhitePov = EngineScore.Centipawns(-300),
            previousOpponentClassification = MoveClassification.BEST,
            netMaterialLossCp = 100
        )
        assertEquals(MoveClassification.BLUNDER, label)
    }

    @Test
    fun scenario10_winningPlus9AndAlreadyLosingMinus8ToMinus9_neverMistakeOrBlunder() {
        // +9 position, lose a pawn (+900 -> +800, or ~0.99 -> ~0.98) -> EXCELLENT/GOOD/BEST, never MISTAKE/BLUNDER
        val plus9Drop = MoveClassifier.classify(
            mover = PieceColor.WHITE,
            playedMoveUci = "a2a3",
            bestMoveBeforeUci = "d2d4",
            whiteCpBefore = 1200,
            whiteCpAfter = 1060,
            previousOpponentClassification = MoveClassification.BEST,
            netMaterialLossCp = 100
        )
        assertTrue(
            "Losing a pawn at +9/+12 should be BEST/EXCELLENT/GOOD, got $plus9Drop",
            plus9Drop == MoveClassification.BEST ||
                plus9Drop == MoveClassification.EXCELLENT ||
                plus9Drop == MoveClassification.GOOD
        )

        // Already losing (-8 -> -9): ep(-800)=0.050, ep(-900)=0.035 -> wpLoss=0.015 -> EXCELLENT/GOOD, never Mistake/Blunder
        val alreadyLosing = MoveClassifier.classify(
            mover = PieceColor.WHITE,
            playedMoveUci = "a2a3",
            bestMoveBeforeUci = "g1f3",
            whiteCpBefore = -800,
            whiteCpAfter = -900,
            previousOpponentClassification = MoveClassification.BEST,
            netMaterialLossCp = 100
        )
        assertTrue(
            "Dropping from -8 to -9 should not be MISTAKE/BLUNDER, got $alreadyLosing",
            alreadyLosing == MoveClassification.BEST ||
                alreadyLosing == MoveClassification.EXCELLENT ||
                alreadyLosing == MoveClassification.GOOD ||
                alreadyLosing == MoveClassification.INACCURACY
        )
    }

    @Test
    fun scenario11_missedForkInEqualPositionLeavingEqual_notMissAtMostInaccuracy() {
        // Equal position (epBefore ~0.58 < 0.70), missed fork/skewer leaving equal 0 cp (epAfter = 0.50)
        // wpLoss ~ 0.08 -> INACCURACY, never MISS!
        val label = MoveClassifier.classify(
            mover = PieceColor.WHITE,
            playedMoveUci = "a2a3",
            bestMoveBeforeUci = "c3d5",
            whiteCpBefore = 85,
            whiteCpAfter = 0,
            secondBestWhiteCpBefore = 0,
            scoreBeforeWhitePov = EngineScore.Centipawns(85),
            scoreAfterWhitePov = EngineScore.Centipawns(0),
            previousOpponentClassification = MoveClassification.MISTAKE
        )
        assertEquals(MoveClassification.INACCURACY, label)
    }

    @Test
    fun scenario12_opponentBlunderedWinningEdgeStillWinningAfterMove_notMiss() {
        // Opponent blundered leaving mover +4.7 (epBefore = 0.85), mover plays move leaving +2.7 (epAfter = 0.73)
        // Because epAfter >= 0.50 and no forced mate lost, MISS must NOT fire -> MISTAKE (wpLoss = 0.12)
        val label = MoveClassifier.classify(
            mover = PieceColor.WHITE,
            playedMoveUci = "a2a3",
            bestMoveBeforeUci = "d2d4",
            whiteCpBefore = 470,
            whiteCpAfter = 270,
            scoreBeforeWhitePov = EngineScore.Centipawns(470),
            scoreAfterWhitePov = EngineScore.Centipawns(270),
            previousOpponentClassification = MoveClassification.BLUNDER
        )
        assertEquals(MoveClassification.MISTAKE, label)
    }

    @Test
    fun scenario13_recapturedPieceInBestReply_doesNotTriggerMaterialBlunder() = runTest(testDispatcher) {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val nativeLibDir = File(tempDir, "lib_recapture").apply { mkdirs() }
        File(nativeLibDir, "libstockfish.so").writeBytes(fakeElfBytes())
        val storage = StockfishStorageManager(
            context = app,
            nativeLibDirProvider = { nativeLibDir.absolutePath },
            supportedAbisProvider = { listOf("arm64-v8a") },
            ioDispatcher = testDispatcher
        )

        // Position: White queen on d1, bishop on c4; Black queen on d8, bishop on f5? Use simple trade:
        // White plays Nxd5 (takes pawn? No: Black knight on d5, White knight on f3? Say White bishop f1b5xd7, Black Nxd7).
        // Let's take position where White plays Bxf7+? Better: White has Knight c3, Black has Knight d5, Pawn c6;
        // White plays Nxd5 (c3d5, wins knight temporarily +320), Black replies ...cxd5 (c6d5, recaptures knight -320).
        // Eval drops quietly by 240 cp (positional loss: wpLoss > 0.20) with 0 net material loss after ...cxd5!
        val posBefore = FenCodec.decode("4k3/8/2p5/3n4/8/2N5/8/4K3 w - - 0 1").getOrThrow()
        val moveNxd5 = ChessRules.legalMoves(posBefore).first { it.uci == "c3d5" }
        val posAfter = ChessRules.applyMove(posBefore, moveNxd5).getOrThrow().position

        val manager = StockfishEngineManager(
            storageManager = storage,
            uciEngine = StockfishUciEngine(
                launcher = EngineProcessLauncher { _, _ ->
                    var currentFen = ""
                    RedesignFakeEngineProcess { cmd ->
                        when {
                            cmd == "uci" -> listOf("uciok")
                            cmd == "isready" -> listOf("readyok")
                            cmd.startsWith("position fen ") -> {
                                currentFen = cmd.removePrefix("position fen ").trim()
                                emptyList()
                            }
                            cmd.startsWith("go ") -> {
                                val stmWhite = currentFen.split(" ").getOrNull(1) == "w"
                                if (stmWhite) {
                                    listOf(
                                        "info depth 12 multipv 1 score cp 60 nodes 500 pv e1d2",
                                        "info depth 12 multipv 2 score cp 40 nodes 500 pv e1e2",
                                        "info depth 12 multipv 3 score cp 20 nodes 500 pv c3e4",
                                        "bestmove e1d2"
                                    )
                                } else {
                                    // Black's best reply is ...cxd5 (recapturing knight on d5), eval = +240 for Black (-240 White)
                                    listOf(
                                        "info depth 12 multipv 1 score cp 240 nodes 500 pv c6d5 e1d2",
                                        "info depth 12 multipv 2 score cp 100 nodes 500 pv e8d7",
                                        "info depth 12 multipv 3 score cp 80 nodes 500 pv e8e7",
                                        "bestmove c6d5"
                                    )
                                }
                            }
                            else -> emptyList()
                        }
                    }
                },
                ioDispatcher = testDispatcher
            )
        )

        val result = manager.evaluateMove(
            positionBefore = posBefore,
            positionAfter = posAfter,
            playedMoveUci = "c3d5",
            mover = PieceColor.WHITE,
            legalMovesBeforeCount = ChessRules.legalMoves(posBefore).size,
            plyNumber = 25,
            previousOpponentClassification = MoveClassification.BEST
        ).getOrThrow()

        // Wait: Nxd5 traded N for N (0 net material loss after ...cxd5!), so even though wpLoss = 0.26 > 0.20,
        // material guard sees 0 net loss after ...cxd5 and caps at MISTAKE (not BLUNDER).
        assertEquals(MoveClassification.MISTAKE, result.classification)
    }

    @Test
    fun scenario14_bestExcellentGoodAndAllMiddleTiers_thresholdsTiesAndNormalization() {
        // 1. PV1 in equal position -> BEST
        assertEquals(
            MoveClassification.BEST,
            MoveClassifier.classify(
                mover = PieceColor.WHITE,
                playedMoveUci = "e2e4",
                bestMoveBeforeUci = "e2e4",
                whiteCpBefore = 15,
                whiteCpAfter = 15
            )
        )

        // 2. PV2 (and PV3) tied within 1 cp of PV1 -> BEST
        assertEquals(
            MoveClassification.BEST,
            MoveClassifier.classify(
                mover = PieceColor.WHITE,
                playedMoveUci = "d2d4",
                bestMoveBeforeUci = "e2e4",
                secondBestMoveBeforeUci = "d2d4",
                whiteCpBefore = 25,
                whiteCpAfter = 24,
                secondBestWhiteCpBefore = 24
            )
        )
        assertEquals(
            MoveClassification.BEST,
            MoveClassifier.classify(
                mover = PieceColor.WHITE,
                playedMoveUci = "c2c4",
                bestMoveBeforeUci = "e2e4",
                thirdBestMoveBeforeUci = "c2c4",
                whiteCpBefore = 25,
                whiteCpAfter = 24,
                thirdBestWhiteCpBefore = 24
            )
        )

        // Non-PV1, non-tied move with wpLoss == 0 -> EXCELLENT (NOT BEST)
        assertEquals(
            MoveClassification.EXCELLENT,
            MoveClassifier.classify(
                mover = PieceColor.WHITE,
                playedMoveUci = "g1f3",
                bestMoveBeforeUci = "e2e4",
                secondBestMoveBeforeUci = "d2d4",
                whiteCpBefore = 25,
                whiteCpAfter = 25,
                secondBestWhiteCpBefore = 20
            )
        )

        // 3. wpLoss ~ 0.01 (0 -> -11 cp -> wpLoss=0.0101) -> EXCELLENT
        assertEquals(
            MoveClassification.EXCELLENT,
            MoveClassifier.classify(
                mover = PieceColor.WHITE,
                playedMoveUci = "a2a3",
                bestMoveBeforeUci = "e2e4",
                whiteCpBefore = 0,
                whiteCpAfter = -11
            )
        )

        // 4. wpLoss ~ 0.03 (0 -> -33 cp -> wpLoss=0.0303) -> GOOD
        assertEquals(
            MoveClassification.GOOD,
            MoveClassifier.classify(
                mover = PieceColor.WHITE,
                playedMoveUci = "a2a3",
                bestMoveBeforeUci = "e2e4",
                whiteCpBefore = 0,
                whiteCpAfter = -33
            )
        )

        // 5. wpLoss ~ 0.07 (0 -> -77 cp -> wpLoss=0.0704) -> INACCURACY
        assertEquals(
            MoveClassification.INACCURACY,
            MoveClassifier.classify(
                mover = PieceColor.WHITE,
                playedMoveUci = "a2a3",
                bestMoveBeforeUci = "e2e4",
                whiteCpBefore = 0,
                whiteCpAfter = -77
            )
        )

        // 6. wpLoss ~ 0.15 (0 -> -168 cp -> wpLoss=0.1498) -> MISTAKE
        assertEquals(
            MoveClassification.MISTAKE,
            MoveClassifier.classify(
                mover = PieceColor.WHITE,
                playedMoveUci = "a2a3",
                bestMoveBeforeUci = "e2e4",
                whiteCpBefore = 0,
                whiteCpAfter = -168
            )
        )

        // 7. wpLoss ~ 0.30 (0 -> -380 cp -> wpLoss=0.302) with material loss -> BLUNDER
        assertEquals(
            MoveClassification.BLUNDER,
            MoveClassifier.classify(
                mover = PieceColor.WHITE,
                playedMoveUci = "d1h5",
                bestMoveBeforeUci = "e2e4",
                whiteCpBefore = 0,
                whiteCpAfter = -380,
                netMaterialLossCp = 320
            )
        )

        // 8. Mate-in-1 played -> BEST
        assertEquals(
            MoveClassification.BEST,
            MoveClassifier.classify(
                mover = PieceColor.WHITE,
                playedMoveUci = "d1h5",
                bestMoveBeforeUci = "d1h5",
                whiteCpBefore = MoveClassifier.toWhiteCentipawns(EngineScore.MateIn(1), PieceColor.WHITE),
                whiteCpAfter = MoveClassifier.toWhiteCentipawns(EngineScore.MateIn(0), PieceColor.BLACK),
                scoreBeforeWhitePov = EngineScore.MateIn(1),
                scoreAfterWhitePov = EngineScore.MateIn(0)
            )
        )

        // 9. Castling (e1h1/e1g1, e8h8/e8g8) and promotion (e7e8Q/e7e8q) normalization
        assertEquals("e1g1", MoveClassifier.normalizeUci("e1h1"))
        assertEquals("e8g8", MoveClassifier.normalizeUci(" E8H8 "))
        assertEquals("e7e8q", MoveClassifier.normalizeUci(" E7E8Q "))

        val whiteCastlingPos = FenCodec.decode("4k3/8/8/8/8/8/8/4K2R w K - 0 1").getOrThrow()
        assertEquals(
            MoveClassification.BEST,
            MoveClassifier.classify(
                mover = PieceColor.WHITE,
                playedMoveUci = "e1g1",
                bestMoveBeforeUci = "e1h1",
                whiteCpBefore = 300,
                whiteCpAfter = 300,
                positionBefore = whiteCastlingPos,
                isBookMove = false
            )
        )
        assertEquals(
            MoveClassification.BEST,
            MoveClassifier.classify(
                mover = PieceColor.WHITE,
                playedMoveUci = " e7e8Q ",
                bestMoveBeforeUci = "e7e8q",
                whiteCpBefore = 500,
                whiteCpAfter = 500
            )
        )

        // Completely lost position (wpBefore ~ 0): tiny wpLoss -> normal BEST / EXCELLENT / GOOD
        assertEquals(
            MoveClassification.BEST,
            MoveClassifier.classify(
                mover = PieceColor.WHITE,
                playedMoveUci = "e1d2",
                bestMoveBeforeUci = "e1d2",
                whiteCpBefore = -1200,
                whiteCpAfter = -1250
            )
        )
        assertEquals(
            MoveClassification.EXCELLENT,
            MoveClassifier.classify(
                mover = PieceColor.WHITE,
                playedMoveUci = "e1f1",
                bestMoveBeforeUci = "e1d2",
                whiteCpBefore = -1200,
                whiteCpAfter = -1250
            )
        )
    }

    @Test
    fun scenario15_engineManager_pv2TieWithin1CpIsBest_andUsesPv1LineNotArbitrary() = runTest(testDispatcher) {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val nativeLibDir = File(tempDir, "lib_pv2_tie").apply { mkdirs() }
        File(nativeLibDir, "libstockfish.so").writeBytes(fakeElfBytes())
        val storage = StockfishStorageManager(
            context = app,
            nativeLibDirProvider = { nativeLibDir.absolutePath },
            supportedAbisProvider = { listOf("arm64-v8a") },
            ioDispatcher = testDispatcher
        )

        val posBefore = Position.STARTING
        val moveD4 = ChessRules.legalMoves(posBefore).first { it.uci == "d2d4" }
        val posAfter = ChessRules.applyMove(posBefore, moveD4).getOrThrow().position

        val manager = StockfishEngineManager(
            storageManager = storage,
            uciEngine = StockfishUciEngine(
                launcher = EngineProcessLauncher { _, _ ->
                    var currentFen = ""
                    RedesignFakeEngineProcess { cmd ->
                        when {
                            cmd == "uci" -> listOf("uciok")
                            cmd == "isready" -> listOf("readyok")
                            cmd.startsWith("position fen ") -> {
                                currentFen = cmd.removePrefix("position fen ").trim()
                                emptyList()
                            }
                            cmd.startsWith("go ") -> {
                                val stmWhite = currentFen.split(" ").getOrNull(1) == "w"
                                if (stmWhite) {
                                    listOf(
                                        "info depth 12 multipv 1 score cp 28 nodes 500 pv e2e4 e7e5",
                                        "info depth 12 multipv 2 score cp 27 nodes 500 pv d2d4 d7d5",
                                        "info depth 12 multipv 3 score cp 12 nodes 500 pv c2c4 e7e5",
                                        "bestmove e2e4"
                                    )
                                } else {
                                    listOf(
                                        "info depth 12 multipv 1 score cp -27 nodes 500 pv d7d5 d2d4",
                                        "info depth 12 multipv 2 score cp -20 nodes 500 pv g8f6 c2c4",
                                        "info depth 3 multipv 3 score cp -15 nodes 500 pv e7e6",
                                        "bestmove d7d5"
                                    )
                                }
                            }
                            else -> emptyList()
                        }
                    }
                },
                ioDispatcher = testDispatcher
            )
        )

        // Playing PV2 (d2d4) scored 27 cp vs PV1 (e2e4) 28 cp (within 1 cp tie) -> BEST (skip book check via plyNumber=30)
        val res = manager.evaluateMove(
            positionBefore = posBefore,
            positionAfter = posAfter,
            playedMoveUci = "d2d4",
            mover = PieceColor.WHITE,
            legalMovesBeforeCount = 20,
            plyNumber = 30
        ).getOrThrow()

        assertEquals(MoveClassification.BEST, res.classification)
    }

    @Test
    fun scenario16_24MoveTestGame_producesBestExcellentGoodBookInaccuracyMistakeBlunderAndNoUnlabeled() = runTest(testDispatcher) {
        val app = ApplicationProvider.getApplicationContext<Application>()
        com.example.chesslab.chess.analysis.OpeningBook.initialize(app, testDispatcher)
        val nativeLibDir = File(tempDir, "lib_24game").apply { mkdirs() }
        File(nativeLibDir, "libstockfish.so").writeBytes(fakeElfBytes())
        val dbFile = File(tempDir, "game24_cache.db")
        val cache = AnalysisCache.createForTesting(dbFile, app, ioDispatcher = testDispatcher)

        // 24-move (48-ply) legal game
        val pgn24 = """
            [Event "Classification Distribution Verification"]
            [White "Alpha"]
            [Black "Beta"]
            [Result "*"]

            1. e4 e5 2. Nf3 Nc6 3. Bb5 a6 4. Ba4 Nf6 5. O-O Be7 6. Re1 b5 7. Bb3 d6 8. c3 O-O
            9. h3 Nb8 10. d4 Nbd7 11. Nbd2 Bb7 12. Bc2 Re8 13. Nf1 Bf8 14. Ng3 g6 15. a4 c5
            16. d5 c4 17. Bg5 h6 18. Be3 Nc5 19. Qd2 Kh7 20. Ra2 Bg7 21. Rea1 Qc7 22. Nh2 Reb8
            23. Ng4 Nxg4 24. hxg4 Bc8 *
        """.trimIndent()
        val parsed = (com.example.chesslab.chess.pgn.PgnParser.parse(pgn24)
            as com.example.chesslab.chess.model.PgnImportResult.Success).games.first()

        // Map each position FEN -> (evalWhiteCp, bestUci, pv2Uci, pv2WhiteCp) so all quality tiers occur naturally
        val evalByNormFen = mutableMapOf<String, Int>()
        val pv1ByNormFen = mutableMapOf<String, String>()
        val pv2ByNormFen = mutableMapOf<String, Pair<String, Int>>()

        // Scripted White-POV eval trajectory across plies 0..48:
        // Plies 1..8 mostly in opening book -> BOOK
        // Remaining plies include: PV1 -> BEST, wpLoss~0.01 -> EXCELLENT, wpLoss~0.03 -> GOOD,
        // wpLoss~0.07 -> INACCURACY, wpLoss~0.15 -> MISTAKE, and a material blunder on ply 45 (Nxg4? / recapture)
        val whiteCpTrajectory = IntArray(49) { 20 }
        whiteCpTrajectory[17] = 20   // ply 17 W best -> BEST
        whiteCpTrajectory[18] = 20   // ply 18 B best -> BEST
        whiteCpTrajectory[19] = 9    // ply 19 W (-11cp, wpLoss~0.010) -> EXCELLENT
        whiteCpTrajectory[20] = 9    // ply 20 B best -> BEST
        whiteCpTrajectory[21] = -24  // ply 21 W (+9 -> -24, wpLoss~0.030) -> GOOD
        whiteCpTrajectory[22] = 9    // ply 22 B (+24 -> -9 for Black, wpLoss~0.030) -> GOOD
        whiteCpTrajectory[23] = -68  // ply 23 W (+9 -> -68, wpLoss~0.070) -> INACCURACY
        whiteCpTrajectory[24] = -68  // ply 24 B best -> BEST
        whiteCpTrajectory[25] = -240 // ply 25 W (-68 -> -240, wpLoss~0.146) -> MISTAKE
        for (p in 26..44) whiteCpTrajectory[p] = -240
        // Simulate ply 45 (23. Ng4): White hangs knight to 23... f6g4 (-240 -> -580, wpLoss~0.220, netMaterialLoss=320) -> BLUNDER
        whiteCpTrajectory[44] = 50
        whiteCpTrajectory[45] = -320
        whiteCpTrajectory[46] = -320
        whiteCpTrajectory[47] = -320
        whiteCpTrajectory[48] = -320

        var walkPos = parsed.initialPosition
        for (ply in 0..48) {
            val norm = FenCodec.toNormalizedPositionKey(walkPos)
            evalByNormFen[norm] = whiteCpTrajectory[ply]
            if (ply < parsed.moves.size) {
                val nextGm = parsed.moves[ply]
                val nextMoveUci = nextGm.move.uci
                val legal = ChessRules.legalMoves(walkPos)
                val otherMove = legal.firstOrNull { it.uci != nextMoveUci }?.uci ?: nextMoveUci
                // Plies 19, 21, 22, 23, 25, 45 use another move as PV1 so they hit EXCELLENT/GOOD/INACCURACY/MISTAKE/BLUNDER
                val nonBestPlies = setOf(19, 21, 22, 23, 25, 45)
                val pv1 = if (nextGm.ply in nonBestPlies) otherMove else nextMoveUci
                pv1ByNormFen[norm] = pv1
                pv2ByNormFen[norm] = nextMoveUci to (whiteCpTrajectory[ply] - 20)
                walkPos = nextGm.resultingPosition
            } else {
                pv1ByNormFen[norm] = "c8e6"
                pv2ByNormFen[norm] = "b8c6" to (whiteCpTrajectory[ply] - 10)
            }
        }
        // For position after ply 45 (before 23... Nxg4), ensure PV1 captures White's g4 knight (f6g4) so netMaterialLossCp >= 320!
        val afterPly45Norm = FenCodec.toNormalizedPositionKey(parsed.moves[44].resultingPosition)
        pv1ByNormFen[afterPly45Norm] = "f6g4"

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
                    var currentFen = ""
                    RedesignFakeEngineProcess { cmd ->
                        when {
                            cmd == "uci" -> listOf("uciok")
                            cmd == "isready" -> listOf("readyok")
                            cmd.startsWith("position fen ") -> {
                                currentFen = cmd.removePrefix("position fen ").trim()
                                emptyList()
                            }
                            cmd.startsWith("go ") -> {
                                val pos = FenCodec.decode(currentFen).getOrThrow()
                                val norm = FenCodec.toNormalizedPositionKey(pos)
                                val stmWhite = pos.sideToMove == PieceColor.WHITE
                                val whiteCp = evalByNormFen[norm] ?: 20
                                val stmCp = if (stmWhite) whiteCp else -whiteCp
                                val pv1 = pv1ByNormFen[norm] ?: "e2e4"
                                val (pv2Move, pv2WhiteCp) = pv2ByNormFen[norm] ?: (pv1 to whiteCp - 15)
                                val pv2StmCp = if (stmWhite) pv2WhiteCp else -pv2WhiteCp
                                listOf(
                                    "info depth 12 multipv 1 score cp $stmCp nodes 500 pv $pv1",
                                    "info depth 12 multipv 2 score cp $pv2StmCp nodes 500 pv $pv2Move",
                                    "info depth 12 multipv 3 score cp ${stmCp - 30} nodes 500 pv $pv1",
                                    "bestmove $pv1"
                                )
                            }
                            else -> emptyList()
                        }
                    }
                },
                ioDispatcher = testDispatcher
            ),
            analysisCache = cache
        )

        val vm = ChessLabViewModel(app).apply {
            parseDispatcher = testDispatcher
            analysisDispatcher = testDispatcher
            soundController = RedesignTestSoundController()
            attachAnalysisCache(cache)
            attachStockfishManager(manager)
        }
        vm.importPgnText(pgn24)
        advanceUntilIdle()
        vm.analyzeGame()
        advanceUntilIdle()

        val clsMap = vm.uiState.value.moveClassifications
        assertEquals(48, clsMap.size)
        for (ply in 1..48) {
            assertNotNull("Expected non-null label at ply $ply", clsMap[ply])
        }
        val counts = clsMap.values.groupingBy { it }.eachCount()
        assertTrue("Expected BEST moves in 24-move game, counts=$counts", (counts[MoveClassification.BEST] ?: 0) > 0)
        assertTrue("Expected EXCELLENT moves in 24-move game, counts=$counts", (counts[MoveClassification.EXCELLENT] ?: 0) > 0)
        assertTrue("Expected GOOD moves in 24-move game, counts=$counts", (counts[MoveClassification.GOOD] ?: 0) > 0)
        assertTrue("Expected BOOK moves in 24-move game, counts=$counts", (counts[MoveClassification.BOOK] ?: 0) > 0)
        assertTrue("Expected INACCURACY moves in 24-move game, counts=$counts", (counts[MoveClassification.INACCURACY] ?: 0) > 0)
        assertTrue("Expected MISTAKE moves in 24-move game, counts=$counts", (counts[MoveClassification.MISTAKE] ?: 0) > 0)
        assertTrue("Expected BLUNDER moves in 24-move game, counts=$counts", (counts[MoveClassification.BLUNDER] ?: 0) > 0)

        cache.closeForTesting()
    }

    @Test
    fun scenario17_seeComputesLeastValuableAttackerXraysPinsAndPromotionsAccurately() {
        // 1. Undefended Queen sacrifice on h7 (only Kg8 attacks): see(after, h7) == -900, netGain == -800
        val sacPosBefore = FenCodec.decode("6k1/7p/8/8/8/8/8/4K2Q w - - 0 1").getOrThrow()
        val sacMove = ChessRules.legalMoves(sacPosBefore).first { it.uci == "h1h7" }
        val sacPosAfter = ChessRules.applyMove(sacPosBefore, sacMove).getOrThrow().position
        assertEquals(-900, MoveClassifier.see(sacPosAfter.toFen(), Square.parse("h7")!!))
        assertEquals(-800, MoveClassifier.seeMoveNetGain(sacPosBefore, "h1h7"))

        // 2. Defended Queen capture on h7 (White Bd3 defends h7, Black Kg8 cannot capture legally): netGain == +100
        val defendedBefore = FenCodec.decode("6k1/7p/8/8/8/3B4/8/4K2Q w - - 0 1").getOrThrow()
        val defendedAfter = ChessRules.applyMove(
            defendedBefore,
            ChessRules.legalMoves(defendedBefore).first { it.uci == "h1h7" }
        ).getOrThrow().position
        assertEquals(0, MoveClassifier.see(defendedAfter.toFen(), Square.parse("h7")!!))
        assertEquals(100, MoveClassifier.seeMoveNetGain(defendedBefore, "h1h7"))

        // 3. X-ray battery: White Rd2 captures Nd5 (320); Black c6 pawn recaptures Rd2 (500);
        // White Rd1 (discovered behind Rd2) recaptures c6 pawn on d5 (+100). Net gain = 320 - 500 + 100 = -80.
        val xrayBefore = FenCodec.decode("4k3/8/2p5/3n4/8/8/3R4/3RK3 w - - 0 1").getOrThrow()
        val xrayGain = MoveClassifier.seeMoveNetGain(xrayBefore, "d2d5")
        assertEquals(-80, xrayGain)

        // 4. Pinned attacker is excluded: Black Nc6 is pinned to Ke8 by White Bb5, so White Qd5 is safe!
        val pinnedBefore = FenCodec.decode("4k3/8/2n5/1B6/8/8/8/3QK3 w - - 0 1").getOrThrow()
        assertEquals(0, MoveClassifier.seeMoveNetGain(pinnedBefore, "d1d5"))
    }

    @Test
    fun scenario18_brilliantRules_classicalSacrificeExclusionsAndOnlyMoveSwitchToGreat() {
        // 1. Classical Queen sacrifice Bxh7+ / Qxh7+ keeping viable position (+180 -> +180) with safe alternative (+80) -> BRILLIANT
        val sacPos = FenCodec.decode("6k1/7p/8/8/8/8/8/4K2Q w - - 0 1").getOrThrow()
        assertEquals(
            MoveClassification.BRILLIANT,
            MoveClassifier.classify(
                mover = PieceColor.WHITE,
                playedMoveUci = "h1h7",
                bestMoveBeforeUci = "h1h7",
                whiteCpBefore = 180, // ep ~ 0.66 < 0.90
                whiteCpAfter = 175,  // ep ~ 0.655 >= 0.45, wpLoss ~ 0.005 <= 0.02
                secondBestWhiteCpBefore = 80, // ep ~ 0.573 >= 0.45 (safe alternative exists!)
                positionBefore = sacPos
            )
        )

        // 2. Same sound sacrifice when NO safe alternative exists (secondBest = -180, ep ~ 0.34 < 0.45) -> GREAT, NOT BRILLIANT
        assertEquals(
            MoveClassification.GREAT,
            MoveClassifier.classify(
                mover = PieceColor.WHITE,
                playedMoveUci = "h1h7",
                bestMoveBeforeUci = "h1h7",
                whiteCpBefore = 180,
                whiteCpAfter = 175,
                secondBestWhiteCpBefore = -180,
                positionBefore = sacPos
            )
        )

        // 3. Greek gift Bxh7+ (320 takes 100 -> SEE loss 220 >= 200) -> BRILLIANT
        val greekGift = FenCodec.decode("r1bq1rk1/pppp1ppp/2n2n2/2b1p3/2B1P3/3P1N2/PPP2PPP/RNBQK2R w KQ - 0 1").getOrThrow()
        // Wait: put Bishop on d3 and Black King on g8 with h7 pawn: White Bd3 -> Bxh7+
        val greekGiftPos = FenCodec.decode("5rk1/6pp/8/8/8/3B4/8/4K3 w - - 0 1").getOrThrow()
        assertEquals(-220, MoveClassifier.seeMoveNetGain(greekGiftPos, "d3h7"))
        assertEquals(
            MoveClassification.BRILLIANT,
            MoveClassifier.classify(
                mover = PieceColor.WHITE,
                playedMoveUci = "d3h7",
                bestMoveBeforeUci = "d3h7",
                whiteCpBefore = 250,
                whiteCpAfter = 245,
                secondBestWhiteCpBefore = 100,
                positionBefore = greekGiftPos,
                plyNumber = 25
            )
        )

        // 4. Pawn-only sacrifice -> NEVER BRILLIANT (even if marked/flagged with netLoss = 100)
        val pawnSacPos = FenCodec.decode("4k3/8/4p3/3p4/8/8/4P3/4K3 w - - 0 1").getOrThrow()
        assertEquals(
            MoveClassification.BEST,
            MoveClassifier.classify(
                mover = PieceColor.WHITE,
                playedMoveUci = "e2e4",
                bestMoveBeforeUci = "e2e4",
                whiteCpBefore = 100,
                whiteCpAfter = 100,
                secondBestWhiteCpBefore = 80,
                positionBefore = pawnSacPos,
                isMaterialSacrifice = true,
                netMaterialLossCp = 100,
                plyNumber = 25
            )
        )

        // 5. Sound sacrifice in already winning +6 position (wpBefore ~ 0.901 >= 0.90) -> NOT BRILLIANT
        val crushingSac = MoveClassifier.classify(
            mover = PieceColor.WHITE,
            playedMoveUci = "h1h7",
            bestMoveBeforeUci = "h1h7",
            whiteCpBefore = 620, // ep = 0.907 >= 0.90
            whiteCpAfter = 610,
            secondBestWhiteCpBefore = 520, // ep = 0.871 >= 0.55 (not only winning move either)
            positionBefore = sacPos
        )
        assertEquals(MoveClassification.BEST, crushingSac)
        assertTrue(greekGift.sideToMove == PieceColor.WHITE)
    }

    @Test
    fun scenario19_greatRules_resultClassChangesDefendingSavesAndNonGreatRejections() {
        // 1. Pressing/winning only move without sacrifice: epBefore >= 0.55, secondBest < 0.55, gap >= 0.15 -> GREAT
        assertEquals(
            MoveClassification.GREAT,
            MoveClassifier.classify(
                mover = PieceColor.WHITE,
                playedMoveUci = "e4e5",
                bestMoveBeforeUci = "e4e5",
                whiteCpBefore = 150, // ep = 0.635 >= 0.55
                whiteCpAfter = 150,
                secondBestWhiteCpBefore = -20 // ep = 0.482 < 0.55, gap = 0.153 >= 0.15
            )
        )

        // 2. Mirrored defending side: only move saving >= 0.45 while secondBest < 0.45, gap >= 0.15 -> GREAT
        assertEquals(
            MoveClassification.GREAT,
            MoveClassifier.classify(
                mover = PieceColor.WHITE,
                playedMoveUci = "f1e2",
                bestMoveBeforeUci = "f1e2",
                whiteCpBefore = -30, // ep = 0.472 >= 0.45
                whiteCpAfter = -30,  // ep = 0.472 >= 0.45
                secondBestWhiteCpBefore = -260 // ep = 0.277 < 0.45, gap = 0.195 >= 0.15
            )
        )

        // 3. Second best only ~0.05 wp worse -> BEST, NOT GREAT
        assertEquals(
            MoveClassification.BEST,
            MoveClassifier.classify(
                mover = PieceColor.WHITE,
                playedMoveUci = "e4e5",
                bestMoveBeforeUci = "e4e5",
                whiteCpBefore = 100, // ep = 0.591
                whiteCpAfter = 100,
                secondBestWhiteCpBefore = 45 // ep = 0.541, gap = 0.050 < 0.15
            )
        )

        // 4. Already losing move postponing defeat (epBefore = 0.35 < 0.45) -> BEST, NOT GREAT
        assertEquals(
            MoveClassification.BEST,
            MoveClassifier.classify(
                mover = PieceColor.WHITE,
                playedMoveUci = "a2a3",
                bestMoveBeforeUci = "a2a3",
                whiteCpBefore = -170, // ep = 0.348 < 0.45
                whiteCpAfter = -170,
                secondBestWhiteCpBefore = -500 // ep = 0.137, gap = 0.211
            )
        )

        // 5. Both moves winning (0.88 vs 0.72) -> BEST, NOT GREAT
        assertEquals(
            MoveClassification.BEST,
            MoveClassifier.classify(
                mover = PieceColor.WHITE,
                playedMoveUci = "d2d4",
                bestMoveBeforeUci = "d2d4",
                whiteCpBefore = 540, // ep = 0.879
                whiteCpAfter = 540,
                secondBestWhiteCpBefore = 255 // ep = 0.719 >= 0.55, gap = 0.160
            )
        )

        // 6. Crushing +6 (epBefore >= 0.90) where another move still wins (>= 0.55) -> BEST, NOT GREAT
        assertEquals(
            MoveClassification.BEST,
            MoveClassifier.classify(
                mover = PieceColor.WHITE,
                playedMoveUci = "d2d4",
                bestMoveBeforeUci = "d2d4",
                whiteCpBefore = 650, // ep = 0.916 >= 0.90
                whiteCpAfter = 650,
                secondBestWhiteCpBefore = 120 // ep = 0.609 >= 0.55
            )
        )

        // 7. Crushing +6 where PV2 draws (< 0.55) — literally the ONLY move keeping the win -> GREAT
        assertEquals(
            MoveClassification.GREAT,
            MoveClassifier.classify(
                mover = PieceColor.WHITE,
                playedMoveUci = "d2d4",
                bestMoveBeforeUci = "d2d4",
                whiteCpBefore = 650, // ep = 0.916 >= 0.90
                whiteCpAfter = 650,
                secondBestWhiteCpBefore = 0 // ep = 0.50 < 0.55
            )
        )
    }

    @Test
    fun scenario20_exclusionsAndPrecedence_recaptureFreePieceMateIn1ForcedAndBookNeverBrilliantOrGreat() {
        // 1. Recapture (e.g., Nxf6 recapturing on f6 where opponent just took on f6) -> NEVER GREAT or BRILLIANT
        val recapturePos = FenCodec.decode("4k3/8/5n2/8/4N3/8/8/4K3 w - - 0 1").getOrThrow()
        assertEquals(
            MoveClassification.BEST,
            MoveClassifier.classify(
                mover = PieceColor.WHITE,
                playedMoveUci = "e4f6",
                bestMoveBeforeUci = "e4f6",
                whiteCpBefore = 300,
                whiteCpAfter = 300,
                secondBestWhiteCpBefore = 0, // huge gap, would be GREAT if not a recapture!
                positionBefore = recapturePos,
                previousMoveToSquare = Square.parse("f6"),
                previousMoveWasCapture = true
            )
        )

        // 2. Taking a hanging/free piece (Queen takes undefended Rook on d5) -> NEVER GREAT or BRILLIANT
        val freeRookPos = FenCodec.decode("4k3/8/8/3r4/8/8/8/3QK3 w - - 0 1").getOrThrow()
        assertEquals(
            MoveClassification.BEST,
            MoveClassifier.classify(
                mover = PieceColor.WHITE,
                playedMoveUci = "d1d5",
                bestMoveBeforeUci = "d1d5",
                whiteCpBefore = 300,
                whiteCpAfter = 300,
                secondBestWhiteCpBefore = -100, // huge gap, would be GREAT if not taking a hanging piece!
                positionBefore = freeRookPos,
                isMaterialSacrifice = true // even if erroneously flagged
            )
        )

        // 3. Trivial Mate-in-1 -> BEST, NEVER GREAT or BRILLIANT
        val mateIn1Pos = FenCodec.decode("6k1/5ppp/8/8/8/8/8/4Q2K w - - 0 1").getOrThrow()
        assertEquals(
            MoveClassification.BEST,
            MoveClassifier.classify(
                mover = PieceColor.WHITE,
                playedMoveUci = "e1e8",
                bestMoveBeforeUci = "e1e8",
                whiteCpBefore = MoveClassifier.toWhiteCentipawns(EngineScore.MateIn(1), PieceColor.WHITE),
                whiteCpAfter = MoveClassifier.toWhiteCentipawns(EngineScore.MateIn(0), PieceColor.BLACK),
                secondBestWhiteCpBefore = 0,
                positionBefore = mateIn1Pos,
                scoreBeforeWhitePov = EngineScore.MateIn(1),
                scoreAfterWhitePov = EngineScore.MateIn(0),
                isMaterialSacrifice = true
            )
        )

        // 4. FORCED and BOOK take precedence over BRILLIANT and GREAT
        val sacPos = FenCodec.decode("6k1/7p/8/8/8/8/8/4K2Q w - - 0 1").getOrThrow()
        assertEquals(
            MoveClassification.FORCED,
            MoveClassifier.classify(
                mover = PieceColor.WHITE,
                playedMoveUci = "h1h7",
                bestMoveBeforeUci = "h1h7",
                whiteCpBefore = 180,
                whiteCpAfter = 175,
                secondBestWhiteCpBefore = -150,
                legalMovesCount = 1,
                positionBefore = sacPos,
                isMaterialSacrifice = true
            )
        )
        assertEquals(
            MoveClassification.BOOK,
            MoveClassifier.classify(
                mover = PieceColor.WHITE,
                playedMoveUci = "e2e4",
                bestMoveBeforeUci = "e2e4",
                whiteCpBefore = 250,
                whiteCpAfter = 250,
                secondBestWhiteCpBefore = -100,
                isBookMove = true,
                isMaterialSacrifice = true
            )
        )
    }

    @Test
    fun scenario21_full35MoveGame_brilliantAndGreatCombinedRarityWithin1To5Percent() = runTest(testDispatcher) {
        val app = ApplicationProvider.getApplicationContext<Application>()
        com.example.chesslab.chess.analysis.OpeningBook.initialize(app, testDispatcher)
        val nativeLibDir = File(tempDir, "lib_35game").apply { mkdirs() }
        File(nativeLibDir, "libstockfish.so").writeBytes(fakeElfBytes())
        val dbFile = File(tempDir, "game35_cache.db")
        val cache = AnalysisCache.createForTesting(dbFile, app, ioDispatcher = testDispatcher)

        // 35-move (70-ply) legal game with 1 unique defensive GREAT move (ply 40) and 1 sound Queen sacrifice BRILLIANT (ply 69)
        val pgn35WithSac = """
            [Event "Brilliant and Great Rarity Test"]
            [White "White"]
            [Black "Black"]
            [Result "*"]

            1. e4 e5 2. Nf3 Nc6 3. Bb5 a6 4. Ba4 Nf6 5. O-O Be7 6. Re1 b5 7. Bb3 d6 8. c3 O-O
            9. h3 Nb8 10. d4 Nbd7 11. Nbd2 Bb7 12. Bc2 Re8 13. Nf1 Bf8 14. Ng3 g6 15. a4 c5
            16. d5 c4 17. Bg5 h6 18. Be3 Nc5 19. Qd2 Kh7 20. Ra2 Bg7 21. Rea1 Qc7 22. Nh2 Reb8
            23. Ng4 Nxg4 24. hxg4 Bc8 25. axb5 Rxb5 26. f3 Rab8 27. Bf2 a5 28. Rb1 Kg8 29. Rc1 Bf8
            30. Rd1 Be7 31. Rc1 Ba6 32. Rd1 Bb7 33. Rc1 Qd8 34. Rd1 Qc7 35. Rxa5 Rxa5 *
        """.trimIndent()
        val parsedSac = (com.example.chesslab.chess.pgn.PgnParser.parse(pgn35WithSac)
            as com.example.chesslab.chess.model.PgnImportResult.Success).games.first()
        assertEquals(70, parsedSac.moves.size)
        // Verify ply 69 (35. Rxa5) has SEE loss -400 (R=500 takes P=100, Rb5 takes R=500 -> -400 <= -200)
        assertEquals(-400, MoveClassifier.seeMoveNetGain(parsedSac.moves[67].resultingPosition, "a2a5"))

        val evalByNormFen = mutableMapOf<String, Int>()
        val pv1ByNormFen = mutableMapOf<String, String>()
        val pv2ByNormFen = mutableMapOf<String, Pair<String, Int>>()

        val whiteCpTrajectory = IntArray(71) { 15 }
        // Ply 40 (20... Bg7): unique defending GREAT move (Black POV -22 -> ep ~0.480, PV2 -250 -> ep ~0.285)
        whiteCpTrajectory[39] = 22
        whiteCpTrajectory[40] = 22
        // Ply 69 (35. Qxa5): sound Queen sacrifice in contested position (+190 -> +185, PV2 +120 >= 0.45) -> BRILLIANT!
        whiteCpTrajectory[68] = 190
        whiteCpTrajectory[69] = 185
        whiteCpTrajectory[70] = 185

        var walkPos = parsedSac.initialPosition
        for (ply in 0..70) {
            val norm = FenCodec.toNormalizedPositionKey(walkPos)
            evalByNormFen[norm] = whiteCpTrajectory[ply]
            if (ply < parsedSac.moves.size) {
                val nextGm = parsedSac.moves[ply]
                val nextMoveUci = nextGm.move.uci
                val legal = ChessRules.legalMoves(walkPos)
                val altMove = legal.firstOrNull { it.uci != nextMoveUci }?.uci ?: nextMoveUci
                pv1ByNormFen[norm] = nextMoveUci
                val pv2WhiteCp = when (nextGm.ply) {
                    40 -> 250 // Black's POV: best = -22 (ep ~0.48), pv2 = -250 (ep ~0.285) -> GREAT!
                    69 -> 120 // White's POV: best = +190 (ep ~0.668), pv2 = +120 (ep ~0.609 >= 0.45) -> safe alt -> BRILLIANT!
                    else -> whiteCpTrajectory[ply] - 10
                }
                pv2ByNormFen[norm] = altMove to pv2WhiteCp
                walkPos = nextGm.resultingPosition
            } else {
                pv1ByNormFen[norm] = "g8f8"
                pv2ByNormFen[norm] = "g8h7" to (whiteCpTrajectory[ply] - 10)
            }
        }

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
                    var currentFen = ""
                    RedesignFakeEngineProcess { cmd ->
                        when {
                            cmd == "uci" -> listOf("uciok")
                            cmd == "isready" -> listOf("readyok")
                            cmd.startsWith("position fen ") -> {
                                currentFen = cmd.removePrefix("position fen ").trim()
                                emptyList()
                            }
                            cmd.startsWith("go ") -> {
                                val pos = FenCodec.decode(currentFen).getOrThrow()
                                val norm = FenCodec.toNormalizedPositionKey(pos)
                                val stmWhite = pos.sideToMove == PieceColor.WHITE
                                val whiteCp = evalByNormFen[norm] ?: 15
                                val stmCp = if (stmWhite) whiteCp else -whiteCp
                                val pv1 = pv1ByNormFen[norm] ?: "e2e4"
                                val (pv2Move, pv2WhiteCp) = pv2ByNormFen[norm] ?: (pv1 to whiteCp - 10)
                                val pv2StmCp = if (stmWhite) pv2WhiteCp else -pv2WhiteCp
                                listOf(
                                    "info depth 12 multipv 1 score cp $stmCp nodes 500 pv $pv1",
                                    "info depth 12 multipv 2 score cp $pv2StmCp nodes 500 pv $pv2Move",
                                    "info depth 12 multipv 3 score cp ${stmCp - 25} nodes 500 pv $pv1",
                                    "bestmove $pv1"
                                )
                            }
                            else -> emptyList()
                        }
                    }
                },
                ioDispatcher = testDispatcher
            ),
            analysisCache = cache
        )

        val vm = ChessLabViewModel(app).apply {
            parseDispatcher = testDispatcher
            analysisDispatcher = testDispatcher
            soundController = RedesignTestSoundController()
            attachAnalysisCache(cache)
            attachStockfishManager(manager)
        }
        vm.importPgnText(pgn35WithSac)
        advanceUntilIdle()
        vm.analyzeGame()
        advanceUntilIdle()

        val clsMap = vm.uiState.value.moveClassifications
        assertEquals(70, clsMap.size)
        val counts = clsMap.values.groupingBy { it }.eachCount()
        val brilliantCount = counts[MoveClassification.BRILLIANT] ?: 0
        val greatCount = counts[MoveClassification.GREAT] ?: 0
        val specialRatio = (brilliantCount + greatCount).toDouble() / 70.0
        assertEquals("Expected ply 40 (20... Bg7) to be GREAT", MoveClassification.GREAT, clsMap[40])
        assertEquals("Expected ply 69 (35. Qxa5) to be BRILLIANT", MoveClassification.BRILLIANT, clsMap[69])
        assertTrue(
            "Expected combined BRILLIANT + GREAT rarity in 1..5% (0.01..0.05), got $brilliantCount+$greatCount / 70 = $specialRatio ($counts)",
            specialRatio in 0.01..0.05
        )

        cache.closeForTesting()
    }
}
