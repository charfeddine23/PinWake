package com.example.ui.map

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.data.local.entity.FavoriteCategory
import com.example.data.local.entity.GeoAlarmEntity
import com.example.data.remote.dto.NominatimPlaceDto
import com.example.data.repository.PinWakeRepository
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class MapPickerUiState(
    val existingAlarm: GeoAlarmEntity? = null,
    val latitude: Double = 25.2048,
    val longitude: Double = 55.2708,
    val radiusMeters: Int = 500,
    val resolvedAddress: String = "",
    val suggestedTitle: String = "",
    val isResolvingAddress: Boolean = false,
    val isSearching: Boolean = false,
    val searchResults: List<NominatimPlaceDto> = emptyList(),
    val searchError: Boolean = false,
    val selectedCategory: FavoriteCategory = FavoriteCategory.NONE,
    val vibrateEnabled: Boolean = true,
    val ringtoneUri: String? = null,
    val ringtoneTitle: String? = null,
    val note: String = "",
    val customListName: String = "",
    val customIconKey: String = "",
    val activePoiCategoryKey: String? = null,
    val poiMarkers: List<NominatimPlaceDto> = emptyList(),
    val isSearchingPoi: Boolean = false
)

@OptIn(FlowPreview::class)
class MapPickerViewModel(
    private val repository: PinWakeRepository
) : ViewModel() {

    private val _uiState = MutableStateFlow(MapPickerUiState())
    val uiState: StateFlow<MapPickerUiState> = _uiState.asStateFlow()

    val favoriteAlarms: StateFlow<List<GeoAlarmEntity>> = repository.favoriteAlarms.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = emptyList()
    )

    val allMapPins: StateFlow<List<GeoAlarmEntity>> = repository.allAlarms.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = emptyList()
    )

    private val searchQueryFlow = MutableStateFlow("")
    private var currentLanguage = "en"
    private var biasLat: Double? = null
    private var biasLon: Double? = null
    private var reverseJob: Job? = null

    init {
        viewModelScope.launch {
            searchQueryFlow
                .debounce(400L)
                .distinctUntilChanged()
                .collectLatest { query ->
                    if (query.trim().length < 2) {
                        _uiState.value = _uiState.value.copy(
                            isSearching = false,
                            searchResults = emptyList(),
                            searchError = false
                        )
                        return@collectLatest
                    }
                    _uiState.value = _uiState.value.copy(isSearching = true, searchError = false)
                    val refLat = biasLat ?: _uiState.value.latitude
                    val refLon = biasLon ?: _uiState.value.longitude
                    val result = repository.searchPlaces(
                        query = query,
                        languageCode = currentLanguage,
                        biasLat = refLat,
                        biasLon = refLon
                    )
                    _uiState.value = _uiState.value.copy(
                        isSearching = false,
                        searchResults = result.getOrDefault(emptyList()),
                        searchError = result.isFailure
                    )
                }
        }
    }

    fun consumeSearchError() {
        _uiState.value = _uiState.value.copy(searchError = false)
    }

    fun initialize(
        alarmId: Long,
        defaultCategory: FavoriteCategory,
        languageCode: String,
        fallbackLat: Double = 25.2048,
        fallbackLon: Double = 55.2708,
        onReady: (GeoAlarmEntity?) -> Unit
    ) {
        currentLanguage = languageCode
        viewModelScope.launch {
            val existing = if (alarmId > 0L) repository.getAlarmById(alarmId) else null
            if (existing != null) {
                biasLat = existing.latitude
                biasLon = existing.longitude
                _uiState.value = _uiState.value.copy(
                    existingAlarm = existing,
                    latitude = existing.latitude,
                    longitude = existing.longitude,
                    radiusMeters = existing.radiusMeters,
                    resolvedAddress = existing.address,
                    suggestedTitle = existing.title,
                    selectedCategory = existing.favoriteCategory,
                    vibrateEnabled = existing.vibrateEnabled,
                    ringtoneUri = existing.ringtoneUri,
                    ringtoneTitle = existing.ringtoneTitle,
                    note = existing.note,
                    customListName = existing.customListName,
                    customIconKey = existing.customIconKey
                )
            } else {
                biasLat = fallbackLat
                biasLon = fallbackLon
                _uiState.value = _uiState.value.copy(
                    latitude = fallbackLat,
                    longitude = fallbackLon,
                    selectedCategory = defaultCategory
                )
            }
            onReady(existing)
        }
    }

    fun onSearchQueryChanged(
        query: String,
        languageCode: String,
        referenceLat: Double? = null,
        referenceLon: Double? = null
    ) {
        currentLanguage = languageCode
        if (referenceLat != null && referenceLon != null) {
            biasLat = referenceLat
            biasLon = referenceLon
        }
        searchQueryFlow.value = query
    }

    fun clearSearchResults() {
        searchQueryFlow.value = ""
        _uiState.value = _uiState.value.copy(
            isSearching = false,
            searchResults = emptyList()
        )
    }

    fun searchNearbyPoi(
        categoryKey: String,
        query: String,
        centerLat: Double,
        centerLon: Double,
        languageCode: String,
        onComplete: (count: Int) -> Unit = {}
    ) {
        if (_uiState.value.activePoiCategoryKey == categoryKey) {
            clearPoiMarkers()
            onComplete(-1)
            return
        }
        biasLat = centerLat
        biasLon = centerLon
        _uiState.value = _uiState.value.copy(
            activePoiCategoryKey = categoryKey,
            isSearchingPoi = true,
            poiMarkers = emptyList()
        )
        viewModelScope.launch {
            val result = repository.searchNearbyPoi(
                query = query,
                centerLat = centerLat,
                centerLon = centerLon,
                languageCode = languageCode,
                categoryKey = categoryKey
            )
            val list = result.getOrDefault(emptyList())
            _uiState.value = _uiState.value.copy(
                isSearchingPoi = false,
                poiMarkers = list
            )
            onComplete(list.size)
        }
    }

    fun clearPoiMarkers() {
        _uiState.value = _uiState.value.copy(
            activePoiCategoryKey = null,
            poiMarkers = emptyList(),
            isSearchingPoi = false
        )
    }

    fun selectSearchResult(place: NominatimPlaceDto) {
        val lat = place.latitudeDouble()
        val lon = place.longitudeDouble()
        _uiState.value = _uiState.value.copy(
            latitude = lat,
            longitude = lon,
            resolvedAddress = place.compactAddress(),
            suggestedTitle = place.shortTitle(),
            isResolvingAddress = false,
            searchResults = emptyList()
        )
    }

    fun onMapCenterSettled(lat: Double, lon: Double, languageCode: String) {
        currentLanguage = languageCode
        _uiState.value = _uiState.value.copy(
            latitude = lat,
            longitude = lon,
            isResolvingAddress = true
        )
        reverseJob?.cancel()
        reverseJob = viewModelScope.launch {
            delay(650L)
            val result = repository.reverseGeocode(lat, lon, languageCode)
            result.onSuccess { place ->
                _uiState.value = _uiState.value.copy(
                    resolvedAddress = place.compactAddress(),
                    suggestedTitle = place.shortTitle(),
                    isResolvingAddress = false
                )
            }.onFailure {
                _uiState.value = _uiState.value.copy(
                    isResolvingAddress = false
                )
            }
        }
    }

    fun updateCoordinatesImmediate(lat: Double, lon: Double) {
        _uiState.value = _uiState.value.copy(latitude = lat, longitude = lon)
    }

    fun updateRadius(radiusMeters: Int) {
        _uiState.value = _uiState.value.copy(radiusMeters = radiusMeters.coerceIn(5, 20000))
    }

    fun updateCategory(category: FavoriteCategory) {
        _uiState.value = _uiState.value.copy(selectedCategory = category)
    }

    fun updateVibrateEnabled(enabled: Boolean) {
        _uiState.value = _uiState.value.copy(vibrateEnabled = enabled)
    }

    fun updateRingtone(uri: String?, title: String?) {
        _uiState.value = _uiState.value.copy(
            ringtoneUri = uri,
            ringtoneTitle = title
        )
    }

    fun applyDraftOverrides(
        title: String?,
        radiusMeters: Int?,
        category: FavoriteCategory?,
        vibrateEnabled: Boolean?,
        hasRingtoneOverride: Boolean,
        ringtoneUri: String?,
        ringtoneTitle: String?,
        note: String? = null,
        customListName: String? = null,
        customIconKey: String? = null,
        hasMetadataOverride: Boolean = false
    ) {
        val current = _uiState.value
        _uiState.value = current.copy(
            suggestedTitle = title?.takeIf { it.isNotBlank() } ?: current.suggestedTitle,
            radiusMeters = radiusMeters?.coerceIn(5, 20000) ?: current.radiusMeters,
            selectedCategory = category ?: current.selectedCategory,
            vibrateEnabled = vibrateEnabled ?: current.vibrateEnabled,
            ringtoneUri = if (hasRingtoneOverride) ringtoneUri else current.ringtoneUri,
            ringtoneTitle = if (hasRingtoneOverride) ringtoneTitle else current.ringtoneTitle,
            note = if (hasMetadataOverride) note.orEmpty() else (note ?: current.note),
            customListName = if (hasMetadataOverride) customListName.orEmpty() else (customListName ?: current.customListName),
            customIconKey = if (hasMetadataOverride) customIconKey.orEmpty() else (customIconKey ?: current.customIconKey)
        )
    }

    fun checkAnyActiveAlarms(onResult: (Boolean) -> Unit) {
        viewModelScope.launch {
            val hasAnyActive = repository.getActiveAlarmsOnce().isNotEmpty()
            if (!hasAnyActive) {
                repository.trackingStateManager.resetToStandby()
            }
            onResult(hasAnyActive)
        }
    }

    fun saveAndActivateAlarm(
        title: String,
        fallbackAddress: String,
        activateNow: Boolean = true,
        onSaved: (Long) -> Unit
    ) {
        val state = _uiState.value
        val address = state.resolvedAddress.ifBlank { fallbackAddress }
        val category = state.selectedCategory
        val existing = state.existingAlarm
        val isCanonicalSlot = existing == null && (
            category == FavoriteCategory.HOME ||
                category == FavoriteCategory.WORK ||
                category == FavoriteCategory.STATION
            )
        viewModelScope.launch {
            val savedId = if (isCanonicalSlot) {
                repository.saveQuickAssignedLocation(
                    category = category,
                    title = title.trim(),
                    address = address,
                    latitude = state.latitude,
                    longitude = state.longitude,
                    radiusMeters = state.radiusMeters,
                    isActive = activateNow,
                    vibrateEnabled = state.vibrateEnabled,
                    ringtoneUri = state.ringtoneUri,
                    ringtoneTitle = state.ringtoneTitle,
                    note = state.note,
                    customListName = state.customListName,
                    customIconKey = state.customIconKey
                )
            } else {
                val entity = GeoAlarmEntity(
                    id = existing?.id ?: 0L,
                    title = title.trim(),
                    address = address,
                    latitude = state.latitude,
                    longitude = state.longitude,
                    radiusMeters = state.radiusMeters,
                    isActive = activateNow,
                    isFavorite = category != FavoriteCategory.NONE || state.customListName.isNotBlank(),
                    favoriteCategory = category,
                    vibrateEnabled = state.vibrateEnabled,
                    ringtoneUri = state.ringtoneUri,
                    ringtoneTitle = state.ringtoneTitle,
                    note = state.note,
                    customListName = state.customListName,
                    customIconKey = state.customIconKey,
                    lastDistanceMeters = null,
                    snoozedUntilMs = 0L,
                    createdAt = existing?.createdAt ?: System.currentTimeMillis(),
                    updatedAt = System.currentTimeMillis()
                )
                repository.saveAlarm(entity)
            }
            onSaved(savedId)
        }
    }

    class Factory(private val repository: PinWakeRepository) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return MapPickerViewModel(repository) as T
        }
    }
}
