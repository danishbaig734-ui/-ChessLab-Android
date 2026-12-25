package com.example.chesslab.chess.analysis

import android.content.Context
import android.content.res.AssetManager
import com.example.chesslab.chess.model.Move
import com.example.chesslab.chess.model.PieceColor
import com.example.chesslab.chess.model.PieceType
import com.example.chesslab.chess.model.Position
import com.example.chesslab.chess.model.Square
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
 * Offline ECO opening book backed by the Lichess `chess-openings` dataset (`assets/openings/a.tsv`–`e.tsv`).
 *
 * - Loaded at most once off the main thread via [initialize] (`Dispatchers.IO`).
 * - Indexes normalized 4-field EPD/FEN keys (`placement side castling enPassant`, ignoring move clocks)
 *   as well as a 3-field transposition fallback when no legal en-passant capture exists.
 */
object OpeningBook {

    private val DEFAULT_ASSET_FILES = listOf(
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
        val bookPositionsKey4: Set<String>,
        val bookPositionsKey3: Set<String>,
        val transitionsByKey4: Map<String, Set<String>>,
        val transitionsByKey3: Map<String, Set<String>>
    )

    private val initMutex = Mutex()
    private val loadLock = Any()

    @Volatile
    private var index: BookIndex? = null

    val isLoaded: Boolean
        get() = index != null

    val entryCount: Int
        get() = index?.entriesByKey4?.size ?: 0

    /**
     * Loads the opening book from Android `assets/openings/` once, safely on [ioDispatcher].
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
        val assetPaths = runCatching {
            assetManager.list("openings")
                ?.filter { it.endsWith(".tsv") }
                ?.sorted()
                ?.map { "openings/$it" }
                ?.takeIf { it.isNotEmpty() }
        }.getOrNull() ?: DEFAULT_ASSET_FILES

        val streams = assetPaths.mapNotNull { path ->
            runCatching { assetManager.open(path) }.getOrNull()
        }
        try {
            loadFromStreams(streams)
        } finally {
            streams.forEach { runCatching { it.close() } }
        }
    }

    /**
     * Builds the in-memory lookup tables from Lichess `chess-openings` TSV streams
     * (`eco\tname\tpgn` or `eco\tname\tpgn\tuci\tepd`).
     */
    fun loadFromStreams(streams: List<InputStream>) {
        synchronized(loadLock) {
            val entriesByKey4 = HashMap<String, OpeningInfo>(4096)
            val entriesByKey3 = HashMap<String, OpeningInfo>(4096)
            val bookPositionsKey4 = HashSet<String>(8192)
            val bookPositionsKey3 = HashSet<String>(8192)
            val transitionsByKey4 = HashMap<String, HashSet<String>>(4096)
            val transitionsByKey3 = HashMap<String, HashSet<String>>(4096)

            val sanTransitionCache = HashMap<String, Pair<Position, String>>(8192)
            val legalMoveCache = HashMap<String, List<Move>>(8192)

            val startPos = Position.STARTING
            val startKey4 = startPos.repetitionKey()
            val startKey3 = key3Of(startKey4)
            bookPositionsKey4.add(startKey4)
            bookPositionsKey3.add(startKey3)

            for (stream in streams) {
                BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { reader ->
                    while (true) {
                        val rawLine = reader.readLine() ?: break
                        val line = rawLine.trim()
                        if (line.isEmpty() || line.startsWith("eco\t")) continue
                        val cols = line.split('\t')
                        if (cols.size < 3) continue
                        val eco = cols[0].trim()
                        val name = cols[1].trim()
                        val pgn = cols[2].trim()
                        if (eco.isEmpty() || name.isEmpty() || pgn.isEmpty()) continue

                        var currPos = startPos
                        var currKey4 = startKey4
                        var currKey3 = startKey3
                        var currNoLegalEp = true
                        var validLine = true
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

                            val (nextPos, moveUci) = transition
                            transitionsByKey4.getOrPut(currKey4) { HashSet(4) }.add(moveUci)
                            if (currNoLegalEp) {
                                transitionsByKey3.getOrPut(currKey3) { HashSet(4) }.add(moveUci)
                            }

                            currPos = nextPos
                            currKey4 = currPos.repetitionKey()
                            currKey3 = key3Of(currKey4)
                            currNoLegalEp = currPos.enPassantSquare == null || !hasLegalEnPassantCapture(currPos, legalMoveCache)

                            bookPositionsKey4.add(currKey4)
                            if (currNoLegalEp) {
                                bookPositionsKey3.add(currKey3)
                            }
                            plies++
                        }

                        if (plies == 0) {
                            validLine = false
                        }
                        if (validLine) {
                            val info = OpeningInfo(eco = eco, name = name, pgn = pgn)
                            entriesByKey4[currKey4] = info
                            if (currNoLegalEp) {
                                entriesByKey3.putIfAbsent(currKey3, info)
                            }
                        }
                    }
                }
            }

            index = BookIndex(
                entriesByKey4 = entriesByKey4,
                entriesByKey3 = entriesByKey3,
                bookPositionsKey4 = bookPositionsKey4,
                bookPositionsKey3 = bookPositionsKey3,
                transitionsByKey4 = transitionsByKey4,
                transitionsByKey3 = transitionsByKey3
            )
        }
    }

    /**
     * Looks up an opening by FEN or EPD string (ignoring halfmove/fullmove clocks) and supports
     * transposition matching via board placement + side + castling + en passant.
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
     * Looks up an opening for [position], handling move-clock invariance and transpositions.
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
     * Returns `true` if playing [moveUci] from [fenBefore] follows or transposes into a book position.
     */
    fun isBookMove(fenBefore: String, moveUci: String): Boolean {
        if (index == null) return false
        val posBefore = FenCodec.decode(fenBefore).getOrNull() ?: return false
        return isBookMove(posBefore, moveUci)
    }

    /**
     * Returns `true` if playing [moveUci] from [positionBefore] follows or transposes into a book position.
     */
    fun isBookMove(positionBefore: Position, moveUci: String): Boolean {
        val idx = index ?: return false
        val uci = moveUci.trim().lowercase()
        if (uci.length < 4) return false

        val key4Before = positionBefore.repetitionKey()
        if (idx.transitionsByKey4[key4Before]?.contains(uci) == true) {
            return true
        }
        if (positionBefore.enPassantSquare == null || !hasLegalEnPassantCapture(positionBefore)) {
            if (idx.transitionsByKey3[key3Of(key4Before)]?.contains(uci) == true) {
                return true
            }
        }

        val from = Square.parse(uci.substring(0, 2)) ?: return false
        val to = Square.parse(uci.substring(2, 4)) ?: return false
        val promo = if (uci.length >= 5) PieceType.fromFenChar(uci[4]) else null
        val legal = ChessRules.findLegalMove(positionBefore, from, to, promo) ?: return false
        val posAfter = MoveGenerator.applyMoveUnchecked(positionBefore, legal)
        val key4After = posAfter.repetitionKey()
        if (key4After in idx.bookPositionsKey4) {
            return true
        }
        if (posAfter.enPassantSquare == null || !hasLegalEnPassantCapture(posAfter)) {
            if (key3Of(key4After) in idx.bookPositionsKey3) {
                return true
            }
        }
        return false
    }

    internal fun clearForTesting() {
        synchronized(loadLock) {
            index = null
        }
    }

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
