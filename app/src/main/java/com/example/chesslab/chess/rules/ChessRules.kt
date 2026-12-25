package com.example.chesslab.chess.rules

import com.example.chesslab.chess.model.CastlingSide
import com.example.chesslab.chess.model.DrawReason
import com.example.chesslab.chess.model.GameStatus
import com.example.chesslab.chess.model.Move
import com.example.chesslab.chess.model.PieceColor
import com.example.chesslab.chess.model.PieceType
import com.example.chesslab.chess.model.Position
import com.example.chesslab.chess.model.Square

data class AppliedMove(
    val move: Move,
    val san: String,
    val position: Position,
    val status: GameStatus
)

/**
 * High-level chess rules facade used by the PGN parser, exploration board, and future Stockfish layer.
 */
object ChessRules {

    fun legalMoves(position: Position): List<Move> = MoveGenerator.generateLegalMoves(position)

    fun legalMovesFrom(position: Position, from: Square): List<Move> =
        MoveGenerator.generateLegalMovesFrom(position, from)

    fun isInCheck(position: Position, color: PieceColor = position.sideToMove): Boolean =
        MoveGenerator.isInCheck(position, color)

    fun evaluateStatus(
        position: Position,
        repetitionCounts: Map<String, Int> = emptyMap()
    ): GameStatus {
        val legal = MoveGenerator.generateLegalMoves(position)
        val inCheck = MoveGenerator.isInCheck(position, position.sideToMove)

        if (legal.isEmpty()) {
            return if (inCheck) {
                GameStatus.Checkmate(winner = position.sideToMove.opposite)
            } else {
                GameStatus.Stalemate
            }
        }

        if (position.halfMoveClock >= 100) {
            return GameStatus.Draw(DrawReason.FIFTY_MOVE_RULE)
        }

        val repKey = position.repetitionKey()
        if ((repetitionCounts[repKey] ?: 0) >= 3) {
            return GameStatus.Draw(DrawReason.THREEFOLD_REPETITION)
        }

        if (isInsufficientMaterial(position)) {
            return GameStatus.Draw(DrawReason.INSUFFICIENT_MATERIAL)
        }

        return if (inCheck) GameStatus.Check(position.sideToMove) else GameStatus.Active
    }

    fun isInsufficientMaterial(position: Position): Boolean {
        val minorWhite = mutableListOf<Pair<PieceType, Square>>()
        val minorBlack = mutableListOf<Pair<PieceType, Square>>()

        for (i in 0 until 64) {
            val piece = position.squares[i] ?: continue
            when (piece.type) {
                PieceType.PAWN, PieceType.ROOK, PieceType.QUEEN -> return false
                PieceType.KING -> Unit
                PieceType.BISHOP, PieceType.KNIGHT -> {
                    val entry = piece.type to Square(i)
                    if (piece.color == PieceColor.WHITE) minorWhite.add(entry) else minorBlack.add(entry)
                }
            }
        }

        // K vs K
        if (minorWhite.isEmpty() && minorBlack.isEmpty()) return true
        // K+minor vs K
        if (minorWhite.size + minorBlack.size == 1) return true
        // K+B vs K+B on same-colored squares
        if (minorWhite.size == 1 && minorBlack.size == 1 &&
            minorWhite[0].first == PieceType.BISHOP && minorBlack[0].first == PieceType.BISHOP &&
            minorWhite[0].second.isLight == minorBlack[0].second.isLight
        ) {
            return true
        }
        return false
    }

    fun findLegalMove(
        position: Position,
        from: Square,
        to: Square,
        promotion: PieceType? = null
    ): Move? {
        val candidates = MoveGenerator.generateLegalMovesFrom(position, from).filter { it.to == to }
        if (candidates.isEmpty()) return null
        return if (promotion != null) {
            candidates.firstOrNull { it.promotion == promotion }
        } else {
            candidates.firstOrNull { it.promotion == null } ?: candidates.firstOrNull()
        }
    }

    fun requiresPromotion(position: Position, from: Square, to: Square): Boolean {
        val candidates = MoveGenerator.generateLegalMovesFrom(position, from).filter { it.to == to }
        return candidates.any { it.promotion != null }
    }

    fun applyMove(
        position: Position,
        move: Move,
        repetitionCounts: Map<String, Int> = emptyMap()
    ): Result<AppliedMove> {
        val legal = MoveGenerator.generateLegalMoves(position)
        val matched = legal.firstOrNull {
            it.from == move.from && it.to == move.to && it.promotion == move.promotion
        } ?: return Result.failure(
            IllegalArgumentException(
                "Illegal move ${move.from.algebraic}${move.to.algebraic}${move.promotion?.symbol ?: ""}"
            )
        )

        val san = formatSan(position, matched, legal)
        val nextPos = MoveGenerator.applyMoveUnchecked(position, matched)
        val nextCounts = repetitionCounts.toMutableMap()
        val key = nextPos.repetitionKey()
        nextCounts[key] = (nextCounts[key] ?: 0) + 1
        val status = evaluateStatus(nextPos, nextCounts)

        return Result.success(
            AppliedMove(
                move = matched,
                san = san,
                position = nextPos,
                status = status
            )
        )
    }

    fun formatSan(
        position: Position,
        move: Move,
        allLegalMoves: List<Move> = MoveGenerator.generateLegalMoves(position)
    ): String {
        val piece = position.pieceAt(move.from)
            ?: throw IllegalStateException("No piece on ${move.from.algebraic}")

        val base = when {
            move.castling == CastlingSide.KING_SIDE -> "O-O"
            move.castling == CastlingSide.QUEEN_SIDE -> "O-O-O"
            piece.type == PieceType.PAWN -> buildString {
                if (move.isCapture) {
                    append('a' + move.from.file)
                    append('x')
                }
                append(move.to.algebraic)
                if (move.promotion != null) {
                    append('=')
                    append(move.promotion.sanChar)
                }
            }
            else -> buildString {
                append(piece.type.sanChar)
                val ambiguous = allLegalMoves.filter {
                    it.from != move.from &&
                        it.to == move.to &&
                        position.pieceAt(it.from)?.type == piece.type
                }
                if (ambiguous.isNotEmpty()) {
                    val sameFile = ambiguous.any { it.from.file == move.from.file }
                    val sameRank = ambiguous.any { it.from.rank == move.from.rank }
                    if (!sameFile) {
                        append('a' + move.from.file)
                    } else if (!sameRank) {
                        append('1' + move.from.rank)
                    } else {
                        append(move.from.algebraic)
                    }
                }
                if (move.isCapture) append('x')
                append(move.to.algebraic)
            }
        }

        val nextPos = MoveGenerator.applyMoveUnchecked(position, move)
        val inCheck = MoveGenerator.isInCheck(nextPos, nextPos.sideToMove)
        val suffix = if (inCheck) {
            if (MoveGenerator.generateLegalMoves(nextPos).isEmpty()) "#" else "+"
        } else {
            ""
        }

        return base + suffix
    }

    /**
     * Parses a Standard Algebraic Notation token against [position], strictly validating legality.
     */
    fun parseSan(position: Position, rawSan: String): Result<Move> {
        val cleaned = rawSan.trim()
            .replace("0-0-0", "O-O-O")
            .replace("0-0", "O-O")
            .trimEnd('+', '#', '!', '?')

        if (cleaned.isEmpty()) {
            return Result.failure(IllegalArgumentException("Empty SAN move token '$rawSan'"))
        }

        val legal = MoveGenerator.generateLegalMoves(position)

        // Castling
        if (cleaned == "O-O") {
            val castle = legal.firstOrNull { it.castling == CastlingSide.KING_SIDE }
            return if (castle != null) {
                Result.success(castle)
            } else {
                Result.failure(IllegalArgumentException("Kingside castling (O-O) is illegal in this position"))
            }
        }
        if (cleaned == "O-O-O") {
            val castle = legal.firstOrNull { it.castling == CastlingSide.QUEEN_SIDE }
            return if (castle != null) {
                Result.success(castle)
            } else {
                Result.failure(IllegalArgumentException("Queenside castling (O-O-O) is illegal in this position"))
            }
        }

        // Promotion suffix (=Q, =R, =B, =N or Q/R/B/N)
        var core = cleaned
        var promoType: PieceType? = null
        val eqIdx = core.indexOf('=')
        if (eqIdx != -1) {
            val promoStr = core.substring(eqIdx + 1)
            if (promoStr.length != 1) {
                return Result.failure(IllegalArgumentException("Invalid promotion syntax in '$rawSan'"))
            }
            promoType = PieceType.fromSanChar(promoStr[0].uppercaseChar())
            if (promoType == null || promoType == PieceType.KING || promoType == PieceType.PAWN) {
                return Result.failure(IllegalArgumentException("Invalid promotion piece '$promoStr' in '$rawSan'"))
            }
            core = core.substring(0, eqIdx)
        } else if (core.length >= 3 && core.last().uppercaseChar() in charArrayOf('Q', 'R', 'B', 'N') &&
            core[core.length - 2] in '1'..'8' && core[core.length - 3] in 'a'..'h'
        ) {
            promoType = PieceType.fromSanChar(core.last().uppercaseChar())
            core = core.substring(0, core.length - 1)
        }

        // Remove capture marker and optional e.p.
        val hasCapture = core.contains('x')
        core = core.replace("x", "").replace(":", "")

        if (core.length < 2) {
            return Result.failure(IllegalArgumentException("Malformed SAN move '$rawSan'"))
        }

        // Destination square is the last 2 chars
        val destStr = core.substring(core.length - 2)
        val dest = Square.parse(destStr)
            ?: return Result.failure(IllegalArgumentException("Invalid destination square '$destStr' in '$rawSan'"))
        var prefix = core.substring(0, core.length - 2)

        // Piece type
        val pieceType = if (prefix.isNotEmpty() && prefix[0] in charArrayOf('N', 'B', 'R', 'Q', 'K')) {
            val pt = PieceType.fromSanChar(prefix[0])!!
            prefix = prefix.substring(1)
            pt
        } else {
            PieceType.PAWN
        }

        // Optional disambiguation (file, rank, or both)
        var fromFile: Int? = null
        var fromRank: Int? = null
        when (prefix.length) {
            0 -> Unit
            1 -> {
                val c = prefix[0]
                if (c in 'a'..'h') fromFile = c - 'a'
                else if (c in '1'..'8') fromRank = c - '1'
                else return Result.failure(IllegalArgumentException("Invalid disambiguation '$prefix' in '$rawSan'"))
            }
            2 -> {
                val f = prefix[0]
                val r = prefix[1]
                if (f in 'a'..'h' && r in '1'..'8') {
                    fromFile = f - 'a'
                    fromRank = r - '1'
                } else {
                    return Result.failure(IllegalArgumentException("Invalid disambiguation '$prefix' in '$rawSan'"))
                }
            }
            else -> return Result.failure(IllegalArgumentException("Invalid SAN prefix '$prefix' in '$rawSan'"))
        }

        val matches = legal.filter { move ->
            val p = position.pieceAt(move.from) ?: return@filter false
            p.type == pieceType &&
                move.to == dest &&
                move.promotion == promoType &&
                (fromFile == null || move.from.file == fromFile) &&
                (fromRank == null || move.from.rank == fromRank)
        }

        if (matches.isEmpty()) {
            // Helpful error if promotion was omitted on a legal pawn push to the back rank
            if (promoType == null && pieceType == PieceType.PAWN) {
                val promoMatches = legal.filter {
                    val p = position.pieceAt(it.from)
                    p?.type == PieceType.PAWN && it.to == dest && it.promotion != null &&
                        (fromFile == null || it.from.file == fromFile)
                }
                if (promoMatches.isNotEmpty()) {
                    return Result.failure(
                        IllegalArgumentException("Move '$rawSan' requires a promotion piece (e.g. $cleaned=Q)")
                    )
                }
            }
            return Result.failure(
                IllegalArgumentException("Illegal or impossible move '$rawSan' for ${position.sideToMove.displayName}")
            )
        }

        if (matches.size > 1) {
            return Result.failure(
                IllegalArgumentException("Ambiguous move '$rawSan' (${matches.size} legal pieces can reach ${dest.algebraic})")
            )
        }

        val chosen = matches.first()
        if (hasCapture && !chosen.isCapture) {
            return Result.failure(
                IllegalArgumentException("Move '$rawSan' indicates a capture, but ${dest.algebraic} has no capturable piece")
            )
        }
        return Result.success(chosen)
    }

    /**
     * Mathematical move generator verification function (Perft).
     */
    fun perft(position: Position, depth: Int): Long {
        if (depth == 0) return 1L
        val moves = MoveGenerator.generateLegalMoves(position)
        if (depth == 1) return moves.size.toLong()
        var nodes = 0L
        for (move in moves) {
            nodes += perft(MoveGenerator.applyMoveUnchecked(position, move), depth - 1)
        }
        return nodes
    }
}
