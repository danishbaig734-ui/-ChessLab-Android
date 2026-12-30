package com.example.chesslab.data.chesscom

import com.example.chesslab.data.SavedGamesStore
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.IOException
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Client for the documented Chess.com Public Data API (no authentication, no scraping):
 * - Archives: `https://api.chess.com/pub/player/{username}/games/archives`
 * - Month games: `https://api.chess.com/pub/player/{username}/games/{YYYY}/{MM}`
 */
class ChessComApiClient(
    private val httpClient: OkHttpClient = defaultHttpClient(),
    private val baseUrl: String = DEFAULT_BASE_URL,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val delayFn: suspend (Long) -> Unit = { delay(it) },
    private val interRequestDelayMs: Long = DEFAULT_INTER_REQUEST_DELAY_MS,
    private val maxRateLimitRetries: Int = DEFAULT_MAX_429_RETRIES,
    private val baseBackoffMs: Long = DEFAULT_BASE_BACKOFF_MS
) {
    // Guarantees Chess.com PubAPI requests execute strictly sequentially (never parallel).
    private val requestMutex = Mutex()
    private var hasIssuedRequest = false

    companion object {
        const val DEFAULT_BASE_URL = "https://api.chess.com/pub"
        const val USER_AGENT = "ChessLab/1.0 (personal chess analysis app)"
        const val DEFAULT_INTER_REQUEST_DELAY_MS = 150L
        const val DEFAULT_MAX_429_RETRIES = 3
        const val DEFAULT_BASE_BACKOFF_MS = 1000L
        private const val MAX_RETRY_DELAY_MS = 10_000L

        private val ARCHIVE_PATH_REGEX = Regex(""".*/games/(\d{4})/(\d{2})/?$""")
        private val PGN_RESULT_REGEX = Regex("""\[Result\s+"([^"]+)"\]""")
        private val DRAW_RESULTS = setOf(
            "agreed",
            "repetition",
            "stalemate",
            "insufficient",
            "50move",
            "timevsinsufficient"
        )

        fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .build()

        fun normalizeUsername(username: String): String =
            username.trim().lowercase(Locale.US)
    }

    suspend fun fetchArchives(rawUsername: String): ChessComResult<List<ChessComArchiveMonth>> {
        val username = normalizeUsername(rawUsername)
        if (username.isEmpty()) {
            return ChessComResult.Error(
                type = ChessComErrorType.INVALID_USERNAME,
                message = "Enter a Chess.com username to load games."
            )
        }
        val url = baseUrl.toHttpUrl().newBuilder()
            .addPathSegment("player")
            .addPathSegment(username)
            .addPathSegment("games")
            .addPathSegment("archives")
            .build()
            .toString()

        return when (val response = executeGetWithBackoff(url, username)) {
            is ChessComResult.Error -> response
            is ChessComResult.Success -> parseArchivesJson(response.data)
        }
    }

    suspend fun fetchMonthGames(
        rawUsername: String,
        year: Int,
        month: Int
    ): ChessComResult<List<ChessComRemoteGame>> {
        val username = normalizeUsername(rawUsername)
        if (username.isEmpty()) {
            return ChessComResult.Error(
                type = ChessComErrorType.INVALID_USERNAME,
                message = "Enter a Chess.com username to load games."
            )
        }
        if (month !in 1..12 || year !in 1900..9999) {
            return ChessComResult.Error(
                type = ChessComErrorType.PARSE,
                message = "Invalid archive month requested."
            )
        }
        val monthSegment = String.format(Locale.US, "%02d", month)
        val url = baseUrl.toHttpUrl().newBuilder()
            .addPathSegment("player")
            .addPathSegment(username)
            .addPathSegment("games")
            .addPathSegment(year.toString())
            .addPathSegment(monthSegment)
            .build()
            .toString()

        return when (val response = executeGetWithBackoff(url, username)) {
            is ChessComResult.Error -> response
            is ChessComResult.Success -> parseMonthGamesJson(response.data, username)
        }
    }

    private suspend fun executeGetWithBackoff(
        url: String,
        username: String
    ): ChessComResult<String> = requestMutex.withLock {
        if (hasIssuedRequest && interRequestDelayMs > 0L) {
            delayFn(interRequestDelayMs)
        }
        hasIssuedRequest = true

        for (attempt in 0..maxRateLimitRetries) {
            val outcome = withContext(ioDispatcher) {
                runCatching {
                    val request = Request.Builder()
                        .url(url)
                        .header("User-Agent", USER_AGENT)
                        .header("Accept", "application/json")
                        .get()
                        .build()
                    httpClient.newCall(request).execute().use { resp ->
                        val code = resp.code
                        val retryAfterHeader = resp.header("Retry-After")
                        val bodyText = resp.body?.string().orEmpty()
                        HttpCallOutcome.Response(code, bodyText, retryAfterHeader)
                    }
                }.getOrElse { err ->
                    HttpCallOutcome.Failure(err)
                }
            }

            when (outcome) {
                is HttpCallOutcome.Failure -> {
                    if (outcome.throwable is IOException) {
                        return@withLock ChessComResult.Error(
                            type = ChessComErrorType.NETWORK,
                            message = "Network error while contacting Chess.com. Check your connection and try again."
                        )
                    }
                    return@withLock ChessComResult.Error(
                        type = ChessComErrorType.NETWORK,
                        message = outcome.throwable.message ?: "Unable to load Chess.com games."
                    )
                }

                is HttpCallOutcome.Response -> {
                    when (outcome.code) {
                        in 200..299 -> return@withLock ChessComResult.Success(outcome.body)
                        404 -> return@withLock ChessComResult.Error(
                            type = ChessComErrorType.NOT_FOUND,
                            message = "Chess.com user \"$username\" was not found.",
                            httpStatus = 404
                        )
                        429 -> {
                            if (attempt < maxRateLimitRetries) {
                                val waitMs = resolveRetryDelayMs(attempt, outcome.retryAfterHeader)
                                delayFn(waitMs)
                            } else {
                                return@withLock ChessComResult.Error(
                                    type = ChessComErrorType.RATE_LIMITED,
                                    message = "Chess.com is rate-limiting requests right now. Please wait a moment and retry.",
                                    httpStatus = 429
                                )
                            }
                        }
                        in 500..599 -> return@withLock ChessComResult.Error(
                            type = ChessComErrorType.SERVER,
                            message = "Chess.com returned a temporary server error (${outcome.code}). Please try again.",
                            httpStatus = outcome.code
                        )
                        else -> return@withLock ChessComResult.Error(
                            type = ChessComErrorType.SERVER,
                            message = "Unexpected response from Chess.com (HTTP ${outcome.code}).",
                            httpStatus = outcome.code
                        )
                    }
                }
            }
        }

        ChessComResult.Error(
            type = ChessComErrorType.RATE_LIMITED,
            message = "Chess.com rate limit reached. Please try again shortly.",
            httpStatus = 429
        )
    }

    private fun resolveRetryDelayMs(attempt: Int, retryAfterHeader: String?): Long {
        val headerSeconds = retryAfterHeader?.trim()?.toLongOrNull()
        val expMs = (baseBackoffMs * (1L shl attempt)).coerceAtMost(MAX_RETRY_DELAY_MS)
        return if (headerSeconds != null && headerSeconds > 0L) {
            (headerSeconds * 1000L).coerceAtMost(MAX_RETRY_DELAY_MS)
        } else {
            expMs
        }
    }

    internal fun parseArchivesJson(rawJson: String): ChessComResult<List<ChessComArchiveMonth>> {
        return runCatching {
            val root = JSONObject(rawJson)
            val arr = root.optJSONArray("archives")
                ?: return@runCatching ChessComResult.Success(emptyList())
            val seen = HashSet<String>()
            val months = buildList {
                for (i in 0 until arr.length()) {
                    val archiveUrl = arr.optString(i, "").trim()
                    if (archiveUrl.isEmpty()) continue
                    val match = ARCHIVE_PATH_REGEX.matchEntire(archiveUrl) ?: continue
                    val year = match.groupValues[1].toIntOrNull() ?: continue
                    val month = match.groupValues[2].toIntOrNull() ?: continue
                    if (month !in 1..12) continue
                    val entry = ChessComArchiveMonth(
                        year = year,
                        month = month,
                        archiveUrl = archiveUrl
                    )
                    if (seen.add(entry.key)) {
                        add(entry)
                    }
                }
            }.sortedDescending()
            ChessComResult.Success(months)
        }.getOrElse {
            ChessComResult.Error(
                type = ChessComErrorType.PARSE,
                message = "Could not read Chess.com archive list."
            )
        }
    }

    internal fun parseMonthGamesJson(
        rawJson: String,
        normalizedUsername: String
    ): ChessComResult<List<ChessComRemoteGame>> {
        return runCatching {
            val root = JSONObject(rawJson)
            val arr = root.optJSONArray("games")
                ?: return@runCatching ChessComResult.Success(emptyList())
            val games = buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val pgn = obj.optString("pgn", "").trim()
                    if (pgn.isEmpty()) continue

                    val url = obj.optString("url", "").trim()
                    val endTimeSec = obj.optLong("end_time", 0L).coerceAtLeast(0L)
                    val timeClass = obj.optString("time_class", "").trim().takeIf { it.isNotEmpty() }
                    val timeControl = obj.optString("time_control", "").trim().takeIf { it.isNotEmpty() }
                    val rated = obj.optBoolean("rated", false)
                    val rules = obj.optString("rules", "chess").trim().ifEmpty { "chess" }

                    val whiteObj = obj.optJSONObject("white")
                    val blackObj = obj.optJSONObject("black")
                    val whiteName = whiteObj?.optString("username", "")?.trim()?.ifEmpty { "White" } ?: "White"
                    val blackName = blackObj?.optString("username", "")?.trim()?.ifEmpty { "Black" } ?: "Black"
                    val whiteRating = whiteObj?.optInt("rating", 0)?.takeIf { it > 0 }
                    val blackRating = blackObj?.optInt("rating", 0)?.takeIf { it > 0 }
                    val whiteResult = whiteObj?.optString("result", "")?.trim()?.lowercase(Locale.US).orEmpty()
                    val blackResult = blackObj?.optString("result", "")?.trim()?.lowercase(Locale.US).orEmpty()

                    val resultToken = resolveResultToken(whiteResult, blackResult, pgn)
                    val playerColor = when {
                        whiteName.equals(normalizedUsername, ignoreCase = true) &&
                            !blackName.equals(normalizedUsername, ignoreCase = true) -> "WHITE"
                        blackName.equals(normalizedUsername, ignoreCase = true) &&
                            !whiteName.equals(normalizedUsername, ignoreCase = true) -> "BLACK"
                        else -> null
                    }

                    add(
                        ChessComRemoteGame(
                            url = url,
                            pgn = pgn,
                            pgnHashId = SavedGamesStore.computeId(pgn, 0),
                            whiteUsername = whiteName,
                            blackUsername = blackName,
                            whiteRating = whiteRating,
                            blackRating = blackRating,
                            resultToken = resultToken,
                            endTimeSec = endTimeSec,
                            datePlayedMs = endTimeSec * 1000L,
                            timeClass = timeClass,
                            timeControl = timeControl,
                            rated = rated,
                            rules = rules,
                            playerColor = playerColor
                        )
                    )
                }
            }.sortedByDescending { it.endTimeSec }

            ChessComResult.Success(games)
        }.getOrElse {
            ChessComResult.Error(
                type = ChessComErrorType.PARSE,
                message = "Could not parse Chess.com games for this month."
            )
        }
    }

    private fun resolveResultToken(
        whiteResult: String,
        blackResult: String,
        pgn: String
    ): String {
        return when {
            whiteResult == "win" -> "1-0"
            blackResult == "win" -> "0-1"
            whiteResult in DRAW_RESULTS || blackResult in DRAW_RESULTS -> "1/2-1/2"
            else -> {
                val pgnMatch = PGN_RESULT_REGEX.find(pgn)?.groupValues?.getOrNull(1)?.trim()
                pgnMatch?.takeIf { it.isNotEmpty() } ?: "*"
            }
        }
    }

    private sealed interface HttpCallOutcome {
        data class Response(
            val code: Int,
            val body: String,
            val retryAfterHeader: String?
        ) : HttpCallOutcome

        data class Failure(val throwable: Throwable) : HttpCallOutcome
    }
}
