package com.example.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import com.example.data.local.entity.FavoriteCategory
import com.example.data.local.entity.GeoAlarmEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface GeoAlarmDao {

    @Query("SELECT * FROM geo_alarms ORDER BY isActive DESC, updatedAt DESC LIMIT 500")
    fun observeAllAlarms(): Flow<List<GeoAlarmEntity>>

    @Query("SELECT * FROM geo_alarms WHERE isActive = 1 ORDER BY updatedAt DESC LIMIT 200")
    fun observeActiveAlarms(): Flow<List<GeoAlarmEntity>>

    @Query("SELECT * FROM geo_alarms WHERE isFavorite = 1 ORDER BY updatedAt DESC LIMIT 300")
    fun observeFavorites(): Flow<List<GeoAlarmEntity>>

    @Query("SELECT * FROM geo_alarms ORDER BY isActive DESC, updatedAt DESC LIMIT 500")
    suspend fun getAllAlarmsOnce(): List<GeoAlarmEntity>

    @Query("SELECT * FROM geo_alarms WHERE isActive = 1 LIMIT 200")
    suspend fun getActiveAlarmsOnce(): List<GeoAlarmEntity>

    @Query("SELECT * FROM geo_alarms WHERE id = :id LIMIT 1")
    suspend fun getAlarmById(id: Long): GeoAlarmEntity?

    @Query("SELECT * FROM geo_alarms WHERE favoriteCategory = :category AND isFavorite = 1 LIMIT 1")
    suspend fun getFavoriteByCategory(category: FavoriteCategory): GeoAlarmEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAlarm(alarm: GeoAlarmEntity): Long

    @Update
    suspend fun updateAlarm(alarm: GeoAlarmEntity)

    @Transaction
    suspend fun applyBatchImport(toUpdate: List<GeoAlarmEntity>, toInsert: List<GeoAlarmEntity>) {
        toUpdate.forEach { updateAlarm(it) }
        toInsert.forEach { insertAlarm(it) }
    }

    @Transaction
    suspend fun saveAlarmAtomic(alarm: GeoAlarmEntity, isCanonicalSlot: Boolean, now: Long): Long {
        if (isCanonicalSlot) {
            val conflicting = getFavoriteByCategory(alarm.favoriteCategory)
            if (conflicting != null && conflicting.id != alarm.id) {
                updateAlarm(
                    conflicting.copy(
                        favoriteCategory = FavoriteCategory.CUSTOM,
                        updatedAt = now
                    )
                )
            }
        }
        return if (alarm.id == 0L) {
            insertAlarm(alarm.copy(createdAt = now, updatedAt = now))
        } else {
            val previous = getAlarmById(alarm.id)
            val geometryChanged = previous != null && (
                kotlin.math.abs(previous.latitude - alarm.latitude) > 1e-6 ||
                    kotlin.math.abs(previous.longitude - alarm.longitude) > 1e-6 ||
                    previous.radiusMeters != alarm.radiusMeters
                )
            updateAlarm(
                alarm.copy(
                    lastDistanceMeters = if (geometryChanged) null else alarm.lastDistanceMeters,
                    snoozedUntilMs = if (geometryChanged) 0L else alarm.snoozedUntilMs,
                    updatedAt = now
                )
            )
            alarm.id
        }
    }

    @Transaction
    suspend fun upsertQuickAssignedAtomic(
        isCanonicalSlot: Boolean,
        category: FavoriteCategory,
        candidate: GeoAlarmEntity,
        now: Long
    ): Long {
        val existing = if (isCanonicalSlot) getFavoriteByCategory(category) else null
        return if (existing != null) {
            updateAlarm(
                existing.copy(
                    title = candidate.title,
                    address = candidate.address,
                    latitude = candidate.latitude,
                    longitude = candidate.longitude,
                    radiusMeters = candidate.radiusMeters,
                    isActive = candidate.isActive,
                    isFavorite = true,
                    favoriteCategory = category,
                    vibrateEnabled = candidate.vibrateEnabled,
                    ringtoneUri = candidate.ringtoneUri ?: existing.ringtoneUri,
                    ringtoneTitle = candidate.ringtoneTitle ?: existing.ringtoneTitle,
                    note = candidate.note.ifBlank { existing.note },
                    customListName = candidate.customListName.ifBlank { existing.customListName },
                    customIconKey = candidate.customIconKey.ifBlank { existing.customIconKey },
                    lastDistanceMeters = null,
                    snoozedUntilMs = 0L,
                    updatedAt = now
                )
            )
            existing.id
        } else {
            insertAlarm(candidate.copy(createdAt = now, updatedAt = now))
        }
    }

    @Query("UPDATE geo_alarms SET isActive = :active, lastDistanceMeters = :lastDistance, updatedAt = :updatedAt WHERE id = :id")
    suspend fun setAlarmActive(
        id: Long,
        active: Boolean,
        lastDistance: Float? = null,
        updatedAt: Long = System.currentTimeMillis()
    )

    @Query("UPDATE geo_alarms SET radiusMeters = :radiusMeters, isActive = 1, snoozedUntilMs = :snoozedUntilMs, updatedAt = :updatedAt WHERE id = :id")
    suspend fun applySnooze(
        id: Long,
        radiusMeters: Int,
        snoozedUntilMs: Long,
        updatedAt: Long = System.currentTimeMillis()
    )

    @Query("UPDATE geo_alarms SET lastDistanceMeters = :distanceMeters WHERE id = :id")
    suspend fun updateLastDistance(
        id: Long,
        distanceMeters: Float?
    )

    @Query("UPDATE geo_alarms SET isActive = 0, lastDistanceMeters = NULL, updatedAt = :updatedAt WHERE isActive = 1")
    suspend fun deactivateAll(updatedAt: Long = System.currentTimeMillis())

    @Query("DELETE FROM geo_alarms WHERE id = :id")
    suspend fun deleteAlarmById(id: Long)
}
