package com.example.chesslab.ui.components

import androidx.annotation.DrawableRes
import androidx.compose.ui.graphics.Color
import com.example.R
import com.example.chesslab.chess.analysis.MoveClassification

@DrawableRes
fun classificationDrawableRes(classification: MoveClassification): Int = when (classification) {
    MoveClassification.BRILLIANT -> R.drawable.classification_brilliant
    MoveClassification.GREAT -> R.drawable.classification_great_find
    MoveClassification.BEST -> R.drawable.classification_best
    MoveClassification.EXCELLENT -> R.drawable.classification_excellent
    MoveClassification.GOOD -> R.drawable.classification_good
    MoveClassification.BOOK -> R.drawable.classification_book
    MoveClassification.INACCURACY -> R.drawable.classification_inaccuracy
    MoveClassification.MISTAKE -> R.drawable.classification_mistake
    MoveClassification.BLUNDER -> R.drawable.classification_blunder
    MoveClassification.FORCED -> R.drawable.classification_forced
    MoveClassification.MISS -> R.drawable.classification_miss
    MoveClassification.WINNER -> R.drawable.classification_winner
    MoveClassification.EQUAL -> R.drawable.classification_equal
    MoveClassification.TRICKY -> R.drawable.classification_tricky
    MoveClassification.CORRECT -> R.drawable.classification_correct
}

fun classificationLabel(classification: MoveClassification): String = when (classification) {
    MoveClassification.BRILLIANT -> "Brilliant"
    MoveClassification.GREAT -> "Great"
    MoveClassification.BEST -> "Best"
    MoveClassification.EXCELLENT -> "Excellent"
    MoveClassification.GOOD -> "Good"
    MoveClassification.BOOK -> "Book"
    MoveClassification.INACCURACY -> "Inaccuracy"
    MoveClassification.MISTAKE -> "Mistake"
    MoveClassification.BLUNDER -> "Blunder"
    MoveClassification.FORCED -> "Forced"
    MoveClassification.MISS -> "Miss"
    MoveClassification.WINNER -> "Winner"
    MoveClassification.EQUAL -> "Equal"
    MoveClassification.TRICKY -> "Tricky"
    MoveClassification.CORRECT -> "Correct"
}

fun classificationAccentColor(classification: MoveClassification): Color = when (classification) {
    MoveClassification.BRILLIANT -> Color(0xFF26C2A3)
    MoveClassification.GREAT -> Color(0xFF5B8BBF)
    MoveClassification.BEST,
    MoveClassification.EXCELLENT,
    MoveClassification.WINNER,
    MoveClassification.CORRECT -> Color(0xFF81B64C)
    MoveClassification.GOOD -> Color(0xFF96BC4B)
    MoveClassification.BOOK -> Color(0xFFA88865)
    MoveClassification.INACCURACY -> Color(0xFFF7C631)
    MoveClassification.MISTAKE -> Color(0xFFE6912C)
    MoveClassification.MISS -> Color(0xFFEE6B5E)
    MoveClassification.BLUNDER -> Color(0xFFCA3431)
    MoveClassification.FORCED,
    MoveClassification.EQUAL -> Color(0xFF9E9C98)
    MoveClassification.TRICKY -> Color(0xFF8E6FC7)
}
