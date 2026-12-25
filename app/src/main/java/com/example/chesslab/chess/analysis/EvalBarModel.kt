package com.example.chesslab.chess.analysis

import androidx.compose.runtime.Immutable
import com.example.chesslab.chess.model.GameStatus
import com.example.chesslab.chess.model.PieceColor
import java.util.Locale
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.roundToInt

/**
 * Consistent White-POV evaluation state consumed by the animated evaluation bar.
 * Reads exclusively from cached engine results and deterministic game status.
 */
@Immutable
sealed interface EvalState {
    data object Unanalyzed : EvalState

    /** White-POV centipawns clamped to [-10000, 10000]. */
    data class Cp(val valueWhitePov: Int) : EvalState

    /** Forced mate in N moves from White's POV (White mates > 0, Black mates < 0). */
    data class Mate(val movesWhitePov: Int) : EvalState

    /** Terminal checkmate position with known winner. */
    data class Terminal(val winner: PieceColor) : EvalState

    /** Terminal stalemate or draw position. */
    data object Draw : EvalState
}

object EvalBarMapper {
    const val MIN_CP = -10_000
    const val MAX_CP = 10_000
    const val MIN_CP_FRACTION = 0.02f
    const val MAX_CP_FRACTION = 0.98f

    /**
     * Converts a side-to-move [EngineScore] to White POV when needed.
     */
    fun toWhitePov(score: EngineScore, sideToMove: PieceColor): EngineScore {
        if (sideToMove == PieceColor.WHITE) return score
        return when (score) {
            is EngineScore.Centipawns -> EngineScore.Centipawns(-score.cp)
            is EngineScore.MateIn -> EngineScore.MateIn(-score.moves)
        }
    }

    /**
     * Maps current board [status] and optional cached White-POV [cachedWhiteScore] into [EvalState].
     * Terminal states (checkmate, stalemate, draw) always take precedence over engine scores.
     */
    fun from(status: GameStatus, cachedWhiteScore: EngineScore?): EvalState {
        return when (status) {
            is GameStatus.Checkmate -> EvalState.Terminal(status.winner)
            GameStatus.Stalemate, is GameStatus.Draw -> EvalState.Draw
            GameStatus.Active, is GameStatus.Check -> when (cachedWhiteScore) {
                null -> EvalState.Unanalyzed
                is EngineScore.Centipawns -> EvalState.Cp(
                    cachedWhiteScore.cp.coerceIn(MIN_CP, MAX_CP)
                )
                is EngineScore.MateIn -> {
                    if (cachedWhiteScore.moves == 0) {
                        EvalState.Unanalyzed
                    } else {
                        EvalState.Mate(cachedWhiteScore.moves)
                    }
                }
            }
        }
    }

    /**
     * Converts [EvalState] into White's win probability / bar fill fraction in [0.0, 1.0].
     * Centipawn evaluations use `1 / (1 + exp(-0.00368208 * cpWhite))` clamped to [0.02, 0.98]
     * so the losing side always keeps a visible sliver at extreme non-mate scores.
     * Forced mate and terminal checkmate fill 1.0 for White or 0.0 for Black.
     */
    fun whiteWinProbability(state: EvalState): Float {
        return when (state) {
            EvalState.Unanalyzed -> 0.5f
            EvalState.Draw -> 0.5f
            is EvalState.Terminal -> if (state.winner == PieceColor.WHITE) 1.0f else 0.0f
            is EvalState.Mate -> when {
                state.movesWhitePov > 0 -> 1.0f
                state.movesWhitePov < 0 -> 0.0f
                else -> 0.5f
            }
            is EvalState.Cp -> {
                val clampedCp = state.valueWhitePov.coerceIn(MIN_CP, MAX_CP)
                val wp = 1.0 / (1.0 + exp(-MoveClassifier.WIN_PROB_MULTIPLIER * clampedCp))
                wp.toFloat().coerceIn(MIN_CP_FRACTION, MAX_CP_FRACTION)
            }
        }
    }

    /**
     * Formats [EvalState] for the compact White-POV label:
     * `+0.35`, `-1.2`, `M3`, `M-2`, `—`, `1-0`, `0-1`, `½-½`.
     */
    fun formatLabel(state: EvalState): String {
        return when (state) {
            EvalState.Unanalyzed -> "—"
            EvalState.Draw -> "½-½"
            is EvalState.Terminal -> if (state.winner == PieceColor.WHITE) "1-0" else "0-1"
            is EvalState.Mate -> if (state.movesWhitePov == 0) "#" else "M${state.movesWhitePov}"
            is EvalState.Cp -> {
                val cp = state.valueWhitePov.coerceIn(MIN_CP, MAX_CP)
                val absCp = abs(cp)
                when {
                    cp == 0 -> "0.0"
                    absCp < 100 -> String.format(Locale.US, "%+.2f", cp / 100.0)
                    absCp < 1000 -> String.format(Locale.US, "%+.1f", cp / 100.0)
                    else -> String.format(Locale.US, "%+d", (cp / 100.0).roundToInt())
                }
            }
        }
    }

    /**
     * Accessible description for screen readers.
     */
    fun contentDescription(state: EvalState): String {
        return when (state) {
            EvalState.Unanalyzed -> "Evaluation unavailable"
            EvalState.Draw -> "Evaluation draw, one half to one half"
            is EvalState.Terminal -> if (state.winner == PieceColor.WHITE) {
                "Checkmate, White wins"
            } else {
                "Checkmate, Black wins"
            }
            is EvalState.Mate -> if (state.movesWhitePov > 0) {
                "Mate in ${state.movesWhitePov} for White"
            } else {
                "Mate in ${abs(state.movesWhitePov)} for Black"
            }
            is EvalState.Cp -> "Evaluation ${formatLabel(state)}"
        }
    }
}
