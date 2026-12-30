package com.example.chesslab.data.chesscom

import androidx.compose.runtime.Immutable
import java.util.Locale

@Immutable
data class ChessComArchiveMonth(
    val year: Int,
    val month: Int,
    val archiveUrl: String
) : Comparable<ChessComArchiveMonth> {
    val key: String
        get() = String.format(Locale.US, "%04d/%02d", year, month)

    override fun compareTo(other: ChessComArchiveMonth): Int {
        if (year != other.year) return year.compareTo(other.year)
        return month.compareTo(other.month)
    }
}

@Immutable
data class ChessComRemoteGame(
    val url: String,
    val pgn: String,
    val pgnHashId: String,
    val whiteUsername: String,
    val blackUsername: String,
    val whiteRating: Int? = null,
    val blackRating: Int? = null,
    val resultToken: String = "*",
    val endTimeSec: Long = 0L,
    val datePlayedMs: Long = 0L,
    val timeClass: String? = null,
    val timeControl: String? = null,
    val rated: Boolean = false,
    val rules: String = "chess",
    val playerColor: String? = null
) {
    val stableKey: String
        get() = url.ifBlank { pgnHashId }
}

enum class ChessComErrorType {
    INVALID_USERNAME,
    NOT_FOUND,
    RATE_LIMITED,
    NETWORK,
    SERVER,
    PARSE
}

sealed interface ChessComResult<out T> {
    data class Success<T>(val data: T) : ChessComResult<T>
    data class Error(
        val type: ChessComErrorType,
        val message: String,
        val httpStatus: Int? = null
    ) : ChessComResult<Nothing>
}
