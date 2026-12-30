package com.example.chesslab.ui.screens

import com.example.chesslab.data.SavedGameRecord
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

internal data class CalendarDay(
    val year: Int,
    val month: Int,
    val day: Int
) : Comparable<CalendarDay> {
    override fun compareTo(other: CalendarDay): Int {
        if (year != other.year) return year.compareTo(other.year)
        if (month != other.month) return month.compareTo(other.month)
        return day.compareTo(other.day)
    }

    fun storageKey(): String = String.format(Locale.US, "%04d-%02d-%02d", year, month, day)
}

internal data class SavedGameDateGroup(
    val key: String,
    val day: CalendarDay?,
    val label: String,
    val games: List<SavedGameRecord>
)

internal object SavedGamesDateGrouper {
    private val PGN_DATE_REGEX = Regex("""^(\d{4})[.\-/](\d{1,2})[.\-/](\d{1,2})$""")

    fun resolveCalendarDay(
        record: SavedGameRecord,
        timeZone: TimeZone = TimeZone.getDefault()
    ): CalendarDay? {
        parseDateString(record.date, timeZone)?.let { return it }
        val fallbackMs = record.datePlayedMs?.takeIf { it > 0L }
            ?: if (record.savedAtMs > 0L) record.savedAtMs else record.lastReviewedAtMs
        if (fallbackMs > 0L) {
            return epochMillisToCalendarDay(fallbackMs, timeZone)
        }
        return null
    }

    fun parseDateString(
        rawDate: String,
        timeZone: TimeZone = TimeZone.getDefault()
    ): CalendarDay? {
        val trimmed = rawDate.trim()
        if (trimmed.isEmpty() || trimmed.contains('?')) return null
        val match = PGN_DATE_REGEX.matchEntire(trimmed) ?: return null
        val year = match.groupValues[1].toIntOrNull() ?: return null
        val month = match.groupValues[2].toIntOrNull() ?: return null
        val day = match.groupValues[3].toIntOrNull() ?: return null
        if (year !in 1000..9999 || month !in 1..12 || day !in 1..31) return null

        val cal = Calendar.getInstance(timeZone).apply {
            isLenient = false
            clear()
            set(year, month - 1, day, 12, 0, 0)
        }
        return try {
            // Trigger strict calendar validation (rejects e.g. Feb 30 or Apr 31)
            if (cal.get(Calendar.YEAR) == year &&
                cal.get(Calendar.MONTH) == month - 1 &&
                cal.get(Calendar.DAY_OF_MONTH) == day
            ) {
                CalendarDay(year = year, month = month, day = day)
            } else {
                null
            }
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    fun epochMillisToCalendarDay(
        epochMs: Long,
        timeZone: TimeZone = TimeZone.getDefault()
    ): CalendarDay {
        val cal = Calendar.getInstance(timeZone).apply { timeInMillis = epochMs }
        return CalendarDay(
            year = cal.get(Calendar.YEAR),
            month = cal.get(Calendar.MONTH) + 1,
            day = cal.get(Calendar.DAY_OF_MONTH)
        )
    }

    fun groupByDate(
        records: List<SavedGameRecord>,
        todayLabel: String,
        yesterdayLabel: String,
        unknownLabel: String,
        timeZone: TimeZone = TimeZone.getDefault(),
        nowMs: Long = System.currentTimeMillis(),
        locale: Locale = Locale.getDefault()
    ): List<SavedGameDateGroup> {
        if (records.isEmpty()) return emptyList()

        val todayCal = Calendar.getInstance(timeZone).apply { timeInMillis = nowMs }
        val today = CalendarDay(
            year = todayCal.get(Calendar.YEAR),
            month = todayCal.get(Calendar.MONTH) + 1,
            day = todayCal.get(Calendar.DAY_OF_MONTH)
        )
        val yesterdayCal = Calendar.getInstance(timeZone).apply {
            timeInMillis = nowMs
            add(Calendar.DAY_OF_YEAR, -1)
        }
        val yesterday = CalendarDay(
            year = yesterdayCal.get(Calendar.YEAR),
            month = yesterdayCal.get(Calendar.MONTH) + 1,
            day = yesterdayCal.get(Calendar.DAY_OF_MONTH)
        )

        val formatter = SimpleDateFormat("d MMM yyyy", locale).apply {
            this.timeZone = timeZone
        }

        val grouped = records.groupBy { resolveCalendarDay(it, timeZone) }
        val sortedKeys = grouped.keys.sortedWith { a, b ->
            when {
                a == null && b == null -> 0
                a == null -> 1 // Unknown date always at bottom
                b == null -> -1
                else -> b.compareTo(a) // Newest date first
            }
        }

        return sortedKeys.map { day ->
            val sortedGames = grouped[day].orEmpty()
                .sortedByDescending { maxOf(it.lastReviewedAtMs, it.savedAtMs) }
            val label = when (day) {
                null -> unknownLabel
                today -> todayLabel
                yesterday -> yesterdayLabel
                else -> {
                    val cal = Calendar.getInstance(timeZone).apply {
                        clear()
                        set(day.year, day.month - 1, day.day, 12, 0, 0)
                    }
                    formatter.format(cal.time)
                }
            }
            SavedGameDateGroup(
                key = day?.storageKey() ?: "unknown",
                day = day,
                label = label,
                games = sortedGames
            )
        }
    }

    fun formatCompactResult(result: String): String {
        val trimmed = result.trim()
        return when (trimmed) {
            "1/2-1/2" -> "½-½"
            "" -> "*"
            else -> trimmed
        }
    }
}
