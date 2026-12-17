package com.example.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverter
import androidx.room.TypeConverters
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.example.data.local.dao.GeoAlarmDao
import com.example.data.local.dao.RoadAlertDao
import com.example.data.local.dao.TripHistoryDao
import com.example.data.local.entity.FavoriteCategory
import com.example.data.local.entity.GeoAlarmEntity
import com.example.data.local.entity.RoadAlertEntity
import com.example.data.local.entity.RoadAlertType
import com.example.data.local.entity.TripHistoryEntity
import com.example.data.local.entity.TripOutcome

class PinWakeConverters {
    @TypeConverter
    fun fromFavoriteCategory(value: FavoriteCategory): String = value.name

    @TypeConverter
    fun toFavoriteCategory(value: String): FavoriteCategory =
        runCatching { FavoriteCategory.valueOf(value) }.getOrDefault(FavoriteCategory.NONE)

    @TypeConverter
    fun fromTripOutcome(value: TripOutcome): String = value.name

    @TypeConverter
    fun toTripOutcome(value: String): TripOutcome =
        runCatching { TripOutcome.valueOf(value) }.getOrDefault(TripOutcome.ARRIVED)

    @TypeConverter
    fun fromRoadAlertType(value: RoadAlertType): String = value.name

    @TypeConverter
    fun toRoadAlertType(value: String): RoadAlertType =
        runCatching { RoadAlertType.valueOf(value) }.getOrDefault(RoadAlertType.HAZARD)
}

@Database(
    entities = [GeoAlarmEntity::class, TripHistoryEntity::class, RoadAlertEntity::class],
    version = 4,
    exportSchema = false
)
@TypeConverters(PinWakeConverters::class)
abstract class AppDatabase : RoomDatabase() {
    abstract fun geoAlarmDao(): GeoAlarmDao
    abstract fun tripHistoryDao(): TripHistoryDao
    abstract fun roadAlertDao(): RoadAlertDao

    companion object {
        @Volatile
        private var INSTANCE: AppDatabase? = null

        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE geo_alarms ADD COLUMN ringtoneUri TEXT")
                db.execSQL("ALTER TABLE geo_alarms ADD COLUMN ringtoneTitle TEXT")
            }
        }

        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS road_alerts (
                        id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        type TEXT NOT NULL,
                        latitude REAL NOT NULL,
                        longitude REAL NOT NULL,
                        note TEXT NOT NULL,
                        createdAt INTEGER NOT NULL,
                        expiresAt INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
            }
        }

        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE geo_alarms ADD COLUMN note TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE geo_alarms ADD COLUMN customListName TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE geo_alarms ADD COLUMN customIconKey TEXT NOT NULL DEFAULT ''")
            }
        }

        fun getInstance(context: Context): AppDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    "pin_wake_database.db"
                )
                    .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4)
                    .build()
                    .also { INSTANCE = it }
            }
        }
    }
}
