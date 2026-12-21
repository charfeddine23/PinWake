package com.example.service

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.PinWakeApplication
import com.example.R
import com.example.data.local.entity.GeoAlarmEntity
import com.example.data.local.entity.TripOutcome
import com.example.data.repository.PinWakeRepository
import com.example.data.repository.PollingTier
import com.example.ui.alarm.AlarmRingingActivity
import com.example.util.AlarmVibrationHelper
import com.example.util.CircleAlarmPreferences
import com.example.util.DistanceFormatter
import com.example.util.GpsEnforcementHelper
import com.example.util.NavigationAssistCalculator
import com.example.util.PermissionHelper
import com.example.util.PreAlertPreferences
import com.example.util.SmartDistancePollingEngine
import com.example.util.diagnostics.AppErrorLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.math.abs

class PinWakeService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val evaluationMutex = Mutex()
    private lateinit var repository: PinWakeRepository
    private lateinit var locationManager: LocationManager
    private lateinit var notificationManager: NotificationManager

    private var alarmsObserverJob: Job? = null
    private var currentActiveAlarms: List<GeoAlarmEntity> = emptyList()
    private var currentTier: PollingTier = PollingTier.STANDBY
    private var currentBatterySaver: Boolean = false
    private var currentSmartEnabled: Boolean = true
    private var currentSmartIntervalMs: Long? = null
    private var isSleepingCycleActive: Boolean = false
    private var awaitingSmartWakeFix: Boolean = false
    private var pendingSmartWakeFallbackLocation: Location? = null
    private var smartWakeTimeoutJob: Job? = null
    private var smartPollWakeLock: PowerManager.WakeLock? = null
    private var lastKnownLocation: Location? = null
    private var isForegroundStarted = false
    private var isExplicitlyStopping = false
    private var trackingWakeLock: PowerManager.WakeLock? = null
    private var alarmTriggerWakeLock: PowerManager.WakeLock? = null
    private var fallbackAudioDelayJob: Job? = null
    private var fallbackMediaPlayer: MediaPlayer? = null
    private var awaitingRingingFallbackCleanup = false
    private var providersReceiverRegistered = false
    private val triggeredUpdatedAt = mutableMapOf<Long, Long>()
    private val preAlertUpdatedAt = mutableMapOf<Long, Long>()
    private val lastPersistedDistances = mutableMapOf<Long, Pair<Float, Long>>()
    private val loggedArrivalUpdatedAt = mutableMapOf<Long, Long>()
    private var lastEvalElapsedMs: Long = 0L
    private var lastGpsWatchdogState: Triple<Boolean, Boolean, Boolean>? = null
    private var lastTrackingNotifKey: String? = null
    private var lastTrackingNotifAtMs: Long = 0L
    private var lastWatchdogScheduledAtElapsedMs: Long = 0L
    private var lastWatchdogDelayMs: Long = 0L

    private val providersChangedReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == LocationManager.PROVIDERS_CHANGED_ACTION) {
                handleGpsAvailabilityChange()
            }
        }
    }

    private val locationListener = object : LocationListener {
        override fun onLocationChanged(location: Location) {
            handleLocationUpdate(location)
        }

        override fun onProviderEnabled(provider: String) {
            if (GpsEnforcementHelper.isHighPrecisionProvider(provider)) {
                handleGpsAvailabilityChange()
                if (currentActiveAlarms.isNotEmpty() &&
                    currentTier != PollingTier.STANDBY &&
                    !isSleepingCycleActive
                ) {
                    applyPollingTier(
                        currentTier,
                        batterySaver = false
                    )
                }
            }
        }

        override fun onProviderDisabled(provider: String) {
            if (GpsEnforcementHelper.isHighPrecisionProvider(provider)) {
                handleGpsAvailabilityChange()
            }
        }

        @Deprecated("Deprecated in Java")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
    }

    override fun onCreate() {
        super.onCreate()
        val app = application as PinWakeApplication
        repository = app.container.repository
        locationManager = getSystemService(LocationManager::class.java)
        notificationManager = getSystemService(NotificationManager::class.java)
        if (!providersReceiverRegistered) {
            ContextCompat.registerReceiver(
                this,
                providersChangedReceiver,
                IntentFilter(LocationManager.PROVIDERS_CHANGED_ACTION),
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
            providersReceiverRegistered = true
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        AppErrorLogger.recordBreadcrumb("Service", "onStartCommand action=${intent?.action ?: "START"}")
        isExplicitlyStopping = false
        if (intent?.action != ACTION_STOP_TRACKING) {
            explicitStopRequested = false
        }
        // Always enter foreground synchronously before any async branching or stopSelf()
        // to satisfy Android 12+ startForegroundService() contract and avoid ANR/crash.
        if (!ensureForegroundStartedSafe()) {
            stopSelf()
            return START_NOT_STICKY
        }

        when (intent?.action) {
            ACTION_STOP_TRACKING -> {
                serviceScope.launch {
                    if (repository.getActiveAlarmsOnce().isEmpty()) {
                        stopTrackingAndSelf()
                    } else {
                        observeActiveAlarms()
                    }
                }
                return START_NOT_STICKY
            }
            ACTION_CANCEL_ALL -> {
                serviceScope.launch {
                    val active = repository.getActiveAlarmsOnce()
                    active.forEach { alarm ->
                        repository.recordTripOutcome(alarm, TripOutcome.CANCELLED)
                        cancelAlarmNotifications(alarm.id)
                    }
                    CircleAlarmPreferences.clearActiveCircleAlarmId(this@PinWakeService)
                    triggeredUpdatedAt.clear()
                    preAlertUpdatedAt.clear()
                    repository.deactivateAllAlarms()
                    stopTrackingAndSelf()
                }
                return START_NOT_STICKY
            }
            ACTION_DISMISS_ALARM -> {
                val alarmId = intent.getLongExtra(EXTRA_ALARM_ID, -1L)
                cancelAlarmNotifications(alarmId)
                sendBroadcast(Intent(ACTION_FINISH_RINGING_UI).setPackage(packageName))
                serviceScope.launch {
                    if (alarmId > 0L) {
                        triggeredUpdatedAt.remove(alarmId)
                        preAlertUpdatedAt.remove(alarmId)
                        CircleAlarmPreferences.clearActiveCircleAlarmIdIfMatches(this@PinWakeService, alarmId)
                        repository.getAlarmById(alarmId)?.let { alarm ->
                            if (loggedArrivalUpdatedAt[alarmId] != alarm.updatedAt) {
                                loggedArrivalUpdatedAt[alarmId] = alarm.updatedAt
                                repository.recordTripOutcome(alarm, TripOutcome.ARRIVED)
                            }
                            if (alarm.isActive) {
                                repository.setAlarmActive(
                                    id = alarmId,
                                    active = false,
                                    lastDistanceMeters = null
                                )
                            }
                        }
                    }
                    observeActiveAlarms()
                }
                return START_STICKY
            }
            ACTION_SNOOZE_500M -> {
                val alarmId = intent.getLongExtra(EXTRA_ALARM_ID, -1L)
                cancelAlarmNotifications(alarmId)
                val dist = intent.getFloatExtra(EXTRA_DISTANCE_METERS, -1f).let { if (it >= 0f) it else null }
                val snoozeMeters = intent.getIntExtra(EXTRA_SNOOZE_METERS, 500)
                sendBroadcast(Intent(ACTION_FINISH_RINGING_UI).setPackage(packageName))
                serviceScope.launch {
                    if (alarmId > 0L) {
                        triggeredUpdatedAt.remove(alarmId)
                        preAlertUpdatedAt.remove(alarmId)
                        loggedArrivalUpdatedAt.remove(alarmId)
                        repository.getAlarmById(alarmId)?.let { alarm ->
                            repository.applySnooze(alarm, dist, snoozeMeters)
                        }
                    }
                    observeActiveAlarms()
                }
                return START_STICKY
            }
            ACTION_SILENCE_FALLBACK_AUDIO -> {
                stopFallbackAlarmAudio()
                serviceScope.launch {
                    if (repository.getActiveAlarmsOnce().isEmpty()) {
                        stopTrackingAndSelf()
                    } else {
                        observeActiveAlarms()
                    }
                }
                return START_STICKY
            }
            ACTION_SMART_POLL_WAKE -> {
                isSleepingCycleActive = false
                awaitingSmartWakeFix = true
                observeActiveAlarms()
                serviceScope.launch {
                    val active = repository.getActiveAlarmsOnce()
                    currentActiveAlarms = active
                    if (active.isEmpty()) {
                        awaitingSmartWakeFix = false
                        if (hasActiveOrPendingFallbackAudio()) {
                            awaitingRingingFallbackCleanup = true
                            pauseTrackingForFallbackAudio()
                        } else {
                            stopTrackingAndSelf()
                        }
                    } else if (!hasLocationPermission()) {
                        awaitingSmartWakeFix = false
                        handleMissingLocationPermission(active.first().title)
                    } else {
                        performSmartWakeBurst()
                    }
                }
                return START_STICKY
            }
            else -> {
                val desiredBatterySaver = false
                val desiredSmart = PreAlertPreferences.isSmartAdaptivePollingEnabled(this)
                if (currentActiveAlarms.isNotEmpty() &&
                    (desiredBatterySaver != currentBatterySaver || desiredSmart != currentSmartEnabled)
                ) {
                    val cached = lastKnownLocation ?: getBestLastKnownLocation()
                    if (cached != null) {
                        serviceScope.launch {
                            evaluateAlarmsAgainstLocation(cached, currentActiveAlarms)
                        }
                    } else {
                        currentSmartEnabled = desiredSmart
                        currentBatterySaver = desiredBatterySaver
                        if (!desiredSmart) {
                            cancelSmartPollWake()
                            cancelSmartWakeTimeout()
                            isSleepingCycleActive = false
                            currentSmartIntervalMs = null
                        }
                        if (currentTier != PollingTier.STANDBY) {
                            applyPollingTier(currentTier, desiredBatterySaver)
                        }
                        repository.trackingStateManager.update {
                            it.copy(
                                isBatterySaver = desiredBatterySaver,
                                smartAdaptiveEnabled = desiredSmart,
                                smartCheckIntervalMs = currentSmartIntervalMs,
                                isSleepingBetweenChecks = isSleepingCycleActive
                            )
                        }
                    }
                }
                observeActiveAlarms()
                return START_STICKY
            }
        }
    }

    private fun cancelAlarmNotifications(alarmId: Long) {
        stopFallbackAlarmAudio()
        releaseAlarmTriggerWakeLock()
        AlarmVibrationHelper.cancelVibration(this)
        notificationManager.cancel(NOTIFICATION_ALARM_ID)
        if (alarmId > 0L) {
            notificationManager.cancel(alarmNotificationId(alarmId))
            notificationManager.cancel(preAlertNotificationId(alarmId))
        }
    }

    private fun ensureForegroundStartedSafe(): Boolean {
        if (isForegroundStarted) return true
        val batterySaver = false
        val smartEnabled = PreAlertPreferences.isSmartAdaptivePollingEnabled(this)
        currentSmartEnabled = smartEnabled
        val initialInterval = if (smartEnabled) SmartDistancePollingEngine.INTERVAL_1_MIN_MS else null
        val notification = buildTrackingNotification(
            title = getString(R.string.app_name),
            body = getString(
                R.string.notif_tracking_body_waiting,
                tierDisplayLabel(PollingTier.BALANCED_10S, batterySaver, smartEnabled, initialInterval)
            )
        )
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceCompat.startForeground(
                    this,
                    NOTIFICATION_TRACKING_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
                )
            } else {
                startForeground(NOTIFICATION_TRACKING_ID, notification)
            }
            isForegroundStarted = true
            true
        }.onFailure { err ->
            AppErrorLogger.recordNonFatal("PinWakeService", "startForeground failed", err)
        }.getOrDefault(false)
    }

    private fun observeActiveAlarms() {
        if (alarmsObserverJob?.isActive == true) return
        alarmsObserverJob = serviceScope.launch {
            // Filter out lastDistanceMeters-only updates so persisting distance telemetry never re-triggers evaluation.
            repository.activeAlarms
                .distinctUntilChangedBy { list ->
                    list.map {
                        listOf(
                            it.id,
                            it.title,
                            it.address,
                            it.latitude,
                            it.longitude,
                            it.radiusMeters,
                            it.isActive,
                            it.vibrateEnabled,
                            it.ringtoneUri,
                            it.snoozedUntilMs,
                            it.updatedAt
                        )
                    }
                }
                .collect { active ->
                    val activeIds = active.map { it.id }.toSet()
                    triggeredUpdatedAt.keys.retainAll(activeIds)
                    preAlertUpdatedAt.keys.retainAll(activeIds)
                    lastPersistedDistances.keys.retainAll(activeIds)

                    // If an alarm was edited, toggled off/on, snoozed, or re-armed from History, clear stale trigger locks
                    active.forEach { alarm ->
                        if (triggeredUpdatedAt[alarm.id] != alarm.updatedAt) {
                            triggeredUpdatedAt.remove(alarm.id)
                        }
                        if (preAlertUpdatedAt[alarm.id] != alarm.updatedAt) {
                            preAlertUpdatedAt.remove(alarm.id)
                        }
                    }

                    currentActiveAlarms = active
                    if (active.isEmpty()) {
                        if (hasActiveOrPendingFallbackAudio()) {
                            awaitingRingingFallbackCleanup = true
                            pauseTrackingForFallbackAudio()
                        } else {
                            stopTrackingAndSelf()
                        }
                        return@collect
                    }

                    if (!hasLocationPermission()) {
                        handleMissingLocationPermission(active.first().title)
                        return@collect
                    }

                    syncWakeLockForActiveTracking()
                    scheduleWatchdogRestart(WATCHDOG_HEARTBEAT_MS)
                    handleGpsAvailabilityChange()

                if (lastKnownLocation == null || !isLocationFresh(lastKnownLocation)) {
                    lastKnownLocation = getBestLastKnownLocation()
                }

                    val loc = lastKnownLocation
                    val gpsReady = GpsEnforcementHelper.isGpsProviderEnabled(this@PinWakeService)
                    val offline = GpsEnforcementHelper.isOffline(this@PinWakeService)
                    if (!awaitingSmartWakeFix && !isSleepingCycleActive && loc != null && isLocationFresh(loc)) {
                        serviceScope.launch {
                            evaluateAlarmsAgainstLocation(loc, currentActiveAlarms)
                        }
                    } else {
                        val batterySaver = false
                        val smartEnabled = PreAlertPreferences.isSmartAdaptivePollingEnabled(this@PinWakeService)
                        currentSmartEnabled = smartEnabled
                        if (!awaitingSmartWakeFix &&
                            !isSleepingCycleActive &&
                            (currentTier == PollingTier.STANDBY || currentBatterySaver != batterySaver)
                        ) {
                            val nextTier = if (currentTier == PollingTier.STANDBY) {
                                PollingTier.BALANCED_10S
                            } else {
                                currentTier
                            }
                            applyPollingTier(nextTier, batterySaver)
                        }
                        val first = active.first()
                        repository.trackingStateManager.update {
                            it.copy(
                                isTracking = true,
                                pollingTier = currentTier,
                                activeAlarmCount = active.size,
                                closestAlarmId = first.id,
                                closestAlarmTitle = first.title,
                                closestDistanceMeters = first.lastDistanceMeters,
                                isGpsEnabled = gpsReady,
                                isGpsDisabledWarning = !gpsReady &&
                                    PreAlertPreferences.isForcedGpsKeepOnEnabled(this@PinWakeService),
                                isOfflineMode = offline,
                                isBatterySaver = batterySaver,
                                smartAdaptiveEnabled = smartEnabled,
                                smartCheckIntervalMs = currentSmartIntervalMs,
                                isSleepingBetweenChecks = isSleepingCycleActive
                            )
                        }
                        updateTrackingNotification(
                            targetTitle = first.title,
                            distanceMeters = first.lastDistanceMeters,
                            tier = currentTier,
                            batterySaver = batterySaver,
                            smartEnabled = smartEnabled,
                            smartIntervalMs = currentSmartIntervalMs
                        )
                    }
                }
        }
    }

    private fun handleLocationUpdate(location: Location) {
        if (!GpsEnforcementHelper.isBetterLocation(location, lastKnownLocation)) {
            if (awaitingSmartWakeFix &&
                GpsEnforcementHelper.isValidCoordinate(location) &&
                (!location.hasAccuracy() || location.accuracy <= 250f) &&
                GpsEnforcementHelper.isBetterLocation(location, pendingSmartWakeFallbackLocation)
            ) {
                pendingSmartWakeFallbackLocation = location
            }
            return
        }
        pendingSmartWakeFallbackLocation = null
        lastKnownLocation = location
        val wasAwaitingWake = awaitingSmartWakeFix
        cancelSmartWakeTimeout()
        val active = currentActiveAlarms
        if (active.isEmpty()) {
            releaseSmartPollWakeLock()
            stopTrackingAndSelf()
            return
        }
        val elapsedNow = SystemClock.elapsedRealtime()
        if (!wasAwaitingWake && elapsedNow - lastEvalElapsedMs < MIN_EVAL_INTERVAL_MS) {
            return
        }
        lastEvalElapsedMs = elapsedNow
        serviceScope.launch {
            evaluateAlarmsAgainstLocation(location, currentActiveAlarms)
        }
    }

    private suspend fun evaluateAlarmsAgainstLocation(
        location: Location,
        activeAlarmsSnapshot: List<GeoAlarmEntity>
    ) = evaluationMutex.withLock {
        lastEvalElapsedMs = SystemClock.elapsedRealtime()
        val evalWakeLock = getSystemService(PowerManager::class.java)?.newWakeLock(
            PowerManager.PARTIAL_WAKE_LOCK,
            "PinWake::EvalStepWakeLock"
        )?.apply {
            setReferenceCounted(false)
            runCatching { acquire(10_000L) }
        }
        try {
            val activeAlarms = withContext(Dispatchers.IO) { repository.getActiveAlarmsOnce() }
            currentActiveAlarms = activeAlarms
            if (activeAlarms.isEmpty()) {
                if (hasActiveOrPendingFallbackAudio()) {
                    awaitingRingingFallbackCleanup = true
                    pauseTrackingForFallbackAudio()
                } else {
                    stopTrackingAndSelf()
                }
                return@withLock
            }

            var closestAlarm: GeoAlarmEntity? = null
            var minDistance = Float.MAX_VALUE
            val distancesByAlarmId = mutableMapOf<Long, Float>()
            val preAlertOffset = PreAlertPreferences.getPreAlertDistanceMeters(this@PinWakeService)
            val now = System.currentTimeMillis()
            val distanceResult = FloatArray(1)

            for (alarm in activeAlarms) {
                Location.distanceBetween(
                    location.latitude,
                    location.longitude,
                    alarm.latitude,
                    alarm.longitude,
                    distanceResult
                )
                val dist = distanceResult[0]
                distancesByAlarmId[alarm.id] = dist
                val prevPersisted = lastPersistedDistances[alarm.id]
                val shouldPersist = prevPersisted == null ||
                    abs(dist - prevPersisted.first) >= DISTANCE_PERSIST_DELTA_METERS ||
                    (now - prevPersisted.second) >= DISTANCE_PERSIST_INTERVAL_MS
                if (shouldPersist) {
                    lastPersistedDistances[alarm.id] = dist to now
                    withContext(Dispatchers.IO) { repository.updateLastDistance(alarm.id, dist) }
                }

                if (dist < minDistance) {
                    minDistance = dist
                    closestAlarm = alarm
                }

                val accuracyAcceptable = !location.hasAccuracy() ||
                    location.provider == LocationManager.GPS_PROVIDER ||
                    location.accuracy <= (alarm.radiusMeters * 1.5f)
                        .coerceAtLeast(if (alarm.radiusMeters < 100) 60f else 500f)

                val alreadyTriggeredForVersion = triggeredUpdatedAt[alarm.id] == alarm.updatedAt
                if (dist <= alarm.radiusMeters &&
                    now >= alarm.snoozedUntilMs &&
                    accuracyAcceptable &&
                    !alreadyTriggeredForVersion
                ) {
                    triggeredUpdatedAt[alarm.id] = alarm.updatedAt
                    preAlertUpdatedAt.remove(alarm.id)
                    notificationManager.cancel(preAlertNotificationId(alarm.id))
                    CircleAlarmPreferences.clearActiveCircleAlarmIdIfMatches(this@PinWakeService, alarm.id)
                    withContext(Dispatchers.IO) {
                        repository.setAlarmActive(alarm.id, active = false, lastDistanceMeters = dist)
                    }
                    triggerUnmissableAlarm(alarm, dist)
                } else if (preAlertOffset > 0 &&
                    dist > alarm.radiusMeters &&
                    dist <= alarm.radiusMeters + preAlertOffset &&
                    now >= alarm.snoozedUntilMs &&
                    accuracyAcceptable &&
                    !alreadyTriggeredForVersion &&
                    preAlertUpdatedAt[alarm.id] != alarm.updatedAt
                ) {
                    preAlertUpdatedAt[alarm.id] = alarm.updatedAt
                    triggerPreAlertNotification(alarm, dist)
                } else if (preAlertOffset == 0 || dist > alarm.radiusMeters + preAlertOffset + 150f) {
                    preAlertUpdatedAt.remove(alarm.id)
                }
            }

            val remaining = withContext(Dispatchers.IO) { repository.getActiveAlarmsOnce() }
            currentActiveAlarms = remaining
            if (remaining.isEmpty()) {
                if (hasActiveOrPendingFallbackAudio()) {
                    awaitingRingingFallbackCleanup = true
                    pauseTrackingForFallbackAudio()
                } else {
                    stopTrackingAndSelf()
                }
                return@withLock
            }

            val batterySaver = false
            val smartEnabled = PreAlertPreferences.isSmartAdaptivePollingEnabled(this@PinWakeService)
            val prevTier = currentTier
            val prevBatterySaver = currentBatterySaver
            val prevSmartEnabled = currentSmartEnabled
            val prevSmartIntervalMs = currentSmartIntervalMs
            val wasSleeping = isSleepingCycleActive
            val wasAwaitingWakeFix = awaitingSmartWakeFix
            var nextCheckAtWallMs: Long? = null

            if (smartEnabled) {
                val remainingToTrigger = SmartDistancePollingEngine.computeMinRemainingToTriggerMeters(
                    distancesByAlarmId = distancesByAlarmId,
                    alarms = remaining,
                    preAlertOffsetMeters = preAlertOffset
                ) ?: minDistance
                val speedMps = if (location.hasSpeed()) location.speed else null
                val plan = SmartDistancePollingEngine.computePlan(
                    remainingToZoneMeters = remainingToTrigger,
                    speedMetersPerSec = speedMps,
                    batterySaverEnabled = batterySaver
                )
                currentSmartEnabled = true
                currentSmartIntervalMs = plan.intervalMs
                currentTier = plan.fallbackTier
                currentBatterySaver = batterySaver

                val canSleepCycle = SmartDistancePollingEngine.canEnterSleepCycle(
                    hasBackgroundLocation = PermissionHelper.hasBackgroundLocation(this@PinWakeService),
                    plan = plan
                )
                if (canSleepCycle) {
                    nextCheckAtWallMs = now + plan.intervalMs
                    enterSmartSleepCycle(plan.intervalMs)
                    scheduleWatchdogRestart(plan.intervalMs + SMART_WATCHDOG_MARGIN_MS)
                } else {
                    cancelSmartPollWake()
                    cancelSmartWakeTimeout()
                    isSleepingCycleActive = false
                    awaitingSmartWakeFix = false
                    val changed = wasAwaitingWakeFix ||
                        wasSleeping ||
                        !prevSmartEnabled ||
                        plan.fallbackTier != prevTier ||
                        batterySaver != prevBatterySaver ||
                        plan.intervalMs != prevSmartIntervalMs
                    if (changed) {
                        applySmartContinuousPolling(
                            intervalMs = plan.intervalMs,
                            minDistanceMeters = plan.minDistanceMeters,
                            tier = plan.fallbackTier,
                            batterySaver = batterySaver
                        )
                    }
                    scheduleWatchdogRestart(
                        maxOf(WATCHDOG_HEARTBEAT_MS, plan.intervalMs + SMART_WATCHDOG_MARGIN_MS)
                    )
                }
            } else {
                currentSmartEnabled = false
                currentSmartIntervalMs = null
                isSleepingCycleActive = false
                awaitingSmartWakeFix = false
                cancelSmartPollWake()
                cancelSmartWakeTimeout()
                val targetTier = PollingTier.forDistance(minDistance)
                if (targetTier != prevTier || batterySaver != prevBatterySaver || wasSleeping || prevSmartEnabled) {
                    applyPollingTier(targetTier, batterySaver)
                }
                scheduleWatchdogRestart(WATCHDOG_HEARTBEAT_MS)
            }

            val target = closestAlarm ?: remaining.first()
            val gpsReady = GpsEnforcementHelper.isGpsProviderEnabled(this@PinWakeService)
            val offline = GpsEnforcementHelper.isOffline(this@PinWakeService)
            if (gpsReady) {
                notificationManager.cancel(NOTIFICATION_GPS_WATCHDOG_ID)
            }
            syncWakeLockForActiveTracking()

            val navMetrics = NavigationAssistCalculator.computeMetrics(
                currentLat = location.latitude,
                currentLon = location.longitude,
                currentSpeedMps = if (location.hasSpeed()) location.speed else null,
                targetLat = target.latitude,
                targetLon = target.longitude
            )

            repository.trackingStateManager.update {
                it.copy(
                    isTracking = true,
                    pollingTier = currentTier,
                    activeAlarmCount = remaining.size,
                    closestAlarmId = target.id,
                    closestAlarmTitle = target.title,
                    closestDistanceMeters = minDistance,
                    closestBearingDegrees = navMetrics.bearingDegrees,
                    closestEtaSeconds = navMetrics.etaSeconds,
                    isEtaFromLiveSpeed = navMetrics.isLiveSpeedEta,
                    lastSpeedMetersPerSec = navMetrics.speedMetersPerSec,
                    lastFixAccuracyMeters = if (location.hasAccuracy()) location.accuracy else null,
                    lastLatitude = location.latitude,
                    lastLongitude = location.longitude,
                    lastUpdatedAtMs = now,
                    isGpsEnabled = gpsReady,
                    isGpsDisabledWarning = !gpsReady &&
                        PreAlertPreferences.isForcedGpsKeepOnEnabled(this@PinWakeService),
                    isOfflineMode = offline,
                    isBatterySaver = batterySaver,
                    locationProvider = location.provider,
                    smartAdaptiveEnabled = currentSmartEnabled,
                    smartCheckIntervalMs = currentSmartIntervalMs,
                    nextCheckAtMs = nextCheckAtWallMs,
                    isSleepingBetweenChecks = isSleepingCycleActive
                )
            }

            updateTrackingNotification(
                targetTitle = target.title,
                distanceMeters = minDistance,
                tier = currentTier,
                batterySaver = batterySaver,
                smartEnabled = currentSmartEnabled,
                smartIntervalMs = currentSmartIntervalMs
            )
        } finally {
            releaseSmartPollWakeLock()
            runCatching {
                if (evalWakeLock?.isHeld == true) evalWakeLock.release()
            }
        }
    }

    private fun isLocationFresh(location: Location?): Boolean {
        if (location == null) return false
        val elapsedNanos = location.elapsedRealtimeNanos
        if (elapsedNanos > 0L) {
            val ageNs = SystemClock.elapsedRealtimeNanos() - elapsedNanos
            return ageNs in -5_000_000_000L..(MAX_CACHED_LOCATION_AGE_MS * 1_000_000L)
        }
        val ageMs = System.currentTimeMillis() - location.time
        return ageMs in -15_000L..MAX_CACHED_LOCATION_AGE_MS
    }

    @SuppressLint("MissingPermission")
    private fun applyPollingTier(tier: PollingTier, batterySaver: Boolean) {
        if (!hasLocationPermission()) {
            val fallbackTitle = currentActiveAlarms.firstOrNull()?.title ?: getString(R.string.app_name)
            handleMissingLocationPermission(fallbackTitle)
            return
        }
        locationManager.removeUpdates(locationListener)
        currentTier = tier
        currentBatterySaver = batterySaver
        if (tier == PollingTier.STANDBY) return

        registerLocationProviders(
            intervalMs = tier.effectiveIntervalMs(batterySaver),
            minDistanceMeters = tier.effectiveMinDistanceMeters(batterySaver)
        )
    }

    @SuppressLint("MissingPermission")
    private fun applySmartContinuousPolling(
        intervalMs: Long,
        minDistanceMeters: Float,
        tier: PollingTier,
        batterySaver: Boolean
    ) {
        if (!hasLocationPermission()) {
            val fallbackTitle = currentActiveAlarms.firstOrNull()?.title ?: getString(R.string.app_name)
            handleMissingLocationPermission(fallbackTitle)
            return
        }
        locationManager.removeUpdates(locationListener)
        currentTier = tier
        currentBatterySaver = batterySaver
        registerLocationProviders(intervalMs = intervalMs, minDistanceMeters = minDistanceMeters)
    }

    @SuppressLint("MissingPermission")
    private fun registerLocationProviders(intervalMs: Long, minDistanceMeters: Float) {
        // Hardware GPS + FUSED providers work at maximum precision; network/passive act as fallback
        val providers = GpsEnforcementHelper.supportedProviders(locationManager, includePassive = true)
        for (provider in providers) {
            val effectiveInterval = if (provider == LocationManager.NETWORK_PROVIDER) {
                intervalMs.coerceAtLeast(10_000L)
            } else {
                intervalMs
            }
            try {
                locationManager.requestLocationUpdates(
                    provider,
                    effectiveInterval,
                    minDistanceMeters,
                    locationListener,
                    Looper.getMainLooper()
                )
            } catch (_: SecurityException) {
            } catch (_: IllegalArgumentException) {
            }
        }
    }

    private fun enterSmartSleepCycle(intervalMs: Long) {
        awaitingSmartWakeFix = false
        pendingSmartWakeFallbackLocation = null
        cancelSmartWakeTimeout()
        releaseSmartPollWakeLock()
        // Power down continuous GPS listeners between scheduled wakeups for max battery savings
        locationManager.removeUpdates(locationListener)
        isSleepingCycleActive = true
        scheduleSmartPollWake(intervalMs)
    }

    @SuppressLint("MissingPermission", "WakelockTimeout")
    private fun performSmartWakeBurst() {
        if (!hasLocationPermission()) {
            val fallbackTitle = currentActiveAlarms.firstOrNull()?.title ?: getString(R.string.app_name)
            handleMissingLocationPermission(fallbackTitle)
            return
        }
        cancelSmartWakeTimeout()
        isSleepingCycleActive = false
        awaitingSmartWakeFix = true
        pendingSmartWakeFallbackLocation = null

        val pm = getSystemService(PowerManager::class.java)
        if (pm != null) {
            releaseSmartPollWakeLock()
            smartPollWakeLock = pm.newWakeLock(
                PowerManager.PARTIAL_WAKE_LOCK,
                "PinWake::SmartCheckBurstLock"
            ).apply {
                setReferenceCounted(false)
                runCatching { acquire(SMART_FIX_TIMEOUT_MS + 8_000L) }
            }
        }

        locationManager.removeUpdates(locationListener)
        registerLocationProviders(intervalMs = SMART_BURST_INTERVAL_MS, minDistanceMeters = 0f)

        smartWakeTimeoutJob = serviceScope.launch {
            delay(SMART_FIX_TIMEOUT_MS)
            if (!awaitingSmartWakeFix) return@launch
            val fallbackFix = pendingSmartWakeFallbackLocation
            pendingSmartWakeFallbackLocation = null
            if (fallbackFix != null && currentActiveAlarms.isNotEmpty()) {
                lastKnownLocation = fallbackFix
                evaluateAlarmsAgainstLocation(fallbackFix, currentActiveAlarms)
                releaseSmartPollWakeLock()
                return@launch
            }
            awaitingSmartWakeFix = false
            val retryMs = (currentSmartIntervalMs ?: SmartDistancePollingEngine.INTERVAL_1_MIN_MS)
                .coerceAtMost(SmartDistancePollingEngine.INTERVAL_5_MIN_MS)
            if (currentActiveAlarms.isNotEmpty() &&
                PreAlertPreferences.isSmartAdaptivePollingEnabled(this@PinWakeService)
            ) {
                enterSmartSleepCycle(retryMs)
                scheduleWatchdogRestart(retryMs + SMART_WATCHDOG_MARGIN_MS)
                repository.trackingStateManager.update {
                    it.copy(
                        isSleepingBetweenChecks = true,
                        nextCheckAtMs = System.currentTimeMillis() + retryMs
                    )
                }
            }
            releaseSmartPollWakeLock()
        }
    }

    private fun cancelSmartWakeTimeout() {
        smartWakeTimeoutJob?.cancel()
        smartWakeTimeoutJob = null
    }

    private fun releaseSmartPollWakeLock() {
        runCatching {
            if (smartPollWakeLock?.isHeld == true) {
                smartPollWakeLock?.release()
            }
        }
        smartPollWakeLock = null
    }

    @SuppressLint("MissingPermission")
    private fun getBestLastKnownLocation(): Location? =
        GpsEnforcementHelper.getBestLocation(this)

    private fun handleGpsAvailabilityChange() {
        val gpsReady = GpsEnforcementHelper.isGpsProviderEnabled(this)
        val offline = GpsEnforcementHelper.isOffline(this)
        val hasActive = currentActiveAlarms.isNotEmpty()
        val enforceForced = PreAlertPreferences.isForcedGpsKeepOnEnabled(this)
        val shouldAlert = hasActive && !gpsReady && enforceForced
        val newState = Triple(gpsReady, offline, shouldAlert)
        if (lastGpsWatchdogState == newState) return
        lastGpsWatchdogState = newState

        repository.trackingStateManager.update {
            it.copy(
                isGpsEnabled = gpsReady,
                isGpsDisabledWarning = shouldAlert,
                isOfflineMode = offline
            )
        }

        if (shouldAlert) {
            showGpsDisabledWatchdogAlert()
        } else {
            notificationManager.cancel(NOTIFICATION_GPS_WATCHDOG_ID)
        }
    }

    private fun showGpsDisabledWatchdogAlert() {
        val openLocationSettingsIntent = GpsEnforcementHelper.buildLocationSettingsIntent().apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val settingsPending = PendingIntent.getActivity(
            this,
            NOTIFICATION_GPS_WATCHDOG_ID,
            openLocationSettingsIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val openAppIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(MainActivity.EXTRA_PROMPT_ENABLE_GPS, true)
        }
        val appPending = PendingIntent.getActivity(
            this,
            NOTIFICATION_GPS_WATCHDOG_ID + 1,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val alertNotification = NotificationCompat.Builder(this, PinWakeApplication.CHANNEL_GPS_WATCHDOG)
            .setSmallIcon(R.drawable.ic_gps_warning)
            .setContentTitle(getString(R.string.notif_gps_disabled_title))
            .setContentText(getString(R.string.notif_gps_disabled_body))
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOngoing(true)
            .setAutoCancel(false)
            .setContentIntent(settingsPending)
            .setFullScreenIntent(appPending, true)
            .addAction(
                R.drawable.ic_gps_warning,
                getString(R.string.notif_action_enable_gps),
                settingsPending
            )
            .build()

        notificationManager.notify(NOTIFICATION_GPS_WATCHDOG_ID, alertNotification)
        AlarmVibrationHelper.vibrateAttention(this)
    }

    private fun handleMissingLocationPermission(targetTitle: String) {
        cancelSmartPollWake()
        cancelSmartWakeTimeout()
        releaseSmartPollWakeLock()
        isSleepingCycleActive = false
        awaitingSmartWakeFix = false
        locationManager.removeUpdates(locationListener)
        releaseTrackingWakeLock()
        currentTier = PollingTier.STANDBY
        currentSmartIntervalMs = null
        repository.trackingStateManager.update {
            it.copy(
                isTracking = false,
                pollingTier = PollingTier.STANDBY,
                isGpsDisabledWarning = true,
                smartCheckIntervalMs = null,
                nextCheckAtMs = null,
                isSleepingBetweenChecks = false
            )
        }
        notificationManager.notify(
            NOTIFICATION_TRACKING_ID,
            buildTrackingNotification(
                title = getString(R.string.notif_tracking_title, targetTitle),
                body = getString(R.string.perm_location_needed_to_arm)
            )
        )
    }

    @SuppressLint("WakelockTimeout")
    private fun syncWakeLockForActiveTracking() {
        // Only hold a continuous partial wakelock during close-approach precision polling to save battery.
        if (currentActiveAlarms.isNotEmpty() && currentTier == PollingTier.PRECISION_2S && !isSleepingCycleActive) {
            val pm = getSystemService(PowerManager::class.java) ?: return
            val wl = trackingWakeLock ?: pm.newWakeLock(
                PowerManager.PARTIAL_WAKE_LOCK,
                "PinWake::PrecisionApproachWakeLock"
            ).also {
                it.setReferenceCounted(false)
                trackingWakeLock = it
            }
            runCatching { wl.acquire(15 * 60 * 1000L) }
        } else {
            releaseTrackingWakeLock()
        }
    }

    private fun releaseTrackingWakeLock() {
        runCatching {
            if (trackingWakeLock?.isHeld == true) {
                trackingWakeLock?.release()
            }
        }
        trackingWakeLock = null
    }

    private fun releaseAlarmTriggerWakeLock() {
        runCatching {
            if (alarmTriggerWakeLock?.isHeld == true) {
                alarmTriggerWakeLock?.release()
            }
        }
        alarmTriggerWakeLock = null
    }

    private fun hasLocationPermission(): Boolean {
        val fine = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        val coarse = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        return fine || coarse
    }

    private fun triggerUnmissableAlarm(alarm: GeoAlarmEntity, distanceMeters: Float) {
        val powerManager = getSystemService(PowerManager::class.java)
        releaseAlarmTriggerWakeLock()
        alarmTriggerWakeLock = powerManager?.newWakeLock(
            PowerManager.PARTIAL_WAKE_LOCK,
            "PinWake::AlarmTriggerWakeLock"
        )?.apply {
            setReferenceCounted(false)
            runCatching { acquire(20_000L) }
        }

        val alarmIntent = Intent(this, AlarmRingingActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_CLEAR_TOP or
                Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(EXTRA_ALARM_ID, alarm.id)
            putExtra(EXTRA_ALARM_TITLE, alarm.title)
            putExtra(EXTRA_ALARM_ADDRESS, alarm.address)
            putExtra(EXTRA_ALARM_RADIUS, alarm.radiusMeters)
            putExtra(EXTRA_ALARM_VIBRATE, alarm.vibrateEnabled)
            alarm.ringtoneUri?.let { putExtra(EXTRA_ALARM_RINGTONE_URI, it) }
            putExtra(EXTRA_DISTANCE_METERS, distanceMeters)
        }

        val baseReqCode = requestCodeBase(alarm.id)
        val fullScreenPendingIntent = PendingIntent.getActivity(
            this,
            baseReqCode,
            alarmIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val snoozeIntent = Intent(this, AlarmActionReceiver::class.java).apply {
            action = AlarmActionReceiver.ACTION_SNOOZE_500M
            putExtra(EXTRA_ALARM_ID, alarm.id)
            putExtra(EXTRA_DISTANCE_METERS, distanceMeters)
        }
        val snoozePending = PendingIntent.getBroadcast(
            this,
            baseReqCode + 1,
            snoozeIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val dismissIntent = Intent(this, AlarmActionReceiver::class.java).apply {
            action = AlarmActionReceiver.ACTION_DISMISS_ALARM
            putExtra(EXTRA_ALARM_ID, alarm.id)
        }
        val dismissPending = PendingIntent.getBroadcast(
            this,
            baseReqCode + 2,
            dismissIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val alarmNotification = NotificationCompat.Builder(this, PinWakeApplication.CHANNEL_ALARM)
            .setSmallIcon(R.drawable.ic_pin_wake)
            .setContentTitle(getString(R.string.notif_alarm_arrived_title, alarm.title))
            .setContentText(getString(R.string.notif_alarm_arrived_body, alarm.radiusMeters))
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOngoing(true)
            .setAutoCancel(false)
            .setFullScreenIntent(fullScreenPendingIntent, true)
            .setContentIntent(fullScreenPendingIntent)
            .addAction(
                R.drawable.ic_snooze,
                getString(R.string.alarm_snooze_500m),
                snoozePending
            )
            .addAction(
                R.drawable.ic_close,
                getString(R.string.notif_action_dismiss),
                dismissPending
            )
            .build()

        notificationManager.notify(alarmNotificationId(alarm.id), alarmNotification)

        if (alarm.vibrateEnabled) {
            AlarmVibrationHelper.startLoopingArrivalVibration(this)
        }

        runCatching {
            startActivity(alarmIntent)
        }

        // If full-screen activity launch was deferred by the OS (e.g. unlocked background),
        // play fallback audio directly from the service until AlarmRingingActivity takes over or dismissed.
        fallbackAudioDelayJob?.cancel()
        isFallbackPendingOrPlaying = true
        fallbackAudioDelayJob = serviceScope.launch {
            delay(700L)
            if (!AlarmRingingActivity.isRingingUiActive) {
                startFallbackAlarmAudio(alarm.ringtoneUri)
            } else {
                isFallbackPendingOrPlaying = isFallbackAudioPlaying
                if (awaitingRingingFallbackCleanup &&
                    repository.getActiveAlarmsOnce().isEmpty() &&
                    !isFallbackAudioPlaying
                ) {
                    stopTrackingAndSelf()
                }
            }
        }
    }

    private fun startFallbackAlarmAudio(customRingtoneUriRaw: String?) {
        if (fallbackMediaPlayer != null) return
        val candidateUris = buildList {
            customRingtoneUriRaw
                ?.takeIf { it.startsWith("content://") || it.startsWith("android.resource://") }
                ?.let { runCatching { Uri.parse(it) }.getOrNull() }
                ?.let(::add)
            RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)?.let(::add)
            RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)?.let(::add)
            RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)?.let(::add)
        }.distinct()
        if (candidateUris.isEmpty()) {
            isFallbackPendingOrPlaying = false
            return
        }
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ALARM)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
        startFallbackPlayerWithCascade(candidateUris, index = 0, attrs = attrs)
    }

    private fun startFallbackPlayerWithCascade(
        uris: List<Uri>,
        index: Int,
        attrs: AudioAttributes
    ) {
        if (index >= uris.size || AlarmRingingActivity.isRingingUiActive) {
            isFallbackAudioPlaying = false
            isFallbackPendingOrPlaying = false
            return
        }
        val targetUri = uris[index]
        val started = runCatching {
            val mp = MediaPlayer().apply {
                setAudioAttributes(attrs)
                setDataSource(applicationContext, targetUri)
                isLooping = true
                setOnPreparedListener { prepared ->
                    if (AlarmRingingActivity.isRingingUiActive || fallbackMediaPlayer !== prepared) {
                        runCatching { prepared.release() }
                        if (fallbackMediaPlayer === prepared) {
                            fallbackMediaPlayer = null
                            isFallbackAudioPlaying = false
                            isFallbackPendingOrPlaying = false
                        }
                        return@setOnPreparedListener
                    }
                    val playOk = runCatching {
                        prepared.start()
                        true
                    }.getOrDefault(false)
                    if (playOk) {
                        isFallbackAudioPlaying = true
                    } else {
                        runCatching { prepared.release() }
                        if (fallbackMediaPlayer === prepared) fallbackMediaPlayer = null
                        isFallbackAudioPlaying = false
                        startFallbackPlayerWithCascade(uris, index + 1, attrs)
                    }
                }
                setOnErrorListener { failed, _, _ ->
                    runCatching { failed.release() }
                    if (fallbackMediaPlayer === failed) fallbackMediaPlayer = null
                    isFallbackAudioPlaying = false
                    startFallbackPlayerWithCascade(uris, index + 1, attrs)
                    true
                }
                prepareAsync()
            }
            fallbackMediaPlayer = mp
            true
        }.getOrDefault(false)

        if (!started) {
            fallbackMediaPlayer = null
            isFallbackAudioPlaying = false
            startFallbackPlayerWithCascade(uris, index + 1, attrs)
        }
    }

    private fun hasActiveOrPendingFallbackAudio(): Boolean =
        isFallbackPendingOrPlaying ||
            isFallbackAudioPlaying ||
            fallbackMediaPlayer != null ||
            fallbackAudioDelayJob?.isActive == true

    private fun pauseTrackingForFallbackAudio() {
        cancelWatchdogRestart()
        cancelSmartPollWake()
        cancelSmartWakeTimeout()
        releaseSmartPollWakeLock()
        isSleepingCycleActive = false
        awaitingSmartWakeFix = false
        currentSmartIntervalMs = null
        locationManager.removeUpdates(locationListener)
        notificationManager.cancel(NOTIFICATION_GPS_WATCHDOG_ID)
        releaseTrackingWakeLock()
        currentTier = PollingTier.STANDBY
        currentBatterySaver = false
        repository.trackingStateManager.resetToStandby()
    }

    private fun stopFallbackAlarmAudio() {
        fallbackAudioDelayJob?.cancel()
        fallbackAudioDelayJob = null
        isFallbackAudioPlaying = false
        isFallbackPendingOrPlaying = false
        runCatching {
            fallbackMediaPlayer?.let {
                if (it.isPlaying) it.stop()
                it.release()
            }
        }
        fallbackMediaPlayer = null
    }

    private fun triggerPreAlertNotification(alarm: GeoAlarmEntity, distanceMeters: Float) {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPending = PendingIntent.getActivity(
            this,
            preAlertNotificationId(alarm.id),
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val distLabel = DistanceFormatter.formatCompactDistance(this, distanceMeters)
        val notification = NotificationCompat.Builder(this, PinWakeApplication.CHANNEL_PRE_ALERT)
            .setSmallIcon(R.drawable.ic_pin_wake)
            .setContentTitle(getString(R.string.notif_pre_alert_title, alarm.title))
            .setContentText(getString(R.string.notif_pre_alert_body, distLabel, alarm.radiusMeters))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setAutoCancel(true)
            .setContentIntent(openPending)
            .build()

        notificationManager.notify(preAlertNotificationId(alarm.id), notification)

        if (alarm.vibrateEnabled) {
            AlarmVibrationHelper.vibratePreAlert(this)
        }
    }

    private fun requestCodeBase(alarmId: Long): Int =
        ((alarmId * 31L) and 0x0FFF_FFF0L).toInt()

    fun alarmNotificationId(alarmId: Long): Int =
        if (alarmId > 0L) NOTIFICATION_ALARM_BASE_ID + ((alarmId and 0x03FFL).toInt())
        else NOTIFICATION_ALARM_ID

    private fun preAlertNotificationId(alarmId: Long): Int =
        NOTIFICATION_PRE_ALERT_BASE_ID + ((alarmId and 0x03FFL).toInt())

    private fun updateTrackingNotification(
        targetTitle: String,
        distanceMeters: Float?,
        tier: PollingTier,
        batterySaver: Boolean,
        smartEnabled: Boolean = currentSmartEnabled,
        smartIntervalMs: Long? = currentSmartIntervalMs
    ) {
        val title = getString(R.string.notif_tracking_title, targetTitle)
        val tierLabel = tierDisplayLabel(tier, batterySaver, smartEnabled, smartIntervalMs)
        val body = if (distanceMeters != null) {
            getString(
                R.string.notif_tracking_body_dist,
                DistanceFormatter.formatCompactDistance(this, distanceMeters),
                tierLabel
            )
        } else {
            getString(R.string.notif_tracking_body_waiting, tierLabel)
        }
        val key = "$title|$body"
        val elapsedNow = SystemClock.elapsedRealtime()
        if (key == lastTrackingNotifKey) return
        if (lastTrackingNotifKey != null && elapsedNow - lastTrackingNotifAtMs < NOTIF_MIN_INTERVAL_MS) {
            return
        }
        lastTrackingNotifKey = key
        lastTrackingNotifAtMs = elapsedNow
        notificationManager.notify(
            NOTIFICATION_TRACKING_ID,
            buildTrackingNotification(title, body)
        )
    }

    private fun buildTrackingNotification(title: String, body: String): Notification {
        val openAppIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPending = PendingIntent.getActivity(
            this,
            101,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val cancelIntent = Intent(this, AlarmActionReceiver::class.java).apply {
            action = AlarmActionReceiver.ACTION_CANCEL_ALARM
        }
        val cancelPending = PendingIntent.getBroadcast(
            this,
            102,
            cancelIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, PinWakeApplication.CHANNEL_TRACKING)
            .setSmallIcon(R.drawable.ic_pin_wake)
            .setContentTitle(title)
            .setContentText(body)
            .setContentIntent(openPending)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(
                R.drawable.ic_close,
                getString(R.string.notif_action_cancel),
                cancelPending
            )
            .build()
    }

    private fun tierDisplayLabel(
        tier: PollingTier,
        batterySaver: Boolean,
        smartEnabled: Boolean = currentSmartEnabled,
        smartIntervalMs: Long? = currentSmartIntervalMs
    ): String {
        if (smartEnabled && tier != PollingTier.STANDBY && smartIntervalMs != null) {
            return SmartDistancePollingEngine.formatIntervalBadge(this, smartIntervalMs, batterySaver)
        }
        val base = when (tier) {
            PollingTier.STANDBY -> getString(R.string.status_standby)
            PollingTier.ECO_30S -> getString(R.string.status_tracking_eco)
            PollingTier.BALANCED_10S -> getString(R.string.status_tracking_balanced)
            PollingTier.PRECISION_2S -> getString(R.string.status_tracking_precision)
        }
        return if (batterySaver && tier != PollingTier.STANDBY) {
            getString(R.string.battery_saver_tier_format, base)
        } else {
            base
        }
    }

    @SuppressLint("MissingPermission")
    private fun scheduleWatchdogRestart(delayMs: Long) {
        val elapsedNow = SystemClock.elapsedRealtime()
        if (lastWatchdogDelayMs == delayMs &&
            elapsedNow - lastWatchdogScheduledAtElapsedMs < WATCHDOG_RESCHEDULE_DEBOUNCE_MS
        ) {
            return
        }
        lastWatchdogDelayMs = delayMs
        lastWatchdogScheduledAtElapsedMs = elapsedNow
        val restartIntent = Intent(this, BootAndWatchdogReceiver::class.java).apply {
            action = BootAndWatchdogReceiver.ACTION_WATCHDOG_RESTART
        }
        val restartPending = PendingIntent.getBroadcast(
            this,
            NOTIFICATION_TRACKING_ID + 7,
            restartIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val am = getSystemService(AlarmManager::class.java) ?: return
        val triggerAt = elapsedNow + delayMs
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                if (am.canScheduleExactAlarms()) {
                    am.setExactAndAllowWhileIdle(
                        AlarmManager.ELAPSED_REALTIME_WAKEUP,
                        triggerAt,
                        restartPending
                    )
                } else {
                    am.setAndAllowWhileIdle(
                        AlarmManager.ELAPSED_REALTIME_WAKEUP,
                        triggerAt,
                        restartPending
                    )
                }
            } else {
                am.setExactAndAllowWhileIdle(
                    AlarmManager.ELAPSED_REALTIME_WAKEUP,
                    triggerAt,
                    restartPending
                )
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun scheduleSmartPollWake(delayMs: Long) {
        val wakeIntent = Intent(this, PinWakeService::class.java).apply {
            action = ACTION_SMART_POLL_WAKE
        }
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val wakePending = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            PendingIntent.getForegroundService(this, NOTIFICATION_TRACKING_ID + 9, wakeIntent, flags)
        } else {
            PendingIntent.getService(this, NOTIFICATION_TRACKING_ID + 9, wakeIntent, flags)
        }
        val am = getSystemService(AlarmManager::class.java) ?: return
        val triggerAt = SystemClock.elapsedRealtime() + delayMs
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                if (am.canScheduleExactAlarms()) {
                    am.setExactAndAllowWhileIdle(
                        AlarmManager.ELAPSED_REALTIME_WAKEUP,
                        triggerAt,
                        wakePending
                    )
                } else {
                    am.setAndAllowWhileIdle(
                        AlarmManager.ELAPSED_REALTIME_WAKEUP,
                        triggerAt,
                        wakePending
                    )
                }
            } else {
                am.setExactAndAllowWhileIdle(
                    AlarmManager.ELAPSED_REALTIME_WAKEUP,
                    triggerAt,
                    wakePending
                )
            }
        }
    }

    private fun cancelSmartPollWake() {
        val wakeIntent = Intent(this, PinWakeService::class.java).apply {
            action = ACTION_SMART_POLL_WAKE
        }
        val flags = PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
        val wakePending = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            PendingIntent.getForegroundService(this, NOTIFICATION_TRACKING_ID + 9, wakeIntent, flags)
        } else {
            PendingIntent.getService(this, NOTIFICATION_TRACKING_ID + 9, wakeIntent, flags)
        }
        if (wakePending != null) {
            runCatching {
                getSystemService(AlarmManager::class.java)?.cancel(wakePending)
                wakePending.cancel()
            }
        }
    }

    private fun cancelWatchdogRestart() {
        val restartIntent = Intent(this, BootAndWatchdogReceiver::class.java).apply {
            action = BootAndWatchdogReceiver.ACTION_WATCHDOG_RESTART
        }
        val restartPending = PendingIntent.getBroadcast(
            this,
            NOTIFICATION_TRACKING_ID + 7,
            restartIntent,
            PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
        )
        if (restartPending != null) {
            runCatching {
                getSystemService(AlarmManager::class.java)?.cancel(restartPending)
                restartPending.cancel()
            }
        }
    }

    private fun stopTrackingAndSelf() {
        awaitingRingingFallbackCleanup = false
        isFallbackPendingOrPlaying = false
        isExplicitlyStopping = true
        cancelWatchdogRestart()
        cancelSmartPollWake()
        cancelSmartWakeTimeout()
        releaseSmartPollWakeLock()
        isSleepingCycleActive = false
        awaitingSmartWakeFix = false
        currentSmartIntervalMs = null
        lastGpsWatchdogState = null
        lastTrackingNotifKey = null
        lastTrackingNotifAtMs = 0L
        lastWatchdogScheduledAtElapsedMs = 0L
        lastWatchdogDelayMs = 0L
        locationManager.removeUpdates(locationListener)
        notificationManager.cancel(NOTIFICATION_GPS_WATCHDOG_ID)
        releaseTrackingWakeLock()
        currentTier = PollingTier.STANDBY
        currentBatterySaver = false
        repository.trackingStateManager.resetToStandby()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        isForegroundStarted = false
        stopSelf()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        if (currentActiveAlarms.isNotEmpty() && hasLocationPermission()) {
            scheduleWatchdogRestart(1_200L)
        }
    }

    override fun onDestroy() {
        val shouldSelfHeal = !isExplicitlyStopping &&
            !explicitStopRequested &&
            currentActiveAlarms.isNotEmpty() &&
            hasLocationPermission()
        if (shouldSelfHeal) {
            val smartMs = currentSmartIntervalMs
            val healDelay = if (isSleepingCycleActive && smartMs != null) {
                (smartMs + SMART_WATCHDOG_MARGIN_MS).coerceAtLeast(WATCHDOG_HEARTBEAT_MS)
            } else {
                1_500L
            }
            scheduleWatchdogRestart(healDelay)
        } else {
            cancelWatchdogRestart()
            cancelSmartPollWake()
        }
        cancelSmartWakeTimeout()
        releaseSmartPollWakeLock()
        locationManager.removeUpdates(locationListener)
        notificationManager.cancel(NOTIFICATION_GPS_WATCHDOG_ID)
        stopFallbackAlarmAudio()
        releaseAlarmTriggerWakeLock()
        releaseTrackingWakeLock()
        if (providersReceiverRegistered) {
            runCatching { unregisterReceiver(providersChangedReceiver) }
            providersReceiverRegistered = false
        }
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        @Volatile
        var isFallbackAudioPlaying: Boolean = false

        @Volatile
        var isFallbackPendingOrPlaying: Boolean = false

        @Volatile
        internal var explicitStopRequested: Boolean = false

        const val NOTIFICATION_TRACKING_ID = 4001
        const val NOTIFICATION_ALARM_ID = 4002
        const val NOTIFICATION_GPS_WATCHDOG_ID = 4003
        const val NOTIFICATION_ALARM_BASE_ID = 5000
        const val NOTIFICATION_PRE_ALERT_BASE_ID = 6500
        private const val MAX_CACHED_LOCATION_AGE_MS = 120_000L
        private const val WATCHDOG_HEARTBEAT_MS = 60_000L
        private const val SMART_FIX_TIMEOUT_MS = 22_000L
        private const val SMART_WATCHDOG_MARGIN_MS = 45_000L
        private const val DISTANCE_PERSIST_DELTA_METERS = 10f
        private const val DISTANCE_PERSIST_INTERVAL_MS = 15_000L
        private const val MIN_EVAL_INTERVAL_MS = 1_000L
        private const val SMART_BURST_INTERVAL_MS = 1_500L
        private const val NOTIF_MIN_INTERVAL_MS = 1_000L
        private const val WATCHDOG_RESCHEDULE_DEBOUNCE_MS = 10_000L

        const val ACTION_SYNC_TRACKING = "com.example.service.ACTION_SYNC_TRACKING"
        const val ACTION_SMART_POLL_WAKE = "com.example.service.ACTION_SMART_POLL_WAKE"
        const val ACTION_STOP_TRACKING = "com.example.service.ACTION_STOP_TRACKING"
        const val ACTION_CANCEL_ALL = "com.example.service.ACTION_CANCEL_ALL"
        const val ACTION_SNOOZE_500M = "com.example.service.ACTION_SNOOZE_500M"
        const val ACTION_DISMISS_ALARM = "com.example.service.ACTION_DISMISS_ALARM"
        const val ACTION_SILENCE_FALLBACK_AUDIO = "com.example.service.ACTION_SILENCE_FALLBACK_AUDIO"
        const val ACTION_FINISH_RINGING_UI = "com.example.service.ACTION_FINISH_RINGING_UI"

        const val EXTRA_ALARM_ID = "extra_alarm_id"
        const val EXTRA_ALARM_TITLE = "extra_alarm_title"
        const val EXTRA_ALARM_ADDRESS = "extra_alarm_address"
        const val EXTRA_ALARM_RADIUS = "extra_alarm_radius"
        const val EXTRA_ALARM_VIBRATE = "extra_alarm_vibrate"
        const val EXTRA_ALARM_RINGTONE_URI = "extra_alarm_ringtone_uri"
        const val EXTRA_DISTANCE_METERS = "extra_distance_meters"
        const val EXTRA_SNOOZE_METERS = "extra_snooze_meters"

        fun alarmNotificationIdFor(alarmId: Long): Int =
            if (alarmId > 0L) NOTIFICATION_ALARM_BASE_ID + ((alarmId and 0x03FFL).toInt())
            else NOTIFICATION_ALARM_ID

        fun preAlertNotificationIdFor(alarmId: Long): Int =
            NOTIFICATION_PRE_ALERT_BASE_ID + ((alarmId and 0x03FFL).toInt())

        fun startOrSync(context: Context) {
            startOrSyncWithResult(context)
        }

        fun startOrSyncWithResult(context: Context): Boolean {
            val hasPerm = com.example.util.PermissionHelper.hasTrackingLocation(context)
            if (!hasPerm) return false
            explicitStopRequested = false
            val intent = Intent(context, PinWakeService::class.java).apply {
                action = ACTION_SYNC_TRACKING
            }
            return runCatching {
                ContextCompat.startForegroundService(context, intent)
                true
            }.getOrDefault(false)
        }

        fun stopTracking(context: Context) {
            explicitStopRequested = true
            runCatching {
                context.stopService(Intent(context, PinWakeService::class.java))
            }
        }

        fun snooze500m(context: Context, alarmId: Long, currentDistanceMeters: Float) {
            snoozeMeters(context, alarmId, currentDistanceMeters, 500)
        }

        fun snoozeMeters(
            context: Context,
            alarmId: Long,
            currentDistanceMeters: Float,
            snoozeMeters: Int
        ) {
            AlarmVibrationHelper.cancelVibration(context)
            val nm = context.getSystemService(NotificationManager::class.java)
            nm?.cancel(NOTIFICATION_ALARM_ID)
            nm?.cancel(alarmNotificationIdFor(alarmId))
            nm?.cancel(preAlertNotificationIdFor(alarmId))
            if (!com.example.util.PermissionHelper.hasTrackingLocation(context)) {
                stopFallbackAudioIfNeeded(context)
                return
            }
            val intent = Intent(context, PinWakeService::class.java).apply {
                action = ACTION_SNOOZE_500M
                putExtra(EXTRA_ALARM_ID, alarmId)
                putExtra(EXTRA_DISTANCE_METERS, currentDistanceMeters)
                putExtra(EXTRA_SNOOZE_METERS, snoozeMeters)
            }
            runCatching { ContextCompat.startForegroundService(context, intent) }
        }

        fun dismissAlarm(context: Context, alarmId: Long) {
            AlarmVibrationHelper.cancelVibration(context)
            val nm = context.getSystemService(NotificationManager::class.java)
            nm?.cancel(NOTIFICATION_ALARM_ID)
            if (alarmId > 0L) {
                nm?.cancel(alarmNotificationIdFor(alarmId))
                nm?.cancel(preAlertNotificationIdFor(alarmId))
            }
            if (!com.example.util.PermissionHelper.hasTrackingLocation(context)) {
                stopFallbackAudioIfNeeded(context)
                stopTracking(context)
                return
            }
            val intent = Intent(context, PinWakeService::class.java).apply {
                action = ACTION_DISMISS_ALARM
                putExtra(EXTRA_ALARM_ID, alarmId)
            }
            runCatching { ContextCompat.startForegroundService(context, intent) }
        }

        fun stopFallbackAudioIfNeeded(context: Context) {
            if (!isFallbackAudioPlaying && !isFallbackPendingOrPlaying) return
            val intent = Intent(context, PinWakeService::class.java).apply {
                action = ACTION_SILENCE_FALLBACK_AUDIO
            }
            val sent = runCatching {
                context.startService(intent)
                true
            }.getOrDefault(false)
            if (!sent) {
                isFallbackAudioPlaying = false
                isFallbackPendingOrPlaying = false
            }
        }
    }
}
