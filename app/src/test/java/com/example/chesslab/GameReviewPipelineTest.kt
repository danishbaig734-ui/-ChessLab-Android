package com.example.chesslab

import android.app.Application
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.remember
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.example.chesslab.audio.ChessSoundController
import com.example.chesslab.audio.SoundEvent
import com.example.chesslab.chess.analysis.EngineScore
import com.example.chesslab.chess.analysis.GameReviewSummaryBuilder
import com.example.chesslab.chess.analysis.MoveClassification
import com.example.chesslab.chess.analysis.MoveClassifier
import com.example.chesslab.chess.analysis.OpeningBook
import com.example.chesslab.chess.analysis.stockfish.EngineProcessHandle
import com.example.chesslab.chess.analysis.stockfish.EngineProcessLauncher
import com.example.chesslab.chess.analysis.stockfish.StockfishEngineConfig
import com.example.chesslab.chess.analysis.stockfish.StockfishEngineManager
import com.example.chesslab.chess.analysis.stockfish.StockfishError
import com.example.chesslab.chess.analysis.stockfish.StockfishException
import com.example.chesslab.chess.analysis.stockfish.StockfishStorageManager
import com.example.chesslab.chess.analysis.stockfish.StockfishUciEngine
import com.example.chesslab.chess.model.PgnImportResult
import com.example.chesslab.chess.model.PieceColor
import com.example.chesslab.chess.pgn.PgnParser
import com.example.chesslab.data.UserSettings
import com.example.chesslab.ui.screens.GameReviewSummaryScreen
import com.example.chesslab.ui.state.ChessLabViewModel
import com.example.ui.theme.ChessLabTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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

private class NoOpSoundController : ChessSoundController {
    override fun play(event: SoundEvent, settings: UserSettings, isNavigation: Boolean, forcePreview: Boolean) = Unit
    override fun playMoveThenTerminal(moveEvent: SoundEvent, terminalEvent: SoundEvent, settings: UserSettings, isNavigation: Boolean) = Unit
    override fun setAppInBackground(inBackground: Boolean) = Unit
    override fun stopAll() = Unit
    override fun release() = Unit
}

private class PipelineFakeEngineProcess(
    private val responder: (String) -> List<String>
) : EngineProcessHandle {
    private val queue = LinkedBlockingQueue<String>()

    @Volatile
    override var isAlive: Boolean = true

    override fun writeLine(line: String) {
        if (!isAlive) throw StockfishException(StockfishError.ProcessDied("Dead"))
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
class GameReviewPipelineTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val testDispatcher = StandardTestDispatcher()
    private lateinit var tempDir: File

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        tempDir = File.createTempFile("review_pipe_", "").apply {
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

    private fun buildManager(
        app: Application,
        nativeLibDir: File,
        onPositionGo: (fen: String) -> List<String>
    ): StockfishEngineManager {
        val storage = StockfishStorageManager(
            context = app,
            nativeLibDirProvider = { nativeLibDir.absolutePath },
            supportedAbisProvider = { listOf("arm64-v8a") },
            ioDispatcher = testDispatcher
        )
        return StockfishEngineManager(
            storageManager = storage,
            uciEngine = StockfishUciEngine(
                launcher = EngineProcessLauncher { _, _ ->
                    var currentFen = ""
                    PipelineFakeEngineProcess { cmd ->
                        when {
                            cmd == "uci" -> listOf("uciok")
                            cmd == "isready" -> listOf("readyok")
                            cmd.startsWith("position fen ") -> {
                                currentFen = cmd.removePrefix("position fen ").trim()
                                emptyList()
                            }
                            cmd.startsWith("go ") -> onPositionGo(currentFen)
                            else -> emptyList()
                        }
                    }
                },
                ioDispatcher = testDispatcher
            )
        )
    }

    @Test
    fun uciEngine_preservesScoredPvWhenCurrmoveAndBoundLinesFollow() = runBlocking {
        val proc = PipelineFakeEngineProcess { cmd ->
            when {
                cmd == "uci" -> listOf("uciok")
                cmd == "isready" -> listOf("readyok")
                cmd.startsWith("go ") -> listOf(
                    "info depth 12 seldepth 16 multipv 1 score cp -350 nodes 1200 pv e2e4 e7e5",
                    "info depth 12 seldepth 14 multipv 2 score cp -100 nodes 1200 pv d2d4 d7d5",
                    "info depth 12 multipv 1 score cp -200 lowerbound nodes 1500 pv e2e4",
                    "info depth 12 currmove d2d4 currmovenumber 2",
                    "info depth 12 nodes 50000 nps 100000 time 500",
                    "bestmove e2e4 ponder e7e5"
                )
                else -> emptyList()
            }
        }
        val engine = StockfishUciEngine(EngineProcessLauncher { _, _ -> proc })
        val cfg = StockfishEngineConfig(depth = 12, multiPv = 2)
        assertTrue(engine.start("/fake/libstockfish.so", config = cfg).isSuccess)

        val result = engine.analyzePosition(
            fen = "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1",
            config = cfg
        ).getOrThrow()

        assertEquals(EngineScore.Centipawns(-350), result.infosByMultiPv[1]?.score)
        assertEquals(EngineScore.Centipawns(-100), result.infosByMultiPv[2]?.score)
        assertEquals("e2e4", result.bestMove)
        engine.quit()
    }

    @Test
    fun fortyMoveGame_everyMoveTaggedCountsMatchAndNoBlanks() = runTest(testDispatcher) {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val nativeLibDir = File(tempDir, "lib40").apply { mkdirs() }
        File(nativeLibDir, "libstockfish.so").writeBytes(fakeElfBytes())

        // 40-move (80-ply) legal game
        val pgn40 = """
            [Event "40 Move Test"]
            [White "WhitePlayer"]
            [Black "BlackPlayer"]
            [Result "1/2-1/2"]

            1. e4 e5 2. Nf3 Nc6 3. Bb5 a6 4. Ba4 Nf6 5. O-O Be7 6. Re1 b5 7. Bb3 d6 8. c3 O-O
            9. h3 Nb8 10. d4 Nbd7 11. Nbd2 Bb7 12. Bc2 Re8 13. Nf1 Bf8 14. Ng3 g6 15. a4 c5
            16. d5 c4 17. Bg5 h6 18. Be3 Nc5 19. Qd2 Kh7 20. Ra2 Bg7 21. Rea1 Qc7 22. Nh2 Reb8
            23. Ng4 Nxg4 24. hxg4 Bc8 25. f3 Bd7 26. axb5 Bxb5 27. Kf2 Rh8 28. Rh1 Kg8 29. Bxh6 Bxh6
            30. Rxh6 Rxh6 31. Qxh6 Qe7 32. Ra1 Qf8 33. Qxf8+ Kxf8 34. Nf1 Rb8 35. Ne3 Bd7
            36. Nxc4 Ke7 37. Ke3 Bb5 38. Na5 Kf6 39. b4 Nd7 40. c4 Rc8 1/2-1/2
        """.trimIndent()

        var callIdx = 0
        val manager = buildManager(app, nativeLibDir) { fen ->
            val whiteToMove = fen.split(" ").getOrNull(1) == "w"
            val scoreWhite = if (callIdx % 7 == 0) 80 else 20
            val stmCp = if (whiteToMove) scoreWhite else -scoreWhite
            callIdx++
            // Deliberately emit score-less currmove/stats lines after the scored info lines
            listOf(
                "info depth 12 multipv 1 score cp $stmCp nodes 1000 pv e2e4",
                "info depth 12 multipv 2 score cp ${stmCp - 20} nodes 1000 pv d2d4",
                "info depth 12 currmove e2e4 currmovenumber 1",
                "bestmove e2e4"
            )
        }

        val vm = ChessLabViewModel(app).apply {
            parseDispatcher = testDispatcher
            analysisDispatcher = testDispatcher
            soundController = NoOpSoundController()
            attachStockfishManager(manager)
        }
        vm.importPgnText(pgn40)
        advanceUntilIdle()
        vm.analyzeGame()
        advanceUntilIdle()

        val state = vm.uiState.value
        assertEquals(80, state.game.moves.size)
        assertEquals(80, state.moveClassifications.size)
        for (ply in 1..80) {
            assertNotNull("Missing classification for ply $ply", state.moveClassifications[ply])
        }

        val summary = state.reviewSummary
        assertEquals(80, summary.analyzedPlies)
        assertEquals(80, summary.totalPlies)
        assertEquals(40, summary.whiteMovesCount)
        assertEquals(40, summary.blackMovesCount)
        assertEquals(40, MoveClassification.entries.sumOf { summary.whiteCount(it) })
        assertEquals(40, MoveClassification.entries.sumOf { summary.blackCount(it) })
        assertNotNull(summary.whiteAccuracy)
        assertNotNull(summary.blackAccuracy)
        assertNotNull(summary.whiteAcpl)
        assertNotNull(summary.blackAcpl)
        assertTrue(summary.openingName != null)
        // Ensure mainlineOpening remains intact even after navigating back to ply 1
        vm.goToMainlinePly(1)
        advanceUntilIdle()
        assertEquals(summary.openingName, vm.uiState.value.reviewSummary.openingName)
    }

    @Test
    fun foolsMate_earlyCheckmateClassifiesLastMoveAndBlunderWithValidAcpl() = runTest(testDispatcher) {
        val app = ApplicationProvider.getApplicationContext<Application>()
        OpeningBook.initialize(app, testDispatcher)
        val nativeLibDir = File(tempDir, "lib_fools").apply { mkdirs() }
        File(nativeLibDir, "libstockfish.so").writeBytes(fakeElfBytes())

        val foolsPgn = """
            [Event "Quick Mate"]
            [White "Novice"]
            [Black "Tactician"]
            [Result "0-1"]

            1. f3 e5 2. g4 Qh4# 0-1
        """.trimIndent()

        val manager = buildManager(app, nativeLibDir) { fen ->
            val board = fen.substringBefore(" ")
            val stm = fen.split(" ")[1]
            when {
                // After 2. g4 -> Black mates in 1 with Qh4#
                board.contains("6P1") && stm == "b" -> listOf(
                    "info depth 12 multipv 1 score mate 1 nodes 200 pv d8h4",
                    "info depth 12 multipv 2 score cp 120 nodes 200 pv d7d5",
                    "info depth 12 currmove d8h4 currmovenumber 1",
                    "bestmove d8h4"
                )
                // Before 2. g4 (after 1... e5) -> g4 isn't best
                board.contains("4p3") && stm == "w" -> listOf(
                    "info depth 12 multipv 1 score cp -60 nodes 200 pv e2e3",
                    "info depth 12 multipv 2 score cp -90 nodes 200 pv g2g3",
                    "bestmove e2e3"
                )
                // After 1. f3
                board.contains("5P2") && stm == "b" -> listOf(
                    "info depth 12 multipv 1 score cp 60 nodes 200 pv e7e5",
                    "bestmove e7e5"
                )
                else -> listOf(
                    "info depth 12 multipv 1 score cp 20 nodes 200 pv e2e4",
                    "bestmove e2e4"
                )
            }
        }

        val vm = ChessLabViewModel(app).apply {
            parseDispatcher = testDispatcher
            analysisDispatcher = testDispatcher
            soundController = NoOpSoundController()
            attachStockfishManager(manager)
        }
        vm.importPgnText(foolsPgn)
        advanceUntilIdle()
        vm.analyzeGame()
        advanceUntilIdle()

        val summary = vm.uiState.value.reviewSummary
        assertEquals(4, summary.analyzedPlies)
        assertEquals(4, summary.totalPlies)
        assertEquals(MoveClassification.BLUNDER, vm.uiState.value.moveClassifications[3])
        // Qh4# is checkmate (NOT masked as Book even though a.tsv contains Fool's Mate)
        val mateLabel = vm.uiState.value.moveClassifications[4]
        assertTrue("Expected Qh4# to be GREAT or BEST, got $mateLabel", mateLabel == MoveClassification.GREAT || mateLabel == MoveClassification.BEST)
        assertNotNull("White ACPL must be populated", summary.whiteAcpl)
        assertNotNull("Black ACPL must be populated even on MateIn(0)", summary.blackAcpl)
        assertEquals(0, summary.blackAcpl)
        assertNotNull(summary.whiteAccuracy)
        assertNotNull(summary.blackAccuracy)
        assertEquals(2, MoveClassification.entries.sumOf { summary.whiteCount(it) })
        assertEquals(2, MoveClassification.entries.sumOf { summary.blackCount(it) })
    }

    @Test
    fun onePlyResignationAndMateInOne_produceCleanStatsAndNaFallbacks() {
        val onePlyPgn = """
            [Event "Short Resign"]
            [White "Alice"]
            [Black "Bob"]
            [Result "1-0"]
            [Termination "White won by resignation"]

            1. e4 1-0
        """.trimIndent()
        val parsed = PgnParser.parse(onePlyPgn) as PgnImportResult.Success
        val game = parsed.games.first()

        val summary = GameReviewSummaryBuilder.build(
            game = game,
            moveClassifications = mapOf(1 to MoveClassification.BOOK),
            moveEvaluationScores = mapOf(
                0 to EngineScore.Centipawns(20),
                1 to EngineScore.Centipawns(25)
            ),
            moveAccuracies = mapOf(1 to 100.0),
            detectedOpening = null
        )

        assertEquals(1, summary.whiteMovesCount)
        assertEquals(0, summary.blackMovesCount)
        assertEquals(1, summary.analyzedPlies)
        assertEquals(100.0, summary.whiteAccuracy ?: 0.0, 0.01)
        assertEquals(0, summary.whiteAcpl)
        assertNull(summary.blackAccuracy)
        assertNull(summary.blackAcpl)

        composeRule.setContent {
            ChessLabTheme {
                GameReviewSummaryScreen(
                    summary = summary,
                    snackbarHostState = remember { SnackbarHostState() },
                    onBack = {},
                    onStartReview = {},
                    onJumpToPly = {},
                    onOpenSettings = {}
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Opening: N/A").assertIsDisplayed()
        composeRule.onNodeWithText("Black: N/A (no moves).").assertIsDisplayed()
        composeRule.onNodeWithTag("summary_white_acpl").performScrollTo().assertTextContains("ACPL 0")
        composeRule.onNodeWithTag("summary_black_acpl").performScrollTo().assertTextContains("ACPL —")
        // Verify all 11 classification rows exist including Forced
        for (cls in MoveClassification.entries) {
            composeRule.onNodeWithTag("summary_row_${cls.name.lowercase()}").performScrollTo().assertIsDisplayed()
        }
        composeRule.onNodeWithText("Middlegame (N/A)").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Endgame (N/A)").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun mateInOneCustomFen_resolvesTerminalAcplAndAccuracy() {
        val mateInOnePgn = """
            [FEN "6k1/7p/5K2/8/8/8/8/7Q w - - 0 1"]
            [Result "1-0"]

            1. Qa8# 1-0
        """.trimIndent()
        val parsed = PgnParser.parse(mateInOnePgn) as PgnImportResult.Success
        val game = parsed.games.first()

        val summary = GameReviewSummaryBuilder.build(
            game = game,
            moveClassifications = mapOf(1 to MoveClassification.BEST),
            moveEvaluationScores = mapOf(
                0 to EngineScore.MateIn(1),
                1 to EngineScore.MateIn(0)
            ),
            moveAccuracies = mapOf(1 to 100.0),
            detectedOpening = null
        )

        assertEquals(1, summary.analyzedPlies)
        assertEquals(0, summary.whiteAcpl)
        assertEquals(100.0, summary.whiteAccuracy ?: 0.0, 0.01)
        assertNull(summary.blackAcpl)
        assertEquals(1, summary.whiteCount(MoveClassification.BEST))
        assertEquals(0, summary.blackCount(MoveClassification.BEST))
    }

    @Test
    fun deliberateBlunderInaccuracyAndGoodMoves_countsMatchMoveList() {
        val pgn = "1. e4 e5 2. Nf3 Nc6 3. Bb5 a6 4. Ba4 Nf6 1/2-1/2"
        val game = (PgnParser.parse(pgn) as PgnImportResult.Success).games.first()
        val evals = listOf(
            20,   // ply 0
            20,   // ply 1 W: BEST (+20 -> +20)
            20,   // ply 2 B: BEST (+20 -> +20)
            -60,  // ply 3 W: INACCURACY (wp ~0.518 -> 0.445, loss ~0.073)
            -60,  // ply 4 B: BEST
            -500, // ply 5 W: BLUNDER (wp ~0.445 -> 0.137, loss ~0.308)
            -500, // ply 6 B: BEST
            -470, // ply 7 W: BEST
            -490  // ply 8 B: BEST
        )
        val classes = LinkedHashMap<Int, MoveClassification>()
        val accs = LinkedHashMap<Int, Double>()
        val scoreMap = LinkedHashMap<Int, EngineScore>()
        scoreMap[0] = EngineScore.Centipawns(evals[0])

        for (gm in game.moves) {
            val before = evals[gm.ply - 1]
            val after = evals[gm.ply]
            scoreMap[gm.ply] = EngineScore.Centipawns(after)
            classes[gm.ply] = MoveClassifier.classify(
                mover = gm.side,
                playedMoveUci = gm.move.uci,
                bestMoveBeforeUci = if (gm.ply == 3 || gm.ply == 5) "a1a2" else gm.move.uci,
                whiteCpBefore = before,
                whiteCpAfter = after,
                isBookMove = false,
                netMaterialLossCp = if (gm.ply == 5) 400 else 0
            )
            accs[gm.ply] = MoveClassifier.computeMoveAccuracy(gm.side, before, after)!!
        }

        val summary = GameReviewSummaryBuilder.build(
            game = game,
            moveClassifications = classes,
            moveEvaluationScores = scoreMap,
            moveAccuracies = accs,
            detectedOpening = null
        )

        assertEquals(MoveClassification.INACCURACY, classes[3])
        assertEquals(MoveClassification.BLUNDER, classes[5])
        assertEquals(1, summary.whiteCount(MoveClassification.INACCURACY))
        assertEquals(1, summary.whiteCount(MoveClassification.BLUNDER))
        assertEquals(2, summary.whiteCount(MoveClassification.BEST))
        assertEquals(4, summary.blackCount(MoveClassification.BEST))
        assertEquals(0, summary.blackCount(MoveClassification.BLUNDER))
        assertEquals(4, MoveClassification.entries.sumOf { summary.whiteCount(it) })
        assertEquals(4, MoveClassification.entries.sumOf { summary.blackCount(it) })
        assertTrue((summary.whiteAccuracy ?: 0.0) < (summary.blackAccuracy ?: 0.0))
        assertTrue((summary.whiteAcpl ?: 0) > (summary.blackAcpl ?: 0))
    }

    @Test
    fun fromWhiteCentipawns_roundTripsCpAndMateScores() {
        val cp = EngineScore.Centipawns(-345)
        assertEquals(cp, MoveClassifier.fromWhiteCentipawns(MoveClassifier.toWhiteCentipawns(cp, PieceColor.WHITE)!!))

        val mateW = EngineScore.MateIn(3)
        assertEquals(mateW, MoveClassifier.fromWhiteCentipawns(MoveClassifier.toWhiteCentipawns(mateW, PieceColor.WHITE)!!))

        val mateB = EngineScore.MateIn(-2)
        assertEquals(mateB, MoveClassifier.fromWhiteCentipawns(MoveClassifier.toWhiteCentipawns(mateB, PieceColor.WHITE)!!))
    }
}
