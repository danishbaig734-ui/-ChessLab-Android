package com.example.chesslab.chess.pgn

import com.example.chesslab.chess.model.ChessGame
import com.example.chesslab.chess.model.ExplorationBranch
import com.example.chesslab.chess.model.GameMove
import com.example.chesslab.chess.model.PieceColor

/**
 * Exports either the original game or an explored variation as clean, standards-compliant PGN
 * preserving all original metadata headers.
 */
object PgnExporter {

    private const val MAX_LINE_LENGTH = 80

    fun exportOriginal(game: ChessGame): String {
        return buildPgn(
            tags = ensureStandardHeaders(game),
            moves = game.moves,
            resultToken = game.resultToken.ifBlank { game.headers.result.ifBlank { "*" } }
        )
    }

    fun exportVariation(game: ChessGame, branch: ExplorationBranch): String {
        val tags = ensureStandardHeaders(game).toMutableMap()
        val existingEvent = tags["Event"]?.takeIf { it.isNotBlank() && it != "?" } ?: "ChessLab Game"
        tags["Event"] = "$existingEvent (Variation)"
        tags["Result"] = "*"
        tags["Annotator"] = "ChessLab Exploration"

        // Combine original mainline prefix up to branchFromPly with the explored alternative moves
        val prefixMoves = game.moves.take(branch.branchFromPly.coerceIn(0, game.moves.size))
        val combinedMoves = prefixMoves + branch.moves

        return buildPgn(
            tags = tags,
            moves = combinedMoves,
            resultToken = "*"
        )
    }

    private fun ensureStandardHeaders(game: ChessGame): LinkedHashMap<String, String> {
        val ordered = LinkedHashMap<String, String>()
        val src = game.headers.tags

        // Seven Tag Roster preferred ordering when present
        val roster = listOf("Event", "Site", "Date", "Round", "White", "Black", "Result")
        for (key in roster) {
            src[key]?.let { ordered[key] = it }
        }
        // Remaining headers preserved verbatim
        for ((k, v) in src) {
            if (!ordered.containsKey(k)) {
                ordered[k] = v
            }
        }

        if (game.isCustomStartPosition) {
            ordered["SetUp"] = "1"
            ordered["FEN"] = game.initialFen
        }

        if (!ordered.containsKey("White")) ordered["White"] = "White"
        if (!ordered.containsKey("Black")) ordered["Black"] = "Black"
        if (!ordered.containsKey("Result")) ordered["Result"] = game.resultToken.ifBlank { "*" }

        return ordered
    }

    private fun buildPgn(
        tags: Map<String, String>,
        moves: List<GameMove>,
        resultToken: String
    ): String = buildString {
        for ((key, value) in tags) {
            val escaped = value.replace("\\", "\\\\").replace("\"", "\\\"")
            append('[').append(key).append(" \"").append(escaped).append("\"]\n")
        }
        append('\n')

        val tokens = mutableListOf<String>()
        moves.forEachIndexed { index, gameMove ->
            if (gameMove.side == PieceColor.WHITE) {
                tokens.add("${gameMove.fullMoveNumber}.")
            } else if (index == 0) {
                tokens.add("${gameMove.fullMoveNumber}...")
            }
            tokens.add(gameMove.san)
            for (nag in gameMove.nags) {
                tokens.add(nag)
            }
            if (!gameMove.comment.isNullOrBlank()) {
                tokens.add("{${gameMove.comment.replace("}", "")}}")
            }
        }
        tokens.add(resultToken.ifBlank { "*" })

        // Wrap lines nicely around 80 columns
        var lineLen = 0
        for (token in tokens) {
            if (lineLen == 0) {
                append(token)
                lineLen = token.length
            } else if (lineLen + 1 + token.length > MAX_LINE_LENGTH) {
                append('\n')
                append(token)
                lineLen = token.length
            } else {
                append(' ')
                append(token)
                lineLen += 1 + token.length
            }
        }
    }.trimEnd() + "\n"
}
