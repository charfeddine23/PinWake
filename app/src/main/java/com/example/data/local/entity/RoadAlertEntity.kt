package com.example.data.local.entity

import androidx.room.Entity
import androidx.room.PrimaryKey

enum class RoadAlertType {
    TRAFFIC,
    POLICE,
    ACCIDENT,
    ROADWORK,
    HAZARD
}

@Entity(tableName = "road_alerts")
data class RoadAlertEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val type: RoadAlertType,
    val latitude: Double,
    val longitude: Double,
    val note: String = "",
    val createdAt: Long = System.currentTimeMillis(),
    val expiresAt: Long = System.currentTimeMillis() + DEFAULT_TTL_MS
) {
    companion object {
        const val DEFAULT_TTL_MS = 6L * 60L * 60L * 1000L
    }
}
