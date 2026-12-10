package com.example.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.example.data.local.entity.RoadAlertEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface RoadAlertDao {

    @Query("SELECT * FROM road_alerts WHERE expiresAt > :nowMs ORDER BY createdAt DESC LIMIT 60")
    fun observeActiveAlerts(nowMs: Long = System.currentTimeMillis()): Flow<List<RoadAlertEntity>>

    @Query("SELECT * FROM road_alerts WHERE expiresAt > :nowMs ORDER BY createdAt DESC LIMIT 60")
    suspend fun getActiveAlertsOnce(nowMs: Long = System.currentTimeMillis()): List<RoadAlertEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAlert(alert: RoadAlertEntity): Long

    @Query("DELETE FROM road_alerts WHERE id = :id")
    suspend fun deleteAlertById(id: Long)

    @Query("DELETE FROM road_alerts WHERE expiresAt <= :nowMs")
    suspend fun pruneExpired(nowMs: Long)
}
