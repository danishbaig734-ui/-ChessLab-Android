package com.example.chesslab.chess.pgn

import com.example.chesslab.chess.model.ChessGame
import com.example.chesslab.chess.model.GameMove
import com.example.chesslab.chess.model.PgnError
import com.example.chesslab.chess.model.PgnHeaders
import com.example.chesslab.chess.model.PgnImportResult
import com.example.chesslab.chess.model.PgnWarning
import com.example.chesslab.chess.model.Position
import com.example.chesslab.chess.rules.ChessRules
import com.example.chesslab.chess.rules.FenCodec
import java.util.UUID

/**
 * Parses and strictly validates single- or multi-game PGN text against real chess rules.
 * Never silently discards illegal moves.
 */
object PgnParser {

    fun parse(pgnText: String): PgnImportResult {
        if (pgnText.isBlank()) {
            return PgnImportResult.Failure(
                listOf(PgnError(gameIndex = 0, message = "PGN input is empty."))
            )
        }

        val rawGames = PgnTokenizer.splitGames(pgnText)
        if (rawGames.isEmpty()) {
            return PgnImportResult.Failure(
                listOf(PgnError(gameIndex = 0, message = "No valid PGN game headers or moves found."))
            )
        }

        val parsedGames = mutableListOf<ChessGame>()
        val allWarnings = mutableListOf<PgnWarning>()
        val errors = mutableListOf<PgnError>()

        rawGames.forEachIndexed { index, raw ->
            val gameResult = parseSingleGame(index, raw)
            gameResult.fold(
                onSuccess = { game ->
                    parsedGames.add(game)
                    allWarnings.addAll(game.warnings)
                },
                onFailure = { error ->
                    errors.add(error)
                }
            )
        }

        return if (parsedGames.isEmpty()) {
            PgnImportResult.Failure(errors)
        } else if (errors.isNotEmpty()) {
            // Do not silently hide malformed or illegal games — report errors explicitly.
            PgnImportResult.Failure(errors)
        } else {
            PgnImportResult.Success(games = parsedGames, warnings = allWarnings)
        }
    }

    private fun parseSingleGame(
        gameIndex: Int,
        raw: PgnTokenizer.RawGame
    ): GameResult {
        val headers = PgnHeaders(raw.headers)
        val warnings = mutableListOf<PgnWarning>()

        // Resolve initial position (supports custom FEN / SetUp tags)
        val initialFen = headers.fen ?: Position.STARTING_FEN
        val initialPosition = FenCodec.decode(initialFen).getOrElse { ex ->
            return GameResult.Err(
                PgnError(
                    gameIndex = gameIndex,
                    message = "Game ${gameIndex + 1}: Invalid FEN header — ${ex.message}"
                )
            )
        }

        val tokenList = PgnTokenizer.tokenizeMoveText(raw.moveText).getOrElse { ex ->
            return GameResult.Err(
                PgnError(
                    gameIndex = gameIndex,
                    message = "Game ${gameIndex + 1}: ${ex.message}"
                )
            )
        }

        // Track repetition counts from initial position
        val repCounts = mutableMapOf<String, Int>()
        repCounts[initialPosition.repetitionKey()] = 1

        var currentPosition = initialPosition
        val moves = mutableListOf<GameMove>()
        var resultToken = headers.result
        var numberingWarningCount = 0
        var lastMoveNumberSeen: Int? = null
        var sawResultToken = false

        for (token in tokenList) {
            when (token) {
                is PgnTokenizer.MoveToken.Comment -> {
                    if (moves.isNotEmpty()) {
                        val last = moves.removeAt(moves.lastIndex)
                        val combined = if (last.comment.isNullOrBlank()) token.text else "${last.comment} ${token.text}"
                        moves.add(last.copy(comment = combined))
                    }
                }
                is PgnTokenizer.MoveToken.Nag -> {
                    if (moves.isNotEmpty()) {
                        val last = moves.removeAt(moves.lastIndex)
                        moves.add(last.copy(nags = last.nags + token.text))
                    }
                }
                is PgnTokenizer.MoveToken.MoveNumber -> {
                    if (token.number != currentPosition.fullMoveNumber) {
                        numberingWarningCount++
                        if (numberingWarningCount == 1) {
                            warnings.add(
                                PgnWarning(
                                    message = "Move numbering normalized in pasted PGN (expected ${currentPosition.fullMoveNumber}., found ${token.number}.). All moves were strictly validated.",
                                    ply = moves.size + 1
                                )
                            )
                        }
                    }
                    lastMoveNumberSeen = token.number
                }
                is PgnTokenizer.MoveToken.Result -> {
                    if (sawResultToken) {
                        return GameResult.Err(
                            PgnError(
                                gameIndex = gameIndex,
                                message = "Game ${gameIndex + 1}: Multiple result tokens found in movetext.",
                                token = token.text
                            )
                        )
                    }
                    resultToken = token.text
                    sawResultToken = true
                }
                is PgnTokenizer.MoveToken.San -> {
                    if (sawResultToken) {
                        return GameResult.Err(
                            PgnError(
                                gameIndex = gameIndex,
                                message = "Game ${gameIndex + 1}: Found move '${token.text}' after game result '$resultToken'.",
                                token = token.text,
                                moveNumber = currentPosition.fullMoveNumber,
                                side = currentPosition.sideToMove
                            )
                        )
                    }

                    // Ignore stray 'e.p.' annotation token if separated by whitespace
                    if (token.text.equals("e.p.", ignoreCase = true) || token.text == "ep") {
                        continue
                    }

                    val legalMove = ChessRules.parseSan(currentPosition, token.text).getOrElse { ex ->
                        val moveLabel = "${currentPosition.fullMoveNumber}${if (currentPosition.sideToMove == com.example.chesslab.chess.model.PieceColor.WHITE) "." else "..."} ${token.text}"
                        return GameResult.Err(
                            PgnError(
                                gameIndex = gameIndex,
                                message = "Game ${gameIndex + 1}, move $moveLabel: ${ex.message}",
                                token = token.text,
                                moveNumber = currentPosition.fullMoveNumber,
                                side = currentPosition.sideToMove
                            )
                        )
                    }

                    val applied = ChessRules.applyMove(currentPosition, legalMove, repCounts).getOrElse { ex ->
                        return GameResult.Err(
                            PgnError(
                                gameIndex = gameIndex,
                                message = "Game ${gameIndex + 1}, move ${currentPosition.fullMoveNumber} '${token.text}': ${ex.message}",
                                token = token.text,
                                moveNumber = currentPosition.fullMoveNumber,
                                side = currentPosition.sideToMove
                            )
                        )
                    }

                    val repKey = applied.position.repetitionKey()
                    repCounts[repKey] = (repCounts[repKey] ?: 0) + 1

                    moves.add(
                        GameMove(
                            ply = moves.size + 1,
                            fullMoveNumber = currentPosition.fullMoveNumber,
                            side = currentPosition.sideToMove,
                            move = applied.move,
                            san = applied.san,
                            resultingPosition = applied.position,
                            statusAfter = applied.status
                        )
                    )
                    currentPosition = applied.position
                    lastMoveNumberSeen = null
                }
            }
        }

        // If header had no Result but movetext did, keep normalized header map in sync
        val finalTags = LinkedHashMap(headers.tags)
        if (!finalTags.containsKey("Result") && resultToken.isNotBlank()) {
            finalTags["Result"] = resultToken
        }

        if (numberingWarningCount > 1) {
            warnings.add(
                PgnWarning(
                    message = "$numberingWarningCount move number labels were corrected to match the legal move sequence."
                )
            )
        }

        // Unused variable guard kept meaningful for future strict-mode toggle
        @Suppress("UNUSED_VARIABLE")
        val _lastNum = lastMoveNumberSeen

        // Reject completely empty games with no headers AND no moves
        if (headers.tags.isEmpty() && moves.isEmpty()) {
            return GameResult.Err(
                PgnError(gameIndex = gameIndex, message = "Game ${gameIndex + 1}: Contains no headers or legal moves.")
            )
        }

        return GameResult.Ok(
            ChessGame(
                id = UUID.randomUUID().toString(),
                headers = PgnHeaders(finalTags),
                initialPosition = initialPosition,
                initialFen = initialPosition.toFen(),
                moves = moves,
                resultToken = resultToken.ifBlank { "*" },
                rawPgn = raw.rawBlock,
                warnings = warnings
            )
        )
    }

    private sealed interface GameResult {
        data class Ok(val game: ChessGame) : GameResult
        data class Err(val error: PgnError) : GameResult

        fun fold(onSuccess: (ChessGame) -> Unit, onFailure: (PgnError) -> Unit) {
            when (this) {
                is Ok -> onSuccess(game)
                is Err -> onFailure(error)
            }
        }
    }
}
