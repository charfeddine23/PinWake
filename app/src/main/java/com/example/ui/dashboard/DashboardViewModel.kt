package com.example.ui.dashboard

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.data.local.entity.FavoriteCategory
import com.example.data.local.entity.GeoAlarmEntity
import com.example.data.local.entity.RoadAlertEntity
import com.example.data.local.entity.RoadAlertType
import com.example.data.local.entity.TripHistoryEntity
import com.example.data.repository.PinWakeRepository
import com.example.data.repository.TrackingTelemetry
import com.example.util.ApkUpdateManager
import com.example.util.AppUpdateInfo
import com.example.util.BackupManager
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.io.File

data class DashboardUiState(
    val alarms: List<GeoAlarmEntity> = emptyList(),
    val recentTrips: List<TripHistoryEntity> = emptyList(),
    val telemetry: TrackingTelemetry = TrackingTelemetry(),
    val homeFavorite: GeoAlarmEntity? = null,
    val workFavorite: GeoAlarmEntity? = null,
    val stationFavorite: GeoAlarmEntity? = null,
    val roadAlerts: List<RoadAlertEntity> = emptyList()
) {
    val activeCount: Int get() = alarms.count { it.isActive }
}

data class UpdateUiState(
    val isChecking: Boolean = false,
    val availableUpdate: AppUpdateInfo? = null,
    val isDownloading: Boolean = false,
    val downloadPercent: Int = 0,
    val downloadedMb: Double = 0.0,
    val totalMb: Double = 0.0,
    val downloadedApkFile: File? = null,
    val errorMessage: String? = null
)

sealed class UpdateCheckEvent {
    data object UpToDate : UpdateCheckEvent()
    data class UpdateFound(val version: String) : UpdateCheckEvent()
    data object Failed : UpdateCheckEvent()
}

data class BackupImportOutcome(
    val importedCount: Int,
    val restoredPreAlertMeters: Int?,
    val hasAnyActiveAlarms: Boolean
)

class DashboardViewModel(
    private val repository: PinWakeRepository,
    private val apkUpdateManager: ApkUpdateManager
) : ViewModel() {

    val uiState: StateFlow<DashboardUiState> = combine(
        repository.allAlarms,
        repository.recentTrips,
        repository.trackingStateManager.telemetry,
        repository.activeRoadAlerts
    ) { alarms, trips, telemetry, alerts ->
        DashboardUiState(
            alarms = alarms,
            recentTrips = trips,
            telemetry = telemetry,
            homeFavorite = alarms.firstOrNull {
                it.isFavorite && it.favoriteCategory == FavoriteCategory.HOME
            },
            workFavorite = alarms.firstOrNull {
                it.isFavorite && it.favoriteCategory == FavoriteCategory.WORK
            },
            stationFavorite = alarms.firstOrNull {
                it.isFavorite && it.favoriteCategory == FavoriteCategory.STATION
            },
            roadAlerts = alerts
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = DashboardUiState()
    )

    val updateState: StateFlow<UpdateUiState> = apkUpdateManager.updateState

    val updateEvent: StateFlow<UpdateCheckEvent?> = apkUpdateManager.updateEvent

    init {
        checkForUpdates(manual = false)
    }

    fun checkForUpdates(manual: Boolean) {
        apkUpdateManager.ensureCheckedAndAutoDownload(manual = manual)
    }

    fun consumeUpdateEvent() {
        apkUpdateManager.consumeUpdateEvent()
    }

    fun startInAppDownload(onReadyToInstall: (File) -> Unit) {
        apkUpdateManager.startInAppDownload(onReadyToInstall = onReadyToInstall)
    }

    fun setAlarmActive(alarm: GeoAlarmEntity, active: Boolean, onDone: (Boolean) -> Unit) {
        viewModelScope.launch {
            repository.setAlarmActive(alarm.id, active, alarm.lastDistanceMeters)
            val hasAnyActive = repository.getActiveAlarmsOnce().isNotEmpty()
            onDone(hasAnyActive)
        }
    }

    fun deleteAlarm(alarmId: Long, onDone: (Boolean) -> Unit) {
        viewModelScope.launch {
            repository.deleteAlarm(alarmId)
            val hasAnyActive = repository.getActiveAlarmsOnce().isNotEmpty()
            if (!hasAnyActive) {
                repository.trackingStateManager.resetToStandby()
            }
            onDone(hasAnyActive)
        }
    }

    fun restoreAlarm(alarm: GeoAlarmEntity, onDone: (Boolean) -> Unit) {
        viewModelScope.launch {
            repository.restoreAlarm(alarm)
            val hasAnyActive = repository.getActiveAlarmsOnce().isNotEmpty()
            onDone(hasAnyActive)
        }
    }

    fun duplicateAlarm(alarm: GeoAlarmEntity, onDone: (GeoAlarmEntity) -> Unit) {
        viewModelScope.launch {
            val created = repository.duplicateAlarm(alarm)
            onDone(created)
        }
    }

    fun updateAlarmInline(alarm: GeoAlarmEntity, onDone: (Boolean) -> Unit) {
        viewModelScope.launch {
            repository.saveAlarm(alarm)
            val hasAnyActive = repository.getActiveAlarmsOnce().isNotEmpty()
            if (!hasAnyActive) {
                repository.trackingStateManager.resetToStandby()
            }
            onDone(hasAnyActive)
        }
    }

    fun saveFavoriteFromTrip(trip: TripHistoryEntity, onDone: () -> Unit) {
        viewModelScope.launch {
            repository.saveFavoriteFromTrip(trip)
            onDone()
        }
    }

    fun deleteTrip(tripId: Long, onDone: () -> Unit = {}) {
        viewModelScope.launch {
            repository.deleteTrip(tripId)
            onDone()
        }
    }

    fun restoreTrip(trip: TripHistoryEntity, onDone: () -> Unit = {}) {
        viewModelScope.launch {
            repository.restoreTrip(trip)
            onDone()
        }
    }

    fun deactivateAllAlarms(onDone: () -> Unit = {}) {
        viewModelScope.launch {
            val active = repository.getActiveAlarmsOnce()
            active.forEach { alarm ->
                repository.recordTripOutcome(alarm, com.example.data.local.entity.TripOutcome.CANCELLED)
            }
            repository.deactivateAllAlarms()
            onDone()
        }
    }

    fun replayTrip(trip: TripHistoryEntity, onDone: (GeoAlarmEntity, Boolean) -> Unit) {
        viewModelScope.launch {
            val rearmed = repository.replayTrip(trip)
            val hasAnyActive = repository.getActiveAlarmsOnce().isNotEmpty()
            onDone(rearmed, hasAnyActive)
        }
    }

    fun prepareTripNavigationAlarm(
        trip: TripHistoryEntity,
        radiusMeters: Int,
        vibrateEnabled: Boolean,
        ringtoneUri: String?,
        ringtoneTitle: String?,
        onReady: (GeoAlarmEntity) -> Unit
    ) {
        viewModelScope.launch {
            val existing = if (trip.alarmId > 0L) repository.getAlarmById(trip.alarmId) else null
            val alarm = if (existing != null) {
                val updated = existing.copy(
                    radiusMeters = radiusMeters.coerceIn(5, 20000),
                    isActive = true,
                    vibrateEnabled = vibrateEnabled,
                    ringtoneUri = ringtoneUri ?: existing.ringtoneUri,
                    ringtoneTitle = ringtoneTitle ?: existing.ringtoneTitle,
                    lastDistanceMeters = null,
                    snoozedUntilMs = 0L
                )
                repository.saveAlarm(updated)
                repository.getAlarmById(existing.id) ?: updated
            } else {
                val created = GeoAlarmEntity(
                    title = trip.alarmTitle.ifBlank { trip.address }.take(120),
                    address = trip.address.ifBlank { trip.alarmTitle }.take(240),
                    latitude = trip.latitude,
                    longitude = trip.longitude,
                    radiusMeters = radiusMeters.coerceIn(5, 20000),
                    isActive = true,
                    isFavorite = false,
                    favoriteCategory = FavoriteCategory.NONE,
                    vibrateEnabled = vibrateEnabled,
                    ringtoneUri = ringtoneUri,
                    ringtoneTitle = ringtoneTitle
                )
                val newId = repository.saveAlarm(created)
                repository.getAlarmById(newId) ?: created.copy(id = newId)
            }
            onReady(alarm)
        }
    }

    fun exportBackupJson(preAlertMeters: Int, onReady: (count: Int, json: String) -> Unit) {
        viewModelScope.launch {
            val alarms = repository.getAllAlarmsOnce()
            val json = BackupManager.serializeToJson(alarms, preAlertMeters)
            onReady(alarms.size, json)
        }
    }

    fun importBackupJson(
        rawJson: String,
        onResult: (Result<BackupImportOutcome>) -> Unit
    ) {
        viewModelScope.launch {
            val parsedResult = BackupManager.parseFromJson(rawJson)
            parsedResult.onSuccess { payload ->
                val count = repository.importBackupAlarms(payload.alarms)
                val hasAnyActive = repository.getActiveAlarmsOnce().isNotEmpty()
                onResult(
                    Result.success(
                        BackupImportOutcome(
                            importedCount = count,
                            restoredPreAlertMeters = payload.preAlertMeters,
                            hasAnyActiveAlarms = hasAnyActive
                        )
                    )
                )
            }.onFailure { err ->
                onResult(Result.failure(err))
            }
        }
    }

    fun clearHistory() {
        viewModelScope.launch {
            repository.clearHistory()
        }
    }

    fun reverseGeocodeCoordinate(
        latitude: Double,
        longitude: Double,
        languageCode: String,
        onResult: (suggestedTitle: String, resolvedAddress: String) -> Unit
    ) {
        viewModelScope.launch {
            val result = repository.reverseGeocode(latitude, longitude, languageCode)
            result.onSuccess { place ->
                val title = place.shortTitle()
                val address = place.compactAddress().ifBlank { title }
                onResult(title, address)
            }.onFailure {
                onResult("", "")
            }
        }
    }

    fun saveQuickAssignedLocation(
        category: FavoriteCategory,
        title: String,
        address: String,
        latitude: Double,
        longitude: Double,
        radiusMeters: Int,
        isActive: Boolean,
        vibrateEnabled: Boolean = true,
        ringtoneUri: String? = null,
        ringtoneTitle: String? = null,
        onDone: (savedId: Long, hasAnyActive: Boolean) -> Unit
    ) {
        viewModelScope.launch {
            val savedId = repository.saveQuickAssignedLocation(
                category = category,
                title = title,
                address = address,
                latitude = latitude,
                longitude = longitude,
                radiusMeters = radiusMeters,
                isActive = isActive,
                vibrateEnabled = vibrateEnabled,
                ringtoneUri = ringtoneUri,
                ringtoneTitle = ringtoneTitle
            )
            val hasAnyActive = repository.getActiveAlarmsOnce().isNotEmpty()
            if (!hasAnyActive) {
                repository.trackingStateManager.resetToStandby()
            }
            onDone(savedId, hasAnyActive)
        }
    }

    fun reportRoadAlert(
        type: RoadAlertType,
        latitude: Double,
        longitude: Double,
        note: String = "",
        onDone: (Long) -> Unit = {}
    ) {
        viewModelScope.launch {
            val id = repository.reportRoadAlert(type, latitude, longitude, note)
            onDone(id)
        }
    }

    fun dismissRoadAlert(id: Long) {
        viewModelScope.launch {
            repository.dismissRoadAlert(id)
        }
    }

    class Factory(
        private val repository: PinWakeRepository,
        private val apkUpdateManager: ApkUpdateManager
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return DashboardViewModel(repository, apkUpdateManager) as T
        }
    }
}
