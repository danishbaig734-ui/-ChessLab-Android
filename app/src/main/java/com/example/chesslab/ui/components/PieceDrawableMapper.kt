package com.example.chesslab.ui.components

import androidx.annotation.DrawableRes
import com.example.R
import com.example.chesslab.chess.model.Piece
import com.example.chesslab.chess.model.PieceColor
import com.example.chesslab.chess.model.PieceType

@DrawableRes
fun Piece.drawableRes(): Int = pieceDrawableRes(type, color)

@DrawableRes
fun pieceDrawableRes(type: PieceType, color: PieceColor): Int = when (color) {
    PieceColor.WHITE -> when (type) {
        PieceType.PAWN -> R.drawable.piece_white_pawn
        PieceType.KNIGHT -> R.drawable.piece_white_knight
        PieceType.BISHOP -> R.drawable.piece_white_bishop
        PieceType.ROOK -> R.drawable.piece_white_rook
        PieceType.QUEEN -> R.drawable.piece_white_queen
        PieceType.KING -> R.drawable.piece_white_king
    }
    PieceColor.BLACK -> when (type) {
        PieceType.PAWN -> R.drawable.piece_black_pawn
        PieceType.KNIGHT -> R.drawable.piece_black_knight
        PieceType.BISHOP -> R.drawable.piece_black_bishop
        PieceType.ROOK -> R.drawable.piece_black_rook
        PieceType.QUEEN -> R.drawable.piece_black_queen
        PieceType.KING -> R.drawable.piece_black_king
    }
}
