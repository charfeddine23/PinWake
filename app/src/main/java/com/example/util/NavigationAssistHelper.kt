package com.example.util

import android.content.Context
import android.content.Intent
import com.example.data.remote.dto.NominatimPlaceDto
import com.example.ui.nav.InAppNavigationActivity

object NavigationAssistHelper {

    fun buildInAppNavigationIntent(
        context: Context,
        latitude: Double,
        longitude: Double,
        label: String?,
        alarmId: Long = -1L,
        radiusMeters: Int = 500,
        profile: TravelProfile = TravelProfile.DRIVING,
        selectedRouteIndex: Int = 0,
        waypoints: List<NavWaypoint> = emptyList()
    ): Intent {
        val cleanLabel = label
            ?.let { NominatimPlaceDto.stripUnsupportedGlyphs(it) }
            ?.trim()
            ?.take(80)
            .orEmpty()
        return Intent(context, InAppNavigationActivity::class.java).apply {
            putExtra(InAppNavigationActivity.EXTRA_DEST_LAT, latitude)
            putExtra(InAppNavigationActivity.EXTRA_DEST_LON, longitude)
            putExtra(InAppNavigationActivity.EXTRA_DEST_LABEL, cleanLabel)
            if (alarmId > 0L) {
                putExtra(InAppNavigationActivity.EXTRA_ALARM_ID, alarmId)
            }
            putExtra(InAppNavigationActivity.EXTRA_RADIUS_METERS, radiusMeters.coerceIn(5, 20000))
            putExtra(InAppNavigationActivity.EXTRA_TRAVEL_PROFILE, profile.name)
            putExtra(InAppNavigationActivity.EXTRA_SELECTED_ROUTE_INDEX, selectedRouteIndex)
            if (waypoints.isNotEmpty()) {
                putExtra(
                    InAppNavigationActivity.EXTRA_WAYPOINT_LATS,
                    waypoints.map { it.latitude }.toDoubleArray()
                )
                putExtra(
                    InAppNavigationActivity.EXTRA_WAYPOINT_LONS,
                    waypoints.map { it.longitude }.toDoubleArray()
                )
                putStringArrayListExtra(
                    InAppNavigationActivity.EXTRA_WAYPOINT_LABELS,
                    ArrayList(waypoints.map { it.label })
                )
            }
        }
    }

    fun launchTurnByTurnNavigation(
        context: Context,
        latitude: Double,
        longitude: Double,
        label: String?,
        alarmId: Long = -1L,
        radiusMeters: Int = 500,
        profile: TravelProfile = TravelProfile.DRIVING,
        selectedRouteIndex: Int = 0,
        waypoints: List<NavWaypoint> = emptyList()
    ): Boolean {
        val intent = buildInAppNavigationIntent(
            context = context,
            latitude = latitude,
            longitude = longitude,
            label = label,
            alarmId = alarmId,
            radiusMeters = radiusMeters,
            profile = profile,
            selectedRouteIndex = selectedRouteIndex,
            waypoints = waypoints
        )
        return runCatching {
            TransitionHelper.startActivitySmooth(context, intent)
            true
        }.getOrDefault(false)
    }
}
