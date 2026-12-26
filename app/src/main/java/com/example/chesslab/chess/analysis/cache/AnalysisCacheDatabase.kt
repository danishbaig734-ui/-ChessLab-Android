package com.example.chesslab.chess.analysis.cache

import androidx.room.Database
import androidx.room.RoomDatabase

@Database(
    entities = [PositionEvalEntity::class, MoveClassificationEntity::class],
    version = 1,
    exportSchema = false
)
abstract class AnalysisCacheDatabase : RoomDatabase() {
    abstract fun analysisCacheDao(): AnalysisCacheDao
}
