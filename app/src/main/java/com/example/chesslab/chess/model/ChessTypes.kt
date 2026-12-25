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
        val promotionChoicesArray = arrayOf(QUEEN, ROOK, BISHOP, KNIGHT)
    }
}

data class Piece(
    val type: PieceType,
    val color: PieceColor
) {
    val fenChar: Char
        get() = if (color == PieceColor.WHITE) type.symbol.uppercaseChar() else type.symbol

    companion object {
        private val WHITE_PIECES = Array(6) { Piece(PieceType.entries[it], PieceColor.WHITE) }
        private val BLACK_PIECES = Array(6) { Piece(PieceType.entries[it], PieceColor.BLACK) }

        /** Flyweight lookup returning one of the 12 cached Piece singletons. */
        fun of(type: PieceType, color: PieceColor): Piece =
            if (color == PieceColor.WHITE) WHITE_PIECES[type.ordinal] else BLACK_PIECES[type.ordinal]

        fun fromFenChar(c: Char): Piece? {
            val type = PieceType.fromFenChar(c) ?: return null
            val color = if (c.isUpperCase()) PieceColor.WHITE else PieceColor.BLACK
            return of(type, color)
        }
    }
}

/**
 * 0-indexed square coordinate where file 0..7 = a..h and rank 0..7 = 1..8.
 * index = rank * 8 + file (0 = a1, 7 = h1, 56 = a8, 63 = h8).
 * Backed by precomputed flyweight arrays for algebraic names and boxed coordinates.
 */
@JvmInline
value class Square(val index: Int) {
    val file: Int get() = index and 7
    val rank: Int get() = index ushr 3

    val algebraic: String
        get() = ALGEBRAIC[index]

    val isLight: Boolean
        get() = (((index and 7) + (index ushr 3)) and 1) == 1

    companion object {
        val ALGEBRAIC: Array<String> = Array(64) { idx ->
            val f = 'a' + (idx and 7)
            val r = '1' + (idx ushr 3)
            charArrayOf(f, r).concatToString()
        }

        val ALL: Array<Square> = Array(64) { Square(it) }

        fun ofIndex(index: Int): Square = ALL[index]

        fun of(file: Int, rank: Int): Square {
            require(file in 0..7 && rank in 0..7) { "Invalid square ($file, $rank)" }
            return ALL[(rank shl 3) or file]
        }

        fun parse(text: String): Square? {
            if (text.length != 2) return null
            val file = text[0] - 'a'
            val rank = text[1] - '1'
            if (file !in 0..7 || rank !in 0..7) return null
            return ALL[(rank shl 3) or file]
        }

        val A1 = ALL[0]
        val B1 = ALL[1]
        val C1 = ALL[2]
        val D1 = ALL[3]
        val E1 = ALL[4]
        val F1 = ALL[5]
        val G1 = ALL[6]
        val H1 = ALL[7]

        val A8 = ALL[56]
        val B8 = ALL[57]
        val C8 = ALL[58]
        val D8 = ALL[59]
        val E8 = ALL[60]
        val F8 = ALL[61]
        val G8 = ALL[62]
        val H8 = ALL[63]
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

    val mask: Int
        get() = (if (whiteKingSide) 1 else 0) or
            (if (whiteQueenSide) 2 else 0) or
            (if (blackKingSide) 4 else 0) or
            (if (blackQueenSide) 8 else 0)

    fun toFen(): String = FEN_STRINGS[mask]

    companion object {
        private val CACHE: Array<CastlingRights> = Array(16) { m ->
            CastlingRights(
                whiteKingSide = (m and 1) != 0,
                whiteQueenSide = (m and 2) != 0,
                blackKingSide = (m and 4) != 0,
                blackQueenSide = (m and 8) != 0
            )
        }

        private val FEN_STRINGS: Array<String> = Array(16) { m ->
            if (m == 0) "-" else buildString(4) {
                if ((m and 1) != 0) append('K')
                if ((m and 2) != 0) append('Q')
                if ((m and 4) != 0) append('k')
                if ((m and 8) != 0) append('q')
            }
        }

        val NONE: CastlingRights = CACHE[0]

        /** Flyweight lookup returning one of the 16 cached CastlingRights instances. */
        fun of(wk: Boolean, wq: Boolean, bk: Boolean, bq: Boolean): CastlingRights {
            val m = (if (wk) 1 else 0) or (if (wq) 2 else 0) or (if (bk) 4 else 0) or (if (bq) 8 else 0)
            return CACHE[m]
        }

        fun fromFen(text: String): CastlingRights? {
            if (text == "-") return NONE
            if (text.isEmpty()) return null
            var m = 0
            for (i in text.indices) {
                when (text[i]) {
                    'K' -> m = m or 1
                    'Q' -> m = m or 2
                    'k' -> m = m or 4
                    'q' -> m = m or 8
                    else -> return null
                }
            }
            return CACHE[m]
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
        get() = buildString(5) {
            append(from.algebraic)
            append(to.algebraic)
            if (promotion != null) append(promotion.symbol)
        }
}

enum class DrawReason(val label: String) {
    SEVENTY_FIVE_MOVE_RULE("75-move rule"),
    FIFTY_MOVE_RULE("50-move rule"),
    THREEFOLD_REPETITION("Threefold repetition"),
    INSUFFICIENT_MATERIAL("Insufficient material"),
    AGREEMENT("Draw by agreement")
}

sealed interface GameStatus {
    data object Active : GameStatus
    data class Check(val sideInCheck: PieceColor) : GameStatus
    data class Checkmate(val winner: PieceColor) : GameStatus
    data object Stalemate : GameStatus
    data class Draw(val reason: DrawReason) : GameStatus
}
