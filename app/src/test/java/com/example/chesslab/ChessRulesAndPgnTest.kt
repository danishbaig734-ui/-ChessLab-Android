package com.example.chesslab

import com.example.chesslab.chess.model.DrawReason
import com.example.chesslab.chess.model.ExplorationBranch
import com.example.chesslab.chess.model.GameMove
import com.example.chesslab.chess.model.GameStatus
import com.example.chesslab.chess.model.PgnImportResult
import com.example.chesslab.chess.model.PieceColor
import com.example.chesslab.chess.model.PieceType
import com.example.chesslab.chess.model.Position
import com.example.chesslab.chess.model.Square
import com.example.chesslab.chess.pgn.PgnExporter
import com.example.chesslab.chess.pgn.PgnParser
import com.example.chesslab.chess.rules.ChessRules
import com.example.chesslab.chess.rules.FenCodec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChessRulesAndPgnTest {

    // Exact Chess.com example PGN provided in the user specification
    private val sampleChessComPgn = """[Site "Chess.com"][Date "2026-12-25"][White "shpitizka"][Black "ModinDonTCare"][Result "0-1"][WhiteElo "575"][BlackElo "599"][TimeControl "600"]1. Nf3 d5 2. Ng5 Bf5 3. e3 Nc6 4. Nxf7 Kxf72. Qh5+ g6 6. Qf3 e6 7. g4 Nb43. gxf5 Nxc2+ 9. Kd1 Nxa14. fxe6+ Kxe6 11. Bd3 Nf65. e4 dxe4 13. Bxe4 Nxe46. Qxe4+ Kf7 15. Qc4+ Ke87. Re1+ Be7 17. Qa4+ c68. Qf4 Qc7 19. Re4 Qd79. Qe3 Rf8 21. b3 Rf710. Ba3 b6 23. Bxe7 Rxe711. Nc3 Rxe4 25. Nxe4 Qg4+12. Ke1 Nc2+ 27. Kf1 Nxe3+13. fxe3 Qxe4 29. Ke2 Qg2+14. Kd3 Qxh2 31. a4 Rd8+15. Kc3 Qxd2+ 0-1"""

    // --- 1. Mathematical Perft verification of chess move generator ---

    @Test
    fun perft_startingPosition() {
        val pos = Position.STARTING
        assertEquals(20L, ChessRules.perft(pos, 1))
        assertEquals(400L, ChessRules.perft(pos, 2))
        assertEquals(8902L, ChessRules.perft(pos, 3))
    }

    @Test
    fun perft_kiwipeteCastlingAndPins() {
        val fen = "r3k2r/p1ppqpb1/bn2pnp1/3PN3/1p2P3/2N2Q1p/PPPBBPPP/R3K2R w KQkq - 0 1"
        val pos = FenCodec.decode(fen).getOrThrow()
        assertEquals(48L, ChessRules.perft(pos, 1))
        assertEquals(2039L, ChessRules.perft(pos, 2))
    }

    @Test
    fun perft_enPassantAndHorizontalPin() {
        val fen = "8/2p5/3p4/KP5r/1R3p1k/8/4P1P1/8 w - - 0 1"
        val pos = FenCodec.decode(fen).getOrThrow()
        assertEquals(14L, ChessRules.perft(pos, 1))
        assertEquals(191L, ChessRules.perft(pos, 2))
        assertEquals(2812L, ChessRules.perft(pos, 3))
    }

    @Test
    fun perft_promotionsAndChecks() {
        val fen = "r3k2r/Pppp1ppp/1b3nbN/nP6/BBP1P3/q4N2/Pp1P2PP/R2Q1RK1 w kq - 0 1"
        val pos = FenCodec.decode(fen).getOrThrow()
        assertEquals(6L, ChessRules.perft(pos, 1))
        assertEquals(264L, ChessRules.perft(pos, 2))
    }

    // --- 2. Example Chess.com PGN strictly validated against real rules ---

    @Test
    fun importSampleChessComPgn_validatesAll64PliesAndMetadata() {
        val result = PgnParser.parse(sampleChessComPgn)
        assertTrue("Expected success but got: $result", result is PgnImportResult.Success)
        val success = result as PgnImportResult.Success
        assertEquals(1, success.games.size)

        val game = success.games.first()
        assertEquals("Chess.com", game.headers.site)
        assertEquals("2026-12-25", game.headers.date)
        assertEquals("shpitizka", game.headers.white)
        assertEquals("ModinDonTCare", game.headers.black)
        assertEquals("575", game.headers.whiteElo)
        assertEquals("599", game.headers.blackElo)
        assertEquals("600", game.headers.timeControl)
        assertEquals("0-1", game.resultToken)

        // All 32 full moves = 64 legal plies validated
        assertEquals(64, game.moves.size)
        assertEquals("Nf3", game.moves.first().san)
        assertEquals("Qxd2+", game.moves.last().san)
        assertEquals(32, game.moves.last().fullMoveNumber)
        assertEquals(PieceColor.BLACK, game.moves.last().side)
        assertTrue(game.moves.last().statusAfter is GameStatus.Check)

        // Warning recorded because pasted PGN had scrambled odd move numbers
        assertTrue("Expected move numbering warning", game.warnings.isNotEmpty())
    }

    // --- 3. Different game results (1-0 and 1/2-1/2) ---

    @Test
    fun importPgn_withWhiteWinAndDrawResults() {
        val whiteWinPgn = """
            [Event "Casual"]
            [White "Alice"]
            [Black "Bob"]
            [Result "1-0"]

            1. e4 e5 2. Qh5 Nc6 3. Bc4 Nf6 4. Qxf7# 1-0
        """.trimIndent()
        val res1 = PgnParser.parse(whiteWinPgn) as PgnImportResult.Success
        assertEquals("1-0", res1.games[0].resultToken)
        assertTrue(res1.games[0].moves.last().statusAfter is GameStatus.Checkmate)

        val drawPgn = """
            [Event "Draw Game"]
            [White "Carol"]
            [Black "Dave"]
            [Result "1/2-1/2"]

            1. e4 e5 2. Nf3 Nc6 3. Bb5 a6 1/2-1/2
        """.trimIndent()
        val res2 = PgnParser.parse(drawPgn) as PgnImportResult.Success
        assertEquals("1/2-1/2", res2.games[0].resultToken)
    }

    // --- 4. Custom FEN starting position ---

    @Test
    fun importPgn_fromCustomFenPosition() {
        val customFenPgn = """
            [Event "Endgame Study"]
            [SetUp "1"]
            [FEN "4k3/4P3/4K3/8/8/8/8/8 w - - 0 1"]
            [Result "1/2-1/2"]

            1. Kd6 Kf7 2. Kd7 Kg7 3. e8=Q 1/2-1/2
        """.trimIndent()
        val res = PgnParser.parse(customFenPgn)
        assertTrue("Expected valid custom FEN PGN: $res", res is PgnImportResult.Success)
        val game = (res as PgnImportResult.Success).games.first()
        assertTrue(game.isCustomStartPosition)
        assertEquals(5, game.moves.size)
        assertEquals("e8=Q", game.moves.last().san)
    }

    // --- 5. Illegal move rejection ---

    @Test
    fun importPgn_rejectsIllegalMovesWithUsefulError() {
        val illegalPgn = """
            [White "PlayerA"]
            [Black "PlayerB"]
            [Result "*"]

            1. e4 e5 2. Nf3 d6 3. d4 Qxd2+ *
        """.trimIndent()
        val res = PgnParser.parse(illegalPgn)
        assertTrue(res is PgnImportResult.Failure)
        val err = (res as PgnImportResult.Failure).errors.first()
        assertTrue("Unexpected error message: '${err.message}'", err.message.contains("Qxd2+"))
        assertEquals(3, err.moveNumber)
    }

    // --- 6. Castling legality rules ---

    @Test
    fun castling_validAndIllegalCases() {
        // Legal kingside & queenside
        val pos = FenCodec.decode("r3k2r/8/8/8/8/8/8/R3K2R w KQkq - 0 1").getOrThrow()
        assertNotNull(ChessRules.parseSan(pos, "O-O").getOrNull())
        assertNotNull(ChessRules.parseSan(pos, "O-O-O").getOrNull())

        // Cannot castle through attacked square (f1 attacked by black bishop on c4)
        val throughCheck = FenCodec.decode("4k3/8/8/8/2b5/8/8/R3K2R w KQ - 0 1").getOrThrow()
        assertTrue(ChessRules.parseSan(throughCheck, "O-O").isFailure)
        // Queenside castle is still legal
        assertNotNull(ChessRules.parseSan(throughCheck, "O-O-O").getOrNull())

        // Cannot castle out of check (white king on e1 attacked by black rook on e8; black king safe on g8)
        val inCheck = FenCodec.decode("4r1k1/8/8/8/8/8/8/R3K2R w KQ - 0 1").getOrThrow()
        assertTrue(ChessRules.parseSan(inCheck, "O-O").isFailure)
        assertTrue(ChessRules.parseSan(inCheck, "O-O-O").isFailure)
    }

    // --- 7. En passant & discovered horizontal check pin ---

    @Test
    fun enPassant_allowedNormallyAndBlockedWhenExposingKing() {
        val legalEpPos = FenCodec.decode("4k3/8/8/3pP3/8/8/8/4K3 w - d6 0 1").getOrThrow()
        val epMove = ChessRules.parseSan(legalEpPos, "exd6").getOrNull()
        assertNotNull(epMove)
        assertTrue(epMove!!.isEnPassant)
        val afterEp = ChessRules.applyMove(legalEpPos, epMove).getOrThrow().position
        assertNull(afterEp.pieceAt(Square.parse("d5")!!))
        assertEquals(PieceType.PAWN, afterEp.pieceAt(Square.parse("d6")!!)?.type)

        // Horizontal pin: white king on a5, white pawn b5, black pawn c5 (en passant c6), black rook h5
        val pinnedEpPos = FenCodec.decode("4k3/8/8/KPp4r/8/8/8/8 w - c6 0 1").getOrThrow()
        assertTrue("EP must be illegal when it exposes king horizontally", ChessRules.parseSan(pinnedEpPos, "bxc6").isFailure)
    }

    // --- 8. Pawn promotion ---

    @Test
    fun pawnPromotion_supportsAllFourPiecesAndRejectsOmittedChoice() {
        val pos = FenCodec.decode("4k3/P7/8/8/8/8/8/4K3 w - - 0 1").getOrThrow()
        assertTrue(ChessRules.requiresPromotion(pos, Square.parse("a7")!!, Square.parse("a8")!!))
        assertTrue(ChessRules.parseSan(pos, "a8").isFailure)
        for (choice in listOf("Q", "R", "B", "N")) {
            val move = ChessRules.parseSan(pos, "a8=$choice").getOrNull()
            assertNotNull("Expected promotion to $choice", move)
            assertEquals(choice, move!!.promotion?.sanChar)
        }
    }

    // --- 9. Checkmate, stalemate & draw conditions ---

    @Test
    fun checkmateStalemateAndDrawConditions() {
        // Stalemate: Black king h8, White queen g6, White king f6
        val stalemate = FenCodec.decode("7k/8/5KQ1/8/8/8/8/8 b - - 0 1").getOrThrow()
        assertEquals(GameStatus.Stalemate, ChessRules.evaluateStatus(stalemate))

        // Insufficient material: K vs K
        val kVsK = FenCodec.decode("4k3/8/8/8/8/8/8/4K3 w - - 0 1").getOrThrow()
        assertEquals(GameStatus.Draw(DrawReason.INSUFFICIENT_MATERIAL), ChessRules.evaluateStatus(kVsK))

        // Fifty move rule
        val fiftyMove = FenCodec.decode("4k3/8/8/8/8/8/8/R3K3 w - - 100 60").getOrThrow()
        assertEquals(GameStatus.Draw(DrawReason.FIFTY_MOVE_RULE), ChessRules.evaluateStatus(fiftyMove))
    }

    // --- 10 & 11. Export original PGN & explored variation ---

    @Test
    fun exportOriginalAndVariation_preservesMetadataAndOriginalGame() {
        val original = (PgnParser.parse(sampleChessComPgn) as PgnImportResult.Success).games.first()
        val exportedOriginal = PgnExporter.exportOriginal(original)

        // Round-trip re-parse must succeed with zero warnings and identical 64 plies!
        val reparsed = PgnParser.parse(exportedOriginal) as PgnImportResult.Success
        assertEquals(64, reparsed.games.first().moves.size)
        assertTrue(reparsed.warnings.isEmpty())
        assertTrue(exportedOriginal.contains("[White \"shpitizka\"]"))
        assertTrue(exportedOriginal.contains("[Black \"ModinDonTCare\"]"))
        assertTrue(exportedOriginal.contains("[Result \"0-1\"]"))

        // Build exploration branch after ply 1 (1. Nf3) playing alternative 1... e5 instead of 1... d5
        val basePos = original.positionAtPly(1)
        val altMove = ChessRules.parseSan(basePos, "e5").getOrThrow()
        val applied = ChessRules.applyMove(basePos, altMove).getOrThrow()
        val branch = ExplorationBranch(
            branchFromPly = 1,
            basePosition = basePos,
            moves = listOf(
                GameMove(
                    ply = 2,
                    fullMoveNumber = 1,
                    side = PieceColor.BLACK,
                    move = applied.move,
                    san = applied.san,
                    resultingPosition = applied.position,
                    statusAfter = applied.status,
                    isExploration = true
                )
            )
        )

        val exportedVar = PgnExporter.exportVariation(original, branch)
        assertTrue(exportedVar.contains("1. Nf3 e5 *"))
        assertTrue(exportedVar.contains("(Variation)"))
        assertTrue(exportedVar.contains("[White \"shpitizka\"]"))
        // Original game remains untouched!
        assertEquals("d5", original.moves[1].san)
        assertFalse(original.moves[1].isExploration)
    }

    // --- 12. Multi-game PGN import ---

    @Test
    fun importMultiGamePgn_parsesAllGamesIndependently() {
        val multi = """
            [Event "Game One"]
            [White "A"]
            [Black "B"]
            [Result "1-0"]

            1. e4 e5 2. Qh5 Nc6 3. Bc4 Nf6 4. Qxf7# 1-0

            [Event "Game Two"]
            [White "C"]
            [Black "D"]
            [Result "0-1"]

            1. f3 e5 2. g4 Qh4# 0-1
        """.trimIndent()
        val result = PgnParser.parse(multi) as PgnImportResult.Success
        assertEquals(2, result.games.size)
        assertEquals("A", result.games[0].headers.white)
        assertEquals("1-0", result.games[0].resultToken)
        assertEquals("C", result.games[1].headers.white)
        assertEquals("0-1", result.games[1].resultToken)
    }
}
