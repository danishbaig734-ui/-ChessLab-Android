package com.example.chesslab

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.example.R
import com.example.chesslab.audio.ChessSoundController
import com.example.chesslab.audio.ChessSoundPlayer
import com.example.chesslab.audio.SoundEvent
import com.example.chesslab.chess.analysis.MoveClassification
import com.example.chesslab.chess.analysis.cache.AnalysisCacheStats
import com.example.chesslab.chess.analysis.stockfish.StockfishEngineConfig
import com.example.chesslab.data.UserSettings
import com.example.chesslab.ui.components.SettingsSheet
import com.example.chesslab.ui.state.ChessLabViewModel
import com.example.ui.theme.ChessLabTheme
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SettingsSheetRefactorTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun settingsSheet_keepsOnlyDepthPresetsClearCacheAndBrilliantPreview() {
        var selectedDepth = 12
        val previewed = mutableListOf<SoundEvent>()

        composeRule.setContent {
            ChessLabTheme(darkTheme = true) {
                SettingsSheet(
                    settings = UserSettings(),
                    onToggleDarkTheme = {},
                    onSelectPalette = {},
                    onToggleCoordinates = {},
                    onToggleLegalMoves = {},
                    onToggleReducedMotion = {},
                    onSelectPerspective = {},
                    onToggleSoundMaster = {},
                    onToggleSoundMove = {},
                    onToggleSoundCapture = {},
                    onToggleSoundCheckMate = {},
                    onToggleSoundGameEnd = {},
                    onToggleSoundNavigation = {},
                    onSoundVolumeChange = {},
                    onPreviewSound = { previewed.add(it) },
                    stockfishConfig = StockfishEngineConfig(depth = 12),
                    onStockfishDepthChange = { selectedDepth = it },
                    analysisCacheStats = AnalysisCacheStats(
                        positionCount = 34,
                        classificationCount = 33,
                        sizeBytes = 502 * 1024L
                    ),
                    onDismiss = {}
                )
            }
        }

        // Kept: Analysis cache + Clear analysis cache button
        composeRule.onNodeWithTag("clear_analysis_cache_button").assertIsDisplayed()

        // Kept: Depth presets 8, 12 (default), 14, 18, 20 (max)
        composeRule.onNodeWithTag("stockfish_depth_option_8").assertIsDisplayed()
        composeRule.onNodeWithTag("stockfish_depth_option_12").assertIsDisplayed()
        composeRule.onNodeWithTag("stockfish_depth_option_14").assertIsDisplayed()
        composeRule.onNodeWithTag("stockfish_depth_option_18").assertIsDisplayed()
        composeRule.onNodeWithTag("stockfish_depth_option_20").assertIsDisplayed()
        composeRule.onNodeWithText("20 (max)").assertIsDisplayed()

        composeRule.onNodeWithTag("stockfish_depth_option_18").performClick()
        assertEquals(18, selectedDepth)

        // Kept: Only Brilliant preview button
        composeRule.onNodeWithTag("preview_sound_brilliant").performScrollTo().assertIsDisplayed().performClick()
        assertEquals(listOf(SoundEvent.BRILLIANT), previewed)

        // Removed sections/controls
        composeRule.onNodeWithText("Stockfish Engine").assertDoesNotExist()
        composeRule.onNodeWithTag("stockfish_prepare_button").assertDoesNotExist()
        composeRule.onNodeWithTag("stockfish_analyze_move_button").assertDoesNotExist()
        composeRule.onNodeWithTag("stockfish_analyze_game_button").assertDoesNotExist()
        composeRule.onNodeWithTag("toggle_stockfish_auto_analyze").assertDoesNotExist()
        composeRule.onNodeWithTag("stockfish_skill_slider").assertDoesNotExist()
        composeRule.onNodeWithTag("stockfish_depth_slider").assertDoesNotExist()
        composeRule.onNodeWithTag("stockfish_movetime_slider").assertDoesNotExist()
        composeRule.onNodeWithTag("preview_sound_move_self").assertDoesNotExist()
        composeRule.onNodeWithTag("preview_sound_move_opponent").assertDoesNotExist()
        composeRule.onNodeWithTag("preview_sound_capture").assertDoesNotExist()
        composeRule.onNodeWithTag("preview_sound_castle").assertDoesNotExist()
        composeRule.onNodeWithTag("preview_sound_promote").assertDoesNotExist()
        composeRule.onNodeWithTag("preview_sound_check").assertDoesNotExist()
        composeRule.onNodeWithTag("preview_sound_checkmate").assertDoesNotExist()
        composeRule.onNodeWithTag("preview_sound_draw").assertDoesNotExist()
        composeRule.onNodeWithTag("preview_sound_illegal").assertDoesNotExist()
        composeRule.onNodeWithTag("toggle_game_info").assertDoesNotExist()
        composeRule.onNodeWithTag("action_copy_pgn").assertDoesNotExist()
        composeRule.onNodeWithTag("action_export_original").assertDoesNotExist()
        composeRule.onNodeWithTag("action_export_variation").assertDoesNotExist()
        composeRule.onNodeWithTag("action_reset_board").assertDoesNotExist()
        composeRule.onNodeWithTag("action_clear_game").assertDoesNotExist()
    }

    @Test
    fun brilliantSound_playsWhenOpeningBrilliantMoveInBoardReview() {
        assertEquals(R.raw.brilliant, ChessSoundPlayer.RAW_RESOURCE_MAP[SoundEvent.BRILLIANT])

        val played = mutableListOf<SoundEvent>()
        val fakeAudio = object : ChessSoundController {
            override fun play(
                event: SoundEvent,
                settings: UserSettings,
                isNavigation: Boolean,
                forcePreview: Boolean
            ) {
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

        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        val vm = ChessLabViewModel(app).apply {
            parseDispatcher = Dispatchers.Main.immediate
            soundController = fakeAudio
        }
        val pgn = """
            [Event "Test"]
            [White "Alice"]
            [Black "Bob"]
            [Result "*"]

            1. e4 e5 2. Nf3 Nc6 *
        """.trimIndent()

        vm.importPgnText(pgn)
        Thread.sleep(250)
        composeRule.waitForIdle()

        // Mark ply 2 as BRILLIANT in state (simulating Stockfish classification result)
        val field = ChessLabViewModel::class.java.getDeclaredField("_uiState").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val stateFlow = field.get(vm) as kotlinx.coroutines.flow.MutableStateFlow<com.example.chesslab.ui.state.ChessLabUiState>
        stateFlow.value = stateFlow.value.copy(
            moveClassifications = mapOf(2 to MoveClassification.BRILLIANT)
        )

        played.clear()
        vm.startBoardReview(targetPly = 2)
        assertTrue("Expected BRILLIANT sound on opening brilliant move, got $played", SoundEvent.BRILLIANT in played)

        // Stepping away and back onto the brilliant move also plays BRILLIANT
        played.clear()
        vm.goToMainlinePly(1)
        vm.goToMainlinePly(2)
        assertEquals(SoundEvent.BRILLIANT, played.lastOrNull())
    }
}
