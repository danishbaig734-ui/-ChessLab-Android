package com.example.chesslab.chess.model

import com.example.chesslab.chess.rules.FenCodec

/**
 * Immutable representation of a chess position with cached king indices and repetition key.
 */
data class Position(
    val squares: List<Piece?>,
    val sideToMove: PieceColor,
    val castling: CastlingRights,
    val enPassantSquare: Square?,
    val halfMoveClock: Int,
    val fullMoveNumber: Int
) {
    private val whiteKingIdx: Int
    private val blackKingIdx: Int
    private var cachedRepetitionKey: String? = null

    init {
        require(squares.size == 64) { "Board must contain exactly 64 squares" }
        var wk = -1
        var bk = -1
        for (i in 0 until 64) {
            val piece = squares[i]
            if (piece != null && piece.type == PieceType.KING) {
                if (piece.color == PieceColor.WHITE) wk = i else bk = i
            }
        }
        whiteKingIdx = wk
        blackKingIdx = bk
    }

    fun pieceAt(square: Square): Piece? = squares[square.index]

    fun pieceAt(file: Int, rank: Int): Piece? = squares[(rank shl 3) or file]

    /** O(1) cached king square lookup. */
    fun findKing(color: PieceColor): Square? {
        val idx = if (color == PieceColor.WHITE) whiteKingIdx else blackKingIdx
        return if (idx >= 0) Square.ofIndex(idx) else null
    }

    internal fun findKingIndex(color: PieceColor): Int =
        if (color == PieceColor.WHITE) whiteKingIdx else blackKingIdx

    /**
     * Normalized position key (board + side + castling + en passant) used for threefold repetition.
     * Computed at most once per Position instance.
     */
    fun repetitionKey(): String {
        val existing = cachedRepetitionKey
        if (existing != null) return existing
        val computed = FenCodec.toRepetitionKey(this)
        cachedRepetitionKey = computed
        return computed
    }

    fun toFen(): String = FenCodec.encode(this)

    companion object {
        const val STARTING_FEN = "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1"

        val STARTING: Position by lazy {
            FenCodec.decode(STARTING_FEN).getOrThrow()
        }
    }
}
