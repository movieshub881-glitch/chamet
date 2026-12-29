package com.chamet.autologger.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [RaceRoundEntity::class, AiBrainStateEntity::class],
    version = 5,
    exportSchema = false
)
@TypeConverters(RaceTypeConverters::class)
abstract class AppDatabase : RoomDatabase() {

    abstract fun raceRoundDao(): RaceRoundDao
    abstract fun aiBrainDao(): AiBrainDao

    companion object {
        @Volatile
        private var INSTANCE: AppDatabase? = null

        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `ai_brain_state` (
                        `id` INTEGER NOT NULL,
                        `exactWeight` REAL NOT NULL,
                        `slotWeight` REAL NOT NULL,
                        `trackWeight` REAL NOT NULL,
                        `h2hWeight` REAL NOT NULL,
                        `formWeight` REAL NOT NULL,
                        `posWeight` REAL NOT NULL,
                        `evaluatedCount` INTEGER NOT NULL,
                        `correctCount` INTEGER NOT NULL,
                        `currentStreak` INTEGER NOT NULL,
                        `bestStreak` INTEGER NOT NULL,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent()
                )
            }
        }

        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE `race_rounds` ADD COLUMN `predictionDetails` TEXT NOT NULL DEFAULT ''"
                )
                db.execSQL(
                    "ALTER TABLE `race_rounds` ADD COLUMN `hitMissStatus` TEXT NOT NULL DEFAULT 'N/A'"
                )
            }
        }

        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE `race_rounds` ADD COLUMN `councilAgreement` TEXT NOT NULL DEFAULT ''"
                )
                db.execSQL(
                    "ALTER TABLE `race_rounds` ADD COLUMN `councilSummary` TEXT NOT NULL DEFAULT ''"
                )
                db.execSQL(
                    "ALTER TABLE `race_rounds` ADD COLUMN `memberOutcomes` TEXT NOT NULL DEFAULT ''"
                )
            }
        }

        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE `ai_brain_state` ADD COLUMN `modelStatsJson` TEXT NOT NULL DEFAULT ''"
                )
            }
        }

        fun getInstance(context: Context): AppDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    "chamet_auto_logger.db"
                )
                    .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5)
                    .fallbackToDestructiveMigration()
                    .build()
                    .also { INSTANCE = it }
            }
        }
    }
}
