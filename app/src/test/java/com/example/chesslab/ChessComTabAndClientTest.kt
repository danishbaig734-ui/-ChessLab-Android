package com.example.chesslab

import android.app.Application
import android.content.Intent
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.remember
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.core.app.ApplicationProvider
import com.example.chesslab.data.AppPreferences
import com.example.chesslab.data.SavedGameRecord
import com.example.chesslab.data.SavedGamesStore
import com.example.chesslab.data.chesscom.ChessComApiClient
import com.example.chesslab.data.chesscom.ChessComArchiveMonth
import com.example.chesslab.data.chesscom.ChessComErrorType
import com.example.chesslab.data.chesscom.ChessComRemoteGame
import com.example.chesslab.data.chesscom.ChessComResult
import com.example.chesslab.ui.screens.HomeGamesScreen
import com.example.chesslab.ui.state.AppDestination
import com.example.chesslab.ui.state.ChessComTabUiState
import com.example.chesslab.ui.state.ChessLabViewModel
import com.example.chesslab.ui.state.HomeTab
import com.example.chesslab.ui.state.ImportFlowState
import com.example.ui.theme.ChessLabTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ChessComTabAndClientTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val samplePgn1 = """
        [Event "Live Chess"]
        [Site "Chess.com"]
        [Date "2026.12.25"]
        [White "shpitizka"]
        [Black "ModinDonTCare"]
        [Result "0-1"]

        1. e4 e5 2. Qh5 Nc6 3. Bc4 Nf6 4. Qxf7# 0-1
    """.trimIndent()

    private val samplePgn2 = """
        [Event "Live Chess"]
        [Site "Chess.com"]
        [Date "2026.12.20"]
        [White "ModinDonTCare"]
        [Black "OpponentTwo"]
        [Result "1-0"]

        1. d4 d5 2. c4 e6 3. Nc3 Nf6 1-0
    """.trimIndent()

    private val olderMonthPgn = """
        [Event "Live Chess"]
        [Site "Chess.com"]
        [Date "2026.11.10"]
        [White "ModinDonTCare"]
        [Black "NovemberOpp"]
        [Result "1/2-1/2"]

        1. e4 c5 2. Nf3 d6 1/2-1/2
    """.trimIndent()

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun buildMockClient(
        delayFn: suspend (Long) -> Unit = {},
        handler: (okhttp3.Request) -> Response
    ): ChessComApiClient {
        val okHttp = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain -> handler(chain.request()) })
            .build()
        return ChessComApiClient(
            httpClient = okHttp,
            baseUrl = "https://api.chess.com/pub",
            ioDispatcher = Dispatchers.Unconfined,
            delayFn = delayFn,
            interRequestDelayMs = 0L,
            maxRateLimitRetries = 2,
            baseBackoffMs = 50L
        )
    }

    private fun jsonResponse(request: okhttp3.Request, code: Int, json: String, retryAfter: String? = null): Response {
        return Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message(if (code == 200) "OK" else "Error")
            .apply {
                if (retryAfter != null) header("Retry-After", retryAfter)
            }
            .body(json.toResponseBody("application/json".toMediaType()))
            .build()
    }

    @Test
    fun apiClient_lowercasesUsernameSendsUserAgentAndSortsArchivesNewestFirst() = runTest {
        val seenPaths = mutableListOf<String>()
        val seenAgents = mutableListOf<String?>()

        val client = buildMockClient { req ->
            seenPaths += req.url.encodedPath
            seenAgents += req.header("User-Agent")
            when {
                req.url.encodedPath.endsWith("/games/archives") -> jsonResponse(
                    req,
                    200,
                    """
                    {
                      "archives": [
                        "https://api.chess.com/pub/player/modindontcare/games/2026/10",
                        "https://api.chess.com/pub/player/modindontcare/games/2026/12",
                        "https://api.chess.com/pub/player/modindontcare/games/2026/11"
                      ]
                    }
                    """.trimIndent()
                )
                req.url.encodedPath.endsWith("/games/2026/12") -> jsonResponse(
                    req,
                    200,
                    """
                    {
                      "games": [
                        {
                          "url": "https://www.chess.com/game/live/101",
                          "pgn": ${org.json.JSONObject.quote(samplePgn2)},
                          "end_time": 1766200000,
                          "time_class": "blitz",
                          "rated": true,
                          "rules": "chess",
                          "white": {"username": "ModinDonTCare", "rating": 610, "result": "win"},
                          "black": {"username": "OpponentTwo", "rating": 605, "result": "resigned"}
                        },
                        {
                          "url": "https://www.chess.com/game/live/102",
                          "pgn": ${org.json.JSONObject.quote(samplePgn1)},
                          "end_time": 1766620000,
                          "time_class": "rapid",
                          "rated": true,
                          "rules": "chess",
                          "white": {"username": "shpitizka", "rating": 575, "result": "checkmated"},
                          "black": {"username": "ModinDonTCare", "rating": 599, "result": "win"}
                        }
                      ]
                    }
                    """.trimIndent()
                )
                else -> jsonResponse(req, 404, """{"code":0}""")
            }
        }

        val archivesRes = client.fetchArchives("  ModinDonTCare ")
        assertTrue(archivesRes is ChessComResult.Success)
        val archives = (archivesRes as ChessComResult.Success).data
        assertEquals(listOf("2026/12", "2026/11", "2026/10"), archives.map { it.key })

        val gamesRes = client.fetchMonthGames("ModinDonTCare", 2026, 12)
        assertTrue(gamesRes is ChessComResult.Success)
        val games = (gamesRes as ChessComResult.Success).data
        assertEquals(2, games.size)
        // Sorted newest-first by end_time
        assertEquals("https://www.chess.com/game/live/102", games[0].url)
        assertEquals("BLACK", games[0].playerColor)
        assertEquals("0-1", games[0].resultToken)
        assertEquals("rapid", games[0].timeClass)
        assertEquals("https://www.chess.com/game/live/101", games[1].url)
        assertEquals("WHITE", games[1].playerColor)
        assertEquals("1-0", games[1].resultToken)

        assertEquals(
            listOf(
                "/pub/player/modindontcare/games/archives",
                "/pub/player/modindontcare/games/2026/12"
            ),
            seenPaths
        )
        assertTrue(seenAgents.all { it == ChessComApiClient.USER_AGENT })
    }

    @Test
    fun apiClient_handles429BackoffRetry404AndNetworkErrorsSequentially() = runTest {
        val attempts = AtomicInteger(0)
        val recordedDelays = mutableListOf<Long>()
        val inFlight = AtomicInteger(0)
        val maxInFlight = AtomicInteger(0)

        val retryClient = buildMockClient(delayFn = { recordedDelays += it }) { req ->
            val current = inFlight.incrementAndGet()
            maxInFlight.updateAndGet { prev -> maxOf(prev, current) }
            try {
                val n = attempts.incrementAndGet()
                if (n <= 2) {
                    jsonResponse(req, 429, """{"message":"rate limit"}""", retryAfter = if (n == 1) "1" else null)
                } else {
                    jsonResponse(req, 200, """{"archives":["https://api.chess.com/pub/player/u/games/2026/12"]}""")
                }
            } finally {
                inFlight.decrementAndGet()
            }
        }

        val res = retryClient.fetchArchives("u")
        assertTrue(res is ChessComResult.Success)
        assertEquals(3, attempts.get())
        assertEquals(listOf(1000L, 100L), recordedDelays)
        assertEquals(1, maxInFlight.get())

        // Concurrent coroutine callers must still execute sequentially through Mutex
        val seqJobs = listOf(
            async { retryClient.fetchArchives("u") },
            async { retryClient.fetchArchives("u") }
        )
        seqJobs.awaitAll()
        assertEquals(1, maxInFlight.get())

        val notFoundClient = buildMockClient { req -> jsonResponse(req, 404, """{}""") }
        val notFound = notFoundClient.fetchArchives("MissingUser")
        assertTrue(notFound is ChessComResult.Error)
        assertEquals(ChessComErrorType.NOT_FOUND, (notFound as ChessComResult.Error).type)

        val netClient = buildMockClient { throw IOException("offline") }
        val netErr = netClient.fetchArchives("u")
        assertTrue(netErr is ChessComResult.Error)
        assertEquals(ChessComErrorType.NETWORK, (netErr as ChessComResult.Error).type)
    }

    @Test
    fun savedGamesStore_dedupesByChessComUrlAndNormalizedPgnHash() = runTest {
        val tempFile = File.createTempFile("dedupe_store_", ".json").apply { deleteOnExit() }
        tempFile.delete()
        val store = SavedGamesStore(tempFile, ioDispatcher = Dispatchers.Unconfined)

        val first = SavedGameRecord(
            id = SavedGamesStore.computeId(samplePgn1, 0),
            rawPgn = samplePgn1,
            white = "shpitizka",
            black = "ModinDonTCare",
            result = "0-1",
            source = SavedGameRecord.SOURCE_CHESSCOM,
            chessComUrl = "https://www.chess.com/game/live/999",
            playerColor = "BLACK",
            datePlayedMs = 1766620000_000L
        )
        val afterFirst = store.upsert(first)
        assertEquals(1, afterFirst.size)

        // Second upsert with trailing slash / different casing in URL and slightly altered PGN spacing
        val second = first.copy(
            id = SavedGamesStore.computeId("$samplePgn1\n", 0),
            chessComUrl = "HTTPS://www.chess.com/game/live/999/",
            analyzedPlies = 8
        )
        val afterSecond = store.upsert(second)
        assertEquals(1, afterSecond.size)
        assertEquals(8, afterSecond[0].analyzedPlies)
        assertEquals(SavedGameRecord.SOURCE_CHESSCOM, afterSecond[0].source)
        assertEquals("BLACK", afterSecond[0].playerColor)
    }

    @Test
    fun viewModel_chessComTabLoadsLatestMonthOpensWithoutAutoAnalysisAndShareIntentSwitchesToLibrary() {
        val dispatcher = StandardTestDispatcher()
        Dispatchers.setMain(dispatcher)
        try {
            runTest(dispatcher) {
                val app = ApplicationProvider.getApplicationContext<Application>()
                val prefsFile = File.createTempFile("prefs_cc_", ".preferences_pb").apply { deleteOnExit() }
                prefsFile.delete()
                val prefs = AppPreferences(
                    app,
                    PreferenceDataStoreFactory.create(scope = backgroundScope, produceFile = { prefsFile })
                )
                val gamesFile = File.createTempFile("games_cc_", ".json").apply { deleteOnExit() }
                gamesFile.delete()

                val fetchedPaths = mutableListOf<String>()
                val mockClient = buildMockClient { req ->
                    fetchedPaths += req.url.encodedPath
                    when {
                        req.url.encodedPath.endsWith("/games/archives") -> jsonResponse(
                            req,
                            200,
                            """
                            {
                              "archives": [
                                "https://api.chess.com/pub/player/modindontcare/games/2026/11",
                                "https://api.chess.com/pub/player/modindontcare/games/2026/12"
                              ]
                            }
                            """.trimIndent()
                        )
                        req.url.encodedPath.endsWith("/games/2026/12") -> jsonResponse(
                            req,
                            200,
                            """
                            {
                              "games": [
                                {
                                  "url": "https://www.chess.com/game/live/555",
                                  "pgn": ${org.json.JSONObject.quote(samplePgn1)},
                                  "end_time": 1766620000,
                                  "time_class": "rapid",
                                  "rated": true,
                                  "rules": "chess",
                                  "white": {"username": "shpitizka", "rating": 575, "result": "checkmated"},
                                  "black": {"username": "ModinDonTCare", "rating": 599, "result": "win"}
                                }
                              ]
                            }
                            """.trimIndent()
                        )
                        req.url.encodedPath.endsWith("/games/2026/11") -> jsonResponse(
                            req,
                            200,
                            """
                            {
                              "games": [
                                {
                                  "url": "https://www.chess.com/game/live/444",
                                  "pgn": ${org.json.JSONObject.quote(olderMonthPgn)},
                                  "end_time": 1762730000,
                                  "time_class": "blitz",
                                  "rated": true,
                                  "rules": "chess",
                                  "white": {"username": "ModinDonTCare", "rating": 590, "result": "agreed"},
                                  "black": {"username": "NovemberOpp", "rating": 588, "result": "agreed"}
                                }
                              ]
                            }
                            """.trimIndent()
                        )
                        else -> jsonResponse(req, 404, """{}""")
                    }
                }

                val vm = ChessLabViewModel(app, prefs).apply {
                    parseDispatcher = dispatcher
                    analysisDispatcher = dispatcher
                    autoAnalyzeMainlineOnImport = true
                    savedGamesStore = SavedGamesStore(gamesFile, ioDispatcher = dispatcher)
                    chessComApiClient = mockClient
                }
                advanceUntilIdle()

                // Default tab is Library
                assertEquals(HomeTab.LIBRARY, vm.uiState.value.activeHomeTab)

                // Switch to Chess.com tab and submit username inline
                vm.selectHomeTab(HomeTab.CHESS_COM)
                vm.submitChessComUsername("ModinDonTCare")
                advanceUntilIdle()

                // Only archives + latest month (2026/12) fetched automatically
                assertEquals(
                    listOf(
                        "/pub/player/modindontcare/games/archives",
                        "/pub/player/modindontcare/games/2026/12"
                    ),
                    fetchedPaths
                )
                assertEquals(1, vm.uiState.value.chessComState.displayedGames.size)

                // Save without opening
                val remoteDec = vm.uiState.value.chessComState.displayedGames.first()
                vm.saveChessComGameToLibrary(remoteDec)
                advanceUntilIdle()
                assertEquals(1, vm.uiState.value.savedGames.size)
                assertEquals(AppDestination.HOME, vm.uiState.value.currentDestination)

                // Tap game to open -> does NOT duplicate, opens GAME_SUMMARY, does NOT auto-analyze
                vm.openChessComGame(remoteDec)
                advanceUntilIdle()
                assertEquals(1, vm.uiState.value.savedGames.size)
                assertEquals(AppDestination.GAME_SUMMARY, vm.uiState.value.currentDestination)
                assertFalse(vm.uiState.value.isAnalyzingGame)
                assertEquals(SavedGameRecord.SOURCE_CHESSCOM, vm.uiState.value.savedGames.first().source)
                assertEquals("https://www.chess.com/game/live/555", vm.uiState.value.savedGames.first().chessComUrl)
                assertTrue(vm.uiState.value.settings.boardFlipped)

                // Return home, stay on Chess.com tab, load older month sequentially
                vm.openHome()
                advanceUntilIdle()
                assertEquals(HomeTab.CHESS_COM, vm.uiState.value.activeHomeTab)
                vm.loadOlderChessComMonth()
                advanceUntilIdle()
                assertEquals(2, vm.uiState.value.chessComState.displayedGames.size)
                assertEquals("/pub/player/modindontcare/games/2026/11", fetchedPaths.last())

                // Share intent while on Chess.com tab must switch to Library and prefill PGN
                val sendIntent = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, "1. e4 e5 2. Nf3 Nc6")
                }
                vm.handleIncomingPgnIntent(sendIntent)
                advanceUntilIdle()
                assertEquals(HomeTab.LIBRARY, vm.uiState.value.activeHomeTab)
                assertEquals(ImportFlowState.InputPgn, vm.uiState.value.importFlowState)
                assertEquals("1. e4 e5 2. Nf3 Nc6", vm.uiState.value.importDraftText)
            }
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun homeScreenUi_rendersTabsMissingUsernamePromptAndInLibraryBadge() {
        val remoteSaved = ChessComRemoteGame(
            url = "https://www.chess.com/game/live/555",
            pgn = samplePgn1,
            pgnHashId = SavedGamesStore.computeId(samplePgn1, 0),
            whiteUsername = "shpitizka",
            blackUsername = "ModinDonTCare",
            whiteRating = 575,
            blackRating = 599,
            resultToken = "0-1",
            endTimeSec = 1766620000L,
            datePlayedMs = 1766620000_000L,
            timeClass = "rapid",
            playerColor = "BLACK"
        )
        val localSaved = SavedGameRecord(
            id = remoteSaved.pgnHashId,
            rawPgn = samplePgn1,
            white = "shpitizka",
            black = "ModinDonTCare",
            result = "0-1",
            source = SavedGameRecord.SOURCE_CHESSCOM,
            chessComUrl = "https://www.chess.com/game/live/555"
        )
        var submittedUser: String? = null
        var activeTab = HomeTab.CHESS_COM

        composeRule.setContent {
            ChessLabTheme {
                HomeGamesScreen(
                    savedGames = listOf(localSaved),
                    snackbarHostState = remember { SnackbarHostState() },
                    onImportGameClick = {},
                    onOpenSavedGame = {},
                    onDeleteSavedGame = {},
                    onOpenSettings = {},
                    playerUsername = "",
                    selectedTab = activeTab,
                    onSelectTab = { activeTab = it },
                    onSubmitChessComUsername = { submittedUser = it }
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithTag("home_tab_chesscom").assertIsDisplayed()
        composeRule.onNodeWithTag("home_tab_library").assertIsDisplayed()
        composeRule.onNodeWithTag("chesscom_username_prompt_card").assertIsDisplayed()
        composeRule.onNodeWithTag("chesscom_username_input").performTextInput("ModinDonTCare")
        composeRule.onNodeWithTag("chesscom_username_submit_button").performClick()
        assertEquals("ModinDonTCare", submittedUser)
    }

    @Test
    fun homeScreenUi_chessComTabShowsGamesInLibraryBadgeAndLoadOlderButton() {
        val remoteSaved = ChessComRemoteGame(
            url = "https://www.chess.com/game/live/555",
            pgn = samplePgn1,
            pgnHashId = SavedGamesStore.computeId(samplePgn1, 0),
            whiteUsername = "shpitizka",
            blackUsername = "ModinDonTCare",
            whiteRating = 575,
            blackRating = 599,
            resultToken = "0-1",
            endTimeSec = 1766620000L,
            datePlayedMs = 1766620000_000L,
            timeClass = "rapid",
            playerColor = "BLACK"
        )
        val localSaved = SavedGameRecord(
            id = remoteSaved.pgnHashId,
            rawPgn = samplePgn1,
            white = "shpitizka",
            black = "ModinDonTCare",
            result = "0-1",
            source = SavedGameRecord.SOURCE_CHESSCOM,
            chessComUrl = "https://www.chess.com/game/live/555"
        )
        val ccState = ChessComTabUiState(
            loadedForUsername = "modindontcare",
            hasLoadedArchives = true,
            archives = listOf(
                ChessComArchiveMonth(2026, 12, "https://api.chess.com/pub/player/modindontcare/games/2026/12"),
                ChessComArchiveMonth(2026, 11, "https://api.chess.com/pub/player/modindontcare/games/2026/11")
            ),
            loadedMonthKeys = listOf("2026/12"),
            gamesByMonth = mapOf("2026/12" to listOf(remoteSaved))
        )

        composeRule.setContent {
            ChessLabTheme {
                HomeGamesScreen(
                    savedGames = listOf(localSaved),
                    snackbarHostState = remember { SnackbarHostState() },
                    onImportGameClick = {},
                    onOpenSavedGame = {},
                    onDeleteSavedGame = {},
                    onOpenSettings = {},
                    playerUsername = "ModinDonTCare",
                    selectedTab = HomeTab.CHESS_COM,
                    onSelectTab = {},
                    chessComState = ccState
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithTag("chesscom_game_card_0").assertIsDisplayed()
        composeRule.onNodeWithTag("chesscom_in_library_badge_0", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("In library", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag("chesscom_load_older_button").assertIsDisplayed()
    }
}
