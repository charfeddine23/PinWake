package com.example

import android.content.Context
import android.view.View
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AppDatabase
import com.example.data.local.entity.FavoriteCategory
import com.example.data.local.entity.GeoAlarmEntity
import com.example.data.local.entity.RoadAlertEntity
import com.example.data.local.entity.RoadAlertType
import com.example.data.remote.NominatimApiService
import com.example.data.repository.PinWakeRepository
import com.example.data.repository.TrackingStateManager
import com.example.ui.alarm.SlideToDismissView
import com.example.util.DistanceFormatter
import com.example.util.InAppNavigationEngine
import com.example.util.ManeuverIconType
import com.example.util.NavPoint
import com.example.util.NavRoute
import com.example.util.NavStep
import com.example.util.NavigationAssistCalculator
import com.example.util.NavigationRouteCache
import com.example.util.TravelProfile
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.xmlpull.v1.XmlPullParser

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class RegressionFixesTest {

    @Test
    @Config(sdk = [35], qualifiers = "ar")
    fun `arabic localization formats distances and cardinal directions in Arabic`() {
        val context = ApplicationProvider.getApplicationContext<Context>()

        val shortDist = DistanceFormatter.formatCompactDistance(context, 450f)
        val longDist = DistanceFormatter.formatCompactDistance(context, 2400f)
        assertTrue("Expected Arabic meter unit in '$shortDist'", shortDist.contains("م"))
        assertFalse("Unexpected English 'm' in '$shortDist'", shortDist.endsWith(" m"))
        assertTrue("Expected Arabic kilometer unit in '$longDist'", longDist.contains("كم"))
        assertFalse("Unexpected English 'km' in '$longDist'", longDist.endsWith(" km"))

        assertEquals("شمال", NavigationAssistCalculator.localizedCardinalFromBearing(context, 0f))
        assertEquals("شرق", NavigationAssistCalculator.localizedCardinalFromBearing(context, 90f))
        assertEquals("جنوب", NavigationAssistCalculator.localizedCardinalFromBearing(context, 180f))
        assertEquals("غرب", NavigationAssistCalculator.localizedCardinalFromBearing(context, 270f))
    }

    @Test
    fun `navigationRouteCache enforces 4-decimal quantization, TTL expiry, and 25-entry LRU cap`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = context.getSharedPreferences("pin_wake_route_cache", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()

        val keyA = NavigationRouteCache.buildCacheKey(
            listOf(NavPoint(36.75384, 3.05884), NavPoint(36.77001, 3.07001)),
            TravelProfile.DRIVING
        )
        val keyB = NavigationRouteCache.buildCacheKey(
            listOf(NavPoint(36.75381, 3.05881), NavPoint(36.77004, 3.07004)),
            TravelProfile.DRIVING
        )
        assertEquals(keyA, keyB)

        val cache = NavigationRouteCache(context)
        val samplePts = listOf(NavPoint(36.7538, 3.0588), NavPoint(36.7700, 3.0700))
        val realRoute = InAppNavigationEngine.buildDirectFallbackRoute(
            samplePts,
            TravelProfile.DRIVING
        ).copy(isOfflineDirectFallback = false)

        cache.save(samplePts, TravelProfile.DRIVING, listOf(realRoute))
        assertTrue(cache.load(samplePts, TravelProfile.DRIVING)?.size == 1)
        assertNull(cache.load(samplePts, TravelProfile.DRIVING, maxAgeMs = -1L))

        for (i in 0 until 27) {
            val pts = listOf(
                NavPoint(36.7000 + i * 0.001, 3.0000),
                NavPoint(36.8000 + i * 0.001, 3.1000)
            )
            val route = InAppNavigationEngine.buildDirectFallbackRoute(pts, TravelProfile.DRIVING)
                .copy(isOfflineDirectFallback = false)
            cache.save(pts, TravelProfile.DRIVING, listOf(route))
        }

        val routeKeysCount = prefs.all.keys.count { it != "last_route_key" }
        assertTrue("Expected LRU cache capped at <= 25 entries, found $routeKeysCount", routeKeysCount <= 25)
    }

    @Test
    fun `pinWakeRepository enforces canonical slot uniqueness, snooze cooldown, and dynamic alert expiry`() =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
                .allowMainThreadQueries()
                .build()
            try {
                val repo = PinWakeRepository(
                    geoAlarmDao = db.geoAlarmDao(),
                    tripHistoryDao = db.tripHistoryDao(),
                    nominatimApi = NominatimApiService.create(),
                    trackingStateManager = TrackingStateManager(),
                    roadAlertDao = db.roadAlertDao()
                )

                val firstHomeId = repo.saveAlarm(
                    GeoAlarmEntity(
                        title = "Old Home",
                        address = "Algiers 1",
                        latitude = 36.7500,
                        longitude = 3.0500,
                        radiusMeters = 500,
                        isActive = true,
                        isFavorite = true,
                        favoriteCategory = FavoriteCategory.HOME
                    )
                )
                val secondHomeId = repo.saveAlarm(
                    GeoAlarmEntity(
                        title = "New Home",
                        address = "Algiers 2",
                        latitude = 36.7600,
                        longitude = 3.0600,
                        radiusMeters = 450,
                        isActive = true,
                        isFavorite = true,
                        favoriteCategory = FavoriteCategory.HOME
                    )
                )

                val demotedOldHome = repo.getAlarmById(firstHomeId)!!
                val canonicalNewHome = repo.getAlarmById(secondHomeId)!!
                assertEquals(FavoriteCategory.CUSTOM, demotedOldHome.favoriteCategory)
                assertEquals(FavoriteCategory.HOME, canonicalNewHome.favoriteCategory)

                // User is 180m from pin inside 500m radius; +500m snooze shrinks radius & sets 5m cooldown
                val beforeSnoozeMs = System.currentTimeMillis()
                repo.applySnooze(canonicalNewHome, currentDistanceMeters = 180f, snoozeMeters = 500)
                val afterSnooze = repo.getAlarmById(secondHomeId)!!
                assertTrue(afterSnooze.radiusMeters < canonicalNewHome.radiusMeters)
                assertTrue(
                    "Expected 5-minute cooldown when still inside shrunk zone",
                    afterSnooze.snoozedUntilMs >= beforeSnoozeMs + 250_000L
                )

                // Expired road alert is filtered dynamically by activeRoadAlerts even after insert
                val now = System.currentTimeMillis()
                db.roadAlertDao().insertAlert(
                    RoadAlertEntity(
                        type = RoadAlertType.TRAFFIC,
                        latitude = 36.751,
                        longitude = 3.051,
                        createdAt = now - 60_000L,
                        expiresAt = now - 5_000L
                    )
                )
                val validId = db.roadAlertDao().insertAlert(
                    RoadAlertEntity(
                        type = RoadAlertType.POLICE,
                        latitude = 36.752,
                        longitude = 3.052,
                        createdAt = now,
                        expiresAt = now + 60_000L
                    )
                )
                val activeAlerts = repo.activeRoadAlerts.first()
                assertEquals(1, activeAlerts.size)
                assertEquals(validId, activeAlerts.first().id)
            } finally {
                db.close()
            }
        }

    @Test
    fun `inAppNavigationEngine blends live speed ETA and prevents false arrival on flyover`() {
        val start = NavPoint(36.7500, 3.0500)
        val loopApex = NavPoint(36.7600, 3.0500) // ~1.11 km north
        val endNearStart = NavPoint(36.7501, 3.0500) // ~11 m from start

        val steps = listOf(
            NavStep(
                index = 0,
                type = "depart",
                modifier = "straight",
                streetName = "Loop Road",
                exitNumber = null,
                distanceMeters = 1110.0,
                durationSeconds = 90.0,
                maneuverPoint = start,
                bearingAfter = 0f,
                iconType = ManeuverIconType.STRAIGHT
            ),
            NavStep(
                index = 1,
                type = "arrive",
                modifier = null,
                streetName = "Loop End",
                exitNumber = null,
                distanceMeters = 1100.0,
                durationSeconds = 90.0,
                maneuverPoint = endNearStart,
                bearingAfter = 180f,
                iconType = ManeuverIconType.ARRIVE
            )
        )
        val route = NavRoute(
            profile = TravelProfile.DRIVING,
            points = listOf(start, loopApex, endNearStart),
            steps = steps,
            totalDistanceMeters = 2210.0,
            totalDurationSeconds = 180.0,
            isOfflineDirectFallback = false
        )

        val startProgress = InAppNavigationEngine.computeProgress(
            route = route,
            currentLat = start.latitude,
            currentLon = start.longitude,
            currentSpeedMps = 20f,
            geofenceRadiusMeters = 100
        )

        assertFalse(
            "Flyover near destination at route start must not falsely mark arrival",
            startProgress.hasArrived
        )
        assertTrue(startProgress.remainingDistanceMeters > 2000f)
        assertTrue(startProgress.isLiveSpeedEta)
        // modelEta ~ 180s, speedEta ~ 2210/20 = 110s -> blended ~ 0.65*180 + 0.35*110 = 155s
        assertTrue(
            "Expected blended ETA between 140s and 170s, got ${startProgress.remainingDurationSeconds}",
            startProgress.remainingDurationSeconds in 140L..170L
        )
    }

    @Test
    fun `slideToDismissView supports RTL layout direction and TalkBack performClick dismissal`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val slider = SlideToDismissView(context)
        slider.layoutDirection = View.LAYOUT_DIRECTION_RTL
        slider.measure(
            View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(136, View.MeasureSpec.EXACTLY)
        )
        slider.layout(0, 0, 600, 136)

        var dismissedCount = 0
        slider.onDismissListener = { dismissedCount += 1 }

        assertTrue(slider.isClickable)
        assertTrue(slider.isFocusable)
        assertTrue(slider.performClick())
        assertEquals(1, dismissedCount)
    }

    @Test
    fun `all xml layouts allow RTL natively without hardcoded ltr layoutDirection`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val androidNs = "http://schemas.android.com/apk/res/android"
        val layoutFields = R.layout::class.java.fields.filter { it.type == Int::class.javaPrimitiveType }
        assertTrue(layoutFields.isNotEmpty())

        for (field in layoutFields) {
            val layoutId = field.getInt(null)
            val parser = context.resources.getLayout(layoutId)
            var event = parser.eventType
            while (event != XmlPullParser.END_DOCUMENT) {
                if (event == XmlPullParser.START_TAG) {
                    val dir = parser.getAttributeValue(androidNs, "layoutDirection")
                    assertFalse(
                        "Layout ${field.name} unexpectedly forces android:layoutDirection=ltr",
                        "ltr".equals(dir, ignoreCase = true)
                    )
                }
                event = parser.next()
            }
            parser.close()
        }
    }
}
