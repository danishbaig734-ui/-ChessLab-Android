package com.example.chesslab.chess.analysis.cache

import android.content.Context
import androidx.room.Room
import com.example.chesslab.chess.analysis.EngineScore
import com.example.chesslab.chess.analysis.MoveClassification
import com.example.chesslab.chess.analysis.PrincipalVariation
import com.example.chesslab.chess.analysis.stockfish.StockfishEngineConfig
import com.example.chesslab.chess.model.Position
import com.example.chesslab.chess.rules.FenCodec
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.NumberFormat
import java.util.Locale

/**
 * Persistent on-disk analysis cache stored under `filesDir/analysis/` (Room + SQLite).
 *
 * - Never uses `cacheDir`; survives app restart, process death, and app updates.
 * - Normalizes positions without halfmove/fullmove counters so transpositions hit.
 * - Reuses cached entries whose depth >= requested depth for matching skill/MultiPV/movetime.
 * - Enforces bounded LRU eviction at [maxPositionEntries] / [maxClassificationEntries] / [maxDiskBytes].
 */
class AnalysisCache internal constructor(
    private val db: AnalysisCacheDatabase,
    private val dbFile: File?,
    internal var ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val maxPositionEntries: Int = DEFAULT_MAX_POSITIONS,
    private val maxClassificationEntries: Int = DEFAULT_MAX_CLASSIFICATIONS,
    private val maxDiskBytes: Long = DEFAULT_MAX_DISK_BYTES,
    private val clock: () -> Long = { System.currentTimeMillis() }
) {
    private val dao: AnalysisCacheDao = db.analysisCacheDao()
    private val writeMutex = Mutex()
    private var writesSinceEvictionCheck = 0

    private val _stats = MutableStateFlow(AnalysisCacheStats())
    val stats: StateFlow<AnalysisCacheStats> = _stats.asStateFlow()

    companion object {
        const val DEFAULT_MAX_POSITIONS = 20_000
        const val DEFAULT_MAX_CLASSIFICATIONS = 20_000
        const val DEFAULT_MAX_DISK_BYTES = 10L * 1024L * 1024L // 10 MB
        private const val EVICTION_CHECK_INTERVAL = 25
        private const val EVICT_TARGET_RATIO = 0.90
        private const val CP_CLAMP = 10_000

        private val instances = java.util.concurrent.ConcurrentHashMap<String, AnalysisCache>()

        fun getInstance(context: Context): AnalysisCache {
            val appContext = context.applicationContext
            val key = appContext.filesDir.absolutePath
            instances[key]?.let { return it }
            return synchronized(this) {
                instances[key] ?: createDiskBacked(appContext).also { instances[key] = it }
            }
        }

        private fun createDiskBacked(appContext: Context): AnalysisCache {
            val dir = File(appContext.filesDir, "analysis").apply { mkdirs() }
            val dbFile = File(dir, "analysis_cache.db")
            val builder = Room.databaseBuilder(
                appContext,
                AnalysisCacheDatabase::class.java,
                dbFile.absolutePath
            )
            if (android.os.Build.FINGERPRINT.equals("robolectric", ignoreCase = true)) {
                builder.allowMainThreadQueries()
                    .setQueryExecutor(Runnable::run)
                    .setTransactionExecutor(Runnable::run)
            }
            return AnalysisCache(db = builder.build(), dbFile = dbFile)
        }

        internal fun createForTesting(
            dbFile: File,
            context: Context,
            ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
            maxPositionEntries: Int = DEFAULT_MAX_POSITIONS,
            maxClassificationEntries: Int = DEFAULT_MAX_CLASSIFICATIONS,
            maxDiskBytes: Long = DEFAULT_MAX_DISK_BYTES,
            clock: () -> Long = { System.currentTimeMillis() }
        ): AnalysisCache {
            dbFile.parentFile?.mkdirs()
            val db = Room.databaseBuilder(
                context.applicationContext,
                AnalysisCacheDatabase::class.java,
                dbFile.absolutePath
            )
                .allowMainThreadQueries()
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .build()
            return AnalysisCache(
                db = db,
                dbFile = dbFile,
                ioDispatcher = ioDispatcher,
                maxPositionEntries = maxPositionEntries,
                maxClassificationEntries = maxClassificationEntries,
                maxDiskBytes = maxDiskBytes,
                clock = clock
            )
        }

        fun formatStatsSummary(stats: AnalysisCacheStats): String {
            val nf = NumberFormat.getIntegerInstance(Locale.US)
            val countText = "${nf.format(stats.positionCount)} position${if (stats.positionCount == 1) "" else "s"}"
            val sizeText = when {
                stats.sizeBytes >= 1024L * 1024L ->
                    String.format(Locale.US, "%.1f MB", stats.sizeBytes / (1024.0 * 1024.0))
                else -> "${(stats.sizeBytes / 1024L).coerceAtLeast(if (stats.isEmpty) 0L else 1L)} KB"
            }
            return "$sizeText, $countText"
        }
    }

    suspend fun refreshStats(): AnalysisCacheStats = withContext(ioDispatcher) {
        val posCount = dao.countPositionEvals()
        val classCount = dao.countMoveClassifications()
        val bytes = computeDiskSizeBytes()
        val snapshot = AnalysisCacheStats(
            positionCount = posCount,
            classificationCount = classCount,
            sizeBytes = bytes
        )
        _stats.value = snapshot
        snapshot
    }

    suspend fun getPositionEval(
        position: Position,
        config: StockfishEngineConfig,
        minMultiPv: Int = config.clampedMultiPv.coerceAtLeast(2)
    ): CachedPositionEval? = withContext(ioDispatcher) {
        val normKey = FenCodec.toNormalizedPositionKey(position)
        val moveTimeKey = config.clampedMoveTimeMs ?: -1L
        val minDepth = if (moveTimeKey >= 0L) 0 else config.clampedDepth

        val entity = dao.findPositionEval(
            normalizedPos = normKey,
            skillLevel = config.clampedSkillLevel,
            minMultiPv = minMultiPv,
            moveTimeMs = moveTimeKey,
            minDepth = minDepth
        ) ?: return@withContext null

        val now = clock()
        runCatching {
            dao.touchPositionEval(
                normalizedPos = entity.normalizedPos,
                depth = entity.depth,
                multiPv = entity.multiPv,
                skillLevel = entity.skillLevel,
                moveTimeMs = entity.moveTimeMs,
                accessTime = now
            )
        }

        entity.toDomain()
    }

    suspend fun getPositionEvalAnyDepth(
        position: Position,
        config: StockfishEngineConfig,
        minMultiPv: Int = config.clampedMultiPv.coerceAtLeast(2)
    ): CachedPositionEval? = withContext(ioDispatcher) {
        val normKey = FenCodec.toNormalizedPositionKey(position)
        val moveTimeKey = config.clampedMoveTimeMs ?: -1L

        val entity = dao.findPositionEvalAnyDepth(
            normalizedPos = normKey,
            skillLevel = config.clampedSkillLevel,
            minMultiPv = minMultiPv,
            moveTimeMs = moveTimeKey
        ) ?: return@withContext null

        entity.toDomain()
    }

    suspend fun putPositionEval(
        position: Position,
        config: StockfishEngineConfig,
        effectiveDepth: Int,
        multiPv: Int,
        scoreWhitePov: EngineScore,
        bestMoveUci: String?,
        principalVariations: List<PrincipalVariation>
    ) = withContext(ioDispatcher) {
        val normKey = FenCodec.toNormalizedPositionKey(position)
        val now = clock()
        val moveTimeKey = config.clampedMoveTimeMs ?: -1L
        val (kind, rawVal, clampedCp, mateMoves) = when (scoreWhitePov) {
            is EngineScore.Centipawns -> {
                val clamped = scoreWhitePov.cp.coerceIn(-CP_CLAMP, CP_CLAMP)
                Quad("CP", clamped, clamped, null)
            }
            is EngineScore.MateIn -> {
                Quad("MATE", scoreWhitePov.moves, null, scoreWhitePov.moves)
            }
        }
        val entity = PositionEvalEntity(
            normalizedPos = normKey,
            depth = effectiveDepth.coerceAtLeast(0),
            multiPv = multiPv.coerceAtLeast(1),
            skillLevel = config.clampedSkillLevel,
            moveTimeMs = moveTimeKey,
            whiteCp = clampedCp,
            mateInWhitePov = mateMoves,
            scoreKind = kind,
            scoreValue = rawVal,
            bestMoveUci = bestMoveUci,
            multiPvJson = encodeMultiPvJson(principalVariations),
            createdAt = now,
            lastAccessAt = now
        )
        writeMutex.withLock {
            dao.upsertPositionEval(entity)
            maybeEnforceEvictionLocked()
            updateStatsSnapshotLocked()
        }
    }

    suspend fun getMoveClassification(
        parentPosition: Position,
        moveUci: String,
        config: StockfishEngineConfig,
        minMultiPv: Int = config.clampedMultiPv.coerceAtLeast(2)
    ): CachedMoveClassification? = withContext(ioDispatcher) {
        val parentNorm = FenCodec.toNormalizedPositionKey(parentPosition)
        val moveTimeKey = config.clampedMoveTimeMs ?: -1L
        val minDepth = if (moveTimeKey >= 0L) 0 else config.clampedDepth
        val entity = dao.findMoveClassification(
            parentNormalizedPos = parentNorm,
            moveUci = moveUci.lowercase(Locale.US),
            skillLevel = config.clampedSkillLevel,
            minMultiPv = minMultiPv,
            moveTimeMs = moveTimeKey,
            minDepth = minDepth
        ) ?: return@withContext null

        val now = clock()
        runCatching {
            dao.touchMoveClassification(
                parentNormalizedPos = entity.parentNormalizedPos,
                moveUci = entity.moveUci,
                depth = entity.depth,
                multiPv = entity.multiPv,
                skillLevel = entity.skillLevel,
                moveTimeMs = entity.moveTimeMs,
                accessTime = now
            )
        }

        entity.toDomain()
    }

    suspend fun getMoveClassificationAnyDepth(
        parentPosition: Position,
        moveUci: String,
        config: StockfishEngineConfig,
        minMultiPv: Int = config.clampedMultiPv.coerceAtLeast(2)
    ): CachedMoveClassification? = withContext(ioDispatcher) {
        val parentNorm = FenCodec.toNormalizedPositionKey(parentPosition)
        val moveTimeKey = config.clampedMoveTimeMs ?: -1L
        val entity = dao.findMoveClassificationAnyDepth(
            parentNormalizedPos = parentNorm,
            moveUci = moveUci.lowercase(Locale.US),
            skillLevel = config.clampedSkillLevel,
            minMultiPv = minMultiPv,
            moveTimeMs = moveTimeKey
        ) ?: return@withContext null

        entity.toDomain()
    }

    suspend fun putMoveClassification(
        parentPosition: Position,
        moveUci: String,
        config: StockfishEngineConfig,
        effectiveDepth: Int,
        multiPv: Int,
        classification: MoveClassification,
        wpBefore: Double,
        wpAfter: Double,
        accuracy: Double?,
        whiteCpBefore: Int?,
        whiteCpAfter: Int?,
        scoreAfterWhitePov: EngineScore?,
        bestMoveBeforeUci: String?
    ) = withContext(ioDispatcher) {
        val parentNorm = FenCodec.toNormalizedPositionKey(parentPosition)
        val now = clock()
        val moveTimeKey = config.clampedMoveTimeMs ?: -1L
        val (kind, value) = when (scoreAfterWhitePov) {
            is EngineScore.Centipawns -> "CP" to scoreAfterWhitePov.cp.coerceIn(-CP_CLAMP, CP_CLAMP)
            is EngineScore.MateIn -> "MATE" to scoreAfterWhitePov.moves
            null -> null to 0
        }
        val entity = MoveClassificationEntity(
            parentNormalizedPos = parentNorm,
            moveUci = moveUci.lowercase(Locale.US),
            depth = effectiveDepth.coerceAtLeast(0),
            multiPv = multiPv.coerceAtLeast(1),
            skillLevel = config.clampedSkillLevel,
            moveTimeMs = moveTimeKey,
            label = classification.name,
            wpBefore = wpBefore,
            wpAfter = wpAfter,
            accuracy = accuracy,
            whiteCpBefore = whiteCpBefore,
            whiteCpAfter = whiteCpAfter,
            scoreAfterKind = kind,
            scoreAfterValue = value,
            bestMoveBeforeUci = bestMoveBeforeUci,
            createdAt = now,
            lastAccessAt = now
        )
        writeMutex.withLock {
            dao.upsertMoveClassification(entity)
            maybeEnforceEvictionLocked()
            updateStatsSnapshotLocked()
        }
    }

    suspend fun enforceEvictionNow() = withContext(ioDispatcher) {
        writeMutex.withLock {
            enforceEvictionLocked()
            updateStatsSnapshotLocked()
        }
    }

    suspend fun clearAll() = withContext(ioDispatcher) {
        writeMutex.withLock {
            dao.clearMoveClassifications()
            dao.clearPositionEvals()
            runCatching {
                val sqliteDb = db.openHelper.writableDatabase
                sqliteDb.execSQL("PRAGMA wal_checkpoint(TRUNCATE)")
                sqliteDb.execSQL("VACUUM")
            }
            writesSinceEvictionCheck = 0
            updateStatsSnapshotLocked()
        }
    }

    internal fun closeForTesting() {
        db.close()
    }

    private suspend fun maybeEnforceEvictionLocked() {
        writesSinceEvictionCheck++
        if (writesSinceEvictionCheck >= EVICTION_CHECK_INTERVAL) {
            writesSinceEvictionCheck = 0
            enforceEvictionLocked()
        }
    }

    private suspend fun enforceEvictionLocked() {
        val posCount = dao.countPositionEvals()
        if (posCount > maxPositionEntries) {
            val target = (maxPositionEntries * EVICT_TARGET_RATIO).toInt().coerceAtLeast(1)
            val toDelete = (posCount - target).coerceAtLeast(1)
            dao.deleteOldestPositionEvals(toDelete)
        }

        val classCount = dao.countMoveClassifications()
        if (classCount > maxClassificationEntries) {
            val target = (maxClassificationEntries * EVICT_TARGET_RATIO).toInt().coerceAtLeast(1)
            val toDelete = (classCount - target).coerceAtLeast(1)
            dao.deleteOldestMoveClassifications(toDelete)
        }

        if (maxDiskBytes > 0L && computeDiskSizeBytes() > maxDiskBytes) {
            val pCount = dao.countPositionEvals()
            val cCount = dao.countMoveClassifications()
            if (pCount > 0) {
                dao.deleteOldestPositionEvals((pCount / 10).coerceAtLeast(1))
            }
            if (cCount > 0) {
                dao.deleteOldestMoveClassifications((cCount / 10).coerceAtLeast(1))
            }
            runCatching {
                db.openHelper.writableDatabase.execSQL("PRAGMA wal_checkpoint(TRUNCATE)")
            }
        }
    }

    private suspend fun updateStatsSnapshotLocked() {
        val posCount = dao.countPositionEvals()
        val classCount = dao.countMoveClassifications()
        val bytes = computeDiskSizeBytes()
        _stats.value = AnalysisCacheStats(
            positionCount = posCount,
            classificationCount = classCount,
            sizeBytes = bytes
        )
    }

    private fun computeDiskSizeBytes(): Long {
        val f = dbFile ?: return 0L
        val parent = f.parentFile ?: return if (f.exists()) f.length() else 0L
        val base = f.name
        val main = File(parent, base).let { if (it.exists()) it.length() else 0L }
        val wal = File(parent, "$base-wal").let { if (it.exists()) it.length() else 0L }
        val shm = File(parent, "$base-shm").let { if (it.exists()) it.length() else 0L }
        return main + wal + shm
    }

    private fun PositionEvalEntity.toDomain(): CachedPositionEval {
        val score = when (scoreKind) {
            "MATE" -> EngineScore.MateIn(mateInWhitePov ?: scoreValue)
            else -> EngineScore.Centipawns((whiteCp ?: scoreValue).coerceIn(-CP_CLAMP, CP_CLAMP))
        }
        return CachedPositionEval(
            normalizedPos = normalizedPos,
            depth = depth,
            multiPv = multiPv,
            skillLevel = skillLevel,
            moveTimeMs = if (moveTimeMs >= 0L) moveTimeMs else null,
            scoreWhitePov = score,
            clampedWhiteCp = whiteCp,
            mateInWhitePov = mateInWhitePov,
            bestMoveUci = bestMoveUci,
            principalVariations = decodeMultiPvJson(multiPvJson),
            timestamp = createdAt
        )
    }

    private fun MoveClassificationEntity.toDomain(): CachedMoveClassification? {
        val cls = runCatching { MoveClassification.valueOf(label) }.getOrNull() ?: return null
        val scoreAfter = when (scoreAfterKind) {
            "CP" -> EngineScore.Centipawns(scoreAfterValue.coerceIn(-CP_CLAMP, CP_CLAMP))
            "MATE" -> EngineScore.MateIn(scoreAfterValue)
            else -> null
        }
        return CachedMoveClassification(
            parentNormalizedPos = parentNormalizedPos,
            moveUci = moveUci,
            depth = depth,
            multiPv = multiPv,
            skillLevel = skillLevel,
            moveTimeMs = if (moveTimeMs >= 0L) moveTimeMs else null,
            classification = cls,
            wpBefore = wpBefore,
            wpAfter = wpAfter,
            accuracy = accuracy,
            whiteCpBefore = whiteCpBefore,
            whiteCpAfter = whiteCpAfter,
            scoreAfterWhitePov = scoreAfter,
            bestMoveBeforeUci = bestMoveBeforeUci,
            timestamp = createdAt
        )
    }

    private fun encodeMultiPvJson(pvs: List<PrincipalVariation>): String {
        val arr = JSONArray()
        for (pv in pvs) {
            val obj = JSONObject()
            obj.put("r", pv.rank)
            when (val sc = pv.score) {
                is EngineScore.Centipawns -> {
                    obj.put("k", "CP")
                    obj.put("v", sc.cp.coerceIn(-CP_CLAMP, CP_CLAMP))
                }
                is EngineScore.MateIn -> {
                    obj.put("k", "MATE")
                    obj.put("v", sc.moves)
                }
            }
            val movesArr = JSONArray()
            for (u in pv.uciMoves) movesArr.put(u)
            obj.put("m", movesArr)
            arr.put(obj)
        }
        return arr.toString()
    }

    private fun decodeMultiPvJson(raw: String): List<PrincipalVariation> {
        if (raw.isBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList(arr.length()) {
                for (i in 0 until arr.length()) {
                    val obj = arr.getJSONObject(i)
                    val rank = obj.getInt("r")
                    val kind = obj.optString("k", "CP")
                    val value = obj.optInt("v", 0)
                    val score = if (kind == "MATE") {
                        EngineScore.MateIn(value)
                    } else {
                        EngineScore.Centipawns(value)
                    }
                    val movesArr = obj.optJSONArray("m")
                    val uciMoves = if (movesArr != null) {
                        List(movesArr.length()) { idx -> movesArr.getString(idx) }
                    } else emptyList()
                    add(PrincipalVariation(rank = rank, score = score, uciMoves = uciMoves))
                }
            }
        }.getOrDefault(emptyList())
    }

    private data class Quad(
        val kind: String,
        val rawVal: Int,
        val clampedCp: Int?,
        val mateMoves: Int?
    )
}
