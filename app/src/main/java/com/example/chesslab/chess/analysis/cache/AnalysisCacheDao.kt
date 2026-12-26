package com.example.chesslab.chess.analysis.cache

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query

@Dao
interface AnalysisCacheDao {

    @Query(
        """
        SELECT * FROM position_evaluations
        WHERE normalizedPos = :normalizedPos
          AND skillLevel = :skillLevel
          AND multiPv >= :minMultiPv
          AND moveTimeMs = :moveTimeMs
          AND depth >= :minDepth
        ORDER BY depth DESC, lastAccessAt DESC
        LIMIT 1
        """
    )
    suspend fun findPositionEval(
        normalizedPos: String,
        skillLevel: Int,
        minMultiPv: Int,
        moveTimeMs: Long,
        minDepth: Int
    ): PositionEvalEntity?

    @Query(
        """
        SELECT * FROM position_evaluations
        WHERE normalizedPos = :normalizedPos
          AND skillLevel = :skillLevel
          AND multiPv >= :minMultiPv
          AND moveTimeMs = :moveTimeMs
        ORDER BY depth DESC, lastAccessAt DESC
        LIMIT 1
        """
    )
    suspend fun findPositionEvalAnyDepth(
        normalizedPos: String,
        skillLevel: Int,
        minMultiPv: Int,
        moveTimeMs: Long
    ): PositionEvalEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertPositionEval(entity: PositionEvalEntity)

    @Query(
        """
        UPDATE position_evaluations
        SET lastAccessAt = :accessTime
        WHERE normalizedPos = :normalizedPos
          AND depth = :depth
          AND multiPv = :multiPv
          AND skillLevel = :skillLevel
          AND moveTimeMs = :moveTimeMs
        """
    )
    suspend fun touchPositionEval(
        normalizedPos: String,
        depth: Int,
        multiPv: Int,
        skillLevel: Int,
        moveTimeMs: Long,
        accessTime: Long
    )

    @Query("SELECT COUNT(*) FROM position_evaluations")
    suspend fun countPositionEvals(): Int

    @Query(
        """
        DELETE FROM position_evaluations
        WHERE rowid IN (
            SELECT rowid FROM position_evaluations
            ORDER BY lastAccessAt ASC
            LIMIT :count
        )
        """
    )
    suspend fun deleteOldestPositionEvals(count: Int)

    @Query("DELETE FROM position_evaluations")
    suspend fun clearPositionEvals()

    @Query(
        """
        SELECT * FROM move_classifications
        WHERE parentNormalizedPos = :parentNormalizedPos
          AND moveUci = :moveUci
          AND skillLevel = :skillLevel
          AND multiPv >= :minMultiPv
          AND moveTimeMs = :moveTimeMs
          AND depth >= :minDepth
        ORDER BY depth DESC, lastAccessAt DESC
        LIMIT 1
        """
    )
    suspend fun findMoveClassification(
        parentNormalizedPos: String,
        moveUci: String,
        skillLevel: Int,
        minMultiPv: Int,
        moveTimeMs: Long,
        minDepth: Int
    ): MoveClassificationEntity?

    @Query(
        """
        SELECT * FROM move_classifications
        WHERE parentNormalizedPos = :parentNormalizedPos
          AND moveUci = :moveUci
          AND skillLevel = :skillLevel
          AND multiPv >= :minMultiPv
          AND moveTimeMs = :moveTimeMs
        ORDER BY depth DESC, lastAccessAt DESC
        LIMIT 1
        """
    )
    suspend fun findMoveClassificationAnyDepth(
        parentNormalizedPos: String,
        moveUci: String,
        skillLevel: Int,
        minMultiPv: Int,
        moveTimeMs: Long
    ): MoveClassificationEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertMoveClassification(entity: MoveClassificationEntity)

    @Query(
        """
        UPDATE move_classifications
        SET lastAccessAt = :accessTime
        WHERE parentNormalizedPos = :parentNormalizedPos
          AND moveUci = :moveUci
          AND depth = :depth
          AND multiPv = :multiPv
          AND skillLevel = :skillLevel
          AND moveTimeMs = :moveTimeMs
        """
    )
    suspend fun touchMoveClassification(
        parentNormalizedPos: String,
        moveUci: String,
        depth: Int,
        multiPv: Int,
        skillLevel: Int,
        moveTimeMs: Long,
        accessTime: Long
    )

    @Query("SELECT COUNT(*) FROM move_classifications")
    suspend fun countMoveClassifications(): Int

    @Query(
        """
        DELETE FROM move_classifications
        WHERE rowid IN (
            SELECT rowid FROM move_classifications
            ORDER BY lastAccessAt ASC
            LIMIT :count
        )
        """
    )
    suspend fun deleteOldestMoveClassifications(count: Int)

    @Query("DELETE FROM move_classifications")
    suspend fun clearMoveClassifications()
}
