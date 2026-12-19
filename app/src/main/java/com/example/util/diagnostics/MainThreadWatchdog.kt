package com.example.util.diagnostics

import android.app.Activity
import android.app.Application
import android.os.Bundle
import android.os.Debug
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Lightweight main-thread stall (freeze/ANR) watchdog.
 *
 * Pings the main Looper periodically while at least one Activity is visible.
 * If the UI thread stays blocked past [FREEZE_THRESHOLD_MS], captures the exact
 * main-thread stack trace and forwards it to [onFreezeDetected] so the user can
 * inspect and share the culprit line.
 */
class MainThreadWatchdog(
    private val onFreezeDetected: (durationMs: Long, mainStackTrace: String) -> Unit
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val foregroundCount = AtomicInteger(0)
    private val started = AtomicBoolean(false)
    @Volatile
    private var workerThread: Thread? = null

    val activityCallbacks: Application.ActivityLifecycleCallbacks =
        object : Application.ActivityLifecycleCallbacks {
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
                AppErrorLogger.setCurrentScreen(activity.javaClass.simpleName)
                AppErrorLogger.recordBreadcrumb("UI", "${activity.javaClass.simpleName}.onCreate")
            }

            override fun onActivityStarted(activity: Activity) {
                foregroundCount.incrementAndGet()
            }

            override fun onActivityResumed(activity: Activity) {
                AppErrorLogger.setCurrentScreen(activity.javaClass.simpleName)
                AppErrorLogger.recordBreadcrumb("UI", "${activity.javaClass.simpleName}.onResume")
            }

            override fun onActivityPaused(activity: Activity) {
                AppErrorLogger.recordBreadcrumb("UI", "${activity.javaClass.simpleName}.onPause")
            }

            override fun onActivityStopped(activity: Activity) {
                if (foregroundCount.decrementAndGet() < 0) {
                    foregroundCount.set(0)
                }
            }

            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit

            override fun onActivityDestroyed(activity: Activity) {
                AppErrorLogger.recordBreadcrumb("UI", "${activity.javaClass.simpleName}.onDestroy")
            }
        }

    fun start() {
        if (!started.compareAndSet(false, true)) return
        val thread = Thread({ runWatchLoop() }, "PinWake-ANRWatchdog").apply {
            isDaemon = true
            priority = Thread.MIN_PRIORITY
        }
        workerThread = thread
        thread.start()
    }

    private fun runWatchLoop() {
        var lastReportedElapsedMs = 0L
        while (!Thread.currentThread().isInterrupted) {
            try {
                Thread.sleep(POLL_INTERVAL_MS)
            } catch (_: InterruptedException) {
                return
            }

            if (foregroundCount.get() <= 0 || Debug.isDebuggerConnected()) {
                continue
            }

            val responded = AtomicBoolean(false)
            val pingStartElapsed = SystemClock.elapsedRealtime()
            val posted = mainHandler.post { responded.set(true) }
            if (!posted) continue

            try {
                Thread.sleep(FREEZE_THRESHOLD_MS)
            } catch (_: InterruptedException) {
                return
            }

            if (responded.get() || foregroundCount.get() <= 0 || Debug.isDebuggerConnected()) {
                continue
            }

            val nowElapsed = SystemClock.elapsedRealtime()
            if (nowElapsed - lastReportedElapsedMs < REPORT_COOLDOWN_MS) {
                continue
            }

            lastReportedElapsedMs = nowElapsed
            val durationMs = (nowElapsed - pingStartElapsed).coerceAtLeast(FREEZE_THRESHOLD_MS)
            val mainThread = Looper.getMainLooper().thread
            val trace = buildMainThreadStackDump(mainThread)
            runCatching {
                onFreezeDetected(durationMs, trace)
            }
        }
    }

    private fun buildMainThreadStackDump(mainThread: Thread): String {
        val sb = StringBuilder()
        sb.append("Thread: ").append(mainThread.name)
            .append(" (state=").append(mainThread.state).append(")\n")
        val frames = mainThread.stackTrace
        val limit = minOf(frames.size, MAX_STACK_FRAMES)
        for (i in 0 until limit) {
            sb.append("    at ").append(frames[i].toString()).append('\n')
        }
        if (frames.size > limit) {
            sb.append("    ... ").append(frames.size - limit).append(" more frames\n")
        }
        return sb.toString().trimEnd()
    }

    companion object {
        private const val POLL_INTERVAL_MS = 2_000L
        private const val FREEZE_THRESHOLD_MS = 3_500L
        private const val REPORT_COOLDOWN_MS = 15_000L
        private const val MAX_STACK_FRAMES = 60
    }
}
