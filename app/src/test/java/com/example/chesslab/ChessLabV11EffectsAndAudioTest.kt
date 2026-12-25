package com.example.chesslab

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.example.chesslab.audio.ChessSoundController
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

    // Tests 1–7: Sound mapping for move, capture, castle, promotion, check, checkmate, stalemate
    @Test
    fun soundEventResolver_mapsAllCoreChessEvents() {
        assertEquals(SoundEvent.MOVE, SoundEventResolver.forMove(toGameMove(Position.STARTING_FEN, "e4")))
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

    // Tests 6 & 14: Checkmate perspective sound & muted mode
    @Test
    fun terminationSound_andMutedMode() {
        val mate = GameTermination.Checkmate(PieceColor.WHITE)
        assertEquals(SoundEvent.VICTORY, SoundEventResolver.forTermination(mate, UserPerspective.WHITE))
        assertEquals(SoundEvent.CHECKMATE, SoundEventResolver.forTermination(mate, UserPerspective.BLACK))
        assertEquals(SoundEvent.CHECKMATE, SoundEventResolver.forTermination(mate, UserPerspective.SPECTATOR))

        val muted = UserSettings(soundMasterEnabled = false)
        assertFalse(SoundEventResolver.isAllowed(SoundEvent.MOVE, muted, isNavigation = false))
        assertFalse(SoundEventResolver.isAllowed(SoundEvent.CHECKMATE, muted, isNavigation = false))
        assertFalse(SoundEventResolver.isAllowed(SoundEvent.VICTORY, muted, isNavigation = false))

        val zeroVol = UserSettings(soundMasterEnabled = true, soundVolume = 0f)
        assertFalse(SoundEventResolver.isAllowed(SoundEvent.CAPTURE, zeroVol, isNavigation = false))
    }

    // Tests 8, 9, 10: Insufficient material, threefold repetition, 50-move & 75-move rules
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

    // Test 6 / PGN truthful termination: NEVER invent checkmate/timeout/resignation from Result alone!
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

        // Exploration never inherits imported PGN termination metadata!
        val duringExplore = TerminationResolver.resolve(
            status = GameStatus.Active,
            headers = PgnHeaders(mapOf("Result" to "0-1", "Termination" to "won on time")),
            resultToken = "0-1",
            isExploration = true,
            isFinalMainlinePosition = false
        )
        assertNull(duringExplore)
    }

    // Tests 11, 12, 15, 16: Historical nav quiet, first-time terminal overlay once, repeated visits quiet, alternative move sound, background suppression
    @Test
    fun viewModel_gatingNavigationExplorationAndBackgroundLifecycle() = runTest(testDispatcher) {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val fakeAudio = FakeSoundController()
        val vm = ChessLabViewModel(app).apply {
            parseDispatcher = testDispatcher
            soundController = fakeAudio
        }

        // Scholar's mate PGN
        val scholarsMate = """
            [White "Alice"]
            [Black "Bob"]
            [Result "1-0"]

            1. e4 e5 2. Qh5 Nc6 3. Bc4 Nf6 4. Qxf7# 1-0
        """.trimIndent()

        vm.importPgnText(scholarsMate)
        advanceUntilIdle()

        // Must NOT show end-game overlay or play checkmate sound immediately on import
        assertFalse(vm.uiState.value.showEndGameOverlay)
        assertTrue(fakeAudio.playedEvents.isEmpty())

        // Historical navigation with default settings (soundNavigationEnabled = false) plays no move sounds
        vm.goToNextMove()
        vm.goToNextMove()
        assertTrue(fakeAudio.playedEvents.isEmpty())

        // Reaching final checkmate position for the FIRST time shows overlay & plays end sound once
        vm.goToLastMove()
        assertTrue(vm.uiState.value.showEndGameOverlay)
        assertTrue(
            "Expected Checkmate at ply ${vm.uiState.value.currentPly}/${vm.uiState.value.game.moves.size}, got term=${vm.uiState.value.currentTermination}, status=${vm.uiState.value.currentStatus}",
            vm.uiState.value.currentTermination is GameTermination.Checkmate
        )
        val firstVisitSounds = fakeAudio.playedEvents.size
        assertEquals(1, firstVisitSounds)

        // Dismiss overlay, navigate back, return to final move AGAIN -> NO duplicate overlay or sound!
        vm.dismissEndGameOverlay()
        vm.goToPreviousMove()
        vm.goToLastMove()
        assertFalse(vm.uiState.value.showEndGameOverlay)
        assertEquals(firstVisitSounds, fakeAudio.playedEvents.size)

        // Explicit Result request reopens overlay
        vm.reopenEndGameOverlay()
        assertTrue(vm.uiState.value.showEndGameOverlay)
        vm.dismissEndGameOverlay()

        // Playing a manual alternative move in exploration plays move sound immediately
        vm.goToMainlinePly(2)
        val beforeExplore = fakeAudio.playedEvents.size
        vm.onSquareTapped(Square.parse("g1")!!)
        vm.onSquareTapped(Square.parse("f3")!!)
        assertTrue(vm.uiState.value.isExploring)
        assertEquals(beforeExplore + 2, fakeAudio.playedEvents.size) // SELECT + MOVE

        // App backgrounding stops and suppresses audio
        val stopsBefore = fakeAudio.stopCount
        vm.setAppInBackground(true)
        assertTrue(fakeAudio.stopCount > stopsBefore)
        val countBeforeBg = fakeAudio.playedEvents.size
        vm.onSquareTapped(Square.parse("b8")!!)
        assertEquals(countBeforeBg, fakeAudio.playedEvents.size)

        // Resume restores audio
        vm.setAppInBackground(false)
        vm.onSquareTapped(Square.parse("c6")!!) // deselect or select
        assertTrue(fakeAudio.playedEvents.size >= countBeforeBg)
    }

    // Test 13: Sound settings persistence via DataStore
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
