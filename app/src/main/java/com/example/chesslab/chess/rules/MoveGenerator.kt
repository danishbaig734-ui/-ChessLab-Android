package com.example.chesslab.chess.rules

import com.example.chesslab.chess.model.CastlingRights
import com.example.chesslab.chess.model.CastlingSide
import com.example.chesslab.chess.model.Move
import com.example.chesslab.chess.model.Piece
import com.example.chesslab.chess.model.PieceColor
import com.example.chesslab.chess.model.PieceType
import com.example.chesslab.chess.model.Position
import com.example.chesslab.chess.model.Square

/**
 * Complete, strictly legal chess move generator.
 * Correctly handles pins, double checks, castling through/out of check,
 * en passant discovered horizontal check pins, and pawn promotion.
 */
object MoveGenerator {

    private val KNIGHT_DELTAS = arrayOf(
        1 to 2, 2 to 1, 2 to -1, 1 to -2,
        -1 to -2, -2 to -1, -2 to 1, -1 to 2
    )

    private val KING_DELTAS = arrayOf(
        -1 to -1, 0 to -1, 1 to -1,
        -1 to 0, 1 to 0,
        -1 to 1, 0 to 1, 1 to 1
    )

    private val BISHOP_DIRS = arrayOf(1 to 1, 1 to -1, -1 to 1, -1 to -1)
    private val ROOK_DIRS = arrayOf(1 to 0, -1 to 0, 0 to 1, 0 to -1)

    fun generateLegalMoves(position: Position): List<Move> {
        val side = position.sideToMove
        val pseudoLegal = generatePseudoLegalMoves(position, side)
        val legal = ArrayList<Move>(pseudoLegal.size)
        for (move in pseudoLegal) {
            val next = applyMoveUnchecked(position, move)
            val kingSq = next.findKing(side)
            if (kingSq != null && !isSquareAttacked(next, kingSq, side.opposite)) {
                legal.add(move)
            }
        }
        return legal
    }

    fun generateLegalMovesFrom(position: Position, from: Square): List<Move> {
        val piece = position.pieceAt(from) ?: return emptyList()
        if (piece.color != position.sideToMove) return emptyList()
        return generateLegalMoves(position).filter { it.from == from }
    }

    fun isInCheck(position: Position, color: PieceColor): Boolean {
        val kingSq = position.findKing(color) ?: return false
        return isSquareAttacked(position, kingSq, color.opposite)
    }

    fun isSquareAttacked(position: Position, target: Square, byColor: PieceColor): Boolean {
        val tf = target.file
        val tr = target.rank

        // Pawn attacks
        val pawnSourceRank = if (byColor == PieceColor.WHITE) tr - 1 else tr + 1
        if (pawnSourceRank in 0..7) {
            for (df in intArrayOf(-1, 1)) {
                val pf = tf + df
                if (pf in 0..7) {
                    val p = position.pieceAt(pf, pawnSourceRank)
                    if (p != null && p.color == byColor && p.type == PieceType.PAWN) return true
                }
            }
        }

        // Knight attacks
        for ((df, dr) in KNIGHT_DELTAS) {
            val f = tf + df
            val r = tr + dr
            if (f in 0..7 && r in 0..7) {
                val p = position.pieceAt(f, r)
                if (p != null && p.color == byColor && p.type == PieceType.KNIGHT) return true
            }
        }

        // King attacks
        for ((df, dr) in KING_DELTAS) {
            val f = tf + df
            val r = tr + dr
            if (f in 0..7 && r in 0..7) {
                val p = position.pieceAt(f, r)
                if (p != null && p.color == byColor && p.type == PieceType.KING) return true
            }
        }

        // Diagonal sliders (bishop / queen)
        for ((df, dr) in BISHOP_DIRS) {
            var f = tf + df
            var r = tr + dr
            while (f in 0..7 && r in 0..7) {
                val p = position.pieceAt(f, r)
                if (p != null) {
                    if (p.color == byColor && (p.type == PieceType.BISHOP || p.type == PieceType.QUEEN)) {
                        return true
                    }
                    break
                }
                f += df
                r += dr
            }
        }

        // Orthogonal sliders (rook / queen)
        for ((df, dr) in ROOK_DIRS) {
            var f = tf + df
            var r = tr + dr
            while (f in 0..7 && r in 0..7) {
                val p = position.pieceAt(f, r)
                if (p != null) {
                    if (p.color == byColor && (p.type == PieceType.ROOK || p.type == PieceType.QUEEN)) {
                        return true
                    }
                    break
                }
                f += df
                r += dr
            }
        }

        return false
    }

    internal fun applyMoveUnchecked(position: Position, move: Move): Position {
        val board = position.squares.toMutableList()
        val movingPiece = board[move.from.index]
            ?: throw IllegalStateException("No piece on source square ${move.from.algebraic}")

        val capturedPiece = if (move.isEnPassant) {
            val capturedRank = if (movingPiece.color == PieceColor.WHITE) move.to.rank - 1 else move.to.rank + 1
            val capturedIdx = (capturedRank shl 3) or move.to.file
            val cap = board[capturedIdx]
            board[capturedIdx] = null
            cap
        } else {
            board[move.to.index]
        }

        board[move.from.index] = null
        board[move.to.index] = if (move.promotion != null) {
            Piece(move.promotion, movingPiece.color)
        } else {
            movingPiece
        }

        // Handle castling rook move
        if (move.castling != null) {
            when (movingPiece.color) {
                PieceColor.WHITE -> when (move.castling) {
                    CastlingSide.KING_SIDE -> {
                        board[Square.F1.index] = board[Square.H1.index]
                        board[Square.H1.index] = null
                    }
                    CastlingSide.QUEEN_SIDE -> {
                        board[Square.D1.index] = board[Square.A1.index]
                        board[Square.A1.index] = null
                    }
                }
                PieceColor.BLACK -> when (move.castling) {
                    CastlingSide.KING_SIDE -> {
                        board[Square.F8.index] = board[Square.H8.index]
                        board[Square.H8.index] = null
                    }
                    CastlingSide.QUEEN_SIDE -> {
                        board[Square.D8.index] = board[Square.A8.index]
                        board[Square.A8.index] = null
                    }
                }
            }
        }

        // Update castling rights
        var wk = position.castling.whiteKingSide
        var wq = position.castling.whiteQueenSide
        var bk = position.castling.blackKingSide
        var bq = position.castling.blackQueenSide

        if (move.from == Square.E1 || move.to == Square.E1) {
            wk = false; wq = false
        }
        if (move.from == Square.E8 || move.to == Square.E8) {
            bk = false; bq = false
        }
        if (move.from == Square.H1 || move.to == Square.H1) wk = false
        if (move.from == Square.A1 || move.to == Square.A1) wq = false
        if (move.from == Square.H8 || move.to == Square.H8) bk = false
        if (move.from == Square.A8 || move.to == Square.A8) bq = false

        // Update en passant target square on double pawn push
        val newEnPassant = if (
            movingPiece.type == PieceType.PAWN &&
            kotlin.math.abs(move.to.rank - move.from.rank) == 2
        ) {
            Square.of(move.from.file, (move.from.rank + move.to.rank) / 2)
        } else {
            null
        }

        val newHalfMoveClock = if (movingPiece.type == PieceType.PAWN || capturedPiece != null) {
            0
        } else {
            position.halfMoveClock + 1
        }

        val newFullMoveNumber = if (position.sideToMove == PieceColor.BLACK) {
            position.fullMoveNumber + 1
        } else {
            position.fullMoveNumber
        }

        return Position(
            squares = board,
            sideToMove = position.sideToMove.opposite,
            castling = CastlingRights(wk, wq, bk, bq),
            enPassantSquare = newEnPassant,
            halfMoveClock = newHalfMoveClock,
            fullMoveNumber = newFullMoveNumber
        )
    }

    private fun generatePseudoLegalMoves(position: Position, side: PieceColor): List<Move> {
        val moves = ArrayList<Move>(48)
        for (i in 0 until 64) {
            val piece = position.squares[i] ?: continue
            if (piece.color != side) continue
            val from = Square(i)
            when (piece.type) {
                PieceType.PAWN -> addPawnMoves(position, from, side, moves)
                PieceType.KNIGHT -> addJumpMoves(position, from, side, KNIGHT_DELTAS, moves)
                PieceType.BISHOP -> addSlidingMoves(position, from, side, BISHOP_DIRS, moves)
                PieceType.ROOK -> addSlidingMoves(position, from, side, ROOK_DIRS, moves)
                PieceType.QUEEN -> {
                    addSlidingMoves(position, from, side, BISHOP_DIRS, moves)
                    addSlidingMoves(position, from, side, ROOK_DIRS, moves)
                }
                PieceType.KING -> {
                    addJumpMoves(position, from, side, KING_DELTAS, moves)
                    addCastlingMoves(position, from, side, moves)
                }
            }
        }
        return moves
    }

    private fun addPawnMoves(
        position: Position,
        from: Square,
        side: PieceColor,
        out: MutableList<Move>
    ) {
        val dir = if (side == PieceColor.WHITE) 1 else -1
        val startRank = if (side == PieceColor.WHITE) 1 else 6
        val promoRank = if (side == PieceColor.WHITE) 7 else 0
        val oneRank = from.rank + dir
        if (oneRank !in 0..7) return

        // Single push
        val oneForward = Square.of(from.file, oneRank)
        if (position.pieceAt(oneForward) == null) {
            if (oneRank == promoRank) {
                for (promo in PieceType.promotionChoices) {
                    out.add(Move(from, oneForward, promotion = promo))
                }
            } else {
                out.add(Move(from, oneForward))
                // Double push from starting rank
                if (from.rank == startRank) {
                    val twoForward = Square.of(from.file, from.rank + 2 * dir)
                    if (position.pieceAt(twoForward) == null) {
                        out.add(Move(from, twoForward))
                    }
                }
            }
        }

        // Captures (including en passant)
        val ep = position.enPassantSquare
        for (df in intArrayOf(-1, 1)) {
            val f = from.file + df
            if (f !in 0..7) continue
            val target = Square.of(f, oneRank)
            val victim = position.pieceAt(target)
            if (victim != null && victim.color != side) {
                if (oneRank == promoRank) {
                    for (promo in PieceType.promotionChoices) {
                        out.add(Move(from, target, promotion = promo, isCapture = true))
                    }
                } else {
                    out.add(Move(from, target, isCapture = true))
                }
            } else if (ep != null && target == ep) {
                val epPawnSq = Square.of(f, from.rank)
                val epPawn = position.pieceAt(epPawnSq)
                if (epPawn != null && epPawn.color != side && epPawn.type == PieceType.PAWN) {
                    out.add(Move(from, target, isEnPassant = true, isCapture = true))
                }
            }
        }
    }

    private fun addJumpMoves(
        position: Position,
        from: Square,
        side: PieceColor,
        deltas: Array<Pair<Int, Int>>,
        out: MutableList<Move>
    ) {
        for ((df, dr) in deltas) {
            val f = from.file + df
            val r = from.rank + dr
            if (f !in 0..7 || r !in 0..7) continue
            val target = Square.of(f, r)
            val occupant = position.pieceAt(target)
            if (occupant == null) {
                out.add(Move(from, target))
            } else if (occupant.color != side) {
                out.add(Move(from, target, isCapture = true))
            }
        }
    }

    private fun addSlidingMoves(
        position: Position,
        from: Square,
        side: PieceColor,
        dirs: Array<Pair<Int, Int>>,
        out: MutableList<Move>
    ) {
        for ((df, dr) in dirs) {
            var f = from.file + df
            var r = from.rank + dr
            while (f in 0..7 && r in 0..7) {
                val target = Square.of(f, r)
                val occupant = position.pieceAt(target)
                if (occupant == null) {
                    out.add(Move(from, target))
                } else {
                    if (occupant.color != side) {
                        out.add(Move(from, target, isCapture = true))
                    }
                    break
                }
                f += df
                r += dr
            }
        }
    }

    private fun addCastlingMoves(
        position: Position,
        from: Square,
        side: PieceColor,
        out: MutableList<Move>
    ) {
        val enemy = side.opposite
        if (side == PieceColor.WHITE && from == Square.E1) {
            if (isSquareAttacked(position, Square.E1, enemy)) return
            if (position.castling.whiteKingSide) {
                val rook = position.pieceAt(Square.H1)
                if (rook?.color == side && rook.type == PieceType.ROOK &&
                    position.pieceAt(Square.F1) == null &&
                    position.pieceAt(Square.G1) == null &&
                    !isSquareAttacked(position, Square.F1, enemy) &&
                    !isSquareAttacked(position, Square.G1, enemy)
                ) {
                    out.add(Move(Square.E1, Square.G1, castling = CastlingSide.KING_SIDE))
                }
            }
            if (position.castling.whiteQueenSide) {
                val rook = position.pieceAt(Square.A1)
                if (rook?.color == side && rook.type == PieceType.ROOK &&
                    position.pieceAt(Square.B1) == null &&
                    position.pieceAt(Square.C1) == null &&
                    position.pieceAt(Square.D1) == null &&
                    !isSquareAttacked(position, Square.D1, enemy) &&
                    !isSquareAttacked(position, Square.C1, enemy)
                ) {
                    out.add(Move(Square.E1, Square.C1, castling = CastlingSide.QUEEN_SIDE))
                }
            }
        } else if (side == PieceColor.BLACK && from == Square.E8) {
            if (isSquareAttacked(position, Square.E8, enemy)) return
            if (position.castling.blackKingSide) {
                val rook = position.pieceAt(Square.H8)
                if (rook?.color == side && rook.type == PieceType.ROOK &&
                    position.pieceAt(Square.F8) == null &&
                    position.pieceAt(Square.G8) == null &&
                    !isSquareAttacked(position, Square.F8, enemy) &&
                    !isSquareAttacked(position, Square.G8, enemy)
                ) {
                    out.add(Move(Square.E8, Square.G8, castling = CastlingSide.KING_SIDE))
                }
            }
            if (position.castling.blackQueenSide) {
                val rook = position.pieceAt(Square.A8)
                if (rook?.color == side && rook.type == PieceType.ROOK &&
                    position.pieceAt(Square.B8) == null &&
                    position.pieceAt(Square.C8) == null &&
                    position.pieceAt(Square.D8) == null &&
                    !isSquareAttacked(position, Square.D8, enemy) &&
                    !isSquareAttacked(position, Square.C8, enemy)
                ) {
                    out.add(Move(Square.E8, Square.C8, castling = CastlingSide.QUEEN_SIDE))
                }
            }
        }
    }
}
