package com.example.chesslab.chess.model

data class PgnHeaders(
    val tags: Map<String, String> = emptyMap()
) {
    val white: String get() = tags["White"]?.takeIf { it.isNotBlank() } ?: "White"
    val black: String get() = tags["Black"]?.takeIf { it.isNotBlank() } ?: "Black"
    val whiteElo: String? get() = tags["WhiteElo"]?.takeIf { it.isNotBlank() && it != "?" }
    val blackElo: String? get() = tags["BlackElo"]?.takeIf { it.isNotBlank() && it != "?" }
    val result: String get() = tags["Result"]?.takeIf { it.isNotBlank() } ?: "*"
    val date: String? get() = tags["Date"]?.takeIf { it.isNotBlank() && it != "????.??.??" }
    val site: String? get() = tags["Site"]?.takeIf { it.isNotBlank() && it != "?" }
    val event: String? get() = tags["Event"]?.takeIf { it.isNotBlank() && it != "?" }
    val timeControl: String? get() = tags["TimeControl"]?.takeIf { it.isNotBlank() && it != "-" && it != "?" }
    val opening: String? get() = tags["Opening"]?.takeIf { it.isNotBlank() }
        ?: tags["ECO"]?.takeIf { it.isNotBlank() }
    val fen: String? get() = tags["FEN"]?.takeIf { it.isNotBlank() }
    val setUp: String? get() = tags["SetUp"]?.takeIf { it.isNotBlank() }
    val termination: String? get() = tags["Termination"]?.takeIf { it.isNotBlank() }
}

/**
 * Represents a validated, applied half-move (ply) with its resulting position and SAN text.
 */
data class GameMove(
    val ply: Int,
    val fullMoveNumber: Int,
    val side: PieceColor,
    val move: Move,
    val san: String,
    val resultingPosition: Position,
    val statusAfter: GameStatus,
    val comment: String? = null,
    val nags: List<String> = emptyList(),
    val isExploration: Boolean = false
)

/**
 * A complete parsed chess game preserving its original metadata and validated mainline moves.
 */
data class ChessGame(
    val id: String,
    val headers: PgnHeaders,
    val initialPosition: Position,
    val initialFen: String,
    val moves: List<GameMove>,
    val resultToken: String,
    val rawPgn: String,
    val warnings: List<PgnWarning> = emptyList()
) {
    val isCustomStartPosition: Boolean
        get() = initialFen != Position.STARTING_FEN

    fun positionAtPly(ply: Int): Position {
        val clamped = ply.coerceIn(0, moves.size)
        return if (clamped == 0) initialPosition else moves[clamped - 1].resultingPosition
    }

    fun moveAtPly(ply: Int): GameMove? {
        return if (ply in 1..moves.size) moves[ply - 1] else null
    }

    companion object {
        fun empty(id: String = "empty"): ChessGame = ChessGame(
            id = id,
            headers = PgnHeaders(emptyMap()),
            initialPosition = Position.STARTING,
            initialFen = Position.STARTING_FEN,
            moves = emptyList(),
            resultToken = "*",
            rawPgn = ""
        )
    }
}

/**
 * Separate exploration branch created when a user plays an alternative legal move.
 * Never mutates the original imported [ChessGame].
 */
data class ExplorationBranch(
    val branchFromPly: Int,
    val basePosition: Position,
    val moves: List<GameMove>
) {
    val isActive: Boolean get() = moves.isNotEmpty()
    val endPly: Int get() = branchFromPly + moves.size

    fun positionAtOffset(offset: Int): Position {
        val clamped = offset.coerceIn(0, moves.size)
        return if (clamped == 0) basePosition else moves[clamped - 1].resultingPosition
    }
}

data class PgnWarning(
    val message: String,
    val ply: Int? = null
)

data class PgnError(
    val gameIndex: Int,
    val message: String,
    val token: String? = null,
    val moveNumber: Int? = null,
    val side: PieceColor? = null
)

sealed interface PgnImportResult {
    data class Success(
        val games: List<ChessGame>,
        val warnings: List<PgnWarning> = emptyList()
    ) : PgnImportResult

    data class Failure(
        val errors: List<PgnError>
    ) : PgnImportResult
}
