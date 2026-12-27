package com.example.chesslab

import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.remember
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToNode
import com.example.chesslab.data.SavedGameRecord
import com.example.chesslab.ui.screens.HomeGamesScreen
import com.example.chesslab.ui.screens.SavedGamesDateGrouper
import com.example.ui.theme.ChessLabTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

@RunWith(RobolectricTestRunner::class)
class YourGamesRedesignTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun dateGrouping_groupsTodayYesterdayOlderAndUnknownNewestFirst() {
        val tz = TimeZone.getTimeZone("UTC")
        val nowCal = Calendar.getInstance(tz).apply {
            clear()
            set(2026, Calendar.DECEMBER, 27, 15, 0, 0)
        }
        val nowMs = nowCal.timeInMillis
        val yesterdayMs = nowMs - 24L * 60L * 60L * 1000L

        val todayOlder = SavedGameRecord(
            id = "t1",
            rawPgn = "",
            date = "2026.12.27",
            savedAtMs = nowMs - 10_000L
        )
        val todayNewer = SavedGameRecord(
            id = "t2",
            rawPgn = "",
            date = "2026.12.27",
            savedAtMs = nowMs - 1_000L
        )
        val yesterdayFallback = SavedGameRecord(
            id = "y1",
            rawPgn = "",
            date = "????.??.??",
            savedAtMs = yesterdayMs
        )
        val olderDate = SavedGameRecord(
            id = "o1",
            rawPgn = "",
            date = "2026.11.15",
            savedAtMs = nowMs
        )
        val unknownDate = SavedGameRecord(
            id = "u1",
            rawPgn = "",
            date = "",
            savedAtMs = 0L
        )

        val groups = SavedGamesDateGrouper.groupByDate(
            records = listOf(unknownDate, olderDate, todayOlder, yesterdayFallback, todayNewer),
            todayLabel = "Today",
            yesterdayLabel = "Yesterday",
            unknownLabel = "Unknown date",
            timeZone = tz,
            nowMs = nowMs,
            locale = Locale.US
        )

        assertEquals(4, groups.size)
        assertEquals("Today", groups[0].label)
        assertEquals(listOf("t2", "t1"), groups[0].games.map { it.id })

        assertEquals("Yesterday", groups[1].label)
        assertEquals(listOf("y1"), groups[1].games.map { it.id })

        assertEquals("Nov 15, 2026".let { "15 Nov 2026" }, groups[2].label)
        assertEquals(listOf("o1"), groups[2].games.map { it.id })

        assertEquals("Unknown date", groups[3].label)
        assertEquals(listOf("u1"), groups[3].games.map { it.id })
    }

    @Test
    fun homeGamesScreen_rendersDateHeadersLongNamesAndEmptyStateTitle() {
        val nowMs = System.currentTimeMillis()
        val yesterdayMs = nowMs - 24L * 60L * 60L * 1000L

        val todayLongGame = SavedGameRecord(
            id = "long_today",
            rawPgn = "",
            white = "ExtremelyLongGrandmasterUsernameOne",
            black = "ExtremelyLongGrandmasterUsernameTwo",
            result = "1/2-1/2",
            openingName = "Ruy Lopez: Morphy Defense, Closed, Chigorin Variation, Main Line",
            moveCount = 42,
            totalPlies = 84,
            analyzedPlies = 84,
            whiteAccuracy = 86.7,
            blackAccuracy = 92.2,
            savedAtMs = nowMs
        )
        val yesterdayGame = SavedGameRecord(
            id = "yest_game",
            rawPgn = "",
            white = "Alice",
            black = "Bob",
            result = "1-0",
            openingName = "Sicilian Defense",
            moveCount = 29,
            savedAtMs = yesterdayMs
        )
        val unknownGame = SavedGameRecord(
            id = "unk_game",
            rawPgn = "",
            white = "Carol",
            black = "Dave",
            result = "0-1",
            savedAtMs = 0L
        )

        composeRule.setContent {
            ChessLabTheme(darkTheme = false) {
                HomeGamesScreen(
                    savedGames = listOf(todayLongGame, yesterdayGame, unknownGame),
                    snackbarHostState = remember { SnackbarHostState() },
                    onImportGameClick = {},
                    onOpenSavedGame = {},
                    onDeleteSavedGame = {},
                    onOpenSettings = {},
                    playerUsername = "ExtremelyLongGrandmasterUsernameOne"
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithTag("saved_games_count_pill").assertIsDisplayed()
        composeRule.onNodeWithText("Today · 1").assertIsDisplayed()
        composeRule.onNodeWithText("½-½", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("Analyzed", useUnmergedTree = true).assertIsDisplayed()

        composeRule.onNodeWithTag("saved_games_list")
            .performScrollToNode(hasTestTag("date_header_unknown"))
        composeRule.onNodeWithText("Unknown date · 1").assertIsDisplayed()
    }

    @Test
    fun homeGamesScreen_emptyStateShowsExpectedTitle() {
        composeRule.setContent {
            ChessLabTheme {
                HomeGamesScreen(
                    savedGames = emptyList(),
                    snackbarHostState = remember { SnackbarHostState() },
                    onImportGameClick = {},
                    onOpenSavedGame = {},
                    onDeleteSavedGame = {},
                    onOpenSettings = {}
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithTag("home_empty_state").assertIsDisplayed()
        composeRule.onNodeWithText("No saved games yet").assertIsDisplayed()
    }
}
