package com.example.chesslab.chess.analysis

import android.content.Context
import android.content.res.AssetManager
import com.example.chesslab.chess.model.Move
import com.example.chesslab.chess.model.PieceColor
import com.example.chesslab.chess.model.PieceType
import com.example.chesslab.chess.model.Position
import com.example.chesslab.chess.rules.ChessRules
import com.example.chesslab.chess.rules.FenCodec
import com.example.chesslab.chess.rules.MoveGenerator
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader

/**
 * Opening metadata returned by [OpeningBook.lookup].
 */
data class OpeningInfo(
    val eco: String,
    val name: String,
    val pgn: String
)

/**
 * Per-move master-game statistics loaded from `assets/openings/book_freq.tsv`.
 */
data class BookMoveStat(
    val uci: String,
    val count: Int,
    val whiteScore: Double
)

/**
 * Aggregated master-game statistics for a normalized position.
 */
data class BookPositionStats(
    val totalGames: Int,
    val moves: List<BookMoveStat>
)

/**
 * Offline opening lookup backed by two separate CC0 datasets:
 *
 * 1. **Popularity-filtered book moves (`isBookMove`)**: `assets/openings/book_freq.tsv`,
 *    derived from the Lichess Masters Opening Explorer (CC0-1.0, ~3M OTB master games) with
 *    exact per-FEN total game counts, per-move counts, and average White score.
 * 2. **Opening names & ECO codes (`lookup`)**: Lichess `chess-openings` (`assets/openings/a.tsv`–`e.tsv`).
 *    Used strictly for display labels — **never** used to decide [isBookMove].
 */
object OpeningBook {

    // -------------------------------------------------------------------------
    // Tunable popularity-filtering thresholds for BOOK move classification
    // -------------------------------------------------------------------------

    /** Only moves played on or before this 1-based ply (half-move) may be tagged BOOK. */
    const val BOOK_MAX_PLY = 14

    /**
     * Maximum 1-based popularity rank (sorted by raw game count descending) eligible for BOOK.
     * Set to 8 so sound mainstream replies such as the English (1.c4, #4), Caro-Kann (1.e4 c6, #4),
     * Pirc (#5), Modern (#6), Scandinavian (1.e4 d5, #7 at ~1.8%), and Alekhine (#8) qualify when
     * they also clear [BOOK_MIN_FREQUENCY_SHARE]. Tighten to 3 if you only want top-3 moves.
     */
    const val BOOK_MAX_TOP_MOVES = 8

    /** Minimum share of all games at the position (`moveCount / totalGames`) required for BOOK. */
    const val BOOK_MIN_FREQUENCY_SHARE = 0.01 // 1.0%

    /** Minimum total games at the parent position so sparse sidelines never become BOOK. */
    const val BOOK_MIN_POSITION_GAMES = 500

    /** Minimum raw game count for the played move itself to guard against tiny-sample noise. */
    const val BOOK_MIN_MOVE_GAMES = 50

    /**
     * Maximum average score drop (0.0..1.0 scale, mover perspective) relative to the #1 most
     * frequent move at the same position. Prevents clearly losing traps/blunders from being BOOK.
     */
    const val BOOK_MAX_AVG_SCORE_LOSS = 0.12

    // -------------------------------------------------------------------------
    // Asset paths
    // -------------------------------------------------------------------------

    const val FREQUENCY_ASSET_PATH = "openings/book_freq.tsv"

    private val DEFAULT_NAME_ASSET_FILES = listOf(
        "openings/a.tsv",
        "openings/b.tsv",
        "openings/c.tsv",
        "openings/d.tsv",
        "openings/e.tsv"
    )

    private val WHITESPACE_REGEX = Regex("\\s+")
    private val MOVE_NUMBER_ONLY_REGEX = Regex("^\\d+\\.+$")
    private val LEADING_MOVE_NUMBER_REGEX = Regex("^\\d+\\.+")

    private class BookIndex(
        val entriesByKey4: Map<String, OpeningInfo>,
        val entriesByKey3: Map<String, OpeningInfo>,
        val freqByKey4: Map<String, BookPositionStats>,
        val freqByKey3: Map<String, BookPositionStats>
    )

    private val initMutex = Mutex()
    private val loadLock = Any()

    @Volatile
    private var index: BookIndex? = null

    val isLoaded: Boolean
        get() = index != null

    /** Number of named ECO opening positions indexed from `chess-openings`. */
    val entryCount: Int
        get() = index?.entriesByKey4?.size ?: 0

    /** Number of positions indexed in the popularity-filtered frequency book. */
    val frequencyPositionCount: Int
        get() = index?.freqByKey4?.size ?: 0

    /**
     * Loads both the opening-name TSVs and the frequency book from Android `assets/openings/` once,
     * safely on [ioDispatcher].
     */
    suspend fun initialize(
        context: Context,
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO
    ) {
        if (index != null) return
        withContext(ioDispatcher) {
            initMutex.withLock {
                if (index == null) {
                    loadFromAssets(context.applicationContext.assets)
                }
            }
        }
    }

    /**
     * Synchronous loader from [AssetManager], primarily for background threads and Robolectric tests.
     */
    fun loadFromAssets(assetManager: AssetManager) {
        if (index != null) return
        val nameAssetPaths = runCatching {
            assetManager.list("openings")
                ?.filter { it.endsWith(".tsv") && it != "book_freq.tsv" }
                ?.sorted()
                ?.map { "openings/$it" }
                ?.takeIf { it.isNotEmpty() }
        }.getOrNull() ?: DEFAULT_NAME_ASSET_FILES

        val nameStreams = nameAssetPaths.mapNotNull { path ->
            runCatching { assetManager.open(path) }.getOrNull()
        }
        val freqStream = runCatching { assetManager.open(FREQUENCY_ASSET_PATH) }.getOrNull()
        try {
            loadAllFromStreams(
                openingNameStreams = nameStreams,
                frequencyStream = freqStream
            )
        } finally {
            nameStreams.forEach { runCatching { it.close() } }
            runCatching { freqStream?.close() }
        }
    }

    /**
     * Builds the opening-name lookup tables from Lichess `chess-openings` TSV streams
     * (`eco\tname\tpgn`). Does **not** populate book-move detection data; preserves any
     * already-loaded frequency book.
     */
    fun loadFromStreams(streams: List<InputStream>) {
        synchronized(loadLock) {
            val (entriesByKey4, entriesByKey3) = parseOpeningNames(streams)
            val existing = index
            index = BookIndex(
                entriesByKey4 = entriesByKey4,
                entriesByKey3 = entriesByKey3,
                freqByKey4 = existing?.freqByKey4 ?: emptyMap(),
                freqByKey3 = existing?.freqByKey3 ?: emptyMap()
            )
        }
    }

    /**
     * Loads or replaces the frequency book from a `book_freq.tsv` stream while preserving any
     * already-loaded opening-name entries.
     */
    fun loadFrequencyFromStream(stream: InputStream) {
        synchronized(loadLock) {
            val (freqByKey4, freqByKey3) = parseFrequencyBook(stream)
            val existing = index
            index = BookIndex(
                entriesByKey4 = existing?.entriesByKey4 ?: emptyMap(),
                entriesByKey3 = existing?.entriesByKey3 ?: emptyMap(),
                freqByKey4 = freqByKey4,
                freqByKey3 = freqByKey3
            )
        }
    }

    /**
     * Atomically builds both the opening-name tables and the popularity-filtered frequency tables.
     */
    fun loadAllFromStreams(
        openingNameStreams: List<InputStream>,
        frequencyStream: InputStream?
    ) {
        synchronized(loadLock) {
            val (entriesByKey4, entriesByKey3) = parseOpeningNames(openingNameStreams)
            val (freqByKey4, freqByKey3) = if (frequencyStream != null) {
                parseFrequencyBook(frequencyStream)
            } else {
                emptyMap<String, BookPositionStats>() to emptyMap()
            }
            index = BookIndex(
                entriesByKey4 = entriesByKey4,
                entriesByKey3 = entriesByKey3,
                freqByKey4 = freqByKey4,
                freqByKey3 = freqByKey3
            )
        }
    }

    private fun parseOpeningNames(
        streams: List<InputStream>
    ): Pair<Map<String, OpeningInfo>, Map<String, OpeningInfo>> {
        val entriesByKey4 = HashMap<String, OpeningInfo>(4096)
        val entriesByKey3 = HashMap<String, OpeningInfo>(4096)
        val sanTransitionCache = HashMap<String, Pair<Position, String>>(8192)
        val legalMoveCache = HashMap<String, List<Move>>(8192)

        val startPos = Position.STARTING
        val startKey4 = startPos.repetitionKey()

        for (stream in streams) {
            BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { reader ->
                while (true) {
                    val rawLine = reader.readLine() ?: break
                    val line = rawLine.trim()
                    if (line.isEmpty() || line.startsWith("#") || line.startsWith("eco\t")) continue
                    val cols = line.split('\t')
                    if (cols.size < 3) continue
                    val eco = cols[0].trim()
                    val name = cols[1].trim()
                    val pgn = cols[2].trim()
                    if (eco.isEmpty() || name.isEmpty() || pgn.isEmpty()) continue

                    var currPos = startPos
                    var currKey4 = startKey4
                    var currKey3 = key3Of(startKey4)
                    var currNoLegalEp = true
                    var plies = 0

                    val tokens = pgn.split(WHITESPACE_REGEX)
                    for (rawTok in tokens) {
                        if (rawTok.isEmpty() || MOVE_NUMBER_ONLY_REGEX.matches(rawTok)) continue
                        val san = rawTok.replace(LEADING_MOVE_NUMBER_REGEX, "")
                        if (san.isEmpty()) continue

                        val cacheKey = "$currKey4|$san"
                        val transition = sanTransitionCache[cacheKey] ?: run {
                            val legal = legalMoveCache.getOrPut(currKey4) {
                                MoveGenerator.generateLegalMoves(currPos)
                            }
                            val parsed = ChessRules.parseSan(currPos, san).getOrNull() ?: break
                            val matched = legal.firstOrNull {
                                it.from == parsed.from && it.to == parsed.to && it.promotion == parsed.promotion
                            } ?: parsed
                            val nextPos = MoveGenerator.applyMoveUnchecked(currPos, matched)
                            val created = nextPos to matched.uci.lowercase()
                            sanTransitionCache[cacheKey] = created
                            created
                        }

                        currPos = transition.first
                        currKey4 = currPos.repetitionKey()
                        currKey3 = key3Of(currKey4)
                        currNoLegalEp = currPos.enPassantSquare == null || !hasLegalEnPassantCapture(currPos, legalMoveCache)
                        plies++
                    }

                    if (plies > 0) {
                        val info = OpeningInfo(eco = eco, name = name, pgn = pgn)
                        entriesByKey4[currKey4] = info
                        if (currNoLegalEp) {
                            entriesByKey3.putIfAbsent(currKey3, info)
                        }
                    }
                }
            }
        }
        return entriesByKey4 to entriesByKey3
    }

    private fun parseFrequencyBook(
        stream: InputStream
    ): Pair<Map<String, BookPositionStats>, Map<String, BookPositionStats>> {
        val freqByKey4 = HashMap<String, BookPositionStats>(1024)
        val freqByKey3 = HashMap<String, BookPositionStats>(1024)

        BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { reader ->
            while (true) {
                val rawLine = reader.readLine() ?: break
                val line = rawLine.trim()
                if (line.isEmpty() || line.startsWith("#")) continue
                val cols = line.split('\t')
                if (cols.size < 3) continue

                val key4 = cols[0].trim()
                val keyParts = key4.split(' ')
                if (keyParts.size < 4) continue
                val totalGames = cols[1].trim().toIntOrNull() ?: continue
                if (totalGames <= 0) continue

                val moveEntries = cols[2].trim()
                if (moveEntries.isEmpty()) continue
                val parsedMoves = ArrayList<BookMoveStat>(12)
                for (tok in moveEntries.split(',')) {
                    val fields = tok.split(':')
                    if (fields.size < 2) continue
                    val uci = fields[0].trim().lowercase()
                    val count = fields[1].trim().toIntOrNull() ?: continue
                    val whiteScore = fields.getOrNull(2)?.trim()?.toDoubleOrNull() ?: 0.5
                    if (uci.length >= 4 && count > 0) {
                        parsedMoves.add(BookMoveStat(uci = uci, count = count, whiteScore = whiteScore))
                    }
                }
                if (parsedMoves.isEmpty()) continue
                parsedMoves.sortByDescending { it.count }

                val stats = BookPositionStats(totalGames = totalGames, moves = parsedMoves)
                freqByKey4[key4] = stats

                val key3 = key3Of(key4)
                val epField = keyParts[3]
                if (epField == "-") {
                    freqByKey3.putIfAbsent(key3, stats)
                } else {
                    val decoded = FenCodec.decode(key4).getOrNull()
                    if (decoded != null && !hasLegalEnPassantCapture(decoded)) {
                        freqByKey3.putIfAbsent(key3, stats)
                    }
                }
            }
        }
        return freqByKey4 to freqByKey3
    }

    /**
     * Looks up an opening name/ECO by FEN or EPD string (ignoring halfmove/fullmove clocks).
     * Always resolves from the `chess-openings` dataset and is unaffected by popularity filtering.
     */
    fun lookup(fen: String): OpeningInfo? {
        val idx = index ?: return null
        val parts = fen.trim().split(WHITESPACE_REGEX)
        if (parts.size < 4) return null
        val key4 = "${parts[0]} ${parts[1]} ${parts[2]} ${parts[3]}"
        idx.entriesByKey4[key4]?.let { return it }

        val key3 = "${parts[0]} ${parts[1]} ${parts[2]}"
        if (parts[3] == "-") {
            return idx.entriesByKey3[key3]
        }
        val decoded = FenCodec.decode(key4).getOrNull()
        if (decoded != null && !hasLegalEnPassantCapture(decoded)) {
            return idx.entriesByKey3[key3]
        }
        return null
    }

    /**
     * Looks up an opening name/ECO for [position], handling move-clock invariance and transpositions.
     * Always resolves from the `chess-openings` dataset and is unaffected by popularity filtering.
     */
    fun lookup(position: Position): OpeningInfo? {
        val idx = index ?: return null
        val key4 = position.repetitionKey()
        idx.entriesByKey4[key4]?.let { return it }
        if (position.enPassantSquare == null || !hasLegalEnPassantCapture(position)) {
            return idx.entriesByKey3[key3Of(key4)]
        }
        return null
    }

    /**
     * Returns raw master-game frequency statistics for [position], or `null` if absent.
     */
    fun getPositionStats(position: Position): BookPositionStats? {
        val idx = index ?: return null
        val key4 = position.repetitionKey()
        idx.freqByKey4[key4]?.let { return it }
        if (position.enPassantSquare == null || !hasLegalEnPassantCapture(position)) {
            return idx.freqByKey3[key3Of(key4)]
        }
        return null
    }

    /**
     * Returns `true` only when [moveUci] from [fenBefore] exists in the frequency book **and** passes
     * the popularity and score-loss thresholds (`BOOK_MAX_PLY`, `BOOK_MAX_TOP_MOVES`,
     * `BOOK_MIN_FREQUENCY_SHARE`, `BOOK_MIN_POSITION_GAMES`, `BOOK_MIN_MOVE_GAMES`,
     * `BOOK_MAX_AVG_SCORE_LOSS`).
     */
    fun isBookMove(fenBefore: String, moveUci: String, plyNumber: Int? = null): Boolean {
        if (index == null) return false
        val posBefore = FenCodec.decode(fenBefore).getOrNull() ?: return false
        return isBookMove(posBefore, moveUci, plyNumber)
    }

    /**
     * Returns `true` only when [moveUci] from [positionBefore] exists in the frequency book **and**
     * passes the popularity and score-loss thresholds.
     */
    fun isBookMove(positionBefore: Position, moveUci: String, plyNumber: Int? = null): Boolean {
        if (index == null) return false
        if (plyNumber != null && plyNumber > BOOK_MAX_PLY) return false

        val uci = moveUci.trim().lowercase()
        if (uci.length < 4) return false

        val stats = getPositionStats(positionBefore) ?: return false
        if (stats.totalGames < BOOK_MIN_POSITION_GAMES || stats.moves.isEmpty()) return false

        val moveIdx = stats.moves.indexOfFirst { it.uci == uci }
        if (moveIdx < 0) return false

        val rank = moveIdx + 1
        val moveStat = stats.moves[moveIdx]
        val share = moveStat.count.toDouble() / stats.totalGames.toDouble()

        if (rank > BOOK_MAX_TOP_MOVES) return false
        if (moveStat.count < BOOK_MIN_MOVE_GAMES) return false
        if (share < BOOK_MIN_FREQUENCY_SHARE) return false

        // Filter out clearly losing moves compared to the #1 most frequent move at this position.
        val side = positionBefore.sideToMove
        val topMoveScore = moverScore(stats.moves[0].whiteScore, side)
        val playedMoveScore = moverScore(moveStat.whiteScore, side)
        if (topMoveScore - playedMoveScore > BOOK_MAX_AVG_SCORE_LOSS) return false

        return true
    }

    internal fun clearForTesting() {
        synchronized(loadLock) {
            index = null
        }
    }

    private fun moverScore(whiteScore: Double, sideToMove: PieceColor): Double =
        if (sideToMove == PieceColor.WHITE) whiteScore else 1.0 - whiteScore

    private fun key3Of(key4: String): String {
        val lastSpace = key4.lastIndexOf(' ')
        return if (lastSpace > 0) key4.substring(0, lastSpace) else key4
    }

    private fun hasLegalEnPassantCapture(
        position: Position,
        legalMoveCache: MutableMap<String, List<Move>>? = null
    ): Boolean {
        val ep = position.enPassantSquare ?: return false
        val mover = position.sideToMove
        val pawnRank = if (mover == PieceColor.WHITE) ep.rank - 1 else ep.rank + 1
        if (pawnRank !in 0..7) return false
        val hasAdjacentOwnPawn = listOf(ep.file - 1, ep.file + 1).any { f ->
            f in 0..7 && position.pieceAt(f, pawnRank)?.let {
                it.color == mover && it.type == PieceType.PAWN
            } == true
        }
        if (!hasAdjacentOwnPawn) return false
        val legal = if (legalMoveCache != null) {
            legalMoveCache.getOrPut(position.repetitionKey()) { MoveGenerator.generateLegalMoves(position) }
        } else {
            ChessRules.legalMoves(position)
        }
        return legal.any { it.isEnPassant }
    }
}
