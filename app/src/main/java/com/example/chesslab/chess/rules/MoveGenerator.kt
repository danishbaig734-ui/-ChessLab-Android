package com.example.chesslab.chess.rules

import com.example.chesslab.chess.model.CastlingRights
import com.example.chesslab.chess.model.CastlingSide
import com.example.chesslab.chess.model.Move
import com.example.chesslab.chess.model.Piece
import com.example.chesslab.chess.model.PieceColor
import com.example.chesslab.chess.model.PieceType
import com.example.chesslab.chess.model.Position
import com.example.chesslab.chess.model.Square
import kotlin.math.abs

/**
 * Complete, strictly legal chess move generator.
 * Uses primitive offset tables, flyweight coordinates/pieces, and a thread-local scratch board
 * to verify move legality in-place without allocating temporary Position or ArrayList objects.
 */
object MoveGenerator {

    private val KNIGHT_DF = intArrayOf(1, 2, 2, 1, -1, -2, -2, -1)
    private val KNIGHT_DR = intArrayOf(2, 1, -1, -2, -2, -1, 1, 2)

    private val KING_DF = intArrayOf(-1, 0, 1, -1, 1, -1, 0, 1)
    private val KING_DR = intArrayOf(-1, -1, -1, 0, 0, 1, 1, 1)

    private val BISHOP_DF = intArrayOf(1, 1, -1, -1)
    private val BISHOP_DR = intArrayOf(1, -1, 1, -1)

    private val ROOK_DF = intArrayOf(1, -1, 0, 0)
    private val ROOK_DR = intArrayOf(0, 0, 1, -1)

    // Reusable per-thread 64-square buffer for zero-allocation legality checks
    private val scratchBoard = ThreadLocal.withInitial { arrayOfNulls<Piece>(64) }

    fun generateLegalMoves(position: Position): List<Move> {
        val side = position.sideToMove
        val enemy = side.opposite
        val squares = position.squares
        val pseudoLegal = generatePseudoLegalMoves(position, side)
        val scratch = scratchBoard.get() ?: arrayOfNulls<Piece>(64)
        for (i in 0 until 64) {
            scratch[i] = squares[i]
        }
        val baseKingIdx = position.findKingIndex(side)
        val legal = ArrayList<Move>(pseudoLegal.size)

        for (i in 0 until pseudoLegal.size) {
            val move = pseudoLegal[i]
            val fromIdx = move.from.index
            val toIdx = move.to.index
            val movingPiece = scratch[fromIdx] ?: continue
            val displacedTarget = scratch[toIdx]
            var epCapturedIdx = -1
            var epCapturedPiece: Piece? = null
            var rookFromIdx = -1
            var rookToIdx = -1
            var rookPiece: Piece? = null

            // Apply move in-place on scratch board
            scratch[fromIdx] = null
            scratch[toIdx] = if (move.promotion != null) Piece.of(move.promotion, side) else movingPiece

            if (move.isEnPassant) {
                val capRank = if (side == PieceColor.WHITE) move.to.rank - 1 else move.to.rank + 1
                epCapturedIdx = (capRank shl 3) or move.to.file
                epCapturedPiece = scratch[epCapturedIdx]
                scratch[epCapturedIdx] = null
            }

            if (move.castling != null) {
                if (side == PieceColor.WHITE) {
                    if (move.castling == CastlingSide.KING_SIDE) {
                        rookFromIdx = 7; rookToIdx = 5
                    } else {
                        rookFromIdx = 0; rookToIdx = 3
                    }
                } else {
                    if (move.castling == CastlingSide.KING_SIDE) {
                        rookFromIdx = 63; rookToIdx = 61
                    } else {
                        rookFromIdx = 56; rookToIdx = 59
                    }
                }
                rookPiece = scratch[rookFromIdx]
                scratch[rookToIdx] = rookPiece
                scratch[rookFromIdx] = null
            }

            val kingIdx = if (movingPiece.type == PieceType.KING) toIdx else baseKingIdx
            val isLegal = kingIdx >= 0 && !isSquareAttackedOnBoard(scratch, kingIdx and 7, kingIdx ushr 3, enemy)

            // Restore scratch board
            if (rookFromIdx >= 0) {
                scratch[rookFromIdx] = rookPiece
                scratch[rookToIdx] = null
            }
            if (epCapturedIdx >= 0) {
                scratch[epCapturedIdx] = epCapturedPiece
            }
            scratch[fromIdx] = movingPiece
            scratch[toIdx] = displacedTarget

            if (isLegal) {
                legal.add(move)
            }
        }
        return legal
    }

    fun generateLegalMovesFrom(position: Position, from: Square): List<Move> {
        val piece = position.pieceAt(from) ?: return emptyList()
        if (piece.color != position.sideToMove) return emptyList()
        val all = ChessRules.legalMoves(position)
        val filtered = ArrayList<Move>(8)
        for (i in 0 until all.size) {
            val m = all[i]
            if (m.from == from) filtered.add(m)
        }
        return filtered
    }

    fun isInCheck(position: Position, color: PieceColor): Boolean {
        val kingIdx = position.findKingIndex(color)
        if (kingIdx < 0) return false
        return isSquareAttackedInList(position.squares, kingIdx and 7, kingIdx ushr 3, color.opposite)
    }

    fun isSquareAttacked(position: Position, target: Square, byColor: PieceColor): Boolean {
        return isSquareAttackedInList(position.squares, target.file, target.rank, byColor)
    }

    private fun isSquareAttackedOnBoard(
        board: Array<Piece?>,
        tf: Int,
        tr: Int,
        byColor: PieceColor
    ): Boolean {
        // Pawn attacks (no array allocation)
        val pawnSourceRank = if (byColor == PieceColor.WHITE) tr - 1 else tr + 1
        if (pawnSourceRank in 0..7) {
            val rowOffset = pawnSourceRank shl 3
            val leftFile = tf - 1
            if (leftFile >= 0) {
                val p = board[rowOffset or leftFile]
                if (p != null && p.color == byColor && p.type == PieceType.PAWN) return true
            }
            val rightFile = tf + 1
            if (rightFile <= 7) {
                val p = board[rowOffset or rightFile]
                if (p != null && p.color == byColor && p.type == PieceType.PAWN) return true
            }
        }

        // Knight attacks
        for (i in 0 until 8) {
            val f = tf + KNIGHT_DF[i]
            val r = tr + KNIGHT_DR[i]
            if (f in 0..7 && r in 0..7) {
                val p = board[(r shl 3) or f]
                if (p != null && p.color == byColor && p.type == PieceType.KNIGHT) return true
            }
        }

        // King attacks
        for (i in 0 until 8) {
            val f = tf + KING_DF[i]
            val r = tr + KING_DR[i]
            if (f in 0..7 && r in 0..7) {
                val p = board[(r shl 3) or f]
                if (p != null && p.color == byColor && p.type == PieceType.KING) return true
            }
        }

        // Diagonal sliders (bishop / queen)
        for (d in 0 until 4) {
            val df = BISHOP_DF[d]
            val dr = BISHOP_DR[d]
            var f = tf + df
            var r = tr + dr
            while (f in 0..7 && r in 0..7) {
                val p = board[(r shl 3) or f]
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
        for (d in 0 until 4) {
            val df = ROOK_DF[d]
            val dr = ROOK_DR[d]
            var f = tf + df
            var r = tr + dr
            while (f in 0..7 && r in 0..7) {
                val p = board[(r shl 3) or f]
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

    private fun isSquareAttackedInList(
        board: List<Piece?>,
        tf: Int,
        tr: Int,
        byColor: PieceColor
    ): Boolean {
        // Pawn attacks (no array allocation)
        val pawnSourceRank = if (byColor == PieceColor.WHITE) tr - 1 else tr + 1
        if (pawnSourceRank in 0..7) {
            val rowOffset = pawnSourceRank shl 3
            val leftFile = tf - 1
            if (leftFile >= 0) {
                val p = board[rowOffset or leftFile]
                if (p != null && p.color == byColor && p.type == PieceType.PAWN) return true
            }
            val rightFile = tf + 1
            if (rightFile <= 7) {
                val p = board[rowOffset or rightFile]
                if (p != null && p.color == byColor && p.type == PieceType.PAWN) return true
            }
        }

        // Knight attacks
        for (i in 0 until 8) {
            val f = tf + KNIGHT_DF[i]
            val r = tr + KNIGHT_DR[i]
            if (f in 0..7 && r in 0..7) {
                val p = board[(r shl 3) or f]
                if (p != null && p.color == byColor && p.type == PieceType.KNIGHT) return true
            }
        }

        // King attacks
        for (i in 0 until 8) {
            val f = tf + KING_DF[i]
            val r = tr + KING_DR[i]
            if (f in 0..7 && r in 0..7) {
                val p = board[(r shl 3) or f]
                if (p != null && p.color == byColor && p.type == PieceType.KING) return true
            }
        }

        // Diagonal sliders (bishop / queen)
        for (d in 0 until 4) {
            val df = BISHOP_DF[d]
            val dr = BISHOP_DR[d]
            var f = tf + df
            var r = tr + dr
            while (f in 0..7 && r in 0..7) {
                val p = board[(r shl 3) or f]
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
        for (d in 0 until 4) {
            val df = ROOK_DF[d]
            val dr = ROOK_DR[d]
            var f = tf + df
            var r = tr + dr
            while (f in 0..7 && r in 0..7) {
                val p = board[(r shl 3) or f]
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
        val board = ArrayList<Piece?>(position.squares)
        val fromIdx = move.from.index
        val toIdx = move.to.index
        val movingPiece = board[fromIdx]
            ?: throw IllegalStateException("No piece on source square ${move.from.algebraic}")

        val capturedPiece = if (move.isEnPassant) {
            val capturedRank = if (movingPiece.color == PieceColor.WHITE) move.to.rank - 1 else move.to.rank + 1
            val capturedIdx = (capturedRank shl 3) or move.to.file
            val cap = board[capturedIdx]
            board[capturedIdx] = null
            cap
        } else {
            board[toIdx]
        }

        board[fromIdx] = null
        board[toIdx] = if (move.promotion != null) {
            Piece.of(move.promotion, movingPiece.color)
        } else {
            movingPiece
        }

        // Handle castling rook move
        if (move.castling != null) {
            if (movingPiece.color == PieceColor.WHITE) {
                if (move.castling == CastlingSide.KING_SIDE) {
                    board[5] = board[7]
                    board[7] = null
                } else {
                    board[3] = board[0]
                    board[0] = null
                }
            } else {
                if (move.castling == CastlingSide.KING_SIDE) {
                    board[61] = board[63]
                    board[63] = null
                } else {
                    board[59] = board[56]
                    board[56] = null
                }
            }
        }

        // Update castling rights using flyweight cache
        var wk = position.castling.whiteKingSide
        var wq = position.castling.whiteQueenSide
        var bk = position.castling.blackKingSide
        var bq = position.castling.blackQueenSide

        if (fromIdx == 4 || toIdx == 4) { wk = false; wq = false }
        if (fromIdx == 60 || toIdx == 60) { bk = false; bq = false }
        if (fromIdx == 7 || toIdx == 7) wk = false
        if (fromIdx == 0 || toIdx == 0) wq = false
        if (fromIdx == 63 || toIdx == 63) bk = false
        if (fromIdx == 56 || toIdx == 56) bq = false

        val newEnPassant = if (
            movingPiece.type == PieceType.PAWN &&
            abs(move.to.rank - move.from.rank) == 2
        ) {
            Square.of(move.from.file, (move.from.rank + move.to.rank) ushr 1)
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
            castling = CastlingRights.of(wk, wq, bk, bq),
            enPassantSquare = newEnPassant,
            halfMoveClock = newHalfMoveClock,
            fullMoveNumber = newFullMoveNumber
        )
    }

    private fun generatePseudoLegalMoves(position: Position, side: PieceColor): ArrayList<Move> {
        val squares = position.squares
        val moves = ArrayList<Move>(48)
        for (i in 0 until 64) {
            val piece = squares[i] ?: continue
            if (piece.color != side) continue
            val from = Square.ofIndex(i)
            when (piece.type) {
                PieceType.PAWN -> addPawnMoves(position, squares, from, side, moves)
                PieceType.KNIGHT -> addJumpMoves(squares, from, side, KNIGHT_DF, KNIGHT_DR, moves)
                PieceType.BISHOP -> addSlidingMoves(squares, from, side, BISHOP_DF, BISHOP_DR, moves)
                PieceType.ROOK -> addSlidingMoves(squares, from, side, ROOK_DF, ROOK_DR, moves)
                PieceType.QUEEN -> {
                    addSlidingMoves(squares, from, side, BISHOP_DF, BISHOP_DR, moves)
                    addSlidingMoves(squares, from, side, ROOK_DF, ROOK_DR, moves)
                }
                PieceType.KING -> {
                    addJumpMoves(squares, from, side, KING_DF, KING_DR, moves)
                    addCastlingMoves(position, squares, from, side, moves)
                }
            }
        }
        return moves
    }

    private fun addPawnMoves(
        position: Position,
        squares: List<Piece?>,
        from: Square,
        side: PieceColor,
        out: ArrayList<Move>
    ) {
        val dir = if (side == PieceColor.WHITE) 1 else -1
        val startRank = if (side == PieceColor.WHITE) 1 else 6
        val promoRank = if (side == PieceColor.WHITE) 7 else 0
        val fromFile = from.file
        val fromRank = from.rank
        val oneRank = fromRank + dir
        if (oneRank !in 0..7) return

        val oneRankOffset = oneRank shl 3
        val oneForwardIdx = oneRankOffset or fromFile
        if (squares[oneForwardIdx] == null) {
            val oneForward = Square.ofIndex(oneForwardIdx)
            if (oneRank == promoRank) {
                val promos = PieceType.promotionChoicesArray
                for (k in 0 until promos.size) {
                    out.add(Move(from, oneForward, promotion = promos[k]))
                }
            } else {
                out.add(Move(from, oneForward))
                if (fromRank == startRank) {
                    val twoForwardIdx = ((fromRank + 2 * dir) shl 3) or fromFile
                    if (squares[twoForwardIdx] == null) {
                        out.add(Move(from, Square.ofIndex(twoForwardIdx)))
                    }
                }
            }
        }

        // Captures (including en passant) without allocating an intArrayOf(-1, 1)
        val ep = position.enPassantSquare
        addPawnCapture(squares, from, fromFile - 1, fromRank, oneRank, oneRankOffset, promoRank, side, ep, out)
        addPawnCapture(squares, from, fromFile + 1, fromRank, oneRank, oneRankOffset, promoRank, side, ep, out)
    }

    private fun addPawnCapture(
        squares: List<Piece?>,
        from: Square,
        targetFile: Int,
        fromRank: Int,
        oneRank: Int,
        oneRankOffset: Int,
        promoRank: Int,
        side: PieceColor,
        ep: Square?,
        out: ArrayList<Move>
    ) {
        if (targetFile !in 0..7) return
        val targetIdx = oneRankOffset or targetFile
        val target = Square.ofIndex(targetIdx)
        val victim = squares[targetIdx]
        if (victim != null && victim.color != side) {
            if (oneRank == promoRank) {
                val promos = PieceType.promotionChoicesArray
                for (k in 0 until promos.size) {
                    out.add(Move(from, target, promotion = promos[k], isCapture = true))
                }
            } else {
                out.add(Move(from, target, isCapture = true))
            }
        } else if (ep != null && target == ep) {
            val epPawn = squares[(fromRank shl 3) or targetFile]
            if (epPawn != null && epPawn.color != side && epPawn.type == PieceType.PAWN) {
                out.add(Move(from, target, isEnPassant = true, isCapture = true))
            }
        }
    }

    private fun addJumpMoves(
        squares: List<Piece?>,
        from: Square,
        side: PieceColor,
        dfs: IntArray,
        drs: IntArray,
        out: ArrayList<Move>
    ) {
        val fromFile = from.file
        val fromRank = from.rank
        for (i in 0 until dfs.size) {
            val f = fromFile + dfs[i]
            val r = fromRank + drs[i]
            if (f !in 0..7 || r !in 0..7) continue
            val idx = (r shl 3) or f
            val occupant = squares[idx]
            if (occupant == null) {
                out.add(Move(from, Square.ofIndex(idx)))
            } else if (occupant.color != side) {
                out.add(Move(from, Square.ofIndex(idx), isCapture = true))
            }
        }
    }

    private fun addSlidingMoves(
        squares: List<Piece?>,
        from: Square,
        side: PieceColor,
        dfs: IntArray,
        drs: IntArray,
        out: ArrayList<Move>
    ) {
        val fromFile = from.file
        val fromRank = from.rank
        for (d in 0 until dfs.size) {
            val df = dfs[d]
            val dr = drs[d]
            var f = fromFile + df
            var r = fromRank + dr
            while (f in 0..7 && r in 0..7) {
                val idx = (r shl 3) or f
                val occupant = squares[idx]
                if (occupant == null) {
                    out.add(Move(from, Square.ofIndex(idx)))
                } else {
                    if (occupant.color != side) {
                        out.add(Move(from, Square.ofIndex(idx), isCapture = true))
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
        squares: List<Piece?>,
        from: Square,
        side: PieceColor,
        out: ArrayList<Move>
    ) {
        val enemy = side.opposite
        val castling = position.castling
        if (side == PieceColor.WHITE && from == Square.E1) {
            if (!castling.whiteKingSide && !castling.whiteQueenSide) return
            if (isSquareAttackedInList(squares, 4, 0, enemy)) return
            if (castling.whiteKingSide) {
                val rook = squares[7]
                if (rook?.color == side && rook.type == PieceType.ROOK &&
                    squares[5] == null && squares[6] == null &&
                    !isSquareAttackedInList(squares, 5, 0, enemy) &&
                    !isSquareAttackedInList(squares, 6, 0, enemy)
                ) {
                    out.add(Move(Square.E1, Square.G1, castling = CastlingSide.KING_SIDE))
                }
            }
            if (castling.whiteQueenSide) {
                val rook = squares[0]
                if (rook?.color == side && rook.type == PieceType.ROOK &&
                    squares[1] == null && squares[2] == null && squares[3] == null &&
                    !isSquareAttackedInList(squares, 3, 0, enemy) &&
                    !isSquareAttackedInList(squares, 2, 0, enemy)
                ) {
                    out.add(Move(Square.E1, Square.C1, castling = CastlingSide.QUEEN_SIDE))
                }
            }
        } else if (side == PieceColor.BLACK && from == Square.E8) {
            if (!castling.blackKingSide && !castling.blackQueenSide) return
            if (isSquareAttackedInList(squares, 4, 7, enemy)) return
            if (castling.blackKingSide) {
                val rook = squares[63]
                if (rook?.color == side && rook.type == PieceType.ROOK &&
                    squares[61] == null && squares[62] == null &&
                    !isSquareAttackedInList(squares, 5, 7, enemy) &&
                    !isSquareAttackedInList(squares, 6, 7, enemy)
                ) {
                    out.add(Move(Square.E8, Square.G8, castling = CastlingSide.KING_SIDE))
                }
            }
            if (castling.blackQueenSide) {
                val rook = squares[56]
                if (rook?.color == side && rook.type == PieceType.ROOK &&
                    squares[57] == null && squares[58] == null && squares[59] == null &&
                    !isSquareAttackedInList(squares, 3, 7, enemy) &&
                    !isSquareAttackedInList(squares, 2, 7, enemy)
                ) {
                    out.add(Move(Square.E8, Square.C8, castling = CastlingSide.QUEEN_SIDE))
                }
            }
        }
    }
}
