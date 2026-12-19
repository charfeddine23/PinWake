package com.example.util.diagnostics

import android.app.ActivityManager
import android.app.Application
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.util.Log
import com.example.BuildConfig
import com.example.util.LanguageManager
import com.example.util.PermissionHelper
import com.example.util.TransitionHelper
import com.example.util.liquidglass.LiquidGlassSettings
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Executors

/**
 * On-device crash, ANR/freeze, OS exit-reason, and diagnostic breadcrumb collector.
 *
 * Designed to stay completely local, bounded in disk size, and safe on the main thread.
 * No secrets, tokens, or personal credentials are recorded.
 */
object AppErrorLogger {

    private const val TAG = "AppErrorLogger"
    private const val DIR_NAME = "diagnostics"
    private const val ENTRIES_FILE = "error_entries.json"
    private const val BREADCRUMBS_FILE = "breadcrumbs.txt"
    private const val SHARE_DIR_NAME = "diagnostics"
    private const val PREFS_NAME = "pin_wake_diagnostics"
    private const val KEY_UNACKED_CRASH_ID = "unacked_crash_id"
    private const val KEY_UNACKED_CRASH_SUMMARY = "unacked_crash_summary"
    private const val KEY_UNACKED_CRASH_SEVERITY = "unacked_crash_severity"
    private const val KEY_LAST_EXIT_SYNC_TS = "last_exit_sync_ts"

    private const val MAX_ENTRIES = 60
    private const val MAX_BREADCRUMBS = 50
    private const val MAX_DETAILS_CHARS = 12_000
    private const val MAX_EXIT_TRACE_CHARS = 10_000
    private const val MAX_EXIT_REASONS = 15

    private val fileLock = Any()
    private val breadcrumbLock = Any()
    private val ioExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "PinWake-DiagnosticsIO").apply { isDaemon = true }
    }

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var currentScreen: String = "Startup"

    @Volatile
    private var installed = false

    @Volatile
    private var previousHandler: Thread.UncaughtExceptionHandler? = null

    private var watchdog: MainThreadWatchdog? = null
    private val memoryBreadcrumbs = ArrayDeque<String>(MAX_BREADCRUMBS + 2)

    fun install(application: Application) {
        val ctx = application.applicationContext
        appContext = ctx
        if (installed) return
        installed = true

        loadBreadcrumbsFromDisk(ctx)
        recordBreadcrumb("APP", "Process started (v${BuildConfig.VERSION_NAME} / code ${BuildConfig.VERSION_CODE})")

        val wd = MainThreadWatchdog { durationMs, mainStack ->
            recordFreeze(ctx, durationMs, mainStack)
        }
        watchdog = wd
        application.registerActivityLifecycleCallbacks(wd.activityCallbacks)

        previousHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            try {
                handleUncaughtCrash(ctx, thread, throwable)
            } catch (e: Throwable) {
                Log.e(TAG, "Failed writing crash report", e)
            } finally {
                previousHandler?.uncaughtException(thread, throwable)
            }
        }

        if (!TransitionHelper.isRobolectric()) {
            wd.start()
            ioExecutor.execute {
                runCatching { syncHistoricalExitReasons(ctx) }
            }
        }
    }

    fun setCurrentScreen(name: String) {
        if (name.isNotBlank()) {
            currentScreen = name.take(64)
        }
    }

    fun recordBreadcrumb(tag: String, message: String) {
        val stamp = formatTimeShort(System.currentTimeMillis())
        val line = "[$stamp][$tag] ${message.replace('\n', ' ').take(220)}"
        synchronized(breadcrumbLock) {
            if (memoryBreadcrumbs.size >= MAX_BREADCRUMBS) {
                memoryBreadcrumbs.removeFirst()
            }
            memoryBreadcrumbs.addLast(line)
        }
        val ctx = appContext ?: return
        if (!TransitionHelper.isRobolectric()) {
            ioExecutor.execute { persistBreadcrumbs(ctx) }
        }
    }

    fun recordEvent(tag: String, message: String, details: String = "") {
        recordBreadcrumb(tag, message)
        val ctx = appContext ?: return
        val entry = DiagnosticEntry(
            id = "evt_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(6)}",
            timestampMs = System.currentTimeMillis(),
            severity = DiagnosticSeverity.EVENT,
            tag = tag.take(40),
            screen = currentScreen,
            message = message.take(240),
            details = details.take(MAX_DETAILS_CHARS)
        )
        enqueueAppend(ctx, entry)
    }

    fun recordNonFatal(tag: String, message: String, throwable: Throwable? = null) {
        val ctx = appContext ?: return
        val msg = message.ifBlank { throwable?.localizedMessage ?: throwable?.javaClass?.simpleName.orEmpty() }
        recordBreadcrumb(tag, "ERR: $msg")
        val details = buildString {
            if (throwable != null) {
                append(throwableToString(throwable))
                append("\n\n")
            }
            append(buildRecentBreadcrumbsBlock(12))
        }.take(MAX_DETAILS_CHARS)

        val entry = DiagnosticEntry(
            id = "err_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(6)}",
            timestampMs = System.currentTimeMillis(),
            severity = DiagnosticSeverity.ERROR,
            tag = tag.take(40),
            screen = currentScreen,
            message = msg.take(240),
            details = details
        )
        enqueueAppend(ctx, entry)
    }

    fun recordFreeze(context: Context, durationMs: Long, mainThreadStack: String) {
        val screen = currentScreen
        val msg = "UI frozen for ${durationMs / 1000.0}s on $screen"
        val details = buildString {
            append("Screen: ").append(screen).append('\n')
            append("Stall Duration: ").append(durationMs).append(" ms\n\n")
            append(mainThreadStack)
            append("\n\n")
            append(buildRecentBreadcrumbsBlock(15))
        }.take(MAX_DETAILS_CHARS)

        val entry = DiagnosticEntry(
            id = "frz_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(6)}",
            timestampMs = System.currentTimeMillis(),
            severity = DiagnosticSeverity.FREEZE,
            tag = "ANRWatchdog",
            screen = screen,
            message = msg,
            details = details
        )
        synchronized(fileLock) {
            appendEntrySync(context, entry)
            persistBreadcrumbs(context)
        }
        markUnacknowledged(context, entry)
    }

    private fun handleUncaughtCrash(context: Context, thread: Thread, throwable: Throwable) {
        val screen = currentScreen
        val excName = throwable.javaClass.simpleName.ifBlank { "Exception" }
        val excMsg = throwable.message?.take(180).orEmpty()
        val summary = if (excMsg.isNotBlank()) "$excName: $excMsg" else excName

        val details = buildString {
            append("Thread: ").append(thread.name).append('\n')
            append("Screen: ").append(screen).append("\n\n")
            append(throwableToString(throwable))
            append("\n\n")
            append(buildRecentBreadcrumbsBlock(20))
        }.take(MAX_DETAILS_CHARS)

        val entry = DiagnosticEntry(
            id = "cr_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(6)}",
            timestampMs = System.currentTimeMillis(),
            severity = DiagnosticSeverity.CRASH,
            tag = "Uncaught",
            screen = screen,
            message = summary.take(240),
            details = details
        )
        synchronized(fileLock) {
            appendEntrySync(context, entry)
            persistBreadcrumbs(context)
        }
        markUnacknowledged(context, entry)
    }

    private fun markUnacknowledged(context: Context, entry: DiagnosticEntry) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_UNACKED_CRASH_ID, entry.id)
            .putString(KEY_UNACKED_CRASH_SUMMARY, entry.message.take(200))
            .putString(KEY_UNACKED_CRASH_SEVERITY, entry.severity.name)
            .commit()
    }

    fun getUnacknowledgedAlert(context: Context): Pair<String, String>? {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val id = prefs.getString(KEY_UNACKED_CRASH_ID, null) ?: return null
        val summary = prefs.getString(KEY_UNACKED_CRASH_SUMMARY, null) ?: return null
        val severity = prefs.getString(KEY_UNACKED_CRASH_SEVERITY, DiagnosticSeverity.CRASH.name)
            ?: DiagnosticSeverity.CRASH.name
        if (id.isBlank()) return null
        return severity to summary
    }

    fun acknowledgeAlert(context: Context) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .remove(KEY_UNACKED_CRASH_ID)
            .remove(KEY_UNACKED_CRASH_SUMMARY)
            .remove(KEY_UNACKED_CRASH_SEVERITY)
            .apply()
    }

    /**
     * Reads OS-level process exit reasons on Android 11+ (catches native MapLibre crashes,
     * OOM kills, and system ANRs where the JVM uncaught handler never runs).
     */
    fun syncHistoricalExitReasons(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        val am = context.getSystemService(ActivityManager::class.java) ?: return
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val lastSync = prefs.getLong(KEY_LAST_EXIT_SYNC_TS, 0L)

        val reasons = runCatching {
            am.getHistoricalProcessExitReasons(context.packageName, 0, MAX_EXIT_REASONS)
        }.getOrNull().orEmpty()

        if (reasons.isEmpty()) return

        var newestSeen = lastSync
        val newEntries = mutableListOf<DiagnosticEntry>()

        for (info in reasons) {
            if (info.timestamp <= lastSync) continue
            if (info.timestamp > newestSeen) newestSeen = info.timestamp

            val interesting = when (info.reason) {
                ApplicationExitInfo.REASON_ANR,
                ApplicationExitInfo.REASON_CRASH,
                ApplicationExitInfo.REASON_CRASH_NATIVE,
                ApplicationExitInfo.REASON_LOW_MEMORY,
                ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE,
                ApplicationExitInfo.REASON_INITIALIZATION_FAILURE,
                ApplicationExitInfo.REASON_SIGNALED,
                ApplicationExitInfo.REASON_FREEZER -> true
                else -> false
            }
            if (!interesting) continue

            val reasonLabel = exitReasonName(info.reason)
            val desc = info.description?.trim().orEmpty()
            val traceText = runCatching {
                info.traceInputStream?.bufferedReader()?.use { reader ->
                    val buf = CharArray(MAX_EXIT_TRACE_CHARS)
                    val read = reader.read(buf, 0, buf.size)
                    if (read > 0) String(buf, 0, read) else ""
                }.orEmpty()
            }.getOrDefault("")

            val details = buildString {
                append("Reason: ").append(reasonLabel).append(" (code=").append(info.reason).append(")\n")
                append("Process: ").append(info.processName).append(" (pid=").append(info.pid).append(")\n")
                append("Status: ").append(info.status)
                    .append(" | PSS: ").append(info.pss / 1024L).append(" MB")
                    .append(" | RSS: ").append(info.rss / 1024L).append(" MB\n")
                if (desc.isNotBlank()) append("Description: ").append(desc).append('\n')
                if (traceText.isNotBlank()) {
                    append("\n--- OS Trace ---\n").append(traceText)
                }
            }.take(MAX_DETAILS_CHARS)

            val entry = DiagnosticEntry(
                id = "exit_${info.timestamp}_${info.pid}_${info.reason}",
                timestampMs = info.timestamp,
                severity = DiagnosticSeverity.EXIT,
                tag = "OS:$reasonLabel",
                screen = "System",
                message = if (desc.isNotBlank()) "$reasonLabel: $desc".take(220) else "Process terminated: $reasonLabel",
                details = details
            )
            newEntries.add(entry)
        }

        if (newEntries.isNotEmpty()) {
            synchronized(fileLock) {
                val existing = readEntriesLocked(context).toMutableList()
                val existingIds = existing.map { it.id }.toHashSet()
                var changed = false
                for (entry in newEntries) {
                    if (existingIds.add(entry.id)) {
                        existing.add(entry)
                        changed = true
                    }
                }
                if (changed) {
                    val trimmed = existing
                        .sortedByDescending { it.timestampMs }
                        .take(MAX_ENTRIES)
                    writeEntriesLocked(context, trimmed)
                }
            }
            val latestCritical = newEntries.firstOrNull {
                it.id.contains("_${ApplicationExitInfo.REASON_CRASH}") ||
                    it.id.contains("_${ApplicationExitInfo.REASON_CRASH_NATIVE}") ||
                    it.id.contains("_${ApplicationExitInfo.REASON_ANR}")
            }
            if (latestCritical != null && getUnacknowledgedAlert(context) == null) {
                markUnacknowledged(context, latestCritical)
            }
        }

        if (newestSeen > lastSync) {
            prefs.edit().putLong(KEY_LAST_EXIT_SYNC_TS, newestSeen).apply()
        }
    }

    fun loadSnapshot(context: Context): DiagnosticSnapshot {
        val entries = synchronized(fileLock) {
            readEntriesLocked(context).sortedByDescending { it.timestampMs }
        }
        val crumbs = synchronized(breadcrumbLock) {
            memoryBreadcrumbs.toList().asReversed()
        }
        var crashes = 0
        var freezes = 0
        var exits = 0
        var errors = 0
        var events = 0
        entries.forEach {
            when (it.severity) {
                DiagnosticSeverity.CRASH -> crashes++
                DiagnosticSeverity.FREEZE -> freezes++
                DiagnosticSeverity.EXIT -> exits++
                DiagnosticSeverity.ERROR -> errors++
                DiagnosticSeverity.EVENT -> events++
            }
        }
        return DiagnosticSnapshot(
            entries = entries,
            breadcrumbs = crumbs,
            deviceSummary = buildDeviceSummary(context),
            totalActionableCount = crashes + freezes + exits + errors,
            crashCount = crashes,
            freezeCount = freezes,
            exitCount = exits,
            errorCount = errors,
            eventCount = events
        )
    }

    fun countActionableErrors(context: Context): Int {
        return synchronized(fileLock) {
            readEntriesLocked(context).count { it.severity != DiagnosticSeverity.EVENT }
        }
    }

    fun clearAll(context: Context) {
        synchronized(fileLock) {
            val dir = diagnosticsDir(context)
            runCatching { File(dir, ENTRIES_FILE).delete() }
            runCatching { File(dir, BREADCRUMBS_FILE).delete() }
        }
        synchronized(breadcrumbLock) {
            memoryBreadcrumbs.clear()
        }
        acknowledgeAlert(context)
        recordBreadcrumb("DIAG", "Logs cleared by user")
    }

    fun formatSingleEntry(entry: DiagnosticEntry): String {
        val time = formatTimeFull(entry.timestampMs)
        return buildString {
            append("=== [").append(entry.severity.name).append("] ").append(entry.tag).append(" ===\n")
            append("Time: ").append(time).append('\n')
            append("Screen: ").append(entry.screen).append('\n')
            append("Message: ").append(entry.message).append('\n')
            if (entry.details.isNotBlank()) {
                append('\n').append(entry.details.trimEnd()).append('\n')
            }
        }
    }

    fun formatFullReport(context: Context): String {
        val snapshot = loadSnapshot(context)
        val generatedAt = formatTimeFull(System.currentTimeMillis())
        return buildString {
            append("Pin Wake Diagnostic Report\n")
            append("Generated: ").append(generatedAt).append('\n')
            append("Summary: ")
                .append(snapshot.crashCount).append(" crashes, ")
                .append(snapshot.freezeCount).append(" freezes, ")
                .append(snapshot.exitCount).append(" OS exits, ")
                .append(snapshot.errorCount).append(" errors, ")
                .append(snapshot.eventCount).append(" events\n")
            append('\n')
            append("--- DEVICE & APP ---\n")
            append(snapshot.deviceSummary).append("\n\n")

            if (snapshot.entries.isNotEmpty()) {
                append("--- RECORDED ISSUES (").append(snapshot.entries.size).append(") ---\n\n")
                for (entry in snapshot.entries) {
                    append(formatSingleEntry(entry)).append('\n')
                }
            } else {
                append("--- RECORDED ISSUES ---\nNo errors or crashes recorded.\n\n")
            }

            if (snapshot.breadcrumbs.isNotEmpty()) {
                append("--- RECENT BREADCRUMBS (newest first) ---\n")
                snapshot.breadcrumbs.forEach { append(it).append('\n') }
            }
        }
    }

    fun exportReportFile(context: Context): File {
        val report = formatFullReport(context)
        val shareDir = File(context.cacheDir, SHARE_DIR_NAME).apply { mkdirs() }
        // Clean older exported report files to keep cache tiny.
        shareDir.listFiles()?.forEach { old ->
            if (old.name.startsWith("pinwake_error_report_")) {
                runCatching { old.delete() }
            }
        }
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val outFile = File(shareDir, "pinwake_error_report_$stamp.txt")
        outFile.writeText(report, Charsets.UTF_8)
        return outFile
    }

    fun buildDeviceSummary(context: Context): String {
        val perm = PermissionHelper.checkStatus(context)
        val glass = LiquidGlassSettings.getSnapshot(context)
        val am = context.getSystemService(ActivityManager::class.java)
        val memInfo = ActivityManager.MemoryInfo()
        runCatching { am?.getMemoryInfo(memInfo) }
        val availMb = memInfo.availMem / (1024L * 1024L)
        val totalMb = memInfo.totalMem / (1024L * 1024L)
        val freeStorageMb = runCatching {
            val stat = StatFs(Environment.getDataDirectory().path)
            stat.availableBytes / (1024L * 1024L)
        }.getOrDefault(-1L)

        return buildString {
            append("App: ").append(BuildConfig.VERSION_NAME)
                .append(" (code ").append(BuildConfig.VERSION_CODE)
                .append(", pkg ").append(context.packageName).append(")\n")
            append("Device: ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL)
                .append(" (").append(Build.DEVICE).append(")\n")
            append("Android: ").append(Build.VERSION.RELEASE)
                .append(" (API ").append(Build.VERSION.SDK_INT).append(")\n")
            append("ABIs: ").append(Build.SUPPORTED_ABIS.joinToString(", ")).append('\n')
            append("Language: ").append(LanguageManager.getCurrentLanguageCode(context)).append('\n')
            append("RAM: ").append(availMb).append(" MB free / ").append(totalMb).append(" MB total")
                .append(if (memInfo.lowMemory) " [LOW MEMORY]" else "").append('\n')
            if (freeStorageMb >= 0L) {
                append("Storage free: ").append(freeStorageMb).append(" MB\n")
            }
            append("LiquidGlass: enabled=").append(glass.liquidGlass)
                .append(", perf=").append(glass.glassPerformance)
                .append(", progressiveBlur=").append(glass.progressiveBlur)
                .append(", reduceBlur=").append(glass.reduceDynamicBlur)
                .append(", reduceAnim=").append(glass.reduceAnimation).append('\n')
            append("Permissions: fine=").append(perm.hasFineLocation)
                .append(", bg=").append(perm.hasBackgroundLocation)
                .append(", notif=").append(perm.hasNotifications)
                .append(", fsi=").append(perm.hasFullScreenIntent)
                .append(", batt=").append(perm.isBatteryUnrestricted)
                .append(", dnd=").append(perm.hasDndBypassAccess)
        }
    }

    private fun enqueueAppend(context: Context, entry: DiagnosticEntry) {
        if (TransitionHelper.isRobolectric()) {
            synchronized(fileLock) { appendEntrySync(context, entry) }
            return
        }
        ioExecutor.execute {
            synchronized(fileLock) {
                appendEntrySync(context, entry)
            }
        }
    }

    private fun appendEntrySync(context: Context, entry: DiagnosticEntry) {
        val current = readEntriesLocked(context).toMutableList()
        current.add(0, entry)
        val trimmed = current.take(MAX_ENTRIES)
        writeEntriesLocked(context, trimmed)
    }

    private fun readEntriesLocked(context: Context): List<DiagnosticEntry> {
        val file = File(diagnosticsDir(context), ENTRIES_FILE)
        if (!file.exists()) return emptyList()
        val raw = runCatching { file.readText(Charsets.UTF_8) }.getOrNull().orEmpty()
        if (raw.isBlank()) return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            val result = ArrayList<DiagnosticEntry>(array.length())
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                val sevName = obj.optString("severity", DiagnosticSeverity.ERROR.name)
                val sev = runCatching { DiagnosticSeverity.valueOf(sevName) }
                    .getOrDefault(DiagnosticSeverity.ERROR)
                result.add(
                    DiagnosticEntry(
                        id = obj.optString("id"),
                        timestampMs = obj.optLong("timestampMs", 0L),
                        severity = sev,
                        tag = obj.optString("tag"),
                        screen = obj.optString("screen"),
                        message = obj.optString("message"),
                        details = obj.optString("details")
                    )
                )
            }
            result
        }.getOrDefault(emptyList())
    }

    private fun writeEntriesLocked(context: Context, entries: List<DiagnosticEntry>) {
        val array = JSONArray()
        for (entry in entries) {
            val obj = JSONObject()
                .put("id", entry.id)
                .put("timestampMs", entry.timestampMs)
                .put("severity", entry.severity.name)
                .put("tag", entry.tag)
                .put("screen", entry.screen)
                .put("message", entry.message)
                .put("details", entry.details)
            array.put(obj)
        }
        val dir = diagnosticsDir(context)
        val target = File(dir, ENTRIES_FILE)
        val temp = File(dir, "$ENTRIES_FILE.tmp")
        runCatching {
            temp.writeText(array.toString(), Charsets.UTF_8)
            if (!temp.renameTo(target)) {
                target.writeText(array.toString(), Charsets.UTF_8)
                temp.delete()
            }
        }
    }

    private fun loadBreadcrumbsFromDisk(context: Context) {
        val file = File(diagnosticsDir(context), BREADCRUMBS_FILE)
        if (!file.exists()) return
        val lines = runCatching { file.readLines(Charsets.UTF_8) }.getOrNull().orEmpty()
        synchronized(breadcrumbLock) {
            memoryBreadcrumbs.clear()
            lines.takeLast(MAX_BREADCRUMBS).forEach { memoryBreadcrumbs.addLast(it) }
        }
    }

    private fun persistBreadcrumbs(context: Context) {
        val copy = synchronized(breadcrumbLock) { memoryBreadcrumbs.toList() }
        val file = File(diagnosticsDir(context), BREADCRUMBS_FILE)
        runCatching {
            file.writeText(copy.joinToString("\n"), Charsets.UTF_8)
        }
    }

    private fun buildRecentBreadcrumbsBlock(maxLines: Int): String {
        val lines = synchronized(breadcrumbLock) {
            memoryBreadcrumbs.takeLast(maxLines).asReversed()
        }
        if (lines.isEmpty()) return ""
        return buildString {
            append("--- Breadcrumbs (newest first) ---\n")
            lines.forEach { append(it).append('\n') }
        }.trimEnd()
    }

    private fun diagnosticsDir(context: Context): File {
        return File(context.filesDir, DIR_NAME).apply { mkdirs() }
    }

    private fun throwableToString(throwable: Throwable): String {
        val sw = StringWriter()
        val pw = PrintWriter(sw)
        throwable.printStackTrace(pw)
        pw.flush()
        return sw.toString().take(MAX_DETAILS_CHARS)
    }

    private fun formatTimeShort(ms: Long): String {
        return SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(Date(ms))
    }

    fun formatTimeFull(ms: Long): String {
        return SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).format(Date(ms))
    }

    private fun exitReasonName(reason: Int): String {
        return when (reason) {
            ApplicationExitInfo.REASON_ANR -> "ANR"
            ApplicationExitInfo.REASON_CRASH -> "CRASH"
            ApplicationExitInfo.REASON_CRASH_NATIVE -> "NATIVE_CRASH"
            ApplicationExitInfo.REASON_LOW_MEMORY -> "LOW_MEMORY"
            ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "EXCESSIVE_RESOURCE"
            ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "INIT_FAILURE"
            ApplicationExitInfo.REASON_SIGNALED -> "SIGNALED"
            ApplicationExitInfo.REASON_FREEZER -> "FREEZER"
            else -> "EXIT_$reason"
        }
    }
}
