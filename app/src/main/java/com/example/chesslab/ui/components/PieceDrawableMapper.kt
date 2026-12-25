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
        PieceType.PAWN -> R.drawable.ic_piece_wp
        PieceType.KNIGHT -> R.drawable.ic_piece_wn
        PieceType.BISHOP -> R.drawable.ic_piece_wb
        PieceType.ROOK -> R.drawable.ic_piece_wr
        PieceType.QUEEN -> R.drawable.ic_piece_wq
        PieceType.KING -> R.drawable.ic_piece_wk
    }
    PieceColor.BLACK -> when (type) {
        PieceType.PAWN -> R.drawable.ic_piece_bp
        PieceType.KNIGHT -> R.drawable.ic_piece_bn
        PieceType.BISHOP -> R.drawable.ic_piece_bb
        PieceType.ROOK -> R.drawable.ic_piece_br
        PieceType.QUEEN -> R.drawable.ic_piece_bq
        PieceType.KING -> R.drawable.ic_piece_bk
    }
}
