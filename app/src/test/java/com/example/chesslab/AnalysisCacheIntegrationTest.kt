package com.example.chesslab

import android.app.Application
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.example.chesslab.audio.ChessSoundController
import com.example.chesslab.audio.SoundEvent
import com.example.chesslab.chess.analysis.EngineScore
import com.example.chesslab.chess.analysis.MoveClassification
import com.example.chesslab.chess.analysis.PrincipalVariation
import com.example.chesslab.chess.analysis.cache.AnalysisCache
import com.example.chesslab.chess.analysis.cache.AnalysisCacheStats
import com.example.chesslab.chess.analysis.cache.MainlineAnalysisState
import com.example.chesslab.chess.analysis.cache.MoveFeedbackState
import com.example.chesslab.chess.analysis.stockfish.EngineProcessHandle
import com.example.chesslab.chess.analysis.stockfish.EngineProcessLauncher
import com.example.chesslab.chess.analysis.stockfish.StockfishEngineConfig
import com.example.chesslab.chess.analysis.stockfish.StockfishEngineManager
import com.example.chesslab.chess.analysis.stockfish.StockfishError
import com.example.chesslab.chess.analysis.stockfish.StockfishException
import com.example.chesslab.chess.analysis.stockfish.StockfishStorageManager
import com.example.chesslab.chess.analysis.stockfish.StockfishUciEngine
import com.example.chesslab.chess.model.GameStatus
import com.example.chesslab.chess.model.PieceColor
import com.example.chesslab.chess.model.Position
import com.example.chesslab.chess.model.Square
import com.example.chesslab.chess.rules.ChessRules
import com.example.chesslab.chess.rules.FenCodec
import com.example.chesslab.data.UserSettings
import com.example.chesslab.ui.components.SettingsSheet
import com.example.chesslab.ui.components.TurnStatusBar
import com.example.chesslab.ui.state.ChessLabViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

private class CacheTestSoundController : ChessSoundController {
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

private class ScriptedEngineProcess(
    private val onStop: (() -> Unit)? = null,
    private val responder: (cmd: String, enqueue: (String) -> Unit) -> Unit
) : EngineProcessHandle {
    private val outputQueue = LinkedBlockingQueue<String>()

    @Volatile
    override var isAlive: Boolean = true

    override fun writeLine(line: String) {
        if (!isAlive) throw StockfishException(StockfishError.ProcessDied("Dead"))
        if (line == "stop") {
            onStop?.invoke()
        }
        responder(line) { outputQueue.offer(it) }
        if (line == "quit") {
            isAlive = false
        }
    }

    override fun readLine(timeoutMs: Long): String? =
        outputQueue.poll(timeoutMs.coerceAtMost(40L), TimeUnit.MILLISECONDS)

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
class AnalysisCacheIntegrationTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val testDispatcher = StandardTestDispatcher()
    private lateinit var tempDir: File

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        tempDir = File.createTempFile("analysis_cache_test_", "").apply {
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

    private fun createMockEngineManager(
        app: Application,
        nativeLibDir: File,
        cache: AnalysisCache,
        scoreProvider: (fen: String, goCmd: String) -> Pair<Int, Int> = { _, _ -> 25 to 12 },
        bestMoveProvider: (fen: String) -> String = { _ -> "e2e4" },
        onGo: (fen: String, goCmd: String) -> Unit = { _, _ -> }
    ): StockfishEngineManager {
        File(nativeLibDir, "libstockfish.so").apply {
            parentFile?.mkdirs()
            writeBytes(fakeElfBytes())
        }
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
                    var currentFen = Position.STARTING.toFen()
                    ScriptedEngineProcess { cmd, enqueue ->
                        when {
                            cmd == "uci" -> enqueue("uciok")
                            cmd == "isready" -> enqueue("readyok")
                            cmd.startsWith("position fen ") -> {
                                currentFen = cmd.removePrefix("position fen ").trim()
                            }
                            cmd.startsWith("go ") -> {
                                onGo(currentFen, cmd)
                                val (cp, depth) = scoreProvider(currentFen, cmd)
                                val bm = bestMoveProvider(currentFen)
                                enqueue("info depth $depth multipv 1 score cp $cp nodes 1200 pv $bm")
                                enqueue("info depth $depth multipv 2 score cp ${cp - 15} nodes 1200 pv d2d4")
                                enqueue("bestmove $bm")
                            }
                        }
                    }
                },
                ioDispatcher = testDispatcher
            ),
            analysisCache = cache
        )
    }

    /**
     * Generates a valid 40-move (80-ply) PGN avoiding terminal states & threefold repetitions.
     */
    private fun generateValid40MovePgn(): String {
        var pos = Position.STARTING
        val repCounts = mutableMapOf(pos.repetitionKey() to 1)
        val tokens = mutableListOf<String>()
        for (ply in 1..80) {
            val legal = ChessRules.legalMoves(pos)
            val chosen = legal.firstOrNull { candidate ->
                val applied = ChessRules.applyMove(pos, candidate, repCounts).getOrNull() ?: return@firstOrNull false
                applied.status is GameStatus.Active && (repCounts[applied.position.repetitionKey()] ?: 0) == 0
            } ?: error("Could not find non-repeating active move at ply $ply")

            val applied = ChessRules.applyMove(pos, chosen, repCounts).getOrThrow()
            if (ply % 2 == 1) {
                tokens.add("${(ply + 1) / 2}.")
            }
            tokens.add(applied.san)
            val k = applied.position.repetitionKey()
            repCounts[k] = (repCounts[k] ?: 0) + 1
            pos = applied.position
        }
        tokens.add("*")
        return tokens.joinToString(" ")
    }

    @Test
    fun fullPgnPreAnalysis_40MoveGame_runsOnceAndMainlineNavigationIsZeroQueries() = runTest(testDispatcher) {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val dbFile = File(app.filesDir, "analysis/test_40moves.db")
        val cache = AnalysisCache.createForTesting(dbFile, app, ioDispatcher = testDispatcher)
        val goCount = AtomicInteger(0)
        val manager = createMockEngineManager(
            app = app,
            nativeLibDir = File(tempDir, "lib40"),
            cache = cache,
            onGo = { _, _ -> goCount.incrementAndGet() }
        )

        val vm = ChessLabViewModel(app).apply {
            parseDispatcher = testDispatcher
            analysisDispatcher = testDispatcher
            soundController = CacheTestSoundController()
            attachAnalysisCache(cache)
            attachStockfishManager(manager)
        }

        val pgn40 = generateValid40MovePgn()
        vm.importPgnText(pgn40)
        advanceUntilIdle()

        val stateAfterImport = vm.uiState.value
        assertEquals(80, stateAfterImport.game.moves.size)
        assertEquals(80, stateAfterImport.moveClassifications.size)
        assertEquals(MainlineAnalysisState.Completed(80), stateAfterImport.mainlineAnalysisState)
        assertNotNull(stateAfterImport.whiteAccuracy)
        assertNotNull(stateAfterImport.blackAccuracy)
        assertTrue(goCount.get() in 1..81)
        val countAfterImport = goCount.get()

        // Verify DB is under filesDir (never cacheDir) and populated.
        assertTrue(dbFile.absolutePath.startsWith(app.filesDir.absolutePath))
        assertFalse(dbFile.absolutePath.startsWith(app.cacheDir.absolutePath))
        assertEquals(81, stateAfterImport.analysisCacheStats.positionCount)
        assertEquals(80, stateAfterImport.analysisCacheStats.classificationCount)

        // Step through mainline, click move list, jump first/last -> ZERO engine queries!
        vm.goToNextMove()
        vm.goToNextMove()
        vm.goToMainlinePly(40)
        vm.goToLastMove()
        assertTrue(vm.uiState.value.currentMoveFeedback is MoveFeedbackState.Cached)
        vm.goToPreviousMove()
        vm.goToMainlinePly(15)
        assertTrue(vm.uiState.value.currentMoveFeedback is MoveFeedbackState.Cached)
        vm.goToFirstMove()
        advanceUntilIdle()

        assertEquals("Mainline navigation must issue zero new Stockfish queries", countAfterImport, goCount.get())
        cache.closeForTesting()
    }

    @Test
    fun persistentCache_survivesAppRestart_andSkipsEngineQueriesOnReimport() = runTest(testDispatcher) {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val dbFile = File(app.filesDir, "analysis/persist_restart.db")
        val pgn = "1. e4 e5 2. Nf3 Nc6 3. Bb5 a6 4. Ba4 Nf6 *"

        // Session 1: import & populate persistent disk cache
        val cache1 = AnalysisCache.createForTesting(dbFile, app, ioDispatcher = testDispatcher)
        val goCount1 = AtomicInteger(0)
        val manager1 = createMockEngineManager(
            app = app,
            nativeLibDir = File(tempDir, "lib_s1"),
            cache = cache1,
            onGo = { _, _ -> goCount1.incrementAndGet() }
        )
        val vm1 = ChessLabViewModel(app).apply {
            parseDispatcher = testDispatcher
            analysisDispatcher = testDispatcher
            soundController = CacheTestSoundController()
            attachAnalysisCache(cache1)
            attachStockfishManager(manager1)
        }
        vm1.importPgnText(pgn)
        advanceUntilIdle()
        assertEquals(8, vm1.uiState.value.moveClassifications.size)
        assertEquals(9, goCount1.get())
        cache1.closeForTesting()

        // Session 2: brand new AnalysisCache + StockfishEngineManager + ViewModel pointing to same filesDir DB
        val cache2 = AnalysisCache.createForTesting(dbFile, app, ioDispatcher = testDispatcher)
        val goCount2 = AtomicInteger(0)
        val manager2 = createMockEngineManager(
            app = app,
            nativeLibDir = File(tempDir, "lib_s2"),
            cache = cache2,
            onGo = { _, _ -> goCount2.incrementAndGet() }
        )
        val vm2 = ChessLabViewModel(app).apply {
            parseDispatcher = testDispatcher
            analysisDispatcher = testDispatcher
            soundController = CacheTestSoundController()
            attachAnalysisCache(cache2)
            attachStockfishManager(manager2)
        }
        vm2.importPgnText(pgn)
        advanceUntilIdle()

        assertEquals("Re-importing cached PGN after restart must skip all Stockfish queries", 0, goCount2.get())
        assertEquals(MainlineAnalysisState.Completed(8), vm2.uiState.value.mainlineAnalysisState)
        assertEquals(8, vm2.uiState.value.moveClassifications.size)

        vm2.goToMainlinePly(5)
        advanceUntilIdle()
        assertEquals(0, goCount2.get())
        assertTrue(vm2.uiState.value.currentMoveFeedback is MoveFeedbackState.Cached)
        cache2.closeForTesting()
    }

    @Test
    fun transpositionNormalization_ignoresHalfmoveAndFullmoveCounters() = runTest(testDispatcher) {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val dbFile = File(tempDir, "transposition.db")
        val cache = AnalysisCache.createForTesting(dbFile, app, ioDispatcher = testDispatcher)
        val cfg = StockfishEngineConfig(skillLevel = 20, depth = 12, moveTimeMs = null, multiPv = 2)

        val posClock1 = FenCodec.decode("r1bqkbnr/pppp1ppp/2n5/4p3/4P3/5N2/PPPP1PPP/RNBQKB1R w KQkq - 2 3").getOrThrow()
        val posTransposedClock = FenCodec.decode("r1bqkbnr/pppp1ppp/2n5/4p3/4P3/5N2/PPPP1PPP/RNBQKB1R w KQkq - 14 19").getOrThrow()
        val posDiffCastling = FenCodec.decode("r1bqkbnr/pppp1ppp/2n5/4p3/4P3/5N2/PPPP1PPP/RNBQKB1R w KQ - 2 3").getOrThrow()

        assertEquals(
            FenCodec.toNormalizedPositionKey(posClock1),
            FenCodec.toNormalizedPositionKey(posTransposedClock)
        )

        cache.putPositionEval(
            position = posClock1,
            config = cfg,
            effectiveDepth = 12,
            multiPv = 2,
            scoreWhitePov = EngineScore.Centipawns(44),
            bestMoveUci = "f1b5",
            principalVariations = listOf(
                PrincipalVariation(1, EngineScore.Centipawns(44), listOf("f1b5")),
                PrincipalVariation(2, EngineScore.Centipawns(15), listOf("d2d4"))
            )
        )
        cache.putMoveClassification(
            parentPosition = posClock1,
            moveUci = "f1b5",
            config = cfg,
            effectiveDepth = 12,
            multiPv = 2,
            classification = MoveClassification.BEST,
            wpBefore = 0.52,
            wpAfter = 0.54,
            accuracy = 97.5,
            whiteCpBefore = 35,
            whiteCpAfter = 44,
            scoreAfterWhitePov = EngineScore.Centipawns(44),
            bestMoveBeforeUci = "f1b5"
        )

        val posHit = cache.getPositionEval(posTransposedClock, cfg)
        assertNotNull("Transposed position with different halfmove/fullmove clocks must hit", posHit)
        assertEquals(EngineScore.Centipawns(44), posHit!!.scoreWhitePov)

        val classHit = cache.getMoveClassification(posTransposedClock, "f1b5", cfg)
        assertNotNull(classHit)
        assertEquals(MoveClassification.BEST, classHit!!.classification)

        assertNull("Different castling rights must miss cache", cache.getPositionEval(posDiffCastling, cfg))
        cache.closeForTesting()
    }

    @Test
    fun variationOnDemand_analyzesSinglePosition_revisitIsInstant_andRapidDoubleMoveCancelsStale() = runTest(testDispatcher) {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val dbFile = File(tempDir, "variation_test.db")
        val cache = AnalysisCache.createForTesting(dbFile, app, ioDispatcher = testDispatcher)
        val goCount = AtomicInteger(0)
        val manager = createMockEngineManager(
            app = app,
            nativeLibDir = File(tempDir, "lib_var"),
            cache = cache,
            onGo = { _, _ -> goCount.incrementAndGet() }
        )
        val vm = ChessLabViewModel(app).apply {
            parseDispatcher = testDispatcher
            analysisDispatcher = testDispatcher
            soundController = CacheTestSoundController()
            attachAnalysisCache(cache)
            attachStockfishManager(manager)
        }

        vm.importPgnText("1. e4 e5 2. Nf3 Nc6 *")
        advanceUntilIdle()
        val baselineGoCount = goCount.get()
        assertEquals(5, baselineGoCount)

        // Go to ply 1 (1. e4) and play variation move 1... c5
        vm.goToMainlinePly(1)
        advanceUntilIdle()
        assertEquals(baselineGoCount, goCount.get())

        vm.onSquareTapped(Square.parse("c7")!!)
        vm.onSquareTapped(Square.parse("c5")!!)
        advanceUntilIdle()

        // Parent (after 1. e4) is already cached, so Stockfish analyzes ONLY 1 new child position!
        assertEquals(baselineGoCount + 1, goCount.get())
        assertTrue(vm.uiState.value.isExploring)
        assertTrue(vm.uiState.value.currentMoveFeedback is MoveFeedbackState.Cached)
        assertEquals(4, vm.uiState.value.game.moves.size)

        // Return to mainline then revisit the variation -> instant from cache, ZERO engine calls!
        vm.returnToMainline()
        advanceUntilIdle()
        assertFalse(vm.uiState.value.isExploring)
        vm.goToBranchOffset(1)
        advanceUntilIdle()
        assertEquals("Revisiting cached variation must issue zero new Stockfish queries", baselineGoCount + 1, goCount.get())
        assertTrue(vm.uiState.value.currentMoveFeedback is MoveFeedbackState.Cached)

        // Rapid double-move cancellation check:
        // Use a blocking gate on 1... d5 so 1... d5 stalls in Analyzing..., then interrupt with 1... c6.
        val blockFirstSearch = CountDownLatch(1)
        val releaseFirstSearch = CountDownLatch(1)
        val blockedFirst = java.util.concurrent.atomic.AtomicBoolean(false)
        val libDir2 = File(tempDir, "lib_cancel").apply {
            mkdirs()
            File(this, "libstockfish.so").writeBytes(fakeElfBytes())
        }
        val gatingManager = StockfishEngineManager(
            storageManager = StockfishStorageManager(
                context = app,
                nativeLibDirProvider = { libDir2.absolutePath },
                supportedAbisProvider = { listOf("arm64-v8a") },
                ioDispatcher = testDispatcher
            ),
            uciEngine = StockfishUciEngine(
                launcher = EngineProcessLauncher { _, _ ->
                    var curFen = ""
                    ScriptedEngineProcess(
                        onStop = { releaseFirstSearch.countDown() }
                    ) { cmd, enqueue ->
                        when {
                            cmd == "uci" -> enqueue("uciok")
                            cmd == "isready" -> enqueue("readyok")
                            cmd.startsWith("position fen ") -> curFen = cmd.removePrefix("position fen ").trim()
                            cmd.startsWith("go ") -> {
                                if (curFen.contains("3p4") && blockedFirst.compareAndSet(false, true)) {
                                    // Position after 1... d5: notify test, wait until cancelled/stopped
                                    blockFirstSearch.countDown()
                                    releaseFirstSearch.await(2, TimeUnit.SECONDS)
                                    enqueue("info depth 12 multipv 1 score cp -999 nodes 100 pv d2d4")
                                    enqueue("bestmove d2d4")
                                } else {
                                    enqueue("info depth 12 multipv 1 score cp -45 nodes 500 pv g1f3")
                                    enqueue("info depth 12 multipv 2 score cp -20 nodes 500 pv d2d4")
                                    enqueue("bestmove g1f3")
                                }
                            }
                        }
                    }
                },
                ioDispatcher = Dispatchers.IO
            ),
            analysisCache = cache
        )

        val vmCancel = ChessLabViewModel(app).apply {
            parseDispatcher = testDispatcher
            analysisDispatcher = testDispatcher
            soundController = CacheTestSoundController()
            attachAnalysisCache(cache)
            attachStockfishManager(gatingManager)
        }
        vmCancel.importPgnText("1. e4 e5 *")
        advanceUntilIdle()
        vmCancel.goToMainlinePly(1)
        runCurrent()

        // Play first variation move 1... d5 -> enters Analyzing state and hits latch
        vmCancel.onSquareTapped(Square.parse("d7")!!)
        vmCancel.onSquareTapped(Square.parse("d5")!!)
        runCurrent()
        val fb = vmCancel.uiState.value.currentMoveFeedback
        assertTrue(
            "Expected Analyzing, got=$fb exploring=${vmCancel.uiState.value.isExploring} " +
                "assets=${gatingManager.storageManager.findInstalledAssets()} " +
                "running=${gatingManager.uciEngine.isRunning} " +
                "fen=${vmCancel.uiState.value.currentPosition.toFen()}",
            fb is MoveFeedbackState.Analyzing
        )
        val startDeadline = System.currentTimeMillis() + 2_000L
        while (blockFirstSearch.count > 0L && System.currentTimeMillis() < startDeadline) {
            Thread.sleep(10)
            runCurrent()
        }
        assertTrue(
            "Expected 1... d5 search to reach blocking engine gate (feedback=${vmCancel.uiState.value.currentMoveFeedback})",
            blockFirstSearch.count == 0L
        )

        // Before 1... d5 completes, user steps back to ply 1 and plays 1... c6!
        vmCancel.goToMainlinePly(1)
        vmCancel.onSquareTapped(Square.parse("c7")!!)
        vmCancel.onSquareTapped(Square.parse("c6")!!)
        advanceUntilIdle()

        // Wait briefly for IO search of 1... c6 to complete cleanly
        val deadline = System.currentTimeMillis() + 3_000L
        while (vmCancel.uiState.value.currentMoveFeedback !is MoveFeedbackState.Cached && System.currentTimeMillis() < deadline) {
            Thread.sleep(20)
            advanceUntilIdle()
        }

        val finalFeedback = vmCancel.uiState.value.currentMoveFeedback
        assertTrue("Expected Cached feedback for 1... c6, got $finalFeedback", finalFeedback is MoveFeedbackState.Cached)
        // After 1... c6, White is to move, so engine score cp -45 is White POV -45cp (NOT stale -999cp from 1... d5)
        assertEquals(EngineScore.Centipawns(-45), (finalFeedback as MoveFeedbackState.Cached).score)
        assertFalse(vmCancel.uiState.value.variationFeedbacks.values.any { it is MoveFeedbackState.Analyzing })

        cache.closeForTesting()
    }

    @Test
    fun depthChange_reanalyzesOnlyShallowPliesOnIncrease_andReusesOnDecrease() = runTest(testDispatcher) {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val dbFile = File(tempDir, "depth_test.db")
        val cache = AnalysisCache.createForTesting(dbFile, app, ioDispatcher = testDispatcher)
        val pgn = "1. e4 e5 2. Nf3 Nc6 *"
        val parsed = (com.example.chesslab.chess.pgn.PgnParser.parse(pgn)
            as com.example.chesslab.chess.model.PgnImportResult.Success).games.first()

        // Pre-seed plies 0..2 at depth 16, plies 3..4 at depth 12 (default multiPv = 3)
        val cfg16 = StockfishEngineConfig(skillLevel = 20, depth = 16, moveTimeMs = null, multiPv = 3)
        val cfg12 = StockfishEngineConfig(skillLevel = 20, depth = 12, moveTimeMs = null, multiPv = 3)
        for (ply in 0..4) {
            val depth = if (ply <= 2) 16 else 12
            val cfg = if (ply <= 2) cfg16 else cfg12
            cache.putPositionEval(
                position = parsed.positionAtPly(ply),
                config = cfg,
                effectiveDepth = depth,
                multiPv = 3,
                scoreWhitePov = EngineScore.Centipawns(20),
                bestMoveUci = "e2e4",
                principalVariations = listOf(PrincipalVariation(1, EngineScore.Centipawns(20), listOf("e2e4")))
            )
            if (ply > 0) {
                val gm = parsed.moves[ply - 1]
                cache.putMoveClassification(
                    parentPosition = parsed.positionAtPly(ply - 1),
                    moveUci = gm.move.uci,
                    config = cfg,
                    effectiveDepth = depth,
                    multiPv = 3,
                    classification = MoveClassification.BEST,
                    wpBefore = 0.51,
                    wpAfter = 0.51,
                    accuracy = 98.0,
                    whiteCpBefore = 20,
                    whiteCpAfter = 20,
                    scoreAfterWhitePov = EngineScore.Centipawns(20),
                    bestMoveBeforeUci = gm.move.uci
                )
            }
        }

        val goCount = AtomicInteger(0)
        val manager = createMockEngineManager(
            app = app,
            nativeLibDir = File(tempDir, "lib_depth"),
            cache = cache,
            scoreProvider = { _, _ -> 30 to 16 },
            onGo = { _, _ -> goCount.incrementAndGet() }
        )
        val vm = ChessLabViewModel(app).apply {
            parseDispatcher = testDispatcher
            analysisDispatcher = testDispatcher
            soundController = CacheTestSoundController()
            attachAnalysisCache(cache)
            attachStockfishManager(manager)
        }

        // Import at default depth 12: all 5 positions already have depth >= 12 -> 0 queries!
        vm.importPgnText(pgn)
        advanceUntilIdle()
        assertEquals(0, goCount.get())

        // Increase depth 12 -> 16: only plies 3 and 4 (depth 12 < 16) should query Stockfish!
        vm.setStockfishDepth(16)
        advanceUntilIdle()
        assertEquals("Only the 2 shallow positions (plies 3 & 4) should be re-analyzed at depth 16", 2, goCount.get())
        assertEquals(MainlineAnalysisState.Completed(4), vm.uiState.value.mainlineAnalysisState)

        // Decrease depth 16 -> 10: reuses depth-16 entries -> 0 queries!
        vm.setStockfishDepth(10)
        advanceUntilIdle()
        assertEquals(2, goCount.get())

        cache.closeForTesting()
    }

    @Test
    fun lruEviction_evictsOldestAccessedEntriesAndPreservesRecentlyTouched() = runTest(testDispatcher) {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val dbFile = File(tempDir, "lru_test.db")
        var fakeTime = 1_000L
        val cache = AnalysisCache.createForTesting(
            dbFile = dbFile,
            context = app,
            ioDispatcher = testDispatcher,
            maxPositionEntries = 5,
            maxClassificationEntries = 5,
            clock = { fakeTime += 10L; fakeTime }
        )
        val cfg = StockfishEngineConfig(skillLevel = 20, depth = 12, moveTimeMs = null, multiPv = 2)

        // Build 7 distinct legal positions from STARTING
        val positions = mutableListOf(Position.STARTING)
        val openingMoves = ChessRules.legalMoves(Position.STARTING).take(6)
        for (m in openingMoves) {
            positions.add(ChessRules.applyMove(Position.STARTING, m).getOrThrow().position)
        }

        // Insert first 5 positions
        for (i in 0..4) {
            cache.putPositionEval(
                position = positions[i],
                config = cfg,
                effectiveDepth = 12,
                multiPv = 2,
                scoreWhitePov = EngineScore.Centipawns(i * 10),
                bestMoveUci = "e2e4",
                principalVariations = emptyList()
            )
        }
        // Touch positions[0] so its lastAccessAt becomes newer than positions[1] & positions[2]
        assertNotNull(cache.getPositionEval(positions[0], cfg))

        // Insert positions[5] and positions[6], then enforce eviction
        for (i in 5..6) {
            cache.putPositionEval(
                position = positions[i],
                config = cfg,
                effectiveDepth = 12,
                multiPv = 2,
                scoreWhitePov = EngineScore.Centipawns(i * 10),
                bestMoveUci = "e2e4",
                principalVariations = emptyList()
            )
        }
        cache.enforceEvictionNow()

        val stats = cache.refreshStats()
        assertTrue("Expected count <= 5 after LRU eviction, got ${stats.positionCount}", stats.positionCount <= 5)
        assertNull("Oldest untouched entry positions[1] should be evicted", cache.getPositionEval(positions[1], cfg))
        assertNotNull("Recently accessed entry positions[0] should survive eviction", cache.getPositionEval(positions[0], cfg))
        assertNotNull("Newest entry positions[6] should survive eviction", cache.getPositionEval(positions[6], cfg))

        cache.closeForTesting()
    }

    @Test
    fun settingsClearCache_confirmationClearsStatsAndTurnStatusBarShowsNeutralDash() {
        var cleared = false
        val statsState = androidx.compose.runtime.mutableStateOf(
            AnalysisCacheStats(positionCount = 42, classificationCount = 41, sizeBytes = 128 * 1024L)
        )
        val feedbackState = androidx.compose.runtime.mutableStateOf<MoveFeedbackState>(
            MoveFeedbackState.Cached(MoveClassification.BEST, EngineScore.Centipawns(35), 96.0)
        )

        composeRule.setContent {
            androidx.compose.foundation.layout.Column {
                TurnStatusBar(
                    sideToMove = PieceColor.BLACK,
                    fullMoveNumber = 1,
                    status = GameStatus.Active,
                    isExploring = false,
                    moveFeedback = feedbackState.value,
                    showMoveFeedback = true
                )
                SettingsSheet(
                    settings = UserSettings(),
                    hasExplorationBranch = false,
                    hasImportedGame = true,
                    onToggleDarkTheme = {},
                    onSelectPalette = {},
                    onToggleCoordinates = {},
                    onToggleLegalMoves = {},
                    onToggleGameInfo = {},
                    onToggleReducedMotion = {},
                    onSelectPerspective = {},
                    onToggleSoundMaster = {},
                    onToggleSoundMove = {},
                    onToggleSoundCapture = {},
                    onToggleSoundCheckMate = {},
                    onToggleSoundGameEnd = {},
                    onToggleSoundNavigation = {},
                    onSoundVolumeChange = {},
                    onPreviewSound = {},
                    onCopyPgn = {},
                    onExportOriginal = {},
                    onExportVariation = {},
                    onResetBoard = {},
                    onClearGame = {},
                    analysisCacheStats = statsState.value,
                    onClearAnalysisCache = {
                        cleared = true
                        statsState.value = AnalysisCacheStats()
                        feedbackState.value = MoveFeedbackState.Unanalyzed
                    },
                    onDismiss = {}
                )
            }
        }

        composeRule.onNodeWithTag("turn_classification_badge").assertIsDisplayed()
        composeRule.onNodeWithTag("turn_eval_chip").assertTextContains("+0.4", substring = true)
        composeRule.onNodeWithTag("analysis_cache_stats").assertTextContains("128 KB, 42 positions")

        // Click Clear analysis cache -> opens confirmation dialog -> confirm -> resets stats & UI feedback
        composeRule.onNodeWithTag("clear_analysis_cache_button").performClick()
        composeRule.onNodeWithTag("clear_cache_confirm_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("confirm_clear_cache_button").performClick()
        composeRule.waitForIdle()

        assertTrue(cleared)
        composeRule.onNodeWithTag("analysis_cache_stats").assertTextEquals("0 KB, 0 positions")
        composeRule.onNodeWithTag("turn_feedback_unanalyzed").assertIsDisplayed()
    }
}
