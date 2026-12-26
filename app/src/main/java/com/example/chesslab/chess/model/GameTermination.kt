package com.example.chesslab.chess.model

enum class UserPerspective(val label: String) {
    SPECTATOR("Neutral"),
    WHITE("White"),
    BLACK("Black")
}

/**
 * Represents the verified ending of a chess position or game.
 * Never infers checkmate, timeout, or resignation from PGN result tags alone.
 */
sealed interface GameTermination {
    val resultText: String
    val reasonLabel: String

    data class Checkmate(val winner: PieceColor) : GameTermination {
        override val resultText: String = if (winner == PieceColor.WHITE) "1-0" else "0-1"
        override val reasonLabel: String = "Checkmate"
    }

    data object Stalemate : GameTermination {
        override val resultText: String = "1/2-1/2"
        override val reasonLabel: String = "Stalemate"
    }

    data class Draw(val reason: DrawReason) : GameTermination {
        override val resultText: String = "1/2-1/2"
        override val reasonLabel: String = reason.label
    }

    data class Timeout(val winner: PieceColor) : GameTermination {
        override val resultText: String = if (winner == PieceColor.WHITE) "1-0" else "0-1"
        override val reasonLabel: String = "Time out"
    }

    data class Resignation(val winner: PieceColor) : GameTermination {
        override val resultText: String = if (winner == PieceColor.WHITE) "1-0" else "0-1"
        override val reasonLabel: String = "Resignation"
    }

    data class Abandonment(val winner: PieceColor) : GameTermination {
        override val resultText: String = if (winner == PieceColor.WHITE) "1-0" else "0-1"
        override val reasonLabel: String = "Game abandoned"
    }

    /**
     * Used when a PGN records a result (e.g. "1-0", "0-1", "1/2-1/2") without a
     * board-verified ending or explicit termination metadata.
     */
    data class RecordedResult(val resultToken: String) : GameTermination {
        override val resultText: String = resultToken
        override val reasonLabel: String = "Termination reason not recorded"
    }
}

object TerminationResolver {

    /**
     * Resolves a truthful [GameTermination] from actual board state and (for the final mainline
     * position only) explicit PGN termination headers. Never invents checkmate/timeout/resignation.
     */
    fun resolve(
        status: GameStatus,
        headers: PgnHeaders,
        resultToken: String,
        isExploration: Boolean,
        isFinalMainlinePosition: Boolean
    ): GameTermination? {
        // 1. Always trust actual board-state endings first (works in both mainline & exploration!)
        when (status) {
            is GameStatus.Checkmate -> return GameTermination.Checkmate(status.winner)
            GameStatus.Stalemate -> return GameTermination.Stalemate
            is GameStatus.Draw -> return GameTermination.Draw(status.reason)
            GameStatus.Active, is GameStatus.Check -> Unit
        }

        // 2. Exploration branches never inherit imported PGN termination headers
        if (isExploration || !isFinalMainlinePosition) return null

        val normalizedResult = resultToken.trim()
        val winnerFromResult: PieceColor? = when (normalizedResult) {
            "1-0" -> PieceColor.WHITE
            "0-1" -> PieceColor.BLACK
            else -> null
        }

        // 3. Only inspect explicit PGN [Termination "..."] header when present
        val termText = headers.termination?.lowercase()?.trim()
        if (!termText.isNullOrBlank()) {
            when {
                normalizedResult == "1/2-1/2" && "agreement" in termText -> {
                    return GameTermination.Draw(DrawReason.AGREEMENT)
                }
                normalizedResult == "1/2-1/2" && "stalemate" in termText -> {
                    return GameTermination.RecordedResult(normalizedResult)
                }
                normalizedResult == "1/2-1/2" && "repetition" in termText -> {
                    return GameTermination.Draw(DrawReason.THREEFOLD_REPETITION)
                }
                normalizedResult == "1/2-1/2" && ("insufficient" in termText || "material" in termText) -> {
                    return GameTermination.Draw(DrawReason.INSUFFICIENT_MATERIAL)
                }
                normalizedResult == "1/2-1/2" && ("50" in termText || "fifty" in termText) -> {
                    return GameTermination.Draw(DrawReason.FIFTY_MOVE_RULE)
                }
                normalizedResult == "1/2-1/2" && ("75" in termText || "seventy" in termText) -> {
                    return GameTermination.Draw(DrawReason.SEVENTY_FIVE_MOVE_RULE)
                }
                winnerFromResult != null && ("time" in termText || "timeout" in termText || "forfeit on time" in termText) -> {
                    return GameTermination.Timeout(winnerFromResult)
                }
                winnerFromResult != null && "resign" in termText -> {
                    return GameTermination.Resignation(winnerFromResult)
                }
                winnerFromResult != null && "abandon" in termText -> {
                    return GameTermination.Abandonment(winnerFromResult)
                }
            }
        }

        // 4. Result recorded without verified termination reason -> never fabricate one!
        return if (normalizedResult.isNotBlank() && normalizedResult != "*") {
            GameTermination.RecordedResult(normalizedResult)
        } else {
            null
        }
    }
}
