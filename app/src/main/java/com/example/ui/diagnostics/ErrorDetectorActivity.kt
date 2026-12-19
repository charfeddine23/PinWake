package com.example.ui.diagnostics

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.example.BuildConfig
import com.example.R
import com.example.databinding.ActivityErrorDetectorBinding
import com.example.util.ThemeManager
import com.example.util.TransitionHelper
import com.example.util.diagnostics.AppErrorLogger
import com.example.util.diagnostics.DiagnosticEntry
import com.example.util.diagnostics.DiagnosticSeverity
import com.example.util.diagnostics.DiagnosticSnapshot
import com.example.util.liquidglass.LiquidGlassSettings
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class ErrorDetectorActivity : AppCompatActivity() {

    private enum class DiagFilter { ALL, CRASHES, FREEZES, ERRORS, EVENTS }

    private lateinit var binding: ActivityErrorDetectorBinding
    private lateinit var adapter: ErrorLogAdapter
    private var currentFilter: DiagFilter = DiagFilter.ALL
    private var lastSnapshot: DiagnosticSnapshot? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        binding = ActivityErrorDetectorBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val isDay = !ThemeManager.isNightModeActive(this)
        ThemeManager.applySystemBarIcons(
            this,
            isLightBackground = isDay,
            isLightNavBar = isDay
        )

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                TransitionHelper.finishSmooth(this@ErrorDetectorActivity)
            }
        })

        AppErrorLogger.acknowledgeAlert(this)

        applyInsets()
        setupRecyclerView()
        setupControls()
        refreshDiagnostics(syncSystemExits = true)
    }

    private fun applyInsets() {
        val density = resources.displayMetrics.density
        val baseTopPad = binding.diagTopBar.paddingTop
        val baseBottomPad = binding.diagBottomActions.paddingBottom
        val extraGap = (12f * density).toInt()

        fun updateListPadding() {
            val topH = binding.diagTopBar.height
            val botH = binding.diagBottomActions.height
            val targetTop = topH + extraGap
            val targetBot = botH + extraGap
            if (topH > 0 && binding.rvDiagnosticEntries.paddingTop != targetTop) {
                binding.rvDiagnosticEntries.updatePadding(top = targetTop)
            }
            if (botH > 0 && binding.rvDiagnosticEntries.paddingBottom != targetBot) {
                binding.rvDiagnosticEntries.updatePadding(bottom = targetBot)
            }
        }

        binding.diagTopBar.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> updateListPadding() }
        binding.diagBottomActions.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> updateListPadding() }

        ViewCompat.setOnApplyWindowInsetsListener(binding.rootErrorDetector) { _, insets ->
            val sysBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            val targetTopBarPad = baseTopPad + sysBars.top
            if (binding.diagTopBar.paddingTop != targetTopBarPad) {
                binding.diagTopBar.updatePadding(top = targetTopBarPad)
            }
            val targetBottomPad = baseBottomPad + sysBars.bottom
            if (binding.diagBottomActions.paddingBottom != targetBottomPad) {
                binding.diagBottomActions.updatePadding(bottom = targetBottomPad)
            }
            updateListPadding()
            insets
        }
    }

    private fun setupRecyclerView() {
        adapter = ErrorLogAdapter { entry ->
            copyTextToClipboard(
                label = "Pin Wake Diagnostic Entry",
                text = AppErrorLogger.formatSingleEntry(entry)
            )
            Toast.makeText(this, R.string.diag_entry_copied_toast, Toast.LENGTH_SHORT).show()
        }
        binding.rvDiagnosticEntries.layoutManager = LinearLayoutManager(this)
        binding.rvDiagnosticEntries.adapter = adapter
    }

    private fun setupControls() {
        binding.btnDiagBack.setOnClickListener { TransitionHelper.finishSmooth(this) }
        binding.btnDiagRefresh.setOnClickListener {
            refreshDiagnostics(syncSystemExits = true)
            Toast.makeText(this, R.string.diag_refreshed_toast, Toast.LENGTH_SHORT).show()
        }
        binding.btnDiagClear.setOnClickListener { confirmAndClearLogs() }
        binding.btnDiagCopyReport.setOnClickListener { copyFullReport() }
        binding.btnDiagShareReport.setOnClickListener { shareFullReport() }

        binding.chipDiagAll.setOnClickListener { selectFilter(DiagFilter.ALL) }
        binding.chipDiagCrashes.setOnClickListener { selectFilter(DiagFilter.CRASHES) }
        binding.chipDiagFreezes.setOnClickListener { selectFilter(DiagFilter.FREEZES) }
        binding.chipDiagErrors.setOnClickListener { selectFilter(DiagFilter.ERRORS) }
        binding.chipDiagEvents.setOnClickListener { selectFilter(DiagFilter.EVENTS) }

        listOf(
            binding.btnDiagBack,
            binding.btnDiagRefresh,
            binding.btnDiagClear,
            binding.btnDiagCopyReport,
            binding.btnDiagShareReport,
            binding.chipDiagAll,
            binding.chipDiagCrashes,
            binding.chipDiagFreezes,
            binding.chipDiagErrors,
            binding.chipDiagEvents
        ).forEach { TransitionHelper.attachLuxuryPressFeedback(it) }
    }

    private fun selectFilter(filter: DiagFilter) {
        currentFilter = filter
        updateFilterChipStyles()
        renderFilteredEntries(lastSnapshot?.entries.orEmpty())
    }

    private fun updateFilterChipStyles() {
        val map = listOf(
            binding.chipDiagAll to DiagFilter.ALL,
            binding.chipDiagCrashes to DiagFilter.CRASHES,
            binding.chipDiagFreezes to DiagFilter.FREEZES,
            binding.chipDiagErrors to DiagFilter.ERRORS,
            binding.chipDiagEvents to DiagFilter.EVENTS
        )
        for ((chip, filter) in map) {
            applyChipStyle(chip, selected = filter == currentFilter)
        }
    }

    private fun applyChipStyle(view: TextView, selected: Boolean) {
        if (selected) {
            view.setBackgroundResource(R.drawable.bg_luxury_glass_pill_active)
            view.setTextColor(ContextCompat.getColor(this, R.color.uber_cta_ink))
        } else {
            view.setBackgroundResource(R.drawable.bg_luxury_glass_pill)
            view.setTextColor(ContextCompat.getColor(this, R.color.text_primary))
        }
    }

    private fun refreshDiagnostics(syncSystemExits: Boolean) {
        lifecycleScope.launch {
            val snapshot = withContext(Dispatchers.IO) {
                if (syncSystemExits && !TransitionHelper.isRobolectric()) {
                    runCatching { AppErrorLogger.syncHistoricalExitReasons(applicationContext) }
                }
                AppErrorLogger.loadSnapshot(applicationContext)
            }
            if (isDestroyed || isFinishing) return@launch
            lastSnapshot = snapshot
            renderSnapshot(snapshot)
        }
    }

    private fun renderSnapshot(snapshot: DiagnosticSnapshot) {
        val glassEnabled = LiquidGlassSettings.isLiquidGlassEnabled(this)
        binding.tvDiagSummaryLine.text = getString(
            R.string.diag_summary_format,
            snapshot.crashCount + snapshot.exitCount,
            snapshot.freezeCount,
            snapshot.errorCount
        )
        binding.tvDiagDeviceLine.text =
            "v${BuildConfig.VERSION_NAME} · ${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) · Glass=$glassEnabled"

        renderFilteredEntries(snapshot.entries)
    }

    private fun renderFilteredEntries(allEntries: List<DiagnosticEntry>) {
        val filtered = when (currentFilter) {
            DiagFilter.ALL -> allEntries
            DiagFilter.CRASHES -> allEntries.filter {
                it.severity == DiagnosticSeverity.CRASH || it.severity == DiagnosticSeverity.EXIT
            }
            DiagFilter.FREEZES -> allEntries.filter { it.severity == DiagnosticSeverity.FREEZE }
            DiagFilter.ERRORS -> allEntries.filter { it.severity == DiagnosticSeverity.ERROR }
            DiagFilter.EVENTS -> allEntries.filter { it.severity == DiagnosticSeverity.EVENT }
        }
        adapter.submitList(filtered)
        binding.layoutDiagEmpty.visibility = if (filtered.isEmpty()) View.VISIBLE else View.GONE
        binding.rvDiagnosticEntries.visibility = if (filtered.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun copyFullReport() {
        lifecycleScope.launch {
            val report = withContext(Dispatchers.IO) {
                AppErrorLogger.formatFullReport(applicationContext)
            }
            if (isDestroyed || isFinishing) return@launch
            copyTextToClipboard("Pin Wake Error Report", report)
            Toast.makeText(this@ErrorDetectorActivity, R.string.diag_copied_toast, Toast.LENGTH_SHORT).show()
        }
    }

    private fun shareFullReport() {
        lifecycleScope.launch {
            val shareResult = withContext(Dispatchers.IO) {
                runCatching {
                    val file = AppErrorLogger.exportReportFile(applicationContext)
                    val uri = FileProvider.getUriForFile(
                        applicationContext,
                        "${packageName}.fileprovider",
                        file
                    )
                    val previewText = AppErrorLogger.formatFullReport(applicationContext).take(12_000)
                    uri to previewText
                }
            }
            if (isDestroyed || isFinishing) return@launch
            shareResult.onSuccess { (uri, text) ->
                val shareIntent = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_SUBJECT, "Pin Wake Diagnostic Report v${BuildConfig.VERSION_NAME}")
                    putExtra(Intent.EXTRA_TEXT, text)
                    putExtra(Intent.EXTRA_STREAM, uri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                runCatching {
                    startActivity(Intent.createChooser(shareIntent, getString(R.string.diag_action_share_full)))
                }.onFailure {
                    Toast.makeText(this@ErrorDetectorActivity, R.string.diag_share_failed_toast, Toast.LENGTH_SHORT).show()
                }
            }.onFailure {
                Toast.makeText(this@ErrorDetectorActivity, R.string.diag_share_failed_toast, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun confirmAndClearLogs() {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.diag_clear_confirm_title)
            .setMessage(R.string.diag_clear_confirm_msg)
            .setPositiveButton(R.string.action_confirm_clear) { _, _ ->
                lifecycleScope.launch {
                    withContext(Dispatchers.IO) {
                        AppErrorLogger.clearAll(applicationContext)
                    }
                    if (isDestroyed || isFinishing) return@launch
                    refreshDiagnostics(syncSystemExits = false)
                    Toast.makeText(this@ErrorDetectorActivity, R.string.diag_cleared_toast, Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun copyTextToClipboard(label: String, text: String) {
        val clipboard = getSystemService(ClipboardManager::class.java)
        clipboard?.setPrimaryClip(ClipData.newPlainText(label, text))
    }
}
