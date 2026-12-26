package com.example.chesslab

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.example.chesslab.chess.analysis.MoveClassification
import com.example.chesslab.chess.analysis.MoveClassifier
import com.example.chesslab.chess.analysis.OpeningBook
import com.example.chesslab.chess.model.PgnImportResult
import com.example.chesslab.chess.model.PieceColor
import com.example.chesslab.chess.model.Position
import com.example.chesslab.chess.pgn.PgnParser
import com.example.chesslab.chess.rules.ChessRules
import com.example.chesslab.chess.rules.FenCodec
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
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
import java.io.ByteArrayInputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class OpeningBookPopularityTest {

    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        OpeningBook.clearForTesting()
    }

    @After
    fun tearDown() {
        OpeningBook.clearForTesting()
    }

    @Test
    fun firstMoves_commonAreBookAndRareAreNotBook() = runTest(testDispatcher) {
        val app = ApplicationProvider.getApplicationContext<Application>()
        OpeningBook.initialize(app, testDispatcher)

        assertTrue("Expected >3500 named openings", OpeningBook.entryCount > 3500)
        assertTrue("Expected >=400 frequency positions", OpeningBook.frequencyPositionCount >= 400)

        val start = Position.STARTING
        // Common first moves pass rank <= BOOK_MAX_TOP_MOVES and share >= BOOK_MIN_FREQUENCY_SHARE
        assertTrue("1.e4 should be Book", OpeningBook.isBookMove(start, "e2e4", plyNumber = 1))
        assertTrue("1.d4 should be Book", OpeningBook.isBookMove(start, "d2d4", plyNumber = 1))
        assertTrue("1.Nf3 should be Book", OpeningBook.isBookMove(start, "g1f3", plyNumber = 1))
        assertTrue("1.c4 should be Book", OpeningBook.isBookMove(start, "c2c4", plyNumber = 1))

        // Rare / sideline first moves must NOT be Book
        assertFalse("1.a3 should not be Book", OpeningBook.isBookMove(start, "a2a3", plyNumber = 1))
        assertFalse("1.h4 should not be Book", OpeningBook.isBookMove(start, "h2h4", plyNumber = 1))
        assertFalse("1.Nh3 (Amar) should not be Book", OpeningBook.isBookMove(start, "g1h3", plyNumber = 1))
        assertFalse("1.g4 (Grob) should not be Book", OpeningBook.isBookMove(start, "g2g4", plyNumber = 1))
        assertFalse("1.g3 (<1% in masters) should not be Book", OpeningBook.isBookMove(start, "g2g3", plyNumber = 1))
        assertFalse("1.b3 (<1% in masters) should not be Book", OpeningBook.isBookMove(start, "b2b3", plyNumber = 1))
        assertFalse("1.f4 (<1% in masters) should not be Book", OpeningBook.isBookMove(start, "f2f4", plyNumber = 1))

        // Opening name lookup MUST still work for rare named openings like Amar (1. Nh3)
        val afterNh3 = playSan(start, "Nh3")
        val amarInfo = OpeningBook.lookup(afterNh3)
        assertNotNull("Expected opening name lookup to still resolve Amar Opening", amarInfo)
        assertTrue("Expected Amar Opening name, got ${amarInfo?.name}", amarInfo!!.name.contains("Amar"))
    }

    @Test
    fun scandinavianAndRareSidelines_filteredByPopularityWhileNamesPreserved() = runTest(testDispatcher) {
        val app = ApplicationProvider.getApplicationContext<Application>()
        OpeningBook.initialize(app, testDispatcher)

        val afterE4 = playSan(Position.STARTING, "e4")

        // Early Scandinavian 1.e4 d5: rank #7, ~1.82% share in Lichess Masters -> Book
        val e4Stats = OpeningBook.getPositionStats(afterE4)
        assertNotNull(e4Stats)
        val d5Stat = e4Stats!!.moves.firstOrNull { it.uci == "d7d5" }
        assertNotNull("Expected d7d5 in master stats after 1.e4", d5Stat)
        val d5Share = d5Stat!!.count.toDouble() / e4Stats.totalGames.toDouble()
        assertTrue("Expected 1.e4 d5 share >= 1%, got $d5Share", d5Share >= OpeningBook.BOOK_MIN_FREQUENCY_SHARE)
        assertTrue("1.e4 d5 should be Book", OpeningBook.isBookMove(afterE4, "d7d5", plyNumber = 2))

        // Known but rare sidelines after 1.e4 MUST NOT be Book
        assertFalse("1...g5 (Borg) should not be Book", OpeningBook.isBookMove(afterE4, "g7g5", plyNumber = 2))
        assertFalse("1...f6 (Barnes) should not be Book", OpeningBook.isBookMove(afterE4, "f7f6", plyNumber = 2))
        assertFalse("1...Nc6 (Nimzowitsch, <1%) should not be Book", OpeningBook.isBookMove(afterE4, "b8c6", plyNumber = 2))
        assertFalse("1...b6 (Owen, <1%) should not be Book", OpeningBook.isBookMove(afterE4, "b7b6", plyNumber = 2))

        // Opening names for those rare sidelines must still resolve from chess-openings
        val afterBorg = playSan(afterE4, "g5")
        assertTrue(OpeningBook.lookup(afterBorg)?.name?.contains("Borg") == true)

        val afterBarnes = playSan(afterE4, "f6")
        assertTrue(OpeningBook.lookup(afterBarnes)?.name?.contains("Barnes") == true)

        val afterScand = playSan(afterE4, "d5")
        assertTrue(OpeningBook.lookup(afterScand)?.name?.contains("Scandinavian") == true)

        // Damiano Defense 1.e4 e5 2.Nf3 f6 must NOT be Book
        val damiano = (PgnParser.parse("1. e4 e5 2. Nf3 f6 *") as PgnImportResult.Success).games.first()
        val beforeF6 = damiano.moves[damiano.moves.lastIndex - 1].resultingPosition
        val f6Move = damiano.moves.last()
        assertFalse("Damiano 2...f6 should not be Book", OpeningBook.isBookMove(beforeF6, f6Move.move.uci, plyNumber = f6Move.ply))
        assertTrue(OpeningBook.lookup(f6Move.resultingPosition)?.name?.contains("Damiano") == true)
    }

    @Test
    fun normalGame_ruyLopezBreyer_noWallOfBookMoves() = runTest(testDispatcher) {
        val app = ApplicationProvider.getApplicationContext<Application>()
        OpeningBook.initialize(app, testDispatcher)

        val pgn40 = """
            1. e4 e5 2. Nf3 Nc6 3. Bb5 a6 4. Ba4 Nf6 5. O-O Be7 6. Re1 b5 7. Bb3 d6 8. c3 O-O
            9. h3 Nb8 10. d4 Nbd7 11. Nbd2 Bb7 12. Bc2 Re8 13. Nf1 Bf8 14. Ng3 g6 15. a4 c5
            16. d5 c4 17. Bg5 h6 18. Be3 Nc5 19. Qd2 Kh7 20. Ra2 Bg7 21. Rea1 Qc7 22. Nh2 Reb8
            23. Ng4 Nxg4 24. hxg4 Bc8 25. f3 Bd7 26. axb5 Bxb5 27. Kf2 Rh8 28. Rh1 Kg8 29. Bxh6 Bxh6
            30. Rxh6 Rxh6 31. Qxh6 Qe7 32. Ra1 Qf8 33. Qxf8+ Kxf8 34. Nf1 Rb8 35. Ne3 Bd7
            36. Nxc4 Ke7 37. Ke3 Bb5 38. Na5 Kf6 39. b4 Nd7 40. c4 Rc8 1/2-1/2
        """.trimIndent()
        val game = (PgnParser.parse(pgn40) as PgnImportResult.Success).games.first()

        var posBefore = game.initialPosition
        val bookPlies = mutableListOf<Int>()
        for (gm in game.moves) {
            val label = MoveClassifier.classify(
                mover = gm.side,
                playedMoveUci = gm.move.uci,
                bestMoveBeforeUci = gm.move.uci,
                whiteCpBefore = 25,
                whiteCpAfter = 25,
                plyNumber = gm.ply,
                positionBefore = posBefore
            )
            if (label == MoveClassification.BOOK) {
                bookPlies.add(gm.ply)
            }
            posBefore = gm.resultingPosition
        }

        // First common opening plies are Book, capped at BOOK_MAX_PLY (no deep wall of book moves)
        assertTrue("Expected early Ruy Lopez moves to be Book, got $bookPlies", bookPlies.size in 6..OpeningBook.BOOK_MAX_PLY)
        assertTrue("Expected all Book plies <= BOOK_MAX_PLY (${OpeningBook.BOOK_MAX_PLY}), got $bookPlies",
            bookPlies.all { it <= OpeningBook.BOOK_MAX_PLY })
        assertTrue("Expected 1.e4..5.O-O (plies 1..9) to be Book, got $bookPlies", (1..9).all { it in bookPlies })
        assertFalse("Expected ply 15+ not to be Book", bookPlies.any { it > OpeningBook.BOOK_MAX_PLY })

        // Verify opening name is still resolved for the game
        var latestOpening = OpeningBook.lookup(game.initialPosition)
        for (gm in game.moves) {
            OpeningBook.lookup(gm.resultingPosition)?.let { latestOpening = it }
        }
        assertNotNull("Opening name should still be detected", latestOpening)
        assertTrue("Expected Ruy Lopez, got ${latestOpening?.name}", latestOpening!!.name.contains("Ruy Lopez"))
    }

    @Test
    fun scoreLossAndMaxPlyGuards_rejectBadOrDeepMoves() {
        val syntheticKey = "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq -"
        val tsv = """
            # synthetic test book
            $syntheticKey	10000	e2e4:5000:0.550,d2d4:4000:0.540,g2g4:1000:0.350
        """.trimIndent()
        OpeningBook.loadFrequencyFromStream(ByteArrayInputStream(tsv.toByteArray(Charsets.UTF_8)))

        val start = FenCodec.decode("$syntheticKey 0 1").getOrThrow()
        assertTrue(OpeningBook.isBookMove(start, "e2e4", plyNumber = 1))
        assertTrue(OpeningBook.isBookMove(start, "d2d4", plyNumber = 1))
        // 10% share and rank #3, but whiteScore 0.350 vs #1 0.550 -> loss 0.200 > BOOK_MAX_AVG_SCORE_LOSS (0.12)
        assertFalse("Clearly losing trap move must not be Book", OpeningBook.isBookMove(start, "g2g4", plyNumber = 1))
        // Exceeding BOOK_MAX_PLY rejects even the #1 move
        assertFalse("Ply beyond BOOK_MAX_PLY must not be Book", OpeningBook.isBookMove(start, "e2e4", plyNumber = OpeningBook.BOOK_MAX_PLY + 1))

        // MoveClassifier respects score-loss and ply-cap guards
        val deepLabel = MoveClassifier.classify(
            mover = PieceColor.WHITE,
            playedMoveUci = "e2e4",
            bestMoveBeforeUci = "e2e4",
            whiteCpBefore = 20,
            whiteCpAfter = 20,
            plyNumber = OpeningBook.BOOK_MAX_PLY + 1,
            positionBefore = start
        )
        assertEquals(MoveClassification.BEST, deepLabel)
    }

    private fun playSan(position: Position, san: String): Position {
        val move = ChessRules.parseSan(position, san).getOrThrow()
        return ChessRules.applyMove(position, move).getOrThrow().position
    }
}
