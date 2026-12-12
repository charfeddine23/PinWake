package com.example.di

import android.content.Context
import com.example.data.local.AppDatabase
import com.example.data.remote.GitHubReleaseApiService
import com.example.data.remote.NominatimApiService
import com.example.data.remote.OsrmRoutingApiService
import com.example.data.remote.OverpassApiService
import com.example.data.remote.PhotonApiService
import com.example.data.repository.PinWakeRepository
import com.example.data.repository.TrackingStateManager
import com.example.util.ApkUpdateManager

class AppContainer(context: Context) {
    private val database: AppDatabase by lazy {
        AppDatabase.getInstance(context)
    }

    private val nominatimApi: NominatimApiService by lazy {
        NominatimApiService.create()
    }

    private val overpassApi: OverpassApiService by lazy {
        OverpassApiService.create()
    }

    private val photonApi: PhotonApiService by lazy {
        PhotonApiService.create()
    }

    private val osrmApi: OsrmRoutingApiService by lazy {
        OsrmRoutingApiService.create()
    }

    private val gitHubReleaseApi: GitHubReleaseApiService by lazy {
        GitHubReleaseApiService.create()
    }

    val trackingStateManager: TrackingStateManager by lazy {
        TrackingStateManager()
    }

    val routeCache: com.example.util.NavigationRouteCache by lazy {
        com.example.util.NavigationRouteCache(context.applicationContext)
    }

    val repository: PinWakeRepository by lazy {
        PinWakeRepository(
            geoAlarmDao = database.geoAlarmDao(),
            tripHistoryDao = database.tripHistoryDao(),
            nominatimApi = nominatimApi,
            trackingStateManager = trackingStateManager,
            osrmApi = osrmApi,
            roadAlertDao = database.roadAlertDao(),
            routeCache = routeCache,
            overpassApi = overpassApi,
            photonApi = photonApi
        )
    }

    val apkUpdateManager: ApkUpdateManager by lazy {
        ApkUpdateManager(
            context = context.applicationContext,
            gitHubApi = gitHubReleaseApi
        )
    }
}
