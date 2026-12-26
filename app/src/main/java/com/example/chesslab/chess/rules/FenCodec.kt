package com.example.chesslab.chess.rules

import com.example.chesslab.chess.model.CastlingRights
import com.example.chesslab.chess.model.Piece
import com.example.chesslab.chess.model.PieceColor
import com.example.chesslab.chess.model.PieceType
import com.example.chesslab.chess.model.Position
import com.example.chesslab.chess.model.Square

object FenCodec {

    private val WHITESPACE_REGEX = Regex("\\s+")

    fun decode(fen: String): Result<Position> {
        val parts = fen.trim().split(WHITESPACE_REGEX)
        if (parts.size < 4) {
            return Result.failure(IllegalArgumentException("FEN must have at least 4 space-separated fields: '$fen'"))
        }

        val ranks = parts[0].split('/')
        if (ranks.size != 8) {
            return Result.failure(IllegalArgumentException("FEN board must have exactly 8 ranks: '${parts[0]}'"))
        }

        val board = arrayOfNulls<Piece>(64)
        var whiteKings = 0
        var blackKings = 0

        for (fenRankIdx in 0 until 8) {
            val rank = 7 - fenRankIdx
            val rankStr = ranks[fenRankIdx]
            var file = 0
            for (c in rankStr) {
                if (c.isDigit()) {
                    val empty = c - '0'
                    if (empty !in 1..8) {
                        return Result.failure(IllegalArgumentException("Invalid digit '$c' in FEN rank '$rankStr'"))
                    }
                    file += empty
                } else {
                    val piece = Piece.fromFenChar(c)
                        ?: return Result.failure(IllegalArgumentException("Invalid piece character '$c' in FEN rank '$rankStr'"))
                    if (file >= 8) {
                        return Result.failure(IllegalArgumentException("Too many squares in FEN rank '$rankStr'"))
                    }
                    if (piece.type == PieceType.KING) {
                        if (piece.color == PieceColor.WHITE) whiteKings++ else blackKings++
                    }
                    board[(rank shl 3) or file] = piece
                    file++
                }
            }
            if (file != 8) {
                return Result.failure(IllegalArgumentException("FEN rank '$rankStr' has $file squares instead of 8"))
            }
        }

        if (whiteKings != 1 || blackKings != 1) {
            return Result.failure(
                IllegalArgumentException("FEN must contain exactly one white king and one black king (found W:$whiteKings, B:$blackKings)")
            )
        }

        val sideToMove = when (parts[1]) {
            "w" -> PieceColor.WHITE
            "b" -> PieceColor.BLACK
            else -> return Result.failure(IllegalArgumentException("Invalid active color '${parts[1]}' in FEN"))
        }

        val castling = CastlingRights.fromFen(parts[2])
            ?: return Result.failure(IllegalArgumentException("Invalid castling rights '${parts[2]}' in FEN"))

        val enPassantSquare = if (parts[3] == "-") {
            null
        } else {
            val sq = Square.parse(parts[3])
                ?: return Result.failure(IllegalArgumentException("Invalid en passant square '${parts[3]}' in FEN"))
            if (sq.rank != 2 && sq.rank != 5) {
                return Result.failure(IllegalArgumentException("En passant square '${parts[3]}' must be on rank 3 or 6"))
            }
            sq
        }

        val halfMoveClock = if (parts.size >= 5) {
            parts[4].toIntOrNull()?.takeIf { it >= 0 }
                ?: return Result.failure(IllegalArgumentException("Invalid halfmove clock '${parts[4]}' in FEN"))
        } else {
            0
        }

        val fullMoveNumber = if (parts.size >= 6) {
            parts[5].toIntOrNull()?.takeIf { it >= 1 }
                ?: return Result.failure(IllegalArgumentException("Invalid fullmove number '${parts[5]}' in FEN"))
        } else {
            1
        }

        // Validate kings aren't on illegal opposite-side check state (side not to move in check)
        val pos = Position(
            squares = board.toList(),
            sideToMove = sideToMove,
            castling = castling,
            enPassantSquare = enPassantSquare,
            halfMoveClock = halfMoveClock,
            fullMoveNumber = fullMoveNumber
        )

        val inactiveKing = pos.findKing(sideToMove.opposite)
        if (inactiveKing != null && MoveGenerator.isSquareAttacked(pos, inactiveKing, sideToMove)) {
            return Result.failure(
                IllegalArgumentException("Illegal FEN: side not to move (${sideToMove.opposite.displayName}) is left in check")
            )
        }

        return Result.success(pos)
    }

    fun encode(position: Position): String = buildString {
        append(encodePlacement(position))
        append(' ')
        append(position.sideToMove.fenChar)
        append(' ')
        append(position.castling.toFen())
        append(' ')
        append(position.enPassantSquare?.algebraic ?: "-")
        append(' ')
        append(position.halfMoveClock)
        append(' ')
        append(position.fullMoveNumber)
    }

    fun toRepetitionKey(position: Position): String = buildString {
        append(encodePlacement(position))
        append(' ')
        append(position.sideToMove.fenChar)
        append(' ')
        append(position.castling.toFen())
        append(' ')
        append(position.enPassantSquare?.algebraic ?: "-")
    }

    /**
     * Normalized position key (piece placement, side to move, castling rights, en passant square)
     * excluding halfmove clock and fullmove number so transpositions share cached evaluations.
     */
    fun toNormalizedPositionKey(position: Position): String = toRepetitionKey(position)

    private fun encodePlacement(position: Position): String = buildString {
        for (rank in 7 downTo 0) {
            var emptyCount = 0
            for (file in 0 until 8) {
                val piece = position.pieceAt(file, rank)
                if (piece == null) {
                    emptyCount++
                } else {
                    if (emptyCount > 0) {
                        append(emptyCount)
                        emptyCount = 0
                    }
                    append(piece.fenChar)
                }
            }
            if (emptyCount > 0) append(emptyCount)
            if (rank > 0) append('/')
        }
    }
}
