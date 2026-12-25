package com.example.chesslab

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.example.R
import com.example.chesslab.audio.ChessSoundController
import com.example.chesslab.audio.ChessSoundPlayer
import com.example.chesslab.audio.SoundEvent
import com.example.chesslab.audio.SoundEventResolver
import com.example.chesslab.chess.model.DrawReason
import com.example.chesslab.chess.model.GameMove
import com.example.chesslab.chess.model.GameStatus
import com.example.chesslab.chess.model.GameTermination
import com.example.chesslab.chess.model.PgnHeaders
import com.example.chesslab.chess.model.PieceColor
import com.example.chesslab.chess.model.Position
import com.example.chesslab.chess.model.Square
import com.example.chesslab.chess.model.TerminationResolver
import com.example.chesslab.chess.model.UserPerspective
import com.example.chesslab.chess.rules.ChessRules
import com.example.chesslab.chess.rules.FenCodec
import com.example.chesslab.data.AppPreferences
import com.example.chesslab.data.UserSettings
import com.example.chesslab.ui.state.ChessLabViewModel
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

private class FakeSoundController : ChessSoundController {
    val playedEvents = mutableListOf<SoundEvent>()
    var inBackground = false
    var stopCount = 0
    var released = false

    override fun play(event: SoundEvent, settings: UserSettings, isNavigation: Boolean, forcePreview: Boolean) {
        if (released || inBackground) return
        val allowed = if (forcePreview) {
            settings.soundVolume > 0.001f
        } else {
            SoundEventResolver.isAllowed(event, settings, isNavigation)
        }
        if (allowed) {
            playedEvents.add(event)
        }
    }

    override fun playMoveThenTerminal(
        moveEvent: SoundEvent,
        terminalEvent: SoundEvent,
        settings: UserSettings,
        isNavigation: Boolean
    ) {
        if (released || inBackground) return
        val safeTerminal = if (terminalEvent == SoundEvent.CHECK) SoundEvent.CHECKMATE else terminalEvent
        play(moveEvent, settings, isNavigation = isNavigation)
        play(safeTerminal, settings, isNavigation = isNavigation)
    }

    override fun setAppInBackground(inBackground: Boolean) {
        this.inBackground = inBackground
        if (inBackground) stopAll()
    }

    override fun stopAll() {
        stopCount++
    }

    override fun release() {
        released = true
        stopAll()
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ChessLabV11EffectsAndAudioTest {

    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun toGameMove(fen: String, san: String): GameMove {
        val pos = FenCodec.decode(fen).getOrThrow()
        val move = ChessRules.parseSan(pos, san).getOrThrow()
        val applied = ChessRules.applyMove(pos, move).getOrThrow()
        return GameMove(
            ply = 1,
            fullMoveNumber = pos.fullMoveNumber,
            side = pos.sideToMove,
            move = applied.move,
            san = applied.san,
            resultingPosition = applied.position,
            statusAfter = applied.status
        )
    }

    @Test
    fun soundResources_allMappedFilesExistAndConfigValid() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        assertTrue(
            "maxStreams should be 8..16, was ${ChessSoundPlayer.MAX_STREAMS}",
            ChessSoundPlayer.MAX_STREAMS in 8..16
        )
        assertEquals(1.0f, ChessSoundPlayer.DEFAULT_MOVE_PITCH, 0.0001f)
        assertEquals(1.0f, UserSettings().soundVolume, 0.0001f)
        assertTrue(UserSettings().soundNavigationEnabled)

        assertTrue(ChessSoundPlayer.RAW_RESOURCE_MAP.isNotEmpty())
        val uniqueResIds = ChessSoundPlayer.RAW_RESOURCE_MAP.values.toSet()
        for (resId in uniqueResIds) {
            val resName = app.resources.getResourceEntryName(resId)
            assertTrue("Resource name must be lowercase/underscore: $resName", resName.matches(Regex("[a-z0-9_]+")))
            app.resources.openRawResource(resId).use { stream ->
                val bytes = stream.readBytes()
                assertTrue("Raw resource $resName must not be empty", bytes.isNotEmpty())
            }
        }
        assertEquals(R.raw.move_self, ChessSoundPlayer.RAW_RESOURCE_MAP[SoundEvent.MOVE_SELF])
        assertEquals(R.raw.move_opponent, ChessSoundPlayer.RAW_RESOURCE_MAP[SoundEvent.MOVE_OPPONENT])
        assertEquals(R.raw.illegal, ChessSoundPlayer.RAW_RESOURCE_MAP[SoundEvent.ILLEGAL])
        assertEquals(
            ChessSoundPlayer.RAW_RESOURCE_MAP[SoundEvent.CHECKMATE],
            ChessSoundPlayer.RAW_RESOURCE_MAP[SoundEvent.VICTORY]
        )
        assertEquals(
            ChessSoundPlayer.RAW_RESOURCE_MAP[SoundEvent.CHECKMATE],
            ChessSoundPlayer.RAW_RESOURCE_MAP[SoundEvent.TIMEOUT]
        )
    }

    @Test
    fun soundEventResolver_mapsAllCoreChessEventsAndPlayerSide() {
        val whiteBottom = UserSettings(userPerspective = UserPerspective.SPECTATOR, boardFlipped = false)
        val blackBottom = UserSettings(userPerspective = UserPerspective.SPECTATOR, boardFlipped = true)
        val explicitBlack = UserSettings(userPerspective = UserPerspective.BLACK, boardFlipped = false)

        val whiteMove = toGameMove(Position.STARTING_FEN, "e4")
        val blackMove = toGameMove("rnbqkbnr/pppppppp/8/8/4P3/8/PPPP1PPP/RNBQKBNR b KQkq e3 0 1", "e5")

        assertEquals(SoundEvent.MOVE_SELF, SoundEventResolver.forMove(whiteMove, whiteBottom))
        assertEquals(SoundEvent.MOVE_OPPONENT, SoundEventResolver.forMove(blackMove, whiteBottom))

        assertEquals(SoundEvent.MOVE_OPPONENT, SoundEventResolver.forMove(whiteMove, blackBottom))
        assertEquals(SoundEvent.MOVE_SELF, SoundEventResolver.forMove(blackMove, blackBottom))

        assertEquals(SoundEvent.MOVE_OPPONENT, SoundEventResolver.forMove(whiteMove, explicitBlack))
        assertEquals(SoundEvent.MOVE_SELF, SoundEventResolver.forMove(blackMove, explicitBlack))

        assertEquals(
            SoundEvent.CAPTURE,
            SoundEventResolver.forMove(toGameMove("rnbqkbnr/ppp1pppp/8/3p4/4P3/8/PPPP1PPP/RNBQKBNR w KQkq - 0 2", "exd5"))
        )
        assertEquals(
            SoundEvent.CASTLE,
            SoundEventResolver.forMove(toGameMove("r3k2r/8/8/8/8/8/8/R3K2R w KQkq - 0 1", "O-O"))
        )
        assertEquals(
            SoundEvent.PROMOTE,
            SoundEventResolver.forMove(toGameMove("8/P6k/8/8/8/8/8/4K3 w - - 0 1", "a8=Q"))
        )
        assertEquals(
            SoundEvent.CHECK,
            SoundEventResolver.forMove(toGameMove("4k3/8/8/8/8/8/3Q4/4K3 w - - 0 1", "Qe2+"))
        )
        assertEquals(
            SoundEvent.CHECKMATE,
            SoundEventResolver.forMove(
                toGameMove("r1bqkb1r/pppp1ppp/2n2n2/4p2Q/2B1P3/8/PPPP1PPP/RNB1K1NR w KQkq - 4 4", "Qxf7#")
            )
        )
        assertEquals(
            SoundEvent.DRAW,
            SoundEventResolver.forMove(toGameMove("7k/8/8/5Q2/8/8/8/5K2 w - - 0 1", "Qg6"))
        )
    }

    @Test
    fun terminationSound_andMutedMode() {
        val mate = GameTermination.Checkmate(PieceColor.WHITE)
        assertEquals(SoundEvent.VICTORY, SoundEventResolver.forTermination(mate, UserPerspective.WHITE))
        assertEquals(SoundEvent.CHECKMATE, SoundEventResolver.forTermination(mate, UserPerspective.BLACK))
        assertEquals(SoundEvent.CHECKMATE, SoundEventResolver.forTermination(mate, UserPerspective.SPECTATOR))

        val muted = UserSettings(soundMasterEnabled = false)
        assertFalse(SoundEventResolver.isAllowed(SoundEvent.MOVE_SELF, muted, isNavigation = false))
        assertFalse(SoundEventResolver.isAllowed(SoundEvent.MOVE_OPPONENT, muted, isNavigation = false))
        assertFalse(SoundEventResolver.isAllowed(SoundEvent.ILLEGAL, muted, isNavigation = false))
        assertFalse(SoundEventResolver.isAllowed(SoundEvent.CHECKMATE, muted, isNavigation = false))
        assertFalse(SoundEventResolver.isAllowed(SoundEvent.VICTORY, muted, isNavigation = false))

        val zeroVol = UserSettings(soundMasterEnabled = true, soundVolume = 0f)
        assertFalse(SoundEventResolver.isAllowed(SoundEvent.CAPTURE, zeroVol, isNavigation = false))

        val navOff = UserSettings(soundMasterEnabled = true, soundNavigationEnabled = false)
        assertFalse(SoundEventResolver.isAllowed(SoundEvent.MOVE_SELF, navOff, isNavigation = true))
        assertFalse(SoundEventResolver.isAllowed(SoundEvent.MOVE_OPPONENT, navOff, isNavigation = true))
        assertTrue(SoundEventResolver.isAllowed(SoundEvent.MOVE_SELF, navOff, isNavigation = false))
    }

    @Test
    fun drawRules_insufficientMaterialRepetitionAndMoveCounts() {
        val insufficient = FenCodec.decode("4k3/8/8/8/8/8/8/4K3 w - - 0 1").getOrThrow()
        assertEquals(GameStatus.Draw(DrawReason.INSUFFICIENT_MATERIAL), ChessRules.evaluateStatus(insufficient))

        val fifty = FenCodec.decode("4k3/8/8/8/8/8/8/R3K3 w - - 100 60").getOrThrow()
        assertEquals(GameStatus.Draw(DrawReason.FIFTY_MOVE_RULE), ChessRules.evaluateStatus(fifty))

        val seventyFive = FenCodec.decode("4k3/8/8/8/8/8/8/R3K3 w - - 150 85").getOrThrow()
        assertEquals(GameStatus.Draw(DrawReason.SEVENTY_FIVE_MOVE_RULE), ChessRules.evaluateStatus(seventyFive))

        val repKey = Position.STARTING.repetitionKey()
        val repStatus = ChessRules.evaluateStatus(Position.STARTING, mapOf(repKey to 3))
        assertEquals(GameStatus.Draw(DrawReason.THREEFOLD_REPETITION), repStatus)
    }

    @Test
    fun terminationResolver_neverFabricatesReasonFromResultTagAlone() {
        val unknownWin = TerminationResolver.resolve(
            status = GameStatus.Active,
            headers = PgnHeaders(mapOf("Result" to "1-0")),
            resultToken = "1-0",
            isExploration = false,
            isFinalMainlinePosition = true
        )
        assertTrue(unknownWin is GameTermination.RecordedResult)
        assertEquals("1-0", unknownWin?.resultText)

        val explicitResign = TerminationResolver.resolve(
            status = GameStatus.Active,
            headers = PgnHeaders(mapOf("Result" to "1-0", "Termination" to "Alice won by resignation")),
            resultToken = "1-0",
            isExploration = false,
            isFinalMainlinePosition = true
        )
        assertTrue(explicitResign is GameTermination.Resignation)

        val explicitTimeout = TerminationResolver.resolve(
            status = GameStatus.Active,
            headers = PgnHeaders(mapOf("Result" to "0-1", "Termination" to "Bob won on time")),
            resultToken = "0-1",
            isExploration = false,
            isFinalMainlinePosition = true
        )
        assertTrue(explicitTimeout is GameTermination.Timeout)

        val agreement = TerminationResolver.resolve(
            status = GameStatus.Active,
            headers = PgnHeaders(mapOf("Result" to "1/2-1/2", "Termination" to "Draw by agreement")),
            resultToken = "1/2-1/2",
            isExploration = false,
            isFinalMainlinePosition = true
        )
        assertEquals(GameTermination.Draw(DrawReason.AGREEMENT), agreement)

        val duringExplore = TerminationResolver.resolve(
            status = GameStatus.Active,
            headers = PgnHeaders(mapOf("Result" to "0-1", "Termination" to "won on time")),
            resultToken = "0-1",
            isExploration = true,
            isFinalMainlinePosition = false
        )
        assertNull(duringExplore)
    }

    @Test
    fun viewModel_gatingOrderingIllegalOnceSelectionSilentAndBackgroundLifecycle() = runTest(testDispatcher) {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val fakeAudio = FakeSoundController()
        val vm = ChessLabViewModel(app).apply {
            parseDispatcher = testDispatcher
            soundController = fakeAudio
        }

        val scholarsMate = """
            [White "Alice"]
            [Black "Bob"]
            [Result "1-0"]

            1. e4 e5 2. Qh5 Nc6 3. Bc4 Nf6 4. Qxf7# 1-0
        """.trimIndent()

        vm.importPgnText(scholarsMate)
        advanceUntilIdle()

        assertFalse(vm.uiState.value.showEndGameOverlay)
        assertTrue(fakeAudio.playedEvents.isEmpty())

        // With navigation sound disabled explicitly, stepping is quiet.
        vm.toggleSoundNavigation()
        vm.goToNextMove()
        vm.goToNextMove()
        assertTrue(fakeAudio.playedEvents.isEmpty())

        // Reaching final checkmate position (White = player side by default) plays MOVE_SELF -> CHECKMATE (never CHECK).
        vm.goToLastMove()
        assertTrue(vm.uiState.value.showEndGameOverlay)
        assertTrue(vm.uiState.value.currentTermination is GameTermination.Checkmate)
        assertEquals(listOf(SoundEvent.MOVE_SELF, SoundEvent.CHECKMATE), fakeAudio.playedEvents)

        // Dismiss overlay, navigate back, return to final move AGAIN with nav sound off -> no duplicate overlay or sound.
        vm.dismissEndGameOverlay()
        vm.goToPreviousMove()
        vm.goToLastMove()
        assertFalse(vm.uiState.value.showEndGameOverlay)
        assertEquals(listOf(SoundEvent.MOVE_SELF, SoundEvent.CHECKMATE), fakeAudio.playedEvents)

        // Re-enable nav sounds and verify manual selection is silent, move plays MOVE_SELF.
        vm.toggleSoundNavigation()
        vm.goToMainlinePly(2)
        val beforeSelect = fakeAudio.playedEvents.size
        vm.onSquareTapped(Square.parse("g1")!!)
        assertEquals("Piece selection must be silent", beforeSelect, fakeAudio.playedEvents.size)

        // Illegal attempt plays ILLEGAL exactly once; repeating the same illegal tap on the same position does not replay.
        vm.onSquareTapped(Square.parse("g4")!!)
        assertEquals(beforeSelect + 1, fakeAudio.playedEvents.size)
        assertEquals(SoundEvent.ILLEGAL, fakeAudio.playedEvents.last())
        // Re-tapping empty g4 without selection stays silent.
        vm.onSquareTapped(Square.parse("g4")!!)
        assertEquals(beforeSelect + 1, fakeAudio.playedEvents.size)
        // Re-selecting g1 and tapping g4 again on the same position does not replay ILLEGAL.
        vm.onSquareTapped(Square.parse("g1")!!)
        vm.onSquareTapped(Square.parse("g4")!!)
        assertEquals(beforeSelect + 1, fakeAudio.playedEvents.size)
        // Dragging to a different illegal square plays ILLEGAL once.
        vm.onPieceDragged(Square.parse("g1")!!, Square.parse("e5")!!)
        assertEquals(beforeSelect + 2, fakeAudio.playedEvents.size)
        assertEquals(SoundEvent.ILLEGAL, fakeAudio.playedEvents.last())

        // Playing a legal move plays MOVE_SELF.
        vm.onSquareTapped(Square.parse("g1")!!)
        vm.onSquareTapped(Square.parse("f3")!!)
        assertTrue(vm.uiState.value.isExploring)
        assertEquals(beforeSelect + 3, fakeAudio.playedEvents.size)
        assertEquals(SoundEvent.MOVE_SELF, fakeAudio.playedEvents.last())

        // App backgrounding stops and suppresses audio.
        val stopsBefore = fakeAudio.stopCount
        vm.setAppInBackground(true)
        assertTrue(fakeAudio.stopCount > stopsBefore)
        val countBeforeBg = fakeAudio.playedEvents.size
        vm.goToPreviousMove()
        assertEquals(countBeforeBg, fakeAudio.playedEvents.size)

        // Resume restores audio.
        vm.setAppInBackground(false)
        vm.goToNextMove()
        assertTrue(fakeAudio.playedEvents.size > countBeforeBg)
    }

    @Test
    fun viewModel_alternatesPlayerAndOpponentSounds_checkTransition_andNoDropsOver60MoveGame() = runTest(testDispatcher) {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val fakeAudio = FakeSoundController()
        val vm = ChessLabViewModel(app).apply {
            parseDispatcher = testDispatcher
            soundController = fakeAudio
        }

        // 1) Check transition semantics: entering check plays CHECK once; sitting does not replay; back+forward replays.
        val checkGame = """
            [White "W"]
            [Black "B"]
            [Result "*"]

            1. e4 f6 2. Qh5+ g6 3. Qd1 *
        """.trimIndent()
        vm.importPgnText(checkGame)
        advanceUntilIdle()
        fakeAudio.playedEvents.clear()

        vm.goToMainlinePly(1) // 1. e4 (White = player)
        vm.goToMainlinePly(2) // 1... f6 (Black = opponent)
        assertEquals(listOf(SoundEvent.MOVE_SELF, SoundEvent.MOVE_OPPONENT), fakeAudio.playedEvents)

        vm.goToMainlinePly(3) // 2. Qh5+
        assertEquals(listOf(SoundEvent.MOVE_SELF, SoundEvent.MOVE_OPPONENT, SoundEvent.CHECK), fakeAudio.playedEvents)
        // Sitting on the same position does not replay check.
        vm.goToMainlinePly(3)
        assertEquals(listOf(SoundEvent.MOVE_SELF, SoundEvent.MOVE_OPPONENT, SoundEvent.CHECK), fakeAudio.playedEvents)
        // Stepping back (onto Black move) and forward (onto White check) replays check once for the new transition.
        vm.goToPreviousMove()
        assertEquals(
            listOf(SoundEvent.MOVE_SELF, SoundEvent.MOVE_OPPONENT, SoundEvent.CHECK, SoundEvent.MOVE_OPPONENT),
            fakeAudio.playedEvents
        )
        vm.goToNextMove()
        assertEquals(
            listOf(
                SoundEvent.MOVE_SELF,
                SoundEvent.MOVE_OPPONENT,
                SoundEvent.CHECK,
                SoundEvent.MOVE_OPPONENT,
                SoundEvent.CHECK
            ),
            fakeAudio.playedEvents
        )

        // 2) Flipping board swaps which side plays MOVE_SELF vs MOVE_OPPONENT in Spectator mode.
        fakeAudio.playedEvents.clear()
        vm.flipBoard()
        vm.goToMainlinePly(1) // 1. e4 (now top side = opponent)
        vm.goToMainlinePly(2) // 1... f6 (now bottom side = player)
        assertEquals(listOf(SoundEvent.MOVE_OPPONENT, SoundEvent.MOVE_SELF), fakeAudio.playedEvents)
        vm.flipBoard()

        // 3) Stalemate ordering: MOVE_SELF -> DRAW (never CHECK).
        val stalematePgn = """
            [FEN "7k/8/8/5Q2/8/8/8/5K2 w - - 0 1"]
            [Result "1/2-1/2"]

            1. Qg6 1/2-1/2
        """.trimIndent()
        vm.importPgnText(stalematePgn)
        advanceUntilIdle()
        fakeAudio.playedEvents.clear()
        vm.goToNextMove()
        assertEquals(listOf(SoundEvent.MOVE_SELF, SoundEvent.DRAW), fakeAudio.playedEvents)

        // 4) Rapid 60-move (120-ply) game plays MOVE_SELF on White and MOVE_OPPONENT on Black with zero drops.
        var pos = Position.STARTING
        val visited = mutableSetOf(pos.repetitionKey())
        val sanMoves = mutableListOf<String>()
        for (ply in 1..120) {
            val legal = ChessRules.legalMoves(pos)
            val chosen = legal.firstOrNull { m ->
                !m.isCapture && m.promotion == null && m.castling == null &&
                    ChessRules.applyMove(pos, m).getOrNull()?.let { res ->
                        res.status is GameStatus.Active && res.position.repetitionKey() !in visited
                    } == true
            } ?: error("No quiet non-repeating move found at ply $ply")
            val applied = ChessRules.applyMove(pos, chosen).getOrThrow()
            visited.add(applied.position.repetitionKey())
            sanMoves.add(applied.san)
            pos = applied.position
        }
        val moveText = buildString {
            for (i in sanMoves.indices step 2) {
                append("${i / 2 + 1}. ${sanMoves[i]} ${sanMoves[i + 1]} ")
            }
        }
        val pgn60 = """
            [White "Speed"]
            [Black "Test"]
            [Result "*"]

            $moveText*
        """.trimIndent()
        vm.importPgnText(pgn60)
        advanceUntilIdle()
        assertEquals(120, vm.uiState.value.game.moves.size)
        fakeAudio.playedEvents.clear()

        for (ply in 1..120) {
            vm.goToNextMove()
        }
        assertEquals(120, fakeAudio.playedEvents.size)
        for (i in 0 until 120) {
            val expected = if (i % 2 == 0) SoundEvent.MOVE_SELF else SoundEvent.MOVE_OPPONENT
            assertEquals("Ply ${i + 1}", expected, fakeAudio.playedEvents[i])
        }
    }

    @Test
    fun appPreferences_persistsSoundSettings() = kotlinx.coroutines.runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val tempFile = java.io.File.createTempFile("chesslab_prefs_test_", ".preferences_pb")
        val dsScope = kotlinx.coroutines.CoroutineScope(
            kotlinx.coroutines.SupervisorJob() + Dispatchers.IO
        )
        try {
            val testStore = androidx.datastore.preferences.core.PreferenceDataStoreFactory.create(
                scope = dsScope,
                produceFile = { tempFile }
            )
            val prefs = AppPreferences(app, testStore)

            kotlinx.coroutines.withTimeout(5_000L) {
                prefs.updateSettings {
                    it.copy(
                        soundMasterEnabled = false,
                        soundMoveEnabled = false,
                        soundCaptureEnabled = true,
                        soundCheckMateEnabled = false,
                        soundGameEndEnabled = true,
                        soundNavigationEnabled = true,
                        soundVolume = 0.35f,
                        reducedMotion = true,
                        userPerspective = UserPerspective.WHITE
                    )
                }

                val reloaded = prefs.settingsFlow.first()
                assertFalse(reloaded.soundMasterEnabled)
                assertFalse(reloaded.soundMoveEnabled)
                assertTrue(reloaded.soundCaptureEnabled)
                assertFalse(reloaded.soundCheckMateEnabled)
                assertTrue(reloaded.soundGameEndEnabled)
                assertTrue(reloaded.soundNavigationEnabled)
                assertEquals(0.35f, reloaded.soundVolume, 0.01f)
                assertTrue(reloaded.reducedMotion)
                assertEquals(UserPerspective.WHITE, reloaded.userPerspective)
            }
        } finally {
            dsScope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
            tempFile.delete()
        }
    }
}
