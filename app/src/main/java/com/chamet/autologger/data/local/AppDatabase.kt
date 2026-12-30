package com.chamet.autologger.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.chamet.autologger.domain.model.SpeedMatrix

@Database(
    entities = [
        RaceRoundEntity::class,
        AiBrainStateEntity::class,
        SpeedMatrixEntity::class,
        Lucky28RoundEntity::class,
        Lucky28BrainStateEntity::class
    ],
    version = 8,
    exportSchema = false
)
@TypeConverters(RaceTypeConverters::class)
abstract class AppDatabase : RoomDatabase() {

    abstract fun raceRoundDao(): RaceRoundDao
    abstract fun aiBrainDao(): AiBrainDao
    abstract fun speedMatrixDao(): SpeedMatrixDao
    abstract fun lucky28Dao(): Lucky28Dao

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

        val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `speed_matrix` (
                        `trackType` TEXT NOT NULL,
                        `vehicleType` TEXT NOT NULL,
                        `speed` REAL NOT NULL,
                        PRIMARY KEY(`trackType`, `vehicleType`)
                    )
                    """.trimIndent()
                )
                seedDefaultSpeedMatrix(db)
            }
        }

        val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE `race_rounds` ADD COLUMN `segmentPercentagesJson` TEXT NOT NULL DEFAULT ''"
                )
                db.execSQL(
                    "ALTER TABLE `race_rounds` ADD COLUMN `predictedHiddenTracksJson` TEXT NOT NULL DEFAULT ''"
                )
                db.execSQL(
                    "ALTER TABLE `race_rounds` ADD COLUMN `hiddenTrackHit` INTEGER"
                )
                db.execSQL(
                    "ALTER TABLE `race_rounds` ADD COLUMN `speedSignal` TEXT NOT NULL DEFAULT ''"
                )
                db.execSQL(
                    "ALTER TABLE `race_rounds` ADD COLUMN `effectiveSpeedDetails` TEXT NOT NULL DEFAULT ''"
                )
                db.execSQL(
                    "ALTER TABLE `race_rounds` ADD COLUMN `oddsJson` TEXT NOT NULL DEFAULT ''"
                )
                db.execSQL(
                    "ALTER TABLE `ai_brain_state` ADD COLUMN `step3CalibrationJson` TEXT NOT NULL DEFAULT ''"
                )
            }
        }

        val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `lucky28_rounds` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `timestampMillis` INTEGER NOT NULL,
                        `formattedTimestamp` TEXT NOT NULL,
                        `digit1` INTEGER,
                        `digit2` INTEGER,
                        `digit3` INTEGER,
                        `winnerSum` INTEGER NOT NULL,
                        `sideTag` TEXT NOT NULL,
                        `parityTag` TEXT NOT NULL,
                        `poolDiamonds` INTEGER,
                        `playerCount` INTEGER,
                        `redExcludedJson` TEXT NOT NULL DEFAULT '',
                        `predictedTop8Json` TEXT NOT NULL DEFAULT '',
                        `predictedDetails` TEXT NOT NULL DEFAULT '',
                        `hitMissStatus` TEXT NOT NULL DEFAULT 'N/A',
                        `wasWinnerInRedList` INTEGER NOT NULL DEFAULT 0
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_lucky28_rounds_timestampMillis` ON `lucky28_rounds` (`timestampMillis`)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_lucky28_rounds_winnerSum` ON `lucky28_rounds` (`winnerSum`)"
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `lucky28_brain_state` (
                        `id` INTEGER NOT NULL,
                        `dicePriorWeight` REAL NOT NULL,
                        `barSweetSpotWeight` REAL NOT NULL,
                        `sideEdgeWeight` REAL NOT NULL,
                        `parityEdgeWeight` REAL NOT NULL,
                        `lowYellowWeight` REAL NOT NULL,
                        `historyNeighborWeight` REAL NOT NULL,
                        `evaluatedCount` INTEGER NOT NULL,
                        `top8HitCount` INTEGER NOT NULL,
                        `top1HitCount` INTEGER NOT NULL,
                        `currentStreak` INTEGER NOT NULL,
                        `bestStreak` INTEGER NOT NULL,
                        `redAvoidedSuccessCount` INTEGER NOT NULL,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent()
                )
            }
        }

        private val DEFAULT_SEED_CALLBACK = object : Callback() {
            override fun onCreate(db: SupportSQLiteDatabase) {
                super.onCreate(db)
                seedDefaultSpeedMatrix(db)
            }
        }

        private fun seedDefaultSpeedMatrix(db: SupportSQLiteDatabase) {
            for (cell in SpeedMatrix.DEFAULT.toEntries()) {
                db.execSQL(
                    "INSERT OR IGNORE INTO `speed_matrix` (`trackType`, `vehicleType`, `speed`) VALUES (?, ?, ?)",
                    arrayOf<Any>(cell.trackType.name, cell.vehicleType.name, cell.speed)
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
                    .addMigrations(
                        MIGRATION_1_2,
                        MIGRATION_2_3,
                        MIGRATION_3_4,
                        MIGRATION_4_5,
                        MIGRATION_5_6,
                        MIGRATION_6_7,
                        MIGRATION_7_8
                    )
                    .addCallback(DEFAULT_SEED_CALLBACK)
                    .fallbackToDestructiveMigration()
                    .build()
                    .also { INSTANCE = it }
            }
        }
    }
}
