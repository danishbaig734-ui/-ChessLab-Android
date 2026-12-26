package com.example.chesslab

import android.app.Application
import android.content.ClipData
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.example.chesslab.data.IntentPgnExtractor
import com.example.chesslab.data.IntentPgnResult
import com.example.chesslab.ui.state.ChessLabViewModel
import com.example.chesslab.ui.state.ImportFlowState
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import kotlin.io.path.createTempDirectory

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class IntentPgnExtractorTest {

    private val testDispatcher = StandardTestDispatcher()
    private lateinit var tempDir: File

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        tempDir = createTempDirectory("chesslab_intent_pgn").toFile()
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        tempDir.deleteRecursively()
    }

    @Test
    fun extract_actionSendMovetext_returnsTrimmedPgn() = runTest(testDispatcher) {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, "\u200B  1. e4 e5 2. Nf3 Nc6 3. Bb5 a6  \uFEFF")
        }

        val res = IntentPgnExtractor.extract(app, intent, testDispatcher)
        assertTrue(res is IntentPgnResult.Success)
        assertEquals("1. e4 e5 2. Nf3 Nc6 3. Bb5 a6", (res as IntentPgnResult.Success).pgn)
    }

    @Test
    fun extract_actionSendWithWrapperTextAndUrls_extractsFromFirstTagAndTrimsTrailingUrl() = runTest(testDispatcher) {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val raw = """
            Check out this chess game!
            https://www.chess.com/game/live/123456
            [Event "Live Chess"]
            [White "Alice"]
            [Black "Bob"]
            [Result "1-0"]

            1. e4 e5 2. Qh5 Nc6 3. Bc4 Nf6 4. Qxf7# 1-0

            https://www.chess.com/analysis/game/live/123456
        """.trimIndent()
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, raw)
        }

        val res = IntentPgnExtractor.extract(app, intent, testDispatcher)
        assertTrue(res is IntentPgnResult.Success)
        val pgn = (res as IntentPgnResult.Success).pgn
        assertTrue(pgn.startsWith("[Event \"Live Chess\"]"))
        assertTrue(pgn.endsWith("4. Qxf7# 1-0"))
        assertFalse(pgn.contains("https://"))
    }

    @Test
    fun extract_clipDataTakesPrecedenceAndSkipsBlankFirstItem() = runTest(testDispatcher) {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val clip = ClipData.newPlainText("blank", "   ").apply {
            addItem(ClipData.Item("1. d4 d5 2. c4 e6"))
        }
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            clipData = clip
            putExtra(Intent.EXTRA_TEXT, "1. e4 c5")
        }

        val res = IntentPgnExtractor.extract(app, intent, testDispatcher)
        assertEquals(IntentPgnResult.Success("1. d4 d5 2. c4 e6"), res)
    }

    @Test
    fun extract_actionViewAndExtraStream_readsPgnFile() = runTest(testDispatcher) {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val pgnFile = File(tempDir, "sample.pgn").apply {
            writeText("[Event \"File Test\"]\r\n\r\n1. e4 c5 2. Nf3 d6 1/2-1/2")
        }
        val uri = Uri.fromFile(pgnFile)

        val viewIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/x-chess-pgn")
        }
        val viewRes = IntentPgnExtractor.extract(app, viewIntent, testDispatcher)
        assertTrue(viewRes is IntentPgnResult.Success)
        assertEquals("[Event \"File Test\"]\n\n1. e4 c5 2. Nf3 d6 1/2-1/2", (viewRes as IntentPgnResult.Success).pgn)

        val sendStreamIntent = Intent(Intent.ACTION_SEND).apply {
            type = "application/x-chess-pgn"
            putExtra(Intent.EXTRA_STREAM, uri)
        }
        val sendRes = IntentPgnExtractor.extract(app, sendStreamIntent, testDispatcher)
        assertEquals(viewRes, sendRes)
    }

    @Test
    fun extract_oversizedTextAndFile_rejectedGracefully() = runTest(testDispatcher) {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val hugeText = "1. e4 e5 " + "a".repeat(IntentPgnExtractor.MAX_PGN_BYTES + 100)
        val textIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, hugeText)
        }
        val textRes = IntentPgnExtractor.extract(app, textIntent, testDispatcher)
        assertTrue(textRes is IntentPgnResult.Error)

        val hugeFile = File(tempDir, "huge.pgn").apply {
            writeBytes(ByteArray(IntentPgnExtractor.MAX_PGN_BYTES + 10) { 'a'.code.toByte() })
        }
        val fileIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(Uri.fromFile(hugeFile), "text/plain")
        }
        val fileRes = IntentPgnExtractor.extract(app, fileIntent, testDispatcher)
        assertTrue(fileRes is IntentPgnResult.Error)
    }

    @Test
    fun extract_missingUri_returnsErrorWithoutCrashing() = runTest(testDispatcher) {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val missing = Uri.fromFile(File(tempDir, "does_not_exist.pgn"))
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(missing, "text/x-pgn")
        }
        val res = IntentPgnExtractor.extract(app, intent, testDispatcher)
        assertTrue(res is IntentPgnResult.Error)
    }

    @Test
    fun extract_launcherOrEmptyIntent_returnsEmpty() = runTest(testDispatcher) {
        val app = ApplicationProvider.getApplicationContext<Application>()
        assertEquals(IntentPgnResult.Empty, IntentPgnExtractor.extract(app, Intent(Intent.ACTION_MAIN), testDispatcher))
        assertEquals(
            IntentPgnResult.Empty,
            IntentPgnExtractor.extract(
                app,
                Intent(Intent.ACTION_SEND).apply { putExtra(Intent.EXTRA_TEXT, "   ") },
                testDispatcher
            )
        )
    }

    @Test
    fun viewModel_handleIncomingPgnIntent_prefillsWithoutAutoLoadingOrClearingExistingGame() = runTest(testDispatcher) {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val vm = ChessLabViewModel(app).apply {
            parseDispatcher = testDispatcher
            analysisDispatcher = testDispatcher
            autoAnalyzeMainlineOnImport = false
        }

        // Load an existing game first
        vm.importPgnText("1. d4 d5 2. c4 dxc4")
        advanceUntilIdle()
        val loadedBefore = vm.uiState.value.game
        assertEquals(4, loadedBefore.moves.size)

        // Receive a shared PGN while game is loaded
        val sharedIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, "1. e4 e5 2. Nf3 Nc6 3. Bb5 a6")
        }
        vm.handleIncomingPgnIntent(sharedIntent)
        advanceUntilIdle()

        val state = vm.uiState.value
        assertEquals(ImportFlowState.InputPgn, state.importFlowState)
        assertEquals("1. e4 e5 2. Nf3 Nc6 3. Bb5 a6", state.importDraftText)
        assertFalse(state.isImporting)
        assertFalse(state.isAnalyzingGame)
        assertEquals(loadedBefore.id, state.game.id)
        assertEquals(4, state.game.moves.size)
        assertNotNull(state.snackbarMessage)
    }

    @Test
    fun manifest_hasSingleTopExportedMainActivity_andNoStoragePermissions() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val pm = app.packageManager
        val pkgInfo = pm.getPackageInfo(
            app.packageName,
            PackageManager.GET_ACTIVITIES or PackageManager.GET_PERMISSIONS
        )
        val mainActivity = pkgInfo.activities?.firstOrNull { it.name == "com.example.MainActivity" }
        assertNotNull(mainActivity)
        assertTrue(mainActivity!!.exported)
        assertEquals(ActivityInfo.LAUNCH_SINGLE_TOP, mainActivity.launchMode)

        val sourceManifest = File("src/main/AndroidManifest.xml").readText()
        assertFalse(sourceManifest.contains("READ_EXTERNAL_STORAGE"))
        assertFalse(sourceManifest.contains("WRITE_EXTERNAL_STORAGE"))
        assertFalse(sourceManifest.contains("READ_MEDIA_IMAGES"))
        assertFalse(sourceManifest.contains("mimeType=\"*/*\""))
        assertTrue(sourceManifest.contains("android.intent.action.SEND"))
        assertTrue(sourceManifest.contains("android.intent.action.VIEW"))
    }
}
