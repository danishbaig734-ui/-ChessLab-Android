package com.example.chesslab.chess.model

import com.example.chesslab.chess.rules.FenCodec

/**
 * Immutable representation of a chess position.
 */
data class Position(
    val squares: List<Piece?>,
    val sideToMove: PieceColor,
    val castling: CastlingRights,
    val enPassantSquare: Square?,
    val halfMoveClock: Int,
    val fullMoveNumber: Int
) {
    init {
        require(squares.size == 64) { "Board must contain exactly 64 squares" }
    }

    fun pieceAt(square: Square): Piece? = squares[square.index]

    fun pieceAt(file: Int, rank: Int): Piece? = squares[(rank shl 3) or file]

    fun findKing(color: PieceColor): Square? {
        for (i in 0 until 64) {
            val piece = squares[i]
            if (piece != null && piece.color == color && piece.type == PieceType.KING) {
                return Square(i)
            }
        }
        return null
    }

    /**
     * Normalized position key (board + side + castling + en passant) used for threefold repetition.
     */
    fun repetitionKey(): String = FenCodec.toRepetitionKey(this)

    fun toFen(): String = FenCodec.encode(this)

    companion object {
        const val STARTING_FEN = "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1"

        val STARTING: Position by lazy {
            FenCodec.decode(STARTING_FEN).getOrThrow()
        }
    }
}
