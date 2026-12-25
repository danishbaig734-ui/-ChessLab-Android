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
import com.example.chesslab.chess.analysis.stockfish.StockfishDownloadConfig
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
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.SocketTimeoutException
import java.security.MessageDigest
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.GZIPOutputStream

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

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun buildTarGz(entryName: String, content: ByteArray): ByteArray {
        val baos = ByteArrayOutputStream()
        GZIPOutputStream(baos).use { gz ->
            val header = ByteArray(512)
            val nameBytes = entryName.toByteArray(Charsets.UTF_8)
            System.arraycopy(nameBytes, 0, header, 0, nameBytes.size)
            val sizeOctal = "%011o".format(content.size).toByteArray(Charsets.US_ASCII)
            System.arraycopy(sizeOctal, 0, header, 124, sizeOctal.size)
            header[156] = '0'.code.toByte()
            // checksum field filled with spaces first
            for (i in 148 until 156) header[i] = ' '.code.toByte()
            val sum = header.sumOf { it.toInt() and 0xFF }
            val chk = "%06o\u0000 ".format(sum).toByteArray(Charsets.US_ASCII)
            System.arraycopy(chk, 0, header, 148, chk.size)

            gz.write(header)
            gz.write(content)
            val pad = (512 - (content.size % 512)) % 512
            if (pad > 0) gz.write(ByteArray(pad))
            gz.write(ByteArray(1024)) // end-of-archive blocks
        }
        return baos.toByteArray()
    }

    private fun mockHttpClient(handler: (okhttp3.Request) -> Response): OkHttpClient =
        OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain -> handler(chain.request()) })
            .build()

    private fun bytesResponse(request: okhttp3.Request, bytes: ByteArray, code: Int = 200): Response =
        Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message(if (code == 200) "OK" else "ERR")
            .body(bytes.toResponseBody("application/octet-stream".toMediaType()))
            .build()

    @Test
    fun classificationAssets_all15DrawablesAndBrilliantSoundExist() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        for (c in MoveClassification.entries) {
            val resId = classificationDrawableRes(c)
            val drawable = ContextCompat.getDrawable(context, resId)
            assertNotNull("Missing drawable for $c", drawable)
            assertTrue("Expected VectorDrawable for $c", drawable is VectorDrawable)
        }
        assertEquals(R.raw.brilliant, ChessSoundPlayer.RAW_RESOURCE_MAP[SoundEvent.BRILLIANT])
        context.resources.openRawResource(R.raw.brilliant).use {
            assertTrue("brilliant.mp3 must be non-empty", it.readBytes().isNotEmpty())
        }
    }

    @Test
    fun storageManager_downloadsOnceAtomicallyAndSkipsOnRestart() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val elf = fakeElfBytes()
        val requestCount = AtomicInteger(0)
        val prefs = context.getSharedPreferences("sf_test_once_${System.nanoTime()}", Context.MODE_PRIVATE)
        val config = StockfishDownloadConfig(
            binaryUrlsByAbi = mapOf("arm64-v8a" to "https://example.com/stockfish-arm64"),
            sha256ByAbi = mapOf("arm64-v8a" to sha256Hex(elf)),
            minBinaryBytes = 64L * 1024L
        )
        val client = mockHttpClient { req ->
            requestCount.incrementAndGet()
            bytesResponse(req, elf)
        }

        val manager1 = StockfishStorageManager(
            context = context,
            initialConfig = config,
            baseDirProvider = { tempDir },
            prefs = prefs,
            httpClientFactory = { client },
            supportedAbisProvider = { listOf("arm64-v8a") },
            isNetworkAvailableProvider = { true },
            freeSpaceBytesProvider = { 500L * 1024L * 1024L }
        )

        val first = manager1.ensureEngineReady().getOrThrow()
        assertEquals(1, requestCount.get())
        assertEquals("arm64-v8a", first.abi)
        assertTrue(File(first.enginePath).exists())
        assertFalse("Temp file must not remain after atomic rename", File(tempDir, "stockfish_engine.tmp").exists())

        // Repeat call on same instance skips download.
        manager1.ensureEngineReady().getOrThrow()
        assertEquals(1, requestCount.get())

        // New manager instance simulating process death/restart finds persisted engine and skips download.
        val manager2 = StockfishStorageManager(
            context = context,
            initialConfig = config,
            baseDirProvider = { tempDir },
            prefs = prefs,
            httpClientFactory = { client },
            supportedAbisProvider = { listOf("arm64-v8a") },
            isNetworkAvailableProvider = { false }, // even offline!
            freeSpaceBytesProvider = { 500L * 1024L * 1024L }
        )
        val reused = manager2.ensureEngineReady().getOrThrow()
        assertEquals(first.enginePath, reused.enginePath)
        assertEquals(1, requestCount.get())

        // If the persisted file is deleted, falls back cleanly to download.
        File(first.enginePath).delete()
        val offlineFallback = manager2.ensureEngineReady()
        assertTrue(offlineFallback.isFailure)
        assertTrue((offlineFallback.exceptionOrNull() as StockfishException).error is StockfishError.NoNetwork)
    }

    @Test
    fun storageManager_handlesCorruptRetryHttpTimeoutDiskFullAndUnsupportedAbi() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val validElf = fakeElfBytes()
        val basePrefsName = "sf_err_${System.nanoTime()}"

        // 1) Corrupt first attempt -> deletes temp and retries -> succeeds on 2nd attempt
        val corruptCounter = AtomicInteger(0)
        val retryMgr = StockfishStorageManager(
            context = context,
            initialConfig = StockfishDownloadConfig(
                binaryUrlsByAbi = mapOf("arm64-v8a" to "https://example.com/sf"),
                maxRetries = 1
            ),
            baseDirProvider = { File(tempDir, "retry").apply { mkdirs() } },
            prefs = context.getSharedPreferences("${basePrefsName}_1", Context.MODE_PRIVATE),
            httpClientFactory = {
                mockHttpClient { req ->
                    val n = corruptCounter.incrementAndGet()
                    bytesResponse(req, if (n == 1) ByteArray(70 * 1024) { 0x00 } else validElf)
                }
            },
            supportedAbisProvider = { listOf("arm64-v8a") },
            isNetworkAvailableProvider = { true },
            freeSpaceBytesProvider = { 200L * 1024L * 1024L }
        )
        assertTrue(retryMgr.ensureEngineReady().isSuccess)
        assertEquals(2, corruptCounter.get())

        // 2) HTTP 404 error
        val httpMgr = StockfishStorageManager(
            context = context,
            initialConfig = StockfishDownloadConfig(
                binaryUrlsByAbi = mapOf("arm64-v8a" to "https://example.com/missing"),
                maxRetries = 0
            ),
            baseDirProvider = { File(tempDir, "http").apply { mkdirs() } },
            prefs = context.getSharedPreferences("${basePrefsName}_2", Context.MODE_PRIVATE),
            httpClientFactory = { mockHttpClient { req -> bytesResponse(req, ByteArray(0), code = 404) } },
            supportedAbisProvider = { listOf("arm64-v8a") },
            isNetworkAvailableProvider = { true },
            freeSpaceBytesProvider = { 200L * 1024L * 1024L }
        )
        val httpErr = (httpMgr.ensureEngineReady().exceptionOrNull() as StockfishException).error
        assertTrue(httpErr is StockfishError.HttpError && httpErr.code == 404)

        // 3) Timeout
        val timeoutMgr = StockfishStorageManager(
            context = context,
            initialConfig = StockfishDownloadConfig(
                binaryUrlsByAbi = mapOf("arm64-v8a" to "https://example.com/slow"),
                maxRetries = 0
            ),
            baseDirProvider = { File(tempDir, "timeout").apply { mkdirs() } },
            prefs = context.getSharedPreferences("${basePrefsName}_3", Context.MODE_PRIVATE),
            httpClientFactory = { mockHttpClient { throw SocketTimeoutException("timed out") } },
            supportedAbisProvider = { listOf("arm64-v8a") },
            isNetworkAvailableProvider = { true },
            freeSpaceBytesProvider = { 200L * 1024L * 1024L }
        )
        assertTrue((timeoutMgr.ensureEngineReady().exceptionOrNull() as StockfishException).error is StockfishError.Timeout)

        // 4) Disk full
        val diskMgr = StockfishStorageManager(
            context = context,
            initialConfig = StockfishDownloadConfig(
                binaryUrlsByAbi = mapOf("arm64-v8a" to "https://example.com/sf"),
                requiredFreeMarginBytes = 32L * 1024L * 1024L
            ),
            baseDirProvider = { File(tempDir, "disk").apply { mkdirs() } },
            prefs = context.getSharedPreferences("${basePrefsName}_4", Context.MODE_PRIVATE),
            httpClientFactory = { mockHttpClient { error("Should not hit network") } },
            supportedAbisProvider = { listOf("arm64-v8a") },
            isNetworkAvailableProvider = { true },
            freeSpaceBytesProvider = { 1024L }
        )
        assertTrue((diskMgr.ensureEngineReady().exceptionOrNull() as StockfishException).error is StockfishError.DiskFull)

        // 5) Unsupported ABI
        val abiMgr = StockfishStorageManager(
            context = context,
            initialConfig = StockfishDownloadConfig(
                binaryUrlsByAbi = mapOf("arm64-v8a" to "https://example.com/sf")
            ),
            baseDirProvider = { File(tempDir, "abi").apply { mkdirs() } },
            prefs = context.getSharedPreferences("${basePrefsName}_5", Context.MODE_PRIVATE),
            httpClientFactory = { mockHttpClient { error("Should not hit network") } },
            supportedAbisProvider = { listOf("mips64") },
            isNetworkAvailableProvider = { true },
            freeSpaceBytesProvider = { 200L * 1024L * 1024L }
        )
        assertTrue((abiMgr.ensureEngineReady().exceptionOrNull() as StockfishException).error is StockfishError.UnsupportedAbi)

        // 6) Tar.gz archive extraction + path-traversal rejection
        val tarDir = File(tempDir, "tar").apply { mkdirs() }
        val goodArchive = buildTarGz("stockfish/stockfish-android-arm64", validElf)
        val tarMgr = StockfishStorageManager(
            context = context,
            initialConfig = StockfishDownloadConfig(
                binaryUrlsByAbi = mapOf("arm64-v8a" to "https://example.com/stockfish.tar.gz")
            ),
            baseDirProvider = { tarDir },
            prefs = context.getSharedPreferences("${basePrefsName}_6", Context.MODE_PRIVATE),
            httpClientFactory = { mockHttpClient { req -> bytesResponse(req, goodArchive) } },
            supportedAbisProvider = { listOf("arm64-v8a") },
            isNetworkAvailableProvider = { true },
            freeSpaceBytesProvider = { 200L * 1024L * 1024L }
        )
        val extracted = tarMgr.ensureEngineReady().getOrThrow()
        assertTrue(File(extracted.enginePath).exists())

        val badArchiveFile = File(tarDir, "evil.tar.gz").apply {
            writeBytes(buildTarGz("../escape/stockfish", validElf))
        }
        val badResult = runCatching {
            tarMgr.extractArchiveSafely(badArchiveFile, tarDir, File(tarDir, "nnue"))
        }
        assertTrue("Path traversal archive must be rejected", badResult.isFailure)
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

        assertTrue(engine.start("/fake/stockfish", config = cfg).isSuccess)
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

        // End-to-end ViewModel check with fake Stockfish engine evaluating a sacrifice as best -> triggers BRILLIANT MP3!
        val app = ApplicationProvider.getApplicationContext<Application>()
        val elf = fakeElfBytes()
        val dir = File(tempDir, "vm_sf").apply { mkdirs() }
        val engineFile = File(dir, "stockfish_engine").apply { writeBytes(elf) }
        val prefs = app.getSharedPreferences("sf_vm_${System.nanoTime()}", Context.MODE_PRIVATE)
        prefs.edit()
            .putString("engine_path", engineFile.absolutePath)
            .putString("engine_abi", "arm64-v8a")
            .apply()

        var callIdx = 0
        val fakeLauncher = EngineProcessLauncher { _, _ ->
            FakeEngineProcess { cmd ->
                when {
                    cmd == "uci" -> listOf("uciok")
                    cmd == "isready" -> listOf("readyok")
                    cmd.startsWith("go ") -> {
                        callIdx++
                        if (callIdx == 1) {
                            // Before sacrifice: White's best move is Qxe5 (leaving White +400)
                            listOf(
                                "info depth 12 multipv 1 score cp 400 nodes 1000 pv d1e5",
                                "bestmove d1e5"
                            )
                        } else {
                            // After sacrifice (Black to move): -410 cp for Black -> +410 cp for White
                            listOf(
                                "info depth 12 multipv 1 score cp -410 nodes 1000 pv d7e5",
                                "bestmove d7e5"
                            )
                        }
                    }
                    else -> emptyList()
                }
            }
        }

        val audio = RecordingSoundController()
        val storage = StockfishStorageManager(
            context = app,
            baseDirProvider = { dir },
            prefs = prefs,
            supportedAbisProvider = { listOf("arm64-v8a") },
            ioDispatcher = testDispatcher
        )
        val manager = StockfishEngineManager(
            storageManager = storage,
            uciEngine = StockfishUciEngine(fakeLauncher, ioDispatcher = testDispatcher)
        )

        val vm = ChessLabViewModel(app).apply {
            parseDispatcher = testDispatcher
            soundController = audio
            attachStockfishManager(manager)
        }

        // Load a legal queen-sacrifice position where White plays Qxh7+ (queen on h7 capturable by Kxh7,
        // and Stockfish ranks it as best with +400 maintained -> BRILLIANT + brilliant.mp3!)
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

        // Update mock best move to h1h7 for this position and trigger analysis
        var evalCall = 0
        val sacrificeManager = StockfishEngineManager(
            storageManager = storage,
            uciEngine = StockfishUciEngine(
                launcher = EngineProcessLauncher { _, _ ->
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
                                    // Black to move: -430 cp for Black -> +430 cp for White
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
        vm.attachStockfishManager(sacrificeManager)
        vm.analyzeLastMove()
        advanceUntilIdle()

        assertEquals(MoveClassification.BRILLIANT, vm.uiState.value.lastMoveClassification)
        assertEquals(MoveClassification.BRILLIANT, vm.uiState.value.moveClassifications[1])
        assertTrue("Expected SoundEvent.BRILLIANT to play", SoundEvent.BRILLIANT in audio.played)
    }
}
