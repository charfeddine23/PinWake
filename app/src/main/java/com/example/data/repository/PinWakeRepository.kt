package com.example.data.repository

import com.example.data.local.dao.GeoAlarmDao
import com.example.data.local.dao.RoadAlertDao
import com.example.data.local.dao.TripHistoryDao
import com.example.data.local.entity.FavoriteCategory
import com.example.data.local.entity.GeoAlarmEntity
import com.example.data.local.entity.RoadAlertEntity
import com.example.data.local.entity.RoadAlertType
import com.example.data.local.entity.TripHistoryEntity
import com.example.data.local.entity.TripOutcome
import com.example.data.remote.NominatimApiService
import com.example.data.remote.OsrmRoutingApiService
import com.example.data.remote.OverpassApiService
import com.example.data.remote.PhotonApiService
import com.example.data.remote.dto.NominatimPlaceDto
import com.example.util.InAppNavigationEngine
import com.example.util.NavPoint
import com.example.util.NavRoute
import com.example.util.NavWaypoint
import com.example.util.NavigationRouteCache
import com.example.util.PoiCategory
import com.example.util.SearchPoiEngine
import com.example.util.TravelProfile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

class PinWakeRepository(
    private val geoAlarmDao: GeoAlarmDao,
    private val tripHistoryDao: TripHistoryDao,
    private val nominatimApi: NominatimApiService,
    val trackingStateManager: TrackingStateManager,
    private val osrmApi: OsrmRoutingApiService = OsrmRoutingApiService.create(),
    private val roadAlertDao: RoadAlertDao? = null,
    private val routeCache: NavigationRouteCache? = null,
    private val overpassApi: OverpassApiService = OverpassApiService.create(),
    private val photonApi: PhotonApiService = PhotonApiService.create()
) {
    val allAlarms: Flow<List<GeoAlarmEntity>> = geoAlarmDao.observeAllAlarms()
    val activeAlarms: Flow<List<GeoAlarmEntity>> = geoAlarmDao.observeActiveAlarms()
    val favoriteAlarms: Flow<List<GeoAlarmEntity>> = geoAlarmDao.observeFavorites()
    val recentTrips: Flow<List<TripHistoryEntity>> = tripHistoryDao.observeRecentTrips()
    val activeRoadAlerts: Flow<List<RoadAlertEntity>> =
        (roadAlertDao?.observeActiveAlerts() ?: flowOf(emptyList())).map { alerts ->
            val now = System.currentTimeMillis()
            alerts.filter { it.expiresAt > now }
        }

    suspend fun getAllAlarmsOnce(): List<GeoAlarmEntity> = geoAlarmDao.getAllAlarmsOnce()

    suspend fun getActiveAlarmsOnce(): List<GeoAlarmEntity> = geoAlarmDao.getActiveAlarmsOnce()

    suspend fun getAlarmById(id: Long): GeoAlarmEntity? = geoAlarmDao.getAlarmById(id)

    suspend fun getFavoriteByCategory(category: FavoriteCategory): GeoAlarmEntity? =
        geoAlarmDao.getFavoriteByCategory(category)

    suspend fun saveAlarm(alarm: GeoAlarmEntity): Long {
        val now = System.currentTimeMillis()
        val sanitizedTitle = NominatimPlaceDto.stripUnsupportedGlyphs(alarm.title)
            .ifBlank { alarm.title.trim() }
        val sanitizedAddress = NominatimPlaceDto.stripUnsupportedGlyphs(alarm.address)
            .ifBlank { sanitizedTitle }
        val isCanonicalSlot = alarm.isFavorite && (
            alarm.favoriteCategory == FavoriteCategory.HOME ||
                alarm.favoriteCategory == FavoriteCategory.WORK ||
                alarm.favoriteCategory == FavoriteCategory.STATION
            )
        if (isCanonicalSlot) {
            val conflicting = geoAlarmDao.getFavoriteByCategory(alarm.favoriteCategory)
            if (conflicting != null && conflicting.id != alarm.id) {
                geoAlarmDao.updateAlarm(
                    conflicting.copy(
                        favoriteCategory = FavoriteCategory.CUSTOM,
                        updatedAt = now
                    )
                )
            }
        }
        val cleanAlarm = alarm.copy(
            title = sanitizedTitle,
            address = sanitizedAddress,
            radiusMeters = alarm.radiusMeters.coerceIn(5, 20000)
        )
        return if (cleanAlarm.id == 0L) {
            geoAlarmDao.insertAlarm(cleanAlarm.copy(createdAt = now, updatedAt = now))
        } else {
            val previous = geoAlarmDao.getAlarmById(cleanAlarm.id)
            val geometryChanged = previous != null && (
                kotlin.math.abs(previous.latitude - cleanAlarm.latitude) > 1e-6 ||
                    kotlin.math.abs(previous.longitude - cleanAlarm.longitude) > 1e-6 ||
                    previous.radiusMeters != cleanAlarm.radiusMeters
                )
            geoAlarmDao.updateAlarm(
                cleanAlarm.copy(
                    lastDistanceMeters = if (geometryChanged) null else cleanAlarm.lastDistanceMeters,
                    snoozedUntilMs = if (geometryChanged) 0L else cleanAlarm.snoozedUntilMs,
                    updatedAt = now
                )
            )
            cleanAlarm.id
        }
    }

    suspend fun saveQuickAssignedLocation(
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
        note: String = "",
        customListName: String = "",
        customIconKey: String = ""
    ): Long {
        val now = System.currentTimeMillis()
        val isCanonicalSlot = category == FavoriteCategory.HOME ||
            category == FavoriteCategory.WORK ||
            category == FavoriteCategory.STATION
        val existing = if (isCanonicalSlot) {
            geoAlarmDao.getFavoriteByCategory(category)
        } else {
            null
        }
        val cleanTitle = NominatimPlaceDto.stripUnsupportedGlyphs(title).ifBlank { title.trim() }
        val cleanAddress = NominatimPlaceDto.stripUnsupportedGlyphs(address).ifBlank { cleanTitle }
        val cleanNote = NominatimPlaceDto.stripUnsupportedGlyphs(note).trim().take(240)
        val cleanListName = NominatimPlaceDto.stripUnsupportedGlyphs(customListName).trim().take(48)
        val cleanIconKey = customIconKey.trim().take(24)
        return if (existing != null) {
            val updated = existing.copy(
                title = cleanTitle,
                address = cleanAddress,
                latitude = latitude,
                longitude = longitude,
                radiusMeters = radiusMeters.coerceIn(5, 20000),
                isActive = isActive,
                isFavorite = true,
                favoriteCategory = category,
                vibrateEnabled = vibrateEnabled,
                ringtoneUri = ringtoneUri ?: existing.ringtoneUri,
                ringtoneTitle = ringtoneTitle ?: existing.ringtoneTitle,
                note = cleanNote.ifBlank { existing.note },
                customListName = cleanListName.ifBlank { existing.customListName },
                customIconKey = cleanIconKey.ifBlank { existing.customIconKey },
                lastDistanceMeters = null,
                snoozedUntilMs = 0L,
                updatedAt = now
            )
            geoAlarmDao.updateAlarm(updated)
            existing.id
        } else {
            geoAlarmDao.insertAlarm(
                GeoAlarmEntity(
                    title = cleanTitle,
                    address = cleanAddress,
                    latitude = latitude,
                    longitude = longitude,
                    radiusMeters = radiusMeters.coerceIn(5, 20000),
                    isActive = isActive,
                    isFavorite = category != FavoriteCategory.NONE || cleanListName.isNotBlank(),
                    favoriteCategory = category,
                    vibrateEnabled = vibrateEnabled,
                    ringtoneUri = ringtoneUri,
                    ringtoneTitle = ringtoneTitle,
                    note = cleanNote,
                    customListName = cleanListName,
                    customIconKey = cleanIconKey,
                    createdAt = now,
                    updatedAt = now
                )
            )
        }
    }

    suspend fun setAlarmActive(id: Long, active: Boolean, lastDistanceMeters: Float? = null) {
        geoAlarmDao.setAlarmActive(
            id = id,
            active = active,
            lastDistance = if (active) lastDistanceMeters else null,
            updatedAt = System.currentTimeMillis()
        )
    }

    suspend fun applySnooze500m(alarm: GeoAlarmEntity, currentDistanceMeters: Float?) {
        applySnooze(alarm, currentDistanceMeters, snoozeMeters = 500)
    }

    suspend fun applySnooze(
        alarm: GeoAlarmEntity,
        currentDistanceMeters: Float?,
        snoozeMeters: Int = 500
    ) {
        val delta = snoozeMeters.coerceAtLeast(50)
        val shrunkRadius = when {
            currentDistanceMeters != null && currentDistanceMeters > (delta + 120f) ->
                (currentDistanceMeters - delta).toInt().coerceIn(5, 19500)
            alarm.radiusMeters > (delta + 120) ->
                (alarm.radiusMeters - delta).coerceAtLeast(5)
            alarm.radiusMeters > (delta / 2) ->
                (alarm.radiusMeters - (delta / 2)).coerceAtLeast(5)
            alarm.radiusMeters > 5 ->
                (alarm.radiusMeters / 2).coerceAtLeast(5)
            else -> 5
        }
        // Grant 5-minute cooldown if user is already inside the shrunk radius
        val stillInsideNewRadius = currentDistanceMeters != null && currentDistanceMeters <= shrunkRadius
        val snoozeCooldownMs = if (stillInsideNewRadius || shrunkRadius >= alarm.radiusMeters) {
            System.currentTimeMillis() + 300_000L
        } else {
            0L
        }
        geoAlarmDao.applySnooze(
            id = alarm.id,
            radiusMeters = shrunkRadius,
            snoozedUntilMs = snoozeCooldownMs
        )
        recordTripOutcome(alarm, TripOutcome.SNOOZED)
    }

    suspend fun updateLastDistance(id: Long, distanceMeters: Float?) {
        geoAlarmDao.updateLastDistance(id, distanceMeters)
    }

    suspend fun deactivateAllAlarms() {
        geoAlarmDao.deactivateAll()
        trackingStateManager.resetToStandby()
    }

    suspend fun deleteAlarm(id: Long) {
        geoAlarmDao.deleteAlarmById(id)
    }

    suspend fun restoreAlarm(alarm: GeoAlarmEntity): Long {
        return geoAlarmDao.insertAlarm(
            alarm.copy(updatedAt = System.currentTimeMillis())
        )
    }

    suspend fun duplicateAlarm(alarm: GeoAlarmEntity): GeoAlarmEntity {
        val now = System.currentTimeMillis()
        val copyEntity = alarm.copy(
            id = 0L,
            isActive = false,
            lastDistanceMeters = null,
            snoozedUntilMs = 0L,
            favoriteCategory = if (alarm.favoriteCategory == FavoriteCategory.HOME ||
                alarm.favoriteCategory == FavoriteCategory.WORK ||
                alarm.favoriteCategory == FavoriteCategory.STATION
            ) {
                FavoriteCategory.CUSTOM
            } else {
                alarm.favoriteCategory
            },
            createdAt = now,
            updatedAt = now
        )
        val newId = geoAlarmDao.insertAlarm(copyEntity)
        return copyEntity.copy(id = newId)
    }

    suspend fun saveFavoriteFromTrip(
        trip: TripHistoryEntity,
        category: FavoriteCategory = FavoriteCategory.CUSTOM
    ): Long {
        val now = System.currentTimeMillis()
        val cleanTitle = NominatimPlaceDto.stripUnsupportedGlyphs(trip.alarmTitle)
            .ifBlank { trip.alarmTitle.trim() }
            .take(120)
        val cleanAddress = NominatimPlaceDto.stripUnsupportedGlyphs(trip.address)
            .ifBlank { cleanTitle }
            .take(240)
        val existing = if (trip.alarmId > 0L) geoAlarmDao.getAlarmById(trip.alarmId) else null
        return if (existing != null) {
            val updated = existing.copy(
                isFavorite = true,
                favoriteCategory = if (existing.favoriteCategory != FavoriteCategory.NONE) {
                    existing.favoriteCategory
                } else {
                    category
                },
                updatedAt = now
            )
            geoAlarmDao.updateAlarm(updated)
            existing.id
        } else {
            geoAlarmDao.insertAlarm(
                GeoAlarmEntity(
                    title = cleanTitle,
                    address = cleanAddress,
                    latitude = trip.latitude,
                    longitude = trip.longitude,
                    radiusMeters = trip.radiusMeters.coerceIn(5, 20000),
                    isActive = false,
                    isFavorite = true,
                    favoriteCategory = category,
                    vibrateEnabled = true,
                    createdAt = now,
                    updatedAt = now
                )
            )
        }
    }

    suspend fun deleteTrip(id: Long) {
        tripHistoryDao.deleteTripById(id)
    }

    suspend fun restoreTrip(trip: TripHistoryEntity): Long {
        return tripHistoryDao.insertTrip(trip)
    }

    suspend fun recordTripOutcome(alarm: GeoAlarmEntity, outcome: TripOutcome) {
        tripHistoryDao.insertTripAndPrune(
            TripHistoryEntity(
                alarmId = alarm.id,
                alarmTitle = alarm.title,
                address = alarm.address,
                latitude = alarm.latitude,
                longitude = alarm.longitude,
                radiusMeters = alarm.radiusMeters,
                outcome = outcome,
                triggeredAt = System.currentTimeMillis()
            )
        )
    }

    suspend fun replayTrip(trip: TripHistoryEntity): GeoAlarmEntity {
        val now = System.currentTimeMillis()
        val existing = if (trip.alarmId > 0L) geoAlarmDao.getAlarmById(trip.alarmId) else null
        return if (existing != null) {
            val reactivated = existing.copy(
                isActive = true,
                lastDistanceMeters = null,
                snoozedUntilMs = 0L,
                updatedAt = now
            )
            geoAlarmDao.updateAlarm(reactivated)
            reactivated
        } else {
            val cleanTitle = NominatimPlaceDto.stripUnsupportedGlyphs(trip.alarmTitle)
                .ifBlank { trip.alarmTitle.trim() }
            val cleanAddress = NominatimPlaceDto.stripUnsupportedGlyphs(trip.address)
                .ifBlank { cleanTitle }
            val created = GeoAlarmEntity(
                title = cleanTitle.take(120),
                address = cleanAddress.take(240),
                latitude = trip.latitude,
                longitude = trip.longitude,
                radiusMeters = trip.radiusMeters.coerceIn(5, 20000),
                isActive = true,
                isFavorite = false,
                favoriteCategory = FavoriteCategory.NONE,
                vibrateEnabled = true,
                lastDistanceMeters = null,
                snoozedUntilMs = 0L,
                createdAt = now,
                updatedAt = now
            )
            val newId = geoAlarmDao.insertAlarm(created)
            created.copy(id = newId)
        }
    }

    suspend fun importBackupAlarms(imported: List<GeoAlarmEntity>): Int {
        if (imported.isEmpty()) return 0
        val existingList = geoAlarmDao.getAllAlarmsOnce().toMutableList()
        val toUpdateById = linkedMapOf<Long, GeoAlarmEntity>()
        val toInsert = mutableListOf<GeoAlarmEntity>()
        val now = System.currentTimeMillis()

        for (item in imported.take(500)) {
            val cleanTitle = NominatimPlaceDto.stripUnsupportedGlyphs(item.title)
                .ifBlank { item.title.trim() }
                .take(120)
            if (cleanTitle.isBlank()) continue
            val cleanAddress = NominatimPlaceDto.stripUnsupportedGlyphs(item.address)
                .ifBlank { cleanTitle }
                .take(240)
            val isCanonical = item.favoriteCategory == FavoriteCategory.HOME ||
                item.favoriteCategory == FavoriteCategory.WORK ||
                item.favoriteCategory == FavoriteCategory.STATION

            fun matchesExisting(candidate: GeoAlarmEntity): Boolean {
                if (isCanonical && item.isFavorite &&
                    candidate.isFavorite &&
                    candidate.favoriteCategory == item.favoriteCategory
                ) {
                    return true
                }
                return kotlin.math.abs(candidate.latitude - item.latitude) < 0.0001 &&
                    kotlin.math.abs(candidate.longitude - item.longitude) < 0.0001 &&
                    candidate.title.equals(cleanTitle, ignoreCase = true)
            }

            fun mergeFields(base: GeoAlarmEntity, keepId: Long): GeoAlarmEntity = base.copy(
                id = keepId,
                title = cleanTitle,
                address = cleanAddress,
                latitude = item.latitude,
                longitude = item.longitude,
                radiusMeters = item.radiusMeters.coerceIn(5, 20000),
                isActive = item.isActive,
                isFavorite = item.isFavorite || base.isFavorite,
                favoriteCategory = if (item.favoriteCategory != FavoriteCategory.NONE) {
                    item.favoriteCategory
                } else {
                    base.favoriteCategory
                },
                vibrateEnabled = item.vibrateEnabled,
                ringtoneUri = item.ringtoneUri ?: base.ringtoneUri,
                ringtoneTitle = item.ringtoneTitle ?: base.ringtoneTitle,
                note = item.note.ifBlank { base.note },
                customListName = item.customListName.ifBlank { base.customListName },
                customIconKey = item.customIconKey.ifBlank { base.customIconKey },
                lastDistanceMeters = null,
                snoozedUntilMs = 0L,
                updatedAt = now
            )

            val existingIdx = existingList.indexOfFirst { it.id > 0L && matchesExisting(it) }
            if (existingIdx >= 0) {
                val existingMatch = existingList[existingIdx]
                val updated = mergeFields(existingMatch, existingMatch.id)
                toUpdateById[existingMatch.id] = updated
                existingList[existingIdx] = updated
            } else {
                val pendingInsertIdx = toInsert.indexOfFirst { matchesExisting(it) }
                if (pendingInsertIdx >= 0) {
                    toInsert[pendingInsertIdx] = mergeFields(toInsert[pendingInsertIdx], 0L)
                } else {
                    val toInsertItem = item.copy(
                        id = 0L,
                        title = cleanTitle,
                        address = cleanAddress,
                        radiusMeters = item.radiusMeters.coerceIn(5, 20000),
                        lastDistanceMeters = null,
                        snoozedUntilMs = 0L,
                        updatedAt = now
                    )
                    toInsert.add(toInsertItem)
                }
            }
        }

        val toUpdate = toUpdateById.values.toList()
        if (toUpdate.isNotEmpty() || toInsert.isNotEmpty()) {
            geoAlarmDao.applyBatchImport(toUpdate, toInsert)
        }
        return toUpdate.size + toInsert.size
    }

    suspend fun clearHistory() {
        tripHistoryDao.clearHistory()
    }

    suspend fun searchPlaces(
        query: String,
        languageCode: String,
        biasLat: Double? = null,
        biasLon: Double? = null
    ): Result<List<NominatimPlaceDto>> = withContext(Dispatchers.IO) {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return@withContext Result.success(emptyList())

        val validBias = biasLat != null && biasLon != null &&
            biasLat.isFinite() && biasLon.isFinite() &&
            !(biasLat == 0.0 && biasLon == 0.0)

        // If user typed a pure POI category (e.g. "مسجد", "mosque", "موقف سيارات", "parking"),
        // delegate directly to Overpass + strictly bounded local search around user/map center.
        val genericCategory = SearchPoiEngine.detectGenericPoiCategory(trimmed)
        if (genericCategory != null && validBias) {
            return@withContext searchNearbyPoi(
                query = trimmed,
                centerLat = biasLat!!,
                centerLon = biasLon!!,
                languageCode = languageCode,
                categoryKey = genericCategory.key
            )
        }

        runCatching {
            coroutineScope {
                val localViewbox = if (validBias) {
                    SearchPoiEngine.computeViewbox(biasLat!!, biasLon!!, radiusKm = 35.0)
                } else {
                    null
                }

                val localNominatimDeferred = if (localViewbox != null) {
                    async {
                        runCatching {
                            nominatimApi.searchPlaces(
                                query = trimmed,
                                acceptLanguage = languageCode,
                                limit = 10,
                                viewbox = localViewbox,
                                bounded = 1
                            )
                        }
                    }
                } else {
                    null
                }

                val photonDeferred = async {
                    runCatching {
                        val response = photonApi.searchPlaces(
                            query = trimmed,
                            latitude = if (validBias) biasLat else null,
                            longitude = if (validBias) biasLon else null,
                            limit = 12,
                            lang = PhotonApiService.safePhotonLang(languageCode),
                            locationBiasScale = if (validBias) 0.5 else null
                        )
                        SearchPoiEngine.parsePhotonResponse(
                            response = response,
                            biasLat = if (validBias) biasLat else null,
                            biasLon = if (validBias) biasLon else null
                        )
                    }
                }

                val globalNominatimDeferred = async {
                    runCatching {
                        nominatimApi.searchPlaces(
                            query = trimmed,
                            acceptLanguage = languageCode,
                            limit = 8,
                            viewbox = localViewbox,
                            bounded = 0
                        )
                    }
                }

                // For named POI queries (e.g. "مسجد النور" or "Parking Didouche"), also check nearby OSM tags
                val hintCategory = SearchPoiEngine.detectHintPoiCategory(trimmed)
                val overpassHintDeferred = if (hintCategory != null && validBias) {
                    async {
                        runCatching {
                            queryOverpassWithMirrors(
                                category = hintCategory,
                                centerLat = biasLat!!,
                                centerLon = biasLon!!,
                                radiusMeters = 12_000,
                                languageCode = languageCode
                            )?.filter { place ->
                                SearchPoiEngine.matchesNamedOverpassCandidate(
                                    rawQuery = trimmed,
                                    hintCategory = hintCategory,
                                    place = place
                                )
                            }.orEmpty()
                        }
                    }
                } else {
                    null
                }

                val localRes = localNominatimDeferred?.await()
                val photonRes = photonDeferred.await()
                val globalRes = globalNominatimDeferred.await()
                val overpassRes = overpassHintDeferred?.await()

                val allFailed = listOfNotNull(localRes, photonRes, globalRes, overpassRes)
                    .all { it.isFailure }
                if (allFailed) {
                    throw (globalRes.exceptionOrNull()
                        ?: photonRes.exceptionOrNull()
                        ?: IllegalStateException("All geocoding providers failed"))
                }

                val combined = buildList {
                    overpassRes?.getOrNull()?.let(::addAll)
                    localRes?.getOrNull()?.let(::addAll)
                    photonRes.getOrNull()?.let(::addAll)
                    globalRes.getOrNull()?.let(::addAll)
                }

                SearchPoiEngine.rankAndDeduplicateSearchResults(
                    query = trimmed,
                    candidates = combined,
                    biasLat = if (validBias) biasLat else null,
                    biasLon = if (validBias) biasLon else null,
                    limit = 12
                )
            }
        }
    }

    suspend fun searchNearbyPoi(
        query: String,
        centerLat: Double,
        centerLon: Double,
        languageCode: String,
        categoryKey: String? = null
    ): Result<List<NominatimPlaceDto>> = withContext(Dispatchers.IO) {
        val category = SearchPoiEngine.categoryFromKeyOrQuery(categoryKey, query)
        runCatching {
            if (category != null) {
                // 1. Progressive Overpass OSM tag query (3 km -> 10 km -> 25 km), strictly local & tag-accurate
                val radii = listOf(3_000, 10_000, 25_000)
                var bestOverpass: List<NominatimPlaceDto> = emptyList()
                var overpassNetworkSucceeded = false
                for (radius in radii) {
                    val fetched = queryOverpassWithMirrors(
                        category = category,
                        centerLat = centerLat,
                        centerLon = centerLon,
                        radiusMeters = radius,
                        languageCode = languageCode
                    )
                    if (fetched != null) {
                        overpassNetworkSucceeded = true
                        bestOverpass = fetched
                        if (fetched.size >= 4) break
                    } else {
                        break // Overpass mirrors unavailable; skip straight to local bounded fallback
                    }
                }

                if (bestOverpass.isNotEmpty()) {
                    return@runCatching bestOverpass
                }

                // 2. Fallback if Overpass returned empty or timed out:
                //    Combine strictly bounded Nominatim (bounded=1 ONLY, never bounded=0 global!)
                //    + Photon location-biased query filtered strictly within 25km and matching category tags.
                val localizedTerms = SearchPoiEngine.fallbackNominatimQueries(category, languageCode)
                    .take(2)
                val strictViewbox = SearchPoiEngine.computeViewbox(centerLat, centerLon, radiusKm = 20.0)

                val fallbackResults = coroutineScope {
                    val nominatimJobs = localizedTerms.map { term ->
                        async {
                            runCatching {
                                nominatimApi.searchPlaces(
                                    query = term,
                                    acceptLanguage = languageCode,
                                    limit = 12,
                                    viewbox = strictViewbox,
                                    bounded = 1
                                )
                            }
                        }
                    }
                    val photonJobs = localizedTerms.map { term ->
                        async {
                            runCatching {
                                val resp = photonApi.searchPlaces(
                                    query = term,
                                    latitude = centerLat,
                                    longitude = centerLon,
                                    limit = 14,
                                    lang = PhotonApiService.safePhotonLang(languageCode),
                                    locationBiasScale = 0.8
                                )
                                SearchPoiEngine.parsePhotonResponse(resp, centerLat, centerLon)
                            }
                        }
                    }

                    val nomOutcome = nominatimJobs.awaitAll()
                    val phoOutcome = photonJobs.awaitAll()
                    val anySucceeded = overpassNetworkSucceeded ||
                        nomOutcome.any { it.isSuccess } ||
                        phoOutcome.any { it.isSuccess }
                    if (!anySucceeded) {
                        throw (nomOutcome.firstNotNullOfOrNull { it.exceptionOrNull() }
                            ?: phoOutcome.firstNotNullOfOrNull { it.exceptionOrNull() }
                            ?: IllegalStateException("POI search failed across all providers"))
                    }

                    val merged = buildList {
                        nomOutcome.forEach { it.getOrNull()?.let(::addAll) }
                        phoOutcome.forEach { it.getOrNull()?.let(::addAll) }
                    }.filter { SearchPoiEngine.matchesPoiCategory(it, category) }

                    SearchPoiEngine.rankAndDeduplicatePois(
                        candidates = merged,
                        category = category,
                        centerLat = centerLat,
                        centerLon = centerLon,
                        maxDistanceMeters = SearchPoiEngine.DEFAULT_MAX_POI_RADIUS_METERS,
                        limit = 20
                    )
                }
                fallbackResults
            } else {
                // Generic custom POI string fallback: strictly bounded within 22 km, never global random jump
                val strictViewbox = SearchPoiEngine.computeViewbox(centerLat, centerLon, radiusKm = 22.0)
                val merged = coroutineScope {
                    val nomJob = async {
                        runCatching {
                            nominatimApi.searchPlaces(
                                query = query.trim(),
                                acceptLanguage = languageCode,
                                limit = 12,
                                viewbox = strictViewbox,
                                bounded = 1
                            )
                        }
                    }
                    val phoJob = async {
                        runCatching {
                            val resp = photonApi.searchPlaces(
                                query = query.trim(),
                                latitude = centerLat,
                                longitude = centerLon,
                                limit = 12,
                                lang = PhotonApiService.safePhotonLang(languageCode),
                                locationBiasScale = 0.7
                            )
                            SearchPoiEngine.parsePhotonResponse(resp, centerLat, centerLon)
                        }
                    }
                    val nomRes = nomJob.await()
                    val phoRes = phoJob.await()
                    if (nomRes.isFailure && phoRes.isFailure) {
                        throw (nomRes.exceptionOrNull() ?: phoRes.exceptionOrNull()!!)
                    }
                    (nomRes.getOrNull().orEmpty() + phoRes.getOrNull().orEmpty())
                }
                merged
                    .map { place ->
                        val dist = SearchPoiEngine.haversineMeters(
                            centerLat,
                            centerLon,
                            place.latitudeDouble(),
                            place.longitudeDouble()
                        )
                        place.copy(distanceMeters = dist)
                    }
                    .filter { (it.distanceMeters ?: Float.MAX_VALUE) <= SearchPoiEngine.DEFAULT_MAX_POI_RADIUS_METERS }
                    .sortedBy { it.distanceMeters ?: Float.MAX_VALUE }
            }
        }
    }

    /**
     * Queries Overpass mirrors in sequence until a mirror returns a valid JSON response.
     * Returns null only when all mirrors fail with network/server errors.
     */
    private suspend fun queryOverpassWithMirrors(
        category: PoiCategory,
        centerLat: Double,
        centerLon: Double,
        radiusMeters: Int,
        languageCode: String
    ): List<NominatimPlaceDto>? {
        val ql = SearchPoiEngine.buildOverpassQuery(
            category = category,
            centerLat = centerLat,
            centerLon = centerLon,
            radiusMeters = radiusMeters
        )
        for (mirrorUrl in OverpassApiService.ENDPOINT_MIRRORS) {
            val attempt = runCatching {
                val raw = overpassApi.queryPois(mirrorUrl, ql)
                SearchPoiEngine.parseOverpassPois(
                    response = raw,
                    category = category,
                    centerLat = centerLat,
                    centerLon = centerLon,
                    languageCode = languageCode
                )
            }
            if (attempt.isSuccess) {
                return attempt.getOrNull()
            }
        }
        return null
    }

    suspend fun reverseGeocode(
        latitude: Double,
        longitude: Double,
        languageCode: String
    ): Result<NominatimPlaceDto> = withContext(Dispatchers.IO) {
        runCatching {
            nominatimApi.reverseGeocode(
                latitude = latitude,
                longitude = longitude,
                acceptLanguage = languageCode
            )
        }
    }

    suspend fun reportRoadAlert(
        type: RoadAlertType,
        latitude: Double,
        longitude: Double,
        note: String = ""
    ): Long = withContext(Dispatchers.IO) {
        val dao = roadAlertDao ?: return@withContext -1L
        val now = System.currentTimeMillis()
        dao.pruneExpired(now)
        dao.insertAlert(
            RoadAlertEntity(
                type = type,
                latitude = latitude,
                longitude = longitude,
                note = note.trim().take(120),
                createdAt = now,
                expiresAt = now + RoadAlertEntity.DEFAULT_TTL_MS
            )
        )
    }

    suspend fun dismissRoadAlert(id: Long) = withContext(Dispatchers.IO) {
        roadAlertDao?.deleteAlertById(id)
    }

    suspend fun fetchNavigationRoutes(
        fromLat: Double,
        fromLon: Double,
        toLat: Double,
        toLon: Double,
        waypoints: List<NavWaypoint> = emptyList(),
        profile: TravelProfile,
        alternatives: Boolean = true
    ): List<NavRoute> = withContext(Dispatchers.IO) {
        val allPoints = buildList {
            add(NavPoint(fromLat, fromLon))
            waypoints.forEach { wp -> add(NavPoint(wp.latitude, wp.longitude)) }
            add(NavPoint(toLat, toLon))
        }
        val coords = InAppNavigationEngine.formatCoordinatesParam(allPoints)
        val osrmRoutes = runCatching {
            val response = osrmApi.getRoute(
                profile = profile.osrmProfile,
                coordinates = coords,
                alternatives = alternatives && waypoints.isEmpty()
            )
            InAppNavigationEngine.fromOsrmResponseAll(response, profile)
        }.getOrNull().orEmpty()

        if (osrmRoutes.isNotEmpty()) {
            routeCache?.save(allPoints, profile, osrmRoutes)
            return@withContext osrmRoutes
        }

        val cached = routeCache?.load(allPoints, profile)
        if (!cached.isNullOrEmpty()) {
            return@withContext cached
        }

        listOf(InAppNavigationEngine.buildDirectFallbackRoute(allPoints, profile))
    }
}
