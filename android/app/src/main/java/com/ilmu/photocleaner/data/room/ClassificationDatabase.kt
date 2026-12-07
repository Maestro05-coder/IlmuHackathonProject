package com.ilmu.photocleaner.data.room

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

/**
 * Room database for the classification cache. Single table
 * ([ClassificationEntity]); version 1.
 *
 * `fallbackToDestructiveMigration` is a pre-release posture: the cache is
 * fully regenerable from a re-scan, so dropping rows on a schema change is
 * cheaper than carrying migrations before release. Revisit before 1.0.
 */
@Database(entities = [ClassificationEntity::class], version = 1)
abstract class ClassificationDatabase : RoomDatabase() {
    /** DAO for the classification cache table. */
    abstract fun classificationDao(): ClassificationDao

    companion object {
        /**
         * Builds the database against the application context so it outlives
         * any single screen.
         */
        fun build(context: Context): ClassificationDatabase =
            Room.databaseBuilder(
                context.applicationContext,
                ClassificationDatabase::class.java,
                "classifications.db",
            )
                .fallbackToDestructiveMigration()
                .build()
    }
}
