package com.example.service

import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import com.example.PinWakeApplication
import com.example.data.local.entity.TripOutcome
import com.example.util.AlarmVibrationHelper
import com.example.util.PermissionHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class AlarmActionReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext as? PinWakeApplication
        val repo = app?.container?.repository
        when (intent.action) {
            ACTION_CANCEL_ALARM -> {
                AlarmVibrationHelper.cancelVibration(context)
                val nm = context.getSystemService(NotificationManager::class.java)
                val cancelIntent = Intent(context, PinWakeService::class.java).apply {
                    action = PinWakeService.ACTION_CANCEL_ALL
                }
                val startedFgs = if (PermissionHelper.hasTrackingLocation(context)) {
                    runCatching {
                        ContextCompat.startForegroundService(context, cancelIntent)
                        true
                    }.getOrDefault(false)
                } else {
                    false
                }
                if (!startedFgs && repo != null) {
                    val pendingResult = goAsync()
                    CoroutineScope(Dispatchers.IO).launch {
                        try {
                            val active = repo.getActiveAlarmsOnce()
                            active.forEach { alarm ->
                                repo.recordTripOutcome(alarm, TripOutcome.CANCELLED)
                                nm?.cancel(PinWakeService.alarmNotificationIdFor(alarm.id))
                                nm?.cancel(PinWakeService.preAlertNotificationIdFor(alarm.id))
                            }
                            repo.deactivateAllAlarms()
                            nm?.cancel(PinWakeService.NOTIFICATION_TRACKING_ID)
                            nm?.cancel(PinWakeService.NOTIFICATION_ALARM_ID)
                            PinWakeService.stopTracking(context)
                        } finally {
                            pendingResult.finish()
                        }
                    }
                }
            }
            ACTION_DISMISS_ALARM -> {
                AlarmVibrationHelper.cancelVibration(context)
                val alarmId = intent.getLongExtra(PinWakeService.EXTRA_ALARM_ID, -1L)
                val nm = context.getSystemService(NotificationManager::class.java)
                nm?.cancel(PinWakeService.NOTIFICATION_ALARM_ID)
                if (alarmId > 0L) {
                    nm?.cancel(PinWakeService.alarmNotificationIdFor(alarmId))
                    nm?.cancel(PinWakeService.preAlertNotificationIdFor(alarmId))
                }
                context.sendBroadcast(
                    Intent(PinWakeService.ACTION_FINISH_RINGING_UI).setPackage(context.packageName)
                )
                if (PermissionHelper.hasTrackingLocation(context)) {
                    PinWakeService.dismissAlarm(context, alarmId)
                } else {
                    PinWakeService.stopFallbackAudioIfNeeded(context)
                    if (repo != null) {
                        val pendingResult = goAsync()
                        CoroutineScope(Dispatchers.IO).launch {
                            try {
                                if (alarmId > 0L) {
                                    repo.getAlarmById(alarmId)?.let { alarm ->
                                        repo.recordTripOutcome(alarm, TripOutcome.ARRIVED)
                                    }
                                    repo.setAlarmActive(
                                        id = alarmId,
                                        active = false,
                                        lastDistanceMeters = null
                                    )
                                }
                                if (repo.getActiveAlarmsOnce().isEmpty()) {
                                    PinWakeService.stopTracking(context)
                                }
                            } finally {
                                pendingResult.finish()
                            }
                        }
                    } else {
                        PinWakeService.stopTracking(context)
                    }
                }
            }
            ACTION_SNOOZE_500M -> {
                AlarmVibrationHelper.cancelVibration(context)
                val alarmId = intent.getLongExtra(PinWakeService.EXTRA_ALARM_ID, -1L)
                val rawDist = intent.getFloatExtra(PinWakeService.EXTRA_DISTANCE_METERS, -1f)
                val distOrNull = rawDist.takeIf { it >= 0f }
                if (alarmId > 0L) {
                    context.sendBroadcast(
                        Intent(PinWakeService.ACTION_FINISH_RINGING_UI).setPackage(context.packageName)
                    )
                    if (PermissionHelper.hasTrackingLocation(context)) {
                        PinWakeService.snooze500m(context, alarmId, rawDist)
                    } else {
                        PinWakeService.stopFallbackAudioIfNeeded(context)
                        if (repo != null) {
                            val pendingResult = goAsync()
                            CoroutineScope(Dispatchers.IO).launch {
                                try {
                                    repo.getAlarmById(alarmId)?.let { alarm ->
                                        repo.applySnooze500m(alarm, distOrNull)
                                    }
                                } finally {
                                    pendingResult.finish()
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    companion object {
        const val ACTION_CANCEL_ALARM = "com.example.ACTION_CANCEL_ALARM"
        const val ACTION_SNOOZE_500M = "com.example.ACTION_SNOOZE_500M"
        const val ACTION_DISMISS_ALARM = "com.example.ACTION_DISMISS_ALARM"
    }
}
