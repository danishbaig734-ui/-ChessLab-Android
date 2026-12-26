package com.example.chesslab.data

import com.example.chesslab.chess.model.GameStatus
import com.example.chesslab.chess.model.PieceColor
import kotlin.math.abs

enum class GameOutcome {
    WON,
    LOST,
    STALEMATE,
    UNKNOWN
}

enum class ResolvedWinner {
    WHITE,
    BLACK,
    DRAW,
    UNKNOWN
}

object GameOutcomeResolver {

    const val MANUAL_WHITE = "WHITE"
    const val MANUAL_BLACK = "BLACK"
    const val MANUAL_DRAW = "DRAW"
    const val MANUAL_USER_WON = "USER_WON"
    const val MANUAL_USER_LOST = "USER_LOST"

    const val BOARD_WHITE_WIN = "WHITE_WIN"
    const val BOARD_BLACK_WIN = "BLACK_WIN"
    const val BOARD_STALEMATE = "STALEMATE"
    const val BOARD_DRAW = "DRAW"

    /**
     * Exact (trimmed) username match against White / Black PGN player names.
     */
    fun detectUserSide(white: String, black: String, username: String): PieceColor? {
        val clean = username.trim()
        if (clean.isEmpty()) return null
        val matchesWhite = white.trim() == clean
        val matchesBlack = black.trim() == clean
        return when {
            matchesWhite && !matchesBlack -> PieceColor.WHITE
            matchesBlack && !matchesWhite -> PieceColor.BLACK
            else -> null
        }
    }

    fun encodeBoardOutcome(status: GameStatus): String? = when (status) {
        is GameStatus.Checkmate -> if (status.winner == PieceColor.WHITE) BOARD_WHITE_WIN else BOARD_BLACK_WIN
        GameStatus.Stalemate -> BOARD_STALEMATE
        is GameStatus.Draw -> BOARD_DRAW
        GameStatus.Active, is GameStatus.Check -> null
    }

    fun manualOutcomeValue(userWon: Boolean, userSide: PieceColor?): String = when (userSide) {
        PieceColor.WHITE -> if (userWon) MANUAL_WHITE else MANUAL_BLACK
        PieceColor.BLACK -> if (userWon) MANUAL_BLACK else MANUAL_WHITE
        null -> if (userWon) MANUAL_USER_WON else MANUAL_USER_LOST
    }

    /**
     * Parses PGN or cumulative series scores like "1-0", "0-1", "1/2-1/2", "1-1", "2-0", "1.5-0.5".
     */
    fun parseScorePair(resultToken: String): Pair<Double, Double>? {
        val clean = resultToken.trim()
        if (clean.isEmpty() || clean == "*") return null
        if (clean == "1/2-1/2" || clean == "½-½") return 0.5 to 0.5

        val parts = clean.split('-')
        if (parts.size != 2) return null
        val left = parseHalfScore(parts[0].trim()) ?: return null
        val right = parseHalfScore(parts[1].trim()) ?: return null
        if (left < 0.0 || right < 0.0) return null
        return left to right
    }

    private fun parseHalfScore(token: String): Double? {
        if (token.isEmpty()) return null
        if (token == "1/2" || token == "½") return 0.5
        if (token.endsWith("½")) {
            val whole = token.dropLast(1).toIntOrNull() ?: return null
            return whole + 0.5
        }
        return token.toDoubleOrNull()
    }

    /**
     * Resolves which side (or Draw) won the game, consulting:
     * 1) Manual confirmation if stored
     * 2) Actual board-state termination (checkmate/stalemate/draw)
     * 3) Standard PGN result ("1-0", "0-1", "1/2-1/2")
     * 4) Prior cached games between the exact same White and Black players when the PGN holds
     *    a cumulative series score (e.g., previous "1-0" and current "2-0" -> White won again;
     *    previous "1-0" and current "1-1" -> Black won).
     */
    fun resolveWinner(
        record: SavedGameRecord,
        allGames: List<SavedGameRecord>
    ): ResolvedWinner {
        when (record.manualOutcome) {
            MANUAL_WHITE -> return ResolvedWinner.WHITE
            MANUAL_BLACK -> return ResolvedWinner.BLACK
            MANUAL_DRAW -> return ResolvedWinner.DRAW
        }

        when (record.boardOutcome) {
            BOARD_WHITE_WIN -> return ResolvedWinner.WHITE
            BOARD_BLACK_WIN -> return ResolvedWinner.BLACK
            BOARD_STALEMATE, BOARD_DRAW -> return ResolvedWinner.DRAW
        }

        val cleanResult = record.result.trim()
        when (cleanResult) {
            "1-0" -> return ResolvedWinner.WHITE
            "0-1" -> return ResolvedWinner.BLACK
            "1/2-1/2", "½-½", "0.5-0.5" -> return ResolvedWinner.DRAW
        }

        val currScore = parseScorePair(cleanResult) ?: return ResolvedWinner.UNKNOWN
        val (currW, currB) = currScore

        val targetWhite = record.white.trim()
        val targetBlack = record.black.trim()
        if (targetWhite.isEmpty() || targetBlack.isEmpty()) return ResolvedWinner.UNKNOWN

        val candidates = allGames.mapNotNull { other ->
            if (other.id == record.id) return@mapNotNull null
            if (other.white.trim() != targetWhite || other.black.trim() != targetBlack) return@mapNotNull null
            val prevScore = parseScorePair(other.result) ?: return@mapNotNull null
            val (prevW, prevB) = prevScore
            if (prevW > currW + 1e-6 || prevB > currB + 1e-6) return@mapNotNull null
            if ((prevW + prevB) >= (currW + currB) - 1e-6) return@mapNotNull null
            val dateCmp = compareSortableDates(other.date, record.date)
            if (dateCmp != null && dateCmp > 0) return@mapNotNull null
            Triple(other, prevW, prevB)
        }

        val bestPrev = candidates.maxWithOrNull(
            compareBy<Triple<SavedGameRecord, Double, Double>> { it.second + it.third }
                .thenBy { normalizeDateKey(it.first.date) ?: "" }
                .thenBy { maxOf(it.first.lastReviewedAtMs, it.first.savedAtMs) }
        ) ?: return ResolvedWinner.UNKNOWN

        val dw = currW - bestPrev.second
        val db = currB - bestPrev.third
        return when {
            dw > 0.01 && abs(db) < 0.01 && dw <= 1.01 -> ResolvedWinner.WHITE
            db > 0.01 && abs(dw) < 0.01 && db <= 1.01 -> ResolvedWinner.BLACK
            abs(dw - 0.5) < 0.01 && abs(db - 0.5) < 0.01 -> ResolvedWinner.DRAW
            else -> ResolvedWinner.UNKNOWN
        }
    }

    fun resolveOutcome(
        record: SavedGameRecord,
        allGames: List<SavedGameRecord>,
        username: String
    ): GameOutcome {
        when (record.manualOutcome) {
            MANUAL_USER_WON -> return GameOutcome.WON
            MANUAL_USER_LOST -> return GameOutcome.LOST
            MANUAL_DRAW -> return GameOutcome.STALEMATE
        }

        val userSide = detectUserSide(record.white, record.black, username)
        val winner = resolveWinner(record, allGames)
        return when (winner) {
            ResolvedWinner.DRAW -> GameOutcome.STALEMATE
            ResolvedWinner.WHITE -> when (userSide) {
                PieceColor.WHITE -> GameOutcome.WON
                PieceColor.BLACK -> GameOutcome.LOST
                null -> GameOutcome.UNKNOWN
            }
            ResolvedWinner.BLACK -> when (userSide) {
                PieceColor.BLACK -> GameOutcome.WON
                PieceColor.WHITE -> GameOutcome.LOST
                null -> GameOutcome.UNKNOWN
            }
            ResolvedWinner.UNKNOWN -> GameOutcome.UNKNOWN
        }
    }

    fun needsManualOutcomePrompt(
        record: SavedGameRecord,
        allGames: List<SavedGameRecord>
    ): Boolean {
        if (!record.manualOutcome.isNullOrBlank()) return false
        return resolveWinner(record, allGames) == ResolvedWinner.UNKNOWN
    }

    fun isStalemateRecord(record: SavedGameRecord): Boolean {
        if (record.boardOutcome == BOARD_STALEMATE) return true
        return record.rawPgn.contains("stalemate", ignoreCase = true)
    }

    private fun normalizeDateKey(raw: String): String? {
        val cleaned = raw.trim().replace('-', '.')
        if (!Regex("""^\d{4}\.\d{2}\.\d{2}$""").matches(cleaned)) return null
        return cleaned
    }

    private fun compareSortableDates(a: String, b: String): Int? {
        val na = normalizeDateKey(a) ?: return null
        val nb = normalizeDateKey(b) ?: return null
        return na.compareTo(nb)
    }
}
