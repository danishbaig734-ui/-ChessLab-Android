package com.example.chesslab

import android.app.Application
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.core.app.ApplicationProvider
import com.example.chesslab.chess.analysis.EngineScore
import com.example.chesslab.chess.analysis.MoveClassification
import com.example.chesslab.chess.analysis.PrincipalVariation
import com.example.chesslab.chess.model.ChessGame
import com.example.chesslab.chess.model.DrawReason
import com.example.chesslab.chess.model.ExplorationBranch
import com.example.chesslab.chess.model.GameMove
import com.example.chesslab.chess.model.GameStatus
import com.example.chesslab.chess.model.PieceColor
import com.example.chesslab.chess.model.Position
import com.example.chesslab.chess.model.Square
import com.example.chesslab.chess.rules.ChessRules
import com.example.chesslab.chess.rules.FenCodec
import com.example.chesslab.data.AppPreferences
import com.example.chesslab.data.UserSettings
import com.example.chesslab.ui.components.BestMoveArrowDefaults
import com.example.chesslab.ui.components.BestMoveArrowGeometry
import com.example.chesslab.ui.components.BestMoveArrowResolver
import com.example.chesslab.ui.components.SettingsSheet
import com.example.chesslab.ui.state.ChessLabUiState
import com.example.ui.theme.ChessLabTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
class BestMoveArrowTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun resolver_triggerRules_enforceAllConditions() {
        val start = Position.STARTING

        // Non-best White move -> shows arrow
        val whiteArrow = BestMoveArrowResolver.resolve(
            showBestMoveArrows = true,
            currentStatus = GameStatus.Active,
            playedMoveUci = "h2h3",
            bestMoveUci = "g1f3",
            classification = MoveClassification.INACCURACY,
            positionBefore = start
        )
        assertNotNull(whiteArrow)
        assertEquals("g1f3", whiteArrow?.uci)
        assertTrue(whiteArrow!!.isKnight)
        assertEquals(Square.parse("g3"), whiteArrow.bendSquare)

        // Non-best Black move (with Check status) -> shows arrow
        val blackArrow = BestMoveArrowResolver.resolve(
            showBestMoveArrows = true,
            currentStatus = GameStatus.Check(PieceColor.WHITE),
            playedMoveUci = "a7a6",
            bestMoveUci = "d8h4",
            classification = MoveClassification.BLUNDER,
            positionBefore = null
        )
        assertNotNull(blackArrow)
        assertFalse(blackArrow!!.isKnight)
        assertNull(blackArrow.bendSquare)

        // Excluded classifications: BEST, BOOK, FORCED, null
        for (excluded in listOf(
            MoveClassification.BEST,
            MoveClassification.BOOK,
            MoveClassification.FORCED,
            null
        )) {
            assertNull(
                BestMoveArrowResolver.resolve(
                    showBestMoveArrows = true,
                    currentStatus = GameStatus.Active,
                    playedMoveUci = "h2h3",
                    bestMoveUci = "g1f3",
                    classification = excluded,
                    positionBefore = start
                )
            )
        }

        // Toggle OFF suppresses arrow
        assertNull(
            BestMoveArrowResolver.resolve(
                showBestMoveArrows = false,
                currentStatus = GameStatus.Active,
                playedMoveUci = "h2h3",
                bestMoveUci = "g1f3",
                classification = MoveClassification.MISTAKE,
                positionBefore = start
            )
        )

        // Missing or blank bestMoveUci suppresses arrow
        assertNull(
            BestMoveArrowResolver.resolve(
                showBestMoveArrows = true,
                currentStatus = GameStatus.Active,
                playedMoveUci = "h2h3",
                bestMoveUci = "   ",
                classification = MoveClassification.MISTAKE,
                positionBefore = start
            )
        )

        // Castling equivalence (e1g1 == e1h1) suppresses arrow
        assertNull(
            BestMoveArrowResolver.resolve(
                showBestMoveArrows = true,
                currentStatus = GameStatus.Active,
                playedMoveUci = "e1g1",
                bestMoveUci = "E1H1",
                classification = MoveClassification.GOOD,
                positionBefore = null
            )
        )

        // Promotion suffix preserved: e7e8q != e7e8r -> arrow shown
        val underPromoArrow = BestMoveArrowResolver.resolve(
            showBestMoveArrows = true,
            currentStatus = GameStatus.Active,
            playedMoveUci = "e7e8r",
            bestMoveUci = "e7e8q",
            classification = MoveClassification.MISTAKE,
            positionBefore = null
        )
        assertNotNull(underPromoArrow)
        assertEquals(Square.parse("e7"), underPromoArrow?.from)
        assertEquals(Square.parse("e8"), underPromoArrow?.to)
        assertFalse(underPromoArrow!!.isKnight)

        // Same promotion (case-insensitive) -> suppressed
        assertNull(
            BestMoveArrowResolver.resolve(
                showBestMoveArrows = true,
                currentStatus = GameStatus.Active,
                playedMoveUci = "e7e8q",
                bestMoveUci = "E7E8Q",
                classification = MoveClassification.GOOD,
                positionBefore = null
            )
        )

        // Terminal states suppress arrow
        assertNull(
            BestMoveArrowResolver.resolve(
                showBestMoveArrows = true,
                currentStatus = GameStatus.Checkmate(PieceColor.WHITE),
                playedMoveUci = "h2h3",
                bestMoveUci = "g1f3",
                classification = MoveClassification.BLUNDER,
                positionBefore = start
            )
        )
        assertNull(
            BestMoveArrowResolver.resolve(
                showBestMoveArrows = true,
                currentStatus = GameStatus.Stalemate,
                playedMoveUci = "h2h3",
                bestMoveUci = "g1f3",
                classification = MoveClassification.BLUNDER,
                positionBefore = start
            )
        )
        assertNull(
            BestMoveArrowResolver.resolve(
                showBestMoveArrows = true,
                currentStatus = GameStatus.Draw(DrawReason.THREEFOLD_REPETITION),
                playedMoveUci = "h2h3",
                bestMoveUci = "g1f3",
                classification = MoveClassification.BLUNDER,
                positionBefore = start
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
    fun uiState_resolvesMainlineAndVariationArrows_fromCacheOnly() {
        val start = Position.STARTING
        val h3Move = ChessRules.parseSan(start, "h3").getOrThrow()
        val h3Applied = ChessRules.applyMove(start, h3Move).getOrThrow()
        val gm1 = GameMove(
            ply = 1,
            fullMoveNumber = 1,
            side = PieceColor.WHITE,
            move = h3Applied.move,
            san = h3Applied.san,
            resultingPosition = h3Applied.position,
            statusAfter = h3Applied.status
        )
        val game = ChessGame(
            id = "test_game",
            headers = com.example.chesslab.chess.model.PgnHeaders(),
            initialPosition = start,
            initialFen = FenCodec.encode(start),
            moves = listOf(gm1),
            resultToken = "*",
            rawPgn = "1. h3 *",
            warnings = emptyList()
        )

        // Mainline arrow from moveBestMoves
        val mainlineState = ChessLabUiState(
            game = game,
            currentPly = 1,
            currentPosition = h3Applied.position,
            currentStatus = h3Applied.status,
            lastMove = h3Applied.move,
            lastMoveClassification = MoveClassification.INACCURACY,
            moveClassifications = mapOf(1 to MoveClassification.INACCURACY),
            moveBestMoves = mapOf(1 to "g1f3")
        )
        val mainlineArrow = mainlineState.currentBestMoveArrow
        assertNotNull(mainlineArrow)
        assertEquals("g1f3", mainlineArrow?.uci)
        assertTrue(mainlineArrow!!.isKnight)

        // Variation without cached best move -> null
        val branch = ExplorationBranch(
            branchFromPly = 0,
            basePosition = start,
            moves = listOf(gm1)
        )
        val uncachedVarState = mainlineState.copy(
            isExploring = true,
            explorationBranch = branch,
            branchOffset = 1,
            lastMoveClassification = null,
            variationBestMoves = emptyMap()
        )
        assertNull(uncachedVarState.currentBestMoveArrow)

        // Variation with cached best move via fenPrincipalVariations -> resolves arrow
        val startNorm = FenCodec.toNormalizedPositionKey(start)
        val cachedVarState = uncachedVarState.copy(
            lastMoveClassification = MoveClassification.MISTAKE,
            fenPrincipalVariations = mapOf(
                startNorm to listOf(
                    PrincipalVariation(
                        rank = 1,
                        score = EngineScore.Centipawns(30),
                        uciMoves = listOf("e2e4")
                    )
                )
            )
        )
        val varArrow = cachedVarState.currentBestMoveArrow
        assertNotNull(varArrow)
        assertEquals("e2e4", varArrow?.uci)
        assertFalse(varArrow!!.isKnight)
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
