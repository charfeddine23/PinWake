package com.example.util

import android.content.Context
import com.example.R
import com.example.data.local.entity.GeoAlarmEntity
import com.example.data.repository.PollingTier
import kotlin.math.roundToInt

/**
 * Computed GPS polling & wake-sleep plan driven by the shortest remaining
 * distance outside all active alarm boundaries plus live travel speed.
 */
data class SmartPollingPlan(
    val intervalMs: Long,
    val isSleepCycleMode: Boolean,
    val fallbackTier: PollingTier,
    val minDistanceMeters: Float,
    val remainingToZoneMeters: Float
)

/**
 * Smart Remaining-Distance Check Algorithm for maximum battery savings.
 *
 * Far from the destination (e.g. 300 km away), the app sleeps the GPS radio
 * between scheduled wakeups (every 30 minutes). As remaining distance drops,
 * check intervals tighten smoothly down to every 1 minute close to the zone,
 * and finally switch to continuous low-latency tracking near the trigger edge
 * so arrival alarms never ring late.
 */
object SmartDistancePollingEngine {

    const val INTERVAL_30_MIN_MS = 30 * 60_000L
    const val INTERVAL_20_MIN_MS = 20 * 60_000L
    const val INTERVAL_15_MIN_MS = 15 * 60_000L
    const val INTERVAL_10_MIN_MS = 10 * 60_000L
    const val INTERVAL_5_MIN_MS = 5 * 60_000L
    const val INTERVAL_2_MIN_MS = 2 * 60_000L
    const val INTERVAL_1_MIN_MS = 60_000L
    const val INTERVAL_15_SEC_MS = 15_000L
    const val INTERVAL_2_SEC_MS = 2_000L

    /**
     * Threshold above which GPS updates are duty-cycled via AlarmManager sleep windows
     * rather than keeping hardware GPS continuously streaming.
     */
    const val SLEEP_CYCLE_THRESHOLD_MS = INTERVAL_1_MIN_MS

    /**
     * Returns the base check interval for [remainingToZoneMeters] outside the outer trigger boundary.
     */
    fun baseIntervalForRemainingDistance(remainingToZoneMeters: Float): Long {
        val d = remainingToZoneMeters.coerceAtLeast(0f)
        return when {
            d >= 250_000f -> INTERVAL_30_MIN_MS
            d >= 150_000f -> INTERVAL_20_MIN_MS
            d >= 80_000f -> INTERVAL_15_MIN_MS
            d >= 40_000f -> INTERVAL_10_MIN_MS
            d >= 15_000f -> INTERVAL_5_MIN_MS
            d >= 5_000f -> INTERVAL_2_MIN_MS
            d >= 1_500f -> INTERVAL_1_MIN_MS
            d >= 400f -> INTERVAL_15_SEC_MS
            else -> INTERVAL_2_SEC_MS
        }
    }

    /**
     * Computes remaining meters until the earliest trigger edge across [alarms]
     * (accounting for alarm radius and optional pre-alert buffer).
     */
    fun computeMinRemainingToTriggerMeters(
        distancesByAlarmId: Map<Long, Float>,
        alarms: List<GeoAlarmEntity>,
        preAlertOffsetMeters: Int
    ): Float? {
        if (alarms.isEmpty()) return null
        var best = Float.MAX_VALUE
        var found = false
        for (alarm in alarms) {
            val centerDistance = distancesByAlarmId[alarm.id] ?: continue
            val triggerEdge = alarm.radiusMeters.toFloat() + preAlertOffsetMeters.coerceAtLeast(0).toFloat()
            val remaining = (centerDistance - triggerEdge).coerceAtLeast(0f)
            if (remaining < best) {
                best = remaining
                found = true
            }
        }
        return if (found) best else null
    }

    /**
     * Computes a full [SmartPollingPlan] given remaining distance outside the trigger edge,
     * optional current speed (m/s), and Battery Saver preference.
     *
     * Speed-safety guard: when moving quickly (>= 5 m/s) near an approach boundary,
     * caps the check interval so at most ~45% of remaining ETA elapses before the next check.
     */
    fun computePlan(
        remainingToZoneMeters: Float,
        speedMetersPerSec: Float? = null,
        batterySaverEnabled: Boolean = false
    ): SmartPollingPlan {
        val clampedRemaining = remainingToZoneMeters.coerceAtLeast(0f)
        var intervalMs = baseIntervalForRemainingDistance(clampedRemaining)

        // Highway/rail overshoot guard: ensure we still wake up well before crossing trigger boundary
        val validSpeed = speedMetersPerSec?.takeIf { it.isFinite() && it >= 5f }
        if (validSpeed != null && clampedRemaining > 0f && intervalMs > INTERVAL_2_SEC_MS) {
            val etaMs = ((clampedRemaining / validSpeed) * 1000f).toLong()
            val safeCapMs = (etaMs * 0.45).toLong().coerceAtLeast(INTERVAL_2_SEC_MS)
            if (safeCapMs < intervalMs) {
                intervalMs = snapToSupportedStep(safeCapMs)
            }
        }

        val fallbackTier = when {
            intervalMs >= INTERVAL_2_MIN_MS -> PollingTier.ECO_30S
            intervalMs >= INTERVAL_15_SEC_MS -> PollingTier.BALANCED_10S
            else -> PollingTier.PRECISION_2S
        }

        // If continuous tracking (< 1 min), respect battery saver relaxation safely
        if (intervalMs < SLEEP_CYCLE_THRESHOLD_MS && batterySaverEnabled) {
            intervalMs = if (intervalMs <= INTERVAL_2_SEC_MS) 5_000L else 25_000L
        }

        val sleepCycle = intervalMs >= SLEEP_CYCLE_THRESHOLD_MS
        val minDist = 0f

        return SmartPollingPlan(
            intervalMs = intervalMs,
            isSleepCycleMode = sleepCycle,
            fallbackTier = fallbackTier,
            minDistanceMeters = minDist,
            remainingToZoneMeters = clampedRemaining
        )
    }

    /**
     * Sleep-cycle duty-cycling unregisters hardware location listeners and relies on AlarmManager
     * wakeups to re-register GPS from background. Only safe when background location is granted;
     * with foreground-only ("while in use") permission, keep continuous FGS updates registered so Android 11+
     * does not silently drop re-registration.
     */
    fun canEnterSleepCycle(hasBackgroundLocation: Boolean, plan: SmartPollingPlan): Boolean =
        hasBackgroundLocation && plan.isSleepCycleMode

    private fun snapToSupportedStep(capMs: Long): Long = when {
        capMs >= INTERVAL_30_MIN_MS -> INTERVAL_30_MIN_MS
        capMs >= INTERVAL_20_MIN_MS -> INTERVAL_20_MIN_MS
        capMs >= INTERVAL_15_MIN_MS -> INTERVAL_15_MIN_MS
        capMs >= INTERVAL_10_MIN_MS -> INTERVAL_10_MIN_MS
        capMs >= INTERVAL_5_MIN_MS -> INTERVAL_5_MIN_MS
        capMs >= INTERVAL_2_MIN_MS -> INTERVAL_2_MIN_MS
        capMs >= INTERVAL_1_MIN_MS -> INTERVAL_1_MIN_MS
        capMs >= INTERVAL_15_SEC_MS -> INTERVAL_15_SEC_MS
        else -> INTERVAL_2_SEC_MS
    }

    /**
     * Localized full badge for ongoing foreground notification and detailed status labels.
     */
    fun formatIntervalBadge(
        context: Context,
        intervalMs: Long,
        batterySaverEnabled: Boolean = false
    ): String {
        val base = when {
            intervalMs >= INTERVAL_1_MIN_MS -> {
                val mins = (intervalMs / 60_000.0).roundToInt().coerceAtLeast(1)
                if (mins == 1) {
                    context.getString(R.string.smart_poll_badge_one_min)
                } else {
                    context.getString(R.string.smart_poll_badge_mins, mins)
                }
            }
            intervalMs >= 10_000L -> {
                val secs = (intervalMs / 1000.0).roundToInt().coerceAtLeast(1)
                context.getString(R.string.smart_poll_badge_secs, secs)
            }
            else -> {
                val secs = (intervalMs / 1000.0).roundToInt().coerceAtLeast(2)
                context.getString(R.string.smart_poll_badge_live, secs)
            }
        }
        return if (batterySaverEnabled) {
            context.getString(R.string.battery_saver_tier_format, base)
        } else {
            base
        }
    }

    /**
     * Short cadence token suitable for Hero summary & compact dashboard pills (e.g., "Every 30m" / "كل 30 د").
     */
    fun formatIntervalShort(context: Context, intervalMs: Long): String {
        return when {
            intervalMs >= INTERVAL_1_MIN_MS -> {
                val mins = (intervalMs / 60_000.0).roundToInt().coerceAtLeast(1)
                if (mins == 1) {
                    context.getString(R.string.smart_poll_short_one_min)
                } else {
                    context.getString(R.string.smart_poll_short_mins, mins)
                }
            }
            else -> {
                val secs = (intervalMs / 1000.0).roundToInt().coerceAtLeast(2)
                context.getString(R.string.smart_poll_short_secs, secs)
            }
        }
    }

    /**
     * Human-readable remaining time until the next scheduled wakeup check during sleep-cycle mode.
     */
    fun formatNextCheckCountdown(
        context: Context,
        nextCheckAtMs: Long,
        nowMs: Long = System.currentTimeMillis()
    ): String {
        val remainingMs = (nextCheckAtMs - nowMs).coerceAtLeast(0L)
        return if (remainingMs < INTERVAL_1_MIN_MS) {
            context.getString(R.string.smart_poll_next_check_soon)
        } else {
            val mins = ((remainingMs + 30_000L) / 60_000L).toInt().coerceAtLeast(1)
            context.getString(R.string.smart_poll_next_check_mins, mins)
        }
    }
}
