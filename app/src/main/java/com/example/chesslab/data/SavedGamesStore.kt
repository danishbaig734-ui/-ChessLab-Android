package com.example.chesslab.data

import android.content.Context
import androidx.compose.runtime.Immutable
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

@Immutable
data class SavedGameRecord(
    val id: String,
    val rawPgn: String,
    val selectedGameIndex: Int = 0,
    val white: String = "White",
    val black: String = "Black",
    val result: String = "*",
    val date: String = "",
    val event: String = "",
    val openingName: String? = null,
    val moveCount: Int = 0,
    val totalPlies: Int = 0,
    val analyzedPlies: Int = 0,
    val whiteAccuracy: Double? = null,
    val blackAccuracy: Double? = null,
    val whiteAcpl: Int? = null,
    val blackAcpl: Int? = null,
    val savedAtMs: Long = 0L,
    val lastReviewedAtMs: Long = 0L,
    val boardOutcome: String? = null,
    val manualOutcome: String? = null
) {
    val isFullyAnalyzed: Boolean
        get() = totalPlies > 0 && analyzedPlies >= totalPlies
}

/**
 * Persistent library of imported and previously analyzed PGN games stored under
 * `filesDir/games/saved_games.json` (never `cacheDir`).
 *
 * Kept separate from `AnalysisCacheDatabase` so the Room schema for Stockfish
 * evaluations stays untouched and clearing the engine cache does not delete
 * the user's saved PGN library.
 */
class SavedGamesStore(
    private val file: File,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clock: () -> Long = { System.currentTimeMillis() }
) {
    private val mutex = Mutex()

    companion object {
        private const val MAX_SAVED_GAMES = 200

        fun getInstance(context: Context): SavedGamesStore {
            val dir = File(context.applicationContext.filesDir, "games").apply { mkdirs() }
            return SavedGamesStore(File(dir, "saved_games.json"))
        }

        fun computeId(rawPgn: String, selectedGameIndex: Int): String {
            val normalized = rawPgn.trim().replace(Regex("\\s+"), " ")
            val digest = MessageDigest.getInstance("SHA-256")
                .digest("$selectedGameIndex|$normalized".toByteArray(Charsets.UTF_8))
            return digest.take(12).joinToString("") { "%02x".format(it) }
        }
    }

    suspend fun loadAll(): List<SavedGameRecord> = mutex.withLock {
        withContext(ioDispatcher) {
            readLocked().sortedByDescending { maxOf(it.lastReviewedAtMs, it.savedAtMs) }
        }
    }

    suspend fun upsert(record: SavedGameRecord): List<SavedGameRecord> = mutex.withLock {
        withContext(ioDispatcher) {
            val now = clock()
            val list = readLocked().toMutableList()
            val existingIdx = list.indexOfFirst { it.id == record.id }
            val merged = if (existingIdx >= 0) {
                val prev = list[existingIdx]
                record.copy(
                    savedAtMs = if (prev.savedAtMs > 0L) prev.savedAtMs else now,
                    lastReviewedAtMs = if (record.lastReviewedAtMs > 0L) record.lastReviewedAtMs else now,
                    openingName = record.openingName ?: prev.openingName,
                    whiteAccuracy = record.whiteAccuracy ?: prev.whiteAccuracy,
                    blackAccuracy = record.blackAccuracy ?: prev.blackAccuracy,
                    whiteAcpl = record.whiteAcpl ?: prev.whiteAcpl,
                    blackAcpl = record.blackAcpl ?: prev.blackAcpl,
                    analyzedPlies = maxOf(record.analyzedPlies, prev.analyzedPlies),
                    boardOutcome = record.boardOutcome ?: prev.boardOutcome,
                    manualOutcome = record.manualOutcome ?: prev.manualOutcome
                )
            } else {
                record.copy(
                    savedAtMs = if (record.savedAtMs > 0L) record.savedAtMs else now,
                    lastReviewedAtMs = if (record.lastReviewedAtMs > 0L) record.lastReviewedAtMs else now
                )
            }
            if (existingIdx >= 0) {
                list[existingIdx] = merged
            } else {
                list.add(0, merged)
            }
            val bounded = list
                .sortedByDescending { maxOf(it.lastReviewedAtMs, it.savedAtMs) }
                .take(MAX_SAVED_GAMES)
            writeLocked(bounded)
            bounded
        }
    }

    suspend fun updateManualOutcome(id: String, manualOutcome: String?): List<SavedGameRecord> = mutex.withLock {
        withContext(ioDispatcher) {
            val list = readLocked().toMutableList()
            val idx = list.indexOfFirst { it.id == id }
            if (idx >= 0) {
                list[idx] = list[idx].copy(manualOutcome = manualOutcome)
            }
            val sorted = list.sortedByDescending { maxOf(it.lastReviewedAtMs, it.savedAtMs) }
            writeLocked(sorted)
            sorted
        }
    }

    suspend fun delete(id: String): List<SavedGameRecord> = mutex.withLock {
        withContext(ioDispatcher) {
            val filtered = readLocked()
                .filterNot { it.id == id }
                .sortedByDescending { maxOf(it.lastReviewedAtMs, it.savedAtMs) }
            writeLocked(filtered)
            filtered
        }
    }

    private fun readLocked(): List<SavedGameRecord> {
        if (!file.exists() || !file.isFile) return emptyList()
        return runCatching {
            val text = file.readText(Charsets.UTF_8)
            if (text.isBlank()) return emptyList()
            val arr = JSONArray(text)
            buildList(arr.length()) {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val id = obj.optString("id").takeIf { it.isNotBlank() } ?: continue
                    val rawPgn = obj.optString("rawPgn").takeIf { it.isNotBlank() } ?: continue
                    add(
                        SavedGameRecord(
                            id = id,
                            rawPgn = rawPgn,
                            selectedGameIndex = obj.optInt("selectedGameIndex", 0),
                            white = obj.optString("white", "White").ifBlank { "White" },
                            black = obj.optString("black", "Black").ifBlank { "Black" },
                            result = obj.optString("result", "*").ifBlank { "*" },
                            date = obj.optString("date", ""),
                            event = obj.optString("event", ""),
                            openingName = if (obj.has("openingName") && !obj.isNull("openingName")) obj.optString("openingName", "").takeIf { it.isNotBlank() } else null,
                            moveCount = obj.optInt("moveCount", 0),
                            totalPlies = obj.optInt("totalPlies", 0),
                            analyzedPlies = obj.optInt("analyzedPlies", 0),
                            whiteAccuracy = if (obj.has("whiteAccuracy") && !obj.isNull("whiteAccuracy")) obj.optDouble("whiteAccuracy") else null,
                            blackAccuracy = if (obj.has("blackAccuracy") && !obj.isNull("blackAccuracy")) obj.optDouble("blackAccuracy") else null,
                            whiteAcpl = if (obj.has("whiteAcpl") && !obj.isNull("whiteAcpl")) obj.optInt("whiteAcpl") else null,
                            blackAcpl = if (obj.has("blackAcpl") && !obj.isNull("blackAcpl")) obj.optInt("blackAcpl") else null,
                            savedAtMs = obj.optLong("savedAtMs", 0L),
                            lastReviewedAtMs = obj.optLong("lastReviewedAtMs", 0L),
                            boardOutcome = if (obj.has("boardOutcome") && !obj.isNull("boardOutcome")) obj.optString("boardOutcome", "").takeIf { it.isNotBlank() } else null,
                            manualOutcome = if (obj.has("manualOutcome") && !obj.isNull("manualOutcome")) obj.optString("manualOutcome", "").takeIf { it.isNotBlank() } else null
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun writeLocked(records: List<SavedGameRecord>) {
        file.parentFile?.mkdirs()
        val arr = JSONArray()
        for (rec in records) {
            val obj = JSONObject()
            obj.put("id", rec.id)
            obj.put("rawPgn", rec.rawPgn)
            obj.put("selectedGameIndex", rec.selectedGameIndex)
            obj.put("white", rec.white)
            obj.put("black", rec.black)
            obj.put("result", rec.result)
            obj.put("date", rec.date)
            obj.put("event", rec.event)
            obj.put("openingName", rec.openingName ?: JSONObject.NULL)
            obj.put("moveCount", rec.moveCount)
            obj.put("totalPlies", rec.totalPlies)
            obj.put("analyzedPlies", rec.analyzedPlies)
            obj.put("whiteAccuracy", rec.whiteAccuracy ?: JSONObject.NULL)
            obj.put("blackAccuracy", rec.blackAccuracy ?: JSONObject.NULL)
            obj.put("whiteAcpl", rec.whiteAcpl ?: JSONObject.NULL)
            obj.put("blackAcpl", rec.blackAcpl ?: JSONObject.NULL)
            obj.put("savedAtMs", rec.savedAtMs)
            obj.put("lastReviewedAtMs", rec.lastReviewedAtMs)
            obj.put("boardOutcome", rec.boardOutcome ?: JSONObject.NULL)
            obj.put("manualOutcome", rec.manualOutcome ?: JSONObject.NULL)
            arr.put(obj)
        }
        val tmp = File(file.parentFile, "${file.name}.tmp")
        tmp.writeText(arr.toString(), Charsets.UTF_8)
        if (!tmp.renameTo(file)) {
            file.writeText(arr.toString(), Charsets.UTF_8)
            tmp.delete()
        }
    }
}
