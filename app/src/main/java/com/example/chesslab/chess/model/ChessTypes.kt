package com.example.chesslab.chess.model

enum class PieceColor {
    WHITE,
    BLACK;

    val opposite: PieceColor
        get() = if (this == WHITE) BLACK else WHITE

    val fenChar: Char
        get() = if (this == WHITE) 'w' else 'b'

    val displayName: String
        get() = if (this == WHITE) "White" else "Black"
}

enum class PieceType(val symbol: Char, val sanChar: String, val displayName: String, val materialValue: Int) {
    PAWN('p', "", "Pawn", 1),
    KNIGHT('n', "N", "Knight", 3),
    BISHOP('b', "B", "Bishop", 3),
    ROOK('r', "R", "Rook", 5),
    QUEEN('q', "Q", "Queen", 9),
    KING('k', "K", "King", 0);

    companion object {
        fun fromFenChar(c: Char): PieceType? = when (c.lowercaseChar()) {
            'p' -> PAWN
            'n' -> KNIGHT
            'b' -> BISHOP
            'r' -> ROOK
            'q' -> QUEEN
            'k' -> KING
            else -> null
        }

        fun fromSanChar(c: Char): PieceType? = when (c) {
            'N' -> KNIGHT
            'B' -> BISHOP
            'R' -> ROOK
            'Q' -> QUEEN
            'K' -> KING
            else -> null
        }

        val promotionChoices = listOf(QUEEN, ROOK, BISHOP, KNIGHT)
    }
}

data class Piece(
    val type: PieceType,
    val color: PieceColor
) {
    val fenChar: Char
        get() = if (color == PieceColor.WHITE) type.symbol.uppercaseChar() else type.symbol

    companion object {
        fun fromFenChar(c: Char): Piece? {
            val type = PieceType.fromFenChar(c) ?: return null
            val color = if (c.isUpperCase()) PieceColor.WHITE else PieceColor.BLACK
            return Piece(type, color)
        }
    }
}

/**
 * 0-indexed square coordinate where file 0..7 = a..h and rank 0..7 = 1..8.
 * index = rank * 8 + file (0 = a1, 7 = h1, 56 = a8, 63 = h8).
 */
@JvmInline
value class Square(val index: Int) {
    val file: Int get() = index and 7
    val rank: Int get() = index ushr 3

    val algebraic: String
        get() = "${('a' + file)}${('1' + rank)}"

    val isLight: Boolean
        get() = ((file + rank) and 1) == 1

    companion object {
        fun of(file: Int, rank: Int): Square {
            require(file in 0..7 && rank in 0..7) { "Invalid square ($file, $rank)" }
            return Square((rank shl 3) or file)
        }

        fun parse(text: String): Square? {
            if (text.length != 2) return null
            val file = text[0] - 'a'
            val rank = text[1] - '1'
            if (file !in 0..7 || rank !in 0..7) return null
            return of(file, rank)
        }

        val A1 = of(0, 0)
        val B1 = of(1, 0)
        val C1 = of(2, 0)
        val D1 = of(3, 0)
        val E1 = of(4, 0)
        val F1 = of(5, 0)
        val G1 = of(6, 0)
        val H1 = of(7, 0)

        val A8 = of(0, 7)
        val B8 = of(1, 7)
        val C8 = of(2, 7)
        val D8 = of(3, 7)
        val E8 = of(4, 7)
        val F8 = of(5, 7)
        val G8 = of(6, 7)
        val H8 = of(7, 7)
    }
}

data class CastlingRights(
    val whiteKingSide: Boolean = true,
    val whiteQueenSide: Boolean = true,
    val blackKingSide: Boolean = true,
    val blackQueenSide: Boolean = true
) {
    val isEmpty: Boolean
        get() = !whiteKingSide && !whiteQueenSide && !blackKingSide && !blackQueenSide

    fun toFen(): String {
        if (isEmpty) return "-"
        return buildString {
            if (whiteKingSide) append('K')
            if (whiteQueenSide) append('Q')
            if (blackKingSide) append('k')
            if (blackQueenSide) append('q')
        }
    }

    companion object {
        val NONE = CastlingRights(false, false, false, false)

        fun fromFen(text: String): CastlingRights? {
            if (text == "-") return NONE
            if (text.isEmpty()) return null
            var wk = false
            var wq = false
            var bk = false
            var bq = false
            for (c in text) {
                when (c) {
                    'K' -> wk = true
                    'Q' -> wq = true
                    'k' -> bk = true
                    'q' -> bq = true
                    else -> return null
                }
            }
            return CastlingRights(wk, wq, bk, bq)
        }
    }
}

enum class CastlingSide {
    KING_SIDE,
    QUEEN_SIDE
}

data class Move(
    val from: Square,
    val to: Square,
    val promotion: PieceType? = null,
    val isEnPassant: Boolean = false,
    val castling: CastlingSide? = null,
    val isCapture: Boolean = false
) {
    val uci: String
        get() = buildString {
            append(from.algebraic)
            append(to.algebraic)
            if (promotion != null) append(promotion.symbol)
        }
}

enum class DrawReason(val label: String) {
    FIFTY_MOVE_RULE("50-move rule"),
    THREEFOLD_REPETITION("Threefold repetition"),
    INSUFFICIENT_MATERIAL("Insufficient material")
}

sealed interface GameStatus {
    data object Active : GameStatus
    data class Check(val sideInCheck: PieceColor) : GameStatus
    data class Checkmate(val winner: PieceColor) : GameStatus
    data object Stalemate : GameStatus
    data class Draw(val reason: DrawReason) : GameStatus
}
