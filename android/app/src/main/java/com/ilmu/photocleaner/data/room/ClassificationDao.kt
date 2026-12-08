package com.ilmu.photocleaner.data.room

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert

/**
 * DAO for the classification cache. Upserts are keyed on
 * `(photoId, modelVersion)`; loads are always filtered by model version.
 */
@Dao
interface ClassificationDao {
    /** Inserts or replaces [rows] keyed on `(photoId, modelVersion)`. */
    @Upsert
    suspend fun upsertAll(rows: List<ClassificationEntity>)

    /** All cached rows for [v]. */
    @Query("SELECT * FROM classifications WHERE modelVersion = :v")
    suspend fun loadAll(v: Int): List<ClassificationEntity>

    /** Drops rows from every model version other than [v]. */
    @Query("DELETE FROM classifications WHERE modelVersion != :v")
    suspend fun purgeOtherVersions(v: Int)
}
