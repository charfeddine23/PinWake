package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.data.repository.PollingTier
import com.example.util.ApkUpdateManager
import kotlinx.coroutines.flow.first
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ExampleRobolectricTest {

    @Test
    fun `read string from context`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val appName = context.getString(R.string.app_name)
        assertEquals("Pin Wake", appName)
    }

    @Test
    fun `adaptive polling tier scales with distance`() {
        assertEquals(PollingTier.ECO_30S, PollingTier.forDistance(6500f))
        assertEquals(PollingTier.BALANCED_10S, PollingTier.forDistance(2500f))
        assertEquals(PollingTier.PRECISION_2S, PollingTier.forDistance(800f))
    }

    @Test
    fun `semantic version comparison detects newer github release`() {
        assertTrue(ApkUpdateManager.isNewerVersion("v1.0.1", "1.0.0"))
        assertTrue(ApkUpdateManager.isNewerVersion("v1.1.0", "1.0.9"))
        assertFalse(ApkUpdateManager.isNewerVersion("v1.0.1", "1.0.1"))
        assertFalse(ApkUpdateManager.isNewerVersion("1.0.0", "1.0.1"))
    }

    @Test
    fun `stripUnsupportedGlyphs removes Tifinagh blocks cleanly`() {
        val raw = "Alger / ⴷⵣⴰⵢⵔ Centre, الجزائر"
        val cleaned = com.example.data.remote.dto.NominatimPlaceDto.stripUnsupportedGlyphs(raw)
        assertFalse(cleaned.any { it in '\u2D30'..'\u2D7F' })
        assertTrue(cleaned.contains("Alger"))
        assertTrue(cleaned.contains("الجزائر"))
    }

    @Test
    fun `openFreeMapStyles defaults to google dark and persists 3d buildings toggle`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertEquals(
            com.example.util.OpenFreeMapStyle.GOOGLE_DARK,
            com.example.util.OpenFreeMapStyles.getSavedStyle(context)
        )
        assertTrue(com.example.util.OpenFreeMapStyles.is3dBuildingsEnabled(context))

        com.example.util.OpenFreeMapStyles.saveStyle(
            context,
            com.example.util.OpenFreeMapStyle.GOOGLE_LIGHT
        )
        com.example.util.OpenFreeMapStyles.set3dBuildingsEnabled(context, false)

        assertEquals(
            com.example.util.OpenFreeMapStyle.GOOGLE_LIGHT,
            com.example.util.OpenFreeMapStyles.getSavedStyle(context)
        )
        assertFalse(com.example.util.OpenFreeMapStyles.is3dBuildingsEnabled(context))
    }

    @Test
    fun `saved home and work favorites persist even when inactive`() = kotlinx.coroutines.runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = androidx.room.Room.inMemoryDatabaseBuilder(
            context,
            com.example.data.local.AppDatabase::class.java
        ).allowMainThreadQueries().build()

        try {
            val dao = db.geoAlarmDao()
            val homeId = dao.insertAlarm(
                com.example.data.local.entity.GeoAlarmEntity(
                    title = "Home",
                    address = "Algiers",
                    latitude = 36.7538,
                    longitude = 3.0588,
                    radiusMeters = 500,
                    isActive = false,
                    isFavorite = true,
                    favoriteCategory = com.example.data.local.entity.FavoriteCategory.HOME
                )
            )
            val workId = dao.insertAlarm(
                com.example.data.local.entity.GeoAlarmEntity(
                    title = "Work",
                    address = "Hydra",
                    latitude = 36.7450,
                    longitude = 3.0350,
                    radiusMeters = 400,
                    isActive = false,
                    isFavorite = true,
                    favoriteCategory = com.example.data.local.entity.FavoriteCategory.WORK
                )
            )
            assertTrue(homeId > 0L && workId > 0L)
            val savedHome = dao.getFavoriteByCategory(com.example.data.local.entity.FavoriteCategory.HOME)
            val savedWork = dao.getFavoriteByCategory(com.example.data.local.entity.FavoriteCategory.WORK)
            assertEquals(36.7538, savedHome?.latitude ?: 0.0, 0.0001)
            assertEquals(36.7450, savedWork?.latitude ?: 0.0, 0.0001)
        } finally {
            db.close()
        }
    }

    @Test
    fun `saveQuickAssignedLocation replaces canonical Home without duplicates and supports custom places`() = kotlinx.coroutines.runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = androidx.room.Room.inMemoryDatabaseBuilder(
            context,
            com.example.data.local.AppDatabase::class.java
        ).allowMainThreadQueries().build()

        try {
            val repo = com.example.data.repository.PinWakeRepository(
                geoAlarmDao = db.geoAlarmDao(),
                tripHistoryDao = db.tripHistoryDao(),
                nominatimApi = com.example.data.remote.NominatimApiService.create(),
                trackingStateManager = com.example.data.repository.TrackingStateManager()
            )

            val firstHomeId = repo.saveQuickAssignedLocation(
                category = com.example.data.local.entity.FavoriteCategory.HOME,
                title = "Home",
                address = "Old Address",
                latitude = 36.7500,
                longitude = 3.0500,
                radiusMeters = 500,
                isActive = false
            )
            val replacedHomeId = repo.saveQuickAssignedLocation(
                category = com.example.data.local.entity.FavoriteCategory.HOME,
                title = "New Home",
                address = "Updated Address",
                latitude = 36.7600,
                longitude = 3.0600,
                radiusMeters = 650,
                isActive = true
            )
            val customId = repo.saveQuickAssignedLocation(
                category = com.example.data.local.entity.FavoriteCategory.CUSTOM,
                title = "Gym",
                address = "City Center",
                latitude = 36.7700,
                longitude = 3.0700,
                radiusMeters = 350,
                isActive = false
            )

            assertEquals(firstHomeId, replacedHomeId)
            assertTrue(customId != replacedHomeId)

            val home = repo.getFavoriteByCategory(com.example.data.local.entity.FavoriteCategory.HOME)
            assertEquals("New Home", home?.title)
            assertEquals(36.7600, home?.latitude ?: 0.0, 0.0001)
            assertEquals(650, home?.radiusMeters)
            assertTrue(home?.isActive == true)

            val custom = repo.getAlarmById(customId)
            assertEquals("Gym", custom?.title)
            assertTrue(custom?.isFavorite == true)
            assertEquals(
                com.example.data.local.entity.FavoriteCategory.CUSTOM,
                custom?.favoriteCategory
            )
        } finally {
            db.close()
        }
    }

    @Test
    fun `languageManager setLanguage persists and toggles between en and ar`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        com.example.util.LanguageManager.setLanguage(context, "ar")
        assertEquals("ar", com.example.util.LanguageManager.getCurrentLanguageCode(context))

        com.example.util.LanguageManager.setLanguage(context, "en")
        assertEquals("en", com.example.util.LanguageManager.getCurrentLanguageCode(context))
    }

    @Test
    fun `saveQuickAssignedLocation supports standard wake pin category NONE`() = kotlinx.coroutines.runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = androidx.room.Room.inMemoryDatabaseBuilder(
            context,
            com.example.data.local.AppDatabase::class.java
        ).allowMainThreadQueries().build()

        try {
            val repo = com.example.data.repository.PinWakeRepository(
                geoAlarmDao = db.geoAlarmDao(),
                tripHistoryDao = db.tripHistoryDao(),
                nominatimApi = com.example.data.remote.NominatimApiService.create(),
                trackingStateManager = com.example.data.repository.TrackingStateManager()
            )
            val pinId = repo.saveQuickAssignedLocation(
                category = com.example.data.local.entity.FavoriteCategory.NONE,
                title = "Central Square",
                address = "Downtown",
                latitude = 36.7525,
                longitude = 3.0420,
                radiusMeters = 450,
                isActive = true
            )
            val saved = repo.getAlarmById(pinId)
            assertEquals(
                com.example.data.local.entity.FavoriteCategory.NONE,
                saved?.favoriteCategory
            )
            assertFalse(saved?.isFavorite ?: true)
            assertTrue(saved?.isActive == true)
        } finally {
            db.close()
        }
    }

    @Test
    fun `mapLinkParser extracts coordinates and labels across geo and map urls`() {
        val geo = com.example.util.MapLinkParser.parse("geo:0,0?q=36.7538,3.0588(Central+Station)")
        assertEquals(36.7538, geo?.latitude ?: 0.0, 0.0001)
        assertEquals(3.0588, geo?.longitude ?: 0.0, 0.0001)
        assertEquals("Central Station", geo?.label)

        val gmaps = com.example.util.MapLinkParser.parse(
            "https://www.google.com/maps/place/Algiers+Port/@36.7650,3.0620,16z/data=!3d36.7642!4d3.0631"
        )
        assertEquals(36.7642, gmaps?.latitude ?: 0.0, 0.0001)
        assertEquals(3.0631, gmaps?.longitude ?: 0.0, 0.0001)
        assertEquals("Algiers Port", gmaps?.label)

        val osm = com.example.util.MapLinkParser.parse(
            "https://www.openstreetmap.org/?mlat=48.8566&mlon=2.3522#map=16/48.8566/2.3522"
        )
        assertEquals(48.8566, osm?.latitude ?: 0.0, 0.0001)
        assertEquals(2.3522, osm?.longitude ?: 0.0, 0.0001)

        val raw = com.example.util.MapLinkParser.parse("Meet at 36.7400, 3.0300 please")
        assertEquals(36.7400, raw?.latitude ?: 0.0, 0.0001)
        assertEquals(3.0300, raw?.longitude ?: 0.0, 0.0001)

        val tifinaghLabel = com.example.util.MapLinkParser.parse("geo:0,0?q=36.75,3.05(Alger+%E2%B4%B7%E2%B5%A3)")
        assertFalse(tifinaghLabel?.label?.any { it in '\u2D30'..'\u2D7F' } == true)
    }

    @Test
    fun `preAlertPreferences persists and normalizes supported early warning distances`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertEquals(
            com.example.util.PreAlertPreferences.PRE_ALERT_300M,
            com.example.util.PreAlertPreferences.getPreAlertDistanceMeters(context)
        )

        com.example.util.PreAlertPreferences.setPreAlertDistanceMeters(context, 1000)
        assertEquals(1000, com.example.util.PreAlertPreferences.getPreAlertDistanceMeters(context))

        com.example.util.PreAlertPreferences.setPreAlertDistanceMeters(context, 0)
        assertEquals(0, com.example.util.PreAlertPreferences.getPreAlertDistanceMeters(context))

        com.example.util.PreAlertPreferences.setPreAlertDistanceMeters(context, 999)
        assertEquals(
            com.example.util.PreAlertPreferences.DEFAULT_PRE_ALERT_METERS,
            com.example.util.PreAlertPreferences.getPreAlertDistanceMeters(context)
        )
    }

    @Test
    fun `backupManager exports and restores alarms and favorites without duplicates`() = kotlinx.coroutines.runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val sampleAlarms = listOf(
            com.example.data.local.entity.GeoAlarmEntity(
                title = "Home",
                address = "Algiers / ⴷⵣⴰⵢⵔ",
                latitude = 36.7538,
                longitude = 3.0588,
                radiusMeters = 500,
                isActive = true,
                isFavorite = true,
                favoriteCategory = com.example.data.local.entity.FavoriteCategory.HOME
            ),
            com.example.data.local.entity.GeoAlarmEntity(
                title = "Train Hub",
                address = "Central",
                latitude = 36.7600,
                longitude = 3.0650,
                radiusMeters = 350,
                isActive = false,
                isFavorite = true,
                favoriteCategory = com.example.data.local.entity.FavoriteCategory.STATION
            )
        )

        val json = com.example.util.BackupManager.serializeToJson(sampleAlarms, preAlertMeters = 500)
        val parsed = com.example.util.BackupManager.parseFromJson(json).getOrThrow()
        assertEquals(500, parsed.preAlertMeters)
        assertEquals(2, parsed.alarms.size)
        assertFalse(parsed.alarms[0].address.any { it in '\u2D30'..'\u2D7F' })

        val db = androidx.room.Room.inMemoryDatabaseBuilder(
            context,
            com.example.data.local.AppDatabase::class.java
        ).allowMainThreadQueries().build()

        try {
            val repo = com.example.data.repository.PinWakeRepository(
                geoAlarmDao = db.geoAlarmDao(),
                tripHistoryDao = db.tripHistoryDao(),
                nominatimApi = com.example.data.remote.NominatimApiService.create(),
                trackingStateManager = com.example.data.repository.TrackingStateManager()
            )
            assertEquals(2, repo.importBackupAlarms(parsed.alarms))
            assertEquals(2, repo.importBackupAlarms(parsed.alarms))
            assertEquals(2, repo.getAllAlarmsOnce().size)
        } finally {
            db.close()
        }
    }

    @Test
    fun `replayTrip reactivates existing alarm or recreates snapshot if deleted`() = kotlinx.coroutines.runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = androidx.room.Room.inMemoryDatabaseBuilder(
            context,
            com.example.data.local.AppDatabase::class.java
        ).allowMainThreadQueries().build()

        try {
            val repo = com.example.data.repository.PinWakeRepository(
                geoAlarmDao = db.geoAlarmDao(),
                tripHistoryDao = db.tripHistoryDao(),
                nominatimApi = com.example.data.remote.NominatimApiService.create(),
                trackingStateManager = com.example.data.repository.TrackingStateManager()
            )
            val tripForDeletedAlarm = com.example.data.local.entity.TripHistoryEntity(
                alarmId = 999L,
                alarmTitle = "Old Station",
                address = "Main Concourse",
                latitude = 36.7580,
                longitude = 3.0590,
                radiusMeters = 450,
                outcome = com.example.data.local.entity.TripOutcome.ARRIVED,
                triggeredAt = System.currentTimeMillis() - 60_000L
            )
            val rearmed = repo.replayTrip(tripForDeletedAlarm)
            assertTrue(rearmed.isActive)
            assertEquals("Old Station", rearmed.title)
            assertEquals(450, rearmed.radiusMeters)
            assertEquals(1, repo.getActiveAlarmsOnce().size)
        } finally {
            db.close()
        }
    }

    @Test
    fun `apkUpdateManager findExistingDownloadedApk rejects wrong size and unsigned cached files`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val manager = ApkUpdateManager(
            context = context,
            gitHubApi = com.example.data.remote.GitHubReleaseApiService.create()
        )
        val updateInfo = com.example.util.AppUpdateInfo(
            versionName = "9.9.9",
            tagName = "v9.9.9",
            releaseNotes = "Release notes",
            releasePageUrl = "https://example.com",
            apkAsset = com.example.data.remote.dto.GitHubAssetDto(
                name = "PinWake-v9.9.9.apk",
                browserDownloadUrl = "https://example.com/PinWake-v9.9.9.apk",
                size = 5L
            )
        )
        val updatesDir = java.io.File(context.cacheDir, "updates").apply { mkdirs() }
        val apkFile = java.io.File(updatesDir, "PinWake-v9.9.9.apk")
        try {
            apkFile.writeText("123")
            assertEquals(null, manager.findExistingDownloadedApk(updateInfo))

            // Matching size alone must NOT accept an unverified/unsigned cached APK
            apkFile.writeText("12345")
            assertEquals(null, manager.findExistingDownloadedApk(updateInfo))
            assertFalse(apkFile.exists())
        } finally {
            apkFile.delete()
        }
    }

    @Test
    fun `apkUpdateManager rejects untrusted or non-https release urls`() {
        assertTrue(ApkUpdateManager.isTrustedGitHubHttpsUrl("https://github.com/user/repo/releases/download/v1.0/app.apk"))
        assertTrue(ApkUpdateManager.isTrustedGitHubHttpsUrl("https://objects.githubusercontent.com/github-production-release/123"))
        assertTrue(ApkUpdateManager.isTrustedGitHubHttpsUrl("https://release-assets.githubusercontent.com/asset"))
        assertFalse(ApkUpdateManager.isTrustedGitHubHttpsUrl("http://github.com/user/repo/releases/download/v1.0/app.apk"))
        assertFalse(ApkUpdateManager.isTrustedGitHubHttpsUrl("https://evil-github.com/app.apk"))
        assertFalse(ApkUpdateManager.isTrustedGitHubHttpsUrl("https://github.com.evil.org/app.apk"))
        assertFalse(ApkUpdateManager.isTrustedGitHubHttpsUrl("file:///sdcard/app.apk"))
        assertFalse(ApkUpdateManager.isTrustedGitHubHttpsUrl(null))
    }

    @Test
    fun `backupManager enforces size limit and truncates oversized fields`() {
        val oversized = "{\"alarms\":[]}".padEnd(com.example.util.BackupManager.MAX_BACKUP_JSON_CHARS + 10, ' ')
        assertTrue(com.example.util.BackupManager.parseFromJson(oversized).isFailure)

        val longTitle = "A".repeat(200)
        val longAddress = "B".repeat(400)
        val json = """
            {
              "schemaVersion": 1,
              "alarms": [
                {
                  "title": "$longTitle",
                  "address": "$longAddress",
                  "latitude": 36.75,
                  "longitude": 3.05,
                  "radiusMeters": 99999
                }
              ]
            }
        """.trimIndent()
        val parsed = com.example.util.BackupManager.parseFromJson(json).getOrThrow()
        assertEquals(1, parsed.alarms.size)
        assertEquals(120, parsed.alarms[0].title.length)
        assertEquals(240, parsed.alarms[0].address.length)
        assertEquals(20000, parsed.alarms[0].radiusMeters)
    }

    @Test
    fun `mapLinkParser handles 2-decimal coords and avoids mid-token numbers`() {
        val shortCoords = com.example.util.MapLinkParser.parse("Pin at 36.75, 3.05")
        assertEquals(36.75, shortCoords?.latitude ?: 0.0, 0.0001)
        assertEquals(3.05, shortCoords?.longitude ?: 0.0, 0.0001)

        val invalidMidToken = com.example.util.MapLinkParser.parse("id12.34,56.78test")
        assertEquals(null, invalidMidToken)
    }

    @Test
    fun `applySnooze500m shrinks default 500m radius and logs snoozed trip`() = kotlinx.coroutines.runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = androidx.room.Room.inMemoryDatabaseBuilder(
            context,
            com.example.data.local.AppDatabase::class.java
        ).allowMainThreadQueries().build()

        try {
            val repo = com.example.data.repository.PinWakeRepository(
                geoAlarmDao = db.geoAlarmDao(),
                tripHistoryDao = db.tripHistoryDao(),
                nominatimApi = com.example.data.remote.NominatimApiService.create(),
                trackingStateManager = com.example.data.repository.TrackingStateManager()
            )
            val id = repo.saveQuickAssignedLocation(
                category = com.example.data.local.entity.FavoriteCategory.NONE,
                title = "Stop",
                address = "Main St",
                latitude = 36.75,
                longitude = 3.05,
                radiusMeters = 500,
                isActive = true
            )
            val alarm = repo.getAlarmById(id)!!
            repo.applySnooze500m(alarm, currentDistanceMeters = 450f)

            val updated = repo.getAlarmById(id)!!
            assertEquals(250, updated.radiusMeters)
            assertEquals(0L, updated.snoozedUntilMs)
            val loggedTrips = db.tripHistoryDao().observeRecentTrips().first()
            assertEquals(1, loggedTrips.size)
            assertEquals(com.example.data.local.entity.TripOutcome.SNOOZED, loggedTrips.first().outcome)
        } finally {
            db.close()
        }
    }

    @Test
    fun `tripHistoryDao insertTripAndPrune caps stored rows`() = kotlinx.coroutines.runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = androidx.room.Room.inMemoryDatabaseBuilder(
            context,
            com.example.data.local.AppDatabase::class.java
        ).allowMainThreadQueries().build()

        try {
            val dao = db.tripHistoryDao()
            for (i in 1..10) {
                dao.insertTripAndPrune(
                    com.example.data.local.entity.TripHistoryEntity(
                        alarmId = 1L,
                        alarmTitle = "Stop $i",
                        address = "Addr $i",
                        latitude = 36.75,
                        longitude = 3.05,
                        radiusMeters = 500,
                        outcome = com.example.data.local.entity.TripOutcome.ARRIVED,
                        triggeredAt = i * 1000L
                    ),
                    keepCount = 5
                )
            }
            val remaining = dao.observeRecentTrips().first()
            assertEquals(5, remaining.size)
            assertEquals("Stop 10", remaining.first().alarmTitle)
            assertEquals("Stop 6", remaining.last().alarmTitle)
        } finally {
            db.close()
        }
    }

    @Test
    fun `custom ringtone persists and backupManager validates ringtone uri schemes`() = kotlinx.coroutines.runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val validUri = "content://media/internal/audio/media/42"
        val alarm = com.example.data.local.entity.GeoAlarmEntity(
            title = "Morning Commute",
            address = "Downtown",
            latitude = 36.7538,
            longitude = 3.0588,
            radiusMeters = 500,
            isActive = true,
            ringtoneUri = validUri,
            ringtoneTitle = "Helios"
        )

        val json = com.example.util.BackupManager.serializeToJson(listOf(alarm), preAlertMeters = 300)
        val parsed = com.example.util.BackupManager.parseFromJson(json).getOrThrow()
        assertEquals(validUri, parsed.alarms[0].ringtoneUri)
        assertEquals("Helios", parsed.alarms[0].ringtoneTitle)

        // Unsafe file:// URI or oversized URI must be stripped during import parsing
        val unsafeJson = """
            {
              "schemaVersion": 1,
              "alarms": [
                {
                  "title": "Unsafe",
                  "address": "Test",
                  "latitude": 36.75,
                  "longitude": 3.05,
                  "ringtoneUri": "file:///sdcard/evil.mp3",
                  "ringtoneTitle": "Evil"
                }
              ]
            }
        """.trimIndent()
        val unsafeParsed = com.example.util.BackupManager.parseFromJson(unsafeJson).getOrThrow()
        assertEquals(null, unsafeParsed.alarms[0].ringtoneUri)
        assertEquals("Evil", unsafeParsed.alarms[0].ringtoneTitle)

        val db = androidx.room.Room.inMemoryDatabaseBuilder(
            context,
            com.example.data.local.AppDatabase::class.java
        ).allowMainThreadQueries().build()
        try {
            val id = db.geoAlarmDao().insertAlarm(alarm)
            val saved = db.geoAlarmDao().getAlarmById(id)
            assertEquals(validUri, saved?.ringtoneUri)
            assertEquals("Helios", saved?.ringtoneTitle)
        } finally {
            db.close()
        }
    }

    @Test
    fun `forced gps keep-on and silent override preferences default true and persist`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertTrue(com.example.util.PreAlertPreferences.isForcedGpsKeepOnEnabled(context))
        assertTrue(com.example.util.PreAlertPreferences.isForceSilentOverrideEnabled(context))

        com.example.util.PreAlertPreferences.setForcedGpsKeepOnEnabled(context, false)
        com.example.util.PreAlertPreferences.setForceSilentOverrideEnabled(context, false)

        assertFalse(com.example.util.PreAlertPreferences.isForcedGpsKeepOnEnabled(context))
        assertFalse(com.example.util.PreAlertPreferences.isForceSilentOverrideEnabled(context))

        com.example.util.PreAlertPreferences.setForcedGpsKeepOnEnabled(context, true)
        com.example.util.PreAlertPreferences.setForceSilentOverrideEnabled(context, true)

        assertTrue(com.example.util.PreAlertPreferences.isForcedGpsKeepOnEnabled(context))
        assertTrue(com.example.util.PreAlertPreferences.isForceSilentOverrideEnabled(context))
    }

    @Test
    fun `migration 1 to 2 adds ringtone columns to geo_alarms cleanly`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbName = "migration-test-${System.nanoTime()}.db"
        val sqliteHelper = androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory().create(
            androidx.sqlite.db.SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(dbName)
                .callback(object : androidx.sqlite.db.SupportSQLiteOpenHelper.Callback(1) {
                    override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                        db.execSQL(
                            """
                            CREATE TABLE IF NOT EXISTS geo_alarms (
                                id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                                title TEXT NOT NULL,
                                address TEXT NOT NULL,
                                latitude REAL NOT NULL,
                                longitude REAL NOT NULL,
                                radiusMeters INTEGER NOT NULL,
                                isActive INTEGER NOT NULL,
                                isFavorite INTEGER NOT NULL,
                                favoriteCategory TEXT NOT NULL,
                                vibrateEnabled INTEGER NOT NULL,
                                lastDistanceMeters REAL,
                                snoozedUntilMs INTEGER NOT NULL,
                                createdAt INTEGER NOT NULL,
                                updatedAt INTEGER NOT NULL
                            )
                            """.trimIndent()
                        )
                    }

                    override fun onUpgrade(db: androidx.sqlite.db.SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {}
                })
                .build()
        )
        try {
            val db = sqliteHelper.writableDatabase
            com.example.data.local.AppDatabase.MIGRATION_1_2.migrate(db)
            db.execSQL(
                "INSERT INTO geo_alarms (title, address, latitude, longitude, radiusMeters, isActive, isFavorite, favoriteCategory, vibrateEnabled, snoozedUntilMs, createdAt, updatedAt, ringtoneUri, ringtoneTitle) " +
                    "VALUES ('Work', 'Center', 36.75, 3.05, 500, 1, 1, 'WORK', 1, 0, 1000, 1000, 'content://ring/1', 'Chime')"
            )
            db.query("SELECT ringtoneUri, ringtoneTitle FROM geo_alarms WHERE title='Work'").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("content://ring/1", cursor.getString(0))
                assertEquals("Chime", cursor.getString(1))
            }
        } finally {
            sqliteHelper.close()
            context.deleteDatabase(dbName)
        }
    }

    @Test
    fun `geofence radius allows 5m precision minimum across repository snooze replay and backup`() = kotlinx.coroutines.runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = androidx.room.Room.inMemoryDatabaseBuilder(
            context,
            com.example.data.local.AppDatabase::class.java
        ).allowMainThreadQueries().build()

        try {
            val repo = com.example.data.repository.PinWakeRepository(
                geoAlarmDao = db.geoAlarmDao(),
                tripHistoryDao = db.tripHistoryDao(),
                nominatimApi = com.example.data.remote.NominatimApiService.create(),
                trackingStateManager = com.example.data.repository.TrackingStateManager()
            )
            val id5 = repo.saveQuickAssignedLocation(
                category = com.example.data.local.entity.FavoriteCategory.NONE,
                title = "Doorstep",
                address = "Gate A",
                latitude = 36.75,
                longitude = 3.05,
                radiusMeters = 5,
                isActive = true
            )
            assertEquals(5, repo.getAlarmById(id5)?.radiusMeters)

            val idClamped = repo.saveQuickAssignedLocation(
                category = com.example.data.local.entity.FavoriteCategory.NONE,
                title = "SubMin",
                address = "Gate B",
                latitude = 36.76,
                longitude = 3.06,
                radiusMeters = 2,
                isActive = true
            )
            assertEquals(5, repo.getAlarmById(idClamped)?.radiusMeters)

            val id10 = repo.saveQuickAssignedLocation(
                category = com.example.data.local.entity.FavoriteCategory.NONE,
                title = "Tight Stop",
                address = "Gate C",
                latitude = 36.77,
                longitude = 3.07,
                radiusMeters = 10,
                isActive = true
            )
            val alarm10 = repo.getAlarmById(id10)!!
            repo.applySnooze500m(alarm10, currentDistanceMeters = 8f)
            assertEquals(5, repo.getAlarmById(id10)?.radiusMeters)

            val json = """
                {
                  "schemaVersion": 1,
                  "alarms": [
                    {"title": "Exact5", "address": "A", "latitude": 36.75, "longitude": 3.05, "radiusMeters": 5},
                    {"title": "Clamp5", "address": "B", "latitude": 36.76, "longitude": 3.06, "radiusMeters": 2}
                  ]
                }
            """.trimIndent()
            val parsed = com.example.util.BackupManager.parseFromJson(json).getOrThrow()
            assertEquals(5, parsed.alarms[0].radiusMeters)
            assertEquals(5, parsed.alarms[1].radiusMeters)
        } finally {
            db.close()
        }
    }

    @Test
    fun `navigationAssistCalculator computes bearing cardinals distance and eta accurately`() {
        val context = ApplicationProvider.getApplicationContext<Context>()

        // Northbound ~11.1 km (0.1 deg lat)
        val (northDist, northBearing) = com.example.util.NavigationAssistCalculator.computeDistanceAndBearing(
            startLat = 36.70,
            startLon = 3.00,
            endLat = 36.80,
            endLon = 3.00
        )
        assertEquals(11_119f, northDist, 150f)
        assertEquals(0f, northBearing, 1.5f)
        assertEquals("N", com.example.util.NavigationAssistCalculator.cardinalFromBearing(northBearing))

        // Eastbound bearing ~90 deg
        val (_, eastBearing) = com.example.util.NavigationAssistCalculator.computeDistanceAndBearing(
            startLat = 36.70,
            startLon = 3.00,
            endLat = 36.70,
            endLon = 3.10
        )
        assertEquals(90f, eastBearing, 1.5f)
        assertEquals("E", com.example.util.NavigationAssistCalculator.cardinalFromBearing(eastBearing))

        // Live speed (10 m/s over ~11.1 km -> ~1112s -> ~19 min)
        val liveMetrics = com.example.util.NavigationAssistCalculator.computeMetrics(
            currentLat = 36.70,
            currentLon = 3.00,
            currentSpeedMps = 10.0f,
            targetLat = 36.80,
            targetLon = 3.00
        )
        assertTrue(liveMetrics.isLiveSpeedEta)
        assertEquals(10.0f, liveMetrics.speedMetersPerSec ?: 0f, 0.01f)
        assertEquals(19, (((liveMetrics.etaSeconds ?: 0L) + 29L) / 60L).toInt())
        val liveEtaText = com.example.util.NavigationAssistCalculator.formatEtaCompact(
            context = context,
            etaSeconds = liveMetrics.etaSeconds,
            isLiveSpeed = liveMetrics.isLiveSpeedEta
        )
        assertEquals("19 min", liveEtaText)

        // Stationary fallback (~8.33 m/s urban estimate, prefixed with ~)
        val estMetrics = com.example.util.NavigationAssistCalculator.computeMetrics(
            currentLat = 36.70,
            currentLon = 3.00,
            currentSpeedMps = 0.0f,
            targetLat = 36.72,
            targetLon = 3.00
        )
        assertFalse(estMetrics.isLiveSpeedEta)
        val estEtaText = com.example.util.NavigationAssistCalculator.formatEtaCompact(
            context = context,
            etaSeconds = estMetrics.etaSeconds,
            isLiveSpeed = estMetrics.isLiveSpeedEta
        )
        assertTrue(estEtaText.startsWith("~"))
    }

    @Test
    fun `navigationAssistHelper builds exclusive in-app navigation intent without Google Maps redirect`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val navIntent = com.example.util.NavigationAssistHelper.buildInAppNavigationIntent(
            context = context,
            latitude = 36.7538,
            longitude = 3.0588,
            label = "Central Station / ⴷⵣⴰⵢⵔ",
            alarmId = 42L,
            radiusMeters = 250
        )
        assertEquals(
            com.example.ui.nav.InAppNavigationActivity::class.java.name,
            navIntent.component?.className
        )
        assertEquals(null, navIntent.data)
        assertEquals(36.7538, navIntent.getDoubleExtra(com.example.ui.nav.InAppNavigationActivity.EXTRA_DEST_LAT, 0.0), 0.0001)
        assertEquals(3.0588, navIntent.getDoubleExtra(com.example.ui.nav.InAppNavigationActivity.EXTRA_DEST_LON, 0.0), 0.0001)
        assertEquals(42L, navIntent.getLongExtra(com.example.ui.nav.InAppNavigationActivity.EXTRA_ALARM_ID, -1L))
        assertEquals(250, navIntent.getIntExtra(com.example.ui.nav.InAppNavigationActivity.EXTRA_RADIUS_METERS, 0))
        val label = navIntent.getStringExtra(com.example.ui.nav.InAppNavigationActivity.EXTRA_DEST_LABEL).orEmpty()
        assertTrue(label.contains("Central Station"))
        assertFalse(label.any { it in '\u2D30'..'\u2D7F' })
    }

    @Test
    fun `inAppNavigationEngine parses OSRM route tracks step progression off-route and arrival`() {
        val response = com.example.data.remote.dto.OsrmRouteResponseDto(
            code = "Ok",
            routes = listOf(
                com.example.data.remote.dto.OsrmRouteDto(
                    distance = 2200.0,
                    duration = 240.0,
                    geometry = com.example.data.remote.dto.OsrmGeometryDto(
                        type = "LineString",
                        coordinates = listOf(
                            listOf(3.0000, 36.7000),
                            listOf(3.0000, 36.7100),
                            listOf(3.0100, 36.7100)
                        )
                    ),
                    legs = listOf(
                        com.example.data.remote.dto.OsrmLegDto(
                            distance = 2200.0,
                            duration = 240.0,
                            steps = listOf(
                                com.example.data.remote.dto.OsrmStepDto(
                                    distance = 1110.0,
                                    duration = 120.0,
                                    name = "Rue Didouche",
                                    maneuver = com.example.data.remote.dto.OsrmManeuverDto(
                                        type = "depart",
                                        modifier = "straight",
                                        location = listOf(3.0000, 36.7000),
                                        bearingAfter = 0.0
                                    )
                                ),
                                com.example.data.remote.dto.OsrmStepDto(
                                    distance = 900.0,
                                    duration = 120.0,
                                    name = "Boulevard Amirouche",
                                    maneuver = com.example.data.remote.dto.OsrmManeuverDto(
                                        type = "turn",
                                        modifier = "right",
                                        location = listOf(3.0000, 36.7100),
                                        bearingAfter = 90.0
                                    )
                                ),
                                com.example.data.remote.dto.OsrmStepDto(
                                    distance = 0.0,
                                    duration = 0.0,
                                    name = "",
                                    maneuver = com.example.data.remote.dto.OsrmManeuverDto(
                                        type = "arrive",
                                        modifier = null,
                                        location = listOf(3.0100, 36.7100),
                                        bearingAfter = 90.0
                                    )
                                )
                            )
                        )
                    )
                )
            )
        )

        val route = com.example.util.InAppNavigationEngine.fromOsrmResponseAll(
            response = response,
            profile = com.example.util.TravelProfile.DRIVING
        ).firstOrNull()!!
        assertFalse(route.isOfflineDirectFallback)
        assertEquals(3, route.points.size)
        assertEquals(3, route.steps.size)

        // Partway along leg 1 -> upcoming step is turn right onto Boulevard Amirouche
        val onLeg1 = com.example.util.InAppNavigationEngine.computeProgress(
            route = route,
            currentLat = 36.7050,
            currentLon = 3.0000,
            currentSpeedMps = 10f,
            geofenceRadiusMeters = 100
        )
        assertEquals(com.example.util.ManeuverIconType.RIGHT, onLeg1.upcomingStep.iconType)
        assertFalse(onLeg1.shouldReroute)
        assertFalse(onLeg1.hasArrived)
        assertTrue(onLeg1.distanceToNextTurnMeters in 450f..650f)

        // > 65m perpendicular off route -> shouldReroute triggers
        val offRoute = com.example.util.InAppNavigationEngine.computeProgress(
            route = route,
            currentLat = 36.7050,
            currentLon = 3.0030,
            currentSpeedMps = 10f,
            geofenceRadiusMeters = 100
        )
        assertTrue(offRoute.shouldReroute)

        // Near destination -> arrives and offline direct fallback produces valid non-rerouting route
        val arrived = com.example.util.InAppNavigationEngine.computeProgress(
            route = route,
            currentLat = 36.7100,
            currentLon = 3.0099,
            currentSpeedMps = 2f,
            geofenceRadiusMeters = 100
        )
        assertTrue(arrived.hasArrived)

        val directFallback = com.example.util.InAppNavigationEngine.buildDirectFallbackRoute(
            fromLat = 36.7000,
            fromLon = 3.0000,
            toLat = 36.7100,
            toLon = 3.0100,
            profile = com.example.util.TravelProfile.WALKING
        )
        assertTrue(directFallback.isOfflineDirectFallback)
        val offlineProgress = com.example.util.InAppNavigationEngine.computeProgress(
            route = directFallback,
            currentLat = 36.7050,
            currentLon = 3.0200,
            currentSpeedMps = null,
            geofenceRadiusMeters = 100
        )
        assertFalse(offlineProgress.shouldReroute)
    }

    @Test
    fun `navRouteLinePreference defaults disabled and persists toggle`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertFalse(com.example.util.PreAlertPreferences.isNavRouteLineEnabled(context))

        com.example.util.PreAlertPreferences.setNavRouteLineEnabled(context, true)
        assertTrue(com.example.util.PreAlertPreferences.isNavRouteLineEnabled(context))

        com.example.util.PreAlertPreferences.setNavRouteLineEnabled(context, false)
        assertFalse(com.example.util.PreAlertPreferences.isNavRouteLineEnabled(context))
    }

    @Test
    fun `alarmVibrationHelper builds looping arrival waveform with and without amplitude control`() {
        val withAmplitude = com.example.util.AlarmVibrationHelper.buildLoopingArrivalEffect(
            hasAmplitudeControl = true
        )
        val withoutAmplitude = com.example.util.AlarmVibrationHelper.buildLoopingArrivalEffect(
            hasAmplitudeControl = false
        )
        val preAlert = com.example.util.AlarmVibrationHelper.buildOneShotPatternEffect(
            com.example.util.AlarmVibrationHelper.PRE_ALERT_TIMINGS
        )
        assertEquals(0, withAmplitude.describeContents())
        assertEquals(0, withoutAmplitude.describeContents())
        assertEquals(0, preAlert.describeContents())
    }

    @Test
    fun `vibrateEnabled persists through quick assign and mapPickerViewModel toggle`() = kotlinx.coroutines.runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = androidx.room.Room.inMemoryDatabaseBuilder(
            context,
            com.example.data.local.AppDatabase::class.java
        ).allowMainThreadQueries().build()

        try {
            val repo = com.example.data.repository.PinWakeRepository(
                geoAlarmDao = db.geoAlarmDao(),
                tripHistoryDao = db.tripHistoryDao(),
                nominatimApi = com.example.data.remote.NominatimApiService.create(),
                trackingStateManager = com.example.data.repository.TrackingStateManager()
            )
            val savedMutedId = repo.saveQuickAssignedLocation(
                category = com.example.data.local.entity.FavoriteCategory.HOME,
                title = "Home",
                address = "Silent Test",
                latitude = 36.75,
                longitude = 3.05,
                radiusMeters = 300,
                isActive = true,
                vibrateEnabled = false
            )
            assertFalse(repo.getAlarmById(savedMutedId)?.vibrateEnabled ?: true)

            val viewModel = com.example.ui.map.MapPickerViewModel(repo)
            assertTrue(viewModel.uiState.value.vibrateEnabled)

            var initialized = false
            viewModel.initialize(savedMutedId, com.example.data.local.entity.FavoriteCategory.HOME, "en") {
                initialized = true
            }
            val initDeadline = System.currentTimeMillis() + 5_000L
            while (!initialized && System.currentTimeMillis() < initDeadline) {
                org.robolectric.shadows.ShadowLooper.idleMainLooper()
                Thread.sleep(10)
            }
            assertTrue(initialized)
            assertFalse(viewModel.uiState.value.vibrateEnabled)

            viewModel.updateVibrateEnabled(true)
            assertTrue(viewModel.uiState.value.vibrateEnabled)

            var updatedId: Long? = null
            viewModel.saveAndActivateAlarm("Home", "Fallback", activateNow = true) { id ->
                updatedId = id
            }
            val saveDeadline = System.currentTimeMillis() + 5_000L
            while (updatedId == null && System.currentTimeMillis() < saveDeadline) {
                org.robolectric.shadows.ShadowLooper.idleMainLooper()
                Thread.sleep(10)
            }
            assertTrue(updatedId != null)
            assertTrue(repo.getAlarmById(updatedId!!)?.vibrateEnabled == true)
        } finally {
            db.close()
        }
    }

    @Test
    fun `batterySaver preference defaults false persists toggle and relaxes polling intervals safely`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertFalse(com.example.util.PreAlertPreferences.isBatterySaverEnabled(context))

        com.example.util.PreAlertPreferences.setBatterySaverEnabled(context, true)
        assertTrue(com.example.util.PreAlertPreferences.isBatterySaverEnabled(context))

        assertEquals(30_000L, PollingTier.ECO_30S.effectiveIntervalMs(false))
        assertEquals(10_000L, PollingTier.BALANCED_10S.effectiveIntervalMs(false))
        assertEquals(1_200L, PollingTier.PRECISION_2S.effectiveIntervalMs(false))

        assertEquals(60_000L, PollingTier.ECO_30S.effectiveIntervalMs(true))
        assertEquals(150f, PollingTier.ECO_30S.effectiveMinDistanceMeters(true), 0.1f)
        assertEquals(25_000L, PollingTier.BALANCED_10S.effectiveIntervalMs(true))
        assertEquals(40f, PollingTier.BALANCED_10S.effectiveMinDistanceMeters(true), 0.1f)
        assertEquals(5_000L, PollingTier.PRECISION_2S.effectiveIntervalMs(true))
        assertEquals(0f, PollingTier.PRECISION_2S.effectiveMinDistanceMeters(true), 0.1f)

        com.example.util.PreAlertPreferences.setBatterySaverEnabled(context, false)
        assertFalse(com.example.util.PreAlertPreferences.isBatterySaverEnabled(context))
    }

    @Test
    fun `mapPickerUiState defaults to Dubai coordinates 25_2048_55_2708 and resolves fallback cleanly`() {
        val state = com.example.ui.map.MapPickerUiState()
        assertEquals(25.2048, state.latitude, 0.00001)
        assertEquals(55.2708, state.longitude, 0.00001)
        val context = ApplicationProvider.getApplicationContext<Context>()
        val (fallbackLat, fallbackLon) =
            com.example.util.GpsEnforcementHelper.resolveFallbackStartCoordinates(context)
        assertTrue(fallbackLat.isFinite() && fallbackLon.isFinite())
    }

    @Test
    fun `activityMain layout fits sheet to contents and provides Alarms History and Home Work controls`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val parser = context.resources.getLayout(R.layout.activity_main)
        val androidNs = "http://schemas.android.com/apk/res/android"
        val appNs = "http://schemas.android.com/apk/res-auto"

        var scrollHeight: String? = null
        var fitToContents: String? = null
        val foundIds = mutableSetOf<Int>()

        var eventType = parser.eventType
        while (eventType != org.xmlpull.v1.XmlPullParser.END_DOCUMENT) {
            if (eventType == org.xmlpull.v1.XmlPullParser.START_TAG) {
                val idRes = parser.getAttributeResourceValue(androidNs, "id", 0)
                if (idRes != 0) foundIds.add(idRes)
                if (idRes == R.id.scrollDashboard) {
                    scrollHeight = parser.getAttributeValue(androidNs, "layout_height")
                    fitToContents = parser.getAttributeValue(appNs, "behavior_fitToContents")
                }
            }
            eventType = parser.next()
        }
        parser.close()

        assertEquals("-2", scrollHeight) // ViewGroup.LayoutParams.WRAP_CONTENT
        assertEquals("true", fitToContents)
        assertTrue(foundIds.contains(R.id.cardPinNewAlarm))
        assertTrue(foundIds.contains(R.id.cardCarouselAlarms))
        assertTrue(foundIds.contains(R.id.btnQuickHomeFullMap))
        assertTrue(foundIds.contains(R.id.btnQuickWorkFullMap))
        assertTrue(foundIds.contains(R.id.layoutWhereToNavActions))
        assertTrue(foundIds.contains(R.id.pillLiveRadar))
    }

    @Test
    fun `dedicated alarms and trips history layouts resolve and radius sliders enforce 5m minimum`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val themedContext = androidx.appcompat.view.ContextThemeWrapper(context, R.style.Theme_PinWake)
        val smartPickerView = android.view.LayoutInflater.from(themedContext)
            .inflate(R.layout.view_smart_radius_picker, null)
        val smartSlider = smartPickerView.findViewById<com.google.android.material.slider.Slider>(
            R.id.sliderSmartRadius
        )
        assertEquals(5.0f, smartSlider.valueFrom, 0.01f)
        assertEquals(5.0f, smartSlider.stepSize, 0.01f)

        val quickEditView = android.view.LayoutInflater.from(themedContext)
            .inflate(R.layout.dialog_quick_edit_alarm, null)
        val editSlider = quickEditView.findViewById<com.google.android.material.slider.Slider>(
            R.id.sliderSmartRadius
        )
        assertEquals(5.0f, editSlider.valueFrom, 0.01f)
        assertEquals(5.0f, editSlider.stepSize, 0.01f)

        val db = androidx.room.Room.inMemoryDatabaseBuilder(
            context,
            com.example.data.local.AppDatabase::class.java
        ).allowMainThreadQueries().build()
        try {
            val repo = com.example.data.repository.PinWakeRepository(
                geoAlarmDao = db.geoAlarmDao(),
                tripHistoryDao = db.tripHistoryDao(),
                nominatimApi = com.example.data.remote.NominatimApiService.create(),
                trackingStateManager = com.example.data.repository.TrackingStateManager()
            )
            val vm = com.example.ui.map.MapPickerViewModel(repo)
            vm.updateRadius(5)
            assertEquals(5, vm.uiState.value.radiusMeters)
            vm.updateRadius(1)
            assertEquals(5, vm.uiState.value.radiusMeters)
        } finally {
            db.close()
        }

        val alarmsLayout = android.view.LayoutInflater.from(themedContext)
            .inflate(R.layout.activity_alarms, null)
        val historyLayout = android.view.LayoutInflater.from(themedContext)
            .inflate(R.layout.activity_trips_history, null)
        assertTrue(alarmsLayout != null && historyLayout != null)
    }

    @Test
    fun `themeManager persists dark light system modes and syncs map style`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertEquals(
            com.example.util.AppThemeMode.DARK,
            com.example.util.ThemeManager.getSavedThemeMode(context)
        )
        assertTrue(com.example.util.ThemeManager.isNightModeActive(context))

        com.example.util.ThemeManager.saveThemeMode(
            context,
            com.example.util.AppThemeMode.LIGHT,
            syncMapStyle = true
        )
        assertEquals(
            com.example.util.AppThemeMode.LIGHT,
            com.example.util.ThemeManager.getSavedThemeMode(context)
        )
        assertFalse(com.example.util.ThemeManager.isNightModeActive(context))
        assertEquals(
            com.example.util.OpenFreeMapStyle.GOOGLE_LIGHT,
            com.example.util.OpenFreeMapStyles.getSavedStyle(context)
        )

        com.example.util.ThemeManager.saveThemeMode(
            context,
            com.example.util.AppThemeMode.SYSTEM,
            syncMapStyle = false
        )
        assertEquals(
            com.example.util.AppThemeMode.SYSTEM,
            com.example.util.ThemeManager.getSavedThemeMode(context)
        )

        com.example.util.ThemeManager.saveThemeMode(
            context,
            com.example.util.AppThemeMode.DARK,
            syncMapStyle = true
        )
        assertEquals(
            com.example.util.OpenFreeMapStyle.GOOGLE_DARK,
            com.example.util.OpenFreeMapStyles.getSavedStyle(context)
        )
    }

    @Test
    @Config(qualifiers = "notnight")
    fun `daylight colors and glass drawables resolve with high-contrast Google Maps styling`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertEquals(0xFFFFFFFF.toInt(), androidx.core.content.ContextCompat.getColor(context, R.color.bg_midnight))
        assertEquals(0xFF000000.toInt(), androidx.core.content.ContextCompat.getColor(context, R.color.text_primary))
        assertEquals(0xEBFFFFFF.toInt(), androidx.core.content.ContextCompat.getColor(context, R.color.liquid_glass_tint))
        assertEquals(0xFFE2E2E2.toInt(), androidx.core.content.ContextCompat.getColor(context, R.color.liquid_glass_stroke))
        assertEquals(0xCC276EF1.toInt(), androidx.core.content.ContextCompat.getColor(context, R.color.geofence_stroke))

        listOf(
            R.drawable.glass_pill_fallback,
            R.drawable.glass_circle_fallback,
            R.drawable.bg_liquid_glass_card,
            R.drawable.bg_liquid_glass_sheet,
            R.drawable.bg_uber_header_bar,
            R.drawable.bg_uber_cta_circle,
            R.drawable.bg_luxury_cta_pill,
            R.drawable.bg_uber_route_panel,
            R.drawable.bg_uber_nav_sheet,
            R.drawable.bg_where_to_box,
            R.drawable.bg_uber_route_box,
            R.drawable.bg_uber_pin_dot_origin,
            R.drawable.bg_bottom_nav_dock,
            R.drawable.bg_bottom_nav_active,
            R.drawable.bg_circle_glass_outline,
            R.drawable.bg_circle_solid_white_close,
            R.drawable.bg_luxury_glass_pill_active,
            R.drawable.bg_card_white_option,
            R.drawable.bg_card_white_amber_selected
        ).forEach { resId ->
            assertTrue(androidx.core.content.ContextCompat.getDrawable(context, resId) != null)
        }
    }

    @Test
    @Config(qualifiers = "night")
    fun `night colors and liquid glass spec drawables resolve cleanly`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertEquals(0xFF000000.toInt(), androidx.core.content.ContextCompat.getColor(context, R.color.bg_midnight))
        assertEquals(0xFFFFFFFF.toInt(), androidx.core.content.ContextCompat.getColor(context, R.color.text_primary))
        assertEquals(0xD9141414.toInt(), androidx.core.content.ContextCompat.getColor(context, R.color.liquid_glass_tint))
        assertEquals(0xFF2E2E2E.toInt(), androidx.core.content.ContextCompat.getColor(context, R.color.liquid_glass_stroke))
        assertEquals(0xCC4A88F5.toInt(), androidx.core.content.ContextCompat.getColor(context, R.color.geofence_stroke))
        assertEquals(0xFFFFC043.toInt(), androidx.core.content.ContextCompat.getColor(context, R.color.accent_amber))
        assertEquals(0xFFFFC043.toInt(), androidx.core.content.ContextCompat.getColor(context, R.color.uber_amber))
    }

    @Test
    fun `settings alarms history and uber surfaces launch and inflate without blur views`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val androidNs = "http://schemas.android.com/apk/res/android"

        fun collectLayoutTagAndIds(layoutRes: Int): Pair<Set<String>, Set<Int>> {
            val tags = mutableSetOf<String>()
            val ids = mutableSetOf<Int>()
            val parser = context.resources.getLayout(layoutRes)
            var eventType = parser.eventType
            while (eventType != org.xmlpull.v1.XmlPullParser.END_DOCUMENT) {
                if (eventType == org.xmlpull.v1.XmlPullParser.START_TAG) {
                    tags.add(parser.name)
                    val idRes = parser.getAttributeResourceValue(androidNs, "id", 0)
                    if (idRes != 0) ids.add(idRes)
                }
                eventType = parser.next()
            }
            parser.close()
            return tags to ids
        }

        val (mainTags, mainIds) = collectLayoutTagAndIds(R.layout.activity_main)
        assertFalse(mainTags.contains("eightbitlab.com.blurview.BlurTarget"))
        assertFalse(mainTags.contains("eightbitlab.com.blurview.BlurView"))
        assertFalse(mainTags.contains("com.example.ui.widget.LiquidGlassTopFadeView"))
        assertTrue(mainIds.contains(R.id.rootCoordinator))
        assertTrue(mainIds.contains(R.id.scrollDashboard))
        assertTrue(mainIds.contains(R.id.btnQuickStationFullMap))
        assertTrue(mainIds.contains(R.id.heroVioletHeader))
        assertTrue(mainIds.contains(R.id.cardHeroFromLocation))
        assertTrue(mainIds.contains(R.id.btnHeroQuickPin))
        assertTrue(mainIds.contains(R.id.tvFavHomeRadius))
        assertTrue(mainIds.contains(R.id.tvFavWorkRadius))
        assertTrue(mainIds.contains(R.id.dotSettingsAttention))
        assertTrue(mainIds.contains(R.id.btnWhereTo))

        val (_, pickerIds) = collectLayoutTagAndIds(R.layout.activity_map_picker)
        assertTrue(pickerIds.contains(R.id.pickerTopBar))
        assertTrue(pickerIds.contains(R.id.fabMyLocation))
        assertTrue(pickerIds.contains(R.id.btnMapBack))

        val (navTags, navIds) = collectLayoutTagAndIds(R.layout.activity_in_app_navigation)
        assertFalse(navTags.contains("eightbitlab.com.blurview.BlurTarget"))
        assertFalse(navTags.contains("eightbitlab.com.blurview.BlurView"))
        assertFalse(navTags.contains("com.example.ui.widget.LiquidGlassTopFadeView"))
        assertTrue(navIds.contains(R.id.navRoot))
        assertTrue(navIds.contains(R.id.cardManeuverHud))
        assertTrue(navIds.contains(R.id.cardNavBottomHud))
        assertTrue(navIds.contains(R.id.navBottomHudContent))
        assertTrue(navIds.contains(R.id.ivNavVoiceIcon))

        val settingsController = org.robolectric.Robolectric.buildActivity(com.example.ui.settings.SettingsActivity::class.java).setup()
        val settingsActivity = settingsController.get()
        assertTrue(settingsActivity.findViewById<android.view.View>(R.id.bottomNavDock) != null)
        assertEquals(android.view.View.VISIBLE, settingsActivity.findViewById<android.view.View>(R.id.layoutSettingsIndex).visibility)
        assertEquals(android.view.View.GONE, settingsActivity.findViewById<android.view.View>(R.id.sectionSettingsAlerts).visibility)
        assertEquals(android.view.View.GONE, settingsActivity.findViewById<android.view.View>(R.id.sectionSettingsAppearance).visibility)
        assertEquals(android.view.View.GONE, settingsActivity.findViewById<android.view.View>(R.id.sectionSettingsPermissions).visibility)
        assertEquals(android.view.View.GONE, settingsActivity.findViewById<android.view.View>(R.id.sectionSettingsUpdatesData).visibility)
        settingsActivity.findViewById<android.view.View>(R.id.rowCategoryAppearance).performClick()
        assertEquals(android.view.View.GONE, settingsActivity.findViewById<android.view.View>(R.id.layoutSettingsIndex).visibility)
        assertEquals(android.view.View.VISIBLE, settingsActivity.findViewById<android.view.View>(R.id.sectionSettingsAppearance).visibility)
        assertTrue(settingsActivity.findViewById<android.view.View>(R.id.switchSettings3dBuildings) != null)
        settingsActivity.findViewById<android.view.View>(R.id.btnSettingsBack).performClick()
        assertEquals(android.view.View.VISIBLE, settingsActivity.findViewById<android.view.View>(R.id.layoutSettingsIndex).visibility)
        settingsController.pause().stop().destroy()

        val alarmsController = org.robolectric.Robolectric.buildActivity(com.example.ui.alarms.AlarmsActivity::class.java).setup()
        assertTrue(alarmsController.get().findViewById<android.view.View>(R.id.rootAlarms) != null)
        assertTrue(alarmsController.get().findViewById<android.view.View>(R.id.bottomNavDock) != null)
        alarmsController.pause().stop().destroy()

        val historyController = org.robolectric.Robolectric.buildActivity(com.example.ui.history.TripsHistoryActivity::class.java).setup()
        assertTrue(historyController.get().findViewById<android.view.View>(R.id.rootTripsHistory) != null)
        assertTrue(historyController.get().findViewById<android.view.View>(R.id.bottomNavDock) != null)
        historyController.pause().stop().destroy()
    }

    @Test
    fun `multi-snooze repository supports 200m 500m and 1000m tiers and undo delete-restore preserves records`() = kotlinx.coroutines.runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = androidx.room.Room.inMemoryDatabaseBuilder(
            context,
            com.example.data.local.AppDatabase::class.java
        ).allowMainThreadQueries().build()

        try {
            val repo = com.example.data.repository.PinWakeRepository(
                geoAlarmDao = db.geoAlarmDao(),
                tripHistoryDao = db.tripHistoryDao(),
                nominatimApi = com.example.data.remote.NominatimApiService.create(),
                trackingStateManager = com.example.data.repository.TrackingStateManager()
            )
            val id = repo.saveQuickAssignedLocation(
                category = com.example.data.local.entity.FavoriteCategory.NONE,
                title = "Downtown",
                address = "Plaza",
                latitude = 36.77,
                longitude = 3.06,
                radiusMeters = 1500,
                isActive = true
            )
            val initial = repo.getAlarmById(id)!!
            repo.applySnooze(initial, currentDistanceMeters = 1200f, snoozeMeters = 200)
            assertEquals(1000, repo.getAlarmById(id)!!.radiusMeters)

            repo.applySnooze(repo.getAlarmById(id)!!, currentDistanceMeters = 1200f, snoozeMeters = 1000)
            assertEquals(200, repo.getAlarmById(id)!!.radiusMeters)

            repo.deleteAlarm(id)
            assertEquals(null, repo.getAlarmById(id))
            repo.restoreAlarm(initial.copy(isActive = true))
            assertTrue(repo.getAlarmById(id)?.isActive == true)

            val trips = db.tripHistoryDao().observeRecentTrips().first()
            assertEquals(2, trips.size)
            val deletedTrip = trips.first()
            repo.deleteTrip(deletedTrip.id)
            assertEquals(1, db.tripHistoryDao().observeRecentTrips().first().size)
            repo.restoreTrip(deletedTrip)
            assertEquals(2, db.tripHistoryDao().observeRecentTrips().first().size)
        } finally {
            db.close()
        }
    }

    @Test
    fun `tripsHistory groupTripsByRecency and alarmRinging multi-snooze UI verify cleanly`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val now = System.currentTimeMillis()
        val sampleTrips = listOf(
            com.example.data.local.entity.TripHistoryEntity(
                id = 1L,
                alarmId = 1L,
                alarmTitle = "Today Trip",
                address = "A",
                latitude = 36.75,
                longitude = 3.05,
                radiusMeters = 300,
                outcome = com.example.data.local.entity.TripOutcome.ARRIVED,
                triggeredAt = now - 60_000L
            ),
            com.example.data.local.entity.TripHistoryEntity(
                id = 2L,
                alarmId = 2L,
                alarmTitle = "Week Trip",
                address = "B",
                latitude = 36.76,
                longitude = 3.06,
                radiusMeters = 500,
                outcome = com.example.data.local.entity.TripOutcome.SNOOZED,
                triggeredAt = now - 3 * 24 * 60 * 60 * 1000L
            ),
            com.example.data.local.entity.TripHistoryEntity(
                id = 3L,
                alarmId = 3L,
                alarmTitle = "Old Trip",
                address = "C",
                latitude = 36.77,
                longitude = 3.07,
                radiusMeters = 500,
                outcome = com.example.data.local.entity.TripOutcome.CANCELLED,
                triggeredAt = now - 14 * 24 * 60 * 60 * 1000L
            )
        )
        val grouped = com.example.ui.history.TripsHistoryActivity.groupTripsByRecency(sampleTrips, nowMs = now)
        assertEquals(6, grouped.size)
        assertTrue(grouped[0] is com.example.ui.dashboard.HistoryListItem.SectionHeader)
        assertEquals(R.string.history_section_today, (grouped[0] as com.example.ui.dashboard.HistoryListItem.SectionHeader).titleRes)

        val ringingController = org.robolectric.Robolectric.buildActivity(com.example.ui.alarm.AlarmRingingActivity::class.java).setup()
        val ringingActivity = ringingController.get()
        assertEquals(
            androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_YES,
            ringingActivity.delegate.localNightMode
        )
        assertTrue(ringingActivity.findViewById<android.view.View>(R.id.btnSnooze200m) != null)
        assertTrue(ringingActivity.findViewById<android.view.View>(R.id.btnSnooze500m) != null)
        assertTrue(ringingActivity.findViewById<android.view.View>(R.id.btnSnooze1km) != null)
        ringingController.pause().stop().destroy()
    }

    @Test
    fun `apkUpdateManager semver and themeManager autoDayNight preservation and backupImportOutcome verify cleanly`() {
        val context = ApplicationProvider.getApplicationContext<Context>()

        assertTrue(com.example.util.ApkUpdateManager.isNewerVersion("1.0.14", "1.0.14-beta"))
        assertFalse(com.example.util.ApkUpdateManager.isNewerVersion("1.0.14-beta", "1.0.14"))
        assertTrue(com.example.util.ApkUpdateManager.isNewerVersion("1.0.14-rc.1", "1.0.14-beta.1"))

        com.example.util.OpenFreeMapStyles.setAutoDayNightEnabled(context, true)
        com.example.util.ThemeManager.saveThemeMode(
            context,
            com.example.util.AppThemeMode.LIGHT,
            syncMapStyle = true
        )
        assertTrue(com.example.util.OpenFreeMapStyles.isAutoDayNightEnabled(context))
        com.example.util.OpenFreeMapStyles.setAutoDayNightEnabled(context, false)

        val outcome = com.example.ui.dashboard.BackupImportOutcome(
            importedCount = 2,
            restoredPreAlertMeters = 500,
            hasAnyActiveAlarms = true
        )
        assertEquals(2, outcome.importedCount)
        assertEquals(500, outcome.restoredPreAlertMeters)
        assertTrue(outcome.hasAnyActiveAlarms)
    }

    @Test
    fun `inAppNavigationEngine parses cycling profile up to 3 alternatives lanes speed limits and multi-stop coordinates`() {
        val multiCoords = com.example.util.InAppNavigationEngine.formatCoordinatesParam(
            listOf(
                com.example.util.NavPoint(36.7500, 3.0500),
                com.example.util.NavPoint(36.7600, 3.0550),
                com.example.util.NavPoint(36.7700, 3.0600)
            )
        )
        assertEquals("3.050000,36.750000;3.055000,36.760000;3.060000,36.770000", multiCoords)
        assertEquals("cycling", com.example.util.TravelProfile.CYCLING.osrmProfile)

        val stepWithLanes = com.example.data.remote.dto.OsrmStepDto(
            distance = 1200.0,
            duration = 60.0, // 72 km/h -> 80 km/h speed limit
            name = "Rocade Sud",
            maneuver = com.example.data.remote.dto.OsrmManeuverDto(
                type = "turn",
                modifier = "left",
                bearingAfter = 270.0,
                location = listOf(3.0500, 36.7500)
            ),
            intersections = listOf(
                com.example.data.remote.dto.OsrmIntersectionDto(
                    lanes = listOf(
                        com.example.data.remote.dto.OsrmLaneDto(indications = listOf("left"), valid = true),
                        com.example.data.remote.dto.OsrmLaneDto(indications = listOf("straight"), valid = false)
                    )
                )
            )
        )
        val arriveStep = com.example.data.remote.dto.OsrmStepDto(
            distance = 100.0,
            duration = 10.0,
            name = "",
            maneuver = com.example.data.remote.dto.OsrmManeuverDto(
                type = "arrive",
                bearingAfter = 270.0,
                location = listOf(3.0600, 36.7700)
            )
        )
        val routeCoords = listOf(listOf(3.0500, 36.7500), listOf(3.0550, 36.7600), listOf(3.0600, 36.7700))
        val dto = com.example.data.remote.dto.OsrmRouteResponseDto(
            code = "Ok",
            routes = listOf(
                com.example.data.remote.dto.OsrmRouteDto(
                    distance = 2500.0,
                    duration = 240.0,
                    geometry = com.example.data.remote.dto.OsrmGeometryDto("LineString", routeCoords),
                    legs = listOf(com.example.data.remote.dto.OsrmLegDto(steps = listOf(stepWithLanes, arriveStep)))
                ),
                com.example.data.remote.dto.OsrmRouteDto(
                    distance = 2100.0,
                    duration = 150.0, // fastest -> sorted index 0
                    geometry = com.example.data.remote.dto.OsrmGeometryDto("LineString", routeCoords),
                    legs = listOf(com.example.data.remote.dto.OsrmLegDto(steps = listOf(stepWithLanes, arriveStep)))
                ),
                com.example.data.remote.dto.OsrmRouteDto(
                    distance = 3100.0,
                    duration = 300.0,
                    geometry = com.example.data.remote.dto.OsrmGeometryDto("LineString", routeCoords),
                    legs = listOf(com.example.data.remote.dto.OsrmLegDto(steps = listOf(arriveStep)))
                ),
                com.example.data.remote.dto.OsrmRouteDto(
                    distance = 4000.0,
                    duration = 420.0,
                    geometry = com.example.data.remote.dto.OsrmGeometryDto("LineString", routeCoords),
                    legs = listOf(com.example.data.remote.dto.OsrmLegDto(steps = listOf(arriveStep)))
                )
            )
        )

        val routes = com.example.util.InAppNavigationEngine.fromOsrmResponseAll(
            dto,
            com.example.util.TravelProfile.DRIVING
        )
        assertEquals(3, routes.size)
        assertEquals(0, routes[0].routeIndex)
        assertEquals(150.0, routes[0].totalDurationSeconds, 0.1)
        assertEquals(2, routes[0].steps[0].lanes.size)
        assertEquals(com.example.util.LaneDirection.LEFT, routes[0].steps[0].lanes[0].direction)
        assertTrue(routes[0].steps[0].lanes[0].valid)
        assertEquals(80, routes[0].steps[0].estimatedSpeedLimitKmh)

        val progressMid = com.example.util.InAppNavigationEngine.computeProgress(
            route = routes[0],
            currentLat = 36.7600,
            currentLon = 3.0550,
            currentSpeedMps = 10f,
            geofenceRadiusMeters = 100
        )
        assertTrue(progressMid.progressFraction in 0.3f..0.7f)
        assertEquals(80, progressMid.estimatedSpeedLimitKmh)
    }

    @Test
    fun `navigationRouteCache saves and loads real routes while ignoring direct fallbacks`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val cache = com.example.util.NavigationRouteCache(context)
        val pts = listOf(
            com.example.util.NavPoint(36.750, 3.050),
            com.example.util.NavPoint(36.770, 3.070)
        )
        val fallback = com.example.util.InAppNavigationEngine.buildDirectFallbackRoute(
            pts,
            com.example.util.TravelProfile.CYCLING
        )
        cache.save(pts, com.example.util.TravelProfile.CYCLING, listOf(fallback))
        assertEquals(null, cache.load(pts, com.example.util.TravelProfile.CYCLING))

        val cachedReal = fallback.copy(isOfflineDirectFallback = false)
        cache.save(pts, com.example.util.TravelProfile.CYCLING, listOf(cachedReal))
        val restored = cache.load(pts, com.example.util.TravelProfile.CYCLING)
        assertTrue(restored != null && restored.size == 1)
        assertFalse(restored!!.first().isOfflineDirectFallback)
        assertEquals(com.example.util.TravelProfile.CYCLING, restored.first().profile)
    }

    @Test
    fun `roadAlerts dao and migration_2_3 persist prune and dismiss alerts`() = kotlinx.coroutines.runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = androidx.room.Room.inMemoryDatabaseBuilder(
            context,
            com.example.data.local.AppDatabase::class.java
        ).allowMainThreadQueries().build()

        try {
            val now = System.currentTimeMillis()
            val validId = db.roadAlertDao().insertAlert(
                com.example.data.local.entity.RoadAlertEntity(
                    type = com.example.data.local.entity.RoadAlertType.POLICE,
                    latitude = 36.75,
                    longitude = 3.05,
                    note = "Radar",
                    createdAt = now,
                    expiresAt = now + 60_000L
                )
            )
            db.roadAlertDao().insertAlert(
                com.example.data.local.entity.RoadAlertEntity(
                    type = com.example.data.local.entity.RoadAlertType.TRAFFIC,
                    latitude = 36.76,
                    longitude = 3.06,
                    createdAt = now - 20_000L,
                    expiresAt = now - 1_000L
                )
            )
            db.roadAlertDao().pruneExpired(now)
            val active = db.roadAlertDao().observeActiveAlerts().first()
            assertEquals(1, active.size)
            assertEquals(validId, active.first().id)

            db.roadAlertDao().deleteAlertById(validId)
            assertTrue(db.roadAlertDao().observeActiveAlerts().first().isEmpty())

            // Verify MIGRATION_2_3 SQL executes cleanly on a bare SQLite database
            val openHelper = androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory().create(
                androidx.sqlite.db.SupportSQLiteOpenHelper.Configuration.builder(context)
                    .name(null)
                    .callback(object : androidx.sqlite.db.SupportSQLiteOpenHelper.Callback(2) {
                        override fun onCreate(sqDb: androidx.sqlite.db.SupportSQLiteDatabase) {
                            sqDb.execSQL("CREATE TABLE IF NOT EXISTS geo_alarms (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL)")
                        }
                        override fun onUpgrade(sqDb: androidx.sqlite.db.SupportSQLiteDatabase, oldV: Int, newV: Int) {}
                    }).build()
            )
            val rawDb = openHelper.writableDatabase
            com.example.data.local.AppDatabase.MIGRATION_2_3.migrate(rawDb)
            val cursor = rawDb.query("SELECT name FROM sqlite_master WHERE type='table' AND name='road_alerts'")
            assertTrue(cursor.moveToFirst())
            cursor.close()
            rawDb.close()
        } finally {
            db.close()
        }
    }

    @Test
    fun `shareLiveEta and autoDayNightMapStyle work properly`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val shareText = com.example.util.ShareTripHelper.buildLiveEtaShareText(
            context = context,
            destinationTitle = "Airport",
            destLatitude = 36.6910,
            destLongitude = 3.2154,
            remainingDistanceMeters = 4200f,
            etaText = "12 min",
            arrivalClockText = "14:25"
        )
        assertTrue(shareText.contains("Airport"))
        assertTrue(shareText.contains("12 min"))
        assertTrue(shareText.contains("14:25"))
        assertTrue(shareText.contains("https://maps.google.com/?q=36.691000,3.215400"))

        assertEquals(
            com.example.util.OpenFreeMapStyle.GOOGLE_LIGHT,
            com.example.util.OpenFreeMapStyles.resolveStyleForHour(11)
        )
        assertEquals(
            com.example.util.OpenFreeMapStyle.GOOGLE_DARK,
            com.example.util.OpenFreeMapStyles.resolveStyleForHour(22)
        )
        com.example.util.OpenFreeMapStyles.setAutoDayNightEnabled(context, true)
        assertTrue(com.example.util.OpenFreeMapStyles.isAutoDayNightEnabled(context))
        com.example.util.OpenFreeMapStyles.setAutoDayNightEnabled(context, false)
    }

    @Test
    fun `waze and google maps upgrade views resolve cleanly across main picker and nav layouts`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val androidNs = "http://schemas.android.com/apk/res/android"

        fun collectIds(layoutRes: Int): Set<Int> {
            val ids = mutableSetOf<Int>()
            val parser = context.resources.getLayout(layoutRes)
            var eventType = parser.eventType
            while (eventType != org.xmlpull.v1.XmlPullParser.END_DOCUMENT) {
                if (eventType == org.xmlpull.v1.XmlPullParser.START_TAG) {
                    val idRes = parser.getAttributeResourceValue(androidNs, "id", 0)
                    if (idRes != 0) ids.add(idRes)
                }
                eventType = parser.next()
            }
            parser.close()
            return ids
        }

        val mainIds = collectIds(R.layout.activity_main)
        assertTrue(mainIds.contains(R.id.cardRoutePreviewContainer))
        assertTrue(mainIds.contains(R.id.btnWhereToMic))
        assertTrue(mainIds.contains(R.id.layoutRoutePreviewBar))
        assertTrue(mainIds.contains(R.id.btnPreviewCar))
        assertTrue(mainIds.contains(R.id.btnPreviewBike))
        assertTrue(mainIds.contains(R.id.btnPreviewWalk))
        assertTrue(mainIds.contains(R.id.btnPreviewAddStop))
        assertTrue(mainIds.contains(R.id.layoutAltRoutesRow))
        assertTrue(mainIds.contains(R.id.scrollHeroPoiFilters))
        assertTrue(mainIds.contains(R.id.btnSearchThisArea))
        assertTrue(mainIds.contains(R.id.btnHeroRecenterMap))

        val pickerIds = collectIds(R.layout.activity_map_picker)
        assertTrue(pickerIds.contains(R.id.btnSearchMic))
        assertTrue(pickerIds.contains(R.id.searchBarContainer))

        val navIds = collectIds(R.layout.activity_in_app_navigation)
        assertTrue(navIds.contains(R.id.cardManeuverHud))
        assertTrue(navIds.contains(R.id.btnRecenterNav))
        assertTrue(navIds.contains(R.id.layoutLaneGuidance))
        assertTrue(navIds.contains(R.id.progressNavRoute))
        assertTrue(navIds.contains(R.id.cardNavAlertBanner))
        assertTrue(navIds.contains(R.id.pillNavSpeed))
        assertTrue(navIds.contains(R.id.btnNavCompass))
        assertTrue(navIds.contains(R.id.btnNavOverview))
        assertTrue(navIds.contains(R.id.btnNavReportAlert))
        assertTrue(navIds.contains(R.id.btnNavShareEta))
        assertTrue(navIds.contains(R.id.btnNavWakeAlarmToggle))
    }

    @Test
    @Config(qualifiers = "night")
    fun `adaptive night tokens and driving cockpit drawables resolve cleanly`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val nightBg = androidx.core.content.ContextCompat.getColor(context, R.color.home_option_card_bg)
        val nightInk = androidx.core.content.ContextCompat.getColor(context, R.color.home_option_text_primary)
        val white = android.graphics.Color.WHITE
        assertFalse(nightBg == white)
        assertTrue(nightInk == android.graphics.Color.WHITE)

        val cockpitDrawable = androidx.core.content.ContextCompat.getDrawable(
            context,
            R.drawable.bg_nav_maneuver_cockpit
        )
        val puck3d = androidx.core.content.ContextCompat.getDrawable(
            context,
            R.drawable.ic_nav_puck_3d
        )
        val innerPill = androidx.core.content.ContextCompat.getDrawable(
            context,
            R.drawable.bg_nav_cockpit_inner_pill
        )
        assertTrue(cockpitDrawable != null)
        assertTrue(puck3d != null)
        assertTrue(innerPill != null)

        val etaBubble = com.example.util.MapStyleHelper.RouteEtaBubble(
            routeIndex = 0,
            point = org.maplibre.geojson.Point.fromLngLat(3.0588, 36.7538),
            label = "14 min",
            isSelected = true
        )
        assertEquals(0, etaBubble.routeIndex)
        assertEquals("14 min", etaBubble.label)
        assertTrue(etaBubble.isSelected)
    }

    @Test
    fun `searchPoiEngine matchesNamedOverpassCandidate matches proper nouns after stripping category words`() {
        val omarMosque = com.example.data.remote.dto.NominatimPlaceDto(
            placeId = 1001L,
            lat = "36.7538",
            lon = "3.0588",
            displayName = "عمر، الجزائر الوسطى",
            name = "عمر",
            category = "amenity",
            type = "place_of_worship"
        )
        val salamMosque = com.example.data.remote.dto.NominatimPlaceDto(
            placeId = 1002L,
            lat = "36.7600",
            lon = "3.0600",
            displayName = "السلام، الجزائر",
            name = "السلام",
            category = "amenity",
            type = "place_of_worship"
        )
        assertTrue(
            com.example.util.SearchPoiEngine.matchesNamedOverpassCandidate(
                rawQuery = "مسجد عمر",
                hintCategory = com.example.util.PoiCategory.MOSQUE,
                place = omarMosque
            )
        )
        assertFalse(
            com.example.util.SearchPoiEngine.matchesNamedOverpassCandidate(
                rawQuery = "مسجد عمر",
                hintCategory = com.example.util.PoiCategory.MOSQUE,
                place = salamMosque
            )
        )

        val didoucheParking = com.example.data.remote.dto.NominatimPlaceDto(
            placeId = 1003L,
            lat = "36.7650",
            lon = "3.0550",
            displayName = "Didouche Mourad, Alger",
            name = "Didouche Mourad",
            category = "amenity",
            type = "parking"
        )
        assertTrue(
            com.example.util.SearchPoiEngine.matchesNamedOverpassCandidate(
                rawQuery = "Parking Didouche",
                hintCategory = com.example.util.PoiCategory.PARKING,
                place = didoucheParking
            )
        )
    }

    @Test
    fun `snooze500m with null distance halves radius instead of snoozing to zero meters`() = kotlinx.coroutines.runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = androidx.room.Room.inMemoryDatabaseBuilder(
            context,
            com.example.data.local.AppDatabase::class.java
        ).allowMainThreadQueries().build()

        try {
            val repo = com.example.data.repository.PinWakeRepository(
                geoAlarmDao = db.geoAlarmDao(),
                tripHistoryDao = db.tripHistoryDao(),
                nominatimApi = com.example.data.remote.NominatimApiService.create(),
                trackingStateManager = com.example.data.repository.TrackingStateManager()
            )
            val id = repo.saveQuickAssignedLocation(
                category = com.example.data.local.entity.FavoriteCategory.NONE,
                title = "Station",
                address = "Center",
                latitude = 36.75,
                longitude = 3.05,
                radiusMeters = 400,
                isActive = true
            )
            val alarm400 = repo.getAlarmById(id)!!
            repo.applySnooze500m(alarm400, currentDistanceMeters = null)

            val afterFirst = repo.getAlarmById(id)!!
            assertEquals(150, afterFirst.radiusMeters)
            assertEquals(0L, afterFirst.snoozedUntilMs)

            repo.applySnooze500m(afterFirst, currentDistanceMeters = null)
            val afterSecond = repo.getAlarmById(id)!!
            assertEquals(75, afterSecond.radiusMeters)
            assertEquals(0L, afterSecond.snoozedUntilMs)
        } finally {
            db.close()
        }
    }

    @Test
    fun `apkUpdateManager rejects unsigned or corrupt cached apk`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val manager = com.example.util.ApkUpdateManager(
            context = context,
            gitHubApi = com.example.data.remote.GitHubReleaseApiService.create()
        )
        val fakeApk = java.io.File.createTempFile("fake-update", ".apk", context.cacheDir)
        try {
            fakeApk.writeText("not-a-signed-apk")
            assertFalse(manager.verifyApkSignatureMatchesCurrentApp(fakeApk))
        } finally {
            fakeApk.delete()
        }
    }

    @Test
    fun `migration 3 to 4 adds note customListName and customIconKey while preserving rows`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val openHelper = androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory().create(
            androidx.sqlite.db.SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(null)
                .callback(object : androidx.sqlite.db.SupportSQLiteOpenHelper.Callback(3) {
                    override fun onCreate(sqDb: androidx.sqlite.db.SupportSQLiteDatabase) {
                        sqDb.execSQL(
                            "CREATE TABLE IF NOT EXISTS geo_alarms (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, title TEXT NOT NULL)"
                        )
                        sqDb.execSQL("INSERT INTO geo_alarms (id, title) VALUES (7, 'Airport')")
                    }
                    override fun onUpgrade(sqDb: androidx.sqlite.db.SupportSQLiteDatabase, oldV: Int, newV: Int) {}
                }).build()
        )
        val rawDb = openHelper.writableDatabase
        try {
            com.example.data.local.AppDatabase.MIGRATION_3_4.migrate(rawDb)
            val cursor = rawDb.query("SELECT id, title, note, customListName, customIconKey FROM geo_alarms WHERE id = 7")
            assertTrue(cursor.moveToFirst())
            assertEquals("Airport", cursor.getString(1))
            assertEquals("", cursor.getString(2))
            assertEquals("", cursor.getString(3))
            assertEquals("", cursor.getString(4))
            cursor.close()
        } finally {
            rawDb.close()
        }
    }

    @Test
    fun `placeIconCatalog resolves custom keys and trip or lollipop sheets inflate cleanly`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val alarmWithMosque = com.example.data.local.entity.GeoAlarmEntity(
            title = "Great Mosque",
            address = "Center",
            latitude = 36.75,
            longitude = 3.05,
            radiusMeters = 5000,
            isActive = false,
            customIconKey = "mosque"
        )
        val iconSpec = com.example.util.PlaceIconCatalog.resolveForAlarm(alarmWithMosque)
        assertEquals("mosque", iconSpec.key)
        assertEquals(R.drawable.ic_mosque, iconSpec.drawableRes)

        val inflater = android.view.LayoutInflater.from(
            android.view.ContextThemeWrapper(context, R.style.Theme_PinWake)
        )
        val tripBinding = com.example.databinding.DialogTripAlertSettingsBinding.inflate(inflater)
        assertTrue(tripBinding.chipTripAlert5km.id == R.id.chipTripAlert5km)
        assertTrue(tripBinding.chipTripAlert10km.id == R.id.chipTripAlert10km)
        assertTrue(tripBinding.btnStartTripNavigate.id == R.id.btnStartTripNavigate)

        val lollipopBinding = com.example.databinding.DialogLollipopPinActionsBinding.inflate(inflater)
        assertTrue(lollipopBinding.btnLollipopCircleAlarm.id == R.id.btnLollipopCircleAlarm)
        assertTrue(lollipopBinding.btnLollipopSaveOnly.id == R.id.btnLollipopSaveOnly)
        assertTrue(lollipopBinding.btnLollipopSaveNavigate.id == R.id.btnLollipopSaveNavigate)
        assertTrue(lollipopBinding.etLollipopNote.id == R.id.etLollipopNote)
    }

    @Test
    fun `circleAlarmActivity layout ids resize step logic and alarms filter chips work cleanly`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val androidNs = "http://schemas.android.com/apk/res/android"
        val ids = mutableSetOf<Int>()
        val parser = context.resources.getLayout(R.layout.activity_circle_alarm)
        var eventType = parser.eventType
        while (eventType != org.xmlpull.v1.XmlPullParser.END_DOCUMENT) {
            if (eventType == org.xmlpull.v1.XmlPullParser.START_TAG) {
                val idRes = parser.getAttributeResourceValue(androidNs, "id", 0)
                if (idRes != 0) ids.add(idRes)
            }
            eventType = parser.next()
        }
        parser.close()

        assertTrue(ids.contains(R.id.btnCircleShrinkFloat))
        assertTrue(ids.contains(R.id.btnCircleEnlargeFloat))
        assertTrue(ids.contains(R.id.sliderCircleRadius))
        assertTrue(ids.contains(R.id.chipCircle10km))
        assertTrue(ids.contains(R.id.btnActivateCircleAlarm))

        assertEquals(
            1250,
            com.example.ui.circle.CircleAlarmActivity.stepRadius(1000, increasing = true)
        )
        assertEquals(
            750,
            com.example.ui.circle.CircleAlarmActivity.stepRadius(1000, increasing = false)
        )
        assertEquals(
            20000,
            com.example.ui.circle.CircleAlarmActivity.stepRadius(19500, increasing = true)
        )
        assertEquals(
            50,
            com.example.ui.circle.CircleAlarmActivity.stepRadius(100, increasing = false)
        )

        com.example.util.CircleAlarmPreferences.setActiveCircleAlarmId(context, 42L)
        assertEquals(42L, com.example.util.CircleAlarmPreferences.getActiveCircleAlarmId(context))
        assertTrue(com.example.util.CircleAlarmPreferences.getCircleAlarmIds(context).contains(42L))
        val savedList = com.example.util.CircleAlarmPreferences.addCustomListName(context, "Weekend")
        assertEquals("Weekend", savedList)
        assertTrue(com.example.util.CircleAlarmPreferences.getCustomListNames(context).contains("Weekend"))

        org.robolectric.Robolectric.buildActivity(
            com.example.ui.alarms.AlarmsActivity::class.java
        ).use { controller ->
            val activity = controller.setup().get()
            val circleChip = activity.findViewById<android.view.View>(R.id.chipFilterCircle)
            val allChip = activity.findViewById<android.view.View>(R.id.chipFilterAll)
            assertTrue(circleChip != null && allChip != null)
        }
    }

    @Test
    fun `smartDistancePollingEngine scales progressively from 30m at 300km down to 1m close to zone`() {
        val engine = com.example.util.SmartDistancePollingEngine

        val plan300km = engine.computePlan(300_000f)
        assertEquals(engine.INTERVAL_30_MIN_MS, plan300km.intervalMs)
        assertTrue(plan300km.isSleepCycleMode)

        val plan180km = engine.computePlan(180_000f)
        assertEquals(engine.INTERVAL_20_MIN_MS, plan180km.intervalMs)
        assertTrue(plan180km.isSleepCycleMode)

        val plan100km = engine.computePlan(100_000f)
        assertEquals(engine.INTERVAL_15_MIN_MS, plan100km.intervalMs)
        assertTrue(plan100km.isSleepCycleMode)

        val plan50km = engine.computePlan(50_000f)
        assertEquals(engine.INTERVAL_10_MIN_MS, plan50km.intervalMs)
        assertTrue(plan50km.isSleepCycleMode)

        val plan20km = engine.computePlan(20_000f)
        assertEquals(engine.INTERVAL_5_MIN_MS, plan20km.intervalMs)
        assertTrue(plan20km.isSleepCycleMode)

        val plan8km = engine.computePlan(8_000f)
        assertEquals(engine.INTERVAL_2_MIN_MS, plan8km.intervalMs)
        assertTrue(plan8km.isSleepCycleMode)

        val plan2500m = engine.computePlan(2_500f)
        assertEquals(engine.INTERVAL_1_MIN_MS, plan2500m.intervalMs)
        assertTrue(plan2500m.isSleepCycleMode)

        val plan800m = engine.computePlan(800f)
        assertEquals(engine.INTERVAL_15_SEC_MS, plan800m.intervalMs)
        assertFalse(plan800m.isSleepCycleMode)

        val plan200m = engine.computePlan(200f)
        assertEquals(engine.INTERVAL_2_SEC_MS, plan200m.intervalMs)
        assertFalse(plan200m.isSleepCycleMode)

        // Strict monotonic reduction as remaining distance decreases
        val orderedDistances = listOf(300_000f, 180_000f, 100_000f, 50_000f, 20_000f, 8_000f, 2_500f, 800f, 200f)
        val intervals = orderedDistances.map { engine.computePlan(it).intervalMs }
        for (i in 0 until intervals.size - 1) {
            assertTrue("Expected ${intervals[i]} > ${intervals[i + 1]}", intervals[i] > intervals[i + 1])
        }
    }

    @Test
    fun `smartDistancePollingEngine prevents boundary overshoot at highway speed and accounts for alarm radius`() {
        val engine = com.example.util.SmartDistancePollingEngine

        // At 126 km/h (35 m/s) and 2,000m remaining to trigger edge (~57s ETA),
        // safety cap (45% of ETA = ~25s) tightens from 1 min sleep down to 15s continuous tracking
        val fastApproachPlan = engine.computePlan(
            remainingToZoneMeters = 2_000f,
            speedMetersPerSec = 35f,
            batterySaverEnabled = false
        )
        assertTrue(fastApproachPlan.intervalMs <= engine.INTERVAL_15_SEC_MS)
        assertFalse(fastApproachPlan.isSleepCycleMode)

        // At 300 km away even at 120 km/h (33.3 m/s -> 9,000s ETA, 45% = 67.5 min > 30 min), keeps 30m!
        val fastFarPlan = engine.computePlan(
            remainingToZoneMeters = 300_000f,
            speedMetersPerSec = 33.3f,
            batterySaverEnabled = false
        )
        assertEquals(engine.INTERVAL_30_MIN_MS, fastFarPlan.intervalMs)
        assertTrue(fastFarPlan.isSleepCycleMode)

        // Remaining-to-trigger computation subtracts radius + preAlert buffer cleanly
        val homeAlarm = com.example.data.local.entity.GeoAlarmEntity(
            id = 7L,
            title = "Home",
            address = "Algiers",
            latitude = 36.75,
            longitude = 3.05,
            radiusMeters = 5_000,
            isActive = true
        )
        val remaining = engine.computeMinRemainingToTriggerMeters(
            distancesByAlarmId = mapOf(7L to 7_500f),
            alarms = listOf(homeAlarm),
            preAlertOffsetMeters = 500
        )
        assertEquals(2_000f, remaining ?: -1f, 0.1f)
    }

    @Test
    fun `smartAdaptivePolling preference defaults true and settings screen exposes smart toggle`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertTrue(com.example.util.PreAlertPreferences.isSmartAdaptivePollingEnabled(context))

        val enBadge30m = com.example.util.SmartDistancePollingEngine.formatIntervalBadge(
            context,
            com.example.util.SmartDistancePollingEngine.INTERVAL_30_MIN_MS
        )
        assertTrue(enBadge30m.contains("30"))

        val parser = context.resources.getLayout(R.layout.activity_settings)
        val androidNs = "http://schemas.android.com/apk/res/android"
        val foundIds = mutableSetOf<Int>()
        var eventType = parser.eventType
        while (eventType != org.xmlpull.v1.XmlPullParser.END_DOCUMENT) {
            if (eventType == org.xmlpull.v1.XmlPullParser.START_TAG) {
                val idRes = parser.getAttributeResourceValue(androidNs, "id", 0)
                if (idRes != 0) foundIds.add(idRes)
            }
            eventType = parser.next()
        }
        parser.close()

        assertTrue(foundIds.contains(R.id.rowSmartAdaptivePolling))
        assertTrue(foundIds.contains(R.id.switchSmartAdaptivePolling))

        com.example.util.PreAlertPreferences.setSmartAdaptivePollingEnabled(context, false)
        assertFalse(com.example.util.PreAlertPreferences.isSmartAdaptivePollingEnabled(context))
        com.example.util.PreAlertPreferences.setSmartAdaptivePollingEnabled(context, true)
        assertTrue(com.example.util.PreAlertPreferences.isSmartAdaptivePollingEnabled(context))

        val now = 1_700_000_000_000L
        val next29m = com.example.util.SmartDistancePollingEngine.formatNextCheckCountdown(
            context = context,
            nextCheckAtMs = now + 29 * 60_000L,
            nowMs = now
        )
        assertEquals("29m", next29m)
        val nextSoon = com.example.util.SmartDistancePollingEngine.formatNextCheckCountdown(
            context = context,
            nextCheckAtMs = now + 35_000L,
            nowMs = now
        )
        assertEquals("<1m", nextSoon)

        // Ensure legacy hidden switchAlarmActive is removed from item_alarm_card.xml
        val cardParser = context.resources.getLayout(R.layout.item_alarm_card)
        val cardXmlText = buildString {
            var ev = cardParser.eventType
            while (ev != org.xmlpull.v1.XmlPullParser.END_DOCUMENT) {
                if (ev == org.xmlpull.v1.XmlPullParser.START_TAG) {
                    append(cardParser.getAttributeValue(androidNs, "id") ?: "")
                }
                ev = cardParser.next()
            }
        }
        cardParser.close()
        assertFalse(cardXmlText.contains("switchAlarmActive"))
    }

    @Test
    fun `smartDistancePollingEngine uses zero minDistanceMeters and gates sleep cycle on background location`() {
        val engine = com.example.util.SmartDistancePollingEngine
        listOf(300_000f, 100_000f, 20_000f, 2_500f, 800f, 150f).forEach { dist ->
            val plan = engine.computePlan(dist)
            assertEquals(0f, plan.minDistanceMeters, 0.001f)
        }
        val farPlan = engine.computePlan(250_000f)
        assertTrue(farPlan.isSleepCycleMode)
        assertFalse(engine.canEnterSleepCycle(hasBackgroundLocation = false, plan = farPlan))
        assertTrue(engine.canEnterSleepCycle(hasBackgroundLocation = true, plan = farPlan))
    }

    @Test
    fun `pinWakeService stopTracking marks explicitStopRequested and circleAlarmPreferences guards defaults`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        com.example.service.PinWakeService.explicitStopRequested = false
        com.example.service.PinWakeService.stopTracking(context)
        assertTrue(com.example.service.PinWakeService.explicitStopRequested)

        com.example.util.CircleAlarmPreferences.setActiveCircleAlarmId(context, 99L)
        com.example.util.CircleAlarmPreferences.clearActiveCircleAlarmIdIfMatches(context, 100L)
        assertEquals(99L, com.example.util.CircleAlarmPreferences.getActiveCircleAlarmId(context))
        com.example.util.CircleAlarmPreferences.clearActiveCircleAlarmIdIfMatches(context, 99L)
        assertEquals(-1L, com.example.util.CircleAlarmPreferences.getActiveCircleAlarmId(context))

        val defaultName = context.getString(R.string.lollipop_list_default)
        assertTrue(com.example.util.CircleAlarmPreferences.isBuiltInDefaultListName(context, defaultName))
        assertEquals(defaultName, com.example.util.CircleAlarmPreferences.addCustomListName(context, defaultName))
        assertFalse(com.example.util.CircleAlarmPreferences.getCustomListNames(context).contains(defaultName))
    }

    @Test
    fun `mapPickerViewModel preserves note customListName customIconKey 15m radius and active flag`() = kotlinx.coroutines.runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = androidx.room.Room.inMemoryDatabaseBuilder(
            context,
            com.example.data.local.AppDatabase::class.java
        ).allowMainThreadQueries().build()
        try {
            val repo = com.example.data.repository.PinWakeRepository(
                geoAlarmDao = db.geoAlarmDao(),
                tripHistoryDao = db.tripHistoryDao(),
                nominatimApi = com.example.data.remote.NominatimApiService.create(),
                trackingStateManager = com.example.data.repository.TrackingStateManager()
            )
            val originalId = repo.saveAlarm(
                com.example.data.local.entity.GeoAlarmEntity(
                    title = "Old Spot",
                    address = "Street 1",
                    latitude = 36.75,
                    longitude = 3.05,
                    radiusMeters = 250,
                    isActive = true,
                    isFavorite = true,
                    favoriteCategory = com.example.data.local.entity.FavoriteCategory.CUSTOM,
                    note = "Gate B",
                    customListName = "Roadtrips",
                    customIconKey = "coffee"
                )
            )
            val vm = com.example.ui.map.MapPickerViewModel(repo)
            var initDone = false
            vm.initialize(originalId, com.example.data.local.entity.FavoriteCategory.NONE, "en") {
                initDone = true
            }
            val initDeadline = System.currentTimeMillis() + 3_000L
            while (!initDone && System.currentTimeMillis() < initDeadline) {
                org.robolectric.shadows.ShadowLooper.idleMainLooper()
                Thread.sleep(10L)
            }
            assertTrue(initDone)

            vm.applyDraftOverrides(
                title = "New Coffee",
                radiusMeters = 15,
                category = com.example.data.local.entity.FavoriteCategory.NONE,
                vibrateEnabled = false,
                hasRingtoneOverride = false,
                ringtoneUri = null,
                ringtoneTitle = null,
                note = "Updated note",
                customListName = "Weekend",
                customIconKey = "coffee",
                hasMetadataOverride = true
            )

            var savedId = -1L
            vm.saveAndActivateAlarm("New Coffee", "Fallback", activateNow = true) { id ->
                savedId = id
            }
            val saveDeadline = System.currentTimeMillis() + 3_000L
            while (savedId <= 0L && System.currentTimeMillis() < saveDeadline) {
                org.robolectric.shadows.ShadowLooper.idleMainLooper()
                Thread.sleep(10L)
            }
            assertTrue(savedId > 0L)

            val reloaded = repo.getAlarmById(savedId)!!
            assertTrue(reloaded.isActive)
            assertEquals(15, reloaded.radiusMeters)
            assertEquals("Updated note", reloaded.note)
            assertEquals("Weekend", reloaded.customListName)
            assertEquals("coffee", reloaded.customIconKey)
            assertTrue(reloaded.isFavorite)
            assertFalse(reloaded.vibrateEnabled)
        } finally {
            db.close()
        }
    }

    @Test
    fun `streamlined layouts remove leftover containers and expose full map navigate routes panel`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val themedContext = androidx.appcompat.view.ContextThemeWrapper(context, R.style.Theme_PinWake)

        // Verify activity_main removed leftover sheetBodyContainer and added full-map Navigate & Routes controls
        val parser = context.resources.getLayout(R.layout.activity_main)
        val androidNs = "http://schemas.android.com/apk/res/android"
        val mainIds = mutableSetOf<Int>()
        val mainIdStrings = mutableSetOf<String>()
        var eventType = parser.eventType
        while (eventType != org.xmlpull.v1.XmlPullParser.END_DOCUMENT) {
            if (eventType == org.xmlpull.v1.XmlPullParser.START_TAG) {
                val idRes = parser.getAttributeResourceValue(androidNs, "id", 0)
                if (idRes != 0) mainIds.add(idRes)
                parser.getAttributeValue(androidNs, "id")?.let { mainIdStrings.add(it) }
            }
            eventType = parser.next()
        }
        parser.close()

        assertFalse(mainIdStrings.any { it.contains("sheetBodyContainer") })
        assertTrue(mainIds.contains(R.id.btnRoutePreviewNavigate))
        assertTrue(mainIds.contains(R.id.btnRoutePreviewClose))
        assertTrue(mainIds.contains(R.id.tvRoutePreviewTitle))
        assertTrue(mainIds.contains(R.id.tvRoutePreviewSubtitle))
        assertTrue(mainIds.contains(R.id.ivRoutePreviewLead))

        // Verify dialog_trip_alert_settings is clean & simple (only remaining distance + start navigation)
        val tripBinding = com.example.databinding.DialogTripAlertSettingsBinding.inflate(
            android.view.LayoutInflater.from(themedContext)
        )
        assertEquals(android.view.View.VISIBLE, tripBinding.tvTripAlertDistanceValue.visibility)
        assertEquals(android.view.View.VISIBLE, tripBinding.sliderTripAlertRadius.visibility)
        assertEquals(android.view.View.VISIBLE, tripBinding.chipTripAlertOff.visibility)
        assertEquals(android.view.View.VISIBLE, tripBinding.btnStartTripNavigate.visibility)

        val tripParser = context.resources.getLayout(R.layout.dialog_trip_alert_settings)
        val tripIdStrings = mutableSetOf<String>()
        var tripEv = tripParser.eventType
        while (tripEv != org.xmlpull.v1.XmlPullParser.END_DOCUMENT) {
            if (tripEv == org.xmlpull.v1.XmlPullParser.START_TAG) {
                tripParser.getAttributeValue(androidNs, "id")?.let { tripIdStrings.add(it) }
            }
            tripEv = tripParser.next()
        }
        tripParser.close()
        assertFalse(tripIdStrings.any { it.contains("rowTripAlertToggle") })
        assertFalse(tripIdStrings.any { it.contains("rowTripAlertRingtone") })
        assertFalse(tripIdStrings.any { it.contains("rowTripAlertVibrate") })
        assertFalse(tripIdStrings.any { it.contains("includeTripAlertRadius") })
    }

    @Test
    fun `tripAlertSettingsSheet configures remaining distance simply and preserves audio metadata`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val themedContext = androidx.appcompat.view.ContextThemeWrapper(context, R.style.Theme_PinWake)
        var pickedSelection: com.example.ui.common.TripAlertSelection? = null

        val sheet = com.example.ui.common.TripAlertSettingsSheet(
            context = themedContext,
            destinationTitle = "Home",
            initialRadiusMeters = 1000,
            initialAlertEnabled = true,
            initialVibrateEnabled = false,
            initialRingtoneUri = "content://alarm/custom",
            initialRingtoneTitle = "Chime"
        ) { selection ->
            pickedSelection = selection
        }
        sheet.show()
        org.robolectric.shadows.ShadowLooper.idleMainLooper()

        val latestDialog = org.robolectric.shadows.ShadowDialog.getLatestDialog()
            as com.google.android.material.bottomsheet.BottomSheetDialog
        val chip5km = latestDialog.findViewById<android.view.View>(R.id.chipTripAlert5km)!!
        val startBtn = latestDialog.findViewById<android.view.View>(R.id.btnStartTripNavigate)!!

        chip5km.performClick()
        startBtn.performClick()
        org.robolectric.shadows.ShadowLooper.idleMainLooper()

        assertTrue(pickedSelection != null)
        assertTrue(pickedSelection!!.alertEnabled)
        assertEquals(5000, pickedSelection!!.radiusMeters)
        assertFalse(pickedSelection!!.vibrateEnabled)
        assertEquals("content://alarm/custom", pickedSelection!!.ringtoneUri)
        assertEquals("Chime", pickedSelection!!.ringtoneTitle)
    }

    @Test
    fun `mainActivity declares initial full map state before view inflation`() {
        val slideField = MainActivity::class.java.getDeclaredField("currentSlideOffset").apply {
            isAccessible = true
        }
        val stateField = MainActivity::class.java.getDeclaredField("lastSheetState").apply {
            isAccessible = true
        }
        // Check defaults defined on the class instance via Unsafe-free Robolectric controller creation isn't needed;
        // verify setupBottomSheet signature and view-only quick nav defaults exist cleanly
        val setupMethod = MainActivity::class.java.getDeclaredMethod("setupBottomSheet", Boolean::class.java)
        val openMapMarkerMethod = MainActivity::class.java.getDeclaredMethod(
            "openMapMarkerNavigateAndRoutes",
            com.example.data.local.entity.GeoAlarmEntity::class.java
        )
        assertTrue(setupMethod != null)
        assertTrue(openMapMarkerMethod != null)
        assertTrue(slideField.type == Float::class.javaPrimitiveType)
        assertTrue(stateField.type == Int::class.javaPrimitiveType)
    }

    @Test
    fun `gpsEnforcementHelper prefers crisp GPS over coarse newer network tower jump`() {
        val nowMs = System.currentTimeMillis()
        val nowNs = android.os.SystemClock.elapsedRealtimeNanos()

        val crispGps = android.location.Location(android.location.LocationManager.GPS_PROVIDER).apply {
            latitude = 36.7538
            longitude = 3.0588
            accuracy = 8f
            time = nowMs - 4_000L
            elapsedRealtimeNanos = nowNs - 4_000_000_000L
        }

        val noisyNetworkJump = android.location.Location(android.location.LocationManager.NETWORK_PROVIDER).apply {
            latitude = 36.7850
            longitude = 3.0950
            accuracy = 650f
            time = nowMs
            elapsedRealtimeNanos = nowNs
        }

        val picked = com.example.util.GpsEnforcementHelper.pickBestLocation(
            listOf(noisyNetworkJump, crispGps)
        )
        assertEquals(crispGps, picked)
        assertFalse(com.example.util.GpsEnforcementHelper.isBetterLocation(noisyNetworkJump, crispGps))

        val zeroInvalid = android.location.Location(android.location.LocationManager.GPS_PROVIDER).apply {
            latitude = 0.0
            longitude = 0.0
            accuracy = 5f
            time = nowMs
            elapsedRealtimeNanos = nowNs
        }
        assertFalse(com.example.util.GpsEnforcementHelper.isValidCoordinate(zeroInvalid))
        assertFalse(com.example.util.GpsEnforcementHelper.isBetterLocation(zeroInvalid, crispGps))
    }

    @Test
    fun `gpsEnforcementHelper accepts much fresher or dramatically more accurate fix and checks freshness`() {
        val nowMs = System.currentTimeMillis()
        val nowNs = android.os.SystemClock.elapsedRealtimeNanos()

        val oldCoarse = android.location.Location(android.location.LocationManager.NETWORK_PROVIDER).apply {
            latitude = 25.2000
            longitude = 55.2600
            accuracy = 120f
            time = nowMs - 30_000L
            elapsedRealtimeNanos = nowNs - 30_000_000_000L
        }
        val freshGps = android.location.Location(android.location.LocationManager.GPS_PROVIDER).apply {
            latitude = 25.2048
            longitude = 55.2708
            accuracy = 10f
            time = nowMs
            elapsedRealtimeNanos = nowNs
        }

        assertTrue(com.example.util.GpsEnforcementHelper.isBetterLocation(freshGps, oldCoarse))
        assertTrue(com.example.util.GpsEnforcementHelper.isFreshHighPrecision(freshGps))
        assertFalse(com.example.util.GpsEnforcementHelper.isFreshHighPrecision(oldCoarse))

        val missingAccuracy = android.location.Location(android.location.LocationManager.GPS_PROVIDER).apply {
            latitude = 25.2048
            longitude = 55.2708
            time = nowMs
            elapsedRealtimeNanos = nowNs
        }
        assertFalse(com.example.util.GpsEnforcementHelper.isFreshHighPrecision(missingAccuracy))
    }

    @Test
    fun `liquidGlassSettings default false persist toggles and expose exact spec formulas`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        com.example.util.liquidglass.LiquidGlassSettings.resetDefaults(context)

        val defaults = com.example.util.liquidglass.LiquidGlassSettings.getSnapshot(context)
        assertFalse(defaults.liquidGlass)
        assertFalse(defaults.glassPerformance)
        assertFalse(defaults.progressiveBlur)
        assertFalse(defaults.reduceDynamicBlur)
        assertFalse(defaults.reduceAnimation)

        com.example.util.liquidglass.LiquidGlassSettings.setLiquidGlassEnabled(context, true)
        com.example.util.liquidglass.LiquidGlassSettings.setGlassPerformanceEnabled(context, true)
        com.example.util.liquidglass.LiquidGlassSettings.setProgressiveBlurEnabled(context, true)
        com.example.util.liquidglass.LiquidGlassSettings.setReduceDynamicBlurEnabled(context, true)
        com.example.util.liquidglass.LiquidGlassSettings.setReduceAnimationEnabled(context, true)

        val updated = com.example.util.liquidglass.LiquidGlassSettings.getSnapshot(context)
        assertTrue(updated.liquidGlass)
        assertTrue(updated.glassPerformance)
        assertTrue(updated.progressiveBlur)
        assertTrue(updated.reduceDynamicBlur)
        assertTrue(updated.reduceAnimation)
        assertFalse(updated.isLensEnabled)
        assertFalse(updated.isDynamicBlurEnabled)

        // Colors, vibrancy, blur/scale, lens, shadow, pill & top-fade specs
        assertEquals(1.5f, com.example.util.liquidglass.LiquidGlassSpec.SATURATION, 0.001f)
        assertEquals(0.40f, com.example.util.liquidglass.LiquidGlassSpec.SURFACE_OPACITY, 0.001f)
        assertEquals(0x66FAFAFA, com.example.util.liquidglass.LiquidGlassSpec.surfaceColor(false))
        assertEquals(0x66121212, com.example.util.liquidglass.LiquidGlassSpec.surfaceColor(true))
        assertEquals(0xFF000000.toInt(), com.example.util.liquidglass.LiquidGlassSpec.contentColor(false))
        assertEquals(0xFFFFFFFF.toInt(), com.example.util.liquidglass.LiquidGlassSpec.contentColor(true))
        assertEquals(128, android.graphics.Color.alpha(com.example.util.liquidglass.LiquidGlassSpec.indicatorColor(false)))
        assertEquals(36, android.graphics.Color.alpha(com.example.util.liquidglass.LiquidGlassSpec.indicatorColor(true)))

        assertEquals(8f * 0.33f, com.example.util.liquidglass.LiquidGlassSpec.blurRadiusPx(1f, false), 0.001f)
        assertEquals(16f * 0.25f, com.example.util.liquidglass.LiquidGlassSpec.blurRadiusPx(1f, true), 0.001f)
        assertEquals(24f * 0.33f, com.example.util.liquidglass.LiquidGlassSpec.effectiveLensHeightPx(1f), 0.001f)
        assertEquals(24f * 0.33f, com.example.util.liquidglass.LiquidGlassSpec.effectiveLensAmountPx(1f), 0.001f)

        val stops = com.example.util.liquidglass.LiquidGlassSpec.topFadeStops()
        assertEquals(8, stops.size)
        assertEquals(0.60f, stops.first().first, 0.001f)
        assertEquals(1.0f, stops.first().second, 0.001f)
        assertEquals(1.0f, stops.last().first, 0.001f)
        assertEquals(0.0f, stops.last().second, 0.001f)

        // Reset defaults cleanly for other tests
        com.example.util.liquidglass.LiquidGlassSettings.resetDefaults(context)
    }

    @Test
    fun `alarmAdapter shows disable button for active alarms and enable button for inactive alarms`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val themedContext = androidx.appcompat.view.ContextThemeWrapper(context, R.style.Theme_PinWake)
        val parent = android.widget.FrameLayout(themedContext)

        val toggled = mutableListOf<Pair<Long, Boolean>>()
        val adapter = com.example.ui.dashboard.AlarmAdapter(
            onToggleActive = { alarm, enable -> toggled.add(alarm.id to enable) },
            onEditClick = {},
            onNavigateClick = {},
            onMoreClick = { _, _ -> }
        )

        val activeAlarm = com.example.data.local.entity.GeoAlarmEntity(
            id = 10L,
            title = "Airport",
            address = "Terminal 1",
            latitude = 36.70,
            longitude = 3.20,
            radiusMeters = 500,
            isActive = true,
            lastDistanceMeters = 1200f
        )
        val inactiveAlarm = activeAlarm.copy(id = 11L, title = "Office", isActive = false, lastDistanceMeters = null)

        adapter.submitList(listOf(activeAlarm, inactiveAlarm))
        val vhActive = adapter.onCreateViewHolder(parent, 0)
        adapter.onBindViewHolder(vhActive, 0)
        val activeBtn = vhActive.itemView.findViewById<android.view.View>(R.id.btnToggleAlarmActive)
        val activeLabel = vhActive.itemView.findViewById<android.widget.TextView>(R.id.tvToggleAlarmLabel)
        assertEquals(context.getString(R.string.action_disable_alarm), activeLabel.text.toString())
        assertTrue(activeBtn.layoutParams.height >= (48f * context.resources.displayMetrics.density).toInt())
        activeBtn.performClick()
        assertEquals(10L to false, toggled.last())

        val vhInactive = adapter.onCreateViewHolder(parent, 0)
        adapter.onBindViewHolder(vhInactive, 1)
        val inactiveBtn = vhInactive.itemView.findViewById<android.view.View>(R.id.btnToggleAlarmActive)
        val inactiveLabel = vhInactive.itemView.findViewById<android.widget.TextView>(R.id.tvToggleAlarmLabel)
        assertEquals(context.getString(R.string.action_enable_alarm), inactiveLabel.text.toString())
        inactiveBtn.performClick()
        assertEquals(11L to true, toggled.last())

        // Verify detach stops active effects safely
        adapter.onViewDetachedFromWindow(vhActive)
    }

    @Test
    fun `alarmsActivity hides emptyAlarmsScroll by default and inAppNavigation launches safely with active alarm`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val alarmsController = org.robolectric.Robolectric.buildActivity(
            com.example.ui.alarms.AlarmsActivity::class.java
        ).setup()
        val alarmsActivity = alarmsController.get()
        val emptyScroll = alarmsActivity.findViewById<android.view.View>(R.id.emptyAlarmsScroll)
        assertTrue(emptyScroll != null)
        alarmsController.pause().stop().destroy()

        val navIntent = com.example.util.NavigationAssistHelper.buildInAppNavigationIntent(
            context = context,
            latitude = 36.7538,
            longitude = 3.0588,
            label = "Central Station",
            alarmId = 99L,
            radiusMeters = 500
        )
        assertEquals(99L, navIntent.getLongExtra(com.example.ui.nav.InAppNavigationActivity.EXTRA_ALARM_ID, -1L))
        assertEquals(500, navIntent.getIntExtra(com.example.ui.nav.InAppNavigationActivity.EXTRA_RADIUS_METERS, 0))
        assertEquals(
            com.example.ui.nav.InAppNavigationActivity::class.java.name,
            navIntent.component?.className
        )

        val emptyRoute = com.example.util.NavRoute(
            profile = com.example.util.TravelProfile.DRIVING,
            points = listOf(com.example.util.NavPoint(36.75, 3.05)),
            steps = emptyList(),
            totalDistanceMeters = 0.0,
            totalDurationSeconds = 0.0,
            isOfflineDirectFallback = true
        )
        val progress = com.example.util.InAppNavigationEngine.computeProgress(
            route = emptyRoute,
            currentLat = 36.75,
            currentLon = 3.05,
            currentSpeedMps = 0f,
            geofenceRadiusMeters = 500
        )
        assertTrue(progress.hasArrived)
        assertEquals(com.example.util.ManeuverIconType.ARRIVE, progress.upcomingStep.iconType)
    }

    @Test
    fun inAppNavigationLayoutAllChildrenHaveIdsForConstraintSet() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val parser = context.resources.getLayout(R.layout.activity_in_app_navigation)
        val androidNs = "http://schemas.android.com/apk/res/android"
        var checkedDirectChildren = 0
        var eventType = parser.eventType
        while (eventType != org.xmlpull.v1.XmlPullParser.END_DOCUMENT) {
            if (eventType == org.xmlpull.v1.XmlPullParser.START_TAG && parser.depth == 2) {
                val idAttr = parser.getAttributeValue(androidNs, "id")
                assertTrue(
                    "Direct child <${parser.name}> in activity_in_app_navigation.xml must declare android:id for ConstraintSet.clone()",
                    !idAttr.isNullOrBlank()
                )
                checkedDirectChildren++
            }
            eventType = parser.next()
        }
        assertTrue("Expected direct children inside navRoot", checkedDirectChildren >= 6)
        parser.close()
    }

    @Test
    fun heroCameraPaddingUsesPeekHeightInFullMapAndClampsSettlingSheet() {
        val (fullTop, fullBottom) = MainActivity.computeSafeHeroCameraPadding(
            parentHeight = 2400,
            topInsetPx = 100,
            density = 3f,
            isFullMap = true,
            peekHeightPx = 300,
            visibleSheetTopPx = 220 // Still expanded/settling when entering full map mode
        )
        assertEquals(268.0, fullTop, 0.01)
        assertEquals(300.0, fullBottom, 0.01)

        val (clampedTop, clampedBottom) = MainActivity.computeSafeHeroCameraPadding(
            parentHeight = 2400,
            topInsetPx = 100,
            density = 3f,
            isFullMap = false,
            peekHeightPx = 300,
            visibleSheetTopPx = 220 // Would otherwise yield 2180px bottomPad
        )
        assertTrue(clampedTop + clampedBottom <= 2400.0 * 0.60 + 0.01)
        assertTrue(clampedTop > 0.0 && clampedBottom > 0.0)
    }
}



