package com.example.chesslab

import android.app.Application
import android.content.Context
import android.graphics.drawable.VectorDrawable
import androidx.core.content.ContextCompat
import androidx.test.core.app.ApplicationProvider
import com.example.R
import com.example.chesslab.audio.ChessSoundController
import com.example.chesslab.audio.ChessSoundPlayer
import com.example.chesslab.audio.SoundEvent
import com.example.chesslab.chess.analysis.EngineScore
import com.example.chesslab.chess.analysis.MoveClassification
import com.example.chesslab.chess.analysis.MoveClassifier
import com.example.chesslab.chess.analysis.OpeningBook
import com.example.chesslab.chess.analysis.stockfish.EngineProcessHandle
import com.example.chesslab.chess.analysis.stockfish.EngineProcessLauncher
import com.example.chesslab.chess.analysis.stockfish.StockfishEngineConfig
import com.example.chesslab.chess.analysis.stockfish.StockfishEngineManager
import com.example.chesslab.chess.analysis.stockfish.StockfishError
import com.example.chesslab.chess.analysis.stockfish.StockfishException
import com.example.chesslab.chess.analysis.stockfish.StockfishState
import com.example.chesslab.chess.analysis.stockfish.StockfishStorageManager
import com.example.chesslab.chess.analysis.stockfish.StockfishUciEngine
import com.example.chesslab.chess.analysis.stockfish.UciParser
import com.example.chesslab.data.UserSettings
import com.example.chesslab.ui.components.classificationDrawableRes
import com.example.chesslab.ui.state.ChessLabViewModel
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

private class RecordingSoundController : ChessSoundController {
    val played = mutableListOf<SoundEvent>()
    override fun play(event: SoundEvent, settings: UserSettings, isNavigation: Boolean, forcePreview: Boolean) {
        played.add(event)
    }

    override fun playMoveThenTerminal(
        moveEvent: SoundEvent,
        terminalEvent: SoundEvent,
        settings: UserSettings,
        isNavigation: Boolean
    ) {
        played.add(moveEvent)
        played.add(terminalEvent)
    }

    override fun setAppInBackground(inBackground: Boolean) = Unit
    override fun stopAll() = Unit
    override fun release() = Unit
}

private class FakeEngineProcess(
    private val responder: (String) -> List<String>
) : EngineProcessHandle {
    val receivedCommands = mutableListOf<String>()
    private val outputQueue = LinkedBlockingQueue<String>()

    @Volatile
    override var isAlive: Boolean = true

    override fun writeLine(line: String) {
        if (!isAlive) throw StockfishException(StockfishError.ProcessDied("Dead"))
        receivedCommands.add(line)
        responder(line).forEach { outputQueue.offer(it) }
        if (line == "quit") {
            isAlive = false
        }
    }

    override fun readLine(timeoutMs: Long): String? =
        outputQueue.poll(timeoutMs.coerceAtMost(50L), TimeUnit.MILLISECONDS)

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
class StockfishIntegrationTest {

    private val testDispatcher = StandardTestDispatcher()
    private lateinit var tempDir: File

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        tempDir = File.createTempFile("sf_test_", "").apply {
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
    fun classificationAssets_all11StandardDrawablesAndBrilliantSoundExist() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertEquals(11, MoveClassification.entries.size)
        for (c in MoveClassification.entries) {
            val resId = classificationDrawableRes(c)
            val drawable = ContextCompat.getDrawable(context, resId)
            assertNotNull("Missing drawable for $c", drawable)
            assertTrue("Expected VectorDrawable for $c", drawable is VectorDrawable)
        }
        val brilliantResId = ChessSoundPlayer.RAW_RESOURCE_MAP[SoundEvent.BRILLIANT]
        assertEquals(R.raw.brilliant, brilliantResId)
        context.resources.openRawResource(brilliantResId!!).use {
            assertTrue("brilliant sound must be non-empty", it.readBytes().isNotEmpty())
        }
    }

    @Test
    fun storageManager_resolvesBundledNativeLibraryAndErrorsWhenMissing() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Application>()

        // 1) Missing libstockfish.so -> returns BinaryNotBundled("Stockfish binary not bundled")
        val missingDir = File(tempDir, "missing_lib").apply { mkdirs() }
        val missingMgr = StockfishStorageManager(
            context = context,
            nativeLibDirProvider = { missingDir.absolutePath },
            supportedAbisProvider = { listOf("arm64-v8a") }
        )
        assertNull(missingMgr.findInstalledAssets())
        val missingResult = missingMgr.ensureEngineReady()
        assertTrue(missingResult.isFailure)
        val missingErr = (missingResult.exceptionOrNull() as StockfishException).error
        assertTrue(missingErr is StockfishError.BinaryNotBundled)
        assertEquals("Stockfish binary not bundled", missingErr.message)

        // 2) Invalid/empty libstockfish.so -> rejected
        val invalidDir = File(tempDir, "invalid_lib").apply { mkdirs() }
        File(invalidDir, "libstockfish.so").writeBytes(byteArrayOf(0x00, 0x01, 0x02))
        val invalidMgr = StockfishStorageManager(
            context = context,
            nativeLibDirProvider = { invalidDir.absolutePath },
            supportedAbisProvider = { listOf("arm64-v8a") }
        )
        assertNull(invalidMgr.findInstalledAssets())
        assertTrue((invalidMgr.ensureEngineReady().exceptionOrNull() as StockfishException).error is StockfishError.IoFailure)

        // 3) Valid ELF binary in nativeLibraryDir -> ready without network or filesDir copy
        val validDir = File(tempDir, "valid_lib").apply { mkdirs() }
        val expectedFile = File(validDir, "libstockfish.so").apply { writeBytes(fakeElfBytes()) }
        val validMgr = StockfishStorageManager(
            context = context,
            nativeLibDirProvider = { validDir.absolutePath },
            supportedAbisProvider = { listOf("arm64-v8a") }
        )
        val assets = validMgr.ensureEngineReady().getOrThrow()
        assertEquals(expectedFile.absolutePath, assets.enginePath)
        assertEquals("arm64-v8a", assets.abi)
        assertTrue(validMgr.state.value is StockfishState.Ready)
    }

    @Test
    fun uciEngine_handshakeOptionsParsingStopAndQuit() = runBlocking {
        val fakeProc = FakeEngineProcess { cmd ->
            when {
                cmd == "uci" -> listOf("id name Stockfish Test", "uciok")
                cmd == "isready" -> listOf("readyok")
                cmd.startsWith("go ") -> listOf(
                    "info depth 10 seldepth 14 multipv 1 score cp 42 nodes 12345 pv e2e4 e7e5",
                    "info depth 10 seldepth 12 multipv 2 score mate 3 nodes 12345 pv d2d4 d7d5",
                    "bestmove e2e4 ponder e7e5"
                )
                else -> emptyList()
            }
        }
        val engine = StockfishUciEngine(EngineProcessLauncher { _, _ -> fakeProc })
        val cfg = StockfishEngineConfig(skillLevel = 12, depth = 10, moveTimeMs = 500L, multiPv = 2)

        assertTrue(engine.start("/fake/libstockfish.so", config = cfg).isSuccess)
        assertTrue(engine.isRunning)
        assertTrue(fakeProc.receivedCommands.contains("setoption name Skill Level value 12"))
        assertTrue(fakeProc.receivedCommands.contains("setoption name MultiPV value 2"))

        val result = engine.analyzePosition(
            fen = "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1",
            config = cfg
        ).getOrThrow()

        assertEquals("e2e4", result.bestMove)
        assertEquals("e7e5", result.ponderMove)
        assertEquals(EngineScore.Centipawns(42), result.infosByMultiPv[1]?.score)
        assertEquals(EngineScore.MateIn(3), result.infosByMultiPv[2]?.score)
        assertTrue(fakeProc.receivedCommands.contains("go movetime 500"))

        engine.quit()
        assertFalse(engine.isRunning)

        // Direct UciParser check
        val parsed = UciParser.parseInfo("info depth 18 multipv 1 score cp -125 lowerbound nodes 99999 nps 50000 pv c7c5 g1f3")
        assertNotNull(parsed)
        assertEquals(18, parsed!!.depth)
        assertTrue(parsed.isLowerBound)
        assertEquals(EngineScore.Centipawns(-125), parsed.score)
        assertEquals(listOf("c7c5", "g1f3"), parsed.pv)
    }

    @Test
    fun moveClassifier_winProbabilityThresholdsMateHandlingAndAccuracy() {
        val white = com.example.chesslab.chess.model.PieceColor.WHITE
        val black = com.example.chesslab.chess.model.PieceColor.BLACK

        // 1. Forced single legal move
        assertEquals(
            MoveClassification.FORCED,
            MoveClassifier.classify(
                mover = white,
                playedMoveUci = "e2e4",
                bestMoveBeforeUci = "e2e4",
                whiteCpBefore = 0,
                whiteCpAfter = 0,
                legalMovesCount = 1
            )
        )

        // 2. Book move fires ONLY when in book (no ply-count heuristic fallback)
        assertEquals(
            MoveClassification.BOOK,
            MoveClassifier.classify(
                mover = white,
                playedMoveUci = "g1f3",
                bestMoveBeforeUci = "e2e4",
                whiteCpBefore = 25,
                whiteCpAfter = 20,
                plyNumber = 3,
                isBookMove = true
            )
        )
        assertEquals(
            MoveClassification.GOOD,
            MoveClassifier.classify(
                mover = white,
                playedMoveUci = "a2a3",
                bestMoveBeforeUci = "e2e4",
                whiteCpBefore = 25,
                whiteCpAfter = 0,
                plyNumber = 3,
                isBookMove = false
            )
        )

        // 3. Hanging queen (+1.0 -> -8.0, 900 cp net material loss) -> BLUNDER
        assertEquals(
            MoveClassification.BLUNDER,
            MoveClassifier.classify(
                mover = white,
                playedMoveUci = "d1h5",
                bestMoveBeforeUci = "g1f3",
                whiteCpBefore = 100,
                whiteCpAfter = -800,
                netMaterialLossCp = 900
            )
        )

        // 4. +10 -> +8 and +15 -> +5 while already winning -> NEVER BLUNDER
        val tenToEight = MoveClassifier.classify(
            mover = white,
            playedMoveUci = "a2a3",
            bestMoveBeforeUci = "d1d8",
            whiteCpBefore = 1000,
            whiteCpAfter = 800
        )
        assertTrue("Expected +10 -> +8 not to be BLUNDER, got $tenToEight", tenToEight != MoveClassification.BLUNDER)

        val fifteenToFive = MoveClassifier.classify(
            mover = white,
            playedMoveUci = "a2a3",
            bestMoveBeforeUci = "d1d8",
            whiteCpBefore = 1500,
            whiteCpAfter = 500
        )
        assertTrue("Expected +15 -> +5 not to be BLUNDER, got $fifteenToFive", fifteenToFive != MoveClassification.BLUNDER)

        // 5. Missed mate-in-1 (MateIn(1) -> +50cp) -> MISS (never BLUNDER)
        val whiteMate1Cp = MoveClassifier.toWhiteCentipawns(EngineScore.MateIn(1), white)!!
        assertEquals(
            MoveClassification.MISS,
            MoveClassifier.classify(
                mover = white,
                playedMoveUci = "a2a3",
                bestMoveBeforeUci = "d1h5",
                whiteCpBefore = whiteMate1Cp,
                whiteCpAfter = 50
            )
        )

        // 6. Mate-in-2 -> Mate-in-3 (non-PV1 forced mate continuation) -> EXCELLENT (not BEST, not MISTAKE/BLUNDER)
        val blackMate2Before = MoveClassifier.toWhiteCentipawns(EngineScore.MateIn(2), black)!! // -99800
        val blackMate3After = MoveClassifier.toWhiteCentipawns(EngineScore.MateIn(-3), white)!! // -99700
        assertEquals(
            MoveClassification.EXCELLENT,
            MoveClassifier.classify(
                mover = black,
                playedMoveUci = "d8h4",
                bestMoveBeforeUci = "d8e7",
                whiteCpBefore = blackMate2Before,
                whiteCpAfter = blackMate3After
            )
        )

        // 7. MateIn(0) checkmate delivered by White -> White Cp = +100_000
        assertEquals(
            MoveClassifier.MATE_BASE_CP,
            MoveClassifier.toWhiteCentipawns(EngineScore.MateIn(0), black)
        )

        // 8. Sound queen sacrifice in contested position -> BRILLIANT
        assertEquals(
            MoveClassification.BRILLIANT,
            MoveClassifier.classify(
                mover = white,
                playedMoveUci = "d1h5",
                bestMoveBeforeUci = "d1h5",
                whiteCpBefore = 350,
                whiteCpAfter = 360,
                isMaterialSacrifice = true
            )
        )

        // 9. Sacrifice when already crushing (+12.0) -> NOT BRILLIANT
        val crushingSac = MoveClassifier.classify(
            mover = white,
            playedMoveUci = "d1h7",
            bestMoveBeforeUci = "d1h7",
            whiteCpBefore = 1200,
            whiteCpAfter = 1190,
            isMaterialSacrifice = true
        )
        assertTrue("Already winning +12 sacrifice should not be BRILLIANT, got $crushingSac", crushingSac != MoveClassification.BRILLIANT)

        // 10. Unique move via MultiPV #2 gap -> GREAT
        assertEquals(
            MoveClassification.GREAT,
            MoveClassifier.classify(
                mover = white,
                playedMoveUci = "e4e5",
                bestMoveBeforeUci = "e4e5",
                whiteCpBefore = 260,
                whiteCpAfter = 260,
                secondBestWhiteCpBefore = -60
            )
        )

        // 11. Accuracy comparison: clean game (~90%+) vs game with blunders (~50-75%)
        val cleanAccuracies = listOf(
            MoveClassifier.computeMoveAccuracy(white, 20, 20)!!,
            MoveClassifier.computeMoveAccuracy(white, 25, 20)!!,
            MoveClassifier.computeMoveAccuracy(white, 40, 35)!!,
            MoveClassifier.computeMoveAccuracy(white, 60, 50)!!
        )
        val cleanAvg = MoveClassifier.averageAccuracy(cleanAccuracies)!!
        assertTrue("Clean game accuracy should be >= 90%, was $cleanAvg", cleanAvg >= 90.0)

        val blunderGameAccuracies = listOf(
            MoveClassifier.computeMoveAccuracy(white, 20, 20)!!,
            MoveClassifier.computeMoveAccuracy(white, 50, -350)!!,
            MoveClassifier.computeMoveAccuracy(white, -300, -900)!!,
            MoveClassifier.computeMoveAccuracy(white, 0, -450)!!
        )
        val blunderAvg = MoveClassifier.averageAccuracy(blunderGameAccuracies)!!
        assertTrue("Blunder game accuracy should be well below clean game ($blunderAvg vs $cleanAvg)", blunderAvg in 40.0..75.0)
    }

    @Test
    fun stockfishManager_cachesFenEvaluationsAcrossConsecutiveMoves() = runTest(testDispatcher) {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val nativeLibDir = File(tempDir, "cache_lib").apply { mkdirs() }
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
                    FakeEngineProcess { cmd ->
                        when {
                            cmd == "uci" -> listOf("uciok")
                            cmd == "isready" -> listOf("readyok")
                            cmd.startsWith("go ") -> {
                                goCommandCount++
                                listOf(
                                    "info depth 12 multipv 1 score cp 25 nodes 1000 pv e2e4 e7e5",
                                    "info depth 12 multipv 2 score cp 15 nodes 1000 pv d2d4 d7d5",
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
            soundController = RecordingSoundController()
            attachStockfishManager(manager)
        }
        vm.importPgnText("1. e4 e5 2. Nf3 Nc6 *")
        advanceUntilIdle()

        vm.analyzeGame()
        advanceUntilIdle()

        // 4 plies -> 5 distinct positions -> at most 5 UCI `go` searches (instead of 8)!
        assertEquals(5, goCommandCount)
        assertEquals(4, vm.uiState.value.moveClassifications.size)
        assertNotNull(vm.uiState.value.whiteAccuracy)
        assertNotNull(vm.uiState.value.blackAccuracy)

        // Navigating to an already-analyzed ply restores cached classification & score without extra searches.
        vm.goToMainlinePly(2)
        advanceUntilIdle()
        assertEquals(5, goCommandCount)
        assertNotNull(vm.uiState.value.lastMoveClassification)
        assertNotNull(vm.uiState.value.lastEvaluationScore)
    }

    @Test
    fun openingBook_najdorfNonBookDeviationTranspositionsAndViewModel() = runTest(testDispatcher) {
        val context = ApplicationProvider.getApplicationContext<Application>()
        OpeningBook.initialize(context, testDispatcher)
        assertTrue("Expected ~3,500+ openings loaded", OpeningBook.entryCount > 3500)

        // 1. Najdorf line: 1. e4 c5 2. Nf3 d6 3. d4 cxd4 4. Nxd4 Nf6 5. Nc3 a6
        val najdorfResult = com.example.chesslab.chess.pgn.PgnParser.parse(
            "1. e4 c5 2. Nf3 d6 3. d4 cxd4 4. Nxd4 Nf6 5. Nc3 a6 *"
        ) as com.example.chesslab.chess.model.PgnImportResult.Success
        val najdorfGame = najdorfResult.games.first()

        var posBefore = najdorfGame.initialPosition
        for (gm in najdorfGame.moves) {
            assertTrue(
                "Expected ${gm.san} (${gm.move.uci}) at ply ${gm.ply} to be in book",
                OpeningBook.isBookMove(posBefore, gm.move.uci)
            )
            assertEquals(
                MoveClassification.BOOK,
                MoveClassifier.classify(
                    mover = gm.side,
                    playedMoveUci = gm.move.uci,
                    bestMoveBeforeUci = "a1a2",
                    whiteCpBefore = 20,
                    whiteCpAfter = -120,
                    plyNumber = gm.ply,
                    positionBefore = posBefore
                )
            )
            posBefore = gm.resultingPosition
        }

        val najdorfInfo = OpeningBook.lookup(posBefore)
        assertNotNull("Expected Najdorf opening lookup hit", najdorfInfo)
        assertEquals("B90", najdorfInfo!!.eco)
        assertTrue(najdorfInfo.name.contains("Najdorf"))

        // Clock-invariant FEN lookup
        val fenParts = posBefore.toFen().split(" ")
        val modifiedClockFen = "${fenParts[0]} ${fenParts[1]} ${fenParts[2]} ${fenParts[3]} 9 25"
        assertEquals(najdorfInfo, OpeningBook.lookup(modifiedClockFen))

        // 2. Non-book move after Najdorf (6. Ke2) is NOT classified as Book -> falls through to eval
        assertFalse(OpeningBook.isBookMove(posBefore, "e1e2"))
        val deviationLabel = MoveClassifier.classify(
            mover = com.example.chesslab.chess.model.PieceColor.WHITE,
            playedMoveUci = "e1e2",
            bestMoveBeforeUci = "c1e3",
            whiteCpBefore = 30,
            whiteCpAfter = -320,
            plyNumber = 11,
            positionBefore = posBefore
        )
        assertTrue("Non-book move must not be BOOK, got $deviationLabel", deviationLabel != MoveClassification.BOOK)
        assertEquals(MoveClassification.MISTAKE, deviationLabel)

        // 3. Transpositions: 1. c4 e6 2. Nf3 Nf6 3. d4 vs 1. d4 Nf6 2. c4 e6 3. Nf3
        val orderA = (com.example.chesslab.chess.pgn.PgnParser.parse("1. d4 Nf6 2. c4 e6 3. Nf3 *")
            as com.example.chesslab.chess.model.PgnImportResult.Success).games.first()
        val orderB = (com.example.chesslab.chess.pgn.PgnParser.parse("1. c4 e6 2. Nf3 Nf6 3. d4 *")
            as com.example.chesslab.chess.model.PgnImportResult.Success).games.first()

        val posA = orderA.moves.last().resultingPosition
        val posBeforeBLast = orderB.moves[orderB.moves.lastIndex - 1].resultingPosition
        val lastMoveB = orderB.moves.last()
        assertTrue(
            "Transposed move 3. d4 should be recognized as book",
            OpeningBook.isBookMove(posBeforeBLast, lastMoveB.move.uci)
        )
        assertEquals(OpeningBook.lookup(posA), OpeningBook.lookup(lastMoveB.resultingPosition))

        // 4. ViewModel detects and surfaces opening name on imported game without [Opening] tag
        val vm = ChessLabViewModel(context).apply {
            parseDispatcher = testDispatcher
            soundController = RecordingSoundController()
        }
        vm.importPgnText("1. e4 c5 2. Nf3 d6 3. d4 cxd4 4. Nxd4 Nf6 5. Nc3 a6 *")
        advanceUntilIdle()
        assertEquals("B90", vm.uiState.value.detectedOpening?.eco)
        assertTrue(vm.uiState.value.detectedOpening?.name?.contains("Najdorf") == true)
    }

    @Test
    fun moveClassifier_andViewModelBrilliantSoundTrigger() = runTest(testDispatcher) {
        assertEquals(
            MoveClassification.FORCED,
            MoveClassifier.classify(
                mover = com.example.chesslab.chess.model.PieceColor.WHITE,
                playedMoveUci = "e2e4",
                bestMoveBeforeUci = "e2e4",
                whiteCpBefore = 0,
                whiteCpAfter = 0,
                legalMovesCount = 1
            )
        )
        assertEquals(
            MoveClassification.BRILLIANT,
            MoveClassifier.classify(
                mover = com.example.chesslab.chess.model.PieceColor.WHITE,
                playedMoveUci = "d1h5",
                bestMoveBeforeUci = "d1h5",
                whiteCpBefore = 350,
                whiteCpAfter = 360,
                isMaterialSacrifice = true
            )
        )
        assertEquals(
            MoveClassification.BLUNDER,
            MoveClassifier.classify(
                mover = com.example.chesslab.chess.model.PieceColor.WHITE,
                playedMoveUci = "f2f3",
                bestMoveBeforeUci = "e2e4",
                whiteCpBefore = 50,
                whiteCpAfter = -500,
                netMaterialLossCp = 320
            )
        )

        // End-to-end ViewModel check resolving libstockfish.so from nativeLibraryDir -> triggers BRILLIANT MP3!
        val app = ApplicationProvider.getApplicationContext<Application>()
        val elf = fakeElfBytes()
        val nativeLibDir = File(tempDir, "native_lib").apply { mkdirs() }
        File(nativeLibDir, "libstockfish.so").writeBytes(elf)

        val audio = RecordingSoundController()
        val storage = StockfishStorageManager(
            context = app,
            nativeLibDirProvider = { nativeLibDir.absolutePath },
            supportedAbisProvider = { listOf("arm64-v8a") },
            ioDispatcher = testDispatcher
        )

        var evalCall = 0
        val manager = StockfishEngineManager(
            storageManager = storage,
            uciEngine = StockfishUciEngine(
                launcher = EngineProcessLauncher { execPath, _ ->
                    assertTrue("Must launch bundled libstockfish.so", execPath.endsWith("libstockfish.so"))
                    FakeEngineProcess { cmd ->
                        when {
                            cmd == "uci" -> listOf("uciok")
                            cmd == "isready" -> listOf("readyok")
                            cmd.startsWith("go ") -> {
                                evalCall++
                                if (evalCall == 1) {
                                    listOf(
                                        "info depth 14 multipv 1 score cp 420 nodes 2000 pv h1h7",
                                        "bestmove h1h7"
                                    )
                                } else {
                                    listOf(
                                        "info depth 14 multipv 1 score cp -430 nodes 2000 pv g8h7",
                                        "bestmove g8h7"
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

        val vm = ChessLabViewModel(app).apply {
            parseDispatcher = testDispatcher
            analysisDispatcher = testDispatcher
            soundController = audio
            attachStockfishManager(manager)
        }

        val pgn = """
            [FEN "6k1/7p/8/8/8/8/8/4K2Q w - - 0 1"]
            [Result "*"]

            1. Qxh7+ *
        """.trimIndent()
        vm.importPgnText(pgn)
        advanceUntilIdle()
        vm.goToNextMove()
        audio.played.clear()

        vm.ensureEngineReady()
        advanceUntilIdle()
        assertTrue(vm.uiState.value.stockfishState is StockfishState.Ready)

        vm.analyzeLastMove()
        advanceUntilIdle()

        assertEquals(MoveClassification.BRILLIANT, vm.uiState.value.lastMoveClassification)
        assertEquals(MoveClassification.BRILLIANT, vm.uiState.value.moveClassifications[1])
        assertTrue("Expected SoundEvent.BRILLIANT to play", SoundEvent.BRILLIANT in audio.played)
    }
}
