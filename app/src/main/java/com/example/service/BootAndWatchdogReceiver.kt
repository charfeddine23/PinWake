package com.example.service

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import com.example.MainActivity
import com.example.PinWakeApplication
import com.example.R
import com.example.ui.settings.SettingsActivity
import com.example.util.PermissionHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Restores active GPS wake monitoring after device reboot, app update,
 * or watchdog restart whenever any wake alarm is armed.
 */
class BootAndWatchdogReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action
        val isSupportedAction = action == Intent.ACTION_BOOT_COMPLETED ||
            action == Intent.ACTION_MY_PACKAGE_REPLACED ||
            action == ACTION_WATCHDOG_RESTART
        if (!isSupportedAction) return

        val app = context.applicationContext as? PinWakeApplication ?: return
        val repo = app.container.repository
        val pendingResult = goAsync()

        CoroutineScope(Dispatchers.IO).launch {
            try {
                if (PermissionHelper.hasTrackingLocation(context)) {
                    val active = repo.getActiveAlarmsOnce()
                    if (active.isNotEmpty()) {
                        if (PermissionHelper.hasBackgroundLocation(context)) {
                            val started = PinWakeService.startOrSyncWithResult(context)
                            if (!started) {
                                postTrackingInterruptedReminder(context, active.size)
                            }
                        } else {
                            postBackgroundLocationReminder(context, active.size)
                        }
                    }
                }
            } finally {
                pendingResult.finish()
            }
        }
    }

    private fun postBackgroundLocationReminder(context: Context, activeCount: Int) {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        val settingsIntent = Intent(context, SettingsActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val contentPending = PendingIntent.getActivity(
            context,
            NOTIFICATION_BG_LOCATION_ID,
            settingsIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(context, PinWakeApplication.CHANNEL_PRE_ALERT)
            .setSmallIcon(R.drawable.ic_pin_wake)
            .setContentTitle(context.getString(R.string.boot_bg_location_needed_title))
            .setContentText(context.getString(R.string.boot_bg_location_needed_body, activeCount))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(contentPending)
            .build()
        runCatching { nm.notify(NOTIFICATION_BG_LOCATION_ID, notification) }
    }

    private fun postTrackingInterruptedReminder(context: Context, activeCount: Int) {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        val resumeIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val contentPending = PendingIntent.getActivity(
            context,
            NOTIFICATION_WATCHDOG_BLOCKED_ID,
            resumeIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(context, PinWakeApplication.CHANNEL_PRE_ALERT)
            .setSmallIcon(R.drawable.ic_pin_wake)
            .setContentTitle(context.getString(R.string.watchdog_restart_blocked_title))
            .setContentText(context.getString(R.string.watchdog_restart_blocked_body, activeCount))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setAutoCancel(true)
            .setContentIntent(contentPending)
            .build()
        runCatching { nm.notify(NOTIFICATION_WATCHDOG_BLOCKED_ID, notification) }
    }

    companion object {
        const val ACTION_WATCHDOG_RESTART = "com.example.service.ACTION_WATCHDOG_RESTART"
        private const val NOTIFICATION_BG_LOCATION_ID = 4099
        private const val NOTIFICATION_WATCHDOG_BLOCKED_ID = 4100
    }
}
