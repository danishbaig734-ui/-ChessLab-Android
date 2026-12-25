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
    fun classificationAssets_all15DrawablesAndBrilliantSoundExist() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        for (c in MoveClassification.entries) {
            val resId = classificationDrawableRes(c)
            val drawable = ContextCompat.getDrawable(context, resId)
            assertNotNull("Missing drawable for $c", drawable)
            assertTrue("Expected VectorDrawable for $c", drawable is VectorDrawable)
        }
        val brilliantResId = ChessSoundPlayer.RAW_RESOURCE_MAP[SoundEvent.BRILLIANT]
        assertEquals(R.raw.move_check, brilliantResId)
        context.resources.openRawResource(brilliantResId!!).use {
            assertTrue("brilliant fallback sound must be non-empty", it.readBytes().isNotEmpty())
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
        assertTrue((invalidMgr.ensureEngineReady().exceptionOrNull() as StockfishException).error is StockfishError.BinaryNotBundled)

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
                whiteCpAfter = -500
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
