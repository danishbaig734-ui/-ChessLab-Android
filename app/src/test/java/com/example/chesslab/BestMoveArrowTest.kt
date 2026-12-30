package com.example.chesslab

import android.app.Application
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.core.app.ApplicationProvider
import com.example.chesslab.audio.ChessSoundController
import com.example.chesslab.audio.SoundEvent
import com.example.chesslab.chess.analysis.EngineScore
import com.example.chesslab.chess.analysis.MoveClassification
import com.example.chesslab.chess.analysis.PrincipalVariation
import com.example.chesslab.chess.analysis.cache.AnalysisCache
import com.example.chesslab.chess.analysis.stockfish.EngineProcessHandle
import com.example.chesslab.chess.analysis.stockfish.EngineProcessLauncher
import com.example.chesslab.chess.analysis.stockfish.StockfishEngineConfig
import com.example.chesslab.chess.analysis.stockfish.StockfishEngineManager
import com.example.chesslab.chess.analysis.stockfish.StockfishError
import com.example.chesslab.chess.analysis.stockfish.StockfishException
import com.example.chesslab.chess.analysis.stockfish.StockfishStorageManager
import com.example.chesslab.chess.analysis.stockfish.StockfishUciEngine
import com.example.chesslab.chess.model.ChessGame
import com.example.chesslab.chess.model.DrawReason
import com.example.chesslab.chess.model.ExplorationBranch
import com.example.chesslab.chess.model.GameMove
import com.example.chesslab.chess.model.GameStatus
import com.example.chesslab.chess.model.PgnHeaders
import com.example.chesslab.chess.model.PgnImportResult
import com.example.chesslab.chess.model.PieceColor
import com.example.chesslab.chess.model.Position
import com.example.chesslab.chess.model.Square
import com.example.chesslab.chess.pgn.PgnParser
import com.example.chesslab.chess.rules.ChessRules
import com.example.chesslab.chess.rules.FenCodec
import com.example.chesslab.data.AppPreferences
import com.example.chesslab.data.SavedGamesStore
import com.example.chesslab.data.UserSettings
import com.example.chesslab.ui.components.BestMoveArrowDefaults
import com.example.chesslab.ui.components.BestMoveArrowGeometry
import com.example.chesslab.ui.components.BestMoveArrowResolver
import com.example.chesslab.ui.components.SettingsSheet
import com.example.chesslab.ui.state.ChessLabUiState
import com.example.chesslab.ui.state.ChessLabViewModel
import com.example.ui.theme.ChessLabTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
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
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs

private class ArrowTestNoOpSound : ChessSoundController {
    override fun play(event: SoundEvent, settings: UserSettings, isNavigation: Boolean, forcePreview: Boolean) = Unit
    override fun playMoveThenTerminal(moveEvent: SoundEvent, terminalEvent: SoundEvent, settings: UserSettings, isNavigation: Boolean) = Unit
    override fun setAppInBackground(inBackground: Boolean) = Unit
    override fun stopAll() = Unit
    override fun release() = Unit
}

private class CountingFakeEngineProcess(
    private val goCount: AtomicInteger,
    private val responder: (String) -> List<String>
) : EngineProcessHandle {
    private val queue = LinkedBlockingQueue<String>()

    @Volatile
    override var isAlive: Boolean = true

    override fun writeLine(line: String) {
        if (!isAlive) throw StockfishException(StockfishError.ProcessDied("Dead"))
        if (line.startsWith("go ")) {
            goCount.incrementAndGet()
        }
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
class BestMoveArrowTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val testDispatcher = StandardTestDispatcher()
    private lateinit var tempDir: File

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        tempDir = File.createTempFile("arrow_test_", "").apply {
            delete()
            mkdirs()
        }
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        tempDir.deleteRecursively()
    }

    @Test
    fun resolver_alwaysShowsForSideToMove_unlessOffOrTerminalOrMissing() {
        val start = Position.STARTING

        // White to move at initial position -> shows arrow
        val whiteArrow = BestMoveArrowResolver.resolve(
            showBestMoveArrows = true,
            currentStatus = GameStatus.Active,
            bestMoveUci = "g1f3",
            currentPosition = start
        )
        assertNotNull(whiteArrow)
        assertEquals("g1f3", whiteArrow?.uci)
        assertTrue(whiteArrow!!.isKnight)
        assertEquals(Square.parse("g3"), whiteArrow.bendSquare)

        // Black to move (including when in Check) -> shows Black's best move
        val afterE4 = ChessRules.applyMove(start, ChessRules.parseSan(start, "e4").getOrThrow()).getOrThrow().position
        val blackArrow = BestMoveArrowResolver.resolve(
            showBestMoveArrows = true,
            currentStatus = GameStatus.Check(PieceColor.BLACK),
            bestMoveUci = "e7e5",
            currentPosition = afterE4
        )
        assertNotNull(blackArrow)
        assertEquals("e7e5", blackArrow?.uci)
        assertFalse(blackArrow!!.isKnight)
        assertNull(blackArrow.bendSquare)

        // Wrong-side move UCI for side to move -> suppressed
        assertNull(
            BestMoveArrowResolver.resolve(
                showBestMoveArrows = true,
                currentStatus = GameStatus.Active,
                bestMoveUci = "e7e5",
                currentPosition = start // White to move, e7e5 is Black's move
            )
        )

        // Toggle OFF suppresses arrow
        assertNull(
            BestMoveArrowResolver.resolve(
                showBestMoveArrows = false,
                currentStatus = GameStatus.Active,
                bestMoveUci = "g1f3",
                currentPosition = start
            )
        )

        // Missing or blank bestMoveUci suppresses arrow
        assertNull(
            BestMoveArrowResolver.resolve(
                showBestMoveArrows = true,
                currentStatus = GameStatus.Active,
                bestMoveUci = "   ",
                currentPosition = start
            )
        )
        assertNull(
            BestMoveArrowResolver.resolve(
                showBestMoveArrows = true,
                currentStatus = GameStatus.Active,
                bestMoveUci = null,
                currentPosition = start
            )
        )

        // Castling best move (including e1h1 -> e1g1 normalization) produces straight arrow
        val castlePos = FenCodec.decode("r3k2r/8/8/8/8/8/8/R3K2R w KQkq - 0 1").getOrThrow()
        val castleArrow = BestMoveArrowResolver.resolve(
            showBestMoveArrows = true,
            currentStatus = GameStatus.Active,
            bestMoveUci = "E1H1",
            currentPosition = castlePos
        )
        assertNotNull(castleArrow)
        assertEquals("e1g1", castleArrow?.uci)
        assertEquals(Square.E1, castleArrow?.from)
        assertEquals(Square.G1, castleArrow?.to)
        assertFalse(castleArrow!!.isKnight)

        // Promotion best move produces straight arrow
        val promoPos = FenCodec.decode("k7/4P3/8/8/8/8/8/4K3 w - - 0 1").getOrThrow()
        val promoArrow = BestMoveArrowResolver.resolve(
            showBestMoveArrows = true,
            currentStatus = GameStatus.Active,
            bestMoveUci = "e7e8q",
            currentPosition = promoPos
        )
        assertNotNull(promoArrow)
        assertEquals("e7e8q", promoArrow?.uci)
        assertEquals(Square.parse("e7"), promoArrow?.from)
        assertEquals(Square.parse("e8"), promoArrow?.to)
        assertFalse(promoArrow!!.isKnight)

        // Terminal states suppress arrow
        assertNull(
            BestMoveArrowResolver.resolve(
                showBestMoveArrows = true,
                currentStatus = GameStatus.Checkmate(PieceColor.WHITE),
                bestMoveUci = "g1f3",
                currentPosition = start
            )
        )
        assertNull(
            BestMoveArrowResolver.resolve(
                showBestMoveArrows = true,
                currentStatus = GameStatus.Stalemate,
                bestMoveUci = "g1f3",
                currentPosition = start
            )
        )
        assertNull(
            BestMoveArrowResolver.resolve(
                showBestMoveArrows = true,
                currentStatus = GameStatus.Draw(DrawReason.THREEFOLD_REPETITION),
                bestMoveUci = "g1f3",
                currentPosition = start
            )
        )

        // Actual checkmate position with 0 legal moves suppresses arrow even if status was Active
        val matePos = FenCodec.decode("rnb1kbnr/pppp1ppp/8/4p3/6Pq/5P2/PPPPP2P/RNBQKBNR w KQkq - 1 3").getOrThrow()
        assertNull(
            BestMoveArrowResolver.resolve(
                showBestMoveArrows = true,
                currentStatus = GameStatus.Active,
                bestMoveUci = "e2e4",
                currentPosition = matePos
            )
        )

        // Actual stalemate position with 0 legal moves suppresses arrow
        val stalematePos = FenCodec.decode("7k/5Q2/6K1/8/8/8/8/8 b - - 0 1").getOrThrow()
        assertNull(
            BestMoveArrowResolver.resolve(
                showBestMoveArrows = true,
                currentStatus = GameStatus.Active,
                bestMoveUci = "h8g8",
                currentPosition = stalematePos
            )
        )
    }

    @Test
    fun geometry_knightBendAndArrowheadFollowShortLeg_andFlipProperly() {
        val boardSize = 800f
        val sq = boardSize / 8f

        // Vertical long leg knight: g1 -> f3 (dx=-1, dy=+2), bend at g3
        val verticalKnight = BestMoveArrowResolver.buildArrow(
            from = Square.parse("g1")!!,
            to = Square.parse("f3")!!
        )
        assertTrue(verticalKnight.isKnight)
        assertEquals(Square.parse("g3"), verticalKnight.bendSquare)

        val geo = BestMoveArrowGeometry()
        assertTrue(geo.updateIfChanged(verticalKnight, flipped = false, boardWidthPx = boardSize, boardHeightPx = boardSize))
        // Bend center for g3 (file=6, rank=2): x=650, y=(7-2)*100+50=550
        assertEquals(650f, geo.bendX, 0.01f)
        assertEquals(550f, geo.bendY, 0.01f)
        // Destination f3 (file=5, rank=2): x=550, y=550. Short leg points left (-1, 0).
        val expectedTipX = 550f + sq * BestMoveArrowDefaults.ARROW_END_INSET_FRAC
        assertEquals(expectedTipX, geo.tipX, 0.01f)
        assertEquals(550f, geo.tipY, 0.01f)
        // Arrowhead base sits to the right of tip (along short leg, NOT vertical)
        assertTrue(geo.headLeftX > geo.tipX)
        assertTrue(geo.headRightX > geo.tipX)
        assertEquals(abs(geo.headLeftY - 550f), abs(geo.headRightY - 550f), 0.01f)

        // Flipped board: g3 -> x=(7-6)*100+50=150, y=2*100+50=250; short leg points right (+1, 0)
        assertTrue(geo.updateIfChanged(verticalKnight, flipped = true, boardWidthPx = boardSize, boardHeightPx = boardSize))
        assertEquals(150f, geo.bendX, 0.01f)
        assertEquals(250f, geo.bendY, 0.01f)
        assertEquals(250f - sq * BestMoveArrowDefaults.ARROW_END_INSET_FRAC, geo.tipX, 0.01f)
        assertTrue(geo.headLeftX < geo.tipX)
        assertTrue(geo.headRightX < geo.tipX)

        // Horizontal long leg knight: d4 -> f5 (dx=+2, dy=+1), bend at f4
        val horizontalKnight = BestMoveArrowResolver.buildArrow(
            from = Square.parse("d4")!!,
            to = Square.parse("f5")!!
        )
        assertTrue(horizontalKnight.isKnight)
        assertEquals(Square.parse("f4"), horizontalKnight.bendSquare)
        assertTrue(geo.updateIfChanged(horizontalKnight, flipped = false, boardWidthPx = boardSize, boardHeightPx = boardSize))
        // f4 (file=5, rank=3): x=550, y=450; f5 (file=5, rank=4): x=550, y=350 (short leg points UP)
        assertEquals(550f, geo.bendX, 0.01f)
        assertEquals(450f, geo.bendY, 0.01f)
        assertEquals(550f, geo.tipX, 0.01f)
        assertEquals(350f + sq * BestMoveArrowDefaults.ARROW_END_INSET_FRAC, geo.tipY, 0.01f)
        assertTrue(geo.headLeftY > geo.tipY)
        assertTrue(geo.headRightY > geo.tipY)

        // Straight castling arrow: e1 -> g1
        val castling = BestMoveArrowResolver.buildArrow(
            from = Square.parse("e1")!!,
            to = Square.parse("g1")!!
        )
        assertFalse(castling.isKnight)
        assertNull(castling.bendSquare)
        assertTrue(geo.updateIfChanged(castling, flipped = false, boardWidthPx = boardSize, boardHeightPx = boardSize))
        assertEquals(750f, geo.tipY, 0.01f)
        assertEquals(650f - sq * BestMoveArrowDefaults.ARROW_END_INSET_FRAC, geo.tipX, 0.01f)
    }

    @Test
    fun uiState_prefersChildPlyBeforeMove_elseAfterEval_andWorksForBestBookForcedAndVariations() {
        val start = Position.STARTING
        val e4Applied = ChessRules.applyMove(start, ChessRules.parseSan(start, "e4").getOrThrow()).getOrThrow()
        val e5Applied = ChessRules.applyMove(e4Applied.position, ChessRules.parseSan(e4Applied.position, "e5").getOrThrow()).getOrThrow()
        val gm1 = GameMove(
            ply = 1,
            fullMoveNumber = 1,
            side = PieceColor.WHITE,
            move = e4Applied.move,
            san = e4Applied.san,
            resultingPosition = e4Applied.position,
            statusAfter = e4Applied.status
        )
        val gm2 = GameMove(
            ply = 2,
            fullMoveNumber = 1,
            side = PieceColor.BLACK,
            move = e5Applied.move,
            san = e5Applied.san,
            resultingPosition = e5Applied.position,
            statusAfter = e5Applied.status
        )
        val game = ChessGame(
            id = "test_game",
            headers = PgnHeaders(),
            initialPosition = start,
            initialFen = FenCodec.encode(start),
            moves = listOf(gm1, gm2),
            resultToken = "*",
            rawPgn = "1. e4 e5 *",
            warnings = emptyList()
        )

        val pos0Norm = FenCodec.toNormalizedPositionKey(start)
        val pos1Norm = FenCodec.toNormalizedPositionKey(e4Applied.position)
        val pos2Norm = FenCodec.toNormalizedPositionKey(e5Applied.position)

        // 1. At p = 0: prefers child ply 1's before-eval bestMove (even if p=0 after-eval differs)
        val stateAt0 = ChessLabUiState(
            game = game,
            currentPly = 0,
            currentPosition = start,
            currentStatus = GameStatus.Active,
            moveBestMoves = mapOf(1 to "e2e4", 2 to "c7c5"),
            fenBestMoves = mapOf(pos0Norm to "d2d4", pos2Norm to "g1f3")
        )
        val arrowAt0 = stateAt0.currentBestMoveArrow
        assertNotNull(arrowAt0)
        assertEquals("e2e4", arrowAt0?.uci)

        // 2. At p = 1 after a BEST / BOOK / FORCED move -> STILL shows Black's best move from child ply 2!
        for (cls in listOf(MoveClassification.BEST, MoveClassification.BOOK, MoveClassification.FORCED)) {
            val stateAt1 = stateAt0.copy(
                currentPly = 1,
                currentPosition = e4Applied.position,
                currentStatus = e4Applied.status,
                lastMove = e4Applied.move,
                lastMoveClassification = cls,
                moveClassifications = mapOf(1 to cls, 2 to MoveClassification.BEST)
            )
            val arrowAt1 = stateAt1.currentBestMoveArrow
            assertNotNull("Expected arrow after $cls", arrowAt1)
            assertEquals("c7c5", arrowAt1?.uci)
        }

        // 3. At p = 1 when child ply 2 is NOT analyzed, falls back to ply 1's after-eval in fenBestMoves / fenPrincipalVariations
        val stateAt1Fallback = ChessLabUiState(
            game = game,
            currentPly = 1,
            currentPosition = e4Applied.position,
            currentStatus = e4Applied.status,
            lastMove = e4Applied.move,
            lastMoveClassification = MoveClassification.BOOK,
            moveBestMoves = mapOf(1 to "e2e4"),
            fenPrincipalVariations = mapOf(
                pos1Norm to listOf(
                    PrincipalVariation(
                        rank = 1,
                        score = EngineScore.Centipawns(20),
                        uciMoves = listOf("e7e5")
                    )
                )
            )
        )
        assertEquals("e7e5", stateAt1Fallback.currentBestMoveArrow?.uci)

        // 4. At final position p = 2 (no child ply 3) -> uses p=2 after-eval from fenBestMoves
        val stateAt2 = stateAt0.copy(
            currentPly = 2,
            currentPosition = e5Applied.position,
            currentStatus = e5Applied.status,
            lastMove = e5Applied.move,
            lastMoveClassification = MoveClassification.BEST
        )
        val arrowAt2 = stateAt2.currentBestMoveArrow
        assertNotNull(arrowAt2)
        assertEquals("g1f3", arrowAt2?.uci)
        assertTrue(arrowAt2!!.isKnight)

        // 5. Toggle OFF hides the arrow
        assertNull(stateAt2.copy(settings = UserSettings(showBestMoveArrows = false)).currentBestMoveArrow)

        // 6. Unanalyzed variation -> no arrow
        val h3Applied = ChessRules.applyMove(start, ChessRules.parseSan(start, "h3").getOrThrow()).getOrThrow()
        val varGm = GameMove(
            ply = 1,
            fullMoveNumber = 1,
            side = PieceColor.WHITE,
            move = h3Applied.move,
            san = h3Applied.san,
            resultingPosition = h3Applied.position,
            statusAfter = h3Applied.status,
            isExploration = true
        )
        val branch = ExplorationBranch(branchFromPly = 0, basePosition = start, moves = listOf(varGm))
        val unanalyzedVar = ChessLabUiState(
            game = game,
            isExploring = true,
            explorationBranch = branch,
            branchOffset = 1,
            currentPosition = h3Applied.position,
            currentStatus = h3Applied.status
        )
        assertNull(unanalyzedVar.currentBestMoveArrow)

        // 7. Analyzed variation (via fenBestMoves after-eval) -> shows Black's best move
        val h3Norm = FenCodec.toNormalizedPositionKey(h3Applied.position)
        val analyzedVar = unanalyzedVar.copy(fenBestMoves = mapOf(h3Norm to "d7d5"))
        assertEquals("d7d5", analyzedVar.currentBestMoveArrow?.uci)
    }

    @Test
    fun viewModel_navigationAndUnanalyzedVariation_neverTriggerEngineQueries() = runTest {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val cacheDbFile = File(tempDir, "cache.db")
        val cache = AnalysisCache.createForTesting(cacheDbFile, app, ioDispatcher = testDispatcher)
        val goCount = AtomicInteger(0)

        val engineDir = File(tempDir, "sf_bin").apply { mkdirs() }
        val bin = File(engineDir, "libstockfish.so").apply {
            val bytes = ByteArray(70 * 1024) { 0x42 }
            bytes[0] = 0x7F; bytes[1] = 'E'.code.toByte(); bytes[2] = 'L'.code.toByte(); bytes[3] = 'F'.code.toByte()
            writeBytes(bytes)
        }
        val storage = StockfishStorageManager(
            context = app,
            nativeLibDirProvider = { engineDir.absolutePath },
            supportedAbisProvider = { listOf("arm64-v8a") },
            ioDispatcher = testDispatcher
        )
        val uci = StockfishUciEngine(
            launcher = EngineProcessLauncher { _, _ ->
                CountingFakeEngineProcess(goCount) { line ->
                    when {
                        line == "uci" -> listOf("id name FakeSF", "uciok")
                        line == "isready" -> listOf("readyok")
                        line.startsWith("go ") -> listOf(
                            "info depth 12 multipv 1 score cp 25 pv e2e4",
                            "bestmove e2e4"
                        )
                        line == "quit" -> emptyList()
                        else -> emptyList()
                    }
                }
            },
            ioDispatcher = testDispatcher
        )
        val sfManager = StockfishEngineManager(storageManager = storage, uciEngine = uci, analysisCache = cache)
        val dsFile = File(tempDir, "prefs.preferences_pb")
        val prefs = AppPreferences(
            app,
            PreferenceDataStoreFactory.create(scope = backgroundScope, produceFile = { dsFile })
        )
        val savedStore = SavedGamesStore(File(tempDir, "saved_games.json"), ioDispatcher = testDispatcher)

        val vm = ChessLabViewModel(app, prefs)
        vm.parseDispatcher = testDispatcher
        vm.analysisDispatcher = testDispatcher
        vm.soundController = ArrowTestNoOpSound()
        vm.savedGamesStore = savedStore
        vm.autoAnalyzeMainlineOnImport = false
        vm.autoAnalyzeVariations = false
        vm.attachAnalysisCache(cache)
        vm.attachStockfishManager(sfManager)

        // Pre-seed cache for a 3-ply game ending in non-mate: 1. e4 e5 2. Nf3 (Best/Book moves)
        val pgn = "[White \"W\"]\n[Black \"B\"]\n\n1. e4 e5 2. Nf3 *"
        val parsed = (PgnParser.parse(pgn) as PgnImportResult.Success).games.first()
        val cfg = StockfishEngineConfig(depth = 12, multiPv = 3)

        val p0 = parsed.initialPosition
        val p1 = parsed.moves[0].resultingPosition
        val p2 = parsed.moves[1].resultingPosition
        val p3 = parsed.moves[2].resultingPosition

        cache.putPositionEval(p0, cfg, 12, 3, EngineScore.Centipawns(25), "e2e4", listOf(PrincipalVariation(1, EngineScore.Centipawns(25), listOf("e2e4"))))
        cache.putPositionEval(p1, cfg, 12, 3, EngineScore.Centipawns(20), "e7e5", listOf(PrincipalVariation(1, EngineScore.Centipawns(20), listOf("e7e5"))))
        cache.putPositionEval(p2, cfg, 12, 3, EngineScore.Centipawns(30), "g1f3", listOf(PrincipalVariation(1, EngineScore.Centipawns(30), listOf("g1f3"))))
        cache.putPositionEval(p3, cfg, 12, 3, EngineScore.Centipawns(25), "b8c6", listOf(PrincipalVariation(1, EngineScore.Centipawns(25), listOf("b8c6"))))

        cache.putMoveClassification(p0, "e2e4", cfg, 12, 3, MoveClassification.BOOK, 0.52, 0.52, 100.0, 25, 20, EngineScore.Centipawns(20), "e2e4")
        cache.putMoveClassification(p1, "e7e5", cfg, 12, 3, MoveClassification.BEST, 0.48, 0.48, 100.0, 20, 30, EngineScore.Centipawns(30), "e7e5")
        cache.putMoveClassification(p2, "g1f3", cfg, 12, 3, MoveClassification.BEST, 0.53, 0.53, 100.0, 30, 25, EngineScore.Centipawns(25), "g1f3")

        vm.importPgnText(pgn)
        advanceUntilIdle()

        // Zero engine calls during hydration & navigation!
        assertEquals(0, goCount.get())

        // p = 0 (White to move): e2e4
        assertEquals("e2e4", vm.uiState.value.currentBestMoveArrow?.uci)

        // p = 1 (after BOOK move 1. e4, Black to move): e7e5
        vm.goToNextMove()
        advanceUntilIdle()
        assertEquals("e7e5", vm.uiState.value.currentBestMoveArrow?.uci)

        // p = 2 (after BEST move 1... e5, White to move): g1f3 (knight)
        vm.goToNextMove()
        advanceUntilIdle()
        val knightArrow = vm.uiState.value.currentBestMoveArrow
        assertEquals("g1f3", knightArrow?.uci)
        assertTrue(knightArrow!!.isKnight)

        // p = 3 (final non-terminal position after BEST move 2. Nf3, Black to move): b8c6
        vm.goToNextMove()
        advanceUntilIdle()
        assertEquals("b8c6", vm.uiState.value.currentBestMoveArrow?.uci)

        // Rapid step back to p = 0 and forward again
        vm.goToFirstMove()
        advanceUntilIdle()
        assertEquals("e2e4", vm.uiState.value.currentBestMoveArrow?.uci)

        // Toggle OFF hides arrow, ON restores
        vm.toggleBestMoveArrows()
        advanceUntilIdle()
        assertNull(vm.uiState.value.currentBestMoveArrow)
        vm.toggleBestMoveArrows()
        advanceUntilIdle()
        assertEquals("e2e4", vm.uiState.value.currentBestMoveArrow?.uci)

        // Play unanalyzed variation 1. a3 -> no arrow, zero engine queries
        vm.onSquareTapped(Square.parse("a2")!!)
        vm.onSquareTapped(Square.parse("a3")!!)
        advanceUntilIdle()
        assertTrue(vm.uiState.value.isExploring)
        assertNull(vm.uiState.value.currentBestMoveArrow)
        assertEquals(0, goCount.get())

        bin.delete()
        cache.closeForTesting()
    }

    @Test
    fun appPreferences_persistsShowBestMoveArrows_defaultTrue() = runTest {
        assertTrue(UserSettings().showBestMoveArrows)
        val app = ApplicationProvider.getApplicationContext<Application>()
        val tempFile = File.createTempFile("arrow_prefs_test_", ".preferences_pb").apply { deleteOnExit() }
        tempFile.delete()
        val ds = PreferenceDataStoreFactory.create(
            scope = backgroundScope,
            produceFile = { tempFile }
        )
        val prefs = AppPreferences(app, ds)
        assertTrue(prefs.settingsFlow.first().showBestMoveArrows)

        prefs.updateSettings { it.copy(showBestMoveArrows = false) }
        assertFalse(prefs.settingsFlow.first().showBestMoveArrows)

        prefs.updateSettings { it.copy(showBestMoveArrows = true) }
        assertTrue(prefs.settingsFlow.first().showBestMoveArrows)
    }

    @Test
    fun settingsSheet_rendersBestMoveArrowsToggleAndInvokesCallback() {
        var toggled = false
        composeRule.setContent {
            ChessLabTheme {
                SettingsSheet(
                    settings = UserSettings(showBestMoveArrows = true),
                    onToggleDarkTheme = {},
                    onSelectPalette = {},
                    onToggleCoordinates = {},
                    onToggleLegalMoves = {},
                    onToggleBestMoveArrows = { toggled = true },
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
                    onDismiss = {}
                )
            }
        }
        composeRule.onNodeWithTag("toggle_best_move_arrows")
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()
        assertTrue(toggled)
    }
}
